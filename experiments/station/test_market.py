"""Independent expectations for the fictional Aster market examples."""

import json
import unittest

from market import run


class MarketExamples(unittest.TestCase):
    def setUp(self):
        self.result = run()
        self.trials = self.result["trials"]

    def test_paired_demand_user_only_reference_and_ordering(self):
        reference = self.result["user_only_reference"]
        self.assertEqual((reference["units"], reference["total_cr"]), (10, 980))
        self.assertEqual(reference["levels"], [{"units": 10, "unit_price_cr": 98}])
        for name, trial in self.trials.items():
            with self.subTest(name=name):
                self.assertEqual(trial["demand_units"], 10)
                fill = trial["user_fill"]
                self.assertEqual((fill["units"], fill["shortfall"]), (10, 0))
                user_cr = trial["after_user"]["balances_by_asset"]["CR"]
                if name in ("ordinary_off", "ordinary_on"):
                    self.assertEqual(fill["levels"], [{"units": 10, "unit_price_cr": 100}])
                    self.assertEqual(fill["total_cr"], 1_000)
                    self.assertEqual(user_cr["miners"], 1_000)
                    self.assertEqual(user_cr["user"], 0)
                    self.assertEqual(trial["user_saving_vs_miners_first_cr"], 0)
                    self.assertEqual(trial["residual_quote"]["ask_depth"], [])
                else:
                    self.assertEqual(fill, reference)
                    self.assertEqual(user_cr["miners"], 980)
                    self.assertEqual(user_cr["user"], 20)
                    self.assertEqual(trial["user_saving_vs_miners_first_cr"], 20)

    def test_baseline_reward_is_funded_by_the_residual_trade(self):
        trial = self.trials["protected_on"]
        self.assertEqual(trial["capture"]["status"], "committed")
        receipt = trial["capture"]["receipt"]
        self.assertEqual(receipt["buy"]["levels"], [{"units": 10, "unit_price_cr": 100}])
        self.assertEqual(receipt["sell"]["levels"], [{"units": 10, "unit_price_cr": 103}])
        self.assertEqual((receipt["buy"]["total_cr"], receipt["sell"]["total_cr"]), (1_000, 1_030))
        self.assertEqual((receipt["gross_cr"], receipt["fees_cr"], receipt["net_cr"]), (30, 5, 25))
        self.assertEqual(receipt["pool_credit_cr"], 25)
        self.assertEqual(receipt["pool_funding"], "realized_residual_trade_proceeds")
        self.assertEqual(receipt["minted_cr"], 0)

        before = trial["after_user"]["balances_by_asset"]
        after = trial["after"]["balances_by_asset"]
        self.assertEqual(before["CR"]["pool"], 0)
        self.assertEqual(after["CR"], {
            "user": 20, "miners": 1_980, "Kite": 1_005, "buyer": 0, "pool": 25, "fees": 5,
        })
        asset = "ore_right@Aster:counter-v1"
        self.assertEqual(before[asset], {"miners": 10, "user": 10})
        self.assertEqual(after[asset], {"Kite": 0, "buyer": 10, "miners": 0, "user": 10})
        self.assertEqual(trial["after"]["totals_by_asset"], {"CR": 3_035, asset: 20})
        self.assertEqual(trial["committed_residual_receipts"], 1)

    def test_skipped_and_rejected_variants_leave_only_the_user_fill(self):
        expected = {
            "protected_off": ("skipped", "capture_disabled"),
            "ordinary_off": ("skipped", "capture_disabled"),
            "ordinary_on": ("rejected", "user_fill_worse_than_reference"),
            "missing_market": ("rejected", "missing_market"),
            "missing_ask_depth": ("rejected", "missing_depth"),
            "missing_bid_depth": ("rejected", "missing_depth"),
            "stale_quote": ("rejected", "stale_quote"),
            "fees_equal_spread": ("rejected", "nonpositive_spread"),
            "fees_above_spread": ("rejected", "nonpositive_spread"),
            "bridge": ("rejected", "bridge_required"),
            "mismatched_station": ("rejected", "mismatched_station"),
            "mismatched_terms": ("rejected", "mismatched_terms"),
            "short_kite_funding": ("rejected", "insufficient_kite_funding"),
            "short_buyer_funding": ("rejected", "insufficient_settlement_funding"),
        }
        self.assertEqual(set(self.trials), set(expected) | {"protected_on", "split_depth"})
        for name, (status, reason) in expected.items():
            with self.subTest(name=name):
                trial = self.trials[name]
                capture = trial["capture"]
                self.assertEqual((capture["status"], capture["reason"]), (status, reason))
                self.assertNotIn("receipt", capture)
                self.assertEqual(trial["after"], trial["after_user"])
                self.assertEqual(trial["committed_residual_receipts"], 0)
                self.assertEqual(trial["after"]["balances_by_asset"]["CR"]["pool"], 0)

        ask_short = self.trials["missing_ask_depth"]["capture"]
        bid_short = self.trials["missing_bid_depth"]["capture"]
        self.assertEqual((ask_short["ask_shortfall"], ask_short["bid_shortfall"]), (1, 0))
        self.assertEqual((bid_short["ask_shortfall"], bid_short["bid_shortfall"]), (0, 1))
        for name, fees, net in (("fees_equal_spread", 30, 0), ("fees_above_spread", 31, -1)):
            with self.subTest(name=name):
                capture = self.trials[name]["capture"]
                self.assertEqual((capture["gross_cr"], capture["fees_cr"], capture["net_cr"]),
                                 (30, fees, net))

    def test_replay_after_lost_confirmation_and_conflicting_payload(self):
        trial = self.trials["protected_on"]
        retry = trial["lost_confirmation"]
        self.assertGreater(retry["retry_at_tick"], trial["residual_quote"]["expires_at_tick"])
        self.assertEqual(retry["replay"], {
            "status": "replayed", "receipt": trial["capture"]["receipt"],
        })
        self.assertEqual(retry["conflicting_retry"], {
            "status": "rejected", "reason": "receipt_conflict",
        })
        self.assertEqual(retry["after_retry"], trial["after"])
        self.assertEqual(retry["after_conflict"], trial["after"])
        self.assertEqual(retry["committed_residual_receipts"], 1)

    def test_split_depth_and_conservation_across_every_trial(self):
        trial = self.trials["split_depth"]
        self.assertEqual(trial["capture"]["status"], "committed")
        receipt = trial["capture"]["receipt"]
        self.assertEqual(receipt["buy"]["levels"], [
            {"units": 6, "unit_price_cr": 100}, {"units": 4, "unit_price_cr": 101},
        ])
        self.assertEqual(receipt["buy"]["total_cr"], 1_004)
        self.assertEqual((receipt["gross_cr"], receipt["net_cr"]), (26, 21))
        self.assertEqual(trial["after"]["balances_by_asset"]["CR"]["pool"], 21)
        for name, trial in self.trials.items():
            with self.subTest(name=name):
                totals = trial["before"]["totals_by_asset"]
                for phase in ("before", "after_user", "after"):
                    snapshot = trial[phase]
                    counted = {}
                    for asset, balances in snapshot["balances_by_asset"].items():
                        self.assertTrue(all(type(value) is int and value >= 0
                                            for value in balances.values()))
                        counted[asset] = sum(balances.values())
                    self.assertEqual(counted, totals)
                    self.assertEqual(snapshot["totals_by_asset"], totals)

    def test_physical_cargo_reconciles_without_network_settlement(self):
        cargo = self.result["physical_cargo"]
        self.assertEqual(cargo["route"], ["Aster", "outer lane", "Brim"])
        self.assertEqual(cargo["shipper"], "Kite")
        self.assertEqual(cargo["elapsed_ticks"], 4)
        self.assertEqual(cargo["risk"], {
            "tick": 22, "roll": 2, "loss_below": 3, "units_lost_on_hit": 1,
        })
        self.assertEqual(
            [tuple(frame[key] for key in ("tick", "Aster", "Kite_in_transit", "Brim", "lost"))
             for frame in cargo["snapshots"]],
            [(19, 5, 0, 0, 0), (20, 0, 5, 0, 0), (22, 0, 4, 0, 1), (24, 0, 0, 4, 1)],
        )
        self.assertTrue(all(frame["accounted_units"] == 5 for frame in cargo["snapshots"]))
        self.assertEqual(cargo["delivered_units"], 4)
        self.assertEqual(cargo["network_redemption"], {
            "held_asset": "ore_right@Aster:counter-v1", "requested_asset": "ore_right@Brim:counter-v1",
            "status": "rejected", "reason": "wrong_redemption_station",
        })
        self.assertEqual(cargo["network_cr"], {"before": {"Kite": 40}, "after": {"Kite": 40}})
        self.assertEqual(cargo["game_credits"], {
            "before": {"Kite": 12, "Aster": 0, "Brim": 16, "carrier": 0},
            "after": {"Kite": 16, "Aster": 10, "Brim": 0, "carrier": 2},
        })

    def test_run_is_deterministic_json(self):
        encoded = json.dumps(self.result, sort_keys=True, allow_nan=False)
        self.assertEqual(json.loads(encoded), self.result)
        self.assertEqual(encoded, json.dumps(run(), sort_keys=True, allow_nan=False))
