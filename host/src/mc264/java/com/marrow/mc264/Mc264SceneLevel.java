package com.marrow.mc264;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.Mth;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.Difficulty;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.clock.ClockManager;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.crafting.RecipeAccess;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.WritableLevelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;

/**
 * Lightweight, client-only {@link Level} view bound to one retained {@link Mc264BlockScene}
 * during client-side {@code BlockEntityTicker.tick}, {@code BlockEntity.triggerEvent}, and
 * {@code BlockEntityRenderer.extractRenderState}.
 *
 * <p>Reads block states, fluids, and block entities from the scene's frozen section/BE maps (so
 * double chests combine, conduits detect their prismarine frame, and beacons scan scene blocks),
 * suppresses world-mutating and entity-pushing side effects (preventing {@code ShulkerBoxBlockEntity}
 * from mutating or pushing entities near world origin), and transforms client-only particle,
 * local-sound, and nearby-player queries through the active posed transform when present.
 */
final class Mc264SceneLevel extends Level {
    @FunctionalInterface
    interface ParticleSink {
        void onParticle(ParticleOptions opts, double wx, double wy, double wz, double wvx, double wvy, double wvz);
    }

    @FunctionalInterface
    interface SoundSink {
        void onSound(double wx, double wy, double wz, SoundEvent sound, SoundSource source, float vol, float pitch);
    }

