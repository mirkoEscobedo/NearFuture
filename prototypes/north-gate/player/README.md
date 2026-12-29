# NearFuture beta player controls

This Java 17 presenter models the North Gate embedded player journey. It is an isolated beta component for a caller that owns STRATCOM Net, invite and snapshot validation, and delivery operations. Only pass trusted network results to the presenter. It has no game or network dependencies.

## Run

From this directory, compile with the reviewed local JDK and run the standalone regression suite.

```text
mkdir classes
javac -proc:none --release 17 -Xlint:all -Werror -d classes Player.java PlayerTest.java
java -cp classes PlayerTest
java -cp classes Player
```

The driver reads one ASCII command per line, writes one reply and flushes before reading again. Commands use exactly one space between tokens. It accepts LF and CRLF, and exits at EOF. Use 32 hexadecimal characters for match IDs and 64 hexadecimal characters for receipt digests. Match and digest comparisons are case-insensitive. Receipt output preserves the spelling first seen.

| Input | Reply |
|---|---|
| `signin alice` or `signin bob` | `OK` |
| `open <match>` as Alice | `JOIN` |
| `invite <match>` as Bob, then explicit `accept` | `REVIEW`, then `JOIN` |
| `state <match> 42 <0, 3, or 5> -` | `READY <total>` |
| `deliver` while the peer's lot is absent | `DELIVER` |
| `unknown` after an uncertain action | `RECOVER` |
| `disconnect`, then `reconnect` | `OFFLINE`, then `RECOVER` |
| `state <match> 43 8 <digest>` | `ARRIVED <digest>` |
| `revoke` | `CLOSED` |
| Invalid syntax, role, transition, match, stale or conflicting state | `DENIED` |

Alice contributes three crates and Bob contributes five. At revision 42 a nonzero partial total must remain unchanged until settlement at revision 43. The presenter retains the last valid state while awaiting recovery but disables delivery and hides the old total and receipt. The caller must recover through its authenticated state path and reuse the same operation ID when retrying an uncertain delivery. Repeated settlement snapshots yield the original receipt. The caller owns transport, authentication, operation identity, durable history and cross-process replay.

An embedder can use `new Player()`, `navigate(Action)`, `view()` and `handle(String)`. The view provides actions for Play, Net, Chat, Applets and return to game. Bob's invitation review shows where the match appears, what joining permits, the synthetic cost, and how to leave the view. The invite stays in review until Bob explicitly accepts or dismisses it locally. Return to game navigates to Play and preserves the match.

The tests exercise roles, invitation approval, both partial states, stale and conflicting snapshots, offline recovery, receipt replay, revocation, strict framing and EOF. This component has no live game, game lifecycle, network session or Fabric proof.
