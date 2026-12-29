---
title: Structures
description: Load a ruined Ember Shrine from .schem or .nbt with marrow/schematic and marrow/worldgen, fit terrain, add a loot chest, rotate 90 degrees, and compare aerial shots at seed 0x6D6172726F77.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

> [!NOTE] Live ChunkGen on 26.4.1
> The `schematic` and `worldgen` placement helpers run in `blood test`, `SimHost`, and on the live `26.4.1` host inside `.ChunkGen` (dispatched once per newly generated chunk) or via commands and `WorldWrite`. `.ChunkDecorate` is dispatched live as well, before and after vanilla decoration. `.ChunkNoise`, `.ChunkSurface`, and `.ChunkCarve` are also dispatched live inside `ChunkStatus.TERRAIN` on `26.4.1` (center `ProtoChunk` only; `Core.cancel_event()` in `.ChunkNoise` skips vanilla's fused `buildTerrain` pass).

**Goal:** Place a ruined **Ember Shrine** (`ember:ember_shrine`) from a `.schem` or `.nbt` file on top of terrain with a deterministic loot chest. Capture an aerial shot headlessly, then rotate the shrine 90 degrees and swap its lanterns to soul lanterns using `--seed 0x6D6172726F77`.

## 1. Where every file lives {#files}

Keep the shrine loader, palette map, and loot table in `ember/shrine.blood`. Store the structure template under standard `assets/ember/structures/` paths:

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets, .Gen]`, `hooks: []`)
  - `package.blood` Depends on `schematic`, `worldgen`, and `content`
  - `shrine.blood` Decodes `.schem`/`.nbt`, rotates, anchors to terrain, and rolls loot
  - `shrine_tests.blood` Tests round-trip decode, 90-degree rotation, halo overflow, and loot
  - `assets/ember/` Packed into `SECT_ASSET_VFS` (slot 4)
    - `structures/ember_shrine.schem` Sponge `.schem` or vanilla `.nbt` template
:::

| Format | Decoder | Encoder |
|---|---|---|
| Sponge .schem (v2/v3) | `schematic.decode_sponge` | `schematic.encode_sponge_v2`, `schematic.encode_sponge_v3` |
| Vanilla structure .nbt | `schematic.decode_structure_nbt` | `schematic.encode_structure_nbt` |
| Litematica .litematic | `schematic.decode_litematic` | `schematic.encode_litematic` |

## 2. Load, rotate, and anchor the shrine {#define}

`schematic.decode_schematic_auto` reads Sponge `.schem`, vanilla `.nbt`, and `.litematic` files with a strict `max_voxels` cap. `worldgen.StructurePlacement` handles chunk spacing, terrain fitting (`anchor_surface: true`), and cross-chunk neighbor writes inside a `+-16`-block overflow halo.

```blood title=ember/shrine.blood
namespace ember

/// Quarter-turns around Y (0 = 0 deg, 1 = 90 deg, 2 = 180 deg, 3 = 270 deg).
pub const SHRINE_ROT_STEPS: i32 = 0i32
/// Runtime state ID for a standard lantern block.
pub const STATE_LANTERN: u32 = 100u32
/// Runtime state ID for a soul lantern block.
pub const STATE_SOUL_LANTERN: u32 = 101u32
/// Runtime state ID for the shrine loot chest.
pub const STATE_CHEST: u32 = 102u32
/// Active lantern placed on shrine pillars. Swap to STATE_SOUL_LANTERN to re-tint.
pub const SHRINE_LANTERN_ID: u32 = STATE_LANTERN

/// Maximum voxel count allowed when decoding a shrine schematic.
pub const SHRINE_MAX_VOXELS: u64 = 65_536u64
/// Item ID for an ember ingot in the shrine loot table.
pub const LOOT_EMBER_INGOT: u32 = 201u32
/// Item ID for emberite ore in the shrine loot table.
pub const LOOT_EMBERITE_ORE: u32 = 202u32

/// Strips optional bracketed blockstate properties (`name[k=v,...]` -> `name`).
priv fn block_base_id(state: str) -> str {
    match (try state.find("[")) {
        .Ok(open) => state[0u64..open].clone(),
        .Err(_) => state.clone(),
    }
}

