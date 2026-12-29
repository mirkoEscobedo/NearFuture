// @ts-check
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdtempSync, readFileSync } from 'node:fs';
import { basename, isAbsolute, join } from 'node:path';
import { test } from 'node:test';
import { isDeepStrictEqual } from 'node:util';
import { SuppliesExchange } from './exchange.mjs';

/** @typedef {Parameters<SuppliesExchange['reserve']>[1]} Purchase */
/** @typedef {NonNullable<Parameters<SuppliesExchange['reserve']>[2]>} AgentReference */
/** @typedef {Purchase['offer']} Offer */
/** @typedef {ConstructorParameters<typeof SuppliesExchange>[2]} Host */
/** @typedef {{ kind: string, actor?: string, request?: string, id?: string, current_offer?: string | null, now_tick?: number, approvals?: string | null, operation?: object, expect: { status: string, balances: string, receipt?: string } }} Step */
/** @typedef {{ schema: string, genesis: { ledger_id: string }, balance_snapshots: Record<string, Record<string, number>>, offers: Record<string, Offer>, purchase_requests: Record<string, Omit<Purchase, 'offer'> & { offer: string }>, steps: Step[] }} Example */
/** @typedef {{ schema: string, base: string, base_sha256: string,
 * agent_wallet: { id: string, authority: { kind: string, agent_id: string, persona: string } },
 * purchase: Omit<Purchase, 'offer'> & { actor: string, offer: string, quantity: number, now_tick: number, approvals: unknown[] },
 * expected_purchase_balances: Record<string, number>, denied_references: AgentReference[],
 * }} AgentExample */

const fixturePath = process.env.MARKETPLACE_FIXTURE;
const agentFixturePath = process.env.MARKETPLACE_AGENT_FIXTURE;
const scratch = process.env.MARKETPLACE_TEST_ROOT;
assert(fixturePath && isAbsolute(fixturePath), 'Set MARKETPLACE_FIXTURE to the absolute shared fixture path');
assert(agentFixturePath && isAbsolute(agentFixturePath), 'Set MARKETPLACE_AGENT_FIXTURE to the absolute shared agent fixture path');
assert(scratch && isAbsolute(scratch), 'Set MARKETPLACE_TEST_ROOT to an existing disposable runner directory');
const fixtureBytes = readFileSync(fixturePath);
const fixture = /** @type {Example} */ (JSON.parse(fixtureBytes.toString('utf8')));
assert.equal(fixture.schema, 'stratcom.marketplace.examples/1');
const agentFixture = /** @type {AgentExample} */ (JSON.parse(readFileSync(agentFixturePath, 'utf8')));
assert.equal(agentFixture.schema, 'stratcom.marketplace.agent-examples/1');
assert.equal(agentFixture.base, basename(fixturePath));
assert.equal(agentFixture.base_sha256, createHash('sha256').update(fixtureBytes).digest('hex'));

/** @param {string} name @returns {Purchase} */
function purchase(name) {
  const request = fixture.purchase_requests[name];
  assert(request && fixture.offers[request.offer], `Missing shared purchase ${name}`);
  return structuredClone({ ...request, offer: fixture.offers[request.offer] });
}

const original = purchase('original');
const scope = { ledgerId: fixture.genesis.ledger_id, product: original.offer.product, unitsPerOrder: 1 };
const paymentActor = fixture.steps.find((step) => step.kind === 'drop_reply')?.actor;
assert(paymentActor);
const actor = paymentActor;

/** @param {Purchase} request @param {Record<string, number>} balances @param {string} [payer] */
function receipt(request, balances, payer = actor) {
  // The trusted test source supplies the serialized RecoveryReceipt shape.
  const { id, ...terms } = request;
  return structuredClone({
    ledger_id: terms.offer.ledger_id, actor: payer, revision: terms.buyer_revision, balances,
    operation: { id, action: { kind: 'purchase', terms } },
  });
}

