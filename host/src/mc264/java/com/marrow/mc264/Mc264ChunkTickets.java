package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestQueue;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerPolicyCodec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/**
 * Bounded, non-blocking, non-persistent, per-mod-slot temporary chunk tickets for
 * {@code WorldWrite.chunk_ticket} ({@link HostCallCodec#HC_CHUNK_TICKET}, loading-only) and
 * {@code WorldWrite.chunk_ticket_ticking} ({@link ServerPolicyCodec#SYNC_OP_CHUNK_TICKET_TICKING},
 * block- and entity-ticking).
 *
 * <p>Uses {@link ServerChunkCache#addTicketWithRadius} and
 * {@link ServerChunkCache#removeTicketWithRadius} with two dedicated {@link TicketType}s:
 * <ul>
 *   <li>{@code marrow:chunk_ticket}: {@link TicketType#NO_TIMEOUT},
 *       {@link TicketType#FLAG_LOADING} | {@link TicketType#FLAG_KEEP_DIMENSION_ACTIVE} ({@code 10}).
 *       Loads chunks to {@code FULL} ({@code 33 - radius}) without simulating block/entity ticks.</li>
 *   <li>{@code marrow:chunk_ticket_ticking}: {@link TicketType#NO_TIMEOUT},
 *       {@link TicketType#FLAG_LOADING} | {@link TicketType#FLAG_SIMULATION} |
 *       {@link TicketType#FLAG_KEEP_DIMENSION_ACTIVE} ({@code 14}). Installed at
 *       {@code radius + ENTITY_TICKING_RADIUS_OFFSET} ({@code radius + 2}) so the ticket level is
 *       {@code 33 - (radius + 2) = 31 - radius} ({@code ENTITY_TICKING} across the entire
 *       {@code (2 * radius + 1)} square).</li>
 * </ul>
 * Neither type sets {@link TicketType#FLAG_PERSIST}, and both differ from every vanilla
 * {@link TicketType} (and from each other) under both identity and record equality. Never calls
 * {@code getChunk} or {@code setChunkForced}, and never touches {@link TicketType#FORCED}.
 *
 * <p>Each {@code (slot, dim, cx, cz)} holds an independent lease with its own radius and expiry
 * tick. Multiple slots sharing {@code (dim, cx, cz)} coalesce into a single installed Minecraft
 * ticket at the maximum active radius; radius changes add the new ticket before removing the old
 * one so a chunk never briefly demotes.
 *
 * <p>Uses only common {@code net.minecraft.*} types so it is safe on a dedicated server. Does not
 * initialize {@link TicketType} in {@code <clinit>} so pure state-machine tests run on the
 * compile-only {@code MARROW_MC264_CP}.
 */
public final class Mc264ChunkTickets {
    /** Registry namespace for Marrow's temporary chunk ticket types. */
    public static final String TICKET_TYPE_NAMESPACE = "marrow";
    /** Registry path for the loading-only temporary chunk ticket type. */
    public static final String TICKET_TYPE_PATH = "chunk_ticket";
    /** Registry path for the block- and entity-ticking temporary chunk ticket type. */
    public static final String TICKING_TICKET_TYPE_PATH = "chunk_ticket_ticking";

    /**
     * Compile-time {@link TicketType} flag mask for {@code marrow:chunk_ticket}: loads chunks to
     * {@code FULL} and keeps an otherwise-empty dimension active while held, without persisting to
     * disk or simulating block/entity ticks.
     */
    static final int TICKET_FLAGS = TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE;

    /**
     * Compile-time {@link TicketType} flag mask for {@code marrow:chunk_ticket_ticking}: loads and
     * simulates chunks (blocks and entities) and keeps an otherwise-empty dimension active while
     * held, without persisting to disk. Combined with {@link TicketType#NO_TIMEOUT} ({@code 0L}),
     * {@code (0, 14)} differs from every vanilla {@link TicketType} (including {@code DRAGON (0, 6)},
     * {@code FORCED (0, 15)}, and {@code ENDER_PEARL (40, 14)}) and from {@code marrow:chunk_ticket}.
     */
    static final int TICKING_TICKET_FLAGS =
        TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION | TicketType.FLAG_KEEP_DIMENSION_ACTIVE;

    /**
     * Offset added to {@code radius} when calling {@link ServerChunkCache#addTicketWithRadius} for
     * ticking tickets: {@code ChunkLevel.byStatus(FULL) - ChunkLevel.byStatus(ENTITY_TICKING) = 33 - 31 = 2},
     * so every chunk within Chebyshev distance {@code radius} reaches level {@code <= 31}
     * ({@code ENTITY_TICKING}).
     */
    static final int ENTITY_TICKING_RADIUS_OFFSET = 2;

    /** Backend hook for installing and removing one coalesced radius ticket on the server thread. */
    interface TicketSink {
        boolean add(int dim, int cx, int cz, int radius);
        boolean remove(int dim, int cx, int cz, int radius);
    }

    record DimChunk(int dim, int cx, int cz) {}
    private record Lease(int radius, long expiresAtTick) {}

    private static final Object TYPE_LOCK = new Object();
    private static volatile TicketType ticketType;
    private static volatile TicketType tickingTicketType;

    private static final Pool LOADING = new Pool(
        HostCallCodec.CHUNK_TICKET_MAX_PER_SLOT,
        HostCallCodec.CHUNK_TICKET_MAX_GLOBAL,
        Integer.MAX_VALUE,
        Integer.MAX_VALUE
    );
    private static final Pool TICKING = new Pool(
        ServerPolicyCodec.CHUNK_TICKET_TICKING_MAX_PER_SLOT,
        ServerPolicyCodec.CHUNK_TICKET_TICKING_MAX_GLOBAL,
        ServerPolicyCodec.CHUNK_TICKET_TICKING_MAX_CHUNKS_PER_SLOT,
        ServerPolicyCodec.CHUNK_TICKET_TICKING_MAX_CHUNKS_GLOBAL
    );

