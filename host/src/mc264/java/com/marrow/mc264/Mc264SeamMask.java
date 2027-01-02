package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.LodBridgeCodec;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLongArray;
import net.minecraft.client.Minecraft;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.renderer.Octree;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.util.Util;

/**
 * Zero-lag compiled vanilla chunk-section seam mask (GPU + CPU) for Minecraft {@code 26.4.1}.
 *
 * <p>Tracks compiled, fully faded-in {@link RenderSection}s in {@link ViewArea} into a
 * {@code 128 x 128} {@code u64} column bitmask grid (covering {@code renderDistance <= 63} and up
 * to {@code 64} vertical sections from {@code minSectionY}, centered on the camera's section Y
 * when a dimension is taller than {@code 64} sections), driven by
 * {@link RenderpearlTerrainAccel#meshUploadEpoch}. Uploads changes as a {@code 128 x 256}
 * {@code RGBA8_UNORM} ({@code 128 KiB}, 2 rows/column) texture for {@code texelFetch} in
 * {@code lod_v16.frag} and {@code lod_gbuf.frag}, and publishes the identical snapshot to the
 * in-place seqlock {@code MRS2} {@code RetainedRegion} ({@code marrow.rendered_sections_region})
 * plus {@code MGM1} op {@code 3}.
 *
 * <p>All buffers and GPU textures are allocated lazily and remain completely idle (zero overhead)
 * unless a {@code CAP_RENDER} mod has live LOD regions or has called {@code Gpu.rendered_sections}.
 */
public final class Mc264SeamMask implements AutoCloseable {
    private static final int GRID = LodBridgeCodec.MRS2_GRID_SIZE;
    private static final int GRID_MASK = GRID - 1;
    private static final int HALF = LodBridgeCodec.MRS2_GRID_HALF;
    private static final int CELLS = GRID * GRID;
    private static final int BITSET_WORDS = CELLS >>> 6; // 256 longs = 2 KiB (128 x 128 toroidal)

    // Lock-free toroidal (cx & 127, cz & 127) dirty-column bitset populated by RenderSection
    // setSectionMesh/reset hooks. Because MRS2_MAX_RADIUS = 63 (127 x 127), every column inside an
    // active window maps to a unique bit; out-of-window aliases only cause harmless extra column
    // rescans and never drop a dirty column. Lazily allocated and idle when trackingActive == false.
    private static volatile boolean trackingActive;
    private static volatile boolean anyDirty;
    private static volatile AtomicLongArray dirtyBits;

    /** Samples one chunk column {@code (cx, cz)}, setting {@code fadingOut[0] = true} if any section is fading. */
    @FunctionalInterface
    interface ColumnSampler {
        long sample(int cx, int cz, boolean[] fadingOut);
    }

    private boolean cpuRequested;
    private boolean active;
    private long epoch;
    private int dim;
    private int centerCx;
    private int centerCz;
    private int minSectionY;
    private int sectionCount;
    private int radius;

    // Dirty-tracking keys against the last ViewArea scan.
    private ViewArea lastViewArea;
    private long lastMeshEpoch = -1L;
    private long lastFadeInMs = -1L;
    private int lastLowBit = -1;
    private int lastHighBit = -2;
    private int lastViewDist = -1;
    private Octree lastGraphOctree;
    private int graphCamSecX;
    private int graphCamSecY;
    private int graphCamSecZ;
    private boolean hasGraphCamSec;
    private boolean lastHorizGuardActive;
    private int lastGraphCamSecX;
    private int lastGraphCamSecZ;
    private boolean hasFadingSections;
    private long gpuUploadedEpoch = -1L;
    private long cpuPublishedEpoch = -1L;

    // Lazily allocated CPU/GPU buffers.
    private long[] masks;
    private long[] scanScratch;
    private long[] fadingBits;
    private long[] drainedDirty;
    private final boolean[] fadingOutScratch = new boolean[1];
    private boolean hasValidIncrementalState;
    private boolean ownsTracking;
    private ColumnSampler liveSampler;
    private RotatingSectionStorage<RenderSection> liveStorage;
    private int liveMinSy;
    private int liveLowBit;
    private int liveHighBit;
    private long liveFadeInMs;
    private long liveNowMs;
    private int dirtyRadMasks = -1;
    private int dirtyRadScratch = -1;
    private byte[] mrs2Buf;
    private final byte[] epochBuf = new byte[LodBridgeCodec.MGM1_RENDERED_SECTIONS_EPOCH_BYTES];
    private ByteBuffer texDirect;
    private GpuTexture texture;
    private GpuTextureView textureView;
    private boolean texZeroed;

    /**
     * Hook at the tail of {@code RenderSection.setSectionMesh} and {@code RenderSection.reset}
     * (the only two mutators of {@code RenderSection.sectionMesh} in Minecraft {@code 26.4.1}).
     * Single {@code volatile boolean} read when no seam mask is active.
     */
    public static void onSectionChanged(RenderSection sec) {
        if (!trackingActive || sec == null) {
            return;
        }
        long node = sec.getSectionNode();
        markColumnDirty(SectionPos.x(node), SectionPos.z(node));
    }

