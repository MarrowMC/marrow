package com.marrow.mc264;

import com.marrow.hostcore.Mc264LightAccelHooks.LightStateHolder;
import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Runtime callbacks for {@link com.marrow.hostcore.Mc264LightAccelHooks} on Minecraft {@code 26.4.1}.
 *
 * <p>Implements two behavior-exact, default-off lighting tick optimizations with zero reflection,
 * zero {@code MethodHandle}/{@code VarHandle} lookups, and zero client-only references:
 * <ol>
 *   <li>Air-section skipping in {@code ChunkSkyLightSources.findLowestSourceBelow}, skipping
 *       empty 16-block {@code hasOnlyAir()} sections while preserving exact boundary edge
 *       occlusion checks against the block above.</li>
 *   <li>Packed {@code long} {@code checkBlock} coalescing in {@code ThreadedLevelLightEngine},
 *       flushing per-chunk {@code PRE_UPDATE} slices (capped at {@link #MAX_COALESCED_PER_BATCH})
 *       through vanilla's own {@code addTask(cx, cz, PRE_UPDATE, task)} chunk-priority queue
 *       before {@code tryScheduleUpdate()} and every chunk/section lifecycle transition (so
 *       vanilla {@code ChunkTaskDispatcher} priority and FIFO ordering are preserved with zero
 *       priority inversion), plus {@code ObjectArrayList.removeElements} draining in
 *       {@code runUpdate()}.</li>
 * </ol>
 */
public final class LightAccelRuntime {

    /** Maximum coalesced {@code checkBlock} positions per submitted {@code PRE_UPDATE} slice. */
    static final int MAX_COALESCED_PER_BATCH = 2048;

    /** Hard cap on buffered {@code checkBlock} positions per engine before an eager flush. */
    static final int MAX_PENDING_BLOCKS = 65_536;

    /** Matches {@code ThreadedLevelLightEngine.DEFAULT_BATCH_SIZE} in {@code 26.4.1}. */
    private static final int VANILLA_TASK_BATCH_SIZE = 1000;

    private LightAccelRuntime() {}

    /** Lazy holder for {@code Blocks.AIR} so class loading never triggers {@code Bootstrap}. */
    private static final class BlockHolder {
        static final BlockState AIR = Blocks.AIR.defaultBlockState();
    }

    // =========================================================================
    // 1. ChunkSkyLightSources.findLowestSourceBelow air-section skipping
    // =========================================================================

    private static boolean isEmptyShape(BlockState state) {
        return !state.canOcclude() || !state.useShapeForLightOcclusion();
    }

    private static boolean isSkyEdgeOccluded(BlockState upper, BlockState lower) {
        if (lower.getLightDampening() != 0) {
            return true;
        }
        if (isEmptyShape(upper) && isEmptyShape(lower)) {
            return false;
        }
        VoxelShape upperShape = LightEngine.getOcclusionShape(upper, Direction.DOWN);
        VoxelShape lowerShape = LightEngine.getOcclusionShape(lower, Direction.UP);
        return Shapes.faceShapeOccludes(upperShape, lowerShape);
    }

    /**
     * Head hook for {@code ChunkSkyLightSources.findLowestSourceBelow}.
     *
     * <p>Returns {@link Integer#MIN_VALUE} to fall through to vanilla when disabled, when
     * {@code getter} is not a {@link ChunkAccess}, or on invalid inputs; otherwise returns the
     * exact vanilla result while skipping entire 16-block {@code hasOnlyAir()} sections.
     */
    public static int findLowestSourceBelow(
        int minYMinus1,
        BlockGetter getter,
        BlockPos startPos,
        BlockState startState
    ) {
        if (!LightAccelState.isSkyHeightEnabled()
            || minYMinus1 == Integer.MIN_VALUE
            || startPos == null
            || startState == null
            || !(getter instanceof ChunkAccess chunk)) {
            return Integer.MIN_VALUE;
        }
        LevelChunkSection[] secs = chunk.getSections();
        if (secs == null) {
            return Integer.MIN_VALUE;
        }
        if (LightAccelState.STATS) {
            LightAccelState.skyHeightFastCalls.increment();
        }
        int minSecY = chunk.getMinSectionY();
        int numSecs = secs.length;
        int lx = startPos.getX() & 15;
        int lz = startPos.getZ() & 15;
        BlockState air = BlockHolder.AIR;
        BlockState prev = startState;
        int y = startPos.getY() - 1;
        while (y >= minYMinus1) {
            int si = (y >> 4) - minSecY;
            if (si >= 0 && si < numSecs) {
                LevelChunkSection sec = secs[si];
                if (sec == null || sec.hasOnlyAir()) {
                    if (prev != air && isSkyEdgeOccluded(prev, air)) {
                        return y + 1;
                    }
                    prev = air;
                    y = ((si + minSecY) << 4) - 1;
                    if (LightAccelState.STATS) {
                        LightAccelState.skyHeightAirSectionsSkipped.increment();
                    }
                    continue;
                }
                BlockState cur = sec.getBlockState(lx, y & 15, lz);
                if (isSkyEdgeOccluded(prev, cur)) {
                    return y + 1;
                }
                prev = cur;
                y--;
            } else {
                if (prev != air && isSkyEdgeOccluded(prev, air)) {
                    return y + 1;
                }
                prev = air;
                y--;
            }
        }
        return minYMinus1;
    }

    // =========================================================================
    // 2. ThreadedLevelLightEngine checkBlock coalescing and fast runUpdate drain
    // =========================================================================

    private static final int LINEAR_DEDUP_LIMIT = 16;
    private static final int MAX_POOLED_BITSETS = 32;
    private static final int MAX_POOLED_BUCKETS = 32;

    static final class FlushedChunk {
        final int cx;
        final int cz;
        final int[] keys;
        final int size;

        FlushedChunk(int cx, int cz, int[] keys, int size) {
            this.cx = cx;
            this.cz = cz;
            this.keys = keys;
            this.size = size;
        }
    }

    static final class ChunkBucket {
        int cx;
        int cz;
        long chunkKey;
        int[] keys;
        int size;
        /** Lazy per-section 4096-bit dedup table; null while {@code size <= LINEAR_DEDUP_LIMIT}. */
        int firstSecY = Integer.MIN_VALUE;
        long[] firstSecBits;
        int lastSecY = Integer.MIN_VALUE;
        long[] lastSecBits;
        Int2ObjectOpenHashMap<long[]> extraSecBits;

        void init(int cx, int cz, long chunkKey) {
            this.cx = cx;
            this.cz = cz;
            this.chunkKey = chunkKey;
            this.keys = new int[LINEAR_DEDUP_LIMIT];
            this.size = 0;
            this.firstSecY = Integer.MIN_VALUE;
            this.firstSecBits = null;
            this.lastSecY = Integer.MIN_VALUE;
            this.lastSecBits = null;
            this.extraSecBits = null;
        }

        boolean add(int localKey, int sy, int secIdx, ThreadedState pool) {
            if (firstSecBits == null) {
                int[] k = keys;
                int n = size;
                for (int i = 0; i < n; i++) {
                    if (k[i] == localKey) {
                        return false;
                    }
                }
                if (n < LINEAR_DEDUP_LIMIT) {
                    k[n] = localKey;
                    size = n + 1;
                    return true;
                }
                promoteToBitsets(pool);
            }
            long[] bits = getOrCreateSecBits(sy, pool);
            int word = secIdx >>> 6;
            long mask = 1L << secIdx;
            if ((bits[word] & mask) != 0L) {
                return false;
            }
            bits[word] |= mask;
            int[] k = keys;
            int n = size;
            if (n == k.length) {
                k = Arrays.copyOf(k, n << 1);
                keys = k;
            }
            k[n] = localKey;
            size = n + 1;
            return true;
        }

        private void promoteToBitsets(ThreadedState pool) {
            int[] k = keys;
            int n = size;
            for (int i = 0; i < n; i++) {
                int lk = k[i];
                int y = (lk << 12) >> 20;
                int sy = y >> 4;
                int idx = ((y & 15) << 8) | (lk & 0xFF);
                long[] bits = getOrCreateSecBits(sy, pool);
                bits[idx >>> 6] |= (1L << idx);
            }
        }

        private long[] getOrCreateSecBits(int sy, ThreadedState pool) {
            if (sy == lastSecY) {
                return lastSecBits;
            }
            if (sy == firstSecY) {
                lastSecY = sy;
                lastSecBits = firstSecBits;
                return firstSecBits;
            }
            if (firstSecBits == null) {
                long[] b = pool.borrowBitset();
                firstSecY = sy;
                firstSecBits = b;
                lastSecY = sy;
                lastSecBits = b;
                return b;
            }
            Int2ObjectOpenHashMap<long[]> map = extraSecBits;
            if (map == null) {
                map = new Int2ObjectOpenHashMap<>(4);
                extraSecBits = map;
            }
            long[] b = map.get(sy);
            if (b == null) {
                b = pool.borrowBitset();
                map.put(sy, b);
            }
            lastSecY = sy;
            lastSecBits = b;
            return b;
        }

        FlushedChunk detachAndRecycleBitsets(ThreadedState pool) {
            FlushedChunk fc = new FlushedChunk(cx, cz, keys, size);
            keys = null;
            size = 0;
            if (firstSecBits != null) {
                pool.returnBitset(firstSecBits);
                firstSecBits = null;
                firstSecY = Integer.MIN_VALUE;
            }
            lastSecBits = null;
            lastSecY = Integer.MIN_VALUE;
            if (extraSecBits != null) {
                for (long[] b : extraSecBits.values()) {
                    pool.returnBitset(b);
                }
                extraSecBits = null;
            }
            return fc;
        }

        void releaseWithoutPool() {
            keys = null;
            size = 0;
            firstSecBits = null;
            firstSecY = Integer.MIN_VALUE;
            lastSecBits = null;
            lastSecY = Integer.MIN_VALUE;
            extraSecBits = null;
        }
    }

    static final class ThreadedState {
        ChunkBucket[] active = new ChunkBucket[16];
        int activeCount;
        Long2ObjectOpenHashMap<ChunkBucket> byChunk;
        long lastChunkKey = Long.MIN_VALUE;
        ChunkBucket lastBucket;
        int totalPending;
        final long[][] bitsetPool = new long[MAX_POOLED_BITSETS][];
        int bitsetPoolSize;
        final ChunkBucket[] bucketPool = new ChunkBucket[MAX_POOLED_BUCKETS];
        int bucketPoolSize;
        /** Lazily allocated and reused strictly on the engine's single-threaded {@code ConsecutiveExecutor}. */
        BlockPos.MutableBlockPos drainPos;
        volatile boolean hasPending;

        long[] borrowBitset() {
            if (bitsetPoolSize > 0) {
                long[] b = bitsetPool[--bitsetPoolSize];
                bitsetPool[bitsetPoolSize] = null;
                return b;
            }
            return new long[64];
        }

        void returnBitset(long[] b) {
            if (bitsetPoolSize < MAX_POOLED_BITSETS) {
                Arrays.fill(b, 0L);
                bitsetPool[bitsetPoolSize++] = b;
            }
        }

        ChunkBucket borrowBucket(int cx, int cz, long ck) {
            ChunkBucket b;
            if (bucketPoolSize > 0) {
                b = bucketPool[--bucketPoolSize];
                bucketPool[bucketPoolSize] = null;
            } else {
                b = new ChunkBucket();
            }
            b.init(cx, cz, ck);
            return b;
        }

        void returnBucket(ChunkBucket b) {
            if (bucketPoolSize < MAX_POOLED_BUCKETS) {
                bucketPool[bucketPoolSize++] = b;
            }
        }

        ChunkBucket getOrCreateBucket(int cx, int cz, long ck) {
            ChunkBucket last = lastBucket;
            if (last != null && ck == lastChunkKey) {
                return last;
            }
            if (activeCount == 0) {
                ChunkBucket b = borrowBucket(cx, cz, ck);
                active[0] = b;
                activeCount = 1;
                lastChunkKey = ck;
                lastBucket = b;
                return b;
            }
            Long2ObjectOpenHashMap<ChunkBucket> map = byChunk;
            if (map == null) {
                map = new Long2ObjectOpenHashMap<>(16, 0.5f);
                ChunkBucket first = active[0];
                map.put(first.chunkKey, first);
                byChunk = map;
            } else if (map.isEmpty()) {
                // After a flush clears byChunk, seed active[0] before inserting a second chunk.
                ChunkBucket first = active[0];
                map.put(first.chunkKey, first);
            }
            ChunkBucket b = map.get(ck);
            if (b == null) {
                b = borrowBucket(cx, cz, ck);
                map.put(ck, b);
                if (activeCount == active.length) {
                    active = Arrays.copyOf(active, activeCount << 1);
                }
                active[activeCount++] = b;
            }
            lastChunkKey = ck;
            lastBucket = b;
            return b;
        }
    }

    private static ThreadedState existingState(ThreadedLevelLightEngine self) {
        if (self instanceof LightStateHolder holder) {
            return (ThreadedState) holder.marrow$getLightState();
        }
        return null;
    }

    private static ThreadedState getOrCreateState(ThreadedLevelLightEngine self) {
        if (!(self instanceof LightStateHolder holder)) {
            return null;
        }
        ThreadedState st = (ThreadedState) holder.marrow$getLightState();
        if (st != null) {
            return st;
        }
        synchronized (self) {
            st = (ThreadedState) holder.marrow$getLightState();
            if (st == null) {
                st = new ThreadedState();
                holder.marrow$setLightState(st);
            }
            return st;
        }
    }

    /** Head-veto hook for {@code ThreadedLevelLightEngine.checkBlock(BlockPos)}. */
    public static boolean onThreadedCheckBlock(ThreadedLevelLightEngine self, BlockPos pos) {
        if (!LightAccelState.isThreadedEnabled() || pos == null) {
            return false;
        }
        ThreadedState st = getOrCreateState(self);
        if (st == null) {
            return false;
        }
        int x = pos.getX();
        // Match BlockPos.asLong()'s 12-bit signed Y so sy agrees with promoteToBitsets for all inputs.
        int y = (pos.getY() << 20) >> 20;
        int z = pos.getZ();
        int cx = x >> 4;
        int cz = z >> 4;
        long ck = ChunkPos.pack(cx, cz);
        int lx = x & 15;
        int lz = z & 15;
        int localKey = ((y & 0xFFF) << 8) | (lz << 4) | lx;
        int sy = y >> 4;
        int secIdx = ((y & 15) << 8) | (lz << 4) | lx;
        boolean added;
        boolean needFlush;
        synchronized (st) {
            ChunkBucket bucket = st.getOrCreateBucket(cx, cz, ck);
            added = bucket.add(localKey, sy, secIdx, st);
            if (added) {
                st.totalPending++;
            }
            st.hasPending = true;
            needFlush = st.totalPending >= MAX_PENDING_BLOCKS;
        }
        if (LightAccelState.STATS) {
            LightAccelState.threadedCheckBlockCoalesced.increment();
            if (!added) {
                LightAccelState.threadedCheckBlockDeduped.increment();
            }
        }
        if (needFlush) {
            onThreadedFlush(self);
        }
        return true;
    }

    /**
     * Head hook for {@code tryScheduleUpdate()} and all chunk/section lifecycle methods on
     * {@code ThreadedLevelLightEngine}. Flushes buffered {@code checkBlock} positions directly
     * from per-chunk buckets through vanilla's chunk-priority {@code addTask} with zero second-pass
     * re-bucketing, preserving exact causal ordering and {@code ChunkTaskDispatcher} priorities.
     */
    public static void onThreadedFlush(ThreadedLevelLightEngine self) {
        if (!(self instanceof LightStateHolder holder)) {
            return;
        }
        ThreadedState st = (ThreadedState) holder.marrow$getLightState();
        if (st == null || !st.hasPending) {
            return;
        }
        FlushedChunk single = null;
        FlushedChunk[] batch = null;
        int count;
        synchronized (st) {
            count = st.activeCount;
            if (count == 0) {
                st.hasPending = false;
                st.totalPending = 0;
                return;
            }
            if (count == 1) {
                ChunkBucket b = st.active[0];
                st.active[0] = null;
                single = b.detachAndRecycleBitsets(st);
                st.returnBucket(b);
            } else {
                batch = new FlushedChunk[count];
                for (int i = 0; i < count; i++) {
                    ChunkBucket b = st.active[i];
                    st.active[i] = null;
                    batch[i] = b.detachAndRecycleBitsets(st);
                    st.returnBucket(b);
                }
            }
            if (st.active.length > 64 && count > 64) {
                st.active = new ChunkBucket[16];
            }
            st.activeCount = 0;
            st.totalPending = 0;
            st.lastBucket = null;
            st.lastChunkKey = Long.MIN_VALUE;
            if (st.byChunk != null) {
                st.byChunk.clear();
                if (count > 64) {
                    st.byChunk.trim(32);
                }
            }
            st.hasPending = false;
        }
        if (LightAccelState.STATS) {
            LightAccelState.threadedFlushes.increment();
        }
        if (single != null) {
            submitChunkSlices(holder, st, single);
        } else {
            for (int i = 0; i < count; i++) {
                submitChunkSlices(holder, st, batch[i]);
            }
        }
    }

    /** Head hook for {@code ThreadedLevelLightEngine.close()}: releases any buffered positions. */
    public static void onThreadedClose(ThreadedLevelLightEngine self) {
        ThreadedState st = existingState(self);
        if (st == null) {
            return;
        }
        synchronized (st) {
            for (int i = 0; i < st.activeCount; i++) {
                st.active[i].releaseWithoutPool();
                st.active[i] = null;
            }
            if (st.active.length > 16) {
                st.active = new ChunkBucket[16];
            }
            st.activeCount = 0;
            st.totalPending = 0;
            st.lastBucket = null;
            st.lastChunkKey = Long.MIN_VALUE;
            if (st.byChunk != null) {
                st.byChunk.clear();
                st.byChunk = null;
            }
            Arrays.fill(st.bitsetPool, 0, st.bitsetPoolSize, null);
            st.bitsetPoolSize = 0;
            Arrays.fill(st.bucketPool, 0, st.bucketPoolSize, null);
            st.bucketPoolSize = 0;
            st.hasPending = false;
        }
    }

    private static void submitChunkSlices(LightStateHolder holder, ThreadedState st, FlushedChunk fc) {
        int len = fc.size;
        int[] keys = fc.keys;
        int cx = fc.cx;
        int cz = fc.cz;
        for (int off = 0; off < len; off += MAX_COALESCED_PER_BATCH) {
            final int start = off;
            final int end = Math.min(off + MAX_COALESCED_PER_BATCH, len);
            if (LightAccelState.STATS) {
                LightAccelState.threadedSlicesSubmitted.increment();
            }
            holder.marrow$addPreUpdateTask(cx, cz, () -> applyBlockCheckSlice(holder, st, cx, cz, keys, start, end));
        }
    }

    private static void applyBlockCheckSlice(
        LightStateHolder holder, ThreadedState st, int cx, int cz, int[] keys, int start, int end
    ) {
        BlockPos.MutableBlockPos mp = st.drainPos;
        if (mp == null) {
            mp = new BlockPos.MutableBlockPos();
            st.drainPos = mp;
        }
        int baseX = cx << 4;
        int baseZ = cz << 4;
        for (int i = start; i < end; i++) {
            int k = keys[i];
            mp.set(baseX | (k & 15), (k << 12) >> 20, baseZ | ((k >>> 4) & 15));
            holder.marrow$superCheckBlock(mp);
        }
    }

    /**
     * Head-veto hook for {@code ThreadedLevelLightEngine.runUpdate()}. Preserves vanilla's exact
     * {@code PRE_UPDATE} -> {@code super.runLightUpdates()} -> {@code POST_UPDATE} batch order
     * (capped at {@code 1000}) while replacing {@code ObjectListIterator.remove()} with a single
     * {@code ObjectArrayList.removeElements(0, done)} in {@code finally}.
     */
    @SuppressWarnings("unchecked")
    public static boolean onThreadedRunUpdate(ThreadedLevelLightEngine self) {
        if (!LightAccelState.isThreadedEnabled() || !(self instanceof LightStateHolder holder)) {
            return false;
        }
        if (LightAccelState.STATS) {
            LightAccelState.threadedRunUpdates.increment();
        }
        ObjectList<Pair<?, Runnable>> tasks = (ObjectList<Pair<?, Runnable>>) holder.marrow$lightTasks();
        int count = Math.min(tasks.size(), VANILLA_TASK_BATCH_SIZE);
        for (int i = 0; i < count; i++) {
            Pair<?, Runnable> p = tasks.get(i);
            if (((Enum<?>) p.getFirst()).ordinal() == 0) {
                p.getSecond().run();
            }
        }
        holder.marrow$superRunLightUpdates();
        int done = 0;
        try {
            while (done < count) {
                Pair<?, Runnable> p = tasks.get(done);
                done++;
                if (((Enum<?>) p.getFirst()).ordinal() == 1) {
                    p.getSecond().run();
                }
            }
        } finally {
            if (done > 0) {
                if (done == tasks.size()) {
                    tasks.clear();
                } else if (tasks instanceof ObjectArrayList<?> oal) {
                    oal.removeElements(0, done);
                } else {
                    tasks.subList(0, done).clear();
                }
            }
        }
        return true;
    }

    /** Package-private test helper returning the number of currently buffered positions. */
    static int pendingCountForTest(ThreadedLevelLightEngine self) {
        ThreadedState st = existingState(self);
        if (st == null) {
            return 0;
        }
        synchronized (st) {
            return st.totalPending;
        }
    }
}
