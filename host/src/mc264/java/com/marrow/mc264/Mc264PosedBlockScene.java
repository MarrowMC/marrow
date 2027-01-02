package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreAgent;
import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntUnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.repository.BuiltInPackSource;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FrostedIceBlock;
import net.minecraft.world.level.block.HoneyBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TintedGlassBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.WaterFluid;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Client-only Renderpearl backend for {@code Gpu.block_scene_draw_posed} ({@code 435}) and
 * {@code Gpu.block_scene_home} ({@code 436}).
 *
 * <p>Bakes {@code 16x16x16} sections of retained {@link Mc264BlockScene} scenes asynchronously with
 * vanilla {@link SectionCompiler} into one shared {@code RGBA32_UINT} {@code TerrainVertexBuffer}
 * arena, and draws visible posed section-instances immediately after each vanilla terrain layer
 * using a {@code MARROW_POSED} variant of that layer's {@link RenderPipeline}.
 *
 * <p>Zero OpenGL, zero reflection, and zero extra descriptor bindings. Normal terrain shaders and
 * frames without posed scenes stay completely untouched (single volatile boolean fast path).
 * Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264PosedBlockScene {
    /** Shader define flag injected onto posed {@code core/terrain} pipeline variants. */
    public static final String POSED_DEFINE = "MARROW_POSED";

    /** Per-instance vertex stride in bytes (24 B vanilla chunk info + 80 B pose/light/meta). */
    public static final int INSTANCE_STRIDE = 104;
    /** Minimum {@code tint_rgba} alpha (0..255) for a posed scene to cast Look shadows. */
    public static final int SHADOW_MIN_ALPHA = 128;
    /** Maximum camera-to-section distance (blocks) collected for Bloodstream v2 shadow cascades. */
    private static final double MAX_SHADOW_COLLECT_DIST = 320.0;
    /** Bytes per {@code RGBA32_UINT} texel in {@code TerrainVertexBuffer}. */
    static final int TEXEL_BYTES = 16;
    /** Initial shared {@code TerrainVertexBuffer} capacity (1 MiB = 65,536 texels). */
    static final int INITIAL_ARENA_TEXELS = 65_536;
    /** Hard cap on shared {@code TerrainVertexBuffer} capacity (512 MiB = 33,554,432 texels, clamped to device limit). */
    static final int MAX_ARENA_TEXELS = 32 * 1024 * 1024;
    /** Maximum section uploads committed to the GPU per frame to avoid hitches. */
    private static final int MAX_UPLOADS_PER_FRAME = 128;
    /** Maximum upload bytes committed to the GPU per frame (16 MiB). */
    private static final int MAX_UPLOAD_BYTES_PER_FRAME = 16 * 1024 * 1024;
    /** Soft CPU wall-clock budget per frame for draining completed section uploads (2.5 ms). */
    private static final long MAX_UPLOAD_NANOS_PER_FRAME = 2_500_000L;
    /** Maximum visible section-layer draw records emitted per frame across all poses. */
    private static final int MAX_SECTION_DRAWS_PER_FRAME = 32_768;
    /** Maximum translucent quads individually sorted back-to-front per frame (classic transparency). */
    static final int MAX_SORTED_TRANSLUCENT_QUADS = 16_384;
    /** Maximum scene-local block-light BFS cells per snapshot. */
    private static final int MAX_BLOCK_LIGHT_CELLS = 262_144;
    /** Maximum padded scene AABB volume for full 6-face exterior sky-light BFS. */
    private static final int MAX_SKY_LIGHT_VOLUME = 65_536;
    /** Maximum tracked eased-light entries before stale eviction. */
    private static final int MAX_EASED_LIGHT_ENTRIES = 16_384;
    /** Frames an eased-light entry survives without being drawn. */
    private static final long EASED_LIGHT_TTL_FRAMES = 30L;
    /** Minimum frames between world light re-samples when a section corner has not moved. */
    private static final long LIGHT_RESAMPLE_INTERVAL_FRAMES = 4L;
    /** Frames to retain retired GPU buffers and freed arena ranges before reuse/close. */
    private static final int RETIRE_DELAY_FRAMES = 3;
    /** Number of buffered per-frame dynamic GPU buffers. */
    private static final int RING_FRAMES = 3;
    /** Bounded async bake queue capacity. */
    private static final int BAKE_QUEUE_CAPACITY = 8192;
    /** Soft cap on completed worker builds waiting for GPU upload (provides backpressure). */
    private static final int MAX_COMPLETED_BUILDS = 512;
    /** Conservative half-diagonal of a 16x16x16 section plus 1-block model overhang. */
    private static final double SECTION_BOUND_RADIUS = 14.86;
    /** Exponential easing rate (1/s) for sampled world light per instance. */
    private static final double LIGHT_EASE_RATE = 12.0;

    public static final int LAYER_SOLID = 0;
    public static final int LAYER_CUTOUT = 1;
    public static final int LAYER_TRANSLUCENT = 2;
    public static final int LAYER_COUNT = 3;

    private static final String ATTR_ANCHOR = "layout(location = 2) in ivec2 BufferStartOffsets;";
    private static final String DECODE_ANCHOR =
        "VertexData vertexData = decodeVertex(TerrainVertexBuffer, BufferStartOffsets, gl_VertexIndex);";
    private static final String POS_ANCHOR =
        "vec3 pos = vertexData.position + (ChunkPosition - CameraBlockPos) + CameraOffset;";
    private static final String TEX_ANCHOR = "texCoord0 = vertexData.UV0;";

    private static final String POSED_VSH_DECLS = """
        #ifdef MARROW_POSED
        layout(location = 3) in vec4 MarrowPoseRow0;
        layout(location = 4) in vec4 MarrowPoseRow1;
        layout(location = 5) in vec4 MarrowPoseRow2;
        layout(location = 6) in uvec4 MarrowPoseLight;
        layout(location = 7) in uvec4 MarrowPoseMeta;

        uint marrow_posed_scene_id() {
            return MarrowPoseMeta.z;
        }

        uint marrow_posed_instance_id() {
            return MarrowPoseMeta.w;
        }

        mat3 marrow_posed_basis() {
            return transpose(mat3(MarrowPoseRow0.xyz, MarrowPoseRow1.xyz, MarrowPoseRow2.xyz));
        }

        vec3 marrow_posed_to_camera(vec3 localPos) {
            return vec3(
                dot(MarrowPoseRow0.xyz, localPos) + MarrowPoseRow0.w,
                dot(MarrowPoseRow1.xyz, localPos) + MarrowPoseRow1.w,
                dot(MarrowPoseRow2.xyz, localPos) + MarrowPoseRow2.w
            );
        }

        vec4 marrow_posed_tint() {
            uint t = MarrowPoseMeta.x;
            return vec4(
                float((t >> 24u) & 0xFFu),
                float((t >> 16u) & 0xFFu),
                float((t >> 8u) & 0xFFu),
                float(t & 0xFFu)
            ) * (1.0 / 255.0);
        }

        vec2 marrowPosedUnpackCorner(uint packed16) {
            return vec2(float(packed16 & 0xFFu), float((packed16 >> 8u) & 0xFFu)) * (1.0 / 255.0);
        }

        vec2 marrowPosedBlendLight(vec3 localPos, vec2 bakedUv2) {
            uint lb = MarrowPoseMeta.y;
            vec3 bMin = vec3(float(lb & 31u), float((lb >> 5u) & 31u), float((lb >> 10u) & 31u));
            vec3 bMax = vec3(float((lb >> 15u) & 31u), float((lb >> 20u) & 31u), float((lb >> 25u) & 31u));
            vec3 t = clamp((localPos - bMin) / max(bMax - bMin, vec3(0.001)), vec3(0.0), vec3(1.0));
            vec2 c000 = marrowPosedUnpackCorner(MarrowPoseLight.x & 0xFFFFu);
            vec2 c100 = marrowPosedUnpackCorner(MarrowPoseLight.x >> 16u);
            vec2 c010 = marrowPosedUnpackCorner(MarrowPoseLight.y & 0xFFFFu);
            vec2 c110 = marrowPosedUnpackCorner(MarrowPoseLight.y >> 16u);
            vec2 c001 = marrowPosedUnpackCorner(MarrowPoseLight.z & 0xFFFFu);
            vec2 c101 = marrowPosedUnpackCorner(MarrowPoseLight.z >> 16u);
            vec2 c011 = marrowPosedUnpackCorner(MarrowPoseLight.w & 0xFFFFu);
            vec2 c111 = marrowPosedUnpackCorner(MarrowPoseLight.w >> 16u);
            vec2 c00 = mix(c000, c100, t.x);
            vec2 c10 = mix(c010, c110, t.x);
            vec2 c01 = mix(c001, c101, t.x);
            vec2 c11 = mix(c011, c111, t.x);
            vec2 w = mix(mix(c00, c10, t.y), mix(c01, c11, t.y), t.z);
            return vec2(max(bakedUv2.x, w.x), min(bakedUv2.y, w.y));
        }
        #endif
        """;

    private static final String POSED_LIGHT_INJECT =
        "\n    #ifdef MARROW_POSED\n"
        + "    vertexData.UV2 = marrowPosedBlendLight(vertexData.position, vertexData.UV2);\n"
        + "    #endif";

    private static final String POSED_POS_REPLACE =
        "#ifdef MARROW_POSED\n"
        + "    vec3 pos = marrow_posed_to_camera(vertexData.position);\n"
        + "    #else\n"
        + "    " + POS_ANCHOR + "\n"
        + "    #endif";

    private static final String POSED_TINT_INJECT =
        "#ifdef MARROW_POSED\n"
        + "    vertexColor *= marrow_posed_tint();\n"
        + "    #endif\n    ";

    // Lazy holders avoid initializing Identifier / VertexFormat / SectionCopy on compile-only CPs.
    private static final class Ids {
        static final Identifier TERRAIN_VSH_LOC =
            Identifier.withDefaultNamespace("shaders/core/terrain.vsh");
    }

    private static final class Formats {
        static final VertexFormat POSED_INSTANCE = VertexFormat.builder(1)
            .addAttribute("ChunkPosition", GpuFormat.RGB32_SINT)
            .addAttribute("ChunkVisibility", GpuFormat.R32_FLOAT)
            .addAttribute("BufferStartOffsets", GpuFormat.RG32_SINT)
            .addAttribute("MarrowPoseRow0", GpuFormat.RGBA32_FLOAT)
            .addAttribute("MarrowPoseRow1", GpuFormat.RGBA32_FLOAT)
            .addAttribute("MarrowPoseRow2", GpuFormat.RGBA32_FLOAT)
            .addAttribute("MarrowPoseLight", GpuFormat.RGBA32_UINT)
            .addAttribute("MarrowPoseMeta", GpuFormat.RGBA32_UINT)
            .build();
    }

    private static final class EmptySections {
        static final SectionCopy[] ARRAY = new SectionCopy[27];
    }

    /** Fast-path flag: {@code true} when at least one pose was queued in the current frame. */
    public static volatile boolean hasActivePoses;
    /** Fast-path flag: {@code true} when {@link #prepareFrame} uploaded visible draws for this frame. */
    private static volatile boolean hasPreparedDraws;
    /** {@code true} when a resource pack overrides {@code core/terrain.vsh} or omits required anchors. */
    private static volatile boolean terrainVshOverridden;
    /** {@code true} when compiling a {@code MARROW_POSED} pipeline failed since the last shader reload. */
    private static volatile boolean pipelineCompileFailed;
    /** {@code true} when {@link #prepareFrame} already ran during the current frame. */
    private static boolean preparedThisFrame;
    /** Monotonic epoch bumped on {@link #reset()} / shader reload to discard stale worker outputs. */
    private static final AtomicLong EPOCH = new AtomicLong(1L);
    private static final AtomicLong JOB_SEQ = new AtomicLong(1L);
    private static final AtomicInteger WORKER_NUM = new AtomicInteger(1);

    private static final Object STATE_LOCK = new Object();
    private static final ArrayList<PoseCmd> QUEUED_POSES = new ArrayList<>();
    private static final ArrayList<ResolvedPose> RESOLVED_POSES = new ArrayList<>();
    private static final ArrayList<ResolvedPose> TICKABLE_POSES = new ArrayList<>();
    private static final ArrayList<ResolvedPose> LAST_TICKABLE_POSES = new ArrayList<>();
    private static volatile boolean hasLastTickablePoses;
    private static final ArrayList<ShadowSection> SHADOW_SECTIONS = new ArrayList<>();
    private static boolean preparedHasTransWater;
    private static boolean preparedHasTransNonWater;
    private static final Long2ObjectOpenHashMap<PosedSceneState> SCENE_STATES = new Long2ObjectOpenHashMap<>();
    private static final Long2ObjectOpenHashMap<double[]> LAST_POSE_PIVOTS = new Long2ObjectOpenHashMap<>();
    private static final ConcurrentLinkedQueue<CompiledSectionResult> COMPLETED_BUILDS = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger COMPLETED_BUILDS_COUNT = new AtomicInteger(0);
    private static final ConcurrentLinkedQueue<GpuBuffer> PENDING_CLOSE = new ConcurrentLinkedQueue<>();
    private static final ArrayList<RetiredBuffer> RETIRED_BUFFERS = new ArrayList<>();
    private static final ArrayList<RetiredRange> RETIRED_RANGES = new ArrayList<>();
    private static volatile boolean hasRetiredRanges;
    private static int pendingRetiredTexels;
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> PIPELINE_CACHE = new IdentityHashMap<>();
    private static final Long2ObjectOpenHashMap<EasedLight> EASED_LIGHT = new Long2ObjectOpenHashMap<>();
    private static final ArrayList<PoseCmd> POSES_SCRATCH = new ArrayList<>();
    private static final ArrayList<PendingDraw> SOLID_DRAWS_SCRATCH = new ArrayList<>();
    private static final ArrayList<PendingDraw> CUTOUT_DRAWS_SCRATCH = new ArrayList<>();
    private static final ArrayList<PendingDraw> TRANS_DRAWS_SCRATCH = new ArrayList<>();
    private static final Object META_LOCK = new Object();
    private static final int[] EMPTY_INTS = new int[0];
    private static volatile int[] stateMetaTable = EMPTY_INTS;
    private static BlockStateModelSet lastMetaModelSet;
    private static FluidStateModelSet lastMetaFluidSet;
    static volatile IntUnaryOperator metaProviderForTest;
    private static double lastCamX;
    private static double lastCamY;
    private static double lastCamZ;
    private static boolean hasLastCam;

    private static volatile ThreadPoolExecutor executor;
    private static final ConcurrentLinkedQueue<SectionBufferBuilderPack> PACK_POOL = new ConcurrentLinkedQueue<>();
    private static final CopyOnWriteArrayList<SectionBufferBuilderPack> ALL_PACKS = new CopyOnWriteArrayList<>();

    // Shared TerrainVertexBuffer arena (render thread only).
    private static GpuBuffer arenaBuffer;
    private static final TexelAllocator ARENA_ALLOC = new TexelAllocator(0);
    private static long frameCounter;
    private static long lastFrameNanos;
    private static boolean warnedCompileFail;
    private static boolean warnedArenaFull;
    private static boolean warnedBakeFail;

    // 3-frame ring of per-frame dynamic GPU buffers (render thread only).
    private static final GpuBuffer[] INST_RING = new GpuBuffer[RING_FRAMES];
    private static final GpuBuffer[] IND_RING = new GpuBuffer[RING_FRAMES];
    private static final GpuBuffer[] TIDX_RING = new GpuBuffer[RING_FRAMES];
    private static ByteBuffer instScratch;
    private static ByteBuffer indScratch;
    private static ByteBuffer tidxScratch;
    private static ByteBuffer uploadScratch;
    private static float[] sortDistScratch = new float[0];
    private static int[] sortOrderScratch = new int[0];
    private static int[] sortTmpScratch = new int[0];

    // Prepared draw metadata for the active frame (render thread only).
    private static GpuBuffer activeInstBuf;
    private static GpuBuffer activeIndBuf;
    private static GpuBuffer activeTidxBuf;
    private static int activeMaxSeqIndices;
    private static final int[] LAYER_CMD_OFFSET = new int[LAYER_COUNT];
    private static final int[] LAYER_CMD_COUNT = new int[LAYER_COUNT];
    private static final ArrayList<DrawRun> TRANSLUCENT_CLASSIC_RUNS = new ArrayList<>();
    private static int translucentOitCmdOffset;
    private static int translucentOitCmdCount;
    private static final ArrayList<DirectCmd> DIRECT_SOLID = new ArrayList<>();
    private static final ArrayList<DirectCmd> DIRECT_CUTOUT = new ArrayList<>();
    private static final ArrayList<DirectCmd> DIRECT_TRANSLUCENT_CLASSIC = new ArrayList<>();
    private static final ArrayList<DirectCmd> DIRECT_TRANSLUCENT_OIT = new ArrayList<>();
    private static boolean activeUseIndirect;

    private Mc264PosedBlockScene() {}

    /** Queued pose entry for the current frame. */
    record PoseCmd(
        int slot, int sceneId, int flags,
        double x, double y, double z,
        float pivotX, float pivotY, float pivotZ,
        float qx, float qy, float qz, float qw,
        float scale, int tintRgba, int instance, long anchorBits
    ) {}

    /**
     * World-space resolved pose for the current frame (reusable by Look passes and scene block
     * entity rendering in follow-up milestones).
     */
    public record ResolvedPose(
        int slot, int sceneId, int flags,
        double worldX, double worldY, double worldZ,
        float pivotX, float pivotY, float pivotZ,
        double qx, double qy, double qz, double qw,
        float scale, int tintRgba, int instance
    ) {}

    /**
     * One shadow-eligible posed {@code 16x16x16} section for the current frame (not culled against
     * the camera frustum so behind-camera moving pieces still cast shadows into view).
     */
    public record ShadowSection(
        long identityKey,
        long revision,
        double worldCx, double worldCy, double worldCz,
        double radius,
        int ox, int oy, int oz,
        float[] mat12,
        double qx, double qy, double qz, double qw,
        int tintRgba, int sceneId, int instanceId,
        int solidOff, int solidBaked, int solidIdxCount,
        int cutoutOff, int cutoutBaked, int cutoutIdxCount,
        int transOff, int transBaked, int transIdxCount,
        boolean hasColorShadowCaster
    ) {}

    /** Bloodstream v2 vertex-shader stage rewritten by {@link #rewriteBloodstreamPosedVertex}. */
    public enum BsPosedKind {
        GBUF,
        SHADOW_CUTOUT,
        SHADOW_SOLID
    }

    /**
     * Pure per-cascade posed-scene shadow-cache tracker (zero Minecraft dependencies, unit-tested).
     *
     * <p>Invalidates a cached cascade only when a touching posed section arrives, leaves, changes
     * revision/index counts, or moves/rotates/scales by more than {@code 1} shadow texel, while
     * throttling posed-only rebuilds on far cascades ({@code c == 2} every 2nd frame, {@code c == 3}
     * every 4th frame).
     */
    public static final class PosedShadowCache {
        private record Entry(
            long revision, int solidIdx, int cutoutIdx,
            double cx, double cy, double cz, double radius,
            double qx, double qy, double qz, double qw
        ) {}

        private final Long2ObjectOpenHashMap<Entry> entries = new Long2ObjectOpenHashMap<>();
        private int lastRebuildFrame = Integer.MIN_VALUE / 2;

        public boolean hadEntries() {
            return !entries.isEmpty();
        }

        public void clear() {
            entries.clear();
            lastRebuildFrame = Integer.MIN_VALUE / 2;
        }

        /** Returns the minimum frame interval between posed-only invalidations for cascade {@code c}. */
        public static int minRebuildPeriod(int cascadeIndex) {
            if (cascadeIndex >= 3) return 4;
            if (cascadeIndex == 2) return 2;
            return 1;
        }

        /**
         * Returns the conservative worst-case vertex displacement (blocks) between two poses of a
         * section of bounding radius {@code r0 -> r1}.
         */
        public static double maxDisplacement(
            double x0, double y0, double z0, double r0, double qx0, double qy0, double qz0, double qw0,
            double x1, double y1, double z1, double r1, double qx1, double qy1, double qz1, double qw1
        ) {
            double dx = x1 - x0;
            double dy = y1 - y0;
            double dz = z1 - z0;
            double dPos = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double dot = Math.min(1.0, Math.abs(qx0 * qx1 + qy0 * qy1 + qz0 * qz1 + qw0 * qw1));
            double sinHalf = Math.sqrt(Math.max(0.0, 1.0 - dot * dot));
            double dRot = 2.0 * Math.max(r0, r1) * sinHalf;
            double dScale = Math.abs(r1 - r0);
            return dPos + dRot + dScale;
        }

        /** Returns {@code true} if {@code touching} differs from the cached snapshot by more than {@code texelSize}. */
        public boolean hasChanged(List<ShadowSection> touching, double texelSize) {
            if (touching.size() != entries.size()) return true;
            if (touching.isEmpty()) return false;
            for (int i = 0, n = touching.size(); i < n; i++) {
                ShadowSection s = touching.get(i);
                Entry prev = entries.get(s.identityKey());
                if (prev == null) return true;
                if (prev.revision() != s.revision()
                    || prev.solidIdx() != s.solidIdxCount()
                    || prev.cutoutIdx() != s.cutoutIdxCount()) {
                    return true;
                }
                double disp = maxDisplacement(
                    prev.cx(), prev.cy(), prev.cz(), prev.radius(), prev.qx(), prev.qy(), prev.qz(), prev.qw(),
                    s.worldCx(), s.worldCy(), s.worldCz(), s.radius(), s.qx(), s.qy(), s.qz(), s.qw());
                if (disp > texelSize) return true;
            }
            return false;
        }

        /** Returns {@code true} when a cached cascade should be rebuilt this frame due to posed scenes. */
        public boolean shouldInvalidate(List<ShadowSection> touching, double texelSize, int cascadeIndex, int frame) {
            if (!hasChanged(touching, texelSize)) return false;
            int period = minRebuildPeriod(cascadeIndex);
            return period <= 1 || (frame - lastRebuildFrame) >= period;
        }

        /** Records {@code touching} as the snapshot baked into the cascade on {@code frame}. */
        public void commit(List<ShadowSection> touching, int frame) {
            entries.clear();
            for (int i = 0, n = touching.size(); i < n; i++) {
                ShadowSection s = touching.get(i);
                entries.put(s.identityKey(), new Entry(
                    s.revision(), s.solidIdxCount(), s.cutoutIdxCount(),
                    s.worldCx(), s.worldCy(), s.worldCz(), s.radius(),
                    s.qx(), s.qy(), s.qz(), s.qw()));
            }
            lastRebuildFrame = frame;
        }
    }

    private record RetiredBuffer(GpuBuffer buffer, long retireFrame) {}
    private record RetiredRange(int offsetTexels, int lengthTexels, long retireFrame) {}
    private record DrawRun(int cmdOffset, int cmdCount, boolean sortedIndex) {}
    private record DirectCmd(int indexCount, int firstIndex, int instanceIndex, boolean sortedIndex) {}

    private static final class EasedLight {
        int slot;
        int sceneId;
        int instance;
        long secKey;
        final float[] block = new float[8];
        final float[] sky = new float[8];
        final float[] targetBlock = new float[8];
        final float[] targetSky = new float[8];
        final int[] lastPx = new int[8];
        final int[] lastPy = new int[8];
        final int[] lastPz = new int[8];
        boolean hasSample;
        long lastSampleFrame;
        long lastFrame;
    }

    private static long mixLightKey(int slot, int sceneId, int instance, long secKey) {
        long h = (((long) slot) << 32) ^ (sceneId & 0xFFFF_FFFFL);
        h = (h ^ ((instance & 0xFFFF_FFFFL) * 0x9E37_79B9_7F4A_7C15L)) * 0xBF58_476D_1CE4_E5B9L;
        h ^= Long.rotateLeft(secKey * 0x94D0_49BB_1331_11EBL, 29);
        return h;
    }

    // Per-stateId metadata bits stored in a lock-free flat int[] table guarded on resize/fill by META_LOCK (cleared on reset/reload).
    static final int META_KNOWN = 1;
    static final int META_OPAQUE_FULL = 1 << 1;
    static final int META_WATER_FLUID = 1 << 2;
    static final int META_WATER_CAULDRON = 1 << 3;
    static final int META_COLOR_SHADOW = 1 << 4;
    static final int META_OPAQUE_FULL_NO_FLUID = 1 << 5;
    static final int META_EMISSIVE_SHIFT = 8;
    static final int META_DAMP_SHIFT = 12;
    static final int META_NO_FLUID_EM_SHIFT = 16;
    static final int META_NO_FLUID_DAMP_SHIFT = 20;

    static int packStateMeta(
        boolean opaqueFull, boolean opaqueFullNoFluid,
        boolean isWaterFluid, boolean isWaterCauldron, boolean isColorShadow,
        int rawEm, int rawDamp, int noFluidEm, int noFluidDamp
    ) {
        return META_KNOWN
            | (opaqueFull ? META_OPAQUE_FULL : 0)
            | (opaqueFullNoFluid ? META_OPAQUE_FULL_NO_FLUID : 0)
            | (isWaterFluid ? META_WATER_FLUID : 0)
            | (isWaterCauldron ? META_WATER_CAULDRON : 0)
            | (isColorShadow ? META_COLOR_SHADOW : 0)
            | (Math.clamp(rawEm, 0, 15) << META_EMISSIVE_SHIFT)
            | (Math.clamp(rawDamp, 0, 15) << META_DAMP_SHIFT)
            | (Math.clamp(noFluidEm, 0, 15) << META_NO_FLUID_EM_SHIFT)
            | (Math.clamp(noFluidDamp, 0, 15) << META_NO_FLUID_DAMP_SHIFT);
    }

    static int metaEmissive(int bits, boolean noFluid) {
        return (bits >>> (noFluid ? META_NO_FLUID_EM_SHIFT : META_EMISSIVE_SHIFT)) & 0xF;
    }

    static int metaDampening(int bits, boolean noFluid) {
        return (bits >>> (noFluid ? META_NO_FLUID_DAMP_SHIFT : META_DAMP_SHIFT)) & 0xF;
    }

    static boolean metaOpaqueFull(int bits, boolean noFluid) {
        return (bits & (noFluid ? META_OPAQUE_FULL_NO_FLUID : META_OPAQUE_FULL)) != 0;
    }

    static int stateMetaTableLenForTest() {
        return stateMetaTable.length;
    }

    static void clearStateMetaCache() {
        synchronized (META_LOCK) {
            stateMetaTable = EMPTY_INTS;
        }
    }

    static int stateMeta(int sid) {
        if (sid <= 0) return META_KNOWN;
        IntUnaryOperator testProvider = metaProviderForTest;
        if (testProvider != null) {
            return testProvider.applyAsInt(sid);
        }
        int[] tbl = stateMetaTable;
        if (sid < tbl.length) {
            int hit = tbl[sid];
            if ((hit & META_KNOWN) != 0) return hit;
        }
        int regSize = Block.BLOCK_STATE_REGISTRY.size();
        if (regSize <= 0 || sid >= regSize) {
            return META_KNOWN;
        }
        synchronized (META_LOCK) {
            tbl = stateMetaTable;
            if (sid < tbl.length) {
                int hit = tbl[sid];
                if ((hit & META_KNOWN) != 0) return hit;
            } else {
                tbl = Arrays.copyOf(tbl, Math.max(regSize, sid + 1));
                stateMetaTable = tbl;
            }
            BlockState st = Block.stateById(sid);
            if (st == null || st.isAir()) {
                tbl[sid] = META_KNOWN;
                return META_KNOWN;
            }
            int em = Math.clamp(st.getLightEmission(), 0, 15);
            int damp = Math.clamp(st.getLightDampening(), 0, 15);
            boolean hasFluid = !st.getFluidState().isEmpty();
            boolean isWaterFluid = hasFluid && st.getFluidState().getType() instanceof WaterFluid;
            boolean isWaterCauldron = st.getBlock() == Blocks.WATER_CAULDRON;
            boolean isColorShadow = isColorShadowCasterBlock(st.getBlock());
            boolean opaqueFull = st.getRenderShape() == RenderShape.MODEL
                && st.isSolidRender()
                && st.canOcclude()
                && !st.hasBlockEntity()
                && !hasFluid
                && em == 0
                && damp >= 15;
            int noFluidEm = em;
            int noFluidDamp = damp;
            boolean opaqueFullNoFluid = opaqueFull;
            if (hasFluid) {
                BlockState stripped = SceneSnapshot.applyNoFluidIfNeeded(st, true);
                if (stripped == null || stripped.isAir()) {
                    noFluidEm = 0;
                    noFluidDamp = 0;
                    opaqueFullNoFluid = false;
                } else {
                    noFluidEm = Math.clamp(stripped.getLightEmission(), 0, 15);
                    noFluidDamp = Math.clamp(stripped.getLightDampening(), 0, 15);
                    opaqueFullNoFluid = stripped.getRenderShape() == RenderShape.MODEL
                        && stripped.isSolidRender()
                        && stripped.canOcclude()
                        && !stripped.hasBlockEntity()
                        && stripped.getFluidState().isEmpty()
                        && noFluidEm == 0
                        && noFluidDamp >= 15;
                }
            }
            int bits = packStateMeta(
                opaqueFull, opaqueFullNoFluid, isWaterFluid, isWaterCauldron, isColorShadow,
                em, damp, noFluidEm, noFluidDamp);
            tbl[sid] = bits;
            return bits;
        }
    }

    /** One uploaded layer slice inside the shared {@code TerrainVertexBuffer} arena. */
    static final class LayerGpuSlice {
        final int offsetTexels;
        final int lengthTexels;
        final int bakedTexelOffset;
        final int faceCount;
        final int indexCount;
        final float[] centroids; // nullable; populated for TRANSLUCENT (3 floats per quad)

        LayerGpuSlice(int offsetTexels, int lengthTexels, int bakedTexelOffset, int faceCount, int indexCount, float[] centroids) {
            this.offsetTexels = offsetTexels;
            this.lengthTexels = lengthTexels;
            this.bakedTexelOffset = bakedTexelOffset;
            this.faceCount = faceCount;
            this.indexCount = indexCount;
            this.centroids = centroids;
        }
    }

    /** Uploaded GPU meshes for one {@code 16x16x16} scene section. */
    static final class SectionGpuMesh {
        static final SectionGpuMesh EMPTY = new SectionGpuMesh(0, 0, 0, new LayerGpuSlice[LAYER_COUNT]);
        final int sx;
        final int sy;
        final int sz;
        final LayerGpuSlice[] layers;

        SectionGpuMesh(int sx, int sy, int sz, LayerGpuSlice[] layers) {
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.layers = layers;
        }

        boolean isEmpty() {
            return layers[0] == null && layers[1] == null && layers[2] == null;
        }

        int totalTexels() {
            int t = 0;
            for (int i = 0; i < LAYER_COUNT; i++) {
                if (layers[i] != null) t += layers[i].lengthTexels;
            }
            return t;
        }
    }

    private static final class CompiledLayerData {
        final byte[] bytes;
        final int faceCount;
        final int faceBytes;
        final int indexCount;
        final float[] centroids;

        CompiledLayerData(byte[] bytes, int faceCount, int faceBytes, int indexCount, float[] centroids) {
            this.bytes = bytes;
            this.faceCount = faceCount;
            this.faceBytes = faceBytes;
            this.indexCount = indexCount;
            this.centroids = centroids;
        }
    }

    private static final class CompiledSectionResult {
        final long epoch;
        final long sceneKey;
        final long sectionKey;
        final long jobId;
        final CompiledLayerData[] layers; // null on worker failure

        CompiledSectionResult(long epoch, long sceneKey, long sectionKey, long jobId, CompiledLayerData[] layers) {
            this.epoch = epoch;
            this.sceneKey = sceneKey;
            this.sectionKey = sectionKey;
            this.jobId = jobId;
            this.layers = layers;
        }
    }

    private static final class PosedSceneState {
        final long sceneKey;
        long syncedRevision = -1L;
        BlockStateModelSet bakedModelSet;
        FluidStateModelSet bakedFluidSet;
        ClientLevel bakedLevel;
        boolean bakedCompactQuad;
        boolean bakedAo;
        boolean bakedCutoutLeaves;
        boolean bakedHasHome;
        int bakedHomeX;
        int bakedHomeY;
        int bakedHomeZ;
        SceneSnapshot snapshot;
        final LongOpenHashSet occupiedSections = new LongOpenHashSet();
        final LongOpenHashSet pendingSections = new LongOpenHashSet();
        final Long2LongOpenHashMap inFlightJobs = new Long2LongOpenHashMap();
        final Long2ObjectOpenHashMap<SectionGpuMesh> readySections = new Long2ObjectOpenHashMap<>();
        int uploadedTexels;
        boolean evicted;
        long evictReadyFrame;
        long lastActiveFrame;
        long lastVisibleFrame;
        double lastPoseX, lastPoseY, lastPoseZ;
        double lastPivotX, lastPivotY, lastPivotZ;
        double lastR00 = 1.0, lastR01, lastR02;
        double lastR10, lastR11 = 1.0, lastR12;
        double lastR20, lastR21, lastR22 = 1.0;
        double lastScale = 1.0;
        boolean hasLastPose;

        PosedSceneState(long sceneKey) {
            this.sceneKey = sceneKey;
            this.inFlightJobs.defaultReturnValue(0L);
        }

        boolean isComplete() {
            if (!pendingSections.isEmpty() || !inFlightJobs.isEmpty()) return false;
            return readySections.size() >= occupiedSections.size();
        }
    }

    private static final class PendingDraw {
        final int instanceIndex;
        final int indexCount;
        final int faceCount;
        final float[] centroids;
        final double distSq;
        final float camLx;
        final float camLy;
        final float camLz;
        int sortedFirstIndex = -1;

        PendingDraw(int instanceIndex, int indexCount, int faceCount, float[] centroids,
                    double distSq, float camLx, float camLy, float camLz) {
            this.instanceIndex = instanceIndex;
            this.indexCount = indexCount;
            this.faceCount = faceCount;
            this.centroids = centroids;
            this.distSq = distSq;
            this.camLx = camLx;
            this.camLy = camLy;
            this.camLz = camLz;
        }
    }

    /** Subclass exposing {@link RenderPipeline}'s protected constructor to preserve exact {@link ShaderDefines}. */
    private static final class PosedRenderPipeline extends RenderPipeline {
        PosedRenderPipeline(RenderPipeline base, Identifier loc, ShaderDefines defines) {
            super(
                loc,
                base.getShaders(),
                defines,
                base.getBindGroupLayouts(),
                base.getColorTargetStates().toArray(new ColorTargetState[0]),
                base.getDepthStencilState(),
                base.getPolygonMode(),
                base.isCull(),
                new VertexFormat[] { Formats.POSED_INSTANCE },
                base.getPrimitiveTopology(),
                base.pushConstantSize()
            );
        }
    }

    // ---- Pure first-fit coalescing texel allocator (unit-tested without GPU) ----

    static final class TexelAllocator {
        private int capacity;
        private int used;
        private int[] freeOff = new int[16];
        private int[] freeLen = new int[16];
        private int freeCount;

        TexelAllocator(int initialCapacity) {
            this.capacity = initialCapacity;
            if (initialCapacity > 0) {
                freeOff[0] = 0;
                freeLen[0] = initialCapacity;
                freeCount = 1;
            }
        }

        int capacity() { return capacity; }
        int used() { return used; }

        void reset() {
            capacity = 0;
            used = 0;
            freeCount = 0;
        }

        void growTo(int newCapacity) {
            if (newCapacity <= capacity) return;
            int added = newCapacity - capacity;
            int oldCap = capacity;
            capacity = newCapacity;
            if (freeCount > 0 && freeOff[freeCount - 1] + freeLen[freeCount - 1] == oldCap) {
                freeLen[freeCount - 1] += added;
            } else {
                ensureFreeCap(freeCount + 1);
                freeOff[freeCount] = oldCap;
                freeLen[freeCount] = added;
                freeCount++;
            }
        }

        /** Allocates {@code len} contiguous texels, or returns {@code -1} when full. */
        int alloc(int len) {
            if (len <= 0) return 0;
            for (int i = 0; i < freeCount; i++) {
                int fl = freeLen[i];
                if (fl >= len) {
                    int off = freeOff[i];
                    if (fl == len) {
                        System.arraycopy(freeOff, i + 1, freeOff, i, freeCount - i - 1);
                        System.arraycopy(freeLen, i + 1, freeLen, i, freeCount - i - 1);
                        freeCount--;
                    } else {
                        freeOff[i] = off + len;
                        freeLen[i] = fl - len;
                    }
                    used += len;
                    return off;
                }
            }
            return -1;
        }

        void free(int off, int len) {
            if (len <= 0 || off < 0 || off + len > capacity) return;
            used = Math.max(0, used - len);
            int pos = 0;
            while (pos < freeCount && freeOff[pos] < off) pos++;
            boolean mergePrev = pos > 0 && freeOff[pos - 1] + freeLen[pos - 1] == off;
            boolean mergeNext = pos < freeCount && off + len == freeOff[pos];
            if (mergePrev && mergeNext) {
                freeLen[pos - 1] += len + freeLen[pos];
                System.arraycopy(freeOff, pos + 1, freeOff, pos, freeCount - pos - 1);
                System.arraycopy(freeLen, pos + 1, freeLen, pos, freeCount - pos - 1);
                freeCount--;
            } else if (mergePrev) {
                freeLen[pos - 1] += len;
            } else if (mergeNext) {
                freeOff[pos] = off;
                freeLen[pos] += len;
            } else {
                ensureFreeCap(freeCount + 1);
                System.arraycopy(freeOff, pos, freeOff, pos + 1, freeCount - pos);
                System.arraycopy(freeLen, pos, freeLen, pos + 1, freeCount - pos);
                freeOff[pos] = off;
                freeLen[pos] = len;
                freeCount++;
            }
        }

        private void ensureFreeCap(int need) {
            if (freeOff.length >= need) return;
            int nc = Math.max(need, freeOff.length * 2);
            freeOff = Arrays.copyOf(freeOff, nc);
            freeLen = Arrays.copyOf(freeLen, nc);
        }
    }

    // ---- Shader reload & pure GLSL rewrite ----

    /** Called from {@link TerrainShaderHooks#beginReload} during {@code ShaderManager.loadConfigs}. */
    static void onShaderReloadBegin(ResourceManager rm) {
        boolean overridden = true;
        if (rm != null) {
            try {
                Optional<Resource> opt = rm.getResource(Ids.TERRAIN_VSH_LOC);
                if (opt.isPresent()) {
                    Resource res = opt.get();
                    if (BuiltInPackSource.VANILLA_ID.equals(res.sourcePackId())) {
                        String src = res.readAllAsString();
                        overridden = !hasPosedVertexAnchors(src);
                    }
                }
            } catch (IOException | RuntimeException ex) {
                overridden = true;
            }
        }
        terrainVshOverridden = overridden;
    }

    /** Called from {@link TerrainShaderAccel#onShaderConfigsApplied} after a shader reload finishes. */
    static void onShaderConfigsApplied() {
        PIPELINE_CACHE.clear();
        pipelineCompileFailed = false;
        warnedCompileFail = false;
    }

    /** Returns {@code true} when {@code source} contains every anchor required by {@link #rewritePosedTerrainVertex}. */
    static boolean hasPosedVertexAnchors(String source) {
        if (source == null) return false;
        String norm = source.indexOf('\r') >= 0 ? source.replace("\r\n", "\n") : source;
        int attr = norm.indexOf(ATTR_ANCHOR);
        if (attr < 0) return false;
        int dec = norm.indexOf(DECODE_ANCHOR, attr);
        if (dec < 0) return false;
        int pos = norm.indexOf(POS_ANCHOR, dec);
        if (pos < 0) return false;
        return norm.indexOf(TEX_ANCHOR, pos) >= 0;
    }

    /**
     * Pure GLSL rewrite transforming a {@code core/terrain.vsh} (vanilla, {@link TerrainShaderAccel}-rewritten,
     * or {@link TerrainShaderHooks}-composed) into its {@code MARROW_POSED} variant.
     *
     * <p>Called only from {@link TerrainShaderAccel#transformBeforeCompile} when {@code defines}
     * includes {@link #POSED_DEFINE}, so normal terrain shaders remain byte-identical.
     */
    static String rewritePosedTerrainVertex(String source) {
        if (source == null) return null;
        String norm = source.indexOf('\r') >= 0 ? source.replace("\r\n", "\n") : source;
        if (norm.contains("MarrowPoseRow0")) return norm;
        int attr = norm.indexOf(ATTR_ANCHOR);
        if (attr < 0) return source;
        int dec = norm.indexOf(DECODE_ANCHOR, attr);
        if (dec < 0) return source;
        int pos = norm.indexOf(POS_ANCHOR, dec);
        if (pos < 0) return source;
        int tex = norm.indexOf(TEX_ANCHOR, pos);
        if (tex < 0) return source;

        int afterAttr = attr + ATTR_ANCHOR.length();
        int afterDec = dec + DECODE_ANCHOR.length();
        int afterPos = pos + POS_ANCHOR.length();
        StringBuilder sb = new StringBuilder(norm.length() + POSED_VSH_DECLS.length() + 512);
        sb.append(norm, 0, afterAttr);
        sb.append('\n').append(POSED_VSH_DECLS);
        sb.append(norm, afterAttr, afterDec);
        sb.append(POSED_LIGHT_INJECT);
        sb.append(norm, afterDec, pos);
        sb.append(POSED_POS_REPLACE);
        sb.append(norm, afterPos, tex);
        sb.append(POSED_TINT_INJECT);
        sb.append(norm, tex, norm.length());
        return sb.toString();
    }

    private static final String BS_POSED_DECLS = """
        #ifndef MARROW_POSED
        #define MARROW_POSED 1
        #endif
        layout(location = 3) in vec4 MarrowPoseRow0;
        layout(location = 4) in vec4 MarrowPoseRow1;
        layout(location = 5) in vec4 MarrowPoseRow2;
        layout(location = 6) in uvec4 MarrowPoseLight;
        layout(location = 7) in uvec4 MarrowPoseMeta;

        uint marrow_posed_scene_id() { return MarrowPoseMeta.z; }
        uint marrow_posed_instance_id() { return MarrowPoseMeta.w; }
        mat3 marrow_posed_basis() {
            return transpose(mat3(MarrowPoseRow0.xyz, MarrowPoseRow1.xyz, MarrowPoseRow2.xyz));
        }
        vec3 marrow_posed_to_camera(vec3 localPos) {
            return vec3(
                dot(MarrowPoseRow0.xyz, localPos) + MarrowPoseRow0.w,
                dot(MarrowPoseRow1.xyz, localPos) + MarrowPoseRow1.w,
                dot(MarrowPoseRow2.xyz, localPos) + MarrowPoseRow2.w
            );
        }
        vec4 marrow_posed_tint() {
            uint t = MarrowPoseMeta.x;
            return vec4(
                float((t >> 24u) & 0xFFu),
                float((t >> 16u) & 0xFFu),
                float((t >> 8u) & 0xFFu),
                float(t & 0xFFu)
            ) * (1.0 / 255.0);
        }
        vec2 marrowPosedUnpackCorner01(uint packed16) {
            return clamp(vec2(float(packed16 & 0xFFu), float((packed16 >> 8u) & 0xFFu)) * (1.0 / 240.0), vec2(0.0), vec2(1.0));
        }
        vec2 marrowPosedBlendLight01(vec3 localPos, vec2 bakedLight01) {
            uint lb = MarrowPoseMeta.y;
            vec3 bMin = vec3(float(lb & 31u), float((lb >> 5u) & 31u), float((lb >> 10u) & 31u));
            vec3 bMax = vec3(float((lb >> 15u) & 31u), float((lb >> 20u) & 31u), float((lb >> 25u) & 31u));
            vec3 t = clamp((localPos - bMin) / max(bMax - bMin, vec3(0.001)), vec3(0.0), vec3(1.0));
            vec2 c000 = marrowPosedUnpackCorner01(MarrowPoseLight.x & 0xFFFFu);
            vec2 c100 = marrowPosedUnpackCorner01(MarrowPoseLight.x >> 16u);
            vec2 c010 = marrowPosedUnpackCorner01(MarrowPoseLight.y & 0xFFFFu);
            vec2 c110 = marrowPosedUnpackCorner01(MarrowPoseLight.y >> 16u);
            vec2 c001 = marrowPosedUnpackCorner01(MarrowPoseLight.z & 0xFFFFu);
            vec2 c101 = marrowPosedUnpackCorner01(MarrowPoseLight.z >> 16u);
            vec2 c011 = marrowPosedUnpackCorner01(MarrowPoseLight.w & 0xFFFFu);
            vec2 c111 = marrowPosedUnpackCorner01(MarrowPoseLight.w >> 16u);
            vec2 c00 = mix(c000, c100, t.x);
            vec2 c10 = mix(c010, c110, t.x);
            vec2 c01 = mix(c001, c101, t.x);
            vec2 c11 = mix(c011, c111, t.x);
            vec2 w = mix(mix(c00, c10, t.y), mix(c01, c11, t.y), t.z);
            return vec2(max(bakedLight01.x, w.x), min(bakedLight01.y, w.y));
        }
        """;

    /**
     * Pure GLSL 450 rewrite converting a (possibly {@link TerrainShaderHooks}-composed) Bloodstream v2
     * terrain vertex shader into its {@code MARROW_POSED} variant with zero extra descriptor bindings.
     */
    public static String rewriteBloodstreamPosedVertex(String source, BsPosedKind kind) {
        if (source == null || kind == null) return source;
        String out = source.indexOf('\r') >= 0 ? source.replace("\r\n", "\n") : source;
        if (out.contains("MarrowPoseRow0")) return out;
        if (!out.contains(ATTR_ANCHOR)) {
            throw new IllegalArgumentException("Missing BufferStartOffsets anchor in Bloodstream " + kind);
        }
        out = out.replace(ATTR_ANCHOR, ATTR_ANCHOR + "\n" + BS_POSED_DECLS);

        String tvDec = "BsTerrainVertex tv = bsDecodeTerrainFull(u1, BufferStartOffsets, gl_VertexIndex);";
        if (out.contains(tvDec)) {
            out = out.replace(tvDec, tvDec + "\n    tv.light = marrowPosedBlendLight01(tv.localPos, tv.light);");
        }
        String thTvDec = "BsTerrainVertex marrowThTv = bsDecodeTerrainFull(u1, BufferStartOffsets, gl_VertexIndex);";
        if (out.contains(thTvDec)) {
            out = out.replace(thTvDec, thTvDec + "\n    marrowThTv.light = marrowPosedBlendLight01(marrowThTv.localPos, marrowThTv.light);");
        }

        String waveLine = "worldRel += bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel));";
        String suffix = " + vec3(ChunkPosition - bs.camBlockPos.xyz) + bs.camOffset.xyz;";
        String[] localVars = { "marrowThLocal", "marrowThV.localPos", "tv.localPos", "localPos" };
        boolean replacedPos = false;
        for (String lv : localVars) {
            String target = "vec3 worldRel = " + lv + suffix;
            if (out.contains(target)) {
                out = out.replace(target, "vec3 marrowPosedBase = " + lv + ";\n    vec3 worldRel = marrow_posed_to_camera(marrowPosedBase);");
                replacedPos = true;
                break;
            }
        }
        if (!replacedPos) {
            throw new IllegalArgumentException("Missing worldRel anchor in Bloodstream " + kind);
        }
        if (out.contains(waveLine)) {
            out = out.replace(waveLine,
                "worldRel = marrow_posed_to_camera(marrowPosedBase + bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel)));");
        }
        if (kind == BsPosedKind.GBUF) {
            out = out.replace("vTintAo = vec4(tv.tint, vanillaAo);",
                "vTintAo = vec4(tv.tint * marrow_posed_tint().rgb, vanillaAo);");
            out = out.replace("vGeoNormal = tv.geoNormal;",
                "vGeoNormal = safeNormalize(marrow_posed_basis() * tv.geoNormal, vec3(0.0, 1.0, 0.0));");
            out = out.replace("vTangent = tv.tangent;",
                "vTangent = vec4(safeNormalize(marrow_posed_basis() * tv.tangent.xyz, vec3(1.0, 0.0, 0.0)), tv.tangent.w);");
        } else if (kind == BsPosedKind.SHADOW_CUTOUT) {
            out = out.replace("vTint = tv.tint;", "vTint = tv.tint * marrow_posed_tint().rgb;");
        }
        return out;
    }

    /** Pure availability predicate (unit-tested without a live {@link Minecraft} instance). */
    static boolean isAvailableForState(
        boolean vshOverridden,
        boolean vanillaPipeFailed,
        boolean bsZipActive,
        boolean bsNativeActive,
        boolean bsPosedFailed,
        boolean shaderpackOrGbuffer
    ) {
        if (vshOverridden || bsZipActive) return false;
        if (bsNativeActive) return !bsPosedFailed;
        return !vanillaPipeFailed && !shaderpackOrGbuffer;
    }

    /** Returns {@code true} when a pose with {@code flags} and {@code tintRgba} may cast Look shadows. */
    public static boolean isShadowEligible(int flags, int tintRgba) {
        return (flags & (ClientVfxCodec.SCENE_POSE_PREPARE | ClientVfxCodec.SCENE_POSE_NO_SHADOW)) == 0
            && (tintRgba & 0xFF) >= SHADOW_MIN_ALPHA;
    }

    /** Returns {@code true} when posed terrain rendering is supported right now (vanilla or native Bloodstream v2). */
    static boolean isAvailable(Minecraft mc) {
        if (mc == null || mc.level == null) return false;
        return isAvailableForState(
            terrainVshOverridden,
            pipelineCompileFailed,
            Mc264Adapter.isBloodstreamZipActive(),
            Mc264Adapter.isBloodstreamNativeActive(),
            Mc264Adapter.isBloodstreamPosedFailed(),
            TerrainShaderAccel.isShaderpackOrGbufferActive()
        );
    }

    static void setTerrainVshOverriddenForTest(boolean overridden) {
        terrainVshOverridden = overridden;
    }

    static boolean isTerrainVshOverridden() {
        return terrainVshOverridden;
    }

    // ---- Sync-call entry points (435, 436) ----

    // in: slot:u32@0, count:u32@4, poses[count]*80@8 -> out: readyCount:u32@0
    static int syncDrawPosed(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 8 || out == null || outCap < 4) return -1;
        int slot = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        if (slot < 0 || count < 0 || count > ClientVfxCodec.BLOCK_SCENE_MAX_POSED_PER_FRAME
            || inLen != 8 + count * ClientVfxCodec.BLOCK_SCENE_POSE_BYTES) {
            return -1;
        }
        if (count == 0) {
            HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        if (mc != null && !isAvailable(mc)) {
            HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        if (mc == null && (terrainVshOverridden || pipelineCompileFailed)) {
            HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        Mc264Adapter ad = mc != null ? Mc264Adapter.activeAdapter() : null;
        int ready = 0;
        synchronized (STATE_LOCK) {
            for (int i = 0; i < count && QUEUED_POSES.size() < ClientVfxCodec.BLOCK_SCENE_MAX_POSED_PER_FRAME; i++) {
                int o = 8 + i * ClientVfxCodec.BLOCK_SCENE_POSE_BYTES;
                int sceneId = HostCallCodec.getLe32(in, o);
                int flags = HostCallCodec.getLe32(in, o + 4);
                double x = Double.longBitsToDouble(HostCallCodec.getLe64(in, o + 8));
                double y = Double.longBitsToDouble(HostCallCodec.getLe64(in, o + 16));
                double z = Double.longBitsToDouble(HostCallCodec.getLe64(in, o + 24));
                float px = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 32));
                float py = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 36));
                float pz = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 40));
                float qx = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 44));
                float qy = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 48));
                float qz = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 52));
                float qw = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 56));
                float scale = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 60));
                int tint = HostCallCodec.getLe32(in, o + 64);
                int instance = HostCallCodec.getLe32(in, o + 68);
                long anchorBits = HostCallCodec.getLe64(in, o + 72);

                if (sceneId == 0 || !ClientVfxCodec.isValidScenePoseFlags(flags, anchorBits)
                    || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz)
                    || !Float.isFinite(scale) || scale < 0.0f || scale > ClientVfxCodec.BLOCK_SCENE_MAX_SCALE
                    || !ClientVfxCodec.isValidUnitQuaternion(qx, qy, qz, qw)) {
                    continue;
                }
                double effX = x;
                double effY = y;
                double effZ = z;
                double[] effQuat = new double[] { qx, qy, qz, qw };
                if ((flags & ClientVfxCodec.SCENE_POSE_ANCHORED) != 0 && mc != null) {
                    Entity anchor = ad != null ? ad.resolveClientEntityForGlow(anchorBits) : null;
                    if (anchor == null || anchor.isRemoved()) continue;
                    Vec3 ep = anchor.getPosition(partialTickForSync(mc));
                    double[] p3 = new double[] { x, y, z };
                    if ((flags & ClientVfxCodec.SCENE_POSE_ANCHOR_TURN) != 0) {
                        applyAnchorYaw(p3, effQuat, anchor.getPreciseBodyRotation(partialTickForSync(mc)));
                    }
                    effX = p3[0] + ep.x;
                    effY = p3[1] + ep.y;
                    effZ = p3[2] + ep.z;
                }
                if (!Mc264BlockScene.hasScene(slot, sceneId)) continue;

                QUEUED_POSES.add(new PoseCmd(
                    slot, sceneId, flags, x, y, z, px, py, pz, qx, qy, qz, qw, scale, tint, instance, anchorBits));
                long pKey = Mc264BlockScene.sceneKey(slot, sceneId);
                double[] prevPiv = LAST_POSE_PIVOTS.get(pKey);
                if (prevPiv == null) {
                    LAST_POSE_PIVOTS.put(pKey, new double[] { px, py, pz });
                } else {
                    prevPiv[0] = px;
                    prevPiv[1] = py;
                    prevPiv[2] = pz;
                }
                hasActivePoses = true;
                if (mc != null) {
                    if (ensureSceneScheduledLocked(mc, slot, sceneId, effX, effY, effZ, px, py, pz,
                        effQuat[0], effQuat[1], effQuat[2], effQuat[3], scale)) {
                        ready++;
                    }
                } else if (Mc264BlockScene.sceneBlockCount(slot, sceneId) == 0) {
                    ready++;
                }
            }
        }
        HostCallCodec.putLe32(out, 0, ready);
        return 4;
    }

    private static float partialTickForSync(Minecraft mc) {
        return mc.getDeltaTracker() != null ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false) : 0.0f;
    }

    // ---- Scene scheduling & async SectionCompiler baking ----

    private static boolean ensureSceneScheduledLocked(
        Minecraft mc, int slot, int sceneId,
        double poseX, double poseY, double poseZ,
        double pivX, double pivY, double pivZ,
        double qx, double qy, double qz, double qw,
        double scale
    ) {
        ModelManager mm = mc.getModelManager();
        ClientLevel level = mc.level;
        if (mm == null || level == null) return false;
        BlockStateModelSet modelSet = mm.getBlockStateModelSet();
        FluidStateModelSet fluidSet = mm.getFluidStateModelSet();
        if (modelSet == null || fluidSet == null) return false;
        boolean compact = TerrainShaderAccel.compactQuadActive;
        boolean ao = mc.options != null && Boolean.TRUE.equals(mc.options.ambientOcclusion().get());
        boolean cutoutLeaves = mc.options == null || Boolean.TRUE.equals(mc.options.cutoutLeaves().get());
        boolean hasSky = level.dimensionType().hasSkyLight();

        long key = Mc264BlockScene.sceneKey(slot, sceneId);
        PosedSceneState st = SCENE_STATES.get(key);
        if (st == null) {
            st = new PosedSceneState(key);
            SCENE_STATES.put(key, st);
        }
        st.lastPoseX = poseX;
        st.lastPoseY = poseY;
        st.lastPoseZ = poseZ;
        st.lastPivotX = pivX;
        st.lastPivotY = pivY;
        st.lastPivotZ = pivZ;
        double qLen = Math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
        if (qLen > 0.0 && Double.isFinite(qLen)) {
            double inv = 1.0 / qLen;
            double nqx = qx * inv, nqy = qy * inv, nqz = qz * inv, nqw = qw * inv;
            st.lastR00 = 1.0 - 2.0 * (nqy * nqy + nqz * nqz);
            st.lastR01 = 2.0 * (nqx * nqy - nqz * nqw);
            st.lastR02 = 2.0 * (nqx * nqz + nqy * nqw);
            st.lastR10 = 2.0 * (nqx * nqy + nqz * nqw);
            st.lastR11 = 1.0 - 2.0 * (nqx * nqx + nqz * nqz);
            st.lastR12 = 2.0 * (nqy * nqz - nqx * nqw);
            st.lastR20 = 2.0 * (nqx * nqz - nqy * nqw);
            st.lastR21 = 2.0 * (nqy * nqz + nqx * nqw);
            st.lastR22 = 1.0 - 2.0 * (nqx * nqx + nqy * nqy);
        }
        st.lastScale = scale;
        st.hasLastPose = true;

        if (lastMetaModelSet != null && (lastMetaModelSet != modelSet || lastMetaFluidSet != fluidSet)) {
            clearStateMetaCache();
        }
        lastMetaModelSet = modelSet;
        lastMetaFluidSet = fluidSet;
        boolean formatChanged = st.bakedModelSet != modelSet
            || st.bakedFluidSet != fluidSet
            || st.bakedCompactQuad != compact;
        boolean envChanged = formatChanged
            || st.bakedLevel != level
            || st.bakedAo != ao
            || st.bakedCutoutLeaves != cutoutLeaves;

        Mc264BlockScene.PosedSectionSnapshot delta = Mc264BlockScene.pollPosedSections(
            slot, sceneId, st.syncedRevision, envChanged || st.snapshot == null);
        if (delta == null) {
            removeSceneStateLocked(key);
            return false;
        }
        if (delta.changed()) {
            boolean homeChanged = st.bakedHasHome != delta.hasHome()
                || st.bakedHomeX != delta.homeX()
                || st.bakedHomeY != delta.homeY()
                || st.bakedHomeZ != delta.homeZ();
            boolean fullRebuild = envChanged || homeChanged || delta.allDirty() || st.snapshot == null;
            SceneSnapshot prevSnap = st.snapshot;
            SceneSnapshot nextSnap = SceneSnapshot.build(delta, prevSnap, hasSky, fullRebuild);
            st.snapshot = nextSnap;
            st.syncedRevision = delta.revision();
            st.bakedModelSet = modelSet;
            st.bakedFluidSet = fluidSet;
            st.bakedLevel = level;
            st.bakedCompactQuad = compact;
            st.bakedAo = ao;
            st.bakedCutoutLeaves = cutoutLeaves;
            st.bakedHasHome = delta.hasHome();
            st.bakedHomeX = delta.homeX();
            st.bakedHomeY = delta.homeY();
            st.bakedHomeZ = delta.homeZ();

            st.occupiedSections.clear();
            st.occupiedSections.addAll(nextSnap.occupiedSections);

            if (formatChanged) {
                // Atlas UVs or vertex packing changed; old GPU meshes cannot be drawn safely.
                retireAllSections(st);
                st.inFlightJobs.clear();
                st.pendingSections.clear();
                st.pendingSections.addAll(st.occupiedSections);
            } else if (fullRebuild || (prevSnap != null && prevSnap.emissiveHash != nextSnap.emissiveHash)) {
                pruneRemovedSections(st);
                st.inFlightJobs.clear();
                st.pendingSections.clear();
                st.pendingSections.addAll(st.occupiedSections);
            } else {
                // Incremental edit: rebuild dirty sections + any neighbors whose buried-core status flipped.
                LongIterator dit = nextSnap.dirtyOut.iterator();
                while (dit.hasNext()) {
                    long secKey = dit.nextLong();
                    if (st.occupiedSections.contains(secKey)) {
                        st.inFlightJobs.remove(secKey);
                        st.pendingSections.add(secKey);
                    } else {
                        st.pendingSections.remove(secKey);
                        st.inFlightJobs.remove(secKey);
                        SectionGpuMesh old = st.readySections.remove(secKey);
                        if (old != null) retireSectionMesh(st, old);
                    }
                }
            }
        }

        if (st.evicted && frameCounter >= st.evictReadyFrame && st.snapshot != null) {
            st.evicted = false;
            st.pendingSections.addAll(st.occupiedSections);
        }
        if (!st.pendingSections.isEmpty() && st.snapshot != null && !st.evicted) {
            dispatchPendingLocked(st, level, modelSet, fluidSet, mc.getBlockColors(), ao, cutoutLeaves);
        }
        return st.isComplete();
    }

    private static void pruneRemovedSections(PosedSceneState st) {
        ObjectIterator<Long2ObjectMap.Entry<SectionGpuMesh>> it = st.readySections.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            Long2ObjectMap.Entry<SectionGpuMesh> e = it.next();
            if (!st.occupiedSections.contains(e.getLongKey())) {
                retireSectionMesh(st, e.getValue());
                it.remove();
            }
        }
    }

    private static void retireAllSections(PosedSceneState st) {
        ObjectIterator<Long2ObjectMap.Entry<SectionGpuMesh>> it = st.readySections.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            retireSectionMesh(st, it.next().getValue());
        }
        st.readySections.clear();
        st.uploadedTexels = 0;
    }

    private static void retireSectionMesh(PosedSceneState st, SectionGpuMesh mesh) {
        if (mesh == null || mesh == SectionGpuMesh.EMPTY) return;
        for (int i = 0; i < LAYER_COUNT; i++) {
            LayerGpuSlice s = mesh.layers[i];
            if (s != null && s.lengthTexels > 0) {
                RETIRED_RANGES.add(new RetiredRange(s.offsetTexels, s.lengthTexels, frameCounter + RETIRE_DELAY_FRAMES));
                hasRetiredRanges = true;
                pendingRetiredTexels += s.lengthTexels;
                if (st != null) st.uploadedTexels = Math.max(0, st.uploadedTexels - s.lengthTexels);
            }
        }
    }

    private static Mc264MimicModels.MimicSpaceOverride resolveMimicOverrideForScene(long sceneKey, SceneSnapshot snap) {
        if (Mc264PosedSpaceRegistry.CLIENT.activeSpaceCount() == 0 || snap == null) {
            return null;
        }
        int slot = (int) (sceneKey >>> 32);
        int sceneId = (int) sceneKey;
        Mc264PosedSpaceRegistry.PosedSpace sp = Mc264PosedSpaceRegistry.CLIENT.findByScene(slot, sceneId);
        if (sp == null) {
            return null;
        }
        int[] off = resolveSceneSrcOriginOffset(slot, sceneId, sp);
        return new Mc264MimicModels.MimicSpaceOverride(
            sp.srcDim, off[0] - snap.homeX, off[1] - snap.homeY, off[2] - snap.homeZ);
    }

    static int[] resolveSceneSrcOriginOffset(int slot, int sceneId, Mc264PosedSpaceRegistry.PosedSpace sp) {
        double[] posePivot = new double[3];
        if (getLastPosePivot(slot, sceneId, posePivot)) {
            return new int[] {
                (int) Math.round(sp.srcPivotX - posePivot[0]),
                (int) Math.round(sp.srcPivotY - posePivot[1]),
                (int) Math.round(sp.srcPivotZ - posePivot[2])
            };
        }
        if (Mc264BlockScene.sceneBoundsOverlapPosedSpace(slot, sceneId, sp)) {
            return new int[] { 0, 0, 0 };
        }
        return new int[] { sp.minX, sp.minY, sp.minZ };
    }

    /**
     * Marks the {@code 16x16x16} section containing {@code (srcDim, x, y, z)} dirty in any linked
     * posed block scene matching a registered client {@link Mc264PosedSpaceRegistry.PosedSpace}.
     * Returns the number of posed scene sections marked dirty (O(1) instant skip when no spaces exist).
     */
    static int markDirtyForPosedSpaceBlock(int srcDim, int x, int y, int z) {
        if (Mc264PosedSpaceRegistry.CLIENT.activeSpaceCount() == 0) {
            return 0;
        }
        Mc264PosedSpaceRegistry.PosedSpace sp = Mc264PosedSpaceRegistry.CLIENT.findAtBlock(srcDim, x, y, z);
        if (sp == null || sp.sceneId == 0) {
            return 0;
        }
        int[] off = resolveSceneSrcOriginOffset(sp.ownerSlot, sp.sceneId, sp);
        int lx = x - off[0];
        int ly = y - off[1];
        int lz = z - off[2];
        int sx0 = lx >> 4;
        int sy0 = ly >> 4;
        int sz0 = lz >> 4;
        int dxMin = (lx & 15) == 0 ? -1 : 0;
        int dxMax = (lx & 15) == 15 ? 1 : 0;
        int dyMin = (ly & 15) == 0 ? -1 : 0;
        int dyMax = (ly & 15) == 15 ? 1 : 0;
        int dzMin = (lz & 15) == 0 ? -1 : 0;
        int dzMax = (lz & 15) == 15 ? 1 : 0;
        long key = Mc264BlockScene.sceneKey(sp.ownerSlot, sp.sceneId);
        synchronized (STATE_LOCK) {
            PosedSceneState st = SCENE_STATES.get(key);
            if (st == null) {
                return 0;
            }
            int marked = 0;
            for (int dx = dxMin; dx <= dxMax; dx++) {
                for (int dy = dyMin; dy <= dyMax; dy++) {
                    for (int dz = dzMin; dz <= dzMax; dz++) {
                        long secKey = Mc264BlockScene.packSectionKey(sx0 + dx, sy0 + dy, sz0 + dz);
                        if (st.occupiedSections.contains(secKey)) {
                            st.inFlightJobs.remove(secKey);
                            st.pendingSections.add(secKey);
                            marked++;
                        }
                    }
                }
            }
            return marked;
        }
    }

    /**
     * Marks all {@code 16x16x16} sections overlapping {@code sections} (packed via
     * {@link Mc264MimicModels#packPos}) in {@code srcDim} dirty in any linked posed block scene.
     */
    static int markDirtyForPosedSpaceSections(int srcDim, java.util.Set<Long> sections) {
        if (Mc264PosedSpaceRegistry.CLIENT.activeSpaceCount() == 0 || sections == null || sections.isEmpty()) {
            return 0;
        }
        Mc264PosedSpaceRegistry.PosedSpace[] snap = Mc264PosedSpaceRegistry.CLIENT.snapshotAll();
        int marked = 0;
        for (int i = 0; i < snap.length; i++) {
            Mc264PosedSpaceRegistry.PosedSpace sp = snap[i];
            if (sp.srcDim != srcDim || sp.sceneId == 0) {
                continue;
            }
            int[] off = resolveSceneSrcOriginOffset(sp.ownerSlot, sp.sceneId, sp);
            long key = Mc264BlockScene.sceneKey(sp.ownerSlot, sp.sceneId);
            synchronized (STATE_LOCK) {
                PosedSceneState st = SCENE_STATES.get(key);
                if (st == null || st.occupiedSections.isEmpty()) {
                    continue;
                }
                for (Long packedSec : sections) {
                    long ps = packedSec.longValue();
                    int sx0 = Mc264MimicModels.unpackX(ps) << 4;
                    int sy0 = Mc264MimicModels.unpackY(ps) << 4;
                    int sz0 = Mc264MimicModels.unpackZ(ps) << 4;
                    int sx1 = sx0 + 15;
                    int sy1 = sy0 + 15;
                    int sz1 = sz0 + 15;
                    if (sx1 < sp.minX || sx0 > sp.maxX || sy1 < sp.minY || sy0 > sp.maxY || sz1 < sp.minZ || sz0 > sp.maxZ) {
                        continue;
                    }
                    int minLsx = (Math.max(sx0, sp.minX) - off[0]) >> 4;
                    int maxLsx = (Math.min(sx1, sp.maxX) - off[0]) >> 4;
                    int minLsy = (Math.max(sy0, sp.minY) - off[1]) >> 4;
                    int maxLsy = (Math.min(sy1, sp.maxY) - off[1]) >> 4;
                    int minLsz = (Math.max(sz0, sp.minZ) - off[2]) >> 4;
                    int maxLsz = (Math.min(sz1, sp.maxZ) - off[2]) >> 4;
                    for (int lsy = minLsy; lsy <= maxLsy; lsy++) {
                        for (int lsz = minLsz; lsz <= maxLsz; lsz++) {
                            for (int lsx = minLsx; lsx <= maxLsx; lsx++) {
                                long lsk = Mc264BlockScene.packSectionKey(lsx, lsy, lsz);
                                if (st.occupiedSections.contains(lsk)) {
                                    st.inFlightJobs.remove(lsk);
                                    if (st.pendingSections.add(lsk)) {
                                        marked++;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return marked;
    }

    /** Test-only hook registering an occupied posed section to verify dirty propagation without GPU init. */
    static void registerOccupiedSectionForTest(int slot, int sceneId, int lsx, int lsy, int lsz) {
        long key = Mc264BlockScene.sceneKey(slot, sceneId);
        long secKey = Mc264BlockScene.packSectionKey(lsx, lsy, lsz);
        synchronized (STATE_LOCK) {
            PosedSceneState st = SCENE_STATES.get(key);
            if (st == null) {
                st = new PosedSceneState(key);
                SCENE_STATES.put(key, st);
            }
            st.occupiedSections.add(secKey);
            st.pendingSections.remove(secKey);
        }
    }

    /** Test-only hook checking whether a posed section is currently marked pending re-bake. */
    static boolean isSectionPendingForTest(int slot, int sceneId, int lsx, int lsy, int lsz) {
        long key = Mc264BlockScene.sceneKey(slot, sceneId);
        long secKey = Mc264BlockScene.packSectionKey(lsx, lsy, lsz);
        synchronized (STATE_LOCK) {
            PosedSceneState st = SCENE_STATES.get(key);
            return st != null && st.pendingSections.contains(secKey);
        }
    }

    /** Test-only hook clearing posed scene states registered by unit tests. */
    static void clearSceneStatesForTest() {
        synchronized (STATE_LOCK) {
            SCENE_STATES.clear();
            LAST_POSE_PIVOTS.clear();
        }
    }

    private static void dispatchPendingLocked(
        PosedSceneState st,
        ClientLevel level,
        BlockStateModelSet modelSet,
        FluidStateModelSet fluidSet,
        BlockColors blockColors,
        boolean ao,
        boolean cutoutLeaves
    ) {
        ThreadPoolExecutor pool = ensureExecutor();
        if (COMPLETED_BUILDS_COUNT.get() + pool.getQueue().size() + pool.getActiveCount() >= MAX_COMPLETED_BUILDS
            || pool.getQueue().remainingCapacity() <= 0) {
            return;
        }
        long epoch = EPOCH.get();
        SceneSnapshot snap = st.snapshot;
        long sceneKey = st.sceneKey;
        Mc264MimicModels.MimicSpaceOverride mimicOv = resolveMimicOverrideForScene(sceneKey, snap);
        int pSize = st.pendingSections.size();
        if (pSize == 1 || !hasLastCam || !st.hasLastPose) {
            LongIterator it = st.pendingSections.iterator();
            while (it.hasNext()
                && COMPLETED_BUILDS_COUNT.get() + pool.getQueue().size() + pool.getActiveCount() < MAX_COMPLETED_BUILDS) {
                long secKey = it.nextLong();
                long jobId = JOB_SEQ.getAndIncrement();
                try {
                    pool.execute(() -> runBakeJob(
                        epoch, sceneKey, secKey, jobId, snap, level, modelSet, fluidSet, blockColors, ao, cutoutLeaves, mimicOv));
                    st.inFlightJobs.put(secKey, jobId);
                    it.remove();
                } catch (RejectedExecutionException ex) {
                    // Bounded queue is full; leave remaining sections pending for the next frame.
                    break;
                }
            }
            return;
        }
        // Prioritize sections closest to the camera accounting for pose transform, pivot, rotation, and scale.
        long[] keys = st.pendingSections.toLongArray();
        double baseX = st.lastPoseX - lastCamX;
        double baseY = st.lastPoseY - lastCamY;
        double baseZ = st.lastPoseZ - lastCamZ;
        double pivX = st.lastPivotX, pivY = st.lastPivotY, pivZ = st.lastPivotZ;
        double r00 = st.lastR00, r01 = st.lastR01, r02 = st.lastR02;
        double r10 = st.lastR10, r11 = st.lastR11, r12 = st.lastR12;
        double r20 = st.lastR20, r21 = st.lastR21, r22 = st.lastR22;
        double sc = st.lastScale;
        double[] distSq = new double[keys.length];
        int[] order = new int[keys.length];
        for (int i = 0; i < keys.length; i++) {
            long sk = keys[i];
            double lx = ((Mc264BlockScene.unpackSectionX(sk) << 4) + 8.0) - pivX;
            double ly = ((Mc264BlockScene.unpackSectionY(sk) << 4) + 8.0) - pivY;
            double lz = ((Mc264BlockScene.unpackSectionZ(sk) << 4) + 8.0) - pivZ;
            double dx = baseX + (r00 * lx + r01 * ly + r02 * lz) * sc;
            double dy = baseY + (r10 * lx + r11 * ly + r12 * lz) * sc;
            double dz = baseZ + (r20 * lx + r21 * ly + r22 * lz) * sc;
            distSq[i] = dx * dx + dy * dy + dz * dz;
            order[i] = i;
        }
        IntArrays.quickSort(order, (a, b) -> Double.compare(distSq[a], distSq[b]));
        for (int i = 0; i < order.length
            && COMPLETED_BUILDS_COUNT.get() + pool.getQueue().size() + pool.getActiveCount() < MAX_COMPLETED_BUILDS; i++) {
            long secKey = keys[order[i]];
            long jobId = JOB_SEQ.getAndIncrement();
            try {
                pool.execute(() -> runBakeJob(
                    epoch, sceneKey, secKey, jobId, snap, level, modelSet, fluidSet, blockColors, ao, cutoutLeaves, mimicOv));
                st.inFlightJobs.put(secKey, jobId);
                st.pendingSections.remove(secKey);
            } catch (RejectedExecutionException ex) {
                break;
            }
        }
    }

    private static ThreadPoolExecutor ensureExecutor() {
        ThreadPoolExecutor ex = executor;
        if (ex != null && !ex.isShutdown()) return ex;
        synchronized (Mc264PosedBlockScene.class) {
            ex = executor;
            if (ex != null && !ex.isShutdown()) return ex;
            int threads = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 8);
            ex = new ThreadPoolExecutor(
                threads, threads,
                30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(BAKE_QUEUE_CAPACITY),
                r -> {
                    Thread t = new Thread(r, "marrow-posed-bake-" + WORKER_NUM.getAndIncrement());
                    t.setDaemon(true);
                    t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
            );
            ex.allowCoreThreadTimeOut(true);
            executor = ex;
            return ex;
        }
    }

    private static SectionBufferBuilderPack acquirePack() {
        SectionBufferBuilderPack p = PACK_POOL.poll();
        if (p == null) {
            p = new SectionBufferBuilderPack();
            ALL_PACKS.add(p);
        }
        return p;
    }

    private static void runBakeJob(
        long epoch,
        long sceneKey,
        long secKey,
        long jobId,
        SceneSnapshot snap,
        ClientLevel level,
        BlockStateModelSet modelSet,
        FluidStateModelSet fluidSet,
        BlockColors blockColors,
        boolean ao,
        boolean cutoutLeaves,
        Mc264MimicModels.MimicSpaceOverride mimicOverride
    ) {
        if (EPOCH.get() != epoch) return;
        CompiledLayerData[] out = null;
        SectionBufferBuilderPack pack = null;
        SectionCompiler.Results results = null;
        try {
            snap.ensureLighting();
            int sx = Mc264BlockScene.unpackSectionX(secKey);
            int sy = Mc264BlockScene.unpackSectionY(secKey);
            int sz = Mc264BlockScene.unpackSectionZ(secKey);
            SectionPos secPos = SectionPos.of((snap.homeX >> 4) + sx, (snap.homeY >> 4) + sy, (snap.homeZ >> 4) + sz);
            SceneRenderSectionRegion region = new SceneRenderSectionRegion(level, secPos, snap);
            pack = acquirePack();
            SectionCompiler compiler = new SectionCompiler(ao, cutoutLeaves, modelSet, fluidSet, blockColors);
            if (mimicOverride != null) {
                Mc264MimicModels.setMimicSpaceOverride(mimicOverride);
            }
            try {
                results = compiler.compile(secPos, region, VertexSorting.DISTANCE_TO_ORIGIN, pack);
            } finally {
                if (mimicOverride != null) {
                    Mc264MimicModels.clearMimicSpaceOverride();
                }
            }
            out = new CompiledLayerData[LAYER_COUNT];
            for (Map.Entry<ChunkSectionLayer, MeshData> e : results.renderedLayers.entrySet()) {
                ChunkSectionLayer layer = e.getKey();
                MeshData md = e.getValue();
                if (layer == null || md == null) continue;
                int li = layerIndex(layer);
                MeshData.DrawState ds = md.drawState();
                int vCount = ds.vertexCount();
                int iCount = ds.indexCount();
                if (vCount <= 0 || iCount <= 0) continue;
                ByteBuffer vb = md.vertexBuffer();
                int rem = vb.remaining();
                if (rem <= 0) continue;
                int padded = (rem + (TEXEL_BYTES - 1)) & ~(TEXEL_BYTES - 1);
                byte[] copy = new byte[padded];
                int savedPos = vb.position();
                vb.get(copy, 0, rem);
                vb.position(savedPos);
                int faceCount = vCount >>> 2;
                float[] centroids = null;
                if (li == LAYER_TRANSLUCENT && faceCount > 0) {
                    CompactVectorArray cva = new CompactVectorArray(faceCount);
                    MeshData.decodeQuadCentroidsFromPerFaceData(vb, faceCount, layer, cva, 0);
                    centroids = new float[faceCount * 3];
                    for (int q = 0; q < faceCount; q++) {
                        centroids[q * 3] = cva.getX(q);
                        centroids[q * 3 + 1] = cva.getY(q);
                        centroids[q * 3 + 2] = cva.getZ(q);
                    }
                }
                out[li] = new CompiledLayerData(copy, faceCount, layer.vertexBufferFaceSize(), iCount, centroids);
            }
        } catch (RuntimeException ex) {
            out = null;
            if (!warnedBakeFail) {
                warnedBakeFail = true;
                warnDiag("POSED_SCENE_BAKE_FAIL",
                    "Failed baking posed block scene section: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        } finally {
            if (results != null) {
                try {
                    results.release();
                } catch (RuntimeException ignored) {
                    // Best-effort release before recycling the builder pack.
                }
            }
            if (pack != null) {
                try {
                    pack.clearAll();
                    if (EPOCH.get() == epoch) {
                        PACK_POOL.offer(pack);
                    } else {
                        ALL_PACKS.remove(pack);
                        pack.close();
                    }
                } catch (RuntimeException ignored) {
                    ALL_PACKS.remove(pack);
                }
            }
        }
        if (EPOCH.get() == epoch) {
            COMPLETED_BUILDS_COUNT.incrementAndGet();
            COMPLETED_BUILDS.offer(new CompiledSectionResult(epoch, sceneKey, secKey, jobId, out));
        }
    }

    // ---- Immutable section-native scene snapshot + lazy scene-local lighting ----

    static final class SectionEmissives {
        static final SectionEmissives EMPTY = new SectionEmissives(new long[0], new byte[0], 0L);
        final long[] keys;
        final byte[] lvls;
        final long hash;

        SectionEmissives(long[] keys, byte[] lvls, long hash) {
            this.keys = keys;
            this.lvls = lvls;
            this.hash = hash;
        }
    }

    static final class SceneSnapshot {
        private static final int[] DIR_X = { 1, -1, 0, 0, 0, 0 };
        private static final int[] DIR_Y = { 0, 0, 1, -1, 0, 0 };
        private static final int[] DIR_Z = { 0, 0, 0, 0, 1, -1 };

        final Long2ObjectOpenHashMap<Mc264BlockScene.SceneSection> sections;
        final LongOpenHashSet opaqueSections;
        final LongOpenHashSet occupiedSections;
        final LongOpenHashSet waterSections;
        final LongOpenHashSet colorShadowSections;
        final LongOpenHashSet emissiveSections;
        final Long2ObjectOpenHashMap<SectionEmissives> emissiveBySection;
        final LongOpenHashSet dirtyOut;
        final long emissiveHash;
        final boolean noFluid;
        final boolean biomeTint;
        final boolean hasSkyLight;
        final boolean hasHome;
        final int homeX;
        final int homeY;
        final int homeZ;
        final int minX, minY, minZ, maxX, maxY, maxZ;
        final boolean hasBounds;

        private volatile boolean lightReady;
        private Long2ByteOpenHashMap blockLight;
        private byte[] skyGrid;
        private int skyOx, skyOy, skyOz, skySx, skySy, skySz;

        private SceneSnapshot(
            Long2ObjectOpenHashMap<Mc264BlockScene.SceneSection> sections,
            LongOpenHashSet opaqueSections,
            LongOpenHashSet occupiedSections,
            LongOpenHashSet waterSections,
            LongOpenHashSet colorShadowSections,
            LongOpenHashSet emissiveSections,
            Long2ObjectOpenHashMap<SectionEmissives> emissiveBySection,
            LongOpenHashSet dirtyOut,
            long emissiveHash,
            boolean noFluid,
            boolean biomeTint,
            boolean hasSkyLight,
            boolean hasHome,
            int homeX, int homeY, int homeZ,
            int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
            boolean hasBounds
        ) {
            this.sections = sections;
            this.opaqueSections = opaqueSections;
            this.occupiedSections = occupiedSections;
            this.waterSections = waterSections;
            this.colorShadowSections = colorShadowSections;
            this.emissiveSections = emissiveSections;
            this.emissiveBySection = emissiveBySection;
            this.dirtyOut = dirtyOut;
            this.emissiveHash = emissiveHash;
            this.noFluid = noFluid;
            this.biomeTint = biomeTint;
            this.hasSkyLight = hasSkyLight;
            this.hasHome = hasHome;
            this.homeX = homeX;
            this.homeY = homeY;
            this.homeZ = homeZ;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            this.hasBounds = hasBounds;
        }

        private static BlockState applyNoFluidIfNeeded(BlockState st, boolean noFluid) {
            if (!noFluid || st == null || st.isAir() || st.getFluidState().isEmpty()) return st;
            if (st.getRenderShape() == RenderShape.INVISIBLE) return Blocks.AIR.defaultBlockState();
            if (st.hasProperty(BlockStateProperties.WATERLOGGED)) {
                return st.setValue(BlockStateProperties.WATERLOGGED, Boolean.FALSE);
            }
            return st;
        }

        private static void classifySection(
            Mc264BlockScene.SceneSection sec, long sk, boolean noFluid,
            LongOpenHashSet opaqueSecs, LongOpenHashSet waterSecs,
            LongOpenHashSet colorSecs, LongOpenHashSet emSecs,
            Long2ObjectOpenHashMap<SectionEmissives> emBySec
        ) {
            if (sec == null || sec.count() == 0 || sec.invisibleCount() >= sec.count()) {
                opaqueSecs.remove(sk);
                waterSecs.remove(sk);
                colorSecs.remove(sk);
                emSecs.remove(sk);
                emBySec.remove(sk);
                return;
            }
            boolean allOpaque = false;
            boolean hasWater = false;
            boolean hasColor = false;
            boolean hasEm = false;
            if (sec.isSparse()) {
                for (int i = 0, sn = sec.sparseCount(); i < sn; i++) {
                    if ((sec.sparseTintAt(i) & 0xFF) == 0) continue;
                    int bits = stateMeta(sec.sparseStateAt(i));
                    if ((!noFluid && (bits & META_WATER_FLUID) != 0) || (bits & META_WATER_CAULDRON) != 0) hasWater = true;
                    if ((bits & META_COLOR_SHADOW) != 0) hasColor = true;
                    if (metaEmissive(bits, noFluid) > 0) hasEm = true;
                }
            } else if (sec.isUniform()) {
                int bits = stateMeta(sec.paletteState(1));
                allOpaque = sec.invisibleCount() == 0 && metaOpaqueFull(bits, noFluid);
                hasWater = (!noFluid && (bits & META_WATER_FLUID) != 0) || (bits & META_WATER_CAULDRON) != 0;
                hasColor = (bits & META_COLOR_SHADOW) != 0;
                hasEm = metaEmissive(bits, noFluid) > 0;
            } else {
                boolean palAllOpaque = sec.isFullAndVisible();
                boolean palWater = false;
                boolean palColor = false;
                boolean palEm = false;
                int plen = sec.paletteLen();
                for (int p = 1; p < plen; p++) {
                    int bits = stateMeta(sec.paletteState(p));
                    if (!metaOpaqueFull(bits, noFluid)) palAllOpaque = false;
                    if ((!noFluid && (bits & META_WATER_FLUID) != 0) || (bits & META_WATER_CAULDRON) != 0) palWater = true;
                    if ((bits & META_COLOR_SHADOW) != 0) palColor = true;
                    if (metaEmissive(bits, noFluid) > 0) palEm = true;
                }
                if (palAllOpaque && !palWater && !palColor && !palEm) {
                    allOpaque = true;
                } else if (!palWater && !palColor && !palEm && sec.invisibleCount() == 0 && sec.count() == Mc264BlockScene.SceneSection.VOL) {
                    allOpaque = palAllOpaque;
                } else {
                    // Verify visible cells directly to avoid dead palette entries or alpha == 0 stale flags.
                    allOpaque = sec.isFullAndVisible();
                    for (int idx = 0; idx < Mc264BlockScene.SceneSection.VOL; idx++) {
                        int sid = sec.getStateId(idx);
                        if (sid <= 0 || (sec.getTint(idx) & 0xFF) == 0) { allOpaque = false; continue; }
                        int bits = stateMeta(sid);
                        if (!metaOpaqueFull(bits, noFluid)) allOpaque = false;
                        if ((!noFluid && (bits & META_WATER_FLUID) != 0) || (bits & META_WATER_CAULDRON) != 0) hasWater = true;
                        if ((bits & META_COLOR_SHADOW) != 0) hasColor = true;
                        if (metaEmissive(bits, noFluid) > 0) hasEm = true;
                        if (!allOpaque && (!palWater || hasWater) && (!palColor || hasColor) && (!palEm || hasEm)) {
                            break;
                        }
                    }
                }
            }
            if (allOpaque) opaqueSecs.add(sk); else opaqueSecs.remove(sk);
            if (hasWater) waterSecs.add(sk); else waterSecs.remove(sk);
            if (hasColor) colorSecs.add(sk); else colorSecs.remove(sk);
            if (hasEm) {
                emSecs.add(sk);
                SectionEmissives se = buildSectionEmissives(sec, sk, noFluid);
                if (se.keys.length > 0) emBySec.put(sk, se);
                else { emSecs.remove(sk); emBySec.remove(sk); }
            } else {
                emSecs.remove(sk);
                emBySec.remove(sk);
            }
        }

        private static SectionEmissives buildSectionEmissives(Mc264BlockScene.SceneSection sec, long sk, boolean noFluid) {
            int bx = Mc264BlockScene.unpackSectionX(sk) << 4;
            int by = Mc264BlockScene.unpackSectionY(sk) << 4;
            int bz = Mc264BlockScene.unpackSectionZ(sk) << 4;
            long[] eKeys = new long[8];
            byte[] eLvls = new byte[8];
            int eCount = 0;
            long h = 0L;
            if (sec.isSparse()) {
                for (int i = 0, sn = sec.sparseCount(); i < sn; i++) {
                    if ((sec.sparseTintAt(i) & 0xFF) == 0) continue;
                    int sid = sec.sparseStateAt(i);
                    int em = metaEmissive(stateMeta(sid), noFluid);
                    if (em > 0) {
                        if (eCount == eKeys.length) {
                            eKeys = Arrays.copyOf(eKeys, eKeys.length * 2);
                            eLvls = Arrays.copyOf(eLvls, eLvls.length * 2);
                        }
                        int idx = sec.sparseIndexAt(i);
                        long pk = Mc264BlockScene.packLocalPos(bx + (idx & 15), by + (idx >>> 8), bz + ((idx >>> 4) & 15));
                        eKeys[eCount] = pk;
                        eLvls[eCount] = (byte) em;
                        eCount++;
                        h ^= Long.rotateLeft(pk * 0xBF58476D1CE4E5B9L, em) + em;
                    }
                }
            } else {
                for (int idx = 0; idx < Mc264BlockScene.SceneSection.VOL; idx++) {
                    int sid = sec.getStateId(idx);
                    if (sid <= 0 || (sec.getTint(idx) & 0xFF) == 0) continue;
                    int em = metaEmissive(stateMeta(sid), noFluid);
                    if (em > 0) {
                        if (eCount == eKeys.length) {
                            eKeys = Arrays.copyOf(eKeys, eKeys.length * 2);
                            eLvls = Arrays.copyOf(eLvls, eLvls.length * 2);
                        }
                        long pk = Mc264BlockScene.packLocalPos(bx + (idx & 15), by + (idx >>> 8), bz + ((idx >>> 4) & 15));
                        eKeys[eCount] = pk;
                        eLvls[eCount] = (byte) em;
                        eCount++;
                        h ^= Long.rotateLeft(pk * 0xBF58476D1CE4E5B9L, em) + em;
                    }
                }
            }
            if (eCount == 0) return SectionEmissives.EMPTY;
            return new SectionEmissives(
                eCount < eKeys.length ? Arrays.copyOf(eKeys, eCount) : eKeys,
                eCount < eLvls.length ? Arrays.copyOf(eLvls, eCount) : eLvls,
                h);
        }

        private static boolean isBuriedOpaque(long sk, LongOpenHashSet opaqueSecs) {
            if (!opaqueSecs.contains(sk)) return false;
            int sx = Mc264BlockScene.unpackSectionX(sk);
            int sy = Mc264BlockScene.unpackSectionY(sk);
            int sz = Mc264BlockScene.unpackSectionZ(sk);
            for (int d = 0; d < 6; d++) {
                if (!opaqueSecs.contains(Mc264BlockScene.packSectionKey(sx + DIR_X[d], sy + DIR_Y[d], sz + DIR_Z[d]))) {
                    return false;
                }
            }
            return true;
        }

        static SceneSnapshot build(
            Mc264BlockScene.PosedSectionSnapshot d, SceneSnapshot prev, boolean hasSky, boolean fullRebuild
        ) {
            boolean noFluid = (d.flags() & ClientVfxCodec.SCENE_NO_FLUID) != 0;
            boolean biomeTint = (d.flags() & ClientVfxCodec.SCENE_BIOME_TINT) != 0;
            Long2ObjectOpenHashMap<Mc264BlockScene.SceneSection> secs = d.sections();

            LongOpenHashSet opaqueSecs;
            LongOpenHashSet occ;
            LongOpenHashSet waterSecs;
            LongOpenHashSet colorSecs;
            LongOpenHashSet emSecs;
            Long2ObjectOpenHashMap<SectionEmissives> emBySec;
            LongOpenHashSet dirtyOut = new LongOpenHashSet();
            long eHash;

            if (fullRebuild || prev == null) {
                opaqueSecs = new LongOpenHashSet();
                occ = new LongOpenHashSet();
                waterSecs = new LongOpenHashSet();
                colorSecs = new LongOpenHashSet();
                emSecs = new LongOpenHashSet();
                emBySec = new Long2ObjectOpenHashMap<>();
                eHash = 0x9E3779B97F4A7C15L;
                ObjectIterator<Long2ObjectMap.Entry<Mc264BlockScene.SceneSection>> it = secs.long2ObjectEntrySet().fastIterator();
                while (it.hasNext()) {
                    Long2ObjectMap.Entry<Mc264BlockScene.SceneSection> e = it.next();
                    long sk = e.getLongKey();
                    classifySection(e.getValue(), sk, noFluid, opaqueSecs, waterSecs, colorSecs, emSecs, emBySec);
                    SectionEmissives se = emBySec.get(sk);
                    if (se != null) eHash ^= se.hash;
                }
                ObjectIterator<Long2ObjectMap.Entry<Mc264BlockScene.SceneSection>> it2 = secs.long2ObjectEntrySet().fastIterator();
                while (it2.hasNext()) {
                    Long2ObjectMap.Entry<Mc264BlockScene.SceneSection> e = it2.next();
                    long sk = e.getLongKey();
                    if (e.getValue().count() > 0 && !isBuriedOpaque(sk, opaqueSecs)) {
                        occ.add(sk);
                    }
                }
            } else {
                opaqueSecs = prev.opaqueSections.clone();
                occ = prev.occupiedSections.clone();
                waterSecs = prev.waterSections.clone();
                colorSecs = prev.colorShadowSections.clone();
                emSecs = prev.emissiveSections.clone();
                emBySec = prev.emissiveBySection.clone();
                eHash = prev.emissiveHash;
                for (long sk : d.dirtySections()) {
                    dirtyOut.add(sk);
                    SectionEmissives oldSe = emBySec.get(sk);
                    if (oldSe != null) eHash ^= oldSe.hash;
                    classifySection(secs.get(sk), sk, noFluid, opaqueSecs, waterSecs, colorSecs, emSecs, emBySec);
                    SectionEmissives newSe = emBySec.get(sk);
                    if (newSe != null) eHash ^= newSe.hash;
                }
                // Re-evaluate buried status of dirty sections and their 6 neighbors.
                for (long sk : d.dirtySections()) {
                    updateOccupancyFor(secs, opaqueSecs, occ, dirtyOut, sk);
                    int sx = Mc264BlockScene.unpackSectionX(sk);
                    int sy = Mc264BlockScene.unpackSectionY(sk);
                    int sz = Mc264BlockScene.unpackSectionZ(sk);
                    for (int dir = 0; dir < 6; dir++) {
                        long nk = Mc264BlockScene.packSectionKey(sx + DIR_X[dir], sy + DIR_Y[dir], sz + DIR_Z[dir]);
                        updateOccupancyFor(secs, opaqueSecs, occ, dirtyOut, nk);
                    }
                }
            }

            return new SceneSnapshot(
                secs, opaqueSecs, occ, waterSecs, colorSecs, emSecs, emBySec, dirtyOut,
                eHash, noFluid, biomeTint, hasSky,
                d.hasHome(), d.homeX(), d.homeY(), d.homeZ(),
                d.minX(), d.minY(), d.minZ(), d.maxX(), d.maxY(), d.maxZ(), d.hasBounds()
            );
        }

        private static void updateOccupancyFor(
            Long2ObjectOpenHashMap<Mc264BlockScene.SceneSection> secs,
            LongOpenHashSet opaqueSecs,
            LongOpenHashSet occ,
            LongOpenHashSet dirtyOut,
            long sk
        ) {
            Mc264BlockScene.SceneSection sec = secs.get(sk);
            boolean shouldOcc = sec != null && sec.count() > 0 && !isBuriedOpaque(sk, opaqueSecs);
            if (shouldOcc) {
                if (occ.add(sk)) dirtyOut.add(sk);
            } else {
                if (occ.remove(sk)) dirtyOut.add(sk);
            }
        }

        BlockState stateAt(int lx, int ly, int lz) {
            if (lx < Short.MIN_VALUE || lx > Short.MAX_VALUE
                || ly < Short.MIN_VALUE || ly > Short.MAX_VALUE
                || lz < Short.MIN_VALUE || lz > Short.MAX_VALUE) {
                return Blocks.AIR.defaultBlockState();
            }
            Mc264BlockScene.SceneSection sec = sections.get(Mc264BlockScene.packSectionKey(lx >> 4, ly >> 4, lz >> 4));
            if (sec == null) return Blocks.AIR.defaultBlockState();
            int idx = Mc264BlockScene.SceneSection.cellIndex(lx & 15, ly & 15, lz & 15);
            int sid = sec.getStateId(idx);
            if (sid <= 0 || (sec.getTint(idx) & 0xFF) == 0) return Blocks.AIR.defaultBlockState();
            return applyNoFluidIfNeeded(Block.stateById(sid), noFluid);
        }

        int dampeningAt(int lx, int ly, int lz) {
            if (lx < Short.MIN_VALUE || lx > Short.MAX_VALUE
                || ly < Short.MIN_VALUE || ly > Short.MAX_VALUE
                || lz < Short.MIN_VALUE || lz > Short.MAX_VALUE) {
                return 1;
            }
            Mc264BlockScene.SceneSection sec = sections.get(Mc264BlockScene.packSectionKey(lx >> 4, ly >> 4, lz >> 4));
            if (sec == null) return 1;
            int idx = Mc264BlockScene.SceneSection.cellIndex(lx & 15, ly & 15, lz & 15);
            int sid = sec.getStateId(idx);
            if (sid <= 0 || (sec.getTint(idx) & 0xFF) == 0) return 1;
            return Math.max(1, metaDampening(stateMeta(sid), noFluid));
        }

        void ensureLighting() {
            if (lightReady) return;
            synchronized (this) {
                if (lightReady) return;
                if (!emissiveBySection.isEmpty()) {
                    computeBlockLight();
                }
                if (hasSkyLight) {
                    computeSkyLight();
                }
                lightReady = true;
            }
        }

        private void computeBlockLight() {
            int totalEmitters = 0;
            ObjectIterator<SectionEmissives> cit = emissiveBySection.values().iterator();
            while (cit.hasNext()) {
                totalEmitters += cit.next().keys.length;
                if (totalEmitters >= MAX_BLOCK_LIGHT_CELLS) {
                    totalEmitters = MAX_BLOCK_LIGHT_CELLS;
                    break;
                }
            }
            if (totalEmitters == 0) return;
            int initCap = Math.min(MAX_BLOCK_LIGHT_CELLS, Math.max(64, totalEmitters * 2));
            Long2ByteOpenHashMap bl = new Long2ByteOpenHashMap(initCap);
            bl.defaultReturnValue((byte) 0);
            LongArrayFIFOQueue q = new LongArrayFIFOQueue(initCap);
            ObjectIterator<SectionEmissives> it = emissiveBySection.values().iterator();
            outer:
            while (it.hasNext()) {
                SectionEmissives se = it.next();
                for (int i = 0; i < se.keys.length; i++) {
                    if (bl.size() >= MAX_BLOCK_LIGHT_CELLS) break outer;
                    long pk = se.keys[i];
                    byte lv = se.lvls[i];
                    if (lv > bl.get(pk)) {
                        bl.put(pk, lv);
                        q.enqueue(pk);
                    }
                }
            }
            while (!q.isEmpty() && bl.size() < MAX_BLOCK_LIGHT_CELLS) {
                long pk = q.dequeueLong();
                int cur = bl.get(pk) & 0xFF;
                if (cur <= 1) continue;
                int x = (short) (pk >>> 32);
                int y = (short) (pk >>> 16);
                int z = (short) pk;
                for (int d = 0; d < 6; d++) {
                    int nx = x + DIR_X[d];
                    int ny = y + DIR_Y[d];
                    int nz = z + DIR_Z[d];
                    if (nx < Short.MIN_VALUE || nx > Short.MAX_VALUE
                        || ny < Short.MIN_VALUE || ny > Short.MAX_VALUE
                        || nz < Short.MIN_VALUE || nz > Short.MAX_VALUE) {
                        continue;
                    }
                    int next = cur - dampeningAt(nx, ny, nz);
                    if (next <= 0) continue;
                    long nk = Mc264BlockScene.packLocalPos(nx, ny, nz);
                    if (next > (bl.get(nk) & 0xFF)) {
                        bl.put(nk, (byte) next);
                        q.enqueue(nk);
                    }
                }
            }
            this.blockLight = bl;
        }

        private void computeSkyLight() {
            if (!hasBounds) return;
            int ox = minX - 1;
            int oy = minY - 1;
            int oz = minZ - 1;
            long sxL = (long) (maxX - minX) + 2L;
            long syL = (long) (maxY - minY) + 2L;
            long szL = (long) (maxZ - minZ) + 2L;
            if (sxL <= 0 || syL <= 0 || szL <= 0 || sxL * syL > MAX_SKY_LIGHT_VOLUME || sxL * syL * szL > MAX_SKY_LIGHT_VOLUME) {
                return;
            }
            int sx = (int) sxL;
            int sy = (int) syL;
            int sz = (int) szL;
            int vol = sx * sy * sz;
            byte[] damp = new byte[vol];
            ObjectIterator<Long2ObjectMap.Entry<Mc264BlockScene.SceneSection>> sit = sections.long2ObjectEntrySet().fastIterator();
            while (sit.hasNext()) {
                Long2ObjectMap.Entry<Mc264BlockScene.SceneSection> se = sit.next();
                Mc264BlockScene.SceneSection sec = se.getValue();
                if (sec.count() == 0) continue;
                long sk = se.getLongKey();
                int bx = Mc264BlockScene.unpackSectionX(sk) << 4;
                int by = Mc264BlockScene.unpackSectionY(sk) << 4;
                int bz = Mc264BlockScene.unpackSectionZ(sk) << 4;
                if (sec.isSparse()) {
                    for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                        if ((sec.sparseTintAt(si) & 0xFF) == 0) continue;
                        int idx = sec.sparseIndexAt(si);
                        int x = bx + (idx & 15) - ox;
                        int y = by + (idx >>> 8) - oy;
                        int z = bz + ((idx >>> 4) & 15) - oz;
                        if (x >= 0 && x < sx && y >= 0 && y < sy && z >= 0 && z < sz) {
                            damp[(y * sz + z) * sx + x] = (byte) metaDampening(stateMeta(sec.sparseStateAt(si)), noFluid);
                        }
                    }
                    continue;
                }
                for (int idx = 0; idx < Mc264BlockScene.SceneSection.VOL; idx++) {
                    int sid = sec.getStateId(idx);
                    if (sid <= 0 || (sec.getTint(idx) & 0xFF) == 0) continue;
                    int x = bx + (idx & 15) - ox;
                    int y = by + (idx >>> 8) - oy;
                    int z = bz + ((idx >>> 4) & 15) - oz;
                    if (x >= 0 && x < sx && y >= 0 && y < sy && z >= 0 && z < sz) {
                        damp[(y * sz + z) * sx + x] = (byte) metaDampening(stateMeta(sid), noFluid);
                    }
                }
            }
            byte[] sky = new byte[vol];
            int[] queue = new int[vol];
            int head = 0;
            int tail = 0;
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    for (int x = 0; x < sx; x++) {
                        int idx = (y * sz + z) * sx + x;
                        if (damp[idx] > 0) break;
                        if (sky[idx] == 0) { sky[idx] = 15; queue[tail++] = idx; }
                    }
                    for (int x = sx - 1; x >= 0; x--) {
                        int idx = (y * sz + z) * sx + x;
                        if (damp[idx] > 0) break;
                        if (sky[idx] == 0) { sky[idx] = 15; queue[tail++] = idx; }
                    }
                }
            }
            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    for (int y = 0; y < sy; y++) {
                        int idx = (y * sz + z) * sx + x;
                        if (damp[idx] > 0) break;
                        if (sky[idx] == 0) { sky[idx] = 15; queue[tail++] = idx; }
                    }
                    for (int y = sy - 1; y >= 0; y--) {
                        int idx = (y * sz + z) * sx + x;
                        if (damp[idx] > 0) break;
                        if (sky[idx] == 0) { sky[idx] = 15; queue[tail++] = idx; }
                    }
                }
            }
            for (int y = 0; y < sy; y++) {
                for (int x = 0; x < sx; x++) {
                    for (int z = 0; z < sz; z++) {
                        int idx = (y * sz + z) * sx + x;
                        if (damp[idx] > 0) break;
                        if (sky[idx] == 0) { sky[idx] = 15; queue[tail++] = idx; }
                    }
                    for (int z = sz - 1; z >= 0; z--) {
                        int idx = (y * sz + z) * sx + x;
                        if (damp[idx] > 0) break;
                        if (sky[idx] == 0) { sky[idx] = 15; queue[tail++] = idx; }
                    }
                }
            }
            int strideY = sz * sx;
            while (head < tail) {
                int idx = queue[head++];
                int cur = sky[idx] & 0xFF;
                if (cur <= 1) continue;
                int x = idx % sx;
                int rem = idx / sx;
                int z = rem % sz;
                int y = rem / sz;
                if (x > 0) tail = relaxSky(sky, damp, queue, tail, idx - 1, cur);
                if (x + 1 < sx) tail = relaxSky(sky, damp, queue, tail, idx + 1, cur);
                if (z > 0) tail = relaxSky(sky, damp, queue, tail, idx - sx, cur);
                if (z + 1 < sz) tail = relaxSky(sky, damp, queue, tail, idx + sx, cur);
                if (y > 0) tail = relaxSky(sky, damp, queue, tail, idx - strideY, cur);
                if (y + 1 < sy) tail = relaxSky(sky, damp, queue, tail, idx + strideY, cur);
            }
            this.skyOx = ox;
            this.skyOy = oy;
            this.skyOz = oz;
            this.skySx = sx;
            this.skySy = sy;
            this.skySz = sz;
            this.skyGrid = sky;
        }

        private static int relaxSky(byte[] sky, byte[] damp, int[] queue, int tail, int nIdx, int cur) {
            int next = cur - Math.max(1, damp[nIdx] & 0xFF);
            if (next > (sky[nIdx] & 0xFF) && tail < queue.length) {
                sky[nIdx] = (byte) next;
                queue[tail++] = nIdx;
            }
            return tail;
        }

        int blockLightAt(int lx, int ly, int lz) {
            Long2ByteOpenHashMap bl = this.blockLight;
            if (bl == null) return 0;
            if (lx < Short.MIN_VALUE || lx > Short.MAX_VALUE
                || ly < Short.MIN_VALUE || ly > Short.MAX_VALUE
                || lz < Short.MIN_VALUE || lz > Short.MAX_VALUE) {
                return 0;
            }
            return bl.get(Mc264BlockScene.packLocalPos(lx, ly, lz)) & 0xFF;
        }

        int skyLightAt(int lx, int ly, int lz) {
            if (!hasSkyLight) return 0;
            byte[] sg = this.skyGrid;
            if (sg != null) {
                int x = lx - skyOx;
                int y = ly - skyOy;
                int z = lz - skyOz;
                if (x < 0 || x >= skySx || y < 0 || y >= skySy || z < 0 || z >= skySz) return 15;
                return sg[(y * skySz + z) * skySx + x] & 0xFF;
            }
            return stateAt(lx, ly, lz).isSolidRender() ? 0 : 15;
        }
    }

    private static final class SceneRenderSectionRegion extends RenderSectionRegion {
        private final ClientLevel clientLevel;
        private final SceneSnapshot snap;
        private final CardinalLighting lighting;
        private final int baseSx;
        private final int baseSy;
        private final int baseSz;
        private final Mc264BlockScene.SceneSection[] secCache = new Mc264BlockScene.SceneSection[27];

        SceneRenderSectionRegion(ClientLevel level, SectionPos secPos, SceneSnapshot snap) {
            super(level, secPos.x() - 1, secPos.y() - 1, secPos.z() - 1, EmptySections.ARRAY);
            this.clientLevel = level;
            this.snap = snap;
            this.lighting = level.cardinalLighting();
            this.baseSx = secPos.x() - 1 - (snap.homeX >> 4);
            this.baseSy = secPos.y() - 1 - (snap.homeY >> 4);
            this.baseSz = secPos.z() - 1 - (snap.homeZ >> 4);
            for (int dy = 0; dy < 3; dy++) {
                for (int dz = 0; dz < 3; dz++) {
                    for (int dx = 0; dx < 3; dx++) {
                        long sk = Mc264BlockScene.packSectionKey(baseSx + dx, baseSy + dy, baseSz + dz);
                        secCache[(dy * 3 + dz) * 3 + dx] = snap.sections.get(sk);
                    }
                }
            }
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            int lx = pos.getX() - snap.homeX;
            int ly = pos.getY() - snap.homeY;
            int lz = pos.getZ() - snap.homeZ;
            int dx = (lx >> 4) - baseSx;
            int dy = (ly >> 4) - baseSy;
            int dz = (lz >> 4) - baseSz;
            if ((dx | dy | dz) >= 0 && dx < 3 && dy < 3 && dz < 3) {
                Mc264BlockScene.SceneSection sec = secCache[(dy * 3 + dz) * 3 + dx];
                if (sec == null) return Blocks.AIR.defaultBlockState();
                int idx = Mc264BlockScene.SceneSection.cellIndex(lx & 15, ly & 15, lz & 15);
                int sid = sec.getStateId(idx);
                if (sid <= 0 || (sec.getTint(idx) & 0xFF) == 0) return Blocks.AIR.defaultBlockState();
                return SceneSnapshot.applyNoFluidIfNeeded(Block.stateById(sid), snap.noFluid);
            }
            return snap.stateAt(lx, ly, lz);
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            if (snap.noFluid) return Fluids.EMPTY.defaultFluidState();
            return getBlockState(pos).getFluidState();
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            // Extension point for scene block entities (#1441).
            return null;
        }

        @Override
        public CardinalLighting cardinalLighting() {
            return lighting != null ? lighting : CardinalLighting.DEFAULT;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return LevelLightEngine.EMPTY;
        }

        @Override
        public int getBrightness(LightLayer layer, BlockPos pos) {
            int lx = pos.getX() - snap.homeX;
            int ly = pos.getY() - snap.homeY;
            int lz = pos.getZ() - snap.homeZ;
            return layer == LightLayer.SKY ? snap.skyLightAt(lx, ly, lz) : snap.blockLightAt(lx, ly, lz);
        }

        @Override
        public int getRawBrightness(BlockPos pos, int subtract) {
            int sky = Math.max(0, getBrightness(LightLayer.SKY, pos) - subtract);
            int blk = getBrightness(LightLayer.BLOCK, pos);
            return Math.max(sky, blk);
        }

        @Override
        public boolean canSeeSky(BlockPos pos) {
            return getBrightness(LightLayer.SKY, pos) >= 15;
        }

        @Override
        public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            if ((snap.hasHome || snap.biomeTint) && clientLevel != null) {
                try {
                    if (clientLevel.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                        return clientLevel.getBlockTint(pos, resolver);
                    }
                } catch (RuntimeException ignored) {
                    // Chunk unloaded concurrently during async bake; fall back to default tint.
                }
            }
            return Mc264BlockScene.defaultBiomeTint(resolver);
        }

        @Override
        public int getMinY() {
            return snap.homeY + snap.minY - 16;
        }

        @Override
        public int getHeight() {
            return Math.max(32, (snap.maxY - snap.minY) + 32);
        }
    }

    // ---- Per-frame GPU upload & draw preparation (called BEFORE any RenderPass opens) ----

    /**
     * Hook called from {@code LevelRenderer.prepareChunkRendersIndirect} and
     * {@code LevelRenderer.prepareChunkRenders} before any terrain {@link RenderPass} starts.
     */
    public static void prepareFrame(LevelRenderState levelRenderState) {
        if (preparedThisFrame) return;
        if (!hasActivePoses && COMPLETED_BUILDS.isEmpty() && PENDING_CLOSE.isEmpty()
            && RETIRED_BUFFERS.isEmpty() && !hasRetiredRanges) {
            return;
        }
        preparedThisFrame = true;
        hasPreparedDraws = false;
        preparedHasTransWater = false;
        preparedHasTransNonWater = false;
        RESOLVED_POSES.clear();
        synchronized (STATE_LOCK) {
            TICKABLE_POSES.clear();
        }
        SHADOW_SECTIONS.clear();
        TRANSLUCENT_CLASSIC_RUNS.clear();
        DIRECT_SOLID.clear();
        DIRECT_CUTOUT.clear();
        DIRECT_TRANSLUCENT_CLASSIC.clear();
        DIRECT_TRANSLUCENT_OIT.clear();
        Arrays.fill(LAYER_CMD_COUNT, 0);
        translucentOitCmdCount = 0;
        activeMaxSeqIndices = 0;

        frameCounter++;
        long now = System.nanoTime();
        double dt = lastFrameNanos == 0L ? 0.05 : Math.clamp((now - lastFrameNanos) * 1.0e-9, 0.001, 0.25);
        lastFrameNanos = now;
        float lightAlpha = (float) (1.0 - Math.exp(-dt * LIGHT_EASE_RATE));

        drainPendingClose();
        reapRetired();

        Minecraft mc = Minecraft.getInstance();
        GpuDevice device = RenderSystem.tryGetDevice();
        if (mc == null || device == null) return;
        CommandEncoder encoder = device.createCommandEncoder();

        if (hasActivePoses) {
            synchronized (STATE_LOCK) {
                for (int qi = 0, qn = QUEUED_POSES.size(); qi < qn; qi++) {
                    PoseCmd qc = QUEUED_POSES.get(qi);
                    PosedSceneState qst = SCENE_STATES.get(Mc264BlockScene.sceneKey(qc.slot(), qc.sceneId()));
                    if (qst != null) qst.lastActiveFrame = frameCounter;
                }
            }
        }

        drainCompletedBuilds(device, encoder);

        if (!hasActivePoses || !isAvailable(mc)) return;
        CameraRenderState cam = levelRenderState != null ? levelRenderState.cameraRenderState : null;
        if (cam == null || cam.pos == null) return;
        Vec3 camPos = cam.pos;
        Frustum frustum = cam.cullFrustum;
        ClientLevel level = mc.level;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        float partialTick = mc.getDeltaTracker() != null ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false) : 0.0f;
        double maxRenderDist = (mc.options != null ? mc.options.getEffectiveRenderDistance() : 12) * 16.0 + 32.0;
        boolean collectShadows = Mc264Adapter.isBloodstreamNativeActive();

        POSES_SCRATCH.clear();
        synchronized (STATE_LOCK) {
            lastCamX = camPos.x;
            lastCamY = camPos.y;
            lastCamZ = camPos.z;
            hasLastCam = true;
            if (QUEUED_POSES.isEmpty()) return;
            POSES_SCRATCH.addAll(QUEUED_POSES);
        }

        SOLID_DRAWS_SCRATCH.clear();
        CUTOUT_DRAWS_SCRATCH.clear();
        TRANS_DRAWS_SCRATCH.clear();
        ArrayList<PoseCmd> poses = POSES_SCRATCH;
        ArrayList<PendingDraw> solidDraws = SOLID_DRAWS_SCRATCH;
        ArrayList<PendingDraw> cutoutDraws = CUTOUT_DRAWS_SCRATCH;
        ArrayList<PendingDraw> transDraws = TRANS_DRAWS_SCRATCH;
        int instCount = 0;
        int maxSeqIdx = 0;
        float[] mat12 = new float[12];
        double[] pos3 = new double[3];
        double[] quat4 = new double[4];
        int[] light4 = new int[4];
        BlockPos.MutableBlockPos samplePos = new BlockPos.MutableBlockPos();

        ensureInstScratch(Math.min(MAX_SECTION_DRAWS_PER_FRAME, Math.max(64, poses.size() * 2)) * INSTANCE_STRIDE);
        instScratch.clear();

        synchronized (STATE_LOCK) {
            for (int pi = 0; pi < poses.size() && instCount < MAX_SECTION_DRAWS_PER_FRAME; pi++) {
                PoseCmd cmd = poses.get(pi);
                if ((cmd.flags() & ClientVfxCodec.SCENE_POSE_PREPARE) != 0) continue;
                int tintAlpha = cmd.tintRgba() & 0xFF;
                if (tintAlpha == 0 || cmd.scale() <= 0.0f) continue;

                long key = Mc264BlockScene.sceneKey(cmd.slot(), cmd.sceneId());
                PosedSceneState st = SCENE_STATES.get(key);
                if (st == null || st.snapshot == null || !st.snapshot.hasBounds) {
                    continue;
                }
                boolean hasTerrain = arenaBuffer != null && !st.readySections.isEmpty();
                boolean hasBe = (cmd.flags() & ClientVfxCodec.SCENE_POSE_NO_BLOCK_ENTITIES) == 0
                    && Mc264BlockScene.sceneHasBlockEntities(cmd.slot(), cmd.sceneId());
                if (!hasTerrain && !hasBe) {
                    continue;
                }

                pos3[0] = cmd.x();
                pos3[1] = cmd.y();
                pos3[2] = cmd.z();
                quat4[0] = cmd.qx();
                quat4[1] = cmd.qy();
                quat4[2] = cmd.qz();
                quat4[3] = cmd.qw();
                if ((cmd.flags() & ClientVfxCodec.SCENE_POSE_ANCHORED) != 0) {
                    Entity anchor = ad != null ? ad.resolveClientEntityForGlow(cmd.anchorBits()) : null;
                    if (anchor == null || anchor.isRemoved()) continue;
                    Vec3 ep = anchor.getPosition(partialTick);
                    if ((cmd.flags() & ClientVfxCodec.SCENE_POSE_ANCHOR_TURN) != 0) {
                        applyAnchorYaw(pos3, quat4, anchor.getPreciseBodyRotation(partialTick));
                    }
                    pos3[0] += ep.x;
                    pos3[1] += ep.y;
                    pos3[2] += ep.z;
                }
                double qLen = Math.sqrt(quat4[0] * quat4[0] + quat4[1] * quat4[1] + quat4[2] * quat4[2] + quat4[3] * quat4[3]);
                if (!(qLen > 0.0) || !Double.isFinite(qLen)) continue;
                double invQ = 1.0 / qLen;
                double qx = quat4[0] * invQ;
                double qy = quat4[1] * invQ;
                double qz = quat4[2] * invQ;
                double qw = quat4[3] * invQ;

                SceneSnapshot snap = st.snapshot;
                double sc = cmd.scale();
                // Scene-level bounding sphere cull.
                double scx = (snap.minX + snap.maxX) * 0.5 - cmd.pivotX();
                double scy = (snap.minY + snap.maxY) * 0.5 - cmd.pivotY();
                double scz = (snap.minZ + snap.maxZ) * 0.5 - cmd.pivotZ();
                double hdx = (snap.maxX - snap.minX) * 0.5;
                double hdy = (snap.maxY - snap.minY) * 0.5;
                double hdz = (snap.maxZ - snap.minZ) * 0.5;
                double sceneRadius = (Math.sqrt(hdx * hdx + hdy * hdy + hdz * hdz) + 1.0) * sc;

                double r00 = 1.0 - 2.0 * (qy * qy + qz * qz);
                double r01 = 2.0 * (qx * qy - qz * qw);
                double r02 = 2.0 * (qx * qz + qy * qw);
                double r10 = 2.0 * (qx * qy + qz * qw);
                double r11 = 1.0 - 2.0 * (qx * qx + qz * qz);
                double r12 = 2.0 * (qy * qz - qx * qw);
                double r20 = 2.0 * (qx * qz - qy * qw);
                double r21 = 2.0 * (qy * qz + qx * qw);
                double r22 = 1.0 - 2.0 * (qx * qx + qy * qy);

                double wscx = pos3[0] + (r00 * scx + r01 * scy + r02 * scz) * sc;
                double wscy = pos3[1] + (r10 * scx + r11 * scy + r12 * scz) * sc;
                double wscz = pos3[2] + (r20 * scx + r21 * scy + r22 * scz) * sc;
                double cdx = wscx - camPos.x;
                double cdy = wscy - camPos.y;
                double cdz = wscz - camPos.z;
                double maxD = maxRenderDist + sceneRadius;
                double sceneDistSq = cdx * cdx + cdy * cdy + cdz * cdz;
                boolean sceneInRange = cdx * cdx + cdz * cdz <= maxD * maxD || sceneDistSq <= maxD * maxD;
                boolean sceneInCam = sceneInRange
                    && (frustum == null || frustum.isVisible(new AABB(
                        wscx - sceneRadius, wscy - sceneRadius, wscz - sceneRadius,
                        wscx + sceneRadius, wscy + sceneRadius, wscz + sceneRadius)));
                ResolvedPose resolvedPose = null;
                if (sceneInRange
                    && (cmd.flags() & (ClientVfxCodec.SCENE_POSE_NO_BLOCK_ENTITIES | ClientVfxCodec.SCENE_POSE_PREPARE)) == 0
                    && cmd.scale() > 0.0f && (cmd.tintRgba() & 0xFF) != 0) {
                    resolvedPose = new ResolvedPose(
                        cmd.slot(), cmd.sceneId(), cmd.flags(),
                        pos3[0], pos3[1], pos3[2],
                        cmd.pivotX(), cmd.pivotY(), cmd.pivotZ(),
                        qx, qy, qz, qw,
                        cmd.scale(), cmd.tintRgba(), cmd.instance()
                    );
                    synchronized (STATE_LOCK) {
                        TICKABLE_POSES.add(resolvedPose);
                    }
                }
                double shMaxD = MAX_SHADOW_COLLECT_DIST + sceneRadius;
                boolean wantShadow = collectShadows && isShadowEligible(cmd.flags(), cmd.tintRgba())
                    && sceneDistSq <= shMaxD * shMaxD;
                if (!sceneInCam && !wantShadow) {
                    continue;
                }

                if (sceneInCam || wantShadow) {
                    st.lastVisibleFrame = frameCounter;
                }
                if (sceneInCam) {
                    RESOLVED_POSES.add(resolvedPose != null ? resolvedPose : new ResolvedPose(
                        cmd.slot(), cmd.sceneId(), cmd.flags(),
                        pos3[0], pos3[1], pos3[2],
                        cmd.pivotX(), cmd.pivotY(), cmd.pivotZ(),
                        qx, qy, qz, qw,
                        cmd.scale(), cmd.tintRgba(), cmd.instance()
                    ));
                }

                if (!hasTerrain) {
                    continue;
                }
                boolean fading = tintAlpha < 255;
                double secRadius = SECTION_BOUND_RADIUS * sc;
                double secMaxD = maxRenderDist + secRadius;
                double secMaxDSq = secMaxD * secMaxD;
                double secShMaxD = MAX_SHADOW_COLLECT_DIST + secRadius;
                double secShMaxDSq = secShMaxD * secShMaxD;

                ObjectIterator<Long2ObjectMap.Entry<SectionGpuMesh>> sit = st.readySections.long2ObjectEntrySet().fastIterator();
                while (sit.hasNext() && (instCount < MAX_SECTION_DRAWS_PER_FRAME || wantShadow)) {
                    Long2ObjectMap.Entry<SectionGpuMesh> se = sit.next();
                    SectionGpuMesh mesh = se.getValue();
                    if (mesh == null || mesh.isEmpty()) continue;
                    long secKey = se.getLongKey();
                    int ox = mesh.sx << 4;
                    int oy = mesh.sy << 4;
                    int oz = mesh.sz << 4;

                    double lcx = (ox + 8.0) - cmd.pivotX();
                    double lcy = (oy + 8.0) - cmd.pivotY();
                    double lcz = (oz + 8.0) - cmd.pivotZ();
                    double wcx = pos3[0] + (r00 * lcx + r01 * lcy + r02 * lcz) * sc;
                    double wcy = pos3[1] + (r10 * lcx + r11 * lcy + r12 * lcz) * sc;
                    double wcz = pos3[2] + (r20 * lcx + r21 * lcy + r22 * lcz) * sc;
                    double sdx = wcx - camPos.x;
                    double sdy = wcy - camPos.y;
                    double sdz = wcz - camPos.z;
                    double distSq = sdx * sdx + sdy * sdy + sdz * sdz;
                    boolean secInCam = sceneInCam && instCount < MAX_SECTION_DRAWS_PER_FRAME
                        && distSq <= secMaxDSq
                        && (frustum == null || frustum.isVisible(new AABB(
                            wcx - secRadius, wcy - secRadius, wcz - secRadius,
                            wcx + secRadius, wcy + secRadius, wcz + secRadius)));
                    boolean secInShadow = wantShadow && distSq <= secShMaxDSq
                        && SHADOW_SECTIONS.size() < MAX_SECTION_DRAWS_PER_FRAME;
                    if (!secInCam && !secInShadow) continue;

                    computePoseMatrix(
                        pos3[0], pos3[1], pos3[2],
                        camPos.x, camPos.y, camPos.z,
                        cmd.pivotX(), cmd.pivotY(), cmd.pivotZ(),
                        qx, qy, qz, qw, sc,
                        ox, oy, oz, mat12
                    );

                    if (secInShadow) {
                        LayerGpuSlice s0 = mesh.layers[LAYER_SOLID];
                        LayerGpuSlice s1 = mesh.layers[LAYER_CUTOUT];
                        LayerGpuSlice s2 = mesh.layers[LAYER_TRANSLUCENT];
                        SHADOW_SECTIONS.add(new ShadowSection(
                            mixShadowIdentity(cmd.slot(), cmd.sceneId(), cmd.instance(), secKey),
                            st.syncedRevision,
                            wcx, wcy, wcz, secRadius,
                            ox, oy, oz, mat12.clone(),
                            qx, qy, qz, qw,
                            cmd.tintRgba(), cmd.sceneId(), cmd.instance(),
                            s0 != null ? s0.offsetTexels : 0, s0 != null ? s0.bakedTexelOffset : 0, s0 != null ? s0.indexCount : 0,
                            s1 != null ? s1.offsetTexels : 0, s1 != null ? s1.bakedTexelOffset : 0, s1 != null ? s1.indexCount : 0,
                            s2 != null ? s2.offsetTexels : 0, s2 != null ? s2.bakedTexelOffset : 0, s2 != null ? s2.indexCount : 0,
                            s2 != null && s2.indexCount > 0 && snap.colorShadowSections.contains(secKey)
                        ));
                    }
                    if (!secInCam) continue;

                    // Intersect section [0,16]^3 with scene AABB for seam-free 2x2x2 world light sampling.
                    int bx0 = Math.clamp(snap.minX - ox, 0, 16);
                    int by0 = Math.clamp(snap.minY - oy, 0, 16);
                    int bz0 = Math.clamp(snap.minZ - oz, 0, 16);
                    int bx1 = Math.clamp(snap.maxX - ox, bx0, 16);
                    int by1 = Math.clamp(snap.maxY - oy, by0, 16);
                    int bz1 = Math.clamp(snap.maxZ - oz, bz0, 16);
                    int packedBox = packLightBox(bx0, by0, bz0, bx1, by1, bz1);
                    sampleEasedSectionLight(
                        level, samplePos, cmd.slot(), cmd.sceneId(), cmd.instance(), se.getLongKey(),
                        snap, ox, oy, oz, bx0, by0, bz0, bx1, by1, bz1,
                        pos3[0], pos3[1], pos3[2], cmd.pivotX(), cmd.pivotY(), cmd.pivotZ(),
                        r00, r01, r02, r10, r11, r12, r20, r21, r22, sc,
                        lightAlpha, light4
                    );

                    // Camera in section-local space for translucent quad sorting: R^T * (-t_cam) / scale.
                    double ntx = -mat12[3];
                    double nty = -mat12[7];
                    double ntz = -mat12[11];
                    double invSc = 1.0 / sc;
                    float camLx = (float) ((r00 * ntx + r10 * nty + r20 * ntz) * invSc);
                    float camLy = (float) ((r01 * ntx + r11 * nty + r21 * ntz) * invSc);
                    float camLz = (float) ((r02 * ntx + r12 * nty + r22 * ntz) * invSc);

                    for (int li = 0; li < LAYER_COUNT && instCount < MAX_SECTION_DRAWS_PER_FRAME; li++) {
                        LayerGpuSlice slice = mesh.layers[li];
                        if (slice == null || slice.indexCount <= 0) continue;
                        int idx = instCount++;
                        ensureInstScratch(instCount * INSTANCE_STRIDE);
                        writeInstance(instScratch, idx * INSTANCE_STRIDE,
                            ox, oy, oz, slice.offsetTexels, slice.bakedTexelOffset,
                            mat12, light4, cmd.tintRgba(), packedBox, cmd.sceneId(), cmd.instance());
                        if (slice.indexCount > maxSeqIdx) maxSeqIdx = slice.indexCount;
                        PendingDraw pd = new PendingDraw(
                            idx, slice.indexCount, slice.faceCount, slice.centroids, distSq, camLx, camLy, camLz);
                        if (fading || li == LAYER_TRANSLUCENT) {
                            transDraws.add(pd);
                            if (li == LAYER_TRANSLUCENT && snap.waterSections.contains(secKey)) {
                                preparedHasTransWater = true;
                            }
                            if (fading || li != LAYER_TRANSLUCENT || !snap.waterSections.contains(secKey)
                                || snap.colorShadowSections.contains(secKey)) {
                                preparedHasTransNonWater = true;
                            }
                        } else if (li == LAYER_CUTOUT) {
                            cutoutDraws.add(pd);
                        } else {
                            solidDraws.add(pd);
                        }
                    }
                }
            }
            evictStaleEasedLight();
        }

        if (instCount == 0) return;

        // Sort translucent section-instances back-to-front by camera distance.
        int totalSortedIndices = 0;
        if (!transDraws.isEmpty()) {
            boolean anyCentroids = false;
            for (int i = 0, tn = transDraws.size(); i < tn; i++) {
                if (transDraws.get(i).centroids != null && transDraws.get(i).faceCount > 0) {
                    anyCentroids = true;
                    break;
                }
            }
            transDraws.sort(Comparator.comparingDouble((PendingDraw d) -> d.distSq).reversed());
            if (anyCentroids) {
                // Allocate bounded per-quad sorting budget to the closest translucent sections first.
                int sortedQuads = 0;
                for (int i = transDraws.size() - 1; i >= 0; i--) {
                    PendingDraw d = transDraws.get(i);
                    if (d.centroids != null && d.faceCount > 0 && sortedQuads + d.faceCount <= MAX_SORTED_TRANSLUCENT_QUADS) {
                        d.sortedFirstIndex = totalSortedIndices;
                        totalSortedIndices += d.faceCount * 6;
                        sortedQuads += d.faceCount;
                    }
                }
            }
            if (totalSortedIndices > 0) {
                ensureTidxScratch(totalSortedIndices * 4);
                tidxScratch.clear();
                for (int i = transDraws.size() - 1; i >= 0; i--) {
                    PendingDraw d = transDraws.get(i);
                    if (d.sortedFirstIndex < 0) continue;
                    int[] order = sortQuadsBackToFrontScratch(d.centroids, d.faceCount, d.camLx, d.camLy, d.camLz);
                    int base = d.sortedFirstIndex * 4;
                    for (int q = 0; q < d.faceCount; q++) {
                        int v0 = order[q] << 2;
                        int o = base + q * 24;
                        tidxScratch.putInt(o, v0);
                        tidxScratch.putInt(o + 4, v0 + 1);
                        tidxScratch.putInt(o + 8, v0 + 2);
                        tidxScratch.putInt(o + 12, v0 + 2);
                        tidxScratch.putInt(o + 16, v0 + 3);
                        tidxScratch.putInt(o + 20, v0);
                    }
                }
                tidxScratch.position(0).limit(totalSortedIndices * 4);
            }
        }

        int ring = (int) (frameCounter % RING_FRAMES);
        int instBytes = instCount * INSTANCE_STRIDE;
        instScratch.position(0).limit(instBytes);
        activeInstBuf = ensureRingBuffer(device, INST_RING, ring, instBytes,
            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, "marrow_posed_inst_");
        encoder.writeToBuffer(activeInstBuf.slice(0L, instBytes), instScratch);

        if (totalSortedIndices > 0) {
            int tidxBytes = totalSortedIndices * 4;
            activeTidxBuf = ensureRingBuffer(device, TIDX_RING, ring, tidxBytes,
                GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, "marrow_posed_tidx_");
            encoder.writeToBuffer(activeTidxBuf.slice(0L, tidxBytes), tidxScratch);
        } else {
            activeTidxBuf = null;
        }

        DeviceFeatures features = device.getDeviceInfo().features();
        activeUseIndirect = features.drawIndirect() && features.nonZeroFirstInstance();
        int totalCmds = solidDraws.size() + cutoutDraws.size() + transDraws.size() * 2;
        if (activeUseIndirect) {
            ensureIndScratch(totalCmds * RenderPass.INDIRECT_INDEXED_DRAW_SIZE);
            indScratch.clear();
            int cursor = 0;
            LAYER_CMD_OFFSET[LAYER_SOLID] = cursor;
            LAYER_CMD_COUNT[LAYER_SOLID] = solidDraws.size();
            for (PendingDraw d : solidDraws) {
                writeIndirectCmd(indScratch, cursor++, d.indexCount, 0, d.instanceIndex);
            }
            LAYER_CMD_OFFSET[LAYER_CUTOUT] = cursor;
            LAYER_CMD_COUNT[LAYER_CUTOUT] = cutoutDraws.size();
            for (PendingDraw d : cutoutDraws) {
                writeIndirectCmd(indScratch, cursor++, d.indexCount, 0, d.instanceIndex);
            }
            // Classic transparency: contiguous runs of sorted vs sequential index buffers in back-to-front order.
            int runStart = cursor;
            int runCount = 0;
            boolean runSorted = false;
            for (PendingDraw d : transDraws) {
                boolean isSorted = d.sortedFirstIndex >= 0;
                if (runCount > 0 && isSorted != runSorted) {
                    TRANSLUCENT_CLASSIC_RUNS.add(new DrawRun(runStart, runCount, runSorted));
                    runStart = cursor;
                    runCount = 0;
                }
                runSorted = isSorted;
                writeIndirectCmd(indScratch, cursor++, d.indexCount, isSorted ? d.sortedFirstIndex : 0, d.instanceIndex);
                runCount++;
            }
            if (runCount > 0) {
                TRANSLUCENT_CLASSIC_RUNS.add(new DrawRun(runStart, runCount, runSorted));
            }
            // OIT transparency: single sequential-index indirect batch (order-independent).
            translucentOitCmdOffset = cursor;
            translucentOitCmdCount = transDraws.size();
            for (PendingDraw d : transDraws) {
                writeIndirectCmd(indScratch, cursor++, d.indexCount, 0, d.instanceIndex);
            }
            int indBytes = cursor * RenderPass.INDIRECT_INDEXED_DRAW_SIZE;
            indScratch.position(0).limit(indBytes);
            activeIndBuf = ensureRingBuffer(device, IND_RING, ring, indBytes,
                GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_COPY_DST, "marrow_posed_ind_");
            encoder.writeToBuffer(activeIndBuf.slice(0L, indBytes), indScratch);
        } else {
            for (PendingDraw d : solidDraws) DIRECT_SOLID.add(new DirectCmd(d.indexCount, 0, d.instanceIndex, false));
            for (PendingDraw d : cutoutDraws) DIRECT_CUTOUT.add(new DirectCmd(d.indexCount, 0, d.instanceIndex, false));
            for (PendingDraw d : transDraws) {
                boolean isSorted = d.sortedFirstIndex >= 0;
                DIRECT_TRANSLUCENT_CLASSIC.add(new DirectCmd(d.indexCount, isSorted ? d.sortedFirstIndex : 0, d.instanceIndex, isSorted));
                DIRECT_TRANSLUCENT_OIT.add(new DirectCmd(d.indexCount, 0, d.instanceIndex, false));
            }
            activeIndBuf = null;
        }

        if (maxSeqIdx > 0) {
            RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            seq.requestIndexCount(maxSeqIdx);
            seq.getBuffer(maxSeqIdx);
            activeMaxSeqIndices = maxSeqIdx;
        }
        hasPreparedDraws = true;
    }

    /** Writes one 104-byte posed-instance record at byte offset {@code o} in {@code buf}. */
    public static void writeInstance(
        ByteBuffer buf, int o,
        int ox, int oy, int oz, int faceTexelOff, int bakedTexelOff,
        float[] mat12, int[] light4, int tintRgba, int packedBox, int sceneId, int instanceId
    ) {
        buf.putInt(o, ox);
        buf.putInt(o + 4, oy);
        buf.putInt(o + 8, oz);
        buf.putFloat(o + 12, 1.0f);
        buf.putInt(o + 16, faceTexelOff);
        buf.putInt(o + 20, bakedTexelOff);
        for (int i = 0; i < 12; i++) {
            buf.putFloat(o + 24 + i * 4, mat12[i]);
        }
        buf.putInt(o + 72, light4[0]);
        buf.putInt(o + 76, light4[1]);
        buf.putInt(o + 80, light4[2]);
        buf.putInt(o + 84, light4[3]);
        buf.putInt(o + 88, tintRgba);
        buf.putInt(o + 92, packedBox);
        buf.putInt(o + 96, sceneId);
        buf.putInt(o + 100, instanceId);
    }

    private static void writeIndirectCmd(ByteBuffer buf, int cmdIdx, int indexCount, int firstIndex, int firstInstance) {
        int o = cmdIdx * RenderPass.INDIRECT_INDEXED_DRAW_SIZE;
        buf.putInt(o, indexCount);
        buf.putInt(o + 4, 1);
        buf.putInt(o + 8, firstIndex);
        buf.putInt(o + 12, 0);
        buf.putInt(o + 16, firstInstance);
    }

    private static void sampleEasedSectionLight(
        ClientLevel level, BlockPos.MutableBlockPos samplePos,
        int slot, int sceneId, int instance, long secKey,
        SceneSnapshot snap, int ox, int oy, int oz,
        int bx0, int by0, int bz0, int bx1, int by1, int bz1,
        double wx0, double wy0, double wz0, float pivX, float pivY, float pivZ,
        double r00, double r01, double r02, double r10, double r11, double r12, double r20, double r21, double r22,
        double sc, float alpha, int[] out4
    ) {
        // Inset by 0.5 only on the scene's outer boundary so adjacent sections share exact interior sample points.
        double sx0 = (ox + bx0 == snap.minX) ? Math.min(bx0 + 0.5, bx1) : bx0;
        double sx1 = (ox + bx1 == snap.maxX) ? Math.max(bx1 - 0.5, sx0) : bx1;
        double sy0 = (oy + by0 == snap.minY) ? Math.min(by0 + 0.5, by1) : by0;
        double sy1 = (oy + by1 == snap.maxY) ? Math.max(by1 - 0.5, sy0) : by1;
        double sz0 = (oz + bz0 == snap.minZ) ? Math.min(bz0 + 0.5, bz1) : bz0;
        double sz1 = (oz + bz1 == snap.maxZ) ? Math.max(bz1 - 0.5, sz0) : bz1;

        long lk = mixLightKey(slot, sceneId, instance, secKey);
        EasedLight el = EASED_LIGHT.get(lk);
        boolean fresh = (el == null || el.slot != slot || el.sceneId != sceneId
            || el.instance != instance || el.secKey != secKey);
        if (fresh) {
            el = new EasedLight();
            el.slot = slot;
            el.sceneId = sceneId;
            el.instance = instance;
            el.secKey = secKey;
            if (EASED_LIGHT.size() < MAX_EASED_LIGHT_ENTRIES) {
                EASED_LIGHT.put(lk, el);
            }
        }
        el.lastFrame = frameCounter;

        int minY = level.getMinY();
        int maxY = level.getMaxY();
        boolean hasSky = level.dimensionType().hasSkyLight();
        int defaultSky = hasSky ? 15 : 0;
        boolean forceResample = fresh || !el.hasSample || (frameCounter - el.lastSampleFrame) >= LIGHT_RESAMPLE_INTERVAL_FRAMES;
        for (int c = 0; c < 8; c++) {
            double lx = ox + ((c & 1) == 0 ? sx0 : sx1) - pivX;
            double ly = oy + ((c & 2) == 0 ? sy0 : sy1) - pivY;
            double lz = oz + ((c & 4) == 0 ? sz0 : sz1) - pivZ;
            int px = Mth.floor(wx0 + (r00 * lx + r01 * ly + r02 * lz) * sc);
            int py = Mth.floor(wy0 + (r10 * lx + r11 * ly + r12 * lz) * sc);
            int pz = Mth.floor(wz0 + (r20 * lx + r21 * ly + r22 * lz) * sc);
            if (forceResample || px != el.lastPx[c] || py != el.lastPy[c] || pz != el.lastPz[c]) {
                el.lastPx[c] = px;
                el.lastPy[c] = py;
                el.lastPz[c] = pz;
                int bl = 0;
                int sl = defaultSky;
                if (level.hasChunk(px >> 4, pz >> 4)) {
                    int packed = sampleWorldLightLevels(level, samplePos, px, py, pz, minY, maxY, hasSky);
                    bl = packed & 0xF;
                    sl = (packed >>> 4) & 0xF;
                }
                el.targetBlock[c] = bl;
                el.targetSky[c] = sl;
            }
            el.block[c] = fresh ? el.targetBlock[c] : easeLight(el.block[c], el.targetBlock[c], alpha);
            el.sky[c] = fresh ? el.targetSky[c] : easeLight(el.sky[c], el.targetSky[c], alpha);
        }
        el.hasSample = true;
        if (forceResample) {
            el.lastSampleFrame = frameCounter;
        }
        out4[0] = packLightCorner(el.block[0], el.sky[0]) | (packLightCorner(el.block[1], el.sky[1]) << 16);
        out4[1] = packLightCorner(el.block[2], el.sky[2]) | (packLightCorner(el.block[3], el.sky[3]) << 16);
        out4[2] = packLightCorner(el.block[4], el.sky[4]) | (packLightCorner(el.block[5], el.sky[5]) << 16);
        out4[3] = packLightCorner(el.block[6], el.sky[6]) | (packLightCorner(el.block[7], el.sky[7]) << 16);
    }

    /**
     * Clamps {@code y} into the level's light-section span ({@code [minY - 16, maxY + 16]})
     * intersected with {@code BlockPos.asLong}'s 12-bit signed Y range ({@code [-2048, 2047]}), so
     * posed scenes above {@code y = 2047} or below {@code y = -2048} never wrap across the world.
     */
    static int clampLightSampleY(int y, int minY, int maxY) {
        long lo = Math.max(-2048L, (long) minY - 16L);
        long hi = Math.min(2047L, (long) maxY + 16L);
        if (lo > hi) {
            return (int) Math.clamp((long) y, -2048L, 2047L);
        }
        return (int) Math.clamp((long) y, lo, hi);
    }

    /**
     * Returns {@code (sky << 4) | block} for {@code (px, py, pz)} without 12-bit {@code BlockPos}
     * Y wrap. Above {@code maxY + 15}, block light is always {@code 0} and sky light is {@code 15}
     * when {@code hasSky} is {@code true} (else {@code 0}, e.g. Nether/End). Below {@code minY - 15},
     * block light is {@code 0} and sky light is sampled at {@link #clampLightSampleY}.
     */
    static int resolveLightLevels(int py, int minY, int maxY, boolean hasSky, int sampledBlock, int sampledSky) {
        if ((long) py > (long) maxY + 15L) {
            return hasSky ? (15 << 4) : 0;
        }
        int bl = ((long) py < (long) minY - 15L) ? 0 : Math.clamp(sampledBlock, 0, 15);
        int sl = hasSky ? Math.clamp(sampledSky, 0, 15) : 0;
        return (sl << 4) | bl;
    }

    private static int sampleWorldLightLevels(
        ClientLevel level, BlockPos.MutableBlockPos samplePos,
        int px, int py, int pz, int minY, int maxY, boolean hasSky
    ) {
        if ((long) py > (long) maxY + 15L) {
            return hasSky ? (15 << 4) : 0;
        }
        int sy = clampLightSampleY(py, minY, maxY);
        samplePos.set(px, sy, pz);
        int bl = ((long) py < (long) minY - 15L) ? 0 : level.getBrightness(LightLayer.BLOCK, samplePos);
        int sl = hasSky ? level.getBrightness(LightLayer.SKY, samplePos) : 0;
        return resolveLightLevels(py, minY, maxY, hasSky, bl, sl);
    }

    private static void evictStaleEasedLight() {
        if (EASED_LIGHT.isEmpty() || (frameCounter & 15L) != 0L) return;
        long cutoff = frameCounter - EASED_LIGHT_TTL_FRAMES;
        EASED_LIGHT.values().removeIf(v -> v.lastFrame < cutoff);
    }

    private static void drainCompletedBuilds(GpuDevice device, CommandEncoder encoder) {
        long curEpoch = EPOCH.get();
        int drained = 0;
        int uploadedBytes = 0;
        long deadlineNs = System.nanoTime() + MAX_UPLOAD_NANOS_PER_FRAME;
        CompiledSectionResult res;
        while (drained < MAX_UPLOADS_PER_FRAME && uploadedBytes < MAX_UPLOAD_BYTES_PER_FRAME
            && (drained == 0 || System.nanoTime() - deadlineNs < 0L)
            && (res = COMPLETED_BUILDS.poll()) != null) {
            COMPLETED_BUILDS_COUNT.updateAndGet(v -> Math.max(0, v - 1));
            drained++;
            if (res.epoch != curEpoch) continue;
            synchronized (STATE_LOCK) {
                PosedSceneState st = SCENE_STATES.get(res.sceneKey);
                if (st == null || st.evicted) continue;
                long expected = st.inFlightJobs.get(res.sectionKey);
                if (expected != res.jobId) continue;
                st.inFlightJobs.remove(res.sectionKey);
                if (res.layers == null) {
                    // Failed worker bake; leave previous mesh (if any) and do not spin infinitely.
                    st.readySections.putIfAbsent(res.sectionKey, SectionGpuMesh.EMPTY);
                    continue;
                }
                LayerGpuSlice[] slices = new LayerGpuSlice[LAYER_COUNT];
                boolean any = false;
                boolean oom = false;
                int bytesThis = 0;
                int texelsThis = 0;
                for (int li = 0; li < LAYER_COUNT; li++) {
                    CompiledLayerData ld = res.layers[li];
                    if (ld == null || ld.bytes.length == 0) continue;
                    int texels = ld.bytes.length / TEXEL_BYTES;
                    int off = allocArena(device, encoder, texels);
                    if (off < 0) {
                        oom = true;
                        for (int rli = li; rli < LAYER_COUNT; rli++) {
                            CompiledLayerData rld = res.layers[rli];
                            if (rld != null && rld.bytes.length > 0) {
                                texelsThis += rld.bytes.length / TEXEL_BYTES;
                            }
                        }
                        break;
                    }
                    ensureUploadScratch(ld.bytes.length);
                    uploadScratch.clear();
                    uploadScratch.put(ld.bytes);
                    uploadScratch.flip();
                    encoder.writeToBuffer(arenaBuffer.slice((long) off * TEXEL_BYTES, ld.bytes.length), uploadScratch);
                    int bakedOff = off + (ld.faceCount * ld.faceBytes) / TEXEL_BYTES;
                    slices[li] = new LayerGpuSlice(off, texels, bakedOff, ld.faceCount, ld.indexCount, ld.centroids);
                    any = true;
                    bytesThis += ld.bytes.length;
                    texelsThis += texels;
                }
                if (oom) {
                    for (int li = 0; li < LAYER_COUNT; li++) {
                        if (slices[li] != null) ARENA_ALLOC.free(slices[li].offsetTexels, slices[li].lengthTexels);
                    }
                    if (st.occupiedSections.contains(res.sectionKey)) {
                        st.pendingSections.add(res.sectionKey);
                    }
                    if (pendingRetiredTexels < texelsThis) {
                        evictOldestNonVisibleSceneLocked(st.sceneKey);
                    }
                    if (!warnedArenaFull) {
                        warnedArenaFull = true;
                        warnDiag("POSED_SCENE_ARENA_FULL",
                            "Shared posed block scene GPU buffer reached its capacity limit; deferring section upload");
                    }
                    break;
                }
                SectionGpuMesh next = any
                    ? new SectionGpuMesh(
                        Mc264BlockScene.unpackSectionX(res.sectionKey),
                        Mc264BlockScene.unpackSectionY(res.sectionKey),
                        Mc264BlockScene.unpackSectionZ(res.sectionKey),
                        slices)
                    : SectionGpuMesh.EMPTY;
                SectionGpuMesh prev = st.readySections.put(res.sectionKey, next);
                if (prev != null) retireSectionMesh(st, prev);
                st.uploadedTexels += texelsThis;
                if (texelsThis > 0) warnedArenaFull = false;
                uploadedBytes += bytesThis;
            }
        }
    }

    /** Evicts GPU slices from the least-recently-visible inactive scene holding texels; returns {@code true} if evicted. */
    private static boolean evictOldestNonVisibleSceneLocked(long protectSceneKey) {
        PosedSceneState victim = null;
        ObjectIterator<PosedSceneState> it = SCENE_STATES.values().iterator();
        while (it.hasNext()) {
            PosedSceneState s = it.next();
            if (s.sceneKey == protectSceneKey || s.uploadedTexels <= 0 || s.readySections.isEmpty()) continue;
            if (s.lastActiveFrame >= frameCounter || s.lastVisibleFrame >= frameCounter - 1L) continue;
            if (victim == null || s.lastVisibleFrame < victim.lastVisibleFrame) {
                victim = s;
            }
        }
        if (victim == null) return false;
        retireAllSections(victim);
        victim.inFlightJobs.clear();
        victim.pendingSections.clear();
        victim.evicted = true;
        victim.evictReadyFrame = frameCounter + RETIRE_DELAY_FRAMES;
        return true;
    }

    private static int allocArena(GpuDevice device, CommandEncoder encoder, int texels) {
        if (arenaBuffer != null) {
            int off = ARENA_ALLOC.alloc(texels);
            if (off >= 0) return off;
        }
        DeviceLimits limits = device.getDeviceInfo().limits();
        long maxMemTexels = limits.maxMemoryAllocationSize() > 0L
            ? limits.maxMemoryAllocationSize() / TEXEL_BYTES
            : MAX_ARENA_TEXELS;
        int maxTexels = (int) Math.min(
            Math.min((long) MAX_ARENA_TEXELS, maxMemTexels),
            Math.max(0L, (long) limits.maxTexelBufferElements()));
        int curCap = ARENA_ALLOC.capacity();
        if (curCap >= maxTexels) return -1;
        long target = Math.max(INITIAL_ARENA_TEXELS, (long) curCap * 2L);
        while (target < (long) curCap + texels && target < maxTexels) {
            target *= 2L;
        }
        int newCap = (int) Math.min(target, maxTexels);
        if (newCap <= curCap || newCap - curCap < texels) return -1;
        long newBytes = (long) newCap * TEXEL_BYTES;
        GpuBuffer fresh;
        try {
            fresh = device.createBuffer(
                () -> "marrow_posed_terrain_vb",
                GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_COPY_SRC,
                newBytes
            );
        } catch (RuntimeException ex) {
            return -1;
        }
        if (arenaBuffer != null && curCap > 0) {
            long oldBytes = (long) curCap * TEXEL_BYTES;
            encoder.copyToBuffer(arenaBuffer.slice(0L, oldBytes), fresh.slice(0L, oldBytes));
            RETIRED_BUFFERS.add(new RetiredBuffer(arenaBuffer, frameCounter + RETIRE_DELAY_FRAMES));
        }
        arenaBuffer = fresh;
        ARENA_ALLOC.growTo(newCap);
        return ARENA_ALLOC.alloc(texels);
    }

    // ---- Terrain-layer draw hook (called inside ChunkSectionsToRender.renderLayers) ----

    /**
     * Hook called immediately after {@code ChunkSectionsToRender.render} for each terrain layer.
     * Single volatile boolean read on frames with no posed scenes.
     */
    public static void renderLayerAfterVanilla(
        ChunkSectionLayer layer,
        RenderPass pass,
        boolean improvedFog,
        boolean cloudsInFog,
        boolean checkWaterMask,
        OitStage oitStage,
        boolean wireframe
    ) {
        if (!hasPreparedDraws || pipelineCompileFailed || layer == null || pass == null) return;
        if (Mc264Adapter.isBloodstreamNativeActive()) return;
        int li = layerIndex(layer);
        boolean isOit = (oitStage != null);
        if (!hasPreparedLayer(li)) return;

        RenderPipeline base = layer.pipeline(true, improvedFog, cloudsInFog, checkWaterMask, oitStage, wireframe);
        RenderPipeline posed = getOrCreatePosedPipeline(base);
        CompiledRenderPipeline compiled;
        try {
            compiled = RenderSystem.getCompiledPipelineNullable(posed, pass.activeSubpass());
        } catch (RuntimeException ex) {
            compiled = null;
            onPipelineCompileFail(posed, ex.getClass().getSimpleName() + ": " + ex.getMessage());
            return;
        }
        if (compiled == null) {
            onPipelineCompileFail(posed, "getCompiledPipelineNullable returned null");
            return;
        }

        RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer seqBuf = activeMaxSeqIndices > 0 ? seq.getBuffer() : null;
        IndexType seqType = seq.type();
        if (seqBuf == null || seqType == null) return;

        pass.setPipeline(compiled);
        int maxIndirect = RenderSystem.getDevice().getDeviceInfo().limits().maxDrawIndirectDrawCount();
        drawPreparedLayer(pass, "TerrainVertexBuffer", li, !isOit, seqBuf, seqType, maxIndirect);
    }

    /** Returns {@code true} when {@link #prepareFrame} prepared at least one draw for {@code layer}. */
    public static boolean hasPreparedLayer(int layer) {
        if (!hasPreparedDraws || layer < 0 || layer >= LAYER_COUNT) return false;
        if (arenaBuffer == null || arenaBuffer.isClosed() || activeInstBuf == null || activeInstBuf.isClosed()) return false;
        boolean isTrans = (layer == LAYER_TRANSLUCENT);
        if (activeUseIndirect) {
            if (activeIndBuf == null || activeIndBuf.isClosed()) return false;
            return isTrans ? (translucentOitCmdCount > 0 || !TRANSLUCENT_CLASSIC_RUNS.isEmpty()) : LAYER_CMD_COUNT[layer] > 0;
        }
        return !directListFor(layer, false).isEmpty();
    }

    public static boolean hasPreparedTranslucentWater() { return hasPreparedDraws && preparedHasTransWater; }
    public static boolean hasPreparedTranslucentNonWater() { return hasPreparedDraws && preparedHasTransNonWater; }
    public static int preparedMaxSequentialIndices() { return hasPreparedDraws ? activeMaxSeqIndices : 0; }

    /**
     * Records the current frame's prepared posed draws for {@code layer} onto {@code pass}.
     * Caller must already have bound the target posed pipeline, push constants, and non-VB uniforms.
     */
    public static int drawPreparedLayer(
        RenderPass pass,
        String terrainVbUniformName,
        int layer,
        boolean useSortedTranslucent,
        GpuBuffer seqBuf,
        IndexType seqType,
        int maxIndirect
    ) {
        if (!hasPreparedLayer(layer) || pass == null || seqBuf == null || seqType == null || seqBuf.isClosed()) {
            return 0;
        }
        boolean isTrans = (layer == LAYER_TRANSLUCENT);
        boolean isOit = isTrans && !useSortedTranslucent;
        pass.setUniform(terrainVbUniformName, arenaBuffer.slice());
        int draws = 0;
        if (activeUseIndirect) {
            int maxBatch = Math.max(1, maxIndirect);
            pass.setVertexBuffer(0, activeInstBuf.slice());
            if (!isTrans) {
                pass.setIndexBuffer(seqBuf, seqType);
                draws += issueIndirect(pass, activeIndBuf, LAYER_CMD_OFFSET[layer], LAYER_CMD_COUNT[layer], maxBatch);
            } else if (isOit) {
                pass.setIndexBuffer(seqBuf, seqType);
                draws += issueIndirect(pass, activeIndBuf, translucentOitCmdOffset, translucentOitCmdCount, maxBatch);
            } else {
                for (DrawRun run : TRANSLUCENT_CLASSIC_RUNS) {
                    if (run.sortedIndex() && activeTidxBuf != null) {
                        pass.setIndexBuffer(activeTidxBuf, IndexType.INT);
                    } else {
                        pass.setIndexBuffer(seqBuf, seqType);
                    }
                    draws += issueIndirect(pass, activeIndBuf, run.cmdOffset(), run.cmdCount(), maxBatch);
                }
            }
        } else {
            List<DirectCmd> list = directListFor(layer, isOit);
            boolean boundSorted = false;
            pass.setIndexBuffer(seqBuf, seqType);
            for (DirectCmd cmd : list) {
                boolean wantSorted = cmd.sortedIndex() && activeTidxBuf != null;
                if (wantSorted != boundSorted) {
                    pass.setIndexBuffer(wantSorted ? activeTidxBuf : seqBuf, wantSorted ? IndexType.INT : seqType);
                    boundSorted = wantSorted;
                }
                GpuBufferSlice instSlice = activeInstBuf.slice((long) cmd.instanceIndex() * INSTANCE_STRIDE, INSTANCE_STRIDE);
                pass.setVertexBuffer(0, instSlice);
                pass.drawIndexed(cmd.indexCount(), 1, cmd.firstIndex(), 0, 0);
                draws++;
            }
        }
        return draws;
    }

    private static List<DirectCmd> directListFor(int li, boolean isOit) {
        if (li == LAYER_SOLID) return DIRECT_SOLID;
        if (li == LAYER_CUTOUT) return DIRECT_CUTOUT;
        return isOit ? DIRECT_TRANSLUCENT_OIT : DIRECT_TRANSLUCENT_CLASSIC;
    }

    private static int issueIndirect(RenderPass pass, GpuBuffer indBuf, int cmdOffset, int count, int maxBatch) {
        long byteOff = (long) cmdOffset * RenderPass.INDIRECT_INDEXED_DRAW_SIZE;
        int rem = count;
        int draws = 0;
        while (rem > 0) {
            int n = Math.min(rem, maxBatch);
            long len = (long) n * RenderPass.INDIRECT_INDEXED_DRAW_SIZE;
            pass.drawIndexedIndirect(indBuf.slice(byteOff, len), n);
            draws++;
            rem -= n;
            byteOff += len;
        }
        return draws;
    }

    private static boolean isColorShadowCasterBlock(Block b) {
        return b instanceof StainedGlassBlock
            || b instanceof StainedGlassPaneBlock
            || b instanceof TintedGlassBlock
            || b instanceof IceBlock
            || b instanceof FrostedIceBlock
            || b instanceof SlimeBlock
            || b instanceof HoneyBlock
            || b instanceof NetherPortalBlock;
    }

    private static long mixShadowIdentity(int slot, int sceneId, int instance, long secKey) {
        long h = (((long) slot) << 32) ^ (sceneId & 0xFFFF_FFFFL);
        h = (h ^ (instance * 0x9E37_79B9_7F4A_7C15L)) * 0xBF58_476D_1CE4_E5B9L;
        h ^= Long.rotateLeft(secKey * 0x94D0_49BB_1331_11EBL, 27);
        return h;
    }

    private static RenderPipeline getOrCreatePosedPipeline(RenderPipeline base) {
        RenderPipeline cached = PIPELINE_CACHE.get(base);
        if (cached != null) return cached;
        ShaderDefines src = base.getShaderDefines();
        Set<String> flags = new LinkedHashSet<>(src.flags());
        flags.add(POSED_DEFINE);
        ShaderDefines defs = new ShaderDefines(src.values(), Collections.unmodifiableSet(flags));
        Identifier baseLoc = base.getLocation();
        Identifier loc = Identifier.fromNamespaceAndPath("marrow", "posed/" + baseLoc.getPath());
        cached = new PosedRenderPipeline(base, loc, defs);
        PIPELINE_CACHE.put(base, cached);
        return cached;
    }

    private static void onPipelineCompileFail(RenderPipeline posed, String reason) {
        pipelineCompileFailed = true;
        if (!warnedCompileFail) {
            warnedCompileFail = true;
            warnDiag("POSED_SCENE_PIPELINE_FAIL",
                "Failed compiling posed terrain pipeline " + posed.getLocation() + ": " + reason);
        }
    }

    // ---- Lifecycle & inspection (shared with #1437 / #1441) ----

    /** Returns an unmodifiable view of this frame's resolved, non-prepare, frustum-visible poses. */
    static List<ResolvedPose> currentFramePoses() {
        return Collections.unmodifiableList(RESOLVED_POSES);
    }

    /** Returns a snapshot of the most recent frame's in-range poses eligible for scene BE ticking. */
    static List<ResolvedPose> snapshotTickablePoses() {
        synchronized (STATE_LOCK) {
            ArrayList<ResolvedPose> src = !TICKABLE_POSES.isEmpty() ? TICKABLE_POSES : LAST_TICKABLE_POSES;
            if (src.isEmpty()) {
                return Collections.emptyList();
            }
            return new ArrayList<>(src);
        }
    }

    /** Looks up the latest active resolved pose for {@code (slot, sceneId)}, or {@code null}. */
    static ResolvedPose findTickablePose(int slot, int sceneId) {
        synchronized (STATE_LOCK) {
            ArrayList<ResolvedPose> src = !TICKABLE_POSES.isEmpty() ? TICKABLE_POSES : LAST_TICKABLE_POSES;
            for (int i = 0; i < src.size(); i++) {
                ResolvedPose p = src.get(i);
                if (p.slot() == slot && p.sceneId() == sceneId) {
                    return p;
                }
            }
            return null;
        }
    }

    private static boolean warnedBeRenderFail;

    /**
     * Submits block entities for every active, frustum-visible posed scene in
     * {@link #currentFramePoses()} (skipping {@link ClientVfxCodec#SCENE_POSE_NO_BLOCK_ENTITIES}
     * and {@link ClientVfxCodec#SCENE_POSE_PREPARE}). Called from
     * {@link Mc264Adapter#onSubmitEntities} inside {@code LevelRenderer.submitFeatures} before
     * features are prepared.
     *
     * <p>When the same mod slot hid the real block at {@code home + (x, y, z)} via
     * {@link Mc264HiddenBlocks#isHiddenBySlot} and its {@code BlockEntityType} matches, the live
     * {@link ClientLevel} block entity is rendered in place of the scene's non-ticking copy so
     * animations such as opening chest lids continue while moving.
     */
    static void submitBlockEntities(
        Minecraft mc,
        LevelRenderState levelState,
        net.minecraft.client.renderer.SubmitNodeCollector collector
    ) {
        if (!hasActivePoses || mc == null || levelState == null || collector == null) {
            return;
        }
        // submitFeatures runs before prepareChunkRenders in LevelRenderer.renderLevel;
        // prepareFrame is idempotent per frame and populates currentFramePoses().
        prepareFrame(levelState);
        List<ResolvedPose> poses = currentFramePoses();
        if (poses.isEmpty()) {
            return;
        }
        ClientLevel level = mc.level;
        net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher disp = mc.getBlockEntityRenderDispatcher();
        CameraRenderState cam = levelState.cameraRenderState;
        if (level == null || disp == null || cam == null || cam.pos == null) {
            return;
        }
        Vec3 camPos = cam.pos;
        Frustum frustum = cam.cullFrustum;
        int dim = Mc264Adapter.dimensionId(level);
        float partialTick = mc.getDeltaTracker() != null
            ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false)
            : 0.0f;
        boolean anyHidden = Mc264HiddenBlocks.hasAnyHidden();
        Mc264SceneLevel sceneLevel = Mc264BlockScene.acquireSceneLevel(level);
        com.mojang.blaze3d.vertex.PoseStack poseStack = null;
        BlockPos.MutableBlockPos mpos = null;
        org.joml.Quaternionf quat = null;
        int drawn = 0;
        final int cap = ClientVfxCodec.BLOCK_SCENE_BE_MAX_PER_FRAME;

        for (int pi = 0; pi < poses.size() && drawn < cap; pi++) {
            ResolvedPose pose = poses.get(pi);
            if ((pose.flags() & (ClientVfxCodec.SCENE_POSE_NO_BLOCK_ENTITIES | ClientVfxCodec.SCENE_POSE_PREPARE)) != 0) {
                continue;
            }
            float scale = pose.scale();
            if (scale <= 0.0f || (pose.tintRgba() & 0xFF) == 0) {
                continue;
            }
            Mc264BlockScene.SceneBeSnapshot snap =
                Mc264BlockScene.snapshotBlockEntities(pose.slot(), pose.sceneId(), level.registryAccess());
            if (snap == null || snap.entries().length == 0) {
                continue;
            }
            if (poseStack == null) {
                poseStack = new com.mojang.blaze3d.vertex.PoseStack();
                mpos = new BlockPos.MutableBlockPos();
                quat = new org.joml.Quaternionf();
            }
            double qx = pose.qx(), qy = pose.qy(), qz = pose.qz(), qw = pose.qw();
            quat.set((float) qx, (float) qy, (float) qz, (float) qw);
            double r00 = 1.0 - 2.0 * (qy * qy + qz * qz);
            double r01 = 2.0 * (qx * qy - qz * qw);
            double r02 = 2.0 * (qx * qz + qy * qw);
            double r10 = 2.0 * (qx * qy + qz * qw);
            double r11 = 1.0 - 2.0 * (qx * qx + qz * qz);
            double r12 = 2.0 * (qy * qz - qx * qw);
            double r20 = 2.0 * (qx * qz - qy * qw);
            double r21 = 2.0 * (qy * qz + qx * qw);
            double r22 = 1.0 - 2.0 * (qx * qx + qy * qy);
            boolean canReuseLive = anyHidden && snap.hasHome();
            double sc = scale;
            double rad = 1.75 * sc;
            double scaleDist = Math.max(1.0, sc);

            if (sceneLevel != null) {
                sceneLevel.bind(snap.frozenSections(), snap.beMap(), snap.hasBounds(), snap.maxY(), pose);
            }
            try {
                for (Mc264BlockScene.SceneBeItem item : snap.entries()) {
                    if (drawn >= cap) break;
                    double ox = item.x() - pose.pivotX();
                    double oy = item.y() - pose.pivotY();
                    double oz = item.z() - pose.pivotZ();
                    double cx = ox + 0.5;
                    double cy = oy + 0.5;
                    double cz = oz + 0.5;
                    double wcx = pose.worldX() + (r00 * cx + r01 * cy + r02 * cz) * sc;
                    double wcy = pose.worldY() + (r10 * cx + r11 * cy + r12 * cz) * sc;
                    double wcz = pose.worldZ() + (r20 * cx + r21 * cy + r22 * cz) * sc;

                    BlockEntity be = item.be();
                    boolean reusedLive = false;
                    if (canReuseLive) {
                        int hx = snap.homeX() + item.x();
                        int hy = snap.homeY() + item.y();
                        int hz = snap.homeZ() + item.z();
                        if (Mc264HiddenBlocks.isHiddenBySlot(pose.slot(), dim, hx, hy, hz)) {
                            BlockEntity live = level.getBlockEntity(mpos.set(hx, hy, hz));
                            if (live != null && !live.isRemoved() && live.getType() == item.type()) {
                                be = live;
                                reusedLive = true;
                            }
                        }
                    }
                    if (be == null) continue;
                    if (!reusedLive && sceneLevel != null && be.getLevel() != sceneLevel) {
                        be.setLevel(sceneLevel);
                    }
                    var renderer = disp.getRenderer(be);
                    if (renderer == null) continue;
                    if (!renderer.shouldRenderOffScreen()) {
                        double vd = renderer.getViewDistance() * scaleDist;
                        double dx = wcx - camPos.x;
                        double dy = wcy - camPos.y;
                        double dz = wcz - camPos.z;
                        if (dx * dx + dy * dy + dz * dz > vd * vd) continue;
                        if (frustum != null && !frustum.isVisible(new AABB(
                            wcx - rad, wcy - rad, wcz - rad, wcx + rad, wcy + rad, wcz + rad))) {
                            continue;
                        }
                    }
                    int bePx = Mth.floor(wcx);
                    int bePy = Mth.floor(wcy);
                    int bePz = Mth.floor(wcz);
                    boolean beHasSky = level.dimensionType().hasSkyLight();
                    int beLv = level.hasChunk(bePx >> 4, bePz >> 4)
                        ? sampleWorldLightLevels(level, mpos, bePx, bePy, bePz, level.getMinY(), level.getMaxY(), beHasSky)
                        : (beHasSky ? (15 << 4) : 0);
                    int light = net.minecraft.util.LightCoordsUtil.pack(beLv & 0xF, (beLv >>> 4) & 0xF);
                    double wox = pose.worldX() + (r00 * ox + r01 * oy + r02 * oz) * sc;
                    double woy = pose.worldY() + (r10 * ox + r11 * oy + r12 * oz) * sc;
                    double woz = pose.worldZ() + (r20 * ox + r21 * oy + r22 * oz) * sc;
                    if (submitSingleSceneBe(renderer, be, partialTick, camPos, light,
                        wox - camPos.x, woy - camPos.y, woz - camPos.z, quat, scale,
                        poseStack, collector, cam)) {
                        drawn++;
                    }
                }
            } finally {
                if (sceneLevel != null) {
                    sceneLevel.clearBinding();
                }
            }
        }
    }

    private static <E extends BlockEntity, S extends net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState>
    boolean submitSingleSceneBe(
        net.minecraft.client.renderer.blockentity.BlockEntityRenderer<E, S> renderer,
        E be,
        float partialTick,
        Vec3 camPos,
        int lightCoords,
        double tx, double ty, double tz,
        org.joml.Quaternionf quat,
        float scale,
        com.mojang.blaze3d.vertex.PoseStack poseStack,
        net.minecraft.client.renderer.SubmitNodeCollector collector,
        CameraRenderState cam
    ) {
        try {
            S rs = renderer.createRenderState();
            renderer.extractRenderState(be, rs, partialTick, camPos, null);
            rs.lightCoords = lightCoords;
            poseStack.pushPose();
            try {
                poseStack.translate(tx, ty, tz);
                poseStack.rotate(quat);
                if (scale != 1.0f) {
                    poseStack.scale(scale, scale, scale);
                }
                // Call renderer.submit directly so Mc264BlockEntityPose's hidden-block guard does
                // not suppress a reused live BlockEntity at home + (x, y, z).
                renderer.submit(rs, poseStack, collector, cam);
            } finally {
                poseStack.popPose();
            }
            return true;
        } catch (RuntimeException ex) {
            if (!warnedBeRenderFail) {
                warnedBeRenderFail = true;
                System.err.println("[Marrow] WARN: SCENE_BE_RENDER_FAIL: " + ex);
            }
            return false;
        }
    }

    /** Returns an unmodifiable view of this frame's shadow-eligible posed sections (populated when a native Look is active). */
    public static List<ShadowSection> currentShadowSections() {
        return Collections.unmodifiableList(SHADOW_SECTIONS);
    }

    /** Returns the shared {@code TerrainVertexBuffer} arena (or {@code null} if not yet allocated). */
    public static GpuBuffer sharedVertexBuffer() {
        return arenaBuffer;
    }

    static int queuedPoseCount() {
        synchronized (STATE_LOCK) {
            return QUEUED_POSES.size();
        }
    }

    static void onSceneFreed(long sceneKey) {
        synchronized (STATE_LOCK) {
            removeSceneStateLocked(sceneKey);
            int slot = (int) (sceneKey >>> 32);
            int sceneId = (int) sceneKey;
            QUEUED_POSES.removeIf(p -> p.slot() == slot && p.sceneId() == sceneId);
            TICKABLE_POSES.removeIf(p -> p.slot() == slot && p.sceneId() == sceneId);
            LAST_TICKABLE_POSES.removeIf(p -> p.slot() == slot && p.sceneId() == sceneId);
            hasLastTickablePoses = !LAST_TICKABLE_POSES.isEmpty();
            EASED_LIGHT.values().removeIf(v -> v.slot == slot && v.sceneId == sceneId);
            if (QUEUED_POSES.isEmpty()) hasActivePoses = false;
        }
    }

    static void clearSlot(int slot) {
        synchronized (STATE_LOCK) {
            ObjectIterator<Long2ObjectMap.Entry<PosedSceneState>> it = SCENE_STATES.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                Long2ObjectMap.Entry<PosedSceneState> e = it.next();
                if ((int) (e.getLongKey() >>> 32) == slot) {
                    retireAllSections(e.getValue());
                    it.remove();
                }
            }
            ObjectIterator<Long2ObjectMap.Entry<double[]>> pit = LAST_POSE_PIVOTS.long2ObjectEntrySet().fastIterator();
            while (pit.hasNext()) {
                if ((int) (pit.next().getLongKey() >>> 32) == slot) {
                    pit.remove();
                }
            }
            QUEUED_POSES.removeIf(p -> p.slot() == slot);
            TICKABLE_POSES.removeIf(p -> p.slot() == slot);
            LAST_TICKABLE_POSES.removeIf(p -> p.slot() == slot);
            hasLastTickablePoses = !LAST_TICKABLE_POSES.isEmpty();
            EASED_LIGHT.values().removeIf(v -> v.slot == slot);
            if (QUEUED_POSES.isEmpty()) hasActivePoses = false;
        }
    }

    private static void removeSceneStateLocked(long sceneKey) {
        LAST_POSE_PIVOTS.remove(sceneKey);
        PosedSceneState st = SCENE_STATES.remove(sceneKey);
        if (st != null) {
            retireAllSections(st);
        }
    }

    /** Clears per-frame queued poses and eased light on dimension/world swap (scenes stay per {@link Mc264BlockScene}). */
    static void onWorldSwap() {
        synchronized (STATE_LOCK) {
            QUEUED_POSES.clear();
            RESOLVED_POSES.clear();
            TICKABLE_POSES.clear();
            LAST_TICKABLE_POSES.clear();
            hasLastTickablePoses = false;
            SHADOW_SECTIONS.clear();
            preparedHasTransWater = false;
            preparedHasTransNonWater = false;
            EASED_LIGHT.clear();
            hasLastCam = false;
            hasActivePoses = false;
            hasPreparedDraws = false;
            preparedThisFrame = false;
        }
        Mc264BlockScene.clearSceneLevelCacheIfPopulated();
        POSES_SCRATCH.clear();
        SOLID_DRAWS_SCRATCH.clear();
        CUTOUT_DRAWS_SCRATCH.clear();
        TRANS_DRAWS_SCRATCH.clear();
    }

    /** Clears per-frame pose queues and prepared draw state at the end of each rendered frame. */
    static void endFrame() {
        if (!hasActivePoses && !hasPreparedDraws && !preparedThisFrame && PENDING_CLOSE.isEmpty()
            && !hasLastTickablePoses) {
            return;
        }
        synchronized (STATE_LOCK) {
            LAST_TICKABLE_POSES.clear();
            if (!TICKABLE_POSES.isEmpty()) {
                LAST_TICKABLE_POSES.addAll(TICKABLE_POSES);
            }
            hasLastTickablePoses = !LAST_TICKABLE_POSES.isEmpty();
            QUEUED_POSES.clear();
            RESOLVED_POSES.clear();
            TICKABLE_POSES.clear();
            SHADOW_SECTIONS.clear();
            preparedHasTransWater = false;
            preparedHasTransNonWater = false;
            hasActivePoses = false;
            hasPreparedDraws = false;
            preparedThisFrame = false;
        }
        POSES_SCRATCH.clear();
        SOLID_DRAWS_SCRATCH.clear();
        CUTOUT_DRAWS_SCRATCH.clear();
        TRANS_DRAWS_SCRATCH.clear();
        TRANSLUCENT_CLASSIC_RUNS.clear();
        DIRECT_SOLID.clear();
        DIRECT_CUTOUT.clear();
        DIRECT_TRANSLUCENT_CLASSIC.clear();
        DIRECT_TRANSLUCENT_OIT.clear();
        activeInstBuf = null;
        activeIndBuf = null;
        activeTidxBuf = null;
        drainPendingClose();
    }

    static boolean getLastPosePivot(int slot, int sceneId, double[] outPivot3) {
        if (outPivot3 == null || outPivot3.length < 3 || sceneId == 0) {
            return false;
        }
        synchronized (STATE_LOCK) {
            double[] p = LAST_POSE_PIVOTS.get(Mc264BlockScene.sceneKey(slot, sceneId));
            if (p == null) {
                return false;
            }
            outPivot3[0] = p[0];
            outPivot3[1] = p[1];
            outPivot3[2] = p[2];
            return true;
        }
    }

    /** Drops all posed scene state, pending builds, and GPU buffers (disconnect, pack swap, close, uninstall). */
    static void reset() {
        EPOCH.incrementAndGet();
        synchronized (STATE_LOCK) {
            QUEUED_POSES.clear();
            RESOLVED_POSES.clear();
            TICKABLE_POSES.clear();
            LAST_TICKABLE_POSES.clear();
            hasLastTickablePoses = false;
            SHADOW_SECTIONS.clear();
            LAST_POSE_PIVOTS.clear();
            preparedHasTransWater = false;
            preparedHasTransNonWater = false;
            SCENE_STATES.clear();
            EASED_LIGHT.clear();
            RETIRED_RANGES.clear();
            hasRetiredRanges = false;
            pendingRetiredTexels = 0;
            clearStateMetaCache();
            lastMetaModelSet = null;
            lastMetaFluidSet = null;
            metaProviderForTest = null;
            hasLastCam = false;
            hasActivePoses = false;
            hasPreparedDraws = false;
            preparedThisFrame = false;
            warnedCompileFail = false;
            warnedArenaFull = false;
            warnedBakeFail = false;
            warnedBeRenderFail = false;
            pipelineCompileFailed = false;
            lastFrameNanos = 0L;
        }
        COMPLETED_BUILDS.clear();
        COMPLETED_BUILDS_COUNT.set(0);
        POSES_SCRATCH.clear();
        SOLID_DRAWS_SCRATCH.clear();
        CUTOUT_DRAWS_SCRATCH.clear();
        TRANS_DRAWS_SCRATCH.clear();
        PIPELINE_CACHE.clear();
        TRANSLUCENT_CLASSIC_RUNS.clear();
        DIRECT_SOLID.clear();
        DIRECT_CUTOUT.clear();
        DIRECT_TRANSLUCENT_CLASSIC.clear();
        DIRECT_TRANSLUCENT_OIT.clear();
        activeInstBuf = null;
        activeIndBuf = null;
        activeTidxBuf = null;
        if (arenaBuffer != null) {
            PENDING_CLOSE.add(arenaBuffer);
            arenaBuffer = null;
        }
        ARENA_ALLOC.reset();
        for (int i = 0; i < RING_FRAMES; i++) {
            if (INST_RING[i] != null) { PENDING_CLOSE.add(INST_RING[i]); INST_RING[i] = null; }
            if (IND_RING[i] != null) { PENDING_CLOSE.add(IND_RING[i]); IND_RING[i] = null; }
            if (TIDX_RING[i] != null) { PENDING_CLOSE.add(TIDX_RING[i]); TIDX_RING[i] = null; }
        }
        for (RetiredBuffer rb : RETIRED_BUFFERS) {
            PENDING_CLOSE.add(rb.buffer());
        }
        RETIRED_BUFFERS.clear();
        Mc264BlockScene.clearSceneLevelCacheIfPopulated();
        drainPendingClose();
    }

    /** Releases all GPU buffers, native builder packs, and shuts down the background bake pool. */
    static void close() {
        reset();
        ThreadPoolExecutor ex;
        synchronized (Mc264PosedBlockScene.class) {
            ex = executor;
            executor = null;
        }
        if (ex != null) {
            ex.shutdownNow();
        }
        PACK_POOL.clear();
        for (SectionBufferBuilderPack p : ALL_PACKS) {
            try {
                p.close();
            } catch (RuntimeException ignored) {
                // Best-effort shutdown cleanup.
            }
        }
        ALL_PACKS.clear();
    }

    private static void drainPendingClose() {
        GpuBuffer b;
        while ((b = PENDING_CLOSE.poll()) != null) {
            if (!b.isClosed()) b.close();
        }
    }

    private static void reapRetired() {
        if (!RETIRED_BUFFERS.isEmpty()) {
            Iterator<RetiredBuffer> it = RETIRED_BUFFERS.iterator();
            while (it.hasNext()) {
                RetiredBuffer rb = it.next();
                if (frameCounter >= rb.retireFrame()) {
                    if (!rb.buffer().isClosed()) rb.buffer().close();
                    it.remove();
                }
            }
        }
        if (hasRetiredRanges) {
            synchronized (STATE_LOCK) {
                int freedTexels = 0;
                Iterator<RetiredRange> it = RETIRED_RANGES.iterator();
                while (it.hasNext()) {
                    RetiredRange rr = it.next();
                    if (frameCounter >= rr.retireFrame()) {
                        ARENA_ALLOC.free(rr.offsetTexels(), rr.lengthTexels());
                        freedTexels += rr.lengthTexels();
                        pendingRetiredTexels = Math.max(0, pendingRetiredTexels - rr.lengthTexels());
                        it.remove();
                    }
                }
                if (freedTexels > 0) warnedArenaFull = false;
                hasRetiredRanges = !RETIRED_RANGES.isEmpty();
            }
        }
    }

    private static GpuBuffer ensureRingBuffer(
        GpuDevice device, GpuBuffer[] ring, int slot, int neededBytes, int usage, String labelPrefix
    ) {
        GpuBuffer cur = ring[slot];
        if (cur != null && !cur.isClosed() && cur.size() >= neededBytes) return cur;
        if (cur != null) RETIRED_BUFFERS.add(new RetiredBuffer(cur, frameCounter + RETIRE_DELAY_FRAMES));
        long cap = Math.max(4096L, Integer.highestOneBit(Math.max(1, neededBytes - 1)) * 2L);
        if (cap < neededBytes) cap = neededBytes;
        GpuBuffer fresh = device.createBuffer(() -> labelPrefix + slot, usage, cap);
        ring[slot] = fresh;
        return fresh;
    }

    private static void ensureInstScratch(int bytes) {
        if (instScratch != null && instScratch.capacity() >= bytes) return;
        int cap = Math.max(bytes, instScratch == null ? 65_536 : instScratch.capacity() * 2);
        ByteBuffer next = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN);
        if (instScratch != null) {
            instScratch.position(0).limit(instScratch.capacity());
            next.put(instScratch);
            next.clear();
        }
        instScratch = next;
    }

    private static void ensureIndScratch(int bytes) {
        if (indScratch != null && indScratch.capacity() >= bytes) return;
        int cap = Math.max(bytes, indScratch == null ? 16_384 : indScratch.capacity() * 2);
        indScratch = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void ensureTidxScratch(int bytes) {
        if (tidxScratch != null && tidxScratch.capacity() >= bytes) return;
        int cap = Math.max(bytes, tidxScratch == null ? 65_536 : tidxScratch.capacity() * 2);
        tidxScratch = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void ensureUploadScratch(int bytes) {
        if (uploadScratch != null && uploadScratch.capacity() >= bytes) return;
        int cap = Math.max(bytes, uploadScratch == null ? 65_536 : uploadScratch.capacity() * 2);
        uploadScratch = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int layerIndex(ChunkSectionLayer layer) {
        if (layer == ChunkSectionLayer.CUTOUT) return LAYER_CUTOUT;
        if (layer == ChunkSectionLayer.TRANSLUCENT) return LAYER_TRANSLUCENT;
        return LAYER_SOLID;
    }

    private static void warnDiag(String code, String msg) {
        HostCoreRuntime rt = HostCoreAgent.Boot.activeRuntime();
        if (rt != null) {
            rt.diagnostics().warn(code, msg);
        }
    }

    // ---- Pure math helpers (unit-tested without MC bootstrap) ----

    /** Rounds a block coordinate down to a multiple of 16. */
    static int floorTo16(int v) {
        return v & ~15;
    }

    /**
     * Computes a row-major camera-relative {@code 3x4} matrix (12 floats) mapping section-local
     * {@code localPos} to {@code (worldPos - camPos) + scale * R(q) * (secOrigin + localPos - pivot)}
     * in double precision so large world coordinates do not jitter.
     */
    static void computePoseMatrix(
        double worldX, double worldY, double worldZ,
        double camX, double camY, double camZ,
        double pivotX, double pivotY, double pivotZ,
        double qx, double qy, double qz, double qw,
        double scale,
        int secOriginX, int secOriginY, int secOriginZ,
        float[] out12
    ) {
        double a00 = (1.0 - 2.0 * (qy * qy + qz * qz)) * scale;
        double a01 = (2.0 * (qx * qy - qz * qw)) * scale;
        double a02 = (2.0 * (qx * qz + qy * qw)) * scale;
        double a10 = (2.0 * (qx * qy + qz * qw)) * scale;
        double a11 = (1.0 - 2.0 * (qx * qx + qz * qz)) * scale;
        double a12 = (2.0 * (qy * qz - qx * qw)) * scale;
        double a20 = (2.0 * (qx * qz - qy * qw)) * scale;
        double a21 = (2.0 * (qy * qz + qx * qw)) * scale;
        double a22 = (1.0 - 2.0 * (qx * qx + qy * qy)) * scale;
        double dx = secOriginX - pivotX;
        double dy = secOriginY - pivotY;
        double dz = secOriginZ - pivotZ;
        out12[0] = (float) a00;
        out12[1] = (float) a01;
        out12[2] = (float) a02;
        out12[3] = (float) ((worldX - camX) + a00 * dx + a01 * dy + a02 * dz);
        out12[4] = (float) a10;
        out12[5] = (float) a11;
        out12[6] = (float) a12;
        out12[7] = (float) ((worldY - camY) + a10 * dx + a11 * dy + a12 * dz);
        out12[8] = (float) a20;
        out12[9] = (float) a21;
        out12[10] = (float) a22;
        out12[11] = (float) ((worldZ - camZ) + a20 * dx + a21 * dy + a22 * dz);
    }

    /**
     * Rotates offset {@code pos3} and pre-multiplies quaternion {@code quat4} ({@code x,y,z,w}) by
     * a Minecraft body yaw in degrees (clockwise around {@code +Y}, i.e. {@code -yawDeg} right-handed).
     */
    static void applyAnchorYaw(double[] pos3, double[] quat4, float yawDeg) {
        double rad = Math.toRadians(-yawDeg);
        double cos = Math.cos(rad);
        double sin = Math.sin(rad);
        double px = pos3[0];
        double pz = pos3[2];
        pos3[0] = px * cos + pz * sin;
        pos3[2] = -px * sin + pz * cos;

        double half = rad * 0.5;
        double yq = Math.sin(half);
        double wq = Math.cos(half);
        double qx = quat4[0];
        double qy = quat4[1];
        double qz = quat4[2];
        double qw = quat4[3];
        // (0, yq, 0, wq) * (qx, qy, qz, qw)
        quat4[0] = wq * qx + yq * qz;
        quat4[1] = wq * qy + yq * qw;
        quat4[2] = wq * qz - yq * qx;
        quat4[3] = wq * qw - yq * qy;
    }

    /** Packs six {@code 0..16} section-local light-box bounds into 30 bits (5 bits each). */
    static int packLightBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return (minX & 31)
            | ((minY & 31) << 5)
            | ((minZ & 31) << 10)
            | ((maxX & 31) << 15)
            | ((maxY & 31) << 20)
            | ((maxZ & 31) << 25);
    }

    /** Packs eased {@code 0..15} block and sky light into 16 bits ({@code 0..240} each, matching terrain {@code UV2}). */
    static int packLightCorner(float blockLight, float skyLight) {
        int b = Math.clamp(Math.round(blockLight * 16.0f), 0, 240);
        int s = Math.clamp(Math.round(skyLight * 16.0f), 0, 240);
        return b | (s << 8);
    }

    static float easeLight(float prev, float target, float alpha) {
        float a = Math.clamp(alpha, 0.0f, 1.0f);
        return prev + (target - prev) * a;
    }

    private static final int QUAD_SORT_INSERTION_CUTOFF = 32;

    /**
     * Returns a fresh {@code int[faceCount]} of quad indices {@code 0..faceCount-1} sorted
     * back-to-front relative to {@code (camLx, camLy, camLz)} (descending {@link Float#compare},
     * stable on ties). Render-thread only.
     */
    static int[] sortQuadsBackToFront(float[] centroids, int faceCount, float camLx, float camLy, float camLz) {
        if (faceCount <= 0) return new int[0];
        return Arrays.copyOf(sortQuadsBackToFrontScratch(centroids, faceCount, camLx, camLy, camLz), faceCount);
    }

    /**
     * Sorts quad indices {@code 0..faceCount-1} back-to-front using reusable primitive scratch
     * storage (zero allocations after warmup). Only elements {@code 0..faceCount-1} of the returned
     * array are valid, and only until the next call. Render-thread only.
     */
    static int[] sortQuadsBackToFrontScratch(float[] centroids, int faceCount, float camLx, float camLy, float camLz) {
        if (faceCount <= 0) return sortOrderScratch;
        if (sortDistScratch.length < faceCount) {
            int cap = Math.max(faceCount, Math.max(64, sortDistScratch.length * 2));
            sortDistScratch = new float[cap];
            sortOrderScratch = new int[cap];
            sortTmpScratch = new int[cap];
        }
        float[] dist = sortDistScratch;
        int[] src = sortOrderScratch;
        int[] dst = sortTmpScratch;
        for (int i = 0; i < faceCount; i++) {
            float dx = centroids[i * 3] - camLx;
            float dy = centroids[i * 3 + 1] - camLy;
            float dz = centroids[i * 3 + 2] - camLz;
            dist[i] = dx * dx + dy * dy + dz * dz;
            src[i] = i;
        }
        for (int lo = 0; lo < faceCount; lo += QUAD_SORT_INSERTION_CUTOFF) {
            int hi = Math.min(lo + QUAD_SORT_INSERTION_CUTOFF, faceCount);
            for (int i = lo + 1; i < hi; i++) {
                int idx = src[i];
                float d = dist[idx];
                int j = i - 1;
                while (j >= lo && Float.compare(dist[src[j]], d) < 0) {
                    src[j + 1] = src[j];
                    j--;
                }
                src[j + 1] = idx;
            }
        }
        for (int width = QUAD_SORT_INSERTION_CUTOFF; width < faceCount; width <<= 1) {
            for (int lo = 0; lo < faceCount; lo += width << 1) {
                int mid = Math.min(lo + width, faceCount);
                int hi = Math.min(mid + width, faceCount);
                if (mid >= hi || Float.compare(dist[src[mid - 1]], dist[src[mid]]) >= 0) {
                    System.arraycopy(src, lo, dst, lo, hi - lo);
                    continue;
                }
                int i = lo;
                int j = mid;
                int k = lo;
                while (i < mid && j < hi) {
                    if (Float.compare(dist[src[i]], dist[src[j]]) >= 0) {
                        dst[k++] = src[i++];
                    } else {
                        dst[k++] = src[j++];
                    }
                }
                if (i < mid) {
                    System.arraycopy(src, i, dst, k, mid - i);
                } else if (j < hi) {
                    System.arraycopy(src, j, dst, k, hi - j);
                }
            }
            int[] swap = src;
            src = dst;
            dst = swap;
        }
        return src;
    }
}