// @ts-check
import assert from 'node:assert/strict';
import { isDeepStrictEqual } from 'node:util';

/**
 * @typedef {Readonly<{
 *   op: string,
 *   id?: string,
 *   from?: string,
 *   to?: string,
 *   amount?: number,
 *   revision?: number,
 *   spender?: string | null
 * }>} Request
 * @typedef {Readonly<{
 *   status: string,
 *   receipt?: string,
 *   balances?: Readonly<Record<string, number>>,
 *   revision?: number
 * }>} Outcome
 * @typedef {{actor: string, request: Request, expect: Outcome, dropReply?: boolean}} Observation
 * @typedef {{scope: string, actor: string, request: Request}} RecoveryContext
 * @typedef {{request: Request, receipt?: string}} Transfer
 * @typedef {{scope: string, transfers: [string, Transfer][], appointments: [string, string][]}} Checkpoint
 */

/**
 * Test-only projection of the pinned replies. A checkpoint round-trips the
 * consumer's own observation context within this test.
 * @param {string} scope
 * @param {string} [checkpoint]
 */
export function createProjection(scope, checkpoint) {
  const saved = checkpoint === undefined
    ? undefined
    : /** @type {Checkpoint} */ (JSON.parse(checkpoint));
  if (saved !== undefined) {
    assert.equal(saved.scope, scope, 'Consumer checkpoint belongs to a different scope');
  }

  /** @type {Map<string, Transfer>} */
  const transfers = new Map(saved?.transfers);
  /** @type {Map<string, string>} */
  const appointments = new Map(saved?.appointments);

  return {
    /** @param {Observation} observation @param {RecoveryContext} [recovery] */
    observe({actor, request, expect: outcome}, recovery) {
      const {status, receipt} = outcome;
      const {op, id} = request;
      const key = JSON.stringify([actor, id]);
      const prior = transfers.get(key);
      const transfer = op === 'fund' || op === 'spend';

      // An ID-only lookup needs the original actor, scope and transfer terms.
      if (op === 'recover' && (
        recovery?.scope !== scope || recovery.actor !== actor ||
        !prior || !isDeepStrictEqual(prior.request, recovery.request)
      )) {
        return undefined;
      }

      if (transfer && (status === 'uncertain' || status === 'committed') &&
          prior && !isDeepStrictEqual(prior.request, request)) {
        return undefined;
      }
      if (status === 'uncertain' && transfer && id !== undefined && !prior) {
        transfers.set(key, {request});
      }
      if (status === 'committed' && receipt !== undefined) {
        assert.equal(receipt, id);
        if (op === 'setSpender') {
          appointments.set(key, receipt);
        } else if ((transfer || op === 'recover') && prior?.receipt === undefined) {
          transfers.set(key, {request: prior?.request ?? request, receipt});
        }
      }

      const pendingTransfers = [];
      const transferReceipts = [];
      for (const entry of transfers.values()) {
        if (entry.receipt !== undefined) {
          transferReceipts.push(entry.receipt);
        } else {
          pendingTransfers.push(entry.request.id);
        }
      }
      return {
        outcome,
        pendingTransfers,
        transferReceipts,
        appointmentReceipts: [...appointments.values()],
      };
    },

    checkpoint() {
      return JSON.stringify({
        scope,
        transfers: [...transfers],
        appointments: [...appointments],
      });
    },
  };
}
