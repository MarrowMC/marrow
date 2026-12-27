package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import java.util.HashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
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
    private static final HashMap<Integer, Long> BACKDROP_BY_SLOT = new HashMap<>();
    private static final HashMap<Integer, Float> HOTBAR_BY_SLOT = new HashMap<>();

    private static volatile boolean active;
    private static volatile boolean rendering;
    private static volatile float totalDx;
    private static volatile float totalDy;
    /** Open {@code Screen} instance owning the active offsets (typed as {@code Object} for pure tests). */
    private static volatile Object boundScreen;

    private static volatile boolean backdropActive;
    private static volatile float backdropAlpha = 1.0f;
    private static volatile float backdropBlur = 1.0f;
    private static volatile Object backdropBoundScreen;

    private static volatile boolean hotbarActive;
    private static volatile boolean hotbarHasSlots;
    private static volatile float hotbarTotalDx;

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

    /** Clears all slot screen offsets and backdrops whenever the active {@code Screen} changes (including to {@code null}). */
    static void onScreenChanged(Object newScreen) {
        if (!active && boundScreen == null && !backdropActive && backdropBoundScreen == null) {
            return;
        }
        synchronized (LOCK) {
            if (boundScreen != newScreen) {
                clearLocked();
            }
            if (backdropBoundScreen != newScreen) {
                clearBackdropLocked();
            }
        }
    }

    /** Thread-safely removes {@code slot}'s screen offset, backdrop, and hotbar selection offset. */
    static void clearSlot(int slot) {
        if (!active && boundScreen == null && !backdropActive && backdropBoundScreen == null && !hotbarHasSlots) {
            return;
        }
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (BY_SLOT.remove(key) != null) {
                recomputeLocked();
                if (BY_SLOT.isEmpty()) {
                    boundScreen = null;
                }
            }
            if (BACKDROP_BY_SLOT.remove(key) != null) {
                recomputeBackdropLocked();
                if (BACKDROP_BY_SLOT.isEmpty()) {
                    backdropBoundScreen = null;
                }
            }
            if (HOTBAR_BY_SLOT.remove(key) != null) {
                recomputeHotbarLocked();
            }
        }
    }

    /** Thread-safely clears all screen offsets, backdrops, and hotbar selection offsets. */
    static void reset() {
        if (!active && boundScreen == null && !backdropActive && backdropBoundScreen == null && !hotbarHasSlots) {
            return;
        }
        synchronized (LOCK) {
            clearLocked();
            clearBackdropLocked();
            clearHotbarLocked();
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

    // -------------------------------------------------------------------------
    // #1682: Ui.set_screen_backdrop (SYNC_OP_SET_SCREEN_BACKDROP)
    // -------------------------------------------------------------------------

    /** Returns {@code true} when the combined screen backdrop multiplier differs from {@code (1, 1)}. */
    public static boolean isBackdropActive() {
        return backdropActive;
    }

    static float backdropAlpha() {
        return backdropAlpha;
    }

    static float backdropBlur() {
        return backdropBlur;
    }

    static int backdropSlotCount() {
        synchronized (LOCK) {
            return BACKDROP_BY_SLOT.size();
        }
    }

    /**
     * Handles {@link ClientVfxCodec#SYNC_OP_SET_SCREEN_BACKDROP}
     * ({@code owner_slot:u32, alpha:f32, blur:f32} = 12 B -> 1 B bool).
     */
    static int handleSyncSetBackdrop(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.SCREEN_BACKDROP_SYNC_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        float alpha = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 4));
        float blur = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 8));
        Screen open = mc.gui != null ? mc.gui.screen() : null;
        out[0] = (byte) (setBackdrop(slot, alpha, blur, open) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears {@code slot}'s screen backdrop {@code (alpha, blur)} multipliers for {@code openScreen}.
     *
     * <p>Rejects out-of-range slots, non-finite values, and values outside {@code [0.0, 2.0]} without
     * altering {@code slot}'s prior entry. Folds {@code -0.0f} to {@code +0.0f}. {@code (1.0f, 1.0f)}
     * always clears {@code slot} and returns {@code true}, even when no screen is open. Any other
     * pair returns {@code false} when {@code openScreen == null}.
     */
    static boolean setBackdrop(int slot, float alpha, float blur, Object openScreen) {
        if (slot < 0 || slot >= DebugScreenCodec.SCREEN_OFFSET_MAX_MOD_SLOTS) {
            return false;
        }
        if (!ClientVfxCodec.isValidScreenBackdrop(alpha, blur)) {
            return false;
        }
        float ca = alpha == 0.0f ? 0.0f : alpha;
        float cb = blur == 0.0f ? 0.0f : blur;
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (ca == 1.0f && cb == 1.0f) {
                if (BACKDROP_BY_SLOT.remove(key) != null) {
                    recomputeBackdropLocked();
                    if (BACKDROP_BY_SLOT.isEmpty()) {
                        backdropBoundScreen = null;
                    }
                }
                return true;
            }
            if (openScreen == null) {
                return false;
            }
            if (backdropBoundScreen != null && backdropBoundScreen != openScreen) {
                BACKDROP_BY_SLOT.clear();
            }
            backdropBoundScreen = openScreen;
            BACKDROP_BY_SLOT.put(key, Long.valueOf(pack(ca, cb)));
            recomputeBackdropLocked();
            return true;
        }
    }

    private static void clearBackdropLocked() {
        BACKDROP_BY_SLOT.clear();
        backdropBoundScreen = null;
        backdropAlpha = 1.0f;
        backdropBlur = 1.0f;
        backdropActive = false;
    }

    private static void recomputeBackdropLocked() {
        double pa = 1.0;
        double pb = 1.0;
        for (Long v : BACKDROP_BY_SLOT.values()) {
            long p = v.longValue();
            pa *= unpackDx(p);
            pb *= unpackDy(p);
        }
        float fa = clampBackdropProduct(pa);
        float fb = clampBackdropProduct(pb);
        backdropAlpha = fa;
        backdropBlur = fb;
        backdropActive = fa != 1.0f || fb != 1.0f;
    }

    private static float clampBackdropProduct(double p) {
        if (!Double.isFinite(p)) {
            return 1.0f;
        }
        if (p <= 0.0) {
            return 0.0f;
        }
        if (p >= ClientVfxCodec.SCREEN_BACKDROP_MAX) {
            return ClientVfxCodec.SCREEN_BACKDROP_MAX;
        }
        float f = (float) p;
        return f == 0.0f ? 0.0f : f;
    }

    /** Multiplies the alpha channel of an ARGB color by {@code mul}, clamping to {@code 0..255}. */
    static int scaleArgbAlpha(int argb, float mul) {
        if (mul <= 0.0f) {
            return argb & 0x00FFFFFF;
        }
        int a = (argb >>> 24) & 0xFF;
        int na = Math.clamp(Math.round(a * (double) mul), 0, 255);
        return (na << 24) | (argb & 0x00FFFFFF);
    }

    /** Multiplies a vanilla menu background blur radius by {@code mul}, returning {@code 0} when {@code <= 0}. */
    static int scaleBlurRadius(int base, float mul) {
        if (base <= 0 || mul <= 0.0f) {
            return 0;
        }
        return Math.clamp(Math.round(base * (double) mul), 0, 64);
    }

    /** Redirect target for {@code GuiGraphicsExtractor.fillGradient} in {@code Screen.extractTransparentBackground}. */
    public static void onTransparentBackgroundFill(
        GuiGraphicsExtractor g,
        int x0,
        int y0,
        int x1,
        int y1,
        int colorFrom,
        int colorTo
    ) {
        if (g == null) {
            return;
        }
        if (!backdropActive) {
            g.fillGradient(x0, y0, x1, y1, colorFrom, colorTo);
            return;
        }
        float a = backdropAlpha;
        if (a <= 0.0f) {
            return;
        }
        if (a == 1.0f) {
            g.fillGradient(x0, y0, x1, y1, colorFrom, colorTo);
            return;
        }
        int c0 = scaleArgbAlpha(colorFrom, a);
        int c1 = scaleArgbAlpha(colorTo, a);
        if ((c0 >>> 24) == 0 && (c1 >>> 24) == 0) {
            return;
        }
        g.fillGradient(x0, y0, x1, y1, c0, c1);
    }

    /** Redirect target for {@code Screen.extractMenuBackgroundTexture} in {@code Screen.extractMenuBackground}. */
    public static void onMenuBackgroundTexture(
        GuiGraphicsExtractor g,
        Identifier texture,
        int x,
        int y,
        float u,
        float v,
        int width,
        int height
    ) {
        if (g == null) {
            return;
        }
        if (!backdropActive) {
            Screen.extractMenuBackgroundTexture(g, texture, x, y, u, v, width, height);
            return;
        }
        float a = backdropAlpha;
        if (a <= 0.0f) {
            return;
        }
        if (a >= 1.0f) {
            Screen.extractMenuBackgroundTexture(g, texture, x, y, u, v, width, height);
            return;
        }
        int na = Math.clamp(Math.round(255.0 * a), 0, 255);
        if (na == 0) {
            return;
        }
        g.blit(GuiPipeline.TEXTURED, texture, x, y, u, v, width, height, 32, 32, (na << 24) | 0x00FFFFFF);
    }

    /** Redirect target for {@code Options.getMenuBackgroundBlurriness} in {@code Screen.extractBlurredBackground}. */
    public static int onScreenBlurriness(Options options) {
        int base = options.getMenuBackgroundBlurriness();
        if (!backdropActive) {
            return base;
        }
        return scaleBlurRadius(base, backdropBlur);
    }

    /** Redirect target for {@code GlobalSettingsUniform.update} in {@code GameRenderer.render}. */
    public static void onGlobalSettingsUpdate(
        GlobalSettingsUniform uniform,
        int width,
        int height,
        double glintAlpha,
        long gameTime,
        float deltaTicks,
        int menuBlurRadius,
        Vec3 cameraPos,
        boolean rgss
    ) {
        int eff = backdropActive ? scaleBlurRadius(menuBlurRadius, backdropBlur) : menuBlurRadius;
        uniform.update(width, height, glintAlpha, gameTime, deltaTicks, eff, cameraPos, rgss);
    }

    /** Head-veto target for {@code GameRenderer.processBlurEffect}: skips the blur pass when blur is {@code 0.0}. */
    public static boolean shouldSkipBlurEffect() {
        return backdropActive && backdropBlur <= 0.0f;
    }

    // -------------------------------------------------------------------------
    // #1682: Ui.set_hotbar_selection_offset (SYNC_OP_SET_HOTBAR_SELECTION_OFFSET)
    // -------------------------------------------------------------------------

    /** Returns {@code true} when the clamped sum of active hotbar selection offsets is non-zero. */
    public static boolean isHotbarSelectionActive() {
        return hotbarActive;
    }

    static float hotbarSelectionDx() {
        return hotbarTotalDx;
    }

    static int hotbarSelectionSlotCount() {
        synchronized (LOCK) {
            return HOTBAR_BY_SLOT.size();
        }
    }

    /**
     * Handles {@link ClientVfxCodec#SYNC_OP_SET_HOTBAR_SELECTION_OFFSET}
     * ({@code owner_slot:u32, dx:f32} = 8 B -> 1 B bool).
     */
    static int handleSyncSetHotbarSelectionOffset(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.HOTBAR_SELECTION_OFFSET_SYNC_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        float dx = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 4));
        out[0] = (byte) (setHotbarSelectionOffset(slot, dx) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears {@code slot}'s horizontal hotbar selection frame offset in scaled GUI pixels.
     *
     * <p>Rejects out-of-range slots, non-finite values, and values outside {@code [-2048.0, 2048.0]}
     * without altering {@code slot}'s prior entry. {@code 0.0f} (including {@code -0.0f}) clears
     * {@code slot} and returns {@code true}.
     */
    static boolean setHotbarSelectionOffset(int slot, float dx) {
        if (slot < 0 || slot >= DebugScreenCodec.SCREEN_OFFSET_MAX_MOD_SLOTS) {
            return false;
        }
        if (!ClientVfxCodec.isValidHotbarSelectionOffset(dx)) {
            return false;
        }
        float cdx = dx == 0.0f ? 0.0f : dx;
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (cdx == 0.0f) {
                if (HOTBAR_BY_SLOT.remove(key) != null) {
                    recomputeHotbarLocked();
                }
                return true;
            }
            HOTBAR_BY_SLOT.put(key, Float.valueOf(cdx));
            recomputeHotbarLocked();
            return true;
        }
    }

    private static void clearHotbarLocked() {
        HOTBAR_BY_SLOT.clear();
        hotbarTotalDx = 0.0f;
        hotbarActive = false;
        hotbarHasSlots = false;
    }

    private static void recomputeHotbarLocked() {
        double sx = 0.0;
        for (Float v : HOTBAR_BY_SLOT.values()) {
            sx += v.floatValue();
        }
        float fx;
        if (!Double.isFinite(sx) || sx == 0.0) {
            fx = 0.0f;
        } else if (sx <= -ClientVfxCodec.HOTBAR_SELECTION_OFFSET_MAX_PX) {
            fx = -ClientVfxCodec.HOTBAR_SELECTION_OFFSET_MAX_PX;
        } else if (sx >= ClientVfxCodec.HOTBAR_SELECTION_OFFSET_MAX_PX) {
            fx = ClientVfxCodec.HOTBAR_SELECTION_OFFSET_MAX_PX;
        } else {
            float f = (float) sx;
            fx = f == 0.0f ? 0.0f : f;
        }
        hotbarTotalDx = fx;
        hotbarHasSlots = !HOTBAR_BY_SLOT.isEmpty();
        hotbarActive = fx != 0.0f;
    }

    /**
     * Redirect target for the {@code HOTBAR_SELECTION_SPRITE} {@code blitSprite} call (ordinal 1)
     * inside {@code Hud.extractItemHotbar}. Shifts only the selection frame with an exception-safe
     * pose push/translate/pop; leaves slots, items, offhand, and attack indicator untouched.
     */
    public static void blitHotbarSelectionSprite(
        GuiGraphicsExtractor g,
        GuiPipeline pipeline,
        Identifier sprite,
        int x,
        int y,
        int width,
        int height
    ) {
        if (g == null) {
            return;
        }
        if (!hotbarActive) {
            g.blitSprite(pipeline, sprite, x, y, width, height);
            return;
        }
        float dx = hotbarTotalDx;
        if (dx == 0.0f) {
            g.blitSprite(pipeline, sprite, x, y, width, height);
            return;
        }
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(dx, 0.0f);
            g.blitSprite(pipeline, sprite, x, y, width, height);
        } finally {
            pose.popMatrix();
        }
    }
}
