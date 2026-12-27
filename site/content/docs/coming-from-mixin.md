---
title: Coming from Mixin
description: Replace fragile @Inject, @Redirect, @ModifyVariable, and @Accessor patches with 55 typed engine hooks, explicit capabilities, proxy classes, and per-mod trap isolation.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Mixin lets any mod rewrite any Minecraft method at launch. That power comes with a steep tax: `refmap.json` drift, `InjectionPoint` breakage on minor Minecraft releases, and two mods in a 300-mod pack fighting over the same `@Redirect`. In Marrow, **mods never patch bytecode**. One tiny host agent (`host/`) exposes 55 typed hooks, proxy classes, and a virtual pack backed by explicit, deny-by-default capabilities.

## At a glance

| In Mixin | In Marrow | Key difference |
|---|---|---|
| @Mixin + @Inject | 55 typed engine hooks (`hooks: [...]`) | Shared contract across all mods; `0.3 ns` skip when unused. |
| @Inject(..., cancellable = true) | `marrow.Core.cancel_event()` on vetoable hooks | Supported on `Input`, `BlockPlace`, `BlockBreak`, `BlockInteract`, `CommandExec`, `ClientCommand`, and `ScreenMouse`. |
| @Redirect / @ModifyVariable | Typed overrides & runtime config | Use `Gpu.set_fov`, `Gpu.set_camera`, `WorldWrite.player_set_move`, or `fog.rgba`. |
| @Accessor / @Invoker | `needs { ... }` + `caps: [...]` | Explicit, audited access through the 17 SDK v3 services (864 opcodes). |
| refmap.json | None | Mods never name an obfuscated or Mojang-mapped JVM class. |
| Custom Block/Item subclass | `MarrowBlock` / `MarrowItem` / `MarrowEntity` | Direct-compiled in `com.marrow.mc264`, registered from `MCNT` before freeze. |
| PackRepository injection | `VirtualPackV2` / `MarrowPackResources` | Serves `assets/<ns>/...` and `data/<ns>/...` straight from `.clot`. |
| Crash taking down the JVM | 3-in-60 trap firewall | Quarantines only the failing mod slot; reload brings it back. |

## 1. The 55 typed engine hooks {#typed-hooks}

Marrow reserves a 64-bit `active_hooks_mask` in the shared 4,096-byte `HostFrame`, with **56 canonical hooks** assigned today (bits `0..55`) and 8 slots open for future canonical hooks. When no mod subscribes to a bit, Java does not even cross the native boundary. Hooks not yet wired on the live `26.4.1` host run in `SimHost` only; `marrow check` and `marrow fuse` warn when a manifest declares an unwired hook.

