package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestBridge;
import com.marrow.hostcore.ChunkSnapshotCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.WorldQueryCodec;
import com.marrow.hostcore.WorldQueryCodec.DataVersionAction;
import com.marrow.hostcore.WorldQueryCodec.Policy;
import com.marrow.hostcore.WorldQueryCodec.QueryQueue;
import com.marrow.hostcore.WorldQueryCodec.QueuedTask;
import com.marrow.hostcore.WorldQueryCodec.RegionCoord;
import com.marrow.hostcore.WorldQueryCodec.RegionMaskResult;
import com.marrow.hostcore.WorldQueryCodec.Request;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.Difficulty;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeChunk;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.ChunkType;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;

/**
 * Server-safe, zero-reflection Minecraft {@code 26.4.1} executor for {@code MWQ1} async world
 * queries (#363 read-only unloaded saved chunks and region discovery, #364 ephemeral ungenerated
 * terrain sampling).
 *
 * <p>Never imports any client-only class so it loads cleanly on dedicated servers. Never calls
 * {@code SimpleRegionStorage.write}, never calls {@code SerializableChunkData.read} (which touches
 * {@code PoiManager}), and never inserts preview {@link ProtoChunk}s into {@link ChunkMap}.
 */
public final class Mc264WorldQuery {

    private static final int MAX_REQ_DRAIN_PER_TICK = 512;
    private static final int MAX_LOADED_ENCODES_PER_TICK = 32;
    private static final int MAX_RESP_FLUSH_PER_TICK = 256;
    private static final long PENDING_RESP_PAUSE_BYTES = 32L * 1024L * 1024L;
    private static final long PENDING_RESP_HARD_BYTES = 128L * 1024L * 1024L;
    private static final long WORKER_WAIT_MS = 50L;
    private static final long SHUTDOWN_JOIN_MS = 200L;
    private static final long STAGE_POLL_MS = 25L;
    private static final int MIN_REGION_COORD_FOR_CHUNK = Integer.MIN_VALUE >> 5;
    private static final int MAX_REGION_COORD_FOR_CHUNK = Integer.MAX_VALUE >> 5;
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger();

    /**
     * Dimension {@code region/} paths captured from {@code ChunkMap.<init>} tail hook.
     * Weakly keyed by {@link ServerLevel} so unloaded levels are never retained.
     */
    private static final Map<ServerLevel, Path> REGION_DIRS =
        Collections.synchronizedMap(new WeakHashMap<>());

    private final HostCoreRuntime runtime;
    private final QueryQueue<WorkItem> queue = new QueryQueue<>();
    private final ConcurrentLinkedQueue<ReadyTag> readyTags = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<Request> deferredLoaded = new ArrayDeque<>();
    private final Object respLock = new Object();
    private final ArrayDeque<PendingResp> pendingResponses = new ArrayDeque<>();
    private final Map<Integer, Long> pendingRespBytesByMod = new HashMap<>();
    private final AtomicLong pendingRespBytes = new AtomicLong();
    private final Semaphore readSemaphore = new Semaphore(WorldQueryCodec.MAX_CONCURRENT_READS);
    private final AtomicLong epoch = new AtomicLong(1L);
    private final Object workerLock = new Object();
    private final List<Thread> workers = new ArrayList<>();
    private ChunkSnapshotCodec.Encoder serverEncoder;

    private ChunkSnapshotCodec.Encoder serverEncoder() {
        ChunkSnapshotCodec.Encoder e = this.serverEncoder;
        if (e == null) {
            e = new ChunkSnapshotCodec.Encoder();
            this.serverEncoder = e;
        }
        return e;
    }

    private volatile boolean workersStopped;
    private volatile double currentMspt;
    private volatile Policy activePolicy;
    private volatile Semaphore terrainSemaphore;
    private volatile int terrainSemaphorePermits;
    private volatile Semaphore featuresSemaphore;
    private volatile int featuresSemaphorePermits;
    private final AtomicInteger featuresInFlight = new AtomicInteger();
    private long lastResetEpoch;

    private record WorkItem(
        Request req,
        long epoch,
        ServerLevel level,
        Path regionDir,
        byte[] loadedMask128,
        Registry<Biome> biomeReg,
        int currentDataVersion,
        CompoundTag dataFixContext,
        WorldOptions worldOptions,
        Difficulty difficulty,
        boolean generateStructures
    ) {
        WorkItem(
            Request req,
            long epoch,
            ServerLevel level,
            Path regionDir,
            byte[] loadedMask128,
            Registry<Biome> biomeReg,
            int currentDataVersion,
            CompoundTag dataFixContext
        ) {
            this(req, epoch, level, regionDir, loadedMask128, biomeReg, currentDataVersion, dataFixContext,
                null, null, false);
        }
    }

    private record ReadyTag(
        QueuedTask<WorkItem> task,
        CompoundTag tag,
        Throwable error
    ) {}

    private record PendingResp(long id, int modSlot, long epoch, boolean hasPayload, byte[] record) {}

    /** Minimal isolated {@link GenerationChunkHolder} wrapping a throwaway {@link ProtoChunk}. */
    private static final class IsolatedChunkHolder extends GenerationChunkHolder {
        private final ChunkAccess chunk;
        private final ChunkStatus availableStatus;

        IsolatedChunkHolder(ChunkPos pos, ChunkAccess chunk, ChunkStatus availableStatus) {
            super(pos);
            this.chunk = chunk;
            this.availableStatus = availableStatus;
        }

        @Override
        protected void addSaveDependency(CompletableFuture<?> future) {
            // Ephemeral preview chunk; never saved.
        }

        @Override
        public int getTicketLevel() {
            return 33;
        }

        @Override
        public int getQueueLevel() {
            return 33;
        }

        @Override
        public ChunkAccess getChunkIfPresentUnchecked(ChunkStatus status) {
            return (status != null && status.isOrBefore(availableStatus)) ? chunk : null;
        }

        @Override
        public ChunkAccess getChunkIfPresent(ChunkStatus status) {
            return getChunkIfPresentUnchecked(status);
        }

        @Override
        public ChunkAccess getLatestChunk() {
            return chunk;
        }

        @Override
        public ChunkStatus getPersistedStatus() {
            return availableStatus;
        }

        @Override
        public ChunkStatus getLatestStatus() {
            return availableStatus;
        }
    }

    /** Fast-path counter so {@link #isInPreviewDecoration()} avoids {@link ThreadLocal} on idle ticks. */
    private static final AtomicInteger ACTIVE_PREVIEW_THREADS = new AtomicInteger();
    private static final ThreadLocal<Boolean> IN_PREVIEW_DECORATION = new ThreadLocal<>();

