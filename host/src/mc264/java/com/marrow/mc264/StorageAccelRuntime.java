package com.marrow.mc264;

import com.marrow.hostcore.Mc264StorageAccelHooks.RegionFileBridge;
import com.marrow.hostcore.Mc264StorageAccelHooks.RegionFileStorageBridge;
import com.marrow.mc264.StorageAccelState.CompressionMode;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionBitmap;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;

/**
 * Runtime callbacks for {@link com.marrow.hostcore.Mc264StorageAccelHooks} on Minecraft {@code 26.4.1}.
 *
 * <p>All optimizations produce standard vanilla Anvil ({@code .mca}) files and preserve
 * crash-safety invariants:
 * <ul>
 *   <li>Empty {@code null} chunk writes look up regions via {@code getRegionFile(pos, false)}
 *       (matching vanilla {@code read()} negative caching of {@code Optional.empty()} in
 *       {@link RegionFileStorage}'s 256-entry LRU cache) so missing regions never create empty
 *       {@code .mca} files or open file descriptors.</li>
 *   <li>Configurable zlib level (with leak-free native {@link Deflater#end()} cleanup) and
 *       singleplayer/server vanilla {@link RegionFileVersion#VERSION_LZ4} selection.</li>
 *   <li>Batched 8 KiB header writes on non-{@code sync} inline writes with copy-on-write sector
 *       retention: old sectors and external {@code .mcc} deletions are strictly deferred until
 *       after {@code writeHeader()} writes the updated 8 KiB header to the channel. Dirty headers
 *       flush automatically when {@code IOWorker}'s pending queue drains (including after a failed
 *       final {@code storage.write}), when a region reaches {@link #HEADER_BATCH_LIMIT} dirty
 *       writes, when batching is toggled off, or on {@code flush()}, {@code close()},
 *       {@code clear()}, or oversized external writes.</li>
 *   <li>Clean non-{@code sync} {@link RegionFile} instances with zero writes since open or since
 *       the last successful {@code FileChannel.force(true)} skip redundant {@code fsync} barriers
 *       on {@code flush()} and {@code close()}.</li>
 * </ul>
 *
 * <p>Zero client-only, reflection, {@code MethodHandle}, or {@code VarHandle} references so this
 * class loads cleanly on both client integrated servers and dedicated servers.
 */
public final class StorageAccelRuntime {

    /** Maximum inline writes coalesced per region before forcing an intermediate header write. */
    public static final int HEADER_BATCH_LIMIT = 32;

    /** Sector count at or above which vanilla {@link RegionFile} spills a chunk to an external {@code .mcc} file. */
    private static final int EXTERNAL_SECTOR_THRESHOLD = 256;

    /** Output buffer size for {@link OwnedDeflaterOutputStream} (8x larger than JDK's 512 B default). */
    private static final int DEFLATE_OUT_BUF_SIZE = 4096;

    /** Buffered wrapper size matching {@code BufferedOutputStream}'s standard 8 KiB chunking. */
    private static final int STREAM_BUF_SIZE = 8192;

    /** Maximum idle {@link DeflateScratch} instances retained across region writes. */
    static final int MAX_POOLED_DEFLATERS = 8;

    /** Bounded, zero-node-allocation pool of reusable deflate buffers and native {@link Deflater}s. */
    private static final DeflateScratch[] DEFLATER_POOL = new DeflateScratch[MAX_POOLED_DEFLATERS];
    private static int deflaterPoolSize;

    /** Global count of open {@link RegionFile} instances currently holding an unflushed deferred header. */
    private static final AtomicInteger PENDING_DIRTY_HEADERS = new AtomicInteger();

    private StorageAccelRuntime() {}

    /** Reusable 8 KiB input buffer, 4 KiB output buffer, and native zlib {@link Deflater}. */
    private static final class DeflateScratch {
        final byte[] inBuf = new byte[STREAM_BUF_SIZE];
        final byte[] outBuf = new byte[DEFLATE_OUT_BUF_SIZE];
        Deflater def;
        int level;

        DeflateScratch(int level) {
            this.def = new Deflater(level);
            this.level = level;
        }