| Category | Manifest hook variants (marrow.blood) | Live host status |
|---|---|---|
| Lifecycle & ticks | `.Init`, `.Shutdown`, `.ClientTick`, `.ServerTick`, `.PlayerJoin`, `.PlayerLeave` | All 6 dispatched |
| Frame & rendering | `.FrameBegin`, `.WorldPost`, `.Hud2d`, `.FrameEnd`, `.Input`, `.Resize`, `.WorldRenderInstanced` | All 7 dispatched (cancelling `.Input` keeps the press from vanilla Minecraft, while `Input.action_raw_down` still sees the physical hold in-world with no screen open) |
| Shader passes | `.WorldShadow`, `.WorldGbuffer`, `.WorldDeferred`, `.WorldTranslucent` | All 4 `SimHost`-only today |
| World & blocks | `.RegisterContent`, `.BlockPlace`, `.BlockBreak`, `.BlockInteract`, `.ChunkLoad`, `.ChunkUnload`, `.WorldLoad`, `.WorldSave` | `.BlockPlace` (Marrow and vanilla `BlockItem.place`, post-`setPlacedBy`; for Marrow blocks also `/setblock`, `/fill`, `/clone`, structures, pistons, and `WorldWrite.set_block`), `.BlockBreak`, `.BlockInteract`, `.ChunkLoad`, `.ChunkUnload`, `.WorldLoad`, `.WorldSave` dispatched; `.RegisterContent` is `SimHost`-only today |
| Worldgen & portals | `.ChunkGen`, `.ChunkNoise`, `.ChunkSurface`, `.ChunkCarve`, `.ChunkDecorate`, `.PortalIgnite` | `.ChunkGen` and `.ChunkDecorate` dispatched; `.ChunkNoise`, `.ChunkSurface`, `.ChunkCarve`, `.PortalIgnite` are `SimHost`-only today |
| Gameplay & I/O | `.EntityTick`, `.CombatDamage`, `.ItemAction`, `.EffectTick`, `.LootModify`, `.NetC2s`, `.NetS2c`, `.ConfigReload`, `.CommandExec`, `.ClientCommand`, `.ScreenMouse`, `.HudPhase`, `.XpOrb`, `.BlockAttack`, `.ItemTooltip`, `.LivingDeath`, `.EntityInteract`, `.DebugKey` | `.EntityTick`, `.CombatDamage`, `.ItemAction`, `.NetC2s`, `.NetS2c`, `.ConfigReload`, `.CommandExec`, `.ClientCommand`, `.ScreenMouse`, `.HudPhase`, `.XpOrb`, `.BlockAttack`, `.ItemTooltip`, `.LivingDeath`, `.EntityInteract`, `.DebugKey` dispatched; `.EffectTick`, `.LootModify` are `SimHost`-only today |
| Performance | `.TerrainRebuild`, `.TerrainDraw`, `.EntityCull`, `.HudCache`, `.StateDedup` (legacy `.Vessel*` aliases supported) | All 5 dispatched (activate 26.4.1 Renderpearl accelerators when subscribed) |
| Extended player lifecycle | `.PlayerDeath`, `.PlayerRespawn` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Both dispatched on `26.4.1` (server-only, require `.WorldRead`) |
| Extended entity lifecycle | `.EntityEvent` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, requires `.WorldWrite`) |
| Extended block lifecycle | `.BlockEvent` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, requires `.WorldWrite`; read `WorldWrite.block_event()` for `BEV_*`, including `BEV_OPEN_CHANGED` for non-click door, trapdoor, and fence gate open/close transitions) |
| Extended block interaction | `.BlockInteractCommitted` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, post-accept, non-cancellable, requires `.WorldRead`) |
| Extended item pickup | `.ItemPickupTaken`, `.ClientItemPickup` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Both dispatched on `26.4.1` (`.ItemPickupTaken` server-only, `.ClientItemPickup` client-only; non-cancellable, require `.WorldRead`) |
| Extended entity interaction | `.ClientEntityInteract` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (client-only, cancellable prediction gate, requires `.WorldRead`) |
| Extended player sleep | `.PlayerSleep` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, non-cancellable, requires `.WorldRead`) |
| Extended inventory add | `.InventoryAdd` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, opt-in `Inventory.add(int, ItemStack)` outside item/arrow pickup, requires `.WorldWrite`) |
| Extended farmland trample | `.FarmlandTrample` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, cancellable `FarmlandBlock.fallOn` trample, requires `.WorldWrite`) |
| Extended client sound | `.ClientSound` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (client-only, cancellable for sounds listed in `Ui.sound_watch`, requires `.Hud`) |
| Extended villager trade prices | `.TradePrices` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, non-cancellable, requires `.WorldWrite`) |
| Extended committed block break | `.BlockBreakCommitted` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, non-cancellable post-removal player and passive break, requires `.WorldRead`) |
| Extended lost dropped item | `.ItemLost` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, non-cancellable `ItemEntity` age/damage/void loss, requires `.WorldRead`) |
| Extended monster rest check | `.MonsterPreventsRest` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, chained `-> bool` in `ServerPlayer.startSleepInBed`, requires `.WorldWrite`) |
| Extended block random tick | `.BlockRandomTick` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, opt-in via `WorldWrite.random_tick_watch`, cancellable in `ServerLevel.tickChunk`, requires `.WorldWrite`) |
| Steady audio tick | `.AudioTick` (dispatched via `BMOD_OP_AUDIO_TICK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (client-only, own timer thread, default 20 ms) |

`.PlayerDeath` and `.PlayerRespawn` go in the same `hooks: [...]` list in `marrow.blood` and require `.WorldRead`. Unlike the 48 zero-argument canonical hooks, they receive a typed event directly: `pub fn on_player_death(ev: marrow.PlayerDeathEvent)` and `pub fn on_player_respawn(ev: marrow.PlayerRespawnEvent)`. `on_player_death` runs at the start of `ServerPlayer.die` before `dropAllDeathLoot` (so gravestone mods can inspect the full inventory) and exposes `player_id`, `dim`, `pos`, `damage_type_hash` (compare with `marrow.damage_type_hash("minecraft:...")`), `attacker`, `direct`, `is_direct`, `is_projectile`, and `keep_inventory`. `on_player_respawn` runs right before `PlayerList.respawn` returns and exposes `player_id`, `old_player_id`, `dim`, `from_dim`, `pos`, `alive` (`true` on End portal return, `false` after death), and `keep_inventory`. Test both offline with `marrow.sim_player_death` and `marrow.sim_player_respawn`.

`.EntityEvent` goes in the same `hooks: [...]` list in `marrow.blood`, requires `.WorldWrite`, and calls `pub fn on_entity_event()` on the server for `MarrowEntity` lifecycle events (vanilla entities are not hooked). Read `marrow.entity_event_kind(ev)` (`ENTITY_EVENT_HURT = 1`, `ENTITY_EVENT_DEATH = 2`, `ENTITY_EVENT_REMOVED = 3`, `ENTITY_EVENT_LOADED = 4`), `entity_event_entity(ev)`, and `entity_event_def_id(ev)` from `Core.event_context()`. On hurt and death, `Core.combat_info()` carries the full attacker and damage type hash; on hurt, it fires for every attempted hit (including hits during vanilla damage cooldown that vanilla ignores), `WorldWrite.set_damage_out` rewrites the amount, and `Core.cancel_event` cancels (zero damage still passes through vanilla hit and knockback). `EventContext.player_id` is the lower 32-bit ID of a real player attacker or `0` (never a local-player fallback, mob, or projectile ID). Totem-like saves skip death; `/kill` sends hurt, death, and removed once each; chunk unload and dimension change do not send removed; `/summon` with NBT, `/data merge`, and dimension travel do not send loaded. Damage queued by a handler runs after the current hit in the enclosing server command drain, capped at 16 per drain (excess dropped with `ENTITY_EVENT_DAMAGE_LIMIT`). Test offline with `entity_event_context` and `sim_raise_entity_event`.

`.BlockInteractCommitted` goes in the same `hooks: [...]` list in `marrow.blood`, requires `.WorldRead`, and calls `pub fn on_block_interact_committed()` on the server. It fires only after every `.BlockInteract` pre-hook allowed the click and the block's `useItemOn` or `useWithoutItem` accepted it (`InteractionResult.consumesAction() == true`), such as opening a wooden door, trapdoor, or fence gate, using a chest, or using an item on a flower pot or cauldron. It does not fire when a mod cancels `.BlockInteract`, when vanilla refuses the click (for example an iron door or plain stone), in Spectator mode, or on sneak-clicks that skip the block and only run `ItemStack.useOn` (such as placing a block). Existing `.BlockInteract` mods are never called a second time. Note that in vanilla `26.4.1`, `ChestBlock.useWithoutItem` returns `SUCCESS` even when a chest is blocked, and plain `MarrowBlock` only returns `SUCCESS_SERVER` when a `.BlockInteract` handler cancels or consumes the click (while `MarrowBlockBases` doors, trapdoors, fence gates, buttons, and flower pots run their vanilla base and do fire when uncancelled). Before calling handlers, Marrow marks a changed section dirty and flushes the server chunk mirror so `WorldRead.get_block` sees the post-click state (for example `open=true`). `Core.event_context()` carries `hook_id == HOOK_ID_BLOCK_INTERACT_COMMITTED` (`1019`), `EV_FLAG_COMMITTED`, the clicked `block_hash`, and the pre-click held `item_hash`/`meta_id`; `Core.event_hit()` returns the sub-block hit; and `Core.cancel_event()` is a no-op. Test offline with `marrow.block_interact_committed_event_context` and `marrow.sim_raise_block_interact_committed`.

`.ItemPickupTaken` and `.ClientItemPickup` report items actually picked up without changing or double-firing the pre-pickup `.ItemPickup` (`on_item_pickup`) hook. Both require `.WorldRead`, are non-cancellable (`Core.cancel_event()` is a no-op), and receive `ev: marrow.ItemPickupTakenEvent` (`player_id`, `dim`, `entity`, `item_hash`, `meta_id`, `taken`, `remaining`, `flags`), with `item_hash` and `meta_id` captured before the stack shrinks to empty. `.ItemPickupTaken` (`pub fn on_item_pickup_taken(ev: marrow.ItemPickupTakenEvent)`, server-only, `HOOK_ID_ITEM_PICKUP_TAKEN = 1020`) fires inside `ItemEntity.playerTouch` only after `Inventory.add` inserts `taken > 0` items. That includes partial Survival pickups (for example 64 on the ground with room for 20 reports `taken = 20, remaining = 44`, even though vanilla `Inventory.add` returns `false` and skips `Player.take`), never fires when the inventory is full (`taken == 0`), and excludes excess items silently voided in Creative mode. `.ClientItemPickup` (`pub fn on_client_item_pickup(ev: marrow.ItemPickupTakenEvent)`, client-only, `HOOK_ID_CLIENT_ITEM_PICKUP = 1021`) lets `side: .Client` HUD mods work on servers without the mod by firing in `ClientPacketListener.handleTakeItemEntity` right after `ensureRunningOnSameThread`, before the client shrinks or removes the `ItemEntity`, for `ItemEntity` targets collected by a `Player` with `amount > 0` (excluding `ExperienceOrb` and `AbstractArrow`). Use `marrow.item_pickup_taken_is_local_player(ev)` to ignore other players. On a vanilla `26.4.1` server, `ClientboundTakeItemEntityPacket` is only sent when `Inventory.add` returns `true`, so `.ClientItemPickup` fires for full Survival pickups (exact count) and Creative pickups (pre-pickup stack count, even if excess was voided), not partial Survival pickups. In singleplayer, `.ItemPickupTaken` and `.ClientItemPickup` stay separate hooks so `.Both` mods do not double-count. Test offline with `marrow.sim_raise_item_pickup_taken` and `marrow.sim_raise_client_item_pickup`.

`.ClientEntityInteract` lets a `side: .Client` or `side: .Both` mod refuse a local player's right-click on an entity before vanilla predicts it, without changing the server-only `.EntityInteract` (`on_entity_interact`) hook. It stays opt-in and separate from `.EntityInteract` so existing `side: .Both` mods that call `WorldWrite` or mutate server state in `on_entity_interact` never break or double-fire in singleplayer. It requires `.WorldRead`, exposes `HOOK_ID_CLIENT_ENTITY_INTERACT = 1022`, and calls `pub fn on_client_entity_interact(ev: marrow.EntityInteractEvent)` on the client thread at the head of `Player.interactOn` (for the local player only, skipping spectators and items on cooldown, gated on per-hook subscription). In Minecraft `26.4.1`, `MultiPlayerGameMode.interact` sends `ServerboundInteractPacket` before calling `Player.interactOn`, so the server still receives the click and stays authoritative. Calling `Core.cancel_event()` returns `InteractionResult.CONSUME` (`Success(SwingSource.NONE)`), which skips `entity.interact` and `mobInteract` (no predicted milking sound or ghost milk bucket), skips the client arm swing, and stops `Minecraft.startUseItem` from falling through to `useItem` or the offhand (unlike `PASS` or `FAIL`, which both fall through in `26.4.1`'s `ENTITY` branch). Test offline with `marrow.client_entity_interact_event_context` and `marrow.sim_raise_client_entity_interact`.

`.PlayerSleep` reports the result of every vanilla `ServerPlayer.startSleepInBed` return on the server thread (covering both `BedBlock` and `StrawBedBlock`). It requires `.WorldRead`, is allowed on `side: .Server` and `side: .Both`, is non-cancellable (`Core.cancel_event()` is a no-op), and calls `pub fn on_player_sleep(ev: marrow.PlayerSleepEvent)` (`HOOK_ID_PLAYER_SLEEP = 1023`) for non-removed, non-synthetic players with `player_id`, `dim`, bed head `x`, `y`, `z`, and `result`: `SLEEP_RESULT_OK` (`0`), `SLEEP_RESULT_NOT_POSSIBLE_HERE` (`1`, `BedRule` with `can_sleep = never`), `SLEEP_RESULT_NOT_POSSIBLE_NOW` (`2`, `BedRule` with `can_sleep = when_dark`), `SLEEP_RESULT_TOO_FAR_AWAY` (`3`), `SLEEP_RESULT_OBSTRUCTED` (`4`), `SLEEP_RESULT_NOT_SAFE` (`5`), or `SLEEP_RESULT_OTHER` (`6`, including unknown custom `BedSleepingProblem` values). In vanilla `26.4.1`, beds whose `BedRule` sets `destroy_on_use = true` (Nether and End) and occupied beds exit inside `AbstractBedBlock.useWithoutItem` before `startSleepInBed` runs, and a `.BlockEvent` (`BEV_START_SLEEP`) cancellation returns before this tail hook. Test offline with `marrow.sim_raise_player_sleep`.

`.InventoryAdd` (`pub fn on_inventory_add(ev: marrow.ItemPickupEvent)`, server-only, requires `.WorldWrite`, `HOOK_ID_INVENTORY_ADD = 1024`) is an opt-in hook at the head of `Inventory.add(int, ItemStack)` for non-pickup inserts into a live, non-synthetic `ServerPlayer` inventory on the server thread. Because `Inventory.add(ItemStack)` delegates to `Inventory.add(-1, stack)`, this covers `/give` (`GiveCommand`), `ItemUtils.createFilledResult` (filled buckets and bottles when the held stack stays non-empty, or in Creative when not already held), and `Inventory.placeItemBackInInventory` (when a slot has room; a full inventory drops directly). It does not fire for `ItemEntity.playerTouch` or `AbstractArrow.playerTouch` (including `ThrownTrident`), does not re-enter inside `.ItemPickup`, `.InventoryAdd`, or active native dispatch, and never sends extra calls to existing `.ItemPickup` mods. Note that in vanilla `26.4.1`, shift-clicking a villager trade (`MerchantMenu.quickMoveStack`) calls `AbstractContainerMenu.moveItemStackTo` instead of `Inventory.add`, and `WorldWrite.player_give` bypasses `Inventory.add`, so neither triggers `.InventoryAdd`. The event reuses `MIP1` (`72` B) with `ev.kind == PICKUP_KIND_ADDED` (`2`), null `ev.entity` (`0`), and `ev.pos` set to the player's position, and the host refreshes the acting player's inventory first (only when `.InventoryAdd` is subscribed). Call `WorldWrite.item_pickup_set_consumed(n)` (clamped to `0..=ev.count`) to absorb items: the host shrinks the incoming stack, triggers `minecraft:inventory_changed` once for the consumed copy, returns `true` when the stack is emptied, and otherwise lets vanilla `Inventory.add` insert the remainder. Unlike `.ItemPickup` (where `Core.cancel_event()` leaves any unconsumed item or arrow on the ground with no sound, stat, or `.ItemPickupTaken`), `Core.cancel_event()` is ignored on `.InventoryAdd`. Test offline with `marrow.sim_raise_inventory_add` and `marrow.sim_last_pickup_consumed`.

`.FarmlandTrample` (`pub fn on_farmland_trample(ev: marrow.FarmlandTrampleEvent)`, server-only, requires `.WorldWrite`, `HOOK_ID_FARMLAND_TRAMPLE = 1025`) is an opt-in, cancellable hook that redirects `FarmlandBlock.turnToBaseBlock` (named `turnToDirt` in older Minecraft versions) inside `FarmlandBlock.fallOn` only, after all vanilla checks pass (the random roll against `fall_distance - 0.5`, `LivingEntity`, spawn protection for players or `mob_griefing` for mobs, and hitbox volume `> 0.512`). It does not run for `FarmlandBlock.tick` or `FarmlandBlock.randomTick`, so drying out and covered farmland stay untouched. `ev` carries `dim: i32`, `x: i32`, `y: i32`, `z: i32`, `entity: ai.EntityId`, and `fall_distance: f64` (40-byte `MFT1` payload). Call `Core.cancel_event()` to skip `turnToBaseBlock` and keep the farmland and any crop on top (including `BlockBase.crop` blocks); `super.fallOn` still runs so fall damage is unchanged. Test offline with `marrow.sim_raise_farmland_trample` and `marrow.sim_event_cancelled`.

`.ClientSound` lets a `side: .Client` or `side: .Both` mod inspect, mute, or replace specific sounds right before Minecraft plays them, including sounds the client starts itself (such as `minecraft:entity.lightning_bolt.thunder` in `LightningBolt.tick`, which does not appear in `WorldRead.client_sound_events`). It requires `.Hud` (matching `Ui.play_client_sound` and `Ui.play_client_sound_voice`, while keeping `WorldRead` read-only) and calls `pub fn on_client_sound(ev: marrow.ClientSoundPlayEvent)` (`HOOK_ID_CLIENT_SOUND = 1026`). The payload is named `ClientSoundPlayEvent` to stay distinct from `WorldRead.client_sound_events`'s `ClientSoundEvent` ring record, and carries `sound_hash`, `x`, `y`, `z`, `volume`, `pitch`, `category` (`SOUND_SOURCE_*`, `0..=10`, matching `SoundSource.ordinal()`), and `flags` (`CLIENT_SOUND_FLAG_FROM_SERVER` for `ClientPacketListener.handleSoundEvent` and `handleSoundEntityEvent`, `CLIENT_SOUND_FLAG_RELATIVE` for `SoundInstance.isRelative()`; helpers `client_sound_is_from_server` and `client_sound_is_relative`). Register the sounds you care about with `Ui.sound_watch(hashes: [u64]) -> bool` (`.Init`-safe, replaces the calling slot's set, `[]` clears, rejects `0` hashes and slices over `256`, deduplicates, and caps the combined distinct union across all slots at `2048`). Unwatched sounds pay one volatile check and a zero-allocation hash-set lookup with no native dispatch, and `.ClientSound` only invokes slots that registered `ev.sound_hash`. It runs on the client thread inside `SoundEngine.play` right after `SoundInstance.resolveAndSelectSound` succeeds and `getVolume()` is sampled, and before `notifyListeners` (subtitles) or channel playback. Call `Core.cancel_event()` to return `SoundEngine.PlayResult.NOT_STARTED` and keep the sound and its subtitle silent, then play a replacement with `Ui.play_client_sound` or `Ui.play_client_sound_voice` (mod-played client sounds and re-entrant plays are skipped so replacing a sound with itself cannot loop). Per-slot watch sets clear on disable, quarantine, reload, or unload; remote server-pushed slots clear on disconnect and baseline pack restore; all watch sets clear on client close or uninstall. Test offline with `marrow.sim_watched_sounds`, `marrow.sim_watched_sounds_for_slot`, `marrow.client_sound_event_context`, and `marrow.sim_raise_client_sound`.

`.TradePrices` (`pub fn on_trade_prices(ev: marrow.TradePricesEvent)`, server-only, requires `.WorldWrite`, allowed on `side: .Server` and `side: .Both`, `HOOK_ID_TRADE_PRICES = 1027`) fires inside `Villager.updateSpecialPrices(Player)` immediately after vanilla applies reputation and Hero of the Village discounts and right before `MerchantMenu.updateSellItem()` and `Player.sendMerchantOffers(...)`, so both opening a trade screen and mid-trade refreshes send the adjusted prices. It runs only on the server thread for live, non-removed, non-synthetic `ServerPlayer`s and live, non-removed `Villager`s (zero-allocation fast path when unsubscribed). `ev` carries `player_id`, `villager`, `dim`, effective `reputation` (including `TRAIT_STAT_VILLAGER_REPUTATION`), `hero_level` (`0` when absent, `1..=255` = `amplifier + 1`), and `offer_count`. During the hook, call `WorldRead.trade_price_offers(mut out)` (up to `TRADE_PRICE_MAX_OFFERS = 64`, requires `.WorldRead`) to read each offer's `cost_a_hash`, `result_hash`, `base_count`, `max_stack_size`, `demand_diff`, and `special_diff`, and call `WorldWrite.trade_set_price_diff(index, diff)` to update `specialPriceDiff` (clamped so modified cost stays in `1..=max_stack_size` without 32-bit overflow). `Core.cancel_event()` is a no-op. Test offline with `marrow.sim_raise_trade_prices`, `marrow.sim_trade_price_offer`, and `marrow.sim_clear_trade_prices`.

`.BlockBreakCommitted` (`pub fn on_block_break_committed(ev: marrow.BlockBreakCommittedEvent)`, server-only, requires `.WorldRead`, `HOOK_ID_BLOCK_BREAK_COMMITTED = 1028`) is an opt-in, non-cancellable hook that fires once on the server thread after a block is actually removed, in the same tick. For player breaks, it runs at the exit of `ServerPlayerGameMode.destroyBlock` only when the block was removed (never when cancelled by `.BlockBreak`, spawn protection, adventure mode, `GameMasterBlock` checks, or `ItemStack.canDestroyBlock == false`), carrying `BLOCK_BREAK_COMMITTED_FLAG_PLAYER` (plus `CREATIVE` and `CAN_HARVEST`), `player_id`, and `held_item_hash` / `held_meta_id` captured before `ItemStack.mineBlock` can break the tool. The duplicate passive callback for the same `(dim, pos)` is suppressed, while side-effect removals at other positions (such as a torch or upper door half) still fire. For passive removals (explosions, commands, pistons, fluids), it fires where passive `EV_FLAG_COMMITTED` fires today (Marrow blocks and vanilla block entities) with `flags == 0`, `player_id == 0`, `held_item_hash == 0`, and `held_meta_id == 0`. `ev` also carries `dim`, `x`, `y`, `z`, old `state_id`, and old `block_hash` (64-byte `MBB1` payload), and the server chunk mirror is flushed before dispatch. `Core.cancel_event()` is a no-op and `.BlockBreak` stays unchanged (player breaks never carry `EV_FLAG_COMMITTED` on `.BlockBreak`). Test offline with `marrow.sim_raise_block_break_committed`.

`.ItemLost` (`pub fn on_item_lost(ev: marrow.ItemLostEvent)`, server-only, requires `.WorldRead`, `HOOK_ID_ITEM_LOST = 1029`) is an opt-in, non-cancellable hook that fires once on the server thread after a non-empty `ItemEntity` is actually removed (`isRemoved()`) for one of three permanent reasons: `ITEM_LOST_AGE` (`0`, the `age >= 6000` discard in `ItemEntity.tick`, never the empty-stack discard), `ITEM_LOST_DAMAGE` (`1`, `ItemEntity.hurtServer` when `health <= 0`, covering fire, lava, cactus, explosions, and anvils, excluding `DamageTypes.GENERIC_KILL`), or `ITEM_LOST_VOID` (`2`, `Entity.onBelowWorld`). It never fires for pickup, hopper/fox/allay extraction, stack merge, chunk unload, `/kill` (`Entity.kill`), or a mod's own `despawn`. `ev` carries `entity: ai.EntityId`, `dim`, `x`, `y`, `z`, `reason`, `thrower_hi`, `thrower_lo` (UUID MSB/LSB read from `ItemEntity.thrower` without resolving the entity, so offline throwers stay populated; `0, 0` when absent), `item_hash`, `count`, and `meta_id` (captured and interned before `ItemStack.onDestroyed` and `discard()`, matching `ItemPickupEvent` / `ItemPickupTakenEvent`; 80-byte `MIL1` payload). `Core.cancel_event()` is a no-op, and unsubscribed servers stop at `hasActiveExtHook` with zero allocation. Test offline with `marrow.sim_raise_item_lost`.

`.MonsterPreventsRest` (`pub fn on_monster_prevents_rest(ev: marrow.MonsterRestEvent) -> bool`, server-only, requires `.WorldWrite`, allowed on `side: .Server` and `side: .Both`, `HOOK_ID_MONSTER_PREVENTS_REST = 1030`) redirects `Monster.isPreventingPlayerRest(ServerLevel, Player)` inside `ServerPlayer.lambda$startSleepInBed$0` (the nearby-monster predicate of `ServerPlayer.startSleepInBed`). It runs only when a non-removed, non-synthetic `ServerPlayer` tries to sleep (zero-allocation fast path when unsubscribed), calls vanilla `monster.isPreventingPlayerRest` first (preserving subclass overrides such as `ZombifiedPiglin`), and leaves all other sleep checks untouched. `ev` carries `monster: ai.EntityId`, `player_id: u32`, and `prevents: bool` (24-byte `MMR1` payload). Multiple subscribed mods chain in topological slot order, and a trapping mod leaves `prevents` unchanged (`Core.cancel_event()` is ignored). Test offline with `marrow.sim_raise_monster_prevents_rest`.

`.BlockRandomTick` (`pub fn on_block_random_tick(ev: marrow.BlockRandomTickEvent)`, server-only, requires `.WorldWrite`, `HOOK_ID_BLOCK_RANDOM_TICK = 1031`) and `WorldWrite.set_random_tick_rate(block_hash, rate)` / `WorldWrite.random_tick_watch(block_hash, watch)` redirect `BlockState.randomTick` inside `ServerLevel.tickChunk` only (leaving `FluidState.randomTick`, bonemeal, and `WorldWrite.random_tick_block` untouched). Rates (`0.0..=1.0`, `1.0` removes) multiply across slots and roll on the host with zero mod calls (`0.0` skips immediately). `.BlockRandomTick` fires only for watched blocks that pass the rate roll, and only to slots watching `ev.block_hash` (40-byte `MBR1` payload: `dim`, `x`, `y`, `z`, `block_hash`, `state_id`); call `Core.cancel_event()` to skip `randomTick`. Rules are per-world (register in `on_world_load` or a server hook; cleared on slot disable/quarantine/unload, before world load, server stop, pack swap, and uninstall) and bounded to `1024` per slot and `4096` global. Test offline with `marrow.sim_random_tick_rate`, `marrow.sim_random_tick_is_watched`, and `marrow.sim_raise_block_random_tick`.

`.ItemAction` is sent on the server when a player uses an item that a mod registered, or uses a mod entity. Vanilla items, such as a snowball, do not trigger it. A use on a block that no mod handles is sent a second time as a use in the air, with `face` `255`, `block_state_id` `0`, and the block position of the player.

> [!WARNING] SimHost-only hooks on 26.4.1
> When a manifest declares a hook that its target host does not dispatch yet, `marrow fuse` and `marrow check` emit a non-fatal warning naming the mod, hook list, and Minecraft version. Offline `SimHost` tests keep working, and all new live host-hook wiring targets the `latest` track (`26.4.1`).

## 2. @Inject and cancellation {#inject-and-cancel}

Subscribe to `.BlockBreak`, `.BlockPlace`, or `.BlockInteract` in `marrow.blood` instead of targeting `ServerPlayerGameMode.destroyBlock` with a fragile `CallbackInfoReturnable`. Every mod subscribed to the hook runs in deterministic topological order with zero `MixinApplyError` risk. To react to a block click only after every `.BlockInteract` mod allowed it and vanilla accepted it (for example opening the other half of a double door), subscribe to `.BlockInteractCommitted` instead.

:::compare
```java label=Mixin
@Mixin(ServerPlayerGameMode.class)
public class ProtectMixin {
    @Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true)
    private void onBreak(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (pos.getY() < 0 && pos.getX() == 0 && pos.getZ() == 0) {
            cir.setReturnValue(false);
        }
    }
}
```

```blood label=Marrow
namespace protect

