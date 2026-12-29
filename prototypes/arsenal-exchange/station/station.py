"""Authoritative station for the private North Gate exchange replay."""

import argparse
from contextlib import closing, contextmanager
import json
import os
from pathlib import Path
import re
import sqlite3
import stat
import sys
import tempfile


MAX_BYTES = 1024
SCENARIO = "north-gate"
SHIPMENT_ID = "north-gate-iron-042"
ARRIVAL_ID = "north-gate-arrival-043"
WITHHELD_EXIT = 75
EXPECTED_REPORT = {
    "schema": "arsenal.delivery/1",
    "source": "paper",
    "scenario": SCENARIO,
    "revision": 42,
    "shipmentId": SHIPMENT_ID,
    "quantity": 8,
}
BULLETIN_FIELDS = {
    41: ("normal", "open", 100, 0, None),
    42: ("gate-closed", "closed", 128, 8, None),
    43: ("bypass-arrival", "closed", 106, 0, ARRIVAL_ID),
}
JSON_STRING_OR_SPACE = re.compile(rb'"(?:[^"\\]|\\.)*"|([ \t\r\n])')


class StationError(Exception):
    pass


def wire(value):
    return (json.dumps(value, separators=(",", ":"), ensure_ascii=False) + "\n").encode("utf-8")


def bulletin(revision):
    event, gate, index, work, arrival = BULLETIN_FIELDS[revision]
    return wire({
        "schema": "arsenal.bulletin/1",
        "source": "nearfuture",
        "scenario": SCENARIO,
        "revision": revision,
        "event": event,
        "gate": gate,
        "index": index,
        "work": work,
        "arrivalId": arrival,
    })


def make_receipt():
    return wire({
        "schema": "arsenal.receipt/1",
        "source": "nearfuture",
        "scenario": SCENARIO,
        "revision": 43,
        "shipmentId": SHIPMENT_ID,
        "quantity": 8,
        "arrivalId": ARRIVAL_ID,
    })


def unique_object(items):
    result = {}
    for key, value in items:
        if key in result:
            raise StationError("duplicate report key")
        result[key] = value
    return result


def parse_report(data):
    if not data.endswith(b"\n") or any(
        match[1] for match in JSON_STRING_OR_SPACE.finditer(data[:-1])
    ):
        raise StationError("report requires compact JSON with one trailing LF")
    try:
        report = json.loads(data.decode("utf-8"), object_pairs_hook=unique_object)
    except (ValueError, RecursionError) as error:
        raise StationError("invalid UTF-8 JSON report") from error
    if type(report) is not dict or report.keys() != EXPECTED_REPORT.keys():
        raise StationError("wrong report shape")
    if any(type(report[key]) is not type(value) for key, value in EXPECTED_REPORT.items()):
        raise StationError("wrong report field type")
    for key in ("schema", "source", "scenario"):
        if report[key] != EXPECTED_REPORT[key]:
            raise StationError("foreign report schema, source or scenario")
    if (len(report["shipmentId"]) > len(SHIPMENT_ID)
            or not report["shipmentId"].isascii()):
        raise StationError("invalid shipment ID")
    return {key: report[key] for key in EXPECTED_REPORT}


def is_link(info):
    return stat.S_ISLNK(info.st_mode) or bool(
        getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
    )


def check_directory(path, *, missing_ok=False):
    for component in (*reversed(path.parents), path):
        try:
            info = component.lstat()
        except FileNotFoundError:
            if missing_ok:
                return
            raise StationError(f"directory does not exist: {path}") from None
        if is_link(info) or not stat.S_ISDIR(info.st_mode):
            raise StationError(f"expected a real local directory: {component}")


