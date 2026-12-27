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

    /** SDK vtable request byte size for {@code OP_WW_PLAYER_SET_MOVEMENT_CHECK} ({@code player_id:u32, enabled:u8}). */
    public static final int PLAYER_MOVEMENT_CHECK_SDK_REQ_BYTES = 5;
    /** Fixed host-call header byte size for {@link #SYNC_OP_PLAYER_SET_MOVEMENT_CHECK} (before {@code mod_id_utf8}). */
    public static final int PLAYER_MOVEMENT_CHECK_HC_HDR_BYTES = 10;
    /** Maximum host-call request byte size for {@link #SYNC_OP_PLAYER_SET_MOVEMENT_CHECK}. */
    public static final int PLAYER_MOVEMENT_CHECK_HC_MAX_BYTES =
        PLAYER_MOVEMENT_CHECK_HC_HDR_BYTES + MAX_MOD_ID_BYTES;
    /** Response byte size for {@link #SYNC_OP_PLAYER_SET_MOVEMENT_CHECK}. */
    public static final int PLAYER_MOVEMENT_CHECK_RESP_BYTES = 1;

    private ServerPolicyCodec() {}

    /** Returns {@code true} when {@code op} falls in the {@code 900..999} {@link ServerPolicyCodec} range. */
    public static boolean isServerPolicySyncOp(int op) {
        return op >= SERVER_POLICY_SYNC_OP_BASE && op <= SERVER_POLICY_SYNC_OP_END;
    }
}
