---
title: Your first mod
description: Scaffold an SDK v3 HUD mod with marrow new, test it in memory with SimHost and @budget, fuse and compile it into pack.clot, and inspect every section.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Scaffold a sharp pixel-native HUD mod, verify its zero-allocation tick path in memory, compile it into `pack.clot` (including out-of-tree via `--sdk` or `MARROW_SDK`), and inspect the packed sections.

## 1. Scaffold with marrow new {#layout}

A Marrow mod needs four files. Run `marrow new coords --ui` anywhere on disk (add `--gpu` for `marrow.Gpu` or `--world` for `marrow.WorldRead` / `marrow.WorldWrite`). Mod IDs must match `[a-z][a-z0-9-]{1,62}` (no underscores, and not a Windows reserved device name); `package.blood` and the Blood `namespace` convert `-` to `_` automatically, and `marrow new`, `marrow check`, `marrow test`, `marrow build`, `marrow fuse --compile`, and `marrow pack` all enforce this rule:

:::files
- `coords/`
  - `marrow.blood` Declares id, Minecraft versions, caps, and hooks
  - `package.blood` Lists dependencies (`caps: []`, `unloaded: ["marrow.blood"]`)
  - `lib.blood` SDK v3 0-arg `needs { marrow.Core, ... }` hooks
  - `tests.blood` In-memory `SimHost` test with `@budget(max_heap_allocs: 0)`
:::

Generate a matching mod icon with `marrow logo --name coords -o coords/assets/coords/icon.png` (run `marrow logo --list-traits --json` to list symbols, palettes, and shapes).

## 2. Inspect lib.blood (SDK v3 hooks) {#code}

SDK v3 hooks take **zero arguments** and declare only the split services they touch inside `needs { ... }`. The compiler provides those services inside a strict lexical `provide { ... }` sandbox derived from `marrow.blood`. Here `on_client_tick` needs only `marrow.Core`, and `on_hud_2d` draws a crisp `radius_px: 0` HUD plate with `marrow.Ui`.

```blood title=coords/lib.blood
namespace coords

/// Runs once per client tick.
pub fn on_client_tick() -> bool needs { marrow.Core } {
    let tick: u64 = marrow.Core.tick()
    if tick == 0u64 {
        return false
    }
    marrow.Core.log(marrow.LogLevel.Info, "coords: tick")
    true
}

/// Draws a sharp Minecraft-style HUD plate and label.
pub fn on_hud_2d() needs { marrow.Core, marrow.Ui } {
    let _tick: u64 = marrow.Core.tick()
    let panel: marrow.Rect = marrow.rect(16.0f32, 16.0f32, 160.0f32, 32.0f32)
    marrow.Ui.surface(panel, marrow.SurfaceStyle {
        mode: marrow.SURF_SOLID_RECT
        rgba0: 0x100A12D8u32
        rgba1: 0x100A12D8u32
        radius_px: 0u8
        border_half_px: 2u8
        uv: (0u16, 0u16, 0u16, 0u16)
        aux: (0u8, 0u8, 0u8, 0u8)
        flags: marrow.SURF_FLAG_BORDER
    })
    marrow.Ui.glyph_run("coords.lbl", "ready", 24.0f32, 26.0f32, 0u8, 1.0f32, 0xFAFAFAFFu32, marrow.GLYPH_FLAG_SHADOW)
}
```

:::details Show marrow.blood and package.blood
```blood title="coords/marrow.blood & coords/package.blood"
// coords/marrow.blood
Mod {
    id: "coords"
    name: "coords"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Client
    mc: ["26.4.1"]
    caps: [.Hud]
    hooks: [.ClientTick, .Hud2d]
    deps: []
}

// coords/package.blood
Package {
    name: "coords"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
    ]
}
```
:::

> [!NOTE] Four quick Blood syntax habits
> `let` bindings are mutable by default (never write `let mut`), comments use `//`, numeric casts are methods like `.to_i64()`, and every top-level item starts with `pub` or `priv`.

> [!WARNING] Compile-time capability rejection
> Capabilities are checked before a single byte ships. `marrow test`, `marrow check`, and `marrow build` all verify every subscribed hook's `needs` clause against `marrow.blood` before running tests or generating dispatch code, pointing straight at your hook's file and line with the exact capability to add. If a call still slips past, the generated `provide` sandbox fails compilation with `rejected service_wiring`. See [Multi-tier packages](multi-tier-packages.md) for how `emit_fused_dispatch_v2` isolates each mod.

