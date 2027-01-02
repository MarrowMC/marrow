package com.marrow.mc264;

import com.marrow.hostcore.Mc264TickAccelHooks;
import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteMaps;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.function.LongPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;

/** Direct-typed factories and small-queue operations for the 26.4.1 server tick scheduler. */
public final class TickAccelRuntime {
    /** Matches {@code ChunkLevel.isBlockTicking(int)} ({@code level <= 32}), pinned by {@code Mc264TickAccelHooksTest}. */
    private static final int BLOCK_TICKING_LEVEL = 32;

    private TickAccelRuntime() {}

    public static <T> List<SavedTick<T>> tryPackSmall(
        Queue<ScheduledTick<T>> tickQueue, List<SavedTick<T>> pendingTicks, long gameTime
    ) {
        if (!TickAccelState.isPackEnabled() || pendingTicks != null) return null;
        int size = tickQueue.size();
        if (size > 1) return null;
        if (TickAccelState.STATS) TickAccelState.smallPacks.increment();
        var out = new ArrayList<SavedTick<T>>(size);
        if (size == 1) {
            ScheduledTick<T> head = tickQueue.peek();
            if (head != null) out.add(head.toSavedTick(gameTime));
        }
        return out;
    }

    /**
     * Binds a vanilla {@link ServerLevel}'s block and fluid {@code LevelTicks} instances directly
     * to its {@code SimulationChunkTracker.chunks} map via an instance field on {@code LevelTicks}.
     * Holds zero static references so unloaded dimensions are collected normally.
     */
    public static void bindSimChunks(Object level, Object blockTicks, Object fluidTicks, Object chunkSource) {
        if (level == null || level.getClass() != ServerLevel.class) return;
        if (chunkSource == null || chunkSource.getClass() != ServerChunkCache.class) return;
        ChunkMap chunkMap = ((ServerChunkCache) chunkSource).chunkMap;
        if (chunkMap == null || chunkMap.getClass() != ChunkMap.class) return;
        DistanceManager dm = chunkMap.getDistanceManager();
        if (dm == null) return;
        Class<?> dmClass = dm.getClass();
        if (dmClass != DistanceManager.class && dmClass.getEnclosingClass() != ChunkMap.class) return;
        if (!(dm instanceof Mc264TickAccelHooks.SimChunksBridge bridge)) return;
        Object chunks = bridge.marrow$getSimChunks();
        if (!(chunks instanceof Long2ByteMap)) return;
        if (blockTicks instanceof Mc264TickAccelHooks.SimChunksTarget target) {
            target.marrow$setSimChunks(chunks);
        }
        if (fluidTicks instanceof Mc264TickAccelHooks.SimChunksTarget target) {
            target.marrow$setSimChunks(chunks);
        }
    }

    /**
     * Iterates {@code SimulationChunkTracker.chunks} instead of {@code nextTickForContainer} when
     * the simulation-range chunk map is strictly smaller than the pending-container map.
     *
     * <p>For a vanilla {@link ServerLevel}, {@code isPositionTickingWithEntitiesLoaded(pos)} implies
     * {@code DistanceManager.inBlockTickingRange(pos)}, which holds iff {@code pos} is present in
     * {@code simChunks} with {@code level <= 32} ({@code ChunkLevel.isBlockTicking}). Out-of-range containers stay
     * untouched in {@code nextTickForContainer} and are validated, repaired, or drained as soon as
     * they enter simulation range (or when {@code simChunks.size() >= nextTickForContainer.size()}).
     */
    public static <T> boolean trySortFromSimChunks(
        Object simChunksObj,
        long gameTime,
        Long2LongMap nextTickForContainer,
        Long2ObjectMap<LevelChunkTicks<T>> allContainers,
        LongPredicate tickCheck,
        Queue<LevelChunkTicks<T>> containersToTick
    ) {
        if (!TickAccelState.isSimEnabled() || !(simChunksObj instanceof Long2ByteMap simChunks)) {
            return false;
        }
        if (simChunks.size() >= nextTickForContainer.size()) {
            return false;
        }
        if (TickAccelState.STATS) TickAccelState.simScans.increment();
        boolean maxTime = gameTime == Long.MAX_VALUE;
        ObjectIterator<Long2ByteMap.Entry> it = Long2ByteMaps.fastIterator(simChunks);
        while (it.hasNext()) {
            Long2ByteMap.Entry entry = it.next();
            if (entry.getByteValue() > BLOCK_TICKING_LEVEL) {
                continue;
            }
            long pos = entry.getLongKey();
            long nextTick = nextTickForContainer.get(pos);
            if (nextTick > gameTime
                || (maxTime && nextTick == Long.MAX_VALUE && !nextTickForContainer.containsKey(pos))) {
                continue;
            }
            LevelChunkTicks<T> container = allContainers.get(pos);
            if (container == null) {
                nextTickForContainer.remove(pos);
            } else {
                ScheduledTick<T> head = container.peek();
                if (head == null) {
                    nextTickForContainer.remove(pos);
                } else if (head.triggerTick() > gameTime) {
                    nextTickForContainer.put(pos, head.triggerTick());
                } else if (tickCheck.test(pos)) {
                    nextTickForContainer.remove(pos);
                    containersToTick.add(container);
                }
            }
        }
        return true;
    }

