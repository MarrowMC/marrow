package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestQueue;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.WorldGenCodec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Thread-safe, per-chunk, per-mod-slot cooperative cell reservation masks for staged chunk
 * generation ({@code WorldWrite.reserve_generation_cells},
 * {@link WorldGenCodec#SYNC_OP_RESERVE_GENERATION_CELLS}, and
 * {@code WorldRead.reserved_generation_cells},
 * {@link WorldGenCodec#SYNC_OP_RESERVED_GENERATION_CELLS}).
 *
 * <p>Each claimed 16x16x16 section stores 64 {@code long} words (4,096 bits) in the same YZX
 * order as {@code write_chunk_sections}: {@code idx = (ly << 8) | (lz << 4) | lx}, word
 * {@code idx >>> 6}, bit {@code idx & 63}. All-zero claims succeed without allocating. Repeated
 * claims by the same mod slot merge via bitwise OR; any overlap with another slot is rejected
 * atomically with {@code false} and zero mutation (no quarantine).
 *
 * <p>Reservations are accepted only for the active center chunk during pre-decoration terrain
 * stages ({@code CHUNK_STAGE_NOISE}, {@code CHUNK_STAGE_SURFACE}, {@code CHUNK_STAGE_CARVE}).
 * Reads return the union across all slots for the active center chunk during terrain stages, any
 * chunk present in the active {@code WorldGenRegion} during {@code HOOK_CHUNK_DECORATE} (never
 * forcing a chunk load), and the active target chunk during {@code HOOK_CHUNK_GEN} promotion.
 * Entries are released on promotion completion, chunk unload, mod slot unload, server stop/world
 * change, and adapter uninstall, and are bounded by {@link WorldGenCodec#GEN_CELL_MAX_TRACKED_CHUNKS}
 * and {@link WorldGenCodec#GEN_CELL_MAX_TRACKED_SECTIONS}.
 */
public final class Mc264GenCellReservations {
    /** Maximum valid mod slot index (exclusive), matching runtime {@code MAX_MOD_SLOTS}. */
    static final int MAX_MOD_SLOTS = 1024;
    private static final int WORDS = WorldGenCodec.GEN_CELL_MASK_WORDS;

    private static final class SectionEntry {
        /** Union mask across all owners; in single-owner mode ({@code bySlot == null}), also the sole owner's mask. */
        long[] union;
        /** Sole owning slot while {@code bySlot == null}; {@code -1} once promoted to multi-owner. */
        int soleSlot;
        /** Lazily allocated on the second distinct disjoint owner ({@code null} in single-owner mode). */
        HashMap<Integer, long[]> bySlot;

        SectionEntry(int soleSlot, long[] ownedMask) {
            this.soleSlot = soleSlot;
            this.union = ownedMask;
        }

        /** Clears the departing owner's bits; safe because distinct owners' masks are strictly disjoint. */
        void subtractFromUnion(long[] removed) {
            for (int w = 0; w < WORDS; w++) {
                union[w] &= ~removed[w];
            }
        }
    }

    private static final class ChunkEntry {
        final HashMap<Integer, SectionEntry> sections = new HashMap<>(4);
        boolean released;
    }

    private static final ConcurrentHashMap<ChunkIngestQueue.ColumnKey, ChunkEntry> CHUNKS =
        new ConcurrentHashMap<>();
    private static final AtomicInteger TOTAL_CHUNKS = new AtomicInteger();
    private static final AtomicInteger TOTAL_SECTIONS = new AtomicInteger();
    /** Per-slot count of currently owned (chunk, section) entries for O(1) empty {@link #clearSlot} exits. */
    private static final AtomicIntegerArray SLOT_SECTIONS = new AtomicIntegerArray(MAX_MOD_SLOTS);
    private static volatile boolean hasAny;

    private Mc264GenCellReservations() {}

    /** Zero-allocation fast-path check; {@code true} when at least one chunk holds a reservation. */
    public static boolean hasAny() {
        return hasAny;
    }

    /** Returns the number of currently tracked chunks with at least one reserved section. */
    static int trackedChunkCount() {
        return TOTAL_CHUNKS.get();
    }

    /** Returns the number of currently tracked sections across all chunks. */
    static int trackedSectionCount() {
        return TOTAL_SECTIONS.get();
    }

    /** Returns the number of currently tracked sections owned by {@code slot}. */
    static int trackedSlotSectionCount(int slot) {
        return (slot < 0 || slot >= MAX_MOD_SLOTS) ? 0 : SLOT_SECTIONS.get(slot);
    }

    /** Returns {@code true} when {@code (dim, cx, cz, secY)} is currently stored in single-owner mode. */
    static boolean isSingleOwner(int dim, int cx, int cz, int secY) {
        ChunkEntry ce = CHUNKS.get(new ChunkIngestQueue.ColumnKey(dim, cx, cz));
        if (ce == null) return false;
        synchronized (ce) {
            if (ce.released) return false;
            SectionEntry se = ce.sections.get(secY);
            return se != null && se.bySlot == null;
        }
    }

    private static boolean tryAcquire(AtomicInteger counter, int limit) {
        while (true) {
            int cur = counter.get();
            if (cur >= limit) {
                return false;
            }
            if (counter.compareAndSet(cur, cur + 1)) {
                return true;
            }
        }
    }

    /**
     * Atomically reserves {@code mask} (64 words, YZX) for {@code slot} in {@code (dim, cx, cz, secY)}.
     * Caller must have already validated stage, center-chunk identity, and {@code secY} bounds.
     * All-zero masks return {@code true} without allocating.
     */
    static boolean reserveUnchecked(int slot, int dim, int cx, int cz, int secY, long[] mask) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || mask == null || mask.length != WORDS) {
            return false;
        }
        long any = 0L;
        for (int w = 0; w < WORDS; w++) {
            any |= mask[w];
        }
        if (any == 0L) {
            return true;
        }
        ChunkIngestQueue.ColumnKey key = new ChunkIngestQueue.ColumnKey(dim, cx, cz);
        while (true) {
            ChunkEntry ce = CHUNKS.get(key);
            boolean createdChunk = false;
            if (ce == null) {
                if (!tryAcquire(TOTAL_CHUNKS, WorldGenCodec.GEN_CELL_MAX_TRACKED_CHUNKS)) {
                    return false;
                }
                ChunkEntry fresh = new ChunkEntry();
                ChunkEntry prev = CHUNKS.putIfAbsent(key, fresh);
                if (prev == null) {
                    ce = fresh;
                    createdChunk = true;
                } else {
                    TOTAL_CHUNKS.decrementAndGet();
                    ce = prev;
                }
            }
            synchronized (ce) {
                if (ce.released) {
                    continue;
                }
                SectionEntry se = ce.sections.get(secY);
                if (se == null) {
                    if (!tryAcquire(TOTAL_SECTIONS, WorldGenCodec.GEN_CELL_MAX_TRACKED_SECTIONS)) {
                        if (createdChunk && ce.sections.isEmpty()) {
                            ce.released = true;
                            if (CHUNKS.remove(key, ce)) {
                                if (TOTAL_CHUNKS.decrementAndGet() == 0) {
                                    hasAny = false;
                                }
                            }
                        }
                        return false;
                    }
                    se = new SectionEntry(slot, mask.clone());
                    ce.sections.put(secY, se);
                    SLOT_SECTIONS.incrementAndGet(slot);
                    hasAny = true;
                    return true;
                }
                if (se.bySlot == null) {
                    if (se.soleSlot == slot) {
                        for (int w = 0; w < WORDS; w++) {
                            se.union[w] |= mask[w];
                        }
                        hasAny = true;
                        return true;
                    }
                    for (int w = 0; w < WORDS; w++) {
                        if ((mask[w] & se.union[w]) != 0L) {
                            return false;
                        }
                    }
                    long[] firstMask = se.union;
                    long[] secondMask = mask.clone();
                    long[] merged = firstMask.clone();
                    for (int w = 0; w < WORDS; w++) {
                        merged[w] |= secondMask[w];
                    }
                    HashMap<Integer, long[]> map = new HashMap<>(4);
                    map.put(se.soleSlot, firstMask);
                    map.put(slot, secondMask);
                    se.bySlot = map;
                    se.union = merged;
                    se.soleSlot = -1;
                    SLOT_SECTIONS.incrementAndGet(slot);
                    hasAny = true;
                    return true;
                }
                long[] own = se.bySlot.get(slot);
                for (int w = 0; w < WORDS; w++) {
                    long ownW = own != null ? own[w] : 0L;
                    long otherW = se.union[w] & ~ownW;
                    if ((mask[w] & otherW) != 0L) {
                        return false;
                    }
                }
                if (own == null) {
                    own = mask.clone();
                    se.bySlot.put(slot, own);
                    SLOT_SECTIONS.incrementAndGet(slot);
                    for (int w = 0; w < WORDS; w++) {
                        se.union[w] |= own[w];
                    }
                } else {
                    for (int w = 0; w < WORDS; w++) {
                        long m = mask[w];
                        own[w] |= m;
                        se.union[w] |= m;
                    }
                }
                hasAny = true;
                return true;
            }
        }
    }

    /**
     * Copies the union reservation mask for {@code (dim, cx, cz, secY)} into {@code out} (64 words),
     * writing all zeros when unclaimed. Caller must have already validated stage and bounds.
     */
    static void readUnchecked(int dim, int cx, int cz, int secY, long[] out) {
        Arrays.fill(out, 0L);
        if (!hasAny) {
            return;
        }
        ChunkEntry ce = CHUNKS.get(new ChunkIngestQueue.ColumnKey(dim, cx, cz));
        if (ce == null) {
            return;
        }
        synchronized (ce) {
            if (ce.released) {
                return;
            }
            SectionEntry se = ce.sections.get(secY);
            if (se != null) {
                System.arraycopy(se.union, 0, out, 0, WORDS);
            }
        }
    }

    /** Releases all reserved sections for {@code (dim, cx, cz)}. */
    public static void releaseChunk(int dim, int cx, int cz) {
        if (!hasAny) {
            return;
        }
        ChunkIngestQueue.ColumnKey key = new ChunkIngestQueue.ColumnKey(dim, cx, cz);
        ChunkEntry ce = CHUNKS.get(key);
        if (ce == null) {
            return;
        }
        int droppedSecs = 0;
        boolean removedChunk = false;
        synchronized (ce) {
            if (ce.released) {
                return;
            }
            ce.released = true;
            droppedSecs = ce.sections.size();
            for (SectionEntry se : ce.sections.values()) {
                if (se.bySlot == null) {
                    SLOT_SECTIONS.decrementAndGet(se.soleSlot);
                } else {
                    for (Integer owner : se.bySlot.keySet()) {
                        SLOT_SECTIONS.decrementAndGet(owner);
                    }
                }
            }
            ce.sections.clear();
            removedChunk = CHUNKS.remove(key, ce);
        }
        if (droppedSecs > 0) {
            TOTAL_SECTIONS.addAndGet(-droppedSecs);
        }
        if (removedChunk && TOTAL_CHUNKS.decrementAndGet() == 0) {
            hasAny = !CHUNKS.isEmpty();
        }
    }

    /** Removes all reservations owned by {@code slot} (mod slot unload/quarantine). */
    public static void clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || !hasAny || SLOT_SECTIONS.get(slot) == 0) {
            return;
        }
        for (Map.Entry<ChunkIngestQueue.ColumnKey, ChunkEntry> e : CHUNKS.entrySet()) {
            if (SLOT_SECTIONS.get(slot) == 0) {
                break;
            }
            ChunkIngestQueue.ColumnKey key = e.getKey();
            ChunkEntry ce = e.getValue();
            int droppedSecs = 0;
            boolean removedChunk = false;
            synchronized (ce) {
                if (ce.released) {
                    continue;
                }
                Iterator<SectionEntry> it = ce.sections.values().iterator();
                while (it.hasNext()) {
                    SectionEntry se = it.next();
                    if (se.bySlot == null) {
                        if (se.soleSlot == slot) {
                            it.remove();
                            droppedSecs++;
                            SLOT_SECTIONS.decrementAndGet(slot);
                        }
                    } else {
                        long[] removed = se.bySlot.remove(slot);
                        if (removed != null) {
                            SLOT_SECTIONS.decrementAndGet(slot);
                            if (se.bySlot.isEmpty()) {
                                it.remove();
                                droppedSecs++;
                            } else {
                                se.subtractFromUnion(removed);
                            }
                        }
                    }
                }
                if (ce.sections.isEmpty()) {
                    ce.released = true;
                    removedChunk = CHUNKS.remove(key, ce);
                }
            }
            if (droppedSecs > 0) {
                TOTAL_SECTIONS.addAndGet(-droppedSecs);
            }
            if (removedChunk) {
                TOTAL_CHUNKS.decrementAndGet();
            }
        }
        if (TOTAL_CHUNKS.get() == 0) {
            hasAny = !CHUNKS.isEmpty();
        }
    }

    /** Clears all tracked generation-cell reservations (server stop / world change / shutdown). */
    public static void reset() {
        hasAny = false;
        for (Map.Entry<ChunkIngestQueue.ColumnKey, ChunkEntry> e : CHUNKS.entrySet()) {
            ChunkEntry ce = e.getValue();
            synchronized (ce) {
                ce.released = true;
                ce.sections.clear();
            }
        }
        CHUNKS.clear();
        TOTAL_CHUNKS.set(0);
        TOTAL_SECTIONS.set(0);
        for (int i = 0; i < MAX_MOD_SLOTS; i++) {
            if (SLOT_SECTIONS.get(i) != 0) {
                SLOT_SECTIONS.set(i, 0);
            }
        }
    }

    /** Returns {@code true} when {@code stage} is a pre-decoration terrain stage allowing writes. */
    static boolean isWritableStage(int stage) {
        return Mc264StagedChunkGen.isTerrainStage(stage);
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_RESERVE_GENERATION_CELLS}
     * ({@code slot:u32@0, dim:i32@4, cx:i32@8, cz:i32@12, sec_y:i32@16, mask:u64[64]@20 -> ok:u8@0}).
     */
    static int hcReserve(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WorldGenCodec.GEN_CELL_RESERVE_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        int slot = HostCallCodec.getLe32(in, 0);
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad != null && ad.isRemoteServerSession()) {
            return 1;
        }
        int dim = HostCallCodec.getLe32(in, 4);
        int cx = HostCallCodec.getLe32(in, 8);
        int cz = HostCallCodec.getLe32(in, 12);
        int secY = HostCallCodec.getLe32(in, 16);

        Mc264StagedChunkGen.ActiveStage st = Mc264StagedChunkGen.active();
        if (st == null || !isWritableStage(st.stage) || st.dim != dim || st.center == null) {
            return 1;
        }
        ChunkPos cp = st.center.getPos();
        if (cp.x() != cx || cp.z() != cz) {
            return 1;
        }
        if (secY < st.center.getMinSectionY() || secY > st.center.getMaxSectionY()) {
            return 1;
        }
        long[] mask = new long[WORDS];
        for (int w = 0; w < WORDS; w++) {
            mask[w] = HostCallCodec.getLe64(in, 20 + (w << 3));
        }
        out[0] = reserveUnchecked(slot, dim, cx, cz, secY, mask) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_RESERVED_GENERATION_CELLS}
     * ({@code dim:i32@0, cx:i32@4, cz:i32@8, sec_y:i32@12 -> ok:u8@0 [, mask:u64[64]@1]}).
     */
    static int hcRead(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WorldGenCodec.GEN_CELL_READ_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < WorldGenCodec.GEN_CELL_READ_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (ad != null && ad.isRemoteServerSession()) {
            return 1;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int cx = HostCallCodec.getLe32(in, 4);
        int cz = HostCallCodec.getLe32(in, 8);
        int secY = HostCallCodec.getLe32(in, 12);

        ChunkAccess target = resolveReadableGenChunk(ad, dim, cx, cz);
        if (target == null || secY < target.getMinSectionY() || secY > target.getMaxSectionY()) {
            return 1;
        }
        long[] buf = new long[WORDS];
        readUnchecked(dim, cx, cz, secY, buf);
        out[0] = 1;
        for (int w = 0; w < WORDS; w++) {
            HostCallCodec.putLe64(out, 1 + (w << 3), buf[w]);
        }
        return WorldGenCodec.GEN_CELL_READ_RESP_BYTES;
    }

    private static ChunkAccess resolveReadableGenChunk(Mc264Adapter ad, int dim, int cx, int cz) {
        Mc264StagedChunkGen.ActiveStage st = Mc264StagedChunkGen.active();
        if (st != null) {
            if (st.dim != dim || st.center == null) {
                return null;
            }
            ChunkPos cp = st.center.getPos();
            if (cp.x() == cx && cp.z() == cz) {
                return st.center;
            }
            // Pre-decoration terrain stages may only read the active center chunk.
            if (Mc264StagedChunkGen.isTerrainStage(st.stage)) {
                return null;
            }
            // Decoration stages may read any already-present chunk in the WorldGenRegion (never loads).
            if (st.region != null && st.region.hasChunk(cx, cz)) {
                return st.region.getChunk(cx, cz);
            }
            return null;
        }
        if (ad == null) {
            return null;
        }
        LevelChunk full = ad.activeChunkGenTarget();
        if (full == null || !(full.getLevel() instanceof ServerLevel sl)) {
            return null;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread()) {
            return null;
        }
        if (Mc264Adapter.dimensionId(sl) != dim) {
            return null;
        }
        ChunkPos tp = full.getPos();
        return (tp.x() == cx && tp.z() == cz) ? full : null;
    }
}
