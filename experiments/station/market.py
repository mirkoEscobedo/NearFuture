"""Fictional Aster market, with integer accounting and isolated cargo transit."""

import json
from pathlib import Path
from dataclasses import dataclass, replace


@dataclass(frozen=True)
class Right:
    station: str = "Aster"
    terms: str = "counter-v1"

    @property
    def asset(self):
        return f"ore_right@{self.station}:{self.terms}"


@dataclass(frozen=True)
class Market:
    asks: tuple[tuple[int, int], ...] = ((10, 100),)
    bids: tuple[tuple[int, int], ...] = ((10, 103),)
    ask_right: Right = Right()
    bid_right: Right = Right()
    expires_at: int = 12
    fees: int = 5
    bridge: bool = False


@dataclass(frozen=True)
class State:
    balances: dict
    receipts: dict


ASTER = Right()
BRIM = Right("Brim")
MARKET = Market()
DEMAND = 10
USER_DEPTH = ((10, 98),)
NOW = 10
CAPTURE_ID = "aster-residual-1"
# Separate quoted lots, held by the same fictional miners.
STARTING = (
    ("user", "CR", 1_000),
    ("miners", ASTER.asset, 20),
    ("Kite", "CR", 1_005),
    ("buyer", "CR", 1_030),
    ("pool", "CR", 0),
    ("fees", "CR", 0),
)


def _starting(kite_cr=1_005, buyer_cr=1_030):
    balances = {(actor, asset): amount for actor, asset, amount in STARTING}
    balances["Kite", "CR"] = kite_cr
    balances["buyer", "CR"] = buyer_cr
    return State(balances, {})


def _post(balances, transfers):
    posted = balances.copy()
    for asset, sender, recipient, amount in transfers:
        source, destination = (sender, asset), (recipient, asset)
        if type(amount) is not int or amount <= 0 or posted.get(source, 0) < amount:
            return None
        posted[source] -= amount
        posted[destination] = posted.get(destination, 0) + amount
    return posted


def _snapshot(state):
    by_asset = {}
    totals = {}
    for (actor, asset), amount in sorted(state.balances.items()):
        by_asset.setdefault(asset, {})[actor] = amount
        totals[asset] = totals.get(asset, 0) + amount
    return {"balances_by_asset": by_asset, "totals_by_asset": totals}


def _fill(levels, quantity):
    filled = []
    remaining = quantity
    for available, unit_price in levels:
        count = min(available, remaining)
        if count:
            filled.append({"units": count, "unit_price_cr": unit_price})
            remaining -= count
    return {
        "levels": filled,
        "units": quantity - remaining,
        "shortfall": remaining,
        "total_cr": sum(level["units"] * level["unit_price_cr"] for level in filled),
    }


def _best_route():
    # Bound the comparison to the two eligible user lots, irrespective of rewards.
    choices = {"miners_first": MARKET.asks, "user_only": USER_DEPTH}
    fills = {route: _fill(levels, DEMAND) for route, levels in choices.items()}
    return min(fills, key=lambda route: (
        fills[route]["shortfall"], fills[route]["total_cr"], route,
    ))


def _user_fill(state, route):
    levels = USER_DEPTH if route == "user_only" else MARKET.asks
    fill = _fill(levels, DEMAND)
    transfers = (
        ("CR", "user", "miners", fill["total_cr"]),
        (ASTER.asset, "miners", "user", fill["units"]),
    )
    receipt = {"id": "aster-user-1", "route": route, "asset": ASTER.asset, **fill}
    return replace(state, balances=_post(state.balances, transfers)), receipt


def _reject(state, reason, **details):
    return state, {"status": "rejected", "reason": reason, **details}


