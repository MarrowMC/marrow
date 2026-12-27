# Builds the standalone C++20 Marrow Bedrock host (`host/bedrock/build`) on Windows.
# Locates Visual Studio via vswhere when cmake/cl are not already on PATH.
param(
    [string]$BuildType = "Release",
    [switch]$RunTests
)

$ErrorActionPreference = "Stop"
$src = $PSScriptRoot
$bld = Join-Path $src "build"

$cmake = (Get-Command cmake -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source -ErrorAction SilentlyContinue)
$ninja = (Get-Command ninja -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source -ErrorAction SilentlyContinue)
$vcvars = $null

$vswhere = Join-Path ${env:ProgramFiles(x86)} "Microsoft Visual Studio\Installer\vswhere.exe"
if (Test-Path $vswhere) {
    $vsRoot = & $vswhere -latest -products * -property installationPath
    if ($vsRoot) {
        $candVc = Join-Path $vsRoot "VC\Auxiliary\Build\vcvars64.bat"
        if (Test-Path $candVc) { $vcvars = $candVc }
        if (-not $cmake) {
            $candCm = Join-Path $vsRoot "Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin\cmake.exe"
            if (Test-Path $candCm) { $cmake = $candCm }
        }
        if (-not $ninja) {
            $candNj = Join-Path $vsRoot "Common7\IDE\CommonExtensions\Microsoft\CMake\Ninja\ninja.exe"
            if (Test-Path $candNj) { $ninja = $candNj }
        }
    }
}

if (-not $cmake) {
    Write-Error "cmake not found on PATH or inside Visual Studio"
    exit 1
}

$genArg = if ($ninja) { "-G Ninja -DCMAKE_MAKE_PROGRAM=`"$ninja`"" } else { "" }
$cfgCmd = "`"$cmake`" -S `"$src`" -B `"$bld`" $genArg -DCMAKE_BUILD_TYPE=$BuildType && `"$cmake`" --build `"$bld`""
if ($vcvars) {
    cmd /c "`"$vcvars`" >nul && $cfgCmd"
} else {
    cmd /c $cfgCmd
}
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

if ($RunTests) {
    & (Join-Path $bld "BedrockHostIntegrationTest.exe")
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & (Join-Path $bld "BedrockClientWarpTest.exe")
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & (Join-Path $bld "common-c\marrow_cross_lang_wire_test.exe")
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
exit 0
