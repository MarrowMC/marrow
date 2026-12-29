package com.marrow.mc264;

import com.marrow.bridge.MarrowBufferBuilderAccess;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.renderpearl.api.GpuFormat;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.RandomAccess;
import java.util.Set;
import java.util.SortedSet;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.LeashFenceKnotEntity;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

/**
 * Generic, fail-open entity and block-entity visibility culling plus zero-allocation model
 * compilation for Minecraft 26.4.1 (hook bit 42, {@code HOOK_ENTITY_CULL}).
 *
 * <p>Disabled by default on bare Marrow. Enabled when a loaded mod subscribes to hook bit 42
 * (setting {@link #enabled}) or when {@code -Dmarrow.accel.force=true} is passed. Individual
 * sub-features can be ablated via
 * {@code -Dmarrow.accel.disable=entity_cull,entity_dda,be_cull,fast_model,fast_entity_bulk}.
 */
public final class EntityCullBridge {
    /** Canonical hook bit backing this bridge ({@code HOOK_ENTITY_CULL}). */
    public static final int HOOK_BIT = 42;

    /** Byte stride per candidate in {@link #candidateBuffer()}: {@code (id:i32, flags:i32, minX..maxZ:6*f32)}. */
    public static final int CANDIDATE_STRIDE_BYTES = 32;

    private static final float CHUNK_VISIBILITY_THRESHOLD = 0.3f;
    private static final double NEAR_FAIL_OPEN_DIST_SQ = 6.0 * 6.0;
    private static final double DDA_MIN_DIST_SQ = 8.0 * 8.0;
    private static final double DDA_MAX_DIST_SQ = 128.0 * 128.0;
    private static final double NAMETAG_FAIL_OPEN_DIST_SQ = 64.0 * 64.0;
    private static final double DDA_MAX_AABB_EXTENT = 8.0;
    static final double DDA_FAST_EXTENT_XZ = 1.0;
    static final double DDA_FAST_EXTENT_Y = 2.0;
    /** Maximum spacing (blocks) between adjacent samples on a camera-facing AABB face ({@code < 1.0}). */
    static final double DDA_SAMPLE_STEP = 0.9;
    /** Maximum total camera-facing face-grid samples before failing open (covers a 4x4x4 ghast from all 3 faces). */
    static final int MAX_DDA_FACE_SAMPLES = 108;
    private static final double DDA_INFLATE = 0.15;
    private static final double SECTION_INFLATE = 0.5;
    private static final double CAM_MOVE_RESET_SQ = 0.25 * 0.25;
    private static final int MAX_SECTION_SPAN_CELLS = 64;
    private static final int MAX_DDA_STEPS = 400;
    static final int MAX_DDA_CACHE_SIZE = 8192;
    private static final int MAX_BATCH_CANDIDATES = 4096;
    private static final long DDA_CACHE_TTL_TICKS = 1L;
    private static final float INV_16 = 0.0625f;
    static final int ENTITY_VERTEX_SIZE = 36;
    private static final int MAX_BUFFER_BUILDER_VERTICES = 16777215;
    private static final boolean IS_LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;

    private static final boolean FORCE = Boolean.getBoolean("marrow.accel.force");
    private static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Master enable switch; defaults to {@code false} on bare Marrow. */
    public static volatile boolean enabled = FORCE;

    private static volatile boolean disableEntityCull;
    private static volatile boolean disableEntityDda;
    private static volatile boolean disableBeCull;
    private static volatile boolean disableFastModel;
    private static volatile boolean disableFastEntityBulk;
    private static volatile int entityLayoutState; // 0 = unchecked, 1 = verified, -1 = incompatible

    /**
     * Optional native batch-cull callback invoked once per frame when registered at integration.
     *
     * <p>Each candidate in {@code candidates} is {@link #CANDIDATE_STRIDE_BYTES} bytes,
     * little-endian, camera-relative: {@code (id:i32, flags:i32, minX, minY, minZ, maxX, maxY, maxZ: f32)}.
     * Returning {@code true} indicates {@code visibleBits} was populated (bit {@code i} set means
     * candidate {@code i} is visible). Returning {@code false} or throwing fails open.
     */
    @FunctionalInterface
    public interface BatchCullCallback {
        boolean cullBatch(
            ClientLevel level,
            double camX,
            double camY,
            double camZ,
            int count,
            ByteBuffer candidates,
            long[] visibleBits
        );
    }

    /** Optional callback for dispatching {@code HOOK_ENTITY_CULL} into a native mod. */
    public static volatile BatchCullCallback batchCullCallback;

    private static final MethodHandle MH_FRUSTUM_CUBE;
    private static final MethodHandle MH_ER_AFFECTED;
    private static final MethodHandle MH_ER_GET_BB;
    private static final VarHandle VH_ER_DISPATCHER;
    private static final VarHandle VH_POSE_TRUSTED_NORMALS;

    // Render-thread-owned visible-section and BE-section state (reused, zero-alloc in steady state).
    private static final LongOpenHashSet visibleSectionSet = new LongOpenHashSet(4096);
    private static final ArrayList<SectionRenderDispatcher.RenderSection> visibleSectionsWithBe = new ArrayList<>(64);
    private static final AtomicLong BE_MESH_EPOCH = new AtomicLong();
    private static final AtomicLong BLOCK_CHANGE_EPOCH = new AtomicLong();

    private static ClientLevel lastLevel;
    private static ObjectArrayList<SectionRenderDispatcher.RenderSection> lastVisibleSectionsRef;
    private static int lastVisibleCount = -1;
    private static long lastBeMeshEpoch = -1L;
    private static boolean visibleSetInitialized;
    private static Frustum currentFrameFrustum;
    private static boolean cameraInsideOpaque;
    private static int cachedMinSectionY;
    private static int cachedMaxSectionY;
    private static int cachedSectionsCount;

    // Track leash holders across consecutive frames so holders stay visible without an extra entity scan.
    private static IntOpenHashSet prevLeashHolders = new IntOpenHashSet(16);
    private static IntOpenHashSet currLeashHolders = new IntOpenHashSet(16);

    // One-slot handoff from EntityRenderer.shouldRender to filterEntityVisible (render thread only).
    private static Entity lastCheckedEntity;
    private static boolean lastCheckedAffected;
    private static AABB lastCheckedBb;

    // Per-entity DDA cache: bit 0 = present, bit 1 = visible, bits 2..21 = tick,
    // bits 22..41 = camHash (20b), bits 42..63 = entPosHash (22b).
    static final Int2LongOpenHashMap ddaCache = new Int2LongOpenHashMap(512);
    private static boolean ddaCacheOverflowed;
    private static long lastDdaPruneTick = Long.MIN_VALUE;
    private static int lastDdaPruneCamHash = -1;
    private static long lastDdaClearTick = Long.MIN_VALUE;
    private static int lastDdaClearCamHash = -1;
    private static long lastDdaWriteTick = Long.MIN_VALUE;
    private static long lastDdaBlockEpoch = -1L;
    private static double lastDdaCamX = Double.NaN;
    private static double lastDdaCamY = Double.NaN;
    private static double lastDdaCamZ = Double.NaN;
    private static int currentCamHash;
    private static long currentGameTick;

    // Optional native batch-cull shared buffers (lazily allocated only when a callback is set).
    private static ByteBuffer batchCandidates;
    private static long[] batchVisibleBits;
    private static final IntOpenHashSet batchCulledIds = new IntOpenHashSet(64);
    private static boolean batchResultValid;

    // Reused PoseStack for block-entity crumbling overlays (only touched when destruction is active).
    private static PoseStack crumblingPoseStack;

    // Scratch math objects for fast_model (render-thread fast path + ThreadLocal fallback).
    private static volatile Thread renderThread;
    private static final Quaternionf RENDER_QUAT = new Quaternionf();
    private static final Vector3f RENDER_VEC = new Vector3f();
    private static final ThreadLocal<Quaternionf> TL_QUAT = ThreadLocal.withInitial(Quaternionf::new);
    private static final ThreadLocal<Vector3f> TL_VEC = ThreadLocal.withInitial(Vector3f::new);

    // Telemetry counters (render thread).
    private static long framesExtracted;
    private static long visibleSetRebuilds;
    private static long beListRebuilds;
    private static long entitiesTested;
    private static long entitiesFailOpen;
    private static long entitiesCulledSection;
    private static long entitiesCulledDda;
    private static long entitiesCulledBatch;
    private static long entitiesVisible;
    private static long ddaCacheHits;
    private static long ddaEvaluations;
    private static long ddaRaysCast;
    private static long beSectionsSkipped;
    private static long beSectionsVisited;
    private static long beCulledFrustum;
    private static long beExtracted;
    private static long fastCubesCompiled;
    private static long fastCubesBulk;
    private static long fastPartsBulk;
    private static long fastQuadsEmitted;
    private static long fastQuadsBulk;
    private static long fastEntityVertsBulk;
    private static long fastEntityBulkFallbacks;
    private static long fastTransforms;
    private static long fastShouldRender;
    private static long handleErrors;

    static {
        reloadFlags();
        MethodHandle frustumCube = null;
        MethodHandle erAffected = null;
        MethodHandle erGetBb = null;
        VarHandle erDisp = null;
        VarHandle poseTrusted = null;
        MethodHandles.Lookup self = MethodHandles.lookup();
        try {
            MethodHandles.Lookup fl = MethodHandles.privateLookupIn(Frustum.class, self);
            frustumCube = fl.findVirtual(
                Frustum.class,
                "cubeInFrustum",
                MethodType.methodType(
                    int.class, double.class, double.class, double.class, double.class, double.class, double.class
                )
            );
        } catch (ReflectiveOperationException ignored) {
            frustumCube = null;
        }
        try {
            MethodHandles.Lookup el = MethodHandles.privateLookupIn(EntityRenderer.class, self);
            erAffected = el.findVirtual(
                EntityRenderer.class,
                "affectedByCulling",
                MethodType.methodType(boolean.class, Entity.class)
            );
            erGetBb = el.findVirtual(
                EntityRenderer.class,
                "getBoundingBoxForCulling",
                MethodType.methodType(AABB.class, Entity.class, float.class)
            );
            erDisp = el.findVarHandle(EntityRenderer.class, "entityRenderDispatcher", EntityRenderDispatcher.class);
        } catch (ReflectiveOperationException ignored) {
            erAffected = null;
            erGetBb = null;
            erDisp = null;
        }
        try {
            MethodHandles.Lookup pl = MethodHandles.privateLookupIn(PoseStack.Pose.class, self);
            poseTrusted = pl.findVarHandle(PoseStack.Pose.class, "trustedNormals", boolean.class);
        } catch (ReflectiveOperationException ignored) {
            poseTrusted = null;
        }
        MH_FRUSTUM_CUBE = frustumCube;
        MH_ER_AFFECTED = erAffected;
        MH_ER_GET_BB = erGetBb;
        VH_ER_DISPATCHER = erDisp;
        VH_POSE_TRUSTED_NORMALS = poseTrusted;
        ddaCache.defaultReturnValue(0L);

        if (STATS) {
            Runtime.getRuntime().addShutdownHook(new Thread(
                () -> printStatsLine(statsSummary()),
                "marrow-entity-cull-stats"
            ));
        }
    }

    private static final Object STATS_LOCK = new Object();

