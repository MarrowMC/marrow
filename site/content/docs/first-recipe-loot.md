---
title: Recipes & loot
description: Add crafting, smelting, and #c:ingots tag recipes with marrow/craft plus a weighted LootTable with Fortune and Silk Touch, test 1,000 deterministic rolls, inspect in JEI with R and U, add a bonus drop on save, and compare.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Register three recipes (shaped crafting, furnace smelting, and a `#c:ingots` tag recipe) in `craft.RecipeIndex`, plus a weighted `content.LootTable` for `ember:emberite_ore` with Fortune and Silk Touch. Run `1,000` deterministic rolls in `marrow test`, inspect in-game with JEI `R` and `U`, add a bonus drop on save, and compare.

## 1. Where every file lives {#files}

Keep tags and recipes in `ember/recipes.blood`, ore drops in `ember/loot.blood`, and the 1,000-roll check in `ember/recipes_loot_tests.blood`.

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets]`)
  - `package.blood` Depends on `marrow`, `content`, `resource`, and `craft`
  - `recipes.blood` `#c:ingots` tag store plus crafting and smelting recipes
  - `loot.blood` Weighted `LootTable` with Fortune and Silk Touch pools
  - `recipes_loot_tests.blood` Tag lookup and 1,000-roll deterministic loot tests
  - `assets/ember/`
    - `textures/item/ember_dust.png` 16x16 dust sprite
    - `textures/item/ember_frame.png` 16x16 frame sprite
    - `textures/item/ember_core.png` 16x16 bonus drop sprite
    - `lang/en_us.json` English display names
:::

## 2. Add crafting, smelting, and tag recipes {#recipes}

`craft.TagStore` flattens nested subtags into sorted CSR arrays with cycle safety. `craft.RecipeIndex` indexes every recipe for reverse lookup and trigram search. For compiled `.clot` packs, `packages/game/datapack` emits `MTAG` CSR tags into slot 10, `MRCP` v2 (`MRC2`) recipe graphs with `1.21.1 -> 26.1.2` ingredient normalization, `neoforge:conditions` evaluation, and reverse-CSR lookup into slot 11, `MMDL` v1 model/blockstate descriptors into slot 12, and `MLOC` v2 locales into slot 13. Alongside slot 10 `MCNT` tables, `packages/game/content` stores trailing `MSH2` multi-box voxel shapes and the `MBSP` `TBL_STATE_PROP` index pool. Marrow's unofficial JEI port queries these exact indexes when you press `R` (Recipes) or `U` (Uses).

```blood title=ember/recipes.blood
namespace ember

/// Recipe ID for smelting `ember:emberite_ore` into `ember:ingot`.
pub const RECIPE_SMELT_ORE: u32 = 1u32

/// Recipe ID for crafting `ember:ember_pickaxe`.
pub const RECIPE_CRAFT_PICKAXE: u32 = 2u32

/// Recipe ID for crafting `ember:ember_frame` from any `#c:ingots` item.
pub const RECIPE_TAG_FRAME: u32 = 3u32

/// Canonical tag ID for `#c:ingots`.
pub fn tag_ingots_id() -> u64 {
    content.id_hash("c", "ingots")
}

/// Canonical tag ID for the nested `#c:ingots/ember` subtag.
pub fn tag_ember_ingots_id() -> u64 {
    content.id_hash("c", "ingots/ember")
}

/// Helper returning a plain item `ResourceKey` for a numeric item ID.
pub fn item_key(id: u32) -> resource.ResourceKey {
    resource.key_new(resource.ResourceKind.Item, id, 0u32)
}

/// Builds the tag store linking `#c:ingots/ember` and iron ingots under `#c:ingots`.
pub fn build_tags() -> craft.TagStore {
    let tags: craft.TagStore = craft.TagStore.new()
    craft.TagStore.add_member(mut tags, tag_ember_ingots_id(), item_key(2u32).bits)
    craft.TagStore.add_subtag(mut tags, tag_ingots_id(), tag_ember_ingots_id())
    craft.TagStore.add_member(mut tags, tag_ingots_id(), item_key(100u32).bits)
    craft.TagStore.build(mut tags)
    tags
}

