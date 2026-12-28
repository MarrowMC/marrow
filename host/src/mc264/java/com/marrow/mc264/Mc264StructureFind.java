package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.WorldGenCodec;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

/**
 * Budgeted, ring-by-ring, server-only structure locator for {@code WorldRead.structure_find}
 * ({@link WorldGenCodec#SYNC_OP_STRUCTURE_FIND}) and {@code WorldRead.structure_find_poll}
 * ({@link WorldGenCodec#SYNC_OP_STRUCTURE_FIND_POLL}) (#1968).
 *
 * <p>References zero client-only classes and zero reflection. Enforces at most one open search per
 * mod slot, a global cap of {@link #MAX_ACTIVE_TOTAL}, a strict {@link #TICK_BUDGET_NANOS} (2 ms)
 * per-tick budget across all mods, a candidate step cap, a {@link ChunkStatus#STRUCTURE_STARTS}
 * load cap (never generating full chunks), and a {@code volatile boolean} idle fast path.
 */
final class Mc264StructureFind {

    /** Total per-tick wall-clock budget across all active searches (2 ms). */
    static final long TICK_BUDGET_NANOS = 2_000_000L;
    /** Maximum placement-candidate checks across all active searches in one server tick. */
    static final int MAX_CANDIDATE_STEPS_PER_TICK = 256;
    /** Maximum {@link ChunkStatus#STRUCTURE_STARTS} chunk loads across all active searches in one tick. */
    static final int MAX_CHUNK_LOADS_PER_TICK = 4;
    /** Maximum unpolled completed results retained per mod slot (oldest evicted). */
    static final int MAX_COMPLETED_PER_SLOT = 4;
    /** Maximum concurrently active searches across all mod slots. */
    static final int MAX_ACTIVE_TOTAL = 64;
    /** Maximum valid mod slot index (exclusive). */
    static final int MAX_MOD_SLOTS = 1024;

    private static final Object LOCK = new Object();
    private static final Map<Integer, ActiveSearch> ACTIVE_BY_SLOT = new LinkedHashMap<>();
    private static final Map<Integer, ArrayDeque<CompletedResult>> COMPLETED_BY_SLOT = new HashMap<>();
    private static int nextReqId = 1;
    private static int roundRobinCursor;

    /** Zero-lock idle fast path checked every server tick. */
    private static volatile boolean hasActive;

    private Mc264StructureFind() {}

    record CompletedResult(int reqId, int status, int x, int y, int z, long structureHash) {}

    private static final class ConcentricTask {
        final ConcentricRingsStructurePlacement placement;
        final List<Holder<Structure>> structures;
        final List<ChunkPos> positions;
        int cursor;
        int holderIdx;

        ConcentricTask(
            ConcentricRingsStructurePlacement placement,
            List<Holder<Structure>> structures,
            List<ChunkPos> positions
        ) {
            this.placement = placement;
            this.structures = structures;
            this.positions = positions;
        }
    }

    private static final class RandomSpreadTask {
        final RandomSpreadStructurePlacement placement;
        final List<Holder<Structure>> structures;

        RandomSpreadTask(RandomSpreadStructurePlacement placement, List<Holder<Structure>> structures) {
            this.placement = placement;
            this.structures = structures;
        }
    }

    private static final class ActiveSearch {
        final int reqId;
        final int slot;
        final int dim;
        final int originX;
        final int originZ;
        final int originCx;
        final int originCz;
        final int maxRadius;
        final boolean skipKnown;
        final long levelSeed;
        final List<ConcentricTask> concentricTasks;
        final List<RandomSpreadTask> spreadTasks;
        final int minSpreadSpacing;

        int concentricIdx;
        int ring;
        int spreadIdx;
        int dx;
        int dz;
        int holderIdx;
        boolean found;
        double bestDistSq = Double.MAX_VALUE;
        int bestX;
        int bestY;
        int bestZ;
        long bestHash;

        ActiveSearch(
            int reqId,
            int slot,
            int dim,
            int originX,
            int originZ,
            int maxRadius,
            boolean skipKnown,
            long levelSeed,
            List<ConcentricTask> concentricTasks,
            List<RandomSpreadTask> spreadTasks
        ) {
            this.reqId = reqId;
            this.slot = slot;
            this.dim = dim;
            this.originX = originX;
            this.originZ = originZ;
            this.originCx = SectionPos.blockToSectionCoord(originX);
            this.originCz = SectionPos.blockToSectionCoord(originZ);
            this.maxRadius = maxRadius;
            this.skipKnown = skipKnown;
            this.levelSeed = levelSeed;
            this.concentricTasks = concentricTasks;
            this.spreadTasks = spreadTasks;
            int minSp = Integer.MAX_VALUE;
            for (RandomSpreadTask t : spreadTasks) {
                int sp = t.placement.spacing();
                if (sp > 0 && sp < minSp) {
                    minSp = sp;
                }
            }
            this.minSpreadSpacing = minSp == Integer.MAX_VALUE ? 1 : minSp;
        }

