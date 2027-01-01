# Runs MemoryBench sessions one at a time, alternating the arms, and writes one result file per session.
#   ./run.ps1 -Work <temp dir> -Dll <marrow.dll> -Arms before=<agent.jar>,after=<agent.jar> [-Runs 5] [-Mode play] [-MaxLoad 40]
param(
    [Parameter(Mandatory)][string]$Work,
    [Parameter(Mandatory)][string]$Dll,
    [Parameter(Mandatory)][string[]]$Arms,
    [int]$Runs = 5,
    [string]$Mode = "play",
    [int]$MaxLoad = 40,
    [string]$Games = (Join-Path $env:LOCALAPPDATA "marrow\games")
)
$ErrorActionPreference = "Stop"
$Mc = "26.4.1"
$Bin = Join-Path (Get-ChildItem (Join-Path $Games "java") -Directory | Select-Object -First 1).FullName "bin"
$Natives = Join-Path $Games "natives\$Mc"
$Cp = (@((Join-Path $Games "versions\$Mc\$Mc.jar")) + @(Get-ChildItem (Join-Path $Games "libraries") -Recurse -Filter *.jar |
    Where-Object { $_.Name -notmatch 'arm64|aarch' } | ForEach-Object FullName)) -join ";"
New-Item -ItemType Directory -Force (Join-Path $Work "raw"), (Join-Path $Work "classes") | Out-Null
$BenchJar = Join-Path $Work "memory-bench.jar"
[IO.File]::WriteAllText((Join-Path $Work "cp.args"), "-cp `"$($Cp.Replace('\', '/'))`"")
& "$Bin\javac.exe" "@$(Join-Path $Work 'cp.args')" -proc:none -d (Join-Path $Work "classes") (Join-Path $PSScriptRoot "MemoryBench.java")
if ($LASTEXITCODE -ne 0) { throw "javac failed" }
[IO.File]::WriteAllText((Join-Path $Work "manifest.txt"), "Premain-Class: MemoryBench`n")
& "$Bin\jar.exe" -cfm $BenchJar (Join-Path $Work "manifest.txt") -C (Join-Path $Work "classes") .

function Wait-Idle {
    $end = (Get-Date).AddMinutes(60)
    do {
        $game = Get-Process java, javaw -ErrorAction SilentlyContinue | Where-Object { $_.WorkingSet64 -gt 700MB }
        $cpu = (Get-CimInstance Win32_Processor).LoadPercentage
        if (-not $game -and $cpu -le $MaxLoad) { return $cpu }
        Start-Sleep 3
    } while ((Get-Date) -lt $end)
    throw "the machine never became idle"
}

function Start-Session([string]$Agent, [string]$Mode, [string]$Out) {
    $game = Join-Path $Work "game"
    if (Test-Path $game) { Remove-Item -Recurse -Force $game }
    New-Item -ItemType Directory -Force (Join-Path $game "saves") | Out-Null
    if ($Mode -ne "make") { Copy-Item -Recurse (Join-Path $Work "world") (Join-Path $game "saves\memory") }
    "version:5141", "onboardAccessibility:false", "skipMultiplayerWarning:true", "tutorialStep:none", "narrator:0", "soundCategory_master:0.0",
        "pauseOnLostFocus:false" | Set-Content (Join-Path $game "options.txt")
    # Mojang's suggested arguments for this version, then the heap the launcher gives a machine with 48 GB.
    $line = @("-XX:ErgoHeapSizeLimit=4G", "-XX:MaxRAMPercentage=25", "-XX:+UseCompactObjectHeaders", "-XX:+AlwaysPreTouch",
        "-XX:+UseStringDeduplication", "-XX:+UseZGC", "-Xmx6144M", "-XX:StackShadowPages=32", "-Xss8m",
        "--enable-native-access=ALL-UNNAMED", "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED",
        "-Djava.library.path=$Natives\java", "-Djna.tmpdir=$Natives\jna", "-Dorg.lwjgl.system.SharedLibraryExtractPath=$Natives\lwjgl",
        "-javaagent:$Agent", "-javaagent:$BenchJar=$Out;$Mode", "-Dmarrow.dll=$Dll", "-Dmarrow.mc=$Mc", "-Dmarrow.gamedir=$game",
        "-Dmarrow.headless=true", "-cp", $Cp, "net.minecraft.client.main.Main", "--username", "Bench", "--uuid", ("0" * 32),
        "--accessToken", "0", "--version", $Mc, "--gameDir", $game, "--assetsDir", (Join-Path $Games "assets"), "--assetIndex", "36",
        "--width", "1920", "--height", "1080")
    $argFile = Join-Path $Work "java.args"
    [IO.File]::WriteAllLines($argFile, [string[]]($line | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }))
    $load = Wait-Idle
    $info = [Diagnostics.ProcessStartInfo]::new("$Bin\javaw.exe", "`"@$argFile`"")
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.WorkingDirectory = $game
    $info.Environment["ALSOFT_DRIVERS"] = "null"
    $process = [Diagnostics.Process]::Start($info)
    if (-not $process.WaitForExit(300000)) { $process.Kill($true) }
    if (-not (Test-Path $Out)) { throw "no result, see $game\logs\latest.log" }
    Add-Content $Out "start_load_pct $load"
}

$pairs = @($Arms -split "," | ForEach-Object { $name, $jar = $_ -split "=", 2; [pscustomobject]@{ Name = $name; Jar = $jar } })
$world = Join-Path $Work "world"
if (-not (Test-Path $world)) {
    Start-Session $pairs[0].Jar "make" (Join-Path $Work "make.txt")
    Copy-Item -Recurse (Join-Path $Work "game\saves\memory") $world
}
for ($i = 1; $i -le $Runs; $i++) {
    $order = if ($i % 2) { $pairs } else { @($pairs[($pairs.Count - 1)..0]) }
    foreach ($arm in $order) {
        $out = Join-Path $Work "raw\$($arm.Name)-$i.txt"
        Start-Session $arm.Jar $Mode $out
        Write-Output "$($arm.Name)-$i $((Get-Content $out) -join ' ')"
    }
}
