# Marrow host for Minecraft: Bedrock Edition

This folder runs Marrow mods in an unmodified Bedrock game or Bedrock Dedicated Server. It does what `host/src` does for Java Edition, in C++20 and without a JVM. Both hosts load the same Marrow runtime and use the same pack format (`.clot`).

A small launcher starts the game and loads the host library into it. The host finds the game functions it needs with the byte patterns in `bedrock_sigs.toml`, hooks them, and passes events and drawing between the game and the runtime.

## What works

| Game | Status |
|---|---|
| Bedrock client 1.26.71.1, Windows x64 | Runs. HUD, screens, world effects, sound and input |
| Bedrock Dedicated Server 1.26.71.1, Windows x64 | Runs. Items, blocks, recipes, loot, ticks and commands |
| Bedrock Dedicated Server, Linux | Code only. Never built or run, and `bedrock_sigs.toml` has no Linux patterns |

Only these exact game versions have byte patterns. Another version needs new ones. The host does not check the game version first; a hook whose pattern is not found is left out and written to the log.

In a normal single-player world on the client, only client mods do something. Mods that add items or change game rules need the dedicated server.

The host uses 26 of Marrow's 56 hooks and answers 127 of its host calls. A mod that needs one of the others loads, but that part of it does nothing. `marrow fuse` cannot warn about it yet.

## Build

You need Visual Studio with the C++ tools. CMake and Ninja are taken from `PATH` or from Visual Studio. Build the runtime and the CLI too.

```powershell
blood build cli.main --opt=2 -o cli/build/marrow.exe
blood build runtime --cdylib --opt=2 -o packages/runtime/build/marrow.dll
.\host\bedrock\build-bedrock.ps1
```

## Run

Pack your mods for Bedrock first. A mod that lists no `bedrock:` version in `mc:` needs `--allow-java-mods`.

```powershell
marrow fuse --compile examples\vitals -o vitals.clot --mc bedrock:26.71 --allow-java-mods --sdk .
marrow run --edition bedrock-gdk --clot vitals.clot
marrow run --edition bedrock-server --bds <folder>\bedrock_server.exe --clot vitals.clot
```

`run-gdk.ps1` and `run-bds.ps1` do the same from PowerShell. `marrow run --dry-run` prints what would be started.

`--connect <host:port>` lets the client join a server. If the game is still loading it ignores the request; then open `minecraft://connect/?serverUrl=<host>&serverPort=<port>` once the title screen is there. The game asks you to confirm.

Marrow keys in the client: `F9` opens the mod window, `F1` hides the HUD.

## Test

`certify-bedrock.ps1` runs all checks. Give it `-BdsExe` and `-GdkExe` to also check the byte patterns against your copy of the game.

| Program | What it covers |
|---|---|
| `marrow_cross_lang_wire_test` | The C reader and writer for the runtime's binary formats |
| `BedrockHostIntegrationTest` | The host with a real `marrow.dll` and a fused mod, and a fake game |
| `BedrockClientWarpTest` | Drawing, on the Direct3D 12 software device |
| `marrow_sig_audit` | Every byte pattern matches the real game file exactly once |

CI does not build this folder yet.

## Folders

| Folder | What it holds |
|---|---|
| `../common-c` | Portable C11 part: reads and writes the runtime's formats. `marrow_abi.h` is made by `marrow abi-gen --out-c` |
| `common` | Shared by client and server: hooks, pattern scanner, block tables, agent server |
| `client` | Windows client: Direct3D 12 drawing, shader conversion, input, sound |
| `server` | The game side for the dedicated server. The client uses it too |
| `tests`, `tools` | The programs above |