/// Maps one canonical blockstate string by its base resource ID, returning `.Err(state)`
/// when a state is unmapped so typos and missing entries never turn into stone.
priv fn map_shrine_state(state: str) -> Result<u32, str> {
    let id: str = block_base_id(state)
    if id == schematic.AIR_STATE { return .Ok(worldgen.STATE_AIR) }
    if id == "minecraft:stone_bricks" { return .Ok(worldgen.STATE_STONE) }
    if id == "minecraft:lantern" { return .Ok(SHRINE_LANTERN_ID) }
    if id == "minecraft:chest" { return .Ok(STATE_CHEST) }
    .Err(state.clone())
}

/// Decodes a .schem or .nbt buffer and rotates it by SHRINE_ROT_STEPS.
pub fn load_shrine(raw: [u8]) -> schematic.Schematic fails { schematic.SchemError } {
    let base: schematic.Schematic = schematic.decode_schematic_auto(raw, SHRINE_MAX_VOXELS)?
    schematic.Schematic.rotate_y(base, SHRINE_ROT_STEPS)
}

/// Maps every schematic palette entry to a runtime u32 block state ID,
/// returning the first unmapped original state string on error.
pub fn map_shrine_palette(palette: [str]) -> Result<Vec<u32>, str> {
    let out: Vec<u32> = Vec.with_capacity<u32>(palette.len())
    let i: u64 = 0u64
    while i < palette.len() {
        match map_shrine_state(palette[i]) {
            .Ok(id) => out.push(id),
            .Err(unknown) => return .Err(move unknown),
        }
        i += 1u64
    }
    .Ok(move out)
}

/// Attaches the Ember Shrine placement rule to a worldgen GenConfig.
pub fn attach_shrine(
    mut cfg: worldgen.GenConfig,
    raw: [u8],
) -> Result<(), str> fails { schematic.SchemError } {
    let schem: schematic.Schematic = load_shrine(raw)?
    let pmap: Vec<u32> = match map_shrine_palette(schem.palette.view_of()) {
        .Ok(ids) => move ids,
        .Err(unknown) => return .Err(move unknown),
    }
    cfg.structures.push(worldgen.StructurePlacement {
        schem: move schem
        palette_map: move pmap
        spacing_chunks: 8i32
        separation_chunks: 3i32
        biome_filter: -1i32
        y_offset: 0i16
        anchor_surface: true
        skip_air: true
        salt: 0xE3B3_0001u64
    })
    .Ok(())
}

/// Records the shrine chest block-entity stamp at (wx, wy, wz).
pub fn stamp_shrine_chest(
    mut work: worldgen.ChunkWork,
    wx: i32,
    wy: i32,
    wz: i32,
    nbt_off: u32,
    nbt_len: u32,
) {
    work.block_entities.push(worldgen.BlockEntityStamp {
        x: wx
        y: wy
        z: wz
        clot_nbt_off: nbt_off
        clot_nbt_len: nbt_len
        state_pal: STATE_CHEST.to_u16()
        pad: 0u16
    })
}