/** @param {import('node:test').TestContext} t @param {number} [seed] */
function exchange(t, seed = 1) {
  const path = join(mkdtempSync(join(scratch ?? '', 'market-')), 'supplies.db');
  const state = {
    tick: original.offer.expires_at_tick - 1,
    offer: /** @type {Offer | undefined} */ (original.offer),
    read: /** @type {Host['recoverPayment']} */ (() => undefined),
    matchesAgent: /** @type {NonNullable<Host['matchesAgent']>} */ (() => false),
    authorize: /** @type {Host['authorizePurchase']} */ ((caller, terms) =>
      caller === actor && isDeepStrictEqual(terms, original) ? 'ok' : 'forbidden'),
  };
  const host = /** @type {Host} */ ({
    clock: () => state.tick,
    currentOffer: (ledger, id) => state.offer?.ledger_id === ledger && state.offer.offer_id === id ? state.offer : undefined,
    authorizePurchase: (caller, terms) => state.authorize(caller, terms),
    matchesAgent: (ledger, recipient) => state.matchesAgent(ledger, recipient),
    recoverPayment: (key) => state.read(key),
  });
  let stock = new SuppliesExchange(path, { ...scope, seed }, host);
  t.after(() => stock.close());
  return {
    state, path, host,
    get stock() { return stock; },
    reopen() {
      stock.close();
      stock = new SuppliesExchange(path, scope, host);
    },
  };
}

test('shared marketplace decisions and lost-reply recovery', (t) => {
  const harness = exchange(t, 2);
  const { state } = harness;
  const request = purchase('original');
  let knownPayment = /** @type {ReturnType<typeof receipt> | undefined} */ (undefined);
  let lastSnapshot = fixture.balance_snapshots.initial;
  let expectedAvailable = 2;
  let expectedDelivery = 0;
  let providerReopened = false;
  const pending = new Set();
  const credits = Object.values(lastSnapshot).reduce((sum, amount) => sum + amount, 0);
  state.read = (key) => {
    assert.deepEqual(key, { ledger_id: scope.ledgerId, actor, id: key.id });
    return providerReopened && knownPayment?.operation.id === key.id ? knownPayment : undefined;
  };

  for (const [index, step] of fixture.steps.entries()) {
    const note = `shared step ${index + 1} ${step.kind} ${step.request ?? step.id ?? ''}`;
    const snapshot = fixture.balance_snapshots[step.expect.balances];
    assert(snapshot, note);
    assert.equal(Object.values(snapshot).reduce((sum, amount) => sum + amount, 0), credits, note);
    const { stock } = harness;
    if (step.kind === 'treasury_commit') {
      assert(step.actor && step.operation, note);
      const { id } = /** @type {{ id: string }} */ (step.operation);
      // Funding and appointments are provider facts and never deliver goods.
      assert.equal(stock.recover(step.actor, id).status, 'not_recorded', note);
      if (step.expect.status !== 'committed') assert.deepEqual(snapshot, lastSnapshot, note);
    } else if (step.kind === 'reopen') {
      harness.reopen();
      providerReopened = true;
    } else if (step.kind === 'recover') {
      assert(step.actor && step.id, note);
      const result = stock.recover(step.actor, step.id);
      if (step.expect.status === 'committed') {
        assert.equal(result.status, 'fulfilled', note);
        assert.deepEqual(result.delivery, { id: step.expect.receipt, beneficiary: request.beneficiary, product: scope.product, units: 1 }, note);
        expectedDelivery = 1;
        pending.delete(step.id);
      } else {
        // A provider with no record cannot clear an already dispatched hold.
        assert.equal(result.status, step.actor === actor && pending.has(step.id) ? 'awaiting_payment' : 'not_recorded', note);
      }
    } else {
      assert(step.request && step.now_tick !== undefined, note);
      const candidate = purchase(step.request);
      state.tick = step.now_tick;
      state.offer = step.current_offer ? fixture.offers[step.current_offer] : undefined;
      if (step.kind === 'preview') {
        assert.equal(stock.preview(candidate), step.expect.status, note);
      } else {
        assert(step.actor, note);
        const status = step.expect.status;
        const allowed = new Set(['uncertain', 'committed', 'insufficient']);
        state.authorize = (caller, terms) => {
          if (caller !== step.actor || !isDeepStrictEqual(terms, candidate)) return 'forbidden';
          if (status === 'invalid' || status === 'forbidden' || status === 'stale') return status;
          return allowed.has(status) ? 'ok' : 'forbidden';
        };
        const result = stock.reserve(step.actor, candidate);
        if (step.kind === 'drop_reply' || status === 'insufficient') {
          assert.equal(result.status, 'reserved', note);
          expectedAvailable--;
          pending.add(candidate.id);
          const handoff = stock.beginPayment(step.actor, candidate.id);
          const recoveredShape = receipt(candidate, snapshot);
          assert.deepEqual(handoff, { status: 'awaiting_payment', operation: recoveredShape.operation }, note);
          if (step.kind === 'drop_reply') {
            knownPayment = recoveredShape;
            assert.equal(lastSnapshot[candidate.buyer] - snapshot[candidate.buyer], candidate.offer.price_credits, note);
            assert.equal(snapshot[candidate.offer.payment_recipient] - lastSnapshot[candidate.offer.payment_recipient], candidate.offer.price_credits, note);
          } else {
            assert(lastSnapshot[candidate.buyer] < candidate.offer.price_credits, note);
          }
          assert.equal(stock.recover(step.actor, candidate.id).status, 'awaiting_payment', note);
        } else if (status === 'committed') {
          assert.equal(result.status, 'fulfilled', note);
          assert.equal(stock.recover(step.actor, candidate.id).delivery?.id, step.expect.receipt, note);
        } else {
          assert.equal(result.status, status, note);
        }
      }
    }
    if (step.kind !== 'treasury_commit' && step.kind !== 'drop_reply') assert.deepEqual(snapshot, lastSnapshot, note);
    assert.equal(harness.stock.available(), expectedAvailable, note);
    assert.equal(harness.stock.deliveredTo(request.beneficiary), expectedDelivery, note);
    lastSnapshot = snapshot;
  }
  assert.equal(expectedDelivery, 1);
  assert.equal(harness.stock.deliveredTo(fixture.purchase_requests.wrong_beneficiary.beneficiary), 0);
});

