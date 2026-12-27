package com.marrow.mc264;

import com.marrow.hostcore.Mc264LightAccelHooks.BlockStorageMapBridge;
import com.marrow.hostcore.Mc264LightAccelHooks.CowStateHolder;
import com.marrow.hostcore.Mc264LightAccelHooks.LightEngineBridge;
import com.marrow.hostcore.Mc264LightAccelHooks.LightStateHolder;
import com.marrow.hostcore.Mc264LightAccelHooks.LightStorageBridge;
import com.marrow.hostcore.Mc264LightAccelHooks.SkyStorageMapBridge;
import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;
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
    private static final int[] DX = { 0, 0, 0, 0, -1, 1 };
    private static final int[] DY = { -1, 1, 0, 0, 0, 0 };
    private static final int[] DZ = { 0, 0, -1, 1, 0, 0 };
    private static final Long2ObjectOpenHashMap<DataLayer> EMPTY_STUB_MAP = new Long2ObjectOpenHashMap<>(0);

    private LightAccelRuntime() {}

    /** Lazy holder for {@code Blocks.AIR} and {@code Blocks.BEDROCK} (never triggers {@code Bootstrap} on load). */
    private static final class BlockHolder {
        static final BlockState AIR = Blocks.AIR.defaultBlockState();
        static final BlockState BEDROCK = Blocks.BEDROCK.defaultBlockState();
    }

    /** Lazy holder for {@code Direction} and {@code QueueEntry} constants so compile-only loads stay minimal. */
    private static final class BfsConstants {
        static final Direction[] DIRS = {
            Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST
        };
        static final Direction[] OPP_DIRS = {
            Direction.UP, Direction.DOWN, Direction.SOUTH, Direction.NORTH, Direction.EAST, Direction.WEST
        };
        static final long PULL_LIGHT_IN_ENTRY = LightEngine.QueueEntry.decreaseAllDirections(1);
        static final long REMOVE_TOP_SKY_SOURCE_ENTRY = LightEngine.QueueEntry.decreaseAllDirections(15);
        static final long REMOVE_SKY_SOURCE_ENTRY = LightEngine.QueueEntry.decreaseSkipOneDirection(15, Direction.UP);
        static final long ADD_SKY_SOURCE_ENTRY = LightEngine.QueueEntry.increaseSkipOneDirection(15, false, Direction.UP);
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

    // =========================================================================
    // 3. 64-Bucket Persistent COW DataLayerStorageMap (0.5f load factor)
    // =========================================================================

    static final class CowBuckets {
        static final int BUCKETS = 64;
        static final int MASK = BUCKETS - 1;
        private static final float BUCKET_LOAD_FACTOR = 0.5f;

        final Long2ObjectOpenHashMap<DataLayer>[] buckets;
        long dirtyMask;
        Long2ObjectOpenHashMap<DataLayer>[] lastSnapBuckets;
        boolean topSectionsDirty = true;
        Long2IntOpenHashMap lastSnapTopSections;
        int lastSnapLowestY = Integer.MIN_VALUE;

        @SuppressWarnings("unchecked")
        CowBuckets() {
            this.buckets = (Long2ObjectOpenHashMap<DataLayer>[]) new Long2ObjectOpenHashMap<?>[BUCKETS];
        }

        private CowBuckets(Long2ObjectOpenHashMap<DataLayer>[] buckets) {
            this.buckets = buckets;
        }

        /** Hashes chunk column {@code (cx, cz)} so all vertical sections of a column share 1 bucket. */
        static int bucketOf(long secPos) {
            int cx = (int) (secPos >> 42);
            int cz = (int) ((secPos << 22) >> 42);
            return ((cx * 73856093) ^ (cz * 19349663)) & MASK;
        }

        DataLayer get(long key) {
            Long2ObjectOpenHashMap<DataLayer> m = buckets[bucketOf(key)];
            return m == null ? null : m.get(key);
        }

        boolean contains(long key) {
            Long2ObjectOpenHashMap<DataLayer> m = buckets[bucketOf(key)];
            return m != null && m.containsKey(key);
        }

        void put(long key, DataLayer val) {
            int b = bucketOf(key);
            Long2ObjectOpenHashMap<DataLayer> m = buckets[b];
            if (m == null) {
                m = new Long2ObjectOpenHashMap<>(16, BUCKET_LOAD_FACTOR);
                buckets[b] = m;
            }
            dirtyMask |= (1L << b);
            m.put(key, val);
        }

        DataLayer remove(long key) {
            int b = bucketOf(key);
            Long2ObjectOpenHashMap<DataLayer> m = buckets[b];
            if (m == null) {
                return null;
            }
            dirtyMask |= (1L << b);
            return m.remove(key);
        }

        DataLayer copyDataLayer(long key) {
            int b = bucketOf(key);
            Long2ObjectOpenHashMap<DataLayer> m = buckets[b];
            dirtyMask |= (1L << b);
            DataLayer dl = m.get(key).copy();
            m.put(key, dl);
            return dl;
        }

        @SuppressWarnings("unchecked")
        CowBuckets snapshot() {
            long dm = this.dirtyMask;
            this.dirtyMask = 0L;
            Long2ObjectOpenHashMap<DataLayer>[] prev = this.lastSnapBuckets;
            Long2ObjectOpenHashMap<DataLayer>[] next;
            int clonedCount = 0;
            if (prev == null) {
                next = (Long2ObjectOpenHashMap<DataLayer>[]) new Long2ObjectOpenHashMap<?>[BUCKETS];
                for (int i = 0; i < BUCKETS; i++) {
                    Long2ObjectOpenHashMap<DataLayer> src = buckets[i];
                    if (src != null && !src.isEmpty()) {
                        next[i] = src.clone();
                        clonedCount++;
                    }
                }
            } else if (dm == 0L) {
                next = prev;
            } else {
                next = Arrays.copyOf(prev, BUCKETS);
                if (LightAccelState.STATS) {
                    clonedCount = Long.bitCount(dm);
                }
                while (dm != 0L) {
                    int b = Long.numberOfTrailingZeros(dm);
                    dm &= dm - 1L;
                    Long2ObjectOpenHashMap<DataLayer> src = buckets[b];
                    next[b] = (src == null || src.isEmpty()) ? null : src.clone();
                }
            }
            this.lastSnapBuckets = next;
            if (LightAccelState.STATS) {
                LightAccelState.cowSnapshots.increment();
                if (clonedCount > 0) {
                    LightAccelState.cowDirtyBucketsCloned.add(clonedCount);
                }
            }
            return new CowBuckets(next);
        }
    }

    /** Constructor tail hook for {@code DataLayerStorageMap.<init>}. */
    public static void onDataLayerMapInit(DataLayerStorageMap<?> self, Long2ObjectOpenHashMap<DataLayer> initial) {
        if (!LightAccelState.isCowEnabled() || initial == EMPTY_STUB_MAP || !(self instanceof CowStateHolder holder)) {
            return;
        }
        CowBuckets cb = new CowBuckets();
        if (initial != null && !initial.isEmpty()) {
            var it = initial.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                var e = it.next();
                cb.put(e.getLongKey(), e.getValue());
            }
        }
        holder.marrow$setCowState(cb);
    }

    /**
     * Marks {@code SkyDataLayerStorageMap.topSections} dirty whenever a sky section is added or
     * removed. Intentionally checks {@code cb != null} rather than {@code isCowEnabled()} so
     * toggling {@code lightAccel} off after map creation cannot leave a stale cached snapshot.
     */
    public static void markSkyTopSectionsDirty(SkyLightSectionStorage storage) {
        if (!(storage instanceof LightStorageBridge bridge)) {
            return;
        }
        Object upd = bridge.marrow$updatingSectionData();
        if (upd instanceof CowStateHolder holder) {
            CowBuckets cb = (CowBuckets) holder.marrow$getCowState();
            if (cb != null) {
                cb.topSectionsDirty = true;
            }
        }
    }

    /** Redirect target for {@code this.map.get(key)} inside {@code DataLayerStorageMap.getLayer}. */
    public static Object cowMapGet(Long2ObjectOpenHashMap<DataLayer> rawMap, long key, Object cowState) {
        return cowState != null ? ((CowBuckets) cowState).get(key) : rawMap.get(key);
    }

    /** Head hook for {@code DataLayerStorageMap.hasLayer} when COW buckets are attached. */
    public static boolean cowHasLayer(Object cowState, long key) {
        return ((CowBuckets) cowState).contains(key);
    }

    /** Head hook for {@code DataLayerStorageMap.setLayer} when COW buckets are attached. */
    public static void cowSetLayer(Object cowState, long key, DataLayer dl) {
        ((CowBuckets) cowState).put(key, dl);
    }

    /** Head hook for {@code DataLayerStorageMap.removeLayer} when COW buckets are attached. */
    public static DataLayer cowRemoveLayer(Object cowState, long key) {
        return ((CowBuckets) cowState).remove(key);
    }

    /** Head hook for {@code DataLayerStorageMap.copyDataLayer} when COW buckets are attached. */
    public static DataLayer cowCopyDataLayer(Object cowState, long key) {
        return ((CowBuckets) cowState).copyDataLayer(key);
    }

    /** Head hook for {@code BlockDataLayerStorageMap.copy()} when COW buckets are attached. */
    public static Object cowCopyBlockMap(DataLayerStorageMap<?> self, Object cowState) {
        Object copy = ((BlockStorageMapBridge) self).marrow$newBlockCowCopy(EMPTY_STUB_MAP);
        ((CowStateHolder) copy).marrow$setCowState(((CowBuckets) cowState).snapshot());
        return copy;
    }

    /** Head hook for {@code SkyDataLayerStorageMap.copy()} when COW buckets are attached. */
    public static Object cowCopySkyMap(DataLayerStorageMap<?> self, Object cowState) {
        CowBuckets cb = (CowBuckets) cowState;
        SkyStorageMapBridge bridge = (SkyStorageMapBridge) self;
        Long2IntOpenHashMap topSecs = (Long2IntOpenHashMap) bridge.marrow$topSections();
        int lowestY = bridge.marrow$currentLowestY();
        Long2IntOpenHashMap snapTop;
        if (cb.topSectionsDirty || cb.lastSnapTopSections == null || cb.lastSnapLowestY != lowestY) {
            snapTop = topSecs.clone();
            cb.lastSnapTopSections = snapTop;
            cb.lastSnapLowestY = lowestY;
            cb.topSectionsDirty = false;
            if (LightAccelState.STATS) {
                LightAccelState.cowTopSectionsClones.increment();
            }
        } else {
            snapTop = cb.lastSnapTopSections;
            if (LightAccelState.STATS) {
                LightAccelState.cowTopSectionsZeroCopy.increment();
            }
        }
        Object copy = bridge.marrow$newSkyCowCopy(EMPTY_STUB_MAP, snapTop, lowestY);
        ((CowStateHolder) copy).marrow$setCowState(cb.snapshot());
        return copy;
    }

    // =========================================================================
    // 4 & 5. Split, C2-inlineable BlockLightEngine & SkyLightEngine BFS
    // =========================================================================

    static final class EngineScratch {
        static final int SEC_CACHE_SIZE = 64;
        static final int SEC_CACHE_MASK = SEC_CACHE_SIZE - 1;
        static final int CHUNK_CACHE_SIZE = 64;
        static final int CHUNK_CACHE_MASK = CHUNK_CACHE_SIZE - 1;
        private static final int INITIAL_QUEUE_CAP = 2048;
        private static final int MAX_RETAINED_QUEUE_CAP = 524_288;

        final long[] secKey = new long[SEC_CACHE_SIZE];
        final DataLayer[] secDl = new DataLayer[SEC_CACHE_SIZE];
        final byte[][] secBytes = new byte[SEC_CACHE_SIZE][];
        final boolean[] secEmpty = new boolean[SEC_CACHE_SIZE];
        final LevelChunkSection[] secBlk = new LevelChunkSection[SEC_CACHE_SIZE];
        final boolean[] secBlkLoaded = new boolean[SEC_CACHE_SIZE];

        final long[] chkKey = new long[CHUNK_CACHE_SIZE];
        final LightChunk[] chkVal = new LightChunk[CHUNK_CACHE_SIZE];

        long[] decQ = new long[INITIAL_QUEUE_CAP];
        int decH;
        int decT;
        long[] incQ = new long[INITIAL_QUEUE_CAP];
        int incH;
        int incT;
        long lastAffectedSec = Long.MIN_VALUE;

        final LongOpenHashSet updatedSkyCols = new LongOpenHashSet(64, 0.5f);
        final BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();

        EngineScratch() {
            clearCaches();
        }

        void clearCaches() {
            Arrays.fill(secKey, Long.MIN_VALUE);
            Arrays.fill(secDl, null);
            Arrays.fill(secBytes, null);
            Arrays.fill(secEmpty, false);
            Arrays.fill(secBlk, null);
            Arrays.fill(secBlkLoaded, false);
            Arrays.fill(chkKey, Long.MIN_VALUE);
            Arrays.fill(chkVal, null);
            lastAffectedSec = Long.MIN_VALUE;
            decH = 0;
            decT = 0;
            incH = 0;
            incT = 0;
            if (decQ.length > MAX_RETAINED_QUEUE_CAP) {
                decQ = new long[INITIAL_QUEUE_CAP];
            }
            if (incQ.length > MAX_RETAINED_QUEUE_CAP) {
                incQ = new long[INITIAL_QUEUE_CAP];
            }
        }

        static int secSlot(int sx, int sy, int sz) {
            return ((sx * 73856093) ^ (sy * 19349663) ^ (sz * 83492791)) & SEC_CACHE_MASK;
        }

        void pushDec(long pos, long entry) {
            int t = decT;
            if (t + 2 > decQ.length) {
                int h = decH;
                if (h >= (decQ.length >>> 1)) {
                    int live = t - h;
                    System.arraycopy(decQ, h, decQ, 0, live);
                    decH = 0;
                    t = live;
                } else {
                    decQ = Arrays.copyOf(decQ, decQ.length << 1);
                }
            }
            decQ[t] = pos;
            decQ[t + 1] = entry;
            decT = t + 2;
        }

        void pushInc(long pos, long entry) {
            int t = incT;
            if (t + 2 > incQ.length) {
                int h = incH;
                if (h >= (incQ.length >>> 1)) {
                    int live = t - h;
                    System.arraycopy(incQ, h, incQ, 0, live);
                    incH = 0;
                    t = live;
                } else {
                    incQ = Arrays.copyOf(incQ, incQ.length << 1);
                }
            }
            incQ[t] = pos;
            incQ[t + 1] = entry;
            incT = t + 2;
        }

        int fetchSec(DataLayerStorageMap<?> updMap, CowBuckets cow, int sx, int sy, int sz) {
            long k = SectionPos.asLong(sx, sy, sz);
            int s = secSlot(sx, sy, sz);
            if (secKey[s] == k) {
                return s;
            }
            DataLayer dl = (cow != null) ? cow.get(k) : updMap.getLayer(k);
            secKey[s] = k;
            secDl[s] = dl;
            secBytes[s] = null;
            secEmpty[s] = (dl == null || dl.isEmpty());
            secBlk[s] = null;
            secBlkLoaded[s] = false;
            return s;
        }

        byte[] ensureWritable(DataLayerStorageMap<?> updMap, CowBuckets cow, LongSet changed, int s, long k) {
            if (secKey[s] != k) {
                DataLayer dl = (cow != null) ? cow.get(k) : updMap.getLayer(k);
                secKey[s] = k;
                secDl[s] = dl;
                secBytes[s] = null;
                secEmpty[s] = (dl == null || dl.isEmpty());
                secBlk[s] = null;
                secBlkLoaded[s] = false;
            }
            byte[] b = secBytes[s];
            if (b != null) {
                return b;
            }
            DataLayer dl = secDl[s];
            if (changed.add(k)) {
                if (cow != null) {
                    dl = cow.copyDataLayer(k);
                    // Invalidate DataLayerStorageMap's 2-slot cache so subsequent vanilla reads
                    // (e.g. markNewInconsistencies or fallthrough) never see the pre-copy layer.
                    updMap.clearCache();
                } else {
                    dl = updMap.copyDataLayer(k);
                }
                secDl[s] = dl;
            }
            b = dl.getData();
            secBytes[s] = b;
            secEmpty[s] = false;
            return b;
        }

        LightChunk getChunk(LightChunkGetter src, int cx, int cz) {
            long k = ChunkPos.pack(cx, cz);
            int s = ((cx * 73856093) ^ (cz * 19349663)) & CHUNK_CACHE_MASK;
            if (chkKey[s] == k) {
                return chkVal[s];
            }
            LightChunk c = src.getChunkForLighting(cx, cz);
            chkKey[s] = k;
            chkVal[s] = c;
            return c;
        }

        LevelChunkSection getBlkSec(LightChunkGetter src, int s, int sx, int sy, int sz) {
            if (secBlkLoaded[s]) {
                return secBlk[s];
            }
            LightChunk c = getChunk(src, sx, sz);
            LevelChunkSection bs = null;
            if (c instanceof ChunkAccess ca) {
                int idx = sy - ca.getMinSectionY();
                if (idx >= 0 && idx < ca.getSectionsCount()) {
                    bs = ca.getSection(idx);
                }
            }
            secBlk[s] = bs;
            secBlkLoaded[s] = true;
            return bs;
        }

        BlockState getBlockState(
            LightChunkGetter src, int s, int sx, int sy, int sz, int x, int y, int z,
            BlockState air, BlockState bedrock
        ) {
            LevelChunkSection bs = getBlkSec(src, s, sx, sy, sz);
            if (bs != null) {
                return bs.hasOnlyAir() ? air : bs.getBlockState(x & 15, y & 15, z & 15);
            }
            LightChunk c = getChunk(src, sx, sz);
            if (c == null) {
                return bedrock;
            }
            if (c instanceof ChunkAccess) {
                return air;
            }
            return c.getBlockState(mp.set(x, y, z));
        }

        void markAffected(LongSet affected, long k, int x, int y, int z) {
            int lx = x & 15;
            int ly = y & 15;
            int lz = z & 15;
            if (lx > 0 && lx < 15 && ly > 0 && ly < 15 && lz > 0 && lz < 15) {
                if (k != lastAffectedSec) {
                    affected.add(k);
                    lastAffectedSec = k;
                }
            } else {
                SectionPos.aroundAndAtBlockPos(x, y, z, affected::add);
                lastAffectedSec = k;
            }
        }

        void markAffectedStrip(LongSet affected, long sk, int x, int z, int yLo, int yHi, boolean onEdgeXZ) {
            if (!onEdgeXZ && (yLo & 15) > 0 && (yHi & 15) < 15) {
                if (sk != lastAffectedSec) {
                    affected.add(sk);
                    lastAffectedSec = sk;
                }
            } else {
                SectionPos.aroundAndAtBlockPos(x, yLo, z, affected::add);
                if (yHi != yLo) {
                    SectionPos.aroundAndAtBlockPos(x, yHi, z, affected::add);
                }
                lastAffectedSec = sk;
            }
        }
    }

    private static EngineScratch scratchOf(LightEngineBridge bridge) {
        EngineScratch s = (EngineScratch) bridge.marrow$getEngineScratch();
        if (s == null) {
            s = new EngineScratch();
            bridge.marrow$setEngineScratch(s);
        }
        return s;
    }

    private static CowBuckets cowOf(DataLayerStorageMap<?> map) {
        return (map instanceof CowStateHolder holder) ? (CowBuckets) holder.marrow$getCowState() : null;
    }

    private static int getNibble(byte[] arr, int lx, int ly, int lz) {
        int li = (ly << 8) | (lz << 4) | lx;
        int b = arr[li >>> 1];
        return ((li & 1) == 0 ? b : (b >>> 4)) & 15;
    }

    private static void setNibble(byte[] arr, int lx, int ly, int lz, int val) {
        int li = (ly << 8) | (lz << 4) | lx;
        int bi = li >>> 1;
        int old = arr[bi];
        arr[bi] = (byte) ((li & 1) == 0 ? ((old & 0xF0) | (val & 15)) : ((old & 0x0F) | ((val & 15) << 4)));
    }

    private static int fastGetEmission(
        LightChunkGetter chunkSrc, LongSet colsWithSrc, long posLong,
        int sx, int sz, BlockState st, BlockState air
    ) {
        if (st == air) {
            return 0;
        }
        int em = Mc264BlockExtras.hasAnyLightImitates()
            ? Mc264BlockExtras.getBlockLightEmission(st, chunkSrc, posLong)
            : st.getLightEmission();
        if (em <= 0) {
            return 0;
        }
        return colsWithSrc.contains(SectionPos.getZeroNode(sx, sz)) ? em : 0;
    }

    /**
     * Head hook for {@code LightEngine.runLightUpdates()}. Returns {@code -1} to fall through to
     * vanilla when disabled, on idle swaps, or on large initial worldgen seed batches.
     */
    public static int runLightUpdates(LightEngine<?, ?> self) {
        if (!(self instanceof LightEngineBridge bridge)) {
            return -1;
        }
        if (self instanceof BlockLightEngine ble && LightAccelState.isBlockBfsEnabled()) {
            return runBlockLightUpdates(ble, bridge);
        }
        if (self instanceof SkyLightEngine sle && LightAccelState.isSkyBfsEnabled()) {
            return runSkyLightUpdates(sle, bridge);
        }
        return -1;
    }

    private static int runBlockLightUpdates(BlockLightEngine ble, LightEngineBridge engBridge) {
        LongOpenHashSet nodes = (LongOpenHashSet) engBridge.marrow$blockNodesToCheck();
        LongArrayFIFOQueue vanDec = (LongArrayFIFOQueue) engBridge.marrow$decreaseQueue();
        LongArrayFIFOQueue vanInc = (LongArrayFIFOQueue) engBridge.marrow$increaseQueue();
        if (nodes.isEmpty() && vanDec.isEmpty() && (vanInc.isEmpty() || vanInc.size() > 512)) {
            return -1;
        }
        if (!(engBridge.marrow$storage() instanceof LightStorageBridge stBridge)) {
            return -1;
        }
        if (LightAccelState.STATS) {
            LightAccelState.blockBfsRuns.increment();
        }
        EngineScratch sc = scratchOf(engBridge);
        sc.clearCaches();
        int steps = 0;
        try {
            LightChunkGetter chunkSrc = (LightChunkGetter) engBridge.marrow$chunkSource();
            DataLayerStorageMap<?> updMap = (DataLayerStorageMap<?>) stBridge.marrow$updatingSectionData();
            CowBuckets cow = cowOf(updMap);
            LongSet changed = (LongSet) stBridge.marrow$changedSections();
            LongSet affected = (LongSet) stBridge.marrow$affectedSections();
            LongSet colsWithSrc = (LongSet) stBridge.marrow$columnsWithSources();

            while (!vanDec.isEmpty()) {
                sc.pushDec(vanDec.dequeueLong(), vanDec.dequeueLong());
            }
            while (!vanInc.isEmpty()) {
                sc.pushInc(vanInc.dequeueLong(), vanInc.dequeueLong());
            }

            BlockState air = BlockHolder.AIR;
            BlockState bedrock = BlockHolder.BEDROCK;
            if (!nodes.isEmpty()) {
                blockCheckNodes(sc, chunkSrc, updMap, cow, changed, affected, colsWithSrc, nodes, air, bedrock);
            }
            if (sc.decH < sc.decT) {
                steps += blockPropagateDecrease(sc, chunkSrc, updMap, cow, changed, affected, colsWithSrc, air, bedrock);
            }
            if (sc.incH < sc.incT) {
                steps += blockPropagateIncrease(sc, chunkSrc, updMap, cow, changed, affected, air, bedrock);
            }
        } finally {
            sc.clearCaches();
        }
        engBridge.marrow$clearChunkCache();
        stBridge.marrow$markNewInconsistencies(ble);
        stBridge.marrow$swapSectionMap();
        return steps;
    }

    private static void blockCheckNodes(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap,
        CowBuckets cow, LongSet changed, LongSet affected, LongSet colsWithSrc,
        LongOpenHashSet nodes, BlockState air, BlockState bedrock
    ) {
        LongIterator it = nodes.iterator();
        while (it.hasNext()) {
            long pos = it.nextLong();
            int x = BlockPos.getX(pos);
            int y = BlockPos.getY(pos);
            int z = BlockPos.getZ(pos);
            int sx = x >> 4, sy = y >> 4, sz = z >> 4;
            int s = sc.fetchSec(updMap, cow, sx, sy, sz);
            DataLayer dl = sc.secDl[s];
            if (dl == null) {
                continue;
            }
            long sk = sc.secKey[s];
            BlockState st = sc.getBlockState(chunkSrc, s, sx, sy, sz, x, y, z, air, bedrock);
            int em = fastGetEmission(chunkSrc, colsWithSrc, pos, sx, sz, st, air);
            int old = sc.secEmpty[s]
                ? 0
                : (sc.secBytes[s] != null
                    ? getNibble(sc.secBytes[s], x & 15, y & 15, z & 15)
                    : dl.get(x & 15, y & 15, z & 15));
            if (em < old) {
                byte[] wb = sc.ensureWritable(updMap, cow, changed, s, sk);
                setNibble(wb, x & 15, y & 15, z & 15, 0);
                sc.markAffected(affected, sk, x, y, z);
                sc.pushDec(pos, LightEngine.QueueEntry.decreaseAllDirections(old));
            } else {
                sc.pushDec(pos, BfsConstants.PULL_LIGHT_IN_ENTRY);
            }
            if (em > 0) {
                sc.pushInc(pos, LightEngine.QueueEntry.increaseLightFromEmission(em, isEmptyShape(st)));
            }
        }
        nodes.clear();
        nodes.trim(512);
    }

    private static int blockPropagateDecrease(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap,
        CowBuckets cow, LongSet changed, LongSet affected, LongSet colsWithSrc,
        BlockState air, BlockState bedrock
    ) {
        Direction[] oppDirs = BfsConstants.OPP_DIRS;
        int steps = 0;
        while (sc.decH < sc.decT) {
            long pos = sc.decQ[sc.decH++];
            long entry = sc.decQ[sc.decH++];
            int thr = LightEngine.QueueEntry.getFromLevel(entry) - 1;
            int px = BlockPos.getX(pos), py = BlockPos.getY(pos), pz = BlockPos.getZ(pos);
            int psx = px >> 4, psy = py >> 4, psz = pz >> 4;
            int ps = sc.fetchSec(updMap, cow, psx, psy, psz);
            long pk = sc.secKey[ps];
            DataLayer pDl = sc.secDl[ps];
            byte[] pBytes = sc.secBytes[ps];
            boolean pEmpty = sc.secEmpty[ps];
            LevelChunkSection pBlk = sc.getBlkSec(chunkSrc, ps, psx, psy, psz);

            for (int d = 0; d < 6; d++) {
                if ((entry & (1L << (d + 4))) == 0L) continue;
                int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                int nsx = nx >> 4, nsy = ny >> 4, nsz = nz >> 4;
                boolean sameSec = (nsx == psx && nsy == psy && nsz == psz);
                int ns;
                long nk;
                DataLayer nDl;
                byte[] nBytes;
                if (sameSec) {
                    if (pEmpty) continue;
                    ns = ps; nk = pk; nDl = pDl; nBytes = pBytes;
                } else {
                    ns = sc.fetchSec(updMap, cow, nsx, nsy, nsz);
                    if (sc.secEmpty[ns]) continue;
                    nDl = sc.secDl[ns]; nk = sc.secKey[ns]; nBytes = sc.secBytes[ns];
                }
                int nOld = (nBytes != null)
                    ? getNibble(nBytes, nx & 15, ny & 15, nz & 15)
                    : nDl.get(nx & 15, ny & 15, nz & 15);
                if (nOld == 0) continue;
                long nPos = BlockPos.asLong(nx, ny, nz);
                if (nOld <= thr) {
                    LevelChunkSection nBlk = sameSec ? pBlk : sc.getBlkSec(chunkSrc, ns, nsx, nsy, nsz);
                    BlockState nSt = (nBlk != null)
                        ? (nBlk.hasOnlyAir() ? air : nBlk.getBlockState(nx & 15, ny & 15, nz & 15))
                        : sc.getBlockState(chunkSrc, ns, nsx, nsy, nsz, nx, ny, nz, air, bedrock);
                    int em = fastGetEmission(chunkSrc, colsWithSrc, nPos, nsx, nsz, nSt, air);
                    byte[] wb = (nBytes != null) ? nBytes : sc.ensureWritable(updMap, cow, changed, ns, nk);
                    if (sameSec) { pBytes = wb; pEmpty = false; }
                    setNibble(wb, nx & 15, ny & 15, nz & 15, 0);
                    sc.markAffected(affected, nk, nx, ny, nz);
                    if (em < nOld) {
                        sc.pushDec(nPos, LightEngine.QueueEntry.decreaseSkipOneDirection(nOld, oppDirs[d]));
                    }
                    if (em > 0) {
                        sc.pushInc(nPos, LightEngine.QueueEntry.increaseLightFromEmission(em, isEmptyShape(nSt)));
                    }
                } else {
                    sc.pushInc(nPos, LightEngine.QueueEntry.increaseOnlyOneDirection(nOld, false, oppDirs[d]));
                }
            }
            steps++;
        }
        sc.decH = 0;
        sc.decT = 0;
        return steps;
    }

    private static int blockPropagateIncrease(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap,
        CowBuckets cow, LongSet changed, LongSet affected,
        BlockState air, BlockState bedrock
    ) {
        Direction[] dirs = BfsConstants.DIRS;
        Direction[] oppDirs = BfsConstants.OPP_DIRS;
        int steps = 0;
        while (sc.incH < sc.incT) {
            long pos = sc.incQ[sc.incH++];
            long entry = sc.incQ[sc.incH++];
            int px = BlockPos.getX(pos), py = BlockPos.getY(pos), pz = BlockPos.getZ(pos);
            int psx = px >> 4, psy = py >> 4, psz = pz >> 4;
            int ps = sc.fetchSec(updMap, cow, psx, psy, psz);
            DataLayer pDl = sc.secDl[ps];
            if (pDl == null) {
                steps++;
                continue;
            }
            byte[] pBytes = sc.secBytes[ps];
            boolean pEmpty = sc.secEmpty[ps];
            int stored = pEmpty
                ? 0
                : (pBytes != null ? getNibble(pBytes, px & 15, py & 15, pz & 15) : pDl.get(px & 15, py & 15, pz & 15));
            int fromLvl = (int) (entry & 15L);
            long pk = sc.secKey[ps];
            if ((entry & 2048L) != 0L && stored < fromLvl) {
                pBytes = sc.ensureWritable(updMap, cow, changed, ps, pk);
                pEmpty = false;
                setNibble(pBytes, px & 15, py & 15, pz & 15, fromLvl);
                sc.markAffected(affected, pk, px, py, pz);
                stored = fromLvl;
            }
            if (stored == fromLvl) {
                BlockState fromState = null;
                boolean fromEmpty = (entry & 1024L) != 0L;
                int maxNbr = fromLvl - 1;
                LevelChunkSection pBlk = sc.getBlkSec(chunkSrc, ps, psx, psy, psz);

                for (int d = 0; d < 6; d++) {
                    if ((entry & (1L << (d + 4))) == 0L) continue;
                    int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                    int nsx = nx >> 4, nsy = ny >> 4, nsz = nz >> 4;
                    boolean sameSec = (nsx == psx && nsy == psy && nsz == psz);
                    int ns;
                    long nk;
                    DataLayer nDl;
                    byte[] nBytes;
                    boolean nSecEmpty;
                    if (sameSec) {
                        ns = ps; nk = pk; nDl = pDl; nBytes = pBytes; nSecEmpty = pEmpty;
                    } else {
                        ns = sc.fetchSec(updMap, cow, nsx, nsy, nsz);
                        nDl = sc.secDl[ns];
                        if (nDl == null) continue;
                        nk = sc.secKey[ns]; nBytes = sc.secBytes[ns]; nSecEmpty = sc.secEmpty[ns];
                    }
                    int nOld = nSecEmpty
                        ? 0
                        : (nBytes != null
                            ? getNibble(nBytes, nx & 15, ny & 15, nz & 15)
                            : nDl.get(nx & 15, ny & 15, nz & 15));
                    if (maxNbr <= nOld) continue;

                    LevelChunkSection nBlk = sameSec ? pBlk : sc.getBlkSec(chunkSrc, ns, nsx, nsy, nsz);
                    BlockState nSt;
                    int newLvl;
                    boolean nEmpty;
                    if (nBlk != null && nBlk.hasOnlyAir()) {
                        nSt = air; newLvl = maxNbr; nEmpty = true;
                    } else {
                        nSt = (nBlk != null)
                            ? nBlk.getBlockState(nx & 15, ny & 15, nz & 15)
                            : sc.getBlockState(chunkSrc, ns, nsx, nsy, nsz, nx, ny, nz, air, bedrock);
                        newLvl = fromLvl - Math.max(1, nSt.getLightDampening());
                        if (newLvl <= nOld) continue;
                        nEmpty = isEmptyShape(nSt);
                    }
                    if (!fromEmpty || !nEmpty) {
                        if (fromState == null) {
                            fromState = fromEmpty
                                ? air
                                : sc.getBlockState(chunkSrc, ps, psx, psy, psz, px, py, pz, air, bedrock);
                        }
                        if (Shapes.faceShapeOccludes(
                            LightEngine.getOcclusionShape(fromState, dirs[d]),
                            LightEngine.getOcclusionShape(nSt, oppDirs[d]))) {
                            continue;
                        }
                    }
                    byte[] wb = (nBytes != null) ? nBytes : sc.ensureWritable(updMap, cow, changed, ns, nk);
                    if (sameSec) { pBytes = wb; pEmpty = false; }
                    setNibble(wb, nx & 15, ny & 15, nz & 15, newLvl);
                    sc.markAffected(affected, nk, nx, ny, nz);
                    if (newLvl > 1) {
                        sc.pushInc(BlockPos.asLong(nx, ny, nz),
                            LightEngine.QueueEntry.increaseSkipOneDirection(newLvl, nEmpty, oppDirs[d]));
                    }
                }
            }
            steps++;
        }
        sc.incH = 0;
        sc.incT = 0;
        return steps;
    }

    private static int getLowestSkyY(EngineScratch sc, LightChunkGetter src, int bx, int bz, int fallback) {
        LightChunk c = sc.getChunk(src, bx >> 4, bz >> 4);
        if (c == null) return fallback;
        ChunkSkyLightSources cs = c.getSkyLightSources();
        return cs == null ? fallback : cs.getLowestSourceY(bx & 15, bz & 15);
    }

    private static int runSkyLightUpdates(SkyLightEngine sle, LightEngineBridge engBridge) {
        LongOpenHashSet nodes = (LongOpenHashSet) engBridge.marrow$blockNodesToCheck();
        LongArrayFIFOQueue vanDec = (LongArrayFIFOQueue) engBridge.marrow$decreaseQueue();
        LongArrayFIFOQueue vanInc = (LongArrayFIFOQueue) engBridge.marrow$increaseQueue();
        if (nodes.isEmpty() && vanDec.isEmpty() && (vanInc.isEmpty() || vanInc.size() > 512)) {
            return -1;
        }
        if (!(engBridge.marrow$storage() instanceof LightStorageBridge stBridge)) {
            return -1;
        }
        DataLayerStorageMap<?> updMap = (DataLayerStorageMap<?>) stBridge.marrow$updatingSectionData();
        if (!(updMap instanceof SkyStorageMapBridge skyMapBridge)) {
            return -1;
        }
        if (LightAccelState.STATS) {
            LightAccelState.skyBfsRuns.increment();
        }
        EngineScratch sc = scratchOf(engBridge);
        sc.clearCaches();
        int steps = 0;
        try {
            LightChunkGetter chunkSrc = (LightChunkGetter) engBridge.marrow$chunkSource();
            CowBuckets cow = cowOf(updMap);
            LongSet changed = (LongSet) stBridge.marrow$changedSections();
            LongSet affected = (LongSet) stBridge.marrow$affectedSections();
            LongSet colsWithSrc = (LongSet) stBridge.marrow$columnsWithSources();
            Long2IntOpenHashMap topSecs = (Long2IntOpenHashMap) skyMapBridge.marrow$topSections();
            int curLowestSecY = skyMapBridge.marrow$currentLowestY();

            while (!vanDec.isEmpty()) {
                sc.pushDec(vanDec.dequeueLong(), vanDec.dequeueLong());
            }
            while (!vanInc.isEmpty()) {
                sc.pushInc(vanInc.dequeueLong(), vanInc.dequeueLong());
            }

            if (!nodes.isEmpty()) {
                skyCheckNodes(sc, chunkSrc, updMap, cow, changed, affected, colsWithSrc, topSecs, curLowestSecY, nodes);
            }
            if (sc.decH < sc.decT) {
                steps += skyPropagateDecrease(sc, updMap, cow, changed, affected, curLowestSecY);
            }
            if (sc.incH < sc.incT) {
                steps += skyPropagateIncrease(
                    sc, chunkSrc, updMap, cow, changed, affected, curLowestSecY, BlockHolder.AIR, BlockHolder.BEDROCK);
            }
        } finally {
            sc.clearCaches();
        }
        engBridge.marrow$clearChunkCache();
        stBridge.marrow$markNewInconsistencies(sle);
        stBridge.marrow$swapSectionMap();
        return steps;
    }

    private static void skyCheckNodes(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        LongSet changed, LongSet affected, LongSet colsWithSrc, Long2IntOpenHashMap topSecs,
        int curLowestSecY, LongOpenHashSet nodes
    ) {
        // SkyLightSectionStorage initializes currentLowestY to Integer.MAX_VALUE before any section exists.
        int botBlock = (curLowestSecY == Integer.MAX_VALUE) ? Integer.MAX_VALUE : (curLowestSecY << 4);
        LongOpenHashSet updatedCols = sc.updatedSkyCols;
        updatedCols.clear();
        LongIterator it = nodes.iterator();
        while (it.hasNext()) {
            long pos = it.nextLong();
            int x = BlockPos.getX(pos), y = BlockPos.getY(pos), z = BlockPos.getZ(pos);
            int sx = x >> 4, sy = y >> 4, sz = z >> 4;
            long colKey = SectionPos.getZeroNode(sx, sz);
            boolean colOn = colsWithSrc.contains(colKey);
            int lowestY = colOn ? getLowestSkyY(sc, chunkSrc, x, z, Integer.MAX_VALUE) : Integer.MAX_VALUE;
            if (lowestY != Integer.MAX_VALUE) {
                long xzKey = (((long) x) << 32) | (z & 0xFFFF_FFFFL);
                if (updatedCols.add(xzKey)) {
                    updateSkyColumnFast(
                        sc, chunkSrc, updMap, cow, changed, affected, topSecs,
                        curLowestSecY, botBlock, x, z, sx, sz, colKey, lowestY);
                } else if (LightAccelState.STATS) {
                    LightAccelState.skyColumnDedupSkips.increment();
                }
            }
            int s = sc.fetchSec(updMap, cow, sx, sy, sz);
            DataLayer dl = sc.secDl[s];
            if (dl == null) continue;
            if (y >= lowestY) {
                sc.pushDec(pos, BfsConstants.REMOVE_SKY_SOURCE_ENTRY);
                sc.pushInc(pos, BfsConstants.ADD_SKY_SOURCE_ENTRY);
            } else {
                int old = sc.secEmpty[s]
                    ? 0
                    : (sc.secBytes[s] != null
                        ? getNibble(sc.secBytes[s], x & 15, y & 15, z & 15)
                        : dl.get(x & 15, y & 15, z & 15));
                if (old > 0) {
                    long sk = sc.secKey[s];
                    byte[] wb = sc.ensureWritable(updMap, cow, changed, s, sk);
                    setNibble(wb, x & 15, y & 15, z & 15, 0);
                    sc.markAffected(affected, sk, x, y, z);
                    sc.pushDec(pos, LightEngine.QueueEntry.decreaseAllDirections(old));
                } else {
                    sc.pushDec(pos, BfsConstants.PULL_LIGHT_IN_ENTRY);
                }
            }
        }
        nodes.clear();
        nodes.trim(512);
        updatedCols.clear();
        updatedCols.trim(256);
    }

    private static void updateSkyColumnFast(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        LongSet changed, LongSet affected, Long2IntOpenHashMap topSecs, int curLowestSecY, int botBlock,
        int x, int z, int sx, int sz, long colKey, int lowestY
    ) {
        int lx = x & 15, lz = z & 15;
        boolean onEdgeXZ = (lx == 0 || lx == 15 || lz == 0 || lz == 15);
        if (lowestY > botBlock) {
            int startY = lowestY - 1;
            int rsy = startY >> 4;
            remLoop:
            while (rsy >= curLowestSecY) {
                int rs = sc.fetchSec(updMap, cow, sx, rsy, sz);
                DataLayer rdl = sc.secDl[rs];
                if (rdl != null) {
                    if (sc.secEmpty[rs]) break remLoop;
                    long rsk = sc.secKey[rs];
                    int secBot = rsy << 4;
                    int yTop = Math.min(secBot + 15, startY);
                    byte[] wb = sc.secBytes[rs];
                    boolean touched = false;
                    for (int ry = yTop; ry >= secBot; ry--) {
                        int val = (wb != null) ? getNibble(wb, lx, ry & 15, lz) : rdl.get(lx, ry & 15, lz);
                        if (val != 15) {
                            if (touched) sc.markAffectedStrip(affected, rsk, x, z, ry + 1, yTop, onEdgeXZ);
                            break remLoop;
                        }
                        if (wb == null) wb = sc.ensureWritable(updMap, cow, changed, rs, rsk);
                        setNibble(wb, lx, ry & 15, lz, 0);
                        touched = true;
                        sc.pushDec(BlockPos.asLong(x, ry, z),
                            (ry == startY) ? BfsConstants.REMOVE_TOP_SKY_SOURCE_ENTRY : BfsConstants.REMOVE_SKY_SOURCE_ENTRY);
                    }
                    if (touched) sc.markAffectedStrip(affected, rsk, x, z, secBot, yTop, onEdgeXZ);
                }
                rsy--;
            }
        }
        int maxNbr = Math.max(
            Math.max(getLowestSkyY(sc, chunkSrc, x - 1, z, Integer.MIN_VALUE),
                getLowestSkyY(sc, chunkSrc, x + 1, z, Integer.MIN_VALUE)),
            Math.max(getLowestSkyY(sc, chunkSrc, x, z - 1, Integer.MIN_VALUE),
                getLowestSkyY(sc, chunkSrc, x, z + 1, Integer.MIN_VALUE)));
        int startY = Math.max(lowestY, botBlock);
        int asy = startY >> 4;
        int topSy = topSecs.get(colKey);
        if (topSy != curLowestSecY) {
            addLoop:
            while (asy < topSy) {
                int as = sc.fetchSec(updMap, cow, sx, asy, sz);
                DataLayer adl = sc.secDl[as];
                if (adl != null) {
                    long ask = sc.secKey[as];
                    int secBot = asy << 4;
                    int secTop = secBot + 15;
                    int yStart = Math.max(secBot, startY);
                    byte[] wb = sc.secBytes[as];
                    boolean touched = false;
                    for (int ay = yStart; ay <= secTop; ay++) {
                        int val = sc.secEmpty[as]
                            ? 0
                            : (wb != null ? getNibble(wb, lx, ay & 15, lz) : adl.get(lx, ay & 15, lz));
                        if (val == 15) {
                            if (touched) sc.markAffectedStrip(affected, ask, x, z, yStart, ay - 1, onEdgeXZ);
                            break addLoop;
                        }
                        if (wb == null) wb = sc.ensureWritable(updMap, cow, changed, as, ask);
                        setNibble(wb, lx, ay & 15, lz, 15);
                        touched = true;
                        if (ay < maxNbr || ay == lowestY) {
                            sc.pushInc(BlockPos.asLong(x, ay, z), BfsConstants.ADD_SKY_SOURCE_ENTRY);
                        }
                    }
                    if (touched) sc.markAffectedStrip(affected, ask, x, z, yStart, secTop, onEdgeXZ);
                }
                asy++;
            }
        }
    }

    private static int skyPropagateDecrease(
        EngineScratch sc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        LongSet changed, LongSet affected, int curLowestSecY
    ) {
        Direction[] oppDirs = BfsConstants.OPP_DIRS;
        int steps = 0;
        while (sc.decH < sc.decT) {
            long pos = sc.decQ[sc.decH++];
            long entry = sc.decQ[sc.decH++];
            int px = BlockPos.getX(pos), py = BlockPos.getY(pos), pz = BlockPos.getZ(pos);
            int psx = px >> 4, psy = py >> 4, psz = pz >> 4;
            int emptyBelow = ((py & 15) == 0)
                ? countEmptyBelow(sc, updMap, cow, curLowestSecY, px, pz, psx, psy, psz)
                : 0;
            int thr = ((int) (entry & 15L)) - 1;
            int ps = sc.fetchSec(updMap, cow, psx, psy, psz);
            long pk = sc.secKey[ps];
            DataLayer pDl = sc.secDl[ps];
            byte[] pBytes = sc.secBytes[ps];
            boolean pEmpty = sc.secEmpty[ps];

            for (int d = 0; d < 6; d++) {
                if ((entry & (1L << (d + 4))) == 0L) continue;
                int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                int nsx = nx >> 4, nsy = ny >> 4, nsz = nz >> 4;
                boolean sameSec = (nsx == psx && nsy == psy && nsz == psz);
                int ns;
                long nk;
                DataLayer nDl;
                byte[] nBytes;
                if (sameSec) {
                    if (pEmpty) continue;
                    ns = ps; nk = pk; nDl = pDl; nBytes = pBytes;
                } else {
                    ns = sc.fetchSec(updMap, cow, nsx, nsy, nsz);
                    if (sc.secEmpty[ns]) continue;
                    nDl = sc.secDl[ns]; nk = sc.secKey[ns]; nBytes = sc.secBytes[ns];
                }
                int nOld = (nBytes != null)
                    ? getNibble(nBytes, nx & 15, ny & 15, nz & 15)
                    : nDl.get(nx & 15, ny & 15, nz & 15);
                if (nOld == 0) continue;
                long nPos = BlockPos.asLong(nx, ny, nz);
                if (nOld <= thr) {
                    byte[] wb = (nBytes != null) ? nBytes : sc.ensureWritable(updMap, cow, changed, ns, nk);
                    if (sameSec) { pBytes = wb; pEmpty = false; }
                    setNibble(wb, nx & 15, ny & 15, nz & 15, 0);
                    sc.markAffected(affected, nk, nx, ny, nz);
                    sc.pushDec(nPos, LightEngine.QueueEntry.decreaseSkipOneDirection(nOld, oppDirs[d]));
                    if (emptyBelow != 0) {
                        propagateFromEmpty(sc, updMap, cow, changed, affected, nx, ny, nz, d, nOld, false, emptyBelow);
                        // propagateFromEmpty probes non-adjacent sections that can alias/evict slot ps.
                        if (sc.secKey[ps] != pk) {
                            ps = sc.fetchSec(updMap, cow, psx, psy, psz);
                            pDl = sc.secDl[ps];
                            pBytes = sc.secBytes[ps];
                            pEmpty = sc.secEmpty[ps];
                        }
                    }
                } else {
                    sc.pushInc(nPos, LightEngine.QueueEntry.increaseOnlyOneDirection(nOld, false, oppDirs[d]));
                }
            }
            steps++;
        }
        sc.decH = 0;
        sc.decT = 0;
        return steps;
    }

    private static int skyPropagateIncrease(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        LongSet changed, LongSet affected, int curLowestSecY, BlockState air, BlockState bedrock
    ) {
        Direction[] dirs = BfsConstants.DIRS;
        Direction[] oppDirs = BfsConstants.OPP_DIRS;
        int steps = 0;
        while (sc.incH < sc.incT) {
            long pos = sc.incQ[sc.incH++];
            long entry = sc.incQ[sc.incH++];
            int px = BlockPos.getX(pos), py = BlockPos.getY(pos), pz = BlockPos.getZ(pos);
            int psx = px >> 4, psy = py >> 4, psz = pz >> 4;
            int ps = sc.fetchSec(updMap, cow, psx, psy, psz);
            DataLayer pDl = sc.secDl[ps];
            if (pDl == null) {
                steps++;
                continue;
            }
            byte[] pBytes = sc.secBytes[ps];
            boolean pEmpty = sc.secEmpty[ps];
            int stored = pEmpty
                ? 0
                : (pBytes != null ? getNibble(pBytes, px & 15, py & 15, pz & 15) : pDl.get(px & 15, py & 15, pz & 15));
            int fromLvl = (int) (entry & 15L);
            long pk = sc.secKey[ps];
            if ((entry & 2048L) != 0L && stored < fromLvl) {
                pBytes = sc.ensureWritable(updMap, cow, changed, ps, pk);
                pEmpty = false;
                setNibble(pBytes, px & 15, py & 15, pz & 15, fromLvl);
                sc.markAffected(affected, pk, px, py, pz);
                stored = fromLvl;
            }
            if (stored == fromLvl) {
                BlockState fromState = null;
                int emptyBelow = ((py & 15) == 0)
                    ? countEmptyBelow(sc, updMap, cow, curLowestSecY, px, pz, psx, psy, psz)
                    : 0;
                // countEmptyBelow probes (psx, psy - k, psz) which can alias/evict slot ps for even k.
                if (sc.secKey[ps] != pk) {
                    ps = sc.fetchSec(updMap, cow, psx, psy, psz);
                    pDl = sc.secDl[ps];
                    pBytes = sc.secBytes[ps];
                    pEmpty = sc.secEmpty[ps];
                }
                boolean fromEmpty = (entry & 1024L) != 0L;
                int maxNbr = fromLvl - 1;
                LevelChunkSection pBlk = sc.getBlkSec(chunkSrc, ps, psx, psy, psz);

                for (int d = 0; d < 6; d++) {
                    if ((entry & (1L << (d + 4))) == 0L) continue;
                    int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                    int nsx = nx >> 4, nsy = ny >> 4, nsz = nz >> 4;
                    boolean sameSec = (nsx == psx && nsy == psy && nsz == psz);
                    int ns;
                    long nk;
                    DataLayer nDl;
                    byte[] nBytes;
                    boolean nSecEmpty;
                    if (sameSec) {
                        ns = ps; nk = pk; nDl = pDl; nBytes = pBytes; nSecEmpty = pEmpty;
                    } else {
                        ns = sc.fetchSec(updMap, cow, nsx, nsy, nsz);
                        nDl = sc.secDl[ns];
                        if (nDl == null) continue;
                        nk = sc.secKey[ns]; nBytes = sc.secBytes[ns]; nSecEmpty = sc.secEmpty[ns];
                    }
                    int nOld = nSecEmpty
                        ? 0
                        : (nBytes != null
                            ? getNibble(nBytes, nx & 15, ny & 15, nz & 15)
                            : nDl.get(nx & 15, ny & 15, nz & 15));
                    if (maxNbr <= nOld) continue;

                    LevelChunkSection nBlk = sameSec ? pBlk : sc.getBlkSec(chunkSrc, ns, nsx, nsy, nsz);
                    BlockState nSt;
                    int newLvl;
                    boolean nEmpty;
                    if (nBlk != null && nBlk.hasOnlyAir()) {
                        nSt = air; newLvl = maxNbr; nEmpty = true;
                    } else {
                        nSt = (nBlk != null)
                            ? nBlk.getBlockState(nx & 15, ny & 15, nz & 15)
                            : sc.getBlockState(chunkSrc, ns, nsx, nsy, nsz, nx, ny, nz, air, bedrock);
                        newLvl = fromLvl - Math.max(1, nSt.getLightDampening());
                        if (newLvl <= nOld) continue;
                        nEmpty = isEmptyShape(nSt);
                    }
                    if (!fromEmpty || !nEmpty) {
                        if (fromState == null) {
                            fromState = fromEmpty
                                ? air
                                : sc.getBlockState(chunkSrc, ps, psx, psy, psz, px, py, pz, air, bedrock);
                        }
                        if (Shapes.faceShapeOccludes(
                            LightEngine.getOcclusionShape(fromState, dirs[d]),
                            LightEngine.getOcclusionShape(nSt, oppDirs[d]))) {
                            continue;
                        }
                    }
                    byte[] wb = (nBytes != null) ? nBytes : sc.ensureWritable(updMap, cow, changed, ns, nk);
                    if (sameSec) { pBytes = wb; pEmpty = false; }
                    setNibble(wb, nx & 15, ny & 15, nz & 15, newLvl);
                    sc.markAffected(affected, nk, nx, ny, nz);
                    if (newLvl > 1) {
                        sc.pushInc(BlockPos.asLong(nx, ny, nz),
                            LightEngine.QueueEntry.increaseSkipOneDirection(newLvl, nEmpty, oppDirs[d]));
                    }
                    if (emptyBelow != 0) {
                        propagateFromEmpty(sc, updMap, cow, changed, affected, nx, ny, nz, d, newLvl, true, emptyBelow);
                        // propagateFromEmpty probes non-adjacent sections that can alias/evict slot ps.
                        if (sc.secKey[ps] != pk) {
                            ps = sc.fetchSec(updMap, cow, psx, psy, psz);
                            pDl = sc.secDl[ps];
                            pBytes = sc.secBytes[ps];
                            pEmpty = sc.secEmpty[ps];
                            pBlk = sc.getBlkSec(chunkSrc, ps, psx, psy, psz);
                        }
                    }
                }
            }
            steps++;
        }
        sc.incH = 0;
        sc.incT = 0;
        return steps;
    }

    private static int countEmptyBelow(
        EngineScratch sc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        int curLowestSecY, int px, int pz, int psx, int psy, int psz
    ) {
        int lx = px & 15, lz = pz & 15;
        if (lx == 0 || lx == 15 || lz == 0 || lz == 15) {
            int count = 0;
            while (psy - count - 1 >= curLowestSecY) {
                int s = sc.fetchSec(updMap, cow, psx, psy - count - 1, psz);
                if (sc.secDl[s] != null) break;
                count++;
            }
            return count;
        }
        return 0;
    }

    private static void propagateFromEmpty(
        EngineScratch sc, DataLayerStorageMap<?> updMap, CowBuckets cow, LongSet changed, LongSet affected,
        int nx, int ny, int nz, int dirIdx, int level, boolean increase, int emptyCount
    ) {
        int lx = nx & 15, lz = nz & 15;
        boolean crossed = switch (dirIdx) {
            case 2 -> lz == 15;
            case 3 -> lz == 0;
            case 4 -> lx == 15;
            case 5 -> lx == 0;
            default -> false;
        };
        if (!crossed) return;
        int nsx = nx >> 4, nsz = nz >> 4;
        int topSy = (ny >> 4) - 1;
        int botSy = topSy - emptyCount + 1;
        boolean onEdgeXZ = (lx == 0 || lx == 15 || lz == 0 || lz == 15);
        Direction opp = BfsConstants.OPP_DIRS[dirIdx];
        long qEntry = increase
            ? LightEngine.QueueEntry.increaseSkipOneDirection(level, true, opp)
            : LightEngine.QueueEntry.decreaseSkipOneDirection(level, opp);
        int writeVal = increase ? level : 0;
        boolean doEnqueue = !increase || level > 1;
        for (int sy = topSy; sy >= botSy; sy--) {
            int s = sc.fetchSec(updMap, cow, nsx, sy, nsz);
            if (sc.secDl[s] == null) continue;
            long sk = sc.secKey[s];
            byte[] wb = sc.ensureWritable(updMap, cow, changed, s, sk);
            int y0 = sy << 4;
            for (int ly = 15; ly >= 0; ly--) {
                setNibble(wb, lx, ly, lz, writeVal);
                if (doEnqueue) {
                    if (increase) sc.pushInc(BlockPos.asLong(nx, y0 + ly, nz), qEntry);
                    else sc.pushDec(BlockPos.asLong(nx, y0 + ly, nz), qEntry);
                }
            }
            sc.markAffectedStrip(affected, sk, nx, nz, y0, y0 + 15, onEdgeXZ);
        }
    }
}
