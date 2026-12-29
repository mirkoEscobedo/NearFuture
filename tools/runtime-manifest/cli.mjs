// @ts-check
import { parseArgs } from 'node:util';
import { writeFile } from 'node:fs/promises';
import { captureInstallation } from './capture.mjs';

/** @param {Awaited<ReturnType<typeof captureInstallation>>} manifest */
function formatSummary({ game, compatibility, diagnostics }) {
  /** @param {string} code */
  const count = code => diagnostics.filter(diagnostic => diagnostic.code === code).length;
  const lines = [
    `Game version (user-declared): ${game.version}`,
    `Compatibility: ${compatibility.status} / ${compatibility.allowedMode}`,
    `Diagnostics: ${diagnostics.length} total (${count('UNKNOWN_GAME_BUILD')} unknown build, ` +
      `${count('UNVERIFIED_JVM')} unverified JVM, ${count('MISSING_ENABLED_MOD')} missing enabled mod, ` +
      `${count('AMBIGUOUS_MOD')} ambiguous mod)`,
    'Keep solo play and saves separate. This inventory provides no campaign certification, invite, or connection.',
  ];
  if (game.version === 'unknown') lines.push('Check the exact game build and declare it when you recapture.');
  if (count('MISSING_ENABLED_MOD') || count('AMBIGUOUS_MOD'))
    lines.push('Check the enabled mod list with your host before any private test.');
  if (count('UNVERIFIED_JVM')) lines.push('Ask the host to verify the game runtime before testing.');
  return lines.join('\n') + '\n';
}

let summary = false;
try {
  const { values } = parseArgs({ options: {
    'game-dir': { type: 'string' }, 'game-version': { type: 'string' },
    output: { type: 'string' }, summary: { type: 'boolean' }, help: { type: 'boolean' },
  } });
  summary = Boolean(values.summary);
  if (summary && values.output !== undefined)
    throw new Error('CONFLICTING_OUTPUT_OPTIONS: use either --summary or --output.');
  if (values.help) {
    process.stdout.write('Usage: node tools/runtime-manifest/cli.mjs --game-dir <installation> [--game-version <build>] [--summary | --output <json>]\n' +
      'Reads configured runtime and active mod hashes without launching the game. Unknown configurations remain legacy/read-only.\n' +
      'Use --summary for a human-readable result with diagnostic counts and no raw inventory details.\n');
  } else {
    const manifest = await captureInstallation({ gameDir: values['game-dir'], gameVersion: values['game-version'] });
    if (summary) {
      process.stdout.write(formatSummary(manifest));
    } else {
      const json = JSON.stringify(manifest, null, 2) + '\n';
      if (values.output) await writeFile(values.output, json);
      else process.stdout.write(json);
    }
  }
} catch (error) {
  // Node/OS errors may include absolute private paths: only explicit diagnostics are public.
  let message = error instanceof Error && /^[A-Z_]+: /.test(error.message)
    ? error.message : 'CAPTURE_FAILED: check arguments, file permissions and output directory; rerun --help.';
  // Capture diagnostics can include mod IDs, relative paths and filenames.
  if (summary && !/^(?:MISSING_GAME_DIR|MISSING_INSTALLATION|INVALID_GAME_VERSION|CONFLICTING_OUTPUT_OPTIONS|CAPTURE_FAILED): /.test(message)) {
    const code = message.split(':', 1)[0];
    message = code + ': check the installation folder and enabled mods locally. Leave your saves unchanged.';
  }
  process.stderr.write(JSON.stringify({ schemaVersion: 1, error: message }) + '\n');
  process.exitCode = 1;
}
