package com.marrow.mc264;

import com.marrow.hostcore.Mc264LightAccelHooks.LightStateHolder;
import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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

    static final class ThreadedState {
        final LongOpenHashSet pendingBlocks = new LongOpenHashSet(256, 0.5f);
        /** Reused strictly on the engine's single-threaded {@code ConsecutiveExecutor}. */
        final BlockPos.MutableBlockPos drainPos = new BlockPos.MutableBlockPos();
        volatile boolean hasPending;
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
        long packed = pos.asLong();
        boolean added;
        boolean needFlush;
        synchronized (st) {
            added = st.pendingBlocks.add(packed);
            st.hasPending = true;
            needFlush = st.pendingBlocks.size() >= MAX_PENDING_BLOCKS;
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
     * {@code ThreadedLevelLightEngine}. Flushes buffered {@code checkBlock} positions grouped by
     * their own chunk coordinates through vanilla's chunk-priority {@code addTask} so causal
     * ordering and {@code ChunkTaskDispatcher} priorities stay identical to vanilla.
     */
    public static void onThreadedFlush(ThreadedLevelLightEngine self) {
        if (!(self instanceof LightStateHolder holder)) {
            return;
        }
        ThreadedState st = (ThreadedState) holder.marrow$getLightState();
        if (st == null || !st.hasPending) {
            return;
        }
        long[] snapshot;
        synchronized (st) {
            if (st.pendingBlocks.isEmpty()) {
                st.hasPending = false;
                return;
            }
            snapshot = st.pendingBlocks.toLongArray();
            st.pendingBlocks.clear();
            st.pendingBlocks.trim(512);
            st.hasPending = false;
        }
        if (LightAccelState.STATS) {
            LightAccelState.threadedFlushes.increment();
        }
        submitGroupedByChunk(holder, st, snapshot);
    }

    /** Head hook for {@code ThreadedLevelLightEngine.close()}: releases any buffered positions. */
    public static void onThreadedClose(ThreadedLevelLightEngine self) {
        ThreadedState st = existingState(self);
        if (st == null) {
            return;
        }
        synchronized (st) {
            st.pendingBlocks.clear();
            st.pendingBlocks.trim(0);
            st.hasPending = false;
        }
    }

    private static void submitGroupedByChunk(LightStateHolder holder, ThreadedState st, long[] snapshot) {
        int total = snapshot.length;
        if (total == 0) {
            return;
        }
        long firstChunk = chunkKeyOf(snapshot[0]);
        boolean singleChunk = true;
        for (int i = 1; i < total; i++) {
            if (chunkKeyOf(snapshot[i]) != firstChunk) {
                singleChunk = false;
                break;
            }
        }
        if (singleChunk) {
            submitChunkSlices(holder, st, ChunkPos.getX(firstChunk), ChunkPos.getZ(firstChunk), snapshot, total);
            return;
        }
        Long2ObjectOpenHashMap<LongArrayList> byChunk = new Long2ObjectOpenHashMap<>();
        for (int i = 0; i < total; i++) {
            long p = snapshot[i];
            long ck = chunkKeyOf(p);
            LongArrayList list = byChunk.get(ck);
            if (list == null) {
                list = new LongArrayList(16);
                byChunk.put(ck, list);
            }
            list.add(p);
        }
        for (Long2ObjectMap.Entry<LongArrayList> entry : byChunk.long2ObjectEntrySet()) {
            long ck = entry.getLongKey();
            LongArrayList list = entry.getValue();
            submitChunkSlices(holder, st, ChunkPos.getX(ck), ChunkPos.getZ(ck), list.elements(), list.size());
        }
    }

    private static long chunkKeyOf(long packedBlockPos) {
        return ChunkPos.pack(BlockPos.getX(packedBlockPos) >> 4, BlockPos.getZ(packedBlockPos) >> 4);
    }

    private static void submitChunkSlices(
        LightStateHolder holder, ThreadedState st, int cx, int cz, long[] positions, int length
    ) {
        for (int off = 0; off < length; off += MAX_COALESCED_PER_BATCH) {
            int end = Math.min(off + MAX_COALESCED_PER_BATCH, length);
            long[] slice = (off == 0 && end == positions.length)
                ? positions
                : Arrays.copyOfRange(positions, off, end);
            if (LightAccelState.STATS) {
                LightAccelState.threadedSlicesSubmitted.increment();
            }
            holder.marrow$addPreUpdateTask(cx, cz, () -> applyBlockCheckSlice(holder, st, slice));
        }
    }

    private static void applyBlockCheckSlice(LightStateHolder holder, ThreadedState st, long[] slice) {
        BlockPos.MutableBlockPos mp = st.drainPos;
        for (int i = 0; i < slice.length; i++) {
            mp.set(slice[i]);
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
            return st.pendingBlocks.size();
        }
    }
}
