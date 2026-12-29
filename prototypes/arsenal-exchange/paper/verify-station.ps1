param(
    [string]$JdkBin,
    [string]$OutputDirectory = (Join-Path $PSScriptRoot 'build'),
    [string]$Python = 'python'
)
$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    $core = (Resolve-Path -LiteralPath (Join-Path $OutputDirectory 'core-classes')).Path
    $root = (New-Item -ItemType Directory -Path (Join-Path $OutputDirectory ('station-replay-' + [guid]::NewGuid()))).FullName
    $paperState = Join-Path $root 'paper-state'
    $stationState = Join-Path $root 'station-state'
    $spool = (New-Item -ItemType Directory -Path (Join-Path $root 'spool')).FullName
    $offline = Join-Path $root 'spool-offline'
    if (!$JdkBin) {
        $JdkBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { Split-Path -Parent (Get-Command javac -CommandType Application).Source }
    }
    $suffix = if ([IO.Path]::DirectorySeparatorChar -eq '\') { '.exe' } else { '' }
    $java = Join-Path $JdkBin "java$suffix"
    $lines = [Collections.Generic.List[string]]::new()

    function Assert-Match([string]$actual, [string]$expected) {
        if ($actual -notmatch $expected) { throw "Expected $expected in $actual" }
    }
    function Invoke-Paper([string]$action, [string]$expected) {
        $out = & $java -cp $core exchange.test.Headless $paperState $spool $action
        if ($LASTEXITCODE) { throw "Java failed at $action" }
        Assert-Match ($out -join [Environment]::NewLine) $expected
        $lines.Add("Paper $action")
        foreach ($line in $out) { $lines.Add($line) }
    }
    function Invoke-Station([string]$action, [string]$expected, [switch]$Withhold) {
        $withholdArg = @()
        $exit = 0
        if ($Withhold) {
            $withholdArg = @('--withhold-after-commit')
            $exit = 75
        }
        $out = & $Python -B ../station/station.py --state $stationState --spool $spool $action @withholdArg
        if ($LASTEXITCODE -ne $exit) { throw "Station failed at $action with exit $LASTEXITCODE" }
        if ($expected) { Assert-Match ($out -join [Environment]::NewLine) $expected }
        $lines.Add("Station $action exited $exit")
        foreach ($line in $out) { $lines.Add($line) }
    }

    Invoke-Station start '"status":"ready","revision":41'
    Invoke-Paper poll 'revision=041 .*gate=open index=100'
    Invoke-Station close-north-gate '"status":"gate-closed","revision":42'
    Invoke-Paper poll 'revision=042 .*gate=closed index=128'
    Invoke-Paper solo-claim 'delivered=0 pending=false'
    Invoke-Paper solo-bypass 'delivered=0 pending=false'
    Move-Item -LiteralPath $spool -Destination $offline
    Invoke-Paper solo-unload 'delivered=8 pending=true'
    Invoke-Paper poll 'link=delayed announced=false'
    if (Test-Path -LiteralPath (Join-Path $offline 'report.json')) {
        throw 'Report was published while disconnected'
    }
    Move-Item -LiteralPath $offline -Destination $spool
    Invoke-Paper poll 'delivered=8 pending=true'
    $report = Join-Path $spool 'report.json'
    if ((Get-FileHash $report).Hash -ne (Get-FileHash '../handoff/report.json').Hash) {
        throw 'Wire report differs from the immutable sample'
    }
    Invoke-Station process-once -Withhold
    Invoke-Paper poll 'revision=042 .*pending=true'
    Invoke-Station process-once '"status":"duplicate","revision":43'
    Invoke-Paper poll 'link=current announced=true[\s\S]+revision=043 .*gate=closed index=106 .*delivered=8 pending=false arrivalId=north-gate-arrival-043'
    Invoke-Station process-once '"status":"duplicate","revision":43'
    Invoke-Paper poll 'link=current announced=false[\s\S]+revision=043'
    [IO.File]::WriteAllBytes((Join-Path $spool 'bulletin.json'),
        [IO.File]::ReadAllBytes((Resolve-Path '../handoff/042.json')))
    Invoke-Paper poll 'link=delayed announced=false[\s\S]+Stale bulletin[\s\S]+revision=043'
    $lines.Add('PASS real Java and Python file exchange, withheld reply, process restarts, duplicate and stale replay')
    $evidence = Join-Path $root 'evidence.txt'
    [IO.File]::WriteAllLines($evidence, $lines)
    Get-Content -LiteralPath $evidence
    Write-Output $evidence
} finally {
    Pop-Location
}
