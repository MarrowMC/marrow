package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * Client-only, per-slot hidden placed-block table backing {@code Gpu.set_blocks_hidden}
 * ({@link ClientVfxCodec#SYNC_OP_SET_BLOCKS_HIDDEN}) on Minecraft {@code 26.4.1}.
 *
 * <p>Hidden blocks are replaced with {@code state.getFluidState().createLegacyBlock()} inside
 * {@code SectionCopy.<init>} (preserving water on waterlogged blocks and turning dry blocks into
 * air) so neighboring blocks automatically mesh their newly exposed faces, and their block entities
 * are skipped in {@code BlockEntityRenderDispatcher.tryExtractRenderState} and
 * {@link Mc264BlockEntityPose#submitWithPose}. World state, collision, selection outline, crack
 * overlay, and lighting stay untouched.
 *
 * <p>When no blocks are hidden and no section rebuild is pending, every render-path hook stops at
 * a single {@code volatile boolean} read with zero allocations.
 */
public final class Mc264HiddenBlocks {
    /** Maximum valid mod slot count (exclusive). */
    public static final int MAX_MOD_SLOTS = ClientVfxCodec.BLOCKS_HIDDEN_MAX_MOD_SLOTS;
    /** Maximum {@code (x, y, z)} triples per call. */
    public static final int MAX_PER_CALL = ClientVfxCodec.BLOCKS_HIDDEN_MAX_PER_CALL;
    /** Maximum distinct hidden {@code (dim, pos)} entries across all mod slots. */
    public static final int MAX_GLOBAL = ClientVfxCodec.BLOCKS_HIDDEN_MAX_GLOBAL;

    // Matches BlockPos.asLong / SectionPos.asLong safe coordinate range (26-bit X/Z, 12-bit Y).
    private static final int MIN_XZ = -(1 << 25);
    private static final int MAX_XZ = (1 << 25) - 1;
    private static final int MIN_Y = -(1 << 11);
    private static final int MAX_Y = (1 << 11) - 1;

    private static final Object LOCK = new Object();

    private static volatile boolean hasAnyHidden;
    private static volatile boolean hasAnyPending;
    private static volatile boolean everHadPending;

    private static int totalHidden;
    private static int pendingSectionCount;

    private static final Int2ObjectOpenHashMap<DimState> DIMS = new Int2ObjectOpenHashMap<>();
    private static final Int2ObjectOpenHashMap<Int2ObjectOpenHashMap<LongOpenHashSet>> SLOT_SECTIONS =
        new Int2ObjectOpenHashMap<>();
    private static final WeakHashMap<RenderSectionRegion, GenStamp> PENDING_REGIONS = new WeakHashMap<>();
    private static final WeakHashMap<SectionMesh, GenStamp> PENDING_MESHES = new WeakHashMap<>();
    private static final ThreadLocal<GenStamp> CURRENT_COMPILE_STAMP = new ThreadLocal<>();

    private record GenStamp(int dim, long sectionNode, long gen) {}

    private static final class BlockOwners {
        int singleSlot;
        IntOpenHashSet multi;
        final long changeGen;

        BlockOwners(int slot, long changeGen) {
            this.singleSlot = slot;
            this.changeGen = changeGen;
        }

        boolean contains(int slot) {
            if (multi != null) {
                return multi.contains(slot);
            }
            return singleSlot == slot;
        }

        void add(int slot) {
            if (multi != null) {
                multi.add(slot);
                return;
            }
            if (singleSlot == slot) {
                return;
            }
            IntOpenHashSet s = new IntOpenHashSet(4);
            s.add(singleSlot);
            s.add(slot);
            multi = s;
            singleSlot = -1;
        }

        /** Removes {@code slot}; returns {@code true} when no owners remain. */
        boolean remove(int slot) {
            if (multi != null) {
                if (!multi.remove(slot)) {
                    return false;
                }
                if (multi.isEmpty()) {
                    return true;
                }
                if (multi.size() == 1) {
                    singleSlot = multi.iterator().nextInt();
                    multi = null;
                }
                return false;
            }
            return singleSlot == slot;
        }
    }

    private static final class SectionState {
        long hiddenGen;
        long publishedGen;
        final Int2ObjectOpenHashMap<BlockOwners> hidden = new Int2ObjectOpenHashMap<>();
        Int2LongOpenHashMap unhiddenGen;

        long bumpGen() {
            boolean wasPending = publishedGen < hiddenGen;
            hiddenGen++;
            if (!wasPending) {
                pendingSectionCount++;
                hasAnyPending = true;
                everHadPending = true;
            }
            return hiddenGen;
        }

        void recordUnhidden(int localIdx, long gen) {
            if (unhiddenGen == null) {
                unhiddenGen = new Int2LongOpenHashMap();
                unhiddenGen.defaultReturnValue(-1L);
            }
            unhiddenGen.put(localIdx, gen);
        }

        boolean isPending() {
            return publishedGen < hiddenGen;
        }
    }

    private static final class DimState {
        final Long2ObjectOpenHashMap<SectionState> sections = new Long2ObjectOpenHashMap<>();
    }

    private Mc264HiddenBlocks() {}

    private static boolean inRange(int x, int y, int z) {
        return x >= MIN_XZ && x <= MAX_XZ && z >= MIN_XZ && z <= MAX_XZ && y >= MIN_Y && y <= MAX_Y;
    }

    /** Exact bit-for-bit match to {@code SectionPos.asLong} without triggering {@code Vec3i.<clinit>}. */
    static long packSection(int sx, int sy, int sz) {
        return (((long) sx & 0x3FFFFFL) << 42) | (((long) sz & 0x3FFFFFL) << 20) | ((long) sy & 0xFFFFFL);
    }

    static int unpackSecX(long packed) { return (int) (packed >> 42); }
    static int unpackSecY(long packed) { return (int) ((packed << 44) >> 44); }
    static int unpackSecZ(long packed) { return (int) ((packed << 22) >> 42); }

    private static int localIndex(int x, int y, int z) {
        return ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
    }

    /** Returns {@code true} when at least one {@code (dim, pos)} is currently hidden by any slot. */
    public static boolean hasAnyHidden() {
        return hasAnyHidden;
    }

    /** Returns {@code true} when at least one section has an unpublished hidden-state change. */
    static boolean hasAnyPending() {
        return hasAnyPending;
    }

    /** Returns the current count of distinct hidden {@code (dim, pos)} entries across all slots. */
    public static int totalHiddenCount() {
        synchronized (LOCK) {
            return totalHidden;
        }
    }

    /** Returns {@code true} when {@code (dim, x, y, z)} is hidden by at least one mod slot. */
    public static boolean isHidden(int dim, int x, int y, int z) {
        if (!hasAnyHidden || !inRange(x, y, z)) {
            return false;
        }
        long secNode = packSection(x >> 4, y >> 4, z >> 4);
        int li = localIndex(x, y, z);
        synchronized (LOCK) {
            DimState ds = DIMS.get(dim);
            if (ds == null) {
                return false;
            }
            SectionState ss = ds.sections.get(secNode);
            return ss != null && ss.hidden.containsKey(li);
        }
    }

    /** Returns {@code true} when {@code (dim, x, y, z)} is hidden specifically by {@code slot}. */
    public static boolean isHiddenBySlot(int slot, int dim, int x, int y, int z) {
        if (!hasAnyHidden || slot < 0 || slot >= MAX_MOD_SLOTS || !inRange(x, y, z)) {
            return false;
        }
        long secNode = packSection(x >> 4, y >> 4, z >> 4);
        int li = localIndex(x, y, z);
        synchronized (LOCK) {
            DimState ds = DIMS.get(dim);
            if (ds == null) {
                return false;
            }
            SectionState ss = ds.sections.get(secNode);
            if (ss == null) {
                return false;
            }
            BlockOwners bo = ss.hidden.get(li);
            return bo != null && bo.contains(slot);
        }
    }

    /** Returns {@code true} when {@code pos} is hidden in the active {@link ClientLevel}. */
    static boolean isHiddenInActiveClientLevel(BlockPos pos) {
        if (!hasAnyHidden || pos == null) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel lvl = mc != null ? mc.level : null;
        if (lvl == null) {
            return false;
        }
        return isHidden(Mc264Adapter.dimensionId(lvl), pos.getX(), pos.getY(), pos.getZ());
    }

    /**
     * Redirect target for {@code PalettedContainer.copy()} inside {@code SectionCopy.<init>}.
     * Replaces hidden blocks in the copied section with {@code state.getFluidState().createLegacyBlock()}
     * so waterlogged blocks keep their water and dry blocks become air.
     */
    public static PalettedContainer<BlockState> copySectionStates(
        PalettedContainer<BlockState> states,
        LevelChunk chunk,
        int sectionIndex
    ) {
        PalettedContainer<BlockState> copy = states.copy();
        if (!hasAnyHidden || chunk == null) {
            return copy;
        }
        Level lvl = chunk.getLevel();
        if (lvl == null || !lvl.isClientSide()) {
            return copy;
        }
        int dim = Mc264Adapter.dimensionId(lvl);
        int sx = chunk.getPos().x();
        int sy = chunk.getSectionYFromSectionIndex(sectionIndex);
        int sz = chunk.getPos().z();
        applyHiddenToCopy(copy, dim, packSection(sx, sy, sz));
        return copy;
    }

    /** Applies hidden-block replacements for {@code (dim, secNode)} onto an already-copied container. */
    static void applyHiddenToCopy(PalettedContainer<BlockState> copy, int dim, long secNode) {
        if (!hasAnyHidden || copy == null) {
            return;
        }
        int[] indices;
        synchronized (LOCK) {
            DimState ds = DIMS.get(dim);
            if (ds == null) {
                return;
            }
            SectionState ss = ds.sections.get(secNode);
            if (ss == null || ss.hidden.isEmpty()) {
                return;
            }
            indices = ss.hidden.keySet().toIntArray();
        }
        for (int idx : indices) {
            int lx = idx & 15;
            int lz = (idx >> 4) & 15;
            int ly = (idx >> 8) & 15;
            BlockState cur = copy.get(lx, ly, lz);
            if (cur != null && !cur.isAir()) {
                BlockState repl = cur.getFluidState().createLegacyBlock();
                if (repl != null && repl != cur) {
                    copy.set(lx, ly, lz, repl);
                }
            }
        }
    }

    /**
     * {@code HEAD_VETO} hook on {@code BlockEntityRenderDispatcher.tryExtractRenderState}.
     * Skips extracting both section-local and global block entities at hidden positions.
     */
    public static boolean shouldSkipBlockEntity(BlockEntity be) {
        if (!hasAnyHidden || be == null) {
            return false;
        }
        Level lvl = be.getLevel();
        if (lvl == null || !lvl.isClientSide()) {
            return false;
        }
        BlockPos pos = be.getBlockPos();
        if (pos == null) {
            return false;
        }
        return isHidden(Mc264Adapter.dimensionId(lvl), pos.getX(), pos.getY(), pos.getZ());
    }

    /**
     * {@code HEAD} hook on {@code RenderSection.createCompileTask(RenderSectionRegion)}.
     * Captures the section's current {@code hiddenGen} when the compile region is queued.
     */
    public static void onCreateCompileTask(
        SectionRenderDispatcher.RenderSection section,
        RenderSectionRegion region
    ) {
        if (!hasAnyPending || section == null || region == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel lvl = mc != null ? mc.level : null;
        if (lvl == null) {
            return;
        }
        recordPendingRegion(Mc264Adapter.dimensionId(lvl), section.getSectionNode(), region);
    }

    static void recordPendingRegion(int dim, long sectionNode, RenderSectionRegion region) {
        if (!hasAnyPending || region == null) {
            return;
        }
        synchronized (LOCK) {
            DimState ds = DIMS.get(dim);
            if (ds == null) {
                return;
            }
            SectionState ss = ds.sections.get(sectionNode);
            if (ss != null && ss.isPending()) {
                PENDING_REGIONS.put(region, new GenStamp(dim, sectionNode, ss.hiddenGen));
            }
        }
    }

    /**
     * {@code HEAD} hook on {@code SectionCompiler.compile}. Binds the queued region's generation
     * stamp to the current worker thread (or clears any stale stamp from an earlier task).
     */
    public static void onSectionCompileHead(RenderSectionRegion region) {
        if (!everHadPending) {
            return;
        }
        if (!hasAnyPending || region == null) {
            CURRENT_COMPILE_STAMP.remove();
            return;
        }
        GenStamp stamp;
        synchronized (LOCK) {
            stamp = PENDING_REGIONS.remove(region);
        }
        if (stamp != null) {
            CURRENT_COMPILE_STAMP.set(stamp);
        } else {
            CURRENT_COMPILE_STAMP.remove();
        }
    }

    /**
     * {@code TAIL} hook on {@code CompiledSectionMesh.<init>}. Associates the newly compiled mesh
     * with the worker thread's snapshotted generation until GPU upload installs it.
     */
    public static void onCompiledSectionMeshInit(CompiledSectionMesh mesh) {
        if (!hasAnyPending || mesh == null) {
            return;
        }
        GenStamp stamp = CURRENT_COMPILE_STAMP.get();
        if (stamp == null) {
            return;
        }
        synchronized (LOCK) {
            PENDING_MESHES.put(mesh, stamp);
        }
    }

    /**
     * {@code TAIL} hook on {@code RenderSection.setSectionMesh(SectionMesh)}. Marks the section's
     * snapshotted generation as published once the rebuilt mesh (or {@link CompiledSectionMesh#EMPTY})
     * is installed into the {@code RenderSection}.
     */
    public static void onSectionMeshInstalled(
        SectionRenderDispatcher.RenderSection section,
        SectionMesh mesh
    ) {
        if (!hasAnyPending || section == null || mesh == null) {
            return;
        }
        onSectionMeshInstalledForNode(section.getSectionNode(), mesh);
    }

    static void onSectionMeshInstalledForNode(long sectionNode, SectionMesh mesh) {
        if (!hasAnyPending || mesh == null) {
            return;
        }
        GenStamp stamp;
        if (mesh == CompiledSectionMesh.EMPTY) {
            stamp = CURRENT_COMPILE_STAMP.get();
            if (stamp != null && stamp.sectionNode() == sectionNode) {
                CURRENT_COMPILE_STAMP.remove();
            } else {
                return;
            }
        } else {
            synchronized (LOCK) {
                stamp = PENDING_MESHES.remove(mesh);
            }
            if (stamp == null || stamp.sectionNode() != sectionNode) {
                return;
            }
        }
        markPublished(stamp.dim(), sectionNode, stamp.gen());
    }

    /** Advances {@code publishedGen} for {@code (dim, sectionNode)} to at least {@code gen}. */
    static void markPublished(int dim, long sectionNode, long gen) {
        synchronized (LOCK) {
            DimState ds = DIMS.get(dim);
            if (ds == null) {
                return;
            }
            SectionState ss = ds.sections.get(sectionNode);
            if (ss == null || gen <= ss.publishedGen) {
                return;
            }
            boolean wasPending = ss.isPending();
            ss.publishedGen = Math.min(gen, ss.hiddenGen);
            if (wasPending && !ss.isPending()) {
                pendingSectionCount = Math.max(0, pendingSectionCount - 1);
                hasAnyPending = pendingSectionCount > 0;
                if (ss.unhiddenGen != null) {
                    ss.unhiddenGen.clear();
                    ss.unhiddenGen = null;
                }
                if (ss.hidden.isEmpty()) {
                    ds.sections.remove(sectionNode);
                    if (ds.sections.isEmpty()) {
                        DIMS.remove(dim);
                    }
                }
            }
        }
    }

    /** Returns the current {@code hiddenGen} of {@code (dim, sectionNode)} (0 if untracked). */
    static long hiddenGen(int dim, long sectionNode) {
        synchronized (LOCK) {
            DimState ds = DIMS.get(dim);
            if (ds == null) return 0L;
            SectionState ss = ds.sections.get(sectionNode);
            return ss != null ? ss.hiddenGen : 0L;
        }
    }

    /** Returns the current {@code publishedGen} of {@code (dim, sectionNode)} (0 if untracked). */
    static long publishedGen(int dim, long sectionNode) {
        synchronized (LOCK) {
            DimState ds = DIMS.get(dim);
            if (ds == null) return 0L;
            SectionState ss = ds.sections.get(sectionNode);
            return ss != null ? ss.publishedGen : 0L;
        }
    }

    /**
     * Handles {@link ClientVfxCodec#SYNC_OP_SET_BLOCKS_HIDDEN}.
     * Wire layout: {@code slot: u32, dim: i32, count: u32, hidden: u8 (0|1), reserved: u8[3] (0),
     * coords: i32[count * 3]} (LE). Response: {@code ready_count: u32} (4 B LE).
     */
    static int syncSetBlocksHidden(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 4 || out.length < 4) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        LongOpenHashSet dirty = new LongOpenHashSet();
        int rc = syncSetBlocksHiddenUnchecked(mc.level, in, inLen, out, outCap, dirty);
        if (rc == 4 && !dirty.isEmpty()) {
            int dim = PlayerOpsCodec.le32(in, 4);
            markSectionsDirty(mc, dim, dirty);
        }
        return rc;
    }

    /** Thread-check-free handler shared with unit tests. */
    static int syncSetBlocksHiddenUnchecked(
        Level activeLevel,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap,
        LongOpenHashSet dirtyOut
    ) {
        final int hdr = ClientVfxCodec.BLOCKS_HIDDEN_SYNC_HEADER_BYTES;
        if (in == null || inLen < hdr || in.length < inLen || out == null || outCap < 4 || out.length < 4) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int dim = PlayerOpsCodec.le32(in, 4);
        int count = PlayerOpsCodec.le32(in, 8);
        int hiddenByte = in[12] & 0xFF;
        if (slot < 0 || slot >= MAX_MOD_SLOTS || count < 0 || count > MAX_PER_CALL
            || (hiddenByte != 0 && hiddenByte != 1)
            || in[13] != 0 || in[14] != 0 || in[15] != 0) {
            return -1;
        }
        long expected = (long) hdr + (long) count * 12L;
        if (inLen != expected) {
            return -1;
        }
        boolean hidden = hiddenByte == 1;
        if (count == 0) {
            if (!hidden) {
                clearSlotDim(slot, dim, dirtyOut);
            }
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        int ready = applyBatch(activeLevel, slot, dim, in, hdr, count, hidden, dirtyOut);
        PlayerOpsCodec.putLe32(out, 0, ready);
        return 4;
    }

    private static int applyBatch(
        Level activeLevel,
        int slot,
        int dim,
        byte[] in,
        int off,
        int count,
        boolean hidden,
        LongOpenHashSet dirtyOut
    ) {
        boolean sameLevel = activeLevel != null && activeLevel.isClientSide()
            && Mc264Adapter.dimensionId(activeLevel) == dim;
        int ready = 0;
        // Track indices needing a loaded-air check outside LOCK to avoid holding LOCK during chunk reads.
        int[] checkAir = null;
        int checkAirLen = 0;
        synchronized (LOCK) {
            if (hidden) {
                for (int i = 0; i < count; i++) {
                    int base = off + i * 12;
                    int x = PlayerOpsCodec.le32(in, base);
                    int y = PlayerOpsCodec.le32(in, base + 4);
                    int z = PlayerOpsCodec.le32(in, base + 8);
                    if (!inRange(x, y, z)) {
                        continue;
                    }
                    int sx = x >> 4;
                    int sy = y >> 4;
                    int sz = z >> 4;
                    long secNode = packSection(sx, sy, sz);
                    int li = localIndex(x, y, z);
                    DimState ds = DIMS.get(dim);
                    SectionState ss = ds != null ? ds.sections.get(secNode) : null;
                    BlockOwners bo = ss != null ? ss.hidden.get(li) : null;
                    if (bo != null) {
                        bo.add(slot);
                        addSlotSectionLocked(slot, dim, secNode);
                    } else {
                        if (totalHidden >= MAX_GLOBAL) {
                            continue;
                        }
                        if (ds == null) {
                            ds = new DimState();
                            DIMS.put(dim, ds);
                        }
                        if (ss == null) {
                            ss = new SectionState();
                            ds.sections.put(secNode, ss);
                        }
                        long gen = ss.bumpGen();
                        if (ss.unhiddenGen != null) {
                            ss.unhiddenGen.remove(li);
                        }
                        ss.hidden.put(li, new BlockOwners(slot, gen));
                        totalHidden++;
                        hasAnyHidden = true;
                        addSlotSectionLocked(slot, dim, secNode);
                        addDirtyWithBoundary(dirtyOut, sx, sy, sz, x, y, z);
                    }
                }
            } else {
                DimState ds = DIMS.get(dim);
                if (ds != null) {
                    for (int i = 0; i < count; i++) {
                        int base = off + i * 12;
                        int x = PlayerOpsCodec.le32(in, base);
                        int y = PlayerOpsCodec.le32(in, base + 4);
                        int z = PlayerOpsCodec.le32(in, base + 8);
                        if (!inRange(x, y, z)) {
                            continue;
                        }
                        int sx = x >> 4;
                        int sy = y >> 4;
                        int sz = z >> 4;
                        long secNode = packSection(sx, sy, sz);
                        SectionState ss = ds.sections.get(secNode);
                        if (ss == null) {
                            continue;
                        }
                        int li = localIndex(x, y, z);
                        BlockOwners bo = ss.hidden.get(li);
                        if (bo == null) {
                            continue;
                        }
                        if (bo.remove(slot)) {
                            ss.hidden.remove(li);
                            totalHidden = Math.max(0, totalHidden - 1);
                            hasAnyHidden = totalHidden > 0;
                            long gen = ss.bumpGen();
                            ss.recordUnhidden(li, gen);
                            addDirtyWithBoundary(dirtyOut, sx, sy, sz, x, y, z);
                        }
                    }
                    pruneSlotDimLocked(slot, dim, ds);
                }
            }

            // Evaluate readiness after applying the full batch.
            DimState ds = DIMS.get(dim);
            for (int i = 0; i < count; i++) {
                int base = off + i * 12;
                int x = PlayerOpsCodec.le32(in, base);
                int y = PlayerOpsCodec.le32(in, base + 4);
                int z = PlayerOpsCodec.le32(in, base + 8);
                if (!inRange(x, y, z)) {
                    if (!hidden) {
                        ready++;
                    }
                    continue;
                }
                long secNode = packSection(x >> 4, y >> 4, z >> 4);
                int li = localIndex(x, y, z);
                SectionState ss = ds != null ? ds.sections.get(secNode) : null;
                if (hidden) {
                    BlockOwners bo = ss != null ? ss.hidden.get(li) : null;
                    if (bo == null) {
                        continue; // rejected by global cap
                    }
                    if (ss.publishedGen >= bo.changeGen) {
                        ready++;
                    } else if (sameLevel) {
                        if (checkAir == null) checkAir = new int[count - i];
                        checkAir[checkAirLen++] = i;
                    }
                } else {
                    if (ss != null && ss.hidden.containsKey(li)) {
                        continue; // still hidden by another mod slot
                    }
                    long ugen = (ss != null && ss.unhiddenGen != null) ? ss.unhiddenGen.get(li) : -1L;
                    if (ugen < 0L || ss.publishedGen >= ugen) {
                        ready++;
                    } else if (sameLevel) {
                        if (checkAir == null) checkAir = new int[count - i];
                        checkAir[checkAirLen++] = i;
                    }
                }
            }
        }
        if (sameLevel && checkAir != null && checkAirLen > 0) {
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            for (int k = 0; k < checkAirLen; k++) {
                int base = off + checkAir[k] * 12;
                int x = PlayerOpsCodec.le32(in, base);
                int y = PlayerOpsCodec.le32(in, base + 4);
                int z = PlayerOpsCodec.le32(in, base + 8);
                if (isLoadedAirWithoutBlockEntity(activeLevel, mpos, x, y, z)) {
                    ready++;
                }
            }
        }
        return ready;
    }

    private static boolean isLoadedAirWithoutBlockEntity(
        Level level,
        BlockPos.MutableBlockPos mpos,
        int x,
        int y,
        int z
    ) {
        if (level.isOutsideBuildHeight(y)) {
            return true;
        }
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) {
            return false;
        }
        mpos.set(x, y, z);
        return chunk.getBlockState(mpos).isAir() && chunk.getBlockEntity(mpos) == null;
    }

    private static void addDirtyWithBoundary(LongOpenHashSet dirty, int sx, int sy, int sz, int x, int y, int z) {
        if (dirty == null) {
            return;
        }
        dirty.add(packSection(sx, sy, sz));
        int lx = x & 15;
        int ly = y & 15;
        int lz = z & 15;
        if (lx == 0) dirty.add(packSection(sx - 1, sy, sz));
        if (lx == 15) dirty.add(packSection(sx + 1, sy, sz));
        if (ly == 0) dirty.add(packSection(sx, sy - 1, sz));
        if (ly == 15) dirty.add(packSection(sx, sy + 1, sz));
        if (lz == 0) dirty.add(packSection(sx, sy, sz - 1));
        if (lz == 15) dirty.add(packSection(sx, sy, sz + 1));
    }

    private static void addSlotSectionLocked(int slot, int dim, long secNode) {
        Int2ObjectOpenHashMap<LongOpenHashSet> byDim = SLOT_SECTIONS.get(slot);
        if (byDim == null) {
            byDim = new Int2ObjectOpenHashMap<>();
            SLOT_SECTIONS.put(slot, byDim);
        }
        LongOpenHashSet secs = byDim.get(dim);
        if (secs == null) {
            secs = new LongOpenHashSet();
            byDim.put(dim, secs);
        }
        secs.add(secNode);
    }

    private static void pruneSlotDimLocked(int slot, int dim, DimState ds) {
        Int2ObjectOpenHashMap<LongOpenHashSet> byDim = SLOT_SECTIONS.get(slot);
        if (byDim == null) {
            return;
        }
        LongOpenHashSet secs = byDim.get(dim);
        if (secs == null) {
            return;
        }
        LongIterator it = secs.iterator();
        while (it.hasNext()) {
            long secNode = it.nextLong();
            SectionState ss = ds.sections.get(secNode);
            if (ss == null || ss.hidden.isEmpty()) {
                it.remove();
                continue;
            }
            boolean stillOwned = false;
            for (BlockOwners bo : ss.hidden.values()) {
                if (bo.contains(slot)) {
                    stillOwned = true;
                    break;
                }
            }
            if (!stillOwned) {
                it.remove();
            }
        }
        if (secs.isEmpty()) {
            byDim.remove(dim);
            if (byDim.isEmpty()) {
                SLOT_SECTIONS.remove(slot);
            }
        }
    }

    /** Clears every block hidden by {@code slot} in {@code dim}, recording newly visible dirty sections. */
    static void clearSlotDim(int slot, int dim, LongOpenHashSet dirtyOut) {
        if (!hasAnyHidden || slot < 0 || slot >= MAX_MOD_SLOTS) {
            return;
        }
        synchronized (LOCK) {
            Int2ObjectOpenHashMap<LongOpenHashSet> byDim = SLOT_SECTIONS.get(slot);
            if (byDim == null) {
                return;
            }
            LongOpenHashSet secs = byDim.remove(dim);
            if (byDim.isEmpty()) {
                SLOT_SECTIONS.remove(slot);
            }
            if (secs == null || secs.isEmpty()) {
                return;
            }
            DimState ds = DIMS.get(dim);
            if (ds == null) {
                return;
            }
            clearSlotFromSectionsLocked(slot, ds, secs, dirtyOut);
        }
    }

    private static void clearSlotFromSectionsLocked(
        int slot,
        DimState ds,
        LongOpenHashSet secs,
        LongOpenHashSet dirtyOut
    ) {
        LongIterator sit = secs.iterator();
        while (sit.hasNext()) {
            long secNode = sit.nextLong();
            SectionState ss = ds.sections.get(secNode);
            if (ss == null || ss.hidden.isEmpty()) {
                continue;
            }
            int sx = unpackSecX(secNode);
            int sy = unpackSecY(secNode);
            int sz = unpackSecZ(secNode);
            var bit = ss.hidden.int2ObjectEntrySet().fastIterator();
            while (bit.hasNext()) {
                Int2ObjectMap.Entry<BlockOwners> entry = bit.next();
                if (entry.getValue().remove(slot)) {
                    int li = entry.getIntKey();
                    bit.remove();
                    totalHidden = Math.max(0, totalHidden - 1);
                    long gen = ss.bumpGen();
                    ss.recordUnhidden(li, gen);
                    addDirtyWithBoundary(dirtyOut, sx, sy, sz, li & 15, (li >> 8) & 15, (li >> 4) & 15);
                }
            }
        }
        hasAnyHidden = totalHidden > 0;
    }

    /**
     * Thread-safely clears all hidden blocks owned by {@code slot} (disable, reload, unload,
     * quarantine, trap), marking affected sections and boundary neighbors dirty when still in the
     * same {@link ClientLevel}.
     */
    static void clearSlot(int slot) {
        if (!hasAnyHidden || slot < 0 || slot >= MAX_MOD_SLOTS) {
            return;
        }
        Int2ObjectOpenHashMap<LongOpenHashSet> dirtyByDim = null;
        synchronized (LOCK) {
            Int2ObjectOpenHashMap<LongOpenHashSet> byDim = SLOT_SECTIONS.remove(slot);
            if (byDim == null || byDim.isEmpty()) {
                return;
            }
            for (Int2ObjectMap.Entry<LongOpenHashSet> de : byDim.int2ObjectEntrySet()) {
                int dim = de.getIntKey();
                DimState ds = DIMS.get(dim);
                if (ds == null) {
                    continue;
                }
                LongOpenHashSet dirty = new LongOpenHashSet();
                clearSlotFromSectionsLocked(slot, ds, de.getValue(), dirty);
                if (!dirty.isEmpty()) {
                    if (dirtyByDim == null) {
                        dirtyByDim = new Int2ObjectOpenHashMap<>();
                    }
                    dirtyByDim.put(dim, dirty);
                }
            }
        }
        if (dirtyByDim != null) {
            scheduleDirtyByDim(activeClient(), dirtyByDim);
        }
    }

    /** Clears all hidden blocks and pending generation stamps (world change, no rebuild needed). */
    static void onWorldSwap() {
        resetInternal(null, false);
    }

    /** Clears all hidden blocks and marks previously hidden sections dirty if still in the same level. */
    static void reset() {
        resetInternal(activeClient(), true);
    }

    /** Clears all hidden blocks during pack swap / uninstall, dirtying the active level if present. */
    static void reset(Minecraft mc) {
        resetInternal(mc, true);
    }

    private static void resetInternal(Minecraft mc, boolean markDirty) {
        if (!hasAnyHidden && !hasAnyPending) {
            return;
        }
        Int2ObjectOpenHashMap<LongOpenHashSet> dirtyByDim = null;
        synchronized (LOCK) {
            if (markDirty && mc != null && hasAnyHidden) {
                for (Int2ObjectMap.Entry<DimState> de : DIMS.int2ObjectEntrySet()) {
                    LongOpenHashSet dirty = new LongOpenHashSet();
                    for (Long2ObjectMap.Entry<SectionState> se : de.getValue().sections.long2ObjectEntrySet()) {
                        SectionState ss = se.getValue();
                        if (ss.hidden.isEmpty()) {
                            continue;
                        }
                        long secNode = se.getLongKey();
                        int sx = unpackSecX(secNode);
                        int sy = unpackSecY(secNode);
                        int sz = unpackSecZ(secNode);
                        var kit = ss.hidden.keySet().iterator();
                        while (kit.hasNext()) {
                            int li = kit.nextInt();
                            addDirtyWithBoundary(dirty, sx, sy, sz, li & 15, (li >> 8) & 15, (li >> 4) & 15);
                        }
                    }
                    if (!dirty.isEmpty()) {
                        if (dirtyByDim == null) {
                            dirtyByDim = new Int2ObjectOpenHashMap<>();
                        }
                        dirtyByDim.put(de.getIntKey(), dirty);
                    }
                }
            }
            DIMS.clear();
            SLOT_SECTIONS.clear();
            PENDING_REGIONS.clear();
            PENDING_MESHES.clear();
            totalHidden = 0;
            pendingSectionCount = 0;
            hasAnyHidden = false;
            hasAnyPending = false;
        }
        if (dirtyByDim != null) {
            scheduleDirtyByDim(mc, dirtyByDim);
        }
    }

    private static Minecraft activeClient() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || ad.runtime() == null || ad.runtime().isDedicatedServer()) {
            return null;
        }
        return ad.clientInstance();
    }

    private static void scheduleDirtyByDim(Minecraft mc, Int2ObjectOpenHashMap<LongOpenHashSet> dirtyByDim) {
        if (mc == null || dirtyByDim == null || dirtyByDim.isEmpty()) {
            return;
        }
        if (mc.isSameThread()) {
            for (Int2ObjectMap.Entry<LongOpenHashSet> de : dirtyByDim.int2ObjectEntrySet()) {
                markSectionsDirty(mc, de.getIntKey(), de.getValue());
            }
        } else {
            mc.execute(() -> {
                for (Int2ObjectMap.Entry<LongOpenHashSet> de : dirtyByDim.int2ObjectEntrySet()) {
                    markSectionsDirty(mc, de.getIntKey(), de.getValue());
                }
            });
        }
    }

    private static void markSectionsDirty(Minecraft mc, int dim, LongOpenHashSet sections) {
        if (mc == null || mc.level == null || Mc264Adapter.dimensionId(mc.level) != dim) {
            return;
        }
        LongIterator it = sections.iterator();
        while (it.hasNext()) {
            long sec = it.nextLong();
            int sx = unpackSecX(sec);
            int sy = unpackSecY(sec);
            int sz = unpackSecZ(sec);
            mc.level.setSectionRangeDirty(sx, sy, sz, sx, sy, sz);
        }
    }
}
