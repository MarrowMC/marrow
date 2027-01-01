# Memory at the title and in a world

Compares the game with and without the on-demand data fixers. `run.ps1` starts one silent, offscreen game at a time in a temporary folder, waits at the title, joins a copy of the same saved world, writes one result file and quits. The two builds take turns.

```powershell
./bench/memory/run.ps1 -Work <temp dir> -Dll <marrow.dll> -Arms "before=<agent.jar>,after=<agent.jar>" -Runs 6 -MaxLoad 100
./bench/memory/run.ps1 -Work <temp dir> -Dll <marrow.dll> -Arms "before=<agent.jar>,after=<agent.jar>" -Runs 10 -MaxLoad 60
```

"Before" is `marrow-agent-core.jar` built from `edbc9a360`, "after" is the same commit plus this change. Both used `marrow.dll` from v0.3.28, a 6 GB heap and Minecraft's default ZGC settings, on a Ryzen 9 5900X, RTX 3070 and 48 GB RAM with Windows 11 and JDK 25.0.5.1.

The PC was running other work during both passes. `start_load_pct` is the CPU load just before each start. The first pass (`raw/first`) started at any load; the second (`raw/second`) only at 60% or less.

## Second pass, 10 runs each

Median (lowest to highest), MB unless noted.

| | Before | After | Change |
| --- | --- | --- | --- |
| title_ms | 14866 (11117 to 21162) | 14093 (11108 to 18896) | -773 |
| title_cpu_ms | 55976 (43468 to 66593) | 54140 (42375 to 62453) | -1836 |
| title_heap | 290 (280 to 292) | 246 (238 to 252) | -44 |
| title_nonheap | 202 (201 to 203) | 195 (193 to 195) | -8 |
| title_live | 243 (243 to 243) | 199 (199 to 199) | -44 |
| title_rss | 2081 (2054 to 2182) | 1956 (1934 to 1969) | -125 |
| title_private | 1405 (1376 to 1411) | 1381 (1342 to 1391) | -24 |
| join_ms | 4156 (2978 to 9025) | 4272 (2995 to 5917) | +116 |
| world_heap | 807 (770 to 890) | 744 (726 to 850) | -63 |
| world_nonheap | 278 (266 to 280) | 272 (265 to 273) | -6 |
| world_live | 569 (568 to 571) | 525 (523 to 527) | -44 |
| world_rss | 5514 (5275 to 5952) | 5256 (4640 to 5625) | -258 |
| world_private | 1941 (1834 to 2011) | 1894 (1846 to 1955) | -46 |
| start_load_pct | 58 (53 to 60) | 56 (51 to 59) | -3 |

## First pass, 6 runs each

| | Before | After | Change |
| --- | --- | --- | --- |
| title_ms | 13706 (12304 to 15938) | 15116 (12214 to 16550) | +1410 |
| title_cpu_ms | 52468 (48453 to 58531) | 54132 (45953 to 58375) | +1664 |
| title_heap | 288 (284 to 292) | 243 (236 to 250) | -45 |
| title_nonheap | 202 (202 to 203) | 194 (194 to 195) | -8 |
| title_live | 243 (243 to 243) | 199 (199 to 199) | -44 |
| title_rss | 2093 (2047 to 2170) | 1957 (1917 to 1962) | -135 |
| title_private | 1396 (1374 to 1408) | 1384 (1343 to 1394) | -12 |
| join_ms | 3522 (3156 to 4309) | 4448 (3271 to 6059) | +926 |
| world_heap | 778 (744 to 812) | 736 (722 to 786) | -42 |
| world_nonheap | 279 (278 to 280) | 272 (271 to 272) | -7 |
| world_live | 569 (569 to 570) | 525 (524 to 534) | -44 |
| world_rss | 5494 (5326 to 5622) | 5225 (4770 to 5539) | -269 |
| world_private | 1880 (1780 to 1940) | 1901 (1861 to 1942) | +21 |
| start_load_pct | 69 (57 to 87) | 80 (71 to 100) | +10 |

- `live`: objects still in use, from `gcClassHistogram`. This is the steadiest number.
- `heap`: heap in use after a collection, including what the running game has allocated since.
- `nonheap`: classes and compiled code. `rss`: working set. `private`: private bytes.
- `title_ms`: process start to title. `title_cpu_ms`: CPU time used by then. `join_ms`: opening the world to being in it.

The live saving is the same in every run. The time and world `rss` ranges overlap, so they show no clear change either way.
