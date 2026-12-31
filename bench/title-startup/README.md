# Time to title screen, 26.4.1

`raw.jsonl` holds every counted run, `summary.txt` the medians and ranges (before on the left, after on the right). Times are milliseconds since the JVM process started.

| Field | Meaning |
| --- | --- |
| `premain_done` | Marrow's agent is installed |
| `mc_class`, `mc_ctor` | `Minecraft` class loaded, constructor entered |
| `overlay` | loading overlay set, first resource load started |
| `screen_set` | first resource load finished, `TitleScreen` set |
| `usable` | overlay gone, the title takes input |
| `menu_visible` | title fade-in over, buttons fully opaque |
| `cpu_ms` | CPU time of the process at `usable` |
| `machine_load_pct`, `overlap_s` | average CPU load of the whole machine during the run, and seconds in which another game client was also running |

`preload.txt` holds nine timings, in milliseconds, of `CrashReport.preload()` alone in a fresh JVM (`PreloadTime.java`). `before-600ms.jpg` and `after-600ms.jpg` are in-game screenshots taken 600 ms after `screen_set`, scaled to 1280x720.

## Setup

- Ryzen 9 5900X, RTX 3070 (driver 621.47), Windows 11, JDK 25.0.5.1, `-Xmx6144M` with ZGC, the launcher's own JVM arguments, 1920x1080, `-Dmarrow.headless=true`, `ALSOFT_DRIVERS=null`, no mods.
- `before` is the agent jar built from commit `6b9f918b0`, `after` the one built from this change. Both ran with the `marrow.dll` of release v0.3.28, whose ABI hash matches that commit.
- `warm`: the game directory of the previous run and a warm file cache. `cold`: a new game directory, with the game, library, asset and JDK files dropped from the Windows file cache first. The NVIDIA driver's own shader cache was not cleared.
- The benchmark ran one client of its own at a time. Each round ran both variants back to back and swapped their order every round.
- The machine was not idle: other builds used it, and another game client overlapped every run (`overlap_s`). Compare the two variants, not the absolute times with other machines.
- The account token was fake, so Mojang's servers refused it at once. The wait for account answers is not part of these numbers.

## Run it again

`run.py` launches one client and prints its line; `bench.py ROUNDS 0` runs the comparison. Put next to them: `cp.txt` (the game classpath, separated by `;`), `probe.jar` (from `StartupProbe.java`, manifest `Premain-Class: StartupProbe`), `marrow.dll`, and the two agent jars `before.jar` and `after.jar`.
