package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared binary codecs and constants for {@code MBX1} v1 extended block metadata,
 * the 16-byte {@code EventHit} mailbox, the 16 KiB {@code MLM1} v1
 * {@code HOOK_LOOT_MODIFY} mailbox, {@code CMD_DROP_BLOCK_LOOT}, and synchronous
 * FFM {@code host_call} opcodes.
 */
public final class HostCallCodec {
    private HostCallCodec() {}

    // --- Canonical CFG_HOST_SYNC_CALL (marrow.host_sync_call) reserved opcode ranges ---
    // Internal runtime (marrow.dll) <-> host (marrow-agent-core.jar) IDs, NOT mod-facing OP_*.
    // Enforced across Java and Blood by SyncOpRegistryTest; keep ranges strictly disjoint:
    //   1..49    PlayerOpsCodec     (1..2 player ops, 3..6 XP orb/entity data, 7..12 entity inspect, 13..19 bee/nav/anger, 20..30 world/SNBT/item/shape/menu/container/team ops, 31 open menu, 32 spawn entity NBT, 33 player set game mode, 34 entity eye height, 35 player use block, 36 player respawn, 37 villager info, 38 villager restock, 39 entity effects ex, 40 entity drop timer, 41 entity block state, 42 zombie villager converting, 43 zombie villager conversion ticks, 44 entity pose info, 45 copper golem weather state, 46 copper golem is waxed, 47 mannequin description, 48 player save, 49 player place from slot; full)
    //   50..99   Container ops      (PublishedSlotTable 50..54 published container slots, DetachedContainerCodec 55..58 detached container open/poll/close/signal; 59..99 reserved)
    //   100..199 HostCallCodec      (101..103 block ops, 104..113 port/BE ops, 114..119 craft/block extras, 120..122 RWE1 redstone wire, 123..129 BE NBT/builder ops/enchant filter, 130..133 collision policy/blast res/slot clear, 134..142 server automation/fluids, 143..144 comparator/block flag override, 145..150 crop/item-query/stonecutting ops, 151 dynamic block shape, 152..154 custom features, 155..163 telemetry/inspect/fluid info, 164 entity carrier, 165..168 animal breeding/explosion detonate, 169 chunk block entities, 170 entity bind home, 171 block type collision policy, 172 entity set age, 173 chunk ticket, 174 entity play ambient sound, 175 container name, 176 entity panic, 177 block lid set, 178 campfire info, 179 block destroy info, 180 sign is waxed, 181 trial spawner cooldown ticks, 182 client clip, 183 comparator output signal, 184 block properties, 185 client pick info, 186 client block render stack, 187 player debug permissions, 188 block loot table, 189 entity loot table, 190 command block preview, 191 entity has pending loot, 192 player inventory transfer, 193 player give, 194 enchantment allow items, 195 enchantment allow pair, 196 furnace award experience, 197 anger piglins, 198 block placement state ex, 199 player menu data; full)
    //   200..299 DebugScreenCodec   (200..210 client-only F3 debug screen & options, 211..212 clipboard, 213..214 chat input; 215..299 reserved)
    //   300..399 WearablesCodec     (300..304 client wearables/mount, 305..314 attrs/traits/equip/trigger/dispense/trait-scalar, 315 client held-item tint, 316 attr base value, 317 client slot tint, 318 client held-item texture, 319 first-person item offset; 320 first-person arm offset, 321 attachment transform batch update; 322..399 reserved)
    //   400..499 ClientVfxCodec     (400..409 client particles/filter/tint/events/weather/wind, 410..413 heightmap/climate/visual/item-attr, 414..418 client world-block/block-scene, 419 client particle wind field, 420 client weather lean, 421 block tint batch, 422 world entity draw, 423 entity glow overrides, 424 client entity events, 425 client sound events, 426 entity age ticks, 427 entity hidden overrides, 428 sky override, 429 entity invisible overrides, 430 hurt tilt, 431 entity hitboxes, 432 tooltip offset, 433 entity use item show, 434 entity name tag set hidden, 435..436 block scene draw posed/home; 437 set blocks hidden; 438 client explosions, 439..440 entity texture/layers set; 441 block scene block entity, 442 tooltip max width, 443 client damage source pos, 444..445 watch/read animated blocks, 446 entity name tag set suffix; 447 set fire overlay, 448 ui map; 449 set void darkness suppress, 450 tooltip set position, 451 screen backdrop, 452 hotbar selection offset, 453 tooltip set colors; 454 set view bobbing; 455 set own name tag; 456 set name tag style; 457 set lightmap night vision; 458 entity preview intern; 459 world entity draw ex; 460..499 reserved)
    //   500..599 CombatEntityCodec  (500..510 cooking/default-snbt/explode/projectiles/attack-strength/start-use/anvil/use-state/potions, 511..516 entity-save-nbt/tick-be/entity-flags/entity-target/air-supply/break-speed-mult, 517 entity-set-size, 518..527 xp-reward/brewing/potion-effects/biome-mobs/fireworks/shear/roll-loot/enchant-random/destroy-progress/spin-attack, 528 entity-set-custom-name; 529 entity-navigation; 530 firework-burst; 531 entity-owner; 532..533 trade-price-offers/set-price-diff; 536 player-add-xp-ex; 537..538 villager-roll-offers/set-offers; 539 entity-placement; 540 entity-set-melee; 541 open-player-inventory; 542 arrow-color; 543..544 chat-message-text/set; 545 villager-release-pois; 546 entity-max-health; 547 player-score; 548 grindstone-set-result; 549 entity-allied; 550 projectile-watch; 551..557 riding-pos/parts/leash/local-player/fuse/set-sounds/minecart-max-speed; 558 crit-set; 559 entity-can-take-effect; 560..561 entity-frozen-ticks/set; 562 explosion-target-removed; 563 entity-fire-ticks; 564..599 reserved for entity/combat/projectile/brewing ops)
    //   600..699 ClientMediaCodec   (600..620 client media/capture/canvas/potion tint/narrate/drop-held/movement-held/sprite-require/use-block/item-marks/show-toast/sound-watch/music-delay/music-state/keep-break-progress; 627 dig-block; 650..651 lectern get/set; rest reserved)
    //   700..799 WorldGenCodec      (700..706 staged chunk-gen, column sampling, structure refs, world spawn, staged reads/loot/spawner, 707 set biome, 708 set sign text, 709 structures at, 710 world spawn, 711 set structure spacing, 712 set structure enabled, 713 set structure salt, 714 write chunk biomes, 715 dim worldgen info, 716 dim worldgen json, 717 feature get blocks, 718 set structure entry enabled; 719 block outline boxes, 720..721 structure find/poll, 722 set structure exclusions, 723..724 reserve/reserved generation cells, 725 write chunk sections batch, 726 write chunk biomes batch; 727..799 reserved)
    //   800..899 Command ops        (CommandResults 800..804 exec_cmd_req reserve/release/take/clear-slot/clear-all, CommandSuggestions 805..808 set/clear-slot/clear-all/clear-server; 809..899 reserved)
    //   900..999 ServerPolicyCodec  (900..943 assigned, 944 command_arg_entities; 945..999 reserved)
    //   1000+    Unassigned (allocate a new 100-wide block here before adding constants)
    public static final int HC_BLOCK_OPS_BASE = 100;
    public static final int HC_BLOCK_OPS_END = 199;
    public static final int HC_BLOCK_PLACEMENT_STATE = 101;
    public static final int HC_PLACE_BLOCK_AS = 102;
    public static final int HC_BLOCK_TOOL_CHECK = 103;
    public static final int HC_PORT_INFO = 104;
    public static final int HC_CONTAINER_INFO = 105;
    public static final int HC_CONTAINER_SLOT_GET = 106;
    public static final int HC_CONTAINER_SLOT_NAME = 107;
    public static final int HC_BLOCK_ENTITY_INFO = 108;
    public static final int HC_BEACON_LEVEL = 109;
    public static final int HC_REDSTONE_SIGNAL = 110;
    public static final int HC_STORAGE_TRANSFER_EX = 111;
    public static final int HC_REDSTONE_SET_SIDED = 112;
    public static final int HC_MOD_ITEM_PORT_MARK = 113;
    public static final int HC_MATCH_CRAFTING = 114;
    public static final int HC_APPLY_BONEMEAL = 115;
    public static final int HC_SET_BLOCK_MINING = 116;
    public static final int HC_SET_BLOCK_FLAGS = 117;
    public static final int HC_LEVEL_EVENT = 118;
    public static final int HC_SET_BLOCK_IMITATE = 119;
    public static final int HC_REDSTONE_WIRE_PROBE_BOX = 120;
    public static final int HC_REDSTONE_WIRE_PROBE_BATCH = 121;
    public static final int HC_REDSTONE_WIRE_SET_MODE = 122;
    public static final int HC_BLOCK_ENTITY_NBT_GET = 123;
    public static final int HC_BLOCK_ENTITY_NBT_SET = 124;
    public static final int HC_BLOCK_CAN_SURVIVE = 125;
    public static final int HC_BLOCK_STATE_TRANSFORM = 126;
    public static final int HC_BLOCK_UPDATE_SHAPE = 127;
    public static final int HC_ROLL_BLOCK_LOOT = 128;
    public static final int HC_ITEM_SET_ENCHANT_FILTER = 129;
    public static final int HC_SET_COLLISION_POLICY = 130;
    public static final int HC_SET_BLOCK_COLLISION_POLICY = 131;
    public static final int HC_SET_BLOCK_BLAST_RESISTANCE = 132;
    public static final int HC_BLOCK_POLICY_CLEAR_SLOT = 133;
    public static final int HC_BLOCK_TOOL_CHECK_FOR = 134;
    public static final int HC_FLUID_TO_BLOCK = 135;
    public static final int HC_SYNTHETIC_PLAYER_ACT = 136;
    public static final int HC_APPLY_DAMAGE_EX = 137;
    public static final int HC_PLAYER_ENDER_CHEST_TRANSFER = 138;
    public static final int HC_BLOCK_SPAWN_AFTER_BREAK = 139;
    public static final int HC_ENTITY_TELEPORT = 140;
    public static final int HC_FLUID_PICKUP_BLOCK = 141;
    public static final int HC_FLUID_PLACE_BLOCK = 142;
    public static final int HC_COMPARATOR_SIGNAL = 143;
    public static final int HC_SET_BLOCK_FLAG_OVERRIDE = 144;
    public static final int HC_ITEM_FUEL_INFO = 145;
    public static final int HC_ENCHANTMENT_CHECK = 146;
    public static final int HC_ITEM_CRAFT_PROPS = 147;
    public static final int HC_MATCH_STONECUTTING = 148;
    public static final int HC_RANDOM_TICK_BLOCK = 149;
    public static final int HC_APPLY_BONEMEAL_EX = 150;
    public static final int HC_SET_BLOCK_SHAPE = 151;
    public static final int HC_FEATURE_GET_BLOCK = 152;
    public static final int HC_FEATURE_SET_BLOCK = 153;
    public static final int HC_PLACE_FEATURE = 154;

    // --- Per-position dynamic multi-AABB block shapes (HC_SET_BLOCK_SHAPE / MBS1_BLOCK_SHAPE_SET) ---
    public static final int BLOCK_SHAPE_CH_OUTLINE = 1 << 0;
    public static final int BLOCK_SHAPE_CH_COLLISION = 1 << 1;
    public static final int BLOCK_SHAPE_CH_RAYCAST = 1 << 2;
    public static final int BLOCK_SHAPE_CH_ALL =
        BLOCK_SHAPE_CH_OUTLINE | BLOCK_SHAPE_CH_COLLISION | BLOCK_SHAPE_CH_RAYCAST;
    public static final int BLOCK_SHAPE_CH_MASK = BLOCK_SHAPE_CH_ALL;
    public static final int BLOCK_SHAPE_BOX_BYTES = 12;
    public static final int BLOCK_SHAPE_MAX_BOXES = 32;
    public static final int BLOCK_SHAPE_MIN_COORD = -32;
    public static final int BLOCK_SHAPE_MAX_COORD = 96;
    public static final int BLOCK_SHAPE_MAX_ENTRIES = 65_536;

    public static final int HC_ANIMAL_CAN_BREED_WITH = 165;
    public static final int HC_ANIMAL_SET_IN_LOVE = 166;
    public static final int HC_EXPLOSION_TARGETS = 167;
    public static final int HC_EXPLOSION_REMOVE = 168;

    // --- .ExplosionDetonate constants ---
    public static final int EXPLOSION_TARGET_BLOCKS = 0;
    public static final int EXPLOSION_TARGET_ENTITIES = 1;
    /** {@code MEX1} {@code interaction}: {@code Explosion.BlockInteraction.KEEP}. */
    public static final int EXPLOSION_KEEP = 0;
    /** {@code MEX1} {@code interaction}: {@code Explosion.BlockInteraction.DESTROY}. */
    public static final int EXPLOSION_DESTROY = 1;
    /** {@code MEX1} {@code interaction}: {@code Explosion.BlockInteraction.DESTROY_WITH_DECAY}. */
    public static final int EXPLOSION_DESTROY_WITH_DECAY = 2;
    /** {@code MEX1} {@code interaction}: {@code Explosion.BlockInteraction.TRIGGER_BLOCK}. */
    public static final int EXPLOSION_TRIGGER = 3;
    public static final int EXPLOSION_MAX_BLOCKS = 4096;
    public static final int EXPLOSION_MAX_ENTITIES = 512;
    public static final int EXPLOSION_TARGETS_PAGE_MAX = 256;
    public static final int EXPLOSION_REMOVE_BATCH_MAX = 512;

    // --- Crop growth, item craft-property, enchantment, and stonecutting constants ---
    public static final int BONEMEAL_FORCE_SUCCESS = 1 << 0;
    public static final int BONEMEAL_GROW_TREE = 1 << 1;
    public static final int BONEMEAL_ALLOW_MARROW = 1 << 2;
    public static final int BONEMEAL_FLAGS_MASK =
        BONEMEAL_FORCE_SUCCESS | BONEMEAL_GROW_TREE | BONEMEAL_ALLOW_MARROW;
    public static final int ITEM_CRAFT_PROPS_HDR_BYTES = 48;
    public static final int ITEM_CRAFT_PROPS_MAX_REPAIR = 256;
    public static final int MATCH_STONECUTTING_MAX_OUT = 128;
    /** Maximum active {@code marrow:custom_crafting} recipe hashes returned by {@link #HC_MATCH_CRAFTING}. */
    public static final int MATCH_CRAFTING_MAX_CUSTOM_RECIPES = RecipeBookCodec.MAX_RECIPES;
    /** Header size in bytes for an unmatched {@link #HC_MATCH_CRAFTING} response. */
    public static final int MATCH_CRAFTING_UNMATCHED_HDR_BYTES = 16;
    /** {@link #HC_MATCH_CRAFTING} request flag ({@code in[6]}): skip scanning custom recipe hashes on vanilla miss. */
    public static final int MATCH_CRAFTING_REQ_VANILLA_ONLY = 1 << 0;
    /** {@link #HC_MATCH_CRAFTING} request flag ({@code in[6]}): skip vanilla match and return active custom hashes only. */
    public static final int MATCH_CRAFTING_REQ_CUSTOM_ONLY = 1 << 1;
    /** {@link #HC_MATCH_CRAFTING} request flag ({@code in[6]}): caller retries with a larger buffer below the hard cap. */
    public static final int MATCH_CRAFTING_REQ_WILL_GROW = 1 << 2;
    /** {@link #HC_MATCH_CRAFTING} request flag ({@code in[6]}), alone: only fill the default remainders of the grid. */
    public static final int MATCH_CRAFTING_REQ_DEFAULT_REMAINDERS = 1 << 3;
    /** Bitmask of valid {@link #HC_MATCH_CRAFTING} request flags in {@code in[6]}. */
    public static final int MATCH_CRAFTING_REQ_FLAGS_MASK =
        MATCH_CRAFTING_REQ_VANILLA_ONLY | MATCH_CRAFTING_REQ_CUSTOM_ONLY | MATCH_CRAFTING_REQ_WILL_GROW
            | MATCH_CRAFTING_REQ_DEFAULT_REMAINDERS;
    /** {@link #HC_MATCH_CRAFTING} unmatched response flag ({@code out[1]}): {@code total_active > written}. */
    public static final int MATCH_CRAFTING_RESP_TRUNCATED = 1 << 0;
    /** {@link #HC_MATCH_CRAFTING} unmatched response flag ({@code out[1]}): {@code total_active > MATCH_CRAFTING_MAX_CUSTOM_RECIPES}. */
    public static final int MATCH_CRAFTING_RESP_CAP_EXCEEDED = 1 << 1;
    /** {@link #HC_MATCH_CRAFTING} unmatched response flag ({@code out[1]}): the grid holds a tool that wears down. */
    public static final int MATCH_CRAFTING_RESP_CRAFT_DAMAGE = 1 << 2;
    /** Bitmask of valid {@link #HC_MATCH_CRAFTING} unmatched response flags in {@code out[1]}. */
    public static final int MATCH_CRAFTING_RESP_FLAGS_MASK =
        MATCH_CRAFTING_RESP_TRUNCATED | MATCH_CRAFTING_RESP_CAP_EXCEEDED | MATCH_CRAFTING_RESP_CRAFT_DAMAGE;
    public static final int RANDOM_TICK_MAX_PER_SLOT = 512;
    public static final int RANDOM_TICK_MAX_PER_TICK = 2048;
    public static final int DEFERRED_CROP_OP_MAX = 1024;
    public static final int HC_ENTITY_SOUNDS = 155;
    public static final int HC_ENTITY_CONTAINER_SLOTS = 156;
    public static final int HC_WORLD_TELEMETRY = 157;
    public static final int HC_ITEM_META_EX = 158;
    public static final int HC_ITEM_DESTROY_SPEED = 159;
    public static final int HC_ITEM_COMPONENTS_SNBT = 160;
    public static final int HC_ITEM_TOOLTIP_LINES_SERVER = 161;
    public static final int HC_BLOCK_POSSIBLE_PROPS = 162;
    public static final int HC_FLUID_INFO = 163;
    public static final int HC_ENTITY_SET_CARRIER = 164;
    public static final int HC_BLOCK_ENTITIES = 169;
    /** Bind or unbind a vanilla {@code Creaking} to an {@code MBLX_HI_CREAKING_HEART} {@code MarrowBlock}. */
    public static final int HC_ENTITY_BIND_HOME = 170;
    /** Bind, replace, or clear a per-block-type default selective collision policy. */
    public static final int HC_SET_BLOCK_TYPE_COLLISION_POLICY = 171;
    /** Set a live {@code AgeableMob}'s growing or breeding age in ticks ({@code 12 B -> 1 B}). */
    public static final int HC_ENTITY_SET_AGE = 172;
    /** Acquire, extend, or release a temporary non-persistent chunk loading ticket ({@code 24 B -> 1 B}). */
    public static final int HC_CHUNK_TICKET = 173;
    /** Play a live {@code Mob}'s own ambient sound via {@code Mob.playAmbientSound()} ({@code 8 B -> 1 B}). */
    public static final int HC_ENTITY_PLAY_AMBIENT_SOUND = 174;
    /** Read the plain-text custom name of a loaded vanilla container ({@code 16 B -> 1 B | 5 + len B}). */
    public static final int HC_CONTAINER_NAME = 175;
    /** Exact request byte length for {@link #HC_CONTAINER_NAME} ({@code dim, x, y, z: i32}). */
    public static final int CONTAINER_NAME_REQ_WIRE_BYTES = 16;
    /** Maximum retained UTF-8 byte length for {@link #HC_CONTAINER_NAME} (truncated on a code-point boundary). */
    public static final int CONTAINER_NAME_MAX_BYTES = 512;
    /** Start or refresh vanilla panic AI on a live {@code PathfinderMob} without damage ({@code 20 B -> 1 B}). */
    public static final int HC_ENTITY_PANIC = 176;
    /** Exact request byte length for {@link #HC_ENTITY_PANIC} ({@code entity:u64, attacker:u64, ticks:i32}). */
    public static final int ENTITY_PANIC_REQ_WIRE_BYTES = 20;
    /** Maximum panic duration in server ticks accepted by {@link #HC_ENTITY_PANIC} ({@code 1..=1200}). */
    public static final int ENTITY_PANIC_MAX_TICKS = 1_200;
    /** Maximum concurrently tracked active {@link #HC_ENTITY_PANIC} entities on a server. */
    public static final int ENTITY_PANIC_MAX_TRACKED = 4_096;