        void ensureLevel(int wantLevel) {
            if (this.level != wantLevel) {
                // Recreate the Deflater on level change so zlib FLEVEL header bits match a fresh
                // Deflater(wantLevel) byte-for-byte while still reusing both Java byte arrays.
                this.def.end();
                this.def = new Deflater(wantLevel);
                this.level = wantLevel;
            }
        }
    }

    private static DeflateScratch acquireDeflateScratch(int level) {
        DeflateScratch reused = null;
        synchronized (DEFLATER_POOL) {
            int n = deflaterPoolSize;
            if (n > 0) {
                int pick = n - 1;
                for (int i = n - 1; i >= 0; i--) {
                    if (DEFLATER_POOL[i].level == level) {
                        pick = i;
                        break;
                    }
                }
                reused = DEFLATER_POOL[pick];
                int last = n - 1;
                DEFLATER_POOL[pick] = DEFLATER_POOL[last];
                DEFLATER_POOL[last] = null;
                deflaterPoolSize = last;
            }
        }
        if (reused != null) {
            reused.ensureLevel(level);
            return reused;
        }
        return new DeflateScratch(level);
    }

    private static void releaseDeflateScratch(DeflateScratch scratch, boolean discard) {
        if (scratch == null) {
            return;
        }
        if (discard) {
            scratch.def.end();
            return;
        }
        try {
            scratch.def.reset();
        } catch (RuntimeException ex) {
            scratch.def.end();
            return;
        }
        boolean pooled = false;
        synchronized (DEFLATER_POOL) {
            if (deflaterPoolSize < MAX_POOLED_DEFLATERS) {
                DEFLATER_POOL[deflaterPoolSize++] = scratch;
                pooled = true;
            }
        }
        if (!pooled) {
            scratch.def.end();
        }
    }

    /**
     * Releases all currently idle pooled {@link Deflater} instances and their Java buffers.
     * In-flight streams are unaffected and will end or re-pool on close.
     */
    public static void releasePooledDeflaters() {
        DeflateScratch[] drained = null;
        int count;
        synchronized (DEFLATER_POOL) {
            count = deflaterPoolSize;
            if (count > 0) {
                drained = new DeflateScratch[count];
                System.arraycopy(DEFLATER_POOL, 0, drained, 0, count);
                Arrays.fill(DEFLATER_POOL, 0, count, null);
                deflaterPoolSize = 0;
            }
        }
        if (drained != null) {
            for (int i = 0; i < count; i++) {
                drained[i].def.end();
            }
        }
    }

    static int pooledDeflaterCount() {
        synchronized (DEFLATER_POOL) {
            return deflaterPoolSize;
        }
    }

    /**
     * Lightweight per-write {@link OutputStream} wrapper borrowing a pooled {@link DeflateScratch}
     * (8 KiB input buffer, 4 KiB output buffer, and {@link Deflater}). Each invocation gets its own
     * tiny wrapper so use-after-close and double-close cannot corrupt a later borrower; any write,
     * flush, finish, or close failure discards the {@link Deflater} via {@link Deflater#end()}.
     */
    static final class PooledDeflateOutputStream extends OutputStream {
        private OutputStream target;
        private DeflateScratch scratch;
        private int inPos;
        private boolean closed;
        private boolean failed;

        PooledDeflateOutputStream(OutputStream target, int level) {
            this.target = Objects.requireNonNull(target, "out");
            this.scratch = acquireDeflateScratch(level);
        }

        private void ensureOpen() throws IOException {
            if (closed) {
                throw new IOException("Stream closed");
            }
        }

        private static void deflateChunk(DeflateScratch s, OutputStream out, byte[] b, int off, int len)
            throws IOException {
            Deflater def = s.def;
            byte[] outBuf = s.outBuf;
            def.setInput(b, off, len);
            while (!def.needsInput()) {
                int n = def.deflate(outBuf, 0, outBuf.length);
                if (n > 0) {
                    out.write(outBuf, 0, n);
                }
            }
        }

        private void flushInput(DeflateScratch s, OutputStream out) throws IOException {
            int n = inPos;
            if (n > 0) {
                inPos = 0;
                deflateChunk(s, out, s.inBuf, 0, n);
            }
        }

