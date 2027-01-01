---
title: Your first block
description: Add a glowing Ember Pedestal with its texture, model, blockstate, and localization, fuse it into pack.clot, and compare day vs. night glow headlessly.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Add the **Ember Pedestal** (`ember:pedestal`). It emits warm light (`light_level: 12`), needs a pickaxe, and creates zero ticking Java `BlockEntity` objects. Then place it headlessly and check its glow at midnight.

## 1. Where every file lives {#files}

Marrow uses standard Minecraft asset folder paths under `assets/<namespace>/`. Put your Blood definition alongside the texture, model, blockstate, and English language file:

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets]`)
  - `package.blood` Depends on `marrow` and `content`
  - `lib.blood` Registers `content.BlockDef` and builds the pack
  - `assets/ember/` Packed directly into `SECT_ASSET_VFS`
    - `textures/block/pedestal.png` 16×16 pixel-art block texture
    - `models/block/pedestal.json` Cube model pointing at the texture
    - `items/pedestal.json` Optional on 26.x; synthesized from `models/block/pedestal.json` for registered items when omitted
    - `blockstates/pedestal.json` Maps default state to the model
    - `lang/en_us.json` Display name (`Ember Pedestal`)
:::

## 2. Define the Ember Pedestal in Blood {#define}

Pass a `content.BlockDef` to `ContentPackBuilder.add_block`. Leave `id_hash`, `name_off`, and `name_len` as `0`. The builder fills and sorts them when you call `.finish()`. `BLK_TICKLESS` gives zero per-tick overhead.

```blood title=ember/lib.blood
namespace ember

/// Light emitted by the Ember Pedestal (0..15).
pub const PEDESTAL_LIGHT: u8 = 12u8

/// Builds the 48-byte `BlockDef` for `ember:pedestal`.
pub fn pedestal_def() -> content.BlockDef {
    content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 3.5f32
        blast_res: 8.0f32
        light_level: PEDESTAL_LIGHT
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_SOLID
        flags: content.BLK_REQUIRES_TOOL | content.BLK_OPAQUE | content.BLK_TICKLESS
        state_bits: content.STATE_LIT
        model_id: 1u32
        loot_table_id: 1u32
        map_color: 0xFFDC1F3Au32
    }
}

/// Registers `ember:pedestal` into a fused content table.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    content.ContentPackBuilder.add_block(mut pack, "ember", "pedestal", pedestal_def())
}
```

On Minecraft `26.4.1`, the `OCEAN_FLOOR`, `MOTION_BLOCKING`, and `MOTION_BLOCKING_NO_LEAVES` heightmaps check block tags (`#minecraft:blocks_motion_in_heightmap` and `#minecraft:blocks_motion_in_heightmap_no_leaves`), not just `BLK_OPAQUE` or collision shape. To make a plain solid block count for all three (including `WorldRead.heightmap_y` and `/execute positioned over`), add it to `data/minecraft/tags/block/blocks_motion_no_leaves.json` (both heightmap tags include it transitively; `marrow check` emits a non-fatal `missing_motion_heightmap_tag` warning when plain opaque full-cube blocks omit it):

```json
{
  "replace": false,
  "values": ["ember:pedestal"]
}
```

Existing saved chunks keep their old heightmap values after you add the tag until a real block update rescans that column (reapplying the identical block state does not rescan it).

Blocks default to `content.BlockSound.Stone` (`0`, matching vanilla `BlockSoundSets.STONE`). To pick any vanilla `26.4.1` `BlockSoundSets` preset (such as `.Wood`, `.Glass`, `.Wool`, `.Metal`, or `.CherryWood`) without changing `BlockDef`, register with `add_block_with_sound`, call `set_block_sound` after adding the block, or chain `.sound(...)` with `add_block_spec`:

```blood
pack.add_block_with_sound("ember", "crate", crate_def(), .Wood)
pack.add_block_spec("ember", "oak_slab", slab_def().with_base(.Slab).sound(.Wood))
// Or update a block already added with add_block / add_block_with_shape:
let _ = pack.set_block_sound("ember", "pedestal", .Deepslate)
```

To give a `Door`, `Trapdoor`, `FenceGate`, `Button`, or `PressurePlate` its own open and close (or click-on and click-off) sounds without changing its break/step/place `BlockSound`, call `set_block_open_sounds` after adding the block (stored in the optional `MEXT`/`MBSO` v1 sub-table, up to `8192` blocks per pack). Pass vanilla `minecraft:*` sound event IDs or custom sound events registered with `add_sound`, and pass `""` for either slot to keep that slot's default sound. Every other `BlockSetType` and `WoodType` field (including `canOpenByHand`, arrow activation, button press duration, and pressure plate sensitivity) stays unchanged, and blocks without a call keep the shared vanilla type. It returns `false` when the block has not been added, both IDs are empty, a non-empty ID is not a strict lowercase `ns:path` identifier (up to `256` bytes), or the table is full; an unregistered sound ID logs an `MBSO_SOUND` warning and keeps the default sound:

```blood
let _ = pack.set_block_open_sounds(
    "ember", "paper_door",
    "ember:block.paper_door.open",
    "ember:block.paper_door.close",
)
// Override only the open sound and keep the default close sound:
let _ = pack.set_block_open_sounds("ember", "stone_door", "minecraft:block.wooden_door.open", "")
```

