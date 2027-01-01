package com.marrow.mc264;

import com.marrow.hostcore.WearablesCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Unit tests for {@code ATTACH_KIND_MESH} and {@code ATTACH_FLAG_HIDE_OUTER_LAYER} (#4186). */
public final class Mc264WearablesMeshTest {
    private static int checks;

    private Mc264WearablesMeshTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static byte[] makeUpsert(int ownerSlot, int meshId, long gen, int texId, int vertCount, int[] indices) {
        int total = WearablesCodec.WEARABLE_MESH_UPSERT_HDR_BYTES + vertCount * 32 + indices.length * 4;
        ByteBuffer bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) WearablesCodec.WEARABLE_MESH_SUB_UPSERT);
        bb.put((byte) 0).put((byte) 0).put((byte) 0);
        bb.putInt(ownerSlot);
        bb.putInt(meshId);
        bb.putLong(gen);
        bb.putInt(texId);
        bb.putInt(0);
        bb.putInt(vertCount);
        bb.putInt(indices.length);
        for (int i = 0; i < vertCount; i++) {
            bb.putFloat(i * 0.1f).putFloat(0.0f).putFloat(0.0f);
            // Octahedral +Y normal: (0, 32767), tangent (0, 0).
            bb.putShort((short) 0).putShort((short) 32767).putShort((short) 0).putShort((short) 0);
            bb.putShort((short) (i == 0 ? 0 : 65535)).putShort((short) 0);
            bb.putInt(0).putInt(255);
        }
        for (int idx : indices) {
            bb.putInt(idx);
        }
        return bb.array();
    }

    private static byte[] makeRemove(int ownerSlot, int meshId, long gen) {
        ByteBuffer bb = ByteBuffer.allocate(WearablesCodec.WEARABLE_MESH_REMOVE_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) WearablesCodec.WEARABLE_MESH_SUB_REMOVE).put((byte) 0).put((byte) 0).put((byte) 0);
        bb.putInt(ownerSlot).putInt(meshId).putLong(gen);
        return bb.array();
    }

    private static byte[] makeSetTex(int ownerSlot, int meshId, long gen, int texId) {
        ByteBuffer bb = ByteBuffer.allocate(WearablesCodec.WEARABLE_MESH_SET_TEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) WearablesCodec.WEARABLE_MESH_SUB_SET_TEX).put((byte) 0).put((byte) 0).put((byte) 0);
        bb.putInt(ownerSlot).putInt(meshId).putLong(gen).putInt(texId);
        return bb.array();
    }

    private static void writeAttach(ByteBuffer bb, int bone, int kind, int dctx, int flags, int metaId, long itemHash, int tint) {
        bb.put((byte) bone).put((byte) kind).put((byte) dctx).put((byte) flags);
        bb.putInt(metaId).putLong(itemHash);
        bb.putFloat(0f).putFloat(0f).putFloat(0f);
        bb.putFloat(0f).putFloat(0f).putFloat(0f);
        bb.putFloat(1f).putFloat(1f).putFloat(1f);
        bb.putInt(tint);
    }

    private static byte[] makeSetReq(int modSlot, long eid, int bone, int kind, int dctx, int flags, int metaId, long itemHash, int tint) {
        ByteBuffer bb = ByteBuffer.allocate(16 + WearablesCodec.ATTACHMENT_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(modSlot).putLong(eid).putInt(1);
        writeAttach(bb, bone, kind, dctx, flags, metaId, itemHash, tint);
        return bb.array();
    }

    private static boolean callOk(int op, byte[] req) {
        byte[] out = new byte[1];
        int rc = Mc264Wearables.handleSyncCall(null, op, req, req.length, out, 1);
        return rc == 1 && out[0] == 1;
    }

    public static void main(String[] args) {
        Mc264Wearables.reset();
        try {
            // 1. Constants & sync op routing.
            check(WearablesCodec.ATTACH_KIND_MESH == 4, "ATTACH_KIND_MESH == 4");
            check(WearablesCodec.ATTACH_FLAG_HIDE_OUTER_LAYER == (1 << 6), "HIDE_OUTER_LAYER == 1<<6");
            check(WearablesCodec.ATTACH_FLAG_MASK == 0x7F, "ATTACH_FLAG_MASK == 0x7F");
            check(WearablesCodec.SYNC_OP_WEARABLE_MESH_SYNC == 322, "SYNC_OP_WEARABLE_MESH_SYNC == 322");
            check(WearablesCodec.isClientSyncOp(322) && !WearablesCodec.isAttrSyncOp(322), "322 is client-only");

            // 2. Mesh sync validation (OOB index, non-multiple-of-3, gen=0, NaN vertex rejected).
            check(!callOk(322, makeUpsert(1, 10, 0L, 5, 3, new int[] { 0, 1, 2 })), "reject gen=0");
            check(!callOk(322, makeUpsert(1, 0, 1L, 5, 3, new int[] { 0, 1, 2 })), "reject meshId=0");
            check(!callOk(322, makeUpsert(1, 10, 1L, 5, 3, new int[] { 0, 1 })), "reject non-tri index count");
            check(!callOk(322, makeUpsert(1, 10, 1L, 5, 3, new int[] { 0, 1, 3 })), "reject OOB index");
            byte[] nanUp = makeUpsert(1, 10, 1L, 5, 3, new int[] { 0, 1, 2 });
            ByteBuffer.wrap(nanUp).order(ByteOrder.LITTLE_ENDIAN).putFloat(36, Float.NaN);
            check(!callOk(322, nanUp), "reject NaN vertex pos");

            // Valid quad-pair mesh (4 verts, 6 indices: 0,1,2,0,2,3) owned by slot 1, gen 1, tex 5.
            check(callOk(322, makeUpsert(1, 10, 1L, 5, 4, new int[] { 0, 1, 2, 0, 2, 3 })), "accept valid upsert");
            check(Mc264Wearables.cachedMeshCountForTest() == 1, "1 cached mesh");

            // 3. Record decode & atomic rejection.
            int flags = WearablesCodec.ATTACH_FLAG_FIRST_PERSON_ARM
                | WearablesCodec.ATTACH_FLAG_SLIM_ONLY
                | WearablesCodec.ATTACH_FLAG_HIDE_OUTER_LAYER;
            check(!callOk(300, makeSetReq(1, 42L, WearablesCodec.BONE_RIGHT_ARM, 4, 0, flags, 0, 0L, -1)), "reject mesh_id=0");
            check(!callOk(300, makeSetReq(1, 42L, WearablesCodec.BONE_RIGHT_ARM, 4, 0, flags, 10, 99L, -1)), "reject non-zero item_hash");
            check(!callOk(300, makeSetReq(1, 42L, WearablesCodec.BONE_RIGHT_ARM, 4, 8, flags, 10, 0L, -1)), "reject non-NONE display_ctx");
            check(!callOk(300, makeSetReq(1, 42L, WearablesCodec.BONE_RIGHT_ARM, 4, 0, 0x80, 10, 0L, -1)), "reject flag bit 7");
            check(!callOk(300, makeSetReq(2, 42L, WearablesCodec.BONE_RIGHT_ARM, 4, 0, flags, 10, 0L, -1)), "reject foreign slot");
            check(!callOk(300, makeSetReq(1, 42L, WearablesCodec.BONE_RIGHT_ARM, 4, 0, flags, 99, 0L, -1)), "reject missing mesh");
            check(callOk(300, makeSetReq(1, 42L, WearablesCodec.BONE_RIGHT_ARM, 4, 0, flags, 10, 0L, -1)), "accept valid mesh attach");

            Mc264Wearables.Attachment[] snap = Mc264Wearables.modSnapshotForTest(42, 1);
            check(snap != null && snap.length == 1 && snap[0].ownerSlot() == 1 && snap[0].meshGen() == 1L,
                "attachment captures ownerSlot and meshGen");

            // Failed batch leaves prior attachment intact.
            ByteBuffer badBatch = ByteBuffer.allocate(16 + 2 * WearablesCodec.ATTACHMENT_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            badBatch.putInt(1).putLong(42L).putInt(2);
            writeAttach(badBatch, WearablesCodec.BONE_RIGHT_ARM, 4, 0, flags, 10, 0L, -1);
            writeAttach(badBatch, WearablesCodec.BONE_HEAD, 4, 0, 0, 999, 0L, -1);
            check(!callOk(300, badBatch.array()), "reject mixed valid+stale batch");
            check(Mc264Wearables.modSnapshotForTest(42, 1).length == 1, "prior attachment preserved on atomic reject");

            // 4. Bone -> outer-layer bit mapping, model filter, vanilla toggle, invisibility, and 1P bit-0 gating.
            check(Mc264Wearables.outerLayerBitForBone(WearablesCodec.BONE_ROOT) == 0, "ROOT maps to 0");
            int allShown = Mc264Wearables.outerLayerBitForBone(WearablesCodec.BONE_HEAD)
                | Mc264Wearables.outerLayerBitForBone(WearablesCodec.BONE_BODY)
                | Mc264Wearables.outerLayerBitForBone(WearablesCodec.BONE_RIGHT_ARM)
                | Mc264Wearables.outerLayerBitForBone(WearablesCodec.BONE_LEFT_ARM)
                | Mc264Wearables.outerLayerBitForBone(WearablesCodec.BONE_RIGHT_LEG)
                | Mc264Wearables.outerLayerBitForBone(WearablesCodec.BONE_LEFT_LEG);
            check(Integer.bitCount(allShown) == 6, "6 distinct outer-layer bits");

            int rArmBit = Mc264Wearables.outerLayerBitForBone(WearablesCodec.BONE_RIGHT_ARM);
            check(Mc264Wearables.computeOuterLayerHideMask(snap, true, false, false, false, allShown, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == rArmBit,
                "slim 3P hides only right sleeve");
            check(Mc264Wearables.computeOuterLayerHideMask(snap, false, false, false, false, allShown, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == 0,
                "wide 3P leaves vanilla right sleeve intact (model mismatch)");
            check(Mc264Wearables.computeOuterLayerHideMask(snap, true, true, false, false, allShown, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == 0,
                "invisible leaves vanilla intact");
            check(Mc264Wearables.computeOuterLayerHideMask(snap, true, false, true, false, allShown, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == 0,
                "spectator leaves vanilla intact");
            check(Mc264Wearables.computeOuterLayerHideMask(snap, true, false, false, false, allShown & ~rArmBit, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == 0,
                "player-disabled vanilla sleeve is never flipped");
            check(Mc264Wearables.computeOuterLayerHideMask(snap, true, false, false, true, allShown, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == rArmBit,
                "slim 1P with bit 0 hides right sleeve");

            // Without bit 0, 1P does NOT hide sleeve while 3P still does.
            int noFpFlags = WearablesCodec.ATTACH_FLAG_SLIM_ONLY | WearablesCodec.ATTACH_FLAG_HIDE_OUTER_LAYER;
            check(callOk(300, makeSetReq(1, 43L, WearablesCodec.BONE_RIGHT_ARM, 4, 0, noFpFlags, 10, 0L, -1)), "attach without bit 0");
            Mc264Wearables.Attachment[] noFp = Mc264Wearables.modSnapshotForTest(43, 1);
            check(Mc264Wearables.computeOuterLayerHideMask(noFp, true, false, false, true, allShown, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == 0,
                "1P without bit 0 keeps vanilla sleeve");
            check(Mc264Wearables.computeOuterLayerHideMask(noFp, true, false, false, false, allShown, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == rArmBit,
                "3P without bit 0 still hides sleeve");

            // 1P push/pop sleeve-shown restore.
            check(Mc264Wearables.currentFirstPersonSleeveShown(), "default 1P sleeve shown is true");
            boolean prev = Mc264Wearables.pushFirstPersonSleeveShown(false);
            check(prev && !Mc264Wearables.currentFirstPersonSleeveShown(), "pushed false");
            Mc264Wearables.popFirstPersonSleeveShown(prev);
            check(Mc264Wearables.currentFirstPersonSleeveShown(), "restored true");

            // 5. SET_TEX (unbound tex_id=0 -> not drawable -> vanilla restored; foreign/stale gen rejected).
            check(!callOk(322, makeSetTex(2, 10, 1L, 0)), "reject foreign SET_TEX");
            check(!callOk(322, makeSetTex(1, 10, 99L, 0)), "reject stale-gen SET_TEX");
            check(callOk(322, makeSetTex(1, 10, 1L, 0)), "accept owner SET_TEX=0");
            check(!Mc264Wearables.hasLiveTexturedMesh(snap[0]), "unbound texture is not drawable");
            check(Mc264Wearables.computeOuterLayerHideMask(snap, true, false, false, false, allShown, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == 0,
                "unbound texture leaves vanilla sleeve intact");
            check(callOk(322, makeSetTex(1, 10, 1L, 7)), "rebind tex=7");
            check(Mc264Wearables.hasLiveTexturedMesh(snap[0]), "rebound texture is drawable");

            // 6. Recycled mesh_id with newer generation MUST NOT match old attachment.
            check(callOk(322, makeUpsert(1, 10, 2L, 7, 3, new int[] { 0, 1, 2 })), "recycle meshId=10 with gen=2");
            check(!Mc264Wearables.hasLiveTexturedMesh(snap[0]), "old gen=1 attachment rejects recycled gen=2 mesh");
            check(Mc264Wearables.computeOuterLayerHideMask(snap, true, false, false, false, allShown, a -> Mc264Wearables.hasLiveTexturedMesh(a)) == 0,
                "recycled mesh leaves vanilla sleeve intact");
            // Stale REMOVE for gen=1 must not evict gen=2.
            check(callOk(322, makeRemove(1, 10, 1L)), "stale remove is safe no-op");
            check(Mc264Wearables.cachedMeshCountForTest() == 1, "gen=2 survives stale gen=1 remove");
            // Matching REMOVE for gen=2 evicts it.
            check(callOk(322, makeRemove(1, 10, 2L)), "matching remove succeeds");
            check(Mc264Wearables.cachedMeshCountForTest() == 0, "gen=2 removed");

            // 7. clearSlot and reset remove cached meshes.
            check(callOk(322, makeUpsert(1, 11, 3L, 5, 3, new int[] { 0, 1, 2 })), "upsert slot 1");
            check(callOk(322, makeUpsert(2, 12, 4L, 5, 3, new int[] { 0, 1, 2 })), "upsert slot 2");
            Mc264Wearables.clearSlot(1);
            check(Mc264Wearables.cachedMeshCountForTest() == 1, "clearSlot(1) keeps slot 2 mesh");
            Mc264Wearables.reset();
            check(Mc264Wearables.cachedMeshCountForTest() == 0, "reset clears all meshes");

            // 8. Octahedral normal decode & RGBA->ARGB conversion & quad-pair count.
            float[] nUp = Mc264Wearables.decodeOctSnorm16((short) 0, (short) 32767);
            check(Math.abs(nUp[0]) < 1e-4f && Math.abs(nUp[1] - 1.0f) < 1e-4f && Math.abs(nUp[2]) < 1e-4f, "oct decode +Y");
            float[] nPosZ = Mc264Wearables.decodeOctSnorm16((short) 0, (short) 0);
            check(Math.abs(nPosZ[2] - 1.0f) < 1e-4f, "oct decode +Z");
            float[] nNegZ = Mc264Wearables.decodeOctSnorm16((short) 32767, (short) 32767);
            check(nNegZ[2] < -0.99f, "oct decode -Z");
            check(Mc264Wearables.rgbaToArgb(0x11223344) == 0x44112233, "rgbaToArgb");
        } finally {
            Mc264Wearables.reset();
        }
        System.out.println("Mc264WearablesMeshTest OK (" + checks + " checks)");
    }
}