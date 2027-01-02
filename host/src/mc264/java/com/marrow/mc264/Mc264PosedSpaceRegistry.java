package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ServerPolicyCodec;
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

        public boolean allowsExternalProxiedActs() {
            return (flags & ServerPolicyCodec.POSED_SPACE_FLAG_ALLOW_EXTERNAL_PROXIED_ACTS) != 0;
        }

        public boolean containsBlock(int dim, int x, int y, int z) {
            return srcDim == dim
                && x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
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

        /** Transforms world-space Minecraft {@code (yaw, pitch)} in degrees to source-local {@code [yaw, pitch]}. */
        public float[] worldLookToSrc(float yawDeg, float pitchDeg) {
            if (!Float.isFinite(yawDeg) || !Float.isFinite(pitchDeg)) {
                return new float[] { 0.0f, 0.0f };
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
            return new float[] { localYaw, localPitch };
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

    /** Dense flat posed-space table with {@code O(1)} empty fast-path skip. */
    public static final class Registry {
        private static final PosedSpace[] EMPTY = new PosedSpace[0];
        private final Object lock = new Object();
        private volatile PosedSpace[] snapshot = EMPTY;
        private volatile int activeSpaceCount;
        private int nextSpaceId = 1;

        public int activeSpaceCount() {
            return activeSpaceCount;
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
                    }
                }
                snapshot = updated;
                activeSpaceCount = updated.length;
                return true;
            }
        }

        public void clearAll() {
            synchronized (lock) {
                snapshot = EMPTY;
                activeSpaceCount = 0;
                nextSpaceId = 1;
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
    /** Optional unit-test hook observing binary payloads mirrored to {@code HostBridge.client_posed_spaces}. */
    static volatile Consumer<byte[]> testClientSyncSink;

    private Mc264PosedSpaceRegistry() {}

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
        LAST_POSE_BROADCAST_TICK.remove(Integer.valueOf(spaceId));
        PENDING_POSE_PREV_DIM.remove(Integer.valueOf(spaceId));
        hasPendingPoseBroadcasts = !PENDING_POSE_PREV_DIM.isEmpty();
        if (!ad.runtime().isDedicatedServer()) {
            CLIENT.free(ownerSlot, spaceId);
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
            mirrorClientToNative(ad, new byte[] { HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_CLEAR_ALL });
        }
    }

    static void onPlayerLeave(UUID playerUuid) {
        if (playerUuid != null) {
            LAST_SYNCED_DIM.remove(playerUuid);
        }
    }

    static void clearAll() {
        timelineRewindInProgress = false;
        LAST_POSE_BROADCAST_TICK.clear();
        PENDING_POSE_PREV_DIM.clear();
        hasPendingPoseBroadcasts = false;
        SERVER.clearAll();
        synchronized (CLIENT_SYNC_LOCK) {
            CLIENT.clearAll();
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
        synchronized (CLIENT_SYNC_LOCK) {
            if (CLIENT.free(ownerSlot, spaceId) == null) {
                return false;
            }
            byte[] payload = new byte[9];
            payload[0] = HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_FREE;
            System.arraycopy(data, MBS1_HDR, payload, 1, 8);
            mirrorClientToNative(ad, payload);
            return true;
        }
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

    private static void writeMbs1Header(byte[] out, int kind) {
        HostCallCodec.putLe32(out, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(out, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(out, 6, kind);
    }
}