    private static final LevelEntityGetter<Entity> EMPTY_ENTITY_GETTER = new LevelEntityGetter<>() {
        @Override
        public Entity get(int id) {
            return null;
        }

        @Override
        public Entity get(UUID uuid) {
            return null;
        }

        @Override
        public Iterable<Entity> getAll() {
            return Collections.emptyList();
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> out) {}

        @Override
        public void get(AABB box, Consumer<Entity> out) {}

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB box, AbortableIterationConsumer<U> out) {}
    };

    private static Mc264SceneLevel cachedInstance;
    private static ClientLevel cachedDelegate;

    private final ClientLevel delegate;
    private final WorldBorder fallbackBorder;
    private final TickRateManager fallbackTickRate;
    private final Scoreboard fallbackScoreboard;

    // Per-call bound scene + pose state (cleared immediately after tick / triggerEvent / extract).
    private Long2ObjectOpenHashMap<Mc264BlockScene.SceneSection> boundSections;
    private Long2ObjectOpenHashMap<Mc264BlockScene.SceneBeEntry> boundBlockEntities;
    private boolean boundHasBounds;
    private int boundMaxY;
    private boolean hasPose;
    private double worldX;
    private double worldY;
    private double worldZ;
    private float pivotX;
    private float pivotY;
    private float pivotZ;
    private float poseScale = 1.0f;
    private double r00 = 1.0, r01 = 0.0, r02 = 0.0;
    private double r10 = 0.0, r11 = 1.0, r12 = 0.0;
    private double r20 = 0.0, r21 = 0.0, r22 = 1.0;
    private Player lastNearestPlayer;

    // Optional test hooks for headless verification without a Minecraft window.
    ParticleSink testParticleSink;
    SoundSink testSoundSink;

    private Mc264SceneLevel(
        ClientLevel delegate,
        WritableLevelData levelData,
        ResourceKey<Level> dimension,
        RegistryAccess registries,
        Holder<DimensionType> dimType
    ) {
        super(levelData, dimension, registries, dimType, true, 0);
        this.delegate = delegate;
        this.fallbackBorder = delegate == null ? new WorldBorder() : null;
        this.fallbackTickRate = delegate == null ? new TickRateManager() : null;
        this.fallbackScoreboard = delegate == null ? new Scoreboard() : null;
    }

    /** Returns the cached {@link Mc264SceneLevel} for {@code level}, rebuilding only on level identity change. */
    static Mc264SceneLevel forClientLevel(ClientLevel level) {
        if (level == null) {
            return null;
        }
        Mc264SceneLevel cur = cachedInstance;
        if (cur != null && cachedDelegate == level) {
            return cur;
        }
        Mc264SceneLevel created = new Mc264SceneLevel(
            level,
            level.getLevelData(),
            level.dimension(),
            level.registryAccess(),
            level.dimensionTypeRegistration()
        );
        cachedInstance = created;
        cachedDelegate = level;
        return created;
    }

    /** Clears the cached {@link ClientLevel} reference on disconnect, pack swap, or reset. */
    static void clearCache() {
        Mc264SceneLevel cur = cachedInstance;
        if (cur != null) {
            cur.clearBinding();
        }
        cachedInstance = null;
        cachedDelegate = null;
    }

    /** Headless unit-test factory backed by a standalone {@link ClientLevel.ClientLevelData}. */
    static Mc264SceneLevel createForTest(
        RegistryAccess registries,
        Holder<DimensionType> dimType,
        ClientLevel.ClientLevelData levelData
    ) {
        ClientLevel.ClientLevelData data = levelData != null
            ? levelData
            : new ClientLevel.ClientLevelData(Difficulty.NORMAL, false, false);
        return new Mc264SceneLevel(null, data, Level.OVERWORLD, registries, dimType);
    }

    void bind(
        Long2ObjectOpenHashMap<Mc264BlockScene.SceneSection> sections,
        Long2ObjectOpenHashMap<Mc264BlockScene.SceneBeEntry> blockEntities,
        boolean hasBounds,
        int maxY,
        Mc264PosedBlockScene.ResolvedPose pose
    ) {
        this.boundSections = sections;
        this.boundBlockEntities = blockEntities;
        this.boundHasBounds = hasBounds;
        this.boundMaxY = maxY;
        this.lastNearestPlayer = null;
        if (pose != null && Float.isFinite(pose.scale()) && pose.scale() > 0.0f
            && Float.isFinite(pose.pivotX()) && Float.isFinite(pose.pivotY()) && Float.isFinite(pose.pivotZ())
            && Double.isFinite(pose.worldX()) && Double.isFinite(pose.worldY()) && Double.isFinite(pose.worldZ())
            && Double.isFinite(pose.qx()) && Double.isFinite(pose.qy())
            && Double.isFinite(pose.qz()) && Double.isFinite(pose.qw())) {
            this.hasPose = true;
            this.worldX = pose.worldX();
            this.worldY = pose.worldY();
            this.worldZ = pose.worldZ();
            this.pivotX = pose.pivotX();
            this.pivotY = pose.pivotY();
            this.pivotZ = pose.pivotZ();
            this.poseScale = pose.scale();
            double qx = pose.qx(), qy = pose.qy(), qz = pose.qz(), qw = pose.qw();
            this.r00 = 1.0 - 2.0 * (qy * qy + qz * qz);
            this.r01 = 2.0 * (qx * qy - qz * qw);
            this.r02 = 2.0 * (qx * qz + qy * qw);
            this.r10 = 2.0 * (qx * qy + qz * qw);
            this.r11 = 1.0 - 2.0 * (qx * qx + qz * qz);
            this.r12 = 2.0 * (qy * qz - qx * qw);
            this.r20 = 2.0 * (qx * qz - qy * qw);
            this.r21 = 2.0 * (qy * qz + qx * qw);
            this.r22 = 1.0 - 2.0 * (qx * qx + qy * qy);
        } else {
            this.hasPose = false;
            this.poseScale = 1.0f;
            this.r00 = 1.0; this.r01 = 0.0; this.r02 = 0.0;
            this.r10 = 0.0; this.r11 = 1.0; this.r12 = 0.0;
            this.r20 = 0.0; this.r21 = 0.0; this.r22 = 1.0;
        }
    }

    void clearBinding() {
        this.boundSections = null;
        this.boundBlockEntities = null;
        this.boundHasBounds = false;
        this.boundMaxY = 0;
        this.hasPose = false;
        this.lastNearestPlayer = null;
    }

    boolean hasActivePose() {
        return hasPose;
    }

    Player consumeLastNearestPlayer() {
        Player p = lastNearestPlayer;
        lastNearestPlayer = null;
        return p;
    }

    /** Transforms a world-space offset into scene-local XZ yaw for {@code EnchantingTableBlockEntity}. */
    float worldToLocalYaw(double worldPx, double worldPy, double worldPz, double localCenterX, double localCenterY, double localCenterZ) {
        double wx = localToWorldX(localCenterX, localCenterY, localCenterZ);
        double wy = localToWorldY(localCenterX, localCenterY, localCenterZ);
        double wz = localToWorldZ(localCenterX, localCenterY, localCenterZ);
        double dwx = worldPx - wx;
        double dwy = worldPy - wy;
        double dwz = worldPz - wz;
        // R^T * delta_world maps world offset back into scene-local axes.
        double lx = r00 * dwx + r10 * dwy + r20 * dwz;
        double lz = r02 * dwx + r12 * dwy + r22 * dwz;
        return (float) Mth.atan2(lz, lx);
    }

    double localToWorldX(double lx, double ly, double lz) {
        double dx = lx - pivotX, dy = ly - pivotY, dz = lz - pivotZ;
        return worldX + (r00 * dx + r01 * dy + r02 * dz) * poseScale;
    }

    double localToWorldY(double lx, double ly, double lz) {
        double dx = lx - pivotX, dy = ly - pivotY, dz = lz - pivotZ;
        return worldY + (r10 * dx + r11 * dy + r12 * dz) * poseScale;
    }

    double localToWorldZ(double lx, double ly, double lz) {
        double dx = lx - pivotX, dy = ly - pivotY, dz = lz - pivotZ;
        return worldZ + (r20 * dx + r21 * dy + r22 * dz) * poseScale;
    }

    // ---- Scene-backed voxel / BE reads ----

    @Override
    public BlockState getBlockState(BlockPos pos) {
        if (pos == null) {
            return Blocks.AIR.defaultBlockState();
        }
        Long2ObjectOpenHashMap<Mc264BlockScene.SceneSection> secs = boundSections;
        if (secs == null || secs.isEmpty()) {
            return Blocks.AIR.defaultBlockState();
        }
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        if (x < Short.MIN_VALUE || x > Short.MAX_VALUE
            || y < Short.MIN_VALUE || y > Short.MAX_VALUE
            || z < Short.MIN_VALUE || z > Short.MAX_VALUE) {
            return Blocks.AIR.defaultBlockState();
        }
        Mc264BlockScene.SceneSection sec = secs.get(Mc264BlockScene.packSectionKey(x >> 4, y >> 4, z >> 4));
        if (sec == null) {
            return Blocks.AIR.defaultBlockState();
        }
        int sid = sec.getStateIdLocal(x & 15, y & 15, z & 15);
        if (sid <= 0) {
            return Blocks.AIR.defaultBlockState();
        }
        BlockState st = Block.stateById(sid);
        return st != null ? st : Blocks.AIR.defaultBlockState();
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        if (pos == null) {
            return null;
        }
        Long2ObjectOpenHashMap<Mc264BlockScene.SceneBeEntry> map = boundBlockEntities;
        if (map == null || map.isEmpty()) {
            return null;
        }
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        if (x < Short.MIN_VALUE || x > Short.MAX_VALUE
            || y < Short.MIN_VALUE || y > Short.MAX_VALUE
            || z < Short.MIN_VALUE || z > Short.MAX_VALUE) {
            return null;
        }
        Mc264BlockScene.SceneBeEntry e = map.get(Mc264BlockScene.packLocalPos(x, y, z));
        return e != null ? e.cachedBe : null;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean hasChunk(int cx, int cz) {
        return true;
    }

    @Override
    public int getHeight(Heightmap.Types type, int x, int z) {
        return boundHasBounds ? boundMaxY + 1 : 0;
    }

    // ---- Safe no-ops for all world mutations and entity pushing ----

    @Override
    public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursionLeft) {
        return false;
    }

    @Override
    public boolean removeBlock(BlockPos pos, boolean movedByPiston) {
        return false;
    }

    @Override
    public boolean destroyBlock(BlockPos pos, boolean dropBlock, Entity entity, int recursionLeft) {
        return false;
    }

    @Override
    public void sendBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags) {}

    @Override
    public void setBlocksDirty(BlockPos pos, BlockState oldState, BlockState newState) {}

    @Override
    public void updateNeighborsAt(BlockPos pos, Block block) {}

    @Override
    public void updateNeighborsAtExceptFromFacing(BlockPos pos, Block block, Direction skipSide, net.minecraft.world.level.redstone.Orientation orientation) {}

    @Override
    public void neighborChanged(BlockPos pos, Block block, net.minecraft.world.level.redstone.Orientation orientation) {}

    @Override
    public void neighborChanged(
        BlockState state, BlockPos pos, Block block, net.minecraft.world.level.redstone.Orientation orientation, boolean movedByPiston
    ) {}

    @Override
    public void neighborShapeChanged(
        Direction direction, BlockPos pos, BlockPos neighborPos, BlockState neighborState, int flags, int recursionLeft
    ) {}

    @Override
    public void updateNeighbourForOutputSignal(BlockPos pos, Block block) {}

    @Override
    public void setBlockEntity(BlockEntity be) {}

    @Override
    public void removeBlockEntity(BlockPos pos) {}

    @Override
    public void blockEntityChanged(BlockPos pos) {}

    @Override
    public void addBlockEntityTicker(TickingBlockEntity ticker) {}

    @Override
    public LevelLightEngine getLightEngine() {
        return delegate != null ? delegate.getLightEngine() : LevelLightEngine.EMPTY;
    }

    @Override
    public void levelEvent(Entity entity, int type, BlockPos pos, int data) {}

    @Override
    public void gameEvent(Holder<GameEvent> event, Vec3 pos, GameEvent.Context ctx) {}

    @Override
    public void destroyBlockProgress(int breakerId, BlockPos pos, int progress) {}

    @Override
    public void explode(
        Entity source,
        DamageSource damageSource,
        ExplosionDamageCalculator calc,
        double x, double y, double z,
        float radius,
        boolean fire,
        ExplosionInteraction interaction,
        ParticleOptions smallParticle,
        ParticleOptions largeParticle,
        WeightedList<net.minecraft.core.particles.ExplosionParticleInfo> blockParticles,
        Holder<SoundEvent> sound
    ) {}

    @Override
    public void setRespawnData(LevelData.RespawnData data) {}

    // ---- Empty entity queries (prevent ShulkerBox pushing world entities & Bell NPE) ----

    @Override
    public List<Entity> getEntities(Entity except, AABB box, Predicate<? super Entity> predicate) {
        return Collections.emptyList();
    }

    @Override
    public <T extends Entity> List<T> getEntities(EntityTypeTest<Entity, T> test, AABB box, Predicate<? super T> predicate) {
        return Collections.emptyList();
    }

    @Override
    public <T extends Entity> void getEntities(EntityTypeTest<Entity, T> test, AABB box, Predicate<? super T> predicate, List<? super T> out, int max) {}

    @Override
    protected LevelEntityGetter<Entity> getEntities() {
        return EMPTY_ENTITY_GETTER;
    }

    @Override
    public Entity getEntity(int id) {
        return null;
    }

    @Override
    public Collection<EnderDragonPart> dragonParts() {
        return Collections.emptyList();
    }

    @Override
    public List<? extends Player> players() {
        return Collections.emptyList();
    }

    // ---- Pose-transformed client-only particles, sounds, and player proximity ----

    @Override
    public void addParticle(ParticleOptions opts, double x, double y, double z, double xd, double yd, double zd) {
        addParticle(opts, false, false, x, y, z, xd, yd, zd);
    }

    @Override
    public void addParticle(ParticleOptions opts, boolean force, boolean decrease, double x, double y, double z, double xd, double yd, double zd) {
        emitPoseParticle(opts, false, force, decrease, x, y, z, xd, yd, zd);
    }

    @Override
    public void addAlwaysVisibleParticle(ParticleOptions opts, double x, double y, double z, double xd, double yd, double zd) {
        emitPoseParticle(opts, true, false, false, x, y, z, xd, yd, zd);
    }

    @Override
    public void addAlwaysVisibleParticle(ParticleOptions opts, boolean overrideLimiter, double x, double y, double z, double xd, double yd, double zd) {
        emitPoseParticle(opts, true, overrideLimiter, false, x, y, z, xd, yd, zd);
    }

    private void emitPoseParticle(
        ParticleOptions opts,
        boolean alwaysVisible,
        boolean flagA,
        boolean flagB,
        double x, double y, double z,
        double xd, double yd, double zd
    ) {
        if (opts == null || !hasPose) {
            return;
        }
        double wx = localToWorldX(x, y, z);
        double wy = localToWorldY(x, y, z);
        double wz = localToWorldZ(x, y, z);
        double wvx = (r00 * xd + r01 * yd + r02 * zd) * poseScale;
        double wvy = (r10 * xd + r11 * yd + r12 * zd) * poseScale;
        double wvz = (r20 * xd + r21 * yd + r22 * zd) * poseScale;
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)
            || !Double.isFinite(wvx) || !Double.isFinite(wvy) || !Double.isFinite(wvz)) {
            return;
        }
        ParticleSink sink = testParticleSink;
        if (sink != null) {
            sink.onParticle(opts, wx, wy, wz, wvx, wvy, wvz);
            return;
        }
        if (delegate != null) {
            if (alwaysVisible) {
                delegate.addAlwaysVisibleParticle(opts, flagA, wx, wy, wz, wvx, wvy, wvz);
            } else {
                delegate.addParticle(opts, flagA, flagB, wx, wy, wz, wvx, wvy, wvz);
            }
        }
    }

    @Override
    public void playLocalSound(double x, double y, double z, SoundEvent sound, SoundSource source, float volume, float pitch, boolean distanceDelay) {
        if (sound == null || source == null || !hasPose) {
            return;
        }
        double wx = localToWorldX(x, y, z);
        double wy = localToWorldY(x, y, z);
        double wz = localToWorldZ(x, y, z);
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)) {
            return;
        }
        SoundSink sink = testSoundSink;
        if (sink != null) {
            sink.onSound(wx, wy, wz, sound, source, volume, pitch);
            return;
        }
        if (delegate != null) {
            delegate.playLocalSound(wx, wy, wz, sound, source, volume, pitch, distanceDelay);
        }
    }

    @Override
    public void playSeededSound(
        Entity except,
        double x, double y, double z,
        Holder<SoundEvent> sound,
        SoundSource source,
        float volume,
        float pitch,
        long seed
    ) {
        if (sound == null || !sound.isBound() || source == null || !hasPose) {
            return;
        }
        double wx = localToWorldX(x, y, z);
        double wy = localToWorldY(x, y, z);
        double wz = localToWorldZ(x, y, z);
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)) {
            return;
        }
        SoundSink sink = testSoundSink;
        if (sink != null) {
            sink.onSound(wx, wy, wz, sound.value(), source, volume, pitch);
            return;
        }
        // Match ClientLevel.playSeededSound: only plays when except == minecraft.player so
        // server-broadcast sounds (except == null) are not double-played locally.
        if (delegate != null) {
            delegate.playSeededSound(except, wx, wy, wz, sound, source, volume, pitch, seed);
        }
    }

    @Override
    public void playSeededSound(
        Entity except,
        Entity entity,
        Holder<SoundEvent> sound,
        SoundSource source,
        float volume,
        float pitch,
        long seed
    ) {}

    @Override
    public boolean hasNearbyAlivePlayer(double x, double y, double z, double range) {
        if (!hasPose || delegate == null) {
            return false;
        }
        double wx = localToWorldX(x, y, z);
        double wy = localToWorldY(x, y, z);
        double wz = localToWorldZ(x, y, z);
        double scaledRange = range * Math.max(1.0d, (double) poseScale);
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz) || !Double.isFinite(scaledRange)) {
            return false;
        }
        return delegate.hasNearbyAlivePlayer(wx, wy, wz, scaledRange);
    }

    @Override
    public Player getNearestPlayer(double x, double y, double z, double maxDistance, Predicate<Entity> predicate) {
        if (!hasPose || delegate == null) {
            return null;
        }
        double wx = localToWorldX(x, y, z);
        double wy = localToWorldY(x, y, z);
        double wz = localToWorldZ(x, y, z);
        double scaledDist = maxDistance < 0.0d ? maxDistance : maxDistance * Math.max(1.0d, (double) poseScale);
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz) || !Double.isFinite(scaledDist)) {
            return null;
        }
        Player p = delegate.getNearestPlayer(wx, wy, wz, scaledDist, predicate);
        lastNearestPlayer = p;
        return p;
    }

    // ---- Delegated read-only metadata ----

    @Override
    public MinecraftServer getServer() {
        return null;
    }

    @Override
    public ChunkSource getChunkSource() {
        return delegate != null ? delegate.getChunkSource() : null;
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
    public WorldBorder getWorldBorder() {
        return delegate != null ? delegate.getWorldBorder() : fallbackBorder;
    }

    @Override
    public BlockGetter getChunkForCollisions(int cx, int cz) {
        return this;
    }

    @Override
    public LevelData.RespawnData getRespawnData() {
        return delegate != null ? delegate.getRespawnData() : getLevelData().getRespawnData();
    }

    @Override
    public TickRateManager tickRateManager() {
        return delegate != null ? delegate.tickRateManager() : fallbackTickRate;
    }

    @Override
    public MapItemSavedData getMapData(MapId id) {
        return delegate != null ? delegate.getMapData(id) : null;
    }

    @Override
    public Scoreboard getScoreboard() {
        return delegate != null ? delegate.getScoreboard() : fallbackScoreboard;
    }

    @Override
    public RecipeAccess recipeAccess() {
        return delegate != null ? delegate.recipeAccess() : null;
    }

    @Override
    public ClockManager clockManager() {
        return delegate != null ? delegate.clockManager() : null;
    }

    @Override
    public EnvironmentAttributeSystem environmentAttributes() {
        return delegate != null ? delegate.environmentAttributes() : null;
    }

    @Override
    public FeatureFlagSet enabledFeatures() {
        return delegate != null ? delegate.enabledFeatures() : FeatureFlags.DEFAULT_FLAGS;
    }

    @Override
    public int getSeaLevel() {
        return delegate != null ? delegate.getSeaLevel() : 63;
    }

    @Override
    public int getSkyDarken() {
        return delegate != null ? delegate.getSkyDarken() : 0;
    }

    @Override
    public Holder<Biome> getUncachedBiome(int qx, int qy, int qz) {
        return delegate != null ? delegate.getUncachedBiome(qx, qy, qz) : null;
    }
}
