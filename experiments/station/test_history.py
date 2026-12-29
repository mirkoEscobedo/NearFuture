"""Independent literal outcomes for the synthetic Aster fixture."""

import json
import subprocess
import sys
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Barrier

import history


class HistoryTests(unittest.TestCase):
    def test_scenario_conserves_each_asset_and_refuses_conflicting_history(self):
        result = history.run()
        self.assertEqual(result, history.run())
        self.assertEqual(result, json.loads(json.dumps(result, allow_nan=False)))
        before = result["before"]
        first = result["after_lost_reply"]
        after = result["after"]
        self.assertEqual((before["revision"], first["revision"], after["revision"]), (0, 1, 2))
        self.assertEqual(before["balances"]["aster-cr"], {"station": 100, "merchant": 15})
        self.assertEqual(first["balances"]["aster-cr"], {"station": 30, "merchant": 85})
        self.assertEqual(after["balances"]["aster-cr"], {"station": 10, "merchant": 105})
        for checkpoint in (before, first, after):
            self.assertEqual(checkpoint["totals_by_asset"], {"aster-cr": 115, "aster-coolant": 11})
            self.assertEqual(checkpoint["balances"]["aster-coolant"], {"station": 8, "merchant": 3})
            self.assertEqual(checkpoint["fence"], "aster-authority-1")
        self.assertEqual(result["after_restore_attempts"], first)

        responses = result["responses"]
        for request, reason in (
            ("offline", "station_offline"),
            ("wrong_actor", "wrong_actor"),
            ("stale_quote", "stale_quote"),
            ("competing", "insufficient_funds"),
            ("wrong_authority", "wrong_authority"),
        ):
            with self.subTest(request=request):
                self.assertEqual(responses[request], {"status": "refused", "reason": reason})
        for request, reason, revision in (
            ("stale_save", "stale_history", 0),
            ("divergent_save", "divergent_history", 2),
        ):
            with self.subTest(request=request):
                self.assertEqual(
                    responses[request],
                    {
                        "solo_state": {"waypoint": "Aster arrival"},
                        "station": {"status": "refused", "reason": reason},
                        "candidate_revision": revision,
                        "trusted_revision": 1,
                    },
                )
        self.assertEqual(responses["lost_reply"], {"status": "reply_lost"})
        receipt = responses["recovered_receipt"]
        self.assertEqual(
            receipt,
            {
                "status": "committed",
                "station": "Aster",
                "merchant": "Linn",
                "revision": 1,
                "intent": {
                    "intent_id": "supply-1",
                    "actor": "aster-quartermaster",
                    "quote_revision": 7,
                    "asset": "aster-cr",
                    "amount": 70,
                },
                "station_units": 30,
                "merchant_units": 85,
            },
        )
        self.assertEqual(responses["older_replay"], receipt)
        later = {
            **receipt,
            "revision": 2,
            "intent": {**receipt["intent"], "intent_id": "supply-3", "amount": 20},
            "station_units": 10,
            "merchant_units": 105,
        }
        self.assertEqual(responses["later"], later)
        self.assertEqual(after["history"], [receipt, later])

    def test_competing_connections_commit_only_one_spend(self):
        with TemporaryDirectory() as directory:
            database = Path(directory) / "authority.sqlite"
            history.initialize(database)
            ready = Barrier(2)

            def spend(intent_id):
                intent = history.Intent(intent_id, "aster-quartermaster", 7, "aster-cr", 70)
                ready.wait(timeout=5)
                return history.submit(database, intent, fence="aster-authority-1")

            with ThreadPoolExecutor(max_workers=2) as workers:
                attempts = [workers.submit(spend, key) for key in ("first", "second")]
                responses = [attempt.result(timeout=10) for attempt in attempts]
            checkpoint = history.checkpoint(database)

        self.assertCountEqual([response["status"] for response in responses], ["committed", "refused"])
        self.assertIn({"status": "refused", "reason": "insufficient_funds"}, responses)
        self.assertEqual(checkpoint["revision"], 1)
        self.assertEqual(checkpoint["balances"]["aster-cr"], {"station": 30, "merchant": 85})

    def test_lost_reply_survives_process_restart_and_old_replay(self):
        child = """
import json
import sys
from pathlib import Path

sys.path.insert(0, sys.argv[1])
import history

database = Path(sys.argv[2])
fence = "aster-authority-1"
original = history.Intent("restart-1", "aster-quartermaster", 7, "aster-cr", 70)
if sys.argv[3] == "commit":
    history.initialize(database)
    try:
        history.submit(database, original, fence=fence, lose_reply=True)
    except history.ReplyLost:
        print(json.dumps({"lost": True, "checkpoint": history.checkpoint(database)}))
    else:
        raise AssertionError("reply was delivered")
else:
    recovered = history.submit(database, original, fence=fence)
    later = history.Intent("restart-2", "aster-quartermaster", 7, "aster-cr", 20)
    history.submit(database, later, fence=fence)
    before_replay = history.checkpoint(database)
    replayed = history.submit(database, original, fence=fence)
    changed = history.Intent("restart-1", "aster-quartermaster", 7, "aster-cr", 71)
    wrong_quote = history.Intent("restart-1", "aster-quartermaster", 6, "aster-cr", 70)
    print(json.dumps({
        "recovered": recovered,
        "replayed": replayed,
        "changed": history.submit(database, changed, fence=fence),
        "wrong_quote": history.submit(database, wrong_quote, fence=fence),
        "before_replay": before_replay,
        "after_replay": history.checkpoint(database),
    }))
"""
        with TemporaryDirectory() as directory:
            command = [
                sys.executable, "-I", "-B", "-c", child,
                str(Path(__file__).resolve().parent), str(Path(directory) / "authority.sqlite"),
            ]
            committed, restarted = (
                json.loads(subprocess.run(
                    [*command, phase], cwd=directory, check=True,
                    capture_output=True, text=True, timeout=10,
                ).stdout)
                for phase in ("commit", "recover")
            )

        self.assertIs(committed["lost"], True)
        first = committed["checkpoint"]
        self.assertEqual(first["revision"], 1)
        self.assertEqual(first["balances"]["aster-cr"], {"station": 30, "merchant": 85})
        self.assertEqual(first["history"], [restarted["recovered"]])
        self.assertEqual(restarted["recovered"], restarted["replayed"])
        self.assertEqual(restarted["changed"], {"status": "refused", "reason": "intent_conflict"})
        self.assertEqual(restarted["wrong_quote"], {"status": "refused", "reason": "intent_conflict"})
        after = restarted["after_replay"]
        self.assertEqual(restarted["before_replay"], after)
        self.assertEqual(after["revision"], 2)
        self.assertEqual(after["balances"]["aster-cr"], {"station": 10, "merchant": 105})
        self.assertEqual([item["intent"]["intent_id"] for item in after["history"]], ["restart-1", "restart-2"])
