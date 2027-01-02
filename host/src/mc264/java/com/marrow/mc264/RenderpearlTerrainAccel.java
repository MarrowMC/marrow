package com.marrow.mc264;

import com.google.common.collect.ImmutableMap;
import com.marrow.bridge.MarrowPalettedContainerAccess;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.Mc264TerrainHooks.MeshDataCompactAccess;
import com.marrow.hostcore.Mc264TerrainHooks.MetaHolder;
import com.marrow.hostcore.Mc264TerrainHooks.RegionAccess;
import com.marrow.hostcore.Mc264TerrainHooks.SectionCopyAccess;
import com.marrow.hostcore.Mc264TerrainHooks.UberTagHolder;
import com.marrow.hostcore.Mc264TerrainHooks.WeightedVariantsAccess;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.blaze3d.vertex.StagingBuffer;
import com.mojang.blaze3d.vertex.TlsfAllocator;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.CrashReportUtil;
import net.minecraft.ReportedException;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.Util;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.util.random.Weighted;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.level.BlockAndLightGetter;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.BlockLightSectionStorage;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.LavaFluid;
import net.minecraft.world.level.material.WaterFluid;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

/**
 * Backend-agnostic Renderpearl terrain pipeline accelerator for Minecraft {@code 26.4.1}.
 *
 * <p>Works identically on Vulkan, Metal 3, Lavapipe, and OpenGL without importing any
 * backend-specific APIs. All optimizations are 100% visually identical to vanilla {@code 26.4.1}
 * and are gated on {@link #terrainRebuildEnabled} (hook bit 40) and {@link #terrainDrawEnabled}
 * (hook bit 41), both {@code false} by default on bare Marrow unless {@code -Dmarrow.accel.force=true}
 * is supplied.
 */
public final class RenderpearlTerrainAccel {
    /** Logical face-direction bucket indices. */
    public static final int BUCKET_NEG_X = 0;
    /** Logical bucket index for {@code +X} facing coplanar quads. */
    public static final int BUCKET_POS_X = 1;
    /** Logical bucket index for {@code -Y} facing coplanar quads. */
    public static final int BUCKET_NEG_Y = 2;
    /** Logical bucket index for {@code +Y} facing coplanar quads. */
    public static final int BUCKET_POS_Y = 3;
    /** Logical bucket index for {@code -Z} facing coplanar quads. */
    public static final int BUCKET_NEG_Z = 4;
    /** Logical bucket index for {@code +Z} facing coplanar quads. */
    public static final int BUCKET_POS_Z = 5;
    /** Logical bucket index for non-axis-aligned or degenerate quads (always visible). */
    public static final int BUCKET_UNASSIGNED = 6;
    /** Total number of face-direction buckets. */
    public static final int BUCKET_COUNT = 7;
    private static final int SLABS_PER_BUCKET = 16;
    private static final int SUB_BUCKET_UNASSIGNED = 6 * SLABS_PER_BUCKET;
    private static final int SUB_BUCKET_COUNT = SUB_BUCKET_UNASSIGNED + 1;

    /**
     * Physical emission order in the section vertex buffer. Placing the three negative faces,
     * unassigned, and three positive faces in this order lets 4 of the 8 camera octants merge
     * into a single {@code IndexedDraw} command (average 2.0 runs instead of 3.0).
     */
    static final int[] EMIT_ORDER = {
        BUCKET_NEG_X, BUCKET_NEG_Y, BUCKET_NEG_Z,
        BUCKET_UNASSIGNED,
        BUCKET_POS_X, BUCKET_POS_Y, BUCKET_POS_Z
    };

    /** Standalone smoke-test override ({@code -Dmarrow.accel.force=true}). */
    public static final boolean FORCE_ENABLED = Boolean.getBoolean("marrow.accel.force");
    /** Print summary stats on shutdown ({@code -Dmarrow.accel.stats=true}). */
    public static final boolean STATS_ENABLED = Boolean.getBoolean("marrow.accel.stats");

    /** Gate for terrain rebuild/compile/upload optimizations ({@link HostAbi#HOOK_TERRAIN_REBUILD}, bit 40). */
    public static volatile boolean terrainRebuildEnabled = FORCE_ENABLED;
    /** Gate for terrain draw-list/culling/shader optimizations ({@link HostAbi#HOOK_TERRAIN_DRAW}, bit 41). */
    public static volatile boolean terrainDrawEnabled = FORCE_ENABLED;

    private static final Set<String> DISABLED = parseDisabled(System.getProperty("marrow.accel.disable", ""));

    /** Ablation flag: {@code terrain_cache}. */
    public static final boolean DISABLE_TERRAIN_CACHE = DISABLED.contains("terrain_cache");
    /** Ablation flag: {@code fade_fast}. */
    public static final boolean DISABLE_FADE_FAST = DISABLED.contains("fade_fast");
    /** Ablation flag: {@code face_buckets}. */
    public static final boolean DISABLE_FACE_BUCKETS = DISABLED.contains("face_buckets");
    /** Ablation flag: {@code frustum_tight}. */
    public static final boolean DISABLE_FRUSTUM_TIGHT = DISABLED.contains("frustum_tight");
    /** Ablation flag: {@code fog_cull}. */
    public static final boolean DISABLE_FOG_CULL = DISABLED.contains("fog_cull");
    /** Ablation flag: {@code ftb_sort}. */
    public static final boolean DISABLE_FTB_SORT = DISABLED.contains("ftb_sort");
    /** Ablation flag: {@code compact_quad}. */
    public static final boolean DISABLE_COMPACT_QUAD = DISABLED.contains("compact_quad");
    /** Ablation flag: {@code terrain_shader}. */
    public static final boolean DISABLE_TERRAIN_SHADER = DISABLED.contains("terrain_shader");
    private static final boolean DISABLE_COMPACT_FACE16 = DISABLE_COMPACT_QUAD || DISABLE_TERRAIN_SHADER
        || DISABLED.contains("compact_face16") || DISABLED.contains("all");
    static final int COMPACT_FACE16_DIST = Integer.getInteger("marrow.accel.compact_face16_dist", 33);
    private static final boolean DISABLE_LAZY_SECTION_BB = DISABLED.contains("lazy_section_bb") || DISABLED.contains("all");
    /** Ablation flag: {@code fast_compile}. */
    public static final boolean DISABLE_FAST_COMPILE = DISABLED.contains("fast_compile");
    /** Ablation flag: {@code section_loop} (also disabled by {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_SECTION_LOOP =
        DISABLE_FAST_COMPILE || DISABLED.contains("section_loop") || DISABLED.contains("all");
    /** Ablation flag: {@code region_cache} (also disabled by {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_REGION_CACHE =
        DISABLE_FAST_COMPILE || DISABLED.contains("region_cache") || DISABLED.contains("all");
    /** Ablation flag: {@code model_cull_skip} (also disabled by {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_MODEL_CULL_SKIP =
        DISABLE_FAST_COMPILE || DISABLED.contains("model_cull_skip") || DISABLED.contains("all");
    /** Ablation flag: {@code fluid_fast} (also disabled by {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_FLUID_FAST =
        DISABLE_FAST_COMPILE || DISABLED.contains("fluid_fast") || DISABLED.contains("all");
    /** Ablation flag: {@code fluid_quad_cache} (also disabled by {@code fluid_fast} / {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_FLUID_QUAD_CACHE =
        DISABLE_FLUID_FAST || DISABLED.contains("fluid_quad_cache");
    /** Ablation flag: {@code fast_ao} (also disabled by {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_FAST_AO =
        DISABLE_FAST_COMPILE || DISABLED.contains("fast_ao") || DISABLED.contains("all");
    /** Ablation flag: {@code fused_ao_cache} (also disabled by {@code fast_ao} / {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_FUSED_AO_CACHE =
        DISABLE_FAST_AO || DISABLED.contains("fused_ao_cache");
    /** Ablation flag: {@code light_layer_cache} (also disabled by {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_LIGHT_LAYER_CACHE =
        DISABLE_FAST_COMPILE || DISABLED.contains("light_layer_cache") || DISABLED.contains("all");
    /** Ablation flag: {@code fast_visgraph} (also disabled by {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_FAST_VISGRAPH =
        DISABLE_FAST_COMPILE || DISABLED.contains("fast_visgraph") || DISABLED.contains("all");
    /** Ablation flag: {@code fast_model_cull} (also disabled by {@code fast_compile} / {@code all}). */
    public static final boolean DISABLE_FAST_MODEL_CULL =
        DISABLE_FAST_COMPILE || DISABLED.contains("fast_model_cull") || DISABLED.contains("all");
    /** Ablation flag: {@code dirty_scan}. */
    public static final boolean DISABLE_DIRTY_SCAN = DISABLED.contains("dirty_scan");
    /** Ablation flag: {@code heap_size}. */
    public static final boolean DISABLE_HEAP_SIZE = DISABLED.contains("heap_size");
    /** Ablation flag: {@code resort_skip}. */
    public static final boolean DISABLE_RESORT_SKIP = DISABLED.contains("resort_skip");
    /** Ablation flag: {@code sw_occ}. */
    public static final boolean DISABLE_SW_OCC = DISABLED.contains("sw_occ") || DISABLED.contains("all");
    /** Ablation flag: {@code terrain_mvp}. */
    public static final boolean DISABLE_TERRAIN_MVP = DISABLED.contains("terrain_mvp") || DISABLED.contains("all");
    /** Ablation flag: {@code bucket_slabs}. */
    public static final boolean DISABLE_BUCKET_SLABS = DISABLED.contains("bucket_slabs") || DISABLED.contains("all");
    private static final boolean DISABLE_DISTANT_SLABS = DISABLE_BUCKET_SLABS || DISABLED.contains("distant_slabs");
    private static final int DISTANT_SLABS_DIST = 16;
    /** Ablation flag: {@code frustum_pad}. */
    public static final boolean DISABLE_FRUSTUM_PAD = DISABLED.contains("frustum_pad") || DISABLED.contains("all");
    /** Ablation flag: {@code sw_occ_gate}. */
    public static final boolean DISABLE_SW_OCC_GATE = DISABLED.contains("sw_occ_gate") || DISABLED.contains("all");
    /** Ablation flag: {@code mapped_staging}. */
    public static final boolean DISABLE_MAPPED_STAGING = DISABLED.contains("mapped_staging") || DISABLED.contains("all");
    /** Ablation flag: {@code fast_translucent_sort}. */
    public static final boolean DISABLE_FAST_TRANSLUCENT_SORT =
        DISABLED.contains("fast_translucent_sort") || DISABLED.contains("all");

    /** Monotonic epoch bumped whenever {@code LevelRenderer.visibleSections} is modified. */
    public static volatile long visibleSectionsEpoch = 1L;
    /** Monotonic epoch bumped whenever any section mesh or GPU buffer allocation changes. */
    public static volatile long meshUploadEpoch = 1L;
    /** Monotonic epoch bumped whenever any {@code SectionUpdateTracker} entry becomes dirty. */
    public static volatile long dirtyMutationEpoch = 1L;
    /** Monotonic epoch bumped whenever an existing opaque section occluder may shrink or vanish. */
    public static volatile long occInvalidateEpoch = 1L;

    private static final VarHandle VH_VIS_EPOCH;
    private static final VarHandle VH_MESH_EPOCH;
    private static final VarHandle VH_DIRTY_EPOCH;
    private static final VarHandle VH_OCC_INV_EPOCH;

    /** Latest snapshot of animated {@link SpriteContents} referenced by visible terrain sections. */
    public static volatile Object[] visibleAnimatedSprites = new Object[0];
    /** Monotonic epoch bumped whenever {@link #visibleAnimatedSprites} changes. */
    public static volatile long visibleAnimatedSpritesEpoch;
    private static volatile Set<SpriteContents> visibleAnimatedSpriteSet = Set.of();

    /**
     * Optional batch section-cull hook for native {@link HostAbi#HOOK_TERRAIN_DRAW} integration.
     * Implementations write {@code 0} into {@code outKeep[i]} to cull section {@code i} (already
     * pre-filled with {@code 1}) and return {@code true} when {@code outKeep} was populated.
     */
    @FunctionalInterface
    public interface SectionCullHook {
        /**
         * Evaluates visibility for {@code count} candidate sections.
         *
         * @param count number of candidate sections
         * @param originsXyz flat {@code [x0, y0, z0, x1, y1, z1, ...]} block-space origins
         * @param frustumPlanes24 6 normalized camera-relative planes {@code [a, b, c, d] * 6}
         * @param camX camera world X
         * @param camY camera world Y
         * @param camZ camera world Z
         * @param outKeep output mask ({@code 1} = keep, {@code 0} = cull)
         * @return {@code true} if {@code outKeep} should be applied
         */
        boolean cull(
            int count,
            int[] originsXyz,
            float[] frustumPlanes24,
            double camX,
            double camY,
            double camZ,
            byte[] outKeep
        );
    }

    /** Optional native batch section-cull callback; {@code null} when unused. */
    public static volatile SectionCullHook sectionCullHook;

    // Layer ordinals verified against ChunkSectionLayer: SOLID=0, CUTOUT=1, TRANSLUCENT=2.
    private static final int LAYER_SOLID = 0;
    private static final int LAYER_CUTOUT = 1;
    private static final int LAYER_TRANSLUCENT = 2;
    private static final int LAYER_COUNT = 3;
    private static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();

    private static final int FACE_BYTES = 32;
    private static final int COMPACT_FACE_BYTES = 16;
    private static final int COMPACT_BAKED_CORNER_BYTES = 16;
    private static final int COMPACT_BAKED_QUAD_BYTES = 64;
    private static final int SECTION_INFO_BYTES = 24;
    private static final int INDIRECT_CMD_BYTES = 20;
    private static final int INDIRECT_CMD_INTS = 5;

    // 21-bit biased fixed-point in [-16, 16) with scale 2^16 = 65536 (exact for all 1/2^k, k <= 16).
    private static final float COMPACT_POS_SCALE = 65536.0f;
    private static final float COMPACT_POS_INV_SCALE = 1.0f / 65536.0f;
    private static final int COMPACT_POS_BIAS = 1_048_576;
    private static final int COMPACT_POS_MAX = 2_097_151;
    private static final long COMPACT_POS_MASK = 0x1FFFFFL;

    private static final float COPLANAR_EPS = 1.0e-5f;
    private static final float AREA_EPS = 1.0e-8f;
    private static final float BASE_BUCKET_EPS = 0.05f;
    private static final float BOUNDS_PAD = 0.05f;
    private static final float FRUSTUM_MARGIN = 0.05f;
    // ~0.85 deg per-side clip-space guard band applied only while actively rotating (0 on static).
    private static final float FRUSTUM_PAD_SCALE = 0.97f;
    private static final int STATIC_UNPAD_FRAMES = 4;
    private static final int OCC_STATIC_STALE_REFRESH = 32;
    private static final long MIN_FRAME_EMA_NS = 50_000L;
    private static final long MAX_FRAME_EMA_NS = 100_000_000L;
    private static final long DEFAULT_SW_OCC_EST_NS = 500_000L;
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    private static final float INV_15 = 1.0f / 15.0f;

    // Right-sized heap limits (UberGpuBuffer auto-allocates additional heaps if exceeded).
    private static final long LOW_MEM_THRESHOLD_BYTES = 2L << 30;
    static final int HEAP_TIER_OFF = 0;
    static final int HEAP_TIER_LOW_MEM = 1;
    static final int HEAP_TIER_COMPACT = 2; // RD <= 12
    static final int HEAP_TIER_LARGE = 3;   // 13 <= RD <= 32
    static final int HEAP_TIER_XLARGE = 4;  // RD > 32
    private static final int COMPACT_VERTEX_SOLID_BYTES = 16 * 1024 * 1024;
    private static final int COMPACT_VERTEX_OTHER_BYTES = 8 * 1024 * 1024;
    private static final int COMPACT_INDEX_HEAP_BYTES = 4 * 1024 * 1024;
    private static final int COMPACT_STAGING_LOW_MEM_BYTES = 8 * 1024 * 1024;
    private static final int COMPACT_STAGING_BYTES = 16 * 1024 * 1024;
    private static final int LARGE_VERTEX_SOLID_BYTES = 32 * 1024 * 1024;
    private static final int LARGE_VERTEX_OTHER_BYTES = 16 * 1024 * 1024;
    private static final int LARGE_INDEX_HEAP_BYTES = 8 * 1024 * 1024;
    private static final int LARGE_STAGING_BYTES = 16 * 1024 * 1024;
    private static final int XLARGE_VERTEX_SOLID_BYTES = 64 * 1024 * 1024;
    private static final int XLARGE_VERTEX_OTHER_BYTES = 32 * 1024 * 1024;
    private static final int XLARGE_INDEX_HEAP_BYTES = 16 * 1024 * 1024;
    private static final int XLARGE_STAGING_BYTES = 32 * 1024 * 1024;
    private static final int MAX_MAPPED_STAGING_SLOT_BYTES = 16 * 1024 * 1024;

    // Render-thread-only draw-list state.
    private static final DrawState DRAW = new DrawState();

    // Render-thread-only dirty-section scan state.
    private static SectionUpdateTracker lastDirtyTracker;
    private static long lastDirtyEpoch = -1L;
    private static long lastDirtyVisEpoch = -1L;
    private static ObjectArrayList<SectionRenderDispatcher.RenderSection> lastDirtyVisRef;
    private static int lastDirtyVisSize = -1;
    static long statDirtyVisIndexBuilds;
    private static SectionRenderDispatcher.RenderSection[] deferredDirty =
        new SectionRenderDispatcher.RenderSection[64];
    private static int deferredDirtyCount;
    /** Maximum distinct dirty section nodes queued between extractions before falling back to a full scan. */
    static final int MAX_PENDING_DIRTY_NODES = 512;
    private static final int PENDING_DIRTY_HASH_CAP = MAX_PENDING_DIRTY_NODES << 1;
    private static final int PENDING_DIRTY_HASH_MASK = PENDING_DIRTY_HASH_CAP - 1;
    private static final int MAX_DIRTY_VIS_INDEX = 131_072;
    private static final Object DIRTY_QUEUE_LOCK = new Object();
    private static final long[] pendingDirtyNodes = new long[MAX_PENDING_DIRTY_NODES];
    private static final long[] pendingDirtyHashKeys = new long[PENDING_DIRTY_HASH_CAP];
    private static final int[] pendingDirtyHashStamps = new int[PENDING_DIRTY_HASH_CAP];
    private static int pendingDirtyHashStamp = 1;
    private static int pendingDirtyCount;
    private static volatile boolean pendingDirtyOverflow = true;
    private static final long[] dirtyDrainScratch = new long[MAX_PENDING_DIRTY_NODES];
    private static final long[] dirtyEpochScratch = new long[1];
    private static final int[] dirtyVisIdxScratch = new int[MAX_PENDING_DIRTY_NODES];
    private static final Long2IntOpenHashMap dirtyVisIndex = new Long2IntOpenHashMap(256);
    private static long dirtyVisIndexEpoch = -1L;
    private static ObjectArrayList<SectionRenderDispatcher.RenderSection> dirtyVisIndexRef;
    private static int dirtyVisIndexSize = -1;

    // Render-thread-only, single-pass direct-mapped cache for SectionUpdateTracker.hasAllNeighbors.
    // In 26.4.1, hasAllNeighbors depends only on the (x, z) column (SectionPos.getZeroNode(node) ==
    // node & ~0xFFFFFL). Each 64-bit slot packs [col(44) | ready(1) | stamp(19)] in a single 16 KiB
    // array; stamp 0 is reserved for empty, so results never leak across passes or frames.
    static final long SECTION_COL_MASK = ~0xFFFFFL;
    static final int NEIGHBOR_READY_SLOTS = 2048;
    private static final int NEIGHBOR_READY_SLOT_MASK = NEIGHBOR_READY_SLOTS - 1;
    static final long NEIGHBOR_READY_BIT = 1L << 19;
    static final int NEIGHBOR_READY_MAX_STAMP = (1 << 19) - 1;
    private static final long[] neighborReadyTable = new long[NEIGHBOR_READY_SLOTS];
    static int neighborReadyStamp;

    // Single-pass 4x4-chunk (64x64-block) macro-column frustum classification cache.
    // Each 64-bit slot packs [key(44) | stamp(18) | state(2)] in a 32 KiB L1-friendly array.
    static final int MACRO_COL_SLOTS = 4096;
    private static final int MACRO_COL_SLOT_MASK = MACRO_COL_SLOTS - 1;
    static final int MACRO_COL_MAX_STAMP = (1 << 18) - 1;
    static final int MACRO_COL_OUTSIDE = 1;
    static final int MACRO_COL_INSIDE = 2;
    static final int MACRO_COL_PARTIAL = 3;
    private static final int MACRO_COL_MIN_VIS = 256;
    private static final int MACRO_COL_COORD_LIMIT = 130_000_000;
    private static final float MACRO_COL_SEC_PAD = 1.5f;
    private static final float MACRO_COL_BOX_PAD = 2.0f;

    static {
        dirtyVisIndex.defaultReturnValue(-1);
    }

    // Render-thread-only translucent resort skip state.
    private static int lastResortBx = Integer.MIN_VALUE;
    private static int lastResortBy = Integer.MIN_VALUE;
    private static int lastResortBz = Integer.MIN_VALUE;
    private static long lastResortVisEpoch = -1L;
    private static long lastResortMeshEpoch = -1L;
    private static int resortVisitedSinceChange;

    // Strictly-opaque 16x16x16 compiled section keys (SectionPos.asLong) for empty-mesh occluders.
    private static final Object ALL_OPAQUE_LOCK = new Object();
    private static final LongOpenHashSet ALL_OPAQUE_SECTIONS = new LongOpenHashSet();
    private static volatile boolean hasAnyAllOpaqueSection;
    private static final Predicate<BlockState> NOT_STRICTLY_OPAQUE =
        s -> !(s.canOcclude() && s.isSolidRender() && s.getRenderShape() == RenderShape.MODEL);

    // Thread-local compile scratch for SectionCompiler & SectionBufferBuilder.
    private static final ThreadLocal<CompileContext> TL_COMPILE = ThreadLocal.withInitial(CompileContext::new);

    // Statistics (render-thread counters + atomic compile counters).
    private static long statPrepareCalls;
    private static long statCacheHits;
    private static long statCacheUboOnlyHits;
    private static long statRebuilds;
    private static long statFadeRebuilds;
    private static long statFadeUpdates;
    private static long statRebuildNanos;
    private static long statRebuildCpuNanos;
    private static long statRebuildUploadNanos;
    private static long statSectionsVisited;
    private static long statSectionsNonEmpty;
    private static long statSectionsFrustumCulled;
    private static long statSectionsFogCulled;
    private static long statSectionsOccCulled;
    private static long statSectionsHookCulled;
    private static long statSectionsDrawn;
    private static long statQuadsTotal;
    private static long statQuadsDrawn;
    private static long statQuadsBucketCulled;
    private static long statQuadsOccCulled;
    private static long statQuadsUnassigned;
    private static long statQuadsUnbucketed;
    private static long statIndirectCmds;
    private static long statDrawGroups;
    private static long statLastVisSections;
    private static long statLastFrustumCulled;
    private static long statLastFogCulled;
    private static long statLastOccCulled;
    private static long statLastOccQuads;
    private static long statLastOccBoxes;
    private static long statOccRuns;
    private static long statOccReuses;
    private static long statOccSkips;
    private static long statOccNanos;
    private static long statLastQuadsTotal;
    private static long statLastQuadsCulled;
    private static long statLastQuadsUnassigned;
    private static long statLastIndirectCmds;
    private static long statLastDrawGroups;
    private static int statPeakAnimSprites;
    private static long statUploadsSkipped;
    private static long statUploadsRun;
    private static long statDirtyScansSkipped;
    private static long statDirtyScansDeferredOnly;
    private static long statDirtyScansFull;
    private static long statResortsSkipped;
    private static long statResortsRun;
    private static int statLastVertexHeapBytes;
    private static int statLastIndexHeapBytes;
    private static int statLastStagingBytes;
    private static boolean statMappedStagingActive;
    private static int statMappedStagingSlotBytes;
    private static int statMappedStagingSlotsPeak;
    private static long statMappedStagingRotations;
    private static long statMappedStagingSubReuses;
    private static long statMappedStagingFenceWaits;
    private static long statMappedStagingFenceWaitNanos;
    private static long statMappedStagingSameSubmitExpands;
    private static long statMappedStagingSameSubmitSubmits;
    private static long statMappedStagingFullRetries;
    private static long statMappedStagingCopies;
    private static long statMappedStagingBytesCopied;
    private static final AtomicInteger MAPPED_STAGING_ROTATE_PENDING = new AtomicInteger();
    private static final AtomicLong STAT_SECTIONS_COMPILED = new AtomicLong();
    private static final AtomicLong STAT_FACE16 = new AtomicLong();
    private static final AtomicLong STAT_LAYERS_BUCKETED = new AtomicLong();
    private static final AtomicLong STAT_COMPACT_QUADS_WRITTEN = new AtomicLong();
    private static final AtomicLong STAT_COMPACT_QUADS_CLAMPED = new AtomicLong();
    private static final AtomicLong STAT_LIGHT_HITS = new AtomicLong();
    private static final AtomicLong STAT_LIGHT_MISSES = new AtomicLong();
    private static final AtomicLong STAT_FAST_COMPILES = new AtomicLong();
    private static final AtomicLong STAT_EMPTY_SECTIONS_SKIPPED = new AtomicLong();
    private static final AtomicLong STAT_SOLID_SECTIONS_SKIPPED = new AtomicLong();
    private static final AtomicLong STAT_BURIED_BLOCKS_SKIPPED = new AtomicLong();
    private static final AtomicLong STAT_BURIED_FLUIDS_SKIPPED = new AtomicLong();
    private static final AtomicLong STAT_FAST_AO_HITS = new AtomicLong();
    private static final AtomicLong STAT_FAST_AO_FALLBACKS = new AtomicLong();
    private static final AtomicLong STAT_FLUID_QUAD_HITS = new AtomicLong();
    private static final AtomicLong STAT_FLUID_QUAD_MISSES = new AtomicLong();
    private static final AtomicLong STAT_FLUID_QUAD_OVERFLOW = new AtomicLong();
    private static final AtomicLong STAT_FLUID_STILL_FAST = new AtomicLong();
    private static final AtomicLong STAT_FUSED_AO_HITS = new AtomicLong();
    private static final AtomicLong STAT_FUSED_AO_MISSES = new AtomicLong();
    private static final AtomicLong STAT_LIGHT_LAYER_HITS = new AtomicLong();
    private static final AtomicLong STAT_LIGHT_LAYER_FALLBACKS = new AtomicLong();
    private static final AtomicLong STAT_VIS_FAST_OPEN = new AtomicLong();
    private static final AtomicLong STAT_VIS_FAST_SOLID = new AtomicLong();
    private static final AtomicLong STAT_VIS_FAST_BFS = new AtomicLong();
    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean();

    // Lazy holder so RenderpearlTerrainAccel.<clinit> never touches Direction.<clinit>
    // (which requires commons-lang3, absent on the slim 18-JAR CI compile/test classpath).
    private static final class DirectionHolder {
        static final Direction[] VALUES = Direction.values();
    }

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            VH_VIS_EPOCH = lookup.findStaticVarHandle(
                RenderpearlTerrainAccel.class, "visibleSectionsEpoch", long.class);
            VH_MESH_EPOCH = lookup.findStaticVarHandle(
                RenderpearlTerrainAccel.class, "meshUploadEpoch", long.class);
            VH_DIRTY_EPOCH = lookup.findStaticVarHandle(
                RenderpearlTerrainAccel.class, "dirtyMutationEpoch", long.class);
            VH_OCC_INV_EPOCH = lookup.findStaticVarHandle(
                RenderpearlTerrainAccel.class, "occInvalidateEpoch", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
        if (STATS_ENABLED) {
            Thread hook = new Thread(RenderpearlTerrainAccel::printStatsOnce, "marrow-terrain-accel-stats");
            Runtime.getRuntime().addShutdownHook(hook);
        }
    }

    private RenderpearlTerrainAccel() {}

    private static Set<String> parseDisabled(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> set = new HashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                set.add(trimmed);
            }
        }
        return Set.copyOf(set);
    }

    /** Returns {@code true} when the named ablation key is listed in {@code -Dmarrow.accel.disable}. */
    public static boolean isDisabled(String key) {
        return key != null && DISABLED.contains(key.toLowerCase(Locale.ROOT));
    }

    /** Updates {@link #terrainRebuildEnabled} and {@link #terrainDrawEnabled} from a Marrow hook mask. */
    public static void syncFromHooksMask(long activeHooksMask) {
        terrainRebuildEnabled = FORCE_ENABLED || (activeHooksMask & HostAbi.HOOK_TERRAIN_REBUILD) != 0L;
        terrainDrawEnabled = FORCE_ENABLED || (activeHooksMask & HostAbi.HOOK_TERRAIN_DRAW) != 0L;
        worldGbufferActive = (activeHooksMask & HostAbi.HOOK_WORLD_GBUFFER) != 0L;
        if (!terrainDrawEnabled || worldGbufferActive) {
            invalidateCompactFace16IfNeeded();
        }
    }

    static boolean canUseCompactFace16() {
        // Even fragment-only hooks add vertex varyings that fetch the second face texel.
        return !DISABLE_COMPACT_FACE16 && terrainDrawEnabled && terrainIndirectActive && TerrainShaderAccel.compactQuadActive
            && !compactFace16ResetPending && !worldGbufferActive && !TerrainShaderAccel.isShaderpackOrGbufferActive()
            && TerrainShaderHooks.activePlan().isEmpty() && !TerrainStrandSubdivider.isEnabled()
            && !Mc264Adapter.isBloodstreamNativeActive() && !Mc264Adapter.isBloodstreamZipActive();
    }

    /** Both vanilla draw paths use extractSectionDrawGroups and assume a 32-byte stride. */
    public static boolean skipVanillaTerrainDraws() {
        terrainIndirectActive = false;
        return invalidateCompactFace16IfNeeded() || anyCompactFace16Uploaded;
    }

    /** Keep 32-byte-only consumers off resident compact meshes until invalidateCompiledGeometry runs. */
    public static boolean invalidateCompactFace16IfNeeded() {
        if (anyCompactFace16Uploaded && !compactFace16ResetPending) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.levelExtractor != null && mc.levelRenderer != null && mc.level != null) {
                compactFace16ResetPending = true;
                if (mc.isSameThread()) {
                    mc.levelExtractor.allChanged();
                } else {
                    mc.execute(() -> {
                        if (compactFace16ResetPending && mc.levelExtractor != null) mc.levelExtractor.allChanged();
                    });
                }
            }
        }
        return compactFace16ResetPending;
    }

    /** Returns an unmodifiable snapshot of animated sprites referenced by visible terrain sections. */
    public static Set<SpriteContents> getVisibleAnimatedSprites() {
        return visibleAnimatedSpriteSet;
    }

    /** Atomically increments {@link #visibleSectionsEpoch}. */
    public static void bumpVisibleSectionsEpoch() {
        VH_VIS_EPOCH.getAndAdd(1L);
    }

    /** Atomically increments {@link #meshUploadEpoch}. */
    public static void bumpMeshUploadEpoch() {
        VH_MESH_EPOCH.getAndAdd(1L);
    }

    private static void resetPendingDirtyHashLocked() {
        if (++pendingDirtyHashStamp == 0) {
            Arrays.fill(pendingDirtyHashStamps, 0);
            pendingDirtyHashStamp = 1;
        }
    }

    /**
     * Atomically increments {@link #dirtyMutationEpoch} and forces the next
     * {@link #tryExtractDirtySections} call to run a full scan (used for tracker construction,
     * section-node reassignment, and level reset).
     */
    public static void bumpDirtyMutationEpoch() {
        synchronized (DIRTY_QUEUE_LOCK) {
            pendingDirtyOverflow = true;
            pendingDirtyCount = 0;
            resetPendingDirtyHashLocked();
            VH_DIRTY_EPOCH.getAndAdd(1L);
        }
    }

    /**
     * Hooked at the tail of {@code SectionUpdateTracker$SectionDirtyState.setDirty(boolean)}.
     * Records {@code sectionNode} in the bounded, O(1)-deduplicated pending queue (overflowing
     * cleanly to a full scan past {@link #MAX_PENDING_DIRTY_NODES}) and bumps
     * {@link #dirtyMutationEpoch}.
     */
    public static void onSectionMarkedDirty(long sectionNode) {
        if (!terrainRebuildEnabled || DISABLE_DIRTY_SCAN) {
            pendingDirtyOverflow = true;
            VH_DIRTY_EPOCH.getAndAdd(1L);
            return;
        }
        synchronized (DIRTY_QUEUE_LOCK) {
            if (!pendingDirtyOverflow) {
                int stamp = pendingDirtyHashStamp;
                long h = sectionNode * 0x9E3779B97F4A7C15L;
                int slot = (int) (h ^ (h >>> 32)) & PENDING_DIRTY_HASH_MASK;
                boolean dup = false;
                while (pendingDirtyHashStamps[slot] == stamp) {
                    if (pendingDirtyHashKeys[slot] == sectionNode) {
                        dup = true;
                        break;
                    }
                    slot = (slot + 1) & PENDING_DIRTY_HASH_MASK;
                }
                if (!dup) {
                    int c = pendingDirtyCount;
                    if (c < MAX_PENDING_DIRTY_NODES) {
                        pendingDirtyHashKeys[slot] = sectionNode;
                        pendingDirtyHashStamps[slot] = stamp;
                        pendingDirtyNodes[c] = sectionNode;
                        pendingDirtyCount = c + 1;
                    } else {
                        pendingDirtyOverflow = true;
                        pendingDirtyCount = 0;
                        resetPendingDirtyHashLocked();
                    }
                }
            }
            VH_DIRTY_EPOCH.getAndAdd(1L);
        }
    }

    /**
     * Atomically drains the pending dirty-node queue into {@code out} (length at least
     * {@link #MAX_PENDING_DIRTY_NODES}) and writes the matching {@link #dirtyMutationEpoch} to
     * {@code epochOut[0]} when non-null. Returns the drained count, or {@code -1} when overflowed
     * (requiring a full scan).
     */
    static int drainPendingDirtyNodes(long[] out, long[] epochOut) {
        synchronized (DIRTY_QUEUE_LOCK) {
            if (epochOut != null) {
                epochOut[0] = dirtyMutationEpoch;
            }
            int drained = -1;
            if (!pendingDirtyOverflow) {
                drained = pendingDirtyCount;
                if (drained > 0) {
                    System.arraycopy(pendingDirtyNodes, 0, out, 0, drained);
                }
            }
            pendingDirtyCount = 0;
            pendingDirtyOverflow = false;
            resetPendingDirtyHashLocked();
            return drained;
        }
    }

    /** Atomically increments {@link #occInvalidateEpoch}. */
    public static void bumpOccInvalidateEpoch() {
        VH_OCC_INV_EPOCH.getAndAdd(1L);
    }

    /** Hook for {@code RenderSection.reset} and {@code UberGpuBuffer.close}. */
    public static void bumpMeshAndOccEpoch() {
        VH_OCC_INV_EPOCH.getAndAdd(1L);
        VH_MESH_EPOCH.getAndAdd(1L);
    }

    /**
     * Hook before {@code areturn} of {@code RenderSection.setSectionMesh}.
     * Invalidates cached {@code sw_occ} depth only when replacing an existing occluder mesh
     * (not when a brand-new {@code UNCOMPILED} section finishes compiling).
     */
    public static void onSectionMeshReplaced(SectionMesh oldMesh, SectionRenderDispatcher.RenderSection sec) {
        ClientArrivalAccel.clearPreVisCache(sec);
        if (oldMesh instanceof CompiledSectionMesh && oldMesh instanceof MetaHolder mh) {
            MeshMeta meta = (MeshMeta) mh.marrow$getMeta();
            if (meta != null && meta.occMask != 0 && (meta.solid == null || meta.solid.ready)) {
                bumpOccInvalidateEpoch();
            }
        } else if (oldMesh == CompiledSectionMesh.EMPTY && hasAnyAllOpaqueSection
            && sec != null && isAllOpaqueSection(sec.getSectionNode())) {
            bumpOccInvalidateEpoch();
        }
        bumpMeshUploadEpoch();
    }

    private static volatile int camSecX, camSecZ;
    private static volatile boolean camSecReady;
    private static volatile boolean worldGbufferActive;
    static volatile boolean terrainIndirectActive;
    private static volatile boolean anyCompactFace16Uploaded;
    private static volatile boolean compactFace16ResetPending;
    private static volatile int compileCacheEpoch;

    /** Invoked by RenderSection.setSectionNode and reset. */
    public static boolean useLazySectionBb() {
        return terrainRebuildEnabled && !DISABLE_LAZY_SECTION_BB;
    }

    /** AABB coordinates are final, but a racing reader can cache a box for the previous volatile node. */
    public static boolean isSectionBbCurrent(AABB box, long node) {
        return box != null && box.minX == SectionPos.sectionToBlockCoord(SectionPos.x(node))
            && box.minY == SectionPos.sectionToBlockCoord(SectionPos.y(node))
            && box.minZ == SectionPos.sectionToBlockCoord(SectionPos.z(node));
    }

    /** Reconstruct the section bounds from a single node snapshot. */
    public static AABB materializeSectionBb(long node) {
        int x = SectionPos.sectionToBlockCoord(SectionPos.x(node));
        int y = SectionPos.sectionToBlockCoord(SectionPos.y(node));
        int z = SectionPos.sectionToBlockCoord(SectionPos.z(node));
        return new AABB(x, y, z, x + 16, y + 16, z + 16);
    }

    /** Invalidates cached draw lists and dirty-scan state on level/geometry reset. */
    public static void onLevelReset() {
        camSecReady = false;
        terrainIndirectActive = false;
        anyCompactFace16Uploaded = false;
        compactFace16ResetPending = false;
        compileCacheEpoch++;
        BlockModelAccel.invalidateCaches();
        bumpVisibleSectionsEpoch();
        bumpMeshUploadEpoch();
        bumpDirtyMutationEpoch();
        bumpOccInvalidateEpoch();
        DRAW.invalidateCache();
        DRAW.resetAnimIds();
        synchronized (ALL_OPAQUE_LOCK) {
            ALL_OPAQUE_SECTIONS.clear();
            hasAnyAllOpaqueSection = false;
        }
        clearDeferredDirty();
        dirtyVisIndex.clear();
        dirtyVisIndex.trim(256);
        dirtyVisIndexEpoch = -1L;
        dirtyVisIndexRef = null;
        dirtyVisIndexSize = -1;
        Arrays.fill(neighborReadyTable, 0L);
        neighborReadyStamp = 0;
        lastDirtyTracker = null;
        lastDirtyEpoch = -1L;
        lastDirtyVisEpoch = -1L;
        lastDirtyVisRef = null;
        lastDirtyVisSize = -1;
        lastResortVisEpoch = -1L;
        lastResortMeshEpoch = -1L;
        resortVisitedSinceChange = 0;
        visibleAnimatedSpriteSet = Set.of();
        visibleAnimatedSprites = new Object[0];
        visibleAnimatedSpritesEpoch = 0L;
        AnimatedSpriteAccel.updateVisibleTerrainSprites(null, 0L);
        RenderpearlFrameAccel.clearMovingBlockCache();
        ClientArrivalAccel.onLevelReset();
    }

    /** Releases GPU ring buffers and prints shutdown statistics when enabled. */
    public static void onLevelRendererClose() {
        if (STATS_ENABLED) {
            printStatsOnce();
        }
        onLevelReset();
        DRAW.close();
    }

    /** Prints {@link #statsSummary()} to standard output at most once. */
    public static void printStatsOnce() {
        if (STATS_PRINTED.compareAndSet(false, true)) {
            String line = statsSummary() + System.lineSeparator();
            // Write directly to fd 1 so Log4j's shutdown hook cannot swallow stats on System.exit.
            try {
                FileOutputStream rawOut = new FileOutputStream(FileDescriptor.out);
                rawOut.write(line.getBytes(StandardCharsets.UTF_8));
                rawOut.flush();
            } catch (IOException ignored) {
                System.out.print(line);
                System.out.flush();
            }
        }
    }

    /** Returns a single-line human-readable summary of terrain acceleration counters. */
    public static String statsSummary() {
        double hitPct = statPrepareCalls > 0
            ? (100.0 * (statCacheHits + statCacheUboOnlyHits)) / statPrepareCalls : 0.0;
        double quadCullPct = statQuadsTotal > 0
            ? (100.0 * statQuadsBucketCulled) / statQuadsTotal : 0.0;
        double lastQuadCullPct = statLastQuadsTotal > 0
            ? (100.0 * statLastQuadsCulled) / statLastQuadsTotal : 0.0;
        double avgRebuildUs = statRebuilds > 0
            ? (statRebuildNanos / 1000.0) / statRebuilds : 0.0;
        double avgCpuUs = statRebuilds > 0
            ? (statRebuildCpuNanos / 1000.0) / statRebuilds : 0.0;
        double avgUpUs = statRebuilds > 0
            ? (statRebuildUploadNanos / 1000.0) / statRebuilds : 0.0;
        double avgOccUs = statOccRuns > 0
            ? (statOccNanos / 1000.0) / statOccRuns : 0.0;
        long lHits = STAT_LIGHT_HITS.get();
        long lMiss = STAT_LIGHT_MISSES.get();
        double lightHitPct = (lHits + lMiss) > 0 ? (100.0 * lHits) / (lHits + lMiss) : 0.0;
        return String.format(
            Locale.ROOT,
            "[MarrowTerrainAccel] rebuild=%s draw=%s compactQuad=%s mvp=%s shaders(vsh=%s,fsh=%s,samp=%s,earlyZ=%d) "
                + "prepare=%d hits=%d uboHits=%d fadeUpdates=%d rebuilds=%d fadeRebuilds=%d (hit=%.1f%%, avgRebuild=%.1fus cpu=%.1fus up=%.1fus) "
                + "occ(run=%d,reuse=%d,skip=%d,avg=%.1fus) "
                + "sec(vis=%d,nonEmpty=%d,frustumCulled=%d,fogCulled=%d,occCulled=%d,hookCulled=%d,drawn=%d) "
                + "quads(total=%d,drawn=%d,bucketCulled=%d,%.1f%%,occCulled=%d,unassigned=%d,unbucketed=%d) cmds=%d groups=%d "
                + "last(vis=%d,frustum=%d,fog=%d,occ=%d/%dq/%db,quads=%d,culled=%d/%.1f%%,unassigned=%d,cmds=%d,groups=%d) "
                + "uploads(skip=%d,run=%d) dirtyScan(skip=%d,def=%d,full=%d) resort(skip=%d,run=%d) "
                + "compile(sec=%d,fast=%d,emptySkip=%d,solidSkip=%d,buriedBlk=%d,buriedFld=%d,aoFast=%d/%d,fusedAo=%d/%d,lightLayer=%d/%d,fluidQuad=%d/%d/%d,fluidStill=%d,visFast=%d/%d/%d,bucketed=%d,face16=%d,compactQuads=%d,clamped=%d,lightHit=%.1f%%) "
                + "heaps(v=%dMiB,i=%dMiB,stg=%dMiB) animSprites=%d disabled=%s",
            terrainRebuildEnabled, terrainDrawEnabled, TerrainShaderAccel.compactQuadActive,
            TerrainShaderAccel.terrainMvpActive,
            TerrainShaderAccel.vshPatched, TerrainShaderAccel.fshPatched,
            TerrainShaderAccel.samplingPatched, TerrainShaderAccel.earlyZInjectedCount,
            statPrepareCalls, statCacheHits, statCacheUboOnlyHits, statFadeUpdates, statRebuilds, statFadeRebuilds, hitPct, avgRebuildUs, avgCpuUs, avgUpUs,
            statOccRuns, statOccReuses, statOccSkips, avgOccUs,
            statSectionsVisited, statSectionsNonEmpty, statSectionsFrustumCulled,
            statSectionsFogCulled, statSectionsOccCulled, statSectionsHookCulled, statSectionsDrawn,
            statQuadsTotal, statQuadsDrawn, statQuadsBucketCulled, quadCullPct,
            statQuadsOccCulled, statQuadsUnassigned, statQuadsUnbucketed,
            statIndirectCmds, statDrawGroups,
            statLastVisSections, statLastFrustumCulled, statLastFogCulled,
            statLastOccCulled, statLastOccQuads, statLastOccBoxes,
            statLastQuadsTotal, statLastQuadsCulled, lastQuadCullPct, statLastQuadsUnassigned,
            statLastIndirectCmds, statLastDrawGroups,
            statUploadsSkipped, statUploadsRun,
            statDirtyScansSkipped, statDirtyScansDeferredOnly, statDirtyScansFull,
            statResortsSkipped, statResortsRun,
            STAT_SECTIONS_COMPILED.get(), STAT_FAST_COMPILES.get(),
            STAT_EMPTY_SECTIONS_SKIPPED.get(), STAT_SOLID_SECTIONS_SKIPPED.get(),
            STAT_BURIED_BLOCKS_SKIPPED.get(), STAT_BURIED_FLUIDS_SKIPPED.get(),
            STAT_FAST_AO_HITS.get(), STAT_FAST_AO_FALLBACKS.get(),
            STAT_FUSED_AO_HITS.get(), STAT_FUSED_AO_MISSES.get(),
            STAT_LIGHT_LAYER_HITS.get(), STAT_LIGHT_LAYER_FALLBACKS.get(),
            STAT_FLUID_QUAD_HITS.get(), STAT_FLUID_QUAD_MISSES.get(), STAT_FLUID_QUAD_OVERFLOW.get(),
            STAT_FLUID_STILL_FAST.get(),
            STAT_VIS_FAST_OPEN.get(), STAT_VIS_FAST_SOLID.get(), STAT_VIS_FAST_BFS.get(),
            STAT_LAYERS_BUCKETED.get(), STAT_FACE16.get(),
            STAT_COMPACT_QUADS_WRITTEN.get(), STAT_COMPACT_QUADS_CLAMPED.get(), lightHitPct,
            statLastVertexHeapBytes >>> 20, statLastIndexHeapBytes >>> 20, statLastStagingBytes >>> 20,
            Math.max(visibleAnimatedSprites.length, statPeakAnimSprites), DISABLED
        ) + mappedStagingStatsSummary() + ClientArrivalAccel.statsSummary()
            + TranslucentSortAccel.statsSummary() + BlockModelAccel.statsSummary();
    }

    private static String mappedStagingStatsSummary() {
        if (!statMappedStagingActive) {
            return "";
        }
        return String.format(
            Locale.ROOT,
            " mappedStaging(slot=%dKiB,slotsPeak=%d,rot=%d,subReuse=%d,waits=%d/%.2fms,ssExp=%d,ssSub=%d,full=%d,"
                + "copies=%d/%.2fMiB)",
            statMappedStagingSlotBytes >>> 10,
            statMappedStagingSlotsPeak,
            statMappedStagingRotations,
            statMappedStagingSubReuses,
            statMappedStagingFenceWaits,
            statMappedStagingFenceWaitNanos / 1_000_000.0,
            statMappedStagingSameSubmitExpands,
            statMappedStagingSameSubmitSubmits,
            statMappedStagingFullRetries,
            statMappedStagingCopies,
            statMappedStagingBytesCopied / (1024.0 * 1024.0)
        );
    }

    // -------------------------------------------------------------------------
    // 1. Right-sized UberGpuBuffer / StagingBuffer & empty-upload early-out
    // -------------------------------------------------------------------------

    static int selectHeapSizingTier(int rd, long maxHeapBytes) {
        if (maxHeapBytes <= LOW_MEM_THRESHOLD_BYTES) {
            return HEAP_TIER_LOW_MEM;
        }
        if (rd <= 12) {
            return HEAP_TIER_COMPACT;
        }
        return rd <= 32 ? HEAP_TIER_LARGE : HEAP_TIER_XLARGE;
    }

    private static int heapSizingTier() {
        if (DISABLE_HEAP_SIZE
            || (!terrainRebuildEnabled && !RenderAccelState.isEarlyHookRequested(HostAbi.HOOK_TERRAIN_REBUILD))) {
            return HEAP_TIER_OFF;
        }
        long maxMem = Runtime.getRuntime().maxMemory();
        if (maxMem <= LOW_MEM_THRESHOLD_BYTES) {
            return HEAP_TIER_LOW_MEM;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null) {
            return HEAP_TIER_OFF;
        }
        int rd = Math.max(mc.options.renderDistance().get(), mc.options.getEffectiveRenderDistance());
        return selectHeapSizingTier(rd, maxMem);
    }

    static boolean isVulkanPersistentMappingSupported(GpuDevice device) {
        if (device == null) {
            return false;
        }
        DeviceInfo info = device.getDeviceInfo();
        if (info == null || info.features() == null) {
            return false;
        }
        return "Vulkan".equals(info.backendName()) && info.features().persistentMapping();
    }

    static int computeMappedStagingSlotBytes(int sizedBytes) {
        if (sizedBytes <= 0) {
            return 0;
        }
        int half = sizedBytes >= 2 ? (sizedBytes / 2) : sizedBytes;
        return Math.min(half, MAX_MAPPED_STAGING_SLOT_BYTES);
    }

    /** Hook redirecting {@code StagingBuffer.create} in {@code SectionRenderDispatcher.<init>}. */
    public static StagingBuffer createStagingBuffer(String name, GpuDevice device, int requestedBytes) {
        int size = switch (heapSizingTier()) {
            case HEAP_TIER_LOW_MEM -> Math.min(requestedBytes, COMPACT_STAGING_LOW_MEM_BYTES);
            case HEAP_TIER_COMPACT -> Math.min(requestedBytes, COMPACT_STAGING_BYTES);
            case HEAP_TIER_LARGE -> Math.min(requestedBytes, LARGE_STAGING_BYTES);
            case HEAP_TIER_XLARGE -> Math.min(requestedBytes, XLARGE_STAGING_BYTES);
            default -> requestedBytes;
        };
        boolean rebuildActive = terrainRebuildEnabled
            || RenderAccelState.isEarlyHookRequested(HostAbi.HOOK_TERRAIN_REBUILD);
        if (rebuildActive && !DISABLE_MAPPED_STAGING && isVulkanPersistentMappingSupported(device)) {
            int slotBytes = computeMappedStagingSlotBytes(size);
            if (slotBytes > 0) {
                statLastStagingBytes = slotBytes;
                statMappedStagingActive = true;
                statMappedStagingSlotBytes = slotBytes;
                return new MappedVulkanStagingBuffer(name, device, slotBytes);
            }
        }
        statLastStagingBytes = size;
        return StagingBuffer.create(name, device, size);
    }

    /** Hook adjusting the per-layer vertex {@code UberGpuBuffer} heap size. */
    public static int adjustVertexHeapSize(int requestedBytes, ChunkSectionLayer layer) {
        boolean solid = layer == ChunkSectionLayer.SOLID;
        int size = switch (heapSizingTier()) {
            case HEAP_TIER_LOW_MEM, HEAP_TIER_COMPACT ->
                Math.min(requestedBytes, solid ? COMPACT_VERTEX_SOLID_BYTES : COMPACT_VERTEX_OTHER_BYTES);
            case HEAP_TIER_LARGE ->
                Math.min(requestedBytes, solid ? LARGE_VERTEX_SOLID_BYTES : LARGE_VERTEX_OTHER_BYTES);
            case HEAP_TIER_XLARGE ->
                Math.min(requestedBytes, solid ? XLARGE_VERTEX_SOLID_BYTES : XLARGE_VERTEX_OTHER_BYTES);
            default -> requestedBytes;
        };
        if (solid) {
            statLastVertexHeapBytes = size;
        }
        return size;
    }

    /** Hook adjusting the per-layer index {@code UberGpuBuffer} heap size. */
    public static int adjustIndexHeapSize(int requestedBytes, ChunkSectionLayer layer) {
        int size = switch (heapSizingTier()) {
            case HEAP_TIER_LOW_MEM, HEAP_TIER_COMPACT -> Math.min(requestedBytes, COMPACT_INDEX_HEAP_BYTES);
            case HEAP_TIER_LARGE -> Math.min(requestedBytes, LARGE_INDEX_HEAP_BYTES);
            case HEAP_TIER_XLARGE -> Math.min(requestedBytes, XLARGE_INDEX_HEAP_BYTES);
            default -> requestedBytes;
        };
        if (layer == ChunkSectionLayer.TRANSLUCENT) {
            statLastIndexHeapBytes = size;
        }
        return size;
    }

    /** Hook registering a dispatcher's 6 {@code UberGpuBuffer} instances for O(1) access. */
    public static void registerUberBuffers(
        SectionRenderDispatcher dispatcher,
        ChunkSectionLayer layer,
        UberGpuBuffer<SectionMesh> vertexBuffer,
        UberGpuBuffer<SectionMesh> indexBuffer
    ) {
        if (!(dispatcher instanceof MetaHolder holder) || layer == null) {
            return;
        }
        DispatcherMeta dm = (DispatcherMeta) holder.marrow$getMeta();
        if (dm == null) {
            dm = new DispatcherMeta();
            holder.marrow$setMeta(dm);
        }
        int ord = layer.ordinal();
        if (ord < 0 || ord >= LAYER_COUNT) {
            return;
        }
        dm.vertexBufs[ord] = vertexBuffer;
        dm.indexBufs[ord] = indexBuffer;
        if (vertexBuffer instanceof UberTagHolder vt) {
            vt.marrow$setTag(1 + ord * 2);
            dm.vertexTags[ord] = vt;
        }
        if (indexBuffer instanceof UberTagHolder it) {
            it.marrow$setTag(2 + ord * 2);
            dm.indexTags[ord] = it;
        }
    }

    static boolean hasPendingMappedStagingRotate() {
        return MAPPED_STAGING_ROTATE_PENDING.get() > 0;
    }

    /** Hook at the head of {@code SectionRenderDispatcher.uploadTerrainBuffersToGpu}. */
    public static boolean shouldSkipUpload(SectionRenderDispatcher dispatcher) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE) {
            return false;
        }
        if (MAPPED_STAGING_ROTATE_PENDING.get() > 0) {
            statUploadsRun++;
            return false;
        }
        if (!(dispatcher instanceof MetaHolder holder)) {
            return false;
        }
        DispatcherMeta dm = (DispatcherMeta) holder.marrow$getMeta();
        if (dm == null) {
            return false;
        }
        for (int i = 0; i < LAYER_COUNT; i++) {
            UberTagHolder vt = dm.vertexTags[i];
            UberTagHolder it = dm.indexTags[i];
            if (vt == null || it == null || vt.marrow$isDirty() || it.marrow$isDirty()) {
                statUploadsRun++;
                return false;
            }
        }
        statUploadsSkipped++;
        return true;
    }

    /** Hook at the head of {@code SectionRenderDispatcher.dispose}. */
    public static void onDispatcherDispose(SectionRenderDispatcher dispatcher) {
        bumpMeshAndOccEpoch();
        DRAW.invalidateCache();
    }

    // -------------------------------------------------------------------------
    // 2. CompiledSectionMesh flat metadata & UberGpuBuffer sync
    // -------------------------------------------------------------------------

    /** Hook at the tail of {@code CompiledSectionMesh.<init>}. */
    public static void onCompiledSectionMeshInit(
        CompiledSectionMesh mesh,
        SectionCompiler.Results results
    ) {
        if (!(mesh instanceof MetaHolder holder) || results == null) {
            return;
        }
        // The mask can change after a worker packed a layer. Its stride must survive that transition.
        if (!terrainRebuildEnabled && !terrainDrawEnabled && !hasCompactLayer(results)) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        boolean hasCtx = ctx.finishedResults == results;
        if (hasCtx) {
            ctx.finishedResults = null;
        }
        Map<ChunkSectionLayer, MeshData> rendered = results.renderedLayers;
        if (rendered.isEmpty()) {
            if (hasCtx) {
                if (ctx.occMask != 0 && !results.blockEntities.isEmpty()) {
                    MeshMeta occOnly = new MeshMeta();
                    copyOccluderMeta(ctx, occOnly);
                    holder.marrow$setMeta(occOnly);
                }
                ctx.clearOutputs();
            }
            return;
        }
        MeshMeta meta = new MeshMeta();
        applyMeshBounds(meta, hasCtx ? ctx : null);
        populateMeshLayers(meta, rendered, hasCtx ? ctx : null);
        if (hasCtx) {
            copyOccluderMeta(ctx, meta);
            if (!ctx.animatedSprites.isEmpty()) {
                meta.animatedSprites = ctx.animatedSprites.toArray(new SpriteContents[0]);
            }
            ctx.clearOutputs();
        }
        holder.marrow$setMeta(meta);
    }

    private static void applyMeshBounds(MeshMeta meta, CompileContext ctx) {
        if (ctx != null && ctx.hasBounds) {
            meta.minX = ctx.minX - BOUNDS_PAD;
            meta.minY = ctx.minY - BOUNDS_PAD;
            meta.minZ = ctx.minZ - BOUNDS_PAD;
            meta.maxX = ctx.maxX + BOUNDS_PAD;
            meta.maxY = ctx.maxY + BOUNDS_PAD;
            meta.maxZ = ctx.maxZ + BOUNDS_PAD;
        } else {
            meta.minX = -1.0f;
            meta.minY = -1.0f;
            meta.minZ = -1.0f;
            meta.maxX = 17.0f;
            meta.maxY = 17.0f;
            meta.maxZ = 17.0f;
        }
    }

    private static boolean hasCompactLayer(SectionCompiler.Results results) {
        for (ChunkSectionLayer layer : LAYERS) {
            if (results.renderedLayers.get(layer) instanceof MeshDataCompactAccess access
                && access.marrow$compactVertexBytes() > 0) {
                return true;
            }
        }
        return false;
    }

    private static void populateMeshLayers(
        MeshMeta meta, Map<ChunkSectionLayer, MeshData> rendered, CompileContext ctx
    ) {
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            MeshData md = rendered.get(LAYERS[ord]);
            if (md == null) {
                continue;
            }
            MeshData.DrawState ds = md.drawState();
            boolean customIdx = md.indexBuffer() != null;
            BucketData bd = ctx != null ? ctx.layerBuckets[ord] : null;
            boolean compactFace16 = md instanceof MeshDataCompactAccess access && access.marrow$compactVertexBytes() > 0;
            meta.setLayer(ord, new LayerMeta(ds.indexCount(), ds.indexType(), customIdx, bd, compactFace16));
        }
    }

    private static void copyOccluderMeta(CompileContext ctx, MeshMeta meta) {
        meta.occMask = ctx.occMask;
        meta.occLo = ctx.occLo;
        meta.occHi = ctx.occHi;
        meta.occTouchesBottom = ctx.occTouchesBottom;
    }

    /** Hook at the head of {@code CompiledSectionMesh.close}. */
    public static void onCompiledSectionMeshClose(CompiledSectionMesh mesh) {
        if (mesh instanceof MetaHolder holder) {
            MeshMeta meta = (MeshMeta) holder.marrow$getMeta();
            if (meta != null) {
                if (meta.occMask != 0 && (meta.solid == null || meta.solid.ready)) {
                    bumpOccInvalidateEpoch();
                }
                meta.clear();
                holder.marrow$setMeta(null);
            }
        }
        bumpMeshUploadEpoch();
    }

    /**
     * Hook at the head of {@code RenderSection.vertexBufferUploadCallback} and
     * {@code indexBufferUploadCallback} (called under {@code copyLock} after
     * {@code UberGpuBuffer.allocationMap.put}).
     */
    public static void onLayerBufferUploaded(
        SectionRenderDispatcher dispatcher,
        CompiledSectionMesh mesh,
        ChunkSectionLayer layer,
        boolean isIndex
    ) {
        if (mesh instanceof MetaHolder mh && layer != null) {
            MeshMeta meta = (MeshMeta) mh.marrow$getMeta();
            if (meta != null && dispatcher instanceof MetaHolder dh) {
                int ord = layer.ordinal();
                LayerMeta lm = meta.getLayer(ord);
                DispatcherMeta dm = (DispatcherMeta) dh.marrow$getMeta();
                if (lm != null && dm != null) {
                    if (!isIndex) {
                        // A worker may have started packing before the last level reset.
                        if (lm.compactFace16) anyCompactFace16Uploaded = true;
                        UberGpuBuffer<SectionMesh> vb = dm.vertexBufs[ord];
                        if (vb != null) {
                            TlsfAllocator.Allocation alloc = vb.getAllocation(mesh);
                            if (alloc != null) {
                                long off = alloc.getOffsetFromHeap();
                                lm.vertexBuffer = vb.getGpuBuffer(alloc);
                                lm.vertexTexelOffset = (int) (off >>> 4);
                                lm.bakedTexelOffset = bakedTexelOffset(off, lm.faceCount, lm.compactFace16);
                            } else {
                                boolean wasReady = lm.ready;
                                lm.vertexBuffer = null;
                                if (wasReady && ord == LAYER_SOLID && meta.occMask != 0) {
                                    bumpOccInvalidateEpoch();
                                }
                            }
                        }
                    } else {
                        UberGpuBuffer<SectionMesh> ib = dm.indexBufs[ord];
                        if (ib != null) {
                            TlsfAllocator.Allocation alloc = ib.getAllocation(mesh);
                            if (alloc != null && lm.indexType != null) {
                                long off = alloc.getOffsetFromHeap();
                                lm.indexBuffer = ib.getGpuBuffer(alloc);
                                lm.firstIndex = (int) (off / lm.indexType.bytes);
                            } else {
                                lm.indexBuffer = null;
                            }
                        }
                    }
                    lm.updateReady();
                }
            }
        }
        bumpMeshUploadEpoch();
    }

    /** Hook at the head of {@code UberGpuBuffer.freeAllocation} (called under {@code copyLock}). */
    public static void onUberFree(int tag, Object key) {
        if (tag > 0 && key instanceof CompiledSectionMesh && key instanceof MetaHolder mh) {
            MeshMeta meta = (MeshMeta) mh.marrow$getMeta();
            if (meta != null) {
                int idx = tag - 1;
                int ord = idx >>> 1;
                boolean isIndex = (idx & 1) != 0;
                LayerMeta lm = meta.getLayer(ord);
                if (lm != null) {
                    if (isIndex) {
                        lm.indexBuffer = null;
                        lm.firstIndex = 0;
                    } else {
                        lm.vertexBuffer = null;
                        lm.vertexTexelOffset = 0;
                        lm.bakedTexelOffset = 0;
                    }
                    // uploadStagedAllocations calls freeAllocation before inserting brand-new keys;
                    // only invalidate sw_occ when an already-ready solid buffer is actually freed.
                    boolean wasReady = lm.ready;
                    lm.ready = false;
                    if (wasReady && ord == LAYER_SOLID && !isIndex && meta.occMask != 0) {
                        bumpOccInvalidateEpoch();
                    }
                }
            }
            bumpMeshUploadEpoch();
        }
    }

    /** Lazily populates {@link MeshMeta} for a mesh compiled before {@link #terrainDrawEnabled} turned on. */
    private static MeshMeta getOrInitMeshMeta(
        SectionRenderDispatcher dispatcher,
        CompiledSectionMesh mesh
    ) {
        if (!(mesh instanceof MetaHolder mh)) {
            return null;
        }
        MeshMeta meta = (MeshMeta) mh.marrow$getMeta();
        if (meta != null) {
            return meta;
        }
        if (!mesh.hasRenderableLayers()) {
            return null;
        }
        meta = new MeshMeta();
        applyMeshBounds(meta, null);
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            ChunkSectionLayer layer = LAYERS[ord];
            SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
            if (draw == null) {
                continue;
            }
            LayerMeta lm = new LayerMeta(draw.indexCount(), draw.indexType(), draw.hasCustomIndexBuffer(), null, false);
            SectionRenderDispatcher.RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, layer);
            if (slice != null) {
                long vOff = slice.vertexBufferOffset();
                lm.vertexBuffer = slice.vertexBuffer();
                lm.vertexTexelOffset = (int) (vOff >>> 4);
                lm.bakedTexelOffset = bakedTexelOffset(vOff, lm.faceCount, lm.compactFace16);
                if (lm.hasCustomIndexBuffer && slice.indexBuffer() != null && lm.indexType != null) {
                    lm.indexBuffer = slice.indexBuffer();
                    lm.firstIndex = (int) (slice.indexBufferOffset() / lm.indexType.bytes);
                }
                lm.updateReady();
            }
            meta.setLayer(ord, lm);
        }
        mh.marrow$setMeta(meta);
        return meta;
    }

    // -------------------------------------------------------------------------
    // 3. Zero-alloc, cached prepareChunkRendersIndirect
    // -------------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private static GpuTextureView getBlockAtlasView(TextureManager textureManager) {
        return textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
    }

    /**
     * Redirects {@code DynamicGpuData.writeTerrainTransform} in vanilla's
     * {@code LevelRenderer.prepareChunkRenders} and fallback {@code prepareChunkRendersIndirect}
     * so CPU and GPU stay in lockstep whenever {@link TerrainShaderAccel#terrainMvpActive} is latched.
     */
    public static GpuBufferSlice writeTerrainTransform(
        DynamicGpuData dyn,
        Matrix4fc modelView,
        int texW,
        int texH,
        LevelRenderState levelRenderState,
        OptionsRenderState optionsRenderState
    ) {
        if (!TerrainShaderAccel.terrainMvpActive) {
            return dyn.writeTerrainTransform(modelView, texW, texH);
        }
        DrawState st = DRAW;
        CameraRenderState cam = levelRenderState != null ? levelRenderState.cameraRenderState : null;
        PlayerRenderState player = levelRenderState != null ? levelRenderState.playerRenderState : null;
        computeEffectiveMvp(st.scratchProj, st.scratchMvp, cam, player, optionsRenderState, modelView);
        return dyn.writeTerrainTransform(st.scratchMvp, texW, texH);
    }

    /**
     * Hook at the head of {@code LevelRenderer.prepareChunkRendersIndirect}.
     * Returns {@code null} to fall back to vanilla when {@link #terrainDrawEnabled} is {@code false}.
     */
    public static ChunkSectionsToRender prepareChunkRendersIndirect(
        LevelRenderer levelRenderer,
        Matrix4fc modelView,
        boolean sortTranslucent,
        TextureManager textureManager,
        LevelRenderState levelRenderState,
        OptionsRenderState optionsRenderState
    ) {
        // Reaching this path confirms both device support and the active frame's MDI selection.
        terrainIndirectActive = true;
        // Catch shader reloads and workers finishing a build across a hook-mask change.
        if (anyCompactFace16Uploaded && !canUseCompactFace16()) {
            invalidateCompactFace16IfNeeded();
        }
        if (!terrainDrawEnabled && !compactFace16ResetPending) {
            return null;
        }
        statPrepareCalls++;
        DrawState st = DRAW;
        st.reapRetired();

        GpuTextureView atlasView = getBlockAtlasView(textureManager);
        st.curTexW = atlasView.getWidth(0);
        st.curTexH = atlasView.getHeight(0);
        st.curSortTranslucent = sortTranslucent;
        // allChanged is deferred. Never submit a cached draw to an incompatible shader in the meantime.
        boolean skipOldMeshes = compactFace16ResetPending;
        st.curDispatcher = skipOldMeshes ? null : levelRenderer.sectionRenderDispatcher();
        initFrameParams(st, modelView, levelRenderState, optionsRenderState, sortTranslucent);
        updateFrameTimingAndMotion(st);

        long visEpoch = visibleSectionsEpoch;
        long meshEpoch = meshUploadEpoch;
        ChunkSectionsToRender out;
        if (!skipOldMeshes && isDrawCacheHit(st, levelRenderer, visEpoch, meshEpoch)) {
            if (st.curUseFrustum || st.curUseSwOcc) {
                st.cachedLastSeenMvp.set(st.scratchMvp);
            }
            out = handleCacheHit(st);
        } else {
            st.curPadFrustum = !DISABLE_FRUSTUM_PAD && st.cacheValid
                && (st.curUseFrustum || st.curUseSwOcc)
                && st.curZZeroToOne && st.curEyeAtOrigin
                && st.curCamX == st.cachedCamX && st.curCamY == st.cachedCamY && st.curCamZ == st.cachedCamZ
                && (!matrixEquals(st.scratchMvp, st.cachedLastSeenMvp)
                    || (st.cachedFrustumPadded && st.staticCamFrames < STATIC_UNPAD_FRAMES));
            out = rebuildDrawLists(st, levelRenderer);
        }
        st.curUboMat = null;
        return out;
    }

    private static void initFrameParams(
        DrawState st,
        Matrix4fc modelView,
        LevelRenderState lrs,
        OptionsRenderState opts,
        boolean sortTranslucent
    ) {
        CameraRenderState cam = lrs.cameraRenderState;
        Vec3 camPos = cam != null && cam.pos != null ? cam.pos : Vec3.ZERO;
        st.curCamX = camPos.x;
        st.curCamY = camPos.y;
        st.curCamZ = camPos.z;
        camSecX = Mth.floor(camPos.x) >> 4;
        camSecZ = Mth.floor(camPos.z) >> 4;
        camSecReady = cam != null && cam.pos != null;

        long fadeMs = Util.toMillis(opts.chunkSectionFadeInTime);
        st.curFadeDurationMs = fadeMs;
        st.curNowMs = fadeMs > 0L ? Util.getMillis() : 0L;

        boolean hasCamProj = cam != null && !cam.isFrustumCaptured && cam.projectionMatrix != null;
        boolean zZeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        st.curZZeroToOne = zZeroToOne;
        st.curUseFrustum = !DISABLE_FRUSTUM_TIGHT && hasCamProj;
        st.curUseSwOcc = !DISABLE_SW_OCC && zZeroToOne && hasCamProj
            && cam.smartCull && !lrs.renderWireframeTerrain;
        boolean useMvpUbo = TerrainShaderAccel.terrainMvpActive;
        if (st.curUseFrustum || st.curUseSwOcc || useMvpUbo || sectionCullHook != null) {
            computeEffectiveMvp(st.scratchProj, st.scratchMvp, cam, lrs.playerRenderState, opts, modelView);
            st.curEyeAtOrigin = isEyeAtOrigin(st.scratchMvp);
        } else {
            st.curEyeAtOrigin = false;
        }
        st.curUboMat = useMvpUbo ? st.scratchMvp : modelView;
        st.curBucketEps = computeBucketEps(cam, opts);
        initFogParams(st, cam, lrs, opts, sortTranslucent);
    }

    private static float computeBucketEps(CameraRenderState cam, OptionsRenderState opts) {
        float eps = BASE_BUCKET_EPS;
        if (opts.bobView && cam != null && cam.entityRenderState != null
            && cam.entityRenderState.isPlayer) {
            float bob = Math.abs(cam.entityRenderState.bob) * Mc264CameraOps.activeViewBobCameraScale();
            if (bob > 0.0f) {
                eps += 1.2f * bob;
            }
        }
        return eps;
    }

    private static void initFogParams(
        DrawState st,
        CameraRenderState cam,
        LevelRenderState lrs,
        OptionsRenderState opts,
        boolean sortTranslucent
    ) {
        // Exact fog-end culling is 100% pixel-identical to blitSky when improvedFog is active and !OIT.
        FogData fog = cam != null ? cam.fogData : null;
        boolean useFog = !DISABLE_FOG_CULL && opts.improvedFog && sortTranslucent && fog != null;
        float rdEnd = Float.POSITIVE_INFINITY;
        float envEnd = Float.POSITIVE_INFINITY;
        boolean clouds = false;
        float cloudH = 0.0f;
        float cloudDist = 0.0f;
        if (useFog) {
            if (fog.renderDistanceEnd > 0.0f && fog.renderDistanceEnd < 1.0e6f) {
                rdEnd = Math.max(fog.renderDistanceStart, fog.renderDistanceEnd) + 1.0f;
            }
            if (fog.environmentalEnd > 0.0f && fog.environmentalEnd < 1.0e6f) {
                envEnd = Math.max(fog.environmentalStart, fog.environmentalEnd) + 1.0f;
            }
            if (Float.isInfinite(rdEnd) && Float.isInfinite(envEnd)) {
                useFog = false;
            } else {
                clouds = opts.cloudStatus != CloudStatus.OFF && ARGB.alpha(lrs.cloudColor) > 0;
                if (clouds) {
                    cloudH = lrs.cloudHeight;
                    cloudDist = Math.max(fog.cloudEnd, opts.cloudRange * 16.0f) + 16.0f;
                }
            }
        }
        st.curUseFogCull = useFog;
        st.curFogRdEnd = rdEnd;
        st.curFogEnvEnd = envEnd;
        st.curCloudsActive = clouds;
        st.curCloudHeight = cloudH;
        st.curCloudCullDist = cloudDist;
    }

    private static boolean isDrawCacheHit(
        DrawState st, LevelRenderer levelRenderer, long visEpoch, long meshEpoch
    ) {
        if (DISABLE_TERRAIN_CACHE || !st.cacheValid
            || st.cachedDispatcher != st.curDispatcher
            || st.cachedMeshEpoch != meshEpoch
            || st.cachedSortTranslucent != st.curSortTranslucent
            || st.cachedFadeDurationMs != st.curFadeDurationMs
            || st.cachedUseFrustum != st.curUseFrustum
            || st.cachedUseSwOcc != st.curUseSwOcc
            || st.cachedZZeroToOne != st.curZZeroToOne
            || st.curBucketEps > st.cachedBucketEps
            || st.cachedCullHook != sectionCullHook) {
            return false;
        }
        if (st.cachedAnyFading && st.curNowMs != st.cachedFadeNowMs
            && (DISABLE_FADE_FAST || st.curNowMs <= st.cachedFadeNowMs)) {
            return false;
        }
        if (!isFogCacheMatch(st)) {
            return false;
        }
        if (!isMvpCacheMatch(st)) {
            return false;
        }
        if (!st.isCameraValid(st.curCamX, st.curCamY, st.curCamZ)) {
            return false;
        }
        if (st.cachedVisEpoch != visEpoch
            && !isVisibleSectionsUnchanged(st, levelRenderer.visibleSections(), visEpoch)) {
            return false;
        }
        long de = dirtyMutationEpoch;
        if (st.cachedUsedBelowExtend && st.cachedDirtyEpoch != de) {
            return revalidateExtendedBelow(st, de);
        }
        return true;
    }

    private static boolean revalidateExtendedBelow(DrawState st, long dirtyEpoch) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc != null ? mc.level : null;
        if (level == null) {
            return false;
        }
        int n = st.extendedBelowCount;
        long[] keys = st.extendedBelowKeys;
        for (int i = 0; i < n; i++) {
            long k = keys[i];
            if (!isChunkSectionAllOpaque(level, SectionPos.x(k), SectionPos.y(k), SectionPos.z(k))) {
                st.occValid = false;
                return false;
            }
        }
        st.cachedDirtyEpoch = dirtyEpoch;
        st.occDirtyEpoch = dirtyEpoch;
        return true;
    }

    private static boolean isEyeAtOrigin(Matrix4fc m) {
        return m.m30() == 0.0f && m.m31() == 0.0f && m.m33() == 0.0f && m.m32() != 0.0f;
    }

    private static void scaleMvpXy(Matrix4fc src, float s, Matrix4f dst) {
        dst.set(
            src.m00() * s, src.m01() * s, src.m02(), src.m03(),
            src.m10() * s, src.m11() * s, src.m12(), src.m13(),
            src.m20() * s, src.m21() * s, src.m22(), src.m23(),
            src.m30() * s, src.m31() * s, src.m32(), src.m33()
        );
    }

    /**
     * Checks whether the current frame's frustum is equal to the cached frustum, or (during pure
     * rotation around the same pinhole origin) strictly contained inside the cached padded frustum
     * so the cached draw list and {@code sw_occ} result stay 100% pixel-exact with only a UBO update.
     */
    private static boolean isMvpCacheMatch(DrawState st) {
        if (!st.curUseFrustum && !st.curUseSwOcc) {
            return true;
        }
        if (matrixEquals(st.scratchMvp, st.cachedLastSeenMvp)) {
            boolean staleReady = st.cachedOccStale
                && (!st.cachedAnyFading || st.occStaleUploads >= OCC_STATIC_STALE_REFRESH);
            if (st.cachedFrustumPadded || st.cachedSwOccSkipped || staleReady) {
                if (st.staticCamFrames > 0) {
                    if (++st.staticPaddedFrames >= STATIC_UNPAD_FRAMES) {
                        st.forceFreshOcc = st.cachedSwOccSkipped || st.cachedOccStale || st.occPadded;
                        return false;
                    }
                } else {
                    st.staticPaddedFrames = 0;
                }
            }
            return true;
        }
        st.staticPaddedFrames = 0;
        if (DISABLE_FRUSTUM_PAD || !st.cachedFrustumPadded || st.cachedNearFarCulled
            || !st.cachedEyeAtOrigin || !st.curEyeAtOrigin || !st.curZZeroToOne
            || st.curCamX != st.cachedCamX || st.curCamY != st.cachedCamY || st.curCamZ != st.cachedCamZ) {
            return false;
        }
        return isFrustumInsidePadded(st.cachedPadMvp, st.scratchMvp, st.scratchInvMvp, st.scratchRelMvp,
            st.cachedOccCulled > 0);
    }

    /**
     * Returns {@code true} iff all 4 near-plane corner rays of reverse-Z {@code curMvp} lie
     * strictly inside {@code padMvp}'s {@code [-1, 1]^2} clip pyramid (and, when {@code checkOccNear}
     * is set, {@code curMvp}'s near plane does not clip past {@link TerrainSwOccluder#MAX_CLIPPED_Z}).
     */
    static boolean isFrustumInsidePadded(
        Matrix4fc padMvp, Matrix4fc curMvp, Matrix4f scratchInv, Matrix4f scratchRel, boolean checkOccNear
    ) {
        float det = curMvp.determinant();
        if (!Float.isFinite(det) || Math.abs(det) < 1.0e-18f) {
            return false;
        }
        curMvp.invert(scratchInv);
        padMvp.mul(scratchInv, scratchRel);
        for (int c = 0; c < 4; c++) {
            float sx = (c & 1) == 0 ? -1.0f : 1.0f;
            float sy = (c & 2) == 0 ? -1.0f : 1.0f;
            float qw = scratchInv.m03() * sx + scratchInv.m13() * sy + scratchInv.m23() + scratchInv.m33();
            if (!(qw > 0.0f)) {
                return false;
            }
            float cw = scratchRel.m03() * sx + scratchRel.m13() * sy + scratchRel.m23() + scratchRel.m33();
            if (!(cw > 0.0f)) {
                return false;
            }
            float lim = cw * 0.999f;
            float cx = scratchRel.m00() * sx + scratchRel.m10() * sy + scratchRel.m20() + scratchRel.m30();
            float cy = scratchRel.m01() * sx + scratchRel.m11() * sy + scratchRel.m21() + scratchRel.m31();
            if (Math.abs(cx) > lim || Math.abs(cy) > lim) {
                return false;
            }
            if (checkOccNear) {
                float cz = scratchRel.m02() * sx + scratchRel.m12() * sy + scratchRel.m22() + scratchRel.m32();
                if (cz < cw * TerrainSwOccluder.MAX_CLIPPED_Z) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isVisibleSectionsUnchanged(
        DrawState st, ObjectArrayList<SectionRenderDispatcher.RenderSection> visList, long visEpoch
    ) {
        int n = visList.size();
        if (n != st.cachedVisSize) {
            return false;
        }
        Object[] cur = visList.elements();
        Object[] prev = st.cachedVisSecs;
        for (int i = 0; i < n; i++) {
            if (cur[i] != prev[i]) {
                return false;
            }
        }
        st.cachedVisEpoch = visEpoch;
        st.cachedVisSnapEpoch = visEpoch;
        st.cachedVisSnapRef = visList;
        return true;
    }

    private static boolean isFogCacheMatch(DrawState st) {
        if (st.cachedUseFogCull != st.curUseFogCull) {
            return false;
        }
        if (!st.curUseFogCull) {
            return true;
        }
        if (st.cachedFogRdEnd != st.curFogRdEnd
            || st.cachedFogEnvEnd != st.curFogEnvEnd
            || st.cachedCloudsActive != st.curCloudsActive) {
            return false;
        }
        return !st.curCloudsActive
            || (st.cachedCloudHeight == st.curCloudHeight
                && st.cachedCloudCullDist == st.curCloudCullDist);
    }

    private static ChunkSectionsToRender handleCacheHit(DrawState st) {
        Matrix4fc uboMat = st.curUboMat;
        int texW = st.curTexW;
        int texH = st.curTexH;
        if (st.cachedAnyFading && st.curNowMs != st.cachedFadeNowMs) {
            return updateFadeOnly(st, uboMat, texW, texH, st.curNowMs, st.curFadeDurationMs);
        }
        if (st.cachedMaxIndices > 0) {
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(st.cachedMaxIndices);
        }
        if (st.cachedTexW == texW && st.cachedTexH == texH && matrixEquals(uboMat, st.cachedModelView)) {
            statCacheHits++;
            return st.cachedResult;
        }
        // Only the 72 B TerrainUniform changed (e.g. rotation with frustum_tight/sw_occ disabled).
        GpuBufferSlice uboSlice = st.writeTerrainUbo(uboMat, texW, texH);
        st.cachedModelView.set(uboMat);
        st.cachedTexW = texW;
        st.cachedTexH = texH;
        st.cachedResult = new ChunkSectionsToRender.DrawIndirect(
            uboSlice, st.cachedDrawMap, st.cachedMaxIndices, st.cachedSectionInfoSlice
        );
        statCacheUboOnlyHits++;
        return st.cachedResult;
    }

    /**
     * Fade-only fast path: updates only the 4-byte {@code ChunkVisibility} float of still-fading
     * sections in {@code st.infoInts} and uploads only {@code ChunkSectionInfo} into the separate
     * fenced {@code fadeInfoRing}, keeping the cached {@code IndexedDraw} commands in
     * {@code drawDataRing} and {@code st.cachedDrawMap} untouched without copying or remapping.
     */
    private static ChunkSectionsToRender updateFadeOnly(
        DrawState st,
        Matrix4fc uboMat,
        int texW,
        int texH,
        long nowMs,
        long fadeDurationMs
    ) {
        boolean changed = refreshFadeVisibilities(st, nowMs, fadeDurationMs);
        if (st.cachedMaxIndices > 0) {
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(st.cachedMaxIndices);
        }
        boolean uboSame = st.cachedUboSlice != null && st.cachedTexW == texW && st.cachedTexH == texH
            && matrixEquals(uboMat, st.cachedModelView);
        if (!changed && uboSame) {
            statFadeUpdates++;
            return st.cachedResult;
        }
        if (changed) {
            int infoBytes = st.cachedInfoBytes;
            GpuBuffer infoBuf = st.uploadFadeInfo(infoBytes);
            st.cachedSectionInfoSlice = (infoBuf != null && infoBytes > 0)
                ? infoBuf.slice(0L, infoBytes) : null;
        }
        GpuBufferSlice uboSlice = uboSame ? st.cachedUboSlice : resolveTerrainUbo(st, uboMat, texW, texH);
        st.cachedResult = new ChunkSectionsToRender.DrawIndirect(
            uboSlice, st.cachedDrawMap, st.cachedMaxIndices, st.cachedSectionInfoSlice
        );
        statFadeUpdates++;
        return st.cachedResult;
    }

    private static boolean refreshFadeVisibilities(DrawState st, long nowMs, long fadeDurationMs) {
        int fc = st.fadeCount;
        int keep = 0;
        boolean changed = false;
        for (int i = 0; i < fc; i++) {
            SectionRenderDispatcher.RenderSection sec = st.fadeSecs[i];
            int infoIdx = st.fadeInfoIdx[i];
            float vis = sec != null ? sec.getVisibility(nowMs, fadeDurationMs) : 1.0f;
            int bits = Float.floatToRawIntBits(vis);
            int slot = infoIdx * 6 + 3;
            if (st.infoInts[slot] != bits) {
                st.infoInts[slot] = bits;
                changed = true;
            }
            if (vis < 1.0f && sec != null) {
                st.fadeSecs[keep] = sec;
                st.fadeInfoIdx[keep] = infoIdx;
                keep++;
            }
        }
        if (keep < fc) {
            Arrays.fill(st.fadeSecs, keep, fc, null);
        }
        st.fadeCount = keep;
        st.cachedAnyFading = keep > 0;
        st.cachedFadeNowMs = nowMs;
        // Once the last fading occluder reaches full opacity, rebuild once so sw_occ can use it.
        if (keep == 0 && st.cachedHadFadingOccluder) {
            st.cachedOccStale = true;
        }
        return changed;
    }

    /**
     * Zero-per-section-allocation draw-list rebuild split into compact helpers so C2 compiles each
     * stage independently without large OSR recompilations.
     */
    private static ChunkSectionsToRender rebuildDrawLists(DrawState st, LevelRenderer levelRenderer) {
        boolean timeRebuild = STATS_ENABLED || (st.curUseSwOcc && !DISABLE_SW_OCC_GATE);
        long t0 = timeRebuild ? System.nanoTime() : 0L;
        st.beginRebuild();
        SectionCullHook hook = sectionCullHook;
        if (canReuseSwOcc(st, hook)) {
            // Keep the exact frustum that built occ.zbuf so later uboOnlyHit checks stay sound.
            st.curReuseOcc = true;
            st.curPadFrustum = st.occPadded;
            st.scratchCullMvp.set(st.occMvp);
        } else if (st.curPadFrustum) {
            scaleMvpXy(st.scratchMvp, FRUSTUM_PAD_SCALE, st.scratchCullMvp);
        } else if (st.curUseFrustum || st.curUseSwOcc || hook != null) {
            st.scratchCullMvp.set(st.scratchMvp);
        }
        if (st.curUseFrustum || hook != null) {
            extractFrustumPlanes(st.scratchCullMvp, st.curZZeroToOne, st.frustumPlanes);
        }
        if (st.curDispatcher != null) {
            collectAndEmitLocked(st, levelRenderer, hook);
        } else {
            st.snapshotVisibleSections(null, 0);
        }
        long tCpu = timeRebuild ? System.nanoTime() : 0L;
        if (timeRebuild) {
            long baseNs = Math.max(1_000L, Math.min(20_000_000L, (tCpu - t0) - st.curOccNs));
            long ema = st.emaBaseRebuildNs;
            st.emaBaseRebuildNs = ema == 0L ? baseNs : ema + ((baseNs - ema) >> 3);
        }
        ChunkSectionsToRender.DrawIndirect result = uploadAndBuildResult(st);
        publishAnimatedSprites(st);
        commitCacheState(st, hook, result);
        recordRebuildStats(st, t0, tCpu);
        return result;
    }

    private static void collectAndEmitLocked(
        DrawState st, LevelRenderer levelRenderer, SectionCullHook hook
    ) {
        SectionRenderDispatcher dispatcher = st.curDispatcher;
        dispatcher.lock();
        try {
            // Read epochs under copyLock so concurrent worker updates after unlock invalidate next frame.
            st.curVisEpoch = visibleSectionsEpoch;
            st.curMeshEpoch = meshUploadEpoch;
            st.curDirtyEpoch = dirtyMutationEpoch;
            st.curOccInvEpoch = occInvalidateEpoch;

            collectCandidates(st, dispatcher, levelRenderer.visibleSections());
            if (hook != null && st.curCandCount > 0) {
                applyCullHook(st, hook);
            }
            int opaqueCount = st.opaqueCount;
            if (!DISABLE_FTB_SORT && opaqueCount > 1 && st.curOpaqueDescents > 0) {
                sortOpaqueKeys(st.opaqueSortKeys, opaqueCount, st.curOpaqueDescents);
            }
            if (st.curUseSwOcc && st.curCandCount > 0) {
                runSwOcclusion(st, hook);
            }
            collectAnimatedSprites(st);
            emitOpaqueCandidates(st);
            emitTranslucentCandidates(st);

            int candCount = st.curCandCount;
            if (candCount > 0) {
                Arrays.fill(st.candMeta, 0, candCount, null);
                if (st.curAnyFading) {
                    Arrays.fill(st.candSec, 0, candCount, null);
                }
            }
        } finally {
            dispatcher.unlock();
        }
    }

    private static void collectCandidates(
        DrawState st,
        SectionRenderDispatcher dispatcher,
        ObjectArrayList<SectionRenderDispatcher.RenderSection> visList
    ) {
        int visSize = visList.size();
        Object[] visElems = visList.elements();
        st.curVisited = visSize;
        st.ensureCandidateCapacity(visSize);
        st.snapshotVisibleSectionsIfChanged(visList, visElems, visSize, st.curVisEpoch);
        if (st.curUseFrustum && visSize >= MACRO_COL_MIN_VIS) {
            Minecraft mc = Minecraft.getInstance();
            ClientLevel lvl = mc != null ? mc.level : null;
            if (lvl != null) {
                int minY = lvl.getMinY();
                st.beginMacroColPass(minY, minY + lvl.getHeight());
            } else {
                st.curMacroFrustum = false;
            }
        } else {
            st.curMacroFrustum = false;
        }
        boolean useSwOcc = st.curUseSwOcc;
        for (int i = 0; i < visSize; i++) {
            SectionRenderDispatcher.RenderSection sec =
                (SectionRenderDispatcher.RenderSection) visElems[i];
            SectionMesh rawMesh = sec.getSectionMesh();
            if (rawMesh instanceof CompiledSectionMesh csm) {
                visitCompiledSection(st, dispatcher, sec, csm);
            } else if (rawMesh == CompiledSectionMesh.UNCOMPILED) {
                st.curAnyUncompiled = true;
            } else if (useSwOcc && rawMesh == CompiledSectionMesh.EMPTY
                && isAllOpaqueSection(sec.getSectionNode())) {
                BlockPos o = sec.getRenderOrigin();
                st.pushEmptyOccluder(o.getX(), o.getY(), o.getZ());
            }
        }
    }

    private static void visitCompiledSection(
        DrawState st,
        SectionRenderDispatcher dispatcher,
        SectionRenderDispatcher.RenderSection sec,
        CompiledSectionMesh csm
    ) {
        MeshMeta meta = getOrInitMeshMeta(dispatcher, csm);
        if (meta == null) {
            return;
        }
        if (meta.layerMask == 0) {
            if (st.curUseSwOcc && meta.isAllOpaque()) {
                BlockPos o = sec.getRenderOrigin();
                st.pushEmptyOccluder(o.getX(), o.getY(), o.getZ());
            }
            return;
        }
        st.curNonEmpty++;
        BlockPos origin = sec.getRenderOrigin();
        int ox = origin.getX();
        int oy = origin.getY();
        int oz = origin.getZ();
        float relX = (float) (ox - st.curCamX);
        float relY = (float) (oy - st.curCamY);
        float relZ = (float) (oz - st.curCamZ);
        float bMinX = relX + meta.minX;
        float bMinY = relY + meta.minY;
        float bMinZ = relZ + meta.minZ;
        float bMaxX = relX + meta.maxX;
        float bMaxY = relY + meta.maxY;
        float bMaxZ = relZ + meta.maxZ;
        if (st.curUseFrustum) {
            if (st.curMacroFrustum
                && meta.minX >= -MACRO_COL_SEC_PAD && meta.maxX <= 16.0f + MACRO_COL_SEC_PAD
                && meta.minZ >= -MACRO_COL_SEC_PAD && meta.maxZ <= 16.0f + MACRO_COL_SEC_PAD
                && oy + meta.minY >= st.curMacroSecMinY && oy + meta.maxY <= st.curMacroSecMaxY
                && ox >= -MACRO_COL_COORD_LIMIT && ox <= MACRO_COL_COORD_LIMIT
                && oz >= -MACRO_COL_COORD_LIMIT && oz <= MACRO_COL_COORD_LIMIT) {
                int mc = classifyMacroColumn(st, ox, oz);
                if (mc == MACRO_COL_OUTSIDE) {
                    st.curFrustumCulled++;
                    return;
                }
                if (mc == MACRO_COL_PARTIAL
                    && isFrustumCulled(st, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ)) {
                    return;
                }
            } else if (isFrustumCulled(st, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ)) {
                return;
            }
        }
        if (st.curUseFogCull) {
            float lim = st.curFogInnerBox;
            if ((bMinX >= lim || bMaxX <= -lim
                || bMinZ >= lim || bMaxZ <= -lim
                || bMinY >= lim || bMaxY <= -lim)
                && isFogCulled(st, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, oy + meta.maxY)) {
                return;
            }
        }
        recordCandidate(st, sec, meta, ox, oy, oz, relX, relY, relZ);
    }

    /**
     * Classifies the {@code 4x4}-chunk ({@code 64x64}-block) macro-column containing {@code (ox, oz)}
     * against {@code st.frustumPlanes} using a single-pass, zero-allocation direct-mapped cache.
     *
     * <p>Returns {@link #MACRO_COL_OUTSIDE}, {@link #MACRO_COL_INSIDE}, or {@link #MACRO_COL_PARTIAL}.
     * On {@link #MACRO_COL_OUTSIDE}, {@code st.curMinCullSlack} and {@code st.curNearFarCulled} are
     * updated conservatively from the enclosing macro-column box on the first miss.
     */
    static int classifyMacroColumn(DrawState st, int ox, int oz) {
        int mx = ox & ~63;
        int mz = oz & ~63;
        long key44 = (((long) (mx >> 6) & 0x3FFFFFL) << 22) | ((long) (mz >> 6) & 0x3FFFFFL);
        long tag = (key44 << 20) | ((long) st.macroColStamp << 2);
        int h = (int) (key44 ^ (key44 >>> 22)) * 0x9E3779B9;
        int slot = (h ^ (h >>> 16)) & MACRO_COL_SLOT_MASK;
        long entry = st.macroColTable[slot];
        if ((entry & ~3L) == tag) {
            return (int) (entry & 3L);
        }
        float minX = (float) (mx - st.curCamX) - MACRO_COL_BOX_PAD;
        float maxX = (float) ((mx + 64) - st.curCamX) + MACRO_COL_BOX_PAD;
        float minY = st.curMacroRelMinY;
        float maxY = st.curMacroRelMaxY;
        float minZ = (float) (mz - st.curCamZ) - MACRO_COL_BOX_PAD;
        float maxZ = (float) ((mz + 64) - st.curCamZ) + MACRO_COL_BOX_PAD;
        int state = classifyAabbAgainstFrustum(
            st.frustumPlanes, st.curPadFrustum ? 16 : 24,
            minX, minY, minZ, maxX, maxY, maxZ, st);
        st.macroColTable[slot] = tag | state;
        return state;
    }

    /**
     * Pure AABB-vs-frustum 3-way classifier. Updates {@code st.curMinCullSlack} and
     * {@code st.curNearFarCulled} conservatively when returning {@link #MACRO_COL_OUTSIDE}.
     */
    static int classifyAabbAgainstFrustum(
        float[] planes, int limit,
        float minX, float minY, float minZ,
        float maxX, float maxY, float maxZ,
        DrawState st
    ) {
        boolean allInside = true;
        for (int off = 0; off < limit; off += 4) {
            float a = planes[off], b = planes[off + 1], c = planes[off + 2], d = planes[off + 3];
            float px, nx;
            if (a >= 0.0f) { px = maxX; nx = minX; } else { px = minX; nx = maxX; }
            float py, ny;
            if (b >= 0.0f) { py = maxY; ny = minY; } else { py = minY; ny = maxY; }
            float pz, nz;
            if (c >= 0.0f) { pz = maxZ; nz = minZ; } else { pz = minZ; nz = maxZ; }
            float pDist = a * px + b * py + c * pz + d;
            if (pDist < 0.0f) {
                if (st != null) {
                    st.curMinCullSlack = Math.min(st.curMinCullSlack, -pDist);
                    if (off >= 16) {
                        st.curNearFarCulled = true;
                    }
                }
                return MACRO_COL_OUTSIDE;
            }
            if (allInside && (a * nx + b * ny + c * nz + d) < 0.0f) {
                allInside = false;
            }
        }
        return allInside ? MACRO_COL_INSIDE : MACRO_COL_PARTIAL;
    }

    private static boolean isFrustumCulled(
        DrawState st, float minX, float minY, float minZ, float maxX, float maxY, float maxZ
    ) {
        float[] p = st.frustumPlanes;
        // On padded rotation frustums, test only the 4 side planes so near/far never block reuse.
        int limit = st.curPadFrustum ? 16 : 24;
        for (int off = 0; off < limit; off += 4) {
            float a = p[off], b = p[off + 1], c = p[off + 2];
            float px = a >= 0.0f ? maxX : minX;
            float py = b >= 0.0f ? maxY : minY;
            float pz = c >= 0.0f ? maxZ : minZ;
            float dist = a * px + b * py + c * pz + p[off + 3];
            if (dist < 0.0f) {
                st.curFrustumCulled++;
                st.curMinCullSlack = Math.min(st.curMinCullSlack, -dist);
                if (off >= 16) {
                    st.curNearFarCulled = true;
                }
                return true;
            }
        }
        return false;
    }

    private static boolean isFogCulled(
        DrawState st,
        float bMinX, float bMinY, float bMinZ,
        float bMaxX, float bMaxY, float bMaxZ,
        double secMaxY
    ) {
        float dx = Math.max(0.0f, Math.max(bMinX, -bMaxX));
        float dy = Math.max(0.0f, Math.max(bMinY, -bMaxY));
        float dz = Math.max(0.0f, Math.max(bMinZ, -bMaxZ));
        float distXZSq = dx * dx + dz * dz;
        boolean cylFogged = distXZSq >= st.curFogRdEndSq || dy >= st.curFogRdEnd;
        if (!cylFogged && (distXZSq + dy * dy) < st.curFogEnvEndSq) {
            return false;
        }
        boolean usedCloudRay = false;
        if (st.curCloudsActive) {
            if (!isCloudSafeForFogCull(st, distXZSq, secMaxY)) {
                return false;
            }
            usedCloudRay = true;
        }
        st.curFogCulled++;
        if (usedCloudRay) {
            st.curMinCullSlack = 0.0;
        } else {
            float slack = cylFogged
                ? Math.max(0.0f, Math.max((float) Math.sqrt(distXZSq), dy) - st.curFogRdEnd)
                : Math.max(0.0f, (float) Math.sqrt(distXZSq + dy * dy) - st.curFogEnvEnd);
            st.curMinCullSlack = Math.min(st.curMinCullSlack, slack);
        }
        return true;
    }

    private static boolean isCloudSafeForFogCull(DrawState st, float distXZSq, double secMaxY) {
        double camY = st.curCamY;
        double cloudBottom = st.curCloudHeight - 1.0;
        if (camY < cloudBottom && secMaxY <= camY) {
            return true;
        }
        float distXZ = (float) Math.sqrt(distXZSq);
        float cullDist = st.curCloudCullDist;
        if (distXZ >= cullDist) {
            return true;
        }
        return camY < cloudBottom && secMaxY < cloudBottom
            && distXZ * (cloudBottom - camY) >= cullDist * (secMaxY - camY);
    }

    private static void recordCandidate(
        DrawState st,
        SectionRenderDispatcher.RenderSection sec,
        MeshMeta meta,
        int ox, int oy, int oz,
        float relX, float relY, float relZ
    ) {
        long fadeMs = st.curFadeDurationMs;
        float vis = fadeMs > 0L ? sec.getVisibility(st.curNowMs, fadeMs) : 1.0f;
        boolean fading = vis < 1.0f;
        st.curAnyFading |= fading;
        int ci = st.curCandCount++;
        st.candMeta[ci] = meta;
        st.curAnyAnimated |= meta.animatedSprites != null;
        if (fading) {
            st.candSec[ci] = sec;
        }
        st.candOx[ci] = ox;
        st.candOy[ci] = oy;
        st.candOz[ci] = oz;
        st.candVis[ci] = vis;
        if ((meta.layerMask & 0x3) != 0) {
            long key = ci & 0xFFFFFFFFL;
            if (!DISABLE_FTB_SORT) {
                float cx = relX + 8.0f;
                float cy = relY + 8.0f;
                float cz = relZ + 8.0f;
                float distSq = Math.max(0.0f, cx * cx + cy * cy + cz * cz);
                key |= ((long) Float.floatToRawIntBits(distSq) << 32);
                if (st.opaqueCount > 0 && key < st.curPrevOpaqueKey) {
                    st.curOpaqueDescents++;
                }
                st.curPrevOpaqueKey = key;
            }
            st.opaqueSortKeys[st.opaqueCount++] = key;
        }
        if ((meta.layerMask & 0x4) != 0) {
            st.transIndices[st.curTransCount++] = ci;
        }
    }

    private static void applyCullHook(DrawState st, SectionCullHook hook) {
        int candCount = st.curCandCount;
        st.ensureHookCapacity(candCount);
        for (int ci = 0; ci < candCount; ci++) {
            int p = ci * 3;
            st.hookOrigins[p] = st.candOx[ci];
            st.hookOrigins[p + 1] = st.candOy[ci];
            st.hookOrigins[p + 2] = st.candOz[ci];
            st.hookKeep[ci] = 1;
        }
        boolean applied = hook.cull(
            candCount, st.hookOrigins, st.frustumPlanes,
            st.curCamX, st.curCamY, st.curCamZ, st.hookKeep);
        if (applied) {
            st.curHasKeepMask = true;
            st.curMinCullSlack = 0.0;
            int culled = 0;
            for (int ci = 0; ci < candCount; ci++) {
                if (st.hookKeep[ci] == 0) {
                    culled++;
                }
            }
            st.curHookCulled = culled;
        }
    }

    private static void updateFrameTimingAndMotion(DrawState st) {
        if (st.curUseSwOcc && !DISABLE_SW_OCC_GATE) {
            long nowNs = System.nanoTime();
            long prevNs = st.lastPrepareNs;
            st.lastPrepareNs = nowNs;
            if (prevNs != 0L) {
                long dt = Math.max(MIN_FRAME_EMA_NS, Math.min(MAX_FRAME_EMA_NS, nowNs - prevNs));
                long ema = st.emaFrameNs;
                if (ema == 0L) {
                    st.emaFrameNs = dt;
                } else {
                    // Cap upward step so a single hitch does not flip sw_occ on mid-spike.
                    long capped = Math.min(dt, ema << 1);
                    st.emaFrameNs = ema + ((capped - ema) >> 4);
                }
            }
        }
        boolean hasMvp = st.curUseFrustum || st.curUseSwOcc;
        if (!st.hasPrevCam) {
            st.hasPrevCam = true;
            st.staticCamFrames = 2;
            st.lastMotionTranslated = false;
            st.curTranslating = false;
        } else {
            boolean camMoved = st.curCamX != st.prevCamX
                || st.curCamY != st.prevCamY
                || st.curCamZ != st.prevCamZ;
            boolean mvpMoved = hasMvp && !matrixEquals(st.scratchMvp, st.prevMvp);
            if (camMoved) {
                st.staticCamFrames = 0;
                st.lastMotionTranslated = true;
                st.curTranslating = true;
            } else if (mvpMoved) {
                st.staticCamFrames = 0;
                st.lastMotionTranslated = false;
                st.curTranslating = false;
            } else {
                if (st.staticCamFrames < 1_000_000) {
                    st.staticCamFrames++;
                }
                st.curTranslating = st.staticCamFrames < 2 && st.lastMotionTranslated;
            }
        }
        st.prevCamX = st.curCamX;
        st.prevCamY = st.curCamY;
        st.prevCamZ = st.curCamZ;
        if (hasMvp) {
            st.prevMvp.set(st.scratchMvp);
        }
    }

    /**
     * Returns {@code true} when {@code st.swOcc}'s existing reverse-Z depth buffer can be reused
     * without re-rasterizing: no existing occluder could have shrunk/vanished, camera pinhole is
     * identical, and the current frustum equals or lies strictly inside {@code st.occMvp}.
     */
    private static boolean canReuseSwOcc(DrawState st, SectionCullHook hook) {
        if (!st.curUseSwOcc || st.curForceFreshOcc || !st.occValid
            || hook != null || st.occCullHook != null
            || st.curDispatcher != st.occDispatcher
            || occInvalidateEpoch != st.occInvEpoch
            || st.curCamX != st.occCamX || st.curCamY != st.occCamY || st.curCamZ != st.occCamZ
            || st.curFadeDurationMs != st.occFadeDurationMs
            || st.curUseFogCull != st.occUseFogCull
            || (st.curUseFogCull && (st.curFogRdEnd != st.occFogRdEnd
                || st.curFogEnvEnd != st.occFogEnvEnd
                || st.curCloudsActive != st.occCloudsActive))) {
            return false;
        }
        if (st.staticCamFrames >= STATIC_UNPAD_FRAMES
            && (st.occPadded || st.occStaleUploads >= OCC_STATIC_STALE_REFRESH)) {
            return false;
        }
        if (matrixEquals(st.scratchMvp, st.occMvp)) {
            return true;
        }
        return st.occPadded && !st.occNearFarCulled
            && st.occEyeAtOrigin && st.curEyeAtOrigin && st.curZZeroToOne
            && isFrustumInsidePadded(st.occMvp, st.scratchMvp, st.scratchInvMvp, st.scratchRelMvp, true);
    }

    private static boolean shouldRunFreshSwOcc(DrawState st) {
        if (DISABLE_SW_OCC_GATE || !st.cacheValid || st.curForceFreshOcc || st.staticCamFrames >= 2) {
            return true;
        }
        long frameNs = st.emaFrameNs;
        if (frameNs <= 0L) {
            return true;
        }
        long occNs = st.emaSwOccNs > 0L ? st.emaSwOccNs : DEFAULT_SW_OCC_EST_NS;
        if (st.curTranslating) {
            // Running sw_occ while translating zeroes minCullSlack and forces a full rebuild next frame.
            return (occNs + st.emaBaseRebuildNs) * 8L <= frameNs;
        }
        // Pure rotation amortizes a padded zbuf across many uboHits and additive-upload reuses,
        // so allow up to 1.0x frame time when padded (0.33x when unpadded).
        long rotBudget = st.curPadFrustum ? frameNs : frameNs / 3L;
        if (occNs <= rotBudget) {
            st.rotOccSkipStreak = 0;
            return true;
        }
        // Rare probe during pure rotation in case C2 finished compiling TerrainSwOccluder after settle.
        if (occNs <= frameNs * 4L && ++st.rotOccSkipStreak >= 64) {
            st.rotOccSkipStreak = 0;
            return true;
        }
        return false;
    }

    private static void runSwOcclusion(DrawState st, SectionCullHook hook) {
        TerrainSwOccluder occ = st.swOcc;
        if (st.curReuseOcc && tryReuseSwOcclusion(st, occ)) {
            return;
        }
        if (!shouldRunFreshSwOcc(st)) {
            statOccSkips++;
            st.curSwOccSkipped = true;
            return;
        }
        long t0 = System.nanoTime();
        st.occValid = false;
        st.extendedBelowCount = 0;
        st.curUsedBelowExtend = false;
        st.curUsedChunkBelow = false;
        if (!occ.begin(st.scratchCullMvp, st.curCamX, st.curCamY, st.curCamZ)) {
            return;
        }
        feedSwOccluders(st, occ);
        int boxes = occ.buildAndRasterize();
        long dt = System.nanoTime() - t0;
        st.curOccNs = dt;
        st.curOccBoxes = boxes;
        recordSwOccTiming(st, dt);
        commitOccCache(st, hook, boxes);
        if (occ.hasOccluders()) {
            testSwOcclusionCandidates(st, occ);
        }
    }

    private static boolean tryReuseSwOcclusion(DrawState st, TerrainSwOccluder occ) {
        if (st.curOccInvEpoch != st.occInvEpoch) {
            return false;
        }
        if (st.occUsedChunkBelow && (st.curAnyUncompiled || st.curAnyFading)) {
            return false;
        }
        if (st.occUsedBelowExtend && st.occDirtyEpoch != st.curDirtyEpoch
            && !revalidateExtendedBelow(st, st.curDirtyEpoch)) {
            return false;
        }
        if (st.curMeshEpoch != st.occMeshEpoch) {
            st.occStaleUploads++;
        }
        st.curOccStale = st.occStaleUploads > 0 || (st.occHadFadingOccluder && !st.curAnyFading);
        st.curHadFadingOccluder = st.occHadFadingOccluder;
        st.curUsedBelowExtend = st.occUsedBelowExtend;
        st.curOccBoxes = st.occBoxes;
        statOccReuses++;
        if (occ.hasOccluders()) {
            testSwOcclusionCandidates(st, occ);
        }
        return true;
    }

    private static void recordSwOccTiming(DrawState st, long dt) {
        statOccRuns++;
        statOccNanos += Math.max(0L, dt);
        long clamped = Math.max(1_000L, Math.min(20_000_000L, dt));
        long ema = st.emaSwOccNs;
        if (ema == 0L) {
            st.emaSwOccNs = clamped;
        } else {
            // Decay cold-JIT/GC outliers quickly; stay symmetric (1/4) in steady state.
            int shift = (clamped << 1) < ema ? 1 : 2;
            st.emaSwOccNs = ema + ((clamped - ema) >> shift);
        }
    }

    private static void commitOccCache(DrawState st, SectionCullHook hook, int boxes) {
        st.occValid = true;
        st.occDispatcher = st.curDispatcher;
        st.occCullHook = hook;
        st.occInvEpoch = st.curOccInvEpoch;
        st.occMeshEpoch = st.curMeshEpoch;
        st.occDirtyEpoch = st.curDirtyEpoch;
        st.occCamX = st.curCamX;
        st.occCamY = st.curCamY;
        st.occCamZ = st.curCamZ;
        st.occFadeDurationMs = st.curFadeDurationMs;
        st.occUseFogCull = st.curUseFogCull;
        st.occCloudsActive = st.curCloudsActive;
        st.occFogRdEnd = st.curFogRdEnd;
        st.occFogEnvEnd = st.curFogEnvEnd;
        st.occMvp.set(st.scratchCullMvp);
        st.occPadded = st.curPadFrustum;
        st.occEyeAtOrigin = st.curEyeAtOrigin;
        st.occNearFarCulled = st.curNearFarCulled;
        st.occUsedBelowExtend = st.curUsedBelowExtend;
        st.occUsedChunkBelow = st.curUsedChunkBelow;
        st.occHadFadingOccluder = st.curHadFadingOccluder;
        st.occBoxes = boxes;
        st.occStaleUploads = 0;
        st.curOccStale = false;
    }

    private static void feedSwOccluders(DrawState st, TerrainSwOccluder occ) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc != null ? mc.level : null;
        int emptyN = st.emptyOccCount;
        int[] eXyz = st.emptyOccXyz;
        for (int i = 0; i < emptyN; i++) {
            int p = i * 3;
            int ox = eXyz[p], oy = eXyz[p + 1], oz = eXyz[p + 2];
            if (level == null || isChunkSectionAllOpaque(level, ox >> 4, oy >> 4, oz >> 4)) {
                if (level != null) {
                    st.pushExtendedBelow(SectionPos.asLong(ox >> 4, oy >> 4, oz >> 4));
                }
                occ.addFullSection(ox, oy, oz);
            }
        }
        boolean canExtendBelow = level != null && !st.curAnyUncompiled && !st.curAnyFading;
        boolean hasMask = st.curHasKeepMask;
        byte[] keep = st.hookKeep;
        int candCount = st.curCandCount;
        for (int ci = 0; ci < candCount; ci++) {
            if (hasMask && keep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            if (meta.occMask == 0) {
                continue;
            }
            if (st.candVis[ci] < 1.0f) {
                st.curHadFadingOccluder = true;
                continue;
            }
            LayerMeta solid = meta.solid;
            if (solid != null && !solid.ready) {
                continue;
            }
            int ox = st.candOx[ci], oy = st.candOy[ci], oz = st.candOz[ci];
            int extendDown = (canExtendBelow && meta.occTouchesBottom)
                ? computeBelowExtend(st, level, ox >> 4, oy >> 4, oz >> 4) : 0;
            occ.addSection(ox, oy, oz, meta.occMask, meta.occLo, meta.occHi, extendDown);
        }
    }

    private static void testSwOcclusionCandidates(DrawState st, TerrainSwOccluder occ) {
        int candCount = st.curCandCount;
        double camX = st.curCamX, camY = st.curCamY, camZ = st.curCamZ;
        boolean hasMask = st.curHasKeepMask;
        for (int ci = 0; ci < candCount; ci++) {
            if (hasMask && st.hookKeep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            float rx = (float) (st.candOx[ci] - camX);
            float ry = (float) (st.candOy[ci] - camY);
            float rz = (float) (st.candOz[ci] - camZ);
            if (!occ.isOccluded(rx + meta.minX, ry + meta.minY, rz + meta.minZ,
                rx + meta.maxX, ry + meta.maxY, rz + meta.maxZ)) {
                continue;
            }
            if (!hasMask) {
                st.ensureHookCapacity(candCount);
                Arrays.fill(st.hookKeep, 0, candCount, (byte) 1);
                hasMask = true;
                st.curHasKeepMask = true;
            }
            st.hookKeep[ci] = 0;
            st.curOccCulled++;
            st.curOccQuads += meta.totalFaces();
        }
        if (st.curOccCulled > 0) {
            st.curMinCullSlack = 0.0;
        }
    }

    private static int computeBelowExtend(DrawState st, ClientLevel level, int sx, int sy, int sz) {
        if (!isChunkSectionAllOpaque(level, sx, sy - 1, sz)) {
            return 0;
        }
        st.curUsedChunkBelow = true;
        st.pushExtendedBelow(SectionPos.asLong(sx, sy - 1, sz));
        if (isChunkSectionAllOpaque(level, sx, sy - 2, sz)) {
            st.pushExtendedBelow(SectionPos.asLong(sx, sy - 2, sz));
            return 32;
        }
        return 16;
    }

    private static boolean isChunkSectionAllOpaque(ClientLevel level, int sx, int sy, int sz) {
        int minSy = level.getMinSectionY();
        if (sy < minSy || sy > level.getMaxSectionY()) {
            return false;
        }
        LevelChunk chunk = level.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false);
        // Bail conservatively on cold-spilled chunks so sw_occ never faults mmap sections on the Render thread.
        if (chunk == null || ColdChunkStore.isSpilled(chunk)) {
            return false;
        }
        LevelChunkSection sec = chunk.getSection(sy - minSy);
        return sec != null && !sec.hasOnlyAir() && !sec.maybeHas(NOT_STRICTLY_OPAQUE);
    }

    static void collectAnimatedSprites(DrawState st) {
        if (!st.curAnyAnimated) {
            return;
        }
        int candCount = st.curCandCount;
        boolean hasMask = st.curHasKeepMask;
        byte[] keep = st.hookKeep;
        int stamp = st.nextAnimStamp();
        int gen = st.animIdGen;
        int[] seen = st.animSeenStamp;
        long seenMask = 0L;
        for (int ci = 0; ci < candCount; ci++) {
            if (hasMask && keep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            SpriteContents[] anim = meta.animatedSprites;
            if (anim == null) {
                continue;
            }
            long m = meta.animIdGen == gen ? meta.animSpriteMask : 0L;
            if (m != 0L && m != -1L && (m & ~seenMask) == 0L) {
                continue;
            }
            int[] ids = meta.animSpriteIds;
            if (ids == null || meta.animIdGen != gen) {
                ids = st.assignAnimIds(meta, anim);
                seen = st.animSeenStamp;
                m = meta.animSpriteMask;
            }
            if (m != -1L) {
                seenMask |= m;
            }
            for (int j = 0, n = ids.length; j < n; j++) {
                int id = ids[j];
                if (seen[id] != stamp) {
                    seen[id] = stamp;
                    st.pushAnimSprite(anim[j], id);
                }
            }
        }
    }

    private static void emitOpaqueCandidates(DrawState st) {
        int opaqueCount = st.opaqueCount;
        boolean hasMask = st.curHasKeepMask;
        byte[] keep = st.hookKeep;
        for (int oi = 0; oi < opaqueCount; oi++) {
            int ci = (int) st.opaqueSortKeys[oi];
            if (hasMask && keep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            boolean e0 = emitOpaqueLayer(st, ci, LAYER_SOLID, meta.solid);
            boolean e1 = emitOpaqueLayer(st, ci, LAYER_CUTOUT, meta.cutout);
            if (e0 || e1) {
                st.curSectionsDrawn++;
            }
        }
    }

    private static boolean emitOpaqueLayer(DrawState st, int ci, int ord, LayerMeta lm) {
        if (lm == null || !lm.ready || lm.indexCount <= 0) {
            return false;
        }
        int fc = lm.faceCount;
        st.curQuadsTotal += fc;
        BucketData bd = (!DISABLE_FACE_BUCKETS && !lm.hasCustomIndexBuffer) ? lm.buckets : null;
        if (bd == null) {
            st.curQuadsUnbucketed += fc;
            emitUnbucketedLayer(st, ci, ord, lm, false);
            return true;
        }
        st.curQuadsUnassigned += bd.unassignedCount();
        int ox = st.candOx[ci], oy = st.candOy[ci], oz = st.candOz[ci];
        int visMask = computeBucketVisMask(st, bd, ox, oy, oz);
        if (visMask == 0) {
            st.curQuadsCulled += fc;
            return false;
        }
        float vis = st.candVis[ci];
        int infoIdx = st.pushSectionInfo(ox, oy, oz, vis, lm.vertexTexelOffset, lm.bakedTexelOffset);
        if (vis < 1.0f) {
            st.recordFading(infoIdx, st.candSec[ci]);
        }
        GroupBuilder gb = st.findOrAddOpaqueGroup(ord, lm.vertexBuffer, lm.vbHash);
        int drawn = emitBucketRuns(st, gb, bd, visMask, infoIdx, ox, oy, oz);
        st.curQuadsDrawn += drawn;
        st.curQuadsCulled += (fc - drawn);
        return drawn > 0;
    }

    /**
     * Scalar 7-bucket visibility mask and exact camera-validity box update.
     * Empty buckets store {@code -Inf} (neg) or {@code +Inf} (pos), making them exact no-ops
     * while avoiding {@code Double.doubleToRawLongBits}/{@code longBitsToDouble} cross-domain
     * moves and per-axis array stores on every visible section.
     */
    static int computeBucketVisMask(DrawState st, BucketData bd, int ox, int oy, int oz) {
        double eps = st.curBucketEps;
        double camX = st.curCamX;
        double camY = st.curCamY;
        double camZ = st.curCamZ;
        int mask = 0;

        double t = ox + bd.maxNegX + eps;
        if (camX < t) {
            mask |= (1 << BUCKET_NEG_X);
            if (t < st.curValidMaxX) st.curValidMaxX = t;
        } else if (t > st.curValidMinX) {
            st.curValidMinX = t;
        }
        t = ox + bd.minPosX - eps;
        if (camX > t) {
            mask |= (1 << BUCKET_POS_X);
            if (t > st.curValidMinX) st.curValidMinX = t;
        } else if (t < st.curValidMaxX) {
            st.curValidMaxX = t;
        }

        t = oy + bd.maxNegY + eps;
        if (camY < t) {
            mask |= (1 << BUCKET_NEG_Y);
            if (t < st.curValidMaxY) st.curValidMaxY = t;
        } else if (t > st.curValidMinY) {
            st.curValidMinY = t;
        }
        t = oy + bd.minPosY - eps;
        if (camY > t) {
            mask |= (1 << BUCKET_POS_Y);
            if (t > st.curValidMinY) st.curValidMinY = t;
        } else if (t < st.curValidMaxY) {
            st.curValidMaxY = t;
        }

        t = oz + bd.maxNegZ + eps;
        if (camZ < t) {
            mask |= (1 << BUCKET_NEG_Z);
            if (t < st.curValidMaxZ) st.curValidMaxZ = t;
        } else if (t > st.curValidMinZ) {
            st.curValidMinZ = t;
        }
        t = oz + bd.minPosZ - eps;
        if (camZ > t) {
            mask |= (1 << BUCKET_POS_Z);
            if (t > st.curValidMinZ) st.curValidMinZ = t;
        } else if (t < st.curValidMaxZ) {
            st.curValidMaxZ = t;
        }

        if (bd.unassignedCount() > 0) {
            mask |= (1 << BUCKET_UNASSIGNED);
        }
        return mask;
    }

    static int emitBucketRuns(
        DrawState st, GroupBuilder gb, BucketData bd, int visMask, int infoIdx,
        int ox, int oy, int oz
    ) {
        char[] slabs = bd.slabStarts;
        if (slabs != null) {
            double eps = st.curBucketEps;
            double camX = st.curCamX;
            double camY = st.curCamY;
            double camZ = st.curCamZ;
            boolean anyStraddle = (camX > ox - eps && camX < ox + 16.0 + eps)
                || (camY > oy - eps && camY < oy + 16.0 + eps)
                || (camZ > oz - eps && camZ < oz + 16.0 + eps);
            if (!anyStraddle) {
                slabs = null;
            }
        }
        // Non-straddling (slabs == null) emits at most 4 runs from 7 buckets; straddling
        // slab trimming can split adjacent buckets into up to 5 runs (bounded by BUCKET_COUNT).
        gb.ensureSpace(slabs != null ? BUCKET_COUNT : 4);
        int[] cmds = gb.cmds;
        int cmdCount = gb.cmdCount;
        int runStart = -1;
        int runEnd = -1;
        int layerDrawn = 0;
        int nextStart = 0;
        for (int p = 0; p < BUCKET_COUNT; p++) {
            int bs = nextStart;
            int be = bd.physEnd(p);
            nextStart = be;
            int b = EMIT_ORDER[p];
            if (bs == be || (visMask & (1 << b)) == 0) {
                continue;
            }
            if (slabs != null && b < 6) {
                long span = trimBucketSlabs(st, slabs, b, bs, be, ox, oy, oz);
                bs = (int) span;
                be = (int) (span >>> 32);
                if (bs >= be) {
                    continue;
                }
            }
            layerDrawn += (be - bs);
            if (runStart < 0) {
                runStart = bs;
            } else if (bs != runEnd) {
                int pos = cmdCount * INDIRECT_CMD_INTS;
                cmds[pos] = (runEnd - runStart) * 6;
                cmds[pos + 1] = 1;
                cmds[pos + 2] = runStart * 6;
                cmds[pos + 3] = 0;
                cmds[pos + 4] = infoIdx;
                cmdCount++;
                runStart = bs;
            }
            runEnd = be;
        }
        if (runStart >= 0) {
            int endIdx = runEnd * 6;
            int pos = cmdCount * INDIRECT_CMD_INTS;
            cmds[pos] = (runEnd - runStart) * 6;
            cmds[pos + 1] = 1;
            cmds[pos + 2] = runStart * 6;
            cmds[pos + 3] = 0;
            cmds[pos + 4] = infoIdx;
            cmdCount++;
            st.curMaxIndices = Math.max(st.curMaxIndices, endIdx);
        }
        gb.cmdCount = cmdCount;
        return layerDrawn;
    }

    /**
     * Trims a visible directional bucket to its front-facing 1-block plane slabs when the
     * camera straddles the section along that axis. Packs {@code (be << 32) | bs}.
     */
    private static long trimBucketSlabs(
        DrawState st, char[] slabs, int b, int bs, int be, int ox, int oy, int oz
    ) {
        int axis = b >>> 1;
        int origin = axis == 0 ? ox : (axis == 1 ? oy : oz);
        double cam = axis == 0 ? st.curCamX : (axis == 1 ? st.curCamY : st.curCamZ);
        double eps = st.curBucketEps;
        if ((b & 1) == 0) {
            // NEG slab s in 0..14 holds plane <= s + 1; cull s < first <= cam - origin - eps.
            double cut = (cam - origin) - eps;
            if (cut >= 1.0) {
                int first = Math.min(15, (int) Math.floor(cut));
                int newBs = slabs[(b << 4) | first];
                if (newBs > bs) {
                    bs = newBs;
                    double bound = origin + first + eps;
                    if (axis == 0) {
                        if (bound > st.curValidMinX) st.curValidMinX = bound;
                    } else if (axis == 1) {
                        if (bound > st.curValidMinY) st.curValidMinY = bound;
                    } else {
                        if (bound > st.curValidMinZ) st.curValidMinZ = bound;
                    }
                }
            }
        } else {
            // POS slab s in 1..15 holds plane >= s; cull s >= end >= cam - origin + eps.
            double cut = (cam - origin) + eps;
            if (cut <= 15.0) {
                int end = Math.max(1, (int) Math.ceil(cut));
                int newBe = slabs[(b << 4) | end];
                if (newBe < be) {
                    be = newBe;
                    double bound = origin + end - eps;
                    if (axis == 0) {
                        if (bound < st.curValidMaxX) st.curValidMaxX = bound;
                    } else if (axis == 1) {
                        if (bound < st.curValidMaxY) st.curValidMaxY = bound;
                    } else {
                        if (bound < st.curValidMaxZ) st.curValidMaxZ = bound;
                    }
                }
            }
        }
        return ((long) be << 32) | (bs & 0xFFFFFFFFL);
    }

    private static void emitUnbucketedLayer(
        DrawState st, int ci, int ord, LayerMeta lm, boolean contiguous
    ) {
        float vis = st.candVis[ci];
        int infoIdx = st.pushSectionInfo(
            st.candOx[ci], st.candOy[ci], st.candOz[ci], vis,
            lm.vertexTexelOffset, lm.bakedTexelOffset);
        if (vis < 1.0f) {
            st.recordFading(infoIdx, st.candSec[ci]);
        }
        boolean custom = lm.hasCustomIndexBuffer;
        GroupBuilder gb = (!custom && !contiguous && ord < LAYER_TRANSLUCENT)
            ? st.findOrAddOpaqueGroup(ord, lm.vertexBuffer, lm.vbHash)
            : st.findOrAddGroup(
                ord, lm.vertexBuffer, custom ? lm.indexBuffer : null, custom ? lm.indexType : null, contiguous);
        gb.addCmd(lm.indexCount, 1, custom ? lm.firstIndex : 0, 0, infoIdx);
        if (!custom) {
            st.curMaxIndices = Math.max(st.curMaxIndices, lm.indexCount);
        }
        st.curQuadsDrawn += lm.faceCount;
    }

    private static void emitTranslucentCandidates(DrawState st) {
        int transCount = st.curTransCount;
        boolean sort = st.curSortTranslucent;
        boolean hasMask = st.curHasKeepMask;
        byte[] keep = st.hookKeep;
        for (int ti = 0; ti < transCount; ti++) {
            int ci = st.transIndices[sort ? (transCount - 1 - ti) : ti];
            if (hasMask && keep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            LayerMeta lm = meta.translucent;
            if (lm == null || !lm.ready || lm.indexCount <= 0) {
                continue;
            }
            st.curQuadsTotal += lm.faceCount;
            emitUnbucketedLayer(st, ci, LAYER_TRANSLUCENT, lm, sort);
            if ((meta.layerMask & 0x3) == 0) {
                st.curSectionsDrawn++;
            }
        }
    }

    private static ChunkSectionsToRender.DrawIndirect uploadAndBuildResult(DrawState st) {
        int totalCmds = 0;
        int totalGroups = 0;
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            int gc = st.groupCounts[ord];
            GroupBuilder[] gs = st.groups[ord];
            for (int g = 0; g < gc; g++) {
                int cc = gs[g].cmdCount;
                if (cc > 0) {
                    totalCmds += cc;
                    totalGroups++;
                }
            }
        }
        int infoBytes = st.infoCount * SECTION_INFO_BYTES;
        int indirectBaseOffset = (infoBytes + 15) & ~15;
        GpuBuffer drawDataBuf = st.uploadDrawData(infoBytes, indirectBaseOffset, totalCmds);
        GpuBufferSlice sectionInfoSlice = (drawDataBuf != null && infoBytes > 0)
            ? drawDataBuf.slice(0L, infoBytes) : null;
        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> drawMap =
            buildDrawMap(st, totalCmds > 0 ? drawDataBuf : null, indirectBaseOffset);
        GpuBufferSlice uboSlice = resolveTerrainUbo(st, st.curUboMat, st.curTexW, st.curTexH);
        if (st.curMaxIndices > 0) {
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(st.curMaxIndices);
        }
        st.cachedInfoBytes = infoBytes;
        st.cachedTotalCmds = totalCmds;
        st.curTotalGroups = totalGroups;
        st.cachedDrawMap = drawMap;
        st.cachedSectionInfoSlice = sectionInfoSlice;
        return new ChunkSectionsToRender.DrawIndirect(uboSlice, drawMap, st.curMaxIndices, sectionInfoSlice);
    }

    private static EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> buildDrawMap(
        DrawState st, GpuBuffer indirectBuf, long cmdByteOffset
    ) {
        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> drawMap =
            new EnumMap<>(ChunkSectionLayer.class);
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            int gc = st.groupCounts[ord];
            if (gc == 0 || indirectBuf == null) {
                drawMap.put(LAYERS[ord], List.of());
                continue;
            }
            GroupBuilder[] gs = st.groups[ord];
            List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect> list = new ArrayList<>(gc);
            for (int g = 0; g < gc; g++) {
                GroupBuilder gb = gs[g];
                int cc = gb.cmdCount;
                if (cc <= 0) {
                    continue;
                }
                long len = (long) cc * INDIRECT_CMD_BYTES;
                list.add(new ChunkSectionsToRender.GpuMultiDrawIndexedIndirect(
                    gb.vb.slice(),
                    gb.ib != null ? gb.ib.slice() : null,
                    gb.it,
                    indirectBuf.slice(cmdByteOffset, len),
                    cc
                ));
                cmdByteOffset += len;
                gb.clearBufferRefs();
            }
            drawMap.put(LAYERS[ord], list);
        }
        st.clearOpaqueGroupEntries();
        return drawMap;
    }

    private static GpuBufferSlice resolveTerrainUbo(DrawState st, Matrix4fc uboMat, int texW, int texH) {
        if (st.cachedUboSlice != null && st.cachedTexW == texW && st.cachedTexH == texH
            && matrixEquals(uboMat, st.cachedModelView)) {
            return st.cachedUboSlice;
        }
        GpuBufferSlice slice = st.writeTerrainUbo(uboMat, texW, texH);
        st.cachedModelView.set(uboMat);
        st.cachedTexW = texW;
        st.cachedTexH = texH;
        return slice;
    }

    private static void commitCacheState(
        DrawState st, SectionCullHook hook, ChunkSectionsToRender.DrawIndirect result
    ) {
        st.cacheValid = !DISABLE_TERRAIN_CACHE;
        st.cachedDispatcher = st.curDispatcher;
        st.cachedVisEpoch = st.curVisEpoch;
        st.cachedMeshEpoch = st.curMeshEpoch;
        st.cachedDirtyEpoch = st.curDirtyEpoch;
        st.cachedUsedBelowExtend = st.curUsedBelowExtend;
        st.cachedHadFadingOccluder = st.curHadFadingOccluder;
        st.cachedSortTranslucent = st.curSortTranslucent;
        st.cachedFadeDurationMs = st.curFadeDurationMs;
        st.cachedFadeNowMs = st.curNowMs;
        st.cachedAnyFading = st.fadeCount > 0;
        st.cachedUseFrustum = st.curUseFrustum;
        st.cachedUseSwOcc = st.curUseSwOcc;
        st.cachedZZeroToOne = st.curZZeroToOne;
        st.cachedUseFogCull = st.curUseFogCull;
        st.cachedFogRdEnd = st.curFogRdEnd;
        st.cachedFogEnvEnd = st.curFogEnvEnd;
        st.cachedCloudsActive = st.curCloudsActive;
        st.cachedCloudHeight = st.curCloudHeight;
        st.cachedCloudCullDist = st.curCloudCullDist;
        st.cachedBucketEps = st.curBucketEps;
        st.cachedCullHook = hook;
        st.cachedSwOccSkipped = st.curSwOccSkipped;
        st.cachedOccStale = st.curOccStale;
        st.cachedMaxIndices = st.curMaxIndices;
        st.cachedResult = result;
        commitCacheFrustumAndCam(st);
    }

    private static void commitCacheFrustumAndCam(DrawState st) {
        if (st.curUseFrustum || st.curUseSwOcc) {
            st.cachedMvp.set(st.scratchMvp);
            st.cachedLastSeenMvp.set(st.scratchMvp);
            st.cachedPadMvp.set(st.scratchCullMvp);
        }
        st.cachedFrustumPadded = st.curPadFrustum;
        st.cachedEyeAtOrigin = st.curEyeAtOrigin;
        st.cachedNearFarCulled = st.curNearFarCulled;
        st.cachedOccCulled = st.curOccCulled;
        st.staticPaddedFrames = 0;
        st.cachedCamX = st.curCamX;
        st.cachedCamY = st.curCamY;
        st.cachedCamZ = st.curCamZ;
        st.validMinX = st.curValidMinX;
        st.validMaxX = st.curValidMaxX;
        st.validMinY = st.curValidMinY;
        st.validMaxY = st.curValidMaxY;
        st.validMinZ = st.curValidMinZ;
        st.validMaxZ = st.curValidMaxZ;
        double slack = st.curMinCullSlack;
        st.cachedCullSlackSq = Double.isInfinite(slack)
            ? Double.POSITIVE_INFINITY
            : (slack <= 0.0 ? 0.0 : slack * slack);
    }

    private static void recordRebuildStats(DrawState st, long t0, long tCpu) {
        statRebuilds++;
        if (st.curAnyFading) {
            statFadeRebuilds++;
        }
        if (STATS_ENABLED) {
            long tEnd = System.nanoTime();
            statRebuildNanos += tEnd - t0;
            statRebuildCpuNanos += tCpu - t0;
            statRebuildUploadNanos += tEnd - tCpu;
        }
        statSectionsVisited += st.curVisited;
        statSectionsNonEmpty += st.curNonEmpty;
        statSectionsFrustumCulled += st.curFrustumCulled;
        statSectionsFogCulled += st.curFogCulled;
        statSectionsOccCulled += st.curOccCulled;
        statSectionsHookCulled += st.curHookCulled;
        statSectionsDrawn += st.curSectionsDrawn;
        statQuadsTotal += st.curQuadsTotal;
        statQuadsDrawn += st.curQuadsDrawn;
        statQuadsBucketCulled += st.curQuadsCulled;
        statQuadsOccCulled += st.curOccQuads;
        statQuadsUnassigned += st.curQuadsUnassigned;
        statQuadsUnbucketed += st.curQuadsUnbucketed;
        statIndirectCmds += st.cachedTotalCmds;
        statDrawGroups += st.curTotalGroups;
        statLastVisSections = st.curVisited;
        statLastFrustumCulled = st.curFrustumCulled;
        statLastFogCulled = st.curFogCulled;
        statLastOccCulled = st.curOccCulled;
        statLastOccQuads = st.curOccQuads;
        statLastOccBoxes = st.curOccBoxes;
        statLastQuadsTotal = st.curQuadsTotal;
        statLastQuadsCulled = st.curQuadsCulled;
        statLastQuadsUnassigned = st.curQuadsUnassigned;
        statLastIndirectCmds = st.cachedTotalCmds;
        statLastDrawGroups = st.curTotalGroups;
    }

    private static void publishAnimatedSprites(DrawState st) {
        int count = st.animCount;
        if (count == 0) {
            if (st.prevAnimCount != 0 || visibleAnimatedSpritesEpoch == 0L) {
                st.prevAnimCount = 0;
                Object[] empty = new Object[0];
                visibleAnimatedSpriteSet = Set.of();
                visibleAnimatedSprites = empty;
                long ep = ++visibleAnimatedSpritesEpoch;
                AnimatedSpriteAccel.updateVisibleTerrainSprites(empty, ep);
            }
            return;
        }
        if (count == st.prevAnimCount && st.prevAnimIdsAllStamped()) {
            Arrays.fill(st.animList, 0, count, null);
            return;
        }
        Object[] arr = new Object[count];
        ReferenceOpenHashSet<SpriteContents> copy = new ReferenceOpenHashSet<>(count);
        if (st.prevAnimIds.length < count) {
            st.prevAnimIds = new int[Math.max(count, st.prevAnimIds.length << 1)];
        }
        for (int i = 0; i < count; i++) {
            SpriteContents sc = st.animList[i];
            st.animList[i] = null;
            arr[i] = sc;
            copy.add(sc);
            st.prevAnimIds[i] = st.animListIds[i];
        }
        st.prevAnimCount = count;
        visibleAnimatedSpriteSet = Collections.unmodifiableSet(copy);
        visibleAnimatedSprites = arr;
        if (count > statPeakAnimSprites) {
            statPeakAnimSprites = count;
        }
        long ep = ++visibleAnimatedSpritesEpoch;
        AnimatedSpriteAccel.updateVisibleTerrainSprites(arr, ep);
    }

    /**
     * Sorts front-to-back opaque section keys without a pre-counted descent hint. Uses insertion
     * sort for small or nearly-sorted arrays (with a progressive shift budget) and falls back to
     * {@link Arrays#sort} otherwise.
     */
    static void sortOpaqueKeys(long[] arr, int len) {
        sortOpaqueKeys(arr, len, 0);
    }

    /**
     * Sorts front-to-back opaque section keys using the adjacent descent count recorded during
     * candidate collection. When {@code len > 64} and more than {@code len / 8} adjacent pairs
     * descend, probes {@link #hasWideDisorder} before skipping straight to {@link Arrays#sort} so
     * inputs with many short local swaps stay on the cheap insertion-sort path while genuinely
     * wide disorder (rings, grids, reversed views) skips wasted shifts and preserves natural runs.
     */
    static void sortOpaqueKeys(long[] arr, int len, int descents) {
        if (len <= 48) {
            insertionSortKeys(arr, len, Integer.MAX_VALUE);
            return;
        }
        if (len > 64 && descents > (len >>> 3) && hasWideDisorder(arr, len)) {
            Arrays.sort(arr, 0, len);
            return;
        }
        if (!insertionSortKeys(arr, len, len << 2)) {
            Arrays.sort(arr, 0, len);
        }
    }

    /**
     * Read-only, constant-time (at most 16 comparisons) probe distinguishing wide disorder from
     * many short local inversions (displacement {@code <= 2}). Uses a golden-ratio stride so
     * samples do not alias with power-of-two or square row-major grid widths.
     */
    static boolean hasWideDisorder(long[] arr, int len) {
        int span = len - 4;
        if (span <= 0) {
            return false;
        }
        int stride = Math.max(1, (int) ((span * 0x9E3779B9L) >>> 32));
        int pos = stride >>> 1;
        int hits = 0;
        for (int s = 0; s < 16; s++) {
            int i = 4 + pos;
            if (arr[i] < arr[i - 4] && ++hits >= 3) {
                return true;
            }
            pos += stride;
            if (pos >= span) {
                pos -= span;
            }
        }
        return false;
    }

    static boolean insertionSortKeys(long[] arr, int len, int maxShifts) {
        boolean bounded = maxShifts < Integer.MAX_VALUE;
        int shifts = 0;
        for (int i = 1; i < len; i++) {
            long v = arr[i];
            if (v >= arr[i - 1]) {
                continue;
            }
            int j = i - 1;
            do {
                arr[j + 1] = arr[j];
                j--;
                shifts++;
            } while (j >= 0 && arr[j] > v);
            arr[j + 1] = v;
            if (bounded && (shifts > maxShifts || shifts > 64 + (i << 2))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Computes the exact {@code ProjMat * ModelViewMat} sent to {@code core/terrain.vsh}.
     * Prefers the exact matrix most recently uploaded to {@link RenderSystem#getProjectionMatrixBuffer()},
     * falling back to reconstructing {@code bobHurt}, {@code bobView}, and portal/nausea warp.
     */
    private static void computeEffectiveMvp(
        Matrix4f proj,
        Matrix4f outMvp,
        CameraRenderState cam,
        PlayerRenderState player,
        OptionsRenderState opts,
        Matrix4fc modelView
    ) {
        if (RenderpearlFrameAccel.copyCurrentProjectionMatrix(proj)) {
            proj.mul(modelView, outMvp);
            return;
        }
        if (cam == null || cam.projectionMatrix == null) {
            outMvp.set(modelView);
            return;
        }
        proj.set(cam.projectionMatrix);
        if (opts != null) {
            if (cam.entityRenderState != null) {
                applyEntityCameraEffects(proj, cam.entityRenderState, opts);
            }
            if (player != null) {
                applyPortalWarp(proj, player, opts);
            }
        }
        float fovPs = Mc264Adapter.activeProjectionScale();
        if (Float.floatToIntBits(fovPs) != Float.floatToIntBits(1.0f)) {
            proj.scaleLocal(fovPs, fovPs, 1.0f);
        }
        proj.mul(modelView, outMvp);
    }

    static boolean applyEntityCameraEffects(
        Matrix4f proj, CameraEntityRenderState ent, OptionsRenderState opts
    ) {
        boolean applied = false;
        if (ent.isLiving) {
            if (ent.isDeadOrDying) {
                float dt = Math.min(ent.deathTime, 20.0f);
                float deathDeg = Mc264CameraOps.scaleHurtTiltRoll(40.0f - 8000.0f / (dt + 200.0f));
                if (deathDeg != 0.0f) {
                    proj.rotateZ(deathDeg * DEG_TO_RAD);
                    applied = true;
                }
            }
            if (ent.hurtTime >= 0.0f && ent.hurtDuration > 0) {
                float ht = ent.hurtTime / ent.hurtDuration;
                ht = Mth.sin(ht * ht * ht * ht * (float) Math.PI);
                float dir = Mc264CameraOps.filterHurtTiltDir(ent.hurtDir);
                float tilt = Mc264CameraOps.scaleHurtTiltRoll((float) (-ht * 14.0 * opts.damageTiltStrength));
                proj.rotateY(-dir * DEG_TO_RAD);
                proj.rotateZ(tilt * DEG_TO_RAD);
                proj.rotateY(dir * DEG_TO_RAD);
                if (tilt != 0.0f) {
                    applied = true;
                }
            }
        }
        if (opts.bobView && ent.isPlayer && ent.bob != 0.0f) {
            float bob = ent.bob * Mc264CameraOps.activeViewBobCameraScale();
            if (bob != 0.0f) {
                float wp = ent.backwardsInterpolatedWalkDistance * (float) Math.PI;
                float s = Mth.sin(wp);
                float c = Mth.cos(wp);
                proj.translate(s * bob * 0.5f, -Math.abs(c * bob), 0.0f);
                proj.rotateZ(s * bob * 3.0f * DEG_TO_RAD);
                proj.rotateX(Math.abs(Mth.cos(wp - 0.2f) * bob) * 5.0f * DEG_TO_RAD);
                applied = true;
            }
        }
        return applied;
    }

    static boolean applyPortalWarp(Matrix4f proj, PlayerRenderState player, OptionsRenderState opts) {
        float scale = opts.screenEffectScale;
        float intensity = Math.max(player.portalEffectIntensity, player.nauseaEffectIntensity) * scale * scale;
        if (intensity <= 0.0f) {
            return false;
        }
        float warp = 5.0f / (intensity * intensity + 5.0f) - intensity * 0.04f;
        warp *= warp;
        if (warp != 0.0f) {
            float angle = player.spinningEffectAngle * DEG_TO_RAD;
            float axis = Mth.SQRT_OF_TWO * 0.5f;
            proj.rotate(angle, 0.0f, axis, axis);
            proj.scale(1.0f / warp, 1.0f, 1.0f);
            proj.rotate(-angle, 0.0f, axis, axis);
            return true;
        }
        return false;
    }

    /**
     * Extracts 6 normalized inward-facing clip planes from column-major {@code mvp}.
     * Handles both {@code [0, 1]} (Vulkan/Metal, including reverse-Z) and {@code [-1, 1]} (OpenGL).
     */
    public static void extractFrustumPlanes(Matrix4fc m, boolean zZeroToOne, float[] out24) {
        // Left: w + x >= 0
        setPlane(out24, 0, m.m03() + m.m00(), m.m13() + m.m10(), m.m23() + m.m20(), m.m33() + m.m30());
        // Right: w - x >= 0
        setPlane(out24, 4, m.m03() - m.m00(), m.m13() - m.m10(), m.m23() - m.m20(), m.m33() - m.m30());
        // Bottom: w + y >= 0
        setPlane(out24, 8, m.m03() + m.m01(), m.m13() + m.m11(), m.m23() + m.m21(), m.m33() + m.m31());
        // Top: w - y >= 0
        setPlane(out24, 12, m.m03() - m.m01(), m.m13() - m.m11(), m.m23() - m.m21(), m.m33() - m.m31());
        // Depth min: z >= 0 (for [0, 1], both standard and reverse-Z) or w + z >= 0 (for [-1, 1]).
        if (zZeroToOne) {
            setPlane(out24, 16, m.m02(), m.m12(), m.m22(), m.m32());
        } else {
            setPlane(out24, 16, m.m03() + m.m02(), m.m13() + m.m12(), m.m23() + m.m22(), m.m33() + m.m32());
        }
        // Depth max: w - z >= 0
        setPlane(out24, 20, m.m03() - m.m02(), m.m13() - m.m12(), m.m23() - m.m22(), m.m33() - m.m32());
    }

    private static void setPlane(float[] out, int off, float a, float b, float c, float d) {
        float lenSq = a * a + b * b + c * c;
        if (lenSq <= 1.0e-20f || !Float.isFinite(lenSq)) {
            // Degenerate plane: never cull.
            out[off] = 0.0f;
            out[off + 1] = 0.0f;
            out[off + 2] = 0.0f;
            out[off + 3] = 1.0f;
            return;
        }
        float invLen = 1.0f / (float) Math.sqrt(lenSq);
        out[off] = a * invLen;
        out[off + 1] = b * invLen;
        out[off + 2] = c * invLen;
        out[off + 3] = d * invLen + FRUSTUM_MARGIN;
    }

    /**
     * Returns {@code > 0} (distance in blocks outside the first rejecting plane) when the AABB is
     * strictly outside the frustum, or {@code 0} when it intersects or is inside.
     */
    public static float frustumOutsideDistance(
        float[] p, float minX, float minY, float minZ, float maxX, float maxY, float maxZ
    ) {
        for (int off = 0; off < 24; off += 4) {
            float a = p[off];
            float b = p[off + 1];
            float c = p[off + 2];
            float px = a >= 0.0f ? maxX : minX;
            float py = b >= 0.0f ? maxY : minY;
            float pz = c >= 0.0f ? maxZ : minZ;
            float dist = a * px + b * py + c * pz + p[off + 3];
            if (dist < 0.0f) {
                return -dist;
            }
        }
        return 0.0f;
    }

    private static boolean matrixEquals(Matrix4fc a, Matrix4fc b) {
        return Float.floatToRawIntBits(a.m00()) == Float.floatToRawIntBits(b.m00())
            && Float.floatToRawIntBits(a.m01()) == Float.floatToRawIntBits(b.m01())
            && Float.floatToRawIntBits(a.m02()) == Float.floatToRawIntBits(b.m02())
            && Float.floatToRawIntBits(a.m03()) == Float.floatToRawIntBits(b.m03())
            && Float.floatToRawIntBits(a.m10()) == Float.floatToRawIntBits(b.m10())
            && Float.floatToRawIntBits(a.m11()) == Float.floatToRawIntBits(b.m11())
            && Float.floatToRawIntBits(a.m12()) == Float.floatToRawIntBits(b.m12())
            && Float.floatToRawIntBits(a.m13()) == Float.floatToRawIntBits(b.m13())
            && Float.floatToRawIntBits(a.m20()) == Float.floatToRawIntBits(b.m20())
            && Float.floatToRawIntBits(a.m21()) == Float.floatToRawIntBits(b.m21())
            && Float.floatToRawIntBits(a.m22()) == Float.floatToRawIntBits(b.m22())
            && Float.floatToRawIntBits(a.m23()) == Float.floatToRawIntBits(b.m23())
            && Float.floatToRawIntBits(a.m30()) == Float.floatToRawIntBits(b.m30())
            && Float.floatToRawIntBits(a.m31()) == Float.floatToRawIntBits(b.m31())
            && Float.floatToRawIntBits(a.m32()) == Float.floatToRawIntBits(b.m32())
            && Float.floatToRawIntBits(a.m33()) == Float.floatToRawIntBits(b.m33());
    }

    // -------------------------------------------------------------------------
    // 4. Translucent resort skip & dirty-only SectionUpdateTracker scan
    // -------------------------------------------------------------------------

    /**
     * Hook at the head of {@code LevelRenderer.scheduleTranslucentSectionResort}.
     * Skips immediately when OIT is enabled, or once vanilla's rolling 1/8 slice has visited
     * every section in {@code visibleSections} since the last camera-block or epoch change.
     */
    public static boolean shouldSkipTranslucentResort(
        LevelRenderer levelRenderer,
        GameRenderer gameRenderer,
        Vec3 camPos
    ) {
        if ((!terrainRebuildEnabled && !terrainDrawEnabled) || DISABLE_RESORT_SKIP) {
            return false;
        }
        if (gameRenderer != null && gameRenderer.useImprovedTransparency()) {
            statResortsSkipped++;
            return true;
        }
        int visSize = levelRenderer.visibleSections().size();
        if (visSize == 0) {
            statResortsSkipped++;
            return true;
        }
        int bx = Mth.floor(camPos.x);
        int by = Mth.floor(camPos.y);
        int bz = Mth.floor(camPos.z);
        long ve = visibleSectionsEpoch;
        long me = meshUploadEpoch;
        if (bx != lastResortBx || by != lastResortBy || bz != lastResortBz
            || ve != lastResortVisEpoch || me != lastResortMeshEpoch) {
            lastResortBx = bx;
            lastResortBy = by;
            lastResortBz = bz;
            lastResortVisEpoch = ve;
            lastResortMeshEpoch = me;
            resortVisitedSinceChange = Math.max(15, visSize / 8);
            statResortsRun++;
            return false;
        }
        if (resortVisitedSinceChange >= visSize) {
            statResortsSkipped++;
            return true;
        }
        resortVisitedSinceChange += Math.max(15, visSize / 8);
        statResortsRun++;
        return false;
    }

    /**
     * Hook replacing the {@code visibleSections} dirty-section scan in {@code LevelExtractor.extract}.
     * Returns {@code true} when handled (either skipped in O(1) or scanned with lazy
     * {@link RenderRegionCache} allocation), or {@code false} to run vanilla's loop.
     */
    public static boolean tryExtractDirtySections(
        SectionUpdateTracker tracker,
        ClientLevel level,
        LevelRenderer levelRenderer,
        LevelRenderState levelRenderState
    ) {
        if (!terrainRebuildEnabled || DISABLE_DIRTY_SCAN) {
            return false;
        }
        long de = dirtyMutationEpoch;
        long ve = visibleSectionsEpoch;
        if (tracker == lastDirtyTracker && de == lastDirtyEpoch && ve == lastDirtyVisEpoch) {
            if (deferredDirtyCount == 0) {
                statDirtyScansSkipped++;
                return true;
            }
            extractDeferredDirty(tracker, level, levelRenderState.sectionUpdateRenderStates);
            return true;
        }
        int drained = drainPendingDirtyNodes(dirtyDrainScratch, dirtyEpochScratch);
        de = dirtyEpochScratch[0];
        ObjectArrayList<SectionRenderDispatcher.RenderSection> vis = levelRenderer.visibleSections();
        List<SectionUpdateRenderState> out = levelRenderState.sectionUpdateRenderStates;
        int visSize = vis.size();
        boolean sameVis = ve == lastDirtyVisEpoch && vis == lastDirtyVisRef && visSize == lastDirtyVisSize;
        boolean indexValid = dirtyVisIndexEpoch == ve && vis == dirtyVisIndexRef && visSize == dirtyVisIndexSize;
        int mode = chooseDirtyExtractMode(
            drained, deferredDirtyCount, tracker == lastDirtyTracker, sameVis, indexValid, visSize);
        boolean handled = false;
        if (mode == DIRTY_MODE_SKIP) {
            statDirtyScansSkipped++;
            handled = true;
        } else if (mode == DIRTY_MODE_INCREMENTAL) {
            handled = extractChangedDirty(tracker, level, vis, drained, out);
        } else if (mode == DIRTY_MODE_BUILD_AND_INCREMENTAL) {
            buildDirtyVisIndex(vis, ve);
            handled = extractChangedDirty(tracker, level, vis, drained, out);
        }
        if (!handled) {
            extractAllDirty(tracker, level, vis, ve, out);
        }
        lastDirtyTracker = tracker;
        lastDirtyEpoch = de;
        lastDirtyVisEpoch = ve;
        lastDirtyVisRef = vis;
        lastDirtyVisSize = visSize;
        return true;
    }

    static final int DIRTY_MODE_SKIP = 0;
    static final int DIRTY_MODE_INCREMENTAL = 1;
    static final int DIRTY_MODE_BUILD_AND_INCREMENTAL = 2;
    static final int DIRTY_MODE_FULL = 3;

    /**
     * Selects the dirty-section extraction strategy without eagerly rebuilding
     * {@link #dirtyVisIndex} on {@code visibleSectionsEpoch} bumps. The index is built lazily only
     * on the first non-empty incremental batch after {@code visibleSections} stays stable.
     */
    static int chooseDirtyExtractMode(
        int drained, int deferredCount, boolean sameTracker, boolean sameVis,
        boolean indexValid, int visSize
    ) {
        if (drained < 0 || deferredCount != 0 || !sameTracker || !sameVis) {
            return DIRTY_MODE_FULL;
        }
        if (drained == 0) {
            return DIRTY_MODE_SKIP;
        }
        if (indexValid) {
            return DIRTY_MODE_INCREMENTAL;
        }
        return visSize <= MAX_DIRTY_VIS_INDEX ? DIRTY_MODE_BUILD_AND_INCREMENTAL : DIRTY_MODE_FULL;
    }

    static void invalidateDirtyVisIndex(boolean clearMap) {
        if (clearMap && !dirtyVisIndex.isEmpty()) {
            dirtyVisIndex.clear();
        }
        dirtyVisIndexEpoch = -1L;
        dirtyVisIndexRef = null;
        dirtyVisIndexSize = -1;
    }

    private static void buildDirtyVisIndex(
        ObjectArrayList<SectionRenderDispatcher.RenderSection> vis, long ve
    ) {
        int n = vis.size();
        Object[] elems = vis.elements();
        dirtyVisIndex.clear();
        for (int i = 0; i < n; i++) {
            SectionRenderDispatcher.RenderSection sec = (SectionRenderDispatcher.RenderSection) elems[i];
            if (sec != null) {
                dirtyVisIndex.put(sec.getSectionNode(), i);
            }
        }
        dirtyVisIndexEpoch = ve;
        dirtyVisIndexRef = vis;
        dirtyVisIndexSize = n;
        statDirtyVisIndexBuilds++;
    }

    /**
     * Resolves {@code drained} unique dirty section nodes against {@link #dirtyVisIndex} and
     * writes their sorted {@code visibleSections} indices into {@code idxOut}. Returns the count of
     * visible hits, or {@code -1} if an unexpected in-place mutation of {@code vis} is detected.
     */
    static int resolveChangedDirtyIndices(
        long[] nodes, int drained, Long2IntOpenHashMap visIndex,
        Object[] elems, int visSize, int[] idxOut
    ) {
        int hits = 0;
        for (int i = 0; i < drained; i++) {
            long node = nodes[i];
            int vi = visIndex.get(node);
            if (vi < 0) {
                continue;
            }
            if (vi >= visSize) {
                return -1;
            }
            SectionRenderDispatcher.RenderSection sec = (SectionRenderDispatcher.RenderSection) elems[vi];
            if (sec == null || sec.getSectionNode() != node) {
                return -1;
            }
            idxOut[hits++] = vi;
        }
        if (hits > 1) {
            Arrays.sort(idxOut, 0, hits);
        }
        return hits;
    }

    private static boolean extractChangedDirty(
        SectionUpdateTracker tracker,
        ClientLevel level,
        ObjectArrayList<SectionRenderDispatcher.RenderSection> vis,
        int drained,
        List<SectionUpdateRenderState> out
    ) {
        if (drained == 0) {
            statDirtyScansSkipped++;
            return true;
        }
        Object[] elems = vis.elements();
        int hits = resolveChangedDirtyIndices(
            dirtyDrainScratch, drained, dirtyVisIndex, elems, vis.size(), dirtyVisIdxScratch);
        if (hits < 0) {
            return false;
        }
        if (hits == 0) {
            statDirtyScansSkipped++;
            return true;
        }
        RenderRegionCache cache = null;
        int nrStamp = 0;
        int prevVi = -1;
        for (int k = 0; k < hits; k++) {
            int vi = dirtyVisIdxScratch[k];
            if (vi == prevVi) {
                continue;
            }
            prevVi = vi;
            SectionRenderDispatcher.RenderSection sec = (SectionRenderDispatcher.RenderSection) elems[vi];
            long node = sec.getSectionNode();
            SectionUpdateTracker.SectionDirtyState ds = tracker.getDirtyState(node);
            if (ds == null || !ds.isDirty()) {
                continue;
            }
            if (sec.sectionMesh.get() == CompiledSectionMesh.UNCOMPILED) {
                boolean ready;
                if (hits == 1) {
                    ready = tracker.hasAllNeighbors(level, node);
                } else {
                    if (nrStamp == 0) {
                        nrStamp = beginNeighborReadyPass();
                    }
                    ready = hasAllNeighborsCached(tracker, level, node, nrStamp);
                }
                if (!ready) {
                    pushDeferredDirty(sec);
                    continue;
                }
            }
            if (cache == null) {
                cache = new RenderRegionCache();
            }
            out.add(new SectionUpdateRenderState(node, ds.isDirtyFromPlayer(), cache.createRegion(level, node)));
            ds.setNotDirty();
        }
        return true;
    }

    private static void extractDeferredDirty(
        SectionUpdateTracker tracker, ClientLevel level, List<SectionUpdateRenderState> out
    ) {
        statDirtyScansDeferredOnly++;
        int defCount = deferredDirtyCount;
        RenderRegionCache cache = null;
        int nrStamp = 0;
        int keep = 0;
        for (int i = 0; i < defCount; i++) {
            SectionRenderDispatcher.RenderSection sec = deferredDirty[i];
            long node = sec.getSectionNode();
            SectionUpdateTracker.SectionDirtyState ds = tracker.getDirtyState(node);
            if (ds == null || !ds.isDirty()) {
                continue;
            }
            if (sec.sectionMesh.get() == CompiledSectionMesh.UNCOMPILED) {
                boolean ready;
                if (defCount == 1) {
                    ready = tracker.hasAllNeighbors(level, node);
                } else {
                    if (nrStamp == 0) {
                        nrStamp = beginNeighborReadyPass();
                    }
                    ready = hasAllNeighborsCached(tracker, level, node, nrStamp);
                }
                if (!ready) {
                    deferredDirty[keep++] = sec;
                    continue;
                }
            }
            if (cache == null) {
                cache = new RenderRegionCache();
            }
            out.add(new SectionUpdateRenderState(node, ds.isDirtyFromPlayer(), cache.createRegion(level, node)));
            ds.setNotDirty();
        }
        if (keep < defCount) {
            Arrays.fill(deferredDirty, keep, defCount, null);
        }
        deferredDirtyCount = keep;
    }

    private static void extractAllDirty(
        SectionUpdateTracker tracker,
        ClientLevel level,
        ObjectArrayList<SectionRenderDispatcher.RenderSection> vis,
        long ve,
        List<SectionUpdateRenderState> out
    ) {
        statDirtyScansFull++;
        clearDeferredDirty();
        int n = vis.size();
        Object[] elems = vis.elements();
        // Invalidate stale index metadata in O(1); dirtyVisIndex is populated lazily only after
        // visibleSectionsEpoch stays stable and a non-empty incremental dirty batch arrives (#4200).
        if (n > MAX_DIRTY_VIS_INDEX) {
            invalidateDirtyVisIndex(true);
        } else if (dirtyVisIndexEpoch != ve || dirtyVisIndexRef != vis || dirtyVisIndexSize != n) {
            invalidateDirtyVisIndex(false);
        }
        RenderRegionCache cache = null;
        int nrStamp = 0;
        for (int i = 0; i < n; i++) {
            SectionRenderDispatcher.RenderSection sec = (SectionRenderDispatcher.RenderSection) elems[i];
            long node = sec.getSectionNode();
            SectionUpdateTracker.SectionDirtyState ds = tracker.getDirtyState(node);
            if (ds == null || !ds.isDirty()) {
                continue;
            }
            if (sec.sectionMesh.get() == CompiledSectionMesh.UNCOMPILED) {
                boolean ready;
                if (n == 1) {
                    ready = tracker.hasAllNeighbors(level, node);
                } else {
                    if (nrStamp == 0) {
                        nrStamp = beginNeighborReadyPass();
                    }
                    ready = hasAllNeighborsCached(tracker, level, node, nrStamp);
                }
                if (!ready) {
                    pushDeferredDirty(sec);
                    continue;
                }
            }
            if (cache == null) {
                cache = new RenderRegionCache();
            }
            out.add(new SectionUpdateRenderState(node, ds.isDirtyFromPlayer(), cache.createRegion(level, node)));
            ds.setNotDirty();
        }
    }

    /**
     * Advances the single-pass neighbor-readiness stamp in {@code 1..NEIGHBOR_READY_MAX_STAMP},
     * clearing {@link #neighborReadyTable} on wrap so stale results are never reused across passes.
     */
    static int beginNeighborReadyPass() {
        int next = neighborReadyStamp + 1;
        if (next > NEIGHBOR_READY_MAX_STAMP) {
            Arrays.fill(neighborReadyTable, 0L);
            next = 1;
        }
        neighborReadyStamp = next;
        return next;
    }

    /**
     * Maps a masked column key ({@code node & SECTION_COL_MASK}) into {@code 0..2047}.
     * Stride 45 is collision-free across any contiguous 45x45 chunk region (including negative coords).
     */
    static int neighborReadySlot(long col) {
        int x = (int) (col >>> 42);
        int z = (int) (col >>> 20);
        return (x * 45 + z) & NEIGHBOR_READY_SLOT_MASK;
    }

    /** Returns {@code 1} for cached ready, {@code 0} for cached not-ready, or {@code -1} on miss. */
    static int lookupNeighborReady(long node, int stamp) {
        long col = node & SECTION_COL_MASK;
        long entry = neighborReadyTable[neighborReadySlot(col)];
        if ((entry & ~NEIGHBOR_READY_BIT) != (col | stamp)) {
            return -1;
        }
        return (entry & NEIGHBOR_READY_BIT) != 0L ? 1 : 0;
    }

    /** Stores a single-pass readiness result for {@code node}'s {@code (x, z)} column. */
    static void storeNeighborReady(long node, int stamp, boolean ready) {
        long col = node & SECTION_COL_MASK;
        neighborReadyTable[neighborReadySlot(col)] =
            col | stamp | (ready ? NEIGHBOR_READY_BIT : 0L);
    }

    private static boolean hasAllNeighborsCached(
        SectionUpdateTracker tracker, ClientLevel level, long node, int stamp
    ) {
        long col = node & SECTION_COL_MASK;
        int slot = neighborReadySlot(col);
        long tag = col | stamp;
        long entry = neighborReadyTable[slot];
        if ((entry & ~NEIGHBOR_READY_BIT) == tag) {
            return (entry & NEIGHBOR_READY_BIT) != 0L;
        }
        boolean ready = tracker.hasAllNeighbors(level, node);
        neighborReadyTable[slot] = tag | (ready ? NEIGHBOR_READY_BIT : 0L);
        return ready;
    }

    private static void pushDeferredDirty(SectionRenderDispatcher.RenderSection sec) {
        int c = deferredDirtyCount;
        if (c == deferredDirty.length) {
            deferredDirty = Arrays.copyOf(deferredDirty, c << 1);
        }
        deferredDirty[c] = sec;
        deferredDirtyCount = c + 1;
    }

    private static void clearDeferredDirty() {
        if (deferredDirtyCount > 0) {
            Arrays.fill(deferredDirty, 0, deferredDirtyCount, null);
            deferredDirtyCount = 0;
        }
    }

    // -------------------------------------------------------------------------
    // 5. Fast SectionCompiler, SectionCopy, BlockModelLighter$Cache,
    //    SectionBufferBuilder (identity dedup, 7-bucket, compact BakedQuad)
    // -------------------------------------------------------------------------

    /** Hook redirecting {@code ImmutableMap.copyOf} in {@code SectionCopy.<init>}. */
    public static <K, V> ImmutableMap<K, V> copyBlockEntities(Map<K, V> map) {
        if (terrainRebuildEnabled && !DISABLE_FAST_COMPILE && map.isEmpty()) {
            return ImmutableMap.of();
        }
        return ImmutableMap.copyOf(map);
    }

    /**
     * Hook at the head of {@code RenderSectionRegion.getBlockState}. Reads directly from the
     * compile-local 20x20x20 {@link RegionBlockCache} when attached.
     */
    public static BlockState tryGetRegionBlockState(Object cacheObj, BlockPos pos) {
        if (cacheObj instanceof RegionBlockCache rbc) {
            return rbc.getOrFetch(pos.getX(), pos.getY(), pos.getZ());
        }
        return null;
    }

    /**
     * Hook at the head of {@code RenderSectionRegion.getFluidState}. Reads directly from the
     * compile-local 20x20x20 {@link RegionBlockCache} when attached.
     */
    public static FluidState tryGetRegionFluidState(Object cacheObj, BlockPos pos) {
        if (cacheObj instanceof RegionBlockCache rbc) {
            BlockState s = rbc.getOrFetch(pos.getX(), pos.getY(), pos.getZ());
            if (s != null) {
                return s.getFluidState();
            }
        }
        return null;
    }

    /**
     * Fast path for {@code SectionCompiler.compile}. Uses direct center-section traversal in exact
     * vanilla order (X fastest, then Y, then Z), null-air and uniform shortcuts, worker-local
     * scratch reuse, 20x20x20 region block caching, buried model/fluid skipping, and direct-grid
     * fluid tesselation. Returns {@code null} to fall back to vanilla when disabled or unsupported.
     */
    @SuppressWarnings("unchecked")
    public static SectionCompiler.Results tryCompileSectionFast(
        boolean ambientOcclusion,
        boolean cutoutLeaves,
        BlockStateModelSet blockModelSet,
        FluidStateModelSet fluidModelSet,
        BlockColors blockColors,
        SectionPos sectionPos,
        RenderSectionRegion region,
        VertexSorting vertexSorting,
        SectionBufferBuilderPack pack
    ) {
        if (!terrainRebuildEnabled || DISABLE_SECTION_LOOP
            || sectionPos == null || pack == null
            || region == null || region.getClass() != RenderSectionRegion.class
            || !(region instanceof RegionAccess ra)) {
            return null;
        }
        int minSX = ra.marrow$minSectionX();
        int minSY = ra.marrow$minSectionY();
        int minSZ = ra.marrow$minSectionZ();
        int rx = sectionPos.x() - minSX;
        int ry = sectionPos.y() - minSY;
        int rz = sectionPos.z() - minSZ;
        Object[] rawSections = ra.marrow$sections();
        if (rawSections == null || rx < 0 || rx >= 3 || ry < 0 || ry >= 3 || rz < 0 || rz >= 3) {
            return null;
        }
        int centerIdx = rx + ry * 3 + rz * 9;
        if (centerIdx < 0 || centerIdx >= rawSections.length) {
            return null;
        }
        Object rawCenter = rawSections[centerIdx];
        if (rawCenter == null || rawCenter.getClass() != SectionCopy.class
            || !(rawCenter instanceof SectionCopyAccess sca)) {
            return null;
        }
        SectionCopy centerCopy = (SectionCopy) rawCenter;

        CompileContext outerCtx = TL_COMPILE.get();
        CompileContext ctx = outerCtx;
        boolean pushedNestedCtx = false;
        if (outerCtx.active) {
            ctx = new CompileContext();
            TL_COMPILE.set(ctx);
            pushedNestedCtx = true;
        }
        int cacheEpoch = compileCacheEpoch;
        if (ctx.localCacheEpoch != cacheEpoch) {
            ctx.clearModelCaches();
            ctx.localCacheEpoch = cacheEpoch;
        }

        RegionBlockCache rbc = null;
        boolean regionCacheAttached = false;
        boolean regionCacheAcquired = false;
        boolean pooledModelRenderer = false;
        boolean pooledOutputs = false;
        CompileOutputs outputs = null;
        boolean lightCacheEnabled = false;
        boolean compiledCleanly = false;
        try {
            byte[] occCounts = onSectionCompileStart(sectionPos);
            if (STATS_ENABLED) {
                STAT_FAST_COMPILES.incrementAndGet();
            }

            PalettedContainer<BlockState> centerStates = (PalettedContainer<BlockState>) sca.marrow$section();
            if (centerStates == null) {
                SectionCompiler.Results empty = finishEmptySection(occCounts);
                compiledCleanly = true;
                return empty;
            }

            // Fast check for uniform SingleValuePalette sections (all-air or all-solid-surrounded).
            BlockState uniformState = extractUniformState(centerStates, ctx.paletteSnap);
            if (uniformState != null) {
                if (uniformState.isAir()) {
                    SectionCompiler.Results empty = finishEmptySection(occCounts);
                    compiledCleanly = true;
                    return empty;
                }
                if (!DISABLE_MODEL_CULL_SKIP
                    && uniformState.isSolidRender()
                    && !uniformState.hasBlockEntity()
                    && uniformState.getFluidState().isEmpty()
                    && areSixNeighborsUniformSolid(rawSections, rx, ry, rz, ctx.paletteSnap)) {
                    boolean canSkipUniform = uniformState.getRenderShape() != RenderShape.MODEL;
                    if (!canSkipUniform) {
                        ModelEntry me = ctx.getModelEntry(blockModelSet, cutoutLeaves, uniformState);
                        canSkipUniform = me.noUnculledQuads && !me.isMarrowBlock;
                    }
                    if (canSkipUniform) {
                        SectionCompiler.Results hidden = finishAllSolidHiddenSection(occCounts, uniformState);
                        compiledCleanly = true;
                        return hidden;
                    }
                }
            }

            int originX = sectionPos.minBlockX();
            int originY = sectionPos.minBlockY();
            int originZ = sectionPos.minBlockZ();

            boolean useRegionCache = !DISABLE_REGION_CACHE
                && !ctx.regionCacheInUse
                && ra.marrow$getRegionCache() == null;
            if (useRegionCache) {
                rbc = ctx.regionCache;
                ctx.regionCacheInUse = true;
                regionCacheAcquired = true;
                boolean hasNonAir = rbc.beginAndUnpackCenter(
                    originX, originY, originZ, minSX, minSY, minSZ, rawSections, centerStates, uniformState, ctx.paletteSnap
                );
                if (!hasNonAir) {
                    SectionCompiler.Results empty = finishEmptySection(occCounts);
                    compiledCleanly = true;
                    return empty;
                }
                ra.marrow$setRegionCache(rbc);
                regionCacheAttached = true;
            }

            SectionCompiler.Results results = new SectionCompiler.Results();
            boolean fastVis = !DISABLE_FAST_VISGRAPH;
            VisGraph visGraph = fastVis ? null : new VisGraph();
            long[] visOpaque = null;
            if (fastVis) {
                visOpaque = ctx.visOpaqueBits;
                if (ctx.visOpaqueDirty) {
                    Arrays.fill(visOpaque, 0L);
                    ctx.visOpaqueDirty = false;
                }
            }
            Map<?, ?> beMap = (Map<?, ?>) sca.marrow$blockEntities();
            boolean hasAnyBlockEntities = beMap != null && !beMap.isEmpty();

            ModelBlockRenderer modelBlockRenderer;
            if (!ctx.modelRendererInUse) {
                modelBlockRenderer = ctx.acquireModelRenderer(ambientOcclusion, blockColors);
                pooledModelRenderer = true;
            } else {
                modelBlockRenderer = new ModelBlockRenderer(ambientOcclusion, true, blockColors);
            }

            FluidRenderer fluidRenderer = ctx.getFluidRenderer(fluidModelSet);

            if (!ctx.outputsInUse) {
                outputs = ctx.acquireOutputs(pack);
                pooledOutputs = true;
            } else {
                outputs = new CompileOutputs();
                outputs.bind(pack);
            }

            BlockPos.MutableBlockPos cursor = pooledOutputs ? ctx.blockCursor : new BlockPos.MutableBlockPos();
            BlockPos.MutableBlockPos scratchPos = pooledOutputs ? ctx.fluidScratchPos : new BlockPos.MutableBlockPos();

            BlockModelLighter.enableCaching();
            lightCacheEnabled = true;
            FastLightCache flc = ctx.activeLightCache;
            if (flc != null) {
                flc.anchorForSection(region, originX - 2, originY - 2, originZ - 2);
            }

            int solidCount;
            if (rbc != null) {
                if (rbc.centerMode == RegionBlockCache.MODE_PALETTE) {
                    solidCount = compileSectionLoopPalette(
                        ctx, cutoutLeaves, blockModelSet, fluidModelSet, modelBlockRenderer, fluidRenderer,
                        region, centerCopy, rbc, flc, results, visGraph, visOpaque, outputs, cursor, scratchPos,
                        occCounts, originX, originY, originZ, hasAnyBlockEntities
                    );
                } else {
                    solidCount = compileSectionLoopCachedFallback(
                        ctx, cutoutLeaves, blockModelSet, fluidModelSet, modelBlockRenderer, fluidRenderer,
                        region, centerCopy, rbc, flc, results, visGraph, visOpaque, outputs, cursor, scratchPos,
                        occCounts, originX, originY, originZ, hasAnyBlockEntities
                    );
                }
            } else {
                solidCount = compileSectionLoopDirect(
                    ctx, cutoutLeaves, blockModelSet, fluidModelSet, modelBlockRenderer, fluidRenderer,
                    region, centerCopy, centerStates, uniformState, results, visGraph, visOpaque, outputs, cursor,
                    occCounts, originX, originY, originZ, hasAnyBlockEntities
                );
            }
            if (fastVis && solidCount > 0) {
                ctx.visOpaqueDirty = true;
            }

            finishSectionLayers(results, outputs, pack, vertexSorting);
            BlockModelLighter.clearCache();
            lightCacheEnabled = false;
            results.visibilitySet = fastVis
                ? resolveVisibilitySetFast(ctx, visOpaque, solidCount)
                : visGraph.resolve();
            onSectionCompileEnd(results);
            compiledCleanly = true;
            return results;
        } finally {
            if (lightCacheEnabled) {
                BlockModelLighter.clearCache();
            }
            if (regionCacheAttached) {
                ra.marrow$setRegionCache(null);
            }
            if (regionCacheAcquired) {
                rbc.detach();
                ctx.regionCacheInUse = false;
            }
            if (STATS_ENABLED) {
                BlockModelAccel.flushThreadStats(ctx.modelScratch);
            }
            if (outputs != null) {
                outputs.release();
                if (pooledOutputs) {
                    ctx.outputsInUse = false;
                }
            }
            if (pooledModelRenderer) {
                if (!compiledCleanly) {
                    // Discard cached renderer after an unexpected error to guarantee clean state.
                    ctx.cachedModelRendererRef = null;
                }
                ctx.modelRendererInUse = false;
            }
            ctx.paletteSnap[0] = null;
            ctx.paletteSnap[1] = null;
            ctx.canonicalFluidQuad = null;
            ctx.fluidQuadCache.clearSectionTransient();
            if (!compiledCleanly) {
                ctx.active = false;
                ctx.lastFluid = null;
                ctx.finishedResults = null;
                ctx.visOpaqueDirty = true;
            }
            if (pushedNestedCtx) {
                TL_COMPILE.set(outerCtx);
            }
        }
    }

    private static void finishSectionLayers(
        SectionCompiler.Results results,
        CompileOutputs outputs,
        SectionBufferBuilderPack pack,
        VertexSorting vertexSorting
    ) {
        SectionBufferBuilder[] builders = outputs.builders;
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            SectionBufferBuilder builder = builders[ord];
            if (builder == null) {
                continue;
            }
            builders[ord] = null;
            ChunkSectionLayer layer = LAYERS[ord];
            MeshData meshData = builder.build();
            if (meshData != null) {
                if (layer == ChunkSectionLayer.TRANSLUCENT) {
                    results.transparencyState = meshData.sortQuads(pack.buffer(layer), vertexSorting, layer);
                }
                results.renderedLayers.put(layer, meshData);
            }
        }
    }

    private static void rethrowTesselateCrash(
        Throwable t, RenderSectionRegion region, BlockPos pos, BlockState state
    ) {
        CrashReport report = CrashReport.forThrowable(t, "Tesselating block in world");
        CrashReportCategory category = report.addCategory("Block being tesselated");
        CrashReportUtil.populateBlockDetails(category, region, pos, state);
        throw new ReportedException(report);
    }

    private static void addBlockEntityIfPresent(
        SectionCompiler.Results results, SectionCopy centerCopy, BlockPos pos
    ) {
        BlockEntity be = centerCopy.getBlockEntity(pos);
        if (be != null) {
            results.blockEntities.add(be);
        }
    }

    private static void compileFluidBlockHelper(
        CompileContext ctx,
        FluidStateModelSet fluidModelSet,
        FluidRenderer fluidRenderer,
        RenderSectionRegion region,
        RegionBlockCache rbc,
        FastLightCache flc,
        BlockPos pos,
        BlockPos.MutableBlockPos scratchPos,
        int wx, int wy, int wz,
        int lx, int ly, int lz,
        int idx, int cIdx,
        boolean interiorPal,
        CompileOutputs outputs,
        BlockState state,
        boolean skipBuried,
        boolean fastFluid
    ) {
        FluidState fluidState = state.getFluidState();
        Fluid fluidType = fluidState.getType();
        boolean isInverted = Mc264Fluids.hasInvertedFluids()
            && fluidType instanceof Mc264Fluids.MarrowFlowingFluid mff
            && mff.isInverted();
        if (!isInverted && skipBuried) {
            boolean buried = interiorPal
                ? isInteriorFluidBuried(rbc.centerIds, rbc.palFlags, rbc.palFluid, fluidType, cIdx)
                : isFluidCompletelyBuried(rbc, fluidType, idx, wx, wy, wz);
            if (buried) {
                if (STATS_ENABLED) STAT_BURIED_FLUIDS_SKIPPED.incrementAndGet();
                return;
            }
        }
        onSectionFluid(fluidModelSet, fluidState);
        if (fastFluid && !isInverted) {
            tesselateFluidFast(
                ctx, fluidModelSet, region, rbc, flc, pos, scratchPos,
                wx, wy, wz, lx, ly, lz, idx, outputs, state, fluidState, !DISABLE_FLUID_QUAD_CACHE
            );
        } else {
            Mc264FluidsClient.onTesselateFluid(fluidRenderer, region, pos, outputs, state, fluidState);
        }
    }

    private static int compileSectionLoopPalette(
        CompileContext ctx,
        boolean cutoutLeaves,
        BlockStateModelSet blockModelSet,
        FluidStateModelSet fluidModelSet,
        ModelBlockRenderer modelBlockRenderer,
        FluidRenderer fluidRenderer,
        RenderSectionRegion region,
        SectionCopy centerCopy,
        RegionBlockCache rbc,
        FastLightCache flc,
        SectionCompiler.Results results,
        VisGraph visGraph,
        long[] visOpaque,
        CompileOutputs outputs,
        BlockPos.MutableBlockPos cursor,
        BlockPos.MutableBlockPos scratchPos,
        byte[] occCounts,
        int originX, int originY, int originZ,
        boolean hasAnyBlockEntities
    ) {
        boolean skipBuried = !DISABLE_MODEL_CULL_SKIP;
        boolean fastFluid = !DISABLE_FLUID_FAST;
        byte[] cIds = rbc.centerIds;
        BlockState[] pt = rbc.palTable;
        byte[] pFlags = rbc.palFlags;
        ModelEntry[] pModels = rbc.palModels;
        int localBuriedBlk = 0;
        int solidCount = 0;
        BlockState curState = null;
        try {
            // Exact vanilla BlockPos.betweenClosed iteration order: X fastest, then Y, then Z.
            for (int z = 0; z < 16; z++) {
                int wz = originZ + z;
                int zOff = (z + 2) * 20;
                int czOff = z << 4;
                boolean zInt = z > 0 && z < 15;
                for (int y = 0; y < 16; y++) {
                    int cyzBase = (y << 8) | czOff;
                    if (RegionBlockCache.isUniformAirRow(cIds, pFlags, cyzBase)) {
                        continue;
                    }
                    int wy = originY + y;
                    int yzBase = (y + 2) * 400 + zOff + 2;
                    boolean yzInt = zInt && y > 0 && y < 15;
                    for (int x = 0; x < 16; x++) {
                        int cIdx = cyzBase | x;
                        int pid = cIds[cIdx] & 0xFF;
                        int pf = pFlags[pid];
                        if ((pf & RegionBlockCache.PAL_FLAG_AIR) != 0) {
                            continue;
                        }
                        BlockState state = pt[pid];
                        curState = state;
                        int wx = originX + x;
                        cursor.set(wx, wy, wz);
                        if ((pf & RegionBlockCache.PAL_FLAG_SOLID) != 0) {
                            if (occCounts != null && (pf & RegionBlockCache.PAL_FLAG_OCC_MODEL) != 0) {
                                int col = ((z >>> 2) << 2) | (x >>> 2);
                                occCounts[(col << 4) | y]++;
                            }
                            if (visOpaque != null) {
                                visOpaque[cIdx >>> 6] |= 1L << cIdx;
                                solidCount++;
                            } else {
                                visGraph.setOpaque(cursor);
                            }
                        }
                        if (hasAnyBlockEntities && (pf & RegionBlockCache.PAL_FLAG_BE) != 0) {
                            addBlockEntityIfPresent(results, centerCopy, cursor);
                        }
                        boolean interior = yzInt && x > 0 && x < 15;
                        int idx = yzBase + x;
                        if ((pf & RegionBlockCache.PAL_FLAG_FLUID) != 0) {
                            compileFluidBlockHelper(
                                ctx, fluidModelSet, fluidRenderer, region, rbc, flc, cursor, scratchPos,
                                wx, wy, wz, x, y, z, idx, cIdx, interior, outputs, state, skipBuried, fastFluid
                            );
                        }
                        if ((pf & RegionBlockCache.PAL_FLAG_MODEL) != 0) {
                            ModelEntry me = pModels[pid];
                            if (me == null) {
                                me = ctx.getModelEntry(blockModelSet, cutoutLeaves, state);
                                pModels[pid] = me;
                            }
                            if (skipBuried && me.noUnculledQuads && !me.isMarrowBlock) {
                                boolean buried = interior
                                    ? (pFlags[cIds[cIdx - 256] & 0xFF]
                                        & pFlags[cIds[cIdx + 256] & 0xFF]
                                        & pFlags[cIds[cIdx - 16] & 0xFF]
                                        & pFlags[cIds[cIdx + 16] & 0xFF]
                                        & pFlags[cIds[cIdx - 1] & 0xFF]
                                        & pFlags[cIds[cIdx + 1] & 0xFF]
                                        & RegionBlockCache.PAL_FLAG_SOLID) != 0
                                    : areSixNeighborsSolidRender(rbc, idx, wx, wy, wz);
                                if (buried) {
                                    localBuriedBlk++;
                                    continue;
                                }
                            }
                            BlockQuadOutput qOut = me.forceOpaque ? outputs.solidOut : outputs.blockOut;
                            if (me.isMarrowBlock) {
                                Mc264MimicModels.onTesselateBlock(
                                    modelBlockRenderer, qOut, x, y, z, region, cursor, state, me.model, state.getSeed(cursor)
                                );
                            } else if (!DISABLE_FAST_MODEL_CULL && me.singleVariantMeta != null) {
                                BlockModelAccel.tesselateSectionSingleVariant(
                                    modelBlockRenderer, qOut, x, y, z, region, rbc, flc,
                                    idx, cIdx, interior, wx, wy, wz, cursor, state, me.model, me.singleVariantMeta, ctx
                                );
                            } else {
                                long seed = me.isSingleVariant ? 0L : state.getSeed(cursor);
                                modelBlockRenderer.tesselateBlock(
                                    qOut, x, y, z, region, cursor, state, me.model, seed
                                );
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            rethrowTesselateCrash(t, region, cursor, curState);
        }
        if (STATS_ENABLED && localBuriedBlk != 0) {
            STAT_BURIED_BLOCKS_SKIPPED.addAndGet(localBuriedBlk);
        }
        return solidCount;
    }

    private static int compileSectionLoopCachedFallback(
        CompileContext ctx,
        boolean cutoutLeaves,
        BlockStateModelSet blockModelSet,
        FluidStateModelSet fluidModelSet,
        ModelBlockRenderer modelBlockRenderer,
        FluidRenderer fluidRenderer,
        RenderSectionRegion region,
        SectionCopy centerCopy,
        RegionBlockCache rbc,
        FastLightCache flc,
        SectionCompiler.Results results,
        VisGraph visGraph,
        long[] visOpaque,
        CompileOutputs outputs,
        BlockPos.MutableBlockPos cursor,
        BlockPos.MutableBlockPos scratchPos,
        byte[] occCounts,
        int originX, int originY, int originZ,
        boolean hasAnyBlockEntities
    ) {
        boolean skipBuried = !DISABLE_MODEL_CULL_SKIP;
        boolean fastFluid = !DISABLE_FLUID_FAST;
        int localBuriedBlk = 0;
        int solidCount = 0;
        BlockState curState = null;
        try {
            for (int z = 0; z < 16; z++) {
                int wz = originZ + z;
                int zOff = (z + 2) * 20;
                int vzOff = z << 4;
                for (int y = 0; y < 16; y++) {
                    int wy = originY + y;
                    int yzBase = (y + 2) * 400 + zOff + 2;
                    int visYZ = (y << 8) | vzOff;
                    for (int x = 0; x < 16; x++) {
                        int idx = yzBase + x;
                        BlockState state = rbc.getCenterFallback(x, y, z, idx);
                        if (state.isAir()) {
                            continue;
                        }
                        curState = state;
                        int wx = originX + x;
                        cursor.set(wx, wy, wz);
                        if (state.isSolidRender()) {
                            if (occCounts != null && state.canOcclude()
                                && state.getRenderShape() == RenderShape.MODEL) {
                                int col = ((z >>> 2) << 2) | (x >>> 2);
                                occCounts[(col << 4) | y]++;
                            }
                            if (visOpaque != null) {
                                int visIdx = visYZ | x;
                                visOpaque[visIdx >>> 6] |= 1L << visIdx;
                                solidCount++;
                            } else {
                                visGraph.setOpaque(cursor);
                            }
                        }
                        if (hasAnyBlockEntities && state.hasBlockEntity()) {
                            addBlockEntityIfPresent(results, centerCopy, cursor);
                        }
                        if (!state.getFluidState().isEmpty()) {
                            compileFluidBlockHelper(
                                ctx, fluidModelSet, fluidRenderer, region, rbc, flc, cursor, scratchPos,
                                wx, wy, wz, x, y, z, idx, 0, false, outputs, state, skipBuried, fastFluid
                            );
                        }
                        if (state.getRenderShape() == RenderShape.MODEL) {
                            ModelEntry me = ctx.getModelEntry(blockModelSet, cutoutLeaves, state);
                            if (skipBuried && me.noUnculledQuads && !me.isMarrowBlock
                                && areSixNeighborsSolidRender(rbc, idx, wx, wy, wz)) {
                                localBuriedBlk++;
                                continue;
                            }
                            BlockQuadOutput qOut = me.forceOpaque ? outputs.solidOut : outputs.blockOut;
                            if (me.isMarrowBlock) {
                                Mc264MimicModels.onTesselateBlock(
                                    modelBlockRenderer, qOut, x, y, z, region, cursor, state, me.model, state.getSeed(cursor)
                                );
                            } else if (!DISABLE_FAST_MODEL_CULL && me.singleVariantMeta != null) {
                                BlockModelAccel.tesselateSectionSingleVariant(
                                    modelBlockRenderer, qOut, x, y, z, region, rbc, flc,
                                    idx, -1, false, wx, wy, wz, cursor, state, me.model, me.singleVariantMeta, ctx
                                );
                            } else {
                                long seed = me.isSingleVariant ? 0L : state.getSeed(cursor);
                                modelBlockRenderer.tesselateBlock(
                                    qOut, x, y, z, region, cursor, state, me.model, seed
                                );
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            rethrowTesselateCrash(t, region, cursor, curState);
        }
        if (STATS_ENABLED && localBuriedBlk != 0) {
            STAT_BURIED_BLOCKS_SKIPPED.addAndGet(localBuriedBlk);
        }
        return solidCount;
    }

    private static int compileSectionLoopDirect(
        CompileContext ctx,
        boolean cutoutLeaves,
        BlockStateModelSet blockModelSet,
        FluidStateModelSet fluidModelSet,
        ModelBlockRenderer modelBlockRenderer,
        FluidRenderer fluidRenderer,
        RenderSectionRegion region,
        SectionCopy centerCopy,
        PalettedContainer<BlockState> centerStates,
        BlockState uniformState,
        SectionCompiler.Results results,
        VisGraph visGraph,
        long[] visOpaque,
        CompileOutputs outputs,
        BlockPos.MutableBlockPos cursor,
        byte[] occCounts,
        int originX, int originY, int originZ,
        boolean hasAnyBlockEntities
    ) {
        int solidCount = 0;
        BlockState curState = null;
        try {
            for (int z = 0; z < 16; z++) {
                int wz = originZ + z;
                int vzOff = z << 4;
                for (int y = 0; y < 16; y++) {
                    int wy = originY + y;
                    int visYZ = (y << 8) | vzOff;
                    for (int x = 0; x < 16; x++) {
                        BlockState state = uniformState != null ? uniformState : centerStates.get(x, y, z);
                        if (state.isAir()) {
                            continue;
                        }
                        curState = state;
                        int wx = originX + x;
                        cursor.set(wx, wy, wz);
                        if (state.isSolidRender()) {
                            if (occCounts != null && state.canOcclude()
                                && state.getRenderShape() == RenderShape.MODEL) {
                                int col = ((z >>> 2) << 2) | (x >>> 2);
                                occCounts[(col << 4) | y]++;
                            }
                            if (visOpaque != null) {
                                int visIdx = visYZ | x;
                                visOpaque[visIdx >>> 6] |= 1L << visIdx;
                                solidCount++;
                            } else {
                                visGraph.setOpaque(cursor);
                            }
                        }
                        if (hasAnyBlockEntities && state.hasBlockEntity()) {
                            addBlockEntityIfPresent(results, centerCopy, cursor);
                        }
                        FluidState fluidState = state.getFluidState();
                        if (!fluidState.isEmpty()) {
                            onSectionFluid(fluidModelSet, fluidState);
                            Mc264FluidsClient.onTesselateFluid(fluidRenderer, region, cursor, outputs, state, fluidState);
                        }
                        if (state.getRenderShape() == RenderShape.MODEL) {
                            ModelEntry me = ctx.getModelEntry(blockModelSet, cutoutLeaves, state);
                            BlockQuadOutput qOut = me.forceOpaque ? outputs.solidOut : outputs.blockOut;
                            if (me.isMarrowBlock) {
                                Mc264MimicModels.onTesselateBlock(
                                    modelBlockRenderer, qOut, x, y, z, region, cursor, state, me.model, state.getSeed(cursor)
                                );
                            } else {
                                long seed = me.isSingleVariant ? 0L : state.getSeed(cursor);
                                modelBlockRenderer.tesselateBlock(
                                    qOut, x, y, z, region, cursor, state, me.model, seed
                                );
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            rethrowTesselateCrash(t, region, cursor, curState);
        }
        return solidCount;
    }

    /**
     * Resolves a {@link VisibilitySet} directly from {@code opaqueBits} (indexed by
     * {@code (y << 8) | (z << 4) | x}) without allocating {@link VisGraph}, {@code BitSet(4096)},
     * {@code EnumSet}, or {@code IntArrayFIFOQueue}. Mutates {@code opaqueBits} during BFS.
     */
    static VisibilitySet resolveVisibilitySetFast(
        CompileContext ctx,
        long[] opaqueBits,
        int solidCount
    ) {
        if (solidCount < 256) {
            if (STATS_ENABLED) {
                STAT_VIS_FAST_OPEN.incrementAndGet();
            }
            VisibilitySet vis = new VisibilitySet();
            vis.setAll(true);
            return vis;
        }
        if (solidCount >= 4096) {
            if (STATS_ENABLED) {
                STAT_VIS_FAST_SOLID.incrementAndGet();
            }
            return new VisibilitySet();
        }
        int[] queue = ctx.visQueue;
        if (queue == null) {
            queue = new int[4096];
            ctx.visQueue = queue;
        }
        if (STATS_ENABLED) {
            STAT_VIS_FAST_BFS.incrementAndGet();
        }
        long visBits = ClientArrivalAccel.computeVisibilityBitsFromOpaque(opaqueBits, solidCount, queue);
        VisibilitySet vis = new VisibilitySet();
        applyVisibilityBits(vis, visBits);
        return vis;
    }

    /** Populates {@code vis} from a symmetric 36-bit visibility matrix. */
    static void applyVisibilityBits(VisibilitySet vis, long visBits) {
        if (visBits == ClientArrivalAccel.ALL_VIS_BITS) {
            vis.setAll(true);
            return;
        }
        if (visBits == 0L) {
            return;
        }
        Direction[] dirs = DirectionHolder.VALUES;
        for (int d1 = 0; d1 < 6; d1++) {
            int row = (int) ((visBits >>> (d1 * 6 + d1)) & (0x3FL >>> d1));
            if (row == 0) {
                continue;
            }
            Direction dir1 = dirs[d1];
            while (row != 0) {
                int off = Integer.numberOfTrailingZeros(row);
                vis.set(dir1, dirs[d1 + off], true);
                row &= row - 1;
            }
        }
    }

    private static SectionCompiler.Results finishEmptySection(byte[] occCounts) {
        if (STATS_ENABLED) {
            STAT_EMPTY_SECTIONS_SKIPPED.incrementAndGet();
        }
        SectionCompiler.Results results = new SectionCompiler.Results();
        VisibilitySet vis = new VisibilitySet();
        vis.setAll(true);
        results.visibilitySet = vis;
        onSectionCompileEnd(results);
        return results;
    }

    private static SectionCompiler.Results finishAllSolidHiddenSection(byte[] occCounts, BlockState uniformState) {
        if (STATS_ENABLED) {
            STAT_SOLID_SECTIONS_SKIPPED.incrementAndGet();
        }
        if (occCounts != null && uniformState.canOcclude() && uniformState.getRenderShape() == RenderShape.MODEL) {
            Arrays.fill(occCounts, (byte) 16);
        }
        SectionCompiler.Results results = new SectionCompiler.Results();
        VisibilitySet vis = new VisibilitySet();
        vis.setAll(false);
        results.visibilitySet = vis;
        onSectionCompileEnd(results);
        return results;
    }

    private static BlockState extractUniformState(PalettedContainer<BlockState> container, Object[] snap) {
        if (container instanceof MarrowPalettedContainerAccess acc) {
            acc.marrow$snapshotData(snap);
            Object pal = snap[0];
            Object sto = snap[1];
            snap[0] = null;
            snap[1] = null;
            if (pal instanceof SingleValuePalette<?> svp && sto instanceof ZeroBitStorage) {
                return (BlockState) svp.valueFor(0);
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static boolean areSixNeighborsUniformSolid(
        Object[] sections, int rx, int ry, int rz, Object[] snap
    ) {
        return isUniformSolidNeighbor(sections, rx - 1, ry, rz, snap)
            && isUniformSolidNeighbor(sections, rx + 1, ry, rz, snap)
            && isUniformSolidNeighbor(sections, rx, ry - 1, rz, snap)
            && isUniformSolidNeighbor(sections, rx, ry + 1, rz, snap)
            && isUniformSolidNeighbor(sections, rx, ry, rz - 1, snap)
            && isUniformSolidNeighbor(sections, rx, ry, rz + 1, snap);
    }

    @SuppressWarnings("unchecked")
    private static boolean isUniformSolidNeighbor(
        Object[] sections, int nx, int ny, int nz, Object[] snap
    ) {
        if (nx < 0 || nx >= 3 || ny < 0 || ny >= 3 || nz < 0 || nz >= 3) {
            return false;
        }
        int idx = nx + ny * 3 + nz * 9;
        if (idx < 0 || idx >= sections.length) {
            return false;
        }
        Object raw = sections[idx];
        if (!(raw instanceof SectionCopyAccess sca)) {
            return false;
        }
        PalettedContainer<BlockState> c = (PalettedContainer<BlockState>) sca.marrow$section();
        if (c == null) {
            return false;
        }
        BlockState uniform = extractUniformState(c, snap);
        return uniform != null && uniform.isSolidRender();
    }

    private static boolean areSixNeighborsSolidRender(
        RegionBlockCache rbc, int idx, int wx, int wy, int wz
    ) {
        return rbc.getAt(idx - 400, wx, wy - 1, wz).isSolidRender()
            && rbc.getAt(idx + 400, wx, wy + 1, wz).isSolidRender()
            && rbc.getAt(idx - 20, wx, wy, wz - 1).isSolidRender()
            && rbc.getAt(idx + 20, wx, wy, wz + 1).isSolidRender()
            && rbc.getAt(idx - 1, wx - 1, wy, wz).isSolidRender()
            && rbc.getAt(idx + 1, wx + 1, wy, wz).isSolidRender();
    }

    private static boolean isInteriorFluidBuried(
        byte[] cIds, byte[] pFlags, Fluid[] pFluids, Fluid fluidType, int cIdx
    ) {
        if (pFluids[cIds[cIdx + 256] & 0xFF] != fluidType) {
            return false;
        }
        int pid;
        pid = cIds[cIdx - 256] & 0xFF;
        if ((pFlags[pid] & RegionBlockCache.PAL_FLAG_SOLID) == 0 && pFluids[pid] != fluidType) return false;
        pid = cIds[cIdx - 16] & 0xFF;
        if ((pFlags[pid] & RegionBlockCache.PAL_FLAG_SOLID) == 0 && pFluids[pid] != fluidType) return false;
        pid = cIds[cIdx + 16] & 0xFF;
        if ((pFlags[pid] & RegionBlockCache.PAL_FLAG_SOLID) == 0 && pFluids[pid] != fluidType) return false;
        pid = cIds[cIdx - 1] & 0xFF;
        if ((pFlags[pid] & RegionBlockCache.PAL_FLAG_SOLID) == 0 && pFluids[pid] != fluidType) return false;
        pid = cIds[cIdx + 1] & 0xFF;
        return (pFlags[pid] & RegionBlockCache.PAL_FLAG_SOLID) != 0 || pFluids[pid] == fluidType;
    }

    private static boolean isFluidCompletelyBuried(
        RegionBlockCache rbc, Fluid fluidType, int idx, int wx, int wy, int wz
    ) {
        if (rbc.getAt(idx + 400, wx, wy + 1, wz).getFluidState().getType() != fluidType) {
            return false;
        }
        BlockState s;
        s = rbc.getAt(idx - 400, wx, wy - 1, wz);
        if (!s.isSolidRender() && s.getFluidState().getType() != fluidType) return false;
        s = rbc.getAt(idx - 20, wx, wy, wz - 1);
        if (!s.isSolidRender() && s.getFluidState().getType() != fluidType) return false;
        s = rbc.getAt(idx + 20, wx, wy, wz + 1);
        if (!s.isSolidRender() && s.getFluidState().getType() != fluidType) return false;
        s = rbc.getAt(idx - 1, wx - 1, wy, wz);
        if (!s.isSolidRender() && s.getFluidState().getType() != fluidType) return false;
        s = rbc.getAt(idx + 1, wx + 1, wy, wz);
        return s.isSolidRender() || s.getFluidState().getType() == fluidType;
    }

    // -------------------------------------------------------------------------
    // 5b. Zero-BlockPos-allocating FluidRenderer.tesselate fast path
    // -------------------------------------------------------------------------

    private static boolean isFluidFaceOccludedByState(Direction dir, float height, BlockState state) {
        VoxelShape shape = state.getFaceOcclusionShape(dir.getOpposite());
        if (shape == Shapes.empty()) {
            return false;
        }
        if (shape == Shapes.block()) {
            return dir != Direction.UP || height == 1.0f;
        }
        return Shapes.blockOccludes(Shapes.box(0.0, 0.0, 0.0, 1.0, height, 1.0), shape, dir);
    }

    private static final float FULL_FLUID_OWN_HEIGHT = 8.0f / 9.0f;
    // Bit-exact IEEE-754 result of FluidRenderer.calculateAverageHeight(8/9, 8/9, 8/9, 8/9).
    private static final float FLAT_FULL_FLUID_AVG_HEIGHT =
        (((FULL_FLUID_OWN_HEIGHT * 10.0f) + (FULL_FLUID_OWN_HEIGHT * 10.0f)
            + (FULL_FLUID_OWN_HEIGHT * 10.0f) + (FULL_FLUID_OWN_HEIGHT * 10.0f)) / 40.0f);

    static CompileContext compileContextForTest() {
        return TL_COMPILE.get();
    }

    static boolean isVanillaFlowingFluid(Fluid fluidType) {
        Class<?> cls = fluidType.getClass();
        return cls == WaterFluid.class || cls == LavaFluid.class;
    }

    private static boolean shouldRenderFluidFace(
        Fluid fluidType, BlockState selfState, Direction dir, FluidState neighborFluid
    ) {
        return neighborFluid.getType() != fluidType
            && !isFluidFaceOccludedByState(dir.getOpposite(), 1.0f, selfState);
    }

    @SuppressWarnings("deprecation")
    private static float getFluidHeightFast(
        RegionBlockCache rbc, Fluid fluidType, int x, int y, int z, int idx,
        BlockState state, FluidState fluidState
    ) {
        if (fluidState.getType() == fluidType) {
            BlockState above = rbc.getAt(idx + 400, x, y + 1, z);
            if (above.getFluidState().getType() == fluidType) {
                return 1.0f;
            }
            return fluidState.getOwnHeight();
        }
        return !state.isSolid() ? 0.0f : -1.0f;
    }

    private static float calcFlatCornerHeightFast(
        RegionBlockCache rbc, Fluid fluidType, FluidState selfFluid, float hCenter,
        int dx, int dy, int dz, int diagIdx
    ) {
        BlockState diagState = rbc.getAt(diagIdx, dx, dy, dz);
        if (diagState.getFluidState() == selfFluid
            && rbc.getAt(diagIdx + 400, dx, dy + 1, dz).getFluidState().getType() != fluidType) {
            return FLAT_FULL_FLUID_AVG_HEIGHT;
        }
        return calcAvgFluidHeightFast(rbc, fluidType, hCenter, hCenter, hCenter, dx, dy, dz, diagIdx);
    }

    private static float vanillaFlowDiff(
        RegionBlockCache rbc, Fluid fluidType, float selfH,
        int nx, int ny, int nz, int nIdx, BlockState nState, FluidState nFluid
    ) {
        if (nFluid.isEmpty()) {
            FluidState belowFluid = rbc.getAt(nIdx - 400, nx, ny - 1, nz).getFluidState();
            if (belowFluid.getType() == fluidType && !nState.is(BlockTags.BLOCKS_FLUID_FLOW)) {
                float nbH = belowFluid.getOwnHeight();
                if (nbH > 0.0f) {
                    return selfH - (nbH - 0.8888889f);
                }
            }
            return 0.0f;
        }
        if (nFluid.getType() != fluidType) {
            return 0.0f;
        }
        float nbH = nFluid.getOwnHeight();
        return nbH > 0.0f ? (selfH - nbH) : 0.0f;
    }

    private static boolean shouldRenderBackwardUpFaceFast(
        RegionBlockCache rbc, Fluid fluidType, BlockState upState,
        int idx, int wx, int wy, int wz
    ) {
        // FluidState is final; renderUp already proved upFluid.getType() != fluidType.
        if (!upState.isSolidRender()) {
            return true;
        }
        int upBase = idx + 400;
        int uy = wy + 1;
        for (int ddz = -1; ddz <= 1; ddz++) {
            int zRow = upBase + ddz * 20;
            int nz = wz + ddz;
            for (int ddx = -1; ddx <= 1; ddx++) {
                if (ddx == 0 && ddz == 0) {
                    continue;
                }
                BlockState s = rbc.getAt(zRow + ddx, wx + ddx, uy, nz);
                if (s.getFluidState().getType() != fluidType && !s.isSolidRender()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static float calcAvgFluidHeightFast(
        RegionBlockCache rbc, Fluid fluidType,
        float hCenter, float hA, float hB,
        int dx, int dy, int dz, int diagIdx
    ) {
        if (hB >= 1.0f || hA >= 1.0f) {
            return 1.0f;
        }
        float sum = 0.0f;
        float weight = 0.0f;
        if (hB > 0.0f || hA > 0.0f) {
            BlockState diagState = rbc.getAt(diagIdx, dx, dy, dz);
            float hDiag = getFluidHeightFast(rbc, fluidType, dx, dy, dz, diagIdx, diagState, diagState.getFluidState());
            if (hDiag >= 1.0f) {
                return 1.0f;
            }
            if (hDiag >= 0.8f) { sum += hDiag * 10.0f; weight += 10.0f; }
            else if (hDiag >= 0.0f) { sum += hDiag; weight += 1.0f; }
        }
        if (hCenter >= 0.8f) { sum += hCenter * 10.0f; weight += 10.0f; }
        else if (hCenter >= 0.0f) { sum += hCenter; weight += 1.0f; }
        if (hB >= 0.8f) { sum += hB * 10.0f; weight += 10.0f; }
        else if (hB >= 0.0f) { sum += hB; weight += 1.0f; }
        if (hA >= 0.8f) { sum += hA * 10.0f; weight += 10.0f; }
        else if (hA >= 0.0f) { sum += hA; weight += 1.0f; }
        return sum / weight;
    }

    private static int getFluidLightFast(
        BlockAndTintGetter region, RegionBlockCache rbc, FastLightCache flc, BlockPos.MutableBlockPos scratchPos,
        int x, int y, int z, int idx, BlockState state, BlockState aboveState
    ) {
        int lightSelf;
        int lightAbove;
        if (flc != null && flc.enabled && flc.anchored && flc.lastGetter == region
            && flc.baseX == rbc.baseX && flc.baseY == rbc.baseY && flc.baseZ == rbc.baseZ) {
            lightSelf = flc.getLightCoordsAt(region, state, idx, x, y, z, scratchPos);
            lightAbove = flc.getLightCoordsAt(region, aboveState, idx + 400, x, y + 1, z, scratchPos);
        } else {
            lightSelf = LightCoordsUtil.getLightCoords(region, scratchPos.set(x, y, z));
            lightAbove = LightCoordsUtil.getLightCoords(region, scratchPos.set(x, y + 1, z));
        }
        return LightCoordsUtil.max(lightSelf, lightAbove);
    }

    private static void emitFluidQuadUncached(
        ChunkSectionLayer layer, FluidRenderer.Output out,
        float ox, float oy, float oz,
        float x0, float y0, float z0, long uv0,
        float x1, float y1, float z1, long uv1,
        float x2, float y2, float z2, long uv2,
        float x3, float y3, float z3, long uv3,
        int tint, int shade, int light,
        Direction dir, boolean doubleSided
    ) {
        Vector3f p0 = new Vector3f(x0, y0, z0);
        Vector3f p1 = new Vector3f(x1, y1, z1);
        Vector3f p2 = new Vector3f(x2, y2, z2);
        Vector3f p3 = new Vector3f(x3, y3, z3);
        BakedQuad q = new BakedQuad(p0, p1, p2, p3, uv0, uv1, uv2, uv3, dir, null);
        out.put(layer, ox, oy, oz, q, tint, shade, light);
        if (doubleSided) {
            BakedQuad back = new BakedQuad(p0, p3, p2, p1, uv0, uv3, uv2, uv1, dir.getOpposite(), null);
            out.put(layer, ox, oy, oz, back, tint, shade, light);
        }
    }

    private static void emitFluidQuadCached(
        CompileContext ctx, FluidQuadCache fqc,
        ChunkSectionLayer layer, FluidRenderer.Output out,
        float ox, float oy, float oz,
        float x0, float y0, float z0, long uv0,
        float x1, float y1, float z1, long uv1,
        float x2, float y2, float z2, long uv2,
        float x3, float y3, float z3, long uv3,
        int tint, int shade, int light,
        Direction dir, boolean doubleSided
    ) {
        BakedQuad fwd = fqc.getOrCreate(
            x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3,
            uv0, uv1, uv2, uv3, dir
        );
        if (fwd == null) {
            emitFluidQuadUncached(
                layer, out, ox, oy, oz,
                x0, y0, z0, uv0, x1, y1, z1, uv1, x2, y2, z2, uv2, x3, y3, z3, uv3,
                tint, shade, light, dir, doubleSided
            );
            return;
        }
        ctx.canonicalFluidQuad = fwd;
        try {
            out.put(layer, ox, oy, oz, fwd, tint, shade, light);
            if (doubleSided) {
                Direction opp = dir.getOpposite();
                BakedQuad back = fqc.getOrCreateBack(fwd, uv0, uv3, uv2, uv1, opp);
                if (back != null) {
                    ctx.canonicalFluidQuad = back;
                    out.put(layer, ox, oy, oz, back, tint, shade, light);
                } else {
                    ctx.canonicalFluidQuad = null;
                    BakedQuad freshBack = new BakedQuad(
                        fwd.position0(), fwd.position3(), fwd.position2(), fwd.position1(),
                        uv0, uv3, uv2, uv1, opp, null
                    );
                    out.put(layer, ox, oy, oz, freshBack, tint, shade, light);
                }
            }
        } finally {
            ctx.canonicalFluidQuad = null;
        }
    }

    static void tesselateFluidFast(
        FluidStateModelSet fluidModelSet,
        BlockAndTintGetter region,
        RegionBlockCache rbc,
        FastLightCache flc,
        BlockPos pos,
        BlockPos.MutableBlockPos scratchPos,
        int wx, int wy, int wz,
        int lx, int ly, int lz,
        int idx,
        FluidRenderer.Output out,
        BlockState blockState,
        FluidState fluidState
    ) {
        tesselateFluidFast(
            TL_COMPILE.get(), fluidModelSet, region, rbc, flc, pos, scratchPos,
            wx, wy, wz, lx, ly, lz, idx, out, blockState, fluidState, !DISABLE_FLUID_QUAD_CACHE
        );
    }

    static void tesselateFluidFast(
        CompileContext ctx,
        FluidStateModelSet fluidModelSet,
        BlockAndTintGetter region,
        RegionBlockCache rbc,
        FastLightCache flc,
        BlockPos pos,
        BlockPos.MutableBlockPos scratchPos,
        int wx, int wy, int wz,
        int lx, int ly, int lz,
        int idx,
        FluidRenderer.Output out,
        BlockState blockState,
        FluidState fluidState,
        boolean useQuadCache
    ) {
        Fluid fluidType = fluidState.getType();
        BlockState downState = rbc.getAt(idx - 400, wx, wy - 1, wz);
        FluidState downFluid = downState.getFluidState();
        BlockState upState = rbc.getAt(idx + 400, wx, wy + 1, wz);
        FluidState upFluid = upState.getFluidState();
        BlockState northState = rbc.getAt(idx - 20, wx, wy, wz - 1);
        FluidState northFluid = northState.getFluidState();
        BlockState southState = rbc.getAt(idx + 20, wx, wy, wz + 1);
        FluidState southFluid = southState.getFluidState();
        BlockState westState = rbc.getAt(idx - 1, wx - 1, wy, wz);
        FluidState westFluid = westState.getFluidState();
        BlockState eastState = rbc.getAt(idx + 1, wx + 1, wy, wz);
        FluidState eastFluid = eastState.getFluidState();

        boolean renderUp = upFluid.getType() != fluidType;
        boolean renderDown = shouldRenderFluidFace(fluidType, blockState, Direction.DOWN, downFluid)
            && !isFluidFaceOccludedByState(Direction.DOWN, 0.8888889f, downState);
        boolean renderNorth = shouldRenderFluidFace(fluidType, blockState, Direction.NORTH, northFluid);
        boolean renderSouth = shouldRenderFluidFace(fluidType, blockState, Direction.SOUTH, southFluid);
        boolean renderWest = shouldRenderFluidFace(fluidType, blockState, Direction.WEST, westFluid);
        boolean renderEast = shouldRenderFluidFace(fluidType, blockState, Direction.EAST, eastFluid);
        if (!renderUp && !renderDown && !renderEast && !renderWest && !renderNorth && !renderSouth) {
            return;
        }

        FluidQuadCache fqc = useQuadCache ? ctx.fluidQuadCache : null;
        FluidModel model;
        CardinalLighting cl = region.cardinalLighting();
        if (fqc != null) {
            model = fqc.resolveModel(fluidModelSet, fluidType, fluidState);
            fqc.resolveShades(cl);
        } else {
            model = fluidModelSet.get(fluidState);
        }
        ChunkSectionLayer layer = model.layer();
        BlockTintSource tintSource = model.tintSource();
        int tint = tintSource != null ? tintSource.colorInWorld(blockState, region, pos) : -1;

        float hCenter = !renderUp ? 1.0f : fluidState.getOwnHeight();
        float hNE, hNW, hSE, hSW;
        if (hCenter >= 1.0f) {
            hNE = 1.0f;
            hNW = 1.0f;
            hSE = 1.0f;
            hSW = 1.0f;
        } else {
            float hN = getFluidHeightFast(rbc, fluidType, wx, wy, wz - 1, idx - 20, northState, northFluid);
            float hS = getFluidHeightFast(rbc, fluidType, wx, wy, wz + 1, idx + 20, southState, southFluid);
            float hE = getFluidHeightFast(rbc, fluidType, wx + 1, wy, wz, idx + 1, eastState, eastFluid);
            float hW = getFluidHeightFast(rbc, fluidType, wx - 1, wy, wz, idx - 1, westState, westFluid);
            if (useQuadCache
                && hCenter == FULL_FLUID_OWN_HEIGHT
                && hN == FULL_FLUID_OWN_HEIGHT
                && hS == FULL_FLUID_OWN_HEIGHT
                && hE == FULL_FLUID_OWN_HEIGHT
                && hW == FULL_FLUID_OWN_HEIGHT) {
                hNE = calcFlatCornerHeightFast(rbc, fluidType, fluidState, hCenter, wx + 1, wy, wz - 1, idx - 19);
                hNW = calcFlatCornerHeightFast(rbc, fluidType, fluidState, hCenter, wx - 1, wy, wz - 1, idx - 21);
                hSE = calcFlatCornerHeightFast(rbc, fluidType, fluidState, hCenter, wx + 1, wy, wz + 1, idx + 21);
                hSW = calcFlatCornerHeightFast(rbc, fluidType, fluidState, hCenter, wx - 1, wy, wz + 1, idx + 19);
            } else {
                hNE = calcAvgFluidHeightFast(rbc, fluidType, hCenter, hN, hE, wx + 1, wy, wz - 1, idx - 19);
                hNW = calcAvgFluidHeightFast(rbc, fluidType, hCenter, hN, hW, wx - 1, wy, wz - 1, idx - 21);
                hSE = calcAvgFluidHeightFast(rbc, fluidType, hCenter, hS, hE, wx + 1, wy, wz + 1, idx + 21);
                hSW = calcAvgFluidHeightFast(rbc, fluidType, hCenter, hS, hW, wx - 1, wy, wz + 1, idx + 19);
            }
        }

        float ox = (float) lx;
        float oy = (float) ly;
        float oz = (float) lz;
        float yMin = renderDown ? 0.001f : 0.0f;
        int selfLight = -1;

        if (renderUp
            && !isFluidFaceOccludedByState(
                Direction.UP, Math.min(Math.min(hNW, hSW), Math.min(hSE, hNE)), upState)) {
            hNW -= 0.001f;
            hSW -= 0.001f;
            hSE -= 0.001f;
            hNE -= 0.001f;
            selfLight = getFluidLightFast(region, rbc, flc, scratchPos, wx, wy, wz, idx, blockState, upState);
            emitFluidUpFace(
                ctx, fqc, layer, out, model, region, rbc, pos, scratchPos, wx, wy, wz, idx,
                ox, oy, oz, hCenter, hNW, hSW, hSE, hNE, tint, cl, selfLight,
                fluidType, fluidState, upState, northState, northFluid, eastState, eastFluid,
                southState, southFluid, westState, westFluid
            );
        }

        if (renderDown) {
            emitFluidDownFace(
                ctx, fqc, layer, out, model, region, rbc, flc, scratchPos, wx, wy, wz, idx,
                ox, oy, oz, yMin, tint, cl, downState, blockState
            );
        }

        if (!renderNorth && !renderEast && !renderSouth && !renderWest) {
            return;
        }
        int sideLight = selfLight != -1
            ? selfLight
            : getFluidLightFast(region, rbc, flc, scratchPos, wx, wy, wz, idx, blockState, upState);
        emitFluidSideFaces(
            ctx, fqc, layer, out, model, ox, oy, oz, yMin, hNW, hNE, hSE, hSW, tint, cl, sideLight,
            renderNorth, renderEast, renderSouth, renderWest, northState, eastState, southState, westState
        );
    }

    private static void emitFluidUpFace(
        CompileContext ctx, FluidQuadCache fqc,
        ChunkSectionLayer layer, FluidRenderer.Output out, FluidModel model,
        BlockAndTintGetter region, RegionBlockCache rbc, BlockPos pos, BlockPos.MutableBlockPos scratchPos,
        int wx, int wy, int wz, int idx,
        float ox, float oy, float oz,
        float selfHeight,
        float hNW, float hSW, float hSE, float hNE,
        int tint, CardinalLighting cl, int selfLight,
        Fluid fluidType, FluidState fluidState, BlockState upState,
        BlockState northState, FluidState northFluid,
        BlockState eastState, FluidState eastFluid,
        BlockState southState, FluidState southFluid,
        BlockState westState, FluidState westFluid
    ) {
        boolean stillFlow;
        double flowX = 0.0;
        double flowZ = 0.0;
        if (fqc != null && isVanillaFlowingFluid(fluidType)) {
            if (northFluid == fluidState && southFluid == fluidState
                && westFluid == fluidState && eastFluid == fluidState) {
                stillFlow = true;
                if (STATS_ENABLED) STAT_FLUID_STILL_FAST.incrementAndGet();
            } else {
                float diffN = vanillaFlowDiff(rbc, fluidType, selfHeight, wx, wy, wz - 1, idx - 20, northState, northFluid);
                float diffE = vanillaFlowDiff(rbc, fluidType, selfHeight, wx + 1, wy, wz, idx + 1, eastState, eastFluid);
                float diffS = vanillaFlowDiff(rbc, fluidType, selfHeight, wx, wy, wz + 1, idx + 20, southState, southFluid);
                float diffW = vanillaFlowDiff(rbc, fluidType, selfHeight, wx - 1, wy, wz, idx - 1, westState, westFluid);
                double vx = 0.0;
                double vz = 0.0;
                if (diffN != 0.0f) vz += (double) (-diffN);
                if (diffE != 0.0f) vx += (double) diffE;
                if (diffS != 0.0f) vz += (double) diffS;
                if (diffW != 0.0f) vx += (double) (-diffW);
                if (vx == 0.0 && vz == 0.0) {
                    stillFlow = true;
                    if (STATS_ENABLED) STAT_FLUID_STILL_FAST.incrementAndGet();
                } else if (!fluidState.isFalling()) {
                    double len = Math.sqrt(vx * vx + vz * vz);
                    if (len < 1.0E-5F) {
                        stillFlow = true;
                        if (STATS_ENABLED) STAT_FLUID_STILL_FAST.incrementAndGet();
                    } else {
                        flowX = vx / len;
                        flowZ = vz / len;
                        stillFlow = false;
                    }
                } else {
                    Vec3 flow = fluidState.getFlow(region, pos);
                    flowX = flow.x;
                    flowZ = flow.z;
                    stillFlow = flowX == 0.0 && flowZ == 0.0;
                }
            }
        } else {
            Vec3 flow = fluidState.getFlow(region, pos);
            flowX = flow.x;
            flowZ = flow.z;
            stillFlow = flowX == 0.0 && flowZ == 0.0;
        }

        int upShade = fqc != null ? fqc.secUpShade : (Math.round(cl.up() * 255.0f) & 0xFF);
        boolean backUp = fqc != null
            ? shouldRenderBackwardUpFaceFast(rbc, fluidType, upState, idx, wx, wy, wz)
            : fluidState.shouldRenderBackwardUpFace(region, scratchPos.set(wx, wy + 1, wz));

        if (fqc != null) {
            if (stillFlow && hNW == hSW && hSW == hSE && hSE == hNE) {
                long uv0 = fqc.secStillUpUv0;
                long uv1 = fqc.secStillUpUv1;
                long uv2 = fqc.secStillUpUv2;
                long uv3 = fqc.secStillUpUv3;
                if (fqc.getOrCreateFlatUpPair(hNW, uv0, uv1, uv2, uv3, backUp)) {
                    BakedQuad fwd = fqc.pairFwd;
                    BakedQuad back = fqc.pairBack;
                    ctx.canonicalFluidQuad = fwd;
                    try {
                        out.put(layer, ox, oy, oz, fwd, tint, upShade, selfLight);
                        if (backUp) {
                            if (back != null) {
                                ctx.canonicalFluidQuad = back;
                                out.put(layer, ox, oy, oz, back, tint, upShade, selfLight);
                            } else {
                                ctx.canonicalFluidQuad = null;
                                BakedQuad freshBack = new BakedQuad(
                                    fwd.position0(), fwd.position3(), fwd.position2(), fwd.position1(),
                                    uv0, uv3, uv2, uv1, Direction.DOWN, null
                                );
                                out.put(layer, ox, oy, oz, freshBack, tint, upShade, selfLight);
                            }
                        }
                    } finally {
                        ctx.canonicalFluidQuad = null;
                    }
                    return;
                }
                emitFluidQuadUncached(
                    layer, out, ox, oy, oz,
                    0.0f, hNW, 0.0f, uv0,
                    0.0f, hSW, 1.0f, uv1,
                    1.0f, hSE, 1.0f, uv2,
                    1.0f, hNE, 0.0f, uv3,
                    tint, upShade, selfLight, Direction.UP, backUp
                );
                return;
            }
            long uv0, uv1, uv2, uv3;
            if (stillFlow) {
                uv0 = fqc.secStillUpUv0;
                uv1 = fqc.secStillUpUv1;
                uv2 = fqc.secStillUpUv2;
                uv3 = fqc.secStillUpUv3;
            } else {
                float angle = (float) Mth.atan2(flowZ, flowX) - 1.5707964f;
                float sin = Mth.sin(angle) * 0.25f;
                float cos = Mth.cos(angle) * 0.25f;
                TextureAtlasSprite sprite = fqc.secFlowSprite;
                uv0 = UVPair.pack(sprite.getU(0.5f + (-cos - sin)), sprite.getV(0.5f + (-cos + sin)));
                uv1 = UVPair.pack(sprite.getU(0.5f + (-cos + sin)), sprite.getV(0.5f + (cos + sin)));
                uv2 = UVPair.pack(sprite.getU(0.5f + (cos + sin)), sprite.getV(0.5f + (cos - sin)));
                uv3 = UVPair.pack(sprite.getU(0.5f + (cos - sin)), sprite.getV(0.5f + (-cos - sin)));
            }
            emitFluidQuadCached(
                ctx, fqc, layer, out, ox, oy, oz,
                0.0f, hNW, 0.0f, uv0,
                0.0f, hSW, 1.0f, uv1,
                1.0f, hSE, 1.0f, uv2,
                1.0f, hNE, 0.0f, uv3,
                tint, upShade, selfLight, Direction.UP, backUp
            );
            return;
        }

        long uv0, uv1, uv2, uv3;
        if (stillFlow) {
            TextureAtlasSprite sprite = model.stillMaterial().sprite();
            float u0 = sprite.getU0();
            float v0 = sprite.getV0();
            float u1 = sprite.getU1();
            float v1 = sprite.getV1();
            uv0 = UVPair.pack(u0, v0);
            uv1 = UVPair.pack(u0, v1);
            uv2 = UVPair.pack(u1, v1);
            uv3 = UVPair.pack(u1, v0);
        } else {
            float angle = (float) Mth.atan2(flowZ, flowX) - 1.5707964f;
            float sin = Mth.sin(angle) * 0.25f;
            float cos = Mth.cos(angle) * 0.25f;
            TextureAtlasSprite sprite = model.flowingMaterial().sprite();
            uv0 = UVPair.pack(sprite.getU(0.5f + (-cos - sin)), sprite.getV(0.5f + (-cos + sin)));
            uv1 = UVPair.pack(sprite.getU(0.5f + (-cos + sin)), sprite.getV(0.5f + (cos + sin)));
            uv2 = UVPair.pack(sprite.getU(0.5f + (cos + sin)), sprite.getV(0.5f + (cos - sin)));
            uv3 = UVPair.pack(sprite.getU(0.5f + (cos - sin)), sprite.getV(0.5f + (-cos - sin)));
        }
        emitFluidQuadUncached(
            layer, out, ox, oy, oz,
            0.0f, hNW, 0.0f, uv0,
            0.0f, hSW, 1.0f, uv1,
            1.0f, hSE, 1.0f, uv2,
            1.0f, hNE, 0.0f, uv3,
            tint, upShade, selfLight, Direction.UP, backUp
        );
    }

    private static void emitFluidDownFace(
        CompileContext ctx, FluidQuadCache fqc,
        ChunkSectionLayer layer, FluidRenderer.Output out, FluidModel model,
        BlockAndTintGetter region, RegionBlockCache rbc, FastLightCache flc, BlockPos.MutableBlockPos scratchPos,
        int wx, int wy, int wz, int idx,
        float ox, float oy, float oz, float yMin,
        int tint, CardinalLighting cl, BlockState downState, BlockState blockState
    ) {
        int downLight = getFluidLightFast(region, rbc, flc, scratchPos, wx, wy - 1, wz, idx - 400, downState, blockState);
        if (fqc != null) {
            int downShade = fqc.secDownShade;
            long uv0 = fqc.secStillDownUv0;
            long uv1 = fqc.secStillDownUv1;
            long uv2 = fqc.secStillDownUv2;
            long uv3 = fqc.secStillDownUv3;
            BakedQuad q = fqc.getOrCreateFlatDown(yMin, uv0, uv1, uv2, uv3);
            if (q != null) {
                ctx.canonicalFluidQuad = q;
                try {
                    out.put(layer, ox, oy, oz, q, tint, downShade, downLight);
                } finally {
                    ctx.canonicalFluidQuad = null;
                }
                return;
            }
            emitFluidQuadUncached(
                layer, out, ox, oy, oz,
                0.0f, yMin, 0.0f, uv0,
                1.0f, yMin, 0.0f, uv1,
                1.0f, yMin, 1.0f, uv2,
                0.0f, yMin, 1.0f, uv3,
                tint, downShade, downLight, Direction.DOWN, false
            );
            return;
        }
        TextureAtlasSprite sprite = model.stillMaterial().sprite();
        float u0 = sprite.getU0();
        float u1 = sprite.getU1();
        float v0 = sprite.getV0();
        float v1 = sprite.getV1();
        int downShade = Math.round(cl.down() * 255.0f) & 0xFF;
        emitFluidQuadUncached(
            layer, out, ox, oy, oz,
            0.0f, yMin, 0.0f, UVPair.pack(u0, v0),
            1.0f, yMin, 0.0f, UVPair.pack(u1, v0),
            1.0f, yMin, 1.0f, UVPair.pack(u1, v1),
            0.0f, yMin, 1.0f, UVPair.pack(u0, v1),
            tint, downShade, downLight, Direction.DOWN, false
        );
    }

    private static void emitFluidSideFaces(
        CompileContext ctx, FluidQuadCache fqc,
        ChunkSectionLayer layer, FluidRenderer.Output out, FluidModel model,
        float ox, float oy, float oz, float yMin,
        float hNW, float hNE, float hSE, float hSW,
        int tint, CardinalLighting cl, int sideLight,
        boolean renderNorth, boolean renderEast, boolean renderSouth, boolean renderWest,
        BlockState northState, BlockState eastState, BlockState southState, BlockState westState
    ) {
        // Exact Direction.Plane.HORIZONTAL iteration order: NORTH, EAST, SOUTH, WEST.
        if (renderNorth && !isFluidFaceOccludedByState(Direction.NORTH, Math.max(hNW, hNE), northState)) {
            emitOneFluidSide(ctx, fqc, layer, out, model, ox, oy, oz, 0.0f, 1.0f, 0.001f, 0.001f, hNW, hNE, yMin,
                tint, cl, sideLight, Direction.NORTH, northState);
        }
        if (renderEast && !isFluidFaceOccludedByState(Direction.EAST, Math.max(hNE, hSE), eastState)) {
            emitOneFluidSide(ctx, fqc, layer, out, model, ox, oy, oz, 1.0f - 0.001f, 1.0f - 0.001f, 0.0f, 1.0f, hNE, hSE, yMin,
                tint, cl, sideLight, Direction.EAST, eastState);
        }
        if (renderSouth && !isFluidFaceOccludedByState(Direction.SOUTH, Math.max(hSE, hSW), southState)) {
            emitOneFluidSide(ctx, fqc, layer, out, model, ox, oy, oz, 1.0f, 0.0f, 1.0f - 0.001f, 1.0f - 0.001f, hSE, hSW, yMin,
                tint, cl, sideLight, Direction.SOUTH, southState);
        }
        if (renderWest && !isFluidFaceOccludedByState(Direction.WEST, Math.max(hSW, hNW), westState)) {
            emitOneFluidSide(ctx, fqc, layer, out, model, ox, oy, oz, 0.001f, 0.001f, 1.0f, 0.0f, hSW, hNW, yMin,
                tint, cl, sideLight, Direction.WEST, westState);
        }
    }

    private static void emitOneFluidSide(
        CompileContext ctx, FluidQuadCache fqc,
        ChunkSectionLayer layer, FluidRenderer.Output out, FluidModel model,
        float ox, float oy, float oz,
        float rx1, float rx2, float rz1, float rz2,
        float h1, float h2, float yMin,
        int tint, CardinalLighting cl, int sideLight,
        Direction dir, BlockState neighbor
    ) {
        if (fqc != null) {
            TextureAtlasSprite sprite = fqc.secFlowSprite;
            float u0 = fqc.secFlowU0;
            float u1 = fqc.secFlowU1;
            float v2 = fqc.secFlowV2;
            boolean isOverlay = false;
            if (fqc.secOverlaySprite != null) {
                Block nb = neighbor.getBlock();
                if (nb instanceof HalfTransparentBlock || nb instanceof LeavesBlock) {
                    sprite = fqc.secOverlaySprite;
                    u0 = fqc.secOverlayU0;
                    u1 = fqc.secOverlayU1;
                    v2 = fqc.secOverlayV2;
                    isOverlay = true;
                }
            }
            float v0 = sprite.getV((1.0f - h1) * 0.5f);
            float v1 = sprite.getV((1.0f - h2) * 0.5f);
            long uv0 = UVPair.pack(u0, v0);
            long uv1 = UVPair.pack(u1, v1);
            long uv2 = UVPair.pack(u1, v2);
            long uv3 = UVPair.pack(u0, v2);
            int shade = dir.getAxis() == Direction.Axis.Z ? fqc.secSideZShade : fqc.secSideXShade;
            emitFluidQuadCached(
                ctx, fqc, layer, out, ox, oy, oz,
                rx1, h1, rz1, uv0,
                rx2, h2, rz2, uv1,
                rx2, yMin, rz2, uv2,
                rx1, yMin, rz1, uv3,
                tint, shade, sideLight, dir, !isOverlay
            );
            return;
        }
        TextureAtlasSprite sprite = model.flowingMaterial().sprite();
        boolean isOverlay = false;
        Material.Baked overlayMat = model.overlayMaterial();
        if (overlayMat != null) {
            Block nb = neighbor.getBlock();
            if (nb instanceof HalfTransparentBlock || nb instanceof LeavesBlock) {
                sprite = overlayMat.sprite();
                isOverlay = true;
            }
        }
        float u0 = sprite.getU(0.0f);
        float u1 = sprite.getU(0.5f);
        float v0 = sprite.getV((1.0f - h1) * 0.5f);
        float v1 = sprite.getV((1.0f - h2) * 0.5f);
        float v2 = sprite.getV(0.5f);
        float dirShade = dir.getAxis() == Direction.Axis.Z ? cl.north() : cl.west();
        int shade = Math.round(cl.up() * dirShade * 255.0f) & 0xFF;
        emitFluidQuadUncached(
            layer, out, ox, oy, oz,
            rx1, h1, rz1, UVPair.pack(u0, v0),
            rx2, h2, rz2, UVPair.pack(u1, v1),
            rx2, yMin, rz2, UVPair.pack(u1, v2),
            rx1, yMin, rz1, UVPair.pack(u0, v2),
            tint, shade, sideLight, dir, !isOverlay
        );
    }

    // -------------------------------------------------------------------------
    // 5c. Fast non-partial full-face BlockModelLighter AO path
    // -------------------------------------------------------------------------

    // Direction index offsets in the 20x20x20 flat cache (dy*400 + dz*20 + dx).
    // Direction.ordinal(): DOWN=0, UP=1, NORTH=2, SOUTH=3, WEST=4, EAST=5.
    private static final int[] DIR_GRID_OFF = { -400, 400, -20, 20, -1, 1 };
    private static final int[] DIR_DX = { 0, 0, 0, 0, -1, 1 };
    private static final int[] DIR_DY = { -1, 1, 0, 0, 0, 0 };
    private static final int[] DIR_DZ = { 0, 0, -1, 1, 0, 0 };

    // AdjacencyInfo.corners ordinals for each face Direction.ordinal().
    private static final int[][] AO_CORNER_DIRS = {
        { 4, 5, 2, 3 }, // DOWN:  WEST, EAST, NORTH, SOUTH
        { 5, 4, 2, 3 }, // UP:    EAST, WEST, NORTH, SOUTH
        { 1, 0, 5, 4 }, // NORTH: UP, DOWN, EAST, WEST
        { 4, 5, 0, 1 }, // SOUTH: WEST, EAST, DOWN, UP
        { 1, 0, 2, 3 }, // WEST:  UP, DOWN, NORTH, SOUTH
        { 0, 1, 2, 3 }, // EAST:  DOWN, UP, NORTH, SOUTH
    };

    // AmbientVertexRemap (vert0, vert1, vert2, vert3) for each face Direction.ordinal().
    private static final int[][] AO_VERT_REMAP = {
        { 0, 1, 2, 3 }, // DOWN
        { 2, 3, 0, 1 }, // UP
        { 3, 0, 1, 2 }, // NORTH
        { 0, 1, 2, 3 }, // SOUTH
        { 3, 0, 1, 2 }, // WEST
        { 1, 2, 3, 0 }, // EAST
    };

    /**
     * Hook at the head of {@code BlockModelLighter.prepareQuadAmbientOcclusion}.
     * Accelerates non-partial full-face quads using the shared 20x20x20 {@link RegionBlockCache}
     * and {@link FastLightCache} grids with zero {@code BlockPos} allocations. Returns
     * {@code false} for partial quads or outside an active section compile to run vanilla.
     */
    public static boolean tryPrepareQuadAoFast(
        Object lightCacheObj,
        BlockAndTintGetter getter,
        BlockState state,
        BlockPos pos,
        BakedQuad quad,
        QuadInstance out
    ) {
        if (!terrainRebuildEnabled || DISABLE_FAST_AO || DISABLE_REGION_CACHE
            || !(getter instanceof RegionAccess ra)
            || !(ra.marrow$getRegionCache() instanceof RegionBlockCache rbc)
            || !(lightCacheObj instanceof MetaHolder mh)) {
            return false;
        }
        FastLightCache flc = (FastLightCache) mh.marrow$getMeta();
        if (flc == null || !flc.enabled || !flc.anchored || flc.lastGetter != getter
            || flc.baseX != rbc.baseX || flc.baseY != rbc.baseY || flc.baseZ != rbc.baseZ) {
            return false;
        }
        int wx = pos.getX();
        int wy = pos.getY();
        int wz = pos.getZ();
        int dx = wx - rbc.baseX;
        int dy = wy - rbc.baseY;
        int dz = wz - rbc.baseZ;
        if (dx < 2 || dx > 17 || dy < 2 || dy > 17 || dz < 2 || dz > 17) {
            if (STATS_ENABLED) STAT_FAST_AO_FALLBACKS.incrementAndGet();
            return false;
        }

        CompileContext ctx = TL_COMPILE.get();
        int shapeFlags = ctx.getQuadShapeFlags(quad);
        if ((shapeFlags & QUAD_FLAG_PARTIAL) != 0) {
            if (STATS_ENABLED) STAT_FAST_AO_FALLBACKS.incrementAndGet();
            return false;
        }
        boolean faceCubic;
        if ((shapeFlags & QUAD_FLAG_CUBIC_ALWAYS) != 0) {
            faceCubic = true;
        } else if ((shapeFlags & QUAD_FLAG_CUBIC_NEEDS_COLLISION) != 0) {
            faceCubic = state.isCollisionShapeFullBlock(getter, pos);
        } else {
            faceCubic = false;
        }

        Direction dir = quad.direction();
        int dOrd = dir.ordinal();
        int dirOff = DIR_GRID_OFF[dOrd];
        int posIdx = (dy * 20 + dz) * 20 + dx;
        int baseIdx = faceCubic ? (posIdx + dirOff) : posIdx;

        int[] cDirs = AO_CORNER_DIRS[dOrd];
        int c0Ord = cDirs[0], c1Ord = cDirs[1], c2Ord = cDirs[2], c3Ord = cDirs[3];
        int c0Off = DIR_GRID_OFF[c0Ord];
        int c1Off = DIR_GRID_OFF[c1Ord];
        int c2Off = DIR_GRID_OFF[c2Ord];
        int c3Off = DIR_GRID_OFF[c3Ord];

        BlockPos.MutableBlockPos scratch = ctx.aoScratchPos;
        if (DISABLE_FUSED_AO_CACHE) {
            int ddx = DIR_DX[dOrd], ddy = DIR_DY[dOrd], ddz = DIR_DZ[dOrd];
            int bx = faceCubic ? wx + ddx : wx;
            int by = faceCubic ? wy + ddy : wy;
            int bz = faceCubic ? wz + ddz : wz;
            return prepareQuadAoUnfused(
                flc, rbc, getter, state, dir, dOrd, dirOff, ddx, ddy, ddz,
                wx, wy, wz, posIdx, baseIdx, bx, by, bz, faceCubic,
                c0Ord, c1Ord, c2Ord, c3Ord, c0Off, c1Off, c2Off, c3Off,
                scratch, quad, out
            );
        }

        int sInt = flc.stamp & 0xFFFF;
        int aoValidKey = sInt | FastLightCache.AO_FLAG_HAS_SAMPLE;
        long[] aoPacked = flc.aoPacked;

        int c0Idx = baseIdx + c0Off;
        long e0 = aoPacked[c0Idx];
        if (((int) e0 & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
            e0 = flc.populateAoSample(getter, rbc, c0Idx, scratch, sInt);
        } else if (STATS_ENABLED) {
            flc.localFusedAoHits++;
        }
        int l0 = FastLightCache.unpackAoLight(e0);
        float sh0 = FastLightCache.unpackAoShade(e0);

        int c1Idx = baseIdx + c1Off;
        long e1 = aoPacked[c1Idx];
        if (((int) e1 & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
            e1 = flc.populateAoSample(getter, rbc, c1Idx, scratch, sInt);
        } else if (STATS_ENABLED) {
            flc.localFusedAoHits++;
        }
        int l1 = FastLightCache.unpackAoLight(e1);
        float sh1 = FastLightCache.unpackAoShade(e1);

        int c2Idx = baseIdx + c2Off;
        long e2 = aoPacked[c2Idx];
        if (((int) e2 & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
            e2 = flc.populateAoSample(getter, rbc, c2Idx, scratch, sInt);
        } else if (STATS_ENABLED) {
            flc.localFusedAoHits++;
        }
        int l2 = FastLightCache.unpackAoLight(e2);
        float sh2 = FastLightCache.unpackAoShade(e2);

        int c3Idx = baseIdx + c3Off;
        long e3 = aoPacked[c3Idx];
        if (((int) e3 & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
            e3 = flc.populateAoSample(getter, rbc, c3Idx, scratch, sInt);
        } else if (STATS_ENABLED) {
            flc.localFusedAoHits++;
        }
        int l3 = FastLightCache.unpackAoLight(e3);
        float sh3 = FastLightCache.unpackAoShade(e3);

        int p0Idx = c0Idx + dirOff;
        int pm0 = (int) aoPacked[p0Idx];
        boolean p0 = (pm0 & 0xFFFF) == sInt
            ? (pm0 & FastLightCache.AO_FLAG_PERMEABLE) != 0
            : flc.populatePerm(rbc, p0Idx, sInt);

        int p1Idx = c1Idx + dirOff;
        int pm1 = (int) aoPacked[p1Idx];
        boolean p1 = (pm1 & 0xFFFF) == sInt
            ? (pm1 & FastLightCache.AO_FLAG_PERMEABLE) != 0
            : flc.populatePerm(rbc, p1Idx, sInt);

        int p2Idx = c2Idx + dirOff;
        int pm2 = (int) aoPacked[p2Idx];
        boolean p2 = (pm2 & 0xFFFF) == sInt
            ? (pm2 & FastLightCache.AO_FLAG_PERMEABLE) != 0
            : flc.populatePerm(rbc, p2Idx, sInt);

        int p3Idx = c3Idx + dirOff;
        int pm3 = (int) aoPacked[p3Idx];
        boolean p3 = (pm3 & 0xFFFF) == sInt
            ? (pm3 & FastLightCache.AO_FLAG_PERMEABLE) != 0
            : flc.populatePerm(rbc, p3Idx, sInt);

        float dSh0, dSh1, dSh2, dSh3;
        int dL0, dL1, dL2, dL3;

        if (p2 || p0) {
            int dIdx = c0Idx + c2Off;
            long ed = aoPacked[dIdx];
            if (((int) ed & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
                ed = flc.populateAoSample(getter, rbc, dIdx, scratch, sInt);
            } else if (STATS_ENABLED) {
                flc.localFusedAoHits++;
            }
            dL0 = FastLightCache.unpackAoLight(ed);
            dSh0 = FastLightCache.unpackAoShade(ed);
        } else {
            dSh0 = sh0;
            dL0 = l0;
        }

        if (p3 || p0) {
            int dIdx = c0Idx + c3Off;
            long ed = aoPacked[dIdx];
            if (((int) ed & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
                ed = flc.populateAoSample(getter, rbc, dIdx, scratch, sInt);
            } else if (STATS_ENABLED) {
                flc.localFusedAoHits++;
            }
            dL1 = FastLightCache.unpackAoLight(ed);
            dSh1 = FastLightCache.unpackAoShade(ed);
        } else {
            dSh1 = sh0;
            dL1 = l0;
        }

        if (p2 || p1) {
            int dIdx = c1Idx + c2Off;
            long ed = aoPacked[dIdx];
            if (((int) ed & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
                ed = flc.populateAoSample(getter, rbc, dIdx, scratch, sInt);
            } else if (STATS_ENABLED) {
                flc.localFusedAoHits++;
            }
            dL2 = FastLightCache.unpackAoLight(ed);
            dSh2 = FastLightCache.unpackAoShade(ed);
        } else {
            // Exact vanilla BlockModelLighter behavior (uses corner 0 values when occluded).
            dSh2 = sh0;
            dL2 = l0;
        }

        if (p3 || p1) {
            int dIdx = c1Idx + c3Off;
            long ed = aoPacked[dIdx];
            if (((int) ed & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
                ed = flc.populateAoSample(getter, rbc, dIdx, scratch, sInt);
            } else if (STATS_ENABLED) {
                flc.localFusedAoHits++;
            }
            dL3 = FastLightCache.unpackAoLight(ed);
            dSh3 = FastLightCache.unpackAoShade(ed);
        } else {
            dSh3 = sh0;
            dL3 = l0;
        }

        int nIdx = posIdx + dirOff;
        int centerLight;
        float centerShade;
        if (faceCubic) {
            long en = aoPacked[nIdx];
            if (((int) en & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
                en = flc.populateAoSample(getter, rbc, nIdx, scratch, sInt);
            } else if (STATS_ENABLED) {
                flc.localFusedAoHits++;
            }
            centerLight = FastLightCache.unpackAoLight(en);
            centerShade = FastLightCache.unpackAoShade(en);
        } else {
            long ec = resolveNonCubicCenterAo(
                flc, rbc, getter, state, posIdx, nIdx, wx, wy, wz, scratch, sInt, aoValidKey
            );
            centerLight = FastLightCache.unpackAoLight(ec);
            centerShade = FastLightCache.unpackAoShade(ec);
        }

        float ao0 = (sh3 + sh0 + dSh1 + centerShade) * 0.25f;
        float ao1 = (sh2 + sh0 + dSh0 + centerShade) * 0.25f;
        float ao2 = (sh2 + sh1 + dSh2 + centerShade) * 0.25f;
        float ao3 = (sh3 + sh1 + dSh3 + centerShade) * 0.25f;

        int[] remap = AO_VERT_REMAP[dOrd];
        int v0 = remap[0], v1 = remap[1], v2 = remap[2], v3 = remap[3];
        out.setLightCoords(v0, LightCoordsUtil.smoothBlend(l3, l0, dL1, centerLight));
        out.setLightCoords(v1, LightCoordsUtil.smoothBlend(l2, l0, dL0, centerLight));
        out.setLightCoords(v2, LightCoordsUtil.smoothBlend(l2, l1, dL2, centerLight));
        out.setLightCoords(v3, LightCoordsUtil.smoothBlend(l3, l1, dL3, centerLight));
        out.setBrightness(v0, (short) ARGB.as8BitChannel(ao0));
        out.setBrightness(v1, (short) ARGB.as8BitChannel(ao1));
        out.setBrightness(v2, (short) ARGB.as8BitChannel(ao2));
        out.setBrightness(v3, (short) ARGB.as8BitChannel(ao3));

        CardinalLighting cl = getter.cardinalLighting();
        Direction shadeOverride = quad.materialInfo().shadeDirectionOverride();
        out.scaleBrightness(cl.byFace(shadeOverride != null ? shadeOverride : dir));
        if (STATS_ENABLED) flc.localFastAoHits++;
        return true;
    }

    private static long resolveNonCubicCenterAo(
        FastLightCache flc,
        RegionBlockCache rbc,
        BlockAndTintGetter getter,
        BlockState state,
        int posIdx, int nIdx,
        int wx, int wy, int wz,
        BlockPos.MutableBlockPos scratch,
        int sInt, int aoValidKey
    ) {
        long[] aoPacked = flc.aoPacked;
        long en = aoPacked[nIdx];
        int nm = (int) en;
        boolean neighborSolid = (nm & 0xFFFF) == sInt
            ? (nm & FastLightCache.AO_FLAG_SOLID) != 0
            : flc.populateSolid(rbc, nIdx, sInt);
        int centerLight;
        if (!neighborSolid) {
            en = aoPacked[nIdx];
            if (((int) en & FastLightCache.AO_SAMPLE_MASK) != aoValidKey) {
                en = flc.populateAoSample(getter, rbc, nIdx, scratch, sInt);
            } else if (STATS_ENABLED) {
                flc.localFusedAoHits++;
            }
            centerLight = FastLightCache.unpackAoLight(en);
        } else {
            // Caller-provided state may differ from region state at posIdx; never alias aoPacked[posIdx].
            centerLight = flc.getLightCoordsAt(getter, state, posIdx, wx, wy, wz, scratch);
        }
        float centerShade;
        long ep = aoPacked[posIdx];
        if (((int) ep & FastLightCache.AO_SAMPLE_MASK) == aoValidKey) {
            centerShade = FastLightCache.unpackAoShade(ep);
            if (STATS_ENABLED) flc.localFusedAoHits++;
        } else {
            BlockState centerState = rbc.getAt(posIdx, wx, wy, wz);
            centerShade = flc.getShadeAt(getter, centerState, posIdx, wx, wy, wz, scratch);
        }
        return FastLightCache.packAoEntry(sInt, centerLight, centerShade, false, false);
    }

    private static boolean prepareQuadAoUnfused(
        FastLightCache flc,
        RegionBlockCache rbc,
        BlockAndTintGetter getter,
        BlockState state,
        Direction dir, int dOrd, int dirOff, int ddx, int ddy, int ddz,
        int wx, int wy, int wz, int posIdx, int baseIdx, int bx, int by, int bz,
        boolean faceCubic,
        int c0Ord, int c1Ord, int c2Ord, int c3Ord,
        int c0Off, int c1Off, int c2Off, int c3Off,
        BlockPos.MutableBlockPos scratch,
        BakedQuad quad,
        QuadInstance out
    ) {
        int c0Idx = baseIdx + c0Off;
        int c0x = bx + DIR_DX[c0Ord], c0y = by + DIR_DY[c0Ord], c0z = bz + DIR_DZ[c0Ord];
        BlockState s0 = rbc.getAt(c0Idx, c0x, c0y, c0z);
        int l0 = flc.getLightCoordsAt(getter, s0, c0Idx, c0x, c0y, c0z, scratch);
        float sh0 = flc.getShadeAt(getter, s0, c0Idx, c0x, c0y, c0z, scratch);

        int c1Idx = baseIdx + c1Off;
        int c1x = bx + DIR_DX[c1Ord], c1y = by + DIR_DY[c1Ord], c1z = bz + DIR_DZ[c1Ord];
        BlockState s1 = rbc.getAt(c1Idx, c1x, c1y, c1z);
        int l1 = flc.getLightCoordsAt(getter, s1, c1Idx, c1x, c1y, c1z, scratch);
        float sh1 = flc.getShadeAt(getter, s1, c1Idx, c1x, c1y, c1z, scratch);

        int c2Idx = baseIdx + c2Off;
        int c2x = bx + DIR_DX[c2Ord], c2y = by + DIR_DY[c2Ord], c2z = bz + DIR_DZ[c2Ord];
        BlockState s2 = rbc.getAt(c2Idx, c2x, c2y, c2z);
        int l2 = flc.getLightCoordsAt(getter, s2, c2Idx, c2x, c2y, c2z, scratch);
        float sh2 = flc.getShadeAt(getter, s2, c2Idx, c2x, c2y, c2z, scratch);

        int c3Idx = baseIdx + c3Off;
        int c3x = bx + DIR_DX[c3Ord], c3y = by + DIR_DY[c3Ord], c3z = bz + DIR_DZ[c3Ord];
        BlockState s3 = rbc.getAt(c3Idx, c3x, c3y, c3z);
        int l3 = flc.getLightCoordsAt(getter, s3, c3Idx, c3x, c3y, c3z, scratch);
        float sh3 = flc.getShadeAt(getter, s3, c3Idx, c3x, c3y, c3z, scratch);

        boolean p0 = rbc.getAt(c0Idx + dirOff, c0x + ddx, c0y + ddy, c0z + ddz).isLightPermeable();
        boolean p1 = rbc.getAt(c1Idx + dirOff, c1x + ddx, c1y + ddy, c1z + ddz).isLightPermeable();
        boolean p2 = rbc.getAt(c2Idx + dirOff, c2x + ddx, c2y + ddy, c2z + ddz).isLightPermeable();
        boolean p3 = rbc.getAt(c3Idx + dirOff, c3x + ddx, c3y + ddy, c3z + ddz).isLightPermeable();

        float dSh0, dSh1, dSh2, dSh3;
        int dL0, dL1, dL2, dL3;

        if (p2 || p0) {
            int dIdx = c0Idx + c2Off;
            int tx = c0x + DIR_DX[c2Ord], ty = c0y + DIR_DY[c2Ord], tz = c0z + DIR_DZ[c2Ord];
            BlockState ds = rbc.getAt(dIdx, tx, ty, tz);
            dSh0 = flc.getShadeAt(getter, ds, dIdx, tx, ty, tz, scratch);
            dL0 = flc.getLightCoordsAt(getter, ds, dIdx, tx, ty, tz, scratch);
        } else {
            dSh0 = sh0;
            dL0 = l0;
        }

        if (p3 || p0) {
            int dIdx = c0Idx + c3Off;
            int tx = c0x + DIR_DX[c3Ord], ty = c0y + DIR_DY[c3Ord], tz = c0z + DIR_DZ[c3Ord];
            BlockState ds = rbc.getAt(dIdx, tx, ty, tz);
            dSh1 = flc.getShadeAt(getter, ds, dIdx, tx, ty, tz, scratch);
            dL1 = flc.getLightCoordsAt(getter, ds, dIdx, tx, ty, tz, scratch);
        } else {
            dSh1 = sh0;
            dL1 = l0;
        }

        if (p2 || p1) {
            int dIdx = c1Idx + c2Off;
            int tx = c1x + DIR_DX[c2Ord], ty = c1y + DIR_DY[c2Ord], tz = c1z + DIR_DZ[c2Ord];
            BlockState ds = rbc.getAt(dIdx, tx, ty, tz);
            dSh2 = flc.getShadeAt(getter, ds, dIdx, tx, ty, tz, scratch);
            dL2 = flc.getLightCoordsAt(getter, ds, dIdx, tx, ty, tz, scratch);
        } else {
            // Exact vanilla BlockModelLighter behavior (uses corner 0 values when occluded).
            dSh2 = sh0;
            dL2 = l0;
        }

        if (p3 || p1) {
            int dIdx = c1Idx + c3Off;
            int tx = c1x + DIR_DX[c3Ord], ty = c1y + DIR_DY[c3Ord], tz = c1z + DIR_DZ[c3Ord];
            BlockState ds = rbc.getAt(dIdx, tx, ty, tz);
            dSh3 = flc.getShadeAt(getter, ds, dIdx, tx, ty, tz, scratch);
            dL3 = flc.getLightCoordsAt(getter, ds, dIdx, tx, ty, tz, scratch);
        } else {
            dSh3 = sh0;
            dL3 = l0;
        }

        int nIdx = posIdx + dirOff;
        int nx = wx + ddx, ny = wy + ddy, nz = wz + ddz;
        BlockState neighborState = rbc.getAt(nIdx, nx, ny, nz);

        int centerLight;
        float centerShade;
        if (faceCubic) {
            centerLight = flc.getLightCoordsAt(getter, neighborState, nIdx, nx, ny, nz, scratch);
            centerShade = flc.getShadeAt(getter, neighborState, nIdx, nx, ny, nz, scratch);
        } else {
            if (!neighborState.isSolidRender()) {
                centerLight = flc.getLightCoordsAt(getter, neighborState, nIdx, nx, ny, nz, scratch);
            } else {
                centerLight = flc.getLightCoordsAt(getter, state, posIdx, wx, wy, wz, scratch);
            }
            BlockState centerState = rbc.getAt(posIdx, wx, wy, wz);
            centerShade = flc.getShadeAt(getter, centerState, posIdx, wx, wy, wz, scratch);
        }

        float ao0 = (sh3 + sh0 + dSh1 + centerShade) * 0.25f;
        float ao1 = (sh2 + sh0 + dSh0 + centerShade) * 0.25f;
        float ao2 = (sh2 + sh1 + dSh2 + centerShade) * 0.25f;
        float ao3 = (sh3 + sh1 + dSh3 + centerShade) * 0.25f;

        int[] remap = AO_VERT_REMAP[dOrd];
        int v0 = remap[0], v1 = remap[1], v2 = remap[2], v3 = remap[3];
        out.setLightCoords(v0, LightCoordsUtil.smoothBlend(l3, l0, dL1, centerLight));
        out.setLightCoords(v1, LightCoordsUtil.smoothBlend(l2, l0, dL0, centerLight));
        out.setLightCoords(v2, LightCoordsUtil.smoothBlend(l2, l1, dL2, centerLight));
        out.setLightCoords(v3, LightCoordsUtil.smoothBlend(l3, l1, dL3, centerLight));
        out.setBrightness(v0, (short) ARGB.as8BitChannel(ao0));
        out.setBrightness(v1, (short) ARGB.as8BitChannel(ao1));
        out.setBrightness(v2, (short) ARGB.as8BitChannel(ao2));
        out.setBrightness(v3, (short) ARGB.as8BitChannel(ao3));

        CardinalLighting cl = getter.cardinalLighting();
        Direction shadeOverride = quad.materialInfo().shadeDirectionOverride();
        out.scaleBrightness(cl.byFace(shadeOverride != null ? shadeOverride : dir));
        if (STATS_ENABLED) flc.localFastAoHits++;
        return true;
    }

    static final int QUAD_FLAG_PARTIAL = 1;
    static final int QUAD_FLAG_CUBIC_ALWAYS = 2;
    static final int QUAD_FLAG_CUBIC_NEEDS_COLLISION = 4;

    static CompileContext currentCompileContext() {
        return TL_COMPILE.get();
    }

    static int classifyQuadShape(BakedQuad quad) {
        float minX = 32.0f, minY = 32.0f, minZ = 32.0f;
        float maxX = -32.0f, maxY = -32.0f, maxZ = -32.0f;
        for (int i = 0; i < 4; i++) {
            Vector3fc p = quad.position(i);
            float x = p.x(), y = p.y(), z = p.z();
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        Direction dir = quad.direction();
        boolean partial = switch (dir) {
            case DOWN, UP -> minX >= 1.0E-4f || minZ >= 1.0E-4f || maxX <= 0.9999f || maxZ <= 0.9999f;
            case NORTH, SOUTH -> minX >= 1.0E-4f || minY >= 1.0E-4f || maxX <= 0.9999f || maxY <= 0.9999f;
            case WEST, EAST -> minY >= 1.0E-4f || minZ >= 1.0E-4f || maxY <= 0.9999f || maxZ <= 0.9999f;
        };
        int flags = partial ? QUAD_FLAG_PARTIAL : 0;
        switch (dir) {
            case DOWN -> {
                if (minY == maxY) flags |= (minY < 1.0E-4f) ? QUAD_FLAG_CUBIC_ALWAYS : QUAD_FLAG_CUBIC_NEEDS_COLLISION;
            }
            case UP -> {
                if (minY == maxY) flags |= (maxY > 0.9999f) ? QUAD_FLAG_CUBIC_ALWAYS : QUAD_FLAG_CUBIC_NEEDS_COLLISION;
            }
            case NORTH -> {
                if (minZ == maxZ) flags |= (minZ < 1.0E-4f) ? QUAD_FLAG_CUBIC_ALWAYS : QUAD_FLAG_CUBIC_NEEDS_COLLISION;
            }
            case SOUTH -> {
                if (minZ == maxZ) flags |= (maxZ > 0.9999f) ? QUAD_FLAG_CUBIC_ALWAYS : QUAD_FLAG_CUBIC_NEEDS_COLLISION;
            }
            case WEST -> {
                if (minX == maxX) flags |= (minX < 1.0E-4f) ? QUAD_FLAG_CUBIC_ALWAYS : QUAD_FLAG_CUBIC_NEEDS_COLLISION;
            }
            case EAST -> {
                if (minX == maxX) flags |= (maxX > 0.9999f) ? QUAD_FLAG_CUBIC_ALWAYS : QUAD_FLAG_CUBIC_NEEDS_COLLISION;
            }
        }
        return flags;
    }

    /**
     * Hook at the head of {@code SectionCompiler.compile}. Returns a thread-local 256-byte
     * opaque-block counter table when {@code sw_occ} is active, or {@code null} otherwise.
     */
    public static byte[] onSectionCompileStart(SectionPos sectionPos) {
        if (!terrainRebuildEnabled && !terrainDrawEnabled && !TerrainShaderAccel.compactQuadActive) {
            return null;
        }
        CompileContext ctx = TL_COMPILE.get();
        boolean trackOcc = terrainDrawEnabled && !DISABLE_SW_OCC;
        ctx.begin(sectionPos, trackOcc);
        return trackOcc ? ctx.occCounts : null;
    }

    /** Hook before {@code VisGraph.setOpaque} inside {@code SectionCompiler.compile}. */
    public static void onSectionOpaqueBlock(BlockPos pos, byte[] occCounts, BlockState state) {
        if (state != null && state.canOcclude() && state.isSolidRender()
            && state.getRenderShape() == RenderShape.MODEL) {
            int col = (((pos.getZ() & 15) >>> 2) << 2) | ((pos.getX() & 15) >>> 2);
            occCounts[(col << 4) | (pos.getY() & 15)]++;
        }
    }

    private static boolean isAllOpaqueSection(long sectionKey) {
        if (!hasAnyAllOpaqueSection) {
            return false;
        }
        synchronized (ALL_OPAQUE_LOCK) {
            return ALL_OPAQUE_SECTIONS.contains(sectionKey);
        }
    }

    private static void setAllOpaqueSection(long sectionKey, boolean allOpaque) {
        if (!allOpaque && !hasAnyAllOpaqueSection) {
            return;
        }
        synchronized (ALL_OPAQUE_LOCK) {
            if (allOpaque) {
                ALL_OPAQUE_SECTIONS.add(sectionKey);
                hasAnyAllOpaqueSection = true;
            } else if (ALL_OPAQUE_SECTIONS.remove(sectionKey)) {
                hasAnyAllOpaqueSection = !ALL_OPAQUE_SECTIONS.isEmpty();
                bumpOccInvalidateEpoch();
            }
        }
    }

    /** Hook before {@code FluidRenderer.tesselate} inside {@code SectionCompiler.compile}. */
    public static void onSectionFluid(FluidStateModelSet fluidModelSet, FluidState fluidState) {
        if ((!terrainRebuildEnabled && !terrainDrawEnabled) || fluidModelSet == null || fluidState == null) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        if (!ctx.active) {
            return;
        }
        Fluid type = fluidState.getType();
        if (type == ctx.lastFluid) {
            return;
        }
        ctx.lastFluid = type;
        FluidModel model = fluidModelSet.get(fluidState);
        if (model == null) {
            return;
        }
        recordMaterialSprite(ctx, model.stillMaterial());
        recordMaterialSprite(ctx, model.flowingMaterial());
        recordMaterialSprite(ctx, model.overlayMaterial());
    }

    private static void recordMaterialSprite(CompileContext ctx, Material.Baked mat) {
        if (mat == null) {
            return;
        }
        TextureAtlasSprite sprite = mat.sprite();
        if (sprite != null) {
            SpriteContents contents = sprite.contents();
            if (contents != null && contents.isAnimated()) {
                ctx.animatedSprites.add(contents);
            }
        }
    }

    /** Hook before {@code areturn} of {@code SectionCompiler.compile}. */
    public static void onSectionCompileEnd(SectionCompiler.Results results) {
        if (!terrainRebuildEnabled && !terrainDrawEnabled && !TerrainShaderAccel.compactQuadActive) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        ctx.active = false;
        ctx.lastFluid = null;
        if (ctx.occActive) {
            boolean allOpaque = ctx.finalizeOccluder();
            setAllOpaqueSection(ctx.sectionKey, allOpaque);
        }
        ctx.finishedResults = results;
        STAT_SECTIONS_COMPILED.incrementAndGet();
    }

    /**
     * Hook at the head of {@code SectionBufferBuilder.getOrRegisterBakedQuad}.
     * Uses identity equality ({@link Reference2IntOpenHashMap}) for shared immutable block
     * {@link BakedQuad}s ({@code materialInfo != null}) and canonical cached fluid quads from
     * {@link FluidQuadCache} (with a 2-slot MRU for repeated flat fluid quad pairs), while
     * safely backfilling {@code vanillaCache} and falling back to vanilla value deduplication
     * if any non-canonical fluid quad is encountered.
     */
    public static int tryGetOrRegisterBakedQuad(
        SectionBufferBuilder builder,
        BakedQuad quad,
        ArrayList<BakedQuad> bakedQuads,
        ChunkSectionLayer layer
    ) {
        return tryGetOrRegisterBakedQuad(builder, quad, bakedQuads, layer, null);
    }

    /**
     * Five-argument hook at the head of {@code SectionBufferBuilder.getOrRegisterBakedQuad}
     * receiving {@code SectionBufferBuilder.bakedQuadCache} for exact vanilla deduplication
     * backfill on mixed canonical/non-canonical fluid builders.
     */
    public static int tryGetOrRegisterBakedQuad(
        SectionBufferBuilder builder,
        BakedQuad quad,
        ArrayList<BakedQuad> bakedQuads,
        ChunkSectionLayer layer,
        Object2IntMap<BakedQuad> vanillaCache
    ) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE || quad == null) {
            return -1;
        }
        if (!(builder instanceof MetaHolder mh)) {
            return -1;
        }
        if (quad.materialInfo() == null) {
            if (DISABLE_FLUID_QUAD_CACHE) {
                return -1;
            }
            CompileContext ctx = TL_COMPILE.get();
            BuilderState bs = (BuilderState) mh.marrow$getMeta();
            if (bs == null) {
                if (quad != ctx.canonicalFluidQuad || (vanillaCache != null && !vanillaCache.isEmpty())) {
                    return -1;
                }
                bs = acquireBuilderState(layer);
                mh.marrow$setMeta(bs);
            } else if (bs.hasNonCanonicalFluid) {
                return -1;
            } else if (quad != ctx.canonicalFluidQuad || (vanillaCache != null && !vanillaCache.isEmpty())) {
                bs.hasNonCanonicalFluid = true;
                bs.lastFluidQuad0 = null;
                bs.lastFluidQuad1 = null;
                if (bs.canonicalFluidCount > 0 && vanillaCache != null) {
                    for (int i = 0, n = bakedQuads.size(); i < n; i++) {
                        BakedQuad existingQuad = bakedQuads.get(i);
                        if (existingQuad.materialInfo() == null) {
                            vanillaCache.putIfAbsent(existingQuad, i);
                        }
                    }
                }
                return -1;
            }
            if (quad == bs.lastFluidQuad0) {
                return bs.lastFluidIdx0;
            }
            if (quad == bs.lastFluidQuad1) {
                return bs.lastFluidIdx1;
            }
            Reference2IntOpenHashMap<BakedQuad> map = bs.refMap;
            if (map == null) {
                map = new Reference2IntOpenHashMap<>(64);
                map.defaultReturnValue(-1);
                bs.refMap = map;
            }
            int next = bakedQuads.size();
            int existing = map.putIfAbsent(quad, next);
            int idx;
            if (existing != -1) {
                idx = existing;
            } else {
                bakedQuads.add(quad);
                bs.canonicalFluidCount++;
                idx = next;
            }
            bs.lastFluidQuad1 = bs.lastFluidQuad0;
            bs.lastFluidIdx1 = bs.lastFluidIdx0;
            bs.lastFluidQuad0 = quad;
            bs.lastFluidIdx0 = idx;
            return idx;
        }
        BuilderState bs = (BuilderState) mh.marrow$getMeta();
        if (bs == null) {
            bs = acquireBuilderState(layer);
            mh.marrow$setMeta(bs);
        }
        Reference2IntOpenHashMap<BakedQuad> map = bs.refMap;
        if (map == null) {
            map = new Reference2IntOpenHashMap<>(64);
            map.defaultReturnValue(-1);
            bs.refMap = map;
        }
        int next = bakedQuads.size();
        int existing = map.putIfAbsent(quad, next);
        if (existing != -1) {
            return existing;
        }
        bakedQuads.add(quad);
        return next;
    }

    private static BuilderState acquireBuilderState(ChunkSectionLayer layer) {
        CompileContext ctx = TL_COMPILE.get();
        int ord = layer != null ? layer.ordinal() : -1;
        if (ord >= 0 && ord < LAYER_COUNT && !ctx.builderInUse[ord]) {
            ctx.builderInUse[ord] = true;
            BuilderState bs = ctx.builderStates[ord];
            bs.reset();
            return bs;
        }
        return new BuilderState(-1);
    }

    /** Hook at the head of {@code SectionBufferBuilder.build}. */
    public static void onSectionBufferBuildStart(SectionBufferBuilder builder) {
        boolean compact = TerrainShaderAccel.compactQuadActive;
        if (!compact && !terrainRebuildEnabled && !terrainDrawEnabled) {
            return;
        }
        if (!(builder instanceof MetaHolder mh)) {
            return;
        }
        BuilderState bs = (BuilderState) mh.marrow$getMeta();
        if (bs == null) {
            bs = new BuilderState(-1);
            mh.marrow$setMeta(bs);
        }
        bs.compact = compact;
    }

    /**
     * Hook at the head of {@code SectionBufferBuilder.writeBakedQuad}.
     * Writes a 64-byte (4 x 16 B) compact {@link BakedQuad} when the builder latched
     * {@link TerrainShaderAccel#compactQuadActive}.
     */
    public static boolean tryWriteCompactBakedQuad(
        SectionBufferBuilder builder,
        ByteBufferBuilder buffer,
        BakedQuad quad
    ) {
        if (!(builder instanceof MetaHolder mh)) {
            return false;
        }
        BuilderState bs = (BuilderState) mh.marrow$getMeta();
        if (bs == null || !bs.compact) {
            return false;
        }
        long ptr = buffer.reserve(COMPACT_BAKED_QUAD_BYTES);
        for (int c = 0; c < 4; c++) {
            Vector3fc p = quad.position(c);
            long packedPos = packCompactPos(p.x(), p.y(), p.z());
            MemoryUtil.memPutLong(ptr, packedPos);
            MemoryUtil.memPutLong(ptr + 8L, quad.packedUV(c));
            ptr += COMPACT_BAKED_CORNER_BYTES;
        }
        if (STATS_ENABLED) STAT_COMPACT_QUADS_WRITTEN.incrementAndGet();
        return true;
    }

    /** Packs 3 floats in {@code [-16, 16)} into 3 x 21-bit biased unsigned fixed-point (63 bits). */
    public static long packCompactPos(float x, float y, float z) {
        int qx = packCompactCoord(x);
        int qy = packCompactCoord(y);
        int qz = packCompactCoord(z);
        return (qx & COMPACT_POS_MASK)
            | ((qy & COMPACT_POS_MASK) << 21)
            | ((qz & COMPACT_POS_MASK) << 42);
    }

    private static int packCompactCoord(float v) {
        long raw = Math.round((double) v * COMPACT_POS_SCALE) + COMPACT_POS_BIAS;
        if (raw < 0L) {
            if (STATS_ENABLED) STAT_COMPACT_QUADS_CLAMPED.incrementAndGet();
            return 0;
        }
        if (raw > COMPACT_POS_MAX) {
            if (STATS_ENABLED) STAT_COMPACT_QUADS_CLAMPED.incrementAndGet();
            return COMPACT_POS_MAX;
        }
        return (int) raw;
    }

    /** Unpacks one 21-bit biased fixed-point coordinate (matching {@code core/terrain.vsh}). */
    public static float unpackCompactCoord(int u21) {
        return ((u21 & 0x1FFFFF) - COMPACT_POS_BIAS) * COMPACT_POS_INV_SCALE;
    }

    /**
     * Hook at the head of {@code MeshData.decodeQuadCentroidsFromPerFaceData} so translucent
     * quad sorting reads 64-byte compact {@link BakedQuad} records when active, and uses the
     * fast direct-memory LUT path for vanilla layouts when {@code fast_translucent_sort} is enabled.
     */
    public static boolean tryDecodeCompactQuadCentroids(
        ByteBuffer buf,
        int vertexCount,
        ChunkSectionLayer layer,
        CompactVectorArray out,
        int outOffset
    ) {
        boolean compact = TerrainShaderAccel.compactQuadActive;
        if (!compact && !terrainRebuildEnabled && !terrainDrawEnabled) {
            return false;
        }
        CompileContext ctx = TL_COMPILE.get();
        if (ctx.hasLastBuiltCompact) {
            compact = ctx.lastBuiltCompact;
            ctx.hasLastBuiltCompact = false;
        }
        if (!compact) {
            return TranslucentSortAccel.tryDecodeVanillaQuadCentroids(buf, vertexCount, layer, out, outOffset);
        }
        TranslucentSortAccel.decodeCompactQuadCentroids(buf, vertexCount, layer, out, outOffset);
        return true;
    }

    /**
     * Hook right before {@code SectionBufferBuilder.build} returns its {@link MeshData}.
     * Performs (1) {@code packedData1} 16-bit {@code bakedQuadIndex} stuffing when compact quads
     * are active, (2) per-unique-quad animated sprite and exact AABB collection, and (3) stable
     * 7-bucket per-face-direction partitioning for {@code SOLID} and {@code CUTOUT}.
     */
    public static void onSectionBufferBuilt(
        MeshData meshData,
        SectionBufferBuilder builder,
        ChunkSectionLayer layer,
        PrimitiveTopology topology,
        ArrayList<BakedQuad> bakedQuads
    ) {
        BuilderState bs = detachBuilderState(builder);
        boolean compact = bs != null && bs.compact;
        boolean trackMeta = terrainRebuildEnabled || terrainDrawEnabled;
        if (!compact && !trackMeta && bs == null) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        releaseBuilderState(ctx, bs);
        ctx.lastBuiltCompact = compact;
        ctx.hasLastBuiltCompact = true;

        if (meshData == null || layer == null || topology != PrimitiveTopology.QUADS) {
            return;
        }
        int faceCount = meshData.drawState().vertexCount() >>> 2;
        int quadCount = bakedQuads.size();
        if (faceCount <= 0 || quadCount <= 0) {
            return;
        }
        ByteBuffer vb = meshData.vertexBuffer();
        if (vb == null || !vb.isDirect() || layer.vertexBufferFaceSize() != FACE_BYTES) {
            return;
        }
        long base = MemoryUtil.memAddress(vb);
        boolean doBuckets = terrainRebuildEnabled && !DISABLE_FACE_BUCKETS
            && !layer.translucent() && ctx.active;
        boolean doMeta = trackMeta && ctx.active;
        if (!doMeta && !doBuckets) {
            if (compact) {
                stuffCompactQuadIndices(base, faceCount);
            }
            return;
        }
        classifyUniqueQuads(ctx, bakedQuads, quadCount, doBuckets);
        boolean anySubNibbleLight;
        if (doBuckets) {
            anySubNibbleLight = scanFacesAndBucket(ctx, base, faceCount, compact);
            BucketData bd = partitionFacesIntoBuckets(ctx, base, faceCount);
            int ord = layer.ordinal();
            if (ord < LAYER_COUNT) {
                ctx.layerBuckets[ord] = bd;
            }
            STAT_LAYERS_BUCKETED.incrementAndGet();
        } else {
            anySubNibbleLight = scanFacesBoundsOnly(ctx, base, faceCount, compact);
        }
        if (compact && !layer.translucent() && layer.ordinal() < LAYER_COUNT && quadCount < 0xFFFF && ctx.active
            && canPackLight(anySubNibbleLight, ctx.sectionChebDist, COMPACT_FACE16_DIST)
            && canUseCompactFace16() && meshData instanceof MeshDataCompactAccess access
            && vb.remaining() == (long) faceCount * FACE_BYTES + (long) quadCount * COMPACT_BAKED_QUAD_BYTES) {
            compactFaces32To16InPlace(vb, faceCount, quadCount);
            access.marrow$setCompactVertexBytes(vb.limit() - faceCount * (FACE_BYTES - COMPACT_FACE_BYTES));
            anyCompactFace16Uploaded = true;
            STAT_FACE16.addAndGet(faceCount);
        }
    }

    // The threshold applies at rebuild time. A negative value keeps only exact 4-bit layers.
    static boolean canPackLight(boolean anySubNibbleLight, int dist, int threshold) {
        return !anySubNibbleLight || (threshold >= 0 && dist >= threshold);
    }

    private static int packCornerLight(int light) {
        int block = Math.min(15, ((light & 255) + 8) >>> 4);
        int sky = Math.min(15, (((light >>> 8) & 255) + 8) >>> 4);
        return block | (sky << 4);
    }

    /** The first 12 bytes already contain the short quad index. Fold four lights into the last word. */
    static void compactFaces32To16InPlace(ByteBuffer vb, int faceCount, int quadCount) {
        vb.order(ByteOrder.LITTLE_ENDIAN);
        int src = vb.position(), dst = src;
        for (int f = 0; f < faceCount; f++, src += FACE_BYTES, dst += COMPACT_FACE_BYTES) {
            int l01 = vb.getInt(src + 12), l23 = vb.getInt(src + 16);
            vb.putLong(dst, vb.getLong(src));
            vb.putInt(dst + 8, vb.getInt(src + 8));
            vb.putInt(dst + 12, packCornerLight(l01) | (packCornerLight(l01 >>> 16) << 8)
                | (packCornerLight(l23) << 16) | (packCornerLight(l23 >>> 16) << 24));
        }
        // Absolute bulk put handles overlap when the baked tail is larger than the space saved.
        vb.put(dst, vb, src, quadCount * COMPACT_BAKED_QUAD_BYTES);
    }

    private static BuilderState detachBuilderState(SectionBufferBuilder builder) {
        if (builder instanceof MetaHolder mh) {
            BuilderState bs = (BuilderState) mh.marrow$getMeta();
            if (bs != null) {
                mh.marrow$setMeta(null);
                return bs;
            }
        }
        return null;
    }

    private static void releaseBuilderState(CompileContext ctx, BuilderState bs) {
        if (bs != null && bs.pooledSlot >= 0) {
            bs.reset();
            ctx.builderInUse[bs.pooledSlot] = false;
        }
    }

    private static void classifyUniqueQuads(
        CompileContext ctx, ArrayList<BakedQuad> bakedQuads, int quadCount, boolean doBuckets
    ) {
        ctx.ensureQuadCapacity(quadCount);
        for (int q = 0; q < quadCount; q++) {
            BakedQuad quad = bakedQuads.get(q);
            classifyOneQuad(ctx, q, quad, doBuckets);
            recordQuadSprite(ctx, quad);
        }
    }

    private static void classifyOneQuad(CompileContext ctx, int q, BakedQuad quad, boolean doBuckets) {
        Vector3fc p0 = quad.position0();
        Vector3fc p1 = quad.position1();
        Vector3fc p2 = quad.position2();
        Vector3fc p3 = quad.position3();
        float x0 = p0.x(), y0 = p0.y(), z0 = p0.z();
        float x1 = p1.x(), y1 = p1.y(), z1 = p1.z();
        float x2 = p2.x(), y2 = p2.y(), z2 = p2.z();
        float x3 = p3.x(), y3 = p3.y(), z3 = p3.z();
        float mnX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
        float mxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
        float mnY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
        float mxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
        float mnZ = Math.min(Math.min(z0, z1), Math.min(z2, z3));
        float mxZ = Math.max(Math.max(z0, z1), Math.max(z2, z3));
        ctx.qMinX[q] = mnX;
        ctx.qMaxX[q] = mxX;
        ctx.qMinY[q] = mnY;
        ctx.qMaxY[q] = mxY;
        ctx.qMinZ[q] = mnZ;
        ctx.qMaxZ[q] = mxZ;
        if (doBuckets) {
            int b = classifyQuad(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3,
                mnX, mxX, mnY, mxY, mnZ, mxZ);
            ctx.qBucket[q] = (byte) b;
            ctx.qPlane[q] = selectQuadPlane(b, mnX, mxX, mnY, mxY, mnZ, mxZ);
        }
    }

    private static float selectQuadPlane(
        int b, float mnX, float mxX, float mnY, float mxY, float mnZ, float mxZ
    ) {
        return switch (b) {
            case BUCKET_NEG_X -> mxX;
            case BUCKET_POS_X -> mnX;
            case BUCKET_NEG_Y -> mxY;
            case BUCKET_POS_Y -> mnY;
            case BUCKET_NEG_Z -> mxZ;
            case BUCKET_POS_Z -> mnZ;
            default -> 0.0f;
        };
    }

    private static void recordQuadSprite(CompileContext ctx, BakedQuad quad) {
        BakedQuad.MaterialInfo mi = quad.materialInfo();
        if (mi != null) {
            TextureAtlasSprite sprite = mi.sprite();
            if (sprite != null) {
                SpriteContents contents = sprite.contents();
                if (contents != null && contents.isAnimated()) {
                    ctx.animatedSprites.add(contents);
                }
            }
        }
    }

    private static boolean scanFacesBoundsOnly(
        CompileContext ctx, long base, int faceCount, boolean compact
    ) {
        float[] qMinX = ctx.qMinX, qMaxX = ctx.qMaxX;
        float[] qMinY = ctx.qMinY, qMaxY = ctx.qMaxY;
        float[] qMinZ = ctx.qMinZ, qMaxZ = ctx.qMaxZ;
        float sMinX = ctx.minX, sMinY = ctx.minY, sMinZ = ctx.minZ;
        float sMaxX = ctx.maxX, sMaxY = ctx.maxY, sMaxZ = ctx.maxZ;
        boolean anySubNibbleLight = false;
        for (int f = 0; f < faceCount; f++) {
            long fp = base + ((long) f << 5);
            int posPacked = MemoryUtil.memGetInt(fp);
            int bqIdx = MemoryUtil.memGetInt(fp + 20L);
            if (compact) {
                stuffOneCompactIndex(fp, bqIdx);
                int l01 = MemoryUtil.memGetInt(fp + 12L), l23 = MemoryUtil.memGetInt(fp + 16L);
                anySubNibbleLight |= ((l01 | l23) & 0x0F0F0F0F) != 0;
            }
            float ox = ((posPacked & 0xFF) - 7) * INV_15;
            float oy = (((posPacked >>> 8) & 0xFF) - 7) * INV_15;
            float oz = (((posPacked >>> 16) & 0xFF) - 7) * INV_15;
            sMinX = Math.min(sMinX, ox + qMinX[bqIdx]);
            sMaxX = Math.max(sMaxX, ox + qMaxX[bqIdx]);
            sMinY = Math.min(sMinY, oy + qMinY[bqIdx]);
            sMaxY = Math.max(sMaxY, oy + qMaxY[bqIdx]);
            sMinZ = Math.min(sMinZ, oz + qMinZ[bqIdx]);
            sMaxZ = Math.max(sMaxZ, oz + qMaxZ[bqIdx]);
        }
        ctx.storeBounds(sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ);
        return anySubNibbleLight;
    }

    private static boolean scanFacesAndBucket(
        CompileContext ctx, long base, int faceCount, boolean compact
    ) {
        ctx.ensureFaceCapacity(faceCount);
        byte[] qBucket = ctx.qBucket;
        float[] qPlane = ctx.qPlane;
        byte[] fBucket = ctx.fBucket;
        int[] counts = ctx.counts;
        int[] subCounts = ctx.subCounts;
        float[] ext = ctx.planeExt;
        ctx.resetBucketScan();
        float sMinX = ctx.minX, sMinY = ctx.minY, sMinZ = ctx.minZ;
        float sMaxX = ctx.maxX, sMaxY = ctx.maxY, sMaxZ = ctx.maxZ;
        boolean anySubNibbleLight = false;
        for (int f = 0; f < faceCount; f++) {
            long fp = base + ((long) f << 5);
            int posPacked = MemoryUtil.memGetInt(fp);
            int bqIdx = MemoryUtil.memGetInt(fp + 20L);
            if (compact) {
                stuffOneCompactIndex(fp, bqIdx);
                int l01 = MemoryUtil.memGetInt(fp + 12L), l23 = MemoryUtil.memGetInt(fp + 16L);
                anySubNibbleLight |= ((l01 | l23) & 0x0F0F0F0F) != 0;
            }
            float ox = ((posPacked & 0xFF) - 7) * INV_15;
            float oy = (((posPacked >>> 8) & 0xFF) - 7) * INV_15;
            float oz = (((posPacked >>> 16) & 0xFF) - 7) * INV_15;
            sMinX = Math.min(sMinX, ox + ctx.qMinX[bqIdx]);
            sMaxX = Math.max(sMaxX, ox + ctx.qMaxX[bqIdx]);
            sMinY = Math.min(sMinY, oy + ctx.qMinY[bqIdx]);
            sMaxY = Math.max(sMaxY, oy + ctx.qMaxY[bqIdx]);
            sMinZ = Math.min(sMinZ, oz + ctx.qMinZ[bqIdx]);
            sMaxZ = Math.max(sMaxZ, oz + ctx.qMaxZ[bqIdx]);
            int b = qBucket[bqIdx];
            counts[b]++;
            int sub = updateBucketPlane(ext, b, ox, oy, oz, qPlane[bqIdx]);
            fBucket[f] = (byte) sub;
            subCounts[sub]++;
        }
        ctx.storeBounds(sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ);
        return anySubNibbleLight;
    }

    static int updateBucketPlane(float[] ext, int b, float ox, float oy, float oz, float qp) {
        float plane;
        switch (b) {
            case BUCKET_NEG_X -> { plane = ox + qp; ext[0] = Math.max(ext[0], plane); }
            case BUCKET_POS_X -> { plane = ox + qp; ext[1] = Math.min(ext[1], plane); }
            case BUCKET_NEG_Y -> { plane = oy + qp; ext[2] = Math.max(ext[2], plane); }
            case BUCKET_POS_Y -> { plane = oy + qp; ext[3] = Math.min(ext[3], plane); }
            case BUCKET_NEG_Z -> { plane = oz + qp; ext[4] = Math.max(ext[4], plane); }
            case BUCKET_POS_Z -> { plane = oz + qp; ext[5] = Math.min(ext[5], plane); }
            default -> { return SUB_BUCKET_UNASSIGNED; }
        }
        if (DISABLE_BUCKET_SLABS) {
            return b << 4;
        }
        int s = (b & 1) == 0 ? ((int) Math.ceil(plane) - 1) : (int) Math.floor(plane);
        if (s < 0) s = 0;
        else if (s > 15) s = 15;
        return (b << 4) | s;
    }

    static boolean useSlabTable(int dist) {
        return !DISABLE_BUCKET_SLABS && (DISABLE_DISTANT_SLABS || dist < DISTANT_SLABS_DIST);
    }

    static BucketData partitionFacesIntoBuckets(CompileContext ctx, long base, int faceCount) {
        int[] counts = ctx.counts;
        int[] subCounts = ctx.subCounts;
        int[] cursor = ctx.cursor;
        boolean useSlabs = useSlabTable(ctx.sectionChebDist) && faceCount <= 0xFFFF
            && counts[BUCKET_UNASSIGNED] < faceCount;
        boolean anyMultiSlab = false;
        int offset = 0;
        int nonEmptySubs = 0;
        int e0 = 0, e1 = 0, e2 = 0, e3 = 0, e4 = 0, e5 = 0, e6 = 0;
        for (int p = 0; p < BUCKET_COUNT; p++) {
            int b = EMIT_ORDER[p];
            if (b == BUCKET_UNASSIGNED) {
                int c = subCounts[SUB_BUCKET_UNASSIGNED];
                cursor[SUB_BUCKET_UNASSIGNED] = offset;
                if (c > 0) nonEmptySubs++;
                offset += c;
            } else {
                int sb = b << 4;
                int dirSubs = 0;
                for (int s = 0; s < SLABS_PER_BUCKET; s++) {
                    int sub = sb | s;
                    cursor[sub] = offset;
                    int c = subCounts[sub];
                    if (c > 0) {
                        nonEmptySubs++;
                        dirSubs++;
                    }
                    offset += c;
                }
                if (dirSubs > 1) {
                    anyMultiSlab = true;
                }
            }
            switch (p) {
                case 0 -> e0 = offset;
                case 1 -> e1 = offset;
                case 2 -> e2 = offset;
                case 3 -> e3 = offset;
                case 4 -> e4 = offset;
                case 5 -> e5 = offset;
                default -> e6 = offset;
            }
        }
        // Only allocate the 96-entry slab table when at least one directional bucket spans
        // multiple slabs; single-slab directions are already decided by computeBucketVisMask.
        char[] slabs = null;
        if (useSlabs && anyMultiSlab) {
            slabs = new char[SUB_BUCKET_UNASSIGNED];
            for (int i = 0; i < SUB_BUCKET_UNASSIGNED; i++) {
                slabs[i] = (char) cursor[i];
            }
        }
        if (nonEmptySubs > 1 && !isAlreadyPartitioned(ctx.fBucket, cursor, faceCount)) {
            scatterFaces(ctx, base, faceCount);
        }
        float[] ext = ctx.planeExt;
        return new BucketData(
            e0, e1, e2, e3, e4, e5, e6, slabs,
            ext[0], ext[1], ext[2], ext[3], ext[4], ext[5]
        );
    }

    /**
     * Returns {@code true} when {@code fBucket[0..faceCount-1]} is already in exact stable
     * {@link #EMIT_ORDER} (and ascending slab) order. Because every non-empty sub-bucket receives
     * a strictly increasing starting offset in {@code cursor}, non-decreasing
     * {@code cursor[fBucket[f]]} is necessary and sufficient for {@link #scatterFaces} to be the
     * identity permutation. Read-only; leaves {@code cursor} untouched on {@code false}.
     */
    static boolean isAlreadyPartitioned(byte[] fBucket, int[] cursor, int faceCount) {
        int prevStart = 0;
        for (int f = 0; f < faceCount; f++) {
            int start = cursor[fBucket[f]];
            if (start < prevStart) {
                return false;
            }
            prevStart = start;
        }
        return true;
    }

    private static void scatterFaces(CompileContext ctx, long base, int faceCount) {
        int totalBytes = faceCount << 5;
        long scratch = ctx.ensureScratchBytes(totalBytes);
        byte[] fBucket = ctx.fBucket;
        int[] cursor = ctx.cursor;
        for (int f = 0; f < faceCount; f++) {
            int dstFace = cursor[fBucket[f]]++;
            long sp = base + ((long) f << 5);
            long dp = scratch + ((long) dstFace << 5);
            MemoryUtil.memPutLong(dp, MemoryUtil.memGetLong(sp));
            MemoryUtil.memPutLong(dp + 8L, MemoryUtil.memGetLong(sp + 8L));
            MemoryUtil.memPutLong(dp + 16L, MemoryUtil.memGetLong(sp + 16L));
            // Preserve packedData2.z (+24, TerrainMaterialClassifier) and packedData2.w (+28, TerrainStrandSubdivider).
            MemoryUtil.memPutLong(dp + 24L, MemoryUtil.memGetLong(sp + 24L));
        }
        MemoryUtil.memCopy(scratch, base, totalBytes);
    }

    /** Packs a 16-bit quad index into unused bytes +3/+4 of packedData1, leaving +24..+31 intact. */
    private static void stuffOneCompactIndex(long fp, int bqIdx) {
        int s = (bqIdx >= 0 && bqIdx < 0xFFFF) ? bqIdx : 0xFFFF;
        MemoryUtil.memPutByte(fp + 3L, (byte) s);
        MemoryUtil.memPutByte(fp + 4L, (byte) (s >>> 8));
    }

    private static void stuffCompactQuadIndices(long base, int faceCount) {
        for (int f = 0; f < faceCount; f++) {
            long fp = base + ((long) f << 5);
            int bqIdx = MemoryUtil.memGetInt(fp + 20L);
            int s = (bqIdx >= 0 && bqIdx < 0xFFFF) ? bqIdx : 0xFFFF;
            MemoryUtil.memPutByte(fp + 3L, (byte) s);
            MemoryUtil.memPutByte(fp + 4L, (byte) (s >>> 8));
        }
    }

    /**
     * Classifies a quad from its actual 4 corner positions using strict axis-aligned coplanarity
     * ({@code 1e-5f}) and CCW cross-product winding on both triangles {@code (0,1,2)} and
     * {@code (2,3,0)}. Any tilted, non-coplanar, bowtie, or degenerate quad returns
     * {@link #BUCKET_UNASSIGNED}.
     */
    public static int classifyQuad(
        float x0, float y0, float z0,
        float x1, float y1, float z1,
        float x2, float y2, float z2,
        float x3, float y3, float z3,
        float minX, float maxX,
        float minY, float maxY,
        float minZ, float maxZ
    ) {
        if (maxX - minX <= COPLANAR_EPS) {
            float nx1 = (y1 - y0) * (z2 - z0) - (z1 - z0) * (y2 - y0);
            float nx2 = (y3 - y2) * (z0 - z2) - (z3 - z2) * (y0 - y2);
            if (nx1 > AREA_EPS && nx2 > AREA_EPS) return BUCKET_POS_X;
            if (nx1 < -AREA_EPS && nx2 < -AREA_EPS) return BUCKET_NEG_X;
            return BUCKET_UNASSIGNED;
        }
        if (maxY - minY <= COPLANAR_EPS) {
            float ny1 = (z1 - z0) * (x2 - x0) - (x1 - x0) * (z2 - z0);
            float ny2 = (z3 - z2) * (x0 - x2) - (x3 - x2) * (z0 - z2);
            if (ny1 > AREA_EPS && ny2 > AREA_EPS) return BUCKET_POS_Y;
            if (ny1 < -AREA_EPS && ny2 < -AREA_EPS) return BUCKET_NEG_Y;
            return BUCKET_UNASSIGNED;
        }
        if (maxZ - minZ <= COPLANAR_EPS) {
            float nz1 = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
            float nz2 = (x3 - x2) * (y0 - y2) - (y3 - y2) * (x0 - x2);
            if (nz1 > AREA_EPS && nz2 > AREA_EPS) return BUCKET_POS_Z;
            if (nz1 < -AREA_EPS && nz2 < -AREA_EPS) return BUCKET_NEG_Z;
            return BUCKET_UNASSIGNED;
        }
        return BUCKET_UNASSIGNED;
    }

    // -------------------------------------------------------------------------
    // 6. Flat 20x20x20 generation-stamped BlockModelLighter$Cache
    // -------------------------------------------------------------------------

    /** Hook at the tail of {@code BlockModelLighter$Cache.enable}. */
    public static void onLightCacheEnable(Object cache) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE) {
            return;
        }
        if (cache instanceof MetaHolder mh) {
            FastLightCache flc = getOrCreateLightCache(mh);
            flc.reset();
            flc.enabled = true;
            TL_COMPILE.get().activeLightCache = flc;
        }
    }

    /** Hook at the tail of {@code BlockModelLighter$Cache.disable}. */
    public static void onLightCacheDisable(Object cache) {
        if (cache instanceof MetaHolder mh) {
            FastLightCache flc = (FastLightCache) mh.marrow$getMeta();
            if (flc != null) {
                flc.enabled = false;
                flc.reset();
                CompileContext ctx = TL_COMPILE.get();
                if (ctx.activeLightCache == flc) {
                    ctx.activeLightCache = null;
                }
            }
        }
    }

    /**
     * Hook at the head of {@code BlockModelLighter$Cache.getShadeBrightness} (only called when
     * {@code enabled == true}). Returns {@link Float#NaN} to fall back to vanilla.
     */
    public static float tryGetShadeBrightness(
        Object cache,
        BlockState state,
        BlockAndTintGetter getter,
        BlockPos pos
    ) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE || !(cache instanceof MetaHolder mh)) {
            return Float.NaN;
        }
        FastLightCache flc = getOrCreateLightCache(mh);
        return flc.getShade(state, getter, pos);
    }

    /**
     * Hook at the head of {@code BlockModelLighter$Cache.lambda$new$2} (the cached
     * {@code BrightnessGetter}). Returns {@link Integer#MAX_VALUE} to fall back to vanilla.
     */
    public static int tryGetPackedBrightness(
        Object cache,
        BlockAndLightGetter getter,
        BlockPos pos
    ) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE || !(cache instanceof MetaHolder mh)) {
            return Integer.MAX_VALUE;
        }
        FastLightCache flc = getOrCreateLightCache(mh);
        return flc.getPacked(getter, pos);
    }

    private static FastLightCache getOrCreateLightCache(MetaHolder mh) {
        FastLightCache flc = (FastLightCache) mh.marrow$getMeta();
        if (flc == null) {
            flc = new FastLightCache();
            mh.marrow$setMeta(flc);
        }
        return flc;
    }

    // -------------------------------------------------------------------------
    // Internal compact data structures
    // -------------------------------------------------------------------------

    private static final class DispatcherMeta {
        @SuppressWarnings("unchecked")
        final UberGpuBuffer<SectionMesh>[] vertexBufs =
            (UberGpuBuffer<SectionMesh>[]) new UberGpuBuffer<?>[LAYER_COUNT];
        @SuppressWarnings("unchecked")
        final UberGpuBuffer<SectionMesh>[] indexBufs =
            (UberGpuBuffer<SectionMesh>[]) new UberGpuBuffer<?>[LAYER_COUNT];
        final UberTagHolder[] vertexTags = new UberTagHolder[LAYER_COUNT];
        final UberTagHolder[] indexTags = new UberTagHolder[LAYER_COUNT];
    }

    /**
     * Compact per-layer bucket metadata storing the 7 contiguous exclusive physical end offsets
     * in {@link #EMIT_ORDER} inline (start of slot 0 is always 0), eliminating the two separate
     * {@code int[7]} start/count arrays and duplicate logical count fields.
     */
    static final class BucketData {
        final int e0, e1, e2, e3, e4, e5, e6;
        final char[] slabStarts;
        final float maxNegX, minPosX, maxNegY, minPosY, maxNegZ, minPosZ;

        BucketData(
            int e0, int e1, int e2, int e3, int e4, int e5, int e6, char[] slabStarts,
            float maxNegX, float minPosX, float maxNegY, float minPosY, float maxNegZ, float minPosZ
        ) {
            this.e0 = e0;
            this.e1 = e1;
            this.e2 = e2;
            this.e3 = e3;
            this.e4 = e4;
            this.e5 = e5;
            this.e6 = e6;
            this.slabStarts = slabStarts;
            this.maxNegX = maxNegX;
            this.minPosX = minPosX;
            this.maxNegY = maxNegY;
            this.minPosY = minPosY;
            this.maxNegZ = maxNegZ;
            this.minPosZ = minPosZ;
        }

        int physStart(int p) {
            return p == 0 ? 0 : physEnd(p - 1);
        }

        int physEnd(int p) {
            return switch (p) {
                case 0 -> e0;
                case 1 -> e1;
                case 2 -> e2;
                case 3 -> e3;
                case 4 -> e4;
                case 5 -> e5;
                default -> e6;
            };
        }

        int physCount(int p) {
            return physEnd(p) - physStart(p);
        }

        /** {@link #EMIT_ORDER}{@code [3]} is {@link #BUCKET_UNASSIGNED}. */
        int unassignedCount() {
            return e3 - e2;
        }
    }

    static int bakedTexelOffset(long off, int faceCount, boolean compactFace16) {
        long bakedOff = (off + (long) faceCount * (compactFace16 ? COMPACT_FACE_BYTES : FACE_BYTES)) >>> 4;
        if (bakedOff > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Baked quad offset exceeds signed texel range");
        }
        return compactFace16 ? (int) bakedOff | Integer.MIN_VALUE : (int) bakedOff;
    }

    private static final class LayerMeta {
        final int indexCount;
        final int faceCount;
        final IndexType indexType;
        final boolean hasCustomIndexBuffer;
        final BucketData buckets;
        final boolean compactFace16;
        GpuBuffer vertexBuffer;
        int vbHash;
        int vertexTexelOffset;
        int bakedTexelOffset;
        GpuBuffer indexBuffer;
        int firstIndex;
        volatile boolean ready;

        LayerMeta(int indexCount, IndexType indexType, boolean hasCustomIndexBuffer, BucketData buckets, boolean compactFace16) {
            this.compactFace16 = compactFace16;
            this.indexCount = indexCount;
            this.faceCount = indexCount / 6;
            this.indexType = indexType;
            this.hasCustomIndexBuffer = hasCustomIndexBuffer;
            this.buckets = buckets;
        }

        void updateReady() {
            GpuBuffer vb = this.vertexBuffer;
            this.vbHash = vb != null ? DrawState.opaqueGroupHash(vb) : 0;
            this.ready = vb != null && (!hasCustomIndexBuffer || indexBuffer != null);
        }
    }

    static final class MeshMeta {
        int layerMask;
        LayerMeta solid;
        LayerMeta cutout;
        LayerMeta translucent;
        float minX, minY, minZ, maxX, maxY, maxZ;
        short occMask;
        boolean occTouchesBottom;
        long occLo;
        long occHi;
        SpriteContents[] animatedSprites;
        int[] animSpriteIds;
        long animSpriteMask;
        int animIdGen;

        boolean isAllOpaque() {
            return occMask == (short) 0xFFFF
                && occLo == TerrainSwOccluder.ALL_OPAQUE_PACKED
                && occHi == TerrainSwOccluder.ALL_OPAQUE_PACKED;
        }

        int totalFaces() {
            int n = 0;
            if (solid != null && solid.ready) n += solid.faceCount;
            if (cutout != null && cutout.ready) n += cutout.faceCount;
            if (translucent != null && translucent.ready) n += translucent.faceCount;
            return n;
        }

        LayerMeta getLayer(int ord) {
            return switch (ord) {
                case LAYER_SOLID -> solid;
                case LAYER_CUTOUT -> cutout;
                case LAYER_TRANSLUCENT -> translucent;
                default -> null;
            };
        }

        void setLayer(int ord, LayerMeta lm) {
            switch (ord) {
                case LAYER_SOLID -> solid = lm;
                case LAYER_CUTOUT -> cutout = lm;
                case LAYER_TRANSLUCENT -> translucent = lm;
                default -> {
                    return;
                }
            }
            layerMask |= (1 << ord);
        }

        void clear() {
            layerMask = 0;
            if (solid != null) {
                solid.ready = false;
                solid.vertexBuffer = null;
                solid.indexBuffer = null;
            }
            if (cutout != null) {
                cutout.ready = false;
                cutout.vertexBuffer = null;
                cutout.indexBuffer = null;
            }
            if (translucent != null) {
                translucent.ready = false;
                translucent.vertexBuffer = null;
                translucent.indexBuffer = null;
            }
            occMask = 0;
            occTouchesBottom = false;
            animatedSprites = null;
            animSpriteIds = null;
            animSpriteMask = 0L;
            animIdGen = 0;
        }
    }

    private static final class BuilderState {
        final int pooledSlot;
        Reference2IntOpenHashMap<BakedQuad> refMap;
        boolean compact;
        boolean hasNonCanonicalFluid;
        int canonicalFluidCount;
        BakedQuad lastFluidQuad0;
        int lastFluidIdx0 = -1;
        BakedQuad lastFluidQuad1;
        int lastFluidIdx1 = -1;

        BuilderState(int pooledSlot) {
            this.pooledSlot = pooledSlot;
        }

        void reset() {
            if (refMap != null) {
                refMap.clear();
            }
            compact = false;
            hasNonCanonicalFluid = false;
            canonicalFluidCount = 0;
            lastFluidQuad0 = null;
            lastFluidIdx0 = -1;
            lastFluidQuad1 = null;
            lastFluidIdx1 = -1;
        }
    }

    /**
     * Bounded worker-local canonical cache for immutable fluid {@link BakedQuad}s ({@code materialInfo == null}).
     * Every cached quad is unique for its exact {@code Float.floatToIntBits} vertex positions, packed UVs,
     * and {@link Direction}, so {@code a.equals(b) <==> a == b} holds for all cached instances.
     */
    static final class FluidQuadCache {
        static final int TABLE_CAP = 4096;
        static final int TABLE_MASK = TABLE_CAP - 1;
        static final int MAX_ENTRIES = 2048;
        static final int FLUSH_THRESHOLD = 1536;

        private BakedQuad[] table;
        private int[] hashes;
        int size;
        WeakReference<FluidStateModelSet> boundModelSetRef;

        // Tier 1 zero-hash MRU for flat still-fluid UP face pairs.
        private int flatUpH0, flatUpH1;
        private long flatUpUv0_0, flatUpUv1_0, flatUpUv2_0, flatUpUv3_0;
        private long flatUpUv0_1, flatUpUv1_1, flatUpUv2_1, flatUpUv3_1;
        private BakedQuad flatUpFwd0, flatUpBack0;
        private BakedQuad flatUpFwd1, flatUpBack1;

        // Tier 1 zero-hash MRU for flat still-fluid DOWN faces.
        private int flatDownY0, flatDownY1;
        private long flatDownUv0_0, flatDownUv1_0, flatDownUv2_0, flatDownUv3_0;
        private long flatDownUv0_1, flatDownUv1_1, flatDownUv2_1, flatDownUv3_1;
        private BakedQuad flatDownQuad0, flatDownQuad1;

        // Per-section transient sprite/UV and CardinalLighting caches (cleared in finally / clear()).
        FluidStateModelSet secModelSet;
        Fluid secFluid;
        FluidModel secModel;
        long secStillUpUv0, secStillUpUv1, secStillUpUv2, secStillUpUv3;
        long secStillDownUv0, secStillDownUv1, secStillDownUv2, secStillDownUv3;
        TextureAtlasSprite secFlowSprite;
        float secFlowU0, secFlowU1, secFlowV2;
        TextureAtlasSprite secOverlaySprite;
        float secOverlayU0, secOverlayU1, secOverlayV2;

        CardinalLighting secCl;
        int secUpShade, secDownShade, secSideZShade, secSideXShade;

        BakedQuad pairFwd;
        BakedQuad pairBack;

        void clearSectionTransient() {
            secModelSet = null;
            secFluid = null;
            secModel = null;
            secFlowSprite = null;
            secOverlaySprite = null;
            secCl = null;
            pairFwd = null;
            pairBack = null;
        }

        void clear() {
            if (table != null && size > 0) {
                Arrays.fill(table, null);
            }
            size = 0;
            flatUpFwd0 = null;
            flatUpBack0 = null;
            flatUpFwd1 = null;
            flatUpBack1 = null;
            flatDownQuad0 = null;
            flatDownQuad1 = null;
            clearSectionTransient();
        }

        void maybeFlushBetweenSections() {
            if (size >= FLUSH_THRESHOLD) {
                clear();
            }
        }

        FluidModel resolveModel(FluidStateModelSet modelSet, Fluid fluidType, FluidState fluidState) {
            if (secModelSet == modelSet && secFluid == fluidType && secModel != null) {
                return secModel;
            }
            FluidStateModelSet prevBound = boundModelSetRef != null ? boundModelSetRef.get() : null;
            if (prevBound != modelSet) {
                clear();
                boundModelSetRef = new WeakReference<>(modelSet);
            }
            FluidModel model = modelSet.get(fluidState);
            secModelSet = modelSet;
            secFluid = fluidType;
            secModel = model;

            TextureAtlasSprite stillSprite = model.stillMaterial().sprite();
            float su0 = stillSprite.getU0();
            float su1 = stillSprite.getU1();
            float sv0 = stillSprite.getV0();
            float sv1 = stillSprite.getV1();
            long suv00 = UVPair.pack(su0, sv0);
            long suv01 = UVPair.pack(su0, sv1);
            long suv11 = UVPair.pack(su1, sv1);
            long suv10 = UVPair.pack(su1, sv0);
            secStillUpUv0 = suv00;
            secStillUpUv1 = suv01;
            secStillUpUv2 = suv11;
            secStillUpUv3 = suv10;
            secStillDownUv0 = suv00;
            secStillDownUv1 = suv10;
            secStillDownUv2 = suv11;
            secStillDownUv3 = suv01;

            TextureAtlasSprite flowSprite = model.flowingMaterial().sprite();
            secFlowSprite = flowSprite;
            secFlowU0 = flowSprite.getU(0.0f);
            secFlowU1 = flowSprite.getU(0.5f);
            secFlowV2 = flowSprite.getV(0.5f);

            Material.Baked overlayMat = model.overlayMaterial();
            if (overlayMat != null) {
                TextureAtlasSprite ovSprite = overlayMat.sprite();
                secOverlaySprite = ovSprite;
                secOverlayU0 = ovSprite.getU(0.0f);
                secOverlayU1 = ovSprite.getU(0.5f);
                secOverlayV2 = ovSprite.getV(0.5f);
            } else {
                secOverlaySprite = null;
            }
            return model;
        }

        void resolveShades(CardinalLighting cl) {
            if (secCl == cl) {
                return;
            }
            secCl = cl;
            float up = cl.up();
            secUpShade = Math.round(up * 255.0f) & 0xFF;
            secDownShade = Math.round(cl.down() * 255.0f) & 0xFF;
            secSideZShade = Math.round(up * cl.north() * 255.0f) & 0xFF;
            secSideXShade = Math.round(up * cl.west() * 255.0f) & 0xFF;
        }

        boolean getOrCreateFlatUpPair(float h, long uv0, long uv1, long uv2, long uv3, boolean needBack) {
            int hb = Float.floatToIntBits(h);
            if (flatUpFwd0 != null && hb == flatUpH0
                && uv0 == flatUpUv0_0 && uv1 == flatUpUv1_0 && uv2 == flatUpUv2_0 && uv3 == flatUpUv3_0) {
                if (!needBack || flatUpBack0 != null) {
                    pairFwd = flatUpFwd0;
                    pairBack = needBack ? flatUpBack0 : null;
                    if (STATS_ENABLED) STAT_FLUID_QUAD_HITS.addAndGet(needBack ? 2L : 1L);
                    return true;
                }
                BakedQuad back = getOrCreateBack(flatUpFwd0, uv0, uv3, uv2, uv1, Direction.DOWN);
                if (back != null) {
                    flatUpBack0 = back;
                }
                pairFwd = flatUpFwd0;
                pairBack = back;
                if (STATS_ENABLED) STAT_FLUID_QUAD_HITS.incrementAndGet();
                return true;
            }
            if (flatUpFwd1 != null && hb == flatUpH1
                && uv0 == flatUpUv0_1 && uv1 == flatUpUv1_1 && uv2 == flatUpUv2_1 && uv3 == flatUpUv3_1) {
                if (!needBack || flatUpBack1 != null) {
                    pairFwd = flatUpFwd1;
                    pairBack = needBack ? flatUpBack1 : null;
                    if (STATS_ENABLED) STAT_FLUID_QUAD_HITS.addAndGet(needBack ? 2L : 1L);
                    return true;
                }
                BakedQuad back = getOrCreateBack(flatUpFwd1, uv0, uv3, uv2, uv1, Direction.DOWN);
                if (back != null) {
                    flatUpBack1 = back;
                }
                pairFwd = flatUpFwd1;
                pairBack = back;
                if (STATS_ENABLED) STAT_FLUID_QUAD_HITS.incrementAndGet();
                return true;
            }
            BakedQuad fwd = getOrCreate(
                0.0f, h, 0.0f,
                0.0f, h, 1.0f,
                1.0f, h, 1.0f,
                1.0f, h, 0.0f,
                uv0, uv1, uv2, uv3, Direction.UP
            );
            if (fwd == null) {
                pairFwd = null;
                pairBack = null;
                return false;
            }
            BakedQuad back = needBack
                ? getOrCreateBack(fwd, uv0, uv3, uv2, uv1, Direction.DOWN)
                : null;
            flatUpH1 = flatUpH0;
            flatUpUv0_1 = flatUpUv0_0;
            flatUpUv1_1 = flatUpUv1_0;
            flatUpUv2_1 = flatUpUv2_0;
            flatUpUv3_1 = flatUpUv3_0;
            flatUpFwd1 = flatUpFwd0;
            flatUpBack1 = flatUpBack0;

            flatUpH0 = hb;
            flatUpUv0_0 = uv0;
            flatUpUv1_0 = uv1;
            flatUpUv2_0 = uv2;
            flatUpUv3_0 = uv3;
            flatUpFwd0 = fwd;
            flatUpBack0 = back;

            pairFwd = fwd;
            pairBack = back;
            return true;
        }

        BakedQuad getOrCreateFlatDown(float yMin, long uv0, long uv1, long uv2, long uv3) {
            int yb = Float.floatToIntBits(yMin);
            if (flatDownQuad0 != null && yb == flatDownY0
                && uv0 == flatDownUv0_0 && uv1 == flatDownUv1_0 && uv2 == flatDownUv2_0 && uv3 == flatDownUv3_0) {
                if (STATS_ENABLED) STAT_FLUID_QUAD_HITS.incrementAndGet();
                return flatDownQuad0;
            }
            if (flatDownQuad1 != null && yb == flatDownY1
                && uv0 == flatDownUv0_1 && uv1 == flatDownUv1_1 && uv2 == flatDownUv2_1 && uv3 == flatDownUv3_1) {
                if (STATS_ENABLED) STAT_FLUID_QUAD_HITS.incrementAndGet();
                return flatDownQuad1;
            }
            BakedQuad q = getOrCreate(
                0.0f, yMin, 0.0f,
                1.0f, yMin, 0.0f,
                1.0f, yMin, 1.0f,
                0.0f, yMin, 1.0f,
                uv0, uv1, uv2, uv3, Direction.DOWN
            );
            if (q != null) {
                flatDownY1 = flatDownY0;
                flatDownUv0_1 = flatDownUv0_0;
                flatDownUv1_1 = flatDownUv1_0;
                flatDownUv2_1 = flatDownUv2_0;
                flatDownUv3_1 = flatDownUv3_0;
                flatDownQuad1 = flatDownQuad0;

                flatDownY0 = yb;
                flatDownUv0_0 = uv0;
                flatDownUv1_0 = uv1;
                flatDownUv2_0 = uv2;
                flatDownUv3_0 = uv3;
                flatDownQuad0 = q;
            }
            return q;
        }

        BakedQuad getOrCreate(
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            long uv0, long uv1, long uv2, long uv3,
            Direction dir
        ) {
            int x0b = Float.floatToIntBits(x0), y0b = Float.floatToIntBits(y0), z0b = Float.floatToIntBits(z0);
            int x1b = Float.floatToIntBits(x1), y1b = Float.floatToIntBits(y1), z1b = Float.floatToIntBits(z1);
            int x2b = Float.floatToIntBits(x2), y2b = Float.floatToIntBits(y2), z2b = Float.floatToIntBits(z2);
            int x3b = Float.floatToIntBits(x3), y3b = Float.floatToIntBits(y3), z3b = Float.floatToIntBits(z3);
            int dirOrd = dir != null ? dir.ordinal() : -1;
            int hash = hashKey(
                x0b, y0b, z0b, x1b, y1b, z1b, x2b, y2b, z2b, x3b, y3b, z3b,
                uv0, uv1, uv2, uv3, dirOrd
            );
            BakedQuad[] tab = this.table;
            int[] hTab = this.hashes;
            if (tab == null) {
                tab = new BakedQuad[TABLE_CAP];
                hTab = new int[TABLE_CAP];
                this.table = tab;
                this.hashes = hTab;
            }
            int slot = hash & TABLE_MASK;
            while (true) {
                BakedQuad q = tab[slot];
                if (q == null) {
                    if (size >= MAX_ENTRIES) {
                        if (STATS_ENABLED) STAT_FLUID_QUAD_OVERFLOW.incrementAndGet();
                        return null;
                    }
                    BakedQuad created = new BakedQuad(
                        new Vector3f(x0, y0, z0),
                        new Vector3f(x1, y1, z1),
                        new Vector3f(x2, y2, z2),
                        new Vector3f(x3, y3, z3),
                        uv0, uv1, uv2, uv3, dir, null
                    );
                    tab[slot] = created;
                    hTab[slot] = hash;
                    size++;
                    if (STATS_ENABLED) STAT_FLUID_QUAD_MISSES.incrementAndGet();
                    return created;
                }
                if (hTab[slot] == hash && matches(
                    q, x0b, y0b, z0b, x1b, y1b, z1b, x2b, y2b, z2b, x3b, y3b, z3b,
                    uv0, uv1, uv2, uv3, dir)) {
                    if (STATS_ENABLED) STAT_FLUID_QUAD_HITS.incrementAndGet();
                    return q;
                }
                slot = (slot + 1) & TABLE_MASK;
            }
        }

        BakedQuad getOrCreateBack(
            BakedQuad fwd, long uv0, long uv1, long uv2, long uv3, Direction oppDir
        ) {
            Vector3fc p0 = fwd.position0();
            Vector3fc p1 = fwd.position3();
            Vector3fc p2 = fwd.position2();
            Vector3fc p3 = fwd.position1();
            int x0b = Float.floatToIntBits(p0.x()), y0b = Float.floatToIntBits(p0.y()), z0b = Float.floatToIntBits(p0.z());
            int x1b = Float.floatToIntBits(p1.x()), y1b = Float.floatToIntBits(p1.y()), z1b = Float.floatToIntBits(p1.z());
            int x2b = Float.floatToIntBits(p2.x()), y2b = Float.floatToIntBits(p2.y()), z2b = Float.floatToIntBits(p2.z());
            int x3b = Float.floatToIntBits(p3.x()), y3b = Float.floatToIntBits(p3.y()), z3b = Float.floatToIntBits(p3.z());
            int dirOrd = oppDir != null ? oppDir.ordinal() : -1;
            int hash = hashKey(
                x0b, y0b, z0b, x1b, y1b, z1b, x2b, y2b, z2b, x3b, y3b, z3b,
                uv0, uv1, uv2, uv3, dirOrd
            );
            BakedQuad[] tab = this.table;
            int[] hTab = this.hashes;
            if (tab == null) {
                tab = new BakedQuad[TABLE_CAP];
                hTab = new int[TABLE_CAP];
                this.table = tab;
                this.hashes = hTab;
            }
            int slot = hash & TABLE_MASK;
            while (true) {
                BakedQuad q = tab[slot];
                if (q == null) {
                    if (size >= MAX_ENTRIES) {
                        if (STATS_ENABLED) STAT_FLUID_QUAD_OVERFLOW.incrementAndGet();
                        return null;
                    }
                    BakedQuad created = new BakedQuad(p0, p1, p2, p3, uv0, uv1, uv2, uv3, oppDir, null);
                    tab[slot] = created;
                    hTab[slot] = hash;
                    size++;
                    if (STATS_ENABLED) STAT_FLUID_QUAD_MISSES.incrementAndGet();
                    return created;
                }
                if (hTab[slot] == hash && matches(
                    q, x0b, y0b, z0b, x1b, y1b, z1b, x2b, y2b, z2b, x3b, y3b, z3b,
                    uv0, uv1, uv2, uv3, oppDir)) {
                    if (STATS_ENABLED) STAT_FLUID_QUAD_HITS.incrementAndGet();
                    return q;
                }
                slot = (slot + 1) & TABLE_MASK;
            }
        }

        private static int hashKey(
            int x0, int y0, int z0,
            int x1, int y1, int z1,
            int x2, int y2, int z2,
            int x3, int y3, int z3,
            long uv0, long uv1, long uv2, long uv3,
            int dirOrd
        ) {
            int h = dirOrd;
            h = h * 31 + x0; h = h * 31 + y0; h = h * 31 + z0;
            h = h * 31 + x1; h = h * 31 + y1; h = h * 31 + z1;
            h = h * 31 + x2; h = h * 31 + y2; h = h * 31 + z2;
            h = h * 31 + x3; h = h * 31 + y3; h = h * 31 + z3;
            h = h * 31 + Long.hashCode(uv0);
            h = h * 31 + Long.hashCode(uv1);
            h = h * 31 + Long.hashCode(uv2);
            h = h * 31 + Long.hashCode(uv3);
            h ^= (h >>> 16);
            h *= 0x85ebca6b;
            h ^= (h >>> 13);
            h *= 0xc2b2ae35;
            h ^= (h >>> 16);
            return h;
        }

        private static boolean matches(
            BakedQuad q,
            int x0b, int y0b, int z0b,
            int x1b, int y1b, int z1b,
            int x2b, int y2b, int z2b,
            int x3b, int y3b, int z3b,
            long uv0, long uv1, long uv2, long uv3,
            Direction dir
        ) {
            if (q.direction() != dir
                || q.packedUV0() != uv0
                || q.packedUV1() != uv1
                || q.packedUV2() != uv2
                || q.packedUV3() != uv3) {
                return false;
            }
            Vector3fc p0 = q.position0();
            if (Float.floatToIntBits(p0.x()) != x0b
                || Float.floatToIntBits(p0.y()) != y0b
                || Float.floatToIntBits(p0.z()) != z0b) {
                return false;
            }
            Vector3fc p1 = q.position1();
            if (Float.floatToIntBits(p1.x()) != x1b
                || Float.floatToIntBits(p1.y()) != y1b
                || Float.floatToIntBits(p1.z()) != z1b) {
                return false;
            }
            Vector3fc p2 = q.position2();
            if (Float.floatToIntBits(p2.x()) != x2b
                || Float.floatToIntBits(p2.y()) != y2b
                || Float.floatToIntBits(p2.z()) != z2b) {
                return false;
            }
            Vector3fc p3 = q.position3();
            return Float.floatToIntBits(p3.x()) == x3b
                && Float.floatToIntBits(p3.y()) == y3b
                && Float.floatToIntBits(p3.z()) == z3b;
        }
    }

    static final class CompileContext {
        boolean active;
        int originX, originY, originZ;
        long sectionKey;
        boolean occActive;
        short occMask;
        boolean occTouchesBottom;
        long occLo;
        long occHi;
        final byte[] occCounts = new byte[256];
        Fluid lastFluid;
        boolean hasBounds;
        float minX, minY, minZ, maxX, maxY, maxZ;
        int sectionChebDist;
        final BucketData[] layerBuckets = new BucketData[LAYER_COUNT];
        final ReferenceOpenHashSet<SpriteContents> animatedSprites = new ReferenceOpenHashSet<>(8);
        SectionCompiler.Results finishedResults;
        boolean hasLastBuiltCompact;
        boolean lastBuiltCompact;

        final BuilderState[] builderStates = {
            new BuilderState(0), new BuilderState(1), new BuilderState(2)
        };
        final boolean[] builderInUse = new boolean[LAYER_COUNT];

        // Scratch & caches for fast SectionCompiler.compile().
        final BlockPos.MutableBlockPos blockCursor = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos fluidScratchPos = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos aoScratchPos = new BlockPos.MutableBlockPos();
        final Object[] paletteSnap = new Object[2];
        final RegionBlockCache regionCache = new RegionBlockCache();
        boolean regionCacheInUse;
        final CompileOutputs outputs = new CompileOutputs();
        boolean outputsInUse;

        SoftReference<ModelBlockRenderer> cachedModelRendererRef;
        boolean cachedModelAo;
        WeakReference<BlockColors> cachedBlockColorsRef;
        boolean modelRendererInUse;

        SoftReference<FluidRenderer> cachedFluidRendererRef;
        WeakReference<FluidStateModelSet> cachedFluidModelSetRef;

        FastLightCache activeLightCache;

        WeakReference<BlockStateModelSet> cachedModelSetRef;
        boolean cachedCutoutLeaves;
        int localCacheEpoch;
        static final int MODEL_CACHE_MAX = 4096;
        /** 2-way LRU overflow cache (256 sets x 2 ways = 512 slots), lazily allocated once {@link #modelCache} hits {@link #MODEL_CACHE_MAX}. */
        static final int MODEL_OVERFLOW_SETS = 256;
        private static final int MODEL_OVERFLOW_SET_MASK = MODEL_OVERFLOW_SETS - 1;
        final Reference2ObjectOpenHashMap<BlockState, ModelEntry> modelCache = new Reference2ObjectOpenHashMap<>(128);
        BlockState[] modelOverflowKeys;
        ModelEntry[] modelOverflowVals;
        final ArrayList<BlockStateModelPart> scratchParts = new ArrayList<>(4);
        final RandomSource scratchRandom = RandomSource.createThreadLocalInstance(0L);
        final Reference2IntOpenHashMap<BakedQuad> quadShapeCache = new Reference2IntOpenHashMap<>(256);
        final FluidQuadCache fluidQuadCache = new FluidQuadCache();
        BakedQuad canonicalFluidQuad;
        final long[] visOpaqueBits = new long[64];
        boolean visOpaqueDirty;
        int[] visQueue;
        final BlockModelAccel.ThreadScratch modelScratch = new BlockModelAccel.ThreadScratch();

        {
            quadShapeCache.defaultReturnValue(-1);
        }

        void clearModelCaches() {
            cachedModelSetRef = null;
            cachedFluidModelSetRef = null;
            cachedBlockColorsRef = null;
            cachedModelRendererRef = null;
            cachedFluidRendererRef = null;
            modelCache.clear();
            modelOverflowKeys = null;
            modelOverflowVals = null;
            quadShapeCache.clear();
            fluidQuadCache.clear();
            fluidQuadCache.boundModelSetRef = null;
            canonicalFluidQuad = null;
            modelScratch.clear();
        }

        ModelBlockRenderer acquireModelRenderer(boolean ao, BlockColors colors) {
            ModelBlockRenderer cached = cachedModelRendererRef != null ? cachedModelRendererRef.get() : null;
            BlockColors prevColors = cachedBlockColorsRef != null ? cachedBlockColorsRef.get() : null;
            if (cached == null || cachedModelAo != ao || prevColors != colors) {
                cached = new ModelBlockRenderer(ao, true, colors);
                cachedModelRendererRef = new SoftReference<>(cached);
                cachedModelAo = ao;
                cachedBlockColorsRef = new WeakReference<>(colors);
            }
            modelRendererInUse = true;
            return cached;
        }

        FluidRenderer getFluidRenderer(FluidStateModelSet fluidModelSet) {
            FluidRenderer cached = cachedFluidRendererRef != null ? cachedFluidRendererRef.get() : null;
            FluidStateModelSet prevSet = cachedFluidModelSetRef != null ? cachedFluidModelSetRef.get() : null;
            if (cached == null || prevSet != fluidModelSet) {
                cached = new FluidRenderer(fluidModelSet);
                cachedFluidRendererRef = new SoftReference<>(cached);
                cachedFluidModelSetRef = new WeakReference<>(fluidModelSet);
            }
            return cached;
        }

        CompileOutputs acquireOutputs(SectionBufferBuilderPack pack) {
            outputsInUse = true;
            outputs.bind(pack);
            return outputs;
        }

        ModelEntry getModelEntry(BlockStateModelSet modelSet, boolean cutoutLeaves, BlockState state) {
            BlockStateModelSet prevSet = cachedModelSetRef != null ? cachedModelSetRef.get() : null;
            if (prevSet != modelSet || cachedCutoutLeaves != cutoutLeaves) {
                if (prevSet != modelSet) {
                    quadShapeCache.clear();
                    modelScratch.clear();
                }
                cachedModelSetRef = new WeakReference<>(modelSet);
                cachedCutoutLeaves = cutoutLeaves;
                modelCache.clear();
                if (modelOverflowKeys != null) {
                    Arrays.fill(modelOverflowKeys, null);
                    Arrays.fill(modelOverflowVals, null);
                }
            }
            ModelEntry entry = modelCache.get(state);
            if (entry != null) {
                return entry;
            }
            BlockState[] ovKeys = modelOverflowKeys;
            int ovSlot = -1;
            if (ovKeys != null && state != null) {
                int h = System.identityHashCode(state) * 0x9E3779B9;
                ovSlot = ((h ^ (h >>> 16)) & MODEL_OVERFLOW_SET_MASK) << 1;
                if (ovKeys[ovSlot] == state) {
                    return modelOverflowVals[ovSlot];
                }
                if (ovKeys[ovSlot + 1] == state) {
                    ModelEntry hit = modelOverflowVals[ovSlot + 1];
                    ovKeys[ovSlot + 1] = ovKeys[ovSlot];
                    modelOverflowVals[ovSlot + 1] = modelOverflowVals[ovSlot];
                    ovKeys[ovSlot] = state;
                    modelOverflowVals[ovSlot] = hit;
                    return hit;
                }
            }
            BlockStateModel model = modelSet.get(state);
            boolean forceOpaque = ModelBlockRenderer.forceOpaque(cutoutLeaves, state);
            boolean isMarrow = state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef;
            boolean isSingleVariant = model != null && model.getClass() == SingleVariant.class;
            BlockModelAccel.SingleVariantMeta svMeta = (!DISABLE_FAST_MODEL_CULL && isSingleVariant && !isMarrow)
                ? modelScratch.getOrExtract((SingleVariant) model, scratchRandom, scratchParts)
                : null;
            boolean noUnculled = !isMarrow && (svMeta != null ? svMeta.unculledQuads == null : hasNoUnculledQuads(model));
            entry = new ModelEntry(model, forceOpaque, noUnculled, isMarrow, isSingleVariant, svMeta);
            if (modelCache.size() < MODEL_CACHE_MAX) {
                modelCache.put(state, entry);
            } else {
                if (ovKeys == null) {
                    ovKeys = new BlockState[MODEL_OVERFLOW_SETS << 1];
                    modelOverflowKeys = ovKeys;
                    modelOverflowVals = new ModelEntry[MODEL_OVERFLOW_SETS << 1];
                    int h = System.identityHashCode(state) * 0x9E3779B9;
                    ovSlot = ((h ^ (h >>> 16)) & MODEL_OVERFLOW_SET_MASK) << 1;
                }
                ovKeys[ovSlot + 1] = ovKeys[ovSlot];
                modelOverflowVals[ovSlot + 1] = modelOverflowVals[ovSlot];
                ovKeys[ovSlot] = state;
                modelOverflowVals[ovSlot] = entry;
            }
            return entry;
        }

        @SuppressWarnings("unchecked")
        private boolean hasNoUnculledQuads(BlockStateModel model) {
            if (model == null) {
                return false;
            }
            if (model.getClass() == SingleVariant.class) {
                scratchParts.clear();
                try {
                    model.collectParts(scratchRandom, scratchParts);
                    if (scratchParts.isEmpty()) {
                        return true;
                    }
                    for (int i = 0, n = scratchParts.size(); i < n; i++) {
                        if (!scratchParts.get(i).getQuads(null).isEmpty()) {
                            return false;
                        }
                    }
                    return true;
                } finally {
                    scratchParts.clear();
                }
            }
            if (model.getClass() == WeightedVariants.class && model instanceof WeightedVariantsAccess wva) {
                Object rawList = wva.marrow$weightedList();
                if (!(rawList instanceof WeightedList<?> wl)) {
                    return false;
                }
                List<Weighted<BlockStateModel>> items = ((WeightedList<BlockStateModel>) wl).unwrap();
                if (items.isEmpty()) {
                    return false;
                }
                for (int i = 0, n = items.size(); i < n; i++) {
                    if (!hasNoUnculledQuads(items.get(i).value())) {
                        return false;
                    }
                }
                return true;
            }
            return false;
        }

        int getQuadShapeFlags(BakedQuad quad) {
            int flags = quadShapeCache.getInt(quad);
            if (flags != -1) {
                return flags;
            }
            flags = classifyQuadShape(quad);
            if (quadShapeCache.size() >= 8192) {
                quadShapeCache.clear();
            }
            quadShapeCache.put(quad, flags);
            return flags;
        }

        byte[] qBucket = new byte[128];
        float[] qPlane = new float[128];
        float[] qMinX = new float[128];
        float[] qMinY = new float[128];
        float[] qMinZ = new float[128];
        float[] qMaxX = new float[128];
        float[] qMaxY = new float[128];
        float[] qMaxZ = new float[128];

        byte[] fBucket = new byte[1024];
        final int[] counts = new int[BUCKET_COUNT];
        final int[] subCounts = new int[SUB_BUCKET_COUNT];
        final int[] cursor = new int[SUB_BUCKET_COUNT];
        final float[] planeExt = new float[6];
        ByteBuffer scratchBuf;

        void begin(SectionPos pos, boolean trackOcc) {
            active = true;
            sectionKey = pos.asLong();
            sectionChebDist = camSecReady ? Math.max(Math.abs(pos.x() - camSecX), Math.abs(pos.z() - camSecZ)) : 0;
            originX = pos.minBlockX();
            originY = pos.minBlockY();
            originZ = pos.minBlockZ();
            occActive = trackOcc;
            if (trackOcc) {
                Arrays.fill(occCounts, (byte) 0);
            }
            lastFluid = null;
            canonicalFluidQuad = null;
            fluidQuadCache.maybeFlushBetweenSections();
            finishedResults = null;
            hasLastBuiltCompact = false;
            clearOutputs();
            for (int i = 0; i < LAYER_COUNT; i++) {
                if (builderInUse[i]) {
                    builderStates[i].reset();
                    builderInUse[i] = false;
                }
            }
        }

        void clearOutputs() {
            hasBounds = false;
            minX = Float.POSITIVE_INFINITY;
            minY = Float.POSITIVE_INFINITY;
            minZ = Float.POSITIVE_INFINITY;
            maxX = Float.NEGATIVE_INFINITY;
            maxY = Float.NEGATIVE_INFINITY;
            maxZ = Float.NEGATIVE_INFINITY;
            layerBuckets[0] = null;
            layerBuckets[1] = null;
            layerBuckets[2] = null;
            occMask = 0;
            occTouchesBottom = false;
            occLo = 0L;
            occHi = 0L;
            animatedSprites.clear();
        }

        void resetBucketScan() {
            Arrays.fill(counts, 0);
            Arrays.fill(subCounts, 0);
            planeExt[0] = Float.NEGATIVE_INFINITY; planeExt[1] = Float.POSITIVE_INFINITY;
            planeExt[2] = Float.NEGATIVE_INFINITY; planeExt[3] = Float.POSITIVE_INFINITY;
            planeExt[4] = Float.NEGATIVE_INFINITY; planeExt[5] = Float.POSITIVE_INFINITY;
        }

        void storeBounds(float mnX, float mnY, float mnZ, float mxX, float mxY, float mxZ) {
            minX = mnX; minY = mnY; minZ = mnZ;
            maxX = mxX; maxY = mxY; maxZ = mxZ;
            hasBounds = true;
        }

        /** Packs the longest (tie-break highest) all-opaque Y run of each 4x4 column. */
        boolean finalizeOccluder() {
            occActive = false;
            int mask = 0;
            long lo = 0L;
            long hi = 0L;
            boolean touchesBot = false;
            for (int col = 0; col < 16; col++) {
                int base = col << 4;
                int bestY0 = 0, bestLen = 0, runY0 = 0, runLen = 0;
                for (int y = 0; y < 16; y++) {
                    if (occCounts[base + y] == 16) {
                        if (runLen == 0) runY0 = y;
                        runLen++;
                        if (runLen >= bestLen) {
                            bestLen = runLen;
                            bestY0 = runY0;
                        }
                    } else {
                        runLen = 0;
                    }
                }
                if (bestLen > 0) {
                    mask |= (1 << col);
                    if (bestY0 == 0) touchesBot = true;
                    long packed = ((bestY0 + bestLen - 1) << 4) | bestY0;
                    if (col < 8) lo |= packed << (col << 3);
                    else hi |= packed << ((col - 8) << 3);
                }
            }
            occMask = (short) mask;
            occLo = lo;
            occHi = hi;
            occTouchesBottom = touchesBot;
            return mask == 0xFFFF
                && lo == TerrainSwOccluder.ALL_OPAQUE_PACKED
                && hi == TerrainSwOccluder.ALL_OPAQUE_PACKED;
        }

        void ensureQuadCapacity(int n) {
            if (n <= qBucket.length) {
                return;
            }
            int cap = Math.max(n, qBucket.length << 1);
            qBucket = new byte[cap];
            qPlane = new float[cap];
            qMinX = new float[cap];
            qMinY = new float[cap];
            qMinZ = new float[cap];
            qMaxX = new float[cap];
            qMaxY = new float[cap];
            qMaxZ = new float[cap];
        }

        void ensureFaceCapacity(int n) {
            if (n > fBucket.length) {
                fBucket = new byte[Math.max(n, fBucket.length << 1)];
            }
        }

        long ensureScratchBytes(int bytes) {
            if (scratchBuf == null || scratchBuf.capacity() < bytes) {
                int cap = Math.max(65_536, Integer.highestOneBit(Math.max(1, bytes - 1)) << 1);
                if (cap < bytes) {
                    cap = bytes;
                }
                // Managed direct ByteBuffer so worker-thread termination reclaims memory cleanly.
                scratchBuf = ByteBuffer.allocateDirect(cap).order(ByteOrder.nativeOrder());
            }
            return MemoryUtil.memAddress0(scratchBuf);
        }
    }

    /**
     * Lazy VarHandle accessor for published light storage maps on vanilla {@link LevelLightEngine}.
     * Falls back cleanly to vanilla {@code LightCoordsUtil.BrightnessGetter.DEFAULT} if unavailable.
     */
    private static final class LightLayerAccess {
        static final Class<?> SKY_MAP_CLASS;
        static final VarHandle VH_ENGINE_STORAGE;
        static final VarHandle VH_VISIBLE_SECTION_DATA;
        static final VarHandle VH_SKY_TOP_SECTIONS;
        static final VarHandle VH_SKY_CURRENT_LOWEST_Y;
        static final boolean AVAILABLE;

        static {
            Class<?> skyMapCls = null;
            VarHandle vhStorage = null;
            VarHandle vhVisible = null;
            VarHandle vhSkyTop = null;
            VarHandle vhSkyLow = null;
            boolean ok = false;
            try {
                MethodHandles.Lookup self = MethodHandles.lookup();
                MethodHandles.Lookup lEng = MethodHandles.privateLookupIn(LightEngine.class, self);
                vhStorage = lEng.findVarHandle(LightEngine.class, "storage", LayerLightSectionStorage.class);

                MethodHandles.Lookup lSto = MethodHandles.privateLookupIn(LayerLightSectionStorage.class, self);
                vhVisible = lSto.findVarHandle(
                    LayerLightSectionStorage.class, "visibleSectionData", DataLayerStorageMap.class);

                skyMapCls = Class.forName(
                    "net.minecraft.world.level.lighting.SkyLightSectionStorage$SkyDataLayerStorageMap");
                MethodHandles.Lookup lSky = MethodHandles.privateLookupIn(skyMapCls, self);
                vhSkyTop = lSky.findVarHandle(skyMapCls, "topSections", Long2IntOpenHashMap.class);
                vhSkyLow = lSky.findVarHandle(skyMapCls, "currentLowestY", int.class);
                ok = true;
            } catch (ReflectiveOperationException | SecurityException e) {
                ok = false;
            }
            SKY_MAP_CLASS = skyMapCls;
            VH_ENGINE_STORAGE = vhStorage;
            VH_VISIBLE_SECTION_DATA = vhVisible;
            VH_SKY_TOP_SECTIONS = vhSkyTop;
            VH_SKY_CURRENT_LOWEST_Y = vhSkyLow;
            AVAILABLE = ok;
        }

        static LayerLightSectionStorage<?> getStorage(LightEngine<?, ?> engine) {
            return (LayerLightSectionStorage<?>) VH_ENGINE_STORAGE.get(engine);
        }

        static DataLayerStorageMap<?> getVisibleSectionData(LayerLightSectionStorage<?> storage) {
            return (DataLayerStorageMap<?>) VH_VISIBLE_SECTION_DATA.getVolatile(storage);
        }

        static Long2IntOpenHashMap getSkyTopSections(DataLayerStorageMap<?> map) {
            return (Long2IntOpenHashMap) VH_SKY_TOP_SECTIONS.get(map);
        }

        static int getSkyCurrentLowestY(DataLayerStorageMap<?> map) {
            return (int) VH_SKY_CURRENT_LOWEST_Y.get(map);
        }
    }

    static final class FastLightCache {
        private static final int DIM = 20;
        private static final int SIZE = DIM * DIM * DIM;
        private static final int FB_MASK = 255;

        static final int AO_FLAG_HAS_SAMPLE = 1 << 16;
        static final int AO_FLAG_PERMEABLE = 1 << 17;
        static final int AO_FLAG_SOLID = 1 << 18;
        static final int AO_SAMPLE_MASK = 0x1FFFF;

        private static final int LIGHT_LAYER_UNINIT = 0;
        private static final int LIGHT_LAYER_ACTIVE = 1;
        private static final int LIGHT_LAYER_UNSUPPORTED = 2;

        final int[] colorVal = new int[SIZE];
        final short[] colorStamp = new short[SIZE];
        private final float[] shadeVal = new float[SIZE];
        private final short[] shadeStamp = new short[SIZE];

        // Single-array 64 KiB fused 20x20x20 AO sample cache for actual RegionBlockCache states.
        // Low 32 bits: [0..15] stamp, [16] HAS_SAMPLE, [17] PERMEABLE, [18] SOLID,
        //              [20..23] resolved block light (0..15), [24..27] resolved sky light (0..15).
        // High 32 bits: Float.floatToRawIntBits(shade).
        final long[] aoPacked = new long[SIZE];
        private boolean hasGeneralShadeWrites;

        static int unpackAoLight(long entry) {
            int lo = (int) entry;
            return ((lo >>> 16) & 0xF0) | ((lo >>> 4) & 0x00F00000);
        }

        static float unpackAoShade(long entry) {
            return Float.intBitsToFloat((int) (entry >>> 32));
        }

        private static long packAoEntry(int sInt, int light, float shade, boolean permeable, boolean solid) {
            int lo = sInt | AO_FLAG_HAS_SAMPLE
                | ((light & 0xF0) << 16)
                | ((light & 0x00F00000) << 4);
            if (permeable) lo |= AO_FLAG_PERMEABLE;
            if (solid) lo |= AO_FLAG_SOLID;
            return (((long) Float.floatToRawIntBits(shade)) << 32) | (lo & 0xFFFFFFFFL);
        }

        /** Lazy holder for vanilla AirBlock default states (avoids triggering Bootstrap on slim CP). */
        private static final class AirStates {
            static final BlockState AIR = Blocks.AIR.defaultBlockState();
            static final BlockState CAVE_AIR = Blocks.CAVE_AIR.defaultBlockState();
        }

        // Guarded 3x3x3 published visibleSectionData DataLayer cache (cleared on reset).
        private int lightLayerState = LIGHT_LAYER_UNINIT;
        private int minLightSecX, minLightSecY, minLightSecZ;
        private BlockLightSectionStorage blockStorage;
        private SkyLightSectionStorage skyStorage;
        private DataLayerStorageMap<?> blockVisibleMap;
        private DataLayerStorageMap<?> skyVisibleMap;
        private Long2IntOpenHashMap skyTopSectionsMap;
        private int skyCurrentLowestY;
        private final DataLayer[] blockLayers = new DataLayer[27];
        private final DataLayer[] skyLayers = new DataLayer[27];
        private final int[] skyColTop = new int[9];
        private int blockPopulatedMask;
        private int skyPopulatedMask;
        private int skyColPopulatedMask;

        private final long[] fbColorKey = new long[FB_MASK + 1];
        private final int[] fbColorVal = new int[FB_MASK + 1];
        private final short[] fbColorStamp = new short[FB_MASK + 1];

        private final long[] fbShadeKey = new long[FB_MASK + 1];
        private final float[] fbShadeVal = new float[FB_MASK + 1];
        private final short[] fbShadeStamp = new short[FB_MASK + 1];

        // Compile-local stats counters flushed on reset() to avoid worker-thread atomic contention.
        int localLightHits;
        int localLightMisses;
        int localFastAoHits;
        int localFusedAoHits;
        int localFusedAoMisses;
        int localLightLayerHits;
        int localLightLayerFallbacks;

        short stamp = 1;
        boolean anchored;
        boolean enabled;
        int baseX, baseY, baseZ;
        Object lastGetter;

        void flushStats() {
            if (!STATS_ENABLED) {
                return;
            }
            if (localLightHits != 0) {
                STAT_LIGHT_HITS.addAndGet(localLightHits);
                localLightHits = 0;
            }
            if (localLightMisses != 0) {
                STAT_LIGHT_MISSES.addAndGet(localLightMisses);
                localLightMisses = 0;
            }
            if (localFastAoHits != 0) {
                STAT_FAST_AO_HITS.addAndGet(localFastAoHits);
                localFastAoHits = 0;
            }
            if (localFusedAoHits != 0) {
                STAT_FUSED_AO_HITS.addAndGet(localFusedAoHits);
                localFusedAoHits = 0;
            }
            if (localFusedAoMisses != 0) {
                STAT_FUSED_AO_MISSES.addAndGet(localFusedAoMisses);
                localFusedAoMisses = 0;
            }
            if (localLightLayerHits != 0) {
                STAT_LIGHT_LAYER_HITS.addAndGet(localLightLayerHits);
                localLightLayerHits = 0;
            }
            if (localLightLayerFallbacks != 0) {
                STAT_LIGHT_LAYER_FALLBACKS.addAndGet(localLightLayerFallbacks);
                localLightLayerFallbacks = 0;
            }
        }

        void clearLightLayerCache() {
            lightLayerState = LIGHT_LAYER_UNINIT;
            blockStorage = null;
            skyStorage = null;
            blockVisibleMap = null;
            skyVisibleMap = null;
            skyTopSectionsMap = null;
            if (blockPopulatedMask != 0) {
                Arrays.fill(blockLayers, null);
                blockPopulatedMask = 0;
            }
            if (skyPopulatedMask != 0) {
                Arrays.fill(skyLayers, null);
                skyPopulatedMask = 0;
            }
            skyColPopulatedMask = 0;
        }

        boolean hasRetainedLightRefs() {
            if (blockStorage != null || skyStorage != null || blockVisibleMap != null
                || skyVisibleMap != null || skyTopSectionsMap != null) {
                return true;
            }
            for (int i = 0; i < 27; i++) {
                if (blockLayers[i] != null || skyLayers[i] != null) {
                    return true;
                }
            }
            return false;
        }

        void reset() {
            flushStats();
            lastGetter = null;
            anchored = false;
            hasGeneralShadeWrites = false;
            clearLightLayerCache();
            int next = (stamp & 0xFFFF) + 1;
            if (next > 0xFFFF) {
                Arrays.fill(colorStamp, (short) 0);
                Arrays.fill(shadeStamp, (short) 0);
                Arrays.fill(aoPacked, 0L);
                Arrays.fill(fbColorStamp, (short) 0);
                Arrays.fill(fbShadeStamp, (short) 0);
                next = 1;
            }
            stamp = (short) next;
        }

        void anchorForSection(Object getter, int bx, int by, int bz) {
            if (getter != lastGetter || !anchored || baseX != bx || baseY != by || baseZ != bz) {
                reset();
                lastGetter = getter;
            }
            baseX = bx;
            baseY = by;
            baseZ = bz;
            anchored = true;
        }

        private int initLightLayerCache(BlockAndLightGetter getter) {
            if (getter == null || getter.getClass() != RenderSectionRegion.class) {
                lightLayerState = LIGHT_LAYER_UNSUPPORTED;
                return LIGHT_LAYER_UNSUPPORTED;
            }
            LevelLightEngine lle = ((RenderSectionRegion) getter).getLightEngine();
            if (lle == null || lle.getClass() != LevelLightEngine.class) {
                lightLayerState = LIGHT_LAYER_UNSUPPORTED;
                return LIGHT_LAYER_UNSUPPORTED;
            }
            LayerLightEventListener bListener = lle.getLayerListener(LightLayer.BLOCK);
            BlockLightSectionStorage bSto;
            if (bListener == LayerLightEventListener.DummyLightLayerEventListener.INSTANCE) {
                bSto = null;
            } else if (bListener != null && bListener.getClass() == BlockLightEngine.class) {
                LayerLightSectionStorage<?> st = LightLayerAccess.getStorage((LightEngine<?, ?>) bListener);
                if (st != null && st.getClass() == BlockLightSectionStorage.class) {
                    bSto = (BlockLightSectionStorage) st;
                } else {
                    lightLayerState = LIGHT_LAYER_UNSUPPORTED;
                    return LIGHT_LAYER_UNSUPPORTED;
                }
            } else {
                lightLayerState = LIGHT_LAYER_UNSUPPORTED;
                return LIGHT_LAYER_UNSUPPORTED;
            }

            LayerLightEventListener sListener = lle.getLayerListener(LightLayer.SKY);
            SkyLightSectionStorage sSto;
            if (sListener == LayerLightEventListener.DummyLightLayerEventListener.INSTANCE) {
                sSto = null;
            } else if (sListener != null && sListener.getClass() == SkyLightEngine.class) {
                LayerLightSectionStorage<?> st = LightLayerAccess.getStorage((LightEngine<?, ?>) sListener);
                if (st != null && st.getClass() == SkyLightSectionStorage.class) {
                    sSto = (SkyLightSectionStorage) st;
                } else {
                    lightLayerState = LIGHT_LAYER_UNSUPPORTED;
                    return LIGHT_LAYER_UNSUPPORTED;
                }
            } else {
                lightLayerState = LIGHT_LAYER_UNSUPPORTED;
                return LIGHT_LAYER_UNSUPPORTED;
            }

            blockStorage = bSto;
            skyStorage = sSto;
            blockVisibleMap = null;
            skyVisibleMap = null;
            skyTopSectionsMap = null;
            blockPopulatedMask = 0;
            skyPopulatedMask = 0;
            skyColPopulatedMask = 0;
            minLightSecX = ((baseX + 2) >> 4) - 1;
            minLightSecY = ((baseY + 2) >> 4) - 1;
            minLightSecZ = ((baseZ + 2) >> 4) - 1;
            lightLayerState = LIGHT_LAYER_ACTIVE;
            return LIGHT_LAYER_ACTIVE;
        }

        private int fallbackPackedBrightness(
            BlockAndLightGetter getter,
            int x, int y, int z,
            BlockPos existingPos,
            BlockPos.MutableBlockPos scratch
        ) {
            if (STATS_ENABLED) localLightLayerFallbacks++;
            BlockPos pos = existingPos != null ? existingPos : scratch.set(x, y, z);
            return LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(getter, pos);
        }

        private DataLayer resolveBlockLayer(
            DataLayerStorageMap<?> curBMap, int sx, int sy, int sz, int secIdx, int secBit
        ) {
            if (curBMap != blockVisibleMap) {
                blockVisibleMap = curBMap;
                if (blockPopulatedMask != 0) {
                    Arrays.fill(blockLayers, null);
                    blockPopulatedMask = 0;
                }
            }
            DataLayer bdl = curBMap.getLayer(SectionPos.asLong(sx, sy, sz));
            blockLayers[secIdx] = bdl;
            blockPopulatedMask |= secBit;
            return bdl;
        }

        private boolean refreshSkyMapAndCol(
            DataLayerStorageMap<?> curSMap, int sx, int sz, int colIdx, int colBit
        ) {
            if (curSMap == null || curSMap.getClass() != LightLayerAccess.SKY_MAP_CLASS) {
                return false;
            }
            if (curSMap != skyVisibleMap) {
                skyVisibleMap = curSMap;
                skyTopSectionsMap = LightLayerAccess.getSkyTopSections(curSMap);
                skyCurrentLowestY = LightLayerAccess.getSkyCurrentLowestY(curSMap);
                if (skyPopulatedMask != 0) {
                    Arrays.fill(skyLayers, null);
                    skyPopulatedMask = 0;
                }
                skyColPopulatedMask = 0;
            }
            Long2IntOpenHashMap topMap = skyTopSectionsMap;
            if (topMap == null) {
                return false;
            }
            skyColTop[colIdx] = topMap.get(SectionPos.getZeroNode(sx, sz));
            skyColPopulatedMask |= colBit;
            return true;
        }

        private DataLayer resolveSkyLayer(
            DataLayerStorageMap<?> curSMap, int sx, int sy, int sz, int secIdx, int secBit
        ) {
            DataLayer sdl = curSMap.getLayer(SectionPos.asLong(sx, sy, sz));
            skyLayers[secIdx] = sdl;
            skyPopulatedMask |= secBit;
            return sdl;
        }

        int fetchPackedBrightness(
            BlockAndLightGetter getter,
            int x, int y, int z,
            BlockPos existingPos,
            BlockPos.MutableBlockPos scratch
        ) {
            if (!DISABLE_LIGHT_LAYER_CACHE && LightLayerAccess.AVAILABLE) {
                int state = lightLayerState;
                if (state == LIGHT_LAYER_UNINIT) {
                    state = initLightLayerCache(getter);
                }
                if (state == LIGHT_LAYER_ACTIVE) {
                    int sx = x >> 4;
                    int sy = y >> 4;
                    int sz = z >> 4;
                    int lsx = sx - minLightSecX;
                    int lsy = sy - minLightSecY;
                    int lsz = sz - minLightSecZ;
                    if ((lsx | lsy | lsz) >= 0 && lsx < 3 && lsy < 3 && lsz < 3) {
                        int secIdx = (lsy * 3 + lsz) * 3 + lsx;
                        int secBit = 1 << secIdx;
                        int blockLight = 0;
                        BlockLightSectionStorage bSto = blockStorage;
                        if (bSto != null) {
                            DataLayerStorageMap<?> curBMap = LightLayerAccess.getVisibleSectionData(bSto);
                            DataLayer bdl;
                            if (curBMap == blockVisibleMap && (blockPopulatedMask & secBit) != 0) {
                                bdl = blockLayers[secIdx];
                            } else {
                                if (curBMap == null) {
                                    return fallbackPackedBrightness(getter, x, y, z, existingPos, scratch);
                                }
                                bdl = resolveBlockLayer(curBMap, sx, sy, sz, secIdx, secBit);
                            }
                            if (bdl != null) {
                                blockLight = bdl.get(x & 15, y & 15, z & 15);
                            }
                        }

                        int skyLight = 0;
                        SkyLightSectionStorage sSto = skyStorage;
                        if (sSto != null) {
                            DataLayerStorageMap<?> curSMap = LightLayerAccess.getVisibleSectionData(sSto);
                            int colIdx = lsz * 3 + lsx;
                            int colBit = 1 << colIdx;
                            int top;
                            if (curSMap == skyVisibleMap && (skyColPopulatedMask & colBit) != 0) {
                                top = skyColTop[colIdx];
                            } else {
                                if (!refreshSkyMapAndCol(curSMap, sx, sz, colIdx, colBit)) {
                                    return fallbackPackedBrightness(getter, x, y, z, existingPos, scratch);
                                }
                                top = skyColTop[colIdx];
                            }
                            if (top == skyCurrentLowestY || sy >= top) {
                                skyLight = 15;
                            } else {
                                DataLayer sdl = (skyPopulatedMask & secBit) != 0
                                    ? skyLayers[secIdx]
                                    : resolveSkyLayer(curSMap, sx, sy, sz, secIdx, secBit);
                                if (sdl == null) {
                                    return fallbackPackedBrightness(getter, x, y, z, existingPos, scratch);
                                }
                                skyLight = sdl.get(x & 15, y & 15, z & 15);
                            }
                        }

                        if (STATS_ENABLED) localLightLayerHits++;
                        return LightCoordsUtil.pack(blockLight, skyLight);
                    }
                }
            }
            return fallbackPackedBrightness(getter, x, y, z, existingPos, scratch);
        }

        long populateAoSample(
            BlockAndTintGetter getter,
            RegionBlockCache rbc,
            int idx,
            BlockPos.MutableBlockPos scratch,
            int sInt
        ) {
            if (STATS_ENABLED) localFusedAoMisses++;
            int dy = idx / 400;
            int rem = idx - dy * 400;
            int dz = rem / 20;
            int dx = rem - dz * 20;
            int x = baseX + dx;
            int y = baseY + dy;
            int z = baseZ + dz;
            BlockState bs = rbc.getAt(idx, x, y, z);
            if (bs == AirStates.AIR || bs == AirStates.CAVE_AIR) {
                int packed = fetchPackedBrightness(getter, x, y, z, null, scratch);
                float shade = (hasGeneralShadeWrites && shadeStamp[idx] == stamp) ? shadeVal[idx] : 1.0f;
                long entry = packAoEntry(sInt, packed, shade, true, false);
                aoPacked[idx] = entry;
                return entry;
            }
            int light;
            if (bs.emissiveRendering()) {
                light = LightCoordsUtil.FULL_BRIGHT;
            } else {
                int packed = fetchPackedBrightness(getter, x, y, z, null, scratch);
                int emission = bs.getLightEmission();
                if (emission > 0) {
                    int blockLight = LightCoordsUtil.block(packed);
                    if (blockLight < emission) {
                        packed = LightCoordsUtil.withBlock(packed, emission);
                    }
                }
                light = packed;
            }
            float shade = (hasGeneralShadeWrites && shadeStamp[idx] == stamp)
                ? shadeVal[idx]
                : bs.getShadeBrightness(getter, scratch.set(x, y, z));
            long entry = packAoEntry(sInt, light, shade, bs.isLightPermeable(), bs.isSolidRender());
            aoPacked[idx] = entry;
            return entry;
        }

        boolean populatePerm(RegionBlockCache rbc, int idx, int sInt) {
            int dy = idx / 400;
            int rem = idx - dy * 400;
            int dz = rem / 20;
            int dx = rem - dz * 20;
            BlockState bs = rbc.getAt(idx, baseX + dx, baseY + dy, baseZ + dz);
            if (bs == AirStates.AIR || bs == AirStates.CAVE_AIR) {
                aoPacked[idx] = (sInt | AO_FLAG_PERMEABLE) & 0xFFFFFFFFL;
                return true;
            }
            int flags = sInt;
            boolean perm = bs.isLightPermeable();
            if (perm) flags |= AO_FLAG_PERMEABLE;
            if (bs.isSolidRender()) flags |= AO_FLAG_SOLID;
            aoPacked[idx] = flags & 0xFFFFFFFFL;
            return perm;
        }

        boolean populateSolid(RegionBlockCache rbc, int idx, int sInt) {
            int dy = idx / 400;
            int rem = idx - dy * 400;
            int dz = rem / 20;
            int dx = rem - dz * 20;
            BlockState bs = rbc.getAt(idx, baseX + dx, baseY + dy, baseZ + dz);
            if (bs == AirStates.AIR || bs == AirStates.CAVE_AIR) {
                aoPacked[idx] = (sInt | AO_FLAG_PERMEABLE) & 0xFFFFFFFFL;
                return false;
            }
            int flags = sInt;
            if (bs.isLightPermeable()) flags |= AO_FLAG_PERMEABLE;
            boolean solid = bs.isSolidRender();
            if (solid) flags |= AO_FLAG_SOLID;
            aoPacked[idx] = flags & 0xFFFFFFFFL;
            return solid;
        }

        int getLightCoordsAt(
            BlockAndLightGetter getter,
            BlockState state,
            int idx,
            int x, int y, int z,
            BlockPos.MutableBlockPos scratch
        ) {
            if (state.emissiveRendering()) {
                return LightCoordsUtil.FULL_BRIGHT;
            }
            short s = stamp;
            int packed;
            if (colorStamp[idx] == s) {
                if (STATS_ENABLED) localLightHits++;
                packed = colorVal[idx];
            } else {
                packed = fetchPackedBrightness(getter, x, y, z, null, scratch);
                colorVal[idx] = packed;
                colorStamp[idx] = s;
                if (STATS_ENABLED) localLightMisses++;
            }
            int emission = state.getLightEmission();
            if (emission > 0) {
                int blockLight = LightCoordsUtil.block(packed);
                if (blockLight < emission) {
                    return LightCoordsUtil.withBlock(packed, emission);
                }
            }
            return packed;
        }

        float getShadeAt(
            BlockAndTintGetter getter,
            BlockState state,
            int idx,
            int x, int y, int z,
            BlockPos.MutableBlockPos scratch
        ) {
            short s = stamp;
            if (shadeStamp[idx] == s) {
                if (STATS_ENABLED) localLightHits++;
                return shadeVal[idx];
            }
            float v = state.getShadeBrightness(getter, scratch.set(x, y, z));
            shadeVal[idx] = v;
            shadeStamp[idx] = s;
            if (STATS_ENABLED) localLightMisses++;
            return v;
        }

        private void ensureAnchor(Object getter, int x, int y, int z) {
            if (getter != lastGetter) {
                reset();
                lastGetter = getter;
            }
            if (!anchored) {
                CompileContext ctx = TL_COMPILE.get();
                if (ctx.active) {
                    baseX = ctx.originX - 2;
                    baseY = ctx.originY - 2;
                    baseZ = ctx.originZ - 2;
                } else {
                    baseX = (x & ~15) - 2;
                    baseY = (y & ~15) - 2;
                    baseZ = (z & ~15) - 2;
                }
                anchored = true;
            }
        }

        int getPacked(BlockAndLightGetter getter, BlockPos pos) {
            int x = pos.getX();
            int y = pos.getY();
            int z = pos.getZ();
            ensureAnchor(getter, x, y, z);
            int dx = x - baseX;
            int dy = y - baseY;
            int dz = z - baseZ;
            short s = stamp;
            if ((dx | dy | dz) >= 0 && dx < DIM && dy < DIM && dz < DIM) {
                int idx = (dy * DIM + dz) * DIM + dx;
                if (colorStamp[idx] == s) {
                    if (STATS_ENABLED) localLightHits++;
                    return colorVal[idx];
                }
                int v = fetchPackedBrightness(getter, x, y, z, pos, null);
                colorVal[idx] = v;
                colorStamp[idx] = s;
                if (STATS_ENABLED) localLightMisses++;
                return v;
            }
            long key = pos.asLong();
            int slot = mixSlot(key);
            if (fbColorStamp[slot] == s && fbColorKey[slot] == key) {
                if (STATS_ENABLED) localLightHits++;
                return fbColorVal[slot];
            }
            int v = LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(getter, pos);
            fbColorKey[slot] = key;
            fbColorVal[slot] = v;
            fbColorStamp[slot] = s;
            if (STATS_ENABLED) localLightMisses++;
            return v;
        }

        float getShade(BlockState state, BlockAndTintGetter getter, BlockPos pos) {
            int x = pos.getX();
            int y = pos.getY();
            int z = pos.getZ();
            ensureAnchor(getter, x, y, z);
            int dx = x - baseX;
            int dy = y - baseY;
            int dz = z - baseZ;
            short s = stamp;
            if ((dx | dy | dz) >= 0 && dx < DIM && dy < DIM && dz < DIM) {
                int idx = (dy * DIM + dz) * DIM + dx;
                if (shadeStamp[idx] == s) {
                    if (STATS_ENABLED) localLightHits++;
                    return shadeVal[idx];
                }
                float v = state.getShadeBrightness(getter, pos);
                shadeVal[idx] = v;
                shadeStamp[idx] = s;
                hasGeneralShadeWrites = true;
                if (STATS_ENABLED) localLightMisses++;
                return v;
            }
            long key = pos.asLong();
            int slot = mixSlot(key);
            if (fbShadeStamp[slot] == s && fbShadeKey[slot] == key) {
                if (STATS_ENABLED) localLightHits++;
                return fbShadeVal[slot];
            }
            float v = state.getShadeBrightness(getter, pos);
            fbShadeKey[slot] = key;
            fbShadeVal[slot] = v;
            fbShadeStamp[slot] = s;
            if (STATS_ENABLED) localLightMisses++;
            return v;
        }

        private static int mixSlot(long key) {
            long h = key ^ (key >>> 30);
            h *= 0xBF58476D1CE4E5B9L;
            h ^= (h >>> 27);
            return (int) h & FB_MASK;
        }
    }

    static final class ModelEntry {
        final BlockStateModel model;
        final boolean forceOpaque;
        final boolean noUnculledQuads;
        final boolean isMarrowBlock;
        final boolean isSingleVariant;
        final BlockModelAccel.SingleVariantMeta singleVariantMeta;

        ModelEntry(
            BlockStateModel model, boolean forceOpaque, boolean noUnculledQuads,
            boolean isMarrowBlock, boolean isSingleVariant,
            BlockModelAccel.SingleVariantMeta singleVariantMeta
        ) {
            this.model = model;
            this.forceOpaque = forceOpaque;
            this.noUnculledQuads = noUnculledQuads;
            this.isMarrowBlock = isMarrowBlock;
            this.isSingleVariant = isSingleVariant;
            this.singleVariantMeta = singleVariantMeta;
        }
    }

    private static final class CompileOutputs implements FluidRenderer.Output {
        final SectionBufferBuilder[] builders = new SectionBufferBuilder[LAYER_COUNT];
        SectionBufferBuilderPack pack;

        final BlockQuadOutput blockOut = (ox, oy, oz, quad, qi) -> {
            ChunkSectionLayer layer = quad.materialInfo().layer();
            getOrBegin(layer).addQuad(ox, oy, oz, quad, qi);
        };

        final BlockQuadOutput solidOut = (ox, oy, oz, quad, qi) ->
            getOrBegin(ChunkSectionLayer.SOLID).addQuad(ox, oy, oz, quad, qi);

        void bind(SectionBufferBuilderPack p) {
            pack = p;
            Arrays.fill(builders, null);
        }

        void release() {
            pack = null;
            Arrays.fill(builders, null);
        }

        SectionBufferBuilder getOrBegin(ChunkSectionLayer layer) {
            int ord = layer.ordinal();
            SectionBufferBuilder b = builders[ord];
            if (b == null) {
                b = new SectionBufferBuilder(pack.buffer(layer), PrimitiveTopology.QUADS, layer);
                builders[ord] = b;
            }
            return b;
        }

        @Override
        public void put(
            ChunkSectionLayer layer,
            float ox, float oy, float oz,
            BakedQuad quad,
            int tintColor,
            int shade,
            int lightCoords
        ) {
            getOrBegin(layer).addFluidQuad(ox, oy, oz, quad, tintColor, shade, lightCoords);
        }
    }

    /**
     * Thread-local 20x20x20 region {@link BlockState} cache bound to a {@link RenderSectionRegion}
     * for one {@code SectionCompiler.compile} call. Center {@code [0..15]^3} blocks unpack into a
     * 4 KiB primitive {@code byte[4096]} palette-index array (zero G1GC write barriers per block,
     * zero generation-stamp checks on center reads); border positions in {@code [-2..17]} outside
     * {@code [0..15]} populate lazily on first miss.
     */
    static final class RegionBlockCache {
        private static final int DIM = 20;
        private static final int SIZE = DIM * DIM * DIM;
        static final int MODE_UNIFORM = 0;
        static final int MODE_PALETTE = 1;
        static final int MODE_FALLBACK = 2;

        static final int PAL_FLAG_AIR = 1;
        static final int PAL_FLAG_SOLID = 2;
        static final int PAL_FLAG_FLUID = 4;
        static final int PAL_FLAG_BE = 8;
        static final int PAL_FLAG_MODEL = 16;
        static final int PAL_FLAG_OCC_MODEL = 32;

        // 4 KiB L1-resident center palette IDs indexed by (y << 8) | (z << 4) | x.
        private static final VarHandle VH_LONG_LE =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
        private static final long SWAR_ONES = 0x0101_0101_0101_0101L;
        private static final long SWAR_LO7 = 0x7F7F_7F7F_7F7F_7F7FL;
        private static final long SWAR_HI1 = 0x8080_8080_8080_8080L;

        /**
         * Returns {@code true} when all 16 bytes in {@code centerIds[rowBase..rowBase+15]} share
         * one unsigned palette ID that carries {@link #PAL_FLAG_AIR}.
         */
        static boolean isUniformAirRow(byte[] centerIds, byte[] palFlags, int rowBase) {
            int pid = centerIds[rowBase] & 0xFF;
            if ((palFlags[pid] & PAL_FLAG_AIR) == 0) {
                return false;
            }
            long want = SWAR_ONES * pid;
            long lo = (long) VH_LONG_LE.get(centerIds, rowBase);
            long hi = (long) VH_LONG_LE.get(centerIds, rowBase + 8);
            return ((lo ^ want) | (hi ^ want)) == 0L;
        }

        final byte[] centerIds = new byte[4096];
        final BlockState[] palTable = new BlockState[256];
        final byte[] palFlags = new byte[256];
        final Fluid[] palFluid = new Fluid[256];
        final ModelEntry[] palModels = new ModelEntry[256];
        int palSize;
        int centerMode;
        BlockState uniform;
        PalettedContainer<BlockState> fallbackCenter;

        // Lazy border cache for coordinates in [-2..17] outside [0..15].
        final BlockState[] states = new BlockState[SIZE];
        final short[] stamps = new short[SIZE];
        @SuppressWarnings("unchecked")
        final PalettedContainer<BlockState>[] containers = (PalettedContainer<BlockState>[]) new PalettedContainer<?>[27];

        short stamp = 1;
        int originX, originY, originZ;
        int baseX, baseY, baseZ;
        int minSX, minSY, minSZ;

        @SuppressWarnings("unchecked")
        boolean beginAndUnpackCenter(
            int originX, int originY, int originZ,
            int minSX, int minSY, int minSZ,
            Object[] sections,
            PalettedContainer<BlockState> centerStates,
            BlockState uniformState,
            Object[] snap
        ) {
            int next = (stamp & 0xFFFF) + 1;
            if (next > 0xFFFF) {
                Arrays.fill(stamps, (short) 0);
                next = 1;
            }
            this.stamp = (short) next;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.baseX = originX - 2;
            this.baseY = originY - 2;
            this.baseZ = originZ - 2;
            this.minSX = minSX;
            this.minSY = minSY;
            this.minSZ = minSZ;
            this.palSize = 0;
            this.uniform = null;
            this.fallbackCenter = null;

            int nSec = Math.min(sections.length, 27);
            for (int i = 0; i < nSec; i++) {
                Object raw = sections[i];
                containers[i] = raw instanceof SectionCopyAccess sca
                    ? (PalettedContainer<BlockState>) sca.marrow$section()
                    : null;
            }

            if (uniformState != null) {
                if (uniformState.isAir()) {
                    return false;
                }
                this.centerMode = MODE_UNIFORM;
                this.uniform = uniformState;
                return true;
            }

            if (centerStates instanceof MarrowPalettedContainerAccess acc) {
                acc.marrow$snapshotData(snap);
                Object palObj = snap[0];
                Object stoObj = snap[1];
                snap[0] = null;
                snap[1] = null;
                if (stoObj instanceof SimpleBitStorage sbs
                    && (palObj instanceof LinearPalette || palObj instanceof HashMapPalette)) {
                    int rc = unpackSimplePalette((Palette<BlockState>) palObj, sbs);
                    if (rc == 0) {
                        return false;
                    }
                    if (rc > 0) {
                        return true;
                    }
                }
            }

            // Generic fallback (e.g. GlobalPalette > 256 unique states in one section).
            this.centerMode = MODE_FALLBACK;
            this.fallbackCenter = centerStates;
            return true;
        }

        /** Returns 1 if unpacked with non-air, 0 if all-air, -1 to fall back. */
        int unpackSimplePalette(Palette<BlockState> pal, SimpleBitStorage sbs) {
            int bits = sbs.getBits();
            int pSize = pal.getSize();
            if (bits < 1 || bits > 8 || pSize <= 0 || pSize > (1 << bits) || sbs.getSize() != 4096) {
                return -1;
            }
            int valuesPerLong = 64 / bits;
            int expectedWords = (4096 + valuesPerLong - 1) / valuesPerLong;
            long[] raw = sbs.getRaw();
            if (raw == null || raw.length != expectedWords) {
                return -1;
            }
            BlockState[] pt = this.palTable;
            byte[] pf = this.palFlags;
            Fluid[] pfl = this.palFluid;
            ModelEntry[] pm = this.palModels;
            boolean anyNonAir = false;
            for (int i = 0; i < pSize; i++) {
                BlockState bs = pal.valueFor(i);
                pt[i] = bs;
                pm[i] = null;
                int f = 0;
                if (bs.isAir()) {
                    f = PAL_FLAG_AIR;
                    pfl[i] = null;
                } else {
                    anyNonAir = true;
                    boolean solid = bs.isSolidRender();
                    boolean model = bs.getRenderShape() == RenderShape.MODEL;
                    if (solid) f |= PAL_FLAG_SOLID;
                    if (model) f |= PAL_FLAG_MODEL;
                    if (solid && model && bs.canOcclude()) f |= PAL_FLAG_OCC_MODEL;
                    if (bs.hasBlockEntity()) f |= PAL_FLAG_BE;
                    FluidState fs = bs.getFluidState();
                    if (!fs.isEmpty()) {
                        f |= PAL_FLAG_FLUID;
                        pfl[i] = fs.getType();
                    } else {
                        pfl[i] = null;
                    }
                }
                pf[i] = (byte) f;
            }
            if (!anyNonAir) {
                Arrays.fill(pt, 0, pSize, null);
                Arrays.fill(pfl, 0, pSize, null);
                return 0;
            }
            if (pSize < pf.length) {
                Arrays.fill(pf, pSize, pf.length, (byte) 0);
            }
            if (bits == 4) {
                unpackBits4(raw, this.centerIds);
            } else {
                unpackBitsGeneral(raw, bits, valuesPerLong, this.centerIds);
            }
            if (pSize < (1 << bits) && !allPaletteIdsBelow(this.centerIds, pSize)) {
                Arrays.fill(pt, 0, pSize, null);
                Arrays.fill(pfl, 0, pSize, null);
                return -1;
            }
            this.palSize = pSize;
            this.centerMode = MODE_PALETTE;
            return 1;
        }

        /**
         * Returns {@code true} iff every unsigned byte in {@code ids[0..4096)} is strictly less
         * than {@code pSize}, checking 8 byte lanes per iteration without cross-lane carries.
         */
        static boolean allPaletteIdsBelow(byte[] ids, int pSize) {
            if (pSize <= 0) {
                return false;
            }
            if (pSize >= 256) {
                return true;
            }
            long bad = 0L;
            if ((pSize & (pSize - 1)) == 0) {
                // Power-of-two palette size (1, 2, 4, 8, 16, 32, 64, 128): reject any bit >= pSize.
                long badMask = (0xFFL & ~(pSize - 1L)) * SWAR_ONES;
                for (int i = 0; i < 4096; i += 8) {
                    bad |= (long) VH_LONG_LE.get(ids, i);
                }
                return (bad & badMask) == 0L;
            }
            if (pSize < 128) {
                // k = 128 - pSize in [1, 127]; (b & 0x7F) + k in [1, 254] (no carry past bit 7).
                long bias = (128L - pSize) * SWAR_ONES;
                for (int i = 0; i < 4096; i += 8) {
                    long w = (long) VH_LONG_LE.get(ids, i);
                    bad |= w | ((w & SWAR_LO7) + bias);
                }
                return (bad & SWAR_HI1) == 0L;
            }
            // 129 <= pSize <= 255: invalid iff bit 7 is set and (b & 0x7F) >= pSize - 128.
            // k = 256 - pSize in [1, 127]; (b & 0x7F) + k in [1, 254] (no carry past bit 7).
            long bias = (256L - pSize) * SWAR_ONES;
            for (int i = 0; i < 4096; i += 8) {
                long w = (long) VH_LONG_LE.get(ids, i);
                bad |= w & ((w & SWAR_LO7) + bias);
            }
            return (bad & SWAR_HI1) == 0L;
        }

        static void unpackBits4(long[] raw, byte[] dst) {
            for (int w = 0, base = 0; w < 256; w++, base += 16) {
                long word = raw[w];
                dst[base]      = (byte) (word & 15L);
                dst[base + 1]  = (byte) ((word >>> 4) & 15L);
                dst[base + 2]  = (byte) ((word >>> 8) & 15L);
                dst[base + 3]  = (byte) ((word >>> 12) & 15L);
                dst[base + 4]  = (byte) ((word >>> 16) & 15L);
                dst[base + 5]  = (byte) ((word >>> 20) & 15L);
                dst[base + 6]  = (byte) ((word >>> 24) & 15L);
                dst[base + 7]  = (byte) ((word >>> 28) & 15L);
                dst[base + 8]  = (byte) ((word >>> 32) & 15L);
                dst[base + 9]  = (byte) ((word >>> 36) & 15L);
                dst[base + 10] = (byte) ((word >>> 40) & 15L);
                dst[base + 11] = (byte) ((word >>> 44) & 15L);
                dst[base + 12] = (byte) ((word >>> 48) & 15L);
                dst[base + 13] = (byte) ((word >>> 52) & 15L);
                dst[base + 14] = (byte) ((word >>> 56) & 15L);
                dst[base + 15] = (byte) ((word >>> 60) & 15L);
            }
        }

        static void unpackBitsGeneral(long[] raw, int bits, int valuesPerLong, byte[] dst) {
            int mask = (1 << bits) - 1;
            int wordIdx = 0;
            int rem = 0;
            long word = 0L;
            for (int i = 0; i < 4096; i++) {
                if (rem == 0) {
                    word = raw[wordIdx++];
                    rem = valuesPerLong;
                }
                dst[i] = (byte) ((int) word & mask);
                word >>>= bits;
                rem--;
            }
        }

        BlockState getCenterFallback(int x, int y, int z, int gridIdx) {
            if (centerMode == MODE_UNIFORM) {
                return uniform;
            }
            if (stamps[gridIdx] == stamp) {
                return states[gridIdx];
            }
            BlockState bs = fallbackCenter.get(x, y, z);
            states[gridIdx] = bs;
            stamps[gridIdx] = stamp;
            return bs;
        }

        void detach() {
            if (palSize > 0) {
                Arrays.fill(palTable, 0, palSize, null);
                Arrays.fill(palFluid, 0, palSize, null);
                Arrays.fill(palModels, 0, palSize, null);
                palSize = 0;
            }
            uniform = null;
            fallbackCenter = null;
            Arrays.fill(containers, null);
        }

        BlockState getOrFetch(int x, int y, int z) {
            int lx = x - originX;
            int ly = y - originY;
            int lz = z - originZ;
            if (((lx | ly | lz) & ~15) == 0) {
                int mode = centerMode;
                if (mode == MODE_PALETTE) {
                    return palTable[centerIds[(ly << 8) | (lz << 4) | lx] & 0xFF];
                }
                if (mode == MODE_UNIFORM) {
                    return uniform;
                }
            }
            int dx = lx + 2;
            int dy = ly + 2;
            int dz = lz + 2;
            if ((dx | dy | dz) >= 0 && dx < DIM && dy < DIM && dz < DIM) {
                int idx = (dy * DIM + dz) * DIM + dx;
                if (stamps[idx] == stamp) {
                    return states[idx];
                }
                return fetchAndStore(idx, x, y, z);
            }
            return null;
        }

        BlockState getAt(int idx, int x, int y, int z) {
            int lx = x - originX;
            int ly = y - originY;
            int lz = z - originZ;
            if (((lx | ly | lz) & ~15) == 0) {
                int mode = centerMode;
                if (mode == MODE_PALETTE) {
                    return palTable[centerIds[(ly << 8) | (lz << 4) | lx] & 0xFF];
                }
                if (mode == MODE_UNIFORM) {
                    return uniform;
                }
            }
            if (stamps[idx] == stamp) {
                return states[idx];
            }
            return fetchAndStore(idx, x, y, z);
        }

        private BlockState fetchAndStore(int idx, int x, int y, int z) {
            int sx = (x >> 4) - minSX;
            int sy = (y >> 4) - minSY;
            int sz = (z >> 4) - minSZ;
            if (sx < 0 || sx >= 3 || sy < 0 || sy >= 3 || sz < 0 || sz >= 3) {
                return Blocks.AIR.defaultBlockState();
            }
            int secIdx = sx + sy * 3 + sz * 9;
            PalettedContainer<BlockState> c = containers[secIdx];
            BlockState bs = c == null ? Blocks.AIR.defaultBlockState() : c.get(x & 15, y & 15, z & 15);
            states[idx] = bs;
            stamps[idx] = stamp;
            return bs;
        }
    }

    static final class GroupBuilder {
        static final int DEFAULT_INIT_CMDS = 256;
        /** Small initial command capacity for sorted contiguous translucent runs (grows 2x). */
        static final int CONTIGUOUS_INIT_CMDS = 4;

        GpuBuffer vb;
        GpuBuffer ib;
        IndexType it;
        int[] cmds;
        int cmdCount;
        int smallStreak;
        int shrinkGrace = DrawState.GROUP_SHRINK_GRACE;
        boolean shrunkRecently;

        GroupBuilder(int initCmds) {
            this.cmds = new int[initCmds * INDIRECT_CMD_INTS];
        }

        void reset(GpuBuffer vb, GpuBuffer ib, IndexType it) {
            this.vb = vb;
            this.ib = ib;
            this.it = it;
            this.cmdCount = 0;
        }

        void clearBufferRefs() {
            this.vb = null;
            this.ib = null;
            this.it = null;
        }

        void clearRefs() {
            this.vb = null;
            this.ib = null;
            this.it = null;
            this.cmdCount = 0;
        }

        void ensureSpace(int extraCmds) {
            int need = (cmdCount + extraCmds) * INDIRECT_CMD_INTS;
            if (need > cmds.length) {
                int cap = cmds.length;
                while (cap < need) {
                    cap <<= 1;
                }
                cmds = Arrays.copyOf(cmds, cap);
                if (shrunkRecently) {
                    shrinkGrace = Math.min(DrawState.GROUP_MAX_SHRINK_GRACE, shrinkGrace << 1);
                    shrunkRecently = false;
                }
            }
        }

        void addCmd(int indexCount, int instanceCount, int firstIndex, int baseVertex, int baseInstance) {
            int p = cmdCount * INDIRECT_CMD_INTS;
            if (p + INDIRECT_CMD_INTS > cmds.length) {
                cmds = Arrays.copyOf(cmds, cmds.length << 1);
                if (shrunkRecently) {
                    shrinkGrace = Math.min(DrawState.GROUP_MAX_SHRINK_GRACE, shrinkGrace << 1);
                    shrunkRecently = false;
                }
            }
            cmds[p] = indexCount;
            cmds[p + 1] = instanceCount;
            cmds[p + 2] = firstIndex;
            cmds[p + 3] = baseVertex;
            cmds[p + 4] = baseInstance;
            cmdCount++;
        }
    }

    private record RetiredRing(MappableRingBuffer ring, GpuFence fence) {}

    static final class FencedRing {
        private final Supplier<String> label;
        private final int usage;
        private final int minBytes;
        MappableRingBuffer ring;
        private boolean usedCurrent;

        FencedRing(String label, int usage, int minBytes) {
            this.label = () -> label;
            this.usage = usage;
            this.minBytes = minBytes;
        }

        GpuBuffer acquireForWrite(int neededBytes, List<RetiredRing> retired) {
            if (ring == null || neededBytes > ring.size()) {
                if (ring != null) {
                    GpuFence fence = usedCurrent
                        ? RenderSystem.getDevice().createCommandEncoder().createFence()
                        : null;
                    retired.add(new RetiredRing(ring, fence));
                }
                int cap = Math.max(minBytes, nextPow2(neededBytes));
                ring = new MappableRingBuffer(label, usage, cap);
                usedCurrent = true;
                return ring.currentBuffer();
            }
            if (usedCurrent) {
                ring.rotate();
            }
            usedCurrent = true;
            return ring.currentBuffer();
        }

        void close() {
            if (ring != null) {
                ring.close();
                ring = null;
            }
            usedCurrent = false;
        }

        private static int nextPow2(int v) {
            if (v <= 1) {
                return 1;
            }
            int h = Integer.highestOneBit(v - 1);
            return h >= (1 << 30) ? v : (h << 1);
        }
    }

    static final class DrawState {
        final FencedRing drawDataRing = new FencedRing(
            "Marrow Terrain DrawData",
            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_MAP_WRITE,
            131_072);
        /**
         * Separate lazily-allocated fenced ring for fade-only {@code ChunkSectionInfo} updates
         * (bound solely via {@code RenderPass.setVertexBuffer(0, ...)}). Rotating this ring leaves
         * {@link #drawDataRing}'s cached indirect commands and {@link #cachedDrawMap} intact until
         * the next full rebuild fences/rotates {@link #drawDataRing}.
         */
        final FencedRing fadeInfoRing = new FencedRing(
            "Marrow Terrain FadeInfo",
            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_MAP_WRITE,
            2048);
        final FencedRing terrainUboRing = new FencedRing(
            "Marrow Terrain UBO", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, 256);
        final List<RetiredRing> retired = new ArrayList<>(4);

        final Matrix4f scratchProj = new Matrix4f();
        final Matrix4f scratchMvp = new Matrix4f();
        final Matrix4f scratchCullMvp = new Matrix4f();
        final Matrix4f scratchInvMvp = new Matrix4f();
        final Matrix4f scratchRelMvp = new Matrix4f();
        final float[] frustumPlanes = new float[24];
        final TerrainSwOccluder swOcc = new TerrainSwOccluder();
        int[] emptyOccXyz = new int[64 * 3];
        int emptyOccCount;
        long[] extendedBelowKeys = new long[64];
        int extendedBelowCount;

        // Current-frame scratch parameters and per-rebuild accumulators (zero allocation).
        SectionRenderDispatcher curDispatcher;
        Matrix4fc curUboMat;
        boolean curSortTranslucent;
        int curTexW, curTexH;
        double curCamX, curCamY, curCamZ;
        long curNowMs, curFadeDurationMs;
        boolean curUseFrustum, curUseSwOcc, curZZeroToOne, curUseFogCull, curCloudsActive;
        float curBucketEps, curFogRdEnd, curFogEnvEnd, curFogRdEndSq, curFogEnvEndSq, curFogInnerBox;
        float curCloudHeight, curCloudCullDist;
        double curValidMinX, curValidMaxX, curValidMinY, curValidMaxY, curValidMinZ, curValidMaxZ;
        double curMinCullSlack;
        long curVisEpoch, curMeshEpoch, curDirtyEpoch, curOccInvEpoch, curOccNs;
        boolean curReuseOcc, curSwOccSkipped, curOccStale, curForceFreshOcc, curTranslating, curUsedChunkBelow;
        boolean curAnyFading, curAnyUncompiled, curHasKeepMask, curUsedBelowExtend, curHadFadingOccluder;
        boolean curEyeAtOrigin, curPadFrustum, curNearFarCulled;
        int curOpaqueDescents;
        long curPrevOpaqueKey;
        int curCandCount, curTransCount, curMaxIndices, curTotalGroups;
        int curVisited, curNonEmpty, curFrustumCulled, curFogCulled, curOccCulled, curOccBoxes;
        int curHookCulled, curSectionsDrawn;
        long curQuadsTotal, curQuadsDrawn, curQuadsCulled, curOccQuads, curQuadsUnassigned, curQuadsUnbucketed;

        // Candidate section scratch arrays (reused across rebuilds).
        MeshMeta[] candMeta = new MeshMeta[1024];
        SectionRenderDispatcher.RenderSection[] candSec = new SectionRenderDispatcher.RenderSection[1024];
        // Emitted ChunkSectionInfo entries currently fading (vis < 1.0f), for fade-only updates.
        SectionRenderDispatcher.RenderSection[] fadeSecs = new SectionRenderDispatcher.RenderSection[64];
        int[] fadeInfoIdx = new int[64];
        int fadeCount;
        int cachedInfoBytes;
        int cachedTotalCmds;
        int[] candOx = new int[1024];
        int[] candOy = new int[1024];
        int[] candOz = new int[1024];
        float[] candVis = new float[1024];
        long[] opaqueSortKeys = new long[1024];
        int opaqueCount;
        int[] transIndices = new int[1024];

        // Optional native batch-cull scratch arrays.
        int[] hookOrigins = new int[0];
        byte[] hookKeep = new byte[0];

        // Flat ChunkSectionInfo scratch (6 ints = 24 B per entry).
        int[] infoInts = new int[1024 * 6];
        int infoCount;

        // Per-layer draw groups (typically 1-2 per layer).
        final GroupBuilder[][] groups = {
            new GroupBuilder[4], new GroupBuilder[4], new GroupBuilder[4]
        };
        static final int GROUP_BASE_CAP = 4;
        static final int GROUP_SHRINK_GRACE = 8;
        /** Upper bound on exponential shrink-grace backoff after repeated shrink-then-regrow cycles. */
        static final int GROUP_MAX_SHRINK_GRACE = 64;
        final int[] groupCounts = new int[LAYER_COUNT];
        final int[] groupShrinkGrace = new int[LAYER_COUNT];
        final int[] groupShrinkLimit = { GROUP_SHRINK_GRACE, GROUP_SHRINK_GRACE, GROUP_SHRINK_GRACE };
        final boolean[] groupShrunkRecently = new boolean[LAYER_COUNT];
        GroupBuilder lastSolidGroup;
        GroupBuilder lastCutoutGroup;
        GroupBuilder lastTransGroup;
        // Stamped O(1) identity map for opaque (ib == null) vertex-buffer groups (SOLID/CUTOUT).
        static final int OPAQUE_GRP_INIT_CAP = 32;
        final GpuBuffer[][] opaqueGrpKeys = {
            new GpuBuffer[OPAQUE_GRP_INIT_CAP], new GpuBuffer[OPAQUE_GRP_INIT_CAP]
        };
        final GroupBuilder[][] opaqueGrpVals = {
            new GroupBuilder[OPAQUE_GRP_INIT_CAP], new GroupBuilder[OPAQUE_GRP_INIT_CAP]
        };
        final int[][] opaqueGrpStamps = {
            new int[OPAQUE_GRP_INIT_CAP], new int[OPAQUE_GRP_INIT_CAP]
        };
        final int[] opaqueGrpCount = new int[2];
        int opaqueGrpStamp = 1;

        // O(1) stamp-based animated sprite dedup (zero hashing per section on rebuild).
        final Reference2IntOpenHashMap<SpriteContents> animIdMap = new Reference2IntOpenHashMap<>(32);
        int[] animSeenStamp = new int[64];
        int animStamp;
        int animIdGen = 1;
        SpriteContents[] animList = new SpriteContents[32];
        int[] animListIds = new int[32];
        int animCount;
        boolean curAnyAnimated;
        int[] prevAnimIds = new int[32];
        int prevAnimCount;

        // O(1) cache fields.
        boolean cacheValid;
        SectionRenderDispatcher cachedDispatcher;
        long cachedVisEpoch;
        long cachedMeshEpoch;
        long cachedDirtyEpoch;
        boolean cachedUsedBelowExtend;
        boolean cachedHadFadingOccluder;
        boolean cachedSwOccSkipped;
        boolean cachedOccStale;
        boolean forceFreshOcc;

        // Cached sw_occ zbuf metadata (reused across additive chunk uploads & padded rotations).
        boolean occValid;
        SectionRenderDispatcher occDispatcher;
        SectionCullHook occCullHook;
        long occInvEpoch, occMeshEpoch, occDirtyEpoch, occFadeDurationMs;
        double occCamX, occCamY, occCamZ;
        boolean occUseFogCull, occCloudsActive, occPadded, occEyeAtOrigin, occNearFarCulled;
        boolean occUsedBelowExtend, occUsedChunkBelow, occHadFadingOccluder;
        float occFogRdEnd, occFogEnvEnd;
        int occBoxes, occStaleUploads;
        final Matrix4f occMvp = new Matrix4f();

        // Frame-budget EWMA and camera-motion tracking for sw_occ_gate.
        long lastPrepareNs, emaFrameNs, emaSwOccNs, emaBaseRebuildNs;
        boolean hasPrevCam, lastMotionTranslated;
        double prevCamX, prevCamY, prevCamZ;
        final Matrix4f prevMvp = new Matrix4f();
        int staticCamFrames, rotOccSkipStreak;
        boolean cachedSortTranslucent;
        long cachedFadeDurationMs;
        long cachedFadeNowMs;
        boolean cachedAnyFading;
        boolean cachedUseFrustum;
        boolean cachedUseSwOcc;
        boolean cachedZZeroToOne;
        boolean cachedUseFogCull;
        float cachedFogRdEnd;
        float cachedFogEnvEnd;
        boolean cachedCloudsActive;
        float cachedCloudHeight;
        float cachedCloudCullDist;
        float cachedBucketEps;
        SectionCullHook cachedCullHook;
        final Matrix4f cachedMvp = new Matrix4f();
        final Matrix4f cachedLastSeenMvp = new Matrix4f();
        final Matrix4f cachedPadMvp = new Matrix4f();
        boolean cachedFrustumPadded;
        boolean cachedEyeAtOrigin;
        boolean cachedNearFarCulled;
        int cachedOccCulled;
        int staticPaddedFrames;
        Object[] cachedVisSecs = new Object[1024];
        int cachedVisSize;
        long cachedVisSnapEpoch = -1L;
        Object cachedVisSnapRef;
        final long[] macroColTable = new long[MACRO_COL_SLOTS];
        int macroColStamp;
        boolean curMacroFrustum;
        float curMacroSecMinY;
        float curMacroSecMaxY;
        float curMacroRelMinY;
        float curMacroRelMaxY;
        final Matrix4f cachedModelView = new Matrix4f();
        int cachedTexW = -1;
        int cachedTexH = -1;
        double cachedCamX, cachedCamY, cachedCamZ;
        double validMinX, validMaxX, validMinY, validMaxY, validMinZ, validMaxZ;
        double cachedCullSlackSq;
        int cachedMaxIndices;
        GpuBufferSlice cachedUboSlice;
        GpuBufferSlice cachedSectionInfoSlice;
        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> cachedDrawMap;
        ChunkSectionsToRender.DrawIndirect cachedResult;

        boolean isCameraValid(double x, double y, double z) {
            if (x == cachedCamX && y == cachedCamY && z == cachedCamZ) {
                return true;
            }
            if (x < validMinX || x > validMaxX
                || y < validMinY || y > validMaxY
                || z < validMinZ || z > validMaxZ) {
                return false;
            }
            if (Double.isInfinite(cachedCullSlackSq)) {
                return true;
            }
            if (cachedCullSlackSq <= 0.0) {
                return false;
            }
            double dx = x - cachedCamX;
            double dy = y - cachedCamY;
            double dz = z - cachedCamZ;
            return (dx * dx + dy * dy + dz * dz) < cachedCullSlackSq;
        }

        void beginRebuild() {
            resetGroups();
            clearFading();
            infoCount = 0;
            emptyOccCount = 0;
            curOccNs = 0L;
            curReuseOcc = false;
            curSwOccSkipped = false;
            curOccStale = false;
            curForceFreshOcc = forceFreshOcc;
            forceFreshOcc = false;
            animCount = 0;
            curAnyAnimated = false;
            curOpaqueDescents = 0;
            curNearFarCulled = false;
            curValidMinX = Double.NEGATIVE_INFINITY;
            curValidMinY = Double.NEGATIVE_INFINITY;
            curValidMinZ = Double.NEGATIVE_INFINITY;
            curValidMaxX = Double.POSITIVE_INFINITY;
            curValidMaxY = Double.POSITIVE_INFINITY;
            curValidMaxZ = Double.POSITIVE_INFINITY;
            curMinCullSlack = Double.POSITIVE_INFINITY;
            curVisEpoch = visibleSectionsEpoch;
            curMeshEpoch = meshUploadEpoch;
            curDirtyEpoch = dirtyMutationEpoch;
            curOccInvEpoch = occInvalidateEpoch;
            curAnyFading = false;
            curAnyUncompiled = false;
            curHasKeepMask = false;
            curUsedBelowExtend = false;
            curUsedChunkBelow = false;
            curHadFadingOccluder = false;
            curCandCount = 0;
            curTransCount = 0;
            curMaxIndices = 0;
            curTotalGroups = 0;
            curVisited = 0;
            curNonEmpty = 0;
            curFrustumCulled = 0;
            curFogCulled = 0;
            curOccCulled = 0;
            curOccBoxes = 0;
            curHookCulled = 0;
            curSectionsDrawn = 0;
            curQuadsTotal = 0L;
            curQuadsDrawn = 0L;
            curQuadsCulled = 0L;
            curOccQuads = 0L;
            curQuadsUnassigned = 0L;
            curQuadsUnbucketed = 0L;
            curFogRdEndSq = Float.isInfinite(curFogRdEnd) ? Float.POSITIVE_INFINITY : curFogRdEnd * curFogRdEnd;
            curFogEnvEndSq = Float.isInfinite(curFogEnvEnd) ? Float.POSITIVE_INFINITY : curFogEnvEnd * curFogEnvEnd;
            float rdLim = Float.isInfinite(curFogRdEnd) ? Float.POSITIVE_INFINITY : curFogRdEnd * 0.7071067f;
            float envLim = Float.isInfinite(curFogEnvEnd) ? Float.POSITIVE_INFINITY : curFogEnvEnd * 0.5773502f;
            curFogInnerBox = Math.min(rdLim, envLim);
        }

        void pushExtendedBelow(long sectionKey) {
            int n = extendedBelowCount;
            if (n == extendedBelowKeys.length) {
                extendedBelowKeys = Arrays.copyOf(extendedBelowKeys, n << 1);
            }
            extendedBelowKeys[n] = sectionKey;
            extendedBelowCount = n + 1;
            curUsedBelowExtend = true;
        }

        void pushEmptyOccluder(int ox, int oy, int oz) {
            int p = emptyOccCount * 3;
            if (p + 3 > emptyOccXyz.length) {
                emptyOccXyz = Arrays.copyOf(emptyOccXyz, emptyOccXyz.length << 1);
            }
            emptyOccXyz[p] = ox;
            emptyOccXyz[p + 1] = oy;
            emptyOccXyz[p + 2] = oz;
            emptyOccCount++;
        }

        void beginMacroColPass(int levelMinY, int levelMaxY) {
            int s = macroColStamp + 1;
            if (s > MACRO_COL_MAX_STAMP) {
                Arrays.fill(macroColTable, 0L);
                s = 1;
            }
            macroColStamp = s;
            curMacroSecMinY = levelMinY - MACRO_COL_SEC_PAD;
            curMacroSecMaxY = levelMaxY + MACRO_COL_SEC_PAD;
            curMacroRelMinY = (float) (levelMinY - curCamY) - MACRO_COL_BOX_PAD;
            curMacroRelMaxY = (float) (levelMaxY - curCamY) + MACRO_COL_BOX_PAD;
            curMacroFrustum = true;
        }

        boolean snapshotVisibleSectionsIfChanged(Object listRef, Object[] elems, int n, long visEpoch) {
            if (cachedVisSnapEpoch == visEpoch && cachedVisSnapRef == listRef && cachedVisSize == n) {
                return false;
            }
            snapshotVisibleSections(elems, n);
            cachedVisSnapEpoch = visEpoch;
            cachedVisSnapRef = listRef;
            return true;
        }

        void snapshotVisibleSections(Object[] elems, int n) {
            if (n > cachedVisSecs.length) {
                cachedVisSecs = new Object[Math.max(n, cachedVisSecs.length << 1)];
            } else if (cachedVisSize > n) {
                Arrays.fill(cachedVisSecs, n, cachedVisSize, null);
            }
            if (n > 0) {
                System.arraycopy(elems, 0, cachedVisSecs, 0, n);
            }
            cachedVisSize = n;
            if (elems == null) {
                cachedVisSnapEpoch = -1L;
                cachedVisSnapRef = null;
            }
        }

        void ensureCandidateCapacity(int n) {
            opaqueCount = 0;
            if (n <= candMeta.length) {
                return;
            }
            int cap = Math.max(n, candMeta.length << 1);
            candMeta = new MeshMeta[cap];
            candSec = new SectionRenderDispatcher.RenderSection[cap];
            candOx = new int[cap];
            candOy = new int[cap];
            candOz = new int[cap];
            candVis = new float[cap];
            opaqueSortKeys = new long[cap];
            transIndices = new int[cap];
        }

        void ensureHookCapacity(int n) {
            if (n > hookKeep.length) {
                int cap = Math.max(n, Math.max(256, hookKeep.length << 1));
                hookKeep = new byte[cap];
                hookOrigins = new int[cap * 3];
            }
        }

        int nextAnimStamp() {
            int s = ++animStamp;
            if (s == 0) {
                Arrays.fill(animSeenStamp, 0);
                s = ++animStamp;
            }
            return s;
        }

        int[] assignAnimIds(MeshMeta meta, SpriteContents[] anim) {
            int n = anim.length;
            int[] ids = meta.animSpriteIds;
            if (ids == null || ids.length != n) {
                ids = new int[n];
            }
            animIdMap.defaultReturnValue(-1);
            long mask = 0L;
            boolean overflow = false;
            for (int i = 0; i < n; i++) {
                SpriteContents sc = anim[i];
                int id = animIdMap.getInt(sc);
                if (id < 0) {
                    id = animIdMap.size();
                    animIdMap.put(sc, id);
                    if (id >= animSeenStamp.length) {
                        animSeenStamp = Arrays.copyOf(animSeenStamp, animSeenStamp.length << 1);
                    }
                }
                ids[i] = id;
                if (id < 64) {
                    mask |= (1L << id);
                } else {
                    overflow = true;
                }
            }
            meta.animSpriteIds = ids;
            meta.animSpriteMask = overflow ? -1L : mask;
            meta.animIdGen = animIdGen;
            return ids;
        }

        void pushAnimSprite(SpriteContents sc, int id) {
            int n = animCount;
            if (n == animList.length) {
                int cap = n << 1;
                animList = Arrays.copyOf(animList, cap);
                animListIds = Arrays.copyOf(animListIds, cap);
            }
            animList[n] = sc;
            animListIds[n] = id;
            animCount = n + 1;
        }

        boolean prevAnimIdsAllStamped() {
            int s = animStamp;
            int[] seen = animSeenStamp;
            int[] prev = prevAnimIds;
            for (int i = 0, n = prevAnimCount; i < n; i++) {
                if (seen[prev[i]] != s) {
                    return false;
                }
            }
            return true;
        }

        void resetAnimIds() {
            animIdMap.clear();
            Arrays.fill(animSeenStamp, 0);
            Arrays.fill(animList, null);
            animStamp = 0;
            animCount = 0;
            prevAnimCount = 0;
            if (++animIdGen == 0) {
                animIdGen = 1;
            }
        }

        void clearOpaqueGroupEntries() {
            lastSolidGroup = null;
            lastCutoutGroup = null;
            lastTransGroup = null;
            for (int ord = 0; ord < 2; ord++) {
                if (opaqueGrpCount[ord] > 0) {
                    Arrays.fill(opaqueGrpKeys[ord], null);
                    Arrays.fill(opaqueGrpVals[ord], null);
                    opaqueGrpCount[ord] = 0;
                }
            }
            if (++opaqueGrpStamp == 0) {
                Arrays.fill(opaqueGrpStamps[0], 0);
                Arrays.fill(opaqueGrpStamps[1], 0);
                opaqueGrpStamp = 1;
            }
        }

        void resetGroups() {
            clearOpaqueGroupEntries();
            int defaultInts = GroupBuilder.DEFAULT_INIT_CMDS * INDIRECT_CMD_INTS;
            for (int ord = 0; ord < LAYER_COUNT; ord++) {
                int gc = groupCounts[ord];
                GroupBuilder[] gs = groups[ord];
                for (int i = 0; i < gc; i++) {
                    GroupBuilder g = gs[i];
                    int capInts = g.cmds.length;
                    if (capInts > defaultInts) {
                        if (g.cmdCount * INDIRECT_CMD_INTS <= (capInts >>> 2)) {
                            if (++g.smallStreak >= g.shrinkGrace) {
                                int keepInts = defaultInts;
                                int needInts = g.cmdCount * INDIRECT_CMD_INTS * 2;
                                while (keepInts < needInts) {
                                    keepInts <<= 1;
                                }
                                g.cmds = new int[keepInts];
                                g.smallStreak = 0;
                                g.shrunkRecently = true;
                            }
                        } else {
                            g.smallStreak = 0;
                        }
                    } else if (g.shrunkRecently && ++g.smallStreak >= GROUP_MAX_SHRINK_GRACE) {
                        g.shrinkGrace = GROUP_SHRINK_GRACE;
                        g.shrunkRecently = false;
                        g.smallStreak = 0;
                    }
                    g.clearRefs();
                }
                if (gs.length > GROUP_BASE_CAP) {
                    if (gc <= (gs.length >>> 2)) {
                        if (++groupShrinkGrace[ord] >= groupShrinkLimit[ord]) {
                            int keep = GROUP_BASE_CAP;
                            int need = gc << 1;
                            while (keep < need) {
                                keep <<= 1;
                            }
                            groups[ord] = Arrays.copyOf(gs, keep);
                            if (ord < 2 && opaqueGrpKeys[ord].length > OPAQUE_GRP_INIT_CAP) {
                                int tblKeep = OPAQUE_GRP_INIT_CAP;
                                int tblNeed = keep << 1;
                                while (tblKeep < tblNeed) {
                                    tblKeep <<= 1;
                                }
                                if (tblKeep < opaqueGrpKeys[ord].length) {
                                    opaqueGrpKeys[ord] = new GpuBuffer[tblKeep];
                                    opaqueGrpVals[ord] = new GroupBuilder[tblKeep];
                                    opaqueGrpStamps[ord] = new int[tblKeep];
                                }
                            }
                            groupShrinkGrace[ord] = 0;
                            groupShrunkRecently[ord] = true;
                        }
                    } else {
                        groupShrinkGrace[ord] = 0;
                    }
                } else if (groupShrunkRecently[ord]) {
                    if (++groupShrinkGrace[ord] >= GROUP_MAX_SHRINK_GRACE) {
                        groupShrinkLimit[ord] = GROUP_SHRINK_GRACE;
                        groupShrunkRecently[ord] = false;
                        groupShrinkGrace[ord] = 0;
                    }
                } else {
                    groupShrinkGrace[ord] = 0;
                }
                groupCounts[ord] = 0;
            }
        }

        static int opaqueGroupHash(GpuBuffer vb) {
            int h = System.identityHashCode(vb) * 0x9E3779B9;
            return h ^ (h >>> 16);
        }

        /** O(1) fast path for bucketed SOLID/CUTOUT layers (no custom index buffer). */
        GroupBuilder findOrAddOpaqueGroup(int ord, GpuBuffer vb) {
            return findOrAddOpaqueGroup(ord, vb, opaqueGroupHash(vb));
        }

        /** O(1) fast path reusing the precomputed {@link LayerMeta#vbHash}. */
        GroupBuilder findOrAddOpaqueGroup(int ord, GpuBuffer vb, int hash) {
            GroupBuilder last = ord == LAYER_SOLID ? lastSolidGroup : lastCutoutGroup;
            if (last != null && last.vb == vb && last.ib == null) {
                return last;
            }
            int stamp = opaqueGrpStamp;
            GpuBuffer[] keys = opaqueGrpKeys[ord];
            int[] stamps = opaqueGrpStamps[ord];
            int mask = keys.length - 1;
            int slot = hash & mask;
            while (stamps[slot] == stamp) {
                if (keys[slot] == vb) {
                    GroupBuilder found = opaqueGrpVals[ord][slot];
                    cacheLastGroup(ord, found);
                    return found;
                }
                slot = (slot + 1) & mask;
            }
            GroupBuilder g = allocGroup(ord, vb, null, null, false);
            if (((opaqueGrpCount[ord] + 1) << 1) > keys.length) {
                growOpaqueGroupTable(ord);
                keys = opaqueGrpKeys[ord];
                stamps = opaqueGrpStamps[ord];
                mask = keys.length - 1;
                slot = hash & mask;
                while (stamps[slot] == stamp) {
                    slot = (slot + 1) & mask;
                }
            }
            keys[slot] = vb;
            opaqueGrpVals[ord][slot] = g;
            stamps[slot] = stamp;
            opaqueGrpCount[ord]++;
            cacheLastGroup(ord, g);
            return g;
        }

        private void growOpaqueGroupTable(int ord) {
            int stamp = opaqueGrpStamp;
            GpuBuffer[] oldKeys = opaqueGrpKeys[ord];
            GroupBuilder[] oldVals = opaqueGrpVals[ord];
            int[] oldStamps = opaqueGrpStamps[ord];
            int newCap = oldKeys.length << 1;
            int mask = newCap - 1;
            GpuBuffer[] newKeys = new GpuBuffer[newCap];
            GroupBuilder[] newVals = new GroupBuilder[newCap];
            int[] newStamps = new int[newCap];
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldStamps[i] == stamp) {
                    GpuBuffer k = oldKeys[i];
                    int slot = opaqueGroupHash(k) & mask;
                    while (newStamps[slot] == stamp) {
                        slot = (slot + 1) & mask;
                    }
                    newKeys[slot] = k;
                    newVals[slot] = oldVals[i];
                    newStamps[slot] = stamp;
                }
            }
            opaqueGrpKeys[ord] = newKeys;
            opaqueGrpVals[ord] = newVals;
            opaqueGrpStamps[ord] = newStamps;
        }

        private void clearOpaqueGroupRefs() {
            lastSolidGroup = null;
            lastCutoutGroup = null;
            lastTransGroup = null;
            for (int ord = 0; ord < 2; ord++) {
                if (opaqueGrpKeys[ord].length > OPAQUE_GRP_INIT_CAP) {
                    opaqueGrpKeys[ord] = new GpuBuffer[OPAQUE_GRP_INIT_CAP];
                    opaqueGrpVals[ord] = new GroupBuilder[OPAQUE_GRP_INIT_CAP];
                    opaqueGrpStamps[ord] = new int[OPAQUE_GRP_INIT_CAP];
                } else {
                    Arrays.fill(opaqueGrpKeys[ord], null);
                    Arrays.fill(opaqueGrpVals[ord], null);
                    Arrays.fill(opaqueGrpStamps[ord], 0);
                }
                opaqueGrpCount[ord] = 0;
            }
        }

        private GroupBuilder allocGroup(
            int ord, GpuBuffer vb, GpuBuffer ib, IndexType it, boolean contiguousOnly
        ) {
            GroupBuilder[] gs = groups[ord];
            int gc = groupCounts[ord];
            if (gc == gs.length) {
                gs = Arrays.copyOf(gs, gc << 1);
                groups[ord] = gs;
                if (groupShrunkRecently[ord]) {
                    groupShrinkLimit[ord] = Math.min(GROUP_MAX_SHRINK_GRACE, groupShrinkLimit[ord] << 1);
                    groupShrunkRecently[ord] = false;
                }
            }
            GroupBuilder g = gs[gc];
            if (g == null) {
                g = new GroupBuilder(contiguousOnly
                    ? GroupBuilder.CONTIGUOUS_INIT_CMDS
                    : GroupBuilder.DEFAULT_INIT_CMDS);
                gs[gc] = g;
            }
            g.reset(vb, ib, it);
            groupCounts[ord] = gc + 1;
            return g;
        }

        GroupBuilder findOrAddGroup(
            int ord, GpuBuffer vb, GpuBuffer ib, IndexType it, boolean contiguousOnly
        ) {
            if (!contiguousOnly && ib == null && it == null && ord < LAYER_TRANSLUCENT) {
                return findOrAddOpaqueGroup(ord, vb);
            }
            GroupBuilder last = ord == LAYER_SOLID ? lastSolidGroup
                : (ord == LAYER_CUTOUT ? lastCutoutGroup : lastTransGroup);
            if (last != null && last.vb == vb && last.ib == ib && last.it == it) {
                return last;
            }
            GroupBuilder[] gs = groups[ord];
            int gc = groupCounts[ord];
            if (!contiguousOnly) {
                for (int i = 0; i < gc; i++) {
                    GroupBuilder g = gs[i];
                    if (g.vb == vb && g.ib == ib && g.it == it) {
                        cacheLastGroup(ord, g);
                        return g;
                    }
                }
            }
            GroupBuilder g = allocGroup(ord, vb, ib, it, contiguousOnly);
            cacheLastGroup(ord, g);
            return g;
        }

        private void cacheLastGroup(int ord, GroupBuilder g) {
            if (ord == LAYER_SOLID) lastSolidGroup = g;
            else if (ord == LAYER_CUTOUT) lastCutoutGroup = g;
            else lastTransGroup = g;
        }

        int pushSectionInfo(int x, int y, int z, float vis, int vOff, int bOff) {
            int idx = infoCount++;
            int p = idx * 6;
            if (p + 6 > infoInts.length) {
                infoInts = Arrays.copyOf(infoInts, infoInts.length << 1);
            }
            infoInts[p] = x;
            infoInts[p + 1] = y;
            infoInts[p + 2] = z;
            infoInts[p + 3] = Float.floatToRawIntBits(vis);
            infoInts[p + 4] = vOff;
            infoInts[p + 5] = bOff;
            return idx;
        }

        /** Uploads only {@code infoInts[0 .. infoCount * 6)} into {@link #fadeInfoRing}. */
        GpuBuffer uploadFadeInfo(int infoBytes) {
            if (infoBytes <= 0) {
                return null;
            }
            GpuBuffer buf = fadeInfoRing.acquireForWrite(infoBytes, retired);
            try (GpuBufferSlice.MappedView mv = buf.map(0L, infoBytes, false, true)) {
                writeSectionInfo(mv.data(), infoBytes);
            }
            return buf;
        }

        void writeSectionInfo(ByteBuffer data, int infoBytes) {
            if (infoBytes <= 0) {
                return;
            }
            if (data.isDirect()) {
                copyDrawDataDirect(data, infoBytes, 0, 0);
            } else {
                data.order(ByteOrder.LITTLE_ENDIAN);
                int infoIntsLen = infoCount * 6;
                for (int i = 0; i < infoIntsLen; i++) {
                    data.putInt(i << 2, infoInts[i]);
                }
            }
        }

        GpuBuffer uploadDrawData(int infoBytes, int indirectBaseOffset, int totalCmds) {
            int cmdBytes = totalCmds * INDIRECT_CMD_BYTES;
            int totalBytes = cmdBytes > 0 ? (indirectBaseOffset + cmdBytes) : infoBytes;
            if (totalBytes <= 0) {
                return null;
            }
            GpuBuffer buf = drawDataRing.acquireForWrite(totalBytes, retired);
            try (GpuBufferSlice.MappedView mv = buf.map(0L, totalBytes, false, true)) {
                ByteBuffer data = mv.data();
                if (data.isDirect()) {
                    copyDrawDataDirect(data, infoBytes, indirectBaseOffset, cmdBytes);
                } else {
                    copyDrawDataHeap(data, indirectBaseOffset);
                }
            }
            return buf;
        }

        private void copyDrawDataDirect(ByteBuffer data, int infoBytes, int indirectBaseOffset, int cmdBytes) {
            MemorySegment dst = MemorySegment.ofBuffer(data);
            if (infoBytes > 0) {
                MemorySegment.copy(infoInts, 0, dst, ValueLayout.JAVA_INT_UNALIGNED, 0L, infoCount * 6);
            }
            if (cmdBytes <= 0) {
                return;
            }
            long off = indirectBaseOffset;
            for (int ord = 0; ord < LAYER_COUNT; ord++) {
                int gc = groupCounts[ord];
                GroupBuilder[] gs = groups[ord];
                for (int g = 0; g < gc; g++) {
                    GroupBuilder gb = gs[g];
                    int ints = gb.cmdCount * INDIRECT_CMD_INTS;
                    if (ints > 0) {
                        MemorySegment.copy(gb.cmds, 0, dst, ValueLayout.JAVA_INT_UNALIGNED, off, ints);
                        off += (long) ints << 2;
                    }
                }
            }
        }

        private void copyDrawDataHeap(ByteBuffer data, int indirectBaseOffset) {
            data.order(ByteOrder.LITTLE_ENDIAN);
            int infoIntsLen = infoCount * 6;
            for (int i = 0; i < infoIntsLen; i++) {
                data.putInt(i << 2, infoInts[i]);
            }
            int pos = indirectBaseOffset;
            for (int ord = 0; ord < LAYER_COUNT; ord++) {
                int gc = groupCounts[ord];
                GroupBuilder[] gs = groups[ord];
                for (int g = 0; g < gc; g++) {
                    GroupBuilder gb = gs[g];
                    int ints = gb.cmdCount * INDIRECT_CMD_INTS;
                    int[] src = gb.cmds;
                    for (int i = 0; i < ints; i++) {
                        data.putInt(pos, src[i]);
                        pos += 4;
                    }
                }
            }
        }

        GpuBufferSlice writeTerrainUbo(Matrix4fc mvMat, int texW, int texH) {
            int align = Math.max(1, RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment());
            int blockSize = Mth.roundToward(DynamicGpuData.TERRAIN_TRANSFORM_UBO_SIZE, align);
            GpuBuffer buf = terrainUboRing.acquireForWrite(blockSize, retired);
            try (GpuBufferSlice.MappedView mv = buf.map(0L, blockSize, false, true)) {
                ByteBuffer data = mv.data();
                if (data.isDirect()) {
                    long a = MemoryUtil.memAddress(data);
                    putMatrixDirect(a, mvMat);
                    MemoryUtil.memPutInt(a + 64L, texW);
                    MemoryUtil.memPutInt(a + 68L, texH);
                } else {
                    data.order(ByteOrder.LITTLE_ENDIAN);
                    mvMat.get(0, data);
                    data.putInt(64, texW);
                    data.putInt(68, texH);
                }
            }
            GpuBufferSlice slice = buf.slice(0L, blockSize);
            cachedUboSlice = slice;
            return slice;
        }

        private static void putMatrixDirect(long a, Matrix4fc m) {
            MemoryUtil.memPutFloat(a, m.m00());
            MemoryUtil.memPutFloat(a + 4L, m.m01());
            MemoryUtil.memPutFloat(a + 8L, m.m02());
            MemoryUtil.memPutFloat(a + 12L, m.m03());
            MemoryUtil.memPutFloat(a + 16L, m.m10());
            MemoryUtil.memPutFloat(a + 20L, m.m11());
            MemoryUtil.memPutFloat(a + 24L, m.m12());
            MemoryUtil.memPutFloat(a + 28L, m.m13());
            MemoryUtil.memPutFloat(a + 32L, m.m20());
            MemoryUtil.memPutFloat(a + 36L, m.m21());
            MemoryUtil.memPutFloat(a + 40L, m.m22());
            MemoryUtil.memPutFloat(a + 44L, m.m23());
            MemoryUtil.memPutFloat(a + 48L, m.m30());
            MemoryUtil.memPutFloat(a + 52L, m.m31());
            MemoryUtil.memPutFloat(a + 56L, m.m32());
            MemoryUtil.memPutFloat(a + 60L, m.m33());
        }

        void reapRetired() {
            if (retired.isEmpty()) {
                return;
            }
            for (int i = retired.size() - 1; i >= 0; i--) {
                RetiredRing rr = retired.get(i);
                if (rr.fence() == null || rr.fence().awaitCompletion(0L)) {
                    if (rr.fence() != null) {
                        rr.fence().close();
                    }
                    rr.ring().close();
                    retired.remove(i);
                }
            }
        }

        void recordFading(int infoIdx, SectionRenderDispatcher.RenderSection sec) {
            if (sec == null) {
                return;
            }
            int n = fadeCount;
            if (n == fadeSecs.length) {
                int cap = n << 1;
                fadeSecs = Arrays.copyOf(fadeSecs, cap);
                fadeInfoIdx = Arrays.copyOf(fadeInfoIdx, cap);
            }
            fadeSecs[n] = sec;
            fadeInfoIdx[n] = infoIdx;
            fadeCount = n + 1;
        }

        void clearFading() {
            if (fadeCount > 0) {
                Arrays.fill(fadeSecs, 0, fadeCount, null);
                fadeCount = 0;
            }
        }

        void invalidateCache() {
            cacheValid = false;
            cachedDispatcher = null;
            curDispatcher = null;
            curUboMat = null;
            cachedUsedBelowExtend = false;
            extendedBelowCount = 0;
            cachedHadFadingOccluder = false;
            cachedSwOccSkipped = false;
            cachedOccStale = false;
            forceFreshOcc = false;
            occValid = false;
            occDispatcher = null;
            occCullHook = null;
            occUsedBelowExtend = false;
            occUsedChunkBelow = false;
            occStaleUploads = 0;
            hasPrevCam = false;
            lastPrepareNs = 0L;
            staticCamFrames = 0;
            rotOccSkipStreak = 0;
            cachedFrustumPadded = false;
            cachedOccCulled = 0;
            staticPaddedFrames = 0;
            if (cachedVisSize > 0) {
                Arrays.fill(cachedVisSecs, 0, cachedVisSize, null);
                cachedVisSize = 0;
            }
            cachedVisSnapEpoch = -1L;
            cachedVisSnapRef = null;
            curMacroFrustum = false;
            Arrays.fill(macroColTable, 0L);
            macroColStamp = 0;
            cachedDrawMap = null;
            cachedSectionInfoSlice = null;
            cachedResult = null;
            cachedCullHook = null;
            cachedInfoBytes = 0;
            cachedTotalCmds = 0;
            clearFading();
            resetGroups();
            clearOpaqueGroupRefs();
        }

        void close() {
            invalidateCache();
            cachedUboSlice = null;
            cachedTexW = -1;
            cachedTexH = -1;
            for (RetiredRing rr : retired) {
                if (rr.fence() != null) {
                    rr.fence().close();
                }
                rr.ring().close();
            }
            retired.clear();
            drawDataRing.close();
            fadeInfoRing.close();
            terrainUboRing.close();
        }
    }

    // -------------------------------------------------------------------------
    // Direct persistently-mapped Vulkan terrain staging ring
    // -------------------------------------------------------------------------

    @FunctionalInterface
    interface MappedSubmitIndexFn {
        long currentSubmitIndex(CommandEncoder encoder);
    }

    @FunctionalInterface
    interface MappedOverflowSubmitFn {
        boolean submitIfOutsideRenderPass(CommandEncoder encoder);
    }

    /**
     * Persistently-mapped host-visible staging ring for Vulkan terrain uploads.
     *
     * <p>Eliminates the intermediate CPU staging buffer and second host-side {@code memCopy}
     * performed by {@code StagingBuffer$Cpu -> VulkanTransientMemory.uploadStaging}. Buffers use
     * {@code USAGE_MAP_WRITE | USAGE_HINT_CLIENT_STORAGE | USAGE_COPY_SRC} so VMA places them in
     * host-visible coherent system RAM ({@code VMA_MEMORY_USAGE_AUTO_PREFER_HOST}) with zero
     * device-local VRAM or 256 MiB PCIe BAR footprint. Sub-allocates sequentially inside the
     * active slot until half consumed to avoid per-frame fence and rotation overhead, and grows
     * slots lazily up to 3 (and up to 6 if multiple full rotations happen within one unsubmitted
     * command buffer, preventing Vulkan's same-submit fence {@code IllegalStateException}).
     */
    static final class MappedVulkanStagingBuffer extends StagingBuffer {
        static final int RING_USAGE =
            GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_HINT_CLIENT_STORAGE | GpuBuffer.USAGE_COPY_SRC;
        static final int INITIAL_RING_SLOTS = 3;
        static final int MAX_RING_SLOTS = 6;

        private final String name;
        private final GpuDevice device;
        private final int slotBytes;
        private final MappedSubmitIndexFn submitIndexFn;
        private final MappedOverflowSubmitFn overflowSubmitFn;

        private final GpuBuffer[] buffers = new GpuBuffer[MAX_RING_SLOTS];
        private final GpuBufferSlice.MappedView[] mappedViews = new GpuBufferSlice.MappedView[MAX_RING_SLOTS];
        private final ByteBuffer[] writeBuffers = new ByteBuffer[MAX_RING_SLOTS];
        private final GpuFence[] fences = new GpuFence[MAX_RING_SLOTS];
        private final long[] fenceSubmitEpochs = new long[MAX_RING_SLOTS];
        private int slotCount;
        private int currentSlot;
        private int slotCursor;
        private int subAllocEnd;
        private volatile boolean forceFullRotate;
        private GpuBuffer currentGpuBuffer;
        private ByteBuffer currentWriteBuffer;
        private CommandEncoder activeEncoder;
        private boolean closed;

        MappedVulkanStagingBuffer(String name, GpuDevice device, int slotBytes) {
            this(
                name,
                device,
                slotBytes,
                RenderpearlVulkanAccel::currentSubmitIndex,
                RenderpearlVulkanAccel::submitIfOutsideRenderPass
            );
        }

        MappedVulkanStagingBuffer(
            String name,
            GpuDevice device,
            int slotBytes,
            MappedSubmitIndexFn submitIndexFn,
            MappedOverflowSubmitFn overflowSubmitFn
        ) {
            this.name = name != null ? name : "Chunk";
            this.device = device;
            this.slotBytes = slotBytes;
            this.submitIndexFn = submitIndexFn;
            this.overflowSubmitFn = overflowSubmitFn;
            int idx = allocateSlot();
            selectSlot(idx);
        }

        private int allocateSlot() {
            int idx = slotCount;
            String label = name + " mapped staging " + idx;
            GpuBuffer buf = device.createBuffer(() -> label, RING_USAGE, slotBytes);
            GpuBufferSlice.MappedView view = buf.map(false, true);
            ByteBuffer data = view.data();
            buffers[idx] = buf;
            mappedViews[idx] = view;
            writeBuffers[idx] = data;
            fences[idx] = null;
            fenceSubmitEpochs[idx] = Long.MIN_VALUE;
            slotCount = idx + 1;
            if (slotCount > statMappedStagingSlotsPeak) {
                statMappedStagingSlotsPeak = slotCount;
            }
            return idx;
        }

        private void markForceFullRotate() {
            if (!forceFullRotate) {
                forceFullRotate = true;
                MAPPED_STAGING_ROTATE_PENDING.incrementAndGet();
            }
        }

        private void clearForceFullRotate() {
            if (forceFullRotate) {
                forceFullRotate = false;
                MAPPED_STAGING_ROTATE_PENDING.decrementAndGet();
            }
        }

        private void selectSlot(int idx) {
            currentSlot = idx;
            slotCursor = 0;
            subAllocEnd = 0;
            clearForceFullRotate();
            currentGpuBuffer = buffers[idx];
            currentWriteBuffer = writeBuffers[idx];
            currentWriteBuffer.clear();
        }

        int slotCount() {
            return slotCount;
        }

        int currentSlot() {
            return currentSlot;
        }

        int slotCursor() {
            return slotCursor;
        }

        int slotBytes() {
            return slotBytes;
        }

        void recordWrittenBytesForTest(int size) {
            if (size > subAllocEnd) {
                subAllocEnd = size;
            }
        }

        @Override
        public BufferHandle tryAppend(ByteBuffer source) {
            if (closed) {
                return null;
            }
            if (source != null && slotCursor > 0) {
                int remaining = source.remaining();
                if (remaining > currentWriteBuffer.capacity() && remaining <= slotBytes) {
                    markForceFullRotate();
                    statMappedStagingFullRetries++;
                    return null;
                }
            }
            BufferHandle handle = super.tryAppend(source);
            if (handle == null) {
                if (slotCursor > 0) {
                    markForceFullRotate();
                }
                statMappedStagingFullRetries++;
                return null;
            }
            int end = currentWriteBuffer.position() + (int) handle.size();
            if (end > subAllocEnd) {
                subAllocEnd = end;
            }
            return handle;
        }

        @Override
        protected ByteBuffer getWriteBuffer() {
            return currentWriteBuffer;
        }

        @Override
        public Uploader startUploading(CommandEncoder encoder) {
            activeEncoder = encoder;
            return new MappedUploader(encoder);
        }

        private final class MappedUploader extends Uploader {
            MappedUploader(CommandEncoder encoder) {
                super(encoder);
            }

            @Override
            public void close() {
                try {
                    super.close();
                    if (!closed && forceFullRotate && subAllocEnd == 0 && slotCursor > 0) {
                        rotateBuffer();
                    }
                } finally {
                    activeEncoder = null;
                }
            }
        }

        @Override
        protected void copyTo(CommandEncoder encoder, GpuBuffer dst, long dstOffset, long srcOffset, long size) {
            statMappedStagingCopies++;
            statMappedStagingBytesCopied += size;
            encoder.copyToBuffer(
                currentGpuBuffer.slice(slotCursor + srcOffset, size),
                dst.slice(dstOffset, size)
            );
        }

        @Override
        protected void rotateBuffer() {
            int used = subAllocEnd;
            subAllocEnd = 0;
            boolean mustRotate = forceFullRotate;
            clearForceFullRotate();
            if (!mustRotate && used > 0) {
                int nextCursor = (slotCursor + used + 15) & ~15;
                int minRemaining = slotBytes >>> 1;
                if (nextCursor > slotCursor && nextCursor <= slotBytes - minRemaining && minRemaining > 0) {
                    slotCursor = nextCursor;
                    currentWriteBuffer = writeBuffers[currentSlot].slice(slotCursor, slotBytes - slotCursor);
                    statMappedStagingSubReuses++;
                    return;
                }
            }

            statMappedStagingRotations++;
            CommandEncoder encoder = activeEncoder != null ? activeEncoder : device.createCommandEncoder();
            long submitIdx = submitIndexFn.currentSubmitIndex(encoder);

            if (fences[currentSlot] != null) {
                fences[currentSlot].close();
            }
            fences[currentSlot] = encoder.createFence();
            fenceSubmitEpochs[currentSlot] = submitIdx;

            // 1. Prefer an already-completed or unused existing slot (zero blocking wait).
            for (int step = 1; step < slotCount; step++) {
                int cand = (currentSlot + step) % slotCount;
                GpuFence f = fences[cand];
                if (f == null) {
                    selectSlot(cand);
                    return;
                }
                if (f.awaitCompletion(0L)) {
                    f.close();
                    fences[cand] = null;
                    fenceSubmitEpochs[cand] = Long.MIN_VALUE;
                    selectSlot(cand);
                    return;
                }
            }

            // 2. Grow lazily up to the baseline 3-slot ring.
            if (slotCount < INITIAL_RING_SLOTS) {
                selectSlot(allocateSlot());
                return;
            }

            // 3. Wait on the oldest slot from an earlier submit (never a same-submit fence).
            int oldestWaitable = -1;
            long oldestEpoch = Long.MAX_VALUE;
            for (int step = 1; step < slotCount; step++) {
                int cand = (currentSlot + step) % slotCount;
                long epoch = fenceSubmitEpochs[cand];
                if (submitIdx < 0L || epoch < submitIdx) {
                    if (epoch < oldestEpoch) {
                        oldestEpoch = epoch;
                        oldestWaitable = cand;
                    }
                }
            }
            if (oldestWaitable >= 0) {
                awaitAndSelectSlot(oldestWaitable);
                return;
            }

            // 4. All existing slots were filled within the same unsubmitted command buffer:
            //    allocate an overflow slot (up to MAX_RING_SLOTS) before ever forcing a submit.
            if (slotCount < MAX_RING_SLOTS) {
                statMappedStagingSameSubmitExpands++;
                selectSlot(allocateSlot());
                return;
            }

            // 5. Extreme single-frame burst (> MAX_RING_SLOTS rotations): submit outside render
            //    pass so the oldest slot's fence becomes waitable without throwing.
            int next = (currentSlot + 1) % slotCount;
            if (overflowSubmitFn.submitIfOutsideRenderPass(encoder)) {
                statMappedStagingSameSubmitSubmits++;
                awaitAndSelectSlot(next);
                return;
            }
            throw new IllegalStateException(
                "MappedVulkanStagingBuffer exhausted all " + slotCount + " ring slots inside a single render pass");
        }

        private void awaitAndSelectSlot(int idx) {
            GpuFence f = fences[idx];
            if (f != null) {
                long t0 = System.nanoTime();
                f.awaitCompletion(-1L);
                statMappedStagingFenceWaits++;
                statMappedStagingFenceWaitNanos += System.nanoTime() - t0;
                f.close();
                fences[idx] = null;
                fenceSubmitEpochs[idx] = Long.MIN_VALUE;
            }
            selectSlot(idx);
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            clearForceFullRotate();
            activeEncoder = null;
            for (int i = 0; i < slotCount; i++) {
                if (mappedViews[i] != null) {
                    mappedViews[i].close();
                    mappedViews[i] = null;
                }
                writeBuffers[i] = null;
                if (fences[i] != null) {
                    fences[i].close();
                    fences[i] = null;
                }
                if (buffers[i] != null) {
                    buffers[i].close();
                    buffers[i] = null;
                }
            }
            currentGpuBuffer = null;
            currentWriteBuffer = null;
            slotCount = 0;
        }
    }
}
