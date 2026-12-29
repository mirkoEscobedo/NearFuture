param(
    [string]$JdkBin,
    [string]$OutputDirectory = (Join-Path $PSScriptRoot 'build'),
    [string]$Tools = (Join-Path $PSScriptRoot '../tools'),
    [switch]$CoreOnly,
    [switch]$Test
)
$ErrorActionPreference = 'Stop'
$build = [IO.Directory]::CreateDirectory($OutputDirectory).FullName
$runRoot = $build
if (!$JdkBin) {
    $JdkBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { Split-Path -Parent (Get-Command javac -CommandType Application).Source }
}
$suffix = if ([IO.Path]::DirectorySeparatorChar -eq '\') { '.exe' } else { '' }
$java = Join-Path $JdkBin "java$suffix"
$javac = Join-Path $JdkBin "javac$suffix"
$jar = Join-Path $JdkBin "jar$suffix"
$separator = [IO.Path]::PathSeparator
$mainPath = Join-Path $PSScriptRoot 'src/main/java'
$corePath = Join-Path $mainPath 'exchange/core'
$testPath = Join-Path $PSScriptRoot 'src/test/java'
$classes = [IO.Directory]::CreateDirectory((Join-Path $build 'core-classes')).FullName
$coreSources = @(Get-ChildItem -LiteralPath $corePath -Recurse -Filter '*.java' | ForEach-Object FullName)
$testSources = @(Get-ChildItem -LiteralPath $testPath -Recurse -Filter '*.java' | ForEach-Object FullName)
& $javac --release 21 -proc:none -encoding UTF-8 -d $classes @coreSources @testSources
if ($LASTEXITCODE) { throw "Core javac exit $LASTEXITCODE" }

if ($Test) {
    $fixture = Join-Path $PSScriptRoot '../handoff'
    & $java -cp $classes exchange.test.CoreTest $fixture $runRoot
    if ($LASTEXITCODE) { throw "Headless tests exit $LASTEXITCODE" }
}
if ($CoreOnly) { return }

$toolsPath = (Resolve-Path -LiteralPath $Tools).Path
$sums = Join-Path $PSScriptRoot '../tools/SHA256SUMS'
$dependencies = foreach ($entry in Get-Content -LiteralPath $sums) {
    if ($entry -notmatch '^([a-fA-F0-9]{64})  ([^\\/]+\.jar)$') { throw 'Malformed pinned API manifest' }
    $expectedHash = $Matches[1]
    $dependency = Join-Path $toolsPath $Matches[2]
    $actualHash = (Get-FileHash -LiteralPath $dependency -Algorithm SHA256).Hash
    if ($expectedHash -ine $actualHash) { throw "Pinned hash mismatch: $dependency" }
    $dependency
}
$dependencyPath = $dependencies -join $separator
$pluginClasses = (New-Item -ItemType Directory -Path (Join-Path $build ('plugin-' + [guid]::NewGuid()))).FullName
$pluginSources = @(Get-ChildItem -LiteralPath $mainPath -Recurse -Filter '*.java' | ForEach-Object FullName)
& $javac --release 21 -proc:none -encoding UTF-8 -cp $dependencyPath -d $pluginClasses @pluginSources
if ($LASTEXITCODE) { throw "Plugin javac exit $LASTEXITCODE" }
if ($Test) {
    $paperTest = Join-Path $PSScriptRoot 'src/paperTest/java/exchange/paper/PaperBoundaryTest.java'
    $paperTestClasses = [IO.Directory]::CreateDirectory((Join-Path $build 'paper-test-classes')).FullName
    $classPath = "$pluginClasses$separator$dependencyPath"
    & $javac --release 21 -proc:none -encoding UTF-8 -cp $classPath -d $paperTestClasses $paperTest
    if ($LASTEXITCODE) { throw "Paper boundary javac exit $LASTEXITCODE" }
    & $java -cp "$paperTestClasses$separator$classPath" exchange.paper.PaperBoundaryTest
    if ($LASTEXITCODE) { throw "Paper boundary test exit $LASTEXITCODE" }
}
$resources = Join-Path $PSScriptRoot 'src/main/resources'
$archive = Join-Path $build 'arsenal-exchange-r1.jar'
& $jar --create --date=2026-12-28T00:00:00Z --file $archive -C $pluginClasses . -C $resources .
if ($LASTEXITCODE) { throw "Plugin jar exit $LASTEXITCODE" }
Get-FileHash -LiteralPath $archive -Algorithm SHA256 | Format-List
