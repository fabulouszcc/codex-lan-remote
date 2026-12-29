import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('..', import.meta.url));
const helper = readFileSync(new URL('../scripts/read-prediction-windows.ps1', import.meta.url), 'utf8');

test('Windows accepts only recognized prediction hints', () => {
  const hint = new RegExp('(?:' + helper.match(/^\s*\$hint = '([^']+)'/m)[1] + ')$', 'u');
  for (const s of ['按 Tab 键接受', '按 空 格 键 接 受', 'Press Tab to accept', 'Press Space to accept'])
    assert.match(s, hint);
  for (const s of ['提出后续变更要求', 'Press Tab to submit', '按 Tab 键发送', 'Press Tab to accept more'])
    assert.doesNotMatch(s, hint);
});

test('Windows helper compiles and filters OCR samples without accessing the desktop',
  { skip: process.platform !== 'win32' }, () => {
    // Compile only the native frame reader and test the pure text filter.
    // Never load the PS1, read a live desktop or alter script policies.
    const getFilter = helper.match(/^function Get-HintedPrediction[^]*?^\}/m)[0];
    const getFrame = helper.match(/^function Initialize-PredictionFrame[^]*?^'@\r?\n\}/m)[0];
    const command = String.raw`
      [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
      $ErrorActionPreference = 'Stop'
      ${getFilter}
      ${getFrame}
      Initialize-PredictionFrame
      if ((Get-HintedPrediction 'Run tests Press Tab to accept') -cne 'Run tests') { throw 'hint' }
      if ((Get-HintedPrediction 'Run tests Press Space to accept') -cne 'Run tests') { throw 'space' }
      if (Get-HintedPrediction 'Press Tab to accept') { throw 'empty' }
      if (Get-HintedPrediction 'Show details') { throw 'missing hint' }
      if (Get-HintedPrediction 'Run... Press Tab to accept') { throw 'truncated' }
      if (Get-HintedPrediction 'One Press Tab to accept Two Press Tab to accept') { throw 'duplicate' }
      [Console]::WriteLine('OK')
    `;
    const r = spawnSync('powershell.exe', ['-NoLogo', '-NoProfile', '-NonInteractive', '-Command', command],
      { cwd: root, windowsHide: true, encoding: 'utf8', timeout: 15000 });
    assert.equal(r.status, 0, r.stderr || r.error?.message);
    assert.equal(r.stdout.trim(), 'OK');
  });
