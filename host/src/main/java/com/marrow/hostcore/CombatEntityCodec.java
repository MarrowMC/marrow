package com.marrow.hostcore;

/**
 * Shared wire constants and {@code CFG_HOST_SYNC_CALL} opcodes ({@code 500..599}) for entity,
 * combat, cooking, projectile, and brewing operations.
 */
public final class CombatEntityCodec {
    private CombatEntityCodec() {}

    /** Inclusive start of {@link CombatEntityCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int COMBAT_ENTITY_SYNC_OP_BASE = 500;
    /** Inclusive end of {@link CombatEntityCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int COMBAT_ENTITY_SYNC_OP_END = 599;

    /** Server-side single-item cooking recipe lookup ({@code WorldRead.match_cooking}). */
    public static final int SYNC_OP_MATCH_COOKING = 500;
    /** Merge or restore a bounded SNBT {@code DataComponentPatch} on an item's default components. */
    public static final int SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS_SNBT = 501;
    /** Server-only validated Minecraft explosion ({@code WorldWrite.explode}). */
    public static final int SYNC_OP_EXPLODE = 502;
    /** Spawn a custom {@code MENB} projectile from a 128-byte {@code ProjectileSpawnSpec}. */
    public static final int SYNC_OP_SPAWN_PROJECTILE_EX = 503;
    /** Update a live Marrow projectile's state ({@code PROJ_STATE_*}, 48 B). */
    public static final int SYNC_OP_PROJECTILE_SET_STATE = 504;
    /** Query {@code Player.getAttackStrengthScale(adjustTicks)} (8 B -> 4 B float). */
    public static final int SYNC_OP_PLAYER_ATTACK_STRENGTH = 505;
    /** Call {@code Player.startUsingItem(hand)} or {@code stopUsingItem()} (8 B -> 1 B bool). */
    public static final int SYNC_OP_PLAYER_START_USING_ITEM = 506;
    /** Set the custom output stack/costs (or all-zero veto) for the active {@code .AnvilEval} dispatch (24 B -> 1 B bool). */
    public static final int SYNC_OP_ANVIL_SET_RESULT = 507;
    /** Client-only: read the local player's interpolated item-use state (4 B -> 20 B). */
    public static final int SYNC_OP_LOCAL_PLAYER_USE_STATE = 508;
    /** Common: list {@code BuiltInRegistries.POTION} summary records (8 B -> 4 + 32*N B). */
    public static final int SYNC_OP_POTION_LIST = 509;
    /** Common: resolve a potion {@code xxh64} hash to its {@code "ns:path"} ID (8 B -> 4 + len B). */
    public static final int SYNC_OP_POTION_ID = 510;
    /** Server-only: serialize a non-player saveable entity to bounded UTF-8 SNBT (16 B -> 8 + len B). */
    public static final int SYNC_OP_ENTITY_SAVE_NBT = 511;
    /** Server-only: execute bounded extra {@code BlockEntityTicker} ticks (20 B -> 2 B u16). */
    public static final int SYNC_OP_TICK_BLOCK_ENTITY = 512;
    /** Server-only: set/clear per-slot {@code ENT_CTRL_*} entity control flags (20 B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_SET_FLAGS = 513;
    /** Server-only: set/clear a {@code Mob}'s target and optional timed ignore veto (32 B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_SET_TARGET = 514;
    /** Server-only: set an entity's air supply clamped to {@code [0, maxAir]} (12 B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_SET_AIR_SUPPLY = 515;
    /** Server-only: set/clear a per-player, per-position break-speed multiplier (32 B -> 1 B bool). */
    public static final int SYNC_OP_PLAYER_SET_BREAK_SPEED_MULT = 516;
    /** Mutating server-only sync op: {@code WorldWrite.entity_set_size} ({@code 16 B -> 1 B}). */
    public static final int SYNC_OP_ENTITY_SET_SIZE = 517;
    /** Server-only: query {@code LivingEntity.getExperienceReward} (12 B -> 4 B i32). */
    public static final int SYNC_OP_ENTITY_XP_REWARD = 518;
    /** Server-only: match a {@code RecipeType.BREWING} recipe (36 B -> 16 B stack). */
    public static final int SYNC_OP_MATCH_BREWING = 519;
    /** Common: read resolved {@code PotionContents.getAllEffects()} (16 B -> 4 + 20*N B). */
    public static final int SYNC_OP_ITEM_POTION_EFFECTS = 520;
    /** Server-only: query {@code ChunkGenerator.getMobsAt} weighted spawn list (24 B -> 4 + 16*N B). */
    public static final int SYNC_OP_BIOME_MOBS_AT = 521;
    /** Common: read {@code DataComponents.FIREWORKS} summary (12 B -> 12 B). */
    public static final int SYNC_OP_ITEM_FIREWORKS_INFO = 522;
    /** Server-only: invoke {@code Shearable.shear} with optional drop capture (28 B -> 4 + 16*N B). */
    public static final int SYNC_OP_ENTITY_SHEAR = 523;
    /** Server-only: roll a {@code LootTable} ({@code CHEST}/{@code FISHING}/{@code ENTITY}/{@code GIFT}) (72 B -> 4 + 16*N B). */
    public static final int SYNC_OP_ROLL_LOOT_TABLE = 524;
    /** Server-only: roll {@code EnchantmentHelper.enchantItem} (40 B -> 16 B stack). */
    public static final int SYNC_OP_ENCHANT_ITEM_RANDOM = 525;
    /** Server-only: call {@code ServerLevel.destroyBlockProgress} (24 B -> 1 B bool). */
    public static final int SYNC_OP_SET_BLOCK_DESTROY_PROGRESS = 526;
    /** Server-only: call {@code Player.startAutoSpinAttack} (12 B -> 1 B bool). */
    public static final int SYNC_OP_PLAYER_SPIN_ATTACK = 527;
    /** Server-only: set or clear a non-player entity's custom name (16 + len B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_SET_CUSTOM_NAME = 528;
    /** Server-only, read-only: read a {@code Mob}'s existing {@code PathNavigation} (12 B -> 1 B absent or 28 + 12*N B, N <= 128). */
    public static final int SYNC_OP_ENTITY_NAVIGATION = 529;
    /** Common, read-only: resolve an entity's live owner ID (8 B -> 1 B absent or 9 B present + u64). */
    public static final int SYNC_OP_ENTITY_OWNER = 531;
    /** Both-side, side-local, read-only: read an {@code OwnableEntity}'s owner UUID (8 B -> 1 B absent or 17 B present + hi/lo u64 LE). */
    public static final int SYNC_OP_ENTITY_OWNER_UUID = 564;
    /** Server-only, read-only: query {@code Entity.isAlliedTo(Entity)} (16 B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_ALLIED = 549;
    /** Server-only, mutating: replace the calling slot's watched vanilla projectile {@code EntityType} hashes (8 + 8*N B -> 1 B bool, N <= 64). */
    public static final int SYNC_OP_PROJECTILE_WATCH = 550;
    /** Maximum watched projectile {@code EntityType} hashes per mod slot. */
    public static final int PROJECTILE_WATCH_MAX_PER_SLOT = 64;
    /** Maximum total watched projectile {@code (slot, EntityType)} entries across all mod slots. */
    public static final int PROJECTILE_WATCH_MAX_GLOBAL = 512;
    /** Fixed host-sync request header size for {@link #SYNC_OP_PROJECTILE_WATCH} ({@code slot:u32, count:u32}). */
    public static final int PROJECTILE_WATCH_HDR_BYTES = 8;
    /** Maximum host-sync request size for {@link #SYNC_OP_PROJECTILE_WATCH} ({@code 8 + 8 * 64 = 520} B). */
    public static final int PROJECTILE_WATCH_MAX_REQ_BYTES =
        PROJECTILE_WATCH_HDR_BYTES + PROJECTILE_WATCH_MAX_PER_SLOT * 8;
    /** Request byte size for {@link #SYNC_OP_ENTITY_ALLIED} ({@code a:u64, b:u64}). */
    public static final int ENTITY_ALLIED_REQ_BYTES = 16;
    /** Server-only, read-only {@code WorldRead.entity_can_take_effect}: {@code entity:u64@0, effect_hash:u64@8, amplifier:u8@16, pad[3]=0@17 -> ok:u8}. */
    public static final int SYNC_OP_ENTITY_CAN_TAKE_EFFECT = 559;
    /** Exact request byte size for {@link #SYNC_OP_ENTITY_CAN_TAKE_EFFECT}. */
    public static final int ENTITY_CAN_TAKE_EFFECT_REQ_BYTES = 20;
    /** Read a client-tracked {@code Arrow}'s synced potion color ({@code WorldRead.arrow_color}, client-only, read-only). */
    public static final int SYNC_OP_ARROW_COLOR = 542;
    /** Exact request byte length for {@link #SYNC_OP_ARROW_COLOR} ({@code entity: u64} LE). */
    public static final int ARROW_COLOR_REQ_BYTES = 8;
    /** Exact present response byte length for {@link #SYNC_OP_ARROW_COLOR} ({@code present: u8, rgba: u32} LE). */
    public static final int ARROW_COLOR_RESP_BYTES = 5;
    /** Read a loaded {@code LivingEntity}'s {@code getMaxHealth()} on the calling side ({@code WorldRead.entity_max_health}, read-only). */
    public static final int SYNC_OP_ENTITY_MAX_HEALTH = 546;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_MAX_HEALTH} ({@code entity: u64} LE). */
    public static final int ENTITY_MAX_HEALTH_REQ_BYTES = 8;
    /** Exact present response byte length for {@link #SYNC_OP_ENTITY_MAX_HEALTH} ({@code present: u8, max_health: f32} LE). */
    public static final int ENTITY_MAX_HEALTH_RESP_BYTES = 5;
    /** Read an entity's {@code getVehicle().getPassengerRidingPosition(entity)} on the calling side (read-only). */
    public static final int SYNC_OP_ENTITY_RIDING_POSITION = 551;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_RIDING_POSITION} ({@code entity: u64} LE). */
    public static final int ENTITY_RIDING_POS_REQ_BYTES = 8;
    /** Exact present response byte length for {@link #SYNC_OP_ENTITY_RIDING_POSITION} ({@code present: u8, x/y/z: f64} LE). */
    public static final int ENTITY_RIDING_POS_RESP_BYTES = 25;
    /** Read an entity's sub-part AABBs (e.g. {@code EnderDragon.getSubEntities()}) on the calling side (read-only). */
    public static final int SYNC_OP_ENTITY_PARTS = 552;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_PARTS} ({@code entity: u64} LE). */
    public static final int ENTITY_PARTS_REQ_BYTES = 8;
    /** Fixed response header byte length for {@link #SYNC_OP_ENTITY_PARTS} ({@code count: u32} LE). */
    public static final int ENTITY_PARTS_HDR_BYTES = 4;
    /** Byte length of one sub-part AABB ({@code 6 * f64} LE). */
    public static final int ENTITY_PART_BYTES = 48;
    /** Maximum number of sub-part AABBs returned by {@link #SYNC_OP_ENTITY_PARTS}. */
    public static final int ENTITY_PARTS_MAX = 16;
    /** Maximum response byte length for {@link #SYNC_OP_ENTITY_PARTS} ({@code 4 + 16 * 48 = 772}). */
    public static final int ENTITY_PARTS_MAX_RESP_BYTES = ENTITY_PARTS_HDR_BYTES + ENTITY_PARTS_MAX * ENTITY_PART_BYTES;
    /** Read a {@code Leashable} entity's live {@code getLeashHolder()} on the calling side (read-only). */
    public static final int SYNC_OP_ENTITY_LEASH_HOLDER = 553;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_LEASH_HOLDER} ({@code entity: u64} LE). */
    public static final int ENTITY_LEASH_HOLDER_REQ_BYTES = 8;
    /** Exact response byte length for {@link #SYNC_OP_ENTITY_LEASH_HOLDER} ({@code holder: u64} LE; {@code 0} = null). */
    public static final int ENTITY_LEASH_HOLDER_RESP_BYTES = 8;
    /** Client-only: read the local player's live {@code EntityId} ({@code WorldRead.local_player_entity}, read-only). */
    public static final int SYNC_OP_LOCAL_PLAYER_ENTITY = 554;
    /** Exact request byte length for {@link #SYNC_OP_LOCAL_PLAYER_ENTITY} (empty, 0 B). */
    public static final int LOCAL_PLAYER_ENTITY_REQ_BYTES = 0;
    /** Exact response byte length for {@link #SYNC_OP_LOCAL_PLAYER_ENTITY} ({@code entity: u64} LE; {@code 0} = null). */
    public static final int LOCAL_PLAYER_ENTITY_RESP_BYTES = 8;
    /** Read a {@code PrimedTnt}, primed {@code SulfurCube}, or primed {@code MinecartTNT} entity's remaining fuse ticks on the calling side ({@code WorldRead.entity_fuse}, read-only). */
    public static final int SYNC_OP_ENTITY_FUSE = 555;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_FUSE} ({@code entity: u64} LE). */
    public static final int ENTITY_FUSE_REQ_BYTES = 8;
    /** Exact response byte length for {@link #SYNC_OP_ENTITY_FUSE} ({@code fuse: i32} LE; {@code -1} = absent/non-TNT). */
    public static final int ENTITY_FUSE_RESP_BYTES = 4;
    /** Both-side, side-local, read-only {@code WorldRead.entity_frozen_ticks} ({@code entity:u64 -> ticks:i32}, {@code -1} = absent). */
    public static final int SYNC_OP_ENTITY_FROZEN_TICKS = 560;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_FROZEN_TICKS}. */
    public static final int ENTITY_FROZEN_TICKS_REQ_BYTES = 8;
    /** Exact response byte length for {@link #SYNC_OP_ENTITY_FROZEN_TICKS}. */
    public static final int ENTITY_FROZEN_TICKS_RESP_BYTES = 4;
    /** Server-only, mutating {@code WorldWrite.entity_set_frozen_ticks} ({@code entity:u64@0, ticks:i32@8 -> ok:u8}). */
    public static final int SYNC_OP_ENTITY_SET_FROZEN_TICKS = 561;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_SET_FROZEN_TICKS}. */
    public static final int ENTITY_SET_FROZEN_TICKS_REQ_BYTES = 12;
    /** Upper clamp bound for {@link #SYNC_OP_ENTITY_SET_FROZEN_TICKS}. */
    public static final int ENTITY_FROZEN_TICKS_MAX = 1200;
    /** Vanilla {@code Entity.getTicksRequiredToFreeze()} threshold in {@code 26.4.1}. */
    public static final int ENTITY_FROZEN_TICKS_REQUIRED = 140;
    /** Server-only, read-only {@code WorldRead.entity_fire_ticks} ({@code entity:u64 -> ticks:i32}, {@code -1} = absent). */
    public static final int SYNC_OP_ENTITY_FIRE_TICKS = 563;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_FIRE_TICKS}. */
    public static final int ENTITY_FIRE_TICKS_REQ_BYTES = 8;
    /** Exact response byte length for {@link #SYNC_OP_ENTITY_FIRE_TICKS}. */
    public static final int ENTITY_FIRE_TICKS_RESP_BYTES = 4;
    /** Server-only, read-only {@code WorldRead.explosion_target_removed} ({@code kind:u8@0, pad:u8[3]@1, index:u32@4 -> removed:u8}). */
    public static final int SYNC_OP_EXPLOSION_TARGET_REMOVED = 562;
    /** Exact request byte length for {@link #SYNC_OP_EXPLOSION_TARGET_REMOVED}. */
    public static final int EXPLOSION_TARGET_REMOVED_REQ_BYTES = 8;
    /** Set or clear per-entity hurt/death sound overrides on a Marrow living entity ({@code WorldWrite.entity_set_sounds}, mutating, server-only). */
    public static final int SYNC_OP_ENTITY_SET_SOUNDS = 556;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_SET_SOUNDS} ({@code entity: u64, hurt_hash: u64, death_hash: u64} LE). */
    public static final int ENTITY_SET_SOUNDS_REQ_BYTES = 24;
    /** Exact response byte length for {@link #SYNC_OP_ENTITY_SET_SOUNDS} ({@code ok: u8}). */
    public static final int ENTITY_SET_SOUNDS_RESP_BYTES = 1;
    /** Vanilla {@code Arrow.NO_EFFECT_COLOR} sentinel returned by {@code Arrow.getColor()} when no potion is set. */
    public static final int ARROW_NO_EFFECT_COLOR = -1;

    /** Converts a non-{@code -1} {@code Arrow.getColor()} value ({@code 0xAARRGGBB} or 24-bit {@code 0x00RRGGBB}) to opaque canonical {@code 0xRRGGBBAA}. */
    public static int arrowColorToRgba(int rawColor) {
        return ((rawColor & 0x00FF_FFFF) << 8) | 0xFF;
    }
    /** Server-only: merge bounded SNBT into an existing non-player entity (12 + len B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_MERGE_NBT = 534;
    /** Server-only, read-only: read active {@code .TradePrices} offers (4 B -> 4 + 32*N B, N <= 64). */
    public static final int SYNC_OP_TRADE_PRICE_OFFERS = 532;
    /** Server-only, mutating: set clamped {@code MerchantOffer.specialPriceDiff} during {@code .TradePrices} (8 B -> 1 B bool). */
    public static final int SYNC_OP_TRADE_SET_PRICE_DIFF = 533;
    /** Server-only, mutating: roll a villager profession's offers for level {@code 1..=5} into SNBT without mutating the villager (16 B -> 8 + copy B). */
    public static final int SYNC_OP_VILLAGER_ROLL_OFFERS = 537;
    /** Server-only, mutating: synchronously replace an {@code AbstractVillager}'s offers from bounded SNBT (12 + len B -> 1 B bool). */
    public static final int SYNC_OP_VILLAGER_SET_OFFERS = 538;

    // --- WorldWrite.villager_roll_offers / villager_set_offers wire bounds ---
    public static final int VILLAGER_LEVEL_MIN = 1;
    public static final int VILLAGER_LEVEL_MAX = 5;
    public static final int VILLAGER_OFFERS_MAX_COUNT = 64;
    public static final int VILLAGER_OFFERS_SNBT_MAX_BYTES = 65_536;
    public static final int VILLAGER_ROLL_OFFERS_REQ_BYTES = 16;
    public static final int VILLAGER_SET_OFFERS_HDR_BYTES = 12;
    public static final int VILLAGER_SET_OFFERS_MAX_REQ_BYTES =
        VILLAGER_SET_OFFERS_HDR_BYTES + VILLAGER_OFFERS_SNBT_MAX_BYTES;

    // --- .TradePrices offer read/write wire bounds ---
    public static final int TRADE_PRICE_MAX_OFFERS = 64;
    public static final int TRADE_PRICE_OFFER_BYTES = 32;
    public static final int TRADE_PRICE_OFFERS_REQ_BYTES = 4;
    public static final int TRADE_PRICE_OFFERS_MAX_RESP_BYTES = 4 + TRADE_PRICE_MAX_OFFERS * TRADE_PRICE_OFFER_BYTES;
    public static final int TRADE_SET_PRICE_DIFF_REQ_BYTES = 8;

    /**
     * Clamps {@code diff} so {@code baseCount + demandDiff + diff} cannot overflow 32-bit
     * {@code int} or drop below {@code 1} in Minecraft {@code 26.4.1}
     * {@code MerchantOffer.getModifiedCostCount}, and stays at most {@code maxStackSize}
     * (preserving {@code 0} when {@code baseCount + demandDiff} already exceeds
     * {@code maxStackSize}).
     */
    public static int clampTradePriceDiff(int baseCount, int demandDiff, int maxStackSize, int diff) {
        long base = Math.max(1, baseCount);
        long dem = Math.max(0, demandDiff);
        long maxStack = Math.max(1, maxStackSize);
        long bpd = base + dem;
        long minDiff = 1L - bpd;
        long rawMax = maxStack - bpd;
        long maxDiff = (bpd <= Integer.MAX_VALUE && rawMax < 0L) ? 0L : rawMax;
        long clamped = Math.clamp((long) diff, minDiff, maxDiff);
        return Math.clamp(clamped, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    /** Server-only: install, replace, or remove a per-slot {@code MeleeAttackGoal} on a goal-driven {@code PathfinderMob} (24 B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_SET_MELEE = 540;
    /** {@code WorldWrite.set_minecart_max_speed}: {@code slot:u32@0, entity:u64@4, speed:f32@12 -> ok:u8}. */
    public static final int SYNC_OP_SET_MINECART_MAX_SPEED = 557;
    /** Server-only, mutating {@code WorldWrite.mob_target_rule}: {@code slot:u32@0, mob_type:u64@4, target_type:u64@12, rule:i32@20 -> ok:u8}. */
    public static final int SYNC_OP_MOB_TARGET_RULE = 565;
    /** Server-only: play a vanilla swing or broadcast an {@code EntityEvent} on a non-player entity (12 B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_ANIMATE = 566;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_ANIMATE} ({@code entity:u64, action:u32}). */
    public static final int ENTITY_ANIMATE_REQ_BYTES = 12;
    /** {@code WorldWrite.entity_animate}: vanilla {@code EntityEvent.START_ATTACKING}. */
    public static final int ENTITY_ANIM_ATTACK = 4;
    /** {@code WorldWrite.entity_animate}: vanilla {@code EntityEvent.STOP_ATTACKING}. */
    public static final int ENTITY_ANIM_STOP_ATTACK = 5;
    /** Highest raw {@code EntityEvent} byte accepted by {@link #SYNC_OP_ENTITY_ANIMATE}. */
    public static final int ENTITY_ANIM_EVENT_MAX = 255;
    /** {@code WorldWrite.entity_animate}: swing main hand with held item's attack {@code SwingAnimation}. */
    public static final int ENTITY_ANIM_SWING_MAIN_HAND = 256;
    /** {@code WorldWrite.entity_animate}: swing off hand with held item's attack {@code SwingAnimation}. */
    public static final int ENTITY_ANIM_SWING_OFF_HAND = 257;
    /** Highest valid {@code action} accepted by {@link #SYNC_OP_ENTITY_ANIMATE}. */
    public static final int ENTITY_ANIM_MAX = ENTITY_ANIM_SWING_OFF_HAND;

    /** Returns {@code true} when {@code action} is in {@code 0..=257} (unsigned). */
    public static boolean isValidEntityAnimAction(int action) {
        return action >= 0 && action <= ENTITY_ANIM_MAX;
    }
    /** Exact host-call request byte length for {@link #SYNC_OP_MOB_TARGET_RULE}. */
    public static final int MOB_TARGET_RULE_HC_REQ_BYTES = 24;
    /** {@code WorldWrite.mob_target_rule}: forbid {@code mob_type} from attacking {@code target_type} (wins over allow and vanilla). */
    public static final int MOB_TARGET_DENY = -1;
    /** {@code WorldWrite.mob_target_rule}: clear this mod slot's rule. */
    public static final int MOB_TARGET_DEFAULT = 0;
    /** {@code WorldWrite.mob_target_rule}: allow {@code mob_type} to attack {@code target_type}. */
    public static final int MOB_TARGET_ALLOW = 1;
    /** Maximum active {@code (slot, mob_type, target_type)} rules across all mod slots. */
    public static final int MOB_TARGET_RULE_MAX_TOTAL = 4096;
    /** Maximum active {@code (mob_type, target_type)} rules per mod slot. */
    public static final int MOB_TARGET_RULE_MAX_PER_SLOT = 1024;
    /** Normalizes any {@code rule} to {@code -1} (deny), {@code 0} (default/clear), or {@code 1} (allow). */
    public static int normalizeMobTargetRule(int rule) {
        return rule < 0 ? MOB_TARGET_DENY : (rule > 0 ? MOB_TARGET_ALLOW : MOB_TARGET_DEFAULT);
    }
    /** Server-only, mutating: override critical-hit flag/factor during {@code .PlayerCrit} (8 B -> 1 B bool; 1 B internal commit/rollback). */
    public static final int SYNC_OP_CRIT_SET = 558;
    /** Exact mod-facing request byte length for {@link #SYNC_OP_CRIT_SET}. */
    public static final int CRIT_SET_REQ_BYTES = 8;
    /** Internal 1-byte control command committing the current slot's staged {@code .PlayerCrit} override. */
    public static final byte CRIT_SET_COMMIT = 1;
    /** Internal 1-byte control command rolling back a trapped slot's staged {@code .PlayerCrit} override. */
    public static final byte CRIT_SET_ROLLBACK = 2;
    /** Sentinel {@code factor} keeping the current (or vanilla {@code 1.5f}) critical-hit multiplier. */
    public static final float CRIT_FACTOR_KEEP = -1.0f;
    /** Vanilla Minecraft {@code 26.4.1} critical-hit base-damage multiplier ({@code 1.5f}). */
    public static final float CRIT_FACTOR_VANILLA = 1.5f;
    /** Maximum inclusive critical-hit multiplier accepted by {@link #SYNC_OP_CRIT_SET}. */
    public static final float CRIT_FACTOR_MAX = 16.0f;

    /** Returns {@code true} when {@code factor} is {@link #CRIT_FACTOR_KEEP} or finite in {@code [0.0f, 16.0f]}. */
    public static boolean isValidCritFactor(float factor) {
        return Float.isFinite(factor) && (factor == CRIT_FACTOR_KEEP || (factor >= 0.0f && factor <= CRIT_FACTOR_MAX));
    }
    /** Exact host-call request byte length for {@link #SYNC_OP_SET_MINECART_MAX_SPEED}. */
    public static final int MINECART_MAX_SPEED_HC_REQ_BYTES = 16;
    /** Maximum minecart top speed in blocks/tick accepted by {@link #SYNC_OP_SET_MINECART_MAX_SPEED} (vanilla is {@code 0.4f}; {@code 10.0f} is 200 blocks/s, well under {@code MAX_MINECART_SPEED}'s 1000 blocks/s). */
    public static final float MINECART_MAX_SPEED_LIMIT = 10.0f;
    /** Maximum active minecart max-speed overrides per mod slot. */
    public static final int MINECART_MAX_SPEED_MAX_PER_SLOT = 4096;
    /** Returns {@code true} when {@code speed} is finite and {@code <= 10.0f} (finite {@code < 0.0f} clears). */
    public static boolean isValidMinecartMaxSpeed(float speed) {
        return Float.isFinite(speed) && speed <= MINECART_MAX_SPEED_LIMIT;
    }
    /** Server-only, read-only: read the active {@code .ChatMessage} signed UTF-8 text (0 B -> 4 B i32 total + UTF-8 prefix). */
    public static final int SYNC_OP_CHAT_MESSAGE_TEXT = 543;
    /** Server-only, mutating: stage, commit, or roll back a {@code .ChatMessage} JSON component override (1 + len B -> 1 B bool). */
    public static final int SYNC_OP_CHAT_MESSAGE_SET = 544;
    /** Server-only, mutating: release a loaded {@code Villager}'s 4 POI claims and erase their memories (8 B -> 1 B bool). */
    public static final int SYNC_OP_VILLAGER_RELEASE_POIS = 545;
    /** Exact request byte length for {@link #SYNC_OP_VILLAGER_RELEASE_POIS} ({@code entity: u64} LE). */
    public static final int VILLAGER_RELEASE_POIS_REQ_BYTES = 8;
    /** Server-only, read-only: read a present {@code ServerPlayer}'s {@code Player.getScore()} (4 B -> 4 B i32; works during {@code .PlayerDeath}). */
    public static final int SYNC_OP_PLAYER_SCORE = 547;
    /** Exact request byte length for {@link #SYNC_OP_PLAYER_SCORE} ({@code player_id: u32} LE). */
    public static final int PLAYER_SCORE_REQ_BYTES = 4;
    /** Exact response byte length for {@link #SYNC_OP_PLAYER_SCORE} ({@code score: i32} LE). */
    public static final int PLAYER_SCORE_RESP_BYTES = 4;
    /** Maximum UTF-8 byte length of the active {@code .ChatMessage} signed text. */
    public static final int CHAT_MESSAGE_TEXT_MAX_BYTES = 1_024;
    /** Fixed reply header byte length for {@link #SYNC_OP_CHAT_MESSAGE_TEXT} ({@code total_len: i32} LE). */
    public static final int CHAT_MESSAGE_TEXT_REPLY_HDR_BYTES = 4;
    /** Maximum UTF-8 byte length of a JSON text component accepted by {@code WorldWrite.chat_message_set}. */
    public static final int CHAT_MESSAGE_JSON_MAX_BYTES = 16_384;
    /** {@link #SYNC_OP_CHAT_MESSAGE_SET} mode: validate and stage a replacement JSON component. */
    public static final int CHAT_MSG_SET_STAGE = 0;
    /** {@link #SYNC_OP_CHAT_MESSAGE_SET} mode: commit the staged override after a mod slot returns cleanly. */
    public static final int CHAT_MSG_SET_COMMIT = 1;
    /** {@link #SYNC_OP_CHAT_MESSAGE_SET} mode: roll back the staged override after a mod slot traps. */
    public static final int CHAT_MSG_SET_ROLLBACK = 2;

    /** Exact host-sync request byte length for {@link #SYNC_OP_ENTITY_SET_MELEE} ({@code slot:u32, entity:u64, damage:f32, speed:f32, priority:u8, pad:u8[3]}). */
    public static final int ENTITY_SET_MELEE_SYNC_REQ_BYTES = 24;
    /** Maximum fallback melee damage accepted by {@code WorldWrite.entity_set_melee}. */
    public static final float ENTITY_MELEE_MAX_DAMAGE = 10_000.0f;
    /** Maximum movement speed modifier accepted by {@code WorldWrite.entity_set_melee}. */
    public static final float ENTITY_MELEE_MAX_SPEED = 16.0f;
    /** Maximum active {@code WorldWrite.entity_set_melee} goals owned by one mod slot. */
    public static final int ENTITY_MELEE_MAX_PER_SLOT = 1_024;
    /** Maximum active {@code WorldWrite.entity_set_melee} goals across all mod slots combined. */
    public static final int ENTITY_MELEE_MAX_TOTAL = 4_096;

    /** Exact request byte length for {@link #SYNC_OP_ENTITY_OWNER} ({@code entity: u64} LE). */
    public static final int ENTITY_OWNER_REQ_BYTES = 8;
    /** Exact present response byte length for {@link #SYNC_OP_ENTITY_OWNER} ({@code present: u8, owner: u64} LE). */
    public static final int ENTITY_OWNER_RESP_BYTES = 9;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_OWNER_UUID} ({@code entity: u64} LE). */
    public static final int ENTITY_OWNER_UUID_REQ_BYTES = 8;
    /** Exact present response byte length for {@link #SYNC_OP_ENTITY_OWNER_UUID} ({@code present: u8, hi: u64, lo: u64} LE). */
    public static final int ENTITY_OWNER_UUID_RESP_BYTES = 17;

    /** Common, read-only: read an entity's side-local interpolated placement (12 B -> 1 B absent or 41 B present). */
    public static final int SYNC_OP_ENTITY_PLACEMENT = 539;
    /** Exact request byte length for {@link #SYNC_OP_ENTITY_PLACEMENT} ({@code entity: u64, partial_tick: f32} LE). */
    public static final int ENTITY_PLACEMENT_REQ_BYTES = 12;
    /** Exact present response byte length for {@link #SYNC_OP_ENTITY_PLACEMENT} ({@code present: u8, dim: i32, pos: 3*f64, yaw/pitch/body_yaw: 3*f32} LE). */
    public static final int ENTITY_PLACEMENT_RESP_BYTES = 41;

    /** Server-only, mutating: adjust vanilla anvil cost limit and pure-rename cost during {@code .AnvilEval} (8 B -> 1 B bool). */
    public static final int SYNC_OP_ANVIL_ADJUST = 535;
    /** Exact request byte length for {@link #SYNC_OP_ANVIL_ADJUST} ({@code limit: i32, rename_cost: i32} LE). */
    public static final int ANVIL_ADJUST_REQ_BYTES = 8;
    /** Sentinel keeping the vanilla (or earlier-mod) anvil limit or pure-rename cost. */
    public static final int ANVIL_ADJUST_KEEP = -1;
    /** {@code limit} value removing the vanilla "Too Expensive!" cap ({@link Integer#MAX_VALUE}). */
    public static final int ANVIL_ADJUST_NO_LIMIT = 0;
    /** Maximum inclusive {@code limit} or {@code rename_cost} accepted by {@link #SYNC_OP_ANVIL_ADJUST}. */
    public static final int ANVIL_ADJUST_MAX = 1_000_000;
    /** Vanilla {@code AnvilMenu} "Too Expensive!" threshold ({@code cost >= 40}). */
    public static final int ANVIL_ADJUST_VANILLA_LIMIT = 40;

    /** Server-only, mutating: set custom output/XP/remainders (or veto) during {@code .GrindstoneEval} (52 B -> 1 B bool; 1 B internal commit/rollback). */
    public static final int SYNC_OP_GRINDSTONE_SET_RESULT = 548;
    /** Exact mod-facing request byte length for {@link #SYNC_OP_GRINDSTONE_SET_RESULT}. */
    public static final int GRINDSTONE_SET_RESULT_REQ_BYTES = 52;
    /** Internal 1-byte control command committing the current slot's staged grindstone override. */
    public static final byte GRINDSTONE_SET_COMMIT = 1;
    /** Internal 1-byte control command rolling back a trapped slot's staged grindstone override. */
    public static final byte GRINDSTONE_SET_ROLLBACK = 2;
    /** Sentinel {@code xp} keeping vanilla's grindstone XP roll on take. */
    public static final int GRINDSTONE_XP_KEEP = -1;
    /** Maximum inclusive {@code xp} override accepted by {@link #SYNC_OP_GRINDSTONE_SET_RESULT}. */
    public static final int GRINDSTONE_XP_MAX = 1_000_000;

    /** Returns {@code true} when {@code (limit, renameCost)} lie in {@code [-1, 1_000_000]}. */
    public static boolean isValidAnvilAdjust(int limit, int renameCost) {
        return limit >= ANVIL_ADJUST_KEEP && limit <= ANVIL_ADJUST_MAX
            && renameCost >= ANVIL_ADJUST_KEEP && renameCost <= ANVIL_ADJUST_MAX;
    }

    // --- WorldRead.entity_navigation wire bounds & flags ---
    public static final int ENTITY_NAV_MAX_NODES = 128;
    public static final int ENTITY_NAV_REQ_BYTES = 12;
    public static final int ENTITY_NAV_HDR_BYTES = 28;
    public static final int ENTITY_NAV_NODE_BYTES = 12;
    public static final int ENTITY_NAV_MAX_RESP_BYTES = ENTITY_NAV_HDR_BYTES + ENTITY_NAV_MAX_NODES * ENTITY_NAV_NODE_BYTES;
    public static final int ENTITY_NAV_FLAG_HAS_TARGET = 1 << 0;
    public static final int ENTITY_NAV_FLAG_FOLLOWING = 1 << 1;
    public static final int ENTITY_NAV_FLAG_REACHES_TARGET = 1 << 2;
    public static final int ENTITY_NAV_FLAGS_MASK = 0x7;

    /** Server-only: send a harmless, entity-free firework burst to nearby confirmed Marrow clients (36 + len B -> 1 B bool). */
    public static final int SYNC_OP_FIREWORK_BURST = 530;

    /** Server-only, mutating: add signed raw XP points to a player with {@code XP_*} flags (12 B -> 4 B i32 new total, or -1). */
    public static final int SYNC_OP_PLAYER_ADD_XP_EX = 536;
    /** Exact request byte length for {@link #SYNC_OP_PLAYER_ADD_XP_EX} ({@code player_id:u32, delta_points:i32, flags:u32}). */
    public static final int PLAYER_ADD_XP_EX_REQ_BYTES = 12;
    /** Exact response byte length for {@link #SYNC_OP_PLAYER_ADD_XP_EX} ({@code new_total:i32}, or {@code -1}). */
    public static final int PLAYER_ADD_XP_EX_RESP_BYTES = 4;
    /** {@link #SYNC_OP_PLAYER_ADD_XP_EX} flag: identical to {@code player_add_xp}. */
    public static final int XP_FLAG_NONE = 0;
    /** {@link #SYNC_OP_PLAYER_ADD_XP_EX} flag bit 0: skip {@code Player.increaseScore} for all deltas. */
    public static final int XP_KEEP_SCORE = 1 << 0;
    /** Bitmask of all valid {@link #SYNC_OP_PLAYER_ADD_XP_EX} flags. */
    public static final int XP_FLAGS_MASK = XP_KEEP_SCORE;

    /** Server-only, mutating: open a 5-row {@code GENERIC_9x5} menu over another player's live inventory (12 B -> 1 B bool). */
    public static final int SYNC_OP_OPEN_PLAYER_INVENTORY = 541;
    /** Exact request byte length for {@link #SYNC_OP_OPEN_PLAYER_INVENTORY} ({@code viewer_id:u32, target_id:u32, flags:u32}). */
    public static final int OPEN_PLAYER_INV_REQ_BYTES = 12;
    /** Exact response byte length for {@link #SYNC_OP_OPEN_PLAYER_INVENTORY} ({@code ok:u8}). */
    public static final int OPEN_PLAYER_INV_RESP_BYTES = 1;
    /** {@link #SYNC_OP_OPEN_PLAYER_INVENTORY} flag: allow editing the target's inventory. */
    public static final int PLAYER_INV_FLAG_NONE = 0;
    /** {@link #SYNC_OP_OPEN_PLAYER_INVENTORY} flag bit 0: read-only view of the target's 45 top slots. */
    public static final int PLAYER_INV_READ_ONLY = 1 << 0;
    /** Bitmask of all valid {@link #SYNC_OP_OPEN_PLAYER_INVENTORY} flags. */
    public static final int PLAYER_INV_FLAGS_MASK = PLAYER_INV_READ_ONLY;

    // --- WorldWrite.firework_burst & MBS1_FIREWORK_BURST bounds ---
    /** Maximum broadcast radius in blocks for {@link #SYNC_OP_FIREWORK_BURST} (larger finite values clamp). */
    public static final float FIREWORK_BURST_MAX_RANGE = 256.0f;
    /** Maximum UTF-8 byte length of {@code explosions_snbt} ({@code 1..=4096}). */
    public static final int FIREWORK_BURST_SNBT_MAX_BYTES = 4096;
    /** Maximum SNBT bracket nesting depth for {@code explosions_snbt}. */
    public static final int FIREWORK_BURST_SNBT_MAX_DEPTH = 8;
    /** Maximum parsed NBT node count for {@code explosions_snbt}. */
    public static final int FIREWORK_BURST_SNBT_MAX_NODES = 2560;
    /** Maximum estimated parsed NBT byte budget for {@code explosions_snbt}. */
    public static final int FIREWORK_BURST_SNBT_MAX_PARSED_BYTES = 32_768;
    /** Maximum {@code FireworkExplosion} entries in a single burst ({@code 1..=16}). */
    public static final int FIREWORK_BURST_MAX_EXPLOSIONS = 16;
    /** Maximum {@code colors} or {@code fade_colors} entries per explosion ({@code 0..=64} each). */
    public static final int FIREWORK_BURST_MAX_COLORS = 64;
    /** Per-tick burst cap enforced independently on server and client. */
    public static final int FIREWORK_BURST_MAX_PER_TICK = 64;
    /** Fixed header byte length for {@link #SYNC_OP_FIREWORK_BURST} ({@code dim:i32, x/y/z:f64, range:f32, snbt_len:u32}). */
    public static final int FIREWORK_BURST_HDR_BYTES = 36;
    /** Maximum total request byte length for {@link #SYNC_OP_FIREWORK_BURST}. */
    public static final int FIREWORK_BURST_MAX_REQ_BYTES =
        FIREWORK_BURST_HDR_BYTES + FIREWORK_BURST_SNBT_MAX_BYTES;
    /** Highest valid {@code FireworkExplosion.Shape} ID ({@code 0=SMALL_BALL..4=BURST}). */
    public static final int FIREWORK_SHAPE_MAX = 4;
    /** Per-explosion {@link HostCallCodec#MBS1_FIREWORK_BURST} flag bit 0: {@code has_trail}. */
    public static final int FIREWORK_STAR_FLAG_TRAIL = 1 << 0;
    /** Per-explosion {@link HostCallCodec#MBS1_FIREWORK_BURST} flag bit 1: {@code has_twinkle}. */
    public static final int FIREWORK_STAR_FLAG_TWINKLE = 1 << 1;
    /** Bitmask of valid per-explosion {@code FIREWORK_STAR_FLAG_*} bits. */
    public static final int FIREWORK_STAR_FLAGS_MASK = FIREWORK_STAR_FLAG_TRAIL | FIREWORK_STAR_FLAG_TWINKLE;
    /** Fixed header byte length of an {@link HostCallCodec#MBS1_FIREWORK_BURST} S2C frame. */
    public static final int MBS1_FIREWORK_BURST_HDR_BYTES = 40;
    /** Maximum wire byte length of an {@link HostCallCodec#MBS1_FIREWORK_BURST} S2C frame ({@code 8296}). */
    public static final int MBS1_FIREWORK_BURST_MAX_BYTES =
        MBS1_FIREWORK_BURST_HDR_BYTES
            + FIREWORK_BURST_MAX_EXPLOSIONS * (4 + 4 * FIREWORK_BURST_MAX_COLORS * 2);

    /** Pure-JDK decoded representation of one canonical firework explosion star. */
    public record FireworkStarSpec(
        int shape,
        boolean hasTrail,
        boolean hasTwinkle,
        int[] colors,
        int[] fadeColors
    ) {}

    /** Pure-JDK decoded representation of one {@link HostCallCodec#MBS1_FIREWORK_BURST} S2C frame. */
    public record FireworkBurstFrame(
        int dim,
        double x,
        double y,
        double z,
        FireworkStarSpec[] stars
    ) {}

    /** Returns {@code true} when {@code (x, y, z)} are finite and inside canonical world bounds. */
    public static boolean isValidFireworkBurstPos(double x, double y, double z) {
        return Double.isFinite(x)
            && Double.isFinite(y)
            && Double.isFinite(z)
            && x >= -EXPLODE_MAX_XZ
            && x < EXPLODE_MAX_XZ
            && z >= -EXPLODE_MAX_XZ
            && z < EXPLODE_MAX_XZ
            && y >= -EXPLODE_MAX_Y
            && y <= EXPLODE_MAX_Y;
    }

    /** Returns {@code true} when {@code (x, y, z, range)} satisfy {@code WorldWrite.firework_burst} bounds. */
    public static boolean isValidFireworkBurstArgs(double x, double y, double z, float range) {
        return isValidFireworkBurstPos(x, y, z) && Float.isFinite(range) && range > 0.0f;
    }

    /**
     * Encodes a canonical binary {@link HostCallCodec#MBS1_FIREWORK_BURST} S2C frame (no raw SNBT).
     * Returns {@code null} if any coordinate, count, shape, or color list violates bounds.
     */
    public static byte[] encodeFireworkBurstFrame(
        int dim, double x, double y, double z, FireworkStarSpec[] stars
    ) {
        if (!isValidFireworkBurstPos(x, y, z)
            || stars == null
            || stars.length < 1
            || stars.length > FIREWORK_BURST_MAX_EXPLOSIONS) {
            return null;
        }
        int total = MBS1_FIREWORK_BURST_HDR_BYTES;
        for (int i = 0; i < stars.length; i++) {
            FireworkStarSpec s = stars[i];
            if (s == null || s.shape() < 0 || s.shape() > FIREWORK_SHAPE_MAX) {
                return null;
            }
            int cc = s.colors() != null ? s.colors().length : 0;
            int fc = s.fadeColors() != null ? s.fadeColors().length : 0;
            if (cc > FIREWORK_BURST_MAX_COLORS || fc > FIREWORK_BURST_MAX_COLORS) {
                return null;
            }
            total += 4 + (cc + fc) * 4;
        }
        if (total > MBS1_FIREWORK_BURST_MAX_BYTES) {
            return null;
        }
        byte[] out = new byte[total];
        HostCallCodec.putLe32(out, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(out, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(out, 6, HostCallCodec.MBS1_FIREWORK_BURST);
        HostCallCodec.putLe32(out, 8, dim);
        HostCallCodec.putLe64(out, 12, Double.doubleToRawLongBits(x));
        HostCallCodec.putLe64(out, 20, Double.doubleToRawLongBits(y));
        HostCallCodec.putLe64(out, 28, Double.doubleToRawLongBits(z));
        out[36] = (byte) stars.length;
        out[37] = 0;
        HostCallCodec.putLe16(out, 38, 0);
        int off = MBS1_FIREWORK_BURST_HDR_BYTES;
        for (int i = 0; i < stars.length; i++) {
            FireworkStarSpec s = stars[i];
            int[] colors = s.colors();
            int[] fades = s.fadeColors();
            int cc = colors != null ? colors.length : 0;
            int fc = fades != null ? fades.length : 0;
            int flags = (s.hasTrail() ? FIREWORK_STAR_FLAG_TRAIL : 0)
                | (s.hasTwinkle() ? FIREWORK_STAR_FLAG_TWINKLE : 0);
            out[off] = (byte) s.shape();
            out[off + 1] = (byte) flags;
            out[off + 2] = (byte) cc;
            out[off + 3] = (byte) fc;
            off += 4;
            for (int c = 0; c < cc; c++) {
                HostCallCodec.putLe32(out, off, colors[c]);
                off += 4;
            }
            for (int c = 0; c < fc; c++) {
                HostCallCodec.putLe32(out, off, fades[c]);
                off += 4;
            }
        }
        return out;
    }

    /**
     * Strictly decodes an inbound {@link HostCallCodec#MBS1_FIREWORK_BURST} S2C frame, returning
     * {@code null} on any header, reserved-byte, coordinate, shape, flag, count, or length mismatch.
     */
    public static FireworkBurstFrame decodeFireworkBurstFrame(byte[] data) {
        if (data == null
            || data.length < MBS1_FIREWORK_BURST_HDR_BYTES
            || data.length > MBS1_FIREWORK_BURST_MAX_BYTES) {
            return null;
        }
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != HostCallCodec.MBS1_FIREWORK_BURST) {
            return null;
        }
        int dim = HostCallCodec.getLe32(data, 8);
        double x = Double.longBitsToDouble(HostCallCodec.getLe64(data, 12));
        double y = Double.longBitsToDouble(HostCallCodec.getLe64(data, 20));
        double z = Double.longBitsToDouble(HostCallCodec.getLe64(data, 28));
        if (!isValidFireworkBurstPos(x, y, z)) {
            return null;
        }
        int count = data[36] & 0xFF;
        int frameFlags = data[37] & 0xFF;
        int reserved = HostCallCodec.getLe16(data, 38);
        if (count < 1 || count > FIREWORK_BURST_MAX_EXPLOSIONS || frameFlags != 0 || reserved != 0) {
            return null;
        }
        FireworkStarSpec[] stars = new FireworkStarSpec[count];
        int off = MBS1_FIREWORK_BURST_HDR_BYTES;
        for (int i = 0; i < count; i++) {
            if (data.length - off < 4) {
                return null;
            }
            int shape = data[off] & 0xFF;
            int flags = data[off + 1] & 0xFF;
            int cc = data[off + 2] & 0xFF;
            int fc = data[off + 3] & 0xFF;
            off += 4;
            if (shape > FIREWORK_SHAPE_MAX
                || (flags & ~FIREWORK_STAR_FLAGS_MASK) != 0
                || cc > FIREWORK_BURST_MAX_COLORS
                || fc > FIREWORK_BURST_MAX_COLORS) {
                return null;
            }
            int need = (cc + fc) * 4;
            if (data.length - off < need) {
                return null;
            }
            int[] colors = new int[cc];
            for (int c = 0; c < cc; c++) {
                colors[c] = HostCallCodec.getLe32(data, off);
                off += 4;
            }
            int[] fades = new int[fc];
            for (int c = 0; c < fc; c++) {
                fades[c] = HostCallCodec.getLe32(data, off);
                off += 4;
            }
            stars[i] = new FireworkStarSpec(
                shape,
                (flags & FIREWORK_STAR_FLAG_TRAIL) != 0,
                (flags & FIREWORK_STAR_FLAG_TWINKLE) != 0,
                colors,
                fades
            );
        }
        if (off != data.length) {
            return null;
        }
        return new FireworkBurstFrame(dim, x, y, z, stars);
    }

    // --- WorldWrite.entity_set_custom_name flags & wire bounds ---
    /** Plain literal UTF-8 custom name (or empty string to clear). */
    public static final int ENTITY_NAME_FLAG_NONE = 0;
    /** Parse non-empty {@code name} as a strict, sanitized JSON text component (no click events or resolver contents). */
    public static final int ENTITY_NAME_FLAG_JSON = 1 << 0;
    /** Bitmask of all valid {@code ENTITY_NAME_FLAG_*} bits. */
    public static final int ENTITY_NAME_FLAGS_MASK = ENTITY_NAME_FLAG_JSON;
    /** Maximum plain UTF-8 custom name byte length (matches {@link EntityExtrasCodec#MAX_CUSTOM_NAME_BYTES}). */
    public static final int ENTITY_NAME_MAX_BYTES = EntityExtrasCodec.MAX_CUSTOM_NAME_BYTES;
    /** Maximum JSON text component UTF-8 byte length for {@link #SYNC_OP_ENTITY_SET_CUSTOM_NAME}. */
    public static final int ENTITY_NAME_JSON_MAX_BYTES = 2048;
    /** Fixed header byte length for {@link #SYNC_OP_ENTITY_SET_CUSTOM_NAME} ({@code entity:u64, flags:u32, name_len:u32}). */
    public static final int ENTITY_SET_CUSTOM_NAME_HDR_BYTES = 16;
    /** Maximum total request byte length for {@link #SYNC_OP_ENTITY_SET_CUSTOM_NAME}. */
    public static final int ENTITY_SET_CUSTOM_NAME_MAX_REQ_BYTES =
        ENTITY_SET_CUSTOM_NAME_HDR_BYTES + ENTITY_NAME_JSON_MAX_BYTES;

    // --- WorldWrite.roll_loot_table param sets & flags ---
    public static final int LOOT_SET_CHEST = 0;
    public static final int LOOT_SET_FISHING = 1;
    public static final int LOOT_SET_ENTITY = 2;
    public static final int LOOT_SET_GIFT = 3;
    public static final int LOOT_SET_MAX = 3;
    public static final int LOOT_ROLL_AS_PLAYER = 1 << 0;
    public static final int LOOT_ROLL_FLAGS_MASK = LOOT_ROLL_AS_PLAYER;

    // --- WorldRead.biome_mobs_at categories & wire bounds ---
    public static final int MOB_CAT_MONSTER = 0;
    public static final int MOB_CAT_CREATURE = 1;
    public static final int MOB_CAT_AMBIENT = 2;
    public static final int MOB_CAT_AXOLOTLS = 3;
    public static final int MOB_CAT_UNDERGROUND_WATER_CREATURE = 4;
    public static final int MOB_CAT_WATER_CREATURE = 5;
    public static final int MOB_CAT_WATER_AMBIENT = 6;
    public static final int MOB_CAT_MISC = 7;
    public static final int MOB_CAT_MAX = 7;
    public static final int MOB_SPAWN_ENTRY_BYTES = 16;
    public static final int BIOME_MOBS_MAX_OUT = 128;

    // --- Fireworks, enchanting & spin-attack bounds ---
    public static final int FIREWORKS_INFO_BYTES = 12;
    public static final int ENCHANT_LEVEL_MAX = 255;
    public static final int SPIN_ATTACK_MAX_TICKS = 200;
    public static final float SPIN_ATTACK_MAX_DAMAGE = 1024.0f;

    // --- WorldRead.entity_save_nbt flags & bounds ---
    public static final int ENTITY_SAVE_STRIP_UUID = 1 << 0;
    public static final int ENTITY_SAVE_STRIP_POS = 1 << 1;
    public static final int ENTITY_SAVE_STRIP_PASSENGERS = 1 << 2;
    public static final int ENTITY_SAVE_STRIP_INVENTORY = 1 << 3;
    public static final int ENTITY_SAVE_STRIP_EFFECTS = 1 << 4;
    public static final int ENTITY_SAVE_FLAGS_MASK = (1 << 5) - 1;
    public static final int ENTITY_SAVE_SNBT_MAX_BYTES = 65_536;
    /** Fixed header byte length for {@link #SYNC_OP_ENTITY_MERGE_NBT} ({@code entity:u64, snbt_len:u32}). */
    public static final int ENTITY_MERGE_NBT_HDR_BYTES = 12;
    /** Maximum total request byte length for {@link #SYNC_OP_ENTITY_MERGE_NBT}. */
    public static final int ENTITY_MERGE_NBT_MAX_REQ_BYTES =
        ENTITY_MERGE_NBT_HDR_BYTES + ENTITY_SAVE_SNBT_MAX_BYTES;

    // --- WorldWrite.tick_block_entity bounds ---
    public static final int TICK_BE_MAX_PER_CALL = 256;
    public static final int TICK_BE_MAX_PER_SERVER_TICK = 8_192;

    // --- WorldWrite.entity_set_flags bits ---
    public static final int ENT_CTRL_NO_AI = 1 << 0;
    public static final int ENT_CTRL_NO_GRAVITY = 1 << 1;
    public static final int ENT_CTRL_SILENT = 1 << 2;
    public static final int ENT_CTRL_HIDE_BOSS_BAR = 1 << 3;
    public static final int ENT_CTRL_INVISIBLE = 1 << 4;
    /** {@code WorldWrite.entity_set_flags} bit 5: {@code Mob.setAggressive} (ignored on non-{@code Mob}). */
    public static final int ENT_CTRL_AGGRESSIVE = 1 << 5;
    public static final int ENT_CTRL_FLAGS_MASK = (1 << 6) - 1;

    // --- WorldWrite.entity_set_target & player_set_break_speed_mult bounds ---
    public static final int ENTITY_TARGET_IGNORE_MAX_TICKS = 72_000;
    public static final int ENTITY_TARGET_IGNORE_MAX_ENTRIES = 16_384;
    public static final float BREAK_SPEED_MULT_MAX = 100_000.0f;

    public static final int PICKUP_KIND_ITEM_ENTITY = 0;
    public static final int PICKUP_KIND_ARROW = 1;
    public static final int PICKUP_KIND_ADDED = 2;
    public static final int ANVIL_SET_RESULT_REQ_BYTES = 24;
    public static final int PLAYER_USE_STATE_BYTES = 20;
    public static final int POTION_INFO_BYTES = 32;
    public static final int POTION_LIST_MAX_BATCH = 128;
    public static final int POTION_ID_MAX_BYTES = 256;
    public static final int POTION_FLAG_HAS_EFFECTS = 1 << 0;
    public static final int POTION_FLAG_HARMFUL = 1 << 1;
    public static final int POTION_FLAG_BENEFICIAL = 1 << 2;
    public static final int POTION_FLAG_INSTANT = 1 << 3;

    public static final int PROJ_SPAWN_SPEC_BYTES = 128;
    public static final int PROJ_SET_STATE_BYTES = 48;
    public static final int SET_INVULN_CMD_BYTES = 20;

    public static final int PROJ_EV_HIT_ENTITY = 0;
    public static final int PROJ_EV_HIT_BLOCK = 1;
    public static final int PROJ_EV_POST_HURT = 2;
    public static final int PROJ_EV_TICK = 3;
    public static final int PROJ_EV_FUSE_EXPIRED = 4;
    public static final int PROJ_EV_RETURNED = 5;

    public static final int PROJ_EV_FLAG_IN_GROUND = 1 << 0;
    public static final int PROJ_EV_FLAG_IN_WATER = 1 << 1;
    public static final int PROJ_EV_FLAG_CRIT = 1 << 2;
    public static final int PROJ_EV_FLAG_RETURNING = 1 << 3;
    public static final int PROJ_EV_FLAG_ON_FIRE = 1 << 4;
    /** {@code PROJ_EV_HIT_BLOCK} struck a posed server-side block collider volume ({@code COLLIDER_POSE_HIT_PROJECTILES}). */
    public static final int PROJ_EV_FLAG_BLOCK_COLLIDER = 1 << 5;

    public static final int PROJ_SPAWN_CRIT = 1 << 0;
    public static final int PROJ_SPAWN_NO_PHYSICS = 1 << 1;
    public static final int PROJ_SPAWN_NO_GRAVITY = 1 << 2;
    public static final int PROJ_SPAWN_RETURNING = 1 << 3;
    public static final int PROJ_SPAWN_USE_DEF_DAMAGE = 1 << 4;
    public static final int PROJ_SPAWN_TICK_HOOK = 1 << 5;
    public static final int PROJ_SPAWN_ADD_OWNER_MOVEMENT = 1 << 6;
    public static final int PROJ_SPAWN_FLAGS_MASK = 0x7F;

    public static final int PROJ_STATE_NO_PHYSICS = 1 << 0;
    public static final int PROJ_STATE_RETURNING = 1 << 1;
    public static final int PROJ_STATE_VELOCITY = 1 << 2;
    public static final int PROJ_STATE_DISCARD = 1 << 3;
    public static final int PROJ_STATE_BOUNCE = 1 << 4;
    public static final int PROJ_STATE_CARRY_ENTITY = 1 << 5;
    public static final int PROJ_STATE_NO_GRAVITY = 1 << 6;
    public static final int PROJ_STATE_CRIT = 1 << 7;
    public static final int PROJ_STATE_IN_GROUND = 1 << 8;
    public static final int PROJ_STATE_MASK = (1 << 9) - 1;

    public static final int USE_HAND_MAIN = 0;
    public static final int USE_HAND_OFF = 1;
    public static final int USE_HAND_STOP = 255;

    /** Returns {@code true} when {@code op} belongs to {@link CombatEntityCodec}'s server/common range. */
    public static boolean isCombatEntitySyncOp(int op) {
        return op >= COMBAT_ENTITY_SYNC_OP_BASE && op <= COMBAT_ENTITY_SYNC_OP_END;
    }

    // --- WorldRead.match_cooking kinds ---
    public static final int COOKING_SMELTING = 0;
    public static final int COOKING_BLASTING = 1;
    public static final int COOKING_SMOKING = 2;
    public static final int COOKING_CAMPFIRE = 3;
    public static final int COOKING_KIND_MAX = 3;
    public static final int MATCH_COOKING_REQ_BYTES = 20;
    public static final int MATCH_COOKING_RESP_BYTES = 25;

    // --- CMD_EFFECT_SYNC flags (byte +7) ---
    public static final int EFFECT_FLAG_AMBIENT = 1 << 0;
    public static final int EFFECT_FLAG_SHOW_PARTICLES = 1 << 1;
    public static final int EFFECT_FLAG_SHOW_ICON = 1 << 2;
    public static final int EFFECT_FLAG_REPLACE_SHORTER = 1 << 3;
    public static final int EFFECT_FLAG_BYPASS_HURT_TIME = 1 << 4;
    /** When set, {@link #EFFECT_FLAG_SHOW_ICON} is explicit instead of mirroring {@link #EFFECT_FLAG_SHOW_PARTICLES}. */
    public static final int EFFECT_FLAG_EXPLICIT_ICON = 1 << 7;

    // --- Bounds for queued CMD_PLAYER_OP sub-ops 24..27 ---
    public static final int LOOT_TABLE_ID_MAX_BYTES = 256;
    public static final int SET_CONTAINER_LOOT_TABLE_HDR_BYTES = 36;
    public static final int EMIT_GAME_EVENT_BYTES = 52;
    public static final int ENTITY_SET_AABB_BYTES = 64;
    public static final int ENTITY_SET_PICK_ITEM_BYTES = 28;
    public static final double ENTITY_AABB_MAX_EXTENT = 4.0d;

    // --- WorldWrite.explode (SYNC_OP_EXPLODE = 502) ---
    /** Exact little-endian request length: dim(i32) + x/y/z(f64*3) + power(f32) + flags(u32) + by(u64). */
    public static final int EXPLODE_REQ_BYTES = 44;
    /** Exact little-endian response length: accepted(u8). */
    public static final int EXPLODE_RESP_BYTES = 1;
    /** Flag bit 0: break blocks by blast resistance (respecting {@code mob_griefing} for mob sources). */
    public static final int EXPLODE_BLOCKS = 1 << 0;
    /** Flag bit 1: ignite fires on exposed exploded blocks (suppressed for mob sources when {@code !mob_griefing}). */
    public static final int EXPLODE_FIRE = 1 << 1;
    /** Flag bit 2: when {@link #EXPLODE_BLOCKS} is set, drop broken-block loot without explosion drop decay. */
    public static final int EXPLODE_DROPS = 1 << 2;
    /** Bitmask of all valid {@code EXPLODE_*} flags. */
    public static final int EXPLODE_FLAGS_MASK = EXPLODE_BLOCKS | EXPLODE_FIRE | EXPLODE_DROPS;
    /** Maximum allowed explosion power ({@code 0.0 < power <= EXPLODE_MAX_POWER}). */
    public static final float EXPLODE_MAX_POWER = 32.0f;
    /** Exclusive upper / inclusive negative horizontal world bound (matches {@code Level.MAX_LEVEL_SIZE}). */
    public static final double EXPLODE_MAX_XZ = 30_000_000.0d;
    /** Inclusive vertical magnitude bound (matches {@code Level.MIN_ENTITY_SPAWN_Y}/{@code MAX_ENTITY_SPAWN_Y}). */
    public static final double EXPLODE_MAX_Y = 20_000_000.0d;

    /** Returns {@code true} when {@code (x, y, z, power, flags)} satisfy {@code WorldWrite.explode} bounds. */
    public static boolean isValidExplodeArgs(double x, double y, double z, float power, int flags) {
        return Double.isFinite(x)
            && Double.isFinite(y)
            && Double.isFinite(z)
            && x >= -EXPLODE_MAX_XZ
            && x < EXPLODE_MAX_XZ
            && z >= -EXPLODE_MAX_XZ
            && z < EXPLODE_MAX_XZ
            && y >= -EXPLODE_MAX_Y
            && y <= EXPLODE_MAX_Y
            && Float.isFinite(power)
            && power > 0.0f
            && power <= EXPLODE_MAX_POWER
            && (flags & ~EXPLODE_FLAGS_MASK) == 0;
    }
}
