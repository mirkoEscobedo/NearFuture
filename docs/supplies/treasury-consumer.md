# Crew treasury in NearFuture

NearFuture can display STRATCOM's synthetic credit examples. Game settlement stays disabled.
STRATCOM owns groups, appointments, permissions, the provider and standalone Flutter UI.
NearFuture owns native controls, identity binding, vault admission, campaign effects and saves.
This review adds no Flutter dependency and leaves `stratcom.social/1` unchanged.

## One input, two independent instances

Use STRATCOM's `prototypes/group-wallet/conformance/treasury-v1.json`
(`stratcom.treasury.examples/1`). The [consumer test](../../tests/treasury-consumer/compatibility.test.mjs)
pins the file digest. With an approved runner, set `NF_TREASURY_CONSUMER_VECTORS_PATH` to
that file and run `node --test tests/treasury-consumer/compatibility.test.mjs` explicitly.
The test sits outside the default tools suite. It projects `expect` as synthetic observations.
It cannot verify provider execution, persistence or delivery. Missing fields are unspecified.
Never compute a missing snapshot by applying a local delta.

| Case | What the player could see |
| --- | --- |
| `crew-purchase` | Pilot funds Crew with 40 of 50 (`f1`). Moderator spending is forbidden and 41 exceeds available funds. Captain's 15-credit payment `s1` has an uncertain result after a dropped reply. Recovery and exact retry show one payment and pilot/Crew/vendor balances 10/25/15. Changing 15 to 16 conflicts. |
| `replace-spender` | This instance's `f1` omits balances. Moderator cannot appoint. Founder's `r1` appoints treasurer at revision 2, including on retry. Captain's old revision is stale and current revision is forbidden. Treasurer's `s4` pays 15. Founder's `r2` revokes at revision 3. Treasurer can no longer spend. The final balances are 10/25/15. |

## Receipt and authority mapping

- Scope observations by instance, authenticated actor and operation ID. The actor can differ
  from the debited wallet. Preserve the exact typed mutation and original revision. A room,
  persona, moderation role or contribution grants no spending authority.
- The example's `receipt` is an ID. STRATCOM's prototype `core/src/wire.rs` supplies an
  original actor, request, committed policy revision and post-effect balances in the full
  receipt. Keep those separate from the reply's current snapshot. Never rewind a view to
  historical balances on recovery. Show only authorized balances in a real client.
- Classify `fund` and `spend` as transfers and `setSpender` as a permission change.
  `recover` is a lookup. Match the original operation before classifying a receipt.
  Keep unknown outcomes unresolved. `balance` is a read. No receipt proves goods delivery.
- A lost reply leaves the operation pending. Recover by its original key or retry exact
  terms. Never resubmit under a fresh ID automatically. Refusals move nothing.
  The in-memory prototype retains successes. Its `insufficient` is not a durable vault
  rejection, and `not_recorded` cannot prove absence after a provider restart.

STRATCOM's prototype now separates `GroupPolicy::authorize_fresh` in `core/src/policy.rs`
from its in-memory provider. A future game provider would authenticate the actor, check
access to the original decision and resolve exact replay or conflicting terms first.
For a fresh mutation, read the current group policy and call `authorize_fresh` inside
the same commit boundary as the decision and any authorized effect. `ChangeSpender`
affects only group policy. `Transfer` still requires independent vault admission.
The fixed Crew roles and wallets only cover the synthetic cases. Never trust a client
to submit a preapproved `PolicyDecision` or a restored policy.

## Game gates at dev 9fabd0dc

| Boundary | Required decision |
| --- | --- |
| [Supplies](README.md) and [ownership](../../crates/nf-store/src/supplies/owner.rs) | The vault supports only `SUPPLIES_CONTENT` by account, trust class and lineage. Synthetic `credit` and Crew have no admitted asset or account mapping. Never emulate funding with issuance, burn or reservation. Keep canonical, cooperative-audited and sandbox origins separate. |
| [Offers](../../crates/nf-kernel/src/trade/model.rs) and [trade store](../../crates/nf-store/src/trade/owner.rs) | Vault-only offers require two named accounts and positive give and want legs. Neither unilateral transfer maps to `reserve_offer` or `accept_offer`. A `TradeReceipt` closes an offer as accepted or cancelled and binds operation, journal revision, offer, version and digest. An appointment or payment ID cannot substitute for it. |
| [Authorization](../../crates/nf-store/src/supplies/auth.rs) and [decisions](../../crates/nf-store/src/supplies/ledger/write.rs) | Bind the acting account and device to current membership, universe, history, policy and exact intent with a fresh one-use proof per attempt, including reads and retries. Require independently verified group authority at commit. Keep group revision separate from journal revision. Preserve durable request and operation bindings. Admitted insufficient-stock decisions remain terminal in this vault. |
| Recovery | Retain identifiers, terms and trusted history outside the save. Use authenticated `status` for a known request, `offer_state` for a known hold or closure and the party outbox for final receipts. `offer_status` alone misses closures. The outbox cannot rediscover all open holds after ID loss. Require reconciliation before writes. |

Offline, missing authority, copied saves, rollback or conflicting history leave economics
read-only while ordinary play and social features remain independent. Under #26 admit one
economic session per branch, compare external history, membership, clock and frontiers,
and preserve taint. Equal revisions cannot exclude a fork.

