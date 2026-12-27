package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HudPhaseCodec;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.TextAlignment;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Client-only, per-mod-slot visual restyling for vanilla {@link DeathScreen}
 * ({@code Ui.set_death_screen}, {@link ClientMediaCodec#SYNC_OP_SET_DEATH_SCREEN}).
 *
 * <p>Keeps {@code DeathScreen} protection in {@link Mc264ScreenHooks}, all buttons
 * ({@code Respawn}, {@code Spectate World}, {@code Title Screen}), their {@code delayTicker}
 * enable delay, and {@code DeathScreen$TitleConfirmScreen} completely untouched. Only the
 * background gradient and {@code visitText} (title, cause of death, score, and optional plain
 * extra line) are restyled.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; zero reflection.
 */
public final class Mc264DeathScreen {
    /** Vanilla {@code DeathScreen.extractDeathBackground} top gradient color (ARGB). */
    static final int VANILLA_BG_TOP_ARGB = 0x60500000;
    /** Vanilla {@code DeathScreen.extractDeathBackground} bottom gradient color (ARGB). */
    static final int VANILLA_BG_BOTTOM_ARGB = 0xA0803030;
    /** Vanilla {@code DeathScreen} title screen-space Y ({@code 30 * 2.0f}). */
    private static final float TITLE_SCREEN_Y = 60.0f;
    private static final int CAUSE_Y = 85;
    private static final int SCORE_Y = 100;
    private static final int EXTRA_Y = 115;

    /** Validated, immutable per-slot death-screen style. */
    record Style(
        String title,
        int titleColorRgba,
        float effectiveTitleScale,
        int bgTopArgb,
        int bgBottomArgb,
        int fadeTicks,
        int flags,
        String extra,
        int extraColorRgba
    ) {
        Style withoutExtra() {
            if (extra.isEmpty() && extraColorRgba == 0) {
                return this;
            }
            return new Style(
                title, titleColorRgba, effectiveTitleScale, bgTopArgb, bgBottomArgb,
                fadeTicks, flags, "", 0
            );
        }

        boolean isDefault() {
            return title.isEmpty()
                && extra.isEmpty()
                && titleColorRgba == 0
                && effectiveTitleScale == ClientMediaCodec.DEATH_SCREEN_TITLE_SCALE_DEFAULT
                && fadeTicks == 0
                && flags == 0
                && extraColorRgba == 0;
        }
    }

    private static final Object LOCK = new Object();
    /** Ascending mod-slot map; highest active slot wins deterministically. */
    private static final TreeMap<Integer, Style> STYLES_BY_SLOT = new TreeMap<>();
    private static volatile boolean hasStyle;
    private static volatile Style activeStyle;

    private Mc264DeathScreen() {}

    /** Returns {@code true} when at least one mod slot has an active non-default style. */
    static boolean isActive() {
        return hasStyle;
    }

    /** Returns the winning active {@link Style}, or {@code null} when none is registered. */
    static Style activeStyle() {
        return activeStyle;
    }

    /** Returns the number of mod slots currently holding an active style (for tests). */
    static int activeSlotCount() {
        synchronized (LOCK) {
            return STYLES_BY_SLOT.size();
        }
    }

    /**
     * Handles {@link ClientMediaCodec#SYNC_OP_SET_DEATH_SCREEN}
     * ({@code owner_slot:u32 + 32 B header + title + extra -> ok:u8}). {@code .Init}-safe.
     */
    static int handleSyncSetDeathScreen(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ClientMediaCodec.DEATH_SCREEN_SYNC_HDR_BYTES
            || inLen > ClientMediaCodec.DEATH_SCREEN_SYNC_MAX_BYTES
            || in.length < inLen || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        if (slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return -1;
        }
        int titleColor = HostCallCodec.getLe32(in, 4);
        float rawScale = Float.intBitsToFloat(HostCallCodec.getLe32(in, 8));
        int bgTop = HostCallCodec.getLe32(in, 12);
        int bgBottom = HostCallCodec.getLe32(in, 16);
        int fadeTicks = HostCallCodec.getLe32(in, 20);
        int flags = HostCallCodec.getLe32(in, 24);
        int extraColor = HostCallCodec.getLe32(in, 28);
        int titleLen = (in[32] & 0xFF) | ((in[33] & 0xFF) << 8);
        int extraLen = (in[34] & 0xFF) | ((in[35] & 0xFF) << 8);
        if (!ClientMediaCodec.isValidDeathScreenParams(rawScale, fadeTicks, flags)
            || titleLen > ClientMediaCodec.DEATH_SCREEN_TEXT_MAX_BYTES
            || extraLen > ClientMediaCodec.DEATH_SCREEN_TEXT_MAX_BYTES
            || inLen != ClientMediaCodec.DEATH_SCREEN_SYNC_HDR_BYTES + titleLen + extraLen) {
            return -1;
        }
        String title = ClientMediaCodec.decodeDeathScreenText(
            in, ClientMediaCodec.DEATH_SCREEN_SYNC_HDR_BYTES, titleLen);
        if (title == null) {
            return -1;
        }
        String extra = ClientMediaCodec.decodeDeathScreenText(
            in, ClientMediaCodec.DEATH_SCREEN_SYNC_HDR_BYTES + titleLen, extraLen);
        if (extra == null) {
            return -1;
        }
        boolean ok = setForSlot(slot, title, titleColor, rawScale, bgTop, bgBottom, fadeTicks, flags, extra, extraColor);
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Sets, replaces, or clears (when all-default) {@code slot}'s death-screen style. */
    static boolean setForSlot(
        int slot,
        String title,
        int titleColorRgba,
        float rawScale,
        int bgTopRgba,
        int bgBottomRgba,
        int fadeTicks,
        int flags,
        String extra,
        int extraColorRgba
    ) {
        if (slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS
            || title == null || extra == null
            || !ClientMediaCodec.isValidDeathScreenParams(rawScale, fadeTicks, flags)) {
            return false;
        }
        boolean isClear = ClientMediaCodec.isDefaultDeathScreen(
            title.isEmpty(), extra.isEmpty(), titleColorRgba, rawScale, fadeTicks, flags, extraColorRgba);
        synchronized (LOCK) {
            if (isClear) {
                STYLES_BY_SLOT.remove(Integer.valueOf(slot));
            } else {
                float effScale = (rawScale == 0.0f || rawScale == -1.0f)
                    ? ClientMediaCodec.DEATH_SCREEN_TITLE_SCALE_DEFAULT
                    : rawScale;
                STYLES_BY_SLOT.put(Integer.valueOf(slot), new Style(
                    title,
                    titleColorRgba,
                    effScale,
                    HudPhaseCodec.rgbaToArgb(bgTopRgba),
                    HudPhaseCodec.rgbaToArgb(bgBottomRgba),
                    fadeTicks,
                    flags,
                    extra,
                    extraColorRgba
                ));
            }
            publishLocked();
        }
        return true;
    }

    /** Thread-safely clears one mod slot's style (disable, quarantine, unload). */
    static void clearSlot(int slot) {
        if (!hasStyle || slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return;
        }
        synchronized (LOCK) {
            if (STYLES_BY_SLOT.remove(Integer.valueOf(slot)) != null) {
                publishLocked();
            }
        }
    }

    /**
     * Clears transient per-death {@code extra} lines on disconnect/world leave while preserving
     * local {@code .Init}-registered styles across worlds (remote server-pushed mods are denied).
     */
    static void onDisconnect() {
        if (!hasStyle) {
            return;
        }
        synchronized (LOCK) {
            boolean changed = false;
            var it = STYLES_BY_SLOT.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Integer, Style> e = it.next();
                Style trimmed = e.getValue().withoutExtra();
                if (trimmed != e.getValue()) {
                    changed = true;
                    if (trimmed.isDefault()) {
                        it.remove();
                    } else {
                        e.setValue(trimmed);
                    }
                }
            }
            if (changed) {
                publishLocked();
            }
        }
    }

    /** Clears all mod slots' styles (pack swap, client close, uninstall). */
    static void resetAll() {
        synchronized (LOCK) {
            STYLES_BY_SLOT.clear();
            activeStyle = null;
            hasStyle = false;
        }
    }

    private static void publishLocked() {
        Map.Entry<Integer, Style> last = STYLES_BY_SLOT.lastEntry();
        if (last == null) {
            activeStyle = null;
            hasStyle = false;
        } else {
            activeStyle = last.getValue();
            hasStyle = true;
        }
    }

    /** Computes the normalized {@code [0.0, 1.0]} fade factor from {@code elapsedTicks} and {@code fadeTicks}. */
    static float computeFade(int elapsedTicks, int fadeTicks) {
        if (fadeTicks <= 0) {
            return 1.0f;
        }
        if (elapsedTicks <= 0) {
            return 0.0f;
        }
        return Math.clamp(elapsedTicks / (float) fadeTicks, 0.0f, 1.0f);
    }

    /** Scales the alpha channel of an {@code 0xAARRGGBB} color by {@code factor} in {@code [0.0, 1.0]}. */
    static int scaleArgbAlpha(int argb, float factor) {
        float f = Math.clamp(factor, 0.0f, 1.0f);
        int a = Math.clamp(Math.round(((argb >>> 24) & 0xFF) * f), 0, 255);
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    /** Builds the styled title {@link Component} without mutating {@code vanillaTitle}. */
    static Component buildTitleComponent(Style s, Component vanillaTitle) {
        Component base;
        if (s.title().isEmpty()) {
            base = vanillaTitle != null ? vanillaTitle : Component.empty();
        } else if ((s.flags() & ClientMediaCodec.DEATH_SCREEN_TITLE_KEY) != 0) {
            base = Component.translatable(s.title());
        } else {
            base = Component.literal(s.title());
        }
        if (s.titleColorRgba() != 0) {
            return base.copy().withColor(s.titleColorRgba() >>> 8);
        }
        return base;
    }

    /**
     * {@code headVeto} on {@code DeathScreen.extractBackground(GuiGraphicsExtractor)}.
     * Returns {@code true} when a custom or fading gradient replaced vanilla's background.
     */
    public static boolean onExtractBackground(DeathScreen screen, GuiGraphicsExtractor g) {
        if (!hasStyle || screen == null || g == null) {
            return false;
        }
        Style s = activeStyle;
        if (s == null) {
            return false;
        }
        int elapsed = screen instanceof DeathScreenAccess acc ? Math.max(0, acc.marrow$getDelayTicker()) : 0;
        float fade = computeFade(elapsed, s.fadeTicks());
        boolean customBg = (s.flags() & ClientMediaCodec.DEATH_SCREEN_CUSTOM_BG) != 0;
        if (!customBg && fade >= 1.0f) {
            return false;
        }
        int top = scaleArgbAlpha(customBg ? s.bgTopArgb() : VANILLA_BG_TOP_ARGB, fade);
        int bottom = scaleArgbAlpha(customBg ? s.bgBottomArgb() : VANILLA_BG_BOTTOM_ARGB, fade);
        if ((top >>> 24) != 0 || (bottom >>> 24) != 0) {
            g.fillGradient(0, 0, screen.width, screen.height, top, bottom);
        }
        return true;
    }

    /**
     * {@code headVeto} on {@code DeathScreen.visitText(ActiveTextCollector)}.
     * Never touches buttons or {@code delayTicker}; reads {@link #activeStyle} live so an updated
     * {@code extra} line appears immediately on an already-open {@link DeathScreen}.
     */
    public static boolean onVisitText(DeathScreen screen, ActiveTextCollector collector) {
        if (!hasStyle || screen == null || collector == null) {
            return false;
        }
        Style s = activeStyle;
        if (s == null || !(screen instanceof DeathScreenAccess acc)) {
            return false;
        }
        visitStyledText(
            s,
            screen.width,
            Math.max(0, acc.marrow$getDelayTicker()),
            screen.getTitle(),
            acc.marrow$getCauseOfDeath(),
            acc.marrow$getDeathScore(),
            collector
        );
        return true;
    }

    /** Emits styled title, cause, score, and optional extra line into {@code collector}. */
    static void visitStyledText(
        Style s,
        int width,
        int elapsedTicks,
        Component vanillaTitle,
        Component causeOfDeath,
        Component deathScore,
        ActiveTextCollector collector
    ) {
        ActiveTextCollector.Parameters base = collector.defaultParameters();
        float baseOpacity = base.opacity();
        float fade = computeFade(elapsedTicks, s.fadeTicks());
        int centerX = width / 2;
        try {
            float titleAlpha = fade * (s.titleColorRgba() != 0 ? ((s.titleColorRgba() & 0xFF) / 255.0f) : 1.0f);
            if (titleAlpha > 0.0f) {
                float scale = s.effectiveTitleScale();
                int tx = Math.round(centerX / scale);
                int ty = Math.round(TITLE_SCREEN_Y / scale);
                collector.defaultParameters(base.withScale(scale).withOpacity(baseOpacity * titleAlpha));
                collector.accept(TextAlignment.CENTER, tx, ty, buildTitleComponent(s, vanillaTitle));
            }
            if (fade > 0.0f) {
                collector.defaultParameters(base.withOpacity(baseOpacity * fade));
                if ((s.flags() & ClientMediaCodec.DEATH_SCREEN_HIDE_CAUSE) == 0 && causeOfDeath != null) {
                    collector.accept(TextAlignment.CENTER, centerX, CAUSE_Y, causeOfDeath);
                }
                if ((s.flags() & ClientMediaCodec.DEATH_SCREEN_HIDE_SCORE) == 0 && deathScore != null) {
                    collector.accept(TextAlignment.CENTER, centerX, SCORE_Y, deathScore);
                }
            }
            if (!s.extra().isEmpty()) {
                float extraAlpha = fade * (s.extraColorRgba() != 0 ? ((s.extraColorRgba() & 0xFF) / 255.0f) : 1.0f);
                if (extraAlpha > 0.0f) {
                    MutableComponent extraComp = Component.literal(s.extra());
                    if (s.extraColorRgba() != 0) {
                        extraComp = extraComp.withColor(s.extraColorRgba() >>> 8);
                    }
                    collector.defaultParameters(base.withOpacity(baseOpacity * extraAlpha));
                    collector.accept(TextAlignment.CENTER, centerX, EXTRA_Y, extraComp);
                }
            }
        } finally {
            collector.defaultParameters(base);
        }
    }
}