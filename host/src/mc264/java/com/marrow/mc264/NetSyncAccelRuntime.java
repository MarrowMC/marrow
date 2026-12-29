package com.marrow.mc264;

import com.marrow.hostcore.Mc264NetSyncAccelHooks.ChunkMapTrackingBridge;
import com.marrow.hostcore.Mc264NetSyncAccelHooks.PlayerChunkSenderBridge;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.List;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.stream.Stream;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/** Server-side callbacks for the optional 26.4.1 network synchronization hooks. */
public final class NetSyncAccelRuntime {
    private NetSyncAccelRuntime() {}

    private static final List<LevelChunk> EMPTY_CHUNK_LIST = Stream.<LevelChunk>empty().toList();
    private static final ThreadLocal<Min1Selector> MIN = ThreadLocal.withInitial(Min1Selector::new);
    private static final ThreadLocal<TopKScratch> TOP = ThreadLocal.withInitial(TopKScratch::new);

    /** A null result keeps the original stream path, including its argument validation order. */
    public static List<LevelChunk> onCollectChunksToSend(PlayerChunkSender sender, ChunkMap map, ChunkPos center) {
        if (!NetSyncAccelState.isChunkSenderEnabled()) return null;
        if (!(sender instanceof PlayerChunkSenderBridge bridge) || bridge.marrow$memoryConnection()) {
            return senderFallback();
        }
        int k = Mth.floor(bridge.marrow$batchQuota());
        if (k < 1 || k > 64 || (k > 1 && !NetSyncAccelState.isChunkSenderTopKEnabled())) {
            return senderFallback();
        }
        Object raw = bridge.marrow$pendingChunks();
        if (raw == null || raw.getClass() != LongOpenHashSet.class) return senderFallback();
        LongOpenHashSet pending = (LongOpenHashSet) raw;
        if (pending.size() <= k || center == null || map == null) return senderFallback();

        // The spliterator visits the table in stream order. The iterator scans backwards.
        if (k == 1) {
            Min1Selector selector = MIN.get();
            if (selector.inUse) selector = new Min1Selector();
            if (!selector.select(pending, center)) return EMPTY_CHUNK_LIST;
            if (NetSyncAccelState.STATS) NetSyncAccelState.senderK1Hits.increment();
            LevelChunk chunk = map.getChunkToSend(selector.bestKey);
            if (chunk == null) return EMPTY_CHUNK_LIST;
            pending.remove(chunk.getPos().pack());
            return Stream.of(chunk).toList();
        }

        TopKScratch scratch = TOP.get();
        if (scratch.inUse) scratch = new TopKScratch();
        long[] winners = scratch.select(pending, center, k);
        if (NetSyncAccelState.STATS) NetSyncAccelState.senderTopKHits.increment();
        LevelChunk[] chunks = new LevelChunk[k];
        int count = 0;
        for (long key : winners) {
            LevelChunk chunk = map.getChunkToSend(key);
            if (chunk != null) chunks[count++] = chunk;
        }
        // Vanilla finishes all lookups before the first removal, even when a lookup throws.
        for (int i = 0; i < count; i++) pending.remove(chunks[i].getPos().pack());
        return count == 0 ? EMPTY_CHUNK_LIST : Arrays.stream(chunks, 0, count).toList();
    }

    private static List<LevelChunk> senderFallback() {
        if (NetSyncAccelState.STATS) NetSyncAccelState.senderFallbacks.increment();
        return null;
    }

    static final class Min1Selector implements LongConsumer {
        private boolean inUse;
        private ChunkPos center;
        private boolean found;
        private int bestDist;
        private long bestKey;

        boolean select(LongOpenHashSet pending, ChunkPos pos) {
            inUse = true;
            try {
                center = pos;
                found = false;
                pending.spliterator().forEachRemaining((LongConsumer) this);
                return found;
            } finally {
                center = null;
                inUse = false;
            }
        }

        @Override public void accept(long key) {
            // Signed overflow can beat zero. Keep the first key at equal distance.
            int distance = center.distanceSquared(key);
            if (!found || distance < bestDist) {
                found = true;
                bestDist = distance;
                bestKey = key;
            }
        }
    }

