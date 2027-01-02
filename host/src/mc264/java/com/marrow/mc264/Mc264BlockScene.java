package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.BlockRenderPipelineVariant;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.EnchantingTableBlockEntity;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

/**
 * Client-only Renderpearl backend for {@code Gpu.world_block_draw} ({@code 414}), retained
 * {@code Gpu.block_scene_{upsert,draw,free}} ({@code 415..417}), and in-GUI 3D
 * {@code Ui.block_scene} ({@code 418}).
 *
 * <p>Zero OpenGL and zero bytecode hooks: {@code F3+T} invalidation detects {@link BlockStateModelSet}
 * and {@link FluidStateModelSet} identity changes, and {@link #clearSlot(int)} is thread-safe so
 * disabled, reloaded, unloaded, or quarantined mod slots release their scenes cleanly (deferring
 * {@link GpuBuffer#close()} to the render thread).
 */
final class Mc264BlockScene {
    static final int LAYER_SOLID = 0;
    static final int LAYER_CUTOUT = 1;
    static final int LAYER_TRANSLUCENT = 2;
    static final int LAYER_COUNT = 3;

    private static final int DEPTH_DEFAULT = 0;
    private static final int DEPTH_NO_WRITE = 1;
    private static final int DEPTH_BIAS = 2;
    private static final int DEPTH_BIAS_NO_WRITE = 3;
    private static final int DEPTH_NONE = 4;
    private static final int DEPTH_MODE_COUNT = 5;
    private static final int PIPELINE_COUNT = LAYER_COUNT * DEPTH_MODE_COUNT * 2;

    static final int FULLBRIGHT_LIGHT = 0x00F0_00F0;
    private static final int DEFAULT_GRASS_TINT = 0x91BD59;
    private static final int DEFAULT_FOLIAGE_TINT = 0x77AB2F;
    private static final int DEFAULT_WATER_TINT = 0x3F76E4;
    private static final float PIP_FOV_DEG = 45.0f;
    private static final float EPS = 1.0e-5f;

    /** Reverse-Z polygon depth bias matching vanilla {@code RenderPipelines} ({@code +1.0f, +10.0f}). */
    private static final float REVERSE_Z_BIAS_SCALE = 1.0f;
    private static final float REVERSE_Z_BIAS_CONST = 10.0f;

    private static final Object LOCK = new Object();
    private static final HashMap<Long, RetainedScene> SCENES = new HashMap<>();
    private static final HashMap<Long, StagingUpload> STAGING = new HashMap<>();
    private static long totalBlocks;
    private static int totalSections;
    private static long totalSectionBytes;
    private static long totalStagingBytes;
    private static long nextSectionUid = 1L;
    static volatile long maxTotalSectionBytesForTest = -1L;
    static volatile int maxSectionsPerSceneForTest = -1;
    static volatile int maxStagingEntriesForTest = -1;
    static volatile long maxStagingBytesForTest = -1L;

    private static long maxTotalSectionBytes() {
        long ov = maxTotalSectionBytesForTest;
        return ov >= 0L ? ov : ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_SECTION_BYTES;
    }

    private static int maxSectionsPerScene() {
        int ov = maxSectionsPerSceneForTest;
        return ov >= 0 ? ov : ClientVfxCodec.BLOCK_SCENE_MAX_SECTIONS_PER_SCENE;
    }

    private static int maxStagingEntries() {
        int ov = maxStagingEntriesForTest;
        return ov >= 0 ? ov : ClientVfxCodec.BLOCK_SCENE_MAX_STAGING_ENTRIES;
    }

    private static long maxStagingBytes() {
        long ov = maxStagingBytesForTest;
        return ov >= 0L ? ov : ClientVfxCodec.BLOCK_SCENE_MAX_STAGING_BYTES;
    }

    private static long allocSectionUidLocked() {
        return nextSectionUid++;
    }

    private static void removeStagingLocked(long key) {
        StagingUpload prev = STAGING.remove(key);
        if (prev != null) {
            totalStagingBytes = Math.max(0L, totalStagingBytes - prev.estBytes);
        }
    }

    private static void evictExpiredStagingLocked(long nowNanos) {
        if (STAGING.isEmpty()) return;
        Iterator<Map.Entry<Long, StagingUpload>> it = STAGING.entrySet().iterator();
        while (it.hasNext()) {
            StagingUpload s = it.next().getValue();
            if (nowNanos - s.lastTouchNanos > ClientVfxCodec.BLOCK_SCENE_STAGING_TTL_NANOS) {
                totalStagingBytes = Math.max(0L, totalStagingBytes - s.estBytes);
                it.remove();
            }
        }
    }

    private static final ArrayList<WorldBlockCmd> WORLD_BLOCKS = new ArrayList<>();
    private static final ArrayList<SceneDrawCmd> SCENE_DRAWS = new ArrayList<>();
    private static final ArrayList<UiSceneCmd> UI_SCENES = new ArrayList<>();
    private static final ConcurrentLinkedQueue<GpuBuffer> PENDING_CLOSE = new ConcurrentLinkedQueue<>();

    private static final RenderPipeline[] PIPELINES = new RenderPipeline[PIPELINE_COUNT];
    private static boolean warnedWorldFail;
    private static boolean warnedUiFail;
    private static boolean warnedGrayscaleFail;
    private static boolean warnedScreenshotFail;
    private static boolean warnedUiBeFail;
    private static boolean warnedBeTickFail;
    private static boolean warnedBeEventFail;
    private static int uiBeDrawnThisFrame;
    private static long clientTickCounter;
    private static volatile boolean sceneLevelCachePopulated;
    /** Duration (in client ticks) an event-triggered scene keeps ticking even without an active posed draw. */
    private static final long EVENT_TICK_GRACE_TICKS = 200L;

    /** Acquires the cached {@link Mc264SceneLevel} lazily so pure unit tests never trigger {@code Level.<clinit>}. */
    static Mc264SceneLevel acquireSceneLevel(ClientLevel level) {
        if (level == null) {
            return null;
        }
        sceneLevelCachePopulated = true;
        return Mc264SceneLevel.forClientLevel(level);
    }

    /**
     * Clears the cached {@link Mc264SceneLevel} and drops live {@link BlockEntity} instances across
     * all retained scenes (preserving stored NBT) so an old {@link ClientLevel} is never retained
     * across world swap or disconnect. Avoids {@code be.setLevel(null)} (which NPEs in
     * {@code BeaconBlockEntity.setLevel}).
     */
    static void clearSceneLevelCacheIfPopulated() {
        Mc264PosedSpaceRegistry.clearActiveClientSignEdit();
        if (sceneLevelCachePopulated) {
            sceneLevelCachePopulated = false;
            Mc264SceneLevel.clearCache();
            dropCachedBlockEntitiesPreserveNbt();
        }
    }

    /** Drops cached {@link BlockEntity} instances and snapshots while preserving stored {@code nbt}. */
    static void dropCachedBlockEntitiesPreserveNbt() {
        synchronized (LOCK) {
            for (RetainedScene sc : SCENES.values()) {
                if (sc.blockEntities != null && !sc.blockEntities.isEmpty()) {
                    for (SceneBeEntry e : sc.blockEntities.values()) {
                        e.cachedBe = null;
                        e.cachedRegs = null;
                        e.invalidateTicker();
                    }
                    sc.invalidateBeSnapshot();
                    sc.beRevision++;
                }
            }
        }
    }

    /** Safety bound in case a GPU backend drops a fenced screenshot task without invoking the callback. */
    static final long SCREENSHOT_IN_FLIGHT_TIMEOUT_NS = 30_000_000_000L;
    private static long nextSceneGeneration = 1L;
    private static long screenEpoch = 1L;
    private static Object lastGestureScreen;
    private static long lastGestureNanos;
    private static long lastGestureSeq;
    private static long consumedGestureSeq;
    private static long nextScreenshotToken = 1L;
    private static PendingScreenshot pendingScreenshot;
    private static long inFlightScreenshotToken;
    private static long inFlightSinceNanos;
    private static boolean hasLastScreenshot;
    private static long lastScreenshotAcceptedNanos;

    record PendingScreenshot(
        long token,
        int slot,
        int sceneId,
        long sceneGeneration,
        long sceneRevision,
        Object screen,
        long screenEpoch
    ) {}

    private Mc264BlockScene() {}

    record WorldBlockCmd(
        int slot,
        double x, double y, double z,
        int stateId,
        float sx, float sy, float sz,
        int tintRgba,
        float clipYMin, float clipYMax,
        int cullMask, int blockLight, int skyLight, int flags,
        int spaceIndex
    ) {}

    record SceneDrawCmd(
        int slot, int sceneId, int flags,
        double ox, double oy, double oz,
        float sx, float sy, float sz,
        float yawDeg, int tintRgba,
        int spaceIndex
    ) {}

    record UiSceneCmd(
        int slot, int sceneId, int flags,
        float rx, float ry, float rw, float rh,
        float yawDeg, float pitchDeg, float panX, float panY, float zoom,
        boolean explicitCam, float fovDeg,
        float cx, float cy, float cw, float ch,
        long screenshotToken
    ) {}

    private static final class StagingUpload {
        final int flags;
        final int total;
        final long estBytes;
        long lastTouchNanos;
        final short[] xs;
        final short[] ys;
        final short[] zs;
        final int[] stateIds;
        final int[] tints;
        int received;

        StagingUpload(int flags, int total, long nowNanos) {
            this.flags = flags;
            this.total = total;
            this.estBytes = (long) total * 14L;
            this.lastTouchNanos = nowNanos;
            this.xs = new short[total];
            this.ys = new short[total];
            this.zs = new short[total];
            this.stateIds = new int[total];
            this.tints = new int[total];
        }
    }

    /** Monotonic counter (guarded by {@link #LOCK}) so freed and reused scene IDs never collide on geometry revision. */
    private static long nextGeometryRevision = 1L;

    /**
     * Copy-on-write sparse-or-paletted {@code 16x16x16} voxel section with lazy tint overrides.
     *
     * <p>Sections holding {@code <= SPARSE_THRESHOLD} occupied blocks stay in sorted sparse arrays
     * so scattered edits avoid allocating dense {@code 4096}-cell buffers. Never touches Minecraft
     * registries ({@code Block.stateById}) so unit tests run cleanly without bootstrap. Once
     * {@link #freeze()} is called under {@link #LOCK}, the instance is immutable forever; any
     * further write clones it first via {@link #copy()}.
     */
    static final class SceneSection {
        static final int SIZE = 16;
        static final int VOL = 4096;
        static final int DEFAULT_TINT = 0xFFFFFFFF;
        static final int SPARSE_THRESHOLD = 64;
        private static final int BASE_OVERHEAD_BYTES = 64;
        private static final int COMPACT_MIN_PALETTE = 32;
        private static final int COMPACT_MAX_PALETTE_SOFT = VOL * 2;

        private long geomSectionUid;
        // Sparse mode (non-null iff sparse).
        private short[] sparseIdx;
        private int[] sparseState;
        private int[] sparseTint;
        // Dense / uniform mode (active iff sparseIdx == null).
        private int[] palette;
        private int paletteLen;
        private Int2IntOpenHashMap paletteLookup;
        private byte[] dataBytes;
        private short[] dataShorts;
        private int[] tints;
        private int count;
        private int invisibleCount;
        private int nonDefaultTintCount;
        private boolean frozen;

        SceneSection() {
            this.geomSectionUid = allocSectionUidLocked();
            this.sparseIdx = new short[4];
            this.sparseState = new int[4];
        }

        private SceneSection(
            long geomSectionUid,
            short[] sparseIdx, int[] sparseState, int[] sparseTint,
            int[] palette, int paletteLen, Int2IntOpenHashMap paletteLookup,
            byte[] dataBytes, short[] dataShorts, int[] tints,
            int count, int invisibleCount, int nonDefaultTintCount
        ) {
            this.geomSectionUid = geomSectionUid;
            this.sparseIdx = sparseIdx;
            this.sparseState = sparseState;
            this.sparseTint = sparseTint;
            this.palette = palette;
            this.paletteLen = paletteLen;
            this.paletteLookup = paletteLookup;
            this.dataBytes = dataBytes;
            this.dataShorts = dataShorts;
            this.tints = tints;
            this.count = count;
            this.invisibleCount = invisibleCount;
            this.nonDefaultTintCount = nonDefaultTintCount;
        }

        static int cellIndex(int lx, int ly, int lz) {
            return ((ly & 15) << 8) | ((lz & 15) << 4) | (lx & 15);
        }

        long geomSectionUid() { return geomSectionUid; }
        boolean isSparse() { return sparseIdx != null; }
        int sparseCount() { return count; }
        int sparseIndexAt(int i) { return sparseIdx[i]; }
        int sparseStateAt(int i) { return sparseState[i]; }
        int sparseTintAt(int i) { return sparseTint != null ? sparseTint[i] : DEFAULT_TINT; }
        short[] sparseIdxCopy() { return sparseIdx != null ? Arrays.copyOf(sparseIdx, count) : null; }
        int[] sparseStateCopy() { return sparseState != null ? Arrays.copyOf(sparseState, count) : null; }

        int count() { return count; }
        int invisibleCount() { return invisibleCount; }
        boolean isFullAndVisible() { return count == VOL && invisibleCount == 0; }
        boolean isUniform() { return sparseIdx == null && dataBytes == null && dataShorts == null && count == VOL && paletteLen == 2; }
        boolean hasTintOverrides() { return sparseIdx != null ? sparseTint != null : tints != null; }
        int paletteLen() { return sparseIdx != null ? 0 : paletteLen; }
        int paletteState(int pidx) { return palette[pidx]; }
        int[] paletteCopy() { return palette != null ? Arrays.copyOf(palette, paletteLen) : null; }
        byte[] dataBytesCopy() { return dataBytes != null ? dataBytes.clone() : null; }
        short[] dataShortsCopy() { return dataShorts != null ? dataShorts.clone() : null; }
        boolean isFrozen() { return frozen; }
        void freeze() { this.frozen = true; }

        int sectionBytes() {
            if (sparseIdx != null) {
                return BASE_OVERHEAD_BYTES
                    + sparseIdx.length * 2
                    + sparseState.length * 4
                    + (sparseTint != null ? sparseTint.length * 4 : 0);
            }
            return BASE_OVERHEAD_BYTES
                + palette.length * 4
                + (dataBytes != null ? VOL : 0)
                + (dataShorts != null ? VOL * 2 : 0)
                + (tints != null ? VOL * 4 : 0)
                + (paletteLookup != null ? paletteLookup.size() * 16 : 0);
        }

        SceneSection copy() {
            return new SceneSection(
                geomSectionUid,
                sparseIdx != null ? sparseIdx.clone() : null,
                sparseState != null ? sparseState.clone() : null,
                sparseTint != null ? sparseTint.clone() : null,
                palette != null ? palette.clone() : null,
                paletteLen,
                paletteLookup != null ? paletteLookup.clone() : null,
                dataBytes != null ? dataBytes.clone() : null,
                dataShorts != null ? dataShorts.clone() : null,
                tints != null ? tints.clone() : null,
                count,
                invisibleCount,
                nonDefaultTintCount
            );
        }

        private int findSparseSlot(int idx) {
            return Arrays.binarySearch(sparseIdx, 0, count, (short) idx);
        }

        int getPaletteIndex(int idx) {
            if (sparseIdx != null) return 0;
            if (dataBytes != null) return dataBytes[idx] & 0xFF;
            if (dataShorts != null) return dataShorts[idx] & 0xFFFF;
            return count == VOL && paletteLen >= 2 ? 1 : 0;
        }

        int getStateId(int idx) {
            if (sparseIdx != null) {
                int s = findSparseSlot(idx);
                return s >= 0 ? sparseState[s] : 0;
            }
            int pidx = getPaletteIndex(idx);
            return pidx == 0 ? 0 : palette[pidx];
        }

        int getStateIdLocal(int lx, int ly, int lz) {
            return getStateId(cellIndex(lx, ly, lz));
        }

        int getTint(int idx) {
            if (sparseIdx != null) {
                if (sparseTint == null) return DEFAULT_TINT;
                int s = findSparseSlot(idx);
                return s >= 0 ? sparseTint[s] : DEFAULT_TINT;
            }
            return tints != null ? tints[idx] : DEFAULT_TINT;
        }

        int getTintLocal(int lx, int ly, int lz) {
            return getTint(cellIndex(lx, ly, lz));
        }

        private void promoteSparseToDense() {
            if (sparseIdx == null) return;
            short[] sIdx = sparseIdx;
            int[] sState = sparseState;
            int[] sTint = sparseTint;
            int n = count;
            sparseIdx = null;
            sparseState = null;
            sparseTint = null;
            palette = new int[8];
            paletteLen = 1;
            paletteLookup = null;
            dataBytes = new byte[VOL];
            dataShorts = null;
            tints = null;
            if (sTint != null) {
                tints = new int[VOL];
                Arrays.fill(tints, DEFAULT_TINT);
            }
            for (int i = 0; i < n; i++) {
                int cell = sIdx[i];
                int p = internPalette(sState[i]);
                if (dataBytes != null) dataBytes[cell] = (byte) p;
                else dataShorts[cell] = (short) p;
                if (sTint != null && sTint[i] != DEFAULT_TINT) {
                    tints[cell] = sTint[i];
                }
            }
        }

        private void expandFromUniform() {
            if (sparseIdx != null || dataBytes != null || dataShorts != null) return;
            dataBytes = new byte[VOL];
            if (count == VOL && paletteLen >= 2) {
                Arrays.fill(dataBytes, (byte) 1);
            }
        }

        private void compactPalette() {
            if (sparseIdx != null) return;
            int[] remap = new int[paletteLen];
            Arrays.fill(remap, -1);
            remap[0] = 0;
            int[] nextPal = new int[Math.min(paletteLen, Math.max(4, Math.min(VOL + 1, count + 2)))];
            int nextLen = 1;
            for (int i = 0; i < VOL; i++) {
                int oldIdx = getPaletteIndex(i);
                if (oldIdx == 0) continue;
                int mapped = remap[oldIdx];
                if (mapped < 0) {
                    if (nextLen == nextPal.length) {
                        nextPal = Arrays.copyOf(nextPal, nextPal.length * 2);
                    }
                    mapped = nextLen++;
                    nextPal[mapped] = palette[oldIdx];
                    remap[oldIdx] = mapped;
                }
            }
            if (nextLen <= 256) {
                byte[] nb = new byte[VOL];
                for (int i = 0; i < VOL; i++) {
                    int oldIdx = getPaletteIndex(i);
                    if (oldIdx != 0) nb[i] = (byte) remap[oldIdx];
                }
                dataBytes = nb;
                dataShorts = null;
            } else {
                short[] ns = new short[VOL];
                for (int i = 0; i < VOL; i++) {
                    int oldIdx = getPaletteIndex(i);
                    if (oldIdx != 0) ns[i] = (short) remap[oldIdx];
                }
                dataShorts = ns;
                dataBytes = null;
            }
            palette = nextPal;
            paletteLen = nextLen;
            if (nextLen > 8) {
                Int2IntOpenHashMap map = new Int2IntOpenHashMap(nextLen);
                map.defaultReturnValue(-1);
                for (int p = 1; p < nextLen; p++) map.put(nextPal[p], p);
                paletteLookup = map;
            } else {
                paletteLookup = null;
            }
        }

        private int lookupPalette(int stateId) {
            if (paletteLookup != null) return paletteLookup.get(stateId);
            for (int p = 1; p < paletteLen; p++) {
                if (palette[p] == stateId) return p;
            }
            return -1;
        }

        private int internPalette(int stateId) {
            if (stateId == 0) return 0;
            int hit = lookupPalette(stateId);
            if (hit >= 0) return hit;
            if ((paletteLen >= COMPACT_MIN_PALETTE && paletteLen > count * 2 + 16)
                || paletteLen >= COMPACT_MAX_PALETTE_SOFT
                || paletteLen >= 65_535
                || (paletteLen == 256 && dataShorts == null)) {
                compactPalette();
                hit = lookupPalette(stateId);
                if (hit >= 0) return hit;
            }
            int idx = paletteLen;
            if (idx == palette.length) {
                palette = Arrays.copyOf(palette, Math.min(65_535, Math.max(4, palette.length * 2)));
            }
            if (idx == 256 && dataShorts == null) {
                expandFromUniform();
                short[] ns = new short[VOL];
                for (int i = 0; i < VOL; i++) {
                    ns[i] = (short) (dataBytes[i] & 0xFF);
                }
                dataShorts = ns;
                dataBytes = null;
            }
            palette[idx] = stateId;
            paletteLen = idx + 1;
            if (paletteLookup == null && paletteLen > 8) {
                paletteLookup = new Int2IntOpenHashMap(paletteLen * 2);
                paletteLookup.defaultReturnValue(-1);
                for (int p = 1; p < paletteLen; p++) {
                    paletteLookup.put(palette[p], p);
                }
            } else if (paletteLookup != null) {
                paletteLookup.put(stateId, idx);
            }
            return idx;
        }

        /** Writes {@code (stateId, tint)} at {@code idx}; throws if {@link #frozen}. */
        void setCell(int idx, int stateId, int tint) {
            if (frozen) {
                throw new IllegalStateException("SceneSection is frozen");
            }
            if (sparseIdx != null) {
                setCellSparse(idx, stateId, tint);
                return;
            }
            int oldPidx = getPaletteIndex(idx);
            int oldState = oldPidx == 0 ? 0 : palette[oldPidx];
            int oldTint = tints != null ? tints[idx] : DEFAULT_TINT;
            int effTint = stateId == 0 ? DEFAULT_TINT : tint;
            if (oldState == stateId && oldTint == effTint) {
                return;
            }
            boolean wasVis = oldState != 0 && (oldTint & 0xFF) != 0;
            boolean nowVis = stateId != 0 && (effTint & 0xFF) != 0;
            if (oldState != 0 && !wasVis) invisibleCount--;
            if (stateId != 0 && !nowVis) invisibleCount++;

            if (oldState != stateId) {
                geomSectionUid = allocSectionUidLocked();
                expandFromUniform();
                int newPidx = internPalette(stateId);
                if (dataBytes != null) dataBytes[idx] = (byte) newPidx;
                else dataShorts[idx] = (short) newPidx;
                if (oldState == 0) count++;
                else if (stateId == 0) count--;
                if (count == VOL && paletteLen == 2 && dataBytes != null) {
                    dataBytes = null;
                } else if (paletteLen >= COMPACT_MIN_PALETTE && paletteLen > count * 2 + 16) {
                    compactPalette();
                }
            }
            if (oldTint != effTint) {
                if (oldTint != DEFAULT_TINT) nonDefaultTintCount--;
                if (effTint != DEFAULT_TINT) {
                    nonDefaultTintCount++;
                    if (tints == null) {
                        tints = new int[VOL];
                        Arrays.fill(tints, DEFAULT_TINT);
                    }
                    tints[idx] = effTint;
                } else if (tints != null) {
                    if (nonDefaultTintCount <= 0) {
                        nonDefaultTintCount = 0;
                        tints = null;
                    } else {
                        tints[idx] = DEFAULT_TINT;
                    }
                }
            }
        }

        private void setCellSparse(int idx, int stateId, int tint) {
            int effTint = stateId == 0 ? DEFAULT_TINT : tint;
            int pos = findSparseSlot(idx);
            if (pos >= 0) {
                int oldState = sparseState[pos];
                int oldTint = sparseTint != null ? sparseTint[pos] : DEFAULT_TINT;
                if (oldState == stateId && oldTint == effTint) return;
                boolean wasVis = (oldTint & 0xFF) != 0;
                if (stateId == 0) {
                    if (!wasVis) invisibleCount--;
                    if (oldTint != DEFAULT_TINT) nonDefaultTintCount--;
                    int tail = count - pos - 1;
                    if (tail > 0) {
                        System.arraycopy(sparseIdx, pos + 1, sparseIdx, pos, tail);
                        System.arraycopy(sparseState, pos + 1, sparseState, pos, tail);
                        if (sparseTint != null) System.arraycopy(sparseTint, pos + 1, sparseTint, pos, tail);
                    }
                    count--;
                    geomSectionUid = allocSectionUidLocked();
                    if (nonDefaultTintCount <= 0) {
                        nonDefaultTintCount = 0;
                        sparseTint = null;
                    }
                    return;
                }
                boolean nowVis = (effTint & 0xFF) != 0;
                if (!wasVis && nowVis) invisibleCount--;
                else if (wasVis && !nowVis) invisibleCount++;
                if (oldState != stateId) {
                    sparseState[pos] = stateId;
                    geomSectionUid = allocSectionUidLocked();
                }
                if (oldTint != effTint) {
                    if (oldTint != DEFAULT_TINT) nonDefaultTintCount--;
                    if (effTint != DEFAULT_TINT) {
                        nonDefaultTintCount++;
                        if (sparseTint == null) {
                            sparseTint = new int[sparseIdx.length];
                            Arrays.fill(sparseTint, DEFAULT_TINT);
                        }
                        sparseTint[pos] = effTint;
                    } else if (sparseTint != null) {
                        if (nonDefaultTintCount <= 0) {
                            nonDefaultTintCount = 0;
                            sparseTint = null;
                        } else {
                            sparseTint[pos] = DEFAULT_TINT;
                        }
                    }
                }
                return;
            }
            if (stateId == 0) return;
            if (count >= SPARSE_THRESHOLD) {
                promoteSparseToDense();
                setCell(idx, stateId, effTint);
                return;
            }
            int ins = -pos - 1;
            if (count == sparseIdx.length) {
                int nc = Math.min(SPARSE_THRESHOLD, Math.max(4, sparseIdx.length * 2));
                sparseIdx = Arrays.copyOf(sparseIdx, nc);
                sparseState = Arrays.copyOf(sparseState, nc);
                if (sparseTint != null) {
                    int oldLen = sparseTint.length;
                    sparseTint = Arrays.copyOf(sparseTint, nc);
                    Arrays.fill(sparseTint, oldLen, nc, DEFAULT_TINT);
                }
            }
            int tail = count - ins;
            if (tail > 0) {
                System.arraycopy(sparseIdx, ins, sparseIdx, ins + 1, tail);
                System.arraycopy(sparseState, ins, sparseState, ins + 1, tail);
                if (sparseTint != null) System.arraycopy(sparseTint, ins, sparseTint, ins + 1, tail);
            }
            sparseIdx[ins] = (short) idx;
            sparseState[ins] = stateId;
            if (effTint != DEFAULT_TINT) {
                nonDefaultTintCount++;
                if (sparseTint == null) {
                    sparseTint = new int[sparseIdx.length];
                    Arrays.fill(sparseTint, DEFAULT_TINT);
                }
                sparseTint[ins] = effTint;
            } else if (sparseTint != null) {
                sparseTint[ins] = DEFAULT_TINT;
            }
            if ((effTint & 0xFF) == 0) invisibleCount++;
            count++;
            geomSectionUid = allocSectionUidLocked();
        }
    }

    static final class RetainedScene {
        final int slot;
        final int sceneId;
        long generation = nextSceneGeneration++;
        int flags;
        int count;
        Long2ObjectOpenHashMap<SceneSection> sections = new Long2ObjectOpenHashMap<>();
        long sectionBytes;
        int minX;
        int minY;
        int minZ;
        int maxX;
        int maxY;
        int maxZ;
        int minXCount;
        int minYCount;
        int minZCount;
        int maxXCount;
        int maxYCount;
        int maxZCount;
        int boundsRecomputeCount;
        boolean hasBounds;