/// Returns true when the block coordinate is protected from breaking.
pub fn should_cancel_break(x: i32, y: i32, z: i32) -> bool {
    y < 0i32 && x == 0i32 && z == 0i32
}

/// Cancels protected breaks in the zero-argument .BlockBreak hook.
pub fn on_block_break() needs { marrow.Core } {
    let ev: marrow.EventContext = marrow.Core.event_context()
    if should_cancel_break(ev.x, ev.y, ev.z) {
        marrow.Core.log(marrow.LogLevel.Warn, "blocked break at (${ev.x}, ${ev.y}, ${ev.z})")
        marrow.Core.cancel_event()
    }
}
```
:::

## 3. @ModifyVariable and @Redirect: fog tint and camera {#fog-and-overrides}

Common render tweaks do not need a `@Redirect`. For fog color, Marrow exposes the runtime `fog.rgba` override (`0` leaves vanilla fog untouched) without mods naming any `FogRenderer` method. For camera zoom or freecam, call `marrow.Gpu.set_fov` and `marrow.Gpu.set_camera`.

:::compare
```java label=Mixin
@Mixin(FogRenderer.class)
public class FogMixin {
    @Inject(method = "computeFogColor", at = @At("RETURN"))
    private static void tintFog(CallbackInfo ci) {
        RenderSystem.setShaderFogColor(0.56f, 0.18f, 0.10f);
    }
}
```

```sh label=Marrow title="POST /config"
# Set a deep ember fog tint via the loopback agent (or marrow_set_config).
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod).
# Pass "0" to restore vanilla fog; FogRenderer fast-paths when alpha is 0.
curl -sf -X POST "http://127.0.0.1:$PORT/config" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"key":"fog.rgba","value":"0x8F2D1AFF"}'
```
:::

```blood title="In Marrow (Blood): read fog.rgba and adjust FOV without Mixin"
namespace optic