To make middle-click pick block (`getCloneItemStack`) and `WorldRead.block_meta(state_id).clone_item_hash` depend on one block-state property (for example a hanging pot returning the planted flower, with no mod code running on pick), call `set_block_clone_items` after adding the block (stored sparsely in the optional `MEXT`/`MBCI` v1 sub-table, up to `256` entries per block and `8192` non-empty entries per pack). Index `i` maps to `value - min` for integer properties, `0 = false` / `1 = true` for boolean properties, and declared order for enum properties. Pass `""` to fall back to `BlockExtras.clone_item_hash` or the block's default item (indices past the list also fall back; `"minecraft:air"` is rejected). Item IDs resolve lazily from `BuiltInRegistries.ITEM`, so vanilla and mod items work in any registration order; an unknown property (`MBCI_PROP`), out-of-range index (`MBCI_INDEX`), or missing item (`MBCI_ITEM`) warns once and falls back. Works on plain `MarrowBlock` (after per-position imitate and dynamic-shape overrides) and every `BlockBase`:

```blood
assert pack.set_block_clone_items(
    "ember", "hanging_pot", "flower",
    ["", "minecraft:rose_bush", "minecraft:peony"],
)
```

When an item and a block share an ID without being each other's form (for example a harvested `ember:rye` item and the `ember:rye` crop block, planted by `ember:rye_seeds`), call `pack.set_item_no_block("ember", "rye")` or set `MITX_FLAG_NO_BLOCK` in `ItemExtras.flags`. Both boot-time registration and the append path skip implicit same-ID pairing, so the item stays a standalone item, does not place the block, and does not overwrite `Item.BY_BLOCK`. `VirtualPackV2` and `marrow check` also treat it as a standalone item (synthesizing `models/item/<path>.json` from `textures/item/<path>.png` instead of falling back to `models/block/<path>.json`, and keeping it out of synthesized `BlockBase` item tags). Point the seed item at the crop with `ItemExtras.block_id`, and set `BlockExtras.clone_item_hash` for middle-click pick block. Combining `MITX_FLAG_NO_BLOCK` with a non-empty `ItemExtras.block_id`, a non-zero `ItemDef.block_id`, or `ITEM_BLOCK_ITEM` fails closed.

To change the emitted light level (`0..=15`) of a vanilla block without adding a new block, call `set_vanilla_block_light` with a lowercase `minecraft:<path>` ID (stored in the optional `MEXT`/`MVBL` v1 sub-table, up to `1024` distinct blocks per pack). For per-state light levels or player-configurable levels, call `set_vanilla_block_light_ex(id, state_filter, level, cfg_key)` (`MEXT`/`MVBL` v2, `40` B/record, emitted only when a filter, config key, or multiple entries per block are used; up to `64` entries per block and `8192` total):

- **State filter:** Pass `""` for every state, or `1..=32` comma-separated lowercase `key=value` pairs (`[a-z0-9_]+`, no brackets, whitespace, or duplicate keys, up to `256` bytes), such as `"age=1"` or `"facing=north,lit=true"`. Entries stay in registration order and a later matching entry wins; unmatched states keep their vanilla light, and unknown properties or values warn once and match zero states.
- **Config key:** Pass `""` for a fixed `level`, a bare key like `"crop_light_grown"`, or a key prefixed with your mod `id` (required for sectioned `.bcfg` keys like `"ember.light.crop_grown"`). `marrow export-content`, `marrow pack`, and `marrow fuse` scope bare keys and declared extra `namespaces` prefixes to `<mod_id>.` and reject unowned, reserved, host-only, `__*`, `ui.vanilla_*`, `marrow.*`, `clot_path*`, shared ephemeral `jei.*`, and secret-like keys. The host reads the integer from `config/<mod_id>.bcfg` before world load (and on `/marrow config reload`), clamps it to `0..=15`, and uses `level` when missing or non-integer (warning once on malformed values).
- **Merging and server sync:** Two plain unfiltered, unconfigured entries across packs keep the higher value; when either side uses `MVBL` v2 features, entries append and the later matching entry wins. Both `marrow fuse` and `marrow doctor` report cross-pack overlaps. Servers sync `MVBL` content with `MCNT` and config values over `marrow:cfg_sync` (`MCS1`), so do not list `cfg_key` in `client_config` (and keep it allowed if you use an explicit `config/marrow-server-sync.bcfg`). Remote vanilla servers stay untouched, and original or local per-state light levels are restored on pack swap, disconnect, or unload.

```blood
let _ = pack.set_vanilla_block_light("minecraft:torchflower", 10)
let _ = pack.set_vanilla_block_light_ex("minecraft:torchflower_crop", "age=0", 3u8, "crop_light_young")
let _ = pack.set_vanilla_block_light_ex("minecraft:torchflower_crop", "age=1", 7u8, "crop_light_grown")
```

