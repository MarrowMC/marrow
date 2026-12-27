package com.marrow.hostcore;

/**
 * Internal {@link HostCoreRuntime#CFG_HOST_SYNC_CALL} opcodes and wire bounds for server-side
 * runtime policy operations (reserved range {@code 900..999}, enforced by {@code SyncOpRegistryTest}).
 */
public final class ServerPolicyCodec {
    /** Inclusive start of the reserved {@code ServerPolicyCodec} sync-opcode block. */
    public static final int SERVER_POLICY_SYNC_OP_BASE = 900;
    /** Inclusive end of the reserved {@code ServerPolicyCodec} sync-opcode block. */
    public static final int SERVER_POLICY_SYNC_OP_END = 999;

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

    private ServerPolicyCodec() {}

    /** Returns {@code true} when {@code op} falls in the {@code 900..999} {@link ServerPolicyCodec} range. */
    public static boolean isServerPolicySyncOp(int op) {
        return op >= SERVER_POLICY_SYNC_OP_BASE && op <= SERVER_POLICY_SYNC_OP_END;
    }
}