### Capability to SDK v3 service {#cap-service-map}

Every mod receives `marrow.Core` automatically. Each of the other 16 SDK v3 services requires the matching capability in `marrow.blood` (`.Host` unlocks `marrow.Admin`, `.Save` unlocks `marrow.Save` without world mutation while `.WorldWrite` continues to grant both `marrow.WorldWrite` and `marrow.Save`, and any one of four capabilities unlocks `marrow.Data`):

| SDK v3 service | marrow.blood capability | What it unlocks |
|---|---|---|
| `marrow.Core` | Always granted | Tick/dt, real-world date and time (`unix_time_s`, `utc_offset_minutes`), version, logging, config reads, event context, command text and dynamic tab completions (`command_suggestions_set`), background jobs (`has_jobs: true`), server-only `terrain_preview_config` (`terrain_preview: true`, `.Gen`) |
| `marrow.Input` | `.Input` | Keys (`key_down`, `key_just_pressed`), logical actions (`action_down`, `action_raw_down`, `action_just_pressed`), raw `.Input` events (`raw_event`, `raw_events`, including `RawInputEvent.action_mask`), `view_angles`, `window_focused`, `chat_input`, `gamepad_state`, `screen_mouse_event`, pointer, scroll, typed chars |
| `marrow.Assets` | `.Assets` | Read-only packaged asset slices, localization lookups, existence probes |
| `marrow.Net` | `.Net` | Framed custom channel packets (`send_server`, `send_player`, `send_tracking`, `recv`) paced, cancellable `marrow:bulk` transfers (`bulk_*`, `peer_has_channel`, `link_stats`, `bulk_policy`, `share_allowed`), and optional encrypted lossy `marrow:udp` datagrams with TCP fallback (`send_lossy_server`, `send_lossy_player`, `recv_lossy`, `lossy_transport`) |
| `marrow.Admin` | `.Host` | Server commands (`exec_cmd`) and their results (`exec_cmd_req`, `exec_cmd_take`), weather, time, broadcast chat |
| `marrow.Ui` | `.Hud` | 2D HUD surfaces, glyph runs, 3D entity previews (`entity`, `entity_ex`), 9-slice sprites, slots, inputs, tooltips, semantic UI tree, open screen, clipboard (including `clipboard_set_screenshot` for `.ScreenshotSaved`), `send_chat`, `open_chat`, `chat_history`, `chat_history_add`, `set_chat_history_limit`, `set_chat_keep`, `set_chat_line_style`, `chat_line_decorate`, `chat_line_hide`, `server_address`, player tab list (`set_tab_ping_text`, `tab_hearts_context`), styled client text runs and signed-in account info (`client_text`), raw scoreboard scores (`scoreboard`), retained message root translation keys (`client_message_key`), selective chat hiding (`hide_client_message`), per-frame sidebar character filtering (`hide_sidebar_chars`), per-slot vanilla F3 line-prefix hiding (`debug_hide_lines`), allowlisted vanilla client options (`client_option`), joining, leaving, and quitting (`client_session`), player skin pixels (`player_skin`), hovered item tooltips (`hovered_tooltip`, `add_tooltip_line`, `tooltip_suppress`, `tooltip_hide_component`, `tooltip_set_offset`, `tooltip_set_max_width`, `tooltip_set_position`, `tooltip_set_colors`), `sign_editor`, `book_editor`, container screen introspection (`menu_screen_info`, `menu_slot_meta`, `menu_title`, `menu_title_key`, `menu_selected_offer`, `set_screen_menu_meta`), `sprite_ex`, `sprite_require`, `set_item_marks`, `hud_phase_context`, `hud_bars`, `contextual_bar`, `delta_tracker`, `title_state`, `set_hud_suppress`, `set_toast_suppress`, `screen_button_hide`, `set_hud_inset` including `HUD_INSET_HEALTH_HEIGHT` and signed `HUD_INSET_CHAT`, `set_crosshair_offset`, `set_screen_offset`, `set_screen_backdrop`, `set_death_screen`, `set_hotbar_selection_offset`, `set_heart_blink`, `play_client_sound`, `sound_watch`, `add_client_message` (plain or `MSG_FLAG_JSON`), `show_toast` (plain or `TOAST_FLAG_JSON`) |
| `marrow.Gpu` | `.Render` | FOV, camera pose/state and overrides (`camera_state`, `set_smooth_camera_override`, `set_hurt_tilt`, `set_fire_overlay`, `set_void_darkness_suppress`, `set_view_bobbing`, `set_lightmap_night_vision`, `set_hand_hidden`, `set_block_outline_hidden`), retained held-item and local-player slot-icon tinting (`held_item_tint_set`, `held_item_texture_set`, `first_person_item_offset`, `first_person_arm_offset`, `slot_tint_set`), in-world and camera-space 3D items, first-person player arms, and text (`world_item_draw`, `WORLD_ITEM_SPACE_CAMERA`, `player_arm_draw`, `player_arm_draw_ex`, `world_text_draw`, `world_text_draw_outlined`), per-frame additive and opt-in absolute-rotation entity pose offsets (`entity_pose_offset`, `POSE_PART_ROOT`, `POSE_FLAG_ABS_ROT`, `entity_pose_set_rotation`), per-slot entity glow, hidden, and invisibility render overrides (`set_entity_glow_overrides`, `set_entity_hidden_overrides`, `set_entity_invisible_overrides`), remote living-entity late use-item display (`entity_use_item_show`), hide-only per-slot entity name-tag hiding (`entity_name_tag_set_hidden`) and suffixes (`entity_name_tag_set_suffix`), third-person own name tag (`set_own_name_tag`, `set_name_tag_style`), per-entity base texture and extra model layers (`entity_texture_set`, `entity_layers_set`), F3+B entity-hitbox state and replacement (`entity_hitboxes`), per-frame placed banner cloth shaping (`banner_cloth_set`), per-frame block entity pose offsets (`block_entity_pose_offset`), client-only per-slot hidden placed blocks (`set_blocks_hidden`), dynamic block mimics and framed materials (`set_block_mimic`, `set_block_materials`, `set_block_quads`, `clear_block_mimics`), opt-in sprite-aware foliage quad subdivision (`set_terrain_subdivision`), meshes, instanced draws (`mesh_draw_instanced`, `dropped_instances`, `dropped_particles`, `dropped_beam_calls`), persistent LOD terrain (`lod_upsert`/`lod_upsert_buf`/`lod_remove`/`lod_set_visible`/`lod_clear`), `memory_info`, far-clip/atmosphere/fog/cloud controls (`set_far_plane`/`atmosphere_info`/`set_fog_override`/`set_cloud_range`), vanilla weather suppression, rain/snow lean, and render-only time-of-day/weather overrides (`set_weather_suppress`/`set_weather_lean`/`set_sky_override`), `rendered_sections`, lines, beams, particles (including `set_client_particle_wind_field`, `PARTICLE_FILTER_SCOPE_EXPLOSION`, `client_explosions`, and `watch_animated_blocks`/`animated_blocks`), custom and host-sprite textures (`texture_upload_rgba8`/`texture_upload_r8`/`texture_from_sprite`/`texture_write_rgba8`/`texture_write_rgba8_buf`/`texture_write_r8`/`texture_stream_info`/`tex_destroy`), 3-frame ringed UBOs (`ubo_create`/`ubo_write`/`ubo_destroy`), fullscreen post passes (`post_pass`/`post_pass_ex`/`post_pass_final`), read-only resource sharing (`resource_share`/`resource_lookup`), terrain-pass bindings (`terrain_set_bindings`) |
| `marrow.WorldRead` | `.WorldRead` | Read blocks and block-state properties (`block_state_prop`, `block_state_prop_values`, `block_state_with`, `block_properties`, `block_placement_state_ex`), block-action acks (`block_acks`, client), bounded client event rings (`client_damage_events`, `client_damage_source_pos`, `client_block_events`, `client_entity_events`, `client_sound_events`, client), baked block appearance, biome tints, and opaque decorated-pot/skull render handles (`appearance_epoch`, `block_appearance`, `biome_tints`, `client_block_render_stack`, client), world info, global world spawn (`world_spawn`, server), world and dimension identity (`world_identity`, `dimension_name`, `dimension_list`), bulk `MCS1` chunk snapshots and events (`chunk_snapshot`, `chunk_events`, `loaded_chunks`), async server-only saved-chunk reads and ephemeral `MTS1`/`MCS1` terrain previews including opt-in `TERRAIN_DETAIL_FEATURES` (`saved_regions_req`, `saved_region_mask_req`, `saved_chunk_req`, `world_query_cancel`, `world_query_poll`, `world_query_take`, `terrain_sample_req`, `terrain_preview_info`), server-only loaded-chunk structure queries (`chunk_structure_refs`, `structures_at`), sign text, container custom names (`container_name`, server), campfire slots and cooking timers (`campfire_info`, server), remaining trial spawner cooldown ticks (`trial_spawner_cooldown_ticks`, server), stored comparator output signal (`comparator_output_signal`, server), live entity owner and owner UUID lookup (`entity_owner`, `entity_owner_uuid`), server-only ally checks (`entity_allied`), side-local interpolated entity placement (`entity_placement`), riding position and sub-part AABBs (`entity_riding_position`, `entity_parts`), leash holder (`entity_leash_holder`), primed TNT fuse (`entity_fuse`), client-only local player handle (`local_player_entity`), container-vehicle pending-loot flag (`entity_has_pending_loot`, server), debug permission predicates (`player_debug_permissions`) and permission-gated debug target reads (`block_loot_table`, `entity_loot_table`, `command_block_preview`, server), shape-aware raycasts and swept player collision queries (`raycast_block_colliders`, `sweep_player`, plus client-only `client_clip` with camera collision context and fluid surfaces, plus `client_pick_info`), loaded-chunk heightmaps (`heightmap_y`, `heightmap_y_batch`), unloaded generator column sampling (`sample_gen_columns`, `sample_gen_columns_budgeted`, server), light, biomes, redstone, entities (including eye height, max health (`entity_max_health`), UUID, custom name, client-only `mannequin_description`, held/dropped items, dropped-item age via `entity_age_ticks`, and server-only `entity_navigation` and `entity_spawn_event`/`entity_spawn_source`), players (including server-only `player_respawn`, `player_known_movement`, `player_tracks_chunk`, `player_use_state` and open-menu `DataSlot` and single-slot `StackHandle` reads via `player_menu_data` / `player_menu_slot_get`), storage ports |
| `marrow.WorldWrite` | `.WorldWrite` | Mutate blocks (including batched `set_blocks`, `block_lid_set`, per-position `set_block_imitate` with `IMITATE_LIGHT` and `IMITATE_FRICTION`, and selective collision policies via `set_collision_policy` / `set_block_type_collision_policy` on Marrow and non-air vanilla blocks including `COLL_MATCH_VEHICLE` / `COLL_MATCH_CONTROLLING_RIDER`, plus `set_block_type_inside_effect`) and per-block biomes (`set_biome`), plain-text sign lines (`set_sign_text`), spawn entities, entity velocity, creature panic (`entity_panic`), entity custom names (`entity_set_custom_name`), in-place entity SNBT merge (`entity_merge_nbt`), raw `.LootModify` context entities (`loot_entities`), `.AnvilEval` limit and rename-cost overrides (`anvil_adjust`), `.GrindstoneEval` output, XP, and remainder overrides (`grindstone_set_result`), entity-free firework bursts (`firework_burst`), damage, sound, drops, player game mode (`player_set_game_mode`), using blocks as a player (`player_use_block`, deferred vetoable `player_use_block_later`, deferred held-item `player_use_item_on_later`, deferred vetoable break `player_break_block_later`), placing blocks from a player slot (`player_place_from_slot`), coalesced player and dirty-blob saves (`player_save`), inventories (`player_inventory_transfer`, `player_give`, `open_player_inventory`), player XP with `XP_KEEP_SCORE` (`player_add_xp_ex`), furnace stored XP (`furnace_award_experience`), angering nearby piglins (`anger_piglins`), villager trade price adjustments (`trade_set_price_diff`), rolling and replacing villager/wandering-trader offers (`villager_roll_offers`, `villager_set_offers`), releasing villager POI claims (`villager_release_pois`), watching vanilla projectile hits (`projectile_watch`), per-player movement-check toggles (`player_set_movement_check`), per-dimension and per-map ceiling map-scan heights (`set_map_scan`, `set_map_scan_for`), locked custom-pixel maps (`map_create_image`), off-map directional player markers (`set_map_off_map_marker`), dropped-item merge rules (`set_item_merge_rule`), per-block random-tick rates and watches (`set_random_tick_rate`, `random_tick_watch`), opt-in mob block-griefing watches (`mob_grief_watch`), non-persistent ticking chunk tickets (`chunk_ticket_ticking`), per-player max food and hunger-rule toggles (`player_set_food_max`, `player_set_hunger_rules_off`), player respawn points (`player_set_respawn`), server boss bars (`boss_bar_set`, `boss_bar_set_player`, `boss_bar_remove`), per-slot melee attack goals on goal-driven `PathfinderMob`s (`entity_set_melee`), runtime enchantment allow rules (`enchantment_allow_items`, `enchantment_allow_pair`), load-time recipe removal (`recipe_filter`), load-time structure-set overrides (`set_structure_spacing`, `set_structure_enabled`, `set_structure_salt`), server game-rule writes and new-world defaults (`set_game_rule`, `set_game_rule_default`), temporary chunk tickets (`chunk_ticket`), detached container menus and comparator signals (`detached_container_open`, `detached_container_poll`, `detached_container_close`, `container_signal_of`), storage ports |
| `marrow.Save` | `.Save` (or `.WorldWrite`) | Per-world binary blobs (`save_blob`, `load_blob`), dirty mark, config writes |
| `marrow.Data` | Any of `.WorldRead`, `.Assets`, `.Gen`, `.Machine` | Tags, recipe counts, definition IDs, canonical hashes, packed `.clot` sections, registry ID listings, entity-type living checks (`entity_type_is_living`), default entity-type attribute values (`entity_attr_default`), status-effect metadata (`effect_info`) |
| `marrow.InputWrite` | `.InputWrite` | Client-only logical action holds/clicks (`action_set_held`, `action_click`), screen-safe movement holds (`movement_set_held`), deferred reach-checked block use clicks (`use_block`), deferred single-target mining (`dig_block`: start, continue each tick, or abort), held-stack drops (`drop_held`), keeping block-break progress across held-item swaps (`keep_break_progress`), local view turning (`turn_view`), death/sleeping screen buttons (`respawn`, `leave_bed`), sign/book editing (`sign_set_line`, `sign_done`, `book_set_page`, `book_done`), open chat box draft editing without sending (`chat_input_set`), and write-only caret insertion into open chat/sign/book/anvil editors (`editor_insert`) |
| `marrow.MenuWrite` | `.MenuWrite` | Client-only container menu clicks (including `container_id == 0` against the player's own `InventoryMenu` while no container screen is open), buttons, recipe placement, merchant trade selection, and anvil rename (`menu_click`, `menu_button`, `menu_place_recipe`, `menu_select_trade`, `menu_rename`, `menu_cancel_quick_craft`, `menu_request_continue`, `menu_select_bundle_item`) |
| `marrow.Audio` | `.Audio` | Client-only 48 kHz mono `i16` PCM streamed playback (`stream_open`, `stream_write`, `stream_place`, `stream_spread`, `stream_category`, `stream_queued`, `stream_close`), plus vanilla music delay rules (`set_music_delay`) playback state (`music_state`), background-music hold (`music_hold`), and nearby jukebox disc detection (`music_disc_playing`); pair PCM streams with `.AudioTick` to keep sound flowing during frame drops |
| `marrow.Mic` | `.Mic` | Client-only 48 kHz mono `i16` PCM microphone capture (`mic_open`, `mic_close`, `mic_state`, `mic_read`, `mic_device`); pair with `.AudioTick` to read samples off the render thread |
| `marrow.Files` | `.Files` | Common sandboxed access to `<gameDir>/config/<mod_id>/` (`list`, `read`, and UTF-8 `.json`-only `write_config_json`, 1 MiB / 1,024-entry limits) and `.png`/`.json`/`.txt`/`.csv`/`.mexp` exports under `<gameDir>/exports/<mod_id>/` (`write_export`, `list_exports`, `read_export`, 4 MiB / 1,024-entry list limits; `.png` export is client-only; `.mexp` uses a validated 16-byte `MEXP` v1 header on client and server; no symlinks) |
| `marrow.Cache` | `.Cache` | Async, rebuildable per-world `MCH1` disk cache under `<gameDir>/.marrow/mod-cache/<mod_id>/<world_key>/` (`get`, `put`, `delete`, `poll`, `take`, `stats`, `clear`, `flush`, 4 MiB entry cap, no symlinks) |

## 3. Test in memory with SimHost {#test}

`marrow.SimHost` implements all 1059 opcodes across the 17 capability-split SDK v3 services in memory (`Core`, `Input`, `Assets`, `Net`, `Admin`, `Ui`, `Gpu`, `WorldRead`, `WorldWrite`, `Save`, `Data`, `InputWrite`, `MenuWrite`, `Audio`, `Mic`, `Files`, `Cache`, including `PortBus`) with no JVM or window needed. Wrapping the idle tick check in `@budget(max_heap_allocs: 0)` proves it allocates zero heap bytes.

```blood title=coords/tests.blood
namespace coords

@budget(max_heap_allocs: 0)
priv fn idle_tick_zero_alloc() -> bool needs { marrow.Core } {
    on_client_tick()
}

test "coords_smoke" {
    let s: std.sync.Shared<std.sync.Mutex<marrow.SimState>> = marrow.sim_new()
    provide { marrow.SimHost(s) } {
        assert !idle_tick_zero_alloc()
    }
    std.sync.Shared.with_mutex<marrow.SimState, ()>(s, |mut st: marrow.SimState| {
        st.frame = 1u64
    })
    provide { marrow.SimHost(s) } {
        assert on_client_tick()
        on_hud_2d()
    }
    let ui_ok: bool = std.sync.Shared.with_mutex<marrow.SimState, bool>(s, |mut st: marrow.SimState| -> bool {
        st.surfaces.len() >= 1u64 && st.tree.len() >= 1u64
    })
    assert ui_ok
    marrow.sim_close(move s)
}
```

To see how your mod copes when the host refuses a call, `marrow.sim_set_faults` makes `set_player_slot`, `set_carried`, `drop_item` (and `drop_item_ex`), `component_intern` or `save_blob` fail. For any other op, write a layer that overrides just that op and ends with `..`, which passes all the others on to `SimHost`:

```blood
priv layer NoClipboard: marrow.Ui needs { marrow.Ui } {
    fn set_clipboard(_text: str) -> bool { false }
    ..
}

test "coords_without_a_clipboard" {
    let s: std.sync.Shared<std.sync.Mutex<marrow.SimState>> = marrow.sim_new()
    provide { marrow.SimHost(s), NoClipboard } {
        assert !marrow.Ui.set_clipboard("0 64 0")
        let (w, _) = marrow.Ui.viewport()
        assert w > 0.0f32
    }
    marrow.sim_close(move s)
}
```

Do not write out the other ops by hand. A layer that lists them stops compiling as soon as the SDK gains an op.

## 4. Test, fuse --compile, and inspect {#bundle}

Run the unit test, compile and fuse `coords` (or a parent `mods/` folder containing multiple mods) into a BLAKE3-verified `pack.clot`, and inspect the output JSON. Outside a Marrow checkout, pass `--sdk <dir>` or export `MARROW_SDK` pointing at a folder containing `packages/sdk/package.blood`. Note that `marrow test` does not copy `assets/` or `data/` into the staged workspace, so tests cannot read those files from disk; run `marrow check` to validate asset and data references instead.

```sh title=Terminal
export MARROW_SDK=/path/to/marrow
marrow test coords
marrow fuse --compile coords -o pack.clot --mc 26.4.1
marrow inspect pack.clot --json
```

- **`pack.clot`:** Inspecting with `--json` lists `mc`, `marrow_version`, `bmod_abi`, `sdk_schema_hash`, `required_pack_hash`, `sections` (including `ASSET_VFS`), and `bin_tables` containing `MMET` (v1 version and compatibility metadata) plus the compiled native library (`BWIN` on Windows, `BMAC` on macOS, `BLNX` on Linux, and the `BMOD` alias), along with explicit `native_platforms` and `native_bytes` (legacy `bwin_bytes` falls back to `BMOD` when `BWIN` is absent; pass `--require-platform <windows|macos|linux>` to require a target in scripts).
- **`marrow.lock` (v2):** Written beside `pack.clot` (override with `--lock`). Contains `format_version: 2`, `union_hooks_mask`, `union_caps_mask`, and each `LockedMod` entry's 64-character lowercase `blake3_hex` digest, `caps_mask`, `hooks_mask`, and `deps`.
- **`generated_dispatch.blood`:** Written beside `pack.clot` (override with `--dispatch`). Wraps each 0-arg hook call inside its capability-scoped `provide { ... }` block. `marrow fuse --compile` defaults to `--release` (pass `--dev` for faster unoptimized builds), auto-harvests `MCNT`, and supports `--assets-from` and `--merge-clot`; omit `--compile` to pack manifests and `assets/` only.

## 5. Ship data files with your mod {#data-files}

Put non-code files under `assets/<mod_id>/` in the mod folder. `marrow fuse --compile` packs them into the `.clot` `ASSET_VFS`, and the mod reads them by path hash with `marrow.Assets.read_asset` without a filesystem capability. For release archives, `marrow pack` allows plain data files (`.bin`, `.dat`, `.csv`, `.tsv`, plus `.txt` and `.json`) under `assets/<ns>/data/` (up to 256 MiB total unpacked, 64 MiB per file, and 128 MiB packed per mod); `marrow check` prints unpacked asset usage, and `marrow check` and `marrow fuse` warn from 80% of the unpacked size or entry-count limit and on files or sizes that `marrow pack` will refuse. In `marrow.blood`, add `.Assets` to `caps` and `.Init` to `hooks`. Without `.Init`, `on_init` is never called. Keep `Dep { name: "marrow", caps: [] }` in `package.blood`.

When a mod has an `assets/` folder (or a split asset folder passed with `--assets-dir <dir>`), `marrow check` also follows its own-namespace references. It checks blockstates and `items/` definitions to models, model `parent` chains (with cycle and depth checks), model textures and `#name` face or `particle` variables, `sounds.json` entries to `.ogg` files and declared sound events, and own-namespace `#tag` and nested `loot_table` links as errors. It checks recipe results and ingredients, loot table item entries, and required tag entries (`required: false` is skipped) against `content.mcnt` or a `.clot` in `--assets-dir` as errors, or as warnings against `items/`, `models/item/`, and `blockstates/` when `MCNT` is not compiled yet. A property or value that a block in `content.mcnt` does not have, in a `blockstates/` key, in a `block_state_property` or `match_block` loot condition, or in a string of the mod's own source that is a whole state (`"ns:lamp[lit=true]"`), is a warning (`unknown_block_state`). Missing `lang/en_us.json` names and legacy `minecraft:` names that the `26.4.1` host remaps (such as `block/chain` and `item/oak_pressure_plate`) emit warnings. References into `minecraft:` and other external namespaces are not flagged as missing, and `--json` lists unused models, `block/` and `item/` textures, and `.ogg` sounds under `asset_refs.unreferenced`.

```text title=sample/
sample/
  assets/sample/data/table.tsv
  lib.blood
  marrow.blood
  package.blood
```

```blood title=sample/lib.blood
namespace sample

/// Reads one packed file staged under assets/sample/.
priv fn read_asset(path: str) -> Result<Vec<u8>, str> needs { marrow.Assets } {
    let h: u64 = std.hash.xxh64(path, 0u64)
    if !marrow.Assets.asset_exists(h) {
        return .Err("missing asset: ${path}")
    }
    let probe: [u8; 1] = [0u8; 1]
    let total: i64 = marrow.Assets.read_asset(h, mut probe[0u64..0u64])
    if total < 0i64 {
        return .Err("could not read asset: ${path}")
    }
    let n: u64 = total.to_u64()
    let out: Vec<u8> = Vec.filled<u8>(n, 0u8)
    if n > 0u64 && marrow.Assets.read_asset(h, mut out.view_of_mut()) != total {
        return .Err("short read of asset: ${path}")
    }
    .Ok(move out)
}

pub fn on_init() needs { marrow.Core, marrow.Assets } {
    match read_asset("assets/sample/data/table.tsv") {
        .Ok(bytes) => marrow.Core.log(marrow.LogLevel.Info, "sample: loaded ${bytes.len()} bytes"),
        .Err(msg) => marrow.Core.log(marrow.LogLevel.Warn, "sample: ${msg}"),
    }
}
```

The hash input is the full packed path `assets/<mod_id>/...`, not a bare file name. One `read_asset` reply carries at most `BMOD_MAX_RESP_BYTES - 12` bytes (`16,777,204`); a zero-length probe returns the total length so you can allocate once. In tests without a game, insert the same file bytes into `marrow.SimState.assets` keyed by the same hash and call `read_asset` under `provide { marrow.SimHost(s) }`.

For packed assets larger than 16 MiB (for example large data tables or quantized model weights), probe the full byte length with `marrow.Assets.read_asset(h, mut empty)` and stream slices with `marrow.Assets.read_asset_range(h, offset, mut chunk)`. Each call copies up to `min(chunk.len(), BMOD_MAX_RESP_BYTES - 12)` bytes directly from the mapped `.clot` with zero runtime heap allocation, returning bytes copied, `0` at EOF (`offset >= total`), or `-1` when missing or stale.

### Domain-scoped state and stateful background jobs {#state-and-jobs}

- **Separate client and server state (`.Both` mods):** `marrow.Core.state_handle_get`/`set` stays shared across a slot for compatibility. To keep separate, side-gated `std.hot` boxes, use `marrow.state_claim_client` and `marrow.state_claim_server` (backed by `Core.state_handle_get_domain` / `state_handle_set_domain` with `STATE_DOMAIN_SHARED = 0`, `STATE_DOMAIN_CLIENT = 1`, `STATE_DOMAIN_SERVER = 2`), release with `marrow.state_release`, and drop with `state_drop_client` / `state_drop_server`. Client state is denied on server hooks and dedicated servers; server state is denied on client and `.AudioTick` hooks; exclusive lifecycle hooks (`on_init`, `on_shutdown`, `on_state_save`, `on_state_load`) can access both on integrated clients, while `on_config_reload` runs separate client and server passes (opposite-side claims return `.None` cleanly). Calling `state_drop_client` or `state_drop_server` on a denied hook (such as `state_drop_client` in `on_world_load`) is a safe, non-trapping no-op that leaves the other side's state untouched; to clear client state on a world change, drop it from a client hook (such as `on_client_tick` when `WorldRead.world_identity()` changes) or from `on_shutdown`. Marrow still serializes a multi-domain mod's own client, server, and `.AudioTick` hooks with a per-slot lock so existing shared-state `.Both` mods do not race.
- **Read-only assets and persistent state in `on_job`:** Mods with `has_jobs: true` can declare `needs { marrow.JobCtx, marrow.Core, marrow.Assets }` on `on_job(kind: u32, input: [u8]) -> Vec<u8>` (`.Assets` is required in `caps` for `marrow.Assets`). Inside `on_job`, only read-only `Assets` (`read_asset`, `read_asset_range`, `asset_exists`, `localize`) and the mod's own `Core.job_state_take` / `Core.job_state_put` are allowed; every other service and `Core` op returns `SVC_ERR_DENIED`. Use `marrow.job_state_claim` and `marrow.job_state_release` (with `marrow.JOB_FLAG_SERIAL` on `Core.job_submit` to queue one stateful job per mod at a time without `.Busy`) to keep parsed data resident across jobs. The runtime clears the job-state handle on world unload or change, mod reload, disable, quarantine, unload, and shutdown.

## 6. Capture a screenshot headlessly {#capture}

Start Minecraft with `--agent --headless` using your `pack.clot`, verify the `coords` node appears in `/tree`, and capture the final frame. See [Headless scripting, video & MCP](agents.md) for all drive verbs, [Live reload on save](hot-reload.md) for `marrow dev`, and [Licenses and publishing](sharing-and-kits.md#licenses) when you are ready to pack and submit your mod.

![Coordinates HUD panel (top-left)](/media/docs/first-mod-coords-hud.webp)

Position HUD panel rendered on an earlier standalone Marrow build (Minecraft 1.21.1; 26.4.1 recapture pending).
