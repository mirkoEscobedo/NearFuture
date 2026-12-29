# Arsenal Exchange r1

Fixtures are immutable. Use a separate opt-in private local spool. Paper atomically writes report.json only after local completion. The station reads bounded regular files (1,024 bytes max), with no symlinks or network. On commit it atomically replaces bulletin.json and receipt.json.

Require compact UTF-8 JSON with one trailing LF, no BOM, exact flat keys and types, and pinned schema, source and scenario. Reject malformed, oversized, duplicate-key, stale or nonmatching inputs, including conflicting shipment ID reuse. Only the pinned shipment of 8 advances 042 to 043.

Match committed intent before staleness. An exact historical retry returns the original receipt with no new completion, payout or bell. Never regress the latest bulletin (041, 042 or 043).

Display revisions zero-padded. Work counts local crates. Index is fictional. At 043 the gate stays closed and freight arrives via bypass. The public display and board share arrivalId. Send no split details, player IDs or carts.
