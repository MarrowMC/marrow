package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ServerPolicyCodec;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Shared 6-DOF posed coordinate space registry ({@link #SERVER} and {@link #CLIENT}) mapping
 * disjoint inclusive block bounds {@code [min_pos, max_pos]} in {@code src_dim} to a moving pose
 * {@code (world_dim, world_origin, rot, scale)} with precomputed {@code 3x3} rotation matrices
 * and tight world-space AABBs.
 *
 * <p>Pure registry operations avoid touching Minecraft {@code <clinit>} so unit tests run cleanly
 * on compile-only classpaths.
 */
public final class Mc264PosedSpaceRegistry {
    private static final double DEG_TO_RAD = Math.PI / 180.0d;
    private static final double RAD_TO_DEG = 180.0d / Math.PI;
    private static final int MBS1_HDR = 8;
    /** Maximum number of visible posed spaces dispatched for {@code WorldRenderInstanced} per frame. */
    public static final int MAX_POSED_WRI_SPACES_PER_FRAME = 32;

    /** Immutable precomputed posed coordinate space record. */
    public static final class PosedSpace {
        public final int spaceId;
        public final int ownerSlot;
        public final int flags;
        public final int srcDim;
        public final int worldDim;
        public final int minX;
        public final int minY;
        public final int minZ;
        public final int maxX;
        public final int maxY;
        public final int maxZ;
        public final double srcPivotX;
        public final double srcPivotY;
        public final double srcPivotZ;
        public final double worldOriginX;
        public final double worldOriginY;
        public final double worldOriginZ;
        public final float qx;
        public final float qy;
        public final float qz;
        public final float qw;
        public final float scale;
        public final int sceneId;
        public final double invScale;
        public final double r00, r01, r02;
        public final double r10, r11, r12;
        public final double r20, r21, r22;
        public final double worldMinX, worldMinY, worldMinZ;
        public final double worldMaxX, worldMaxY, worldMaxZ;

        PosedSpace(
            int spaceId, int ownerSlot, int flags, int srcDim, int worldDim,
            int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
            double srcPivotX, double srcPivotY, double srcPivotZ,
            double worldOriginX, double worldOriginY, double worldOriginZ,
            float qx, float qy, float qz, float qw, float scale, int sceneId
        ) {
            this.spaceId = spaceId;
            this.ownerSlot = ownerSlot;
            this.flags = flags;
            this.srcDim = srcDim;
            this.worldDim = worldDim;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            this.srcPivotX = srcPivotX;
            this.srcPivotY = srcPivotY;
            this.srcPivotZ = srcPivotZ;
            this.worldOriginX = worldOriginX;
            this.worldOriginY = worldOriginY;
            this.worldOriginZ = worldOriginZ;
            double invLen = 1.0d / Math.sqrt(
                (double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw
            );
            double nx = qx * invLen;
            double ny = qy * invLen;
            double nz = qz * invLen;
            double nw = qw * invLen;
            this.qx = (float) nx;
            this.qy = (float) ny;
            this.qz = (float) nz;
            this.qw = (float) nw;
            this.scale = scale;
            this.sceneId = sceneId;
            double s = scale;
            this.invScale = 1.0d / s;
            double xx = nx * nx, yy = ny * ny, zz = nz * nz;
            double xy = nx * ny, xz = nx * nz, yz = ny * nz;
            double wx = nw * nx, wy = nw * ny, wz = nw * nz;
            this.r00 = 1.0d - 2.0d * (yy + zz);
            this.r01 = 2.0d * (xy - wz);
            this.r02 = 2.0d * (xz + wy);
            this.r10 = 2.0d * (xy + wz);
            this.r11 = 1.0d - 2.0d * (xx + zz);
            this.r12 = 2.0d * (yz - wx);
            this.r20 = 2.0d * (xz - wy);
            this.r21 = 2.0d * (yz + wx);
            this.r22 = 1.0d - 2.0d * (xx + yy);
            double cx = ((double) minX + (double) maxX + 1.0d) * 0.5d;
            double cy = ((double) minY + (double) maxY + 1.0d) * 0.5d;
            double cz = ((double) minZ + (double) maxZ + 1.0d) * 0.5d;
            double hx = ((double) maxX - (double) minX + 1.0d) * 0.5d;
            double hy = ((double) maxY - (double) minY + 1.0d) * 0.5d;
            double hz = ((double) maxZ - (double) minZ + 1.0d) * 0.5d;
            double dx = cx - srcPivotX;
            double dy = cy - srcPivotY;
            double dz = cz - srcPivotZ;
            double wcx = worldOriginX + s * (r00 * dx + r01 * dy + r02 * dz);
            double wcy = worldOriginY + s * (r10 * dx + r11 * dy + r12 * dz);
            double wcz = worldOriginZ + s * (r20 * dx + r21 * dy + r22 * dz);
            double whx = s * (Math.abs(r00) * hx + Math.abs(r01) * hy + Math.abs(r02) * hz);
            double why = s * (Math.abs(r10) * hx + Math.abs(r11) * hy + Math.abs(r12) * hz);
            double whz = s * (Math.abs(r20) * hx + Math.abs(r21) * hy + Math.abs(r22) * hz);
            this.worldMinX = wcx - whx;
            this.worldMinY = wcy - why;
            this.worldMinZ = wcz - whz;
            this.worldMaxX = wcx + whx;
            this.worldMaxY = wcy + why;
            this.worldMaxZ = wcz + whz;
        }

        public boolean allowsAliasOpenMenuReach() {
            return (flags & ServerPolicyCodec.POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH) != 0;
        }

        public boolean allowsExternalProxiedActs() {
            return (flags & ServerPolicyCodec.POSED_SPACE_FLAG_ALLOW_EXTERNAL_PROXIED_ACTS) != 0;
        }

        public boolean allowsRaycast() {
            return (flags & ServerPolicyCodec.POSED_SPACE_FLAG_RAYCAST) != 0;
        }

        public boolean allowsHeightmap() {
            return (flags & ServerPolicyCodec.POSED_SPACE_FLAG_HEIGHTMAP) != 0;
        }

        public boolean allowsAudioParticles() {
            return (flags & ServerPolicyCodec.POSED_SPACE_FLAG_AUDIO_PARTICLES) != 0;
        }

        public boolean allowsVirtualTrack() {
            return (flags & ServerPolicyCodec.POSED_SPACE_FLAG_VIRTUAL_TRACK) != 0;
        }

        public boolean allowsWriPass() {
            return (flags & ServerPolicyCodec.POSED_SPACE_FLAG_WRI_PASS) != 0;
        }

        public boolean containsBlock(int dim, int x, int y, int z) {
            return srcDim == dim
                && x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
        }

        public boolean containsPointInSrc(double x, double y, double z, double margin) {
            return x >= (minX - margin) && x <= (maxX + 1.0d + margin)
                && y >= (minY - margin) && y <= (maxY + 1.0d + margin)
                && z >= (minZ - margin) && z <= (maxZ + 1.0d + margin);
        }

        public boolean overlapsSrcChunkForVirtualTrack(int dim, int cx, int cz) {
            return srcDim == dim
                && allowsVirtualTrack()
                && (minX >> 4) <= cx && cx <= (maxX >> 4)
                && (minZ >> 4) <= cz && cz <= (maxZ >> 4);
        }

        public int worldMinChunkX() {
            return Math.clamp(worldMinChunkXLong(), Integer.MIN_VALUE, Integer.MAX_VALUE);
        }

        public int worldMaxChunkX() {
            return Math.clamp(worldMaxChunkXLong(), Integer.MIN_VALUE, Integer.MAX_VALUE);
        }

        public int worldMinChunkZ() {
            return Math.clamp(worldMinChunkZLong(), Integer.MIN_VALUE, Integer.MAX_VALUE);
        }

        public int worldMaxChunkZ() {
            return Math.clamp(worldMaxChunkZLong(), Integer.MIN_VALUE, Integer.MAX_VALUE);
        }

        public long worldMinChunkXLong() {
            return ((long) Math.floor(worldMinX)) >> 4;
        }

        public long worldMaxChunkXLong() {
            return ((long) Math.floor(worldMaxX)) >> 4;
        }

        public long worldMinChunkZLong() {
            return ((long) Math.floor(worldMinZ)) >> 4;
        }

        public long worldMaxChunkZLong() {
            return ((long) Math.floor(worldMaxZ)) >> 4;
        }

        public double srcToWorldX(double x, double y, double z) {
            return worldOriginX + scale * (r00 * (x - srcPivotX) + r01 * (y - srcPivotY) + r02 * (z - srcPivotZ));
        }

        public double srcToWorldY(double x, double y, double z) {
            return worldOriginY + scale * (r10 * (x - srcPivotX) + r11 * (y - srcPivotY) + r12 * (z - srcPivotZ));
        }

        public double srcToWorldZ(double x, double y, double z) {
            return worldOriginZ + scale * (r20 * (x - srcPivotX) + r21 * (y - srcPivotY) + r22 * (z - srcPivotZ));
        }

        public double worldToSrcX(double x, double y, double z) {
            return srcPivotX + invScale * (r00 * (x - worldOriginX) + r10 * (y - worldOriginY) + r20 * (z - worldOriginZ));
        }

        public double worldToSrcY(double x, double y, double z) {
            return srcPivotY + invScale * (r01 * (x - worldOriginX) + r11 * (y - worldOriginY) + r21 * (z - worldOriginZ));
        }

        public double worldToSrcZ(double x, double y, double z) {
            return srcPivotZ + invScale * (r02 * (x - worldOriginX) + r12 * (y - worldOriginY) + r22 * (z - worldOriginZ));
        }

        public double rotateVecToWorldX(double vx, double vy, double vz) {
            return r00 * vx + r01 * vy + r02 * vz;
        }

        public double rotateVecToWorldY(double vx, double vy, double vz) {
            return r10 * vx + r11 * vy + r12 * vz;
        }

        public double rotateVecToWorldZ(double vx, double vy, double vz) {
            return r20 * vx + r21 * vy + r22 * vz;
        }

        public double rotateVecToSrcX(double vx, double vy, double vz) {
            return r00 * vx + r10 * vy + r20 * vz;
        }

        public double rotateVecToSrcY(double vx, double vy, double vz) {
            return r01 * vx + r11 * vy + r21 * vz;
        }

        public double rotateVecToSrcZ(double vx, double vy, double vz) {
            return r02 * vx + r12 * vy + r22 * vz;
        }

        /** Maps a source-local face (0..5: DOWN, UP, NORTH, SOUTH, WEST, EAST) to nearest world cardinal face. */
        public int faceToWorld(int srcFace) {
            if (srcFace < 0 || srcFace > 5) {
                return srcFace;
            }
            double nx = srcFace == 4 ? -1.0d : (srcFace == 5 ? 1.0d : 0.0d);
            double ny = srcFace == 0 ? -1.0d : (srcFace == 1 ? 1.0d : 0.0d);
            double nz = srcFace == 2 ? -1.0d : (srcFace == 3 ? 1.0d : 0.0d);
            return nearestCardinalFace(
                rotateVecToWorldX(nx, ny, nz),
                rotateVecToWorldY(nx, ny, nz),
                rotateVecToWorldZ(nx, ny, nz)
            );
        }

        /** Maps a world cardinal face (0..5) to nearest source-local cardinal face via {@code R^T}. */
        public int faceToSrc(int worldFace) {
            if (worldFace < 0 || worldFace > 5) {
                return worldFace;
            }
            double nx = worldFace == 4 ? -1.0d : (worldFace == 5 ? 1.0d : 0.0d);
            double ny = worldFace == 0 ? -1.0d : (worldFace == 1 ? 1.0d : 0.0d);
            double nz = worldFace == 2 ? -1.0d : (worldFace == 3 ? 1.0d : 0.0d);
            return nearestCardinalFace(
                rotateVecToSrcX(nx, ny, nz),
                rotateVecToSrcY(nx, ny, nz),
                rotateVecToSrcZ(nx, ny, nz)
            );
        }

        /**
         * O(1) slab broad-phase test of normalized world ray {@code (o, nd)} against this space's
         * tight world AABB up to {@code maxT}. Returns {@code tEntry >= 0.0} on hit, or {@code NaN} on miss.
         */
        public double rayAabbEntry(
            double ox, double oy, double oz,
            double ndx, double ndy, double ndz,
            double maxT
        ) {
            if (!(maxT >= 0.0d) || !Double.isFinite(maxT)
                || !Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)
                || !Double.isFinite(ndx) || !Double.isFinite(ndy) || !Double.isFinite(ndz)) {
                return Double.NaN;
            }
            double tNear = -1.0e300d;
            double tFar = 1.0e300d;
            if (ndx == 0.0d) {
                if (!(ox >= worldMinX && ox <= worldMaxX)) return Double.NaN;
            } else {
                double inv = 1.0d / ndx;
                double t0 = (worldMinX - ox) * inv;
                double t1 = (worldMaxX - ox) * inv;
                tNear = Math.max(tNear, Math.min(t0, t1));
                tFar = Math.min(tFar, Math.max(t0, t1));
            }
            if (ndy == 0.0d) {
                if (!(oy >= worldMinY && oy <= worldMaxY)) return Double.NaN;
            } else {
                double inv = 1.0d / ndy;
                double t0 = (worldMinY - oy) * inv;
                double t1 = (worldMaxY - oy) * inv;
                tNear = Math.max(tNear, Math.min(t0, t1));
                tFar = Math.min(tFar, Math.max(t0, t1));
            }
            if (ndz == 0.0d) {
                if (!(oz >= worldMinZ && oz <= worldMaxZ)) return Double.NaN;
            } else {
                double inv = 1.0d / ndz;
                double t0 = (worldMinZ - oz) * inv;
                double t1 = (worldMaxZ - oz) * inv;
                tNear = Math.max(tNear, Math.min(t0, t1));
                tFar = Math.min(tFar, Math.max(t0, t1));
            }
            if (tNear > tFar || tFar < 0.0d || tNear > maxT) {
                return Double.NaN;
            }
            return Math.max(0.0d, tNear);
        }

        /** Transforms world-space Minecraft {@code (yaw, pitch)} in degrees to source-local {@code [yaw, pitch]}. */
        public float[] worldLookToSrc(float yawDeg, float pitchDeg) {
            float[] out = new float[2];
            worldLookToSrc(yawDeg, pitchDeg, out);
            return out;
        }

        /** Zero-allocation overload writing source-local {@code (yaw, pitch)} into {@code out2[0..1]}. */
        public void worldLookToSrc(float yawDeg, float pitchDeg, float[] out2) {
            if (!Float.isFinite(yawDeg) || !Float.isFinite(pitchDeg)) {
                out2[0] = 0.0f;
                out2[1] = 0.0f;
                return;
            }
            double yr = yawDeg * DEG_TO_RAD;
            double pr = pitchDeg * DEG_TO_RAD;
            double cp = Math.cos(pr);
            double fx = -Math.sin(yr) * cp;
            double fy = -Math.sin(pr);
            double fz = Math.cos(yr) * cp;
            double lx = r00 * fx + r10 * fy + r20 * fz;
            double ly = r01 * fx + r11 * fy + r21 * fz;
            double lz = r02 * fx + r12 * fy + r22 * fz;
            double horiz = Math.sqrt(lx * lx + lz * lz);
            float localPitch = (float) (Math.atan2(-ly, horiz) * RAD_TO_DEG);
            float localYaw;
            if (horiz > 1.0e-6d) {
                localYaw = (float) (Math.atan2(-lx, lz) * RAD_TO_DEG);
            } else {
                // Looking straight up/down in source space: rotate horizontal forward vector (-sin(yr), 0, cos(yr)) by R^T.
                double hfx = -Math.sin(yr);
                double hfz = Math.cos(yr);
                double hlx = r00 * hfx + r20 * hfz;
                double hlz = r02 * hfx + r22 * hfz;
                localYaw = (hlx * hlx + hlz * hlz > 1.0e-12d)
                    ? (float) (Math.atan2(-hlx, hlz) * RAD_TO_DEG)
                    : yawDeg;
            }
            out2[0] = localYaw;
            out2[1] = localPitch;
        }

        /**
         * Returns {@code true} when world-space distance from player eye {@code (eyeX, eyeY, eyeZ)}
         * to {@code T(bx + clamp01(u), by + clamp01(v), bz + clamp01(w))} is within
         * {@code blockInteractionRange + ServerPolicyCodec.PROXIED_REACH_SLOP}.
         */
        public boolean isWithinProxiedReach(
            double eyeX, double eyeY, double eyeZ,
            int bx, int by, int bz,
            float u, float v, float w,
            double blockInteractionRange
        ) {
            if (!Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)
                || !Double.isFinite(blockInteractionRange) || blockInteractionRange < 0.0d) {
                return false;
            }
            double cu = Float.isFinite(u) ? Math.clamp(u, 0.0f, 1.0f) : 0.5d;
            double cv = Float.isFinite(v) ? Math.clamp(v, 0.0f, 1.0f) : 0.5d;
            double cw = Float.isFinite(w) ? Math.clamp(w, 0.0f, 1.0f) : 0.5d;
            double sx = bx + cu;
            double sy = by + cv;
            double sz = bz + cw;
            double dx = srcToWorldX(sx, sy, sz) - eyeX;
            double dy = srcToWorldY(sx, sy, sz) - eyeY;
            double dz = srcToWorldZ(sx, sy, sz) - eyeZ;
            double maxReach = Math.min(blockInteractionRange, 1.0e6d) + ServerPolicyCodec.PROXIED_REACH_SLOP;
            return dx * dx + dy * dy + dz * dz <= maxReach * maxReach;
        }

        /**
         * Returns {@code true} when world-space Euclidean distance from player eye {@code (eyeX, eyeY, eyeZ)}
         * to the transformed block cube {@code T([bx..bx+1] x [by..by+1] x [bz..bz+1])} is within
         * {@code blockInteractionRange + ServerPolicyCodec.PROXIED_REACH_SLOP}. Because {@code T} is a
         * uniform-scale similarity transform, exact world distance equals
         * {@code scale * dist(T^-1(eye), [bx..bx+1]^3)}, keeping {@code BREAK_BLOCK} reachable on
         * scaled-up spaces ({@code scale > 1}) where the block center alone exceeds reach.
         */
        public boolean isWithinProxiedBlockReach(
            double eyeX, double eyeY, double eyeZ,
            int bx, int by, int bz,
            double blockInteractionRange
        ) {
            if (!Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)
                || !Double.isFinite(blockInteractionRange) || blockInteractionRange < 0.0d) {
                return false;
            }
            double ex = worldToSrcX(eyeX, eyeY, eyeZ);
            double ey = worldToSrcY(eyeX, eyeY, eyeZ);
            double ez = worldToSrcZ(eyeX, eyeY, eyeZ);
            double cx = Math.clamp(ex, (double) bx, (double) bx + 1.0d);
            double cy = Math.clamp(ey, (double) by, (double) by + 1.0d);
            double cz = Math.clamp(ez, (double) bz, (double) bz + 1.0d);
            double dx = (ex - cx) * scale;
            double dy = (ey - cy) * scale;
            double dz = (ez - cz) * scale;
            double maxReach = Math.min(blockInteractionRange, 1.0e6d) + ServerPolicyCodec.PROXIED_REACH_SLOP;
            return dx * dx + dy * dy + dz * dz <= maxReach * maxReach;
        }
    }

    /** Fixed capacity of the bounded posed-space read-aliasing ring cache ({@code 16} entries). */
    public static final int ALIAS_CAP = 16;
    /** Expiration time-to-live in ticks for read-aliasing entries ({@code 20} ticks). */
    public static final long ALIAS_TTL_TICKS = 20L;
    /** Default source-region margin (in blocks) for 6-DOF audio and particle relay. */
    public static final double AUDIO_PARTICLE_RELAY_MARGIN = 4.0d;

    /** One cached read-aliasing entry mapping a world block coordinate to its source block. */
    public static final class ReadAlias {
        public final int worldDim;
        public final int wx;
        public final int wy;
        public final int wz;
        public final int spaceId;
        public final int srcDim;
        public final int sx;
        public final int sy;
        public final int sz;
        public final long expiresTick;

        ReadAlias(
            int worldDim, int wx, int wy, int wz,
            int spaceId, int srcDim, int sx, int sy, int sz,
            long expiresTick
        ) {
            this.worldDim = worldDim;
            this.wx = wx;
            this.wy = wy;
            this.wz = wz;
            this.spaceId = spaceId;
            this.srcDim = srcDim;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.expiresTick = expiresTick;
        }
    }

    /** Result of a 6-DOF posed-space raycast in world and source coordinates. */
    public static final class PosedRaycastHit {
        public final int spaceId;
        public final int srcDim;
        public final int srcX;
        public final int srcY;
        public final int srcZ;
        public final int srcFace;
        public final int worldDim;
        public final int wx;
        public final int wy;
        public final int wz;
        public final int worldFace;
        public final int stateId;
        public final boolean isFluid;
        public final boolean inside;
        public final double hitX;
        public final double hitY;
        public final double hitZ;
        public final double dist;

        public PosedRaycastHit(
            int spaceId, int srcDim, int srcX, int srcY, int srcZ, int srcFace,
            int worldDim, int wx, int wy, int wz, int worldFace,
            int stateId, boolean isFluid, boolean inside,
            double hitX, double hitY, double hitZ, double dist
        ) {
            this.spaceId = spaceId;
            this.srcDim = srcDim;
            this.srcX = srcX;
            this.srcY = srcY;
            this.srcZ = srcZ;
            this.srcFace = srcFace;
            this.worldDim = worldDim;
            this.wx = wx;
            this.wy = wy;
            this.wz = wz;
            this.worldFace = worldFace;
            this.stateId = stateId;
            this.isFluid = isFluid;
            this.inside = inside;
            this.hitX = hitX;
            this.hitY = hitY;
            this.hitZ = hitZ;
            this.dist = dist;
        }
    }

    /** Pure block-state ID getter at source integer coordinates (returns {@code 0} for air). */
    @FunctionalInterface
    public interface IntBlockQuery {
        int getStateId(int sx, int sy, int sz);
    }

    /** Client-only scene lookup hook installed by {@code Mc264BlockOpsClient} (null on dedicated servers). */
    @FunctionalInterface
    public interface ClientSceneVoxelLookup {
        IntBlockQuery createQuery(int ownerSlot, int sceneId, PosedSpace sp);
    }

    /** Per-space narrow-phase ray clipper returning a hit with {@code dist <= maxWorldDist}, or {@code null}. */
    @FunctionalInterface
    public interface PosedSpaceClipper {
        PosedRaycastHit clip(
            PosedSpace sp,
            double ox, double oy, double oz,
            double ndx, double ndy, double ndz,
            double maxWorldDist
        );
    }

    /** Per-space downward heightmap sampler returning world top Y (or {@code Double.NaN} on miss). */
    @FunctionalInterface
    public interface PosedSpaceHeightSampler {
        double sampleTopY(PosedSpace sp, double wx, double wz);
    }

    private static volatile ClientSceneVoxelLookup clientSceneVoxelLookup;

    static void setClientSceneVoxelLookup(ClientSceneVoxelLookup lookup) {
        clientSceneVoxelLookup = lookup;
    }

    static ClientSceneVoxelLookup clientSceneVoxelLookup() {
        return clientSceneVoxelLookup;
    }

    /** Maps a non-zero normal vector to canonical cardinal face (0=DOWN..5=EAST), or 6 (NONE). */
    public static int nearestCardinalFace(double nx, double ny, double nz) {
        if (!Double.isFinite(nx) || !Double.isFinite(ny) || !Double.isFinite(nz)) {
            return 6;
        }
        double ax = Math.abs(nx);
        double ay = Math.abs(ny);
        double az = Math.abs(nz);
        if (ax == 0.0d && ay == 0.0d && az == 0.0d) {
            return 6;
        }
        if (ay >= ax && ay >= az) {
            return ny >= 0.0d ? 1 : 0;
        }
        if (az >= ax) {
            return nz >= 0.0d ? 3 : 2;
        }
        return nx >= 0.0d ? 5 : 4;
    }

    /** Snaps world hit position slightly inward along {@code -normal(worldFace)} to integer block X. */
    public static int snapWorldBlockX(double hitX, int worldFace) {
        double nx = worldFace == 4 ? -1.0d : (worldFace == 5 ? 1.0d : 0.0d);
        return (int) Math.floor(hitX - 1.0e-4d * nx);
    }

    /** Snaps world hit position slightly inward along {@code -normal(worldFace)} to integer block Y. */
    public static int snapWorldBlockY(double hitY, int worldFace) {
        double ny = worldFace == 0 ? -1.0d : (worldFace == 1 ? 1.0d : 0.0d);
        return (int) Math.floor(hitY - 1.0e-4d * ny);
    }

    /** Snaps world hit position slightly inward along {@code -normal(worldFace)} to integer block Z. */
    public static int snapWorldBlockZ(double hitZ, int worldFace) {
        double nz = worldFace == 2 ? -1.0d : (worldFace == 3 ? 1.0d : 0.0d);
        return (int) Math.floor(hitZ - 1.0e-4d * nz);
    }

    /** Dense flat posed-space table with {@code O(1)} empty fast-path skip and 16-entry read-alias ring. */
    public static final class Registry {
        private static final PosedSpace[] EMPTY = new PosedSpace[0];
        private final Object lock = new Object();
        private volatile PosedSpace[] snapshot = EMPTY;
        private volatile int activeSpaceCount;
        private volatile int mutationEpoch;
        private int nextSpaceId = 1;
        private final ReadAlias[] aliases = new ReadAlias[ALIAS_CAP];
        private int aliasHead;
        private volatile int aliasCount;

        public int activeSpaceCount() {
            return activeSpaceCount;
        }

        public int activeCount() {
            return activeSpaceCount;
        }

        public int mutationEpoch() {
            return mutationEpoch;
        }

        public int aliasCount() {
            return aliasCount;
        }

        public void recordAlias(
            long nowTick, int worldDim, int wx, int wy, int wz,
            int spaceId, int srcDim, int sx, int sy, int sz
        ) {
            if (spaceId == 0 || activeSpaceCount == 0) {
                return;
            }
            long exp = (nowTick > Long.MAX_VALUE - ALIAS_TTL_TICKS) ? Long.MAX_VALUE : (nowTick + ALIAS_TTL_TICKS);
            ReadAlias next = new ReadAlias(worldDim, wx, wy, wz, spaceId, srcDim, sx, sy, sz, exp);
            synchronized (lock) {
                if (findById(spaceId) == null) {
                    return;
                }
                int freeSlot = -1;
                for (int i = 0; i < ALIAS_CAP; i++) {
                    ReadAlias cur = aliases[i];
                    if (cur == null) {
                        if (freeSlot < 0) {
                            freeSlot = i;
                        }
                        continue;
                    }
                    if (cur.worldDim == worldDim && cur.wx == wx && cur.wy == wy && cur.wz == wz) {
                        aliases[i] = next;
                        return;
                    }
                    if (nowTick >= cur.expiresTick) {
                        aliases[i] = null;
                        if (aliasCount > 0) {
                            aliasCount--;
                        }
                        if (freeSlot < 0) {
                            freeSlot = i;
                        }
                    }
                }
                int slot;
                if (freeSlot >= 0) {
                    slot = freeSlot;
                    aliasCount++;
                } else {
                    slot = aliasHead & (ALIAS_CAP - 1);
                    aliasHead = (slot + 1) & (ALIAS_CAP - 1);
                }
                aliases[slot] = next;
            }
        }

        public ReadAlias lookupAlias(long nowTick, int worldDim, int wx, int wy, int wz) {
            if (aliasCount == 0 || activeSpaceCount == 0) {
                return null;
            }
            synchronized (lock) {
                for (int i = 0; i < ALIAS_CAP; i++) {
                    ReadAlias cur = aliases[i];
                    if (cur != null && cur.worldDim == worldDim
                        && cur.wx == wx && cur.wy == wy && cur.wz == wz) {
                        if (nowTick < cur.expiresTick && findById(cur.spaceId) != null) {
                            return cur;
                        }
                        aliases[i] = null;
                        if (aliasCount > 0) {
                            aliasCount--;
                        }
                        return null;
                    }
                }
            }
            return null;
        }

        public void invalidateAliasesForSrcBlock(int srcDim, int sx, int sy, int sz) {
            if (aliasCount == 0) {
                return;
            }
            synchronized (lock) {
                for (int i = 0; i < ALIAS_CAP; i++) {
                    ReadAlias cur = aliases[i];
                    if (cur != null && cur.srcDim == srcDim && cur.sx == sx && cur.sy == sy && cur.sz == sz) {
                        aliases[i] = null;
                        if (aliasCount > 0) {
                            aliasCount--;
                        }
                    }
                }
            }
        }

        public void invalidateAliasesForScene(int ownerSlot, int sceneId) {
            if (aliasCount == 0 || sceneId == 0) {
                return;
            }
            synchronized (lock) {
                PosedSpace[] cur = snapshot;
                for (int i = 0; i < cur.length; i++) {
                    if (cur[i].ownerSlot == ownerSlot && cur[i].sceneId == sceneId) {
                        invalidateAliasesForSpaceLocked(cur[i].spaceId);
                    }
                }
            }
        }

        private void invalidateAliasesForSpaceLocked(int spaceId) {
            if (aliasCount == 0 || spaceId == 0) {
                return;
            }
            for (int i = 0; i < ALIAS_CAP; i++) {
                ReadAlias cur = aliases[i];
                if (cur != null && cur.spaceId == spaceId) {
                    aliases[i] = null;
                    if (aliasCount > 0) {
                        aliasCount--;
                    }
                }
            }
        }

        private void clearAliasesLocked() {
            if (aliasCount > 0) {
                Arrays.fill(aliases, null);
                aliasCount = 0;
            }
            aliasHead = 0;
        }

        /**
         * Finds a posed space with {@code POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH} whose source
         * bounds contain {@code (srcDim, bx, by, bz)} and whose world target matches {@code worldDim}.
         */
        public PosedSpace findContainingForMenuReach(int srcDim, int worldDim, int bx, int by, int bz) {
            if (activeSpaceCount == 0) {
                return null;
            }
            PosedSpace[] snap = snapshot;
            for (int i = 0; i < snap.length; i++) {
                PosedSpace sp = snap[i];
                if (sp.worldDim == worldDim && sp.allowsAliasOpenMenuReach() && sp.containsBlock(srcDim, bx, by, bz)) {
                    return sp;
                }
            }
            return null;
        }

        /**
         * Finds a posed space with {@code POSED_SPACE_FLAG_AUDIO_PARTICLES} containing
         * {@code (srcDim, x, y, z)}, preferring strict bounds before applying {@code margin}.
         */
        public PosedSpace findContainingForAudioParticles(int srcDim, double x, double y, double z, double margin) {
            if (activeSpaceCount == 0) {
                return null;
            }
            PosedSpace[] snap = snapshot;
            PosedSpace marginMatch = null;
            for (int i = 0; i < snap.length; i++) {
                PosedSpace sp = snap[i];
                if (sp.srcDim != srcDim || !sp.allowsAudioParticles()) {
                    continue;
                }
                if (sp.containsPointInSrc(x, y, z, 0.0d)) {
                    return sp;
                }
                if (marginMatch == null && margin > 0.0d && sp.containsPointInSrc(x, y, z, margin)) {
                    marginMatch = sp;
                }
            }
            return marginMatch;
        }

        /**
         * Finds a posed space in {@code worldDim == clientDim} with {@code POSED_SPACE_FLAG_AUDIO_PARTICLES}
         * containing {@code (x, y, z)} for client-side {@code CMD_SOUND} (both cross-dim and same-dim spaces).
         */
        public PosedSpace findContainingForClientSound(int clientDim, double x, double y, double z, double margin) {
            if (activeSpaceCount == 0) {
                return null;
            }
            PosedSpace[] snap = snapshot;
            PosedSpace marginMatch = null;
            for (int i = 0; i < snap.length; i++) {
                PosedSpace sp = snap[i];
                if (sp.worldDim != clientDim || !sp.allowsAudioParticles()) {
                    continue;
                }
                if (sp.containsPointInSrc(x, y, z, 0.0d)) {
                    return sp;
                }
                if (marginMatch == null && margin > 0.0d && sp.containsPointInSrc(x, y, z, margin)) {
                    marginMatch = sp;
                }
            }
            return marginMatch;
        }

        /**
         * Finds a posed space matching {@code (short) sp.srcDim == targetDimShort}, {@code sp.worldDim == clientDim},
         * and {@code POSED_SPACE_FLAG_AUDIO_PARTICLES} containing {@code (x, y, z)} for {@code CMD_PARTICLE_BATCH}.
         */
        public PosedSpace findContainingForClientParticleBatch(
            short targetDimShort, int clientDim, double x, double y, double z, double margin
        ) {
            if (activeSpaceCount == 0) {
                return null;
            }
            PosedSpace[] snap = snapshot;
            PosedSpace marginMatch = null;
            for (int i = 0; i < snap.length; i++) {
                PosedSpace sp = snap[i];
                if ((short) sp.srcDim != targetDimShort || sp.worldDim != clientDim || !sp.allowsAudioParticles()) {
                    continue;
                }
                if (sp.containsPointInSrc(x, y, z, 0.0d)) {
                    return sp;
                }
                if (marginMatch == null && margin > 0.0d && sp.containsPointInSrc(x, y, z, margin)) {
                    marginMatch = sp;
                }
            }
            return marginMatch;
        }

        /** Returns {@code true} if any space has {@code (short) sp.srcDim == targetDimShort && sp.worldDim == clientDim} with audio/particles flag. */
        public boolean hasAudioParticleSpaceForClientBatch(short targetDimShort, int clientDim) {
            if (activeSpaceCount == 0) {
                return false;
            }
            PosedSpace[] snap = snapshot;
            for (int i = 0; i < snap.length; i++) {
                PosedSpace sp = snap[i];
                if ((short) sp.srcDim == targetDimShort && sp.worldDim == clientDim && sp.allowsAudioParticles()) {
                    return true;
                }
            }
            return false;
        }

        /** Returns {@code true} when at least one space overlaps source chunk {@code (dim, cx, cz)} with {@code VIRTUAL_TRACK}. */
        public boolean hasVirtualTrackOverlap(int dim, int cx, int cz) {
            if (activeSpaceCount == 0) {
                return false;
            }
            PosedSpace[] snap = snapshot;
            for (int i = 0; i < snap.length; i++) {
                if (snap[i].overlapsSrcChunkForVirtualTrack(dim, cx, cz)) {
                    return true;
                }
            }
            return false;
        }

        public PosedSpace findById(int spaceId) {
            if (activeSpaceCount == 0 || spaceId == 0) {
                return null;
            }
            PosedSpace[] snap = snapshot;
            for (int i = 0; i < snap.length; i++) {
                if (snap[i].spaceId == spaceId) {
                    return snap[i];
                }
            }
            return null;
        }

        public PosedSpace findAtBlock(int srcDim, int x, int y, int z) {
            if (activeSpaceCount == 0) {
                return null;
            }
            PosedSpace[] snap = snapshot;
            for (int i = 0; i < snap.length; i++) {
                if (snap[i].containsBlock(srcDim, x, y, z)) {
                    return snap[i];
                }
            }
            return null;
        }

        public PosedSpace findByScene(int ownerSlot, int sceneId) {
            if (activeSpaceCount == 0 || sceneId == 0) {
                return null;
            }
            PosedSpace[] snap = snapshot;
            for (int i = 0; i < snap.length; i++) {
                PosedSpace sp = snap[i];
                if (sp.sceneId == sceneId && sp.ownerSlot == ownerSlot) {
                    return sp;
                }
            }
            return null;
        }

        public boolean hasSceneSpaceInSrcDim(int srcDim) {
            if (activeSpaceCount == 0) {
                return false;
            }
            PosedSpace[] snap = snapshot;
            for (int i = 0; i < snap.length; i++) {
                PosedSpace sp = snap[i];
                if (sp.srcDim == srcDim && sp.sceneId != 0) {
                    return true;
                }
            }
            return false;
        }

        public PosedSpace[] snapshotAll() {
            PosedSpace[] snap = snapshot;
            return snap.length == 0 ? EMPTY : snap.clone();
        }

        public int upsert(
            int ownerSlot, int reqSpaceId, int flags, int srcDim, int worldDim,
            int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
            double srcPivotX, double srcPivotY, double srcPivotZ,
            double worldOriginX, double worldOriginY, double worldOriginZ,
            float qx, float qy, float qz, float qw, float scale, int sceneId
        ) {
            return upsert(
                ownerSlot, reqSpaceId, flags, srcDim, worldDim,
                minX, minY, minZ, maxX, maxY, maxZ,
                srcPivotX, srcPivotY, srcPivotZ,
                worldOriginX, worldOriginY, worldOriginZ,
                qx, qy, qz, qw, scale, sceneId, true
            );
        }

        public int upsert(
            int ownerSlot, int reqSpaceId, int flags, int srcDim, int worldDim,
            int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
            double srcPivotX, double srcPivotY, double srcPivotZ,
            double worldOriginX, double worldOriginY, double worldOriginZ,
            float qx, float qy, float qz, float qw, float scale, int sceneId,
            boolean allowCreateWithExplicitId
        ) {
            if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
                return 0;
            }
            if (!isValidDesc(
                flags, minX, minY, minZ, maxX, maxY, maxZ,
                srcPivotX, srcPivotY, srcPivotZ,
                worldOriginX, worldOriginY, worldOriginZ,
                qx, qy, qz, qw, scale
            )) {
                return 0;
            }
            synchronized (lock) {
                PosedSpace[] cur = snapshot;
                int existingIdx = -1;
                if (reqSpaceId != 0) {
                    for (int i = 0; i < cur.length; i++) {
                        if (cur[i].spaceId == reqSpaceId) {
                            existingIdx = i;
                            break;
                        }
                    }
                    if (existingIdx < 0 && !allowCreateWithExplicitId) {
                        return 0;
                    }
                    if (existingIdx >= 0 && cur[existingIdx].ownerSlot != ownerSlot) {
                        return 0;
                    }
                }
                int targetId = reqSpaceId != 0 ? reqSpaceId : allocateIdLocked(cur);
                if (targetId == 0) {
                    return 0;
                }
                int dimCount = 0;
                int slotCount = 0;
                for (int i = 0; i < cur.length; i++) {
                    PosedSpace other = cur[i];
                    if (other.spaceId == targetId) {
                        continue;
                    }
                    if (other.ownerSlot == ownerSlot) {
                        slotCount++;
                    }
                    if (other.srcDim == srcDim) {
                        dimCount++;
                        if (boxesOverlap(other.minX, other.minY, other.minZ, other.maxX, other.maxY, other.maxZ,
                            minX, minY, minZ, maxX, maxY, maxZ)) {
                            return 0;
                        }
                    }
                }
                if (slotCount >= ServerPolicyCodec.POSED_SPACE_MAX_PER_SLOT) {
                    return 0;
                }
                if (dimCount >= ServerPolicyCodec.POSED_SPACE_MAX_PER_DIM) {
                    return 0;
                }
                if (existingIdx < 0 && cur.length >= ServerPolicyCodec.POSED_SPACE_MAX_TOTAL) {
                    return 0;
                }
                PosedSpace next = new PosedSpace(
                    targetId, ownerSlot, flags, srcDim, worldDim,
                    minX, minY, minZ, maxX, maxY, maxZ,
                    srcPivotX, srcPivotY, srcPivotZ,
                    worldOriginX, worldOriginY, worldOriginZ,
                    qx, qy, qz, qw, scale, sceneId
                );
                PosedSpace[] updated;
                if (existingIdx >= 0) {
                    updated = cur.clone();
                    updated[existingIdx] = next;
                    invalidateAliasesForSpaceLocked(targetId);
                } else {
                    updated = Arrays.copyOf(cur, cur.length + 1);
                    updated[cur.length] = next;
                }
                // Only advance auto-allocation cursor on auto-allocated IDs so caller-supplied
                // high IDs (e.g. 0xFFFFFFFF) cannot force wrap-around / ABA reuse.
                if (reqSpaceId == 0) {
                    nextSpaceId = (targetId == -1) ? 1 : (targetId + 1);
                }
                snapshot = updated;
                activeSpaceCount = updated.length;
                mutationEpoch++;
                return targetId;
            }
        }

        public PosedSpace updatePose(
            int ownerSlot, int spaceId, int worldDim,
            double ox, double oy, double oz,
            float qx, float qy, float qz, float qw, float scale
        ) {
            if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || spaceId == 0) {
                return null;
            }
            if (!ServerPolicyCodec.isValidPosedSpacePose(ox, oy, oz, qx, qy, qz, qw, scale)) {
                return null;
            }
            synchronized (lock) {
                PosedSpace[] cur = snapshot;
                for (int i = 0; i < cur.length; i++) {
                    PosedSpace existing = cur[i];
                    if (existing.spaceId == spaceId) {
                        if (existing.ownerSlot != ownerSlot) {
                            return null;
                        }
                        PosedSpace next = new PosedSpace(
                            existing.spaceId, existing.ownerSlot, existing.flags, existing.srcDim, worldDim,
                            existing.minX, existing.minY, existing.minZ, existing.maxX, existing.maxY, existing.maxZ,
                            existing.srcPivotX, existing.srcPivotY, existing.srcPivotZ,
                            ox, oy, oz, qx, qy, qz, qw, scale, existing.sceneId
                        );
                        PosedSpace[] updated = cur.clone();
                        updated[i] = next;
                        snapshot = updated;
                        invalidateAliasesForSpaceLocked(spaceId);
                        return next;
                    }
                }
                return null;
            }
        }

        public PosedSpace free(int ownerSlot, int spaceId) {
            if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || spaceId == 0) {
                return null;
            }
            synchronized (lock) {
                PosedSpace[] cur = snapshot;
                for (int i = 0; i < cur.length; i++) {
                    if (cur[i].spaceId == spaceId) {
                        if (cur[i].ownerSlot != ownerSlot) {
                            return null;
                        }
                        PosedSpace removed = cur[i];
                        PosedSpace[] updated = cur.length == 1 ? EMPTY : new PosedSpace[cur.length - 1];
                        if (updated.length > 0) {
                            System.arraycopy(cur, 0, updated, 0, i);
                            System.arraycopy(cur, i + 1, updated, i, cur.length - i - 1);
                        }
                        snapshot = updated;
                        activeSpaceCount = updated.length;
                        mutationEpoch++;
                        invalidateAliasesForSpaceLocked(spaceId);
                        return removed;
                    }
                }
                return null;
            }
        }

        public boolean clearSlot(int ownerSlot) {
            if (ownerSlot < 0 || activeSpaceCount == 0) {
                return false;
            }
            synchronized (lock) {
                PosedSpace[] cur = snapshot;
                int keep = 0;
                for (int i = 0; i < cur.length; i++) {
                    if (cur[i].ownerSlot != ownerSlot) {
                        keep++;
                    }
                }
                if (keep == cur.length) {
                    return false;
                }
                PosedSpace[] updated = keep == 0 ? EMPTY : new PosedSpace[keep];
                int w = 0;
                for (int i = 0; i < cur.length; i++) {
                    if (cur[i].ownerSlot != ownerSlot) {
                        updated[w++] = cur[i];
                    } else {
                        invalidateAliasesForSpaceLocked(cur[i].spaceId);
                    }
                }
                snapshot = updated;
                activeSpaceCount = updated.length;
                mutationEpoch++;
                return true;
            }
        }

        public void clearAll() {
            synchronized (lock) {
                snapshot = EMPTY;
                activeSpaceCount = 0;
                mutationEpoch++;
                nextSpaceId = 1;
                clearAliasesLocked();
            }
        }

        PosedSpace[] clearForRewindLocked() {
            synchronized (lock) {
                PosedSpace[] prev = snapshot;
                snapshot = EMPTY;
                activeSpaceCount = 0;
                return prev.length == 0 ? EMPTY : prev.clone();
            }
        }

        void restoreFromSnapshot(PosedSpace[] saved) {
            synchronized (lock) {
                PosedSpace[] next = (saved == null || saved.length == 0) ? EMPTY : saved.clone();
                snapshot = next;
                activeSpaceCount = next.length;
            }
        }

        private int allocateIdLocked(PosedSpace[] cur) {
            int cand = nextSpaceId == 0 ? 1 : nextSpaceId;
            for (int tries = 0; tries < 2048; tries++) {
                boolean used = false;
                for (int i = 0; i < cur.length; i++) {
                    if (cur[i].spaceId == cand) {
                        used = true;
                        break;
                    }
                }
                if (!used && cand != 0) {
                    return cand;
                }
                cand = (cand == -1) ? 1 : (cand + 1);
            }
            return 0;
        }
    }

    /** Authoritative server-side posed coordinate space registry. */
    public static final Registry SERVER = new Registry();
    /** Client-side mirrored posed coordinate space registry synced via {@code MBS1_POSED_SPACE_*}. */
    public static final Registry CLIENT = new Registry();
    /** Serializes {@link #CLIENT} mutations with native {@code CTL_POSED_SPACE_CLIENT_SYNC} mirroring. */
    private static final Object CLIENT_SYNC_LOCK = new Object();
    /** Tracks the last dimension synced to each remote player to avoid resending poses on same-dim teleports. */
    private static final ConcurrentHashMap<UUID, Integer> LAST_SYNCED_DIM = new ConcurrentHashMap<>();
    /** Active server-side posed-space sign edit session per player UUID. */
    public record PosedSignEditSession(
        int ownerSlot, int spaceId, int srcDim, int srcX, int srcY, int srcZ, boolean isFront
    ) {}
    private static final ConcurrentHashMap<UUID, PosedSignEditSession> ACTIVE_SERVER_SIGN_EDITS =
        new ConcurrentHashMap<>();
    /** Active client-side posed-space sign edit target (common types only; dedicated-server safe). */
    private record ClientPosedSignEdit(
        WeakReference<net.minecraft.world.level.block.entity.SignBlockEntity> signRef,
        WeakReference<net.minecraft.world.entity.player.Player> playerRef,
        int ownerSlot,
        int spaceId,
        int srcX,
        int srcY,
        int srcZ
    ) {}
    private static volatile ClientPosedSignEdit activeClientSignEdit;
    /** Optional unit-test hook observing binary payloads mirrored to {@code HostBridge.client_posed_spaces}. */
    static volatile Consumer<byte[]> testClientSyncSink;

    private Mc264PosedSpaceRegistry() {}

    // -----------------------------------------------------------------------
    // Pure 6-DOF Raycast, Heightmap, Audio & Particle Relay Helpers (Zero MC <clinit>)
    // -----------------------------------------------------------------------

    /**
     * Transforms a sound emission at {@code (dim, x, y, z)} through {@code reg} if it lies inside
     * a space with {@code POSED_SPACE_FLAG_AUDIO_PARTICLES}. Writes relayed {@code (worldDim, wx, wy, wz)}
     * into {@code outDim[0]} and {@code outPos3[0..2]} and returns {@code true}, else returns {@code false}.
     */
    public static boolean relaySound(
        Registry reg, int dim, double x, double y, double z,
        int[] outDim, double[] outPos3
    ) {
        if (reg == null || reg.activeSpaceCount() == 0
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return false;
        }
        PosedSpace sp = reg.findContainingForAudioParticles(dim, x, y, z, AUDIO_PARTICLE_RELAY_MARGIN);
        if (sp == null) {
            return false;
        }
        double wx = sp.srcToWorldX(x, y, z);
        double wy = sp.srcToWorldY(x, y, z);
        double wz = sp.srcToWorldZ(x, y, z);
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)) {
            return false;
        }
        outDim[0] = sp.worldDim;
        outPos3[0] = wx;
        outPos3[1] = wy;
        outPos3[2] = wz;
        return true;
    }

    /**
     * Transforms a client-side 3D sound at {@code (x, y, z)} if it lies inside a posed space
     * in {@code reg} targeting {@code clientDim} with {@code POSED_SPACE_FLAG_AUDIO_PARTICLES}.
     */
    public static boolean relayClientSound(
        Registry reg, int clientDim, double x, double y, double z,
        double[] outPos3
    ) {
        if (reg == null || reg.activeSpaceCount() == 0
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return false;
        }
        PosedSpace sp = reg.findContainingForClientSound(clientDim, x, y, z, 0.0d);
        if (sp == null) {
            return false;
        }
        double wx = sp.srcToWorldX(x, y, z);
        double wy = sp.srcToWorldY(x, y, z);
        double wz = sp.srcToWorldZ(x, y, z);
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)) {
            return false;
        }
        outPos3[0] = wx;
        outPos3[1] = wy;
        outPos3[2] = wz;
        return true;
    }

    /**
     * Transforms a particle emission at {@code (dim, x, y, z)} and delta/velocity {@code (dx, dy, dz)}
     * through {@code reg} if it lies inside a space with {@code POSED_SPACE_FLAG_AUDIO_PARTICLES}.
     * When {@code countU == 0}, {@code (dx, dy, dz)} is a directional velocity rotated by {@code R(q)};
     * otherwise it is a spread box scaled and rotated into tight world-axis extents.
     */
    public static boolean relayParticle(
        Registry reg, int dim, long countU,
        double x, double y, double z,
        double dx, double dy, double dz,
        int[] outDim, double[] outPosAndDelta6
    ) {
        if (reg == null || reg.activeSpaceCount() == 0
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)) {
            return false;
        }
        PosedSpace sp = reg.findContainingForAudioParticles(dim, x, y, z, AUDIO_PARTICLE_RELAY_MARGIN);
        if (sp == null) {
            return false;
        }
        double wx = sp.srcToWorldX(x, y, z);
        double wy = sp.srcToWorldY(x, y, z);
        double wz = sp.srcToWorldZ(x, y, z);
        double rdx;
        double rdy;
        double rdz;
        if (countU == 0L) {
            rdx = sp.rotateVecToWorldX(dx, dy, dz);
            rdy = sp.rotateVecToWorldY(dx, dy, dz);
            rdz = sp.rotateVecToWorldZ(dx, dy, dz);
        } else {
            double ax = Math.abs(dx);
            double ay = Math.abs(dy);
            double az = Math.abs(dz);
            double s = sp.scale;
            rdx = s * (Math.abs(sp.r00) * ax + Math.abs(sp.r01) * ay + Math.abs(sp.r02) * az);
            rdy = s * (Math.abs(sp.r10) * ax + Math.abs(sp.r11) * ay + Math.abs(sp.r12) * az);
            rdz = s * (Math.abs(sp.r20) * ax + Math.abs(sp.r21) * ay + Math.abs(sp.r22) * az);
        }
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)
            || !Double.isFinite(rdx) || !Double.isFinite(rdy) || !Double.isFinite(rdz)) {
            return false;
        }
        outDim[0] = sp.worldDim;
        outPosAndDelta6[0] = wx;
        outPosAndDelta6[1] = wy;
        outPosAndDelta6[2] = wz;
        outPosAndDelta6[3] = rdx;
        outPosAndDelta6[4] = rdy;
        outPosAndDelta6[5] = rdz;
        return true;
    }

    /**
     * Multi-space broad-phase + narrow-phase raycast over all spaces in {@code reg} targeting
     * {@code worldDim} with {@code POSED_SPACE_FLAG_RAYCAST}. O(1) skip when empty.
     */
    public static PosedRaycastHit raycastSpaces(
        Registry reg, int worldDim,
        double ox, double oy, double oz,
        double ndx, double ndy, double ndz,
        double maxDist,
        PosedSpaceClipper clipper
    ) {
        if (reg == null || reg.activeSpaceCount() == 0 || clipper == null || !(maxDist > 0.0d)) {
            return null;
        }
        PosedSpace[] snap = reg.snapshot;
        double bestDist = maxDist;
        PosedRaycastHit best = null;
        for (int i = 0; i < snap.length; i++) {
            PosedSpace sp = snap[i];
            if (sp.worldDim != worldDim || !sp.allowsRaycast()) {
                continue;
            }
            double tEntry = sp.rayAabbEntry(ox, oy, oz, ndx, ndy, ndz, bestDist);
            if (Double.isNaN(tEntry) || (best != null && tEntry >= bestDist)) {
                continue;
            }
            PosedRaycastHit hit = clipper.clip(sp, ox, oy, oz, ndx, ndy, ndz, bestDist);
            if (hit != null && Double.isFinite(hit.dist) && hit.dist >= 0.0d
                && (best == null ? hit.dist <= maxDist : hit.dist < bestDist)) {
                bestDist = hit.dist;
                best = hit;
            }
        }
        return best;
    }

    /** Default aggregate DDA step budget across spaces per heightmap call ({@code 32_768}). */
    public static final int HEIGHTMAP_AGGREGATE_STEP_BUDGET = 32_768;

    /**
     * Pure bounded full-voxel 3D DDA inside {@code sp}'s inclusive {@code [min, max]} block bounds.
     * Transforms the world ray into {@code sp}'s source frame, traces against {@code query}, and
     * maps the nearest hit back to {@code worldDim}. Zero Minecraft {@code <clinit>}.
     */
    public static PosedRaycastHit traceBoundedDda(
        PosedSpace sp,
        double ox, double oy, double oz,
        double ndx, double ndy, double ndz,
        double maxWorldDist,
        IntBlockQuery query
    ) {
        return traceBoundedDda(sp, ox, oy, oz, ndx, ndy, ndz, maxWorldDist, query, null);
    }

    /**
     * Pure bounded full-voxel 3D DDA inside {@code sp}'s inclusive {@code [min, max]} block bounds,
     * optionally decrementing a shared aggregate {@code stepBudget[0]} across spaces.
     */
    public static PosedRaycastHit traceBoundedDda(
        PosedSpace sp,
        double ox, double oy, double oz,
        double ndx, double ndy, double ndz,
        double maxWorldDist,
        IntBlockQuery query,
        int[] stepBudget
    ) {
        if (sp == null || query == null || !(maxWorldDist > 0.0d) || !Double.isFinite(maxWorldDist)) {
            return null;
        }
        if (stepBudget != null && stepBudget.length > 0 && stepBudget[0] <= 0) {
            return null;
        }
        double sox = sp.worldToSrcX(ox, oy, oz);
        double soy = sp.worldToSrcY(ox, oy, oz);
        double soz = sp.worldToSrcZ(ox, oy, oz);
        double sdx = sp.rotateVecToSrcX(ndx, ndy, ndz);
        double sdy = sp.rotateVecToSrcY(ndx, ndy, ndz);
        double sdz = sp.rotateVecToSrcZ(ndx, ndy, ndz);
        if (!Double.isFinite(sox) || !Double.isFinite(soy) || !Double.isFinite(soz)
            || !Double.isFinite(sdx) || !Double.isFinite(sdy) || !Double.isFinite(sdz)
            || (sdx == 0.0d && sdy == 0.0d && sdz == 0.0d)) {
            return null;
        }
        double maxSrc = maxWorldDist * sp.invScale;
        if (!(maxSrc > 0.0d) || !Double.isFinite(maxSrc)) {
            return null;
        }
        double bMinX = sp.minX, bMaxX = sp.maxX + 1.0d;
        double bMinY = sp.minY, bMaxY = sp.maxY + 1.0d;
        double bMinZ = sp.minZ, bMaxZ = sp.maxZ + 1.0d;
        double tn = -1.0e300d, tf = 1.0e300d;
        if (sdx == 0.0d) {
            if (sox < bMinX || sox > bMaxX) return null;
        } else {
            double t0 = (bMinX - sox) / sdx, t1 = (bMaxX - sox) / sdx;
            tn = Math.max(tn, Math.min(t0, t1));
            tf = Math.min(tf, Math.max(t0, t1));
        }
        if (sdy == 0.0d) {
            if (soy < bMinY || soy > bMaxY) return null;
        } else {
            double t0 = (bMinY - soy) / sdy, t1 = (bMaxY - soy) / sdy;
            tn = Math.max(tn, Math.min(t0, t1));
            tf = Math.min(tf, Math.max(t0, t1));
        }
        if (sdz == 0.0d) {
            if (soz < bMinZ || soz > bMaxZ) return null;
        } else {
            double t0 = (bMinZ - soz) / sdz, t1 = (bMaxZ - soz) / sdz;
            tn = Math.max(tn, Math.min(t0, t1));
            tf = Math.min(tf, Math.max(t0, t1));
        }
        if (tn > tf || tf < 0.0d || tn > maxSrc) {
            return null;
        }
        double tStart = Math.max(0.0d, tn);
        double tEnd = Math.min(maxSrc, tf);
        double rem = tEnd - tStart;
        double sx0 = sox + sdx * tStart;
        double sy0 = soy + sdy * tStart;
        double sz0 = soz + sdz * tStart;

        int bx = (int) Math.floor(sx0);
        if (sdx < 0.0d && sx0 == (double) bx) bx--;
        int by = (int) Math.floor(sy0);
        if (sdy < 0.0d && sy0 == (double) by) by--;
        int bz = (int) Math.floor(sz0);
        if (sdz < 0.0d && sz0 == (double) bz) bz--;
        if (bx < sp.minX && sdx > 0.0d && sx0 >= bMinX - 1.0e-9d) bx = sp.minX;
        if (bx > sp.maxX && sdx < 0.0d && sx0 <= bMaxX + 1.0e-9d) bx = sp.maxX;
        if (by < sp.minY && sdy > 0.0d && sy0 >= bMinY - 1.0e-9d) by = sp.minY;
        if (by > sp.maxY && sdy < 0.0d && sy0 <= bMaxY + 1.0e-9d) by = sp.maxY;
        if (bz < sp.minZ && sdz > 0.0d && sz0 >= bMinZ - 1.0e-9d) bz = sp.minZ;
        if (bz > sp.maxZ && sdz < 0.0d && sz0 <= bMaxZ + 1.0e-9d) bz = sp.maxZ;

        if (bx >= sp.minX && bx <= sp.maxX && by >= sp.minY && by <= sp.maxY && bz >= sp.minZ && bz <= sp.maxZ) {
            int st0 = query.getStateId(bx, by, bz);
            if (st0 != 0) {
                double lox = sx0 - bx, loy = sy0 - by, loz = sz0 - bz;
                int srcFace = 6;
                if (lox <= 1.0e-9d && sdx > 0.0d) srcFace = 4;
                else if (lox >= 1.0d - 1.0e-9d && sdx < 0.0d) srcFace = 5;
                else if (loy <= 1.0e-9d && sdy > 0.0d) srcFace = 0;
                else if (loy >= 1.0d - 1.0e-9d && sdy < 0.0d) srcFace = 1;
                else if (loz <= 1.0e-9d && sdz > 0.0d) srcFace = 2;
                else if (loz >= 1.0d - 1.0e-9d && sdz < 0.0d) srcFace = 3;
                double tWorld = tStart * sp.scale;
                double hx = ox + ndx * tWorld;
                double hy = oy + ndy * tWorld;
                double hz = oz + ndz * tWorld;
                int wFace = sp.faceToWorld(srcFace);
                return new PosedRaycastHit(
                    sp.spaceId, sp.srcDim, bx, by, bz, srcFace,
                    sp.worldDim, snapWorldBlockX(hx, wFace), snapWorldBlockY(hy, wFace), snapWorldBlockZ(hz, wFace),
                    wFace, st0, false, srcFace == 6, hx, hy, hz, tWorld
                );
            }
        }

        int stepX = sdx > 0.0d ? 1 : (sdx < 0.0d ? -1 : 0);
        int stepY = sdy > 0.0d ? 1 : (sdy < 0.0d ? -1 : 0);
        int stepZ = sdz > 0.0d ? 1 : (sdz < 0.0d ? -1 : 0);
        double tMaxX = stepX == 0 ? 1.0e300d : Math.max(0.0d, ((stepX > 0 ? bx + 1.0d : bx) - sx0) / sdx);
        double tMaxY = stepY == 0 ? 1.0e300d : Math.max(0.0d, ((stepY > 0 ? by + 1.0d : by) - sy0) / sdy);
        double tMaxZ = stepZ == 0 ? 1.0e300d : Math.max(0.0d, ((stepZ > 0 ? bz + 1.0d : bz) - sz0) / sdz);
        int maxSteps = (int) Math.min(16384.0d, Math.ceil(rem * 3.0d) + 8.0d);
        if (stepBudget != null && stepBudget.length > 0) {
            maxSteps = Math.min(maxSteps, Math.max(0, stepBudget[0]));
        }
        for (int step = 0; step < maxSteps; step++) {
            if (stepBudget != null && stepBudget.length > 0) {
                stepBudget[0]--;
            }
            double t;
            int srcFace;
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                t = tMaxX;
                bx += stepX;
                tMaxX = Math.max(0.0d, ((stepX > 0 ? bx + 1.0d : bx) - sx0) / sdx);
                srcFace = stepX > 0 ? 4 : 5;
            } else if (tMaxY <= tMaxZ) {
                t = tMaxY;
                by += stepY;
                tMaxY = Math.max(0.0d, ((stepY > 0 ? by + 1.0d : by) - sy0) / sdy);
                srcFace = stepY > 0 ? 0 : 1;
            } else {
                t = tMaxZ;
                bz += stepZ;
                tMaxZ = Math.max(0.0d, ((stepZ > 0 ? bz + 1.0d : bz) - sz0) / sdz);
                srcFace = stepZ > 0 ? 2 : 3;
            }
            if (t > rem) {
                return null;
            }
            if (bx >= sp.minX && bx <= sp.maxX && by >= sp.minY && by <= sp.maxY && bz >= sp.minZ && bz <= sp.maxZ) {
                int st = query.getStateId(bx, by, bz);
                if (st != 0) {
                    double tWorld = (tStart + t) * sp.scale;
                    double hx = ox + ndx * tWorld;
                    double hy = oy + ndy * tWorld;
                    double hz = oz + ndz * tWorld;
                    int wFace = sp.faceToWorld(srcFace);
                    return new PosedRaycastHit(
                        sp.spaceId, sp.srcDim, bx, by, bz, srcFace,
                        sp.worldDim, snapWorldBlockX(hx, wFace), snapWorldBlockY(hy, wFace), snapWorldBlockZ(hz, wFace),
                        wFace, st, false, false, hx, hy, hz, tWorld
                    );
                }
            }
        }
        return null;
    }

    /**
     * Folds posed spaces in {@code reg} targeting {@code worldDim} with {@code POSED_SPACE_FLAG_HEIGHTMAP}
     * overlapping column {@code (wx, wz)} into {@code baseY}. Returns {@code outHas[0]} = whether a height
     * is present, and the folded top Y. O(1) skip when empty.
     */
    public static int foldHeightmapSpaces(
        Registry reg, int worldDim, int wx, int wz,
        boolean hasBase, int baseY,
        PosedSpaceHeightSampler sampler,
        boolean[] outHas
    ) {
        outHas[0] = hasBase;
        if (reg == null || reg.activeSpaceCount() == 0 || sampler == null) {
            return baseY;
        }
        double cx = wx + 0.5d;
        double cz = wz + 0.5d;
        PosedSpace[] snap = reg.snapshot;
        boolean has = hasBase;
        int bestY = baseY;
        for (int i = 0; i < snap.length; i++) {
            PosedSpace sp = snap[i];
            if (sp.worldDim != worldDim || !sp.allowsHeightmap()) {
                continue;
            }
            if (has && sp.worldMaxY <= bestY) {
                continue;
            }
            if (cx < sp.worldMinX || cx > sp.worldMaxX || cz < sp.worldMinZ || cz > sp.worldMaxZ) {
                continue;
            }
            double topY = sampler.sampleTopY(sp, cx, cz);
            if (Double.isFinite(topY)) {
                int roofY = (int) Math.ceil(topY - 1.0e-6d);
                if (!has || roofY > bestY) {
                    bestY = roofY;
                    has = true;
                }
            }
        }
        outHas[0] = has;
        return bestY;
    }

    /**
     * Collects active posed spaces in {@code reg} matching {@code worldDim} with
     * {@code POSED_SPACE_FLAG_WRI_PASS}, culled by render distance and frustum ({@code viewProjColMajor16},
     * optional camera-relative {@code Proj * ViewRot}), sorted nearest-first by AABB distance squared
     * and capped to {@code min(out.length, MAX_POSED_WRI_SPACES_PER_FRAME)}. Zero heap allocations.
     */
    public static int collectVisibleWriSpaces(
        Registry reg,
        int worldDim,
        double camX, double camY, double camZ,
        double renderDistBlocks,
        float[] viewProjColMajor16,
        PosedSpace[] out,
        double[] distSqScratch
    ) {
        if (reg == null || reg.activeSpaceCount() == 0 || out == null || distSqScratch == null) {
            return 0;
        }
        int cap = Math.min(MAX_POSED_WRI_SPACES_PER_FRAME, Math.min(out.length, distSqScratch.length));
        if (cap <= 0) {
            return 0;
        }
        double maxDist = (Double.isFinite(renderDistBlocks) && renderDistBlocks > 0.0d ? renderDistBlocks : 192.0d) + 28.0d;
        double maxDistSq = maxDist * maxDist;
        boolean hasFrustum = viewProjColMajor16 != null && viewProjColMajor16.length >= 16;
        // Extract 6 frustum planes from column-major camera-relative Proj * ViewRot (a*x + b*y + c*z + d >= 0).
        double l0 = 0, l1 = 0, l2 = 0, l3 = 0;
        double r0 = 0, r1 = 0, r2 = 0, r3 = 0;
        double b0 = 0, b1 = 0, b2 = 0, b3 = 0;
        double t0 = 0, t1 = 0, t2 = 0, t3 = 0;
        double n0 = 0, n1 = 0, n2 = 0, n3 = 0;
        double f0 = 0, f1 = 0, f2 = 0, f3 = 0;
        if (hasFrustum) {
            for (int fi = 0; fi < 16; fi++) {
                if (!Float.isFinite(viewProjColMajor16[fi])) {
                    hasFrustum = false;
                    break;
                }
            }
        }
        if (hasFrustum) {
            double m00 = viewProjColMajor16[0], m01 = viewProjColMajor16[4], m02 = viewProjColMajor16[8], m03 = viewProjColMajor16[12];
            double m10 = viewProjColMajor16[1], m11 = viewProjColMajor16[5], m12 = viewProjColMajor16[9], m13 = viewProjColMajor16[13];
            double m20 = viewProjColMajor16[2], m21 = viewProjColMajor16[6], m22 = viewProjColMajor16[10], m23 = viewProjColMajor16[14];
            double m30 = viewProjColMajor16[3], m31 = viewProjColMajor16[7], m32 = viewProjColMajor16[11], m33 = viewProjColMajor16[15];
            l0 = m30 + m00; l1 = m31 + m01; l2 = m32 + m02; l3 = m33 + m03;
            r0 = m30 - m00; r1 = m31 - m01; r2 = m32 - m02; r3 = m33 - m03;
            b0 = m30 + m10; b1 = m31 + m11; b2 = m32 + m12; b3 = m33 + m13;
            t0 = m30 - m10; t1 = m31 - m11; t2 = m32 - m12; t3 = m33 - m13;
            // z <= w holds in both reverse-Z [0, 1] and standard [-1, 1] clip spaces.
            n0 = m30 - m20; n1 = m31 - m21; n2 = m32 - m22; n3 = m33 - m23;
            // Reverse-Z perspective has m23 > 0 (z_clip = near > 0 -> far plane z >= 0); standard Z uses z >= -w.
            if (m23 > 0.0d) {
                f0 = m20; f1 = m21; f2 = m22; f3 = m23;
            } else {
                f0 = m30 + m20; f1 = m31 + m21; f2 = m32 + m22; f3 = m33 + m23;
            }
        }
        PosedSpace[] snap = reg.snapshot;
        int count = 0;
        for (int i = 0; i < snap.length; i++) {
            PosedSpace sp = snap[i];
            if (sp.worldDim != worldDim || !sp.allowsWriPass()) {
                continue;
            }
            double cx = Math.clamp(camX, sp.worldMinX, sp.worldMaxX);
            double cy = Math.clamp(camY, sp.worldMinY, sp.worldMaxY);
            double cz = Math.clamp(camZ, sp.worldMinZ, sp.worldMaxZ);
            double dx = camX - cx;
            double dy = camY - cy;
            double dz = camZ - cz;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (!(distSq <= maxDistSq)) {
                continue;
            }
            if (hasFrustum) {
                double minX = sp.worldMinX - camX;
                double minY = sp.worldMinY - camY;
                double minZ = sp.worldMinZ - camZ;
                double maxX = sp.worldMaxX - camX;
                double maxY = sp.worldMaxY - camY;
                double maxZ = sp.worldMaxZ - camZ;
                if (aabbOutsidePlane(l0, l1, l2, l3, minX, minY, minZ, maxX, maxY, maxZ)
                    || aabbOutsidePlane(r0, r1, r2, r3, minX, minY, minZ, maxX, maxY, maxZ)
                    || aabbOutsidePlane(b0, b1, b2, b3, minX, minY, minZ, maxX, maxY, maxZ)
                    || aabbOutsidePlane(t0, t1, t2, t3, minX, minY, minZ, maxX, maxY, maxZ)
                    || aabbOutsidePlane(n0, n1, n2, n3, minX, minY, minZ, maxX, maxY, maxZ)
                    || aabbOutsidePlane(f0, f1, f2, f3, minX, minY, minZ, maxX, maxY, maxZ)) {
                    continue;
                }
            }
            if (count == cap && (distSq > distSqScratch[cap - 1]
                || (distSq == distSqScratch[cap - 1] && Integer.compareUnsigned(sp.spaceId, out[cap - 1].spaceId) >= 0))) {
                continue;
            }
            int pos = count < cap ? count++ : (cap - 1);
            while (pos > 0 && (distSq < distSqScratch[pos - 1]
                || (distSq == distSqScratch[pos - 1] && Integer.compareUnsigned(sp.spaceId, out[pos - 1].spaceId) < 0))) {
                out[pos] = out[pos - 1];
                distSqScratch[pos] = distSqScratch[pos - 1];
                pos--;
            }
            out[pos] = sp;
            distSqScratch[pos] = distSq;
        }
        return count;
    }

    private static boolean aabbOutsidePlane(
        double a, double b, double c, double d,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ
    ) {
        double px = a >= 0.0d ? maxX : minX;
        double py = b >= 0.0d ? maxY : minY;
        double pz = c >= 0.0d ? maxZ : minZ;
        return a * px + b * py + c * pz + d < 0.0d;
    }

    /** Thread-check-free handler for {@link ClientVfxCodec#SYNC_OP_POSED_SPACE_RENDER_POSE} (shared with unit tests). */
    public static int applyClientRenderPoseUnchecked(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.POSED_SPACE_RENDER_POSE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int spaceId = HostCallCodec.getLe32(in, 4);
        int worldDim = HostCallCodec.getLe32(in, 8);
        float scale = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        double ox = Double.longBitsToDouble(HostCallCodec.getLe64(in, 16));
        double oy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 24));
        double oz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 32));
        float qx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float qy = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        float qz = Float.intBitsToFloat(HostCallCodec.getLe32(in, 48));
        float qw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 52));
        PosedSpace updated = CLIENT.updatePose(ownerSlot, spaceId, worldDim, ox, oy, oz, qx, qy, qz, qw, scale);
        if (updated != null) {
            out[0] = 1;
        }
        return 1;
    }

    static boolean boxesOverlap(
        int aMinX, int aMinY, int aMinZ, int aMaxX, int aMaxY, int aMaxZ,
        int bMinX, int bMinY, int bMinZ, int bMaxX, int bMaxY, int bMaxZ
    ) {
        return aMinX <= bMaxX && bMinX <= aMaxX
            && aMinY <= bMaxY && bMinY <= aMaxY
            && aMinZ <= bMaxZ && bMinZ <= aMaxZ;
    }

    static boolean isValidDesc(
        int flags,
        int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
        double px, double py, double pz,
        double ox, double oy, double oz,
        float qx, float qy, float qz, float qw, float scale
    ) {
        if ((flags & ~ServerPolicyCodec.POSED_SPACE_FLAGS_MASK) != 0) {
            return false;
        }
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            return false;
        }
        if ((long) maxX - (long) minX >= ServerPolicyCodec.POSED_SPACE_MAX_SPAN
            || (long) maxY - (long) minY >= ServerPolicyCodec.POSED_SPACE_MAX_SPAN
            || (long) maxZ - (long) minZ >= ServerPolicyCodec.POSED_SPACE_MAX_SPAN) {
            return false;
        }
        if (minX < -ServerPolicyCodec.POSED_SPACE_MAX_XZ || maxX > ServerPolicyCodec.POSED_SPACE_MAX_XZ
            || minY < -ServerPolicyCodec.POSED_SPACE_MAX_Y || maxY > ServerPolicyCodec.POSED_SPACE_MAX_Y
            || minZ < -ServerPolicyCodec.POSED_SPACE_MAX_XZ || maxZ > ServerPolicyCodec.POSED_SPACE_MAX_XZ) {
            return false;
        }
        if (!Double.isFinite(px) || Math.abs(px) > ServerPolicyCodec.POSED_SPACE_MAX_XZ
            || !Double.isFinite(py) || Math.abs(py) > ServerPolicyCodec.POSED_SPACE_MAX_Y
            || !Double.isFinite(pz) || Math.abs(pz) > ServerPolicyCodec.POSED_SPACE_MAX_XZ) {
            return false;
        }
        return ServerPolicyCodec.isValidPosedSpacePose(ox, oy, oz, qx, qy, qz, qw, scale);
    }

    // -----------------------------------------------------------------------
    // ServerPolicyCodec sync-call handlers (992..994)
    // -----------------------------------------------------------------------

    static int hcUpsert(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.POSED_SPACE_UPSERT_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.POSED_SPACE_UPSERT_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        HostCallCodec.putLe32(out, 0, 0);
        if (ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return ServerPolicyCodec.POSED_SPACE_UPSERT_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.POSED_SPACE_UPSERT_RESP_BYTES;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int reqSpaceId = HostCallCodec.getLe32(in, 4);
        int flags = HostCallCodec.getLe32(in, 8);
        int srcDim = HostCallCodec.getLe32(in, 12);
        int worldDim = HostCallCodec.getLe32(in, 16);
        int minX = HostCallCodec.getLe32(in, 20);
        int minY = HostCallCodec.getLe32(in, 24);
        int minZ = HostCallCodec.getLe32(in, 28);
        int maxX = HostCallCodec.getLe32(in, 32);
        int maxY = HostCallCodec.getLe32(in, 36);
        int maxZ = HostCallCodec.getLe32(in, 40);
        double px = Double.longBitsToDouble(HostCallCodec.getLe64(in, 44));
        double py = Double.longBitsToDouble(HostCallCodec.getLe64(in, 52));
        double pz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 60));
        double ox = Double.longBitsToDouble(HostCallCodec.getLe64(in, 68));
        double oy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 76));
        double oz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 84));
        float qx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 92));
        float qy = Float.intBitsToFloat(HostCallCodec.getLe32(in, 96));
        float qz = Float.intBitsToFloat(HostCallCodec.getLe32(in, 100));
        float qw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 104));
        float scale = Float.intBitsToFloat(HostCallCodec.getLe32(in, 108));
        int sceneId = HostCallCodec.getLe32(in, 112);

        if (ad.levelForDim(srcDim) == null || ad.levelForDim(worldDim) == null) {
            return ServerPolicyCodec.POSED_SPACE_UPSERT_RESP_BYTES;
        }

        int sid = SERVER.upsert(
            ownerSlot, reqSpaceId, flags, srcDim, worldDim,
            minX, minY, minZ, maxX, maxY, maxZ,
            px, py, pz, ox, oy, oz, qx, qy, qz, qw, scale, sceneId,
            false
        );
        HostCallCodec.putLe32(out, 0, sid);
        if (sid != 0) {
            PosedSpace sp = SERVER.findById(sid);
            if (sp != null) {
                if (!ad.runtime().isDedicatedServer()) {
                    CLIENT.upsert(
                        sp.ownerSlot, sp.spaceId, sp.flags, sp.srcDim, sp.worldDim,
                        sp.minX, sp.minY, sp.minZ, sp.maxX, sp.maxY, sp.maxZ,
                        sp.srcPivotX, sp.srcPivotY, sp.srcPivotZ,
                        sp.worldOriginX, sp.worldOriginY, sp.worldOriginZ,
                        sp.qx, sp.qy, sp.qz, sp.qw, sp.scale, sp.sceneId
                    );
                }
                if (!timelineRewindInProgress) {
                    broadcastAllRemote(ad, srv, encodeMbs1Upsert(sp));
                    Mc264BlockData.syncPosedSpaceToRemotePlayers(ad, sp);
                }
            }
        }
        return ServerPolicyCodec.POSED_SPACE_UPSERT_RESP_BYTES;
    }

    private static boolean samePose(PosedSpace a, PosedSpace b) {
        if (a == null || b == null) {
            return false;
        }
        return a.worldDim == b.worldDim
            && Double.doubleToRawLongBits(a.worldOriginX) == Double.doubleToRawLongBits(b.worldOriginX)
            && Double.doubleToRawLongBits(a.worldOriginY) == Double.doubleToRawLongBits(b.worldOriginY)
            && Double.doubleToRawLongBits(a.worldOriginZ) == Double.doubleToRawLongBits(b.worldOriginZ)
            && Float.floatToRawIntBits(a.qx) == Float.floatToRawIntBits(b.qx)
            && Float.floatToRawIntBits(a.qy) == Float.floatToRawIntBits(b.qy)
            && Float.floatToRawIntBits(a.qz) == Float.floatToRawIntBits(b.qz)
            && Float.floatToRawIntBits(a.qw) == Float.floatToRawIntBits(b.qw)
            && Float.floatToRawIntBits(a.scale) == Float.floatToRawIntBits(b.scale);
    }

    static int hcUpdatePose(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.POSED_SPACE_UPDATE_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int spaceId = HostCallCodec.getLe32(in, 4);
        int worldDim = HostCallCodec.getLe32(in, 8);
        float scale = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        double ox = Double.longBitsToDouble(HostCallCodec.getLe64(in, 16));
        double oy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 24));
        double oz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 32));
        float qx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float qy = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        float qz = Float.intBitsToFloat(HostCallCodec.getLe32(in, 48));
        float qw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 52));

        if (ad.levelForDim(worldDim) == null) {
            return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
        }

        PosedSpace prev = SERVER.findById(spaceId);
        PosedSpace next = SERVER.updatePose(ownerSlot, spaceId, worldDim, ox, oy, oz, qx, qy, qz, qw, scale);
        if (next == null) {
            return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
        }
        out[0] = 1;
        if (samePose(prev, next)) {
            return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
        }
        if (!ad.runtime().isDedicatedServer()) {
            CLIENT.updatePose(ownerSlot, spaceId, worldDim, ox, oy, oz, qx, qy, qz, qw, scale);
        }
        if (!timelineRewindInProgress) {
            int tick = srv.getTickCount();
            int prevDim = prev != null ? prev.worldDim : next.worldDim;
            boolean dimChanged = prev != null && prev.worldDim != next.worldDim;
            Integer lastTick = LAST_POSE_BROADCAST_TICK.get(Integer.valueOf(spaceId));
            if (dimChanged || lastTick == null || lastTick.intValue() != tick) {
                LAST_POSE_BROADCAST_TICK.put(Integer.valueOf(spaceId), Integer.valueOf(tick));
                PENDING_POSE_PREV_DIM.remove(Integer.valueOf(spaceId));
                hasPendingPoseBroadcasts = !PENDING_POSE_PREV_DIM.isEmpty();
                if (dimChanged) {
                    broadcastAllRemote(ad, srv, encodeMbs1Pose(next));
                } else {
                    broadcastDimRemote(ad, srv, prevDim, next.worldDim, encodeMbs1Pose(next));
                }
            } else {
                PENDING_POSE_PREV_DIM.putIfAbsent(Integer.valueOf(spaceId), Integer.valueOf(prevDim));
                hasPendingPoseBroadcasts = true;
            }
        }
        return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
    }

    /** Flushes any same-tick coalesced {@code MBS1_POSED_SPACE_POSE} updates at end of server tick. */
    static void flushPendingPoseBroadcasts(Mc264Adapter ad, MinecraftServer srv) {
        if (!hasPendingPoseBroadcasts || timelineRewindInProgress || ad == null || srv == null) {
            return;
        }
        hasPendingPoseBroadcasts = false;
        if (PENDING_POSE_PREV_DIM.isEmpty()) {
            return;
        }
        for (Map.Entry<Integer, Integer> entry : PENDING_POSE_PREV_DIM.entrySet()) {
            PosedSpace cur = SERVER.findById(entry.getKey().intValue());
            if (cur == null) {
                continue;
            }
            int prevDim = entry.getValue().intValue();
            if (prevDim != cur.worldDim) {
                broadcastAllRemote(ad, srv, encodeMbs1Pose(cur));
            } else {
                broadcastDimRemote(ad, srv, prevDim, cur.worldDim, encodeMbs1Pose(cur));
            }
        }
        PENDING_POSE_PREV_DIM.clear();
    }

    static int hcFree(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.POSED_SPACE_FREE_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int spaceId = HostCallCodec.getLe32(in, 4);
        PosedSpace removed = SERVER.free(ownerSlot, spaceId);
        if (removed == null) {
            return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
        }
        out[0] = 1;
        clearServerSignSessionsForSpace(ownerSlot, spaceId);
        LAST_POSE_BROADCAST_TICK.remove(Integer.valueOf(spaceId));
        PENDING_POSE_PREV_DIM.remove(Integer.valueOf(spaceId));
        hasPendingPoseBroadcasts = !PENDING_POSE_PREV_DIM.isEmpty();
        if (!ad.runtime().isDedicatedServer()) {
            PosedSpace clientRemoved = CLIENT.free(ownerSlot, spaceId);
            if (clientRemoved != null) {
                clearActiveClientSignEditIfSpace(ownerSlot, spaceId);
                Mc264BlockData.onClientPosedSpaceFreed(ad, clientRemoved);
            }
        }
        if (!timelineRewindInProgress) {
            broadcastAllRemote(ad, srv, encodeMbs1Free(ownerSlot, spaceId));
        }
        return ServerPolicyCodec.POSED_SPACE_BOOL_RESP_BYTES;
    }

    // -----------------------------------------------------------------------
    // Lifecycle cleanup
    // -----------------------------------------------------------------------

    private static volatile boolean timelineRewindInProgress;
    private static final HashMap<Integer, Integer> LAST_POSE_BROADCAST_TICK = new HashMap<>();
    private static final LinkedHashMap<Integer, Integer> PENDING_POSE_PREV_DIM = new LinkedHashMap<>();
    private static volatile boolean hasPendingPoseBroadcasts;

    static boolean clearSlot(int slot) {
        boolean s = SERVER.clearSlot(slot);
        CLIENT.clearSlot(slot);
        clearServerSignSessionsForSlot(slot);
        clearActiveClientSignEditIfSlot(slot);
        if (s && !PENDING_POSE_PREV_DIM.isEmpty()) {
            PENDING_POSE_PREV_DIM.keySet().removeIf(id -> SERVER.findById(id.intValue()) == null);
            hasPendingPoseBroadcasts = !PENDING_POSE_PREV_DIM.isEmpty();
        }
        return s;
    }

    static void clearRemoteBySlot(int slot) {
        clearRemoteBySlot(null, slot);
    }

    static void clearRemoteBySlot(Mc264Adapter ad, int slot) {
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return;
        }
        synchronized (CLIENT_SYNC_LOCK) {
            CLIENT.clearSlot(slot);
            clearActiveClientSignEditIfSlot(slot);
            byte[] payload = new byte[5];
            payload[0] = HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_CLEAR_SLOT;
            HostCallCodec.putLe32(payload, 1, slot);
            mirrorClientToNative(ad, payload);
        }
    }

    static void clearRemoteClient() {
        clearRemoteClient(null);
    }

    static void clearRemoteClient(Mc264Adapter ad) {
        synchronized (CLIENT_SYNC_LOCK) {
            CLIENT.clearAll();
            clientBlockEventCount = 0;
            activeClientSignEdit = null;
            mirrorClientToNative(ad, new byte[] { HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_CLEAR_ALL });
        }
    }

    static void onPlayerLeave(UUID playerUuid) {
        if (playerUuid != null) {
            LAST_SYNCED_DIM.remove(playerUuid);
            ACTIVE_SERVER_SIGN_EDITS.remove(playerUuid);
        }
    }

    static void clearAll() {
        timelineRewindInProgress = false;
        LAST_POSE_BROADCAST_TICK.clear();
        PENDING_POSE_PREV_DIM.clear();
        hasPendingPoseBroadcasts = false;
        serverBlockEventTick = -1;
        serverBlockEventCount = 0;
        ACTIVE_SERVER_SIGN_EDITS.clear();
        activeClientSignEdit = null;
        SERVER.clearAll();
        synchronized (CLIENT_SYNC_LOCK) {
            CLIENT.clearAll();
            clientBlockEventCount = 0;
        }
        LAST_SYNCED_DIM.clear();
    }

    /** Saved pre-rewind state so failed {@code CTL_RESTORE} restores posed spaces cleanly. */
    record RewindBackup(PosedSpace[] serverSpaces, PosedSpace[] clientSpaces) {}

    /**
     * Snapshots and clears posed spaces before native {@code CTL_RESTORE} (preserving monotonic
     * {@code nextSpaceId} to prevent ABA ID reuse across rewinds) and suppresses remote
     * {@code MBS1} broadcasts until {@link #commitTimelineRewind} or {@link #rollbackTimelineRewind}.
     */
    static RewindBackup beginTimelineRewind() {
        timelineRewindInProgress = true;
        ACTIVE_SERVER_SIGN_EDITS.clear();
        activeClientSignEdit = null;
        LAST_POSE_BROADCAST_TICK.clear();
        PENDING_POSE_PREV_DIM.clear();
        hasPendingPoseBroadcasts = false;
        PosedSpace[] prevServer = SERVER.clearForRewindLocked();
        PosedSpace[] prevClient;
        synchronized (CLIENT_SYNC_LOCK) {
            prevClient = CLIENT.clearForRewindLocked();
        }
        return new RewindBackup(prevServer, prevClient);
    }

    /** Restores posed spaces if native {@code CTL_RESTORE} failed ({@code rc < 1}) or threw. */
    static void rollbackTimelineRewind(RewindBackup backup) {
        try {
            if (backup == null) {
                return;
            }
            SERVER.restoreFromSnapshot(backup.serverSpaces());
            synchronized (CLIENT_SYNC_LOCK) {
                CLIENT.restoreFromSnapshot(backup.clientSpaces());
            }
        } finally {
            timelineRewindInProgress = false;
        }
    }

    /**
     * Finalizes a succeeded timeline rewind: broadcasts {@code MBS1_POSED_SPACE_FREE} for all
     * pre-rewind spaces first, then broadcasts {@code MBS1_POSED_SPACE_UPSERT} for all restored
     * spaces so remote clients never reject overlapping re-allocated IDs, and mirrors client-side
     * clear/re-upserts to native.
     */
    static void commitTimelineRewind(RewindBackup backup, Mc264Adapter ad, MinecraftServer srv) {
        timelineRewindInProgress = false;
        LAST_SYNCED_DIM.clear();
        if (ad != null && srv != null) {
            if (backup != null && backup.serverSpaces().length > 0) {
                for (PosedSpace old : backup.serverSpaces()) {
                    broadcastAllRemote(ad, srv, encodeMbs1Free(old.ownerSlot, old.spaceId));
                }
            }
            PosedSpace[] restoredServer = SERVER.snapshotAll();
            for (PosedSpace sp : restoredServer) {
                broadcastAllRemote(ad, srv, encodeMbs1Upsert(sp));
            }
        }
        synchronized (CLIENT_SYNC_LOCK) {
            mirrorClientToNative(ad, new byte[] { HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_CLEAR_ALL });
            PosedSpace[] postClient = CLIENT.snapshotAll();
            for (PosedSpace sp : postClient) {
                byte[] frame = encodeMbs1Upsert(sp);
                byte[] payload = new byte[117];
                payload[0] = HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_UPSERT;
                System.arraycopy(frame, MBS1_HDR, payload, 1, 116);
                mirrorClientToNative(ad, payload);
            }
        }
    }

    // -----------------------------------------------------------------------
    // S2C MBS1 sync for clients tracking overlapping world chunks
    // -----------------------------------------------------------------------

    static byte[] encodeMbs1Upsert(PosedSpace sp) {
        byte[] b = new byte[HostCallCodec.MBS1_POSED_SPACE_UPSERT_BYTES];
        writeMbs1Header(b, HostCallCodec.MBS1_POSED_SPACE_UPSERT);
        HostCallCodec.putLe32(b, 8, sp.ownerSlot);
        HostCallCodec.putLe32(b, 12, sp.spaceId);
        HostCallCodec.putLe32(b, 16, sp.flags);
        HostCallCodec.putLe32(b, 20, sp.srcDim);
        HostCallCodec.putLe32(b, 24, sp.worldDim);
        HostCallCodec.putLe32(b, 28, sp.minX);
        HostCallCodec.putLe32(b, 32, sp.minY);
        HostCallCodec.putLe32(b, 36, sp.minZ);
        HostCallCodec.putLe32(b, 40, sp.maxX);
        HostCallCodec.putLe32(b, 44, sp.maxY);
        HostCallCodec.putLe32(b, 48, sp.maxZ);
        HostCallCodec.putLe64(b, 52, Double.doubleToRawLongBits(sp.srcPivotX));
        HostCallCodec.putLe64(b, 60, Double.doubleToRawLongBits(sp.srcPivotY));
        HostCallCodec.putLe64(b, 68, Double.doubleToRawLongBits(sp.srcPivotZ));
        HostCallCodec.putLe64(b, 76, Double.doubleToRawLongBits(sp.worldOriginX));
        HostCallCodec.putLe64(b, 84, Double.doubleToRawLongBits(sp.worldOriginY));
        HostCallCodec.putLe64(b, 92, Double.doubleToRawLongBits(sp.worldOriginZ));
        HostCallCodec.putLe32(b, 100, Float.floatToRawIntBits(sp.qx));
        HostCallCodec.putLe32(b, 104, Float.floatToRawIntBits(sp.qy));
        HostCallCodec.putLe32(b, 108, Float.floatToRawIntBits(sp.qz));
        HostCallCodec.putLe32(b, 112, Float.floatToRawIntBits(sp.qw));
        HostCallCodec.putLe32(b, 116, Float.floatToRawIntBits(sp.scale));
        HostCallCodec.putLe32(b, 120, sp.sceneId);
        return b;
    }

    static byte[] encodeMbs1Pose(PosedSpace sp) {
        byte[] b = new byte[HostCallCodec.MBS1_POSED_SPACE_POSE_BYTES];
        writeMbs1Header(b, HostCallCodec.MBS1_POSED_SPACE_POSE);
        HostCallCodec.putLe32(b, 8, sp.ownerSlot);
        HostCallCodec.putLe32(b, 12, sp.spaceId);
        HostCallCodec.putLe32(b, 16, sp.worldDim);
        HostCallCodec.putLe32(b, 20, Float.floatToRawIntBits(sp.scale));
        HostCallCodec.putLe64(b, 24, Double.doubleToRawLongBits(sp.worldOriginX));
        HostCallCodec.putLe64(b, 32, Double.doubleToRawLongBits(sp.worldOriginY));
        HostCallCodec.putLe64(b, 40, Double.doubleToRawLongBits(sp.worldOriginZ));
        HostCallCodec.putLe32(b, 48, Float.floatToRawIntBits(sp.qx));
        HostCallCodec.putLe32(b, 52, Float.floatToRawIntBits(sp.qy));
        HostCallCodec.putLe32(b, 56, Float.floatToRawIntBits(sp.qz));
        HostCallCodec.putLe32(b, 60, Float.floatToRawIntBits(sp.qw));
        return b;
    }

    static byte[] encodeMbs1Free(int ownerSlot, int spaceId) {
        byte[] b = new byte[HostCallCodec.MBS1_POSED_SPACE_FREE_BYTES];
        writeMbs1Header(b, HostCallCodec.MBS1_POSED_SPACE_FREE);
        HostCallCodec.putLe32(b, 8, ownerSlot);
        HostCallCodec.putLe32(b, 12, spaceId);
        return b;
    }

    static byte[] encodeMbs1BlockEvent(
        int ownerSlot, int spaceId, int srcX, int srcY, int srcZ, int blockId, int b0, int b1
    ) {
        byte[] b = new byte[HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT_BYTES];
        writeMbs1Header(b, HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT);
        HostCallCodec.putLe32(b, 8, ownerSlot);
        HostCallCodec.putLe32(b, 12, spaceId);
        HostCallCodec.putLe32(b, 16, srcX);
        HostCallCodec.putLe32(b, 20, srcY);
        HostCallCodec.putLe32(b, 24, srcZ);
        HostCallCodec.putLe32(b, 28, blockId);
        HostCallCodec.putLe32(b, 32, b0);
        HostCallCodec.putLe32(b, 36, b1);
        return b;
    }

    private static int serverBlockEventTick = -1;
    private static int serverBlockEventCount;
    private static int clientBlockEventCount;

    /** Resets the per-client-tick cap on incoming {@code MBS1_POSED_SPACE_BLOCK_EVENT} frames. */
    static void beginClientBlockEventTick() {
        synchronized (CLIENT_SYNC_LOCK) {
            clientBlockEventCount = 0;
        }
    }

    /** Consumes one slot from the per-server-tick relay budget; returns {@code false} when exhausted. */
    static boolean tryConsumeServerBlockEventBudget(int serverTick) {
        if (serverTick != serverBlockEventTick) {
            serverBlockEventTick = serverTick;
            serverBlockEventCount = 0;
        }
        if (serverBlockEventCount >= HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT_MAX_PER_TICK) {
            return false;
        }
        serverBlockEventCount++;
        return true;
    }

    /** Consumes one slot from the per-client-tick apply budget; returns {@code false} when exhausted. */
    static boolean tryConsumeClientBlockEventBudget() {
        synchronized (CLIENT_SYNC_LOCK) {
            if (clientBlockEventCount >= HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT_MAX_PER_TICK) {
                return false;
            }
            clientBlockEventCount++;
            return true;
        }
    }

    /** Pure decoder for {@link HostCallCodec#MBS1_POSED_SPACE_BLOCK_EVENT} (8 ints into {@code out8}). */
    static boolean decodeMbs1BlockEvent(byte[] data, int[] out8) {
        if (data == null || data.length != HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT_BYTES
            || out8 == null || out8.length < 8) {
            return false;
        }
        int ownerSlot = HostCallCodec.getLe32(data, 8);
        int spaceId = HostCallCodec.getLe32(data, 12);
        int blockId = HostCallCodec.getLe32(data, 28);
        if (ownerSlot < 0 || spaceId == 0 || blockId < 0) {
            return false;
        }
        out8[0] = ownerSlot;
        out8[1] = spaceId;
        out8[2] = HostCallCodec.getLe32(data, 16);
        out8[3] = HostCallCodec.getLe32(data, 20);
        out8[4] = HostCallCodec.getLe32(data, 24);
        out8[5] = blockId;
        out8[6] = HostCallCodec.getLe32(data, 32);
        out8[7] = HostCallCodec.getLe32(data, 36);
        return true;
    }

    static boolean applyRemoteBlockEventFrame(Mc264Adapter ad, byte[] data) {
        int[] f = new int[8];
        if (!decodeMbs1BlockEvent(data, f)) {
            return false;
        }
        if (ad == null || !tryConsumeClientBlockEventBudget()) {
            return false;
        }
        ad.dispatchLocalPosedSpaceBlockEvent(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7]);
        return true;
    }

    /**
     * Relays a server-side {@code ClientboundBlockEventPacket} to clients viewing any registered
     * posed space containing {@code (dimKey, pos)} with a linked {@code sceneId != 0}.
     * Dedicated-server safe: never touches client classes directly.
     */
    static void relayBlockEvent(
        net.minecraft.server.players.PlayerList playerList,
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey,
        double baseRadius,
        net.minecraft.network.protocol.game.ClientboundBlockEventPacket pkt
    ) {
        if (timelineRewindInProgress || playerList == null || dimKey == null || pkt == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        MinecraftServer srv = playerList.getServer();
        if (srv == null) {
            return;
        }
        ServerLevel srcLevel = srv.getLevel(dimKey);
        if (srcLevel == null) {
            return;
        }
        int srcDim = Mc264Adapter.dimensionId(srcLevel);
        net.minecraft.core.BlockPos pos = pkt.getPos();
        if (pos == null) {
            return;
        }
        int bx = pos.getX();
        int by = pos.getY();
        int bz = pos.getZ();
        PosedSpace[] snap = SERVER.snapshotAll();
        if (snap.length == 0) {
            return;
        }
        int blockId = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getId(pkt.getBlock());
        if (blockId < 0) {
            return;
        }
        int b0 = pkt.getB0();
        int b1 = pkt.getB1();
        double radBase = Double.isFinite(baseRadius) && baseRadius > 0.0d ? baseRadius : 64.0d;
        boolean dedicated = ad.runtime().isDedicatedServer();
        int serverTick = srv.getTickCount();
        List<ServerPlayer> players = playerList.getPlayers();
        for (int i = 0; i < snap.length; i++) {
            PosedSpace sp = snap[i];
            if (sp.srcDim != srcDim || sp.sceneId == 0
                || bx < sp.minX || bx > sp.maxX
                || by < sp.minY || by > sp.maxY
                || bz < sp.minZ || bz > sp.maxZ) {
                continue;
            }
            if (!tryConsumeServerBlockEventBudget(serverTick)) {
                return;
            }
            double wx = sp.srcToWorldX(bx + 0.5d, by + 0.5d, bz + 0.5d);
            double wy = sp.srcToWorldY(bx + 0.5d, by + 0.5d, bz + 0.5d);
            double wz = sp.srcToWorldZ(bx + 0.5d, by + 0.5d, bz + 0.5d);
            if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)) {
                continue;
            }
            double r = radBase * Math.max(1.0d, (double) sp.scale);
            double rSq = r * r;
            ServerLevel worldLevel = ad.levelForDim(sp.worldDim);
            if (worldLevel == null) {
                continue;
            }
            ClientboundCustomPayloadPacket netPkt = null;
            for (int pi = 0; pi < players.size(); pi++) {
                ServerPlayer player = players.get(pi);
                if (player == null || player.level() != worldLevel) {
                    continue;
                }
                double dx = player.getX() - wx;
                double dy = player.getY() - wy;
                double dz = player.getZ() - wz;
                if (dx * dx + dy * dy + dz * dz >= rSq) {
                    continue;
                }
                if (!dedicated && srv.isSingleplayerOwner(player.nameAndId())) {
                    ad.dispatchLocalPosedSpaceBlockEvent(sp.ownerSlot, sp.spaceId, bx, by, bz, blockId, b0, b1);
                    continue;
                }
                if (player.connection == null) {
                    continue;
                }
                if (netPkt == null) {
                    byte[] frame = encodeMbs1BlockEvent(sp.ownerSlot, sp.spaceId, bx, by, bz, blockId, b0, b1);
                    netPkt = new ClientboundCustomPayloadPacket(
                        new MarrowPayload(MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC), frame)
                    );
                }
                player.connection.send(netPkt);
            }
        }
    }

    static boolean applyRemoteUpsertFrame(byte[] data) {
        return applyRemoteUpsertFrame(null, data);
    }

    static boolean applyRemoteUpsertFrame(Mc264Adapter ad, byte[] data) {
        if (data == null || data.length != HostCallCodec.MBS1_POSED_SPACE_UPSERT_BYTES) {
            return false;
        }
        int ownerSlot = HostCallCodec.getLe32(data, 8);
        int spaceId = HostCallCodec.getLe32(data, 12);
        if (spaceId == 0) {
            return false;
        }
        int flags = HostCallCodec.getLe32(data, 16);
        int srcDim = HostCallCodec.getLe32(data, 20);
        int worldDim = HostCallCodec.getLe32(data, 24);
        int minX = HostCallCodec.getLe32(data, 28);
        int minY = HostCallCodec.getLe32(data, 32);
        int minZ = HostCallCodec.getLe32(data, 36);
        int maxX = HostCallCodec.getLe32(data, 40);
        int maxY = HostCallCodec.getLe32(data, 44);
        int maxZ = HostCallCodec.getLe32(data, 48);
        double px = Double.longBitsToDouble(HostCallCodec.getLe64(data, 52));
        double py = Double.longBitsToDouble(HostCallCodec.getLe64(data, 60));
        double pz = Double.longBitsToDouble(HostCallCodec.getLe64(data, 68));
        double ox = Double.longBitsToDouble(HostCallCodec.getLe64(data, 76));
        double oy = Double.longBitsToDouble(HostCallCodec.getLe64(data, 84));
        double oz = Double.longBitsToDouble(HostCallCodec.getLe64(data, 92));
        float qx = Float.intBitsToFloat(HostCallCodec.getLe32(data, 100));
        float qy = Float.intBitsToFloat(HostCallCodec.getLe32(data, 104));
        float qz = Float.intBitsToFloat(HostCallCodec.getLe32(data, 108));
        float qw = Float.intBitsToFloat(HostCallCodec.getLe32(data, 112));
        float scale = Float.intBitsToFloat(HostCallCodec.getLe32(data, 116));
        int sceneId = HostCallCodec.getLe32(data, 120);
        synchronized (CLIENT_SYNC_LOCK) {
            boolean ok = CLIENT.upsert(
                ownerSlot, spaceId, flags, srcDim, worldDim,
                minX, minY, minZ, maxX, maxY, maxZ,
                px, py, pz, ox, oy, oz, qx, qy, qz, qw, scale, sceneId
            ) != 0;
            if (ok) {
                byte[] payload = new byte[117];
                payload[0] = HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_UPSERT;
                System.arraycopy(data, MBS1_HDR, payload, 1, 116);
                mirrorClientToNative(ad, payload);
            }
            return ok;
        }
    }

    static boolean applyRemotePoseFrame(byte[] data) {
        return applyRemotePoseFrame(null, data);
    }

    static boolean applyRemotePoseFrame(Mc264Adapter ad, byte[] data) {
        if (data == null || data.length != HostCallCodec.MBS1_POSED_SPACE_POSE_BYTES) {
            return false;
        }
        int ownerSlot = HostCallCodec.getLe32(data, 8);
        int spaceId = HostCallCodec.getLe32(data, 12);
        int worldDim = HostCallCodec.getLe32(data, 16);
        float scale = Float.intBitsToFloat(HostCallCodec.getLe32(data, 20));
        double ox = Double.longBitsToDouble(HostCallCodec.getLe64(data, 24));
        double oy = Double.longBitsToDouble(HostCallCodec.getLe64(data, 32));
        double oz = Double.longBitsToDouble(HostCallCodec.getLe64(data, 40));
        float qx = Float.intBitsToFloat(HostCallCodec.getLe32(data, 48));
        float qy = Float.intBitsToFloat(HostCallCodec.getLe32(data, 52));
        float qz = Float.intBitsToFloat(HostCallCodec.getLe32(data, 56));
        float qw = Float.intBitsToFloat(HostCallCodec.getLe32(data, 60));
        synchronized (CLIENT_SYNC_LOCK) {
            boolean ok = CLIENT.updatePose(ownerSlot, spaceId, worldDim, ox, oy, oz, qx, qy, qz, qw, scale) != null;
            if (ok) {
                byte[] payload = new byte[57];
                payload[0] = HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_POSE;
                System.arraycopy(data, MBS1_HDR, payload, 1, 56);
                mirrorClientToNative(ad, payload);
            }
            return ok;
        }
    }

    static boolean applyRemoteFreeFrame(byte[] data) {
        return applyRemoteFreeFrame(null, data);
    }

    static boolean applyRemoteFreeFrame(Mc264Adapter ad, byte[] data) {
        if (data == null || data.length != HostCallCodec.MBS1_POSED_SPACE_FREE_BYTES) {
            return false;
        }
        int ownerSlot = HostCallCodec.getLe32(data, 8);
        int spaceId = HostCallCodec.getLe32(data, 12);
        PosedSpace removed;
        synchronized (CLIENT_SYNC_LOCK) {
            removed = CLIENT.free(ownerSlot, spaceId);
            if (removed == null) {
                return false;
            }
            clearActiveClientSignEditIfSpace(ownerSlot, spaceId);
            byte[] payload = new byte[9];
            payload[0] = HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_FREE;
            System.arraycopy(data, MBS1_HDR, payload, 1, 8);
            mirrorClientToNative(ad, payload);
        }
        Mc264BlockData.onClientPosedSpaceFreed(ad, removed);
        return true;
    }

    private static void mirrorClientToNative(Mc264Adapter ad, byte[] payload) {
        Consumer<byte[]> sink = testClientSyncSink;
        if (sink != null) {
            sink.accept(payload);
        }
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt != null) {
            rt.syncClientPosedSpace(payload);
        }
    }

    static void syncAllToPlayer(ServerPlayer sp) {
        if (sp == null || sp.connection == null || SERVER.activeSpaceCount() == 0) {
            return;
        }
        ServerLevel level = sp.level();
        if (level != null) {
            MinecraftServer srv = level.getServer();
            if (srv != null && !srv.isDedicatedServer() && srv.isSingleplayerOwner(sp.nameAndId())) {
                return;
            }
            LAST_SYNCED_DIM.put(sp.getUUID(), Integer.valueOf(Mc264Adapter.dimensionId(level)));
        }
        PosedSpace[] snap = SERVER.snapshotAll();
        for (int i = 0; i < snap.length; i++) {
            byte[] frame = encodeMbs1Upsert(snap[i]);
            sp.connection.send(new ClientboundCustomPayloadPacket(
                new MarrowPayload(MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC), frame)
            ));
        }
    }

    /**
     * Broadcasts lifecycle posed-space frames ({@code UPSERT}, {@code FREE}, or cross-dimension
     * {@code POSE}) to every online remote player regardless of dimension or tracked chunks,
     * matching {@link #syncAllToPlayer(ServerPlayer)} (bounded by {@code <= 1024} spaces).
     */
    private static void broadcastAllRemote(Mc264Adapter ad, MinecraftServer srv, byte[] frame) {
        if (ad == null || srv == null || frame == null || !Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            return;
        }
        List<ServerPlayer> players = srv.getPlayerList().getPlayers();
        boolean dedicated = ad.runtime().isDedicatedServer();
        ClientboundCustomPayloadPacket pkt = null;
        for (int i = 0; i < players.size(); i++) {
            ServerPlayer player = players.get(i);
            if (player == null || player.connection == null) {
                continue;
            }
            if (!dedicated && srv.isSingleplayerOwner(player.nameAndId())) {
                continue;
            }
            if (pkt == null) {
                pkt = new ClientboundCustomPayloadPacket(
                    new MarrowPayload(MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC), frame)
                );
            }
            player.connection.send(pkt);
        }
    }

    /**
     * Re-syncs posed spaces targeting {@code sp.level()}'s dimension on player teleports /
     * dimension transitions so clients that were in another dimension during pose updates never
     * see stale poses upon arrival. Zero-cost when {@code SERVER.activeSpaceCount() == 0}.
     */
    static void syncDimensionToPlayerIfActive(ServerPlayer sp) {
        if (sp == null || sp.connection == null || SERVER.activeSpaceCount() == 0) {
            return;
        }
        ServerLevel level = sp.level();
        if (level == null) {
            return;
        }
        MinecraftServer srv = level.getServer();
        if (srv != null && !srv.isDedicatedServer() && srv.isSingleplayerOwner(sp.nameAndId())) {
            return;
        }
        int dim = Mc264Adapter.dimensionId(level);
        Integer prev = LAST_SYNCED_DIM.put(sp.getUUID(), Integer.valueOf(dim));
        if (prev != null && prev.intValue() == dim) {
            return;
        }
        PosedSpace[] snap = SERVER.snapshotAll();
        for (int i = 0; i < snap.length; i++) {
            if (snap[i].worldDim == dim) {
                byte[] frame = encodeMbs1Pose(snap[i]);
                sp.connection.send(new ClientboundCustomPayloadPacket(
                    new MarrowPayload(MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC), frame)
                ));
            }
        }
    }

    /**
     * Broadcasts {@code MBS1_POSED_SPACE_POSE} to every online remote player currently in
     * {@code prevWorldDim} or {@code nextWorldDim}. Avoids both frozen ghost poses on departure
     * and permanently stale poses when a player later walks into view, while keeping players in
     * other dimensions free of pose traffic until they enter the dimension.
     */
    private static void broadcastDimRemote(
        Mc264Adapter ad, MinecraftServer srv, int prevWorldDim, int nextWorldDim, byte[] frame
    ) {
        if (ad == null || srv == null || frame == null || !Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            return;
        }
        ServerLevel prevLevel = ad.levelForDim(prevWorldDim);
        ServerLevel nextLevel = nextWorldDim == prevWorldDim ? prevLevel : ad.levelForDim(nextWorldDim);
        if (prevLevel == null && nextLevel == null) {
            return;
        }
        List<ServerPlayer> players = srv.getPlayerList().getPlayers();
        boolean dedicated = ad.runtime().isDedicatedServer();
        ClientboundCustomPayloadPacket pkt = null;
        for (int i = 0; i < players.size(); i++) {
            ServerPlayer player = players.get(i);
            if (player == null || player.connection == null) {
                continue;
            }
            ServerLevel pl = player.level();
            if (pl != nextLevel && pl != prevLevel) {
                continue;
            }
            if (!dedicated && srv.isSingleplayerOwner(player.nameAndId())) {
                continue;
            }
            if (pkt == null) {
                pkt = new ClientboundCustomPayloadPacket(
                    new MarrowPayload(MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC), frame)
                );
            }
            player.connection.send(pkt);
        }
    }

    // -----------------------------------------------------------------------
    // Native Vanilla Menu Reach & Sign Editing in Posed Spaces
    // -----------------------------------------------------------------------

    /**
     * Pure zero-allocation world-space interaction range check for block {@code (bx, by, bz)}
     * inside {@code sp}, matching vanilla {@code Player.isWithinBlockInteractionRange(pos, buffer)}
     * at identity pose.
     */
    public static boolean isWithinPosedBlockRange(
        double eyeX, double eyeY, double eyeZ,
        double blockInteractionRange, double buffer,
        PosedSpace sp, int bx, int by, int bz
    ) {
        if (sp == null
            || !Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)
            || !Double.isFinite(blockInteractionRange) || !Double.isFinite(buffer)) {
            return false;
        }
        double maxRange = blockInteractionRange + buffer;
        if (!Double.isFinite(maxRange) || maxRange <= 0.0d) {
            return false;
        }
        double wx = sp.srcToWorldX(bx + 0.5d, by + 0.5d, bz + 0.5d);
        double wy = sp.srcToWorldY(bx + 0.5d, by + 0.5d, bz + 0.5d);
        double wz = sp.srcToWorldZ(bx + 0.5d, by + 0.5d, bz + 0.5d);
        double half = 0.5d * sp.scale;
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)
            || !Double.isFinite(half) || half <= 0.0d) {
            return false;
        }
        double dx = Math.max(Math.max((wx - half) - eyeX, 0.0d), eyeX - (wx + half));
        double dy = Math.max(Math.max((wy - half) - eyeY, 0.0d), eyeY - (wy + half));
        double dz = Math.max(Math.max((wz - half) - eyeZ, 0.0d), eyeZ - (wz + half));
        double distSq = dx * dx + dy * dy + dz * dz;
        return Double.isFinite(distSq) && distSq < maxRange * maxRange;
    }

    /**
     * Pure menu-reach verdict against {@code reg}: returns {@code 1} if {@code (targetDim, bx, by, bz)}
     * lies in a posed space with {@code POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH} targeting
     * {@code playerDim} and within world-space reach, {@code 0} if denied (out of reach, wrong
     * dimension, freed space, or flag disabled on a cross-dimension menu), or {@code -1} to fall
     * through to vanilla same-dimension reach.
     */
    public static int evalMenuReachInRegistry(
        Registry reg, int targetDim, int playerDim,
        int bx, int by, int bz,
        double eyeX, double eyeY, double eyeZ,
        double blockInteractionRange, double buffer
    ) {
        if (reg != null && reg.activeSpaceCount() > 0) {
            PosedSpace sp = reg.findContainingForMenuReach(targetDim, playerDim, bx, by, bz);
            if (sp != null) {
                return isWithinPosedBlockRange(
                    eyeX, eyeY, eyeZ, blockInteractionRange, buffer, sp, bx, by, bz
                ) ? 1 : 0;
            }
        }
        return targetDim != playerDim ? 0 : -1;
    }

    /**
     * Redirect hook for {@code Player.isWithinBlockInteractionRange(BlockPos, double)} inside
     * {@code Container.stillValidBlockEntity}, {@code AbstractContainerMenu.lambda$stillValid$0},
     * and {@code ItemCombinerMenu.lambda$stillValid$0}.
     */
    public static boolean isWithinBlockInteractionRangeForLevel(
        net.minecraft.world.entity.player.Player player,
        net.minecraft.core.BlockPos pos,
        double buffer,
        net.minecraft.world.level.Level targetLevel
    ) {
        if (player == null || pos == null || targetLevel == null) {
            return false;
        }
        net.minecraft.world.level.Level playerLevel = player.level();
        if (playerLevel == null) {
            return false;
        }
        Registry reg = targetLevel.isClientSide() ? CLIENT : SERVER;
        if (reg.activeSpaceCount() == 0) {
            if (targetLevel != playerLevel) {
                return false;
            }
            return player.isWithinBlockInteractionRange(pos, buffer);
        }
        int targetDim = Mc264Adapter.dimensionId(targetLevel);
        int playerDim = Mc264Adapter.dimensionId(playerLevel);
        net.minecraft.world.phys.Vec3 eye = player.getEyePosition();
        int verdict = evalMenuReachInRegistry(
            reg, targetDim, playerDim,
            pos.getX(), pos.getY(), pos.getZ(),
            eye.x, eye.y, eye.z,
            player.blockInteractionRange(), buffer
        );
        if (verdict >= 0) {
            return verdict == 1;
        }
        if (targetLevel != playerLevel) {
            return false;
        }
        return player.isWithinBlockInteractionRange(pos, buffer);
    }

    /** Encodes a {@link HostCallCodec#MBS1_POSED_SPACE_SIGN_OPEN} S2C frame ({@code 32 B}). */
    static byte[] encodeMbs1SignOpen(
        int ownerSlot, int spaceId, int srcX, int srcY, int srcZ, boolean isFront
    ) {
        byte[] b = new byte[HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN_BYTES];
        writeMbs1Header(b, HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN);
        HostCallCodec.putLe32(b, 8, ownerSlot);
        HostCallCodec.putLe32(b, 12, spaceId);
        HostCallCodec.putLe32(b, 16, srcX);
        HostCallCodec.putLe32(b, 20, srcY);
        HostCallCodec.putLe32(b, 24, srcZ);
        HostCallCodec.putLe32(b, 28, isFront ? HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN_FLAG_FRONT : 0);
        return b;
    }

    /** Pure decoder for {@link HostCallCodec#MBS1_POSED_SPACE_SIGN_OPEN} (6 ints into {@code out6}). */
    static boolean decodeMbs1SignOpen(byte[] data, int[] out6) {
        if (data == null || data.length != HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN_BYTES
            || out6 == null || out6.length < 6) {
            return false;
        }
        int ownerSlot = HostCallCodec.getLe32(data, 8);
        int spaceId = HostCallCodec.getLe32(data, 12);
        int flags = HostCallCodec.getLe32(data, 28);
        if (ownerSlot < 0 || spaceId == 0
            || (flags & ~HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN_FLAG_FRONT) != 0) {
            return false;
        }
        out6[0] = ownerSlot;
        out6[1] = spaceId;
        out6[2] = HostCallCodec.getLe32(data, 16);
        out6[3] = HostCallCodec.getLe32(data, 20);
        out6[4] = HostCallCodec.getLe32(data, 24);
        out6[5] = flags;
        return true;
    }

    static boolean applyRemoteSignOpenFrame(Mc264Adapter ad, byte[] data) {
        int[] f = new int[6];
        if (!decodeMbs1SignOpen(data, f)) {
            return false;
        }
        if (ad == null) {
            return false;
        }
        boolean isFront = (f[5] & HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN_FLAG_FRONT) != 0;
        ad.dispatchLocalPosedSpaceSignOpen(f[0], f[1], f[2], f[3], f[4], isFront);
        return true;
    }

    static void recordServerSignSession(UUID playerUuid, PosedSignEditSession session) {
        if (playerUuid == null) {
            return;
        }
        if (session == null) {
            ACTIVE_SERVER_SIGN_EDITS.remove(playerUuid);
        } else {
            ACTIVE_SERVER_SIGN_EDITS.put(playerUuid, session);
        }
    }

    static PosedSignEditSession peekServerSignSession(UUID playerUuid) {
        return playerUuid != null ? ACTIVE_SERVER_SIGN_EDITS.get(playerUuid) : null;
    }

    static PosedSignEditSession consumeServerSignSession(UUID playerUuid) {
        return playerUuid != null ? ACTIVE_SERVER_SIGN_EDITS.remove(playerUuid) : null;
    }

    /**
     * Pure validator for an incoming posed-space sign update against {@code session} and {@code reg}.
     * Rejects mismatched position/side, freed or unflagged space, out-of-bounds source pos, wrong
     * player dimension, or out-of-reach world-space distance.
     */
    static boolean validateServerSignUpdate(
        Registry reg,
        PosedSignEditSession session,
        int pktX, int pktY, int pktZ, boolean pktIsFront,
        int playerDim,
        double eyeX, double eyeY, double eyeZ,
        double blockInteractionRange
    ) {
        if (reg == null || session == null) {
            return false;
        }
        if (pktX != session.srcX || pktY != session.srcY || pktZ != session.srcZ
            || pktIsFront != session.isFront) {
            return false;
        }
        PosedSpace sp = reg.findById(session.spaceId);
        if (sp == null || sp.ownerSlot != session.ownerSlot
            || !sp.allowsAliasOpenMenuReach()
            || sp.worldDim != playerDim
            || !sp.containsBlock(session.srcDim, session.srcX, session.srcY, session.srcZ)) {
            return false;
        }
        return isWithinPosedBlockRange(
            eyeX, eyeY, eyeZ, blockInteractionRange, 4.0d, sp, session.srcX, session.srcY, session.srcZ
        );
    }

    static void clearServerSignSessionsForSpace(int ownerSlot, int spaceId) {
        if (ACTIVE_SERVER_SIGN_EDITS.isEmpty()) {
            return;
        }
        ACTIVE_SERVER_SIGN_EDITS.entrySet().removeIf(
            e -> e.getValue().ownerSlot == ownerSlot && e.getValue().spaceId == spaceId
        );
    }

    static void clearServerSignSessionsForSlot(int ownerSlot) {
        if (ACTIVE_SERVER_SIGN_EDITS.isEmpty()) {
            return;
        }
        ACTIVE_SERVER_SIGN_EDITS.entrySet().removeIf(e -> e.getValue().ownerSlot == ownerSlot);
    }

    static void setActiveClientSignEdit(
        net.minecraft.world.level.block.entity.SignBlockEntity sign,
        net.minecraft.world.entity.player.Player player,
        int ownerSlot,
        int spaceId,
        int srcX,
        int srcY,
        int srcZ
    ) {
        if (sign == null || player == null || ownerSlot < 0 || spaceId == 0) {
            activeClientSignEdit = null;
            return;
        }
        activeClientSignEdit = new ClientPosedSignEdit(
            new WeakReference<>(sign),
            new WeakReference<>(player),
            ownerSlot,
            spaceId,
            srcX,
            srcY,
            srcZ
        );
    }

    static void clearActiveClientSignEdit() {
        activeClientSignEdit = null;
    }

    private static void clearActiveClientSignEditIfSpace(int ownerSlot, int spaceId) {
        ClientPosedSignEdit cur = activeClientSignEdit;
        if (cur != null && cur.ownerSlot == ownerSlot && cur.spaceId == spaceId) {
            activeClientSignEdit = null;
        }
    }

    private static void clearActiveClientSignEditIfSlot(int ownerSlot) {
        ClientPosedSignEdit cur = activeClientSignEdit;
        if (cur != null && cur.ownerSlot == ownerSlot) {
            activeClientSignEdit = null;
        }
    }

    /**
     * Head-veto hook on {@code ServerPlayer.openTextEdit(SignBlockEntity, SignTextSlot)}.
     * Intercepts signs inside a registered posed space with {@code POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH},
     * tracks the active per-player session, and opens the client sign editor via local dispatch
     * (singleplayer) or {@code MBS1_POSED_SPACE_SIGN_OPEN} (multiplayer).
     */
    public static boolean onServerPlayerOpenTextEdit(
        ServerPlayer player,
        net.minecraft.world.level.block.entity.SignBlockEntity sign,
        net.minecraft.world.level.block.entity.SignTextSlot slot
    ) {
        if (player == null) {
            return false;
        }
        UUID playerUuid = player.getUUID();
        // Opening any new sign (normal or posed) invalidates any stale posed-space sign session.
        if (!ACTIVE_SERVER_SIGN_EDITS.isEmpty()) {
            ACTIVE_SERVER_SIGN_EDITS.remove(playerUuid);
        }
        if (sign == null || slot == null || SERVER.activeSpaceCount() == 0) {
            return false;
        }
        net.minecraft.world.level.Level signLevel = sign.getLevel();
        if (!(signLevel instanceof ServerLevel srcLevel)) {
            return false;
        }
        ServerLevel playerLevel = player.level();
        if (playerLevel == null) {
            return false;
        }
        int srcDim = Mc264Adapter.dimensionId(srcLevel);
        int playerDim = Mc264Adapter.dimensionId(playerLevel);
        net.minecraft.core.BlockPos srcPos = sign.getBlockPos();
        if (srcPos == null) {
            return false;
        }
        int sx = srcPos.getX();
        int sy = srcPos.getY();
        int sz = srcPos.getZ();
        PosedSpace sp = SERVER.findContainingForMenuReach(srcDim, playerDim, sx, sy, sz);
        if (sp == null) {
            // If the sign is in a different dimension with no valid posed space, veto vanilla so
            // it never sends a bogus ClientboundOpenSignEditorPacket against worldLevel.
            return signLevel != playerLevel;
        }
        net.minecraft.world.phys.Vec3 eye = player.getEyePosition();
        if (sign.isRemoved() || sign.isWaxed()
            || !playerUuid.equals(sign.getPlayerWhoMayEdit())
            || !isWithinPosedBlockRange(eye.x, eye.y, eye.z, player.blockInteractionRange(), 4.0d, sp, sx, sy, sz)) {
            return true;
        }
        boolean isFront = slot == net.minecraft.world.level.block.entity.SignTextSlot.FRONT;
        ACTIVE_SERVER_SIGN_EDITS.put(
            playerUuid,
            new PosedSignEditSession(sp.ownerSlot, sp.spaceId, srcDim, sx, sy, sz, isFront)
        );
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return true;
        }
        MinecraftServer srv = playerLevel.getServer();
        boolean dedicated = ad.runtime().isDedicatedServer();
        if (!dedicated && srv != null && srv.isSingleplayerOwner(player.nameAndId())) {
            ad.dispatchLocalPosedSpaceSignOpen(sp.ownerSlot, sp.spaceId, sx, sy, sz, isFront);
            return true;
        }
        if (player.connection != null) {
            byte[] frame = encodeMbs1SignOpen(sp.ownerSlot, sp.spaceId, sx, sy, sz, isFront);
            player.connection.send(new ClientboundCustomPayloadPacket(
                new MarrowPayload(MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC), frame)
            ));
        }
        return true;
    }

    /**
     * Head-veto hook on {@code ServerGamePacketListenerImpl.updateSignText(ServerboundSignUpdatePacket, List)}.
     * When the player has an active posed-space sign edit session, validates session/space/reach/ownership
     * and applies the text update directly to the {@code srcDim} {@code SignBlockEntity}.
     */
    public static boolean onServerUpdateSignText(
        net.minecraft.server.network.ServerGamePacketListenerImpl listener,
        net.minecraft.network.protocol.game.ServerboundSignUpdatePacket pkt,
        List<net.minecraft.server.network.FilteredText> filtered
    ) {
        if (listener == null || listener.player == null || pkt == null || filtered == null
            || ACTIVE_SERVER_SIGN_EDITS.isEmpty()) {
            return false;
        }
        ServerPlayer player = listener.player;
        UUID playerUuid = player.getUUID();
        PosedSignEditSession session = ACTIVE_SERVER_SIGN_EDITS.remove(playerUuid);
        if (session == null) {
            return false;
        }
        player.resetLastActionTime();
        net.minecraft.core.BlockPos pktPos = pkt.pos();
        net.minecraft.world.level.block.entity.SignTextSlot pktSlot = pkt.slot();
        if (pktPos == null || pktSlot == null) {
            return true;
        }
        ServerLevel playerLevel = player.level();
        if (playerLevel == null) {
            return true;
        }
        int playerDim = Mc264Adapter.dimensionId(playerLevel);
        net.minecraft.world.phys.Vec3 eye = player.getEyePosition();
        boolean pktIsFront = pktSlot == net.minecraft.world.level.block.entity.SignTextSlot.FRONT;
        if (!validateServerSignUpdate(
            SERVER, session,
            pktPos.getX(), pktPos.getY(), pktPos.getZ(), pktIsFront,
            playerDim, eye.x, eye.y, eye.z, player.blockInteractionRange()
        )) {
            return true;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        ServerLevel srcLevel = ad != null ? ad.levelForDim(session.srcDim) : null;
        if (srcLevel == null || !srcLevel.isLoaded(pktPos)) {
            return true;
        }
        net.minecraft.world.level.block.entity.BlockEntity be = srcLevel.getBlockEntity(pktPos);
        if (!(be instanceof net.minecraft.world.level.block.entity.SignBlockEntity sign)
            || sign.isRemoved()
            || sign.isWaxed()
            || !playerUuid.equals(sign.getPlayerWhoMayEdit())) {
            return true;
        }
        sign.updateSignText(player, pktSlot, filtered);
        return true;
    }

    /**
     * Tail-filter hook on {@code SignBlockEntity.playerIsTooFarAwayToEdit(UUID)}.
     * Handles both server-side {@code SignBlockEntity.tick} editor validation and client-side
     * {@code AbstractSignEditScreen.isValid()} reach checks for signs inside registered posed spaces.
     */
    public static boolean filterSignPlayerTooFarAway(
        boolean vanillaTooFar,
        net.minecraft.world.level.block.entity.SignBlockEntity sign,
        UUID uuid
    ) {
        if (sign == null || uuid == null) {
            return vanillaTooFar;
        }
        // Client-side active posed-space edit sign (bound to Mc264SceneLevel).
        ClientPosedSignEdit clientEdit = activeClientSignEdit;
        if (clientEdit != null && clientEdit.signRef.get() == sign) {
            net.minecraft.world.entity.player.Player player = clientEdit.playerRef.get();
            if (player == null || !uuid.equals(player.getUUID()) || player.level() == null) {
                return true;
            }
            PosedSpace sp = CLIENT.findById(clientEdit.spaceId);
            if (sp == null || sp.ownerSlot != clientEdit.ownerSlot
                || !sp.allowsAliasOpenMenuReach()
                || sp.worldDim != Mc264Adapter.dimensionId(player.level())) {
                return true;
            }
            net.minecraft.world.phys.Vec3 eye = player.getEyePosition();
            return !isWithinPosedBlockRange(
                eye.x, eye.y, eye.z, player.blockInteractionRange(), 4.0d,
                sp, clientEdit.srcX, clientEdit.srcY, clientEdit.srcZ
            );
        }
        if (SERVER.activeSpaceCount() == 0) {
            return vanillaTooFar;
        }
        net.minecraft.world.level.Level level = sign.getLevel();
        if (!(level instanceof ServerLevel srcLevel)) {
            return vanillaTooFar;
        }
        MinecraftServer srv = srcLevel.getServer();
        if (srv == null) {
            return vanillaTooFar;
        }
        ServerPlayer player = srv.getPlayerList().getPlayer(uuid);
        if (player == null || player.level() == null) {
            return true;
        }
        int srcDim = Mc264Adapter.dimensionId(srcLevel);
        int playerDim = Mc264Adapter.dimensionId(player.level());
        net.minecraft.core.BlockPos pos = sign.getBlockPos();
        PosedSpace sp = SERVER.findContainingForMenuReach(srcDim, playerDim, pos.getX(), pos.getY(), pos.getZ());
        if (sp == null) {
            return srcLevel != player.level() || vanillaTooFar;
        }
        net.minecraft.world.phys.Vec3 eye = player.getEyePosition();
        return !isWithinPosedBlockRange(
            eye.x, eye.y, eye.z, player.blockInteractionRange(), 4.0d,
            sp, pos.getX(), pos.getY(), pos.getZ()
        );
    }

    private static void writeMbs1Header(byte[] out, int kind) {
        HostCallCodec.putLe32(out, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(out, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(out, 6, kind);
    }
}