test('competing orders cannot overbook and only unsubmitted stock can be released', (t) => {
  const { stock, state, host, path } = exchange(t);
  const secondActor = 'other-coordinator';
  state.authorize = (caller, terms) => (caller === actor || caller === secondActor) &&
    isDeepStrictEqual(terms, original) ? 'ok' : 'forbidden';
  const secondHandle = new SuppliesExchange(path, scope, host);
  t.after(() => secondHandle.close());
  assert.equal(stock.reserve('moderator', original).status, 'forbidden');
  assert.equal(stock.reserve(actor, original).status, 'reserved');
  assert.equal(secondHandle.reserve(secondActor, original).status, 'out_of_stock');
  assert.equal(secondHandle.release('moderator', original.id).status, 'not_recorded');
  assert.equal(stock.release(actor, original.id).status, 'released');
  assert.equal(stock.release(actor, original.id).status, 'released');
  assert.equal(stock.available(), 1);
  assert.equal(stock.beginPayment(actor, original.id).status, 'released');
  assert.equal(secondHandle.reserve(secondActor, original).status, 'reserved');
  assert.equal(stock.recover(actor, original.id).status, 'released');
  state.offer = fixture.offers.revised;
  assert.equal(stock.beginPayment(secondActor, original.id).status, 'offer_changed');
  state.offer = original.offer;
  state.tick = original.offer.expires_at_tick;
  assert.equal(stock.beginPayment(secondActor, original.id).status, 'expired');
  assert.equal(stock.release(secondActor, original.id).status, 'expired');
  assert.equal(stock.available(), 1);
});