        @Override
        public void write(int b) throws IOException {
            ensureOpen();
            DeflateScratch s = this.scratch;
            try {
                if (inPos >= s.inBuf.length) {
                    flushInput(s, this.target);
                }
                s.inBuf[inPos++] = (byte) b;
            } catch (IOException | RuntimeException ex) {
                failed = true;
                throw ex;
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            Objects.checkFromIndexSize(off, len, b.length);
            ensureOpen();
            if (len == 0) {
                return;
            }
            DeflateScratch s = this.scratch;
            OutputStream out = this.target;
            try {
                if (len >= s.inBuf.length) {
                    flushInput(s, out);
                    deflateChunk(s, out, b, off, len);
                    return;
                }
                if (len > s.inBuf.length - inPos) {
                    flushInput(s, out);
                }
                System.arraycopy(b, off, s.inBuf, inPos, len);
                inPos += len;
            } catch (IOException | RuntimeException ex) {
                failed = true;
                throw ex;
            }
        }

        @Override
        public void flush() throws IOException {
            ensureOpen();
            try {
                flushInput(this.scratch, this.target);
                this.target.flush();
            } catch (IOException | RuntimeException ex) {
                failed = true;
                throw ex;
            }
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            DeflateScratch s = this.scratch;
            OutputStream out = this.target;
            this.scratch = null;
            this.target = null;
            IOException ioErr = null;
            RuntimeException rtErr = null;
            try {
                if (!failed) {
                    try {
                        flushInput(s, out);
                        Deflater def = s.def;
                        byte[] outBuf = s.outBuf;
                        def.finish();
                        while (!def.finished()) {
                            int n = def.deflate(outBuf, 0, outBuf.length);
                            if (n > 0) {
                                out.write(outBuf, 0, n);
                            }
                        }
                    } catch (IOException ex) {
                        failed = true;
                        ioErr = ex;
                    } catch (RuntimeException ex) {
                        failed = true;
                        rtErr = ex;
                    }
                }
                try {
                    out.close();
                } catch (IOException ex) {
                    failed = true;
                    if (ioErr == null && rtErr == null) {
                        ioErr = ex;
                    } else if (ioErr != null) {
                        ioErr.addSuppressed(ex);
                    } else {
                        rtErr.addSuppressed(ex);
                    }
                } catch (RuntimeException ex) {
                    failed = true;
                    if (ioErr == null && rtErr == null) {
                        rtErr = ex;
                    } else if (ioErr != null) {
                        ioErr.addSuppressed(ex);
                    } else {
                        rtErr.addSuppressed(ex);
                    }
                }
            } finally {
                inPos = 0;
                releaseDeflateScratch(s, failed);
            }
            if (ioErr != null) {
                throw ioErr;
            }
            if (rtErr != null) {
                throw rtErr;
            }
        }
    }

    /**
     * {@link DeflaterOutputStream} subclass that owns its custom-level {@link Deflater} and
     * deterministically releases native zlib memory in {@link #close()} even if closing the
     * underlying stream throws an {@link IOException}.
     */
    static final class OwnedDeflaterOutputStream extends DeflaterOutputStream {
        private boolean ended;

        OwnedDeflaterOutputStream(OutputStream out, int level) {
            super(Objects.requireNonNull(out, "out"), new Deflater(level), DEFLATE_OUT_BUF_SIZE);
        }

        boolean isEnded() {
            return ended;
        }

        @Override
        public void close() throws IOException {
            if (ended) {
                return;
            }
            try {
                super.close();
            } finally {
                ended = true;
                def.end();
            }
        }
    }

    /**
     * Per-{@link RegionFile} mutable batching state stored directly in {@code RegionFile}'s
     * injected {@code marrow$storageState} slot. All fields other than the volatile
     * {@link #headerDirty} fast-check flag are guarded by {@code synchronized (regionFile)}.
     */
    static final class RegionFileState {
        volatile boolean headerDirty;
        int dirtyWrites;
        boolean currentWriteOversized;
        boolean currentWriteDeferred;

        // Primitive pairs [sector0, count0, sector1, count1, ...] of sectors held until header commit.
        int[] pendingFreePairs = new int[16];
        int pendingFreeLen;

