// @ts-check
import { existsSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { isDeepStrictEqual } from 'node:util';

/** @typedef {{ ledger_id: string, offer_id: string, offer_revision: number, payment_recipient: string, asset: string, product: string, price_credits: number, expires_at_tick: number }} Offer */
/** @typedef {{ group: string, revision: number }} SeatRevision */
/** @typedef {{ id: string, offer: Offer, buyer: string, beneficiary: string, buyer_revision: number, seat_revisions: SeatRevision[] }} Purchase */
/** @typedef {{ ledger_id: string, actor: string, id: string }} PaymentKey */
/** @typedef {{ id: string, action: { kind: 'purchase', terms: Omit<Purchase, 'id'> } }} PaymentOperation */
/** @typedef {{ agent_id: string, persona: string, wallet: string }} AgentReference */
/** @typedef {{ id: string, beneficiary: string, product: string, units: number }} Delivery */
/** @typedef {'reserved' | 'awaiting_payment' | 'released' | 'expired' | 'fulfilled'} State */
/** @typedef {{ terms: string, agent: string | null, status: State }} OrderRow */
/** @typedef {{
 *   clock: () => number,
 *   currentOffer: (ledgerId: string, offerId: string) => Offer | undefined,
 *   authorizePurchase: (actor: string, terms: Purchase) => 'ok' | 'invalid' | 'forbidden' | 'stale',
 *   matchesAgent?: (ledgerId: string, recipient: AgentReference) => boolean,
 *   recoverPayment: (key: PaymentKey) => unknown,
 * }} TrustedHost */

/** @param {Purchase} terms @returns {PaymentOperation} */
export function paymentOperation(terms) {
  const { id, ...purchase } = terms;
  return { id, action: { kind: 'purchase', terms: purchase } };
}

/** @param {unknown} value @returns {value is Record<string, unknown>} */
function record(value) {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** @param {string} value */
function identifier(value) {
  return typeof value === 'string' && value.length >= 1 && value.length <= 48 && !/[^a-zA-Z0-9_-]/.test(value);
}

/** @param {number} value */
function positiveInt(value) {
  return Number.isSafeInteger(value) && value > 0 && value <= 0x7fff_ffff;
}

/** @param {number} value */
function revision(value) {
  return Number.isSafeInteger(value) && value > 0 && value <= 0xffff_ffff;
}

/** @param {unknown} receipt @param {PaymentKey} key @param {Purchase} terms */
function matchesReceipt(receipt, key, terms) {
  return record(receipt) && receipt.ledger_id === key.ledger_id && receipt.actor === key.actor &&
    receipt.revision === terms.buyer_revision &&
    record(receipt.balances) && Object.hasOwn(receipt.balances, terms.buyer) &&
    Object.hasOwn(receipt.balances, terms.offer.payment_recipient) && Object.hasOwn(receipt.balances, terms.beneficiary) &&
    Object.values(receipt.balances).every((balance) => typeof balance === 'number' &&
      Number.isSafeInteger(balance) && balance >= 0 && balance <= 0xffff_ffff) &&
    isDeepStrictEqual(receipt.operation, paymentOperation(terms));
}

/**
 * Test-only stock for one synthetic product on one trusted ledger and canonical
 * database path. The host supplies authenticated actors, current offer and
 * policy facts, and a recovery adapter. Requests carry reviewed terms only.
 */
export class SuppliesExchange {
  #db;
  #host;
  #ledgerId;
  #product;
  #units;

  /**
   * Seed provisions an empty path. Reopen requires the matching scope and omits seed.
   * @param {string} path
   * @param {{ ledgerId: string, product: string, unitsPerOrder: number, seed?: number }} scope
   * @param {TrustedHost} host
   */
  constructor(path, { ledgerId, product, unitsPerOrder, seed }, host) {
    if (!identifier(ledgerId) || !identifier(product) || !positiveInt(unitsPerOrder) ||
        (seed !== undefined && seed !== 0 && !positiveInt(seed))) throw new Error('Invalid stock scope');
    this.#host = host;
    this.#ledgerId = ledgerId;
    this.#product = product;
    this.#units = unitsPerOrder;
    if (seed === undefined && !existsSync(path)) throw new Error('Stock history is unavailable');
    this.#db = new DatabaseSync(path, { readOnly: false });
    try {
      this.#db.exec('PRAGMA busy_timeout = 5000; PRAGMA synchronous = FULL;');
      if (seed !== undefined) this.#transaction(() => {
        this.#db.exec(`
          CREATE TABLE stock (
            singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
            ledger TEXT NOT NULL, product TEXT NOT NULL, units INTEGER NOT NULL,
            available INTEGER NOT NULL CHECK (available >= 0)
          ) STRICT;
          CREATE TABLE orders (
            id TEXT NOT NULL, actor TEXT NOT NULL, terms TEXT NOT NULL,
            status TEXT NOT NULL CHECK (status IN ('reserved', 'awaiting_payment', 'released', 'expired', 'fulfilled')),
            beneficiary TEXT NOT NULL, agent TEXT, PRIMARY KEY (actor, id)
          ) STRICT;
        `);
        this.#db.prepare('INSERT INTO stock VALUES (1, ?, ?, ?, ?)').run(ledgerId, product, unitsPerOrder, seed);
      });
      if (!this.#db.prepare('SELECT 1 FROM stock WHERE ledger = ? AND product = ? AND units = ?')
        .get(ledgerId, product, unitsPerOrder)) throw new Error('Stock scope mismatch');
    } catch (error) {
      this.#db.close();
      throw error;
    }
  }

  close() {
    this.#db.close();
  }

  /** @template T @param {() => T} apply @returns {T} */
  #transaction(apply) {
    this.#db.exec('BEGIN IMMEDIATE');
    try {
      const result = apply();
      this.#db.exec('COMMIT');
      return result;
    } catch (error) {
      if (this.#db.isTransaction) this.#db.exec('ROLLBACK');
      throw error;
    }
  }

  /** @param {string} actor @param {string} id @returns {OrderRow | undefined} */
  #order(actor, id) {
    return /** @type {OrderRow | undefined} */ (this.#db.prepare('SELECT terms, agent, status FROM orders WHERE actor = ? AND id = ?').get(actor, id));
  }

  /** @param {string} actor @param {string} id @param {State} status */
  #setStatus(actor, id, status) {
    this.#db.prepare('UPDATE orders SET status = ? WHERE actor = ? AND id = ?').run(status, actor, id);
    return { status };
  }

  /** @param {Purchase} terms @returns {Delivery} */
  #delivery({ id, beneficiary }) {
    return { id, beneficiary, product: this.#product, units: this.#units };
  }

  /** @param {Offer} offer */
  #expired(offer) {
    const now = this.#host.clock();
    if (!Number.isSafeInteger(now) || now < 0) throw new Error('Invalid authority clock');
    return now >= offer.expires_at_tick;
  }

  /** @param {Purchase} terms @param {AgentReference | null} [agent] */
  preview(terms, agent = null) {
    const offer = terms.offer;
    if (offer.ledger_id !== this.#ledgerId || offer.product !== this.#product || offer.asset !== 'synthetic_credits' ||
        !identifier(offer.offer_id) || !identifier(offer.payment_recipient) || !revision(offer.offer_revision) ||
        !positiveInt(offer.price_credits) || !revision(offer.expires_at_tick) || terms.buyer === offer.payment_recipient ||
        !identifier(terms.buyer) || !identifier(terms.beneficiary) || !revision(terms.buyer_revision) ||
        !Array.isArray(terms.seat_revisions) || terms.seat_revisions.some((seat, index, seats) =>
          !identifier(seat.group) || !revision(seat.revision) || (index > 0 && seats[index - 1].group >= seat.group))) {
      return 'invalid';
    }
    if (agent) {
      if (agent.wallet !== terms.beneficiary || !identifier(agent.agent_id) || !identifier(agent.persona) ||
          !this.#host.matchesAgent?.(this.#ledgerId, structuredClone(agent))) return 'invalid';
    } else if (terms.beneficiary !== terms.buyer) {
      return 'invalid';
    }
    const current = this.#host.currentOffer(this.#ledgerId, offer.offer_id);
    if (!current) return 'offer_unavailable';
    if (!isDeepStrictEqual(current, offer)) return 'offer_changed';
    if (this.#expired(offer)) return 'expired';
    return 'ok';
  }

  /** @param {string} actor @param {Purchase} terms @param {AgentReference | null} agent */
  #preflight(actor, terms, agent) {
    const status = this.preview(terms, agent);
    if (status !== 'ok') return status;
    return this.#host.authorizePurchase(actor, structuredClone(terms));
  }

  /** @param {string} actor Authenticated by the host. @param {Purchase} terms @param {AgentReference | null} [agent] */
  reserve(actor, terms, agent = null) {
    terms = structuredClone(terms);
    agent = structuredClone(agent);
    if (!identifier(actor) || !identifier(terms.id)) return { status: 'invalid' };
    return this.#transaction(() => {
      const order = this.#order(actor, terms.id);
      if (order) {
        if (!isDeepStrictEqual(JSON.parse(order.terms), terms) ||
            !isDeepStrictEqual(order.agent && JSON.parse(order.agent), agent)) return { status: 'conflict' };
        return { status: order.status };
      }
      const status = this.#preflight(actor, terms, agent);
      if (status !== 'ok') return { status };
      const held = this.#db.prepare('UPDATE stock SET available = available - ? WHERE available >= ?')
        .run(this.#units, this.#units);
      if (held.changes === 0) return { status: 'out_of_stock' };
      this.#db.prepare('INSERT INTO orders VALUES (?, ?, ?, ?, ?, ?)')
        .run(terms.id, actor, JSON.stringify(terms), 'reserved', terms.beneficiary, agent && JSON.stringify(agent));
      return { status: 'reserved' };
    });
  }

  /** @param {string} actor @param {string} id */
  beginPayment(actor, id) {
    return this.#transaction(() => {
      const order = this.#order(actor, id);
      if (!order) return { status: 'not_recorded' };
      if (order.status !== 'reserved' && order.status !== 'awaiting_payment') return { status: order.status };
      const terms = /** @type {Purchase} */ (JSON.parse(order.terms));
      const agent = /** @type {AgentReference | null} */ (order.agent && JSON.parse(order.agent));
      const status = this.#preflight(actor, terms, agent);
      if (status !== 'ok') return { status: order.status === 'awaiting_payment' ? order.status : status };
      this.#setStatus(actor, id, 'awaiting_payment');
      return { status: 'awaiting_payment', operation: paymentOperation(terms) };
    });
  }

  /** @param {string} actor @param {string} id */
  release(actor, id) {
    return this.#transaction(() => {
      const order = this.#order(actor, id);
      if (!order) return { status: 'not_recorded' };
      if (order.status !== 'reserved') return { status: order.status };
      const terms = /** @type {Purchase} */ (JSON.parse(order.terms));
      this.#db.prepare('UPDATE stock SET available = available + ?').run(this.#units);
      return this.#setStatus(actor, id, this.#expired(terms.offer) ? 'expired' : 'released');
    });
  }

  /** @param {string} actor @param {string} id */
  recover(actor, id) {
    return this.#transaction(() => {
      const order = this.#order(actor, id);
      if (!order) return { status: 'not_recorded' };
      const terms = /** @type {Purchase} */ (JSON.parse(order.terms));
      if (order.status === 'fulfilled') return { status: order.status, delivery: this.#delivery(terms) };
      if (order.status !== 'awaiting_payment') return { status: order.status };
      const key = { ledger_id: this.#ledgerId, actor, id };
      let receipt;
      try {
        receipt = this.#host.recoverPayment(key);
      } catch {
        return { status: 'awaiting_payment' };
      }
      // An absent lookup cannot rule out an in-flight payment.
      if (receipt == null) return { status: 'awaiting_payment' };
      if (!matchesReceipt(receipt, key, terms)) return { status: 'receipt_mismatch' };
      this.#setStatus(actor, id, 'fulfilled');
      return { status: 'fulfilled', delivery: this.#delivery(terms) };
    });
  }

  // Stock and beneficiary balances are trusted-host projections.
  available() {
    return Number(this.#db.prepare('SELECT available FROM stock').get()?.available);
  }

  /** @param {string} beneficiary */
  deliveredTo(beneficiary) {
    const row = this.#db.prepare("SELECT count(*) AS deliveries FROM orders WHERE status = 'fulfilled' AND beneficiary = ?")
      .get(beneficiary);
    return Number(row?.deliveries) * this.#units;
  }
}