    public static Set<ScheduledTick<?>> newTickPositionSet(Hash.Strategy<ScheduledTick<?>> strategy) {
        return TickAccelState.isProbeEnabled() ? new TickPositionSet(strategy) : new ObjectOpenCustomHashSet<>(strategy);
    }

    /** Same table layout, iteration order, and resize thresholds as fastutil 8.5.19. */
    public static final class TickPositionSet extends ObjectOpenCustomHashSet<ScheduledTick<?>> {
        private static final long serialVersionUID = 1L;

        public TickPositionSet(Hash.Strategy<ScheduledTick<?>> strategy) {
            super(strategy);
        }

        private boolean standard(BlockPos pos, Object type) {
            return strategy == ScheduledTick.UNIQUE_TICK_HASH && type != null && pos != null
                && (pos.getClass() == BlockPos.class || pos.getClass() == BlockPos.MutableBlockPos.class);
        }

        public boolean containsPosType(BlockPos pos, Object type) {
            if (!TickAccelState.isProbeEnabled() || !standard(pos, type)) {
                return super.contains(ScheduledTick.probe(type, pos));
            }
            if (TickAccelState.STATS) TickAccelState.probes.increment();
            if (size == 0) {
                // Fastutil hashes even a miss in an empty table.
                type.hashCode();
                return false;
            }
            return find(pos, type, false) >= 0;
        }

        // A miss returns the complement of the insertion slot. Fastutil stores an Object[] even
        // for a typed set. Read through Object[] to avoid a compiler-generated array downcast.
        private int find(BlockPos pos, Object type, boolean inserting) {
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            int hash = 31 * ((y + z * 31) * 31 + x) + type.hashCode();
            Object[] table = key;
            int slot = HashCommon.mix(hash) & mask;
            while (table[slot] != null) {
                ScheduledTick<?> curr = (ScheduledTick<?>) table[slot];
                if (curr.type() == type) {
                    BlockPos cp = curr.pos();
                    // add compares stored.equals(incoming), while contains and remove use the reverse.
                    if (inserting && cp.getClass() != BlockPos.class) {
                        if (cp.equals(pos)) return slot;
                    } else if (cp.getX() == x && cp.getY() == y && cp.getZ() == z) {
                        return slot;
                    }
                }
                slot = (slot + 1) & mask;
            }
            return ~slot;
        }

        @Override
        public boolean add(ScheduledTick<?> tick) {
            if (!TickAccelState.isProbeEnabled() || tick == null || !standard(tick.pos(), tick.type())) {
                return super.add(tick);
            }
            int slot = find(tick.pos(), tick.type(), true);
            if (slot >= 0) return false;
            Object[] table = key;
            table[~slot] = tick;
            if (size++ >= maxFill) rehash(HashCommon.arraySize(size + 1, f));
            return true;
        }

        @Override
        public boolean remove(Object value) {
            if (!TickAccelState.isProbeEnabled() || !(value instanceof ScheduledTick<?> tick)
                || !standard(tick.pos(), tick.type())) {
                return super.remove(value);
            }
            int slot = find(tick.pos(), tick.type(), false);
            if (slot < 0) return false;
            size--;
            shiftKeys(slot);
            if (n > minN && size < maxFill / 4 && n > 16) rehash(n / 2);
            return true;
        }
    }
}
