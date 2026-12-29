import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { installation } from './support/installation.mjs';

const cli = fileURLToPath(new URL('../../tools/runtime-manifest/cli.mjs', import.meta.url));

/** @param {...string} args */
function runCli(...args) {
  return spawnSync(process.execPath, [cli, ...args], { encoding: 'utf8', timeout: 10000 });
}

test('summary reports the declared build and counts without exposing inventory details', async t => {
  const root = await installation(t, {
    'mods/enabled_mods.json': '{"enabledMods":["nexerelin","summary-canary-missing"]}',
  });
  const result = runCli('--game-dir', root, '--game-version', '0.98a-RC8', '--summary');

  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stderr, '');
  assert.match(result.stdout, /^Game version \(user-declared\): 0\.98a-RC8$/m);
  assert.match(result.stdout, /^Compatibility: unknown \/ legacy-read-only$/m);
  assert.match(result.stdout, /^Diagnostics: 1 total \(0 unknown build, 0 unverified JVM, 1 missing enabled mod, 0 ambiguous mod\)$/m);
  assert.match(result.stdout, /Keep solo play and saves separate/);
  assert.match(result.stdout, /no campaign certification, invite, or connection/);
  assert.ok(!result.stdout.includes(root));
  assert.doesNotMatch(result.stdout, /nexerelin|summary-canary-missing|starfarer\.api\.jar|mods[/\\]|-Xmx4g|private\.token|secret|[a-f0-9]{64}/i);
});

test('summary marks an omitted build unknown and suggests recapture', async t => {
  const root = await installation(t);
  const result = runCli('--game-dir', root, '--summary');

  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stderr, '');
  assert.match(result.stdout, /^Game version \(user-declared\): unknown$/m);
  assert.match(result.stdout, /1 unknown build/);
  assert.match(result.stdout, /Check the exact game build and declare it when you recapture/);
});

test('summary refuses output before capture and leaves an existing output file intact', async t => {
  const root = await installation(t);
  const output = join(root, 'manifest.json');
  await writeFile(output, 'keep this content\n');

  const result = runCli('--summary', '--output', output);

  assert.equal(result.status, 1);
  assert.equal(result.stdout, '');
  assert.match(JSON.parse(result.stderr).error, /^CONFLICTING_OUTPUT_OPTIONS:/);
  assert.equal(await readFile(output, 'utf8'), 'keep this content\n');
});

test('summary still fails on invalid inventory inputs', async t => {
  const root = await installation(t, { 'mods/enabled_mods.json': 'null' });
  const result = runCli('--game-dir', root, '--summary');

  assert.equal(result.status, 1);
  assert.equal(result.stdout, '');
  assert.match(JSON.parse(result.stderr).error, /^INVALID_ENABLED_MODS:/);
});

test('default stdout and output file still contain the full JSON inventory', async t => {
  const root = await installation(t);
  const output = join(root, 'manifest.json');
  const stdoutResult = runCli('--game-dir', root);
  const outputResult = runCli('--game-dir', root, '--output', output);

  assert.equal(stdoutResult.status, 0, stdoutResult.stderr);
  assert.equal(outputResult.status, 0, outputResult.stderr);
  assert.equal(outputResult.stdout, '');
  const manifest = JSON.parse(stdoutResult.stdout);
  assert.deepEqual(manifest.enabledModIds, ['nexerelin']);
  assert.ok(manifest.artifacts.length > 0);
  assert.equal(await readFile(output, 'utf8'), stdoutResult.stdout);
});

test('summary hides private file and mod names on capture errors', async t => {
  const root = await installation(t, {
    'mods/Nex/mod_info.json': '{"id":"nexerelin","version":"1","jars":["private-canary.jar"]}',
  });
  const result = runCli('--summary', '--game-dir', root, '--game-version', '0.98.5a-RC10');
  assert.equal(result.status, 1);
  assert.equal(result.stdout, '');
  assert.match(JSON.parse(result.stderr).error, /^MISSING_INPUT: check the installation folder/);
  assert.ok(!result.stderr.includes(root));
  assert.doesNotMatch(result.stderr, /mods[/\\]|private-canary|nexerelin/i);
});

test('zero diagnostics on a declared RC10 build cannot certify a campaign', async t => {
  const root = await installation(t, { 'mods/enabled_mods.json': '{"enabledMods":[]}' });
  const result = runCli('--summary', '--game-dir', root, '--game-version', '0.98.5a-RC10');
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /0\.98\.5a-RC10/);
  assert.match(result.stdout, /Diagnostics: 0 total/);
  assert.match(result.stdout, /unknown \/ legacy-read-only/);
  assert.match(result.stdout, /no campaign certification/);
});