    /** Marks chunk column {@code (cx, cz)} dirty in the lock-free toroidal bitset if tracking is active. */
    static void markColumnDirty(int cx, int cz) {
        if (!trackingActive) {
            return;
        }
        AtomicLongArray bits = dirtyBits;
        if (bits == null) {
            return;
        }
        int slot = ((cz & GRID_MASK) << 7) | (cx & GRID_MASK);
        int word = slot >>> 6;
        long mask = 1L << (slot & 63);
        long cur = bits.get(word);
        while ((cur & mask) == 0L) {
            if (bits.compareAndSet(word, cur, cur | mask)) {
                anyDirty = true;
                return;
            }
            cur = bits.get(word);
        }
    }

    /** Returns {@code true} when global {@code RenderSection} dirty-column tracking is enabled. */
    static boolean isTrackingActiveForTest() {
        return trackingActive;
    }

    private static AtomicLongArray ensureDirtyBits() {
        AtomicLongArray bits = dirtyBits;
        if (bits == null) {
            synchronized (Mc264SeamMask.class) {
                bits = dirtyBits;
                if (bits == null) {
                    bits = new AtomicLongArray(BITSET_WORDS);
                    dirtyBits = bits;
                }
            }
        }
        return bits;
    }

    private void enableTracking() {
        if (!ownsTracking || !trackingActive) {
            ensureDirtyBits();
            trackingActive = true;
            ownsTracking = true;
            hasValidIncrementalState = false;
        }
    }

    private void disableTracking() {
        hasValidIncrementalState = false;
        if (ownsTracking) {
            ownsTracking = false;
            trackingActive = false;
            anyDirty = false;
            AtomicLongArray bits = dirtyBits;
            if (bits != null) {
                for (int w = 0; w < BITSET_WORDS; w++) {
                    if (bits.get(w) != 0L) {
                        bits.set(w, 0L);
                    }
                }
            }
        }
    }

    private static boolean drainDirtyBits(long[] dst) {
        if (!anyDirty) {
            return false;
        }
        anyDirty = false;
        AtomicLongArray bits = dirtyBits;
        if (bits == null) {
            return false;
        }
        boolean had = false;
        for (int w = 0; w < BITSET_WORDS; w++) {
            long m = bits.get(w);
            if (m != 0L) {
                m = bits.getAndSet(w, 0L);
                if (dst != null) {
                    dst[w] = m;
                }
                if (m != 0L) {
                    had = true;
                }
            } else if (dst != null) {
                dst[w] = 0L;
            }
        }
        return had;
    }

    private static int toroidalSlot(int cx, int cz) {
        return ((cz & GRID_MASK) << 7) | (cx & GRID_MASK);
    }

    /** Sets whether at least one active mod has queried {@code Gpu.rendered_sections}. */
    public void setCpuRequested(boolean requested) {
        this.cpuRequested = requested;
    }

    /** Returns {@code true} when at least one active mod has queried {@code Gpu.rendered_sections}. */
    public boolean isCpuRequested() {
        return cpuRequested;
    }

    /** Returns {@code true} when a valid snapshot is available for the current frame. */
    public boolean isActive() {
        return active && epoch != 0L && sectionCount > 0;
    }

    public long epoch() { return epoch; }
    public int dim() { return dim; }
    public int centerCx() { return centerCx; }
    public int centerCz() { return centerCz; }
    public int originCx() { return centerCx - HALF; }
    public int originCz() { return centerCz - HALF; }
    public int minSectionY() { return minSectionY; }
    public int sectionCount() { return sectionCount; }
    public int radius() { return radius; }

    /**
     * Returns {@code true} when a world-space XZ bounding box {@code [wx0..wx1] x [wz0..wz1]}
     * (in blocks) overlaps the active {@code [center - radius, center + radius]} chunk window.
     */
    public boolean overlapsWorldXz(double wx0, double wz0, double wx1, double wz1) {
        if (!isActive()) {
            return false;
        }
        double minX = ((long) centerCx - radius) * 16.0;
        double maxX = ((long) centerCx + radius + 1L) * 16.0;
        double minZ = ((long) centerCz - radius) * 16.0;
        double maxZ = ((long) centerCz + radius + 1L) * 16.0;
        return wx1 >= minX && wx0 <= maxX && wz1 >= minZ && wz0 <= maxZ;
    }

    /** Returns the GPU memory bytes held by the {@code 128 x 256} {@code RGBA8_UNORM} texture. */
    public long gpuBytes() {
        return (texture != null && !texture.isClosed()) ? LodBridgeCodec.SEAM_TEX_BYTES : 0L;
    }

