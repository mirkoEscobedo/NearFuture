"""Checks on the combined, user-visible experiment results."""

import json
import unittest

import market


class ShipmentTests(unittest.TestCase):
    def test_delivery_is_paid_after_transport_and_hazard_only(self):
        shipment = market.run()["physical_cargo"]
        frames = shipment["snapshots"]
        self.assertEqual([frame["tick"] for frame in frames], [19, 20, 22, 24])
        # Five units at two, plus two for freight. One is lost en route.
        for frame in frames:
            cash = frame["game_credits"]
            self.assertEqual(sum(cash.values()), 28)
            self.assertGreaterEqual(min(cash.values()), 0)
            self.assertEqual(sum(frame[k] for k in ("Aster", "Kite_in_transit", "Brim", "lost")), 5)
            if frame["tick"] < 24:
                self.assertEqual((cash["Brim"], frame["Brim"]), (16, 0))
        self.assertEqual([f["game_credits"]["Kite"] for f in frames], [12, 0, 0, 16])
        self.assertEqual(frames[-1]["Brim"], 4)
        self.assertEqual(frames[-1]["lost"], 1)
        self.assertEqual(shipment["delivery_receipt"]["merchant_net_game_credits"], 4 * 4 - 5 * 2 - 2)
        self.assertEqual(shipment["network_cr"]["before"], shipment["network_cr"]["after"])
        self.assertNotEqual(shipment["stations"]["Aster"]["faction"], shipment["stations"]["Brim"]["faction"])


class CombinedTests(unittest.TestCase):
    def test_exact_paired_fill_and_independent_fee_boundary(self):
        from dataclasses import replace
        results = market.run()
        # Exhaust all 11 feasible user splits independently of the two-route policy.
        costs = [n * 98 + (10 - n) * 100 for n in range(11)]
        for label in ("protected_on", "protected_off"):
            trial = results["trials"][label]
            self.assertEqual(trial["after"]["balances_by_asset"]["CR"]["user"], 1000 - min(costs))
        for cost in range(32):
            with self.subTest(cost=cost):
                case = market._trial(results["user_only_reference"],
                                     market=replace(market.MARKET, fees=cost), kite_cr=1031)
                cash = case["after"]["balances_by_asset"]["CR"]
                self.assertEqual(cash["pool"], max(30 - cost, 0))
                self.assertEqual(cash["fees"], cost if cost < 30 else 0)
                self.assertEqual(cash["user"], 20)

    def test_report_contains_separate_trials_and_no_fractional_amounts(self):
        from compare import compare
        report = compare()
        self.assertEqual(report, json.loads(json.dumps(report, allow_nan=False)))
        def check(value):
            if isinstance(value, dict):
                for v in value.values():
                    check(v)
            elif isinstance(value, list):
                for v in value:
                    check(v)
            else:
                self.assertNotIsInstance(value, float)
        check(report)
        reward = report["market"]["trials"]["protected_on"]["capture"]["receipt"]
        fees = report["credit"]["example_3"]["baseline"]
        self.assertEqual(reward["pool_credit_cr"], 25)
        self.assertEqual(fees["pooled"], 200)
        self.assertEqual(fees["processor_net"], -218)
        self.assertEqual(report["history"]["after"]["totals_by_asset"]["aster-cr"], 115)


    def test_retired_writer_and_earlier_quote_are_independent_refusals(self):
        import history
        result = history.run()
        change = result["handoff"]
        self.assertEqual(change["retired_writer"]["reason"], "wrong_authority")
        self.assertEqual(change["old_view"]["station"]["reason"], "wrong_authority")
        self.assertEqual(change["old_view"]["solo_state"], {"waypoint": "Aster arrival"})
        self.assertEqual(change["delayed_quote"]["reason"], "stale_quote")
        self.assertEqual(change["original_receipt"], result["after"]["history"][0])
        before, after = change["before_new_spend"], change["after"]
        self.assertEqual(before["fence"], "aster-authority-2")
        self.assertEqual(before["history"], result["after"]["history"])
        self.assertEqual(before["balances"], result["after"]["balances"])
        self.assertEqual(change["fresh"]["revision"], 3)
        self.assertEqual(after["history"], before["history"] + [change["fresh"]])
        self.assertEqual(after["balances"]["aster-coolant"], {"station": 7, "merchant": 4})
        self.assertEqual(after["balances"]["aster-cr"], {"station": 10, "merchant": 105})
        self.assertEqual(after["totals_by_asset"], {"aster-coolant": 11, "aster-cr": 115})