test('recovery requires an independently returned, exactly bound purchase receipt', (t) => {
  const harness = exchange(t);
  const { stock, state } = harness;
  const settled = receipt(original, fixture.balance_snapshots.settled);
  assert.equal(stock.reserve(actor, original).status, 'reserved');
  assert.deepEqual(stock.beginPayment(actor, original.id), { status: 'awaiting_payment', operation: settled.operation });
  assert.deepEqual(stock.beginPayment(actor, original.id), { status: 'awaiting_payment', operation: settled.operation });
  state.read = () => { throw new Error('test provider unavailable'); };
  assert.equal(stock.recover(actor, original.id).status, 'awaiting_payment');
  state.tick = original.offer.expires_at_tick + 1;
  assert.deepEqual(stock.beginPayment(actor, original.id), { status: 'awaiting_payment' });
  assert.equal(stock.release(actor, original.id).status, 'awaiting_payment');
  assert.equal(stock.recover('moderator', original.id).status, 'not_recorded');

  const { operation } = settled;
  const { terms } = operation.action;
  const wrongTerms = [
    { ...terms, buyer: terms.beneficiary === 'crew' ? 'club' : 'crew' },
    { ...terms, buyer_revision: terms.buyer_revision + 1 },
    { ...terms, seat_revisions: [] },
    { ...terms, beneficiary: 'redirected-wallet' },
    ...[
      { ledger_id: 'other-ledger' }, { offer_id: 'other-offer' }, { offer_revision: terms.offer.offer_revision + 1 },
      { price_credits: terms.offer.price_credits + 1 }, { payment_recipient: 'other-vendor' },
      { expires_at_tick: terms.offer.expires_at_tick + 1 }, { product: 'training-fuel' }, { asset: 'game_supplies' },
    ].map((change) => ({ ...terms, offer: { ...terms.offer, ...change } })),
  ];
  const wrongReceipts = [
    { ...settled, ledger_id: 'other-ledger' },
    { ...settled, actor: 'other-actor' },
    { ...settled, revision: settled.revision + 1 },
    { ...settled, balances: {} },
    { ...settled, operation: { ...operation, id: 'other-id' } },
    { ...settled, operation: { id: operation.id, action: { kind: 'transfer' } } },
    ...wrongTerms.map((change) => ({ ...settled, operation: { ...operation, action: { kind: 'purchase', terms: change } } })),
  ];
  for (const wrong of wrongReceipts) {
    state.read = () => wrong;
    assert.equal(stock.recover(actor, original.id).status, 'receipt_mismatch');
    assert.equal(stock.available(), 0);
    assert.equal(stock.deliveredTo(original.beneficiary), 0);
  }
  harness.reopen();
  state.read = (key) => {
    assert.deepEqual(key, { ledger_id: settled.ledger_id, actor: settled.actor, id: operation.id });
    return settled;
  };
  assert.equal(harness.stock.recover(actor, original.id).status, 'fulfilled');
  assert.equal(harness.stock.deliveredTo(original.beneficiary), 1);
});

test('registered agent identity, persona, and wallet bind delivery without a spending grant', (t) => {
  const harness = exchange(t);
  const { state } = harness;
  const wallet = agentFixture.agent_wallet;
  const registered = { agent_id: wallet.authority.agent_id, persona: wallet.authority.persona, wallet: wallet.id };
  const { actor: coordinator, offer, quantity, now_tick, approvals, ...request } = agentFixture.purchase;
  const terms = { ...request, offer: fixture.offers[offer] };
  assert.equal(wallet.authority.kind, 'agent');
  assert.equal(quantity, scope.unitsPerOrder);
  assert.equal(registered.wallet, terms.beneficiary);
  assert.equal(approvals.length, terms.seat_revisions.length);
  const settled = receipt(terms, agentFixture.expected_purchase_balances, coordinator);
  state.tick = now_tick;
  state.offer = terms.offer;
  state.authorize = (caller, candidate) => caller === coordinator && isDeepStrictEqual(candidate, terms) ? 'ok' : 'forbidden';
  state.matchesAgent = (ledger, reference) => ledger === scope.ledgerId && isDeepStrictEqual(reference, registered);
  assert.equal(harness.stock.preview(terms, registered), 'ok');
  assert.equal(harness.stock.preview(terms), 'invalid');
  assert.equal(harness.stock.reserve(coordinator, terms).status, 'invalid');
  for (const reference of agentFixture.denied_references) {
    assert.equal(harness.stock.preview(terms, reference), 'invalid');
    assert.equal(harness.stock.reserve(coordinator, terms, reference).status, 'invalid');
  }
  assert.equal(harness.stock.reserve(coordinator, {
    ...terms, id: 'random-beneficiary', beneficiary: fixture.purchase_requests.wrong_beneficiary.beneficiary,
  }, registered).status, 'invalid');
  for (const unrelatedActor of Object.values(registered)) {
    assert.equal(harness.stock.reserve(unrelatedActor, terms, registered).status, 'forbidden');
  }
  assert.equal(harness.stock.available(), 1);
  assert.equal(harness.stock.reserve(coordinator, terms, registered).status, 'reserved');
  harness.reopen();
  for (const reference of agentFixture.denied_references) {
    assert.equal(harness.stock.reserve(coordinator, terms, reference).status, 'conflict');
  }
  assert.equal(harness.stock.beginPayment(registered.persona, terms.id).status, 'not_recorded');
  assert.deepEqual(harness.stock.beginPayment(coordinator, terms.id), { status: 'awaiting_payment', operation: settled.operation });
  assert.equal(harness.stock.recover(coordinator, terms.id).status, 'awaiting_payment');
  state.matchesAgent = () => false;
  state.authorize = () => 'forbidden';
  harness.reopen();
  assert.equal(harness.stock.reserve(coordinator, { ...terms, beneficiary: terms.buyer }, registered).status, 'conflict');
  assert.deepEqual(harness.stock.beginPayment(coordinator, terms.id), { status: 'awaiting_payment' });
  const incompleteBalances = { ...settled.balances };
  delete incompleteBalances[registered.wallet];
  state.read = () => ({ ...settled, balances: incompleteBalances });
  assert.equal(harness.stock.recover(coordinator, terms.id).status, 'receipt_mismatch');
  state.read = (key) => {
    assert.deepEqual(key, { ledger_id: scope.ledgerId, actor: coordinator, id: terms.id });
    return settled;
  };
  assert.equal(harness.stock.recover(registered.persona, terms.id).status, 'not_recorded');
  const delivery = { id: terms.id, beneficiary: registered.wallet, product: scope.product, units: quantity };
  assert.deepEqual(harness.stock.recover(coordinator, terms.id), { status: 'fulfilled', delivery });
  harness.reopen();
  assert.deepEqual(harness.stock.recover(coordinator, terms.id), { status: 'fulfilled', delivery });
  assert.equal(harness.stock.deliveredTo(registered.wallet), quantity);
  for (const other of [registered.persona, registered.agent_id, terms.buyer]) {
    assert.equal(harness.stock.deliveredTo(other), 0);
  }
});