        // External .mcc cleanup positions deferred until after writeHeader() succeeds.
        ChunkPos[] pendingExternalDeletes = new ChunkPos[8];
        int pendingExternalDeleteLen;

        void recordPendingFree(int sector, int count) {
            int len = pendingFreeLen;
            if (len + 2 > pendingFreePairs.length) {
                pendingFreePairs = Arrays.copyOf(pendingFreePairs, pendingFreePairs.length << 1);
            }
            pendingFreePairs[len] = sector;
            pendingFreePairs[len + 1] = count;
            pendingFreeLen = len + 2;
        }

        void recordPendingExternalDelete(ChunkPos pos) {
            int len = pendingExternalDeleteLen;
            for (int i = 0; i < len; i++) {
                if (pendingExternalDeletes[i].equals(pos)) {
                    return;
                }
            }
            if (len == pendingExternalDeletes.length) {
                pendingExternalDeletes = Arrays.copyOf(pendingExternalDeletes, len << 1);
            }
            pendingExternalDeletes[len] = pos;
            pendingExternalDeleteLen = len + 1;
        }
    }

    static int pendingDirtyHeaderCount() {
        return PENDING_DIRTY_HEADERS.get();
    }

    private static RegionFileState getState(RegionFileBridge bridge) {
        Object s = bridge.marrow$getStorageState();
        return s instanceof RegionFileState st ? st : null;
    }

    private static RegionFileState getOrCreateStateLocked(RegionFileBridge bridge) {
        Object s = bridge.marrow$getStorageState();
        if (s instanceof RegionFileState st) {
            return st;
        }
        RegionFileState created = new RegionFileState();
        bridge.marrow$setStorageState(created);
        return created;
    }

    private static int sizeToSectors(int bytes) {
        return (bytes + 4096 - 1) / 4096;
    }

    private static int offsetIndex(ChunkPos pos) {
        return pos.getRegionLocalX() + pos.getRegionLocalZ() * 32;
    }

    /**
     * Head-veto hook for {@link RegionFileStorage#write(ChunkPos, CompoundTag)}.
     *
     * <p>When {@code tag == null} and no {@code .mca} file exists on disk for {@code pos}, returns
     * {@code true} to skip creating an empty region file (using {@code getRegionFile(pos, false)},
     * which negative-caches {@code Optional.empty()} identically to vanilla {@code read()}). When
     * an existing {@code .mca} file is present, delegates to {@link RegionFile#clear} identically
     * to vanilla.
     */
    public static boolean onStorageWrite(
        RegionFileStorage self,
        ChunkPos pos,
        CompoundTag tag
    ) throws IOException {
        if (tag != null
            || SharedConstants.DEBUG_DONT_SAVE_WORLD
            || !StorageAccelState.isSkipEmptyWriteEnabled()
            || !((Object) self instanceof RegionFileStorageBridge bridge)) {
            return false;
        }
        Object existing = bridge.marrow$getRegionFile(pos, false);
        if (existing == null) {
            if (StorageAccelState.STATS) {
                StorageAccelState.emptyWritesSkipped.increment();
            }
            return true;
        }
        ((RegionFile) existing).clear(pos);
        return true;
    }

    /**
     * Return-value filter for {@link RegionFileVersion#getSelected()}.
     *
     * <p>Respects {@code server.properties} when {@link CompressionMode#AUTO} is active; overrides
     * the selected version when an explicit compression mode (such as {@code lz4} or
     * {@code deflate1..9}) is configured.
     */
    public static RegionFileVersion filterSelectedVersion(RegionFileVersion vanilla) {
        if (!StorageAccelState.storageAccel || StorageAccelState.DISABLE_COMPRESSION) {
            return vanilla;
        }
        CompressionMode mode = StorageAccelState.compressionMode;
        if (mode == null || !mode.overridesSelected()) {
            return vanilla;
        }
        if (mode == CompressionMode.LZ4) {
            if (StorageAccelState.STATS) {
                StorageAccelState.lz4SelectedCalls.increment();
            }
            return RegionFileVersion.VERSION_LZ4;
        }
        return RegionFileVersion.VERSION_DEFLATE;
    }

