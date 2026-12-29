// @ts-check
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { createProjection } from './projection.mjs';

const draftSha256 = 'd8554b4761b72e63efac59d458bd206a2c3dc5068013a328e4b5268412df8231';

/**
 * @typedef {import('./projection.mjs').Observation} Observation
 * @typedef {import('./projection.mjs').RecoveryContext} RecoveryContext
 * @typedef {{id: string, steps: Observation[]}} DraftCase
 */

async function readDraft() {
  const path = process.env.NF_TREASURY_CONSUMER_VECTORS_PATH;
  assert.ok(path, 'Set NF_TREASURY_CONSUMER_VECTORS_PATH to the canonical treasury-v1.json');
  const bytes = await readFile(path);
  assert.equal(createHash('sha256').update(bytes).digest('hex'), draftSha256,
    'The supplied STRATCOM treasury draft differs from the pinned input');

  // The byte pin fixes the input. These local types describe only the fields read here.
  return /** @type {{cases: DraftCase[]}} */ (JSON.parse(bytes.toString('utf8')));
}

/** @param {DraftCase} scenario @param {RecoveryContext} [recovery] */
function project(scenario, recovery) {
  const projection = createProjection(scenario.id);
  return scenario.steps.map(step => {
    const view = projection.observe(step, recovery);
    assert.ok(view, 'The fixture observation matches its consumer context');
    return view;
  });
}