    /** Stackless control-flow abort raised inside {@link IsolatedWorldGenRegion} on cancel or timeout. */
    private static final class PreviewAbortedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PreviewAbortedException() {
            super(null, null, false, false);
        }
    }

    /** Outcome of {@link #generateFeaturesPreview}. */
    enum FeaturePreviewOutcome {
        OK,
        CANCELLED,
        TIMED_OUT,
        ERROR
    }

    /** Result of {@link #generateFeaturesPreview} (scratch halo is released before returning). */
    record FeaturePreviewResult(FeaturePreviewOutcome outcome, ProtoChunk center, int mcsFlags) {}

    /** Read-only {@link ChunkSource} backed solely by a preview query's scratch cache. */
    static final class IsolatedChunkSource extends ChunkSource {
        private final IsolatedWorldGenRegion region;
        private final StaticCache2D<GenerationChunkHolder> cache;
        private final ChunkStep step;
        private final int centerX;
        private final int centerZ;

        IsolatedChunkSource(
            IsolatedWorldGenRegion region,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkStep step,
            int centerX,
            int centerZ
        ) {
            this.region = region;
            this.cache = cache;
            this.step = step;
            this.centerX = centerX;
            this.centerZ = centerZ;
        }

        @Override
        public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) {
            if (status == null || !cache.contains(x, z)) {
                return null;
            }
            int dist = Math.max(Math.abs(x - centerX), Math.abs(z - centerZ));
            if (dist >= step.directDependencies().size()) {
                return null;
            }
            ChunkStatus allowed = step.directDependencies().get(dist);
            if (allowed == null || !status.isOrBefore(allowed)) {
                return null;
            }
            GenerationChunkHolder holder = cache.get(x, z);
            return holder != null ? holder.getChunkIfPresentUnchecked(status) : null;
        }

        @Override
        public LevelChunk getChunkNow(int x, int z) {
            return null;
        }

        @Override
        public boolean hasChunk(int x, int z) {
            return region.hasChunk(x, z);
        }

        @Override
        public void tick(BooleanSupplier hasTimeLeft, boolean tickChunks) {
            // Ephemeral preview chunk source; never ticks.
        }

        @Override
        public String gatherStats() {
            return "marrow-isolated-preview";
        }

        @Override
        public int getLoadedChunksCount() {
            return 0;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return LevelLightEngine.EMPTY;
        }

        @Override
        public BlockGetter getLevel() {
            return region;
        }

        @Override
        public boolean updateChunkForced(ChunkPos pos, boolean forced) {
            return false;
        }
    }

    /**
     * Scratch {@link WorldGenRegion} for {@link WorldQueryCodec#DETAIL_FEATURES} that keeps every
     * mutation inside throwaway {@link ProtoChunk}s and never leaks POI updates, entities, ticks,
     * lighting work, chunk loads, or {@link ChunkMap} reads into the live {@link ServerLevel}.
     */
    static final class IsolatedWorldGenRegion extends WorldGenRegion {
        private static final int ABORT_NONE = 0;
        private static final int ABORT_CANCELLED = 1;
        private static final int ABORT_TIMEOUT = 2;

        private final Difficulty difficulty;
        private final BiomeManager uncachedBiomes;
        private final BooleanSupplier cancelled;
        private final boolean hasDeadline;
        private final long deadlineNanos;
        private final IsolatedChunkSource isolatedChunkSource;
        private int writeCount;
        private int abortReason = ABORT_NONE;
        private boolean skippedCustomFeature;

        IsolatedWorldGenRegion(
            ServerLevel level,
            StaticCache2D<GenerationChunkHolder> cache,
            ChunkStep step,
            ChunkAccess center,
            Difficulty difficulty,
            BiomeManager uncachedBiomes,
            BooleanSupplier cancelled,
            boolean hasDeadline,
            long deadlineNanos
        ) {
            super(level, cache, step, center);
            this.difficulty = difficulty != null ? difficulty : Difficulty.NORMAL;
            this.uncachedBiomes = uncachedBiomes;
            this.cancelled = cancelled;
            this.hasDeadline = hasDeadline;
            this.deadlineNanos = deadlineNanos;
            ChunkPos cp = center.getPos();
            this.isolatedChunkSource = new IsolatedChunkSource(this, cache, step, cp.x(), cp.z());
        }

        boolean abortedByCancel() {
            return abortReason == ABORT_CANCELLED;
        }

        boolean abortedByTimeout() {
            return abortReason == ABORT_TIMEOUT;
        }

        boolean skippedCustomFeature() {
            return skippedCustomFeature;
        }

        void markSkippedCustomFeature() {
            this.skippedCustomFeature = true;
        }

        private void checkBudget() {
            if (abortReason != ABORT_NONE) {
                throw new PreviewAbortedException();
            }
            if (cancelled != null && cancelled.getAsBoolean()) {
                abortReason = ABORT_CANCELLED;
                throw new PreviewAbortedException();
            }
            if (hasDeadline && System.nanoTime() - deadlineNanos >= 0L) {
                abortReason = ABORT_TIMEOUT;
                throw new PreviewAbortedException();
            }
        }

        @Override
        public void setCurrentlyGenerating(Supplier<String> supplier) {
            if (supplier != null) {
                checkBudget();
            }
            super.setCurrentlyGenerating(supplier);
        }

        @Override
        public boolean ensureCanWrite(BlockPos pos) {
            return pos != null && isWithinWriteZone(pos) && !isOutsideBuildHeight(pos);
        }

        @Override
        public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursionLeft) {
            if (((++writeCount) & 0xFF) == 0) {
                checkBudget();
            }
            if (state == null || !ensureCanWrite(pos)) {
                return false;
            }
            ChunkAccess chunk = getChunk(pos);
            BlockState prev = chunk.setBlockState(pos, state, flags);
            // Intentionally skip ServerLevel.updatePOIOnBlockStateChange(pos, prev, state):
            // vanilla WorldGenRegion.setBlock posts PoiManager updates onto the live ServerLevel.
            if (state.hasBlockEntity()) {
                if (chunk.getPersistedStatus().getChunkType() == ChunkType.LEVELCHUNK) {
                    BlockEntity be = ((EntityBlock) state.getBlock()).newBlockEntity(pos, state);
                    if (be != null) {
                        chunk.setBlockEntity(be);
                    } else {
                        chunk.removeBlockEntity(pos);
                    }
                } else {
                    CompoundTag tag = new CompoundTag();
                    tag.putInt("x", pos.getX());
                    tag.putInt("y", pos.getY());
                    tag.putInt("z", pos.getZ());
                    tag.putString("id", "DUMMY");
                    chunk.setBlockEntityNbt(tag);
                }
            } else if (prev != null && prev.hasBlockEntity()) {
                chunk.removeBlockEntity(pos);
            }
            // Skip markPosForPostProcessing: preview ProtoChunks are never promoted to LevelChunk.
            return true;
        }

        @Override
        public boolean addFreshEntity(Entity entity) {
            // MCS1 previews hold blocks and biomes only; never record or spawn entities.
            return false;
        }

        @Override
        public void addFreshEntityWithPassengers(Entity entity) {
            // No-op: never record or spawn entities.
        }

        @Override
        public LevelTickAccess<Block> getBlockTicks() {
            return BlackholeTickAccess.emptyLevelList();
        }

        @Override
        public LevelTickAccess<Fluid> getFluidTicks() {
            return BlackholeTickAccess.emptyLevelList();
        }

        @Override
        public boolean isOldChunkAround(ChunkPos pos, int radius) {
            // Never query live ChunkMap.isOldChunkAround.
            return false;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return LevelLightEngine.EMPTY;
        }

        @Override
        public ChunkSource getChunkSource() {
            return isolatedChunkSource;
        }

        @Override
        public DifficultyInstance getCurrentDifficultyAt(BlockPos pos) {
            // Avoid reading live ServerLevel.getOverworldClockTime / getMoonBrightness.
            return new DifficultyInstance(difficulty, 0L, 0L, 0.0f);
        }

        @Override
        public Holder<Biome> getUncachedBiome(int x, int y, int z) {
            return uncachedBiomes.getBiome(x, y, z);
        }

        @Override
        public void updateNeighborsAt(BlockPos pos, Block block) {
            // No-op on scratch preview region.
        }
    }

    /**
     * Scratch {@link StructureManager} with a {@code null} {@code StructureCheck} so preview
     * queries never read or mutate the live level's {@code StructureCheck} cache or call
     * {@code LevelAccessor.getChunk} outside the bounded scratch ring.
     */
    static final class IsolatedStructureManager extends StructureManager {
        private final WorldOptions options;
        private final ProtoChunk[] ring3;
        private final int centerX;
        private final int centerZ;
        private final Map<Long, ProtoChunk> outerStarts;

        IsolatedStructureManager(
            LevelAccessor levelAccessor,
            WorldOptions options,
            ProtoChunk[] ring3,
            int centerX,
            int centerZ,
            Map<Long, ProtoChunk> outerStarts
        ) {
            super(levelAccessor, options, null);
            this.options = options;
            this.ring3 = ring3;
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.outerStarts = outerStarts;
        }

        private ProtoChunk lookupRing(int cx, int cz) {
            int dx = cx - centerX;
            int dz = cz - centerZ;
            if (dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1) {
                return ring3[(dz + 1) * 3 + (dx + 1)];
            }
            return null;
        }

        private ProtoChunk lookupStartChunk(int cx, int cz) {
            ProtoChunk inRing = lookupRing(cx, cz);
            if (inRing != null) {
                return inRing;
            }
            return outerStarts.get(ChunkPos.pack(cx, cz));
        }

        @Override
        public StructureManager forWorldGenRegion(WorldGenRegion region) {
            return new IsolatedStructureManager(region, options, ring3, centerX, centerZ, outerStarts);
        }

        @Override
        public List<StructureStart> startsForStructure(int chunkX, int chunkZ, Predicate<Structure> predicate) {
            ProtoChunk chunk = lookupRing(chunkX, chunkZ);
            if (chunk == null || predicate == null) {
                return List.of();
            }
            Map<Structure, LongSet> refs = chunk.getAllReferences();
            if (refs.isEmpty()) {
                return List.of();
            }
            List<StructureStart> out = new ArrayList<>();
            for (Map.Entry<Structure, LongSet> entry : refs.entrySet()) {
                Structure structure = entry.getKey();
                if (predicate.test(structure)) {
                    fillStartsForStructure(structure, entry.getValue(), out::add);
                }
            }
            return out;
        }

        @Override
        public List<StructureStart> startsForStructure(int chunkX, int chunkZ, Structure structure) {
            ProtoChunk chunk = lookupRing(chunkX, chunkZ);
            if (chunk == null || structure == null) {
                return List.of();
            }
            LongSet refs = chunk.getReferencesForStructure(structure);
            if (refs == null || refs.isEmpty()) {
                return List.of();
            }
            List<StructureStart> out = new ArrayList<>();
            fillStartsForStructure(structure, refs, out::add);
            return out;
        }

        @Override
        public void fillStartsForStructure(Structure structure, LongSet refs, Consumer<StructureStart> consumer) {
            if (structure == null || refs == null || refs.isEmpty() || consumer == null) {
                return;
            }
            LongIterator it = refs.iterator();
            while (it.hasNext()) {
                ChunkPos pos = ChunkPos.unpack(it.nextLong());
                ProtoChunk startChunk = lookupStartChunk(pos.x(), pos.z());
                if (startChunk == null) {
                    continue;
                }
                StructureStart start = getStartForStructure(structure, startChunk);
                if (start != null) {
                    consumer.accept(start);
                }
            }
        }

        @Override
        public Map<Structure, LongSet> getAllStructuresAt(int x, int y, int z) {
            ProtoChunk chunk = lookupRing(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
            return chunk != null ? chunk.getAllReferences() : Map.of();
        }

        @Override
        public StructureCheckResult checkStructurePresence(
            ChunkPos pos, Structure structure, StructurePlacement placement, boolean skipKnownStructures
        ) {
            return StructureCheckResult.CHUNK_LOAD_NEEDED;
        }

        @Override
        public void addReference(StructureStart start) {
            if (start != null) {
                start.addReference();
            }
        }
    }

    /**
     * {@code HEAD_VETO} hook target on {@code ServerLevel.getNextEntityId()}: returns {@code true}
     * only on a thread currently running {@link WorldQueryCodec#DETAIL_FEATURES} decoration so
     * throwaway entities receive ID {@code 0} without incrementing {@code ENTITY_COUNTER} or
     * probing {@code ChunkMap.entityMap} off the server thread.
     */
    public static boolean isInPreviewDecoration() {
        return ACTIVE_PREVIEW_THREADS.get() > 0 && Boolean.TRUE.equals(IN_PREVIEW_DECORATION.get());
    }

    /**
     * Marks and returns {@code true} when {@code level} is an ephemeral preview
     * {@link IsolatedWorldGenRegion}, letting {@link Mc264CustomFeatures} skip native mod upcalls.
     */
    static boolean markSkippedCustomFeature(WorldGenLevel level) {
        if (level instanceof IsolatedWorldGenRegion isolated) {
            isolated.markSkippedCustomFeature();
            return true;
        }
        return false;
    }

    private static boolean enterPreviewDecoration() {
        if (Boolean.TRUE.equals(IN_PREVIEW_DECORATION.get())) {
            return false;
        }
        IN_PREVIEW_DECORATION.set(Boolean.TRUE);
        ACTIVE_PREVIEW_THREADS.incrementAndGet();
        return true;
    }

    private static void exitPreviewDecoration(boolean entered) {
        if (entered) {
            IN_PREVIEW_DECORATION.remove();
            ACTIVE_PREVIEW_THREADS.decrementAndGet();
        }
    }

    /** Creates a new server-side world-query executor bound to {@code runtime}. */
    public Mc264WorldQuery(HostCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        Policy pol = runtime.worldQueryPolicy();
        this.activePolicy = pol;
        this.terrainSemaphorePermits = pol.maxConcurrent();
        this.terrainSemaphore = new Semaphore(pol.maxConcurrent());
        this.featuresSemaphorePermits = pol.featuresMaxConcurrent();
        this.featuresSemaphore = new Semaphore(pol.featuresMaxConcurrent());
        this.lastResetEpoch = runtime.worldQueryResetEpoch();
    }

    /**
     * Tail hook target on {@code ChunkMap.<init>} capturing the dimension's {@code region/} path
     * with zero reflection. Null-safe for dedicated-server linkage probes.
     */
    public static void onChunkMapInit(
        ServerLevel level,
        LevelStorageSource.LevelStorageAccess storageAccess
    ) {
        if (level == null || storageAccess == null) {
            return;
        }
        try {
            Path dimPath = storageAccess.getDimensionPath(level.dimension());
            if (dimPath != null) {
                REGION_DIRS.put(level, dimPath.resolve("region"));
            }
        } catch (RuntimeException e) {
            // Ignore malformed storage access during teardown; queries will see no region dir.
            REGION_DIRS.remove(level);
        }
    }

    /** Returns the captured {@code region/} directory for {@code level}, or {@code null}. */
    public static Path regionDirFor(ServerLevel level) {
        return level == null ? null : REGION_DIRS.get(level);
    }

    /** Returns the active worker thread count (for diagnostics and tests). */
    public int activeWorkerCount() {
        synchronized (workerLock) {
            return workers.size();
        }
    }

    /** Returns the current queued task count (for diagnostics and tests). */
    public int queuedCount() {
        return queue.queuedSize();
    }

    /** Maps a {@link BlockState} to its canonical unsigned-32-bit Marrow state ID (all air -> 0). */
    static int encodeBlockStateId(BlockState state) {
        if (state == null || state.isAir()) {
            return 0;
        }
        int id = Block.getId(state);
        return id > 0 ? id : 0;
    }

    /** Maps a {@link Biome} holder to its numeric {@code minecraft:worldgen/biome} registry ID. */
    static int encodeBiomeId(Registry<Biome> biomeReg, Holder<Biome> holder) {
        if (biomeReg == null || holder == null || !holder.isBound()) {
            return 0;
        }
        int id = biomeReg.getId(holder.value());
        return id >= 0 ? id : 0;
    }

    /** Called on the server thread when {@code MinecraftServer.loadLevel} finishes. */
    void onServerLoadLevel(MinecraftServer srv) {
        if (srv == null || !runtime.isInitialized()) {
            return;
        }
        syncPolicyAndEpoch();
        if (runtime.isWorldReadActive()) {
            runtime.ensureWorldQueryRings();
        }
    }

    /** Called on the server thread immediately before dispatching {@code HOOK_SERVER_TICK}. */
    void onServerTickBefore(MinecraftServer srv) {
        if (srv == null || !runtime.isInitialized()) {
            return;
        }
        boolean wrActive = runtime.isWorldReadActive();
        if (!wrActive && !runtime.isWorldQueryAllocated()) {
            return;
        }
        syncPolicyAndEpoch();
        updateMspt(srv);
        if (wrActive) {
            runtime.ensureWorldQueryRings();
        }
        if (runtime.isWorldQueryAllocated()) {
            flushResponses();
            processDeferredLoaded(srv);
            drainReqRing(srv);
            flushResponses();
        }
    }

    /** Called on the server thread immediately after dispatching {@code HOOK_SERVER_TICK}. */
    void onServerTickAfter(MinecraftServer srv) {
        if (srv == null || !runtime.isInitialized() || !runtime.isWorldQueryAllocated()) {
            return;
        }
        syncPolicyAndEpoch();
        updateMspt(srv);
        drainReqRing(srv);
        flushResponses();
    }

    /** Cancels all active queries and stops worker threads without blocking server shutdown. */
    void onServerStop() {
        stopAndClear(true);
    }

    /** Cancels all active queries, stops worker threads, and clears captured region paths. */
    public void shutdown() {
        stopAndClear(true);
    }

    private void stopAndClear(boolean clearRegionDirs) {
        epoch.incrementAndGet();
        workersStopped = true;
        queue.cancelAll();
        readyTags.clear();
        deferredLoaded.clear();
        clearPendingResponses();
        if (clearRegionDirs) {
            REGION_DIRS.clear();
        }
        List<Thread> toJoin;
        synchronized (workerLock) {
            toJoin = new ArrayList<>(workers);
            workers.clear();
        }
        queue.signal();
        for (Thread t : toJoin) {
            t.interrupt();
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SHUTDOWN_JOIN_MS);
        for (Thread t : toJoin) {
            long remMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remMs <= 0L) {
                break;
            }
            try {
                t.join(remMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void syncPolicyAndEpoch() {
        Policy pol = runtime.worldQueryPolicy();
        if (!pol.equals(activePolicy)) {
            activePolicy = pol;
            if (pol.maxConcurrent() != terrainSemaphorePermits) {
                terrainSemaphorePermits = pol.maxConcurrent();
                terrainSemaphore = new Semaphore(pol.maxConcurrent());
            }
            if (pol.featuresMaxConcurrent() != featuresSemaphorePermits) {
                featuresSemaphorePermits = pol.featuresMaxConcurrent();
                featuresSemaphore = new Semaphore(pol.featuresMaxConcurrent());
            }
            queue.signal();
        }
        long re = runtime.worldQueryResetEpoch();
        if (re != lastResetEpoch) {
            lastResetEpoch = re;
            epoch.incrementAndGet();
            queue.cancelAll();
            readyTags.clear();
            deferredLoaded.clear();
            clearPendingResponses();
        }
    }

    private void updateMspt(MinecraftServer srv) {
        double prev = this.currentMspt;
        double next = srv.getCurrentSmoothedTickTime();
        this.currentMspt = next;
        Policy pol = this.activePolicy;
        if (WorldQueryCodec.shouldPauseTerrain(prev, pol) && !WorldQueryCodec.shouldPauseTerrain(next, pol)) {
            queue.signal();
        }
    }

    private void ensureWorkersStarted() {
        synchronized (workerLock) {
            if (!workers.isEmpty() && !workersStopped) {
                return;
            }
            workersStopped = false;
            int count = WorldQueryCodec.defaultMaxConcurrent(Runtime.getRuntime().availableProcessors());
            for (int i = 0; i < count; i++) {
                Thread t = new Thread(this::workerLoop, "marrow-world-query-" + THREAD_SEQ.getAndIncrement());
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY + 1);
                workers.add(t);
                t.start();
            }
        }
    }

    private static ServerLevel resolveLevel(MinecraftServer srv, int dimId) {
        if (dimId == 0) {
            return srv.overworld();
        }
        if (dimId == -1) {
            return srv.getLevel(Level.NETHER);
        }
        if (dimId == 1) {
            return srv.getLevel(Level.END);
        }
        for (ServerLevel lvl : srv.getAllLevels()) {
            if (Mc264Adapter.dimensionId(lvl) == dimId) {
                return lvl;
            }
        }
        return null;
    }

    private void processDeferredLoaded(MinecraftServer srv) {
        int encoded = 0;
        long ep = epoch.get();
        while (encoded < MAX_LOADED_ENCODES_PER_TICK && !deferredLoaded.isEmpty()) {
            Request req = deferredLoaded.pollFirst();
            if (req == null) {
                break;
            }
            if (handleSavedChunkOnServer(srv, req, ep, true)) {
                encoded++;
            }
        }
    }

    private void drainReqRing(MinecraftServer srv) {
        long ep = epoch.get();
        int loadedEncoded = 0;
        for (int i = 0; i < MAX_REQ_DRAIN_PER_TICK; i++) {
            byte[] raw = runtime.pollWorldQueryReq();
            if (raw == null) {
                break;
            }
            Request req = WorldQueryCodec.decodeRequest(raw);
            if (req == null) {
                continue;
            }
            switch (req.op()) {
                case WorldQueryCodec.REQ_CANCEL_ALL -> {
                    ep = epoch.incrementAndGet();
                    queue.cancelAll();
                    readyTags.clear();
                    deferredLoaded.clear();
                    clearPendingResponses();
                }
                case WorldQueryCodec.REQ_CANCEL -> {
                    if (req.id() == 0L) {
                        queue.cancelMod(req.modSlot());
                        deferredLoaded.removeIf(r -> r.modSlot() == req.modSlot());
                        dropPendingResponsesForMod(req.modSlot());
                    } else {
                        queue.cancel(req.id(), req.modSlot());
                        deferredLoaded.removeIf(r -> r.id() == req.id() && r.modSlot() == req.modSlot());
                        dropPendingResponse(req.id(), req.modSlot());
                    }
                }
                case WorldQueryCodec.REQ_REGIONS -> handleRegionsOnServer(srv, req, ep);
                case WorldQueryCodec.REQ_REGION_MASK -> handleRegionMaskOnServer(srv, req, ep);
                case WorldQueryCodec.REQ_SAVED_CHUNK -> {
                    boolean canEncodeNow = loadedEncoded < MAX_LOADED_ENCODES_PER_TICK;
                    if (handleSavedChunkOnServer(srv, req, ep, canEncodeNow)) {
                        loadedEncoded++;
                    }
                }
                case WorldQueryCodec.REQ_TERRAIN_SAMPLE -> handleTerrainSampleOnServer(srv, req, ep);
                default -> {
                    // Already rejected by decodeRequest.
                }
            }
        }
    }

    private void handleRegionsOnServer(MinecraftServer srv, Request req, long ep) {
        ServerLevel level = resolveLevel(srv, req.dim());
        if (level == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_REGIONS,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return;
        }
        Path regionDir = REGION_DIRS.get(level);
        if (regionDir == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_REGIONS,
                WorldQueryCodec.STATUS_OK, 0, 0, 0, 0, req.dim());
            return;
        }
        WorkItem item = new WorkItem(req, ep, level, regionDir, null, null, 0, null);
        offerOrError(item, WorldQueryCodec.KIND_REGIONS, 0);
    }

    private void handleRegionMaskOnServer(MinecraftServer srv, Request req, long ep) {
        ServerLevel level = resolveLevel(srv, req.dim());
        if (level == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_REGION_MASK,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return;
        }
        byte[] loadedMask = snapshotLoadedRegionMask(level, req.x(), req.z());
        Path regionDir = REGION_DIRS.get(level);
        WorkItem item = new WorkItem(req, ep, level, regionDir, loadedMask, null, 0, null);
        offerOrError(item, WorldQueryCodec.KIND_REGION_MASK, 0);
    }

    private static byte[] snapshotLoadedRegionMask(ServerLevel level, int rx, int rz) {
        if (rx < MIN_REGION_COORD_FOR_CHUNK || rx > MAX_REGION_COORD_FOR_CHUNK
            || rz < MIN_REGION_COORD_FOR_CHUNK || rz > MAX_REGION_COORD_FOR_CHUNK) {
            return null;
        }
        ServerChunkCache cache = level.getChunkSource();
        if (cache.chunkMap.size() == 0) {
            return null;
        }
        int baseX = rx << 5;
        int baseZ = rz << 5;
        byte[] mask = null;
        for (int lz = 0; lz < 32; lz++) {
            int cz = baseZ + lz;
            for (int lx = 0; lx < 32; lx++) {
                if (cache.getChunkNow(baseX + lx, cz) != null) {
                    if (mask == null) {
                        mask = new byte[WorldQueryCodec.REGION_MASK_BYTES];
                    }
                    WorldQueryCodec.setRegionMaskBit(mask, lx, lz);
                }
            }
        }
        return mask;
    }

    /** Returns {@code true} when a loaded chunk was encoded directly on the server thread. */
    private boolean handleSavedChunkOnServer(MinecraftServer srv, Request req, long ep, boolean allowEncodeNow) {
        ServerLevel level = resolveLevel(srv, req.dim());
        if (level == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_SAVED_CHUNK,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return false;
        }
        ServerChunkCache cache = level.getChunkSource();
        LevelChunk loaded = cache.getChunkNow(req.x(), req.z());
        if (loaded != null) {
            int statusIdx = loaded.getPersistedStatus().getIndex();
            if (statusIdx < req.param0()) {
                enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_BELOW_MIN, statusIdx, 0, 0, 0, req.dim());
                return false;
            }
            if (!allowEncodeNow) {
                deferredLoaded.addLast(req);
                return false;
            }
            boolean noLight = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_LIGHT) != 0;
            boolean noBiomes = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_BIOMES) != 0;
            int mcsFlags = ChunkSnapshotCodec.FLAG_FROM_LOADED;
            if (!noLight && loaded.isLightCorrect()) {
                mcsFlags |= ChunkSnapshotCodec.FLAG_LIGHT_CORRECT;
            }
            try {
                Registry<Biome> biomeReg = noBiomes
                    ? null
                    : level.registryAccess().lookup(Registries.BIOME).orElse(null);
                byte[] mcs1 = encodeLoadedChunk(
                    serverEncoder(), level, loaded, req.dim(), req.x(), req.z(),
                    mcsFlags, statusIdx, ChunkSnapshotCodec.ACCURACY_EXACT_LOADED,
                    noLight, noBiomes, biomeReg
                );
                enqueueDone(
                    req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_OK, statusIdx, ChunkSnapshotCodec.ACCURACY_EXACT_LOADED,
                    0, mcsFlags, req.dim(), (short) 0, (short) 0, 0L, mcs1
                );
            } catch (RuntimeException e) {
                enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_ERR, statusIdx, 0, 0, 0, req.dim());
            }
            return true;
        }
        boolean noBiomes = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_BIOMES) != 0;
        Registry<Biome> biomeReg = noBiomes
            ? null
            : level.registryAccess().lookup(Registries.BIOME).orElse(null);
        int curDv = SharedConstants.getCurrentVersion().dataVersion().version();
        CompoundTag dfuCtx = null;
        if ((req.flags() & WorldQueryCodec.SAVED_FLAG_ALLOW_UPGRADE) != 0) {
            dfuCtx = ChunkMap.getChunkDataFixContextTag(
                level.dimension(),
                cache.getGenerator().getTypeNameForDataFixer()
            );
        }
        WorkItem item = new WorkItem(req, ep, level, null, null, biomeReg, curDv, dfuCtx);
        offerOrError(item, WorldQueryCodec.KIND_SAVED_CHUNK, req.priority());
        return false;
    }

    private void handleTerrainSampleOnServer(MinecraftServer srv, Request req, long ep) {
        Policy pol = this.activePolicy;
        boolean isFeatures = req.param0() == WorldQueryCodec.DETAIL_FEATURES;
        if (!pol.enabled()
            || (isFeatures && !WorldQueryCodec.isFeaturesAllowed(pol))
            || !WorldQueryCodec.isValidTerrainSampleReq(
                req.x(), req.z(), req.param0(), req.step(), req.countX(), req.countZ(), req.flags())) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            return;
        }
        ServerLevel level = resolveLevel(srv, req.dim());
        if (level == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return;
        }
        if ((req.flags() & WorldQueryCodec.TERRAIN_FLAG_SKIP_VANILLA) != 0) {
            ChunkGenerator generator = level.getChunkSource().getGenerator();
            short sea16 = WorldQueryCodec.clampI16(generator.getSeaLevel());
            short minY16 = WorldQueryCodec.clampI16(level.getMinY());
            boolean isTerrain = req.param0() == WorldQueryCodec.DETAIL_TERRAIN;
            int statusIdx = isFeatures
                ? ChunkStatus.FEATURES.getIndex()
                : (isTerrain ? ChunkStatus.TERRAIN.getIndex() : 0);
            int accuracy = isFeatures
                ? ChunkSnapshotCodec.ACCURACY_FEATURES
                : (isTerrain
                    ? ChunkSnapshotCodec.ACCURACY_TERRAIN_NO_FEATURES
                    : WorldQueryCodec.MTS1_ACCURACY_BASE_NOISE);
            int flags = (isFeatures || isTerrain)
                ? ChunkSnapshotCodec.FLAG_PREVIEW_ONLY
                : WorldQueryCodec.MTS1_FLAG_PREVIEW_ONLY;
            enqueueDone(
                req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_OK, statusIdx, accuracy,
                0, flags, req.dim(), sea16, minY16, level.getSeed(), null
            );
            return;
        }
        Registry<Biome> biomeReg = level.registryAccess().lookup(Registries.BIOME).orElse(null);
        if (isFeatures) {
            WorldOptions worldOpts = srv.getWorldGenSettings().options();
            boolean genStructures = !SharedConstants.DEBUG_DISABLE_STRUCTURES
                && worldOpts != null && worldOpts.generateStructures()
                && pol.featuresStructureRadius() > 0;
            if (genStructures) {
                // ChunkGeneratorStructureState.ensureStructuresGenerated is unsynchronized in 26.4.1;
                // initialize ring-position futures on the server thread before handing off to workers.
                level.getChunkSource().getGeneratorState().ensureStructuresGenerated();
            }
            Difficulty diff = level.getDifficulty();
            WorkItem item = new WorkItem(
                req, ep, level, null, null, biomeReg, 0, null, worldOpts, diff, genStructures);
            offerOrError(item, WorldQueryCodec.KIND_TERRAIN_SAMPLE, req.priority(), true, pol.featuresMaxQueued());
            return;
        }
        WorkItem item = new WorkItem(req, ep, level, null, null, biomeReg, 0, null);
        offerOrError(item, WorldQueryCodec.KIND_TERRAIN_SAMPLE, req.priority());
    }

    private void offerOrError(WorkItem item, int kind, int priority) {
        offerOrError(item, kind, priority, false, WorldQueryCodec.MAX_QUEUED_GLOBAL);
    }

    private void offerOrError(WorkItem item, int kind, int priority, boolean features, int maxFeaturesActive) {
        Request req = item.req();
        QueuedTask<WorkItem> task = queue.offer(
            req.id(), req.modSlot(), kind, priority, features, maxFeaturesActive, item);
        if (task == null) {
            enqueueStatus(req.id(), req.modSlot(), item.epoch(), kind,
                WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            return;
        }
        ensureWorkersStarted();
    }

    private boolean isStale(QueuedTask<WorkItem> task) {
        return workersStopped || task.isCancelled() || task.payload().epoch() != epoch.get();
    }

    private void workerLoop() {
        ChunkSnapshotCodec.Encoder encoder = new ChunkSnapshotCodec.Encoder();
        while (!workersStopped && !Thread.currentThread().isInterrupted()) {
            try {
                // 1. Drain completed async chunkMap.read() tags first so I/O pipelines cleanly.
                ReadyTag ready = readyTags.poll();
                if (ready != null) {
                    try {
                        processReadyTag(encoder, ready);
                    } finally {
                        queue.finish(ready.task());
                    }
                    continue;
                }

                // 2. Pop next highest-priority task (pausing terrain when MSPT > maxMspt).
                QueuedTask<WorkItem> task = queue.awaitNext(
                    WORKER_WAIT_MS,
                    () -> WorldQueryCodec.shouldPauseTerrain(currentMspt, activePolicy),
                    () -> featuresInFlight.get() >= activePolicy.featuresMaxConcurrent(),
                    () -> pendingRespBytes.get() >= PENDING_RESP_PAUSE_BYTES,
                    () -> workersStopped || !readyTags.isEmpty()
                );
                if (task == null) {
                    continue;
                }
                if (isStale(task)) {
                    queue.finish(task);
                    continue;
                }
                boolean asyncOwned = false;
                try {
                    switch (task.kind()) {
                        case WorldQueryCodec.KIND_REGIONS -> runRegions(task);
                        case WorldQueryCodec.KIND_REGION_MASK -> runRegionMask(task);
                        case WorldQueryCodec.KIND_SAVED_CHUNK -> asyncOwned = startSavedChunkRead(task);
                        case WorldQueryCodec.KIND_TERRAIN_SAMPLE -> runTerrainSample(encoder, task);
                        default -> {
                            // Unreachable.
                        }
                    }
                } finally {
                    if (!asyncOwned) {
                        queue.finish(task);
                    }
                }
            } catch (InterruptedException e) {
                if (workersStopped) {
                    break;
                }
            } catch (Throwable t) {
                if (t instanceof Error err && !(t instanceof AssertionError)) {
                    throw err;
                }
                runtime.diagnostics().warn("WORLD_QUERY_WORKER_ERR", "World query worker error: " + t.getMessage());
            }
        }
    }

    private void runRegions(QueuedTask<WorkItem> task) {
        WorkItem item = task.payload();
        Request req = item.req();
        try {
            List<RegionCoord> regions = WorldQueryCodec.listRegionFiles(item.regionDir());
            if (isStale(task)) {
                return;
            }
            byte[] encoded = WorldQueryCodec.encodeRegionList(regions);
            if (encoded == null) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGIONS,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGIONS,
                WorldQueryCodec.STATUS_OK, 0, 0, regions.size(), 0,
                req.dim(), (short) 0, (short) 0, 0L, encoded
            );
        } catch (Exception e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGIONS,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        }
    }

    private void runRegionMask(QueuedTask<WorkItem> task) {
        WorkItem item = task.payload();
        Request req = item.req();
        try {
            RegionMaskResult res = WorldQueryCodec.readRegionMask(
                item.regionDir(), req.x(), req.z(), item.loadedMask128()
            );
            if (isStale(task)) {
                return;
            }
            if (!res.exists()) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGION_MASK,
                    WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGION_MASK,
                WorldQueryCodec.STATUS_OK, 0, 0, res.presentCount(), 0,
                req.dim(), (short) 0, (short) 0, 0L, res.mask128()
            );
        } catch (Exception e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGION_MASK,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        }
    }

    /**
     * Issues a non-blocking {@code SimpleRegionStorage.read(ChunkPos)} bounded to
     * {@link WorldQueryCodec#MAX_CONCURRENT_READS} ({@code 8}) concurrent calls.
     * Returns {@code true} when {@code queue.finish(task)} is transferred to {@link #readyTags}.
     */
    private boolean startSavedChunkRead(QueuedTask<WorkItem> task) throws InterruptedException {
        while (!readSemaphore.tryAcquire(STAGE_POLL_MS, TimeUnit.MILLISECONDS)) {
            if (isStale(task)) {
                return false;
            }
            ReadyTag ready = readyTags.poll();
            if (ready != null) {
                ChunkSnapshotCodec.Encoder tmp = new ChunkSnapshotCodec.Encoder();
                try {
                    processReadyTag(tmp, ready);
                } finally {
                    queue.finish(ready.task());
                }
            }
        }
        if (isStale(task)) {
            readSemaphore.release();
            return false;
        }
        WorkItem item = task.payload();
        Request req = item.req();
        ChunkMap chunkMap = item.level().getChunkSource().chunkMap;
        CompletableFuture<Optional<CompoundTag>> fut;
        try {
            fut = chunkMap.read(new ChunkPos(req.x(), req.z()));
        } catch (RuntimeException e) {
            readSemaphore.release();
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
            return false;
        }
        AtomicBoolean released = new AtomicBoolean();
        task.setOnCancel(() -> fut.cancel(false));
        fut.whenComplete((opt, err) -> {
            if (released.compareAndSet(false, true)) {
                readSemaphore.release();
            }
            if (isStale(task)) {
                queue.finish(task);
                return;
            }
            CompoundTag tag = (err == null && opt != null) ? opt.orElse(null) : null;
            readyTags.add(new ReadyTag(task, tag, err));
            queue.signal();
        });
        return true;
    }

    private void processReadyTag(ChunkSnapshotCodec.Encoder encoder, ReadyTag ready) {
        QueuedTask<WorkItem> task = ready.task();
        if (isStale(task)) {
            return;
        }
        WorkItem item = task.payload();
        Request req = item.req();
        if (ready.error() != null) {
            enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            return;
        }
        CompoundTag tag = ready.tag();
        if (tag == null) {
            enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return;
        }
        try {
            int rawDv = NbtUtils.getDataVersion(tag, -1);
            int curDv = item.currentDataVersion();
            DataVersionAction action = WorldQueryCodec.classifyDataVersion(rawDv, curDv, req.flags());
            int mcsFlags = 0;
            switch (action) {
                case NEWER_VERSION -> {
                    enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                        WorldQueryCodec.STATUS_NEWER_VERSION, 0, 0,
                        WorldQueryCodec.sanitizeDataVersionAux(rawDv), 0, req.dim());
                    return;
                }
                case OLD_VERSION -> {
                    enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                        WorldQueryCodec.STATUS_OLD_VERSION, 0, 0,
                        WorldQueryCodec.sanitizeDataVersionAux(rawDv), 0, req.dim());
                    return;
                }
                case UPGRADE -> {
                    // In-memory DFU only (SimpleRegionStorage.upgradeChunkTag injects and removes
                    // the datafixing context tag). NEVER call write().
                    ChunkMap chunkMap = item.level().getChunkSource().chunkMap;
                    CompoundTag ctxCopy = item.dataFixContext() != null ? item.dataFixContext().copy() : null;
                    tag = chunkMap.upgradeChunkTag(tag, -1, ctxCopy, curDv);
                    mcsFlags |= ChunkSnapshotCodec.FLAG_UPGRADED_DFU;
                }
                case CURRENT -> {
                    // Parse directly.
                }
            }
            if (isStale(task)) {
                return;
            }
            ChunkStatus preStatus = SerializableChunkData.getChunkStatusFromTag(tag);
            if (preStatus != null && preStatus.getIndex() < req.param0()) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_BELOW_MIN, preStatus.getIndex(), 0, 0, 0, req.dim());
                return;
            }
            ServerLevel level = item.level();
            // NEVER call SerializableChunkData.read(...) because it mutates PoiManager.
            SerializableChunkData parsed = SerializableChunkData.parse(
                level, level.palettedContainerFactory(), tag
            );
            if (parsed == null) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
                return;
            }
            int statusIdx = parsed.chunkStatus().getIndex();
            if (statusIdx < req.param0()) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_BELOW_MIN, statusIdx, 0, 0, 0, req.dim());
                return;
            }
            if (isStale(task)) {
                return;
            }
            boolean noLight = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_LIGHT) != 0;
            boolean noBiomes = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_BIOMES) != 0;
            if (!noLight && parsed.lightCorrect()) {
                mcsFlags |= ChunkSnapshotCodec.FLAG_LIGHT_CORRECT;
            }
            byte[] mcs1 = encodeParsedChunk(
                encoder, level, parsed, req.dim(), req.x(), req.z(),
                mcsFlags, statusIdx, noLight, noBiomes, item.biomeReg()
            );
            if (isStale(task)) {
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                WorldQueryCodec.STATUS_OK, statusIdx, ChunkSnapshotCodec.ACCURACY_SAVED_DISK,
                0, mcsFlags, req.dim(), (short) 0, (short) 0, 0L, mcs1
            );
        } catch (RuntimeException e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        }
    }

    private void runTerrainSample(ChunkSnapshotCodec.Encoder encoder, QueuedTask<WorkItem> task)
        throws InterruptedException {
        WorkItem item = task.payload();
        Request req = item.req();
        if (req.param0() == WorldQueryCodec.DETAIL_FAST_GRID) {
            runFastGrid(task);
        } else if (req.param0() == WorldQueryCodec.DETAIL_TERRAIN) {
            runDetailTerrain(encoder, task);
        } else if (req.param0() == WorldQueryCodec.DETAIL_FEATURES) {
            runDetailFeatures(encoder, task);
        } else {
            enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
        }
    }

    private void runFastGrid(QueuedTask<WorkItem> task) {
        WorkItem item = task.payload();
        Request req = item.req();
        ServerLevel level = item.level();
        ServerChunkCache cache = level.getChunkSource();
        ChunkGenerator generator = cache.getGenerator();
        RandomState randomState = cache.randomState();
        Registry<Biome> biomeReg = item.biomeReg();

        int originX = req.x();
        int originZ = req.z();
        int step = req.step();
        int countX = req.countX();
        int countZ = req.countZ();
        int minY = level.getMinY();
        int seaLevel = generator.getSeaLevel();
        short minY16 = WorldQueryCodec.clampI16(minY);
        short sea16 = WorldQueryCodec.clampI16(seaLevel);
        int emptyY = minY - 1;

        byte[] out = new byte[WorldQueryCodec.MTS1_HEADER_BYTES
            + countX * countZ * WorldQueryCodec.MTS1_RECORD_BYTES];
        WorldQueryCodec.writeMts1Header(
            out, 0,
            WorldQueryCodec.MTS1_FLAG_PREVIEW_ONLY,
            req.dim(), originX, originZ, step, countX, countZ,
            WorldQueryCodec.MTS1_ACCURACY_BASE_NOISE,
            sea16, minY16
        );

        DensityBufferPool pool = null;
        try {
            pool = randomState.acquireDensityBufferPool();
            SamplerContext samplerCtx = SamplerContext.builder()
                .enableCaches()
                .useBufferArena(pool)
                .build();
            Climate.Sampler climateSampler = randomState.createClimateSampler(samplerCtx);
            NoiseBiomeResolver biomeResolver = generator.getBiomeSource().createResolver(climateSampler);

            // In MC 26.4.1 NoiseColumn.SOLID is null and surface blocks come from MaterialRule
            // (or FlatLevelGeneratorSettings.getLayers() for flat worlds). Compile the real rule
            // once over the strided 2D sample grid (<= 1024 points); never fake a biome table.
            MaterialRuleContext ruleCtx = null;
            RuleEvaluator ruleEval = null;
            List<BlockState> flatLayers = null;
            if (generator instanceof NoiseBasedChunkGenerator nbcg) {
                NoiseGeneratorSettings settings = nbcg.generatorSettings().value();
                DensityVolume gridVol = new DensityVolume(
                    countX, 1, countZ, originX, minY, originZ, step, 1, step
                );
                BiomeResolver blockBiomeResolver =
                    (bx, by, bz) -> biomeResolver.getNoiseBiome(bx >> 2, by >> 2, bz >> 2);
                ruleCtx = new MaterialRuleContext(
                    randomState.materialSystem(),
                    randomState,
                    gridVol,
                    randomState.samplersWithContext(samplerCtx),
                    blockBiomeResolver,
                    nbcg.getBiomeSource().possibleBiomes()
                );
                ruleEval = settings.materialRule().value().compile(ruleCtx);
            } else if (generator instanceof FlatLevelSource flat) {
                flatLayers = flat.settings().getLayers();
            }

            for (int iz = 0; iz < countZ; iz++) {
                if (isStale(task)) {
                    return;
                }
                int wz = originZ + iz * step;
                for (int ix = 0; ix < countX; ix++) {
                    int wx = originX + ix * step;
                    NoiseColumn col = generator.getBaseColumn(wx, wz, level, randomState);
                    int surfaceY = emptyY;
                    int floorY = emptyY;
                    int floorIdx = -1;
                    BlockState floorBlock = null;
                    int fluidState = 0;
                    int waterHeight = Integer.MIN_VALUE;
                    boolean sawSurface = false;

                    int topIdx = col.topIndexY();
                    for (int yi = topIdx; yi >= 0; yi--) {
                        BlockState st = col.getBlockForIndex(yi);
                        if (st == NoiseColumn.AIR || (st != NoiseColumn.SOLID && st.isAir())) {
                            waterHeight = Integer.MIN_VALUE;
                            continue;
                        }
                        int by = col.blockY(yi);
                        if (!sawSurface) {
                            sawSurface = true;
                            surfaceY = by;
                            if (st != NoiseColumn.SOLID && !st.getFluidState().isEmpty()) {
                                fluidState = encodeBlockStateId(st);
                            }
                        }
                        if (st == NoiseColumn.SOLID || st.getFluidState().isEmpty()) {
                            floorY = by;
                            floorIdx = yi;
                            floorBlock = st;
                            break;
                        }
                        if (waterHeight == Integer.MIN_VALUE) {
                            waterHeight = by + 1;
                        }
                    }

                    int topState = 0;
                    if (floorIdx >= 0) {
                        if (floorBlock != NoiseColumn.SOLID) {
                            topState = encodeBlockStateId(floorBlock);
                        } else if (flatLayers != null) {
                            int li = floorY - minY;
                            if (li >= 0 && li < flatLayers.size()) {
                                topState = encodeBlockStateId(flatLayers.get(li));
                            }
                        } else if (ruleEval != null && ruleCtx != null) {
                            int ceilBelow = col.getCeilingBelowIndex(floorIdx);
                            int stoneDepthBelow = floorIdx - ceilBelow + 1;
                            ruleCtx.updateXZ(wx, wz, col.surfaceGradientX(), col.surfaceGradientZ());
                            ruleCtx.updateY(1, stoneDepthBelow, waterHeight, floorY);
                            topState = encodeBlockStateId(ruleEval.tryApply(wx, floorY, wz));
                        }
                    }

                    int sampleY = sawSurface ? Math.max(minY, surfaceY) : minY;
                    Holder<Biome> biome = biomeResolver.getNoiseBiome(wx >> 2, sampleY >> 2, wz >> 2);
                    int biomeId = encodeBiomeId(biomeReg, biome);

                    int recOff = WorldQueryCodec.MTS1_HEADER_BYTES
                        + (iz * countX + ix) * WorldQueryCodec.MTS1_RECORD_BYTES;
                    WorldQueryCodec.writeMts1Record(
                        out, recOff,
                        WorldQueryCodec.clampI16(surfaceY),
                        WorldQueryCodec.clampI16(floorY),
                        topState, fluidState, biomeId
                    );
                }
            }
            if (isStale(task)) {
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_OK, 0, WorldQueryCodec.MTS1_ACCURACY_BASE_NOISE,
                0, WorldQueryCodec.MTS1_FLAG_PREVIEW_ONLY,
                req.dim(), sea16, minY16, level.getSeed(), out
            );
        } catch (RuntimeException e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        } finally {
            if (pool != null) {
                randomState.releaseDensityBufferPool(pool);
            }
        }
    }

    private void runDetailTerrain(ChunkSnapshotCodec.Encoder encoder, QueuedTask<WorkItem> task)
        throws InterruptedException {
        Semaphore sem = this.terrainSemaphore;
        while (!sem.tryAcquire(STAGE_POLL_MS, TimeUnit.MILLISECONDS)) {
            if (isStale(task)) {
                return;
            }
        }
        AtomicBoolean permitHeld = new AtomicBoolean(true);
        AtomicBoolean permitDeferredToFuture = new AtomicBoolean(false);
        WorkItem item = task.payload();
        Request req = item.req();
        ServerLevel level = item.level();
        try {
            if (isStale(task)) {
                return;
            }
            int cx = req.x();
            int cz = req.z();
            ChunkPos pos = new ChunkPos(cx, cz);
            ServerChunkCache cache = level.getChunkSource();
            ChunkGenerator generator = cache.getGenerator();
            RandomState randomState = cache.randomState();
            PalettedContainerFactory factory = level.palettedContainerFactory();

            ProtoChunk proto = new ProtoChunk(pos, UpgradeData.EMPTY, level, factory, null);

            // Stage 1: NOISE_BIOMES (with Blender.empty(), zero neighbor chunk loads).
            ChunkAccess afterNoise = awaitStage(
                generator.createNoiseBiomes(randomState, Blender.empty(), proto, factory),
                task, sem, permitHeld, permitDeferredToFuture
            );
            if (afterNoise == null || isStale(task)) {
                return;
            }

            // Stage 2: BIOMES (CachedChunkBiomeResolver reads a 1-quart halo into adjacent chunks;
            // answer in-chunk quarts from proto's NoiseBiomeChunk and border quarts from BiomeSource).
            NoiseBiomeChunk nbc = proto.getNoiseBiomeChunk();
            NoiseBiomeResolver borderResolver = generator.getBiomeSource().createCachingResolver(randomState);
            NoiseBiomeResolver combinedResolver = (qx, qy, qz) ->
                (nbc != null && (qx >> 2) == cx && (qz >> 2) == cz)
                    ? nbc.getNoiseBiome(qx, qy, qz)
                    : borderResolver.getNoiseBiome(qx, qy, qz);
            ChunkAccess afterBiomes = awaitStage(
                generator.createBiomes(combinedResolver, randomState, proto),
                task, sem, permitHeld, permitDeferredToFuture
            );
            if (afterBiomes == null || isStale(task)) {
                return;
            }
            proto.setPersistedStatus(ChunkStatus.BIOMES);

            // Stage 3: TERRAIN.
            // NoiseBasedChunkGenerator.buildTerrain passes WorldGenRegion solely to
            // generateCarvingMask, which explicitly handles null by querying NoiseBiomeResolver
            // directly instead of requiring a 17x17 halo of neighbor chunks. StructureManager
            // receives an isolated 1x1 WorldGenRegion so Beardifier sees empty structure refs.
            ChunkStep terrainStep = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.TERRAIN);
            StaticCache2D<GenerationChunkHolder> centerCache = StaticCache2D.create(
                cx, cz, 0, (x, z) -> new IsolatedChunkHolder(pos, proto, ChunkStatus.BIOMES)
            );
            WorldGenRegion centerRegion = new WorldGenRegion(level, centerCache, terrainStep, proto);
            StructureManager structureManager = level.structureManager().forWorldGenRegion(centerRegion);

            WorldGenRegion buildRegion;
            if (generator instanceof NoiseBasedChunkGenerator) {
                buildRegion = null;
            } else if (generator instanceof FlatLevelSource || generator instanceof DebugLevelSource) {
                buildRegion = centerRegion;
            } else {
                int radius = terrainStep.directDependencies().getRadius();
                StaticCache2D<GenerationChunkHolder> haloCache = StaticCache2D.create(
                    cx, cz, radius, (x, z) -> {
                        if (x == cx && z == cz) {
                            return new IsolatedChunkHolder(pos, proto, ChunkStatus.BIOMES);
                        }
                        ChunkPos hp = new ChunkPos(x, z);
                        ProtoChunk empty = new ProtoChunk(hp, UpgradeData.EMPTY, level, factory, null);
                        empty.setPersistedStatus(ChunkStatus.STRUCTURE_STARTS);
                        return new IsolatedChunkHolder(hp, empty, ChunkStatus.STRUCTURE_STARTS);
                    }
                );
                buildRegion = new WorldGenRegion(level, haloCache, terrainStep, proto);
            }

            Set<Holder<Biome>> biomes = proto.collectBiomesInPalette(new HashSet<>());
            ChunkAccess built = awaitStage(
                generator.buildTerrain(proto, Blender.empty(), randomState, structureManager, buildRegion, biomes),
                task, sem, permitHeld, permitDeferredToFuture
            );
            if (built == null || isStale(task)) {
                return;
            }
            // Release Util.backgroundExecutor() concurrency permit before encoding MCS1.
            if (permitHeld.compareAndSet(true, false)) {
                sem.release();
            }

            proto.setPersistedStatus(ChunkStatus.TERRAIN);
            int statusIdx = ChunkStatus.TERRAIN.getIndex();
            int mcsFlags = ChunkSnapshotCodec.FLAG_PREVIEW_ONLY;
            byte[] mcs1 = encodeLoadedChunk(
                encoder, level, built, req.dim(), cx, cz,
                mcsFlags, statusIdx, ChunkSnapshotCodec.ACCURACY_TERRAIN_NO_FEATURES,
                true, false, item.biomeReg()
            );
            if (isStale(task)) {
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_OK, statusIdx, ChunkSnapshotCodec.ACCURACY_TERRAIN_NO_FEATURES,
                0, mcsFlags, req.dim(),
                WorldQueryCodec.clampI16(generator.getSeaLevel()),
                WorldQueryCodec.clampI16(level.getMinY()),
                level.getSeed(),
                mcs1
            );
        } catch (RuntimeException | ExecutionException e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        } finally {
            task.setOnCancel(null);
            if (!permitDeferredToFuture.get() && permitHeld.compareAndSet(true, false)) {
                sem.release();
            }
        }
    }

    private void runDetailFeatures(ChunkSnapshotCodec.Encoder encoder, QueuedTask<WorkItem> task)
        throws InterruptedException {
        WorkItem item = task.payload();
        Request req = item.req();
        Policy pol = this.activePolicy;
        if (!WorldQueryCodec.isFeaturesAllowed(pol)) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
            return;
        }
        // Acquire featuresSemaphore before terrainSemaphore (fixed lock order, no inversion).
        Semaphore fSem = this.featuresSemaphore;
        while (!fSem.tryAcquire(STAGE_POLL_MS, TimeUnit.MILLISECONDS)) {
            if (isStale(task)) {
                return;
            }
        }
        featuresInFlight.incrementAndGet();
        Semaphore tSem = this.terrainSemaphore;
        boolean gotTerrain = false;
        try {
            while (!tSem.tryAcquire(STAGE_POLL_MS, TimeUnit.MILLISECONDS)) {
                if (isStale(task)) {
                    return;
                }
            }
            gotTerrain = true;
        } finally {
            if (!gotTerrain) {
                fSem.release();
                featuresInFlight.decrementAndGet();
                queue.signal();
            }
        }

        AtomicBoolean permitsHeld = new AtomicBoolean(true);
        AtomicBoolean permitDeferredToFuture = new AtomicBoolean(false);
        Runnable releasePermits = () -> {
            if (permitsHeld.compareAndSet(true, false)) {
                tSem.release();
                fSem.release();
                featuresInFlight.decrementAndGet();
                queue.signal();
            }
        };
        ServerLevel level = item.level();
        try {
            if (isStale(task)) {
                return;
            }
            pol = this.activePolicy;
            if (!WorldQueryCodec.isFeaturesAllowed(pol)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
                return;
            }
            long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(pol.featuresTimeoutMs());
            int cx = req.x();
            int cz = req.z();
            FeaturePreviewResult res = generateFeaturesPreview(
                level,
                cx,
                cz,
                item.worldOptions(),
                item.difficulty(),
                item.generateStructures(),
                pol.featuresStructureRadius(),
                () -> isStale(task),
                true,
                deadlineNanos,
                releasePermits,
                permitDeferredToFuture
            );
            if (res.outcome() == FeaturePreviewOutcome.CANCELLED || isStale(task)) {
                return;
            }
            if (res.outcome() == FeaturePreviewOutcome.TIMED_OUT) {
                enqueueStatus(
                    req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0,
                    ChunkSnapshotCodec.FLAG_PREVIEW_ONLY | ChunkSnapshotCodec.FLAG_PREVIEW_PARTIAL,
                    req.dim()
                );
                return;
            }
            if (res.outcome() != FeaturePreviewOutcome.OK || res.center() == null) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
                return;
            }
            // Release concurrency permits before encoding MCS1 (scratch halo is already out of scope).
            releasePermits.run();

            int statusIdx = ChunkStatus.FEATURES.getIndex();
            int mcsFlags = res.mcsFlags();
            byte[] mcs1 = encodeLoadedChunk(
                encoder, level, res.center(), req.dim(), cx, cz,
                mcsFlags, statusIdx, ChunkSnapshotCodec.ACCURACY_FEATURES,
                true, false, item.biomeReg()
            );
            if (isStale(task)) {
                return;
            }
            ChunkGenerator generator = level.getChunkSource().getGenerator();
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_OK, statusIdx, ChunkSnapshotCodec.ACCURACY_FEATURES,
                0, mcsFlags, req.dim(),
                WorldQueryCodec.clampI16(generator.getSeaLevel()),
                WorldQueryCodec.clampI16(level.getMinY()),
                level.getSeed(),
                mcs1
            );
        } catch (RuntimeException | ExecutionException e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        } finally {
            task.setOnCancel(null);
            if (!permitDeferredToFuture.get()) {
                releasePermits.run();
            }
        }
    }

    /**
     * Generates a single throwaway {@link ProtoChunk} at {@code (cx, cz)} through
     * {@link ChunkStatus#FEATURES} inside a strictly isolated scratch {@link IsolatedWorldGenRegion}.
     *
     * <p>Allocates a 3x3 {@code TERRAIN} ring (9 chunks), at most one {@link ProtoChunk} per outer
     * chunk in {@code [-structureRadius..structureRadius]} that actually produces a
     * {@link StructureStart}, and one per-query empty placeholder for the remaining read-only
     * slots of the 17x17 {@code STRUCTURE_STARTS} halo. Never calls
     * {@code ServerLevel.onStructureStartsAvailable}, {@code ServerLevel.updatePOIOnBlockStateChange},
     * {@code ChunkStatusTasks}, or {@code ChunkMap}.
     */
    static FeaturePreviewResult generateFeaturesPreview(
        ServerLevel level,
        int cx,
        int cz,
        WorldOptions worldOptions,
        Difficulty difficulty,
        boolean generateStructures,
        int policyStructureRadius,
        BooleanSupplier cancelled,
        boolean hasDeadline,
        long deadlineNanos,
        Runnable releasePermits,
        AtomicBoolean permitDeferredToFuture
    ) throws InterruptedException, ExecutionException {
        ChunkStep featuresStep = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES);
        int haloRadius = featuresStep.directDependencies().getRadius();
        int terrainRadius = featuresStep.directDependencies().getRadiusOf(ChunkStatus.TERRAIN);
        if (haloRadius > WorldQueryCodec.FEATURES_HALO_RADIUS
            || terrainRadius > WorldQueryCodec.FEATURES_TERRAIN_RADIUS
            || featuresStep.blockStateWriteRadius() > WorldQueryCodec.FEATURES_TERRAIN_RADIUS) {
            return new FeaturePreviewResult(FeaturePreviewOutcome.ERROR, null, 0);
        }
        if (cx < WorldQueryCodec.FEATURES_MIN_CHUNK_COORD || cx > WorldQueryCodec.FEATURES_MAX_CHUNK_COORD
            || cz < WorldQueryCodec.FEATURES_MIN_CHUNK_COORD || cz > WorldQueryCodec.FEATURES_MAX_CHUNK_COORD) {
            return new FeaturePreviewResult(FeaturePreviewOutcome.ERROR, null, 0);
        }

        AtomicBoolean timedOut = new AtomicBoolean(false);
        FeaturePreviewOutcome pre = checkPreviewState(cancelled, hasDeadline, deadlineNanos);
        if (pre != null) {
            return new FeaturePreviewResult(pre, null, 0);
        }

        ServerChunkCache cache = level.getChunkSource();
        ChunkGenerator generator = cache.getGenerator();
        RandomState randomState = cache.randomState();
        PalettedContainerFactory factory = level.palettedContainerFactory();
        RegistryAccess registryAccess = level.registryAccess();
        long seed = level.getSeed();

        boolean worldWantsStructures = !SharedConstants.DEBUG_DISABLE_STRUCTURES
            && worldOptions != null && worldOptions.generateStructures();
        int clampedRadius = Math.max(0, Math.min(policyStructureRadius, haloRadius));
        boolean runStructures = generateStructures && worldWantsStructures
            && clampedRadius > 0 && !(generator instanceof DebugLevelSource);
        int structRadius = runStructures ? clampedRadius : 0;
        boolean partialStructures = worldWantsStructures && !(generator instanceof DebugLevelSource)
            && structRadius < haloRadius;
        WorldOptions effectiveOptions = new WorldOptions(seed, runStructures, false);

        ProtoChunk[] ring3 = new ProtoChunk[9];
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                ProtoChunk p = new ProtoChunk(new ChunkPos(cx + dx, cz + dz), UpgradeData.EMPTY, level, factory, null);
                p.setPersistedStatus(ChunkStatus.STRUCTURE_STARTS);
                ring3[(dz + 1) * 3 + (dx + 1)] = p;
            }
        }
        ProtoChunk center = ring3[4];
        Map<Long, ProtoChunk> outerStarts = new HashMap<>();
        ProtoChunk emptyOuter = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, level, factory, null);
        emptyOuter.setPersistedStatus(ChunkStatus.STRUCTURE_STARTS);
        BiomeManager uncachedBiomes = new BiomeManager(
            generator.getBiomeSource().createUncachedResolver(randomState),
            BiomeManager.obfuscateSeed(seed)
        );

        // Stage 0: sparse STRUCTURE_STARTS (never calls ServerLevel.onStructureStartsAvailable).
        if (runStructures) {
            ChunkGeneratorStructureState structureState = cache.getGeneratorState();
            StructureTemplateManager templateManager = level.getStructureTemplateManager();
            IsolatedStructureManager startSm =
                new IsolatedStructureManager(null, effectiveOptions, ring3, cx, cz, outerStarts);
            for (int dz = -structRadius; dz <= structRadius; dz++) {
                int sz = cz + dz;
                for (int dx = -structRadius; dx <= structRadius; dx++) {
                    FeaturePreviewOutcome st = checkPreviewState(cancelled, hasDeadline, deadlineNanos);
                    if (st != null) {
                        return new FeaturePreviewResult(st, null, 0);
                    }
                    int sx = cx + dx;
                    if (!hasAnyStructureCandidate(structureState, sx, sz)) {
                        continue;
                    }
                    boolean inRing = dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1;
                    ProtoChunk target = inRing
                        ? ring3[(dz + 1) * 3 + (dx + 1)]
                        : new ProtoChunk(new ChunkPos(sx, sz), UpgradeData.EMPTY, level, factory, null);
                    ChunkAccess afterStart = awaitStage(
                        generator.createStructures(
                            registryAccess, structureState, startSm, target, templateManager, level.dimension()),
                        cancelled, hasDeadline, deadlineNanos, timedOut, releasePermits, permitDeferredToFuture
                    );
                    if (afterStart == null) {
                        return new FeaturePreviewResult(
                            timedOut.get() ? FeaturePreviewOutcome.TIMED_OUT : FeaturePreviewOutcome.CANCELLED,
                            null, 0);
                    }
                    if (!inRing && !target.getAllStarts().isEmpty()) {
                        target.setPersistedStatus(ChunkStatus.STRUCTURE_STARTS);
                        outerStarts.put(ChunkPos.pack(sx, sz), target);
                    }
                }
            }

            // Stage 0b: STRUCTURE_REFERENCES for center (via ChunkGenerator.createReferences) and
            // for the 8 ring3 neighbors (so Beardifier shapes adjacent terrain consistently).
            FeaturePreviewOutcome st = checkPreviewState(cancelled, hasDeadline, deadlineNanos);
            if (st != null) {
                return new FeaturePreviewResult(st, null, 0);
            }
            ChunkStep refStep = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.STRUCTURE_REFERENCES);
            StaticCache2D<GenerationChunkHolder> refCache = buildHaloCache(
                cx, cz, refStep.directDependencies().getRadius(),
                ring3, ChunkStatus.STRUCTURE_STARTS, outerStarts, emptyOuter
            );
            IsolatedWorldGenRegion refRegion = new IsolatedWorldGenRegion(
                level, refCache, refStep, center, difficulty, uncachedBiomes,
                cancelled, hasDeadline, deadlineNanos
            );
            IsolatedStructureManager refSm =
                new IsolatedStructureManager(refRegion, effectiveOptions, ring3, cx, cz, outerStarts);
            generator.createReferences(refRegion, refSm, center);
            populateNeighborStructureRefs(ring3, outerStarts, refSm, haloRadius);
        }

        // Stage 1: NOISE_BIOMES for the 3x3 ring (sequential so one permit bounds background work).
        for (int i = 0; i < ring3.length; i++) {
            ProtoChunk p = ring3[i];
            ChunkAccess afterNoise = awaitStage(
                generator.createNoiseBiomes(randomState, Blender.empty(), p, factory),
                cancelled, hasDeadline, deadlineNanos, timedOut, releasePermits, permitDeferredToFuture
            );
            if (afterNoise == null) {
                return new FeaturePreviewResult(
                    timedOut.get() ? FeaturePreviewOutcome.TIMED_OUT : FeaturePreviewOutcome.CANCELLED,
                    null, 0);
            }
        }

        // Stage 2: BIOMES for the 3x3 ring (reuse in-ring NoiseBiomeChunks; resolve outer halo directly).
        NoiseBiomeResolver borderResolver = generator.getBiomeSource().createCachingResolver(randomState);
        NoiseBiomeResolver combinedResolver = (qx, qy, qz) -> {
            int dx = (qx >> 2) - cx;
            int dz = (qz >> 2) - cz;
            if (dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1) {
                NoiseBiomeChunk nbc = ring3[(dz + 1) * 3 + (dx + 1)].getNoiseBiomeChunk();
                if (nbc != null) {
                    return nbc.getNoiseBiome(qx, qy, qz);
                }
            }
            return borderResolver.getNoiseBiome(qx, qy, qz);
        };
        for (int i = 0; i < ring3.length; i++) {
            ProtoChunk p = ring3[i];
            ChunkAccess afterBiomes = awaitStage(
                generator.createBiomes(combinedResolver, randomState, p),
                cancelled, hasDeadline, deadlineNanos, timedOut, releasePermits, permitDeferredToFuture
            );
            if (afterBiomes == null) {
                return new FeaturePreviewResult(
                    timedOut.get() ? FeaturePreviewOutcome.TIMED_OUT : FeaturePreviewOutcome.CANCELLED,
                    null, 0);
            }
            p.setPersistedStatus(ChunkStatus.BIOMES);
        }

        // Stage 3: TERRAIN for the 3x3 ring (with isolated StructureManager for Beardifier).
        ChunkStep terrainStep = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.TERRAIN);
        for (int i = 0; i < ring3.length; i++) {
            FeaturePreviewOutcome st = checkPreviewState(cancelled, hasDeadline, deadlineNanos);
            if (st != null) {
                return new FeaturePreviewResult(st, null, 0);
            }
            ProtoChunk p = ring3[i];
            ChunkPos pPos = p.getPos();
            int px = pPos.x();
            int pz = pPos.z();
            StaticCache2D<GenerationChunkHolder> singleCache = StaticCache2D.create(
                px, pz, 0, (x, z) -> new IsolatedChunkHolder(pPos, p, ChunkStatus.BIOMES)
            );
            IsolatedWorldGenRegion singleRegion = new IsolatedWorldGenRegion(
                level, singleCache, terrainStep, p, difficulty, uncachedBiomes,
                cancelled, hasDeadline, deadlineNanos
            );
            IsolatedStructureManager terrainSm =
                new IsolatedStructureManager(singleRegion, effectiveOptions, ring3, cx, cz, outerStarts);
            WorldGenRegion buildRegion;
            if (generator instanceof NoiseBasedChunkGenerator) {
                buildRegion = null;
            } else if (generator instanceof FlatLevelSource || generator instanceof DebugLevelSource) {
                buildRegion = singleRegion;
            } else {
                int trRad = terrainStep.directDependencies().getRadius();
                StaticCache2D<GenerationChunkHolder> trCache = StaticCache2D.create(
                    px, pz, trRad, (x, z) -> (x == px && z == pz)
                        ? new IsolatedChunkHolder(pPos, p, ChunkStatus.BIOMES)
                        : new IsolatedChunkHolder(new ChunkPos(x, z), emptyOuter, ChunkStatus.STRUCTURE_STARTS)
                );
                buildRegion = new IsolatedWorldGenRegion(
                    level, trCache, terrainStep, p, difficulty, uncachedBiomes,
                    cancelled, hasDeadline, deadlineNanos
                );
            }
            Set<Holder<Biome>> biomes = p.collectBiomesInPalette(new HashSet<>());
            ChunkAccess built = awaitStage(
                generator.buildTerrain(p, Blender.empty(), randomState, terrainSm, buildRegion, biomes),
                cancelled, hasDeadline, deadlineNanos, timedOut, releasePermits, permitDeferredToFuture
            );
            if (built == null) {
                return new FeaturePreviewResult(
                    timedOut.get() ? FeaturePreviewOutcome.TIMED_OUT : FeaturePreviewOutcome.CANCELLED,
                    null, 0);
            }
            p.setPersistedStatus(ChunkStatus.TERRAIN);
        }

        // Drop scratch NoiseBiomeChunks before decoration (matches ChunkStatusTasks.generateFeatures).
        for (ProtoChunk p : ring3) {
            p.setNoiseBiomeChunk(null);
        }

        // Stage 4: FEATURES (applyBiomeDecoration) on center inside IsolatedWorldGenRegion.
        FeaturePreviewOutcome beforeFeat = checkPreviewState(cancelled, hasDeadline, deadlineNanos);
        if (beforeFeat != null) {
            return new FeaturePreviewResult(beforeFeat, null, 0);
        }
        StaticCache2D<GenerationChunkHolder> featCache = buildHaloCache(
            cx, cz, haloRadius, ring3, ChunkStatus.TERRAIN, outerStarts, emptyOuter
        );
        IsolatedWorldGenRegion featRegion = new IsolatedWorldGenRegion(
            level, featCache, featuresStep, center, difficulty, uncachedBiomes,
            cancelled, hasDeadline, deadlineNanos
        );
        IsolatedStructureManager featSm =
            new IsolatedStructureManager(featRegion, effectiveOptions, ring3, cx, cz, outerStarts);

        boolean entered = enterPreviewDecoration();
        try {
            if (!SharedConstants.DEBUG_DISABLE_FEATURES) {
                generator.applyBiomeDecoration(featRegion, center, featSm);
            }
        } catch (RuntimeException e) {
            if (featRegion.abortedByCancel() || (cancelled != null && cancelled.getAsBoolean())) {
                return new FeaturePreviewResult(FeaturePreviewOutcome.CANCELLED, null, 0);
            }
            if (featRegion.abortedByTimeout() || (hasDeadline && System.nanoTime() - deadlineNanos >= 0L)) {
                return new FeaturePreviewResult(FeaturePreviewOutcome.TIMED_OUT, null, 0);
            }
            return new FeaturePreviewResult(FeaturePreviewOutcome.ERROR, null, 0);
        } finally {
            exitPreviewDecoration(entered);
            Mc264WorldgenRemovals.endPlaceWithBiomeCheck();
        }

        if (cancelled != null && cancelled.getAsBoolean()) {
            return new FeaturePreviewResult(FeaturePreviewOutcome.CANCELLED, null, 0);
        }
        center.setPersistedStatus(ChunkStatus.FEATURES);
        int mcsFlags = ChunkSnapshotCodec.FLAG_PREVIEW_ONLY;
        if (partialStructures) {
            mcsFlags |= ChunkSnapshotCodec.FLAG_PREVIEW_PARTIAL;
        }
        if (featRegion.skippedCustomFeature()) {
            mcsFlags |= ChunkSnapshotCodec.FLAG_PREVIEW_PARTIAL | ChunkSnapshotCodec.FLAG_UNPREVIEWED_GEN_MOD;
        }
        return new FeaturePreviewResult(FeaturePreviewOutcome.OK, center, mcsFlags);
    }

    private static FeaturePreviewOutcome checkPreviewState(
        BooleanSupplier cancelled, boolean hasDeadline, long deadlineNanos
    ) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            return FeaturePreviewOutcome.CANCELLED;
        }
        if (hasDeadline && System.nanoTime() - deadlineNanos >= 0L) {
            return FeaturePreviewOutcome.TIMED_OUT;
        }
        return null;
    }

    private static boolean hasAnyStructureCandidate(ChunkGeneratorStructureState state, int cx, int cz) {
        for (Holder<StructureSet> holder : state.possibleStructureSets()) {
            if (holder != null && holder.isBound()
                && holder.value().placement().isStructureChunk(state, cx, cz)) {
                return true;
            }
        }
        return false;
    }

    private static StaticCache2D<GenerationChunkHolder> buildHaloCache(
        int cx,
        int cz,
        int radius,
        ProtoChunk[] ring3,
        ChunkStatus ringStatus,
        Map<Long, ProtoChunk> outerStarts,
        ProtoChunk emptyOuter
    ) {
        return StaticCache2D.create(cx, cz, radius, (x, z) -> {
            int dx = x - cx;
            int dz = z - cz;
            if (dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1) {
                ProtoChunk p = ring3[(dz + 1) * 3 + (dx + 1)];
                return new IsolatedChunkHolder(p.getPos(), p, ringStatus);
            }
            ProtoChunk outer = outerStarts.get(ChunkPos.pack(x, z));
            if (outer != null) {
                return new IsolatedChunkHolder(outer.getPos(), outer, ChunkStatus.STRUCTURE_STARTS);
            }
            return new IsolatedChunkHolder(new ChunkPos(x, z), emptyOuter, ChunkStatus.STRUCTURE_STARTS);
        });
    }

    private static void populateNeighborStructureRefs(
        ProtoChunk[] ring3,
        Map<Long, ProtoChunk> outerStarts,
        StructureManager sm,
        int maxDist
    ) {
        List<ProtoChunk> withStarts = null;
        for (ProtoChunk p : ring3) {
            if (!p.getAllStarts().isEmpty()) {
                if (withStarts == null) withStarts = new ArrayList<>();
                withStarts.add(p);
            }
        }
        if (!outerStarts.isEmpty()) {
            if (withStarts == null) withStarts = new ArrayList<>(outerStarts.size());
            withStarts.addAll(outerStarts.values());
        }
        if (withStarts == null) {
            return;
        }
        for (int i = 0; i < ring3.length; i++) {
            if (i == 4) {
                continue; // Center already populated by ChunkGenerator.createReferences.
            }
            ProtoChunk neighbor = ring3[i];
            ChunkPos np = neighbor.getPos();
            int minX = np.getMinBlockX();
            int minZ = np.getMinBlockZ();
            for (ProtoChunk src : withStarts) {
                ChunkPos sp = src.getPos();
                if (np.getChessboardDistance(sp.x(), sp.z()) > maxDist) {
                    continue;
                }
                long packed = sp.pack();
                for (StructureStart start : src.getAllStarts().values()) {
                    BoundingBox bb = start.getBoundingBox();
                    if (bb != null && bb.intersects(minX, minZ, minX + 15, minZ + 15)) {
                        sm.addReferenceForStructure(start.getStructure(), packed, neighbor);
                    }
                }
            }
        }
    }

    private <V> V awaitStage(
        CompletableFuture<V> fut,
        QueuedTask<WorkItem> task,
        Semaphore sem,
        AtomicBoolean permitHeld,
        AtomicBoolean permitDeferredToFuture
    ) throws InterruptedException, ExecutionException {
        Runnable release = () -> {
            if (permitHeld.compareAndSet(true, false)) {
                sem.release();
            }
        };
        return awaitStage(fut, () -> isStale(task), false, 0L, null, release, permitDeferredToFuture);
    }

    private static <V> V awaitStage(
        CompletableFuture<V> fut,
        BooleanSupplier cancelled,
        boolean hasDeadline,
        long deadlineNanos,
        AtomicBoolean timedOut,
        Runnable releasePermits,
        AtomicBoolean permitDeferredToFuture
    ) throws InterruptedException, ExecutionException {
        // Do not call fut.cancel(false) on already-submitted Util.backgroundExecutor() stages:
        // CompletableFuture.cancel marks the future done immediately while its body may still
        // run, which would release the semaphore early under a cancel storm. Instead return
        // promptly and release the permit from whenComplete once the stage truly finishes.
        while (true) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                deferPermitRelease(fut, releasePermits, permitDeferredToFuture);
                return null;
            }
            long waitMs = STAGE_POLL_MS;
            if (hasDeadline) {
                long remNanos = deadlineNanos - System.nanoTime();
                if (remNanos <= 0L) {
                    if (timedOut != null) {
                        timedOut.set(true);
                    }
                    deferPermitRelease(fut, releasePermits, permitDeferredToFuture);
                    return null;
                }
                long remMs = TimeUnit.NANOSECONDS.toMillis(remNanos);
                waitMs = Math.max(1L, Math.min(STAGE_POLL_MS, remMs));
            }
            try {
                return fut.get(waitMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // Loop and re-check cancellation / deadline / shutdown.
            } catch (CancellationException e) {
                deferPermitRelease(fut, releasePermits, permitDeferredToFuture);
                return null;
            } catch (InterruptedException e) {
                deferPermitRelease(fut, releasePermits, permitDeferredToFuture);
                throw e;
            }
        }
    }

    private static void deferPermitRelease(
        CompletableFuture<?> fut,
        Runnable releasePermits,
        AtomicBoolean permitDeferredToFuture
    ) {
        if (releasePermits != null && permitDeferredToFuture != null && !fut.isDone()) {
            permitDeferredToFuture.set(true);
            fut.whenComplete((v, err) -> releasePermits.run());
        }
    }

    // --- MCS1 encoding (reusing ChunkSnapshotCodec and Mc264Adapter state/biome/light rules) ---

    private static byte[] encodeLoadedChunk(
        ChunkSnapshotCodec.Encoder encoder,
        ServerLevel level,
        ChunkAccess chunk,
        int dim,
        int cx,
        int cz,
        int mcsFlags,
        int statusIdx,
        int accuracy,
        boolean noLight,
        boolean noBiomes,
        Registry<Biome> biomeReg
    ) {
        LevelChunkSection[] sections = chunk.getSections();
        int minSy = chunk.getMinSectionY();
        int count = Math.min(sections.length, ChunkSnapshotCodec.MAX_SECTIONS);
        boolean hasSky = !noLight && level.dimensionType().hasSkyLight();
        LevelLightEngine lightEngine = noLight ? null : level.getLightEngine();
        LayerLightEventListener skyListener = (hasSky && lightEngine != null)
            ? lightEngine.getLayerListener(LightLayer.SKY)
            : null;
        LayerLightEventListener blockListener = lightEngine != null
            ? lightEngine.getLayerListener(LightLayer.BLOCK)
            : null;
        int maxLightSy = lightEngine != null ? lightEngine.getMaxLightSection() : minSy;

        List<ChunkSnapshotCodec.SectionData> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            LevelChunkSection sec = sections[i];
            if (sec == null) {
                continue;
            }
            int sy = minSy + i;
            int skyFill = 0;
            byte[] skyArr = null;
            if (skyListener != null) {
                DataLayer skyLayer = skyListener.getDataLayerData(SectionPos.of(cx, sy, cz));
                if (skyLayer != null) {
                    if (skyLayer.isDefinitelyHomogenous()) {
                        skyFill = skyLayer.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] raw = skyLayer.getData();
                        int uni = ChunkIngestBridge.uniformNibble(raw, ChunkSnapshotCodec.LIGHT_BYTES);
                        if (uni >= 0) {
                            skyFill = uni;
                        } else {
                            skyArr = raw.clone();
                        }
                    }
                } else {
                    DataLayer above = null;
                    for (int uy = sy + 1; uy <= maxLightSy; uy++) {
                        DataLayer cand = skyListener.getDataLayerData(SectionPos.of(cx, uy, cz));
                        if (cand != null) {
                            above = cand;
                            break;
                        }
                    }
                    if (above == null) {
                        skyFill = 15;
                    } else if (above.isDefinitelyHomogenous()) {
                        skyFill = above.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] aboveRaw = above.getData();
                        int uni = ChunkIngestBridge.uniformNibble(aboveRaw, DataLayer.LAYER_SIZE);
                        if (uni >= 0) {
                            skyFill = uni;
                        } else {
                            skyArr = repeatBottomSlice(aboveRaw);
                        }
                    }
                }
            }
            int blockFill = 0;
            byte[] blockArr = null;
            if (blockListener != null) {
                DataLayer blockLayer = blockListener.getDataLayerData(SectionPos.of(cx, sy, cz));
                if (blockLayer != null) {
                    if (blockLayer.isDefinitelyHomogenous()) {
                        blockFill = blockLayer.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] raw = blockLayer.getData();
                        int uni = ChunkIngestBridge.uniformNibble(raw, ChunkSnapshotCodec.LIGHT_BYTES);
                        if (uni >= 0) {
                            blockFill = uni;
                        } else {
                            blockArr = raw.clone();
                        }
                    }
                }
            }
            int[] biomes = noBiomes ? null : extractBiomes(sec, biomeReg);
            out.add(toSectionData(WorldQueryCodec.clampI16(sy), sec, skyFill, skyArr, blockFill, blockArr, biomes));
        }
        return encoder.encodeColumn(
            mcsFlags, dim, cx, cz, WorldQueryCodec.clampI16(minSy),
            statusIdx, accuracy, 0,
            out.toArray(new ChunkSnapshotCodec.SectionData[0])
        );
    }

    private static byte[] encodeParsedChunk(
        ChunkSnapshotCodec.Encoder encoder,
        ServerLevel level,
        SerializableChunkData parsed,
        int dim,
        int cx,
        int cz,
        int mcsFlags,
        int statusIdx,
        boolean noLight,
        boolean noBiomes,
        Registry<Biome> biomeReg
    ) {
        int minSy = parsed.minSectionY();
        int maxSy = level.getMaxSectionY();
        boolean hasSky = !noLight && level.dimensionType().hasSkyLight();
        List<SerializableChunkData.SectionData> rawList = new ArrayList<>(parsed.sectionData());
        rawList.sort(Comparator.comparingInt(SerializableChunkData.SectionData::y));

        // Pre-index sky light DataLayers (including maxSy + 1) for SkyLightSectionStorage inheritance.
        Map<Integer, DataLayer> skyByY = null;
        int highestSkyY = Integer.MIN_VALUE;
        if (hasSky) {
            skyByY = new HashMap<>(rawList.size() * 2 + 1);
            for (SerializableChunkData.SectionData sd : rawList) {
                if (sd.skyLight() != null) {
                    skyByY.put(sd.y(), sd.skyLight());
                    if (sd.y() > highestSkyY) {
                        highestSkyY = sd.y();
                    }
                }
            }
        }

        List<ChunkSnapshotCodec.SectionData> out = new ArrayList<>(rawList.size());
        int prevSy = Integer.MIN_VALUE;
        for (SerializableChunkData.SectionData sd : rawList) {
            int sy = sd.y();
            if (sy < minSy || sy > maxSy || sy == prevSy) {
                continue;
            }
            if (out.size() >= ChunkSnapshotCodec.MAX_SECTIONS) {
                break;
            }
            LevelChunkSection sec = sd.chunkSection();
            if (sec == null && (noLight || (sd.skyLight() == null && sd.blockLight() == null))) {
                continue;
            }
            prevSy = sy;

            int skyFill = 0;
            byte[] skyArr = null;
            if (hasSky && skyByY != null) {
                DataLayer skyLayer = sd.skyLight();
                if (skyLayer != null) {
                    if (skyLayer.isDefinitelyHomogenous()) {
                        skyFill = skyLayer.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] raw = skyLayer.getData();
                        int uni = ChunkIngestBridge.uniformNibble(raw, ChunkSnapshotCodec.LIGHT_BYTES);
                        if (uni >= 0) {
                            skyFill = uni;
                        } else {
                            skyArr = raw;
                        }
                    }
                } else {
                    DataLayer above = null;
                    for (int uy = sy + 1; uy <= highestSkyY; uy++) {
                        DataLayer cand = skyByY.get(uy);
                        if (cand != null) {
                            above = cand;
                            break;
                        }
                    }
                    if (above == null) {
                        skyFill = 15;
                    } else if (above.isDefinitelyHomogenous()) {
                        skyFill = above.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] aboveRaw = above.getData();
                        int uni = ChunkIngestBridge.uniformNibble(aboveRaw, DataLayer.LAYER_SIZE);
                        if (uni >= 0) {
                            skyFill = uni;
                        } else {
                            skyArr = repeatBottomSlice(aboveRaw);
                        }
                    }
                }
            }

            int blockFill = 0;
            byte[] blockArr = null;
            if (!noLight && sd.blockLight() != null) {
                DataLayer blockLayer = sd.blockLight();
                if (blockLayer.isDefinitelyHomogenous()) {
                    blockFill = blockLayer.get(0, 0, 0) & 0x0F;
                } else {
                    byte[] raw = blockLayer.getData();
                    int uni = ChunkIngestBridge.uniformNibble(raw, ChunkSnapshotCodec.LIGHT_BYTES);
                    if (uni >= 0) {
                        blockFill = uni;
                    } else {
                        blockArr = raw;
                    }
                }
            }

            int[] biomes = (noBiomes || sec == null) ? null : extractBiomes(sec, biomeReg);
            out.add(toSectionData(WorldQueryCodec.clampI16(sy), sec, skyFill, skyArr, blockFill, blockArr, biomes));
        }

        return encoder.encodeColumn(
            mcsFlags, dim, cx, cz, WorldQueryCodec.clampI16(minSy),
            statusIdx, ChunkSnapshotCodec.ACCURACY_SAVED_DISK, 0,
            out.toArray(new ChunkSnapshotCodec.SectionData[0])
        );
    }

    private static byte[] repeatBottomSlice(byte[] aboveRaw) {
        byte[] dst = new byte[ChunkSnapshotCodec.LIGHT_BYTES];
        for (int y = 0; y < 16; y++) {
            System.arraycopy(aboveRaw, 0, dst, y * DataLayer.LAYER_SIZE, DataLayer.LAYER_SIZE);
        }
        return dst;
    }

    static int[] extractBiomes(LevelChunkSection sec, Registry<Biome> biomeReg) {
        if (biomeReg == null) {
            return null;
        }
        int[] biomes = new int[ChunkSnapshotCodec.BIOME_COUNT];
        int bi = 0;
        for (int by = 0; by < 4; by++) {
            for (int bz = 0; bz < 4; bz++) {
                for (int bx = 0; bx < 4; bx++) {
                    biomes[bi++] = encodeBiomeId(biomeReg, sec.getBiome(bx << 2, by << 2, bz << 2));
                }
            }
        }
        return biomes;
    }

    private static ChunkSnapshotCodec.SectionData toSectionData(
        short sy,
        LevelChunkSection sec,
        int skyFill,
        byte[] skyArr,
        int blockFill,
        byte[] blockArr,
        int[] biomes
    ) {
        if (sec == null || sec.hasOnlyAir()) {
            return ChunkSnapshotCodec.SectionData.uniform(sy, 0, skyFill, skyArr, blockFill, blockArr, biomes);
        }
        PalettedContainer<BlockState> states = sec.getStates();
        int[] dst = new int[ChunkSnapshotCodec.SECTION_VOLUME];
        BlockState lastState = null;
        int lastId = 0;
        int idx = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState st = states.get(x, y, z);
                    if (st != lastState) {
                        lastState = st;
                        lastId = encodeBlockStateId(st);
                    }
                    dst[idx++] = lastId;
                }
            }
        }
        return ChunkSnapshotCodec.SectionData.ofStates(sy, dst, skyFill, skyArr, blockFill, blockArr, biomes);
    }

    // --- Bounded response staging and ring flush ---

    private void enqueueStatus(
        long id, int modSlot, long ep, int kind, int status,
        int chunkStatus, int accuracy, int aux, int flags, int dim
    ) {
        enqueueDone(id, modSlot, ep, kind, status, chunkStatus, accuracy, aux, flags, dim,
            (short) 0, (short) 0, 0L, null);
    }

    private void enqueueDone(
        long id, int modSlot, long ep, int kind, int status,
        int chunkStatus, int accuracy, int aux, int flags,
        int dim, short seaLevel, short minY, long seed, byte[] payload
    ) {
        if (ep != epoch.get()) {
            return;
        }
        byte[] rec = WorldQueryCodec.encodeRespDone(
            id, kind, status, chunkStatus, accuracy, aux, flags, dim, seaLevel, minY, seed, payload
        );
        boolean hasPayload = rec.length > WorldQueryCodec.RESP_DONE_HDR_BYTES;
        synchronized (respLock) {
            if (ep != epoch.get()) {
                return;
            }
            if (hasPayload) {
                long modCur = pendingRespBytesByMod.getOrDefault(modSlot, 0L);
                long totalCur = pendingRespBytes.get();
                if (modCur + rec.length > WorldQueryCodec.MAX_UNCLAIMED_BYTES_PER_MOD
                    || totalCur + rec.length > PENDING_RESP_HARD_BYTES) {
                    rec = WorldQueryCodec.encodeRespDone(
                        id, kind, WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, dim,
                        (short) 0, (short) 0, 0L, null
                    );
                    hasPayload = false;
                }
            }
            pendingResponses.addLast(new PendingResp(id, modSlot, ep, hasPayload, rec));
            pendingRespBytes.addAndGet(rec.length);
            pendingRespBytesByMod.merge(modSlot, (long) rec.length, Long::sum);
        }
    }

    private void flushResponses() {
        long ep = epoch.get();
        boolean freed = false;
        for (int i = 0; i < MAX_RESP_FLUSH_PER_TICK; i++) {
            PendingResp head;
            synchronized (respLock) {
                head = pendingResponses.peekFirst();
                if (head == null) {
                    break;
                }
                if (head.epoch() != ep) {
                    pendingResponses.pollFirst();
                    subRespBytesLocked(head);
                    freed = true;
                    continue;
                }
            }
            if (!runtime.tryPushWorldQueryResp(head.record(), head.hasPayload())) {
                break;
            }
            synchronized (respLock) {
                if (pendingResponses.peekFirst() == head) {
                    pendingResponses.pollFirst();
                    subRespBytesLocked(head);
                    freed = true;
                }
            }
        }
        if (freed && pendingRespBytes.get() < PENDING_RESP_PAUSE_BYTES) {
            queue.signal();
        }
    }

    private void dropPendingResponse(long id, int modSlot) {
        synchronized (respLock) {
            pendingResponses.removeIf(p -> {
                if (p.id() == id && p.modSlot() == modSlot) {
                    subRespBytesLocked(p);
                    return true;
                }
                return false;
            });
        }
    }

    private void dropPendingResponsesForMod(int modSlot) {
        synchronized (respLock) {
            pendingResponses.removeIf(p -> {
                if (p.modSlot() == modSlot) {
                    subRespBytesLocked(p);
                    return true;
                }
                return false;
            });
        }
    }

    private void clearPendingResponses() {
        synchronized (respLock) {
            pendingResponses.clear();
            pendingRespBytesByMod.clear();
            pendingRespBytes.set(0L);
        }
    }

    private void subRespBytesLocked(PendingResp p) {
        long len = p.record().length;
        pendingRespBytes.updateAndGet(cur -> Math.max(0L, cur - len));
        Long cur = pendingRespBytesByMod.get(p.modSlot());
        if (cur == null || cur <= len) {
            pendingRespBytesByMod.remove(p.modSlot());
        } else {
            pendingRespBytesByMod.put(p.modSlot(), cur - len);
        }
    }
}