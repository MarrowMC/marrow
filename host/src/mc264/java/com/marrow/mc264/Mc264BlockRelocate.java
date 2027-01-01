package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ServerPolicyCodec;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * Deferred batch block relocation queue ({@code WorldWrite.relocate_blocks_later},
 * {@link ServerPolicyCodec#SYNC_OP_RELOCATE_BLOCKS_LATER}) drained strictly outside native hook
 * dispatch.
 *
 * <p>This is a metadata/notification protocol (callers move actual blocks and block entities
 * separately, e.g. via {@code set_block_flags} with {@code SET_BLOCK_FLAG_RELOCATING} or
 * {@code region_clone}). On drain, each batch atomically:
 * <ol>
 *   <li>Pre-validates destination chunk capacities in {@link Mc264BlockData#SERVER} (no partial
 *       mutation or silent data loss on overflow);</li>
 *   <li>Re-keys active {@link Mc264PlayerOps} open-menu block positions so open screens survive
 *       relocation;</li>
 *   <li>Migrates {@link Mc264BlockData#SERVER} entries via collision-safe two-phase detach-all
 *       then reinsert-all (keeping rollback state in case native dispatch cannot enter);</li>
 *   <li>Dispatches {@link HostCoreRuntime#dispatchBlockRelocate}, which atomically re-keys native
 *       {@code PortBus} endpoints (rotating horizontal faces by {@code rot_y_steps}) and
 *       {@code RtOpenMenuTable} before invoking {@code on_block_relocate} on subscribed mods, then
 *       emits {@code BLOCK_DATA_FLAG_SYNC_CLIENT} deltas (or rolls back JVM state on native skip).</li>
 * </ol>
 *
 * <p>Pure queue validation and staging have zero Minecraft {@code <clinit>} dependencies.
 */
public final class Mc264BlockRelocate {
    /** One validated deferred relocation batch. */
    public static final class QueuedBatch {
        public final long batchId;
        public final int ownerSlot;
        public final int count;
        public final int rotYSteps;
        public final int flags;
        public final byte[] encodedEntries;
        public final List<Mc264BlockData.Move> moves;

        QueuedBatch(
            long batchId,
            int ownerSlot,
            int count,
            int rotYSteps,
            int flags,
            byte[] encodedEntries,
            List<Mc264BlockData.Move> moves
        ) {
            this.batchId = batchId;
            this.ownerSlot = ownerSlot;
            this.count = count;
            this.rotYSteps = rotYSteps;
            this.flags = flags;
            this.encodedEntries = encodedEntries;
            this.moves = moves;
        }
    }

    private record PosKey(int dim, int x, int y, int z) {}

    /** Pure bounded FIFO queue of validated deferred relocation batches. */
    public static final class DeferredRelocateQueue {
        private final ArrayDeque<QueuedBatch> pending = new ArrayDeque<>();
        private long nextBatchId = 1L;
        private boolean draining;

        public synchronized boolean isEmpty() {
            return pending.isEmpty();
        }

        public synchronized int pendingCount() {
            return pending.size();
        }

        public synchronized int pendingCountForSlot(int ownerSlot) {
            int n = 0;
            for (QueuedBatch b : pending) {
                if (b.ownerSlot == ownerSlot) {
                    n++;
                }
            }
            return n;
        }

        public synchronized boolean isDraining() {
            return draining;
        }

        public synchronized void setDraining(boolean draining) {
            this.draining = draining;
        }

        public synchronized void clear() {
            pending.clear();
            draining = false;
        }

        /**
         * Validates {@code encodedEntries[off..off + count*48)} (bounds, rotation, zero pad0,
         * flags, unique src and unique dst, and per-slot/global queue caps) and enqueues a batch,
         * returning a non-zero {@code batchId} or {@code 0L}.
         */
        public synchronized long enqueue(int ownerSlot, byte[] encodedEntries, int off, int count) {
            if (encodedEntries == null
                || count <= 0
                || count > ServerPolicyCodec.BLOCK_RELOCATE_MAX_ENTRIES
                || off < 0
                || pending.size() >= ServerPolicyCodec.BLOCK_RELOCATE_MAX_PENDING
                || pendingCountForSlot(ownerSlot) >= ServerPolicyCodec.BLOCK_RELOCATE_MAX_PENDING_PER_SLOT) {
                return 0L;
            }
            int byteLen = count * ServerPolicyCodec.BLOCK_RELOCATE_ENTRY_BYTES;
            if (off > encodedEntries.length - byteLen) {
                return 0L;
            }
            HashSet<PosKey> seenSrc = new HashSet<>(count * 2);
            HashSet<PosKey> seenDst = new HashSet<>(count * 2);
            List<Mc264BlockData.Move> moves = new ArrayList<>(count);
            int unionFlags = 0;
            int rot0 = 0;
            for (int i = 0; i < count; i++) {
                int eo = off + i * ServerPolicyCodec.BLOCK_RELOCATE_ENTRY_BYTES;
                if (encodedEntries[eo + 41] != 0 || encodedEntries[eo + 42] != 0 || encodedEntries[eo + 43] != 0) {
                    return 0L;
                }
                int srcDim = HostCallCodec.getLe32(encodedEntries, eo);
                int srcX = HostCallCodec.getLe32(encodedEntries, eo + 4);
                int srcY = HostCallCodec.getLe32(encodedEntries, eo + 8);
                int srcZ = HostCallCodec.getLe32(encodedEntries, eo + 12);
                int dstDim = HostCallCodec.getLe32(encodedEntries, eo + 16);
                int dstX = HostCallCodec.getLe32(encodedEntries, eo + 20);
                int dstY = HostCallCodec.getLe32(encodedEntries, eo + 24);
                int dstZ = HostCallCodec.getLe32(encodedEntries, eo + 28);
                int rot = encodedEntries[eo + 40] & 0xFF;
                int flags = HostCallCodec.getLe32(encodedEntries, eo + 44);
                if (!ServerPolicyCodec.isValidBlockRelocateCoords(srcX, srcY, srcZ)
                    || !ServerPolicyCodec.isValidBlockRelocateCoords(dstX, dstY, dstZ)
                    || rot > 3
                    || (flags & ~ServerPolicyCodec.RELOC_FLAGS_MASK) != 0) {
                    return 0L;
                }
                if (!seenSrc.add(new PosKey(srcDim, srcX, srcY, srcZ))) {
                    return 0L;
                }
                if (!seenDst.add(new PosKey(dstDim, dstX, dstY, dstZ))) {
                    return 0L;
                }
                if (i == 0) {
                    rot0 = rot;
                }
                unionFlags |= flags;
                moves.add(new Mc264BlockData.Move(srcDim, srcX, srcY, srcZ, dstDim, dstX, dstY, dstZ));
            }
            long bid = nextBatchId;
            nextBatchId = (bid == -1L || bid == 0L) ? 1L : (bid + 1L);
            if (nextBatchId == 0L) {
                nextBatchId = 1L;
            }
            byte[] copy = Arrays.copyOfRange(encodedEntries, off, off + byteLen);
            pending.addLast(new QueuedBatch(bid, ownerSlot, count, rot0, unionFlags, copy, moves));
            return bid;
        }

        public synchronized QueuedBatch poll() {
            return pending.pollFirst();
        }

        /** Drops all queued relocation batches owned by {@code ownerSlot}. Returns dropped count. */
        public synchronized int clearSlot(int ownerSlot) {
            if (pending.isEmpty()) {
                return 0;
            }
            int dropped = 0;
            java.util.Iterator<QueuedBatch> it = pending.iterator();
            while (it.hasNext()) {
                if (it.next().ownerSlot == ownerSlot) {
                    it.remove();
                    dropped++;
                }
            }
            return dropped;
        }
    }

    static final DeferredRelocateQueue QUEUE = new DeferredRelocateQueue();
    private static volatile boolean drainScheduled;

    private Mc264BlockRelocate() {}

    /** Drops any pending relocation batches queued by {@code ownerSlot} on mod unload or quarantine. */
    static int clearSlot(int ownerSlot) {
        return QUEUE.clearSlot(ownerSlot);
    }

    static void clearAll() {
        QUEUE.clear();
        drainScheduled = false;
    }

    private static boolean validateLiveBatchLevels(Mc264Adapter ad, byte[] in, int off, int count) {
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < count; i++) {
            int eo = off + i * ServerPolicyCodec.BLOCK_RELOCATE_ENTRY_BYTES;
            int srcDim = HostCallCodec.getLe32(in, eo);
            int srcX = HostCallCodec.getLe32(in, eo + 4);
            int srcY = HostCallCodec.getLe32(in, eo + 8);
            int srcZ = HostCallCodec.getLe32(in, eo + 12);
            int dstDim = HostCallCodec.getLe32(in, eo + 16);
            int dstX = HostCallCodec.getLe32(in, eo + 20);
            int dstY = HostCallCodec.getLe32(in, eo + 24);
            int dstZ = HostCallCodec.getLe32(in, eo + 28);
            ServerLevel srcLvl = ad.levelForDim(srcDim);
            ServerLevel dstLvl = (dstDim == srcDim) ? srcLvl : ad.levelForDim(dstDim);
            if (srcLvl == null || dstLvl == null) {
                return false;
            }
            mpos.set(srcX, srcY, srcZ);
            if (!srcLvl.isInValidBounds(mpos) || !srcLvl.hasChunk(srcX >> 4, srcZ >> 4)) {
                return false;
            }
            if (Mc264FakePlayer.isOperatorOnlyBlock(srcLvl, mpos, srcLvl.getBlockState(mpos))) {
                return false;
            }
            mpos.set(dstX, dstY, dstZ);
            if (!dstLvl.isInValidBounds(mpos) || !dstLvl.hasChunk(dstX >> 4, dstZ >> 4)) {
                return false;
            }
            if (Mc264FakePlayer.isOperatorOnlyBlock(dstLvl, mpos, dstLvl.getBlockState(mpos))) {
                return false;
            }
        }
        return true;
    }

    static int hcRelocateBlocksLater(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 8 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen < ServerPolicyCodec.BLOCK_RELOCATE_HC_HDR_BYTES || in.length < inLen) {
            HostCallCodec.putLe64(out, 0, 0L);
            return 8;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (srv == null
            || rt == null
            || !srv.isSameThread()
            || ad.isServerStoppingOrStopped()
            || rt.isShutdown()
            || Mc264StagedChunkGen.isInChunkGen(ad)) {
            HostCallCodec.putLe64(out, 0, 0L);
            return 8;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        if (count <= 0
            || count > ServerPolicyCodec.BLOCK_RELOCATE_MAX_ENTRIES
            || inLen != ServerPolicyCodec.BLOCK_RELOCATE_HC_HDR_BYTES
                + count * ServerPolicyCodec.BLOCK_RELOCATE_ENTRY_BYTES) {
            HostCallCodec.putLe64(out, 0, 0L);
            return 8;
        }
        if (!validateLiveBatchLevels(ad, in, ServerPolicyCodec.BLOCK_RELOCATE_HC_HDR_BYTES, count)) {
            HostCallCodec.putLe64(out, 0, 0L);
            return 8;
        }
        long batchId = QUEUE.enqueue(ownerSlot, in, ServerPolicyCodec.BLOCK_RELOCATE_HC_HDR_BYTES, count);
        if (batchId != 0L && !drainScheduled) {
            drainScheduled = true;
            rt.deferPostDispatch(() -> drainDeferred(srv, ad));
        }
        HostCallCodec.putLe64(out, 0, batchId);
        return 8;
    }

    static int drainDeferred(MinecraftServer srv, Mc264Adapter ad) {
        return drainDeferredInternal(srv, ad, false);
    }

    /**
     * Flushes all pending relocation batches during {@code onBeforeServerStop} (before final world
     * save) so blocks already moved prior to shutdown never strand {@code block_data} or
     * {@code PortBus} endpoints at their old coordinates.
     */
    static int drainDeferredForShutdown(MinecraftServer srv, Mc264Adapter ad) {
        return drainDeferredInternal(srv, ad, true);
    }

    private static int drainDeferredInternal(MinecraftServer srv, Mc264Adapter ad, boolean forShutdown) {
        if (!forShutdown && ad != null && ad.isServerStoppingOrStopped()) {
            // Defer pending batches to drainDeferredForShutdown() before world save instead of dropping them.
            drainScheduled = false;
            return 0;
        }
        if (srv == null || !srv.isSameThread() || ad == null || Mc264StagedChunkGen.isInChunkGen(ad)) {
            drainScheduled = false;
            return 0;
        }
        MinecraftServer boundSrv = ad.server();
        if (boundSrv != null && boundSrv != srv) {
            drainScheduled = false;
            return 0;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isShutdown() || !rt.isInitialized() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            drainScheduled = false;
            return 0;
        }
        if (QUEUE.isDraining() || QUEUE.isEmpty()) {
            drainScheduled = false;
            return 0;
        }
        drainScheduled = false;
        QUEUE.setDraining(true);
        int maxBatches = forShutdown
            ? ServerPolicyCodec.BLOCK_RELOCATE_MAX_PENDING
            : ServerPolicyCodec.BLOCK_RELOCATE_MAX_PER_DRAIN;
        int processed = 0;
        try {
            while (processed < maxBatches) {
                if ((!forShutdown && ad.isServerStoppingOrStopped()) || rt.isShutdown() || !rt.isInitialized()) {
                    break;
                }
                QueuedBatch batch = QUEUE.poll();
                if (batch == null) {
                    break;
                }
                processed++;
                // 1. Pre-validate destination chunk capacities before mutating JVM or native state.
                if (!Mc264BlockData.SERVER.isEmpty() && !Mc264BlockData.SERVER.canRelocateBatch(batch.moves)) {
                    rt.diagnostics().warn(
                        "BLOCK_DATA_RELOCATE_CAP",
                        "Skipped relocation batch " + batch.batchId
                            + ": destination chunk would exceed BLOCK_DATA_MAX_ENTRIES_PER_CHUNK or per-mod cap"
                    );
                    continue;
                }
                // 2. Atomically re-key active JVM open-menu target coordinates (capturing only moved menus for exact rollback).
                Mc264PlayerOps pops = ad.playerOps();
                List<Mc264PlayerOps.RelocatedMenuRestore> movedMenus =
                    pops != null ? pops.relocateOpenMenus(batch.moves) : null;
                // 3. Atomically migrate Layer B engine-managed block_data (holding rollback snapshot until native succeeds).
                Mc264BlockData.RelocateOutcome bdOutcome = Mc264BlockData.SERVER.relocateBatchWithRollback(batch.moves);
                if (!bdOutcome.ok) {
                    if (movedMenus != null && pops != null) {
                        pops.rollbackRelocatedOpenMenus(movedMenus);
                    }
                    rt.diagnostics().warn(
                        "BLOCK_DATA_RELOCATE_CAP",
                        "Skipped relocation batch " + batch.batchId + ": block_data relocation rejected"
                    );
                    continue;
                }
                // 4. Atomically migrate native PortBus + RtOpenMenuTable and dispatch .BlockRelocate.
                int rc = rt.dispatchBlockRelocate(
                    batch.batchId,
                    batch.rotYSteps,
                    batch.flags,
                    batch.encodedEntries,
                    batch.count
                );
                if (rc < 0) {
                    // Native dispatch did not run: roll back JVM block_data and only the exact moved openMenus.
                    Mc264BlockData.SERVER.rollbackRelocate(bdOutcome);
                    if (movedMenus != null && pops != null) {
                        pops.rollbackRelocatedOpenMenus(movedMenus);
                    }
                    rt.diagnostics().warn(
                        "BLOCK_RELOCATE_NATIVE_SKIP",
                        "Rolled back relocation batch " + batch.batchId + ": native dispatch did not execute"
                    );
                    continue;
                }
                // 5. Native succeeded: suppress any pre-hook delta superseded by set_block_data inside
                // on_block_relocate, comparing against syncedRev so a non-synced write at a vacated
                // synced coordinate still emits the client deletion delta.
                if (!bdOutcome.deltas.isEmpty()) {
                    List<Mc264BlockData.SyncDelta> liveDeltas = new ArrayList<>(bdOutcome.deltas.size());
                    for (int di = 0, dn = bdOutcome.deltas.size(); di < dn; di++) {
                        Mc264BlockData.SyncDelta d = bdOutcome.deltas.get(di);
                        long curSyncedRev = Mc264BlockData.SERVER.syncedRev(d.ownerModHash, d.dim, d.x, d.y, d.z);
                        if (curSyncedRev == d.rev) {
                            liveDeltas.add(d);
                        }
                    }
                    if (!liveDeltas.isEmpty()) {
                        Mc264BlockData.syncDeltasToTrackersBatched(ad, liveDeltas);
                    }
                }
            }
        } finally {
            QUEUE.setDraining(false);
        }
        return processed;
    }
}