    /**
     * Primitive equivalent of Guava 33.8.0-jre TopKSelector. Its partition swaps affect
     * ties, so a stable sort of the original input would produce different winners.
     */
    static final class TopKScratch implements LongConsumer {
        private final long[] keys = new long[128];
        private final int[] dists = new int[128];
        private boolean inUse;
        private ChunkPos center;
        private int k;
        private int size;
        private int threshold;

        long[] select(LongOpenHashSet pending, ChunkPos pos, int quota) {
            inUse = true;
            try {
                center = pos;
                k = quota;
                size = 0;
                threshold = Integer.MIN_VALUE;
                pending.spliterator().forEachRemaining((LongConsumer) this);
                stableSort(0, size);
                // Map lookups can reenter this sender and reuse both buffers.
                return Arrays.copyOf(keys, Math.min(size, k));
            } finally {
                center = null;
                inUse = false;
            }
        }

        @Override public void accept(long key) {
            int distance = center.distanceSquared(key);
            if (size < k) {
                threshold = Math.max(threshold, distance);
            } else if (distance >= threshold) {
                return;
            }
            keys[size] = key;
            dists[size++] = distance;
            if (size == 2 * k) trim();
        }

        private void trim() {
            int left = 0, right = size - 1, lowerBound = 0;
            int remaining = 3 * (32 - Integer.numberOfLeadingZeros(right - 1));
            while (left < right) {
                int pivot = partition(left, right, (left + right + 1) >>> 1);
                if (pivot > k) {
                    right = pivot - 1;
                } else if (pivot < k) {
                    left = Math.max(pivot, left + 1);
                    lowerBound = pivot;
                } else {
                    break;
                }
                if (--remaining == 0) {
                    stableSort(left, right + 1);
                    break;
                }
            }
            size = k;
            threshold = dists[lowerBound];
            for (int i = lowerBound + 1; i < k; i++) threshold = Math.max(threshold, dists[i]);
        }

        private int partition(int left, int right, int pivot) {
            int distance = dists[pivot];
            swap(pivot, right);
            int next = left;
            for (int i = left; i < right; i++) {
                if (dists[i] < distance) swap(next++, i);
            }
            swap(next, right);
            return next;
        }

        private void swap(int a, int b) {
            long key = keys[a];
            keys[a] = keys[b];
            keys[b] = key;
            int distance = dists[a];
            dists[a] = dists[b];
            dists[b] = distance;
        }

        private void stableSort(int start, int end) {
            for (int i = start + 1; i < end; i++) {
                int distance = dists[i];
                long key = keys[i];
                int j = i;
                while (j > start && dists[j - 1] > distance) {
                    dists[j] = dists[j - 1];
                    keys[j] = keys[j - 1];
                    j--;
                }
                dists[j] = distance;
                keys[j] = key;
            }
        }
    }

    private static final int[][] HALF_WIDTH = new int[33][];
    static {
        for (int r = 1; r <= 32; r++) {
            HALF_WIDTH[r] = new int[r + 2];
            for (int ax = 0; ax <= r + 1; ax++) {
                int dx = Math.max(0, ax - 2);
                // Strict squared distance < r*r with the two-chunk padding.
                HALF_WIDTH[r][ax] = 2 + (int) Math.sqrt(r * r - 1 - dx * dx);
            }
        }
    }

    static final class MoveState {
        int lastChunkX, lastChunkZ, leadX, leadZ;
        long lastNanos;
        double vx, vz;
        boolean initialized;

        boolean update(ChunkPos center, long now) {
            long dx = (long) center.x() - lastChunkX, dz = (long) center.z() - lastChunkZ;
            double dt = (now - lastNanos) * 1e-9;
            boolean reset = !initialized || Math.abs(dx) > 4L || Math.abs(dz) > 4L || dt <= 0 || dt > 3;
            if (!reset && dx == 0L && dz == 0L) {
                // Measure velocity and idle time from the last horizontal step.
                if (dt > 2) leadX = leadZ = 0;
                return true;
            }
            initialized = true;
            lastChunkX = center.x();
            lastChunkZ = center.z();
            lastNanos = now;
            if (reset) {
                vx = vz = 0;
                leadX = leadZ = 0;
                return false;
            }
            vx = (vx + dx / dt) * 0.5;
            vz = (vz + dz / dt) * 0.5;
            double speed = Math.hypot(vx, vz);
            if (speed < 0.25) {
                leadX = leadZ = 0;
                return true;
            }
            int mag = speed < 0.55 ? 1 : NetSyncAccelState.FORWARD_PRESEND_MAX_LEAD;
            int tx = (int) Math.round(vx / speed * mag);
            int tz = (int) Math.round(vz / speed * mag);
            // Rounding a diagonal of length two can leave both components at one.
            if (Math.abs(vx) >= Math.abs(vz)) tx = vx < 0 ? -mag : mag;
            if (Math.abs(vz) >= Math.abs(vx)) tz = vz < 0 ? -mag : mag;
            if (tx * dx + tz * dz > 0) {
                leadX = tx;
                leadZ = tz;
            }
            return true;
        }
    }