    /** Writes a shutdown telemetry line directly to fd 1 so Log4j2's shutdown hook cannot drop it. */
    static void printStatsLine(String line) {
        byte[] bytes = (line + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        synchronized (STATS_LOCK) {
            try {
                java.io.FileOutputStream rawOut = new java.io.FileOutputStream(java.io.FileDescriptor.out);
                rawOut.write(bytes);
                rawOut.flush();
            } catch (java.io.IOException ignored) {
                // Best-effort shutdown telemetry; do not close FileDescriptor.out.
            }
        }
    }

    private EntityCullBridge() {}

    /** Reloads {@code -Dmarrow.accel.disable} ablation tokens. */
    public static void reloadFlags() {
        String raw = System.getProperty("marrow.accel.disable", "");
        disableEntityCull = hasToken(raw, "entity_cull");
        disableEntityDda = hasToken(raw, "entity_dda");
        disableBeCull = hasToken(raw, "be_cull");
        disableFastModel = hasToken(raw, "fast_model");
        disableFastEntityBulk = hasToken(raw, "fast_entity_bulk");
    }

    static boolean hasToken(String csv, String token) {
        if (csv == null || csv.isEmpty()) {
            return false;
        }
        int start = 0;
        int len = csv.length();
        while (start < len) {
            int comma = csv.indexOf(',', start);
            int end = comma < 0 ? len : comma;
            String part = csv.substring(start, end).trim().toLowerCase(Locale.ROOT);
            if (part.equals(token) || part.equals("all")) {
                return true;
            }
            start = end + 1;
        }
        return false;
    }

    private static boolean isActive() {
        return enabled || FORCE;
    }

    /** Returns {@code true} when entity occlusion culling is active. */
    public static boolean isEntityCullActive() {
        return isActive() && !disableEntityCull;
    }

    /** Returns {@code true} when conservative 3D voxel-DDA entity culling is active. */
    public static boolean isEntityDdaActive() {
        return isActive() && !disableEntityCull && !disableEntityDda;
    }

    /** Returns {@code true} when the block-entity section/frustum fast path is active. */
    public static boolean isBeCullActive() {
        return isActive() && !disableBeCull;
    }

    /** Returns {@code true} when zero-allocation model/quad compilation is active. */
    public static boolean isFastModelActive() {
        return isActive() && !disableFastModel;
    }

    /** Returns {@code true} when bulk direct-memory {@code DefaultVertexFormat.ENTITY} emission is active. */
    public static boolean isFastEntityBulkActive() {
        return isFastModelActive() && !disableFastEntityBulk;
    }

    /**
     * Verifies once that the host is little-endian and {@link DefaultVertexFormat#ENTITY} matches
     * the exact 36-byte layout emitted by {@code BufferBuilder.addVertex(11 args)}.
     */
    static boolean isEntityFastLayoutOk() {
        int st = entityLayoutState;
        if (st != 0) {
            return st > 0;
        }
        boolean ok = false;
        if (IS_LITTLE_ENDIAN) {
            VertexFormat ef = DefaultVertexFormat.ENTITY;
            if (ef != null && ef.getVertexSize() == ENTITY_VERTEX_SIZE) {
                VertexFormatElement pos = ef.getElement("Position");
                VertexFormatElement col = ef.getElement("Color");
                VertexFormatElement uv0 = ef.getElement("UV0");
                VertexFormatElement uv1 = ef.getElement("UV1");
                VertexFormatElement uv2 = ef.getElement("UV2");
                VertexFormatElement norm = ef.getElement("Normal");
                ok = pos != null && pos.offset() == 0 && pos.format() == GpuFormat.RGB32_FLOAT
                    && col != null && col.offset() == 12 && col.format() == GpuFormat.RGBA8_UNORM
                    && uv0 != null && uv0.offset() == 16 && uv0.format() == GpuFormat.RG32_FLOAT
                    && uv1 != null && uv1.offset() == 24 && uv1.format() == GpuFormat.RG16_SINT
                    && uv2 != null && uv2.offset() == 28 && uv2.format() == GpuFormat.RG16_SINT
                    && norm != null && norm.offset() == 32 && norm.format() == GpuFormat.RGBA8_SNORM;
            }
        }
        entityLayoutState = ok ? 1 : -1;
        return ok;
    }

    /**
     * Converts packed ARGB to ABGR identically to {@link ARGB#toABGR(int)} without forcing
     * {@code ARGB} class initialization on minimal test classpaths.
     */
    static int toAbgr(int color) {
        return (color & 0xFF00FF00) | ((color & 0x00FF0000) >>> 16) | ((color & 0xFF) << 16);
    }

    /**
     * Packs a face normal identically to {@code BufferBuilder.putNormals} ({@code normalIntValue}
     * per component in bytes 0..2, deterministic zero padding in byte 3).
     */
    static int packNormal(float nx, float ny, float nz) {
        int bx = ((int) (Math.clamp(nx, -1.0f, 1.0f) * 127.0f)) & 0xFF;
        int by = ((int) (Math.clamp(ny, -1.0f, 1.0f) * 127.0f)) & 0xFF;
        int bz = ((int) (Math.clamp(nz, -1.0f, 1.0f) * 127.0f)) & 0xFF;
        return bx | (by << 8) | (bz << 16);
    }

    /** Registers or clears the optional native batch-cull callback. */
    public static void setBatchCullCallback(BatchCullCallback callback) {
        batchCullCallback = callback;
        if (callback == null) {
            batchResultValid = false;
        }
    }

    /** Returns the lazily allocated, little-endian direct candidate buffer for {@link BatchCullCallback}. */
    public static ByteBuffer candidateBuffer() {
        ByteBuffer buf = batchCandidates;
        if (buf == null) {
            buf = ByteBuffer.allocateDirect(MAX_BATCH_CANDIDATES * CANDIDATE_STRIDE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
            batchCandidates = buf;
            batchVisibleBits = new long[(MAX_BATCH_CANDIDATES + 63) >>> 6];
        }
        return buf;
    }

    /**
     * Compatibility overload forwarding to {@link #onSectionMeshChanged(SectionMesh, SectionMesh)}
     * with a {@code null} previous mesh.
     */
    public static void onSectionMeshChanged(SectionMesh newMesh) {
        onSectionMeshChanged(null, newMesh);
    }

    /**
     * Hooked before {@code areturn} of {@code RenderSection.setSectionMesh} (may run on worker or
     * render thread), receiving the exact {@code oldMesh} returned by
     * {@code sectionMesh.getAndSet(newMesh)} and {@code newMesh}. Because block-entity extraction
     * reads each tracked section's current mesh live, only empty/non-empty transitions change
     * membership in {@link #visibleSectionsWithBe} and need to bump {@link #BE_MESH_EPOCH}.
     */
    public static void onSectionMeshChanged(SectionMesh oldMesh, SectionMesh newMesh) {
        if (!isActive()) {
            return;
        }
        boolean oldHasBe = oldMesh != null && !oldMesh.getRenderableBlockEntities().isEmpty();
        boolean newHasBe = newMesh != null && !newMesh.getRenderableBlockEntities().isEmpty();
        if (oldHasBe != newHasBe) {
            BE_MESH_EPOCH.incrementAndGet();
        }
    }

    static long beMeshEpochForTest() {
        return BE_MESH_EPOCH.get();
    }

    /**
     * Hooked at {@code ClientLevel.sendBlockUpdated} and {@code ClientLevel.setBlocksDirty} head.
     * Immediately invalidates cached DDA visibility results when any client block changes.
     */
    public static void onBlockChanged() {
        if (!isActive()) {
            return;
        }
        BLOCK_CHANGE_EPOCH.incrementAndGet();
    }

    /**
     * Hooked at {@code LevelExtractor.applyFrustum} tail (render thread).
     * Rebuilds the reused visible-section set and compact block-entity section list.
     */
    public static void onApplyFrustum(ClientLevel level, LevelRenderer levelRenderer, Frustum frustum) {
        if (!isEntityCullActive() && !isBeCullActive()) {
            visibleSetInitialized = false;
            return;
        }
        renderThread = Thread.currentThread();
        if (levelRenderer == null) {
            visibleSetInitialized = false;
            return;
        }
        if (level != lastLevel) {
            resetForLevel(level);
        }
        rebuildVisibleSections(level, levelRenderer);
        if (currentFrameFrustum == null) {
            currentFrameFrustum = frustum;
        }
    }

    /**
     * Hooked at {@code LevelExtractor.extractVisibleEntities} head (render thread).
     * Captures the exact per-frame cull frustum, syncs section caches, and runs any optional batch callback.
     */
    public static void onBeginExtractEntities(
        ClientLevel level,
        LevelRenderer levelRenderer,
        Camera camera,
        Frustum frustum
    ) {
        renderThread = Thread.currentThread();
        AnimatedSpriteAccel.flushPendingIfNeeded();
        if (!isEntityCullActive() && !isBeCullActive()) {
            currentFrameFrustum = null;
            lastCheckedEntity = null;
            lastCheckedBb = null;
            visibleSetInitialized = false;
            return;
        }
        framesExtracted++;
        currentFrameFrustum = frustum;
        lastCheckedEntity = null;
        lastCheckedBb = null;
        batchResultValid = false;

        if (level == null || levelRenderer == null || camera == null) {
            visibleSetInitialized = false;
            return;
        }
        if (level != lastLevel) {
            resetForLevel(level);
        }
        ensureVisibleSectionsSynced(level, levelRenderer);

        // Rotate leash-holder tracking sets.
        IntOpenHashSet tmp = prevLeashHolders;
        prevLeashHolders = currLeashHolders;
        currLeashHolders = tmp;
        currLeashHolders.clear();

        if (!isEntityCullActive()) {
            return;
        }

        Vec3 camPos = camera.position();
        double camX = camPos.x();
        double camY = camPos.y();
        double camZ = camPos.z();

        cachedMinSectionY = level.getMinSectionY();
        cachedMaxSectionY = level.getMaxSectionY();
        cachedSectionsCount = level.getSectionsCount();
        currentGameTick = level.getGameTime();

        currentCamHash = hashQuantized3(
            Mth.floor(camX * 4.0),
            Mth.floor(camY * 4.0),
            Mth.floor(camZ * 4.0)
        ) & 0xFFFFF;

        long blkEpoch = BLOCK_CHANGE_EPOCH.get();
        if (blkEpoch != lastDdaBlockEpoch) {
            clearDdaCache();
            lastDdaBlockEpoch = blkEpoch;
        }
        double cdx = camX - lastDdaCamX;
        double cdy = camY - lastDdaCamY;
        double cdz = camZ - lastDdaCamZ;
        if (Double.isNaN(lastDdaCamX) || (cdx * cdx + cdy * cdy + cdz * cdz) > CAM_MOVE_RESET_SQ) {
            clearDdaCache();
            lastDdaCamX = camX;
            lastDdaCamY = camY;
            lastDdaCamZ = camZ;
        } else {
            maintainDdaCacheForFrame(currentGameTick, currentCamHash);
        }

        cameraInsideOpaque = isCameraVoxelOpaque(level, Mth.floor(camX), Mth.floor(camY), Mth.floor(camZ));

        BatchCullCallback cb = batchCullCallback;
        if (cb != null && !cameraInsideOpaque && !visibleSectionSet.isEmpty()) {
            runBatchCull(cb, level, camX, camY, camZ);
        }
    }

    private static void runBatchCull(
        BatchCullCallback cb,
        ClientLevel level,
        double camX,
        double camY,
        double camZ
    ) {
        ByteBuffer buf = candidateBuffer();
        int count = 0;
        for (Entity e : level.entitiesForRendering()) {
            if (count >= MAX_BATCH_CANDIDATES) {
                break;
            }
            AABB bb = e.getBoundingBox();
            if (bb == null || bb.hasNaN()) {
                continue;
            }
            int off = count * CANDIDATE_STRIDE_BYTES;
            buf.putInt(off, e.getId());
            buf.putInt(off + 4, 0);
            buf.putFloat(off + 8, (float) (bb.minX - camX));
            buf.putFloat(off + 12, (float) (bb.minY - camY));
            buf.putFloat(off + 16, (float) (bb.minZ - camZ));
            buf.putFloat(off + 20, (float) (bb.maxX - camX));
            buf.putFloat(off + 24, (float) (bb.maxY - camY));
            buf.putFloat(off + 28, (float) (bb.maxZ - camZ));
            count++;
        }
        if (count == 0) {
            return;
        }
        int words = (count + 63) >>> 6;
        Arrays.fill(batchVisibleBits, 0, words, -1L);
        boolean ok;
        try {
            ok = cb.cullBatch(level, camX, camY, camZ, count, buf, batchVisibleBits);
        } catch (RuntimeException ex) {
            handleErrors++;
            return;
        }
        if (!ok) {
            return;
        }
        batchCulledIds.clear();
        for (int i = 0; i < count; i++) {
            if ((batchVisibleBits[i >>> 6] & (1L << (i & 63))) == 0L) {
                batchCulledIds.add(buf.getInt(i * CANDIDATE_STRIDE_BYTES));
            }
        }
        batchResultValid = true;
    }

    private static void resetForLevel(ClientLevel level) {
        lastLevel = level;
        lastVisibleSectionsRef = null;
        lastVisibleCount = -1;
        lastBeMeshEpoch = -1L;
        visibleSetInitialized = false;
        visibleSectionSet.clear();
        visibleSectionsWithBe.clear();
        clearDdaCache();
        prevLeashHolders.clear();
        currLeashHolders.clear();
        batchCulledIds.clear();
        batchResultValid = false;
        lastDdaCamX = Double.NaN;
        lastDdaCamY = Double.NaN;
        lastDdaCamZ = Double.NaN;
        lastCheckedEntity = null;
        lastCheckedBb = null;
    }

    private static void ensureVisibleSectionsSynced(ClientLevel level, LevelRenderer levelRenderer) {
        ObjectArrayList<SectionRenderDispatcher.RenderSection> vis = levelRenderer.visibleSections();
        if (!visibleSetInitialized || vis != lastVisibleSectionsRef || vis.size() != lastVisibleCount) {
            rebuildVisibleSections(level, levelRenderer);
        }
    }

    private static void rebuildVisibleSections(ClientLevel level, LevelRenderer levelRenderer) {
        ObjectArrayList<SectionRenderDispatcher.RenderSection> vis = levelRenderer.visibleSections();
        long epoch = BE_MESH_EPOCH.get();
        visibleSectionSet.clear();
        visibleSectionsWithBe.clear();
        int n = vis.size();
        for (int i = 0; i < n; i++) {
            SectionRenderDispatcher.RenderSection sec = vis.get(i);
            if (sec == null) {
                continue;
            }
            visibleSectionSet.add(sec.getSectionNode());
            SectionMesh mesh = sec.getSectionMesh();
            if (mesh != null && !mesh.getRenderableBlockEntities().isEmpty()) {
                visibleSectionsWithBe.add(sec);
            }
        }
        lastLevel = level;
        lastVisibleSectionsRef = vis;
        lastVisibleCount = n;
        lastBeMeshEpoch = epoch;
        visibleSetInitialized = true;
        visibleSetRebuilds++;
    }

    private static void rebuildBeSectionsOnly(ObjectArrayList<SectionRenderDispatcher.RenderSection> vis) {
        long epoch = BE_MESH_EPOCH.get();
        visibleSectionsWithBe.clear();
        int n = vis.size();
        for (int i = 0; i < n; i++) {
            SectionRenderDispatcher.RenderSection sec = vis.get(i);
            if (sec == null) {
                continue;
            }
            SectionMesh mesh = sec.getSectionMesh();
            if (mesh != null && !mesh.getRenderableBlockEntities().isEmpty()) {
                visibleSectionsWithBe.add(sec);
            }
        }
        lastBeMeshEpoch = epoch;
        beListRebuilds++;
    }

    /**
     * Hooked at {@code EntityRenderer.shouldRender} head.
     * Eliminates the per-entity {@code AABB.inflate(0.5)} and {@code AABB.minmax} allocations.
     *
     * @return {@code -1} to run vanilla, {@code 0} for {@code false}, {@code 1} for {@code true}.
     */
    public static int tryShouldRenderEntity(
        EntityRenderer<?, ?> renderer,
        Entity entity,
        Frustum frustum,
        double camX,
        double camY,
        double camZ,
        float partialTick
    ) {
        if (!isFastModelActive()
            || MH_FRUSTUM_CUBE == null
            || MH_ER_AFFECTED == null
            || MH_ER_GET_BB == null
            || VH_ER_DISPATCHER == null) {
            return -1;
        }
        if (!entity.shouldRender(camX, camY, camZ)) {
            fastShouldRender++;
            return 0;
        }
        try {
            boolean affected = (boolean) MH_ER_AFFECTED.invokeExact(renderer, entity);
            if (!affected) {
                recordLastChecked(entity, false, null);
                fastShouldRender++;
                return 1;
            }
            AABB raw = (AABB) MH_ER_GET_BB.invokeExact(renderer, entity, partialTick);
            if (raw == null) {
                return -1;
            }
            double minX = raw.minX - SECTION_INFLATE;
            double minY = raw.minY - SECTION_INFLATE;
            double minZ = raw.minZ - SECTION_INFLATE;
            double maxX = raw.maxX + SECTION_INFLATE;
            double maxY = raw.maxY + SECTION_INFLATE;
            double maxZ = raw.maxZ + SECTION_INFLATE;
            if (hasNaN(minX, minY, minZ, maxX, maxY, maxZ)
                || ((maxX - minX) + (maxY - minY) + (maxZ - minZ)) / 3.0 == 0.0) {
                double ex = entity.getX();
                double ey = entity.getY();
                double ez = entity.getZ();
                minX = ex - 2.0;
                minY = ey - 2.0;
                minZ = ez - 2.0;
                maxX = ex + 2.0;
                maxY = ey + 2.0;
                maxZ = ez + 2.0;
            }
            if (isBoxInFrustum(frustum, minX, minY, minZ, maxX, maxY, maxZ)) {
                recordLastChecked(entity, true, raw);
                fastShouldRender++;
                return 1;
            }
            if (entity instanceof Leashable leashable) {
                Entity holder = leashable.getLeashHolder();
                if (holder != null) {
                    EntityRenderDispatcher disp = (EntityRenderDispatcher) VH_ER_DISPATCHER.get(renderer);
                    EntityRenderer<?, ?> holderRenderer = disp.getRenderer(holder);
                    AABB hbb = (AABB) MH_ER_GET_BB.invokeExact(holderRenderer, holder, partialTick);
                    if (hbb != null && (
                        isBoxInFrustum(frustum, hbb.minX, hbb.minY, hbb.minZ, hbb.maxX, hbb.maxY, hbb.maxZ)
                            || isBoxInFrustum(
                                frustum,
                                Math.min(minX, hbb.minX),
                                Math.min(minY, hbb.minY),
                                Math.min(minZ, hbb.minZ),
                                Math.max(maxX, hbb.maxX),
                                Math.max(maxY, hbb.maxY),
                                Math.max(maxZ, hbb.maxZ)
                            )
                    )) {
                        recordLastChecked(entity, true, raw);
                        fastShouldRender++;
                        return 1;
                    }
                }
            }
            fastShouldRender++;
            return 0;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError vme) {
                throw vme;
            }
            handleErrors++;
            return -1;
        }
    }

    private static void recordLastChecked(Entity entity, boolean affected, AABB bb) {
        if (Thread.currentThread() == renderThread) {
            lastCheckedEntity = entity;
            lastCheckedAffected = affected;
            lastCheckedBb = bb;
        }
    }

    /**
     * Hooked before returning {@code true} from {@code LevelExtractor.isEntityVisible}.
     * Always fails open ({@code true}) when uncertain.
     */
    public static boolean filterEntityVisible(
        ClientLevel level,
        LevelRenderer levelRenderer,
        Entity entity,
        double camX,
        double camY,
        double camZ,
        float partialTick
    ) {
        if (!isEntityCullActive()) {
            return true;
        }
        if (level == null || levelRenderer == null || entity == null || !visibleSetInitialized) {
            return true;
        }
        if (visibleSectionSet.isEmpty() || cameraInsideOpaque || level != lastLevel) {
            entitiesFailOpen++;
            return true;
        }
        entitiesTested++;

        Minecraft mc = Minecraft.getInstance();
        Entity camEntity = mc.getCameraEntity();
        if (entity == mc.player || entity == camEntity) {
            entitiesFailOpen++;
            return true;
        }
        if (entity.isPassenger() || entity.isVehicle()) {
            entitiesFailOpen++;
            return true;
        }
        if (mc.player != null && (entity.hasIndirectPassenger(mc.player) || entity.isPassengerOfSameVehicle(mc.player))) {
            entitiesFailOpen++;
            return true;
        }
        if (camEntity != null && (entity.hasIndirectPassenger(camEntity) || entity.isPassengerOfSameVehicle(camEntity))) {
            entitiesFailOpen++;
            return true;
        }
        if (entity instanceof Leashable leashable) {
            Entity holder = leashable.getLeashHolder();
            if (holder != null) {
                currLeashHolders.add(holder.getId());
                entitiesFailOpen++;
                return true;
            }
        }
        int entityId = entity.getId();
        if (prevLeashHolders.contains(entityId) || currLeashHolders.contains(entityId)) {
            entitiesFailOpen++;
            return true;
        }
        if (entity.isCurrentlyGlowing() || mc.shouldEntityAppearGlowing(entity)) {
            entitiesFailOpen++;
            return true;
        }
        if (isAlwaysVisibleEntityType(entity)) {
            entitiesFailOpen++;
            return true;
        }
        EntityRenderDispatcher erd = levelRenderer.entityRenderDispatcher();
        if (entity == erd.crosshairPickEntity) {
            entitiesFailOpen++;
            return true;
        }

        double dx = entity.getX() - camX;
        double dy = entity.getY() - camY;
        double dz = entity.getZ() - camZ;
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq <= NEAR_FAIL_OPEN_DIST_SQ) {
            entitiesFailOpen++;
            return true;
        }
        // Preserve see-through nametags for players and always-named entities within 64 blocks.
        if (distSq <= NAMETAG_FAIL_OPEN_DIST_SQ && (entity instanceof Player || entity.shouldShowName())) {
            entitiesFailOpen++;
            return true;
        }

        // Resolve renderer culling eligibility and culling AABB (reusing tryShouldRenderEntity's result).
        AABB bb;
        if (lastCheckedEntity == entity) {
            if (!lastCheckedAffected) {
                entitiesFailOpen++;
                return true;
            }
            bb = lastCheckedBb;
            lastCheckedEntity = null;
            lastCheckedBb = null;
        } else {
            if (MH_ER_AFFECTED == null || MH_ER_GET_BB == null) {
                entitiesFailOpen++;
                return true;
            }
            try {
                EntityRenderer<?, ?> renderer = erd.getRenderer(entity);
                if (renderer == null || !(boolean) MH_ER_AFFECTED.invokeExact(renderer, entity)) {
                    entitiesFailOpen++;
                    return true;
                }
                bb = (AABB) MH_ER_GET_BB.invokeExact(renderer, entity, partialTick);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError vme) {
                    throw vme;
                }
                handleErrors++;
                entitiesFailOpen++;
                return true;
            }
        }
        if (bb == null || bb.hasNaN() || bb.getSize() == 0.0) {
            entitiesFailOpen++;
            return true;
        }

