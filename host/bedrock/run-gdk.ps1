# Launches or attaches to unmodified Minecraft: Bedrock Edition (Windows GDK Client)
# with the standalone Marrow C++20 D3D12 RenderDragon overlay host (`marrow_bedrock_client.dll`).
#
# Examples:
#   .\host\bedrock\run-gdk.ps1 -ModDir examples\grapple
#   .\host\bedrock\run-gdk.ps1 -AttachRunning
#   .\host\bedrock\run-gdk.ps1 -DryRun
param(
    [string]$Aumid = "Microsoft.MinecraftUWP_8wekyb3d8bbwe!Game",
    [string]$ClientExe = "",
    [switch]$AttachRunning,
    [int]$AttachPid = 0,
    [string]$ModDir = "",
    [string[]]$Clot = @(),
    [string]$InstanceDir = "",
    [string]$VanillaRpDir = "",
    [string]$McVersion = "bedrock:26.71",
    [string]$BuildDir = "",
    [string]$RuntimeDll = "",
    [int]$AgentPort = 0,
    [string]$Connect = "",
    [switch]$Hidden,
    [switch]$WaitForExit,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
$bedrockDir = $PSScriptRoot
$repoRoot   = (Resolve-Path (Join-Path $bedrockDir "..\..")).Path
$buildDir   = if ($BuildDir) { if ([System.IO.Path]::IsPathRooted($BuildDir)) { $BuildDir } else { Join-Path $bedrockDir $BuildDir } } else { Join-Path $bedrockDir "build" }
$launcher   = Join-Path $buildDir "marrow_gdk_launcher.exe"
$hostDll    = Join-Path $buildDir "marrow_bedrock_client.dll"
$runtimeDll = if ($RuntimeDll) { if ([System.IO.Path]::IsPathRooted($RuntimeDll)) { $RuntimeDll } else { Join-Path $repoRoot $RuntimeDll } } else { Join-Path $repoRoot "packages\runtime\build\marrow.dll" }
$cliExe     = Join-Path $repoRoot "cli\build\marrow.exe"
$sigsToml   = Join-Path $bedrockDir "bedrock_sigs.toml"

if (-not (Test-Path $launcher) -or -not (Test-Path $hostDll)) {
    Write-Host "[marrow-gdk] Building standalone C++20 Bedrock host..."
    & (Join-Path $bedrockDir "build-bedrock.ps1")
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

if (-not (Test-Path $runtimeDll)) {
    Write-Error "Marrow runtime DLL not found at $runtimeDll (build packages/runtime first)"
    exit 1
}

if (-not $InstanceDir) {
    $InstanceDir = Join-Path $env:APPDATA "Minecraft Bedrock\marrow-instances\default"
}
New-Item -ItemType Directory -Force -Path $InstanceDir | Out-Null

# Auto-discover vanilla Bedrock resource pack for default8.png ASCII font when installed via Store/GDK.
if (-not $VanillaRpDir) {
    $pkg = Get-AppxPackage -Name "Microsoft.MinecraftUWP" -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($pkg -and $pkg.InstallLocation) {
        $candRp = Join-Path $pkg.InstallLocation "data\resource_packs\vanilla"
        if (Test-Path $candRp) {
            $VanillaRpDir = $candRp
        }
    }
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
    Write-Host "[marrow-gdk] Fusing '$modName' for $McVersion -> $fusedPath"
    & $cliExe fuse $modAbs -o $fusedPath --compile --mc $McVersion --allow-java-mods --sdk $repoRoot
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    $resolvedClots.Add($fusedPath)
}

$launchArgs = [System.Collections.Generic.List[string]]::new()
if ($ClientExe) {
    $launchArgs.Add("--client"); $launchArgs.Add((Resolve-Path $ClientExe).Path)
} elseif ($AttachPid -gt 0) {
    $launchArgs.Add("--attach-pid"); $launchArgs.Add("$AttachPid")
} elseif ($AttachRunning) {
    $launchArgs.Add("--attach-running")
} else {
    $launchArgs.Add("--aumid"); $launchArgs.Add($Aumid)
}

$launchArgs.Add("--host-dll");     $launchArgs.Add($hostDll)
$launchArgs.Add("--runtime");      $launchArgs.Add($runtimeDll)
$launchArgs.Add("--instance-dir"); $launchArgs.Add($InstanceDir)
$launchArgs.Add("--sigs");         $launchArgs.Add($sigsToml)
if ($VanillaRpDir) {
    $launchArgs.Add("--vanilla-rp"); $launchArgs.Add($VanillaRpDir)
}
if ($AgentPort -gt 0) {
    $launchArgs.Add("--agent-port"); $launchArgs.Add("$AgentPort")
}
if ($Connect) {
    $launchArgs.Add("--connect"); $launchArgs.Add($Connect)
}
if ($Hidden) {
    $launchArgs.Add("--hidden")
}
foreach ($c in $resolvedClots) {
    $launchArgs.Add("--clot"); $launchArgs.Add($c)
}
if ($WaitForExit) { $launchArgs.Add("--wait") }
if ($DryRun)      { $launchArgs.Add("--dry-run") }

Write-Host "[marrow-gdk] Press F9 in-game to toggle MarrowOverlayScene."
Write-Host "[marrow-gdk] Drive state: `"$cliExe`" drive state --game-dir `"$InstanceDir`""
Write-Host "[marrow-gdk] Capture PNG: `"$cliExe`" drive shot -o gdk.png --game-dir `"$InstanceDir`""
& $launcher @launchArgs
exit $LASTEXITCODE