def _capture(state, market, enabled, user_fill, reference, now=NOW):
    fingerprint = (market, enabled, json.dumps(user_fill, sort_keys=True))
    if CAPTURE_ID in state.receipts:
        original_fingerprint, receipt = state.receipts[CAPTURE_ID]
        if original_fingerprint != fingerprint:
            return _reject(state, "receipt_conflict")
        return state, {"status": "replayed", "receipt": receipt}
    if not enabled:
        return state, {"status": "skipped", "reason": "capture_disabled"}
    if (
        user_fill["units"] != reference["units"]
        or user_fill["total_cr"] > reference["total_cr"]
    ):
        return _reject(state, "user_fill_worse_than_reference")
    if market is None:
        return _reject(state, "missing_market")
    if (type(market.fees) is not int or market.fees < 0
            or any(type(n) is not int or n <= 0
                   for level in market.asks + market.bids for n in level)):
        return _reject(state, "invalid_quote")
    if now > market.expires_at:
        return _reject(state, "stale_quote")
    if market.bridge:
        return _reject(state, "bridge_required")
    if market.ask_right.station != market.bid_right.station:
        return _reject(state, "mismatched_station")
    if market.ask_right.terms != market.bid_right.terms:
        return _reject(state, "mismatched_terms")

    buy, sell = _fill(market.asks, DEMAND), _fill(market.bids, DEMAND)
    if buy["shortfall"] or sell["shortfall"]:
        return _reject(
            state, "missing_depth",
            ask_shortfall=buy["shortfall"], bid_shortfall=sell["shortfall"],
        )
    gross = sell["total_cr"] - buy["total_cr"]
    net = gross - market.fees
    spread = {"gross_cr": gross, "fees_cr": market.fees, "net_cr": net}
    if net <= 0:
        return _reject(state, "nonpositive_spread", **spread)
    if state.balances.get(("Kite", "CR"), 0) < buy["total_cr"] + market.fees:
        return _reject(state, "insufficient_kite_funding", **spread)

    asset = market.ask_right.asset
    transfers = (
        ("CR", "Kite", "miners", buy["total_cr"]),
        (asset, "miners", "Kite", buy["units"]),
        *([("CR", "Kite", "fees", market.fees)] if market.fees else []),
        ("CR", "buyer", "Kite", sell["total_cr"]),
        (asset, "Kite", "buyer", sell["units"]),
        ("CR", "Kite", "pool", net),
    )
    posted = _post(state.balances, transfers)
    if posted is None:
        return _reject(state, "insufficient_settlement_funding", **spread)
    receipt = {
        "id": CAPTURE_ID, "asset": asset, "merchant": "Kite",
        "buy": buy, "sell": sell, **spread,
        "pool_credit_cr": net,
        "pool_funding": "realized_residual_trade_proceeds",
        "minted_cr": 0,
    }
    committed = State(posted, {**state.receipts, CAPTURE_ID: (fingerprint, receipt)})
    return committed, {"status": "committed", "receipt": receipt}


def _trial(reference, *, enabled=True, route=None, market=MARKET,
           now=NOW, kite_cr=1_005, buyer_cr=1_030, check_replay=False):
    if route is None:
        route = _best_route()
    before = _starting(kite_cr, buyer_cr)
    after_user, user_fill = _user_fill(before, route)
    # The ordinary route has used the 100 CR lot. The 98 CR lot is user-only.
    if route == "miners_first" and market is not None:
        market = replace(market, asks=())
    after, outcome = _capture(after_user, market, enabled, user_fill, reference, now)
    trial = {
        "capture_enabled": enabled,
        "demand_units": DEMAND,
        "tick": now,
        "residual_quote": None if market is None else {
            "ask_depth": [list(level) for level in market.asks],
            "bid_depth": [list(level) for level in market.bids],
            "ask_asset": market.ask_right.asset,
            "bid_asset": market.bid_right.asset,
            "expires_at_tick": market.expires_at,
            "fees_cr": market.fees,
            "bridge_required": market.bridge,
        },
        "user_fill": user_fill,
        "user_saving_vs_miners_first_cr": DEMAND * MARKET.asks[0][1] - user_fill["total_cr"],
        "capture": outcome,
        "before": _snapshot(before),
        "after_user": _snapshot(after_user),
        "after": _snapshot(after),
        "committed_residual_receipts": len(after.receipts),
    }
    if check_replay:
        retry, replay = _capture(after, market, enabled, user_fill, reference, now + 10)
        conflict, rejected = _capture(
            retry, replace(market, fees=market.fees + 1), enabled, user_fill, reference,
        )
        trial["lost_confirmation"] = {
            "retry_at_tick": now + 10,
            "replay": replay,
            "conflicting_retry": rejected,
            "after_retry": _snapshot(retry),
            "after_conflict": _snapshot(conflict),
            "committed_residual_receipts": len(conflict.receipts),
        }
    return trial