To make a block keep sky and block light out like tinted glass, set `content.MBLX_HI_BLOCKS_LIGHT` in `BlockExtras.flags_hi` (or call `pack.set_block_light_dampen_full(ns, path, true)`). For partial dampening (`0..=15`, such as leaves or ice), call `pack.set_block_light_dampening` or `ex.set_light_dampening`. Both work on plain blocks and every `BlockBase` (doors, trapdoors, panes, slabs, stairs, fences, walls, signs, skulls, flower pots, falling blocks, chests, shulker boxes, plants, and torches), and are applied before `BlockState.initCache()` runs. `MBLX_HI_BLOCKS_LIGHT` sets `getLightDampening` to `15` and `propagatesSkylightDown` to `false`. Any explicit dampening above `0` also sets `propagatesSkylightDown` to `false`; values above `15` return `false` without changing the block. Calling `set_block_extras` after `set_block_light_dampening` replaces the block's `BlockExtras`, so set it on `ex` or call `set_block_light_dampening` afterward. `MBLX_PROPAGATES_SKYLIGHT` and `MBLX_LIGHT_DAMPEN_WHEN_ACTIVE` also apply across all `BlockBase` subclasses, with `MBLX_HI_BLOCKS_LIGHT` and `MBX2_LIGHT_DAMPEN_FULL` taking priority:

```blood
let ex = content.block_extras_default()
ex.flags_hi = content.MBLX_HI_BLOCKS_LIGHT
assert pack.set_block_extras("ember", "tinted_glass_door", ex)

// Or pick an explicit 0..=15 dampening level (for example 1 for leaves or ice):
assert pack.set_block_light_dampening("ember", "frosted_trapdoor", 1u8)
```

To choose the note block instrument for a plain block or any `BlockBase`, call `pack.set_block_instrument(ns, path, instrument)` (or `ex.set_instrument(instrument)` on `BlockExtras`) with one of the 27 `content.NOTE_INSTRUMENT_*` constants (`0..=26`, stored in `MBLX` `flags_hi` bits `9..=14`). Tunable below-note-block instruments are `HARP`, `BASEDRUM`, `SNARE`, `HAT`, `BASS`, `FLUTE`, `BELL`, `GUITAR`, `CHIME`, `XYLOPHONE`, `IRON_XYLOPHONE`, `COW_BELL`, `DIDGERIDOO`, `BIT`, `BANJO`, `PLING`, `TRUMPET`, `TRUMPET_EXPOSED`, `TRUMPET_OXIDIZED`, and `TRUMPET_WEATHERED`. Above-note-block head instruments are `ZOMBIE`, `SKELETON`, `CREEPER`, `DRAGON`, `WITHER_SKELETON`, `PIGLIN`, and `CUSTOM_HEAD`. `MBLX_INSTRUMENT_BASS` stays as a short form; an explicit `set_block_instrument` call takes priority (including `NOTE_INSTRUMENT_HARP`), preserves prior staged `BlockExtras`, and returns `false` for unknown blocks or values above `NOTE_INSTRUMENT_MAX` (`26`). Calling `set_block_extras` afterward replaces it:

```blood
assert pack.set_block_instrument("ember", "pedestal", content.NOTE_INSTRUMENT_BASEDRUM)
assert pack.set_block_instrument("ember", "tinted_glass_door", content.NOTE_INSTRUMENT_HAT)
```

To let a custom-height door block (such as a 1-block short door or 3-block tall door that does not use `BlockBase.Door`) count as a door for mob pathfinding, give it a boolean `open` state property and call `pack.set_block_path_door(ns, path, kind)` (or `ex.set_path_door(kind)` on `BlockExtras`) with `content.PATH_DOOR_WOOD` (`1`), `content.PATH_DOOR_IRON` (`2`), or `content.PATH_DOOR_NONE` (`0`), stored in `MBLX` `flags_hi` bits `15..=16` (value `3` is rejected). `WalkNodeEvaluator.getPathTypeFromState` returns `DOOR_OPEN` when `open == true`, else `DOOR_WOOD_CLOSED` or `DOOR_IRON_CLOSED` (with a single-volatile-read, zero-allocation fast path when no `path_door` block is registered). For `PATH_DOOR_WOOD`, `DoorInteractGoal` and villager `InteractWithDoor` emit `.BlockEvent` with `BEV_MOB_DOOR` (`15`, `BEV_FLAG_OPEN` / `block_event_is_open(ev)` set when opening, `aux` `1` for open or `0` for close, `entity_id` = acting mob) so your mod can toggle every part of a multi-block door. If the block lacks a boolean `open` property, the host logs `PATH_DOOR_MISSING_OPEN` once and skips it:

```blood
assert pack.set_block_path_door("ember", "tall_oak_door", content.PATH_DOOR_WOOD)
assert pack.set_block_path_door("ember", "tall_iron_door", content.PATH_DOOR_IRON)
```

To emit ambient client `animateTick` particles at a fixed point or inside a box (in `1/16`-block units, `-16.0..=32.0`, rotated from `NORTH` with `FACING` or `HORIZONTAL_FACING`), pass a `content.BlockAnimParticleBox` to `set_block_anim_particle_box` and append extra bindings (up to `16` per block, `MEXT`/`MBAP` v3) with `add_block_anim_particle_box`. Use the `*_if` variants to gate individual bindings on a boolean config key:

```blood
let tip = content.BlockAnimParticleBox.point(8.0f32, 11.2f32, 8.0f32)
pack.set_block_anim_particle_box("ember", "torch", "minecraft:smoke", 1.0f32, 0u32, tip)
pack.add_block_anim_particle_box("ember", "torch", "minecraft:flame", 1.0f32, 0u32, tip)
```

