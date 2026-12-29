"""Synthetic Aster spending authority and save reconciliation."""

import json
import sqlite3
from contextlib import closing
from dataclasses import asdict, dataclass
from pathlib import Path
from tempfile import TemporaryDirectory


STATION = "Aster"
ACTOR = "aster-quartermaster"
MERCHANT = "Linn"
FENCE = "aster-authority-1"
QUOTE_REVISION = 7
OPENING = (("aster-cr", 100, 15), ("aster-coolant", 8, 3))


@dataclass(frozen=True)
class Intent:
    intent_id: str
    actor: str
    quote_revision: int
    asset: str
    amount: int


class ReplyLost(Exception):
    """The authority committed before the caller received the receipt."""


def initialize(database: Path) -> None:
    with closing(sqlite3.connect(database)) as db, db:
        db.executescript(
            """
            BEGIN IMMEDIATE;
            CREATE TABLE authority (
                singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
                fence TEXT NOT NULL,
                quote_revision INTEGER NOT NULL
            );
            CREATE TABLE balances (
                asset TEXT PRIMARY KEY,
                station_units INTEGER NOT NULL CHECK (station_units >= 0),
                merchant_units INTEGER NOT NULL CHECK (merchant_units >= 0)
            );
            CREATE TABLE receipts (
                revision INTEGER PRIMARY KEY,
                intent_id TEXT NOT NULL UNIQUE,
                receipt TEXT NOT NULL
            );
            """
        )
        db.execute("INSERT INTO authority VALUES (1, ?, ?)", (FENCE, QUOTE_REVISION))
        db.executemany("INSERT INTO balances VALUES (?, ?, ?)", OPENING)


def _open(database: Path) -> sqlite3.Connection:
    return sqlite3.connect(database.resolve().as_uri() + "?mode=rw", uri=True)


def _fence(db: sqlite3.Connection) -> str:
    return db.execute("SELECT fence FROM authority WHERE singleton = 1").fetchone()[0]


def _advance_epoch(database: Path) -> None:
    """The trusted station changes both writer and live quote in one transaction."""
    with closing(_open(database)) as db, db:
        cursor = db.execute(
            "UPDATE authority SET fence = ?, quote_revision = quote_revision + 1 "
            "WHERE singleton = 1 AND fence = ?", ("aster-authority-2", FENCE),
        )
        if cursor.rowcount != 1:
            raise ValueError("the first writer has already retired")


def _refuse(reason: str) -> dict:
    return {"status": "refused", "reason": reason}


def _receipt(intent: Intent, revision: int, station: int, merchant: int) -> dict:
    return {
        "status": "committed",
        "station": STATION,
        "merchant": MERCHANT,
        "revision": revision,
        "intent": asdict(intent),
        "station_units": station,
        "merchant_units": merchant,
    }


def submit(
    database: Path,
    intent: Intent,
    *,
    fence: str,
    online: bool = True,
    lose_reply: bool = False,
) -> dict:
    if not online:
        return _refuse("station_offline")

    with closing(_open(database)) as db, db:
        db.execute("BEGIN IMMEDIATE")
        if fence != _fence(db):
            return _refuse("wrong_authority")
        if intent.actor != ACTOR:
            return _refuse("wrong_actor")

        previous = db.execute(
            "SELECT receipt FROM receipts WHERE intent_id = ?", (intent.intent_id,)
        ).fetchone()
        if previous is not None:
            receipt = json.loads(previous[0])
            if json.dumps(receipt["intent"], sort_keys=True) != json.dumps(
                asdict(intent), sort_keys=True
            ):
                return _refuse("intent_conflict")
            return receipt

        current_quote = db.execute("SELECT quote_revision FROM authority").fetchone()[0]
        if type(intent.quote_revision) is not int or intent.quote_revision != current_quote:
            return _refuse("stale_quote")
        if type(intent.amount) is not int or intent.amount <= 0:
            return _refuse("invalid_amount")

        balance = db.execute(
            "SELECT station_units, merchant_units FROM balances WHERE asset = ?",
            (intent.asset,),
        ).fetchone()
        if balance is None:
            return _refuse("unknown_asset")
        station, merchant = balance
        if intent.amount > station:
            return _refuse("insufficient_funds")

        revision = db.execute("SELECT COALESCE(MAX(revision), 0) + 1 FROM receipts").fetchone()[0]
        station -= intent.amount
        merchant += intent.amount
        receipt = _receipt(intent, revision, station, merchant)
        db.execute(
            "UPDATE balances SET station_units = ?, merchant_units = ? WHERE asset = ?",
            (station, merchant, intent.asset),
        )
        db.execute(
            "INSERT INTO receipts VALUES (?, ?, ?)",
            (revision, intent.intent_id, json.dumps(receipt, sort_keys=True)),
        )

    if lose_reply:
        raise ReplyLost(intent.intent_id)
    return receipt


def checkpoint(database: Path) -> dict:
    with closing(_open(database)) as db, db:
        db.execute("BEGIN")
        fence = _fence(db)
        history = [
            json.loads(receipt)
            for (receipt,) in db.execute("SELECT receipt FROM receipts ORDER BY revision")
        ]
        rows = db.execute("SELECT * FROM balances ORDER BY asset").fetchall()
    return {
        "station": STATION,
        "fence": fence,
        "revision": len(history),
        "history": history,
        "balances": {
            asset: {"station": station, "merchant": merchant}
            for asset, station, merchant in rows
        },
        "totals_by_asset": {asset: station + merchant for asset, station, merchant in rows},
    }


