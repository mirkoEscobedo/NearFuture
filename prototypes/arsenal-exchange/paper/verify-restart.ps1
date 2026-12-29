param(
    [string]$JdkBin,
    [string]$Tools = (Join-Path $PSScriptRoot '../tools'),
    [string]$OutputDirectory = (Join-Path $PSScriptRoot 'build')
)
$ErrorActionPreference = 'Stop'
$build = [IO.Directory]::CreateDirectory($OutputDirectory).FullName
if (!$JdkBin) {
    $JdkBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { Split-Path -Parent (Get-Command javac -CommandType Application).Source }
}
$suffix = if ([IO.Path]::DirectorySeparatorChar -eq '\') { '.exe' } else { '' }
$javac = Join-Path $JdkBin "javac$suffix"
$java = Join-Path $JdkBin "java$suffix"

& (Join-Path $PSScriptRoot 'build.ps1') -Test -JdkBin $JdkBin -Tools $Tools -OutputDirectory $build
$toolsPath = (Resolve-Path -LiteralPath $Tools).Path
$sums = Join-Path $PSScriptRoot '../tools/SHA256SUMS'
$dependencies = foreach ($row in Get-Content -LiteralPath $sums) {
    if ($row -notmatch '^([a-fA-F0-9]{64})  ([^\\/]+\.jar)$') { throw 'Malformed pinned API manifest' }
    Join-Path $toolsPath $Matches[2]
}
$separator = [IO.Path]::PathSeparator
$candidate = Join-Path $build 'arsenal-exchange-r1.jar'
$fixtures = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../handoff')).Path
foreach ($row in Get-Content -LiteralPath (Join-Path $fixtures 'SHA256SUMS')) {
    if ($row -notmatch '^([a-fA-F0-9]{64})  ([^\\/]+)$') { throw 'Malformed fixture manifest' }
    if ((Get-FileHash -LiteralPath (Join-Path $fixtures $Matches[2])).Hash -ine $Matches[1]) {
        throw 'Fixture does not match the pinned bytes'
    }
}

$run = [IO.Directory]::CreateDirectory((Join-Path $build ('restart-' + [guid]::NewGuid()))).FullName
$classes = [IO.Directory]::CreateDirectory((Join-Path $run 'classes')).FullName
$classPath = (@($candidate) + $dependencies) -join $separator
$sourceRoot = Join-Path $PSScriptRoot 'src/paperTest/java/lifecycle'
$sources = @(Get-ChildItem -LiteralPath $sourceRoot -Recurse -Filter '*.java' | ForEach-Object FullName)
& $javac --release 21 -encoding UTF-8 -proc:none -cp $classPath -d $classes @sources
if ($LASTEXITCODE) { throw "Lifecycle fixture javac exit $LASTEXITCODE" }

$services = [IO.Directory]::CreateDirectory((Join-Path $classes 'META-INF/services')).FullName
[IO.File]::WriteAllText((Join-Path $services 'io.papermc.paper.registry.RegistryAccess'), 'AcceptanceRegistry')
$log = Join-Path $run 'acceptance.txt'
$expectedBells = [ordered]@{ withhold = 0; recover = 1; cold = 0 }
$assertions = 0
foreach ($phase in $expectedBells.Keys) {
    $out = & $java -cp "$classes$separator$classPath" RestartAcceptance $candidate $run $fixtures $phase
    $exitCode = $LASTEXITCODE
    $out | Tee-Object -FilePath $log -Append
    if ($exitCode) { throw "Lifecycle fixture failed in $phase with exit $exitCode" }
    $summary = @($out | Where-Object { $_ -match "^PASS phase=$phase assertions=(\d+) bells=$($expectedBells[$phase])$" })
    if ($summary.Count -ne 1 -or $summary[0] -notmatch 'assertions=(\d+)') { throw "Unexpected lifecycle result in $phase" }
    $assertions += [int]$Matches[1]
}
"PASS $assertions assertions in three JVMs with one durable eight-crate delivery and one bell call" |
    Tee-Object -FilePath $log -Append
