"""Independent CLI rejection and recovery tests for Arsenal Exchange r1."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


STATION = Path(__file__).with_name("station.py")
DELIVERY = {
    "schema": "arsenal.delivery/1",
    "source": "paper",
    "scenario": "north-gate",
    "revision": 42,
    "shipmentId": "north-gate-iron-042",
    "quantity": 8,
}


def compact_json(value):
    return (json.dumps(value, separators=(",", ":"), ensure_ascii=False) + "\n").encode(
        "utf-8"
    )


class StationRejectionTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(
            dir=STATION.parent, prefix="test-negative-"
        )
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.state = self.root / "state"
        self.spool = self.root / "spool"
        self.spool.mkdir()
        self.report = self.spool / "report.json"
        self.bulletin = self.spool / "bulletin.json"
        self.receipt = self.spool / "receipt.json"
        self.command("start")

    def command(self, action, *, expected=0, spool=None, opt_in=True):
        args = [sys.executable, "-B", str(STATION), "--state", str(self.state)]
        if opt_in:
            args.extend(["--spool", str(self.spool if spool is None else spool)])
        args.append(action)
        result = subprocess.run(
            args,
            capture_output=True,
            text=True,
            timeout=45,
        )
        detail = f"{action}: {result.stdout}\n{result.stderr}"
        self.assertEqual(result.returncode, expected, detail)
        self.assertNotIn("Traceback (most recent call last)", detail)
        return result

    def submit(self, delivery):
        self.report.write_bytes(compact_json(delivery))

    def public_snapshot(self):
        return (
            self.bulletin.read_bytes(),
            self.receipt.read_bytes() if self.receipt.exists() else None,
        )

    def assert_rejected_unchanged(self, expected):
        result = self.command("process-once", expected=1)
        self.assertEqual(self.public_snapshot(), expected)
        return result

    def assert_valid_report_recovers(self):
        self.submit(DELIVERY)
        self.command("process-once")
        self.assert_arrival_published()

    def assert_arrival_published(self):
        bulletin = json.loads(self.bulletin.read_bytes())
        receipt = json.loads(self.receipt.read_bytes())
        self.assertEqual(
            (bulletin["revision"], bulletin["gate"], bulletin["index"], bulletin["work"]),
            (43, "closed", 106, 0),
        )
        self.assertEqual(bulletin["arrivalId"], "north-gate-arrival-043")
        self.assertEqual(receipt["arrivalId"], bulletin["arrivalId"])
        self.assertEqual(receipt["shipmentId"], DELIVERY["shipmentId"])
        self.assertEqual(receipt["quantity"], DELIVERY["quantity"])

    def make_symlink(self, link, target, *, directory=False):
        try:
            link.symlink_to(target, target_is_directory=directory)
        except NotImplementedError as error:
            self.skipTest(f"symlink unavailable: {error}")
        except OSError as error:
            if os.name == "nt" and error.winerror in {1, 50, 1314}:
                self.skipTest(f"symlink unavailable: {error}")
            raise

    def test_strict_report_shape_and_types(self):
        self.command("close-north-gate")
        closed = self.public_snapshot()
        invalid = {
            "array": [DELIVERY],
            "null": None,
            "missing key": {key: value for key, value in DELIVERY.items() if key != "source"},
            "extra key": {**DELIVERY, "arrivalId": None},
            "nested value": {**DELIVERY, "shipmentId": {"id": DELIVERY["shipmentId"]}},
            "float revision": {**DELIVERY, "revision": 42.0},
            "numeric string revision": {**DELIVERY, "revision": "042"},
            "boolean revision": {**DELIVERY, "revision": True},
            "float quantity": {**DELIVERY, "quantity": 8.0},
            "numeric string quantity": {**DELIVERY, "quantity": "8"},
            "boolean quantity": {**DELIVERY, "quantity": False},
            "nonfinite quantity": {**DELIVERY, "quantity": float("nan")},
        }
        for label, delivery in invalid.items():
            with self.subTest(label=label):
                self.submit(delivery)
                self.assert_rejected_unchanged(closed)
        compact_delivery = compact_json(DELIVERY)[:-1]
        for label, data in {
            "duplicate key": compact_delivery[:-1] + b',"quantity":8}\n',
            "trailing JSON": compact_delivery + b"{}\n",
            "invalid UTF-8": b"\xff\n",
            "nested JSON": b"[" * 500 + b"0" + b"]" * 500 + b"\n",
        }.items():
            with self.subTest(label=label):
                self.report.write_bytes(data)
                self.assert_rejected_unchanged(closed)
        self.assert_valid_report_recovers()

    def test_wire_format_requires_compact_utf8_and_one_trailing_lf(self):
        self.command("close-north-gate")
        closed = self.public_snapshot()
        compact_delivery = compact_json(DELIVERY)[:-1]
        for label, data in {
            "missing LF": compact_delivery,
            "double LF": compact_delivery + b"\n\n",
            "CRLF": compact_delivery + b"\r\n",
            "BOM": b"\xef\xbb\xbf" + compact_delivery + b"\n",
            "space after colon": compact_delivery.replace(b'":', b'": ', 1) + b"\n",
            "leading space": b" " + compact_delivery + b"\n",
            "trailing space": compact_delivery + b" \n",
        }.items():
            with self.subTest(label=label):
                self.report.write_bytes(data)
                self.assert_rejected_unchanged(closed)
        self.assert_valid_report_recovers()

    def test_foreign_stale_and_conflicting_reports(self):
        self.submit(DELIVERY)
        self.assert_rejected_unchanged(self.public_snapshot())
        self.command("close-north-gate")
        closed = self.public_snapshot()
        for label, fields in {
            "foreign schema": {"schema": "arsenal.delivery/2"},
            "foreign source": {"source": "elsewhere"},
            "foreign scenario": {"scenario": "south-gate"},
            "stale revision": {"revision": 41},
            "future revision": {"revision": 43},
            "wrong shipment": {"shipmentId": "north-gate-iron-other"},
            "ninth unit": {"quantity": 9},
        }.items():
            with self.subTest(label=label):
                self.submit({**DELIVERY, **fields})
                self.assert_rejected_unchanged(closed)
        self.assert_valid_report_recovers()
        arrived = self.public_snapshot()
        for fields in ({"quantity": 9}, {"shipmentId": "north-gate-iron-other"}, {"revision": 41}):
            with self.subTest(fields=fields):
                self.submit({**DELIVERY, **fields})
                self.assert_rejected_unchanged(arrived)
        self.submit(DELIVERY)
        self.command("process-once")
        self.assertEqual(self.public_snapshot(), arrived)

    def test_oversized_valid_json_is_rejected(self):
        self.command("close-north-gate")
        closed = self.public_snapshot()
        empty_id = {**DELIVERY, "shipmentId": ""}
        self.submit({**empty_id, "shipmentId": "x" * (1025 - len(compact_json(empty_id)))})
        self.assertEqual(self.report.stat().st_size, 1025)
        result = self.assert_rejected_unchanged(closed)
        self.assertIn("exceeds 1024 bytes", result.stderr)
        self.assert_valid_report_recovers()

    def test_report_directory_is_rejected(self):
        self.command("close-north-gate")
        closed = self.public_snapshot()
        self.report.mkdir()
        self.assert_rejected_unchanged(closed)
        self.report.rmdir()
        self.assert_valid_report_recovers()

    def test_file_exchange_requires_explicit_opt_in_each_time(self):
        normal = self.public_snapshot()
        self.submit(DELIVERY)
        self.command("close-north-gate", opt_in=False)
        self.command("process-once", expected=1, opt_in=False)
        self.assertEqual(self.public_snapshot(), normal)
        self.command("process-once")
        self.assert_arrival_published()

    @unittest.skipUnless(hasattr(os, "mkfifo"), "FIFO unavailable")
    def test_report_fifo_is_rejected_without_blocking(self):
        self.command("close-north-gate")
        closed = self.public_snapshot()
        os.mkfifo(self.report)
        self.assert_rejected_unchanged(closed)
        self.report.unlink()
        self.assert_valid_report_recovers()

    def test_report_symlink_is_rejected_without_reading_target(self):
        self.command("close-north-gate")
        closed = self.public_snapshot()
        target = self.root / "outside-spool.json"
        target.write_bytes(compact_json(DELIVERY))
        self.make_symlink(self.report, target)
        before = target.read_bytes()
        self.assert_rejected_unchanged(closed)
        self.assertEqual(target.read_bytes(), before)
        self.assertTrue(self.report.is_symlink())
        self.report.unlink()
        self.assert_valid_report_recovers()

    @unittest.skipUnless(hasattr(os, "link"), "hard link unavailable")
    def test_report_hard_link_is_rejected(self):
        self.command("close-north-gate")
        closed = self.public_snapshot()
        target = self.root / "outside-spool.json"
        target.write_bytes(compact_json(DELIVERY))
        try:
            os.link(target, self.report)
        except OSError as error:
            if os.name == "nt" and error.winerror in {1, 50}:
                self.skipTest(f"hard link unavailable: {error}")
            raise
        self.assert_rejected_unchanged(closed)
        self.report.unlink()
        self.assert_valid_report_recovers()

    def test_spool_directory_symlink_is_rejected(self):
        self.command("close-north-gate")
        closed = self.public_snapshot()
        self.submit(DELIVERY)
        alias = self.root / "spool-alias"
        self.make_symlink(alias, self.spool, directory=True)
        self.command("process-once", expected=1, spool=alias)
        self.assertEqual(self.public_snapshot(), closed)
        self.assert_valid_report_recovers()

    def test_spool_parent_symlink_is_rejected(self):
        self.command("close-north-gate")
        closed = self.public_snapshot()
        nested_spool = self.root / "real-parent" / "spool"
        nested_spool.mkdir(parents=True)
        (nested_spool / "report.json").write_bytes(compact_json(DELIVERY))
        alias = self.root / "parent-alias"
        self.make_symlink(alias, nested_spool.parent, directory=True)
        self.command("process-once", expected=1, spool=alias / nested_spool.name)
        self.assertEqual(self.public_snapshot(), closed)
        self.assertFalse((nested_spool / "receipt.json").exists())
        self.assert_valid_report_recovers()

    def test_failed_publication_recovers_commit_without_the_report(self):
        self.command("close-north-gate")
        target = self.root / "outside-spool.json"
        sentinel = b"private synthetic test sentinel\n"
        target.write_bytes(sentinel)
        self.make_symlink(self.receipt, target)
        self.submit(DELIVERY)
        self.command("process-once", expected=1)
        self.assertEqual(target.read_bytes(), sentinel)
        self.assertTrue(self.receipt.is_symlink())
        self.receipt.unlink()
        self.report.unlink()
        self.command("process-once")
        self.assert_arrival_published()


if __name__ == "__main__":
    unittest.main()