test('process exits after durable handoff and fulfillment recover the same one delivery', (t) => {
  const harness = exchange(t);
  assert.equal(harness.stock.reserve(actor, original).status, 'reserved');
  const script = `
    import assert from 'node:assert/strict';
    import { readFileSync } from 'node:fs';
    const { SuppliesExchange } = await import(process.argv[1]);
    const { path, scope, actor, original, returnReceipt, stage } = JSON.parse(readFileSync(0, 'utf8'));
    const stock = new SuppliesExchange(path, scope, {
      clock: () => original.offer.expires_at_tick - 1,
      currentOffer: () => original.offer,
      authorizePurchase: () => 'ok',
      recoverPayment: () => returnReceipt,
    });
    if (stage === 'handoff') {
      assert.equal(stock.beginPayment(actor, original.id).status, 'awaiting_payment');
      process.exit(81);
    }
    assert.equal(stock.recover(actor, original.id).status, 'fulfilled');
    process.exit(82);
  `;
  const moduleUrl = new URL('./exchange.mjs', import.meta.url).href;
  const data = { path: harness.path, scope, actor, original, returnReceipt: receipt(original, fixture.balance_snapshots.settled) };
  const handoff = spawnSync(process.execPath, ['--input-type=module', '--eval', script, moduleUrl], {
    input: JSON.stringify({ ...data, stage: 'handoff' }), encoding: 'utf8', timeout: 10_000,
  });
  assert.ifError(handoff.error);
  assert.equal(handoff.status, 81, handoff.stderr);
  harness.reopen();
  assert.equal(harness.stock.release(actor, original.id).status, 'awaiting_payment');
  assert.equal(harness.stock.available(), 0);
  const fulfill = spawnSync(process.execPath, ['--input-type=module', '--eval', script, moduleUrl], {
    input: JSON.stringify({ ...data, stage: 'fulfill' }), encoding: 'utf8', timeout: 10_000,
  });
  assert.ifError(fulfill.error);
  assert.equal(fulfill.status, 82, fulfill.stderr);
  harness.reopen();
  const result = harness.stock.recover(actor, original.id);
  assert.equal(result.status, 'fulfilled');
  assert.deepEqual(harness.stock.recover(actor, original.id), result);
  assert.equal(harness.stock.deliveredTo(original.beneficiary), 1);
  assert.equal(harness.stock.available(), 0);
});
