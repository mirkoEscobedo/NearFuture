"""Independent numerical expectations for the station credit fixtures."""

import json
import unittest

import credit


class CreditExamples(unittest.TestCase):
    def setUp(self):
        self.results = credit.run()

    def check_ledger(self, snapshot, totals):
        self.assertEqual(snapshot["totals_by_asset"], totals)
        self.assertEqual(set(snapshot["balances"]), set(totals))
        for asset, expected in totals.items():
            balances = snapshot["balances"][asset].values()
            self.assertTrue(all(type(value) is int and value >= 0 for value in balances))
            self.assertEqual(sum(balances), expected)

    def test_action_split_and_ownership(self):
        actions = self.results["example_3"]
        self.assertEqual((actions["inputs"]["actions"], actions["inputs"]["fee_per_action"]),
                         (1_000, 1))
        cases = {
            "baseline": (1, 1, 2, 0, 198, -218, -218),
            "concentrated": (50, 50, 100, 0, 100, -120, -120),
            "hidden_affiliate": (1, 50, 2, 98, 100, -218, -120),
        }
        for name, expected in cases.items():
            with self.subTest(name=name):
                trial = actions[name]
                self.assertEqual(trial["before"], actions["baseline"]["before"])
                self.assertEqual((trial["fees"], trial["direct"], trial["pooled"],
                                  trial["operating_cost"]), (1_000, 800, 200, 20))
                payouts = trial["pool_payouts"]
                self.assertEqual(
                    (trial["reported_ownership_percent"], trial["effective_ownership_percent"],
                     payouts["processor"], payouts["affiliate"], payouts["other_owners"],
                     trial["processor_net"], trial["coalition_net"]),
                    expected,
                )
                balances = trial["after"]["balances"]["CR"]
                self.assertEqual((balances["action_pool"], balances["services"]), (0, 20))
                self.assertEqual(balances["processor"], 1_020 + expected[5])
                self.assertEqual(balances["affiliate"], expected[3])
                self.assertEqual(balances["other_owners"], expected[4])
                for phase in ("before", "after", "without_manufacture"):
                    self.check_ledger(trial[phase], {"CR": 1_320})

    def test_subsidy_is_incremental_to_manufacture(self):
        actions = self.results["example_3"]
        expected = {
            "zero_subsidy": (0, 0, 802, 1_020, 300, -218),
            "standing_subsidy": (219, 0, 1_021, 1_239, 81, -218),
            "break_even_subsidy": (0, 218, 1_020, 1_020, 82, 0),
            "incremental_subsidy": (0, 219, 1_021, 1_020, 81, 1),
        }
        for name, outcome in expected.items():
            with self.subTest(name=name):
                trial = actions[name]
                self.assertEqual(trial["before"], actions["baseline"]["before"])
                balances = trial["after"]["balances"]["CR"]
                counterfactual = trial["without_manufacture"]["balances"]["CR"]
                self.assertEqual(
                    (trial["standing_subsidy"], trial["incremental_subsidy"],
                     balances["processor"], counterfactual["processor"], balances["sponsor"],
                     trial["coalition_net"]),
                    outcome,
                )
                for phase in ("before", "after", "without_manufacture"):
                    self.check_ledger(trial[phase], {"CR": 1_320})

    def test_reward_starvation_with_identical_claims(self):
        actions = self.results["example_3"]
        self.assertEqual(actions["inputs"]["reward_claims"],
                         {"honest_processor": 100, "processor": 100})
        self.assertEqual(actions["inputs"]["reward_budget"], 100)
        rewards = actions["reward_starvation"]
        self.assertEqual(rewards["honest_first"]["before"], rewards["manufactured_first"]["before"])
        for name, honest, manufactured, shortfall in (
            ("honest_first", 100, 0, 0), ("manufactured_first", 0, 100, 100)
        ):
            with self.subTest(name=name):
                trial = rewards[name]
                self.assertEqual(trial["paid"], {"honest_processor": honest, "processor": manufactured})
                self.assertEqual(trial["honest_shortfall"], shortfall)
                balances = trial["after"]["balances"]["CR"]
                self.assertEqual((balances["honest_processor"], balances["processor"],
                                  balances["sponsor"]), (honest, 1_020 + manufactured, 200))
                self.check_ledger(trial["after"], {"CR": 1_320})

    def test_credit_encumbrance_liquidity_and_repayment(self):
        loan = self.results["example_4"]
        expected = {
            "before": (200, 0, 200, 0, 5, None, 0, 0),
            "after_draw": (100, 20, 80, 100, 5, "cedar-line", 100, 0),
            "after_withdrawal": (20, 20, 0, 100, 5, "cedar-line", 100, 80),
            "after_repayment": (120, 0, 120, 0, 5, None, 0, 80),
        }
        for phase, outcome in expected.items():
            with self.subTest(phase=phase):
                snapshot = loan[phase]
                cr = snapshot["balances"]["CR"]
                self.assertEqual(
                    (snapshot["pool_cash"], snapshot["committed_undrawn"],
                     snapshot["unrestricted"], snapshot["principal_due"], snapshot["reserve_cash"],
                     snapshot["pledged_to"], cr["borrower"], cr["member"]),
                    outcome,
                )
                self.assertEqual(snapshot["balances"]["cedar-warehouse-title"],
                                 {"borrower": 1, "buyer": 0})
                self.check_ledger(snapshot, {"CR": 325, "cedar-warehouse-title": 1})
        self.assertEqual(loan["pledge"]["limit"], 120)
        self.assertEqual(loan["after_rejections"], loan["after_draw"])
        self.assertEqual(loan["rejected"], {
            "double_pledge": {"accepted": False, "reason": "collateral_already_pledged"},
            "offline_sale": {"accepted": False, "reason": "collateral_pledged"},
            "withdrawal": {"accepted": False, "reason": "insufficient_unrestricted_cash",
                           "requested": 81, "shortfall": 1},
        })
        self.assertEqual(loan["repayment"], {"asset": "CR", "from": "borrower",
                                             "to": "pool", "amount": 100})

    def test_nonrecourse_defaults(self):
        defaults = self.results["example_5"]
        cases = {
            "net_112": ((112, 100, 12, 0, 0), (200, 5, 112, 8, 0), [112, 1, 100, 12]),
            "net_85": ((85, 85, 0, 5, 10), (190, 0, 100, 35, 0), [85, 1, 85, 5]),
        }
        for name, (distribution, cr_balances, payments) in cases.items():
            with self.subTest(name=name):
                trial = defaults[name]
                self.assertEqual(trial["before"], self.results["example_4"]["after_draw"])
                self.assertEqual(
                    (trial["net_proceeds"], trial["proceeds_to_pool"], trial["borrower_surplus"],
                     trial["reserve_applied"], trial["lender_loss"]),
                    distribution,
                )
                after = trial["after"]
                cr = after["balances"]["CR"]
                self.assertEqual((cr["pool"], cr["reserve"], cr["borrower"], cr["buyer"],
                                  cr["settlement"]), cr_balances)
                self.assertEqual((after["principal_due"], after["line_limit"],
                                  after["pledged_to"]), (0, 0, None))
                self.assertEqual(after["balances"]["cedar-warehouse-title"],
                                 {"borrower": 0, "buyer": 1})
                self.assertEqual([receipt["amount"] for receipt in trial["receipts"]], payments)
                for phase in ("initial", "before", "after"):
                    self.check_ledger(trial[phase], {"CR": 325, "cedar-warehouse-title": 1})

    def test_output_is_deterministic_json(self):
        encoded = json.dumps(self.results, allow_nan=False)
        self.assertEqual(json.loads(encoded), self.results)
        self.assertEqual(json.dumps(credit.run(), allow_nan=False), encoded)