    private static final class Movement {
        static final WeakHashMap<ServerPlayer, MoveState> players = new WeakHashMap<>();
    }

    /**
     * Transient non-{@code Positioned} wrapper so {@code ChunkMap.applyChunkTrackingView} executes
     * synchronous {@code ForgetLevelChunk} drops before {@code ClientboundSetChunkCacheCenterPacket}
     * shifts the client's {@code ClientChunkCache.Storage.inRange} window. Never escapes
     * {@link #applyTrackingTransition}.
     */
    private record UncenteredView(ChunkTrackingView.Positioned target) implements ChunkTrackingView {
        @Override public boolean contains(int x, int z, boolean outer) {
            return target.contains(x, z, outer);
        }

        @Override public void forEach(Consumer<ChunkPos> consumer) {
            target.forEach(consumer);
        }
    }

    /**
     * Applies a tracking-view transition while ordering synchronous {@code ForgetLevelChunk} drops
     * ahead of {@code ClientboundSetChunkCacheCenterPacket}. In Minecraft 26.4.1,
     * {@code ChunkMap.applyChunkTrackingView} sends forgets immediately (via
     * {@code PlayerChunkSender.dropChunk}) and only queues additions into
     * {@code PlayerChunkSender.pendingChunks}, while {@code ClientChunkCache.drop} silently ignores
     * any chunk outside {@code |d| <= Math.max(2, rd) + 3} around the current {@code viewCenter}.
     */
    static void applyTrackingTransition(
        ChunkTrackingView old,
        ChunkTrackingView next,
        ChunkPos newCenter,
        Consumer<ChunkTrackingView> applyView,
        Consumer<ChunkTrackingView> setView,
        Consumer<ChunkPos> sendCenter
    ) {
        boolean centerChanged = !newCenter.equals(centerOf(old));
        if (next instanceof ChunkTrackingView.Positioned p) {
            if (old instanceof ForwardPresendView) {
                applyView.accept(new UncenteredView(p));
                setView.accept(p);
                if (centerChanged) {
                    sendCenter.accept(newCenter);
                }
            } else {
                applyView.accept(p);
            }
            return;
        }
        applyView.accept(next);
        if (centerChanged) {
            sendCenter.accept(newCenter);
        }
    }

