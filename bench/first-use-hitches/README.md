# First-use hitches

Frame times around the first creative inventory open and while flying through new chunks, before and after two changes:

1. **Creative prewarm.** Five seconds after a creative player joins, a background worker builds the creative tab contents and loads the classes the creative screen needs.
2. **Worker priority.** With 4 CPU threads or fewer, vanilla's `Worker-Main` threads (chunk meshing, worldgen, lighting) run below the render thread.

## Session

`HitchBench.java` is a Java agent that plays the same scripted session every time: title screen, join a copy of one saved creative world, stand for 15 s, open and close inventory, chat and pause twice, then fly 25 s at 40 blocks per second with chunks building. It times every client frame. `low1` is the average fps of the slowest 1% of frames. `Run.java` launches the sessions one at a time, alternates the order of the arms, and prints the tables below.

Settings: Minecraft 26.4.1, 1920x1080, render distance 12, vsync off, 4 GB heap, ZGC, no mods, headless and silent. Machine: Windows 11, 24 CPU threads. The 4 CPU runs pin the game to 4 threads and set `-XX:ActiveProcessorCount=4`.

The machine was shared. Other builds and games kept the CPU busy, which is why the spread is wide. `other_game_s` counts the seconds another Minecraft was running during a session. `Run.java` never starts one while another is open.

## Commands

```
java Run.java games=GAMES dll=marrow.dll work=TEMP arm=before:before.jar arm=lowered:lowered.jar arm=after:after.jar runs=5 tag=cpu24
java Run.java games=GAMES dll=marrow.dll work=TEMP arm=before:before.jar arm=after:after.jar runs=5 tag=cpu4 cpus=4
```

`before` is main, `after` is this change. `marrow.dll` is from the v0.3.28 release.

## Results

Median of 5 runs (minimum to maximum).

### 24 CPU threads

`lowered` is this change with worker priority lowered on every CPU instead of only small ones.

| metric | before | lowered | after |
| --- | --- | --- | --- |
| join.took_ms | 5587 (5456 to 6381) | 5423 (5115 to 7443) | 5390 (3813 to 12463) |
| settle.max_ms | 52.9 (40.2 to 102.9) | 50.3 (27.9 to 113.9) | 58.5 (26.2 to 279.4) |
| inventory1.low1_fps | 4.4 (3.1 to 5.4) | 12.5 (9.9 to 14.1) | 21.6 (14.6 to 28.6) |
| inventory1.max_ms | 228.2 (185.2 to 321.2) | 79.8 (71 to 101.4) | 68.6 (58 to 109) |
| chat1.max_ms | 22.4 (17.3 to 26.5) | 22.7 (17.9 to 36.3) | 13.2 (11.1 to 19.1) |
| pause1.max_ms | 18.4 (13 to 25) | 23.1 (11.2 to 31.8) | 13 (10.5 to 17.8) |
| inventory2.max_ms | 17.4 (14.2 to 29.7) | 20.3 (16.9 to 25.3) | 14.4 (9.7 to 17) |
| fly.avg_fps | 235.7 (112.4 to 317.7) | 190.5 (129.7 to 279.9) | 201.6 (120.1 to 280.1) |
| fly.low1_fps | 78 (20.7 to 109.1) | 44.1 (7.3 to 53.9) | 82.2 (45.9 to 99.5) |
| fly.p99_ms | 10.1 (7.7 to 40.3) | 13.1 (9.9 to 16.1) | 10.2 (8.3 to 19.2) |
| fly.max_ms | 30 (17.8 to 67.2) | 154.7 (52.2 to 3609.2) | 33.4 (25 to 44.5) |
| fly.over25ms | 1 (0 to 228) | 3 (1 to 5) | 1 (1 to 2) |
| creative_hash | 94995788 (94995788 to 94995788) | 94995788 (94995788 to 94995788) | 94995788 (94995788 to 94995788) |
| heap_used_mb | 2110 (1678 to 2518) | 1744 (1400 to 2790) | 1928 (1600 to 2748) |
| other_game_s | 27 (23 to 60) | 29 (23 to 33) | 23 (21 to 26) |

### 4 CPU threads