test('standalone treasury consumer projection of synthetic STRATCOM replies', async t => {
  const {cases} = await readDraft();
  const [crewPurchase, replaceSpender] = cases;
  assert.deepEqual(cases.map(scenario => scenario.id), ['crew-purchase', 'replace-spender']);
  const settledBalances = {pilot: 10, crew: 25, vendor: 15};

  await t.test('crew purchase stays uncertain through a lost reply and records the recovery once', () => {
    const [, moderatorStep, insufficientStep, lostStep, recoveryStep, retryStep, conflictStep] =
      crewPurchase.steps;
    const spend = {op: 'spend', from: 'crew', to: 'vendor', amount: 15, revision: 1};
    assert.deepEqual(
      [moderatorStep, insufficientStep, lostStep, recoveryStep, retryStep, conflictStep]
        .map(({actor, request, dropReply}) => [actor, request, dropReply]),
      [
        ['moderator', {...spend, id: 'denied'}, undefined],
        ['captain', {...spend, id: 'excess', amount: 41}, undefined],
        ['captain', {...spend, id: 's1'}, true],
        ['captain', {op: 'recover', id: 's1'}, undefined],
        ['captain', {...spend, id: 's1'}, undefined],
        ['captain', {...spend, id: 's1', amount: 16}, undefined],
      ],
    );
    const context = {scope: crewPurchase.id, actor: lostStep.actor, request: lostStep.request};
    const views = project(crewPurchase, context);
    const [funded, moderator, insufficient, lost, recovered, retried, conflict, balance] = views;

    assert.deepEqual(views.map(({outcome}) => [outcome.status, outcome.receipt]), [
      ['committed', 'f1'],
      ['forbidden', undefined],
      ['insufficient', undefined],
      ['uncertain', undefined],
      ['committed', 's1'],
      ['committed', 's1'],
      ['conflict', undefined],
      ['ok', undefined],
    ]);
    assert.deepEqual(views.map(({outcome}) => outcome.balances), [
      {pilot: 10, crew: 40, vendor: 0},
      undefined,
      undefined,
      undefined,
      settledBalances,
      settledBalances,
      undefined,
      settledBalances,
    ]);
    assert.equal(balance.outcome.revision, 1);

    // A reply to an ID-only lookup cannot restore the missing original request.
    const blank = createProjection(crewPurchase.id);
    assert.equal(blank.observe(recoveryStep, context), undefined);

    for (const view of [funded, moderator, insufficient, lost]) {
      assert.deepEqual(view.transferReceipts, ['f1']);
    }
    assert.deepEqual(views.map(view => view.pendingTransfers), [
      [], [], [], ['s1'], [], [], [], [],
    ]);
    for (const view of [recovered, retried, conflict, balance]) {
      assert.deepEqual(view.transferReceipts, ['f1', 's1']);
    }
    for (const view of views) {
      assert.deepEqual(view.appointmentReceipts, []);
    }
  });

  await t.test('replacement and revocation keep appointment receipts separate within a fresh scope', () => {
    const spend = {op: 'spend', from: 'crew', to: 'vendor', amount: 15};
    const appoint = {op: 'setSpender', id: 'r1', spender: 'treasurer', revision: 1};
    assert.deepEqual(replaceSpender.steps.slice(1, 9).map(({actor, request}) => [actor, request]), [
      ['moderator', {op: 'setSpender', id: 'appoint', spender: 'moderator', revision: 1}],
      ['founder', appoint],
      ['founder', appoint],
      ['captain', {...spend, id: 's2', revision: 1}],
      ['captain', {...spend, id: 's3', revision: 2}],
      ['treasurer', {...spend, id: 's4', revision: 2}],
      ['founder', {op: 'setSpender', id: 'r2', spender: null, revision: 2}],
      ['treasurer', {...spend, id: 's5', amount: 1, revision: 3}],
    ]);
    const views = project(replaceSpender);
    const [funded, moderator, appointed, retried, stale, formerSpender, spent, revoked, denied,
      balance] = views;

    assert.deepEqual(views.map(({outcome}) => [outcome.status, outcome.receipt]), [
      ['committed', 'f1'],
      ['forbidden', undefined],
      ['committed', 'r1'],
      ['committed', 'r1'],
      ['stale', undefined],
      ['forbidden', undefined],
      ['committed', 's4'],
      ['committed', 'r2'],
      ['forbidden', undefined],
      ['ok', undefined],
    ]);
    assert.deepEqual(views.map(({outcome}) => outcome.revision), [
      undefined, undefined, 2, 2, undefined, undefined, undefined, 3, undefined, 3,
    ]);
    assert.deepEqual(views.map(({outcome}) => outcome.balances), [
      undefined,
      undefined,
      undefined,
      undefined,
      undefined,
      undefined,
      settledBalances,
      undefined,
      undefined,
      settledBalances,
    ]);

    for (const view of [funded, moderator, appointed, retried, stale, formerSpender]) {
      assert.deepEqual(view.transferReceipts, ['f1']);
    }
    for (const view of [spent, revoked, denied, balance]) {
      assert.deepEqual(view.transferReceipts, ['f1', 's4']);
    }
    assert.deepEqual(views.map(view => view.appointmentReceipts), [
      [], [], ['r1'], ['r1'], ['r1'], ['r1'], ['r1'], ['r1', 'r2'], ['r1', 'r2'], ['r1', 'r2'],
    ]);
    for (const view of views) {
      assert.deepEqual(view.pendingTransfers, []);
    }
  });

  await t.test('restored consumer context resolves the original lost reply once per local scope', () => {
    // Both opaque scopes reuse the same pinned trace and operation ID.
    // These local preconditions exercise consumer isolation and serialization.
    const [funded, , , lost, recovery, retry] = crewPurchase.steps;
    const scopeA = 'scope-a';
    const scopeB = 'scope-b';
    const contextA = {scope: scopeA, actor: lost.actor, request: lost.request};
    const contextB = {...contextA, scope: scopeB};

    const first = createProjection(scopeA);
    first.observe(funded);
    const uncertain = first.observe(lost);
    assert.ok(uncertain);
    assert.equal(uncertain.outcome.status, 'uncertain');
    assert.equal(uncertain.outcome.balances, undefined);
    assert.deepEqual(uncertain.pendingTransfers, ['s1']);
    assert.deepEqual(uncertain.transferReceipts, ['f1']);
    const pendingA = first.checkpoint();

    const second = createProjection(scopeB);
    second.observe(funded);
    second.observe(lost);
    const pendingB = second.checkpoint();
    assert.throws(() => createProjection(scopeB, pendingA), /different scope/);

    const restoredA = createProjection(scopeA, pendingA);
    const restoredB = createProjection(scopeB, pendingB);
    assert.equal(restoredA.observe(recovery), undefined);
    assert.equal(restoredA.observe(recovery, contextB), undefined);
    assert.equal(restoredA.observe(recovery, {...contextA, actor: 'moderator'}), undefined);
    assert.equal(restoredA.observe(recovery, {
      ...contextA, request: {...contextA.request, amount: 16},
    }), undefined);
    assert.equal(restoredA.checkpoint(), pendingA);
    assert.equal(restoredB.observe(recovery, contextA), undefined);

    const resolved = restoredA.observe(recovery, contextA);
    assert.ok(resolved);
    assert.equal(resolved.outcome.receipt, 's1');
    assert.deepEqual(resolved.outcome.balances, settledBalances);
    assert.deepEqual(resolved.pendingTransfers, []);
    assert.deepEqual(resolved.transferReceipts, ['f1', 's1']);
    const resolvedA = restoredA.checkpoint();
    assert.equal(restoredB.checkpoint(), pendingB);

    const reopenedA = createProjection(scopeA, resolvedA);
    assert.deepEqual(reopenedA.observe(recovery, contextA), resolved);
    assert.deepEqual(reopenedA.observe(retry), resolved);
    assert.equal(reopenedA.checkpoint(), resolvedA);

    assert.deepEqual(restoredB.observe(recovery, contextB), resolved);
    assert.equal(reopenedA.checkpoint(), resolvedA);
  });
});