    /**
     * Head-override hook for {@link RegionFileVersion#wrap(OutputStream)}.
     *
     * <p>Replaces vanilla's hardcoded level-6 {@link DeflaterOutputStream} on
     * {@link RegionFileVersion#VERSION_DEFLATE} with an {@link OwnedDeflaterOutputStream} using
     * the configured deflate level and 4 KiB deflate buffer. Returns {@code null} to fall through
     * to vanilla for non-deflate versions, level 6, or when disabled.
     */
    public static OutputStream tryWrapOutputStream(RegionFileVersion self, OutputStream out) {
        if (!StorageAccelState.storageAccel
            || StorageAccelState.DISABLE_COMPRESSION
            || self != RegionFileVersion.VERSION_DEFLATE) {
            return null;
        }
        CompressionMode mode = StorageAccelState.compressionMode;
        if (mode == null) {
            return null;
        }
        int level = mode.deflateLevel();
        if (level < 1 || level > 9 || level == Deflater.DEFAULT_COMPRESSION || level == 6) {
            return null;
        }
        if (StorageAccelState.STATS) {
            StorageAccelState.deflateFastStreams.increment();
        }
        return new PooledDeflateOutputStream(out, level);
    }

    /**
     * Head hook for {@link RegionFile#write(ChunkPos, ByteBuffer)} (invoked while holding
     * {@code synchronized (self)}).
     *
     * <p>Records whether this write is oversized before {@code FileChannel.write} advances
     * {@code buf.position()}, and flushes any prior deferred header/cleanup before an oversized
     * external {@code .mcc} write, a {@code sync} write, or a write executed after batching was
     * disabled.
     */
    public static void onRegionBeforeWrite(RegionFile self, ByteBuffer buf) throws IOException {
        if (!(self instanceof RegionFileBridge bridge)) {
            return;
        }
        boolean oversized = sizeToSectors(buf.remaining()) >= EXTERNAL_SECTOR_THRESHOLD;
        boolean batchEnabled = StorageAccelState.isBatchHeaderEnabled() && !bridge.marrow$isSync();
        RegionFileState st = getState(bridge);
        if (st == null) {
            if (!batchEnabled || oversized) {
                return;
            }
            st = getOrCreateStateLocked(bridge);
        }
        st.currentWriteDeferred = false;
        st.currentWriteOversized = oversized;
        if ((oversized || !batchEnabled) && st.headerDirty) {
            flushDeferredHeaderLocked(bridge, st);
        }
    }

    /**
     * Replaces {@code this.writeHeader()} inside {@link RegionFile#write(ChunkPos, ByteBuffer)}
     * (invoked while holding {@code synchronized (self)}).
     */
    public static void onWriteHeaderInWrite(RegionFile self, ChunkPos pos) throws IOException {
        if (!(self instanceof RegionFileBridge bridge)) {
            return;
        }
        RegionFileState st = getState(bridge);
        if (StorageAccelState.isBatchHeaderEnabled()
            && !bridge.marrow$isSync()
            && st != null
            && !st.currentWriteOversized) {
            if (!st.headerDirty) {
                st.headerDirty = true;
                PENDING_DIRTY_HEADERS.incrementAndGet();
            }
            st.dirtyWrites++;
            st.currentWriteDeferred = true;
            if (StorageAccelState.STATS) {
                StorageAccelState.headerWritesDeferred.increment();
            }
            return;
        }
        if (st != null) {
            st.currentWriteDeferred = false;
        }
        bridge.marrow$writeHeader();
        if (st != null && (st.headerDirty || st.pendingExternalDeleteLen > 0 || st.pendingFreeLen > 0)) {
            if (st.headerDirty) {
                st.headerDirty = false;
                PENDING_DIRTY_HEADERS.decrementAndGet();
            }
            st.dirtyWrites = 0;
            drainDeferredPostHeaderLocked(bridge, st);
        }
    }