To emit a binding only in matching block states (`MEXT`/`MBAP` v4, `64` B, emitted only when a non-empty `state_filter` is present), call `set_block_anim_particle_ex` or `add_block_anim_particle_ex` with `(ns, path, particle_id, chance, flags, bounds, state_filter, cfg_key)`. `state_filter` reuses the `set_vanilla_block_light_ex` syntax (`""` for all states, or `1..=32` comma-separated lowercase `key=value` pairs, `<= 256` bytes, no duplicate keys, whitespace, or brackets; unknown properties or values warn once and match 0 states), and `cfg_key` is `""` when ungated. Because `bounds` already rotates with `FACING` or `HORIZONTAL_FACING`, a lit stove needs only one `"lit=true"` entry. To set a particle color and scale (for example red `minecraft:dust` or tinted `minecraft:entity_effect`, `MEXT`/`MBAP` v5, `72` B, emitted only when a tinted binding is present), call `add_block_anim_particle_tinted(ns, path, particle_id, color_rgba, scale, chance, flags, bounds, state_filter, cfg_key) -> bool` with packed `0xRRGGBBAA` and finite `scale` in `0.01..=4.0`. `marrow check` warns when `minecraft:dust` is bound without an explicit color.

For animated chests, barrels, and shulker boxes, pass `content.BlockBase.chest()` (single-only, 27 slots), `content.BlockBase.double_chest()` (or `.Chest { double: true }`, joining only with adjacent blocks of the exact same `Block` and `facing`), `content.BlockBase.barrel()` (6-way `facing` and `open`, 27 slots), or `content.BlockBase.shulker_box()` (6-way `facing`, non-nestable item) to `.with_base(...)` with `state_bits: 0u16`. For custom storage sizes (any multiple of `9` in `9..=252`), pass `BlockBase.chest_with_slots(slots)`, `BlockBase.double_chest_with_slots(slots)` (or `.SizedChest { double, slots }`, holding `2 * slots` up to `504` when joined), or `BlockBase.barrel_with_slots(slots)` (or `.Barrel { slots }`). For custom shulker-box sizes (`1..=6` rows, `9..=54` slots), pass `BlockBase.shulker_box_rows(rows)` (or `.SizedShulkerBox { rows }`); `3` rows encodes identically to `BlockBase.shulker_box()` and keeps vanilla's `ShulkerBoxBlockEntity` and `ShulkerBoxMenu`, while `1`, `2`, `4`, `5`, and `6` rows use `marrow:shulker_box` and open vanilla-client-compatible `GENERIC_9x<rows>` with `ShulkerBoxSlot` and hopper anti-nesting checks (preserving `minecraft:container` across all slots, including smithing-table upgrades from smaller boxes). Default 27-slot chests and barrels keep vanilla's `ChestBlockEntity` and `BarrelBlockEntity`; other sizes use Marrow's `marrow:chest` and `marrow:barrel` block entities built on `RandomizableContainerBlockEntity`, so saving, `/data`, drops, custom names, locks, loot tables, hoppers, comparators, `DataComponents.CONTAINER`, and piglins work like vanilla (both join `#minecraft:guarded_by_piglins`). Up to 54 total slots open vanilla `ChestMenu` (`GENERIC_9x1` through `GENERIC_9x6`), which vanilla clients also open. Above 54 slots open Marrow's scrollable 9x6 container screen with mouse-wheel and draggable scrollbar support; vanilla clients without Marrow receive a red overlay message instead of opening. Chests and shulker boxes reuse vanilla's `ChestRenderer` and `ShulkerBoxRenderer` and auto-synthesize their blockstate, particle-only block model, and 3D `minecraft:special` item definition; place textures at `assets/<ns>/textures/entity/chest/<path>.png` (plus `<path>_left.png` and `<path>_right.png` when `double` is `true`) or `assets/<ns>/textures/entity/shulker/<path>.png`, plus an optional `assets/<ns>/textures/block/<path>.png` for break particles. Barrels auto-synthesize a 12-variant `facing`/`open` blockstate, `cube_bottom_top` closed and `_open` models, and `items/<path>.json` from optional `<path>_side.png`, `<path>_bottom.png`, `<path>_top.png`, and `<path>_top_open.png` textures under `assets/<ns>/textures/block/` (falling back to `<path>.png`). Toggle chest and shulker lids from the server with `marrow.WorldWrite.block_lid_set(dim, x, y, z, open)`.

For disguised blocks such as elevators, facades, and covers, call `marrow.WorldWrite.set_block_imitate(dim, x, y, z, state_id, max_destroy_progress, flags)` on a `MarrowBlock` (paired with `marrow.Gpu.set_block_mimic` for visuals). Pass `IMITATE_LIGHT` to emit `state_id`'s block light level (`0..=15`) per position without adding a 16-value blockstate property, and `IMITATE_FRICTION` to take `state_id`'s friction, speed factor, and jump factor. Both flags sync to remote clients, ignore self-imitation, and clear when the block is removed; changing or clearing `IMITATE_LIGHT` triggers a light-engine `checkBlock` on both sides. For multipart blocks, covers, and microblocks that combine several materials and custom faces inside one block space, call `marrow.Gpu.set_block_quads(dim, x, y, z, quads, flags)` to bake up to `256` textured quads per position directly into the chunk section mesh (with material atlas sprites, `SOLID`/`CUTOUT`/`TRANSLUCENT` layers, AO, biome tinting, and synchronous `BLOCK_QUADS_*` status codes for retryable rejections).