        void consider(BlockPos pos, long structureHash) {
            double d = distSq2d(originX, originZ, pos.getX(), pos.getZ());
            if (!found || d < bestDistSq) {
                found = true;
                bestDistSq = d;
                bestX = pos.getX();
                bestY = pos.getY();
                bestZ = pos.getZ();
                bestHash = structureHash;
            }
        }

        CompletedResult toResult() {
            if (found) {
                return new CompletedResult(reqId, WorldGenCodec.STRUCTURE_FIND_FOUND, bestX, bestY, bestZ, bestHash);
            }
            return new CompletedResult(reqId, WorldGenCodec.STRUCTURE_FIND_NOT_FOUND, 0, 0, 0, 0L);
        }
    }

    static double distSq2d(int x0, int z0, int x1, int z1) {
        double dx = (double) x1 - (double) x0;
        double dz = (double) z1 - (double) z0;
        return dx * dx + dz * dz;
    }

    /** Returns {@code true} when {@code (dx, dz)} lies on the perimeter of the square {@code [-ring, +ring]}. */
    static boolean isOnRingPerimeter(int ring, int dx, int dz) {
        return dx == -ring || dx == ring || dz == -ring || dz == ring;
    }

    /**
     * Lower-bound squared block distance for any candidate on {@code nextRing} given the smallest
     * {@link RandomSpreadStructurePlacement#spacing()} among active tasks.
     */
    static double minNextRingDistSq(int nextRing, int minSpacingChunks) {
        if (nextRing <= 1 || minSpacingChunks <= 0) {
            return 0.0;
        }
        double minChunks = (double) (nextRing - 1) * (double) minSpacingChunks;
        double minBlocks = minChunks * 16.0;
        return minBlocks * minBlocks;
    }