class PledgeLimits(unittest.TestCase):
    def test_invalid_limit_rejects_without_mutating_the_loan(self):
        for limit in (-40, -1, 0, False, True, 1.0, "120", None):
            with self.subTest(limit=limit):
                loan = credit._Loan()
                before = loan.snapshot()
                self.assertEqual(loan.pledge("invalid-line", limit), {
                    "accepted": False, "reason": "invalid_pledge_limit",
                })
                self.assertEqual(loan.snapshot(), before)
                self.assertTrue(loan.pledge("legitimate-line", 120)["accepted"])

    def test_positive_limits_commit_cash_through_the_available_boundary(self):
        for limit, unrestricted in ((1, 199), (120, 80), (200, 0)):
            with self.subTest(limit=limit):
                loan = credit._Loan()
                before = loan.snapshot()
                self.assertEqual(loan.pledge("cedar-line", limit), {
                    "accepted": True, "line": "cedar-line", "limit": limit,
                    "asset": "cedar-warehouse-title",
                })
                expected = {
                    **before,
                    "line_limit": limit,
                    "committed_undrawn": limit,
                    "unrestricted": unrestricted,
                    "pledged_to": "cedar-line",
                }
                self.assertEqual(loan.snapshot(), expected)
                self.assertEqual(loan.pledge("second-line", 201), {
                    "accepted": False, "reason": "collateral_already_pledged",
                })
                self.assertEqual(loan.snapshot(), expected)

    def test_positive_limit_above_available_cash_does_not_commit(self):
        loan = credit._Loan()
        before = loan.snapshot()
        self.assertEqual(loan.pledge("over-limit", 201), {
            "accepted": False, "reason": "insufficient_unrestricted_cash",
        })
        self.assertEqual(loan.snapshot(), before)
        self.assertTrue(loan.pledge("at-limit", 200)["accepted"])