/// Builds the indexed smelting, shaped, and `#c:ingots` tag recipes.
pub fn build_recipes() -> craft.RecipeIndex {
    let ore: u64 = item_key(1u32).bits
    let ingot: u64 = item_key(2u32).bits
    let stick: u64 = item_key(101u32).bits
    let dust: u64 = item_key(3u32).bits
    let pickaxe: u64 = item_key(12u32).bits
    let frame: u64 = item_key(14u32).bits

    let idx: craft.RecipeIndex = craft.RecipeIndex.new()

    let smelt_in: [craft.Ingredient; 1] = [craft.Ingredient.item(ore, 1i64)]
    let smelt_out: [craft.Output; 1] = [craft.Output.guaranteed(ingot, 1i64)]
    let _: u32 = craft.RecipeIndex.add_recipe(
        mut idx,
        RECIPE_SMELT_ORE,
        craft.RecipeKind.Smelting,
        0u32,
        200u32,
        0i64,
        0i16,
        smelt_in,
        smelt_out,
        "Emberite Ingot",
    )

    let pick_in: [craft.Ingredient; 2] = [
        craft.Ingredient.item(ingot, 3i64),
        craft.Ingredient.item(stick, 2i64),
    ]
    let pick_out: [craft.Output; 1] = [craft.Output.guaranteed(pickaxe, 1i64)]
    let _: u32 = craft.RecipeIndex.add_simple(
        mut idx,
        RECIPE_CRAFT_PICKAXE,
        craft.RecipeKind.Shaped,
        pick_in,
        pick_out,
        "Ember Pickaxe",
    )

    let frame_in: [craft.Ingredient; 2] = [
        craft.Ingredient.tag(tag_ingots_id(), 4i64),
        craft.Ingredient.item(dust, 1i64),
    ]
    let frame_out: [craft.Output; 1] = [craft.Output.guaranteed(frame, 1i64)]
    let _: u32 = craft.RecipeIndex.add_simple(
        mut idx,
        RECIPE_TAG_FRAME,
        craft.RecipeKind.Shaped,
        frame_in,
        frame_out,
        "Ember Frame",
    )

    craft.RecipeIndex.build(mut idx)
    idx
}
```

### Exact-position shaped recipes {#crafting-shaped-exact}

Vanilla `minecraft:crafting_shaped` trims empty outer rows and columns and also matches the horizontal mirror image. When the exact slot in the grid matters (for example, casting molds made from the same two items in different slots), use `marrow:crafting_shaped_exact` on Minecraft `26.4.1+`:

```json
{
  "type": "marrow:crafting_shaped_exact",
  "pattern": ["  h", "  S", "   "],
  "key": {
    "h": "#c:tools/wrench",
    "S": "ember:empty_mold"
  },
  "result": { "id": "ember:pill_mold" }
}
```

Empty rows and columns count, the mirror image does not match, and the pattern is anchored at the top-left corner `(0, 0)`. The crafting grid must be at least as wide and tall as the pattern, so a `3x3` pattern needs a crafting table or a crafter. It accepts the same optional `category`, `group`, `show_notification`, and `marrow:conditions` fields as `minecraft:crafting_shaped`, shows up as a normal shaped recipe in the recipe book and `MRC2` recipe graph, auto-fills at its exact slots without centering, and works in `WorldRead.match_crafting` and `CrafterBlock` (with a position-aware cache so shifted layouts never collide). When no `marrow:crafting_shaped_exact` recipe is loaded, the hooks exit on a single boolean check.

### Gate data files on tags or mod config {#conditions}

Add a root `marrow:conditions` array (1 to 64 objects, all must pass) to gate recipes (`data/<ns>/recipe/`), loot tables (`data/<ns>/loot_table/`), advancements (`data/<ns>/advancement/`), tags (`data/<ns>/tags/`), and data-driven registry files (such as `data/<ns>/villager_trade/`, `data/<ns>/trade_set/`, `enchantment/`, and `worldgen/*`) on Minecraft `26.4.1+`. Conditions work on integrated and dedicated servers, across stacked `marrow_layers/<k>`, and are re-evaluated on every `/reload` with zero FFM overhead and no new capability.

#### `marrow:tag_not_empty`

Requires an item tag to exist and contain at least one item. Supported on recipes, loot tables, and advancements (rejected on tag files and other registry files because tags are not bound yet when those load; fails closed with a warning naming the file and condition). It works on any vanilla recipe type without converting the recipe to `marrow:custom_crafting`.

```json title=ember/data/ember/recipe/constantan_frame.json
{
  "type": "minecraft:crafting_shaped",
  "marrow:conditions": [
    { "type": "marrow:tag_not_empty", "tag": "c:ingots/constantan" }
  ],
  "category": "misc",
  "pattern": ["#", "|"],
  "key": {
    "#": "#c:ingots/constantan",
    "|": "minecraft:stick"
  },
  "result": { "id": "ember:ember_frame" }
}
```

#### `marrow:mod_loaded`

Requires a mounted server mod (`side: .Server` or `side: .Both`, including `data_only` mods) to be active, enabled, and not quarantined. Supported on recipes, loot tables, advancements, tags, and all data-driven registry files (including `villager_trade` and `trade_set`).

```json title=chefsdelight/data/chefsdelight/villager_trade/cabbage.json
{
  "marrow:conditions": [
    { "type": "marrow:mod_loaded", "mod": "farmersdelight" }
  ],
  "wants": { "id": "minecraft:emerald", "count": 2 },
  "gives": { "id": "farmersdelight:cabbage" }
}
```

- **Fields:** `type` (`"marrow:mod_loaded"`) and `mod` (required non-reserved mod ID in `[a-z0-9_-]{1,64}`).
- **Tags referencing optional trades:** Add `"required": false` on tag entries (such as `data/minecraft/tags/villager_trade/...`) that point to a registry entry which may be omitted.
- **Unknown trade items:** Unconditional `villager_trade` files referencing an unregistered mod item are skipped by `VirtualPackV2` with a warning naming the file, mod, field, and item ID; active conditional trades and user data packs also emit a `VILLAGER_TRADE_UNKNOWN_ITEM` warning naming the file, mod, pack, and unknown item ID.

#### `marrow:config`

Compares an unprefixed key in the owning mod's server config (`<serverDir>/config/<mod_id>.bcfg`, including dotted `[section]` keys) against `value`. Supported on recipes, loot tables, advancements, tags, and all data-driven registry files.

```json title=gravestones/data/gravestones/recipe/stone_gravestone.json
{
  "type": "minecraft:crafting_shaped",
  "marrow:conditions": [
    {
      "type": "marrow:config",
      "key": "aesthetic_gravestones",
      "value": "true",
      "default": "true"
    }
  ],
  "pattern": [" S ", "SSS"],
  "key": { "S": "minecraft:stone" },
  "result": { "id": "gravestones:stone_gravestone" }
}
```

- **Fields:** `type` (`"marrow:config"`), `key` (required unprefixed `.bcfg` key, up to 256 UTF-8 bytes), `value` (required JSON string, boolean, or finite number, compared by exact string equality after normalizing booleans to `"true"`/`"false"` and numbers to their JSON text), optional `default` (same scalar types), and optional `mod`.
- **Missing keys:** If `config/<mod_id>.bcfg` or `key` is absent, Marrow compares `default` against `value` when `default` is set; otherwise the condition evaluates to `false`. An unreadable, symlinked, invalid UTF-8, or oversized (over 1 MiB) `.bcfg` file fails closed with a warning and does not fall back to `default`.
- **Owner-mod scoping:** Marrow resolves the owning mounted server mod (`side: .Server` or `side: .Both`) from the file's namespace using its mod ID and declared `namespaces` in `marrow.blood` (`MCAT`). Files under shared namespaces `minecraft` or `c` (for example `data/minecraft/recipe/oak_stairs.json` or `data/c/tags/item/stones.json`) must set `"mod": "<mod_id>"`. Files under a mod-owned namespace cannot use `mod` to read a different mod's config.
- **Blocked keys:** Marrow refuses `side: .Client` mods, reserved/host mod IDs (`marrow`, `ui`, `host`, `agent`, `minecraft`, `c`, loader namespaces, Windows device names), host-only keys (`marrow`, `marrow.*`, `ui.vanilla_*`, `game_dir`, `world_dir`, `clot_path*`), ephemeral keys (`__*` and shared JEI UI keys), path separators or `..`, declared `client_config` keys, and secret-like keys (the same filter used by server config sync, also enforced by `marrow check` and `marrow fuse`; `seed` and `salt` are blocked only when standalone or paired with a world, RNG, crypto, hash, or auth token such as `worldSeed` or `hashSalt`, so farming and cooking keys like `disableRoastedSeed` or `enableSalt` stay allowed).
- **When all conditions pass:** Marrow strips `marrow:conditions` and decodes the file through its normal vanilla codec.
- **When a condition is false:** For recipes, loot tables, and advancements, Marrow first falls back to any lower-priority pack in the resource stack (so a disabled `data/minecraft/recipe/oak_stairs.json` override restores the vanilla recipe). If no lower pack applies, Marrow keeps the registry key bound with a fresh inactive placeholder: an inactive special recipe (hidden from the recipe book and JEI, no empty-ingredient warning, safe for `minecraft:recipe_unlocked`), an empty loot table, or a hidden `minecraft:impossible` advancement with no display or rewards. For other data-driven registry files (such as `villager_trade` and `trade_set`), Marrow also falls back to any lower-priority pack in the resource stack, and if none applies it omits the entry cleanly before `RegistryDataLoader` registers it (no placeholder and no world-load crash). For tags, only the skipped contributing file is ignored (including its `replace: true`), leaving other mods' entries intact; `marrow fuse` and `VirtualPackV2` keep conditional tag files in separate `marrow_layers/<k>` layers instead of merging them into unconditional tag files.
- **Fail-closed errors:** Malformed entries, unknown condition types, unknown fields, loader-namespaced IDs (`forge:`, `neoforge:`, `fabric:`, `quilt:`), blocked keys, and unresolvable owner mods fail closed in `marrow fuse`, `VirtualPackV2`, and server reload (logging a warning and skipping the file without crashing `/reload`).

### Ship an optional data pack {#optional-data-packs}

To bundle alternate recipes, loot tables, tags, advancements, or functions that stay off until a player or server owner enables them, list each folder name in `marrow.blood` under `data_packs` and place its files in `resourcepacks/<name>/` with its own `pack.mcmeta`.

```blood title=ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["26.4.1"]
    caps: []
    hooks: []
    data_packs: ["hard"]
}
```

```json title=ember/resourcepacks/hard/pack.mcmeta
{
  "pack": {
    "min_format": 129,
    "max_format": 129,
    "description": "Harder Ember recipes"
  },
  "marrow": {
    "title": "Ember: Hard Recipes"
  }
}
```

- **Layout and isolation:** Each declared `resourcepacks/<name>/` folder holds `pack.mcmeta`, an optional `pack.png`, and `data/<ns>/...` (no `assets/`, symlinks, or junctions). `marrow fuse` stores it under `marrow_datapacks/<mod>/<name>/` in `SECT_ASSET_VFS` and never merges it into always-on `data/`, `marrow_layers/`, or client `marrow_packs/`. Two mods can both declare `"hard"` without colliding.
- **Off by default on integrated and dedicated servers:** Marrow offers each pack to the server `PackRepository` as `<mod>/<name>` with `required = false`, default position `TOP`, and auto-enable disabled. It shows up in `/datapack list available` and the Create World Data Packs screen; enable it with `/datapack enable "ember/hard"` (or disable it with `/datapack disable "ember/hard"`).
- **Validation and metadata:** Declare up to `32` unique names per mod (`1..=64` bytes, lowercase `[a-z0-9_.-]+`, no leading or trailing `.`, no `..`, and no Windows reserved device-name stems). Non-empty `data_packs` is rejected on `side: .Client` and on reserved mod IDs (`file`, `marrow`, `minecraft`). In `pack.mcmeta`, `"pack"` must be a JSON object; the optional `"marrow"` object accepts only `"title"` (defaults to `<mod>/<name>`) and `"activation": "optional"`.
- **Same `SERVER_DATA` rules:** `VirtualPackV2` applies the same `SERVER_DATA` filtering to every optional data pack in isolation (blocking loader-only `forge`/`neoforge` and `c/data_maps` paths, custom non-vanilla registry/worldgen codecs, unresolved `placed_feature` references, unsupported recipes/loot/advancement triggers, cascaded child advancements, and `.mcfunction` files outside `data/<ns>/function/` or with invalid UTF-8) without affecting `marrow:virtual` or sibling packs.

### Remove recipes by ID at load time {#recipe-filter}

To let a server owner or modpack remove arbitrary vanilla or mod recipes by ID (for example from a list in `config/<mod>.bcfg`), call `marrow.WorldWrite.recipe_filter(patterns)` from `on_init` and `on_config_reload` (requires `caps: [.WorldWrite]`, because removing recipes changes server gameplay for all players):

```blood
pub fn on_init() needs { marrow.WorldWrite } {
    let _ok: bool = marrow.WorldWrite.recipe_filter(["minecraft:tnt", "examplemod:*"])
}
```

- **Patterns and bounds:** Replaces the calling mod slot's filter list (`[]` clears it). Accepts exact lowercase `ns:path` IDs and whole-namespace wildcards `ns:*` (up to `256` bytes each, `1024` per slot, `4096` deduplicated `(slot, pattern)` entries total). Rejects `*`, `*:*`, arbitrary globs, uppercase, whitespace, and path traversal, returning `false` without wiping the slot's prior valid rules.
- **When it applies:** Evaluated when the server builds `RecipeMap` on startup and on every `/reload`, before syncing recipes to clients. Matches are removed from crafting tables, furnaces, blast furnaces, smokers, campfires, stonecutters, smithing, brewing, crafters, the recipe book, `WorldRead.match_crafting`, `WorldRead.match_cooking`, and the exported `MRC2` graph for recipe viewers (plus `Data.read_clot_section(11)` and `Data.recipe_count` for exact IDs and named signed `MRC2` records). `Registries.RECIPE` stays bound so `minecraft:recipe_unlocked` advancements still load cleanly, and each unmatched exact `ns:path` logs one warning per load without failing `/reload`.
- **Scope and lifetime:** Allowed in `on_init`, `on_config_reload`, and server hooks on dedicated and integrated servers; denied in remote sessions and client-only hooks. Rules persist across singleplayer world loads and clear automatically on slot disable, quarantine, unload, pack swap, or shutdown.

### Publish custom machine recipes and categories {#custom-machine-recipes}

Recipe viewers (JEI, EMI) and graph consumers read custom machine recipes from one compiled source: `.clot` slot 11 (`SECT_RECIPE_GRAPH`, compact `MRC2` v2). Choose the authoring path that fits your recipe count:

| Recipe set size | Recommended path | How `marrow fuse` handles it |
| --- | --- | --- |
| Small to medium (tens to a few thousand) | Canonical JSON in `data/<ns>/marrow_recipe/*.json` plus `data/<ns>/marrow_recipe_category/*.json` | Compiled into `MRC2` (and optional trailing `MRCC`) at fuse time; human-readable and pack-overridable. |
| Large generated recipe sets (thousands to tens of thousands) | Emit `MRC2` (with categories via `datapack.RecipeCompiler.add_category` or `datapack.mrcp2_attach_categories`) from `build_<mod>_mcnt_clot` | `marrow pack` ships it as `assets/<ns>/data/marrow_recipe_graph.bin` (up to 64 MiB); `--no-export-content` builds validate and merge it into slot 11 without running mod code. |

#### Canonical `marrow_recipe` JSON schema

Write new custom machine recipes with explicit typed `inputs` and `outputs` so every viewer and solver sees exact resource kinds, catalysts, chances, and energy semantics without parsing raw JSON payloads:

```json title=data/ember/marrow_recipe/crusher/raw_copper.json
{
  "type": "ember:crusher",
  "duration_ticks": 100,
  "energy_per_tick": 8,
  "experience": 0.5,
  "inputs": [
    { "tag": "c:raw_materials/copper", "count": 1 },
    { "item": "ember:steel_blade", "count": 1, "catalyst": true },
    { "fluid": "minecraft:water", "amount": 250, "optional": true },
    { "chemical": "ember:oxygen", "amount": 50 },
    {
      "count": 1,
      "alternatives": [
        { "item": "minecraft:flint" },
        { "item": "minecraft:quartz" }
      ]
    }
  ],
  "outputs": [
    { "item": "ember:copper_dust", "count": 2 },
    { "tag": "c:dusts/gold", "count": 1, "chance": 0.1 },
    { "chemical": "ember:steam", "amount": 100, "chance_bps": 5000 }
  ]
}
```

- **Resource kinds:** `item` (`0`), `tag` (`1`, leading `#` optional), `fluid` (`2`), `Custom` (`3`, hashed compact JSON for typed custom ingredients), and `chemical` (`4`). Both `count` and `amount` are accepted.
- **Catalysts and optional slots:** `catalyst: true`, `chance: 0`, `chance_bps: 0`, and the legacy top-level `catalyst` key set `ATOM_FLAG_CATALYST` (non-consumed). `optional: true` sets `SLOT_FLAG_OPTIONAL`.
- **Output chances:** Pass `chance` in `0.0..=1.0` or integer `chance_bps` in `0..=10000`. Both compile to `chance_q16` (`0..=65535`).
- **Duration and energy:** `duration_ticks` takes precedence over legacy `cookingtime`, `duration`, `ticks`, and `time`. Use `energy` for total recipe energy, or `energy_per_tick` for per-tick draw (which sets `REC_FLAG_ENERGY_PER_TICK` when `energy_cost > 0`).
- **Legacy compatibility:** Existing `marrow_recipe/` JSONs continue to compile, including generic `container`, `tool`, `left_input`, `right_input`, `energy_required` (total), and numeric `per_tick_usage` (per-tick; boolean `per_tick_usage` is ignored as an energy value).

#### Category and workstation metadata (`MRCC`)

Declare one JSON file per custom recipe type under `data/<ns>/marrow_recipe_category/<name>.json`. `marrow fuse` compiles these into an optional, backwards-compatible trailing `MRCC` v1 chunk inside slot 11 (gated by `MRCP2_FLAG_HAS_CATEGORIES`, sorted strictly ascending by `type_hash`, up to `4,096` categories, `256` workstations and `64` aliases per category, `1 MiB` string pool). Existing `MRC2` blobs without `MRCC` stay valid unchanged.

```json title=data/ember/marrow_recipe_category/crusher.json
{
  "id": "ember:crusher",
  "title_key": "category.ember.crusher",
  "title": "Crusher",
  "icon": "ember:bronze_crusher",
  "workstations": ["ember:bronze_crusher", "ember:electric_crusher"],
  "layout": "processing",
  "energy_unit": "FE",
  "sort_order": 10,
  "aliases": ["ember:steam_crusher"]
}
```

- `id` defaults to `<ns>:<name>` from the file path when omitted. At least one of `title_key` (resolved via `MLOC2`) or fallback `title` is required.
- `workstations` preserves declaration order (deduplicated). `aliases` routes extra recipe `type` IDs into the same category tab.
- `energy_unit` is a **display-only** label (for example `FE`, `EU`, or `J`, up to `32` bytes).
- Builders generating `marrow_recipe_graph.bin` can attach the same table in Blood with `datapack.RecipeCompiler.add_category(def)` or `datapack.RecipeCategoryBuilder` + `datapack.mrcp2_attach_categories(mrcp, mrcc)`.
- Viewers read full typed records and categories with zero heap allocation through additive `craft.MrcpView` methods (`ingredient_alt_typed_at`, `output_typed_at`, `recipe_is_energy_per_tick`, `category_count`, `category_at`, `find_category`, `find_category_or_alias`, `category_*_bytes`, `category_workstation_at`, `category_alias_at`). Existing `ingredient_alt_at` and `output_at` signatures are unchanged.

#### Fluid, chemical, and energy units

- **Fluids and chemicals in `MRC2`:** `count` / `amount` in `MRC2` is stored verbatim in **millibuckets (`mB`)** (`1,000 mB = 1 bucket`) to match existing `MRC2` recipe files and viewers. Runtime `PortBus` transfers (`PORT_DOMAIN_FLUID` and `PORT_DOMAIN_CHEMICAL`) use **droplets** (`81,000` per bucket, `81` per mB, `marrow.PORT_FLUID_UNITS_PER_MB`). Convert at the `PortBus` boundary with saturating `i64` math.
- **Energy:** `RecipeRecord.energy_cost` is a `u32` tagged by `REC_FLAG_ENERGY_PER_TICK` (`0` = total, `1` = per tick). Runtime cross-mod energy transfer uses canonical `PORT_ENERGY_RESOURCE_HASH` semantics; `MRCC`'s `energy_unit` only controls viewer display text.

#### Overrides, `recipe_filter`, and `marrow:custom_crafting` display

- **Precedence:** During `marrow fuse`, vanilla `data/<ns>/recipe/` overrides `data/<ns>/marrow_recipe/` on the same recipe ID. Duplicate `marrow_recipe/` entries, merged `.clot` `MRC2` entries, and `MRCC` categories use deterministic first-wins merging (staged JSON files are placed ahead of pre-compiled `marrow_recipe_graph.bin` and merged `.clot` inputs, so a pack can override a category or recipe by ID).
- **Runtime filtering:** `marrow.WorldWrite.recipe_filter` removes matching exact `ns:path` IDs from `Data.read_clot_section(11)` and `Data.recipe_count` for compact `MRC2` (including `marrow_recipe_graph.bin`), and both exact `ns:path` and `ns:*` wildcards for named signed `MRC2` records. When the runtime merges a compact `MRC2` slot with a signed `MRC2` slot, it preserves the compact payload's `"type"` string in the signed record's name field when present.
- **`marrow:custom_crafting` display metadata:** Dynamic crafting recipes backed by `on_craft_eval` can include optional shaped `pattern`, `key`, and `result` fields so the recipe book and viewers display a sample recipe without restricting `on_craft_eval` matching. (Optional shapeless `ingredients` + `result` display metadata on `marrow:custom_crafting` is not yet wired in the host serializer.)

## 3. Build a weighted loot table {#loot}

`content.LootTable` stores flat pools and entries rolled via SplitMix64 with zero heap allocations. Chances use basis points (`10000` = 100%). `LOOT_FLAG_FORTUNE_ORE` applies the vanilla ore multiplier when `silk` is `false`, while `LOOT_FLAG_SILK_ONLY` drops the intact ore block.

```blood title=ember/loot.blood
namespace ember

/// Bonus Ember Core drop chance in basis points (0 = off, 2500 = 25%).
pub const BONUS_CORE_CHANCE_BPS: u16 = 0u16

/// Builds the weighted loot table for `ember:emberite_ore`.
pub fn build_ore_loot() -> content.LootTable {
    let table: content.LootTable = content.LootTable.new()

    // Pool 0: normal mine (80% raw emberite, 20% ember dust), scaled by Fortune.
    let no_silk_fortune: u32 = content.LOOT_FLAG_NO_SILK | content.LOOT_FLAG_FORTUNE_ORE
    let main_entries: [content.LootEntry; 2] = [
        content.LootEntry {
            item_id: 4u32
            weight: 80u32
            min_count: 1u32
            max_count: 1u32
            flags: no_silk_fortune
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
        content.LootEntry {
            item_id: 3u32
            weight: 20u32
            min_count: 1u32
            max_count: 2u32
            flags: no_silk_fortune
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, main_entries)

    // Pool 1: Silk Touch returns the ore block itself.
    let silk_entries: [content.LootEntry; 1] = [
        content.LootEntry {
            item_id: 1u32
            weight: 1u32
            min_count: 1u32
            max_count: 1u32
            flags: content.LOOT_FLAG_SILK_ONLY
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, silk_entries)

    // Pool 2: optional bonus Ember Core drop (enabled by raising BONUS_CORE_CHANCE_BPS).
    if BONUS_CORE_CHANCE_BPS > 0u16 {
        let bonus_entries: [content.LootEntry; 1] = [
            content.LootEntry {
                item_id: 15u32
                weight: 1u32
                min_count: 1u32
                max_count: 1u32
                flags: content.LOOT_FLAG_NO_SILK
                chance_bps: BONUS_CORE_CHANCE_BPS
            },
        ]
        content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, bonus_entries)
    }

    table
}
```

:::details Show package.blood & lang/en_us.json
```blood title="ember/package.blood & lang/en_us.json"
// ember/package.blood
Package {
    name: "ember"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
        Dep { name: "resource", caps: [] },
        Dep { name: "craft", caps: [] }
    ]
}

// ember/assets/ember/lang/en_us.json
// {
//   "item.ember.ember_dust": "Ember Dust",
//   "item.ember.ember_frame": "Ember Frame",
//   "item.ember.ember_core": "Ember Core"
// }
```
:::

## 4. Run 1,000 deterministic rolls and fuse {#test}

Check reverse recipe lookups for both `R` and `U`, then roll the ore table 1,000 times with sequential seeds starting at `0x6D6172726F77`. Verify replay equality, Fortune III gain, and 100% Silk Touch accuracy.

```blood title=ember/recipes_loot_tests.blood
namespace ember

priv fn sum_rolls(table: content.LootTable, fortune: u8, silk: bool, target_id: u32) -> u64 {
    let ids: [u32; 8] = [0u32; 8]
    let cnts: [u32; 8] = [0u32; 8]
    let total: u64 = 0u64
    let i: u64 = 0u64
    while i < 1000u64 {
        let n: u32 = content.roll_loot(table, 0x6D6172726F77u64 + i, fortune, silk, 0.0f32, 0.0f32, mut ids, mut cnts)
        let j: u32 = 0u32
        while j < n {
            if target_id == 0u32 || ids[j.to_u64()] == target_id {
                total += cnts[j.to_u64()].to_u64()
            }
            j += 1u32
        }
        i += 1u64
    }
    total
}

test "tags and reverse recipe lookups match JEI R and U" {
    let tags: craft.TagStore = build_tags()
    let idx: craft.RecipeIndex = build_recipes()
    let out: Vec<u32> = Vec.new<u32>()

    assert craft.TagStore.has(tags, tag_ingots_id(), item_key(2u32).bits)
    assert craft.TagStore.has(tags, tag_ingots_id(), item_key(100u32).bits)

    assert craft.RecipeIndex.recipes_producing(idx, item_key(2u32).bits, mut out) == 1u32
    assert craft.RecipeIndex.recipes_using(idx, item_key(100u32).bits, tags, mut out) == 1u32
    assert craft.RecipeIndex.recipes_using(idx, item_key(2u32).bits, tags, mut out) == 2u32
}

test "1,000 loot rolls are deterministic with Fortune and Silk Touch" {
    let table: content.LootTable = build_ore_loot()
    let base: u64 = sum_rolls(table, 0u8, false, 0u32)
    let replay: u64 = sum_rolls(table, 0u8, false, 0u32)
    let fortune3: u64 = sum_rolls(table, 3u8, false, 0u32)
    let silk_ores: u64 = sum_rolls(table, 0u8, true, 1u32)

    assert base == replay
    assert base >= 1000u64
    assert fortune3 > base
    assert silk_ores == 1000u64
}
```

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 5. Inspect in-game with JEI R and U {#drive}

Open your inventory, press `R` over `ember:ember_frame` to confirm the `#c:ingots` recipe, and press `U` over an iron ingot to see `Ember Frame` appear automatically. Then mine an ore block at `0,64,2` to save the baseline shot.

:::tabs
```sh label="CLI (marrow drive)"
marrow drive act '{"type":"key","key":"E"}'
marrow drive act '{"type":"key","key":"R"}'
marrow drive tree
marrow drive wait --frames 4
marrow drive shot --stage ui -o jei-recipes.png
marrow drive act '{"type":"key","key":"U"}'
marrow drive wait --frames 4
marrow drive shot --stage ui -o jei-uses.png
marrow drive act '{"type":"key","key":"Escape"}'
marrow drive cmd "/setblock 0 64 2 ember:emberite_ore"
marrow drive act '{"type":"dig","pos":[0,64,2],"face":"up"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o loot-base.png
```

```json label="MCP (marrow mcp)"
[
  { "tool": "mc_act", "arguments": { "type": "key", "key": "E" } },
  { "tool": "mc_act", "arguments": { "type": "key", "key": "R" } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_tree", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } }
]
```
:::

## 6. Add a bonus drop on save and compare {#tweak}

With `marrow dev ember --game-dir ./run` running, change `BONUS_CORE_CHANCE_BPS` from `0u16` to `2500u16` (25% chance) and save. Re-run `marrow test ember`, replay the `--seed 0x6D6172726F77` break, and diff both shots.

```blood title="ember/loot.blood (line 4)"
// Before:
// pub const BONUS_CORE_CHANCE_BPS: u16 = 0u16
// After:
pub const BONUS_CORE_CHANCE_BPS: u16 = 2500u16
```

```sh title=Terminal
marrow test ember
marrow drive cmd "/setblock 0 64 2 ember:emberite_ore"
marrow drive act '{"type":"dig","pos":[0,64,2],"face":"up"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o loot-bonus.png
marrow diff-png loot-base.png loot-bonus.png --out-diff loot-diff.png
```

:::compare
![Before · Base table](/media/docs/first-recipe-loot-compare-before.webp)

![After · Bonus core (25%)](/media/docs/first-recipe-loot-compare-after.webp)
:::

Same seed, pickaxe, and camera angle. Only BONUS_CORE_CHANCE_BPS changed.
