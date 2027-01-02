package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ServerPolicyCodec;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.IntPredicate;
import java.util.zip.CRC32;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

/**
 * Engine-managed, owner-isolated per-block opaque byte data sidecar ({@code WorldWrite.set_block_data},
 * {@code WorldRead.block_data}, {@code WorldRead.block_data_rev}).
 *
 * <p>Stored in a chunk-keyed sidecar {@code (dim, cx, cz) -> localPos64(full 32-bit y, x&15, z&15) -> ownerModHash -> DataEntry}
 * persisted per dimension under {@code <worldDir>/marrow/block_data/dim_<dim>.mbd1} with zero
 * invasive vanilla {@code ChunkAccess} NBT mutation. Automatically migrated via collision-safe
 * two-phase detach-all then reinsert-all on {@code WorldWrite.relocate_blocks_later}, cleaned up
 * on non-relocating block breaks, and synced to verified Marrow tracking clients (including
 * posed-space virtual chunk tracking) when {@link ServerPolicyCodec#BLOCK_DATA_FLAG_SYNC_CLIENT} is set.
 *
 * <p>Pure {@link Store} operations have zero Minecraft {@code <clinit>} dependencies so they can
 * be unit-tested on compile-only {@code MARROW_MC264_CP}.
 */
public final class Mc264BlockData {
    /** Little-endian {@code "MBD1"} magic for per-dimension block-data sidecar files. */
    public static final int FILE_MAGIC = 0x3144_424D;
    /** Binary format version for {@code MBD1} sidecar files. */
    public static final int FILE_VERSION = 1;
    private static final int FILE_HEADER_BYTES = 24;
    private static final int FILE_ENTRY_HDR_BYTES = 36;
    private static final int FILE_CRC_BYTES = 4;
    private static final int MAX_FILE_BYTES = 512 * 1024 * 1024;
    private static final int BATCH_FRAME_TARGET_BYTES = 60 * 1024;
    private static final byte[] EMPTY_BYTES = new byte[0];

    /** One owner-scoped opaque byte payload attached to a block coordinate. */
    public static final class DataEntry {
        public final long ownerModHash;
        public final int dim;
        public final int x;
        public final int y;
        public final int z;
        public final long rev;
        public final int flags;
        public final byte[] data;

        DataEntry(long ownerModHash, int dim, int x, int y, int z, long rev, int flags, byte[] data) {
            this.ownerModHash = ownerModHash;
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.rev = rev;
            this.flags = flags;
            this.data = data;
        }
    }

    /** Delta emitted for {@link ServerPolicyCodec#BLOCK_DATA_FLAG_SYNC_CLIENT} tracking sync. */
    public static final class SyncDelta {
        public final long ownerModHash;
        public final int dim;
        public final int x;
        public final int y;
        public final int z;
        public final long rev;
        public final int flags;
        public final byte[] data;

        SyncDelta(long ownerModHash, int dim, int x, int y, int z, long rev, int flags, byte[] data) {
            this.ownerModHash = ownerModHash;
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.rev = rev;
            this.flags = flags;
            this.data = data;
        }
    }

    /** Result of {@link Store#set}. */
    public static final class SetOutcome {
        public final boolean ok;
        public final SyncDelta syncDelta;

        SetOutcome(boolean ok, SyncDelta syncDelta) {
            this.ok = ok;
            this.syncDelta = syncDelta;
        }
    }

    /** Pure move descriptor for {@link Store#relocateBatch}. */
    public static final class Move {
        public final int srcDim;
        public final int srcX;
        public final int srcY;
        public final int srcZ;
        public final int dstDim;
        public final int dstX;
        public final int dstY;
        public final int dstZ;

        public Move(int srcDim, int srcX, int srcY, int srcZ, int dstDim, int dstX, int dstY, int dstZ) {
            this.srcDim = srcDim;
            this.srcX = srcX;
            this.srcY = srcY;
            this.srcZ = srcZ;
            this.dstDim = dstDim;
            this.dstX = dstX;
            this.dstY = dstY;
            this.dstZ = dstZ;
        }
    }

    static final class StagedMove {
        final DataEntry oldEntry;
        final int dstDim;
        final int dstX;
        final int dstY;
        final int dstZ;

        StagedMove(DataEntry oldEntry, int dstDim, int dstX, int dstY, int dstZ) {
            this.oldEntry = oldEntry;
            this.dstDim = dstDim;
            this.dstX = dstX;
            this.dstY = dstY;
            this.dstZ = dstZ;
        }
    }

    /** Outcome of {@link Store#relocateBatchWithRollback}, carrying rollback state until native commit. */
    public static final class RelocateOutcome {
        public final boolean ok;
        public final List<SyncDelta> deltas;
        final List<StagedMove> staged;
        final List<DataEntry> evictedDst;

        RelocateOutcome(boolean ok, List<SyncDelta> deltas, List<StagedMove> staged, List<DataEntry> evictedDst) {
            this.ok = ok;
            this.deltas = deltas;
            this.staged = staged;
            this.evictedDst = evictedDst;
        }
    }

    private record PosOwnerKey(long ownerModHash, int dim, int x, int y, int z) {}
    private record DimChunkKey(int dim, long chunkXZ) {}
    private record DimChunkOwnerKey(int dim, long chunkXZ, long ownerModHash) {}
    private record DimSaveSnapshot(int dim, long writeGen, long nextRev, List<DataEntry> entries) {}

    private static final class ChunkBucket {
        final Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<DataEntry>> byPos = new Long2ObjectOpenHashMap<>();
        final Long2IntOpenHashMap countByOwner = new Long2IntOpenHashMap();
        int entryCount;

        void incOwnerCount(long ownerModHash) {
            countByOwner.put(ownerModHash, countByOwner.get(ownerModHash) + 1);
            entryCount++;
        }

        void decOwnerCount(long ownerModHash) {
            int next = countByOwner.get(ownerModHash) - 1;
            if (next <= 0) {
                countByOwner.remove(ownerModHash);
            } else {
                countByOwner.put(ownerModHash, next);
            }
            entryCount--;
        }
    }