        boolean dirty = true;
        long revision;
        long geometryRevision;
        boolean allSectionsDirty = true;
        final LongOpenHashSet dirtySections = new LongOpenHashSet();
        boolean posedAllDirty = true;
        final LongOpenHashSet posedDirtySections = new LongOpenHashSet();
        /** Revision at the last {@link #pollPosedDelta}, or {@code -1} when a full copy is required. */
        long pendingDeltaBaseRevision = -1L;
        /** Coalesced {@code posKey -> (stateId << 32) | tint} edits since {@link #pendingDeltaBaseRevision}. */
        Long2LongOpenHashMap pendingBlockEdits;
        boolean hasHome;
        int homeX;
        int homeY;
        int homeZ;
        Long2ObjectOpenHashMap<SceneBeEntry> blockEntities;
        boolean beIndexBuilt;
        int totalBeCount;
        long beRevision = 1L;
        SceneBeSnapshot cachedBeSnapshot;
        HolderGetter.Provider cachedBeRegs;
        long cachedBeRev = -1L;
        long cachedBeSceneRev = -1L;
        boolean cachedBeHasHome;
        int cachedBeHomeX;
        int cachedBeHomeY;
        int cachedBeHomeZ;
        long lastTickedClientTick;
        long eventTickUntilClientTick;
        BlockStateModelSet bakedModelSet;
        FluidStateModelSet bakedFluidSet;
        ClientLevel bakedLevel;
        final GpuBuffer[] vbos = new GpuBuffer[LAYER_COUNT];
        final int[] indexCounts = new int[LAYER_COUNT];

        RetainedScene(int slot, int sceneId) {
            this.slot = slot;
            this.sceneId = sceneId;
        }

        void invalidateBeSnapshot() {
            this.cachedBeSnapshot = null;
            this.cachedBeRegs = null;
        }

        int getStateId(int x, int y, int z) {
            if (x < Short.MIN_VALUE || x > Short.MAX_VALUE
                || y < Short.MIN_VALUE || y > Short.MAX_VALUE
                || z < Short.MIN_VALUE || z > Short.MAX_VALUE) {
                return 0;
            }
            SceneSection sec = sections.get(packSectionKey(x >> 4, y >> 4, z >> 4));
            return sec != null ? sec.getStateIdLocal(x & 15, y & 15, z & 15) : 0;
        }

        int getTint(int x, int y, int z) {
            if (x < Short.MIN_VALUE || x > Short.MAX_VALUE
                || y < Short.MIN_VALUE || y > Short.MAX_VALUE
                || z < Short.MIN_VALUE || z > Short.MAX_VALUE) {
                return 0;
            }
            SceneSection sec = sections.get(packSectionKey(x >> 4, y >> 4, z >> 4));
            if (sec == null) return 0;
            int idx = SceneSection.cellIndex(x & 15, y & 15, z & 15);
            return sec.getStateId(idx) != 0 ? sec.getTint(idx) : 0;
        }

        Long2ObjectOpenHashMap<SceneSection> freezeSectionSnapshot() {
            if (sections.isEmpty()) return new Long2ObjectOpenHashMap<>(0);
            ObjectIterator<SceneSection> it = sections.values().iterator();
            while (it.hasNext()) {
                it.next().freeze();
            }
            return sections.clone();
        }

        /** Transactionally replaces all scene sections; returns {@code false} without mutating on cap overflow. */
        boolean setData(int flags, int inCount, short[] xs, short[] ys, short[] zs, int[] stateIds, int[] tints) {
            int oldCount = this.count;
            int oldSecCount = this.sections.size();
            long oldBytes = this.sectionBytes;
            long availBytes = maxTotalSectionBytes() - Math.max(0L, totalSectionBytes - oldBytes);
            int availSecs = Math.min(maxSectionsPerScene(),
                ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_SECTIONS - Math.max(0, totalSections - oldSecCount));
            long availBlocks = Math.min(
                (long) ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS,
                (long) ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_BLOCKS - Math.max(0L, totalBlocks - oldCount));
            if (inCount > 0 && (availBytes < 0L || availSecs < 0 || availBlocks < 0L)) {
                return false;
            }

            Long2ObjectOpenHashMap<SceneSection> nextSecs = new Long2ObjectOpenHashMap<>();
            int nextCount = 0;
            long nextBytes = 0L;
            long lastSecKey = Long.MIN_VALUE;
            SceneSection curSec = null;
            long curPrevBytes = 0L;
            for (int i = 0; i < inCount; i++) {
                int sid = stateIds[i];
                if (sid == 0) continue;
                int x = xs[i];
                int y = ys[i];
                int z = zs[i];
                long sk = packSectionKey(x >> 4, y >> 4, z >> 4);
                if (sk != lastSecKey) {
                    if (curSec != null) {
                        nextBytes += curSec.sectionBytes() - curPrevBytes;
                        if (nextBytes > availBytes) return false;
                    }
                    lastSecKey = sk;
                    curSec = nextSecs.get(sk);
                    if (curSec == null) {
                        if (nextSecs.size() >= availSecs) return false;
                        curSec = new SceneSection();
                        nextSecs.put(sk, curSec);
                        curPrevBytes = 0L;
                    } else {
                        curPrevBytes = curSec.sectionBytes();
                    }
                } else if (curSec == null) {
                    if (nextSecs.size() >= availSecs) return false;
                    curSec = new SceneSection();
                    nextSecs.put(sk, curSec);
                    curPrevBytes = 0L;
                }
                int idx = SceneSection.cellIndex(x & 15, y & 15, z & 15);
                int prevSt = curSec.getStateId(idx);
                if (prevSt == 0) {
                    if (nextCount + 1L > availBlocks) return false;
                    nextCount++;
                }
                curSec.setCell(idx, sid, tints[i]);
            }
            if (curSec != null) {
                nextBytes += curSec.sectionBytes() - curPrevBytes;
                if (nextBytes > availBytes) return false;
            }

            // Commit transactionally after all caps passed.
            Long2ObjectOpenHashMap<SceneSection> oldMap = this.sections;
            this.sections = nextSecs;
            oldMap.clear();
            oldMap.trim();
            totalSections = Math.max(0, totalSections - oldSecCount) + nextSecs.size();
            totalSectionBytes = Math.max(0L, totalSectionBytes - oldBytes) + nextBytes;
            totalBlocks = Math.max(0L, totalBlocks - oldCount) + nextCount;
            this.sectionBytes = nextBytes;
            this.count = nextCount;
            this.flags = flags;
            this.beIndexBuilt = false;
            this.totalBeCount = 0;
            invalidateBeSnapshot();
            this.beRevision++;
            this.dirtySections.clear();
            this.allSectionsDirty = true;
            this.posedDirtySections.clear();
            this.posedAllDirty = true;
            invalidatePendingDelta();
            this.revision++;
            this.geometryRevision = nextGeometryRevision++;
            recomputeBounds();
            enqueueGpuClose();
            this.dirty = true;
            return true;
        }

        /** Transactionally appends non-zero blocks (never deleting existing cells); returns {@code false} without mutating on overflow. */
        boolean appendData(int flags, int addCount, short[] addXs, short[] addYs, short[] addZs, int[] addStateIds, int[] addTints) {
            int oldCount = this.count;
            int oldSecCount = this.sections.size();
            long oldBytes = this.sectionBytes;
            long availBytes = maxTotalSectionBytes() - Math.max(0L, totalSectionBytes - oldBytes);
            int availSecs = Math.min(maxSectionsPerScene(),
                ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_SECTIONS - Math.max(0, totalSections - oldSecCount));
            long availBlocks = Math.min(
                (long) ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS,
                (long) ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_BLOCKS - Math.max(0L, totalBlocks - oldCount));

            ObjectIterator<SceneSection> fit = this.sections.values().iterator();
            while (fit.hasNext()) fit.next().freeze();
            Long2ObjectOpenHashMap<SceneSection> nextSecs = this.sections.clone();
            int nextCount = oldCount;
            long nextBytes = oldBytes;
            boolean geomChanged = false;
            boolean anyChanged = false;
            LongOpenHashSet touchedPosed = this.posedAllDirty ? null : new LongOpenHashSet();
            long lastSecKey = Long.MIN_VALUE;
            SceneSection curSec = null;
            long curPrevBytes = 0L;
            for (int i = 0; i < addCount; i++) {
                int sid = addStateIds[i];
                if (sid == 0) continue;
                int tint = addTints[i];
                int x = addXs[i];
                int y = addYs[i];
                int z = addZs[i];
                long sk = packSectionKey(x >> 4, y >> 4, z >> 4);
                if (sk != lastSecKey) {
                    if (curSec != null) {
                        nextBytes += curSec.sectionBytes() - curPrevBytes;
                        if (nextBytes > availBytes) return false;
                        curPrevBytes = curSec.sectionBytes();
                    }
                    lastSecKey = sk;
                    curSec = nextSecs.get(sk);
                    if (curSec == null) {
                        if (nextSecs.size() >= availSecs) return false;
                        curSec = new SceneSection();
                        nextSecs.put(sk, curSec);
                        curPrevBytes = 0L;
                    } else {
                        curPrevBytes = curSec.sectionBytes();
                    }
                } else if (curSec == null) {
                    if (nextSecs.size() >= availSecs) return false;
                    curSec = new SceneSection();
                    nextSecs.put(sk, curSec);
                    curPrevBytes = 0L;
                }
                int idx = SceneSection.cellIndex(x & 15, y & 15, z & 15);
                int prevSt = curSec.getStateId(idx);
                int prevTint = curSec.getTint(idx);
                if (prevSt == sid && prevTint == tint) continue;
                if (curSec.isFrozen()) {
                    curSec = curSec.copy();
                    nextSecs.put(sk, curSec);
                }
                if (prevSt == 0) {
                    if (nextCount + 1L > availBlocks) return false;
                    nextCount++;
                }
                curSec.setCell(idx, sid, tint);
                if (prevSt != sid) geomChanged = true;
                if (touchedPosed != null) {
                    markSectionAndNeighbors(touchedPosed, x, y, z);
                }
                anyChanged = true;
            }
            if (curSec != null) {
                nextBytes += curSec.sectionBytes() - curPrevBytes;
                if (nextBytes > availBytes) return false;
            }
            if (nextBytes > availBytes || nextSecs.size() > availSecs || nextCount > availBlocks) {
                return false;
            }

            boolean flagsChanged = this.flags != flags;
            this.sections = nextSecs;
            totalSections = Math.max(0, totalSections - oldSecCount) + nextSecs.size();
            totalSectionBytes = Math.max(0L, totalSectionBytes - oldBytes) + nextBytes;
            totalBlocks = Math.max(0L, totalBlocks - oldCount) + nextCount;
            this.sectionBytes = nextBytes;
            this.count = nextCount;
            this.flags = flags;
            if (anyChanged) {
                recomputeBounds();
                if (geomChanged) {
                    this.beIndexBuilt = false;
                    invalidateBeSnapshot();
                    this.beRevision++;
                }
            }
            if (flagsChanged) {
                this.posedDirtySections.clear();
                this.posedAllDirty = true;
            } else if (touchedPosed != null && !touchedPosed.isEmpty()) {
                this.posedDirtySections.addAll(touchedPosed);
            }
            this.dirtySections.clear();
            this.allSectionsDirty = true;
            invalidatePendingDelta();
            this.revision++;
            if (geomChanged || addCount > 0) this.geometryRevision = nextGeometryRevision++;
            enqueueGpuClose();
            this.dirty = true;
            return true;
        }

        /** Decrements extreme-plane occupancy counts for a removed/hidden visible block; returns true if any face emptied. */
        boolean shrinkBoundsOnRemove(int x, int y, int z) {
            if (!hasBounds) return false;
            boolean exhausted = false;
            if (x == minX && --minXCount <= 0) exhausted = true;
            if (x + 1 == maxX && --maxXCount <= 0) exhausted = true;
            if (y == minY && --minYCount <= 0) exhausted = true;
            if (y + 1 == maxY && --maxYCount <= 0) exhausted = true;
            if (z == minZ && --minZCount <= 0) exhausted = true;
            if (z + 1 == maxZ && --maxZCount <= 0) exhausted = true;
            return exhausted;
        }

        /** Records a newly visible block in the bounds and extreme-plane occupancy counts. */
        void expandBounds(int x, int y, int z) {
            if (!hasBounds) {
                minX = x;
                minY = y;
                minZ = z;
                maxX = x + 1;
                maxY = y + 1;
                maxZ = z + 1;
                minXCount = minYCount = minZCount = maxXCount = maxYCount = maxZCount = 1;
                hasBounds = true;
                return;
            }
            if (x < minX) { minX = x; minXCount = 1; } else if (x == minX) { minXCount++; }
            if (x + 1 > maxX) { maxX = x + 1; maxXCount = 1; } else if (x + 1 == maxX) { maxXCount++; }
            if (y < minY) { minY = y; minYCount = 1; } else if (y == minY) { minYCount++; }
            if (y + 1 > maxY) { maxY = y + 1; maxYCount = 1; } else if (y + 1 == maxY) { maxYCount++; }
            if (z < minZ) { minZ = z; minZCount = 1; } else if (z == minZ) { minZCount++; }
            if (z + 1 > maxZ) { maxZ = z + 1; maxZCount = 1; } else if (z + 1 == maxZ) { maxZCount++; }
        }

        void invalidatePendingDelta() {
            this.pendingDeltaBaseRevision = -1L;
            if (this.pendingBlockEdits != null) {
                this.pendingBlockEdits.clear();
            }
        }

        void recordPendingEdit(long posKey, int stateId, int tint) {
            if (allSectionsDirty || pendingDeltaBaseRevision < 0L) return;
            int cap = Math.max(256, count >> 2);
            if (pendingBlockEdits == null) {
                pendingBlockEdits = new Long2LongOpenHashMap(16);
            } else if (pendingBlockEdits.size() >= cap && !pendingBlockEdits.containsKey(posKey)) {
                invalidatePendingDelta();
                return;
            }
            pendingBlockEdits.put(posKey, (((long) stateId) << 32) | (tint & 0xFFFFFFFFL));
        }

        /** Marks the containing 16x16x16 section and any 6-neighbor section when on a 0/15 boundary. */
        void markSectionDirtyForBlock(int x, int y, int z) {
            if (!allSectionsDirty) {
                int sx = x >> 4;
                int sy = y >> 4;
                int sz = z >> 4;
                dirtySections.add(packSectionKey(sx, sy, sz));
                int lx = x & 15;
                int ly = y & 15;
                int lz = z & 15;
                if (lx == 0) dirtySections.add(packSectionKey(sx - 1, sy, sz));
                else if (lx == 15) dirtySections.add(packSectionKey(sx + 1, sy, sz));
                if (ly == 0) dirtySections.add(packSectionKey(sx, sy - 1, sz));
                else if (ly == 15) dirtySections.add(packSectionKey(sx, sy + 1, sz));
                if (lz == 0) dirtySections.add(packSectionKey(sx, sy, sz - 1));
                else if (lz == 15) dirtySections.add(packSectionKey(sx, sy, sz + 1));
            }
            markPosedSectionDirtyForBlock(x, y, z);
        }

        void markPosedSectionDirtyForBlock(int x, int y, int z) {
            if (posedAllDirty) return;
            int sx = x >> 4;
            int sy = y >> 4;
            int sz = z >> 4;
            posedDirtySections.add(packSectionKey(sx, sy, sz));
            int lx = x & 15;
            int ly = y & 15;
            int lz = z & 15;
            if (lx == 0) posedDirtySections.add(packSectionKey(sx - 1, sy, sz));
            else if (lx == 15) posedDirtySections.add(packSectionKey(sx + 1, sy, sz));
            if (ly == 0) posedDirtySections.add(packSectionKey(sx, sy - 1, sz));
            else if (ly == 15) posedDirtySections.add(packSectionKey(sx, sy + 1, sz));
            if (lz == 0) posedDirtySections.add(packSectionKey(sx, sy, sz - 1));
            else if (lz == 15) posedDirtySections.add(packSectionKey(sx, sy, sz + 1));
        }

        private static void markSectionAndNeighbors(LongOpenHashSet dst, int x, int y, int z) {
            int sx = x >> 4;
            int sy = y >> 4;
            int sz = z >> 4;
            dst.add(packSectionKey(sx, sy, sz));
            int lx = x & 15;
            int ly = y & 15;
            int lz = z & 15;
            if (lx == 0) dst.add(packSectionKey(sx - 1, sy, sz));
            else if (lx == 15) dst.add(packSectionKey(sx + 1, sy, sz));
            if (ly == 0) dst.add(packSectionKey(sx, sy - 1, sz));
            else if (ly == 15) dst.add(packSectionKey(sx, sy + 1, sz));
            if (lz == 0) dst.add(packSectionKey(sx, sy, sz - 1));
            else if (lz == 15) dst.add(packSectionKey(sx, sy, sz + 1));
        }

