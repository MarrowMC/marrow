# Launches unmodified Minecraft: Bedrock Dedicated Server (Windows) with the standalone
# Marrow native C++20 Bedrock host (`marrow_bedrock_server.dll` + `marrow.dll`).
#
# Examples:
#   .\host\bedrock\run-bds.ps1 -BdsExe <path>\bedrock_server.exe -ModDir examples\grapple
#   .\host\bedrock\run-bds.ps1 -BdsExe <path>\bedrock_server.exe -Clot mypack.clot
param(
    [Parameter(Mandatory = $true)]
    [string]$BdsExe,
    [string]$ModDir = "",
    [string[]]$Clot = @(),
    [string]$GameDir = "",
    [string]$WorldDir = "",
    [string]$McVersion = "bedrock:26.71",
    [string]$BuildDir = "",
    [string]$RuntimeDll = "",
    [int]$AgentPort = 0,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
$bedrockDir = $PSScriptRoot
$repoRoot   = (Resolve-Path (Join-Path $bedrockDir "..\..")).Path
$buildDir   = if ($BuildDir) { if ([System.IO.Path]::IsPathRooted($BuildDir)) { $BuildDir } else { Join-Path $bedrockDir $BuildDir } } else { Join-Path $bedrockDir "build" }
$launcher   = Join-Path $buildDir "marrow_bds_launcher.exe"
$hostDll    = Join-Path $buildDir "marrow_bedrock_server.dll"
$runtimeDll = if ($RuntimeDll) { if ([System.IO.Path]::IsPathRooted($RuntimeDll)) { $RuntimeDll } else { Join-Path $repoRoot $RuntimeDll } } else { Join-Path $repoRoot "packages\runtime\build\marrow.dll" }
$cliExe     = Join-Path $repoRoot "cli\build\marrow.exe"
$sigsToml   = Join-Path $bedrockDir "bedrock_sigs.toml"

if (-not (Test-Path $launcher) -or -not (Test-Path $hostDll)) {
    Write-Host "[marrow-bds] Building standalone C++20 Bedrock host..."
    & (Join-Path $bedrockDir "build-bedrock.ps1")
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

if (-not (Test-Path $runtimeDll)) {
    Write-Error "Marrow runtime DLL not found at $runtimeDll (build packages/runtime first)"
    exit 1
}

$resolvedClots = [System.Collections.Generic.List[string]]::new()
foreach ($c in $Clot) {
    if ($c) { $resolvedClots.Add((Resolve-Path $c).Path) }
}

if ($ModDir) {
    if (-not (Test-Path $cliExe)) {
        Write-Error "Marrow CLI not found at $cliExe (build cli.main first)"
        exit 1
    }
    $modAbs = (Resolve-Path $ModDir).Path
    $modName = Split-Path -Leaf $modAbs
    $outDir = Join-Path $buildDir "staged_clots"
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $fusedPath = Join-Path $outDir "$modName.bedrock.clot"
    Write-Host "[marrow-bds] Fusing '$modName' for $McVersion -> $fusedPath"
    & $cliExe fuse $modAbs -o $fusedPath --compile --mc $McVersion --allow-java-mods --sdk $repoRoot
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    $resolvedClots.Add($fusedPath)
}

$bdsAbs = (Resolve-Path $BdsExe).Path
if (-not $GameDir) { $GameDir = Split-Path -Parent $bdsAbs }
if (-not $WorldDir) { $WorldDir = Join-Path $GameDir "worlds\Bedrock level" }

$launchArgs = [System.Collections.Generic.List[string]]::new()
$launchArgs.Add("--bds");      $launchArgs.Add($bdsAbs)
$launchArgs.Add("--host-dll"); $launchArgs.Add($hostDll)
$launchArgs.Add("--runtime");  $launchArgs.Add($runtimeDll)
$launchArgs.Add("--game-dir"); $launchArgs.Add($GameDir)
$launchArgs.Add("--world-dir");$launchArgs.Add($WorldDir)
$launchArgs.Add("--sigs");     $launchArgs.Add($sigsToml)
if ($AgentPort -gt 0) {
    $launchArgs.Add("--agent-port"); $launchArgs.Add("$AgentPort")
}
foreach ($c in $resolvedClots) {
    $launchArgs.Add("--clot"); $launchArgs.Add($c)
}
if ($DryRun) {
    $launchArgs.Add("--dry-run")
}

Write-Host "[marrow-bds] Agent drive tip: `"$cliExe`" drive state --game-dir `"$GameDir`""
& $launcher @launchArgs
exit $LASTEXITCODE