def local_directory(value, *, missing_ok=False):
    path = Path(os.path.abspath(value))
    if path.drive.startswith("\\\\"):
        raise StationError("use a local directory")
    if os.name == "nt":
        import ctypes
        from ctypes import wintypes

        get_drive_type = ctypes.WinDLL("kernel32").GetDriveTypeW
        get_drive_type.argtypes = (wintypes.LPCWSTR,)
        get_drive_type.restype = wintypes.UINT
        drive_remote = 4
        if get_drive_type(path.anchor) == drive_remote:
            raise StationError("a local drive is required")
        if any(os.path.isreserved(part) for part in path.parts[1:]):
            raise StationError("use a regular Windows directory path")
    check_directory(path, missing_ok=missing_ok)
    return path.resolve(strict=not missing_ok)


def overlap(first, second):
    return first.is_relative_to(second) or second.is_relative_to(first)


def check_regular(info, path, *, bounded):
    if is_link(info) or not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
        raise StationError(f"expected a regular, unlinked file: {path.name}")
    if bounded and info.st_size > MAX_BYTES:
        raise StationError(f"{path.name} exceeds {MAX_BYTES} bytes")


def regular_info(path, *, bounded=False):
    try:
        info = path.lstat()
    except FileNotFoundError:
        return None
    check_regular(info, path, bounded=bounded)
    return info


def open_exchange_file(path):
    if os.name != "nt":
        return os.open(path, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW)

    import ctypes
    from ctypes import wintypes
    import msvcrt

    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    create_file = kernel.CreateFileW
    create_file.argtypes = (
        wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, wintypes.LPVOID,
        wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE,
    )
    create_file.restype = wintypes.HANDLE
    generic_read = 0x80000000
    share_read_write_delete = 0x7
    open_existing = 3
    open_reparse_point = 0x00200000
    handle = create_file(
        str(path), generic_read, share_read_write_delete, None, open_existing,
        open_reparse_point, None,
    )
    if handle == wintypes.HANDLE(-1).value:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        return msvcrt.open_osfhandle(handle, os.O_RDONLY | os.O_BINARY)
    except OSError:
        kernel.CloseHandle.argtypes = (wintypes.HANDLE,)
        kernel.CloseHandle(handle)
        raise


def read_exchange_file(path):
    check_directory(path.parent)
    if regular_info(path, bounded=True) is None:
        return None
    try:
        fd = open_exchange_file(path)
    except FileNotFoundError:
        return None
    with os.fdopen(fd, "rb") as stream:
        info = os.fstat(stream.fileno())
        check_regular(info, path, bounded=True)
        check_directory(path.parent)
        current = regular_info(path, bounded=True)
        if current is None or not os.path.samestat(info, current):
            raise StationError(f"{path.name} changed while opening; retry")
        data = stream.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise StationError(f"{path.name} exceeds {MAX_BYTES} bytes")
    return data


def atomic_write(path, data):
    check_directory(path.parent)
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix=f".{path.name}.", delete=False) as stream:
        temporary = Path(stream.name)
        try:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
            stream.close()
            regular_info(path, bounded=True)
            os.replace(temporary, path)
        finally:
            stream.close()
            temporary.unlink(missing_ok=True)


@contextmanager
def transaction(db):
    db.execute("BEGIN IMMEDIATE")
    try:
        yield
        db.execute("COMMIT")
    except BaseException:
        if db.in_transaction:
            db.execute("ROLLBACK")
        raise


def current_state(db):
    row = db.execute(
        "SELECT revision, accepted_report, receipt FROM station WHERE id = 1"
    ).fetchone()
    if row is None:
        raise StationError("station state is missing")
    return row


def start(db):
    with transaction(db):
        db.execute("""
            CREATE TABLE IF NOT EXISTS station (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                revision INTEGER NOT NULL CHECK (revision IN (41, 42, 43)),
                accepted_report BLOB,
                receipt BLOB,
                CHECK ((revision < 43 AND accepted_report IS NULL AND receipt IS NULL)
                    OR (revision = 43 AND accepted_report IS NOT NULL AND receipt IS NOT NULL))
            ) STRICT
        """)
        db.execute("INSERT OR IGNORE INTO station (id, revision) VALUES (1, 41)")


