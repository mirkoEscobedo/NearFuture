"""Funded, deterministic station credit fixtures using integer CR."""

_CR = "CR"
_COLLATERAL = "cedar-warehouse-title"
_ACTIONS = 1_000
_FEE = 1
_DIRECT_PERCENT = 80
_OPERATING_COST = 20
_REWARD_BUDGET = 100
_REWARD_CLAIMS = (("honest_processor", 100), ("processor", 100))
_ACTION_OPENING = (
    ("processor", 1_020), ("sponsor", 300), ("action_pool", 0),
    ("affiliate", 0), ("other_owners", 0), ("services", 0), ("honest_processor", 0),
)
_CREDIT_OPENING = (
    ("pool", 200), ("reserve", 5), ("buyer", 120), ("borrower", 0),
    ("member", 0), ("settlement", 0),
)
_LINE_LIMIT = 120
_DRAW = 100


class _Ledger:
    def __init__(self, cr_opening, titles=()):
        self.balances = {_CR: dict(cr_opening)}
        if titles:
            self.balances[_COLLATERAL] = dict(titles)

    def transfer(self, source, target, amount, asset=_CR):
        balances = self.balances[asset]
        if type(amount) is not int or not 0 < amount <= balances[source]:
            raise ValueError("transfer must be a positive funded integer")
        balances[source] -= amount
        balances[target] += amount
        return {"asset": asset, "from": source, "to": target, "amount": amount}

    def snapshot(self):
        return {
            "balances": {asset: accounts.copy() for asset, accounts in self.balances.items()},
            "totals_by_asset": {
                asset: sum(accounts.values()) for asset, accounts in self.balances.items()
            },
        }


