# Station experiment

This is a standalone economic comparison with fictional stations and isolated balances. The three experiments start from independent funds. Adding their balances together would double count unrelated scenarios. All amounts marked CR are synthetic. None are issued network credits or Starsector currency.

## Reproduce locally

From the repository root with Python 3.13 and its standard library, run the following commands. No package setup is needed.

```text
python -I -B -m unittest discover -v -s experiments/station
python -I -B experiments/station/compare.py
```

The second command prints JSON. Run it twice to compare the same demand and starting balances. Temporary databases belong to the test process. No game files, provider, wallet, network connection or account are used. Solo play stays independent.

## Six acceptance examples

| Case | Independent check |
| --- | --- |
| Residual trade | 10 × (103 − 100) = 30 gross. Deduct 5 once for 25 CR to the pool. At a cost of 30 there is nothing to capture. |
| User priority | Compare the user’s actual cost and quantity with capture off and on. A competing miner reward must leave the user’s 20 CR improvement intact. |
| Manufactured activity | Aggregate 1,000 one-credit actions before splitting. The processor gets 800, the shared pool gets 200 and a 1% beneficiary receives 2 from that pool. Net is 800 + 2 − 1,000 − 20 = −218 CR. The separate 25 CR residual never enters this calculation. |
| Restricted liquidity | A funded 100 CR draw against a 120 line leaves 100 of the initial 200 in cash. Keep 20 committed, so only 80 is available. The pledge cannot be sold or pledged twice. |
| Nonrecourse default | With 100 due, 112 yields 12 back to the borrower. At 85, use 5 of reserves and recognize 10 of lender loss. Loss absorbs a claim without creating cash. |
| Disconnected station | A retained authority record outlives a stale local view. A retry of the original request must recover the same receipt and leave later balances unchanged. |

## How to read the report

**Markets.** `market.trials` holds 16 isolated trials. Compare `protected_off` and `protected_on` against the same starting balance and ten-unit demand. Both fill 10/10 at 98 each. The `ordinary_*` cases deliberately choose the worse 100 quote to expose the 20 CR sacrificed by a miner-first policy. Capture refuses that counterexample. There are only two eligible user lots here. The test oracle also evaluates every integer split between them.

Only the remaining ten-unit lot is eligible for one same-station, same-terms cycle, with the merchant prefunding the purchase and costs. `split_depth` consumes six units at 100 and four at 101, leaving 21 CR net. Each failed cycle preserves the earlier user fill. The limit is a single batch, one user and one candidate cycle. No global optimum is claimed.

**Freight.** [Station data](stations.json) supplies the fictional factions, local prices and route. Kite buys five units at Aster for ten local credits, pays two for transport and loses one unit on the way. Only at tick 24 does Brim pay 16. The merchant nets four local credits. Across the four ticks, 28 local credits and five physical units including loss are accounted for. The merchant’s independent 40 CR balance never changes. Aster redemption rights cannot settle at Brim.

**Incentives.** In `credit.example_3`, effective pool control of 50% changes the controller’s net to −120 CR. With hidden affiliates the visible processor still loses 218, while its coalition loses 120. An unconditional subsidy cancels in the no-action comparison. An incremental 218 breaks even and 219 makes the manufactured work profitable by one. Two claims of 100 compete for a fixed 100 budget. Paying the manufactured claim first leaves the honest provider 100 short. This is a stress case for eligibility and ordering.

**Credit.** `example_4` refuses an 81 CR withdrawal, then permits 80. Repayment closes the line and leaves 120 in the pool after the withdrawal. `example_5` starts two fresh defaults from the original draw. The title, restricted commitments and reserve are each counted once. Loss and principal are claims, separate from cash.

## Authority and receipts

- The market uses one local state transition for the trade and pool credit. The receipt `aster-residual-1` identifies 1,000 in purchases, 1,030 in sales and 5 in costs. Replaying after expiry returns the original 25 CR result once. Changed terms conflict. This comparison uses memory, without a durable market service.
- Aster’s SQLite fixture holds the only trusted history. The quartermaster needs the current writer epoch, live quote and sufficient funds for a new debit. Even a matching local checkpoint confers no authority. The fixture supplies the role and epoch as plain test values. It cannot authenticate an external party.
- `history.responses.recovered_receipt` records `supply-1`, revision 1, for 70 to Linn. After a later 20 transfer, receipt 1 still reports 30 remaining at the earlier revision. The current balance stays 10. Separate interpreter processes test lost-reply recovery. Concurrent writers compete for the same funds. `history.handoff` checks retirement of the first writer, expiry of the old quote, recovery across epochs and a fresh coolant transfer.
- Restoring an old or divergent fictional view leaves the local solo waypoint available. The trusted database is assumed intact outside that view. Restoring the authority itself, distributed consensus, two licensed clients and real campaign persistence are outside this experiment.

These examples do not select policy, publish a shared API or authorize an integration. Treasury authorization and exchange qualification (D and E) remain prerequisites.
