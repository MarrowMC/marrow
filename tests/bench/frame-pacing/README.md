# Frame pacing while flying: which ideas pay off

Measurements for five ideas for smoother frames when chunks arrive and on tick frames. Two were built and measured, and neither is worth merging. Per-run numbers: `tests/bench/receipts/mc264_frame_pacing_ideas.json`.

## Setup

Vanilla Minecraft 26.4.1, host built from `6b9f918b`, the v0.3.28 release `marrow.dll`, RTX 3070, Vulkan, 1920x1080, render distance 12, simulation distance 8, 4 GB G1 heap, `-Dmarrow.accel.force=true` in both arms. A spectator flies from `8.5 160 8.5` to `998.5 160 8.5` in 30 s through chunks that are generated on disk but new to the client. Six rounds, one flight per arm each, order alternating. Tables show the median and range.

The PC was shared: CPU load at launch was 66 to 100% in the uncapped rounds and 30 to 88% in the capped ones, and another game sometimes started during a flight. Small differences are noise.

## 1. Spread chunk packets over about 20 ms (uncapped)

| | before | after |
|---|---|---|
| average fps | 223.8 (152.6 to 280.2) | 202.3 (146.3 to 261.4) |
| 1% low fps | 96.8 (60.2 to 118.6) | 90.6 (75.9 to 117.6) |
| frames over 16.7 ms | 9 (5 to 44) | 9 (4 to 16) |
| packet work on a chunk frame, p95 | 1.35 ms (1.21 to 1.53) | 0.90 ms (0.61 to 1.07) |

The packets do spread out, but the work was already small. No visible gain.

## 2. Frame limiter on fixed time slots (120 fps cap)

| | before | after |
|---|---|---|
| average fps | 117.1 (116.4 to 117.4) | 118.3 (110.8 to 119.3) |
| 1% low fps | 70.4 (66.5 to 74.4) | 65.8 (47.8 to 70.3) |
| frames over 16.7 ms | 7 (5 to 15) | 21 (9 to 147) |

The game gets closer to its cap, but with more long frames. A fixed schedule can also stay aligned with the display refresh at a bad moment (`refresh.py`).

A first capped set was discarded: vanilla's idle throttle (30 fps after 60 s without input) hit three of its flights. `trial.py` now turns the throttle off and the set was flown again. The discarded numbers are in the receipt.

## 3. The other ideas: best case

`ceiling.py` deletes the whole cost of a phase from every baseline frame. A real change can only defer that work, so it gains less. Uncapped medians. Here 1% low is the mean of the slowest 1% of frames, so it is lower than in the tables above.

| removed completely | average fps | 1% low fps | frames over 16.7 ms |
|---|---|---|---|
| nothing | 217.6 | 63.1 | 10.5 |
| chunk packets | 219.9 | 66.8 | 9 |
| animated textures | 218.6 | 64.1 | 10.5 |
| terrain uploads | 218.3 | 63.4 | 10.5 |
| light updates | 219.8 | 65.0 | 10.5 |
| whole client tick | 225.1 | 73.2 | 9 |
| frames with GC time | 219.3 | 77.9 | 7 |
| `present` | 453.5 | 87.3 | 5 |

Moving animated textures off tick frames or budgeting uploads cannot show up on this route. Garbage collection, `present` and the tick itself are where the long frames are.

Not measured: spreading mouse reports (it changes camera motion, not frame time), slower CPUs, larger render distances and remote servers.

## Run it

`trial.py` needs `BENCH_ROOT` (holding `trace/trace.jar` built from `FrameTrace.java`, `world/flight` and `rel/win/lib/marrow.dll`), `HOST_BUILD` (holding `bench-probe.jar`), `MC_GAMES`, `MARROW_JDK25_HOME` and `MARROW_MC264_CP`. The world uses seed `marrowchunkpace` with chunks x -16 to 127, z -15 to 15 generated. The rejected changes are in `patches/` and apply to `6b9f918b`.

```sh
bash pairs.sh before base.jar after chunk-pacing.jar 2 7
MAX_FPS=120 bash pairs.sh cap120-before base.jar cap120-after frame-slots.jar 1 6
python summary.py $BENCH_ROOT/run/before{2..7} $BENCH_ROOT/run/after{2..7}
python refresh.py 120 $BENCH_ROOT/run/cap120-{before,after}{1..6}
python ceiling.py $BENCH_ROOT/run/before{2..7}
```
