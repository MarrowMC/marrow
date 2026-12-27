package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import java.util.HashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.pip.GuiBannerResultRenderState;
import net.minecraft.client.renderer.state.gui.pip.GuiBookModelRenderState;
import net.minecraft.client.renderer.state.gui.pip.GuiEntityRenderState;
import net.minecraft.client.renderer.state.gui.pip.GuiSkinRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.joml.Matrix3x2fStack;

/**
 * Client-only per-mod-slot screen offset state and hook targets for {@code Ui.set_screen_offset}
 * ({@link DebugScreenCodec#SYNC_OP_SET_SCREEN_OFFSET}).
 *
 * <p>Class initialization touches only {@code java.base} types so {@link #reset()} and
 * {@link #clearSlot(int)} are safe on compile-only 18-JAR classpaths and never load Minecraft
 * client classes on a dedicated server. When the summed offset is {@code (0, 0)}, every render and
 * mouse hook exits on a single {@code volatile boolean} read with zero allocation.
 */
public final class Mc264ScreenOffset {
    private static final Object LOCK = new Object();
    private static final HashMap<Integer, Long> BY_SLOT = new HashMap<>();

    private static volatile boolean active;
    private static volatile boolean rendering;
    private static volatile float totalDx;
    private static volatile float totalDy;
    /** Open {@code Screen} instance owning the active offsets (typed as {@code Object} for pure tests). */
    private static volatile Object boundScreen;

    // Client-render-thread-only state for the in-flight Screen.extractRenderStateWithTooltipAndSubtitles call.
    private static int renderDepth;
    private static boolean renderPushed;
    private static int bgUnshiftDepth;
    private static float appliedDx;
    private static float appliedDy;
    private static int appliedIntDx;
    private static int appliedIntDy;

    private Mc264ScreenOffset() {}

    /** Returns {@code true} when the clamped sum of active slot offsets is non-zero. */
    public static boolean isActive() {
        return active;
    }

    static float totalDx() {
        return totalDx;
    }

    static float totalDy() {
        return totalDy;
    }

    static int activeSlotCount() {
        synchronized (LOCK) {
            return BY_SLOT.size();
        }
    }

    private static long pack(float dx, float dy) {
        return Integer.toUnsignedLong(Float.floatToRawIntBits(dx))
            | (Integer.toUnsignedLong(Float.floatToRawIntBits(dy)) << 32);
    }

    private static float unpackDx(long packed) {
        return Float.intBitsToFloat((int) packed);
    }

    private static float unpackDy(long packed) {
        return Float.intBitsToFloat((int) (packed >>> 32));
    }