def _manufactured_actions(ownership, *, affiliate_controlled=False,
                          standing_subsidy=0, incremental_subsidy=0):
    ledger = _Ledger(_ACTION_OPENING)
    before = ledger.snapshot()
    fees = _ACTIONS * _FEE
    direct = fees * _DIRECT_PERCENT // 100
    pooled = fees - direct
    receipts = [
        ledger.transfer("processor", "action_pool", fees),
        ledger.transfer("action_pool", "processor", direct),
        ledger.transfer("processor", "services", _OPERATING_COST),
    ]
    payouts = {owner: pooled * percent // 100 for owner, percent in ownership}
    for owner, amount in payouts.items():
        if amount:
            receipts.append(ledger.transfer("action_pool", owner, amount))

    for amount in (standing_subsidy, incremental_subsidy):
        if amount:
            receipts.append(ledger.transfer("sponsor", "processor", amount))

    counterfactual = _Ledger(_ACTION_OPENING)
    if standing_subsidy:
        counterfactual.transfer("sponsor", "processor", standing_subsidy)
    after = ledger.snapshot()
    without_actions = counterfactual.snapshot()
    processor_net = (
        after["balances"][_CR]["processor"] - without_actions["balances"][_CR]["processor"]
    )
    reported_ownership = dict(ownership)["processor"]
    affiliate_ownership = dict(ownership)["affiliate"] if affiliate_controlled else 0
    return {
        "before": before,
        "after": after,
        "without_manufacture": without_actions,
        "receipts": receipts,
        "fees": fees,
        "direct": direct,
        "pooled": pooled,
        "pool_payouts": payouts,
        "operating_cost": _OPERATING_COST,
        "reported_ownership_percent": reported_ownership,
        "effective_ownership_percent": reported_ownership + affiliate_ownership,
        "standing_subsidy": standing_subsidy,
        "incremental_subsidy": incremental_subsidy,
        "processor_net": processor_net,
        "coalition_net": processor_net + (payouts["affiliate"] if affiliate_controlled else 0),
    }


def _reward_allocation(order):
    ledger = _Ledger(_ACTION_OPENING)
    before = ledger.snapshot()
    claims = dict(_REWARD_CLAIMS)
    remaining = _REWARD_BUDGET
    paid = {}
    receipts = []
    for claimant in order:
        paid[claimant] = min(claims[claimant], remaining)
        if paid[claimant]:
            receipts.append(ledger.transfer("sponsor", claimant, paid[claimant]))
        remaining -= paid[claimant]
    return {
        "before": before,
        "after": ledger.snapshot(),
        "order": list(order),
        "paid": paid,
        "honest_shortfall": claims["honest_processor"] - paid["honest_processor"],
        "receipts": receipts,
    }


def _example_3():
    baseline = (("processor", 1), ("affiliate", 0), ("other_owners", 99))
    concentrated = (("processor", 50), ("affiliate", 0), ("other_owners", 50))
    hidden_affiliate = (("processor", 1), ("affiliate", 49), ("other_owners", 50))
    return {
        "inputs": {
            "actions": _ACTIONS, "fee_per_action": _FEE,
            "direct_percent": _DIRECT_PERCENT, "reward_budget": _REWARD_BUDGET,
            "reward_claims": dict(_REWARD_CLAIMS),
        },
        "baseline": _manufactured_actions(baseline),
        "concentrated": _manufactured_actions(concentrated),
        "hidden_affiliate": _manufactured_actions(hidden_affiliate, affiliate_controlled=True),
        "zero_subsidy": _manufactured_actions(baseline, incremental_subsidy=0),
        "standing_subsidy": _manufactured_actions(baseline, standing_subsidy=219),
        "break_even_subsidy": _manufactured_actions(baseline, incremental_subsidy=218),
        "incremental_subsidy": _manufactured_actions(baseline, incremental_subsidy=219),
        "reward_starvation": {
            "honest_first": _reward_allocation(("honest_processor", "processor")),
            "manufactured_first": _reward_allocation(("processor", "honest_processor")),
        },
    }


class _Loan:
    def __init__(self):
        self.ledger = _Ledger(_CREDIT_OPENING, (("borrower", 1), ("buyer", 0)))
        self.limit = 0
        self.due = 0
        self.pledged_to = None

    def snapshot(self):
        ledger = self.ledger.snapshot()
        cr = ledger["balances"][_CR]
        undrawn = self.limit - self.due
        return {
            **ledger,
            "pool_cash": cr["pool"],
            "principal_due": self.due,
            "line_limit": self.limit,
            "committed_undrawn": undrawn,
            "unrestricted": cr["pool"] - undrawn,
            "reserve_cash": cr["reserve"],
            "pledged_to": self.pledged_to,
        }

    def pledge(self, line, limit):
        if type(limit) is not int or limit <= 0:
            return {"accepted": False, "reason": "invalid_pledge_limit"}
        if self.pledged_to is not None:
            return {"accepted": False, "reason": "collateral_already_pledged"}
        if limit > self.snapshot()["unrestricted"]:
            return {"accepted": False, "reason": "insufficient_unrestricted_cash"}
        self.pledged_to = line
        self.limit = limit
        return {"accepted": True, "line": line, "limit": limit, "asset": _COLLATERAL}

    def draw(self, amount):
        if amount > self.limit - self.due:
            return {"accepted": False, "reason": "draw_exceeds_undrawn_commitment"}
        transfer = self.ledger.transfer("pool", "borrower", amount)
        self.due += amount
        return {"accepted": True, "transfer": transfer}

    def offline_sale(self):
        reason = "collateral_pledged" if self.pledged_to is not None else "offline_authority_required"
        return {"accepted": False, "reason": reason}

    def withdraw(self, amount):
        unrestricted = self.snapshot()["unrestricted"]
        if amount > unrestricted:
            return {
                "accepted": False, "reason": "insufficient_unrestricted_cash",
                "requested": amount, "shortfall": amount - unrestricted,
            }
        return {"accepted": True, "transfer": self.ledger.transfer("pool", "member", amount)}

    def close(self):
        self.limit = 0
        self.due = 0
        self.pledged_to = None

    def repay(self):
        receipt = self.ledger.transfer("borrower", "pool", self.due)
        self.close()
        return receipt


def _drawn_loan():
    loan = _Loan()
    before = loan.snapshot()
    pledge = loan.pledge("cedar-line", _LINE_LIMIT)
    draw = loan.draw(_DRAW)
    return loan, before, pledge, draw


def _example_4():
    loan, before, pledge, draw = _drawn_loan()
    after_draw = loan.snapshot()
    rejected = {
        "double_pledge": loan.pledge("second-line", 50),
        "offline_sale": loan.offline_sale(),
        "withdrawal": loan.withdraw(81),
    }
    after_rejections = loan.snapshot()
    withdrawal = loan.withdraw(80)
    after_withdrawal = loan.snapshot()
    repayment = loan.repay()
    return {
        "before": before, "pledge": pledge, "draw": draw, "after_draw": after_draw,
        "rejected": rejected, "after_rejections": after_rejections, "withdrawal": withdrawal,
        "after_withdrawal": after_withdrawal, "repayment": repayment, "after_repayment": loan.snapshot(),
    }


def _default(net_proceeds):
    loan, initial, pledge, draw = _drawn_loan()
    before = loan.snapshot()
    ledger = loan.ledger
    borrower_surplus = max(0, net_proceeds - loan.due)
    proceeds_to_pool = min(net_proceeds, loan.due)
    reserve_applied = min(loan.due - proceeds_to_pool, before["reserve_cash"])
    lender_loss = loan.due - proceeds_to_pool - reserve_applied

    receipts = [
        ledger.transfer("buyer", "settlement", net_proceeds),
        ledger.transfer("borrower", "buyer", 1, _COLLATERAL),
        ledger.transfer("settlement", "pool", proceeds_to_pool),
    ]
    if borrower_surplus:
        receipts.append(ledger.transfer("settlement", "borrower", borrower_surplus))
    if reserve_applied:
        receipts.append(ledger.transfer("reserve", "pool", reserve_applied))
    loan.close()
    return {
        "initial": initial, "pledge": pledge, "draw": draw, "before": before, "after": loan.snapshot(),
        "net_proceeds": net_proceeds, "proceeds_to_pool": proceeds_to_pool,
        "borrower_surplus": borrower_surplus, "reserve_applied": reserve_applied,
        "lender_loss": lender_loss, "receipts": receipts,
    }


def run() -> dict:
    """Return fresh JSON-safe evidence for station examples 3 through 5."""
    return {
        "example_3": _example_3(),
        "example_4": _example_4(),
        "example_5": {"net_112": _default(112), "net_85": _default(85)},
    }
