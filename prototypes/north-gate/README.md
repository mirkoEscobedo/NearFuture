# North Gate

This source-only prototype pairs two disposable peers with the Arsenal Exchange station fixture. The Python service owns the shared station state. The Java 17 [player controls](player/README.md) exercise invite review, contribution, reconnect and receipt display. Their caller supplies invitation, authenticated transport and snapshots. The player controls have no runtime dependency on the service or the game.

## Disposable service

Use Python 3.12 or later and choose a new work directory under a private local directory you control. Copy [nf_service.py](nf_service.py) and the sibling [station.py](../arsenal-exchange/station/station.py) into that directory, without changing their bytes. The service requires the station fixture's exact SHA-256 `f9a08b79ec93fe818006a0323e73fb637606e26498f8aa03100dc35c2a1253ba`.

From that work directory, give the commands below an absolute path for `<state>`. The state path must not exist before initialization, and only the disposable operator account should be able to access it. Ports must be local and unprivileged. Port `0` selects a port automatically.

```text
python -I -B nf_service.py init <state>
python -I -B nf_service.py serve <state> 0 90
```

The foreground service listens on IPv4 loopback and prints `READY <port>`. In a second terminal, use the generated peer files in the trial directory. Peer alpha contributes three crates and peer bravo five. A `deliver-drop` for a new contribution records the contribution and withholds the reply. The client prints `unknown`, exits with status 75 and can then use `recover`. Recovery after service restart returns the same committed receipt. Run `stop` for a restartable shutdown or `revoke` to close the trial permanently.

```text
python -I -B nf_service.py client <state>/alpha.key <port> join
python -I -B nf_service.py client <state>/alpha.key <port> deliver
python -I -B nf_service.py client <state>/bravo.key <port> deliver-drop
python -I -B nf_service.py client <state>/bravo.key <port> recover
python -I -B nf_service.py stop <state>
```

The two local peers, synthetic station and receipt are the scope of this prototype. The Java controls depend on their caller for durable history and cross-process replay. Native gameplay, campaign saves and external routing require separate integration.

## Offline checks

From this directory, run `python -I -B tests/test_receipt_verifier.py` to validate the independent receipt reader against synthetic snapshots. The Java presenter checks are in [player/README.md](player/README.md).