        // Check 1: O(1) visible-section occlusion against inflated (+0.5) culling AABB (zero alloc).
        double minX = bb.minX - SECTION_INFLATE;
        double minY = bb.minY - SECTION_INFLATE;
        double minZ = bb.minZ - SECTION_INFLATE;
        double maxX = bb.maxX + SECTION_INFLATE;
        double maxY = bb.maxY + SECTION_INFLATE;
        double maxZ = bb.maxZ + SECTION_INFLATE;

        double boxDistSq = pointToBoxDistSq(camX, camY, camZ, minX, minY, minZ, maxX, maxY, maxZ);
        if (boxDistSq <= NEAR_FAIL_OPEN_DIST_SQ) {
            entitiesFailOpen++;
            return true;
        }

        int sx0 = Mth.floor(minX) >> 4;
        int sy0 = Mth.floor(minY) >> 4;
        int sz0 = Mth.floor(minZ) >> 4;
        int sx1 = Mth.floor(maxX) >> 4;
        int sy1 = Mth.floor(maxY) >> 4;
        int sz1 = Mth.floor(maxZ) >> 4;

        if (sy0 >= cachedMinSectionY && sy1 <= cachedMaxSectionY) {
            long span = (long) (sx1 - sx0 + 1) * (long) (sy1 - sy0 + 1) * (long) (sz1 - sz0 + 1);
            if (span > MAX_SECTION_SPAN_CELLS) {
                entitiesFailOpen++;
                return true;
            }
            boolean anyVisible = false;
            outer:
            for (int sy = sy0; sy <= sy1; sy++) {
                for (int sz = sz0; sz <= sz1; sz++) {
                    for (int sx = sx0; sx <= sx1; sx++) {
                        if (visibleSectionSet.contains(SectionPos.asLong(sx, sy, sz))) {
                            anyVisible = true;
                            break outer;
                        }
                    }
                }
            }
            if (!anyVisible && areAllSectionsLoadedAndNonEmpty(
                    level.getChunkSource(), cachedMinSectionY, cachedSectionsCount,
                    sx0, sy0, sz0, sx1, sy1, sz1)) {
                entitiesCulledSection++;
                return false;
            }
        }

        // Optional native batch-cull result (populated once per frame when batchCullCallback is wired).
        if (batchResultValid && batchCulledIds.contains(entityId)) {
            entitiesCulledBatch++;
            return false;
        }

        // Check 2: Conservative 3D voxel-DDA occlusion (cached per entity for 1-2 client ticks).
        if (isEntityDdaActive() && boxDistSq > DDA_MIN_DIST_SQ && boxDistSq <= DDA_MAX_DIST_SQ) {
            double extX = bb.maxX - bb.minX;
            double extY = bb.maxY - bb.minY;
            double extZ = bb.maxZ - bb.minZ;
            if (extX <= DDA_MAX_AABB_EXTENT && extY <= DDA_MAX_AABB_EXTENT && extZ <= DDA_MAX_AABB_EXTENT) {
                boolean vis = checkDdaCached(level, entityId, camX, camY, camZ, bb, extX, extY, extZ);
                if (!vis) {
                    entitiesCulledDda++;
                    return false;
                }
            }
        }