    /**
     * Guards {@code CommitOp.run()} inside {@link RegionFile#write(ChunkPos, ByteBuffer)} (invoked
     * while holding {@code synchronized (self)}).
     *
     * <p>Returns {@code true} only for deferred inline writes, queuing {@code pos} so external
     * {@code .mcc} cleanup executes strictly after the updated header is written to the channel.
     */
    public static boolean shouldDeferCommitOp(RegionFile self, ChunkPos pos) {
        if (!(self instanceof RegionFileBridge bridge)) {
            return false;
        }
        RegionFileState st = getState(bridge);
        if (st != null && st.currentWriteDeferred) {
            st.recordPendingExternalDelete(pos);
            return true;
        }
        return false;
    }

    /**
     * Replaces {@code this.usedSectors.free(sector, count)} inside
     * {@link RegionFile#write(ChunkPos, ByteBuffer)} (invoked while holding
     * {@code synchronized (self)}).
     *
     * <p>When the current write's header was deferred, keeps the previous sectors reserved in
     * {@code usedSectors} until {@code writeHeader()} completes so a crash before commit can never
     * find old on-disk header entries pointing at overwritten sectors.
     */
    public static void onFreeSectorsInWrite(
        RegionBitmap usedSectors,
        int sector,
        int count,
        RegionFile self
    ) {
        if (self instanceof RegionFileBridge bridge) {
            RegionFileState st = getState(bridge);
            if (st != null && st.currentWriteDeferred) {
                st.recordPendingFree(sector, count);
                return;
            }
        }
        usedSectors.free(sector, count);
    }

    /**
     * Tail hook for {@link RegionFile#write(ChunkPos, ByteBuffer)} (invoked while holding
     * {@code synchronized (self)}). Flushes the deferred header once {@link #HEADER_BATCH_LIMIT}
     * inline writes have accumulated in this region.
     */
    public static void onRegionAfterWrite(RegionFile self) throws IOException {
        if (!(self instanceof RegionFileBridge bridge)) {
            return;
        }
        RegionFileState st = getState(bridge);
        if (st == null) {
            return;
        }
        st.currentWriteDeferred = false;
        st.currentWriteOversized = false;
        if (st.headerDirty && st.dirtyWrites >= HEADER_BATCH_LIMIT) {
            flushDeferredHeaderLocked(bridge, st);
        }
    }

    /**
     * Head hook for {@link RegionFile#clear(ChunkPos)}. Flushes any deferred header before
     * clearing so sector freeing and external deletion preserve strict ordering, and marks the
     * region dirty for {@code force(true)} only when the chunk actually exists.
     */
    public static void onRegionBeforeClear(RegionFile self, ChunkPos pos) throws IOException {
        if (!(self instanceof RegionFileBridge bridge)) {
            return;
        }
        if (getState(bridge) == null) {
            IntBuffer offsets = (IntBuffer) bridge.marrow$offsets();
            if (offsets.get(offsetIndex(pos)) != 0) {
                bridge.marrow$setDirtyForForce(true);
            }
            return;
        }
        synchronized (self) {
            RegionFileState st = getState(bridge);
            if (st != null && st.headerDirty) {
                flushDeferredHeaderLocked(bridge, st);
            }
            IntBuffer offsets = (IntBuffer) bridge.marrow$offsets();
            if (offsets.get(offsetIndex(pos)) != 0) {
                bridge.marrow$setDirtyForForce(true);
            }
        }
    }

    /**
     * Head-veto hook for {@link RegionFile#flush()}.
     *
     * <p>Always commits any pending deferred header first (even if acceleration was toggled off
     * after writes occurred), then skips {@code FileChannel.force(true)} on non-{@code sync} files
     * when zero bytes have been written since open or since the last successful
     * {@code force(true)}.
     */
    public static boolean onRegionFlush(RegionFile self) throws IOException {
        if (!(self instanceof RegionFileBridge bridge)) {
            return false;
        }
        if (!StorageAccelState.isSkipCleanForceEnabled() && getState(bridge) == null) {
            return false;
        }
        synchronized (self) {
            RegionFileState st = getState(bridge);
            if (st != null && st.headerDirty) {
                flushDeferredHeaderLocked(bridge, st);
            }
            boolean canSkip = StorageAccelState.isSkipCleanForceEnabled() && !bridge.marrow$isSync();
            if (canSkip && !bridge.marrow$isDirtyForForce()) {
                if (StorageAccelState.STATS) {
                    StorageAccelState.cleanForcesSkipped.increment();
                }
                return true;
            }
            if (!canSkip && st == null) {
                return false;
            }
            FileChannel ch = (FileChannel) bridge.marrow$fileChannel();
            ch.force(true);
            bridge.marrow$setDirtyForForce(false);
            if (StorageAccelState.STATS) {
                StorageAccelState.forcesPerformed.increment();
            }
            return true;
        }
    }

