package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.WorldGenCodec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * Dedicated-server-safe, lock-free-on-read, per-mod-slot-owned half-open XZ exclusion rectangles
 * for {@code WorldWrite.set_structure_exclusions(dim, areas)}
 * ({@link WorldGenCodec#SYNC_OP_SET_STRUCTURE_EXCLUSIONS}).
 *
 * <p>Each entry is a half-open block rectangle {@code [x0..x1) x [z0..z1)} with an optional
 * {@code structure_hash = xxh64("ns:path", 0)} ({@code 0} matches all structures). A newly
 * generated {@link StructureStart} whose inclusive {@link BoundingBox}
 * {@code [minX..=maxX] x [minZ..=maxZ]} intersects any matching rectangle in its dimension is
 * vetoed by returning {@code null} from {@code StructureSet.tryGenerateStructure} before
 * {@code ChunkGenerator} records the start or its references. Saved starts loaded from disk via
 * {@code StructureStart.load} are never passed through {@code tryGenerateStructure} and remain
 * intact when a world is reopened.
 *
 * <p>Submissions are accepted per dimension until the first {@code ChunkGenerator.createStructures}
 * call for that dimension in the current server session; later submissions are rejected atomically
 * with {@code false} (no partial mutation and no quarantine). All entries and per-dimension locks
 * clear on server stop/world exit and adapter uninstall ({@link #reset()}); one slot's entries
 * clear on slot disable/quarantine/unload ({@link #clearSlot(int)}).
 *
 * <p>Worldgen workers read a single {@code volatile boolean} fast path and an immutable
 * {@code volatile} {@link Snapshot} whose per-dimension {@link DimIndex} stores primitive arrays
 * sorted by {@code x0} with prefix-max {@code x1} for zero-allocation, lock-free queries.
 */
public final class Mc264StructureExclusions {
    /** Maximum valid mod slot index (exclusive), matching runtime {@code MAX_MOD_SLOTS}. */
    static final int MAX_MOD_SLOTS = 1024;

    /** One validated half-open XZ exclusion rectangle {@code [x0..x1) x [z0..z1)}. */
    public record Area(int x0, int z0, int x1, int z1, long structureHash) {}

    /** Immutable per-dimension index sorted by {@code x0} ascending with prefix-max {@code x1}. */
    static final class DimIndex {
        private final int[] x0;
        private final int[] z0;
        private final int[] x1;
        private final int[] z1;
        private final int[] prefixMaxX1;
        private final long[] structureHash;
        private final int minX0;
        private final int maxX1;
        private final int minZ0;
        private final int maxZ1;
        final boolean hasSpecificHash;

        private DimIndex(Area[] sorted) {
            int n = sorted.length;
            this.x0 = new int[n];
            this.z0 = new int[n];
            this.x1 = new int[n];
            this.z1 = new int[n];
            this.prefixMaxX1 = new int[n];
            this.structureHash = new long[n];
            int runMaxX1 = Integer.MIN_VALUE;
            int loZ = Integer.MAX_VALUE;
            int hiZ = Integer.MIN_VALUE;
            boolean specific = false;
            for (int i = 0; i < n; i++) {
                Area a = sorted[i];
                this.x0[i] = a.x0;
                this.z0[i] = a.z0;
                this.x1[i] = a.x1;
                this.z1[i] = a.z1;
                this.structureHash[i] = a.structureHash;
                if (a.x1 > runMaxX1) runMaxX1 = a.x1;
                this.prefixMaxX1[i] = runMaxX1;
                if (a.z0 < loZ) loZ = a.z0;
                if (a.z1 > hiZ) hiZ = a.z1;
                if (a.structureHash != 0L) specific = true;
            }
            this.minX0 = sorted[0].x0;
            this.maxX1 = runMaxX1;
            this.minZ0 = loZ;
            this.maxZ1 = hiZ;
            this.hasSpecificHash = specific;
        }

        static DimIndex build(ArrayList<Area> list) {
            Area[] arr = list.toArray(new Area[0]);
            Arrays.sort(arr, Comparator.comparingInt(Area::x0));
            return new DimIndex(arr);
        }

        /**
         * Returns {@code true} when inclusive {@code [bbMinX..=bbMaxX] x [bbMinZ..=bbMaxZ]}
         * intersects any half-open {@code [x0..x1) x [z0..z1)} matching {@code targetHash}
         * (wildcard {@code 0} matches every structure; {@code targetHash == 0} matches only
         * wildcard entries).
         */
        boolean intersects(int bbMinX, int bbMinZ, int bbMaxX, int bbMaxZ, long targetHash) {
            if (bbMinX > bbMaxX || bbMinZ > bbMaxZ) {
                return false;
            }
            if (bbMinX >= maxX1 || bbMaxX < minX0 || bbMinZ >= maxZ1 || bbMaxZ < minZ0) {
                return false;
            }
            // Upper bound: rightmost index with x0[idx] <= bbMaxX.
            int lo = 0;
            int hi = x0.length - 1;
            int last = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (x0[mid] <= bbMaxX) {
                    last = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            for (int i = last; i >= 0; i--) {
                if (prefixMaxX1[i] <= bbMinX) {
                    break;
                }
                if (bbMinX < x1[i] && bbMinZ < z1[i] && bbMaxZ >= z0[i]) {
                    long h = structureHash[i];
                    if (h == 0L || h == targetHash) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    /** Immutable-after-publish merged exclusion index across all active mod slots. */
    record Snapshot(Map<Integer, DimIndex> byDim, int totalAreas) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), 0);
    }

    private static final Object LOCK = new Object();
    private static final HashMap<Integer, HashMap<Integer, Area[]>> BY_SLOT = new HashMap<>();
    private static final Set<Integer> STARTED_DIMS = ConcurrentHashMap.newKeySet();
    private static int totalAreas;

    private static volatile Snapshot snapshot = Snapshot.EMPTY;
    private static volatile boolean hasAny;

    private Mc264StructureExclusions() {}

    /** Zero-allocation fast-path check; {@code true} when at least one exclusion area is active. */
    public static boolean hasAny() {
        return hasAny;
    }

    /** Returns the current total number of active exclusion rectangles across all slots and dims. */
    static int totalAreaCount() {
        return snapshot.totalAreas();
    }

    /** Returns {@code true} once {@code ChunkGenerator.createStructures} has begun for {@code dim}. */
    static boolean isDimLocked(int dim) {
        return STARTED_DIMS.contains(dim);
    }

    /** Returns {@code true} when {@code (x0, z0, x1, z1)} is a valid in-bounds half-open XZ rectangle. */
    public static boolean isValidRect(int x0, int z0, int x1, int z1) {
        int lim = WorldGenCodec.STRUCTURE_EXCLUSION_COORD_LIMIT;
        return x0 < x1 && z0 < z1 && x0 >= -lim && x1 <= lim && z0 >= -lim && z1 <= lim;
    }

    /**
     * Head hook on {@code ChunkGenerator.createStructures}: locks {@code levelKey}'s dimension
     * against late {@code set_structure_exclusions} submissions for the current server session.
     */
    public static void onCreateStructures(ResourceKey<Level> levelKey) {
        if (levelKey == null) {
            return;
        }
        int dim = Mc264WorldIdentity.dimensionId(levelKey);
        if (!STARTED_DIMS.contains(dim)) {
            synchronized (LOCK) {
                STARTED_DIMS.add(dim);
            }
        }
    }

    /**
     * Tail-filter hook on {@code StructureSet.tryGenerateStructure}: returns {@code null} when
     * {@code start}'s inclusive {@link BoundingBox} intersects an active exclusion rectangle for
     * {@code levelKey} and {@code holder}, otherwise returns {@code start} unchanged.
     */
    public static StructureStart filterGeneratedStart(
        StructureStart start,
        Holder<Structure> holder,
        ResourceKey<Level> levelKey
    ) {
        if (start == null || !hasAny || levelKey == null) {
            return start;
        }
        int dim = Mc264WorldIdentity.dimensionId(levelKey);
        DimIndex idx = snapshot.byDim().get(dim);
        if (idx == null) {
            return start;
        }
        BoundingBox bb = start.getBoundingBox();
        if (bb == null) {
            return start;
        }
        long targetHash = 0L;
        if (idx.hasSpecificHash && holder != null) {
            Optional<ResourceKey<Structure>> key = holder.unwrapKey();
            if (key.isPresent()) {
                targetHash = ComponentInternBridge.xxh64(key.get().identifier().toString());
            }
        }
        return idx.intersects(bb.minX(), bb.minZ(), bb.maxX(), bb.maxZ(), targetHash) ? null : start;
    }

    /**
     * Queries whether inclusive {@code [bbMinX..=bbMaxX] x [bbMinZ..=bbMaxZ]} is excluded in
     * {@code dim} for {@code structureHash} ({@code 0} matches only wildcard exclusions).
     */
    public static boolean isExcluded(int dim, int bbMinX, int bbMinZ, int bbMaxX, int bbMaxZ, long structureHash) {
        if (!hasAny) {
            return false;
        }
        DimIndex idx = snapshot.byDim().get(dim);
        return idx != null && idx.intersects(bbMinX, bbMinZ, bbMaxX, bbMaxZ, structureHash);
    }

    /**
     * Atomically replaces {@code slot}'s complete exclusion list for {@code dim}. Passing an empty
     * array clears {@code slot}'s list for {@code dim}. Rejects invalid, excessive, or late
     * submissions (unless {@code forceClear} is {@code true} with an empty array for teardown)
     * with {@code false} and zero mutation.
     */
    public static boolean setExclusions(int slot, int dim, Area[] areas, boolean forceClear) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || areas == null) {
            return false;
        }
        if (areas.length > WorldGenCodec.STRUCTURE_EXCLUSIONS_MAX_PER_SLOT_DIM) {
            return false;
        }
        if (forceClear && areas.length != 0) {
            return false;
        }
        for (Area a : areas) {
            if (a == null || !isValidRect(a.x0, a.z0, a.x1, a.z1)) {
                return false;
            }
        }
        synchronized (LOCK) {
            if (!forceClear && STARTED_DIMS.contains(dim)) {
                return false;
            }
            HashMap<Integer, Area[]> slotMap = BY_SLOT.get(slot);
            Area[] prev = slotMap != null ? slotMap.get(dim) : null;
            int prevLen = prev != null ? prev.length : 0;
            if (areas.length == 0) {
                if (prev == null) {
                    return true;
                }
                slotMap.remove(dim);
                if (slotMap.isEmpty()) {
                    BY_SLOT.remove(slot);
                }
                totalAreas -= prevLen;
                publishLocked();
                return true;
            }
            int nextTotal = totalAreas - prevLen + areas.length;
            if (nextTotal > WorldGenCodec.STRUCTURE_EXCLUSIONS_MAX_TOTAL) {
                return false;
            }
            if (slotMap == null) {
                slotMap = new HashMap<>();
                BY_SLOT.put(slot, slotMap);
            }
            slotMap.put(dim, areas.clone());
            totalAreas = nextTotal;
            publishLocked();
            return true;
        }
    }

    /** Clears all exclusion rectangles owned by {@code slot} (bypasses per-dimension lock). */
    public static void clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return;
        }
        synchronized (LOCK) {
            HashMap<Integer, Area[]> removed = BY_SLOT.remove(slot);
            if (removed == null || removed.isEmpty()) {
                return;
            }
            int dropped = 0;
            for (Area[] arr : removed.values()) {
                dropped += arr.length;
            }
            totalAreas -= dropped;
            publishLocked();
        }
    }

    /** Clears all exclusion rectangles and unlocks all dimensions (server stop / world exit / shutdown). */
    public static void reset() {
        synchronized (LOCK) {
            BY_SLOT.clear();
            STARTED_DIMS.clear();
            totalAreas = 0;
            hasAny = false;
            snapshot = Snapshot.EMPTY;
        }
    }

    /** Marks {@code dim} as having started structure generation (package-private for tests). */
    static void lockDimForTest(int dim) {
        synchronized (LOCK) {
            STARTED_DIMS.add(dim);
        }
    }

    private static void publishLocked() {
        if (BY_SLOT.isEmpty() || totalAreas <= 0) {
            totalAreas = 0;
            hasAny = false;
            snapshot = Snapshot.EMPTY;
            return;
        }
        HashMap<Integer, ArrayList<Area>> grouped = new HashMap<>();
        for (HashMap<Integer, Area[]> slotMap : BY_SLOT.values()) {
            for (Map.Entry<Integer, Area[]> e : slotMap.entrySet()) {
                ArrayList<Area> dst = grouped.computeIfAbsent(e.getKey(), k -> new ArrayList<>());
                for (Area a : e.getValue()) {
                    dst.add(a);
                }
            }
        }
        HashMap<Integer, DimIndex> built = new HashMap<>(grouped.size() * 2);
        for (Map.Entry<Integer, ArrayList<Area>> e : grouped.entrySet()) {
            if (!e.getValue().isEmpty()) {
                built.put(e.getKey(), DimIndex.build(e.getValue()));
            }
        }
        Snapshot next = new Snapshot(Map.copyOf(built), totalAreas);
        snapshot = next;
        hasAny = !built.isEmpty();
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_SET_STRUCTURE_EXCLUSIONS}
     * ({@code slot:u32@0, dim:i32@4, count:u32@8, flags:u32@12, areas[count]*24B -> ok:u8@0}).
     */
    static int hcSetStructureExclusions(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < WorldGenCodec.STRUCTURE_EXCLUSIONS_HC_HDR_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < WorldGenCodec.STRUCTURE_EXCLUSIONS_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int count = HostCallCodec.getLe32(in, 8);
        int flags = HostCallCodec.getLe32(in, 12);
        if (slot < 0 || slot >= MAX_MOD_SLOTS
            || count < 0 || count > WorldGenCodec.STRUCTURE_EXCLUSIONS_MAX_PER_SLOT_DIM
            || (flags & ~WorldGenCodec.STRUCTURE_EXCLUSIONS_FLAG_FORCE_CLEAR) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int expected = WorldGenCodec.STRUCTURE_EXCLUSIONS_HC_HDR_BYTES
            + count * WorldGenCodec.STRUCTURE_EXCLUSION_ENTRY_BYTES;
        if (inLen != expected) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        boolean forceClear = (flags & WorldGenCodec.STRUCTURE_EXCLUSIONS_FLAG_FORCE_CLEAR) != 0;
        if (forceClear && count != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad != null && ad.isRemoteServerSession()) {
            out[0] = 0;
            return WorldGenCodec.STRUCTURE_EXCLUSIONS_RESP_BYTES;
        }
        Area[] areas = new Area[count];
        for (int i = 0; i < count; i++) {
            int off = WorldGenCodec.STRUCTURE_EXCLUSIONS_HC_HDR_BYTES
                + i * WorldGenCodec.STRUCTURE_EXCLUSION_ENTRY_BYTES;
            int x0 = HostCallCodec.getLe32(in, off);
            int z0 = HostCallCodec.getLe32(in, off + 4);
            int x1 = HostCallCodec.getLe32(in, off + 8);
            int z1 = HostCallCodec.getLe32(in, off + 12);
            long sh = HostCallCodec.getLe64(in, off + 16);
            if (!isValidRect(x0, z0, x1, z1)) {
                out[0] = 0;
                return WorldGenCodec.STRUCTURE_EXCLUSIONS_RESP_BYTES;
            }
            areas[i] = new Area(x0, z0, x1, z1, sh);
        }
        out[0] = setExclusions(slot, dim, areas, forceClear) ? (byte) 1 : (byte) 0;
        return WorldGenCodec.STRUCTURE_EXCLUSIONS_RESP_BYTES;
    }
}