        entitiesVisible++;
        return true;
    }

    /**
     * Returns {@code true} when every section in {@code [sx0..sx1] x [sy0..sy1] x [sz0..sz1]}
     * belongs to a loaded {@link ChunkStatus#FULL} chunk and contains at least one non-air block.
     *
     * <p>In Minecraft {@code 26.4.1}, {@code SectionOcclusionGraph.runUpdates} skips inserting
     * {@code emptySections} (all-air sections) into its {@code Octree}, so
     * {@code LevelRenderer.visibleSections()} omits open-sky sections even when completely
     * unoccluded. Returning {@code false} for empty or unloaded sections lets entities overlapping
     * them proceed to the downstream batch-cull and 3D voxel-DDA checks instead of being falsely
     * culled (and never forces them visible).
     */
    static boolean areAllSectionsLoadedAndNonEmpty(
        ClientChunkCache chunks,
        int minSectionY,
        int sectionsCount,
        int sx0, int sy0, int sz0,
        int sx1, int sy1, int sz1
    ) {
        if (chunks == null) {
            return false;
        }
        for (int sz = sz0; sz <= sz1; sz++) {
            for (int sx = sx0; sx <= sx1; sx++) {
                LevelChunk chunk = chunks.getChunk(sx, sz, ChunkStatus.FULL, false);
                if (chunk == null || chunk.isEmpty()) {
                    return false;
                }
                LevelChunkSection[] sections = chunk.getSections();
                for (int sy = sy0; sy <= sy1; sy++) {
                    int sIdx = sy - minSectionY;
                    if (sIdx < 0 || sIdx >= sectionsCount || sIdx >= sections.length) {
                        return false;
                    }
                    LevelChunkSection sec = sections[sIdx];
                    if (sec == null || sec.hasOnlyAir()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean isAlwaysVisibleEntityType(Entity entity) {
        return entity instanceof EnderDragon
            || entity instanceof EnderDragonPart
            || entity instanceof WitherBoss
            || entity instanceof EndCrystal
            || entity instanceof LightningBolt
            || entity instanceof FishingHook
            || entity instanceof Guardian
            || entity instanceof LeashFenceKnotEntity;
    }

    private static boolean checkDdaCached(
        ClientLevel level,
        int entityId,
        double camX,
        double camY,
        double camZ,
        AABB bb,
        double extX,
        double extY,
        double extZ
    ) {
        int qex = Mth.floor((bb.minX + bb.maxX) * 2.0);
        int qey = Mth.floor((bb.minY + bb.maxY) * 2.0);
        int qez = Mth.floor((bb.minZ + bb.maxZ) * 2.0);
        int qsx = Mth.floor(extX * 4.0);
        int qsy = Mth.floor(extY * 4.0);
        int qsz = Mth.floor(extZ * 4.0);
        int entHash = (hashQuantized3(qex, qey, qez) ^ (hashQuantized3(qsx, qsy, qsz) * 31)) & 0x3FFFFF;
        long tick20 = currentGameTick & 0xFFFFFL;

        long cached = ddaCache.get(entityId);
        if ((cached & 1L) != 0L) {
            int cCam = (int) ((cached >>> 22) & 0xFFFFFL);
            int cEnt = (int) ((cached >>> 42) & 0x3FFFFFL);
            long cTick = (cached >>> 2) & 0xFFFFFL;
            long age = (tick20 - cTick) & 0xFFFFFL;
            if (cCam == currentCamHash && cEnt == entHash && age <= DDA_CACHE_TTL_TICKS) {
                ddaCacheHits++;
                return (cached & 2L) != 0L;
            }
        }

        ddaEvaluations++;
        boolean visible = isAabbVisibleDda(level, camX, camY, camZ, bb, extX, extY, extZ);
        long packed = 1L
            | (visible ? 2L : 0L)
            | (tick20 << 2)
            | ((currentCamHash & 0xFFFFFL) << 22)
            | ((entHash & 0x3FFFFFL) << 42);
        recordDdaCacheEntry(entityId, cached, packed, currentGameTick);
        return visible;
    }

    /** Clears {@link #ddaCache} and resets overflow/prune tracking for the current tick and camera. */
    static void clearDdaCache() {
        ddaCache.clear();
        ddaCacheOverflowed = false;
        lastDdaPruneTick = Long.MIN_VALUE;
        lastDdaPruneCamHash = -1;
        lastDdaClearTick = currentGameTick;
        lastDdaClearCamHash = currentCamHash;
        lastDdaWriteTick = Long.MIN_VALUE;
    }

    /**
     * Refreshes an already-present entry in place (using the already-loaded bit-0 validity flag,
     * zero second lookup) or admits a new entry while {@code ddaCache.size() < MAX_DDA_CACHE_SIZE}.
     * At capacity, newcomers still receive their freshly computed DDA result and set
     * {@link #ddaCacheOverflowed} so {@link #maintainDdaCacheForFrame} reclaims expired entries
     * once the tick or quantized camera advances.
     */
    static void recordDdaCacheEntry(int entityId, long cached, long packed, long gameTick) {
        if ((cached & 1L) != 0L || ddaCache.size() < MAX_DDA_CACHE_SIZE) {
            ddaCache.put(entityId, packed);
            if (gameTick > lastDdaWriteTick) {
                lastDdaWriteTick = gameTick;
            }
        } else {
            ddaCacheOverflowed = true;
        }
    }

    /**
     * Reclaims expired or wrong-camera entries at most once per {@code (gameTick, camHash)} when
     * {@link #ddaCache} is saturated and has turned away a newcomer, avoiding both the full-clear
     * cliff at {@code MAX_DDA_CACHE_SIZE + 1} and permanent starvation of newcomers after churn.
     */
    static void maintainDdaCacheForFrame(long gameTick, int camHash) {
        int size = ddaCache.size();
        if (size > MAX_DDA_CACHE_SIZE) {
            clearDdaCache();
            lastDdaClearTick = gameTick;
            lastDdaClearCamHash = camHash;
            return;
        }
        if (size < MAX_DDA_CACHE_SIZE || !ddaCacheOverflowed) {
            return;
        }
        if (gameTick == lastDdaPruneTick && camHash == lastDdaPruneCamHash) {
            return;
        }
        lastDdaPruneTick = gameTick;
        lastDdaPruneCamHash = camHash;
        ddaCacheOverflowed = false;
        if (camHash == lastDdaClearCamHash
            && gameTick >= lastDdaClearTick
            && (gameTick - lastDdaClearTick) <= DDA_CACHE_TTL_TICKS) {
            return;
        }
        if (lastDdaWriteTick != Long.MIN_VALUE
            && gameTick >= lastDdaWriteTick
            && (gameTick - lastDdaWriteTick) > DDA_CACHE_TTL_TICKS) {
            clearDdaCache();
            lastDdaClearTick = gameTick;
            lastDdaClearCamHash = camHash;
            return;
        }
        long tick20 = gameTick & 0xFFFFFL;
        var it = ddaCache.int2LongEntrySet().fastIterator();
        while (it.hasNext()) {
            long v = it.next().getLongValue();
            int cCam = (int) ((v >>> 22) & 0xFFFFFL);
            long cTick = (v >>> 2) & 0xFFFFFL;
            if (cCam != camHash || ((tick20 - cTick) & 0xFFFFFL) > DDA_CACHE_TTL_TICKS) {
                it.remove();
            }
        }
    }

    /** Returns the cumulative number of 3D DDA rays cast (for diagnostics and tests). */
    static long ddaRaysCast() {
        return ddaRaysCast;
    }

    /** Returns the sample count along one inflated AABB axis for spacing {@code <= DDA_SAMPLE_STEP}. */
    static int ddaAxisSamples(double span) {
        if (!Double.isFinite(span) || span <= 0.0) {
            return 2;
        }
        if (span > DDA_MAX_AABB_EXTENT + 2.0 * DDA_INFLATE + 1.0e-9) {
            return MAX_DDA_FACE_SAMPLES + 1;
        }
        return Math.max(2, (int) Math.ceil(span / DDA_SAMPLE_STEP) + 1);
    }

    /**
     * Returns the total grid sample count across the (at most 3) camera-facing faces of the
     * inflated AABB {@code [x0, x1] x [y0, y1] x [z0, z1]} at spacing {@code <= DDA_SAMPLE_STEP}.
     * Returns {@code 0} when the camera is inside the inflated box.
     */
    static long ddaFaceSampleCount(
        double camX, double camY, double camZ,
        double x0, double y0, double z0,
        double x1, double y1, double z1
    ) {
        boolean fx = camX < x0 || camX > x1;
        boolean fy = camY < y0 || camY > y1;
        boolean fz = camZ < z0 || camZ > z1;
        if (!fx && !fy && !fz) {
            return 0L;
        }
        int nx = ddaAxisSamples(x1 - x0);
        int ny = ddaAxisSamples(y1 - y0);
        int nz = ddaAxisSamples(z1 - z0);
        long total = 0L;
        if (fx) total += (long) ny * nz;
        if (fy) total += (long) nx * nz;
        if (fz) total += (long) nx * ny;
        return total;
    }

    /**
     * Casts conservative Amanatides-Woo 3D DDA rays from the camera eye to the slightly-inflated
     * (+0.15) AABB. Small entities ({@code <= 1 x 2 x 1}) test the 15-point set (center, 8 corners,
     * 6 face centers). Larger entities also sample each camera-facing face on a uniform grid with
     * spacing {@code <= DDA_SAMPLE_STEP} ({@code 0.9} blocks, strictly under 1 block so a 1-block
     * window cannot fall between adjacent rays), failing open (visible) with zero rays when the
     * face-grid sample count exceeds {@link #MAX_DDA_FACE_SAMPLES}. Returns {@code true} immediately
     * on the first unobstructed ray. Zero heap allocations.
     */
    private static boolean isAabbVisibleDda(
        ClientLevel level,
        double camX,
        double camY,
        double camZ,
        AABB bb,
        double extX,
        double extY,
        double extZ
    ) {
        return isAabbVisibleDda(
            level.getChunkSource(), cachedMinSectionY, cachedSectionsCount,
            camX, camY, camZ, bb, extX, extY, extZ
        );
    }

    static boolean isAabbVisibleDda(
        ClientChunkCache chunks,
        int minSy,
        int secCount,
        double camX,
        double camY,
        double camZ,
        AABB bb,
        double extX,
        double extY,
        double extZ
    ) {
        if (!Double.isFinite(extX) || !Double.isFinite(extY) || !Double.isFinite(extZ)
            || !Double.isFinite(camX) || !Double.isFinite(camY) || !Double.isFinite(camZ)
            || extX < 0.0 || extY < 0.0 || extZ < 0.0
            || extX > DDA_MAX_AABB_EXTENT || extY > DDA_MAX_AABB_EXTENT || extZ > DDA_MAX_AABB_EXTENT) {
            return true;
        }

        double x0 = bb.minX - DDA_INFLATE;
        double y0 = bb.minY - DDA_INFLATE;
        double z0 = bb.minZ - DDA_INFLATE;
        double x1 = bb.maxX + DDA_INFLATE;
        double y1 = bb.maxY + DDA_INFLATE;
        double z1 = bb.maxZ + DDA_INFLATE;

        boolean faceX0 = camX < x0;
        boolean faceX1 = camX > x1;
        boolean faceY0 = camY < y0;
        boolean faceY1 = camY > y1;
        boolean faceZ0 = camZ < z0;
        boolean faceZ1 = camZ > z1;
        if (!faceX0 && !faceX1 && !faceY0 && !faceY1 && !faceZ0 && !faceZ1) {
            return true; // Camera inside inflated AABB: visible.
        }

        boolean needDense = extX > DDA_FAST_EXTENT_XZ || extY > DDA_FAST_EXTENT_Y || extZ > DDA_FAST_EXTENT_XZ;
        int nx = 0;
        int ny = 0;
        int nz = 0;
        if (needDense) {
            nx = ddaAxisSamples(x1 - x0);
            ny = ddaAxisSamples(y1 - y0);
            nz = ddaAxisSamples(z1 - z0);
            long total = 0L;
            if (faceX0 || faceX1) total += (long) ny * nz;
            if (faceY0 || faceY1) total += (long) nx * nz;
            if (faceZ0 || faceZ1) total += (long) nx * ny;
            if (total > MAX_DDA_FACE_SAMPLES) {
                return true; // Oversized hitbox: fail open without casting rays.
            }
        }

        double xm = 0.5 * (x0 + x1);
        double ym = 0.5 * (y0 + y1);
        double zm = 0.5 * (z0 + z1);

        // 1. Center (fastest hit for visible entities).
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, xm, ym, zm)) return true;
        // 2. Top face center + 4 top corners (usually first visible over hills/terrain).
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, xm, y1, zm)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x0, y1, z0)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x1, y1, z0)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x0, y1, z1)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x1, y1, z1)) return true;
        // 3. Remaining 5 face centers.
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x0, ym, zm)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x1, ym, zm)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, xm, ym, z0)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, xm, ym, z1)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, xm, y0, zm)) return true;
        // 4. 4 bottom corners.
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x0, y0, z0)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x1, y0, z0)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x0, y0, z1)) return true;
        if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x1, y0, z1)) return true;

        // 5. For entities larger than 1x2x1, sample every camera-facing face at <= 0.9-block spacing
        //    (skipping the 4 corners already tested above) so 1-block openings between occluders
        //    cannot falsely hide a visible mob (e.g. a 4x4x4 ghast behind a 1-block pillar, #2059).
        if (needDense) {
            if (faceZ0 || faceZ1) {
                double fz = faceZ0 ? z0 : z1;
                if (isFaceZVisibleDda(chunks, minSy, secCount, camX, camY, camZ, x0, x1, nx, y0, y1, ny, fz)) {
                    return true;
                }
            }
            if (faceX0 || faceX1) {
                double fx = faceX0 ? x0 : x1;
                if (isFaceXVisibleDda(chunks, minSy, secCount, camX, camY, camZ, fx, y0, y1, ny, z0, z1, nz)) {
                    return true;
                }
            }
            if (faceY0 || faceY1) {
                double fy = faceY0 ? y0 : y1;
                if (isFaceYVisibleDda(chunks, minSy, secCount, camX, camY, camZ, x0, x1, nx, fy, z0, z1, nz)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isFaceZVisibleDda(
        ClientChunkCache chunks, int minSy, int secCount,
        double camX, double camY, double camZ,
        double x0, double x1, int nx,
        double y0, double y1, int ny,
        double fz
    ) {
        double dx = (x1 - x0) / (nx - 1);
        double dy = (y1 - y0) / (ny - 1);
        for (int iy = 0; iy < ny; iy++) {
            double y = (iy == ny - 1) ? y1 : (y0 + iy * dy);
            boolean yEdge = (iy == 0 || iy == ny - 1);
            for (int ix = 0; ix < nx; ix++) {
                if (yEdge && (ix == 0 || ix == nx - 1)) continue;
                double x = (ix == nx - 1) ? x1 : (x0 + ix * dx);
                if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x, y, fz)) return true;
            }
        }
        return false;
    }

    private static boolean isFaceXVisibleDda(
        ClientChunkCache chunks, int minSy, int secCount,
        double camX, double camY, double camZ,
        double fx,
        double y0, double y1, int ny,
        double z0, double z1, int nz
    ) {
        double dy = (y1 - y0) / (ny - 1);
        double dz = (z1 - z0) / (nz - 1);
        for (int iy = 0; iy < ny; iy++) {
            double y = (iy == ny - 1) ? y1 : (y0 + iy * dy);
            boolean yEdge = (iy == 0 || iy == ny - 1);
            for (int iz = 0; iz < nz; iz++) {
                if (yEdge && (iz == 0 || iz == nz - 1)) continue;
                double z = (iz == nz - 1) ? z1 : (z0 + iz * dz);
                if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, fx, y, z)) return true;
            }
        }
        return false;
    }

    private static boolean isFaceYVisibleDda(
        ClientChunkCache chunks, int minSy, int secCount,
        double camX, double camY, double camZ,
        double x0, double x1, int nx,
        double fy,
        double z0, double z1, int nz
    ) {
        double dx = (x1 - x0) / (nx - 1);
        double dz = (z1 - z0) / (nz - 1);
        for (int iz = 0; iz < nz; iz++) {
            double z = (iz == nz - 1) ? z1 : (z0 + iz * dz);
            boolean zEdge = (iz == 0 || iz == nz - 1);
            for (int ix = 0; ix < nx; ix++) {
                if (zEdge && (ix == 0 || ix == nx - 1)) continue;
                double x = (ix == nx - 1) ? x1 : (x0 + ix * dx);
                if (isRayClear(chunks, minSy, secCount, camX, camY, camZ, x, fy, z)) return true;
            }
        }
        return false;
    }

    /**
     * Returns {@code true} if the segment from {@code (x0,y0,z0)} to {@code (x1,y1,z1)} is
     * unobstructed (or encounters any unloaded chunk/section, failing open). Stops strictly before
     * testing the target voxel so the {@code +0.15} inflation shell dipping into a supporting floor
     * or adjacent 1-block wall never falsely occludes a visible entity.
     */
    static boolean isRayClear(
        ClientChunkCache chunks,
        int minSy,
        int secCount,
        double x0,
        double y0,
        double z0,
        double x1,
        double y1,
        double z1
    ) {
        ddaRaysCast++;
        int x = Mth.floor(x0);
        int y = Mth.floor(y0);
        int z = Mth.floor(z0);
        int endX = Mth.floor(x1);
        int endY = Mth.floor(y1);
        int endZ = Mth.floor(z1);
        if (x == endX && y == endY && z == endZ) {
            return true;
        }

        double dx = x1 - x0;
        double dy = y1 - y0;
        double dz = z1 - z0;

        int stepX = dx > 0.0 ? 1 : (dx < 0.0 ? -1 : 0);
        int stepY = dy > 0.0 ? 1 : (dy < 0.0 ? -1 : 0);
        int stepZ = dz > 0.0 ? 1 : (dz < 0.0 ? -1 : 0);

        double tDeltaX = stepX != 0 ? Math.abs(1.0 / dx) : Double.POSITIVE_INFINITY;
        double tDeltaY = stepY != 0 ? Math.abs(1.0 / dy) : Double.POSITIVE_INFINITY;
        double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dz) : Double.POSITIVE_INFINITY;

        double tMaxX = stepX > 0 ? (x + 1.0 - x0) * tDeltaX
            : (stepX < 0 ? (x0 - x) * tDeltaX : Double.POSITIVE_INFINITY);
        double tMaxY = stepY > 0 ? (y + 1.0 - y0) * tDeltaY
            : (stepY < 0 ? (y0 - y) * tDeltaY : Double.POSITIVE_INFINITY);
        double tMaxZ = stepZ > 0 ? (z + 1.0 - z0) * tDeltaZ
            : (stepZ < 0 ? (z0 - z) * tDeltaZ : Double.POSITIVE_INFINITY);
        final int startX = x;
        final int startY = y;
        final int startZ = z;
        final double tMaxX0 = tMaxX;
        final double tMaxY0 = tMaxY;
        final double tMaxZ0 = tMaxZ;
        boolean skipped = false;

        int lastCx = Integer.MIN_VALUE;
        int lastCz = Integer.MIN_VALUE;
        int lastSy = Integer.MIN_VALUE;
        LevelChunkSection[] lastSections = null;
        LevelChunkSection lastSection = null;
        boolean lastSectionAir = true;

        for (int step = 0; step < MAX_DDA_STEPS; step++) {
            if (skipped) {
                // After an empty-section jump, tMax* is within ~MAX_DDA_STEPS * ulp (~5e-14 rel)
                // of the single-voxel repeated-addition sequence. Resync to exact accumulated
                // values only when two axes are near a tie or tMin is near 1.0 so corner/edge
                // crossings match the single-voxel DDA bit-for-bit without slowing clear rays.
                double tMin = Math.min(tMaxX, Math.min(tMaxY, tMaxZ));
                double lim = tMin * (1.0 + AIR_SKIP_TIE_TOL);
                int near = (tMaxX <= lim ? 1 : 0) + (tMaxY <= lim ? 1 : 0) + (tMaxZ <= lim ? 1 : 0);
                if (near >= 2 || Math.abs(tMin - 1.0) <= AIR_SKIP_TIE_TOL) {
                    if (stepX != 0) tMaxX = accumulateTMax(tMaxX0, tDeltaX, stepX > 0 ? (x - startX) : (startX - x));
                    if (stepY != 0) tMaxY = accumulateTMax(tMaxY0, tDeltaY, stepY > 0 ? (y - startY) : (startY - y));
                    if (stepZ != 0) tMaxZ = accumulateTMax(tMaxZ0, tDeltaZ, stepZ > 0 ? (z - startZ) : (startZ - z));
                    skipped = false;
                }
            }
            double tNext;
            if (tMaxX < tMaxY) {
                if (tMaxX < tMaxZ) {
                    tNext = tMaxX;
                    x += stepX;
                    tMaxX += tDeltaX;
                } else {
                    tNext = tMaxZ;
                    z += stepZ;
                    tMaxZ += tDeltaZ;
                }
            } else {
                if (tMaxY < tMaxZ) {
                    tNext = tMaxY;
                    y += stepY;
                    tMaxY += tDeltaY;
                } else {
                    tNext = tMaxZ;
                    z += stepZ;
                    tMaxZ += tDeltaZ;
                }
            }
            if (tNext >= 1.0 || (x == endX && y == endY && z == endZ)) {
                return true;
            }

            int cx = x >> 4;
            int cz = z >> 4;
            if (cx != lastCx || cz != lastCz) {
                LevelChunk chunk = chunks.getChunk(cx, cz, ChunkStatus.FULL, false);
                if (chunk == null || chunk.isEmpty()) {
                    return true; // Unloaded chunk: fail open.
                }
                lastSections = chunk.getSections();
                lastCx = cx;
                lastCz = cz;
                lastSy = Integer.MIN_VALUE;
            }
            int sy = y >> 4;
            if (sy != lastSy) {
                lastSy = sy;
                int sIdx = sy - minSy;
                if (sIdx < 0 || sIdx >= secCount || sIdx >= lastSections.length) {
                    lastSection = null;
                    lastSectionAir = true; // Outside build height is open air.
                } else {
                    lastSection = lastSections[sIdx];
                    if (lastSection == null) {
                        return true; // Missing section: fail open.
                    }
                    lastSectionAir = lastSection.hasOnlyAir();
                }
            }
            if (!lastSectionAir) {
                BlockState state = lastSection.getBlockState(x & 15, y & 15, z & 15);
                if (state.canOcclude() && state.isSolidRender()) {
                    return false;
                }
            } else {
                // Proven-empty 16x16x16 section: jump to the last voxel strictly before the
                // section exit (and before t = 1.0), leaving the boundary crossing and any
                // near-tie to the regular single-voxel DDA step (with exact tMax resync).
                int remX = stepX > 0 ? (15 - (x & 15)) : (stepX < 0 ? (x & 15) : 0);
                int remY = stepY > 0 ? (15 - (y & 15)) : (stepY < 0 ? (y & 15) : 0);
                int remZ = stepZ > 0 ? (15 - (z & 15)) : (stepZ < 0 ? (z & 15) : 0);
                double tExitX = stepX != 0 ? tMaxX + remX * tDeltaX : Double.POSITIVE_INFINITY;
                double tExitY = stepY != 0 ? tMaxY + remY * tDeltaY : Double.POSITIVE_INFINITY;
                double tExitZ = stepZ != 0 ? tMaxZ + remZ * tDeltaZ : Double.POSITIVE_INFINITY;
                double tExit = Math.min(tExitX, Math.min(tExitY, tExitZ));
                if ((endX >> 4) == cx && (endY >> 4) == sy && (endZ >> 4) == cz
                    && tExit > 1.0 + AIR_SKIP_TIE_TOL) {
                    return true;
                }
                double tLimit = Math.min(tExit, 1.0) * (1.0 - AIR_SKIP_TIE_TOL);
                int kx = airSkipAxis(remX, tMaxX, tDeltaX, tLimit);
                int ky = airSkipAxis(remY, tMaxY, tDeltaY, tLimit);
                int kz = airSkipAxis(remZ, tMaxZ, tDeltaZ, tLimit);
                int skip = kx + ky + kz;
                if (skip > 0) {
                    if (step + skip >= MAX_DDA_STEPS) {
                        return true; // Step cap reached inside proven-empty air: fail open.
                    }
                    if (kx > 0) {
                        x += stepX > 0 ? kx : -kx;
                        tMaxX = (stepX > 0 ? (x + 1.0 - x0) : (x0 - x)) * tDeltaX;
                    }
                    if (ky > 0) {
                        y += stepY > 0 ? ky : -ky;
                        tMaxY = (stepY > 0 ? (y + 1.0 - y0) : (y0 - y)) * tDeltaY;
                    }
                    if (kz > 0) {
                        z += stepZ > 0 ? kz : -kz;
                        tMaxZ = (stepZ > 0 ? (z + 1.0 - z0) : (z0 - z)) * tDeltaZ;
                    }
                    if (x == endX && y == endY && z == endZ) {
                        return true;
                    }
                    skipped = true;
                    step += skip;
                }
            }
        }
        return true; // Step cap reached: fail open.
    }

    /**
     * Relative tolerance covering worst-case drift between {@code (x - x0) * tDelta} and up to
     * {@link #MAX_DDA_STEPS} repeated {@code tMax += tDelta} additions (~4.4e-14 relative).
     */
    private static final double AIR_SKIP_TIE_TOL = 1.0e-11;

    /** Replays exact single-voxel {@code tMax += tDelta} accumulation for {@code steps} advances. */
    private static double accumulateTMax(double t0, double tDelta, int steps) {
        double t = t0;
        for (int i = 0; i < steps; i++) {
            t += tDelta;
        }
        return t;
    }

    /** Returns how many steps in {@code [0, rem]} cross strictly before {@code tLimit}. */
    private static int airSkipAxis(int rem, double tMax, double tDelta, double tLimit) {
        if (rem <= 0 || !(tMax < tLimit) || !(tDelta > 0.0) || !Double.isFinite(tDelta)) {
            return 0;
        }
        double span = (tLimit - tMax) / tDelta;
        if (span >= rem - 1) {
            return rem;
        }
        return (int) span + 1;
    }

    private static boolean isCameraVoxelOpaque(ClientLevel level, int x, int y, int z) {
        int sIdx = (y >> 4) - cachedMinSectionY;
        if (sIdx < 0 || sIdx >= cachedSectionsCount) {
            return false;
        }
        LevelChunk chunk = level.getChunkSource().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false);
        if (chunk == null || chunk.isEmpty()) {
            return true; // Fail open while camera chunk is unloaded.
        }
        LevelChunkSection sec = chunk.getSection(sIdx);
        if (sec == null) {
            return true;
        }
        if (sec.hasOnlyAir()) {
            return false;
        }
        BlockState state = sec.getBlockState(x & 15, y & 15, z & 15);
        return state.canOcclude() && state.isSolidRender();
    }

    /**
     * Hooked at {@code LevelExtractor.extractVisibleBlockEntities} head (veto).
     * Iterates only visible sections known to contain renderable block entities and performs a
     * conservative per-BE frustum test for non-offscreen block-entity renderers.
     */
    public static boolean extractVisibleBlockEntities(
        Minecraft mc,
        ClientLevel level,
        LevelRenderer levelRenderer,
        Camera camera,
        float partialTick,
        LevelRenderState levelRenderState
    ) {
        if (!isBeCullActive() || mc == null || level == null || levelRenderer == null || camera == null) {
            return false;
        }
        if (level != lastLevel) {
            resetForLevel(level);
        }
        ObjectArrayList<SectionRenderDispatcher.RenderSection> allVis = levelRenderer.visibleSections();
        if (!visibleSetInitialized || allVis != lastVisibleSectionsRef || allVis.size() != lastVisibleCount) {
            rebuildVisibleSections(level, levelRenderer);
        } else if (lastBeMeshEpoch != BE_MESH_EPOCH.get()) {
            rebuildBeSectionsOnly(allVis);
        }

        int beSecCount = visibleSectionsWithBe.size();
        int skipped = allVis.size() - beSecCount;
        if (skipped > 0) {
            beSectionsSkipped += skipped;
        }
        beSectionsVisited += beSecCount;

        BlockEntityRenderDispatcher berd = levelRenderer.blockEntityRenderDispatcher();
        List<BlockEntityRenderState> out = levelRenderState.blockEntityRenderStates;

        if (beSecCount > 0) {
            Vec3 camPos = camera.position();
            double camX = camPos.x();
            double camY = camPos.y();
            double camZ = camPos.z();
            long fadeMs = Util.toMillis(mc.options.chunkSectionFadeInTime().get());
            long nowMs = Util.getMillis();
            Long2ObjectMap<SortedSet<BlockDestructionProgress>> destruction = level.destructionProgress();
            boolean hasDestruction = destruction != null && !destruction.isEmpty();
            Frustum frustum = currentFrameFrustum;
            boolean hasBannerCull = Mc264BannerCloth.hasCullEntries();
            boolean hasBePoseCull = Mc264BlockEntityPose.hasCullEntries();
            int bePoseDim = hasBePoseCull ? Mc264Adapter.dimensionId(level) : 0;

            for (int i = 0; i < beSecCount; i++) {
                SectionRenderDispatcher.RenderSection sec = visibleSectionsWithBe.get(i);
                SectionMesh mesh = sec.getSectionMesh();
                if (mesh == null) {
                    continue;
                }
                List<BlockEntity> bes = mesh.getRenderableBlockEntities();
                if (bes.isEmpty() || sec.getVisibility(nowMs, fadeMs) < CHUNK_VISIBILITY_THRESHOLD) {
                    continue;
                }
                int beCount = bes.size();
                for (int j = 0; j < beCount; j++) {
                    BlockEntity be = bes.get(j);
                    BlockPos pos = be.getBlockPos();
                    if (frustum != null && MH_FRUSTUM_CUBE != null) {
                        BlockEntityRenderer<BlockEntity, ?> ber = berd.getRenderer(be);
                        if (ber == null) {
                            continue;
                        }
                        if (!ber.shouldRenderOffScreen()) {
                            int bx = pos.getX();
                            int by = pos.getY();
                            int bz = pos.getZ();
                            double pad = (hasBannerCull && be instanceof BannerBlockEntity)
                                ? Mc264BannerCloth.cullMargin(bx, by, bz)
                                : 0.0;
                            if (hasBePoseCull) {
                                pad += Mc264BlockEntityPose.cullMargin(bePoseDim, bx, by, bz);
                            }
                            if (!isBoxInFrustum(frustum, bx - 1.0 - pad, by - 1.0 - pad, bz - 1.0 - pad,
                                    bx + 2.0 + pad, by + 2.5 + pad, bz + 2.0 + pad)) {
                                beCulledFrustum++;
                                continue;
                            }
                        }
                    }
                    ModelFeatureRenderer.CrumblingOverlay crumbling = null;
                    if (hasDestruction) {
                        SortedSet<BlockDestructionProgress> set = destruction.get(pos.asLong());
                        if (set != null && !set.isEmpty()) {
                            PoseStack ps = crumblingPoseStack;
                            if (ps == null) {
                                ps = new PoseStack();
                                crumblingPoseStack = ps;
                            }
                            ps.pushPose();
                            ps.translate(pos.getX() - camX, pos.getY() - camY, pos.getZ() - camZ);
                            crumbling = new ModelFeatureRenderer.CrumblingOverlay(set.last().getProgress(), ps.last());
                            ps.popPose();
                        }
                    }
                    BlockEntityRenderState state = berd.tryExtractRenderState(be, partialTick, crumbling, false);
                    if (state != null) {
                        out.add(state);
                        beExtracted++;
                    }
                }
            }
        }

        Set<BlockEntity> globals = level.getGloballyRenderedBlockEntities();
        if (!globals.isEmpty()) {
            Iterator<BlockEntity> it = globals.iterator();
            while (it.hasNext()) {
                BlockEntity be = it.next();
                if (be.isRemoved()) {
                    it.remove();
                    continue;
                }
                BlockEntityRenderState state = berd.tryExtractRenderState(be, partialTick, null, true);
                if (state != null) {
                    out.add(state);
                    beExtracted++;
                }
            }
        }
        return true;
    }

    /**
     * Hooked at {@code ModelPart.translateAndRotate} head (veto).
     * Eliminates per-call {@code new Quaternionf()} allocation and skips zero translations.
     */
    public static boolean translateAndRotate(ModelPart part, PoseStack poseStack) {
        if (!isFastModelActive()) {
            return false;
        }
        float x = part.x;
        float y = part.y;
        float z = part.z;
        if (x != 0.0f || y != 0.0f || z != 0.0f) {
            poseStack.translate(x * INV_16, y * INV_16, z * INV_16);
        }
        float xr = part.xRot;
        float yr = part.yRot;
        float zr = part.zRot;
        if (xr != 0.0f || yr != 0.0f || zr != 0.0f) {
            Quaternionf q = Thread.currentThread() == renderThread ? RENDER_QUAT : TL_QUAT.get();
            q.rotationZYX(zr, yr, xr);
            poseStack.rotate(q);
        }
        float xs = part.xScale;
        float ys = part.yScale;
        float zs = part.zScale;
        if (xs != 1.0f || ys != 1.0f || zs != 1.0f) {
            poseStack.scale(xs, ys, zs);
        }
        fastTransforms++;
        return true;
    }

    /**
     * Hooked at {@code ModelPart.compile} head (veto).
     * Hoists matrix extraction and, for compatible {@link BufferBuilder} targets using
     * {@link DefaultVertexFormat#ENTITY}, reserves all vertices across all plain cubes in the
     * part in a single contiguous bulk reservation.
     */
    public static boolean compilePart(
        List<ModelPart.Cube> cubes,
        PoseStack.Pose pose,
        VertexConsumer consumer,
        int lightCoords,
        int overlayCoords,
        int color
    ) {
        if (!isFastModelActive() || cubes == null || pose == null || consumer == null) {
            return false;
        }
        int cubeCount = cubes.size();
        if (cubeCount == 0) {
            return true;
        }
        if (cubeCount == 1) {
            ModelPart.Cube cube = cubes.get(0);
            if (cube == null || cube.getClass() != ModelPart.Cube.class) {
                return false;
            }
            return compileCubeInternal(cube, pose, consumer, lightCoords, overlayCoords, color);
        }
        if (!(cubes instanceof RandomAccess)) {
            return false;
        }
        boolean tryBulk = isFastEntityBulkActive();
        if (tryBulk
            && consumer.getClass() == BufferBuilder.class
            && consumer instanceof MarrowBufferBuilderAccess acc
            && isEntityFastLayoutOk()) {
            long totalVertsLong = 0L;
            for (int c = 0; c < cubeCount; c++) {
                ModelPart.Cube cube = cubes.get(c);
                if (cube == null || cube.getClass() != ModelPart.Cube.class) {
                    return false;
                }
                ModelPart.Polygon[] polygons = cube.polygons;
                if (polygons == null) {
                    return false;
                }
                for (int i = 0, pn = polygons.length; i < pn; i++) {
                    ModelPart.Polygon poly = polygons[i];
                    if (poly == null) {
                        return false;
                    }
                    ModelPart.Vertex[] verts = poly.vertices();
                    if (verts == null) {
                        return false;
                    }
                    totalVertsLong += verts.length;
                }
            }
            if (totalVertsLong == 0L) {
                fastCubesCompiled += cubeCount;
                return true;
            }
            if (totalVertsLong <= MAX_BUFFER_BUILDER_VERTICES) {
                long ptr = acc.marrow$reserveBulkVertices(
                    DefaultVertexFormat.ENTITY, ENTITY_VERTEX_SIZE, (int) totalVertsLong);
                if (ptr != 0L) {
                    emitCubesDirect(ptr, cubes, cubeCount, pose, lightCoords, overlayCoords, color);
                    fastCubesCompiled += cubeCount;
                    fastCubesBulk += cubeCount;
                    fastPartsBulk++;
                    fastEntityVertsBulk += totalVertsLong;
                    return true;
                }
            }
            fastEntityBulkFallbacks++;
        } else {
            for (int c = 0; c < cubeCount; c++) {
                ModelPart.Cube cube = cubes.get(c);
                if (cube == null || cube.getClass() != ModelPart.Cube.class || cube.polygons == null) {
                    return false;
                }
            }
            if (tryBulk) {
                fastEntityBulkFallbacks++;
            }
        }
        emitCubesConsumer(cubes, cubeCount, pose, consumer, lightCoords, overlayCoords, color);
        fastCubesCompiled += cubeCount;
        return true;
    }

    /**
     * Hooked at {@code ModelPart$Cube.compile} head (veto).
     * Replaces per-cube {@code new Vector3f()} and repeated JOML method calls with inline float
     * math, and emits 36-byte {@link DefaultVertexFormat#ENTITY} vertices via a single bulk native
     * reservation when writing directly to {@link BufferBuilder}.
     */
    public static boolean compileCube(
        ModelPart.Cube cube,
        PoseStack.Pose pose,
        VertexConsumer consumer,
        int lightCoords,
        int overlayCoords,
        int color
    ) {
        if (!isFastModelActive() || cube == null || pose == null || consumer == null) {
            return false;
        }
        return compileCubeInternal(cube, pose, consumer, lightCoords, overlayCoords, color);
    }

    private static boolean compileCubeInternal(
        ModelPart.Cube cube,
        PoseStack.Pose pose,
        VertexConsumer consumer,
        int lightCoords,
        int overlayCoords,
        int color
    ) {
        ModelPart.Polygon[] polygons = cube.polygons;
        if (polygons == null) {
            return false;
        }
        int polyCount = polygons.length;
        if (polyCount == 0) {
            return true;
        }
        if (isFastEntityBulkActive()) {
            if (consumer.getClass() == BufferBuilder.class
                && consumer instanceof MarrowBufferBuilderAccess acc
                && isEntityFastLayoutOk()) {
                long totalVertsLong = 0L;
                for (int i = 0; i < polyCount; i++) {
                    ModelPart.Polygon poly = polygons[i];
                    if (poly == null) {
                        return false;
                    }
                    ModelPart.Vertex[] verts = poly.vertices();
                    if (verts == null) {
                        return false;
                    }
                    totalVertsLong += verts.length;
                }
                if (totalVertsLong == 0L) {
                    fastCubesCompiled++;
                    return true;
                }
                if (totalVertsLong <= MAX_BUFFER_BUILDER_VERTICES) {
                    long ptr = acc.marrow$reserveBulkVertices(
                        DefaultVertexFormat.ENTITY, ENTITY_VERTEX_SIZE, (int) totalVertsLong);
                    if (ptr != 0L) {
                        emitCubeDirect(ptr, polygons, polyCount, pose, lightCoords, overlayCoords, color);
                        fastCubesCompiled++;
                        fastCubesBulk++;
                        fastEntityVertsBulk += totalVertsLong;
                        return true;
                    }
                }
            }
            fastEntityBulkFallbacks++;
        }
        emitPolygonsConsumer(polygons, polyCount, pose, consumer, lightCoords, overlayCoords, color);
        fastCubesCompiled++;
        return true;
    }

    /**
     * Test seam exercising the exact single-cube reservation + direct native writer against any
     * {@link MarrowBufferBuilderAccess} (used by slim-CP parity tests where {@link BufferBuilder}
     * cannot be instantiated).
     */
    static boolean tryCompileCubeBulk(
        ModelPart.Cube cube,
        PoseStack.Pose pose,
        MarrowBufferBuilderAccess acc,
        int lightCoords,
        int overlayCoords,
        int color
    ) {
        if (!isFastEntityBulkActive() || cube == null || pose == null || acc == null || !isEntityFastLayoutOk()) {
            return false;
        }
        ModelPart.Polygon[] polygons = cube.polygons;
        if (polygons == null) {
            return false;
        }
        int polyCount = polygons.length;
        if (polyCount == 0) {
            return true;
        }
        long totalVertsLong = 0L;
        for (int i = 0; i < polyCount; i++) {
            ModelPart.Polygon poly = polygons[i];
            if (poly == null || poly.vertices() == null) {
                return false;
            }
            totalVertsLong += poly.vertices().length;
        }
        if (totalVertsLong == 0L) {
            fastCubesCompiled++;
            return true;
        }
        if (totalVertsLong > MAX_BUFFER_BUILDER_VERTICES) {
            fastEntityBulkFallbacks++;
            return false;
        }
        long ptr = acc.marrow$reserveBulkVertices(
            DefaultVertexFormat.ENTITY, ENTITY_VERTEX_SIZE, (int) totalVertsLong);
        if (ptr == 0L) {
            fastEntityBulkFallbacks++;
            return false;
        }
        emitCubeDirect(ptr, polygons, polyCount, pose, lightCoords, overlayCoords, color);
        fastCubesCompiled++;
        fastCubesBulk++;
        fastEntityVertsBulk += totalVertsLong;
        return true;
    }

    /**
     * Test seam exercising the exact multi-cube part reservation + direct native writer against
     * any {@link MarrowBufferBuilderAccess}.
     */
    static boolean tryCompilePartBulk(
        List<ModelPart.Cube> cubes,
        PoseStack.Pose pose,
        MarrowBufferBuilderAccess acc,
        int lightCoords,
        int overlayCoords,
        int color
    ) {
        if (!isFastEntityBulkActive() || cubes == null || pose == null || acc == null || !isEntityFastLayoutOk()) {
            return false;
        }
        int cubeCount = cubes.size();
        if (cubeCount == 0) {
            return true;
        }
        if (cubeCount == 1) {
            ModelPart.Cube cube = cubes.get(0);
            if (cube == null || cube.getClass() != ModelPart.Cube.class) {
                return false;
            }
            return tryCompileCubeBulk(cube, pose, acc, lightCoords, overlayCoords, color);
        }
        if (!(cubes instanceof RandomAccess)) {
            return false;
        }
        long totalVertsLong = 0L;
        for (int c = 0; c < cubeCount; c++) {
            ModelPart.Cube cube = cubes.get(c);
            if (cube == null || cube.getClass() != ModelPart.Cube.class || cube.polygons == null) {
                return false;
            }
            ModelPart.Polygon[] polygons = cube.polygons;
            for (int i = 0, pn = polygons.length; i < pn; i++) {
                ModelPart.Polygon poly = polygons[i];
                if (poly == null || poly.vertices() == null) {
                    return false;
                }
                totalVertsLong += poly.vertices().length;
            }
        }
        if (totalVertsLong == 0L) {
            fastCubesCompiled += cubeCount;
            return true;
        }
        if (totalVertsLong > MAX_BUFFER_BUILDER_VERTICES) {
            fastEntityBulkFallbacks++;
            return false;
        }
        long ptr = acc.marrow$reserveBulkVertices(
            DefaultVertexFormat.ENTITY, ENTITY_VERTEX_SIZE, (int) totalVertsLong);
        if (ptr == 0L) {
            fastEntityBulkFallbacks++;
            return false;
        }
        emitCubesDirect(ptr, cubes, cubeCount, pose, lightCoords, overlayCoords, color);
        fastCubesCompiled += cubeCount;
        fastCubesBulk += cubeCount;
        fastPartsBulk++;
        fastEntityVertsBulk += totalVertsLong;
        return true;
    }

    private static void emitCubeDirect(
        long ptr,
        ModelPart.Polygon[] polygons,
        int polyCount,
        PoseStack.Pose pose,
        int lightCoords,
        int overlayCoords,
        int color
    ) {
        Matrix4f m = pose.pose();
        float m00 = m.m00();
        float m01 = m.m01();
        float m02 = m.m02();
        float m10 = m.m10();
        float m11 = m.m11();
        float m12 = m.m12();
        float m20 = m.m20();
        float m21 = m.m21();
        float m22 = m.m22();
        float m30 = m.m30();
        float m31 = m.m31();
        float m32 = m.m32();

        Matrix3f nm = pose.normal();
        float n00 = nm.m00();
        float n01 = nm.m01();
        float n02 = nm.m02();
        float n10 = nm.m10();
        float n11 = nm.m11();
        float n12 = nm.m12();
        float n20 = nm.m20();
        float n21 = nm.m21();
        float n22 = nm.m22();
        boolean trusted = VH_POSE_TRUSTED_NORMALS != null && (boolean) VH_POSE_TRUSTED_NORMALS.get(pose);
        int abgr = toAbgr(color);
        long overlayLight = (overlayCoords & 0xFFFFFFFFL) | ((long) lightCoords << 32);

        for (int i = 0; i < polyCount; i++) {
            ModelPart.Polygon poly = polygons[i];
            ModelPart.Vertex[] verts = poly.vertices();
            int vCount = verts.length;
            if (vCount == 0) {
                continue;
            }
            Vector3fc pn = poly.normal();
            float pnx = pn.x();
            float pny = pn.y();
            float pnz = pn.z();
            float nx = org.joml.Math.fma(n00, pnx, org.joml.Math.fma(n10, pny, n20 * pnz));
            float ny = org.joml.Math.fma(n01, pnx, org.joml.Math.fma(n11, pny, n21 * pnz));
            float nz = org.joml.Math.fma(n02, pnx, org.joml.Math.fma(n12, pny, n22 * pnz));
            if (!trusted) {
                float invLen = 1.0f / (float) Math.sqrt(org.joml.Math.fma(nx, nx, org.joml.Math.fma(ny, ny, nz * nz)));
                nx *= invLen;
                ny *= invLen;
                nz *= invLen;
            }
            int packedNormal = packNormal(nx, ny, nz);
            for (int j = 0; j < vCount; j++) {
                ModelPart.Vertex v = verts[j];
                float vx = v.x() * INV_16;
                float vy = v.y() * INV_16;
                float vz = v.z() * INV_16;
                float rx = org.joml.Math.fma(m00, vx, org.joml.Math.fma(m10, vy, org.joml.Math.fma(m20, vz, m30)));
                float ry = org.joml.Math.fma(m01, vx, org.joml.Math.fma(m11, vy, org.joml.Math.fma(m21, vz, m31)));
                float rz = org.joml.Math.fma(m02, vx, org.joml.Math.fma(m12, vy, org.joml.Math.fma(m22, vz, m32)));
                MemoryUtil.memPutFloatUnaligned(ptr, rx);
                MemoryUtil.memPutFloatUnaligned(ptr + 4L, ry);
                MemoryUtil.memPutFloatUnaligned(ptr + 8L, rz);
                MemoryUtil.memPutIntUnaligned(ptr + 12L, abgr);
                MemoryUtil.memPutFloatUnaligned(ptr + 16L, v.u());
                MemoryUtil.memPutFloatUnaligned(ptr + 20L, v.v());
                MemoryUtil.memPutLongUnaligned(ptr + 24L, overlayLight);
                MemoryUtil.memPutIntUnaligned(ptr + 32L, packedNormal);
                ptr += ENTITY_VERTEX_SIZE;
            }
        }
    }

    private static void emitCubesDirect(
        long ptr,
        List<ModelPart.Cube> cubes,
        int cubeCount,
        PoseStack.Pose pose,
        int lightCoords,
        int overlayCoords,
        int color
    ) {
        Matrix4f m = pose.pose();
        float m00 = m.m00();
        float m01 = m.m01();
        float m02 = m.m02();
        float m10 = m.m10();
        float m11 = m.m11();
        float m12 = m.m12();
        float m20 = m.m20();
        float m21 = m.m21();
        float m22 = m.m22();
        float m30 = m.m30();
        float m31 = m.m31();
        float m32 = m.m32();

        Matrix3f nm = pose.normal();
        float n00 = nm.m00();
        float n01 = nm.m01();
        float n02 = nm.m02();
        float n10 = nm.m10();
        float n11 = nm.m11();
        float n12 = nm.m12();
        float n20 = nm.m20();
        float n21 = nm.m21();
        float n22 = nm.m22();
        boolean trusted = VH_POSE_TRUSTED_NORMALS != null && (boolean) VH_POSE_TRUSTED_NORMALS.get(pose);
        int abgr = toAbgr(color);
        long overlayLight = (overlayCoords & 0xFFFFFFFFL) | ((long) lightCoords << 32);

        for (int c = 0; c < cubeCount; c++) {
            ModelPart.Polygon[] polygons = cubes.get(c).polygons;
            for (int i = 0, polyCount = polygons.length; i < polyCount; i++) {
                ModelPart.Polygon poly = polygons[i];
                ModelPart.Vertex[] verts = poly.vertices();
                int vCount = verts.length;
                if (vCount == 0) {
                    continue;
                }
                Vector3fc pn = poly.normal();
                float pnx = pn.x();
                float pny = pn.y();
                float pnz = pn.z();
                float nx = org.joml.Math.fma(n00, pnx, org.joml.Math.fma(n10, pny, n20 * pnz));
                float ny = org.joml.Math.fma(n01, pnx, org.joml.Math.fma(n11, pny, n21 * pnz));
                float nz = org.joml.Math.fma(n02, pnx, org.joml.Math.fma(n12, pny, n22 * pnz));
                if (!trusted) {
                    float invLen = 1.0f / (float) Math.sqrt(org.joml.Math.fma(nx, nx, org.joml.Math.fma(ny, ny, nz * nz)));
                    nx *= invLen;
                    ny *= invLen;
                    nz *= invLen;
                }
                int packedNormal = packNormal(nx, ny, nz);
                for (int j = 0; j < vCount; j++) {
                    ModelPart.Vertex v = verts[j];
                    float vx = v.x() * INV_16;
                    float vy = v.y() * INV_16;
                    float vz = v.z() * INV_16;
                    float rx = org.joml.Math.fma(m00, vx, org.joml.Math.fma(m10, vy, org.joml.Math.fma(m20, vz, m30)));
                    float ry = org.joml.Math.fma(m01, vx, org.joml.Math.fma(m11, vy, org.joml.Math.fma(m21, vz, m31)));
                    float rz = org.joml.Math.fma(m02, vx, org.joml.Math.fma(m12, vy, org.joml.Math.fma(m22, vz, m32)));
                    MemoryUtil.memPutFloatUnaligned(ptr, rx);
                    MemoryUtil.memPutFloatUnaligned(ptr + 4L, ry);
                    MemoryUtil.memPutFloatUnaligned(ptr + 8L, rz);
                    MemoryUtil.memPutIntUnaligned(ptr + 12L, abgr);
                    MemoryUtil.memPutFloatUnaligned(ptr + 16L, v.u());
                    MemoryUtil.memPutFloatUnaligned(ptr + 20L, v.v());
                    MemoryUtil.memPutLongUnaligned(ptr + 24L, overlayLight);
                    MemoryUtil.memPutIntUnaligned(ptr + 32L, packedNormal);
                    ptr += ENTITY_VERTEX_SIZE;
                }
            }
        }
    }

    private static void emitCubesConsumer(
        List<ModelPart.Cube> cubes,
        int cubeCount,
        PoseStack.Pose pose,
        VertexConsumer consumer,
        int lightCoords,
        int overlayCoords,
        int color
    ) {
        Matrix4f m = pose.pose();
        float m00 = m.m00();
        float m01 = m.m01();
        float m02 = m.m02();
        float m10 = m.m10();
        float m11 = m.m11();
        float m12 = m.m12();
        float m20 = m.m20();
        float m21 = m.m21();
        float m22 = m.m22();
        float m30 = m.m30();
        float m31 = m.m31();
        float m32 = m.m32();

        Matrix3f nm = pose.normal();
        float n00 = nm.m00();
        float n01 = nm.m01();
        float n02 = nm.m02();
        float n10 = nm.m10();
        float n11 = nm.m11();
        float n12 = nm.m12();
        float n20 = nm.m20();
        float n21 = nm.m21();
        float n22 = nm.m22();
        boolean trusted = VH_POSE_TRUSTED_NORMALS != null && (boolean) VH_POSE_TRUSTED_NORMALS.get(pose);

        for (int c = 0; c < cubeCount; c++) {
            ModelPart.Polygon[] polygons = cubes.get(c).polygons;
            for (int i = 0, pn = polygons.length; i < pn; i++) {
                ModelPart.Polygon poly = polygons[i];
                ModelPart.Vertex[] verts = poly.vertices();
                int vCount = verts.length;
                if (vCount == 0) {
                    continue;
                }
                Vector3fc pnVec = poly.normal();
                float pnx = pnVec.x();
                float pny = pnVec.y();
                float pnz = pnVec.z();
                float nx = org.joml.Math.fma(n00, pnx, org.joml.Math.fma(n10, pny, n20 * pnz));
                float ny = org.joml.Math.fma(n01, pnx, org.joml.Math.fma(n11, pny, n21 * pnz));
                float nz = org.joml.Math.fma(n02, pnx, org.joml.Math.fma(n12, pny, n22 * pnz));
                if (!trusted) {
                    float invLen = 1.0f / (float) Math.sqrt(org.joml.Math.fma(nx, nx, org.joml.Math.fma(ny, ny, nz * nz)));
                    nx *= invLen;
                    ny *= invLen;
                    nz *= invLen;
                }
                for (int j = 0; j < vCount; j++) {
                    ModelPart.Vertex v = verts[j];
                    float vx = v.x() * INV_16;
                    float vy = v.y() * INV_16;
                    float vz = v.z() * INV_16;
                    float rx = org.joml.Math.fma(m00, vx, org.joml.Math.fma(m10, vy, org.joml.Math.fma(m20, vz, m30)));
                    float ry = org.joml.Math.fma(m01, vx, org.joml.Math.fma(m11, vy, org.joml.Math.fma(m21, vz, m31)));
                    float rz = org.joml.Math.fma(m02, vx, org.joml.Math.fma(m12, vy, org.joml.Math.fma(m22, vz, m32)));
                    consumer.addVertex(rx, ry, rz, color, v.u(), v.v(), overlayCoords, lightCoords, nx, ny, nz);
                }
            }
        }
    }

    static void emitPolygonsConsumer(
        ModelPart.Polygon[] polygons,
        int polyCount,
        PoseStack.Pose pose,
        VertexConsumer consumer,
        int lightCoords,
        int overlayCoords,
        int color
    ) {
        Matrix4f m = pose.pose();
        float m00 = m.m00();
        float m01 = m.m01();
        float m02 = m.m02();
        float m10 = m.m10();
        float m11 = m.m11();
        float m12 = m.m12();
        float m20 = m.m20();
        float m21 = m.m21();
        float m22 = m.m22();
        float m30 = m.m30();
        float m31 = m.m31();
        float m32 = m.m32();

        Matrix3f nm = pose.normal();
        float n00 = nm.m00();
        float n01 = nm.m01();
        float n02 = nm.m02();
        float n10 = nm.m10();
        float n11 = nm.m11();
        float n12 = nm.m12();
        float n20 = nm.m20();
        float n21 = nm.m21();
        float n22 = nm.m22();
        boolean trusted = VH_POSE_TRUSTED_NORMALS != null && (boolean) VH_POSE_TRUSTED_NORMALS.get(pose);

        for (int i = 0; i < polyCount; i++) {
            ModelPart.Polygon poly = polygons[i];
            ModelPart.Vertex[] verts = poly.vertices();
            int vCount = verts.length;
            if (vCount == 0) {
                continue;
            }
            Vector3fc pn = poly.normal();
            float pnx = pn.x();
            float pny = pn.y();
            float pnz = pn.z();
            float nx = org.joml.Math.fma(n00, pnx, org.joml.Math.fma(n10, pny, n20 * pnz));
            float ny = org.joml.Math.fma(n01, pnx, org.joml.Math.fma(n11, pny, n21 * pnz));
            float nz = org.joml.Math.fma(n02, pnx, org.joml.Math.fma(n12, pny, n22 * pnz));
            if (!trusted) {
                float invLen = 1.0f / (float) Math.sqrt(org.joml.Math.fma(nx, nx, org.joml.Math.fma(ny, ny, nz * nz)));
                nx *= invLen;
                ny *= invLen;
                nz *= invLen;
            }
            for (int j = 0; j < vCount; j++) {
                ModelPart.Vertex v = verts[j];
                float vx = v.x() * INV_16;
                float vy = v.y() * INV_16;
                float vz = v.z() * INV_16;
                float rx = org.joml.Math.fma(m00, vx, org.joml.Math.fma(m10, vy, org.joml.Math.fma(m20, vz, m30)));
                float ry = org.joml.Math.fma(m01, vx, org.joml.Math.fma(m11, vy, org.joml.Math.fma(m21, vz, m31)));
                float rz = org.joml.Math.fma(m02, vx, org.joml.Math.fma(m12, vy, org.joml.Math.fma(m22, vz, m32)));
                consumer.addVertex(rx, ry, rz, color, v.u(), v.v(), overlayCoords, lightCoords, nx, ny, nz);
            }
        }
    }

    /**
     * Hooked at {@code VertexConsumer.putBakedQuad} head (veto).
     * Eliminates the 5 per-quad {@code new Vector3f()} allocations in moving-block, item, and BE
     * rendering, and uses the verified 36-byte {@link DefaultVertexFormat#ENTITY} bulk writer when
     * emitting directly to {@link BufferBuilder}.
     */
    public static boolean putBakedQuad(
        VertexConsumer consumer,
        PoseStack.Pose pose,
        BakedQuad quad,
        QuadInstance instance
    ) {
        if (!isFastModelActive() || consumer == null || pose == null || quad == null || instance == null) {
            return false;
        }
        Vector3fc dir = quad.direction().getUnitVec3f();
        float nx;
        float ny;
        float nz;
        if (VH_POSE_TRUSTED_NORMALS != null) {
            Matrix3f nm = pose.normal();
            float dx = dir.x();
            float dy = dir.y();
            float dz = dir.z();
            nx = org.joml.Math.fma(nm.m00(), dx, org.joml.Math.fma(nm.m10(), dy, nm.m20() * dz));
            ny = org.joml.Math.fma(nm.m01(), dx, org.joml.Math.fma(nm.m11(), dy, nm.m21() * dz));
            nz = org.joml.Math.fma(nm.m02(), dx, org.joml.Math.fma(nm.m12(), dy, nm.m22() * dz));
            if (!(boolean) VH_POSE_TRUSTED_NORMALS.get(pose)) {
                float invLen = 1.0f / (float) Math.sqrt(org.joml.Math.fma(nx, nx, org.joml.Math.fma(ny, ny, nz * nz)));
                nx *= invLen;
                ny *= invLen;
                nz *= invLen;
            }
        } else {
            Vector3f tmp = Thread.currentThread() == renderThread ? RENDER_VEC : TL_VEC.get();
            pose.transformNormal(dir, tmp);
            nx = tmp.x();
            ny = tmp.y();
            nz = tmp.z();
        }
        Matrix4f m = pose.pose();
        float m00 = m.m00();
        float m01 = m.m01();
        float m02 = m.m02();
        float m10 = m.m10();
        float m11 = m.m11();
        float m12 = m.m12();
        float m20 = m.m20();
        float m21 = m.m21();
        float m22 = m.m22();
        float m30 = m.m30();
        float m31 = m.m31();
        float m32 = m.m32();
        int emission = quad.materialInfo().lightEmission();
        int baseColor = instance.getColor();
        int overlay = instance.overlayCoords();

        if (isFastEntityBulkActive()) {
            if (consumer.getClass() == BufferBuilder.class
                && consumer instanceof MarrowBufferBuilderAccess acc
                && isEntityFastLayoutOk()) {
                long ptr = acc.marrow$reserveBulkVertices(DefaultVertexFormat.ENTITY, ENTITY_VERTEX_SIZE, 4);
                if (ptr != 0L) {
                    emitBakedQuadDirect(ptr, m, nx, ny, nz, quad, instance, emission, baseColor, overlay);
                    fastQuadsEmitted++;
                    fastQuadsBulk++;
                    fastEntityVertsBulk += 4L;
                    return true;
                }
            }
            fastEntityBulkFallbacks++;
        }

        for (int i = 0; i < 4; i++) {
            Vector3fc p = quad.position(i);
            long packedUv = quad.packedUV(i);
            int c = ARGB.scaleRGB(baseColor, instance.getBrightness(i));
            int light = instance.getLightCoordsWithEmission(i, emission);
            float px = p.x();
            float py = p.y();
            float pz = p.z();
            float rx = org.joml.Math.fma(m00, px, org.joml.Math.fma(m10, py, org.joml.Math.fma(m20, pz, m30)));
            float ry = org.joml.Math.fma(m01, px, org.joml.Math.fma(m11, py, org.joml.Math.fma(m21, pz, m31)));
            float rz = org.joml.Math.fma(m02, px, org.joml.Math.fma(m12, py, org.joml.Math.fma(m22, pz, m32)));
            consumer.addVertex(
                rx, ry, rz, c, UVPair.unpackU(packedUv), UVPair.unpackV(packedUv), overlay, light, nx, ny, nz
            );
        }
        fastQuadsEmitted++;
        return true;
    }

    /** Test seam exercising bulk baked-quad emission against any {@link MarrowBufferBuilderAccess}. */
    static boolean tryPutBakedQuadBulk(
        MarrowBufferBuilderAccess acc,
        PoseStack.Pose pose,
        BakedQuad quad,
        QuadInstance instance
    ) {
        if (!isFastEntityBulkActive() || acc == null || pose == null || quad == null || instance == null
            || !isEntityFastLayoutOk()) {
            return false;
        }
        long ptr = acc.marrow$reserveBulkVertices(DefaultVertexFormat.ENTITY, ENTITY_VERTEX_SIZE, 4);
        if (ptr == 0L) {
            fastEntityBulkFallbacks++;
            return false;
        }
        Vector3fc dir = quad.direction().getUnitVec3f();
        float nx;
        float ny;
        float nz;
        if (VH_POSE_TRUSTED_NORMALS != null) {
            Matrix3f nm = pose.normal();
            float dx = dir.x();
            float dy = dir.y();
            float dz = dir.z();
            nx = org.joml.Math.fma(nm.m00(), dx, org.joml.Math.fma(nm.m10(), dy, nm.m20() * dz));
            ny = org.joml.Math.fma(nm.m01(), dx, org.joml.Math.fma(nm.m11(), dy, nm.m21() * dz));
            nz = org.joml.Math.fma(nm.m02(), dx, org.joml.Math.fma(nm.m12(), dy, nm.m22() * dz));
            if (!(boolean) VH_POSE_TRUSTED_NORMALS.get(pose)) {
                float invLen = 1.0f / (float) Math.sqrt(org.joml.Math.fma(nx, nx, org.joml.Math.fma(ny, ny, nz * nz)));
                nx *= invLen;
                ny *= invLen;
                nz *= invLen;
            }
        } else {
            Vector3f tmp = Thread.currentThread() == renderThread ? RENDER_VEC : TL_VEC.get();
            pose.transformNormal(dir, tmp);
            nx = tmp.x();
            ny = tmp.y();
            nz = tmp.z();
        }
        Matrix4f m = pose.pose();
        emitBakedQuadDirect(
            ptr,
            m,
            nx, ny, nz,
            quad, instance,
            quad.materialInfo().lightEmission(),
            instance.getColor(),
            instance.overlayCoords()
        );
        fastQuadsEmitted++;
        fastQuadsBulk++;
        fastEntityVertsBulk += 4L;
        return true;
    }

    private static void emitBakedQuadDirect(
        long ptr,
        Matrix4f m,
        float nx, float ny, float nz,
        BakedQuad quad,
        QuadInstance instance,
        int emission,
        int baseColor,
        int overlay
    ) {
        float m00 = m.m00();
        float m01 = m.m01();
        float m02 = m.m02();
        float m10 = m.m10();
        float m11 = m.m11();
        float m12 = m.m12();
        float m20 = m.m20();
        float m21 = m.m21();
        float m22 = m.m22();
        float m30 = m.m30();
        float m31 = m.m31();
        float m32 = m.m32();
        int packedNormal = packNormal(nx, ny, nz);
        long overlayLo = overlay & 0xFFFFFFFFL;
        for (int i = 0; i < 4; i++) {
            Vector3fc p = quad.position(i);
            long packedUv = quad.packedUV(i);
            int c = ARGB.scaleRGB(baseColor, instance.getBrightness(i));
            int abgr = toAbgr(c);
            int light = instance.getLightCoordsWithEmission(i, emission);
            float px = p.x();
            float py = p.y();
            float pz = p.z();
            float rx = org.joml.Math.fma(m00, px, org.joml.Math.fma(m10, py, org.joml.Math.fma(m20, pz, m30)));
            float ry = org.joml.Math.fma(m01, px, org.joml.Math.fma(m11, py, org.joml.Math.fma(m21, pz, m31)));
            float rz = org.joml.Math.fma(m02, px, org.joml.Math.fma(m12, py, org.joml.Math.fma(m22, pz, m32)));
            MemoryUtil.memPutFloatUnaligned(ptr, rx);
            MemoryUtil.memPutFloatUnaligned(ptr + 4L, ry);
            MemoryUtil.memPutFloatUnaligned(ptr + 8L, rz);
            MemoryUtil.memPutIntUnaligned(ptr + 12L, abgr);
            // UVPair packs u in low 32 bits and v in high 32 bits (exact little-endian RG32_FLOAT layout).
            MemoryUtil.memPutLongUnaligned(ptr + 16L, packedUv);
            MemoryUtil.memPutLongUnaligned(ptr + 24L, overlayLo | ((long) light << 32));
            MemoryUtil.memPutIntUnaligned(ptr + 32L, packedNormal);
            ptr += ENTITY_VERTEX_SIZE;
        }
    }

    private static boolean isBoxInFrustum(
        Frustum frustum,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ
    ) {
        try {
            int res = (int) MH_FRUSTUM_CUBE.invokeExact(frustum, minX, minY, minZ, maxX, maxY, maxZ);
            return res == -2 || res == -1;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError vme) {
                throw vme;
            }
            handleErrors++;
            return true;
        }
    }

    private static boolean hasNaN(double a, double b, double c, double d, double e, double f) {
        return Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(c)
            || Double.isNaN(d) || Double.isNaN(e) || Double.isNaN(f);
    }

    private static double pointToBoxDistSq(
        double px,
        double py,
        double pz,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ
    ) {
        double dx = px < minX ? minX - px : (px > maxX ? px - maxX : 0.0);
        double dy = py < minY ? minY - py : (py > maxY ? py - maxY : 0.0);
        double dz = pz < minZ ? minZ - pz : (pz > maxZ ? pz - maxZ : 0.0);
        return dx * dx + dy * dy + dz * dz;
    }

    private static int hashQuantized3(int x, int y, int z) {
        int h = x * 0x9E3779B1 ^ y * 0x85EBCA77 ^ z * 0xC2B2AE3D;
        h ^= h >>> 16;
        h *= 0x7FEB352D;
        h ^= h >>> 15;
        return h;
    }

    /** Resets all telemetry counters. */
    public static void resetStats() {
        framesExtracted = 0L;
        visibleSetRebuilds = 0L;
        beListRebuilds = 0L;
        entitiesTested = 0L;
        entitiesFailOpen = 0L;
        entitiesCulledSection = 0L;
        entitiesCulledDda = 0L;
        entitiesCulledBatch = 0L;
        entitiesVisible = 0L;
        ddaCacheHits = 0L;
        ddaEvaluations = 0L;
        ddaRaysCast = 0L;
        beSectionsSkipped = 0L;
        beSectionsVisited = 0L;
        beCulledFrustum = 0L;
        beExtracted = 0L;
        fastCubesCompiled = 0L;
        fastCubesBulk = 0L;
        fastPartsBulk = 0L;
        fastQuadsEmitted = 0L;
        fastQuadsBulk = 0L;
        fastEntityVertsBulk = 0L;
        fastEntityBulkFallbacks = 0L;
        fastTransforms = 0L;
        fastShouldRender = 0L;
        handleErrors = 0L;
    }

    static long fastCubesCompiled() {
        return fastCubesCompiled;
    }

    static long fastCubesBulk() {
        return fastCubesBulk;
    }

    static long fastPartsBulk() {
        return fastPartsBulk;
    }

    static long fastQuadsEmitted() {
        return fastQuadsEmitted;
    }

    static long fastQuadsBulk() {
        return fastQuadsBulk;
    }

    static long fastEntityVertsBulk() {
        return fastEntityVertsBulk;
    }

    static long fastEntityBulkFallbacks() {
        return fastEntityBulkFallbacks;
    }

    /** Returns a single-line summary of culling and fast-model counters. */
    public static String statsSummary() {
        return "[marrow-accel] entity_cull"
            + " active=" + isEntityCullActive()
            + " dda=" + isEntityDdaActive()
            + " be=" + isBeCullActive()
            + " fast_model=" + isFastModelActive()
            + " fast_entity_bulk=" + isFastEntityBulkActive()
            + " frames=" + framesExtracted
            + " visRebuilds=" + visibleSetRebuilds
            + " beRebuilds=" + beListRebuilds
            + " entTested=" + entitiesTested
            + " entFailOpen=" + entitiesFailOpen
            + " culledSection=" + entitiesCulledSection
            + " culledDda=" + entitiesCulledDda
            + " culledBatch=" + entitiesCulledBatch
            + " entVisible=" + entitiesVisible
            + " ddaHits=" + ddaCacheHits
            + " ddaEvals=" + ddaEvaluations
            + " ddaRays=" + ddaRaysCast
            + " beSecSkipped=" + beSectionsSkipped
            + " beSecVisited=" + beSectionsVisited
            + " beCulledFrustum=" + beCulledFrustum
            + " beExtracted=" + beExtracted
            + " fastCubes=" + fastCubesCompiled
            + " fastCubesBulk=" + fastCubesBulk
            + " fastPartsBulk=" + fastPartsBulk
            + " fastQuads=" + fastQuadsEmitted
            + " fastQuadsBulk=" + fastQuadsBulk
            + " fastEntityVertsBulk=" + fastEntityVertsBulk
            + " fastEntityBulkFallbacks=" + fastEntityBulkFallbacks
            + " fastXforms=" + fastTransforms
            + " fastShouldRender=" + fastShouldRender
            + " handleErrs=" + handleErrors;
    }
}