For #29 fence affected inventory. A deposit needs one-use authorization, removal and receipt
in one game image, then a confirmed durable checkpoint before credit. A withdrawal needs a
hold, one authorized delivery with its receipt in the same image, then a confirmed checkpoint
before settlement. Keep matching references on both sides. A callback or SQLite commit
alone cannot prove this. Lock ambiguous cargo until reconciled. Never repeat an effect or
refund on timeout. #30 recovery and #31 native player flow remain separate gates.

## Two-group purchase and restart qualification

Keep the two-group example separate from the 50-credit Crew cases. The market review's
**Group wallet model** starts Pilot at 50 and Club at 80. The following checkpoints
allow a consumer to spot a second debit even if a repeated receipt looks valid.

| Observed state | Pilot | Crew | Club | Alliance | Vendor |
| --- | ---: | ---: | ---: | ---: | ---: |
| Pilot contributes 40 to Crew | 10 | 40 | 80 | 0 | 0 |
| Captain sends 30 from Crew | 10 | 10 | 80 | 30 | 0 |
| Steward sends 50 from Club | 10 | 10 | 30 | 80 | 0 |
| Crew and Club approve one purchase of 60 | 10 | 10 | 30 | 20 | 60 |
| Recover and retry the same purchase | 10 | 10 | 30 | 20 | 60 |

Both groups must approve the same terms under current authority. Two Crew approvals
cannot fill Club's seat. Funding gives Alliance no access to the balances that remain
in Crew and Club. An unauthorized attempt, a revoked spender, stale approvals, a change
to the purchase under its original ID, or a further purchase of 21 must leave the last
confirmed state intact. Payment alone does not establish who owns the goods.

### Consumer boundary

The [projection](../../tests/treasury-consumer/projection.mjs) serializes only its
own test state. Restoring it checks pending intent, actor, scope, exact terms and
receipt deduplication. Replaying a v1 trace under two opaque scopes exercises
isolation. Neither scope is a second group in the same ledger.

For the purchase use STRATCOM's public Rust `group_treasury::recovery` API.
`DurableTreasury::commit` takes the authenticated actor, an `Operation` and separate
`VerifiedApproval` values. The host must verify each approval for that ledger, actor
and entire operation. Submit the Alliance wallet revision and each member group's
revision in seat order. Bind the beneficiary to the approved terms. This purchase
names Alliance as beneficiary and Vendor as payee. Direct funding has no beneficiary
field value. Spending authority for one seat cannot supply another.
An exact replay uses the original actor and operation even after a role change.
A new spend must recheck the current authority of every seat.

Use `recover(actor, id)` on the expected ledger. Match `RecoveryReceipt.ledger_id`,
`actor` and the complete `operation` to the pending intent. The operation carries
its ID. The receipt's `revision` belongs to the debited wallet or changed group.
Read current balances and revisions separately. The prototype exposes all balances
to a trusted host. A player view needs separate disclosure checks.

A journal can replay a valid historical prefix after a rollback. A successful reopen
alone cannot establish freshness, authenticate a host assertion or prove cargo delivery.

### Evidence to collect on an approved disposable runner

1. Check both v1 cases first. Record the input digest, both final snapshots, the
   18 observed statuses and the actor-scoped receipts. Confirm `r1` advances policy once
   and `r2` removes spending power. A successful lookup never restores a lost grant.
2. Keep the pending intent before sending. Withhold the committed purchase reply.
   The consumer must show uncertainty until a matching result arrives. An unrelated
   actor, store or operation must never resolve it.
3. Reopen the same provider history and recover as the original actor. Compare the
   complete historical receipt and a fresh authorized snapshot independently.
   Retry the exact mutation, then request changed terms under the same ID. Require
   one payment, one original receipt, 130 total credits and no additional debit.
4. Distinguish reconstruction of a client view, provider close/reopen, fresh-process
   recovery and fault injection at the commit boundary. Keep evidence for each
   separately. Unknown history, a corrupt journal or a missing receipt must leave
   the outcome unresolved. Never replace a missing store with a fresh funded one.

### Running the two phases on the disposable runner

Follow STRATCOM's `prototypes/group-wallet/QUALIFICATION.md` to stage a disposable
Windows copy, review the offline lockfile and qualify the original provider first.
Use Rust 1.89 or later for `File::try_lock` and enable `durable-recovery`. Copy the
[NearFuture test](../../tests/treasury-consumer/near_future_recovery.rs) into that
copy as `core/tests/near_future_recovery.rs`. Leave both repositories untouched.
From the staged `group-wallet` directory, choose a fresh path under the existing
`out` directory. Run each command separately and stop on a failure or a skipped test.

```powershell
$env:NF_TREASURY_RECOVERY_JOURNAL_PATH = Join-Path (Resolve-Path .\out).Path 'near-future-review.journal'
cargo test --frozen --manifest-path core/Cargo.toml --features durable-recovery --target-dir out/native --test near_future_recovery -- --ignored --exact record_with_lost_reply
cargo test --frozen --manifest-path core/Cargo.toml --features durable-recovery --target-dir out/native --test near_future_recovery -- --ignored --exact recover_after_restart
```

Require exactly one passing test in each process. Record both source revisions,
test and provider source hashes, tool versions, process identities and results.
The first phase creates a new file exclusively. The second opens that same file.
This covers an orderly restart with a discarded reply. Power loss, independent
history continuity, authentication and real delivery require separate evidence.
The v1 Flutter / Dart DLL session discards history on close. No result from these
checks authorizes game settlement.