    public static boolean onUpdateChunkTracking(ChunkMap map, ServerPlayer player) {
        if (player == null || player.connection == null || !(map instanceof ChunkMapTrackingBridge bridge)) {
            return false;
        }
        boolean enabled = NetSyncAccelState.isForwardPresendEnabled();
        ChunkTrackingView old = player.getChunkTrackingView();
        // Fast exit when disabled unless downgrading an already-installed ForwardPresendView so its
        // lead overhang is dropped before any ClientboundSetChunkCacheCenterPacket shifts viewCenter.
        if (!enabled && !(old instanceof ForwardPresendView)) {
            return false;
        }
        if (player.level() != bridge.marrow$level()) {
            Movement.players.remove(player);
            return false;
        }
        if (!(old instanceof ChunkTrackingView.Positioned) && !(old instanceof ForwardPresendView)) {
            Movement.players.remove(player);
            return false;
        }
        ChunkPos center = player.chunkPosition();
        if (center == null) {
            Movement.players.remove(player);
            return false;
        }
        int rd = bridge.marrow$getPlayerViewDistance(player);
        ChunkTrackingView next;
        if (!enabled || rd < 4 || rd > 32 || !supported(center, rd)) {
            Movement.players.remove(player);
            if (!(old instanceof ForwardPresendView)) return false;
            next = ChunkTrackingView.of(center, rd);
        } else {
            MoveState move = Movement.players.computeIfAbsent(player, ignored -> new MoveState());
            if (!move.update(center, System.nanoTime())) {
                if (!(old instanceof ForwardPresendView)) return false;
                next = ChunkTrackingView.of(center, rd);
            } else if (move.leadX == 0 && move.leadZ == 0) {
                if (old instanceof ChunkTrackingView.Positioned p && rd == p.viewDistance() && center.equals(p.center())) {
                    return true;
                }
                next = ChunkTrackingView.of(center, rd);
            } else {
                if (old instanceof ForwardPresendView f && rd == f.viewDistance && center.equals(f.center)
                    && move.leadX == f.leadX && move.leadZ == f.leadZ) return true;
                next = new ForwardPresendView(center, rd, move.leadX, move.leadZ);
            }
        }
        applyTrackingTransition(
            old, next, center,
            view -> bridge.marrow$applyChunkTrackingView(player, view),
            player::setChunkTrackingView,
            pos -> player.connection.send(new ClientboundSetChunkCacheCenterPacket(pos.x(), pos.z()))
        );
        if (next instanceof ForwardPresendView && NetSyncAccelState.STATS) {
            NetSyncAccelState.forwardPresendViews.increment();
        }
        return true;
    }

    static final class ForwardPresendView implements ChunkTrackingView {
        final ChunkPos center;
        final int viewDistance, leadX, leadZ;

        ForwardPresendView(ChunkPos center, int viewDistance, int leadX, int leadZ) {
            if (center == null || viewDistance < 1 || viewDistance > 32 || leadX < -2 || leadX > 2
                || leadZ < -2 || leadZ > 2 || (leadX == 0 && leadZ == 0)) throw new IllegalArgumentException();
            this.center = center;
            this.viewDistance = viewDistance;
            this.leadX = leadX;
            this.leadZ = leadZ;
        }

        @Override public boolean contains(int x, int z, boolean outer) {
            return ChunkTrackingView.isWithinDistance(center.x(), center.z(), viewDistance, x, z, outer)
                || ChunkTrackingView.isWithinDistance(center.x() + leadX, center.z() + leadZ, viewDistance, x, z, outer);
        }

        @Override public boolean isInViewDistance(int x, int z) {
            return contains(x, z, false);
        }

        @Override public void forEach(Consumer<ChunkPos> consumer) {
            scan(center, viewDistance, leadX, leadZ, consumer);
        }

        @Override public boolean equals(Object obj) {
            return obj instanceof ForwardPresendView other && center.equals(other.center)
                && viewDistance == other.viewDistance && leadX == other.leadX && leadZ == other.leadZ;
        }

        @Override public int hashCode() {
            return ((center.hashCode() * 31 + viewDistance) * 31 + leadX) * 31 + leadZ;
        }
    }

    private static ChunkPos centerOf(ChunkTrackingView view) {
        return view instanceof ChunkTrackingView.Positioned p ? p.center()
            : view instanceof ForwardPresendView f ? f.center : null;
    }

    // Pack inclusive z endpoints. Both half-widths are >= 2 and |leadZ| <= 2, so any
    // two nonempty slices overlap. An empty column has inverted endpoints.
    private static long column(ChunkPos c, int r, int lx, int lz, int x) {
        int dx = x - c.x();
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        if (Math.abs(dx) <= r + 1) {
            int w = HALF_WIDTH[r][Math.abs(dx)];
            lo = c.z() - w;
            hi = c.z() + w;
        }
        if ((lx != 0 || lz != 0) && Math.abs(dx - lx) <= r + 1) {
            int w = HALF_WIDTH[r][Math.abs(dx - lx)];
            lo = Math.min(lo, c.z() + lz - w);
            hi = Math.max(hi, c.z() + lz + w);
        }
        return ((long) lo << 32) | (hi & 0xffffffffL);
    }

    private static void scan(ChunkPos c, int r, int lx, int lz, Consumer<ChunkPos> out) {
        int end = c.x() + r + 1 + Math.max(0, lx);
        for (int x = c.x() - r - 1 + Math.min(0, lx); x <= end; x++) {
            long slice = column(c, r, lx, lz, x);
            emit(out, x, (int) (slice >> 32), (int) slice);
        }
    }