To let chosen entities walk through a block type (such as `minecraft:oak_leaves` or a Marrow mod block), register a rule list with `marrow.WorldWrite.set_collision_policy(policy_id, flags, rules)` and bind it with `marrow.WorldWrite.set_block_type_collision_policy(block_hash, policy_id)`. It accepts Marrow blocks and non-air vanilla `minecraft:*` blocks (rejecting `0`, unknown hashes, `minecraft:air`, `minecraft:cave_air`, and `minecraft:void_air`), syncs to remote clients, and skips suffocation and the client in-block view overlay for entities the policy lets pass. Use `COLL_MATCH_VEHICLE` to match a mount or vehicle with a controlling passenger (`entity.getControllingPassenger() != null`), and `COLL_MATCH_CONTROLLING_RIDER` to match the entity steering it (`entity.getControlledVehicle() != null`, including third-person camera `ClipContext.Block.VISUAL` checks).

For plants backed by vanilla block classes (with `state_bits: 0u16`), pass one of these `content.BlockBase` helpers to `.with_base(...)` so farmer villagers, bees, bone meal, and vanilla `instanceof` checks work automatically:

- `BlockBase.crop(seed, max_age)` (`CropBlock`, `max_age` in `1..=7`, `seed` item ID): moisture and light growth, bone meal, farmland trampling, and bee pollination. Joins `#minecraft:crops`, `#minecraft:maintains_farmland`, and `#minecraft:washed_away_by_fluids`.
- `BlockBase.berry_bush(fruit)` (`SweetBerryBushBlock`, `age` `0..=3`, `fruit` item ID): right-click picking (1 to 2 at age 2, 2 to 3 at age 3), slowing, movement damage, and fox/bee immunity. Joins `#minecraft:bee_growables`, `#minecraft:fall_damage_resetting`, and `#minecraft:washed_away_by_fluids`.
- `BlockBase.vine()` (`VineBlock`): five attachable faces, hanging below the same vine, and spreading under the `spread_vines` game rule. Joins `#minecraft:climbable`, `#minecraft:replaceable`, `#minecraft:replaceable_by_trees`, `#minecraft:sword_efficient`, and `#minecraft:washed_away_by_fluids`.
- `BlockBase.growing_plant(body, up, in_water)` and `BlockBase.growing_plant_body(head, up, in_water)` (`GrowingPlantHeadBlock` and `GrowingPlantBodyBlock`): paired kelp, twisting-vine, and weeping-vine blocks with matching `up` and `in_water` flags, resolved lazily in either registration order. Set `in_water: true` for underwater kelp (`LiquidBlockContainer`, source water fluid state, placed only in full water). Dry variants join `#minecraft:climbable`; both join `#minecraft:washed_away_by_fluids`.
- `BlockBase.double_plant()` (`DoublePlantBlock`, `half=lower|upper`): both halves place and break together with one drop, and the paired block item uses a double-high block item automatically. Joins `#minecraft:replaceable_by_trees` and `#minecraft:washed_away_by_fluids`.
- `BlockBase.leaves()` (`LeavesBlock`, `distance` `1..=7`, `persistent`, `waterlogged`): log-distance decay, light dampening `1`, and ocelot/parrot-only spawning (unless `MBLX_NO_MOB_SPAWN` is set). Joins `#minecraft:leaves` (block and item).