    /**
     * Head-veto hook for {@link RegionFile#close()}.
     *
     * <p>Always commits any pending deferred header before closing, and preserves vanilla's
     * {@code try/finally} close guarantee so a failed header flush or deferred {@code .mcc} delete
     * never leaks the underlying {@link FileChannel} or leaves {@link #PENDING_DIRTY_HEADERS}
     * permanently elevated. When a non-{@code sync} region is clean and already 4 KiB
     * sector-aligned, closes the channel directly without a redundant
     * {@code padToFullSector()} + {@code FileChannel.force(true)}.
     */
    public static boolean onRegionClose(RegionFile self) throws IOException {
        if (!(self instanceof RegionFileBridge bridge)) {
            return false;
        }
        if (!StorageAccelState.isSkipCleanForceEnabled() && getState(bridge) == null) {
            return false;
        }
        synchronized (self) {
            RegionFileState st = getState(bridge);
            FileChannel ch = (FileChannel) bridge.marrow$fileChannel();
            if (st != null && st.headerDirty) {
                try {
                    flushDeferredHeaderLocked(bridge, st);
                } catch (IOException flushErr) {
                    if (!st.headerDirty && ch.isOpen()) {
                        try {
                            bridge.marrow$padToFullSector();
                        } catch (IOException padErr) {
                            flushErr.addSuppressed(padErr);
                        }
                    }
                    if (ch.isOpen()) {
                        try {
                            ch.force(true);
                            if (!st.headerDirty) {
                                bridge.marrow$setDirtyForForce(false);
                            }
                        } catch (IOException forceErr) {
                            flushErr.addSuppressed(forceErr);
                        }
                        try {
                            ch.close();
                        } catch (IOException closeErr) {
                            flushErr.addSuppressed(closeErr);
                        }
                    }
                    if (st.headerDirty && !ch.isOpen()) {
                        st.headerDirty = false;
                        PENDING_DIRTY_HEADERS.decrementAndGet();
                    }
                    throw flushErr;
                }
            }
            if (!StorageAccelState.isSkipCleanForceEnabled()
                || bridge.marrow$isSync()
                || bridge.marrow$isDirtyForForce()) {
                return false;
            }
            if (!ch.isOpen()) {
                return false;
            }
            long size;
            try {
                size = ch.size();
            } catch (IOException ignored) {
                // Fall through to vanilla close() so its try/finally still forces and closes ch.
                return false;
            }
            if ((size & 4095L) != 0L) {
                return false;
            }
            ch.close();
            if (StorageAccelState.STATS) {
                StorageAccelState.cleanForcesSkipped.increment();
            }
            return true;
        }
    }

    /**
     * Post-{@code storage.write} hook inside {@code IOWorker.runStore}.
     *
     * <p>When {@code pendingWrites} has drained to empty at the end of a save burst (or after a
     * single standalone write), flushes all dirty region headers to the OS page cache immediately
     * before completing the final {@code PendingStore} future so no chunk header stays buffered in
     * JVM memory while idle.
     */
    public static void onIoWorkerAfterStore(
        SequencedMap<?, ?> pendingWrites,
        RegionFileStorage storage
    ) throws IOException {
        if (PENDING_DIRTY_HEADERS.get() == 0
            || pendingWrites == null
            || !pendingWrites.isEmpty()
            || !((Object) storage instanceof RegionFileStorageBridge bridge)) {
            return;
        }
        flushDirtyHeaders(bridge);
    }

