package com.marrow.hostcore;

/**
 * Internal {@link HostCoreRuntime#CFG_HOST_SYNC_CALL} opcodes and wire bounds for server-side
 * runtime policy operations (reserved range {@code 900..1099}, enforced by {@code SyncOpRegistryTest}).
 */
public final class ServerPolicyCodec {
    /** Inclusive start of the reserved {@code ServerPolicyCodec} sync-opcode block. */
    public static final int SERVER_POLICY_SYNC_OP_BASE = 900;
    /** Inclusive end of the reserved {@code ServerPolicyCodec} sync-opcode block. */
    public static final int SERVER_POLICY_SYNC_OP_END = 1099;

    /** Maximum mod slot count (matches {@code runtime.MAX_MOD_SLOTS}). */
    public static final int MAX_MOD_SLOTS = 1024;
    /** Maximum UTF-8 byte length of an audit {@code mod_id} carried on a policy sync call. */
    public static final int MAX_MOD_ID_BYTES = 64;

    /**
     * {@code WorldWrite.player_set_movement_check(player_id, enabled) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, player_id:u32@4, enabled:u8@8, mod_id_len:u8@9, mod_id_utf8[0..64]@10}.
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_PLAYER_SET_MOVEMENT_CHECK = 900;

    /**
     * {@code WorldWrite.recipe_filter(patterns) -> bool}.
     * Host-call request: {@code slot:u32@0, count:u32@4, count * (len:u16, ascii[len])}.
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_RECIPE_FILTER = 902;

    /** SDK vtable request byte size for {@code OP_WW_PLAYER_SET_MOVEMENT_CHECK} ({@code player_id:u32, enabled:u8}). */
    public static final int PLAYER_MOVEMENT_CHECK_SDK_REQ_BYTES = 5;
    /** Fixed host-call header byte size for {@link #SYNC_OP_PLAYER_SET_MOVEMENT_CHECK} (before {@code mod_id_utf8}). */
    public static final int PLAYER_MOVEMENT_CHECK_HC_HDR_BYTES = 10;
    /** Maximum host-call request byte size for {@link #SYNC_OP_PLAYER_SET_MOVEMENT_CHECK}. */
    public static final int PLAYER_MOVEMENT_CHECK_HC_MAX_BYTES =
        PLAYER_MOVEMENT_CHECK_HC_HDR_BYTES + MAX_MOD_ID_BYTES;
    /** Response byte size for {@link #SYNC_OP_PLAYER_SET_MOVEMENT_CHECK}. */
    public static final int PLAYER_MOVEMENT_CHECK_RESP_BYTES = 1;

    /**
     * {@code WorldWrite.set_item_merge_rule(item_tag_hash, radius, radius_y) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, item_tag_hash:u64@4, radius:f32@12, radius_y:f32@16} (20 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_SET_ITEM_MERGE_RULE = 901;

    /** SDK vtable request byte size for {@code OP_WW_SET_ITEM_MERGE_RULE} ({@code item_tag_hash:u64, radius:f32, radius_y:f32}). */
    public static final int ITEM_MERGE_RULE_SDK_REQ_BYTES = 16;
    /** Host-call request byte size for {@link #SYNC_OP_SET_ITEM_MERGE_RULE}. */
    public static final int ITEM_MERGE_RULE_HC_REQ_BYTES = 20;
    /** Response byte size for {@link #SYNC_OP_SET_ITEM_MERGE_RULE}. */
    public static final int ITEM_MERGE_RULE_RESP_BYTES = 1;
    /** Maximum allowed horizontal or vertical item-merge inflation radius in blocks. */
    public static final float ITEM_MERGE_MAX_RADIUS = 16.0f;
    /** Maximum total active {@code (owner_slot, item_tag_hash)} item-merge rules across all mod slots. */
    public static final int ITEM_MERGE_MAX_RULES = 256;

    /**
     * {@code WorldWrite.set_map_scan(dim, y) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, dim:i32@4, y:i32@8} (12 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_SET_MAP_SCAN = 903;

    /** SDK vtable request byte size for {@code OP_WW_SET_MAP_SCAN} ({@code dim:i32, y:i32}). */
    public static final int MAP_SCAN_SDK_REQ_BYTES = 8;
    /** Host-call request byte size for {@link #SYNC_OP_SET_MAP_SCAN}. */
    public static final int MAP_SCAN_HC_REQ_BYTES = 12;
    /** Response byte size for {@link #SYNC_OP_SET_MAP_SCAN}. */
    public static final int MAP_SCAN_RESP_BYTES = 1;
    /** Maximum total active {@code (owner_slot, dim)} map-scan overrides across all mod slots. */
    public static final int MAP_SCAN_MAX_ENTRIES = 256;

    /**
     * {@code WorldWrite.chunk_ticket_ticking(dim, cx, cz, radius, ticks) -> bool}.
     * Host-call request: {@code slot:u32@0, dim:i32@4, cx:i32@8, cz:i32@12, radius:u8@16, pad:[u8;3]@17, ticks:u32@20} (24 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_CHUNK_TICKET_TICKING = 904;

    /** SDK vtable request byte size for {@code OP_WW_CHUNK_TICKET_TICKING} (matches {@code chunk_ticket}). */
    public static final int CHUNK_TICKET_TICKING_SDK_REQ_BYTES = 20;
    /** Host-call request byte size for {@link #SYNC_OP_CHUNK_TICKET_TICKING} ({@code slot:u32} + 20 B SDK payload). */
    public static final int CHUNK_TICKET_TICKING_HC_REQ_BYTES = 24;
    /** Response byte size for {@link #SYNC_OP_CHUNK_TICKET_TICKING}. */
    public static final int CHUNK_TICKET_TICKING_RESP_BYTES = 1;
    /** Maximum Chebyshev chunk radius accepted by {@link #SYNC_OP_CHUNK_TICKET_TICKING} ({@code 0..=16}). */
    public static final int CHUNK_TICKET_TICKING_MAX_RADIUS = 16;
    /** Maximum lifetime in server ticks accepted by {@link #SYNC_OP_CHUNK_TICKET_TICKING} ({@code 0} releases, {@code 1..=72_000} holds, 1 hour at 20 TPS). */
    public static final int CHUNK_TICKET_TICKING_MAX_TICKS = 72_000;
    /** Maximum concurrent active ticking chunk-ticket leases owned by one mod slot. */
    public static final int CHUNK_TICKET_TICKING_MAX_PER_SLOT = 4_096;
    /** Maximum concurrent active ticking chunk-ticket leases across all mod slots. */
    public static final int CHUNK_TICKET_TICKING_MAX_GLOBAL = 8_192;
    /** Maximum sum of {@code (2 * radius + 1)^2} entity-ticking chunks across one mod slot's active ticking leases. */
    public static final int CHUNK_TICKET_TICKING_MAX_CHUNKS_PER_SLOT = 4_096;
    /** Maximum sum of {@code (2 * radius + 1)^2} entity-ticking chunks across all mod slots' active ticking leases. */
    public static final int CHUNK_TICKET_TICKING_MAX_CHUNKS_GLOBAL = 8_192;

    /** Returns {@code true} when {@code (cx, cz, radius, ticks)} satisfies {@link #SYNC_OP_CHUNK_TICKET_TICKING} bounds. */
    public static boolean isValidChunkTicketTickingArgs(int cx, int cz, int radius, long ticks) {
        return cx >= -HostCallCodec.CHUNK_TICKET_MAX_COORD && cx <= HostCallCodec.CHUNK_TICKET_MAX_COORD
            && cz >= -HostCallCodec.CHUNK_TICKET_MAX_COORD && cz <= HostCallCodec.CHUNK_TICKET_MAX_COORD
            && radius >= 0 && radius <= CHUNK_TICKET_TICKING_MAX_RADIUS
            && ticks >= 0L && ticks <= CHUNK_TICKET_TICKING_MAX_TICKS;
    }

    /** Returns the {@code (2 * radius + 1)^2} chunk-budget cost of a ticking ticket with {@code radius}. */
    public static int chunkTicketSquareChunks(int radius) {
        int side = 2 * radius + 1;
        return side * side;
    }

    /**
     * {@code WorldRead.player_menu_slot_get(player_id, container_id, slot) -> StackHandle} (read-only, server-only).
     * Request: {@code player_id:u32@0, container_id:i32@4, slot:u32@8} (12 B; {@code -1} selects active menu).
     * Response: {@code key:u64@0, amount:i64@8, aux_val:u64@16} (24 B; interned {@code meta_id} in low 32 bits).
     */
    public static final int SYNC_OP_PLAYER_MENU_SLOT_GET = 905;

    /** Request byte size for {@link #SYNC_OP_PLAYER_MENU_SLOT_GET}. */
    public static final int PLAYER_MENU_SLOT_GET_REQ_BYTES = 12;
    /** Response byte size for {@link #SYNC_OP_PLAYER_MENU_SLOT_GET} ({@code StackHandle}). */
    public static final int PLAYER_MENU_SLOT_GET_RESP_BYTES = 24;

    /**
     * {@code WorldWrite.set_random_tick_rate(block_hash, rate) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, block_hash:u64@4, rate:f32@12} (16 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_SET_RANDOM_TICK_RATE = 906;

    /**
     * {@code WorldWrite.random_tick_watch(block_hash, watch) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, block_hash:u64@4, watch:u8@12} (13 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_RANDOM_TICK_WATCH = 907;

    /** SDK vtable request byte size for {@code OP_WW_SET_RANDOM_TICK_RATE} ({@code block_hash:u64, rate:f32}). */
    public static final int RANDOM_TICK_RATE_SDK_REQ_BYTES = 12;
    /** Host-call request byte size for {@link #SYNC_OP_SET_RANDOM_TICK_RATE}. */
    public static final int RANDOM_TICK_RATE_HC_REQ_BYTES = 16;
    /** SDK vtable request byte size for {@code OP_WW_RANDOM_TICK_WATCH} ({@code block_hash:u64, watch:u8}). */
    public static final int RANDOM_TICK_WATCH_SDK_REQ_BYTES = 9;
    /** Host-call request byte size for {@link #SYNC_OP_RANDOM_TICK_WATCH}. */
    public static final int RANDOM_TICK_WATCH_HC_REQ_BYTES = 13;
    /** Response byte size for {@link #SYNC_OP_SET_RANDOM_TICK_RATE} and {@link #SYNC_OP_RANDOM_TICK_WATCH}. */
    public static final int RANDOM_TICK_RESP_BYTES = 1;
    /** Maximum active random-tick rate (or watch) entries owned by one mod slot. */
    public static final int RANDOM_TICK_MAX_PER_SLOT = 1024;
    /** Maximum active random-tick rate (or watch) entries across all mod slots. */
    public static final int RANDOM_TICK_MAX_GLOBAL = 4096;

    /**
     * {@code WorldWrite.mob_grief_watch(type_hash, watch) -> bool} ({@code 0} = all mobs).
     * Host-call request: {@code owner_slot:u32@0, type_hash:u64@4, watch:u8@12} (13 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_MOB_GRIEF_WATCH = 928;
    /** SDK vtable request byte size for {@code OP_WW_MOB_GRIEF_WATCH} ({@code type_hash:u64, watch:u8}). */
    public static final int MOB_GRIEF_WATCH_SDK_REQ_BYTES = 9;
    /** Host-call request byte size for {@link #SYNC_OP_MOB_GRIEF_WATCH}. */
    public static final int MOB_GRIEF_WATCH_HC_REQ_BYTES = 13;
    /** Response byte size for {@link #SYNC_OP_MOB_GRIEF_WATCH}. */
    public static final int MOB_GRIEF_WATCH_RESP_BYTES = 1;
    /** Maximum active mob-grief watch entries owned by one mod slot. */
    public static final int MOB_GRIEF_WATCH_MAX_PER_SLOT = 256;
    /** Maximum active mob-grief watch entries across all mod slots. */
    public static final int MOB_GRIEF_WATCH_MAX_GLOBAL = 1024;
    /** {@code .MobGrief} kind: {@code Enderman$EndermanTakeBlockGoal}. */
    public static final int MOB_GRIEF_TAKE = 0;
    /** {@code .MobGrief} kind: {@code Enderman$EndermanLeaveBlockGoal} and {@code SnowGolem.aiStep}. */
    public static final int MOB_GRIEF_PLACE = 1;
    /** {@code .MobGrief} kind: {@code BreakDoorGoal}. */
    public static final int MOB_GRIEF_BREAK_DOOR = 2;
    /** {@code .MobGrief} kind: {@code RemoveBlockGoal}. */
    public static final int MOB_GRIEF_REMOVE_BLOCK = 3;
    /** {@code .MobGrief} kind: {@code WitherBoss.customServerAiStep}. */
    public static final int MOB_GRIEF_WITHER_BREAK = 4;

    /**
     * {@code WorldWrite.set_game_rule(rule_hash, value) -> bool}.
     * Host-call request: {@code rule_hash:u64@0, val_len:u8@8, val_utf8[1..64]@9} (9..73 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_SET_GAME_RULE = 908;

    /**
     * {@code WorldWrite.set_game_rule_default(rule_hash, value) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, rule_hash:u64@4, val_len:u8@12, val_utf8[0..64]@13} (13..77 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_SET_GAME_RULE_DEFAULT = 909;

    /** Maximum UTF-8 byte length of a game-rule value string. */
    public static final int GAME_RULE_VALUE_MAX_BYTES = 64;
    /** SDK request header byte size for {@code set_game_rule} and {@code set_game_rule_default}. */
    public static final int GAME_RULE_SDK_HDR_BYTES = 9;
    /** Maximum SDK request byte size for {@code set_game_rule} and {@code set_game_rule_default}. */
    public static final int GAME_RULE_SDK_MAX_BYTES = GAME_RULE_SDK_HDR_BYTES + GAME_RULE_VALUE_MAX_BYTES;
    /** Host-call request header byte size for {@link #SYNC_OP_SET_GAME_RULE_DEFAULT}. */
    public static final int GAME_RULE_DEFAULT_HC_HDR_BYTES = 13;
    /** Maximum host-call request byte size for {@link #SYNC_OP_SET_GAME_RULE_DEFAULT}. */
    public static final int GAME_RULE_DEFAULT_HC_MAX_BYTES =
        GAME_RULE_DEFAULT_HC_HDR_BYTES + GAME_RULE_VALUE_MAX_BYTES;
    /** Response byte size for {@link #SYNC_OP_SET_GAME_RULE} and {@link #SYNC_OP_SET_GAME_RULE_DEFAULT}. */
    public static final int GAME_RULE_RESP_BYTES = 1;
    /** Maximum active {@code set_game_rule_default} entries owned by one mod slot. */
    public static final int GAME_RULE_DEFAULT_MAX_PER_SLOT = 256;
    /** Maximum total active {@code set_game_rule_default} entries across all mod slots. */
    public static final int GAME_RULE_DEFAULT_MAX_TOTAL = 512;

