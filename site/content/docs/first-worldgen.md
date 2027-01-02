---
title: Biomes & ores
description: Generate an Emberite ore vein and biome height curve using Xoroshiro128pp, PerlinNoise, and DensityGraph, verify BLAKE3 determinism, and snapshot a cross-section.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

> [!NOTE] Terrain hooks run inside the live buildTerrain pass on 26.4.1
> The live `26.4.1` host dispatches `.ChunkGen` once per newly generated chunk and exposes the server world seed through `marrow.Core.rng_seed()`. `.ChunkDecorate` is dispatched too, usually on a worldgen worker thread, twice per chunk: before and after vanilla decoration (`marrow.chunk_gen_stage` returns `CHUNK_STAGE_RAW_GEN` or `CHUNK_STAGE_TOP_LAYER`). `.ChunkNoise`, `.ChunkSurface`, and `.ChunkCarve` are dispatched live inside `ChunkStatus.TERRAIN` (`ChunkStatusTasks.buildTerrain`) on `26.4.1`, and `.ChunkNoiseBiomes` is dispatched live inside `ChunkStatusTasks.generateNoiseBiomes` before biome upscaling. Because `26.4.1` fuses density, aquifers, `CarvingMask`, and `MaterialRule` into one `ChunkGenerator.buildTerrain` pass, calling `Core.cancel_event()` (or `TerrainWorker.cancel_event()`) in `.ChunkNoise` skips the entire vanilla `buildTerrain` pass, while `.ChunkSurface` and `.ChunkCarve` run sequentially afterward on the center `ProtoChunk` before `Heightmap.primeHeightmaps` and `FEATURES`. By contrast, cancelling `.ChunkNoiseBiomes` after filling every quart replaces only `ChunkGenerator.createNoiseBiomes` (missing samples, traps, or an uncancelled event discard the staged field and run vanilla `createNoiseBiomes`, and vanilla still runs neighbor-aware `upscaleBiomes`); see [Generate quart biomes before upscale](first-worldgen.md#chunk-noise-biomes) and [Opt-in parallel terrain hooks](first-worldgen.md#parallel-terrain). Use `WorldWrite.write_chunk_sections` (pass `indices = []` with `palette.len() == 1` for the compact 28-byte uniform-section fast path), `WorldWrite.write_chunk_sections_batch` (with reusable `marrow.ChunkSectionBatch`, up to 256 sections and `1,048,560` payload bytes in one FFM call), and `WorldWrite.write_chunk_biomes` to write blocks and `4x4x4` quart biomes, and server-only `Data.dimension_worldgen_info` / `Data.dimension_worldgen_json` to inspect the dimension's live `NoiseGeneratorSettings`, `BiomeSource`, resolved `MaterialRule`, and active resolved `biome_regions.json` plan (`DIM_WG_JSON_BIOME_REGIONS = 3`).

**Goal:** Add the **Emberite** ore vein and a rolling **Cinder Flats** biome height curve using `marrow/noise`. Every generator in `marrow/noise` is strictly deterministic and iterative (zero recursion), so the same seed produces the exact same blocks bit-for-bit on Windows, macOS, and Linux.

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `marrow.blood` Add `.Gen` to `caps` and `.ChunkGen` to `hooks` (plus `.WorldRead` / `.WorldWrite` to read and place blocks on `26.4.1`)
  - `package.blood` Add `Dep { name: "noise", caps: [] }`
  - `worldgen.blood` Height curve, `DensityGraph`, and Emberite placement
:::

## 2. Write the height curve and ore check {#code}

Seed `noise.Xoroshiro128pp` from `marrow.Core.rng_seed()` (or a fixed `u64` seed in offline tests) for terrain. Evaluate a flat `DensityGraph` with a caller-owned scratch array for 3D ore pockets, with zero heap allocations per chunk. On the live `26.4.1` host, `.ChunkGen` runs on the server thread once each newly generated chunk is promoted, with `marrow.Core.rng_seed()` set to the level seed.

```blood title=ember/worldgen.blood
namespace ember

/// Numeric block ID used for Emberite ore in offline `noise` and `SimHost` tests.
pub const BLOCK_EMBERITE_ORE: u16 = 401u16
/// Density threshold (lower = larger, more frequent veins).
pub const VEIN_THRESHOLD: f64 = 0.62f64

/// Computes a deterministic surface height using `Xoroshiro128pp` + `PerlinNoise`.
pub fn cinder_height(seed: u64, wx: i32, wz: i32) -> i32 {
    let rng = noise.Xoroshiro128pp.from_seed(seed)
    let perlin = noise.PerlinNoise.new(mut rng)
    let n = perlin.sample2(wx.to_f64() * 0.008f64, wz.to_f64() * 0.008f64)
    66i32 + (n * 18.0f64).to_i32()
}

/// Builds a flat iterative 3D `DensityGraph` for Emberite ore veins (y = -48..24).
pub fn make_vein_graph(seed: u64) -> noise.DensityGraph {
    let g = noise.DensityGraph.new()
    let field = noise.NormalNoise.from_seed(seed ^ 0x454D_4252u64, -5i32, [1.0f64, 0.5f64])
    let nid = g.add_noise(move field)
    let n3 = g.op_noise3d(nid, 1.0f64, 1.0f64)
    let band = g.op_y_grad(-48.0f64, 24.0f64, 0.25f64, -0.25f64)
    let root = g.op_add(n3, band)
    g.set_root(root)
    g
}

/// Returns `true` when world block `(x, y, z)` should contain Emberite ore.
pub fn is_emberite(g: noise.DensityGraph, x: i32, y: i32, z: i32) -> bool {
    if y < -48i32 || y > 24i32 {
        return false
    }
    let scratch: [f64; 8] = [0.0f64; 8]
    g.eval_point(x.to_f64(), y.to_f64(), z.to_f64(), mut scratch) > VEIN_THRESHOLD
}
```

:::details Show 6D BiomeIndex registration & determinism test
```blood title=ember/worldgen_tests.blood
namespace ember

/// Registers the warm, dry Cinder Flats biome in a 6D `noise.BiomeIndex`.
pub fn register_biome() -> noise.BiomeIndex {
    let idx = noise.BiomeIndex.new(0u16)
    let span = noise.ClimateSpan.from_f64(-1.0f64, 1.0f64)
    let range = noise.ClimateRange {
        temp: noise.ClimateSpan.from_f64(0.55f64, 1.0f64)
        humid: noise.ClimateSpan.from_f64(-1.0f64, -0.2f64)
        cont: span, erosion: span, depth: span, weird: span
        offset: 0i32
    }
    idx.add(range, 77u16)
    idx
}

test "vein graph matches bit-for-bit across two independent runs" {
    let a = make_vein_graph(0x6D6172726F77u64)
    let b = make_vein_graph(0x6D6172726F77u64)
    let x: i32 = 0i32
    while x < 16i32 {
        assert is_emberite(a, x, -12i32, x) == is_emberite(b, x, -12i32, x)
        x += 1i32
    }
}
```
:::

## 3. Verify bit-for-bit determinism and slice a chunk {#verify}

Run your determinism test, verify the fused pack's BLAKE3-256 digest matches across two clean `marrow fuse` runs, then carve a headless cross-section at `y = -48..24` and compare `VEIN_THRESHOLD = 0.62` against a richer `0.48`.

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o run1.clot && marrow fuse --compile ember -o run2.clot
marrow inspect run1.clot --json
marrow inspect run2.clot --json

# Carve a clean slice headlessly and snapshot it
marrow drive act '{"type":"cmd","text":"/fill 0 -48 0 15 24 0 minecraft:air"}'
marrow drive look 0 0
marrow drive shot --stage final -o ore-slice-062.png
```

:::compare
![Before · threshold 0.62](/media/docs/first-worldgen-compare-before.webp)

![After · threshold 0.48](/media/docs/first-worldgen-compare-after.webp)
:::

Same chunk seed and slice. Lowering VEIN_THRESHOLD grows the same ore pockets.

## 4. Fixed height and biome grids (`marrow:grid`) {#grid}

For a hand-made world with fixed heights or biomes, use the data-only `marrow:grid` density function instead of nested `minecraft:interval_select` JSON. Put the binary grid (raw or zlib-compressed) under `data/<ns>/marrow_worldgen/<path>` (ending in `.bin`) and reference it from `data/<ns>/worldgen/density_function/*.json` or inline inside `worldgen/noise_settings/`, `worldgen/material_rule/`, `dimension/`, or `worldgen/world_preset/`.

```json title="data/mymod/worldgen/density_function/heights.json"
{
  "type": "marrow:grid",
  "file": "mymod:world/heights.bin",
  "width": 2048,
  "height": 2048,
  "format": "i16_le",
  "compression": "deflate",
  "cell": 4,
  "origin": [-4096, -4096],
  "outside": 0,
  "scale": 1.0,
  "offset": 0.0
}
```

| Field | Required | Default | Rules |
|---|---|---|---|
| `file` | Yes | None | Identifier `<ns>:<path>` ending in `.bin`. Resolves strictly from the mounted pack at `data/<ns>/marrow_worldgen/<path>` (lowercase `[a-z0-9_.-]+` namespace, no `..`, no hidden dot-prefixed segments, no filesystem paths). |
| `width`, `height` | Yes | None | Grid size in cells along X and Z (`1..65536`). Total inflated size `width * height * bytes_per_cell` (and stored file size) must be at most `64 MiB` (`67108864` bytes). |
| `format` | No | `"u8"` | `"u8"` (unsigned 8-bit, `0..255`, 1 byte/cell) or `"i16_le"` (signed little-endian 16-bit, `-32768..32767`, 2 bytes/cell). Unknown values fail closed. |
| `compression` | No | `"none"` | `"none"` (raw bytes) or `"deflate"` (zlib-wrapped DEFLATE, RFC 1950, with Adler-32 checksum and no preset dictionary). Unknown values fail closed. |
| `cell` | No | `1` | Cell side length in blocks (`1..65536`). |
| `origin` | No | `[0, 0]` | Two-integer `[x0, z0]` block coordinate of cell `(0, 0)`. |
| `outside` | No | `0.0` | Finite value returned outside `[x0, x0 + width * cell)` by `[z0, z0 + height * cell)`. Must fit in a finite `float`. |
| `scale`, `offset` | No | `1.0`, `0.0` | Finite doubles applied to in-bounds cells as `(float) (raw * scale + offset)`. Handy for mapping `u8` or `i16_le` values into `multi_noise` `[-1, 1]` parameters or fractional heights. |

- **Layout and sampling:** Cells are stored row by row along Z then X (`z * width + x`). Coordinate lookup uses 64-bit subtraction and floor division, so negative origins and negative block coordinates have no off-by-one at `-1` and cannot overflow `int`.
- **Thread safety and caching:** Each grid is read once when the density function decodes and stored as an immutable byte array, with no mod code and no heap allocations per sample. It declares `AXIS_X | AXIS_Z` (ignores `y`) and precomputes its exact `Interval` range (including `outside`, `scale`, and `offset`), so Minecraft `26.4.1` slices out `y` automatically and caches it cleanly with `minecraft:cache`.
- **Compressed grids (`"compression": "deflate"`):** Use RFC 1950 zlib-wrapped DEFLATE (for example Python `zlib.compress`, Java `new Deflater()`, or Node/Bun `zlib.deflateSync`), keeping the `.bin` extension under `data/<ns>/marrow_worldgen/`. Raw RFC 1951 streams, gzip (RFC 1952), and preset dictionaries are rejected. Because the file is already compressed, it counts only its compressed size toward the 64 MiB per-file and 256 MiB total unpacked `marrow pack` assets limits (128 MiB packed) and will not trigger the `25:1` ZIP DEFLATE ratio cap on large, repetitive maps.
- **Fail-closed loading:** A missing file or a file whose raw (or inflated) byte length does not equal `width * height * bytes_per_cell` fails decoding with an error naming the file, resolved VFS path, expected byte count, and actual byte count or reason. For `"deflate"`, Marrow allocates only the bounded `expected` buffer, rejects truncated streams, streams with even 1 extra inflated byte, trailing bytes after stream end, and bad Adler-32 checksums.
- **Server-only and restart-only:** `DENSITY_FUNCTION_TYPE` is not synced to clients and registers with a stable lifecycle (no extra experimental warning, no new capability, and no ABI/SDK schema change). Like other `data/<ns>/marrow_worldgen/` files, `.bin` grids are restart-only in `marrow dev`.
- **Why raw cells instead of PNG:** Raw `u8` and `i16_le` buffers avoid gamma, color-space, and bit-depth conversion surprises, store signed heights directly (such as `y = -64`), and let Marrow check exact byte size before reading.

## Composable biome regions and surface rules {#biome-regions}

Multiple biome mods can inject Overworld, cave, Nether, or custom-dimension biomes and surface rules without overwriting `data/minecraft/dimension/*.json` or `data/minecraft/worldgen/material_rule/*.json`. Both files are zero-ABI, restart-only, and run on both integrated and dedicated servers before `MinecraftServer.createLevels()`.

### `data/<ns>/marrow_worldgen/biome_regions.json`

- **`add_parameters`:** Appends 6D `Climate.ParameterPoint` entries (`temperature`, `humidity`, `continentalness`, `erosion`, `depth`, `weirdness`, optional `offset` defaulting to `0.0`) to the target dimension's `MultiNoiseBiomeSource`.
- **`regions` and `replacements`:** Composes weighted biome replacements across all loaded mods into a shared per-target-biome pool (alongside `vanilla_weight`, default `100`). A deterministic, world-seed-salted, domain-warped 2D/3D jittered Voronoi cell hash picks vanilla or a winning region (default `cell_size: 512`, `jitter: 0.75`, `warp: 0.35`, optional `cell_height` for 3D cells and `salt`). Targets accept biome IDs, `#ns:tag` biome tags, or `"*"`. Replacements support optional 6D `climate` ranges, `depth`, `y_range`, and `cell_range` (`[min, max]` in `0..1`).
- **Standalone `cell_range` overlays:** A replacement with `cell_range` and no `region` acts as a deterministic cellular mask (for example rare deep-cave biomes at `cell_range: [0.9, 1.0]` and `y_range: [-64, -1]`).
- **Config gating:** Optional `config_key` (`"<mod_id>.<subkey>"`, read from `<gameDir>/config/<mod_id>.bcfg`), `config_default` (default `true`), `invert` (default `false`), `config_weight_key`, `weight_multiplier`, `config_multiplier_key`, `config_multiplier_scale`, and `config_vanilla_weight_key`. Setting an effective weight to `0` disables the entry and omits it from `BiomeSource.possibleBiomes()`.
- **Inspecting the resolved plan from Blood:** Call server-only `Data.dimension_worldgen_json(dim, marrow.DIM_WG_JSON_BIOME_REGIONS, offset, mut out)` (`kind = 3`). It returns `-1` when no plan applies to the dimension, or a deterministic, sorted-key UTF-8 JSON snapshot (`schema_version: 1`, capped at 4 MiB, invalidated on plan rebuild/reset) containing `added_parameters`, `needs_climate`, `overlays`, `pools_by_target`, and `wildcard_pool`. Biome tags are expanded to sorted canonical IDs, disabled entries are omitted, only evaluated numeric weights are emitted (no raw `.bcfg` keys or values), and `climate` / `added_parameters` coordinates use exact quantized `long` values (`10_000` per `1.0`).

```json title="data/mymod/marrow_worldgen/biome_regions.json"
{
  "regions": [
    {
      "id": "mymod:forests",
      "dimension": "minecraft:overworld",
      "weight": 100,
      "targets": ["minecraft:forest"],
      "config_weight_key": "mymod.forests_weight"
    }
  ],
  "replacements": [
    {
      "biome": "mymod:amber_forest",
      "region": "mymod:forests",
      "weight": 10,
      "climate": { "temperature": [-0.45, 0.25] },
      "config_key": "mymod.enable_amber_forest"
    }
  ]
}
```

### `data/<ns>/marrow_worldgen/material_rule_additions.json`

Injects `MaterialRule` entries (either a `worldgen/material_rule` registry ID string or an inline rule JSON object) into any `minecraft:worldgen/material_rule` target, including `SequenceRule` targets (`minecraft:overworld/surface`, `minecraft:nether`) and single-rule targets (`minecraft:end`). Entries are sorted deterministically by `(priority ASC, namespace ASC, entry_index ASC)` (default `priority: 100`) and support `position` values `"prepend"` (default), `"after_bedrock"` (after leading `minecraft:bedrock_floor` / `minecraft:bedrock_roof` rules), and `"append"`, plus optional `config_key`, `config_default`, `invert`, and `optional`.

```json title="data/mymod/marrow_worldgen/material_rule_additions.json"
{
  "additions": [
    {
      "target": "minecraft:overworld/surface",
      "position": "prepend",
      "priority": 100,
      "config_key": "mymod.custom_dirts",
      "rule": "mymod:overworld/amber_soil"
    }
  ]
}
```

For headless E2E verification of natural biome and surface-rule generation, set `"world": { "name": "wg", "preset": "normal", "seed": 12345 }` in a `marrow mc-driver` scenario and query `/locate biome`.

## Procedural HSB block tints {#hsb-block-tints}

For worldgen blocks whose color shifts smoothly by block position (such as rainbow crystals, bark, or waving autumn leaves), register zero-upcall, chunk-worker-safe procedural tints in `MEXT`/`MBTP` v1 via `ContentPackBuilder.set_block_tint_hsb_linear` (`BLOCK_TINT_HSB_LINEAR = 6`) or `set_block_tint_hsb_sine` (`BLOCK_TINT_HSB_SINE = 7`), or their `*_layer` variants for `tintindex` `0..=7`. Static biome and constant tints remain in `MEXT`/`MBTN` v1 (`1..=5`), and both tables compose per layer on the same block.

## Biome modifiers, aquifer exclusions, repalettes, and data overlays {#biome-modifiers}

- **`data/<ns>/marrow_worldgen/biome_modifiers.json`:** Supports `add_features` (`biomes`, `step`, `features`, optional `priority`), `replace_features` (`biomes`, optional `step`, `from`, `to` string or array), `add_spawns` (additive mob spawn injection, detailed below), and `aquifer_exclusions` (wraps `NoiseGeneratorSettings.aquifers().exclusion` with `DensityFunctions.max` using either an inline/referenced `density_function` or a `cell_range` + `cell_size` + `jitter` + `warp` + `salt` + `y_range` mask). Every entry accepts `config_key`, `config_default`, `invert`, and `optional`. Files are read across layer 0 and stacked `marrow_layers/<k>/data/<ns>/` in deterministic `(priority, layer, namespace, entry)` order.
- **Additive mob spawns (`add_spawns` / `marrow:add_spawns`):** Appends weighted `MobSpawnSettings.SpawnerData` entries to each matching biome's `minecraft:gameplay/natural_mob_spawns` attribute before levels are created, without overriding vanilla biome JSON files or changing registry lifecycle. Both ambient spawning (`ChunkGenerator.getMobsAt`, `WorldRead.biome_mobs_at`) and chunk-generation `creature` spawning see the merged list, while structure spawn overrides and Nether fortress bounds stay exclusive and `MEXT`/`MSPN` `SpawnPlacements` remain the spawn-position check. Each entry takes `biomes` (ID, `#tag`, `"*"`, or array), optional `exclude_biomes` (ID, `#tag`, or array), `category` (any `MobCategory` except `misc`), `spawners` (`[{ "type", "weight", "min_count", "max_count" }]`, `1..256` per entry), optional `type` (must be `"marrow:add_spawns"` when present), and optional `priority` (default `100`). Entries fail closed with a `HostDiagRing` warning on unknown or loader-namespaced IDs/keys, unknown fields, non-integer or out-of-range numbers (`weight` in `1..1000000`, `min_count` in `1..64`, `max_count` in `min_count..64`), `misc`/player/non-summonable entity types, or missing `exclude_biomes` targets (even when `optional: true`, so exclusions never silently widen spawns). Exact duplicate `(type, weight, count)` entries are deduplicated, and each `(biome, category)` list is capped at `512` entries and `Integer.MAX_VALUE` total weight. `spawn_cost` and `remove_spawns` are not part of v1.

```json
{
  "add_spawns": [
    {
      "biomes": "#minecraft:is_overworld",
      "exclude_biomes": ["minecraft:mushroom_fields", "minecraft:deep_dark"],
      "category": "monster",
      "spawners": [
        { "type": "mymod:moss_slime", "weight": 100, "min_count": 2, "max_count": 4 }
      ]
    }
  ]
}
```
- **`marrow:cellular` density function:** Registered in `DENSITY_FUNCTION_TYPE` with `cell_size`, `cell_height`, `jitter`, `warp`, `salt`, optional `cell_range`, and optional `y_range`. Uses the exact same Voronoi math as `biome_regions.json` so cave-biome masks and aquifer exclusions align bit-for-bit.
- **Structure repalettes and `marrow:biome_block_swap`:** `pool_additions.json` and `processor_additions.json` now accept `config_key` / `config_default` / `invert`. The built-in `marrow:biome_block_swap` structure processor swaps blocks (preserving matching `BlockState` properties such as stair `facing` and `half`) with optional `biomes` and `config_key` gating, usable in `worldgen/processor_list/*.json`, `processor_additions.json`, and `data/<ns>/marrow_worldgen/structure_repalettes.json` (which attaches `processor_list` or inline `replacements` to `TemplateStructurePiece` templates such as `minecraft:shipwreck/` and `minecraft:woodland_mansion/`).
- **Config-gated `data/` overlays (`data/<ns>/marrow_worldgen/data_overlays.json`):** Declares `overlays: [{ "id", "config_key", "config_default", "invert", "priority" }]`. Enabled overlays mount `data/<ns>/marrow_worldgen/overlays/<id>/<target_ns>/<rel_path>.json` as `SERVER_DATA` layers on top of the base pack (each JSON is still checked by `VirtualPackV2.isSafeVanillaServerData`).

## Custom Blood features and placement filters {#custom-features}

Register a data-driven feature with `"type": "marrow:feature"` (`id`, optional integer `variant`, optional string or JSON `params`) and subscribe to the `.FeaturePlace` extended hook (`pub fn on_feature_place(ev: marrow.FeaturePlaceEvent)`, requires `.WorldWrite`, zero primary `HOOK_*` bits). While `on_feature_place` runs, `WorldRead.get_block` and `WorldRead.get_blocks` read the active `WorldGenLevel` (including writes made earlier in the callback and during `/place feature`). `get_blocks` reads in batches of up to `4,096` cells (`x` fastest, then `z`, then `y`) without loading chunks; during generation it covers the feature's write zone (the center chunk and its direct neighbors), and farther chunks, cells outside build height, and other dimensions return `BLOCK_UNLOADED`. `WorldWrite.set_block`, `WorldWrite.set_blocks`, `WorldWrite.fill_box`, and `WorldWrite.set_block_flags` write to the same level (bounded to `32,768` writes and checked against `WorldGenRegion`'s write zone).

Two zero-upcall placement filters are also built in:
- **`marrow:noise_slope`:** `{ "type": "marrow:noise_slope", "heightmap": "MOTION_BLOCKING_NO_LEAVES", "min_slope": 0, "max_slope": 3, "offset": 1 }` (checks `max - min` height across center and the 4 cardinal offsets, `offset` in `1..16`).
- **`marrow:config_condition`:** `{ "type": "marrow:config_condition", "config_key": "mymod.flag", "config_default": true, "invert": false }`.

To invoke any registered `worldgen/feature` (vanilla or `marrow:feature`) from a sapling, bonemeal, or command hook, call `WorldWrite.place_feature(dim, x, y, z, xxh64("ns:path", 0)) -> bool`.

To change a biome in a loaded chunk (or on the promoting chunk during `HOOK_CHUNK_GEN`), call `WorldWrite.set_biome(dim, x, y, z, xxh64("ns:path", 0)) -> bool` (server-only, requires `.WorldWrite`). On Minecraft `26.4.1`, `LevelChunkSection` stores biomes per block (`16x16x16`), so each call changes the single block `(x, y, z)` to match `/fillbiome`, not a `4x4x4` quart cell. It never loads chunks synchronously, fails closed on unknown biomes or out-of-bounds coordinates (no `minecraft:plains` fallback), marks changed chunks unsaved, and coalesces dirty chunks per dimension to resend once at the end of the server tick via `ChunkMap.resendBiomesForChunks` (never mid-`HOOK_CHUNK_GEN`). Use `WorldRead.biome_climate_at` for exact per-block reads; `WorldRead.biome_at` mirrors each `4x4x4` quart cell from its `(x & ~3, y & ~3, z & ~3)` corner and updates immediately when you write that corner.

To write plain text onto a placed standing, wall, or hanging sign without `.Admin` or `BE_NBT_ALLOW_OPERATOR`, call `WorldWrite.set_sign_text(dim, x, y, z, front, line, text) -> bool` (server-only, requires `.WorldWrite`). It accepts `line` in `0..SIGN_LINES` (`0..4`) and valid UTF-8 up to `SIGN_LINE_MAX_BYTES` (`512`) bytes with only allowed chat characters (no control characters, line breaks, or `U+00A7` section signs), writes strictly literal `Component.literal` text (no click events, hover events, JSON, or selectors) into both the unfiltered and filtered message for that line, and preserves the other lines, dye color, glowing state, and waxed state (overwriting waxed signs while keeping them waxed). It works in the same hook right after `WorldWrite.set_block`, in `.ChunkGen` (promoting chunk or loaded neighbor, without calling `setChanged()` or `sendBlockUpdated()`), and in `.ChunkDecorate` (active `ProtoChunk` or writable `WorldGenRegion` neighbor after `write_chunk_sections`), and returns `false` on invalid input, missing signs, unloaded chunks, client hooks, off-thread calls outside `.ChunkDecorate`, or a stopping/stopped server. `WorldRead.sign_text` reads it back immediately on loaded chunks, in `.ChunkGen`, and in `SimHost` (and after the chunk loads for `.ChunkDecorate`).

## Hidden biomes, legacy aliases, boats, zombies, and block extras v2 {#worldgen-polish}

- **Hidden buffet biomes:** List retired biomes in `data/<ns>/marrow_worldgen/hidden_biomes.json` (`{ "biomes": ["ns:old_biome"] }`) or tag them `#marrow:hidden_from_buffet` to hide them from the single-biome world screen while keeping existing saves readable.
- **Legacy registry aliases:** Map renamed mod IDs in `data/<ns>/marrow_worldgen/registry_aliases.json` (`{ "block": { "ns:old": "ns:new" }, "item": { ... }, "entity_type": { ... }, "biome": { ... } }`). Lookups resolve strictly on miss, flatten multi-hop chains, drop cycles, and never alias `minecraft:` IDs.
- **3-band swamp grass & modded nylium:** Biomes that set both `grass_color_modifier: "swamp"` and an explicit `grass_color` override get a 3-band swamp grass tint (`#4C763C`, the override color, and `#6A7039`). Bonemealing `minecraft:netherrack` spreads adjacent modded `#minecraft:nylium` blocks alongside vanilla crimson and warped nylium.
- **Custom boats, rafts, zombies, spawn placements, and colored particles (zero-ABI):** Use `ContentPackBuilder.set_entity_boat` (`ENT_BASE_BOAT = 5`), `set_entity_chest_boat` (`ENT_BASE_CHEST_BOAT = 6`), `set_entity_raft` / `set_entity_chest_raft` (sets `BOAT_FLAG_RAFT` / `ENT_BASE_FLAG_RAFT = 1 << 6` to spawn `Raft` / `ChestRaft` and render `RaftModel` without a water patch, stripping `_raft` / `_chest_raft` for `textures/entity/boat/<wood>.png` and `textures/entity/chest_boat/<wood>.png`), `set_entity_zombie` (`ENT_BASE_ZOMBIE = 7` + `MEXT`/`MZMB` v1), `set_spawn_placement` (`MEXT`/`MSPN` v1), and `PART_FLAG_COLORED` (`1 << 11`, `ParticleType<ColorParticleOption>`). Setting `ENT_FIRE_IMMUNE` on a boat or raft `EntityDef.flags` calls `EntityType.Builder.fireImmune()` so it does not burn in fire or lava (vanilla `AbstractBoat` buoyancy still checks only `FluidTags.WATER`).
- **Block extras v2 (`MEXT`/`MBX2` v1):** Composable per-block setters `set_block_sound_set` (points at `data/<ns>/block_sound_set/<name>.json`), `set_block_speed_factor`, `set_block_stuck_speed`, `set_block_graze_revert` (sheep `EatBlockGoal`), `set_block_beacon_beam_rainbow`, `set_block_beacon_beam_color`, `set_block_friction`, `set_block_sticky`, and `set_block_light_dampen_full` (applied to plain blocks and every `BlockBase`).
- **Ambient block particles (`MEXT`/`MBAP` v1/v2/v3/v4/v5):** Register zero-upcall client `animateTick` particles with `ContentPackBuilder.set_block_anim_particle(ns, path, particle_id, chance, flags)` (`MBAP` v1, 24 B), or gate them on a live boolean config option with `set_block_anim_particle_if(..., cfg_key)` (`MBAP` v2, 32 B). To place particles in a `NORTH`-canonical `1/16`-block box (`-16.0..=32.0`, `min <= max`, with `min == max` or `BlockAnimParticleBox.point(x, y, z)` for an exact fixed point) or attach up to `16` bindings to one block (such as smoke and flame on a torch), use `set_block_anim_particle_box`, `set_block_anim_particle_box_if`, `add_block_anim_particle`, `add_block_anim_particle_if`, `add_block_anim_particle_box`, or `add_block_anim_particle_box_if` (`MBAP` v3, 56 B, emitted only when a custom box or multiple bindings per block are present). To restrict a binding to matching block states (for example `"lit=true"` or `"lit=true,facing=north"`), use `set_block_anim_particle_ex` or `add_block_anim_particle_ex` taking `(..., bounds, state_filter, cfg_key)` (`MBAP` v4, 64 B, emitted only when at least one surviving binding has a non-empty `state_filter`; `""` matches all states, `cfg_key = ""` is ungated, and the host pre-resolves each filter once per block into an identity `BlockState` set for zero-allocation `animateTick` lookups, warning once and matching 0 states on unknown properties or values). For colored or scaled particles such as `minecraft:dust` or `minecraft:entity_effect`, call `add_block_anim_particle_tinted(ns, path, particle_id, color_rgba, scale, chance, flags, bounds, state_filter, cfg_key) -> bool` (`MBAP` v5, 72 B, `0xRRGGBBAA`, finite `scale` in `0.01..=4.0`, emitted only when a tinted binding is present; `marrow check` warns on untinted `minecraft:dust`). `set_*` replaces all earlier bindings for that block and `add_*` appends in registration order; boxes rotate around `(8, 8, 8)` with the block's `FACING` or `HORIZONTAL_FACING` property using the same convention as `MSH2` shapes. `cfg_key` is scoped to the owning mod's `id` (`<mod_id>.<subkey>`, matching `Save.cfg_get`/`Save.cfg_set` and `config/<mod_id>.bcfg`): the builder prefixes `<ns>.`, and `marrow export-content`, `marrow pack`, and `marrow fuse` rewrite any declared extra namespace in `marrow.blood` `namespaces` to `<mod_id>.` (the client host also resolves uniquely owned `MCAT` extra namespaces for older `.clot` archives). It rejects host-only and shared ephemeral keys (`marrow.*`, `ui.vanilla_*`, `clot_path*`, `game_dir.*`, `world_dir.*`, `marrow-server-sync.*`, and `jei.{open_category,show_recipes,show_uses,search}`), accepts `bcfg` booleans (`true`/`1`/`yes`/`on` or `false`/`0`/`no`/`off`), defaults to `true` when unset or invalid, and refreshes its cached per-binding flag on load, config reload, `marrow:cfg_sync`, and `Save.cfg_set` with no restart or per-tick mod call.

## Read-only terrain and feature previews {#terrain-previews}

Server-side mods with `.WorldRead` can preview ungenerated chunks asynchronously through `WorldRead.terrain_sample_req` without loading chunks into `ChunkMap` or writing region files:

- `TERRAIN_DETAIL_FAST_GRID` (`0`): fast strided base-noise column and biome grid returning `MTS1` (`MTS1_ACCURACY_BASE_NOISE = 1`, `MTS1_FLAG_PREVIEW_ONLY`).
- `TERRAIN_DETAIL_TERRAIN` (`1`): single-chunk shaped terrain without placed features or structures, returning `MCS1` (`MCS1_ACCURACY_TERRAIN_NO_FEATURES = 2`, `MCS1_FLAG_PREVIEW_ONLY`).
- `TERRAIN_DETAIL_FEATURES` (`2`, opt-in): runs `ChunkStatus.FEATURES` (trees, placed features, and structures) on a throwaway 3x3 `TERRAIN` ring plus sparse `STRUCTURE_STARTS` up to radius `8` inside an isolated scratch `WorldGenRegion`, returning `MCS1` with `MCS1_ACCURACY_FEATURES = 4` and `MCS1_FLAG_PREVIEW_ONLY`. It requires `step = 1`, `count_x = 16`, `count_z = 16`, and chunk coordinates in `TERRAIN_FEATURES_MIN_CHUNK_COORD..=TERRAIN_FEATURES_MAX_CHUNK_COORD`. POI updates, entities, entity ID allocation, block/fluid ticks, lighting, and `StructureCheck` writes are suppressed. Only the target chunk is decorated (matching `ChunkStatus.FEATURES`), so features rooted in a neighbor chunk that overhang the border are not included, and native `marrow:feature` callbacks are skipped (setting `MCS1_FLAG_PREVIEW_PARTIAL | MCS1_FLAG_UNPREVIEWED_GEN_MOD`).

Servers can cap or disable `TERRAIN_DETAIL_FEATURES` with JVM system properties (disabled, over-cap, and timed-out requests complete with `WQ_STATUS_ERR` and never fall back to `TERRAIN_DETAIL_TERRAIN`):

- `-Dmarrow.worldgen_preview.features_enabled=true|false` (default `true`)
- `-Dmarrow.worldgen_preview.features_max_concurrent=1..4` (default `1`)
- `-Dmarrow.worldgen_preview.features_max_queued=0..256` (default `16`; `0` disables)
- `-Dmarrow.worldgen_preview.features_timeout_ms=50..30000` (default `2000`)
- `-Dmarrow.worldgen_preview.features_structure_radius=0..8` (default `8`; values below `8` set `MCS1_FLAG_PREVIEW_PARTIAL` when structures are enabled)

## Generate quart biomes before upscale {#chunk-noise-biomes}

Subscribe to `.ChunkNoiseBiomes` with `.Gen` and `.WorldWrite`. The serialized callback is `on_chunk_noise_biomes()`. Parallel mods set `parallel_terrain: true` and define `on_chunk_noise_biomes_worker(ctx: marrow.TerrainWorkerContext) needs { marrow.TerrainWorker }`. Stage `6` (`CHUNK_STAGE_NOISE_BIOMES`) shares the terrain plan and worker scratch pool with `.ChunkNoise`.

Write the center chunk with `write_chunk_biomes` or `write_chunk_biomes_batch`. Create a reusable buffer with `ChunkBiomeBatch.new()` or `ChunkBiomeBatch.with_capacity(cap_bytes)`, append sections with `ChunkBiomeBatch.push_uniform(mut batch, sec_y, biome_hash)` or `ChunkBiomeBatch.push_section(mut batch, sec_y, palette, indices)`, and submit with `TerrainWorker.submit_chunk_biome_batch(dim, cx, cz, mut batch)` (zero SDK-side heap allocation or payload copy, stamping the 12-byte inline prefix) or pass `ChunkBiomeBatch.bytes(batch)` to `write_chunk_biomes_batch`. Call `ChunkBiomeBatch.clear(mut batch)` between chunks to reuse capacity. A batch accepts `1..=256` distinct section heights (up to `149,508` payload bytes). Mixed sections use `64` indices in YZX order (`x + 4 * z + 16 * y`), with `CHUNK_BIOME_UNCHANGED` (`0xFF`) leaving the previous sample untouched.

Call `cancel_event()` after filling every quart across the chunk's generation height. Missing samples, traps, or an uncancelled event discard the staged field and run vanilla `createNoiseBiomes`. Minecraft still runs neighbor-aware `upscaleBiomes` on the published field. Block writes and heightmap priming are rejected during this stage. Note that `Data.dimension_worldgen_info(dim)` reports `NoiseSettings.minY()` / `height()` (`128` for vanilla Nether and End), whereas `HOOK_CHUNK_NOISE_BIOMES` checks the full `dimension_type` bounds from `ProtoChunk.getHeightAccessorForGeneration()` (`256` for vanilla Nether and End, `384` for Overworld, or custom `-2032..2032`, unless the chunk is upgrading via `RetroGen`). Read `WorldRead.world_info(dim)` (`min_y` and `height`) in `on_world_load` or another server hook and store it in your published terrain plan for parallel workers.
## Opt-in parallel terrain hooks {#parallel-terrain}

By default, `.ChunkNoiseBiomes`, `.ChunkNoise`, `.ChunkSurface`, and `.ChunkCarve` run on the serialized server/worldgen domain. A `side: .Server` or `side: .Both` mod can opt into concurrent execution on Minecraft's `Util.backgroundExecutor()` threads (independent of `HOOK_SERVER_TICK`) by setting `parallel_terrain: true` in `marrow.blood` and defining `on_chunk_noise_biomes_worker`, `on_chunk_noise_worker`, `on_chunk_surface_worker`, or `on_chunk_carve_worker`:

```blood
pub fn on_chunk_noise_worker(ctx: marrow.TerrainWorkerContext) needs { marrow.TerrainWorker } {
    // Acquire an immutable plan, lease worker-local scratch, write center sections,
    // and call marrow.TerrainWorker.cancel_event() to skip vanilla buildTerrain.
}
```

- **All-or-nothing per stage:** Parallel dispatch activates for a stage only when every active subscriber to that stage sets `parallel_terrain: true` (up to 64 subscribers). Mixed packs stay on the serialized path and still call `on_chunk_*_worker` with `TERRAIN_WORKER_FLAG_SERIAL`, `worker_slot == TERRAIN_WORKER_SERIAL_SLOT`, and the real `dim`, `cx`, `cz`, `seed`, `data_revision`, and `world_epoch`.
- **Restricted surface:** `marrow.TerrainWorker` allows only center-chunk `write_chunk_sections` (including the 28-byte uniform fast path), center-chunk `write_chunk_sections_batch` / zero-copy `submit_chunk_section_batch`, center-chunk `write_chunk_biomes`, center-chunk `write_chunk_biomes_batch` / zero-copy `submit_chunk_biome_batch`, same-dimension `chunk_structure_refs`, per-chunk `cancel_event`, immutable plan reads, and worker-local scratch leases. Mutable server state, queued commands, and IPC are denied.
- **Immutable plans and worker-local scratch:** Publish a compiled dimension plan from `on_init`, a serialized server hook (such as `on_world_load` or `on_server_tick`), or the server pass of `on_config_reload` with `marrow.terrain_plan_publish<T>(dim, seed, data_revision, move plan)` (the client pass of `on_config_reload` soft-returns `false` for `.Both` mods; `on_shutdown` denies new plan publication). Workers read it concurrently via `marrow.terrain_plan_acquire<T>(ctx.dim, ctx.seed, ctx.data_revision)` (returning `Option<std.sync.Shared<T>>`; release with `std.sync.Shared.release`) and keep reusable per-worker buffers via `terrain_scratch_try_claim`, `terrain_scratch_init`, and `terrain_scratch_release`.
- **Plan and scratch teardown lifecycle:** Marrow has no separate `on_world_unload` hook. Call `marrow.terrain_plan_clear<T>(dim)` and `marrow.terrain_scratch_drop_all<T>()` (both need `marrow.Core`) in `on_shutdown` for exit, mod unload, pack swap, and hot reload, and in `on_world_load` (or the server pass of `on_config_reload`) when rotating worlds or config. Calling `terrain_plan_publish<T>` for the same `dim` also replaces and drops the prior same-generation plan automatically. Avoid clearing plans in `on_world_save`, because `on_world_save` also runs on periodic autosaves while chunk generation may still need the plan (`terrain_scratch_drop_all<T>()` is safe there but forces workers to reallocate on the next chunk). `terrain_scratch_drop<T>()` drops only the calling worker slot.
  - **Integrated, dedicated, and remote `.Both` behavior:** Starting in `v0.3.24`, `on_shutdown` permits `terrain_plan_clear<T>(dim)` (zero handle only) and `terrain_scratch_drop_all<T>()` on both integrated and dedicated servers; the runtime quiesces active terrain workers before running `on_shutdown` and invalidates the slot tables afterward. On the client pass of `on_config_reload` and during `on_shutdown` while connected to a remote server, `terrain_plan_clear` soft-returns `false` and `terrain_scratch_drop_all` soft-returns `0` so `.Both` mods do not trap. Other client hooks, remote sessions outside `on_shutdown`, parallel terrain workers, job workers, and audio ticks are denied with `SVC_ERR_DENIED`. (On `0.3.23`, integrated-server `on_shutdown` denied `terrain_plan_clear` because `HOOK_SHUTDOWN` is a shared hook and the gate rejected it before reading the zero handle.)
  - **World changes and automatic runtime cleanup:** When the server stops and clears `world_dir`, the runtime drains active workers and bumps `world_epoch`. Prior-world plan and parked scratch handles stay tagged with their old `world_epoch` (hidden from `terrain_plan_acquire` and `terrain_scratch_try_claim` in the new world) so `on_shutdown` or the next `on_world_load` can still drop the underlying typed `std.hot` boxes. (If the 256-entry plan table fills up, a new publish may evict a stale-epoch slot.) The runtime automatically clears its internal handle tables after `on_shutdown`, on full loader reset, and on quarantine (without invoking mod code on quarantine), and frees its own internal batch snapshot buffers on `world_dir` change, loader reset, and shutdown; typed `std.hot` boxes created by a mod are freed only when the mod drops or replaces them.

```blood
// Subscribe to .Shutdown in marrow.blood (works for .Server and .Both mods on
// integrated servers, dedicated servers, hot reload, and remote-session exit).
pub fn on_shutdown() needs { marrow.Core } {
    let _cleared: bool = marrow.terrain_plan_clear<MyPlan>(0i32)
    let _dropped: u32 = marrow.terrain_scratch_drop_all<MyScratch>()
}
```