    /**
     * Updates the seam-mask snapshot when {@code hasLiveLod || cpuRequested}.
     * Must be called on the render thread outside any open {@code RenderPass}.
     */
    public void update(
        Minecraft mc,
        HostCoreRuntime runtime,
        GpuDevice device,
        CommandEncoder encoder,
        int activeDim,
        boolean hasLiveLod
    ) {
        if (mc == null || mc.levelRenderer == null || runtime == null || !runtime.isRenderCapActive()) {
            return;
        }
        if (!hasLiveLod && !cpuRequested) {
            if (ownsTracking) {
                disableTracking();
            }
            return;
        }
        ViewArea viewArea = mc.levelRenderer.viewArea();
        RotatingSectionStorage<RenderSection> storage = viewArea != null ? viewArea.getSections() : null;
        SectionPos camSec = viewArea != null ? viewArea.getCameraSectionPos() : null;
        if (viewArea == null || storage == null || camSec == null) {
            if (active) {
                clearSnapshot(runtime, device, encoder, hasLiveLod);
            }
            return;
        }

        int ccx = camSec.x();
        int ccy = camSec.y();
        int ccz = camSec.z();
        int viewDist = Math.max(0, viewArea.getViewDistance());
        int rad = Math.min(LodBridgeCodec.MRS2_MAX_RADIUS, viewDist);
        int totalSections = Math.max(0, viewArea.sectionCount());
        int secCnt = Math.min(LodBridgeCodec.MRS2_MAX_SECTIONS, totalSections);
        int minSy = computeWindowMinSectionY(viewArea.minSectionY(), totalSections, ccy);
        int lowBit = computeDrawnLowBit(ccy, viewDist, minSy, secCnt);
        int highBit = computeDrawnHighBit(ccy, viewDist, minSy, secCnt);
        // SectionOcclusionGraph rebuilds asynchronously on Util.backgroundExecutor(). While the
        // published Octree has not swapped after crossing a vertical or horizontal section
        // boundary, intersect with the previous graph's reach so newly entered sections are not
        // masked before vanilla draws them.
        boolean horizGuardActive = false;
        SectionOcclusionGraph sog = mc.levelRenderer.sectionOcclusionGraph();
        if (sog != null) {
            Octree oct = sog.getOctree();
            if (viewArea != lastViewArea || !hasGraphCamSec || oct != lastGraphOctree) {
                lastGraphOctree = oct;
                graphCamSecX = ccx;
                graphCamSecY = ccy;
                graphCamSecZ = ccz;
                hasGraphCamSec = true;
            } else {
                if (graphCamSecY != ccy) {
                    lowBit = Math.max(lowBit, computeDrawnLowBit(graphCamSecY, viewDist, minSy, secCnt));
                    highBit = Math.min(highBit, computeDrawnHighBit(graphCamSecY, viewDist, minSy, secCnt));
                }
                if (graphCamSecX != ccx || graphCamSecZ != ccz) {
                    horizGuardActive = true;
                }
            }
        }
        long fadeInMs = 0L;
        if (mc.gameRenderer != null) {
            GameRenderState grs = mc.gameRenderer.gameRenderState();
            OptionsRenderState opts = grs != null ? grs.optionsRenderState : null;
            if (opts != null && opts.chunkSectionFadeInTime > 0.0) {
                fadeInMs = Math.max(0L, Util.toMillis(opts.chunkSectionFadeInTime));
            }
        }
        long meshEpoch = RenderpearlTerrainAccel.meshUploadEpoch;
        if (liveSampler == null) {
            liveSampler = this::sampleLiveColumn;
        }
        liveStorage = storage;
        liveMinSy = minSy;
        liveLowBit = lowBit;
        liveHighBit = highBit;
        liveFadeInMs = fadeInMs;
        liveNowMs = fadeInMs > 0L ? Util.getMillis() : 0L;
        try {
            syncWindow(
                viewArea, activeDim, ccx, ccz, minSy, secCnt, rad,
                viewDist, lowBit, highBit, horizGuardActive, graphCamSecX, graphCamSecZ,
                fadeInMs, meshEpoch, liveSampler
            );
        } finally {
            liveStorage = null;
        }

        if (active && cpuPublishedEpoch != epoch) {
            publishCpu(runtime);
        }
        if (hasLiveLod && active && gpuUploadedEpoch != epoch && device != null && encoder != null) {
            uploadGpu(device, encoder);
        }
    }

    /**
     * Ensures the {@code 128 x 256} {@code RGBA8_UNORM} texture exists (zero-filled if no snapshot
     * has been uploaded yet) so {@code LOD_SEAM} pipelines always have a valid binding 2 view.
     */
    public GpuTextureView ensureTextureView(GpuDevice device, CommandEncoder encoder) {
        if (device == null) {
            return null;
        }
        if (texture == null || texture.isClosed() || textureView == null || textureView.isClosed()) {
            closeGpu();
            texture = device.createTexture(
                "marrow_lod_seam_mask",
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM,
                LodBridgeCodec.SEAM_TEX_WIDTH,
                LodBridgeCodec.SEAM_TEX_HEIGHT,
                1,
                1
            );
            textureView = device.createTextureView(texture);
            texZeroed = false;
            gpuUploadedEpoch = -1L;
        }
        if (encoder != null && !texZeroed && gpuUploadedEpoch < 0L) {
            ByteBuffer buf = ensureTexDirect();
            buf.clear();
            for (int i = 0; i < LodBridgeCodec.SEAM_TEX_BYTES; i += 8) {
                buf.putLong(0L);
            }
            buf.flip();
            encoder.writeToTexture(
                texture, buf, 0, 0, 0, 0,
                LodBridgeCodec.SEAM_TEX_WIDTH, LodBridgeCodec.SEAM_TEX_HEIGHT
            );
            texZeroed = true;
        }
        return textureView;
    }