    /** Returns {@code true} when {@code ticks} satisfies {@link #HC_ENTITY_PANIC} bounds ({@code 1..=1200}). */
    public static boolean isValidEntityPanicTicks(int ticks) {
        return ticks >= 1 && ticks <= ENTITY_PANIC_MAX_TICKS;
    }
    /** Open or close the animated lid of a loaded chest, shulker box, or ender chest ({@code 17 B -> 1 B}). */
    public static final int HC_BLOCK_LID_SET = 177;
    /** Exact request byte length for {@link #HC_BLOCK_LID_SET} ({@code dim, x, y, z: i32}, {@code open: u8}). */
    public static final int BLOCK_LID_SET_REQ_WIRE_BYTES = 17;
    /** Read a loaded normal or soul campfire's 4 slots and cooking timers ({@code 16 B -> 1 B | 129 B}). */
    public static final int HC_CAMPFIRE_INFO = 178;
    /** Number of item slots on a vanilla {@code CampfireBlockEntity}. */
    public static final int CAMPFIRE_SLOTS = 4;
    /** Exact request byte length for {@link #HC_CAMPFIRE_INFO} ({@code dim, x, y, z: i32}). */
    public static final int CAMPFIRE_INFO_REQ_WIRE_BYTES = 16;
    /** Exact wire byte length of one {@link #HC_CAMPFIRE_INFO} slot ({@code StackHandle} 24 B + 2 x {@code i32}). */
    public static final int CAMPFIRE_SLOT_WIRE_BYTES = 32;
    /** Exact present response byte length for {@link #HC_CAMPFIRE_INFO} ({@code 1 + 4 * 32}). */
    public static final int CAMPFIRE_INFO_RESP_WIRE_BYTES = 1 + CAMPFIRE_SLOTS * CAMPFIRE_SLOT_WIRE_BYTES;
    /**
     * Common (server and client thread), read-only: evaluate vanilla
     * {@code Player.blockActionRestricted(level, pos, gameType)} and
     * {@code BlockState.getDestroyProgress(player, level, pos)} for a loaded block without
     * loading chunks, exposing NBT, or mutating world state ({@code 20 B -> 1 B | 10 B}).
     */
    public static final int HC_BLOCK_DESTROY_INFO = 179;
    /** Exact request byte length for {@link #HC_BLOCK_DESTROY_INFO} ({@code player_id: u32, dim/x/y/z: i32}). */
    public static final int BLOCK_DESTROY_INFO_REQ_WIRE_BYTES = 20;
    /**
     * Exact present response byte length for {@link #HC_BLOCK_DESTROY_INFO}
     * ({@code present: u8 = 1, flags: u8, state_id: u32, destroy_progress: f32} LE).
     */
    public static final int BLOCK_DESTROY_INFO_RESP_WIRE_BYTES = 10;
    /** {@link #HC_BLOCK_DESTROY_INFO} flag bit 0: {@code Player.blockActionRestricted} is {@code true}. */
    public static final int BLOCK_DESTROY_FLAG_RESTRICTED = 1 << 0;
    /** {@link #HC_BLOCK_DESTROY_INFO} flag bit 1: {@code BlockState.getDestroyProgress} is {@code <= 0} or {@code NaN}. */
    public static final int BLOCK_DESTROY_FLAG_NONPOSITIVE = 1 << 1;
    /** Common (server and client thread), read-only: read {@code SignBlockEntity.isWaxed()} (including hanging signs) ({@code 16 B -> 1 B | 2 B}). */
    public static final int HC_SIGN_IS_WAXED = 180;
    /** Exact request byte length for {@link #HC_SIGN_IS_WAXED} ({@code dim, x, y, z: i32}). */
    public static final int SIGN_IS_WAXED_REQ_WIRE_BYTES = 16;
    /** Exact present response byte length for {@link #HC_SIGN_IS_WAXED} ({@code present:u8=1, waxed:u8=0|1}). */
    public static final int SIGN_IS_WAXED_RESP_WIRE_BYTES = 2;
    /** Read a loaded trial spawner's remaining cooldown ticks ({@code 16 B -> 1 B | 5 B}). */
    public static final int HC_TRIAL_SPAWNER_COOLDOWN_TICKS = 181;
    /** Exact request byte length for {@link #HC_TRIAL_SPAWNER_COOLDOWN_TICKS} ({@code dim, x, y, z: i32}). */
    public static final int TRIAL_SPAWNER_COOLDOWN_TICKS_REQ_WIRE_BYTES = 16;
    /** Exact present response byte length for {@link #HC_TRIAL_SPAWNER_COOLDOWN_TICKS} ({@code 1: u8, ticks: i32} LE). */
    public static final int TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES = 5;
    /**
     * Client-only, read-only: clip a ray against the active {@code ClientLevel} using the current
     * camera entity's {@code CollisionContext} and actual {@code FluidState.getShape} geometry,
     * bounded to {@link #CLIENT_CLIP_MAX_DIST} and loaded chunks only ({@code 54 B -> 1 B | 43 B}).
     */
    public static final int HC_CLIENT_CLIP = 182;
    /**
     * Exact request byte length for {@link #HC_CLIENT_CLIP}
     * ({@code origin: 3*f64, dir: 3*f64, max_dist: f32, block_mode: u8, fluid_mode: u8} LE).
     */
    public static final int CLIENT_CLIP_REQ_WIRE_BYTES = 54;
    /**
     * Exact present response byte length for {@link #HC_CLIENT_CLIP}
     * ({@code present: u8 = 1, flags: u8, face: u8, x/y/z: i32, state_id: u32, pos: 3*f64} LE).
     */
    public static final int CLIENT_CLIP_RESP_WIRE_BYTES = 43;
    /** {@link #HC_CLIENT_CLIP} block mode selecting {@code ClipContext.Block.COLLIDER}. */
    public static final int CLIP_BLOCK_COLLIDER = 0;
    /** {@link #HC_CLIENT_CLIP} block mode selecting {@code ClipContext.Block.OUTLINE}. */
    public static final int CLIP_BLOCK_OUTLINE = 1;
    /** {@link #HC_CLIENT_CLIP} fluid mode selecting {@code ClipContext.Fluid.NONE}. */
    public static final int CLIP_FLUID_NONE = 0;
    /** {@link #HC_CLIENT_CLIP} fluid mode selecting {@code ClipContext.Fluid.SOURCE_ONLY}. */
    public static final int CLIP_FLUID_SOURCE_ONLY = 1;
    /** {@link #HC_CLIENT_CLIP} fluid mode selecting {@code ClipContext.Fluid.ANY}. */
    public static final int CLIP_FLUID_ANY = 2;
    /** {@link #HC_CLIENT_CLIP} response flag bit 0: ray struck a block or fluid shape. */
    public static final int CLIENT_CLIP_FLAG_HIT = 1 << 0;
    /** {@link #HC_CLIENT_CLIP} response flag bit 1: fluid shape hit was strictly closer than block shape hit. */
    public static final int CLIENT_CLIP_FLAG_FLUID = 1 << 1;
    /** {@link #HC_CLIENT_CLIP} response flag bit 2: {@code BlockHitResult.isInside()} is {@code true}. */
    public static final int CLIENT_CLIP_FLAG_INSIDE = 1 << 2;
    /** Canonical {@code prim.FACE_NONE} sentinel encoded on {@link #HC_CLIENT_CLIP} misses. */
    public static final int CLIENT_CLIP_FACE_NONE = 255;
    /**
     * Maximum ray distance in blocks for {@link #HC_CLIENT_CLIP}, matching vanilla's
     * {@code minecraft:block_interaction_range} attribute maximum. Larger finite positive
     * distances are clamped to this bound.
     */
    public static final float CLIENT_CLIP_MAX_DIST = 64.0f;
    /** Exclusive horizontal world-bound magnitude for {@link #HC_CLIENT_CLIP} origins ({@code [-30_000_000, 30_000_000)}). */
    public static final double CLIENT_CLIP_MAX_HORIZ_COORD = 30_000_000.0d;
    /** Inclusive vertical magnitude bound for {@link #HC_CLIENT_CLIP} origins ({@code [-20_000_000, 20_000_000]}). */
    public static final double CLIENT_CLIP_MAX_ABS_Y = 20_000_000.0d;
    /** Server-only, read-only: read a loaded {@code ComparatorBlockEntity}'s stored output signal ({@code 16 B -> 1 B | 2 B}). */
    public static final int HC_COMPARATOR_OUTPUT_SIGNAL = 183;
    /** Exact request byte length for {@link #HC_COMPARATOR_OUTPUT_SIGNAL} ({@code dim, x, y, z: i32}). */
    public static final int COMPARATOR_OUTPUT_SIGNAL_REQ_WIRE_BYTES = 16;
    /** Exact present response byte length for {@link #HC_COMPARATOR_OUTPUT_SIGNAL} ({@code present:u8=1, signal:u8=0..=15}). */
    public static final int COMPARATOR_OUTPUT_SIGNAL_RESP_WIRE_BYTES = 2;
    /** Maximum redstone output signal returned by {@link #HC_COMPARATOR_OUTPUT_SIGNAL}. */
    public static final int COMPARATOR_OUTPUT_SIGNAL_MAX = 15;

    /** Returns {@code true} when {@code blockMode} and {@code fluidMode} are valid {@link #HC_CLIENT_CLIP} modes. */
    public static boolean isValidClientClipModes(int blockMode, int fluidMode) {
        return (blockMode == CLIP_BLOCK_COLLIDER || blockMode == CLIP_BLOCK_OUTLINE)
            && (fluidMode == CLIP_FLUID_NONE || fluidMode == CLIP_FLUID_SOURCE_ONLY || fluidMode == CLIP_FLUID_ANY);
    }