/// Reads the active fog override and sets a 2.5x zoom FOV scale.
pub fn apply_optics(zooming: bool) -> str needs { marrow.Core, marrow.Gpu } {
    let scale: f32 = if zooming { 0.4f32 } else { 1.0f32 }
    marrow.Gpu.set_fov(scale)
    marrow.Core.cfg_get_str("fog.rgba", "0")
}
```

## 4. @Accessor to explicit capabilities {#accessors-and-caps}

A Mixin `@Accessor` lets any mod silently poke private fields in `Minecraft` or `Player`. In Marrow, every function declares the exact services it reads or mutates in `needs { ... }`, and `marrow.blood` declares the matching engine `caps` (`.Render`, `.WorldRead`, `.WorldWrite`, `.Input`, `.Hud`, `.Assets`, `.Net`, `.Gen`, `.Machine`, `.Host`, `.InputWrite`, `.MenuWrite`, `.Save`, `.Audio`, `.Mic`, `.Files`, `.Cache`). Privileged OS capabilities (`.Fs`, `.NetRaw`, `.Process`) are never inherited through dependencies; only a user's root pack can grant them.

## 5. Proxy classes and VirtualPack {#proxies-and-virtualpack}

You do not need bytecode mixins to inject custom blocks, items, or assets into vanilla registries:

- `MarrowBlock`, `MarrowItem`, `MarrowBlockItem`, and `MarrowEntity` are direct-compiled typed classes in `com.marrow.mc264`, registered before registry freeze from your `MCNT` table (including `Block.BLOCK_STATE_REGISTRY` and `Item.BY_BLOCK`) without a `BlockEntity`.
- `VirtualPackV2` (wrapped by `MarrowPackResources`) attaches to vanilla's `PackRepository` and serves `assets/<ns>/...` and `data/<ns>/...` straight out of `SECT_ASSET_VFS` in your memory-mapped `.clot` image (`12.26 ns` lookup) with path-traversal guards.

## 6. Per-mod trap isolation {#trap-isolation}

When a Mixin throws inside a tick or render loop, the whole JVM crashes and stack traces tangle multiple mods together. Every Marrow mod call runs behind Blood's automatic trap boundary. One or two traps log a structured report to `GET /logs` and finish the frame. **Three traps inside 60 seconds** quarantine just that mod slot so the rest of the pack keeps running smoothly. Fix the bug, save, and `marrow dev` brings the slot right back online.

## 7. What if the hook you need does not exist yet? {#missing-hook}

> [!WARNING] Add one canonical hook instead of monkey-patching
> If your mod genuinely needs a Minecraft touchpoint outside the 56 existing hooks, do not bolt on an ad-hoc bytecode patch or third-party Mixin loader. Add **one** canonical hook to unified `host-core` under `host/src/` (`marrow-agent-core.jar`), assign the next free bit (`56..63`) in `packages/core/wire` and `packages/core/manifest`, and expose any payload through the 17-service capability-split SDK v3 (864 opcodes). Every mod gets the same conflict-free contract, and `host/` absorbs future Minecraft update churn once for everyone.