    /** Returns the already-created texture view without allocating, or {@code null}. */
    public GpuTextureView textureView() {
        return (textureView != null && !textureView.isClosed()) ? textureView : null;
    }

    private void uploadGpu(GpuDevice device, CommandEncoder encoder) {
        if (masks == null) {
            return;
        }
        GpuTextureView view = ensureTextureView(device, null);
        if (view == null || texture == null || texture.isClosed()) {
            return;
        }
        ByteBuffer buf = ensureTexDirect();
        LodBridgeCodec.packSeamMaskRgba8(masks, buf);
        encoder.writeToTexture(
            texture, buf, 0, 0, 0, 0,
            LodBridgeCodec.SEAM_TEX_WIDTH, LodBridgeCodec.SEAM_TEX_HEIGHT
        );
        texZeroed = true;
        gpuUploadedEpoch = epoch;
    }

    private void publishCpu(HostCoreRuntime runtime) {
        if (masks == null) {
            return;
        }
        if (mrs2Buf == null) {
            mrs2Buf = new byte[LodBridgeCodec.MRS2_TOTAL_BYTES];
        }
        LodBridgeCodec.encodeMrs2Snapshot(
            mrs2Buf, 2L, epoch, dim, centerCx, centerCz, minSectionY, sectionCount, radius, masks);
        if (runtime.publishRenderedSectionsRegion(mrs2Buf)) {
            int len = LodBridgeCodec.encodeRenderedSectionsEpoch(
                epochBuf, 0, epoch, dim, centerCx, centerCz, minSectionY, sectionCount, radius);
            if (len == LodBridgeCodec.MGM1_RENDERED_SECTIONS_EPOCH_BYTES) {
                runtime.gpuMetaRing();
                runtime.publishGpuMetaRecord(epochBuf, 0, len);
            }
            cpuPublishedEpoch = epoch;
        }
    }

    private long sampleLiveColumn(int cx, int cz, boolean[] fadingOut) {
        RotatingSectionStorage<RenderSection> storage = liveStorage;
        int minSy = liveMinSy;
        int lowBit = liveLowBit;
        int highBit = liveHighBit;
        long fadeInMs = liveFadeInMs;
        long nowMs = liveNowMs;
        long solidReadyMask = 0L;
        long emptyMask = 0L;
        long pendingMask = 0L;
        boolean fading = false;
        for (int b = lowBit; b <= highBit; b++) {
            long bit = 1L << b;
            RenderSection sec = storage.getValue(cx, minSy + b, cz);
            if (sec == null) {
                pendingMask |= bit;
                continue;
            }
            SectionMesh mesh = sec.sectionMesh.get();
            if (mesh == null || mesh == CompiledSectionMesh.UNCOMPILED) {
                pendingMask |= bit;
                continue;
            }
            if (!mesh.hasRenderableLayers()) {
                emptyMask |= bit;
                continue;
            }
            if (fadeInMs > 0L && sec.getVisibility(nowMs, fadeInMs) < 1.0f) {
                fading = true;
                pendingMask |= bit;
                continue;
            }
            solidReadyMask |= bit;
        }
        fadingOut[0] = fading;
        return computeColumnSeamMask(solidReadyMask, emptyMask, pendingMask);
    }

    private void ensureScanBuffers() {
        if (masks == null) {
            masks = new long[CELLS];
            scanScratch = new long[CELLS];
            dirtyRadMasks = -1;
            dirtyRadScratch = -1;
        }
        if (fadingBits == null) {
            fadingBits = new long[BITSET_WORDS];
            drainedDirty = new long[BITSET_WORDS];
        }
    }