    /** Returns {@code true} when at least one search is currently active (for tests). */
    static boolean hasActiveSearches() {
        return hasActive;
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_STRUCTURE_FIND} ({@code 720}).
     * Request (32 B): {@code slot:u32@0, dim:i32@4, x:i32@8, z:i32@12, target_hash:u64@16, radius:u32@24, skip_known:u8@28, pad:u8[3]=0@29}.
     * Response (4 B): {@code req_id:u32@0} ({@code 0} on refusal).
     */
    static int hcStructureFind(
        MinecraftServer srv,
        Mc264Adapter ad,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != WorldGenCodec.STRUCTURE_FIND_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < WorldGenCodec.STRUCTURE_FIND_RESP_BYTES
            || out.length < WorldGenCodec.STRUCTURE_FIND_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in[29] != 0 || in[30] != 0 || in[31] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int skipByte = in[28] & 0xFF;
        if (skipByte > 1) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        long targetHash = HostCallCodec.getLe64(in, 16);
        long radiusU = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 24));
        boolean skipKnown = skipByte == 1;

        HostCallCodec.putLe32(out, 0, 0);
        if (slot < 0 || slot >= MAX_MOD_SLOTS || targetHash == 0L
            || radiusU == 0L || radiusU > WorldGenCodec.STRUCTURE_FIND_MAX_RADIUS_CHUNKS) {
            return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
        }
        if (ad == null || ad.isServerStoppingOrStopped() || srv == null || !srv.isRunning()
            || srv.isStopped() || !srv.isSameThread()) {
            return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
        }
        synchronized (LOCK) {
            if (ACTIVE_BY_SLOT.containsKey(slot) || ACTIVE_BY_SLOT.size() >= MAX_ACTIVE_TOTAL) {
                return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
            }
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null || lvl.getServer() != srv) {
            return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
        }
        Registry<Structure> reg = lvl.registryAccess().lookup(Registries.STRUCTURE).orElse(null);
        if (reg == null) {
            return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
        }
        List<Holder<Structure>> targets = resolveTargets(reg, targetHash);
        if (targets.isEmpty()) {
            return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
        }
        StructureManager sm = lvl.structureManager();
        if (sm == null || !sm.shouldGenerateStructures()) {
            int reqId = allocAndCompleteImmediately(slot,
                new CompletedResult(0, WorldGenCodec.STRUCTURE_FIND_NOT_FOUND, 0, 0, 0, 0L));
            HostCallCodec.putLe32(out, 0, reqId);
            return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
        }

        ChunkGeneratorStructureState genState = lvl.getChunkSource().getGeneratorState();
        Map<StructurePlacement, List<Holder<Structure>>> byPlacement = new LinkedHashMap<>();
        for (Holder<Structure> h : targets) {
            List<StructurePlacement> placements = genState.getPlacementsForStructure(h);
            if (placements == null) {
                continue;
            }
            for (StructurePlacement pl : placements) {
                byPlacement.computeIfAbsent(pl, k -> new ArrayList<>()).add(h);
            }
        }
        if (byPlacement.isEmpty()) {
            int reqId = allocAndCompleteImmediately(slot,
                new CompletedResult(0, WorldGenCodec.STRUCTURE_FIND_NOT_FOUND, 0, 0, 0, 0L));
            HostCallCodec.putLe32(out, 0, reqId);
            return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
        }

        List<ConcentricTask> concentric = new ArrayList<>();
        List<RandomSpreadTask> spread = new ArrayList<>();
        for (Map.Entry<StructurePlacement, List<Holder<Structure>>> e : byPlacement.entrySet()) {
            StructurePlacement pl = e.getKey();
            if (pl instanceof ConcentricRingsStructurePlacement crp) {
                List<ChunkPos> ringPos = genState.getRingPositionsFor(crp);
                if (ringPos != null && !ringPos.isEmpty()) {
                    List<ChunkPos> sorted = new ArrayList<>(ringPos);
                    sorted.sort(Comparator.comparingDouble(cp -> distSq2d(
                        x, z,
                        SectionPos.sectionToBlockCoord(cp.x(), 8),
                        SectionPos.sectionToBlockCoord(cp.z(), 8))));
                    concentric.add(new ConcentricTask(crp, e.getValue(), sorted));
                }
            } else if (pl instanceof RandomSpreadStructurePlacement rsp) {
                spread.add(new RandomSpreadTask(rsp, e.getValue()));
            }
        }
        if (concentric.isEmpty() && spread.isEmpty()) {
            int reqId = allocAndCompleteImmediately(slot,
                new CompletedResult(0, WorldGenCodec.STRUCTURE_FIND_NOT_FOUND, 0, 0, 0, 0L));
            HostCallCodec.putLe32(out, 0, reqId);
            return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
        }

        int reqId;
        synchronized (LOCK) {
            if (ACTIVE_BY_SLOT.containsKey(slot) || ACTIVE_BY_SLOT.size() >= MAX_ACTIVE_TOTAL) {
                return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
            }
            reqId = allocReqIdLocked();
            ActiveSearch search = new ActiveSearch(
                reqId, slot, dim, x, z, (int) radiusU, skipKnown,
                genState.getLevelSeed(), concentric, spread);
            ACTIVE_BY_SLOT.put(slot, search);
            hasActive = true;
        }
        HostCallCodec.putLe32(out, 0, reqId);
        return WorldGenCodec.STRUCTURE_FIND_RESP_BYTES;
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_STRUCTURE_FIND_POLL} ({@code 721}).
     * Request (8 B): {@code slot:u32@0, req_id:u32@4}.
     * Response (24 B): {@code status:u8@0, pad:u8[3]=0@1, x:i32@4, y:i32@8, z:i32@12, structure_hash:u64@16}.
     * Completed results are consumed on poll and strictly scoped to the calling {@code slot}.
     */
    static int hcStructureFindPoll(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WorldGenCodec.STRUCTURE_FIND_POLL_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < WorldGenCodec.STRUCTURE_FIND_POLL_RESP_BYTES
            || out.length < WorldGenCodec.STRUCTURE_FIND_POLL_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int reqId = HostCallCodec.getLe32(in, 4);
        writeResult(out, WorldGenCodec.STRUCTURE_FIND_NONE, 0, 0, 0, 0L);
        if (slot < 0 || slot >= MAX_MOD_SLOTS || reqId == 0) {
            return WorldGenCodec.STRUCTURE_FIND_POLL_RESP_BYTES;
        }
        synchronized (LOCK) {
            ActiveSearch active = ACTIVE_BY_SLOT.get(slot);
            if (active != null && active.reqId == reqId) {
                writeResult(out, WorldGenCodec.STRUCTURE_FIND_PENDING, 0, 0, 0, 0L);
                return WorldGenCodec.STRUCTURE_FIND_POLL_RESP_BYTES;
            }
            ArrayDeque<CompletedResult> done = COMPLETED_BY_SLOT.get(slot);
            if (done != null) {
                java.util.Iterator<CompletedResult> it = done.iterator();
                while (it.hasNext()) {
                    CompletedResult r = it.next();
                    if (r.reqId() == reqId) {
                        it.remove();
                        if (done.isEmpty()) {
                            COMPLETED_BY_SLOT.remove(slot);
                        }
                        writeResult(out, r.status(), r.x(), r.y(), r.z(), r.structureHash());
                        return WorldGenCodec.STRUCTURE_FIND_POLL_RESP_BYTES;
                    }
                }
            }
        }
        return WorldGenCodec.STRUCTURE_FIND_POLL_RESP_BYTES;
    }

    /**
     * Steps active searches ring-by-ring on the server thread within {@link #TICK_BUDGET_NANOS},
     * {@link #MAX_CANDIDATE_STEPS_PER_TICK}, and {@link #MAX_CHUNK_LOADS_PER_TICK}.
     */
    static void onServerTickAfter(Mc264Adapter ad, MinecraftServer srv) {
        if (!hasActive) {
            return;
        }
        if (ad == null || ad.isServerStoppingOrStopped() || srv == null || !srv.isRunning()
            || srv.isStopped() || !srv.isSameThread()) {
            return;
        }
        List<ActiveSearch> snapshot;
        int startIdx;
        synchronized (LOCK) {
            if (ACTIVE_BY_SLOT.isEmpty()) {
                hasActive = false;
                return;
            }
            snapshot = new ArrayList<>(ACTIVE_BY_SLOT.values());
            startIdx = Math.floorMod(roundRobinCursor++, snapshot.size());
        }
        long deadline = System.nanoTime() + TICK_BUDGET_NANOS;
        int[] counters = new int[2]; // [0] = candidate steps, [1] = STRUCTURE_STARTS loads
        int n = snapshot.size();
        for (int offset = 0; offset < n; offset++) {
            if (counters[0] >= MAX_CANDIDATE_STEPS_PER_TICK || System.nanoTime() >= deadline) {
                break;
            }
            ActiveSearch s = snapshot.get((startIdx + offset) % n);
            boolean finished = stepSearch(ad, srv, s, deadline, counters);
            if (finished) {
                completeSearch(s, s.toResult());
            }
        }
    }

    /** Clears any active search and retained completed results owned by {@code slot}. */
    static void clearSlot(int slot) {
        synchronized (LOCK) {
            ACTIVE_BY_SLOT.remove(slot);
            COMPLETED_BY_SLOT.remove(slot);
            hasActive = !ACTIVE_BY_SLOT.isEmpty();
        }
    }

    /** Clears all active searches and retained completed results (server stop / world load / reset). */
    static void reset() {
        synchronized (LOCK) {
            ACTIVE_BY_SLOT.clear();
            COMPLETED_BY_SLOT.clear();
            roundRobinCursor = 0;
            hasActive = false;
        }
    }

    /** Package-private test helper inserting a completed result to verify scoping, eviction, and consume-on-poll. */
    static int recordCompletedForTest(int slot, int status, int x, int y, int z, long structureHash) {
        return allocAndCompleteImmediately(slot, new CompletedResult(0, status, x, y, z, structureHash));
    }

    private static int allocReqIdLocked() {
        int id = nextReqId++;
        if (id == 0) {
            id = nextReqId++;
        }
        return id;
    }

    private static int allocAndCompleteImmediately(int slot, CompletedResult template) {
        synchronized (LOCK) {
            int id = allocReqIdLocked();
            pushCompletedLocked(slot, new CompletedResult(
                id, template.status(), template.x(), template.y(), template.z(), template.structureHash()));
            return id;
        }
    }

    private static void completeSearch(ActiveSearch s, CompletedResult res) {
        synchronized (LOCK) {
            if (ACTIVE_BY_SLOT.remove(s.slot, s)) {
                pushCompletedLocked(s.slot, res);
            }
            hasActive = !ACTIVE_BY_SLOT.isEmpty();
        }
    }

    private static void pushCompletedLocked(int slot, CompletedResult res) {
        ArrayDeque<CompletedResult> q = COMPLETED_BY_SLOT.computeIfAbsent(slot, k -> new ArrayDeque<>(MAX_COMPLETED_PER_SLOT));
        while (q.size() >= MAX_COMPLETED_PER_SLOT) {
            q.removeFirst();
        }
        q.addLast(res);
    }

    private static void writeResult(byte[] out, int status, int x, int y, int z, long structureHash) {
        out[0] = (byte) status;
        out[1] = 0;
        out[2] = 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, x);
        HostCallCodec.putLe32(out, 8, y);
        HostCallCodec.putLe32(out, 12, z);
        HostCallCodec.putLe64(out, 16, structureHash);
    }

    /**
     * Resolves {@code targetHash} against {@code Registries.STRUCTURE}:
     * first an exact structure ID ({@code "ns:id"}), then a bound structure tag
     * ({@code "#ns:tag"} or {@code "ns:tag"}).
     */
    static List<Holder<Structure>> resolveTargets(Registry<Structure> reg, long targetHash) {
        for (Identifier id : reg.keySet()) {
            if (Xxh64.hash(id.toString()) == targetHash) {
                Optional<Holder.Reference<Structure>> ref = reg.get(id);
                if (ref.isPresent()) {
                    return List.of(ref.get());
                }
                return List.of();
            }
        }
        try (Stream<HolderSet.Named<Structure>> stream = reg.getTags()) {
            java.util.Iterator<HolderSet.Named<Structure>> it = stream.iterator();
            while (it.hasNext()) {
                HolderSet.Named<Structure> named = it.next();
                if (named == null || !named.isBound() || named.size() == 0) {
                    continue;
                }
                TagKey<Structure> key = named.key();
                if (key == null || key.location() == null) {
                    continue;
                }
                String loc = key.location().toString();
                if (Xxh64.hash("#" + loc) == targetHash || Xxh64.hash(loc) == targetHash) {
                    List<Holder<Structure>> out = new ArrayList<>(named.size());
                    for (int i = 0; i < named.size(); i++) {
                        out.add(named.get(i));
                    }
                    return out;
                }
            }
        } catch (IllegalStateException unboundTags) {
            return List.of();
        }
        return List.of();
    }

    private static long hashOf(Registry<Structure> reg, Holder<Structure> holder) {
        Optional<ResourceKey<Structure>> rk = holder.unwrapKey();
        if (rk.isPresent()) {
            return Xxh64.hash(rk.get().identifier().toString());
        }
        Identifier id = reg.getKey(holder.value());
        return id != null ? Xxh64.hash(id.toString()) : 0L;
    }

    private static boolean stepSearch(
        Mc264Adapter ad,
        MinecraftServer srv,
        ActiveSearch s,
        long deadline,
        int[] counters
    ) {
        ServerLevel lvl = ad.levelForDim(s.dim);
        if (lvl == null || lvl.getServer() != srv) {
            return true;
        }
        StructureManager sm = lvl.structureManager();
        Registry<Structure> reg = lvl.registryAccess().lookup(Registries.STRUCTURE).orElse(null);
        if (sm == null || reg == null || !sm.shouldGenerateStructures()) {
            return true;
        }
        ChunkGeneratorStructureState genState = lvl.getChunkSource().getGeneratorState();

        // Phase 1: ConcentricRingsStructurePlacement (e.g. strongholds), sorted nearest-first.
        while (s.concentricIdx < s.concentricTasks.size()) {
            ConcentricTask task = s.concentricTasks.get(s.concentricIdx);
            while (task.cursor < task.positions.size()) {
                if (counters[0] >= MAX_CANDIDATE_STEPS_PER_TICK || System.nanoTime() >= deadline) {
                    return false;
                }
                ChunkPos cp = task.positions.get(task.cursor);
                BlockPos locatePos = task.placement.getLocatePos(cp);
                if (s.found && distSq2d(s.originX, s.originZ, locatePos.getX(), locatePos.getZ()) >= s.bestDistSq) {
                    // Remaining positions in this task are sorted farther away (within 1 chunk offset).
                    task.cursor = task.positions.size();
                    break;
                }
                int probe = probeHolders(lvl, sm, reg, task.placement, cp, task.structures, s, task.holderIdx, counters);
                if (probe == PROBE_YIELD) {
                    return false;
                }
                if (probe >= 0) {
                    task.holderIdx = probe;
                    return false;
                }
                task.holderIdx = 0;
                task.cursor++;
                if (probe == PROBE_FOUND) {
                    break;
                }
            }
            s.concentricIdx++;
        }

        // Phase 2: RandomSpreadStructurePlacement, ring-by-ring in [0, maxRadius].
        if (s.spreadTasks.isEmpty()) {
            return true;
        }
        while (s.ring <= s.maxRadius) {
            if (s.found && minNextRingDistSq(s.ring, s.minSpreadSpacing) >= s.bestDistSq) {
                return true;
            }
            while (s.spreadIdx < s.spreadTasks.size()) {
                RandomSpreadTask task = s.spreadTasks.get(s.spreadIdx);
                int spacing = task.placement.spacing();
                while (s.dx <= s.ring) {
                    while (s.dz <= s.ring) {
                        if (isOnRingPerimeter(s.ring, s.dx, s.dz)) {
                            if (counters[0] >= MAX_CANDIDATE_STEPS_PER_TICK || System.nanoTime() >= deadline) {
                                return false;
                            }
                            int gx = s.originCx + spacing * s.dx;
                            int gz = s.originCz + spacing * s.dz;
                            ChunkPos cp = task.placement.getPotentialStructureChunk(s.levelSeed, gx, gz);
                            if (ChunkPos.isValid(cp.x(), cp.z())
                                && task.placement.isStructureChunk(genState, cp.x(), cp.z())) {
                                BlockPos locatePos = task.placement.getLocatePos(cp);
                                if (!s.found || distSq2d(s.originX, s.originZ, locatePos.getX(), locatePos.getZ()) < s.bestDistSq) {
                                    int probe = probeHolders(
                                        lvl, sm, reg, task.placement, cp, task.structures, s, s.holderIdx, counters);
                                    if (probe == PROBE_YIELD) {
                                        return false;
                                    }
                                    if (probe >= 0) {
                                        s.holderIdx = probe;
                                        return false;
                                    }
                                } else {
                                    counters[0]++;
                                }
                            } else {
                                counters[0]++;
                            }
                            s.holderIdx = 0;
                        }
                        s.dz++;
                    }
                    s.dx++;
                    s.dz = -s.ring;
                }
                s.spreadIdx++;
                s.dx = -s.ring;
                s.dz = -s.ring;
                s.holderIdx = 0;
            }
            s.ring++;
            s.spreadIdx = 0;
            s.dx = -s.ring;
            s.dz = -s.ring;
            s.holderIdx = 0;
        }
        return true;
    }

    private static final int PROBE_NONE = -1;
    private static final int PROBE_FOUND = -2;
    private static final int PROBE_YIELD = -3;

    /**
     * Checks {@code structures[startHolderIdx..]} at {@code cp}.
     * Returns {@link #PROBE_FOUND}, {@link #PROBE_NONE}, {@link #PROBE_YIELD}, or a non-negative
     * {@code holderIdx} at which to resume next tick when the {@code STRUCTURE_STARTS} load cap
     * is reached. Never promotes a chunk past {@link ChunkStatus#STRUCTURE_STARTS} and never
     * mutates {@link StructureStart} reference counts.
     */
    private static int probeHolders(
        ServerLevel lvl,
        StructureManager sm,
        Registry<Structure> reg,
        StructurePlacement placement,
        ChunkPos cp,
        List<Holder<Structure>> structures,
        ActiveSearch s,
        int startHolderIdx,
        int[] counters
    ) {
        for (int i = startHolderIdx; i < structures.size(); i++) {
            if (counters[0] >= MAX_CANDIDATE_STEPS_PER_TICK) {
                return i;
            }
            Holder<Structure> h = structures.get(i);
            counters[0]++;
            StructureCheckResult cr = sm.checkStructurePresence(cp, h.value(), placement, s.skipKnown);
            if (cr == StructureCheckResult.START_NOT_PRESENT) {
                continue;
            }
            if (!s.skipKnown && cr == StructureCheckResult.START_PRESENT) {
                s.consider(placement.getLocatePos(cp), hashOf(reg, h));
                return PROBE_FOUND;
            }
            if (counters[1] >= MAX_CHUNK_LOADS_PER_TICK) {
                return i;
            }
            counters[1]++;
            ChunkAccess chunk = lvl.getChunk(cp.x(), cp.z(), ChunkStatus.STRUCTURE_STARTS);
            StructureStart start = chunk != null ? sm.getStartForStructure(h.value(), chunk) : null;
            if (start != null && (!s.skipKnown || start.canBeReferenced())) {
                s.consider(placement.getLocatePos(start.getChunkPos()), hashOf(reg, h));
                return PROBE_FOUND;
            }
        }
        return PROBE_NONE;
    }
}