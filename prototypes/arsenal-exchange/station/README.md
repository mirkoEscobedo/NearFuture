# Arsenal Exchange r1 station

The Python 3.13 runner owns the fictional North Gate replay in a disposable SQLite
database. Revision 041 opens at index 100. Closing North Gate advances to 042,
with index 128 and work for eight crates. The pinned shipment advances to 043.
North Gate stays closed, the freight bypass arrives, work reaches zero, and the
index reaches 106. The 043 bulletin and receipt carry the same arrival ID.

## Run a disposable exchange in PowerShell

Run these commands from this prototype's station directory. For a Paper integration
run, give Paper the same private spool and let it publish its completion report.
The manual staging commands below simulate that report for a station-only run.

~~~powershell
$stationDemo = Join-Path (Get-Location).Path ('demo-' + [guid]::NewGuid().ToString('N'))
$stationState = Join-Path $stationDemo 'state'
$stationSpool = Join-Path $stationDemo 'spool'
New-Item -ItemType Directory -Path $stationDemo, $stationSpool | Out-Null

py -3.13 -B .\station.py --state $stationState --spool $stationSpool start
py -3.13 -B .\station.py --state $stationState --spool $stationSpool close-north-gate

Copy-Item -LiteralPath '..\handoff\report.json' -Destination (Join-Path $stationSpool 'report.stage')
Move-Item -LiteralPath (Join-Path $stationSpool 'report.stage') -Destination (Join-Path $stationSpool 'report.json')

py -3.13 -B .\station.py --state $stationState --spool $stationSpool process-once --withhold-after-commit
if ($LASTEXITCODE -ne 75) { throw 'Expected the committed response to be withheld' }
Get-Content -Raw -LiteralPath (Join-Path $stationSpool 'bulletin.json')

py -3.13 -B .\station.py --state $stationState --spool $stationSpool process-once
Get-Content -Raw -LiteralPath (Join-Path $stationSpool 'bulletin.json')
Get-Content -Raw -LiteralPath (Join-Path $stationSpool 'receipt.json')
~~~

The first bulletin read shows 042. The next process reports `duplicate` and
publishes 043 and the committed receipt. For a normal delivery, omit
`--withhold-after-commit` from the first `process-once` invocation.
Subsequent retries leave identical published files untouched.

## Transport and recovery

- Omit `--spool` to run `start` and `close-north-gate` without file exchange.
  Supply a separate existing private local spool to opt in on each invocation.
  Use one state directory per spool and keep directory paths fixed during runs.
- The station reads only the fixed, bounded spool filenames. The handoff
  samples provide the exact compact UTF-8 wire format with one trailing LF.
  The station keeps state in `state\station.sqlite3`.
- `process-once` exits 0 on commit, duplicate, or an empty inbox. Exit 1
  indicates rejected input or an I/O failure. Exit 75 indicates an intentionally
  withheld first response after a successful commit and before publication.
- The station publishes each output by atomic replacement. A process interrupted
  during publication can leave the bulletin ahead of the receipt. Run
  `process-once` again to recover both from the committed state, even with an
  empty inbox. Paper owns the lifetime of `report.json`.

## Verify and clean up

~~~powershell
py -3.13 -B -m unittest discover -s . -p 'test_*.py' -v
~~~

The tests create disposable state beneath this directory and clean it up. After
the manual demo and any consumers finish, remove its known files and directories.

~~~powershell
Remove-Item -Force -ErrorAction Stop -LiteralPath (Join-Path $stationSpool 'report.json'),
    (Join-Path $stationSpool 'bulletin.json'),
    (Join-Path $stationSpool 'receipt.json'),
    (Join-Path $stationState 'station.sqlite3')
Remove-Item -ErrorAction Stop -LiteralPath $stationSpool, $stationState
Remove-Item -ErrorAction Stop -LiteralPath $stationDemo
~~~