    /**
     * Synchronizes {@link #masks} for the current frame using incremental dirty/fading column
     * updates when stationary, window-shift + border-strip updates on camera-section or
     * horizontal-guard changes, and a full rescan only on initial activation, teleport, or
     * vertical/dimension/radius/fade-setting changes. Returns {@code true} if {@link #epoch}
     * advanced.
     */
    boolean syncWindow(
        ViewArea viewArea, int activeDim, int ccx, int ccz, int minSy, int secCnt, int rad,
        int viewDist, int lowBit, int highBit,
        boolean horizGuardActive, int gcx, int gcz,
        long fadeInMs, long meshEpoch, ColumnSampler sampler
    ) {
        enableTracking();
        boolean metaChanged = isMetaChanged(viewArea, activeDim, ccx, ccz, minSy, secCnt, rad);
        boolean rangeChanged = isRangeChanged(lowBit, highBit, viewDist);
        boolean guardChanged = isHorizGuardChanged(horizGuardActive, gcx, gcz);
        long shiftXL = (long) ccx - (long) centerCx;
        long shiftZL = (long) ccz - (long) centerCz;
        boolean centerMoved = shiftXL != 0L || shiftZL != 0L;
        boolean needFull = !active
            || !hasValidIncrementalState
            || masks == null
            || viewArea != lastViewArea
            || activeDim != dim
            || minSy != minSectionY
            || secCnt != sectionCount
            || rad != radius
            || fadeInMs != lastFadeInMs
            || rangeChanged
            || lowBit > highBit
            || Math.abs(shiftXL) > rad
            || Math.abs(shiftZL) > rad;

        if (!needFull && !centerMoved && !guardChanged) {
            // Fast path: stationary window and unchanged horizontal guard.
            // Ignore meshUploadEpoch bumps that did not mutate any RenderSection.sectionMesh.
            if (!anyDirty && !hasFadingSections) {
                lastMeshEpoch = meshEpoch;
                return false;
            }
            ensureScanBuffers();
            boolean hadDirty = drainDirtyBits(drainedDirty);
            if (!hadDirty && !hasFadingSections) {
                lastMeshEpoch = meshEpoch;
                return false;
            }
            boolean changed = false;
            boolean anyFading = false;
            for (int w = 0; w < BITSET_WORDS; w++) {
                long dirtyW = hadDirty ? drainedDirty[w] : 0L;
                long work = dirtyW | fadingBits[w];
                if (work == 0L) {
                    continue;
                }
                fadingBits[w] = 0L;
                while (work != 0L) {
                    int bit = Long.numberOfTrailingZeros(work);
                    work &= work - 1L;
                    int slot = (w << 6) | bit;
                    int tx = slot & GRID_MASK;
                    int tz = slot >>> 7;
                    int dx = ((tx - ccx + HALF) & GRID_MASK) - HALF;
                    int dz = ((tz - ccz + HALF) & GRID_MASK) - HALF;
                    if (dx < -rad || dx > rad || dz < -rad || dz > rad) {
                        continue;
                    }
                    int cx = ccx + dx;
                    int cz = ccz + dz;
                    long newMask = 0L;
                    if (isColumnReachable(ccx, ccz, viewDist, horizGuardActive, gcx, gcz, cx, cz)) {
                        fadingOutScratch[0] = false;
                        newMask = sampler.sample(cx, cz, fadingOutScratch);
                        if (fadingOutScratch[0]) {
                            fadingBits[w] |= (1L << bit);
                            anyFading = true;
                        }
                    }
                    int idx = (dz + HALF) * GRID + (dx + HALF);
                    if (newMask != masks[idx]) {
                        masks[idx] = newMask;
                        changed = true;
                    }
                }
            }
            lastMeshEpoch = meshEpoch;
            hasFadingSections = anyFading;
            if (changed) {
                if (rad > dirtyRadMasks) {
                    dirtyRadMasks = rad;
                }
                epoch++;
                if (epoch == 0L) {
                    epoch = 1L;
                }
            }
            return changed;
        }

        ensureScanBuffers();
        clearWindow(scanScratch, dirtyRadScratch);
        dirtyRadScratch = -1;

        boolean anyFading = false;
        if (!needFull) {
            // Shift / horizontal-guard path: reuse every column that stayed reachable in the prior
            // window and is neither dirty nor fading; sample only newly reachable, dirty, or fading
            // columns. Drain dirty bits before scanning so concurrent writes stay queued.
            boolean hadDirty = drainDirtyBits(drainedDirty);
            for (int w = 0; w < BITSET_WORDS; w++) {
                long dw = hadDirty ? drainedDirty[w] : 0L;
                drainedDirty[w] = dw | fadingBits[w];
                fadingBits[w] = 0L;
            }
            int shiftX = (int) shiftXL;
            int shiftZ = (int) shiftZL;
            int oldCcx = centerCx;
            int oldCcz = centerCz;
            int oldVd = lastViewDist;
            boolean oldGuard = lastHorizGuardActive;
            int oldGcx = lastGraphCamSecX;
            int oldGcz = lastGraphCamSecZ;
            dirtyRadScratch = rad;
            for (int dz = -rad; dz <= rad; dz++) {
                int cz = ccz + dz;
                int rowBase = (dz + HALF) * GRID;
                int oldDz = dz + shiftZ;
                boolean oldZOk = oldDz >= -rad && oldDz <= rad;
                int oldRowBase = (oldDz + HALF) * GRID;
                for (int dx = -rad; dx <= rad; dx++) {
                    int cx = ccx + dx;
                    if (!isColumnReachable(ccx, ccz, viewDist, horizGuardActive, gcx, gcz, cx, cz)) {
                        continue;
                    }
                    int tSlot = toroidalSlot(cx, cz);
                    int tWord = tSlot >>> 6;
                    long tBit = 1L << (tSlot & 63);
                    int oldDx = dx + shiftX;
                    boolean canReuse = oldZOk
                        && oldDx >= -rad && oldDx <= rad
                        && (drainedDirty[tWord] & tBit) == 0L
                        && isColumnReachable(oldCcx, oldCcz, oldVd, oldGuard, oldGcx, oldGcz, cx, cz);
                    if (canReuse) {
                        scanScratch[rowBase + dx + HALF] = masks[oldRowBase + oldDx + HALF];
                    } else {
                        fadingOutScratch[0] = false;
                        scanScratch[rowBase + dx + HALF] = sampler.sample(cx, cz, fadingOutScratch);
                        if (fadingOutScratch[0]) {
                            fadingBits[tWord] |= tBit;
                            anyFading = true;
                        }
                    }
                }
            }
        } else {
            // Full rescan: drain dirty bits before reading so concurrent mutations remain pending.
            drainDirtyBits(null);
            Arrays.fill(fadingBits, 0L);
            if (lowBit <= highBit) {
                dirtyRadScratch = rad;
                for (int dz = -rad; dz <= rad; dz++) {
                    int cz = ccz + dz;
                    int rowBase = (dz + HALF) * GRID;
                    for (int dx = -rad; dx <= rad; dx++) {
                        int cx = ccx + dx;
                        if (!isColumnReachable(ccx, ccz, viewDist, horizGuardActive, gcx, gcz, cx, cz)) {
                            continue;
                        }
                        fadingOutScratch[0] = false;
                        scanScratch[rowBase + dx + HALF] = sampler.sample(cx, cz, fadingOutScratch);
                        if (fadingOutScratch[0]) {
                            int tSlot = toroidalSlot(cx, cz);
                            fadingBits[tSlot >>> 6] |= (1L << (tSlot & 63));
                            anyFading = true;
                        }
                    }
                }
            }
        }

        lastLowBit = lowBit;
        lastHighBit = highBit;
        lastViewDist = viewDist;
        lastHorizGuardActive = horizGuardActive;
        lastGraphCamSecX = gcx;
        lastGraphCamSecZ = gcz;
        hasValidIncrementalState = true;
        return commitWindow(viewArea, activeDim, ccx, ccz, minSy, secCnt, rad, meshEpoch, fadeInMs, anyFading, metaChanged);
    }

