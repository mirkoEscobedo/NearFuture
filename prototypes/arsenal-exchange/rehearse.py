"""Run one private, disposable integration trial. Uses no server, player or game data."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parent
SAMPLES = ROOT / "handoff"
CORE = ROOT / "paper/src/main/java/exchange/core"
STATION = ROOT / "station/station.py"


def require(condition, detail):
    if not condition:
        raise RuntimeError(detail)


def invoke(argv, work, exit_code=0):
    proc = subprocess.run(argv, cwd=work, capture_output=True, timeout=30, text=True)
    require(proc.returncode == exit_code, (proc.stderr or proc.stdout)[-500:])
    if proc.stdout:
        print(proc.stdout.strip())
    return proc.stdout


def run_trial(work, classes, java, mode):
    work.mkdir()
    spool = work / "spool"
    spool.mkdir()
    board = spool / "bulletin.json"
    receipt = spool / "receipt.json"
    state = work / "authority"
    ledger = work / "ledger"
    print(f"\n{mode.upper()}  /  new fictional station")

    def station(action, expected, revision, withheld=False):
        cmd = [sys.executable, "-I", "-B", STATION, "--state", state, "--spool", spool, action]
        if withheld:
            cmd.append("--withhold-after-commit")
        result = invoke(cmd, work, 75 if withheld else 0)
        if withheld:
            require(not result and not receipt.exists(), "Unexpected station response")
            print("Station stopped after commit without publishing a receipt.")
        else:
            require(json.loads(result) == {"status": expected, "revision": revision}, "Unexpected reply")
        require(board.read_bytes() == (SAMPLES / f"{revision:03}.json").read_bytes(), "Bulletin mismatch")

    def poll(action, revision=42, connected=True):
        return invoke([java, "-Xverify:all", "-Djava.awt.headless=true", "-cp",
                       classes, "Proof", ledger,
                       spool if connected else work / "offline", action, str(revision)], work)

    station("start", "ready", 41)
    poll("opening", 41)
    station("close-north-gate", "gate-closed", 42)
    if mode == "solo":
        poll("solo")
    else:
        poll("reserve")
        poll("unload-offline", connected=False)
    require(not (spool / "report.json").exists(), "Premature report")
    require("pending=true" in poll("publish"), "Missing durable completion")
    require((spool / "report.json").read_bytes() == (SAMPLES / "report.json").read_bytes(), "Bad report")
    station("process-once", None, 42, withheld=True)
    require("pending=true" in poll("reopened"), "Missing pending state after restart")
    station("process-once", "duplicate", 43)
    good = (SAMPLES / "receipt.json").read_bytes()
    require(receipt.read_bytes() == good, "Wrong receipt")
    # Inject a ninth crate only in this isolated test copy, while all services are stopped.
    receipt.write_bytes(good.replace(b'"quantity":8', b'"quantity":9'))
    require("pending=true" in poll("reject-conflict"), "Invalid receipt accepted")
    receipt.write_bytes(good)
    require("bell=true" in poll("arrival", 43), "No arrival signal")
    committed = (ledger / "state.bin").read_bytes()
    station("process-once", "duplicate", 43)
    poll("quiet", 43)
    board.write_bytes((SAMPLES / "042.json").read_bytes())
    poll("reject-rollback", 43)
    station("process-once", "duplicate", 43)
    poll("quiet-recovery", 43)
    require(committed == (ledger / "state.bin").read_bytes(), "Local state changed on replay")
    with sqlite3.connect((state / "station.sqlite3").as_uri() + "?mode=ro", uri=True) as db:
        rows = db.execute("SELECT revision, accepted_report, receipt FROM station").fetchall()
    db.close()
    require(rows == [(43, (SAMPLES / "report.json").read_bytes(), good)], "Station record mismatch")
    print("PASS  /  one local completion, one aggregate report, one arrival signal")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jdk-bin", type=Path, help="directory containing java and javac")
    args = parser.parse_args()
    require(sys.flags.optimize == 0, "Use Python without optimization")
    directory = args.jdk_bin or (Path(os.environ["JAVA_HOME"]) / "bin" if "JAVA_HOME" in os.environ else None)
    if directory is None:
        compiler = shutil.which("javac")
        require(compiler, "Supply --jdk-bin pointing to JDK 21")
        directory = Path(compiler).parent
    suffix = ".exe" if os.name == "nt" else ""
    java, javac = (directory.resolve() / (name + suffix) for name in ("java", "javac"))
    for entry in (SAMPLES / "SHA256SUMS").read_text().splitlines():
        digest, name = entry.split("  ", 1)
        target = (SAMPLES / name).resolve()
        require(target.parent == SAMPLES and hashlib.sha256(target.read_bytes()).hexdigest() == digest,
                f"Input mismatch: {name}")
    with tempfile.TemporaryDirectory(prefix="arsenal-rehearsal-") as directory_name:
        temp = Path(directory_name)
        classes = temp / "classes"
        classes.mkdir()
        invoke([javac, "-proc:none", "--release", "21", "-encoding", "UTF-8", "-d", classes,
                *sorted(CORE.glob("*.java")), ROOT / "Proof.java"], temp)
        for mode in ("solo", "split"):
            run_trial(temp / mode, classes, java, mode)


if __name__ == "__main__":
    main()
