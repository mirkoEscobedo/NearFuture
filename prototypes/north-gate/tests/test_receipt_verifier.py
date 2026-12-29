"""Offline unit checks for the independent North Gate acceptance reader."""

import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import receipt_verifier as check


MATCH = "a" * 32


def snapshot(quantity, peer="alpha"):
    revision = 43 if quantity == 8 else 42
    terminal = quantity == 8
    receipt = dict(check.RECEIPT) if terminal else None
    wire = check.canonical_wire(receipt) if terminal else None
    return {
        "ok": True, "match": MATCH, "peer": peer, "revision": revision, "delivered": quantity,
        "bulletin": check.bulletin(revision), "receipt": receipt,
        "receipt_sha256": check.digest(wire) if terminal else None,
        "settlement_sha256": check.digest(b"near-future/settlement/1\0" + MATCH.encode() +
                                           b"\0alpha:3,bravo:5\0" + wire) if terminal else None,
    }


class CliVerifierTests(unittest.TestCase):
    def test_exact_state_shapes(self):
        for quantity in (0, 3, 5, 8):
            with self.subTest(quantity=quantity):
                body = snapshot(quantity)
                self.assertEqual(check.verify_state(body, MATCH, "alpha", quantity), body)

    def test_closed_json_line(self):
        self.assertEqual(check.parse_json(b'{"ok":false,"status":"denied_or_unavailable"}\r\n'), check.DENIED)
        for data in (b"", b"[]", b'{"ok":0}', b'{"ok":true,"ok":false}', b'{"ok":true,"amount":NaN}',
                     b'{"ok":true}\n{"ok":true}\n', b'{\xff}'):
            with self.subTest(data=data):
                with self.assertRaises(check.AcceptanceError):
                    check.parse_json(data)

    def test_partial_cannot_show_a_receipt(self):
        for field in ("receipt", "receipt_sha256", "settlement_sha256"):
            with self.subTest(field=field):
                value = snapshot(3)
                value[field] = snapshot(8)[field]
                with self.assertRaises(check.AcceptanceError):
                    check.verify_state(value, MATCH, "alpha", 3)

    def test_terminal_receipt_and_digest_cannot_change(self):
        for field in ("receipt_sha256", "settlement_sha256"):
            with self.subTest(field=field):
                value = snapshot(8)
                value[field] = "0" * 64
                with self.assertRaises(check.AcceptanceError):
                    check.verify_state(value, MATCH, "alpha", 8)
        altered = snapshot(8)
        altered["receipt"]["quantity"] = 9
        altered["receipt_sha256"] = check.digest(check.canonical_wire(altered["receipt"]))
        with self.assertRaises(check.AcceptanceError):
            check.verify_state(altered, MATCH, "alpha", 8)

    def test_identity_types_and_schema_are_closed(self):
        for field, change in (
            ("match", "b" * 32), ("peer", "bravo"), ("revision", 42.0), ("delivered", False), ("unknown", "value"),
        ):
            with self.subTest(field=field):
                value = snapshot(0)
                value[field] = change
                with self.assertRaises(check.AcceptanceError):
                    check.verify_state(value, MATCH, "alpha", 0)

    def test_public_wire_is_compact_with_one_lf(self):
        wire = check.canonical_wire(check.RECEIPT)
        self.assertEqual(json.loads(wire), check.RECEIPT)
        self.assertTrue(wire.endswith(b"\n"))
        self.assertEqual(wire.count(b"\n"), 1)
        self.assertNotIn(b": ", wire)


if __name__ == "__main__":
    unittest.main()
