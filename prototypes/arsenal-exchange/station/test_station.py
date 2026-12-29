"""Cross-process station checks with the immutable samples as wire oracles."""

import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest


HERE = Path(__file__).resolve().parent
HANDOFF = HERE.parent / "handoff"


class StationExchangeTest(unittest.TestCase):
    def setUp(self):
        run = self.enterContext(tempfile.TemporaryDirectory(prefix="station-test-", dir=HERE))
        self.state = Path(run) / "state"
        self.spool = Path(run) / "spool"
        self.spool.mkdir()
        self.bulletin = self.spool / "bulletin.json"
        self.report = self.spool / "report.json"
        self.receipt = self.spool / "receipt.json"

    def args(self, command, *args, with_spool=True, state=None):
        invocation = [sys.executable, "-B", str(HERE / "station.py"), "--state", str(state or self.state)]
        if with_spool:
            invocation += ["--spool", str(self.spool)]
        return [*invocation, command, *args]

    def station(self, command, *args, code=0, **kwargs):
        result = subprocess.run(self.args(command, *args, **kwargs), capture_output=True, timeout=15)
        self.assertEqual(result.returncode, code, result.stderr.decode(errors="replace"))
        return json.loads(result.stdout) if result.stdout else None

    def sample(self, name):
        return (HANDOFF / name).read_bytes()

    def queue_report(self, report=None):
        staged = self.spool / "report.tmp"
        staged.write_bytes(self.sample("report.json") if report is None else report)
        os.replace(staged, self.report)

    def persisted(self):
        db = sqlite3.connect(self.state / "station.sqlite3")
        try:
            return db.execute("SELECT revision, accepted_report, receipt FROM station").fetchall()
        finally:
            db.close()

    def assert_relief(self):
        self.assertEqual(self.bulletin.read_bytes(), self.sample("043.json"))
        self.assertEqual(self.receipt.read_bytes(), self.sample("receipt.json"))
        self.assertEqual(self.persisted(), [(43, self.sample("report.json"), self.sample("receipt.json"))])
        self.assertEqual(
            json.loads(self.bulletin.read_bytes())["arrivalId"],
            json.loads(self.receipt.read_bytes())["arrivalId"],
        )

    def test_withheld_then_restarted_exact_retry_and_quiet_publication(self):
        self.assertEqual(self.station("start"), {"status": "ready", "revision": 41})
        self.assertEqual(self.bulletin.read_bytes(), self.sample("041.json"))
        self.assertEqual(self.station("close-north-gate"), {"status": "gate-closed", "revision": 42})
        self.assertEqual(self.bulletin.read_bytes(), self.sample("042.json"))
        self.assertFalse(self.receipt.exists())

        self.queue_report()
        self.assertIsNone(self.station("process-once", "--withhold-after-commit", code=75))
        self.assertEqual(self.persisted(), [(43, self.sample("report.json"), self.sample("receipt.json"))])
        self.assertEqual(self.bulletin.read_bytes(), self.sample("042.json"))
        self.assertFalse(self.receipt.exists())

        self.assertEqual(self.station("process-once"), {"status": "duplicate", "revision": 43})
        self.assert_relief()
        before = [(item.stat().st_ino, item.stat().st_mtime_ns) for item in (self.bulletin, self.receipt)]
        # Key ordering can differ while the validated delivery intent is identical.
        original = json.loads(self.sample("report.json"))
        reordered = dict(reversed(list(original.items())))
        self.queue_report(json.dumps(reordered, separators=(",", ":")).encode("utf-8") + b"\n")
        self.assertEqual(self.station("process-once"), {"status": "duplicate", "revision": 43})
        self.assertEqual(self.station("start")["revision"], 43)
        self.assertEqual(self.station("close-north-gate")["revision"], 43)
        self.assertEqual(
            [(item.stat().st_ino, item.stat().st_mtime_ns) for item in (self.bulletin, self.receipt)],
            before,
        )
        self.assert_relief()

    def test_opt_in_and_idle_recovery(self):
        self.station("start", with_spool=False)
        self.station("close-north-gate", with_spool=False)
        self.assertEqual(list(self.spool.iterdir()), [])
        self.station("process-once", with_spool=False, code=1)
        self.assertEqual(self.station("process-once"), {"status": "idle", "revision": 42})
        self.assertEqual(self.bulletin.read_bytes(), self.sample("042.json"))
        self.queue_report()
        self.station("process-once", "--withhold-after-commit", code=75)
        self.report.unlink()
        self.assertEqual(self.station("process-once"), {"status": "idle", "revision": 43})
        self.assert_relief()

    def test_concurrent_processes_apply_one_relief(self):
        self.station("start")
        self.station("close-north-gate")
        self.queue_report()
        with subprocess.Popen(self.args("process-once"), stdout=subprocess.PIPE, stderr=subprocess.PIPE) as first:
            second = subprocess.run(self.args("process-once"), capture_output=True, timeout=15)
            stdout, stderr = first.communicate(timeout=15)
        self.assertEqual(first.returncode, 0, stderr)
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertCountEqual(
            [json.loads(result)["status"] for result in (stdout, second.stdout)],
            ["committed", "duplicate"],
        )
        self.assert_relief()

    def test_recover_after_publication_error_without_reapplying(self):
        self.station("start")
        self.station("close-north-gate")
        self.queue_report()
        self.receipt.mkdir()
        self.station("process-once", code=1)
        self.assertEqual(self.persisted()[0][0], 43)
        self.assertEqual(self.bulletin.read_bytes(), self.sample("042.json"))
        self.receipt.rmdir()
        self.assertEqual(self.station("process-once")["status"], "duplicate")
        self.assert_relief()

    def test_older_station_cannot_overwrite_newer_spool(self):
        self.station("start")
        self.station("close-north-gate")
        self.queue_report()
        self.assertEqual(self.station("process-once")["status"], "committed")
        self.station("start", state=self.state.with_name("older-state"), code=1)
        self.assert_relief()


if __name__ == "__main__":
    unittest.main()
