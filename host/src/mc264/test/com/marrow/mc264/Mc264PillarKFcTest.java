package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.InputDpiNormalizer;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraExtSpec;
import com.marrow.hostcore.LodBridgeCodec.CameraStateSnapshot;
import com.marrow.hostcore.LodBridgeCodec.DetachedCameraSpec;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.Camera;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.ToggleKeyMapping;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.material.FogType;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Unit tests for Pillar K PR 2 (detached camera, lightmap, input capture, HUD texture overlay, respawn_seq). */
public final class Mc264PillarKFcTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarKFcTest] FAIL: " + msg);
        }
    }

    private static void testCodecs() {
        byte[] dbuf = new byte[LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES];
        int fl = LodBridgeCodec.CAM_DETACH_FLAG_MASK;
        int n = LodBridgeCodec.encodeDetachedCamera(
            dbuf, 0, fl, 1.0, 64.0, -2.0, 2.0, 65.0, -1.0, 180.0f, 120.0f, 0.1f, 0.2f, 0.3f, 0.4f);
        check(n == 88, "encodeDetachedCamera 88 B");
        DetachedCameraSpec dec = LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 88);
        check(dec != null && dec.flags() == fl && dec.pitch() == 90.0f && dec.x() == 2.0
                && dec.roll() == 0.0f && dec.parallelHeight() == 0.0f,
            "decodeDetachedCamera clamps pitch and defaults roll/parallelHeight to 0");
        check(LodBridgeCodec.encodeDetachedCamera(
            dbuf, 0, fl, 1.0, 64.0, -2.0, 2.0, 65.0, -1.0, 180.0f, 10.0f, 0.1f, 0.2f, 0.3f, 0.4f, -35.5f, 32.0f) == 88,
            "encodeDetachedCamera with roll + parallelHeight 88 B");
        DetachedCameraSpec decRoll = LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 88);
        check(decRoll != null && decRoll.roll() == -35.5f && decRoll.parallelHeight() == 32.0f,
            "decodeDetachedCamera preserves roll and parallelHeight");
        DetachedCameraSpec decV2 = LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 84);
        check(decV2 != null && decV2.roll() == -35.5f && decV2.parallelHeight() == 0.0f,
            "decodeDetachedCamera accepts legacy 84 B v2 packet with parallelHeight=0");
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 80) == null, "decode rejects 80 B MRHI packet");
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 83) == null, "decode rejects 83 B MRHI packet");
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 85) == null, "decode rejects 85 B MRHI packet");
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 87) == null, "decode rejects 87 B MRHI packet");
        byte[] over = new byte[89];
        System.arraycopy(dbuf, 0, over, 0, 88);
        check(LodBridgeCodec.decodeDetachedCamera(over, 0, 89) == null, "decode rejects 89 B MRHI packet");
        for (float badRoll : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            check(LodBridgeCodec.encodeDetachedCamera(
                dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, badRoll) == -1,
                "encode rejects non-finite roll " + badRoll);
            ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putFloat(80, badRoll);
            check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 88) == null,
                "decode rejects non-finite roll " + badRoll);
        }
        ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putFloat(80, 0.0f);
        for (float badPh : new float[] { -0.001f, -1.0f, 4096.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            check(LodBridgeCodec.encodeDetachedCamera(
                dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.0f, badPh) == -1,
                "encode rejects invalid parallelHeight " + badPh);
            ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putFloat(84, badPh);
            check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 88) == null,
                "decode rejects invalid parallelHeight " + badPh);
        }
        check(LodBridgeCodec.encodeDetachedCamera(
            dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.0f, -0.0f) == 88,
            "encode accepts -0.0f parallelHeight");
        DetachedCameraSpec decNegZero = LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 88);
        check(decNegZero != null && Float.floatToRawIntBits(decNegZero.parallelHeight()) == 0,
            "parallelHeight -0.0f normalized to +0.0f");
        check(LodBridgeCodec.encodeDetachedCamera(
            dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.0f, 4096.0f) == 88,
            "encode accepts max 4096.0f parallelHeight");
        check(LodBridgeCodec.encodeDetachedCamera(
            dbuf, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, Float.NaN, -5.0f) == 88,
            "inactive encode ignores stale non-finite roll and invalid parallelHeight");
        DetachedCameraSpec decOff = LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 88);
        check(decOff != null && decOff.flags() == 0 && decOff.roll() == 0.0f && decOff.parallelHeight() == 0.0f,
            "inactive decode zeroes roll and parallelHeight");

        // #2277: parallel projection matrix (reversed-Z [0,1] and [-1,1]), cull frustum, and Frustum skip.
        Matrix4f orthoRz01 = Mc264DetachedCamera.writeParallelProjection(new Matrix4f(), 20.0f, 2.0f, true, true);
        org.joml.Vector4f pNear = orthoRz01.transform(new org.joml.Vector4f(20.0f, 10.0f, 1024.0f, 1.0f));
        org.joml.Vector4f pMid = orthoRz01.transform(new org.joml.Vector4f(0.0f, 0.0f, 0.0f, 1.0f));
        org.joml.Vector4f pFar = orthoRz01.transform(new org.joml.Vector4f(-20.0f, -10.0f, -1024.0f, 1.0f));
        check(Math.abs(pNear.x - 1.0f) < 1e-6f && Math.abs(pNear.y - 1.0f) < 1e-6f && Math.abs(pNear.z - 1.0f) < 1e-6f,
            "ortho reversed-Z [0,1] near (+1024) maps to (1,1,1): " + pNear);
        check(Math.abs(pMid.z - 0.5f) < 1e-6f, "ortho reversed-Z [0,1] mid (0) maps to z=0.5: " + pMid);
        check(Math.abs(pFar.x + 1.0f) < 1e-6f && Math.abs(pFar.y + 1.0f) < 1e-6f && Math.abs(pFar.z) < 1e-6f,
            "ortho reversed-Z [0,1] far (-1024) maps to (-1,-1,0): " + pFar);
        Mc264DetachedCamera.reset(null);
        check(!Mc264DetachedCamera.isParallelProjection(), "parallel false when inactive");
        Matrix4f cullPersp = Mc264DetachedCamera.onCullFrustumProjection(new Matrix4f(), 1.0f, 2.0f, 0.05f, 256.0f, false);
        check(cullPersp.m23() == -1.0f, "cull frustum stays perspective when inactive");
        net.minecraft.client.renderer.culling.Frustum dummyFr =
            new net.minecraft.client.renderer.culling.Frustum(new Matrix4f(), new Matrix4f(cullPersp));
        check(Mc264DetachedCamera.overrideOffsetToFullyIncludeCameraCube(dummyFr) == null,
            "offsetToFullyIncludeCameraCube runs vanilla when perspective");
        Mc264DetachedCamera.applyDetachedSpec(
            new DetachedCameraSpec(LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 64, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 0f, 20.0f), null);
        check(Mc264DetachedCamera.isParallelProjection() && Mc264DetachedCamera.activeParallelHeight() == 20.0f,
            "parallel active at 20.0f");
        StringBuilder phActive = new StringBuilder();
        Mc264AgentDriver.appendCameraParallelHeight(phActive, Mc264DetachedCamera.activeParallelHeight());
        String phActiveStr = phActive.toString();
        check(phActiveStr.startsWith(",\"camera_parallel_height\":")
                && Double.parseDouble(phActiveStr.substring(phActiveStr.indexOf(':') + 1)) == 20.0,
            "agent client state emits camera_parallel_height=20 when parallel: " + phActiveStr);
        Matrix4f cullOrtho = Mc264DetachedCamera.onCullFrustumProjection(new Matrix4f(), 1.0f, 2.0f, 0.05f, 256.0f, false);
        check(cullOrtho.m23() == 0.0f && cullOrtho.m33() == 1.0f
                && Math.abs(cullOrtho.m00() - orthoRz01.m00()) < 1e-6f
                && Math.abs(cullOrtho.m11() - orthoRz01.m11()) < 1e-6f,
            "cull frustum shares exact ortho XY scale with render matrix");
        net.minecraft.client.renderer.culling.Frustum orthoFr =
            new net.minecraft.client.renderer.culling.Frustum(new Matrix4f(), cullOrtho);
        orthoFr.prepare(0.0, 0.0, 0.0);
        check(orthoFr.pointInFrustum(19.0, 9.0, 1000.0) && orthoFr.pointInFrustum(-19.0, -9.0, -1000.0),
            "ortho frustum includes points at z=+/-1000 inside [-20,20]x[-10,10]");
        check(!orthoFr.pointInFrustum(21.0, 0.0, 0.0) && !orthoFr.pointInFrustum(0.0, 0.0, -1030.0)
                && !orthoFr.pointInFrustum(0.0, 0.0, 1030.0),
            "ortho frustum excludes points outside [-20,20] and [-1024,1024]");
        check(Mc264DetachedCamera.overrideOffsetToFullyIncludeCameraCube(orthoFr) == orthoFr,
            "offsetToFullyIncludeCameraCube returns frustum directly while parallel");
        float[] planes = new float[16];
        ClientArrivalAccel.extractSideFrustumPlanes(orthoRz01, planes);
        check(Math.abs(planes[3] - 20.0f) < 1e-4f && Math.abs(planes[11] - 10.0f) < 1e-4f,
            "ClientArrivalAccel side planes match ortho halfW=20, halfH=10");
        Mc264DetachedCamera.reset(null);
        check(!Mc264DetachedCamera.isParallelProjection() && Mc264DetachedCamera.activeParallelHeight() == 0.0f,
            "parallel cleared on reset");
        for (float inactive : new float[] {Mc264DetachedCamera.activeParallelHeight(), -5.0f, Float.NaN, Float.POSITIVE_INFINITY}) {
            StringBuilder phOff = new StringBuilder();
            Mc264AgentDriver.appendCameraParallelHeight(phOff, inactive);
            String phOffStr = phOff.toString();
            check(phOffStr.startsWith(",\"camera_parallel_height\":")
                    && Double.parseDouble(phOffStr.substring(phOffStr.indexOf(':') + 1)) == 0.0,
                "agent client state emits camera_parallel_height=0 when inactive/invalid: " + phOffStr);
        }
        check(LodBridgeCodec.CAM_DETACH_SHOW_FAR_ENTITIES == (1 << 10), "CAM_DETACH_SHOW_FAR_ENTITIES is bit 10");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE | (1 << 11), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "bit 11 rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_SHOW_FAR_ENTITIES, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "SHOW_FAR_ENTITIES without ACTIVE rejected");
        Mc264DetachedCamera.reset(null);
        check(!Mc264DetachedCamera.shouldShowFarEntities(), "shouldShowFarEntities false when inactive");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 64, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0) == LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES, "encode active without SHOW_FAR_ENTITIES");
        Mc264DetachedCamera.applyDetachedSpec(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES), null);
        check(!Mc264DetachedCamera.shouldShowFarEntities(), "shouldShowFarEntities false without bit 10");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE | LodBridgeCodec.CAM_DETACH_SHOW_FAR_ENTITIES, 0, 64, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0) == LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES, "encode active with SHOW_FAR_ENTITIES");
        Mc264DetachedCamera.applyDetachedSpec(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES), null);
        check(Mc264DetachedCamera.shouldShowFarEntities(), "shouldShowFarEntities true with bit 10");
        Mc264DetachedCamera.reset(null);
        check(!Mc264DetachedCamera.shouldShowFarEntities(), "shouldShowFarEntities false after reset");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, 1 << 12, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "bad flag rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_SHOW_LOCAL_PLAYER, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "flags without ACTIVE rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, Double.NaN, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "NaN rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, Double.POSITIVE_INFINITY, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "+Inf rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, 0, 0, Double.NEGATIVE_INFINITY, 0, 0, 0, 0, 0, 0, 0) == -1, "-Inf rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, 0, 1.0e20, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "coord > CAMERA_COORD_MAX rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, -(LodBridgeCodec.CAMERA_COORD_MAX + 1.0), 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "prevZ < -CAMERA_COORD_MAX rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE,
            LodBridgeCodec.CAMERA_COORD_MAX, -LodBridgeCodec.CAMERA_COORD_MAX, 0,
            -LodBridgeCodec.CAMERA_COORD_MAX, LodBridgeCodec.CAMERA_COORD_MAX, 0,
            0, 0, 0, 0, 0, 0) == 88, "exact +/-CAMERA_COORD_MAX accepted");
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 88) != null, "decode exact +/-CAMERA_COORD_MAX");
        ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putDouble(32, 1.0e20);
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 88) == null, "decode rejects x > CAMERA_COORD_MAX");
        ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putDouble(32, 0.0).putDouble(24, -(LodBridgeCodec.CAMERA_COORD_MAX + 1.0));
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 88) == null, "decode rejects prevZ < -CAMERA_COORD_MAX");

        byte[] ebuf = new byte[LodBridgeCodec.MRHI_RES_CAMERA_EXT_BYTES];
        check(LodBridgeCodec.encodeCameraExt(ebuf, 0, LodBridgeCodec.INPUT_CAP_FLAG_MASK, 16.0f) == 16, "encodeCameraExt 16 B");
        CameraExtSpec ext = LodBridgeCodec.decodeCameraExt(ebuf, 0, 16);
        check(ext != null && ext.inputCapFlags() == LodBridgeCodec.INPUT_CAP_FLAG_MASK && ext.lightmapBrightness() == 16.0f, "decodeCameraExt");
        check(LodBridgeCodec.encodeCameraExt(ebuf, 0, 0, 16.5f) == -1, "brightness > 16 rejected");
        check(LodBridgeCodec.encodeCameraExt(ebuf, 0, 0, Float.NaN) == -1, "brightness NaN rejected");
        check(LodBridgeCodec.encodeCameraExt(ebuf, 0, 1 << 9, -1.0f) == -1, "bad input cap rejected");

        byte[] lbuf = new byte[LodBridgeCodec.MGM1_CAPTURED_LOOK_BYTES];
        check(LodBridgeCodec.encodeCapturedLook(lbuf, 0, 12.5f, -3.25f) == 16, "encodeCapturedLook 16 B");
        check(LodBridgeCodec.encodeCapturedLook(lbuf, 0, Float.NaN, 0.0f) == -1, "captured look NaN rejected");

        byte[] sbuf = new byte[LodBridgeCodec.MGM1_CAMERA_STATE_BYTES];
        check(LodBridgeCodec.encodeCameraState(sbuf, 0, 70f, 70f, 70f, 0, LodBridgeCodec.CAMERA_FLAG_IN_WORLD, 0xABCD) == 24, "encodeCameraState respawnSeq");
        CameraStateSnapshot snap = LodBridgeCodec.decodeCameraState(sbuf, 0, 24);
        check(snap != null && snap.respawnSeq() == 0xABCD, "decodeCameraState preserves respawnSeq");
        check((HudPhaseCodec.SUPPRESS_VALID_MASK & HudPhaseCodec.SUPPRESS_TEXTURE_OVERLAY) != 0, "SUPPRESS_TEXTURE_OVERLAY in mask");
    }

    private static void testControllerStateAndReset() {
        Mc264DetachedCamera.reset(null);
        check(!Mc264DetachedCamera.isActive(), "starts inactive");
        check(Mc264DetachedCamera.overrideFogType() == null, "no fog override when inactive");
        check(!Mc264DetachedCamera.shouldHideInBlockOverlay(), "no in-block override when inactive");
        check(!Mc264DetachedCamera.shouldVetoSetCameraType(), "no cameraType veto when inactive");
        check(!Mc264DetachedCamera.shouldHideHand(), "hand drawn when inactive");

        Mc264CameraOps ops = new Mc264CameraOps();
        byte[] dbuf = new byte[LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES];
        int fl = LodBridgeCodec.CAM_DETACH_ACTIVE
            | LodBridgeCodec.CAM_DETACH_LOCK_FIRST_PERSON
            | LodBridgeCodec.CAM_DETACH_HIDE_SUBMERSION_FOG
            | LodBridgeCodec.CAM_DETACH_HIDE_IN_BLOCK_OVERLAY
            | LodBridgeCodec.CAM_DETACH_SNAP_ROTATION;
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, fl, 0, 65, 0, 0, 65, 4, 180f, 10f, 0, 0, 0, 0, 20f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply detached via ops");
        check(Mc264DetachedCamera.isActive(), "active");
        check(Mc264DetachedCamera.liveRoll() == 20.0f, "liveRoll applied");
        check(Mc264DetachedCamera.shouldVetoSetCameraType(), "cameraType locked");
        check(Mc264DetachedCamera.overrideFogType() == FogType.NONE, "fog override NONE");
        check(Mc264DetachedCamera.shouldHideInBlockOverlay(), "in-block overlay hidden");
        check(Mc264DetachedCamera.shouldHideHand(), "hand hidden while it does not follow the camera");
        int flNoSnap = (fl & ~LodBridgeCodec.CAM_DETACH_SNAP_ROTATION) | LodBridgeCodec.CAM_DETACH_HAND_FOLLOW_CAMERA;
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, flNoSnap, 0, 65, 0, 0, 65, 4, 180f, 10f, 0, 0, 0, 0, -15.5f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply hand follow + roll without snap");
        check(!Mc264DetachedCamera.shouldHideHand(), "hand drawn when it follows the camera");
        check(Mc264DetachedCamera.liveRoll() == -15.5f, "liveRoll updated without SNAP_ROTATION");
        // Direct applyDetachedSpec ignores non-finite roll without clobbering active state.
        Mc264DetachedCamera.applyDetachedSpec(
            new DetachedCameraSpec(flNoSnap, 0, 65, 0, 0, 65, 4, 0f, 0f, 0, 0, 0, 0, Float.NaN), null);
        check(Mc264DetachedCamera.liveRoll() == -15.5f && Mc264DetachedCamera.liveYaw() == 180.0f,
            "non-finite roll ignored by applyDetachedSpec");
        // Inactive packet clears liveRoll.
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "clear detached via ops");
        check(!Mc264DetachedCamera.isActive() && Mc264DetachedCamera.liveRoll() == 0.0f, "inactive packet clears liveRoll");
        // Re-activate with roll = 20 for remaining assertions.
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, fl | LodBridgeCodec.CAM_DETACH_HAND_FOLLOW_CAMERA, 0, 65, 0, 0, 65, 4, 180f, 10f, 0, 0, 0, 0, 20f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "re-apply detached with roll");

        byte[] ebuf = new byte[16];
        LodBridgeCodec.encodeCameraExt(ebuf, 0,
            LodBridgeCodec.INPUT_CAP_LOOK | LodBridgeCodec.INPUT_CAP_BLOCK_INTERACT, 16.0f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(ebuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply ext via ops");
        check(Mc264DetachedCamera.shouldBlockInteract(), "block interact");
        check(Mc264DetachedCamera.shouldBlockAttack(), "block interact also blocks attack");
        check(Mc264DetachedCamera.overrideUseItemOn() == InteractionResult.PASS, "useItemOn PASS");
        check(Mc264DetachedCamera.overrideInteractEntity(null, null) == InteractionResult.PASS, "interact PASS");
        check(Mc264DetachedCamera.shouldVetoAttackEntity(null, null), "attack vetoed");

        // #1946: INPUT_CAP_BLOCK_ATTACK and INPUT_CAP_BLOCK_USE split cleanly; pick-block stays on BLOCK_INTERACT.
        check(LodBridgeCodec.INPUT_CAP_BLOCK_ATTACK == (1 << 7), "i1946: BLOCK_ATTACK == 1<<7");
        check(LodBridgeCodec.INPUT_CAP_BLOCK_USE == (1 << 8), "i1946: BLOCK_USE == 1<<8");
        check(LodBridgeCodec.INPUT_CAP_FLAG_MASK == ((1 << 9) - 1), "i1946: FLAG_MASK == 0x1FF");
        byte[] badCap = new byte[16];
        LodBridgeCodec.encodeCameraExt(badCap, 0, 0, -1.0f);
        ByteBuffer.wrap(badCap).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 1 << 9);
        check(LodBridgeCodec.decodeCameraExt(badCap, 0, 16) == null, "i1946: decode rejects 1<<9");

        LodBridgeCodec.encodeCameraExt(ebuf, 0, LodBridgeCodec.INPUT_CAP_BLOCK_ATTACK, 16.0f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(ebuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "i1946: apply BLOCK_ATTACK");
        check(Mc264DetachedCamera.shouldBlockAttack(), "i1946: BLOCK_ATTACK blocks start/continueAttack");
        check(Mc264DetachedCamera.shouldVetoAttackEntity(null, null), "i1946: BLOCK_ATTACK vetoes entity attack");
        check(!Mc264DetachedCamera.shouldBlockInteract(), "i1946: BLOCK_ATTACK leaves pick-block active");
        check(Mc264DetachedCamera.overrideUseItemOn() == null, "i1946: BLOCK_ATTACK leaves useItem/useItemOn active");
        check(Mc264DetachedCamera.overrideInteractEntity(null, null) == null, "i1946: BLOCK_ATTACK leaves entity interact active");

        LodBridgeCodec.encodeCameraExt(ebuf, 0, LodBridgeCodec.INPUT_CAP_BLOCK_USE, 16.0f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(ebuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "i1946: apply BLOCK_USE");
        check(!Mc264DetachedCamera.shouldBlockAttack(), "i1946: BLOCK_USE leaves start/continueAttack active");
        check(!Mc264DetachedCamera.shouldVetoAttackEntity(null, null), "i1946: BLOCK_USE leaves entity attack active");
        check(!Mc264DetachedCamera.shouldBlockInteract(), "i1946: BLOCK_USE leaves pick-block active");
        check(Mc264DetachedCamera.overrideUseItemOn() == InteractionResult.PASS, "i1946: BLOCK_USE blocks useItem/useItemOn");
        check(Mc264DetachedCamera.overrideInteractEntity(null, null) == InteractionResult.PASS, "i1946: BLOCK_USE blocks entity interact");

        // Restore LOOK | BLOCK_INTERACT for the remainder of the test.
        LodBridgeCodec.encodeCameraExt(ebuf, 0,
            LodBridgeCodec.INPUT_CAP_LOOK | LodBridgeCodec.INPUT_CAP_BLOCK_INTERACT, 16.0f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(ebuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "i1946: restore LOOK|BLOCK_INTERACT");

        // Zero-lag live mouse look accumulation (100 * 0.15 = 15 deg yaw, 1000 * 0.15 clamped to 90 pitch).
        Mc264DetachedCamera.onMouseTurnPlayer(null, 100.0, 1000.0);
        check(Math.abs(Mc264DetachedCamera.liveYaw() - 195.0f) < 1.0e-4f, "liveYaw updated");
        check(Mc264DetachedCamera.livePitch() == 90.0f, "livePitch clamped");
        check(Mc264DetachedCamera.liveRoll() == 20.0f, "liveRoll preserved across mouse look");

        // Lightmap override forces needsUpdate once on change, then stays idempotent.
        LightmapRenderState lms = new LightmapRenderState();
        lms.needsUpdate = false;
        lms.brightness = 0.5f;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(lms.needsUpdate && lms.brightness == 16.0f, "lightmap forced update + 16.0");
        lms.needsUpdate = false;
        lms.brightness = 0.5f;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(!lms.needsUpdate && lms.brightness == 16.0f, "lightmap idempotent when unchanged");

        // Reset restores everything and forces one lightmap refresh back to vanilla.
        ops.reset(null, null);
        check(!Mc264DetachedCamera.isActive(), "reset clears active");
        check(Mc264DetachedCamera.liveRoll() == 0.0f, "reset clears liveRoll");
        check(Mc264DetachedCamera.activeInputCapFlags() == 0, "reset clears input cap");
        check(Mc264DetachedCamera.activeLightmapBrightness() < 0.0f, "reset clears lightmap");
        lms.needsUpdate = false;
        lms.brightness = 0.5f;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(lms.needsUpdate && lms.brightness == 0.5f, "lightmap refresh after reset");

        // #1777: Gpu.set_lightmap_night_vision (validation, max intensity + highest-slot tie-break, onLightmapRender, dedup, lifecycle).
        Mc264DetachedCamera.resetLightmapNightVision();
        check(!Mc264DetachedCamera.isLightmapNightVisionActive(), "nv initially inactive");
        check(Mc264DetachedCamera.activeLightmapNightVisionIntensity() == -1.0f, "nv idle intensity -1");
        check(Mc264DetachedCamera.activeLightmapNightVisionRgb() == 0, "nv idle rgb 0");
        byte[] nvOut = new byte[1];
        byte[] nvReq = new byte[12];
        com.marrow.hostcore.PlayerOpsCodec.putLe32(nvReq, 0, 1);
        com.marrow.hostcore.PlayerOpsCodec.putLe32(nvReq, 4, Float.floatToRawIntBits(0.6f));
        com.marrow.hostcore.PlayerOpsCodec.putLe32(nvReq, 8, 0x009FB5EA);
        check(Mc264DetachedCamera.syncSetLightmapNightVision(null, new byte[11], 11, nvOut, 1) == -1, "nv short");
        check(Mc264DetachedCamera.syncSetLightmapNightVision(null, new byte[13], 13, nvOut, 1) == -1, "nv long");
        check(Mc264DetachedCamera.syncSetLightmapNightVision(null, nvReq, 12, nvOut, 0) == -1, "nv 0 outCap");
        check(Mc264DetachedCamera.syncSetLightmapNightVision(null, nvReq, 12, nvOut, 1) == 1 && nvOut[0] == 1, "nv slot 1 set");
        // Invalid values rejected without wiping slot 1.
        check(!Mc264DetachedCamera.setLightmapNightVision(1, Float.NaN, 0), "nv reject NaN");
        check(!Mc264DetachedCamera.setLightmapNightVision(1, Float.POSITIVE_INFINITY, 0), "nv reject +Inf");
        check(!Mc264DetachedCamera.setLightmapNightVision(1, Float.NEGATIVE_INFINITY, 0), "nv reject -Inf");
        check(!Mc264DetachedCamera.setLightmapNightVision(1, 1.01f, 0), "nv reject >1");
        check(!Mc264DetachedCamera.setLightmapNightVision(1, 0.5f, 0xFF000000), "nv reject alpha bits");
        check(!Mc264DetachedCamera.setLightmapNightVision(-1, 0.5f, 0), "nv reject neg slot");
        check(!Mc264DetachedCamera.setLightmapNightVision(1024, 0.5f, 0), "nv reject slot 1024");
        check(Mc264DetachedCamera.activeLightmapNightVisionIntensity() == 0.6f
            && Mc264DetachedCamera.activeLightmapNightVisionRgb() == 0x009FB5EA, "nv preserves slot 1");

        // onLightmapRender applies when modIntensity > vanilla, forces needsUpdate once, preserves >= real Night Vision.
        org.joml.Vector3fc vanillaCol = new org.joml.Vector3f(0.2f, 0.9f, 0.2f);
        lms.needsUpdate = false;
        lms.nightVisionEffectIntensity = 0.2f;
        lms.nightVisionColor = vanillaCol;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(lms.needsUpdate && lms.nightVisionEffectIntensity == 0.6f, "nv raises intensity + needsUpdate");
        check(Math.abs(lms.nightVisionColor.x() - 159.0f / 255.0f) < 1.0e-5f
            && Math.abs(lms.nightVisionColor.y() - 181.0f / 255.0f) < 1.0e-5f
            && Math.abs(lms.nightVisionColor.z() - 234.0f / 255.0f) < 1.0e-5f, "nv sets RGB24 Vector3fc");
        lms.needsUpdate = false;
        lms.nightVisionEffectIntensity = 0.6f;
        lms.nightVisionColor = vanillaCol;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(!lms.needsUpdate && lms.nightVisionColor == vanillaCol, "nv equal real effect keeps vanilla color");
        lms.nightVisionEffectIntensity = 0.9f;
        lms.nightVisionColor = vanillaCol;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(lms.nightVisionEffectIntensity == 0.9f && lms.nightVisionColor == vanillaCol, "nv stronger real effect wins");

        // Tie-break by highest slot; higher intensity wins; rgb=0 keeps vanilla color.
        check(Mc264DetachedCamera.setLightmapNightVision(4, 0.6f, 0x00112233), "nv slot 4 tie");
        check(Mc264DetachedCamera.activeLightmapNightVisionRgb() == 0x00112233, "nv tie-break highest slot");
        check(Mc264DetachedCamera.setLightmapNightVision(2, 0.85f, 0), "nv slot 2 higher rgb=0");
        lms.needsUpdate = false;
        lms.nightVisionEffectIntensity = 0.0f;
        lms.nightVisionColor = vanillaCol;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(lms.needsUpdate && lms.nightVisionEffectIntensity == 0.85f && lms.nightVisionColor == vanillaCol,
            "nv rgb=0 keeps vanilla color");

        // -0.0 normalizes to +0.0; any finite negative clears; clearSlot (403) and reset clear + trigger refresh.
        check(Mc264DetachedCamera.setLightmapNightVision(2, -0.25f, 0), "nv clear slot 2 with -0.25");
        check(Mc264DetachedCamera.activeLightmapNightVisionRgb() == 0x00112233, "nv falls back to slot 4");
        Mc264ClientParticles.clearSlot(4);
        check(Mc264DetachedCamera.activeLightmapNightVisionRgb() == 0x009FB5EA, "nv clearSlot(4) falls back to slot 1");
        check(Mc264DetachedCamera.setLightmapNightVision(1, -0.0f, 0), "nv -0.0 set");
        check(Float.floatToRawIntBits(Mc264DetachedCamera.activeLightmapNightVisionIntensity()) == 0, "nv -0.0 -> +0.0");
        Mc264ClientParticles.reset();
        check(!Mc264DetachedCamera.isLightmapNightVisionActive(), "nv cleared on ClientParticles.reset");
        lms.needsUpdate = false;
        lms.nightVisionEffectIntensity = 0.0f;
        lms.nightVisionColor = vanillaCol;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(lms.needsUpdate && lms.nightVisionEffectIntensity == 0.0f, "nv refresh after clear");
        // RenderpearlFrameAccel.shouldSkipLightmapRender runs onLightmapRender before hashing both fields.
        check(Mc264DetachedCamera.setLightmapNightVision(5, 0.7f, 0x00336699), "nv slot 5 for dedup");
        lms.needsUpdate = false;
        lms.nightVisionEffectIntensity = 0.0f;
        lms.nightVisionColor = vanillaCol;
        boolean _skip = RenderpearlFrameAccel.shouldSkipLightmapRender(null, lms);
        check(lms.nightVisionEffectIntensity == 0.7f && lms.nightVisionColor != vanillaCol,
            "shouldSkipLightmapRender applies onLightmapRender first (skip=" + _skip + ")");
        ops.reset(null, null);
        check(!Mc264DetachedCamera.isLightmapNightVisionActive(), "nv cleared on CameraOps.reset");
    }

    private static void testIssue981WindowFocusResolution() throws Exception {
        long h1 = 0x1000_2000L;
        long h2 = 0x3000_4000L;
        // Dedicated server always reports unfocused.
        check(!Mc264Adapter.computeWindowFocused(true, false, true, true, h1, h1), "i981: dedicated server false");
        check(!Mc264Adapter.computeWindowFocused(true, true, true, true, h1, h1), "i981: dedicated headless false");
        // Headless mode follows simulated agent focus only (never stale Window.focused=true).
        check(Mc264Adapter.computeWindowFocused(false, true, true, false, 0L, 0L), "i981: headless simFocused true");
        check(!Mc264Adapter.computeWindowFocused(false, true, false, true, h1, h1), "i981: headless !simFocused false");
        // Non-headless requires Window.isFocused(), non-zero handle, and matching SDL_GetKeyboardFocus().
        check(Mc264Adapter.computeWindowFocused(false, false, false, true, h1, h1), "i981: focused window true");
        // SDL3 queues SDL_EVENT_KEY_UP before SDL_EVENT_WINDOW_FOCUS_LOST while clearing SDL_GetKeyboardFocus().
        check(!Mc264Adapter.computeWindowFocused(false, false, false, true, h1, 0L), "i981: key-up before focus-lost false");
        check(!Mc264Adapter.computeWindowFocused(false, false, false, true, h1, h2), "i981: other SDL window focused false");
        // Focus-lost already applied on Window (even if SDL keyboard focus moved back in same pump).
        check(!Mc264Adapter.computeWindowFocused(false, false, false, false, h1, h1), "i981: Window.isFocused false");
        check(!Mc264Adapter.computeWindowFocused(false, false, false, true, 0L, 0L), "i981: zero handle false");

        // Bytecode ordering contract: dispatchInput syncs focus on both branches before pushClientEvent/dispatchIfActive,
        // and onMouseButton/onMouseScroll sync focus before screen-mouse hooks.
        byte[] bytes;
        try (InputStream in = Mc264Adapter.class.getResourceAsStream("Mc264Adapter.class")) {
            check(in != null, "i981: Mc264Adapter.class readable");
            bytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        boolean sawDispatch = false;
        boolean sawOnMouseBtn = false;
        boolean sawSample = false;
        boolean sawOnWindowFocus = false;
        for (MethodModel mm : cm.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mn = mm.methodName().stringValue();
            if ("dispatchInput".equals(mn)) {
                sawDispatch = true;
                int idxScreen = -1;
                int idxFocus = -1;
                int idxPush = -1;
                int idxHook = -1;
                int pos = 0;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("syncScreenOpenFlag".equals(n) && idxScreen < 0) idxScreen = pos;
                        if ("syncWindowFocus".equals(n) && idxFocus < 0) idxFocus = pos;
                        if ("pushClientEvent".equals(n) && idxPush < 0) idxPush = pos;
                        if ("dispatchIfActive".equals(n) && idxHook < 0) idxHook = pos;
                        pos++;
                    }
                }
                check(idxScreen >= 0 && idxFocus >= 0 && idxPush >= 0 && idxHook >= 0,
                    "i981: dispatchInput calls syncScreenOpenFlag, syncWindowFocus, pushClientEvent, dispatchIfActive");
                check(idxScreen < idxPush && idxFocus < idxPush && idxPush < idxHook,
                    "i981: dispatchInput syncs focus before pushClientEvent and dispatchIfActive");
            } else if ("onMouseButton".equals(mn)) {
                sawOnMouseBtn = true;
                int idxFocus = -1;
                int idxSm = -1;
                int pos = 0;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("syncWindowFocus".equals(n) && idxFocus < 0) idxFocus = pos;
                        if ("onMarrowScreenButton".equals(n) && idxSm < 0) idxSm = pos;
                        pos++;
                    }
                }
                check(idxFocus >= 0 && idxSm >= 0 && idxFocus < idxSm,
                    "i981: onMouseButton syncs focus before onMarrowScreenButton");
            } else if ("sampleWindowFocused".equals(mn)) {
                sawSample = true;
                boolean callsSdlFocus = false;
                boolean callsWinFocused = false;
                boolean usesReflect = false;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String n = inv.name().stringValue();
                        if (owner.startsWith("java/lang/reflect/")) usesReflect = true;
                        if ("org/lwjgl/sdl/SDLKeyboard".equals(owner) && "SDL_GetKeyboardFocus".equals(n)) callsSdlFocus = true;
                        if ("com/mojang/blaze3d/platform/Window".equals(owner) && "isFocused".equals(n)) callsWinFocused = true;
                    }
                }
                check(callsSdlFocus && callsWinFocused && !usesReflect,
                    "i981: sampleWindowFocused calls Window.isFocused and SDL_GetKeyboardFocus with zero reflection");
            } else if ("onWindowFocus".equals(mn) && "(Z)V".equals(mm.methodType().stringValue())) {
                sawOnWindowFocus = true;
            }
        }
        check(sawDispatch && sawOnMouseBtn && sawSample && sawOnWindowFocus,
            "i981: Mc264Adapter exposes expected window-focus methods");
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static void testIssue1040LiveKeyMappings() throws Exception {
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeCls.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Options opts = (Options) unsafeCls.getMethod("allocateInstance", Class.class).invoke(unsafe, Options.class);

        // Populate all 21 canonical ACTION_* mappings (0..20) with distinct defaults.
        KeyMapping keyUp = new KeyMapping("key.marrow.t1040.up", InputConstants.KEY_W, null);
        KeyMapping keyDown = new KeyMapping("key.marrow.t1040.down", 22, null);
        KeyMapping keyLeft = new KeyMapping("key.marrow.t1040.left", 4, null); // SDL scancode 4 == KEY_A
        KeyMapping keyRight = new KeyMapping("key.marrow.t1040.right", 7, null);
        KeyMapping keyJump = new KeyMapping("key.marrow.t1040.jump", InputConstants.KEY_SPACE, null);
        KeyMapping keyShift = new KeyMapping("key.marrow.t1040.shift", 225, null);
        KeyMapping keySprint = new KeyMapping("key.marrow.t1040.sprint", 224, null);
        KeyMapping keyAttack = new KeyMapping("key.marrow.t1040.attack",
            InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_LEFT, null);
        KeyMapping keyUse = new KeyMapping("key.marrow.t1040.use",
            InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_RIGHT, null);
        KeyMapping[] hotbar = new KeyMapping[9];
        for (int i = 0; i < 9; i++) {
            hotbar[i] = new KeyMapping("key.marrow.t1040.hotbar." + (i + 1), 30 + i, null);
        }
        KeyMapping keyDrop = new KeyMapping("key.marrow.t1040.drop", 20, null);
        KeyMapping keySwap = new KeyMapping("key.marrow.t1040.swap", 9, null);
        KeyMapping keyInv = new KeyMapping("key.marrow.t1040.inv", 8, null);

        setField(opts, "keyUp", keyUp);
        setField(opts, "keyDown", keyDown);
        setField(opts, "keyLeft", keyLeft);
        setField(opts, "keyRight", keyRight);
        setField(opts, "keyJump", keyJump);
        setField(opts, "keyShift", keyShift);
        setField(opts, "keySprint", keySprint);
        setField(opts, "keyAttack", keyAttack);
        setField(opts, "keyUse", keyUse);
        setField(opts, "keyHotbarSlots", hotbar);
        setField(opts, "keyDrop", keyDrop);
        setField(opts, "keySwapOffhand", keySwap);
        setField(opts, "keyInventory", keyInv);

        // Default mouse buttons (SDL3: 1 left, 2 middle, 3 right).
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)) == (1 << 7),
            "i1040: left click matches ACTION_ATTACK");
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, 0)) == (1 << 8),
            "i1040: right click (SDL 3) matches ACTION_USE");
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_MIDDLE, 0)) == 0,
            "i1040: middle click (SDL 2) unbound");
        // Null event guards with non-null Options.
        check(Mc264Adapter.actionMaskForKey(opts, null) == 0, "i1040: null KeyEvent -> 0");
        check(Mc264Adapter.actionMaskForMouse(opts, null) == 0, "i1040: null MouseButtonInfo -> 0");

        // All 9 hotbar slots map to bits 9..17; forward=0, inventory=20.
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(InputConstants.KEY_W, 0, 0, false)) == (1 << 0),
            "i1040: KEY_W matches ACTION_FORWARD");
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(8, 0, 0, false)) == (1 << 20),
            "i1040: E matches ACTION_INVENTORY");
        for (int i = 0; i < 9; i++) {
            check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(30 + i, 0, 0, false)) == (1 << (9 + i)),
                "i1040: hotbar slot " + (i + 1));
        }

        // Rebind ACTION_ATTACK to R (SDL scancode 21).
        keyAttack.setKey(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_R));
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(InputConstants.KEY_R, 114, 0, false)) == (1 << 7),
            "i1040: rebound R matches ACTION_ATTACK");
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)) == 0,
            "i1040: left click no longer matches ACTION_ATTACK after rebind");

        // Multiple actions bound to the same key OR together.
        keyUse.setKey(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_R));
        keyInv.setKey(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_R));
        int wantMulti = (1 << 7) | (1 << 8) | (1 << 20);
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(InputConstants.KEY_R, 114, 0, true)) == wantMulti,
            "i1040: multiple actions on R OR together");

        // Unmapped SDL3 scancode (sdlKey(257) == -1) still matches via KeyEvent.key().
        check(InputDpiNormalizer.sdlKey(257) == -1, "i1040: scancode 257 is unmapped in GLFW");
        keyDrop.setKey(InputConstants.Type.KEYBOARD.getOrCreate(257));
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(257, 0, 0, false)) == (1 << 18),
            "i1040: unmapped SDL3 scancode 257 matches ACTION_DROP");

        // Unbound mapping (InputConstants.UNKNOWN = KEYBOARD 0) never matches scancode 0.
        keySwap.setKey(InputConstants.UNKNOWN);
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(0, 0, 0, false)) == 0,
            "i1040: unbound mapping does not match scancode 0");

        // Extra mouse buttons (4 and 32), multi-bind on mouse, and no cross-match with KEYBOARD 4 (KEY_A).
        keyAttack.setKey(InputConstants.Type.MOUSE.getOrCreate(4));
        keySwap.setKey(InputConstants.Type.MOUSE.getOrCreate(4));
        keyDrop.setKey(InputConstants.Type.MOUSE.getOrCreate(32));
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(4, 0)) == ((1 << 7) | (1 << 19)),
            "i1040: mouse 4 ORs ACTION_ATTACK and ACTION_SWAP_HANDS without matching KEY_A");
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(4, 0, 0, false)) == (1 << 2),
            "i1040: KEY_A (scancode 4) matches only ACTION_LEFT, not mouse 4");
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(32, 0)) == (1 << 18),
            "i1040: mouse 32 matches ACTION_DROP");

        // All 21 actions bound to the same key yield ACTION_VALID_MASK.
        InputConstants.Key shared = InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_SPACE);
        for (KeyMapping km : new KeyMapping[] {
            keyUp, keyDown, keyLeft, keyRight, keyJump, keyShift, keySprint,
            keyAttack, keyUse, keyDrop, keySwap, keyInv
        }) {
            km.setKey(shared);
        }
        for (KeyMapping km : hotbar) {
            km.setKey(shared);
        }
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(InputConstants.KEY_SPACE, 0, 0, false))
                == HostAbi.ACTION_VALID_MASK,
            "i1040: all 21 actions bound to one key equal ACTION_VALID_MASK");
    }

    private static void testIssue1040RawInputActionMask() throws Exception {
        // Pure null-safety checks (no InputConstants.<clinit> / LogUtils needed).
        check(Mc264Adapter.actionMaskForKey(null, null) == 0, "i1040: null opts/key -> 0");
        check(Mc264Adapter.actionMaskForKey(null, new KeyEvent(21, 114, 0, false)) == 0, "i1040: null opts key -> 0");
        check(Mc264Adapter.actionMaskForMouse(null, null) == 0, "i1040: null opts/mouse -> 0");
        check(Mc264Adapter.actionMaskForMouse(null, new MouseButtonInfo(1, 0)) == 0, "i1040: null opts mouse -> 0");

        // Bytecode contract on Mc264Adapter (always runs on compile-only CI classpath).
        byte[] bytes;
        try (InputStream in = Mc264Adapter.class.getResourceAsStream("Mc264Adapter.class")) {
            check(in != null, "i1040: Mc264Adapter.class readable");
            bytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        boolean sawKeyHelper = false;
        boolean sawMouseHelper = false;
        boolean sawOnKey = false;
        boolean sawOnMouse = false;
        boolean sawOnChar = false;
        boolean sawOnScroll = false;
        for (MethodModel mm : cm.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mn = mm.methodName().stringValue();
            if ("actionMaskForKey".equals(mn)) {
                sawKeyHelper = true;
                boolean callsMatches = false;
                boolean usesReflect = false;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        if (owner.startsWith("java/lang/reflect/")) usesReflect = true;
                        if ("net/minecraft/client/KeyMapping".equals(owner)
                            && "matches".equals(inv.name().stringValue())
                            && "(Lnet/minecraft/client/input/KeyEvent;)Z".equals(inv.typeSymbol().descriptorString())) {
                            callsMatches = true;
                        }
                    }
                }
                check(callsMatches && !usesReflect, "i1040: actionMaskForKey uses KeyMapping.matches(KeyEvent) without reflection");
            } else if ("actionMaskForMouse".equals(mn)) {
                sawMouseHelper = true;
                boolean callsMatchesMouse = false;
                boolean usesReflect = false;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        if (owner.startsWith("java/lang/reflect/")) usesReflect = true;
                        if ("net/minecraft/client/KeyMapping".equals(owner)
                            && "matchesMouse".equals(inv.name().stringValue())
                            && "(Lnet/minecraft/client/input/MouseButtonEvent;)Z".equals(inv.typeSymbol().descriptorString())) {
                            callsMatchesMouse = true;
                        }
                    }
                }
                check(callsMatchesMouse && !usesReflect, "i1040: actionMaskForMouse uses KeyMapping.matchesMouse without reflection");
            } else if ("onKeyPress".equals(mn)) {
                sawOnKey = true;
                int idxMask = -1;
                int idxPack = -1;
                int idxDispatch = -1;
                int pos = 0;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("actionMaskForKey".equals(n) && idxMask < 0) idxMask = pos;
                        if ("packInputEventAction".equals(n) && idxPack < 0) idxPack = pos;
                        if ("dispatchInput".equals(n) && idxDispatch < 0) idxDispatch = pos;
                        pos++;
                    }
                }
                check(idxMask >= 0 && idxPack > idxMask && idxDispatch > idxPack,
                    "i1040: onKeyPress computes and packs actionMask before dispatchInput");
            } else if ("onMouseButton".equals(mn)) {
                sawOnMouse = true;
                int idxMask = -1;
                int idxPack = -1;
                int idxDispatch = -1;
                int lastPhysPut = -1;
                int pos = 0;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof FieldInstruction fi
                        && fi.opcode() == Opcode.PUTFIELD
                        && "physicalMouseButtons".equals(fi.name().stringValue())) {
                        lastPhysPut = pos;
                        pos++;
                    } else if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("actionMaskForMouse".equals(n) && idxMask < 0) idxMask = pos;
                        if ("packInputEventAction".equals(n) && idxPack < 0) idxPack = pos;
                        if ("dispatchInput".equals(n) && idxDispatch < 0) idxDispatch = pos;
                        pos++;
                    }
                }
                check(idxMask >= 0 && idxPack > idxMask && idxDispatch > idxPack,
                    "i1040: onMouseButton computes and packs actionMask before dispatchInput");
                check(lastPhysPut >= 0 && lastPhysPut < idxDispatch,
                    "i1040: onMouseButton updates physicalMouseButtons before dispatchInput and keeps it on cancel");
            } else if ("onCharTyped".equals(mn) || "onMouseScroll".equals(mn)) {
                if ("onCharTyped".equals(mn)) sawOnChar = true;
                else sawOnScroll = true;
                boolean callsMask = false;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("actionMaskForKey".equals(n) || "actionMaskForMouse".equals(n)
                            || "packInputEventAction".equals(n)) {
                            callsMask = true;
                        }
                    }
                }
                check(!callsMask, "i1040: " + mn + " does not attach an actionMask");
            }
        }
        check(sawKeyHelper && sawMouseHelper && sawOnKey && sawOnMouse && sawOnChar && sawOnScroll,
            "i1040: Mc264Adapter exposes expected action-mask and input methods");

        ClassLoader cl = Mc264PillarKFcTest.class.getClassLoader();
        boolean hasRuntimeDeps = cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null
            && cl.getResource("org/apache/logging/log4j/LogManager.class") != null
            && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && cl.getResource("com/mojang/authlib/GameProfile.class") != null
            && cl.getResource("io/netty/handler/codec/DecoderException.class") != null;
        if (hasRuntimeDeps) {
            testIssue1040LiveKeyMappings();
        } else {
            System.out.println("[Mc264PillarKFcTest] SKIP i1040 live KeyMapping checks (runtime logging/commons-lang3/authlib/netty-codec not on compile-only CP)");
        }
    }

    private static void checkNear(float got, float want, float eps, String msg) {
        check(Float.isFinite(got) && Math.abs(got - want) <= eps, msg + " (got " + got + ", want " + want + ")");
    }

    private static Quaternionf vanillaCamRotation(float yawDeg, float pitchDeg) {
        float degToRad = (float) (Math.PI / 180.0);
        return new Quaternionf().rotationYXZ((float) Math.PI - yawDeg * degToRad, -pitchDeg * degToRad, 0.0f);
    }

    private static void testIssue1037CameraRoll() throws Exception {
        check(Mc264DetachedCamera.hasCameraRollHandles(), "i1037: Camera basis and dirty-flag VarHandles resolved");

        // Facing North (yaw=180, pitch=0): forwards=(0,0,-1), up=(0,1,0), left=(-1,0,0), right=(+1,0,0).
        // Positive roll (+20 deg) tilts camera to the right: up tilts toward +X, left rises toward +Y.
        Quaternionf rot = vanillaCamRotation(180.0f, 0.0f);
        Vector3f fwd = new Vector3f(0f, 0f, -1f).rotate(rot);
        Vector3f up = new Vector3f(0f, 1f, 0f).rotate(rot);
        Vector3f left = new Vector3f(-1f, 0f, 0f).rotate(rot);
        float s20 = (float) Math.sin(Math.toRadians(20.0));
        float c20 = (float) Math.cos(Math.toRadians(20.0));
        check(Mc264DetachedCamera.applyRollToBasis(rot, fwd, up, left, 20.0f), "i1037: +20 deg applied");
        checkNear(fwd.x, 0f, 1e-5f, "i1037: north fwd.x");
        checkNear(fwd.y, 0f, 1e-5f, "i1037: north fwd.y");
        checkNear(fwd.z, -1f, 1e-5f, "i1037: north fwd.z");
        checkNear(up.x, s20, 1e-5f, "i1037: north +20 up tilts right (+X)");
        checkNear(up.y, c20, 1e-5f, "i1037: north +20 up.y");
        checkNear(left.x, -c20, 1e-5f, "i1037: north +20 left.x");
        checkNear(left.y, s20, 1e-5f, "i1037: north +20 left rises (+Y)");

        // View space matches GameRenderer.bobHurt positive Axis.ZP death tilt: world right rises, world up leans left.
        Matrix4f view = new Matrix4f().rotation(new Quaternionf(rot).conjugate());
        Matrix4f expectedView = new Matrix4f().rotateZ((float) Math.toRadians(20.0));
        check(view.equals(expectedView, 1e-5f), "i1037: viewRotationMatrix equals R_z(+20 deg)");
        Vector3f worldRightInView = view.transformDirection(new Vector3f(1f, 0f, 0f));
        Vector3f worldUpInView = view.transformDirection(new Vector3f(0f, 1f, 0f));
        checkNear(worldRightInView.y, s20, 1e-5f, "i1037: horizon right rises in view space");
        checkNear(worldUpInView.x, -s20, 1e-5f, "i1037: world up leans left in view space");

        // Hand-follow math (GameRenderer.renderItemInHand): PoseStack = V^-1, ModelView = V.
        // World-space hand up matches rolled camera up; view-space V * V^-1 stays identity (anchored to camera).
        Matrix4f invView = view.invert(new Matrix4f());
        Vector3f handWorldUp = invView.transformDirection(new Vector3f(0f, 1f, 0f));
        checkNear(handWorldUp.x, up.x, 1e-5f, "i1037: hand world up.x rolls with camera");
        checkNear(handWorldUp.y, up.y, 1e-5f, "i1037: hand world up.y rolls with camera");
        check(new Matrix4f(view).mul(invView).equals(new Matrix4f(), 1e-5f), "i1037: hand stays anchored in view space");

        // Facing South (yaw=0): right is -X. Facing West (yaw=90): right is -Z.
        Quaternionf south = vanillaCamRotation(0.0f, 0.0f);
        Vector3f sUp = new Vector3f();
        check(Mc264DetachedCamera.applyRollToBasis(south, null, sUp, null, 90.0f), "i1037: south +90 applied");
        checkNear(sUp.x, -1f, 1e-5f, "i1037: south +90 up points -X (right)");
        checkNear(sUp.y, 0f, 1e-5f, "i1037: south +90 up.y");

        Quaternionf west = vanillaCamRotation(90.0f, 0.0f);
        Vector3f wUp = new Vector3f();
        check(Mc264DetachedCamera.applyRollToBasis(west, null, wUp, null, 90.0f), "i1037: west +90 applied");
        checkNear(wUp.z, -1f, 1e-5f, "i1037: west +90 up points -Z (right)");

        // Negative roll, 180, 380 (wraps to +20), and pitched camera preserve forward vector.
        Quaternionf pitched = vanillaCamRotation(35.0f, -25.0f);
        Vector3f pFwdBefore = new Vector3f(0f, 0f, -1f).rotate(pitched);
        Vector3f pFwdAfter = new Vector3f();
        Vector3f pUp = new Vector3f();
        Vector3f pLeft = new Vector3f();
        check(Mc264DetachedCamera.applyRollToBasis(pitched, pFwdAfter, pUp, pLeft, -20.0f), "i1037: pitched -20 applied");
        check(pFwdBefore.distance(pFwdAfter) < 1e-5f, "i1037: roll preserves pitched forward vector");
        checkNear(pUp.dot(pLeft), 0f, 1e-5f, "i1037: up orthogonal to left");
        checkNear(pUp.dot(pFwdAfter), 0f, 1e-5f, "i1037: up orthogonal to fwd");

        Quaternionf wrap = vanillaCamRotation(180.0f, 0.0f);
        check(Mc264DetachedCamera.applyRollToBasis(wrap, null, null, null, 380.0f), "i1037: 380 deg applied");
        check(new Matrix4f().rotation(new Quaternionf(wrap).conjugate()).equals(expectedView, 1e-5f),
            "i1037: 380 deg matches 20 deg");

        // Zero, -0, multiples of 360, null, and non-finite rolls are no-ops; Float.MAX_VALUE stays finite.
        Quaternionf id = new Quaternionf();
        for (float noop : new float[] { 0.0f, -0.0f, 360.0f, -720.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            check(!Mc264DetachedCamera.applyRollToBasis(id, null, null, null, noop), "i1037: noop roll " + noop);
            check(id.equals(new Quaternionf(), 0f), "i1037: noop leaves quaternion unchanged");
        }
        check(!Mc264DetachedCamera.applyRollToBasis(null, null, null, null, 20.0f), "i1037: null quaternion ignored");
        Quaternionf huge = new Quaternionf();
        Mc264DetachedCamera.applyRollToBasis(huge, null, null, null, Float.MAX_VALUE);
        check(huge.isFinite(), "i1037: Float.MAX_VALUE roll remains finite");

        // Bytecode contracts on 26.4.1 Camera.update (alignWithEntity before prepareCullFrustum)
        // and GameRenderer.renderItemInHand (PoseStack gets viewRotationMatrix.invert, ModelView gets viewRotationMatrix).
        try (InputStream in = Camera.class.getResourceAsStream("Camera.class")) {
            check(in != null, "i1037: Camera.class readable");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            int idxAlign = -1;
            int idxFrustum = -1;
            for (MethodModel mm : cm.methods()) {
                if ("update".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                    int pos = 0;
                    for (CodeElement el : mm.code().get()) {
                        if (el instanceof InvokeInstruction inv) {
                            if ("alignWithEntity".equals(inv.name().stringValue()) && idxAlign < 0) idxAlign = pos;
                            if ("prepareCullFrustum".equals(inv.name().stringValue()) && idxFrustum < 0) idxFrustum = pos;
                            pos++;
                        }
                    }
                }
            }
            check(idxAlign >= 0 && idxFrustum > idxAlign,
                "i1037: Camera.update runs alignWithEntity before prepareCullFrustum");
        }
        try (InputStream in = Camera.class.getResourceAsStream("/net/minecraft/client/renderer/GameRenderer.class")) {
            check(in != null, "i1037: GameRenderer.class readable");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            int viewReads = 0;
            boolean sawInvert = false;
            boolean sawMulPose = false;
            boolean sawMvMul = false;
            for (MethodModel mm : cm.methods()) {
                if ("renderItemInHand".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                    for (CodeElement el : mm.code().get()) {
                        if (el instanceof FieldInstruction fi && "viewRotationMatrix".equals(fi.name().stringValue())) {
                            viewReads++;
                        } else if (el instanceof InvokeInstruction inv) {
                            String n = inv.name().stringValue();
                            String owner = inv.owner().asInternalName();
                            if ("invert".equals(n) && "org/joml/Matrix4f".equals(owner)) sawInvert = true;
                            if ("mulPose".equals(n) && "com/mojang/blaze3d/vertex/PoseStack".equals(owner)) sawMulPose = true;
                            if ("mul".equals(n) && "org/joml/Matrix4fStack".equals(owner)) sawMvMul = true;
                        }
                    }
                }
            }
            check(viewReads >= 2 && sawInvert && sawMulPose && sawMvMul,
                "i1037: GameRenderer.renderItemInHand wraps hand with viewRotationMatrix^-1 and viewRotationMatrix");
        }

        // Live Camera + CameraRenderState checks (isolated for compile-only 18-JAR MARROW_MC264_CP).
        try {
            LiveCameraRuntimeChecks.run();
        } catch (NoClassDefFoundError | ExceptionInInitializerError e) {
            System.out.println("[Mc264PillarKFcTest] NOTE: skipped LiveCameraRuntimeChecks (compile-only MARROW_MC264_CP): " + e);
        }
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never fails on {@code Minecraft}/{@code BlockPos} clinit. */
    private static final class LiveCameraRuntimeChecks {
        static void run() {
            Mc264DetachedCamera.reset(null);
            try {
                int fl = LodBridgeCodec.CAM_DETACH_ACTIVE | LodBridgeCodec.CAM_DETACH_SNAP_ROTATION;
                Camera cam = new Camera();
                Matrix4f view = new Matrix4f();

                Mc264DetachedCamera.applyDetachedSpec(
                    new DetachedCameraSpec(fl, 0, 64, 0, 0, 64, 0, 180f, 0f, 0, 0, 0, 0, 20f), null);
                check(Mc264DetachedCamera.onCameraAlignWithEntity(cam, 0.5f), "i1037 live: alignWithEntity +20");
                float s20 = (float) Math.sin(Math.toRadians(20.0));
                float c20 = (float) Math.cos(Math.toRadians(20.0));
                checkNear(cam.upVector().x(), s20, 1e-5f, "i1037 live: cam.upVector.x +20");
                checkNear(cam.upVector().y(), c20, 1e-5f, "i1037 live: cam.upVector.y +20");
                checkNear(cam.leftVector().y(), s20, 1e-5f, "i1037 live: cam.leftVector.y +20");
                checkNear(cam.forwardVector().z(), -1f, 1e-5f, "i1037 live: cam.forwardVector.z");
                cam.getViewRotationMatrix(view);
                check(view.equals(new Matrix4f().rotateZ((float) Math.toRadians(20.0)), 1e-5f),
                    "i1037 live: cam.getViewRotationMatrix +20");

                // Compose with RenderpearlWorldBridge.applyCameraOffset once (no double-application).
                CameraRenderState crs = new CameraRenderState();
                crs.orientation.set(cam.rotation());
                cam.getViewRotationMatrix(crs.viewRotationMatrix);
                try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
                    bridge.setCameraOffset(new RenderpearlWorldBridge.CameraOffset(
                        true, false, 3f, -2f, 5f, 1f, 0f, 0f, 0f));
                    bridge.applyCameraOffset(crs);
                }
                Quaternionf wantQ = new Quaternionf(cam.rotation()).rotateYXZ(
                    (float) Math.toRadians(-3.0), (float) Math.toRadians(2.0), (float) Math.toRadians(5.0));
                Matrix4f wantView = new Matrix4f().rotation(new Quaternionf(wantQ).conjugate());
                check(crs.viewRotationMatrix.equals(wantView, 1e-5f),
                    "i1037 live: applyCameraOffset composes once on top of detached roll");

                // Updating roll to -45 and back to 0 invalidates cachedViewRotMatrix cleanly.
                Mc264DetachedCamera.applyDetachedSpec(
                    new DetachedCameraSpec(LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 64, 0, 0, 64, 0, 180f, 0f, 0, 0, 0, 0, -45f), null);
                check(Mc264DetachedCamera.onCameraAlignWithEntity(cam, 0.5f), "i1037 live: alignWithEntity -45");
                cam.getViewRotationMatrix(view);
                check(view.equals(new Matrix4f().rotateZ((float) Math.toRadians(-45.0)), 1e-5f),
                    "i1037 live: cachedViewRotMatrix invalidated for -45");

                Mc264DetachedCamera.applyDetachedSpec(
                    new DetachedCameraSpec(LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 64, 0, 0, 64, 0, 180f, 0f, 0, 0, 0, 0, 0f), null);
                check(Mc264DetachedCamera.onCameraAlignWithEntity(cam, 0.5f), "i1037 live: alignWithEntity 0");
                cam.getViewRotationMatrix(view);
                check(view.equals(new Matrix4f(), 1e-5f), "i1037 live: roll 0 restores identity view");
                checkNear(cam.upVector().x(), 0f, 1e-5f, "i1037 live: roll 0 restores up.x");
                checkNear(cam.upVector().y(), 1f, 1e-5f, "i1037 live: roll 0 restores up.y");
            } finally {
                Mc264DetachedCamera.reset(null);
            }
        }
    }

    private static int getIntField(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.getInt(target);
    }

    @SuppressWarnings("unchecked")
    private static OptionInstance<Boolean> allocBoolOption(Class<?> unsafeCls, Object unsafe, boolean initial)
        throws Exception {
        OptionInstance<Boolean> opt = (OptionInstance<Boolean>) unsafeCls
            .getMethod("allocateInstance", Class.class).invoke(unsafe, OptionInstance.class);
        setField(opt, "value", Boolean.valueOf(initial));
        return opt;
    }

    private static void testIssue1269LiveToggleKeys() throws Exception {
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeCls.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Options opts = (Options) unsafeCls.getMethod("allocateInstance", Class.class).invoke(unsafe, Options.class);
        Mc264Adapter ad = (Mc264Adapter) unsafeCls.getMethod("allocateInstance", Class.class)
            .invoke(unsafe, Mc264Adapter.class);

        OptionInstance<Boolean> toggleCrouch = allocBoolOption(unsafeCls, unsafe, true);
        OptionInstance<Boolean> toggleSprint = allocBoolOption(unsafeCls, unsafe, true);
        OptionInstance<Boolean> toggleAttack = allocBoolOption(unsafeCls, unsafe, true);
        OptionInstance<Boolean> toggleUse = allocBoolOption(unsafeCls, unsafe, true);
        setField(opts, "toggleCrouch", toggleCrouch);
        setField(opts, "toggleSprint", toggleSprint);
        setField(opts, "toggleAttack", toggleAttack);
        setField(opts, "toggleUse", toggleUse);

        KeyMapping keyUp = new KeyMapping("key.marrow.t1269.up", InputConstants.KEY_W, null);
        ToggleKeyMapping keyShift = new ToggleKeyMapping(
            "key.marrow.t1269.shift", 225, null, toggleCrouch::get, true);
        ToggleKeyMapping keySprint = new ToggleKeyMapping(
            "key.marrow.t1269.sprint", 224, null, toggleSprint::get, true);
        ToggleKeyMapping keyAttack = new ToggleKeyMapping(
            "key.marrow.t1269.attack", InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_LEFT,
            null, toggleAttack::get, true);
        ToggleKeyMapping keyUse = new ToggleKeyMapping(
            "key.marrow.t1269.use", InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_RIGHT,
            null, toggleUse::get, false);
        setField(opts, "keyUp", keyUp);
        setField(opts, "keyShift", keyShift);
        setField(opts, "keySprint", keySprint);
        setField(opts, "keyAttack", keyAttack);
        setField(opts, "keyUse", keyUse);

        try {
            // 1. isActionToggleMode checks all four 26.4.1 ToggleKeyMappings and rejects non-toggle keys.
            check(!Mc264Adapter.isActionToggleMode(opts, 0, keyUp), "i1269: keyUp is not toggle");
            check(Mc264Adapter.isActionToggleMode(opts, 5, keyShift), "i1269: sneak toggle active");
            check(Mc264Adapter.isActionToggleMode(opts, 6, keySprint), "i1269: sprint toggle active");
            check(Mc264Adapter.isActionToggleMode(opts, 7, keyAttack), "i1269: attack toggle active");
            check(Mc264Adapter.isActionToggleMode(opts, 8, keyUse), "i1269: use toggle active");
            check(!Mc264Adapter.isActionToggleMode(null, 6, keySprint), "i1269: null opts -> false");
            check(!Mc264Adapter.isActionToggleMode(opts, 6, null), "i1269: null km -> false");

            int[] toggleActions = { 5, 6, 7, 8 };
            ToggleKeyMapping[] toggleKeys = { keyShift, keySprint, keyAttack, keyUse };
            for (int idx = 0; idx < toggleActions.length; idx++) {
                int act = toggleActions[idx];
                int bit = 1 << act;
                ToggleKeyMapping km = toggleKeys[idx];

                // 2. Player already toggled ON -> mod holds -> steady tick -> mod releases -> stays ON.
                KeyMapping.resetToggleKeys();
                km.shouldRestoreStateOnScreenClosed();
                km.setDown(true);
                check(km.isDown(), "i1269 act " + act + ": player toggled on");
                ad.applyModHoldMask(opts, bit, 0);
                check(km.isDown() && getIntField(ad, "modToggleWasOnMask") == bit,
                    "i1269 act " + act + ": 0->1 records player toggle");
                ad.applyModHoldMask(opts, bit, 0);
                check(km.isDown() && getIntField(ad, "modToggleWasOnMask") == bit,
                    "i1269 act " + act + ": 1->1 keeps player toggle");
                ad.applyModHoldMask(opts, 0, 0);
                check(km.isDown(), "i1269 act " + act + ": release preserves player toggle");
                check(getIntField(ad, "modToggleWasOnMask") == 0 && getIntField(ad, "appliedModHoldMask") == 0,
                    "i1269 act " + act + ": release clears masks");

                // 3. Player toggle OFF -> mod holds -> mod releases (even with rawMask bit set) -> OFF.
                KeyMapping.resetToggleKeys();
                check(!km.isDown(), "i1269 act " + act + ": starts off");
                ad.applyModHoldMask(opts, bit, 0);
                check(km.isDown() && getIntField(ad, "modToggleWasOnMask") == 0,
                    "i1269 act " + act + ": 0->1 from off does not record player toggle");
                ad.applyModHoldMask(opts, 0, 0);
                check(!km.isDown(), "i1269 act " + act + ": release clears mod-only toggle");

                ad.applyModHoldMask(opts, bit, 0);
                ad.applyModHoldMask(opts, 0, bit);
                check(!km.isDown(), "i1269 act " + act + ": release ignores physical bit in toggle mode");

                // 4. Player toggle ON -> mod holds -> player presses key to toggle OFF -> steady tick -> release -> OFF.
                km.setDown(true);
                ad.applyModHoldMask(opts, bit, 0);
                km.setDown(true); // physical press flips ToggleKeyMapping from true to false
                check(!km.isDown(), "i1269 act " + act + ": physical press flips off");
                ad.applyModHoldMask(opts, bit, bit);
                check(km.isDown() && getIntField(ad, "modToggleWasOnMask") == 0,
                    "i1269 act " + act + ": steady tick clears recorded toggle and keeps mod hold");
                ad.applyModHoldMask(opts, 0, bit);
                check(!km.isDown(), "i1269 act " + act + ": release respects player toggle-off");

                // 5. Player toggle ON -> mod holds -> player toggles OFF -> mod releases same tick -> stays OFF.
                km.setDown(true);
                ad.applyModHoldMask(opts, bit, 0);
                km.setDown(true);
                ad.applyModHoldMask(opts, 0, 0);
                check(!km.isDown() && getIntField(ad, "modToggleWasOnMask") == 0,
                    "i1269 act " + act + ": same-tick toggle-off + release stays off");
            }

            // 6. Screen open AFTER releaseModHolds (MarrowScreen / applyOpenScreen):
            //    player toggle ON is preserved across releaseAll -> restoreToggleStatesOnScreenClosed.
            KeyMapping.resetToggleKeys();
            keyShift.setDown(true);
            keySprint.setDown(true);
            keyAttack.setDown(true);
            keyUse.setDown(true);
            int allFour = (1 << 5) | (1 << 6) | (1 << 7) | (1 << 8);
            ad.applyModHoldMask(opts, allFour, 0);
            ad.releaseModHolds(opts, 0);
            check(keyShift.isDown() && keySprint.isDown() && keyAttack.isDown() && keyUse.isDown(),
                "i1269: releaseModHolds before Gui.setScreen preserves all 4 player toggles");
            check(getIntField(ad, "modToggleWasOnMask") == 0 && getIntField(ad, "appliedModHoldMask") == 0,
                "i1269: releaseModHolds clears masks");
            KeyMapping.releaseAll();
            check(!keyShift.isDown() && !keySprint.isDown() && !keyAttack.isDown() && !keyUse.isDown(),
                "i1269: vanilla releaseAll resets all toggle keys while screen is open");
            KeyMapping.restoreToggleStatesOnScreenClosed();
            check(keyShift.isDown() && keySprint.isDown(),
                "i1269: vanilla restores keyboard sprint/sneak toggles on screen close");
            check(!keyAttack.isDown() && !keyUse.isDown(),
                "i1269: vanilla leaves mouse attack and shouldRestore=false use off on screen close");

            // 7. Screen open BEFORE releaseModHolds (vanilla Gui.setScreen such as inventory or chat):
            //    player-owned sprint stays queued for restore; mod-only sneak does NOT latch on.
            KeyMapping.resetToggleKeys();
            keyShift.shouldRestoreStateOnScreenClosed();
            keySprint.shouldRestoreStateOnScreenClosed();
            keySprint.setDown(true); // player toggled sprint ON; sneak is OFF
            ad.applyModHoldMask(opts, (1 << 5) | (1 << 6), 0);
            KeyMapping.releaseAll(); // Gui.setScreen ran before applyModInput
            ad.releaseModHolds(opts, 0);
            KeyMapping.restoreToggleStatesOnScreenClosed();
            check(keySprint.isDown(), "i1269: player sprint restored after vanilla screen close");
            check(!keyShift.isDown(), "i1269: mod-only sneak not latched on after vanilla screen close");
            // Re-acquiring the mod hold after screen close still remembers player sprint and not sneak.
            ad.applyModHoldMask(opts, (1 << 5) | (1 << 6), 0);
            ad.applyModHoldMask(opts, 0, 0);
            check(keySprint.isDown() && !keyShift.isDown(),
                "i1269: post-screen re-hold preserves sprint and clears mod-only sneak");

            // 8. Rebound keyboard attack (shouldRestore=true) vs keyboard use (shouldRestore=false).
            KeyMapping.resetToggleKeys();
            keyAttack.setKey(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_R));
            keyUse.setKey(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_F));
            keyAttack.setDown(true);
            keyUse.setDown(true);
            ad.applyModHoldMask(opts, (1 << 7) | (1 << 8), 0);
            KeyMapping.releaseAll();
            ad.releaseModHolds(opts, 0);
            KeyMapping.restoreToggleStatesOnScreenClosed();
            check(keyAttack.isDown(), "i1269: keyboard-bound attack toggle restored");
            check(!keyUse.isDown(), "i1269: keyboard-bound use toggle respects shouldRestore=false");

            // 9. Hold mode (toggleSprint=false) and plain KeyMapping restore physical rawMask.
            KeyMapping.resetToggleKeys();
            setField(toggleSprint, "value", Boolean.FALSE);
            check(!Mc264Adapter.isActionToggleMode(opts, 6, keySprint), "i1269: sprint hold mode -> false");
            keySprint.setDown(true);
            ad.applyModHoldMask(opts, (1 << 0) | (1 << 6), 0);
            check(getIntField(ad, "modToggleWasOnMask") == 0, "i1269: hold mode does not set modToggleWasOnMask");
            ad.applyModHoldMask(opts, 0, 1 << 0);
            check(keyUp.isDown() && !keySprint.isDown(), "i1269: hold mode restores physical rawMask");
            keyUp.setDown(false);
            ad.applyModHoldMask(opts, 1 << 6, 0);
            ad.applyModHoldMask(opts, 0, 1 << 6);
            check(keySprint.isDown(), "i1269: hold mode keeps physically held sprint");
            keySprint.setDown(false);

            // 10. Switching Toggle -> Hold while held falls back to physical rawMask on release.
            setField(toggleSprint, "value", Boolean.TRUE);
            keySprint.setDown(true);
            ad.applyModHoldMask(opts, 1 << 6, 0);
            check(getIntField(ad, "modToggleWasOnMask") == (1 << 6), "i1269: recorded before mode flip");
            setField(toggleSprint, "value", Boolean.FALSE);
            ad.applyModHoldMask(opts, 0, 0);
            check(!keySprint.isDown() && getIntField(ad, "modToggleWasOnMask") == 0,
                "i1269: Toggle->Hold release follows physical rawMask=0");

            // 11. Null-options release (disconnect/close without client) clears masks cleanly.
            setField(toggleSprint, "value", Boolean.TRUE);
            keySprint.setDown(true);
            ad.applyModHoldMask(opts, 1 << 6, 0);
            ad.releaseModHolds(null, 0);
            check(getIntField(ad, "modToggleWasOnMask") == 0 && getIntField(ad, "appliedModHoldMask") == 0,
                "i1269: releaseModHolds(null, 0) clears masks");
        } finally {
            KeyMapping.resetToggleKeys();
            keyShift.shouldRestoreStateOnScreenClosed();
            keySprint.shouldRestoreStateOnScreenClosed();
            keyAttack.shouldRestoreStateOnScreenClosed();
            keyUse.shouldRestoreStateOnScreenClosed();
            keyUp.setDown(false);
        }
    }

    private static void testIssue1269ToggleKeyPreservation() throws Exception {
        ClassLoader cl = Mc264PillarKFcTest.class.getClassLoader();
        try (InputStream in = cl.getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
            check(in != null, "i1269: Mc264Adapter.class readable");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean hasField = cm.fields().stream()
                .anyMatch(fm -> "modToggleWasOnMask".equals(fm.fieldName().stringValue()));
            check(hasField, "i1269: Mc264Adapter declares modToggleWasOnMask");

            Set<String> toggleCalls = new TreeSet<>();
            boolean toggleModeReflect = false;
            boolean releaseHoldCallsRestoreClear = false;
            boolean releaseHoldReflect = false;
            boolean releaseHoldsClearsMask = false;
            boolean applyInputCallsMask = false;
            boolean applyInputCallsRelease = false;
            boolean uninstallReleases = false;
            boolean disconnectReleases = false;
            boolean closeReleases = false;
            boolean levelChangedReleases = false;

            for (MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String n = inv.name().stringValue();
                        boolean isReflect = owner.startsWith("java/lang/reflect/")
                            || owner.startsWith("java/lang/invoke/MethodHandle");
                        if ("isActionToggleMode".equals(mn)) {
                            if ("net/minecraft/client/Options".equals(owner)) toggleCalls.add(n);
                            if (isReflect) toggleModeReflect = true;
                        } else if ("releaseModHold".equals(mn)) {
                            if ("net/minecraft/client/ToggleKeyMapping".equals(owner)
                                && "shouldRestoreStateOnScreenClosed".equals(n)) {
                                releaseHoldCallsRestoreClear = true;
                            }
                            if (isReflect) releaseHoldReflect = true;
                        } else if ("applyModInput".equals(mn)) {
                            if ("applyModHoldMask".equals(n)) applyInputCallsMask = true;
                            if ("releaseModHolds".equals(n)) applyInputCallsRelease = true;
                        } else if ("uninstall".equals(mn) && "releaseModHolds".equals(n)) {
                            uninstallReleases = true;
                        } else if ("onClientDisconnect".equals(mn) && "releaseModHolds".equals(n)) {
                            disconnectReleases = true;
                        } else if ("onClientClose".equals(mn) && "releaseModHolds".equals(n)) {
                            closeReleases = true;
                        } else if ("onClientLevelChanged".equals(mn) && "releaseModHolds".equals(n)) {
                            levelChangedReleases = true;
                        }
                    } else if (el instanceof FieldInstruction fi
                        && "releaseModHolds".equals(mn)
                        && "(Lnet/minecraft/client/Options;I)V".equals(desc)
                        && fi.opcode() == Opcode.PUTFIELD
                        && "modToggleWasOnMask".equals(fi.name().stringValue())) {
                        releaseHoldsClearsMask = true;
                    }
                }
            }
            check(toggleCalls.equals(Set.of("toggleAttack", "toggleCrouch", "toggleSprint", "toggleUse")),
                "i1269: isActionToggleMode checks all 4 Options toggle getters, got " + toggleCalls);
            check(!toggleModeReflect && !releaseHoldReflect,
                "i1269: toggle-key helpers use zero reflection");
            check(releaseHoldCallsRestoreClear,
                "i1269: releaseModHold clears ToggleKeyMapping.releasedByScreenWhenDown via shouldRestoreStateOnScreenClosed");
            check(releaseHoldsClearsMask, "i1269: releaseModHolds clears modToggleWasOnMask");
            check(applyInputCallsMask && applyInputCallsRelease,
                "i1269: applyModInput delegates to applyModHoldMask and releaseModHolds");
            check(uninstallReleases && disconnectReleases && closeReleases && levelChangedReleases,
                "i1269: uninstall/disconnect/close/levelChanged all call releaseModHolds");
        }

        // Verify 26.4.1 Options.<init> has no untracked ToggleKeyMapping fields.
        try (InputStream in = cl.getResourceAsStream("net/minecraft/client/Options.class")) {
            check(in != null, "i1269: Options.class readable");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            Set<String> toggleFields = new TreeSet<>();
            for (MethodModel mm : cm.methods()) {
                if (!"<init>".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) continue;
                boolean justConstructed = false;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv
                        && "net/minecraft/client/ToggleKeyMapping".equals(inv.owner().asInternalName())
                        && "<init>".equals(inv.name().stringValue())) {
                        justConstructed = true;
                    } else if (justConstructed && el instanceof FieldInstruction fi
                        && fi.opcode() == Opcode.PUTFIELD
                        && "net/minecraft/client/Options".equals(fi.owner().asInternalName())) {
                        toggleFields.add(fi.name().stringValue());
                        justConstructed = false;
                    }
                }
            }
            check(toggleFields.equals(Set.of("keyAttack", "keyShift", "keySprint", "keyUse")),
                "i1269: Options.<init> ToggleKeyMapping fields match expected 4, got " + toggleFields);
        }

        boolean hasRuntimeDeps = cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null
            && cl.getResource("org/apache/logging/log4j/LogManager.class") != null
            && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && cl.getResource("com/mojang/authlib/GameProfile.class") != null
            && cl.getResource("io/netty/handler/codec/DecoderException.class") != null;
        if (hasRuntimeDeps) {
            testIssue1269LiveToggleKeys();
        } else {
            System.out.println("[Mc264PillarKFcTest] SKIP i1269 live ToggleKeyMapping checks (compile-only CP)");
        }
    }

    public static void main(String[] args) throws Exception {
        testCodecs();
        testControllerStateAndReset();
        testIssue981WindowFocusResolution();
        testIssue1040RawInputActionMask();
        testIssue1037CameraRoll();
        testIssue1269ToggleKeyPreservation();
        testIssue1270MovementSetHeld();
        System.out.println("[Mc264PillarKFcTest] PASS (" + checks + " checks)");
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} skips {@code Input}/{@code Screen} runtime clinits. */
    private static final class LiveMovementHeldChecks {
        static void run() throws Exception {
            // 1. mergeMovementInput ORs all 7 bits and returns the same instance when already set.
            net.minecraft.world.entity.player.Input empty = net.minecraft.world.entity.player.Input.EMPTY;
            check(Mc264ClientVoices.mergeMovementInput(empty, 0) == empty, "i1270: mask 0 returns same Input");
            net.minecraft.world.entity.player.Input all =
                Mc264ClientVoices.mergeMovementInput(empty, ClientMediaCodec.MOVE_HELD_MASK);
            check(all.forward() && all.backward() && all.left() && all.right()
                && all.jump() && all.shift() && all.sprint(), "i1270: all 7 bits merged");
            check(Mc264ClientVoices.mergeMovementInput(all, ClientMediaCodec.MOVE_HELD_FORWARD) == all,
                "i1270: already-set bit returns same Input (zero alloc)");
            net.minecraft.world.entity.player.Input fwdOnly =
                new net.minecraft.world.entity.player.Input(true, false, false, false, false, false, false);
            net.minecraft.world.entity.player.Input fwdSprint =
                Mc264ClientVoices.mergeMovementInput(fwdOnly, ClientMediaCodec.MOVE_HELD_SPRINT);
            check(fwdSprint.forward() && fwdSprint.sprint() && !fwdSprint.backward()
                && !fwdSprint.left() && !fwdSprint.right() && !fwdSprint.jump() && !fwdSprint.shift(),
                "i1270: preserves player forward and adds sprint");

            // 2. computeMoveVector matches 26.4.1 KeyboardInput.tick() (including cancellation & normalization).
            net.minecraft.world.phys.Vec2 z = Mc264ClientVoices.computeMoveVector(empty);
            check(z == net.minecraft.world.phys.Vec2.ZERO, "i1270: empty -> Vec2.ZERO");
            net.minecraft.world.phys.Vec2 vf = Mc264ClientVoices.computeMoveVector(fwdOnly);
            checkNear(vf.x, 0.0f, 1e-6f, "i1270: forward x");
            checkNear(vf.y, 1.0f, 1e-6f, "i1270: forward y");
            net.minecraft.world.phys.Vec2 vb = Mc264ClientVoices.computeMoveVector(
                Mc264ClientVoices.mergeMovementInput(empty, ClientMediaCodec.MOVE_HELD_BACK));
            checkNear(vb.x, 0.0f, 1e-6f, "i1270: back x");
            checkNear(vb.y, -1.0f, 1e-6f, "i1270: back y");
            net.minecraft.world.phys.Vec2 vl = Mc264ClientVoices.computeMoveVector(
                Mc264ClientVoices.mergeMovementInput(empty, ClientMediaCodec.MOVE_HELD_LEFT));
            checkNear(vl.x, 1.0f, 1e-6f, "i1270: left x");
            checkNear(vl.y, 0.0f, 1e-6f, "i1270: left y");
            net.minecraft.world.phys.Vec2 vr = Mc264ClientVoices.computeMoveVector(
                Mc264ClientVoices.mergeMovementInput(empty, ClientMediaCodec.MOVE_HELD_RIGHT));
            checkNear(vr.x, -1.0f, 1e-6f, "i1270: right x");
            checkNear(vr.y, 0.0f, 1e-6f, "i1270: right y");
            // Opposite directions cancel to 0.
            net.minecraft.world.phys.Vec2 vfb = Mc264ClientVoices.computeMoveVector(
                Mc264ClientVoices.mergeMovementInput(fwdOnly, ClientMediaCodec.MOVE_HELD_BACK));
            check(vfb == net.minecraft.world.phys.Vec2.ZERO, "i1270: forward + back cancels to ZERO");
            net.minecraft.world.phys.Vec2 vlr = Mc264ClientVoices.computeMoveVector(
                Mc264ClientVoices.mergeMovementInput(empty,
                    ClientMediaCodec.MOVE_HELD_LEFT | ClientMediaCodec.MOVE_HELD_RIGHT));
            check(vlr == net.minecraft.world.phys.Vec2.ZERO, "i1270: left + right cancels to ZERO");
            net.minecraft.world.phys.Vec2 vAll = Mc264ClientVoices.computeMoveVector(all);
            check(vAll == net.minecraft.world.phys.Vec2.ZERO, "i1270: all 4 dirs cancel to ZERO");
            // Diagonal matches new Vec2(left, fwd).normalized() bit-for-bit.
            net.minecraft.world.phys.Vec2 vDiag = Mc264ClientVoices.computeMoveVector(
                Mc264ClientVoices.mergeMovementInput(empty,
                    ClientMediaCodec.MOVE_HELD_FORWARD | ClientMediaCodec.MOVE_HELD_RIGHT));
            net.minecraft.world.phys.Vec2 wantDiag = new net.minecraft.world.phys.Vec2(-1.0f, 1.0f).normalized();
            check(vDiag.x == wantDiag.x && vDiag.y == wantDiag.y,
                "i1270: forward+right matches Vec2(-1, 1).normalized()");
            // forward + back + left -> pure left (1, 0).
            net.minecraft.world.phys.Vec2 vFbl = Mc264ClientVoices.computeMoveVector(
                Mc264ClientVoices.mergeMovementInput(empty,
                    ClientMediaCodec.MOVE_HELD_FORWARD | ClientMediaCodec.MOVE_HELD_BACK | ClientMediaCodec.MOVE_HELD_LEFT));
            checkNear(vFbl.x, 1.0f, 1e-6f, "i1270: fwd+back+left x");
            checkNear(vFbl.y, 0.0f, 1e-6f, "i1270: fwd+back+left y");

            // 3. canApplyMovementHeld allows gameplay/inventory/chat/container/mod MarrowScreen
            //    and suppresses paused, missing level/player, dead, removed, mismatched input,
            //    built-in MarrowScreen, and protected/consent/non-hideable screens.
            check(Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true, null, false),
                "i1270: allowed with no screen");
            check(Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true,
                net.minecraft.client.gui.screens.inventory.InventoryScreen.class, false),
                "i1270: allowed with InventoryScreen");
            check(Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true,
                net.minecraft.client.gui.screens.ChatScreen.class, false),
                "i1270: allowed with ChatScreen");
            check(Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true,
                net.minecraft.client.gui.screens.inventory.ContainerScreen.class, false),
                "i1270: allowed with ContainerScreen");
            check(Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true,
                MarrowScreen.class, false),
                "i1270: allowed with mod-owned MarrowScreen");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true,
                MarrowScreen.class, true),
                "i1270: suppressed with built-in MarrowScreen");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true,
                MarrowPackConsentScreen.class, false),
                "i1270: suppressed with MarrowPackConsentScreen");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true,
                net.minecraft.client.gui.screens.ConfirmScreen.class, false),
                "i1270: suppressed with ConfirmScreen");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true,
                net.minecraft.client.gui.screens.ConfirmLinkScreen.class, false),
                "i1270: suppressed with ConfirmLinkScreen");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, true,
                net.minecraft.client.gui.screens.DisconnectedScreen.class, false),
                "i1270: suppressed with DisconnectedScreen");
            check(!Mc264ClientVoices.canApplyMovementHeld(true, true, true, false, false, true, null, false),
                "i1270: suppressed when paused");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, false, true, false, false, true, null, false),
                "i1270: suppressed without level");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, true, false, false, false, true, null, false),
                "i1270: suppressed without player");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, true, true, true, false, true, null, false),
                "i1270: suppressed when dead or dying");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, true, true, null, false),
                "i1270: suppressed when removed");
            check(!Mc264ClientVoices.canApplyMovementHeld(false, true, true, false, false, false, null, false),
                "i1270: suppressed when input != player.input");

            // 4. Fast path when mask == 0 or no active adapter returns null without touching keyPresses.
            Mc264ClientVoices.resetMovementHeld();
            check(Mc264ClientVoices.onKeyboardInputTick(null) == null, "i1270: null input -> null");
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field theUnsafe = unsafeCls.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            Object unsafe = theUnsafe.get(null);
            net.minecraft.client.player.KeyboardInput ki = (net.minecraft.client.player.KeyboardInput)
                unsafeCls.getMethod("allocateInstance", Class.class)
                    .invoke(unsafe, net.minecraft.client.player.KeyboardInput.class);
            ki.keyPresses = empty;
            check(Mc264ClientVoices.onKeyboardInputTick(ki) == null && ki.keyPresses == empty,
                "i1270: mask==0 fast path is a no-op");
            Mc264ClientVoices.setMovementSlot(0, ClientMediaCodec.MOVE_HELD_FORWARD);
            try {
                check(Mc264ClientVoices.onKeyboardInputTick(ki) == null && ki.keyPresses == empty,
                    "i1270: inactive adapter is a safe no-op");
            } finally {
                Mc264ClientVoices.resetMovementHeld();
            }
        }
    }

    private static void testIssue1270MovementSetHeld() throws Exception {
        // 1. Constants & per-slot OR-composition & sync handler validation (works on 18-JAR CP).
        check(ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_MOVEMENT_SET_HELD == 612, "i1270: sync op 612");
        check(ClientMediaCodec.MOVEMENT_SET_HELD_REQ_BYTES == 8, "i1270: req bytes 8");
        check(ClientMediaCodec.MOVE_HELD_MASK == 0x7F, "i1270: MOVE_HELD_MASK 0x7F");
        check((ClientMediaCodec.MOVE_HELD_FORWARD | ClientMediaCodec.MOVE_HELD_BACK
            | ClientMediaCodec.MOVE_HELD_LEFT | ClientMediaCodec.MOVE_HELD_RIGHT
            | ClientMediaCodec.MOVE_HELD_JUMP | ClientMediaCodec.MOVE_HELD_SNEAK
            | ClientMediaCodec.MOVE_HELD_SPRINT) == 0x7F, "i1270: 7 bits union to 0x7F");

        Mc264ClientVoices.resetMovementHeld();
        try {
            check(Mc264ClientVoices.activeMovementHeldMask() == 0, "i1270: starts 0");
            Mc264ClientVoices.setMovementSlot(1, ClientMediaCodec.MOVE_HELD_FORWARD | ClientMediaCodec.MOVE_HELD_SPRINT);
            Mc264ClientVoices.setMovementSlot(1023, ClientMediaCodec.MOVE_HELD_FORWARD | ClientMediaCodec.MOVE_HELD_JUMP);
            check(Mc264ClientVoices.activeMovementHeldMask()
                == (ClientMediaCodec.MOVE_HELD_FORWARD | ClientMediaCodec.MOVE_HELD_SPRINT | ClientMediaCodec.MOVE_HELD_JUMP),
                "i1270: OR across slots 1 and 1023");

            // SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT clears slot 1 while keeping slot 1023.
            byte[] clrReq = new byte[4];
            byte[] out = new byte[1];
            PlayerOpsCodec.putLe32(clrReq, 0, 1);
            check(Mc264ClientVoices.handleSyncCall(null, ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT,
                clrReq, 4, out, 1) == 1 && out[0] == 1, "i1270: CLEAR_SLOT succeeds");
            check(Mc264ClientVoices.activeMovementHeldMask()
                == (ClientMediaCodec.MOVE_HELD_FORWARD | ClientMediaCodec.MOVE_HELD_JUMP),
                "i1270: CLEAR_SLOT preserves other slot");

            // syncLocalPlayerMovementSetHeld rejects bad lengths, bad slots, and bits outside 0x7F.
            byte[] req = new byte[8];
            check(Mc264ClientVoices.syncLocalPlayerMovementSetHeld(null, null, 8, out, 1) == -1, "i1270: null in");
            check(Mc264ClientVoices.syncLocalPlayerMovementSetHeld(null, req, 4, out, 1) == -1, "i1270: short in");
            check(Mc264ClientVoices.syncLocalPlayerMovementSetHeld(null, req, 8, out, 0) == -1, "i1270: short out");
            PlayerOpsCodec.putLe32(req, 0, -1);
            PlayerOpsCodec.putLe32(req, 4, 0);
            check(Mc264ClientVoices.syncLocalPlayerMovementSetHeld(null, req, 8, out, 1) == -1, "i1270: slot -1");
            PlayerOpsCodec.putLe32(req, 0, ClientMediaCodec.MAX_MOD_SLOTS);
            check(Mc264ClientVoices.syncLocalPlayerMovementSetHeld(null, req, 8, out, 1) == -1, "i1270: slot 1024");
            PlayerOpsCodec.putLe32(req, 0, 0);
            PlayerOpsCodec.putLe32(req, 4, 0x80);
            check(Mc264ClientVoices.syncLocalPlayerMovementSetHeld(null, req, 8, out, 1) == -1, "i1270: bit 0x80 rejected");

            // Non-zero mask with null Minecraft returns false without mutating; mask==0 always clears.
            PlayerOpsCodec.putLe32(req, 0, 2);
            PlayerOpsCodec.putLe32(req, 4, ClientMediaCodec.MOVE_HELD_SNEAK);
            check(Mc264ClientVoices.syncLocalPlayerMovementSetHeld(null, req, 8, out, 1) == 1 && out[0] == 0,
                "i1270: non-zero mask without mc returns false");
            check((Mc264ClientVoices.activeMovementHeldMask() & ClientMediaCodec.MOVE_HELD_SNEAK) == 0,
                "i1270: rejected call leaves mask unchanged");
            PlayerOpsCodec.putLe32(req, 0, 1023);
            PlayerOpsCodec.putLe32(req, 4, 0);
            check(Mc264ClientVoices.syncLocalPlayerMovementSetHeld(null, req, 8, out, 1) == 1 && out[0] == 1,
                "i1270: mask==0 clears even without mc");
            check(Mc264ClientVoices.activeMovementHeldMask() == 0, "i1270: mask cleared to 0");

            // reset() clears all slots globally.
            Mc264ClientVoices.setMovementSlot(7, ClientMediaCodec.MOVE_HELD_MASK);
            Mc264ClientVoices.reset();
            check(Mc264ClientVoices.activeMovementHeldMask() == 0, "i1270: reset() clears all slots");
        } finally {
            Mc264ClientVoices.resetMovementHeld();
        }

        // 2. Bytecode contract: zero reflection, zero KeyMapping references, and lifecycle reset wiring.
        ClassLoader cl = Mc264PillarKFcTest.class.getClassLoader();
        try (InputStream in = cl.getResourceAsStream("com/marrow/mc264/Mc264ClientVoices.class")) {
            check(in != null, "i1270: Mc264ClientVoices.class readable");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            check(cm.flags().has(java.lang.reflect.AccessFlag.PUBLIC), "i1270: Mc264ClientVoices is public for hook");
            boolean sawHook = false;
            boolean usesReflectOrKm = false;
            boolean callsCanSuppress = false;
            for (MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                if (!("onKeyboardInputTick".equals(mn) || "mergeMovementInput".equals(mn)
                    || "computeMoveVector".equals(mn) || "canApplyMovementHeld".equals(mn)
                    || "syncLocalPlayerMovementSetHeld".equals(mn))) {
                    continue;
                }
                if ("onKeyboardInputTick".equals(mn)) sawHook = true;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        if (owner.startsWith("java/lang/reflect/")
                            || owner.startsWith("java/lang/invoke/MethodHandle")
                            || owner.contains("KeyMapping")) {
                            usesReflectOrKm = true;
                        }
                        if ("com/marrow/mc264/Mc264HudPhases".equals(owner)
                            && "canSuppressOverlay".equals(inv.name().stringValue())) {
                            callsCanSuppress = true;
                        }
                    }
                }
            }
            check(sawHook && !usesReflectOrKm && callsCanSuppress,
                "i1270: onKeyboardInputTick uses canSuppressOverlay with zero reflection and zero KeyMapping");
        }
        try (InputStream in = cl.getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
            check(in != null, "i1270: Mc264Adapter.class readable");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            Set<String> resetCallers = new TreeSet<>();
            for (MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv
                        && "com/marrow/mc264/Mc264ClientVoices".equals(inv.owner().asInternalName())
                        && "reset".equals(inv.name().stringValue())) {
                        resetCallers.add(mn);
                    }
                }
            }
            check(resetCallers.containsAll(Set.of("uninstall", "onClientDisconnect", "onClientClose", "onClientLevelChanged")),
                "i1270: Mc264Adapter resets Mc264ClientVoices on all 4 lifecycle paths, got " + resetCallers);
        }

        // 3. Live Input/Vec2/Screen checks on full-runtime CP.
        boolean hasRuntimeDeps = cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null
            && cl.getResource("org/apache/logging/log4j/LogManager.class") != null
            && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && cl.getResource("com/mojang/authlib/GameProfile.class") != null
            && cl.getResource("io/netty/handler/codec/DecoderException.class") != null;
        if (hasRuntimeDeps) {
            LiveMovementHeldChecks.run();
        } else {
            System.out.println("[Mc264PillarKFcTest] SKIP i1270 live Input/Vec2/Screen checks (compile-only CP)");
        }
    }
}