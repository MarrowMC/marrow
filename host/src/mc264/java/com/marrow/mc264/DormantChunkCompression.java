package com.marrow.mc264;

import com.marrow.hostcore.Mc264WorldgenAccelHooks.PackBridge;
import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * Budgeted dormant-chunk {@link SimpleBitStorage} compressor for server and client worlds.
 *
 * <p>Opt-in via {@code -Dmarrow.accel.worldgen.compress_dormant=true} (with worldgen acceleration
 * active). Compresses non-uniform block-state {@code PalettedContainer} arrays in chunks that have
 * settled outside active simulation / camera range:
 * <ul>
 *   <li>Server: chunks outside {@code simulationDistance} ({@code !level.shouldTickBlocksAt(key)},
 *       i.e. neither block-ticking nor entity-ticking) after a {@value #SERVER_GRACE_TICKS}-tick
 *       grace period so initial lighting, network send, and chunk-mirror ingest run uncompressed.</li>
 *   <li>Client: chunks beyond {@value #CLIENT_ACTIVE_RADIUS} chunks (Chebyshev) from the camera
 *       after a {@value #CLIENT_GRACE_TICKS}-tick grace period so initial arrival visibility and
 *       section meshing complete uncompressed.</li>
 * </ul>
 * With cold_spill enabled, spill settled chunks as a unit. Keep client chunks with block entities
 * or missing neighbors resident. Prefetch as players or the camera move.
 * Stores only primitive chunk coordinates and target ticks (no strong {@code LevelChunk}
 * references) and caps work per tick to keep MSPT and frame pacing flat.
 */
final class DormantChunkCompression {

    static final long SERVER_GRACE_TICKS = 80L;
    static final long SERVER_RESPILL_TICKS = 160L;
    static final long CLIENT_GRACE_TICKS = 60L;
    static final long CLIENT_RECHECK_TICKS = CLIENT_GRACE_TICKS;
    static final long CLIENT_RESPILL_TICKS = 160L;
    static final int CLIENT_ACTIVE_RADIUS = 12;
    static final int CLIENT_COLD_RADIUS = 20;
    static final int CLIENT_PREFETCH_RADIUS = 18;
    static final int MAX_CHUNKS_PER_TICK = 128;
    static final long SERVER_BUDGET_NS = 1_500_000L;
    static final long CLIENT_BUDGET_NS = 750_000L;
    static final long PREFETCH_BUDGET_NS = 400_000L;
    private static final int INITIAL_RING_CAP = 256;
    private static final int MAX_RING_CAP = 65_536;

    private static final ThreadLocal<Object[]> TL_SNAP =
        ThreadLocal.withInitial(() -> new Object[2]);

    // Server ticks and off-thread faults share the class monitor.
    private static final WeakHashMap<ServerLevel, PendingRing> SERVER_RINGS = new WeakHashMap<>();
    private static final WeakHashMap<ServerPlayer, Prefetch> SERVER_PREFETCH = new WeakHashMap<>();
    private static volatile boolean serverHasPending;
    private static volatile boolean serverSpillActive;
    private static long serverTick;

    // Only the render thread drains the requeue buffer or changes the active level.
    private static WeakReference<Level> activeClientLevel = new WeakReference<>(null);
    private static final PendingRing CLIENT_RING = new PendingRing();
    private static final PendingRing CLIENT_REQUEUE = new PendingRing();
    private static final Prefetch CLIENT_PREFETCH = new Prefetch();
    private static volatile boolean clientHasPending;
    private static long clientTick;

    static boolean isAnyPolicyEnabled() {
        return WorldgenAccelState.isCompressDormantEnabled() || WorldgenAccelState.isColdSpillEnabled();
    }

    private DormantChunkCompression() {}

    /** Primitive circular FIFO of (chunkPosLong, eligibleTick) pairs with bounded capacity. */
    static final class PendingRing {
        private long[] keys = new long[INITIAL_RING_CAP];
        private long[] ticks = new long[INITIAL_RING_CAP];
        private int head;
        private int tail;
        private int size;

        boolean isEmpty() {
            return size == 0;
        }

        int size() {
            return size;
        }

        void clear() {
            head = 0;
            tail = 0;
            size = 0;
            if (keys.length > INITIAL_RING_CAP * 4) {
                keys = new long[INITIAL_RING_CAP];
                ticks = new long[INITIAL_RING_CAP];
            }
        }

        void enqueue(long chunkKey, long eligibleTick) {
            if (size == keys.length) {
                if (keys.length < MAX_RING_CAP) {
                    grow();
                } else {
                    // Drop oldest entry when saturated to bound memory strictly.
                    head = (head + 1) & (keys.length - 1);
                    size--;
                }
            }
            keys[tail] = chunkKey;
            ticks[tail] = eligibleTick;
            tail = (tail + 1) & (keys.length - 1);
            size++;
        }

        long peekTick() {
            return ticks[head];
        }

        long pollKey() {
            long k = keys[head];
            head = (head + 1) & (keys.length - 1);
            size--;
            return k;
        }

        private void grow() {
            int oldCap = keys.length;
            int newCap = Math.min(oldCap << 1, MAX_RING_CAP);
            long[] nk = new long[newCap];
            long[] nt = new long[newCap];
            int first = oldCap - head;
            System.arraycopy(keys, head, nk, 0, first);
            System.arraycopy(keys, 0, nk, first, head);
            System.arraycopy(ticks, head, nt, 0, first);
            System.arraycopy(ticks, 0, nt, first, head);
            keys = nk;
            ticks = nt;
            head = 0;
            tail = size;
        }
    }

    static void clearServerIfPending() {
        if (serverHasPending || serverSpillActive) {
            clearServerRings();
        }
    }

    private static synchronized void clearServerRings() {
        SERVER_RINGS.clear();
        SERVER_PREFETCH.clear();
        if (serverSpillActive) MmapColdArena.INSTANCE.seal(true);
        serverSpillActive = false;
        serverHasPending = false;
    }

    static void clearClientIfPending() {
        if (clientHasPending || activeClientLevel.get() != null || CLIENT_PREFETCH.initialized) {
            resetClient(null);
            if (WorldgenAccelState.FORCE_COLD_SPILL) MmapColdArena.INSTANCE.seal(false);
        }
    }

    private static void resetClient(Level level) {
        CLIENT_RING.clear();
        CLIENT_PREFETCH.initialized = false;
        synchronized (CLIENT_REQUEUE) {
            CLIENT_REQUEUE.clear();
            activeClientLevel = new WeakReference<>(level);
            clientHasPending = false;
        }
    }

    static synchronized void onServerChunkLoaded(ServerLevel level, ChunkPos pos) {
        if (level == null || pos == null || !isAnyPolicyEnabled()) {
            return;
        }
        PendingRing ring = SERVER_RINGS.computeIfAbsent(level, ignored -> new PendingRing());
        ring.enqueue(pos.pack(), serverTick + SERVER_GRACE_TICKS);
        serverHasPending = true;
    }

    static synchronized void onServerChunkReenqueue(ServerLevel level, ChunkPos pos) {
        if (level == null || pos == null || !isAnyPolicyEnabled()) {
            return;
        }
        PendingRing ring = SERVER_RINGS.computeIfAbsent(level, ignored -> new PendingRing());
        ring.enqueue(pos.pack(), serverTick + SERVER_RESPILL_TICKS);
        serverHasPending = true;
    }

    static void onClientChunkReenqueue(Level level, ChunkPos pos) {
        if (level == null || pos == null || !isAnyPolicyEnabled()) {
            return;
        }
        synchronized (CLIENT_REQUEUE) {
            if (activeClientLevel.get() == level && WorldgenAccelState.isColdSpillEnabled()) {
                CLIENT_REQUEUE.enqueue(pos.pack(), 0);
                clientHasPending = true;
            }
        }
    }

    static synchronized void onServerTick(MinecraftServer srv) {
        boolean compOn = WorldgenAccelState.isCompressDormantEnabled();
        boolean spillOn = WorldgenAccelState.isColdSpillEnabled();
        if (srv == null || (!compOn && !spillOn)) {
            clearServerIfPending();
            return;
        }
        serverTick++;
        if (spillOn) {
            serverSpillActive = true;
            prefetchServerNearPlayers(srv);
        }
        if (SERVER_RINGS.isEmpty()) {
            serverHasPending = false;
            return;
        }
        long deadline = System.nanoTime() + SERVER_BUDGET_NS;
        int processed = 0;
        boolean anyRemaining = false;
        Iterator<Map.Entry<ServerLevel, PendingRing>> it = SERVER_RINGS.entrySet().iterator();
        while (it.hasNext() && processed < MAX_CHUNKS_PER_TICK) {
            Map.Entry<ServerLevel, PendingRing> entry = it.next();
            ServerLevel level = entry.getKey();
            PendingRing ring = entry.getValue();
            if (level == null || level.getServer() != srv) {
                it.remove();
                continue;
            }
            ServerChunkCache src = level.getChunkSource();
            if (src == null) {
                if (!ring.isEmpty()) {
                    anyRemaining = true;
                }
                continue;
            }
            int inspected = 0;
            int maxInspect = Math.min(ring.size(), MAX_CHUNKS_PER_TICK * 8);
            while (!ring.isEmpty() && ring.peekTick() <= serverTick
                    && processed < MAX_CHUNKS_PER_TICK && inspected < maxInspect) {
                long key = ring.pollKey();
                inspected++;
                int cx = ChunkPos.getX(key);
                int cz = ChunkPos.getZ(key);
                LevelChunk chunk = src.getChunkNow(cx, cz);
                if (chunk == null || chunk.isEmpty()) {
                    continue;
                }
                if (level.shouldTickBlocksAt(key)) {
                    // Inside simulationDistance: keep hot and recheck once player moves away.
                    ring.enqueue(key, serverTick + SERVER_GRACE_TICKS);
                    continue;
                }
                boolean didSpill = false;
                if (spillOn) {
                    if (ColdChunkStore.isSpilled(chunk)) {
                        continue;
                    }
                    didSpill = ColdChunkStore.spillChunkAsync(chunk, true);
                }
                if (!didSpill && compOn) {
                    int n = compressChunkSections(chunk);
                    if (n > 0 && WorldgenAccelState.STATS) {
                        WorldgenAccelState.dormantSrvComp.add(n);
                    }
                }
                processed++;
                if (System.nanoTime() >= deadline) {
                    serverHasPending = true;
                    return;
                }
            }
            if (!ring.isEmpty()) {
                anyRemaining = true;
            }
        }
        serverHasPending = anyRemaining || it.hasNext();
    }

    /** Resume a square perimeter scan next tick if a fault exhausts the budget. */
    static final class Prefetch {
        private boolean initialized;
        private int x, z, inner, radius, offset;

        void move(int cx, int cz, int firstRadius) {
            if (initialized && cx == x && cz == z && firstRadius == inner) return;
            initialized = true;
            x = cx;
            z = cz;
            inner = radius = firstRadius;
            offset = 0;
        }

        boolean pending(int outer) {
            return initialized && radius <= outer;
        }

        long next() {
            int r = radius;
            int side = r == 0 ? 0 : offset / (2 * r);
            int along = offset - side * 2 * r - r;
            int dx = switch (side) {
                case 0 -> along;
                case 1 -> r;
                case 2 -> -along;
                default -> -r;
            };
            int dz = switch (side) {
                case 0 -> -r;
                case 1 -> along;
                case 2 -> r;
                default -> -along;
            };
            if (++offset >= 8 * r) {
                offset = 0;
                radius++;
            }
            return ChunkPos.pack(x + dx, z + dz);
        }

        void run(ChunkSource src, int outer, long deadline) {
            while (pending(outer)) {
                long key = next();
                LevelChunk chunk = src.getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key));
                // faultIn schedules the only re-spill, including during prefetch.
                if (chunk != null && !chunk.isEmpty()) ColdChunkStore.prefetch(chunk);
                if (System.nanoTime() >= deadline) break;
            }
        }
    }

    private static void prefetchServerNearPlayers(MinecraftServer srv) {
        if (srv.getPlayerList() == null) return;
        int inner = Math.max(0, srv.getPlayerList().getSimulationDistance());
        long deadline = System.nanoTime() + PREFETCH_BUDGET_NS;
        for (ServerLevel level : srv.getAllLevels()) {
            for (ServerPlayer player : level.players()) {
                ChunkPos pos = player.chunkPosition();
                Prefetch scan = SERVER_PREFETCH.computeIfAbsent(player, ignored -> new Prefetch());
                scan.move(pos.x(), pos.z(), inner);
                scan.run(level.getChunkSource(), inner + 2, deadline);
                if (System.nanoTime() >= deadline) return;
            }
        }
    }

    static void onClientChunkLoaded(Level level, ChunkPos pos) {
        if (level == null || pos == null || !isAnyPolicyEnabled()) {
            return;
        }
        if (activeClientLevel.get() != level) {
            resetClient(level);
        }
        CLIENT_RING.enqueue(pos.pack(), clientTick + CLIENT_GRACE_TICKS);
        synchronized (CLIENT_REQUEUE) {
            clientHasPending = true;
        }
    }

    static void onClientTick(Level level, int camCx, int camCz, boolean hasCam) {
        boolean compOn = WorldgenAccelState.isCompressDormantEnabled();
        boolean spillOn = WorldgenAccelState.isColdSpillEnabled();
        if (level == null || (!compOn && !spillOn)) {
            clearClientIfPending();
            return;
        }
        clientTick++;
        if (activeClientLevel.get() != level) resetClient(level);
        if (spillOn) {
            synchronized (CLIENT_REQUEUE) {
                for (int n = 0; n < 512 && !CLIENT_REQUEUE.isEmpty(); n++) {
                    CLIENT_RING.enqueue(CLIENT_REQUEUE.pollKey(), clientTick + CLIENT_RESPILL_TICKS);
                }
            }
        }
        ChunkSource src = level.getChunkSource();
        if (src == null) return;
        if (spillOn && hasCam) {
            CLIENT_PREFETCH.move(camCx, camCz, CLIENT_ACTIVE_RADIUS + 1);
            CLIENT_PREFETCH.run(src, CLIENT_PREFETCH_RADIUS, System.nanoTime() + PREFETCH_BUDGET_NS);
        }
        if (CLIENT_RING.isEmpty()) {
            updateClientPending();
            return;
        }

        long deadline = System.nanoTime() + CLIENT_BUDGET_NS;
        int processed = 0;
        int inspected = 0;
        int maxInspect = Math.min(CLIENT_RING.size(), MAX_CHUNKS_PER_TICK * 8);
        while (!CLIENT_RING.isEmpty() && CLIENT_RING.peekTick() <= clientTick
                && processed < MAX_CHUNKS_PER_TICK && inspected < maxInspect) {
            long key = CLIENT_RING.pollKey();
            inspected++;
            int cx = ChunkPos.getX(key);
            int cz = ChunkPos.getZ(key);
            LevelChunk chunk = src.getChunkNow(cx, cz);
            if (chunk == null || chunk.isEmpty()) {
                continue;
            }
            int dist = hasCam ? Math.max(Math.abs(cx - camCx), Math.abs(cz - camCz)) : Integer.MAX_VALUE;
            if (dist <= CLIENT_ACTIVE_RADIUS) {
                CLIENT_RING.enqueue(key, clientTick + CLIENT_RECHECK_TICKS);
                continue;
            }
            boolean didSpill = false;
            if (spillOn) {
                if (ColdChunkStore.isSpilled(chunk)) continue;
                if (hasCam && dist > CLIENT_COLD_RADIUS && chunk.getBlockEntities().isEmpty()
                        && hasAllFourNeighbors(src, cx, cz)) {
                    didSpill = ColdChunkStore.spillChunk(chunk, false);
                } else if (chunk.getBlockEntities().isEmpty()) {
                    CLIENT_RING.enqueue(key, clientTick + CLIENT_RECHECK_TICKS);
                }
            }
            if (!didSpill && compOn) {
                int n = compressChunkSections(chunk);
                if (n > 0 && WorldgenAccelState.STATS) {
                    WorldgenAccelState.dormantCliComp.add(n);
                }
            }
            processed++;
            if (System.nanoTime() >= deadline) {
                break;
            }
        }
        updateClientPending();
    }

    private static void updateClientPending() {
        synchronized (CLIENT_REQUEUE) {
            clientHasPending = !CLIENT_RING.isEmpty() || !CLIENT_REQUEUE.isEmpty();
        }
    }

    private static boolean hasAllFourNeighbors(ChunkSource src, int cx, int cz) {
        return src.getChunkNow(cx + 1, cz) != null
            && src.getChunkNow(cx - 1, cz) != null
            && src.getChunkNow(cx, cz + 1) != null
            && src.getChunkNow(cx, cz - 1) != null;
    }

    /** Compresses all eligible non-uniform block-state sections in {@code chunk}. */
    static int compressChunkSections(LevelChunk chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return 0;
        }
        LevelChunkSection[] sections = chunk.getSections();
        if (sections == null) {
            return 0;
        }
        int compressedCount = 0;
        for (int i = 0; i < sections.length; i++) {
            LevelChunkSection sec = sections[i];
            if (sec == null || sec.hasOnlyAir()) {
                continue;
            }
            if (compressContainer(sec.getStates())) {
                compressedCount++;
            }
        }
        return compressedCount;
    }

    /**
     * Compresses {@code container}'s backing {@link SimpleBitStorage} in place via
     * {@link PackBridge#marrow$replaceStorage(Object, Object)}.
     *
     * <p>Owning-thread-only precondition: must only be called on the server thread (for
     * {@code ServerLevel} chunks) or the render thread (for {@code ClientLevel} chunks). Acquires
     * {@code container.acquire()} across the read, compression, and {@code data} swap so any
     * concurrent off-thread mutation is caught identically to vanilla {@code read}/{@code write}
     * when {@code ThreadingDetector} elision is disabled.
     *
     * @return {@code true} if the container's storage was replaced with a {@link CompressedBitStorage}.
     */
    static boolean compressContainer(PalettedContainer<?> container) {
        if (!(container instanceof PackBridge pb)) {
            return false;
        }
        container.acquire();
        try {
            Object[] snap = TL_SNAP.get();
            pb.marrow$readPackData(snap);
            Object stoObj = snap[1];
            snap[0] = null;
            snap[1] = null;

            SimpleBitStorage src = null;
            if (stoObj instanceof SimpleBitStorage sbs) {
                src = sbs;
            } else if (stoObj instanceof CompressedBitStorage existing) {
                // Re-compress only if a previously compressed storage was promoted and is dormant again.
                src = existing.inflatedOrNull();
                if (src == null) {
                    return false;
                }
            } else {
                return false;
            }

            CompressedBitStorage compressed = CompressedBitStorage.tryCompress(src);
            if (compressed == null) {
                if (WorldgenAccelState.STATS) {
                    WorldgenAccelState.dormantSectionsSkipped.increment();
                }
                return false;
            }
            // Capture compressed byte count before publishing so an immediate concurrent inflation
            // on another reader thread cannot record 0 bytes.
            int compBytes = compressed.compressedBytes();
            if (pb.marrow$replaceStorage(stoObj, compressed)) {
                if (WorldgenAccelState.STATS) {
                    WorldgenAccelState.dormantSectionsCompressed.increment();
                    WorldgenAccelState.dormantBytesRaw.add((long) compressed.rawLength() << 3);
                    WorldgenAccelState.dormantBytesCompressed.add(compBytes);
                }
                return true;
            }
            return false;
        } finally {
            container.release();
        }
    }
}
