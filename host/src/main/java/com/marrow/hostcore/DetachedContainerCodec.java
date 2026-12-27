package com.marrow.hostcore;

/**
 * Internal {@link HostCoreRuntime#CFG_HOST_SYNC_CALL} opcodes and wire bounds for server-only
 * detached container menus and comparator signal queries (sub-range {@code 55..58} inside the
 * {@code 50..99} container block; see {@link HostCallCodec} and {@code SyncOpRegistryTest}).
 */
public final class DetachedContainerCodec {
    /** Inclusive start of the reserved {@link DetachedContainerCodec} sync-opcode sub-range. */
    public static final int DETACHED_SYNC_OP_BASE = 55;
    /** Inclusive end of the reserved {@link DetachedContainerCodec} sync-opcode sub-range. */
    public static final int DETACHED_SYNC_OP_END = 58;

    /** Synchronous host upcall opcode: {@code WorldWrite.detached_container_open} (chunked, mutating). */
    public static final int SYNC_OP_DETACHED_CONTAINER_OPEN = 55;
    /** Synchronous host upcall opcode: {@code WorldWrite.detached_container_poll} (chunked, mutating). */
    public static final int SYNC_OP_DETACHED_CONTAINER_POLL = 56;
    /** Synchronous host upcall opcode: {@code WorldWrite.detached_container_close} (mutating). */
    public static final int SYNC_OP_DETACHED_CONTAINER_CLOSE = 57;
    /** Synchronous host upcall opcode: {@code WorldWrite.container_signal_of} (chunked, read-only). */
    public static final int SYNC_OP_CONTAINER_SIGNAL_OF = 58;

    /** Maximum mod slot count (matches {@code runtime.MAX_MOD_SLOTS}). */
    public static final int MAX_MOD_SLOTS = 1024;
    /** Maximum active or pending-final-poll detached containers owned by one mod slot. */
    public static final int MAX_PER_SLOT = 256;
    /** Maximum active or pending-final-poll detached containers across all mod slots. */
    public static final int MAX_GLOBAL = 1024;

    /** Maximum interaction reach in blocks. */
    public static final double MAX_REACH = 8.0;
    /** Squared maximum interaction reach in blocks ({@code 64.0}). */
    public static final double MAX_REACH_SQ = MAX_REACH * MAX_REACH;
    /** Maximum absolute world coordinate accepted for a detached container position. */
    public static final double MAX_COORD = 30_000_000.0;

    /** Maximum uncompressed binary NBT payload size (matches {@link HostCallCodec#BE_NBT_MAX_BYTES}, 2 MiB). */
    public static final int MAX_NBT_BYTES = HostCallCodec.BE_NBT_MAX_BYTES;
    /** Maximum NBT nesting depth passed to {@code NbtAccounter}. */
    public static final int NBT_MAX_DEPTH = 64;
    /** Maximum NBT chunk transferred in one sync call (256 KiB, below {@code FfmNativeBackend.SYNC_MAX_BYTES}). */
    public static final int SYNC_CHUNK_MAX = 262_144;

    /**
     * Fixed request header byte size for {@link #SYNC_OP_DETACHED_CONTAINER_OPEN}:
     * {@code owner_slot:u32@0, player_id:u32@4, id:u64@8, dim:i32@16, state_id:u32@20,
     * x:f64@24, y:f64@32, z:f64@40, offset:u32@48, total:u32@52}.
     */
    public static final int OPEN_REQ_HDR_BYTES = 56;
    /** Response byte size for {@link #SYNC_OP_DETACHED_CONTAINER_OPEN} ({@code ok:u8@0}). */
    public static final int OPEN_RESP_BYTES = 1;

    /**
     * Request byte size for {@link #SYNC_OP_DETACHED_CONTAINER_POLL}:
     * {@code owner_slot:u32@0, dim:i32@4, id:u64@8, x:f64@16, y:f64@24, z:f64@32,
     * caller_cap:u32@40, offset:u32@44, gen:u64@48}.
     */
    public static final int POLL_REQ_BYTES = 56;
    /**
     * Fixed response header byte size for {@link #SYNC_OP_DETACHED_CONTAINER_POLL}:
     * {@code status:u8@0, open:u8@1, pad:u16@2, nbt_len:u32@4, gen:u64@8}.
     */
    public static final int POLL_RESP_HDR_BYTES = 16;

    /** {@link #SYNC_OP_DETACHED_CONTAINER_POLL} status: no entry exists (or call rejected). */
    public static final int POLL_STATUS_NONE = 0;
    /** {@link #SYNC_OP_DETACHED_CONTAINER_POLL} status: entry found; clean or chunk bytes attached. */
    public static final int POLL_STATUS_OK = 1;
    /** {@link #SYNC_OP_DETACHED_CONTAINER_POLL} status: caller buffer too small; nothing copied, dirty kept. */
    public static final int POLL_STATUS_TOO_SMALL = 2;
    /** {@link #SYNC_OP_DETACHED_CONTAINER_POLL} status: continuation snapshot changed; dirty kept. */
    public static final int POLL_STATUS_CHANGED = 3;

    /**
     * Request byte size for {@link #SYNC_OP_DETACHED_CONTAINER_CLOSE}:
     * {@code owner_slot:u32@0, pad:u32@4, id:u64@8}.
     */
    public static final int CLOSE_REQ_BYTES = 16;
    /** Response byte size for {@link #SYNC_OP_DETACHED_CONTAINER_CLOSE} ({@code existed:u8@0}). */
    public static final int CLOSE_RESP_BYTES = 1;

    /**
     * Fixed request header byte size for {@link #SYNC_OP_CONTAINER_SIGNAL_OF}:
     * {@code state_id:u32@0, offset:u32@4, total:u32@8}.
     */
    public static final int SIGNAL_REQ_HDR_BYTES = 12;
    /** Response byte size for {@link #SYNC_OP_CONTAINER_SIGNAL_OF} ({@code status:u8@0, signal:u8@1}). */
    public static final int SIGNAL_RESP_BYTES = 2;

    /** {@link #SYNC_OP_CONTAINER_SIGNAL_OF} status: unsupported block, invalid NBT, or unavailable. */
    public static final int SIGNAL_STATUS_NONE = 0;
    /** {@link #SYNC_OP_CONTAINER_SIGNAL_OF} status: valid signal in {@code 0..=15}. */
    public static final int SIGNAL_STATUS_SOME = 1;
    /** {@link #SYNC_OP_CONTAINER_SIGNAL_OF} status: intermediate chunk accepted; send next chunk. */
    public static final int SIGNAL_STATUS_CONTINUE = 2;

    private DetachedContainerCodec() {}

    /** Returns {@code true} when {@code op} falls in the {@code 55..58} detached-container sub-range. */
    public static boolean isDetachedContainerSyncOp(int op) {
        return op >= DETACHED_SYNC_OP_BASE && op <= DETACHED_SYNC_OP_END;
    }

    /** Returns {@code true} when {@code (x, y, z)} are all finite and within {@link #MAX_COORD}. */
    public static boolean isValidPos(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && Math.abs(x) <= MAX_COORD
            && Math.abs(y) <= MAX_COORD
            && Math.abs(z) <= MAX_COORD;
    }
}
