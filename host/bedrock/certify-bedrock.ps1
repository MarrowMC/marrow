<#
.SYNOPSIS
    Runs every Bedrock host check, including the signature check against the real binaries.
.DESCRIPTION
    Runs the complete standalone Bedrock verification pipeline:
      1. ABI schema parity (`marrow abi-gen --check`) and DAG / strict-wiring verification
      2. C11 CrossLangWireTest
      3. C++20 BedrockHostIntegrationTest (with live marrow.dll + bedrock_sigs.toml)
      4. C++20 BedrockClientWarpTest (D3D12 WARP UI48 + 3D depth occlusion + Look-Grade + live DXGI hook)
      5. `marrow_sig_audit` signature-drift verification against real BDS/GDK binaries (when present)
      6. `marrow fuse --compile --mc bedrock:26.71` for two example mods, booted through the host tests
#>
param(
    [string]$BuildDir = "",
    [string]$RuntimeDll = "",
    [string]$BdsExe   = "",
    [string]$GdkExe   = "",
    [switch]$SkipBloodChecks
)

$ErrorActionPreference = "Stop"
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$repoRoot  = Resolve-Path (Join-Path $scriptDir "..\..")

if (-not $BuildDir) {
    $devDir = Join-Path $scriptDir "build-dev"
    $stdDir = Join-Path $scriptDir "build"
    $BuildDir = if (Test-Path (Join-Path $devDir "marrow_sig_audit.exe")) { $devDir } else { $stdDir }
}

$marrowExe = Join-Path $repoRoot "cli\build\marrow.exe"
if (-not $RuntimeDll) {
    $devRt = Join-Path $repoRoot "packages\runtime\build-dev\marrow.dll"
    $stdRt = Join-Path $repoRoot "packages\runtime\build\marrow.dll"
    $RuntimeDll = if (Test-Path $devRt) { $devRt } else { $stdRt }
}
$rtDll    = $RuntimeDll
$sigsToml = Join-Path $scriptDir "bedrock_sigs.toml"

Write-Host "[cert] Repo:       $repoRoot"
Write-Host "[cert] BuildDir:   $BuildDir"
Write-Host "[cert] RuntimeDll: $rtDll"

if (-not $SkipBloodChecks) {
    Write-Host "[cert] 1/6 Checking DAG, strict-wiring, and ABI codegen..."
    Push-Location $repoRoot
    try {
        & $marrowExe check . --strict-wiring
        if ($LASTEXITCODE -ne 0) { throw "marrow check --strict-wiring failed" }
        & $marrowExe abi-gen --check
        if ($LASTEXITCODE -ne 0) { throw "marrow abi-gen --check failed" }
    } finally {
        Pop-Location
    }
}

Write-Host "[cert] 2/6 Running C11 CrossLangWireTest..."
& (Join-Path $BuildDir "common-c\marrow_cross_lang_wire_test.exe")
if ($LASTEXITCODE -ne 0) { throw "marrow_cross_lang_wire_test failed" }

Write-Host "[cert] 3/6 Running BedrockHostIntegrationTest (live marrow.dll + sigs)..."
& (Join-Path $BuildDir "BedrockHostIntegrationTest.exe") --runtime $rtDll --sigs $sigsToml
if ($LASTEXITCODE -ne 0) { throw "BedrockHostIntegrationTest failed" }

Write-Host "[cert] 4/6 Running BedrockClientWarpTest (D3D12 WARP 2D/3D/Post + live DXGI hook)..."
& (Join-Path $BuildDir "BedrockClientWarpTest.exe") --runtime $rtDll
if ($LASTEXITCODE -ne 0) { throw "BedrockClientWarpTest failed" }

Write-Host "[cert] 5/6 Running signature-drift audit..."
$sigAudit = Join-Path $BuildDir "marrow_sig_audit.exe"
if ($BdsExe -and (Test-Path $BdsExe)) {
    & $sigAudit --sigs $sigsToml --binary $BdsExe --platform win_bds --version 26_71
    if ($LASTEXITCODE -ne 0) { throw "BDS signature drift detected!" }
} else {
    Write-Host "[cert]   (skipping live BDS binary scan: pass -BdsExe <path> to enable)"
}
if ($GdkExe -and (Test-Path $GdkExe)) {
    & $sigAudit --sigs $sigsToml --binary $GdkExe --platform win_gdk --version 26_71
    if ($LASTEXITCODE -ne 0) { throw "GDK signature drift detected!" }
} else {
    Write-Host "[cert]   (skipping live GDK binary scan: pass -GdkExe <path> to enable)"
}

Write-Host "[cert] 6/6 Fusing grapple and vitals for Bedrock and running them..."
$tmpDir = Join-Path $env:TEMP ("marrow-bedrock-cert-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
New-Item -ItemType Directory -Path $tmpDir | Out-Null
try {
    $grappleClot = Join-Path $tmpDir "grapple.bedrock.clot"
    $vitalsClot  = Join-Path $tmpDir "vitals.bedrock.clot"
    $packsDir    = Join-Path $tmpDir "packs"
    & $marrowExe fuse --compile (Join-Path $repoRoot "examples\grapple") -o $grappleClot --mc bedrock:26.71 --allow-java-mods --sdk $repoRoot --bedrock-packs-dir $packsDir
    if ($LASTEXITCODE -ne 0) { throw "grapple bedrock fuse failed" }
    & (Join-Path $BuildDir "BedrockHostIntegrationTest.exe") --runtime $rtDll --clot $grappleClot --sigs $sigsToml
    if ($LASTEXITCODE -ne 0) { throw "grapple live bedrock gameplay test failed" }

    & $marrowExe fuse --compile (Join-Path $repoRoot "examples\vitals") -o $vitalsClot --mc bedrock:26.71 --allow-java-mods --sdk $repoRoot
    if ($LASTEXITCODE -ne 0) { throw "vitals bedrock fuse failed" }
    & (Join-Path $BuildDir "BedrockClientWarpTest.exe") --runtime $rtDll --vitals-clot $vitalsClot
    if ($LASTEXITCODE -ne 0) { throw "vitals live D3D12 WARP HUD test failed" }
} finally {
    Remove-Item -Recurse -Force $tmpDir -ErrorAction SilentlyContinue
}

Write-Host "[cert] PASS"