    private Mc264ChunkTickets() {}

    /**
     * Idempotently registers {@code marrow:chunk_ticket} and {@code marrow:chunk_ticket_ticking}
     * in {@link BuiltInRegistries#TICKET_TYPE} before {@code BuiltInRegistries.freeze()}.
     */
    public static void registerType() {
        registerTypeInto(BuiltInRegistries.TICKET_TYPE);
        registerTickingTypeInto(BuiltInRegistries.TICKET_TYPE);
    }

    /** Registers {@code marrow:chunk_ticket} into an unfrozen {@link TicketType} registry. */
    static TicketType registerTypeInto(Registry<TicketType> registry) {
        return registerOne(registry, TICKET_TYPE_PATH, false);
    }

    /** Registers {@code marrow:chunk_ticket_ticking} into an unfrozen {@link TicketType} registry. */
    static TicketType registerTickingTypeInto(Registry<TicketType> registry) {
        return registerOne(registry, TICKING_TICKET_TYPE_PATH, true);
    }

    private static TicketType registerOne(Registry<TicketType> registry, String path, boolean ticking) {
        Identifier id = Identifier.fromNamespaceAndPath(TICKET_TYPE_NAMESPACE, path);
        boolean isBuiltIn = registry == BuiltInRegistries.TICKET_TYPE;
        if (registry.containsKey(id)) {
            TicketType cached = ticking ? tickingTicketType : ticketType;
            if (isBuiltIn && cached != null) {
                return cached;
            }
            // Standalone holders remain unbound until freeze(); avoid getValue() on unbound refs.
            var ref = registry.get(id);
            if (ref.isPresent() && ref.get().isBound()) {
                TicketType existing = ref.get().value();
                if (isBuiltIn) {
                    if (ticking) tickingTicketType = existing; else ticketType = existing;
                }
                return existing;
            }
            return ticking ? tickingTicketType() : ticketType();
        }
        TicketType candidate = ticking ? tickingTicketType() : ticketType();
        TicketType registered = Registry.register(
            registry,
            ResourceKey.create(Registries.TICKET_TYPE, id),
            candidate
        );
        if (isBuiltIn) {
            if (ticking) tickingTicketType = registered; else ticketType = registered;
        }
        return registered;
    }

    /** Returns the singleton non-persistent {@link TicketType} used by loading-only chunk tickets. */
    static TicketType ticketType() {
        TicketType cur = ticketType;
        if (cur != null) {
            return cur;
        }
        synchronized (TYPE_LOCK) {
            cur = ticketType;
            if (cur == null) {
                cur = new TicketType(TicketType.NO_TIMEOUT, TICKET_FLAGS);
                ticketType = cur;
            }
            return cur;
        }
    }

    /** Returns the singleton non-persistent {@link TicketType} used by ticking chunk tickets. */
    static TicketType tickingTicketType() {
        TicketType cur = tickingTicketType;
        if (cur != null) {
            return cur;
        }
        synchronized (TYPE_LOCK) {
            cur = tickingTicketType;
            if (cur == null) {
                cur = new TicketType(TicketType.NO_TIMEOUT, TICKING_TICKET_FLAGS);
                tickingTicketType = cur;
            }
            return cur;
        }
    }

    /** Returns {@code true} when any loading or ticking lease, installed ticket, or pending removal is tracked. */
    public static boolean hasAny() {
        return LOADING.hasAny || TICKING.hasAny;
    }

    /** Returns the total number of active per-slot loading-only ticket leases across all dimensions. */
    static int activeLeaseCount() {
        return LOADING.activeLeaseCount();
    }

    /** Returns the number of active loading-only ticket leases owned by {@code slot}. */
    static int activeLeaseCountForSlot(int slot) {
        return LOADING.activeLeaseCountForSlot(slot);
    }

    /** Returns the currently installed loading-only ticket radius at {@code (dim, cx, cz)}, or {@code -1}. */
    static int installedRadius(int dim, int cx, int cz) {
        return LOADING.installedRadius(dim, cx, cz);
    }

    /** Returns the number of loading-only chunks awaiting server-thread ticket reconciliation. */
    static int pendingDirtyCount() {
        return LOADING.pendingDirtyCount();
    }

    /** Returns the total number of active per-slot ticking ticket leases across all dimensions. */
    static int activeTickingLeaseCount() {
        return TICKING.activeLeaseCount();
    }

    /** Returns the number of active ticking ticket leases owned by {@code slot}. */
    static int activeTickingLeaseCountForSlot(int slot) {
        return TICKING.activeLeaseCountForSlot(slot);
    }

    /** Returns the total {@code (2 * radius + 1)^2} chunk-budget used by active ticking leases. */
    static int activeTickingChunkCount() {
        return TICKING.activeChunkCount();
    }

    /** Returns the {@code (2 * radius + 1)^2} chunk-budget used by {@code slot}'s active ticking leases. */
    static int activeTickingChunkCountForSlot(int slot) {
        return TICKING.activeChunkCountForSlot(slot);
    }

    /** Returns the currently installed ticking ticket radius (before {@link #ENTITY_TICKING_RADIUS_OFFSET}) at {@code (dim, cx, cz)}, or {@code -1}. */
    static int installedTickingRadius(int dim, int cx, int cz) {
        return TICKING.installedRadius(dim, cx, cz);
    }

    /** Returns the number of ticking chunks awaiting server-thread ticket reconciliation. */
    static int pendingTickingDirtyCount() {
        return TICKING.pendingDirtyCount();
    }

    /**
     * Handles {@link HostCallCodec#HC_CHUNK_TICKET} ({@code 24 B -> 1 B} bool):
     * {@code slot: u32, dim: i32, cx: i32, cz: i32, radius: u8, pad: [u8; 3], ticks: u32}.
     */
    static int hcChunkTicket(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        return handleTicketCall(ad, in, inLen, out, outCap, false);
    }