    /**
     * Returns {@code true} when {@code (origin, dir, maxDist)} are finite, {@code origin} lies
     * within {@link #CLIENT_CLIP_MAX_HORIZ_COORD} horizontally and {@link #CLIENT_CLIP_MAX_ABS_Y}
     * vertically, {@code dir} is non-zero, and {@code maxDist > 0.0f}.
     */
    public static boolean isValidClientClipRay(
        double ox, double oy, double oz,
        double dx, double dy, double dz,
        float maxDist
    ) {
        if (!Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)
            || !Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)
            || !Float.isFinite(maxDist) || !(maxDist > 0.0f)) {
            return false;
        }
        if (ox < -CLIENT_CLIP_MAX_HORIZ_COORD || ox >= CLIENT_CLIP_MAX_HORIZ_COORD
            || oz < -CLIENT_CLIP_MAX_HORIZ_COORD || oz >= CLIENT_CLIP_MAX_HORIZ_COORD
            || oy < -CLIENT_CLIP_MAX_ABS_Y || oy > CLIENT_CLIP_MAX_ABS_Y) {
            return false;
        }
        return dx != 0.0d || dy != 0.0d || dz != 0.0d;
    }

    /**
     * Encodes a present 43-byte clean-miss {@link #HC_CLIENT_CLIP} response into
     * {@code dst[off..off+cap)} ({@code present = 1, flags = 0, face = 255}, remaining bytes zero).
     */
    public static int encodeClientClipMiss(byte[] dst, int off, int cap) {
        if (dst == null || off < 0 || cap < 0 || off > dst.length - cap) {
            return HC_ERR_BAD_ARG;
        }
        if (cap < CLIENT_CLIP_RESP_WIRE_BYTES) {
            return HC_ERR_TOO_SMALL;
        }
        java.util.Arrays.fill(dst, off, off + CLIENT_CLIP_RESP_WIRE_BYTES, (byte) 0);
        dst[off] = 1;
        dst[off + 2] = (byte) CLIENT_CLIP_FACE_NONE;
        return CLIENT_CLIP_RESP_WIRE_BYTES;
    }

    /**
     * Encodes a present 43-byte hit {@link #HC_CLIENT_CLIP} response into
     * {@code dst[off..off+cap)}. Rejects non-finite hit coordinates or invalid {@code face} values
     * (outside {@code 0..=5} and {@link #CLIENT_CLIP_FACE_NONE}), folds {@code -0.0d} to
     * {@code +0.0d}, and writes reserved flag bits {@code 3..7} as {@code 0}.
     */
    public static int encodeClientClipHit(
        byte[] dst, int off, int cap,
        boolean isFluid, boolean inside, int face,
        int x, int y, int z, int stateId,
        double hx, double hy, double hz
    ) {
        if (dst == null || off < 0 || cap < 0 || off > dst.length - cap) {
            return HC_ERR_BAD_ARG;
        }
        if (cap < CLIENT_CLIP_RESP_WIRE_BYTES) {
            return HC_ERR_TOO_SMALL;
        }
        if ((face < 0 || face > 5) && face != CLIENT_CLIP_FACE_NONE) {
            return HC_ERR_BAD_ARG;
        }
        if (!Double.isFinite(hx) || !Double.isFinite(hy) || !Double.isFinite(hz)) {
            return HC_ERR_BAD_ARG;
        }
        int flags = CLIENT_CLIP_FLAG_HIT
            | (isFluid ? CLIENT_CLIP_FLAG_FLUID : 0)
            | (inside ? CLIENT_CLIP_FLAG_INSIDE : 0);
        dst[off] = 1;
        dst[off + 1] = (byte) flags;
        dst[off + 2] = (byte) face;
        putLe32(dst, off + 3, x);
        putLe32(dst, off + 7, y);
        putLe32(dst, off + 11, z);
        putLe32(dst, off + 15, stateId);
        putLe64(dst, off + 19, Double.doubleToRawLongBits(hx == 0.0d ? 0.0d : hx));
        putLe64(dst, off + 27, Double.doubleToRawLongBits(hy == 0.0d ? 0.0d : hy));
        putLe64(dst, off + 35, Double.doubleToRawLongBits(hz == 0.0d ? 0.0d : hz));
        return CLIENT_CLIP_RESP_WIRE_BYTES;
    }

    /**
     * Encodes a present 10-byte {@link #HC_BLOCK_DESTROY_INFO} response into
     * {@code dst[off..off+cap)}. Positive finite values and {@link Float#POSITIVE_INFINITY}
     * (zero-hardness blocks with positive mining speed) are preserved; {@code NaN}, {@code -0.0f},
     * and negative values are folded to {@code +0.0f} with {@link #BLOCK_DESTROY_FLAG_NONPOSITIVE}
     * set. Reserved flag bits {@code 2..7} are written as {@code 0}.
     */
    public static int encodeBlockDestroyInfo(
        byte[] dst, int off, int cap, int stateId, float rawProgress, boolean restricted
    ) {
        if (dst == null || off < 0 || cap < 0 || off > dst.length - cap) {
            return HC_ERR_BAD_ARG;
        }
        if (cap < BLOCK_DESTROY_INFO_RESP_WIRE_BYTES) {
            return HC_ERR_TOO_SMALL;
        }
        boolean positive = !Float.isNaN(rawProgress) && rawProgress > 0.0f;
        int progressBits = positive ? Float.floatToRawIntBits(rawProgress) : 0;
        int flags = (restricted ? BLOCK_DESTROY_FLAG_RESTRICTED : 0)
            | (positive ? 0 : BLOCK_DESTROY_FLAG_NONPOSITIVE);
        dst[off] = 1;
        dst[off + 1] = (byte) flags;
        putLe32(dst, off + 2, stateId);
        putLe32(dst, off + 6, progressBits);
        return BLOCK_DESTROY_INFO_RESP_WIRE_BYTES;
    }
    /**
     * Common (server and client), read-only: read a block state's base
     * {@code BlockBehaviour.Properties} values ({@code destroy_time}, {@code explosion_resistance},
     * {@code jump_factor}, {@code speed_factor}) and {@code FireBlock} odds ({@code ignite_odds},
     * {@code burn_odds}) by numeric {@code Block.BLOCK_STATE_REGISTRY} ID with zero chunk reads,
     * zero reflection, and zero world mutation ({@code 4 B -> 1 B | 25 B}).
     */
    public static final int HC_BLOCK_PROPERTIES = 184;
    /** Exact request byte length for {@link #HC_BLOCK_PROPERTIES} ({@code state_id: u32} LE). */
    public static final int BLOCK_PROPERTIES_REQ_WIRE_BYTES = 4;
    /**
     * Exact present response byte length for {@link #HC_BLOCK_PROPERTIES}
     * ({@code present: u8 = 1, destroy_time: f32, explosion_resistance: f32, jump_factor: f32,
     * speed_factor: f32, ignite_odds: i32, burn_odds: i32} LE).
     */
    public static final int BLOCK_PROPERTIES_RESP_WIRE_BYTES = 25;

    /**
     * Encodes a present 25-byte {@link #HC_BLOCK_PROPERTIES} response into
     * {@code dst[off..off+cap)}. Preserves zero, positive, and negative finite floats (such as
     * {@code -1.0f} for unbreakable blocks), folds {@code -0.0f} to {@code +0.0f}, and rejects
     * non-finite floats with {@link #HC_ERR_BAD_ARG}.
     */
    public static int encodeBlockProperties(
        byte[] dst, int off, int cap,
        float destroyTime, float explosionResistance,
        float jumpFactor, float speedFactor,
        int igniteOdds, int burnOdds
    ) {
        if (dst == null || off < 0 || cap < 0 || off > dst.length - cap) {
            return HC_ERR_BAD_ARG;
        }
        if (cap < BLOCK_PROPERTIES_RESP_WIRE_BYTES) {
            return HC_ERR_TOO_SMALL;
        }
        if (!Float.isFinite(destroyTime) || !Float.isFinite(explosionResistance)
            || !Float.isFinite(jumpFactor) || !Float.isFinite(speedFactor)) {
            return HC_ERR_BAD_ARG;
        }
        dst[off] = 1;
        putLe32(dst, off + 1, Float.floatToRawIntBits(destroyTime == 0.0f ? 0.0f : destroyTime));
        putLe32(dst, off + 5, Float.floatToRawIntBits(explosionResistance == 0.0f ? 0.0f : explosionResistance));
        putLe32(dst, off + 9, Float.floatToRawIntBits(jumpFactor == 0.0f ? 0.0f : jumpFactor));
        putLe32(dst, off + 13, Float.floatToRawIntBits(speedFactor == 0.0f ? 0.0f : speedFactor));
        putLe32(dst, off + 17, igniteOdds);
        putLe32(dst, off + 21, burnOdds);
        return BLOCK_PROPERTIES_RESP_WIRE_BYTES;
    }

    /**
     * Client-only, read-only: read the active client's vanilla {@code Minecraft.hitResult} kind
     * (distinguishing missing/{@code null} from {@code HitResult.Type.MISS}), its finite
     * world-space location when present, and the current camera entity's interpolated eye position
     * and view vector at {@code DeltaTracker.getGameTimeDeltaPartialTick(true)}
     * ({@code 0 B -> 1 B | 79 B}).
     */
    public static final int HC_CLIENT_PICK_INFO = 185;
    /** Exact request byte length for {@link #HC_CLIENT_PICK_INFO} (empty request). */
    public static final int CLIENT_PICK_INFO_REQ_WIRE_BYTES = 0;
    /**
     * Exact present response byte length for {@link #HC_CLIENT_PICK_INFO}
     * ({@code present: u8 = 1, flags: u8, hit_kind: u8, partial_tick: f32, hit_pos: 3*f64,
     * eye_pos: 3*f64, view_dir: 3*f64} LE).
     */
    public static final int CLIENT_PICK_INFO_RESP_WIRE_BYTES = 79;
    /** {@link #HC_CLIENT_PICK_INFO} hit kind: {@code Minecraft.hitResult == null} or invalidated across world change. */
    public static final int CLIENT_PICK_NONE = 0;
    /** {@link #HC_CLIENT_PICK_INFO} hit kind: {@code HitResult.Type.MISS}. */
    public static final int CLIENT_PICK_MISS = 1;
    /** {@link #HC_CLIENT_PICK_INFO} hit kind: {@code HitResult.Type.BLOCK}. */
    public static final int CLIENT_PICK_BLOCK = 2;
    /** {@link #HC_CLIENT_PICK_INFO} hit kind: {@code HitResult.Type.ENTITY}. */
    public static final int CLIENT_PICK_ENTITY = 3;
    /** {@link #HC_CLIENT_PICK_INFO} response flag bit 0: {@code hit_pos} carries a finite {@code HitResult.getLocation()}. */
    public static final int CLIENT_PICK_FLAG_HAS_HIT_POS = 1 << 0;

    /** Returns {@code true} when {@code hitKind} is a valid {@link #HC_CLIENT_PICK_INFO} kind ({@code 0..=3}). */
    public static boolean isValidClientPickKind(int hitKind) {
        return hitKind >= CLIENT_PICK_NONE && hitKind <= CLIENT_PICK_ENTITY;
    }

    /**
     * Encodes a present 79-byte {@link #HC_CLIENT_PICK_INFO} response into
     * {@code dst[off..off+cap)}. Rejects invalid {@code hitKind} or non-finite
     * {@code partialTick}, {@code eyePos}, or {@code viewDir} with {@link #HC_ERR_BAD_ARG}.
     * When {@code hitKind == CLIENT_PICK_NONE}, {@code !hasHitPos}, or any {@code hitPos}
     * coordinate is non-finite, clears {@link #CLIENT_PICK_FLAG_HAS_HIT_POS} and writes
     * {@code (0.0, 0.0, 0.0)} for {@code hitPos}. Folds {@code -0.0} to {@code +0.0} and writes
     * reserved flag bits {@code 1..7} as {@code 0}.
     */
    public static int encodeClientPickInfo(
        byte[] dst, int off, int cap,
        int hitKind, boolean hasHitPos, float partialTick,
        double hx, double hy, double hz,
        double ex, double ey, double ez,
        double vx, double vy, double vz
    ) {
        if (dst == null || off < 0 || cap < 0 || off > dst.length - cap) {
            return HC_ERR_BAD_ARG;
        }
        if (cap < CLIENT_PICK_INFO_RESP_WIRE_BYTES) {
            return HC_ERR_TOO_SMALL;
        }
        if (!isValidClientPickKind(hitKind)
            || !Float.isFinite(partialTick)
            || !Double.isFinite(ex) || !Double.isFinite(ey) || !Double.isFinite(ez)
            || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
            return HC_ERR_BAD_ARG;
        }
        boolean emitHitPos = hitKind != CLIENT_PICK_NONE
            && hasHitPos
            && Double.isFinite(hx) && Double.isFinite(hy) && Double.isFinite(hz);
        dst[off] = 1;
        dst[off + 1] = (byte) (emitHitPos ? CLIENT_PICK_FLAG_HAS_HIT_POS : 0);
        dst[off + 2] = (byte) hitKind;
        putLe32(dst, off + 3, Float.floatToRawIntBits(partialTick == 0.0f ? 0.0f : partialTick));
        putLe64(dst, off + 7, emitHitPos ? Double.doubleToRawLongBits(hx == 0.0d ? 0.0d : hx) : 0L);
        putLe64(dst, off + 15, emitHitPos ? Double.doubleToRawLongBits(hy == 0.0d ? 0.0d : hy) : 0L);
        putLe64(dst, off + 23, emitHitPos ? Double.doubleToRawLongBits(hz == 0.0d ? 0.0d : hz) : 0L);
        putLe64(dst, off + 31, Double.doubleToRawLongBits(ex == 0.0d ? 0.0d : ex));
        putLe64(dst, off + 39, Double.doubleToRawLongBits(ey == 0.0d ? 0.0d : ey));
        putLe64(dst, off + 47, Double.doubleToRawLongBits(ez == 0.0d ? 0.0d : ez));
        putLe64(dst, off + 55, Double.doubleToRawLongBits(vx == 0.0d ? 0.0d : vx));
        putLe64(dst, off + 63, Double.doubleToRawLongBits(vy == 0.0d ? 0.0d : vy));
        putLe64(dst, off + 71, Double.doubleToRawLongBits(vz == 0.0d ? 0.0d : vz));
        return CLIENT_PICK_INFO_RESP_WIRE_BYTES;
    }

    /**
     * Client-only, read-only: return the picked-stack item identity and an opaque, world-scoped
     * UI render handle for a loaded {@code DecoratedPotBlockEntity} or {@code SkullBlockEntity}
     * at {@code (x, y, z)} in the active {@code ClientLevel}, keeping strictly visual rendering
     * components with zero chunk loads, zero server queries, zero reflection, and zero
     * {@code ProfileResolver} network lookups ({@code 12 B -> 1 B | 23 B}).
     */
    public static final int HC_CLIENT_BLOCK_RENDER_STACK = 186;
    /** Exact request byte length for {@link #HC_CLIENT_BLOCK_RENDER_STACK} ({@code x, y, z: i32} LE). */
    public static final int CLIENT_RENDER_STACK_REQ_WIRE_BYTES = 12;
    /**
     * Exact present response byte length for {@link #HC_CLIENT_BLOCK_RENDER_STACK}
     * ({@code present: u8 = 1, kind: u8, flags: u8, state_id: u32, item_hash: u64,
     * render_key: u64} LE).
     */
    public static final int CLIENT_RENDER_STACK_RESP_WIRE_BYTES = 23;
    /** {@link #HC_CLIENT_BLOCK_RENDER_STACK} kind: {@code DecoratedPotBlock} / {@code DecoratedPotBlockEntity}. */
    public static final int CLIENT_RENDER_STACK_DECORATED_POT = 1;
    /** {@link #HC_CLIENT_BLOCK_RENDER_STACK} kind: {@code AbstractSkullBlock} / {@code SkullBlockEntity}. */
    public static final int CLIENT_RENDER_STACK_SKULL = 2;
    /** {@link #HC_CLIENT_BLOCK_RENDER_STACK} response flag bit 0: non-default visible component attached. */
    public static final int CLIENT_RENDER_STACK_FLAG_HAS_APPEARANCE = 1 << 0;
    /** Upper 24-bit mask selecting the opaque {@code ClientRenderStack.render_key} tag. */
    public static final long CLIENT_RENDER_STACK_KEY_TAG_MASK = 0xFFFF_FF00_0000_0000L;
    /**
     * Upper 24-bit tag for opaque {@code ClientRenderStack.render_key} handles. Top nibble is
     * {@code 0xF} (outside {@code ResourceKind} {@code 0..7}) so handles are never parsed as
     * {@code ResourceKey}s or routed through {@link ComponentInternBridge}.
     */
    public static final long CLIENT_RENDER_STACK_KEY_TAG = 0xF04D_5200_0000_0000L;
    /** Bit shift of the 20-bit world generation inside {@code ClientRenderStack.render_key}. */
    public static final int CLIENT_RENDER_STACK_KEY_GEN_SHIFT = 20;
    /** 20-bit mask (and maximum non-zero value) for {@code render_key} generation and sequence fields. */
    public static final int CLIENT_RENDER_STACK_KEY_FIELD_MASK = 0x000F_FFFF;
    /** Maximum live deduplicated client render-stack handles retained per world (LRU-evicted). */
    public static final int CLIENT_RENDER_STACK_MAX_ENTRIES = 512;
    /** Exclusive horizontal world-bound magnitude for {@link #HC_CLIENT_BLOCK_RENDER_STACK} ({@code [-30_000_000, 30_000_000)}). */
    public static final int CLIENT_RENDER_STACK_MAX_HORIZ_COORD = 30_000_000;
    /** Inclusive vertical magnitude bound for {@link #HC_CLIENT_BLOCK_RENDER_STACK} ({@code [-20_000_000, 20_000_000]}). */
    public static final int CLIENT_RENDER_STACK_MAX_ABS_Y = 20_000_000;

    /** Returns {@code true} when {@code key} carries the opaque client render-stack tag and non-zero generation and sequence. */
    public static boolean isClientRenderStackKey(long key) {
        return (key & CLIENT_RENDER_STACK_KEY_TAG_MASK) == CLIENT_RENDER_STACK_KEY_TAG
            && ((key >>> CLIENT_RENDER_STACK_KEY_GEN_SHIFT) & CLIENT_RENDER_STACK_KEY_FIELD_MASK) != 0L
            && (key & CLIENT_RENDER_STACK_KEY_FIELD_MASK) != 0L;
    }

    /** Packs a validated 20-bit {@code generation} and {@code seq} into an opaque client render-stack key. */
    public static long packClientRenderStackKey(int generation, int seq) {
        if (generation <= 0 || generation > CLIENT_RENDER_STACK_KEY_FIELD_MASK
            || seq <= 0 || seq > CLIENT_RENDER_STACK_KEY_FIELD_MASK) {
            return 0L;
        }
        return CLIENT_RENDER_STACK_KEY_TAG
            | ((long) generation << CLIENT_RENDER_STACK_KEY_GEN_SHIFT)
            | (long) seq;
    }

    /** Returns {@code true} when {@code kind} is a valid {@link #HC_CLIENT_BLOCK_RENDER_STACK} kind. */
    public static boolean isValidClientRenderStackKind(int kind) {
        return kind == CLIENT_RENDER_STACK_DECORATED_POT || kind == CLIENT_RENDER_STACK_SKULL;
    }

    /** Returns {@code true} when {@code (x, y, z)} lies inside {@link #HC_CLIENT_BLOCK_RENDER_STACK} coordinate bounds. */
    public static boolean isValidClientRenderStackPos(int x, int y, int z) {
        return x >= -CLIENT_RENDER_STACK_MAX_HORIZ_COORD && x < CLIENT_RENDER_STACK_MAX_HORIZ_COORD
            && z >= -CLIENT_RENDER_STACK_MAX_HORIZ_COORD && z < CLIENT_RENDER_STACK_MAX_HORIZ_COORD
            && y >= -CLIENT_RENDER_STACK_MAX_ABS_Y && y <= CLIENT_RENDER_STACK_MAX_ABS_Y;
    }

    /**
     * Encodes a present 23-byte {@link #HC_CLIENT_BLOCK_RENDER_STACK} response into
     * {@code dst[off..off+cap)}. Rejects invalid {@code kind}, non-positive {@code stateId},
     * zero {@code itemHash}, or invalid {@code renderKey} with {@link #HC_ERR_BAD_ARG}.
     */
    public static int encodeClientRenderStack(
        byte[] dst, int off, int cap,
        int kind, boolean hasAppearance, int stateId, long itemHash, long renderKey
    ) {
        if (dst == null || off < 0 || cap < 0 || off > dst.length - cap) {
            return HC_ERR_BAD_ARG;
        }
        if (cap < CLIENT_RENDER_STACK_RESP_WIRE_BYTES) {
            return HC_ERR_TOO_SMALL;
        }
        if (!isValidClientRenderStackKind(kind)
            || stateId <= 0
            || itemHash == 0L
            || !isClientRenderStackKey(renderKey)) {
            return HC_ERR_BAD_ARG;
        }
        dst[off] = 1;
        dst[off + 1] = (byte) kind;
        dst[off + 2] = (byte) (hasAppearance ? CLIENT_RENDER_STACK_FLAG_HAS_APPEARANCE : 0);
        putLe32(dst, off + 3, stateId);
        putLe64(dst, off + 7, itemHash);
        putLe64(dst, off + 15, renderKey);
        return CLIENT_RENDER_STACK_RESP_WIRE_BYTES;
    }

    /**
     * Common (server and client thread), read-only: read a player's distinct vanilla debug
     * inspection permission predicates ({@code Permissions.COMMANDS_GAMEMASTER} and
     * {@code Player.canUseGameMasterBlocks()}) ({@code 4 B -> 1 B | 2 B}). On client threads this
     * reads strictly the local player as an advisory UI hint and never authorizes a server read.
     */
    public static final int HC_PLAYER_DEBUG_PERMISSIONS = 187;
    /** Exact request byte length for {@link #HC_PLAYER_DEBUG_PERMISSIONS} ({@code player_id: u32} LE). */
    public static final int PLAYER_DEBUG_PERMISSIONS_REQ_WIRE_BYTES = 4;
    /** Exact present response byte length for {@link #HC_PLAYER_DEBUG_PERMISSIONS} ({@code present:u8=1, flags:u8}). */
    public static final int PLAYER_DEBUG_PERMISSIONS_RESP_WIRE_BYTES = 2;
    /** {@link #HC_PLAYER_DEBUG_PERMISSIONS} flag bit 0: {@code hasPermission(Permissions.COMMANDS_GAMEMASTER)}. */
    public static final int DEBUG_PERM_FLAG_COMMANDS_GAMEMASTER = 1 << 0;
    /** {@link #HC_PLAYER_DEBUG_PERMISSIONS} flag bit 1: {@code Player.canUseGameMasterBlocks()}. */
    public static final int DEBUG_PERM_FLAG_GAME_MASTER_BLOCKS = 1 << 1;

    /**
     * Server-only, read-only, permission-gated ({@code Permissions.COMMANDS_GAMEMASTER}): read a
     * single loaded {@code RandomizableContainer} block entity's unopened loot table identifier and
     * signed 64-bit seed without opening it or combining double-chest halves ({@code 20 B -> 1 B | 13+len B}).
     */
    public static final int HC_BLOCK_LOOT_TABLE = 188;
    /** Exact request byte length for {@link #HC_BLOCK_LOOT_TABLE} ({@code player_id: u32, dim/x/y/z: i32} LE). */
    public static final int BLOCK_LOOT_TABLE_REQ_WIRE_BYTES = 20;
    /** Present header byte length for {@link #HC_BLOCK_LOOT_TABLE} ({@code present:u8=1, seed:i64, id_len:u32} LE). */
    public static final int BLOCK_LOOT_TABLE_HDR_WIRE_BYTES = 13;
    /** Maximum UTF-8 byte length accepted for a loot table identifier in {@link #HC_BLOCK_LOOT_TABLE} and {@link #HC_ENTITY_LOOT_TABLE}. */
    public static final int DEBUG_LOOT_TABLE_ID_MAX_BYTES = 512;
    /** Maximum present response byte length for {@link #HC_BLOCK_LOOT_TABLE} ({@code 13 + 512}). */
    public static final int BLOCK_LOOT_TABLE_MAX_RESP_WIRE_BYTES =
        BLOCK_LOOT_TABLE_HDR_WIRE_BYTES + DEBUG_LOOT_TABLE_ID_MAX_BYTES;

    /**
     * Server-only, read-only, permission-gated ({@code Permissions.COMMANDS_GAMEMASTER}): read a
     * loaded, visible entity's {@code Entity.getLootTable()} identifier ({@code 12 B -> 1 B | 5+len B}).
     */
    public static final int HC_ENTITY_LOOT_TABLE = 189;
    /** Exact request byte length for {@link #HC_ENTITY_LOOT_TABLE} ({@code player_id: u32, entity: u64} LE). */
    public static final int ENTITY_LOOT_TABLE_REQ_WIRE_BYTES = 12;
    /** Present header byte length for {@link #HC_ENTITY_LOOT_TABLE} ({@code present:u8=1, id_len:u32} LE). */
    public static final int ENTITY_LOOT_TABLE_HDR_WIRE_BYTES = 5;
    /** Maximum present response byte length for {@link #HC_ENTITY_LOOT_TABLE} ({@code 5 + 512}). */
    public static final int ENTITY_LOOT_TABLE_MAX_RESP_WIRE_BYTES =
        ENTITY_LOOT_TABLE_HDR_WIRE_BYTES + DEBUG_LOOT_TABLE_ID_MAX_BYTES;

    /**
     * Server-only, read-only, permission-gated ({@code Player.canUseGameMasterBlocks()}): read a
     * bounded plain preview of a loaded {@code CommandBlockEntity}'s command string
     * ({@code 20 B -> 1 B | 5+len B}).
     */
    public static final int HC_COMMAND_BLOCK_PREVIEW = 190;
    /** Exact request byte length for {@link #HC_COMMAND_BLOCK_PREVIEW} ({@code player_id: u32, dim/x/y/z: i32} LE). */
    public static final int COMMAND_BLOCK_PREVIEW_REQ_WIRE_BYTES = 20;
    /** Present header byte length for {@link #HC_COMMAND_BLOCK_PREVIEW} ({@code present:u8=1, len:u32} LE). */
    public static final int COMMAND_BLOCK_PREVIEW_HDR_WIRE_BYTES = 5;
    /** Maximum Java UTF-16 code units kept by {@link #formatCommandBlockPreview(String)}. */
    public static final int COMMAND_BLOCK_PREVIEW_MAX_UTF16 = 40;
    /** Prefix Java UTF-16 code units kept before {@code "..."} when truncating a command over 40 units. */
    public static final int COMMAND_BLOCK_PREVIEW_PREFIX_UTF16 = 37;
    /**
     * Maximum UTF-8 byte length of a formatted command block preview ({@code 40 * 3 = 120}; BMP
     * code units take at most 3 UTF-8 bytes and surrogate pairs take 4 bytes per 2 UTF-16 units).
     */
    public static final int COMMAND_BLOCK_PREVIEW_MAX_BYTES = 120;
    /** Maximum present response byte length for {@link #HC_COMMAND_BLOCK_PREVIEW} ({@code 5 + 120}). */
    public static final int COMMAND_BLOCK_PREVIEW_MAX_RESP_WIRE_BYTES =
        COMMAND_BLOCK_PREVIEW_HDR_WIRE_BYTES + COMMAND_BLOCK_PREVIEW_MAX_BYTES;

    /**
     * Exclusive maximum eye-to-target-AABB distance in blocks enforced by server-side debug
     * inspection reads ({@link #HC_BLOCK_LOOT_TABLE}, {@link #HC_ENTITY_LOOT_TABLE},
     * {@link #HC_COMMAND_BLOCK_PREVIEW}), matching {@link #CLIENT_CLIP_MAX_DIST} and vanilla's
     * {@code minecraft:block_interaction_range} attribute maximum.
     */
    public static final double DEBUG_INSPECT_MAX_REACH = 64.0d;

    /**
     * Formats a command block string into a bounded plain preview: strings of at most 40 Java
     * UTF-16 code units are returned unchanged (including {@code ""}); longer strings are cut to
     * the first 37 UTF-16 code units (or 36 if index 36/37 splits a surrogate pair) plus
     * {@code "..."}. Returns {@code null} when {@code command} is {@code null}.
     */
    public static String formatCommandBlockPreview(String command) {
        if (command == null) {
            return null;
        }
        if (command.length() <= COMMAND_BLOCK_PREVIEW_MAX_UTF16) {
            return command;
        }
        int cut = COMMAND_BLOCK_PREVIEW_PREFIX_UTF16;
        if (Character.isHighSurrogate(command.charAt(cut - 1))
            && Character.isLowSurrogate(command.charAt(cut))) {
            cut--;
        }
        return command.substring(0, cut) + "...";
    }

    /** Encodes a present 2-byte {@link #HC_PLAYER_DEBUG_PERMISSIONS} response into {@code out}. */
    public static int encodeDebugPermissions(
        byte[] out, int outCap, boolean commandsGamemaster, boolean gameMasterBlocks
    ) {
        if (out == null || outCap < PLAYER_DEBUG_PERMISSIONS_RESP_WIRE_BYTES || out.length < outCap) {
            return HC_ERR_TOO_SMALL;
        }
        int flags = (commandsGamemaster ? DEBUG_PERM_FLAG_COMMANDS_GAMEMASTER : 0)
            | (gameMasterBlocks ? DEBUG_PERM_FLAG_GAME_MASTER_BLOCKS : 0);
        out[0] = 1;
        out[1] = (byte) flags;
        return PLAYER_DEBUG_PERMISSIONS_RESP_WIRE_BYTES;
    }

    /**
     * Encodes an {@link #HC_BLOCK_LOOT_TABLE} response into {@code out}: {@code 0} (1 B) when
     * {@code id} is null, empty, or exceeds {@link #DEBUG_LOOT_TABLE_ID_MAX_BYTES} UTF-8 bytes;
     * otherwise {@code 1, seed:i64, id_len:u32, id_utf8[id_len]} LE.
     */
    public static int encodeBlockLootTable(byte[] out, int outCap, String id, long seed) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HC_ERR_TOO_SMALL;
        }
        if (id == null || id.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        byte[] utf8 = id.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (utf8.length == 0 || utf8.length > DEBUG_LOOT_TABLE_ID_MAX_BYTES) {
            out[0] = 0;
            return 1;
        }
        int need = BLOCK_LOOT_TABLE_HDR_WIRE_BYTES + utf8.length;
        if (outCap < need) {
            return HC_ERR_TOO_SMALL;
        }
        out[0] = 1;
        putLe64(out, 1, seed);
        putLe32(out, 9, utf8.length);
        System.arraycopy(utf8, 0, out, BLOCK_LOOT_TABLE_HDR_WIRE_BYTES, utf8.length);
        return need;
    }

    /**
     * Encodes an {@link #HC_ENTITY_LOOT_TABLE} response into {@code out}: {@code 0} (1 B) when
     * {@code id} is null, empty, or exceeds {@link #DEBUG_LOOT_TABLE_ID_MAX_BYTES} UTF-8 bytes;
     * otherwise {@code 1, id_len:u32, id_utf8[id_len]} LE.
     */
    public static int encodeEntityLootTable(byte[] out, int outCap, String id) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HC_ERR_TOO_SMALL;
        }
        if (id == null || id.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        byte[] utf8 = id.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (utf8.length == 0 || utf8.length > DEBUG_LOOT_TABLE_ID_MAX_BYTES) {
            out[0] = 0;
            return 1;
        }
        int need = ENTITY_LOOT_TABLE_HDR_WIRE_BYTES + utf8.length;
        if (outCap < need) {
            return HC_ERR_TOO_SMALL;
        }
        out[0] = 1;
        putLe32(out, 1, utf8.length);
        System.arraycopy(utf8, 0, out, ENTITY_LOOT_TABLE_HDR_WIRE_BYTES, utf8.length);
        return need;
    }

    /**
     * Encodes an {@link #HC_COMMAND_BLOCK_PREVIEW} response into {@code out}: {@code 0} (1 B) when
     * {@code command} is null; otherwise {@code 1, len:u32, utf8[len]} LE for
     * {@link #formatCommandBlockPreview(String)} (preserving empty {@code ""} as 5 B).
     */
    public static int encodeCommandBlockPreview(byte[] out, int outCap, String command) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HC_ERR_TOO_SMALL;
        }
        String preview = formatCommandBlockPreview(command);
        if (preview == null) {
            out[0] = 0;
            return 1;
        }
        byte[] utf8 = preview.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (utf8.length > COMMAND_BLOCK_PREVIEW_MAX_BYTES) {
            out[0] = 0;
            return 1;
        }
        int need = COMMAND_BLOCK_PREVIEW_HDR_WIRE_BYTES + utf8.length;
        if (outCap < need) {
            return HC_ERR_TOO_SMALL;
        }
        out[0] = 1;
        putLe32(out, 1, utf8.length);
        if (utf8.length > 0) {
            System.arraycopy(utf8, 0, out, COMMAND_BLOCK_PREVIEW_HDR_WIRE_BYTES, utf8.length);
        }
        return need;
    }

    /**
     * Server-only, read-only (not gated on {@code COMMANDS_GAMEMASTER}): report whether a loaded
     * {@code ContainerEntity} (for example a chest minecart or chest boat) has an unopened container
     * loot table ({@code getContainerLootTable() != null}), without exposing its ID or seed,
     * unpacking loot, or reading backing slots ({@code 8 B -> 1 B | 2 B}).
     */
    public static final int HC_ENTITY_HAS_PENDING_LOOT = 191;
    /** Exact request byte length for {@link #HC_ENTITY_HAS_PENDING_LOOT} ({@code entity: u64} LE). */
    public static final int ENTITY_HAS_PENDING_LOOT_REQ_WIRE_BYTES = 8;
    /** Exact present response byte length for {@link #HC_ENTITY_HAS_PENDING_LOOT} ({@code present:u8=1, pending:u8=0|1}). */
    public static final int ENTITY_HAS_PENDING_LOOT_RESP_WIRE_BYTES = 2;

    /** Encodes a present 2-byte {@link #HC_ENTITY_HAS_PENDING_LOOT} response into {@code out}. */
    public static int encodeEntityHasPendingLoot(byte[] out, int outCap, boolean pending) {
        if (out == null || outCap < ENTITY_HAS_PENDING_LOOT_RESP_WIRE_BYTES || out.length < outCap) {
            return HC_ERR_TOO_SMALL;
        }
        out[0] = 1;
        out[1] = (byte) (pending ? 1 : 0);
        return ENTITY_HAS_PENDING_LOOT_RESP_WIRE_BYTES;
    }

    /**
     * Server-only, mutating: atomic {@code MCP1}-preserving insert/extract on a live connected
     * {@code ServerPlayer}'s inventory ({@code 0..=35}, offhand {@code 40}, or
     * {@link #STORAGE_SLOT_ANY}; {@code 32 B -> 8 B} signed {@code moved: i64} LE).
     */
    public static final int HC_PLAYER_INVENTORY_TRANSFER = 192;
    /** Exact request byte length for {@link #HC_PLAYER_INVENTORY_TRANSFER}. */
    public static final int PLAYER_INV_TRANSFER_REQ_WIRE_BYTES = 32;
    /** Exact response byte length for {@link #HC_PLAYER_INVENTORY_TRANSFER} ({@code moved: i64} LE). */
    public static final int PLAYER_INV_TRANSFER_RESP_WIRE_BYTES = 8;
    /** Number of main player inventory slots ({@code 0..=8} hotbar, {@code 9..=35} main). */
    public static final int PLAYER_INV_MAIN_SLOTS = 36;
    /** Vanilla player inventory offhand slot index ({@code 40}). */
    public static final int PLAYER_INV_SLOT_OFFHAND = 40;
    /** Maximum per-slot stack size enforced by vanilla {@code Container.getMaxStackSize()} ({@code 99}). */
    public static final int PLAYER_INV_MAX_STACK_SIZE = 99;

    /**
     * Server-only, mutating: insert {@code count} of {@code (item_hash, meta_id)} into a live
     * connected {@code ServerPlayer}'s inventory in vanilla order and drop any remainder at the
     * player with {@code setNoPickUpDelay()} and {@code setTarget(player.getUUID())}
     * ({@code 20 B -> 1 B} {@code ok: u8}).
     */
    public static final int HC_PLAYER_GIVE = 193;
    /** Exact request byte length for {@link #HC_PLAYER_GIVE} ({@code player_id:u32, count:u32, item_hash:u64, meta_id:u32}). */
    public static final int PLAYER_GIVE_REQ_WIRE_BYTES = 20;
    /** Exact response byte length for {@link #HC_PLAYER_GIVE} ({@code ok: u8}). */
    public static final int PLAYER_GIVE_RESP_WIRE_BYTES = 1;
    /** Maximum number of full item stacks accepted by one {@link #HC_PLAYER_GIVE} call (matches vanilla {@code GiveCommand.MAX_ALLOWED_ITEMSTACKS}). */
    public static final int PLAYER_GIVE_MAX_STACKS = 100;
    /** Hard upper bound on {@link #HC_PLAYER_GIVE} {@code count} ({@code 99 * 100 = 9900}). */
    public static final int PLAYER_GIVE_MAX_COUNT = PLAYER_INV_MAX_STACK_SIZE * PLAYER_GIVE_MAX_STACKS;

    /**
     * Returns {@code true} when {@code slot} is accepted by {@link #HC_PLAYER_INVENTORY_TRANSFER}
     * ({@code 0..=35}, offhand {@code 40}, carried cursor slot
     * {@link PlayerInvSync#PLAYER_CARRIED_SLOT} ({@code 41}), or {@link #STORAGE_SLOT_ANY};
     * rejects armor {@code 36..=39} and {@code 42+}).
     */
    public static boolean isValidPlayerInvTransferSlot(int slot) {
        return slot == STORAGE_SLOT_ANY
            || (slot >= 0 && slot < PLAYER_INV_MAIN_SLOTS)
            || slot == PLAYER_INV_SLOT_OFFHAND
            || slot == PlayerInvSync.PLAYER_CARRIED_SLOT;
    }

    /**
     * Returns {@code true} when unsigned {@code count} is in
     * {@code 1..=(min(maxStackSize, 99) * PLAYER_GIVE_MAX_STACKS)} (overflow-safe).
     */
    public static boolean isValidPlayerGiveCount(long count, int maxStackSize) {
        if (count <= 0L || maxStackSize <= 0) {
            return false;
        }
        int clamped = Math.min(maxStackSize, PLAYER_INV_MAX_STACK_SIZE);
        return count <= (long) clamped * PLAYER_GIVE_MAX_STACKS;
    }

    /**
     * Server-only, mutating: set or clear one mod slot's runtime rule allowing an enchantment on
     * an item or item tag ({@code 24 B -> 1 B}).
     */
    public static final int HC_ENCHANTMENT_ALLOW_ITEMS = 194;
    /** Exact host-call request byte length for {@link #HC_ENCHANTMENT_ALLOW_ITEMS} ({@code slot:u32, ench:u64, target:u64, flags:u32}). */
    public static final int ENCHANT_ALLOW_ITEMS_HC_REQ_BYTES = 24;
    /**
     * Server-only, mutating: set or clear one mod slot's symmetric runtime rule allowing two
     * distinct enchantments to be combined ({@code 24 B -> 1 B}).
     */
    public static final int HC_ENCHANTMENT_ALLOW_PAIR = 195;
    /** Exact host-call request byte length for {@link #HC_ENCHANTMENT_ALLOW_PAIR} ({@code slot:u32, ench_a:u64, ench_b:u64, allow:u8, pad[3]}). */
    public static final int ENCHANT_ALLOW_PAIR_HC_REQ_BYTES = 24;

    /**
     * Server-only, mutating: award a loaded {@code AbstractFurnaceBlockEntity}'s stored smelting
     * experience and used recipes to a live connected {@code ServerPlayer} in the same dimension,
     * then call {@code setChanged()} ({@code 20 B -> 1 B} {@code ok: u8}).
     */
    public static final int HC_FURNACE_AWARD_EXPERIENCE = 196;
    /** Exact request byte length for {@link #HC_FURNACE_AWARD_EXPERIENCE} ({@code dim:i32, x:i32, y:i32, z:i32, player_id:u32}). */
    public static final int FURNACE_AWARD_XP_REQ_WIRE_BYTES = 20;
    /** Exact response byte length for {@link #HC_FURNACE_AWARD_EXPERIENCE} ({@code ok: u8}). */
    public static final int FURNACE_AWARD_XP_RESP_WIRE_BYTES = 1;

    /**
     * Server-only, mutating: anger nearby idle piglins at a live connected {@code ServerPlayer}
     * via vanilla {@code PiglinAi.angerNearbyPiglins(ServerLevel, Player, boolean)}
     * ({@code 5 B -> 1 B} {@code ok: u8}).
     */
    public static final int HC_ANGER_PIGLINS = 197;
    /** Exact request byte length for {@link #HC_ANGER_PIGLINS} ({@code player_id:u32, only_if_seen:u8}). */
    public static final int ANGER_PIGLINS_REQ_WIRE_BYTES = 5;
    /** Exact response byte length for {@link #HC_ANGER_PIGLINS} ({@code ok: u8}). */
    public static final int ANGER_PIGLINS_RESP_WIRE_BYTES = 1;

    /**
     * Common, read-only: evaluate {@code Block.getStateForPlacement} with {@code PLACEMENT_*} flags
     * ({@code 52 B -> 8 B} {@code present: u32, state_id: u32}).
     */
    public static final int HC_BLOCK_PLACEMENT_STATE_EX = 198;
    /** Exact request byte length for {@link #HC_BLOCK_PLACEMENT_STATE_EX} ({@code 48 B} placement req + {@code flags: u32}). */
    public static final int BLOCK_PLACEMENT_EX_REQ_WIRE_BYTES = 52;
    /** Exact host-call response byte length for {@link #HC_BLOCK_PLACEMENT_STATE_EX} ({@code present: u32, state_id: u32}). */
    public static final int BLOCK_PLACEMENT_EX_HC_RESP_BYTES = 8;
    /** {@link #HC_BLOCK_PLACEMENT_STATE_EX} flag: identical to {@link #HC_BLOCK_PLACEMENT_STATE}. */
    public static final int PLACEMENT_FLAG_NONE = 0;
    /** {@link #HC_BLOCK_PLACEMENT_STATE_EX} flag bit 0: ignore occupying cell and skip {@code canPlace}/{@code canBeReplaced}/outer {@code canSurvive}/{@code isUnobstructed}. */
    public static final int PLACEMENT_IGNORE_CELL = 1 << 0;
    /** Bitmask of all valid {@link #HC_BLOCK_PLACEMENT_STATE_EX} flags. */
    public static final int PLACEMENT_FLAGS_MASK = PLACEMENT_IGNORE_CELL;

    /**
     * Server-only, read-only: read {@code DataSlot} integer values from a player's active
     * {@code containerMenu} ({@code 12 B -> 4 + 4*n B}, {@code n <= MENU_MAX_DATA_SLOTS}).
     */
    public static final int HC_PLAYER_MENU_DATA = 199;
    /** Exact request byte length for {@link #HC_PLAYER_MENU_DATA} ({@code player_id: u32, container_id: i32, max_count: u32}). */
    public static final int PLAYER_MENU_DATA_REQ_WIRE_BYTES = 12;
    /** Maximum {@code DataSlot} integer values returned per menu (matches {@code marrow.MENU_MAX_DATA_SLOTS}). */
    public static final int MENU_MAX_DATA_SLOTS = 256;
    /** Maximum response byte length for {@link #HC_PLAYER_MENU_DATA} ({@code 4 + 256 * 4 = 1028}). */
    public static final int PLAYER_MENU_DATA_MAX_RESP_WIRE_BYTES = 4 + MENU_MAX_DATA_SLOTS * 4;

    /** Maximum UTF-8/ASCII byte length of one {@code WorldWrite.recipe_filter} pattern. */
    public static final int RECIPE_FILTER_MAX_PATTERN_BYTES = 256;
    /** Maximum number of patterns accepted in one {@code WorldWrite.recipe_filter} call (per slot). */
    public static final int RECIPE_FILTER_MAX_PER_SLOT = 1_024;
    /** Maximum total deduplicated {@code (slot, pattern)} entries retained across all mod slots. */
    public static final int RECIPE_FILTER_MAX_TOTAL = 4_096;
    /** SDK request header byte length for {@code OP_WW_RECIPE_FILTER} ({@code count: u32}). */
    public static final int RECIPE_FILTER_REQ_HDR_BYTES = 4;
    /** Host-call request header byte length for {@link ServerPolicyCodec#SYNC_OP_RECIPE_FILTER} ({@code slot: u32, count: u32}). */
    public static final int RECIPE_FILTER_HC_HDR_BYTES = 8;
    /** Maximum SDK request byte length for {@code OP_WW_RECIPE_FILTER}. */
    public static final int RECIPE_FILTER_MAX_REQ_WIRE_BYTES =
        RECIPE_FILTER_REQ_HDR_BYTES + RECIPE_FILTER_MAX_PER_SLOT * (2 + RECIPE_FILTER_MAX_PATTERN_BYTES);
    /** Maximum host-call request byte length for {@link ServerPolicyCodec#SYNC_OP_RECIPE_FILTER}. */
    public static final int RECIPE_FILTER_MAX_HC_REQ_BYTES =
        RECIPE_FILTER_HC_HDR_BYTES + RECIPE_FILTER_MAX_PER_SLOT * (2 + RECIPE_FILTER_MAX_PATTERN_BYTES);

    private static boolean isRecipeFilterIdByte(int c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
    }

    /**
     * Returns {@code true} when {@code buf[off..off+len)} is a valid
     * {@code WorldWrite.recipe_filter} pattern: either an exact lowercase {@code ns:path} (no
     * empty, {@code .}, or {@code ..} segments) or a whole-namespace wildcard {@code ns:*},
     * strictly ASCII and {@code <= 256} bytes. Rejects {@code *}, {@code *:*}, arbitrary globs,
     * uppercase, whitespace, control bytes, and path traversal.
     */
    public static boolean isValidRecipeFilterPatternBytes(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 3 || len > RECIPE_FILTER_MAX_PATTERN_BYTES || off > buf.length - len) {
            return false;
        }
        int end = off + len;
        int colon = -1;
        for (int i = off; i < end; i++) {
            if (buf[i] == ':') {
                colon = i;
                break;
            }
        }
        if (colon <= off || colon + 1 >= end) {
            return false;
        }
        int nsLen = colon - off;
        if ((nsLen == 1 && buf[off] == '.') || (nsLen == 2 && buf[off] == '.' && buf[off + 1] == '.')) {
            return false;
        }
        for (int i = off; i < colon; i++) {
            if (!isRecipeFilterIdByte(buf[i] & 0xFF)) {
                return false;
            }
        }
        int pathStart = colon + 1;
        int pathLen = end - pathStart;
        if (pathLen == 1 && buf[pathStart] == '*') {
            return true;
        }
        int segStart = pathStart;
        for (int i = pathStart; i <= end; i++) {
            if (i == end || buf[i] == '/') {
                int segLen = i - segStart;
                if (segLen == 0) {
                    return false;
                }
                if (segLen == 1 && buf[segStart] == '.') {
                    return false;
                }
                if (segLen == 2 && buf[segStart] == '.' && buf[segStart + 1] == '.') {
                    return false;
                }
                segStart = i + 1;
            } else if (!isRecipeFilterIdByte(buf[i] & 0xFF)) {
                return false;
            }
        }
        return true;
    }

    /** Returns {@code true} when {@code pattern} is a valid {@code WorldWrite.recipe_filter} pattern. */
    public static boolean isValidRecipeFilterPattern(String pattern) {
        if (pattern == null || pattern.length() < 3 || pattern.length() > RECIPE_FILTER_MAX_PATTERN_BYTES) {
            return false;
        }
        byte[] raw = pattern.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return isValidRecipeFilterPatternBytes(raw, 0, raw.length);
    }

    /**
     * Strictly decodes and validates an {@code OP_WW_RECIPE_FILTER} payload
     * ({@code count: u32, count * (len: u16, ascii[len])}) starting at {@code in[off..off+len)}.
     * Returns a deduplicated list preserving first-seen order, or {@code null} on any malformed,
     * truncated, trailing-byte, oversized, or invalid-pattern input.
     */
    public static java.util.List<String> decodeRecipeFilterPatterns(byte[] in, int off, int len) {
        if (in == null || off < 0 || len < RECIPE_FILTER_REQ_HDR_BYTES
            || len > RECIPE_FILTER_MAX_REQ_WIRE_BYTES || off > in.length - len) {
            return null;
        }
        int end = off + len;
        long countU = Integer.toUnsignedLong(getLe32(in, off));
        if (countU > RECIPE_FILTER_MAX_PER_SLOT) {
            return null;
        }
        int count = (int) countU;
        int pos = off + RECIPE_FILTER_REQ_HDR_BYTES;
        if ((long) count * 5L > (long) (end - pos)) {
            return null;
        }
        if (count == 0) {
            return pos == end ? java.util.List.of() : null;
        }
        java.util.LinkedHashSet<String> dedup = new java.util.LinkedHashSet<>(Math.min(count * 2, 2048));
        for (int i = 0; i < count; i++) {
            if (end - pos < 2) {
                return null;
            }
            int plen = getLe16(in, pos);
            pos += 2;
            if (plen < 3 || plen > RECIPE_FILTER_MAX_PATTERN_BYTES || plen > end - pos) {
                return null;
            }
            if (!isValidRecipeFilterPatternBytes(in, pos, plen)) {
                return null;
            }
            dedup.add(new String(in, pos, plen, java.nio.charset.StandardCharsets.US_ASCII));
            pos += plen;
        }
        if (pos != end) {
            return null;
        }
        return java.util.List.copyOf(dedup);
    }

    /** Exact request byte length for {@link #HC_CHUNK_TICKET} ({@code slot: u32} + 20 B SDK payload). */
    public static final int CHUNK_TICKET_REQ_WIRE_BYTES = 24;
    /** Maximum Chebyshev chunk radius accepted by {@link #HC_CHUNK_TICKET} ({@code 0..=4}). */
    public static final int CHUNK_TICKET_MAX_RADIUS = 4;
    /** Maximum lifetime in server ticks accepted by {@link #HC_CHUNK_TICKET} ({@code 0} releases, {@code 1..=1200} holds). */
    public static final int CHUNK_TICKET_MAX_TICKS = 1_200;
    /** Maximum absolute chunk coordinate accepted by {@link #HC_CHUNK_TICKET} ({@code 30_000_000 >> 4}). */
    public static final int CHUNK_TICKET_MAX_COORD = 1_875_000;
    /** Maximum concurrent active temporary chunk tickets owned by one mod slot. */
    public static final int CHUNK_TICKET_MAX_PER_SLOT = 64;
    /** Maximum concurrent active temporary chunk tickets across all mod slots. */
    public static final int CHUNK_TICKET_MAX_GLOBAL = 256;
    /** Exclusive upper bound on valid owning mod slot indices for {@link #HC_CHUNK_TICKET}. */
    public static final int CHUNK_TICKET_MAX_SLOTS = 1_024;

    /**
     * Returns {@code true} when {@code (cx, cz, radius, ticks)} satisfies {@link #HC_CHUNK_TICKET}
     * bounds (overflow-safe for {@link Integer#MIN_VALUE} and unsigned 32-bit {@code ticks}).
     */
    public static boolean isValidChunkTicketArgs(int cx, int cz, int radius, long ticks) {
        return cx >= -CHUNK_TICKET_MAX_COORD && cx <= CHUNK_TICKET_MAX_COORD
            && cz >= -CHUNK_TICKET_MAX_COORD && cz <= CHUNK_TICKET_MAX_COORD
            && radius >= 0 && radius <= CHUNK_TICKET_MAX_RADIUS
            && ticks >= 0L && ticks <= CHUNK_TICKET_MAX_TICKS;
    }

    /** Maximum total active {@link #HC_ENTITY_BIND_HOME} bindings across all mod slots. */
    public static final int ENTITY_HOME_BIND_MAX_ENTRIES = 4096;
    public static final int ENTITY_CONTAINER_MAX_PAGE = 64;
    public static final int WORLD_TELEMETRY_NAME_MAX_BYTES = 256;
    public static final int ITEM_COMPONENTS_SNBT_MAX_BYTES = 65_536;
    public static final int ITEM_TOOLTIP_SERVER_MAX_BYTES = 4_096;
    public static final int BLOCK_POSSIBLE_PROPS_MAX_BYTES = 8_192;
    public static final int BLOCK_ENTITY_POS_WIRE_BYTES = 16;
    public static final int BLOCK_ENTITIES_REQ_WIRE_BYTES = 20;
    public static final int BLOCK_ENTITIES_MAX_BATCH = 16_384;
    public static final int BLOCK_ENTITIES_SORT_INDEX_LIMIT = 0x0100_0000;

    /**
     * Packs an in-chunk block position and 24-bit entry index into a signed {@code long}
     * whose natural order matches ascending {@code (y, z, x)} within chunk {@code (x >> 4, z >> 4)}.
     */
    public static long packChunkBlockEntitySortKey(int x, int y, int z, int index) {
        return (((long) y) << 32)
            | (((long) (z & 15)) << 28)
            | (((long) (x & 15)) << 24)
            | (index & 0x00FF_FFFFL);
    }

    /**
     * Sorts {@code sortKeys[0..count)} (produced by {@link #packChunkBlockEntitySortKey} for
     * entries inside chunk {@code (cx, cz)}) by ascending {@code (y, z, x)} and encodes one
     * {@code HC_BLOCK_ENTITIES} response page starting at unsigned {@code offset}.
     *
     * <p>Returns bytes written ({@code 4 + n * 16}), or {@link #HC_ERR_TOO_SMALL} when
     * {@code outCap < 4}.
     */
    public static int encodeChunkBlockEntitiesPage(
        int cx,
        int cz,
        long[] sortKeys,
        int[] stateIds,
        int count,
        long offset,
        int maxOut,
        byte[] out,
        int outCap
    ) {
        if (out == null || outCap < 4 || out.length < outCap) {
            return HC_ERR_TOO_SMALL;
        }
        putLe32(out, 0, 0);
        int fit = (outCap - 4) / BLOCK_ENTITY_POS_WIRE_BYTES;
        int limit = Math.min(Math.max(0, maxOut), Math.min(BLOCK_ENTITIES_MAX_BATCH, fit));
        if (limit == 0 || count <= 0 || offset < 0L || offset >= count
            || sortKeys == null || stateIds == null
            || count > sortKeys.length || count > stateIds.length) {
            return 4;
        }
        if (count > 1) {
            java.util.Arrays.sort(sortKeys, 0, count);
        }
        int start = (int) offset;
        int n = Math.min(limit, count - start);
        int baseX = cx << 4;
        int baseZ = cz << 4;
        putLe32(out, 0, n);
        int pos = 4;
        for (int i = 0; i < n; i++) {
            long key = sortKeys[start + i];
            int y = (int) (key >> 32);
            int lz = (int) ((key >>> 28) & 0xFL);
            int lx = (int) ((key >>> 24) & 0xFL);
            int idx = (int) (key & 0x00FF_FFFFL);
            putLe32(out, pos, baseX | lx);
            putLe32(out, pos + 4, y);
            putLe32(out, pos + 8, baseZ | lz);
            putLe32(out, pos + 12, stateIds[idx]);
            pos += BLOCK_ENTITY_POS_WIRE_BYTES;
        }
        return pos;
    }

    // --- Server automation & fluid world-op constants ---
    public static final int SYNTH_ACT_USE_ON_BLOCK = 1;
    public static final int SYNTH_ACT_USE_ITEM = 2;
    public static final int SYNTH_ACT_INTERACT_ENTITY = 3;
    public static final int SYNTH_ACT_ATTACK_ENTITY = 4;
    public static final int SYNTH_FLAG_FALLBACK_USE_ITEM = 1 << 0;
    public static final int SYNTH_FLAG_BLOCK_ITEM_ONLY = 1 << 1;
    public static final int SYNTH_FLAG_FULL_COOLDOWN = 1 << 2;
    public static final int SYNTH_FLAG_SNEAKING = 1 << 3;
    public static final int SYNTH_FLAG_HIT_MISS = 1 << 4;
    public static final int SYNTH_FLAG_HIT_INSIDE = 1 << 5;
    public static final int SYNTH_FLAGS_MASK = 0x3F;
    public static final int SYNTH_STATUS_PASS = 0;
    public static final int SYNTH_STATUS_CONSUMED = 1;
    public static final int SYNTH_STATUS_DENIED = 2;
    public static final int SYNTH_STATUS_THREW = 3;
    public static final int SYNTH_STATUS_INVALID = 4;
    public static final int SYNTH_STATUS_PENDING = 5;
    public static final int SYNTH_STATUS_CANCELLED = 6;
    public static final int SYNTH_STATUS_QUEUE_FULL = 7;
    public static final int SYNTH_ACT_REQ_BYTES = 128;
    public static final int SYNTH_ACT_LATER_RESP_BYTES = 16;
    public static final int SYNTH_ACT_TAKE_REQ_BYTES = 8;
    public static final int SYNTH_MAX_OVERFLOW = 40;
    public static final int SYNTH_ACT_MAX_PENDING = 64;
    public static final int SYNTH_ACT_MAX_COMPLETED = 256;
    public static final int SYNTH_ACT_MAX_PER_DRAIN = 16;
    public static final int SYNTH_ACT_MAX_DEPTH = 4;
    public static final long SYNTH_ACT_RESULT_TTL_TICKS = 1_200L;
    public static final int DMG_EX_AS_PLAYER = 1 << 0;
    public static final int DMG_EX_SUPPRESS_DROPS = 1 << 1;
    public static final int DMG_EX_INDIRECT = 1 << 2;
    public static final int DMG_EX_FLAGS_MASK = DMG_EX_AS_PLAYER | DMG_EX_SUPPRESS_DROPS | DMG_EX_INDIRECT;
    public static final int DMG_EX_MAX_LOOTING = 10;
    public static final int ENTITY_TP_KEEP_VELOCITY = 1 << 0;
    public static final int ENTITY_TP_FLAGS_MASK = ENTITY_TP_KEEP_VELOCITY;
    public static final int CARRIER_FLAG_RELATIVE = 1 << 0;
    public static final int CARRIER_FLAGS_MASK = CARRIER_FLAG_RELATIVE;
    public static final int CARRIER_MAX_DURATION_TICKS = 72_000;
    public static final long CARRIER_MAX_START_DELAY_TICKS = 1_200L;
    public static final double CARRIER_MAX_STEP_PER_TICK = 16.0;
    public static final double CARRIER_MAX_XZ = 30_000_000.0;
    public static final double CARRIER_MAX_Y = 20_000_000.0;
    public static final int CARRIER_MAX_ACTIVE = 4096;
    public static final int CARRIER_REQ_BYTES = 76;
    public static final int CARRIER_HOST_REQ_BYTES = 80;
    public static final int FLUID_PLACE_FORCE_REPLACE = 1 << 0;
    public static final int FLUID_PLACE_SIMULATE = 1 << 1;
    public static final int FLUID_PLACE_DROP_REPLACED = 1 << 2;
    public static final int FLUID_PLACE_FLAGS_MASK =
        FLUID_PLACE_FORCE_REPLACE | FLUID_PLACE_SIMULATE | FLUID_PLACE_DROP_REPLACED;
    public static final int FLUID_PLACE_FAILED = 0;
    public static final int FLUID_PLACE_PLACED = 1;
    public static final int FLUID_PLACE_WATERLOGGED = 2;
    public static final int FLUID_PLACE_EVAPORATED = 3;

    // --- Selective collision policy, blast resistance, and marrow:block_sync (MBS1) constants ---
    public static final int COLL_MATCH_ALL = 0;
    public static final int COLL_MATCH_HOSTILE = 1;
    public static final int COLL_MATCH_PASSIVE = 2;
    public static final int COLL_MATCH_PLAYER = 3;
    public static final int COLL_MATCH_PLAYER_NAME_HASH = 4;
    public static final int COLL_MATCH_PLAYER_UUID = 5;
    public static final int COLL_MATCH_ITEM_ENTITY = 6;
    public static final int COLL_MATCH_NON_LIVING = 7;
    public static final int COLL_MATCH_PROJECTILE = 8;
    public static final int COLL_MATCH_ENTITY_TAG = 9;
    public static final int COLL_MATCH_ITEM_TAG = 10;
    public static final int COLL_MATCH_VEHICLE = 11;
    public static final int COLL_MATCH_CONTROLLING_RIDER = 12;
    public static final int COLL_MATCH_MAX = 12;
    public static final int COLL_POLICY_DEFAULT_SOLID = 1 << 0;
    public static final int COLL_POLICY_INSET_CONTACT = 1 << 1;
    public static final int COLL_POLICY_FLAGS_MASK = COLL_POLICY_DEFAULT_SOLID | COLL_POLICY_INSET_CONTACT;
    public static final int COLL_RULE_BYTES = 24;
    public static final int COLL_POLICY_MAX_RULES = 32;
    public static final int COLL_POLICY_MAX_PER_SLOT = 4096;
    public static final int COLL_POLICY_BATCH_MAX = 4096;
    public static final int COLL_POLICY_MAX_BLOCKS = 65_536;
    public static final int COLL_POLICY_MAX_BLOCK_TYPES_PER_SLOT = 4096;
    public static final int BLAST_FLAG_NO_ENTITY_DESTROY = 1 << 0;
    public static final int BLAST_FLAGS_MASK = BLAST_FLAG_NO_ENTITY_DESTROY;
    public static final float BLAST_RESISTANCE_MAX = 3_600_000.0f;
    public static final int BLAST_RESISTANCE_MAX_ENTRIES = 65_536;
    public static final int BLOCK_FLAG_OVERRIDE_MASK = McntDefs.MBLX_CLIMBABLE_PLAYER_DRY;
    public static final int BLOCK_FLAG_OVERRIDE_MAX_ENTRIES = 4096;
    public static final int VIRTUAL_REDSTONE_MAX_ENTRIES = 4096;

    /** Reserved S2C-only host channel syncing block imitates and selective collision policies. */
    public static final String CHANNEL_BLOCK_SYNC = "marrow:block_sync";
    /** {@code xxh64("marrow:block_sync", 0)}. */
    public static final long CHANNEL_BLOCK_SYNC_HASH = Xxh64.hash(CHANNEL_BLOCK_SYNC);
    /** Little-endian {@code "MBS1"} magic for {@link #CHANNEL_BLOCK_SYNC} S2C frames. */
    public static final int MBS1_MAGIC = 0x3153_424D;
    public static final int MBS1_VERSION = 1;
    public static final int MBS1_IMITATE_SET = 1;
    public static final int MBS1_POLICY_SET = 2;
    public static final int MBS1_BLOCK_POLICY_SET = 3;
    public static final int MBS1_CLEAR_SLOT = 4;
    public static final int MBS1_RESET_ALL = 5;
    public static final int MBS1_BLOCK_FLAG_SET = 6;
    public static final int MBS1_BLOCK_SHAPE_SET = 7;
    public static final int MBS1_CARRIER_SET = 8;
    public static final int MBS1_CARRIER_FRAME_BYTES = 84;
    public static final int MBS1_BLOCK_TYPE_POLICY_SET = 9;
    /** Batched S2C merged enchantment item/tag allow rules ({@code 12 B} header + {@code count * 20 B}). */
    public static final int MBS1_ENCHANT_ITEMS_SET = 10;
    /** Batched S2C merged enchantment pair compatibility rules ({@code 12 B} header + {@code count * 20 B}). */
    public static final int MBS1_ENCHANT_PAIRS_SET = 11;
    /** S2C notice preceding {@code ClientboundOpenScreenPacket(GENERIC_9x6)} for a scrollable {@code > 54}-slot container ({@code 8 B} header + {@code containerId: u16} + {@code rows: u16}). */
    public static final int MBS1_OPEN_LARGE_MENU = 12;
    /** Exact wire byte size of {@link #MBS1_OPEN_LARGE_MENU}. */
    public static final int MBS1_OPEN_LARGE_MENU_BYTES = 12;
    /** S2C canonical binary firework burst ({@code WorldWrite.firework_burst}, no entity or damage; {@code 40 B} header + {@code 1..16} stars). */
    public static final int MBS1_FIREWORK_BURST = 14;
    /** S2C frame syncing the receiving player's effective {@code WorldWrite.player_set_food_max} ({@code 12} B). */
    public static final int MBS1_PLAYER_FOOD_MAX = 15;
    /** Exact wire byte size of {@link #MBS1_PLAYER_FOOD_MAX} ({@code 8} B header + {@code food_max:i32}). */
    public static final int MBS1_PLAYER_FOOD_MAX_BYTES = 12;
    /** S2C full-snapshot frame for effective {@code WorldWrite.set_boat_friction} overrides. */
    public static final int MBS1_BOAT_FRICTION = 16;
    /** Fixed header byte size for {@link #MBS1_BOAT_FRICTION} ({@code magic:u32, ver:u16, kind:u16, count:u32}). */
    public static final int MBS1_BOAT_FRICTION_HDR_BYTES = 12;
    /** Per-entry byte size for {@link #MBS1_BOAT_FRICTION} ({@code block_hash:u64, friction:f32}). */
    public static final int MBS1_BOAT_FRICTION_REC_BYTES = 12;
    /** S2C {@code MBS1} frame setting or clearing a per-block-type inside-block effect. */
    public static final int MBS1_BLOCK_TYPE_INSIDE_EFFECT_SET = 17;
    /** Exact wire byte size of {@link #MBS1_BLOCK_TYPE_INSIDE_EFFECT_SET} ({@code 8} B header + {@code slot:u32, block_hash:u64, speed_xz:f32, speed_y:f32, fall_scale:f32}). */
    public static final int MBS1_BLOCK_TYPE_INSIDE_EFFECT_BYTES = 32;
    /** S2C frame syncing the local player's effective {@code WorldWrite.player_set_sprint_blocked} state. */
    public static final int MBS1_PLAYER_SPRINT_BLOCKED = 18;
    /** Exact byte size for {@link #MBS1_PLAYER_SPRINT_BLOCKED} ({@code magic:u32, ver:u16, kind:u16, blocked:u8}). */
    public static final int MBS1_PLAYER_SPRINT_BLOCKED_BYTES = 9;
    /** S2C chunked frame syncing merged {@code WorldWrite.enchantment_deny_pair} rules (same layout as {@link #MBS1_ENCHANT_PAIRS_SET}). */
    public static final int MBS1_ENCHANT_DENY_PAIRS_SET = 19;
    /** S2C chunked frame syncing merged {@code WorldWrite.weapon_ammo_rule} entries ({@code 12 B} header + {@code count * 20 B}). */
    public static final int MBS1_WEAPON_AMMO_RULES_SET = 20;
    /** Fixed header byte size of {@link #MBS1_WEAPON_AMMO_RULES_SET}. */
    public static final int MBS1_WEAPON_AMMO_HDR_BYTES = 12;
    /** Fixed record byte size of {@link #MBS1_WEAPON_AMMO_RULES_SET} ({@code weapon:u64, ammo:u64, flags:u32}). */
    public static final int MBS1_WEAPON_AMMO_REC_BYTES = 20;
    /** Maximum records per {@link #MBS1_WEAPON_AMMO_RULES_SET} frame. */
    public static final int MBS1_WEAPON_AMMO_SYNC_CHUNK = 1024;
    /** S2C frame syncing a per-position {@code WorldWrite.block_set_pick_item} item hash ({@code 0} clears; never carries server-only NBT). */
    public static final int MBS1_BLOCK_PICK_ITEM_SET = 21;
    /** Exact wire byte size of {@link #MBS1_BLOCK_PICK_ITEM_SET} ({@code 8} B header + {@code slot:u32, dim:i32, posLong:i64, itemHash:u64}). */
    public static final int MBS1_BLOCK_PICK_ITEM_SET_BYTES = 32;
    /** S2C frame syncing a registered posed coordinate space ({@code 8 B} header + {@code slot:u32} + {@code 112 B} desc = {@code 124 B}). */
    public static final int MBS1_POSED_SPACE_UPSERT = 22;
    /** Exact wire byte size of {@link #MBS1_POSED_SPACE_UPSERT}. */
    public static final int MBS1_POSED_SPACE_UPSERT_BYTES = 124;
    /** S2C frame syncing a dynamic pose update for a registered posed space ({@code 8 B} header + {@code slot:u32} + {@code space_id:u32} + {@code 48 B} pose = {@code 64 B}). */
    public static final int MBS1_POSED_SPACE_POSE = 23;
    /** Exact wire byte size of {@link #MBS1_POSED_SPACE_POSE}. */
    public static final int MBS1_POSED_SPACE_POSE_BYTES = 64;
    /** S2C frame removing a registered posed space on the client ({@code 8 B} header + {@code slot:u32} + {@code space_id:u32} = {@code 16 B}). */
    public static final int MBS1_POSED_SPACE_FREE = 24;
    /** Exact wire byte size of {@link #MBS1_POSED_SPACE_FREE}. */
    public static final int MBS1_POSED_SPACE_FREE_BYTES = 16;
    /** S2C frame syncing one engine-managed per-block data entry ({@code 48 B} header + {@code data_len} payload bytes; {@code data_len == 0} deletes). */
    public static final int MBS1_BLOCK_DATA_SET = 25;
    /** Fixed header byte size of {@link #MBS1_BLOCK_DATA_SET} before payload bytes. */
    public static final int MBS1_BLOCK_DATA_SET_HDR_BYTES = 48;
    /** S2C frame clearing all client-mirrored engine-managed per-block data entries ({@code 8 B}). */
    public static final int MBS1_BLOCK_DATA_CLEAR_ALL = 26;
    /** S2C frame batching multiple engine-managed per-block data entries ({@code 12 B} header + {@code count * (40 B + dlen)}). */
    public static final int MBS1_BLOCK_DATA_BATCH = 27;
    /** Fixed header byte size of {@link #MBS1_BLOCK_DATA_BATCH} ({@code 8 B MBS1 hdr + 4 B count}). */
    public static final int MBS1_BLOCK_DATA_BATCH_HDR_BYTES = 12;
    /** Per-entry header byte size inside {@link #MBS1_BLOCK_DATA_BATCH} ({@code 40 B} before payload). */
    public static final int MBS1_BLOCK_DATA_BATCH_ENTRY_HDR_BYTES = 40;
    /** S2C frame relaying a {@code ClientboundBlockEventPacket} inside a registered posed space ({@code 8 B} header + {@code slot:u32, space_id:u32, sx/sy/sz:i32, block_id:i32, b0:i32, b1:i32} = {@code 40 B}). */
    public static final int MBS1_POSED_SPACE_BLOCK_EVENT = 28;
    /** Exact wire byte size of {@link #MBS1_POSED_SPACE_BLOCK_EVENT}. */
    public static final int MBS1_POSED_SPACE_BLOCK_EVENT_BYTES = 40;
    /** Per-tick cap on relayed and client-applied {@link #MBS1_POSED_SPACE_BLOCK_EVENT} frames. */
    public static final int MBS1_POSED_SPACE_BLOCK_EVENT_MAX_PER_TICK = 256;
    /**
     * S2C frame relaying a {@code ClientboundBlockEntityDataPacket} inside a registered posed
     * space ({@code 8 B} header + {@code slot:u32, space_id:u32, sx/sy/sz:i32, be_type_id:i32,
     * nbt_len:u32} = {@code 36 B} header + {@code nbt_len} uncompressed named-root binary NBT bytes).
     */
    public static final int MBS1_POSED_SPACE_BE_DATA = 29;
    /** Fixed header byte size of {@link #MBS1_POSED_SPACE_BE_DATA} before NBT payload bytes. */
    public static final int MBS1_POSED_SPACE_BE_DATA_HDR_BYTES = 36;
    /** Per-tick frame count cap on relayed and client-applied {@link #MBS1_POSED_SPACE_BE_DATA} frames. */
    public static final int MBS1_POSED_SPACE_BE_DATA_MAX_PER_TICK = 256;
    /** Per-tick total NBT byte cap on relayed and client-applied {@link #MBS1_POSED_SPACE_BE_DATA} frames. */
    public static final int MBS1_POSED_SPACE_BE_DATA_MAX_BYTES_PER_TICK = 1024 * 1024;
    /** Maximum records per {@link #MBS1_ENCHANT_ITEMS_SET} or {@link #MBS1_ENCHANT_PAIRS_SET} frame. */
    public static final int MBS1_ENCHANT_SYNC_CHUNK = 1024;
    /** {@code MBS1_ENCHANT_*_SET} frame flag: clear existing remote rules of that kind before applying. */
    public static final int MBS1_ENCHANT_FRAME_RESET_FIRST = 1 << 0;
    /** Bitmask of valid {@code MBS1_ENCHANT_*_SET} frame flags. */
    public static final int MBS1_ENCHANT_FRAME_FLAGS_MASK = MBS1_ENCHANT_FRAME_RESET_FIRST;
    /** Batched S2C {@code WorldWrite.item_set_default_components} overrides ({@code 12 B} header + {@code count * 20 B}). */
    public static final int MBS1_ITEM_DEFAULTS_SET = 13;
    /** Fixed header byte size of {@link #MBS1_ITEM_DEFAULTS_SET}. */
    public static final int MBS1_ITEM_DEFAULTS_HDR_BYTES = 12;
    /** Fixed record byte size of {@link #MBS1_ITEM_DEFAULTS_SET}. */
    public static final int MBS1_ITEM_DEFAULTS_REC_BYTES = 20;
    /** Maximum records per {@link #MBS1_ITEM_DEFAULTS_SET} frame. */
    public static final int MBS1_ITEM_DEFAULTS_SYNC_CHUNK = 1024;
    /** Maximum tracked item default-component overrides (server and remote client). */
    public static final int MBS1_ITEM_DEFAULTS_MAX_ITEMS = 16_384;
    /** {@link #MBS1_ITEM_DEFAULTS_SET} frame flag: restore and clear existing remote overrides before applying. */
    public static final int MBS1_ITEM_DEFAULTS_FLAG_RESET_FIRST = 1 << 0;
    /** Bitmask of valid {@link #MBS1_ITEM_DEFAULTS_SET} frame flags. */
    public static final int MBS1_ITEM_DEFAULTS_FLAGS_MASK = MBS1_ITEM_DEFAULTS_FLAG_RESET_FIRST;

    /** Returns {@code true} when {@code channel} is the reserved {@link #CHANNEL_BLOCK_SYNC} channel. */
    public static boolean isReservedChannel(String channel) {
        return CHANNEL_BLOCK_SYNC.equals(channel);
    }

    /** Returns {@code true} when {@code chanHash} matches {@link #CHANNEL_BLOCK_SYNC_HASH}. */
    public static boolean isReservedChannelHash(long chanHash) {
        return chanHash == CHANNEL_BLOCK_SYNC_HASH;
    }

    // --- BE NBT, block-state queries, roll_block_loot, and enchant-filter constants ---
    public static final int BE_NBT_MAX_BYTES = 2_097_152;
    public static final int BE_NBT_INCLUDE_COMPONENTS = 1 << 0;
    public static final int BE_NBT_ALLOW_OPERATOR = 1 << 1;
    /** Read-only {@code WorldRead.block_entity_nbt} flag (must be used alone): {@code BlockEntity.getUpdateTag}. */
    public static final int BE_NBT_CLIENT_VIEW = 1 << 2;
    /** Valid {@code BE_NBT_*} flags for {@code WorldWrite.set_block_entity_nbt} and full-save reads. */
    public static final int BE_NBT_FLAGS_MASK = BE_NBT_INCLUDE_COMPONENTS | BE_NBT_ALLOW_OPERATOR;

    /** Returns {@code true} when {@code flags} is valid for {@code WorldRead.block_entity_nbt}. */
    public static boolean isValidBeNbtReadFlags(int flags) {
        return flags == BE_NBT_CLIENT_VIEW || (flags & ~BE_NBT_FLAGS_MASK) == 0;
    }
    public static final long BE_NBT_ERR_UNAVAILABLE = -1L;
    public static final long BE_NBT_ERR_TOO_LARGE = -2L;
    public static final long BE_NBT_ERR_CHANGED = -3L;
    public static final int BLOCK_CHECK_IN_BOUNDS = 1 << 0;
    public static final int BLOCK_CHECK_LOADED = 1 << 1;
    public static final int BLOCK_CHECK_CAN_SURVIVE = 1 << 2;
    public static final int BLOCK_CHECK_WATER_EVAPORATES = 1 << 3;
    public static final int ROLL_LOOT_INCLUDE_BE = 1 << 0;
    public static final int ROLL_LOOT_FORCE_SILK_TOUCH = 1 << 1;
    public static final int ROLL_LOOT_IGNORE_GAMERULE = 1 << 2;
    /** Opt-in flag: return {@link #ROLL_LOOT_REFUSED} instead of {@code 0} when refused before rolling. */
    public static final int ROLL_LOOT_CHECKED = 1 << 3;
    public static final int ROLL_LOOT_FLAGS_MASK =
        ROLL_LOOT_INCLUDE_BE | ROLL_LOOT_FORCE_SILK_TOUCH | ROLL_LOOT_IGNORE_GAMERULE | ROLL_LOOT_CHECKED;
    /** Sentinel count returned by {@link #HC_ROLL_BLOCK_LOOT} when {@link #ROLL_LOOT_CHECKED} is set and the roll is refused. */
    public static final int ROLL_LOOT_REFUSED = 0xFFFF_FFFF;
    public static final int ENCH_DENY_PRIMARY = 1 << 0;
    public static final int ENCH_DENY_SUPPORTED = 1 << 1;
    public static final int ENCH_DENY_FLAGS_MASK = ENCH_DENY_PRIMARY | ENCH_DENY_SUPPORTED;
    public static final int ENCH_FILTER_MAX_HASHES = 64;
    /** {@link #HC_ENCHANTMENT_ALLOW_ITEMS} flag: clear the calling mod slot's rule for the target. */
    public static final int ENCHANT_ALLOW_NONE = 0;
    /** {@link #HC_ENCHANTMENT_ALLOW_ITEMS} flag: allow in {@code isSupportedItem} and {@code canEnchant} (anvil / {@code /enchant}). */
    public static final int ENCHANT_ALLOW_SUPPORTED = 1 << 0;
    /** {@link #HC_ENCHANTMENT_ALLOW_ITEMS} flag: allow in {@code isPrimaryItem} (enchanting table). */
    public static final int ENCHANT_ALLOW_PRIMARY = 1 << 1;
    /** {@link #HC_ENCHANTMENT_ALLOW_ITEMS} flag: treat {@code target_hash} as an item tag {@code xxh64("ns:path", 0)} (no leading {@code #}). */
    public static final int ENCHANT_ALLOW_TARGET_TAG = 1 << 2;
    /** Bitmask of mode bits ({@link #ENCHANT_ALLOW_SUPPORTED} | {@link #ENCHANT_ALLOW_PRIMARY}). */
    public static final int ENCHANT_ALLOW_MODE_MASK = ENCHANT_ALLOW_SUPPORTED | ENCHANT_ALLOW_PRIMARY;
    /** Bitmask of all valid {@code ENCHANT_ALLOW_*} flags. */
    public static final int ENCHANT_ALLOW_FLAGS_MASK = ENCHANT_ALLOW_MODE_MASK | ENCHANT_ALLOW_TARGET_TAG;
    /** Maximum total active per-slot item/tag allow rules (and remote merged rules). */
    public static final int ENCHANT_ALLOW_MAX_ITEM_RULES = 4096;
    /** Maximum total active per-slot pair compatibility rules (and remote merged rules). */
    public static final int ENCHANT_ALLOW_MAX_PAIR_RULES = 4096;

    /** Returns {@code true} when {@link #HC_ENCHANTMENT_ALLOW_ITEMS} arguments are valid. */
    public static boolean isValidEnchantAllowItemsArgs(long enchHash, long targetHash, int flags) {
        return enchHash != 0L && targetHash != 0L && (flags & ~ENCHANT_ALLOW_FLAGS_MASK) == 0;
    }

    /** Returns {@code true} when {@link #HC_ENCHANTMENT_ALLOW_PAIR} arguments are valid. */
    public static boolean isValidEnchantAllowPairArgs(long enchA, long enchB) {
        return enchA != 0L && enchB != 0L && enchA != enchB;
    }

    // --- RWE1 v1 shared 256 KiB off-heap buffer (.RedstoneWire, EXT_HOOK_ID_REDSTONE_WIRE = 10) ---
    /** Little-endian {@code "RWE1"} magic for the shared 256 KiB redstone wire buffer. */
    public static final int RWE_MAGIC = 0x3145_5752;
    public static final short RWE_VERSION = 1;
    public static final int RWE_REGION_BYTES = 262_144;
    public static final int RWE_HEADER_BYTES = 64;
    public static final long RWE_PREFETCH_OFF = 0x0040L;
    public static final int RWE_PREFETCH_SIDE = 5;
    public static final int RWE_PREFETCH_CELLS = 125;
    public static final long RWE_PROBE_OFF = 0x0800L;
    public static final long RWE_PROBE_BATCH_OUT_OFF = 0x8800L;
    public static final long RWE_OPS_OFF = 0x10800L;
    public static final int RWE_CELL_BYTES = 8;
    public static final int RWE_OP_BYTES = 24;
    public static final int RWE_PROBE_BOX_MAX_CELLS = 8192;
    public static final int RWE_PROBE_BATCH_MAX_CELLS = 4096;
    public static final int RWE_MAX_OPS_PER_BATCH = 4096;
    public static final long RWE_HDR_OUT_FLAGS_OFF = 44L;
    public static final long RWE_HDR_OUT_OP_COUNT_OFF = 48L;
    public static final int RWE_MODE_ENABLED = 1 << 0;
    public static final int RWE_MODE_DETERMINISTIC_ORIENTATION = 1 << 1;
    public static final int RWE_MODE_MASK = RWE_MODE_ENABLED | RWE_MODE_DETERMINISTIC_ORIENTATION;
    public static final int RWE_EV_ADDED = 1;
    public static final int RWE_EV_REMOVED = 2;
    public static final int RWE_EV_UPDATED = 3;
    public static final int RWE_EV_RESUME = 4;
    public static final int RWE_EV_ABORT = 5;
    public static final int RWE_EV_FLAG_NESTED = 1 << 0;
    public static final int RWE_EV_FLAG_SET_NOOP = 1 << 1;
    public static final int RWE_EV_FLAG_HAS_ORIENT = 1 << 2;
    public static final int RWE_STOP_NONE = 0;
    public static final int RWE_STOP_HAS_MORE = 1;
    public static final int RWE_STOP_SET_NOOP = 2;
    public static final int RWE_STOP_NESTED = 3;
    public static final int RWE_STOP_THROWABLE = 4;
    public static final int RWE_SUBMIT_HANDLED = 1 << 0;
    public static final int RWE_SUBMIT_HAS_MORE = 1 << 1;
    public static final int RWE_OUT_FLAG_RESET = 0x8000_0000;
    public static final int RWE_CELL_WIRE = 1 << 0;
    public static final int RWE_CELL_AIR = 1 << 1;
    public static final int RWE_CELL_CONDUCTOR = 1 << 2;
    public static final int RWE_CELL_SIGNAL_SOURCE = 1 << 3;
    public static final int RWE_CELL_CAN_SURVIVE = 1 << 4;
    public static final int RWE_CELL_IN_BOUNDS = 1 << 5;
    public static final int RWE_CELL_UNLOADED = 1 << 6;
    public static final int RWE_OP_SET_POWER = 1;
    public static final int RWE_OP_BREAK_WIRE = 2;
    public static final int RWE_OP_SHAPE_UPDATE = 3;
    public static final int RWE_OP_NEIGHBOR_CHANGED = 4;
    public static final int RWE_OP_FLAG_ADDED = 1 << 0;
    public static final int RWE_OP_FLAG_STOP_ON_NOOP = 1 << 1;

    /** Little-endian {@code "CRF1"} magic for the 512-byte {@code .CraftEval} off-heap mailbox. */
    public static final int CRAFT_EVAL_MAILBOX_MAGIC = 0x3146_5243;
    public static final int CRAFT_EVAL_MAILBOX_VERSION = 1;
    public static final int CRAFT_EVAL_MAILBOX_BYTES = 512;
    public static final int CRAFT_STATUS_NO_MATCH = 0;
    public static final int CRAFT_STATUS_MATCHED = 1;
    public static final int CRAFT_GRID_MAX_SLOTS = 9;
    public static final int CRAFT_STACK_BYTES = 16;
    public static final int CRAFT_IN_SLOTS_OFF = 24;
    public static final int CRAFT_OUT_RESULT_OFF = 168;
    public static final int CRAFT_OUT_REM_OFF = 184;
    /** Trailing {@code CRF1} offset (past 184 + 9*16 = 328) storing acting {@code player_id} for {@link #CRAFT_KIND_BREW_TAKE}. */
    public static final int CRAFT_PLAYER_ID_OFF = 328;
    /** 8-byte-aligned trailing {@code CRF1} offset storing {@code xxh64(recipe_namespace, 0)} ({@code 0} = broadcast). */
    public static final int CRAFT_NS_HASH_OFF = 336;
    public static final int CRAFT_KIND_CRAFTING = 0;
    public static final int CRAFT_KIND_BREWING = 1;
    public static final int CRAFT_KIND_BREW_TAKE = 2;
    public static final int CRAFT_KIND_SMITHING = 3;
    public static final int CRAFT_KIND_FUEL_CONSUME = 4;
    public static final int CRAFT_KIND_REMAINDER = 5;
    public static final long CRAFT_BREW_TAKE_HASH = Xxh64.hash("marrow:brew_take");

    /** Little-endian {@code "BEV1"} magic for the 256-byte {@code .BlockEvent} off-heap mailbox. */
    public static final int BLOCK_EVENT_MAILBOX_MAGIC = 0x3156_4542;
    public static final int BLOCK_EVENT_MAILBOX_VERSION = 1;
    public static final int BLOCK_EVENT_MAILBOX_BYTES = 256;
    public static final int BEV_RANDOM_TICK = 1;
    public static final int BEV_STEP_ON = 2;
    public static final int BEV_BONEMEAL_CHECK = 3;
    public static final int BEV_BONEMEAL_APPLY = 4;
    public static final int BEV_PLACE_CHECK = 5;
    public static final int BEV_DISPENSE = 6;
    public static final int BEV_ENTITY_INSIDE = 7;
    public static final int BEV_PROJECTILE_HIT = 8;
    public static final int BEV_NEIGHBOR_CHANGED = 9;
    public static final int BEV_NOTE_BLOCK_PLAY = 10;
    public static final int BEV_FALL_ON = 11;
    public static final int BEV_CREAKING_HURT = 12;
    public static final int BEV_START_SLEEP = 13;
    public static final int BEV_OPEN_CHANGED = 14;
    public static final int BEV_MOB_DOOR = 15;
    public static final int BEV_SCHEDULED_TICK = 16;
    public static final int BEV_PLACE_COMMITTED = 17;
    public static final int OPEN_CAUSE_REDSTONE = 0;
    public static final int OPEN_CAUSE_ENTITY = 1;
    public static final int OPEN_CAUSE_EXPLOSION = 2;
    public static final int BEV_FLAG_SNEAKING = 1 << 0;
    public static final int BEV_FLAG_FIRE_IMMUNE = 1 << 1;
    public static final int BEV_FLAG_LIVING = 1 << 2;
    public static final int BEV_FLAG_PLAYER = 1 << 3;
    public static final int BEV_FLAG_STEPPING_CAREFULLY = 1 << 4;
    public static final int BEV_FLAG_FROST_WALKER = 1 << 5;
    public static final int BEV_FLAG_ON_FIRE = 1 << 6;
    public static final int BEV_FLAG_OPEN = 1 << 7;
    public static final int BEV_REPLY_PASS = 0;
    public static final int BEV_REPLY_CANCEL = 1 << 0;
    public static final int BEV_REPLY_SILENT = 1 << 1;
    public static final int BEV_REPLY_SET_FALL_DIST = 1 << 2;
    public static final int BEV_REPLY_FLAGS_MASK = BEV_REPLY_CANCEL | BEV_REPLY_SILENT | BEV_REPLY_SET_FALL_DIST;

    /** {@code HC_SET_BLOCK_MINING} constants matching {@code packages/sdk/craft_block_ops.blood}. */
    public static final int MINING_KIND_BLOCK = 0;
    public static final int MINING_KIND_POS = 1;
    public static final int MINING_FLAG_CLEAR = 1 << 0;
    public static final int MINING_FLAG_SET_TIER = 1 << 1;
    public static final int MINING_FLAG_SET_PERM = 1 << 2;
    public static final int MINING_FLAG_CREATIVE_MINE_FRONT = 1 << 3;
    public static final int MINING_FLAG_CREATIVE_MINE_SIDE = 1 << 4;
    public static final int MINING_FLAG_CREATIVE_NO_BREAK_FRONT = 1 << 5;
    public static final int MINING_FLAG_CREATIVE_NO_BREAK_SIDE = 1 << 6;
    public static final int MINING_FLAG_KEEP_HARDNESS = 1 << 7;
    public static final int MINING_FLAG_BLOCK_ONLY_MASK =
        MINING_FLAG_CREATIVE_MINE_FRONT | MINING_FLAG_CREATIVE_MINE_SIDE
        | MINING_FLAG_CREATIVE_NO_BREAK_FRONT | MINING_FLAG_CREATIVE_NO_BREAK_SIDE
        | MINING_FLAG_KEEP_HARDNESS;
    public static final int MINING_FLAGS_MASK =
        MINING_FLAG_CLEAR | MINING_FLAG_SET_TIER | MINING_FLAG_SET_PERM | MINING_FLAG_BLOCK_ONLY_MASK;
    /** Canonical {@code BlockMiningOverride.min_tool_tier} values (mirrors {@link McntDefs#TOOL_TIER_HAND}..{@link McntDefs#TOOL_TIER_MAX}). */
    public static final int TOOL_TIER_HAND = McntDefs.TOOL_TIER_HAND;
    public static final int TOOL_TIER_WOOD = McntDefs.TOOL_TIER_WOOD;
    public static final int TOOL_TIER_STONE = McntDefs.TOOL_TIER_STONE;
    public static final int TOOL_TIER_IRON = McntDefs.TOOL_TIER_IRON;
    public static final int TOOL_TIER_DIAMOND = McntDefs.TOOL_TIER_DIAMOND;
    public static final int TOOL_TIER_NETHERITE = McntDefs.TOOL_TIER_NETHERITE;
    public static final int TOOL_TIER_MAX = McntDefs.TOOL_TIER_MAX;

    /** Returns {@code true} when {@code op} falls in the {@code 100..199} {@link HostCallCodec} range. */
    public static boolean isHostCallOp(int op) {
        return op >= HC_BLOCK_OPS_BASE && op <= HC_BLOCK_OPS_END;
    }

    // --- ContainerInfo flags & storage_transfer_ex sentinel ---
    public static final int CONTAINER_FLAG_HAS_LOOT_TABLE = 1 << 0;
    public static final int CONTAINER_FLAG_LOCKED = 1 << 1;
    public static final int CONTAINER_FLAG_CAN_OPEN = 1 << 2;
    public static final int CONTAINER_FLAG_IS_DOUBLE = 1 << 3;
    public static final int CONTAINER_FLAG_IS_SIDED = 1 << 4;
    public static final int CONTAINER_FLAG_IN_USE = 1 << 5;
    public static final int STORAGE_SLOT_ANY = 0xFFFF;

    // --- BlockEntityInfo kinds & flags ---
    public static final int BE_KIND_OTHER = 0;
    public static final int BE_KIND_BREWING_STAND = 1;
    public static final int BE_KIND_FURNACE = 2;
    public static final int BE_KIND_SPAWNER = 3;
    public static final int BE_KIND_SKULL = 4;
    public static final int BE_KIND_BEEHIVE = 5;
    public static final int BE_KIND_JUKEBOX = 6;
    public static final int BE_KIND_BEACON = 7;
    public static final int BE_FLAG_HAS_DETAIL = 1 << 0;
    public static final int BE_FLAG_ACTIVE = 1 << 1;
    public static final int BE_FLAG_HAS_TICKER = 1 << 2;

    // --- PIO1 v1 off-heap mailbox (Java -> Blood PortBus / .PortIo bridge, 4 KiB) ---
    public static final int PORT_IO_MAILBOX_MAGIC = 0x314F4950; // "PIO1"
    public static final int PORT_IO_MAILBOX_VERSION = 1;
    public static final int PORT_IO_MAILBOX_BYTES = 4096;
    public static final int PORT_IO_MAX_SLOTS = 64;
    public static final int PORT_IO_SLOT_BYTES = 32;
    public static final int PORT_IO_SLOTS_OFF = 72;
    public static final int PORT_IO_OP_QUERY = 1;
    public static final int PORT_IO_OP_INSERT = 2;
    public static final int PORT_IO_OP_EXTRACT = 3;
    public static final int PORT_IO_STATUS_NO_PORT = 0;
    public static final int PORT_IO_STATUS_OK = 1;
    public static final int PORT_IO_STATUS_ERR = 2;
    public static final int PORT_IO_SLOT_ANY = 0xFFFF_FFFF;
    public static final int PORT_ACCESS_INSERT = 1;
    public static final int PORT_ACCESS_EXTRACT = 2;

    /** Snapshot of one {@code PortSlotView} returned in a {@code PIO1} query. */
    public record PortSlotSnapshot(long resourceHash, long amount, long capacity, int metaId, int flags) {}
    /** Empty reusable {@link PortSlotSnapshot} array. */
    public static final PortSlotSnapshot[] EMPTY_PORT_SLOTS = new PortSlotSnapshot[0];
    /** Decoded {@code PIO1} query response. */
    public record PortIoQueryResult(int status, int access, int totalSlots, PortSlotSnapshot[] slots) {}

    public static final int HC_ERR_UNBOUND = -1;
    public static final int HC_ERR_BAD_ARG = -2;
    public static final int HC_ERR_UNKNOWN_OP = -3;
    public static final int HC_ERR_TOO_SMALL = -4;
    public static final int HC_ERR_EXCEPTION = -5;

    // --- CMD_DROP_BLOCK_LOOT flags & tool_slot sentinels ---
    public static final int DROP_LOOT_INCLUDE_BE = 1 << 0;
    public static final int DROP_LOOT_SUBTRACT_CLONE = 1 << 1;
    public static final int DROP_LOOT_SPAWN_AFTER_BREAK = 1 << 2;
    public static final int DROP_LOOT_DROP_XP = 1 << 3;
    public static final int DROP_LOOT_CHECK_MAY_INTERACT = 1 << 4;
    public static final int DROP_LOOT_TO_PLAYER_INV = 1 << 5;
    public static final int DROP_LOOT_FLAGS_MASK = 0x3F;

    public static final int TOOL_SLOT_OFFHAND = 0xFFFD;
    public static final int TOOL_SLOT_MAINHAND = 0xFFFE;
    public static final int TOOL_SLOT_NONE = 0xFFFF;

    // --- WorldRead.block_tool_check flags ---
    public static final int TOOL_CHECK_KNOWN = 1;
    public static final int TOOL_CHECK_CAN_HARVEST = 2;
    public static final int TOOL_CHECK_ITEM_CORRECT = 4;
    public static final int TOOL_CHECK_NEEDS_TOOL = 8;
    public static final int TOOL_CHECK_FAST_TOOL = 16;
    public static final int TOOL_CHECK_DAMAGE_SHIFT = 8;
    public static final int TOOL_CHECK_DAMAGE_MASK = 0xFF00;

    // --- EventHit mailbox (16 B) ---
    public static final int EVENT_HIT_MAILBOX_BYTES = 16;

    // --- MLM1 v1 HOOK_LOOT_MODIFY mailbox (16 KiB) ---
    public static final int MLM1_MAGIC = 0x314D_4C4D;
    public static final int MLM1_VERSION = 1;
    public static final int LOOT_MAILBOX_BYTES = 16_384;
    public static final int LOOT_MAX_STACKS = 256;
    public static final int LOOT_MAX_EDITS = 256;
    public static final int MLM1_INFO_OFF = 8;
    public static final int MLM1_EDIT_COUNT_OFF = 88;
    public static final int MLM1_OUT_FLAGS_OFF = 92;
    public static final int MLM1_STACKS_OFF = 96;
    public static final int MLM1_EDITS_OFF = 4192;
    /** Trailing {@code MLM1} offset (past 256 * 32 B edits) for {@code LootContextParams.THIS_ENTITY} ID. */
    public static final int MLM1_THIS_ENTITY_OFF = 12_384;
    /** Trailing {@code MLM1} offset for {@code ATTACKING_ENTITY} (or {@code LAST_DAMAGE_PLAYER}) ID. */
    public static final int MLM1_ATTACKER_ENTITY_OFF = 12_392;
    /** Trailing {@code MLM1} offset for raw {@code LootContextParams.ATTACKING_ENTITY} ID (no fallback). */
    public static final int MLM1_RAW_ATTACKER_ENTITY_OFF = 12_400;
    /** Trailing {@code MLM1} offset for raw {@code LootContextParams.LAST_DAMAGE_PLAYER} ID. */
    public static final int MLM1_LAST_DAMAGE_PLAYER_OFF = 12_408;

    public static final int LOOT_FLAG_ENTITY_ON_FIRE = 1 << 0;
    public static final int LOOT_FLAG_KILLER_IS_PLAYER = 1 << 1;
    public static final int LOOT_FLAG_HAS_BLOCK = 1 << 2;
    public static final int LOOT_FLAG_HAS_ENTITY = 1 << 3;
    public static final int LOOT_FLAG_HAS_TOOL = 1 << 4;
    public static final int LOOT_FLAG_HAS_ORIGIN = 1 << 5;
    public static final int LOOT_FLAG_SILK_TOUCH = 1 << 6;

    public static final int LOOT_EDIT_ADD = 1;
    public static final int LOOT_EDIT_ADD_TABLE = 2;
    public static final int LOOT_EDIT_REPLACE = 3;
    public static final int LOOT_EDIT_REMOVE = 4;
    public static final int LOOT_EDIT_CLEAR = 5;

    /** One rolled loot stack staged into an {@code MLM1} mailbox. */
    public record LootStackEntry(long itemHash, int count, int metaId) {}

    /** One queued {@code LootEdit} read back from an {@code MLM1} mailbox. */
    public record LootEditEntry(int op, int count, int metaId, int flags, long aHash, long bHash) {}

    /** Context header for one {@code HOOK_LOOT_MODIFY} dispatch. */
    public record LootContextHeader(
        long tableHash,
        long entityTypeHash,
        long toolHash,
        long blockHash,
        int blockStateId,
        int flags,
        int toolFortune,
        int toolLooting,
        int toolSilkTouch,
        int dim,
        float luck,
        double originX,
        double originY,
        double originZ
    ) {}

    /** Writes an {@code MLM1} v1 input payload into {@code region} and resets {@code out_edit_count} to {@code 0}. */
    public static void writeLootMailbox(OffHeapRegion region, LootContextHeader hdr, List<LootStackEntry> stacks) {
        writeLootMailbox(region, hdr, stacks, 0L, 0L);
    }

    /** Writes an {@code MLM1} v1 input payload plus optional actor entity IDs into {@code region}. */
    public static void writeLootMailbox(
        OffHeapRegion region,
        LootContextHeader hdr,
        List<LootStackEntry> stacks,
        long thisEntityId,
        long attackerEntityId
    ) {
        writeLootMailbox(region, hdr, stacks, thisEntityId, attackerEntityId, attackerEntityId, 0L);
    }

    /**
     * Writes an {@code MLM1} v1 input payload plus both legacy {@code loot_actors} and raw
     * {@code loot_entities} IDs into {@code region}.
     */
    public static void writeLootMailbox(
        OffHeapRegion region,
        LootContextHeader hdr,
        List<LootStackEntry> stacks,
        long thisEntityId,
        long attackerEntityId,
        long rawAttackerEntityId,
        long lastDamagePlayerId
    ) {
        int stackCount = stacks == null ? 0 : Math.min(stacks.size(), LOOT_MAX_STACKS);
        region.putInt(0L, MLM1_MAGIC);
        region.putInt(4L, MLM1_VERSION);
        region.putLong(8L, hdr.tableHash());
        region.putLong(16L, hdr.entityTypeHash());
        region.putLong(24L, hdr.toolHash());
        region.putLong(32L, hdr.blockHash());
        region.putInt(40L, hdr.blockStateId());
        region.putInt(44L, hdr.flags());
        region.putShort(48L, (short) Math.clamp(hdr.toolFortune(), 0, 0xFFFF));
        region.putShort(50L, (short) Math.clamp(hdr.toolLooting(), 0, 0xFFFF));
        region.putShort(52L, (short) Math.clamp(hdr.toolSilkTouch(), 0, 0xFFFF));
        region.putShort(54L, (short) stackCount);
        region.putInt(56L, hdr.dim());
        region.putFloat(60L, Float.isFinite(hdr.luck()) ? hdr.luck() : 0.0f);
        region.putDouble(64L, Double.isFinite(hdr.originX()) ? hdr.originX() : 0.0d);
        region.putDouble(72L, Double.isFinite(hdr.originY()) ? hdr.originY() : 0.0d);
        region.putDouble(80L, Double.isFinite(hdr.originZ()) ? hdr.originZ() : 0.0d);
        region.putInt(MLM1_EDIT_COUNT_OFF, 0);
        region.putInt(MLM1_OUT_FLAGS_OFF, 0);
        region.putLong(MLM1_THIS_ENTITY_OFF, thisEntityId);
        region.putLong(MLM1_ATTACKER_ENTITY_OFF, attackerEntityId);
        region.putLong(MLM1_RAW_ATTACKER_ENTITY_OFF, rawAttackerEntityId);
        region.putLong(MLM1_LAST_DAMAGE_PLAYER_OFF, lastDamagePlayerId);
        for (int i = 0; i < stackCount; i++) {
            LootStackEntry s = stacks.get(i);
            long off = MLM1_STACKS_OFF + (long) i * 16L;
            region.putLong(off, s.itemHash());
            region.putInt(off + 8L, Math.max(0, s.count()));
            region.putInt(off + 12L, s.metaId());
        }
    }

    /** Reads back up to {@link #LOOT_MAX_EDITS} queued {@link LootEditEntry} records from {@code region}. */
    public static List<LootEditEntry> readLootEdits(OffHeapRegion region) {
        int rawCount = region.getInt(MLM1_EDIT_COUNT_OFF);
        if (rawCount <= 0) {
            return List.of();
        }
        int count = Math.min(rawCount, LOOT_MAX_EDITS);
        ArrayList<LootEditEntry> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            long off = MLM1_EDITS_OFF + (long) i * 32L;
            out.add(new LootEditEntry(
                region.getInt(off),
                region.getInt(off + 4L),
                region.getInt(off + 8L),
                region.getInt(off + 12L),
                region.getLong(off + 16L),
                region.getLong(off + 24L)
            ));
        }
        return out;
    }

    // --- MBX1 v1 extended block metadata snapshot ---
    public static final int MBX1_MAGIC = 0x3158_424D;
    public static final int MBX1_VERSION = 1;
    public static final int MBX1_HEADER_BYTES = 40;
    public static final int MBX1_MAX_BYTES = 32 * 1024 * 1024;
    public static final int MBX1_MAX_STATES = 1_048_576;
    public static final int MBX1_MAX_BLOCKS = 262_144;
    public static final int MBX1_MAX_FLUIDS = 65_535;
    public static final int MBX1_HOST_SELF = 0xFFFF_FFFF;

    public static final int MBX1_STATE_KNOWN = 1;
    public static final int MBX1_STATE_HAS_FLUID = 2;
    public static final int MBX1_STATE_FLUID_SOURCE = 4;

    public static final int BLOCK_META_INFESTED = 1;
    public static final int BLOCK_META_PLANT = 2;
    public static final int BLOCK_META_BONEMEALABLE = 4;

    public static final int PLANT_NONE = 0;
    public static final int PLANT_CROP = 1;
    public static final int PLANT_COCOA = 2;
    public static final int PLANT_NETHER_WART = 3;
    public static final int PLANT_SUGAR_CANE = 4;
    public static final int PLANT_CACTUS = 5;
    public static final int PLANT_BERRY_BUSH = 6;
    public static final int PLANT_OTHER_AGED = 7;

    public static final int MBX1_PLANT_MATURE = 1;
    public static final int MBX1_PLANT_BONEMEALABLE = 2;

    /** Per-block metadata entry for {@link #encodeMbx1}. */
    public record MbxBlockEntry(
        long blockHash,
        long blockItemHash,
        long cloneItemHash,
        int hostStateId,
        String className,
        int metaFlags,
        int mapColorId
    ) {
        /** Convenience constructor defaulting {@code mapColorId} to {@code 0} ({@code MapColor.NONE}). */
        public MbxBlockEntry(
            long blockHash,
            long blockItemHash,
            long cloneItemHash,
            int hostStateId,
            String className,
            int metaFlags
        ) {
            this(blockHash, blockItemHash, cloneItemHash, hostStateId, className, metaFlags, 0);
        }
    }

    /** Per-state compact entry for {@link #encodeMbx1}. */
    public record MbxStateEntry(int blockId, int lightEmission, int stateFlags, int fluidIndex1Based) {}

    /** Fluid entry for {@link #encodeMbx1}. */
    public record MbxFluidEntry(long fluidHash, long bucketItemHash) {}

    /** Sparse crop/plant state entry for {@link #encodeMbx1}. */
    public record MbxPlantEntry(int stateId, int replantStateId, int age, int maxAge, int kind, int flags) {}

    /** {@code BlockItem} hash -> default block-state ID entry for {@link #encodeMbx1}. */
    public record MbxItemMapEntry(long itemHash, int defaultStateId) {}

    /** Sparse per-state {@code clone_item_hash} override (16 B) for {@link #encodeMbx1}. */
    public record MbxCloneOverride(int stateId, long cloneItemHash) {}

    /** {@code MBX1} header flag bit 0: {@code header[36..40]} holds a non-zero {@link MbxCloneOverride} count. */
    public static final int MBX1_FLAG_CLONE_OVERRIDES = 1;

    /** Returns {@code true} when {@code raw} starts with a valid {@code MBX1} v1 header. */
    public static boolean hasValidMbx1Header(byte[] raw) {
        if (raw == null || raw.length < MBX1_HEADER_BYTES || raw.length > MBX1_MAX_BYTES) {
            return false;
        }
        return getLe32(raw, 0) == MBX1_MAGIC && getLe32(raw, 4) == MBX1_VERSION;
    }

    /** Encodes a deterministic {@code MBX1} v1 snapshot matching {@code world_mirror/block_extra.blood}. */
    public static byte[] encodeMbx1(
        List<MbxBlockEntry> blocks,
        List<MbxStateEntry> states,
        List<MbxFluidEntry> fluids,
        List<MbxPlantEntry> plants,
        List<MbxItemMapEntry> itemMap
    ) {
        return encodeMbx1(blocks, states, fluids, plants, itemMap, List.of());
    }

    /** Encodes a deterministic {@code MBX1} v1 snapshot with optional sparse per-state {@code clone_item_hash} overrides. */
    public static byte[] encodeMbx1(
        List<MbxBlockEntry> blocks,
        List<MbxStateEntry> states,
        List<MbxFluidEntry> fluids,
        List<MbxPlantEntry> plants,
        List<MbxItemMapEntry> itemMap,
        List<MbxCloneOverride> cloneOverrides
    ) {
        int bc = blocks.size();
        int sc = states.size();
        int fc = fluids.size();
        if (sc > MBX1_MAX_STATES || bc > MBX1_MAX_BLOCKS || fc > MBX1_MAX_FLUIDS) {
            throw new IllegalArgumentException("MBX1 table exceeds max bounds");
        }
        ArrayList<MbxPlantEntry> sortedPlants = new ArrayList<>(plants);
        sortedPlants.sort(Comparator.comparingInt(MbxPlantEntry::stateId));
        ArrayList<MbxItemMapEntry> sortedItems = new ArrayList<>(itemMap.size());
        for (MbxItemMapEntry e : itemMap) {
            if (e != null && e.itemHash() != 0L && e.defaultStateId() >= 0 && e.defaultStateId() < sc) {
                sortedItems.add(e);
            }
        }
        sortedItems.sort((a, b) -> Long.compareUnsigned(a.itemHash(), b.itemHash()));
        ArrayList<MbxItemMapEntry> dedupItems = new ArrayList<>(sortedItems.size());
        for (MbxItemMapEntry e : sortedItems) {
            if (dedupItems.isEmpty() || dedupItems.get(dedupItems.size() - 1).itemHash() != e.itemHash()) {
                dedupItems.add(e);
            }
        }

        ByteArrayOutputStream pool = new ByteArrayOutputStream(2048);
        Map<String, int[]> classSpans = new HashMap<>();
        int[] blockClassOff = new int[bc];
        int[] blockClassLen = new int[bc];
        for (int i = 0; i < bc; i++) {
            String cn = blocks.get(i).className();
            if (cn == null || cn.isEmpty()) {
                continue;
            }
            int[] span = classSpans.get(cn);
            if (span == null) {
                byte[] utf8 = cn.getBytes(StandardCharsets.UTF_8);
                span = new int[] { pool.size(), utf8.length };
                pool.write(utf8, 0, utf8.length);
                classSpans.put(cn, span);
            }
            blockClassOff[i] = span[0];
            blockClassLen[i] = span[1];
        }
        byte[] poolBytes = pool.toByteArray();
        ArrayList<MbxCloneOverride> dedupClones = new ArrayList<>();
        if (cloneOverrides != null && !cloneOverrides.isEmpty()) {
            ArrayList<MbxCloneOverride> sortedClones = new ArrayList<>(cloneOverrides.size());
            for (MbxCloneOverride e : cloneOverrides) {
                if (e != null && e.stateId() >= 0 && e.stateId() < sc) {
                    sortedClones.add(e);
                }
            }
            sortedClones.sort(Comparator.comparingInt(MbxCloneOverride::stateId));
            for (MbxCloneOverride e : sortedClones) {
                if (dedupClones.isEmpty() || dedupClones.get(dedupClones.size() - 1).stateId() != e.stateId()) {
                    dedupClones.add(e);
                } else {
                    dedupClones.set(dedupClones.size() - 1, e);
                }
            }
        }
        int pc = sortedPlants.size();
        int ic = dedupItems.size();
        int cc = dedupClones.size();
        long totalLong = (long) MBX1_HEADER_BYTES
            + (long) bc * 40L
            + (long) sc * 8L
            + (long) fc * 16L
            + (long) pc * 16L
            + (long) ic * 16L
            + (long) cc * 16L
            + (long) poolBytes.length;
        if (totalLong > MBX1_MAX_BYTES) {
            throw new IllegalArgumentException("MBX1 payload too large: " + totalLong);
        }
        byte[] out = new byte[(int) totalLong];
        int p = 0;
        putLe32(out, p, MBX1_MAGIC); p += 4;
        putLe32(out, p, MBX1_VERSION); p += 4;
        putLe32(out, p, sc); p += 4;
        putLe32(out, p, bc); p += 4;
        putLe32(out, p, fc); p += 4;
        putLe32(out, p, pc); p += 4;
        putLe32(out, p, ic); p += 4;
        putLe32(out, p, poolBytes.length); p += 4;
        putLe32(out, p, cc > 0 ? MBX1_FLAG_CLONE_OVERRIDES : 0); p += 4;
        putLe32(out, p, cc); p += 4;

        for (int i = 0; i < bc; i++) {
            MbxBlockEntry b = blocks.get(i);
            int host = (b.hostStateId() >= 0 && b.hostStateId() < sc) ? b.hostStateId() : MBX1_HOST_SELF;
            putLe64(out, p, b.blockHash()); p += 8;
            putLe64(out, p, b.blockItemHash()); p += 8;
            putLe64(out, p, b.cloneItemHash()); p += 8;
            putLe32(out, p, host); p += 4;
            putLe32(out, p, blockClassOff[i]); p += 4;
            putLe32(out, p, blockClassLen[i]); p += 4;
            putLe32(out, p, (b.metaFlags() & 0x07) | ((b.mapColorId() & 0x3F) << 8)); p += 4;
        }
        for (int i = 0; i < sc; i++) {
            MbxStateEntry s = states.get(i);
            if (s == null || (s.stateFlags() & MBX1_STATE_KNOWN) == 0) {
                p += 8;
                continue;
            }
            putLe32(out, p, s.blockId());
            out[p + 4] = (byte) Math.clamp(s.lightEmission(), 0, 15);
            out[p + 5] = (byte) (s.stateFlags() & 0x07);
            putLe16(out, p + 6, s.fluidIndex1Based());
            p += 8;
        }
        for (int i = 0; i < fc; i++) {
            MbxFluidEntry f = fluids.get(i);
            putLe64(out, p, f.fluidHash()); p += 8;
            putLe64(out, p, f.bucketItemHash()); p += 8;
        }
        for (int i = 0; i < pc; i++) {
            MbxPlantEntry pl = sortedPlants.get(i);
            putLe32(out, p, pl.stateId());
            putLe32(out, p + 4, (pl.replantStateId() >= 0 && pl.replantStateId() < sc) ? pl.replantStateId() : 0);
            putLe16(out, p + 8, Math.clamp(pl.age(), 0, 0xFFFF));
            putLe16(out, p + 10, Math.clamp(pl.maxAge(), 0, 0xFFFF));
            out[p + 12] = (byte) pl.kind();
            out[p + 13] = (byte) (pl.flags() & 0x03);
            putLe16(out, p + 14, 0);
            p += 16;
        }
        for (int i = 0; i < ic; i++) {
            MbxItemMapEntry im = dedupItems.get(i);
            putLe64(out, p, im.itemHash());
            putLe32(out, p + 8, im.defaultStateId());
            putLe32(out, p + 12, 0);
            p += 16;
        }
        for (int i = 0; i < cc; i++) {
            MbxCloneOverride co = dedupClones.get(i);
            putLe32(out, p, co.stateId());
            putLe32(out, p + 4, 0);
            putLe64(out, p + 8, co.cloneItemHash());
            p += 16;
        }
        System.arraycopy(poolBytes, 0, out, p, poolBytes.length);
        return out;
    }

    public static int getLe16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    public static int getLe32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    public static long getLe64(byte[] b, int off) {
        return Integer.toUnsignedLong(getLe32(b, off))
            | (Integer.toUnsignedLong(getLe32(b, off + 4)) << 32);
    }

    public static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    public static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    public static void putLe64(byte[] b, int off, long v) {
        putLe32(b, off, (int) v);
        putLe32(b, off + 4, (int) (v >>> 32));
    }

    /** Writes a {@code PIO1} v1 request header into {@code reg} (4 KiB). */
    public static void writePortIoRequest(
        OffHeapRegion reg, int op, int dim, int x, int y, int z, int face,
        int slotStart, int maxSlots, long resourceHash, int metaId, long amount, boolean simulate
    ) {
        reg.putIntLE(0L, PORT_IO_MAILBOX_MAGIC);
        reg.putShortLE(4L, (short) PORT_IO_MAILBOX_VERSION);
        reg.putByte(6L, (byte) op);
        reg.putByte(7L, (byte) face);
        reg.putByte(8L, simulate ? (byte) 1 : (byte) 0);
        reg.putByte(9L, (byte) PORT_IO_STATUS_ERR);
        reg.putByte(10L, (byte) 0);
        reg.putByte(11L, (byte) 0);
        reg.putIntLE(12L, dim);
        reg.putIntLE(16L, x);
        reg.putIntLE(20L, y);
        reg.putIntLE(24L, z);
        reg.putIntLE(28L, slotStart);
        reg.putLongLE(32L, resourceHash);
        reg.putIntLE(40L, metaId);
        reg.putIntLE(44L, Math.max(0, Math.min(PORT_IO_MAX_SLOTS, maxSlots)));
        reg.putLongLE(48L, amount);
        reg.putLongLE(56L, 0L);
        reg.putIntLE(64L, 0);
        reg.putIntLE(68L, 0);
    }

    /** Reads a {@code PIO1} v1 query response from {@code reg}. */
    public static PortIoQueryResult readPortIoQuery(OffHeapRegion reg) {
        if (reg.getIntLE(0L) != PORT_IO_MAILBOX_MAGIC) {
            return new PortIoQueryResult(PORT_IO_STATUS_ERR, 0, 0, EMPTY_PORT_SLOTS);
        }
        int status = reg.getByte(9L) & 0xFF;
        int access = reg.getByte(10L) & 0xFF;
        if (status != PORT_IO_STATUS_OK) {
            return new PortIoQueryResult(status, 0, 0, EMPTY_PORT_SLOTS);
        }
        int returned = reg.getIntLE(64L);
        int total = Math.max(0, reg.getIntLE(68L));
        if (returned <= 0 || returned > PORT_IO_MAX_SLOTS) {
            return new PortIoQueryResult(status, access, total, EMPTY_PORT_SLOTS);
        }
        PortSlotSnapshot[] slots = new PortSlotSnapshot[returned];
        for (int i = 0; i < returned; i++) {
            long base = PORT_IO_SLOTS_OFF + (long) i * PORT_IO_SLOT_BYTES;
            slots[i] = new PortSlotSnapshot(
                reg.getLongLE(base),
                reg.getLongLE(base + 8L),
                reg.getLongLE(base + 16L),
                reg.getIntLE(base + 24L),
                reg.getIntLE(base + 28L)
            );
        }
        return new PortIoQueryResult(status, access, total, slots);
    }

    /** Packs 6 outward-face weak and 6 strong redstone levels ({@code 0..15}) into 48 bits. */
    public static long packRedstoneSided(byte[] weak, int wOff, byte[] strong, int sOff) {
        long packed = 0L;
        for (int f = 0; f < 6; f++) {
            long w = Math.min(15, weak[wOff + f] & 0xFF);
            long st = Math.min(15, strong[sOff + f] & 0xFF);
            packed |= (w << (f * 4));
            packed |= (st << (24 + f * 4));
        }
        return packed;
    }

    /** Packs an omnidirectional {@code 0..15} power into all 6 weak and 6 strong nibbles. */
    public static long packRedstoneOmni(int power) {
        long p = power <= 0 ? 0L : Math.min(15, power);
        if (p == 0L) return 0L;
        return p * 0x0000_1111_1111_1111L;
    }

    /** Extracts the weak signal ({@code 0..15}) for outward face {@code 0..5}. */
    public static int unpackRedstoneWeak(long packed, int face) {
        if (face < 0 || face > 5) return 0;
        return (int) ((packed >>> (face * 4)) & 0xFL);
    }

    /** Extracts the strong (direct) signal ({@code 0..15}) for outward face {@code 0..5}. */
    public static int unpackRedstoneStrong(long packed, int face) {
        if (face < 0 || face > 5) return 0;
        return (int) ((packed >>> (24 + face * 4)) & 0xFL);
    }

    /** Returns the maximum weak or strong nibble ({@code 0..15}) in a packed 48-bit word. */
    public static int maxRedstoneNibble(long packed) {
        int m = 0;
        for (int i = 0; i < 12; i++) {
            int v = (int) ((packed >>> (i * 4)) & 0xFL);
            if (v > m) m = v;
        }
        return m;
    }

    /** Compact {@code (itemHash, count, metaId)} stack carried across {@code CRF1} and {@code HC_MATCH_CRAFTING}. */
    public record CraftStack(long itemHash, int count, int metaId) {
        public static final CraftStack EMPTY = new CraftStack(0L, 0, 0);
        public boolean isEmpty() { return itemHash == 0L || count <= 0; }
    }

    /** Result of a synchronous {@code .CraftEval} ({@code CRF1}) mailbox dispatch. */
    public record CraftEvalResult(boolean matched, boolean hasRemainders, CraftStack result, CraftStack[] remainders) {
        public static final CraftEvalResult NO_MATCH = new CraftEvalResult(false, false, CraftStack.EMPTY, new CraftStack[0]);
    }

    /** Reply from a synchronous {@code .BlockEvent} ({@code BEV1}) mailbox dispatch. */
    public record BlockEventReply(int flags, int damage, int shrink) {
        public static final BlockEventReply PASS = new BlockEventReply(0, 0, 0);
        public boolean cancelled() { return (flags & BEV_REPLY_CANCEL) != 0; }
        public boolean silent() { return (flags & BEV_REPLY_SILENT) != 0; }
        public boolean hasFallDist() { return (flags & BEV_REPLY_SET_FALL_DIST) != 0; }
    }

    /** Writes a {@code CRF1} v1 request into {@code reg}. */
    public static void writeCraftEvalRequest(
        OffHeapRegion reg, long recipeHash, int width, int height, CraftStack[] slots
    ) {
        writeCraftEvalRequest(reg, recipeHash, width, height, slots, CRAFT_KIND_CRAFTING, 0);
    }

    /** Writes a {@code CRF1} v1 request with an explicit {@code CRAFT_KIND_*} and optional {@code playerId}. */
    public static void writeCraftEvalRequest(
        OffHeapRegion reg, long recipeHash, int width, int height, CraftStack[] slots, int kind, int playerId
    ) {
        writeCraftEvalRequest(reg, recipeHash, width, height, slots, kind, playerId, 0L);
    }

    /**
     * Writes a {@code CRF1} v1 request with an explicit {@code CRAFT_KIND_*}, optional {@code playerId},
     * and optional {@code nsHash} ({@code xxh64(namespace, 0)}; {@code 0L} broadcasts to all subscribers).
     */
    public static void writeCraftEvalRequest(
        OffHeapRegion reg, long recipeHash, int width, int height, CraftStack[] slots, int kind, int playerId, long nsHash
    ) {
        reg.putIntLE(0L, CRAFT_EVAL_MAILBOX_MAGIC);
        reg.putIntLE(4L, CRAFT_EVAL_MAILBOX_VERSION);
        reg.putByte(8L, (byte) width);
        reg.putByte(9L, (byte) height);
        reg.putByte(10L, (byte) CRAFT_STATUS_NO_MATCH);
        reg.putByte(11L, (byte) 0);
        reg.putIntLE(12L, kind);
        reg.putLongLE(16L, recipeHash);
        reg.putIntLE(CRAFT_PLAYER_ID_OFF, playerId);
        reg.putIntLE(CRAFT_PLAYER_ID_OFF + 4L, 0);
        reg.putLongLE(CRAFT_NS_HASH_OFF, nsHash);
        int n = Math.min(CRAFT_GRID_MAX_SLOTS, Math.max(0, width * height));
        for (int i = 0; i < CRAFT_GRID_MAX_SLOTS; i++) {
            long off = CRAFT_IN_SLOTS_OFF + (long) i * CRAFT_STACK_BYTES;
            CraftStack cs = (slots != null && i < n && i < slots.length && slots[i] != null) ? slots[i] : CraftStack.EMPTY;
            if (cs.isEmpty()) {
                reg.putLongLE(off, 0L);
                reg.putIntLE(off + 8L, 0);
                reg.putIntLE(off + 12L, 0);
            } else {
                reg.putLongLE(off, cs.itemHash());
                reg.putIntLE(off + 8L, cs.count());
                reg.putIntLE(off + 12L, cs.metaId());
            }
        }
    }

    /** Reads a {@code CRF1} v1 reply from {@code reg} for a {@code width * height} grid. */
    public static CraftEvalResult readCraftEvalResult(OffHeapRegion reg, int slotCount) {
        if (reg.getIntLE(0L) != CRAFT_EVAL_MAILBOX_MAGIC || (reg.getByte(10L) & 0xFF) != CRAFT_STATUS_MATCHED) {
            return CraftEvalResult.NO_MATCH;
        }
        int kind = reg.getIntLE(12L);
        long rh = reg.getLongLE(CRAFT_OUT_RESULT_OFF);
        int rc = reg.getIntLE(CRAFT_OUT_RESULT_OFF + 8L);
        int rm = reg.getIntLE(CRAFT_OUT_RESULT_OFF + 12L);
        if (rh == 0L || rc <= 0) {
            if (kind == CRAFT_KIND_REMAINDER && rh == 0L && rc == 0 && rm == 0) {
                return new CraftEvalResult(true, false, CraftStack.EMPTY, new CraftStack[0]);
            }
            return CraftEvalResult.NO_MATCH;
        }
        if (rm == ComponentInternBridge.META_ID_INVALID) {
            return CraftEvalResult.NO_MATCH;
        }
        boolean hasRem = (reg.getByte(11L) & 0xFF) != 0;
        int n = Math.min(CRAFT_GRID_MAX_SLOTS, Math.max(0, slotCount));
        CraftStack[] rems = hasRem ? new CraftStack[n] : new CraftStack[0];
        if (hasRem) {
            for (int i = 0; i < n; i++) {
                long off = CRAFT_OUT_REM_OFF + (long) i * CRAFT_STACK_BYTES;
                long h = reg.getLongLE(off);
                int c = reg.getIntLE(off + 8L);
                int m = reg.getIntLE(off + 12L);
                if (h == 0L || c <= 0) {
                    rems[i] = CraftStack.EMPTY;
                } else if (m == ComponentInternBridge.META_ID_INVALID) {
                    return CraftEvalResult.NO_MATCH;
                } else {
                    rems[i] = new CraftStack(h, c, m);
                }
            }
        }
        return new CraftEvalResult(true, hasRem, new CraftStack(rh, rc, rm), rems);
    }

    /** Writes a {@code BEV1} v1 request into {@code reg} and clears the reply header. */
    public static void writeBlockEventRequest(
        OffHeapRegion reg, int kind, int face, int slot, int aux, int flags,
        int dim, int x, int y, int z, int srcX, int srcY, int srcZ,
        int defId, int stateId, long blockHash, long entityId,
        long itemHash, int itemCount, int itemMeta
    ) {
        reg.putIntLE(0L, BLOCK_EVENT_MAILBOX_MAGIC);
        reg.putIntLE(4L, BLOCK_EVENT_MAILBOX_VERSION);
        long b = 8L;
        reg.putByte(b, (byte) kind);
        reg.putByte(b + 1L, (byte) face);
        reg.putByte(b + 2L, (byte) slot);
        reg.putByte(b + 3L, (byte) aux);
        reg.putIntLE(b + 4L, flags);
        reg.putIntLE(b + 8L, dim);
        reg.putIntLE(b + 12L, x);
        reg.putIntLE(b + 16L, y);
        reg.putIntLE(b + 20L, z);
        reg.putIntLE(b + 24L, srcX);
        reg.putIntLE(b + 28L, srcY);
        reg.putIntLE(b + 32L, srcZ);
        reg.putIntLE(b + 36L, defId);
        reg.putIntLE(b + 40L, stateId);
        reg.putIntLE(b + 44L, 0);
        reg.putLongLE(b + 48L, blockHash);
        reg.putLongLE(b + 56L, entityId);
        reg.putLongLE(b + 64L, itemHash);
        reg.putIntLE(b + 72L, Math.max(0, itemCount));
        reg.putIntLE(b + 76L, itemMeta);
        reg.putLongLE(b + 80L, 0L);
        reg.putLongLE(b + 88L, 0L);
        reg.putIntLE(104L, 0);
        reg.putIntLE(108L, 0);
        reg.putIntLE(112L, 0);
        reg.putIntLE(116L, 0);
    }

    /** Reads a {@code BEV1} v1 reply from {@code reg}. */
    public static BlockEventReply readBlockEventReply(OffHeapRegion reg) {
        if (reg.getIntLE(0L) != BLOCK_EVENT_MAILBOX_MAGIC || reg.getIntLE(116L) == 0) {
            return BlockEventReply.PASS;
        }
        int flags = reg.getIntLE(104L) & BEV_REPLY_FLAGS_MASK;
        int dmg = Math.max(0, reg.getIntLE(108L));
        int shr = Math.max(0, reg.getIntLE(112L));
        return new BlockEventReply(flags, dmg, shr);
    }
}