    /**
     * Handles {@link DebugScreenCodec#SYNC_OP_SET_SCREEN_OFFSET}
     * ({@code owner_slot:u32, dx:f32, dy:f32} = 12 B -> 1 B bool).
     */
    static int handleSyncSet(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DebugScreenCodec.SCREEN_OFFSET_SYNC_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        float dx = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 4));
        float dy = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 8));
        Screen open = mc.gui != null ? mc.gui.screen() : null;
        out[0] = (byte) (setOffset(slot, dx, dy, open) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears {@code slot}'s offset in GUI pixels for {@code openScreen}.
     *
     * <p>Rejects non-finite values and out-of-range slots. Clamps finite values to
     * {@code [-4096, 4096]} and folds {@code -0.0} to {@code +0.0}. {@code (0, 0)} always clears
     * {@code slot} and returns {@code true}, even when no screen is open. A non-zero offset returns
     * {@code false} when {@code openScreen == null}.
     */
    static boolean setOffset(int slot, float dx, float dy, Object openScreen) {
        if (slot < 0 || slot >= DebugScreenCodec.SCREEN_OFFSET_MAX_MOD_SLOTS) {
            return false;
        }
        if (!Float.isFinite(dx) || !Float.isFinite(dy)) {
            return false;
        }
        float cdx = DebugScreenCodec.clampScreenOffset(dx);
        float cdy = DebugScreenCodec.clampScreenOffset(dy);
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (cdx == 0.0f && cdy == 0.0f) {
                if (BY_SLOT.remove(key) != null) {
                    recomputeLocked();
                    if (BY_SLOT.isEmpty()) {
                        boundScreen = null;
                    }
                }
                return true;
            }
            if (openScreen == null) {
                return false;
            }
            if (boundScreen != null && boundScreen != openScreen) {
                BY_SLOT.clear();
            }
            boundScreen = openScreen;
            BY_SLOT.put(key, Long.valueOf(pack(cdx, cdy)));
            recomputeLocked();
            return true;
        }
    }

    /** Clears all slot offsets whenever the active {@code Screen} instance changes (including to {@code null}). */
    static void onScreenChanged(Object newScreen) {
        if (!active && boundScreen == null) {
            return;
        }
        synchronized (LOCK) {
            if (boundScreen != newScreen) {
                clearLocked();
            }
        }
    }

    /** Thread-safely removes {@code slot}'s screen offset (disable, quarantine, reload, or unload). */
    static void clearSlot(int slot) {
        if (!active && boundScreen == null) {
            return;
        }
        synchronized (LOCK) {
            if (BY_SLOT.remove(Integer.valueOf(slot)) != null) {
                recomputeLocked();
                if (BY_SLOT.isEmpty()) {
                    boundScreen = null;
                }
            }
        }
    }

    /** Thread-safely clears all screen offsets (pack swap, disconnect, client close, or uninstall). */
    static void reset() {
        if (!active && boundScreen == null) {
            return;
        }
        synchronized (LOCK) {
            clearLocked();
        }
    }

    private static void clearLocked() {
        BY_SLOT.clear();
        boundScreen = null;
        totalDx = 0.0f;
        totalDy = 0.0f;
        active = false;
    }

    private static void recomputeLocked() {
        double sx = 0.0;
        double sy = 0.0;
        for (Long packed : BY_SLOT.values()) {
            long v = packed.longValue();
            sx += unpackDx(v);
            sy += unpackDy(v);
        }
        float fx = DebugScreenCodec.clampScreenOffsetSum(sx);
        float fy = DebugScreenCodec.clampScreenOffsetSum(sy);
        totalDx = fx;
        totalDy = fy;
        active = fx != 0.0f || fy != 0.0f;
    }

    // -----------------------------------------------------------------------
    // Screen & GuiGraphicsExtractor render hooks (client thread only)
    // -----------------------------------------------------------------------

    /** Head hook on {@code Screen.extractRenderStateWithTooltipAndSubtitles(GuiGraphicsExtractor)}. */
    public static void onScreenExtractHead(Screen screen, GuiGraphicsExtractor gge) {
        if (!active && renderDepth == 0) {
            return;
        }
        if (renderDepth > 0) {
            renderDepth++;
            return;
        }
        if (screen == null || gge == null || screen != boundScreen) {
            return;
        }
        float dx = totalDx;
        float dy = totalDy;
        if (dx == 0.0f && dy == 0.0f) {
            return;
        }
        beginRenderPose(gge.pose(), dx, dy);
    }

    /** Finally/exit hook on {@code Screen.extractRenderStateWithTooltipAndSubtitles(GuiGraphicsExtractor)}. */
    public static void onScreenExtractExit(GuiGraphicsExtractor gge) {
        if (renderDepth == 0) {
            return;
        }
        endRenderPose(gge != null ? gge.pose() : null);
    }

    static void beginRenderPose(Matrix3x2fStack pose, float dx, float dy) {
        pose.pushMatrix();
        try {
            pose.translate(dx, dy);
        } catch (Throwable t) {
            pose.popMatrix();
            throw t;
        }
        appliedDx = dx;
        appliedDy = dy;
        appliedIntDx = Math.round(dx);
        appliedIntDy = Math.round(dy);
        bgUnshiftDepth = 0;
        renderDepth = 1;
        renderPushed = true;
        rendering = true;
    }

    static void endRenderPose(Matrix3x2fStack pose) {
        if (renderDepth == 0) {
            return;
        }
        renderDepth--;
        if (renderDepth > 0) {
            return;
        }
        boolean wasPushed = renderPushed;
        int leakedBg = bgUnshiftDepth;
        renderPushed = false;
        rendering = false;
        bgUnshiftDepth = 0;
        appliedDx = 0.0f;
        appliedDy = 0.0f;
        appliedIntDx = 0;
        appliedIntDy = 0;
        if (wasPushed && pose != null) {
            if (leakedBg > 0) {
                pose.popMatrix();
            }
            pose.popMatrix();
        }
    }

    /**
     * Head hook on {@code Screen.extractBackground}, {@code extractTransparentBackground},
     * {@code extractMenuBackground(GuiGraphicsExtractor, int, int, int, int)}, and
     * {@code extractPanorama} so the dimmed backdrop, menu background, panorama, and deferred
     * subtitles stay stationary while subclass panel art (such as {@code InventoryScreen}'s
     * container texture and player portrait) stays shifted.
     */
    public static void onBackgroundHead(GuiGraphicsExtractor gge) {
        if (!renderPushed || gge == null) {
            return;
        }
        beginBackgroundPose(gge.pose());
    }

    /** Finally/exit hook paired with {@link #onBackgroundHead(GuiGraphicsExtractor)}. */
    public static void onBackgroundExit(GuiGraphicsExtractor gge) {
        if (bgUnshiftDepth == 0) {
            return;
        }
        endBackgroundPose(gge != null ? gge.pose() : null);
    }

    static void beginBackgroundPose(Matrix3x2fStack pose) {
        if (!renderPushed) {
            return;
        }
        if (bgUnshiftDepth == 0) {
            pose.pushMatrix();
            try {
                pose.translate(-appliedDx, -appliedDy);
            } catch (Throwable t) {
                pose.popMatrix();
                throw t;
            }
            rendering = false;
        }
        bgUnshiftDepth++;
    }

    static void endBackgroundPose(Matrix3x2fStack pose) {
        if (bgUnshiftDepth == 0) {
            return;
        }
        bgUnshiftDepth--;
        if (bgUnshiftDepth == 0) {
            rendering = renderPushed;
            if (pose != null) {
                pose.popMatrix();
            }
        }
    }

    /** Return filter on {@code GuiGraphicsExtractor.mouseX()}. */
    public static int filterMouseX(int x, boolean suppressed) {
        if (!rendering || suppressed) {
            return x;
        }
        return x - appliedIntDx;
    }

    /** Return filter on {@code GuiGraphicsExtractor.mouseY()}. */
    public static int filterMouseY(int y, boolean suppressed) {
        if (!rendering || suppressed) {
            return y;
        }
        return y - appliedIntDy;
    }

    /**
     * Arg-0 filter on {@code GuiGraphicsExtractor.containsPointInScissor(int, int)}.
     * {@code enableScissor} already transforms rectangles by {@code pose()}, so convert the
     * shifted screen-local point back to screen space before testing the scissor stack.
     */
    public static int filterScissorPointX(int x) {
        if (!rendering) {
            return x;
        }
        return x + appliedIntDx;
    }

    /** Arg-1 filter on {@code GuiGraphicsExtractor.containsPointInScissor(int, int)}. */
    public static int filterScissorPointY(int x, int y) {
        if (!rendering) {
            return y;
        }
        return y + appliedIntDy;
    }

    /**
     * Redirect target for {@code GuiRenderState.addPicturesInPictureState} inside
     * {@code GuiGraphicsExtractor.entity/skin/book/bannerPattern}. Unlike {@code enableScissor},
     * these picture-in-picture states store raw {@code (x0, y0, x1, y1)} without reading
     * {@code pose()}, so shift their bounds while keeping the already-transformed
     * {@code scissorArea()} intact.
     */
    public static void onAddPipState(GuiRenderState state, PictureInPictureRenderState pip) {
        if (!rendering || pip == null || (appliedIntDx == 0 && appliedIntDy == 0)) {
            state.addPicturesInPictureState(pip);
            return;
        }
        state.addPicturesInPictureState(shiftPip(pip, appliedIntDx, appliedIntDy));
    }

    static PictureInPictureRenderState shiftPip(PictureInPictureRenderState pip, int ix, int iy) {
        if (pip instanceof GuiEntityRenderState e) {
            return new GuiEntityRenderState(
                e.renderState(), e.translation(), e.rotation(), e.overrideCameraAngle(),
                e.x0() + ix, e.y0() + iy, e.x1() + ix, e.y1() + iy,
                e.scale(), e.scissorArea());
        }
        if (pip instanceof GuiSkinRenderState s) {
            return new GuiSkinRenderState(
                s.playerModel(), s.texture(), s.rotationX(), s.rotationY(), s.pivotY(),
                s.x0() + ix, s.y0() + iy, s.x1() + ix, s.y1() + iy,
                s.scale(), s.scissorArea());
        }
        if (pip instanceof GuiBookModelRenderState b) {
            return new GuiBookModelRenderState(
                b.bookModel(), b.texture(), b.open(), b.flip(),
                b.x0() + ix, b.y0() + iy, b.x1() + ix, b.y1() + iy,
                b.scale(), b.scissorArea());
        }
        if (pip instanceof GuiBannerResultRenderState br) {
            return new GuiBannerResultRenderState(
                br.flag(), br.baseColor(), br.resultBannerPatterns(),
                br.x0() + ix, br.y0() + iy, br.x1() + ix, br.y1() + iy,
                br.scissorArea());
        }
        return pip;
    }

    // -----------------------------------------------------------------------
    // MouseHandler input-shift helpers (applied once to Screen.mouse* only)
    // -----------------------------------------------------------------------

    static MouseButtonEvent shiftMouseEvent(Object screen, MouseButtonEvent event) {
        if (!active || event == null || screen == null || screen != boundScreen) {
            return event;
        }
        float dx = totalDx;
        float dy = totalDy;
        if (dx == 0.0f && dy == 0.0f) {
            return event;
        }
        return new MouseButtonEvent(event.x() - dx, event.y() - dy, event.buttonInfo());
    }

    static double shiftMouseX(Object screen, double x) {
        if (!active || screen == null || screen != boundScreen) {
            return x;
        }
        return x - totalDx;
    }

    static double shiftMouseY(Object screen, double y) {
        if (!active || screen == null || screen != boundScreen) {
            return y;
        }
        return y - totalDy;
    }

    /** Redirect target for {@code Screen.mouseMoved(double, double)} inside {@code MouseHandler.handleAccumulatedMovement}. */
    public static void onScreenMouseMoved(Screen screen, double x, double y) {
        if (!active || screen == null || screen != boundScreen) {
            screen.mouseMoved(x, y);
            return;
        }
        screen.mouseMoved(x - totalDx, y - totalDy);
    }
}