    /**
     * Handles {@link ServerPolicyCodec#SYNC_OP_CHUNK_TICKET_TICKING} ({@code 24 B -> 1 B} bool):
     * {@code slot: u32, dim: i32, cx: i32, cz: i32, radius: u8, pad: [u8; 3], ticks: u32}.
     */
    static int hcChunkTicketTicking(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        return handleTicketCall(ad, in, inLen, out, outCap, true);
    }

    private static int handleTicketCall(
        Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap, boolean ticking
    ) {
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int expected = ticking
            ? ServerPolicyCodec.CHUNK_TICKET_TICKING_HC_REQ_BYTES
            : HostCallCodec.CHUNK_TICKET_REQ_WIRE_BYTES;
        if (in == null || inLen != expected || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (in[17] != 0 || in[18] != 0 || in[19] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int cx = HostCallCodec.getLe32(in, 8);
        int cz = HostCallCodec.getLe32(in, 12);
        int radius = in[16] & 0xFF;
        long ticks = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 20));
        boolean argsOk = ticking
            ? ServerPolicyCodec.isValidChunkTicketTickingArgs(cx, cz, radius, ticks)
            : HostCallCodec.isValidChunkTicketArgs(cx, cz, radius, ticks);
        if (slot < 0 || slot >= HostCallCodec.CHUNK_TICKET_MAX_SLOTS || !argsOk) {
            return replyBool(out, false);
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return replyBool(out, false);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return replyBool(out, false);
        }
        Pool pool = ticking ? TICKING : LOADING;
        ServerLevel level = ad.levelForDim(dim);
        if (level == null) {
            if (ticks == 0L) {
                return replyBool(out, pool.dropUnloadedLease(slot, dim, cx, cz));
            }
            return replyBool(out, false);
        }
        boolean ok = pool.apply(slot, dim, cx, cz, radius, (int) ticks, liveSink(ad, ticking));
        return replyBool(out, ok);
    }

