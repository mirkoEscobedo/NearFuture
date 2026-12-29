# Arsenal Exchange

Original Arsenal blockout and a fictional North Gate freight exercise for a disposable Paper 1.21.4 server. Deliver eight crates solo or split a shipment into three and five. The station records one arrival via the bypass. The fictional index moves from 100 at 041 to 128 at 042 and 106 at 043. North Gate stays closed after the arrival.

## Run the offline checks

With Python 3.13 and JDK 21, run from this directory:

    python -I -B rehearse.py
    python -B -m unittest discover -s station -p "test_*.py" -v

The rehearsal compiles the Java engine from source and runs separate solo and split exercises. It creates temporary state and tests a disconnected spool, a station commit with a withheld reply, receipt validation, process restarts and stale replay.

See the [Paper build and play guide](paper/README.md) for the plugin build, original [floor plan](route.svg), disposable profile and route. The [compile-only tool pins](tools/DEPENDENCIES.md) are needed for Paper compilation and the typed lifecycle test. A core-only build depends only on the JDK.

## Exchange files

Use one station and one Paper instance with a separate local spool. The optional board may read the bulletin and receipt. The [wire contract and examples](handoff/CONTRACT.md) specify the immutable synthetic messages. Paper owns the player-facing route, local ledger and pending report. The station owns a SQLite commit and the matching receipt. An identical retry after 043 returns the original receipt and leaves both revisions and arrival count unchanged.

This is a local synthetic prototype. The spool must be writable only by trusted local processes. The automated checks exercise the Java and Python engines and Paper lifecycle with test doubles. Player traversal, rendering, event scheduling and audible sound require a separate disposable server and client session.