    /**
     * Post-{@code completeExceptionally} hook inside {@code IOWorker.runStore}'s catch handler.
     *
     * <p>Ensures deferred headers from earlier chunks in a burst are not stranded in JVM memory if
     * the final {@code storage.write} in the queue throws and bypasses
     * {@link #onIoWorkerAfterStore}.
     */
    public static void onIoWorkerAfterStoreFailure(
        SequencedMap<?, ?> pendingWrites,
        RegionFileStorage storage
    ) {
        if (PENDING_DIRTY_HEADERS.get() == 0
            || pendingWrites == null
            || !pendingWrites.isEmpty()
            || !((Object) storage instanceof RegionFileStorageBridge bridge)) {
            return;
        }
        try {
            flushDirtyHeaders(bridge);
        } catch (IOException e) {
            System.err.println("[Marrow] Failed to flush deferred region headers after store error: " + e);
        }
    }

    /**
     * Flushes any deferred 8 KiB headers across all currently cached open {@link RegionFile}s,
     * attempting every dirty region even if one throws an {@link IOException}.
     */
    @SuppressWarnings("unchecked")
    static void flushDirtyHeaders(RegionFileStorageBridge storageBridge) throws IOException {
        Long2ObjectLinkedOpenHashMap<Optional<RegionFile>> cache =
            (Long2ObjectLinkedOpenHashMap<Optional<RegionFile>>) storageBridge.marrow$regionCache();
        IOException firstErr = null;
        for (Optional<RegionFile> opt : cache.values()) {
            if (opt == null || opt.isEmpty()) {
                continue;
            }
            RegionFile rf = opt.get();
            if (!(rf instanceof RegionFileBridge rfBridge)) {
                continue;
            }
            RegionFileState st = getState(rfBridge);
            if (st == null || !st.headerDirty) {
                continue;
            }
            try {
                synchronized (rf) {
                    if (st.headerDirty) {
                        flushDeferredHeaderLocked(rfBridge, st);
                    }
                }
            } catch (IOException e) {
                if (firstErr == null) {
                    firstErr = e;
                } else {
                    firstErr.addSuppressed(e);
                }
            }
        }
        if (firstErr != null) {
            throw firstErr;
        }
    }

    /**
     * Commits the dirty 8 KiB header to the channel and only then frees superseded sectors and
     * deletes superseded external {@code .mcc} files. Caller must hold {@code synchronized (rf)}.
     */
    private static void flushDeferredHeaderLocked(
        RegionFileBridge bridge,
        RegionFileState st
    ) throws IOException {
        bridge.marrow$writeHeader();
        if (st.headerDirty) {
            st.headerDirty = false;
            PENDING_DIRTY_HEADERS.decrementAndGet();
        }
        st.dirtyWrites = 0;
        if (StorageAccelState.STATS) {
            StorageAccelState.headerFlushes.increment();
        }
        drainDeferredPostHeaderLocked(bridge, st);
    }

    private static void drainDeferredPostHeaderLocked(
        RegionFileBridge bridge,
        RegionFileState st
    ) throws IOException {
        // Free superseded sectors first in memory (cannot throw), then delete superseded .mcc files.
        int freeLen = st.pendingFreeLen;
        if (freeLen > 0) {
            RegionBitmap usedSectors = (RegionBitmap) bridge.marrow$usedSectors();
            int[] pairs = st.pendingFreePairs;
            for (int i = 0; i < freeLen; i += 2) {
                usedSectors.free(pairs[i], pairs[i + 1]);
            }
            st.pendingFreeLen = 0;
            if (StorageAccelState.STATS) {
                StorageAccelState.sectorsDeferredFreed.add(freeLen >>> 1);
            }
        }
        int delLen = st.pendingExternalDeleteLen;
        if (delLen > 0) {
            ChunkPos[] deletes = st.pendingExternalDeletes;
            IOException firstErr = null;
            for (int i = 0; i < delLen; i++) {
                ChunkPos pos = deletes[i];
                deletes[i] = null;
                if (pos == null) {
                    continue;
                }
                try {
                    Path ext = (Path) bridge.marrow$externalChunkPath(pos);
                    Files.deleteIfExists(ext);
                } catch (IOException e) {
                    if (firstErr == null) {
                        firstErr = e;
                    } else {
                        firstErr.addSuppressed(e);
                    }
                }
            }
            st.pendingExternalDeleteLen = 0;
            if (firstErr != null) {
                throw firstErr;
            }
        }
    }
}