    private static int replyBool(byte[] out, boolean ok) {
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static TicketSink liveSink(Mc264Adapter ad, boolean ticking) {
        return new TicketSink() {
            @Override
            public boolean add(int dim, int cx, int cz, int radius) {
                ServerLevel lvl = ad.levelForDim(dim);
                if (lvl == null) {
                    return false;
                }
                ServerChunkCache cache = lvl.getChunkSource();
                if (cache == null) {
                    return false;
                }
                TicketType type = ticking ? tickingTicketType() : ticketType();
                int mcRadius = ticking ? radius + ENTITY_TICKING_RADIUS_OFFSET : radius;
                cache.addTicketWithRadius(type, new ChunkPos(cx, cz), mcRadius);
                return true;
            }

            @Override
            public boolean remove(int dim, int cx, int cz, int radius) {
                ServerLevel lvl = ad.levelForDim(dim);
                if (lvl == null) {
                    return false;
                }
                ServerChunkCache cache = lvl.getChunkSource();
                if (cache == null) {
                    return false;
                }
                TicketType type = ticking ? tickingTicketType() : ticketType();
                int mcRadius = ticking ? radius + ENTITY_TICKING_RADIUS_OFFSET : radius;
                cache.removeTicketWithRadius(type, new ChunkPos(cx, cz), mcRadius);
                return true;
            }
        };
    }

    /**
     * Acquires, extends, or releases ({@code ticks == 0}) one slot-owned loading-only chunk ticket
     * on the server thread and reconciles any dirty Minecraft tickets through {@code sink}.
     */
    static boolean apply(int slot, int dim, int cx, int cz, int radius, int ticks, TicketSink sink) {
        if (sink == null || slot < 0 || slot >= HostCallCodec.CHUNK_TICKET_MAX_SLOTS
            || !HostCallCodec.isValidChunkTicketArgs(cx, cz, radius, Integer.toUnsignedLong(ticks))) {
            return false;
        }
        return LOADING.apply(slot, dim, cx, cz, radius, ticks, sink);
    }

    /**
     * Acquires, extends, or releases ({@code ticks == 0}) one slot-owned ticking chunk ticket on
     * the server thread and reconciles any dirty Minecraft tickets through {@code sink}.
     */
    static boolean applyTicking(int slot, int dim, int cx, int cz, int radius, int ticks, TicketSink sink) {
        if (sink == null || slot < 0 || slot >= HostCallCodec.CHUNK_TICKET_MAX_SLOTS
            || !ServerPolicyCodec.isValidChunkTicketTickingArgs(cx, cz, radius, Integer.toUnsignedLong(ticks))) {
            return false;
        }
        return TICKING.apply(slot, dim, cx, cz, radius, ticks, sink);
    }

    /**
     * Thread-safely removes every loading-only and ticking chunk ticket owned by {@code slot}.
     * Reconciles {@link ServerChunkCache} immediately when called on the server thread outside
     * chunk generation and shutdown; otherwise defers removal to the next server tick or ticket call.
     */
    public static void clearSlot(Mc264Adapter ad, int slot) {
        if (slot < 0 || !hasAny()) {
            return;
        }
        boolean canFlush = false;
        if (ad != null && !ad.isServerStoppingOrStopped()) {
            MinecraftServer srv = ad.server();
            canFlush = srv != null && srv.isSameThread() && !Mc264StagedChunkGen.isInChunkGen(ad);
        }
        if (LOADING.hasAny) {
            LOADING.clearSlot(slot, canFlush ? liveSink(ad, false) : null);
        }
        if (TICKING.hasAny) {
            TICKING.clearSlot(slot, canFlush ? liveSink(ad, true) : null);
        }
    }

    /** Removes every loading-only lease owned by {@code slot}; flushes immediately when {@code sink != null}. */
    static int clearSlot(int slot, TicketSink sink) {
        return LOADING.clearSlot(slot, sink);
    }

    /** Removes every ticking lease owned by {@code slot}; flushes immediately when {@code sink != null}. */
    static int clearSlotTicking(int slot, TicketSink sink) {
        return TICKING.clearSlot(slot, sink);
    }

    /**
     * Advances both ticket clocks by one server tick, expires elapsed leases, and flushes any
     * deferred off-thread slot-clear removals. Two volatile reads when idle.
     */
    static void onServerTickBefore(Mc264Adapter ad, MinecraftServer srv) {
        if (!hasAny() || ad == null || srv == null || !srv.isSameThread()
            || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return;
        }
        if (LOADING.hasAny) {
            LOADING.tick(liveSink(ad, false));
        }
        if (TICKING.hasAny) {
            TICKING.tick(liveSink(ad, true));
        }
    }

    /** Advances the loading-only monotonic ticket clock by one tick, expires elapsed leases, and flushes. */
    static int tick(TicketSink sink) {
        return LOADING.tick(sink);
    }

    /** Advances the ticking monotonic ticket clock by one tick, expires elapsed leases, and flushes. */
    static int tickTicking(TicketSink sink) {
        return TICKING.tick(sink);
    }

    /**
     * Releases all active loading-only and ticking tickets before {@code MinecraftServer.stopServer()}
     * saves and closes levels.
     */
    static void onBeforeServerStop(Mc264Adapter ad, MinecraftServer srv) {
        if (!hasAny()) {
            return;
        }
        boolean canFlush = ad != null && srv != null && srv.isSameThread();
        if (LOADING.hasAny) {
            LOADING.releaseAll(canFlush ? liveSink(ad, false) : null);
        }
        if (TICKING.hasAny) {
            TICKING.releaseAll(canFlush ? liveSink(ad, true) : null);
        }
    }

    /** Clears all loading-only leases and, when {@code sink != null}, removes every installed ticket. */
    static int releaseAll(TicketSink sink) {
        return LOADING.releaseAll(sink);
    }

    /** Clears all ticking leases and, when {@code sink != null}, removes every installed ticket. */
    static int releaseAllTicking(TicketSink sink) {
        return TICKING.releaseAll(sink);
    }

    /** Drops all in-memory ticket tracking state (called on server stop, world load, and detach). */
    public static void reset() {
        LOADING.reset();
        TICKING.reset();
    }

    /**
     * Returns a lock-free snapshot predicate covering every chunk within an active loading-only or
     * ticking ticket's {@code (2 * radius + 1)} square so {@link ChunkIngestQueue} keeps ticketed
     * chunks in {@code world_mirror} under mirror-budget pressure, or {@code null} when idle.
     */
    private static volatile TicketCoveragePredicate cachedPredicate;

    private static final class PoolSnapshot {
        final long gen;
        final int[] quads;

        PoolSnapshot(long gen, int[] quads) {
            this.gen = gen;
            this.quads = quads;
        }
    }

    static ChunkIngestQueue.ForcedColumnPredicate snapshotCoveredPredicate() {
        if (!hasAny()) {
            return null;
        }
        long lg = LOADING.geometryGen;
        long tg = TICKING.geometryGen;
        TicketCoveragePredicate cur = cachedPredicate;
        if (cur != null && cur.loadGen == lg && cur.tickGen == tg) {
            return cur;
        }
        PoolSnapshot ls = LOADING.snapshot();
        PoolSnapshot ts = TICKING.snapshot();
        if (ls == null && ts == null) {
            return null;
        }
        long effLg = ls != null ? ls.gen : lg;
        long effTg = ts != null ? ts.gen : tg;
        TicketCoveragePredicate built = new TicketCoveragePredicate(
            effLg, effTg, ls != null ? ls.quads : null, ts != null ? ts.quads : null
        );
        if (LOADING.geometryGen == effLg && TICKING.geometryGen == effTg) {
            cachedPredicate = built;
        }
        return built;
    }

    private static final class DimIndex {
        private static final int MAX_EXPAND_RADIUS = 16;
        private static final int MAX_EXPAND_CHUNKS = 32_768;

        final int minX;
        final int maxX;
        final int minZ;
        final int maxZ;
        final long[] table;
        final int mask;
        final boolean hasZero;
        final int[] rects;

        private DimIndex(
            int minX, int maxX, int minZ, int maxZ,
            long[] table, boolean hasZero, int[] rects
        ) {
            this.minX = minX;
            this.maxX = maxX;
            this.minZ = minZ;
            this.maxZ = maxZ;
            this.table = table;
            this.mask = table != null ? table.length - 1 : 0;
            this.hasZero = hasZero;
            this.rects = rects;
        }

        private static long pack(int cx, int cz) {
            return (cx & 0xFFFF_FFFFL) | (((long) cz) << 32);
        }

        private static int mix(long k) {
            k ^= k >>> 30;
            k *= 0xbf58476d1ce4e5b9L;
            k ^= k >>> 27;
            k *= 0x94d049bb133111ebL;
            return (int) (k ^ (k >>> 31));
        }

        private static boolean insert(long[] table, int mask, long k) {
            if (k == 0L) {
                return true;
            }
            int slot = mix(k) & mask;
            while (true) {
                long cur = table[slot];
                if (cur == 0L) {
                    table[slot] = k;
                    return false;
                }
                if (cur == k) {
                    return false;
                }
                slot = (slot + 1) & mask;
            }
        }

        static DimIndex build(int dim, int[] loadSnap, int[] tickSnap) {
            int minX = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxZ = Integer.MIN_VALUE;
            int pointCount = 0;
            int rectCount = 0;
            long expandedChunks = 0L;
            for (int pass = 0; pass < 2; pass++) {
                int[] snap = pass == 0 ? loadSnap : tickSnap;
                if (snap == null) {
                    continue;
                }
                for (int i = 0; i < snap.length; i += 4) {
                    if (snap[i] != dim) {
                        continue;
                    }
                    int tcx = snap[i + 1];
                    int tcz = snap[i + 2];
                    int r = snap[i + 3];
                    int x0 = tcx - r;
                    int x1 = tcx + r;
                    int z0 = tcz - r;
                    int z1 = tcz + r;
                    if (x0 < minX) minX = x0;
                    if (x1 > maxX) maxX = x1;
                    if (z0 < minZ) minZ = z0;
                    if (z1 > maxZ) maxZ = z1;
                    if (r == 0) {
                        pointCount++;
                    } else {
                        rectCount++;
                        if (r <= MAX_EXPAND_RADIUS) {
                            long side = 2L * r + 1L;
                            expandedChunks += side * side;
                        }
                    }
                }
            }
            boolean expandRects = rectCount > 8 && expandedChunks <= MAX_EXPAND_CHUNKS;
            int setEntries = pointCount + (expandRects ? (int) expandedChunks : 0);
            long[] table = null;
            int mask = 0;
            if (setEntries > 0) {
                int cap = 16;
                int need = setEntries * 2;
                while (cap < need) {
                    cap <<= 1;
                }
                table = new long[cap];
                mask = cap - 1;
            }
            int[] rects = (!expandRects && rectCount > 0) ? new int[rectCount * 4] : null;
            int rp = 0;
            boolean hasZero = false;
            for (int pass = 0; pass < 2; pass++) {
                int[] snap = pass == 0 ? loadSnap : tickSnap;
                if (snap == null) {
                    continue;
                }
                for (int i = 0; i < snap.length; i += 4) {
                    if (snap[i] != dim) {
                        continue;
                    }
                    int tcx = snap[i + 1];
                    int tcz = snap[i + 2];
                    int r = snap[i + 3];
                    if (r == 0) {
                        if (insert(table, mask, pack(tcx, tcz))) {
                            hasZero = true;
                        }
                    } else if (expandRects && r <= MAX_EXPAND_RADIUS) {
                        for (int z = tcz - r; z <= tcz + r; z++) {
                            for (int x = tcx - r; x <= tcx + r; x++) {
                                if (insert(table, mask, pack(x, z))) {
                                    hasZero = true;
                                }
                            }
                        }
                    } else {
                        if (rects == null) {
                            rects = new int[4];
                        } else if (rp == rects.length) {
                            rects = java.util.Arrays.copyOf(rects, rects.length * 2);
                        }
                        rects[rp++] = tcx - r;
                        rects[rp++] = tcx + r;
                        rects[rp++] = tcz - r;
                        rects[rp++] = tcz + r;
                    }
                }
            }
            if (rects != null && rp != rects.length) {
                rects = java.util.Arrays.copyOf(rects, rp);
            }
            return new DimIndex(minX, maxX, minZ, maxZ, table, hasZero, rects);
        }

        boolean contains(int cx, int cz) {
            if (cx < minX || cx > maxX || cz < minZ || cz > maxZ) {
                return false;
            }
            if (table != null) {
                long k = pack(cx, cz);
                if (k == 0L) {
                    if (hasZero) {
                        return true;
                    }
                } else {
                    int slot = mix(k) & mask;
                    while (true) {
                        long cur = table[slot];
                        if (cur == 0L) {
                            break;
                        }
                        if (cur == k) {
                            return true;
                        }
                        slot = (slot + 1) & mask;
                    }
                }
            }
            if (rects != null) {
                for (int i = 0; i < rects.length; i += 4) {
                    if (cx >= rects[i] && cx <= rects[i + 1] && cz >= rects[i + 2] && cz <= rects[i + 3]) {
                        return true;
                    }
                }
            }
            return false;
        }
    }
    private static final class TicketCoveragePredicate implements ChunkIngestQueue.ForcedColumnPredicate {
        private static final int INDEX_THRESHOLD = 8;

        final long loadGen;
        final long tickGen;
        final int[] loadSnap;
        final int[] tickSnap;
        private final int[] dims;
        private final DimIndex[] byDim;

        TicketCoveragePredicate(long loadGen, long tickGen, int[] loadSnap, int[] tickSnap) {
            this.loadGen = loadGen;
            this.tickGen = tickGen;
            this.loadSnap = loadSnap;
            this.tickSnap = tickSnap;
            int total = ((loadSnap != null ? loadSnap.length : 0) + (tickSnap != null ? tickSnap.length : 0)) >>> 2;
            if (total <= INDEX_THRESHOLD) {
                this.dims = null;
                this.byDim = null;
            } else {
                int[] found = new int[4];
                int dc = 0;
                for (int pass = 0; pass < 2; pass++) {
                    int[] snap = pass == 0 ? loadSnap : tickSnap;
                    if (snap == null) {
                        continue;
                    }
                    for (int i = 0; i < snap.length; i += 4) {
                        int d = snap[i];
                        boolean seen = false;
                        for (int j = 0; j < dc; j++) {
                            if (found[j] == d) {
                                seen = true;
                                break;
                            }
                        }
                        if (!seen) {
                            if (dc == found.length) {
                                found = java.util.Arrays.copyOf(found, found.length * 2);
                            }
                            found[dc++] = d;
                        }
                    }
                }
                int[] sorted = dc == found.length ? found : java.util.Arrays.copyOf(found, dc);
                if (dc > 1) {
                    java.util.Arrays.sort(sorted);
                }
                DimIndex[] idx = new DimIndex[dc];
                for (int i = 0; i < dc; i++) {
                    idx[i] = DimIndex.build(sorted[i], loadSnap, tickSnap);
                }
                this.dims = sorted;
                this.byDim = idx;
            }
        }

        @Override
        public boolean isForced(int dim, int cx, int cz) {
            int[] ds = this.dims;
            if (ds == null) {
                return covers(loadSnap, dim, cx, cz) || covers(tickSnap, dim, cx, cz);
            }
            int n = ds.length;
            if (n == 1) {
                return ds[0] == dim && byDim[0].contains(cx, cz);
            }
            if (n <= 8) {
                for (int i = 0; i < n; i++) {
                    if (ds[i] == dim) {
                        return byDim[i].contains(cx, cz);
                    }
                }
                return false;
            }
            int pos = java.util.Arrays.binarySearch(ds, dim);
            return pos >= 0 && byDim[pos].contains(cx, cz);
        }

        @Override
        public Object cacheKey() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof TicketCoveragePredicate other)) {
                return false;
            }
            return java.util.Arrays.equals(loadSnap, other.loadSnap)
                && java.util.Arrays.equals(tickSnap, other.tickSnap);
        }

        @Override
        public int hashCode() {
            return 31 * java.util.Arrays.hashCode(loadSnap) + java.util.Arrays.hashCode(tickSnap);
        }
    }

    private static boolean covers(int[] snap, int dim, int cx, int cz) {
        if (snap == null) {
            return false;
        }
        for (int i = 0; i < snap.length; i += 4) {
            if (snap[i] != dim) {
                continue;
            }
            int tcx = snap[i + 1];
            int tcz = snap[i + 2];
            int r = snap[i + 3];
            if (cx >= tcx - r && cx <= tcx + r && cz >= tcz - r && cz <= tcz + r) {
                return true;
            }
        }
        return false;
    }

    /** Independent per-slot coalescing lease table for one {@link TicketType}. */
    private static final class Pool {
        private final int maxPerSlot;
        private final int maxGlobal;
        private final int maxChunksPerSlot;
        private final int maxChunksGlobal;
        private final Object lock = new Object();
        private final HashMap<DimChunk, HashMap<Integer, Lease>> leases = new HashMap<>();
        private final HashMap<DimChunk, Integer> installed = new HashMap<>();
        private final LinkedHashSet<DimChunk> dirty = new LinkedHashSet<>();
        private final HashMap<Integer, Integer> slotCounts = new HashMap<>();
        private final HashMap<Integer, Integer> slotChunks = new HashMap<>();
        private final HashMap<Integer, HashSet<DimChunk>> slotCenters = new HashMap<>();
        private int totalLeases;
        private int totalChunks;
        private long currentTick;
        private long nextExpiryTick = Long.MAX_VALUE;
        volatile long geometryGen;
        private volatile PoolSnapshot cachedSnapshot;
        volatile boolean hasAny;

        Pool(int maxPerSlot, int maxGlobal, int maxChunksPerSlot, int maxChunksGlobal) {
            this.maxPerSlot = maxPerSlot;
            this.maxGlobal = maxGlobal;
            this.maxChunksPerSlot = maxChunksPerSlot;
            this.maxChunksGlobal = maxChunksGlobal;
        }

        int activeLeaseCount() {
            synchronized (lock) {
                return totalLeases;
            }
        }

        int activeLeaseCountForSlot(int slot) {
            synchronized (lock) {
                Integer c = slotCounts.get(Integer.valueOf(slot));
                return c != null ? c.intValue() : 0;
            }
        }

        int activeChunkCount() {
            synchronized (lock) {
                return totalChunks;
            }
        }

        int activeChunkCountForSlot(int slot) {
            synchronized (lock) {
                Integer c = slotChunks.get(Integer.valueOf(slot));
                return c != null ? c.intValue() : 0;
            }
        }

        int installedRadius(int dim, int cx, int cz) {
            synchronized (lock) {
                Integer r = installed.get(new DimChunk(dim, cx, cz));
                return r != null ? r.intValue() : -1;
            }
        }

        int pendingDirtyCount() {
            synchronized (lock) {
                return dirty.size();
            }
        }

        boolean apply(int slot, int dim, int cx, int cz, int radius, int ticks, TicketSink sink) {
            DimChunk dc = new DimChunk(dim, cx, cz);
            Integer slotKey = Integer.valueOf(slot);
            boolean needFlush;
            synchronized (lock) {
                HashMap<Integer, Lease> bySlot = leases.get(dc);
                if (ticks == 0) {
                    if (bySlot != null) {
                        Lease removed = bySlot.remove(slotKey);
                        if (removed != null) {
                            removeSlotCenterLocked(slotKey, dc);
                            decrementSlotLocked(slotKey, ServerPolicyCodec.chunkTicketSquareChunks(removed.radius()));
                            totalLeases--;
                            if (bySlot.isEmpty()) {
                                leases.remove(dc);
                            }
                            invalidateGeometryLocked();
                            markDirtyIfChangedLocked(dc);
                        }
                    }
                } else {
                    long newExpiry = saturatingAdd(currentTick, ticks);
                    if (newExpiry <= currentTick) {
                        return false;
                    }
                    Lease existing = bySlot != null ? bySlot.get(slotKey) : null;
                    if (existing != null) {
                        int mergedRadius = Math.max(existing.radius(), radius);
                        long mergedExpiry = Math.max(existing.expiresAtTick(), newExpiry);
                        if (mergedRadius == existing.radius()) {
                            if (mergedExpiry != existing.expiresAtTick()) {
                                bySlot.put(slotKey, new Lease(mergedRadius, mergedExpiry));
                            }
                        } else {
                            int curSlotChunks = slotChunks.getOrDefault(slotKey, 0);
                            int delta = ServerPolicyCodec.chunkTicketSquareChunks(mergedRadius)
                                - ServerPolicyCodec.chunkTicketSquareChunks(existing.radius());
                            if (delta > 0 && (curSlotChunks > maxChunksPerSlot - delta
                                || totalChunks > maxChunksGlobal - delta)) {
                                return false;
                            }
                            bySlot.put(slotKey, new Lease(mergedRadius, mergedExpiry));
                            if (delta > 0) {
                                slotChunks.put(slotKey, Integer.valueOf(curSlotChunks + delta));
                                totalChunks += delta;
                            }
                            invalidateGeometryLocked();
                            markDirtyIfChangedLocked(dc);
                        }
                    } else {
                        int curSlotChunks = slotChunks.getOrDefault(slotKey, 0);
                        int slotCount = slotCounts.getOrDefault(slotKey, 0);
                        int addChunks = ServerPolicyCodec.chunkTicketSquareChunks(radius);
                        if (slotCount >= maxPerSlot || totalLeases >= maxGlobal
                            || curSlotChunks > maxChunksPerSlot - addChunks
                            || totalChunks > maxChunksGlobal - addChunks) {
                            return false;
                        }
                        if (bySlot == null) {
                            bySlot = new HashMap<>(2);
                            leases.put(dc, bySlot);
                        }
                        bySlot.put(slotKey, new Lease(radius, newExpiry));
                        addSlotCenterLocked(slotKey, dc);
                        if (newExpiry < nextExpiryTick) {
                            nextExpiryTick = newExpiry;
                        }
                        slotCounts.put(slotKey, Integer.valueOf(slotCount + 1));
                        slotChunks.put(slotKey, Integer.valueOf(curSlotChunks + addChunks));
                        totalLeases++;
                        totalChunks += addChunks;
                        invalidateGeometryLocked();
                        markDirtyIfChangedLocked(dc);
                    }
                }
                refreshHasAnyLocked();
                needFlush = !dirty.isEmpty();
            }
            if (!needFlush) {
                return true;
            }
            boolean targetFailed = flushDirty(sink, ticks > 0 ? dc : null);
            return !targetFailed;
        }

        boolean dropUnloadedLease(int slot, int dim, int cx, int cz) {
            DimChunk dc = new DimChunk(dim, cx, cz);
            Integer slotKey = Integer.valueOf(slot);
            synchronized (lock) {
                HashMap<Integer, Lease> bySlot = leases.get(dc);
                boolean had = bySlot != null && bySlot.containsKey(slotKey);
                if (bySlot != null || installed.containsKey(dc) || dirty.contains(dc)) {
                    dropAllLeasesForChunkLocked(dc);
                    installed.remove(dc);
                    dirty.remove(dc);
                    refreshHasAnyLocked();
                }
                return had;
            }
        }

        int clearSlot(int slot, TicketSink sink) {
            if (slot < 0) {
                return 0;
            }
            Integer slotKey = Integer.valueOf(slot);
            int removed = 0;
            boolean needFlush;
            synchronized (lock) {
                HashSet<DimChunk> owned = slotCenters.remove(slotKey);
                if (owned != null) {
                    for (DimChunk dc : owned) {
                        HashMap<Integer, Lease> bySlot = leases.get(dc);
                        if (bySlot == null) {
                            continue;
                        }
                        Lease old = bySlot.remove(slotKey);
                        if (old != null) {
                            removed++;
                            totalLeases--;
                            totalChunks -= ServerPolicyCodec.chunkTicketSquareChunks(old.radius());
                            if (bySlot.isEmpty()) {
                                leases.remove(dc);
                            }
                            markDirtyIfChangedLocked(dc);
                        }
                    }
                    if (removed > 0) {
                        invalidateGeometryLocked();
                    }
                    slotCounts.remove(slotKey);
                    slotChunks.remove(slotKey);
                    refreshHasAnyLocked();
                }
                needFlush = sink != null && !dirty.isEmpty();
            }
            if (needFlush) {
                flushDirty(sink, null);
            }
            return removed;
        }

        int tick(TicketSink sink) {
            if (!hasAny) {
                return 0;
            }
            int expired = 0;
            boolean needFlush;
            synchronized (lock) {
                if (totalLeases == 0 && installed.isEmpty() && dirty.isEmpty()) {
                    nextExpiryTick = Long.MAX_VALUE;
                    hasAny = false;
                    return 0;
                }
                if (currentTick < Long.MAX_VALUE) {
                    currentTick++;
                }
                long now = currentTick;
                if (totalLeases == 0) {
                    nextExpiryTick = Long.MAX_VALUE;
                } else if (now >= nextExpiryTick) {
                    long minNext = Long.MAX_VALUE;
                    Iterator<Map.Entry<DimChunk, HashMap<Integer, Lease>>> it = leases.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<DimChunk, HashMap<Integer, Lease>> entry = it.next();
                        HashMap<Integer, Lease> bySlot = entry.getValue();
                        boolean chunkChanged = false;
                        Iterator<Map.Entry<Integer, Lease>> sit = bySlot.entrySet().iterator();
                        while (sit.hasNext()) {
                            Map.Entry<Integer, Lease> se = sit.next();
                            long exp = se.getValue().expiresAtTick();
                            if (exp <= now) {
                                int cost = ServerPolicyCodec.chunkTicketSquareChunks(se.getValue().radius());
                                sit.remove();
                                removeSlotCenterLocked(se.getKey(), entry.getKey());
                                decrementSlotLocked(se.getKey(), cost);
                                totalLeases--;
                                expired++;
                                chunkChanged = true;
                            } else if (exp < minNext) {
                                minNext = exp;
                            }
                        }
                        if (chunkChanged) {
                            DimChunk dc = entry.getKey();
                            if (bySlot.isEmpty()) {
                                it.remove();
                            }
                            markDirtyIfChangedLocked(dc);
                        }
                    }
                    if (expired > 0) {
                        invalidateGeometryLocked();
                    }
                    nextExpiryTick = minNext;
                }
                refreshHasAnyLocked();
                needFlush = sink != null && !dirty.isEmpty();
            }
            if (needFlush) {
                flushDirty(sink, null);
            }
            return expired;
        }

        int releaseAll(TicketSink sink) {
            List<Map.Entry<DimChunk, Integer>> toRemove;
            synchronized (lock) {
                toRemove = (sink != null && !installed.isEmpty())
                    ? new ArrayList<>(installed.entrySet())
                    : List.of();
                clearLocked();
            }
            for (Map.Entry<DimChunk, Integer> e : toRemove) {
                DimChunk dc = e.getKey();
                sink.remove(dc.dim(), dc.cx(), dc.cz(), e.getValue().intValue());
            }
            return toRemove.size();
        }

        void reset() {
            synchronized (lock) {
                clearLocked();
            }
        }

        private void clearLocked() {
            leases.clear();
            installed.clear();
            dirty.clear();
            slotCounts.clear();
            slotChunks.clear();
            slotCenters.clear();
            totalLeases = 0;
            totalChunks = 0;
            currentTick = 0L;
            nextExpiryTick = Long.MAX_VALUE;
            invalidateGeometryLocked();
            cachedPredicate = null;
            hasAny = false;
        }

        private void invalidateGeometryLocked() {
            geometryGen++;
            cachedSnapshot = null;
        }

        PoolSnapshot snapshot() {
            if (!hasAny) {
                return null;
            }
            long g = geometryGen;
            PoolSnapshot cur = cachedSnapshot;
            if (cur != null && cur.gen == g) {
                return cur;
            }
            synchronized (lock) {
                if (leases.isEmpty()) {
                    return null;
                }
                cur = cachedSnapshot;
                if (cur != null && cur.gen == geometryGen) {
                    return cur;
                }
                int[] snap = new int[leases.size() * 4];
                int p = 0;
                for (Map.Entry<DimChunk, HashMap<Integer, Lease>> entry : leases.entrySet()) {
                    int r = maxRadius(entry.getValue());
                    if (r >= 0) {
                        DimChunk dc = entry.getKey();
                        snap[p++] = dc.dim();
                        snap[p++] = dc.cx();
                        snap[p++] = dc.cz();
                        snap[p++] = r;
                    }
                }
                if (p == 0) {
                    return null;
                }
                int[] out = p == snap.length ? snap : java.util.Arrays.copyOf(snap, p);
                cur = new PoolSnapshot(geometryGen, out);
                cachedSnapshot = cur;
                return cur;
            }
        }

        private boolean flushDirty(TicketSink sink, DimChunk watchTarget) {
            boolean watchFailed = false;
            while (true) {
                DimChunk dc;
                int oldR;
                int newR;
                synchronized (lock) {
                    if (dirty.isEmpty()) {
                        refreshHasAnyLocked();
                        return watchFailed;
                    }
                    dc = dirty.removeFirst();
                    Integer cur = installed.get(dc);
                    oldR = cur != null ? cur.intValue() : -1;
                    newR = desiredRadiusLocked(dc);
                    if (oldR == newR) {
                        continue;
                    }
                }
                boolean added = true;
                if (newR >= 0) {
                    added = sink.add(dc.dim(), dc.cx(), dc.cz(), newR);
                }
                if (oldR >= 0 && (newR < 0 || added)) {
                    sink.remove(dc.dim(), dc.cx(), dc.cz(), oldR);
                }
                synchronized (lock) {
                    int nowInstalled;
                    if (newR >= 0 && !added) {
                        dropAllLeasesForChunkLocked(dc);
                        installed.remove(dc);
                        nowInstalled = -1;
                        if (dc.equals(watchTarget)) {
                            watchFailed = true;
                        }
                    } else if (newR >= 0) {
                        installed.put(dc, Integer.valueOf(newR));
                        nowInstalled = newR;
                    } else {
                        installed.remove(dc);
                        nowInstalled = -1;
                    }
                    if (desiredRadiusLocked(dc) != nowInstalled) {
                        dirty.add(dc);
                    }
                    refreshHasAnyLocked();
                }
            }
        }

        private void dropAllLeasesForChunkLocked(DimChunk dc) {
            HashMap<Integer, Lease> bySlot = leases.remove(dc);
            if (bySlot == null) {
                return;
            }
            invalidateGeometryLocked();
            for (Map.Entry<Integer, Lease> e : bySlot.entrySet()) {
                removeSlotCenterLocked(e.getKey(), dc);
                decrementSlotLocked(e.getKey(), ServerPolicyCodec.chunkTicketSquareChunks(e.getValue().radius()));
                totalLeases--;
            }
        }

        private void addSlotCenterLocked(Integer slotKey, DimChunk dc) {
            HashSet<DimChunk> owned = slotCenters.get(slotKey);
            if (owned == null) {
                owned = new HashSet<>(2);
                slotCenters.put(slotKey, owned);
            }
            owned.add(dc);
        }

        private void removeSlotCenterLocked(Integer slotKey, DimChunk dc) {
            HashSet<DimChunk> owned = slotCenters.get(slotKey);
            if (owned != null && owned.remove(dc) && owned.isEmpty()) {
                slotCenters.remove(slotKey);
            }
        }

        private void decrementSlotLocked(Integer slotKey, int chunkCost) {
            Integer cur = slotCounts.get(slotKey);
            if (cur != null) {
                int next = cur.intValue() - 1;
                if (next <= 0) {
                    slotCounts.remove(slotKey);
                } else {
                    slotCounts.put(slotKey, Integer.valueOf(next));
                }
            }
            Integer curC = slotChunks.get(slotKey);
            if (curC != null) {
                int nextC = curC.intValue() - chunkCost;
                if (nextC <= 0) {
                    slotChunks.remove(slotKey);
                } else {
                    slotChunks.put(slotKey, Integer.valueOf(nextC));
                }
            }
            totalChunks = Math.max(0, totalChunks - chunkCost);
        }

        private int desiredRadiusLocked(DimChunk dc) {
            HashMap<Integer, Lease> bySlot = leases.get(dc);
            return bySlot != null ? maxRadius(bySlot) : -1;
        }

        private void markDirtyIfChangedLocked(DimChunk dc) {
            Integer cur = installed.get(dc);
            int oldR = cur != null ? cur.intValue() : -1;
            int newR = desiredRadiusLocked(dc);
            if (oldR != newR) {
                dirty.add(dc);
            } else {
                dirty.remove(dc);
            }
        }

        private void refreshHasAnyLocked() {
            hasAny = totalLeases > 0 || !installed.isEmpty() || !dirty.isEmpty();
        }
    }

    private static int maxRadius(HashMap<Integer, Lease> bySlot) {
        int best = -1;
        for (Lease lease : bySlot.values()) {
            if (lease.radius() > best) {
                best = lease.radius();
            }
        }
        return best;
    }

    private static long saturatingAdd(long base, int delta) {
        long d = delta;
        if (d <= 0L) {
            return base;
        }
        return base > Long.MAX_VALUE - d ? Long.MAX_VALUE : base + d;
    }
}
