# Offline experiments

Each exercise has separate disposable state. These tests use fictional balances and supplies. They need no game profile, account or running server.

| Exercise | What to check | Start here |
| --- | --- | --- |
| Station economy | Paired demand, bounded credit, restarted history and refusal of stale writers | [Python experiments](../experiments/station/README.md) |
| Arsenal Exchange | Solo and split freight, one arrival after a lost reply and a quiet retry | [Java and Python rehearsal](arsenal-exchange/README.md) |
| North Gate | Two player controls, a station receipt and its match-specific digest | [Python verifier and Java presenter](north-gate/README.md) |
| STRATCOM consumers | Treasury permissions, stock reservation, beneficiary checks and recovery | [Treasury mapping](../docs/supplies/treasury-consumer.md) and the commands below |
| Game compatibility | Declared builds and synthetic metadata refusal | [Local summary](../docs/runtime/README.md#quick-local-check) and [fixture notes](../tools/starsector-proxy/fixture/README.md) |

## STRATCOM inputs

The separate STRATCOM repository owns the synthetic vectors in its `prototypes/group-wallet/conformance` directory. Point each variable to an absolute path. Use Node 24.11 or later with the following reviewed inputs. The marketplace test also expects `MARKETPLACE_TEST_ROOT` to point to a fresh, writable temporary directory outside the checkout.

| Variable | Filename | SHA-256 |
| --- | --- | --- |
| `NF_TREASURY_CONSUMER_VECTORS_PATH` | treasury-v1.json | `d8554b4761b72e63efac59d458bd206a2c3dc5068013a328e4b5268412df8231` |
| `MARKETPLACE_FIXTURE` | marketplace-v1.json | `ba1ce6d66b4cb30e9df89aa9740b5d48a5c925113e91f0141651d6568855c49e` |
| `MARKETPLACE_AGENT_FIXTURE` | marketplace-agent-v1.json | `314a87453bc06b20b317ea63d8a35bb04ada4777c066edb0e29d5c4de1a84551` |

From the NearFuture root run

```text
node --test tests/treasury-consumer/compatibility.test.mjs tests/marketplace-consumer/exchange.test.mjs
```

The tests check how NearFuture handles synthetic observations. They cannot establish provider authority or issue in-game cargo. The separate Rust recovery test belongs in a disposable provider checkout.

## Metadata checks

The synthetic admission suite uses Node and PowerShell 7. It compares both parsers on the same in-memory cases without starting the game.

```text
node --test tools/starsector-proxy/fixture/neutral-admission.test.mjs
```