    private void clearSnapshot(
        HostCoreRuntime runtime, GpuDevice device, CommandEncoder encoder, boolean hasLiveLod
    ) {
        disableTracking();
        active = false;
        sectionCount = 0;
        radius = 0;
        lastViewArea = null;
        lastMeshEpoch = -1L;
        resetRangeTracking();
        hasFadingSections = false;
        gpuUploadedEpoch = -1L;
        cpuPublishedEpoch = -1L;
        if (fadingBits != null) {
            Arrays.fill(fadingBits, 0L);
        }
        if (masks != null) {
            clearWindow(masks, dirtyRadMasks);
            dirtyRadMasks = -1;
        }
        if (scanScratch != null) {
            clearWindow(scanScratch, dirtyRadScratch);
            dirtyRadScratch = -1;
        }
        if (runtime != null) {
            runtime.clearRenderedSectionsRegion();
        }
        if (hasLiveLod && texture != null && !texture.isClosed() && device != null && encoder != null) {
            texZeroed = false;
            ensureTextureView(device, encoder);
        }
    }

    private ByteBuffer ensureTexDirect() {
        if (texDirect == null) {
            texDirect = ByteBuffer.allocateDirect(LodBridgeCodec.SEAM_TEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        }
        return texDirect;
    }

    /** Resets snapshot and CPU subscription on world change or disconnect (keeps GPU texture reusable). */
    public void onWorldChanged(HostCoreRuntime runtime) {
        disableTracking();
        cpuRequested = false;
        active = false;
        sectionCount = 0;
        radius = 0;
        lastViewArea = null;
        lastMeshEpoch = -1L;
        lastFadeInMs = -1L;
        resetRangeTracking();
        hasFadingSections = false;
        gpuUploadedEpoch = -1L;
        cpuPublishedEpoch = -1L;
        texZeroed = false;
        if (fadingBits != null) {
            Arrays.fill(fadingBits, 0L);
        }
        if (masks != null) {
            clearWindow(masks, dirtyRadMasks);
            dirtyRadMasks = -1;
        }
        if (scanScratch != null) {
            clearWindow(scanScratch, dirtyRadScratch);
            dirtyRadScratch = -1;
        }
        if (runtime != null) {
            runtime.clearRenderedSectionsRegion();
        }
    }

    /** Releases the GPU texture and view without dropping CPU subscription flags. */
    public void closeGpu() {
        if (textureView != null && !textureView.isClosed()) {
            textureView.close();
        }
        textureView = null;
        if (texture != null && !texture.isClosed()) {
            texture.close();
        }
        texture = null;
        texZeroed = false;
        gpuUploadedEpoch = -1L;
    }

    @Override
    public void close() {
        disableTracking();
        closeGpu();
        cpuRequested = false;
        active = false;
        lastViewArea = null;
        lastMeshEpoch = -1L;
        resetRangeTracking();
        hasFadingSections = false;
        if (fadingBits != null) {
            Arrays.fill(fadingBits, 0L);
        }
        cpuPublishedEpoch = -1L;
    }

    /**
     * Computes the lowest section Y of the {@code MRS2} vertical window (at most
     * {@link LodBridgeCodec#MRS2_MAX_SECTIONS} sections). Dimensions with {@code <= 64} sections
     * keep {@code viewMinSecY} unchanged; taller dimensions center the 64-section window on
     * {@code camSecY}, clamped to {@code [viewMinSecY, viewMinSecY + totalSections - 64]}.
     */
    static int computeWindowMinSectionY(int viewMinSecY, int totalSections, int camSecY) {
        int max = LodBridgeCodec.MRS2_MAX_SECTIONS;
        if (totalSections <= max) {
            return viewMinSecY;
        }
        long maxMinSy = (long) viewMinSecY + (long) totalSections - max;
        long desired = (long) camSecY - (max >>> 1);
        if (desired < viewMinSecY) {
            return viewMinSecY;
        }
        return (int) Math.min(desired, maxMinSy);
    }

    private void resetRangeTracking() {
        lastLowBit = -1;
        lastHighBit = -2;
        lastViewDist = -1;
        lastGraphOctree = null;
        graphCamSecX = 0;
        graphCamSecY = 0;
        graphCamSecZ = 0;
        hasGraphCamSec = false;
        lastHorizGuardActive = false;
        lastGraphCamSecX = 0;
        lastGraphCamSecZ = 0;
    }

    /**
     * Computes the 64-bit column seam mask from disjoint per-section state bitmasks:
     * {@code solidReadyMask} (compiled, renderable, fully faded-in), {@code emptyMask} (compiled
     * with no renderable layers), and {@code pendingMask} (uncompiled or still fading in).
     *
     * <p>When {@code pendingMask == 0}, all compiled sections in the column (including pure-air
     * void columns) are masked. Otherwise, {@code emptyMask} sections are masked only when
     * grounded on a ready renderable section below (via carry propagation through contiguous empty
     * runs) and not directly beneath a pending section, preventing premature LOD sky holes over
     * uncompiled or fading terrain while leaving underground uncompiled caves harmless.
     */
    static long computeColumnSeamMask(long solidReadyMask, long emptyMask, long pendingMask) {
        if (emptyMask == 0L) {
            return solidReadyMask;
        }
        if (pendingMask == 0L) {
            return solidReadyMask | emptyMask;
        }
        long seeds = (solidReadyMask << 1) & emptyMask;
        long groundedEmpty = ((emptyMask + seeds) ^ emptyMask) & emptyMask;
        groundedEmpty &= ~(pendingMask >>> 1);
        return solidReadyMask | groundedEmpty;
    }

    /**
     * Returns {@code true} when chunk column {@code (cx, cz)} is within vanilla's horizontal
     * {@link SectionOcclusionGraph} view-distance cylinder centered at {@code (centerCx, centerCz)}.
     */
    static boolean isColumnInViewDistance(int centerCx, int centerCz, int viewDistance, int cx, int cz) {
        return viewDistance > 0 && ChunkTrackingView.isInViewDistance(centerCx, centerCz, viewDistance, cx, cz);
    }

    /**
     * Returns {@code true} when chunk column {@code (cx, cz)} is within vanilla's horizontal
     * view-distance cylinder for both {@code (centerCx, centerCz)} and, while an async
     * {@link Octree} rebuild is pending ({@code intersectPrev == true}), the previous published
     * graph center {@code (prevCx, prevCz)}.
     */
    static boolean isColumnReachable(
        int centerCx, int centerCz, int viewDistance,
        boolean intersectPrev, int prevCx, int prevCz,
        int cx, int cz
    ) {
        if (!isColumnInViewDistance(centerCx, centerCz, viewDistance, cx, cz)) {
            return false;
        }
        return !intersectPrev || isColumnInViewDistance(prevCx, prevCz, viewDistance, cx, cz);
    }

    static void clearWindow(long[] grid, int clearRad) {
        if (grid == null || clearRad < 0) {
            return;
        }
        int r = Math.min(HALF - 1, clearRad);
        int from = HALF - r;
        int to = HALF + r + 1;
        for (int row = from; row < to; row++) {
            int base = row * GRID;
            Arrays.fill(grid, base + from, base + to, 0L);
        }
    }

    static boolean windowsEqual(long[] a, long[] b, int cmpRad) {
        if (cmpRad < 0) {
            return true;
        }
        int r = Math.min(HALF - 1, cmpRad);
        int from = HALF - r;
        int to = HALF + r + 1;
        for (int row = from; row < to; row++) {
            int base = row * GRID;
            if (!Arrays.equals(a, base + from, base + to, b, base + from, base + to)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns the lowest bit index in {@code [0, sectionCount]} that vanilla's
     * {@link SectionOcclusionGraph} is guaranteed to reach vertically from {@code camSecY}.
     * {@code SectionOcclusionGraph.getRelativeFrom} drops sections with
     * {@code |camSecY - secY| > viewDistance}; one outermost section layer is left unmasked
     * to absorb async graph-rebuild lag while crossing a section boundary.
     */
    static int computeDrawnLowBit(int camSecY, int viewDistance, int windowMinSecY, int sectionCount) {
        if (sectionCount <= 0 || viewDistance <= 0) {
            return Math.max(0, sectionCount);
        }
        long span = (long) viewDistance - 1L;
        long low = (long) camSecY - span - (long) windowMinSecY;
        if (low <= 0L) {
            return 0;
        }
        return low >= sectionCount ? sectionCount : (int) low;
    }

    /**
     * Returns the highest bit index in {@code [-1, sectionCount - 1]} reachable vertically from
     * {@code camSecY}, matching {@link #computeDrawnLowBit}.
     */
    static int computeDrawnHighBit(int camSecY, int viewDistance, int windowMinSecY, int sectionCount) {
        if (sectionCount <= 0 || viewDistance <= 0) {
            return -1;
        }
        long span = (long) viewDistance - 1L;
        long high = (long) camSecY + span - (long) windowMinSecY;
        if (high < 0L) {
            return -1;
        }
        return high >= sectionCount ? sectionCount - 1 : (int) high;
    }

    boolean isRangeChanged(int lowBit, int highBit, int viewDist) {
        return lowBit != lastLowBit || highBit != lastHighBit || viewDist != lastViewDist;
    }

    boolean isHorizGuardChanged(boolean horizGuardActive, int gcx, int gcz) {
        return horizGuardActive != lastHorizGuardActive
            || (horizGuardActive && (gcx != lastGraphCamSecX || gcz != lastGraphCamSecZ));
    }

    void recordRangeForTest(int lowBit, int highBit, int viewDist) {
        lastLowBit = lowBit;
        lastHighBit = highBit;
        lastViewDist = viewDist;
    }

    void recordHorizGuardForTest(boolean horizGuardActive, int gcx, int gcz) {
        lastHorizGuardActive = horizGuardActive;
        lastGraphCamSecX = gcx;
        lastGraphCamSecZ = gcz;
    }

    boolean isMetaChanged(ViewArea viewArea, int activeDim, int ccx, int ccz, int minSy, int secCnt, int rad) {
        return !active
            || viewArea != lastViewArea
            || activeDim != dim
            || ccx != centerCx
            || ccz != centerCz
            || minSy != minSectionY
            || secCnt != sectionCount
            || rad != radius;
    }

    boolean commitWindow(
        ViewArea viewArea, int activeDim, int ccx, int ccz, int minSy, int secCnt, int rad,
        long meshEpoch, long fadeInMs, boolean anyFading, boolean metaChanged
    ) {
        int cmpRad = Math.max(dirtyRadMasks, dirtyRadScratch);
        boolean dataChanged = metaChanged
            || (masks != null && scanScratch != null && !windowsEqual(masks, scanScratch, cmpRad));
        lastViewArea = viewArea;
        lastMeshEpoch = meshEpoch;
        lastFadeInMs = fadeInMs;
        hasFadingSections = anyFading;
        if (dataChanged) {
            long[] tmp = masks;
            masks = scanScratch;
            scanScratch = tmp;
            int tmpRad = dirtyRadMasks;
            dirtyRadMasks = dirtyRadScratch;
            dirtyRadScratch = tmpRad;
            dim = activeDim;
            centerCx = ccx;
            centerCz = ccz;
            minSectionY = minSy;
            sectionCount = secCnt;
            radius = rad;
            active = true;
            epoch++;
            if (epoch == 0L) {
                epoch = 1L;
            }
        }
        return dataChanged;
    }

    boolean needsCpuPublishForTest() { return active && cpuPublishedEpoch != epoch; }
    boolean needsGpuUploadForTest() { return active && gpuUploadedEpoch != epoch; }

    long[] masksForTest() { return masks; }

    /** Test helper to populate seam-window bounds without a live {@link ViewArea}. */
    void setWindowForTest(long epoch, int dim, int centerCx, int centerCz, int minSecY, int secCount, int radius) {
        this.epoch = epoch;
        this.dim = dim;
        this.centerCx = centerCx;
        this.centerCz = centerCz;
        this.minSectionY = minSecY;
        this.sectionCount = secCount;
        this.radius = radius;
        this.active = epoch != 0L && secCount > 0;
        this.hasValidIncrementalState = false;
    }
}