Use `BlockExtras` with `SUPPORT_TAG_BELOW` (or `SUPPORT_TAG_ABOVE` for downward `GrowingPlant`) and `support_tag` to change the allowed ground or anchor block on `Crop`, `BerryBush`, `DoublePlant`, and `GrowingPlant` (a `GrowingPlantBody` inherits its head's `support_tag` when it sets none). Call `.without_default_tags()` to opt out of synthesized `minecraft:*` tags, and `pack.set_block_tint(...)` when you want biome foliage or grass tinting on leaves, vines, or tall plants.

For directional slabs (such as log or glazed terracotta slabs), `BlockBase.Slab` accepts `STATE_AXIS` (adds `axis=x|y|z`, default `y`) or `STATE_FACING` (adds horizontal `facing=north|south|west|east`, default `north`) in `BlockDef.state_bits`. The two bits are mutually exclusive; combining them, passing any other `state_bits`, or attaching linked custom state properties fails closed, and all other `BlockBase` kinds still require `state_bits: 0u16`. Placing the first half uses the same rule as a plain Marrow block (clicked face axis, or nearest looking direction when `BLK_AXIS_FROM_LOOK` is set, for `STATE_AXIS`; opposite horizontal look direction for `STATE_FACING`). Adding the second half preserves the first half's `axis` or `facing` and clears `waterlogged`, and `rotate` / `mirror` turn it for structures. `BlockBaseAssets` synthesizes default `axis` (9-variant, keeping half-slab models horizontal) and `facing` (12-variant) blockstates when the mod does not supply its own, and `marrow check` validates the extra property in blockstate files. Slabs with `state_bits: 0u16` are unchanged.

For rails (with `state_bits: 0u16` and `render_layer: .Cutout`), pass `BlockBase.rail()` (`.Plain`, curving `RailBlock`), `BlockBase.powered_rail()` (`.Powered`, accelerating/braking `PoweredRailBlock`), `BlockBase.activator_rail()` (`.Activator`, cart-triggering `PoweredRailBlock`), or `BlockBase.detector_rail()` (`.Detector`, `DetectorRailBlock`), or `BlockBase.Rail { kind }` directly. The host adds the block (and its item, when present) to `#minecraft:rails` (which vanilla `#minecraft:mineable/pickaxe` already includes), forces `noCollision()`, and synthesizes the vanilla blockstate, flat/curved/raised block models, and flat `item/generated` item model from `assets/<ns>/textures/block/<path>.png` (plus optional `<path>_corner.png` for `.Plain` and `<path>_on.png` for the other three kinds; mod-supplied files always win). Both `OldMinecartBehavior` and `NewMinecartBehavior` (and `AbstractMinecart.getRedstoneDirection`) recognize custom `.Powered` and `.Activator` rails; use `WorldWrite.set_minecart_max_speed` to adjust cart top speed.

For standing and wall torches (with `state_bits: 0u16`), pair `BlockBase.torch()` (or `BlockBase.torch_with(particle, waterloggable)` / `BlockBase.waterloggable_torch(particle)`) with `BlockBase.wall_torch(of)` (or `BlockBase.wall_torch_with(of, waterloggable)` / `BlockBase.waterloggable_wall_torch(of)`):

- **Placement and pairing:** `Torch` (`TorchBlock`) uses vanilla center support so it stands on fences, walls, and full faces. `WallTorch` (`WallTorchBlock`, `facing=north|south|east|west`) checks a sturdy face behind it, pops when the wall is removed, inherits its standing torch's particle, loot table (unless `MBLX_NO_LOOT_TABLE` is set), and description ID (unless `BlockExtras.desc_key` is set), and pairs the standing torch's item as `StandingAndWallBlockItem` automatically. Both blocks must agree on `waterloggable`.
- **Particles:** Pass any vanilla or mod-registered `SimpleParticleType` ID (such as `"minecraft:flame"`, `"minecraft:soul_fire_flame"`, `"minecraft:copper_fire_flame"`, or `"mymod:aqua_flame"`), resolved lazily after registration. Pass `""` to spawn neither flame nor smoke. Missing or non-simple particle types warn once and emit nothing.
- **Waterlogging and tags:** Set `waterloggable: true` to implement `SimpleWaterloggedBlock` with the `waterlogged` property (default `false`); while waterlogged, smoke is suppressed and `particle` still spawns. Standing torches join `#minecraft:wall_post_override`. Only non-waterloggable torches join `#minecraft:washed_away_by_fluids`.



To declare what an axe, shovel, or hoe turns one of your blocks into (for example stripping a log, flattening a path, or tilling soil), call `set_tool_change` after adding the source block (stored in the optional `MEXT`/`MBTC` v1 sub-table, up to `4096` entries per pack, last-write-wins per `(block, tool)`). Pass `content.TOOL_CHANGE_AXE` (`0`), `content.TOOL_CHANGE_SHOVEL` (`1`), or `content.TOOL_CHANGE_HOE` (`2`). It runs through Minecraft `26.4.1`'s `BlockTransformer` (`BlockTransformers.AXE`, `SHOVEL`, `HOE`), so vanilla's sound (`AXE_STRIP`, `SHOVEL_FLATTEN`, `HOE_TILL`), `GameEvent.BLOCK_CHANGE`, 1-point tool wear, off-hand shield blocking check, `Direction.DOWN` exclusion and air-above check (for shovel and hoe), dispensers, and other mods' tools carrying `minecraft:block_transformer` all work automatically. Every shared block-state property (such as `axis`, `facing`, or `waterlogged`) is preserved via `Block.withPropertiesOf`, and `.BlockInteract` still runs first and can cancel it. Self-loops (`from == target`) are rejected so players do not waste durability; `target` must be in your own `TBL_BLOCK`, a `minecraft:*` block ID (unknown vanilla IDs warn once with `MBTC_BLOCK` and are skipped at runtime), or a declared `deps`/`optional_deps` namespace:

```blood
assert pack.set_tool_change(
    "soulblight", "soulblight_stem",
    content.TOOL_CHANGE_AXE,
    "soulblight:stripped_soulblight_stem",
)
```


To give a `Fence`, `Wall`, or `Pane` base custom post and rail dimensions while keeping vanilla neighbor connections, waterlogging, leads, and collision policies, call `set_fence_shape` after setting its base (packed into the existing `MBLB` v1 record, no new `MEXT` tag or schema change; blocks without a call stay byte-identical). Dimensions are in pixels (`1/16` block), and `0` keeps vanilla's default for that base kind (fence: `4/16/4/16/24`, wall: `8/16/6/14/24` with `rail_height` for `LOW` sides and `post_height` for `TALL` sides, pane: `2/16/2/16/16`). Allowed ranges are `0..=16` for widths, `0..=24` for outline heights, and `0..=32` for `collision_height`. `Slab` keeps vanilla's `bottom`/`top`/`double` half-block shapes and is rejected by `set_fence_shape`:

```blood
assert pack.set_fence_shape("gardens", "whistlecane_fence", content.FenceShape {
    post_width: 3u8, post_height: 16u8, rail_width: 2u8, rail_height: 15u8, collision_height: 24u8,
})
```


When a block links custom `MBSP` state properties that do not change its `MSH2` geometry (for example 8 snow-layer depths on a 32-state wall), call `set_block_shape_props` after `add_block_with_state_props` or `set_block_state_props` to list only the property hashes the shape depends on. Unlisted linked properties are tagged with `MBSP_LINK_SHAPE_IGNORED` (`1 << 31`) in the existing `MBSP` index pool (no new `MEXT` tag; blocks without a call stay byte-identical) and masked to `0` before `MSH2` lookup with zero allocation. Every property keeps its original bit shift, so register `MSH2` shapes with ignored properties at index `0`; built-in `state_bits` (except `STATE_WATERLOGGED`) stay included, and `stateMeta` remains unmasked. `finish_checked` also returns `ContentError.ShapeTableOverflow { count }` immediately if a pack's `MSH2` table exceeds `16,384` entries:

```blood
assert pack.set_block_shape_props("snow", "snowy_wall", [
    content.id_hash("snow", "north"),
    content.id_hash("snow", "east"),
    content.id_hash("snow", "south"),
    content.id_hash("snow", "west"),
    content.id_hash("snow", "up"),
])
```

### Automatic block states, models, and `set_block_model` {#auto-models}

On Minecraft `26.4.1`, the host fills in simple client JSON files that your mod does not ship (explicit files in `assets/<ns>/` always win, and `marrow check` follows the same rules):

- **Plain cube block:** A registered block (with no `BlockBase`) that has `assets/<ns>/textures/block/<path>.png` and no `models/block/<path>.json` (and no `set_block_model` entry) gets `{"parent":"minecraft:block/cube_all","textures":{"all":"<ns>:block/<path>"}}`.
- **Single-variant block state:** A registered block (with no `BlockBase`) with no `blockstates/<path>.json` gets `{"variants":{"":{"model":"<ns>:block/<path>"}}}` whenever `models/block/<path>.json` exists or was synthesized (the `""` variant matches every state of the block in `26.4.1`).
- **Flat item:** A registered item with `assets/<ns>/textures/item/<path>.png` and no `models/item/<path>.json` (and not a block-item that already gets `models/block/<path>.json` or a `BlockBase`) gets `{"parent":"minecraft:item/generated","textures":{"layer0":"<ns>:item/<path>"}}`, and then `items/<path>.json` is synthesized as usual.
- **Self-drop loot table (opt-in):** Add `content.BLK_DROPS_SELF` to `BlockDef.flags` to have the host synthesize a real `26.4.1` `data/<ns>/loot_table/blocks/<path>.json` whenever a matching `<ns>:<path>` item is registered and no mounted mod ships that file (so `.LootModify`, `roll_loot_table`, and higher-priority data packs all see and can override it). Plain blocks drop 1 item with `minecraft:survives_explosion`, `BlockBase.Slab` drops 2 when `type=double` with `minecraft:explosion_decay`, and `BlockBase.Door` drops on `half=lower`. It is opt-in so existing blocks that drop nothing (such as glass or spawners) or spawn custom-NBT drops in `.BlockBreak` never change behavior or dupe. Blocks with `BLK_AIR`, `MBLX_NO_LOOT_TABLE`, or no matching item are skipped (`marrow check` warns on a missing item).
- **Client-side use consumption (opt-in):** Add `content.BLK_CONSUME_USE_CLIENT` to `BlockDef.flags` on interactive blocks (such as drawers, machines, and terminals) whose `.BlockInteract` handler consumes right-clicks. Because `.BlockInteract` runs on the server, unflagged blocks return `PASS` on the client so decorative blocks still predict adjacent block placement normally. With `BLK_CONSUME_USE_CLIENT`, client-side `useItemOn` and `useWithoutItem` consume the click (`InteractionResult.SUCCESS` on plain `MarrowBlock`, matching vanilla `ChestBlock`), so `MultiPlayerGameMode` still sends `ServerboundUseItemOnPacket` without predicting a ghost `BlockItem` placement or falling through to the offhand. Sneak-right-clicking with an item still places blocks against it, and server-side `.BlockInteract` handling is unchanged.

For families of blocks that share a template model (such as tiered or compressed blocks), call `set_block_model` after adding the block (stored in the optional `MEXT`/`MBMD` v1 sub-table, up to `32768` blocks per pack and `16` unique `[a-z0-9_.-]{1,64}` texture keys per block; values are strict lowercase `ns:path` IDs or `#ref` variable names; calling it again for the same block replaces the prior entry, and an explicit `models/block/<path>.json` always wins):

```blood
assert pack.set_block_model(
    "compressed", "stone_3",
    "compressed:block/tier_3",
    [("all", "minecraft:block/stone")],
)
```

When a block has constant tints from `set_block_tint` or `set_block_tint_layer` (`BLOCK_TINT_CONSTANT`) and the mod ships no `assets/<ns>/items/<path>.json`, the synthesized `items/<path>.json` automatically includes the matching `tints` array of `{"type":"minecraft:constant","value":...}` entries (opaque signed 32-bit ARGB, matching vanilla `26.4.1`, with `-1` filling any unset gap layer below the highest constant layer). For standalone items (or to override a generated item model), call `set_item_model` or `set_item_model_tinted` after adding the item (stored in `MEXT`/`MIMD` v1, up to `32768` items per pack, `16` unique texture keys, and up to `8` constant tint layers; explicit `models/item/<path>.json` and `items/<path>.json` always win, and the last call wins):

```blood
assert pack.set_item_model_tinted(
    "ember", "ruby",
    "minecraft:item/generated",
    [("layer0", "ember:item/gem")],
    [0xFFCC2222u32],
)
```

When a block's comparator output depends only on one block-state property (such as a cake, composter, or layered cauldron), call `set_block_comparator_prop` after adding the block (stored in `MEXT`/`MBCP` v1, up to `8192` blocks per pack and `256` property values, levels `0..=15` in declared order for `bool`, `int`, `enum`, `axis`, or built-in `half`). `hasAnalogOutputSignal` turns on automatically, `set_block` updates adjacent comparators, and nothing is stored per position so signals survive chunk unloads and world reloads. A non-zero `WorldWrite.comparator_set` (`1..=15`) still wins at that position, and `0` clears the override back to the table:

```blood
assert pack.set_block_comparator_prop(
    "ember", "cake", "bites",
    [14u8, 12u8, 10u8, 8u8, 6u8, 4u8, 2u8],
)
```

For weak and strong redstone power driven by one block-state property (such as a torch, lever, button, or sensor), call `set_block_signal_prop` (one 6-face north-oriented row per value, rotating with 4-way or 6-way `facing`) or `set_block_signal_prop_all` (same level on all 6 faces). Stored in `MEXT`/`MBSP` v1 (up to `8192` blocks per pack, `256` property values, levels `0..=15`), it turns on `isSignalSource` automatically, notifies 2-hop neighbors for strong faces on place, state change, and removal, and survives restarts without per-position state. A live non-zero `WorldWrite.redstone_set_sided` override still wins at that position, and setting all faces to `0` returns to the table:

```blood
assert pack.set_block_signal_prop_all("ember", "lamp", "lit", [0u8, 15u8], [0u8, 0u8])
```

:::details Show manifest, package.blood, model, blockstate & lang JSON
```text title="ember/marrow.blood, package.blood & assets/ember/ JSON files"
// ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Assets]
    hooks: []
    deps: []
}

// ember/package.blood
Package {
    name: "ember"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
    ]
}

// assets/ember/models/block/pedestal.json
{
  "parent": "minecraft:block/cube_all",
  "textures": {
    "all": "ember:block/pedestal"
  }
}

// assets/ember/blockstates/pedestal.json
{
  "variants": {
    "": { "model": "ember:block/pedestal" }
  }
}

// assets/ember/lang/en_us.json
{
  "block.ember.pedestal": "Ember Pedestal"
}
```
:::

## 3. Bundle into pack.clot {#bundle}

Run your tests, then fuse and compile `ember` (or a parent `mods/` folder) into `pack.clot` (the installer already installs the SDK; when building from a Marrow checkout, run `marrow sdk install` once, or pass `--sdk <dir>` / `MARROW_SDK`, and running `marrow sdk install` again is a harmless no-op). `marrow fuse --compile` defaults to `--release`, auto-harvests `MCNT` into slot 10, supports `--assets-from` and `--merge-clot`, packs `assets/` into slot 4 (`SECT_ASSET_VFS`), embeds `MMET` v1 metadata and `BWIN`/`BMAC`/`BLNX` (`BMOD` alias) in slot 5, and writes `marrow.lock` v2 with `blake3_hex`. For `MCNT` definitions, define a top-level `pub fn register_content(mut pack: content.ContentPackBuilder)` or `pub fn register_<mod>_content(mut pack: content.ContentPackBuilder)` (no `pack` dependency needed in `package.blood`). For custom multi-section `.clot` output, `marrow fuse --compile` prefers `pub fn build_<mod>_mcnt_clot() -> Vec<u8>`, `build_<mod>_companion_clot`, `build_content_clot`, or `build_mod_clot` in that order. Slot 10 (`SECT_CONTENT_DEFS`, `MCNT`) supports 16 fixed-stride tables plus trailing `MSH2` multi-box voxel shapes (outline, collision, raycast channels) and the `MBSP` `TBL_STATE_PROP` index pool via `content.ContentPackBuilder`. For community registry builds (`--no-export-content`), `marrow pack` and `marrow export-content` export `register_content` to a canonical data-only `content.mcnt` on your machine so CI validates and merges it without running mod code (see [Sharing and kits](sharing-and-kits.md#data-only-content)).

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json
```

## 4. Place and photograph headlessly {#place}

Start a flat world with `--seed 0x6D6172726F77`, place the pedestal at `0,64,2`, and take two shots from the same angle: noon (`time set 6000`) and midnight (`time set 18000`).

```sh title=Terminal
marrow drive goto 0 64 0
marrow drive look 0 29
marrow drive cmd "/setblock 0 64 2 ember:pedestal"
marrow drive act '{"type":"cmd","text":"/time set 6000"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o pedestal-day.png
marrow drive act '{"type":"cmd","text":"/time set 18000"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o pedestal-night.png
```

:::compare
![Daytime (6000)](/media/docs/first-block-compare-before.webp)

![Midnight (18000)](/media/docs/first-block-compare-after.webp)
:::

Same block, player pose, and seed. Only the time of day changes.