    private static long packChunkXZ(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFF_FFFFL);
    }

    /**
     * Lossless chunk-local position key preserving the full signed 32-bit Y coordinate
     * ({@code -2^31..2^31-1}) alongside 4-bit chunk-local {@code (x & 15, z & 15)}.
     */
    private static long packLocalPos(int x, int y, int z) {
        return (((long) y) << 8) | ((long) (x & 15) << 4) | (long) (z & 15);
    }

    /**
     * Thread-safe chunk-keyed per-block data store (used independently for {@link #SERVER} and
     * {@link #CLIENT}).
     */
    public static final class Store {
        private final long maxTotalBytes;
        private final int maxTotalEntries;
        private final Int2ObjectOpenHashMap<Long2ObjectOpenHashMap<ChunkBucket>> byDim = new Int2ObjectOpenHashMap<>();
        private final Long2LongOpenHashMap ownerTotalBytes = new Long2LongOpenHashMap();
        private final IntOpenHashSet dirtyDims = new IntOpenHashSet();
        private final Int2LongOpenHashMap dimWriteGens = new Int2LongOpenHashMap();
        private long nextRev = 1L;
        private long totalBytes;
        private volatile int totalEntries;

        public Store() {
            this(ServerPolicyCodec.BLOCK_DATA_MAX_TOTAL_BYTES, ServerPolicyCodec.BLOCK_DATA_MAX_TOTAL_ENTRIES);
        }

        public Store(long maxTotalBytes, int maxTotalEntries) {
            this.maxTotalBytes = Math.max(1L, maxTotalBytes);
            this.maxTotalEntries = Math.max(1, maxTotalEntries);
        }

        /** Lock-free O(1) empty check for hot chunk-watch and block-break fast paths. */
        public boolean isEmpty() {
            return totalEntries == 0;
        }

        public synchronized int totalEntries() {
            return totalEntries;
        }

        public synchronized long totalBytes() {
            return totalBytes;
        }

        synchronized int bucketCountForTest(int dim) {
            Long2ObjectOpenHashMap<ChunkBucket> dimMap = byDim.get(dim);
            return dimMap != null ? dimMap.size() : 0;
        }

        private void markDimDirty(int dim) {
            dirtyDims.add(dim);
            dimWriteGens.put(dim, dimWriteGens.get(dim) + 1L);
        }

        private long allocRev() {
            long r = nextRev;
            nextRev = (r == -1L || r == 0L) ? 1L : (r + 1L);
            if (nextRev == 0L) {
                nextRev = 1L;
            }
            return r == 0L ? 1L : r;
        }

        private ChunkBucket getBucket(int dim, int cx, int cz) {
            Long2ObjectOpenHashMap<ChunkBucket> dimMap = byDim.get(dim);
            if (dimMap == null) {
                return null;
            }
            return dimMap.get(packChunkXZ(cx, cz));
        }

        private ChunkBucket getOrCreateBucket(int dim, int cx, int cz) {
            Long2ObjectOpenHashMap<ChunkBucket> dimMap = byDim.get(dim);
            if (dimMap == null) {
                dimMap = new Long2ObjectOpenHashMap<>();
                byDim.put(dim, dimMap);
            }
            long ck = packChunkXZ(cx, cz);
            ChunkBucket b = dimMap.get(ck);
            if (b == null) {
                b = new ChunkBucket();
                dimMap.put(ck, b);
            }
            return b;
        }

        private void pruneIfEmpty(int dim, int cx, int cz, ChunkBucket b, long posKey, Long2ObjectOpenHashMap<DataEntry> owners) {
            if (owners != null && owners.isEmpty()) {
                b.byPos.remove(posKey);
            }
            if (b.byPos.isEmpty()) {
                Long2ObjectOpenHashMap<ChunkBucket> dimMap = byDim.get(dim);
                if (dimMap != null) {
                    dimMap.remove(packChunkXZ(cx, cz));
                    if (dimMap.isEmpty()) {
                        byDim.remove(dim);
                    }
                }
            }
        }

        private boolean canInsertOrReplace(ChunkBucket b, long ownerModHash, DataEntry prev, int newLen) {
            if (prev == null) {
                if (totalEntries >= maxTotalEntries) {
                    return false;
                }
                if (b != null) {
                    if (b.entryCount >= ServerPolicyCodec.BLOCK_DATA_MAX_ENTRIES_PER_CHUNK) {
                        return false;
                    }
                    if (b.countByOwner.get(ownerModHash) >= ServerPolicyCodec.BLOCK_DATA_MAX_ENTRIES_PER_MOD_PER_CHUNK) {
                        return false;
                    }
                }
            }
            long deltaBytes = (long) newLen - (prev != null ? (long) prev.data.length : 0L);
            if (ownerTotalBytes.get(ownerModHash) + deltaBytes > ServerPolicyCodec.BLOCK_DATA_MAX_PER_MOD_BYTES) {
                return false;
            }
            if (totalBytes + deltaBytes > maxTotalBytes) {
                return false;
            }
            return true;
        }

        /**
         * Inserts, replaces, or deletes (when {@code data.length == 0}) an owner-isolated entry
         * at {@code (dim, x, y, z)}.
         */
        public synchronized SetOutcome set(
            long ownerModHash,
            int dim,
            int x,
            int y,
            int z,
            byte[] data,
            int flags
        ) {
            if (ownerModHash == 0L
                || !ServerPolicyCodec.isValidBlockRelocateCoords(x, y, z)
                || (flags & ~ServerPolicyCodec.BLOCK_DATA_FLAGS_MASK) != 0
                || data == null
                || data.length > ServerPolicyCodec.BLOCK_DATA_MAX_BYTES) {
                return new SetOutcome(false, null);
            }
            int cx = x >> 4;
            int cz = z >> 4;
            long posKey = packLocalPos(x, y, z);
            if (data.length == 0) {
                ChunkBucket b = getBucket(dim, cx, cz);
                if (b == null) {
                    return new SetOutcome(true, null);
                }
                Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(posKey);
                if (owners == null) {
                    return new SetOutcome(true, null);
                }
                DataEntry prev = owners.remove(ownerModHash);
                if (prev == null) {
                    return new SetOutcome(true, null);
                }
                b.decOwnerCount(ownerModHash);
                totalEntries--;
                adjustBytes(ownerModHash, -prev.data.length);
                pruneIfEmpty(dim, cx, cz, b, posKey, owners);
                markDimDirty(dim);
                SyncDelta delta = (prev.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0
                    ? new SyncDelta(ownerModHash, dim, x, y, z, 0L, 0, EMPTY_BYTES)
                    : null;
                return new SetOutcome(true, delta);
            }

            ChunkBucket b = getBucket(dim, cx, cz);
            Long2ObjectOpenHashMap<DataEntry> existingOwners = b != null ? b.byPos.get(posKey) : null;
            DataEntry prev = existingOwners != null ? existingOwners.get(ownerModHash) : null;
            if (!canInsertOrReplace(b, ownerModHash, prev, data.length)) {
                return new SetOutcome(false, null);
            }
            long deltaBytes = (long) data.length - (prev != null ? (long) prev.data.length : 0L);
            byte[] copy = Arrays.copyOf(data, data.length);
            long rev = allocRev();
            DataEntry entry = new DataEntry(ownerModHash, dim, x, y, z, rev, flags, copy);
            if (b == null) {
                b = getOrCreateBucket(dim, cx, cz);
            }
            Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(posKey);
            if (owners == null) {
                owners = new Long2ObjectOpenHashMap<>(2);
                b.byPos.put(posKey, owners);
            }
            owners.put(ownerModHash, entry);
            if (prev == null) {
                b.incOwnerCount(ownerModHash);
                totalEntries++;
            }
            adjustBytes(ownerModHash, deltaBytes);
            markDimDirty(dim);

            boolean nowSync = (flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0;
            boolean wasSync = prev != null && (prev.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0;
            SyncDelta delta = null;
            if (nowSync) {
                delta = new SyncDelta(ownerModHash, dim, x, y, z, rev, flags, copy);
            } else if (wasSync) {
                delta = new SyncDelta(ownerModHash, dim, x, y, z, 0L, 0, EMPTY_BYTES);
            }
            return new SetOutcome(true, delta);
        }

        /**
         * Applies an explicit S2C synced record to the client mirror (preserving server {@code rev}).
         * Checks all caps before allocating buckets and returns {@code false} if rejected or dropped.
         */
        public synchronized boolean applyClientMirror(
            long ownerModHash,
            int dim,
            int x,
            int y,
            int z,
            long rev,
            int flags,
            byte[] data
        ) {
            if (ownerModHash == 0L
                || !ServerPolicyCodec.isValidBlockRelocateCoords(x, y, z)
                || (flags & ~ServerPolicyCodec.BLOCK_DATA_FLAGS_MASK) != 0) {
                return false;
            }
            int cx = x >> 4;
            int cz = z >> 4;
            long posKey = packLocalPos(x, y, z);
            if (data == null || data.length == 0) {
                ChunkBucket b = getBucket(dim, cx, cz);
                if (b == null) {
                    return true;
                }
                Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(posKey);
                if (owners == null) {
                    return true;
                }
                DataEntry prev = owners.remove(ownerModHash);
                if (prev != null) {
                    b.decOwnerCount(ownerModHash);
                    totalEntries--;
                    adjustBytes(ownerModHash, -prev.data.length);
                    pruneIfEmpty(dim, cx, cz, b, posKey, owners);
                }
                return true;
            }
            if (data.length > ServerPolicyCodec.BLOCK_DATA_MAX_BYTES) {
                return false;
            }
            ChunkBucket existing = getBucket(dim, cx, cz);
            Long2ObjectOpenHashMap<DataEntry> existingOwners = existing != null ? existing.byPos.get(posKey) : null;
            DataEntry prev = existingOwners != null ? existingOwners.get(ownerModHash) : null;
            if (!canInsertOrReplace(existing, ownerModHash, prev, data.length)) {
                return false;
            }
            long deltaBytes = (long) data.length - (prev != null ? (long) prev.data.length : 0L);
            ChunkBucket b = existing != null ? existing : getOrCreateBucket(dim, cx, cz);
            Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(posKey);
            if (owners == null) {
                owners = new Long2ObjectOpenHashMap<>(2);
                b.byPos.put(posKey, owners);
            }
            byte[] copy = Arrays.copyOf(data, data.length);
            owners.put(ownerModHash, new DataEntry(ownerModHash, dim, x, y, z, rev == 0L ? 1L : rev, flags, copy));
            if (prev == null) {
                b.incOwnerCount(ownerModHash);
                totalEntries++;
            }
            adjustBytes(ownerModHash, deltaBytes);
            return true;
        }

        /** Evicts all client-mirrored entries in chunk {@code (dim, cx, cz)} to bound client RAM. */
        public synchronized int evictChunk(int dim, int cx, int cz) {
            if (totalEntries == 0) {
                return 0;
            }
            Long2ObjectOpenHashMap<ChunkBucket> dimMap = byDim.get(dim);
            if (dimMap == null) {
                return 0;
            }
            long ckey = packChunkXZ(cx, cz);
            ChunkBucket b = dimMap.remove(ckey);
            if (b == null) {
                return 0;
            }
            int removed = 0;
            for (Long2ObjectOpenHashMap<DataEntry> owners : b.byPos.values()) {
                for (DataEntry e : owners.values()) {
                    totalEntries--;
                    adjustBytes(e.ownerModHash, -e.data.length);
                    removed++;
                }
            }
            if (dimMap.isEmpty()) {
                byDim.remove(dim);
            }
            return removed;
        }

        /** Returns chunk keys {@code packChunkXZ(cx, cz)} currently stored in {@code dim} overlapping the inclusive chunk box. */
        synchronized long[] snapshotChunkKeysInBox(int dim, int minCx, int maxCx, int minCz, int maxCz) {
            if (totalEntries == 0) {
                return new long[0];
            }
            Long2ObjectOpenHashMap<ChunkBucket> dimMap = byDim.get(dim);
            if (dimMap == null || dimMap.isEmpty()) {
                return new long[0];
            }
            long[] tmp = new long[Math.min(dimMap.size(), 64)];
            int n = 0;
            var it = dimMap.keySet().iterator();
            while (it.hasNext()) {
                long ck = it.nextLong();
                int cx = (int) (ck >> 32);
                int cz = (int) ck;
                if (cx >= minCx && cx <= maxCx && cz >= minCz && cz <= maxCz) {
                    if (n == tmp.length) {
                        tmp = Arrays.copyOf(tmp, tmp.length * 2);
                    }
                    tmp[n++] = ck;
                }
            }
            return n == tmp.length ? tmp : Arrays.copyOf(tmp, n);
        }

        /**
         * Reads the calling mod's payload at {@code (dim, x, y, z)} into {@code out[outOff..]}.
         * Returns {@code -1L} if absent, or the stored payload's total byte length ({@code >= 1}):
         * copies into {@code out} when {@code maxBytes >= len}, or leaves {@code out} untouched
         * when {@code maxBytes < len} (so empty-buffer probes return {@code len}, unambiguous even
         * for 1-byte payloads).
         */
        public synchronized long get(
            long ownerModHash,
            int dim,
            int x,
            int y,
            int z,
            byte[] out,
            int outOff,
            int maxBytes
        ) {
            if (ownerModHash == 0L || !ServerPolicyCodec.isValidBlockRelocateCoords(x, y, z)) {
                return -1L;
            }
            ChunkBucket b = getBucket(dim, x >> 4, z >> 4);
            if (b == null) {
                return -1L;
            }
            Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(packLocalPos(x, y, z));
            if (owners == null) {
                return -1L;
            }
            DataEntry e = owners.get(ownerModHash);
            if (e == null) {
                return -1L;
            }
            int len = e.data.length;
            if (maxBytes < len || out == null || outOff < 0 || outOff > out.length - len) {
                return (long) len;
            }
            System.arraycopy(e.data, 0, out, outOff, len);
            return len;
        }

        /** Returns the monotonic revision for {@code (ownerModHash, dim, x, y, z)}, or {@code 0L} if absent. */
        public synchronized long rev(long ownerModHash, int dim, int x, int y, int z) {
            if (ownerModHash == 0L || !ServerPolicyCodec.isValidBlockRelocateCoords(x, y, z)) {
                return 0L;
            }
            ChunkBucket b = getBucket(dim, x >> 4, z >> 4);
            if (b == null) {
                return 0L;
            }
            Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(packLocalPos(x, y, z));
            if (owners == null) {
                return 0L;
            }
            DataEntry e = owners.get(ownerModHash);
            return e != null ? e.rev : 0L;
        }

        /**
         * Returns the monotonic revision for {@code (ownerModHash, dim, x, y, z)} if present with
         * {@link ServerPolicyCodec#BLOCK_DATA_FLAG_SYNC_CLIENT}, else {@code 0L}.
         */
        public synchronized long syncedRev(long ownerModHash, int dim, int x, int y, int z) {
            if (ownerModHash == 0L || !ServerPolicyCodec.isValidBlockRelocateCoords(x, y, z)) {
                return 0L;
            }
            ChunkBucket b = getBucket(dim, x >> 4, z >> 4);
            if (b == null) {
                return 0L;
            }
            Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(packLocalPos(x, y, z));
            if (owners == null) {
                return 0L;
            }
            DataEntry e = owners.get(ownerModHash);
            if (e == null || (e.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) == 0) {
                return 0L;
            }
            return e.rev;
        }

        /**
         * Captures {@code [ownerModHash, rev, ...]} pairs currently stored at {@code (dim, x, y, z)},
         * or {@code null} if no entries exist at that position.
         */
        public synchronized long[] snapshotOwnerRevsAt(int dim, int x, int y, int z) {
            if (totalEntries == 0 || !ServerPolicyCodec.isValidBlockRelocateCoords(x, y, z)) {
                return null;
            }
            ChunkBucket b = getBucket(dim, x >> 4, z >> 4);
            if (b == null) {
                return null;
            }
            Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(packLocalPos(x, y, z));
            if (owners == null || owners.isEmpty()) {
                return null;
            }
            long[] out = new long[owners.size() * 2];
            int idx = 0;
            for (DataEntry e : owners.values()) {
                out[idx++] = e.ownerModHash;
                out[idx++] = e.rev;
            }
            return out;
        }

        /**
         * Removes only the entries at {@code (dim, x, y, z)} whose {@code (ownerModHash, rev)} still
         * matches a pair in {@code expectedOwnerRevs}. Preserves any entry written or overwritten
         * after the snapshot (for example inside {@code on_block_place}).
         */
        public synchronized List<SyncDelta> removeAtMatchingRevs(
            int dim, int x, int y, int z, long[] expectedOwnerRevs
        ) {
            if (totalEntries == 0 || expectedOwnerRevs == null || expectedOwnerRevs.length < 2) {
                return List.of();
            }
            int cx = x >> 4;
            int cz = z >> 4;
            ChunkBucket b = getBucket(dim, cx, cz);
            if (b == null) {
                return List.of();
            }
            long posKey = packLocalPos(x, y, z);
            Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(posKey);
            if (owners == null || owners.isEmpty()) {
                return List.of();
            }
            List<SyncDelta> deltas = null;
            boolean removedAny = false;
            for (int i = 0; i + 1 < expectedOwnerRevs.length; i += 2) {
                long ownerModHash = expectedOwnerRevs[i];
                long expectedRev = expectedOwnerRevs[i + 1];
                DataEntry cur = owners.get(ownerModHash);
                if (cur != null && cur.rev == expectedRev) {
                    owners.remove(ownerModHash);
                    b.decOwnerCount(ownerModHash);
                    totalEntries--;
                    adjustBytes(ownerModHash, -cur.data.length);
                    removedAny = true;
                    if ((cur.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0) {
                        if (deltas == null) {
                            deltas = new ArrayList<>(2);
                        }
                        deltas.add(new SyncDelta(ownerModHash, dim, x, y, z, 0L, 0, EMPTY_BYTES));
                    }
                }
            }
            if (removedAny) {
                pruneIfEmpty(dim, cx, cz, b, posKey, owners);
                markDimDirty(dim);
            }
            return deltas != null ? deltas : List.of();
        }

        /**
         * Removes all owners' entries at {@code (dim, x, y, z)} on non-relocating block break.
         * Returns any client deletion deltas needed for entries that had {@code BLOCK_DATA_FLAG_SYNC_CLIENT}.
         */
        public synchronized List<SyncDelta> removeAt(int dim, int x, int y, int z) {
            if (totalEntries == 0) {
                return List.of();
            }
            int cx = x >> 4;
            int cz = z >> 4;
            ChunkBucket b = getBucket(dim, cx, cz);
            if (b == null) {
                return List.of();
            }
            long posKey = packLocalPos(x, y, z);
            Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.remove(posKey);
            if (owners == null || owners.isEmpty()) {
                return List.of();
            }
            List<SyncDelta> deltas = null;
            for (DataEntry e : owners.values()) {
                b.decOwnerCount(e.ownerModHash);
                totalEntries--;
                adjustBytes(e.ownerModHash, -e.data.length);
                if ((e.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0) {
                    if (deltas == null) {
                        deltas = new ArrayList<>(2);
                    }
                    deltas.add(new SyncDelta(e.ownerModHash, dim, x, y, z, 0L, 0, EMPTY_BYTES));
                }
            }
            pruneIfEmpty(dim, cx, cz, b, posKey, null);
            markDimDirty(dim);
            return deltas != null ? deltas : List.of();
        }

        /**
         * Pre-validates that {@code moves} can complete without violating
         * {@link ServerPolicyCodec#BLOCK_DATA_MAX_ENTRIES_PER_CHUNK} or
         * {@link ServerPolicyCodec#BLOCK_DATA_MAX_ENTRIES_PER_MOD_PER_CHUNK} on any destination chunk.
         */
        public synchronized boolean canRelocateBatch(List<Move> moves) {
            if (totalEntries == 0 || moves == null || moves.isEmpty()) {
                return true;
            }
            return checkRelocateCapacityLocked(moves);
        }

        private boolean checkRelocateCapacityLocked(List<Move> moves) {
            HashMap<DimChunkKey, Integer> chunkDelta = null;
            HashMap<DimChunkOwnerKey, Integer> ownerChunkDelta = null;
            HashSet<DimChunkKey> touchedDstChunks = null;
            HashSet<DimChunkOwnerKey> touchedDstOwnerChunks = null;

            // Track source coords moved so we don't double-subtract a dst that is also a src.
            record PosKey(int dim, int x, int y, int z) {}
            HashSet<PosKey> srcSet = new HashSet<>(moves.size() * 2);
            for (int i = 0, n = moves.size(); i < n; i++) {
                Move m = moves.get(i);
                if (m.srcDim == m.dstDim && m.srcX == m.dstX && m.srcY == m.dstY && m.srcZ == m.dstZ) {
                    continue;
                }
                srcSet.add(new PosKey(m.srcDim, m.srcX, m.srcY, m.srcZ));
            }
            if (srcSet.isEmpty()) {
                return true;
            }

            for (int i = 0, n = moves.size(); i < n; i++) {
                Move m = moves.get(i);
                if (m.srcDim == m.dstDim && m.srcX == m.dstX && m.srcY == m.dstY && m.srcZ == m.dstZ) {
                    continue;
                }
                int scx = m.srcX >> 4;
                int scz = m.srcZ >> 4;
                ChunkBucket sb = getBucket(m.srcDim, scx, scz);
                if (sb != null) {
                    Long2ObjectOpenHashMap<DataEntry> owners = sb.byPos.get(packLocalPos(m.srcX, m.srcY, m.srcZ));
                    if (owners != null && !owners.isEmpty()) {
                        if (chunkDelta == null) {
                            chunkDelta = new HashMap<>();
                            ownerChunkDelta = new HashMap<>();
                            touchedDstChunks = new HashSet<>();
                            touchedDstOwnerChunks = new HashSet<>();
                        }
                        DimChunkKey sck = new DimChunkKey(m.srcDim, packChunkXZ(scx, scz));
                        DimChunkKey dck = new DimChunkKey(m.dstDim, packChunkXZ(m.dstX >> 4, m.dstZ >> 4));
                        int cnt = owners.size();
                        chunkDelta.merge(sck, -cnt, Integer::sum);
                        chunkDelta.merge(dck, cnt, Integer::sum);
                        touchedDstChunks.add(dck);
                        for (DataEntry e : owners.values()) {
                            DimChunkOwnerKey sok = new DimChunkOwnerKey(m.srcDim, sck.chunkXZ, e.ownerModHash);
                            DimChunkOwnerKey dok = new DimChunkOwnerKey(m.dstDim, dck.chunkXZ, e.ownerModHash);
                            ownerChunkDelta.merge(sok, -1, Integer::sum);
                            ownerChunkDelta.merge(dok, 1, Integer::sum);
                            touchedDstOwnerChunks.add(dok);
                        }
                    }
                }
                // Account for non-relocating entries at dst that will be evicted.
                if (!srcSet.contains(new PosKey(m.dstDim, m.dstX, m.dstY, m.dstZ))) {
                    int dcx = m.dstX >> 4;
                    int dcz = m.dstZ >> 4;
                    ChunkBucket db = getBucket(m.dstDim, dcx, dcz);
                    if (db != null) {
                        Long2ObjectOpenHashMap<DataEntry> dstOwners = db.byPos.get(packLocalPos(m.dstX, m.dstY, m.dstZ));
                        if (dstOwners != null && !dstOwners.isEmpty()) {
                            if (chunkDelta == null) {
                                chunkDelta = new HashMap<>();
                                ownerChunkDelta = new HashMap<>();
                                touchedDstChunks = new HashSet<>();
                                touchedDstOwnerChunks = new HashSet<>();
                            }
                            DimChunkKey dck = new DimChunkKey(m.dstDim, packChunkXZ(dcx, dcz));
                            chunkDelta.merge(dck, -dstOwners.size(), Integer::sum);
                            for (DataEntry oe : dstOwners.values()) {
                                ownerChunkDelta.merge(new DimChunkOwnerKey(m.dstDim, dck.chunkXZ, oe.ownerModHash), -1, Integer::sum);
                            }
                        }
                    }
                }
            }
            if (touchedDstChunks == null) {
                return true;
            }
            for (DimChunkKey dck : touchedDstChunks) {
                int delta = chunkDelta.getOrDefault(dck, 0);
                if (delta <= 0) {
                    continue;
                }
                ChunkBucket db = getBucket(dck.dim, (int) (dck.chunkXZ >> 32), (int) dck.chunkXZ);
                int cur = db != null ? db.entryCount : 0;
                if (cur + delta > ServerPolicyCodec.BLOCK_DATA_MAX_ENTRIES_PER_CHUNK) {
                    return false;
                }
            }
            for (DimChunkOwnerKey dok : touchedDstOwnerChunks) {
                int delta = ownerChunkDelta.getOrDefault(dok, 0);
                if (delta <= 0) {
                    continue;
                }
                ChunkBucket db = getBucket(dok.dim, (int) (dok.chunkXZ >> 32), (int) dok.chunkXZ);
                int cur = db != null ? db.countByOwner.get(dok.ownerModHash) : 0;
                if (cur + delta > ServerPolicyCodec.BLOCK_DATA_MAX_ENTRIES_PER_MOD_PER_CHUNK) {
                    return false;
                }
            }
            return true;
        }

        /**
         * Atomically migrates all owners' entries matching any source in {@code moves} to the
         * corresponding destination using collision-safe two-phase detach-all then reinsert-all
         * after pre-validating destination chunk capacities (zero silent data loss on overflow).
         */
        public synchronized List<SyncDelta> relocateBatch(List<Move> moves) {
            return relocateBatchWithRollback(moves).deltas;
        }

        /**
         * Same as {@link #relocateBatch(List)}, returning a {@link RelocateOutcome} so the caller
         * can roll back JVM state via {@link #rollbackRelocate(RelocateOutcome)} if native dispatch fails.
         */
        public synchronized RelocateOutcome relocateBatchWithRollback(List<Move> moves) {
            if (totalEntries == 0 || moves == null || moves.isEmpty()) {
                return new RelocateOutcome(true, List.of(), null, null);
            }
            if (!checkRelocateCapacityLocked(moves)) {
                return new RelocateOutcome(false, List.of(), null, null);
            }
            // Phase 1: Detach all matching source blocks across all owners.
            List<StagedMove> staged = null;
            for (int i = 0, n = moves.size(); i < n; i++) {
                Move m = moves.get(i);
                if (m.srcDim == m.dstDim && m.srcX == m.dstX && m.srcY == m.dstY && m.srcZ == m.dstZ) {
                    continue;
                }
                int scx = m.srcX >> 4;
                int scz = m.srcZ >> 4;
                ChunkBucket sb = getBucket(m.srcDim, scx, scz);
                if (sb == null) {
                    continue;
                }
                long sposKey = packLocalPos(m.srcX, m.srcY, m.srcZ);
                Long2ObjectOpenHashMap<DataEntry> owners = sb.byPos.remove(sposKey);
                if (owners == null || owners.isEmpty()) {
                    continue;
                }
                if (staged == null) {
                    staged = new ArrayList<>();
                }
                for (DataEntry e : owners.values()) {
                    sb.decOwnerCount(e.ownerModHash);
                    totalEntries--;
                    adjustBytes(e.ownerModHash, -e.data.length);
                    staged.add(new StagedMove(e, m.dstDim, m.dstX, m.dstY, m.dstZ));
                }
                pruneIfEmpty(m.srcDim, scx, scz, sb, sposKey, null);
                markDimDirty(m.srcDim);
            }
            // Also purge any non-relocating block_data sitting at overwritten destination coordinates
            // so replaced blocks never leak ghost payloads onto incoming relocated blocks.
            List<DataEntry> evictedDst = null;
            for (int i = 0, n = moves.size(); i < n; i++) {
                Move m = moves.get(i);
                if (m.srcDim == m.dstDim && m.srcX == m.dstX && m.srcY == m.dstY && m.srcZ == m.dstZ) {
                    continue;
                }
                int dcx = m.dstX >> 4;
                int dcz = m.dstZ >> 4;
                ChunkBucket db = getBucket(m.dstDim, dcx, dcz);
                if (db == null) {
                    continue;
                }
                long dposKey = packLocalPos(m.dstX, m.dstY, m.dstZ);
                Long2ObjectOpenHashMap<DataEntry> oldDstOwners = db.byPos.remove(dposKey);
                if (oldDstOwners == null || oldDstOwners.isEmpty()) {
                    continue;
                }
                if (evictedDst == null) {
                    evictedDst = new ArrayList<>();
                }
                for (DataEntry oe : oldDstOwners.values()) {
                    db.decOwnerCount(oe.ownerModHash);
                    totalEntries--;
                    adjustBytes(oe.ownerModHash, -oe.data.length);
                    evictedDst.add(oe);
                }
                pruneIfEmpty(m.dstDim, dcx, dcz, db, dposKey, null);
                markDimDirty(m.dstDim);
            }
            if ((staged == null || staged.isEmpty()) && (evictedDst == null || evictedDst.isEmpty())) {
                return new RelocateOutcome(true, List.of(), null, null);
            }

            // Track synced destinations so vacated synced sources/overwritten dsts receive delete
            // deltas only when not replaced by the same owner during the same batch (e.g. cyclic swap).
            HashSet<PosOwnerKey> syncedDests = new HashSet<>();
            List<SyncDelta> upsertDeltas = new ArrayList<>();

            // Phase 2: Reinsert all detached entries at their destinations with bumped revisions.
            if (staged != null) {
                for (int i = 0, n = staged.size(); i < n; i++) {
                    StagedMove st = staged.get(i);
                    DataEntry old = st.oldEntry;
                    int dcx = st.dstX >> 4;
                    int dcz = st.dstZ >> 4;
                    long dposKey = packLocalPos(st.dstX, st.dstY, st.dstZ);
                    ChunkBucket db = getOrCreateBucket(st.dstDim, dcx, dcz);
                    Long2ObjectOpenHashMap<DataEntry> dstOwners = db.byPos.get(dposKey);
                    if (dstOwners == null) {
                        dstOwners = new Long2ObjectOpenHashMap<>(2);
                        db.byPos.put(dposKey, dstOwners);
                    }
                    DataEntry overwritten = dstOwners.get(old.ownerModHash);
                    long newRev = allocRev();
                    DataEntry moved = new DataEntry(
                        old.ownerModHash, st.dstDim, st.dstX, st.dstY, st.dstZ,
                        newRev, old.flags, old.data
                    );
                    dstOwners.put(old.ownerModHash, moved);
                    if (overwritten == null) {
                        db.incOwnerCount(old.ownerModHash);
                        totalEntries++;
                        adjustBytes(old.ownerModHash, old.data.length);
                    } else {
                        adjustBytes(old.ownerModHash, (long) old.data.length - (long) overwritten.data.length);
                    }
                    markDimDirty(st.dstDim);
                    if ((old.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0) {
                        syncedDests.add(new PosOwnerKey(old.ownerModHash, st.dstDim, st.dstX, st.dstY, st.dstZ));
                        upsertDeltas.add(new SyncDelta(
                            old.ownerModHash, st.dstDim, st.dstX, st.dstY, st.dstZ,
                            newRev, old.flags, old.data
                        ));
                    } else if (overwritten != null
                        && (overwritten.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0) {
                        upsertDeltas.add(new SyncDelta(
                            old.ownerModHash, st.dstDim, st.dstX, st.dstY, st.dstZ,
                            0L, 0, EMPTY_BYTES
                        ));
                    }
                }
            }

            int stagedCount = staged != null ? staged.size() : 0;
            int evictedCount = evictedDst != null ? evictedDst.size() : 0;
            List<SyncDelta> allDeltas = new ArrayList<>(stagedCount + evictedCount + upsertDeltas.size());
            if (staged != null) {
                for (int i = 0; i < stagedCount; i++) {
                    DataEntry old = staged.get(i).oldEntry;
                    if ((old.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0) {
                        PosOwnerKey srcKey = new PosOwnerKey(old.ownerModHash, old.dim, old.x, old.y, old.z);
                        if (!syncedDests.contains(srcKey)) {
                            allDeltas.add(new SyncDelta(old.ownerModHash, old.dim, old.x, old.y, old.z, 0L, 0, EMPTY_BYTES));
                        }
                    }
                }
            }
            if (evictedDst != null) {
                for (int i = 0; i < evictedCount; i++) {
                    DataEntry oe = evictedDst.get(i);
                    if ((oe.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0) {
                        PosOwnerKey dstKey = new PosOwnerKey(oe.ownerModHash, oe.dim, oe.x, oe.y, oe.z);
                        if (!syncedDests.contains(dstKey)) {
                            allDeltas.add(new SyncDelta(oe.ownerModHash, oe.dim, oe.x, oe.y, oe.z, 0L, 0, EMPTY_BYTES));
                        }
                    }
                }
            }
            allDeltas.addAll(upsertDeltas);
            return new RelocateOutcome(true, allDeltas, staged, evictedDst);
        }

        /** Reverts a prior {@link #relocateBatchWithRollback} when native dispatch could not run. */
        public synchronized void rollbackRelocate(RelocateOutcome outcome) {
            if (outcome == null || !outcome.ok) {
                return;
            }
            // 1. Remove moved entries from destinations.
            if (outcome.staged != null) {
                for (int i = 0, n = outcome.staged.size(); i < n; i++) {
                    StagedMove st = outcome.staged.get(i);
                    int dcx = st.dstX >> 4;
                    int dcz = st.dstZ >> 4;
                    ChunkBucket db = getBucket(st.dstDim, dcx, dcz);
                    if (db == null) continue;
                    long dposKey = packLocalPos(st.dstX, st.dstY, st.dstZ);
                    Long2ObjectOpenHashMap<DataEntry> owners = db.byPos.get(dposKey);
                    if (owners == null) continue;
                    DataEntry removed = owners.remove(st.oldEntry.ownerModHash);
                    if (removed != null) {
                        db.decOwnerCount(removed.ownerModHash);
                        totalEntries--;
                        adjustBytes(removed.ownerModHash, -removed.data.length);
                        pruneIfEmpty(st.dstDim, dcx, dcz, db, dposKey, owners);
                    }
                }
            }
            // 2. Restore original source entries and evicted destination entries.
            if (outcome.staged != null) {
                for (int i = 0, n = outcome.staged.size(); i < n; i++) {
                    restoreEntryLocked(outcome.staged.get(i).oldEntry);
                }
            }
            if (outcome.evictedDst != null) {
                for (int i = 0, n = outcome.evictedDst.size(); i < n; i++) {
                    restoreEntryLocked(outcome.evictedDst.get(i));
                }
            }
        }

        private void restoreEntryLocked(DataEntry e) {
            int cx = e.x >> 4;
            int cz = e.z >> 4;
            long posKey = packLocalPos(e.x, e.y, e.z);
            ChunkBucket b = getOrCreateBucket(e.dim, cx, cz);
            Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(posKey);
            if (owners == null) {
                owners = new Long2ObjectOpenHashMap<>(2);
                b.byPos.put(posKey, owners);
            }
            DataEntry prev = owners.put(e.ownerModHash, e);
            if (prev == null) {
                b.incOwnerCount(e.ownerModHash);
                totalEntries++;
                adjustBytes(e.ownerModHash, e.data.length);
            } else {
                adjustBytes(e.ownerModHash, (long) e.data.length - (long) prev.data.length);
            }
            markDimDirty(e.dim);
        }

        /** Returns a snapshot of all entries in chunk {@code (dim, cx, cz)} with {@code BLOCK_DATA_FLAG_SYNC_CLIENT} set. */
        public synchronized List<DataEntry> snapshotSyncedEntriesInChunk(int dim, int cx, int cz) {
            if (totalEntries == 0) {
                return List.of();
            }
            ChunkBucket b = getBucket(dim, cx, cz);
            if (b == null || b.entryCount == 0) {
                return List.of();
            }
            List<DataEntry> out = null;
            for (Long2ObjectOpenHashMap<DataEntry> owners : b.byPos.values()) {
                for (DataEntry e : owners.values()) {
                    if ((e.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0) {
                        if (out == null) {
                            out = new ArrayList<>();
                        }
                        out.add(e);
                    }
                }
            }
            return out != null ? out : List.of();
        }

        /**
         * Returns a snapshot of all entries with {@code BLOCK_DATA_FLAG_SYNC_CLIENT} set inside
         * inclusive block box {@code [minX..maxX] x [minY..maxY] x [minZ..maxZ]} in {@code dim}.
         */
        public synchronized List<DataEntry> snapshotSyncedEntriesInBox(
            int dim,
            int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ
        ) {
            if (totalEntries == 0 || minX > maxX || minY > maxY || minZ > maxZ) {
                return List.of();
            }
            Long2ObjectOpenHashMap<ChunkBucket> dimMap = byDim.get(dim);
            if (dimMap == null || dimMap.isEmpty()) {
                return List.of();
            }
            int minCx = minX >> 4;
            int maxCx = maxX >> 4;
            int minCz = minZ >> 4;
            int maxCz = maxZ >> 4;
            List<DataEntry> out = null;
            long chunkSpan = (long) (maxCx - minCx + 1) * (long) (maxCz - minCz + 1);
            if (chunkSpan <= dimMap.size() && chunkSpan <= 1024L) {
                for (int cx = minCx; cx <= maxCx; cx++) {
                    for (int cz = minCz; cz <= maxCz; cz++) {
                        ChunkBucket b = dimMap.get(packChunkXZ(cx, cz));
                        if (b == null || b.entryCount == 0) {
                            continue;
                        }
                        out = collectSyncedInBucketBox(b, minX, minY, minZ, maxX, maxY, maxZ, out);
                    }
                }
            } else {
                for (ChunkBucket b : dimMap.values()) {
                    if (b == null || b.entryCount == 0) {
                        continue;
                    }
                    out = collectSyncedInBucketBox(b, minX, minY, minZ, maxX, maxY, maxZ, out);
                }
            }
            return out != null ? out : List.of();
        }

        private static List<DataEntry> collectSyncedInBucketBox(
            ChunkBucket b,
            int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ,
            List<DataEntry> out
        ) {
            for (Long2ObjectOpenHashMap<DataEntry> owners : b.byPos.values()) {
                for (DataEntry e : owners.values()) {
                    if ((e.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0
                        && e.x >= minX && e.x <= maxX
                        && e.y >= minY && e.y <= maxY
                        && e.z >= minZ && e.z <= maxZ) {
                        if (out == null) {
                            out = new ArrayList<>();
                        }
                        out.add(e);
                    }
                }
            }
            return out;
        }

        /** Returns a snapshot of all entries with {@link ServerPolicyCodec#BLOCK_DATA_FLAG_SYNC_CLIENT} set. */
        public synchronized List<DataEntry> snapshotSyncedEntries() {
            if (totalEntries == 0) {
                return List.of();
            }
            List<DataEntry> out = new ArrayList<>();
            for (Long2ObjectOpenHashMap<ChunkBucket> dimMap : byDim.values()) {
                for (ChunkBucket b : dimMap.values()) {
                    for (Long2ObjectOpenHashMap<DataEntry> owners : b.byPos.values()) {
                        for (DataEntry e : owners.values()) {
                            if ((e.flags & ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT) != 0) {
                                out.add(e);
                            }
                        }
                    }
                }
            }
            return out;
        }

        /** Clears all stored entries and dirty tracking (preserves monotonic {@code nextRev}). */
        public synchronized void clearAll() {
            byDim.clear();
            ownerTotalBytes.clear();
            dirtyDims.clear();
            dimWriteGens.clear();
            totalBytes = 0L;
            totalEntries = 0;
        }

        private void adjustBytes(long ownerModHash, long delta) {
            totalBytes = Math.max(0L, totalBytes + delta);
            long cur = ownerTotalBytes.get(ownerModHash) + delta;
            if (cur <= 0L) {
                ownerTotalBytes.remove(ownerModHash);
            } else {
                ownerTotalBytes.put(ownerModHash, cur);
            }
        }

        /**
         * Atomically persists all dirty dimensions under {@code <worldDir>/marrow/block_data/dim_<dim>.mbd1}.
         * Deletes dimension files that have become empty.
         */
        public boolean saveDirtyDimensions(Path worldDir) {
            return saveDirtyDimensions(worldDir, (code, msg) -> System.err.println("[Marrow WARN] " + code + ": " + msg), null);
        }

        /**
         * Atomically persists dirty dimensions matching {@code dimFilter} (or all when {@code null})
         * under {@code <worldDir>/marrow/block_data/dim_<dim>.mbd1} using streaming I/O + CRC-32 +
         * {@code FileChannel.force(true)} outside the store lock, reporting failures to {@code warnSink}.
         */
        public boolean saveDirtyDimensions(Path worldDir, BiConsumer<String, String> warnSink) {
            return saveDirtyDimensions(worldDir, warnSink, null);
        }

        public boolean saveDirtyDimensions(
            Path worldDir,
            BiConsumer<String, String> warnSink,
            IntPredicate dimFilter
        ) {
            if (worldDir == null) {
                return true;
            }
            List<DimSaveSnapshot> snapshots;
            synchronized (this) {
                if (dirtyDims.isEmpty()) {
                    return true;
                }
                int[] dims = dirtyDims.toIntArray();
                snapshots = new ArrayList<>(dims.length);
                for (int dim : dims) {
                    if (dimFilter != null && !dimFilter.test(dim)) {
                        continue;
                    }
                    long gen = dimWriteGens.get(dim);
                    Long2ObjectOpenHashMap<ChunkBucket> dimMap = byDim.get(dim);
                    if (dimMap == null || dimMap.isEmpty()) {
                        snapshots.add(new DimSaveSnapshot(dim, gen, nextRev, List.of()));
                        continue;
                    }
                    List<DataEntry> entries = new ArrayList<>();
                    for (ChunkBucket b : dimMap.values()) {
                        for (Long2ObjectOpenHashMap<DataEntry> owners : b.byPos.values()) {
                            entries.addAll(owners.values());
                        }
                    }
                    snapshots.add(new DimSaveSnapshot(dim, gen, nextRev, entries));
                }
            }
            if (snapshots.isEmpty()) {
                return true;
            }
            Path dir = worldDir.resolve("marrow").resolve("block_data");
            boolean allOk = true;
            byte[] hdrScratch = new byte[FILE_ENTRY_HDR_BYTES];
            ByteBuffer hdrBb = ByteBuffer.wrap(hdrScratch).order(ByteOrder.LITTLE_ENDIAN);
            for (int si = 0, sn = snapshots.size(); si < sn; si++) {
                DimSaveSnapshot snap = snapshots.get(si);
                int dim = snap.dim;
                Path target = dir.resolve("dim_" + dim + ".mbd1");
                if (snap.entries.isEmpty()) {
                    try {
                        Files.deleteIfExists(target);
                        synchronized (this) {
                            if (dimWriteGens.get(dim) == snap.writeGen) {
                                dirtyDims.remove(dim);
                            }
                        }
                    } catch (IOException e) {
                        if (warnSink != null) {
                            warnSink.accept("BLOCK_DATA_SAVE_FAILED", "Failed deleting empty " + target.getFileName() + ": " + e.getMessage());
                        }
                        allOk = false;
                    }
                    continue;
                }
                long totalPayload = 0L;
                for (int i = 0, n = snap.entries.size(); i < n; i++) {
                    totalPayload += snap.entries.get(i).data.length;
                }
                long rawSize = (long) FILE_HEADER_BYTES
                    + (long) snap.entries.size() * (long) FILE_ENTRY_HDR_BYTES
                    + totalPayload
                    + (long) FILE_CRC_BYTES;
                if (rawSize > MAX_FILE_BYTES) {
                    if (warnSink != null) {
                        warnSink.accept(
                            "BLOCK_DATA_SAVE_TOO_LARGE",
                            "Skipping dim_" + dim + ".mbd1 save: " + rawSize + " B (" + snap.entries.size()
                                + " entries) exceeds MAX_FILE_BYTES=" + MAX_FILE_BYTES
                        );
                    }
                    allOk = false;
                    continue;
                }
                try {
                    Files.createDirectories(dir);
                    Path tmp = dir.resolve("dim_" + dim + ".mbd1.tmp");
                    CRC32 crc = new CRC32();
                    try (FileChannel fc = FileChannel.open(
                        tmp,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE
                    )) {
                        OutputStream bos = new BufferedOutputStream(Channels.newOutputStream(fc), 64 * 1024);
                        hdrBb.putInt(0, FILE_MAGIC);
                        hdrBb.putInt(4, FILE_VERSION);
                        hdrBb.putInt(8, dim);
                        hdrBb.putInt(12, snap.entries.size());
                        hdrBb.putLong(16, snap.nextRev);
                        bos.write(hdrScratch, 0, FILE_HEADER_BYTES);
                        crc.update(hdrScratch, 0, FILE_HEADER_BYTES);

                        for (int i = 0, n = snap.entries.size(); i < n; i++) {
                            DataEntry e = snap.entries.get(i);
                            hdrBb.putInt(0, e.x);
                            hdrBb.putInt(4, e.y);
                            hdrBb.putInt(8, e.z);
                            hdrBb.putLong(12, e.ownerModHash);
                            hdrBb.putLong(20, e.rev);
                            hdrBb.putInt(28, e.flags);
                            hdrBb.putInt(32, e.data.length);
                            bos.write(hdrScratch, 0, FILE_ENTRY_HDR_BYTES);
                            crc.update(hdrScratch, 0, FILE_ENTRY_HDR_BYTES);
                            bos.write(e.data, 0, e.data.length);
                            crc.update(e.data, 0, e.data.length);
                        }
                        hdrBb.putInt(0, (int) crc.getValue());
                        bos.write(hdrScratch, 0, FILE_CRC_BYTES);
                        bos.flush();
                        fc.force(true);
                    }
                    try {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException ex) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    synchronized (this) {
                        if (dimWriteGens.get(dim) == snap.writeGen) {
                            dirtyDims.remove(dim);
                        }
                    }
                } catch (IOException e) {
                    if (warnSink != null) {
                        warnSink.accept("BLOCK_DATA_SAVE_FAILED", "Failed saving " + target.getFileName() + ": " + e.getMessage());
                    }
                    allOk = false;
                }
            }
            return allOk;
        }

        /**
         * Clears the store and loads all {@code dim_*.mbd1} sidecar files from
         * {@code <worldDir>/marrow/block_data/}. Malformed or corrupt files are warned, backed up
         * to {@code .corrupt}, and skipped cleanly.
         */
        public synchronized int loadAllDimensions(Path worldDir) {
            return loadAllDimensions(worldDir, (code, msg) -> System.err.println("[Marrow WARN] " + code + ": " + msg));
        }

        public synchronized int loadAllDimensions(Path worldDir, BiConsumer<String, String> warnSink) {
            clearAll();
            if (worldDir == null) {
                return 0;
            }
            Path dir = worldDir.resolve("marrow").resolve("block_data");
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                return 0;
            }
            int loaded = 0;
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "dim_*.mbd1")) {
                for (Path p : ds) {
                    if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    loaded += loadDimensionFile(p, warnSink);
                }
            } catch (IOException e) {
                if (warnSink != null) {
                    warnSink.accept("BLOCK_DATA_LOAD_FAILED", "Failed scanning block_data directory: " + e.getMessage());
                }
                return loaded;
            }
            dirtyDims.clear();
            return loaded;
        }

        private static Integer parseFilenameDim(Path file) {
            String name = file.getFileName() != null ? file.getFileName().toString() : "";
            if (!name.startsWith("dim_") || !name.endsWith(".mbd1")) {
                return null;
            }
            String mid = name.substring(4, name.length() - 5);
            try {
                int parsed = Integer.parseInt(mid);
                if (!Integer.toString(parsed).equals(mid)) {
                    return null;
                }
                return parsed;
            } catch (NumberFormatException ex) {
                return null;
            }
        }

        private static void handleCorruptFile(Path file, String reason, BiConsumer<String, String> warnSink) {
            String fname = file.getFileName() != null ? file.getFileName().toString() : file.toString();
            String backupNote = "";
            try {
                Path backup = file.resolveSibling(fname + ".corrupt");
                if (!Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        Files.move(file, backup, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException ex) {
                        Files.move(file, backup);
                    }
                    backupNote = " (moved to " + backup.getFileName() + ")";
                }
            } catch (IOException ignored) {
                // Best-effort forensic backup; never fail load on backup error.
            }
            if (warnSink != null) {
                warnSink.accept("BLOCK_DATA_CORRUPT_FILE", "Skipped corrupt " + fname + ": " + reason + backupNote);
            }
        }

        private int loadDimensionFile(Path file, BiConsumer<String, String> warnSink) {
            Integer expectedDim = parseFilenameDim(file);
            if (expectedDim == null) {
                handleCorruptFile(file, "unexpected filename format", warnSink);
                return 0;
            }
            final byte[] raw;
            try {
                long sz = Files.size(file);
                if (sz < FILE_HEADER_BYTES + FILE_CRC_BYTES || sz > MAX_FILE_BYTES) {
                    handleCorruptFile(file, "invalid size " + sz, warnSink);
                    return 0;
                }
                raw = Files.readAllBytes(file);
            } catch (IOException e) {
                if (warnSink != null) {
                    warnSink.accept("BLOCK_DATA_LOAD_FAILED", "Failed reading " + file.getFileName() + ": " + e.getMessage());
                }
                return 0;
            }
            if (raw.length < FILE_HEADER_BYTES + FILE_CRC_BYTES) {
                handleCorruptFile(file, "truncated header", warnSink);
                return 0;
            }
            ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            int magic = bb.getInt(0);
            int version = bb.getInt(4);
            if (magic != FILE_MAGIC || version != FILE_VERSION) {
                handleCorruptFile(file, "bad magic/version (0x" + Integer.toHexString(magic) + "/v" + version + ")", warnSink);
                return 0;
            }
            int bodyLen = raw.length - FILE_CRC_BYTES;
            CRC32 crc = new CRC32();
            crc.update(raw, 0, bodyLen);
            if (bb.getInt(bodyLen) != (int) crc.getValue()) {
                handleCorruptFile(file, "CRC-32 mismatch", warnSink);
                return 0;
            }
            int dim = bb.getInt(8);
            if (dim != expectedDim.intValue()) {
                handleCorruptFile(file, "header dim=" + dim + " does not match filename dim=" + expectedDim, warnSink);
                return 0;
            }
            int count = bb.getInt(12);
            long fileNextRev = bb.getLong(16);
            if (count < 0) {
                handleCorruptFile(file, "negative entry count " + count, warnSink);
                return 0;
            }
            // Pre-validate framing and exact EOF (reject truncated entries and trailing garbage bytes)
            // before mutating the store so corrupt files never partially load.
            int scanOff = FILE_HEADER_BYTES;
            for (int i = 0; i < count; i++) {
                if (scanOff > bodyLen - FILE_ENTRY_HDR_BYTES) {
                    handleCorruptFile(file, "truncated entry header at index " + i, warnSink);
                    return 0;
                }
                int dlen = bb.getInt(scanOff + 32);
                scanOff += FILE_ENTRY_HDR_BYTES;
                if (dlen <= 0 || dlen > ServerPolicyCodec.BLOCK_DATA_MAX_BYTES || scanOff > bodyLen - dlen) {
                    handleCorruptFile(file, "invalid payload length " + dlen + " at index " + i, warnSink);
                    return 0;
                }
                scanOff += dlen;
            }
            if (scanOff != bodyLen) {
                handleCorruptFile(file, "unexpected trailing bytes (" + (bodyLen - scanOff) + " B)", warnSink);
                return 0;
            }

            if (Long.compareUnsigned(fileNextRev, nextRev) > 0) {
                nextRev = fileNextRev;
            }
            int off = FILE_HEADER_BYTES;
            int loaded = 0;
            for (int i = 0; i < count; i++) {
                int x = bb.getInt(off);
                int y = bb.getInt(off + 4);
                int z = bb.getInt(off + 8);
                long ownerModHash = bb.getLong(off + 12);
                long rev = bb.getLong(off + 20);
                int flags = bb.getInt(off + 28);
                int dlen = bb.getInt(off + 32);
                off += FILE_ENTRY_HDR_BYTES;
                byte[] payload = Arrays.copyOfRange(raw, off, off + dlen);
                off += dlen;
                if (ownerModHash == 0L
                    || !ServerPolicyCodec.isValidBlockRelocateCoords(x, y, z)
                    || (flags & ~ServerPolicyCodec.BLOCK_DATA_FLAGS_MASK) != 0) {
                    continue;
                }
                int cx = x >> 4;
                int cz = z >> 4;
                long posKey = packLocalPos(x, y, z);
                ChunkBucket existing = getBucket(dim, cx, cz);
                Long2ObjectOpenHashMap<DataEntry> existingOwners = existing != null ? existing.byPos.get(posKey) : null;
                DataEntry existingPrev = existingOwners != null ? existingOwners.get(ownerModHash) : null;
                if (!canInsertOrReplace(existing, ownerModHash, existingPrev, dlen)) {
                    continue;
                }
                ChunkBucket b = existing != null ? existing : getOrCreateBucket(dim, cx, cz);
                Long2ObjectOpenHashMap<DataEntry> owners = b.byPos.get(posKey);
                if (owners == null) {
                    owners = new Long2ObjectOpenHashMap<>(2);
                    b.byPos.put(posKey, owners);
                }
                long useRev = rev == 0L ? allocRev() : rev;
                if (Long.compareUnsigned(useRev, nextRev) >= 0) {
                    nextRev = (useRev == -1L) ? 1L : (useRev + 1L);
                }
                DataEntry prev = owners.put(ownerModHash, new DataEntry(ownerModHash, dim, x, y, z, useRev, flags, payload));
                if (prev == null) {
                    b.incOwnerCount(ownerModHash);
                    totalEntries++;
                    adjustBytes(ownerModHash, dlen);
                } else {
                    adjustBytes(ownerModHash, (long) dlen - (long) prev.data.length);
                }
                loaded++;
            }
            return loaded;
        }
    }

    /** Authoritative server-side engine-managed per-block data store (256 MiB / 1M entry global cap). */
    public static final Store SERVER = new Store(
        ServerPolicyCodec.BLOCK_DATA_MAX_TOTAL_BYTES,
        ServerPolicyCodec.BLOCK_DATA_MAX_TOTAL_ENTRIES
    );
    /** Client-side mirrored per-block data store synced via {@link HostCallCodec#MBS1_BLOCK_DATA_SET} / {@link HostCallCodec#MBS1_BLOCK_DATA_BATCH} (64 MiB / 262k entry cap). */
    public static final Store CLIENT = new Store(
        ServerPolicyCodec.BLOCK_DATA_MAX_CLIENT_TOTAL_BYTES,
        ServerPolicyCodec.BLOCK_DATA_MAX_CLIENT_TOTAL_ENTRIES
    );

    private Mc264BlockData() {}

    // -----------------------------------------------------------------------
    // MBS1 S2C encoding & client decoding
    // -----------------------------------------------------------------------

    /** Encodes a {@link HostCallCodec#MBS1_BLOCK_DATA_SET} S2C frame ({@code 48 B} header + payload). */
    public static byte[] encodeMbs1Set(
        int dim,
        int x,
        int y,
        int z,
        long ownerModHash,
        long rev,
        int flags,
        byte[] data
    ) {
        int dlen = data != null ? data.length : 0;
        byte[] b = new byte[HostCallCodec.MBS1_BLOCK_DATA_SET_HDR_BYTES + dlen];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(b, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(b, 6, HostCallCodec.MBS1_BLOCK_DATA_SET);
        HostCallCodec.putLe32(b, 8, dim);
        HostCallCodec.putLe32(b, 12, x);
        HostCallCodec.putLe32(b, 16, y);
        HostCallCodec.putLe32(b, 20, z);
        HostCallCodec.putLe64(b, 24, ownerModHash);
        HostCallCodec.putLe64(b, 32, rev);
        HostCallCodec.putLe32(b, 40, flags);
        HostCallCodec.putLe32(b, 44, dlen);
        if (dlen > 0) {
            System.arraycopy(data, 0, b, HostCallCodec.MBS1_BLOCK_DATA_SET_HDR_BYTES, dlen);
        }
        return b;
    }

    /** Encodes a {@link HostCallCodec#MBS1_BLOCK_DATA_BATCH} S2C frame for {@code entries[start..end)}. */
    public static byte[] encodeMbs1Batch(List<DataEntry> entries, int start, int end) {
        int count = end - start;
        int totalBytes = HostCallCodec.MBS1_BLOCK_DATA_BATCH_HDR_BYTES;
        for (int i = start; i < end; i++) {
            DataEntry e = entries.get(i);
            totalBytes += HostCallCodec.MBS1_BLOCK_DATA_BATCH_ENTRY_HDR_BYTES + (e.data != null ? e.data.length : 0);
        }
        byte[] b = new byte[totalBytes];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(b, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(b, 6, HostCallCodec.MBS1_BLOCK_DATA_BATCH);
        HostCallCodec.putLe32(b, 8, count);
        int off = HostCallCodec.MBS1_BLOCK_DATA_BATCH_HDR_BYTES;
        for (int i = start; i < end; i++) {
            DataEntry e = entries.get(i);
            int dlen = e.data != null ? e.data.length : 0;
            HostCallCodec.putLe32(b, off, e.dim);
            HostCallCodec.putLe32(b, off + 4, e.x);
            HostCallCodec.putLe32(b, off + 8, e.y);
            HostCallCodec.putLe32(b, off + 12, e.z);
            HostCallCodec.putLe64(b, off + 16, e.ownerModHash);
            HostCallCodec.putLe64(b, off + 24, e.rev);
            HostCallCodec.putLe32(b, off + 32, e.flags);
            HostCallCodec.putLe32(b, off + 36, dlen);
            off += HostCallCodec.MBS1_BLOCK_DATA_BATCH_ENTRY_HDR_BYTES;
            if (dlen > 0) {
                System.arraycopy(e.data, 0, b, off, dlen);
                off += dlen;
            }
        }
        return b;
    }

    /** Applies an inbound {@link HostCallCodec#MBS1_BLOCK_DATA_SET} frame to {@link #CLIENT}. */
    public static boolean applyRemoteSetFrame(byte[] data) {
        if (data == null || data.length < HostCallCodec.MBS1_BLOCK_DATA_SET_HDR_BYTES) {
            return false;
        }
        int dim = HostCallCodec.getLe32(data, 8);
        int x = HostCallCodec.getLe32(data, 12);
        int y = HostCallCodec.getLe32(data, 16);
        int z = HostCallCodec.getLe32(data, 20);
        long ownerModHash = HostCallCodec.getLe64(data, 24);
        long rev = HostCallCodec.getLe64(data, 32);
        int flags = HostCallCodec.getLe32(data, 40);
        int dlen = HostCallCodec.getLe32(data, 44);
        if (ownerModHash == 0L
            || dlen < 0
            || dlen > ServerPolicyCodec.BLOCK_DATA_MAX_BYTES
            || data.length != HostCallCodec.MBS1_BLOCK_DATA_SET_HDR_BYTES + dlen
            || (flags & ~ServerPolicyCodec.BLOCK_DATA_FLAGS_MASK) != 0) {
            return false;
        }
        byte[] payload = dlen == 0
            ? EMPTY_BYTES
            : Arrays.copyOfRange(data, HostCallCodec.MBS1_BLOCK_DATA_SET_HDR_BYTES, data.length);
        return CLIENT.applyClientMirror(ownerModHash, dim, x, y, z, rev, flags, payload);
    }

    /** Applies an inbound {@link HostCallCodec#MBS1_BLOCK_DATA_BATCH} frame to {@link #CLIENT}. */
    public static boolean applyRemoteBatchFrame(byte[] data) {
        if (data == null || data.length < HostCallCodec.MBS1_BLOCK_DATA_BATCH_HDR_BYTES) {
            return false;
        }
        int count = HostCallCodec.getLe32(data, 8);
        if (count <= 0 || count > ServerPolicyCodec.BLOCK_DATA_MAX_ENTRIES_PER_CHUNK) {
            return false;
        }
        // Validate full framing before mutating CLIENT.
        int scan = HostCallCodec.MBS1_BLOCK_DATA_BATCH_HDR_BYTES;
        for (int i = 0; i < count; i++) {
            if (scan > data.length - HostCallCodec.MBS1_BLOCK_DATA_BATCH_ENTRY_HDR_BYTES) {
                return false;
            }
            int dlen = HostCallCodec.getLe32(data, scan + 36);
            scan += HostCallCodec.MBS1_BLOCK_DATA_BATCH_ENTRY_HDR_BYTES;
            if (dlen < 0 || dlen > ServerPolicyCodec.BLOCK_DATA_MAX_BYTES || scan > data.length - dlen) {
                return false;
            }
            scan += dlen;
        }
        if (scan != data.length) {
            return false;
        }
        int off = HostCallCodec.MBS1_BLOCK_DATA_BATCH_HDR_BYTES;
        boolean allApplied = true;
        for (int i = 0; i < count; i++) {
            int dim = HostCallCodec.getLe32(data, off);
            int x = HostCallCodec.getLe32(data, off + 4);
            int y = HostCallCodec.getLe32(data, off + 8);
            int z = HostCallCodec.getLe32(data, off + 12);
            long ownerModHash = HostCallCodec.getLe64(data, off + 16);
            long rev = HostCallCodec.getLe64(data, off + 24);
            int flags = HostCallCodec.getLe32(data, off + 32);
            int dlen = HostCallCodec.getLe32(data, off + 36);
            off += HostCallCodec.MBS1_BLOCK_DATA_BATCH_ENTRY_HDR_BYTES;
            byte[] payload = dlen == 0 ? EMPTY_BYTES : Arrays.copyOfRange(data, off, off + dlen);
            off += dlen;
            if (!CLIENT.applyClientMirror(ownerModHash, dim, x, y, z, rev, flags, payload)) {
                allApplied = false;
            }
        }
        return allApplied;
    }

    /** Applies an inbound {@link HostCallCodec#MBS1_BLOCK_DATA_CLEAR_ALL} frame ({@code 8 B}) to {@link #CLIENT}. */
    public static boolean applyRemoteClearAllFrame(byte[] data) {
        if (data == null || data.length != 8) {
            return false;
        }
        CLIENT.clearAll();
        return true;
    }

    // -----------------------------------------------------------------------
    // Lifecycle, break cleanup, relocation sync, and tracking delivery
    // -----------------------------------------------------------------------

    static void onWorldLoad(Path worldDir) {
        SERVER.loadAllDimensions(worldDir);
    }

    static void onWorldLoad(Mc264Adapter ad, Path worldDir) {
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt != null) {
            SERVER.loadAllDimensions(worldDir, (code, msg) -> rt.diagnostics().warn(code, msg));
        } else {
            SERVER.loadAllDimensions(worldDir);
        }
    }

    static void onWorldSave(Path worldDir) {
        SERVER.saveDirtyDimensions(worldDir);
    }

    static void onWorldSave(Mc264Adapter ad, Path worldDir) {
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        IntPredicate dimFilter = ad != null
            ? dim -> {
                ServerLevel lvl = ad.levelForDim(dim);
                return lvl == null || !lvl.noSave;
            }
            : null;
        if (rt != null) {
            SERVER.saveDirtyDimensions(worldDir, (code, msg) -> rt.diagnostics().warn(code, msg), dimFilter);
        } else {
            SERVER.saveDirtyDimensions(worldDir, null, dimFilter);
        }
    }

    static void clearRemoteClient() {
        CLIENT.clearAll();
    }

    static void clearAll() {
        SERVER.clearAll();
        CLIENT.clearAll();
    }

    static void syncDeltaToTrackers(Mc264Adapter ad, SyncDelta delta) {
        if (delta == null || ad == null) {
            return;
        }
        MinecraftServer srv = ad.server();
        if (srv != null && !srv.isDedicatedServer()) {
            CLIENT.applyClientMirror(
                delta.ownerModHash, delta.dim, delta.x, delta.y, delta.z,
                delta.rev, delta.flags, delta.data
            );
        }
        byte[] frame = encodeMbs1Set(
            delta.dim, delta.x, delta.y, delta.z,
            delta.ownerModHash, delta.rev, delta.flags, delta.data
        );
        ad.sendS2cBlockSyncTracking(delta.dim, delta.x >> 4, delta.z >> 4, frame);
    }

    /**
     * Applies {@code deltas} to {@link #CLIENT} in integrated singleplayer and delivers them to
     * verified remote Marrow players tracking each affected chunk (directly or via posed spaces)
     * in bounded {@link HostCallCodec#MBS1_BLOCK_DATA_BATCH} frames.
     */
    static void syncDeltasToTrackersBatched(Mc264Adapter ad, List<SyncDelta> deltas) {
        if (ad == null || deltas == null || deltas.isEmpty()) {
            return;
        }
        if (deltas.size() == 1) {
            syncDeltaToTrackers(ad, deltas.get(0));
            return;
        }
        MinecraftServer srv = ad.server();
        if (srv != null && !srv.isDedicatedServer()) {
            for (int i = 0, n = deltas.size(); i < n; i++) {
                SyncDelta d = deltas.get(i);
                CLIENT.applyClientMirror(
                    d.ownerModHash, d.dim, d.x, d.y, d.z, d.rev, d.flags, d.data
                );
            }
        }
        if (srv == null || !Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            return;
        }
        HashMap<DimChunkKey, List<DataEntry>> byChunk = new HashMap<>();
        for (int i = 0, n = deltas.size(); i < n; i++) {
            SyncDelta d = deltas.get(i);
            DimChunkKey ck = new DimChunkKey(d.dim, (((long) (d.x >> 4)) << 32) | ((d.z >> 4) & 0xFFFF_FFFFL));
            byChunk.computeIfAbsent(ck, ignored -> new ArrayList<>(4)).add(
                new DataEntry(d.ownerModHash, d.dim, d.x, d.y, d.z, d.rev, d.flags, d.data)
            );
        }
        HashMap<ServerPlayer, ArrayList<DataEntry>> perPlayer = new HashMap<>();
        ArrayList<ServerPlayer> chunkTrackers = new ArrayList<>(8);
        IntOpenHashSet dedup = new IntOpenHashSet(8);
        for (java.util.Map.Entry<DimChunkKey, List<DataEntry>> ce : byChunk.entrySet()) {
            DimChunkKey ck = ce.getKey();
            ad.collectRemoteBlockSyncTrackers(ck.dim, (int) (ck.chunkXZ >> 32), (int) ck.chunkXZ, chunkTrackers, dedup);
            if (chunkTrackers.isEmpty()) {
                continue;
            }
            List<DataEntry> chunkEntries = ce.getValue();
            for (int p = 0, pn = chunkTrackers.size(); p < pn; p++) {
                ServerPlayer sp = chunkTrackers.get(p);
                perPlayer.computeIfAbsent(sp, ignored -> new ArrayList<>(chunkEntries.size()))
                    .addAll(chunkEntries);
            }
        }
        if (perPlayer.isEmpty()) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        for (java.util.Map.Entry<ServerPlayer, ArrayList<DataEntry>> pe : perPlayer.entrySet()) {
            sendBatchedToPlayer(pe.getKey(), pe.getValue(), rt, "block_relocate");
        }
    }

    /** Cleans up all owners' {@code block_data} on a non-relocating block removal and syncs deletions. */
    static void onBlockRemoved(Mc264Adapter ad, int dim, int x, int y, int z) {
        if (ad == null || SERVER.isEmpty()) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt != null && (rt.isInBlockRelocating() || rt.isInBlockPlaceRollback())) {
            return;
        }
        List<SyncDelta> deltas = SERVER.removeAt(dim, x, y, z);
        for (int i = 0, n = deltas.size(); i < n; i++) {
            syncDeltaToTrackers(ad, deltas.get(i));
        }
    }

    /**
     * Cleans up only pre-existing {@code block_data} entries whose {@code (ownerModHash, rev)}
     * still matches {@code expectedOwnerRevs}, preserving any newer data written during
     * {@code on_block_place}.
     */
    static void onBlockRemovedMatchingRevs(
        Mc264Adapter ad, int dim, int x, int y, int z, long[] expectedOwnerRevs
    ) {
        if (ad == null || SERVER.isEmpty() || expectedOwnerRevs == null || expectedOwnerRevs.length < 2) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt != null && (rt.isInBlockRelocating() || rt.isInBlockPlaceRollback())) {
            return;
        }
        List<SyncDelta> deltas = SERVER.removeAtMatchingRevs(dim, x, y, z, expectedOwnerRevs);
        for (int i = 0, n = deltas.size(); i < n; i++) {
            syncDeltaToTrackers(ad, deltas.get(i));
        }
    }

    /** Atomically migrates {@link #SERVER} entries for a relocation batch and emits tracking deltas. */
    static void relocateBatchAndSync(Mc264Adapter ad, List<Move> moves) {
        if (SERVER.isEmpty() || moves == null || moves.isEmpty()) {
            return;
        }
        List<SyncDelta> deltas = SERVER.relocateBatch(moves);
        for (int i = 0, n = deltas.size(); i < n; i++) {
            syncDeltaToTrackers(ad, deltas.get(i));
        }
    }

    /**
     * Collects all {@code BLOCK_DATA_FLAG_SYNC_CLIENT} entries relevant when a player starts
     * watching chunk {@code (worldDim, cx, cz)}: both direct entries in that chunk and entries
     * inside any posed space whose world-space AABB overlaps {@code (worldDim, cx, cz)}.
     */
    static List<DataEntry> collectSyncedEntriesForChunkWatch(
        Store store,
        Mc264PosedSpaceRegistry.Registry spaceReg,
        int worldDim,
        int cx,
        int cz
    ) {
        if (store == null || store.isEmpty()) {
            return List.of();
        }
        List<DataEntry> direct = store.snapshotSyncedEntriesInChunk(worldDim, cx, cz);
        if (spaceReg == null || spaceReg.activeSpaceCount() == 0) {
            return direct;
        }
        List<DataEntry> combined = null;
        HashSet<PosOwnerKey> seenVirtual = null;
        int matchedSpaces = 0;
        Mc264PosedSpaceRegistry.PosedSpace[] snap = spaceReg.snapshotAll();
        for (int i = 0; i < snap.length; i++) {
            Mc264PosedSpaceRegistry.PosedSpace sp = snap[i];
            if (sp.worldDim != worldDim) {
                continue;
            }
            long minCx = ((long) Math.floor(sp.worldMinX)) >> 4;
            long maxCx = ((long) Math.floor(sp.worldMaxX)) >> 4;
            long minCz = ((long) Math.floor(sp.worldMinZ)) >> 4;
            long maxCz = ((long) Math.floor(sp.worldMaxZ)) >> 4;
            if (cx < minCx || cx > maxCx || cz < minCz || cz > maxCz) {
                continue;
            }
            List<DataEntry> virtualEntries = store.snapshotSyncedEntriesInBox(
                sp.srcDim, sp.minX, sp.minY, sp.minZ, sp.maxX, sp.maxY, sp.maxZ
            );
            if (virtualEntries.isEmpty()) {
                continue;
            }
            matchedSpaces++;
            if (combined == null) {
                combined = new ArrayList<>(direct.size() + virtualEntries.size());
                combined.addAll(direct);
            } else if (matchedSpaces == 2 && seenVirtual == null) {
                seenVirtual = new HashSet<>(combined.size() + virtualEntries.size());
                for (int ci = 0, cn = combined.size(); ci < cn; ci++) {
                    DataEntry ce = combined.get(ci);
                    seenVirtual.add(new PosOwnerKey(ce.ownerModHash, ce.dim, ce.x, ce.y, ce.z));
                }
            }
            for (int vi = 0, vn = virtualEntries.size(); vi < vn; vi++) {
                DataEntry ve = virtualEntries.get(vi);
                if (ve.dim == worldDim && (ve.x >> 4) == cx && (ve.z >> 4) == cz) {
                    continue;
                }
                if (seenVirtual != null && !seenVirtual.add(new PosOwnerKey(ve.ownerModHash, ve.dim, ve.x, ve.y, ve.z))) {
                    continue;
                }
                combined.add(ve);
            }
        }
        return combined != null ? combined : direct;
    }

    /** Sends {@code entries} to a verified remote Marrow player in bounded {@link HostCallCodec#MBS1_BLOCK_DATA_BATCH} frames. */
    private static void sendBatchedToPlayer(
        ServerPlayer player,
        List<DataEntry> entries,
        HostCoreRuntime rt,
        String context
    ) {
        if (player == null || player.connection == null || entries == null || entries.isEmpty()) {
            return;
        }
        int totalSentBytes = 0;
        int i = 0;
        int n = entries.size();
        while (i < n) {
            int start = i;
            int batchBytes = HostCallCodec.MBS1_BLOCK_DATA_BATCH_HDR_BYTES;
            while (i < n) {
                DataEntry e = entries.get(i);
                int entryBytes = HostCallCodec.MBS1_BLOCK_DATA_BATCH_ENTRY_HDR_BYTES + (e.data != null ? e.data.length : 0);
                if (totalSentBytes + entryBytes > ServerPolicyCodec.BLOCK_DATA_MAX_SYNC_BYTES_PER_CHUNK) {
                    if (rt != null) {
                        rt.diagnostics().warn(
                            "BLOCK_DATA_SYNC_CAP",
                            "Capped " + context + " sync at " + ServerPolicyCodec.BLOCK_DATA_MAX_SYNC_BYTES_PER_CHUNK
                                + " B (" + (n - i) + " entries omitted)"
                        );
                    }
                    n = i;
                    break;
                }
                if (i > start && batchBytes + entryBytes > BATCH_FRAME_TARGET_BYTES) {
                    break;
                }
                batchBytes += entryBytes;
                totalSentBytes += entryBytes;
                i++;
            }
            if (i > start) {
                byte[] frame = (i - start == 1)
                    ? encodeMbs1Set(
                        entries.get(start).dim, entries.get(start).x, entries.get(start).y, entries.get(start).z,
                        entries.get(start).ownerModHash, entries.get(start).rev, entries.get(start).flags, entries.get(start).data
                    )
                    : encodeMbs1Batch(entries, start, i);
                player.connection.send(new ClientboundCustomPayloadPacket(
                    new MarrowPayload(MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC), frame)
                ));
            }
        }
    }

    /**
     * Syncs {@code BLOCK_DATA_FLAG_SYNC_CLIENT} entries in chunk {@code (worldDim, cx, cz)} (and
     * any posed spaces whose world AABB overlaps that chunk) to a player starting to watch it.
     * Re-mirrors into {@link #CLIENT} for the integrated singleplayer owner (recovering from client
     * chunk-unload eviction) and sends bounded batched frames only to verified remote Marrow clients.
     */
    static void syncChunkToPlayer(Mc264Adapter ad, ServerPlayer player, int worldDim, int cx, int cz) {
        if (ad == null || player == null || player.connection == null || SERVER.isEmpty()) {
            return;
        }
        MinecraftServer srv = ad.server();
        boolean singleplayerOwner = srv != null && !srv.isDedicatedServer() && srv.isSingleplayerOwner(player.nameAndId());
        if (!singleplayerOwner && !ad.isVerifiedMarrowClient(player)) {
            return;
        }
        List<DataEntry> entries = collectSyncedEntriesForChunkWatch(
            SERVER, Mc264PosedSpaceRegistry.SERVER, worldDim, cx, cz
        );
        if (entries.isEmpty()) {
            return;
        }
        if (singleplayerOwner) {
            for (int i = 0, n = entries.size(); i < n; i++) {
                DataEntry e = entries.get(i);
                CLIENT.applyClientMirror(e.ownerModHash, e.dim, e.x, e.y, e.z, e.rev, e.flags, e.data);
            }
            return;
        }
        sendBatchedToPlayer(player, entries, ad.runtime(), "chunk (" + worldDim + "," + cx + "," + cz + ")");
    }

    /**
     * Syncs all currently tracked chunks for a newly verified remote Marrow client right after
     * {@code MHS1} handshake succeeds (covers spawn chunks watched before the handshake arrived).
     */
    static void syncTrackedChunksOnHandshake(Mc264Adapter ad, ServerPlayer player) {
        if (ad == null || player == null || player.connection == null || SERVER.isEmpty()) {
            return;
        }
        ServerLevel lvl = player.level();
        if (lvl == null) {
            return;
        }
        ChunkTrackingView view = player.getChunkTrackingView();
        if (view == null) {
            return;
        }
        int dim = Mc264Adapter.dimensionId(lvl);
        view.forEach(cp -> syncChunkToPlayer(ad, player, dim, cp.x(), cp.z()));
    }

    /**
     * Evicts client-mirrored {@code block_data} entries for unloaded chunk {@code (dim, cx, cz)}
     * unless an active client posed space overlaps that source chunk. O(1) skip when empty.
     */
    static void onClientChunkUnloaded(int dim, int cx, int cz) {
        if (CLIENT.isEmpty()) {
            return;
        }
        if (isChunkCoveredByClientPosedSpace(dim, cx, cz)) {
            return;
        }
        CLIENT.evictChunk(dim, cx, cz);
    }

    private static boolean isChunkCoveredByClientPosedSpace(int dim, int cx, int cz) {
        if (Mc264PosedSpaceRegistry.CLIENT.activeSpaceCount() == 0) {
            return false;
        }
        Mc264PosedSpaceRegistry.PosedSpace[] snap = Mc264PosedSpaceRegistry.CLIENT.snapshotAll();
        for (int i = 0; i < snap.length; i++) {
            Mc264PosedSpaceRegistry.PosedSpace sp = snap[i];
            if (sp.srcDim == dim
                && (sp.minX >> 4) <= cx && cx <= (sp.maxX >> 4)
                && (sp.minZ >> 4) <= cz && cz <= (sp.maxZ >> 4)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Evicts retained {@link #CLIENT} source chunks belonging to a freed posed space unless
     * still covered by another active client posed space or loaded in the live client {@link Level}.
     * Marshals onto the client thread when invoked from the integrated server thread.
     */
    static void onClientPosedSpaceFreed(Mc264Adapter ad, Mc264PosedSpaceRegistry.PosedSpace freed) {
        if (freed == null || CLIENT.isEmpty()) {
            return;
        }
        if (ad != null) {
            ad.runOnClientThread(() -> evictFreedPosedSpaceChunks(ad, freed));
        } else {
            evictFreedPosedSpaceChunks(null, freed);
        }
    }

    private static void evictFreedPosedSpaceChunks(Mc264Adapter ad, Mc264PosedSpaceRegistry.PosedSpace freed) {
        if (freed == null || CLIENT.isEmpty()) {
            return;
        }
        int dim = freed.srcDim;
        long[] candidateChunks = CLIENT.snapshotChunkKeysInBox(
            dim, freed.minX >> 4, freed.maxX >> 4, freed.minZ >> 4, freed.maxZ >> 4
        );
        if (candidateChunks.length == 0) {
            return;
        }
        Level cliLevel = ad != null ? ad.clientLevel() : null;
        int cliDim = cliLevel != null ? Mc264Adapter.dimensionId(cliLevel) : Integer.MIN_VALUE;
        for (int i = 0; i < candidateChunks.length; i++) {
            long ck = candidateChunks[i];
            int cx = (int) (ck >> 32);
            int cz = (int) ck;
            if (isChunkCoveredByClientPosedSpace(dim, cx, cz)) {
                continue;
            }
            if (cliLevel != null && cliDim == dim && cliLevel.hasChunk(cx, cz)) {
                continue;
            }
            CLIENT.evictChunk(dim, cx, cz);
        }
    }

    /**
     * Syncs pre-existing {@code BLOCK_DATA_FLAG_SYNC_CLIENT} entries inside {@code sp}'s source
     * box to verified remote Marrow players currently tracking {@code sp}'s world chunk bounds.
     */
    static void syncPosedSpaceToRemotePlayers(Mc264Adapter ad, Mc264PosedSpaceRegistry.PosedSpace sp) {
        if (ad == null || sp == null || SERVER.isEmpty()) {
            return;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            return;
        }
        ServerLevel worldLevel = ad.levelForDim(sp.worldDim);
        if (worldLevel == null) {
            return;
        }
        List<DataEntry> entries = SERVER.snapshotSyncedEntriesInBox(
            sp.srcDim, sp.minX, sp.minY, sp.minZ, sp.maxX, sp.maxY, sp.maxZ
        );
        if (entries.isEmpty()) {
            return;
        }
        long minWcx = sp.worldMinChunkXLong();
        long maxWcx = sp.worldMaxChunkXLong();
        long minWcz = sp.worldMinChunkZLong();
        long maxWcz = sp.worldMaxChunkZLong();
        boolean dedicated = ad.runtime().isDedicatedServer();
        List<ServerPlayer> players = worldLevel.players();
        for (int p = 0, pn = players.size(); p < pn; p++) {
            ServerPlayer player = players.get(p);
            if (player == null || player.connection == null) {
                continue;
            }
            if (!dedicated && srv.isSingleplayerOwner(player.nameAndId())) {
                continue;
            }
            if (!ad.isVerifiedMarrowClient(player)) {
                continue;
            }
            if (!Mc264Adapter.isPlayerTrackingAnyChunkInRange(worldLevel, player, minWcx, maxWcx, minWcz, maxWcz)) {
                continue;
            }
            sendBatchedToPlayer(player, entries, ad.runtime(), "posed space " + sp.spaceId);
        }
    }

    /**
     * Populates the shared-JVM client mirror for the integrated singleplayer owner on join.
     * Remote multiplayer players receive {@code block_data} strictly on chunk watch
     * ({@link #syncChunkToPlayer}), post-handshake tracked-chunk catchup, and posed-space upsert
     * ({@link #syncPosedSpaceToRemotePlayers}).
     */
    static void syncAllToPlayer(Mc264Adapter ad, ServerPlayer player) {
        if (ad == null || player == null || player.connection == null || SERVER.isEmpty()) {
            return;
        }
        MinecraftServer srv = ad.server();
        boolean integratedOwner = srv != null && !srv.isDedicatedServer() && srv.isSingleplayerOwner(player.nameAndId());
        if (!integratedOwner) {
            return;
        }
        List<DataEntry> snap = SERVER.snapshotSyncedEntries();
        for (int i = 0, n = snap.size(); i < n; i++) {
            DataEntry e = snap.get(i);
            CLIENT.applyClientMirror(e.ownerModHash, e.dim, e.x, e.y, e.z, e.rev, e.flags, e.data);
        }
    }

    // -----------------------------------------------------------------------
    // ServerPolicyCodec host-call handlers (998..1000)
    // -----------------------------------------------------------------------

    static int hcSetBlockData(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen < ServerPolicyCodec.BLOCK_DATA_SET_HC_HDR_BYTES || in.length < inLen) {
            out[0] = 0;
            return 1;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null
            || !srv.isSameThread()
            || ad.isServerStoppingOrStopped()
            || Mc264StagedChunkGen.isInChunkGen(ad)) {
            out[0] = 0;
            return 1;
        }
        long ownerModHash = HostCallCodec.getLe64(in, 0);
        int dim = HostCallCodec.getLe32(in, 8);
        int x = HostCallCodec.getLe32(in, 12);
        int y = HostCallCodec.getLe32(in, 16);
        int z = HostCallCodec.getLe32(in, 20);
        int flags = HostCallCodec.getLe32(in, 24);
        int dlen = HostCallCodec.getLe32(in, 28);
        if (dlen < 0
            || dlen > ServerPolicyCodec.BLOCK_DATA_MAX_BYTES
            || inLen != ServerPolicyCodec.BLOCK_DATA_SET_HC_HDR_BYTES + dlen) {
            out[0] = 0;
            return 1;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            out[0] = 0;
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos) || !lvl.hasChunk(x >> 4, z >> 4)) {
            out[0] = 0;
            return 1;
        }
        byte[] payload = dlen == 0
            ? EMPTY_BYTES
            : Arrays.copyOfRange(in, ServerPolicyCodec.BLOCK_DATA_SET_HC_HDR_BYTES, inLen);
        SetOutcome res = SERVER.set(ownerModHash, dim, x, y, z, payload, flags);
        if (res.ok && res.syncDelta != null) {
            syncDeltaToTrackers(ad, res.syncDelta);
        }
        out[0] = (byte) (res.ok ? 1 : 0);
        return 1;
    }

    static int hcGetBlockData(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < ServerPolicyCodec.BLOCK_DATA_GET_RESP_HDR_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != ServerPolicyCodec.BLOCK_DATA_GET_HC_REQ_BYTES || in.length < inLen) {
            HostCallCodec.putLe64(out, 0, -1L);
            return ServerPolicyCodec.BLOCK_DATA_GET_RESP_HDR_BYTES;
        }
        long ownerModHash = HostCallCodec.getLe64(in, 0);
        int dim = HostCallCodec.getLe32(in, 8);
        int x = HostCallCodec.getLe32(in, 12);
        int y = HostCallCodec.getLe32(in, 16);
        int z = HostCallCodec.getLe32(in, 20);
        int maxBytes = HostCallCodec.getLe32(in, 24);
        boolean isServer = in[28] != 0;
        int avail = Math.min(Math.max(0, maxBytes), outCap - ServerPolicyCodec.BLOCK_DATA_GET_RESP_HDR_BYTES);
        Store store = isServer ? SERVER : CLIENT;
        long status = store.get(
            ownerModHash, dim, x, y, z,
            out, ServerPolicyCodec.BLOCK_DATA_GET_RESP_HDR_BYTES, avail
        );
        HostCallCodec.putLe64(out, 0, status);
        if (status > 0L && status <= avail) {
            return ServerPolicyCodec.BLOCK_DATA_GET_RESP_HDR_BYTES + (int) status;
        }
        return ServerPolicyCodec.BLOCK_DATA_GET_RESP_HDR_BYTES;
    }

    static int hcGetBlockDataRev(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 8 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != ServerPolicyCodec.BLOCK_DATA_REV_HC_REQ_BYTES || in.length < inLen) {
            HostCallCodec.putLe64(out, 0, 0L);
            return 8;
        }
        long ownerModHash = HostCallCodec.getLe64(in, 0);
        int dim = HostCallCodec.getLe32(in, 8);
        int x = HostCallCodec.getLe32(in, 12);
        int y = HostCallCodec.getLe32(in, 16);
        int z = HostCallCodec.getLe32(in, 20);
        boolean isServer = in[24] != 0;
        Store store = isServer ? SERVER : CLIENT;
        long rev = store.rev(ownerModHash, dim, x, y, z);
        HostCallCodec.putLe64(out, 0, rev);
        return 8;
    }
}