    /** Returns {@code true} when {@code buf[off..off+len)} satisfies game-rule value length and no-NUL bounds. */
    public static boolean isValidGameRuleValueBytes(byte[] buf, int off, int len, boolean allowEmpty) {
        if (buf == null || off < 0 || len < 0 || len > GAME_RULE_VALUE_MAX_BYTES || off > buf.length - len) {
            return false;
        }
        if (!allowEmpty && len == 0) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            if (buf[off + i] == 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code WorldWrite.block_collider_upsert(id, blocks, flags) -> bool}.
     * Chunked host-call request:
     * {@code owner_slot:u32@0, id:u32@4, flags:u32@8, total_count:u32@12, offset:u32@16, chunk_count:u32@20}
     * (24 B) followed by {@code chunk_count * 16 B} {@code SceneBlock} entries.
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_BLOCK_COLLIDER_UPSERT = 910;

    /**
     * {@code WorldWrite.block_collider_pose(poses) -> u32}.
     * Chunked host-call request: {@code owner_slot:u32@0, count:u32@4} (8 B) followed by
     * {@code count * 76 B} {@code BlockColliderPose} entries.
     * Response: {@code accepted:u32@0} (4 B).
     */
    public static final int SYNC_OP_BLOCK_COLLIDER_POSE = 911;

    /**
     * {@code WorldWrite.block_collider_free(id) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, id:u32@4} (8 B; {@code id == 0} frees all of the slot's volumes).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_BLOCK_COLLIDER_FREE = 912;

    /** Maximum {@code SceneBlock} entries stored in one moving block collider volume. */
    public static final int BLOCK_COLLIDER_MAX_BLOCKS = 1_000_000;
    /** Maximum moving block collider volumes owned by one mod slot. */
    public static final int BLOCK_COLLIDER_MAX_PER_SLOT = 1024;
    /** Maximum moving block collider volumes across all mod slots combined. */
    public static final int BLOCK_COLLIDER_MAX_TOTAL_VOLUMES = 4096;
    /** Maximum total {@code SceneBlock} entries across all mod slots' moving block colliders. */
    public static final int BLOCK_COLLIDER_MAX_TOTAL_BLOCKS = 16_000_000;
    /** Maximum {@code BlockColliderPose} entries accepted in one {@code block_collider_pose} call. */
    public static final int BLOCK_COLLIDER_MAX_POSES_PER_CALL = 4096;
    /** Maximum {@code SceneBlock} entries carried in one {@link #SYNC_OP_BLOCK_COLLIDER_UPSERT} chunk. */
    public static final int BLOCK_COLLIDER_UPSERT_CHUNK_BLOCKS = 16_384;
    /** Maximum {@code BlockColliderPose} entries carried in one {@link #SYNC_OP_BLOCK_COLLIDER_POSE} chunk. */
    public static final int BLOCK_COLLIDER_POSE_CHUNK = 1024;
    /** Fixed header byte size for {@link #SYNC_OP_BLOCK_COLLIDER_UPSERT}. */
    public static final int BLOCK_COLLIDER_UPSERT_HDR_BYTES = 24;
    /** Fixed header byte size for {@link #SYNC_OP_BLOCK_COLLIDER_POSE}. */
    public static final int BLOCK_COLLIDER_POSE_HDR_BYTES = 8;
    /** Fixed wire byte size of one {@code BlockColliderPose} (76 B LE). */
    public static final int BLOCK_COLLIDER_POSE_BYTES = 76;
    /** Fixed request byte size for {@link #SYNC_OP_BLOCK_COLLIDER_FREE}. */
    public static final int BLOCK_COLLIDER_FREE_REQ_BYTES = 8;
    /** Maximum uniform scale accepted by {@code BlockColliderPose} and {@code InputWrite.block_scene_collide}. */
    public static final float BLOCK_COLLIDER_MAX_SCALE = 256.0f;
    /** Minimum uniform scale accepted by {@code BlockColliderPose} and {@code InputWrite.block_scene_collide}. */
    public static final float BLOCK_COLLIDER_MIN_SCALE = 1.0e-3f;
    /** Internal cap on retained {@code 16x16x16} collider sections per single volume. */
    public static final int BLOCK_COLLIDER_MAX_SECTIONS_PER_VOLUME = 4_096;
    /** Internal cap on retained {@code 16x16x16} collider sections across all volumes in one {@code ColliderWorld}. */
    public static final int BLOCK_COLLIDER_MAX_TOTAL_SECTIONS = 32_768;
    /** Internal memory guard on section-storage bytes per single collider volume (32 MiB). */
    public static final long BLOCK_COLLIDER_MAX_VOLUME_SECTION_BYTES = 32L * 1024L * 1024L;
    /** Internal memory guard on total section-storage bytes across one {@code ColliderWorld} (128 MiB). */
    public static final long BLOCK_COLLIDER_MAX_TOTAL_SECTION_BYTES = 128L * 1024L * 1024L;
    /** Internal cap on concurrent in-flight chunked {@code block_collider_upsert} staging entries. */
    public static final int BLOCK_COLLIDER_MAX_STAGING_ENTRIES = 64;
    /** Internal cap on total staged upload buffer bytes across concurrent {@code block_collider_upsert} streams (64 MiB). */
    public static final long BLOCK_COLLIDER_MAX_STAGING_BYTES = 64L * 1024L * 1024L;
    /** Internal TTL for abandoned partial {@code block_collider_upsert} staging uploads (15 seconds). */
    public static final long BLOCK_COLLIDER_STAGING_TTL_NANOS = 15_000_000_000L;
    /** Maximum allowed {@code |lenSq(rot) - 1.0|} for a collider pose unit quaternion. */
    public static final double BLOCK_COLLIDER_QUAT_EPS = 0.01;
    /** Valid {@code block_collider_upsert} flags ({@code SCENE_APPEND} and {@code SCENE_PATCH}, mutually exclusive). */
    public static final int BLOCK_COLLIDER_UPSERT_FLAGS_MASK =
        ClientVfxCodec.SCENE_APPEND | ClientVfxCodec.SCENE_PATCH;

    /** {@code BlockColliderPose.flags}: treat {@code pos} as an offset from {@code anchor} (same bit as {@code SCENE_POSE_ANCHORED}). */
    public static final int COLLIDER_POSE_ANCHORED = ClientVfxCodec.SCENE_POSE_ANCHORED;
    /** {@code BlockColliderPose.flags}: rotate {@code pos} and {@code rot} by {@code anchor}'s body yaw (requires {@link #COLLIDER_POSE_ANCHORED}). */
    public static final int COLLIDER_POSE_ANCHOR_TURN = ClientVfxCodec.SCENE_POSE_ANCHOR_TURN;
    /** {@code BlockColliderPose.flags}: jump to the new pose without carrying or pushing entities (bit 5; bit 4 is reserved). */
    public static final int COLLIDER_POSE_TELEPORT = ClientVfxCodec.SCENE_POSE_TELEPORT;
    /** {@code BlockColliderPose.flags}: keep the volume registered while letting all entities pass through (bit 6). */
    public static final int COLLIDER_POSE_INTANGIBLE = ClientVfxCodec.SCENE_POSE_INTANGIBLE;
    /** {@code BlockColliderPose.flags}: opt into server-side swept projectile collision against this volume (#2196). */
    public static final int COLLIDER_POSE_HIT_PROJECTILES = 1 << 7;
    /** {@code BlockColliderPose.flags}: opt into recording unresolved server-side compression events (#2199). */
    public static final int COLLIDER_POSE_REPORT_COMPRESSION = 1 << 8;
    /** Bitmask of all valid {@code COLLIDER_POSE_*} flags (bits 1, 2, 5, 6, 7, 8; bit 4 stays reserved). */
    public static final int COLLIDER_POSE_FLAGS_MASK =
        COLLIDER_POSE_ANCHORED | COLLIDER_POSE_ANCHOR_TURN | COLLIDER_POSE_TELEPORT | COLLIDER_POSE_INTANGIBLE
            | COLLIDER_POSE_HIT_PROJECTILES | COLLIDER_POSE_REPORT_COMPRESSION;

    /** Returns {@code true} when {@code flags} is a valid {@code block_collider_upsert} flag combination. */
    public static boolean isValidColliderUpsertFlags(int flags) {
        if ((flags & ~BLOCK_COLLIDER_UPSERT_FLAGS_MASK) != 0) return false;
        return (flags & BLOCK_COLLIDER_UPSERT_FLAGS_MASK) != BLOCK_COLLIDER_UPSERT_FLAGS_MASK;
    }

    /** Returns {@code true} when {@code flags} and {@code anchorBits} form a valid {@code COLLIDER_POSE_*} combination. */
    public static boolean isValidColliderPoseFlags(int flags, long anchorBits) {
        if ((flags & ~COLLIDER_POSE_FLAGS_MASK) != 0) return false;
        boolean anchored = (flags & COLLIDER_POSE_ANCHORED) != 0;
        if ((flags & COLLIDER_POSE_ANCHOR_TURN) != 0 && !anchored) return false;
        return !anchored || anchorBits != 0L;
    }

    /**
     * {@code WorldWrite.player_set_food_max(player_id, max) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, player_id:u32@4, max:i32@8} (12 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_PLAYER_SET_FOOD_MAX = 913;

    /**
     * {@code WorldWrite.player_set_hunger_rules_off(player_id, mask) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, player_id:u32@4, mask:u32@8} (12 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_PLAYER_SET_HUNGER_RULES_OFF = 914;

    /** SDK vtable request byte size for {@code OP_WW_PLAYER_SET_FOOD_MAX} ({@code player_id:u32, max:i32}). */
    public static final int PLAYER_FOOD_MAX_SDK_REQ_BYTES = 8;
    /** Host-call request byte size for {@link #SYNC_OP_PLAYER_SET_FOOD_MAX}. */
    public static final int PLAYER_FOOD_MAX_HC_REQ_BYTES = 12;
    /** SDK vtable request byte size for {@code OP_WW_PLAYER_SET_HUNGER_RULES_OFF} ({@code player_id:u32, mask:u32}). */
    public static final int PLAYER_HUNGER_RULES_SDK_REQ_BYTES = 8;
    /** Host-call request byte size for {@link #SYNC_OP_PLAYER_SET_HUNGER_RULES_OFF}. */
    public static final int PLAYER_HUNGER_RULES_HC_REQ_BYTES = 12;
    /** Response byte size for {@link #SYNC_OP_PLAYER_SET_FOOD_MAX} and {@link #SYNC_OP_PLAYER_SET_HUNGER_RULES_OFF}. */
    public static final int PLAYER_FOOD_POLICY_RESP_BYTES = 1;

    /** Vanilla default maximum player food level ({@code 20}); passing this removes the calling slot's override. */
    public static final int PLAYER_FOOD_MAX_DEFAULT = 20;
    /** Minimum valid {@code max} for {@link #SYNC_OP_PLAYER_SET_FOOD_MAX} ({@code 1}). */
    public static final int PLAYER_FOOD_MAX_MIN = 1;
    /** Maximum valid {@code max} for {@link #SYNC_OP_PLAYER_SET_FOOD_MAX} ({@code 10_000}). */
    public static final int PLAYER_FOOD_MAX_LIMIT = 10_000;

    /** {@code WorldWrite.player_set_hunger_rules_off} bit 0: skip exhaustion-driven saturation/food drain in {@code FoodData.tick}. */
    public static final int HUNGER_RULE_DRAIN = 1 << 0;
    /** {@code WorldWrite.player_set_hunger_rules_off} bit 1: skip natural regeneration and fast-heal in {@code FoodData.tick}. */
    public static final int HUNGER_RULE_HEAL = 1 << 1;
    /** {@code WorldWrite.player_set_hunger_rules_off} bit 2: skip starvation damage in {@code FoodData.tick}. */
    public static final int HUNGER_RULE_STARVE = 1 << 2;
    /** {@code WorldWrite.player_set_hunger_rules_off} bit 3: skip Peaceful healing and food/saturation refill in {@code ServerPlayer.tickRegeneration}. */
    public static final int HUNGER_RULE_PEACEFUL = 1 << 3;
    /** Bitmask of all valid {@code HUNGER_RULE_*} bits ({@code 0xF}). */
    public static final int HUNGER_RULES_MASK =
        HUNGER_RULE_DRAIN | HUNGER_RULE_HEAL | HUNGER_RULE_STARVE | HUNGER_RULE_PEACEFUL;

    /** Returns {@code true} when {@code max} is in {@code [1, 10_000]}. */
    public static boolean isValidPlayerFoodMax(int max) {
        return max >= PLAYER_FOOD_MAX_MIN && max <= PLAYER_FOOD_MAX_LIMIT;
    }

    /**
     * {@code WorldWrite.player_break_block_later(player_id, dim, x, y, z) -> bool} (mutating, server-only).
     * Request: {@code mc_id:u32@0, dim:i32@4, x:i32@8, y:i32@12, z:i32@16} (20 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_PLAYER_BREAK_BLOCK_LATER = 915;

    /** Request byte size for {@link #SYNC_OP_PLAYER_BREAK_BLOCK_LATER}. */
    public static final int PLAYER_BREAK_BLOCK_REQ_BYTES = 20;
    /** Response byte size for {@link #SYNC_OP_PLAYER_BREAK_BLOCK_LATER}. */
    public static final int PLAYER_BREAK_BLOCK_RESP_BYTES = 1;
    /** Maximum pending deferred {@link #SYNC_OP_PLAYER_BREAK_BLOCK_LATER} requests on the server thread. */
    public static final int PLAYER_BREAK_BLOCK_MAX_PENDING = 256;
    /** Maximum nested/chained depth for {@link #SYNC_OP_PLAYER_BREAK_BLOCK_LATER} (shared with {@code player_use_block_later}). */
    public static final int PLAYER_BREAK_BLOCK_MAX_DEPTH = 4;
    /** Maximum deferred {@link #SYNC_OP_PLAYER_BREAK_BLOCK_LATER} entries processed in one drain pass. */
    public static final int PLAYER_BREAK_BLOCK_MAX_PER_DRAIN =
        PLAYER_BREAK_BLOCK_MAX_PENDING * PLAYER_BREAK_BLOCK_MAX_DEPTH;

    /**
     * {@code WorldRead.player_use_state(player_id) -> PlayerUseState} (read-only, server-only).
     * Request: {@code player_id:u32@0} (4 B). Response: 20 B {@code PlayerUseState}.
     */
    public static final int SYNC_OP_PLAYER_USE_STATE = 916;

    /** Request byte size for {@link #SYNC_OP_PLAYER_USE_STATE}. */
    public static final int PLAYER_USE_STATE_REQ_BYTES = 4;

    /**
     * {@code WorldWrite.player_set_respawn(player_id, respawn) -> bool}.
     * Request: {@code 5} B ({@code mc_id:u32@0, present:u8@4 == 0}) to clear, or {@code 30} B
     * ({@code mc_id:u32@0, present:u8@4 == 1, dim:i32@5, x:i32@9, y:i32@13, z:i32@17, yaw:f32@21, pitch:f32@25, forced:u8@29}).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_PLAYER_SET_RESPAWN = 917;
    /** Open an owner-only vanilla menu bound to a block ({@code WorldWrite.open_vanilla_menu_at}, server-only, mutating). */
    public static final int SYNC_OP_OPEN_VANILLA_MENU_AT = 921;
    /** Exact request byte size for {@link #SYNC_OP_OPEN_VANILLA_MENU_AT} ({@code mc_id:u32, kind:u8, pad:u8[3], dim:i32, x:i32, y:i32, z:i32}). */
    public static final int OPEN_VANILLA_MENU_AT_REQ_BYTES = 24;
    /** Exact request byte size for {@link #SYNC_OP_PLAYER_SET_RESPAWN} when clearing ({@code .None}). */
    public static final int PLAYER_SET_RESPAWN_CLEAR_REQ_BYTES = 5;
    /** Exact request byte size for {@link #SYNC_OP_PLAYER_SET_RESPAWN} when setting ({@code .Some(r)}). */
    public static final int PLAYER_SET_RESPAWN_SET_REQ_BYTES = 30;
    /** Response byte size for {@link #SYNC_OP_PLAYER_SET_RESPAWN}. */
    public static final int PLAYER_SET_RESPAWN_RESP_BYTES = 1;

    /** {@code WorldWrite.boss_bar_set}: {@code slot:u32@0, key:u64@4, progress:f32@12, color:u8@16, overlay:u8@17, name_len:u16@18, flags:u32@20, name[name_len]@24 -> ok:u8}. */
    public static final int SYNC_OP_BOSS_BAR_SET = 918;
    /** {@code WorldWrite.boss_bar_set_player}: {@code slot:u32@0, key:u64@4, player_id:u32@12, visible:u8@16 -> ok:u8}. */
    public static final int SYNC_OP_BOSS_BAR_SET_PLAYER = 919;
    /** {@code WorldWrite.boss_bar_remove}: {@code slot:u32@0, key:u64@4 -> ok:u8}. */
    public static final int SYNC_OP_BOSS_BAR_REMOVE = 920;
    /** SDK header byte size for {@code OP_WW_BOSS_BAR_SET}. */
    public static final int BOSS_BAR_SET_SDK_HDR_BYTES = 20;
    /** Host-call header byte size for {@link #SYNC_OP_BOSS_BAR_SET}. */
    public static final int BOSS_BAR_SET_HC_HDR_BYTES = 24;
    /** Maximum plain UTF-8 name byte length for {@link #SYNC_OP_BOSS_BAR_SET}. */
    public static final int BOSS_BAR_NAME_MAX_BYTES = 256;
    /** Maximum JSON component UTF-8 name byte length for {@link #SYNC_OP_BOSS_BAR_SET}. */
    public static final int BOSS_BAR_NAME_JSON_MAX_BYTES = 2048;
    /** Maximum host-call request byte size for {@link #SYNC_OP_BOSS_BAR_SET}. */
    public static final int BOSS_BAR_SET_HC_MAX_BYTES = BOSS_BAR_SET_HC_HDR_BYTES + BOSS_BAR_NAME_JSON_MAX_BYTES;
    /** Host-call request byte size for {@link #SYNC_OP_BOSS_BAR_SET_PLAYER}. */
    public static final int BOSS_BAR_SET_PLAYER_HC_REQ_BYTES = 17;
    /** Host-call request byte size for {@link #SYNC_OP_BOSS_BAR_REMOVE}. */
    public static final int BOSS_BAR_REMOVE_HC_REQ_BYTES = 12;
    /** Response byte size for boss bar sync ops. */
    public static final int BOSS_BAR_RESP_BYTES = 1;
    /** Number of valid {@code BOSS_BAR_COLOR_*} codes ({@code 0..6}). */
    public static final int BOSS_BAR_COLOR_COUNT = 7;
    /** Number of valid {@code BOSS_BAR_OVERLAY_*} codes ({@code 0..4}). */
    public static final int BOSS_BAR_OVERLAY_COUNT = 5;
    /** Boss bar flag bit 0: darken the sky/screen. */
    public static final int BOSS_BAR_FLAG_DARKEN_SKY = 1 << 0;
    /** Boss bar flag bit 1: play boss music. */
    public static final int BOSS_BAR_FLAG_PLAY_MUSIC = 1 << 1;
    /** Boss bar flag bit 2: create world fog. */
    public static final int BOSS_BAR_FLAG_CREATE_FOG = 1 << 2;
    /** Boss bar flag bit 3: parse {@code name} as a strict JSON text component. */
    public static final int BOSS_BAR_FLAG_JSON = 1 << 3;
    /** Bitmask of all valid {@code BOSS_BAR_FLAG_*} bits ({@code 0xF}). */
    public static final int BOSS_BAR_FLAGS_MASK = BOSS_BAR_FLAG_DARKEN_SKY | BOSS_BAR_FLAG_PLAY_MUSIC | BOSS_BAR_FLAG_CREATE_FOG | BOSS_BAR_FLAG_JSON;
    /** Maximum active server boss bars per mod slot. */
    public static final int BOSS_BAR_MAX_PER_SLOT = 64;
    /** Maximum active server boss bars across all mod slots. */
    public static final int BOSS_BAR_MAX_GLOBAL = 256;

    /** {@code WorldRead.game_event_listen}: {@code slot:u32@0, key:u64@4, dim:i32@12, x:f64@16, y:f64@24, z:f64@32, radius:f32@40, flags:u32@44 -> ok:u8}. */
    public static final int SYNC_OP_GAME_EVENT_LISTEN = 922;
    /** {@code WorldRead.game_events}: {@code slot:u32@0, after_seq:u64@4, max_count:u32@12 -> count:u32, GameEventInfo[count]}. */
    public static final int SYNC_OP_GAME_EVENTS = 923;
    /** Host-call request byte size for {@link #SYNC_OP_GAME_EVENT_LISTEN}. */
    public static final int GAME_EVENT_LISTEN_HC_REQ_BYTES = 48;
    /** Host-call request byte size for {@link #SYNC_OP_GAME_EVENTS}. */
    public static final int GAME_EVENTS_HC_REQ_BYTES = 16;
    /** Fixed wire byte size of one {@code GameEventInfo} record. */
    public static final int GAME_EVENT_INFO_WIRE_BYTES = 64;
    /** Flag bit 0: check vanilla wool/vibration occlusion ({@code BlockTags.OCCLUDES_VIBRATION_SIGNALS}). */
    public static final int GAME_EVENT_LISTEN_CHECK_OCCLUSION = 1 << 0;
    /** Bitmask of all valid {@code GAME_EVENT_LISTEN_*} flags. */
    public static final int GAME_EVENT_LISTEN_FLAGS_MASK = GAME_EVENT_LISTEN_CHECK_OCCLUSION;
    /** Maximum listening radius in blocks ({@code <= 0.0} removes). */
    public static final float GAME_EVENT_LISTEN_MAX_RADIUS = 64.0f;
    /** Maximum active game-event listeners per mod slot. */
    public static final int GAME_EVENT_LISTEN_MAX_PER_SLOT = 64;
    /** Maximum active game-event listeners across all mod slots. */
    public static final int GAME_EVENT_LISTEN_MAX_GLOBAL = 512;
    /** Per-slot bounded game-event ring capacity. */
    public static final int GAME_EVENT_RING_CAP = 128;
    /** Maximum entries returned by one {@link #SYNC_OP_GAME_EVENTS} call. */
    public static final int GAME_EVENT_POLL_MAX = 128;
    /** Returns {@code true} when {@code (x, y, z, radius, flags)} satisfies {@link #SYNC_OP_GAME_EVENT_LISTEN} bounds. */
    public static boolean isValidGameEventListenArgs(double x, double y, double z, float radius, int flags) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && Float.isFinite(radius) && radius <= GAME_EVENT_LISTEN_MAX_RADIUS
            && (flags & ~GAME_EVENT_LISTEN_FLAGS_MASK) == 0;
    }