| metric | before | after |
| --- | --- | --- |
| join.took_ms | 6804 (6338 to 11192) | 8190 (6469 to 24499) |
| settle.max_ms | 210.7 (206.4 to 234.3) | 101.7 (67.5 to 383) |
| inventory1.low1_fps | 2.6 (1.2 to 3.1) | 12 (10 to 13.5) |
| inventory1.max_ms | 386.3 (326 to 840.4) | 83.2 (73.9 to 100) |
| chat1.max_ms | 24.1 (17.1 to 85.1) | 22.8 (20.5 to 39.9) |
| pause1.max_ms | 31.6 (23.4 to 68) | 25.9 (21.1 to 46.2) |
| inventory2.max_ms | 19.5 (17.7 to 64.6) | 23.9 (17.4 to 72.4) |
| fly.avg_fps | 93.6 (59.3 to 126.2) | 145.2 (111 to 218.2) |
| fly.low1_fps | 15 (4.2 to 18.4) | 45.3 (24.3 to 48.4) |
| fly.p99_ms | 42.1 (36.7 to 108.2) | 18.4 (13.1 to 29.5) |
| fly.max_ms | 170.4 (96 to 686.3) | 37.4 (29.8 to 118) |
| fly.over25ms | 106 (88 to 223) | 10 (2 to 72) |
| creative_hash | 94995788 (94995788 to 94995788) | 94995788 (94995788 to 94995788) |
| heap_used_mb | 1384 (1272 to 2418) | 1474 (892 to 2090) |
| other_game_s | 0 (0 to 42) | 0 (0 to 57) |

`creative_hash` covers every stack in every creative tab, in order. It is the same in every run.

## Why worker priority stops at 4 threads

An earlier round (`raw/earlier`) lowered the workers on every CPU. At 24 threads that gave no steady gain and added single long frames while flying. The `lowered` arm above repeats it: longest frames of 52 to 3609 ms, against 18 to 67 ms before. Vanilla already raises the render thread above 4 processors, so the change now applies only where vanilla does not.

At 4 threads the earlier round also ran the prewarm alone. The flying gain comes from worker priority, not from the prewarm:

| metric | before | prewarm only | prewarm and worker priority |
| --- | --- | --- | --- |
| join.took_ms | 6956 (5653 to 8696) | 8138 (6666 to 10113) | 5933 (5759 to 10366) |
| settle.max_ms | 203.8 (24.2 to 550.1) | 247.6 (199.2 to 582.3) | 99.9 (43.6 to 112.4) |
| inventory1.low1_fps | 1.5 (1 to 17.2) | 6.3 (5.9 to 15.1) | 23.1 (14.6 to 25.9) |
| inventory1.max_ms | 689.1 (154.2 to 969.1) | 157.9 (110.7 to 169.1) | 68.7 (62.7 to 79.1) |
| chat1.max_ms | 27.6 (11 to 197.8) | 21.3 (16.9 to 53.5) | 13.5 (11.7 to 18.8) |
| pause1.max_ms | 32.8 (9.4 to 82.2) | 41.8 (21.7 to 51.4) | 19.5 (16.1 to 25.9) |
| inventory2.max_ms | 23.2 (9.4 to 150.7) | 15.8 (13.8 to 36.6) | 15.7 (8.4 to 24.1) |
| fly.avg_fps | 110.7 (71.4 to 317.6) | 100.6 (97.9 to 182) | 199 (185.9 to 300.3) |
| fly.low1_fps | 12.7 (12.1 to 120) | 18.5 (13.4 to 25.3) | 52.8 (41.3 to 83.8) |
| fly.p99_ms | 51.4 (7.2 to 53.6) | 40.1 (26.9 to 57.6) | 13.7 (8.8 to 17) |
| fly.max_ms | 166.9 (18.1 to 191) | 110.9 (81.7 to 136.2) | 34.6 (28.7 to 61.3) |
| fly.over25ms | 127 (0 to 162) | 112 (58 to 156) | 4 (3 to 15) |
| creative_hash | 94995788 (94995788 to 94995788) | 94995788 (94995788 to 94995788) | 94995788 (94995788 to 94995788) |
| heap_used_mb | 2044 (1242 to 2666) | 1830 (954 to 2458) | 1744 (1404 to 2680) |
| other_game_s | 0 (0 to 53) | 32 (0 to 55) | 0 (0 to 56) |

## Check on a newer main

The runs above started from `6b9f918b0`. After rebasing onto `edbc9a360`, two more runs per arm at 24 threads (`raw/rebased`) gave a first open of 221.3 ms (215.1 to 227.4) before and 104.4 ms (77.1 to 131.7) after. No other Minecraft was running.
