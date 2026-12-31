package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerPolicyCodec;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;

/**
 * Client-only bridge for {@code InputWrite.block_scene_collide}
 * ({@link ClientMediaCodec#SYNC_OP_BLOCK_SCENE_COLLIDE} = {@code 621}).
 *
 * <p>Reuses the calling mod slot's retained {@link Mc264BlockScene} blocks and
 * {@code RetainedScene.geometryRevision} without draining render {@code dirtySections}, so a mod uploads
 * its blocks to the client once for both drawing and local-player collision.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; never loaded on a
 * dedicated server.
 */
public final class Mc264ClientBlockCollider {
    private static volatile WeakReference<ClientLevel> lastLevelRef;

    private Mc264ClientBlockCollider() {}

    /** Handles {@link ClientMediaCodec#SYNC_OP_BLOCK_SCENE_COLLIDE} ({@code 8 B} header + {@code count * 80 B}). */
    static int handleSyncCollide(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ClientMediaCodec.BLOCK_SCENE_COLLIDE_HDR_BYTES || in.length < inLen) {
            return -1;
        }
        if (out == null || outCap < ClientMediaCodec.BLOCK_SCENE_COLLIDE_RESP_BYTES || out.length < outCap) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || count < 0 || count > ClientMediaCodec.BLOCK_SCENE_COLLIDE_CHUNK
            || inLen != ClientMediaCodec.BLOCK_SCENE_COLLIDE_HDR_BYTES + count * ClientVfxCodec.BLOCK_SCENE_POSE_BYTES) {
            return -1;
        }
        HostCallCodec.putLe32(out, 0, 0);
        if (ad == null || mc == null || !mc.isSameThread() || count == 0) {
            return ClientMediaCodec.BLOCK_SCENE_COLLIDE_RESP_BYTES;
        }
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) {
            Mc264BlockCollider.CLIENT.clearAirCarry();
            return ClientMediaCodec.BLOCK_SCENE_COLLIDE_RESP_BYTES;
        }
        WeakReference<ClientLevel> prevRef = lastLevelRef;
        if (prevRef != null && prevRef.get() != level) {
            Mc264BlockCollider.resetClient();
        }
        lastLevelRef = new WeakReference<>(level);
        Mc264BlockCollider.setClientTarget(player);

        int dim = Mc264BlockCollider.fastDimId(level);
        Mc264BlockCollider.ShapeResolver resolver = Mc264BlockCollider.adapterShapeResolver(ad);
        int accepted = 0;
        double[] pos3 = new double[3];
        double[] quat4 = new double[4];
        Mc264BlockCollider.PoseTransition singleTr = null;
        ArrayList<Mc264BlockCollider.PoseTransition> batchTr = null;

        for (int i = 0; i < count; i++) {
            int off = ClientMediaCodec.BLOCK_SCENE_COLLIDE_HDR_BYTES + i * ClientVfxCodec.BLOCK_SCENE_POSE_BYTES;
            int sceneId = HostCallCodec.getLe32(in, off);
            int flags = HostCallCodec.getLe32(in, off + 4);
            double px = Double.longBitsToDouble(HostCallCodec.getLe64(in, off + 8));
            double py = Double.longBitsToDouble(HostCallCodec.getLe64(in, off + 16));
            double pz = Double.longBitsToDouble(HostCallCodec.getLe64(in, off + 24));
            float pivX = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 32));
            float pivY = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 36));
            float pivZ = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 40));
            float qx = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 44));
            float qy = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 48));
            float qz = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 52));
            float qw = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 56));
            float scale = Float.intBitsToFloat(HostCallCodec.getLe32(in, off + 60));
            // tint_rgba @ 64 and instance @ 68 are visual-only on BlockScenePose.
            long anchorBits = HostCallCodec.getLe64(in, off + 72);

            if (!Mc264BlockCollider.isValidRawPose(
                sceneId, flags, px, py, pz, pivX, pivY, pivZ, qx, qy, qz, qw, scale, anchorBits)) {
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
            if ((flags & ClientVfxCodec.SCENE_POSE_ANCHORED) != 0) {
                anchor = ad.resolveClientEntityForGlow(anchorBits);
                if (anchor == null || anchor.isRemoved() || anchor.level() != level) {
                    continue;
                }
                if ((flags & ClientVfxCodec.SCENE_POSE_ANCHOR_TURN) != 0) {
                    Mc264BlockCollider.applyAnchorYaw(pos3, quat4, anchor.getPreciseBodyRotation(1.0f));
                }
                pos3[0] += anchor.getX();
                pos3[1] += anchor.getY();
                pos3[2] += anchor.getZ();
            }
            if (!syncSceneGeometry(slot, sceneId, resolver)) {
                continue;
            }
            Mc264BlockCollider.Pose newPose = Mc264BlockCollider.Pose.create(
                dim, flags, pos3[0], pos3[1], pos3[2],
                pivX, pivY, pivZ,
                quat4[0], quat4[1], quat4[2], quat4[3],
                scale, anchor);
            if (newPose == null) {
                continue;
            }
            Mc264BlockCollider.PoseTransition tr = Mc264BlockCollider.CLIENT.applyPose(slot, sceneId, newPose);
            if (tr == null) {
                continue;
            }
            accepted++;
            if (tr.shouldCarry()) {
                if (singleTr == null && batchTr == null) {
                    singleTr = tr;
                } else {
                    if (batchTr == null) {
                        batchTr = new ArrayList<>(4);
                        batchTr.add(singleTr);
                        singleTr = null;
                    }
                    batchTr.add(tr);
                }
            }
        }
        if (singleTr != null) {
            Mc264BlockCollider.carryAndPushEntity(Mc264BlockCollider.CLIENT, player, singleTr);
        } else if (batchTr != null) {
            batchTr.sort((a, b) -> Long.compareUnsigned(a.volumeKey, b.volumeKey));
            for (int i = 0; i < batchTr.size(); i++) {
                Mc264BlockCollider.carryAndPushEntity(Mc264BlockCollider.CLIENT, player, batchTr.get(i));
            }
        }
        HostCallCodec.putLe32(out, 0, accepted);
        return ClientMediaCodec.BLOCK_SCENE_COLLIDE_RESP_BYTES;
    }

    /**
     * Ensures {@link Mc264BlockCollider#CLIENT} holds geometry matching the current
     * {@link Mc264BlockScene} geometry revision for {@code (slot, sceneId)}. Returns {@code false} when
     * the scene does not exist or volume caps are full.
     */
    static boolean syncSceneGeometry(int slot, int sceneId, Mc264BlockCollider.ShapeResolver resolver) {
        long lastRev = Mc264BlockCollider.CLIENT.sourceRevision(slot, sceneId);
        Mc264BlockScene.ColliderSectionSnapshot snap = Mc264BlockScene.snapshotSectionsForCollider(slot, sceneId, lastRev);
        if (snap == null) {
            if (lastRev >= 0L) {
                Mc264BlockCollider.CLIENT.freeVolume(Mc264BlockCollider.volumeKey(slot, sceneId));
            }
            return false;
        }
        if (!snap.changed()) {
            return true;
        }
        long curGen = Mc264BlockCollider.currentClientRegistryGen();
        Mc264BlockCollider.VolumeGeometry prevGeom = Mc264BlockCollider.CLIENT.currentGeometry(slot, sceneId);
        boolean canReusePrev = prevGeom != null && prevGeom.matchesResolver(resolver, curGen);
        long[] budget = Mc264BlockCollider.CLIENT.availableBudget(slot, sceneId);
        int maxSecs = (int) Math.min(Integer.MAX_VALUE, budget[0]);
        long maxBytes = budget[1];
        long maxBlocks = budget[2];
        Long2ObjectOpenHashMap<Mc264BlockScene.SceneSection> srcSecs = snap.sections();
        if (srcSecs.size() > maxSecs || snap.count() > maxBlocks) {
            return false;
        }
        Long2ObjectOpenHashMap<Mc264BlockCollider.ColliderSection> nextSecs =
            new Long2ObjectOpenHashMap<>(Math.max(4, srcSecs.size()));
        Int2ObjectOpenHashMap<double[]> nextShapes = canReusePrev && !prevGeom.shapes.isEmpty()
            ? prevGeom.shapes.clone()
            : new Int2ObjectOpenHashMap<>();
        long runningBytes = 0L;
        ObjectIterator<Long2ObjectMap.Entry<Mc264BlockScene.SceneSection>> it =
            srcSecs.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            Long2ObjectMap.Entry<Mc264BlockScene.SceneSection> e = it.next();
            long sk = e.getLongKey();
            Mc264BlockScene.SceneSection ss = e.getValue();
            if (ss == null || ss.count() == 0) continue;
            // Zero-work COW reuse via monotonic geometry section UID (zero strong ref to SceneSection).
            Mc264BlockCollider.ColliderSection reused = canReusePrev ? prevGeom.sections.get(sk) : null;
            Mc264BlockCollider.ColliderSection cs;
            if (reused != null && reused.sourceSectionId == ss.geomSectionUid()) {
                cs = reused;
            } else if (ss.isSparse()) {
                cs = Mc264BlockCollider.ColliderSection.fromSparse(
                    ss.sparseIdxCopy(), ss.sparseStateCopy(), ss.sparseCount(), nextShapes, resolver, ss.geomSectionUid());
            } else {
                cs = Mc264BlockCollider.ColliderSection.fromPaletted(
                    ss.paletteCopy(), ss.dataBytesCopy(), ss.dataShortsCopy(), ss.count(), nextShapes, resolver, ss.geomSectionUid());
            }
            runningBytes += cs.sectionBytes();
            if (runningBytes > maxBytes) {
                return false;
            }
            nextSecs.put(sk, cs);
        }
        Mc264BlockCollider.VolumeGeometry geom = Mc264BlockCollider.VolumeGeometry.buildFromSections(
            nextSecs, nextShapes, resolver, curGen);
        return Mc264BlockCollider.CLIENT.syncFromScene(slot, sceneId, snap.revision(), geom, snap.count());
    }

    /** Removes the client collider associated with a freed {@link Mc264BlockScene} key. */
    static void onSceneFreed(long sceneKey) {
        Mc264BlockCollider.CLIENT.freeVolume(sceneKey);
    }

    /** Removes all client colliders owned by {@code slot}. */
    static void clearSlot(int slot) {
        Mc264BlockCollider.CLIENT.clearSlot(slot);
    }

    /** Clears all client colliders (world swap, pack swap, disconnect, client close, uninstall). */
    static void reset() {
        lastLevelRef = null;
        Mc264BlockCollider.resetClient();
    }
}
