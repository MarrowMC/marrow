package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.ServerPolicyCodec;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Common, dedicated-server-safe moving and rotating block-volume collision engine (#1440).
 *
 * <p>Serves both {@code WorldWrite.block_collider_{upsert,pose,free}} ({@link ServerPolicyCodec}
 * {@code 910..912}) on the server and, via the client-only {@code Mc264ClientBlockCollider}
 * helper, {@code InputWrite.block_scene_collide} on the client. Contains zero
 * {@code net.minecraft.client.*} references and zero reflection.
 *
 * <p>When no volumes are posed, every entity-movement hook performs a single {@code volatile}
 * boolean read and returns immediately with zero allocation.
 */
public final class Mc264BlockCollider {
    /** Collision epsilon matching vanilla {@code VoxelShape} / {@code Player.canFallAtLeast}. */
    static final double EPS = 1.0e-7;
    /** Maximum absolute world X/Z coordinate accepted for a posed volume (prevents bucket overflow). */
    static final double MAX_WORLD_XZ = 30_000_000.0;
    /** Maximum absolute world Y coordinate accepted for a posed volume. */
    static final double MAX_WORLD_Y = 20_000_000.0;
    /** Maximum single-tick carry displacement in blocks before treating a pose jump as a teleport. */
    static final double MAX_CARRY_JUMP = 64.0;
    /** Maximum single-tick overlap push-out distance in blocks. */
    static final double MAX_PUSH_STEP = 16.0;
    /** Downward probe thickness in blocks for detecting entities standing on a volume before it moves. */
    static final double STAND_PROBE_DOWN = 0.08;
    /** Upward probe overlap in blocks for detecting entities standing on a volume before it moves. */
    static final double STAND_PROBE_UP = 0.02;
    /** Minimum world {@code +Y} dot product ({@code cos 45 deg}) for non-sliding walkable tilted floors. */
    static final double WALKABLE_SLOPE_MIN_UP_DOT = 0.7071067811865476;
    /** World-space horizontal margin (blocks) around a volume's solid blocks for client airborne carry. */
    static final double AIR_CARRY_HORIZ_MARGIN = 1.5;
    /** Maximum height (blocks) of the local player's feet above a volume's solid block for airborne carry. */
    static final double AIR_CARRY_ABOVE_MAX = 4.0;
    /** Maximum depth (blocks) of the local player's feet below a volume's solid block for airborne carry. */
    static final double AIR_CARRY_BELOW_MAX = 1.0;
    /** Maximum distance (blocks) outside a volume's solid bounds to still impart release velocity (avoids /tp fling). */
    static final double AIR_CARRY_RELEASE_MAX_DIST = 16.0;
    /** Maximum linear speed (blocks/tick) imparted once when leaving airborne-carry proximity. */
    static final double MAX_AIR_CARRY_RELEASE_SPEED = 4.0;
    /** Broadphase XZ column shift ({@code 1 << 5 == 32} blocks per column). */
    static final int COLUMN_SHIFT = 5;
    /** Maximum {@code 32x32} XZ column cells a single volume may occupy before going in {@code oversized}. */
    static final int MAX_BUCKET_CELLS = 256;
    /** Maximum candidate step-up heights evaluated per volume collision. */
    private static final int MAX_STEP_CANDIDATES = 32;
    /** Maximum push-out iterations when resolving multi-block overlap. */
    private static final int MAX_PUSH_ITERS = 8;

    static final double[] EMPTY_BOXES = new double[0];
    static final double[] FULL_BLOCK_BOXES = new double[] { 0.0, 0.0, 0.0, 1.0, 1.0, 1.0 };

    /** Resolves a host {@code BlockState} ID into flat {@code [minX,minY,minZ,maxX,maxY,maxZ,...]} boxes. */
    @FunctionalInterface
    interface ShapeResolver {
        double[] resolve(int stateId);
    }

    private static final Object FLAG_LOCK = new Object();
    private static volatile boolean hasAnyVolumes;
    private static volatile boolean hasServerVolumes;
    private static volatile boolean hasServerProjectileVolumes;
    private static volatile boolean hasClientVolumes;
    private static volatile WeakReference<Entity> clientTargetRef;

    private static final ConcurrentHashMap<ResourceKey<Level>, Integer> CUSTOM_DIMS = new ConcurrentHashMap<>();
    private static final AtomicLong SERVER_REGISTRY_GEN = new AtomicLong(1L);
    private static final AtomicLong CLIENT_REGISTRY_GEN = new AtomicLong(1L);
    private static final Object RESOLVER_LOCK = new Object();
    private static WeakReference<Mc264Adapter> cachedResolverAdapter;
    private static AdapterShapeResolver cachedResolver;

    static long currentServerRegistryGen() {
        return SERVER_REGISTRY_GEN.get();
    }

    static long currentClientRegistryGen() {
        return CLIENT_REGISTRY_GEN.get();
    }

    static void bumpRegistryGen() {
        SERVER_REGISTRY_GEN.incrementAndGet();
        CLIENT_REGISTRY_GEN.incrementAndGet();
    }

    private static final class AdapterShapeResolver implements ShapeResolver {
        private final WeakReference<Mc264Adapter> adapterRef;

        AdapterShapeResolver(Mc264Adapter ad) {
            this.adapterRef = new WeakReference<>(ad);
        }

        @Override
        public double[] resolve(int stateId) {
            Mc264Adapter ad = adapterRef.get();
            if (ad == null || stateId <= 0) return EMPTY_BOXES;
            if ((stateId & HostCoreRuntime.MOD_BLOCK_STATE_BIT) == 0) {
                int regSize = Block.BLOCK_STATE_REGISTRY.size();
                if (regSize > 0 && stateId >= regSize) return EMPTY_BOXES;
            }
            BlockState st = ad.resolveBlockStateQuiet(stateId);
            return extractCollisionBoxes(st);
        }
    }

    static final ColliderWorld SERVER = new ColliderWorld(false);
    static final ColliderWorld CLIENT = new ColliderWorld(true);

    private static final ThreadLocal<MoveScratch> MOVE_SCRATCH = ThreadLocal.withInitial(MoveScratch::new);

    private static final class MoveScratch {
        Entity entity;
        boolean wallBlocked;
        boolean supportedByFloor;
        long supportVolumeKey;
        double projVx;
        double projVz;
        final double[] stepCandidates = new double[MAX_STEP_CANDIDATES];
        final double[] box = new double[6];
        final double[] baseBox = new double[6];
        final double[] tryBox = new double[6];
        final double[] delta = new double[3];
        final double[] orig = new double[3];
        final double[] velLocal = new double[3];
        final double[] tmp = new double[3];
        final ArrayList<Volume> hits = new ArrayList<>(8);

        void clearResult() {
            entity = null;
            wallBlocked = false;
            supportedByFloor = false;
            supportVolumeKey = 0L;
            projVx = 0.0;
            projVz = 0.0;
        }
    }

    private Mc264BlockCollider() {}

    /** Returns {@code true} when at least one server-side volume is currently posed and tangible. */
    public static boolean hasServerVolumes() {
        return hasServerVolumes;
    }

    /** Returns {@code true} when at least one client-side volume is currently posed and tangible. */
    public static boolean hasClientVolumes() {
        return hasClientVolumes;
    }

    /** Returns {@code true} when either side currently has a posed, tangible volume. */
    public static boolean hasAnyVolumes() {
        return hasAnyVolumes;
    }

    static void setClientTarget(Entity localPlayer) {
        WeakReference<Entity> prev = clientTargetRef;
        Entity prevEntity = prev != null ? prev.get() : null;
        if (localPlayer == null || prevEntity != localPlayer) {
            CLIENT.clearAirCarry();
        }
        clientTargetRef = localPlayer != null ? new WeakReference<>(localPlayer) : null;
    }

    private static boolean isClientTarget(Entity entity) {
        WeakReference<Entity> ref = clientTargetRef;
        return ref != null && ref.get() == entity;
    }

    private static void publishSideFlag(boolean client, boolean active) {
        synchronized (FLAG_LOCK) {
            if (client) {
                hasClientVolumes = active;
            } else {
                hasServerVolumes = active;
            }
            hasAnyVolumes = hasServerVolumes || hasClientVolumes;
        }
    }

    static long volumeKey(int slot, int id) {
        return (((long) slot) << 32) | (id & 0xFFFF_FFFFL);
    }

    /** Packs signed 16-bit volume-local block coordinates into a collision-free 48-bit key. */
    static long packLocalPos(int x, int y, int z) {
        return (((long) (x & 0xFFFF)) << 32) | (((long) (y & 0xFFFF)) << 16) | (z & 0xFFFFL);
    }

    static int unpackLocalX(long key) { return (short) (key >>> 32); }
    static int unpackLocalY(long key) { return (short) (key >>> 16); }
    static int unpackLocalZ(long key) { return (short) key; }

    static long packColumnKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFF_FFFFL);
    }

    static int fastDimId(Level level) {
        ResourceKey<Level> key = level.dimension();
        if (key == null || Level.OVERWORLD.equals(key)) return 0;
        if (Level.NETHER.equals(key)) return -1;
        if (Level.END.equals(key)) return 1;
        Integer cached = CUSTOM_DIMS.get(key);
        if (cached != null) return cached.intValue();
        int id = Mc264WorldIdentity.dimensionId(key);
        CUSTOM_DIMS.putIfAbsent(key, Integer.valueOf(id));
        return id;
    }

    /**
     * Rotates offset {@code pos3} and pre-multiplies quaternion {@code quat4} ({@code x,y,z,w}) by
     * a Minecraft body yaw in degrees (clockwise around {@code +Y}, matching {@code Mc264PosedBlockScene}).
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
        quat4[0] = wq * qx + yq * qz;
        quat4[1] = wq * qy + yq * qw;
        quat4[2] = wq * qz - yq * qx;
        quat4[3] = wq * qw - yq * qy;
    }

    static ShapeResolver adapterShapeResolver(Mc264Adapter ad) {
        if (ad == null) return null;
        synchronized (RESOLVER_LOCK) {
            if (cachedResolver != null && cachedResolverAdapter != null && cachedResolverAdapter.get() == ad) {
                return cachedResolver;
            }
            AdapterShapeResolver r = new AdapterShapeResolver(ad);
            cachedResolverAdapter = new WeakReference<>(ad);
            cachedResolver = r;
            return r;
        }
    }

    static double[] extractCollisionBoxes(BlockState st) {
        if (st == null || st.isAir()) return EMPTY_BOXES;
        VoxelShape shape = st.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (shape == null || shape.isEmpty()) return EMPTY_BOXES;
        if (shape == Shapes.block()) return FULL_BLOCK_BOXES;
        List<AABB> aabbs = shape.toAabbs();
        int n = aabbs.size();
        if (n == 0) return EMPTY_BOXES;
        if (n == 1) {
            AABB b = aabbs.get(0);
            if (b.minX == 0.0 && b.minY == 0.0 && b.minZ == 0.0
                && b.maxX == 1.0 && b.maxY == 1.0 && b.maxZ == 1.0) {
                return FULL_BLOCK_BOXES;
            }
        }
        double[] out = new double[n * 6];
        for (int i = 0; i < n; i++) {
            AABB b = aabbs.get(i);
            int o = i * 6;
            out[o] = b.minX;
            out[o + 1] = b.minY;
            out[o + 2] = b.minZ;
            out[o + 3] = b.maxX;
            out[o + 4] = b.maxY;
            out[o + 5] = b.maxZ;
        }
        return out;
    }

    // ---- Bytecode hook entry points (Mc264Hooks) ----

    /**
     * {@code tailFilterReturn} on {@code Entity.collide(Vec3)} (and post-filter on non-null
     * {@code EntityMoves.collide} returns). Shortens {@code vanillaResult} against active volumes.
     */
    public static Vec3 filterCollide(Vec3 vanillaResult, Entity entity, Vec3 requested) {
        if (!hasAnyVolumes || entity == null || vanillaResult == null || requested == null) {
            return vanillaResult;
        }
        if (entity.noPhysics || entity.isSpectator() || entity.isRemoved()) {
            return vanillaResult;
        }
        Level level = entity.level();
        if (level == null) {
            return vanillaResult;
        }
        boolean client = level.isClientSide();
        if (client) {
            if (!hasClientVolumes || !isClientTarget(entity)) return vanillaResult;
        } else {
            if (!hasServerVolumes) return vanillaResult;
        }
        if (vanillaResult.lengthSqr() == 0.0 && requested.lengthSqr() == 0.0) {
            return vanillaResult;
        }
        ColliderWorld world = client ? CLIENT : SERVER;
        return world.collideEntity(entity, fastDimId(level), requested, vanillaResult);
    }

    /**
     * {@code tail} hook on {@code Entity.move(MoverType, Vec3)}. Preserves tangential horizontal
     * velocity along rotated volume walls and sets {@code onGround} / resets {@code fallDistance}
     * when supported by a volume floor.
     */
    public static void onAfterMove(Entity entity) {
        onAfterMove(entity, MoverType.SELF);
    }

    /**
     * {@code tail} hook on {@code Entity.move(MoverType, Vec3)}. Preserves tangential horizontal
     * velocity along rotated volume walls, refreshes {@code onGround} / {@code fallDistance} when
     * supported by a volume floor, and plays material step sounds using distance walked relative to
     * the supporting volume (never during passive carry).
     */
    public static void onAfterMove(Entity entity, MoverType moverType) {
        if (!hasAnyVolumes || entity == null) {
            return;
        }
        MoveScratch s = MOVE_SCRATCH.get();
        boolean floor = false;
        long supportKey = 0L;
        if (s.entity == entity) {
            boolean wall = s.wallBlocked;
            floor = s.supportedByFloor;
            supportKey = s.supportVolumeKey;
            double pvx = s.projVx;
            double pvz = s.projVz;
            s.clearResult();
            if (entity.noPhysics || entity.isSpectator() || entity.isRemoved()) {
                if (hasClientVolumes && isClientTarget(entity)) {
                    CLIENT.clearAirCarry();
                }
                return;
            }
            Vec3 cur = entity.getDeltaMovement();
            if (wall) {
                double ny = (floor && cur.y < 0.0) ? 0.0 : cur.y;
                if (Double.isFinite(pvx) && Double.isFinite(pvz) && Double.isFinite(ny)) {
                    entity.setDeltaMovement(pvx, ny, pvz);
                }
            } else if (floor && cur.y < 0.0) {
                entity.setDeltaMovement(cur.x, 0.0, cur.z);
            }
            if (floor) {
                entity.verticalCollision = true;
                entity.verticalCollisionBelow = true;
                entity.setOnGround(true);
                entity.resetFallDistance();
            }
        }
        if (hasClientVolumes && isClientTarget(entity)) {
            updateClientAirCarryAfterMove(entity, floor, supportKey);
        }
        maybePlayVolumeStepSound(entity, moverType, floor);
    }

    /**
     * {@code tailFilterReturn} on {@code Player.canFallAtLeast(double, double, double)} so
     * sneaking stops at the edge of a moving or rotated volume.
     */
    public static boolean filterCanFallAtLeast(
        boolean vanillaCanFall,
        Player player,
        double dx,
        double dz,
        double depth
    ) {
        if (!vanillaCanFall || !hasAnyVolumes || player == null) {
            return vanillaCanFall;
        }
        if (player.noPhysics || player.isSpectator() || player.isRemoved()) {
            return vanillaCanFall;
        }
        Level level = player.level();
        if (level == null) {
            return vanillaCanFall;
        }
        boolean client = level.isClientSide();
        if (client) {
            if (!hasClientVolumes || !isClientTarget(player)) return vanillaCanFall;
        } else {
            if (!hasServerVolumes) return vanillaCanFall;
        }
        AABB bb = player.getBoundingBox();
        double minX = bb.minX + EPS + dx;
        double minY = bb.minY - depth - EPS;
        double minZ = bb.minZ + EPS + dz;
        double maxX = bb.maxX - EPS + dx;
        double maxY = bb.minY;
        double maxZ = bb.maxZ - EPS + dz;
        if (!(minX < maxX && minY < maxY && minZ < maxZ)) {
            return vanillaCanFall;
        }
        ColliderWorld world = client ? CLIENT : SERVER;
        return !world.intersectsAny(player, fastDimId(level), minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * {@code tailFilterReturn} on {@code ServerGamePacketListenerImpl.noBlocksAround(Entity)} so
     * players standing on a server-side volume are not kicked for flying.
     */
    public static boolean filterNoBlocksAround(boolean vanillaNoBlocks, Entity entity) {
        if (!vanillaNoBlocks || !hasServerVolumes || entity == null) {
            return vanillaNoBlocks;
        }
        if (entity.noPhysics || entity.isSpectator() || entity.isRemoved()) {
            return vanillaNoBlocks;
        }
        Level level = entity.level();
        if (level == null || level.isClientSide()) {
            return vanillaNoBlocks;
        }
        AABB bb = entity.getBoundingBox();
        double minX = bb.minX - 0.0625;
        double minY = bb.minY - 0.0625 - 0.55;
        double minZ = bb.minZ - 0.0625;
        double maxX = bb.maxX + 0.0625;
        double maxY = bb.maxY + 0.0625;
        double maxZ = bb.maxZ + 0.0625;
        if (SERVER.intersectsAny(entity, fastDimId(level), minX, minY, minZ, maxX, maxY, maxZ)) {
            return false;
        }
        return !(entity instanceof LivingEntity le && isEntityOnClimbable(le));
    }

    // ---- Server sync-op handlers (ServerPolicyCodec 910..912) ----

    static int hcUpsert(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ServerPolicyCodec.BLOCK_COLLIDER_UPSERT_HDR_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int id = HostCallCodec.getLe32(in, 4);
        int flags = HostCallCodec.getLe32(in, 8);
        int totalCount = HostCallCodec.getLe32(in, 12);
        int offset = HostCallCodec.getLe32(in, 16);
        int chunkCount = HostCallCodec.getLe32(in, 20);
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || id == 0
            || !ServerPolicyCodec.isValidColliderUpsertFlags(flags)
            || totalCount < 0 || totalCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS
            || offset < 0 || chunkCount < 0
            || (totalCount > 0 && chunkCount == 0)
            || chunkCount > ServerPolicyCodec.BLOCK_COLLIDER_UPSERT_CHUNK_BLOCKS
            || offset > totalCount - chunkCount
            || inLen != ServerPolicyCodec.BLOCK_COLLIDER_UPSERT_HDR_BYTES + chunkCount * ClientVfxCodec.SCENE_BLOCK_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        boolean ok = SERVER.upsertChunk(
            slot, id, flags, totalCount, offset, chunkCount,
            in, ServerPolicyCodec.BLOCK_COLLIDER_UPSERT_HDR_BYTES,
            adapterShapeResolver(ad));
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    static int hcPose(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ServerPolicyCodec.BLOCK_COLLIDER_POSE_HDR_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 4 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || count < 0 || count > ServerPolicyCodec.BLOCK_COLLIDER_POSE_CHUNK
            || inLen != ServerPolicyCodec.BLOCK_COLLIDER_POSE_HDR_BYTES + count * ServerPolicyCodec.BLOCK_COLLIDER_POSE_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        HostCallCodec.putLe32(out, 0, 0);
        if (ad == null || ad.isServerStoppingOrStopped() || count == 0) {
            return 4;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return 4;
        }
        int accepted = 0;
        double[] pos3 = new double[3];
        double[] quat4 = new double[4];
        PoseTransition singleTr = null;
        ServerLevel singleLevel = null;
        ArrayList<PoseTransition> batchTr = null;
        ArrayList<ServerLevel> batchLevels = null;
        for (int i = 0; i < count; i++) {
            int off = ServerPolicyCodec.BLOCK_COLLIDER_POSE_HDR_BYTES + i * ServerPolicyCodec.BLOCK_COLLIDER_POSE_BYTES;
            int id = HostCallCodec.getLe32(in, off);
            int flags = HostCallCodec.getLe32(in, off + 4);
            int dim = HostCallCodec.getLe32(in, off + 8);
            double px = Double.longBitsToDouble(HostCallCodec.getLe64(in, off + 12));
            double py = Double.longBitsToDouble(HostCallCodec.getLe64(in, off + 20));
            double pz = Double.longBitsToDouble(HostCallCodec.getLe64(in, off + 28));
            float pivX = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 36));
            float pivY = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 40));
            float pivZ = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 44));
            float qx = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 48));
            float qy = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 52));
            float qz = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 56));
            float qw = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 60));
            float scale = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 64));
            long anchorBits = HostCallCodec.getLe64(in, off + 68);

            if (!isValidRawPose(id, flags, px, py, pz, pivX, pivY, pivZ, qx, qy, qz, qw, scale, anchorBits)) {
                continue;
            }
            if (!SERVER.hasVolume(slot, id)) {
                continue;
            }
            ServerLevel level = ad.levelForDim(dim);
            if (level == null) {
                continue;
            }
            pos3[0] = px;
            pos3[1] = py;
            pos3[2] = pz;
            quat4[0] = qx;
            quat4[1] = qy;
            quat4[2] = qz;
            quat4[3] = qw;
            Entity anchor = null;
            if ((flags & ServerPolicyCodec.COLLIDER_POSE_ANCHORED) != 0) {
                anchor = ad.resolveTargetEntity(srv, anchorBits, (int) anchorBits);
                if (anchor == null || anchor.isRemoved() || anchor.level() != level) {
                    continue;
                }
                if ((flags & ServerPolicyCodec.COLLIDER_POSE_ANCHOR_TURN) != 0) {
                    applyAnchorYaw(pos3, quat4, anchor.getPreciseBodyRotation(1.0f));
                }
                pos3[0] += anchor.getX();
                pos3[1] += anchor.getY();
                pos3[2] += anchor.getZ();
            }
            Pose newPose = Pose.create(
                dim, flags, pos3[0], pos3[1], pos3[2],
                pivX, pivY, pivZ,
                quat4[0], quat4[1], quat4[2], quat4[3],
                scale, anchor);
            if (newPose == null) {
                continue;
            }
            PoseTransition tr = SERVER.applyPose(slot, id, newPose);
            if (tr == null) {
                continue;
            }
            accepted++;
            if (tr.shouldCarry()) {
                if (singleTr == null && batchTr == null) {
                    singleTr = tr;
                    singleLevel = level;
                } else {
                    if (batchTr == null) {
                        batchTr = new ArrayList<>(4);
                        batchLevels = new ArrayList<>(4);
                        batchTr.add(singleTr);
                        batchLevels.add(singleLevel);
                        singleTr = null;
                        singleLevel = null;
                    }
                    batchTr.add(tr);
                    batchLevels.add(level);
                }
            }
        }
        // Apply all poses in the batch before carrying/pushing so co-moving adjacent volumes
        // (e.g. descending together) see each other's new poses instead of blocking carry.
        if (singleTr != null) {
            carryAndPushServer(singleLevel, singleTr);
        } else if (batchTr != null) {
            int n = batchTr.size();
            // Deterministic carrier order independent of submission order in the batch.
            for (int i = 1; i < n; i++) {
                PoseTransition kt = batchTr.get(i);
                ServerLevel kl = batchLevels.get(i);
                int j = i - 1;
                while (j >= 0 && Long.compareUnsigned(batchTr.get(j).volumeKey, kt.volumeKey) > 0) {
                    batchTr.set(j + 1, batchTr.get(j));
                    batchLevels.set(j + 1, batchLevels.get(j));
                    j--;
                }
                batchTr.set(j + 1, kt);
                batchLevels.set(j + 1, kl);
            }
            for (int i = 0; i < n; i++) {
                carryAndPushServer(batchLevels.get(i), batchTr.get(i));
            }
        }
        HostCallCodec.putLe32(out, 0, accepted);
        return 4;
    }

    static int hcFree(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.BLOCK_COLLIDER_FREE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int id = HostCallCodec.getLe32(in, 4);
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        boolean ok = id == 0 ? (SERVER.clearSlot(slot) > 0) : SERVER.freeVolume(volumeKey(slot, id));
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /** Thread-safely clears all server-side volumes and staged uploads owned by {@code slot}. */
    public static int clearServerSlot(int slot) {
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS) return 0;
        return SERVER.clearSlot(slot);
    }

    /** Thread-safely clears all server-side volumes, staged uploads, and cached dimension IDs. */
    public static void resetServer() {
        SERVER_REGISTRY_GEN.incrementAndGet();
        SERVER.reset();
        CUSTOM_DIMS.clear();
        MOVE_SCRATCH.get().clearResult();
    }

    /** Thread-safely clears all client-side volumes and clears the tracked local-player reference. */
    static void resetClient() {
        CLIENT_REGISTRY_GEN.incrementAndGet();
        CLIENT.reset();
        clientTargetRef = null;
        MOVE_SCRATCH.get().clearResult();
    }

    static boolean isValidRawPose(
        int id,
        int flags,
        double px, double py, double pz,
        float pivX, float pivY, float pivZ,
        float qx, float qy, float qz, float qw,
        float scale,
        long anchorBits
    ) {
        if (id == 0) return false;
        if (!ServerPolicyCodec.isValidColliderPoseFlags(flags, anchorBits)) return false;
        if (!Double.isFinite(px) || !Double.isFinite(py) || !Double.isFinite(pz)) return false;
        if (!Float.isFinite(pivX) || !Float.isFinite(pivY) || !Float.isFinite(pivZ)) return false;
        if (!Float.isFinite(scale) || scale < ServerPolicyCodec.BLOCK_COLLIDER_MIN_SCALE || scale > ServerPolicyCodec.BLOCK_COLLIDER_MAX_SCALE) {
            return false;
        }
        return ClientVfxCodec.isValidUnitQuaternion(qx, qy, qz, qw);
    }

    // ---- Carrying and pushing ----

    /** Clears per-tick server carry deduplication claims (single volatile read when idle). */
    public static void beginServerTick() {
        SERVER.beginTick();
    }

    /** Clears per-tick client carry deduplication claims (single volatile read when idle). */
    public static void beginClientTick() {
        CLIENT.beginTick();
    }

    /** Result of {@link #computeCarryAndPush} for one entity and one {@link PoseTransition}. */
    record CarryStep(
        double x, double y, double z, float dYaw,
        boolean moved, boolean carried, boolean ground,
        boolean airborne, double releaseVx, double releaseVy, double releaseVz
    ) {}

    private static void carryAndPushServer(ServerLevel level, PoseTransition tr) {
        AABB swept = tr.sweptWorldBox();
        if (swept == null) return;
        List<Entity> candidates = level.getEntities((Entity) null, swept, e ->
            e != null
                && !(e instanceof ServerPlayer)
                && !e.isRemoved()
                && !e.noPhysics
                && !e.isSpectator()
                && !e.isPassenger()
                && !tr.newPose.isIgnoredEntity(e));
        for (int i = 0; i < candidates.size(); i++) {
            carryAndPushEntity(SERVER, candidates.get(i), tr);
        }
    }

    /**
     * Carries {@code entity} if it stood on {@code tr.oldPose} (at most one distinct carrier
     * volume per entity per tick) and pushes it out of any overlap with {@code tr.newPose}.
     * Used for non-player entities on the server and the local player on the client.
     */
    static void carryAndPushEntity(Entity entity, PoseTransition tr) {
        if (entity == null) return;
        Level level = entity.level();
        ColliderWorld world = (level != null && level.isClientSide()) ? CLIENT : SERVER;
        carryAndPushEntity(world, entity, tr);
    }

    static void carryAndPushEntity(ColliderWorld world, Entity entity, PoseTransition tr) {
        if (entity == null || entity.isRemoved() || entity.noPhysics || entity.isSpectator() || entity.isPassenger()) {
            if (world != null && world.clientSide && (entity == null || isClientTarget(entity))) {
                world.clearAirCarry();
            }
            return;
        }
        if (tr == null || !tr.shouldCarry() || tr.newPose.isIgnoredEntity(entity)) {
            return;
        }
        boolean trackAir = world != null && world.clientSide && isClientTarget(entity);
        boolean airEligible = trackAir && isAirCarryEligible(entity);
        if (trackAir && !airEligible) {
            world.clearAirCarry();
        }
        AABB bb = entity.getBoundingBox();
        Level level = entity.level();
        ClimbablePredicate climbPred = null;
        if (entity instanceof LivingEntity le) {
            Mc264Adapter ad = Mc264Adapter.active();
            if (ad != null) {
                boolean clientSide = level != null && level.isClientSide();
                boolean isPlayer = le instanceof Player;
                boolean fallFlying = le.isFallFlying();
                climbPred = (sid, below) -> isStateClimbableLive(ad, sid, below, clientSide, isPlayer, fallFlying);
            }
        }
        CarryStep step = computeCarryAndPush(
            world, entity, level, entity.getId(), tr,
            entity.getX(), entity.getY(), entity.getZ(),
            bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ,
            entity.getYRot(), climbPred, trackAir, airEligible, entity.onGround());
        if (step == null) {
            return;
        }
        if (step.moved) {
            entity.setPos(step.x, step.y, step.z);
        }
        if (Float.isFinite(step.dYaw) && Math.abs(step.dYaw) > 1.0e-5f) {
            entity.setYRot(entity.getYRot() + step.dYaw);
            entity.setYHeadRot(entity.getYHeadRot() + step.dYaw);
        }
        if (step.ground) {
            entity.setOnGround(true);
            entity.resetFallDistance();
        } else if (step.carried && !step.airborne) {
            entity.resetFallDistance();
        }
        if (step.releaseVx != 0.0 || step.releaseVy != 0.0 || step.releaseVz != 0.0) {
            applyReleaseVelocity(entity, step.releaseVx, step.releaseVy, step.releaseVz);
        }
    }

    /**
     * Shared carry + push-out solver used by {@link #carryAndPushEntity} and unit tests.
     * Deduplicates carry to one primary volume per {@code entityId} per tick in {@code world}
     * (while always running push-out) and clips both carry and push-out against vanilla terrain
     * and all other active volumes in {@code world}.
     */
    static CarryStep computeCarryAndPush(
        ColliderWorld world,
        Entity entity,
        Level level,
        int entityId,
        PoseTransition tr,
        double ex, double ey, double ez,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ,
        float yawDeg
    ) {
        return computeCarryAndPush(world, entity, level, entityId, tr, ex, ey, ez, minX, minY, minZ, maxX, maxY, maxZ, yawDeg, null);
    }

    static CarryStep computeCarryAndPush(
        ColliderWorld world,
        Entity entity,
        Level level,
        int entityId,
        PoseTransition tr,
        double ex, double ey, double ez,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ,
        float yawDeg,
        ClimbablePredicate climbPred
    ) {
        return computeCarryAndPush(
            world, entity, level, entityId, tr, ex, ey, ez,
            minX, minY, minZ, maxX, maxY, maxZ, yawDeg, climbPred,
            false, false, false);
    }

    static CarryStep computeCarryAndPush(
        ColliderWorld world,
        Entity entity,
        Level level,
        int entityId,
        PoseTransition tr,
        double ex, double ey, double ez,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ,
        float yawDeg,
        ClimbablePredicate climbPred,
        boolean trackAirCarry,
        boolean airCarryEligible,
        boolean entityOnGround
    ) {
        if (tr == null || !tr.shouldCarry()) {
            return null;
        }
        VolumeGeometry geom = tr.geom;
        Pose oldPose = tr.oldPose;
        Pose newPose = tr.newPose;
        boolean moved = false;
        boolean carried = false;
        boolean ground = false;
        boolean airborne = false;
        float dYaw = 0.0f;
        double releaseVx = 0.0;
        double releaseVy = 0.0;
        double releaseVz = 0.0;
        double[] applied = new double[3];
        boolean useAirCarry = trackAirCarry && world != null && world.clientSide;

        // 1. Carry if standing on, climbing, or (client local player) airborne near the last-supported
        //    volume at oldPose (once per entity per tick across distinct volumes).
        double[] tmp = new double[3];
        boolean stood = isStandingOn(geom, oldPose, minX, minY, minZ, maxX, maxY, maxZ);
        boolean climbed = !stood && climbPred != null && isClimbingOn(geom, oldPose, ex, ey, ez, climbPred, tmp);
        boolean airCarried = false;
        if (useAirCarry) {
            if (!airCarryEligible) {
                world.clearAirCarry();
            } else if (!stood && !climbed && world.isAirCarrier(entityId, tr.volumeKey, newPose.dim)) {
                if (entityOnGround) {
                    world.clearAirCarry();
                } else if (isWithinAirCarryProximity(geom, oldPose, minX, minY, minZ, maxX, maxY, maxZ)) {
                    airCarried = true;
                } else {
                    boolean inRange = isWithinAirCarryReleaseRange(geom, oldPose, minX, minY, minZ, maxX, maxY, maxZ);
                    double[] rel = world.releaseAirCarry(entityId, tr.volumeKey, inRange);
                    if (rel != null) {
                        releaseVx = rel[0];
                        releaseVy = rel[1];
                        releaseVz = rel[2];
                    }
                }
            }
        }
        if (stood || climbed || airCarried) {
            oldPose.worldToLocal(ex, ey, ez, tmp);
            newPose.localToWorld(tmp[0], tmp[1], tmp[2], tmp);
            double dx = tmp[0] - ex;
            double dy = tmp[1] - ey;
            double dz = tmp[2] - ez;
            boolean validJump = Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz)
                && dx * dx + dy * dy + dz * dz <= MAX_CARRY_JUMP * MAX_CARRY_JUMP;
            if (validJump && (world == null || world.tryClaimCarry(entityId, tr.volumeKey))) {
                carried = true;
                if (airCarried) {
                    airborne = true;
                }
                if (dx != 0.0 || dy != 0.0 || dz != 0.0) {
                    clipCarryOrPush(world, entity, level, newPose.dim, tr.volumeKey,
                        minX, minY, minZ, maxX, maxY, maxZ, dx, dy, dz, applied);
                    if (applied[0] != 0.0 || applied[1] != 0.0 || applied[2] != 0.0) {
                        ex += applied[0];
                        ey += applied[1];
                        ez += applied[2];
                        minX += applied[0];
                        minY += applied[1];
                        minZ += applied[2];
                        maxX += applied[0];
                        maxY += applied[1];
                        maxZ += applied[2];
                        moved = true;
                    }
                }
                float dyaw = computeCarryYawDelta(oldPose, newPose, yawDeg);
                if (Float.isFinite(dyaw) && Math.abs(dyaw) > 1.0e-5f) {
                    dYaw = dyaw;
                }
                if (stood) {
                    ground = true;
                }
                if (useAirCarry && airCarryEligible) {
                    if (stood || airCarried) {
                        world.recordAirCarryStep(entityId, tr.volumeKey, newPose.dim, dx, dy, dz);
                    } else if (climbed) {
                        world.clearAirCarryIfOther(tr.volumeKey);
                    }
                }
            } else if (!validJump && airCarried && useAirCarry) {
                world.clearAirCarry();
            }
        }

        // 2. Push out if overlapping the volume at newPose (always runs, even if another volume carried).
        double[] pushWorld = computePushOutWorld(geom, oldPose, newPose, minX, minY, minZ, maxX, maxY, maxZ);
        if (pushWorld != null) {
            clipCarryOrPush(world, entity, level, newPose.dim, tr.volumeKey,
                minX, minY, minZ, maxX, maxY, maxZ, pushWorld[0], pushWorld[1], pushWorld[2], applied);
            if (applied[0] * applied[0] + applied[1] * applied[1] + applied[2] * applied[2] > 0.0) {
                ex += applied[0];
                ey += applied[1];
                ez += applied[2];
                minX += applied[0];
                minY += applied[1];
                minZ += applied[2];
                maxX += applied[0];
                maxY += applied[1];
                maxZ += applied[2];
                moved = true;
                if (pushWorld[3] > 0.0 && applied[1] >= 0.0) {
                    ground = true;
                    airborne = false;
                }
            }
            if (newPose.reportCompression && world != null && !world.clientSide && entityId != 0) {
                double rx = pushWorld[0] - applied[0];
                double ry = pushWorld[1] - applied[1];
                double rz = pushWorld[2] - applied[2];
                if (rx * rx + ry * ry + rz * rz > COMPRESSION_EPS * COMPRESSION_EPS) {
                    double[] rem = computePushOutWorld(geom, null, newPose, minX, minY, minZ, maxX, maxY, maxZ);
                    if (rem != null) {
                        double depth = Math.sqrt(rem[0] * rem[0] + rem[1] * rem[1] + rem[2] * rem[2]);
                        if (Double.isFinite(depth) && depth > COMPRESSION_EPS) {
                            int ownerSlot = (int) (tr.volumeKey >>> 32);
                            int volumeId = (int) tr.volumeKey;
                            world.recordCompression(entityId, ownerSlot, volumeId, newPose.dim,
                                (float) depth, (float) rem[0], (float) rem[1], (float) rem[2]);
                        }
                    }
                }
            }
        }
        if (!moved && !carried && !ground && dYaw == 0.0f
            && releaseVx == 0.0 && releaseVy == 0.0 && releaseVz == 0.0) {
            return null;
        }
        return new CarryStep(ex, ey, ez, dYaw, moved, carried, ground, airborne, releaseVx, releaseVy, releaseVz);
    }

    private static void clipCarryOrPush(
        ColliderWorld world,
        Entity entity,
        Level level,
        int dim,
        long excludeKey,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ,
        double dx, double dy, double dz,
        double[] out3
    ) {
        double vx = dx;
        double vy = dy;
        double vz = dz;
        if (level != null) {
            Vec3 c = Entity.collideBoundingBox(
                entity, new Vec3(dx, dy, dz), new AABB(minX, minY, minZ, maxX, maxY, maxZ), level, List.of());
            vx = c.x;
            vy = c.y;
            vz = c.z;
        }
        if (world != null && (vx != 0.0 || vy != 0.0 || vz != 0.0)) {
            double[] other = world.collideBoxExcluding(
                entity, dim, excludeKey,
                minX, minY, minZ, maxX, maxY, maxZ,
                dx, dy, dz, vx, vy, vz,
                true, 0.0f, 0.0, 0.0, 0.0);
            if (other != null) {
                vx = other[0];
                vy = other[1];
                vz = other[2];
            }
        }
        out3[0] = vx;
        out3[1] = vy;
        out3[2] = vz;
    }

    /** Vanilla {@code Entity.applyMovementEmissionAndPlaySound} horizontal distance scale. */
    static final float STEP_DIST_FACTOR = 0.6f;
    /** Vanilla {@code Entity.playStepSound} volume multiplier applied to {@link BlockSoundSet#volume()}. */
    static final float STEP_VOLUME_SCALE = 0.15f;
    /** Downward probe depth matching vanilla {@code Entity.getOnPos()} ({@code 0.2f}). */
    static final double STEP_PROBE_DOWN = 0.2;
    /** Maximum single-move relative distance counted toward footsteps before treating as a teleport. */
    static final double STEP_MAX_DELTA = 4.0;
    /** Hard cap on tracked per-entity step accumulators per {@link ColliderWorld}. */
    private static final int MAX_STEP_TRACKERS = 4096;

    /** Supporting solid block and volume-local horizontal anchor returned by {@link ColliderWorld#findSupportingBlock}. */
    record SupportHit(long volumeKey, int stateId, double localA, double localB, double scale) {}

    private static final class StepTracker {
        long volumeKey;
        double lastA;
        double lastB;
        boolean hasAnchor;
        float accum;
        float nextStep = 1.0f;
    }

    /** Returns {@code true} when {@code moverType} represents entity-initiated walking (never piston/shulker push). */
    static boolean isWalkingMoverType(MoverType moverType) {
        return moverType == MoverType.SELF || moverType == MoverType.PLAYER;
    }

    /** Pure eligibility predicate matching vanilla walking step-sound suppression rules. */
    static boolean shouldEmitVolumeStep(
        boolean noPhysics,
        boolean spectator,
        boolean removed,
        boolean silent,
        boolean passenger,
        boolean swimming,
        boolean inWater,
        boolean steppingCarefully,
        boolean fallFlying,
        boolean abilitiesFlying,
        boolean grounded
    ) {
        return grounded
            && !noPhysics && !spectator && !removed && !silent
            && !passenger && !swimming && !inWater
            && !steppingCarefully && !fallFlying && !abilitiesFlying;
    }

    private static void maybePlayVolumeStepSound(Entity entity, MoverType moverType, boolean supportedByMove) {
        if (!isWalkingMoverType(moverType) || !(entity instanceof LivingEntity le)) {
            return;
        }
        Level level = entity.level();
        if (level == null) return;
        boolean client = level.isClientSide();
        if (client) {
            if (!hasClientVolumes || !isClientTarget(entity) || !entity.isLocalInstanceAuthoritative()) return;
        } else {
            if (!hasServerVolumes) return;
        }
        ColliderWorld world = client ? CLIENT : SERVER;
        boolean abilitiesFlying = le instanceof Player p && p.getAbilities().flying;
        if (!shouldEmitVolumeStep(
            entity.noPhysics, entity.isSpectator(), entity.isRemoved(), entity.isSilent(),
            entity.isPassenger(), entity.isSwimming(), entity.isInWater(),
            entity.isSteppingCarefully(), le.isFallFlying(), abilitiesFlying,
            supportedByMove || entity.onGround())) {
            world.clearStepAnchor(entity.getId());
            return;
        }
        // Avoid duplicate step sounds when vanilla terrain already provides the supporting block.
        if (!level.getBlockState(entity.getOnPos()).isAir()) {
            world.clearStepAnchor(entity.getId());
            return;
        }
        AABB bb = entity.getBoundingBox();
        int stateId = world.recordStepAndPickState(
            entity, entity.getId(), fastDimId(level),
            entity.getX(), entity.getY(), entity.getZ(),
            bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
        if (stateId == 0) return;
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) return;
        BlockState st = ad.resolveBlockStateQuiet(stateId);
        if (st == null || st.isAir()) return;
        BlockSoundSet sounds = st.getSounds(level);
        if (sounds == null) return;
        sounds.stepSound().ifPresent(h -> entity.playSound(h, sounds.volume() * STEP_VOLUME_SCALE, sounds.pitch()));
    }
    /** Minimum dot product between a volume's local {@code +Y} and world {@code +Y} for climbing (45 deg). */
    static final double CLIMBABLE_MIN_UP_DOT = 0.7071067811865476;

    /** Tests whether a volume cell's {@code stateId} (with {@code belowStateId} at {@code y - 1}) is climbable. */
    @FunctionalInterface
    interface ClimbablePredicate {
        boolean isClimbable(int stateId, int belowStateId);
    }

    private static boolean safeHasTag(BlockState st, TagKey<Block> tag) {
        try {
            return st.is(tag);
        } catch (IllegalStateException unbound) {
            // MappedRegistry$TagSet.unbound() throws before registry tags are bound.
            return false;
        }
    }

    static boolean isStateClimbableLive(
        Mc264Adapter ad,
        int stateId,
        int belowStateId,
        boolean clientSide,
        boolean isPlayer,
        boolean fallFlying
    ) {
        if (ad == null || stateId == 0 || stateId == -1) return false;
        BlockState st = ad.resolveBlockStateQuiet(stateId);
        if (st == null || st.isAir()) return false;
        if (fallFlying && safeHasTag(st, BlockTags.CAN_GLIDE_THROUGH)) {
            return false;
        }
        if (safeHasTag(st, BlockTags.CLIMBABLE)) {
            return true;
        }
        Block blk = st.getBlock();
        if (blk instanceof TrapDoorBlock
            && Boolean.TRUE.equals(st.getValueOrElse(TrapDoorBlock.OPEN, Boolean.FALSE))
            && belowStateId != 0 && belowStateId != -1) {
            BlockState below = ad.resolveBlockStateQuiet(belowStateId);
            if (below != null && below.getBlock() instanceof LadderBlock
                && below.getValue(LadderBlock.FACING) == st.getValue(TrapDoorBlock.FACING)) {
                return true;
            }
        }
        if (isPlayer && blk instanceof MarrowBlock mb && mb.hasExtrasFlag(McntDefs.MBLX_CLIMBABLE_PLAYER_DRY)) {
            if (Boolean.TRUE.equals(st.getValueOrElse(BlockStateProperties.WATERLOGGED, Boolean.FALSE))) {
                return false;
            }
            return !Mc264BlockLifecycle.isBlockFlagDisabled(clientSide, mb.blockHash(), McntDefs.MBLX_CLIMBABLE_PLAYER_DRY);
        }
        return false;
    }

    /**
     * Returns {@code true} when {@code entity}'s foot position lies inside a climbable cell of an
     * active, tangible volume on its side whose local {@code +Y} is within 45 degrees of world
     * {@code +Y}. Single {@code volatile} read when no volumes are active.
     */
    public static boolean isEntityOnClimbable(LivingEntity entity) {
        if (!hasAnyVolumes || entity == null || entity.noPhysics || entity.isSpectator() || entity.isRemoved()) {
            return false;
        }
        Level level = entity.level();
        if (level == null) return false;
        boolean client = level.isClientSide();
        if (client) {
            if (!hasClientVolumes || !isClientTarget(entity)) return false;
        } else {
            if (!hasServerVolumes) return false;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) return false;
        boolean isPlayer = entity instanceof Player;
        boolean fallFlying = entity.isFallFlying();
        ColliderWorld world = client ? CLIENT : SERVER;
        return world.isOnClimbable(
            entity, fastDimId(level), entity.getX(), entity.getY(), entity.getZ(),
            (sid, below) -> isStateClimbableLive(ad, sid, below, client, isPlayer, fallFlying));
    }

    static boolean isClimbingOn(
        VolumeGeometry geom,
        Pose pose,
        double ex, double ey, double ez,
        ClimbablePredicate pred,
        double[] tmp3
    ) {
        if (geom == null || (!geom.hasSolid && !geom.hasNonSolid) || pose == null || pose.intangible || pred == null) {
            return false;
        }
        if (pose.r11 < CLIMBABLE_MIN_UP_DOT) {
            return false;
        }
        pose.worldToLocal(ex, ey, ez, tmp3);
        if (!Double.isFinite(tmp3[0]) || !Double.isFinite(tmp3[1]) || !Double.isFinite(tmp3[2])) {
            return false;
        }
        double fx = Math.floor(tmp3[0]);
        double fy = Math.floor(tmp3[1]);
        double fz = Math.floor(tmp3[2]);
        if (fx < Short.MIN_VALUE || fx > Short.MAX_VALUE
            || fy < Short.MIN_VALUE || fy > Short.MAX_VALUE
            || fz < Short.MIN_VALUE || fz > Short.MAX_VALUE) {
            return false;
        }
        int bx = (int) fx;
        int by = (int) fy;
        int bz = (int) fz;
        int sid = geom.stateAt(bx, by, bz);
        if (sid == 0) return false;
        int below = geom.stateAt(bx, by - 1, bz);
        return pred.isClimbable(sid, below);
    }
    static boolean isStandingOn(
        VolumeGeometry geom,
        Pose pose,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ
    ) {
        if (geom == null || !geom.hasSolid || pose == null || pose.intangible) return false;
        double inset = 1.0e-4;
        double px0 = minX + inset;
        double pz0 = minZ + inset;
        double px1 = maxX - inset;
        double pz1 = maxZ - inset;
        if (px0 >= px1 || pz0 >= pz1) {
            px0 = minX;
            pz0 = minZ;
            px1 = maxX;
            pz1 = maxZ;
        }
        double[] lb = new double[6];
        if (!pose.toLocalBox(px0, minY - STAND_PROBE_DOWN, pz0, px1, Math.min(maxY, minY + STAND_PROBE_UP), pz1, lb)) {
            return false;
        }
        return geom.intersectsLocalBox(lb);
    }

    static boolean isAirCarryStateEligible(
        boolean removed,
        boolean noPhysics,
        boolean spectator,
        boolean passenger,
        boolean swimming,
        boolean inLiquid,
        boolean fallFlying,
        boolean creativeFlying
    ) {
        return !removed && !noPhysics && !spectator && !passenger
            && !swimming && !inLiquid && !fallFlying && !creativeFlying;
    }

    static boolean isAirCarryEligible(Entity entity) {
        if (entity == null) return false;
        boolean fallFlying = entity instanceof LivingEntity le && le.isFallFlying();
        boolean creativeFlying = entity instanceof Player p && p.getAbilities().flying;
        return isAirCarryStateEligible(
            entity.isRemoved(), entity.noPhysics, entity.isSpectator(), entity.isPassenger(),
            entity.isSwimming(), entity.isInLiquid(), fallFlying, creativeFlying);
    }

    static boolean isWithinAirCarryProximity(
        VolumeGeometry geom,
        Pose pose,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ
    ) {
        if (geom == null || !geom.hasSolid || pose == null || pose.intangible) return false;
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
            || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)) {
            return false;
        }
        double[] lb = new double[6];
        if (!pose.toLocalBox(
            minX - AIR_CARRY_HORIZ_MARGIN, minY - AIR_CARRY_ABOVE_MAX, minZ - AIR_CARRY_HORIZ_MARGIN,
            maxX + AIR_CARRY_HORIZ_MARGIN, minY + AIR_CARRY_BELOW_MAX, maxZ + AIR_CARRY_HORIZ_MARGIN,
            lb)) {
            return false;
        }
        return geom.intersectsLocalBox(lb);
    }

    static boolean isWithinAirCarryReleaseRange(
        VolumeGeometry geom,
        Pose pose,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ
    ) {
        if (geom == null || !geom.hasSolid || pose == null || pose.intangible) return false;
        double[] lp = new double[3];
        pose.worldToLocal(0.5 * (minX + maxX), minY, 0.5 * (minZ + maxZ), lp);
        if (!Double.isFinite(lp[0]) || !Double.isFinite(lp[1]) || !Double.isFinite(lp[2])) return false;
        double dx = lp[0] < geom.minX ? geom.minX - lp[0] : (lp[0] > geom.maxX ? lp[0] - geom.maxX : 0.0);
        double dy = lp[1] < geom.minY ? geom.minY - lp[1] : (lp[1] > geom.maxY ? lp[1] - geom.maxY : 0.0);
        double dz = lp[2] < geom.minZ ? geom.minZ - lp[2] : (lp[2] > geom.maxZ ? lp[2] - geom.maxZ : 0.0);
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz) * pose.scale;
        return Double.isFinite(dist) && dist <= AIR_CARRY_RELEASE_MAX_DIST;
    }

    /** Returns a finite velocity vector clamped to {@link #MAX_AIR_CARRY_RELEASE_SPEED}, or {@code null} if zero/non-finite. */
    static double[] clampReleaseVelocity(double vx, double vy, double vz) {
        if (!Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) return null;
        double maxAbs = Math.max(Math.abs(vx), Math.max(Math.abs(vy), Math.abs(vz)));
        if (maxAbs <= 0.0) return null;
        // Normalize by maxAbs before squaring so extreme finite values cannot overflow to Infinity.
        double sx = vx / maxAbs;
        double sy = vy / maxAbs;
        double sz = vz / maxAbs;
        double norm = Math.sqrt(sx * sx + sy * sy + sz * sz);
        double speed = maxAbs * norm;
        if (!Double.isFinite(speed) || speed > MAX_AIR_CARRY_RELEASE_SPEED) {
            double k = MAX_AIR_CARRY_RELEASE_SPEED / norm;
            vx = sx * k;
            vy = sy * k;
            vz = sz * k;
        }
        if (!Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) return null;
        return new double[] { vx, vy, vz };
    }

    private static void applyReleaseVelocity(Entity entity, double rvx, double rvy, double rvz) {
        if (entity == null || (rvx == 0.0 && rvy == 0.0 && rvz == 0.0)) return;
        Vec3 cur = entity.getDeltaMovement();
        double nx = cur.x + rvx;
        double ny = cur.y + rvy;
        double nz = cur.z + rvz;
        if (Double.isFinite(nx) && Double.isFinite(ny) && Double.isFinite(nz)) {
            entity.setDeltaMovement(nx, ny, nz);
        }
    }

    private static void updateClientAirCarryAfterMove(Entity entity, boolean supportedByMove, long supportKey) {
        if (!isAirCarryEligible(entity)) {
            CLIENT.clearAirCarry();
            return;
        }
        Level level = entity.level();
        if (level == null || !level.isClientSide()) {
            CLIENT.clearAirCarry();
            return;
        }
        int dim = fastDimId(level);
        if (supportedByMove && supportKey != 0L) {
            CLIENT.noteAirCarrySupport(entity.getId(), supportKey, dim);
            return;
        }
        if (!CLIENT.hasAirCarry) {
            return;
        }
        AABB bb = entity.getBoundingBox();
        if (entity.onGround()) {
            CLIENT.clearAirCarryIfNotStanding(
                entity, entity.getId(), dim, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
        } else {
            double[] rel = CLIENT.checkAirCarryProximityOrRelease(
                entity, entity.getId(), dim, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
            if (rel != null) {
                applyReleaseVelocity(entity, rel[0], rel[1], rel[2]);
            }
        }
    }

    /** Computes the wrapped Minecraft yaw delta (degrees) induced by moving from {@code oldPose} to {@code newPose}. */
    static float computeCarryYawDelta(Pose oldPose, Pose newPose, float currentYawDeg) {
        double rad = Math.toRadians(currentYawDeg);
        double fx = -Math.sin(rad);
        double fz = Math.cos(rad);
        // Rotate world horizontal forward into oldPose local space (R_old^T * f).
        double lx = oldPose.r00 * fx + oldPose.r20 * fz;
        double ly = oldPose.r01 * fx + oldPose.r21 * fz;
        double lz = oldPose.r02 * fx + oldPose.r22 * fz;
        // Rotate back into world space using newPose (R_new * l).
        double nx = newPose.r00 * lx + newPose.r01 * ly + newPose.r02 * lz;
        double nz = newPose.r20 * lx + newPose.r21 * ly + newPose.r22 * lz;
        if (nx * nx + nz * nz < 1.0e-8) {
            return 0.0f;
        }
        double newYaw = Math.toDegrees(Math.atan2(-nx, nz));
        float d = (float) (newYaw - currentYawDeg) % 360.0f;
        if (d >= 180.0f) d -= 360.0f;
        if (d < -180.0f) d += 360.0f;
        return d;
    }

    /**
     * Computes a world-space minimum-translation push-out vector {@code [px, py, pz, pushedUpFlag]}
     * if the world AABB overlaps any solid block of {@code geom} at {@code pose}, else {@code null}.
     */
    static double[] computePushOutWorld(
        VolumeGeometry geom,
        Pose pose,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ
    ) {
        return computePushOutWorld(geom, null, pose, minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * Computes a world-space push-out vector {@code [px, py, pz, pushedUpFlag]} if the world AABB
     * overlaps {@code geom} at {@code pose}, preferring an unobstructed escape aligned with the
     * volume's local surface motion from {@code oldPose} to {@code pose} when provided.
     */
    static double[] computePushOutWorld(
        VolumeGeometry geom,
        Pose oldPose,
        Pose pose,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ
    ) {
        if (geom == null || !geom.hasSolid || pose == null || pose.intangible) return null;
        double[] lb = new double[6];
        if (!pose.toLocalBox(minX, minY, minZ, maxX, maxY, maxZ, lb)) return null;
        double[] motionLocal = null;
        if (oldPose != null && !oldPose.sameTransform(pose)) {
            double cx = 0.5 * (minX + maxX);
            double cy = 0.5 * (minY + maxY);
            double cz = 0.5 * (minZ + maxZ);
            double[] prev = new double[3];
            pose.worldToLocal(cx, cy, cz, prev);
            oldPose.localToWorld(prev[0], prev[1], prev[2], prev);
            double[] mv = new double[3];
            pose.worldVecToLocal(cx - prev[0], cy - prev[1], cz - prev[2], mv);
            if (Double.isFinite(mv[0]) && Double.isFinite(mv[1]) && Double.isFinite(mv[2])) {
                motionLocal = mv;
            }
        }
        double maxLocalPush = MAX_PUSH_STEP * pose.invScale;
        double[] totalLocal = new double[3];
        double[] step = new double[3];
        boolean moved = false;
        boolean pushedUp = false;
        for (int iter = 0; iter < MAX_PUSH_ITERS; iter++) {
            if (!geom.computeMinPushLocal(lb, pose.upAxis, pose.upSign, iter == 0 ? motionLocal : null, maxLocalPush, step)) {
                break;
            }
            lb[0] += step[0];
            lb[1] += step[1];
            lb[2] += step[2];
            lb[3] += step[0];
            lb[4] += step[1];
            lb[5] += step[2];
            totalLocal[0] += step[0];
            totalLocal[1] += step[1];
            totalLocal[2] += step[2];
            if (step[pose.upAxis] * pose.upSign > 0.0) {
                pushedUp = true;
            }
            moved = true;
        }
        if (!moved) return null;
        double[] w = new double[4];
        pose.localVecToWorld(totalLocal[0], totalLocal[1], totalLocal[2], w);
        if (!Double.isFinite(w[0]) || !Double.isFinite(w[1]) || !Double.isFinite(w[2])) {
            return null;
        }
        double lenSq = w[0] * w[0] + w[1] * w[1] + w[2] * w[2];
        if (lenSq <= 0.0) return null;
        if (lenSq > MAX_PUSH_STEP * MAX_PUSH_STEP) {
            double k = MAX_PUSH_STEP / Math.sqrt(lenSq);
            w[0] *= k;
            w[1] *= k;
            w[2] *= k;
        }
        w[3] = pushedUp ? 1.0 : 0.0;
        return w;
    }

    // ---- Immutable Pose ----

    static final class Pose {
        final int dim;
        final int flags;
        final boolean teleport;
        final boolean intangible;
        final boolean hitProjectiles;
        final boolean reportCompression;
        final double posX, posY, posZ;
        final double pivX, pivY, pivZ;
        final double qx, qy, qz, qw;
        final double scale;
        final double invScale;
        final double r00, r01, r02;
        final double r10, r11, r12;
        final double r20, r21, r22;
        /** Dominant local axis aligned with world {@code +Y}: {@code 0=X, 1=Y, 2=Z}. */
        final int upAxis;
        /** {@code +1} if {@code +upAxis} faces world {@code +Y}, else {@code -1}. */
        final int upSign;
        final int hAxisA;
        final int hAxisB;
        final WeakReference<Entity> anchorRef;
        final int anchorEntityId;

        private Pose(
            int dim, int flags,
            double posX, double posY, double posZ,
            double pivX, double pivY, double pivZ,
            double qx, double qy, double qz, double qw,
            double scale, double invScale,
            Entity anchor
        ) {
            this.dim = dim;
            this.flags = flags;
            this.teleport = (flags & ServerPolicyCodec.COLLIDER_POSE_TELEPORT) != 0;
            this.intangible = (flags & ServerPolicyCodec.COLLIDER_POSE_INTANGIBLE) != 0;
            this.hitProjectiles = !this.intangible && (flags & ServerPolicyCodec.COLLIDER_POSE_HIT_PROJECTILES) != 0;
            this.reportCompression = !this.intangible && !this.teleport && (flags & ServerPolicyCodec.COLLIDER_POSE_REPORT_COMPRESSION) != 0;
            this.posX = posX;
            this.posY = posY;
            this.posZ = posZ;
            this.pivX = pivX;
            this.pivY = pivY;
            this.pivZ = pivZ;
            this.qx = qx;
            this.qy = qy;
            this.qz = qz;
            this.qw = qw;
            this.scale = scale;
            this.invScale = invScale;
            this.r00 = 1.0 - 2.0 * (qy * qy + qz * qz);
            this.r01 = 2.0 * (qx * qy - qz * qw);
            this.r02 = 2.0 * (qx * qz + qy * qw);
            this.r10 = 2.0 * (qx * qy + qz * qw);
            this.r11 = 1.0 - 2.0 * (qx * qx + qz * qz);
            this.r12 = 2.0 * (qy * qz - qx * qw);
            this.r20 = 2.0 * (qx * qz - qy * qw);
            this.r21 = 2.0 * (qy * qz + qx * qw);
            this.r22 = 1.0 - 2.0 * (qx * qx + qy * qy);
            // Local direction of world +Y is row 1 of R (R^T * (0, 1, 0)).
            double ax = Math.abs(r10);
            double ay = Math.abs(r11);
            double az = Math.abs(r12);
            if (ay >= ax && ay >= az) {
                this.upAxis = 1;
                this.upSign = r11 >= 0.0 ? 1 : -1;
                this.hAxisA = 0;
                this.hAxisB = 2;
            } else if (ax >= az) {
                this.upAxis = 0;
                this.upSign = r10 >= 0.0 ? 1 : -1;
                this.hAxisA = 1;
                this.hAxisB = 2;
            } else {
                this.upAxis = 2;
                this.upSign = r12 >= 0.0 ? 1 : -1;
                this.hAxisA = 0;
                this.hAxisB = 1;
            }
            this.anchorRef = anchor != null ? new WeakReference<>(anchor) : null;
            this.anchorEntityId = anchor != null ? anchor.getId() : 0;
        }

        static Pose create(
            int dim, int flags,
            double posX, double posY, double posZ,
            double pivX, double pivY, double pivZ,
            double qx, double qy, double qz, double qw,
            double scale,
            Entity anchor
        ) {
            if (!Double.isFinite(posX) || !Double.isFinite(posY) || !Double.isFinite(posZ)) return null;
            if (Math.abs(posX) > MAX_WORLD_XZ || Math.abs(posZ) > MAX_WORLD_XZ || Math.abs(posY) > MAX_WORLD_Y) {
                return null;
            }
            if (!Double.isFinite(pivX) || !Double.isFinite(pivY) || !Double.isFinite(pivZ)) return null;
            if (!Double.isFinite(scale) || scale < 1.0e-3d || scale > ServerPolicyCodec.BLOCK_COLLIDER_MAX_SCALE) {
                return null;
            }
            double invScale = 1.0 / scale;
            if (!Double.isFinite(invScale)) return null;
            double lenSq = qx * qx + qy * qy + qz * qz + qw * qw;
            if (!Double.isFinite(lenSq) || lenSq <= 0.0) return null;
            double invQ = 1.0 / Math.sqrt(lenSq);
            return new Pose(
                dim, flags, posX, posY, posZ, pivX, pivY, pivZ,
                qx * invQ, qy * invQ, qz * invQ, qw * invQ,
                scale, invScale, anchor);
        }

        /** Returns the world {@code +Y} component of this pose's upward normal ({@code >= 0}). */
        double upWorldY() {
            double uy = upAxis == 1 ? r11 : (upAxis == 0 ? r10 : r12);
            return uy * upSign;
        }

        /** Returns {@code true} when {@link #upAxis} aligns with world {@code +-Y} (upright, yaw-only, or 90-deg roll/pitch). */
        boolean isVerticalUp() {
            return upWorldY() >= 1.0 - 1.0e-9;
        }

        boolean sameTransform(Pose o) {
            return o != null
                && dim == o.dim
                && posX == o.posX && posY == o.posY && posZ == o.posZ
                && pivX == o.pivX && pivY == o.pivY && pivZ == o.pivZ
                && qx == o.qx && qy == o.qy && qz == o.qz && qw == o.qw
                && scale == o.scale;
        }

        boolean isIgnoredEntity(Entity entity) {
            if (entity == null || anchorRef == null) return false;
            Entity anchor = anchorRef.get();
            if (anchor == null) {
                return entity.getId() == anchorEntityId;
            }
            return entity == anchor
                || entity.getRootVehicle() == anchor.getRootVehicle()
                || entity.isPassengerOfSameVehicle(anchor);
        }

        void worldToLocal(double wx, double wy, double wz, double[] out) {
            double dx = wx - posX;
            double dy = wy - posY;
            double dz = wz - posZ;
            out[0] = pivX + (r00 * dx + r10 * dy + r20 * dz) * invScale;
            out[1] = pivY + (r01 * dx + r11 * dy + r21 * dz) * invScale;
            out[2] = pivZ + (r02 * dx + r12 * dy + r22 * dz) * invScale;
        }

        void localToWorld(double lx, double ly, double lz, double[] out) {
            double dx = (lx - pivX) * scale;
            double dy = (ly - pivY) * scale;
            double dz = (lz - pivZ) * scale;
            out[0] = posX + r00 * dx + r01 * dy + r02 * dz;
            out[1] = posY + r10 * dx + r11 * dy + r12 * dz;
            out[2] = posZ + r20 * dx + r21 * dy + r22 * dz;
        }

        void worldVecToLocal(double vx, double vy, double vz, double[] out) {
            out[0] = (r00 * vx + r10 * vy + r20 * vz) * invScale;
            out[1] = (r01 * vx + r11 * vy + r21 * vz) * invScale;
            out[2] = (r02 * vx + r12 * vy + r22 * vz) * invScale;
        }

        void localVecToWorld(double vx, double vy, double vz, double[] out) {
            out[0] = (r00 * vx + r01 * vy + r02 * vz) * scale;
            out[1] = (r10 * vx + r11 * vy + r12 * vz) * scale;
            out[2] = (r20 * vx + r21 * vy + r22 * vz) * scale;
        }

        /**
         * Maps a world-space entity/probe AABB into a volume-aligned local AABB anchored at the
         * bottom center {@code (cx, minY, cz)} so floors stay flat, seams never catch, and
         * sideways/rotated volumes remain walkable along their dominant {@code upAxis}.
         */
        boolean toLocalBox(
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double[] out6
        ) {
            double cx = 0.5 * (minX + maxX);
            double cz = 0.5 * (minZ + maxZ);
            double hw = 0.5 * Math.max(maxX - minX, maxZ - minZ) * invScale;
            double h = (maxY - minY) * invScale;
            double dx = cx - posX;
            double dy = minY - posY;
            double dz = cz - posZ;
            double fx = pivX + (r00 * dx + r10 * dy + r20 * dz) * invScale;
            double fy = pivY + (r01 * dx + r11 * dy + r21 * dz) * invScale;
            double fz = pivZ + (r02 * dx + r12 * dy + r22 * dz) * invScale;
            if (!Double.isFinite(fx) || !Double.isFinite(fy) || !Double.isFinite(fz)
                || !Double.isFinite(hw) || !Double.isFinite(h)) {
                return false;
            }
            if (upAxis == 1) {
                out6[0] = fx - hw; out6[3] = fx + hw;
                out6[2] = fz - hw; out6[5] = fz + hw;
                if (upSign > 0) { out6[1] = fy; out6[4] = fy + h; }
                else { out6[1] = fy - h; out6[4] = fy; }
            } else if (upAxis == 0) {
                out6[1] = fy - hw; out6[4] = fy + hw;
                out6[2] = fz - hw; out6[5] = fz + hw;
                if (upSign > 0) { out6[0] = fx; out6[3] = fx + h; }
                else { out6[0] = fx - h; out6[3] = fx; }
            } else {
                out6[0] = fx - hw; out6[3] = fx + hw;
                out6[1] = fy - hw; out6[4] = fy + hw;
                if (upSign > 0) { out6[2] = fz; out6[5] = fz + h; }
                else { out6[2] = fz - h; out6[5] = fz; }
            }
            return true;
        }

        /** Computes the tight world-space AABB enclosing {@code geom}'s local solid bounds. */
        boolean computeWorldBounds(VolumeGeometry geom, double[] out6) {
            double lcx = 0.5 * (geom.boundMinX + geom.boundMaxX) - pivX;
            double lcy = 0.5 * (geom.boundMinY + geom.boundMaxY) - pivY;
            double lcz = 0.5 * (geom.boundMinZ + geom.boundMaxZ) - pivZ;
            double lhx = 0.5 * (geom.boundMaxX - geom.boundMinX) * scale;
            double lhy = 0.5 * (geom.boundMaxY - geom.boundMinY) * scale;
            double lhz = 0.5 * (geom.boundMaxZ - geom.boundMinZ) * scale;
            double wcx = posX + (r00 * lcx + r01 * lcy + r02 * lcz) * scale;
            double wcy = posY + (r10 * lcx + r11 * lcy + r12 * lcz) * scale;
            double wcz = posZ + (r20 * lcx + r21 * lcy + r22 * lcz) * scale;
            double whx = Math.abs(r00) * lhx + Math.abs(r01) * lhy + Math.abs(r02) * lhz;
            double why = Math.abs(r10) * lhx + Math.abs(r11) * lhy + Math.abs(r12) * lhz;
            double whz = Math.abs(r20) * lhx + Math.abs(r21) * lhy + Math.abs(r22) * lhz;
            out6[0] = wcx - whx;
            out6[1] = wcy - why;
            out6[2] = wcz - whz;
            out6[3] = wcx + whx;
            out6[4] = wcy + why;
            out6[5] = wcz + whz;
            return Double.isFinite(out6[0]) && Double.isFinite(out6[1]) && Double.isFinite(out6[2])
                && Double.isFinite(out6[3]) && Double.isFinite(out6[4]) && Double.isFinite(out6[5]);
        }
    }

    /** Snapshot returned by {@link ColliderWorld#applyPose} for carrying/pushing outside the lock. */
    static final class PoseTransition {
        final long volumeKey;
        final VolumeGeometry geom;
        final Pose oldPose;
        final Pose newPose;
        final double[] oldBounds;
        final double[] newBounds;

        PoseTransition(VolumeGeometry geom, Pose oldPose, Pose newPose, double[] oldBounds, double[] newBounds) {
            this(0L, geom, oldPose, newPose, oldBounds, newBounds);
        }

        PoseTransition(long volumeKey, VolumeGeometry geom, Pose oldPose, Pose newPose, double[] oldBounds, double[] newBounds) {
            this.volumeKey = volumeKey;
            this.geom = geom;
            this.oldPose = oldPose;
            this.newPose = newPose;
            this.oldBounds = oldBounds;
            this.newBounds = newBounds;
        }

        boolean shouldCarry() {
            if (geom == null || (!geom.hasSolid && !geom.hasNonSolid) || oldPose == null || newPose == null) return false;
            if (oldPose.intangible || newPose.intangible || newPose.teleport) return false;
            if (oldPose.dim != newPose.dim || oldPose.sameTransform(newPose)) return false;
            if (oldBounds == null || newBounds == null) return false;
            double dx = newPose.posX - oldPose.posX;
            double dy = newPose.posY - oldPose.posY;
            double dz = newPose.posZ - oldPose.posZ;
            return Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz)
                && dx * dx + dy * dy + dz * dz <= MAX_CARRY_JUMP * MAX_CARRY_JUMP;
        }

        AABB sweptWorldBox() {
            if (oldBounds == null || newBounds == null) return null;
            double pad = 0.5;
            return new AABB(
                Math.min(oldBounds[0], newBounds[0]) - pad,
                Math.min(oldBounds[1], newBounds[1]) - pad,
                Math.min(oldBounds[2], newBounds[2]) - pad,
                Math.max(oldBounds[3], newBounds[3]) + pad,
                Math.max(oldBounds[4], newBounds[4]) + pad,
                Math.max(oldBounds[5], newBounds[5]) + pad
            );
        }
    }

    // ---- Section-native COW ColliderSection & Immutable VolumeGeometry ----

    static long packSectionKey(int sx, int sy, int sz) {
        return (((long) (sx & 0xFFFF)) << 32) | (((long) (sy & 0xFFFF)) << 16) | (sz & 0xFFFFL);
    }

    static int unpackSectionX(long key) { return (short) (key >>> 32); }
    static int unpackSectionY(long key) { return (short) (key >>> 16); }
    static int unpackSectionZ(long key) { return (short) key; }

    static boolean isFullCubeBoxes(double[] boxes) {
        return boxes != null && boxes.length == 6
            && boxes[0] == 0.0 && boxes[1] == 0.0 && boxes[2] == 0.0
            && boxes[3] == 1.0 && boxes[4] == 1.0 && boxes[5] == 1.0;
    }

    static long safeMul3(long a, long b, long c) {
        if (a <= 0L || b <= 0L || c <= 0L) return 0L;
        if (a > Long.MAX_VALUE / b) return Long.MAX_VALUE;
        long ab = a * b;
        if (ab > Long.MAX_VALUE / c) return Long.MAX_VALUE;
        return ab * c;
    }

    static final class ColliderSection {
        static final int VOL = 4096;
        static final int SPARSE_THRESHOLD = 64;
        static final byte KIND_AIR = 0;
        static final byte KIND_FULL_CUBE = 1;
        static final byte KIND_CUSTOM_SOLID = 2;
        static final byte KIND_NON_SOLID = 3;
        private static final int BASE_OVERHEAD_BYTES = 64;
        private static final int MAX_SHAPES_CACHE = 65_536;
        private static final int COMPACT_MIN_PALETTE = 32;
        private static final int COMPACT_MAX_PALETTE_SOFT = VOL * 2;

        // Sparse mode (non-null iff sparse).
        private short[] sparseIdx;
        private int[] sparseState;
        private byte[] sparseKind;
        // Dense / uniform mode (active iff sparseIdx == null).
        private int[] palette;
        private byte[] paletteKind;
        private int paletteLen;
        private Int2IntOpenHashMap paletteLookup;
        private byte[] dataBytes;
        private short[] dataShorts;
        private int count;
        private int solidCount;
        private int nonSolidCount;
        private boolean frozen;
        /** Monotonic section geometry ID from client scene snapshots (0 for server volumes; holds zero strong refs). */
        final long sourceSectionId;

        // Cached section-local bounds computed once before freezing/publishing.
        boolean boundsValid;
        boolean hasSolid;
        boolean hasNonSolid;
        int bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ;
        double minX, minY, minZ, maxX, maxY, maxZ;
        double boundMinX, boundMinY, boundMinZ, boundMaxX, boundMaxY, boundMaxZ;
        double overNegX, overNegY, overNegZ, overPosX, overPosY, overPosZ;

        ColliderSection() {
            this.sparseIdx = new short[4];
            this.sparseState = new int[4];
            this.sparseKind = new byte[4];
            this.sourceSectionId = 0L;
        }

        private ColliderSection(
            short[] sparseIdx, int[] sparseState, byte[] sparseKind,
            int[] palette, byte[] paletteKind, int paletteLen, Int2IntOpenHashMap paletteLookup,
            byte[] dataBytes, short[] dataShorts, int count, int solidCount, int nonSolidCount,
            long sourceSectionId
        ) {
            this.sparseIdx = sparseIdx;
            this.sparseState = sparseState;
            this.sparseKind = sparseKind;
            this.palette = palette;
            this.paletteKind = paletteKind;
            this.paletteLen = paletteLen;
            this.paletteLookup = paletteLookup;
            this.dataBytes = dataBytes;
            this.dataShorts = dataShorts;
            this.count = count;
            this.solidCount = solidCount;
            this.nonSolidCount = nonSolidCount;
            this.sourceSectionId = sourceSectionId;
        }

        static int cellIndex(int lx, int ly, int lz) {
            return ((ly & 15) << 8) | ((lz & 15) << 4) | (lx & 15);
        }

        boolean isSparse() { return sparseIdx != null; }
        int sparseCount() { return count; }
        int sparseIndexAt(int i) { return sparseIdx[i]; }
        int sparseStateAt(int i) { return sparseState[i]; }
        byte sparseKindAt(int i) { return sparseKind[i]; }

        int sectionBytes() {
            if (sparseIdx != null) {
                return BASE_OVERHEAD_BYTES
                    + sparseIdx.length * 2
                    + sparseState.length * 4
                    + sparseKind.length;
            }
            return BASE_OVERHEAD_BYTES
                + palette.length * 5
                + (dataBytes != null ? VOL : 0)
                + (dataShorts != null ? VOL * 2 : 0)
                + (paletteLookup != null ? paletteLookup.size() * 16 : 0);
        }

        static byte classifyAndCacheShape(
            int stateId, Int2ObjectOpenHashMap<double[]> shapes, ShapeResolver resolver
        ) {
            if (stateId == 0) return KIND_AIR;
            if (stateId < 0) return KIND_NON_SOLID;
            if (resolver instanceof AdapterShapeResolver && (stateId & HostCoreRuntime.MOD_BLOCK_STATE_BIT) == 0) {
                int regSize = Block.BLOCK_STATE_REGISTRY.size();
                if (regSize > 0 && stateId >= regSize) return KIND_NON_SOLID;
            }
            double[] boxes = shapes.get(stateId);
            if (boxes != null) {
                if (boxes.length == 0) return KIND_NON_SOLID;
                return isFullCubeBoxes(boxes) ? KIND_FULL_CUBE : KIND_CUSTOM_SOLID;
            }
            boxes = resolver != null ? resolver.resolve(stateId) : EMPTY_BOXES;
            if (boxes == null || boxes.length == 0) return KIND_NON_SOLID;
            if (isFullCubeBoxes(boxes)) {
                if (shapes.size() < MAX_SHAPES_CACHE) shapes.put(stateId, FULL_BLOCK_BOXES);
                return KIND_FULL_CUBE;
            }
            if (shapes.size() >= MAX_SHAPES_CACHE) return KIND_NON_SOLID;
            shapes.put(stateId, boxes);
            return KIND_CUSTOM_SOLID;
        }

        /** Bulk factory converting a sparse section snapshot directly without allocating dense arrays. */
        static ColliderSection fromSparse(
            short[] idxCopy, int[] stateCopy, int cellCount,
            Int2ObjectOpenHashMap<double[]> shapes, ShapeResolver resolver, long sourceSectionId
        ) {
            if (idxCopy == null || stateCopy == null || cellCount <= 0) {
                return new ColliderSection(new short[0], new int[0], new byte[0],
                    null, null, 0, null, null, null, 0, 0, 0, sourceSectionId);
            }
            int limit = Math.min(cellCount, Math.min(idxCopy.length, stateCopy.length));
            if (limit <= 0) {
                return new ColliderSection(new short[0], new int[0], new byte[0],
                    null, null, 0, null, null, null, 0, 0, 0, sourceSectionId);
            }
            short[] idxs = idxCopy.length == limit ? idxCopy : Arrays.copyOf(idxCopy, limit);
            int[] states = stateCopy.length == limit ? stateCopy : Arrays.copyOf(stateCopy, limit);
            byte[] kinds = new byte[limit];
            int out = 0;
            int solid = 0;
            int nonSolid = 0;
            for (int i = 0; i < limit; i++) {
                int idx = idxs[i];
                int sid = states[i];
                if (idx < 0 || idx >= VOL || sid == 0) continue;
                byte k = classifyAndCacheShape(sid, shapes, resolver);
                idxs[out] = (short) idx;
                states[out] = sid;
                kinds[out] = k;
                out++;
                if (k == KIND_FULL_CUBE || k == KIND_CUSTOM_SOLID) solid++;
                else if (k == KIND_NON_SOLID) nonSolid++;
            }
            return new ColliderSection(
                idxs, states, kinds,
                null, null, 0, null, null, null,
                out, solid, nonSolid, sourceSectionId
            );
        }

        /** Bulk factory converting a paletted section snapshot directly without per-voxel hashing. */
        static ColliderSection fromPaletted(
            int[] paletteCopy, byte[] bytesCopy, short[] shortsCopy, int cellCount,
            Int2ObjectOpenHashMap<double[]> shapes, ShapeResolver resolver, long sourceSectionId
        ) {
            if (paletteCopy == null || paletteCopy.length == 0 || cellCount <= 0) {
                return new ColliderSection(new short[0], new int[0], new byte[0],
                    null, null, 0, null, null, null, 0, 0, 0, sourceSectionId);
            }
            if (bytesCopy != null && bytesCopy.length < VOL) {
                return new ColliderSection(new short[0], new int[0], new byte[0],
                    null, null, 0, null, null, null, 0, 0, 0, sourceSectionId);
            }
            if (shortsCopy != null && shortsCopy.length < VOL) {
                return new ColliderSection(new short[0], new int[0], new byte[0],
                    null, null, 0, null, null, null, 0, 0, 0, sourceSectionId);
            }
            int plen = paletteCopy.length;
            if (bytesCopy == null && shortsCopy == null && !(cellCount == VOL && plen == 2)) {
                return new ColliderSection(new short[0], new int[0], new byte[0],
                    null, null, 0, null, null, null, 0, 0, 0, sourceSectionId);
            }
            byte[] pKind = new byte[Math.max(4, plen)];
            pKind[0] = KIND_AIR;
            int[] pal = paletteCopy.length >= 4 ? paletteCopy : Arrays.copyOf(paletteCopy, 4);
            for (int p = 1; p < plen; p++) {
                pKind[p] = classifyAndCacheShape(pal[p], shapes, resolver);
            }
            int solid = 0;
            int nonSolid = 0;
            if (bytesCopy == null && shortsCopy == null && cellCount == VOL && plen == 2) {
                byte k = pKind[1];
                if (k == KIND_FULL_CUBE || k == KIND_CUSTOM_SOLID) solid = VOL;
                else if (k == KIND_NON_SOLID) nonSolid = VOL;
            } else if (bytesCopy != null) {
                for (int i = 0; i < VOL; i++) {
                    int pi = bytesCopy[i] & 0xFF;
                    byte k = pi < plen ? pKind[pi] : KIND_AIR;
                    if (k == KIND_FULL_CUBE || k == KIND_CUSTOM_SOLID) solid++;
                    else if (k == KIND_NON_SOLID) nonSolid++;
                }
            } else if (shortsCopy != null) {
                for (int i = 0; i < VOL; i++) {
                    int pi = shortsCopy[i] & 0xFFFF;
                    byte k = pi < plen ? pKind[pi] : KIND_AIR;
                    if (k == KIND_FULL_CUBE || k == KIND_CUSTOM_SOLID) solid++;
                    else if (k == KIND_NON_SOLID) nonSolid++;
                }
            }
            // Do not eagerly allocate paletteLookup; sections are frozen on publish and build lookup lazily on COW copy+mutate.
            return new ColliderSection(null, null, null, pal, pKind, plen, null, bytesCopy, shortsCopy, cellCount, solid, nonSolid, sourceSectionId);
        }

        int count() { return count; }
        int solidCount() { return solidCount; }
        int nonSolidCount() { return nonSolidCount; }
        boolean isUniform() { return sparseIdx == null && dataBytes == null && dataShorts == null && count == VOL && paletteLen == 2; }
        boolean isFrozen() { return frozen; }
        void freeze() { this.frozen = true; }

        ColliderSection copy() {
            return new ColliderSection(
                sparseIdx != null ? sparseIdx.clone() : null,
                sparseState != null ? sparseState.clone() : null,
                sparseKind != null ? sparseKind.clone() : null,
                palette != null ? palette.clone() : null,
                paletteKind != null ? paletteKind.clone() : null,
                paletteLen,
                paletteLookup != null ? paletteLookup.clone() : null,
                dataBytes != null ? dataBytes.clone() : null,
                dataShorts != null ? dataShorts.clone() : null,
                count,
                solidCount,
                nonSolidCount,
                0L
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
            int p = getPaletteIndex(idx);
            return p == 0 ? 0 : palette[p];
        }

        byte getKind(int idx) {
            if (sparseIdx != null) {
                int s = findSparseSlot(idx);
                return s >= 0 ? sparseKind[s] : KIND_AIR;
            }
            int p = getPaletteIndex(idx);
            return p == 0 ? KIND_AIR : paletteKind[p];
        }

        int getStateIdLocal(int lx, int ly, int lz) {
            return getStateId(cellIndex(lx, ly, lz));
        }

        private void promoteSparseToDense(Int2ObjectOpenHashMap<double[]> shapes, ShapeResolver resolver) {
            if (sparseIdx == null) return;
            short[] sIdx = sparseIdx;
            int[] sState = sparseState;
            byte[] sKind = sparseKind;
            int n = count;
            sparseIdx = null;
            sparseState = null;
            sparseKind = null;
            palette = new int[8];
            paletteKind = new byte[8];
            paletteLen = 1;
            paletteLookup = null;
            dataBytes = new byte[VOL];
            dataShorts = null;
            for (int i = 0; i < n; i++) {
                int cell = sIdx[i];
                int p = internPalette(sState[i], sKind[i], shapes, resolver);
                if (dataBytes != null) dataBytes[cell] = (byte) p;
                else dataShorts[cell] = (short) p;
            }
        }

        private void expandFromUniform() {
            if (sparseIdx != null || dataBytes != null || dataShorts != null) return;
            dataBytes = new byte[VOL];
            if (count == VOL && paletteLen >= 2) Arrays.fill(dataBytes, (byte) 1);
        }

        private void compactPalette() {
            if (sparseIdx != null) return;
            int[] remap = new int[paletteLen];
            Arrays.fill(remap, -1);
            remap[0] = 0;
            int cap = Math.min(paletteLen, Math.max(4, Math.min(VOL + 1, count + 2)));
            int[] np = new int[cap];
            byte[] nk = new byte[cap];
            int nlen = 1;
            for (int i = 0; i < VOL; i++) {
                int oldP = getPaletteIndex(i);
                if (oldP == 0) continue;
                int m = remap[oldP];
                if (m < 0) {
                    if (nlen == np.length) {
                        np = Arrays.copyOf(np, np.length * 2);
                        nk = Arrays.copyOf(nk, nk.length * 2);
                    }
                    m = nlen++;
                    np[m] = palette[oldP];
                    nk[m] = paletteKind[oldP];
                    remap[oldP] = m;
                }
            }
            if (nlen <= 256) {
                byte[] nb = new byte[VOL];
                for (int i = 0; i < VOL; i++) {
                    int oldP = getPaletteIndex(i);
                    if (oldP != 0) nb[i] = (byte) remap[oldP];
                }
                dataBytes = nb;
                dataShorts = null;
            } else {
                short[] ns = new short[VOL];
                for (int i = 0; i < VOL; i++) {
                    int oldP = getPaletteIndex(i);
                    if (oldP != 0) ns[i] = (short) remap[oldP];
                }
                dataShorts = ns;
                dataBytes = null;
            }
            palette = np;
            paletteKind = nk;
            paletteLen = nlen;
            if (nlen > 8) {
                Int2IntOpenHashMap map = new Int2IntOpenHashMap(nlen * 2);
                map.defaultReturnValue(-1);
                for (int p = 1; p < nlen; p++) map.put(np[p], p);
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

        private int internPalette(int stateId, byte preKind, Int2ObjectOpenHashMap<double[]> shapes, ShapeResolver resolver) {
            if (stateId == 0) return 0;
            if (paletteLookup == null && paletteLen > 8) {
                paletteLookup = new Int2IntOpenHashMap(paletteLen * 2);
                paletteLookup.defaultReturnValue(-1);
                for (int p = 1; p < paletteLen; p++) paletteLookup.put(palette[p], p);
            }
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
            byte kind = preKind != -1 ? preKind : classifyAndCacheShape(stateId, shapes, resolver);
            int idx = paletteLen;
            if (idx == palette.length) {
                int nc = Math.min(65_535, Math.max(4, palette.length * 2));
                palette = Arrays.copyOf(palette, nc);
                paletteKind = Arrays.copyOf(paletteKind, nc);
            }
            if (idx == 256 && dataShorts == null) {
                expandFromUniform();
                short[] ns = new short[VOL];
                for (int i = 0; i < VOL; i++) ns[i] = (short) (dataBytes[i] & 0xFF);
                dataShorts = ns;
                dataBytes = null;
            }
            palette[idx] = stateId;
            paletteKind[idx] = kind;
            paletteLen = idx + 1;
            if (paletteLookup == null && paletteLen > 8) {
                paletteLookup = new Int2IntOpenHashMap(paletteLen * 2);
                paletteLookup.defaultReturnValue(-1);
                for (int p = 1; p < paletteLen; p++) paletteLookup.put(palette[p], p);
            } else if (paletteLookup != null) {
                paletteLookup.put(stateId, idx);
            }
            return idx;
        }

        void setCell(int idx, int stateId, Int2ObjectOpenHashMap<double[]> shapes, ShapeResolver resolver) {
            if (frozen) {
                throw new IllegalStateException("ColliderSection is frozen");
            }
            if (sparseIdx != null) {
                setCellSparse(idx, stateId, shapes, resolver);
                return;
            }
            int oldP = getPaletteIndex(idx);
            int oldState = oldP == 0 ? 0 : palette[oldP];
            if (oldState == stateId) return;
            byte oldKind = oldP == 0 ? KIND_AIR : paletteKind[oldP];
            expandFromUniform();
            int newP = internPalette(stateId, (byte) -1, shapes, resolver);
            byte newKind = newP == 0 ? KIND_AIR : paletteKind[newP];
            if (dataBytes != null) dataBytes[idx] = (byte) newP;
            else dataShorts[idx] = (short) newP;
            if (oldState == 0) count++;
            else if (stateId == 0) count--;
            if (oldKind == KIND_FULL_CUBE || oldKind == KIND_CUSTOM_SOLID) solidCount--;
            else if (oldKind == KIND_NON_SOLID) nonSolidCount--;
            if (newKind == KIND_FULL_CUBE || newKind == KIND_CUSTOM_SOLID) solidCount++;
            else if (newKind == KIND_NON_SOLID) nonSolidCount++;
            if (count == VOL && paletteLen == 2 && dataBytes != null) dataBytes = null;
            else if (paletteLen >= COMPACT_MIN_PALETTE && paletteLen > count * 2 + 16) compactPalette();
            boundsValid = false;
        }

        private void setCellSparse(int idx, int stateId, Int2ObjectOpenHashMap<double[]> shapes, ShapeResolver resolver) {
            int pos = findSparseSlot(idx);
            if (pos >= 0) {
                int oldState = sparseState[pos];
                if (oldState == stateId) return;
                byte oldKind = sparseKind[pos];
                if (oldKind == KIND_FULL_CUBE || oldKind == KIND_CUSTOM_SOLID) solidCount--;
                else if (oldKind == KIND_NON_SOLID) nonSolidCount--;
                if (stateId == 0) {
                    int tail = count - pos - 1;
                    if (tail > 0) {
                        System.arraycopy(sparseIdx, pos + 1, sparseIdx, pos, tail);
                        System.arraycopy(sparseState, pos + 1, sparseState, pos, tail);
                        System.arraycopy(sparseKind, pos + 1, sparseKind, pos, tail);
                    }
                    count--;
                    boundsValid = false;
                    return;
                }
                byte newKind = classifyAndCacheShape(stateId, shapes, resolver);
                sparseState[pos] = stateId;
                sparseKind[pos] = newKind;
                if (newKind == KIND_FULL_CUBE || newKind == KIND_CUSTOM_SOLID) solidCount++;
                else if (newKind == KIND_NON_SOLID) nonSolidCount++;
                boundsValid = false;
                return;
            }
            if (stateId == 0) return;
            if (count >= SPARSE_THRESHOLD) {
                promoteSparseToDense(shapes, resolver);
                setCell(idx, stateId, shapes, resolver);
                return;
            }
            byte newKind = classifyAndCacheShape(stateId, shapes, resolver);
            int ins = -pos - 1;
            if (count == sparseIdx.length) {
                int nc = Math.min(SPARSE_THRESHOLD, Math.max(4, sparseIdx.length * 2));
                sparseIdx = Arrays.copyOf(sparseIdx, nc);
                sparseState = Arrays.copyOf(sparseState, nc);
                sparseKind = Arrays.copyOf(sparseKind, nc);
            }
            int tail = count - ins;
            if (tail > 0) {
                System.arraycopy(sparseIdx, ins, sparseIdx, ins + 1, tail);
                System.arraycopy(sparseState, ins, sparseState, ins + 1, tail);
                System.arraycopy(sparseKind, ins, sparseKind, ins + 1, tail);
            }
            sparseIdx[ins] = (short) idx;
            sparseState[ins] = stateId;
            sparseKind[ins] = newKind;
            if (newKind == KIND_FULL_CUBE || newKind == KIND_CUSTOM_SOLID) solidCount++;
            else if (newKind == KIND_NON_SOLID) nonSolidCount++;
            count++;
            boundsValid = false;
        }

        void ensureBounds(int sx, int sy, int sz, Int2ObjectOpenHashMap<double[]> shapes) {
            if (boundsValid) return;
            int baseX = sx << 4;
            int baseY = sy << 4;
            int baseZ = sz << 4;
            hasSolid = false;
            hasNonSolid = nonSolidCount > 0;
            overNegX = overNegY = overNegZ = overPosX = overPosY = overPosZ = 0.0;
            if (count == 0) {
                boundsValid = true;
                return;
            }
            if (isUniform()) {
                byte k = paletteKind[1];
                boundMinX = baseX;
                boundMinY = baseY;
                boundMinZ = baseZ;
                boundMaxX = baseX + 16.0;
                boundMaxY = baseY + 16.0;
                boundMaxZ = baseZ + 16.0;
                if (k == KIND_FULL_CUBE) {
                    hasSolid = true;
                    bMinX = baseX; bMinY = baseY; bMinZ = baseZ;
                    bMaxX = baseX + 15; bMaxY = baseY + 15; bMaxZ = baseZ + 15;
                    minX = baseX; minY = baseY; minZ = baseZ;
                    maxX = baseX + 16.0; maxY = baseY + 16.0; maxZ = baseZ + 16.0;
                    boundsValid = true;
                    return;
                }
                if (k == KIND_CUSTOM_SOLID) {
                    double[] boxes = shapes.get(palette[1]);
                    if (boxes != null && boxes.length > 0) {
                        double lx0 = Double.POSITIVE_INFINITY, ly0 = Double.POSITIVE_INFINITY, lz0 = Double.POSITIVE_INFINITY;
                        double lx1 = Double.NEGATIVE_INFINITY, ly1 = Double.NEGATIVE_INFINITY, lz1 = Double.NEGATIVE_INFINITY;
                        for (int o = 0; o < boxes.length; o += 6) {
                            if (boxes[o] < lx0) lx0 = boxes[o];
                            if (boxes[o + 1] < ly0) ly0 = boxes[o + 1];
                            if (boxes[o + 2] < lz0) lz0 = boxes[o + 2];
                            if (boxes[o + 3] > lx1) lx1 = boxes[o + 3];
                            if (boxes[o + 4] > ly1) ly1 = boxes[o + 4];
                            if (boxes[o + 5] > lz1) lz1 = boxes[o + 5];
                        }
                        hasSolid = true;
                        bMinX = baseX; bMinY = baseY; bMinZ = baseZ;
                        bMaxX = baseX + 15; bMaxY = baseY + 15; bMaxZ = baseZ + 15;
                        minX = baseX + lx0; minY = baseY + ly0; minZ = baseZ + lz0;
                        maxX = baseX + 15.0 + lx1; maxY = baseY + 15.0 + ly1; maxZ = baseZ + 15.0 + lz1;
                        if (-lx0 > overNegX) overNegX = -lx0;
                        if (-ly0 > overNegY) overNegY = -ly0;
                        if (-lz0 > overNegZ) overNegZ = -lz0;
                        if (lx1 - 1.0 > overPosX) overPosX = lx1 - 1.0;
                        if (ly1 - 1.0 > overPosY) overPosY = ly1 - 1.0;
                        if (lz1 - 1.0 > overPosZ) overPosZ = lz1 - 1.0;
                        if (minX < boundMinX) boundMinX = minX;
                        if (minY < boundMinY) boundMinY = minY;
                        if (minZ < boundMinZ) boundMinZ = minZ;
                        if (maxX > boundMaxX) boundMaxX = maxX;
                        if (maxY > boundMaxY) boundMaxY = maxY;
                        if (maxZ > boundMaxZ) boundMaxZ = maxZ;
                    }
                }
                boundsValid = true;
                return;
            }
            int bx0 = Integer.MAX_VALUE, by0 = Integer.MAX_VALUE, bz0 = Integer.MAX_VALUE;
            int bx1 = Integer.MIN_VALUE, by1 = Integer.MIN_VALUE, bz1 = Integer.MIN_VALUE;
            double x0 = Double.POSITIVE_INFINITY, y0 = Double.POSITIVE_INFINITY, z0 = Double.POSITIVE_INFINITY;
            double x1 = Double.NEGATIVE_INFINITY, y1 = Double.NEGATIVE_INFINITY, z1 = Double.NEGATIVE_INFINITY;
            double ax0 = Double.POSITIVE_INFINITY, ay0 = Double.POSITIVE_INFINITY, az0 = Double.POSITIVE_INFINITY;
            double ax1 = Double.NEGATIVE_INFINITY, ay1 = Double.NEGATIVE_INFINITY, az1 = Double.NEGATIVE_INFINITY;
            boolean anySolid = false;
            if (sparseIdx != null) {
                for (int si = 0; si < count; si++) {
                    byte k = sparseKind[si];
                    if (k == KIND_AIR) continue;
                    int idx = sparseIdx[si];
                    int bx = baseX + (idx & 15);
                    int bz = baseZ + ((idx >>> 4) & 15);
                    int by = baseY + (idx >>> 8);
                    if (bx < ax0) ax0 = bx;
                    if (by < ay0) ay0 = by;
                    if (bz < az0) az0 = bz;
                    if (bx + 1.0 > ax1) ax1 = bx + 1.0;
                    if (by + 1.0 > ay1) ay1 = by + 1.0;
                    if (bz + 1.0 > az1) az1 = bz + 1.0;
                    if (k == KIND_NON_SOLID) continue;
                    if (k == KIND_FULL_CUBE) {
                        anySolid = true;
                        if (bx < bx0) bx0 = bx;
                        if (by < by0) by0 = by;
                        if (bz < bz0) bz0 = bz;
                        if (bx > bx1) bx1 = bx;
                        if (by > by1) by1 = by;
                        if (bz > bz1) bz1 = bz;
                        if (bx < x0) x0 = bx;
                        if (by < y0) y0 = by;
                        if (bz < z0) z0 = bz;
                        if (bx + 1.0 > x1) x1 = bx + 1.0;
                        if (by + 1.0 > y1) y1 = by + 1.0;
                        if (bz + 1.0 > z1) z1 = bz + 1.0;
                    } else {
                        double[] boxes = shapes.get(sparseState[si]);
                        if (boxes != null && boxes.length > 0) {
                            anySolid = true;
                            if (bx < bx0) bx0 = bx;
                            if (by < by0) by0 = by;
                            if (bz < bz0) bz0 = bz;
                            if (bx > bx1) bx1 = bx;
                            if (by > by1) by1 = by;
                            if (bz > bz1) bz1 = bz;
                            for (int o = 0; o < boxes.length; o += 6) {
                                double sx0 = bx + boxes[o], sy0 = by + boxes[o + 1], sz0 = bz + boxes[o + 2];
                                double sx1 = bx + boxes[o + 3], sy1 = by + boxes[o + 4], sz1 = bz + boxes[o + 5];
                                if (sx0 < x0) x0 = sx0;
                                if (sy0 < y0) y0 = sy0;
                                if (sz0 < z0) z0 = sz0;
                                if (sx1 > x1) x1 = sx1;
                                if (sy1 > y1) y1 = sy1;
                                if (sz1 > z1) z1 = sz1;
                                if (-boxes[o] > overNegX) overNegX = -boxes[o];
                                if (-boxes[o + 1] > overNegY) overNegY = -boxes[o + 1];
                                if (-boxes[o + 2] > overNegZ) overNegZ = -boxes[o + 2];
                                if (boxes[o + 3] - 1.0 > overPosX) overPosX = boxes[o + 3] - 1.0;
                                if (boxes[o + 4] - 1.0 > overPosY) overPosY = boxes[o + 4] - 1.0;
                                if (boxes[o + 5] - 1.0 > overPosZ) overPosZ = boxes[o + 5] - 1.0;
                            }
                        }
                    }
                }
            } else {
                for (int idx = 0; idx < VOL; idx++) {
                    int p = getPaletteIndex(idx);
                    if (p == 0) continue;
                    byte k = paletteKind[p];
                    if (k == KIND_AIR) continue;
                    int bx = baseX + (idx & 15);
                    int bz = baseZ + ((idx >>> 4) & 15);
                    int by = baseY + (idx >>> 8);
                    if (bx < ax0) ax0 = bx;
                    if (by < ay0) ay0 = by;
                    if (bz < az0) az0 = bz;
                    if (bx + 1.0 > ax1) ax1 = bx + 1.0;
                    if (by + 1.0 > ay1) ay1 = by + 1.0;
                    if (bz + 1.0 > az1) az1 = bz + 1.0;
                    if (k == KIND_NON_SOLID) continue;
                    if (k == KIND_FULL_CUBE) {
                        anySolid = true;
                        if (bx < bx0) bx0 = bx;
                        if (by < by0) by0 = by;
                        if (bz < bz0) bz0 = bz;
                        if (bx > bx1) bx1 = bx;
                        if (by > by1) by1 = by;
                        if (bz > bz1) bz1 = bz;
                        if (bx < x0) x0 = bx;
                        if (by < y0) y0 = by;
                        if (bz < z0) z0 = bz;
                        if (bx + 1.0 > x1) x1 = bx + 1.0;
                        if (by + 1.0 > y1) y1 = by + 1.0;
                        if (bz + 1.0 > z1) z1 = bz + 1.0;
                    } else {
                        double[] boxes = shapes.get(palette[p]);
                        if (boxes != null && boxes.length > 0) {
                            anySolid = true;
                            if (bx < bx0) bx0 = bx;
                            if (by < by0) by0 = by;
                            if (bz < bz0) bz0 = bz;
                            if (bx > bx1) bx1 = bx;
                            if (by > by1) by1 = by;
                            if (bz > bz1) bz1 = bz;
                            for (int o = 0; o < boxes.length; o += 6) {
                                double sx0 = bx + boxes[o], sy0 = by + boxes[o + 1], sz0 = bz + boxes[o + 2];
                                double sx1 = bx + boxes[o + 3], sy1 = by + boxes[o + 4], sz1 = bz + boxes[o + 5];
                                if (sx0 < x0) x0 = sx0;
                                if (sy0 < y0) y0 = sy0;
                                if (sz0 < z0) z0 = sz0;
                                if (sx1 > x1) x1 = sx1;
                                if (sy1 > y1) y1 = sy1;
                                if (sz1 > z1) z1 = sz1;
                                if (-boxes[o] > overNegX) overNegX = -boxes[o];
                                if (-boxes[o + 1] > overNegY) overNegY = -boxes[o + 1];
                                if (-boxes[o + 2] > overNegZ) overNegZ = -boxes[o + 2];
                                if (boxes[o + 3] - 1.0 > overPosX) overPosX = boxes[o + 3] - 1.0;
                                if (boxes[o + 4] - 1.0 > overPosY) overPosY = boxes[o + 4] - 1.0;
                                if (boxes[o + 5] - 1.0 > overPosZ) overPosZ = boxes[o + 5] - 1.0;
                            }
                        }
                    }
                }
            }
            if (anySolid) {
                hasSolid = true;
                bMinX = bx0; bMinY = by0; bMinZ = bz0;
                bMaxX = bx1; bMaxY = by1; bMaxZ = bz1;
                minX = x0; minY = y0; minZ = z0;
                maxX = x1; maxY = y1; maxZ = z1;
                if (x0 < ax0) ax0 = x0;
                if (y0 < ay0) ay0 = y0;
                if (z0 < az0) az0 = z0;
                if (x1 > ax1) ax1 = x1;
                if (y1 > ay1) ay1 = y1;
                if (z1 > az1) az1 = z1;
            }
            boundMinX = ax0; boundMinY = ay0; boundMinZ = az0;
            boundMaxX = ax1; boundMaxY = ay1; boundMaxZ = az1;
            boundsValid = true;
        }
    }

    static final class VolumeGeometry {
        static final VolumeGeometry EMPTY = new VolumeGeometry(
            new Long2ObjectOpenHashMap<>(0), new Int2ObjectOpenHashMap<>(0),
            null, 0L, 0L,
            0, 0, false, false, 0, 0, 0, 0, 0, 0,
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0);

        final Long2ObjectOpenHashMap<ColliderSection> sections;
        final Int2ObjectOpenHashMap<double[]> shapes;
        final WeakReference<ShapeResolver> resolverRef;
        final long registryGen;
        final long sectionBytes;
        final int totalBlockCount;
        final int solidBlockCount;
        final boolean hasSolid;
        final boolean hasNonSolid;
        final int bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ;
        final double minX, minY, minZ, maxX, maxY, maxZ;
        final double boundMinX, boundMinY, boundMinZ, boundMaxX, boundMaxY, boundMaxZ;
        final double overNegX, overNegY, overNegZ, overPosX, overPosY, overPosZ;

        private VolumeGeometry(
            Long2ObjectOpenHashMap<ColliderSection> sections,
            Int2ObjectOpenHashMap<double[]> shapes,
            WeakReference<ShapeResolver> resolverRef,
            long registryGen,
            long sectionBytes,
            int totalBlockCount,
            int solidBlockCount,
            boolean hasSolid,
            boolean hasNonSolid,
            int bMinX, int bMinY, int bMinZ, int bMaxX, int bMaxY, int bMaxZ,
            double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
            double boundMinX, double boundMinY, double boundMinZ,
            double boundMaxX, double boundMaxY, double boundMaxZ,
            double overNegX, double overNegY, double overNegZ,
            double overPosX, double overPosY, double overPosZ
        ) {
            this.sections = sections;
            this.shapes = shapes;
            this.resolverRef = resolverRef;
            this.registryGen = registryGen;
            this.sectionBytes = sectionBytes;
            this.totalBlockCount = totalBlockCount;
            this.solidBlockCount = solidBlockCount;
            this.hasSolid = hasSolid;
            this.hasNonSolid = hasNonSolid;
            this.bMinX = bMinX;
            this.bMinY = bMinY;
            this.bMinZ = bMinZ;
            this.bMaxX = bMaxX;
            this.bMaxY = bMaxY;
            this.bMaxZ = bMaxZ;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            this.boundMinX = boundMinX;
            this.boundMinY = boundMinY;
            this.boundMinZ = boundMinZ;
            this.boundMaxX = boundMaxX;
            this.boundMaxY = boundMaxY;
            this.boundMaxZ = boundMaxZ;
            this.overNegX = overNegX;
            this.overNegY = overNegY;
            this.overNegZ = overNegZ;
            this.overPosX = overPosX;
            this.overPosY = overPosY;
            this.overPosZ = overPosZ;
        }

        boolean matchesResolver(ShapeResolver resolver, long curGen) {
            return registryGen == curGen && resolverRef != null && resolverRef.get() == resolver;
        }

        static VolumeGeometry buildFromArrays(
            int count, short[] xs, short[] ys, short[] zs, int[] stateIds, ShapeResolver resolver
        ) {
            if (count <= 0) return EMPTY;
            return buildIncremental(null, count, xs, ys, zs, stateIds, resolver, false,
                ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS,
                ServerPolicyCodec.BLOCK_COLLIDER_MAX_SECTIONS_PER_VOLUME,
                ServerPolicyCodec.BLOCK_COLLIDER_MAX_VOLUME_SECTION_BYTES,
                SERVER_REGISTRY_GEN.get());
        }

        static VolumeGeometry buildIncremental(
            VolumeGeometry prev, int count, short[] xs, short[] ys, short[] zs, int[] stateIds, ShapeResolver resolver
        ) {
            return buildIncremental(prev, count, xs, ys, zs, stateIds, resolver, true,
                ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS,
                ServerPolicyCodec.BLOCK_COLLIDER_MAX_SECTIONS_PER_VOLUME,
                ServerPolicyCodec.BLOCK_COLLIDER_MAX_VOLUME_SECTION_BYTES,
                SERVER_REGISTRY_GEN.get());
        }

        /**
         * Incrementally builds a new immutable {@link VolumeGeometry} using COW section clones.
         * Returns {@code null} (without mutating {@code prev}) if {@code maxBlocks}, {@code maxSections},
         * or {@code maxBytes} would be exceeded.
         */
        static VolumeGeometry buildIncremental(
            VolumeGeometry prev, int count, short[] xs, short[] ys, short[] zs, int[] stateIds,
            ShapeResolver resolver, boolean deleteOnZero, int maxBlocks, int maxSections, long maxBytes, long curGen
        ) {
            boolean canReusePrev = prev != null && !prev.sections.isEmpty() && prev.matchesResolver(resolver, curGen);
            Long2ObjectOpenHashMap<ColliderSection> nextSecs;
            Int2ObjectOpenHashMap<double[]> nextShapes;
            long runningBytes = 0L;
            int runningBlocks = 0;
            if (canReusePrev) {
                nextSecs = prev.sections.clone();
                nextShapes = prev.shapes.clone();
                runningBytes = prev.sectionBytes;
                runningBlocks = prev.totalBlockCount;
            } else if (prev != null && !prev.sections.isEmpty()) {
                // Resolver or registry changed: rebuild sections cleanly without reusing stale shapes.
                nextSecs = new Long2ObjectOpenHashMap<>(Math.max(4, prev.sections.size()));
                nextShapes = new Int2ObjectOpenHashMap<>();
                ObjectIterator<Long2ObjectMap.Entry<ColliderSection>> pit = prev.sections.long2ObjectEntrySet().fastIterator();
                while (pit.hasNext()) {
                    Long2ObjectMap.Entry<ColliderSection> pe = pit.next();
                    ColliderSection oldS = pe.getValue();
                    if (oldS == null || oldS.count() == 0) continue;
                    if (nextSecs.size() >= maxSections) return null;
                    ColliderSection fresh = new ColliderSection();
                    if (oldS.isSparse()) {
                        for (int si = 0; si < oldS.sparseCount(); si++) {
                            fresh.setCell(oldS.sparseIndexAt(si), oldS.sparseStateAt(si), nextShapes, resolver);
                        }
                    } else {
                        for (int idx = 0; idx < ColliderSection.VOL; idx++) {
                            int sid = oldS.getStateId(idx);
                            if (sid != 0) fresh.setCell(idx, sid, nextShapes, resolver);
                        }
                    }
                    runningBlocks += fresh.count();
                    runningBytes += fresh.sectionBytes();
                    if (runningBlocks > maxBlocks || runningBytes > maxBytes) return null;
                    nextSecs.put(pe.getLongKey(), fresh);
                }
            } else {
                nextSecs = new Long2ObjectOpenHashMap<>();
                nextShapes = new Int2ObjectOpenHashMap<>();
            }
            long lastSk = Long.MIN_VALUE;
            ColliderSection curSec = null;
            long curPrevBytes = 0L;
            for (int i = 0; i < count; i++) {
                int sid = stateIds[i];
                if (sid == 0 && !deleteOnZero) continue;
                int x = xs[i];
                int y = ys[i];
                int z = zs[i];
                long sk = packSectionKey(x >> 4, y >> 4, z >> 4);
                if (sk != lastSk) {
                    if (curSec != null) {
                        if (curSec.count() == 0) {
                            nextSecs.remove(lastSk);
                            runningBytes = Math.max(0L, runningBytes - curPrevBytes);
                        } else {
                            runningBytes += curSec.sectionBytes() - curPrevBytes;
                        }
                        if (runningBytes > maxBytes) return null;
                    }
                    lastSk = sk;
                    curSec = nextSecs.get(sk);
                    if (curSec == null) {
                        if (sid == 0) { curPrevBytes = 0L; continue; }
                        if (nextSecs.size() >= maxSections) return null;
                        curSec = new ColliderSection();
                        nextSecs.put(sk, curSec);
                        curPrevBytes = 0L;
                    } else {
                        curPrevBytes = curSec.sectionBytes();
                    }
                } else if (curSec == null) {
                    if (sid == 0) continue;
                    if (nextSecs.size() >= maxSections) return null;
                    curSec = new ColliderSection();
                    nextSecs.put(sk, curSec);
                    curPrevBytes = 0L;
                }
                int idx = ColliderSection.cellIndex(x & 15, y & 15, z & 15);
                if (curSec.isFrozen()) {
                    if (curSec.getStateId(idx) == sid) continue;
                    curSec = curSec.copy();
                    nextSecs.put(sk, curSec);
                }
                int prevSecCount = curSec.count();
                curSec.setCell(idx, sid, nextShapes, resolver);
                runningBlocks += curSec.count() - prevSecCount;
                if (runningBlocks > maxBlocks) return null;
                if (curSec.count() == 0) {
                    nextSecs.remove(sk);
                    runningBytes = Math.max(0L, runningBytes - curPrevBytes);
                    curSec = null;
                    curPrevBytes = 0L;
                }
            }
            if (curSec != null) {
                runningBytes += curSec.sectionBytes() - curPrevBytes;
                if (runningBytes > maxBytes) return null;
            }
            return buildFromSections(nextSecs, nextShapes, resolver, curGen);
        }

        private static Int2ObjectOpenHashMap<double[]> pruneShapesIfNeeded(
            Long2ObjectOpenHashMap<ColliderSection> sections, Int2ObjectOpenHashMap<double[]> shapes
        ) {
            if (shapes.size() <= 64) return shapes;
            Int2ObjectOpenHashMap<double[]> pruned = new Int2ObjectOpenHashMap<>(Math.min(shapes.size(), 64));
            ObjectIterator<ColliderSection> it = sections.values().iterator();
            while (it.hasNext()) {
                ColliderSection sec = it.next();
                if (sec == null || sec.count() == 0) continue;
                if (sec.isSparse()) {
                    for (int i = 0; i < sec.sparseCount(); i++) {
                        int sid = sec.sparseStateAt(i);
                        if (sid > 0 && !pruned.containsKey(sid)) {
                            double[] b = shapes.get(sid);
                            if (b != null) pruned.put(sid, b);
                        }
                    }
                } else {
                    for (int p = 1; p < sec.paletteLen; p++) {
                        int sid = sec.palette[p];
                        if (sid > 0 && !pruned.containsKey(sid)) {
                            double[] b = shapes.get(sid);
                            if (b != null) pruned.put(sid, b);
                        }
                    }
                }
            }
            return pruned;
        }

        static VolumeGeometry buildFromSections(
            Long2ObjectOpenHashMap<ColliderSection> sections, Int2ObjectOpenHashMap<double[]> shapes
        ) {
            return buildFromSections(sections, shapes, null, SERVER_REGISTRY_GEN.get());
        }

        static VolumeGeometry buildFromSections(
            Long2ObjectOpenHashMap<ColliderSection> sections,
            Int2ObjectOpenHashMap<double[]> shapes,
            ShapeResolver resolver,
            long registryGen
        ) {
            if (sections == null || sections.isEmpty()) return EMPTY;
            Int2ObjectOpenHashMap<double[]> activeShapes = pruneShapesIfNeeded(sections, shapes);
            int total = 0;
            int solid = 0;
            long secBytes = 0L;
            boolean anySolid = false;
            boolean anyNonSolid = false;
            int bx0 = Integer.MAX_VALUE, by0 = Integer.MAX_VALUE, bz0 = Integer.MAX_VALUE;
            int bx1 = Integer.MIN_VALUE, by1 = Integer.MIN_VALUE, bz1 = Integer.MIN_VALUE;
            double x0 = Double.POSITIVE_INFINITY, y0 = Double.POSITIVE_INFINITY, z0 = Double.POSITIVE_INFINITY;
            double x1 = Double.NEGATIVE_INFINITY, y1 = Double.NEGATIVE_INFINITY, z1 = Double.NEGATIVE_INFINITY;
            double ax0 = Double.POSITIVE_INFINITY, ay0 = Double.POSITIVE_INFINITY, az0 = Double.POSITIVE_INFINITY;
            double ax1 = Double.NEGATIVE_INFINITY, ay1 = Double.NEGATIVE_INFINITY, az1 = Double.NEGATIVE_INFINITY;
            double onx = 0.0, ony = 0.0, onz = 0.0, opx = 0.0, opy = 0.0, opz = 0.0;

            ObjectIterator<Long2ObjectMap.Entry<ColliderSection>> it = sections.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                Long2ObjectMap.Entry<ColliderSection> e = it.next();
                ColliderSection sec = e.getValue();
                if (sec == null || sec.count() == 0) {
                    it.remove();
                    continue;
                }
                long sk = e.getLongKey();
                sec.ensureBounds(unpackSectionX(sk), unpackSectionY(sk), unpackSectionZ(sk), activeShapes);
                sec.freeze();
                secBytes += sec.sectionBytes();
                total += sec.count();
                solid += sec.solidCount();
                if (sec.hasNonSolid) anyNonSolid = true;
                if (sec.boundMinX < ax0) ax0 = sec.boundMinX;
                if (sec.boundMinY < ay0) ay0 = sec.boundMinY;
                if (sec.boundMinZ < az0) az0 = sec.boundMinZ;
                if (sec.boundMaxX > ax1) ax1 = sec.boundMaxX;
                if (sec.boundMaxY > ay1) ay1 = sec.boundMaxY;
                if (sec.boundMaxZ > az1) az1 = sec.boundMaxZ;
                if (sec.hasSolid) {
                    anySolid = true;
                    if (sec.bMinX < bx0) bx0 = sec.bMinX;
                    if (sec.bMinY < by0) by0 = sec.bMinY;
                    if (sec.bMinZ < bz0) bz0 = sec.bMinZ;
                    if (sec.bMaxX > bx1) bx1 = sec.bMaxX;
                    if (sec.bMaxY > by1) by1 = sec.bMaxY;
                    if (sec.bMaxZ > bz1) bz1 = sec.bMaxZ;
                    if (sec.minX < x0) x0 = sec.minX;
                    if (sec.minY < y0) y0 = sec.minY;
                    if (sec.minZ < z0) z0 = sec.minZ;
                    if (sec.maxX > x1) x1 = sec.maxX;
                    if (sec.maxY > y1) y1 = sec.maxY;
                    if (sec.maxZ > z1) z1 = sec.maxZ;
                    if (sec.overNegX > onx) onx = sec.overNegX;
                    if (sec.overNegY > ony) ony = sec.overNegY;
                    if (sec.overNegZ > onz) onz = sec.overNegZ;
                    if (sec.overPosX > opx) opx = sec.overPosX;
                    if (sec.overPosY > opy) opy = sec.overPosY;
                    if (sec.overPosZ > opz) opz = sec.overPosZ;
                }
            }
            if (total == 0 || (!anySolid && !anyNonSolid)) return EMPTY;
            if (!anySolid) {
                bx0 = 0; by0 = 0; bz0 = 0; bx1 = 0; by1 = 0; bz1 = 0;
                x0 = 0.0; y0 = 0.0; z0 = 0.0; x1 = 0.0; y1 = 0.0; z1 = 0.0;
            }
            WeakReference<ShapeResolver> ref = resolver != null ? new WeakReference<>(resolver) : null;
            return new VolumeGeometry(
                sections, activeShapes, ref, registryGen, secBytes, total, solid, anySolid, anyNonSolid,
                bx0, by0, bz0, bx1, by1, bz1, x0, y0, z0, x1, y1, z1,
                ax0, ay0, az0, ax1, ay1, az1, onx, ony, onz, opx, opy, opz);
        }

        /** Returns the retained non-air {@code stateId} at local cell {@code (bx, by, bz)}, or {@code 0}. */
        int stateAt(int bx, int by, int bz) {
            if (bx < Short.MIN_VALUE || bx > Short.MAX_VALUE
                || by < Short.MIN_VALUE || by > Short.MAX_VALUE
                || bz < Short.MIN_VALUE || bz > Short.MAX_VALUE) {
                return 0;
            }
            ColliderSection sec = sections.get(packSectionKey(bx >> 4, by >> 4, bz >> 4));
            return sec != null ? sec.getStateIdLocal(bx & 15, by & 15, bz & 15) : 0;
        }

        private static int clampFloor(double v, int lo, int hi) {
            if (v <= lo) return lo;
            if (v >= hi + 1.0) return hi;
            return (int) Math.floor(v);
        }

        private static boolean secOverlapsBox(ColliderSection sec, double[] b) {
            return sec.hasSolid
                && b[3] > sec.minX + EPS && b[0] < sec.maxX - EPS
                && b[4] > sec.minY + EPS && b[1] < sec.maxY - EPS
                && b[5] > sec.minZ + EPS && b[2] < sec.maxZ - EPS;
        }

        private static boolean secOverlapsBounds(
            ColliderSection sec, double qx0, double qy0, double qz0, double qx1, double qy1, double qz1
        ) {
            return sec.hasSolid
                && qx1 > sec.minX + EPS && qx0 < sec.maxX - EPS
                && qy1 > sec.minY + EPS && qy0 < sec.maxY - EPS
                && qz1 > sec.minZ + EPS && qz0 < sec.maxZ - EPS;
        }

        int findSupportingState(double[] b, int upAxis, int upSign, double[] outTop) {
            if (!hasSolid) return 0;
            if (b[3] <= minX + EPS || b[0] >= maxX - EPS
                || b[4] <= minY + EPS || b[1] >= maxY - EPS
                || b[5] <= minZ + EPS || b[2] >= maxZ - EPS) {
                return 0;
            }
            int x0 = clampFloor(b[0] - overPosX - EPS, bMinX, bMaxX);
            int y0 = clampFloor(b[1] - overPosY - EPS, bMinY, bMaxY);
            int z0 = clampFloor(b[2] - overPosZ - EPS, bMinZ, bMaxZ);
            int x1 = clampFloor(b[3] + overNegX + EPS, bMinX, bMaxX);
            int y1 = clampFloor(b[4] + overNegY + EPS, bMinY, bMaxY);
            int z1 = clampFloor(b[5] + overNegZ + EPS, bMinZ, bMaxZ);
            if (x0 > x1 || y0 > y1 || z0 > z1) return 0;
            int sx0 = x0 >> 4, sx1 = x1 >> 4;
            int sy0 = y0 >> 4, sy1 = y1 >> 4;
            int sz0 = z0 >> 4, sz1 = z1 >> 4;
            long secSpan = safeMul3((long) sx1 - sx0 + 1L, (long) sy1 - sy0 + 1L, (long) sz1 - sz0 + 1L);
            long[] bestOut = { 0L, Double.doubleToRawLongBits(Double.NEGATIVE_INFINITY) };
            if (secSpan <= sections.size()) {
                for (int sy = sy0; sy <= sy1; sy++) {
                    for (int sz = sz0; sz <= sz1; sz++) {
                        for (int sx = sx0; sx <= sx1; sx++) {
                            ColliderSection sec = sections.get(packSectionKey(sx, sy, sz));
                            if (sec != null) scanSupportingSection(sec, sx, sy, sz, x0, y0, z0, x1, y1, z1, b, upAxis, upSign, bestOut);
                        }
                    }
                }
            } else {
                ObjectIterator<Long2ObjectMap.Entry<ColliderSection>> it = sections.long2ObjectEntrySet().fastIterator();
                while (it.hasNext()) {
                    Long2ObjectMap.Entry<ColliderSection> e = it.next();
                    long sk = e.getLongKey();
                    int sx = unpackSectionX(sk), sy = unpackSectionY(sk), sz = unpackSectionZ(sk);
                    if (sx < sx0 || sx > sx1 || sy < sy0 || sy > sy1 || sz < sz0 || sz > sz1) continue;
                    scanSupportingSection(e.getValue(), sx, sy, sz, x0, y0, z0, x1, y1, z1, b, upAxis, upSign, bestOut);
                }
            }
            int bestSid = (int) bestOut[0];
            if (bestSid != 0) outTop[0] = Double.longBitsToDouble(bestOut[1]);
            return bestSid;
        }

        private void scanSupportingSection(
            ColliderSection sec, int sx, int sy, int sz,
            int x0, int y0, int z0, int x1, int y1, int z1,
            double[] b, int upAxis, int upSign, long[] bestOut
        ) {
            if (!secOverlapsBox(sec, b)) return;
            double bestTop = Double.longBitsToDouble(bestOut[1]);
            int bestSid = (int) bestOut[0];
            int bsx = sx << 4, bsy = sy << 4, bsz = sz << 4;
            if (sec.isSparse()) {
                for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                    byte k = sec.sparseKindAt(si);
                    if (k != ColliderSection.KIND_FULL_CUBE && k != ColliderSection.KIND_CUSTOM_SOLID) continue;
                    int idx = sec.sparseIndexAt(si);
                    int x = bsx + (idx & 15), z = bsz + ((idx >>> 4) & 15), y = bsy + (idx >>> 8);
                    if (x < x0 || x > x1 || y < y0 || y > y1 || z < z0 || z > z1) continue;
                    int sid = sec.sparseStateAt(si);
                    double top = k == ColliderSection.KIND_FULL_CUBE
                        ? highestFullCubeTop(b, x, y, z, upAxis, upSign)
                        : highestIntersectingTop(b, x, y, z, shapes.get(sid), upAxis, upSign);
                    if (top > bestTop) { bestTop = top; bestSid = sid; }
                }
            } else {
                int lx0 = Math.max(x0, bsx) & 15, lx1 = Math.min(x1, bsx + 15) & 15;
                int ly0 = Math.max(y0, bsy) & 15, ly1 = Math.min(y1, bsy + 15) & 15;
                int lz0 = Math.max(z0, bsz) & 15, lz1 = Math.min(z1, bsz + 15) & 15;
                for (int ly = ly0; ly <= ly1; ly++) {
                    int y = bsy + ly, yOff = ly << 8;
                    for (int lz = lz0; lz <= lz1; lz++) {
                        int z = bsz + lz, zOff = yOff | (lz << 4);
                        for (int lx = lx0; lx <= lx1; lx++) {
                            int idx = zOff | lx;
                            byte k = sec.getKind(idx);
                            if (k != ColliderSection.KIND_FULL_CUBE && k != ColliderSection.KIND_CUSTOM_SOLID) continue;
                            int x = bsx + lx;
                            int sid = sec.getStateId(idx);
                            double top = k == ColliderSection.KIND_FULL_CUBE
                                ? highestFullCubeTop(b, x, y, z, upAxis, upSign)
                                : highestIntersectingTop(b, x, y, z, shapes.get(sid), upAxis, upSign);
                            if (top > bestTop) { bestTop = top; bestSid = sid; }
                        }
                    }
                }
            }
            bestOut[0] = bestSid;
            bestOut[1] = Double.doubleToRawLongBits(bestTop);
        }

        private static double highestFullCubeTop(double[] b, int bx, int by, int bz, int upAxis, int upSign) {
            if (b[3] > bx + EPS && b[0] < bx + 1.0 - EPS
                && b[4] > by + EPS && b[1] < by + 1.0 - EPS
                && b[5] > bz + EPS && b[2] < bz + 1.0 - EPS) {
                int ou = upAxis == 0 ? bx : (upAxis == 1 ? by : bz);
                return (upSign > 0 ? (ou + 1.0) : ou) * upSign;
            }
            return Double.NEGATIVE_INFINITY;
        }

        private static double highestIntersectingTop(
            double[] b, int bx, int by, int bz, double[] boxes, int upAxis, int upSign
        ) {
            if (boxes == null) return Double.NEGATIVE_INFINITY;
            int ou = upAxis == 0 ? bx : (upAxis == 1 ? by : bz);
            double best = Double.NEGATIVE_INFINITY;
            for (int o = 0; o < boxes.length; o += 6) {
                if (b[3] > bx + boxes[o] + EPS && b[0] < bx + boxes[o + 3] - EPS
                    && b[4] > by + boxes[o + 1] + EPS && b[1] < by + boxes[o + 4] - EPS
                    && b[5] > bz + boxes[o + 2] + EPS && b[2] < bz + boxes[o + 5] - EPS) {
                    double rawTop = upSign > 0 ? (ou + boxes[o + 3 + upAxis]) : (ou + boxes[o + upAxis]);
                    double signed = rawTop * upSign;
                    if (signed > best) best = signed;
                }
            }
            return best;
        }

        boolean intersectsLocalBox(double[] b) {
            if (!hasSolid) return false;
            if (b[3] <= minX + EPS || b[0] >= maxX - EPS
                || b[4] <= minY + EPS || b[1] >= maxY - EPS
                || b[5] <= minZ + EPS || b[2] >= maxZ - EPS) {
                return false;
            }
            int x0 = clampFloor(b[0] - overPosX - EPS, bMinX, bMaxX);
            int y0 = clampFloor(b[1] - overPosY - EPS, bMinY, bMaxY);
            int z0 = clampFloor(b[2] - overPosZ - EPS, bMinZ, bMaxZ);
            int x1 = clampFloor(b[3] + overNegX + EPS, bMinX, bMaxX);
            int y1 = clampFloor(b[4] + overNegY + EPS, bMinY, bMaxY);
            int z1 = clampFloor(b[5] + overNegZ + EPS, bMinZ, bMaxZ);
            if (x0 > x1 || y0 > y1 || z0 > z1) return false;
            int sx0 = x0 >> 4, sx1 = x1 >> 4;
            int sy0 = y0 >> 4, sy1 = y1 >> 4;
            int sz0 = z0 >> 4, sz1 = z1 >> 4;
            long secSpan = safeMul3((long) sx1 - sx0 + 1L, (long) sy1 - sy0 + 1L, (long) sz1 - sz0 + 1L);
            if (secSpan <= sections.size()) {
                for (int sy = sy0; sy <= sy1; sy++) {
                    for (int sz = sz0; sz <= sz1; sz++) {
                        for (int sx = sx0; sx <= sx1; sx++) {
                            ColliderSection sec = sections.get(packSectionKey(sx, sy, sz));
                            if (sec != null && scanIntersectsSection(sec, sx, sy, sz, x0, y0, z0, x1, y1, z1, b)) {
                                return true;
                            }
                        }
                    }
                }
            } else {
                ObjectIterator<Long2ObjectMap.Entry<ColliderSection>> it = sections.long2ObjectEntrySet().fastIterator();
                while (it.hasNext()) {
                    Long2ObjectMap.Entry<ColliderSection> e = it.next();
                    long sk = e.getLongKey();
                    int sx = unpackSectionX(sk), sy = unpackSectionY(sk), sz = unpackSectionZ(sk);
                    if (sx < sx0 || sx > sx1 || sy < sy0 || sy > sy1 || sz < sz0 || sz > sz1) continue;
                    if (scanIntersectsSection(e.getValue(), sx, sy, sz, x0, y0, z0, x1, y1, z1, b)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean scanIntersectsSection(
            ColliderSection sec, int sx, int sy, int sz,
            int x0, int y0, int z0, int x1, int y1, int z1, double[] b
        ) {
            if (!secOverlapsBox(sec, b)) return false;
            int bsx = sx << 4, bsy = sy << 4, bsz = sz << 4;
            if (sec.isSparse()) {
                for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                    byte k = sec.sparseKindAt(si);
                    if (k != ColliderSection.KIND_FULL_CUBE && k != ColliderSection.KIND_CUSTOM_SOLID) continue;
                    int idx = sec.sparseIndexAt(si);
                    int x = bsx + (idx & 15), z = bsz + ((idx >>> 4) & 15), y = bsy + (idx >>> 8);
                    if (x < x0 || x > x1 || y < y0 || y > y1 || z < z0 || z > z1) continue;
                    if (k == ColliderSection.KIND_FULL_CUBE) {
                        if (b[3] > x + EPS && b[0] < x + 1.0 - EPS
                            && b[4] > y + EPS && b[1] < y + 1.0 - EPS
                            && b[5] > z + EPS && b[2] < z + 1.0 - EPS) return true;
                    } else if (boxesIntersect(b, x, y, z, shapes.get(sec.sparseStateAt(si)))) {
                        return true;
                    }
                }
                return false;
            }
            int lx0 = Math.max(x0, bsx) & 15, lx1 = Math.min(x1, bsx + 15) & 15;
            int ly0 = Math.max(y0, bsy) & 15, ly1 = Math.min(y1, bsy + 15) & 15;
            int lz0 = Math.max(z0, bsz) & 15, lz1 = Math.min(z1, bsz + 15) & 15;
            for (int ly = ly0; ly <= ly1; ly++) {
                int y = bsy + ly, yOff = ly << 8;
                for (int lz = lz0; lz <= lz1; lz++) {
                    int z = bsz + lz, zOff = yOff | (lz << 4);
                    for (int lx = lx0; lx <= lx1; lx++) {
                        int idx = zOff | lx;
                        byte k = sec.getKind(idx);
                        if (k == ColliderSection.KIND_FULL_CUBE) {
                            int x = bsx + lx;
                            if (b[3] > x + EPS && b[0] < x + 1.0 - EPS
                                && b[4] > y + EPS && b[1] < y + 1.0 - EPS
                                && b[5] > z + EPS && b[2] < z + 1.0 - EPS) return true;
                        } else if (k == ColliderSection.KIND_CUSTOM_SOLID) {
                            if (boxesIntersect(b, bsx + lx, y, z, shapes.get(sec.getStateId(idx)))) return true;
                        }
                    }
                }
            }
            return false;
        }

        private static boolean boxesIntersect(double[] b, int bx, int by, int bz, double[] boxes) {
            if (boxes == null) return false;
            for (int o = 0; o < boxes.length; o += 6) {
                if (b[3] > bx + boxes[o] + EPS && b[0] < bx + boxes[o + 3] - EPS
                    && b[4] > by + boxes[o + 1] + EPS && b[1] < by + boxes[o + 4] - EPS
                    && b[5] > bz + boxes[o + 2] + EPS && b[2] < bz + boxes[o + 5] - EPS) {
                    return true;
                }
            }
            return false;
        }

        double collideAxis(int axis, double[] b, double delta) {
            if (!hasSolid || Math.abs(delta) < EPS) return Math.abs(delta) < EPS ? 0.0 : delta;
            double qx0 = b[0] + (axis == 0 && delta < 0.0 ? delta : 0.0);
            double qy0 = b[1] + (axis == 1 && delta < 0.0 ? delta : 0.0);
            double qz0 = b[2] + (axis == 2 && delta < 0.0 ? delta : 0.0);
            double qx1 = b[3] + (axis == 0 && delta > 0.0 ? delta : 0.0);
            double qy1 = b[4] + (axis == 1 && delta > 0.0 ? delta : 0.0);
            double qz1 = b[5] + (axis == 2 && delta > 0.0 ? delta : 0.0);
            if (qx1 <= minX + EPS || qx0 >= maxX - EPS
                || qy1 <= minY + EPS || qy0 >= maxY - EPS
                || qz1 <= minZ + EPS || qz0 >= maxZ - EPS) {
                return delta;
            }
            int x0 = clampFloor(qx0 - overPosX - EPS, bMinX, bMaxX);
            int y0 = clampFloor(qy0 - overPosY - EPS, bMinY, bMaxY);
            int z0 = clampFloor(qz0 - overPosZ - EPS, bMinZ, bMaxZ);
            int x1 = clampFloor(qx1 + overNegX + EPS, bMinX, bMaxX);
            int y1 = clampFloor(qy1 + overNegY + EPS, bMinY, bMaxY);
            int z1 = clampFloor(qz1 + overNegZ + EPS, bMinZ, bMaxZ);
            if (x0 > x1 || y0 > y1 || z0 > z1) return delta;
            int u = (axis + 1) % 3;
            int v = (axis + 2) % 3;
            int sx0 = x0 >> 4, sx1 = x1 >> 4;
            int sy0 = y0 >> 4, sy1 = y1 >> 4;
            int sz0 = z0 >> 4, sz1 = z1 >> 4;
            long secSpan = safeMul3((long) sx1 - sx0 + 1L, (long) sy1 - sy0 + 1L, (long) sz1 - sz0 + 1L);
            if (secSpan <= sections.size()) {
                for (int sy = sy0; sy <= sy1; sy++) {
                    for (int sz = sz0; sz <= sz1; sz++) {
                        for (int sx = sx0; sx <= sx1; sx++) {
                            ColliderSection sec = sections.get(packSectionKey(sx, sy, sz));
                            if (sec != null) {
                                delta = scanCollideAxisSection(sec, sx, sy, sz, x0, y0, z0, x1, y1, z1, qx0, qy0, qz0, qx1, qy1, qz1, axis, u, v, b, delta);
                                if (Math.abs(delta) < EPS) return 0.0;
                            }
                        }
                    }
                }
            } else {
                ObjectIterator<Long2ObjectMap.Entry<ColliderSection>> it = sections.long2ObjectEntrySet().fastIterator();
                while (it.hasNext()) {
                    Long2ObjectMap.Entry<ColliderSection> e = it.next();
                    long sk = e.getLongKey();
                    int sx = unpackSectionX(sk), sy = unpackSectionY(sk), sz = unpackSectionZ(sk);
                    if (sx < sx0 || sx > sx1 || sy < sy0 || sy > sy1 || sz < sz0 || sz > sz1) continue;
                    delta = scanCollideAxisSection(e.getValue(), sx, sy, sz, x0, y0, z0, x1, y1, z1, qx0, qy0, qz0, qx1, qy1, qz1, axis, u, v, b, delta);
                    if (Math.abs(delta) < EPS) return 0.0;
                }
            }
            return delta;
        }

        private double scanCollideAxisSection(
            ColliderSection sec, int sx, int sy, int sz,
            int x0, int y0, int z0, int x1, int y1, int z1,
            double qx0, double qy0, double qz0, double qx1, double qy1, double qz1,
            int axis, int u, int v, double[] b, double delta
        ) {
            if (!secOverlapsBounds(sec, qx0, qy0, qz0, qx1, qy1, qz1)) return delta;
            int bsx = sx << 4, bsy = sy << 4, bsz = sz << 4;
            if (sec.isSparse()) {
                for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                    byte k = sec.sparseKindAt(si);
                    if (k != ColliderSection.KIND_FULL_CUBE && k != ColliderSection.KIND_CUSTOM_SOLID) continue;
                    int idx = sec.sparseIndexAt(si);
                    int x = bsx + (idx & 15), z = bsz + ((idx >>> 4) & 15), y = bsy + (idx >>> 8);
                    if (x < x0 || x > x1 || y < y0 || y > y1 || z < z0 || z > z1) continue;
                    if (k == ColliderSection.KIND_FULL_CUBE) {
                        delta = collideFullCubeAxis(axis, u, v, b, x, y, z, delta);
                    } else {
                        delta = collideBoxesAxis(axis, u, v, b, x, y, z, shapes.get(sec.sparseStateAt(si)), delta);
                    }
                    if (Math.abs(delta) < EPS) return 0.0;
                }
                return delta;
            }
            int lx0 = Math.max(x0, bsx) & 15, lx1 = Math.min(x1, bsx + 15) & 15;
            int ly0 = Math.max(y0, bsy) & 15, ly1 = Math.min(y1, bsy + 15) & 15;
            int lz0 = Math.max(z0, bsz) & 15, lz1 = Math.min(z1, bsz + 15) & 15;
            for (int ly = ly0; ly <= ly1; ly++) {
                int y = bsy + ly, yOff = ly << 8;
                for (int lz = lz0; lz <= lz1; lz++) {
                    int z = bsz + lz, zOff = yOff | (lz << 4);
                    for (int lx = lx0; lx <= lx1; lx++) {
                        int idx = zOff | lx;
                        byte k = sec.getKind(idx);
                        if (k == ColliderSection.KIND_FULL_CUBE) {
                            delta = collideFullCubeAxis(axis, u, v, b, bsx + lx, y, z, delta);
                            if (Math.abs(delta) < EPS) return 0.0;
                        } else if (k == ColliderSection.KIND_CUSTOM_SOLID) {
                            delta = collideBoxesAxis(axis, u, v, b, bsx + lx, y, z, shapes.get(sec.getStateId(idx)), delta);
                            if (Math.abs(delta) < EPS) return 0.0;
                        }
                    }
                }
            }
            return delta;
        }

        private static double collideFullCubeAxis(
            int axis, int u, int v, double[] b, int bx, int by, int bz, double delta
        ) {
            int oa = axis == 0 ? bx : (axis == 1 ? by : bz);
            int ou = u == 0 ? bx : (u == 1 ? by : bz);
            int ov = v == 0 ? bx : (v == 1 ? by : bz);
            if (b[3 + u] <= ou + EPS || b[u] >= ou + 1.0 - EPS) return delta;
            if (b[3 + v] <= ov + EPS || b[v] >= ov + 1.0 - EPS) return delta;
            if (delta > 0.0 && b[3 + axis] <= oa + EPS) {
                double d = oa - b[3 + axis];
                if (d < 0.0) d = 0.0;
                if (d < delta) delta = d;
            } else if (delta < 0.0 && b[axis] >= oa + 1.0 - EPS) {
                double d = (oa + 1.0) - b[axis];
                if (d > 0.0) d = 0.0;
                if (d > delta) delta = d;
            }
            return delta;
        }

        private static double collideBoxesAxis(
            int axis, int u, int v, double[] b, int bx, int by, int bz, double[] boxes, double delta
        ) {
            if (boxes == null) return delta;
            int oa = axis == 0 ? bx : (axis == 1 ? by : bz);
            int ou = u == 0 ? bx : (u == 1 ? by : bz);
            int ov = v == 0 ? bx : (v == 1 ? by : bz);
            for (int o = 0; o < boxes.length; o += 6) {
                if (b[3 + u] <= ou + boxes[o + u] + EPS || b[u] >= ou + boxes[o + 3 + u] - EPS) continue;
                if (b[3 + v] <= ov + boxes[o + v] + EPS || b[v] >= ov + boxes[o + 3 + v] - EPS) continue;
                double sMin = oa + boxes[o + axis];
                double sMax = oa + boxes[o + 3 + axis];
                if (delta > 0.0 && b[3 + axis] <= sMin + EPS) {
                    double d = sMin - b[3 + axis];
                    if (d < 0.0) d = 0.0;
                    if (d < delta) delta = d;
                } else if (delta < 0.0 && b[axis] >= sMax - EPS) {
                    double d = sMax - b[axis];
                    if (d > 0.0) d = 0.0;
                    if (d > delta) delta = d;
                }
            }
            return delta;
        }

        int collectStepHeights(double[] base, int upAxis, int upSign, int hA, int hB, double dA, double dB, double maxStep, double[] out) {
            if (!hasSolid || maxStep <= 0.0) return 0;
            double[] q = Arrays.copyOf(base, 6);
            if (dA < 0.0) q[hA] += dA; else q[3 + hA] += dA;
            if (dB < 0.0) q[hB] += dB; else q[3 + hB] += dB;
            if (upSign > 0) q[3 + upAxis] += maxStep; else q[upAxis] -= maxStep;
            int x0 = clampFloor(q[0] - overPosX - EPS, bMinX, bMaxX);
            int y0 = clampFloor(q[1] - overPosY - EPS, bMinY, bMaxY);
            int z0 = clampFloor(q[2] - overPosZ - EPS, bMinZ, bMaxZ);
            int x1 = clampFloor(q[3] + overNegX + EPS, bMinX, bMaxX);
            int y1 = clampFloor(q[4] + overNegY + EPS, bMinY, bMaxY);
            int z1 = clampFloor(q[5] + overNegZ + EPS, bMinZ, bMaxZ);
            double foot = upSign > 0 ? base[upAxis] : base[3 + upAxis];
            if (x0 > x1 || y0 > y1 || z0 > z1) return 0;
            int sx0 = x0 >> 4, sx1 = x1 >> 4;
            int sy0 = y0 >> 4, sy1 = y1 >> 4;
            int sz0 = z0 >> 4, sz1 = z1 >> 4;
            long secSpan = safeMul3((long) sx1 - sx0 + 1L, (long) sy1 - sy0 + 1L, (long) sz1 - sz0 + 1L);
            int n = 0;
            if (secSpan <= sections.size()) {
                for (int sy = sy0; sy <= sy1; sy++) {
                    for (int sz = sz0; sz <= sz1; sz++) {
                        for (int sx = sx0; sx <= sx1; sx++) {
                            ColliderSection sec = sections.get(packSectionKey(sx, sy, sz));
                            if (sec != null) {
                                n = scanStepHeightsSection(sec, sx, sy, sz, x0, y0, z0, x1, y1, z1, q, upAxis, upSign, foot, maxStep, out, n);
                            }
                        }
                    }
                }
            } else {
                ObjectIterator<Long2ObjectMap.Entry<ColliderSection>> it = sections.long2ObjectEntrySet().fastIterator();
                while (it.hasNext()) {
                    Long2ObjectMap.Entry<ColliderSection> e = it.next();
                    long sk = e.getLongKey();
                    int sx = unpackSectionX(sk), sy = unpackSectionY(sk), sz = unpackSectionZ(sk);
                    if (sx < sx0 || sx > sx1 || sy < sy0 || sy > sy1 || sz < sz0 || sz > sz1) continue;
                    n = scanStepHeightsSection(e.getValue(), sx, sy, sz, x0, y0, z0, x1, y1, z1, q, upAxis, upSign, foot, maxStep, out, n);
                }
            }
            if (n > 1) Arrays.sort(out, 0, n);
            return n;
        }

        private int scanStepHeightsSection(
            ColliderSection sec, int sx, int sy, int sz,
            int x0, int y0, int z0, int x1, int y1, int z1,
            double[] q, int upAxis, int upSign, double foot, double maxStep, double[] out, int n
        ) {
            if (!secOverlapsBox(sec, q)) return n;
            int bsx = sx << 4, bsy = sy << 4, bsz = sz << 4;
            if (sec.isSparse()) {
                for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                    byte k = sec.sparseKindAt(si);
                    if (k != ColliderSection.KIND_FULL_CUBE && k != ColliderSection.KIND_CUSTOM_SOLID) continue;
                    int idx = sec.sparseIndexAt(si);
                    int x = bsx + (idx & 15), z = bsz + ((idx >>> 4) & 15), y = bsy + (idx >>> 8);
                    if (x < x0 || x > x1 || y < y0 || y > y1 || z < z0 || z > z1) continue;
                    if (k == ColliderSection.KIND_FULL_CUBE) {
                        n = addStepHeights(FULL_BLOCK_BOXES, x, y, z, upAxis, upSign, foot, maxStep, out, n);
                    } else {
                        n = addStepHeights(shapes.get(sec.sparseStateAt(si)), x, y, z, upAxis, upSign, foot, maxStep, out, n);
                    }
                }
                return n;
            }
            int lx0 = Math.max(x0, bsx) & 15, lx1 = Math.min(x1, bsx + 15) & 15;
            int ly0 = Math.max(y0, bsy) & 15, ly1 = Math.min(y1, bsy + 15) & 15;
            int lz0 = Math.max(z0, bsz) & 15, lz1 = Math.min(z1, bsz + 15) & 15;
            for (int ly = ly0; ly <= ly1; ly++) {
                int y = bsy + ly, yOff = ly << 8;
                for (int lz = lz0; lz <= lz1; lz++) {
                    int z = bsz + lz, zOff = yOff | (lz << 4);
                    for (int lx = lx0; lx <= lx1; lx++) {
                        int idx = zOff | lx;
                        byte k = sec.getKind(idx);
                        if (k == ColliderSection.KIND_FULL_CUBE) {
                            n = addStepHeights(FULL_BLOCK_BOXES, bsx + lx, y, z, upAxis, upSign, foot, maxStep, out, n);
                        } else if (k == ColliderSection.KIND_CUSTOM_SOLID) {
                            n = addStepHeights(shapes.get(sec.getStateId(idx)), bsx + lx, y, z, upAxis, upSign, foot, maxStep, out, n);
                        }
                    }
                }
            }
            return n;
        }

        private static int addStepHeights(
            double[] boxes, int bx, int by, int bz,
            int upAxis, int upSign, double foot, double maxStep,
            double[] out, int n
        ) {
            if (boxes == null) return n;
            int ou = upAxis == 0 ? bx : (upAxis == 1 ? by : bz);
            for (int o = 0; o < boxes.length; o += 6) {
                double top = upSign > 0 ? (ou + boxes[o + 3 + upAxis]) : (ou + boxes[o + upAxis]);
                double h = (top - foot) * upSign;
                if (h <= EPS || h > maxStep + EPS) continue;
                boolean dup = false;
                for (int i = 0; i < n; i++) {
                    if (Math.abs(out[i] - h) <= 1.0e-5) { dup = true; break; }
                }
                if (!dup && n < out.length) out[n++] = h;
            }
            return n;
        }

        boolean computeMinPushLocal(
            double[] b, int upAxis, int upSign, double[] motionLocal, double maxLocalPush, double[] outStep
        ) {
            if (!hasSolid) return false;
            double[] need = new double[6];
            if (!accumulateOverlapNeeds(b, need)) return false;
            double[] clearDist = new double[6];
            Arrays.fill(clearDist, Double.POSITIVE_INFINITY);
            double[] probe = new double[6];
            double[] stepNeed = new double[6];
            double pad = 1.0e-5;
            for (int dir = 0; dir < 6; dir++) {
                int a = dir >>> 1;
                int sign = (dir & 1) == 0 ? 1 : -1;
                double dist = need[dir] + pad;
                System.arraycopy(b, 0, probe, 0, 6);
                probe[a] += sign * dist;
                probe[3 + a] += sign * dist;
                for (int m = 0; m < MAX_PUSH_ITERS && dist <= maxLocalPush; m++) {
                    if (!accumulateOverlapNeeds(probe, stepNeed)) {
                        clearDist[dir] = dist;
                        break;
                    }
                    double more = stepNeed[dir] + pad;
                    dist += more;
                    probe[a] += sign * more;
                    probe[3 + a] += sign * more;
                }
            }
            int bestDir = -1;
            double bestScore = Double.POSITIVE_INFINITY;
            if (motionLocal != null) {
                for (int dir = 0; dir < 6; dir++) {
                    double d = clearDist[dir];
                    if (!Double.isFinite(d)) continue;
                    int a = dir >>> 1;
                    int sign = (dir & 1) == 0 ? 1 : -1;
                    double mv = motionLocal[a] * sign;
                    if (mv > 1.0e-5 && d <= mv + 1.0e-3) {
                        double bias = (a == upAxis && sign == upSign) ? 1.0e-4 : 0.0;
                        if (d - bias < bestScore) { bestScore = d - bias; bestDir = dir; }
                    }
                }
            }
            if (bestDir < 0) {
                for (int dir = 0; dir < 6; dir++) {
                    double d = clearDist[dir];
                    if (!Double.isFinite(d)) continue;
                    int a = dir >>> 1;
                    int sign = (dir & 1) == 0 ? 1 : -1;
                    double bias = (a == upAxis && sign == upSign) ? 1.0e-4 : 0.0;
                    if (d - bias < bestScore) { bestScore = d - bias; bestDir = dir; }
                }
            }
            double chosenDist;
            if (bestDir >= 0) {
                chosenDist = clearDist[bestDir];
            } else {
                for (int dir = 0; dir < 6; dir++) {
                    int a = dir >>> 1;
                    int sign = (dir & 1) == 0 ? 1 : -1;
                    double bias = (a == upAxis && sign == upSign) ? 1.0e-4 : 0.0;
                    if (need[dir] - bias < bestScore) { bestScore = need[dir] - bias; bestDir = dir; }
                }
                chosenDist = need[bestDir] + pad;
            }
            int ax = bestDir >>> 1;
            int sg = (bestDir & 1) == 0 ? 1 : -1;
            outStep[0] = 0.0; outStep[1] = 0.0; outStep[2] = 0.0;
            outStep[ax] = sg * chosenDist;
            return true;
        }

        private boolean accumulateOverlapNeeds(double[] b, double[] outNeed) {
            if (b[3] <= minX + EPS || b[0] >= maxX - EPS
                || b[4] <= minY + EPS || b[1] >= maxY - EPS
                || b[5] <= minZ + EPS || b[2] >= maxZ - EPS) {
                return false;
            }
            Arrays.fill(outNeed, 0.0);
            int x0 = clampFloor(b[0] - overPosX - EPS, bMinX, bMaxX);
            int y0 = clampFloor(b[1] - overPosY - EPS, bMinY, bMaxY);
            int z0 = clampFloor(b[2] - overPosZ - EPS, bMinZ, bMaxZ);
            int x1 = clampFloor(b[3] + overNegX + EPS, bMinX, bMaxX);
            int y1 = clampFloor(b[4] + overNegY + EPS, bMinY, bMaxY);
            int z1 = clampFloor(b[5] + overNegZ + EPS, bMinZ, bMaxZ);
            if (x0 > x1 || y0 > y1 || z0 > z1) return false;
            int sx0 = x0 >> 4, sx1 = x1 >> 4;
            int sy0 = y0 >> 4, sy1 = y1 >> 4;
            int sz0 = z0 >> 4, sz1 = z1 >> 4;
            long secSpan = safeMul3((long) sx1 - sx0 + 1L, (long) sy1 - sy0 + 1L, (long) sz1 - sz0 + 1L);
            boolean hit = false;
            if (secSpan <= sections.size()) {
                for (int sy = sy0; sy <= sy1; sy++) {
                    for (int sz = sz0; sz <= sz1; sz++) {
                        for (int sx = sx0; sx <= sx1; sx++) {
                            ColliderSection sec = sections.get(packSectionKey(sx, sy, sz));
                            if (sec != null && scanOverlapSection(sec, sx, sy, sz, x0, y0, z0, x1, y1, z1, b, outNeed)) {
                                hit = true;
                            }
                        }
                    }
                }
            } else {
                ObjectIterator<Long2ObjectMap.Entry<ColliderSection>> it = sections.long2ObjectEntrySet().fastIterator();
                while (it.hasNext()) {
                    Long2ObjectMap.Entry<ColliderSection> e = it.next();
                    long sk = e.getLongKey();
                    int sx = unpackSectionX(sk), sy = unpackSectionY(sk), sz = unpackSectionZ(sk);
                    if (sx < sx0 || sx > sx1 || sy < sy0 || sy > sy1 || sz < sz0 || sz > sz1) continue;
                    if (scanOverlapSection(e.getValue(), sx, sy, sz, x0, y0, z0, x1, y1, z1, b, outNeed)) {
                        hit = true;
                    }
                }
            }
            return hit;
        }

        private boolean scanOverlapSection(
            ColliderSection sec, int sx, int sy, int sz,
            int x0, int y0, int z0, int x1, int y1, int z1, double[] b, double[] outNeed
        ) {
            if (!secOverlapsBox(sec, b)) return false;
            boolean hit = false;
            int bsx = sx << 4, bsy = sy << 4, bsz = sz << 4;
            if (sec.isSparse()) {
                for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                    byte k = sec.sparseKindAt(si);
                    if (k != ColliderSection.KIND_FULL_CUBE && k != ColliderSection.KIND_CUSTOM_SOLID) continue;
                    int idx = sec.sparseIndexAt(si);
                    int x = bsx + (idx & 15), z = bsz + ((idx >>> 4) & 15), y = bsy + (idx >>> 8);
                    if (x < x0 || x > x1 || y < y0 || y > y1 || z < z0 || z > z1) continue;
                    if (k == ColliderSection.KIND_FULL_CUBE) {
                        if (accumulateBoxNeeds(b, x, y, z, FULL_BLOCK_BOXES, outNeed)) hit = true;
                    } else if (accumulateBoxNeeds(b, x, y, z, shapes.get(sec.sparseStateAt(si)), outNeed)) {
                        hit = true;
                    }
                }
                return hit;
            }
            int lx0 = Math.max(x0, bsx) & 15, lx1 = Math.min(x1, bsx + 15) & 15;
            int ly0 = Math.max(y0, bsy) & 15, ly1 = Math.min(y1, bsy + 15) & 15;
            int lz0 = Math.max(z0, bsz) & 15, lz1 = Math.min(z1, bsz + 15) & 15;
            for (int ly = ly0; ly <= ly1; ly++) {
                int y = bsy + ly, yOff = ly << 8;
                for (int lz = lz0; lz <= lz1; lz++) {
                    int z = bsz + lz, zOff = yOff | (lz << 4);
                    for (int lx = lx0; lx <= lx1; lx++) {
                        int idx = zOff | lx;
                        byte k = sec.getKind(idx);
                        if (k == ColliderSection.KIND_FULL_CUBE) {
                            if (accumulateBoxNeeds(b, bsx + lx, y, z, FULL_BLOCK_BOXES, outNeed)) hit = true;
                        } else if (k == ColliderSection.KIND_CUSTOM_SOLID) {
                            if (accumulateBoxNeeds(b, bsx + lx, y, z, shapes.get(sec.getStateId(idx)), outNeed)) hit = true;
                        }
                    }
                }
            }
            return hit;
        }

        private static boolean accumulateBoxNeeds(double[] b, int bx, int by, int bz, double[] boxes, double[] outNeed) {
            if (boxes == null) return false;
            boolean hit = false;
            for (int o = 0; o < boxes.length; o += 6) {
                double sx0 = bx + boxes[o];
                double sy0 = by + boxes[o + 1];
                double sz0 = bz + boxes[o + 2];
                double sx1 = bx + boxes[o + 3];
                double sy1 = by + boxes[o + 4];
                double sz1 = bz + boxes[o + 5];
                if (b[3] > sx0 + EPS && b[0] < sx1 - EPS
                    && b[4] > sy0 + EPS && b[1] < sy1 - EPS
                    && b[5] > sz0 + EPS && b[2] < sz1 - EPS) {
                    hit = true;
                    if (sx1 - b[0] > outNeed[0]) outNeed[0] = sx1 - b[0];
                    if (b[3] - sx0 > outNeed[1]) outNeed[1] = b[3] - sx0;
                    if (sy1 - b[1] > outNeed[2]) outNeed[2] = sy1 - b[1];
                    if (b[4] - sy0 > outNeed[3]) outNeed[3] = b[4] - sy0;
                    if (sz1 - b[2] > outNeed[4]) outNeed[4] = sz1 - b[2];
                    if (b[5] - sz0 > outNeed[5]) outNeed[5] = b[5] - sz0;
                }
            }
            return hit;
        }
    }

    // ---- Volume, Broadphase, and ColliderWorld ----

    static final class Volume {
        final long key;
        final int slot;
        final int id;
        long sourceRevision = -1L;
        int blockCount;
        VolumeGeometry geom = VolumeGeometry.EMPTY;
        Pose pose;
        boolean indexed;
        boolean indexedOversized;
        boolean indexedProjectiles;
        int indexedDim;
        int cx0, cz0, cx1, cz1;
        final double[] worldBounds = new double[6];
        int lastStamp;

        Volume(int slot, int id) {
            this.key = volumeKey(slot, id);
            this.slot = slot;
            this.id = id;
        }
    }

    private static final class StagingUpload {
        final int flags;
        final int totalCount;
        final long estBytes;
        long lastTouchNanos;
        int received;
        final short[] xs;
        final short[] ys;
        final short[] zs;
        final int[] stateIds;

        StagingUpload(int flags, int totalCount, long nowNanos) {
            this.flags = flags;
            this.totalCount = totalCount;
            this.estBytes = (long) totalCount * 10L;
            this.lastTouchNanos = nowNanos;
            this.xs = new short[totalCount];
            this.ys = new short[totalCount];
            this.zs = new short[totalCount];
            this.stateIds = new int[totalCount];
        }
    }

    private static final class DimGrid {
        final Long2ObjectOpenHashMap<ArrayList<Volume>> columns = new Long2ObjectOpenHashMap<>();
        final ArrayList<Volume> oversized = new ArrayList<>();

        void insert(Volume v, int cx0, int cz0, int cx1, int cz1) {
            long cells = (long) (cx1 - cx0 + 1) * (cz1 - cz0 + 1);
            if (cells > MAX_BUCKET_CELLS || cells <= 0L) {
                oversized.add(v);
                v.indexedOversized = true;
            } else {
                for (int cx = cx0; cx <= cx1; cx++) {
                    for (int cz = cz0; cz <= cz1; cz++) {
                        long ck = packColumnKey(cx, cz);
                        ArrayList<Volume> list = columns.get(ck);
                        if (list == null) {
                            list = new ArrayList<>(2);
                            columns.put(ck, list);
                        }
                        list.add(v);
                    }
                }
                v.indexedOversized = false;
            }
            v.cx0 = cx0;
            v.cz0 = cz0;
            v.cx1 = cx1;
            v.cz1 = cz1;
            v.indexed = true;
        }

        void remove(Volume v) {
            if (!v.indexed) return;
            if (v.indexedOversized) {
                oversized.remove(v);
            } else {
                for (int cx = v.cx0; cx <= v.cx1; cx++) {
                    for (int cz = v.cz0; cz <= v.cz1; cz++) {
                        long ck = packColumnKey(cx, cz);
                        ArrayList<Volume> list = columns.get(ck);
                        if (list != null) {
                            list.remove(v);
                            if (list.isEmpty()) {
                                columns.remove(ck);
                            }
                        }
                    }
                }
            }
            v.indexed = false;
            v.indexedOversized = false;
        }

        boolean isEmpty() {
            return columns.isEmpty() && oversized.isEmpty();
        }
    }

    static final class ColliderWorld {
        private final boolean clientSide;
        private final Object lock = new Object();
        private final Long2ObjectOpenHashMap<Volume> volumes = new Long2ObjectOpenHashMap<>();
        private final Long2ObjectOpenHashMap<StagingUpload> staging = new Long2ObjectOpenHashMap<>();
        private final int[] slotCounts = new int[ServerPolicyCodec.MAX_MOD_SLOTS];
        private final Int2ObjectOpenHashMap<DimGrid> grids = new Int2ObjectOpenHashMap<>();
        private long totalBlocks;
        private int totalSections;
        private long totalSectionBytes;
        private long totalStagingBytes;
        volatile long maxTotalSectionBytesForTest = -1L;
        volatile int maxSectionsPerVolumeForTest = -1;
        volatile int maxStagingEntriesForTest = -1;
        volatile long maxStagingBytesForTest = -1L;
        private int indexedCount;

        private long maxTotalSectionBytes() {
            long ov = maxTotalSectionBytesForTest;
            return ov >= 0L ? ov : ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_SECTION_BYTES;
        }

        private int maxSectionsPerVolume() {
            int ov = maxSectionsPerVolumeForTest;
            return ov >= 0 ? ov : ServerPolicyCodec.BLOCK_COLLIDER_MAX_SECTIONS_PER_VOLUME;
        }

        private long maxVolumeSectionBytes() {
            long ov = maxTotalSectionBytesForTest;
            return ov >= 0L ? ov : ServerPolicyCodec.BLOCK_COLLIDER_MAX_VOLUME_SECTION_BYTES;
        }

        private int maxStagingEntries() {
            int ov = maxStagingEntriesForTest;
            return ov >= 0 ? ov : ServerPolicyCodec.BLOCK_COLLIDER_MAX_STAGING_ENTRIES;
        }

        private long maxStagingBytes() {
            long ov = maxStagingBytesForTest;
            return ov >= 0L ? ov : ServerPolicyCodec.BLOCK_COLLIDER_MAX_STAGING_BYTES;
        }

        private void removeStagingLocked(long key) {
            StagingUpload prev = staging.remove(key);
            if (prev != null) {
                totalStagingBytes = Math.max(0L, totalStagingBytes - prev.estBytes);
            }
        }

        private void evictExpiredStagingLocked(long nowNanos) {
            if (staging.isEmpty()) return;
            ObjectIterator<Long2ObjectMap.Entry<StagingUpload>> it = staging.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                StagingUpload s = it.next().getValue();
                if (nowNanos - s.lastTouchNanos > ServerPolicyCodec.BLOCK_COLLIDER_STAGING_TTL_NANOS) {
                    totalStagingBytes = Math.max(0L, totalStagingBytes - s.estBytes);
                    it.remove();
                }
            }
        }
        private int projectileVolumeCount;
        private CompressionEvent[] compRing;
        private int compHead;
        private int compCount;
        private long compSeq;
        private volatile int compThisTick;
        private int queryStamp;
        private final Int2LongOpenHashMap carriedByVolumeThisTick = new Int2LongOpenHashMap();
        private volatile boolean hasCarriedThisTick;
        private final Int2ObjectOpenHashMap<StepTracker> stepTrackers = new Int2ObjectOpenHashMap<>();
        private volatile boolean hasStepTrackers;
        // Client-only primitive state for carrying the local player while airborne near their last-supported volume (#2276).
        private volatile boolean hasAirCarry;
        private long airCarryVolumeKey;
        private int airCarryEntityId;
        private int airCarryDim;
        private double airCarryVx, airCarryVy, airCarryVz;
        private double airCarryTickDx, airCarryTickDy, airCarryTickDz;
        private boolean airCarryMovedThisTick;
        private boolean airCarryMovedPrevTick;

        ColliderWorld(boolean clientSide) {
            this.clientSide = clientSide;
            this.carriedByVolumeThisTick.defaultReturnValue(0L);
        }

        /** Clears per-tick carry claims and ages airborne-carry velocity (volatile reads only when idle). */
        void beginTick() {
            if (!hasCarriedThisTick && compThisTick == 0 && !hasAirCarry) return;
            synchronized (lock) {
                carriedByVolumeThisTick.clear();
                hasCarriedThisTick = false;
                compThisTick = 0;
                if (hasAirCarry) {
                    if (airCarryMovedThisTick) {
                        airCarryMovedPrevTick = true;
                        airCarryMovedThisTick = false;
                        airCarryTickDx = 0.0;
                        airCarryTickDy = 0.0;
                        airCarryTickDz = 0.0;
                    } else if (airCarryMovedPrevTick) {
                        zeroAirCarryVelocityLocked();
                    }
                }
            }
        }

        boolean hasAirCarry() {
            return hasAirCarry;
        }

        long airCarryVolumeKey() {
            synchronized (lock) {
                return hasAirCarry ? airCarryVolumeKey : 0L;
            }
        }

        void clearAirCarry() {
            if (!hasAirCarry) return;
            synchronized (lock) {
                clearAirCarryLocked();
            }
        }

        private void clearAirCarryLocked() {
            hasAirCarry = false;
            airCarryVolumeKey = 0L;
            airCarryEntityId = 0;
            airCarryDim = 0;
            airCarryVx = 0.0;
            airCarryVy = 0.0;
            airCarryVz = 0.0;
            airCarryTickDx = 0.0;
            airCarryTickDy = 0.0;
            airCarryTickDz = 0.0;
            airCarryMovedThisTick = false;
            airCarryMovedPrevTick = false;
        }

        private void zeroAirCarryVelocityLocked() {
            airCarryVx = 0.0;
            airCarryVy = 0.0;
            airCarryVz = 0.0;
            airCarryTickDx = 0.0;
            airCarryTickDy = 0.0;
            airCarryTickDz = 0.0;
            airCarryMovedThisTick = false;
            airCarryMovedPrevTick = false;
        }

        boolean isAirCarrier(int entityId, long volumeKey, int dim) {
            if (!clientSide || !hasAirCarry || volumeKey == 0L) return false;
            synchronized (lock) {
                return hasAirCarry && airCarryEntityId == entityId
                    && airCarryVolumeKey == volumeKey && airCarryDim == dim;
            }
        }

        void clearAirCarryIfOther(long volumeKey) {
            if (!clientSide || !hasAirCarry) return;
            synchronized (lock) {
                if (hasAirCarry && airCarryVolumeKey != volumeKey) {
                    clearAirCarryLocked();
                }
            }
        }

        void noteAirCarrySupport(int entityId, long volumeKey, int dim) {
            if (!clientSide || volumeKey == 0L) return;
            synchronized (lock) {
                Volume v = volumes.get(volumeKey);
                if (v == null || v.pose == null || v.pose.intangible || !v.geom.hasSolid || v.pose.dim != dim) {
                    clearAirCarryLocked();
                    return;
                }
                if (!hasAirCarry || airCarryEntityId != entityId || airCarryVolumeKey != volumeKey || airCarryDim != dim) {
                    clearAirCarryLocked();
                    airCarryEntityId = entityId;
                    airCarryVolumeKey = volumeKey;
                    airCarryDim = dim;
                    hasAirCarry = true;
                }
            }
        }

        void recordAirCarryStep(int entityId, long volumeKey, int dim, double dx, double dy, double dz) {
            if (!clientSide || volumeKey == 0L) return;
            synchronized (lock) {
                if (!hasAirCarry || airCarryEntityId != entityId || airCarryVolumeKey != volumeKey || airCarryDim != dim) {
                    clearAirCarryLocked();
                    airCarryEntityId = entityId;
                    airCarryVolumeKey = volumeKey;
                    airCarryDim = dim;
                    hasAirCarry = true;
                }
                if (Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz)) {
                    double tx = airCarryTickDx + dx;
                    double ty = airCarryTickDy + dy;
                    double tz = airCarryTickDz + dz;
                    if (Double.isFinite(tx) && Double.isFinite(ty) && Double.isFinite(tz)) {
                        airCarryTickDx = tx;
                        airCarryTickDy = ty;
                        airCarryTickDz = tz;
                        double[] clamped = clampReleaseVelocity(tx, ty, tz);
                        if (clamped != null) {
                            airCarryVx = clamped[0];
                            airCarryVy = clamped[1];
                            airCarryVz = clamped[2];
                        } else {
                            airCarryVx = 0.0;
                            airCarryVy = 0.0;
                            airCarryVz = 0.0;
                        }
                        airCarryMovedThisTick = true;
                    }
                }
            }
        }

        double[] releaseAirCarry(int entityId, long volumeKey, boolean impartVelocity) {
            if (!clientSide || !hasAirCarry) return null;
            synchronized (lock) {
                if (!hasAirCarry || airCarryEntityId != entityId || airCarryVolumeKey != volumeKey) {
                    return null;
                }
                double[] rel = impartVelocity ? clampReleaseVelocity(airCarryVx, airCarryVy, airCarryVz) : null;
                clearAirCarryLocked();
                return rel;
            }
        }

        void clearAirCarryIfNotStanding(
            Entity entity, int entityId, int dim,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ
        ) {
            if (!clientSide || !hasAirCarry) return;
            synchronized (lock) {
                if (!hasAirCarry) return;
                if (airCarryEntityId != entityId || airCarryDim != dim) {
                    clearAirCarryLocked();
                    return;
                }
                Volume v = volumes.get(airCarryVolumeKey);
                if (v == null || v.pose == null || v.pose.intangible || !v.geom.hasSolid
                    || v.pose.dim != dim || v.pose.isIgnoredEntity(entity)
                    || !isStandingOn(v.geom, v.pose, minX, minY, minZ, maxX, maxY, maxZ)) {
                    clearAirCarryLocked();
                }
            }
        }

        double[] checkAirCarryProximityOrRelease(
            Entity entity, int entityId, int dim,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ
        ) {
            if (!clientSide || !hasAirCarry) return null;
            synchronized (lock) {
                if (!hasAirCarry) return null;
                if (airCarryEntityId != entityId || airCarryDim != dim) {
                    clearAirCarryLocked();
                    return null;
                }
                Volume v = volumes.get(airCarryVolumeKey);
                if (v == null || v.pose == null || v.pose.intangible || !v.geom.hasSolid
                    || v.pose.dim != dim || v.pose.isIgnoredEntity(entity)) {
                    clearAirCarryLocked();
                    return null;
                }
                if (isWithinAirCarryProximity(v.geom, v.pose, minX, minY, minZ, maxX, maxY, maxZ)) {
                    return null;
                }
                boolean inRange = isWithinAirCarryReleaseRange(v.geom, v.pose, minX, minY, minZ, maxX, maxY, maxZ);
                double[] rel = inRange ? clampReleaseVelocity(airCarryVx, airCarryVy, airCarryVz) : null;
                clearAirCarryLocked();
                return rel;
            }
        }


        void recordCompression(int entityId, int ownerSlot, int volumeId, int dim, float depth, float px, float py, float pz) {
            synchronized (lock) {
                if (compThisTick >= ServerPolicyCodec.BLOCK_COLLIDER_COMPRESSION_MAX_PER_TICK) return;
                int cap = ServerPolicyCodec.BLOCK_COLLIDER_COMPRESSION_RING_CAP;
                if (compRing == null) compRing = new CompressionEvent[cap];
                long seq = ++compSeq;
                compRing[compHead] = new CompressionEvent(seq, entityId, ownerSlot, volumeId, dim, depth, px, py, pz);
                compHead = (compHead + 1) % cap;
                if (compCount < cap) compCount++;
                compThisTick++;
            }
        }

        int encodeCompressions(long afterSeq, int maxCount, byte[] out) {
            synchronized (lock) {
                if (compCount == 0 || compRing == null || maxCount <= 0) {
                    HostCallCodec.putLe32(out, 0, 0);
                    return 4;
                }
                int cap = ServerPolicyCodec.BLOCK_COLLIDER_COMPRESSION_RING_CAP;
                int start = (compHead - compCount + cap) % cap;
                int written = 0;
                for (int i = 0; i < compCount && written < maxCount; i++) {
                    CompressionEvent ev = compRing[(start + i) % cap];
                    if (ev == null || Long.compareUnsigned(ev.seq, afterSeq) <= 0) continue;
                    int off = 4 + written * ServerPolicyCodec.BLOCK_COLLIDER_COMPRESSION_BYTES;
                    HostCallCodec.putLe64(out, off, ev.seq);
                    HostCallCodec.putLe64(out, off + 8, (1L << 32) | (ev.entityId & 0xFFFF_FFFFL));
                    HostCallCodec.putLe32(out, off + 16, ev.ownerSlot);
                    HostCallCodec.putLe32(out, off + 20, ev.volumeId);
                    HostCallCodec.putLe32(out, off + 24, ev.dim);
                    HostCallCodec.putLe32(out, off + 28, Float.floatToRawIntBits(ev.depth));
                    HostCallCodec.putLe32(out, off + 32, Float.floatToRawIntBits(ev.pushX));
                    HostCallCodec.putLe32(out, off + 36, Float.floatToRawIntBits(ev.pushY));
                    HostCallCodec.putLe32(out, off + 40, Float.floatToRawIntBits(ev.pushZ));
                    HostCallCodec.putLe32(out, off + 44, 0);
                    written++;
                }
                HostCallCodec.putLe32(out, 0, written);
                return 4 + written * ServerPolicyCodec.BLOCK_COLLIDER_COMPRESSION_BYTES;
            }
        }

        /**
         * Claims {@code volumeKey} as {@code entityId}'s primary carrier for the current tick.
         * Repeated updates of the same {@code volumeKey} within a tick remain allowed; a second
         * distinct volume returns {@code false} (so push-out still runs without double carry).
         */
        boolean tryClaimCarry(int entityId, long volumeKey) {
            if (volumeKey == 0L) return true;
            synchronized (lock) {
                long prev = carriedByVolumeThisTick.get(entityId);
                if (prev == 0L) {
                    carriedByVolumeThisTick.put(entityId, volumeKey);
                    hasCarriedThisTick = true;
                    return true;
                }
                return prev == volumeKey;
            }
        }

        boolean hasVolume(int slot, int id) {
            synchronized (lock) {
                return volumes.containsKey(volumeKey(slot, id));
            }
        }

        long sourceRevision(int slot, int id) {
            synchronized (lock) {
                Volume v = volumes.get(volumeKey(slot, id));
                return v != null ? v.sourceRevision : -1L;
            }
        }

        int volumeCount() {
            synchronized (lock) {
                return volumes.size();
            }
        }

        int totalBlocks() {
            synchronized (lock) {
                return (int) Math.min(Integer.MAX_VALUE, totalBlocks);
            }
        }

        long totalBlocksLong() {
            synchronized (lock) {
                return totalBlocks;
            }
        }

        long totalSectionBytes() {
            synchronized (lock) {
                return totalSectionBytes;
            }
        }

        int totalSections() {
            synchronized (lock) {
                return totalSections;
            }
        }

        /** Returns {@code [availSections, availBytes]} for updating {@code (slot, sceneId)} without exceeding budgets. */
        long[] availableBudget(int slot, int sceneId) {
            synchronized (lock) {
                Volume v = volumes.get(volumeKey(slot, sceneId));
                int oldBlocks = v != null ? v.blockCount : 0;
                int oldSecs = v != null ? v.geom.sections.size() : 0;
                long oldBytes = v != null ? v.geom.sectionBytes : 0L;
                int availSecs = Math.min(maxSectionsPerVolume(),
                    ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_SECTIONS - Math.max(0, totalSections - oldSecs));
                long availBytes = Math.min(maxVolumeSectionBytes(),
                    maxTotalSectionBytes() - Math.max(0L, totalSectionBytes - oldBytes));
                long availBlocks = Math.min(ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS,
                    ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_BLOCKS - Math.max(0L, totalBlocks - oldBlocks));
                return new long[] { Math.max(0, availSecs), Math.max(0L, availBytes), Math.max(0L, availBlocks) };
            }
        }

        VolumeGeometry currentGeometry(int slot, int sceneId) {
            synchronized (lock) {
                Volume v = volumes.get(volumeKey(slot, sceneId));
                return v != null ? v.geom : null;
            }
        }

        /** Updates or inserts a client-side volume backed directly by a {@code Mc264BlockScene} snapshot. */
        boolean syncFromScene(int slot, int sceneId, long revision, VolumeGeometry geom, int blockCount) {
            if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS || sceneId == 0 || blockCount < 0) return false;
            VolumeGeometry effGeom = geom != null ? geom : VolumeGeometry.EMPTY;
            long key = volumeKey(slot, sceneId);
            synchronized (lock) {
                Volume v = volumes.get(key);
                int oldBlocks = v != null ? v.blockCount : 0;
                int oldSecs = v != null ? v.geom.sections.size() : 0;
                long oldBytes = v != null ? v.geom.sectionBytes : 0L;
                int newSecs = effGeom.sections.size();
                long newBytes = effGeom.sectionBytes;
                if (blockCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS
                    || (totalBlocks - oldBlocks) + blockCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_BLOCKS
                    || newSecs > maxSectionsPerVolume()
                    || (totalSections - oldSecs) + newSecs > ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_SECTIONS
                    || newBytes > maxVolumeSectionBytes()
                    || (totalSectionBytes - oldBytes) + newBytes > maxTotalSectionBytes()) {
                    return false;
                }
                if (v == null) {
                    if (slotCounts[slot] >= ServerPolicyCodec.BLOCK_COLLIDER_MAX_PER_SLOT
                        || volumes.size() >= ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_VOLUMES) {
                        return false;
                    }
                    v = new Volume(slot, sceneId);
                    volumes.put(key, v);
                    slotCounts[slot]++;
                }
                totalBlocks = Math.max(0L, totalBlocks - oldBlocks) + blockCount;
                totalSections = Math.max(0, totalSections - oldSecs) + newSecs;
                totalSectionBytes = Math.max(0L, totalSectionBytes - oldBytes) + newBytes;
                v.blockCount = blockCount;
                v.sourceRevision = revision;
                v.geom = effGeom;
                if (!v.geom.hasSolid && hasAirCarry && airCarryVolumeKey == key) {
                    clearAirCarryLocked();
                }
                reindexLocked(v);
                return true;
            }
        }

        boolean upsertChunk(
            int slot, int id, int flags,
            int totalCount, int offset, int chunkCount,
            byte[] buf, int dataOff,
            ShapeResolver resolver
        ) {
            if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS || id == 0) return false;
            if (!ServerPolicyCodec.isValidColliderUpsertFlags(flags)) return false;
            if (totalCount < 0 || totalCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS
                || offset < 0 || chunkCount < 0 || offset > totalCount - chunkCount
                || (totalCount > 0 && chunkCount == 0)) {
                return false;
            }
            long key = volumeKey(slot, id);
            synchronized (lock) {
                long nowNanos = System.nanoTime();
                if (totalCount == 0) {
                    removeStagingLocked(key);
                    return commitUpsertLocked(slot, id, flags, 0, null, null, null, null, resolver);
                }
                StagingUpload st;
                if (offset == 0) {
                    evictExpiredStagingLocked(nowNanos);
                    removeStagingLocked(key);
                    long estBytes = (long) totalCount * 10L;
                    if (chunkCount < totalCount
                        && (staging.size() >= maxStagingEntries()
                            || totalStagingBytes + estBytes > maxStagingBytes())) {
                        return false;
                    }
                    st = new StagingUpload(flags, totalCount, nowNanos);
                    if (chunkCount < totalCount) {
                        staging.put(key, st);
                        totalStagingBytes += st.estBytes;
                    }
                } else {
                    st = staging.get(key);
                    if (st == null || st.flags != flags || st.totalCount != totalCount || st.received != offset) {
                        removeStagingLocked(key);
                        return false;
                    }
                    st.lastTouchNanos = nowNanos;
                }
                for (int i = 0; i < chunkCount; i++) {
                    int o = dataOff + i * ClientVfxCodec.SCENE_BLOCK_BYTES;
                    int pad = (buf[o + 6] & 0xFF) | ((buf[o + 7] & 0xFF) << 8);
                    if (pad != 0) {
                        removeStagingLocked(key);
                        return false;
                    }
                    int dst = offset + i;
                    st.xs[dst] = (short) ((buf[o] & 0xFF) | ((buf[o + 1] & 0xFF) << 8));
                    st.ys[dst] = (short) ((buf[o + 2] & 0xFF) | ((buf[o + 3] & 0xFF) << 8));
                    st.zs[dst] = (short) ((buf[o + 4] & 0xFF) | ((buf[o + 5] & 0xFF) << 8));
                    st.stateIds[dst] = HostCallCodec.getLe32(buf, o + 8);
                }
                st.received += chunkCount;
                if (st.received < st.totalCount) {
                    return true;
                }
                removeStagingLocked(key);
                return commitUpsertLocked(slot, id, flags, st.totalCount, st.xs, st.ys, st.zs, st.stateIds, resolver);
            }
        }

        private boolean commitUpsertLocked(
            int slot, int id, int flags,
            int count, short[] xs, short[] ys, short[] zs, int[] stateIds,
            ShapeResolver resolver
        ) {
            long key = volumeKey(slot, id);
            boolean append = (flags & ClientVfxCodec.SCENE_APPEND) != 0;
            boolean patch = (flags & ClientVfxCodec.SCENE_PATCH) != 0;
            Volume existing = volumes.get(key);
            int oldBlocks = existing != null ? existing.blockCount : 0;
            int oldSecs = existing != null ? existing.geom.sections.size() : 0;
            long oldBytes = existing != null ? existing.geom.sectionBytes : 0L;
            int availBlocks = (int) Math.max(0L, Math.min(ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS,
                ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_BLOCKS - Math.max(0L, totalBlocks - oldBlocks)));
            int availSecs = Math.min(maxSectionsPerVolume(),
                ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_SECTIONS - Math.max(0, totalSections - oldSecs));
            long availBytes = Math.min(maxVolumeSectionBytes(),
                maxTotalSectionBytes() - Math.max(0L, totalSectionBytes - oldBytes));
            long curGen = clientSide ? CLIENT_REGISTRY_GEN.get() : SERVER_REGISTRY_GEN.get();
            if (patch) {
                if (existing == null) return false;
                if (count == 0) return true;
                Long2IntOpenHashMap dedup = new Long2IntOpenHashMap(Math.max(16, count));
                dedup.defaultReturnValue(0);
                for (int i = 0; i < count; i++) {
                    dedup.put(packLocalPos(xs[i], ys[i], zs[i]), stateIds[i]);
                }
                int delta = 0;
                ObjectIterator<Long2IntMap.Entry> it = dedup.long2IntEntrySet().fastIterator();
                while (it.hasNext()) {
                    Long2IntMap.Entry e = it.next();
                    long pk = e.getLongKey();
                    boolean had = existing.geom.stateAt(unpackLocalX(pk), unpackLocalY(pk), unpackLocalZ(pk)) != 0;
                    boolean keep = e.getIntValue() != 0;
                    if (!had && keep) delta++;
                    else if (had && !keep) delta--;
                }
                long newCount = (long) existing.blockCount + delta;
                if (newCount < 0L || newCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS) return false;
                if ((totalBlocks - oldBlocks) + newCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_BLOCKS) {
                    return false;
                }
                int dn = dedup.size();
                short[] dxs = new short[dn];
                short[] dys = new short[dn];
                short[] dzs = new short[dn];
                int[] dsids = new int[dn];
                int di = 0;
                ObjectIterator<Long2IntMap.Entry> it2 = dedup.long2IntEntrySet().fastIterator();
                while (it2.hasNext()) {
                    Long2IntMap.Entry e = it2.next();
                    long pk = e.getLongKey();
                    dxs[di] = (short) unpackLocalX(pk);
                    dys[di] = (short) unpackLocalY(pk);
                    dzs[di] = (short) unpackLocalZ(pk);
                    dsids[di] = e.getIntValue();
                    di++;
                }
                VolumeGeometry nextGeom = VolumeGeometry.buildIncremental(
                    existing.geom, dn, dxs, dys, dzs, dsids, resolver, true, availBlocks, availSecs, availBytes, curGen);
                if (nextGeom == null) return false;
                totalBlocks = Math.max(0L, totalBlocks - oldBlocks) + nextGeom.totalBlockCount;
                totalSections = Math.max(0, totalSections - oldSecs) + nextGeom.sections.size();
                totalSectionBytes = Math.max(0L, totalSectionBytes - oldBytes) + nextGeom.sectionBytes;
                existing.blockCount = nextGeom.totalBlockCount;
                existing.geom = nextGeom;
                reindexLocked(existing);
                return true;
            }

            if (append && existing != null) {
                if (count == 0) return true;
                if ((totalBlocks - oldBlocks) >= ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_BLOCKS) return false;
                VolumeGeometry nextGeom = VolumeGeometry.buildIncremental(
                    existing.geom, count, xs, ys, zs, stateIds, resolver, false, availBlocks, availSecs, availBytes, curGen);
                if (nextGeom == null) return false;
                int newCount = nextGeom.totalBlockCount;
                if (newCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS) return false;
                if ((totalBlocks - oldBlocks) + newCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_BLOCKS) {
                    return false;
                }
                totalBlocks = Math.max(0L, totalBlocks - oldBlocks) + newCount;
                totalSections = Math.max(0, totalSections - oldSecs) + nextGeom.sections.size();
                totalSectionBytes = Math.max(0L, totalSectionBytes - oldBytes) + nextGeom.sectionBytes;
                existing.blockCount = newCount;
                existing.geom = nextGeom;
                reindexLocked(existing);
                return true;
            }

            // Create or replace: enforce slot/volume/block/byte limits before allocating sections.
            if (existing == null) {
                if (slotCounts[slot] >= ServerPolicyCodec.BLOCK_COLLIDER_MAX_PER_SLOT
                    || volumes.size() >= ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_VOLUMES) {
                    return false;
                }
            }
            if (count > ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS
                || (totalBlocks - oldBlocks) > ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_BLOCKS) {
                return false;
            }
            VolumeGeometry nextGeom = count > 0
                ? VolumeGeometry.buildIncremental(null, count, xs, ys, zs, stateIds, resolver, false, availBlocks, availSecs, availBytes, curGen)
                : VolumeGeometry.EMPTY;
            if (nextGeom == null) return false;
            int newCount = nextGeom.totalBlockCount;
            if (newCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_BLOCKS) return false;
            if ((totalBlocks - oldBlocks) + newCount > ServerPolicyCodec.BLOCK_COLLIDER_MAX_TOTAL_BLOCKS) {
                return false;
            }
            Volume v = existing;
            if (v == null) {
                v = new Volume(slot, id);
                volumes.put(key, v);
                slotCounts[slot]++;
            }
            totalBlocks = Math.max(0L, totalBlocks - oldBlocks) + newCount;
            totalSections = Math.max(0, totalSections - oldSecs) + nextGeom.sections.size();
            totalSectionBytes = Math.max(0L, totalSectionBytes - oldBytes) + nextGeom.sectionBytes;
            v.blockCount = newCount;
            v.geom = nextGeom;
            reindexLocked(v);
            return true;
        }

        PoseTransition applyPose(int slot, int id, Pose newPose) {
            if (newPose == null) return null;
            long key = volumeKey(slot, id);
            synchronized (lock) {
                Volume v = volumes.get(key);
                if (v == null) return null;
                Pose oldPose = v.pose;
                double[] oldBounds = v.indexed ? Arrays.copyOf(v.worldBounds, 6) : null;
                v.pose = newPose;
                if (hasAirCarry && airCarryVolumeKey == key) {
                    if (newPose.intangible || newPose.teleport || !v.geom.hasSolid
                        || (oldPose != null && oldPose.dim != newPose.dim)) {
                        clearAirCarryLocked();
                    } else if (oldPose != null) {
                        double pdx = newPose.posX - oldPose.posX;
                        double pdy = newPose.posY - oldPose.posY;
                        double pdz = newPose.posZ - oldPose.posZ;
                        if (!Double.isFinite(pdx) || !Double.isFinite(pdy) || !Double.isFinite(pdz)
                            || pdx * pdx + pdy * pdy + pdz * pdz > MAX_CARRY_JUMP * MAX_CARRY_JUMP) {
                            clearAirCarryLocked();
                        } else if (oldPose.sameTransform(newPose)) {
                            zeroAirCarryVelocityLocked();
                        }
                    }
                }
                reindexLocked(v);
                double[] newBounds = v.indexed ? Arrays.copyOf(v.worldBounds, 6) : null;
                return new PoseTransition(v.key, v.geom, oldPose, newPose, oldBounds, newBounds);
            }
        }

        boolean freeVolume(long key) {
            synchronized (lock) {
                if (hasAirCarry && airCarryVolumeKey == key) {
                    clearAirCarryLocked();
                }
                removeStagingLocked(key);
                Volume v = volumes.remove(key);
                if (v == null) return false;
                unindexLocked(v);
                totalBlocks = Math.max(0L, totalBlocks - v.blockCount);
                totalSections = Math.max(0, totalSections - v.geom.sections.size());
                totalSectionBytes = Math.max(0L, totalSectionBytes - v.geom.sectionBytes);
                if (v.slot >= 0 && v.slot < slotCounts.length && slotCounts[v.slot] > 0) {
                    slotCounts[v.slot]--;
                }
                return true;
            }
        }

        int clearSlot(int slot) {
            if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS) return 0;
            synchronized (lock) {
                if (hasAirCarry && (int) (airCarryVolumeKey >>> 32) == slot) {
                    clearAirCarryLocked();
                }
                ObjectIterator<Long2ObjectMap.Entry<StagingUpload>> sit = staging.long2ObjectEntrySet().fastIterator();
                while (sit.hasNext()) {
                    Long2ObjectMap.Entry<StagingUpload> se = sit.next();
                    if ((int) (se.getLongKey() >>> 32) == slot) {
                        totalStagingBytes = Math.max(0L, totalStagingBytes - se.getValue().estBytes);
                        sit.remove();
                    }
                }
                if (slotCounts[slot] == 0) return 0;
                int removed = 0;
                ObjectIterator<Volume> it = volumes.values().iterator();
                while (it.hasNext()) {
                    Volume v = it.next();
                    if (v.slot == slot) {
                        unindexLocked(v);
                        totalBlocks = Math.max(0L, totalBlocks - v.blockCount);
                        totalSections = Math.max(0, totalSections - v.geom.sections.size());
                        totalSectionBytes = Math.max(0L, totalSectionBytes - v.geom.sectionBytes);
                        it.remove();
                        removed++;
                    }
                }
                slotCounts[slot] = 0;
                return removed;
            }
        }

        void reset() {
            synchronized (lock) {
                volumes.clear();
                staging.clear();
                grids.clear();
                carriedByVolumeThisTick.clear();
                hasCarriedThisTick = false;
                stepTrackers.clear();
                hasStepTrackers = false;
                clearAirCarryLocked();
                Arrays.fill(slotCounts, 0);
                totalBlocks = 0L;
                totalSections = 0;
                totalSectionBytes = 0L;
                totalStagingBytes = 0L;
                maxTotalSectionBytesForTest = -1L;
                maxSectionsPerVolumeForTest = -1;
                maxStagingEntriesForTest = -1;
                maxStagingBytesForTest = -1L;
                projectileVolumeCount = 0;
                if (compRing != null) Arrays.fill(compRing, null);
                compHead = 0;
                compCount = 0;
                compSeq = 0L;
                compThisTick = 0;
                if (!clientSide) {
                    hasServerProjectileVolumes = false;
                }
                if (indexedCount != 0) {
                    indexedCount = 0;
                    publishSideFlag(clientSide, false);
                }
            }
        }

        private void setIndexedProjectilesLocked(Volume v, boolean want) {
            if (v.indexedProjectiles == want) return;
            v.indexedProjectiles = want;
            projectileVolumeCount += want ? 1 : -1;
            if (projectileVolumeCount < 0) projectileVolumeCount = 0;
            if (!clientSide) {
                hasServerProjectileVolumes = projectileVolumeCount > 0;
            }
        }

        private void unindexLocked(Volume v) {
            setIndexedProjectilesLocked(v, false);
            if (!v.indexed) return;
            DimGrid g = grids.get(v.indexedDim);
            if (g != null) {
                g.remove(v);
                if (g.isEmpty()) {
                    grids.remove(v.indexedDim);
                }
            } else {
                v.indexed = false;
                v.indexedOversized = false;
            }
            if (indexedCount > 0) {
                indexedCount--;
                if (indexedCount == 0) {
                    publishSideFlag(clientSide, false);
                }
            }
        }

        private void reindexLocked(Volume v) {
            Pose p = v.pose;
            if (p == null || p.intangible || (!v.geom.hasSolid && !v.geom.hasNonSolid) || !p.computeWorldBounds(v.geom, v.worldBounds)) {
                unindexLocked(v);
                return;
            }
            setIndexedProjectilesLocked(v, p.hitProjectiles && v.geom.hasSolid);
            int ncx0 = toColumn(v.worldBounds[0]);
            int ncz0 = toColumn(v.worldBounds[2]);
            int ncx1 = toColumn(v.worldBounds[3]);
            int ncz1 = toColumn(v.worldBounds[5]);
            if (v.indexed && v.indexedDim == p.dim
                && v.cx0 == ncx0 && v.cz0 == ncz0 && v.cx1 == ncx1 && v.cz1 == ncz1) {
                return;
            }
            boolean wasIndexed = v.indexed;
            if (wasIndexed) {
                DimGrid oldG = grids.get(v.indexedDim);
                if (oldG != null) {
                    oldG.remove(v);
                    if (oldG.isEmpty() && v.indexedDim != p.dim) {
                        grids.remove(v.indexedDim);
                    }
                }
            }
            DimGrid g = grids.get(p.dim);
            if (g == null) {
                g = new DimGrid();
                grids.put(p.dim, g);
            }
            v.indexedDim = p.dim;
            g.insert(v, ncx0, ncz0, ncx1, ncz1);
            if (!wasIndexed) {
                indexedCount++;
                if (indexedCount == 1) {
                    publishSideFlag(clientSide, true);
                }
            }
        }

        private static int toColumn(double coord) {
            double clamped = Math.clamp(coord, -MAX_WORLD_XZ - 1024.0, MAX_WORLD_XZ + 1024.0);
            return ((int) Math.floor(clamped)) >> COLUMN_SHIFT;
        }

        private void queryLocked(
            int dim,
            double qx0, double qy0, double qz0,
            double qx1, double qy1, double qz1,
            ArrayList<Volume> out
        ) {
            out.clear();
            DimGrid g = grids.get(dim);
            if (g == null) return;
            int stamp = ++queryStamp;
            if (stamp == 0) {
                // Wrap-around safety: clear stamps once every 2^32 queries.
                for (Volume v : volumes.values()) v.lastStamp = 0;
                stamp = ++queryStamp;
            }
            int cx0 = toColumn(qx0);
            int cz0 = toColumn(qz0);
            int cx1 = toColumn(qx1);
            int cz1 = toColumn(qz1);
            long cells = (long) (cx1 - cx0 + 1) * (cz1 - cz0 + 1);
            if (cells <= 256L && cells > 0L) {
                for (int cx = cx0; cx <= cx1; cx++) {
                    for (int cz = cz0; cz <= cz1; cz++) {
                        ArrayList<Volume> list = g.columns.get(packColumnKey(cx, cz));
                        if (list == null) continue;
                        for (int i = 0; i < list.size(); i++) {
                            Volume v = list.get(i);
                            if (v.lastStamp == stamp) continue;
                            v.lastStamp = stamp;
                            if (overlaps(v.worldBounds, qx0, qy0, qz0, qx1, qy1, qz1)) {
                                out.add(v);
                            }
                        }
                    }
                }
            } else {
                for (Volume v : volumes.values()) {
                    if (!v.indexed || v.indexedDim != dim || v.lastStamp == stamp) continue;
                    v.lastStamp = stamp;
                    if (overlaps(v.worldBounds, qx0, qy0, qz0, qx1, qy1, qz1)) {
                        out.add(v);
                    }
                }
                return;
            }
            for (int i = 0; i < g.oversized.size(); i++) {
                Volume v = g.oversized.get(i);
                if (v.lastStamp == stamp) continue;
                v.lastStamp = stamp;
                if (overlaps(v.worldBounds, qx0, qy0, qz0, qx1, qy1, qz1)) {
                    out.add(v);
                }
            }
        }

        private static boolean overlaps(
            double[] wb, double qx0, double qy0, double qz0, double qx1, double qy1, double qz1
        ) {
            return wb[3] >= qx0 && wb[0] <= qx1
                && wb[4] >= qy0 && wb[1] <= qy1
                && wb[5] >= qz0 && wb[2] <= qz1;
        }

        /** Drops {@code entityId}'s last local-space step anchor without losing accumulated phase. */
        void clearStepAnchor(int entityId) {
            if (!hasStepTrackers) return;
            synchronized (lock) {
                StepTracker tr = stepTrackers.get(entityId);
                if (tr != null) {
                    tr.hasAnchor = false;
                }
            }
        }

        /**
         * Finds the supporting solid block under {@code (ex, ey, ez)} (preferring the foot center,
         * falling back to the inset XZ footprint when hanging slightly over an edge).
         */
        SupportHit findSupportingBlock(
            Entity entity, int dim,
            double ex, double ey, double ez,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ
        ) {
            MoveScratch s = MOVE_SCRATCH.get();
            double py0 = minY - STEP_PROBE_DOWN;
            double py1 = Math.min(maxY, minY + STAND_PROBE_UP);
            synchronized (lock) {
                if (indexedCount == 0) return null;
                queryLocked(dim, minX, py0, minZ, maxX, py1, maxZ, s.hits);
                if (s.hits.isEmpty()) return null;
                SupportHit hit = findSupportInHitsLocked(
                    entity, ex, ey, ez, ex - 1.0e-3, py0, ez - 1.0e-3, ex + 1.0e-3, py1, ez + 1.0e-3, s);
                if (hit == null) {
                    double inset = 1.0e-4;
                    double px0 = minX + inset, pz0 = minZ + inset, px1 = maxX - inset, pz1 = maxZ - inset;
                    if (px0 >= px1 || pz0 >= pz1) { px0 = minX; pz0 = minZ; px1 = maxX; pz1 = maxZ; }
                    hit = findSupportInHitsLocked(entity, ex, ey, ez, px0, py0, pz0, px1, py1, pz1, s);
                }
                s.hits.clear();
                return hit;
            }
        }

        private static SupportHit findSupportInHitsLocked(
            Entity entity,
            double ex, double ey, double ez,
            double px0, double py0, double pz0,
            double px1, double py1, double pz1,
            MoveScratch s
        ) {
            Volume bestVol = null;
            int bestSid = 0;
            double bestWorldTop = Double.NEGATIVE_INFINITY;
            double bestA = 0.0;
            double bestB = 0.0;
            double[] topOut = s.delta;
            for (int i = 0; i < s.hits.size(); i++) {
                Volume v = s.hits.get(i);
                Pose p = v.pose;
                VolumeGeometry geom = v.geom;
                if (p == null || p.intangible || !geom.hasSolid || p.isIgnoredEntity(entity)) continue;
                if (!p.toLocalBox(px0, py0, pz0, px1, py1, pz1, s.tryBox)) continue;
                int sid = geom.findSupportingState(s.tryBox, p.upAxis, p.upSign, topOut);
                if (sid == 0) continue;
                p.worldToLocal(ex, ey, ez, s.tmp);
                if (!Double.isFinite(s.tmp[0]) || !Double.isFinite(s.tmp[1]) || !Double.isFinite(s.tmp[2])) continue;
                double lx = s.tmp[0], ly = s.tmp[1], lz = s.tmp[2];
                double rawTop = topOut[0] * p.upSign;
                double tx = p.upAxis == 0 ? rawTop : lx;
                double ty = p.upAxis == 1 ? rawTop : ly;
                double tz = p.upAxis == 2 ? rawTop : lz;
                p.localToWorld(tx, ty, tz, s.orig);
                double worldTop = s.orig[1];
                if (bestVol == null
                    || worldTop > bestWorldTop + 1.0e-5
                    || (Math.abs(worldTop - bestWorldTop) <= 1.0e-5 && Long.compareUnsigned(v.key, bestVol.key) < 0)) {
                    bestVol = v;
                    bestSid = sid;
                    bestWorldTop = worldTop;
                    bestA = s.tmp[p.hAxisA];
                    bestB = s.tmp[p.hAxisB];
                }
            }
            if (bestVol == null) return null;
            return new SupportHit(bestVol.key, bestSid, bestA, bestB, bestVol.pose.scale);
        }

        /**
         * Advances {@code entityId}'s step accumulator using horizontal distance walked relative to
         * its supporting volume and returns the supporting {@code stateId} when a step sound should
         * play (matching vanilla {@code moveDist += dist * 0.6f}, {@code nextStep = (int) moveDist + 1}),
         * or {@code 0} otherwise.
         */
        int recordStepAndPickState(
            Entity entity, int entityId, int dim,
            double ex, double ey, double ez,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ
        ) {
            SupportHit hit = findSupportingBlock(entity, dim, ex, ey, ez, minX, minY, minZ, maxX, maxY, maxZ);
            if (hit == null) {
                clearStepAnchor(entityId);
                return 0;
            }
            synchronized (lock) {
                StepTracker tr = stepTrackers.get(entityId);
                if (tr == null) {
                    if (stepTrackers.size() >= MAX_STEP_TRACKERS) {
                        stepTrackers.clear();
                    }
                    tr = new StepTracker();
                    tr.volumeKey = hit.volumeKey;
                    tr.lastA = hit.localA;
                    tr.lastB = hit.localB;
                    tr.hasAnchor = true;
                    stepTrackers.put(entityId, tr);
                    hasStepTrackers = true;
                    return 0;
                }
                if (!tr.hasAnchor || tr.volumeKey != hit.volumeKey) {
                    tr.volumeKey = hit.volumeKey;
                    tr.lastA = hit.localA;
                    tr.lastB = hit.localB;
                    tr.hasAnchor = true;
                    return 0;
                }
                double dA = (hit.localA - tr.lastA) * hit.scale;
                double dB = (hit.localB - tr.lastB) * hit.scale;
                tr.lastA = hit.localA;
                tr.lastB = hit.localB;
                double dist = Math.hypot(dA, dB);
                if (!Double.isFinite(dist) || dist <= 1.0e-6 || dist > STEP_MAX_DELTA) {
                    return 0;
                }
                tr.accum += (float) (dist * STEP_DIST_FACTOR);
                if (tr.accum > tr.nextStep) {
                    tr.nextStep = (float) ((int) tr.accum + 1);
                    return hit.stateId;
                }
                return 0;
            }
        }
        boolean isOnClimbable(Entity entity, int dim, double ex, double ey, double ez, ClimbablePredicate pred) {
            if (pred == null) return false;
            MoveScratch s = MOVE_SCRATCH.get();
            synchronized (lock) {
                if (indexedCount == 0) return false;
                queryLocked(dim, ex - EPS, ey - EPS, ez - EPS, ex + EPS, ey + EPS, ez + EPS, s.hits);
                boolean hit = false;
                for (int i = 0; i < s.hits.size(); i++) {
                    Volume v = s.hits.get(i);
                    Pose p = v.pose;
                    if (p == null || p.intangible || p.r11 < CLIMBABLE_MIN_UP_DOT || p.isIgnoredEntity(entity)) {
                        continue;
                    }
                    if (isClimbingOn(v.geom, p, ex, ey, ez, pred, s.tmp)) {
                        hit = true;
                        break;
                    }
                }
                s.hits.clear();
                return hit;
            }
        }

        boolean intersectsAny(
            Entity entity, int dim,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ
        ) {
            MoveScratch s = MOVE_SCRATCH.get();
            synchronized (lock) {
                if (indexedCount == 0) return false;
                queryLocked(dim, minX, minY, minZ, maxX, maxY, maxZ, s.hits);
                for (int i = 0; i < s.hits.size(); i++) {
                    Volume v = s.hits.get(i);
                    Pose p = v.pose;
                    if (p == null || p.intangible || p.isIgnoredEntity(entity)) continue;
                    if (p.toLocalBox(minX, minY, minZ, maxX, maxY, maxZ, s.box)
                        && v.geom.intersectsLocalBox(s.box)) {
                        s.hits.clear();
                        return true;
                    }
                }
                s.hits.clear();
                return false;
            }
        }

        Vec3 collideEntity(Entity entity, int dim, Vec3 requested, Vec3 vanillaResult) {
            AABB bb = entity.getBoundingBox();
            Vec3 preVel = entity.getDeltaMovement();
            double[] out = collideBox(
                entity, dim,
                bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ,
                requested.x, requested.y, requested.z,
                vanillaResult.x, vanillaResult.y, vanillaResult.z,
                entity.onGround(), entity.maxUpStep(),
                preVel.x, preVel.y, preVel.z);
            if (out == null) {
                return vanillaResult;
            }
            double rx = out[0];
            double ry = out[1];
            double rz = out[2];
            // If a rotated collider deflected X or Z outside the span vanilla already validated,
            // re-check against vanilla terrain and pull back along the clipped delta if needed so
            // neither terrain nor the rotated collider is penetrated.
            Level level = entity.level();
            if (level != null
                && (rx < Math.min(0.0, vanillaResult.x) - EPS || rx > Math.max(0.0, vanillaResult.x) + EPS
                    || ry > Math.max(0.0, vanillaResult.y) + EPS
                    || rz < Math.min(0.0, vanillaResult.z) - EPS || rz > Math.max(0.0, vanillaResult.z) + EPS)) {
                Vec3 tc = Entity.collideBoundingBox(entity, new Vec3(rx, ry, rz), bb, level, List.of());
                if (Math.abs(tc.x - rx) > EPS || Math.abs(tc.y - ry) > EPS || Math.abs(tc.z - rz) > EPS) {
                    boolean yClipped = Math.abs(tc.y - ry) > EPS;
                    double[] safe = scaleDeltaToAvoidOverlap(
                        entity, dim, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ,
                        tc.x, tc.y, tc.z, yClipped);
                    rx = safe[0];
                    ry = safe[1];
                    rz = safe[2];
                }
            }
            return new Vec3(rx, ry, rz);
        }

        private double[] scaleDeltaToAvoidOverlap(
            Entity entity, int dim,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double dx, double dy, double dz,
            boolean forceScaleY
        ) {
            MoveScratch s = MOVE_SCRATCH.get();
            double qx0 = minX + Math.min(0.0, dx) - 0.01;
            double qy0 = minY + Math.min(0.0, dy) - 0.01;
            double qz0 = minZ + Math.min(0.0, dz) - 0.01;
            double qx1 = maxX + Math.max(0.0, dx) + 0.01;
            double qy1 = maxY + Math.max(0.0, dy) + 0.01;
            double qz1 = maxZ + Math.max(0.0, dz) + 0.01;
            synchronized (lock) {
                if (indexedCount == 0) return new double[] { dx, dy, dz };
                queryLocked(dim, qx0, qy0, qz0, qx1, qy1, qz1, s.hits);
                double[] res = pullBackDeltaLocked(
                    entity, 0L, minX, minY, minZ, maxX, maxY, maxZ, dx, dy, dz, forceScaleY, s);
                s.hits.clear();
                return res;
            }
        }

        /**
         * Pure-math collision entry point (also exercised directly by {@code Mc264BlockSceneTest}).
         * Returns {@code null} when no volume modified the displacement or supported the box;
         * otherwise returns {@code [dx, dy, dz, wallBlocked, supportedByFloor, projVx, projVz]}.
         */
        double[] collideBox(
            Entity entity, int dim,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double reqX, double reqY, double reqZ,
            double curX, double curY, double curZ,
            boolean onGround, float maxUpStep,
            double preVx, double preVy, double preVz
        ) {
            return collideBoxInternal(
                entity, dim, 0L, true,
                minX, minY, minZ, maxX, maxY, maxZ,
                reqX, reqY, reqZ, curX, curY, curZ,
                onGround, maxUpStep, preVx, preVy, preVz);
        }

        /**
         * Same as {@link #collideBox}, excluding {@code excludeKey} (when non-zero) and without
         * overwriting {@link MoveScratch}'s pending {@link #onAfterMove} result. Used to clip
         * carry and push-out displacements against other active volumes.
         */
        double[] collideBoxExcluding(
            Entity entity, int dim, long excludeKey,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double reqX, double reqY, double reqZ,
            double curX, double curY, double curZ,
            boolean onGround, float maxUpStep,
            double preVx, double preVy, double preVz
        ) {
            return collideBoxInternal(
                entity, dim, excludeKey, false,
                minX, minY, minZ, maxX, maxY, maxZ,
                reqX, reqY, reqZ, curX, curY, curZ,
                onGround, maxUpStep, preVx, preVy, preVz);
        }

        private double[] collideBoxInternal(
            Entity entity, int dim, long excludeKey, boolean recordScratch,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double reqX, double reqY, double reqZ,
            double curX, double curY, double curZ,
            boolean onGround, float maxUpStep,
            double preVx, double preVy, double preVz
        ) {
            MoveScratch s = MOVE_SCRATCH.get();
            if (recordScratch) {
                s.clearResult();
            }
            double stepPad = Math.max(0.0, maxUpStep);
            double qx0 = minX + Math.min(0.0, curX) - 0.01;
            double qy0 = minY + Math.min(0.0, curY) - 0.01;
            double qz0 = minZ + Math.min(0.0, curZ) - 0.01;
            double qx1 = maxX + Math.max(0.0, curX) + 0.01;
            double qy1 = maxY + Math.max(0.0, curY) + stepPad + 0.01;
            double qz1 = maxZ + Math.max(0.0, curZ) + 0.01;

            final double vanX = curX;
            final double vanY = curY;
            final double vanZ = curZ;
            boolean vanillaBlockedX = Math.abs(reqX - vanX) >= 1.0e-5;
            boolean vanillaBlockedZ = Math.abs(reqZ - vanZ) >= 1.0e-5;
            boolean blockNegX = reqX < vanX - EPS && vanX <= 0.0;
            boolean blockPosX = reqX > vanX + EPS && vanX >= 0.0;
            boolean blockNegY = reqY < vanY - EPS && vanY <= 0.0;
            boolean blockPosY = reqY > vanY + EPS && vanY >= 0.0;
            boolean blockNegZ = reqZ < vanZ - EPS && vanZ <= 0.0;
            boolean blockPosZ = reqZ > vanZ + EPS && vanZ >= 0.0;
            boolean changed = false;
            boolean wallBlocked = false;
            boolean supported = false;
            long supportKey = 0L;
            boolean preClippedDown = false;
            double pvx = preVx;
            double pvy = preVy;
            double pvz = preVz;

            synchronized (lock) {
                if (indexedCount == 0) return null;
                queryLocked(dim, qx0, qy0, qz0, qx1, qy1, qz1, s.hits);
                if (s.hits.isEmpty()) return null;

                int hitCount = s.hits.size();
                if (hitCount > 1) {
                    // Deterministic order independent of insertion/bucket order.
                    if (hitCount == 2) {
                        if (Long.compareUnsigned(s.hits.get(0).key, s.hits.get(1).key) > 0) {
                            Volume tmpV = s.hits.get(0);
                            s.hits.set(0, s.hits.get(1));
                            s.hits.set(1, tmpV);
                        }
                    } else {
                        s.hits.sort((a, b) -> Long.compareUnsigned(a.key, b.key));
                    }
                    // #2189: resolve world-vertical Y across all upright volumes before horizontal
                    // XZ so walking across a flush multi-volume seam never lets an adjacent
                    // section see unclipped downward gravity and block horizontal travel.
                    if (Math.abs(curY) >= EPS) {
                        for (int i = 0; i < hitCount; i++) {
                            Volume v = s.hits.get(i);
                            if (excludeKey != 0L && v.key == excludeKey) continue;
                            Pose p = v.pose;
                            VolumeGeometry geom = v.geom;
                            if (p == null || p.intangible || !geom.hasSolid || !p.isVerticalUp() || p.isIgnoredEntity(entity)) {
                                continue;
                            }
                            if (!p.toLocalBox(minX, minY, minZ, maxX, maxY, maxZ, s.box)) {
                                continue;
                            }
                            double localDy = curY * p.upSign * p.invScale;
                            if (!Double.isFinite(localDy)) continue;
                            double rUp = geom.collideAxis(p.upAxis, s.box, localDy);
                            if (Math.abs(rUp - localDy) > EPS) {
                                double newY = rUp * p.upSign * p.scale;
                                if (Double.isFinite(newY)) {
                                    if (curY < 0.0) {
                                        supported = true;
                                        supportKey = v.key;
                                        preClippedDown = true;
                                    }
                                    curY = newY;
                                    changed = true;
                                    if (Math.abs(curY) < EPS) {
                                        curY = 0.0;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }

                for (int i = 0; i < hitCount; i++) {
                    Volume v = s.hits.get(i);
                    if (excludeKey != 0L && v.key == excludeKey) {
                        continue;
                    }
                    Pose p = v.pose;
                    VolumeGeometry geom = v.geom;
                    if (p == null || p.intangible || !geom.hasSolid || p.isIgnoredEntity(entity)) {
                        continue;
                    }
                    if (!p.toLocalBox(minX, minY, minZ, maxX, maxY, maxZ, s.box)) {
                        continue;
                    }
                    p.worldVecToLocal(curX, curY, curZ, s.orig);
                    if (!Double.isFinite(s.orig[0]) || !Double.isFinite(s.orig[1]) || !Double.isFinite(s.orig[2])) {
                        continue;
                    }
                    int up = p.upAxis;
                    int upSign = p.upSign;
                    int hA = p.hAxisA;
                    int hB = p.hAxisB;

                    System.arraycopy(s.box, 0, s.tryBox, 0, 6);
                    double rUp = geom.collideAxis(up, s.tryBox, s.orig[up]);
                    s.tryBox[up] += rUp;
                    s.tryBox[3 + up] += rUp;

                    boolean blockedUp = Math.abs(rUp - s.orig[up]) > EPS;
                    boolean hitFloor = blockedUp && (s.orig[up] * upSign < 0.0);
                    double wantA = s.orig[hA];
                    double wantB = s.orig[hB];
                    boolean slopeAdjusted = false;
                    double slopeY = curY;
                    // #2275: on walkable tilted floors (up to 45 deg), resolve the blocked floor
                    // penetration vertically along world +Y instead of along the tilted normal so
                    // gravity does not slide a standing entity downhill and walking keeps world XZ
                    // unchanged (preventing vanilla Entity.move from zeroing XZ velocity as a wall).
                    // Recompute local tangent travel and sweep it through collideAxis below so walls
                    // and low ceilings on the tilted volume cannot be tunneled.
                    if (hitFloor && !p.isVerticalUp()) {
                        double ny = p.upWorldY();
                        if (ny >= WALKABLE_SLOPE_MIN_UP_DOT - 1.0e-9) {
                            double dUpWorld = (rUp - s.orig[up]) * upSign * p.scale;
                            double candY = curY + dUpWorld / ny;
                            if (dUpWorld > 0.0 && Double.isFinite(candY)) {
                                p.worldVecToLocal(curX, candY, curZ, s.tmp);
                                if (Double.isFinite(s.tmp[hA]) && Double.isFinite(s.tmp[hB])) {
                                    wantA = s.tmp[hA];
                                    wantB = s.tmp[hB];
                                    slopeY = candY;
                                    slopeAdjusted = true;
                                }
                            }
                        }
                    }

                    double rA;
                    double rB;
                    if (Math.abs(wantA) < Math.abs(wantB)) {
                        rB = geom.collideAxis(hB, s.tryBox, wantB);
                        s.tryBox[hB] += rB;
                        s.tryBox[3 + hB] += rB;
                        rA = geom.collideAxis(hA, s.tryBox, wantA);
                    } else {
                        rA = geom.collideAxis(hA, s.tryBox, wantA);
                        s.tryBox[hA] += rA;
                        s.tryBox[3 + hA] += rA;
                        rB = geom.collideAxis(hB, s.tryBox, wantB);
                    }

                    boolean blockedA = Math.abs(rA - wantA) > EPS;
                    boolean blockedB = Math.abs(rB - wantB) > EPS;
                    boolean stepped = false;

                    double localMaxStep = stepPad * p.invScale;
                    if (localMaxStep > 0.0 && (hitFloor || onGround || supported) && (blockedA || blockedB)) {
                        System.arraycopy(s.box, 0, s.baseBox, 0, 6);
                        if (hitFloor || (preClippedDown && p.isVerticalUp())) {
                            s.baseBox[up] += rUp;
                            s.baseBox[3 + up] += rUp;
                        }
                        int cn = geom.collectStepHeights(
                            s.baseBox, up, upSign, hA, hB, wantA, wantB, localMaxStep, s.stepCandidates);
                        double bestHorizSq = rA * rA + rB * rB;
                        for (int ci = 0; ci < cn; ci++) {
                            double sh = s.stepCandidates[ci];
                            System.arraycopy(s.baseBox, 0, s.tryBox, 0, 6);
                            double actualUp = geom.collideAxis(up, s.tryBox, upSign * sh);
                            if (Math.abs(actualUp) < sh - 1.0e-6) {
                                break;
                            }
                            s.tryBox[up] += actualUp;
                            s.tryBox[3 + up] += actualUp;
                            double sA;
                            double sB;
                            if (Math.abs(wantA) < Math.abs(wantB)) {
                                sB = geom.collideAxis(hB, s.tryBox, wantB);
                                s.tryBox[hB] += sB;
                                s.tryBox[3 + hB] += sB;
                                sA = geom.collideAxis(hA, s.tryBox, wantA);
                            } else {
                                sA = geom.collideAxis(hA, s.tryBox, wantA);
                                s.tryBox[hA] += sA;
                                s.tryBox[3 + hA] += sA;
                                sB = geom.collideAxis(hB, s.tryBox, wantB);
                            }
                            if (sA * sA + sB * sB > bestHorizSq + 1.0e-12) {
                                rUp = (hitFloor ? rUp : 0.0) + actualUp;
                                rA = sA;
                                rB = sB;
                                blockedA = Math.abs(rA - wantA) > EPS;
                                blockedB = Math.abs(rB - wantB) > EPS;
                                blockedUp = true;
                                stepped = true;
                                break;
                            }
                        }
                    }

                    if (blockedUp || blockedA || blockedB || stepped) {
                        if (slopeAdjusted && !blockedA && !blockedB && !stepped) {
                            curY = slopeY;
                            changed = true;
                        } else {
                            s.delta[up] = rUp;
                            s.delta[hA] = rA;
                            s.delta[hB] = rB;
                            p.localVecToWorld(s.delta[0], s.delta[1], s.delta[2], s.tmp);
                            if (Double.isFinite(s.tmp[0]) && Double.isFinite(s.tmp[1]) && Double.isFinite(s.tmp[2])) {
                                curX = s.tmp[0];
                                curY = s.tmp[1];
                                curZ = s.tmp[2];
                                changed = true;
                            }
                        }
                        if (hitFloor || stepped) {
                            supported = true;
                            supportKey = v.key;
                        }
                        if (blockedA || blockedB) {
                            wallBlocked = true;
                            p.worldVecToLocal(pvx, pvy, pvz, s.velLocal);
                            if (blockedA) s.velLocal[hA] = 0.0;
                            if (blockedB) s.velLocal[hB] = 0.0;
                            if (hitFloor && s.velLocal[up] * upSign < 0.0) s.velLocal[up] = 0.0;
                            p.localVecToWorld(s.velLocal[0], s.velLocal[1], s.velLocal[2], s.tmp);
                            if (Double.isFinite(s.tmp[0]) && Double.isFinite(s.tmp[1]) && Double.isFinite(s.tmp[2])) {
                                pvx = s.tmp[0];
                                pvy = s.tmp[1];
                                pvz = s.tmp[2];
                            }
                        }
                    }
                }
                // #2192: never let a rotated-collider slide reintroduce displacement into an axis
                // half-space already blocked by vanilla terrain; if clamping pushes back into a
                // collider (a wedge), pull back along the clamped delta so both solids hold.
                if (changed) {
                    boolean clamped = false;
                    boolean yClamped = false;
                    if (blockNegX && curX < vanX) { curX = vanX; clamped = true; }
                    if (blockPosX && curX > vanX) { curX = vanX; clamped = true; }
                    if (blockNegY && curY < vanY) { curY = vanY; clamped = true; yClamped = true; }
                    if (blockPosY && curY > vanY) { curY = vanY; clamped = true; yClamped = true; }
                    if (blockNegZ && curZ < vanZ) { curZ = vanZ; clamped = true; }
                    if (blockPosZ && curZ > vanZ) { curZ = vanZ; clamped = true; }
                    if (clamped) {
                        double[] safe = pullBackDeltaLocked(
                            entity, excludeKey, minX, minY, minZ, maxX, maxY, maxZ,
                            curX, curY, curZ, yClamped, s);
                        curX = safe[0];
                        curY = safe[1];
                        curZ = safe[2];
                    }
                }
                s.hits.clear();
            }

            if (!changed && !supported) {
                return null;
            }
            if (wallBlocked) {
                if (vanillaBlockedX) pvx = 0.0;
                if (vanillaBlockedZ) pvz = 0.0;
            }
            if (recordScratch && entity != null && (wallBlocked || supported)) {
                s.entity = entity;
                s.wallBlocked = wallBlocked;
                s.supportedByFloor = supported;
                s.supportVolumeKey = supportKey;
                s.projVx = pvx;
                s.projVz = pvz;
            }
            return new double[] {
                curX, curY, curZ,
                wallBlocked ? 1.0 : 0.0,
                supported ? 1.0 : 0.0,
                pvx, pvz
            };
        }

        private static double[] pullBackDeltaLocked(
            Entity entity, long excludeKey,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double dx, double dy, double dz,
            boolean forceScaleY,
            MoveScratch s
        ) {
            if (!overlapsNewHitLocked(entity, excludeKey, minX, minY, minZ, maxX, maxY, maxZ, dx, dy, dz, s)) {
                return new double[] { dx, dy, dz };
            }
            boolean scaleY = forceScaleY
                || overlapsNewHitLocked(entity, excludeKey, minX, minY, minZ, maxX, maxY, maxZ, 0.0, dy, 0.0, s);
            double lo = 0.0;
            double hi = 1.0;
            for (int iter = 0; iter < 32; iter++) {
                double mid = 0.5 * (lo + hi);
                double ty = scaleY ? dy * mid : dy;
                if (overlapsNewHitLocked(entity, excludeKey, minX, minY, minZ, maxX, maxY, maxZ, dx * mid, ty, dz * mid, s)) {
                    hi = mid;
                } else {
                    lo = mid;
                }
            }
            return new double[] { dx * lo, scaleY ? dy * lo : dy, dz * lo };
        }

        private static boolean overlapsNewHitLocked(
            Entity entity, long excludeKey,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double dx, double dy, double dz,
            MoveScratch s
        ) {
            for (int i = 0; i < s.hits.size(); i++) {
                Volume v = s.hits.get(i);
                if (excludeKey != 0L && v.key == excludeKey) continue;
                Pose p = v.pose;
                VolumeGeometry geom = v.geom;
                if (p == null || p.intangible || !geom.hasSolid || p.isIgnoredEntity(entity)) continue;
                if (!p.toLocalBox(minX + dx, minY + dy, minZ + dz, maxX + dx, maxY + dy, maxZ + dz, s.tryBox)) continue;
                if (!geom.intersectsLocalBox(s.tryBox)) continue;
                // Ignore volumes the entity already overlapped before this move.
                if (p.toLocalBox(minX, minY, minZ, maxX, maxY, maxZ, s.baseBox) && geom.intersectsLocalBox(s.baseBox)) {
                    continue;
                }
                return true;
            }
            return false;
        }

        /**
         * Read-only nearest-hit raycast against all posed, tangible volumes in {@code dim}.
         * Pass {@code filterSlot < 0} for cross-slot queries, or a non-negative mod slot for
         * {@link ServerPolicyCodec#BLOCK_COLLIDER_RAY_OWN_SLOT_ONLY}.
         */
        RayHit raycast(
            int dim, int filterSlot,
            double ox, double oy, double oz,
            double dx, double dy, double dz,
            double maxDist
        ) {
            return raycast(dim, filterSlot, ox, oy, oz, dx, dy, dz, maxDist, false);
        }

        RayHit raycast(
            int dim, int filterSlot,
            double ox, double oy, double oz,
            double dx, double dy, double dz,
            double maxDist, boolean projectilesOnly
        ) {
            if (!Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)
                || !Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)
                || !Double.isFinite(maxDist) || maxDist <= 0.0
                || maxDist > ServerPolicyCodec.BLOCK_COLLIDER_RAYCAST_MAX_DIST) {
                return null;
            }
            double lenSq = dx * dx + dy * dy + dz * dz;
            if (!Double.isFinite(lenSq) || lenSq <= 0.0) return null;
            double invLen = 1.0 / Math.sqrt(lenSq);
            double ndx = dx * invLen;
            double ndy = dy * invLen;
            double ndz = dz * invLen;

            double ex = ox + ndx * maxDist;
            double ey = oy + ndy * maxDist;
            double ez = oz + ndz * maxDist;
            double qx0 = Math.min(ox, ex) - 1.0e-6;
            double qy0 = Math.min(oy, ey) - 1.0e-6;
            double qz0 = Math.min(oz, ez) - 1.0e-6;
            double qx1 = Math.max(ox, ex) + 1.0e-6;
            double qy1 = Math.max(oy, ey) + 1.0e-6;
            double qz1 = Math.max(oz, ez) + 1.0e-6;

            MoveScratch s = MOVE_SCRATCH.get();
            ArrayList<Volume> cands = s.hits;
            double[] lo = s.tmp;
            double[] ld = s.delta;
            double[] slab = s.orig; // [tNear, tFar, face]
            RayHit best = null;
            synchronized (lock) {
                if (indexedCount == 0) return null;
                queryLocked(dim, qx0, qy0, qz0, qx1, qy1, qz1, cands);
                int n = cands.size();
                for (int i = 0; i < n; i++) {
                    Volume v = cands.get(i);
                    if (filterSlot >= 0 && v.slot != filterSlot) continue;
                    Pose pose = v.pose;
                    VolumeGeometry geom = v.geom;
                    if (pose == null || pose.intangible || (projectilesOnly && !pose.hitProjectiles) || pose.dim != dim || geom == null || !geom.hasSolid) {
                        continue;
                    }
                    double curMax = best != null ? best.dist : maxDist;
                    double[] wb = v.worldBounds;
                    if (!raySlab(ox, oy, oz, ndx, ndy, ndz, wb[0], wb[1], wb[2], wb[3], wb[4], wb[5], curMax, slab)) {
                        continue;
                    }
                    pose.worldToLocal(ox, oy, oz, lo);
                    pose.worldVecToLocal(ndx, ndy, ndz, ld);
                    if (!raySlab(lo[0], lo[1], lo[2], ld[0], ld[1], ld[2],
                        geom.minX, geom.minY, geom.minZ, geom.maxX, geom.maxY, geom.maxZ, curMax, slab)) {
                        continue;
                    }
                    best = raycastVolume(v.slot, v.id, pose, geom, ox, oy, oz, ndx, ndy, ndz,
                        lo[0], lo[1], lo[2], ld[0], ld[1], ld[2],
                        Math.max(0.0, slab[0]), Math.min(curMax, slab[1]), maxDist, slab, best);
                }
                cands.clear();
            }
            return best;
        }
    }

    private static final double RAY_TIE_EPS = 1.0e-12;

    /** Immutable result of {@link ColliderWorld#raycast}. */
    record RayHit(
        int ownerSlot, int volumeId,
        int localX, int localY, int localZ,
        int stateId, int localFace, int flags,
        double dist,
        double hitX, double hitY, double hitZ,
        double normalX, double normalY, double normalZ
    ) {}

    /**
     * Exact slab intersection respecting the {@code tFar <= 0.0} exit-face rule (#2165) so
     * reflected rays starting on a face and pointing outward do not self-hit.
     * Writes {@code [tNear, tFar, face]} into {@code out3}.
     */
    private static boolean raySlab(
        double ox, double oy, double oz,
        double dx, double dy, double dz,
        double x0, double y0, double z0,
        double x1, double y1, double z1,
        double maxT, double[] out3
    ) {
        double tNear = Double.NEGATIVE_INFINITY;
        double tFar = Double.POSITIVE_INFINITY;
        int face = 1; // FACE_UP
        if (dx == 0.0) {
            if (ox < x0 || ox > x1) return false;
        } else {
            double inv = 1.0 / dx;
            double t1 = (x0 - ox) * inv;
            double t2 = (x1 - ox) * inv;
            int f = 4; // FACE_WEST
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; f = 5; } // FACE_EAST
            if (t1 > tNear) { tNear = t1; face = f; }
            if (t2 < tFar) tFar = t2;
            if (tNear > tFar || tFar <= 0.0) return false;
        }
        if (dy == 0.0) {
            if (oy < y0 || oy > y1) return false;
        } else {
            double inv = 1.0 / dy;
            double t1 = (y0 - oy) * inv;
            double t2 = (y1 - oy) * inv;
            int f = 0; // FACE_DOWN
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; f = 1; } // FACE_UP
            if (t1 > tNear) { tNear = t1; face = f; }
            if (t2 < tFar) tFar = t2;
            if (tNear > tFar || tFar <= 0.0) return false;
        }
        if (dz == 0.0) {
            if (oz < z0 || oz > z1) return false;
        } else {
            double inv = 1.0 / dz;
            double t1 = (z0 - oz) * inv;
            double t2 = (z1 - oz) * inv;
            int f = 2; // FACE_NORTH
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; f = 3; } // FACE_SOUTH
            if (t1 > tNear) { tNear = t1; face = f; }
            if (t2 < tFar) tFar = t2;
            if (tNear > tFar || tFar <= 0.0) return false;
        }
        if (tNear < 0.0 && tFar <= RAY_TIE_EPS) return false;
        double tHit = tNear < 0.0 ? 0.0 : tNear;
        if (tHit > maxT + RAY_TIE_EPS) return false;
        out3[0] = tNear;
        out3[1] = tFar;
        out3[2] = face;
        return true;
    }

    private static boolean isBetterRayHit(RayHit best, double t, int slot, int vid, int lx, int ly, int lz, int face) {
        if (best == null) return true;
        if (t < best.dist - RAY_TIE_EPS) return true;
        if (t > best.dist + RAY_TIE_EPS) return false;
        int c = Integer.compareUnsigned(slot, best.ownerSlot);
        if (c != 0) return c < 0;
        c = Integer.compareUnsigned(vid, best.volumeId);
        if (c != 0) return c < 0;
        if (lx != best.localX) return lx < best.localX;
        if (ly != best.localY) return ly < best.localY;
        if (lz != best.localZ) return lz < best.localZ;
        return face < best.localFace;
    }

    private static RayHit makeRayHit(
        int slot, int vid, Pose pose, int lx, int ly, int lz, int sid, int face, boolean inside,
        double t, double ox, double oy, double oz, double ndx, double ndy, double ndz
    ) {
        double nx, ny, nz;
        switch (face) {
            case 0 -> { nx = -pose.r01; ny = -pose.r11; nz = -pose.r21; }
            case 1 -> { nx = pose.r01;  ny = pose.r11;  nz = pose.r21; }
            case 2 -> { nx = -pose.r02; ny = -pose.r12; nz = -pose.r22; }
            case 3 -> { nx = pose.r02;  ny = pose.r12;  nz = pose.r22; }
            case 4 -> { nx = -pose.r00; ny = -pose.r10; nz = -pose.r20; }
            default -> { nx = pose.r00; ny = pose.r10;  nz = pose.r20; }
        }
        return new RayHit(
            slot, vid, lx, ly, lz, sid, face,
            inside ? ServerPolicyCodec.BLOCK_COLLIDER_HIT_INSIDE : 0,
            t, ox + ndx * t, oy + ndy * t, oz + ndz * t, nx, ny, nz
        );
    }

    private static RayHit raycastCell(
        int slot, int vid, Pose pose, int lx, int ly, int lz, int sid, double[] boxes,
        double ox, double oy, double oz, double ndx, double ndy, double ndz,
        double lox, double loy, double loz, double ldx, double ldy, double ldz,
        double maxDist, double[] slab, RayHit best
    ) {
        if (boxes == null || boxes.length == 0) return best;
        for (int o = 0; o < boxes.length; o += 6) {
            double curMax = best != null ? best.dist : maxDist;
            double x0 = lx + boxes[o];
            double y0 = ly + boxes[o + 1];
            double z0 = lz + boxes[o + 2];
            double x1 = lx + boxes[o + 3];
            double y1 = ly + boxes[o + 4];
            double z1 = lz + boxes[o + 5];
            if (!raySlab(lox, loy, loz, ldx, ldy, ldz, x0, y0, z0, x1, y1, z1, curMax, slab)) {
                continue;
            }
            boolean inside = slab[0] < 0.0;
            if (inside && !(lox > x0 && lox < x1 && loy > y0 && loy < y1 && loz > z0 && loz < z1)) {
                // Parallel tangent ray starting on a boundary face/edge never enters the box (#2669).
                continue;
            }
            double t = inside ? 0.0 : slab[0];
            int face = (int) slab[2];
            if (t <= maxDist && isBetterRayHit(best, t, slot, vid, lx, ly, lz, face)) {
                best = makeRayHit(slot, vid, pose, lx, ly, lz, sid, face, inside, t, ox, oy, oz, ndx, ndy, ndz);
            }
        }
        return best;
    }

    private static RayHit raycastVolume(
        int slot, int vid, Pose pose, VolumeGeometry geom,
        double ox, double oy, double oz, double ndx, double ndy, double ndz,
        double lox, double loy, double loz, double ldx, double ldy, double ldz,
        double seg0, double seg1, double maxDist, double[] slab, RayHit best
    ) {
        double pad = Math.max(
            Math.max(geom.overNegX, geom.overPosX),
            Math.max(Math.max(geom.overNegY, geom.overPosY), Math.max(geom.overNegZ, geom.overPosZ)));
        int ipad = (int) Math.ceil(pad) + 1;
        double sx0 = lox + ldx * seg0, sx1 = lox + ldx * seg1;
        double sy0 = loy + ldy * seg0, sy1 = loy + ldy * seg1;
        double sz0 = loz + ldz * seg0, sz1 = loz + ldz * seg1;
        int x0 = Math.clamp((long) Math.floor(Math.min(sx0, sx1)) - ipad, geom.bMinX, geom.bMaxX);
        int x1 = Math.clamp((long) Math.floor(Math.max(sx0, sx1)) + ipad, geom.bMinX, geom.bMaxX);
        int y0 = Math.clamp((long) Math.floor(Math.min(sy0, sy1)) - ipad, geom.bMinY, geom.bMaxY);
        int y1 = Math.clamp((long) Math.floor(Math.max(sy0, sy1)) + ipad, geom.bMinY, geom.bMaxY);
        int z0 = Math.clamp((long) Math.floor(Math.min(sz0, sz1)) - ipad, geom.bMinZ, geom.bMaxZ);
        int z1 = Math.clamp((long) Math.floor(Math.max(sz0, sz1)) + ipad, geom.bMinZ, geom.bMaxZ);
        if (x0 > x1 || y0 > y1 || z0 > z1) return best;
        int sx0i = x0 >> 4, sx1i = x1 >> 4;
        int sy0i = y0 >> 4, sy1i = y1 >> 4;
        int sz0i = z0 >> 4, sz1i = z1 >> 4;
        long secSpan = safeMul3((long) sx1i - sx0i + 1L, (long) sy1i - sy0i + 1L, (long) sz1i - sz0i + 1L);
        if (secSpan <= geom.sections.size()) {
            for (int sy = sy0i; sy <= sy1i; sy++) {
                for (int sz = sz0i; sz <= sz1i; sz++) {
                    for (int sx = sx0i; sx <= sx1i; sx++) {
                        ColliderSection sec = geom.sections.get(packSectionKey(sx, sy, sz));
                        if (sec != null) {
                            best = raycastSection(slot, vid, pose, geom, sec, sx, sy, sz, x0, y0, z0, x1, y1, z1,
                                ox, oy, oz, ndx, ndy, ndz, lox, loy, loz, ldx, ldy, ldz, maxDist, slab, best);
                        }
                    }
                }
            }
        } else {
            ObjectIterator<Long2ObjectMap.Entry<ColliderSection>> it = geom.sections.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                Long2ObjectMap.Entry<ColliderSection> e = it.next();
                long sk = e.getLongKey();
                int sx = unpackSectionX(sk), sy = unpackSectionY(sk), sz = unpackSectionZ(sk);
                if (sx < sx0i || sx > sx1i || sy < sy0i || sy > sy1i || sz < sz0i || sz > sz1i) continue;
                best = raycastSection(slot, vid, pose, geom, e.getValue(), sx, sy, sz, x0, y0, z0, x1, y1, z1,
                    ox, oy, oz, ndx, ndy, ndz, lox, loy, loz, ldx, ldy, ldz, maxDist, slab, best);
            }
        }
        return best;
    }

    private static RayHit raycastSection(
        int slot, int vid, Pose pose, VolumeGeometry geom, ColliderSection sec,
        int sx, int sy, int sz, int x0, int y0, int z0, int x1, int y1, int z1,
        double ox, double oy, double oz, double ndx, double ndy, double ndz,
        double lox, double loy, double loz, double ldx, double ldy, double ldz,
        double maxDist, double[] slab, RayHit best
    ) {
        if (!sec.hasSolid) return best;
        double curMax = best != null ? best.dist : maxDist;
        if (!raySlab(lox, loy, loz, ldx, ldy, ldz, sec.minX, sec.minY, sec.minZ, sec.maxX, sec.maxY, sec.maxZ, curMax, slab)) {
            return best;
        }
        int bsx = sx << 4, bsy = sy << 4, bsz = sz << 4;
        if (sec.isSparse()) {
            for (int si = 0, sn = sec.sparseCount(); si < sn; si++) {
                byte k = sec.sparseKindAt(si);
                if (k != ColliderSection.KIND_FULL_CUBE && k != ColliderSection.KIND_CUSTOM_SOLID) continue;
                int idx = sec.sparseIndexAt(si);
                int x = bsx + (idx & 15), z = bsz + ((idx >>> 4) & 15), y = bsy + (idx >>> 8);
                if (x < x0 || x > x1 || y < y0 || y > y1 || z < z0 || z > z1) continue;
                int sid = sec.sparseStateAt(si);
                double[] boxes = k == ColliderSection.KIND_FULL_CUBE ? FULL_BLOCK_BOXES : geom.shapes.get(sid);
                best = raycastCell(slot, vid, pose, x, y, z, sid, boxes,
                    ox, oy, oz, ndx, ndy, ndz, lox, loy, loz, ldx, ldy, ldz, maxDist, slab, best);
            }
            return best;
        }
        int lx0 = Math.max(x0, bsx) & 15, lx1 = Math.min(x1, bsx + 15) & 15;
        int ly0 = Math.max(y0, bsy) & 15, ly1 = Math.min(y1, bsy + 15) & 15;
        int lz0 = Math.max(z0, bsz) & 15, lz1 = Math.min(z1, bsz + 15) & 15;
        for (int ly = ly0; ly <= ly1; ly++) {
            int y = bsy + ly, yOff = ly << 8;
            for (int lz = lz0; lz <= lz1; lz++) {
                int z = bsz + lz, zOff = yOff | (lz << 4);
                for (int lx = lx0; lx <= lx1; lx++) {
                    int idx = zOff | lx;
                    byte k = sec.getKind(idx);
                    if (k == ColliderSection.KIND_FULL_CUBE) {
                        best = raycastCell(slot, vid, pose, bsx + lx, y, z, sec.getStateId(idx), FULL_BLOCK_BOXES,
                            ox, oy, oz, ndx, ndy, ndz, lox, loy, loz, ldx, ldy, ldz, maxDist, slab, best);
                    } else if (k == ColliderSection.KIND_CUSTOM_SOLID) {
                        int sid = sec.getStateId(idx);
                        best = raycastCell(slot, vid, pose, bsx + lx, y, z, sid, geom.shapes.get(sid),
                            ox, oy, oz, ndx, ndy, ndz, lox, loy, loz, ldx, ldy, ldz, maxDist, slab, best);
                    }
                }
            }
        }
        return best;
    }

    /** Encodes {@code hit} into {@code out[0..88)}, or writes {@code 1 B (0)} when {@code hit == null}. */
    static int encodeRayHit(RayHit hit, byte[] out) {
        if (hit == null || hit.localFace < 0 || hit.localFace > 5
            || !Double.isFinite(hit.dist) || hit.dist < 0.0
            || !Double.isFinite(hit.hitX) || !Double.isFinite(hit.hitY) || !Double.isFinite(hit.hitZ)
            || !Double.isFinite(hit.normalX) || !Double.isFinite(hit.normalY) || !Double.isFinite(hit.normalZ)) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        out[1] = (byte) hit.localFace;
        out[2] = 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, hit.flags & ServerPolicyCodec.BLOCK_COLLIDER_HIT_FLAGS_MASK);
        HostCallCodec.putLe32(out, 8, hit.ownerSlot);
        HostCallCodec.putLe32(out, 12, hit.volumeId);
        HostCallCodec.putLe32(out, 16, hit.localX);
        HostCallCodec.putLe32(out, 20, hit.localY);
        HostCallCodec.putLe32(out, 24, hit.localZ);
        HostCallCodec.putLe32(out, 28, hit.stateId);
        HostCallCodec.putLe64(out, 32, Double.doubleToRawLongBits(hit.dist));
        HostCallCodec.putLe64(out, 40, Double.doubleToRawLongBits(hit.hitX));
        HostCallCodec.putLe64(out, 48, Double.doubleToRawLongBits(hit.hitY));
        HostCallCodec.putLe64(out, 56, Double.doubleToRawLongBits(hit.hitZ));
        HostCallCodec.putLe64(out, 64, Double.doubleToRawLongBits(hit.normalX));
        HostCallCodec.putLe64(out, 72, Double.doubleToRawLongBits(hit.normalY));
        HostCallCodec.putLe64(out, 80, Double.doubleToRawLongBits(hit.normalZ));
        return ServerPolicyCodec.BLOCK_COLLIDER_RAY_RESP_BYTES;
    }

    /**
     * Common, read-only handler for {@link ServerPolicyCodec#SYNC_OP_RAYCAST_BLOCK_COLLIDERS}
     * ({@code 72 B -> 1 B miss (0) or 88 B hit}). Queries {@link #SERVER} on the server thread
     * and {@link #CLIENT} (for the active client dimension only) on the client thread.
     */
    static int hcRaycast(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.BLOCK_COLLIDER_RAY_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.BLOCK_COLLIDER_RAY_RESP_BYTES
            || out.length < ServerPolicyCodec.BLOCK_COLLIDER_RAY_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (HostCallCodec.getLe32(in, 4) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null) return 1;
        int callerSlot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 8);
        int flags = HostCallCodec.getLe32(in, 12);
        if ((flags & ~ServerPolicyCodec.BLOCK_COLLIDER_RAY_FLAGS_MASK) != 0) {
            return 1;
        }
        double ox = Double.longBitsToDouble(HostCallCodec.getLe64(in, 16));
        double oy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 24));
        double oz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 32));
        double dx = Double.longBitsToDouble(HostCallCodec.getLe64(in, 40));
        double dy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 48));
        double dz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 56));
        double maxDist = Double.longBitsToDouble(HostCallCodec.getLe64(in, 64));
        int filterSlot = (flags & ServerPolicyCodec.BLOCK_COLLIDER_RAY_OWN_SLOT_ONLY) != 0 ? callerSlot : -1;
        if (filterSlot < 0 && (flags & ServerPolicyCodec.BLOCK_COLLIDER_RAY_OWN_SLOT_ONLY) != 0) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            if (ad.isServerStoppingOrStopped() || !srv.isRunning() || srv.isStopped() || !hasServerVolumes) {
                return 1;
            }
            return encodeRayHit(SERVER.raycast(dim, filterSlot, ox, oy, oz, dx, dy, dz, maxDist), out);
        }
        com.marrow.hostcore.HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !hasClientVolumes) {
            return 1;
        }
        long clientDim = ad.clientLevelDimOnThread();
        if (clientDim == Long.MIN_VALUE || (int) clientDim != dim) {
            return 1;
        }
        return encodeRayHit(CLIENT.raycast(dim, filterSlot, ox, oy, oz, dx, dy, dz, maxDist), out);
    }

    /**
     * {@link BlockHitResult} subclass returned when a server-side projectile hits a posed block
     * volume with {@link ServerPolicyCodec#COLLIDER_POSE_HIT_PROJECTILES} (#2196).
     */
    public static final class ColliderBlockHitResult extends BlockHitResult {
        final RayHit rayHit;

        ColliderBlockHitResult(Vec3 location, Direction direction, BlockPos blockPos, boolean inside, RayHit rayHit) {
            super(location, direction, blockPos, inside);
            this.rayHit = rayHit;
        }
    }

    /** Returns {@code true} when at least one server-side tangible volume has {@code COLLIDER_POSE_HIT_PROJECTILES}. */
    public static boolean hasServerProjectileVolumes() {
        return hasServerProjectileVolumes;
    }

    /** Maps a world-space outward unit normal to its nearest cardinal {@link Direction} without allocation. */
    static Direction directionFromNormal(double nx, double ny, double nz) {
        double ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
        if (ay >= ax && ay >= az) return ny >= 0.0 ? Direction.UP : Direction.DOWN;
        if (ax >= az) return nx >= 0.0 ? Direction.EAST : Direction.WEST;
        return nz >= 0.0 ? Direction.SOUTH : Direction.NORTH;
    }

    /**
     * Pure helper: returns a {@link RayHit} against projectile-enabled volumes in {@code world}
     * strictly closer than {@code vanillaHitDist} (pass {@code Double.POSITIVE_INFINITY} on a miss),
     * or {@code null} when vanilla terrain/border wins or nothing was hit.
     */
    static RayHit findCloserProjectileHit(
        ColliderWorld world, int dim,
        double fx, double fy, double fz,
        double tx, double ty, double tz,
        double vanillaHitDist
    ) {
        if (world == null) return null;
        double dx = tx - fx, dy = ty - fy, dz = tz - fz;
        double segLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (!Double.isFinite(segLen) || segLen <= 0.0) return null;
        double limit = Math.min(segLen, ServerPolicyCodec.BLOCK_COLLIDER_RAYCAST_MAX_DIST);
        if (Double.isFinite(vanillaHitDist)) {
            if (vanillaHitDist <= 0.0) return null;
            limit = Math.min(limit, vanillaHitDist);
        }
        RayHit hit = world.raycast(dim, -1, fx, fy, fz, dx, dy, dz, limit, true);
        if (hit == null) return null;
        if (Double.isFinite(vanillaHitDist) && hit.dist() >= vanillaHitDist - 1.0e-9) {
            return null;
        }
        return hit;
    }

    /**
     * Redirect hook for {@code Level.clipIncludingBorder(ClipContext)} in
     * {@code ProjectileUtil.getHitResult} and {@code AbstractArrow.tick}. Single volatile read fast
     * path when no server volume opts into {@link ServerPolicyCodec#COLLIDER_POSE_HIT_PROJECTILES}.
     */
    public static BlockHitResult clipProjectileIncludingBorder(Level level, ClipContext ctx, Entity entity) {
        BlockHitResult vanilla = level.clipIncludingBorder(ctx);
        if (!hasServerProjectileVolumes || level.isClientSide() || ctx == null || !(entity instanceof Projectile)) {
            return vanilla;
        }
        Vec3 from = ctx.getFrom();
        Vec3 to = ctx.getTo();
        if (from == null || to == null) return vanilla;
        double vanillaDist = Double.POSITIVE_INFINITY;
        if (vanilla != null && vanilla.getType() != HitResult.Type.MISS && vanilla.getLocation() != null) {
            vanillaDist = from.distanceTo(vanilla.getLocation());
        }
        RayHit hit = findCloserProjectileHit(
            SERVER, fastDimId(level), from.x, from.y, from.z, to.x, to.y, to.z, vanillaDist
        );
        if (hit == null) return vanilla;
        Vec3 loc = new Vec3(hit.hitX(), hit.hitY(), hit.hitZ());
        Direction dir = directionFromNormal(hit.normalX(), hit.normalY(), hit.normalZ());
        BlockPos bp = BlockPos.containing(hit.hitX(), hit.hitY(), hit.hitZ());
        boolean inside = (hit.flags() & ServerPolicyCodec.BLOCK_COLLIDER_HIT_INSIDE) != 0;
        return new ColliderBlockHitResult(loc, dir, bp, inside, hit);
    }

    /**
     * Redirect hook for {@code Level.getBlockState(BlockPos)} at the head of
     * {@code AbstractArrow.onHitBlock}: records the posed volume's actual {@link BlockState} as
     * {@code lastState} (instead of {@code AIR}) so {@code AbstractArrow.tick} keeps checking
     * {@code shouldFall()} and releases the arrow cleanly when the volume moves away or is freed.
     */
    public static BlockState resolveArrowHitBlockState(Level level, BlockPos pos, BlockHitResult hit) {
        if (hit instanceof ColliderBlockHitResult cbhr && !level.isClientSide()) {
            Mc264Adapter ad = Mc264Adapter.activeAdapter();
            BlockState st = ad != null ? ad.resolveBlockStateQuiet(cbhr.rayHit.stateId()) : null;
            if (st != null && !st.isAir()) {
                return st;
            }
            return Blocks.STONE.defaultBlockState();
        }
        return level.getBlockState(pos);
    }

    /**
     * Tail-filter hook on {@code AbstractArrow.shouldFall()}: keeps a server-side arrow lodged in a
     * projectile-enabled moving block volume while the volume still intersects vanilla's
     * {@code 0.06}-block probe box around the arrow's position.
     */
    public static boolean filterArrowShouldFall(boolean vanillaShouldFall, Entity arrow) {
        if (!vanillaShouldFall || !hasServerProjectileVolumes || arrow == null) {
            return vanillaShouldFall;
        }
        Level level = arrow.level();
        if (level == null || level.isClientSide()) {
            return vanillaShouldFall;
        }
        double x = arrow.getX(), y = arrow.getY(), z = arrow.getZ();
        if (SERVER.intersectsAny(arrow, fastDimId(level), x - 0.06, y - 0.06, z - 0.06, x + 0.06, y + 0.06, z + 0.06)) {
            return false;
        }
        return true;
    }

    /** Minimum unresolved penetration depth (blocks) required to record a compression event (#2199). */
    static final double COMPRESSION_EPS = 1.0e-4;

    /** Immutable unresolved-compression record stored in {@link ColliderWorld}'s bounded ring (#2199). */
    record CompressionEvent(
        long seq, int entityId, int ownerSlot, int volumeId, int dim,
        float depth, float pushX, float pushY, float pushZ
    ) {}

    /**
     * Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS}
     * ({@code 16 B -> 4 + copied * 48 B}).
     */
    static int hcCompressions(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.BLOCK_COLLIDER_COMPRESSIONS_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 4 || out.length < 4) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (HostCallCodec.getLe32(in, 12) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        HostCallCodec.putLe32(out, 0, 0);
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 4;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 4;
        }
        long afterSeq = HostCallCodec.getLe64(in, 0);
        int reqMax = HostCallCodec.getLe32(in, 8);
        if (reqMax <= 0) return 4;
        int effCap = Math.min(outCap, out.length);
        int fit = (effCap - 4) / ServerPolicyCodec.BLOCK_COLLIDER_COMPRESSION_BYTES;
        int maxCount = Math.min(Math.min(reqMax, ServerPolicyCodec.BLOCK_COLLIDER_COMPRESSION_MAX_BATCH), fit);
        if (maxCount <= 0) return 4;
        return SERVER.encodeCompressions(afterSeq, maxCount, out);
    }
}
