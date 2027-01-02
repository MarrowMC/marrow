package com.marrow.mc264;

import com.marrow.bridge.MarrowPalettedContainerAccess;
import com.marrow.hostcore.Mc264TerrainHooks.MetaHolder;
import com.marrow.hostcore.Mc264TerrainHooks.TaskQueueAccess;
import com.marrow.hostcore.Mc264TerrainHooks.TaskStateAccess;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Backend-agnostic client chunk-arrival latency accelerator for Minecraft {@code 26.4.1}.
 *
 * <p>All three optimizations are 100% visually identical to vanilla {@code 26.4.1}, gated on
 * {@link RenderpearlTerrainAccel#terrainRebuildEnabled} (disabled by default on bare Marrow),
 * and independently ablatable via {@code -Dmarrow.accel.disable=...}:
 * <ul>
 *   <li>{@code light_poll_budget}: time-budgeted {@code ClientLevel.pollLightUpdates()} drain
 *       with a floor equal to vanilla's per-call count so burst arrivals clear light readiness in
 *       1-2 frames without frame-time spikes.</li>
 *   <li>{@code occ_uncompiled_vis}: exact pre-compile 6x6 {@code VisibilitySet} resolution for
 *       {@code UNCOMPILED} sections inside {@code SectionOcclusionGraph.runUpdates}, eliminating
 *       the serial compile-and-upload wavefront while preserving exact vanilla occlusion.</li>
 *   <li>{@code task_queue_priority}: frustum and look-direction weighted
 *       {@code SectionTaskDynamicQueue.poll()} with O(1) swap-remove and exact vanilla
 *       {@code recompileQuota} fairness semantics.</li>
 * </ul>
 */
public final class ClientArrivalAccel {
    /** Ablation flag: {@code light_poll_budget}. */
    public static final boolean DISABLE_LIGHT_POLL_BUDGET =
        RenderpearlTerrainAccel.isDisabled("light_poll_budget") || RenderpearlTerrainAccel.isDisabled("all");
    /** Ablation flag: {@code occ_uncompiled_vis}. */
    public static final boolean DISABLE_OCC_UNCOMPILED_VIS =
        RenderpearlTerrainAccel.isDisabled("occ_uncompiled_vis") || RenderpearlTerrainAccel.isDisabled("all");
    /** Ablation flag: {@code task_queue_priority}. */
    public static final boolean DISABLE_TASK_QUEUE_PRIORITY =
        RenderpearlTerrainAccel.isDisabled("task_queue_priority") || RenderpearlTerrainAccel.isDisabled("all");
    private static final boolean DISABLE_ROTATING_REPOSITION =
        RenderpearlTerrainAccel.isDisabled("rotating_reposition") || RenderpearlTerrainAccel.isDisabled("all");
    private static final boolean DISABLE_OCCLUSION_SECTION_STEP =
        RenderpearlTerrainAccel.isDisabled("occlusion_section_step") || RenderpearlTerrainAccel.isDisabled("all");

    /** Full 36-bit visibility mask (all 6x6 {@link Direction} pairs visible). */
    public static final long ALL_VIS_BITS = (1L << 36) - 1L;

    private static final int VANILLA_LIGHT_POLL_BURST_THRESHOLD = 1000;
    private static final int DEFAULT_LIGHT_POLL_BUDGET_US = 750;
    private static final int MIN_LIGHT_POLL_BUDGET_US = 250;
    private static final int MAX_LIGHT_POLL_BUDGET_US = 10_000;
    /**
     * Per-call cap on extra light-queue items drained above vanilla's floor when queue size is
     * below {@link #VANILLA_LIGHT_POLL_BURST_THRESHOLD}. Bounding each frame's drain prevents the
     * immediately following unbounded {@code LevelLightEngine.runLightUpdates()} from spiking the
     * render thread on 6-core and older CPUs.
     */
    static final int MAX_LIGHT_POLL_ITEMS = 48;
    static final int DEFAULT_LIGHT_POLL_MAX_BURST = 256;
    private static final int MAX_LIGHT_POLL_BURST_CAP = 4096;
    private static final long LIGHT_POLL_BUDGET_NS = resolveLightPollBudgetNs();
    /**
     * Opt-in smooth burst pacing ({@code -Dmarrow.accel.lightPollSmoothBurst=true}). Defaults to
     * {@code false} to retain vanilla's {@code size >= 1000} full-drain compatibility contract.
     */
    static final boolean SMOOTH_LIGHT_POLL_BURST = Boolean.getBoolean("marrow.accel.lightPollSmoothBurst");
    static final int LIGHT_POLL_MAX_BURST = resolveLightPollMaxBurst();

    private static final int MAX_RECOMPILE_QUOTA = 2;
    private static final double NEARBY_RADIUS_SQR = 256.0;
    private static final double PREVIS_NEARBY_RADIUS_SQR = 1024.0;
    private static final double OUT_OF_FRUSTUM_WEIGHT = 8.0;
    private static final double BEHIND_PLANE_WEIGHT = 4.0;
    private static final float FRUSTUM_BOX_MARGIN = 0.5f;
    private static final float PREVIS_FRUSTUM_MARGIN = 16.5f;

    // Direction ordinals verified against net.minecraft.core.Direction:
    // DOWN=0, UP=1, NORTH=2, SOUTH=3, WEST=4, EAST=5.
    // Avoid touching Direction.<clinit> here so unit tests on the slim CI classpath
    // (without commons-lang3) can initialize ClientArrivalAccel cleanly.
    static final int DIR_DOWN = 0;
    static final int DIR_UP = 1;
    static final int DIR_NORTH = 2;
    static final int DIR_SOUTH = 3;
    static final int DIR_WEST = 4;
    static final int DIR_EAST = 5;

    private static final int[] EDGE_INDICES = buildEdgeIndices();
    private static final long[] FACE_MASK_TO_VIS_BITS = buildFaceMaskToVisBits();
    private static final ThreadLocal<VisScratch> TL_VIS = ThreadLocal.withInitial(VisScratch::new);

    // Render-thread scratch for camera priority snapshots.
    private static final Matrix4f SCRATCH_MVP = new Matrix4f();
    private static volatile PriorityView cameraPriorityView;
    private static volatile int levelEpoch;

    // Render-thread light poll counters.
    private static long statLightPollCalls;
    private static long statLightPollItems;
    private static long statLightPollExtraItems;
    private static long statLightPollBudgetHits;

    // Pre-compile occlusion visibility counters (may run on render or background thread).
    private static final AtomicLong STAT_PREVIS_CACHE_HITS = new AtomicLong();
    private static final AtomicLong STAT_PREVIS_COMPUTED = new AtomicLong();
    private static final AtomicLong STAT_PREVIS_OPEN = new AtomicLong();
    private static final AtomicLong STAT_PREVIS_SOLID = new AtomicLong();
    private static final AtomicLong STAT_PREVIS_PARTIAL = new AtomicLong();
    private static final AtomicLong STAT_PREVIS_SKIP_FRUSTUM = new AtomicLong();

    // Task queue priority counters (worker threads under queue monitor).
    private static final AtomicLong STAT_Q_POLLS = new AtomicLong();
    private static final AtomicLong STAT_Q_IN_FRUSTUM = new AtomicLong();
    private static final AtomicLong STAT_Q_OUT_FRUSTUM = new AtomicLong();
    private static final AtomicLong STAT_Q_CANCELLED_DROPPED = new AtomicLong();

    private ClientArrivalAccel() {}

    private static long resolveLightPollBudgetNs() {
        String raw = System.getProperty("marrow.accel.lightPollBudgetUs");
        if (raw == null || raw.isBlank()) {
            return DEFAULT_LIGHT_POLL_BUDGET_US * 1_000L;
        }
        try {
            int us = Integer.parseInt(raw.trim());
            if (us < MIN_LIGHT_POLL_BUDGET_US) {
                us = MIN_LIGHT_POLL_BUDGET_US;
            } else if (us > MAX_LIGHT_POLL_BUDGET_US) {
                us = MAX_LIGHT_POLL_BUDGET_US;
            }
            return us * 1_000L;
        } catch (NumberFormatException ignored) {
            return DEFAULT_LIGHT_POLL_BUDGET_US * 1_000L;
        }
    }

    private static int resolveLightPollMaxBurst() {
        String raw = System.getProperty("marrow.accel.lightPollMaxBurst");
        if (raw == null || raw.isBlank()) {
            return DEFAULT_LIGHT_POLL_MAX_BURST;
        }
        try {
            int v = Integer.parseInt(raw.trim());
            return Math.max(MAX_LIGHT_POLL_ITEMS, Math.min(MAX_LIGHT_POLL_BURST_CAP, v));
        } catch (NumberFormatException ignored) {
            return DEFAULT_LIGHT_POLL_MAX_BURST;
        }
    }

    private static int[] buildEdgeIndices() {
        int[] indices = new int[1352];
        int p = 0;
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    if (x == 0 || x == 15 || y == 0 || y == 15 || z == 0 || z == 15) {
                        indices[p++] = (y << 8) | (z << 4) | x;
                    }
                }
            }
        }
        return indices;
    }

    private static long[] buildFaceMaskToVisBits() {
        long[] table = new long[64];
        for (int mask = 1; mask < 64; mask++) {
            long bits = 0L;
            for (int d1 = 0; d1 < 6; d1++) {
                if ((mask & (1 << d1)) == 0) {
                    continue;
                }
                int row = d1 * 6;
                for (int d2 = 0; d2 < 6; d2++) {
                    if ((mask & (1 << d2)) != 0) {
                        bits |= 1L << (row + d2);
                    }
                }
            }
            table[mask] = bits;
        }
        return table;
    }

    /** Resets cached camera priority state and invalidates pre-vis entries on level reset. */
    public static void onLevelReset() {
        cameraPriorityView = null;
        levelEpoch++;
        synchronized (Q_CACHE) {
            Q_CACHE.reset();
        }
    }

    /** Returns a compact summary fragment appended to {@link RenderpearlTerrainAccel#statsSummary()}. */
    public static String statsSummary() {
        return String.format(
            Locale.ROOT,
            " arrival(lightPoll=%d/%d/+%d/cap=%d preVis=hit:%d,calc:%d[open:%d,solid:%d,part:%d,skip:%d] qPoll=%d[in:%d,out:%d,cncl:%d])",
            statLightPollCalls, statLightPollItems, statLightPollExtraItems, statLightPollBudgetHits,
            STAT_PREVIS_CACHE_HITS.get(), STAT_PREVIS_COMPUTED.get(),
            STAT_PREVIS_OPEN.get(), STAT_PREVIS_SOLID.get(), STAT_PREVIS_PARTIAL.get(),
            STAT_PREVIS_SKIP_FRUSTUM.get(),
            STAT_Q_POLLS.get(), STAT_Q_IN_FRUSTUM.get(), STAT_Q_OUT_FRUSTUM.get(), STAT_Q_CANCELLED_DROPPED.get()
        );
    }

    // -------------------------------------------------------------------------
    // 1. Time-budgeted ClientLevel.pollLightUpdates() drain
    // -------------------------------------------------------------------------

    /**
     * Hook at the head of {@code ClientLevel.pollLightUpdates()}.
     *
     * @return {@code true} when this method handled the drain, or {@code false} to run vanilla
     */
    public static boolean tryPollLightUpdates(Deque<Runnable> queue) {
        if (!RenderpearlTerrainAccel.terrainRebuildEnabled || DISABLE_LIGHT_POLL_BUDGET || queue == null) {
            return false;
        }
        return pollLightUpdatesWithBudget(
            queue, LIGHT_POLL_BUDGET_NS, MAX_LIGHT_POLL_ITEMS, SMOOTH_LIGHT_POLL_BURST, LIGHT_POLL_MAX_BURST);
    }

    /**
     * Package-accessible core for unit testing with default per-call item cap and compatibility
     * burst behavior.
     */
    static boolean pollLightUpdatesWithBudget(Deque<Runnable> queue, long budgetNs) {
        return pollLightUpdatesWithBudget(queue, budgetNs, MAX_LIGHT_POLL_ITEMS, false, DEFAULT_LIGHT_POLL_MAX_BURST);
    }

    /**
     * Package-accessible core for unit testing with compatibility burst behavior. Always drains at
     * least vanilla's count ({@code size < 1000 ? max(10, size / 10) : size}) and never exceeds
     * {@code min(size, max(vanillaLimit, maxTargetItems))}, draining items past
     * {@code vanillaLimit} while within {@code budgetNs}.
     */
    static boolean pollLightUpdatesWithBudget(Deque<Runnable> queue, long budgetNs, int maxTargetItems) {
        return pollLightUpdatesWithBudget(queue, budgetNs, maxTargetItems, false, DEFAULT_LIGHT_POLL_MAX_BURST);
    }

    /**
     * Computes the time-budgeted drain target in smooth-burst mode, ramping linearly from
     * {@code maxTargetItems} at {@code 10 * maxTargetItems} (480) to {@code maxBurstItems} (256)
     * at {@link #VANILLA_LIGHT_POLL_BURST_THRESHOLD} (1000) with no discontinuity at 999 -> 1000.
     */
    static int computeSmoothLightPollTarget(int size, int maxTargetItems, int maxBurstItems) {
        int burstCap = Math.max(maxTargetItems, maxBurstItems);
        int rampStart = maxTargetItems * 10;
        if (size <= rampStart || rampStart >= VANILLA_LIGHT_POLL_BURST_THRESHOLD) {
            return maxTargetItems;
        }
        if (size >= VANILLA_LIGHT_POLL_BURST_THRESHOLD) {
            return burstCap;
        }
        long num = (long) (size - rampStart) * (burstCap - maxTargetItems);
        return maxTargetItems + (int) (num / (VANILLA_LIGHT_POLL_BURST_THRESHOLD - rampStart));
    }

    /**
     * Package-accessible core supporting opt-in smooth burst pacing. When {@code smoothBurst} is
     * {@code true}, the mandatory floor stays continuous ({@code max(10, size / 10)}) across the
     * 1,000-item threshold (guaranteeing at least 10% progress per poll and eventual completion),
     * while extra items up to {@link #computeSmoothLightPollTarget} drain only within {@code budgetNs}.
     */
    static boolean pollLightUpdatesWithBudget(
        Deque<Runnable> queue, long budgetNs, int maxTargetItems, boolean smoothBurst, int maxBurstItems
    ) {
        statLightPollCalls++;
        int size = queue.size();
        if (size == 0) {
            return true;
        }
        int vanillaLimit;
        int target;
        if (smoothBurst) {
            vanillaLimit = Math.max(10, size / 10);
            target = computeSmoothLightPollTarget(size, maxTargetItems, maxBurstItems);
        } else {
            vanillaLimit = size < VANILLA_LIGHT_POLL_BURST_THRESHOLD ? Math.max(10, size / 10) : size;
            target = maxTargetItems;
        }
        int maxItems = Math.min(size, Math.max(vanillaLimit, target));
        if (maxItems <= vanillaLimit) {
            int drained = 0;
            for (int i = 0; i < maxItems; i++) {
                Runnable task = queue.poll();
                if (task == null) {
                    break;
                }
                task.run();
                drained++;
            }
            statLightPollItems += drained;
            return true;
        }
        long deadline = System.nanoTime() + budgetNs;
        int drained = 0;
        for (int i = 0; i < maxItems; i++) {
            if (i >= vanillaLimit && System.nanoTime() - deadline >= 0L) {
                statLightPollBudgetHits++;
                break;
            }
            Runnable task = queue.poll();
            if (task == null) {
                break;
            }
            task.run();
            drained++;
        }
        statLightPollItems += drained;
        if (drained > vanillaLimit) {
            statLightPollExtraItems += (drained - vanillaLimit);
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // 2. Exact pre-compile VisibilitySet for UNCOMPILED sections in SectionOcclusionGraph
    // -------------------------------------------------------------------------

    /**
     * Hook right after {@code RenderSection.getSectionMesh()} inside
     * {@code SectionOcclusionGraph.runUpdates}. When {@code mesh} is
     * {@link CompiledSectionMesh#UNCOMPILED}, resolves the section's exact 6x6 face visibility
     * directly from the loaded {@link LevelChunkSection} (bit-for-bit identical to
     * {@code VisGraph.resolve()}) and caches the result on the {@code RenderSection}.
     */
    public static SectionMesh resolveOcclusionMesh(
        SectionRenderDispatcher.RenderSection section,
        SectionMesh mesh
    ) {
        if (mesh != CompiledSectionMesh.UNCOMPILED
            || !RenderpearlTerrainAccel.terrainRebuildEnabled
            || DISABLE_OCC_UNCOMPILED_VIS
            || section == null) {
            return mesh;
        }
        int epoch = levelEpoch;
        long node = section.getSectionNode();
        MetaHolder holder = section instanceof MetaHolder mh ? mh : null;
        if (holder != null) {
            Object cached = holder.marrow$getMeta();
            if (cached instanceof PreVisEntry entry
                && entry.sectionNode == node
                && entry.levelEpoch == epoch) {
                STAT_PREVIS_CACHE_HITS.incrementAndGet();
                return entry.mesh;
            }
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc != null ? mc.level : null;
        if (level == null || levelEpoch != epoch) {
            return mesh;
        }
        int cx = SectionPos.x(node);
        int cy = SectionPos.y(node);
        int cz = SectionPos.z(node);
        PriorityView view = cameraPriorityView;
        if (view != null && !isPreVisCandidate(cx, cy, cz, view)) {
            STAT_PREVIS_SKIP_FRUSTUM.incrementAndGet();
            return mesh;
        }
        LevelChunk chunk;
        try {
            chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
        } catch (RuntimeException ignored) {
            // Concurrent ClientChunkCache.updateViewRadius on the render thread can swap storage
            // between inRange() and getIndex() during background scheduleFullUpdate().
            return mesh;
        }
        // Skip cold-spilled chunks so Worker-Main never faults mmap sections during occlusion updates.
        if (chunk == null || ColdChunkStore.isSpilled(chunk)) {
            return mesh;
        }
        int secIdx = chunk.getSectionIndexFromSectionY(cy);
        LevelChunkSection[] sections = chunk.getSections();
        if (sections == null || secIdx < 0 || secIdx >= sections.length) {
            return mesh;
        }
        LevelChunkSection chunkSection = sections[secIdx];
        if (chunkSection == null) {
            return mesh;
        }
        long visBits = computeExactVisibilityBitsOrTorn(chunkSection);
        if (visBits < 0L) {
            return mesh;
        }
        SectionMesh resolved;
        if (visBits == ALL_VIS_BITS) {
            STAT_PREVIS_OPEN.incrementAndGet();
            resolved = CompiledSectionMesh.EMPTY;
        } else if (visBits == 0L) {
            STAT_PREVIS_SOLID.incrementAndGet();
            resolved = CompiledSectionMesh.UNCOMPILED;
        } else {
            STAT_PREVIS_PARTIAL.incrementAndGet();
            resolved = new PreVisMesh(visBits);
        }
        STAT_PREVIS_COMPUTED.incrementAndGet();
        if (holder != null
            && levelEpoch == epoch
            && section.getSectionMesh() == CompiledSectionMesh.UNCOMPILED
            && section.getSectionNode() == node) {
            holder.marrow$setMeta(new PreVisEntry(node, epoch, resolved));
        }
        return resolved;
    }

    static boolean isPreVisCandidate(int cx, int cy, int cz, PriorityView view) {
        int ox = cx << 4;
        int oy = cy << 4;
        int oz = cz << 4;
        double dx = (ox + 8.0) - view.camX;
        double dy = (oy + 8.0) - view.camY;
        double dz = (oz + 8.0) - view.camZ;
        if (dx * dx + dy * dy + dz * dz <= PREVIS_NEARBY_RADIUS_SQR) {
            return true;
        }
        return isSectionInSideFrustum(ox, oy, oz, view, PREVIS_FRUSTUM_MARGIN);
    }

    /** Clears cached pre-compile visibility metadata when a {@code RenderSection} resets or compiles. */
    public static void clearPreVisCache(SectionRenderDispatcher.RenderSection section) {
        if (section instanceof MetaHolder holder) {
            holder.marrow$setMeta(null);
        }
    }

    /**
     * Computes the exact 36-bit {@code VisibilitySet} mask for {@code section}, bit-for-bit
     * identical to {@code VisGraph.resolve()} fed with {@code BlockState.isSolidRender()}.
     */
    public static long computeExactVisibilityBits(LevelChunkSection section) {
        long bits = computeExactVisibilityBitsOrTorn(section);
        return bits < 0L ? 0L : bits;
    }

    @SuppressWarnings("unchecked")
    private static long computeExactVisibilityBitsOrTorn(LevelChunkSection section) {
        if (section.hasOnlyAir()) {
            return ALL_VIS_BITS;
        }
        VisScratch scratch = TL_VIS.get();
        if (section.getStates() instanceof MarrowPalettedContainerAccess access) {
            access.marrow$snapshotData(scratch.pair);
            Palette<BlockState> palette = (Palette<BlockState>) scratch.pair[0];
            BitStorage storage = (BitStorage) scratch.pair[1];
            scratch.pair[0] = null;
            scratch.pair[1] = null;
            if (palette != null && storage != null) {
                try {
                    int paletteSize = palette.getSize();
                    if (storage.getBits() == 0 || paletteSize <= 1) {
                        BlockState only = palette.valueFor(0);
                        return only != null && only.isSolidRender() ? 0L : ALL_VIS_BITS;
                    }
                    if (paletteSize <= scratch.solidByPalette.length) {
                        boolean anySolid = false;
                        boolean allSolid = true;
                        for (int p = 0; p < paletteSize; p++) {
                            BlockState bs = palette.valueFor(p);
                            boolean solid = bs != null && bs.isSolidRender();
                            scratch.solidByPalette[p] = solid;
                            if (solid) {
                                anySolid = true;
                            } else {
                                allSolid = false;
                            }
                        }
                        if (!anySolid) {
                            return ALL_VIS_BITS;
                        }
                        if (allSolid) {
                            return 0L;
                        }
                        if (storage.getClass() == SimpleBitStorage.class && storage.getSize() == 4096) {
                            int bits = storage.getBits();
                            if (bits == 4 && paletteSize <= 16) {
                                long[] raw = ((SimpleBitStorage) storage).getRaw();
                                if (raw.length == 256) {
                                    int packedCount = packOpaqueBits4(
                                        raw, scratch.solidByPalette, paletteSize, scratch.unpackedIds, scratch.opaqueBits);
                                    if (packedCount >= 0) {
                                        return computeVisibilityBitsFromOpaque(
                                            scratch.opaqueBits, packedCount, scratch.queue);
                                    }
                                }
                            } else if (bits == 5 && paletteSize <= 32) {
                                long[] raw = ((SimpleBitStorage) storage).getRaw();
                                if (raw.length == 342) {
                                    int packedCount = packOpaqueBits5(
                                        raw, scratch.solidByPalette, paletteSize, scratch.opaqueBits);
                                    if (packedCount >= 0) {
                                        return computeVisibilityBitsFromOpaque(
                                            scratch.opaqueBits, packedCount, scratch.queue);
                                    }
                                }
                            }
                        }
                        storage.unpack(scratch.unpackedIds);
                        long[] opaque = scratch.opaqueBits;
                        Arrays.fill(opaque, 0L);
                        int solidCount = 0;
                        int[] ids = scratch.unpackedIds;
                        boolean[] solidLut = scratch.solidByPalette;
                        for (int i = 0; i < 4096; i++) {
                            int pid = ids[i];
                            boolean solid = pid >= 0 && pid < paletteSize
                                ? solidLut[pid]
                                : isSolidFallback(palette, pid);
                            if (solid) {
                                opaque[i >>> 6] |= (1L << (i & 63));
                                solidCount++;
                            }
                        }
                        return computeVisibilityBitsFromOpaque(opaque, solidCount, scratch.queue);
                    }
                    // GlobalPalette (>256 entries): unpack once and query palette directly.
                    storage.unpack(scratch.unpackedIds);
                    long[] opaque = scratch.opaqueBits;
                    Arrays.fill(opaque, 0L);
                    int solidCount = 0;
                    int[] ids = scratch.unpackedIds;
                    for (int i = 0; i < 4096; i++) {
                        if (isSolidFallback(palette, ids[i])) {
                            opaque[i >>> 6] |= (1L << (i & 63));
                            solidCount++;
                        }
                    }
                    return computeVisibilityBitsFromOpaque(opaque, solidCount, scratch.queue);
                } catch (RuntimeException torn) {
                    // Concurrent palette resize/insertion during background scheduleFullUpdate:
                    // fall back cleanly to vanilla UNCOMPILED for this pass without caching.
                    return -1L;
                }
            }
        }
        // Fallback path if MarrowPalettedContainerAccess is unavailable (e.g. standalone unit tests).
        long[] opaque = scratch.opaqueBits;
        Arrays.fill(opaque, 0L);
        int solidCount = 0;
        for (int y = 0; y < 16; y++) {
            int yBase = y << 8;
            for (int z = 0; z < 16; z++) {
                int yzBase = yBase | (z << 4);
                for (int x = 0; x < 16; x++) {
                    if (section.getBlockState(x, y, z).isSolidRender()) {
                        int idx = yzBase | x;
                        opaque[idx >>> 6] |= (1L << (idx & 63));
                        solidCount++;
                    }
                }
            }
        }
        return computeVisibilityBitsFromOpaque(opaque, solidCount, scratch.queue);
    }

    /**
     * Builds the 64-word {@code opaqueOut} bitset directly from a 4-bit, 4,096-entry
     * {@link SimpleBitStorage} backing array (256 {@code long}s, 16 nibbles per word) using the
     * first 256 entries of {@code lut256} (reusing {@code VisScratch.unpackedIds}, zero extra
     * storage). Returns the opaque cell count, or {@code -1} if any nibble is {@code >= paletteSize}
     * (torn/growing snapshot) so the caller falls through to the checked unpack path.
     */
    static int packOpaqueBits4(
        long[] raw, boolean[] solidByPalette, int paletteSize, int[] lut256, long[] opaqueOut
    ) {
        if (paletteSize < 16) {
            // -1 keeps bit 31 set for every shift 0, 2, ..., 14, flagging any out-of-range nibble.
            Arrays.fill(lut256, 0, 256, -1);
        }
        for (int hi = 0; hi < paletteSize; hi++) {
            int hiBit = solidByPalette[hi] ? 2 : 0;
            int row = hi << 4;
            for (int lo = 0; lo < paletteSize; lo++) {
                lut256[row | lo] = hiBit | (solidByPalette[lo] ? 1 : 0);
            }
        }
        int zeroWordBits = solidByPalette[0] ? 0xFFFF : 0;
        int solidCount = 0;
        int invalid = 0;
        for (int o = 0; o < 64; o++) {
            int base = o << 2;
            long bits = 0L;
            for (int p = 0; p < 4; p++) {
                long w = raw[base + p];
                int cells;
                if (w == 0L) {
                    cells = zeroWordBits;
                } else {
                    cells = lut256[(int) w & 0xFF]
                        | (lut256[(int) (w >>> 8) & 0xFF] << 2)
                        | (lut256[(int) (w >>> 16) & 0xFF] << 4)
                        | (lut256[(int) (w >>> 24) & 0xFF] << 6)
                        | (lut256[(int) (w >>> 32) & 0xFF] << 8)
                        | (lut256[(int) (w >>> 40) & 0xFF] << 10)
                        | (lut256[(int) (w >>> 48) & 0xFF] << 12)
                        | (lut256[(int) (w >>> 56) & 0xFF] << 14);
                    invalid |= cells;
                }
                bits |= ((long) cells) << (p << 4);
            }
            opaqueOut[o] = bits;
            solidCount += Long.bitCount(bits);
        }
        return invalid < 0 ? -1 : solidCount;
    }

    /**
     * Builds the 64-word {@code opaqueOut} bitset directly from a 5-bit, 4,096-entry
     * {@link SimpleBitStorage} backing array (342 {@code long}s: 12 lanes per word, 4 lanes in
     * word 341, 4 unused high padding bits per word). Skips all-zero words and trailing zero
     * lanes for both transparent and solid palette entry {@code 0}, using a 32-bit
     * {@code solidMask} with zero extra storage. Returns the opaque cell count, or {@code -1} if
     * any active lane is {@code >= paletteSize} so the caller falls through to the checked path.
     */
    static int packOpaqueBits5(long[] raw, boolean[] solidByPalette, int paletteSize, long[] opaqueOut) {
        int solidMask = 0;
        for (int p = 0; p < paletteSize; p++) {
            if (solidByPalette[p]) {
                solidMask |= 1 << p;
            }
        }
        boolean zeroSolid = (solidMask & 1) != 0;
        Arrays.fill(opaqueOut, zeroSolid ? -1L : 0L);
        int solidCount = zeroSolid ? 4096 : 0;
        for (int w = 0; w < 342; w++) {
            long word = raw[w] & (w == 341 ? 0xFFFFFL : 0x0FFF_FFFF_FFFF_FFFFL);
            if (word == 0L) {
                continue;
            }
            int base = w * 12;
            int end = w == 341 ? 4 : 12;
            for (int j = 0; j < end && word != 0L; j++, word >>>= 5) {
                int id = (int) word & 31;
                if (id >= paletteSize) {
                    return -1;
                }
                boolean isSolid = ((solidMask >>> id) & 1) != 0;
                if (isSolid != zeroSolid) {
                    int pos = base + j;
                    if (isSolid) {
                        opaqueOut[pos >>> 6] |= 1L << pos;
                        solidCount++;
                    } else {
                        opaqueOut[pos >>> 6] &= ~(1L << pos);
                        solidCount--;
                    }
                }
            }
        }
        return solidCount;
    }

    private static boolean isSolidFallback(Palette<BlockState> palette, int pid) {
        BlockState bs = palette.valueFor(pid);
        return bs != null && bs.isSolidRender();
    }

    /**
     * Pure flood-fill core matching {@code VisGraph.resolve()} bit-for-bit.
     * Mutates {@code opaqueBits} in place to mark visited cells.
     *
     * @param opaqueBits 64-long (4096-bit) occupancy bitset indexed by {@code (y << 8) | (z << 4) | x}
     * @param solidCount number of set bits in {@code opaqueBits}
     * @param queue scratch {@code int[4096]} BFS queue
     * @return 36-bit visibility matrix where bit {@code d1.ordinal() * 6 + d2.ordinal()} is set iff
     *         {@code d1} can see {@code d2}
     */
    public static long computeVisibilityBitsFromOpaque(long[] opaqueBits, int solidCount, int[] queue) {
        if (solidCount < 256) {
            return ALL_VIS_BITS;
        }
        if (solidCount >= 4096) {
            return 0L;
        }
        // Fast path when one Y boundary face is completely opaque (unreachable) and the opposite
        // Y boundary face is completely open (connecting that face and all 4 horizontal faces in
        // one plane), regardless of arbitrary uneven terrain or cavities in y = 1..14.
        long b0 = opaqueBits[0], b1 = opaqueBits[1], b2 = opaqueBits[2], b3 = opaqueBits[3];
        long t0 = opaqueBits[60], t1 = opaqueBits[61], t2 = opaqueBits[62], t3 = opaqueBits[63];
        if ((b0 & b1 & b2 & b3) == -1L && (t0 | t1 | t2 | t3) == 0L) {
            return FACE_MASK_TO_VIS_BITS[0x3F ^ (1 << DIR_DOWN)];
        }
        if ((t0 & t1 & t2 & t3) == -1L && (b0 | b1 | b2 | b3) == 0L) {
            return FACE_MASK_TO_VIS_BITS[0x3F ^ (1 << DIR_UP)];
        }
        if ((solidCount & 255) == 0) {
            // Fast path for sections made strictly of all-opaque and all-empty horizontal Y layers
            // (flat floors, roofs, platforms, superflat boundaries). Each Y layer is 4 longs.
            int solidLayers = 0;
            boolean uniform = true;
            for (int y = 0; y < 16; y++) {
                int b = y << 2;
                long w0 = opaqueBits[b];
                long w1 = opaqueBits[b + 1];
                long w2 = opaqueBits[b + 2];
                long w3 = opaqueBits[b + 3];
                if ((w0 | w1 | w2 | w3) == 0L) {
                    continue;
                }
                if ((w0 & w1 & w2 & w3) == -1L) {
                    solidLayers |= (1 << y);
                } else {
                    uniform = false;
                    break;
                }
            }
            if (uniform) {
                int horiz = (1 << DIR_NORTH) | (1 << DIR_SOUTH) | (1 << DIR_WEST) | (1 << DIR_EAST);
                long vis = FACE_MASK_TO_VIS_BITS[horiz];
                if ((solidLayers & 1) == 0) {
                    vis |= FACE_MASK_TO_VIS_BITS[horiz | (1 << DIR_DOWN)];
                }
                if ((solidLayers & (1 << 15)) == 0) {
                    vis |= FACE_MASK_TO_VIS_BITS[horiz | (1 << DIR_UP)];
                }
                return vis;
            }
        }
        return hasContiguousAirRuns(opaqueBits)
            ? floodRowSpans(opaqueBits, queue)
            : floodCellBfs(opaqueBits, queue);
    }

    /**
     * Samples 8 words spread across Y layers and all four Z quarters (32 X-rows total) to decide
     * whether contiguous horizontal air runs average more than 2 cells. Selection-only heuristic:
     * {@link #floodRowSpans} and {@link #floodCellBfs} return identical 36-bit visibility matrices.
     */
    static boolean hasContiguousAirRuns(long[] opaqueBits) {
        int airBits = 0;
        int runStarts = 0;
        for (int i = 0; i < 8; i++) {
            long air = ~opaqueBits[(i << 3) | (i & 3)];
            airBits += Long.bitCount(air);
            long prevAir = (air << 1) & 0xFFFE_FFFE_FFFE_FFFEL;
            runStarts += Long.bitCount(air & ~prevAir);
        }
        return airBits > (runStarts << 1);
    }

    /**
     * Expands every open cell in {@code seedMask} within the 16-bit X-row {@code yz} to its
     * maximal contiguous unvisited air run, marks the union visited in {@code opaqueBits}, and
     * appends one packed {@code (yz << 16) | reached} entry to {@code queue}.
     */
    private static int enqueueAirSpans(long[] opaqueBits, int[] queue, int tail, int yz, int seedMask) {
        int wordIdx = yz >>> 2;
        int shift = (yz & 3) << 4;
        long word = opaqueBits[wordIdx];
        int rowOpaque = (int) (word >>> shift) & 0xFFFF;
        int rowAir = rowOpaque ^ 0xFFFF;
        int hit = seedMask & rowAir;
        if (hit == 0) {
            return tail;
        }
        int reached;
        if (rowOpaque == 0) {
            reached = 0xFFFF;
        } else {
            // Carry-propagate toward +X inside each maximal 1-run of rowAir (carries stop at 0 bits),
            // then propagate toward -X with a 4-step parallel prefix when any left neighbor is open.
            reached = hit | (((rowAir + hit) ^ rowAir) & rowAir);
            if ((rowAir & (reached >>> 1) & ~reached) != 0) {
                int p = rowAir;
                reached |= p & (reached >>> 1);
                p &= p >>> 1;
                reached |= p & (reached >>> 2);
                p &= p >>> 2;
                reached |= p & (reached >>> 4);
                p &= p >>> 4;
                reached |= p & (reached >>> 8);
            }
        }
        opaqueBits[wordIdx] = word | ((long) reached << shift);
        queue[tail] = (yz << 16) | reached;
        return tail + 1;
    }

    /**
     * Row-span BFS over the 256 16-bit X-rows ({@code yz = (y << 4) | z}). Seeds one unvisited
     * boundary cell per connected component and propagates the union of reached X-runs per row,
     * bounding {@code queue} usage to at most 2048 entries (inside the caller's {@code int[4096]}).
     */
    static long floodRowSpans(long[] opaqueBits, int[] queue) {
        long visBits = 0L;
        for (int yz = 0; yz < 256; yz++) {
            int wordIdx = yz >>> 2;
            long word = opaqueBits[wordIdx];
            if (word == -1L) {
                yz |= 3;
                continue;
            }
            int z = yz & 15;
            int edgeMask = (yz < 16 || yz >= 240 || z == 0 || z == 15) ? 0xFFFF : 0x8001;
            int shift = (yz & 3) << 4;
            for (;;) {
                int openEdge = edgeMask & ~((int) (opaqueBits[wordIdx] >>> shift));
                if (openEdge == 0) {
                    break;
                }
                int tail = enqueueAirSpans(opaqueBits, queue, 0, yz, openEdge & -openEdge);
                int faceMask = 0;
                for (int head = 0; head < tail; head++) {
                    int entry = queue[head];
                    int curYz = entry >>> 16;
                    int span = entry & 0xFFFF;
                    if ((span & 1) != 0) {
                        faceMask |= 1 << DIR_WEST;
                    }
                    if ((span & 0x8000) != 0) {
                        faceMask |= 1 << DIR_EAST;
                    }
                    int curZ = curYz & 15;
                    if (curZ == 0) {
                        faceMask |= 1 << DIR_NORTH;
                    } else {
                        tail = enqueueAirSpans(opaqueBits, queue, tail, curYz - 1, span);
                    }
                    if (curZ == 15) {
                        faceMask |= 1 << DIR_SOUTH;
                    } else {
                        tail = enqueueAirSpans(opaqueBits, queue, tail, curYz + 1, span);
                    }
                    if (curYz < 16) {
                        faceMask |= 1 << DIR_DOWN;
                    } else {
                        tail = enqueueAirSpans(opaqueBits, queue, tail, curYz - 16, span);
                    }
                    if (curYz >= 240) {
                        faceMask |= 1 << DIR_UP;
                    } else {
                        tail = enqueueAirSpans(opaqueBits, queue, tail, curYz + 16, span);
                    }
                    if (faceMask == 0x3F) {
                        return ALL_VIS_BITS;
                    }
                }
                visBits |= FACE_MASK_TO_VIS_BITS[faceMask];
                if (visBits == ALL_VIS_BITS) {
                    return ALL_VIS_BITS;
                }
            }
        }
        return visBits;
    }

    /** Per-cell BFS fallback used when horizontal air is fragmented (for example checkerboards). */
    static long floodCellBfs(long[] opaqueBits, int[] queue) {
        long visBits = 0L;
        int[] edges = EDGE_INDICES;
        for (int e = 0; e < edges.length; e++) {
            int start = edges[e];
            int wordIdx = start >>> 6;
            long bit = 1L << start;
            if ((opaqueBits[wordIdx] & bit) != 0L) {
                continue;
            }
            opaqueBits[wordIdx] |= bit;
            int head = 0;
            int tail = 0;
            queue[tail++] = start;
            int faceMask = 0;
            while (head < tail) {
                int cur = queue[head++];
                int x = cur & 15;
                int z = (cur >>> 4) & 15;
                int y = cur >>> 8;
                int curW = cur >>> 6;
                long curBit = 1L << cur;

                long w = opaqueBits[curW];
                if (x == 0) {
                    faceMask |= 1 << DIR_WEST;
                } else {
                    long nb = curBit >>> 1;
                    if ((w & nb) == 0L) {
                        w |= nb;
                        queue[tail++] = cur - 1;
                    }
                }
                if (x == 15) {
                    faceMask |= 1 << DIR_EAST;
                } else {
                    long nb = curBit << 1;
                    if ((w & nb) == 0L) {
                        w |= nb;
                        queue[tail++] = cur + 1;
                    }
                }
                opaqueBits[curW] = w;

                if (z == 0) {
                    faceMask |= 1 << DIR_NORTH;
                } else {
                    int n = cur - 16;
                    int nw = n >>> 6;
                    long nb = 1L << n;
                    if ((opaqueBits[nw] & nb) == 0L) {
                        opaqueBits[nw] |= nb;
                        queue[tail++] = n;
                    }
                }
                if (z == 15) {
                    faceMask |= 1 << DIR_SOUTH;
                } else {
                    int n = cur + 16;
                    int nw = n >>> 6;
                    long nb = 1L << n;
                    if ((opaqueBits[nw] & nb) == 0L) {
                        opaqueBits[nw] |= nb;
                        queue[tail++] = n;
                    }
                }
                if (y == 0) {
                    faceMask |= 1 << DIR_DOWN;
                } else {
                    int nw = curW - 4;
                    if ((opaqueBits[nw] & curBit) == 0L) {
                        opaqueBits[nw] |= curBit;
                        queue[tail++] = cur - 256;
                    }
                }
                if (y == 15) {
                    faceMask |= 1 << DIR_UP;
                } else {
                    int nw = curW + 4;
                    if ((opaqueBits[nw] & curBit) == 0L) {
                        opaqueBits[nw] |= curBit;
                        queue[tail++] = cur + 256;
                    }
                }
                if (faceMask == 0x3F) {
                    return ALL_VIS_BITS;
                }
            }
            visBits |= FACE_MASK_TO_VIS_BITS[faceMask];
            if (visBits == ALL_VIS_BITS) {
                return ALL_VIS_BITS;
            }
        }
        return visBits;
    }

    // -------------------------------------------------------------------------
    // 3. Frustum / look-direction weighted SectionTaskDynamicQueue.poll()
    // -------------------------------------------------------------------------

    private static final int REPOSITION_COORD_LIMIT = 1_000_000_000;

    /**
     * Returns the camera-position quantization step (in blocks) for
     * {@code SectionOcclusionGraph.invalidateIfNeeded} (#4204).
     *
     * <p>Vanilla quantizes by {@code 8.0} blocks (half a section), which triggers back-to-back
     * full-graph rebuilds and {@code emptySections}/{@code loadedChunks} clones during flight even
     * though the BFS origin is 16-block section-aligned (only the coarse {@code > 60}-block
     * advanced-culling raymarch reads sub-section {@code Vec3}). Above render distance {@code 32}
     * with Vessel terrain rebuild enabled, steps by {@code 16.0} blocks (one section); bare Marrow
     * and {@code viewDistance <= 32} stay at exact vanilla {@code 8.0}.
     */
    public static double occlusionInvalidateStep(net.minecraft.client.renderer.ViewArea viewArea) {
        if (viewArea == null) {
            return 8.0d;
        }
        return occlusionInvalidateStepForDistance(viewArea.getViewDistance());
    }

    static double occlusionInvalidateStepForDistance(int viewDistance) {
        if (!RenderpearlTerrainAccel.terrainRebuildEnabled
            || DISABLE_OCCLUSION_SECTION_STEP
            || viewDistance <= 32) {
            return 8.0d;
        }
        return 16.0d;
    }

    /**
     * Incremental {@code O((|dx| + |dz|) * sizeXZ * sizeY)} replacement for
     * {@code RotatingSectionStorage.repositionCenter(SectionPos)} (#4204).
     *
     * <p>Returns {@code -1} to run vanilla's full loop (bare Marrow, disabled, first call from the
     * {@code Integer.MIN_VALUE} sentinel, or a teleport with {@code |dx| >= sizeXZ} or
     * {@code |dz| >= sizeXZ}), {@code 0} when {@code next.equals(prev)}, or {@code 1} after
     * updating only the newly entered X/Z strips (and {@code 0} nodes on vertical-only moves).
     */
    public static int tryRepositionCenter(
        com.marrow.hostcore.Mc264TerrainHooks.RotatingStorageAccess acc,
        net.minecraft.core.SectionPos next,
        net.minecraft.core.SectionPos prev,
        int radius,
        int minY,
        int sizeY,
        int sizeXZ
    ) {
        if (!RenderpearlTerrainAccel.terrainRebuildEnabled
            || DISABLE_ROTATING_REPOSITION
            || acc == null || next == null || prev == null) {
            return -1;
        }
        if (next.equals(prev)) {
            return 0;
        }
        int oldX = prev.x();
        int oldZ = prev.z();
        int newX = next.x();
        int newZ = next.z();
        if (oldX == Integer.MIN_VALUE || oldZ == Integer.MIN_VALUE
            || radius < 0 || sizeY < 0 || sizeXZ <= 0 || sizeXZ != radius * 2 + 1
            || Math.abs((long) oldX) > REPOSITION_COORD_LIMIT
            || Math.abs((long) oldZ) > REPOSITION_COORD_LIMIT
            || Math.abs((long) newX) > REPOSITION_COORD_LIMIT
            || Math.abs((long) newZ) > REPOSITION_COORD_LIMIT) {
            return -1;
        }
        if (newX == oldX && newZ == oldZ) {
            // Vertical-only section move: no (sx, sz) column changes.
            acc.marrow$setCenterSectionPos(next);
            return 1;
        }
        long dx = (long) newX - (long) oldX;
        long dz = (long) newZ - (long) oldZ;
        if (Math.abs(dx) >= sizeXZ || Math.abs(dz) >= sizeXZ) {
            return -1;
        }
        int oldMinX = oldX - radius;
        int oldMaxX = oldX + radius;
        int newMinX = newX - radius;
        int newMaxX = newX + radius;
        int oldMinZ = oldZ - radius;
        int oldMaxZ = oldZ + radius;
        int newMinZ = newZ - radius;
        int newMaxZ = newZ + radius;

        if (dx > 0L) {
            for (int sx = oldMaxX + 1; sx <= newMaxX; sx++) {
                int ix = Math.floorMod(sx, sizeXZ);
                for (int sz = newMinZ; sz <= newMaxZ; sz++) {
                    repositionColumn(acc, ix, Math.floorMod(sz, sizeXZ), sx, sz, minY, sizeY, sizeXZ);
                }
            }
        } else if (dx < 0L) {
            for (int sx = newMinX; sx < oldMinX; sx++) {
                int ix = Math.floorMod(sx, sizeXZ);
                for (int sz = newMinZ; sz <= newMaxZ; sz++) {
                    repositionColumn(acc, ix, Math.floorMod(sz, sizeXZ), sx, sz, minY, sizeY, sizeXZ);
                }
            }
        }

        if (dz != 0L) {
            int keepMinX = Math.max(oldMinX, newMinX);
            int keepMaxX = Math.min(oldMaxX, newMaxX);
            int zLo = dz > 0L ? oldMaxZ + 1 : newMinZ;
            int zHi = dz > 0L ? newMaxZ : oldMinZ - 1;
            for (int sz = zLo; sz <= zHi; sz++) {
                int iz = Math.floorMod(sz, sizeXZ);
                for (int sx = keepMinX; sx <= keepMaxX; sx++) {
                    repositionColumn(acc, Math.floorMod(sx, sizeXZ), iz, sx, sz, minY, sizeY, sizeXZ);
                }
            }
        }

        acc.marrow$setCenterSectionPos(next);
        return 1;
    }

    private static void repositionColumn(
        com.marrow.hostcore.Mc264TerrainHooks.RotatingStorageAccess acc,
        int ix, int iz, int sx, int sz, int minY, int sizeY, int sizeXZ
    ) {
        // Matches RotatingSectionStorage.getSectionIndex(ix, iy, iz) == (iz * sizeY + iy) * sizeXZ + ix.
        int idx = iz * sizeY * sizeXZ + ix;
        for (int iy = 0; iy < sizeY; iy++) {
            net.minecraft.client.RotatingSectionStorage.Value v =
                (net.minecraft.client.RotatingSectionStorage.Value) acc.marrow$getValueAt(idx);
            long target = net.minecraft.core.SectionPos.asLong(sx, minY + iy, sz);
            if (v.getSectionNode() != target) {
                v.setSectionNode(target);
            }
            idx += sizeXZ;
        }
    }

    /**
     * Hook at the head of {@code LevelRenderer.repositionCamera(CameraRenderState)}.
     * Publishes the camera's forward look direction and 4 clip-space side frustum planes
     * (backend-agnostic for both {@code [0, 1]} and {@code [-1, 1]} depth) for worker
     * prioritization in {@code SectionTaskDynamicQueue.poll}.
     */
    public static void updateCameraPriorityState(CameraRenderState cam) {
        if (!RenderpearlTerrainAccel.terrainRebuildEnabled
            || (DISABLE_TASK_QUEUE_PRIORITY && DISABLE_OCC_UNCOMPILED_VIS)
            || cam == null) {
            return;
        }
        Matrix4f view = cam.viewRotationMatrix;
        Matrix4f proj = cam.projectionMatrix;
        Vec3 pos = cam.pos;
        if (view == null || proj == null || pos == null) {
            return;
        }
        if (!Double.isFinite(pos.x) || !Double.isFinite(pos.y) || !Double.isFinite(pos.z)) {
            return;
        }
        float lx = -view.m02();
        float ly = -view.m12();
        float lz = -view.m22();
        float lenSq = lx * lx + ly * ly + lz * lz;
        if (!(lenSq >= 1.0e-8f) || !Float.isFinite(lenSq)) {
            return;
        }
        float invLen = (float) (1.0 / Math.sqrt(lenSq));
        lx *= invLen;
        ly *= invLen;
        lz *= invLen;

        float ux = view.m01();
        float uy = view.m11();
        float uz = view.m21();
        float pm00 = proj.m00();
        float pm11 = proj.m11();
        if (!Float.isFinite(ux) || !Float.isFinite(uy) || !Float.isFinite(uz)
            || !Float.isFinite(pm00) || !Float.isFinite(pm11)) {
            return;
        }

        PriorityView prev = cameraPriorityView;
        if (prev != null
            && prev.camX == pos.x && prev.camY == pos.y && prev.camZ == pos.z
            && prev.lookX == lx && prev.lookY == ly && prev.lookZ == lz
            && prev.upX == ux && prev.upY == uy && prev.upZ == uz
            && prev.projM00 == pm00 && prev.projM11 == pm11) {
            return;
        }
        SCRATCH_MVP.set(proj).mul(view);
        float[] planes = new float[16];
        extractSideFrustumPlanes(SCRATCH_MVP, planes);
        cameraPriorityView = new PriorityView(
            pos.x, pos.y, pos.z, lx, ly, lz, ux, uy, uz, pm00, pm11, planes
        );
    }

    /**
     * Extracts the 4 normalized inward-facing side frustum planes (left, right, bottom, top)
     * from column-major {@code mvp}. Independent of depth range ({@code [0, 1]} or {@code [-1, 1]}).
     */
    public static void extractSideFrustumPlanes(Matrix4fc m, float[] out16) {
        setNormalizedPlane(out16, 0, m.m03() + m.m00(), m.m13() + m.m10(), m.m23() + m.m20(), m.m33() + m.m30());
        setNormalizedPlane(out16, 4, m.m03() - m.m00(), m.m13() - m.m10(), m.m23() - m.m20(), m.m33() - m.m30());
        setNormalizedPlane(out16, 8, m.m03() + m.m01(), m.m13() + m.m11(), m.m23() + m.m21(), m.m33() + m.m31());
        setNormalizedPlane(out16, 12, m.m03() - m.m01(), m.m13() - m.m11(), m.m23() - m.m21(), m.m33() - m.m31());
    }

    private static void setNormalizedPlane(float[] out, int off, float a, float b, float c, float d) {
        float len = (float) Math.sqrt(a * a + b * b + c * c);
        if (len > 1.0e-7f && Float.isFinite(len) && Float.isFinite(d)) {
            float inv = 1.0f / len;
            out[off] = a * inv;
            out[off + 1] = b * inv;
            out[off + 2] = c * inv;
            out[off + 3] = d * inv;
        } else {
            out[off] = 0.0f;
            out[off + 1] = 0.0f;
            out[off + 2] = 0.0f;
            out[off + 3] = 1.0f;
        }
    }

    /** Returns {@code true} when prioritized {@code SectionTaskDynamicQueue.poll} should run. */
    public static boolean isTaskQueuePriorityActive() {
        return RenderpearlTerrainAccel.terrainRebuildEnabled && !DISABLE_TASK_QUEUE_PRIORITY;
    }

    /**
     * Hook replacing {@code SectionTaskDynamicQueue.poll(Vec3)} when {@link #isTaskQueuePriorityActive()}
     * is {@code true}. Must be invoked while holding the queue's monitor (the method itself is
     * {@code synchronized}). Uses O(1) swap-remove for cancelled and polled tasks and weights
     * distance by frustum visibility and forward look cone while preserving vanilla's
     * {@code recompileQuota} fairness semantics.
     */
    public static SectionRenderDispatcher.RenderSection.SectionTask pollPrioritized(
        TaskQueueAccess queueAccess,
        List<SectionRenderDispatcher.RenderSection.SectionTask> tasks,
        Vec3 cameraPos
    ) {
        return pollPrioritizedWithView(queueAccess, tasks, cameraPos, cameraPriorityView);
    }

    /** Maximum pending section tasks indexed by {@link #Q_CACHE} before falling back to a direct scan. */
    static final int MAX_CACHED_QUEUE_TASKS = 4096;
    private static final QueueScoreCache Q_CACHE = new QueueScoreCache();

    private static final class QueueScoreCache {
        List<?> list;
        PriorityView view;
        long camXBits;
        long camYBits;
        long camZBits;
        int epoch;
        int trackedSize;
        Object firstTask;
        Object lastTask;

        int slotCount;
        /** Intrusive free-slot list head threaded through {@link #slotListIdx} for freed slots. */
        int freeHead = -1;
        int freeCount;
        /** Monotonic insertion sequence preserving FIFO tie-breaking across reused slots. */
        long nextSeq;
        SectionRenderDispatcher.RenderSection.SectionTask[] slotTask =
            new SectionRenderDispatcher.RenderSection.SectionTask[0];
        double[] slotScore = new double[0];
        long[] slotSeq = new long[0];
        byte[] slotInFrustum = new byte[0];
        int[] slotListIdx = new int[0];
        int[] listToSlot = new int[0];
        int[] initHeap = new int[0];
        int initSize;
        int[] recHeap = new int[0];
        int recSize;
        boolean heapified;
        int pollsOnView;

        void clearSlots() {
            if (slotCount > 0) {
                Arrays.fill(slotTask, 0, slotCount, null);
            }
            firstTask = null;
            lastTask = null;
            trackedSize = 0;
            slotCount = 0;
            freeHead = -1;
            freeCount = 0;
            nextSeq = 0L;
            initSize = 0;
            recSize = 0;
            heapified = false;
        }

        void reset() {
            clearSlots();
            list = null;
            view = null;
            pollsOnView = 0;
        }

        private void ensureSlotCap(int need) {
            if (need <= slotTask.length) {
                return;
            }
            int cap = Math.max(32, slotTask.length << 1);
            while (cap < need) {
                cap <<= 1;
            }
            cap = Math.min(cap, MAX_CACHED_QUEUE_TASKS);
            slotTask = Arrays.copyOf(slotTask, cap);
            slotScore = Arrays.copyOf(slotScore, cap);
            slotSeq = Arrays.copyOf(slotSeq, cap);
            slotInFrustum = Arrays.copyOf(slotInFrustum, cap);
            slotListIdx = Arrays.copyOf(slotListIdx, cap);
            listToSlot = Arrays.copyOf(listToSlot, cap);
            initHeap = Arrays.copyOf(initHeap, cap);
            recHeap = Arrays.copyOf(recHeap, cap);
        }

        private boolean less(int slotA, int slotB) {
            double sa = slotScore[slotA];
            double sb = slotScore[slotB];
            if (sa != sb) {
                return sa < sb;
            }
            return slotSeq[slotA] < slotSeq[slotB];
        }

        private void pushHeap(boolean recompile, int slot) {
            int[] heap = recompile ? recHeap : initHeap;
            int k = recompile ? recSize++ : initSize++;
            while (k > 0) {
                int p = (k - 1) >>> 1;
                int ps = heap[p];
                if (!less(slot, ps)) {
                    break;
                }
                heap[k] = ps;
                k = p;
            }
            heap[k] = slot;
        }

        private void siftDown(int[] heap, int n, int k, int x) {
            int half = n >>> 1;
            while (k < half) {
                int c = (k << 1) + 1;
                int cs = heap[c];
                int r = c + 1;
                if (r < n && less(heap[r], cs)) {
                    c = r;
                    cs = heap[r];
                }
                if (!less(cs, x)) {
                    break;
                }
                heap[k] = cs;
                k = c;
            }
            heap[k] = x;
        }

        private void heapify(int[] heap, int n) {
            for (int k = (n >>> 1) - 1; k >= 0; k--) {
                siftDown(heap, n, k, heap[k]);
            }
        }

        private int popHeap(boolean recompile) {
            int[] heap = recompile ? recHeap : initHeap;
            int n = recompile ? --recSize : --initSize;
            int top = heap[0];
            if (n > 0) {
                siftDown(heap, n, 0, heap[n]);
            }
            return top;
        }

        private void addRange(
            List<SectionRenderDispatcher.RenderSection.SectionTask> tasks,
            int from,
            int to,
            double camX,
            double camY,
            double camZ,
            PriorityView v,
            boolean pushToHeap
        ) {
            int extra = Math.max(0, (to - from) - freeCount);
            ensureSlotCap(Math.max(to, slotCount + extra));
            Object[] raw = tasks instanceof ObjectArrayList<?> oal ? oal.elements() : null;
            for (int i = from; i < to; i++) {
                SectionRenderDispatcher.RenderSection.SectionTask task = raw != null
                    ? (SectionRenderDispatcher.RenderSection.SectionTask) raw[i]
                    : tasks.get(i);
                int slot;
                if (freeHead >= 0) {
                    slot = freeHead;
                    freeHead = slotListIdx[slot];
                    freeCount--;
                } else {
                    slot = slotCount++;
                }
                slotTask[slot] = task;
                slotSeq[slot] = nextSeq++;
                slotListIdx[slot] = i;
                listToSlot[i] = slot;
                boolean rec = task.isRecompile();
                if (task instanceof TaskStateAccess tsa && tsa.marrow$isCancelled()) {
                    slotScore[slot] = Double.NEGATIVE_INFINITY;
                    slotInFrustum[slot] = 0;
                } else {
                    BlockPos origin = task.getRenderOrigin();
                    int ox = origin.getX();
                    int oy = origin.getY();
                    int oz = origin.getZ();
                    boolean inFrustum = v == null || isSectionInSideFrustum(ox, oy, oz, v, FRUSTUM_BOX_MARGIN);
                    slotScore[slot] = scoreSection(ox, oy, oz, camX, camY, camZ, v, inFrustum);
                    slotInFrustum[slot] = inFrustum ? (byte) 1 : (byte) 0;
                }
                if (pushToHeap) {
                    pushHeap(rec, slot);
                } else if (rec) {
                    recHeap[recSize++] = slot;
                } else {
                    initHeap[initSize++] = slot;
                }
            }
            trackedSize = to;
        }

        /**
         * Scores all live tasks into flat arrays and selects the winning task in one linear pass
         * with zero heap comparisons. Defers Floyd {@code O(n)} bottom-up {@link #heapify} until a
         * second poll arrives for the same camera and view.
         */
        private SectionRenderDispatcher.RenderSection.SectionTask rebuildFlatAndPoll(
            TaskQueueAccess queueAccess,
            List<SectionRenderDispatcher.RenderSection.SectionTask> tasks,
            int size,
            double camX,
            double camY,
            double camZ,
            PriorityView v,
            int ep,
            int newPollsOnView
        ) {
            clearSlots();
            list = tasks;
            view = v;
            camXBits = Double.doubleToRawLongBits(camX);
            camYBits = Double.doubleToRawLongBits(camY);
            camZBits = Double.doubleToRawLongBits(camZ);
            epoch = ep;
            pollsOnView = newPollsOnView;
            ensureSlotCap(size);

            int cancelled = 0;
            int bestInitPos = -1;
            double bestInitScore = Double.POSITIVE_INFINITY;
            int bestRecPos = -1;
            double bestRecScore = Double.POSITIVE_INFINITY;
            int i = 0;
            while (i < size) {
                SectionRenderDispatcher.RenderSection.SectionTask task = tasks.get(i);
                if (task instanceof TaskStateAccess tsa && tsa.marrow$isCancelled()) {
                    int last = --size;
                    if (i != last) {
                        tasks.set(i, tasks.get(last));
                    }
                    tasks.remove(last);
                    cancelled++;
                    continue;
                }
                BlockPos origin = task.getRenderOrigin();
                int ox = origin.getX();
                int oy = origin.getY();
                int oz = origin.getZ();
                boolean inFrustum = v == null || isSectionInSideFrustum(ox, oy, oz, v, FRUSTUM_BOX_MARGIN);
                double sc = scoreSection(ox, oy, oz, camX, camY, camZ, v, inFrustum);
                slotTask[i] = task;
                slotSeq[i] = i;
                slotListIdx[i] = i;
                listToSlot[i] = i;
                slotScore[i] = sc;
                slotInFrustum[i] = inFrustum ? (byte) 1 : (byte) 0;
                if (task.isRecompile()) {
                    int pos = recSize++;
                    recHeap[pos] = i;
                    if (bestRecPos < 0 || sc < bestRecScore) {
                        bestRecPos = pos;
                        bestRecScore = sc;
                    }
                } else {
                    int pos = initSize++;
                    initHeap[pos] = i;
                    if (bestInitPos < 0 || sc < bestInitScore) {
                        bestInitPos = pos;
                        bestInitScore = sc;
                    }
                }
                i++;
            }
            slotCount = size;
            nextSeq = size;
            trackedSize = size;
            if (cancelled > 0) {
                STAT_Q_CANCELLED_DROPPED.addAndGet(cancelled);
            }

            boolean hasRec = bestRecPos >= 0;
            boolean hasInit = bestInitPos >= 0;
            int quota = queueAccess.marrow$getRecompileQuota();
            boolean pickRec = hasRec && (!hasInit || (quota > 0 && bestRecScore < bestInitScore));
            int chosenSlot;
            if (pickRec) {
                queueAccess.marrow$setRecompileQuota(quota - 1);
                chosenSlot = recHeap[bestRecPos];
                recHeap[bestRecPos] = recHeap[--recSize];
            } else {
                queueAccess.marrow$setRecompileQuota(MAX_RECOMPILE_QUOTA);
                if (!hasInit) {
                    reset();
                    return null;
                }
                chosenSlot = initHeap[bestInitPos];
                initHeap[bestInitPos] = initHeap[--initSize];
            }
            boolean inFrustum = slotInFrustum[chosenSlot] != 0;
            SectionRenderDispatcher.RenderSection.SectionTask chosen = removeSlot(tasks, chosenSlot);
            refreshSentinels(tasks);
            if (inFrustum) {
                STAT_Q_IN_FRUSTUM.incrementAndGet();
            } else {
                STAT_Q_OUT_FRUSTUM.incrementAndGet();
            }
            return chosen;
        }

        private void refreshSentinels(List<SectionRenderDispatcher.RenderSection.SectionTask> tasks) {
            if (trackedSize <= 0) {
                reset();
            } else {
                firstTask = tasks.get(0);
                lastTask = tasks.get(trackedSize - 1);
            }
        }

        private SectionRenderDispatcher.RenderSection.SectionTask removeSlot(
            List<SectionRenderDispatcher.RenderSection.SectionTask> tasks,
            int slot
        ) {
            int idx = slotListIdx[slot];
            int last = trackedSize - 1;
            SectionRenderDispatcher.RenderSection.SectionTask chosen = slotTask[slot];
            slotTask[slot] = null;
            if (idx != last) {
                SectionRenderDispatcher.RenderSection.SectionTask moved = tasks.get(last);
                tasks.set(idx, moved);
                int movedSlot = listToSlot[last];
                listToSlot[idx] = movedSlot;
                slotListIdx[movedSlot] = idx;
            }
            slotListIdx[slot] = freeHead;
            freeHead = slot;
            freeCount++;
            tasks.remove(last);
            trackedSize = last;
            return chosen;
        }

        /**
         * Returns the top live slot, {@code -1} when the heap is empty, or {@code -2} if an
         * unexpected external in-place mutation of {@code tasks} was detected.
         */
        private int peekLive(
            List<SectionRenderDispatcher.RenderSection.SectionTask> tasks,
            boolean recompile,
            int[] cancelledOut
        ) {
            int[] heap = recompile ? recHeap : initHeap;
            while ((recompile ? recSize : initSize) > 0) {
                int slot = heap[0];
                int idx = slotListIdx[slot];
                SectionRenderDispatcher.RenderSection.SectionTask task = slotTask[slot];
                if (idx < 0 || idx >= trackedSize || tasks.get(idx) != task) {
                    return -2;
                }
                if (task instanceof TaskStateAccess tsa && tsa.marrow$isCancelled()) {
                    popHeap(recompile);
                    removeSlot(tasks, slot);
                    cancelledOut[0]++;
                    continue;
                }
                return slot;
            }
            return -1;
        }

        private static boolean sameView(PriorityView a, PriorityView b) {
            if (a == b) {
                return true;
            }
            if (a == null || b == null) {
                return false;
            }
            return Double.doubleToRawLongBits(a.camX) == Double.doubleToRawLongBits(b.camX)
                && Double.doubleToRawLongBits(a.camY) == Double.doubleToRawLongBits(b.camY)
                && Double.doubleToRawLongBits(a.camZ) == Double.doubleToRawLongBits(b.camZ)
                && Float.floatToRawIntBits(a.lookX) == Float.floatToRawIntBits(b.lookX)
                && Float.floatToRawIntBits(a.lookY) == Float.floatToRawIntBits(b.lookY)
                && Float.floatToRawIntBits(a.lookZ) == Float.floatToRawIntBits(b.lookZ)
                && Arrays.equals(a.sidePlanes16, b.sidePlanes16);
        }

        final int[] cancelledScratch = new int[1];

        SectionRenderDispatcher.RenderSection.SectionTask poll(
            TaskQueueAccess queueAccess,
            List<SectionRenderDispatcher.RenderSection.SectionTask> tasks,
            int size,
            double camX,
            double camY,
            double camZ,
            PriorityView v
        ) {
            int ep = levelEpoch;
            long cx = Double.doubleToRawLongBits(camX);
            long cy = Double.doubleToRawLongBits(camY);
            long cz = Double.doubleToRawLongBits(camZ);
            boolean sameListEpoch = list == tasks && epoch == ep;
            boolean sameKey = sameListEpoch
                && camXBits == cx && camYBits == cy && camZBits == cz
                && sameView(view, v);
            boolean hit = sameKey
                && trackedSize > 0 && size >= trackedSize
                && tasks.get(0) == firstTask && tasks.get(trackedSize - 1) == lastTask;
            if (!hit) {
                if (!sameKey && sameListEpoch && pollsOnView == 1) {
                    // Previous view served only one poll before the camera moved: skip cache-array
                    // writes and run the direct scan, remembering this view so a second poll on it
                    // populates the cache.
                    clearSlots();
                    view = v;
                    camXBits = cx;
                    camYBits = cy;
                    camZBits = cz;
                    pollsOnView = 1;
                    SectionRenderDispatcher.RenderSection.SectionTask chosen =
                        pollPrioritizedDirect(queueAccess, tasks, size, camX, camY, camZ, v);
                    if (tasks.isEmpty()) {
                        reset();
                    }
                    return chosen;
                }
                return rebuildFlatAndPoll(
                    queueAccess, tasks, size, camX, camY, camZ, v, ep, sameKey ? pollsOnView + 1 : 1);
            }
            if (size > trackedSize) {
                int added = size - trackedSize;
                if (slotCount - freeCount + added > MAX_CACHED_QUEUE_TASKS) {
                    return rebuildFlatAndPoll(
                        queueAccess, tasks, size, camX, camY, camZ, v, ep, pollsOnView + 1);
                }
                addRange(tasks, trackedSize, size, camX, camY, camZ, v, heapified);
            }
            if (!heapified) {
                heapify(initHeap, initSize);
                heapify(recHeap, recSize);
                heapified = true;
            }
            pollsOnView++;

            cancelledScratch[0] = 0;
            int initSlot = peekLive(tasks, false, cancelledScratch);
            int recSlot = initSlot == -2 ? -2 : peekLive(tasks, true, cancelledScratch);
            if (initSlot == -2 || recSlot == -2) {
                if (cancelledScratch[0] > 0) {
                    STAT_Q_CANCELLED_DROPPED.addAndGet(cancelledScratch[0]);
                }
                return rebuildFlatAndPoll(
                    queueAccess, tasks, tasks.size(), camX, camY, camZ, v, ep, pollsOnView);
            }
            if (cancelledScratch[0] > 0) {
                STAT_Q_CANCELLED_DROPPED.addAndGet(cancelledScratch[0]);
            }

            boolean hasRec = recSlot >= 0;
            boolean hasInit = initSlot >= 0;
            int quota = queueAccess.marrow$getRecompileQuota();
            int chosenSlot;
            boolean pickRec = hasRec && (!hasInit || (quota > 0 && slotScore[recSlot] < slotScore[initSlot]));
            if (pickRec) {
                queueAccess.marrow$setRecompileQuota(quota - 1);
                chosenSlot = popHeap(true);
            } else {
                queueAccess.marrow$setRecompileQuota(MAX_RECOMPILE_QUOTA);
                chosenSlot = hasInit ? popHeap(false) : -1;
            }
            if (chosenSlot < 0) {
                reset();
                return null;
            }
            boolean inFrustum = slotInFrustum[chosenSlot] != 0;
            SectionRenderDispatcher.RenderSection.SectionTask chosen = removeSlot(tasks, chosenSlot);
            refreshSentinels(tasks);
            if (inFrustum) {
                STAT_Q_IN_FRUSTUM.incrementAndGet();
            } else {
                STAT_Q_OUT_FRUSTUM.incrementAndGet();
            }
            return chosen;
        }
    }

    static boolean isQueueCacheHeapifiedForTest() {
        synchronized (Q_CACHE) {
            return Q_CACHE.heapified;
        }
    }

    static int queueCacheTrackedSizeForTest() {
        synchronized (Q_CACHE) {
            return Q_CACHE.trackedSize;
        }
    }

    static int queueCacheSlotCapacityForTest() {
        synchronized (Q_CACHE) {
            return Q_CACHE.slotTask.length;
        }
    }

    static SectionRenderDispatcher.RenderSection.SectionTask pollPrioritizedWithView(
        TaskQueueAccess queueAccess,
        List<SectionRenderDispatcher.RenderSection.SectionTask> tasks,
        Vec3 cameraPos,
        PriorityView view
    ) {
        STAT_Q_POLLS.incrementAndGet();
        int size = tasks.size();
        if (size == 0) {
            synchronized (Q_CACHE) {
                if (Q_CACHE.list == tasks) {
                    Q_CACHE.reset();
                }
            }
            queueAccess.marrow$setRecompileQuota(MAX_RECOMPILE_QUOTA);
            return null;
        }
        double camX = cameraPos.x;
        double camY = cameraPos.y;
        double camZ = cameraPos.z;
        if (size <= MAX_CACHED_QUEUE_TASKS) {
            synchronized (Q_CACHE) {
                return Q_CACHE.poll(queueAccess, tasks, size, camX, camY, camZ, view);
            }
        }
        return pollPrioritizedDirect(queueAccess, tasks, size, camX, camY, camZ, view);
    }

    private static SectionRenderDispatcher.RenderSection.SectionTask pollPrioritizedDirect(
        TaskQueueAccess queueAccess,
        List<SectionRenderDispatcher.RenderSection.SectionTask> tasks,
        int size,
        double camX,
        double camY,
        double camZ,
        PriorityView view
    ) {
        int bestInitialIdx = -1;
        int bestRecompileIdx = -1;
        double bestInitialScore = Double.MAX_VALUE;
        double bestRecompileScore = Double.MAX_VALUE;
        boolean bestInitialInFrustum = true;
        boolean bestRecompileInFrustum = true;
        int cancelledDropped = 0;

        Object[] raw = tasks instanceof ObjectArrayList<?> oal ? oal.elements() : null;
        int i = 0;
        while (i < size) {
            SectionRenderDispatcher.RenderSection.SectionTask task = raw != null
                ? (SectionRenderDispatcher.RenderSection.SectionTask) raw[i]
                : tasks.get(i);
            if (task instanceof TaskStateAccess tsa && tsa.marrow$isCancelled()) {
                int last = size - 1;
                if (i != last) {
                    tasks.set(i, raw != null
                        ? (SectionRenderDispatcher.RenderSection.SectionTask) raw[last]
                        : tasks.get(last));
                }
                tasks.remove(last);
                size = last;
                cancelledDropped++;
                continue;
            }
            BlockPos origin = task.getRenderOrigin();
            int ox = origin.getX();
            int oy = origin.getY();
            int oz = origin.getZ();
            boolean inFrustum = view == null || isSectionInSideFrustum(ox, oy, oz, view, FRUSTUM_BOX_MARGIN);
            double score = scoreSection(ox, oy, oz, camX, camY, camZ, view, inFrustum);
            if (task.isRecompile()) {
                if (bestRecompileIdx < 0 || score < bestRecompileScore) {
                    bestRecompileScore = score;
                    bestRecompileIdx = i;
                    bestRecompileInFrustum = inFrustum;
                }
            } else {
                if (bestInitialIdx < 0 || score < bestInitialScore) {
                    bestInitialScore = score;
                    bestInitialIdx = i;
                    bestInitialInFrustum = inFrustum;
                }
            }
            i++;
        }
        if (cancelledDropped > 0) {
            STAT_Q_CANCELLED_DROPPED.addAndGet(cancelledDropped);
        }

        boolean hasRecompile = bestRecompileIdx >= 0;
        boolean hasInitial = bestInitialIdx >= 0;
        int quota = queueAccess.marrow$getRecompileQuota();
        int chosenIdx;
        boolean chosenInFrustum;
        if (hasRecompile && (!hasInitial || (quota > 0 && bestRecompileScore < bestInitialScore))) {
            queueAccess.marrow$setRecompileQuota(quota - 1);
            chosenIdx = bestRecompileIdx;
            chosenInFrustum = bestRecompileInFrustum;
        } else {
            queueAccess.marrow$setRecompileQuota(MAX_RECOMPILE_QUOTA);
            chosenIdx = bestInitialIdx;
            chosenInFrustum = bestInitialInFrustum;
        }
        if (chosenIdx < 0) {
            return null;
        }
        if (chosenInFrustum) {
            STAT_Q_IN_FRUSTUM.incrementAndGet();
        } else {
            STAT_Q_OUT_FRUSTUM.incrementAndGet();
        }
        return swapRemove(tasks, chosenIdx);
    }

    /**
     * Computes a priority score (lower = higher priority) for the 16x16x16 section at block origin
     * {@code (ox, oy, oz)} relative to camera {@code (camX, camY, camZ)} and {@code view}.
     */
    public static double scoreSection(
        int ox, int oy, int oz,
        double camX, double camY, double camZ,
        PriorityView view
    ) {
        boolean inFrustum = view == null || isSectionInSideFrustum(ox, oy, oz, view, FRUSTUM_BOX_MARGIN);
        return scoreSection(ox, oy, oz, camX, camY, camZ, view, inFrustum);
    }

    private static double scoreSection(
        int ox, int oy, int oz,
        double camX, double camY, double camZ,
        PriorityView view,
        boolean inFrustum
    ) {
        double dx = (ox + 8.0) - camX;
        double dy = (oy + 8.0) - camY;
        double dz = (oz + 8.0) - camZ;
        double distSqr = dx * dx + dy * dy + dz * dz;
        if (view == null || distSqr <= NEARBY_RADIUS_SQR) {
            return distSqr;
        }
        if (!inFrustum) {
            return distSqr * OUT_OF_FRUSTUM_WEIGHT;
        }
        double dot = dx * view.lookX + dy * view.lookY + dz * view.lookZ;
        if (dot <= 0.0) {
            return distSqr * BEHIND_PLANE_WEIGHT;
        }
        double cos2 = (dot * dot) / distSqr;
        if (cos2 > 1.0) {
            cos2 = 1.0;
        }
        return distSqr * (2.0 - cos2);
    }

    static boolean isSectionInSideFrustum(int ox, int oy, int oz, PriorityView view) {
        return isSectionInSideFrustum(ox, oy, oz, view, FRUSTUM_BOX_MARGIN);
    }

    static boolean isSectionInSideFrustum(int ox, int oy, int oz, PriorityView view, float margin) {
        float minX = (float) (ox - view.camX) - margin;
        float minY = (float) (oy - view.camY) - margin;
        float minZ = (float) (oz - view.camZ) - margin;
        float maxX = minX + (16.0f + 2.0f * margin);
        float maxY = minY + (16.0f + 2.0f * margin);
        float maxZ = minZ + (16.0f + 2.0f * margin);
        float[] p = view.sidePlanes16;
        for (int off = 0; off < 16; off += 4) {
            float a = p[off];
            float b = p[off + 1];
            float c = p[off + 2];
            float d = p[off + 3];
            float px = a >= 0.0f ? maxX : minX;
            float py = b >= 0.0f ? maxY : minY;
            float pz = c >= 0.0f ? maxZ : minZ;
            if (a * px + b * py + c * pz + d < 0.0f) {
                return false;
            }
        }
        return true;
    }

    private static SectionRenderDispatcher.RenderSection.SectionTask swapRemove(
        List<SectionRenderDispatcher.RenderSection.SectionTask> tasks,
        int idx
    ) {
        int last = tasks.size() - 1;
        SectionRenderDispatcher.RenderSection.SectionTask chosen = tasks.get(idx);
        if (idx != last) {
            tasks.set(idx, tasks.get(last));
        }
        tasks.remove(last);
        return chosen;
    }

    /** Immutable camera snapshot for lock-free worker-thread task prioritization. */
    public static final class PriorityView {
        final double camX;
        final double camY;
        final double camZ;
        final float lookX;
        final float lookY;
        final float lookZ;
        final float upX;
        final float upY;
        final float upZ;
        final float projM00;
        final float projM11;
        final float[] sidePlanes16;

        PriorityView(
            double camX, double camY, double camZ,
            float lookX, float lookY, float lookZ,
            float projM00, float projM11,
            float[] sidePlanes16
        ) {
            this(camX, camY, camZ, lookX, lookY, lookZ, 0.0f, 1.0f, 0.0f, projM00, projM11, sidePlanes16);
        }

        PriorityView(
            double camX, double camY, double camZ,
            float lookX, float lookY, float lookZ,
            float upX, float upY, float upZ,
            float projM00, float projM11,
            float[] sidePlanes16
        ) {
            this.camX = camX;
            this.camY = camY;
            this.camZ = camZ;
            this.lookX = lookX;
            this.lookY = lookY;
            this.lookZ = lookZ;
            this.upX = upX;
            this.upY = upY;
            this.upZ = upZ;
            this.projM00 = projM00;
            this.projM11 = projM11;
            this.sidePlanes16 = sidePlanes16;
        }
    }

    private static final class PreVisEntry {
        final long sectionNode;
        final int levelEpoch;
        final SectionMesh mesh;

        PreVisEntry(long sectionNode, int levelEpoch, SectionMesh mesh) {
            this.sectionNode = sectionNode;
            this.levelEpoch = levelEpoch;
            this.mesh = mesh;
        }
    }

    private static final class PreVisMesh implements SectionMesh {
        private final long visBits;

        PreVisMesh(long visBits) {
            this.visBits = visBits;
        }

        @Override
        public boolean facesCanSeeEachother(Direction a, Direction b) {
            return (this.visBits & (1L << (a.ordinal() * 6 + b.ordinal()))) != 0L;
        }
    }

    private static final class VisScratch {
        final Object[] pair = new Object[2];
        final boolean[] solidByPalette = new boolean[256];
        final int[] unpackedIds = new int[4096];
        final long[] opaqueBits = new long[64];
        final int[] queue = new int[4096];
    }
}