def restore_save(database: Path, save: Path, *, fence: str) -> dict:
    saved = json.loads(save.read_text(encoding="utf-8"))
    candidate = saved["station_checkpoint"]
    trusted = checkpoint(database)
    if fence != trusted["fence"] or candidate["fence"] != trusted["fence"]:
        result = _refuse("wrong_authority")
    elif candidate["station"] != trusted["station"]:
        result = _refuse("wrong_station")
    elif type(candidate["revision"]) is int and candidate["revision"] < trusted["revision"]:
        result = _refuse("stale_history")
    elif json.dumps(candidate, sort_keys=True) != json.dumps(trusted, sort_keys=True):
        result = _refuse("divergent_history")
    else:
        result = {"status": "matches_checkpoint", "revision": trusted["revision"]}
    return {
        "solo_state": saved["solo_state"],
        "station": result,
        "candidate_revision": candidate["revision"],
        "trusted_revision": trusted["revision"],
    }


def run() -> dict:
    intents = {
        "offline": Intent("offline-1", ACTOR, 7, "aster-cr", 40),
        "wrong_actor": Intent("visitor-1", "aster-visitor", 7, "aster-cr", 40),
        "stale_quote": Intent("delayed-1", ACTOR, 6, "aster-cr", 40),
        "original": Intent("supply-1", ACTOR, 7, "aster-cr", 70),
        "competing": Intent("supply-2", ACTOR, 7, "aster-cr", 60),
        "later": Intent("supply-3", ACTOR, 7, "aster-cr", 20),
    }
    divergent_intents = (
        Intent("alternate-1", ACTOR, 7, "aster-cr", 10),
        Intent("alternate-2", ACTOR, 7, "aster-cr", 15),
    )
    with TemporaryDirectory() as directory:
        database = Path(directory) / "authority.sqlite"
        save = Path(directory) / "simulated-save.json"
        initialize(database)
        before = checkpoint(database)
        solo = {"waypoint": "Aster arrival"}
        save.write_text(
            json.dumps({"solo_state": solo, "station_checkpoint": before}), encoding="utf-8"
        )
        responses = {
            "offline": submit(database, intents["offline"], fence=FENCE, online=False),
            "wrong_actor": submit(database, intents["wrong_actor"], fence=FENCE),
            "stale_quote": submit(database, intents["stale_quote"], fence=FENCE),
        }
        try:
            submit(database, intents["original"], fence=FENCE, lose_reply=True)
        except ReplyLost:
            responses["lost_reply"] = {"status": "reply_lost"}

        after_lost_reply = checkpoint(database)
        responses["recovered_receipt"] = submit(database, intents["original"], fence=FENCE)
        responses["competing"] = submit(database, intents["competing"], fence=FENCE)
        responses["stale_save"] = restore_save(database, save, fence=FENCE)

        divergent = json.loads(json.dumps(before))
        divergent["revision"] = 2
        divergent["history"] = [
            _receipt(divergent_intents[0], 1, 90, 25),
            _receipt(divergent_intents[1], 2, 75, 40),
        ]
        divergent["balances"]["aster-cr"] = {"station": 75, "merchant": 40}
        save.write_text(
            json.dumps({"solo_state": solo, "station_checkpoint": divergent}), encoding="utf-8"
        )
        responses["divergent_save"] = restore_save(database, save, fence=FENCE)
        responses["wrong_authority"] = submit(database, intents["later"], fence="aster-retired")
        after_restore_attempts = checkpoint(database)
        responses["later"] = submit(database, intents["later"], fence=FENCE)
        responses["older_replay"] = submit(database, intents["original"], fence=FENCE)
        after = checkpoint(database)

        # A local copy can match all balances and still have a retired writer.
        save.write_text(json.dumps({"solo_state": solo, "station_checkpoint": after}),
                        encoding="utf-8")
        delayed = Intent("delayed-coolant", ACTOR, 7, "aster-coolant", 1)
        fresh = Intent("current-coolant", ACTOR, 8, "aster-coolant", 1)
        _advance_epoch(database)
        current = "aster-authority-2"
        handoff = {
            "retired_writer": submit(database, fresh, fence=FENCE),
            "old_view": restore_save(database, save, fence=current),
            "delayed_quote": submit(database, delayed, fence=current),
            "original_receipt": submit(database, intents["original"], fence=current),
            "before_new_spend": checkpoint(database),
            "fresh": submit(database, fresh, fence=current),
            "after": checkpoint(database),
        }

    return {
        "example": 6,
        "inputs": {
            "station": STATION,
            "actor": ACTOR,
            "merchant": MERCHANT,
            "fence": FENCE,
            "quote_revision": QUOTE_REVISION,
            "intents": {label: asdict(intent) for label, intent in intents.items()},
            "divergent_intents": [asdict(intent) for intent in divergent_intents],
        },
        "before": before,
        "after_lost_reply": after_lost_reply,
        "after_restore_attempts": after_restore_attempts,
        "after": after,
        "responses": responses,
        "handoff": handoff,
    }
