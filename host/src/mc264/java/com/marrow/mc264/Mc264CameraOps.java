package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraCtrlSpec;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.RenderFrameSync;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Client-only controller for {@code Gpu.set_fov}, {@code Gpu.camera_state},
 * {@code Gpu.set_smooth_camera_override}, {@code Gpu.set_hand_hidden}, and
 * {@code Gpu.set_block_outline_hidden} on Minecraft {@code 26.4.1}.
 *
 * <p>Receives composed per-slot overrides from Blood via {@code CMD_MRHI_RESOURCE} sub-op
 * {@link LodBridgeCodec#MRHI_RES_CAMERA_CTRL} ({@code 25}) and {@code HF_OUT_FOV_SCALE},
 * and publishes deduplicated {@link LodBridgeCodec#MGM1_OP_CAMERA_STATE} ({@code 24} B)
 * snapshots onto {@code marrow.gpu_meta_ring}.
 */
public final class Mc264CameraOps {
    private volatile int smoothMode = LodBridgeCodec.SMOOTH_CAMERA_INHERIT;
    private volatile boolean handHidden;
    private volatile boolean blockOutlineHidden;
    private volatile float lastProjScale = 1.0f;
    private volatile float lastHudFovDeg = 70.0f;

    // Render-thread save/restore state for Options.smoothCamera.
    private boolean smoothCameraOwned;
    private boolean savedSmoothCamera;

    // Deduplicated MGM1_OP_CAMERA_STATE publish buffer (render thread only).
    private final byte[] stateBuf = new byte[LodBridgeCodec.MGM1_CAMERA_STATE_BYTES];
    private final byte[] lastPublishedState = new byte[LodBridgeCodec.MGM1_CAMERA_STATE_BYTES];
    private final byte[] pktScratch = new byte[LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES];
    private boolean hasPublishedState;
    private volatile int respawnSeq;

    // Deduplicated MGM1_OP_CAMERA_MATRICES publish buffers (render thread only, zero-alloc).
    private final byte[] matBuf = new byte[LodBridgeCodec.MGM1_CAMERA_MATRICES_BYTES];
    private final byte[] lastPublishedMat = new byte[LodBridgeCodec.MGM1_CAMERA_MATRICES_BYTES];
    private final Matrix4f viewScratch = new Matrix4f();
    private final Matrix4f projScratch = new Matrix4f();
    private final float[] view16 = new float[16];
    private final float[] proj16 = new float[16];
    private static final float[] ZERO_16 = new float[16];
    private boolean hasPublishedMat;

    /** Returns {@code true} when first-person hands and held items should be suppressed. */
    public boolean isHandHidden() {
        return handHidden;
    }

    /** Returns {@code true} when the vanilla single-block target outline should be suppressed. */
    public boolean isBlockOutlineHidden() {
        return blockOutlineHidden;
    }

    /** Returns the active composed {@code SMOOTH_CAMERA_*} mode ({@code 0..2}). */
    public int smoothMode() {
        return smoothMode;
    }

    /** Returns {@code true} while Marrow owns a saved {@code Options.smoothCamera} value. */
    public boolean isSmoothCameraOwned() {
        return smoothCameraOwned;
    }

    /** Returns the user's saved {@code Options.smoothCamera} value while owned, else {@code current}. */
    public boolean userSmoothCamera(boolean current) {
        return smoothCameraOwned ? savedSmoothCamera : current;
    }

    /** Returns the XY projection-matrix scale factor applied during the current frame. */
    public float lastProjScale() {
        return lastProjScale;
    }

    /** Records {@code CameraRenderState.hudFov} during {@code Camera.extractRenderState}. */
    public void onCameraExtract(CameraRenderState state) {
        if (state != null && Float.isFinite(state.hudFov) && state.hudFov >= 0.0f) {
            this.lastHudFovDeg = state.hudFov;
        }
    }

    /**
     * Converts a linear-degree {@code fovScale} into the exact XY perspective-matrix multiplier
     * {@code tan(baseFov / 2) / tan(effFov / 2)} where {@code effFov = clamp(baseFov * fovScale, 1, 179)}.
     * Returns {@code 1.0f} when {@code fovScale == 1.0f} or either input is invalid.
     */
    public static float computeProjScale(float baseFovDeg, float fovScale) {
        if (!Float.isFinite(baseFovDeg) || baseFovDeg <= 0.0f
            || !Float.isFinite(fovScale) || fovScale <= 0.0f
            || Float.floatToIntBits(fovScale) == Float.floatToIntBits(1.0f)) {
            return 1.0f;
        }
        float safeBase = Math.max(RenderFrameSync.MIN_FOV_DEG, Math.min(RenderFrameSync.MAX_FOV_DEG, baseFovDeg));
        float eff = RenderFrameSync.computeEffectiveFovDeg(safeBase, fovScale);
        if (Float.floatToIntBits(eff) == Float.floatToIntBits(safeBase)) {
            return 1.0f;
        }
        double tanBase = Math.tan(Math.toRadians(safeBase * 0.5));
        double tanEff = Math.tan(Math.toRadians(eff * 0.5));
        if (!(tanEff > 1.0e-6) || !Double.isFinite(tanBase) || !Double.isFinite(tanEff)) {
            return 1.0f;
        }
        double ratio = tanBase / tanEff;
        if (!Double.isFinite(ratio) || ratio <= 0.0) {
            return 1.0f;
        }
        return (float) ratio;
    }

    /**
     * Widens {@code Camera.createCullFrustum}'s FOV when {@code fovScale > 1.0f} (zoom-out) so
     * edge chunks and entities are not over-culled. Leaves {@code Camera.getFov()} unscaled.
     */
    public static float computeCullFov(float camFovDeg, float optionFovDeg, float fovScale) {
        float vanilla = Math.max(camFovDeg, optionFovDeg);
        if (!Float.isFinite(fovScale) || fovScale <= 1.0f) {
            return vanilla;
        }
        float eff = RenderFrameSync.computeEffectiveFovDeg(camFovDeg, fovScale);
        return Math.max(vanilla, eff);
    }

    /**
     * Applies the active {@link RenderFrameSync} FOV scale to {@code proj} inside
     * {@code GameRenderer.renderLevel} with zero 1-frame lag and without touching {@code hudFov}.
     *
     * <p>Because {@code diag(s, s, 1, 1)} commutes with a centered perspective matrix {@code P},
     * {@code proj.scaleLocal(s, s, 1)} equals {@code (P * S) * B} after {@code bobHurt}/{@code bobView}.
     */
    public float applyProjectionScale(RenderFrameSync rfs, Matrix4f proj) {
        if (rfs == null || proj == null || Mc264DetachedCamera.isParallelProjection()) {
            this.lastProjScale = 1.0f;
            return 1.0f;
        }
        float ps = computeProjScale(rfs.getFovDeg(), rfs.getFovScale());
        this.lastProjScale = ps;
        if (Float.floatToIntBits(ps) != Float.floatToIntBits(1.0f)) {
            proj.scaleLocal(ps, ps, 1.0f);
        }
        return ps;
    }

    /**
     * Pure state transition for {@code Options.smoothCamera} save/restore (exposed for unit tests).
     * Returns the new value to assign to {@code Options.smoothCamera}.
     */
    public boolean stepSmoothCamera(boolean currentOption) {
        int mode = this.smoothMode;
        if (mode == LodBridgeCodec.SMOOTH_CAMERA_FORCE_ON || mode == LodBridgeCodec.SMOOTH_CAMERA_FORCE_OFF) {
            if (!this.smoothCameraOwned) {
                this.savedSmoothCamera = currentOption;
                this.smoothCameraOwned = true;
            }
            return mode == LodBridgeCodec.SMOOTH_CAMERA_FORCE_ON;
        }
        if (this.smoothCameraOwned) {
            boolean restored = this.savedSmoothCamera;
            this.smoothCameraOwned = false;
            this.savedSmoothCamera = false;
            return restored;
        }
        return currentOption;
    }

    /** Applies the current {@code smoothMode} to {@code mc.options.smoothCamera} on the render thread. */
    public void applySmoothCamera(Minecraft mc) {
        if (mc == null || mc.options == null) {
            return;
        }
        if (this.smoothMode == LodBridgeCodec.SMOOTH_CAMERA_INHERIT && !this.smoothCameraOwned) {
            return;
        }
        mc.options.smoothCamera = stepSmoothCamera(mc.options.smoothCamera);
    }

    /** Applies a decoded {@link LodBridgeCodec#MRHI_RES_CAMERA_CTRL} packet on the client/render thread. */
    public boolean applyResourcePacket(ByteBuffer bb, Minecraft mc, HostCoreRuntime runtime) {
        if (bb == null || bb.remaining() < 16 || bb.remaining() > pktScratch.length) {
            return false;
        }
        ByteBuffer dup = bb.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int len = dup.remaining();
        int sub = dup.getInt(dup.position());
        if (sub == LodBridgeCodec.MRHI_RES_DETACHED_CAMERA) {
            if (len != LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES
                && len != LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_V2_BYTES) {
                return false;
            }
            dup.get(pktScratch, 0, len);
            LodBridgeCodec.DetachedCameraSpec ds = LodBridgeCodec.decodeDetachedCamera(pktScratch, 0, len);
            if (ds == null) {
                return false;
            }
            Mc264DetachedCamera.applyDetachedSpec(ds, mc);
            return true;
        }
        if (sub == LodBridgeCodec.MRHI_RES_CAMERA_EXT) {
            if (len != LodBridgeCodec.MRHI_RES_CAMERA_EXT_BYTES) {
                return false;
            }
            dup.get(pktScratch, 0, len);
            LodBridgeCodec.CameraExtSpec es = LodBridgeCodec.decodeCameraExt(pktScratch, 0, len);
            if (es == null) {
                return false;
            }
            Mc264DetachedCamera.applyExtSpec(es, mc);
            return true;
        }
        if (len != LodBridgeCodec.MRHI_RES_CAMERA_CTRL_BYTES) {
            return false;
        }
        dup.get(pktScratch, 0, len);
        CameraCtrlSpec spec = LodBridgeCodec.decodeCameraCtrl(pktScratch, 0, len);
        if (spec == null) {
            return false;
        }
        this.smoothMode = spec.smoothMode();
        this.handHidden = spec.handHidden();
        this.blockOutlineHidden = spec.blockOutlineHidden();
        if (spec.applyFov() && runtime != null) {
            runtime.renderFrameSync().applyFovScale(spec.fovScale());
            OffHeapRegion frame = runtime.hostFrame();
            if (frame != null && frame.address() != 0L) {
                frame.putFloat(HostAbi.HF_OUT_FOV_SCALE, runtime.renderFrameSync().getFovScale());
            }
        }
        applySmoothCamera(mc);
        return true;
    }

    /** Publishes a deduplicated {@link LodBridgeCodec#MGM1_OP_CAMERA_STATE} record before frame hooks. */
    public void syncBeforeHooks(Minecraft mc, HostCoreRuntime runtime) {
        if (mc == null || runtime == null || runtime.isDedicatedServer() || !runtime.isInitialized()) {
            return;
        }
        Mc264DetachedCamera.flushCapturedLook(runtime);
        if (!runtime.isRenderCapActive() && !hasPublishedState) {
            return;
        }
        Camera cam = mc.gameRenderer != null ? mc.gameRenderer.mainCamera() : null;
        Options opts = mc.options;
        boolean init = cam != null && cam.isInitialized();
        float fovDeg = init ? cam.getFov() : 0.0f;
        float optFov = (opts != null && opts.fov() != null) ? opts.fov().get().floatValue() : 70.0f;
        float hudFov = init ? this.lastHudFovDeg : 0.0f;
        int camType = LodBridgeCodec.CAMERA_TYPE_FIRST_PERSON;
        if (opts != null) {
            CameraType ct = opts.getCameraType();
            if (ct == CameraType.THIRD_PERSON_BACK) {
                camType = LodBridgeCodec.CAMERA_TYPE_THIRD_PERSON_BACK;
            } else if (ct == CameraType.THIRD_PERSON_FRONT) {
                camType = LodBridgeCodec.CAMERA_TYPE_THIRD_PERSON_FRONT;
            }
        }
        boolean curSmooth = opts != null && opts.smoothCamera;
        boolean userSmooth = userSmoothCamera(curSmooth);
        int flags = 0;
        if (curSmooth) flags |= LodBridgeCodec.CAMERA_FLAG_SMOOTH;
        if (userSmooth) flags |= LodBridgeCodec.CAMERA_FLAG_USER_SMOOTH;
        if (init) flags |= LodBridgeCodec.CAMERA_FLAG_INITIALIZED;
        if (cam != null && cam.isPanoramicMode()) flags |= LodBridgeCodec.CAMERA_FLAG_PANORAMIC;
        if (cam != null && cam.isDetached()) flags |= LodBridgeCodec.CAMERA_FLAG_DETACHED;
        if (mc.level != null && mc.player != null) flags |= LodBridgeCodec.CAMERA_FLAG_IN_WORLD;
        if (mc.isPaused()) flags |= LodBridgeCodec.CAMERA_FLAG_PAUSED;

        int len = LodBridgeCodec.encodeCameraState(stateBuf, 0, fovDeg, optFov, hudFov, camType, flags, this.respawnSeq);
        if (len == LodBridgeCodec.MGM1_CAMERA_STATE_BYTES) {
            if (!hasPublishedState || !Arrays.equals(stateBuf, lastPublishedState)) {
                if (runtime.publishGpuMetaRecord(stateBuf, 0, len)) {
                    System.arraycopy(stateBuf, 0, lastPublishedState, 0, len);
                    hasPublishedState = true;
                }
            }
        }
    }

    /**
     * Publishes a deduplicated {@link LodBridgeCodec#MGM1_OP_CAMERA_MATRICES} snapshot (168 B)
     * including detached camera roll (from {@code Camera.extractRenderState}), {@code CameraOffset}
     * (already applied to {@code state} by {@code onCameraExtract}),
     * {@code bobHurt}, {@code bobView}, portal/nausea warp, and active {@code Gpu.set_fov} zoom.
     */
    public void syncMatrices(Minecraft mc, HostCoreRuntime runtime, CameraRenderState explicitState) {
        if (mc == null || runtime == null || runtime.isDedicatedServer() || !runtime.isInitialized()) {
            return;
        }
        if (!runtime.isRenderCapActive() && !hasPublishedMat) {
            return;
        }
        GameRenderState grs = mc.gameRenderer != null ? mc.gameRenderer.gameRenderState() : null;
        LevelRenderState lrs = grs != null ? grs.levelRenderState : null;
        OptionsRenderState opts = grs != null ? grs.optionsRenderState : null;
        CameraRenderState state = explicitState != null ? explicitState : (lrs != null ? lrs.cameraRenderState : null);
        if (mc.level == null || state == null || !state.initialized
            || state.pos == null || state.viewRotationMatrix == null || state.projectionMatrix == null) {
            if (hasPublishedMat) {
                publishClearedMatrices(runtime);
            }
            return;
        }
        viewScratch.set(state.viewRotationMatrix);
        projScratch.set(state.projectionMatrix);
        int flags = LodBridgeCodec.CAM_MAT_VALID;
        if (opts != null) {
            if (state.entityRenderState != null
                && RenderpearlTerrainAccel.applyEntityCameraEffects(projScratch, state.entityRenderState, opts)) {
                flags |= LodBridgeCodec.CAM_MAT_HAS_BOB;
            }
            if (lrs != null && lrs.playerRenderState != null
                && RenderpearlTerrainAccel.applyPortalWarp(projScratch, lrs.playerRenderState, opts)) {
                flags |= LodBridgeCodec.CAM_MAT_HAS_WARP;
            }
        }
        RenderFrameSync rfs = runtime.renderFrameSync();
        Camera cam = mc.gameRenderer != null ? mc.gameRenderer.mainCamera() : null;
        float baseFov = (cam != null && cam.isInitialized()) ? cam.getFov() : rfs.getFovDeg();
        if (!Mc264DetachedCamera.isParallelProjection()) {
            float fovPs = computeProjScale(baseFov, rfs.getFovScale());
            if (Float.floatToIntBits(fovPs) != Float.floatToIntBits(1.0f)) {
                projScratch.scaleLocal(fovPs, fovPs, 1.0f);
            }
        }
        viewScratch.get(view16);
        projScratch.get(proj16);
        Vec3 pos = state.pos;
        float pt = Float.isFinite(state.cameraEntityPartialTicks)
            ? state.cameraEntityPartialTicks
            : (mc.getDeltaTracker() != null ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false) : 0.0f);
        int len = LodBridgeCodec.encodeCameraMatrices(
            matBuf, 0, pos.x, pos.y, pos.z, view16, proj16, pt, flags);
        if (len == LodBridgeCodec.MGM1_CAMERA_MATRICES_BYTES) {
            if (!hasPublishedMat || !Arrays.equals(matBuf, lastPublishedMat)) {
                if (runtime.publishGpuMetaRecord(matBuf, 0, len)) {
                    System.arraycopy(matBuf, 0, lastPublishedMat, 0, len);
                    hasPublishedMat = true;
                }
            }
        }
    }

    private void publishClearedMatrices(HostCoreRuntime runtime) {
        int len = LodBridgeCodec.encodeCameraMatrices(matBuf, 0, 0.0, 0.0, 0.0, ZERO_16, ZERO_16, 0.0f, 0);
        if (len == LodBridgeCodec.MGM1_CAMERA_MATRICES_BYTES && runtime.publishGpuMetaRecord(matBuf, 0, len)) {
            System.arraycopy(matBuf, 0, lastPublishedMat, 0, len);
        }
        hasPublishedMat = false;
    }

    /** Increments the wrapping {@code u16} client respawn counter (including same-dimension respawns). */
    public void onClientRespawn() {
        this.respawnSeq = (this.respawnSeq + 1) & 0xFFFF;
    }

    /** Resets all active camera, detached-camera, lightmap, and input-capture overrides. */
    public void reset(Minecraft mc, HostCoreRuntime runtime) {
        Mc264DetachedCamera.reset(mc);
        resetHurtTilt();
        resetFireOverlay();
        resetViewBobbing();
        this.smoothMode = LodBridgeCodec.SMOOTH_CAMERA_INHERIT;
        this.handHidden = false;
        this.blockOutlineHidden = false;
        this.lastProjScale = 1.0f;
        this.lastHudFovDeg = 70.0f;
        this.hasPublishedState = false;
        if (this.hasPublishedMat && runtime != null && !runtime.isDedicatedServer() && runtime.isInitialized()) {
            publishClearedMatrices(runtime);
        } else {
            this.hasPublishedMat = false;
        }
        if (this.smoothCameraOwned) {
            if (mc != null && mc.options != null) {
                mc.options.smoothCamera = this.savedSmoothCamera;
            }
            this.smoothCameraOwned = false;
            this.savedSmoothCamera = false;
        }
        if (runtime != null) {
            runtime.renderFrameSync().applyFovScale(1.0f);
            OffHeapRegion frame = runtime.hostFrame();
            if (frame != null && frame.address() != 0L) {
                frame.putFloat(HostAbi.HF_OUT_FOV_SCALE, 1.0f);
            }
        }
    }

    // ---- Per-mod-slot hurt-camera tilt override (Gpu.set_hurt_tilt, SYNC_OP_SET_HURT_TILT = 430) ----

    private record HurtTiltEntry(float scale, boolean directional) {}

    private static final Object HURT_TILT_LOCK = new Object();
    private static final java.util.LinkedHashMap<Integer, HurtTiltEntry> HURT_TILT_BY_SLOT =
        new java.util.LinkedHashMap<>();
    private static volatile float hurtTiltScale = com.marrow.hostcore.ClientVfxCodec.HURT_TILT_DEFAULT_SCALE;
    private static volatile boolean hurtTiltDirectional = true;
    private static volatile boolean hurtTiltActive;

    /** Returns {@code true} when at least one mod slot holds an active hurt-tilt override. */
    static boolean isHurtTiltActive() {
        return hurtTiltActive;
    }

    /** Returns the active hurt-tilt roll multiplier ({@code 1.0f} when inactive). */
    static float activeHurtTiltScale() {
        return hurtTiltActive ? hurtTiltScale : 1.0f;
    }

    /** Returns {@code true} when vanilla directional {@code hurtDir} is active. */
    static boolean activeHurtTiltDirectional() {
        return !hurtTiltActive || hurtTiltDirectional;
    }

    /** Scales a {@code bobHurt} {@code Axis.ZP} roll angle (in degrees) when an override is active. */
    static float scaleHurtTiltRoll(float degrees) {
        if (!bobHurtOverrideActive) {
            return degrees;
        }
        float out = hurtTiltActive ? degrees * hurtTiltScale : degrees;
        return viewBobbingActive ? out * viewBobHurtScale : out;
    }

    /** Returns {@code 0.0f} when an active override sets {@code directional = false}, else {@code hurtDir}. */
    static float filterHurtTiltDir(float hurtDir) {
        return (hurtTiltActive && !hurtTiltDirectional) ? 0.0f : hurtDir;
    }

    /**
     * Redirects every {@code PoseStack.rotateDegrees(Axis, float)} call inside
     * {@code GameRenderer.bobHurt} (single {@code volatile boolean} fast path when idle).
     * Multiplies {@code Axis.ZP} roll (hurt roll on top of {@code damageTiltStrength}, plus death
     * tilt) by the active scale and zeroes {@code Axis.YP} yaw when {@code directional == false}.
     */
    public static void rotateBobHurt(
        com.mojang.blaze3d.vertex.PoseStack pose,
        com.mojang.math.Axis axis,
        float degrees
    ) {
        if (pose == null) {
            return;
        }
        if (bobHurtOverrideActive) {
            if (axis == com.mojang.math.Axis.ZP) {
                if (hurtTiltActive) {
                    degrees *= hurtTiltScale;
                }
                if (viewBobbingActive) {
                    degrees *= viewBobHurtScale;
                }
            } else if (axis == com.mojang.math.Axis.YP && hurtTiltActive && !hurtTiltDirectional) {
                degrees = 0.0f;
            }
        }
        pose.rotateDegrees(axis, degrees);
    }

    /** Handles {@link com.marrow.hostcore.ClientVfxCodec#SYNC_OP_SET_HURT_TILT} (12-byte LE request, 1-byte bool reply). */
    static int syncSetHurtTilt(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != com.marrow.hostcore.ClientVfxCodec.SET_HURT_TILT_SYNC_BYTES
            || out == null || outCap < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = com.marrow.hostcore.PlayerOpsCodec.le32(in, 0);
        float scale = Float.intBitsToFloat(com.marrow.hostcore.PlayerOpsCodec.le32(in, 4));
        int dirByte = in[8] & 0xFF;
        if (dirByte > 1 || in[9] != 0 || in[10] != 0 || in[11] != 0) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (setHurtTilt(slot, scale, dirByte == 1) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears one mod slot's hurt-tilt override (last writer wins). Passing
     * {@code (1.0f, true)} clears {@code slot}'s override and restores any prior active slot.
     */
    static boolean setHurtTilt(int slot, float scale, boolean directional) {
        if (slot < 0 || slot >= com.marrow.hostcore.ClientVfxCodec.HURT_TILT_MAX_MOD_SLOTS
            || !com.marrow.hostcore.ClientVfxCodec.isValidHurtTiltScale(scale)) {
            return false;
        }
        float norm = scale == 0.0f ? 0.0f : scale;
        Integer key = Integer.valueOf(slot);
        if (com.marrow.hostcore.ClientVfxCodec.isHurtTiltClear(norm, directional)) {
            if (!hurtTiltActive) {
                return true;
            }
            synchronized (HURT_TILT_LOCK) {
                if (HURT_TILT_BY_SLOT.remove(key) != null) {
                    recomputeHurtTiltLocked();
                }
            }
            return true;
        }
        synchronized (HURT_TILT_LOCK) {
            java.util.Map.Entry<Integer, HurtTiltEntry> last = HURT_TILT_BY_SLOT.lastEntry();
            if (last != null && last.getKey().intValue() == slot
                && Float.floatToRawIntBits(last.getValue().scale()) == Float.floatToRawIntBits(norm)
                && last.getValue().directional() == directional) {
                return true;
            }
            HURT_TILT_BY_SLOT.remove(key);
            HURT_TILT_BY_SLOT.put(key, new HurtTiltEntry(norm, directional));
            recomputeHurtTiltLocked();
        }
        return true;
    }

    /** Thread-safely clears one mod slot's hurt-tilt override. */
    static void clearHurtTiltSlot(int slot) {
        if (!hurtTiltActive) {
            return;
        }
        synchronized (HURT_TILT_LOCK) {
            if (HURT_TILT_BY_SLOT.remove(Integer.valueOf(slot)) != null) {
                recomputeHurtTiltLocked();
            }
        }
    }

    /** Clears all hurt-tilt overrides (disconnect, level change, pack swap, client close, uninstall). */
    static void resetHurtTilt() {
        if (!hurtTiltActive) {
            return;
        }
        synchronized (HURT_TILT_LOCK) {
            HURT_TILT_BY_SLOT.clear();
            hurtTiltScale = com.marrow.hostcore.ClientVfxCodec.HURT_TILT_DEFAULT_SCALE;
            hurtTiltDirectional = true;
            hurtTiltActive = false;
            bobHurtOverrideActive = viewBobbingActive && viewBobHurtScale != 1.0f;
        }
    }

    private static void recomputeHurtTiltLocked() {
        java.util.Map.Entry<Integer, HurtTiltEntry> last = HURT_TILT_BY_SLOT.lastEntry();
        if (last == null) {
            hurtTiltScale = com.marrow.hostcore.ClientVfxCodec.HURT_TILT_DEFAULT_SCALE;
            hurtTiltDirectional = true;
            hurtTiltActive = false;
        } else {
            hurtTiltScale = last.getValue().scale();
            hurtTiltDirectional = last.getValue().directional();
            hurtTiltActive = true;
        }
        bobHurtOverrideActive = hurtTiltActive || (viewBobbingActive && viewBobHurtScale != 1.0f);
    }

    // ---- Per-mod-slot first-person fire overlay (Gpu.set_fire_overlay, SYNC_OP_SET_FIRE_OVERLAY = 446) ----

    /** Vanilla {@code ScreenEffectRenderer.buildFireQuad} base alpha byte ({@code 0xE5} from {@code 0xE5FFFFFF = -436207617}). */
    static final int VANILLA_FIRE_BASE_ALPHA = 0xE5;
    private static final float VANILLA_FIRE_X = 0.24f;
    private static final float VANILLA_FIRE_Y = -0.3f;
    private static final float VANILLA_FIRE_YAW_RAD = 0.17453292f;

    private record FireOverlayEntry(float offsetY, float alpha) {}

    private static final Object FIRE_OVERLAY_LOCK = new Object();
    private static final java.util.HashMap<Integer, FireOverlayEntry> FIRE_OVERLAY_BY_SLOT =
        new java.util.HashMap<>();
    private static volatile float fireOverlayOffsetY;
    private static volatile float fireOverlayAlpha = 1.0f;
    private static volatile boolean fireOverlayActive;

    /** Returns {@code true} when at least one mod slot holds an active fire-overlay override. */
    static boolean isFireOverlayActive() {
        return fireOverlayActive;
    }

    /** Returns the composed downward vertical offset ({@code 0.0f} when inactive). */
    static float activeFireOverlayOffsetY() {
        return fireOverlayActive ? fireOverlayOffsetY : 0.0f;
    }

    /** Returns the composed alpha multiplier ({@code 1.0f} when inactive). */
    static float activeFireOverlayAlpha() {
        return fireOverlayActive ? fireOverlayAlpha : 1.0f;
    }

    /** Computes the packed {@code 0xAARRGGBB} vertex color for {@code alpha} in {@code 0..=1} (1.0 -> {@code 0xE5FFFFFF}). */
    static int fireOverlayArgb(float alpha) {
        if (!(alpha > 0.0f)) {
            return 0;
        }
        int a = Math.clamp(Math.round(VANILLA_FIRE_BASE_ALPHA * alpha), 0, 255);
        return a == 0 ? 0 : (a << 24) | 0x00FF_FFFF;
    }

    /**
     * {@code HEAD_VETO} on {@code ScreenEffectRenderer.submitFire(PoseStack, SubmitNodeCollector, TextureAtlasSprite)}.
     * Single {@code volatile boolean} fast path when idle. When active, skips drawing if the
     * effective alpha rounds to {@code 0}; otherwise submits vanilla's two {@code fireScreenEffect}
     * quads with {@code y = -0.3f - offsetY} and scaled {@code 0xE5} alpha captured as immutable
     * primitives (safe for deferred {@code SubmitNodeCollector} flushing).
     */
    public static boolean onSubmitFire(
        com.mojang.blaze3d.vertex.PoseStack poseStack,
        net.minecraft.client.renderer.SubmitNodeCollector nodeCollector,
        net.minecraft.client.renderer.texture.TextureAtlasSprite sprite
    ) {
        if (!fireOverlayActive) {
            return false;
        }
        final float offsetY = fireOverlayOffsetY;
        final int argb = fireOverlayArgb(fireOverlayAlpha);
        if (argb == 0) {
            return true;
        }
        if (poseStack == null || nodeCollector == null || sprite == null) {
            return false;
        }
        final float u0 = sprite.getU0();
        final float v0 = sprite.getV0();
        final float u1 = sprite.getU1();
        final float v1 = sprite.getV1();
        nodeCollector.submitCustomGeometry(
            poseStack,
            net.minecraft.client.renderer.rendertype.RenderTypes.fireScreenEffect(sprite.atlasLocation()),
            (pose, vc) -> emitFireQuads(pose.pose(), vc, u0, v0, u1, v1, offsetY, argb)
        );
        return true;
    }

    /** Emits vanilla's two angled first-person fire quads shifted down by {@code offsetY} with {@code argb}. */
    static void emitFireQuads(
        org.joml.Matrix4fc basePose,
        com.mojang.blaze3d.vertex.VertexConsumer vc,
        float u0,
        float v0,
        float u1,
        float v1,
        float offsetY,
        int argb
    ) {
        org.joml.Matrix4f mat = new org.joml.Matrix4f();
        float y = VANILLA_FIRE_Y - offsetY;
        mat.set(basePose).translate(VANILLA_FIRE_X, y, 0.0f).rotateY(-VANILLA_FIRE_YAW_RAD);
        emitSingleFireQuad(mat, vc, u0, v0, u1, v1, argb);
        mat.set(basePose).translate(-VANILLA_FIRE_X, y, 0.0f).rotateY(VANILLA_FIRE_YAW_RAD);
        emitSingleFireQuad(mat, vc, u0, v0, u1, v1, argb);
    }

    private static void emitSingleFireQuad(
        org.joml.Matrix4f mat,
        com.mojang.blaze3d.vertex.VertexConsumer vc,
        float u0,
        float v0,
        float u1,
        float v1,
        int argb
    ) {
        vc.addVertex(mat, -0.5f, -0.5f, -0.5f).setUv(u1, v1).setColor(argb);
        vc.addVertex(mat, 0.5f, -0.5f, -0.5f).setUv(u0, v1).setColor(argb);
        vc.addVertex(mat, 0.5f, 0.5f, -0.5f).setUv(u0, v0).setColor(argb);
        vc.addVertex(mat, -0.5f, 0.5f, -0.5f).setUv(u1, v0).setColor(argb);
    }

    /** Handles {@link com.marrow.hostcore.ClientVfxCodec#SYNC_OP_SET_FIRE_OVERLAY} (12-byte LE request, 1-byte bool reply). */
    static int syncSetFireOverlay(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != com.marrow.hostcore.ClientVfxCodec.SET_FIRE_OVERLAY_SYNC_BYTES
            || in.length < com.marrow.hostcore.ClientVfxCodec.SET_FIRE_OVERLAY_SYNC_BYTES
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = com.marrow.hostcore.PlayerOpsCodec.le32(in, 0);
        float offsetY = Float.intBitsToFloat(com.marrow.hostcore.PlayerOpsCodec.le32(in, 4));
        float alpha = Float.intBitsToFloat(com.marrow.hostcore.PlayerOpsCodec.le32(in, 8));
        out[0] = (byte) (setFireOverlay(slot, offsetY, alpha) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears one mod slot's fire-overlay override. {@code (0.0f, 1.0f)} clears {@code slot}.
     * Across active slots, the largest {@code offsetY} (lowest flames) and smallest {@code alpha}
     * (most faded) win.
     */
    static boolean setFireOverlay(int slot, float offsetY, float alpha) {
        if (slot < 0 || slot >= com.marrow.hostcore.ClientVfxCodec.HURT_TILT_MAX_MOD_SLOTS
            || !com.marrow.hostcore.ClientVfxCodec.isValidFireOverlay(offsetY, alpha)) {
            return false;
        }
        float oy = offsetY == 0.0f ? 0.0f : offsetY;
        float al = alpha == 0.0f ? 0.0f : alpha;
        Integer key = Integer.valueOf(slot);
        synchronized (FIRE_OVERLAY_LOCK) {
            if (oy == 0.0f && al == 1.0f) {
                if (FIRE_OVERLAY_BY_SLOT.remove(key) != null) {
                    recomputeFireOverlayLocked();
                }
            } else {
                FIRE_OVERLAY_BY_SLOT.put(key, new FireOverlayEntry(oy, al));
                recomputeFireOverlayLocked();
            }
        }
        return true;
    }

    static void clearFireOverlaySlot(int slot) {
        if (!fireOverlayActive || slot < 0
            || slot >= com.marrow.hostcore.ClientVfxCodec.HURT_TILT_MAX_MOD_SLOTS) {
            return;
        }
        synchronized (FIRE_OVERLAY_LOCK) {
            if (FIRE_OVERLAY_BY_SLOT.remove(Integer.valueOf(slot)) != null) {
                recomputeFireOverlayLocked();
            }
        }
    }

    static void resetFireOverlay() {
        if (!fireOverlayActive) {
            return;
        }
        synchronized (FIRE_OVERLAY_LOCK) {
            FIRE_OVERLAY_BY_SLOT.clear();
            fireOverlayOffsetY = 0.0f;
            fireOverlayAlpha = 1.0f;
            fireOverlayActive = false;
        }
    }

    private static void recomputeFireOverlayLocked() {
        if (FIRE_OVERLAY_BY_SLOT.isEmpty()) {
            fireOverlayOffsetY = 0.0f;
            fireOverlayAlpha = 1.0f;
            fireOverlayActive = false;
            return;
        }
        float bestOy = Float.NEGATIVE_INFINITY;
        float bestAl = Float.POSITIVE_INFINITY;
        for (FireOverlayEntry e : FIRE_OVERLAY_BY_SLOT.values()) {
            if (e.offsetY() > bestOy) bestOy = e.offsetY();
            if (e.alpha() < bestAl) bestAl = e.alpha();
        }
        fireOverlayOffsetY = bestOy;
        fireOverlayAlpha = bestAl;
        fireOverlayActive = true;
    }

    // ---- Per-mod-slot view/hand/hurt bobbing (Gpu.set_view_bobbing) ----

    private record ViewBobbingEntry(float camera, float hand, float hurt) {}

    // Guarded by HURT_TILT_LOCK so bobHurtOverrideActive stays consistent with hurtTiltActive.
    private static final java.util.HashMap<Integer, ViewBobbingEntry> VIEW_BOBBING_BY_SLOT =
        new java.util.HashMap<>();
    private static volatile float viewBobCameraScale = 1.0f;
    private static volatile float viewBobHandScale = 1.0f;
    private static volatile float viewBobHurtScale = 1.0f;
    private static volatile boolean viewBobbingActive;
    private static volatile boolean bobHurtOverrideActive;

    /** Returns {@code true} when at least one active mod slot overrides view/hand/hurt bobbing. */
    static boolean isViewBobbingActive() {
        return viewBobbingActive;
    }

    /** Returns the combined camera {@code bobView} multiplier ({@code 1.0f} when idle). */
    static float activeViewBobCameraScale() {
        return viewBobbingActive ? viewBobCameraScale : 1.0f;
    }

    /** Returns the combined hand {@code bobView} multiplier ({@code 1.0f} when idle). */
    static float activeViewBobHandScale() {
        return viewBobbingActive ? viewBobHandScale : 1.0f;
    }

    /** Returns the combined {@code bobHurt} multiplier ({@code 1.0f} when idle). */
    static float activeViewBobHurtScale() {
        return viewBobbingActive ? viewBobHurtScale : 1.0f;
    }

    /**
     * Redirects {@code GameRenderer.bobView} inside {@code GameRenderer.renderLevel} (only invoked
     * by vanilla when {@code optionsRenderState.bobView} is {@code true}). Single
     * {@code volatile boolean} read and zero allocations; bit-for-bit identical to vanilla
     * {@code 26.4.1} when idle.
     */
    public static void onBobViewCamera(
        net.minecraft.client.renderer.GameRenderer renderer,
        CameraRenderState cam,
        com.mojang.blaze3d.vertex.PoseStack pose
    ) {
        applyBobView(cam, pose, viewBobbingActive ? viewBobCameraScale : 1.0f);
    }

    /**
     * Redirects {@code GameRenderer.bobView} inside {@code GameRenderer.renderItemInHand} (only
     * invoked by vanilla when {@code optionsRenderState.bobView} is {@code true}). Single
     * {@code volatile boolean} read and zero allocations; bit-for-bit identical to vanilla
     * {@code 26.4.1} when idle.
     */
    public static void onBobViewHand(
        net.minecraft.client.renderer.GameRenderer renderer,
        CameraRenderState cam,
        com.mojang.blaze3d.vertex.PoseStack pose
    ) {
        applyBobView(cam, pose, viewBobbingActive ? viewBobHandScale : 1.0f);
    }

    private static void applyBobView(
        CameraRenderState cam,
        com.mojang.blaze3d.vertex.PoseStack pose,
        float scale
    ) {
        if (cam == null || pose == null || scale == 0.0f) {
            return;
        }
        var ent = cam.entityRenderState;
        if (ent == null || !ent.isPlayer) {
            return;
        }
        float walk = ent.backwardsInterpolatedWalkDistance;
        float bob = scale == 1.0f ? ent.bob : ent.bob * scale;
        float wp = walk * (float) Math.PI;
        pose.translate(
            net.minecraft.util.Mth.sin(wp) * bob * 0.5f,
            -Math.abs(net.minecraft.util.Mth.cos(wp) * bob),
            0.0f);
        pose.rotateDegrees(com.mojang.math.Axis.ZP, net.minecraft.util.Mth.sin(wp) * bob * 3.0f);
        pose.rotateDegrees(com.mojang.math.Axis.XP, Math.abs(net.minecraft.util.Mth.cos(wp - 0.2f) * bob) * 5.0f);
    }

    /** Handles {@link com.marrow.hostcore.ClientVfxCodec#SYNC_OP_SET_VIEW_BOBBING} (16-byte LE request, 1-byte bool reply). */
    static int syncSetViewBobbing(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        int reqLen = com.marrow.hostcore.ClientVfxCodec.SET_VIEW_BOBBING_SYNC_BYTES;
        if (in == null || inLen != reqLen || in.length < reqLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = com.marrow.hostcore.PlayerOpsCodec.le32(in, 0);
        float camera = Float.intBitsToFloat(com.marrow.hostcore.PlayerOpsCodec.le32(in, 4));
        float hand = Float.intBitsToFloat(com.marrow.hostcore.PlayerOpsCodec.le32(in, 8));
        float hurt = Float.intBitsToFloat(com.marrow.hostcore.PlayerOpsCodec.le32(in, 12));
        out[0] = (byte) (setViewBobbing(slot, camera, hand, hurt) ? 1 : 0);
        return 1;
    }

    static boolean setViewBobbing(int slot, float camera, float hand, float hurt) {
        if (slot < 0 || slot >= com.marrow.hostcore.ClientVfxCodec.HURT_TILT_MAX_MOD_SLOTS
            || !com.marrow.hostcore.ClientVfxCodec.isValidViewBobbing(camera, hand, hurt)) {
            return false;
        }
        float c = camera == 0.0f ? 0.0f : camera;
        float h = hand == 0.0f ? 0.0f : hand;
        float u = hurt == 0.0f ? 0.0f : hurt;
        Integer key = Integer.valueOf(slot);
        if (com.marrow.hostcore.ClientVfxCodec.isViewBobbingClear(c, h, u)) {
            if (!viewBobbingActive) {
                return true;
            }
            synchronized (HURT_TILT_LOCK) {
                if (VIEW_BOBBING_BY_SLOT.remove(key) != null) {
                    recomputeViewBobbingLocked();
                }
            }
            return true;
        }
        synchronized (HURT_TILT_LOCK) {
            VIEW_BOBBING_BY_SLOT.put(key, new ViewBobbingEntry(c, h, u));
            recomputeViewBobbingLocked();
        }
        return true;
    }

    static void clearViewBobbingSlot(int slot) {
        if (!viewBobbingActive || slot < 0
            || slot >= com.marrow.hostcore.ClientVfxCodec.HURT_TILT_MAX_MOD_SLOTS) {
            return;
        }
        synchronized (HURT_TILT_LOCK) {
            if (VIEW_BOBBING_BY_SLOT.remove(Integer.valueOf(slot)) != null) {
                recomputeViewBobbingLocked();
            }
        }
    }

    static void resetViewBobbing() {
        if (!viewBobbingActive) {
            return;
        }
        synchronized (HURT_TILT_LOCK) {
            VIEW_BOBBING_BY_SLOT.clear();
            viewBobCameraScale = 1.0f;
            viewBobHandScale = 1.0f;
            viewBobHurtScale = 1.0f;
            viewBobbingActive = false;
            bobHurtOverrideActive = hurtTiltActive;
        }
    }

    private static float clampViewBobProd(boolean zero, double prod) {
        if (zero || prod <= 0.0) return 0.0f;
        if (prod >= 2.0) return 2.0f;
        return (float) prod;
    }

    private static void recomputeViewBobbingLocked() {
        if (VIEW_BOBBING_BY_SLOT.isEmpty()) {
            viewBobCameraScale = 1.0f;
            viewBobHandScale = 1.0f;
            viewBobHurtScale = 1.0f;
            viewBobbingActive = false;
            bobHurtOverrideActive = hurtTiltActive;
            return;
        }
        boolean cz = false;
        boolean hz = false;
        boolean uz = false;
        double cp = 1.0;
        double hp = 1.0;
        double up = 1.0;
        for (ViewBobbingEntry e : VIEW_BOBBING_BY_SLOT.values()) {
            if (e.camera() == 0.0f) cz = true; else cp *= e.camera();
            if (e.hand() == 0.0f) hz = true; else hp *= e.hand();
            if (e.hurt() == 0.0f) uz = true; else up *= e.hurt();
        }
        viewBobCameraScale = clampViewBobProd(cz, cp);
        viewBobHandScale = clampViewBobProd(hz, hp);
        viewBobHurtScale = clampViewBobProd(uz, up);
        viewBobbingActive = true;
        bobHurtOverrideActive = hurtTiltActive || viewBobHurtScale != 1.0f;
    }
}
