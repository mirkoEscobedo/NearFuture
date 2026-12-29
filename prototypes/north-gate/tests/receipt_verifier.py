"""Independent, offline validation of a synthetic North Gate CLI result."""

import hashlib
import json
import re


class AcceptanceError(Exception):
    """The CLI did not provide the required evidence."""


def need(condition, reason):
    if not condition:
        raise AcceptanceError(reason)


def no_duplicates(pairs):
    value = {}
    for key, item in pairs:
        need(key not in value, "duplicate JSON field")
        value[key] = item
    return value


def no_constants(_):
    raise AcceptanceError("invalid JSON numeric constant")


def parse_json(data):
    lines = data.splitlines()
    need(len(lines) == 1, "expected one JSON response line")
    try:
        value = json.loads(lines[0].decode("utf-8"), object_pairs_hook=no_duplicates, parse_constant=no_constants)
    except (ValueError, RecursionError):
        raise AcceptanceError("invalid response JSON") from None
    need(isinstance(value, dict) and type(value.get("ok")) is bool, "expected a JSON result with a boolean status")
    return value


def digest(body):
    return hashlib.sha256(body).hexdigest()


RESULT_FIELDS = {"ok", "match", "revision", "delivered", "peer", "bulletin", "receipt",
                 "receipt_sha256", "settlement_sha256"}
DENIED = {"ok": False, "status": "denied_or_unavailable"}
RECEIPT = {
    "schema": "arsenal.receipt/1",
    "source": "nearfuture",
    "scenario": "north-gate",
    "revision": 43,
    "shipmentId": "north-gate-iron-042",
    "quantity": 8,
    "arrivalId": "north-gate-arrival-043",
}


def is_match(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{32}", value) is not None


def canonical_wire(value):
    return (json.dumps(value, separators=(",", ":"), ensure_ascii=False) + "\n").encode("utf-8")


def bulletin(revision):
    return {
        "schema": "arsenal.bulletin/1",
        "source": "nearfuture",
        "scenario": "north-gate",
        "revision": revision,
        "event": "gate-closed" if revision == 42 else "bypass-arrival",
        "gate": "closed",
        "index": 128 if revision == 42 else 106,
        "work": 8 if revision == 42 else 0,
        "arrivalId": None if revision == 42 else "north-gate-arrival-043",
    }


def typed_equal(value, expected):
    return isinstance(value, dict) and value.keys() == expected.keys() and all(
        type(value[key]) is type(item) and value[key] == item for key, item in expected.items()
    )


def verify_state(value, match, peer, quantity):
    revision = 43 if quantity == 8 else 42
    need(value.keys() == RESULT_FIELDS and value["ok"] is True and value["match"] == match
         and value["peer"] == peer, "trial or authenticated peer projection changed")
    need(type(value["revision"]) is int and value["revision"] == revision
         and type(value["delivered"]) is int and value["delivered"] == quantity,
         "unexpected delivery total or station revision")
    need(typed_equal(value["bulletin"], bulletin(revision)), "station bulletin did not match the fixed revision")
    if revision == 42:
        need(all(value[key] is None for key in ("receipt", "receipt_sha256", "settlement_sha256")),
             "partial delivery exposed a terminal receipt")
    else:
        body = canonical_wire(RECEIPT)
        settlement = digest(b"near-future/settlement/1\0" + match.encode("ascii") + b"\0alpha:3,bravo:5\0" + body)
        need(typed_equal(value["receipt"], RECEIPT) and value["receipt_sha256"] == digest(body)
             and value["settlement_sha256"] == settlement, "terminal receipt or its trial-bound digest changed")
    return value