/// Builds the deterministic loot table rolled when opening the shrine chest.
pub fn shrine_loot_table() -> content.LootTable {
    let table: content.LootTable = content.LootTable.new()
    let entries: [content.LootEntry; 2] = [
        content.LootEntry {
            item_id: LOOT_EMBER_INGOT
            weight: 3u32
            min_count: 1u32
            max_count: 4u32
            flags: 0u32
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
        content.LootEntry {
            item_id: LOOT_EMBERITE_ORE
            weight: 5u32
            min_count: 2u32
            max_count: 6u32
            flags: 0u32
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    content.LootTable.add_pool(mut table, 2u32, 3u32, 0.0f32, entries)
    table
}
```

:::details Show manifest, package.blood, and shrine_tests.blood
```blood title="ember/marrow.blood, package.blood, and shrine_tests.blood"
// ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Assets, .Gen]
    // Add .Init and .ChunkGen once you define on_init and on_chunk_gen.
    hooks: []
    deps: []
}

// ember/package.blood
Package {
    name: "ember"
    caps: []
    unloaded: ["examples/ember/marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
        Dep { name: "schematic", caps: [] },
        Dep { name: "worldgen", caps: [] },
    ]
}

// ember/shrine_tests.blood
namespace ember

priv fn make_sample_shrine() -> schematic.Schematic fails { schematic.SchemError } {
    let s: schematic.Schematic = schematic.Schematic.new(5u16, 4u16, 3u16)?
    let brick: u16 = schematic.Schematic.intern_state(mut s, "minecraft:stone_bricks")?
    let lantern: u16 = schematic.Schematic.intern_state(mut s, "minecraft:lantern[hanging=false,waterlogged=false]")?
    let chest: u16 = schematic.Schematic.intern_state(mut s, "minecraft:chest[facing=north,type=single,waterlogged=false]")?
    schematic.Schematic.set(mut s, 0u16, 0u16, 0u16, brick)
    schematic.Schematic.set(mut s, 0u16, 3u16, 0u16, lantern)
    schematic.Schematic.set(mut s, 2u16, 0u16, 1u16, chest)
    s
}

test "shrine rotates cleanly and rolls deterministic chest loot" {
    let orig: schematic.Schematic = try {
        make_sample_shrine()?
    } catch {
        _ => { assert false; return },
    }
    let bytes: Vec<u8> = schematic.encode_sponge_v2(orig)
    let rot: schematic.Schematic = try {
        let dec: schematic.Schematic = schematic.decode_schematic_auto(bytes.view_of(), SHRINE_MAX_VOXELS)?
        schematic.Schematic.rotate_y(dec, 1i32)
    } catch {
        _ => { assert false; return },
    }
    assert rot.width == 3u16 && rot.length == 5u16
    assert schematic.Schematic.non_air_count(rot) == 3u64

    let work: worldgen.ChunkWork = worldgen.ChunkWork.new(0i16, 128u16)
    let .Ok(pmap) = map_shrine_palette(rot.palette.view_of()) else { assert false; return }
    assert map_shrine_palette(["minecraft:stone_brick_typo[axis=y]"]) == .Err("minecraft:stone_brick_typo[axis=y]")
    let placed: u64 = worldgen.stamp_schematic(
        mut work, rot, pmap.view_of(), 14i32, 64i32, 6i32, true, worldgen.STATE_AIR,
    )
    assert placed == 3u64
    assert work.get(14i32, 64i32, 6i32) == worldgen.STATE_STONE
    assert work.get(14i32, 67i32, 6i32) == SHRINE_LANTERN_ID
    assert work.get(13i32, 64i32, 8i32) == STATE_CHEST

    let table: content.LootTable = shrine_loot_table()
    let ids: [u32; 8] = [0u32; 8]
    let counts: [u32; 8] = [0u32; 8]
    let rolled: u32 = content.roll_loot(table, 0x6D6172726F77u64, 0u8, false, 0.0f32, 0.0f32, mut ids, mut counts)
    assert rolled >= 2u32
}
```
:::

## 3. Test and bundle into pack.clot {#bundle}

Run the unit test, then fuse and compile `ember` into `pack.clot`. The `.schem` template packs into slot 4 (`SECT_ASSET_VFS`) and worldgen metadata packs into slot 15 (`SECT_WORLDGEN_DIMS`).

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json
```

## 4. Capture an aerial shot headlessly {#capture}

Launch standalone vanilla Minecraft `26.4.1` (use `marrow launch-plan --version 26.4.1` to generate silent headless flags) with `--seed 0x6D6172726F77 --agent --headless`. Fly above the shrine, aim down at its center, and save `shrine-before.png` using either the CLI or `marrow mcp`.

:::tabs
```sh label="marrow drive"
marrow drive act '{"type":"cmd","text":"/time set 14000"}'
marrow drive act '{"type":"cmd","text":"/place structure ember:ember_shrine 0 64 0"}'
marrow drive goto 12 80 12
marrow drive look 135 48
marrow drive wait --frames 10
marrow drive shot --stage final -o shrine-before.png
```

```json label="marrow mcp (stdio JSON-RPC)"
[
  { "name": "mc_act", "arguments": { "type": "cmd", "text": "/time set 14000" } },
  { "name": "mc_wait", "arguments": { "frames": 10 } },
  { "name": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

## 5. Rotate 90 degrees and swap the lantern {#tweak}

Leave `marrow dev ember` running in a second terminal so saving reloads your mod automatically. Update two constants in `ember/shrine.blood` to rotate the shrine 90 degrees and swap warm lanterns for soul lanterns.

```blood title=ember/shrine.blood
// Before:
// pub const SHRINE_ROT_STEPS: i32 = 0i32
// pub const SHRINE_LANTERN_ID: u32 = STATE_LANTERN

// After:
pub const SHRINE_ROT_STEPS: i32 = 1i32
pub const SHRINE_LANTERN_ID: u32 = STATE_SOUL_LANTERN
```

```sh title=Terminal
# In one terminal, keep hot-reload active:
marrow dev ember

# Re-run the exact same capture at --seed 0x6D6172726F77:
marrow drive act '{"type":"cmd","text":"/place structure ember:ember_shrine 0 64 0"}'
marrow drive goto 12 80 12
marrow drive look 135 48
marrow drive wait --frames 10
marrow drive shot --stage final -o shrine-after.png
marrow diff-png shrine-before.png shrine-after.png --out-diff shrine-diff.png
```

## 6. Compare both shots side by side {#compare}

Both runs share `--seed 0x6D6172726F77`, the same dusk sky, and the same camera pose. Only the shrine orientation and lantern glow change.

:::compare
![Before · 0 deg · lantern](/media/docs/first-structure-compare-before.webp)

![After · 90 deg · soul lantern](/media/docs/first-structure-compare-after.webp)
:::

Ruined Ember Shrine before and after a 90-degree rotation and soul-lantern swap.

## 7. Scale structure spacing from config {#spacing}

Call `WorldWrite.set_structure_spacing(set_hash, factor)` from `on_init` or `on_config_reload` (requires `.WorldWrite`) to scale `worldgen/structure_set` placements before a world loads. Pass `0u64` to scale every structure set, or `std.hash.xxh64("ns:path", 0u64)` for one set (specific sets override `0u64`, so `1.0f32` exempts a set from a global multiplier). Pass `0.0f32` or a negative finite value to remove your mod slot's rule.

- `minecraft:random_spread` scales `spacing` and `separation` with `1 <= spacing <= 4096` and `0 <= separation < spacing` (for example, `minecraft:villages` at `2.0f32` goes from `34` / `8` to `68` / `16`).
- `minecraft:concentric_rings` scales `distance` within `0..=1023` and leaves `spread` and `count` unchanged.
- `minecraft:dimension_origin` and other placement types stay untouched by spacing and salt.
- `WorldWrite.set_structure_enabled(set_hash, false)` turns a structure set off by replacing `structures` with `[]` (so `/locate` immediately reports none while keeping `exclusion_zone` references bound). Pass `0u64` to disable all sets, then `set_structure_enabled(set_hash, true)` to exempt specific sets; without an active `0u64` disable rule, `true` removes your slot's rule.
- `WorldWrite.set_structure_entry_enabled(structure_hash, false)` removes one structure (such as `minecraft:fortress` without `minecraft:bastion_remnant`) from every structure set's `structures` list while keeping remaining entries' order and weights (`0u64` is rejected; `true` clears your slot's disable rule; inline-object entries stay untouched; an emptied set decodes as `[]`).
- `WorldWrite.set_structure_exclusions(dim, areas)` atomically replaces your slot's list of half-open XZ rectangles (`[x0..x1) x [z0..z1)`, up to `256` per slot and dimension, `4096` total; `structure_hash = 0` for all structures) before `ChunkGenerator.createStructures` first runs for `dim`, skipping any new `StructureStart` whose inclusive `BoundingBox` intersects a matching rectangle while keeping saved starts and `/locate` consistent.
- `WorldWrite.set_structure_salt(set_hash, salt)` overrides `placement.salt` (`0..=i32.MAX`) for one specific set (`0u64` is rejected) on `random_spread` and `concentric_rings`. Pass any negative `salt` to remove your slot's override.
- Because `worldgen/structure_set` belongs to `WORLD_REGISTRIES`, changes apply when creating or opening a world (not on `/reload`). Rules persist across singleplayer world loads and clear automatically on slot disable, quarantine, unload, pack swap, or shutdown.
