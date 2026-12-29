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
    private static final int HALF = LodBridgeCodec.MRS2_GRID_HALF;
    private static final int CELLS = GRID * GRID;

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
    private int graphCamSecY;
    private boolean hasGraphCamSecY;
    private boolean hasFadingSections;
    private long gpuUploadedEpoch = -1L;
    private long cpuPublishedEpoch = -1L;

    // Lazily allocated CPU/GPU buffers.
    private long[] masks;
    private long[] scanScratch;
    private byte[] mrs2Buf;
    private final byte[] epochBuf = new byte[LodBridgeCodec.MGM1_RENDERED_SECTIONS_EPOCH_BYTES];
    private ByteBuffer texDirect;
    private GpuTexture texture;
    private GpuTextureView textureView;
    private boolean texZeroed;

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
        // published Octree has not swapped after a fast climb/fall, intersect with the previous
        // graph's vertical reach so newly entered sections are not masked before vanilla draws them.
        SectionOcclusionGraph sog = mc.levelRenderer.sectionOcclusionGraph();
        if (sog != null) {
            Octree oct = sog.getOctree();
            if (viewArea != lastViewArea || !hasGraphCamSecY || oct != lastGraphOctree) {
                lastGraphOctree = oct;
                graphCamSecY = ccy;
                hasGraphCamSecY = true;
            } else if (graphCamSecY != ccy) {
                lowBit = Math.max(lowBit, computeDrawnLowBit(graphCamSecY, viewDist, minSy, secCnt));
                highBit = Math.min(highBit, computeDrawnHighBit(graphCamSecY, viewDist, minSy, secCnt));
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
        boolean metaChanged = isMetaChanged(viewArea, activeDim, ccx, ccz, minSy, secCnt, rad);
        boolean needScan = metaChanged
            || meshEpoch != lastMeshEpoch
            || fadeInMs != lastFadeInMs
            || isRangeChanged(lowBit, highBit, viewDist)
            || hasFadingSections;

        if (needScan) {
            if (masks == null) {
                masks = new long[CELLS];
                scanScratch = new long[CELLS];
            } else {
                Arrays.fill(scanScratch, 0L);
            }
            long nowMs = fadeInMs > 0L ? Util.getMillis() : 0L;
            boolean anyFading = false;
            if (lowBit <= highBit) {
                for (int dz = -rad; dz <= rad; dz++) {
                    int cz = ccz + dz;
                    int rowBase = (dz + HALF) * GRID;
                    for (int dx = -rad; dx <= rad; dx++) {
                        int cx = ccx + dx;
                        if (!isColumnInViewDistance(ccx, ccz, viewDist, cx, cz)) {
                            continue;
                        }
                        long colMask = 0L;
                        for (int b = lowBit; b <= highBit; b++) {
                            RenderSection sec = storage.getValue(cx, minSy + b, cz);
                            if (sec == null) {
                                continue;
                            }
                            SectionMesh mesh = sec.sectionMesh.get();
                            if (mesh == null || mesh == CompiledSectionMesh.UNCOMPILED) {
                                continue;
                            }
                            if (fadeInMs > 0L && sec.getVisibility(nowMs, fadeInMs) < 1.0f) {
                                anyFading = true;
                                continue;
                            }
                            colMask |= (1L << b);
                        }
                        scanScratch[rowBase + dx + HALF] = colMask;
                    }
                }
            }
            lastLowBit = lowBit;
            lastHighBit = highBit;
            lastViewDist = viewDist;
            commitWindow(viewArea, activeDim, ccx, ccz, minSy, secCnt, rad, meshEpoch, fadeInMs, anyFading, metaChanged);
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

    private void clearSnapshot(
        HostCoreRuntime runtime, GpuDevice device, CommandEncoder encoder, boolean hasLiveLod
    ) {
        active = false;
        sectionCount = 0;
        radius = 0;
        lastViewArea = null;
        lastMeshEpoch = -1L;
        resetRangeTracking();
        hasFadingSections = false;
        gpuUploadedEpoch = -1L;
        cpuPublishedEpoch = -1L;
        if (masks != null) {
            Arrays.fill(masks, 0L);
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
        if (masks != null) {
            Arrays.fill(masks, 0L);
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
        closeGpu();
        cpuRequested = false;
        active = false;
        lastViewArea = null;
        lastMeshEpoch = -1L;
        resetRangeTracking();
        hasFadingSections = false;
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
        graphCamSecY = 0;
        hasGraphCamSecY = false;
    }

    /**
     * Returns {@code true} when chunk column {@code (cx, cz)} is within vanilla's horizontal
     * {@link SectionOcclusionGraph} view-distance cylinder centered at {@code (centerCx, centerCz)}.
     */
    static boolean isColumnInViewDistance(int centerCx, int centerCz, int viewDistance, int cx, int cz) {
        return viewDistance > 0 && ChunkTrackingView.isInViewDistance(centerCx, centerCz, viewDistance, cx, cz);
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

    void recordRangeForTest(int lowBit, int highBit, int viewDist) {
        lastLowBit = lowBit;
        lastHighBit = highBit;
        lastViewDist = viewDist;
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
        boolean dataChanged = metaChanged || (masks != null && scanScratch != null && !Arrays.equals(masks, scanScratch));
        lastViewArea = viewArea;
        lastMeshEpoch = meshEpoch;
        lastFadeInMs = fadeInMs;
        hasFadingSections = anyFading;
        if (dataChanged) {
            long[] tmp = masks;
            masks = scanScratch;
            scanScratch = tmp;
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
    }
}