def _cargo():
    # Physical goods use a separate price sheet and local game balances.
    data = json.loads(Path(__file__).with_name("stations.json").read_text(encoding="utf-8"))
    stations, shipment = data["stations"], data["shipment"]
    origin, _, destination = shipment["route"]
    merchant = shipment["merchant"]
    depart, duration = shipment["depart_tick"], shipment["travel_ticks"]
    loaded, risk = shipment["loaded"], shipment["risk"]
    lost = risk["loss_on_hit"] if risk["roll"] < risk["loss_below"] else 0
    delivered = loaded - lost
    purchase = loaded * stations[origin]["ore_price"]
    sale = delivered * stations[destination]["ore_price"]
    cost = shipment["transport_cost"]
    opening = data["starting_game_credits"]
    if (duration < 2 or not 0 <= lost <= loaded or opening[merchant] < purchase + cost
            or opening[destination] < sale):
        raise ValueError("invalid or unfunded shipment")
    transit = opening.copy()
    transit[merchant] -= purchase + cost
    transit[origin] += purchase
    transit["carrier"] += cost
    closed = transit.copy()
    closed[destination] -= sale
    closed[merchant] += sale
    hazard = depart + duration // 2
    cargo = (
        (depart - 1, loaded, 0, 0, 0, opening),
        (depart, 0, loaded, 0, 0, transit),
        (hazard, 0, delivered, 0, lost, transit),
        (depart + duration, 0, 0, delivered, lost, closed),
    )
    snapshots = [
        {"tick": tick, origin: start, f"{merchant}_in_transit": carried,
         destination: end, "lost": loss, "accounted_units": start + carried + end + loss,
         "game_credits": dict(balances)}
        for tick, start, carried, end, loss, balances in cargo
    ]
    return {
        "asset": "physical_ore", "stations": stations, "shipper": merchant,
        "route": shipment["route"], "elapsed_ticks": duration,
        "risk": {"tick": hazard, "roll": risk["roll"], "loss_below": risk["loss_below"],
                 "units_lost_on_hit": risk["loss_on_hit"]},
        "snapshots": snapshots, "delivered_units": delivered,
        "network_redemption": {"held_asset": Right(origin).asset,
                               "requested_asset": Right(destination).asset,
                               "status": "rejected", "reason": "wrong_redemption_station"},
        "network_cr": {"before": {merchant: 40}, "after": {merchant: 40}},
        "game_credits": {"before": opening, "after": closed},
        "delivery_receipt": {"tick": depart + duration, "units": delivered,
                             "purchase": purchase, "transport": cost, "sale": sale,
                             "merchant_net_game_credits": sale - purchase - cost},
    }


def run() -> dict:
    """Return independent trials, including a committed receipt and physical delivery."""
    _, reference = _user_fill(_starting(), _best_route())
    return {
        "user_only_reference": reference,
        "trials": {
            "protected_off": _trial(reference, enabled=False),
            "protected_on": _trial(reference, check_replay=True),
            "ordinary_off": _trial(reference, enabled=False, route="miners_first"),
            "ordinary_on": _trial(reference, route="miners_first"),
            "missing_market": _trial(reference, market=None),
            "missing_ask_depth": _trial(reference, market=replace(MARKET, asks=((9, 100),))),
            "missing_bid_depth": _trial(reference, market=replace(MARKET, bids=((9, 103),))),
            "stale_quote": _trial(reference, now=MARKET.expires_at + 1),
            "fees_equal_spread": _trial(reference, market=replace(MARKET, fees=30), kite_cr=1_030),
            "fees_above_spread": _trial(reference, market=replace(MARKET, fees=31), kite_cr=1_031),
            "bridge": _trial(reference, market=replace(MARKET, bridge=True)),
            "mismatched_station": _trial(reference, market=replace(MARKET, bid_right=BRIM)),
            "mismatched_terms": _trial(
                reference, market=replace(MARKET, bid_right=Right(terms="counter-v2")),
            ),
            "short_kite_funding": _trial(reference, kite_cr=1_004),
            "short_buyer_funding": _trial(reference, buyer_cr=1_029),
            "split_depth": _trial(
                reference, market=replace(MARKET, asks=((6, 100), (4, 101))), kite_cr=1_009,
            ),
        },
        "physical_cargo": _cargo(),
    }