    /** {@code WorldWrite.player_set_exhaustion_scale}: {@code slot:u32@0, player_id:u32@4, scale:f32@8 -> ok:u8}. */
    public static final int SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE = 924;
    /** Host-call request byte size for {@link #SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE}. */
    public static final int PLAYER_EXHAUSTION_SCALE_HC_REQ_BYTES = 12;
    /** Maximum per-slot scale accepted by {@link #SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE} ({@code 0.0..=100.0}; {@code 1.0} removes). */
    public static final float PLAYER_EXHAUSTION_SCALE_MAX = 100.0f;
    /** Maximum multiplied effective exhaustion scale across all active mod slots. */
    public static final float PLAYER_EXHAUSTION_SCALE_MAX_EFFECTIVE = 10_000.0f;
    /** Returns {@code true} when {@code scale} is finite and in {@code 0.0..=100.0}. */
    public static boolean isValidExhaustionScale(float scale) {
        return Float.isFinite(scale) && scale >= 0.0f && scale <= PLAYER_EXHAUSTION_SCALE_MAX;
    }

    /**
     * {@code WorldWrite.set_map_off_map_marker(keep_player) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, keep_player:u8@4} (5 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_SET_MAP_OFF_MAP_MARKER = 925;
    /** SDK vtable request byte size for {@code OP_WW_SET_MAP_OFF_MAP_MARKER}. */
    public static final int MAP_OFF_MAP_MARKER_SDK_REQ_BYTES = 1;
    /** Host-call request byte size for {@link #SYNC_OP_SET_MAP_OFF_MAP_MARKER}. */
    public static final int MAP_OFF_MAP_MARKER_HC_REQ_BYTES = 5;
    /** Response byte size for {@link #SYNC_OP_SET_MAP_OFF_MAP_MARKER}. */
    public static final int MAP_OFF_MAP_MARKER_RESP_BYTES = 1;

    /**
     * {@code WorldWrite.map_create_image(dim, colors) -> i32}.
     * Request: {@code dim:i32@0, colors:u8[16384]@4} (16,388 B).
     * Response: {@code map_id:i32@0} (4 B, {@code -1} on failure).
     */
    public static final int SYNC_OP_MAP_CREATE_IMAGE = 926;
    /** Width and height in pixels of a vanilla filled map ({@code 128}). */
    public static final int MAP_IMAGE_SIDE = 128;
    /** Exact color byte count of a {@code 128x128} filled map ({@code 16_384}). */
    public static final int MAP_IMAGE_BYTES = MAP_IMAGE_SIDE * MAP_IMAGE_SIDE;
    /** Exact request byte size for {@link #SYNC_OP_MAP_CREATE_IMAGE}. */
    public static final int MAP_CREATE_IMAGE_REQ_BYTES = 4 + MAP_IMAGE_BYTES;
    /** Exact response byte size for {@link #SYNC_OP_MAP_CREATE_IMAGE}. */
    public static final int MAP_CREATE_IMAGE_RESP_BYTES = 4;
    /** Maximum maps created per server tick via {@link #SYNC_OP_MAP_CREATE_IMAGE}. */
    public static final int MAP_CREATE_IMAGE_MAX_PER_TICK = 64;

    /** {@code WorldWrite.player_set_wear_scale}: {@code slot:u32@0, player_id:u32@4, items:u64@8, scale:f32@16 -> ok:u8}. */
    public static final int SYNC_OP_PLAYER_SET_WEAR_SCALE = 927;
    /** Host-call request byte size for {@link #SYNC_OP_PLAYER_SET_WEAR_SCALE}. */
    public static final int PLAYER_WEAR_SCALE_HC_REQ_BYTES = 20;
    /** Maximum per-rule scale accepted by {@link #SYNC_OP_PLAYER_SET_WEAR_SCALE} ({@code 0.0..=100.0}; {@code 1.0} removes). */
    public static final float PLAYER_WEAR_SCALE_MAX = 100.0f;
    /** Maximum multiplied effective wear scale across all active mod slots. */
    public static final float PLAYER_WEAR_SCALE_MAX_EFFECTIVE = 10_000.0f;
    /** Maximum active wear-scale rules per {@code (ownerSlot, player)}. */
    public static final int PLAYER_WEAR_SCALE_MAX_PER_SLOT_PLAYER = 16;
    /** Maximum active wear-scale rules globally across all slots and players. */
    public static final int PLAYER_WEAR_SCALE_MAX_GLOBAL = 2048;
    /** Returns {@code true} when {@code scale} is finite and in {@code 0.0..=100.0}. */
    public static boolean isValidWearScale(float scale) {
        return Float.isFinite(scale) && scale >= 0.0f && scale <= PLAYER_WEAR_SCALE_MAX;
    }

    /** {@code WorldWrite.set_boat_friction}: {@code slot:u32@0, block_hash:u64@4, friction:f32@12 -> ok:u8}. */
    public static final int SYNC_OP_SET_BOAT_FRICTION = 929;
    /** Host-call request byte size for {@link #SYNC_OP_SET_BOAT_FRICTION}. */
    public static final int BOAT_FRICTION_HC_REQ_BYTES = 16;
    /** Maximum boat friction accepted by {@link #SYNC_OP_SET_BOAT_FRICTION} ({@code 0.0..=1.0}; {@code > 1.0} causes exponential runaway in {@code AbstractBoat.floatBoat}). */
    public static final float BOAT_FRICTION_MAX = 1.0f;
    /** Maximum active boat-friction overrides per mod slot. */
    public static final int BOAT_FRICTION_MAX_PER_SLOT = 256;
    /** Maximum active boat-friction overrides globally across all mod slots. */
    public static final int BOAT_FRICTION_MAX_GLOBAL = 1024;
    /** Returns {@code true} when {@code (blockHash, friction)} is a valid set ({@code 0.0..=1.0}) or remove (finite {@code < 0.0}) request. */
    public static boolean isValidBoatFrictionArgs(long blockHash, float friction) {
        return blockHash != 0L && Float.isFinite(friction) && friction <= BOAT_FRICTION_MAX;
    }

    /** {@code WorldWrite.set_map_scan_for(map_id, y) -> bool} (12 B: {@code slot:u32, map_id:i32, y:i32} -> 1 B {@code ok:u8}). */
    public static final int SYNC_OP_SET_MAP_SCAN_FOR = 930;
    /** SDK vtable request byte size for {@code OP_WW_SET_MAP_SCAN_FOR}. */
    public static final int MAP_SCAN_FOR_SDK_REQ_BYTES = 8;
    /** Host-call request byte size for {@link #SYNC_OP_SET_MAP_SCAN_FOR}. */
    public static final int MAP_SCAN_FOR_HC_REQ_BYTES = 12;
    /** Response byte size for {@link #SYNC_OP_SET_MAP_SCAN_FOR}. */
    public static final int MAP_SCAN_FOR_RESP_BYTES = 1;
    /** Minimum inclusive {@code y} for {@link #SYNC_OP_SET_MAP_SCAN_FOR} (outside removes). */
    public static final int MAP_SCAN_FOR_MIN_Y = -2048;
    /** Maximum inclusive {@code y} for {@link #SYNC_OP_SET_MAP_SCAN_FOR} (outside removes). */
    public static final int MAP_SCAN_FOR_MAX_Y = 2031;
    /** Maximum active per-map scan rules per mod slot ({@code 1024}). */
    public static final int MAP_SCAN_FOR_MAX_PER_SLOT = 1024;
    /** Maximum active per-map scan rules across all mod slots ({@code 4096}). */
    public static final int MAP_SCAN_FOR_MAX_ENTRIES = 4096;

    /** {@code WorldRead.dimension_flags(dim) -> u32} (common, read-only; 4 B {@code dim:i32} -> 4 B {@code flags:u32}). */
    public static final int SYNC_OP_DIMENSION_FLAGS = 931;
    /** Request byte size for {@link #SYNC_OP_DIMENSION_FLAGS}. */
    public static final int DIMENSION_FLAGS_REQ_BYTES = 4;
    /** Response byte size for {@link #SYNC_OP_DIMENSION_FLAGS}. */
    public static final int DIMENSION_FLAGS_RESP_BYTES = 4;
    /** {@link #SYNC_OP_DIMENSION_FLAGS} bit 0: dimension is loaded on the calling side. */
    public static final int DIM_FLAG_LOADED = 1 << 0;
    /** {@link #SYNC_OP_DIMENSION_FLAGS} bit 1: {@code DimensionType.hasCeiling()}. */
    public static final int DIM_FLAG_HAS_CEILING = 1 << 1;
    /** {@link #SYNC_OP_DIMENSION_FLAGS} bit 2: {@code DimensionType.hasSkyLight()}. */
    public static final int DIM_FLAG_HAS_SKY_LIGHT = 1 << 2;
    /** {@link #SYNC_OP_DIMENSION_FLAGS} bit 3: {@code DimensionType.hasFixedTime()}. */
    public static final int DIM_FLAG_HAS_FIXED_TIME = 1 << 3;

    /**
     * {@code WorldWrite.set_block_type_inside_effect(block_hash, speed_xz, speed_y, fall_scale) -> bool}.
     * Host-call request: {@code owner_slot:u32@0, block_hash:u64@4, speed_xz:f32@12, speed_y:f32@16, fall_scale:f32@20} (24 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_SET_BLOCK_TYPE_INSIDE_EFFECT = 932;
    /** SDK vtable request byte size for {@code OP_WW_SET_BLOCK_TYPE_INSIDE_EFFECT}. */
    public static final int INSIDE_EFFECT_SDK_REQ_BYTES = 20;
    /** Host-call request byte size for {@link #SYNC_OP_SET_BLOCK_TYPE_INSIDE_EFFECT}. */
    public static final int INSIDE_EFFECT_HC_REQ_BYTES = 24;
    /** Response byte size for {@link #SYNC_OP_SET_BLOCK_TYPE_INSIDE_EFFECT}. */
    public static final int INSIDE_EFFECT_RESP_BYTES = 1;
    /** Maximum active {@code set_block_type_inside_effect} bindings per mod slot. */
    public static final int INSIDE_EFFECT_MAX_PER_SLOT = 256;
    /** Maximum active {@code set_block_type_inside_effect} bindings across all mod slots. */
    public static final int INSIDE_EFFECT_MAX_GLOBAL = 1024;