        void recomputeBounds() {
            this.boundsRecomputeCount++;
            boolean anySec = false;
            int sMinX = 0, sMinY = 0, sMinZ = 0, sMaxX = 0, sMaxY = 0, sMaxZ = 0;
            ObjectIterator<Long2ObjectMap.Entry<SceneSection>> pit = sections.long2ObjectEntrySet().fastIterator();
            while (pit.hasNext()) {
                Long2ObjectMap.Entry<SceneSection> e = pit.next();
                SceneSection sec = e.getValue();
                if (sec.count() == 0 || sec.invisibleCount() >= sec.count()) continue;
                long sk = e.getLongKey();
                int sx = unpackSectionX(sk);
                int sy = unpackSectionY(sk);
                int sz = unpackSectionZ(sk);
                if (!anySec) {
                    sMinX = sMaxX = sx;
                    sMinY = sMaxY = sy;
                    sMinZ = sMaxZ = sz;
                    anySec = true;
                } else {
                    if (sx < sMinX) sMinX = sx;
                    if (sx > sMaxX) sMaxX = sx;
                    if (sy < sMinY) sMinY = sy;
                    if (sy > sMaxY) sMaxY = sy;
                    if (sz < sMinZ) sMinZ = sz;
                    if (sz > sMaxZ) sMaxZ = sz;
                }
            }
            if (!anySec) {
                this.hasBounds = false;
                this.minX = this.minY = this.minZ = this.maxX = this.maxY = this.maxZ = 0;
                this.minXCount = this.minYCount = this.minZCount = this.maxXCount = this.maxYCount = this.maxZCount = 0;
                return;
            }
            boolean any = false;
            int x0 = 0, y0 = 0, z0 = 0, x1 = 0, y1 = 0, z1 = 0;
            int cx0 = 0, cy0 = 0, cz0 = 0, cx1 = 0, cy1 = 0, cz1 = 0;
            ObjectIterator<Long2ObjectMap.Entry<SceneSection>> it = sections.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                Long2ObjectMap.Entry<SceneSection> e = it.next();
                SceneSection sec = e.getValue();
                if (sec.count() == 0 || sec.invisibleCount() >= sec.count()) continue;
                long sk = e.getLongKey();
                int sx = unpackSectionX(sk);
                int sy = unpackSectionY(sk);
                int sz = unpackSectionZ(sk);
                // Interior sections cannot contribute to any extreme face plane.
                if (sx > sMinX && sx < sMaxX && sy > sMinY && sy < sMaxY && sz > sMinZ && sz < sMaxZ) {
                    continue;
                }
                int bx = sx << 4;
                int by = sy << 4;
                int bz = sz << 4;
                if (sec.isUniform() && sec.invisibleCount() == 0) {
                    int ux0 = bx, uy0 = by, uz0 = bz;
                    int ux1 = bx + 15, uy1 = by + 15, uz1 = bz + 15;
                    if (!any) {
                        x0 = ux0; x1 = ux1; y0 = uy0; y1 = uy1; z0 = uz0; z1 = uz1;
                        cx0 = cx1 = cy0 = cy1 = cz0 = cz1 = 256;
                        any = true;
                    } else {
                        if (ux0 < x0) { x0 = ux0; cx0 = 256; } else if (ux0 == x0) { cx0 += 256; }
                        if (ux1 > x1) { x1 = ux1; cx1 = 256; } else if (ux1 == x1) { cx1 += 256; }
                        if (uy0 < y0) { y0 = uy0; cy0 = 256; } else if (uy0 == y0) { cy0 += 256; }
                        if (uy1 > y1) { y1 = uy1; cy1 = 256; } else if (uy1 == y1) { cy1 += 256; }
                        if (uz0 < z0) { z0 = uz0; cz0 = 256; } else if (uz0 == z0) { cz0 += 256; }
                        if (uz1 > z1) { z1 = uz1; cz1 = 256; } else if (uz1 == z1) { cz1 += 256; }
                    }
                    continue;
                }
                if (sec.isSparse()) {
                    for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                        if ((sec.sparseTintAt(si) & 0xFF) == 0) continue;
                        int idx = sec.sparseIndexAt(si);
                        int x = bx + (idx & 15);
                        int z = bz + ((idx >>> 4) & 15);
                        int y = by + (idx >>> 8);
                        if (!any) {
                            x0 = x1 = x; y0 = y1 = y; z0 = z1 = z;
                            cx0 = cx1 = cy0 = cy1 = cz0 = cz1 = 1;
                            any = true;
                        } else {
                            if (x < x0) { x0 = x; cx0 = 1; } else if (x == x0) { cx0++; }
                            if (x > x1) { x1 = x; cx1 = 1; } else if (x == x1) { cx1++; }
                            if (y < y0) { y0 = y; cy0 = 1; } else if (y == y0) { cy0++; }
                            if (y > y1) { y1 = y; cy1 = 1; } else if (y == y1) { cy1++; }
                            if (z < z0) { z0 = z; cz0 = 1; } else if (z == z0) { cz0++; }
                            if (z > z1) { z1 = z; cz1 = 1; } else if (z == z1) { cz1++; }
                        }
                    }
                    continue;
                }
                for (int idx = 0; idx < SceneSection.VOL; idx++) {
                    if (sec.getStateId(idx) == 0 || (sec.getTint(idx) & 0xFF) == 0) continue;
                    int x = bx + (idx & 15);
                    int z = bz + ((idx >>> 4) & 15);
                    int y = by + (idx >>> 8);
                    if (!any) {
                        x0 = x1 = x;
                        y0 = y1 = y;
                        z0 = z1 = z;
                        cx0 = cx1 = cy0 = cy1 = cz0 = cz1 = 1;
                        any = true;
                    } else {
                        if (x < x0) { x0 = x; cx0 = 1; } else if (x == x0) { cx0++; }
                        if (x > x1) { x1 = x; cx1 = 1; } else if (x == x1) { cx1++; }
                        if (y < y0) { y0 = y; cy0 = 1; } else if (y == y0) { cy0++; }
                        if (y > y1) { y1 = y; cy1 = 1; } else if (y == y1) { cy1++; }
                        if (z < z0) { z0 = z; cz0 = 1; } else if (z == z0) { cz0++; }
                        if (z > z1) { z1 = z; cz1 = 1; } else if (z == z1) { cz1++; }
                    }
                }
            }
            this.hasBounds = any;
            this.minX = x0;
            this.minY = y0;
            this.minZ = z0;
            this.maxX = x1 + 1;
            this.maxY = y1 + 1;
            this.maxZ = z1 + 1;
            this.minXCount = cx0;
            this.minYCount = cy0;
            this.minZCount = cz0;
            this.maxXCount = cx1;
            this.maxYCount = cy1;
            this.maxZCount = cz1;
        }

        void materializeArrays(short[] outXs, short[] outYs, short[] outZs, int[] outStates, int[] outTints) {
            int dst = 0;
            ObjectIterator<Long2ObjectMap.Entry<SceneSection>> it = sections.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                Long2ObjectMap.Entry<SceneSection> e = it.next();
                SceneSection sec = e.getValue();
                if (sec.count() == 0) continue;
                long sk = e.getLongKey();
                int bx = unpackSectionX(sk) << 4;
                int by = unpackSectionY(sk) << 4;
                int bz = unpackSectionZ(sk) << 4;
                if (sec.isSparse()) {
                    for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                        int idx = sec.sparseIndexAt(si);
                        outXs[dst] = (short) (bx + (idx & 15));
                        outYs[dst] = (short) (by + (idx >>> 8));
                        outZs[dst] = (short) (bz + ((idx >>> 4) & 15));
                        outStates[dst] = sec.sparseStateAt(si);
                        if (outTints != null) outTints[dst] = sec.sparseTintAt(si);
                        dst++;
                    }
                    continue;
                }
                for (int idx = 0; idx < SceneSection.VOL; idx++) {
                    int sid = sec.getStateId(idx);
                    if (sid == 0) continue;
                    outXs[dst] = (short) (bx + (idx & 15));
                    outYs[dst] = (short) (by + (idx >>> 8));
                    outZs[dst] = (short) (bz + ((idx >>> 4) & 15));
                    outStates[dst] = sid;
                    if (outTints != null) outTints[dst] = sec.getTint(idx);
                    dst++;
                }
            }
        }

        float centerX() { return hasBounds ? (minX + maxX) * 0.5f : 0.0f; }
        float centerY() { return hasBounds ? (minY + maxY) * 0.5f : 0.0f; }
        float centerZ() { return hasBounds ? (minZ + maxZ) * 0.5f : 0.0f; }

        float boundingRadius() {
            if (!hasBounds) return 0.5f;
            float dx = (maxX - minX) * 0.5f;
            float dy = (maxY - minY) * 0.5f;
            float dz = (maxZ - minZ) * 0.5f;
            return Math.max(0.5f, (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
        }

        int maxIndexCount() {
            return Math.max(indexCounts[0], Math.max(indexCounts[1], indexCounts[2]));
        }

        void enqueueGpuClose() {
            for (int i = 0; i < LAYER_COUNT; i++) {
                GpuBuffer b = vbos[i];
                if (b != null) {
                    vbos[i] = null;
                    PENDING_CLOSE.add(b);
                }
                indexCounts[i] = 0;
            }
            bakedModelSet = null;
            bakedFluidSet = null;
            bakedLevel = null;
        }
    }

    static long sceneKey(int slot, int sceneId) {
        return (((long) slot) << 32) | (sceneId & 0xFFFF_FFFFL);
    }

    /** Packs signed 16-bit scene-local block coordinates into a collision-free 48-bit key. */
    static long packLocalPos(int x, int y, int z) {
        return (((long) (x & 0xFFFF)) << 32) | (((long) (y & 0xFFFF)) << 16) | (z & 0xFFFFL);
    }

    /** Packs signed 16-bit scene-local 16x16x16 section coordinates (valid for {@code -2049..2048}). */
    static long packSectionKey(int sx, int sy, int sz) {
        return (((long) (sx & 0xFFFF)) << 32) | (((long) (sy & 0xFFFF)) << 16) | (sz & 0xFFFFL);
    }

    static int unpackSectionX(long key) { return (short) (key >>> 32); }
    static int unpackSectionY(long key) { return (short) (key >>> 16); }
    static int unpackSectionZ(long key) { return (short) key; }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (out == null || outCap < 1) return -1;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static int replyU32(byte[] out, int outCap, int val) {
        if (out == null || outCap < 4) return -1;
        HostCallCodec.putLe32(out, 0, val);
        return 4;
    }

    static int handleSyncCall(Minecraft mc, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (mc == null || !mc.isSameThread()) {
            return (op == ClientVfxCodec.SYNC_OP_WORLD_BLOCK_DRAW
                    || op == ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED)
                ? replyU32(out, outCap, 0)
                : replyBool(out, outCap, false);
        }
        if (op == ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED) {
            return Mc264PosedBlockScene.syncDrawPosed(mc, in, inLen, out, outCap);
        }
        if (op == ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY) {
            HolderGetter.Provider regs = mc.level != null ? mc.level.registryAccess() : null;
            return syncBlockSceneBlockEntity(regs, in, inLen, out, outCap);
        }
        if (op == ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT) {
            return syncBlockSceneBlockEvent(mc, in, inLen, out, outCap);
        }
        if (op == ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE) {
            Object scr = mc.gui != null ? mc.gui.screen() : null;
            return syncUiBlockScene(MarrowScreen.isInstance(scr) ? scr : null, in, inLen, out, outCap, System.nanoTime());
        }
        return handleSyncCallUncheckedThread(op, in, inLen, out, outCap);
    }

    /** Thread-check-free entry point shared with {@code Mc264BlockSceneTest} (no MC bootstrap needed). */
    static int handleSyncCallUncheckedThread(int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case ClientVfxCodec.SYNC_OP_WORLD_BLOCK_DRAW -> syncWorldBlockDraw(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT -> syncBlockSceneUpsert(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW -> syncBlockSceneDraw(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_FREE -> syncBlockSceneFree(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE -> syncUiBlockScene(null, in, inLen, out, outCap, System.nanoTime());
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED -> Mc264PosedBlockScene.syncDrawPosed(null, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_HOME -> syncBlockSceneHome(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY -> syncBlockSceneBlockEntity(null, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT -> syncBlockSceneBlockEvent(null, in, inLen, out, outCap);
            default -> -1;
        };
    }

    /** One block entity entry inside a {@link RetainedScene}. */
    static final class SceneBeEntry {
        final short x;
        final short y;
        final short z;
        int stateId;
        BlockState state;
        BlockEntityType<?> type;
        CompoundTag nbt;
        BlockEntity cachedBe;
        HolderGetter.Provider cachedRegs;
        BlockEntityTicker<?> cachedTicker;
        int cachedTickerStateId = Integer.MIN_VALUE;
        boolean tickerResolved;

        SceneBeEntry(short x, short y, short z, int stateId, BlockState state, BlockEntityType<?> type, BlockEntity be) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.stateId = stateId;
            this.state = state;
            this.type = type;
            this.cachedBe = be;
        }

        void invalidateTicker() {
            this.cachedTicker = null;
            this.cachedTickerStateId = Integer.MIN_VALUE;
            this.tickerResolved = false;
        }
    }

    /** Immutable per-frame snapshot item for rendering or ticking one scene block entity. */
    record SceneBeItem(short x, short y, short z, BlockEntityType<?> type, BlockEntity be, SceneBeEntry entry) {}

    /** Immutable per-frame snapshot of a scene's block entities, baking home, and frozen scene view. */
    record SceneBeSnapshot(
        boolean hasHome,
        int homeX,
        int homeY,
        int homeZ,
        boolean hasBounds,
        int maxY,
        Long2ObjectOpenHashMap<SceneSection> frozenSections,
        Long2ObjectOpenHashMap<SceneBeEntry> beMap,
        SceneBeItem[] entries
    ) {}

    /**
     * Strictly parses uncompressed named-root binary NBT ({@code 1..=65_536} bytes) with a bounded
     * {@link NbtAccounter} (256 KiB heap budget, max depth {@code 64}), rejecting malformed payloads
     * and any trailing bytes.
     */
    static CompoundTag parseSceneBeNbt(byte[] in, int off, int len) {
        if (in == null || off < 0 || len <= 0 || len > ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_BYTES
            || off > in.length - len) {
            return null;
        }
        ByteArrayInputStream bais = new ByteArrayInputStream(in, off, len);
        try (DataInputStream dis = new DataInputStream(bais)) {
            CompoundTag tag = NbtIo.read(
                dis,
                new NbtAccounter(
                    (long) ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_BYTES * 4L,
                    ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_DEPTH));
            if (tag == null || bais.available() != 0) {
                return null;
            }
            return tag;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static void setSceneBeBlockState(BlockEntity be, BlockState state) {
        be.setBlockState(state);
    }

    private static BlockEntity createFreshSceneBe(int x, int y, int z, BlockState state) {
        if (state == null || state.isAir() || !(state.getBlock() instanceof EntityBlock eb)) {
            return null;
        }
        try {
            return eb.newBlockEntity(new BlockPos(x, y, z), state);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void reconcileSceneBeAtLocked(RetainedScene sc, long posKey, short x, short y, short z, int newStateId) {
        if (!sc.beIndexBuilt && sc.blockEntities == null) {
            return;
        }
        if (sc.blockEntities == null) {
            if (newStateId <= 0 || !isEntityBlockStateId(newStateId)) {
                return;
            }
            BlockState state = Block.stateById(newStateId);
            BlockEntity fresh = createFreshSceneBe(x, y, z, state);
            if (fresh == null) return;
            sc.blockEntities = new Long2ObjectOpenHashMap<>();
            sc.blockEntities.put(posKey, new SceneBeEntry(x, y, z, newStateId, state, fresh.getType(), fresh));
            sc.totalBeCount = 1;
            sc.invalidateBeSnapshot();
            sc.beRevision++;
            return;
        }
        SceneBeEntry prev = sc.blockEntities.get(posKey);
        if (newStateId <= 0) {
            if (prev != null) {
                sc.blockEntities.remove(posKey);
                sc.totalBeCount = sc.blockEntities.size();
                sc.invalidateBeSnapshot();
                sc.beRevision++;
            }
            return;
        }
        if (prev != null && prev.stateId == newStateId) {
            return;
        }
        BlockState state = Block.stateById(newStateId);
        BlockEntity fresh = createFreshSceneBe(x, y, z, state);
        if (fresh == null) {
            if (prev != null) {
                sc.blockEntities.remove(posKey);
                sc.totalBeCount = sc.blockEntities.size();
                sc.invalidateBeSnapshot();
                sc.beRevision++;
            }
            return;
        }
        if (prev != null && prev.type == fresh.getType()) {
            // Same BlockEntityType: update BlockState in place when cached so live animation state survives.
            prev.stateId = newStateId;
            prev.state = state;
            prev.invalidateTicker();
            if (prev.cachedBe != null) {
                try {
                    setSceneBeBlockState(prev.cachedBe, state);
                } catch (RuntimeException ignored) {
                    prev.cachedBe = prev.nbt == null ? fresh : null;
                    prev.cachedRegs = null;
                }
            } else if (prev.nbt == null) {
                prev.cachedBe = fresh;
                prev.cachedRegs = null;
            }
        } else {
            sc.blockEntities.put(posKey, new SceneBeEntry(x, y, z, newStateId, state, fresh.getType(), fresh));
        }
        sc.totalBeCount = sc.blockEntities.size();
        sc.invalidateBeSnapshot();
        sc.beRevision++;
    }

    private static final Int2IntOpenHashMap STATE_IS_BE_CACHE = new Int2IntOpenHashMap();

    static int beStateCacheSizeForTest() {
        synchronized (LOCK) {
            return STATE_IS_BE_CACHE.size();
        }
    }

    static boolean isEntityBlockStateId(int sid) {
        if (sid <= 0) return false;
        int regSize = Block.BLOCK_STATE_REGISTRY.size();
        if (regSize <= 0 || sid >= regSize) return false;
        int cached = STATE_IS_BE_CACHE.get(sid);
        if (cached != 0) return cached > 0;
        BlockState st = Block.stateById(sid);
        boolean isBe = st != null && !st.isAir() && st.getBlock() instanceof EntityBlock;
        STATE_IS_BE_CACHE.put(sid, isBe ? 1 : -1);
        return isBe;
    }

    private static void ensureBlockEntitiesBuiltLocked(RetainedScene sc) {
        if (sc.beIndexBuilt) {
            return;
        }
        Long2ObjectOpenHashMap<SceneBeEntry> prev = sc.blockEntities;
        Long2ObjectOpenHashMap<SceneBeEntry> next = null;
        ObjectIterator<Long2ObjectMap.Entry<SceneSection>> sit = sc.sections.long2ObjectEntrySet().fastIterator();
        while (sit.hasNext()) {
            Long2ObjectMap.Entry<SceneSection> se = sit.next();
            SceneSection sec = se.getValue();
            if (sec.count() == 0) continue;
            long sk = se.getLongKey();
            int bx = unpackSectionX(sk) << 4;
            int by = unpackSectionY(sk) << 4;
            int bz = unpackSectionZ(sk) << 4;
            if (sec.isSparse()) {
                for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                    int sid = sec.sparseStateAt(si);
                    if (sid <= 0 || !isEntityBlockStateId(sid)) continue;
                    int idx = sec.sparseIndexAt(si);
                    short x = (short) (bx + (idx & 15));
                    short y = (short) (by + (idx >>> 8));
                    short z = (short) (bz + ((idx >>> 4) & 15));
                    long pk = packLocalPos(x, y, z);
                    SceneBeEntry old = prev != null ? prev.get(pk) : null;
                    if (old != null && old.stateId == sid) {
                        if (next == null) next = new Long2ObjectOpenHashMap<>();
                        next.put(pk, old);
                        continue;
                    }
                    BlockState state = Block.stateById(sid);
                    BlockEntity fresh = createFreshSceneBe(x, y, z, state);
                    if (fresh == null) continue;
                    if (next == null) next = new Long2ObjectOpenHashMap<>();
                    if (old != null && old.type == fresh.getType()) {
                        old.stateId = sid;
                        old.state = state;
                        old.invalidateTicker();
                        if (old.cachedBe != null) {
                            try {
                                setSceneBeBlockState(old.cachedBe, state);
                            } catch (RuntimeException ignored) {
                                old.cachedBe = old.nbt == null ? fresh : null;
                                old.cachedRegs = null;
                            }
                        } else if (old.nbt == null) {
                            old.cachedBe = fresh;
                            old.cachedRegs = null;
                        }
                        next.put(pk, old);
                    } else {
                        next.put(pk, new SceneBeEntry(x, y, z, sid, state, fresh.getType(), fresh));
                    }
                }
                continue;
            }
            // O(palette) skip: ignore sections whose palette contains zero EntityBlock states.
            boolean anyBeInPal = false;
            int plen = sec.paletteLen();
            for (int p = 1; p < plen; p++) {
                if (isEntityBlockStateId(sec.paletteState(p))) {
                    anyBeInPal = true;
                    break;
                }
            }
            if (!anyBeInPal) continue;
            for (int idx = 0; idx < SceneSection.VOL; idx++) {
                int sid = sec.getStateId(idx);
                if (sid <= 0 || !isEntityBlockStateId(sid)) continue;
                short x = (short) (bx + (idx & 15));
                short y = (short) (by + (idx >>> 8));
                short z = (short) (bz + ((idx >>> 4) & 15));
                long pk = packLocalPos(x, y, z);
                SceneBeEntry old = prev != null ? prev.get(pk) : null;
                if (old != null && old.stateId == sid) {
                    if (next == null) next = new Long2ObjectOpenHashMap<>();
                    next.put(pk, old);
                    continue;
                }
                BlockState state = Block.stateById(sid);
                BlockEntity fresh = createFreshSceneBe(x, y, z, state);
                if (fresh == null) continue;
                if (next == null) next = new Long2ObjectOpenHashMap<>();
                if (old != null && old.type == fresh.getType()) {
                    old.stateId = sid;
                    old.state = state;
                    old.invalidateTicker();
                    if (old.cachedBe != null) {
                        try {
                            setSceneBeBlockState(old.cachedBe, state);
                        } catch (RuntimeException ignored) {
                            old.cachedBe = old.nbt == null ? fresh : null;
                            old.cachedRegs = null;
                        }
                    } else if (old.nbt == null) {
                        old.cachedBe = fresh;
                        old.cachedRegs = null;
                    }
                    next.put(pk, old);
                } else {
                    next.put(pk, new SceneBeEntry(x, y, z, sid, state, fresh.getType(), fresh));
                }
            }
        }
        sc.blockEntities = next;
        sc.totalBeCount = next != null ? next.size() : 0;
        sc.beIndexBuilt = true;
        sc.invalidateBeSnapshot();
        sc.beRevision++;
    }

    /**
     * Returns {@code true} when {@code (slot, sceneId)} has non-empty bounds overlapping {@code sp}'s
     * inclusive source-space bounds (indicating absolute source-space scene coordinates).
     */
    static boolean sceneBoundsOverlapPosedSpace(int slot, int sceneId, Mc264PosedSpaceRegistry.PosedSpace sp) {
        if (sceneId == 0 || sp == null) {
            return false;
        }
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null && sc.count > 0 && sc.hasBounds
                && sc.minX <= sp.maxX && sp.minX <= sc.maxX
                && sc.minY <= sp.maxY && sp.minY <= sc.maxY
                && sc.minZ <= sp.maxZ && sp.minZ <= sc.maxZ;
        }
    }

    /**
     * Creates a lock-free per-raycast {@link Mc264PosedSpaceRegistry.IntBlockQuery} backed by a
     * frozen section snapshot of {@code (slot, sceneId)}, mapping source coordinates {@code (sx, sy, sz)}
     * into scene-local coordinates using the last posed draw pivot (or inclusive bounds fallback).
     */
    static Mc264PosedSpaceRegistry.IntBlockQuery createPosedVoxelQuery(
        int slot, int sceneId, Mc264PosedSpaceRegistry.PosedSpace sp
    ) {
        if (sceneId == 0 || sp == null) {
            return null;
        }
        final Long2ObjectOpenHashMap<SceneSection> frozenSections;
        final int offX;
        final int offY;
        final int offZ;
        double[] posePivot = new double[3];
        boolean hasPosePivot = Mc264PosedBlockScene.getLastPosePivot(slot, sceneId, posePivot);
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null || sc.count == 0) {
                return null;
            }
            frozenSections = sc.freezeSectionSnapshot();
            if (hasPosePivot) {
                offX = (int) Math.round(sp.srcPivotX - posePivot[0]);
                offY = (int) Math.round(sp.srcPivotY - posePivot[1]);
                offZ = (int) Math.round(sp.srcPivotZ - posePivot[2]);
            } else if (sc.hasBounds
                && sc.minX <= sp.maxX && sp.minX <= sc.maxX
                && sc.minY <= sp.maxY && sp.minY <= sc.maxY
                && sc.minZ <= sp.maxZ && sp.minZ <= sc.maxZ) {
                offX = 0;
                offY = 0;
                offZ = 0;
            } else {
                offX = sp.minX;
                offY = sp.minY;
                offZ = sp.minZ;
            }
        }
        return (sx, sy, sz) -> {
            long lx = (long) sx - (long) offX;
            long ly = (long) sy - (long) offY;
            long lz = (long) sz - (long) offZ;
            if (lx < Short.MIN_VALUE || lx > Short.MAX_VALUE
                || ly < Short.MIN_VALUE || ly > Short.MAX_VALUE
                || lz < Short.MIN_VALUE || lz > Short.MAX_VALUE) {
                return 0;
            }
            int ix = (int) lx;
            int iy = (int) ly;
            int iz = (int) lz;
            SceneSection sec = frozenSections.get(packSectionKey(ix >> 4, iy >> 4, iz >> 4));
            return sec != null ? sec.getStateIdLocal(ix & 15, iy & 15, iz & 15) : 0;
        };
    }

    /** Returns {@code true} when {@code (slot, sceneId)} currently contains at least one block entity block. */
    static boolean sceneHasBlockEntities(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null || sc.count == 0) return false;
            if (!sc.beIndexBuilt) {
                ensureBlockEntitiesBuiltLocked(sc);
            }
            return sc.totalBeCount > 0;
        }
    }

    /** Returns the cached non-ticking {@link BlockEntity} at scene-local {@code (x, y, z)}, or {@code null}. */
    static BlockEntity sceneBlockEntityAt(int slot, int sceneId, int x, int y, int z) {
        if (x < Short.MIN_VALUE || x > Short.MAX_VALUE
            || y < Short.MIN_VALUE || y > Short.MAX_VALUE
            || z < Short.MIN_VALUE || z > Short.MAX_VALUE) {
            return null;
        }
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null || sc.blockEntities == null) return null;
            SceneBeEntry e = sc.blockEntities.get(packLocalPos(x, y, z));
            return e != null ? e.cachedBe : null;
        }
    }

    /** Returns {@code true} when {@code (slot, sceneId)} has explicit custom NBT stored at {@code (x, y, z)}. */
    static boolean sceneHasCustomBeNbt(int slot, int sceneId, int x, int y, int z) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null || sc.blockEntities == null) return false;
            SceneBeEntry e = sc.blockEntities.get(packLocalPos(x, y, z));
            return e != null && e.nbt != null;
        }
    }

    /** Returns a cached snapshot of {@code (slot, sceneId)}'s non-ticking block entities for rendering, or {@code null}. */
    static SceneBeSnapshot snapshotBlockEntities(int slot, int sceneId, HolderGetter.Provider registries) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null || sc.count == 0) return null;
            if (!sc.beIndexBuilt) {
                ensureBlockEntitiesBuiltLocked(sc);
            }
            if (sc.totalBeCount == 0 || sc.blockEntities == null || sc.blockEntities.isEmpty()) {
                return null;
            }
            if (sc.cachedBeSnapshot != null
                && sc.cachedBeRev == sc.beRevision
                && sc.cachedBeSceneRev == sc.revision
                && sc.cachedBeRegs == registries
                && sc.cachedBeHasHome == sc.hasHome
                && sc.cachedBeHomeX == sc.homeX
                && sc.cachedBeHomeY == sc.homeY
                && sc.cachedBeHomeZ == sc.homeZ) {
                return sc.cachedBeSnapshot;
            }
            SceneBeItem[] out = new SceneBeItem[sc.blockEntities.size()];
            int n = 0;
            for (SceneBeEntry e : sc.blockEntities.values()) {
                BlockEntity be = e.cachedBe;
                if (be == null || (e.nbt != null && registries != null && e.cachedRegs != registries)) {
                    BlockEntity fresh = createFreshSceneBe(e.x, e.y, e.z, e.state);
                    if (fresh == null) continue;
                    if (e.nbt != null && registries != null) {
                        try {
                            ValueInput vi = TagValueInput.create(ProblemReporter.DISCARDING, registries, e.nbt);
                            fresh.loadWithComponents(vi);
                        } catch (RuntimeException ignored) {
                            // Keep freshly placed default if a registry-dependent tag fails to decode.
                        }
                        e.cachedRegs = registries;
                    }
                    e.cachedBe = fresh;
                    e.invalidateTicker();
                    be = fresh;
                }
                out[n++] = new SceneBeItem(e.x, e.y, e.z, e.type, be, e);
            }
            if (n == 0) return null;
            Long2ObjectOpenHashMap<SceneSection> frozenSections = sc.freezeSectionSnapshot();
            Long2ObjectOpenHashMap<SceneBeEntry> beMapCopy = sc.blockEntities.clone();
            SceneBeSnapshot snap = new SceneBeSnapshot(
                sc.hasHome, sc.homeX, sc.homeY, sc.homeZ,
                sc.hasBounds, sc.maxY,
                frozenSections, beMapCopy,
                n == out.length ? out : Arrays.copyOf(out, n));
            sc.cachedBeSnapshot = snap;
            sc.cachedBeRev = sc.beRevision;
            sc.cachedBeSceneRev = sc.revision;
            sc.cachedBeRegs = registries;
            sc.cachedBeHasHome = sc.hasHome;
            sc.cachedBeHomeX = sc.homeX;
            sc.cachedBeHomeY = sc.homeY;
            sc.cachedBeHomeZ = sc.homeZ;
            return snap;
        }
    }

    /** Clears all stored scene block-entity data and cached instances (for example on pack swap). */
    static void clearAllBlockEntityData() {
        synchronized (LOCK) {
            STATE_IS_BE_CACHE.clear();
            for (RetainedScene sc : SCENES.values()) {
                sc.blockEntities = null;
                sc.beIndexBuilt = false;
                sc.totalBeCount = 0;
                sc.eventTickUntilClientTick = 0L;
                sc.invalidateBeSnapshot();
                sc.beRevision++;
            }
        }
        clearSceneLevelCacheIfPopulated();
    }

    // in: slot:u32@0, scene_id:u32@4, x:i32@8, y:i32@12, z:i32@16, nbt:u8[0..=65536]@20
    static int syncBlockSceneBlockEntity(
        HolderGetter.Provider registries,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        final int hdr = ClientVfxCodec.BLOCK_SCENE_BE_SYNC_HEADER_BYTES;
        if (in == null || inLen < hdr || in.length < inLen || out == null || outCap < 1) {
            return -1;
        }
        int nbtLen = inLen - hdr;
        if (nbtLen > ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_BYTES) {
            return replyBool(out, outCap, false);
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        if (slot < 0 || sceneId == 0
            || x < Short.MIN_VALUE || x > Short.MAX_VALUE
            || y < Short.MIN_VALUE || y > Short.MAX_VALUE
            || z < Short.MIN_VALUE || z > Short.MAX_VALUE) {
            return replyBool(out, outCap, false);
        }
        CompoundTag parsed = null;
        if (nbtLen > 0) {
            parsed = parseSceneBeNbt(in, hdr, nbtLen);
            if (parsed == null) {
                return replyBool(out, outCap, false);
            }
        }
        long posKey = packLocalPos(x, y, z);
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null) return replyBool(out, outCap, false);
            int sid = sc.getStateId(x, y, z);
            if (sid <= 0) return replyBool(out, outCap, false);
            BlockState state = Block.stateById(sid);
            BlockEntity fresh = createFreshSceneBe(x, y, z, state);
            if (fresh == null) return replyBool(out, outCap, false);
            if (parsed != null) {
                Optional<String> idOpt = parsed.getString("id");
                if (idOpt.isPresent() && !idOpt.get().isEmpty()) {
                    Identifier expected = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(fresh.getType());
                    Identifier got = Identifier.tryParse(idOpt.get());
                    if (expected == null || got == null || !expected.equals(got)) {
                        return replyBool(out, outCap, false);
                    }
                }
                parsed.remove("id");
                parsed.remove("x");
                parsed.remove("y");
                parsed.remove("z");
                if (registries != null) {
                    try {
                        ValueInput vi = TagValueInput.create(ProblemReporter.DISCARDING, registries, parsed);
                        fresh.loadWithComponents(vi);
                    } catch (RuntimeException e) {
                        return replyBool(out, outCap, false);
                    }
                }
            }
            if (sc.blockEntities == null) {
                sc.blockEntities = new Long2ObjectOpenHashMap<>();
            }
            SceneBeEntry prev = sc.blockEntities.get(posKey);
            if (parsed != null && prev != null && prev.cachedBe != null && prev.type == fresh.getType()) {
                // Keep live cached BlockEntity in place so client-side animation state survives NBT syncs.
                prev.stateId = sid;
                prev.state = state;
                try {
                    setSceneBeBlockState(prev.cachedBe, state);
                } catch (RuntimeException ignored) {
                    // Best-effort state sync before loading components.
                }
                if (registries != null) {
                    try {
                        ValueInput vi = TagValueInput.create(ProblemReporter.DISCARDING, registries, parsed);
                        prev.cachedBe.loadWithComponents(vi);
                    } catch (RuntimeException e) {
                        prev.cachedBe = fresh;
                        prev.invalidateTicker();
                    }
                    prev.cachedRegs = registries;
                } else {
                    prev.cachedRegs = null;
                }
                prev.nbt = parsed;
            } else {
                SceneBeEntry entry = new SceneBeEntry((short) x, (short) y, (short) z, sid, state, fresh.getType(), fresh);
                entry.nbt = parsed;
                entry.cachedRegs = parsed != null ? registries : null;
                sc.blockEntities.put(posKey, entry);
            }
            sc.totalBeCount = sc.blockEntities.size();
            sc.invalidateBeSnapshot();
            sc.beRevision++;
            return replyBool(out, outCap, true);
        }
    }

    // in: slot:u32@0, scene_id:u32@4, x:i32@8, y:i32@12, z:i32@16, b0:i32@20, b1:i32@24 (28 B)
    static int syncBlockSceneBlockEvent(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.BLOCK_SCENE_BE_EVENT_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        int b0 = HostCallCodec.getLe32(in, 20);
        int b1 = HostCallCodec.getLe32(in, 24);
        ClientLevel clientLevel = mc != null ? mc.level : null;
        Mc264SceneLevel sceneLevel = clientLevel != null ? acquireSceneLevel(clientLevel) : null;
        HolderGetter.Provider regs = clientLevel != null ? clientLevel.registryAccess() : null;
        boolean ok = triggerSceneBlockEvent(sceneLevel, regs, slot, sceneId, x, y, z, -1, b0, b1, null);
        return replyBool(out, outCap, ok);
    }

    /**
     * Client-thread entry point for automatic {@code posed_space} {@code ClientboundBlockEventPacket}
     * relay (both integrated singleplayer and multiplayer {@code MBS1_POSED_SPACE_BLOCK_EVENT}).
     */
    static boolean onPosedSpaceBlockEvent(
        Minecraft mc,
        int ownerSlot,
        int spaceId,
        int srcX,
        int srcY,
        int srcZ,
        int blockId,
        int b0,
        int b1
    ) {
        if (ownerSlot < 0 || spaceId == 0 || blockId < 0) {
            return false;
        }
        Mc264PosedSpaceRegistry.PosedSpace sp = Mc264PosedSpaceRegistry.CLIENT.findById(spaceId);
        if (sp == null || sp.ownerSlot != ownerSlot || sp.sceneId == 0
            || srcX < sp.minX || srcX > sp.maxX
            || srcY < sp.minY || srcY > sp.maxY
            || srcZ < sp.minZ || srcZ > sp.maxZ) {
            return false;
        }
        int[] off = Mc264PosedBlockScene.resolveSceneSrcOriginOffset(ownerSlot, sp.sceneId, sp);
        long lx = (long) srcX - (long) off[0];
        long ly = (long) srcY - (long) off[1];
        long lz = (long) srcZ - (long) off[2];
        if (lx < Short.MIN_VALUE || lx > Short.MAX_VALUE
            || ly < Short.MIN_VALUE || ly > Short.MAX_VALUE
            || lz < Short.MIN_VALUE || lz > Short.MAX_VALUE) {
            return false;
        }
        ClientLevel clientLevel = mc != null ? mc.level : null;
        Mc264SceneLevel sceneLevel = clientLevel != null ? acquireSceneLevel(clientLevel) : null;
        HolderGetter.Provider regs = clientLevel != null ? clientLevel.registryAccess() : null;
        return triggerSceneBlockEvent(
            sceneLevel, regs, ownerSlot, sp.sceneId,
            (int) lx, (int) ly, (int) lz, blockId, b0, b1, null);
    }

    /**
     * Client-thread entry point for opening a native vanilla {@code SignEditScreen} /
     * {@code HangingSignEditScreen} against a sign block inside a registered posed space
     * (both integrated singleplayer and multiplayer {@code MBS1_POSED_SPACE_SIGN_OPEN}).
     */
    static boolean onPosedSpaceSignOpen(
        Minecraft mc,
        int ownerSlot,
        int spaceId,
        int srcX,
        int srcY,
        int srcZ,
        boolean isFront
    ) {
        if (mc == null || mc.player == null || mc.level == null || ownerSlot < 0 || spaceId == 0) {
            return false;
        }
        Mc264PosedSpaceRegistry.PosedSpace sp = Mc264PosedSpaceRegistry.CLIENT.findById(spaceId);
        if (sp == null || sp.ownerSlot != ownerSlot || sp.sceneId == 0
            || !sp.allowsAliasOpenMenuReach()
            || sp.worldDim != Mc264Adapter.dimensionId(mc.level)
            || srcX < sp.minX || srcX > sp.maxX
            || srcY < sp.minY || srcY > sp.maxY
            || srcZ < sp.minZ || srcZ > sp.maxZ) {
            return false;
        }
        int[] off = Mc264PosedBlockScene.resolveSceneSrcOriginOffset(ownerSlot, sp.sceneId, sp);
        long lx = (long) srcX - (long) off[0];
        long ly = (long) srcY - (long) off[1];
        long lz = (long) srcZ - (long) off[2];
        if (lx < Short.MIN_VALUE || lx > Short.MAX_VALUE
            || ly < Short.MIN_VALUE || ly > Short.MAX_VALUE
            || lz < Short.MIN_VALUE || lz > Short.MAX_VALUE) {
            return false;
        }
        Mc264SceneLevel sceneLevel = acquireSceneLevel(mc.level);
        net.minecraft.world.level.block.entity.SignBlockEntity editSign = buildPosedSpaceEditSign(
            sceneLevel, mc.level.registryAccess(), ownerSlot, sp.sceneId,
            (int) lx, (int) ly, (int) lz, srcX, srcY, srcZ);
        if (editSign == null) {
            return false;
        }
        Mc264PosedSpaceRegistry.setActiveClientSignEdit(
            editSign, mc.player, ownerSlot, spaceId, srcX, srcY, srcZ);
        mc.player.openTextEdit(
            editSign,
            isFront
                ? net.minecraft.world.level.block.entity.SignTextSlot.FRONT
                : net.minecraft.world.level.block.entity.SignTextSlot.BACK
        );
        return true;
    }

    /**
     * Builds a dedicated client-side {@code SignBlockEntity} at source coordinates
     * {@code (srcX, srcY, srcZ)} from the retained scene's block state and stored NBT at
     * scene-local {@code (lx, ly, lz)}, bound to {@code sceneLevel}.
     */
    static net.minecraft.world.level.block.entity.SignBlockEntity buildPosedSpaceEditSign(
        Mc264SceneLevel sceneLevel,
        HolderGetter.Provider registries,
        int ownerSlot,
        int sceneId,
        int lx,
        int ly,
        int lz,
        int srcX,
        int srcY,
        int srcZ
    ) {
        if (ownerSlot < 0 || sceneId == 0
            || lx < Short.MIN_VALUE || lx > Short.MAX_VALUE
            || ly < Short.MIN_VALUE || ly > Short.MAX_VALUE
            || lz < Short.MIN_VALUE || lz > Short.MAX_VALUE) {
            return null;
        }
        final BlockState state;
        final CompoundTag nbtCopy;
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(ownerSlot, sceneId));
            if (sc == null || sc.count == 0) {
                return null;
            }
            int sid = sc.getStateId(lx, ly, lz);
            if (sid <= 0) {
                return null;
            }
            if (!sc.beIndexBuilt) {
                ensureBlockEntitiesBuiltLocked(sc);
            }
            if (sc.blockEntities == null) {
                return null;
            }
            SceneBeEntry e = sc.blockEntities.get(packLocalPos(lx, ly, lz));
            if (e == null || e.state == null) {
                return null;
            }
            state = e.state;
            nbtCopy = e.nbt != null ? e.nbt.copy() : null;
        }
        BlockEntity fresh = createFreshSceneBe(srcX, srcY, srcZ, state);
        if (!(fresh instanceof net.minecraft.world.level.block.entity.SignBlockEntity signBe)) {
            return null;
        }
        if (nbtCopy != null && registries != null) {
            try {
                ValueInput vi = TagValueInput.create(ProblemReporter.DISCARDING, registries, nbtCopy);
                signBe.loadWithComponents(vi);
            } catch (RuntimeException ignored) {
                // Keep freshly created sign with default empty text if NBT fails to decode.
            }
        }
        if (sceneLevel != null) {
            signBe.setLevel(sceneLevel);
        }
        return signBe;
    }

    /**
     * Triggers {@link BlockEntity#triggerEvent(int, int)} on the cached scene block entity at
     * scene-local {@code (x, y, z)} without holding {@link #LOCK}. When {@code expectedBlockId >= 0},
     * verifies that the scene block matches {@code BuiltInRegistries.BLOCK.byId(expectedBlockId)}.
     */
    static boolean triggerSceneBlockEvent(
        Mc264SceneLevel sceneLevel,
        HolderGetter.Provider registries,
        int slot,
        int sceneId,
        int x,
        int y,
        int z,
        int expectedBlockId,
        int b0,
        int b1,
        Mc264PosedBlockScene.ResolvedPose poseOverride
    ) {
        if (slot < 0 || sceneId == 0
            || x < Short.MIN_VALUE || x > Short.MAX_VALUE
            || y < Short.MIN_VALUE || y > Short.MAX_VALUE
            || z < Short.MIN_VALUE || z > Short.MAX_VALUE) {
            return false;
        }
        final BlockEntity targetBe;
        final Long2ObjectOpenHashMap<SceneSection> frozenSections;
        final Long2ObjectOpenHashMap<SceneBeEntry> beMapCopy;
        final boolean hasBounds;
        final int maxY;
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null || sc.count == 0) {
                return false;
            }
            int sid = sc.getStateId(x, y, z);
            if (sid <= 0) {
                return false;
            }
            if (!sc.beIndexBuilt) {
                ensureBlockEntitiesBuiltLocked(sc);
            }
            if (sc.blockEntities == null) {
                return false;
            }
            SceneBeEntry e = sc.blockEntities.get(packLocalPos(x, y, z));
            if (e == null || e.state == null) {
                return false;
            }
            if (expectedBlockId >= 0) {
                Block expected = BuiltInRegistries.BLOCK.byId(expectedBlockId);
                if (expected == null || e.state.getBlock() != expected) {
                    return false;
                }
            }
            BlockEntity be = e.cachedBe;
            if (be == null || (e.nbt != null && registries != null && e.cachedRegs != registries)) {
                BlockEntity fresh = createFreshSceneBe(e.x, e.y, e.z, e.state);
                if (fresh == null) {
                    return false;
                }
                if (e.nbt != null && registries != null) {
                    try {
                        ValueInput vi = TagValueInput.create(ProblemReporter.DISCARDING, registries, e.nbt);
                        fresh.loadWithComponents(vi);
                    } catch (RuntimeException ignored) {
                        // Keep freshly placed default if a registry-dependent tag fails to decode.
                    }
                    e.cachedRegs = registries;
                }
                e.cachedBe = fresh;
                e.invalidateTicker();
                sc.invalidateBeSnapshot();
                sc.beRevision++;
                be = fresh;
            }
            targetBe = be;
            SceneBeSnapshot cachedSnap = sc.cachedBeSnapshot;
            if (cachedSnap != null
                && sc.cachedBeRev == sc.beRevision
                && sc.cachedBeSceneRev == sc.revision) {
                frozenSections = cachedSnap.frozenSections();
                beMapCopy = cachedSnap.beMap();
            } else {
                frozenSections = sc.freezeSectionSnapshot();
                beMapCopy = sc.blockEntities.clone();
            }
            hasBounds = sc.hasBounds;
            maxY = sc.maxY;
            sc.eventTickUntilClientTick = clientTickCounter + EVENT_TICK_GRACE_TICKS;
        }
        Mc264PosedBlockScene.ResolvedPose pose = poseOverride != null
            ? poseOverride
            : Mc264PosedBlockScene.findTickablePose(slot, sceneId);
        if (sceneLevel != null) {
            sceneLevel.bind(frozenSections, beMapCopy, hasBounds, maxY, pose);
        }
        try {
            if (sceneLevel != null && targetBe.getLevel() != sceneLevel) {
                targetBe.setLevel(sceneLevel);
            }
            return targetBe.triggerEvent(b0, b1);
        } catch (RuntimeException ex) {
            if (!warnedBeEventFail) {
                warnedBeEventFail = true;
                System.err.println("[Marrow] WARN: SCENE_BE_EVENT_FAIL: " + ex);
            }
            return false;
        } finally {
            if (sceneLevel != null) {
                sceneLevel.clearBinding();
            }
        }
    }

    /**
     * Ticks client-side {@link BlockEntityTicker} instances for all active posed block scenes (and
     * any scenes with recent {@code block_scene_block_event} activity) once per unpaused client tick.
     * Bounded by {@link ClientVfxCodec#BLOCK_SCENE_BE_MAX_TICKS_PER_TICK}.
     */
    static void tickActiveBlockEntities(Minecraft mc) {
        if (mc == null || mc.level == null) {
            clearSceneLevelCacheIfPopulated();
            return;
        }
        if (mc.isPaused()) {
            return;
        }
        ClientLevel level = mc.level;
        if (!level.tickRateManager().runsNormally()) {
            return;
        }
        long tickId = ++clientTickCounter;
        Mc264PosedSpaceRegistry.beginClientBlockEventTick();
        List<Mc264PosedBlockScene.ResolvedPose> poses = Mc264PosedBlockScene.snapshotTickablePoses();
        ArrayList<Long> eventOnlyKeys = null;
        synchronized (LOCK) {
            if (!SCENES.isEmpty()) {
                for (RetainedScene sc : SCENES.values()) {
                    if (sc.eventTickUntilClientTick >= tickId && sc.count > 0) {
                        if (eventOnlyKeys == null) {
                            eventOnlyKeys = new ArrayList<>();
                        }
                        eventOnlyKeys.add(sceneKey(sc.slot, sc.sceneId));
                    }
                }
            }
        }
        if (poses.isEmpty() && eventOnlyKeys == null) {
            return;
        }
        Mc264SceneLevel sceneLevel = acquireSceneLevel(level);
        if (sceneLevel == null) {
            return;
        }
        HolderGetter.Provider regs = level.registryAccess();
        int dim = Mc264Adapter.dimensionId(level);
        boolean anyHidden = Mc264HiddenBlocks.hasAnyHidden();
        BlockPos.MutableBlockPos mpos = anyHidden ? new BlockPos.MutableBlockPos() : null;
        int budget = ClientVfxCodec.BLOCK_SCENE_BE_MAX_TICKS_PER_TICK;
        for (int i = 0; i < poses.size() && budget > 0; i++) {
            Mc264PosedBlockScene.ResolvedPose pose = poses.get(i);
            budget = tickOneSceneBlockEntities(
                sceneLevel, level, regs, dim, anyHidden, mpos,
                pose.slot(), pose.sceneId(), pose, tickId, budget);
        }
        if (eventOnlyKeys != null && budget > 0) {
            for (int i = 0; i < eventOnlyKeys.size() && budget > 0; i++) {
                long sk = eventOnlyKeys.get(i);
                int slot = (int) (sk >>> 32);
                int sceneId = (int) sk;
                budget = tickOneSceneBlockEntities(
                    sceneLevel, level, regs, dim, anyHidden, mpos,
                    slot, sceneId, null, tickId, budget);
            }
        }
    }

    /** Headless unit-test entry point to tick one scene's block entities against a test {@link Mc264SceneLevel}. */
    static int tickSceneBlockEntitiesForTest(
        Mc264SceneLevel sceneLevel,
        HolderGetter.Provider regs,
        int slot,
        int sceneId,
        Mc264PosedBlockScene.ResolvedPose pose
    ) {
        if (sceneLevel == null) {
            return 0;
        }
        long tickId = ++clientTickCounter;
        int start = ClientVfxCodec.BLOCK_SCENE_BE_MAX_TICKS_PER_TICK;
        int remaining = tickOneSceneBlockEntities(
            sceneLevel, null, regs, 0, false, null, slot, sceneId, pose, tickId, start);
        return start - remaining;
    }

    private static int tickOneSceneBlockEntities(
        Mc264SceneLevel sceneLevel,
        ClientLevel liveLevel,
        HolderGetter.Provider regs,
        int dim,
        boolean anyHidden,
        BlockPos.MutableBlockPos mpos,
        int slot,
        int sceneId,
        Mc264PosedBlockScene.ResolvedPose pose,
        long tickId,
        int budget
    ) {
        if (budget <= 0) {
            return 0;
        }
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null || sc.count == 0 || sc.lastTickedClientTick == tickId) {
                return budget;
            }
            sc.lastTickedClientTick = tickId;
        }
        SceneBeSnapshot snap = snapshotBlockEntities(slot, sceneId, regs);
        if (snap == null || snap.entries().length == 0) {
            return budget;
        }
        boolean canReuseLive = anyHidden && snap.hasHome() && liveLevel != null && mpos != null;
        sceneLevel.bind(snap.frozenSections(), snap.beMap(), snap.hasBounds(), snap.maxY(), pose);
        try {
            SceneBeItem[] entries = snap.entries();
            for (int i = 0; i < entries.length && budget > 0; i++) {
                SceneBeItem item = entries[i];
                if (item == null || item.be() == null) {
                    continue;
                }
                if (canReuseLive) {
                    int hx = snap.homeX() + item.x();
                    int hy = snap.homeY() + item.y();
                    int hz = snap.homeZ() + item.z();
                    if (Mc264HiddenBlocks.isHiddenBySlot(slot, dim, hx, hy, hz)) {
                        BlockEntity live = liveLevel.getBlockEntity(mpos.set(hx, hy, hz));
                        if (live != null && !live.isRemoved() && live.getType() == item.type()) {
                            // Live ClientLevel BE is already ticking and reused during render.
                            continue;
                        }
                    }
                }
                if (tickSingleSceneBe(sceneLevel, item.entry(), item.be())) {
                    budget--;
                }
            }
        } finally {
            sceneLevel.clearBinding();
        }
        return budget;
    }

    @SuppressWarnings("unchecked")
    private static <T extends BlockEntity> boolean tickSingleSceneBe(
        Mc264SceneLevel sceneLevel,
        SceneBeEntry entry,
        BlockEntity rawBe
    ) {
        if (entry == null || rawBe == null || entry.state == null) {
            return false;
        }
        if (rawBe.getLevel() != sceneLevel) {
            rawBe.setLevel(sceneLevel);
        }
        BlockEntityTicker<T> ticker;
        if (entry.tickerResolved && entry.cachedTickerStateId == entry.stateId) {
            ticker = (BlockEntityTicker<T>) entry.cachedTicker;
        } else {
            ticker = entry.state.getTicker(sceneLevel, (BlockEntityType<T>) rawBe.getType());
            entry.cachedTicker = ticker;
            entry.cachedTickerStateId = entry.stateId;
            entry.tickerResolved = true;
        }
        if (ticker == null) {
            return false;
        }
        try {
            ticker.tick(sceneLevel, rawBe.getBlockPos(), entry.state, (T) rawBe);
            if (rawBe instanceof EnchantingTableBlockEntity et && sceneLevel.hasActivePose()) {
                Player nearest = sceneLevel.consumeLastNearestPlayer();
                if (nearest != null) {
                    float localTarget = sceneLevel.worldToLocalYaw(
                        nearest.getX(), nearest.getY(), nearest.getZ(),
                        entry.x + 0.5, entry.y + 0.5, entry.z + 0.5);
                    et.tRot = localTarget;
                    float r = et.oRot;
                    while (r >= (float) Math.PI) r -= (float) (Math.PI * 2.0);
                    while (r < (float) -Math.PI) r += (float) (Math.PI * 2.0);
                    float tr = localTarget;
                    while (tr >= (float) Math.PI) tr -= (float) (Math.PI * 2.0);
                    while (tr < (float) -Math.PI) tr += (float) (Math.PI * 2.0);
                    float delta = tr - r;
                    while (delta >= (float) Math.PI) delta -= (float) (Math.PI * 2.0);
                    while (delta < (float) -Math.PI) delta += (float) (Math.PI * 2.0);
                    et.rot = r + delta * 0.4f;
                }
            }
            return true;
        } catch (RuntimeException ex) {
            if (!warnedBeTickFail) {
                warnedBeTickFail = true;
                System.err.println("[Marrow] WARN: SCENE_BE_TICK_FAIL: " + ex);
            }
            return false;
        }
    }

    // in: slot:u32@0, scene_id:u32@4, x:i32@8, y:i32@12, z:i32@16 (20 B)
    private static int syncBlockSceneHome(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.BLOCK_SCENE_HOME_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        if (slot < 0 || sceneId == 0) return replyBool(out, outCap, false);
        int hx = Mc264PosedBlockScene.floorTo16(HostCallCodec.getLe32(in, 8));
        int hy = Mc264PosedBlockScene.floorTo16(HostCallCodec.getLe32(in, 12));
        int hz = Mc264PosedBlockScene.floorTo16(HostCallCodec.getLe32(in, 16));
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null) return replyBool(out, outCap, false);
            if (!sc.hasHome || sc.homeX != hx || sc.homeY != hy || sc.homeZ != hz) {
                sc.hasHome = true;
                sc.homeX = hx;
                sc.homeY = hy;
                sc.homeZ = hz;
                sc.dirtySections.clear();
                sc.allSectionsDirty = true;
                sc.posedDirtySections.clear();
                sc.posedAllDirty = true;
                sc.invalidateBeSnapshot();
                sc.invalidatePendingDelta();
                sc.revision++;
            }
            return replyBool(out, outCap, true);
        }
    }

    // in: slot:u32@0, count:u32@4, instances[count]*60@8
    private static int syncWorldBlockDraw(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 8 || out == null || outCap < 4) return -1;
        int slot = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        if (slot < 0 || count < 0 || count > ClientVfxCodec.WORLD_BLOCK_MAX_PER_FRAME
            || inLen != 8 + count * ClientVfxCodec.WORLD_BLOCK_INSTANCE_BYTES) {
            return -1;
        }
        int spaceIndex = Mc264WorldItemText.activeWriSpaceIndex();
        int added = 0;
        synchronized (LOCK) {
            for (int i = 0; i < count && WORLD_BLOCKS.size() < ClientVfxCodec.WORLD_BLOCK_MAX_PER_FRAME; i++) {
                int o = 8 + i * ClientVfxCodec.WORLD_BLOCK_INSTANCE_BYTES;
                if (in[o + 55] != 0 || (in[o + 58] | in[o + 59]) != 0) continue;
                double x = Double.longBitsToDouble(HostCallCodec.getLe64(in, o));
                double y = Double.longBitsToDouble(HostCallCodec.getLe64(in, o + 8));
                double z = Double.longBitsToDouble(HostCallCodec.getLe64(in, o + 16));
                int stateId = HostCallCodec.getLe32(in, o + 24);
                float sx = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 28));
                float sy = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 32));
                float sz = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 36));
                int tint = HostCallCodec.getLe32(in, o + 40);
                float cmin = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 44));
                float cmax = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 48));
                int cull = in[o + 52] & 0xFF;
                int bl = in[o + 53] & 0xFF;
                int sl = in[o + 54] & 0xFF;
                int flags = (in[o + 56] & 0xFF) | ((in[o + 57] & 0xFF) << 8);
                if (stateId <= 0 || (tint & 0xFF) == 0) continue;
                if (!ClientVfxCodec.isValidWorldBlockFlags(flags)
                    || (cull & ~ClientVfxCodec.WORLD_BLOCK_CULL_MASK_ALL) != 0
                    || bl > 15 || sl > 15
                    || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !ClientVfxCodec.isValidBlockSceneScale(sx, sy, sz)
                    || !Float.isFinite(cmin) || !Float.isFinite(cmax)
                    || cmin < 0.0f || cmax > 1.0f || cmin > cmax) {
                    continue;
                }
                if (sx == 0.0f || sy == 0.0f || sz == 0.0f || cmax - cmin <= EPS) continue;
                WORLD_BLOCKS.add(new WorldBlockCmd(slot, x, y, z, stateId, sx, sy, sz, tint, cmin, cmax, cull, bl, sl, flags, spaceIndex));
                added++;
            }
        }
        return replyU32(out, outCap, added);
    }

    // in: slot:u32@0, scene_id:u32@4, flags:u32@8, total:u32@12, offset:u32@16, chunk:u32@20, blocks[chunk]*16@24
    private static int syncBlockSceneUpsert(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        int flags = HostCallCodec.getLe32(in, 8);
        int total = HostCallCodec.getLe32(in, 12);
        int offset = HostCallCodec.getLe32(in, 16);
        int chunk = HostCallCodec.getLe32(in, 20);
        if (slot < 0 || sceneId == 0 || !ClientVfxCodec.isValidSceneUpsertFlags(flags)
            || total < 0 || total > ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS
            || offset < 0 || chunk < 0 || chunk > total - offset
            || inLen != ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES + chunk * ClientVfxCodec.SCENE_BLOCK_BYTES) {
            return replyBool(out, outCap, false);
        }
        long key = sceneKey(slot, sceneId);
        boolean append = (flags & ClientVfxCodec.SCENE_APPEND) != 0;
        boolean patch = (flags & ClientVfxCodec.SCENE_PATCH) != 0;
        int keepFlags = flags & ~(ClientVfxCodec.SCENE_APPEND | ClientVfxCodec.SCENE_PATCH);
        synchronized (LOCK) {
            long nowNanos = System.nanoTime();
            if (total == 0) {
                removeStagingLocked(key);
                if (patch) return replyBool(out, outCap, SCENES.containsKey(key));
                if (!canFitSceneLocked(slot, key, 0, append)) return replyBool(out, outCap, false);
                if (!append) {
                    boolean ok = commitSceneLocked(slot, sceneId, key, keepFlags, 0,
                        new short[0], new short[0], new short[0], new int[0], new int[0], false);
                    return replyBool(out, outCap, ok);
                }
                return replyBool(out, outCap, true);
            }
            if (chunk <= 0) {
                return replyBool(out, outCap, false);
            }
            StagingUpload st;
            if (offset == 0) {
                evictExpiredStagingLocked(nowNanos);
                removeStagingLocked(key);
                if (patch) {
                    if (!SCENES.containsKey(key)) return replyBool(out, outCap, false);
                } else if (!canFitSceneLocked(slot, key, total, append)) {
                    return replyBool(out, outCap, false);
                }
                long estBytes = (long) total * 14L;
                if (chunk < total
                    && (STAGING.size() >= maxStagingEntries()
                        || totalStagingBytes + estBytes > maxStagingBytes())) {
                    return replyBool(out, outCap, false);
                }
                st = new StagingUpload(flags, total, nowNanos);
                if (chunk < total) {
                    STAGING.put(key, st);
                    totalStagingBytes += st.estBytes;
                }
            } else {
                st = STAGING.get(key);
                if (st == null || st.flags != flags || st.total != total || st.received != offset) {
                    removeStagingLocked(key);
                    return replyBool(out, outCap, false);
                }
                st.lastTouchNanos = nowNanos;
            }
            for (int i = 0; i < chunk; i++) {
                int o = ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES + i * ClientVfxCodec.SCENE_BLOCK_BYTES;
                if ((in[o + 6] | in[o + 7]) != 0) {
                    removeStagingLocked(key);
                    return replyBool(out, outCap, false);
                }
                int dst = offset + i;
                st.xs[dst] = (short) ((in[o] & 0xFF) | ((in[o + 1] & 0xFF) << 8));
                st.ys[dst] = (short) ((in[o + 2] & 0xFF) | ((in[o + 3] & 0xFF) << 8));
                st.zs[dst] = (short) ((in[o + 4] & 0xFF) | ((in[o + 5] & 0xFF) << 8));
                st.stateIds[dst] = HostCallCodec.getLe32(in, o + 8);
                st.tints[dst] = HostCallCodec.getLe32(in, o + 12);
            }
            st.received = offset + chunk;
            if (st.received == total) {
                removeStagingLocked(key);
                if (patch) {
                    RetainedScene existing = SCENES.get(key);
                    if (existing == null) return replyBool(out, outCap, false);
                    boolean ok = applyPatchLocked(existing, total, st.xs, st.ys, st.zs, st.stateIds, st.tints);
                    return replyBool(out, outCap, ok);
                }
                if (!canFitSceneLocked(slot, key, total, append)) return replyBool(out, outCap, false);
                boolean ok = commitSceneLocked(slot, sceneId, key, keepFlags, total,
                    st.xs, st.ys, st.zs, st.stateIds, st.tints, append);
                return replyBool(out, outCap, ok);
            }
            return replyBool(out, outCap, true);
        }
    }

    /**
     * Transactionally applies a {@code SCENE_PATCH} batch to {@code sc} (last write wins for duplicate
     * coordinates in the batch; {@code state_id == 0} removes). Preserves {@code sc.flags}, enforces
     * block, section-count, and section-byte caps on every patch (including {@code delta <= 0}), and
     * leaves {@code sc} untouched on overflow.
     */
    private static boolean applyPatchLocked(
        RetainedScene sc, int patchCount,
        short[] pXs, short[] pYs, short[] pZs, int[] pStateIds, int[] pTints
    ) {
        Long2IntLinkedOpenHashMap dedup = new Long2IntLinkedOpenHashMap(Math.max(4, patchCount));
        dedup.defaultReturnValue(-1);
        for (int i = 0; i < patchCount; i++) {
            dedup.put(packLocalPos(pXs[i], pYs[i], pZs[i]), i);
        }
        int oldCount = sc.count;
        int oldSecCount = sc.sections.size();
        long oldBytes = sc.sectionBytes;
        long availBytes = maxTotalSectionBytes() - Math.max(0L, totalSectionBytes - oldBytes);
        int availSecs = Math.min(maxSectionsPerScene(),
            ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_SECTIONS - Math.max(0, totalSections - oldSecCount));
        long availBlocks = Math.min(
            (long) ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS,
            (long) ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_BLOCKS - Math.max(0L, totalBlocks - oldCount));

        int delta = 0;
        ObjectIterator<Long2IntMap.Entry> countIt = dedup.long2IntEntrySet().fastIterator();
        while (countIt.hasNext()) {
            Long2IntMap.Entry e = countIt.next();
            int pi = e.getIntValue();
            boolean exists = sc.getStateId(pXs[pi], pYs[pi], pZs[pi]) != 0;
            boolean remove = pStateIds[pi] == 0;
            if (exists && remove) delta--;
            else if (!exists && !remove) delta++;
        }
        long expectedCount = (long) oldCount + delta;
        if (expectedCount < 0L || expectedCount > availBlocks) {
            return false;
        }

        // Freeze current sections and apply edits onto a COW clone; commit only if all caps hold.
        ObjectIterator<SceneSection> fit = sc.sections.values().iterator();
        while (fit.hasNext()) fit.next().freeze();
        Long2ObjectOpenHashMap<SceneSection> nextSecs = sc.sections.clone();
        int nextCount = oldCount;
        long nextBytes = oldBytes;
        boolean changed = false;
        boolean geomChanged = false;
        boolean needRecomputeBounds = false;
        boolean bHas = sc.hasBounds;
        int bMinX = sc.minX, bMinY = sc.minY, bMinZ = sc.minZ;
        int bMaxX = sc.maxX, bMaxY = sc.maxY, bMaxZ = sc.maxZ;
        int cMinX = sc.minXCount, cMinY = sc.minYCount, cMinZ = sc.minZCount;
        int cMaxX = sc.maxXCount, cMaxY = sc.maxYCount, cMaxZ = sc.maxZCount;
        LongOpenHashSet touchedDirty = sc.allSectionsDirty ? null : new LongOpenHashSet();
        LongOpenHashSet touchedPosed = sc.posedAllDirty ? null : new LongOpenHashSet();
        boolean trackBe = sc.beIndexBuilt || sc.blockEntities != null;
        ArrayList<long[]> beUpdates = null;
        ArrayList<long[]> pendingEdits = (!sc.allSectionsDirty && sc.pendingDeltaBaseRevision >= 0L) ? new ArrayList<>() : null;

        ObjectIterator<Long2IntMap.Entry> applyIt = dedup.long2IntEntrySet().fastIterator();
        while (applyIt.hasNext()) {
            Long2IntMap.Entry e = applyIt.next();
            long posKey = e.getLongKey();
            int pi = e.getIntValue();
            int newState = pStateIds[pi];
            int newTint = pTints[pi];
            short x = pXs[pi];
            short y = pYs[pi];
            short z = pZs[pi];
            long sk = packSectionKey(x >> 4, y >> 4, z >> 4);
            int idx = SceneSection.cellIndex(x & 15, y & 15, z & 15);
            SceneSection curSec = nextSecs.get(sk);
            int prevState = curSec != null ? curSec.getStateId(idx) : 0;
            int prevTint = curSec != null ? curSec.getTint(idx) : SceneSection.DEFAULT_TINT;
            if (newState == 0) {
                if (prevState == 0) continue;
                long prevSecBytes = curSec.sectionBytes();
                if (curSec.isFrozen()) {
                    curSec = curSec.copy();
                    nextSecs.put(sk, curSec);
                }
                curSec.setCell(idx, 0, SceneSection.DEFAULT_TINT);
                if (curSec.count() == 0) {
                    nextSecs.remove(sk);
                    nextBytes = Math.max(0L, nextBytes - prevSecBytes);
                } else {
                    nextBytes += curSec.sectionBytes() - prevSecBytes;
                }
                if (nextBytes > availBytes) return false;
                if ((prevTint & 0xFF) != 0 && !needRecomputeBounds && bHas) {
                    if (x == bMinX && --cMinX <= 0) needRecomputeBounds = true;
                    if (x + 1 == bMaxX && --cMaxX <= 0) needRecomputeBounds = true;
                    if (y == bMinY && --cMinY <= 0) needRecomputeBounds = true;
                    if (y + 1 == bMaxY && --cMaxY <= 0) needRecomputeBounds = true;
                    if (z == bMinZ && --cMinZ <= 0) needRecomputeBounds = true;
                    if (z + 1 == bMaxZ && --cMaxZ <= 0) needRecomputeBounds = true;
                }
                nextCount--;
                if (trackBe) {
                    if (beUpdates == null) beUpdates = new ArrayList<>();
                    beUpdates.add(new long[] { posKey, x, y, z, 0L });
                }
                changed = true;
                geomChanged = true;
                if (touchedDirty != null) RetainedScene.markSectionAndNeighbors(touchedDirty, x, y, z);
                if (touchedPosed != null) RetainedScene.markSectionAndNeighbors(touchedPosed, x, y, z);
                if (pendingEdits != null) pendingEdits.add(new long[] { posKey, 0L });
            } else if (prevState != 0) {
                if (prevState == newState && prevTint == newTint) continue;
                long prevSecBytes = curSec.sectionBytes();
                if (curSec.isFrozen()) {
                    curSec = curSec.copy();
                    nextSecs.put(sk, curSec);
                }
                curSec.setCell(idx, newState, newTint);
                nextBytes += curSec.sectionBytes() - prevSecBytes;
                if (nextBytes > availBytes) return false;
                boolean wasVis = (prevTint & 0xFF) != 0;
                boolean nowVis = (newTint & 0xFF) != 0;
                if (wasVis && !nowVis && !needRecomputeBounds && bHas) {
                    if (x == bMinX && --cMinX <= 0) needRecomputeBounds = true;
                    if (x + 1 == bMaxX && --cMaxX <= 0) needRecomputeBounds = true;
                    if (y == bMinY && --cMinY <= 0) needRecomputeBounds = true;
                    if (y + 1 == bMaxY && --cMaxY <= 0) needRecomputeBounds = true;
                    if (z == bMinZ && --cMinZ <= 0) needRecomputeBounds = true;
                    if (z + 1 == bMaxZ && --cMaxZ <= 0) needRecomputeBounds = true;
                } else if (!wasVis && nowVis && !needRecomputeBounds) {
                    if (!bHas) {
                        bMinX = x; bMinY = y; bMinZ = z;
                        bMaxX = x + 1; bMaxY = y + 1; bMaxZ = z + 1;
                        cMinX = cMinY = cMinZ = cMaxX = cMaxY = cMaxZ = 1;
                        bHas = true;
                    } else {
                        if (x < bMinX) { bMinX = x; cMinX = 1; } else if (x == bMinX) { cMinX++; }
                        if (x + 1 > bMaxX) { bMaxX = x + 1; cMaxX = 1; } else if (x + 1 == bMaxX) { cMaxX++; }
                        if (y < bMinY) { bMinY = y; cMinY = 1; } else if (y == bMinY) { cMinY++; }
                        if (y + 1 > bMaxY) { bMaxY = y + 1; cMaxY = 1; } else if (y + 1 == bMaxY) { cMaxY++; }
                        if (z < bMinZ) { bMinZ = z; cMinZ = 1; } else if (z == bMinZ) { cMinZ++; }
                        if (z + 1 > bMaxZ) { bMaxZ = z + 1; cMaxZ = 1; } else if (z + 1 == bMaxZ) { cMaxZ++; }
                    }
                }
                if (prevState != newState) {
                    geomChanged = true;
                    if (trackBe) {
                        if (beUpdates == null) beUpdates = new ArrayList<>();
                        beUpdates.add(new long[] { posKey, x, y, z, newState & 0xFFFF_FFFFL });
                    }
                }
                changed = true;
                if (touchedDirty != null) RetainedScene.markSectionAndNeighbors(touchedDirty, x, y, z);
                if (touchedPosed != null) RetainedScene.markSectionAndNeighbors(touchedPosed, x, y, z);
                if (pendingEdits != null) pendingEdits.add(new long[] { posKey, (((long) newState) << 32) | (newTint & 0xFFFFFFFFL) });
            } else {
                long prevSecBytes;
                if (curSec == null) {
                    if (nextSecs.size() >= availSecs) return false;
                    curSec = new SceneSection();
                    nextSecs.put(sk, curSec);
                    prevSecBytes = 0L;
                } else {
                    prevSecBytes = curSec.sectionBytes();
                    if (curSec.isFrozen()) {
                        curSec = curSec.copy();
                        nextSecs.put(sk, curSec);
                    }
                }
                curSec.setCell(idx, newState, newTint);
                nextBytes += curSec.sectionBytes() - prevSecBytes;
                if (nextBytes > availBytes) return false;
                if ((newTint & 0xFF) != 0 && !needRecomputeBounds) {
                    if (!bHas) {
                        bMinX = x; bMinY = y; bMinZ = z;
                        bMaxX = x + 1; bMaxY = y + 1; bMaxZ = z + 1;
                        cMinX = cMinY = cMinZ = cMaxX = cMaxY = cMaxZ = 1;
                        bHas = true;
                    } else {
                        if (x < bMinX) { bMinX = x; cMinX = 1; } else if (x == bMinX) { cMinX++; }
                        if (x + 1 > bMaxX) { bMaxX = x + 1; cMaxX = 1; } else if (x + 1 == bMaxX) { cMaxX++; }
                        if (y < bMinY) { bMinY = y; cMinY = 1; } else if (y == bMinY) { cMinY++; }
                        if (y + 1 > bMaxY) { bMaxY = y + 1; cMaxY = 1; } else if (y + 1 == bMaxY) { cMaxY++; }
                        if (z < bMinZ) { bMinZ = z; cMinZ = 1; } else if (z == bMinZ) { cMinZ++; }
                        if (z + 1 > bMaxZ) { bMaxZ = z + 1; cMaxZ = 1; } else if (z + 1 == bMaxZ) { cMaxZ++; }
                    }
                }
                nextCount++;
                if (trackBe) {
                    if (beUpdates == null) beUpdates = new ArrayList<>();
                    beUpdates.add(new long[] { posKey, x, y, z, newState & 0xFFFF_FFFFL });
                }
                changed = true;
                geomChanged = true;
                if (touchedDirty != null) RetainedScene.markSectionAndNeighbors(touchedDirty, x, y, z);
                if (touchedPosed != null) RetainedScene.markSectionAndNeighbors(touchedPosed, x, y, z);
                if (pendingEdits != null) pendingEdits.add(new long[] { posKey, (((long) newState) << 32) | (newTint & 0xFFFFFFFFL) });
            }
        }
        if (nextBytes > availBytes || nextSecs.size() > availSecs || nextCount > availBlocks) {
            return false;
        }
        if (changed) {
            sc.sections = nextSecs;
            totalSections = Math.max(0, totalSections - oldSecCount) + nextSecs.size();
            totalSectionBytes = Math.max(0L, totalSectionBytes - oldBytes) + nextBytes;
            totalBlocks = Math.max(0L, totalBlocks - oldCount) + nextCount;
            sc.sectionBytes = nextBytes;
            sc.count = nextCount;
            if (needRecomputeBounds) {
                sc.recomputeBounds();
            } else {
                sc.hasBounds = bHas;
                sc.minX = bMinX; sc.minY = bMinY; sc.minZ = bMinZ;
                sc.maxX = bMaxX; sc.maxY = bMaxY; sc.maxZ = bMaxZ;
                sc.minXCount = cMinX; sc.minYCount = cMinY; sc.minZCount = cMinZ;
                sc.maxXCount = cMaxX; sc.maxYCount = cMaxY; sc.maxZCount = cMaxZ;
            }
            if (beUpdates != null) {
                for (int i = 0; i < beUpdates.size(); i++) {
                    long[] u = beUpdates.get(i);
                    reconcileSceneBeAtLocked(sc, u[0], (short) u[1], (short) u[2], (short) u[3], (int) u[4]);
                }
            }
            if (touchedDirty != null) sc.dirtySections.addAll(touchedDirty);
            if (touchedPosed != null) sc.posedDirtySections.addAll(touchedPosed);
            if (pendingEdits != null) {
                for (int i = 0; i < pendingEdits.size(); i++) {
                    long[] pe = pendingEdits.get(i);
                    sc.recordPendingEdit(pe[0], (int) (pe[1] >>> 32), (int) pe[1]);
                }
            }
            sc.enqueueGpuClose();
            sc.dirty = true;
            sc.revision++;
            if (geomChanged) sc.geometryRevision = nextGeometryRevision++;
        }
        return true;
    }

    private static boolean canFitSceneLocked(int slot, long key, int addCount, boolean append) {
        RetainedScene existing = SCENES.get(key);
        if (existing != null) {
            if (!append) {
                return addCount >= 0 && addCount <= ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS
                    && (totalBlocks - existing.count) + addCount <= ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_BLOCKS;
            }
            // Transactional appendData checks exact post-dedup count, sections, and bytes.
            return addCount >= 0 && addCount <= ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS;
        }
        if (addCount > 0 && totalSectionBytes >= maxTotalSectionBytes()) {
            return false;
        }
        int slotScenes = 0;
        for (RetainedScene s : SCENES.values()) {
            if (s.slot == slot) slotScenes++;
        }
        return slotScenes < ClientVfxCodec.BLOCK_SCENE_MAX_PER_SLOT
            && SCENES.size() < ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_SCENES
            && addCount <= ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS
            && totalBlocks + addCount <= ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_BLOCKS;
    }

    private static boolean commitSceneLocked(
        int slot, int sceneId, long key, int keepFlags, int count,
        short[] xs, short[] ys, short[] zs, int[] stateIds, int[] tints, boolean append
    ) {
        RetainedScene sc = SCENES.get(key);
        if (sc == null) {
            RetainedScene fresh = new RetainedScene(slot, sceneId);
            if (!fresh.setData(keepFlags, count, xs, ys, zs, stateIds, tints)) {
                return false;
            }
            SCENES.put(key, fresh);
            return true;
        }
        if (append && sc.count > 0) {
            return sc.appendData(keepFlags, count, xs, ys, zs, stateIds, tints);
        }
        if (!sc.setData(keepFlags, count, xs, ys, zs, stateIds, tints)) {
            return false;
        }
        if (!append) {
            sc.generation = nextSceneGeneration++;
            cancelPendingScreenshotForSceneLocked(slot, sceneId);
            sc.hasHome = false;
            sc.homeX = 0;
            sc.homeY = 0;
            sc.homeZ = 0;
            sc.blockEntities = null;
            sc.beIndexBuilt = false;
            sc.totalBeCount = 0;
            sc.invalidateBeSnapshot();
        }
        return true;
    }

    // in: slot:u32@0, scene_id:u32@4, flags:u32@8, origin:3*f64@12, scale:3*f32@36, yaw:f32@48, tint:u32@52 (56 B)
    private static int syncBlockSceneDraw(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.BLOCK_SCENE_DRAW_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        int flags = HostCallCodec.getLe32(in, 8);
        double ox = Double.longBitsToDouble(HostCallCodec.getLe64(in, 12));
        double oy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 20));
        double oz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 28));
        float sx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 36));
        float sy = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float sz = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        float yaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 48));
        int tint = HostCallCodec.getLe32(in, 52);
        if (slot < 0 || sceneId == 0 || (flags & ~ClientVfxCodec.SCENE_DRAW_FLAGS_MASK) != 0
            || !Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)
            || !ClientVfxCodec.isValidBlockSceneScale(sx, sy, sz)
            || !Float.isFinite(yaw)) {
            return replyBool(out, outCap, false);
        }
        synchronized (LOCK) {
            if (!SCENES.containsKey(sceneKey(slot, sceneId))) return replyBool(out, outCap, false);
            if ((tint & 0xFF) == 0 || sx == 0.0f || sy == 0.0f || sz == 0.0f) return replyBool(out, outCap, true);
            if (SCENE_DRAWS.size() >= ClientVfxCodec.BLOCK_SCENE_MAX_DRAWS_PER_FRAME) {
                return replyBool(out, outCap, false);
            }
            int spaceIndex = Mc264WorldItemText.activeWriSpaceIndex();
            SCENE_DRAWS.add(new SceneDrawCmd(slot, sceneId, flags, ox, oy, oz, sx, sy, sz, yaw, tint, spaceIndex));
            return replyBool(out, outCap, true);
        }
    }

    // in: slot:u32@0, scene_id:u32@4 (8 B)
    private static int syncBlockSceneFree(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.BLOCK_SCENE_FREE_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        if (slot < 0) return replyBool(out, outCap, false);
        if (sceneId == 0) {
            return replyBool(out, outCap, clearSlot(slot) > 0);
        }
        long key = sceneKey(slot, sceneId);
        boolean wasRemoved;
        synchronized (LOCK) {
            removeStagingLocked(key);
            RetainedScene removed = SCENES.remove(key);
            if (removed == null) {
                wasRemoved = false;
            } else {
                totalBlocks = Math.max(0L, totalBlocks - removed.count);
                totalSections = Math.max(0, totalSections - removed.sections.size());
                totalSectionBytes = Math.max(0L, totalSectionBytes - removed.sectionBytes);
                removed.sectionBytes = 0L;
                removed.sections.clear();
                removed.sections.trim();
                removed.enqueueGpuClose();
                cancelPendingScreenshotForSceneLocked(slot, sceneId);
                wasRemoved = true;
            }
        }
        if (wasRemoved) {
            Mc264PosedBlockScene.onSceneFreed(key);
            Mc264ClientBlockCollider.onSceneFreed(key);
            Mc264PosedSpaceRegistry.CLIENT.invalidateAliasesForScene(slot, sceneId);
        }
        return replyBool(out, outCap, wasRemoved);
    }

    // in (64 B orbit):  slot@0, scene_id@4, flags@8, rect(4*f32)@12, yaw@28, pitch@32, panX@36, panY@40, zoom@44, clip(4*f32)@48
    // in (68 B camera): slot@0, scene_id@4, flags@8, rect(4*f32)@12, yaw@28, pitch@32, eyeX@36, eyeY@40, eyeZ@44, fov@48, clip(4*f32)@52
    private static int syncUiBlockScene(Object activeScreen, byte[] in, int inLen, byte[] out, int outCap, long nowNanos) {
        boolean explicitCam = inLen == ClientVfxCodec.UI_BLOCK_SCENE_CAM_SYNC_BYTES;
        if (in == null || (!explicitCam && inLen != ClientVfxCodec.UI_BLOCK_SCENE_SYNC_BYTES)
            || in.length < inLen || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        int flags = HostCallCodec.getLe32(in, 8);
        float rx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        float ry = Float.intBitsToFloat(HostCallCodec.getLe32(in, 16));
        float rw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 20));
        float rh = Float.intBitsToFloat(HostCallCodec.getLe32(in, 24));
        float yaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 28));
        float pitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 32));
        float p0 = Float.intBitsToFloat(HostCallCodec.getLe32(in, 36));
        float p1 = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float p2 = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        float fov = explicitCam ? Float.intBitsToFloat(HostCallCodec.getLe32(in, 48)) : PIP_FOV_DEG;
        int clipOff = explicitCam ? 52 : 48;
        float cx = Float.intBitsToFloat(HostCallCodec.getLe32(in, clipOff));
        float cy = Float.intBitsToFloat(HostCallCodec.getLe32(in, clipOff + 4));
        float cw = Float.intBitsToFloat(HostCallCodec.getLe32(in, clipOff + 8));
        float ch = Float.intBitsToFloat(HostCallCodec.getLe32(in, clipOff + 12));
        int flagMask = explicitCam ? ClientVfxCodec.UI_SCENE_CAMERA_FLAGS_MASK : ClientVfxCodec.UI_SCENE_FLAGS_MASK;
        if (slot < 0 || sceneId == 0 || (flags & ~flagMask) != 0
            || !Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rw) || !Float.isFinite(rh)
            || rw <= 0.0f || rh <= 0.0f
            || rw > ClientVfxCodec.UI_BLOCK_SCENE_MAX_DIM || rh > ClientVfxCodec.UI_BLOCK_SCENE_MAX_DIM
            || !Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(p0) || !Float.isFinite(p1)
            || !Float.isFinite(p2)
            || !Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(cw) || !Float.isFinite(ch)) {
            return replyBool(out, outCap, false);
        }
        if (explicitCam) {
            float maxEye = ClientVfxCodec.UI_BLOCK_SCENE_MAX_EYE;
            if (p0 < -maxEye || p0 > maxEye || p1 < -maxEye || p1 > maxEye || p2 < -maxEye || p2 > maxEye
                || !Float.isFinite(fov)
                || fov < ClientVfxCodec.UI_BLOCK_SCENE_MIN_FOV || fov > ClientVfxCodec.UI_BLOCK_SCENE_MAX_FOV) {
                return replyBool(out, outCap, false);
            }
        } else if (p2 < ClientVfxCodec.UI_BLOCK_SCENE_MIN_ZOOM || p2 > ClientVfxCodec.UI_BLOCK_SCENE_MAX_ZOOM) {
            return replyBool(out, outCap, false);
        }
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null) return replyBool(out, outCap, false);
            if (UI_SCENES.size() >= ClientVfxCodec.UI_BLOCK_SCENE_MAX_PER_FRAME) {
                return replyBool(out, outCap, false);
            }
            long shotToken = 0L;
            if ((flags & ClientVfxCodec.UI_SCENE_SAVE_SCREENSHOT) != 0) {
                shotToken = tryArmScreenshotLocked(slot, sceneId, sc, activeScreen, nowNanos);
            }
            int drawFlags = flags & ~ClientVfxCodec.UI_SCENE_SAVE_SCREENSHOT;
            UI_SCENES.add(new UiSceneCmd(slot, sceneId, drawFlags, rx, ry, rw, rh, yaw, pitch, p0, p1, p2, explicitCam, fov, cx, cy, cw, ch, shotToken));
            return replyBool(out, outCap, true);
        }
    }

    /** Thread-safely removes all retained scenes, staged uploads, and queued draws owned by {@code slot}. */
    static int clearSlot(int slot) {
        int removed = 0;
        synchronized (LOCK) {
            Iterator<Map.Entry<Long, RetainedScene>> it = SCENES.entrySet().iterator();
            while (it.hasNext()) {
                RetainedScene sc = it.next().getValue();
                if (sc.slot == slot) {
                    totalBlocks = Math.max(0L, totalBlocks - sc.count);
                    totalSections = Math.max(0, totalSections - sc.sections.size());
                    totalSectionBytes = Math.max(0L, totalSectionBytes - sc.sectionBytes);
                    sc.sectionBytes = 0L;
                    sc.sections.clear();
                    sc.sections.trim();
                    sc.enqueueGpuClose();
                    it.remove();
                    removed++;
                }
            }
            Iterator<Map.Entry<Long, StagingUpload>> sit = STAGING.entrySet().iterator();
            while (sit.hasNext()) {
                Map.Entry<Long, StagingUpload> e = sit.next();
                if ((int) (e.getKey() >>> 32) == slot) {
                    totalStagingBytes = Math.max(0L, totalStagingBytes - e.getValue().estBytes);
                    sit.remove();
                }
            }
            WORLD_BLOCKS.removeIf(c -> c.slot() == slot);
            SCENE_DRAWS.removeIf(c -> c.slot() == slot);
            UI_SCENES.removeIf(c -> c.slot() == slot);
            if (pendingScreenshot != null && pendingScreenshot.slot() == slot) {
                pendingScreenshot = null;
            }
        }
        Mc264PosedBlockScene.clearSlot(slot);
        Mc264ClientBlockCollider.clearSlot(slot);
        return removed;
    }

    static boolean hasPendingWorldDraws() {
        synchronized (LOCK) {
            return !WORLD_BLOCKS.isEmpty() || !SCENE_DRAWS.isEmpty();
        }
    }

    static boolean hasPendingUiScenes() {
        synchronized (LOCK) {
            return !UI_SCENES.isEmpty();
        }
    }

    static int retainedSceneCount() {
        synchronized (LOCK) {
            return SCENES.size();
        }
    }

    static int retainedTotalBlocks() {
        synchronized (LOCK) {
            return (int) Math.min(Integer.MAX_VALUE, totalBlocks);
        }
    }

    static long retainedTotalBlocksLong() {
        synchronized (LOCK) {
            return totalBlocks;
        }
    }

    static int retainedTotalSections() {
        synchronized (LOCK) {
            return totalSections;
        }
    }

    static int sceneBlockCount(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null ? sc.count : -1;
        }
    }

    static int sceneFlags(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null ? sc.flags : -1;
        }
    }

    static int sceneBlockState(int slot, int sceneId, int x, int y, int z) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null ? sc.getStateId(x, y, z) : 0;
        }
    }

    static int sceneBlockTint(int slot, int sceneId, int x, int y, int z) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null ? sc.getTint(x, y, z) : 0;
        }
    }

    static long retainedTotalSectionBytes() {
        synchronized (LOCK) {
            return totalSectionBytes;
        }
    }

    static long sceneRevision(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null ? sc.revision : -1L;
        }
    }

    static int sceneBoundsRecomputeCount(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null ? sc.boundsRecomputeCount : -1;
        }
    }

    static boolean sceneAllSectionsDirty(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null && sc.allSectionsDirty;
        }
    }

    /** Clears and returns the scene's dirty 16x16x16 section keys (also clears {@code allSectionsDirty}). */
    static long[] drainDirtySections(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null) return new long[0];
            long[] out = sc.dirtySections.toLongArray();
            sc.dirtySections.clear();
            sc.allSectionsDirty = false;
            sc.invalidatePendingDelta();
            return out;
        }
    }

    static boolean scenePreviewDirty(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null && sc.dirty;
        }
    }

    static void clearScenePreviewDirtyForTest(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc != null) sc.dirty = false;
        }
    }

    static void drainPendingClose() {
        GpuBuffer b;
        while ((b = PENDING_CLOSE.poll()) != null) {
            if (!b.isClosed()) {
                b.close();
            }
        }
    }

    /** Immutable copy of a scene's blocks and dirty-section delta for {@link Mc264PosedBlockScene}. */
    record PosedSyncDelta(
        boolean changed,
        long revision,
        int flags,
        int count,
        short[] xs, short[] ys, short[] zs,
        int[] stateIds, int[] tints,
        boolean hasHome, int homeX, int homeY, int homeZ,
        boolean hasBounds, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
        boolean allDirty,
        long[] dirtySections,
        boolean incremental
    ) {}

    private static final PosedSyncDelta UNCHANGED_DELTA = new PosedSyncDelta(
        false, 0L, 0, 0, null, null, null, null, null,
        false, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, false, null, false);

    /** Read-only snapshot of a scene's blocks for {@link Mc264ClientBlockCollider} (never drains {@code dirtySections}). */
    record ColliderSnapshot(
        boolean changed,
        long revision,
        int count,
        short[] xs, short[] ys, short[] zs,
        int[] stateIds
    ) {}

    private static final ColliderSnapshot UNCHANGED_COLLIDER_SNAPSHOT =
        new ColliderSnapshot(false, 0L, 0, null, null, null, null);

    /** Zero-copy frozen section snapshot for {@link Mc264ClientBlockCollider} (never drains {@code dirtySections}). */
    record ColliderSectionSnapshot(
        boolean changed,
        long revision,
        int count,
        Long2ObjectOpenHashMap<SceneSection> sections
    ) {}

    private static final ColliderSectionSnapshot UNCHANGED_COLLIDER_SECTIONS =
        new ColliderSectionSnapshot(false, 0L, 0, null);

    /** Returns {@code null} if absent, {@code UNCHANGED_COLLIDER_SECTIONS} if at {@code lastRevision}, or a COW frozen snapshot. */
    static ColliderSectionSnapshot snapshotSectionsForCollider(int slot, int sceneId, long lastRevision) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null) return null;
            if (sc.geometryRevision == lastRevision) {
                return UNCHANGED_COLLIDER_SECTIONS;
            }
            return new ColliderSectionSnapshot(
                true, sc.geometryRevision, sc.count, sc.freezeSectionSnapshot());
        }
    }

    /** Zero-copy frozen section snapshot for {@link Mc264PosedBlockScene}. */
    record PosedSectionSnapshot(
        boolean changed,
        long revision,
        int flags,
        int count,
        Long2ObjectOpenHashMap<SceneSection> sections,
        boolean hasHome, int homeX, int homeY, int homeZ,
        boolean hasBounds, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
        boolean allDirty,
        long[] dirtySections
    ) {}

    private static final PosedSectionSnapshot UNCHANGED_POSED_SECTIONS = new PosedSectionSnapshot(
        false, 0L, 0, 0, null,
        false, 0, 0, 0, false, 0, 0, 0, 0, 0, 0, false, null);

    /** Returns {@code null} if absent, {@code UNCHANGED_POSED_SECTIONS} if clean, or a COW frozen section snapshot. */
    static PosedSectionSnapshot pollPosedSections(int slot, int sceneId, long lastRevision, boolean forceFull) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null) return null;
            if (!forceFull && sc.revision == lastRevision && !sc.posedAllDirty && sc.posedDirtySections.isEmpty()) {
                return UNCHANGED_POSED_SECTIONS;
            }
            boolean allDirty = forceFull || sc.posedAllDirty;
            long[] dirty = allDirty ? new long[0] : sc.posedDirtySections.toLongArray();
            sc.posedDirtySections.clear();
            sc.posedAllDirty = false;
            return new PosedSectionSnapshot(
                true, sc.revision, sc.flags, sc.count, sc.freezeSectionSnapshot(),
                sc.hasHome, sc.homeX, sc.homeY, sc.homeZ,
                sc.hasBounds, sc.minX, sc.minY, sc.minZ, sc.maxX, sc.maxY, sc.maxZ,
                allDirty, dirty
            );
        }
    }

    /** Returns {@code null} if the scene does not exist, {@code UNCHANGED_COLLIDER_SNAPSHOT} if at {@code lastRevision}, or a block copy. */
    static ColliderSnapshot snapshotForCollider(int slot, int sceneId, long lastRevision) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null) return null;
            if (sc.geometryRevision == lastRevision) {
                return UNCHANGED_COLLIDER_SNAPSHOT;
            }
            int n = sc.count;
            short[] xs = new short[n];
            short[] ys = new short[n];
            short[] zs = new short[n];
            int[] states = new int[n];
            sc.materializeArrays(xs, ys, zs, states, null);
            return new ColliderSnapshot(true, sc.geometryRevision, n, xs, ys, zs, states);
        }
    }

    static boolean hasScene(int slot, int sceneId) {
        synchronized (LOCK) {
            return SCENES.containsKey(sceneKey(slot, sceneId));
        }
    }

    static int[] sceneHome(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null || !sc.hasHome) return null;
            return new int[] { sc.homeX, sc.homeY, sc.homeZ };
        }
    }

    /** Returns {@code null} if the scene does not exist, {@code UNCHANGED_DELTA} if clean, or a snapshot + drained dirty sections. */
    static PosedSyncDelta pollPosedDelta(int slot, int sceneId, long lastRevision, boolean forceFull) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            if (sc == null) return null;
            if (!forceFull && sc.revision == lastRevision && !sc.allSectionsDirty && sc.dirtySections.isEmpty()) {
                return UNCHANGED_DELTA;
            }
            boolean allDirty = forceFull || sc.allSectionsDirty;
            long[] dirty = allDirty ? new long[0] : sc.dirtySections.toLongArray();
            boolean incremental = !allDirty && lastRevision >= 0L && sc.pendingDeltaBaseRevision == lastRevision;
            sc.dirtySections.clear();
            sc.allSectionsDirty = false;
            int n;
            short[] outXs;
            short[] outYs;
            short[] outZs;
            int[] outStates;
            int[] outTints;
            if (incremental) {
                Long2LongOpenHashMap edits = sc.pendingBlockEdits;
                n = edits == null ? 0 : edits.size();
                outXs = new short[n];
                outYs = new short[n];
                outZs = new short[n];
                outStates = new int[n];
                outTints = new int[n];
                if (n > 0) {
                    int i = 0;
                    ObjectIterator<Long2LongMap.Entry> it = edits.long2LongEntrySet().fastIterator();
                    while (it.hasNext()) {
                        Long2LongMap.Entry e = it.next();
                        long pk = e.getLongKey();
                        long val = e.getLongValue();
                        outXs[i] = (short) (pk >>> 32);
                        outYs[i] = (short) (pk >>> 16);
                        outZs[i] = (short) pk;
                        outStates[i] = (int) (val >>> 32);
                        outTints[i] = (int) val;
                        i++;
                    }
                    edits.clear();
                }
            } else {
                if (sc.pendingBlockEdits != null) sc.pendingBlockEdits.clear();
                n = sc.count;
                outXs = new short[n];
                outYs = new short[n];
                outZs = new short[n];
                outStates = new int[n];
                outTints = new int[n];
                sc.materializeArrays(outXs, outYs, outZs, outStates, outTints);
            }
            sc.pendingDeltaBaseRevision = sc.revision;
            return new PosedSyncDelta(
                true, sc.revision, sc.flags, n,
                outXs, outYs, outZs, outStates, outTints,
                sc.hasHome, sc.homeX, sc.homeY, sc.homeZ,
                sc.hasBounds, sc.minX, sc.minY, sc.minZ, sc.maxX, sc.maxY, sc.maxZ,
                allDirty, dirty, incremental
            );
        }
    }

    static void endFrame() {
        synchronized (LOCK) {
            WORLD_BLOCKS.clear();
            SCENE_DRAWS.clear();
            UI_SCENES.clear();
            pendingScreenshot = null;
            uiBeDrawnThisFrame = 0;
        }
        Mc264PosedBlockScene.endFrame();
        drainPendingClose();
    }

    static void reset() {
        synchronized (LOCK) {
            for (RetainedScene sc : SCENES.values()) {
                sc.enqueueGpuClose();
            }
            SCENES.clear();
            STAGING.clear();
            STATE_IS_BE_CACHE.clear();
            totalBlocks = 0L;
            totalSections = 0;
            totalSectionBytes = 0L;
            totalStagingBytes = 0L;
            maxTotalSectionBytesForTest = -1L;
            maxSectionsPerSceneForTest = -1;
            maxStagingEntriesForTest = -1;
            maxStagingBytesForTest = -1L;
            WORLD_BLOCKS.clear();
            SCENE_DRAWS.clear();
            UI_SCENES.clear();
            warnedWorldFail = false;
            warnedUiFail = false;
            warnedGrayscaleFail = false;
            warnedScreenshotFail = false;
            warnedUiBeFail = false;
            warnedBeTickFail = false;
            warnedBeEventFail = false;
            uiBeDrawnThisFrame = 0;
            clientTickCounter = 0L;
            screenEpoch++;
            pendingScreenshot = null;
            lastGestureScreen = null;
            lastGestureNanos = 0L;
            consumedGestureSeq = lastGestureSeq;
            inFlightScreenshotToken = 0L;
            inFlightSinceNanos = 0L;
            hasLastScreenshot = false;
            lastScreenshotAcceptedNanos = 0L;
        }
        Mc264PosedBlockScene.reset();
        Mc264ClientBlockCollider.reset();
        clearSceneLevelCacheIfPopulated();
        drainPendingClose();
    }

    static void close() {
        reset();
        Mc264PosedBlockScene.close();
    }

    // ---- Pure color / math / UV-preserving vertical clip helpers (unit-tested without MC bootstrap) ----

    /** Multiplies ARGB {@code baseArgb}, 8-bit {@code brightness} ({@code 0..255}), and {@code 0xRRGGBBAA} {@code tintRgba}; returns {@code 0xAARRGGBB}. */
    static int multiplyColor(int baseArgb, int brightness, int tintRgba) {
        int br = Math.clamp(brightness, 0, 255);
        int ba = (baseArgb >>> 24) & 0xFF;
        int br0 = (baseArgb >>> 16) & 0xFF;
        int bg0 = (baseArgb >>> 8) & 0xFF;
        int bb0 = baseArgb & 0xFF;
        int tr = (tintRgba >>> 24) & 0xFF;
        int tg = (tintRgba >>> 16) & 0xFF;
        int tb = (tintRgba >>> 8) & 0xFF;
        int ta = tintRgba & 0xFF;
        int r = (br0 * br * tr + 32512) / 65025;
        int g = (bg0 * br * tg + 32512) / 65025;
        int b = (bb0 * br * tb + 32512) / 65025;
        int a = (ba * ta + 127) / 255;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /** Computes perspective camera distance so a sphere of {@code radius} fits inside {@code width x height} at {@code zoom = 1.0}. */
    static float computeFitDistance(float radius, int width, int height, float zoom) {
        float aspect = Math.max(0.1f, (float) width / Math.max(1, height));
        double halfV = Math.toRadians(PIP_FOV_DEG * 0.5);
        double sinV = Math.sin(halfV);
        double sinH = Math.sin(Math.atan(Math.tan(halfV) * aspect));
        double minSin = Math.max(0.05, Math.min(sinV, sinH));
        float base = (float) (Math.max(0.5f, radius) / minSin) * 1.15f;
        return Math.max(0.25f, base / Math.max(ClientVfxCodec.UI_BLOCK_SCENE_MIN_ZOOM, zoom));
    }

    /** Near clipping plane for explicit interior {@code Ui.block_scene_camera} views. */
    static final float UI_SCENE_CAM_Z_NEAR = 0.05f;

    /** Computes a far clipping plane covering the scene bounding sphere from an explicit scene-local eye. */
    static float computeCameraFarPlane(float eyeX, float eyeY, float eyeZ, float cx, float cy, float cz, float radius) {
        double dx = (double) eyeX - cx;
        double dy = (double) eyeY - cy;
        double dz = (double) eyeZ - cz;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return (float) Math.max(256.0d, dist + Math.max(1.0d, radius) * 4.0d);
    }

    /** Builds the view matrix for an explicit scene-local perspective camera (looking along {@code -Z} at {@code 0, 0}). */
    static Matrix4f buildExplicitCameraView(float eyeX, float eyeY, float eyeZ, float yawDeg, float pitchDeg, Matrix4f dst) {
        return dst.identity()
            .rotateX((float) Math.toRadians(pitchDeg))
            .rotateY((float) Math.toRadians(yawDeg))
            .translate(-eyeX, -eyeY, -eyeZ);
    }

    /**
     * Clips a 4-vertex quad (packed as 9 floats/vertex: {@code x, y, z, u, v, r, g, b, a} in {@code in}, length >= 36)
     * against local vertical range {@code [clipMin, clipMax]}.
     *
     * @param mode {@code 0} = plain clamp (no UV change), {@code 1} = {@code GROWUP} ({@code CLIP_UV_ADJUST}),
     *     {@code 2} = {@code RISEUP} ({@code CLIP_UV_BOTTOM_UP})
     * @param isUpFace {@code true} when the quad faces {@code +Y} (capped at {@code clipMax} in {@code GROWUP})
     * @param out destination buffer of at least {@code 72} floats (up to 2 output quads = 8 vertices * 9 floats)
     * @return number of output quads ({@code 0}, {@code 1}, or {@code 2})
     */
    static int clipQuadY(float[] in, float clipMin, float clipMax, int mode, boolean isUpFace, float[] out) {
        if (clipMax - clipMin <= EPS) return 0;
        if (clipMin <= EPS && clipMax >= 1.0f - EPS) {
            System.arraycopy(in, 0, out, 0, 36);
            return 1;
        }
        float qMin = in[1], qMax = in[1];
        for (int i = 1; i < 4; i++) {
            float y = in[i * 9 + 1];
            if (y < qMin) qMin = y;
            if (y > qMax) qMax = y;
        }
        if (mode == 0) {
            if (qMax < clipMin - EPS || qMin > clipMax + EPS) return 0;
            System.arraycopy(in, 0, out, 0, 36);
            for (int i = 0; i < 4; i++) {
                out[i * 9 + 1] = Math.clamp(out[i * 9 + 1], clipMin, clipMax);
            }
            return 1;
        }
        float srcMin;
        float srcMax;
        float yShift;
        if (mode == 2) {
            float span = clipMax - clipMin;
            srcMin = 1.0f - span;
            srcMax = 1.0f;
            yShift = clipMax - 1.0f;
        } else {
            srcMin = clipMin;
            srcMax = clipMax;
            yShift = 0.0f;
            if (isUpFace && (qMax - qMin) <= EPS && qMin > srcMax + EPS) {
                System.arraycopy(in, 0, out, 0, 36);
                for (int i = 0; i < 4; i++) {
                    out[i * 9 + 1] = srcMax;
                }
                return 1;
            }
        }
        if (qMax < srcMin - EPS || qMin > srcMax + EPS) return 0;
        if (qMin >= srcMin - EPS && qMax <= srcMax + EPS) {
            System.arraycopy(in, 0, out, 0, 36);
            for (int i = 0; i < 4; i++) {
                out[i * 9 + 1] = Math.clamp(out[i * 9 + 1], srcMin, srcMax) + yShift;
            }
            return 1;
        }
        float[] tmpA = new float[6 * 9];
        float[] tmpB = new float[6 * 9];
        int nA = clipHalfPlaneY(in, 4, srcMin, true, tmpA);
        if (nA < 3) return 0;
        int nB = clipHalfPlaneY(tmpA, nA, srcMax, false, tmpB);
        if (nB < 3) return 0;
        for (int i = 0; i < nB; i++) {
            tmpB[i * 9 + 1] += yShift;
        }
        if (nB == 3) {
            System.arraycopy(tmpB, 0, out, 0, 27);
            System.arraycopy(tmpB, 18, out, 27, 9);
            return 1;
        }
        if (nB == 4) {
            System.arraycopy(tmpB, 0, out, 0, 36);
            return 1;
        }
        System.arraycopy(tmpB, 0, out, 0, 36);
        System.arraycopy(tmpB, 0, out, 36, 9);
        System.arraycopy(tmpB, 27, out, 45, 9);
        System.arraycopy(tmpB, 36, out, 54, 9);
        System.arraycopy(tmpB, (nB >= 6 ? 45 : 36), out, 63, 9);
        return 2;
    }

    private static int clipHalfPlaneY(float[] poly, int n, float planeY, boolean keepAbove, float[] out) {
        int outN = 0;
        for (int i = 0; i < n; i++) {
            int pIdx = ((i + n - 1) % n) * 9;
            int cIdx = i * 9;
            float py = poly[pIdx + 1];
            float cy = poly[cIdx + 1];
            boolean pIn = keepAbove ? py >= planeY - EPS : py <= planeY + EPS;
            boolean cIn = keepAbove ? cy >= planeY - EPS : cy <= planeY + EPS;
            if (pIn != cIn && outN < 6) {
                float dy = cy - py;
                float t = Math.abs(dy) > 1.0e-7f ? Math.clamp((planeY - py) / dy, 0.0f, 1.0f) : 0.0f;
                int o = outN * 9;
                for (int k = 0; k < 9; k++) {
                    out[o + k] = poly[pIdx + k] + (poly[cIdx + k] - poly[pIdx + k]) * t;
                }
                out[o + 1] = planeY;
                outN++;
            }
            if (cIn && outN < 6) {
                System.arraycopy(poly, cIdx, out, outN * 9, 9);
                outN++;
            }
        }
        return outN;
    }

    // ---- Lightweight BlockAndTintGetter ----

    static int defaultBiomeTint(ColorResolver resolver) {
        if (resolver == BiomeColors.WATER_COLOR_RESOLVER) return DEFAULT_WATER_TINT;
        if (resolver == BiomeColors.FOLIAGE_COLOR_RESOLVER) return DEFAULT_FOLIAGE_TINT;
        return DEFAULT_GRASS_TINT;
    }

    private static final class SceneBlockGetter implements BlockAndTintGetter {
        private final Long2ObjectOpenHashMap<BlockState> map;
        private final ClientLevel level;
        private final boolean biomeTint;
        private final int anchorX;
        private final int anchorY;
        private final int anchorZ;
        private final int minY;
        private final int height;
        private final BlockPos.MutableBlockPos samplePos = new BlockPos.MutableBlockPos();

        SceneBlockGetter(
            Long2ObjectOpenHashMap<BlockState> map,
            ClientLevel level, boolean biomeTint,
            int anchorX, int anchorY, int anchorZ,
            int minY, int height
        ) {
            this.map = map;
            this.level = level;
            this.biomeTint = biomeTint;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.anchorZ = anchorZ;
            this.minY = minY;
            this.height = Math.max(16, height);
        }

        @Override public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }

        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            if (biomeTint && level != null) {
                int wx = anchorX + pos.getX();
                int wy = anchorY + pos.getY();
                int wz = anchorZ + pos.getZ();
                if (level.hasChunk(wx >> 4, wz >> 4)) {
                    samplePos.set(wx, wy, wz);
                    return level.getBlockTint(samplePos, resolver);
                }
            }
            return defaultBiomeTint(resolver);
        }

        @Override public LevelLightEngine getLightEngine() { return LevelLightEngine.EMPTY; }
        @Override public int getBrightness(LightLayer layer, BlockPos pos) { return 15; }
        @Override public int getRawBrightness(BlockPos pos, int subtract) { return Math.max(0, 15 - subtract); }
        @Override public boolean canSeeSky(BlockPos pos) { return true; }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }

        static long packLocal(int x, int y, int z) {
            return ((x & 0x1FFFFFL) << 42) | ((y & 0x1FFFFFL) << 21) | (z & 0x1FFFFFL);
        }

        @Override public BlockState getBlockState(BlockPos pos) {
            BlockState st = map.get(packLocal(pos.getX(), pos.getY(), pos.getZ()));
            return st != null ? st : Blocks.AIR.defaultBlockState();
        }

        @Override public FluidState getFluidState(BlockPos pos) {
            BlockState st = map.get(packLocal(pos.getX(), pos.getY(), pos.getZ()));
            return st != null ? st.getFluidState() : Fluids.EMPTY.defaultFluidState();
        }

        @Override public int getHeight() { return height; }
        @Override public int getMinY() { return minY; }
    }

    private static final class SingleBlockGetter implements BlockAndTintGetter {
        ClientLevel level;
        boolean biomeTint;
        BlockState state = Blocks.AIR.defaultBlockState();
        int wx;
        int wy;
        int wz;
        private final BlockPos.MutableBlockPos samplePos = new BlockPos.MutableBlockPos();

        @Override public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }

        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            if (biomeTint && level != null && level.hasChunk(wx >> 4, wz >> 4)) {
                samplePos.set(wx, wy, wz);
                return level.getBlockTint(samplePos, resolver);
            }
            return defaultBiomeTint(resolver);
        }

        @Override public LevelLightEngine getLightEngine() { return LevelLightEngine.EMPTY; }
        @Override public int getBrightness(LightLayer layer, BlockPos pos) { return 15; }
        @Override public int getRawBrightness(BlockPos pos, int subtract) { return Math.max(0, 15 - subtract); }
        @Override public boolean canSeeSky(BlockPos pos) { return true; }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) {
            return (pos.getX() == 0 && pos.getY() == 0 && pos.getZ() == 0) ? state : Blocks.AIR.defaultBlockState();
        }
        @Override public FluidState getFluidState(BlockPos pos) {
            return (pos.getX() == 0 && pos.getY() == 0 && pos.getZ() == 0)
                ? state.getFluidState() : Fluids.EMPTY.defaultFluidState();
        }
        @Override public int getHeight() { return 384; }
        @Override public int getMinY() { return -64; }
    }

    // ---- Pipeline selection ----

    private static int pipelineIndex(int layer, int depthMode, boolean grayscale) {
        return (layer * DEPTH_MODE_COUNT + depthMode) * 2 + (grayscale ? 1 : 0);
    }

    private static int depthModeFor(boolean depthBias, boolean noDepth, boolean noDepthWrite) {
        if (noDepth) return DEPTH_NONE;
        if (depthBias) return noDepthWrite ? DEPTH_BIAS_NO_WRITE : DEPTH_BIAS;
        return noDepthWrite ? DEPTH_NO_WRITE : DEPTH_DEFAULT;
    }

    private static int layerIndex(ChunkSectionLayer layer) {
        if (layer == ChunkSectionLayer.CUTOUT) return LAYER_CUTOUT;
        if (layer == ChunkSectionLayer.TRANSLUCENT) return LAYER_TRANSLUCENT;
        return LAYER_SOLID;
    }

    private static BlockRenderPipelineVariant variantFor(int layer) {
        return switch (layer) {
            case LAYER_CUTOUT -> BlockRenderPipelineVariant.CUTOUT;
            case LAYER_TRANSLUCENT -> BlockRenderPipelineVariant.TRANSLUCENT;
            default -> BlockRenderPipelineVariant.SOLID;
        };
    }

    private static RenderPipeline getPipeline(int layer, int depthMode, boolean grayscale) {
        int idx = pipelineIndex(layer, depthMode, grayscale);
        RenderPipeline cached = PIPELINES[idx];
        if (cached != null) return cached;
        BlockRenderPipelineVariant variant = variantFor(layer);
        if (depthMode == DEPTH_DEFAULT && !grayscale) {
            cached = RenderPipelines.block(new RenderPipelines.BlockParameters(variant, null));
            PIPELINES[idx] = cached;
            return cached;
        }
        DepthStencilState dss = switch (depthMode) {
            case DEPTH_NO_WRITE -> new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false);
            case DEPTH_BIAS -> new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true, REVERSE_Z_BIAS_SCALE, REVERSE_Z_BIAS_CONST);
            case DEPTH_BIAS_NO_WRITE -> new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false, REVERSE_Z_BIAS_SCALE, REVERSE_Z_BIAS_CONST);
            case DEPTH_NONE -> new DepthStencilState(CompareOp.ALWAYS_PASS, false);
            default -> DepthStencilState.DEFAULT;
        };
        RenderPipeline.Builder b = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath("marrow", "pipeline/block_scene_" + layer + "_" + depthMode + (grayscale ? "_gray" : "")))
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.FOG)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER2)
            .withVertexBinding(0, DefaultVertexFormat.BLOCK)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withVertexShader("core/block")
            .withColorTargetState(variant.nonOitColorTargetState())
            .withDepthStencilState(dss);
        if (grayscale) {
            b.withFragmentShader(Identifier.fromNamespaceAndPath("marrow", "core/block_grayscale"));
        } else {
            b.withFragmentShader("core/block");
        }
        if (variant.hasAlphaCutout()) {
            b.withShaderDefine("ALPHA_CUTOUT", variant.alphaCutoutThreshold());
        }
        cached = b.build();
        PIPELINES[idx] = cached;
        return cached;
    }

    private static CompiledRenderPipeline compilePipeline(
        RenderPass pass, int layer, int depthMode, boolean grayscale, HostCoreRuntime runtime
    ) {
        RenderPipeline rp = getPipeline(layer, depthMode, grayscale);
        try {
            return RenderSystem.getCompiledPipeline(rp, pass.activeSubpass());
        } catch (RuntimeException ex) {
            if (grayscale) {
                if (!warnedGrayscaleFail && runtime != null) {
                    warnedGrayscaleFail = true;
                    runtime.diagnostics().warn(
                        "BLOCK_SCENE_GRAYSCALE_FAIL",
                        "Failed compiling marrow:core/block_grayscale: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                }
                return null;
            }
            throw ex;
        }
    }

    // ---- Scene baking ----

    private static void ensureBaked(
        Mc264WorldItemText wit, Minecraft mc, GpuDevice device,
        RetainedScene scene, int anchorX, int anchorY, int anchorZ
    ) {
        ModelManager mm = mc.getModelManager();
        if (mm == null) return;
        BlockStateModelSet modelSet = mm.getBlockStateModelSet();
        FluidStateModelSet fluidSet = mm.getFluidStateModelSet();
        if (modelSet == null) return;
        boolean biomeTint = (scene.flags & ClientVfxCodec.SCENE_BIOME_TINT) != 0;
        ClientLevel level = mc.level;
        if (!scene.dirty
            && scene.bakedModelSet == modelSet
            && scene.bakedFluidSet == fluidSet
            && (!biomeTint || scene.bakedLevel == level)) {
            return;
        }
        scene.enqueueGpuClose();
        drainPendingClose();
        scene.dirty = false;
        scene.bakedModelSet = modelSet;
        scene.bakedFluidSet = fluidSet;
        scene.bakedLevel = level;
        int n;
        short[] xs;
        short[] ys;
        short[] zs;
        int[] sids;
        int[] ts;
        synchronized (LOCK) {
            if (scene.count == 0 || !scene.hasBounds) return;
            n = scene.count;
            xs = new short[n];
            ys = new short[n];
            zs = new short[n];
            sids = new int[n];
            ts = new int[n];
            scene.materializeArrays(xs, ys, zs, sids, ts);
        }
        Long2ObjectOpenHashMap<BlockState> stateMap = new Long2ObjectOpenHashMap<>(Math.max(16, n));
        BlockState[] resolved = new BlockState[n];
        for (int i = 0; i < n; i++) {
            int sid = sids[i];
            if (sid <= 0 || (ts[i] & 0xFF) == 0) continue;
            BlockState st = wit.resolveBlockState(0L, sid);
            if (st == null) continue;
            resolved[i] = st;
            stateMap.put(SceneBlockGetter.packLocal(xs[i], ys[i], zs[i]), st);
        }
        if (stateMap.isEmpty()) return;

        boolean cull = (scene.flags & ClientVfxCodec.SCENE_CULL_NEIGHBORS) != 0;
        boolean ao = (scene.flags & ClientVfxCodec.SCENE_AMBIENT_OCCLUSION) != 0;
        boolean includeFluid = (scene.flags & ClientVfxCodec.SCENE_NO_FLUID) == 0 && fluidSet != null;

        SceneBlockGetter getter = new SceneBlockGetter(
            stateMap, level, biomeTint, anchorX, anchorY, anchorZ,
            scene.minY - 1, (scene.maxY - scene.minY) + 2);
        ModelBlockRenderer mbr = new ModelBlockRenderer(ao, cull, mc.getBlockColors());
        FluidRenderer fr = includeFluid ? new FluidRenderer(fluidSet) : null;

        ByteBufferBuilder[] allocs = new ByteBufferBuilder[LAYER_COUNT];
        BufferBuilder[] builders = new BufferBuilder[LAYER_COUNT];
        final int[] curTint = { 0xFFFF_FFFF };
        final int[] curPos = { 0, 0, 0 };

        try {
            BlockQuadOutput blockOut = (ox, oy, oz, quad, qi) -> {
                int tint = curTint[0];
                int li = (tint & 0xFF) < 255 ? LAYER_TRANSLUCENT : layerIndex(quad.materialInfo().layer());
                BufferBuilder bb = getOrCreateBuilder(allocs, builders, li, 65_536);
                emitBakedQuad(bb, ox, oy, oz, quad, qi, tint, FULLBRIGHT_LIGHT);
            };
            FluidRenderer.Output fluidOut = (layer, fx, fy, fz, quad, color, brightness, light) -> {
                int tint = curTint[0];
                int li = (tint & 0xFF) < 255 ? LAYER_TRANSLUCENT : layerIndex(layer);
                BufferBuilder bb = getOrCreateBuilder(allocs, builders, li, 16_384);
                float ox = curPos[0] + (fx - (curPos[0] & 15));
                float oy = curPos[1] + (fy - (curPos[1] & 15));
                float oz = curPos[2] + (fz - (curPos[2] & 15));
                int argb = multiplyColor(color, brightness & 0xFF, tint);
                emitUniformQuad(bb, ox, oy, oz, quad, argb, FULLBRIGHT_LIGHT);
            };

            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < n; i++) {
                BlockState st = resolved[i];
                if (st == null) continue;
                int bx = xs[i];
                int by = ys[i];
                int bz = zs[i];
                mpos.set(bx, by, bz);
                curTint[0] = ts[i];
                curPos[0] = bx;
                curPos[1] = by;
                curPos[2] = bz;
                if (fr != null) {
                    FluidState fs = st.getFluidState();
                    if (!fs.isEmpty()) {
                        fr.tesselate(getter, mpos, fluidOut, st, fs);
                    }
                }
                if (st.getRenderShape() == RenderShape.MODEL) {
                    BlockStateModel model = modelSet.get(st);
                    if (model != null) {
                        BlockStateModel radiusModel = Mc264ConnectedRadiusModel.resolveModel(getter, mpos, st, model);
                        mbr.tesselateBlock(Mc264ConnectedModels.wrapOutput(blockOut, getter, mpos, st), bx, by, bz, getter, mpos, st, radiusModel, st.getSeed(mpos));
                    }
                }
            }

            for (int li = 0; li < LAYER_COUNT; li++) {
                BufferBuilder bb = builders[li];
                if (bb == null) continue;
                try (MeshData md = bb.build()) {
                    if (md == null) continue;
                    int ic = md.drawState().indexCount();
                    ByteBuffer vb = md.vertexBuffer();
                    if (ic > 0 && vb.remaining() > 0) {
                        final int layerNum = li;
                        scene.vbos[li] = device.createBuffer(
                            () -> "marrow_block_scene_" + scene.slot + "_" + scene.sceneId + "_l" + layerNum,
                            GpuBuffer.USAGE_VERTEX, vb);
                        scene.indexCounts[li] = ic;
                    }
                }
            }
        } finally {
            for (int li = 0; li < LAYER_COUNT; li++) {
                if (allocs[li] != null) allocs[li].close();
            }
        }
    }

    private static BufferBuilder getOrCreateBuilder(
        ByteBufferBuilder[] allocs, BufferBuilder[] builders, int idx, int initBytes
    ) {
        BufferBuilder bb = builders[idx];
        if (bb == null) {
            ByteBufferBuilder a = new ByteBufferBuilder(initBytes);
            allocs[idx] = a;
            bb = new BufferBuilder(a, PrimitiveTopology.QUADS, DefaultVertexFormat.BLOCK);
            builders[idx] = bb;
        }
        return bb;
    }

    private static void emitBakedQuad(
        BufferBuilder bb, float ox, float oy, float oz,
        BakedQuad quad, QuadInstance qi, int tintRgba, int light
    ) {
        int baseColor = qi.getColor();
        for (int v = 0; v < 4; v++) {
            Vector3fc p = quad.position(v);
            long uv = quad.packedUV(v);
            int argb = multiplyColor(baseColor, qi.getBrightness(v), tintRgba);
            bb.addVertex(ox + p.x(), oy + p.y(), oz + p.z())
                .setColor((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF)
                .setUv(UVPair.unpackU(uv), UVPair.unpackV(uv))
                .setLight(light);
        }
    }

    private static void emitUniformQuad(
        BufferBuilder bb, float ox, float oy, float oz,
        BakedQuad quad, int argb, int light
    ) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        int a = (argb >>> 24) & 0xFF;
        for (int v = 0; v < 4; v++) {
            Vector3fc p = quad.position(v);
            long uv = quad.packedUV(v);
            bb.addVertex(ox + p.x(), oy + p.y(), oz + p.z())
                .setColor(r, g, b, a)
                .setUv(UVPair.unpackU(uv), UVPair.unpackV(uv))
                .setLight(light);
        }
    }

    private static void emitClippedQuad(
        BufferBuilder bb,
        float wx, float wy, float wz,
        float sx, float sy, float sz,
        float ox, float oy, float oz,
        BakedQuad quad, int baseArgb, short b0, short b1, short b2, short b3,
        int tintRgba, int light,
        float clipMin, float clipMax, int clipMode,
        float[] inBuf, float[] outBuf
    ) {
        short[] brs = { b0, b1, b2, b3 };
        for (int v = 0; v < 4; v++) {
            Vector3fc p = quad.position(v);
            long uv = quad.packedUV(v);
            int argb = multiplyColor(baseArgb, brs[v], tintRgba);
            int o = v * 9;
            inBuf[o] = ox + p.x();
            inBuf[o + 1] = oy + p.y();
            inBuf[o + 2] = oz + p.z();
            inBuf[o + 3] = UVPair.unpackU(uv);
            inBuf[o + 4] = UVPair.unpackV(uv);
            inBuf[o + 5] = (argb >>> 16) & 0xFF;
            inBuf[o + 6] = (argb >>> 8) & 0xFF;
            inBuf[o + 7] = argb & 0xFF;
            inBuf[o + 8] = (argb >>> 24) & 0xFF;
        }
        boolean isUp = quad.direction() == Direction.UP;
        int nq = clipQuadY(inBuf, clipMin, clipMax, clipMode, isUp, outBuf);
        for (int q = 0; q < nq; q++) {
            for (int v = 0; v < 4; v++) {
                int o = (q * 4 + v) * 9;
                bb.addVertex(wx + outBuf[o] * sx, wy + outBuf[o + 1] * sy, wz + outBuf[o + 2] * sz)
                    .setColor(
                        Math.clamp(Math.round(outBuf[o + 5]), 0, 255),
                        Math.clamp(Math.round(outBuf[o + 6]), 0, 255),
                        Math.clamp(Math.round(outBuf[o + 7]), 0, 255),
                        Math.clamp(Math.round(outBuf[o + 8]), 0, 255))
                    .setUv(outBuf[o + 3], outBuf[o + 4])
                    .setLight(light);
            }
        }
    }

    // ---- World-space flush (called from Mc264WorldItemText.flushWorldPost) ----

    private record PreparedSceneDraw(
        RetainedScene scene,
        GpuBufferSlice transform,
        boolean forceTranslucent,
        int depthMode,
        boolean grayscale
    ) {}

    @SuppressWarnings("deprecation")
    private static GpuTextureView blockAtlasView(Minecraft mc) {
        TextureHandle atlas = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        return atlas != null ? atlas.textureView() : null;
    }

    private static GpuSampler blockAtlasSampler() {
        return RenderSystem.getSamplerCache().getSampler(
            AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
            FilterMode.LINEAR, FilterMode.NEAREST, true);
    }

    private static GpuSampler lightmapSampler() {
        return RenderSystem.getSamplerCache().getSampler(
            AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
            FilterMode.LINEAR, FilterMode.LINEAR, false);
    }

    static void flushWorldPost(
        Mc264WorldItemText wit, Minecraft mc, HostCoreRuntime runtime,
        GpuDevice device, GpuTextureView color, GpuTextureView depth,
        CameraRenderState camera, Matrix4f projection, ProjectionMatrixBuffer projBuf
    ) {
        drainPendingClose();
        ArrayList<WorldBlockCmd> wbList;
        ArrayList<SceneDrawCmd> sdList;
        synchronized (LOCK) {
            if (WORLD_BLOCKS.isEmpty() && SCENE_DRAWS.isEmpty()) return;
            wbList = WORLD_BLOCKS.isEmpty() ? null : new ArrayList<>(WORLD_BLOCKS);
            sdList = SCENE_DRAWS.isEmpty() ? null : new ArrayList<>(SCENE_DRAWS);
            WORLD_BLOCKS.clear();
            SCENE_DRAWS.clear();
        }
        record ImmBatch(GpuBuffer[] vbos, int[] indexCounts, GpuBufferSlice transform) {}
        ArrayList<ImmBatch> immBatches = null;
        ArrayList<GpuBuffer[]> allImmVbos = null;
        try {
            GpuTextureView atlasView = blockAtlasView(mc);
            GpuTextureView lightView = mc.gameRenderer.levelLightmap();
            if (atlasView == null || lightView == null) return;
            GpuSampler atlasSamp = blockAtlasSampler();
            GpuSampler lightSamp = lightmapSampler();

            Vec3 camPos = camera.pos;
            Matrix4f baseView = new Matrix4f(RenderSystem.getModelViewStack());
            if (camera.viewRotationMatrix != null) {
                baseView.mul(camera.viewRotationMatrix);
            }

            int maxIndexCount = 0;

            if (wbList != null) {
                ModelManager mm = mc.getModelManager();
                BlockStateModelSet modelSet = mm != null ? mm.getBlockStateModelSet() : null;
                FluidStateModelSet fluidSet = mm != null ? mm.getFluidStateModelSet() : null;
                if (modelSet != null) {
                    boolean hasPosed = false;
                    for (int i = 0; i < wbList.size(); i++) {
                        if (wbList.get(i).spaceIndex() > 0) {
                            hasPosed = true;
                            break;
                        }
                    }
                    immBatches = new ArrayList<>(hasPosed ? 4 : 1);
                    allImmVbos = new ArrayList<>(hasPosed ? 4 : 1);
                    if (!hasPosed) {
                        GpuBuffer[] vbos = new GpuBuffer[PIPELINE_COUNT];
                        allImmVbos.add(vbos);
                        int[] counts = new int[PIPELINE_COUNT];
                        int batchMax = buildImmediateBuffers(
                            wit, mc, device, modelSet, fluidSet, camPos, null, wbList, vbos, counts);
                        if (batchMax > 0) {
                            maxIndexCount = Math.max(maxIndexCount, batchMax);
                            immBatches.add(new ImmBatch(vbos, counts,
                                RenderSystem.getDynamicUniforms().writeTransform(baseView)));
                        }
                    } else {
                        // Group immediate world-block draws by posed WRI space index (0 = Pass 0 world, 1..MAX = posed).
                        final int maxSpaces = Mc264PosedSpaceRegistry.MAX_POSED_WRI_SPACES_PER_FRAME;
                        it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<ArrayList<WorldBlockCmd>> bySpace =
                            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
                        for (int i = 0; i < wbList.size(); i++) {
                            WorldBlockCmd cmd = wbList.get(i);
                            int si = cmd.spaceIndex();
                            if (si < 0 || si > maxSpaces) continue;
                            ArrayList<WorldBlockCmd> grp = bySpace.get(si);
                            if (grp == null) {
                                grp = new ArrayList<>();
                                bySpace.put(si, grp);
                            }
                            grp.add(cmd);
                        }
                        for (int si = 0; si <= maxSpaces; si++) {
                            ArrayList<WorldBlockCmd> grp = bySpace.get(si);
                            if (grp == null || grp.isEmpty()) continue;
                            Mc264PosedSpaceRegistry.PosedSpace sp = si > 0 ? wit.wriSpace(si) : null;
                            if (si > 0 && sp == null) continue;
                            Vec3 refOrigin = sp != null
                                ? new Vec3(sp.srcPivotX, sp.srcPivotY, sp.srcPivotZ)
                                : camPos;
                            GpuBuffer[] vbos = new GpuBuffer[PIPELINE_COUNT];
                            allImmVbos.add(vbos);
                            int[] counts = new int[PIPELINE_COUNT];
                            int batchMax = buildImmediateBuffers(
                                wit, mc, device, modelSet, fluidSet, refOrigin, sp, grp, vbos, counts);
                            if (batchMax > 0) {
                                maxIndexCount = Math.max(maxIndexCount, batchMax);
                                Matrix4f mv;
                                if (sp != null) {
                                    mv = new Matrix4f(baseView)
                                        .translate(
                                            (float) (sp.worldOriginX - camPos.x),
                                            (float) (sp.worldOriginY - camPos.y),
                                            (float) (sp.worldOriginZ - camPos.z))
                                        .rotate(new org.joml.Quaternionf(sp.qx, sp.qy, sp.qz, sp.qw))
                                        .scale(sp.scale);
                                } else {
                                    mv = baseView;
                                }
                                immBatches.add(new ImmBatch(vbos, counts,
                                    RenderSystem.getDynamicUniforms().writeTransform(mv)));
                            }
                        }
                    }
                }
            }

            ArrayList<PreparedSceneDraw> prepScenes = null;
            if (sdList != null) {
                prepScenes = new ArrayList<>(sdList.size());
                for (int i = 0; i < sdList.size(); i++) {
                    SceneDrawCmd cmd = sdList.get(i);
                    Mc264PosedSpaceRegistry.PosedSpace sp = cmd.spaceIndex() > 0 ? wit.wriSpace(cmd.spaceIndex()) : null;
                    if (cmd.spaceIndex() > 0 && sp == null) continue;
                    RetainedScene sc;
                    synchronized (LOCK) {
                        sc = SCENES.get(sceneKey(cmd.slot(), cmd.sceneId()));
                    }
                    if (sc == null) continue;
                    double bakeX = sp != null ? sp.srcToWorldX(cmd.ox(), cmd.oy(), cmd.oz()) : cmd.ox();
                    double bakeY = sp != null ? sp.srcToWorldY(cmd.ox(), cmd.oy(), cmd.oz()) : cmd.oy();
                    double bakeZ = sp != null ? sp.srcToWorldZ(cmd.ox(), cmd.oy(), cmd.oz()) : cmd.oz();
                    ensureBaked(wit, mc, device, sc,
                        (int) Math.floor(bakeX), (int) Math.floor(bakeY), (int) Math.floor(bakeZ));
                    int mic = sc.maxIndexCount();
                    if (mic <= 0) continue;
                    if (mic > maxIndexCount) maxIndexCount = mic;

                    // Fresh Matrix4f/Vector4f per call: DynamicGpuDataStorageMapped caches lastData without copying.
                    Matrix4f mv = new Matrix4f(baseView);
                    if (sp != null) {
                        mv.translate(
                            (float) (sp.worldOriginX - camPos.x),
                            (float) (sp.worldOriginY - camPos.y),
                            (float) (sp.worldOriginZ - camPos.z));
                        mv.rotate(new org.joml.Quaternionf(sp.qx, sp.qy, sp.qz, sp.qw));
                        mv.scale(sp.scale);
                        mv.translate(
                            (float) (cmd.ox() - sp.srcPivotX),
                            (float) (cmd.oy() - sp.srcPivotY),
                            (float) (cmd.oz() - sp.srcPivotZ));
                    } else {
                        mv.translate((float) (cmd.ox() - camPos.x), (float) (cmd.oy() - camPos.y), (float) (cmd.oz() - camPos.z));
                    }
                    if (cmd.yawDeg() != 0.0f) {
                        float rad = (float) Math.toRadians(cmd.yawDeg());
                        if ((cmd.flags() & ClientVfxCodec.SCENE_DRAW_ROTATE_CENTER) != 0) {
                            float cx = sc.centerX() * cmd.sx();
                            float cy = sc.centerY() * cmd.sy();
                            float cz = sc.centerZ() * cmd.sz();
                            mv.translate(cx, cy, cz).rotateY(rad).translate(-cx, -cy, -cz);
                        } else {
                            mv.rotateY(rad);
                        }
                    }
                    mv.scale(cmd.sx(), cmd.sy(), cmd.sz());

                    int t = cmd.tintRgba();
                    Vector4f colMod = new Vector4f(
                        ((t >>> 24) & 0xFF) / 255.0f,
                        ((t >>> 16) & 0xFF) / 255.0f,
                        ((t >>> 8) & 0xFF) / 255.0f,
                        (t & 0xFF) / 255.0f);
                    GpuBufferSlice slice = RenderSystem.getDynamicUniforms().writeTransform(mv, colMod);
                    boolean forceTrans = (t & 0xFF) < 255;
                    int dm = depthModeFor(
                        (cmd.flags() & ClientVfxCodec.SCENE_DRAW_DEPTH_BIAS) != 0,
                        (cmd.flags() & ClientVfxCodec.SCENE_DRAW_NO_DEPTH) != 0,
                        (cmd.flags() & ClientVfxCodec.SCENE_DRAW_NO_DEPTH_WRITE) != 0);
                    boolean gray = (cmd.flags() & ClientVfxCodec.SCENE_DRAW_GRAYSCALE) != 0;
                    prepScenes.add(new PreparedSceneDraw(sc, slice, forceTrans, dm, gray));
                }
            }

            if (maxIndexCount <= 0) return;

            RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            GpuBuffer indexBuf = seq.getBuffer(maxIndexCount);

            RenderSystem.backupProjectionMatrix();
            try {
                RenderSystem.setProjectionMatrix(projBuf.getBuffer(projection), ProjectionType.PERSPECTIVE);
                CommandEncoder encoder = device.createCommandEncoder();
                try (RenderPass pass = encoder.createRenderPass(
                    () -> "marrow_block_scenes",
                    RenderPassLayouts.COLOR_DEPTH,
                    color, Optional.empty(),
                    depth, OptionalDouble.empty())) {
                    for (int noDepthPass = 0; noDepthPass <= 1; noDepthPass++) {
                        boolean wantNoDepth = noDepthPass == 1;
                        for (int layer = 0; layer < LAYER_COUNT; layer++) {
                            if (prepScenes != null) {
                                for (int i = 0; i < prepScenes.size(); i++) {
                                    PreparedSceneDraw ps = prepScenes.get(i);
                                    if ((ps.depthMode() == DEPTH_NONE) != wantNoDepth) continue;
                                    for (int srcLayer = 0; srcLayer < LAYER_COUNT; srcLayer++) {
                                        int effLayer = ps.forceTranslucent() ? LAYER_TRANSLUCENT : srcLayer;
                                        if (effLayer != layer) continue;
                                        GpuBuffer vbo = ps.scene().vbos[srcLayer];
                                        int ic = ps.scene().indexCounts[srcLayer];
                                        if (vbo == null || ic <= 0) continue;
                                        drawVbo(pass, effLayer, ps.depthMode(), ps.grayscale(),
                                            ps.transform(), vbo, ic, indexBuf, seq, atlasView, atlasSamp, lightView, lightSamp, runtime);
                                    }
                                }
                            }
                            if (immBatches != null) {
                                for (int bi = 0; bi < immBatches.size(); bi++) {
                                    ImmBatch batch = immBatches.get(bi);
                                    for (int dm = 0; dm < DEPTH_MODE_COUNT; dm++) {
                                        if ((dm == DEPTH_NONE) != wantNoDepth) continue;
                                        for (int g = 0; g <= 1; g++) {
                                            int pi = pipelineIndex(layer, dm, g == 1);
                                            GpuBuffer vbo = batch.vbos()[pi];
                                            int ic = batch.indexCounts()[pi];
                                            if (vbo == null || ic <= 0) continue;
                                            drawVbo(pass, layer, dm, g == 1,
                                                batch.transform(), vbo, ic, indexBuf, seq, atlasView, atlasSamp, lightView, lightSamp, runtime);
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } finally {
                RenderSystem.restoreProjectionMatrix();
            }
        } catch (RuntimeException ex) {
            if (!warnedWorldFail && runtime != null) {
                warnedWorldFail = true;
                runtime.diagnostics().warn(
                    "BLOCK_SCENE_WORLD_FAIL",
                    "Failed rendering world blocks/scenes: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        } finally {
            if (allImmVbos != null) {
                for (int bi = 0; bi < allImmVbos.size(); bi++) {
                    GpuBuffer[] vbos = allImmVbos.get(bi);
                    if (vbos == null) continue;
                    for (GpuBuffer b : vbos) {
                        if (b != null && !b.isClosed()) b.close();
                    }
                }
            }
        }
    }

    private static int buildImmediateBuffers(
        Mc264WorldItemText wit, Minecraft mc, GpuDevice device,
        BlockStateModelSet modelSet, FluidStateModelSet fluidSet,
        Vec3 refOrigin, Mc264PosedSpaceRegistry.PosedSpace posedSpace, ArrayList<WorldBlockCmd> wbList,
        GpuBuffer[] outVbos, int[] outIndexCounts
    ) {
        ClientLevel level = mc.level;
        SingleBlockGetter getter = new SingleBlockGetter();
        getter.level = level;
        ModelBlockRenderer mbr = new ModelBlockRenderer(false, false, mc.getBlockColors());
        FluidRenderer fr = fluidSet != null ? new FluidRenderer(fluidSet) : null;
        ByteBufferBuilder[] allocs = new ByteBufferBuilder[PIPELINE_COUNT];
        BufferBuilder[] builders = new BufferBuilder[PIPELINE_COUNT];
        float[] inBuf = new float[36];
        float[] outBuf = new float[72];
        BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();
        final WorldBlockCmd[] cur = new WorldBlockCmd[1];
        final int[] curLight = { FULLBRIGHT_LIGHT };
        final int[] curDm = { DEPTH_DEFAULT };
        final int[] curClipMode = { 0 };
        final float[] curRel = new float[3];

        try {
            BlockQuadOutput blockOut = (ox, oy, oz, quad, qi) -> {
                WorldBlockCmd c = cur[0];
                Direction dir = quad.direction();
                if (dir != null && (c.cullMask() & (1 << dir.get3DDataValue())) != 0) return;
                int li = (c.tintRgba() & 0xFF) < 255 ? LAYER_TRANSLUCENT : layerIndex(quad.materialInfo().layer());
                boolean gray = (c.flags() & ClientVfxCodec.WORLD_BLOCK_GRAYSCALE) != 0;
                int pi = pipelineIndex(li, curDm[0], gray);
                BufferBuilder bb = getOrCreateBuilder(allocs, builders, pi, 16_384);
                emitClippedQuad(bb, curRel[0], curRel[1], curRel[2], c.sx(), c.sy(), c.sz(),
                    ox, oy, oz, quad, qi.getColor(),
                    qi.getBrightness(0), qi.getBrightness(1), qi.getBrightness(2), qi.getBrightness(3),
                    c.tintRgba(), curLight[0], c.clipYMin(), c.clipYMax(), curClipMode[0], inBuf, outBuf);
            };
            FluidRenderer.Output fluidOut = (layer, fx, fy, fz, quad, color, brightness, light) -> {
                WorldBlockCmd c = cur[0];
                Direction dir = quad.direction();
                if (dir != null && (c.cullMask() & (1 << dir.get3DDataValue())) != 0) return;
                int li = (c.tintRgba() & 0xFF) < 255 ? LAYER_TRANSLUCENT : layerIndex(layer);
                boolean gray = (c.flags() & ClientVfxCodec.WORLD_BLOCK_GRAYSCALE) != 0;
                int pi = pipelineIndex(li, curDm[0], gray);
                BufferBuilder bb = getOrCreateBuilder(allocs, builders, pi, 8_192);
                short br = (short) (brightness & 0xFF);
                emitClippedQuad(bb, curRel[0], curRel[1], curRel[2], c.sx(), c.sy(), c.sz(),
                    fx, fy, fz, quad, color, br, br, br, br,
                    c.tintRgba(), curLight[0], c.clipYMin(), c.clipYMax(), curClipMode[0], inBuf, outBuf);
            };

            for (int i = 0; i < wbList.size(); i++) {
                WorldBlockCmd c = wbList.get(i);
                BlockState st = wit.resolveBlockState(0L, c.stateId());
                if (st == null) continue;
                double sampleX = posedSpace != null ? posedSpace.srcToWorldX(c.x(), c.y(), c.z()) : c.x();
                double sampleY = posedSpace != null ? posedSpace.srcToWorldY(c.x(), c.y(), c.z()) : c.y();
                double sampleZ = posedSpace != null ? posedSpace.srcToWorldZ(c.x(), c.y(), c.z()) : c.z();
                int wx = (int) Math.floor(sampleX);
                int wy = (int) Math.floor(sampleY);
                int wz = (int) Math.floor(sampleZ);
                int fl = c.flags();
                int light;
                if ((fl & ClientVfxCodec.WORLD_BLOCK_FULLBRIGHT) != 0) {
                    light = FULLBRIGHT_LIGHT;
                } else if ((fl & ClientVfxCodec.WORLD_BLOCK_AUTO_LIGHT) != 0 && level != null && level.hasChunk(wx >> 4, wz >> 4)) {
                    lightPos.set(wx, wy, wz);
                    int bl = level.getBrightness(LightLayer.BLOCK, lightPos);
                    int sl = level.getBrightness(LightLayer.SKY, lightPos);
                    light = (sl << 20) | (bl << 4);
                } else {
                    light = (c.skyLight() << 20) | (c.blockLight() << 4);
                }
                getter.state = st;
                getter.biomeTint = (fl & ClientVfxCodec.WORLD_BLOCK_BIOME_TINT) != 0;
                getter.wx = wx;
                getter.wy = wy;
                getter.wz = wz;
                cur[0] = c;
                curLight[0] = light;
                curDm[0] = depthModeFor(
                    (fl & ClientVfxCodec.WORLD_BLOCK_DEPTH_BIAS) != 0,
                    (fl & ClientVfxCodec.WORLD_BLOCK_NO_DEPTH) != 0,
                    false);
                curClipMode[0] = (fl & ClientVfxCodec.WORLD_BLOCK_CLIP_UV_BOTTOM_UP) != 0 ? 2
                    : ((fl & ClientVfxCodec.WORLD_BLOCK_CLIP_UV_ADJUST) != 0 ? 1 : 0);
                curRel[0] = (float) (c.x() - refOrigin.x);
                curRel[1] = (float) (c.y() - refOrigin.y);
                curRel[2] = (float) (c.z() - refOrigin.z);

                if (fr != null && (fl & ClientVfxCodec.WORLD_BLOCK_INCLUDE_FLUID) != 0) {
                    FluidState fs = st.getFluidState();
                    if (!fs.isEmpty()) {
                        fr.tesselate(getter, BlockPos.ZERO, fluidOut, st, fs);
                    }
                }
                if (st.getRenderShape() == RenderShape.MODEL) {
                    BlockStateModel model = modelSet.get(st);
                    if (model != null) {
                        lightPos.set(wx, wy, wz);
                        mbr.tesselateBlock(blockOut, 0.0f, 0.0f, 0.0f, getter, BlockPos.ZERO, st, model, st.getSeed(lightPos));
                    }
                }
            }

            int maxIc = 0;
            for (int pi = 0; pi < PIPELINE_COUNT; pi++) {
                BufferBuilder bb = builders[pi];
                if (bb == null) continue;
                try (MeshData md = bb.build()) {
                    if (md == null) continue;
                    int ic = md.drawState().indexCount();
                    ByteBuffer vb = md.vertexBuffer();
                    if (ic > 0 && vb.remaining() > 0) {
                        final int pIdx = pi;
                        outVbos[pi] = device.createBuffer(() -> "marrow_world_blocks_" + pIdx, GpuBuffer.USAGE_VERTEX, vb);
                        outIndexCounts[pi] = ic;
                        if (ic > maxIc) maxIc = ic;
                    }
                }
            }
            return maxIc;
        } finally {
            for (int pi = 0; pi < PIPELINE_COUNT; pi++) {
                if (allocs[pi] != null) allocs[pi].close();
            }
        }
    }

    private static boolean drawVbo(
        RenderPass pass, int layer, int depthMode, boolean grayscale,
        GpuBufferSlice transform, GpuBuffer vbo, int indexCount,
        GpuBuffer indexBuf, RenderSystem.AutoStorageIndexBuffer seq,
        GpuTextureView atlasView, GpuSampler atlasSamp,
        GpuTextureView lightView, GpuSampler lightSamp,
        HostCoreRuntime runtime
    ) {
        CompiledRenderPipeline cp = compilePipeline(pass, layer, depthMode, grayscale, runtime);
        if (cp == null) return false;
        pass.setPipeline(cp);
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", transform);
        pass.setUniform("Sampler0", atlasView, atlasSamp);
        pass.setUniform("Sampler2", lightView, lightSamp);
        pass.setVertexBuffer(0, vbo.slice());
        pass.setIndexBuffer(indexBuf, seq.type());
        pass.drawIndexed(indexCount, 1, 0, 0, 0);
        return true;
    }

    /** Records an explicit user key or mouse press on the currently active {@link MarrowScreen}. */
    static void recordUserGesture(Object activeScreen) {
        if (activeScreen == null) return;
        recordUserGestureAt(activeScreen, System.nanoTime());
    }

    static void recordUserGestureAt(Object activeScreen, long nowNanos) {
        if (activeScreen == null) return;
        synchronized (LOCK) {
            lastGestureScreen = activeScreen;
            lastGestureNanos = nowNanos;
            lastGestureSeq++;
        }
    }

    /** Cancels any pending isolated scene screenshot when the active client screen changes or closes. */
    static void onScreenChanged(Object newScreen) {
        synchronized (LOCK) {
            screenEpoch++;
            pendingScreenshot = null;
            if (lastGestureScreen != newScreen) {
                lastGestureScreen = null;
            }
        }
    }

    /** Cancels any pending isolated scene screenshot and drops cached gesture screen identity. */
    static void cancelPendingScreenshot() {
        synchronized (LOCK) {
            screenEpoch++;
            pendingScreenshot = null;
            lastGestureScreen = null;
        }
    }

    private static void cancelPendingScreenshotForSceneLocked(int slot, int sceneId) {
        PendingScreenshot p = pendingScreenshot;
        if (p != null && p.slot() == slot && p.sceneId() == sceneId) {
            pendingScreenshot = null;
        }
    }

    static void cancelPendingScreenshotToken(long token) {
        if (token == 0L) return;
        synchronized (LOCK) {
            PendingScreenshot p = pendingScreenshot;
            if (p != null && p.token() == token) {
                pendingScreenshot = null;
            }
        }
    }

    private static boolean isScreenshotInFlightLocked(long nowNanos) {
        if (inFlightScreenshotToken == 0L) return false;
        if (nowNanos - inFlightSinceNanos >= SCREENSHOT_IN_FLIGHT_TIMEOUT_NS) {
            inFlightScreenshotToken = 0L;
            return false;
        }
        return true;
    }

    private static long tryArmScreenshotLocked(int slot, int sceneId, RetainedScene sc, Object activeScreen, long nowNanos) {
        if (activeScreen == null || sc == null) return 0L;
        if (pendingScreenshot != null || isScreenshotInFlightLocked(nowNanos)) return 0L;
        if (hasLastScreenshot && (nowNanos - lastScreenshotAcceptedNanos) < ClientVfxCodec.UI_BLOCK_SCENE_SCREENSHOT_COOLDOWN_NS) {
            return 0L;
        }
        long gestureAge = nowNanos - lastGestureNanos;
        if (lastGestureScreen != activeScreen
            || lastGestureSeq == consumedGestureSeq
            || gestureAge < 0L
            || gestureAge > ClientVfxCodec.UI_BLOCK_SCENE_SCREENSHOT_GESTURE_WINDOW_NS) {
            return 0L;
        }
        consumedGestureSeq = lastGestureSeq;
        hasLastScreenshot = true;
        lastScreenshotAcceptedNanos = nowNanos;
        long token = nextScreenshotToken++;
        pendingScreenshot = new PendingScreenshot(token, slot, sceneId, sc.generation, sc.revision, activeScreen, screenEpoch);
        return token;
    }

    static boolean claimPendingScreenshot(
        long token, int slot, int sceneId, RetainedScene sc, Object activeScreen, int pw, int ph, long nowNanos
    ) {
        if (token == 0L) return false;
        synchronized (LOCK) {
            PendingScreenshot p = pendingScreenshot;
            if (p == null || p.token() != token) return false;
            pendingScreenshot = null;
            if (activeScreen == null || sc == null
                || p.slot() != slot || p.sceneId() != sceneId
                || p.screenEpoch() != screenEpoch || p.screen() != activeScreen
                || SCENES.get(sceneKey(slot, sceneId)) != sc
                || sc.generation != p.sceneGeneration() || sc.revision != p.sceneRevision()
                || pw <= 0 || ph <= 0
                || pw > ClientVfxCodec.UI_BLOCK_SCENE_SCREENSHOT_MAX_PX
                || ph > ClientVfxCodec.UI_BLOCK_SCENE_SCREENSHOT_MAX_PX
                || isScreenshotInFlightLocked(nowNanos)) {
                return false;
            }
            inFlightScreenshotToken = token;
            inFlightSinceNanos = nowNanos;
            return true;
        }
    }

    static void finishScreenshotInFlight(long token) {
        if (token == 0L) return;
        synchronized (LOCK) {
            if (inFlightScreenshotToken == token) {
                inFlightScreenshotToken = 0L;
                inFlightSinceNanos = 0L;
            }
        }
    }

    static PendingScreenshot pendingScreenshotForTest() {
        synchronized (LOCK) {
            return pendingScreenshot;
        }
    }

    static RetainedScene retainedSceneForTest(int slot, int sceneId) {
        synchronized (LOCK) {
            return SCENES.get(sceneKey(slot, sceneId));
        }
    }

    static int syncUiBlockSceneForTest(Object activeScreen, byte[] in, int inLen, byte[] out, int outCap, long nowNanos) {
        return syncUiBlockScene(activeScreen, in, inLen, out, outCap, nowNanos);
    }

    /** Non-owning {@link RenderTarget} wrapper exposing {@link BlockScenePipRenderer}'s color texture to {@link Screenshot#grab}. */
    private static final class BorrowedColorTarget extends RenderTarget {
        BorrowedColorTarget(GpuTexture color, GpuTextureView view, int w, int h) {
            super("marrow_ui_block_scene_shot", color.getFormat(), null);
            this.width = w;
            this.height = h;
            this.colorTexture = color;
            this.colorTextureView = view;
        }

        @Override
        public void destroyBuffers() {
            this.colorTexture = null;
            this.colorTextureView = null;
        }
    }

    private static void captureSceneScreenshot(
        BlockScenePipState state, GpuTexture colorTex, GpuTextureView colorView, int pw, int ph
    ) {
        long token = state.screenshotToken();
        if (token == 0L) return;
        Minecraft mc = state.mc();
        RetainedScene sc = state.scene();
        Object activeScreen = mc != null && mc.gui != null ? mc.gui.screen() : null;
        if (!MarrowScreen.isInstance(activeScreen)) {
            cancelPendingScreenshotToken(token);
            return;
        }
        if (!claimPendingScreenshot(token, sc.slot, sc.sceneId, sc, activeScreen, pw, ph, System.nanoTime())) {
            return;
        }
        if (mc.gameDirectory == null || colorTex == null || colorTex.isClosed()
            || (colorTex.usage() & GpuTexture.USAGE_COPY_SRC) == 0) {
            finishScreenshotInFlight(token);
            return;
        }
        try {
            Screenshot.grab(
                mc.gameDirectory,
                new BorrowedColorTarget(colorTex, colorView, pw, ph),
                msg -> {
                    finishScreenshotInFlight(token);
                    mc.execute(() -> mc.showDebugChat(msg));
                });
        } catch (RuntimeException ex) {
            finishScreenshotInFlight(token);
            HostCoreRuntime runtime = state.runtime();
            if (!warnedScreenshotFail && runtime != null) {
                warnedScreenshotFail = true;
                runtime.diagnostics().warn(
                    "UI_BLOCK_SCENE_SCREENSHOT_FAIL",
                    "Failed saving Ui.block_scene screenshot: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        }
    }

    /** Returns {@code true} when a UI block-scene draw has terrain geometry or opted-in retained block entities. */
    static boolean shouldRenderUiScene(int maxIndexCount, int flags, boolean hasBlockEntities) {
        return maxIndexCount > 0
            || ((flags & ClientVfxCodec.UI_SCENE_BLOCK_ENTITIES) != 0 && hasBlockEntities);
    }

    /** Computes the remaining block-entity submission budget for a single UI block-scene preview. */
    static int computeUiBeBudget(int drawnThisFrame) {
        int left = ClientVfxCodec.UI_BLOCK_SCENE_BE_MAX_PER_FRAME - Math.max(0, drawnThisFrame);
        return Math.max(0, Math.min(ClientVfxCodec.UI_BLOCK_SCENE_BE_MAX_PER_PREVIEW, left));
    }

    /** Builds a scene-local {@link CameraRenderState} matching {@code mv} and {@code proj} without reading the world camera. */
    static CameraRenderState buildUiCameraRenderState(
        Matrix4f mv, Projection proj, boolean explicitCam,
        float eyeX, float eyeY, float eyeZ,
        float yawDeg, float pitchDeg, float zFar
    ) {
        CameraRenderState cam = new CameraRenderState();
        Vec3 pos;
        if (explicitCam) {
            pos = new Vec3(eyeX, eyeY, eyeZ);
        } else {
            Matrix4f inv = new Matrix4f(mv).invert();
            pos = new Vec3(inv.m30(), inv.m31(), inv.m32());
        }
        cam.initialized = true;
        cam.pos = pos;
        cam.blockPos = BlockPos.containing(pos);
        cam.xRot = pitchDeg;
        cam.yRot = yawDeg;
        cam.depthFar = zFar;
        if (cam.projectionMatrix == null) cam.projectionMatrix = new Matrix4f();
        if (proj != null) proj.getMatrix(cam.projectionMatrix);
        if (cam.viewRotationMatrix == null) cam.viewRotationMatrix = new Matrix4f();
        cam.viewRotationMatrix.set(mv).setTranslation(0.0f, 0.0f, 0.0f);
        if (cam.orientation == null) cam.orientation = new org.joml.Quaternionf();
        cam.orientation.setFromUnnormalized(cam.viewRotationMatrix).conjugate();
        return cam;
    }

    private static void warnUiBeFail(HostCoreRuntime runtime, RuntimeException ex) {
        if (!warnedUiBeFail) {
            warnedUiBeFail = true;
            if (runtime != null) {
                runtime.diagnostics().warn(
                    "UI_BLOCK_SCENE_BE_FAIL",
                    "Failed rendering block entity in UI block scene preview: "
                        + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        }
    }

    /**
     * Submits up to {@code budget} non-ticking, scene-local retained block entities from {@code snap}
     * into {@code collector}. Never ticks copies and never queries live world blocks at matching
     * coordinates. Each renderer is isolated so a throwing renderer cannot break the rest of the preview.
     */
    static int submitUiBlockEntities(
        SceneBeSnapshot snap,
        java.util.function.Function<BlockEntity, BlockEntityRenderer<?, ?>> rendererLookup,
        CameraRenderState cam,
        boolean ortho,
        int budget,
        SubmitNodeCollector collector,
        HostCoreRuntime runtime
    ) {
        if (snap == null || rendererLookup == null || cam == null || cam.pos == null
            || collector == null || budget <= 0) {
            return 0;
        }
        SceneBeItem[] items = snap.entries();
        if (items == null || items.length == 0) return 0;
        PoseStack poseStack = null;
        Vec3 camPos = cam.pos;
        int drawn = 0;
        for (int i = 0; i < items.length && drawn < budget; i++) {
            SceneBeItem item = items[i];
            if (item == null) continue;
            BlockEntity be = item.be();
            if (be == null || !be.getType().isValid(be.getBlockState())) continue;
            BlockEntityRenderer<?, ?> renderer;
            try {
                renderer = rendererLookup.apply(be);
            } catch (RuntimeException ex) {
                warnUiBeFail(runtime, ex);
                continue;
            }
            if (renderer == null) continue;
            if (!ortho && !renderer.shouldRenderOffScreen()) {
                double vd = renderer.getViewDistance();
                double dx = (item.x() + 0.5) - camPos.x;
                double dy = (item.y() + 0.5) - camPos.y;
                double dz = (item.z() + 0.5) - camPos.z;
                if (dx * dx + dy * dy + dz * dz > vd * vd) continue;
            }
            if (poseStack == null) poseStack = new PoseStack();
            if (submitSingleUiSceneBeUnchecked(renderer, be, item.x(), item.y(), item.z(),
                camPos, poseStack, collector, cam, runtime)) {
                drawn++;
            }
        }
        return drawn;
    }

    @SuppressWarnings("unchecked")
    private static <E extends BlockEntity, S extends BlockEntityRenderState>
    boolean submitSingleUiSceneBeUnchecked(
        BlockEntityRenderer<?, ?> rawRenderer,
        BlockEntity rawBe,
        int x, int y, int z,
        Vec3 camPos,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        CameraRenderState cam,
        HostCoreRuntime runtime
    ) {
        BlockEntityRenderer<E, S> renderer = (BlockEntityRenderer<E, S>) rawRenderer;
        E be = (E) rawBe;
        try {
            S rs = renderer.createRenderState();
            renderer.extractRenderState(be, rs, 0.0f, camPos, null);
            rs.lightCoords = LightCoordsUtil.FULL_BRIGHT;
            poseStack.pushPose();
            try {
                poseStack.translate((double) x, (double) y, (double) z);
                renderer.submit(rs, poseStack, collector, cam);
            } finally {
                poseStack.popPose();
            }
            return true;
        } catch (RuntimeException ex) {
            warnUiBeFail(runtime, ex);
            return false;
        }
    }

    static boolean hasCachedBeRegsForTest(int slot, int sceneId) {
        synchronized (LOCK) {
            RetainedScene sc = SCENES.get(sceneKey(slot, sceneId));
            return sc != null && sc.cachedBeRegs != null;
        }
    }

    // ---- In-GUI 3D PictureInPictureRenderer (called from Mc264WorldItemText.flushUiEntities) ----

    record BlockScenePipState(
        RetainedScene scene,
        Minecraft mc,
        HostCoreRuntime runtime,
        int x0, int y0, int x1, int y1,
        float yawDeg, float pitchDeg, float panX, float panY, float zoom,
        boolean explicitCam, float fovDeg,
        int flags,
        long screenshotToken,
        ScreenRectangle scissorArea,
        ScreenRectangle bounds
    ) implements PictureInPictureRenderState {
        @Override public float scale() { return 1.0f; }
    }

    static final class BlockScenePipRenderer extends PictureInPictureRenderer<BlockScenePipState> {
        private GpuTexture colorTex;
        private GpuTextureView colorView;
        private GpuTexture depthTex;
        private GpuTextureView depthView;
        private final Projection proj = new Projection();
        private final ProjectionMatrixBuffer projBuf = new ProjectionMatrixBuffer("marrow_ui_block_scene");
        private SubmitNodeStorage beStorage;

        @Override public Class<BlockScenePipState> getRenderStateClass() { return BlockScenePipState.class; }
        @Override protected String getTextureLabel() { return "marrow_ui_block_scene"; }

        @Override
        protected void renderToTexture(BlockScenePipState state, PoseStack poseStack, SubmitNodeCollector collector) {
            // Unused: prepare() draws the retained scene's cached GpuBuffers directly with perspective/ortho projection.
        }

        private void ensureTargets(GpuDevice device, int pw, int ph, boolean needCopySrc) {
            if (colorTex != null && (colorTex.getWidth(0) != pw || colorTex.getHeight(0) != ph
                || (needCopySrc && (colorTex.usage() & GpuTexture.USAGE_COPY_SRC) == 0))) {
                releaseTargets();
            }
            if (colorTex == null) {
                int colorUsage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT
                    | (needCopySrc ? GpuTexture.USAGE_COPY_SRC : 0);
                int depthUsage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_RENDER_ATTACHMENT;
                colorTex = device.createTexture(() -> "marrow_ui_block_scene_color", colorUsage, GpuFormat.RGBA8_UNORM, pw, ph, 1, 1);
                colorView = device.createTextureView(colorTex);
                depthTex = device.createTexture(() -> "marrow_ui_block_scene_depth", depthUsage, GpuFormat.D32_FLOAT, pw, ph, 1, 1);
                depthView = device.createTextureView(depthTex);
            }
        }

        private void releaseTargets() {
            if (colorView != null) { colorView.close(); colorView = null; }
            if (colorTex != null) { colorTex.close(); colorTex = null; }
            if (depthView != null) { depthView.close(); depthView = null; }
            if (depthTex != null) { depthTex.close(); depthTex = null; }
        }

        @Override
        public void prepare(BlockScenePipState state, GuiRenderState guiState, FeatureRenderDispatcher frd, int guiScale) {
            long shotToken = state.screenshotToken();
            boolean wantShot = shotToken != 0L;
            int pw = (state.x1() - state.x0()) * Math.max(1, guiScale);
            int ph = (state.y1() - state.y0()) * Math.max(1, guiScale);
            if (pw <= 0 || ph <= 0) { cancelPendingScreenshotToken(shotToken); return; }
            RetainedScene sc = state.scene();
            int maxIc = sc.maxIndexCount();
            boolean wantBe = (state.flags() & ClientVfxCodec.UI_SCENE_BLOCK_ENTITIES) != 0 && frd != null;
            Minecraft mc = state.mc();
            GpuDevice device = RenderSystem.tryGetDevice();
            if (device == null || mc == null || mc.gameRenderer == null) { cancelPendingScreenshotToken(shotToken); return; }
            SceneBeSnapshot beSnap = null;
            int beBudget = 0;
            if (wantBe) {
                beBudget = computeUiBeBudget(uiBeDrawnThisFrame);
                if (beBudget > 0) {
                    HolderGetter.Provider regs = mc.level != null ? mc.level.registryAccess() : null;
                    beSnap = snapshotBlockEntities(sc.slot, sc.sceneId, regs);
                }
            }
            if (maxIc <= 0 && (beSnap == null || beSnap.entries().length == 0)) { cancelPendingScreenshotToken(shotToken); return; }
            GpuTextureView atlasView = maxIc > 0 ? blockAtlasView(mc) : null;
            GpuTextureView lightView = mc.gameRenderer.lightmap();
            if (lightView == null) lightView = mc.gameRenderer.levelLightmap();
            if ((maxIc > 0 && atlasView == null) || lightView == null) { cancelPendingScreenshotToken(shotToken); return; }
            if (wantShot && (pw > ClientVfxCodec.UI_BLOCK_SCENE_SCREENSHOT_MAX_PX
                || ph > ClientVfxCodec.UI_BLOCK_SCENE_SCREENSHOT_MAX_PX)) {
                cancelPendingScreenshotToken(shotToken);
                wantShot = false;
            }

            ensureTargets(device, pw, ph, wantShot);
            CommandEncoder encoder = device.createCommandEncoder();
            encoder.clearColorAndDepthTextures(colorTex, GuiRenderer.CLEAR_COLOR, depthTex, 0.0d);

            float radius = sc.boundingRadius();
            boolean ortho = (state.flags() & ClientVfxCodec.UI_SCENE_ORTHO) != 0;
            boolean gray = (state.flags() & ClientVfxCodec.UI_SCENE_GRAYSCALE) != 0;
            float zFar;
            Matrix4f mv = new Matrix4f();
            if (state.explicitCam()) {
                float eyeX = state.panX();
                float eyeY = state.panY();
                float eyeZ = state.zoom();
                zFar = computeCameraFarPlane(eyeX, eyeY, eyeZ, sc.centerX(), sc.centerY(), sc.centerZ(), radius);
                proj.setupPerspective(UI_SCENE_CAM_Z_NEAR, zFar, state.fovDeg(), pw, ph);
                RenderSystem.setProjectionMatrix(projBuf.getBuffer(proj), ProjectionType.PERSPECTIVE);
                buildExplicitCameraView(eyeX, eyeY, eyeZ, state.yawDeg(), state.pitchDeg(), mv);
            } else {
                if (ortho) {
                    float span = Math.max(1.0f, radius * 2.3f / state.zoom());
                    float aspect = (float) pw / (float) ph;
                    float ow = aspect >= 1.0f ? span * aspect : span;
                    float oh = aspect >= 1.0f ? span : span / aspect;
                    float zRange = Math.max(100.0f, radius * 8.0f);
                    zFar = zRange;
                    proj.setupOrtho(-zRange, zRange, ow, oh, false);
                    RenderSystem.setProjectionMatrix(projBuf.getBuffer(proj), ProjectionType.ORTHOGRAPHIC);
                    mv.translate(ow * 0.5f + state.panX(), oh * 0.5f + state.panY(), 0.0f);
                } else {
                    float dist = computeFitDistance(radius, pw, ph, state.zoom());
                    float zNear = Math.max(0.05f, Math.min(0.25f, dist * 0.05f));
                    zFar = Math.max(256.0f, dist + radius * 8.0f);
                    proj.setupPerspective(zNear, zFar, PIP_FOV_DEG, pw, ph);
                    RenderSystem.setProjectionMatrix(projBuf.getBuffer(proj), ProjectionType.PERSPECTIVE);
                    mv.translate(state.panX(), state.panY(), -dist);
                }
                mv.rotateX((float) Math.toRadians(state.pitchDeg()));
                mv.rotateY((float) Math.toRadians(state.yawDeg()));
                mv.translate(-sc.centerX(), -sc.centerY(), -sc.centerZ());
            }

            FeatureRenderDispatcher.PreparedFrame preparedBe = null;
            GpuBufferSlice prevLights = null;
            boolean pushedMv = false;
            BlockEntityRenderDispatcher beDisp = beSnap != null ? mc.getBlockEntityRenderDispatcher() : null;
            if (beSnap != null && beDisp != null && beBudget > 0) {
                CameraRenderState cam = buildUiCameraRenderState(
                    mv, proj, state.explicitCam(), state.panX(), state.panY(), state.zoom(),
                    state.yawDeg(), state.pitchDeg(), zFar);
                if (beStorage == null) beStorage = new SubmitNodeStorage();
                int submitted = submitUiBlockEntities(
                    beSnap, beDisp::getRenderer, cam, ortho, beBudget, beStorage, state.runtime());
                uiBeDrawnThisFrame += submitted;
                if (submitted > 0) {
                    try {
                        prevLights = RenderSystem.getShaderLights();
                        if (mc.gameRenderer.lighting() != null) {
                            mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                        }
                        org.joml.Matrix4fStack mvStack = RenderSystem.getModelViewStack();
                        mvStack.pushMatrix();
                        mvStack.set(mv);
                        pushedMv = true;
                        // Prepare outside the RenderPass so StagedVertexBuffer uploads never nest inside a pass.
                        preparedBe = frd.prepareFrame(beStorage);
                    } catch (RuntimeException ex) {
                        beStorage = new SubmitNodeStorage();
                        if (preparedBe != null) { preparedBe.close(); preparedBe = null; }
                        warnUiBeFail(state.runtime(), ex);
                    }
                }
            }

            boolean hasPreparedBe = preparedBe != null && !preparedBe.isEmpty();
            boolean drewAny = false;
            try {
                if (maxIc <= 0 && !hasPreparedBe) { cancelPendingScreenshotToken(shotToken); return; }
                GpuBufferSlice transform = maxIc > 0 ? RenderSystem.getDynamicUniforms().writeTransform(mv) : null;
                RenderSystem.AutoStorageIndexBuffer seq = maxIc > 0 ? RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS) : null;
                GpuBuffer indexBuf = maxIc > 0 ? seq.getBuffer(maxIc) : null;
                GpuSampler atlasSamp = maxIc > 0 ? blockAtlasSampler() : null;
                GpuSampler lightSamp = maxIc > 0 ? lightmapSampler() : null;

                try (RenderPass pass = encoder.createRenderPass(
                    () -> "marrow_ui_block_scene",
                    RenderPassLayouts.COLOR_DEPTH,
                    colorView, Optional.empty(),
                    depthView, OptionalDouble.empty())) {
                    if (maxIc > 0) {
                        for (int li = 0; li < LAYER_TRANSLUCENT; li++) {
                            GpuBuffer vbo = sc.vbos[li];
                            int ic = sc.indexCounts[li];
                            if (vbo == null || ic <= 0) continue;
                            drewAny |= drawVbo(pass, li, DEPTH_DEFAULT, gray, transform, vbo, ic, indexBuf, seq,
                                atlasView, atlasSamp, lightView, lightSamp, state.runtime());
                        }
                    }
                    if (hasPreparedBe) {
                        RenderSystem.bindDefaultUniforms(pass);
                        preparedBe.executeSolid(pass);
                        drewAny = true;
                    }
                    if (maxIc > 0) {
                        GpuBuffer vbo = sc.vbos[LAYER_TRANSLUCENT];
                        int ic = sc.indexCounts[LAYER_TRANSLUCENT];
                        if (vbo != null && ic > 0) {
                            drewAny |= drawVbo(pass, LAYER_TRANSLUCENT, DEPTH_NO_WRITE, gray, transform, vbo, ic, indexBuf, seq,
                                atlasView, atlasSamp, lightView, lightSamp, state.runtime());
                        }
                    }
                    if (hasPreparedBe) {
                        RenderSystem.bindDefaultUniforms(pass);
                        preparedBe.executeTranslucent(pass);
                        preparedBe.executeTranslucentAfterTerrain(pass);
                    }
                }
            } finally {
                if (preparedBe != null) preparedBe.close();
                if (pushedMv) RenderSystem.getModelViewStack().popMatrix();
                if (prevLights != null) RenderSystem.setShaderLights(prevLights);
            }
            if (wantShot) {
                if (drewAny) {
                    captureSceneScreenshot(state, colorTex, colorView, pw, ph);
                } else {
                    cancelPendingScreenshotToken(shotToken);
                }
            }

            GpuSampler blitSamp = RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST);
            guiState.addBlitToCurrentLayer(new BlitRenderState(
                GuiPipeline.TEXTURED_PREMULTIPLIED_ALPHA,
                TextureSetup.singleTexture(colorView, blitSamp),
                state.pose(),
                state.x0(), state.y0(), state.x1(), state.y1(),
                0.0f, 1.0f, 1.0f, 0.0f,
                -1,
                state.scissorArea(),
                null));
        }

        @Override
        public void close() {
            releaseTargets();
            projBuf.close();
            super.close();
        }
    }

    static void flushUiScenes(
        Mc264WorldItemText wit, Minecraft mc, HostCoreRuntime runtime,
        GuiRenderer gr, GuiRenderState guiState
    ) {
        drainPendingClose();
        ArrayList<UiSceneCmd> list;
        synchronized (LOCK) {
            if (UI_SCENES.isEmpty()) return;
            list = new ArrayList<>(UI_SCENES);
            UI_SCENES.clear();
        }
        uiBeDrawnThisFrame = 0;
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) {
            for (int i = 0; i < list.size(); i++) cancelPendingScreenshotToken(list.get(i).screenshotToken());
            return;
        }
        int ax = mc.player != null ? mc.player.getBlockX() : 0;
        int ay = mc.player != null ? mc.player.getBlockY() : 64;
        int az = mc.player != null ? mc.player.getBlockZ() : 0;
        for (int i = 0; i < list.size(); i++) {
            UiSceneCmd cmd = list.get(i);
            int x0 = Math.round(cmd.rx());
            int y0 = Math.round(cmd.ry());
            int x1 = Math.round(cmd.rx() + cmd.rw());
            int y1 = Math.round(cmd.ry() + cmd.rh());
            int bw = x1 - x0;
            int bh = y1 - y0;
            long shotToken = cmd.screenshotToken();
            if (bw <= 0 || bh <= 0
                || bw > ClientVfxCodec.UI_BLOCK_SCENE_MAX_DIM
                || bh > ClientVfxCodec.UI_BLOCK_SCENE_MAX_DIM) {
                cancelPendingScreenshotToken(shotToken);
                continue;
            }
            int sx0 = Math.max(x0, (int) Math.floor(cmd.cx()));
            int sy0 = Math.max(y0, (int) Math.floor(cmd.cy()));
            int sx1 = Math.min(x1, (int) Math.ceil(cmd.cx() + cmd.cw()));
            int sy1 = Math.min(y1, (int) Math.ceil(cmd.cy() + cmd.ch()));
            if (sx1 <= sx0 || sy1 <= sy0) { cancelPendingScreenshotToken(shotToken); continue; }

            RetainedScene sc;
            synchronized (LOCK) {
                sc = SCENES.get(sceneKey(cmd.slot(), cmd.sceneId()));
            }
            if (sc == null) { cancelPendingScreenshotToken(shotToken); continue; }
            try {
                ensureBaked(wit, mc, device, sc, ax, ay, az);
                boolean hasBe = (cmd.flags() & ClientVfxCodec.UI_SCENE_BLOCK_ENTITIES) != 0
                    && sceneHasBlockEntities(sc.slot, sc.sceneId);
                if (!shouldRenderUiScene(sc.maxIndexCount(), cmd.flags(), hasBe)) { cancelPendingScreenshotToken(shotToken); continue; }
                ScreenRectangle scissor = new ScreenRectangle(sx0, sy0, sx1 - sx0, sy1 - sy0);
                ScreenRectangle bounds = PictureInPictureRenderState.getBounds(x0, y0, x1, y1, scissor);
                guiState.reset();
                guiState.addPicturesInPictureState(new BlockScenePipState(
                    sc, mc, runtime, x0, y0, x1, y1,
                    cmd.yawDeg(), cmd.pitchDeg(), cmd.panX(), cmd.panY(), cmd.zoom(),
                    cmd.explicitCam(), cmd.fovDeg(),
                    cmd.flags(), shotToken, scissor, bounds));
                gr.render();
            } catch (RuntimeException ex) {
                cancelPendingScreenshotToken(shotToken);
                guiState.reset();
                if (!warnedUiFail && runtime != null) {
                    warnedUiFail = true;
                    runtime.diagnostics().warn(
                        "UI_BLOCK_SCENE_FAIL",
                        "Failed rendering Ui.block_scene preview: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                }
            }
        }
    }
}