    public static boolean onTrackingViewDifference(ChunkTrackingView oldView, ChunkTrackingView newView,
                                                   Consumer<ChunkPos> onAdd, Consumer<ChunkPos> onRemove) {
        if (newView instanceof UncenteredView u) newView = u.target();
        ForwardPresendView a = oldView instanceof ForwardPresendView f ? f : null;
        ForwardPresendView b = newView instanceof ForwardPresendView f ? f : null;
        if (a == null && b == null && !NetSyncAccelState.isTrackingViewEnabled()) return false;
        if ((a == null && !(oldView instanceof ChunkTrackingView.Positioned))
            || (b == null && !(newView instanceof ChunkTrackingView.Positioned))) return trackingFallback();
        if (oldView.equals(newView)) {
            if (NetSyncAccelState.STATS) NetSyncAccelState.trackingViewEqualsHits.increment();
            return true;
        }
        if (onAdd == null || onRemove == null) return trackingFallback();
        ChunkPos c0 = centerOf(oldView), c1 = centerOf(newView);
        int r0 = a == null ? ((ChunkTrackingView.Positioned) oldView).viewDistance() : a.viewDistance;
        int r1 = b == null ? ((ChunkTrackingView.Positioned) newView).viewDistance() : b.viewDistance;
        if (!supported(c0, r0) || !supported(c1, r1)) return trackingFallback();
        int x0 = a == null ? 0 : a.leadX, z0 = a == null ? 0 : a.leadZ;
        int x1 = b == null ? 0 : b.leadX, z1 = b == null ? 0 : b.leadZ;
        int minX0 = c0.x() - r0 - 1 + Math.min(0, x0), maxX0 = c0.x() + r0 + 1 + Math.max(0, x0);
        int minX1 = c1.x() - r1 - 1 + Math.min(0, x1), maxX1 = c1.x() + r1 + 1 + Math.max(0, x1);
        // Skip teleport gaps and preserve vanilla removal-before-addition for disjoint squares.
        if (minX0 > maxX1 || maxX0 < minX1 || Math.abs(c0.z() - c1.z()) > r0 + r1 + 2 + Math.abs(z0) + Math.abs(z1)) {
            scan(c0, r0, x0, z0, onRemove);
            scan(c1, r1, x1, z1, onAdd);
            if (NetSyncAccelState.STATS) NetSyncAccelState.trackingViewFastHits.increment();
            return true;
        }
        for (int x = Math.min(minX0, minX1); x <= Math.max(maxX0, maxX1); x++) {
            long left = column(c0, r0, x0, z0, x), right = column(c1, r1, x1, z1, x);
            if (left == right) continue;
            int a0 = (int) (left >> 32), a1 = (int) left;
            int b0 = (int) (right >> 32), b1 = (int) right;
            if (a0 > a1) {
                emit(onAdd, x, b0, b1);
                continue;
            }
            if (b0 > b1) {
                emit(onRemove, x, a0, a1);
                continue;
            }
            // Clip each tail at the other interval. Disjoint intervals emit only their
            // nearer tails, in order, and the empty gap is skipped.
            if (a0 < b0) emit(onRemove, x, a0, Math.min(a1, b0 - 1));
            if (b0 < a0) emit(onAdd, x, b0, Math.min(b1, a0 - 1));
            if (a1 > b1) emit(onRemove, x, Math.max(a0, b1 + 1), a1);
            if (b1 > a1) emit(onAdd, x, Math.max(b0, a1 + 1), b1);
        }
        if (NetSyncAccelState.STATS) NetSyncAccelState.trackingViewFastHits.increment();
        return true;
    }

    private static boolean supported(ChunkPos center, int radius) {
        return center != null && radius >= 1 && radius <= 32
            && Math.abs((long) center.x()) <= 2_000_000L && Math.abs((long) center.z()) <= 2_000_000L;
    }

    private static boolean trackingFallback() {
        if (NetSyncAccelState.STATS) NetSyncAccelState.trackingViewFallbacks.increment();
        return false;
    }

    private static void emit(Consumer<ChunkPos> consumer, int x, int from, int to) {
        for (int z = from; z <= to; z++) consumer.accept(new ChunkPos(x, z));
    }
}