    /** Returns {@code true} when all three inside-effect multipliers are finite and in {@code [0.0, 1.0]}. */
    public static boolean isValidInsideEffect(float speedXz, float speedY, float fallScale) {
        return Float.isFinite(speedXz) && speedXz >= 0.0f && speedXz <= 1.0f
            && Float.isFinite(speedY) && speedY >= 0.0f && speedY <= 1.0f
            && Float.isFinite(fallScale) && fallScale >= 0.0f && fallScale <= 1.0f;
    }

    /** {@code WorldWrite.player_set_sprint_blocked}: {@code slot:u32@0, player_id:u32@4, blocked:u8@8 -> ok:u8}. */
    public static final int SYNC_OP_PLAYER_SET_SPRINT_BLOCKED = 933;
    /** Host-call request byte size for {@link #SYNC_OP_PLAYER_SET_SPRINT_BLOCKED}. */
    public static final int PLAYER_SPRINT_BLOCKED_HC_REQ_BYTES = 9;

    /** {@code WorldWrite.play_sound_to_player}: {@code player_id:u32@0, sound_hash:u64@4, x:f64@12, y:f64@20, z:f64@28, volume:f32@36, pitch:f32@40, flags:u16@44, pad:u16@46 -> ok:u8}. */
    public static final int SYNC_OP_PLAY_SOUND_TO_PLAYER = 934;
    /** Exact request byte size for {@link #SYNC_OP_PLAY_SOUND_TO_PLAYER}. */
    public static final int PLAY_SOUND_TO_PLAYER_REQ_BYTES = 48;
    /** Maximum {@link #SYNC_OP_PLAY_SOUND_TO_PLAYER} packets sent per server tick. */
    public static final int PLAY_SOUND_TO_PLAYER_MAX_PER_TICK = 128;
    /** Valid {@code flags} bitmask for {@link #SYNC_OP_PLAY_SOUND_TO_PLAYER} (matches {@code encode_client_sound_flags} and legacy one-shot bits). */
    public static final int PLAY_SOUND_TO_PLAYER_FLAGS_MASK =
        HostAbi.SOUND_UI_2D | HostAbi.SOUND_SRC_PLAYERS | HostAbi.SOUND_HAS_SOURCE | HostAbi.SOUND_SOURCE_MASK;
    /** Returns {@code true} when {@code flags} has no unknown bits and a valid {@code SoundSource} ordinal when {@code SOUND_HAS_SOURCE} is set. */
    public static boolean isValidPlaySoundToPlayerFlags(int flags) {
        if ((flags & ~PLAY_SOUND_TO_PLAYER_FLAGS_MASK) != 0) {
            return false;
        }
        if ((flags & HostAbi.SOUND_HAS_SOURCE) != 0) {
            return HudPhaseCodec.decodeSoundSourceOrdinal(flags) >= 0;
        }
        return (flags & HostAbi.SOUND_SOURCE_MASK) == 0;
    }
    /** Returns {@code true} when {@code (x, y, z, volume, pitch, flags)} satisfies {@link #SYNC_OP_PLAY_SOUND_TO_PLAYER} bounds. */
    public static boolean isValidPlaySoundToPlayerArgs(double x, double y, double z, float volume, float pitch, int flags) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && Float.isFinite(volume) && volume >= 0.0f
            && Float.isFinite(pitch) && pitch >= 0.0f
            && isValidPlaySoundToPlayerFlags(flags);
    }

    /** {@code WorldWrite.anvil_adjust_wear}: {@code break_chance:f32@0, prior_work:i32@4 -> ok:u8} (valid only inside {@code .AnvilEval}). */
    public static final int SYNC_OP_ANVIL_ADJUST_WEAR = 935;
    /** Exact request byte size for {@link #SYNC_OP_ANVIL_ADJUST_WEAR}. */
    public static final int ANVIL_ADJUST_WEAR_REQ_BYTES = 8;
    /** Sentinel {@code break_chance} keeping vanilla's {@code 0.12f} (or an earlier mod's value). */
    public static final float ANVIL_ADJUST_WEAR_KEEP_CHANCE = -1.0f;
    /** Sentinel {@code prior_work} keeping vanilla's {@code minecraft:repair_cost} (or an earlier mod's value). */
    public static final int ANVIL_ADJUST_WEAR_KEEP_PRIOR_WORK = -1;
    /** Vanilla anvil break/damage chance per use ({@code 0.12f}). */
    public static final float ANVIL_VANILLA_BREAK_CHANCE = 0.12f;
    /** Returns {@code true} when {@code breakChance} is {@code -1.0f} or finite {@code 0.0..=1.0}, and {@code priorWork >= -1}. */
    public static boolean isValidAnvilAdjustWear(float breakChance, int priorWork) {
        boolean chanceOk = Float.isFinite(breakChance)
            && (breakChance == ANVIL_ADJUST_WEAR_KEEP_CHANCE || (breakChance >= 0.0f && breakChance <= 1.0f));
        return chanceOk && priorWork >= ANVIL_ADJUST_WEAR_KEEP_PRIOR_WORK;
    }

    /** {@code WorldWrite.enchantment_deny_pair}: {@code slot:u32@0, ench_a:u64@4, ench_b:u64@12, deny:u8@20, pad[3]=0@21 -> ok:u8}. */
    public static final int SYNC_OP_ENCHANTMENT_DENY_PAIR = 936;

    /** {@code WorldWrite.enchantment_deny}: {@code slot:u32@0, ench_hash:u64@4, sources:u32@12, deny:u8@16, pad[3]=0@17 -> ok:u8}. */
    public static final int SYNC_OP_ENCHANTMENT_DENY = 937;
    /** Exact host-call request byte size for {@link #SYNC_OP_ENCHANTMENT_DENY}. */
    public static final int ENCHANT_DENY_HC_REQ_BYTES = 20;
    /** {@code WorldWrite.enchantment_deny} source bit 0: enchanting table ({@code EnchantmentMenu.getEnchantmentList}). */
    public static final int ENCHANT_SOURCE_TABLE = 1 << 0;
    /** Bitmask of all valid {@code ENCHANT_SOURCE_*} bits. */
    public static final int ENCHANT_SOURCE_VALID_MASK = ENCHANT_SOURCE_TABLE;
    /** Maximum active per-slot {@code WorldWrite.enchantment_deny} entries across all slots. */
    public static final int ENCHANT_DENY_MAX_RULES = 4096;
    /** Returns {@code true} when {@code (enchHash, sources)} satisfies {@link #SYNC_OP_ENCHANTMENT_DENY} bounds. */
    public static boolean isValidEnchantDenyArgs(long enchHash, int sources) {
        return enchHash != 0L && sources != 0 && (sources & ~ENCHANT_SOURCE_VALID_MASK) == 0;
    }

    /**
     * {@code WorldWrite.set_world_weather(dim, kind, duration_ticks) -> bool}.
     * Request: {@code dim:i32@0, kind:u8@4, pad[3]=0@5, duration_ticks:u32@8} (12 B).
     * Response: {@code ok:u8@0} (1 B).
     */
    public static final int SYNC_OP_SET_WORLD_WEATHER = 939;
    /** Exact request byte size for {@link #SYNC_OP_SET_WORLD_WEATHER}. */
    public static final int SET_WEATHER_REQ_BYTES = 12;
    /** {@code WorldWrite.set_world_weather} kind: clear skies. */
    public static final int WEATHER_CLEAR = 0;
    /** {@code WorldWrite.set_world_weather} kind: rain. */
    public static final int WEATHER_RAIN = 1;
    /** {@code WorldWrite.set_world_weather} kind: thunderstorm. */
    public static final int WEATHER_THUNDER = 2;
    /** Maximum explicit {@code duration_ticks} for {@link #SYNC_OP_SET_WORLD_WEATHER} ({@code 0} = vanilla default random). */
    public static final int WEATHER_DURATION_MAX_TICKS = 1_000_000;

    /** Returns {@code true} when {@code (kind, durationTicks)} satisfies {@link #SYNC_OP_SET_WORLD_WEATHER} bounds. */
    public static boolean isValidSetWeather(int kind, int durationTicks) {
        return kind >= WEATHER_CLEAR && kind <= WEATHER_THUNDER
            && durationTicks >= 0 && durationTicks <= WEATHER_DURATION_MAX_TICKS;
    }

    /** {@code WorldRead.player_has_advancement} (server-only, read-only): {@code player_id:u32@0, adv_len:u16@4, adv_id[adv_len]@6 -> state:u8} (0=None, 1=false, 2=true). */
    public static final int SYNC_OP_PLAYER_HAS_ADVANCEMENT = 938;
    /** Fixed request header byte size for {@link #SYNC_OP_PLAYER_HAS_ADVANCEMENT}. */
    public static final int PLAYER_HAS_ADV_REQ_HDR_BYTES = 6;
    /** Maximum {@code adv_id} byte length for {@link #SYNC_OP_PLAYER_HAS_ADVANCEMENT}. */
    public static final int PLAYER_HAS_ADV_ID_MAX_BYTES = 256;
    /** Maximum total request byte size for {@link #SYNC_OP_PLAYER_HAS_ADVANCEMENT}. */
    public static final int PLAYER_HAS_ADV_REQ_MAX_BYTES = PLAYER_HAS_ADV_REQ_HDR_BYTES + PLAYER_HAS_ADV_ID_MAX_BYTES;
    /** Fixed response byte size for {@link #SYNC_OP_PLAYER_HAS_ADVANCEMENT}. */
    public static final int PLAYER_HAS_ADV_RESP_BYTES = 1;

    /**
     * Returns {@code true} when {@code buf[off..off+len)} is a strict lowercase ASCII {@code ns:path}
     * identifier ({@code 1..=256} B, exactly one {@code :}, non-empty {@code ns} in {@code [a-z0-9_.-]},
     * non-empty {@code path} in {@code [a-z0-9/._-]}).
     */
    public static boolean isValidAdvancementIdBytes(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len <= 0 || len > PLAYER_HAS_ADV_ID_MAX_BYTES || off + len > buf.length) {
            return false;
        }
        int colon = -1;
        for (int i = 0; i < len; i++) {
            int b = buf[off + i] & 0xFF;
            if (b == ':') {
                if (colon >= 0 || i == 0 || i + 1 == len) {
                    return false;
                }
                colon = i;
            } else {
                boolean okCommon = (b >= 'a' && b <= 'z') || (b >= '0' && b <= '9') || b == '_' || b == '-' || b == '.';
                boolean okSlash = colon >= 0 && b == '/';
                if (!okCommon && !okSlash) {
                    return false;
                }
            }
        }
        return colon >= 0;
    }

    /** {@code WorldWrite.death_event_set_text}: {@code kind:u8@0, pad:u8=0@1, len:u16@2, utf8[len]@4 -> ok:u8}. */
    public static final int SYNC_OP_DEATH_EVENT_SET_TEXT = 940;
    /** Fixed header byte size for {@link #SYNC_OP_DEATH_EVENT_SET_TEXT}. */
    public static final int DEATH_TEXT_SET_HDR_BYTES = 4;
    /** Maximum UTF-8 bytes for {@code DEATH_TEXT_PLAIN} in {@link #SYNC_OP_DEATH_EVENT_SET_TEXT}. */
    public static final int DEATH_TEXT_PLAIN_MAX_BYTES = 1024;
    /** Maximum UTF-8 bytes for {@code DEATH_TEXT_JSON} in {@link #SYNC_OP_DEATH_EVENT_SET_TEXT}. */
    public static final int DEATH_TEXT_JSON_MAX_BYTES = PlayerOpsCodec.DEATH_TEXT_MAX_BYTES;

    /** {@code WorldWrite.set_raid_waves}: {@code slot:u32@0, id_len:u16@4, count_len:u8@6 (0|8), pad:u8=0@7, counts:[u8;8]@8, id[id_len]@16 -> ok:u8}. */
    public static final int SYNC_OP_SET_RAID_WAVES = 942;
    /** Fixed header byte size for {@link #SYNC_OP_SET_RAID_WAVES}. */
    public static final int RAID_WAVES_HC_HDR_BYTES = 16;
    /** Number of raid wave slots ({@code 8}, matching {@link McntExtDir#RAIDER_WAVE_COUNT}). */
    public static final int RAID_WAVES_COUNT = McntExtDir.RAIDER_WAVE_COUNT;
    /** Maximum spawns per wave ({@code 64}, matching {@link McntExtDir#RAIDER_MAX_PER_WAVE}). */
    public static final int RAID_WAVES_MAX_PER_WAVE = McntExtDir.RAIDER_MAX_PER_WAVE;
    /** Maximum UTF-8 byte length of {@code entity_type} in {@link #SYNC_OP_SET_RAID_WAVES}. */
    public static final int RAID_WAVES_MAX_ID_BYTES = 256;
    /** Maximum active raid-wave overrides per mod slot. */
    public static final int RAID_WAVES_MAX_PER_SLOT = 256;
    /** Maximum active raid-wave overrides across all mod slots. */
    public static final int RAID_WAVES_MAX_TOTAL = 1_024;
    /** Returns {@code true} when {@code text} has no NUL, C0, DEL, C1, or legacy section sign ({@code U+00A7}). */
    public static boolean isValidPlainDeathText(String text) {
        if (text == null) return false;
        for (int i = 0, n = text.length(); i < n; i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7F || (c >= 0x80 && c <= 0x9F) || c == '\u00A7') {
                return false;
            }
        }
        return true;
    }

    /** {@code WorldWrite.set_player_display_name}: {@code slot:u32@0, player_id:u32@4, len:u16@8, pad:u16=0@10, utf8[len]@12 -> ok:u8}. */
    public static final int SYNC_OP_SET_PLAYER_DISPLAY_NAME = 941;
    /** Fixed host-call header byte size for {@link #SYNC_OP_SET_PLAYER_DISPLAY_NAME}. */
    public static final int PLAYER_DISPLAY_NAME_HC_HDR_BYTES = 12;
    /** Maximum UTF-8 JSON bytes accepted by {@link #SYNC_OP_SET_PLAYER_DISPLAY_NAME} (matches {@link CombatEntityCodec#ENTITY_NAME_JSON_MAX_BYTES}). */
    public static final int PLAYER_DISPLAY_NAME_JSON_MAX_BYTES = CombatEntityCodec.ENTITY_NAME_JSON_MAX_BYTES;
    /** Maximum active {@code (player UUID, mod slot)} display-name overrides across all slots. */
    public static final int PLAYER_DISPLAY_NAME_MAX_RULES = 4096;

    /** Server-only, read-only {@code WorldRead.dragon_killed_before}: {@code 0 B -> 1 B (0=None, 1=false, 2=true)}. */
    public static final int SYNC_OP_DRAGON_KILLED_BEFORE = 943;
    /** Exact response byte size for {@link #SYNC_OP_DRAGON_KILLED_BEFORE}. */
    public static final int DRAGON_KILLED_BEFORE_RESP_BYTES = 1;
    /** Server-only, read-only {@code WorldRead.weather_timers}: {@code dim:i32 (4 B) -> 1 B absent (0) or 16 B present (present:u8, raining:u8, thundering:u8, pad:u8=0, clear:u32, rain:u32, thunder:u32 LE)}. */
    public static final int SYNC_OP_WEATHER_TIMERS = 947;
    /** Exact request byte size for {@link #SYNC_OP_WEATHER_TIMERS}. */
    public static final int WEATHER_TIMERS_REQ_BYTES = 4;
    /** Exact present response byte size for {@link #SYNC_OP_WEATHER_TIMERS}. */
    public static final int WEATHER_TIMERS_RESP_BYTES = 16;
    /** Server-only, read-only {@code WorldRead.player_stat}: {@code player_id:u32@0, stat_type:u8@4, pad:u8[3]=0@5, target_hash:u64@8 (16 B) -> value:i32@0 (4 B LE)}. */
    public static final int SYNC_OP_PLAYER_STAT = 951;
    /** Exact request byte size for {@link #SYNC_OP_PLAYER_STAT}. */
    public static final int PLAYER_STAT_REQ_BYTES = 16;
    /** Exact response byte size for {@link #SYNC_OP_PLAYER_STAT}. */
    public static final int PLAYER_STAT_RESP_BYTES = 4;
    /** Server-only, read-only {@code WorldRead.server_tick_state}: {@code 0 B -> 1 B absent (0) or 8 B present (present:u8=1, flags:u8, pad:u16=0, tick_rate:f32 LE)}. */
    public static final int SYNC_OP_SERVER_TICK_STATE = 953;
    /** Exact request byte size for {@link #SYNC_OP_SERVER_TICK_STATE}. */
    public static final int SERVER_TICK_STATE_REQ_BYTES = 0;
    /** Exact present response byte size for {@link #SYNC_OP_SERVER_TICK_STATE}. */
    public static final int SERVER_TICK_STATE_RESP_BYTES = 8;
    /** Flag bit for {@link #SYNC_OP_SERVER_TICK_STATE}: {@code runs_normally}. */
    public static final int SERVER_TICK_FLAG_RUNS_NORMALLY = 1;
    /** Flag bit for {@link #SYNC_OP_SERVER_TICK_STATE}: {@code frozen}. */
    public static final int SERVER_TICK_FLAG_FROZEN = 2;
    /** Flag bit for {@link #SYNC_OP_SERVER_TICK_STATE}: {@code stepping}. */
    public static final int SERVER_TICK_FLAG_STEPPING = 4;
    /** Flag bit for {@link #SYNC_OP_SERVER_TICK_STATE}: {@code sprinting}. */
    public static final int SERVER_TICK_FLAG_SPRINTING = 8;
    /** Mask of all valid flag bits for {@link #SYNC_OP_SERVER_TICK_STATE}. */
    public static final int SERVER_TICK_FLAG_MASK = 0x0F;
    /** Common, read-only {@code WorldRead.block_change_status}: {@code 0 B -> 24 B (latest_seq:u64@0, dropped:u64@8, reset_epoch:u64@16 LE)}. */
    public static final int SYNC_OP_BLOCK_CHANGE_STATUS = 954;
    /** Exact request byte size for {@link #SYNC_OP_BLOCK_CHANGE_STATUS}. */
    public static final int BLOCK_CHANGE_STATUS_REQ_BYTES = 0;
    /** Exact response byte size for {@link #SYNC_OP_BLOCK_CHANGE_STATUS}. */
    public static final int BLOCK_CHANGE_STATUS_RESP_BYTES = 24;
    /** Common, read-only {@code WorldRead.block_state_prop_values}: {@code state_id:u32@0, req_max:u32@4, name_len:u32@8, utf8[name_len]@12 -> total:i64@0, copy_len:u32@8, utf8@12}. */
    public static final int SYNC_OP_BLOCK_STATE_PROP_VALUES = 955;
    /** Fixed request header byte size for {@link #SYNC_OP_BLOCK_STATE_PROP_VALUES}. */
    public static final int BLOCK_STATE_PROP_VALUES_REQ_HDR_BYTES = 12;
    /** Maximum serialized UTF-8 byte length returned by {@link #SYNC_OP_BLOCK_STATE_PROP_VALUES} ({@code 8 KiB}). */
    public static final int BLOCK_STATE_PROP_VALUES_MAX_BYTES = 8_192;
    /** Common, read-only {@code WorldRead.sweep_player}: {@code player_id:u32@0, pad:u32=0@4, dx:f64@8, dy:f64@16, dz:f64@24 -> 1 B (0) or present:u8@0, pad:u8[3]=0@1, flags:u32@4, dx:f64@8, dy:f64@16, dz:f64@24}. */
    public static final int SYNC_OP_SWEEP_PLAYER = 956;
    /** Exact request byte size for {@link #SYNC_OP_SWEEP_PLAYER}. */
    public static final int PLAYER_SWEEP_REQ_BYTES = 32;
    /** Exact present response byte size for {@link #SYNC_OP_SWEEP_PLAYER}. */
    public static final int PLAYER_SWEEP_RESP_BYTES = 32;
    /** Maximum allowed per-axis displacement magnitude (blocks) for {@link #SYNC_OP_SWEEP_PLAYER}. */
    public static final double PLAYER_SWEEP_MAX_DIST = 8.0;
    /** {@code PlayerSweep.flags}: movement toward {@code -X} was clipped. */
    public static final int PLAYER_SWEEP_HIT_X_NEG = 1 << 0;
    /** {@code PlayerSweep.flags}: movement toward {@code +X} was clipped. */
    public static final int PLAYER_SWEEP_HIT_X_POS = 1 << 1;
    /** {@code PlayerSweep.flags}: movement toward {@code -Y} was clipped. */
    public static final int PLAYER_SWEEP_HIT_Y_NEG = 1 << 2;
    /** {@code PlayerSweep.flags}: movement toward {@code +Y} was clipped. */
    public static final int PLAYER_SWEEP_HIT_Y_POS = 1 << 3;
    /** {@code PlayerSweep.flags}: movement toward {@code -Z} was clipped. */
    public static final int PLAYER_SWEEP_HIT_Z_NEG = 1 << 4;
    /** {@code PlayerSweep.flags}: movement toward {@code +Z} was clipped. */
    public static final int PLAYER_SWEEP_HIT_Z_POS = 1 << 5;
    /** {@code PlayerSweep.flags}: at least one overlapping chunk (with 1-block margin) was unloaded. */
    public static final int PLAYER_SWEEP_FLAG_UNLOADED = 1 << 6;
    /** {@code PlayerSweep.flags}: world border clipped the sweep on X or Z. */
    public static final int PLAYER_SWEEP_HIT_BORDER = 1 << 7;
    /** Mask of all valid {@code PlayerSweep.flags} bits. */
    public static final int PLAYER_SWEEP_FLAG_MASK = 0xFF;
    /** Server-only, read-only {@code WorldRead.player_known_movement}: {@code player_id:u32@0 -> 1 B (0) or present:u8@0, pad:u8[7]=0@1, vx:f64@8, vy:f64@16, vz:f64@24}. */
    public static final int SYNC_OP_PLAYER_KNOWN_MOVEMENT = 957;
    /** Exact request byte size for {@link #SYNC_OP_PLAYER_KNOWN_MOVEMENT}. */
    public static final int PLAYER_KNOWN_MOVEMENT_REQ_BYTES = 4;
    /** Exact present response byte size for {@link #SYNC_OP_PLAYER_KNOWN_MOVEMENT}. */
    public static final int PLAYER_KNOWN_MOVEMENT_RESP_BYTES = 32;
    /** Server-only, read-only {@code WorldRead.player_movement_sample}: {@code player_id:u32@0 -> 1 B (0) or present:u8@0, pad:u8[3]=0@1, dim:i32@4, x:f64@8, y:f64@16, z:f64@24, yaw:f32@32, pitch:f32@36, discontinuities:u64@40}. */
    public static final int SYNC_OP_PLAYER_MOVEMENT_SAMPLE = 961;
    /** {@code WorldRead.dimension_is_day(dim) -> Option<bool>} (server-only, read-only; 4 B {@code dim:i32} -> 1 B {@code 0=None,1=false,2=true}). */
    public static final int SYNC_OP_DIMENSION_IS_DAY = 962;
    /** Request byte size for {@link #SYNC_OP_DIMENSION_IS_DAY}. */
    public static final int DIMENSION_IS_DAY_REQ_BYTES = 4;
    /** Response byte size for {@link #SYNC_OP_DIMENSION_IS_DAY}. */
    public static final int DIMENSION_IS_DAY_RESP_BYTES = 1;
    /** {@code WorldWrite.drop_container_stack} (server-only, mutating; 40 B req -> 12 B {@code status:u32, accepted:i64}). */
    public static final int SYNC_OP_DROP_CONTAINER_STACK = 963;
    /** Request byte size for {@link #SYNC_OP_DROP_CONTAINER_STACK}. */
    public static final int DROP_CONTAINER_STACK_REQ_BYTES = 40;
    /** Response byte size for {@link #SYNC_OP_DROP_CONTAINER_STACK}. */
    public static final int DROP_CONTAINER_STACK_RESP_BYTES = 12;
    /** Maximum worst-case {@code ItemEntity} count per {@link #SYNC_OP_DROP_CONTAINER_STACK} call. */
    public static final int DROP_CONTAINER_MAX_ENTITIES = PlayerOpsCodec.DROP_ITEM_EX_MAX_ENTITIES;
    /** {@link #SYNC_OP_DROP_CONTAINER_STACK} status: all items accepted. */
    public static final int DROP_OK = 0;
    /** {@link #SYNC_OP_DROP_CONTAINER_STACK} status: denied / wrong thread / stopping. */
    public static final int DROP_ERR_DENIED = 1;
    /** {@link #SYNC_OP_DROP_CONTAINER_STACK} status: invalid stack, metadata, or out-of-bounds pos. */
    public static final int DROP_ERR_INVALID = 2;
    /** {@link #SYNC_OP_DROP_CONTAINER_STACK} status: target dimension or chunk is unloaded. */
    public static final int DROP_ERR_UNLOADED = 3;
    /** {@link #SYNC_OP_DROP_CONTAINER_STACK} status: worst-case split count exceeds {@link #DROP_CONTAINER_MAX_ENTITIES}. */
    public static final int DROP_ERR_OVERFLOW = 4;
    /** {@code WorldWrite.command_send_success} (server-only, mutating, active {@code CommandExec} only; {@code flags:u8 + json} -> {@code 1 B} bool). */
    public static final int SYNC_OP_COMMAND_SEND_SUCCESS = 964;
    /** Request header byte size for {@link #SYNC_OP_COMMAND_SEND_SUCCESS}. */
    public static final int COMMAND_SEND_SUCCESS_REQ_HDR_BYTES = 1;
    /** Maximum UTF-8 JSON component byte length for {@link #SYNC_OP_COMMAND_SEND_SUCCESS} ({@code 16 KiB}). */
    public static final int COMMAND_SEND_SUCCESS_MAX_BYTES = CombatEntityCodec.CHAT_MESSAGE_JSON_MAX_BYTES;
    /** {@link #SYNC_OP_COMMAND_SEND_SUCCESS} flag bit 0: broadcast to admins via {@code CommandSourceStack.sendSuccess}. */
    public static final int COMMAND_SEND_SUCCESS_FLAG_BROADCAST = 1;
    /** {@code WorldWrite.synthetic_player_act_later} (server-only, mutating; {@code 128 B} req -> {@code 16 B} submit). */
    public static final int SYNC_OP_SYNTH_ACT_LATER = 965;
    /** {@code WorldWrite.synthetic_player_act_take} (server-only, mutating; {@code 8 B} ticket -> {@code 28..=668 B} result). */
    public static final int SYNC_OP_SYNTH_ACT_TAKE = 966;
    /** {@code WorldWrite.schedule_block_tick} (server-only, mutating; {@code 20 B} req -> {@code 1 B} bool). */
    public static final int SYNC_OP_SCHEDULE_BLOCK_TICK = 967;
    /** Request byte size for {@link #SYNC_OP_SCHEDULE_BLOCK_TICK}. */
    public static final int SCHEDULE_BLOCK_TICK_REQ_BYTES = 20;
    /** Maximum delay in server ticks accepted by {@link #SYNC_OP_SCHEDULE_BLOCK_TICK} (24 h at 20 TPS). */
    public static final int SCHEDULE_BLOCK_TICK_MAX_DELAY = 1_728_000;
    /** {@code WorldRead.map_info} (server-only, read-only; {@code 4 B} map_id -> {@code 16 B} info). */
    public static final int SYNC_OP_MAP_INFO = 968;
    /** Request byte size for {@link #SYNC_OP_MAP_INFO}. */
    public static final int MAP_INFO_REQ_BYTES = 4;
    /** Response byte size for {@link #SYNC_OP_MAP_INFO}. */
    public static final int MAP_INFO_RESP_BYTES = 16;
    /** Maximum vanilla filled-map zoom scale ({@code MapItemSavedData.MAX_SCALE}). */
    public static final int MAP_INFO_MAX_SCALE = 4;
    /** {@code WorldWrite.player_recipe_crafted} (server-only, mutating; {@code 16 + n*8 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_PLAYER_RECIPE_CRAFTED = 969;
    /** Request header byte size for {@link #SYNC_OP_PLAYER_RECIPE_CRAFTED}. */
    public static final int RECIPE_CRAFTED_REQ_HDR_BYTES = 16;
    /** Maximum ingredient hashes accepted by {@link #SYNC_OP_PLAYER_RECIPE_CRAFTED}. */
    public static final int RECIPE_CRAFTED_MAX_INGREDIENTS = 64;
    /** Maximum request byte size for {@link #SYNC_OP_PLAYER_RECIPE_CRAFTED}. */
    public static final int RECIPE_CRAFTED_REQ_MAX_BYTES = RECIPE_CRAFTED_REQ_HDR_BYTES + RECIPE_CRAFTED_MAX_INGREDIENTS * 8;
    /** {@code WorldRead.poi_find} (server-only, read-only, loaded chunks only; {@code 32 B} -> {@code 4 + n*24 B}). */
    public static final int SYNC_OP_POI_FIND = 970;
    /** Request byte size for {@link #SYNC_OP_POI_FIND}. */
    public static final int POI_FIND_REQ_BYTES = 32;
    /** Response header byte size for {@link #SYNC_OP_POI_FIND}. */
    public static final int POI_FIND_RESP_HDR_BYTES = 4;
    /** Wire byte size of one {@code PoiInfo} entry. */
    public static final int POI_INFO_BYTES = 24;
    /** Maximum search radius in blocks for {@link #SYNC_OP_POI_FIND}. */
    public static final int POI_FIND_MAX_RADIUS = 128;
    /** Maximum returned entries for {@link #SYNC_OP_POI_FIND}. */
    public static final int POI_FIND_MAX_RESULTS = 256;
    /** {@code WorldWrite.open_merchant_menu} (server-only, mutating; {@code 16 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_OPEN_MERCHANT_MENU = 971;
    /** Request byte size for {@link #SYNC_OP_OPEN_MERCHANT_MENU}. */
    public static final int OPEN_MERCHANT_MENU_REQ_BYTES = 16;
    /** {@code WorldWrite.fishing_set_bite} (server-only, mutating; {@code 12 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_FISHING_SET_BITE = 972;
    /** Request byte size for {@link #SYNC_OP_FISHING_SET_BITE}. */
    public static final int FISHING_SET_BITE_REQ_BYTES = 12;
    /** Sentinel {@code ticks} value disabling bites until the next call ({@code -1}). */
    public static final int FISHING_BITE_NEVER = -1;
    /** {@code WorldWrite.dispense_item} (server-only, mutating; {@code 40 B} -> {@code 20 B} optional stack). */
    public static final int SYNC_OP_DISPENSE_ITEM = 973;
    /** {@code WorldWrite.player_sleep_at} (server-only, mutating; {@code 24 B} -> {@code 1 B} {@code SLEEP_RESULT_*}). */
    public static final int SYNC_OP_PLAYER_SLEEP_AT = 974;
    /** Request byte size for {@link #SYNC_OP_PLAYER_SLEEP_AT} ({@code owner_slot:u32, player_id:u32, x:i32, y:i32, z:i32, height:f32}). */
    public static final int PLAYER_SLEEP_AT_REQ_BYTES = 24;
    /** Maximum allowed surface {@code height} for {@link #SYNC_OP_PLAYER_SLEEP_AT}. */
    public static final float PLAYER_SLEEP_AT_MAX_HEIGHT = 2.0f;
    /** {@code WorldWrite.weapon_ammo_rule} (server-only, mutating; {@code 24 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_WEAPON_AMMO_RULE = 975;
    /** Request byte size for {@link #SYNC_OP_WEAPON_AMMO_RULE} ({@code owner_slot:u32, flags:u32, weapon:u64, ammo:u64}). */
    public static final int WEAPON_AMMO_RULE_REQ_BYTES = 24;
    /** {@code WorldWrite.weapon_ammo_rule} flag: prefer this ammo in inventory (held items still win). */
    public static final int AMMO_RULE_PREFER = 1;
    /** {@code WorldWrite.weapon_ammo_rule} flag: Infinity saves this ammo. */
    public static final int AMMO_RULE_INFINITY = 2;
    /** {@code WorldWrite.weapon_ammo_rule} flag: with Infinity, shoot this ammo with none in inventory. */
    public static final int AMMO_RULE_INFINITY_WITHOUT_AMMO = 4;
    /** Bitmask of all valid {@code WorldWrite.weapon_ammo_rule} flags. */
    public static final int AMMO_RULE_FLAGS_MASK = 7;
    /** Maximum {@code WorldWrite.weapon_ammo_rule} entries per mod slot. */
    public static final int WEAPON_AMMO_RULE_MAX_PER_SLOT = 1024;
    /** Maximum {@code WorldWrite.weapon_ammo_rule} entries across all mod slots. */
    public static final int WEAPON_AMMO_RULE_MAX_TOTAL = 4096;
    /** {@code Admin.world_backup_start} (server-only, mutating; {@code 40 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_WORLD_BACKUP_START = 976;
    /** {@code Admin.world_backup_status} (server-only, read-only; {@code 0 B} -> {@code 48 B} status). */
    public static final int SYNC_OP_WORLD_BACKUP_STATUS = 977;
    /** {@code WorldRead.should_tick_blocks_at} (server-only, read-only, zero-load; {@code 12 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_SHOULD_TICK_BLOCKS_AT = 978;
    /** Request byte size for {@link #SYNC_OP_SHOULD_TICK_BLOCKS_AT}. */
    public static final int SHOULD_TICK_BLOCKS_AT_REQ_BYTES = 12;
    /** {@code WorldWrite.damage_stack} (server-only, mutating; {@code 28 B} -> {@code 20 B} result). */
    public static final int SYNC_OP_DAMAGE_STACK = 979;
    /** Request byte size for {@link #SYNC_OP_DAMAGE_STACK}. */
    public static final int DAMAGE_STACK_REQ_BYTES = 28;
    /** Response byte size for {@link #SYNC_OP_DAMAGE_STACK}. */
    public static final int DAMAGE_STACK_RESP_BYTES = 20;
    /** Maximum positive damage amount accepted by {@link #SYNC_OP_DAMAGE_STACK}. */
    public static final int STACK_DAMAGE_MAX_AMOUNT = 1_000_000;
    public static final int STACK_DAMAGE_REFUSED = 0;
    public static final int STACK_DAMAGE_UNCHANGED = 1;
    public static final int STACK_DAMAGE_DAMAGED = 2;
    public static final int STACK_DAMAGE_BROKEN = 3;
    /** {@code WorldRead.dimension_sun_angle} (server-only, read-only, zero-load; {@code 4 B} -> {@code 8 B} optional f32 deg). */
    public static final int SYNC_OP_DIMENSION_SUN_ANGLE = 980;
    /** Request byte size for {@link #SYNC_OP_DIMENSION_SUN_ANGLE}. */
    public static final int DIMENSION_SUN_ANGLE_REQ_BYTES = 4;
    /** Response byte size for {@link #SYNC_OP_DIMENSION_SUN_ANGLE}. */
    public static final int DIMENSION_SUN_ANGLE_RESP_BYTES = 8;
    /** {@code WorldWrite.player_toss} (server-only, mutating; {@code 20 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_PLAYER_TOSS = 981;
    /** {@code WorldWrite.posed_space_upsert} (server-only, mutating; {@code 116 B} -> {@code 4 B} space_id). */
    public static final int SYNC_OP_POSED_SPACE_UPSERT = 992;
    /** {@code WorldWrite.posed_space_update_pose} (server-only, mutating; {@code 56 B} -> {@code 1 B} ok). */
    public static final int SYNC_OP_POSED_SPACE_UPDATE_POSE = 993;
    /** {@code WorldWrite.posed_space_free} (server-only, mutating; {@code 8 B} -> {@code 1 B} ok). */
    public static final int SYNC_OP_POSED_SPACE_FREE = 994;
    /** {@code WorldWrite.player_act_block_proxied} (server-only, mutating; {@code 52 B} -> {@code 8 B} submit). */
    public static final int SYNC_OP_PLAYER_ACT_BLOCK_PROXIED = 995;
    /** {@code WorldWrite.player_act_block_proxied_take} (server-only, mutating; {@code 8 B} -> {@code 20 B} result). */
    public static final int SYNC_OP_PLAYER_ACT_BLOCK_PROXIED_TAKE = 996;
    /** {@code WorldWrite.relocate_blocks_later} (server-only, mutating; {@code 8 B + count * 48 B} -> {@code 8 B} batch_id). */
    public static final int SYNC_OP_RELOCATE_BLOCKS_LATER = 997;
    /** {@code WorldWrite.set_block_data} (server-only, mutating; {@code 32 B + data_len} -> {@code 1 B} ok). */
    public static final int SYNC_OP_SET_BLOCK_DATA = 998;
    /** {@code WorldRead.block_data} (common, read-only; {@code 32 B} -> {@code 8 B + copied} status/bytes). */
    public static final int SYNC_OP_BLOCK_DATA_GET = 999;
    /** {@code WorldRead.block_data_rev} (common, read-only; {@code 28 B} -> {@code 8 B} rev). */
    public static final int SYNC_OP_BLOCK_DATA_REV = 1000;

    /** Fixed wire byte size of one {@code BlockRelocateEntry} ({@code 48 B}). */
    public static final int BLOCK_RELOCATE_ENTRY_BYTES = 48;
    /** Host-call header byte size for {@link #SYNC_OP_RELOCATE_BLOCKS_LATER} ({@code owner_slot:u32 + count:u32}). */
    public static final int BLOCK_RELOCATE_HC_HDR_BYTES = 8;
    /** Maximum {@code BlockRelocateEntry} records in one relocation batch ({@code 16_384}). */
    public static final int BLOCK_RELOCATE_MAX_ENTRIES = 16_384;
    /** Maximum pending deferred relocation batches queued globally ({@code 64}). */
    public static final int BLOCK_RELOCATE_MAX_PENDING = 64;
    /** Maximum pending deferred relocation batches queued per owning mod slot ({@code 16}). */
    public static final int BLOCK_RELOCATE_MAX_PENDING_PER_SLOT = 16;
    /** Maximum deferred relocation batches drained per post-dispatch pass ({@code 16}). */
    public static final int BLOCK_RELOCATE_MAX_PER_DRAIN = 16;
    /** Maximum absolute horizontal block coordinate for block relocation and block data ({@code 30_000_000}). */
    public static final int BLOCK_RELOCATE_MAX_XZ = 30_000_000;
    /** Maximum absolute vertical block coordinate for block relocation and block data ({@code 20_000_000}). */
    public static final int BLOCK_RELOCATE_MAX_Y = 20_000_000;
    /** Bitmask of all valid {@code RELOC_FLAG_*} bits ({@code 0x0F}). */
    public static final int RELOC_FLAGS_MASK = 0x0F;

    /** Maximum byte length of one engine-managed per-block data blob ({@code 64 KiB}). */
    public static final int BLOCK_DATA_MAX_BYTES = 65_536;
    /** Maximum total live per-block data bytes retained for one owning mod ({@code 64 MiB}). */
    public static final long BLOCK_DATA_MAX_PER_MOD_BYTES = 67_108_864L;
    /** Maximum total live per-block data bytes retained globally on the server ({@code 256 MiB}). */
    public static final long BLOCK_DATA_MAX_TOTAL_BYTES = 268_435_456L;
    /** Maximum total live per-block data entries retained globally on the server ({@code 1_000_000}). */
    public static final int BLOCK_DATA_MAX_TOTAL_ENTRIES = 1_000_000;
    /** Maximum total live per-block data bytes retained globally in the client mirror ({@code 64 MiB}). */
    public static final long BLOCK_DATA_MAX_CLIENT_TOTAL_BYTES = 67_108_864L;
    /** Maximum total live per-block data entries retained globally in the client mirror ({@code 262_144}). */
    public static final int BLOCK_DATA_MAX_CLIENT_TOTAL_ENTRIES = 262_144;
    /** Maximum engine-managed per-block data entries stored in one chunk across all mods ({@code 4096}). */
    public static final int BLOCK_DATA_MAX_ENTRIES_PER_CHUNK = 4096;
    /** Maximum engine-managed per-block data entries stored in one chunk by a single mod ({@code 2048}). */
    public static final int BLOCK_DATA_MAX_ENTRIES_PER_MOD_PER_CHUNK = 2048;
    /** Maximum synced block-data payload bytes sent per chunk watch or posed-space upsert ({@code 2 MiB}). */
    public static final int BLOCK_DATA_MAX_SYNC_BYTES_PER_CHUNK = 2 * 1024 * 1024;
    /** {@code WorldWrite.set_block_data} flag: sync updates and deletions to tracking clients. */
    public static final int BLOCK_DATA_FLAG_SYNC_CLIENT = 1 << 0;
    /** Bitmask of all valid {@code BLOCK_DATA_FLAG_*} bits. */
    public static final int BLOCK_DATA_FLAGS_MASK = BLOCK_DATA_FLAG_SYNC_CLIENT;
    /** Host-call header byte size for {@link #SYNC_OP_SET_BLOCK_DATA} ({@code 32 B} before payload). */
    public static final int BLOCK_DATA_SET_HC_HDR_BYTES = 32;
    /** Host-call request byte size for {@link #SYNC_OP_BLOCK_DATA_GET} ({@code 32 B}). */
    public static final int BLOCK_DATA_GET_HC_REQ_BYTES = 32;
    /** Host-call response header byte size for {@link #SYNC_OP_BLOCK_DATA_GET} ({@code 8 B} status before payload). */
    public static final int BLOCK_DATA_GET_RESP_HDR_BYTES = 8;
    /** Host-call request byte size for {@link #SYNC_OP_BLOCK_DATA_REV} ({@code 28 B}). */
    public static final int BLOCK_DATA_REV_HC_REQ_BYTES = 28;

    /** Returns {@code true} when {@code (x, y, z)} lies within valid block-relocate / block-data bounds. */
    public static boolean isValidBlockRelocateCoords(int x, int y, int z) {
        return x >= -BLOCK_RELOCATE_MAX_XZ && x <= BLOCK_RELOCATE_MAX_XZ
            && z >= -BLOCK_RELOCATE_MAX_XZ && z <= BLOCK_RELOCATE_MAX_XZ
            && y >= -BLOCK_RELOCATE_MAX_Y && y <= BLOCK_RELOCATE_MAX_Y;
    }

    /** Fixed wire byte size of {@code PosedSpaceDesc} ({@code 112 B}). */
    public static final int POSED_SPACE_DESC_BYTES = 112;
    /** Fixed wire byte size of {@code PosedSpacePose} ({@code 48 B}). */
    public static final int POSED_SPACE_POSE_BYTES = 48;
    /** Host-call request byte size for {@link #SYNC_OP_POSED_SPACE_UPSERT} ({@code owner_slot:u32 + 112 B}). */
    public static final int POSED_SPACE_UPSERT_HC_REQ_BYTES = 116;
    /** Host-call response byte size for {@link #SYNC_OP_POSED_SPACE_UPSERT} ({@code space_id:u32}). */
    public static final int POSED_SPACE_UPSERT_RESP_BYTES = 4;
    /** Host-call request byte size for {@link #SYNC_OP_POSED_SPACE_UPDATE_POSE} ({@code owner_slot:u32 + space_id:u32 + 48 B}). */
    public static final int POSED_SPACE_UPDATE_HC_REQ_BYTES = 56;
    /** Host-call request byte size for {@link #SYNC_OP_POSED_SPACE_FREE} ({@code owner_slot:u32 + space_id:u32}). */
    public static final int POSED_SPACE_FREE_HC_REQ_BYTES = 8;
    /** Host-call response byte size for {@link #SYNC_OP_POSED_SPACE_UPDATE_POSE} and {@link #SYNC_OP_POSED_SPACE_FREE}. */
    public static final int POSED_SPACE_BOOL_RESP_BYTES = 1;
    /** Maximum active posed spaces per source dimension ({@code 256}). */
    public static final int POSED_SPACE_MAX_PER_DIM = 256;
    /** Maximum active posed spaces per owning mod slot ({@code 128}). */
    public static final int POSED_SPACE_MAX_PER_SLOT = 128;
    /** Maximum active posed spaces across all dimensions ({@code 1024}). */
    public static final int POSED_SPACE_MAX_TOTAL = 1024;
    /** Maximum inclusive block span along any single axis ({@code 4096}). */
    public static final int POSED_SPACE_MAX_SPAN = 4096;
    /** Minimum uniform scale accepted by a posed space ({@code 0.05}). */
    public static final float POSED_SPACE_MIN_SCALE = 0.05f;
    /** Maximum uniform scale accepted by a posed space ({@code 256.0}). */
    public static final float POSED_SPACE_MAX_SCALE = 256.0f;
    /** Maximum allowed {@code |lenSq(rot) - 1.0|} for a posed space unit quaternion ({@code 0.01}). */
    public static final double POSED_SPACE_QUAT_EPS = 0.01d;
    /** Maximum absolute horizontal block/origin coordinate accepted by a posed space ({@code 30_000_000}). */
    public static final int POSED_SPACE_MAX_XZ = 30_000_000;
    /** Maximum absolute vertical block/origin coordinate accepted by a posed space ({@code 20_000_000}). */
    public static final int POSED_SPACE_MAX_Y = 20_000_000;
    /** {@code PosedSpaceDesc.flags} bit 0: open-menu reach aliasing. */
    public static final int POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH = 1 << 0;
    /** {@code PosedSpaceDesc.flags} bit 1: allow non-owning mod slots to submit proxied actions. */
    public static final int POSED_SPACE_FLAG_ALLOW_EXTERNAL_PROXIED_ACTS = 1 << 1;
    /** {@code PosedSpaceDesc.flags} bit 2: opt into posed raycast, client_clip, and crosshair queries. */
    public static final int POSED_SPACE_FLAG_RAYCAST = 1 << 2;
    /** {@code PosedSpaceDesc.flags} bit 3: opt into posed heightmap queries. */
    public static final int POSED_SPACE_FLAG_HEIGHTMAP = 1 << 3;
    /** {@code PosedSpaceDesc.flags} bit 4: opt into 6-DOF spatial sound and particle relay. */
    public static final int POSED_SPACE_FLAG_AUDIO_PARTICLES = 1 << 4;
    /** {@code PosedSpaceDesc.flags} bit 5: opt into virtual chunk-tracking relay for Net.send_tracking. */
    public static final int POSED_SPACE_FLAG_VIRTUAL_TRACK = 1 << 5;
    /** {@code PosedSpaceDesc.flags} bit 6: opt this posed space into posed {@code WorldRenderInstanced} render passes. */
    public static final int POSED_SPACE_FLAG_WRI_PASS = 1 << 6;
    /** Bitmask of all defined {@code POSED_SPACE_FLAG_*} bits ({@code 0x7F}; reserved bits rejected). */
    public static final int POSED_SPACE_FLAGS_MASK =
        POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH
            | POSED_SPACE_FLAG_ALLOW_EXTERNAL_PROXIED_ACTS
            | POSED_SPACE_FLAG_RAYCAST
            | POSED_SPACE_FLAG_HEIGHTMAP
            | POSED_SPACE_FLAG_AUDIO_PARTICLES
            | POSED_SPACE_FLAG_VIRTUAL_TRACK
            | POSED_SPACE_FLAG_WRI_PASS;

    /** Fixed wire byte size of {@code ProxiedBlockActReq} ({@code 48 B}). */
    public static final int PROXIED_ACT_REQ_BYTES = 48;
    /** Host-call request byte size for {@link #SYNC_OP_PLAYER_ACT_BLOCK_PROXIED} ({@code owner_slot:u32 + 48 B}). */
    public static final int PROXIED_ACT_HC_REQ_BYTES = 52;
    /** Response byte size for {@link #SYNC_OP_PLAYER_ACT_BLOCK_PROXIED} ({@code ticket:u32, status:u8, pad[3]}). */
    public static final int PROXIED_ACT_SUBMIT_BYTES = 8;
    /** Host-call request byte size for {@link #SYNC_OP_PLAYER_ACT_BLOCK_PROXIED_TAKE} ({@code owner_slot:u32 + ticket:u32}). */
    public static final int PROXIED_ACT_TAKE_HC_REQ_BYTES = 8;
    /** Response byte size for {@link #SYNC_OP_PLAYER_ACT_BLOCK_PROXIED_TAKE} ({@code 20 B}). */
    public static final int PROXIED_ACT_RESULT_BYTES = 20;
    /** Exact byte size of the reusable {@code ProxiedActorScope} off-heap mailbox ({@code 32 B}). */
    public static final int PROXIED_ACTOR_MAILBOX_BYTES = 32;
    public static final int PROXIED_ACT_USE_BLOCK = 1;
    public static final int PROXIED_ACT_PLACE_BLOCK = 2;
    public static final int PROXIED_ACT_BREAK_BLOCK = 3;
    public static final int PROXIED_ACT_ATTACK_BLOCK = 4;
    public static final int PROXIED_FLAG_SNEAKING = 1 << 0;
    public static final int PROXIED_FLAG_USE_LIVE_SNEAK = 1 << 1;
    public static final int PROXIED_FLAG_OFFHAND = 1 << 2;
    public static final int PROXIED_FLAG_INSIDE = 1 << 3;
    public static final int PROXIED_FLAG_SKIP_ITEM_USE = 1 << 4;
    public static final int PROXIED_FLAG_SUPPRESS_DROPS = 1 << 5;
    public static final int PROXIED_FLAGS_MASK = 0x3F;
    public static final int PROXIED_SLOT_HAND = 0xFFFF;
    public static final int PROXIED_STATUS_PENDING = 0;
    public static final int PROXIED_STATUS_CONSUMED = 1;
    public static final int PROXIED_STATUS_PASS = 2;
    public static final int PROXIED_STATUS_CANCELLED = 3;
    public static final int PROXIED_STATUS_DENIED = 4;
    public static final int PROXIED_STATUS_QUEUE_FULL = 5;
    public static final int PROXIED_STATUS_INVALID = 6;
    public static final int PROXIED_ACT_MAX_PENDING = 64;
    public static final int PROXIED_ACT_MAX_PENDING_PER_SLOT = 16;
    public static final int PROXIED_ACT_MAX_PER_DRAIN = 16;
    public static final int PROXIED_ACT_MAX_DEPTH = 4;
    public static final int PROXIED_ACT_MAX_COMPLETED = 256;
    public static final int PROXIED_ACT_MAX_COMPLETED_PER_SLOT = 64;
    public static final int PROXIED_ACT_RESULT_TTL_TICKS = 40;
    public static final double PROXIED_REACH_SLOP = 1.5d;

    /** Returns {@code true} when {@code (qx, qy, qz, qw)} is finite and within {@link #POSED_SPACE_QUAT_EPS} of unit length. */
    public static boolean isValidPosedSpaceQuat(float qx, float qy, float qz, float qw) {
        if (!Float.isFinite(qx) || !Float.isFinite(qy) || !Float.isFinite(qz) || !Float.isFinite(qw)) {
            return false;
        }
        double lenSq = (double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw;
        return Math.abs(lenSq - 1.0d) <= POSED_SPACE_QUAT_EPS;
    }

    /** Returns {@code true} when {@code (ox, oy, oz, qx, qy, qz, qw, scale)} satisfies posed-space pose bounds. */
    public static boolean isValidPosedSpacePose(
        double ox, double oy, double oz,
        float qx, float qy, float qz, float qw,
        float scale
    ) {
        return Double.isFinite(ox) && Math.abs(ox) <= POSED_SPACE_MAX_XZ
            && Double.isFinite(oy) && Math.abs(oy) <= POSED_SPACE_MAX_Y
            && Double.isFinite(oz) && Math.abs(oz) <= POSED_SPACE_MAX_XZ
            && Float.isFinite(scale) && scale >= POSED_SPACE_MIN_SCALE && scale <= POSED_SPACE_MAX_SCALE
            && isValidPosedSpaceQuat(qx, qy, qz, qw);
    }

    /** Returns {@code true} when {@code itemSlot} is {@link #PROXIED_SLOT_HAND}, {@code 0..=35}, or {@code 40}. */
    public static boolean isValidProxiedItemSlot(int itemSlot) {
        return itemSlot == PROXIED_SLOT_HAND || (itemSlot >= 0 && itemSlot <= 35) || itemSlot == 40;
    }
    /** Exact request byte size for {@link #SYNC_OP_PLAYER_TOSS} ({@code player_id:u32, count:u32, item_hash:u64, meta_id:u32}). */
    public static final int PLAYER_TOSS_REQ_BYTES = 20;
    /** Exact response byte size for {@link #SYNC_OP_PLAYER_TOSS} ({@code ok:u8}). */
    public static final int PLAYER_TOSS_RESP_BYTES = 1;
    /** Hard upper bound on a single {@link #SYNC_OP_PLAYER_TOSS} stack count ({@code 99}). */
    public static final int PLAYER_TOSS_MAX_COUNT = HostCallCodec.PLAYER_INV_MAX_STACK_SIZE;
    /** Vanilla pickup delay in ticks applied by {@code LivingEntity.createItemStackToDrop}. */
    public static final int PLAYER_TOSS_PICKUP_DELAY = 40;
    /**
     * Synchronous virtual-screen return-carried lifecycle upcall for {@code WorldWrite.open_screen_ex}
     * (server-only, mutating; {@code 16 B} -> {@code 1 B} bool).
     */
    public static final int SYNC_OP_SCREEN_RETURN_CARRIED = 982;
    /** Exact request byte size for {@link #SYNC_OP_SCREEN_RETURN_CARRIED} ({@code action:u32, player_id:u32, owner_mod_hash:u64}). */
    public static final int SCREEN_RETURN_CARRIED_REQ_BYTES = 16;
    /** Exact response byte size for {@link #SYNC_OP_SCREEN_RETURN_CARRIED} ({@code ok:u8}). */
    public static final int SCREEN_RETURN_CARRIED_RESP_BYTES = 1;
    /** {@link #SYNC_OP_SCREEN_RETURN_CARRIED} action: settle and disarm one player's opted-in screen (filtered by {@code owner_mod_hash} when non-zero). */
    public static final int SCREEN_RC_ACTION_SETTLE_PLAYER = 0;
    /** {@link #SYNC_OP_SCREEN_RETURN_CARRIED} action: settle any prior opted-in screen and arm a local (integrated-server host) session. */
    public static final int SCREEN_RC_ACTION_ARM_LOCAL = 1;
    /** {@link #SYNC_OP_SCREEN_RETURN_CARRIED} action: settle any prior opted-in screen and pre-arm a remote/LAN session for FIFO {@code SUB_SCREEN}. */
    public static final int SCREEN_RC_ACTION_ARM_REMOTE = 2;
    /** {@link #SYNC_OP_SCREEN_RETURN_CARRIED} action: settle and disarm all opted-in screens (filtered by {@code owner_mod_hash} when non-zero). */
    public static final int SCREEN_RC_ACTION_SETTLE_ALL = 3;
    /** {@link #SYNC_OP_SCREEN_RETURN_CARRIED} action: abort a pre-armed remote session whose {@code SUB_SCREEN} push failed. */
    public static final int SCREEN_RC_ACTION_ABORT_REMOTE = 4;
    /** {@code WorldWrite.open_screen_ex} flag bit 0: return or drop the carried {@code inventoryMenu} stack once on close. */
    public static final int SERVER_SCREEN_FLAG_RETURN_CARRIED = 1;
    /** Bitmask of all valid {@code WorldWrite.open_screen_ex} flag bits. */
    public static final int SERVER_SCREEN_FLAG_MASK = SERVER_SCREEN_FLAG_RETURN_CARRIED;
    /** {@code WorldRead.block_pick_item} (common, read-only, zero-load; {@code 16 B} -> {@code 16 B} optional {@code (item_hash, meta_id)}). */
    public static final int SYNC_OP_BLOCK_PICK_ITEM = 983;
    /** Exact request byte size for {@link #SYNC_OP_BLOCK_PICK_ITEM} ({@code dim:i32, x:i32, y:i32, z:i32}). */
    public static final int BLOCK_PICK_ITEM_REQ_BYTES = 16;
    /** Exact response byte size for {@link #SYNC_OP_BLOCK_PICK_ITEM} ({@code present:u8, pad:[u8;3], meta_id:u32, item_hash:u64}). */
    public static final int BLOCK_PICK_ITEM_RESP_BYTES = 16;
    /** {@code WorldWrite.region_clone} (server-only, mutating; {@code 52 B} -> {@code 12 B} {@code status:i32, blocks:u32, entities:u32}). */
    public static final int SYNC_OP_REGION_CLONE = 984;
    /** {@code WorldWrite.region_fill} (server-only, mutating; {@code 40 B} -> {@code 8 B} changed blocks or {@code REGION_ERR_*}). */
    public static final int SYNC_OP_REGION_FILL = 985;
    /** {@code WorldRead.region_diff} (server-only, read-only, zero-load; {@code 56 B} -> {@code 8 B} index). */
    public static final int SYNC_OP_REGION_DIFF = 986;
    /** {@code WorldRead.region_first_block} (server-only, read-only, zero-load; {@code 32 B} -> {@code 8 B} index). */
    public static final int SYNC_OP_REGION_FIRST_BLOCK = 987;
    /** {@code WorldWrite.tick_hold} (server-only, mutating; {@code 8 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_TICK_HOLD = 988;
    /** {@code WorldWrite.world_save} (server-only, mutating; {@code 0 B} -> {@code 8 B} ticket, 0 when refused). */
    public static final int SYNC_OP_WORLD_SAVE = 989;
    /** {@code WorldRead.world_save_state} (server-only, read-only; {@code 0 B} -> {@code 24 B} {@code writing:u64, done:u64, ok:u64}). */
    public static final int SYNC_OP_WORLD_SAVE_STATE = 990;
    /** {@code WorldRead.region_loaded} (server-only, read-only, zero-load; {@code 32 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_REGION_LOADED = 991;
    /** Maximum blocks of one region call (mirrors {@code marrow.REGION_MAX_BLOCKS}). */
    public static final int REGION_MAX_BLOCKS = 262_144;
    /** State ID that matches no block state (mirrors {@code marrow.REGION_ANY_STATE}). */
    public static final int REGION_ANY_STATE = -1;
    /** {@link #SYNC_OP_REGION_CLONE} flag bit 0: also copy entities. */
    public static final int REGION_ENTITIES = 1;
    /** {@link #SYNC_OP_REGION_CLONE} / {@link #SYNC_OP_REGION_DIFF} flag bit 1: leave out the air of the source. */
    public static final int REGION_SKIP_AIR = 2;
    /** {@link #SYNC_OP_REGION_CLONE} / {@link #SYNC_OP_REGION_FILL} flag bit 2: permit operator-only content (the runtime refuses it without {@code .Host}). */
    public static final int REGION_ALLOW_OPERATOR = 4;
    /** Bitmask of all valid {@link #SYNC_OP_REGION_CLONE} flag bits. */
    public static final int REGION_CLONE_FLAGS_MASK = REGION_ENTITIES | REGION_SKIP_AIR | REGION_ALLOW_OPERATOR;
    /** Bitmask of all valid {@link #SYNC_OP_REGION_FILL} flag bits. */
    public static final int REGION_FILL_FLAGS_MASK = REGION_ALLOW_OPERATOR;
    /** Most entities that one {@link #SYNC_OP_REGION_CLONE} copies, riders included (mirrors {@code marrow.REGION_MAX_ENTITIES}). */
    public static final int REGION_MAX_ENTITIES = 4_096;
    /** Most bytes of entity NBT that one {@link #SYNC_OP_REGION_CLONE} copies. */
    public static final int REGION_MAX_ENTITY_BYTES = 16 * 1024 * 1024;
    /** Region status: done. */
    public static final int REGION_OK = 0;
    /** Region read result: no difference, or no block found. No {@code REGION_ERR_*} code has this number. */
    public static final long REGION_NONE = -1L;
    /** Region status: the dimension or a chunk is not loaded. */
    public static final int REGION_ERR_NOT_LOADED = -2;
    /** Region status: an argument is not valid, or the box leaves the build height. */
    public static final int REGION_ERR_BAD_ARG = -3;
    /** Region status: no running server on this thread, or the game failed. */
    public static final int REGION_ERR_UNAVAILABLE = -4;
    /** Region status: source and destination overlap. */
    public static final int REGION_ERR_OVERLAP = -5;
    /** Region status: one of the boxes holds operator-only content. */
    public static final int REGION_ERR_OPERATOR = -6;
    /** Region status: an entity could not be copied. */
    public static final int REGION_ERR_ENTITY = -7;
    /** Region status: more entities than {@link #REGION_MAX_ENTITIES} or {@link #REGION_MAX_ENTITY_BYTES}. */
    public static final int REGION_ERR_ENTITY_LIMIT = -8;
    /** Region read result: {@link #REGION_ERR_NOT_LOADED}. */
    public static final long REGION_UNLOADED = REGION_ERR_NOT_LOADED;
    /** Region read result: {@link #REGION_ERR_BAD_ARG}. */
    public static final long REGION_BAD_ARG = REGION_ERR_BAD_ARG;
    /** Region read result: {@link #REGION_ERR_UNAVAILABLE}. */
    public static final long REGION_UNAVAILABLE = REGION_ERR_UNAVAILABLE;
    /** Exact request byte size for {@link #SYNC_OP_REGION_CLONE} (box 28 B, {@code dst_dim:i32, dx:i32, dy:i32, dz:i32, rotation:u32, flags:u32}). */
    public static final int REGION_CLONE_REQ_BYTES = 52;
    /** Exact response byte size for {@link #SYNC_OP_REGION_CLONE}. */
    public static final int REGION_CLONE_RESP_BYTES = 12;
    /** Exact request byte size for {@link #SYNC_OP_REGION_FILL} (box 28 B, {@code state_id:u32, only_state:u32, flags:u32}). */
    public static final int REGION_FILL_REQ_BYTES = 40;
    /** Exact request byte size for {@link #SYNC_OP_REGION_DIFF} (as {@link #SYNC_OP_REGION_CLONE}, then {@code ignore_state:u32}). */
    public static final int REGION_DIFF_REQ_BYTES = 56;
    /** Exact request byte size for {@link #SYNC_OP_REGION_FIRST_BLOCK} (box 28 B, {@code ignore_state:u32}). */
    public static final int REGION_FIRST_BLOCK_REQ_BYTES = 32;
    /** Exact request byte size for {@link #SYNC_OP_REGION_LOADED} (box 28 B, {@code entities:u32} 0 or 1). */
    public static final int REGION_LOADED_REQ_BYTES = 32;
    /** Exact request byte size for {@link #SYNC_OP_TICK_HOLD} ({@code mod_slot:u32, ticks:u32}). */
    public static final int TICK_HOLD_REQ_BYTES = 8;
    /** Longest {@code WorldWrite.tick_hold} lease in server ticks. A lease also ends after the same time by the clock, at 50 ms a tick. */
    public static final int TICK_HOLD_MAX_TICKS = 1200;
    /** Exact response byte size for {@link #SYNC_OP_WORLD_SAVE_STATE}. */
    public static final int WORLD_SAVE_STATE_RESP_BYTES = 24;
    /** Most saves that {@code WorldWrite.world_save} starts in any {@link #WORLD_SAVE_WINDOW_TICKS}, for all mods together. */
    public static final int WORLD_SAVE_MAX_PER_WINDOW = 4;
    /** Server ticks in which at most {@link #WORLD_SAVE_MAX_PER_WINDOW} saves start. */
    public static final int WORLD_SAVE_WINDOW_TICKS = 80;
    /** Request byte size for {@link #SYNC_OP_WORLD_BACKUP_START} ({@code keep:u32, label_len:u32, label:[u8;32]}). */
    public static final int WORLD_BACKUP_START_REQ_BYTES = 40;
    /** Response byte size for {@link #SYNC_OP_WORLD_BACKUP_STATUS}. */
    public static final int WORLD_BACKUP_STATUS_RESP_BYTES = 48;
    /** Maximum byte length of a backup label ({@code [a-z0-9_-]{1,32}}). */
    public static final int WORLD_BACKUP_LABEL_MAX_BYTES = 32;
    /** Maximum {@code keep} retention count ({@code 1..=64}). */
    public static final int WORLD_BACKUP_MAX_KEEP = 64;
    /** Maximum total Marrow-owned backup zips per world across all labels. */
    public static final int WORLD_BACKUP_MAX_PER_WORLD = 64;
    public static final int BACKUP_STATE_IDLE = 0;
    public static final int BACKUP_STATE_QUEUED = 1;
    public static final int BACKUP_STATE_RUNNING = 2;
    public static final int BACKUP_STATE_OK = 3;
    public static final int BACKUP_STATE_FAILED = 4;
    public static final int BACKUP_STATE_CANCELLED = 5;
    public static final int BACKUP_ERR_NONE = 0;
    public static final int BACKUP_ERR_IO = 1;
    public static final int BACKUP_ERR_NO_SPACE = 2;
    public static final int BACKUP_ERR_TIMEOUT = 3;
    public static final int BACKUP_ERR_UNSAFE_PATH = 4;
    public static final int BACKUP_ERR_SAVE_FAILED = 5;
    public static final int BACKUP_ERR_CANCELLED = 6;
    public static final int BACKUP_ERR_CAP_REACHED = 7;
    /** Request byte size for {@link #SYNC_OP_DISPENSE_ITEM}. */
    public static final int DISPENSE_ITEM_REQ_BYTES = 40;
    /** Response byte size for {@link #SYNC_OP_DISPENSE_ITEM}. */
    public static final int DISPENSE_ITEM_RESP_BYTES = 20;
    /** Maximum stack count accepted by {@link #SYNC_OP_DISPENSE_ITEM}. */
    public static final int DISPENSE_ITEM_MAX_COUNT = 99;

    /**
     * Returns the worst-case number of {@code ItemEntity} spawns produced by vanilla
     * {@code Containers.dropItemStack} (which splits {@code 10..=30} items per entity) when
     * dropping {@code amount} items with {@code maxStack}, or {@code -1} if invalid or exceeding
     * {@link #DROP_CONTAINER_MAX_ENTITIES}.
     */
    public static int dropContainerWorstCaseEntities(long amount, int maxStack) {
        if (amount <= 0L || maxStack <= 0) return -1;
        long fullStacks = amount / maxStack;
        long rem = amount % maxStack;
        long perFull = (maxStack + 9L) / 10L;
        if (fullStacks > DROP_CONTAINER_MAX_ENTITIES / perFull) return -1;
        long total = fullStacks * perFull + (rem > 0L ? (rem + 9L) / 10L : 0L);
        return total > DROP_CONTAINER_MAX_ENTITIES ? -1 : (int) total;
    }
    /** Exact request byte size for {@link #SYNC_OP_PLAYER_MOVEMENT_SAMPLE}. */
    public static final int PLAYER_MOVEMENT_SAMPLE_REQ_BYTES = 4;
    /** Exact present response byte size for {@link #SYNC_OP_PLAYER_MOVEMENT_SAMPLE}. */
    public static final int PLAYER_MOVEMENT_SAMPLE_RESP_BYTES = 48;
    /** Server-only, read-only {@code WorldRead.player_tracks_chunk}: {@code player_id:u32@0, dim:i32@4, cx:i32@8, cz:i32@12 -> tracks:u8@0}. */
    public static final int SYNC_OP_PLAYER_TRACKS_CHUNK = 958;
    /** Exact request byte size for {@link #SYNC_OP_PLAYER_TRACKS_CHUNK}. */
    public static final int PLAYER_TRACKS_CHUNK_REQ_BYTES = 16;
    /** Exact response byte size for {@link #SYNC_OP_PLAYER_TRACKS_CHUNK}. */
    public static final int PLAYER_TRACKS_CHUNK_RESP_BYTES = 1;
    /** Common, read-only {@code WorldRead.raycast_block_colliders}: {@code caller_slot:u32@0, pad:u32=0@4, dim:i32@8, flags:u32@12, origin:f64[3]@16, dir:f64[3]@40, max_dist:f64@64 -> 1 B (0) or 88 B hit}. */
    public static final int SYNC_OP_RAYCAST_BLOCK_COLLIDERS = 959;
    /** Exact host-sync request byte size for {@link #SYNC_OP_RAYCAST_BLOCK_COLLIDERS}. */
    public static final int BLOCK_COLLIDER_RAY_REQ_BYTES = 72;
    /** Exact present response byte size for {@link #SYNC_OP_RAYCAST_BLOCK_COLLIDERS}. */
    public static final int BLOCK_COLLIDER_RAY_RESP_BYTES = 88;
    /** Maximum ray distance in blocks for {@link #SYNC_OP_RAYCAST_BLOCK_COLLIDERS}. */
    public static final double BLOCK_COLLIDER_RAYCAST_MAX_DIST = 256.0;
    /** Request flag: restrict {@link #SYNC_OP_RAYCAST_BLOCK_COLLIDERS} to the calling mod slot. */
    public static final int BLOCK_COLLIDER_RAY_OWN_SLOT_ONLY = 1 << 0;
    /** Mask of all valid {@link #SYNC_OP_RAYCAST_BLOCK_COLLIDERS} request flags. */
    public static final int BLOCK_COLLIDER_RAY_FLAGS_MASK = BLOCK_COLLIDER_RAY_OWN_SLOT_ONLY;
    /** Response hit flag: ray origin started strictly inside the hit collision box. */
    public static final int BLOCK_COLLIDER_HIT_INSIDE = 1 << 0;
    /** Mask of all valid {@code BlockColliderHit.flags} bits. */
    public static final int BLOCK_COLLIDER_HIT_FLAGS_MASK = BLOCK_COLLIDER_HIT_INSIDE;
    /** Server-only, read-only {@code WorldRead.block_collider_compressions}: {@code after_seq:u64@0, max_count:u32@8, pad:u32=0@12 -> copied:u32@0, records[copied*48]@4}. */
    public static final int SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS = 960;
    /** Exact request byte size for {@link #SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS}. */
    public static final int BLOCK_COLLIDER_COMPRESSIONS_REQ_BYTES = 16;
    /** Fixed byte size of one {@code BlockColliderCompression} wire record. */
    public static final int BLOCK_COLLIDER_COMPRESSION_BYTES = 48;
    /** Maximum records returned in one {@link #SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS} call. */
    public static final int BLOCK_COLLIDER_COMPRESSION_MAX_BATCH = 64;
    /** Bounded ring capacity for server-side compression events. */
    public static final int BLOCK_COLLIDER_COMPRESSION_RING_CAP = 256;
    /** Maximum compression events recorded per server tick. */
    public static final int BLOCK_COLLIDER_COMPRESSION_MAX_PER_TICK = 128;

    /** Server-only, read-only {@code WorldRead.command_arg_entities}: {@code name_len:u16@0, pad:u16=0@2, utf8[name_len]@4 -> total:i64@0, copied:u32@8, ids:u64[copied]@12}. */
    public static final int SYNC_OP_COMMAND_ARG_ENTITIES = 944;
    /** Fixed request header byte size for {@link #SYNC_OP_COMMAND_ARG_ENTITIES}. */
    public static final int COMMAND_ARG_ENTITIES_REQ_HDR_BYTES = 4;
    /** Fixed response header byte size for {@link #SYNC_OP_COMMAND_ARG_ENTITIES}. */
    public static final int COMMAND_ARG_ENTITIES_RESP_HDR_BYTES = 12;
    /** Maximum UTF-8 byte length of an argument name in {@link #SYNC_OP_COMMAND_ARG_ENTITIES}. */
    public static final int COMMAND_ARG_NAME_MAX_BYTES = 64;
    /** Maximum entity IDs copied in a single {@link #SYNC_OP_COMMAND_ARG_ENTITIES} response ({@code 32 KiB} payload). */
    public static final int COMMAND_ARG_ENTITIES_MAX = 4096;
    /** Returns {@code true} when {@code name} is non-empty and free of NUL, C0, DEL, and C1 controls. */
    public static boolean isValidCommandArgName(String name) {
        if (name == null || name.isEmpty()) return false;
        for (int i = 0, n = name.length(); i < n; i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F || (c >= 0x80 && c <= 0x9F)) return false;
        }
        return true;
    }

    /**
     * Server-only, mutating {@code WorldWrite.block_set_pick_item(dim, x, y, z, item_hash, meta_id) -> bool}.
     * Request: {@code owner_slot:u32, dim:i32, x:i32, y:i32, z:i32, item_hash:u64, meta_id:u32} (32 B) -> 1 B bool.
     */
    public static final int SYNC_OP_BLOCK_SET_PICK_ITEM = 945;
    /** SDK vtable request byte size for {@code OP_WW_BLOCK_SET_PICK_ITEM}. */
    public static final int BLOCK_SET_PICK_ITEM_SDK_REQ_BYTES = 28;
    /** Host-call request byte size for {@link #SYNC_OP_BLOCK_SET_PICK_ITEM}. */
    public static final int BLOCK_SET_PICK_ITEM_HC_REQ_BYTES = 32;
    /** Maximum active per-position {@code block_set_pick_item} overrides per mod slot. */
    public static final int BLOCK_PICK_ITEM_MAX_PER_SLOT = 4_096;
    /** Maximum active per-position {@code block_set_pick_item} overrides across all mod slots. */
    public static final int BLOCK_PICK_ITEM_MAX_GLOBAL = 16_384;

    /** {@code WorldWrite.anvil_set_consume}: {@code left:i32@0, right:i32@4 -> ok:u8}. */
    public static final int SYNC_OP_ANVIL_SET_CONSUME = 946;
    /** Exact request byte size for {@link #SYNC_OP_ANVIL_SET_CONSUME}. */
    public static final int ANVIL_SET_CONSUME_REQ_BYTES = 8;
    /** Sentinel keeping vanilla/default consumption for a slot in {@link #SYNC_OP_ANVIL_SET_CONSUME}. */
    public static final int ANVIL_CONSUME_DEFAULT = -1;
    /** Maximum explicit per-slot consume count in {@link #SYNC_OP_ANVIL_SET_CONSUME}. */
    public static final int ANVIL_CONSUME_MAX = 99;
    /** Returns {@code true} when {@code left} and {@code right} are both in {@code -1..=99}. */
    public static boolean isValidAnvilConsume(int left, int right) {
        return left >= ANVIL_CONSUME_DEFAULT && left <= ANVIL_CONSUME_MAX
            && right >= ANVIL_CONSUME_DEFAULT && right <= ANVIL_CONSUME_MAX;
    }

    /** {@code WorldWrite.player_consume_stack}: {@code player_id:u32@0, item_hash:u64@4, meta_id:u32@12 -> ok:u8@0, remainder:StackHandle(24B)@1}. */
    public static final int SYNC_OP_PLAYER_CONSUME_STACK = 948;
    /** Exact request byte size for {@link #SYNC_OP_PLAYER_CONSUME_STACK}. */
    public static final int PLAYER_CONSUME_STACK_REQ_BYTES = 16;
    /** Exact response byte size for {@link #SYNC_OP_PLAYER_CONSUME_STACK} ({@code 1 + 24}). */
    public static final int PLAYER_CONSUME_STACK_RESP_BYTES = 25;
    /** Maximum {@link #SYNC_OP_PLAYER_CONSUME_STACK} executions per server tick. */
    public static final int PLAYER_CONSUME_STACK_MAX_PER_TICK = 64;
    /** Maximum queued deferred {@code EV_FLAG_ITEM_FINISH_USE} notifications from {@link #SYNC_OP_PLAYER_CONSUME_STACK}. */
    public static final int PLAYER_CONSUME_FINISH_QUEUE_MAX = 256;

    /** {@code WorldWrite.waypoint_set}: {@code owner_slot:u32@0, player_id:u32@4, key:u64@8, x:i32@16, y:i32@20, z:i32@24, color:u32@28, style_hash:u64@32 -> ok:u8}. */
    public static final int SYNC_OP_WAYPOINT_SET = 949;
    /** {@code WorldWrite.waypoint_remove}: {@code owner_slot:u32@0, player_id:u32@4, key:u64@8 -> ok:u8}. */
    public static final int SYNC_OP_WAYPOINT_REMOVE = 950;
    /** SDK vtable request byte size for {@code OP_WW_WAYPOINT_SET}. */
    public static final int WAYPOINT_SET_REQ_BYTES = 36;
    /** Host sync request byte size for {@link #SYNC_OP_WAYPOINT_SET} ({@code owner_slot:u32 + 36}). */
    public static final int WAYPOINT_SET_SYNC_BYTES = 40;
    /** SDK vtable request byte size for {@code OP_WW_WAYPOINT_REMOVE}. */
    public static final int WAYPOINT_REMOVE_REQ_BYTES = 12;
    /** Host sync request byte size for {@link #SYNC_OP_WAYPOINT_REMOVE} ({@code owner_slot:u32 + 12}). */
    public static final int WAYPOINT_REMOVE_SYNC_BYTES = 16;
    /** Sentinel color selecting vanilla's default waypoint color ({@code Optional.empty()}). */
    public static final int WAYPOINT_COLOR_DEFAULT = 0xFFFF_FFFF;
    /** Maximum absolute X/Z block coordinate for {@link #SYNC_OP_WAYPOINT_SET}. */
    public static final int WAYPOINT_MAX_XZ = 30_000_000;
    /** Maximum absolute Y block coordinate for {@link #SYNC_OP_WAYPOINT_SET}. */
    public static final int WAYPOINT_MAX_Y = 20_000_000;
    /** Maximum active locator-bar waypoints per {@code (owner_slot, player)}. */
    public static final int WAYPOINT_MAX_PER_MOD_PLAYER = 64;
    /** Maximum active locator-bar waypoints across all mods and players. */
    public static final int WAYPOINT_MAX_GLOBAL = 4096;
    /** Returns {@code true} when {@code (x, y, z)} and {@code color} are valid for {@link #SYNC_OP_WAYPOINT_SET}. */
    public static boolean isValidWaypointArgs(int x, int y, int z, int color) {
        boolean posOk = x >= -WAYPOINT_MAX_XZ && x <= WAYPOINT_MAX_XZ
            && z >= -WAYPOINT_MAX_XZ && z <= WAYPOINT_MAX_XZ
            && y >= -WAYPOINT_MAX_Y && y <= WAYPOINT_MAX_Y;
        boolean colOk = (color & 0xFF00_0000) == 0 || color == WAYPOINT_COLOR_DEFAULT;
        return posOk && colOk;
    }

    /** {@code WorldWrite.container_unpack_loot}: {@code dim:i32@0, x:i32@4, y:i32@8, z:i32@12, player_id:u32@16 -> ok:u8}. */
    public static final int SYNC_OP_CONTAINER_UNPACK_LOOT = 952;
    /** Exact request byte size for {@link #SYNC_OP_CONTAINER_UNPACK_LOOT}. */
    public static final int CONTAINER_UNPACK_LOOT_REQ_BYTES = 20;
    /** Maximum queued deferred {@link #SYNC_OP_CONTAINER_UNPACK_LOOT} requests awaiting post-dispatch drain. */
    public static final int CONTAINER_UNPACK_LOOT_MAX_PENDING = 256;

    private ServerPolicyCodec() {}

    /** Returns {@code true} when {@code op} falls in the {@code 900..1099} {@link ServerPolicyCodec} range. */
    public static boolean isServerPolicySyncOp(int op) {
        return op >= SERVER_POLICY_SYNC_OP_BASE && op <= SERVER_POLICY_SYNC_OP_END;
    }
}