def close_north_gate(db):
    with transaction(db):
        revision, _, _ = current_state(db)
        if revision == 41:
            db.execute("UPDATE station SET revision = 42 WHERE id = 1")
            return "gate-closed"
        return "unchanged"


def accept(db, report):
    encoded = wire(report)
    with transaction(db):
        revision, committed_report, _ = current_state(db)
        if encoded == committed_report:
            return "duplicate"
        if committed_report is not None and (
            report["revision"] == 42 and report["shipmentId"] == SHIPMENT_ID
        ):
            raise StationError("conflicting report for committed shipment")
        if report["revision"] < revision:
            raise StationError("stale report revision")
        if revision != 42 or report["revision"] != revision:
            raise StationError("report must target active revision 042")
        if report["shipmentId"] != SHIPMENT_ID or report["quantity"] != 8:
            raise StationError("expected the pinned shipment of eight crates")
        db.execute(
            "UPDATE station SET revision = 43, accepted_report = ?, receipt = ? WHERE id = 1",
            (encoded, make_receipt()),
        )
        return "committed"


def publish(db, spool):
    # Share the transition lock and read the revision again before touching files.
    with transaction(db):
        revision, _, receipt = current_state(db)
        bulletin_path = spool / "bulletin.json"
        receipt_path = spool / "receipt.json"
        previous_bulletin = read_exchange_file(bulletin_path)
        previous_receipt = read_exchange_file(receipt_path)
        next_bulletin = bulletin(revision)
        if previous_bulletin is not None and not any(
            previous_bulletin == bulletin(known) for known in range(41, revision + 1)
        ):
            raise StationError("spool already has a newer or unrecognized bulletin")
        if previous_receipt is not None and previous_receipt != receipt:
            raise StationError("spool already has a different receipt")
        if previous_bulletin != next_bulletin:
            atomic_write(bulletin_path, next_bulletin)
        if receipt is not None and previous_receipt is None:
            atomic_write(receipt_path, receipt)
        return revision


def run(args):
    initialize = args.command == "start"
    state = local_directory(args.state, missing_ok=initialize)
    spool = local_directory(args.spool) if args.spool is not None else None
    handoff = Path(__file__).resolve().parent.parent / "handoff"
    if overlap(state, handoff) or (spool is not None and overlap(spool, handoff)):
        raise StationError("use directories separate from the immutable handoff")
    if spool is not None and overlap(state, spool):
        raise StationError("use separate state and spool directories")
    if args.command == "process-once" and spool is None:
        raise StationError("process-once requires --spool")
    if initialize:
        state.mkdir(mode=0o700, parents=True, exist_ok=True)
    check_directory(state)
    database = state / "station.sqlite3"
    for name in (database.name, "station.sqlite3-journal", "station.sqlite3-wal", "station.sqlite3-shm"):
        regular_info(state / name)
    mode = "rwc" if initialize else "rw"
    with closing(sqlite3.connect(f"{database.as_uri()}?mode={mode}", uri=True, isolation_level=None)) as db:
        if initialize:
            start(db)
            result = "ready"
        elif args.command == "close-north-gate":
            result = close_north_gate(db)
        else:
            data = read_exchange_file(spool / "report.json")
            result = "idle" if data is None else accept(db, parse_report(data))
            if result == "committed" and args.withhold_after_commit:
                return WITHHELD_EXIT
        revision = current_state(db)[0] if spool is None else publish(db, spool)
    sys.stdout.buffer.write(wire({"status": result, "revision": revision}))
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--state", required=True, type=Path, help="disposable station state directory")
    parser.add_argument("--spool", type=Path, help="opt in with an existing private local directory")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("start", help="initialize or reopen the station")
    commands.add_parser("close-north-gate", help="advance from 041 to 042")
    process = commands.add_parser("process-once", help="read the current report.json once")
    process.add_argument("--withhold-after-commit", action="store_true")
    try:
        return run(parser.parse_args(argv))
    except (StationError, OSError, sqlite3.Error) as error:
        print(f"station: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
