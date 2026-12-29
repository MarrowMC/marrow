package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.HudPhaseCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import com.mojang.realmsclient.RealmsMainScreen;
import com.mojang.realmsclient.gui.screens.RealmsBrokenWorldScreen;
import com.mojang.realmsclient.gui.screens.RealmsConfirmScreen;
import com.mojang.realmsclient.gui.screens.RealmsGenericErrorScreen;
import com.mojang.realmsclient.gui.screens.RealmsParentalConsentScreen;
import com.mojang.realmsclient.gui.screens.RealmsPdpScreen;
import com.mojang.realmsclient.gui.screens.RealmsResetWorldScreen;
import com.mojang.realmsclient.gui.screens.RealmsTermsScreen;
import com.mojang.realmsclient.gui.screens.configuration.RealmsPreferredRegionSelectionScreen;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PopupScreen;
import net.minecraft.client.gui.contextualbar.ContextualBar;
import net.minecraft.client.gui.contextualbar.ExperienceBar;
import net.minecraft.client.gui.contextualbar.LocatorBar;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DatapackLoadFailureScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.ErrorScreen;
import net.minecraft.client.gui.screens.FileFixerAbortedScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.NoticeWithLinkScreen;
import net.minecraft.client.gui.screens.OutOfMemoryScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.PrivacyConfirmLinkScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.RecoverWorldDataScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.WorldOptionsScreen;
import net.minecraft.client.gui.screens.dialog.DialogScreen;
import net.minecraft.client.gui.screens.dialog.WaitingForResponseScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.multiplayer.CodeOfConductScreen;
import net.minecraft.client.gui.screens.multiplayer.RestrictionsScreen;
import net.minecraft.client.gui.screens.multiplayer.SafetyScreen;
import net.minecraft.client.gui.screens.options.OnlineOptionsScreen;
import net.minecraft.client.gui.screens.options.UnsupportedGraphicsWarningScreen;
import net.minecraft.client.gui.screens.reporting.ChatReportScreen;
import net.minecraft.client.gui.screens.reporting.ChatSelectionScreen;
import net.minecraft.client.gui.screens.reporting.DiscardReportWarningScreen;
import net.minecraft.client.gui.screens.reporting.NameReportScreen;
import net.minecraft.client.gui.screens.reporting.ReportPlayerScreen;
import net.minecraft.client.gui.screens.reporting.ReportReasonSelectionScreen;
import net.minecraft.client.gui.screens.reporting.SkinReportScreen;
import net.minecraft.client.gui.screens.telemetry.TelemetryInfoScreen;
import net.minecraft.client.gui.screens.worldselection.ConfirmExperimentalFeaturesScreen;
import net.minecraft.client.gui.screens.worldselection.FileFixerProgressScreen;
import net.minecraft.client.gui.screens.worldselection.OptimizeWorldScreen;

/**
 * Unit tests for Pillar N PR 2 (GAP-EXP-01..03): {@link Mc264FrameReadback} crop/downsample/flip,
 * per-slot queue caps, rate limit, chunked poll + probe + consume + slot isolation + auto-reset,
 * per-slot multiplicative look-sensitivity scaling, {@link HudPhaseCodec} {@code SUPPRESS_*} bits
 * and {@code CMD_GPU_TEX} framing, and {@link HostQueryCodec#TT_CMD_BLIT_GPU_TEX} validation.
 */
public final class Mc264PillarNPr2Test {
    private static int checks;

    private Mc264PillarNPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarNPr2Test] FAIL: " + msg);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("[Mc264PillarNPr2Test] FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    public static void main(String[] args) {
        testCodecAndHudSuppress();
        testCropAndDownsampleFlip();
        testCaptureQueueCapsPollAndIsolation();
        testLookSensitivityComposition();
        testMhp1GpuTexValidation();
        testTooltipGpuTexValidation();
        testClientSessionGuards();
        testReplayFillGradients();
        testCrosshairOffsetBlit();
        testHealthHeightArmorTop();
        testReplaySpriteBlendInvert();
        testShowToastGuardsLruAndRateLimit();
        System.out.println("[Mc264PillarNPr2Test] PASS (" + checks + " checks)");
    }

    private static void testCodecAndHudSuppress() {
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_CAPTURE_WORLD_REQUEST), "604 client sync");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_CAPTURE_WORLD_POLL), "605 client sync");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SET_LOOK_SENSITIVITY), "606 client sync");
        check(ClientMediaCodec.isClientSyncOp(613), "613 client sync");
        check(ClientMediaCodec.isClientSyncOp(614), "614 client sync");
        check(ClientMediaCodec.isClientSyncOp(615), "615 client sync");
        check(ClientMediaCodec.isClientSyncOp(616), "616 client sync");
        check(ClientMediaCodec.isClientSyncOp(617), "617 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(618), "618 client sync");
        check(ClientMediaCodec.isClientSyncOp(619), "619 client sync");
        check(ClientMediaCodec.isClientSyncOp(620), "620 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(621), "621 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(622), "622 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(623), "623 is client sync op");
        check(!ClientMediaCodec.isClientSyncOp(626), "626 unassigned");

        check(ClientMediaCodec.isValidCaptureRequest(0, 0, 1, 1, 0), "min capture req");
        check(ClientMediaCodec.isValidCaptureRequest(0, 1, 1024, 1024, ClientMediaCodec.CAPTURE_FLAG_MASK), "max capture req");
        check(ClientMediaCodec.isValidCaptureRequest(1, 0, 64, 64, 0), "POST_GUI stage accepted");
        check(!ClientMediaCodec.isValidCaptureRequest(2, 0, 64, 64, 0), "bad stage rejected");
        check(!ClientMediaCodec.isValidCaptureRequest(0, 2, 64, 64, 0), "bad crop rejected");
        check(!ClientMediaCodec.isValidCaptureRequest(0, 0, 0, 64, 0), "zero w rejected");
        check(!ClientMediaCodec.isValidCaptureRequest(0, 0, 1025, 64, 0), "oversized w rejected");
        check(!ClientMediaCodec.isValidCaptureRequest(0, 0, 64, 64, 1 << 4), "unknown flag rejected");

        checkEq(1 << 5, HudPhaseCodec.SUPPRESS_CROSSHAIR, "SUPPRESS_CROSSHAIR bit 5");
        checkEq(1 << 6, HudPhaseCodec.SUPPRESS_HOTBAR, "SUPPRESS_HOTBAR bit 6");
        checkEq(1 << 7, HudPhaseCodec.SUPPRESS_ALL_VANILLA, "SUPPRESS_ALL_VANILLA bit 7");
        int newBits = HudPhaseCodec.SUPPRESS_CROSSHAIR | HudPhaseCodec.SUPPRESS_HOTBAR | HudPhaseCodec.SUPPRESS_ALL_VANILLA;
        checkEq(newBits, HudPhaseCodec.SUPPRESS_VALID_MASK & newBits, "new suppress bits in valid mask");
        checkEq(0, newBits & HudPhaseCodec.SUPPRESS_TEXTURE_OVERLAY, "disjoint from TEXTURE_OVERLAY");

        // Per-bar HUD suppress bits 9..15 (#1068).
        checkEq(1 << 9, HudPhaseCodec.SUPPRESS_HEALTH, "SUPPRESS_HEALTH bit 9");
        checkEq(1 << 10, HudPhaseCodec.SUPPRESS_ARMOR, "SUPPRESS_ARMOR bit 10");
        checkEq(1 << 11, HudPhaseCodec.SUPPRESS_FOOD, "SUPPRESS_FOOD bit 11");
        checkEq(1 << 12, HudPhaseCodec.SUPPRESS_AIR, "SUPPRESS_AIR bit 12");
        checkEq(1 << 13, HudPhaseCodec.SUPPRESS_VEHICLE_HEALTH, "SUPPRESS_VEHICLE_HEALTH bit 13");
        checkEq(1 << 14, HudPhaseCodec.SUPPRESS_XP, "SUPPRESS_XP bit 14");
        checkEq(1 << 15, HudPhaseCodec.SUPPRESS_ATTACK_INDICATOR, "SUPPRESS_ATTACK_INDICATOR bit 15");
        int barBits = HudPhaseCodec.SUPPRESS_HEALTH | HudPhaseCodec.SUPPRESS_ARMOR
            | HudPhaseCodec.SUPPRESS_FOOD | HudPhaseCodec.SUPPRESS_AIR
            | HudPhaseCodec.SUPPRESS_VEHICLE_HEALTH | HudPhaseCodec.SUPPRESS_XP
            | HudPhaseCodec.SUPPRESS_ATTACK_INDICATOR;
        checkEq(0, barBits & 0x1FF, "per-bar bits disjoint from bits 0..8");
        checkEq(barBits, HudPhaseCodec.SUPPRESS_VALID_MASK & barBits, "per-bar bits in valid mask");
        checkEq(1 << 17, HudPhaseCodec.SUPPRESS_SCREEN, "SUPPRESS_SCREEN bit 17");
        checkEq(0, HudPhaseCodec.SUPPRESS_ALL_VANILLA & HudPhaseCodec.SUPPRESS_SCREEN,
            "SUPPRESS_ALL_VANILLA disjoint from SUPPRESS_SCREEN");
        checkEq(1 << 18, HudPhaseCodec.SUPPRESS_HOTBAR_SLOTS, "SUPPRESS_HOTBAR_SLOTS bit 18");
        checkEq(0, HudPhaseCodec.SUPPRESS_HOTBAR & HudPhaseCodec.SUPPRESS_HOTBAR_SLOTS,
            "SUPPRESS_HOTBAR disjoint from SUPPRESS_HOTBAR_SLOTS");
        checkEq(0, HudPhaseCodec.SUPPRESS_ALL_VANILLA & HudPhaseCodec.SUPPRESS_HOTBAR_SLOTS,
            "SUPPRESS_ALL_VANILLA disjoint from SUPPRESS_HOTBAR_SLOTS");
        checkEq(1 << 19, HudPhaseCodec.SUPPRESS_HELD_ITEM_NAME, "SUPPRESS_HELD_ITEM_NAME bit 19");
        checkEq(1 << 20, HudPhaseCodec.SUPPRESS_OVERLAY_MESSAGE, "SUPPRESS_OVERLAY_MESSAGE bit 20");
        checkEq(0, HudPhaseCodec.SUPPRESS_HELD_ITEM_NAME & HudPhaseCodec.SUPPRESS_OVERLAY_MESSAGE,
            "held item name disjoint from overlay message");
        checkEq(1 << 21, HudPhaseCodec.SUPPRESS_CHAT, "SUPPRESS_CHAT bit 21");
        checkEq(0, HudPhaseCodec.SUPPRESS_CHAT & (HudPhaseCodec.SUPPRESS_OVERLAY_MESSAGE | HudPhaseCodec.SUPPRESS_HOTBAR),
            "SUPPRESS_CHAT disjoint from overlay message and hotbar");
        checkEq(1 << 22, HudPhaseCodec.SUPPRESS_EFFECTS, "SUPPRESS_EFFECTS bit 22");
        checkEq(0, HudPhaseCodec.SUPPRESS_EFFECTS & (HudPhaseCodec.SUPPRESS_INVENTORY_EFFECTS | HudPhaseCodec.SUPPRESS_ALL_VANILLA),
            "SUPPRESS_EFFECTS disjoint from inventory effects and all_vanilla");
        checkEq(0x7FFFFF, HudPhaseCodec.SUPPRESS_VALID_MASK, "SUPPRESS_VALID_MASK == 0x7FFFFF");
        checkEq(0, HudPhaseCodec.SUPPRESS_VALID_MASK & (1 << 23), "bit 23 not in valid mask");

        // No active adapter: all per-bar suppress checks and HEAD_VETO hooks fail open to vanilla (false).
        check(!Mc264HudPhases.shouldSuppressHotbarSlots(), "no adapter: hotbar slots not suppressed");
        check(!Mc264HudPhases.onHotbarHead(null, null), "no adapter: onHotbarHead does not veto");
        check(!Mc264HudPhases.shouldSuppressHealth(), "no adapter: health not suppressed");
        check(!Mc264HudPhases.shouldSuppressTitles(), "no adapter: titles not suppressed");
        check(!Mc264HudPhases.shouldSuppressHeldItemName(), "no adapter: held item name not suppressed");
        check(!Mc264HudPhases.shouldSuppressOverlayMessage(), "no adapter: overlay message not suppressed");
        check(!Mc264HudPhases.shouldSuppressChat(), "no adapter: chat not suppressed");
        check(!Mc264HudPhases.shouldSuppressEffects(), "no adapter: effects not suppressed");
        check(!Mc264HudPhases.shouldSuppressScreens(), "no adapter: screens not suppressed");
        check(!Mc264HudPhases.shouldSuppressOverlay(), "no adapter: overlay not suppressed");
        check(!Mc264HudPhases.shouldSuppressScreen(null), "no adapter: null screen not suppressed");
        check(!Mc264HudPhases.blocksHud2dForProtectedScreen(null), "null gui does not block hud2d");
        check(!Mc264HudPhases.replacesOpenScreen(null, true), "null gui does not replace screen");
        check(!Mc264HudPhases.isHideableScreen((Screen) null), "null Screen not hideable");
        check(!Mc264HudPhases.isHideableScreen((Class<?>) null), "null Class not hideable");
        check(!Mc264HudPhases.isHideableScreen(String.class), "non-Screen Class not hideable");
        check(!Mc264HudPhases.isAlwaysDrawnPrompt(null), "null Class not prompt");
        check(!Mc264HudPhases.isAlwaysDrawnPrompt(String.class), "non-Screen Class not prompt");

        // Hideable gameplay/menu/loading screens (#1183).
        for (Class<?> hideable : List.of(
            TitleScreen.class, PauseScreen.class, LevelLoadingScreen.class, ConnectScreen.class,
            ChatScreen.class, DeathScreen.class, InventoryScreen.class
        )) {
            check(Mc264HudPhases.isHideableScreen(hideable), hideable.getSimpleName() + " is hideable");
            check(!Mc264HudPhases.isAlwaysDrawnPrompt(hideable), hideable.getSimpleName() + " is not a prompt");
            check(Mc264HudPhases.canSuppressOverlay(hideable, false),
                "overlay hideable over " + hideable.getSimpleName());
        }
        check(Mc264HudPhases.canSuppressOverlay(null, false), "overlay hideable with no screen");

        // MarrowScreen is never hidden, still draws via HOOK_HUD_2D, and keeps LoadingOverlay visible
        // when a built-in 0xFF00..=0xFFFF screen is active.
        check(!Mc264HudPhases.isHideableScreen(MarrowScreen.class), "MarrowScreen is always drawn");
        check(!Mc264HudPhases.isAlwaysDrawnPrompt(MarrowScreen.class), "MarrowScreen keeps HOOK_HUD_2D");
        check(Mc264HudPhases.canSuppressOverlay(MarrowScreen.class, false),
            "overlay hideable over mod MarrowScreen");
        check(!Mc264HudPhases.canSuppressOverlay(MarrowScreen.class, true),
            "overlay stays visible over built-in MarrowScreen");

        // Exempt consent, confirmation, warning, error, disconnect, reporting, privacy, destructive,
        // Realms, and self-closing screens must stay drawn and block post-GUI HOOK_HUD_2D overlays.
        List<Class<?>> exemptPrompts = List.of(
            MarrowPackConsentScreen.class,
            ConfirmScreen.class, ConfirmLinkScreen.class, PrivacyConfirmLinkScreen.class,
            BackupConfirmScreen.class, PopupScreen.class, ConfirmExperimentalFeaturesScreen.class,
            DialogScreen.class, WaitingForResponseScreen.class, AlertScreen.class, NoticeWithLinkScreen.class,
            SafetyScreen.class, CodeOfConductScreen.class, UnsupportedGraphicsWarningScreen.class,
            RestrictionsScreen.class, TelemetryInfoScreen.class, OnlineOptionsScreen.class,
            AccessibilityOnboardingScreen.class,
            ChatReportScreen.class, NameReportScreen.class, SkinReportScreen.class,
            ReportPlayerScreen.class, ReportReasonSelectionScreen.class, ChatSelectionScreen.class,
            DiscardReportWarningScreen.class,
            ErrorScreen.class, OutOfMemoryScreen.class, DisconnectedScreen.class,
            DatapackLoadFailureScreen.class, RecoverWorldDataScreen.class,
            FileFixerAbortedScreen.class, FileFixerProgressScreen.class,
            OptimizeWorldScreen.class, WorldOptionsScreen.class,
            RealmsMainScreen.class, RealmsConfirmScreen.class, RealmsTermsScreen.class,
            RealmsParentalConsentScreen.class, RealmsGenericErrorScreen.class,
            RealmsBrokenWorldScreen.class, RealmsResetWorldScreen.class, RealmsPdpScreen.class,
            RealmsPreferredRegionSelectionScreen.class,
            ProgressScreen.class
        );
        for (Class<?> prompt : exemptPrompts) {
            check(!Mc264HudPhases.isHideableScreen(prompt), prompt.getSimpleName() + " is always drawn");
            check(Mc264HudPhases.isAlwaysDrawnPrompt(prompt), prompt.getSimpleName() + " blocks HOOK_HUD_2D");
            check(!Mc264HudPhases.canSuppressOverlay(prompt, false),
                "overlay stays visible over " + prompt.getSimpleName());
        }
        // Package-private nested confirmation screens (loaded without running <clinit>).
        for (String nestedName : List.of(
            "net.minecraft.client.gui.screens.worldselection.ConfirmExperimentalFeaturesScreen$DetailsScreen",
            "net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl$PackConfirmScreen",
            "net.minecraft.client.gui.screens.DeathScreen$TitleConfirmScreen"
        )) {
            try {
                Class<?> nested = Class.forName(nestedName, false, Mc264PillarNPr2Test.class.getClassLoader());
                check(!Mc264HudPhases.isHideableScreen(nested), nestedName + " is always drawn");
                check(Mc264HudPhases.isAlwaysDrawnPrompt(nested), nestedName + " blocks HOOK_HUD_2D");
            } catch (ClassNotFoundException ex) {
                throw new AssertionError("Missing expected 26.4.1 screen class: " + nestedName, ex);
            }
        }
        check(!Mc264HudPhases.shouldSuppressArmor(), "no adapter: armor not suppressed");
        check(!Mc264HudPhases.shouldSuppressFood(), "no adapter: food not suppressed");
        check(!Mc264HudPhases.shouldSuppressAir(), "no adapter: air not suppressed");
        check(!Mc264HudPhases.shouldSuppressVehicleHealth(), "no adapter: vehicle health not suppressed");
        check(!Mc264HudPhases.shouldSuppressXp(), "no adapter: xp not suppressed");
        check(!Mc264HudPhases.shouldSuppressAttackIndicator(), "no adapter: attack indicator not suppressed");
        check(!Mc264HudPhases.onArmorHead(null, null, 0, 1, 10, 0), "no adapter: onArmorHead false");
        check(!Mc264HudPhases.onHeartsHead(null, null, null, 0, 0, 10, -1, 20.0f, 20, 20, 0, false),
            "no adapter: onHeartsHead false");
        check(!Mc264HudPhases.onFoodHead(null, null, null, 0, 0), "no adapter: onFoodHead false");
        check(!Mc264HudPhases.onAirHead(null, null, null, 0, 0, 0), "no adapter: onAirHead false");

        // ContextualBar filtering: non-ExperienceBar bars stay visible even with SUPPRESS_XP set.
        int[] calls = new int[2];
        ContextualBar otherBar = new ContextualBar() {
            @Override
            public void extractBackground(GuiGraphicsExtractor g) {
                calls[0]++;
            }

            @Override
            public void extractRenderState(GuiGraphicsExtractor g) {
                calls[1]++;
            }
        };
        check(!Mc264HudPhases.shouldSuppressContextualBar(null, HudPhaseCodec.SUPPRESS_XP),
            "null contextual bar not suppressed");
        check(!Mc264HudPhases.shouldSuppressContextualBar(ContextualBar.EMPTY, HudPhaseCodec.SUPPRESS_XP),
            "EMPTY contextual bar not suppressed");
        check(!Mc264HudPhases.shouldSuppressContextualBar(otherBar, HudPhaseCodec.SUPPRESS_XP),
            "non-XP contextual bar not suppressed");
        Mc264HudPhases.extractContextualBarBackground(otherBar, null);
        Mc264HudPhases.extractContextualBarRenderState(otherBar, null);
        checkEq(1, calls[0], "otherBar.extractBackground forwarded");
        checkEq(1, calls[1], "otherBar.extractRenderState forwarded");
        // #1702: Ui.contextual_bar classification, priority rules, handler bounds, and reset.
        checkEq(HudPhaseCodec.HUD_BAR_NONE, Mc264HudPhases.classifyContextualBar(null), "classify null -> NONE");
        checkEq(HudPhaseCodec.HUD_BAR_NONE, Mc264HudPhases.classifyContextualBar(ContextualBar.EMPTY), "classify EMPTY -> NONE");
        checkEq(HudPhaseCodec.HUD_BAR_NONE, Mc264HudPhases.classifyContextualBar(otherBar), "classify custom -> NONE");
        checkEq(HudPhaseCodec.HUD_BAR_NONE, Mc264HudPhases.lastContextualBar(), "otherBar sets lastContextualBar NONE");
        checkEq(HudPhaseCodec.HUD_BAR_NONE, Mc264HudPhases.resolveContextualBar(false, false, false, false, false), "resolve none");
        checkEq(HudPhaseCodec.HUD_BAR_EXPERIENCE, Mc264HudPhases.resolveContextualBar(false, false, false, true, false), "resolve xp");
        checkEq(HudPhaseCodec.HUD_BAR_JUMP, Mc264HudPhases.resolveContextualBar(false, true, false, true, true), "resolve jump over xp");
        checkEq(HudPhaseCodec.HUD_BAR_LOCATOR, Mc264HudPhases.resolveContextualBar(true, true, false, true, false), "resolve locator default");
        checkEq(HudPhaseCodec.HUD_BAR_EXPERIENCE, Mc264HudPhases.resolveContextualBar(true, true, false, true, true), "resolve xp priority over locator");
        checkEq(HudPhaseCodec.HUD_BAR_JUMP, Mc264HudPhases.resolveContextualBar(true, true, true, true, true), "resolve jump priority over xp+locator");
        checkEq(HudPhaseCodec.HUD_BAR_NONE, Mc264HudPhases.sampleContextualBar(null), "sample null mc -> NONE");
        byte[] cbOut = new byte[] { 9 };
        checkEq(-1, Mc264HudPhases.handleContextualBar(null, 1, cbOut, 1), "handleContextualBar rejects inLen=1");
        checkEq(-1, Mc264HudPhases.handleContextualBar(null, 0, null, 1), "handleContextualBar rejects null out");
        checkEq(-1, Mc264HudPhases.handleContextualBar(null, 0, cbOut, 0), "handleContextualBar rejects outCap=0");
        checkEq(1, Mc264HudPhases.handleContextualBar(null, 0, cbOut, 1), "handleContextualBar null mc ok");
        checkEq(HudPhaseCodec.HUD_BAR_NONE, cbOut[0] & 0xFF, "handleContextualBar null mc -> NONE");

        // AttackIndicatorStatus.<clinit> needs commons-lang3 and ExperienceBar/LocatorBar.<clinit>
        // call Identifier.withDefaultNamespace (needs netty-codec), absent on compile-only CP.
        boolean hasRuntimeLibs = false;
        try {
            Class.forName("io.netty.handler.codec.DecoderException");
            Class.forName("org.apache.commons.lang3.StringEscapeUtils");
            hasRuntimeLibs = true;
        } catch (ClassNotFoundException ignored) {
            // compile-only MARROW_MC264_CP
        }
        if (hasRuntimeLibs) {
            HudSuppressRuntimeChecks.run();
        }
    }

    /**
     * Isolated so compile-only {@code MARROW_MC264_CP} never triggers {@code Identifier.<clinit>}
     * or {@code AttackIndicatorStatus.<clinit>}.
     */
    private static final class HudSuppressRuntimeChecks {
        static void run() {
            checkEq(AttackIndicatorStatus.OFF,
                Mc264HudPhases.resolveHudAttackIndicator(null, HudPhaseCodec.SUPPRESS_ATTACK_INDICATOR),
                "SUPPRESS_ATTACK_INDICATOR resolves to OFF");
            ExperienceBar xpBar = new ExperienceBar(null);
            LocatorBar locatorBar = new LocatorBar(null);
            check(Mc264HudPhases.shouldSuppressContextualBar(xpBar, HudPhaseCodec.SUPPRESS_XP),
                "ExperienceBar suppressed when SUPPRESS_XP set");
            check(!Mc264HudPhases.shouldSuppressContextualBar(
                    xpBar, HudPhaseCodec.SUPPRESS_VALID_MASK & ~HudPhaseCodec.SUPPRESS_XP),
                "ExperienceBar kept when SUPPRESS_XP clear");
            check(!Mc264HudPhases.shouldSuppressContextualBar(locatorBar, HudPhaseCodec.SUPPRESS_XP),
                "LocatorBar kept when SUPPRESS_XP set");
            net.minecraft.client.gui.contextualbar.JumpableVehicleBar jumpBar;
            try {
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                jumpBar = (net.minecraft.client.gui.contextualbar.JumpableVehicleBar)
                    uc.getMethod("allocateInstance", Class.class)
                        .invoke(unsafe, net.minecraft.client.gui.contextualbar.JumpableVehicleBar.class);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("allocate JumpableVehicleBar", e);
            }
            checkEq(HudPhaseCodec.HUD_BAR_EXPERIENCE, Mc264HudPhases.classifyContextualBar(xpBar),
                "classify ExperienceBar -> EXPERIENCE");
            checkEq(HudPhaseCodec.HUD_BAR_LOCATOR, Mc264HudPhases.classifyContextualBar(locatorBar),
                "classify LocatorBar -> LOCATOR");
            checkEq(HudPhaseCodec.HUD_BAR_JUMP, Mc264HudPhases.classifyContextualBar(jumpBar),
                "classify JumpableVehicleBar -> JUMP");
            Mc264HudPhases.reset();
            checkEq(HudPhaseCodec.HUD_BAR_NONE, Mc264HudPhases.lastContextualBar(),
                "reset clears lastContextualBar");
        }
    }

    private static void testCropAndDownsampleFlip() {
        check(Arrays.equals(new int[] { 0, 0, 1280, 720 }, Mc264FrameReadback.computeCropRect(1280, 720, 0)), "full crop");
        check(Arrays.equals(new int[] { 280, 0, 720, 720 }, Mc264FrameReadback.computeCropRect(1280, 720, 1)), "center square wide");
        check(Arrays.equals(new int[] { 0, 100, 400, 400 }, Mc264FrameReadback.computeCropRect(400, 600, 1)), "center square tall");
        check(Arrays.equals(new int[] { 256, 144 }, Mc264FrameReadback.computeOutputDims(1280, 720, 256, 256)), "aspect fit");
        check(Arrays.equals(new int[] { 64, 32 }, Mc264FrameReadback.computeOutputDims(64, 32, 256, 256)), "no upscale");

        // 2x2 bottom-up: row 0 (bottom) = green, row 1 (top) = red.
        byte[] src2x2 = new byte[] {
            0, (byte) 255, 0, (byte) 255,   0, (byte) 255, 0, (byte) 255,
            (byte) 255, 0, 0, (byte) 255,   (byte) 255, 0, 0, (byte) 255,
        };
        byte[] flipped = Mc264FrameReadback.convertBottomUpRgba8(ByteBuffer.wrap(src2x2), 2, 2, 4, 4);
        check(flipped != null && flipped.length == 8 + 16, "flipped 2x2 len");
        ByteBuffer fb = ByteBuffer.wrap(flipped).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(2, fb.getInt(0), "hdr w=2");
        checkEq(2, fb.getInt(4), "hdr h=2");
        checkEq(255, flipped[8] & 0xFF, "top-left is red after flip");
        checkEq(0, flipped[9] & 0xFF, "top-left g=0");
        checkEq(255, flipped[8 + 8 + 1] & 0xFF, "bottom-left is green after flip");

        // 2x2 -> 1x1 box average of red and green = (128, 128, 0, 255).
        byte[] down = Mc264FrameReadback.convertBottomUpRgba8(ByteBuffer.wrap(src2x2), 2, 2, 1, 1);
        check(down != null && down.length == 12, "downsampled 1x1 len");
        checkEq(128, down[8] & 0xFF, "avg r=128");
        checkEq(128, down[9] & 0xFF, "avg g=128");
        checkEq(0, down[10] & 0xFF, "avg b=0");
        checkEq(255, down[11] & 0xFF, "avg a=255");
    }

    private static byte[] pollReq(int slot, int flags, long reqId, int offset, int maxChunk) {
        byte[] b = new byte[ClientMediaCodec.CAPTURE_POLL_SYNC_REQ_BYTES];
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(slot).putInt(flags).putLong(reqId).putInt(offset).putInt(maxChunk);
        return b;
    }

    private static void testCaptureQueueCapsPollAndIsolation() {
        Mc264FrameReadback.reset();
        long t0 = System.nanoTime();
        long id1 = Mc264FrameReadback.enqueueRequest(1, 0, 64, 64, ClientMediaCodec.CAPTURE_FLAG_HIDE_OUTLINE, t0);
        long id2 = Mc264FrameReadback.enqueueRequest(1, 1, 64, 64, 0, t0);
        long id3 = Mc264FrameReadback.enqueueRequest(1, 0, 64, 64, 0, t0);
        check(id1 != 0L && id2 != 0L && id1 != id2, "2 in-flight allowed");
        checkEq(0L, id3, "3rd in-flight per slot rejected");
        check(Mc264FrameReadback.shouldHideBlockOutline(), "HIDE_OUTLINE active while queued");

        byte[] out = new byte[64];
        // Pending poll returns 0.
        int rc = Mc264FrameReadback.handleSyncCapturePoll(pollReq(1, 0, id1, 0, 0), 24, out, out.length);
        checkEq(12, rc, "pending hdr len");
        checkEq(0L, ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).getLong(0), "pending status 0");

        // Wrong slot gets NOT_FOUND.
        Mc264FrameReadback.handleSyncCapturePoll(pollReq(2, 0, id1, 0, 0), 24, out, out.length);
        checkEq(ClientMediaCodec.CAPTURE_ERR_NOT_FOUND, ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).getLong(0), "cross-slot denied");

        // Complete id1 with 20-byte payload; probe does not consume; chunked read consumes on final chunk.
        byte[] payload = new byte[20];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i + 10);
        check(Mc264FrameReadback.completeForTest(id1, payload), "complete id1");
        check(!Mc264FrameReadback.shouldHideBlockOutline(), "HIDE_OUTLINE cleared once id1 no longer queued");

        rc = Mc264FrameReadback.handleSyncCapturePoll(pollReq(1, 0, id1, 0, 0), 24, out, out.length);
        checkEq(12, rc, "probe len");
        checkEq(20L, ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).getLong(0), "probe total 20");

        byte[] got = new byte[20];
        rc = Mc264FrameReadback.handleSyncCapturePoll(pollReq(1, 0, id1, 0, 12), 24, out, out.length);
        checkEq(24, rc, "chunk 1 len");
        System.arraycopy(out, 12, got, 0, 12);

        rc = Mc264FrameReadback.handleSyncCapturePoll(
            pollReq(1, ClientMediaCodec.CAPTURE_POLL_FLAG_CONSUME, id1, 12, 12), 24, out, out.length);
        checkEq(20, rc, "chunk 2 len");
        System.arraycopy(out, 12, got, 12, 8);
        check(Arrays.equals(payload, got), "chunked payload exact");

        // Subsequent poll returns NOT_FOUND (consumed).
        Mc264FrameReadback.handleSyncCapturePoll(pollReq(1, 0, id1, 0, 0), 24, out, out.length);
        checkEq(ClientMediaCodec.CAPTURE_ERR_NOT_FOUND, ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).getLong(0), "consumed");

        // clearSlot(1) cancels id2.
        Mc264FrameReadback.clearSlot(1);
        checkEq(0, Mc264FrameReadback.entryCount(), "clearSlot cancels remaining");

        // Rate limit: 16/sec allowed, 17th rejected, after 1s allowed again.
        for (int i = 0; i < 16; i++) {
            long rid = Mc264FrameReadback.enqueueRequest(4, 0, 16, 16, 0, t0);
            check(rid != 0L, "rate req " + i);
            Mc264FrameReadback.completeForTest(rid, new byte[8]);
            Mc264FrameReadback.handleSyncCapturePoll(
                pollReq(4, ClientMediaCodec.CAPTURE_POLL_FLAG_CONSUME, rid, 0, 8), 24, out, out.length);
        }
        checkEq(0L, Mc264FrameReadback.enqueueRequest(4, 0, 16, 16, 0, t0), "17th in 1s rate-limited");
        check(Mc264FrameReadback.enqueueRequest(4, 0, 16, 16, 0, t0 + 1_000_000_001L) != 0L, "allowed after 1s");
        Mc264FrameReadback.reset();
        checkEq(0, Mc264FrameReadback.entryCount(), "reset clears all");
    }

    private static void testLookSensitivityComposition() {
        Mc264FrameReadback.reset();
        checkEq(1.0f, Mc264FrameReadback.lookSensitivityScale(), "default 1.0");
        check(!Mc264FrameReadback.setLookSensitivity(1, 0.0f), "0.0 rejected");
        check(!Mc264FrameReadback.setLookSensitivity(1, 5.0f), "5.0 rejected");
        check(!Mc264FrameReadback.setLookSensitivity(1, Float.NaN), "NaN rejected");
        check(Mc264FrameReadback.setLookSensitivity(1, 0.5f), "slot 1 = 0.5");
        check(Mc264FrameReadback.setLookSensitivity(2, 0.5f), "slot 2 = 0.5");
        check(Math.abs(Mc264FrameReadback.lookSensitivityScale() - 0.25f) < 1e-6f, "composed 0.25");
        check(Mc264FrameReadback.setLookSensitivity(3, 0.01f), "slot 3 = 0.01");
        checkEq(0.01f, Mc264FrameReadback.lookSensitivityScale(), "clamped to min 0.01");
        Mc264FrameReadback.clearSlot(3);
        Mc264FrameReadback.clearSlot(1);
        check(Math.abs(Mc264FrameReadback.lookSensitivityScale() - 0.5f) < 1e-6f, "after clear 0.5");
        check(Mc264FrameReadback.setLookSensitivity(2, 1.0f), "1.0 clears slot 2");
        checkEq(1.0f, Mc264FrameReadback.lookSensitivityScale(), "restored 1.0");
    }

    private static void testMhp1GpuTexValidation() {
        byte[] buf = new byte[HudPhaseCodec.CMD_GPU_TEX_BYTES];
        buf[0] = (byte) HudPhaseCodec.CMD_GPU_TEX;
        buf[1] = (byte) HudPhaseCodec.GPU_TEX_FLAG_LINEAR;
        ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).putInt(4, HudPhaseCodec.CMD_GPU_TEX_BYTES);
        checkEq(1, HudPhaseCodec.validateStream(buf, buf.length, 1), "valid MHP1 CMD_GPU_TEX");
        buf[1] = 2;
        checkEq(-1, HudPhaseCodec.validateStream(buf, buf.length, 1), "bad flag rejected");
    }

    private static void testTooltipGpuTexValidation() {
        byte[] ok = new byte[HostQueryCodec.TT_CMD_BLIT_GPU_TEX_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(ok).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) HostQueryCodec.TT_CMD_BLIT_GPU_TEX)
            .put((byte) 0)
            .putShort((short) 0).putShort((short) 0)
            .putShort((short) 64).putShort((short) 64)
            .putInt(1)
            .putFloat(0.0f).putFloat(0.0f).putFloat(1.0f).putFloat(1.0f)
            .putInt(0xFFFF_FFFF);
        check(Mc264TooltipBridge.validateTooltipCmds(ok, 0, ok.length), "valid TT_CMD_BLIT_GPU_TEX");

        // Bad UV > 1.0 rejected.
        bb.putFloat(22, 1.5f);
        check(!Mc264TooltipBridge.validateTooltipCmds(ok, 0, ok.length), "uv > 1 rejected");
        bb.putFloat(22, 1.0f);

        // tex_id == 0 rejected.
        bb.putInt(10, 0);
        check(!Mc264TooltipBridge.validateTooltipCmds(ok, 0, ok.length), "tex_id 0 rejected");
        bb.putInt(10, 1);

        // Bad flag rejected.
        ok[1] = 2;
        check(!Mc264TooltipBridge.validateTooltipCmds(ok, 0, ok.length), "bad tt gpu tex flag rejected");
    }

    private static void testClientSessionGuards() {
        // Protected / consent screen gate: allows null, Title/Pause/Connect, and mod-owned MarrowScreen;
        // refuses built-in MarrowScreen and every non-hideable prompt/consent/warning/error screen.
        check(!Mc264ClientSession.isProtectedScreen((Screen) null, false), "null screen allowed");
        check(!Mc264ClientSession.isProtectedScreen(TitleScreen.class, false), "TitleScreen allowed");
        check(!Mc264ClientSession.isProtectedScreen(PauseScreen.class, false), "PauseScreen allowed");
        check(!Mc264ClientSession.isProtectedScreen(ConnectScreen.class, false), "ConnectScreen allowed for cancel");
        check(!Mc264ClientSession.isProtectedScreen(MarrowScreen.class, false), "mod MarrowScreen allowed");
        check(Mc264ClientSession.isProtectedScreen(MarrowScreen.class, true), "built-in MarrowScreen protected");
        for (Class<?> cls : List.of(
            MarrowPackConsentScreen.class,
            ConfirmScreen.class,
            ConfirmLinkScreen.class,
            PrivacyConfirmLinkScreen.class,
            PopupScreen.class,
            SafetyScreen.class,
            CodeOfConductScreen.class,
            AccessibilityOnboardingScreen.class,
            DiscardReportWarningScreen.class,
            ChatReportScreen.class,
            DisconnectedScreen.class,
            ErrorScreen.class,
            RealmsMainScreen.class,
            ProgressScreen.class
        )) {
            check(Mc264ClientSession.isProtectedScreen(cls, false), cls.getSimpleName() + " blocks client_session");
        }

        // Pure connect precondition matrix: every single disqualifying condition refuses.
        check(Mc264ClientSession.canConnectState(
            false, true, false, true, false, false, false, false, false, false, false, false), "connect clean state ok");
        check(!Mc264ClientSession.canConnectState(
            true, true, false, true, false, false, false, false, false, false, false, false), "demo refused");
        check(!Mc264ClientSession.canConnectState(
            false, false, false, true, false, false, false, false, false, false, false, false), "mp disabled refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, true, true, false, false, false, false, false, false, false, false), "name banned refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, false, false, false, false, false, false, false, false, false, false), "null options refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, false, true, true, false, false, false, false, false, false, false), "onboardAccessibility refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, false, true, false, true, false, false, false, false, false, false), "active level refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, false, true, false, false, true, false, false, false, false, false), "active connection refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, false, true, false, false, false, true, false, false, false, false), "singleplayer server refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, false, true, false, false, false, false, true, false, false, false), "local server refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, false, true, false, false, false, false, false, true, false, false), "current server refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, false, true, false, false, false, false, false, false, true, false), "overlay refused");
        check(!Mc264ClientSession.canConnectState(
            false, true, false, true, false, false, false, false, false, false, false, true), "connecting screen refused");

        // QUERY_MOD_LIST_JSON slot-active parser fails closed.
        byte[] mods = ("["
            + "{\"slot\":1,\"id\":\"ok\",\"enabled\":true,\"quarantined\":false},"
            + "{\"slot\":2,\"id\":\"off\",\"enabled\":false,\"quarantined\":false},"
            + "{\"slot\":3,\"id\":\"bad\",\"enabled\":true,\"quarantined\":true},"
            + "{\"slot\":4,\"id\":\"\",\"enabled\":true,\"quarantined\":false},"
            + "{\"slot\":5,\"id\":\"dup\",\"enabled\":true,\"quarantined\":false},"
            + "{\"slot\":5,\"id\":\"dup\",\"enabled\":true,\"quarantined\":true}"
            + "]").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        check(Mc264ClientSession.isSlotActiveInModListJson(mods, 1), "active slot allowed");
        check(!Mc264ClientSession.isSlotActiveInModListJson(mods, 2), "disabled slot refused");
        check(!Mc264ClientSession.isSlotActiveInModListJson(mods, 3), "quarantined slot refused");
        check(!Mc264ClientSession.isSlotActiveInModListJson(mods, 4), "empty-id slot refused");
        check(!Mc264ClientSession.isSlotActiveInModListJson(mods, 5), "duplicate quarantined slot refused");
        check(!Mc264ClientSession.isSlotActiveInModListJson(mods, 9), "unregistered slot refused");
        check(!Mc264ClientSession.isSlotActiveInModListJson(mods, -1), "negative slot refused");
        check(!Mc264ClientSession.isSlotActiveInModListJson(mods, ClientMediaCodec.MAX_MOD_SLOTS), "OOB slot refused");
        check(!Mc264ClientSession.isSlotActiveInModListJson(null, 1), "null json refused");
        check(!Mc264ClientSession.isSlotActiveInModListJson(new byte[0], 1), "empty json refused");
        check(!Mc264ClientSession.isSlotActiveInModListJson("{".getBytes(java.nio.charset.StandardCharsets.UTF_8), 1),
            "malformed json refused");

        // Single-pending-slot reservation, cancelSlot, and reset (uninstall/disconnect) invalidation.
        Mc264ClientSession.reset();
        check(!Mc264ClientSession.hasPending(), "initially empty");
        Object tok = new Object();
        Mc264ClientSession.PendingRequest r1 = Mc264ClientSession.reserve(
            2, com.marrow.hostcore.ScreenMetaCodec.SESSION_DISCONNECT, "", tok, null, null);
        check(r1 != null && Mc264ClientSession.hasPending(), "first request reserved");
        check(Mc264ClientSession.reserve(
            3, com.marrow.hostcore.ScreenMetaCodec.SESSION_QUIT, "", null, null, null) == null,
            "second request refused even when session token differs");
        Mc264ClientSession.cancelSlot(3);
        check(Mc264ClientSession.hasPending(), "cancelSlot ignores other slot");
        Mc264ClientSession.cancelSlot(2);
        check(!Mc264ClientSession.hasPending() && !Mc264ClientSession.claim(r1), "cancelSlot invalidates owner request");
        Mc264ClientSession.PendingRequest r2 = Mc264ClientSession.reserve(
            2, com.marrow.hostcore.ScreenMetaCodec.SESSION_QUIT, "", null, null, null);
        check(r2 != null, "can reserve after cancel");
        Mc264ClientSession.reset();
        check(!Mc264ClientSession.hasPending() && !Mc264ClientSession.claim(r2), "reset clears pending");
        Mc264ClientSession.PendingRequest r3 = Mc264ClientSession.reserve(
            2, com.marrow.hostcore.ScreenMetaCodec.SESSION_CONNECT, "localhost", null, null, null);
        check(Mc264ClientSession.claim(r3) && !Mc264ClientSession.claim(r3) && !Mc264ClientSession.hasPending(),
            "claim is single-use");
        Mc264ClientSession.reset();

        // Mc264ScreenHooks.<clinit> touches Identifier (netty-codec) and ServerAddress.<clinit> needs slf4j,
        // both absent on CI's 18-JAR compile-only CP; run those checks when the full runtime CP is present.
        boolean hasFullRuntime;
        try {
            ClassLoader cl = Mc264PillarNPr2Test.class.getClassLoader();
            Class.forName("org.slf4j.Logger", false, cl);
            Class.forName("io.netty.handler.codec.DecoderException", false, cl);
            hasFullRuntime = true;
        } catch (ClassNotFoundException ex) {
            hasFullRuntime = false;
        }
        if (hasFullRuntime) {
            Mc264ClientSession.PendingRequest r4 = Mc264ClientSession.reserve(
                2, com.marrow.hostcore.ScreenMetaCodec.SESSION_QUIT, "", null, null, null);
            Mc264ScreenHooks.reset();
            check(!Mc264ClientSession.hasPending() && !Mc264ClientSession.claim(r4),
                "Mc264ScreenHooks.reset clears pending");
            var a1 = Mc264ClientSession.parseValidAddress("play.example.com:25566");
            check(a1 != null && "play.example.com".equals(a1.getHost()) && a1.getPort() == 25566
                && a1.getProperties().isEmpty(), "valid host:port parsed");
            var a2 = Mc264ClientSession.parseValidAddress("[::1]:25565");
            check(a2 != null && a2.getPort() == 25565, "valid ipv6 parsed");
            for (String bad : List.of(
                "", " ", "user@example.com", "http://example.com", "example.com?a=b",
                "example.com/x", "example.com\\x", "example.com#f", "localhost:0",
                "localhost:65536", "localhost:abc", ":25565", "[]"
            )) {
                check(Mc264ClientSession.parseValidAddress(bad) == null, "parseValidAddress rejects " + bad);
            }
            net.minecraft.SharedConstants.tryDetectVersion();
            var sd = Mc264ClientSession.freshServerData("play.example.com");
            check(sd.type() == net.minecraft.client.multiplayer.ServerData.Type.OTHER, "fresh ServerData is OTHER");
            check(sd.getResourcePackStatus() == net.minecraft.client.multiplayer.ServerData.ServerPackStatus.PROMPT,
                "fresh ServerData uses PROMPT");
        }
        // #2283: own-world validation, ownership, symlink/junction, cooldown, and state-gate tests.
        try { testOwnWorldSecurity(); } catch (Exception ex) { throw new AssertionError(ex); }
    }

    private static void testOwnWorldSecurity() throws Exception {
        // 1. Name and seed validation.
        for (String ok : List.of("My World", "a", "arena_01-test", "COM0", "LPT0", "CONSOLE", "a".repeat(64))) {
            check(com.marrow.hostcore.ScreenMetaCodec.isValidOwnWorldName(ok), "valid own world name: " + ok);
            check(com.marrow.hostcore.ScreenMetaCodec.isValidClientSession(
                com.marrow.hostcore.ScreenMetaCodec.SESSION_OPEN_OWN_WORLD, ok), "session flat ok: " + ok);
        }
        for (String bad : List.of(
            "", " ", " lead", "trail ", "a".repeat(65), ".", "..", "../escape", "a/b", "a\\b",
            "a:b", "a.b", "a@1", "a\0b", "a\nb", "caf\u00E9",
            "CON", "con", "PrN", "AUX", "nul",
            "COM1", "com2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "lpt2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
        )) {
            check(!com.marrow.hostcore.ScreenMetaCodec.isValidOwnWorldName(bad), "reject own world name: " + bad);
        }
        for (String ok : List.of(
            "Land", "Land@0", "Land@42", "Land@-1",
            "Land@9223372036854775807", "Land@-9223372036854775808",
            "My World@12345"
        )) {
            check(com.marrow.hostcore.ScreenMetaCodec.isValidClientSession(
                com.marrow.hostcore.ScreenMetaCodec.SESSION_OPEN_OWN_TERRAIN, ok), "terrain ok: " + ok);
            check(com.marrow.hostcore.ScreenMetaCodec.isValidClientSession(
                com.marrow.hostcore.ScreenMetaCodec.SESSION_OPEN_OWN_LAND, ok), "land ok: " + ok);
        }
        for (String bad : List.of(
            "Land@", "Land@-", "Land@+1", "Land@abc", "Land@1@2", "Land@ 1",
            "Land@9223372036854775808", "Land@-9223372036854775809",
            "Land@00000000000000000001", "CON@1", " Land@1", "../x@1"
        )) {
            check(!com.marrow.hostcore.ScreenMetaCodec.isValidOwnTerrain(bad), "reject terrain: " + bad);
        }
        check(!com.marrow.hostcore.ScreenMetaCodec.isValidClientSession(6, "Land"), "reject unknown action 6");
        check(!com.marrow.hostcore.ScreenMetaCodec.isValidClientSession(
            com.marrow.hostcore.ScreenMetaCodec.SESSION_CONNECT, "bad host"), "connect still rejects spaces");

        // 2. Trusted mod_id extraction fails closed on conflicting duplicate slot entries.
        byte[] dupConflict = ("[{\"slot\":1,\"id\":\"alpha\",\"enabled\":true,\"quarantined\":false},"
            + "{\"slot\":1,\"id\":\"beta\",\"enabled\":true,\"quarantined\":false}]")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        check(Mc264ClientSession.activeModIdInModListJson(dupConflict, 1) == null, "conflicting dup slot refused");
        byte[] goodMod = "[{\"slot\":1,\"id\":\"my_mod\",\"enabled\":true,\"quarantined\":false}]"
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        check("my_mod".equals(Mc264ClientSession.activeModIdInModListJson(goodMod, 1)), "active mod id extracted");
        check(!Mc264ClientSession.isValidCanonicalModId("bad/id"), "reject slash in mod id");
        check(!Mc264ClientSession.isValidCanonicalModId("bad\nid"), "reject newline in mod id");
        check(!Mc264ClientSession.isValidCanonicalModId("bad id"), "reject space in mod id");

        // 3. State gate rejects active sessions, overlays, demo, onboarding, connecting, and remote packs.
        check(Mc264ClientSession.canOpenOwnWorldState(
            false, true, false, false, false, false, false, false, false, false, false), "clean title state allowed");
        check(!Mc264ClientSession.canOpenOwnWorldState(
            false, true, false, false, false, false, false, false, false, false, true), "remote pack refused");
        check(!Mc264ClientSession.canOpenOwnWorldState(
            true, true, false, false, false, false, false, false, false, false, false), "demo refused");
        check(!Mc264ClientSession.canOpenOwnWorldState(
            false, true, true, false, false, false, false, false, false, false, false), "onboarding refused");
        check(!Mc264ClientSession.canOpenOwnWorldState(
            false, true, false, true, false, false, false, false, false, false, false), "active level refused");
        check(!Mc264ClientSession.canOpenOwnWorldState(
            false, true, false, false, true, false, false, false, false, false, false), "active connection refused");
        check(!Mc264ClientSession.canOpenOwnWorldState(
            false, true, false, false, false, false, false, false, false, true, false), "connecting screen refused");

        // 4. Cooldown throttles rapid reopen and survives reset().
        Mc264ClientSession.resetCooldownForTest();
        check(Mc264ClientSession.tryAcquireOwnWorldCooldown(1_000_000_000L), "first open allowed");
        check(!Mc264ClientSession.tryAcquireOwnWorldCooldown(1_500_000_000L), "second open within cooldown refused");
        Mc264ClientSession.reset();
        check(!Mc264ClientSession.tryAcquireOwnWorldCooldown(2_000_000_000L), "cooldown survives reset()");
        check(Mc264ClientSession.tryAcquireOwnWorldCooldown(3_000_000_000L), "open after cooldown allowed");
        Mc264ClientSession.resetCooldownForTest();

        // 5. Ownership, collision skipping, 99-slot exhaustion, atomic claim, and symlink/junction rejection.
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("marrow-own-world-test-");
        java.nio.file.Path saves = root.resolve("saves");
        java.nio.file.Path outside = root.resolve("outside");
        java.nio.file.Files.createDirectories(saves);
        java.nio.file.Files.createDirectories(outside);
        java.nio.file.Files.writeString(outside.resolve(Mc264ClientSession.OWNER_FILE), "my_mod\n",
            java.nio.charset.StandardCharsets.UTF_8);
        try {
            // Player world (no marker) and other mod's world are skipped; never modified.
            java.nio.file.Path playerWorld = java.nio.file.Files.createDirectory(saves.resolve("Arena"));
            java.nio.file.Files.writeString(playerWorld.resolve("keep.txt"), "player");
            java.nio.file.Path otherWorld = Mc264ClientSession.claimNewOwnWorldFolder(saves, "Arena 2", "other_mod");
            check(otherWorld != null, "claim other_mod folder");
            check(Mc264ClientSession.claimNewOwnWorldFolder(saves, "Arena", "my_mod") == null, "never clobber existing folder");
            check(!Mc264ClientSession.isOwnedBy(saves, playerWorld, "my_mod"), "player world not owned");
            check(!Mc264ClientSession.isOwnedBy(saves, otherWorld, "my_mod"), "other mod world not owned");

            // Whitespace-padded and oversized markers are rejected.
            java.nio.file.Path padded = java.nio.file.Files.createDirectory(saves.resolve("Arena 3"));
            java.nio.file.Files.writeString(padded.resolve(Mc264ClientSession.OWNER_FILE), " my_mod \n");
            check(!Mc264ClientSession.isOwnedBy(saves, padded, "my_mod"), "padded marker rejected");
            java.nio.file.Path huge = java.nio.file.Files.createDirectory(saves.resolve("Arena 4"));
            java.nio.file.Files.writeString(huge.resolve(Mc264ClientSession.OWNER_FILE), "a".repeat(300));
            check(!Mc264ClientSession.isOwnedBy(saves, huge, "my_mod"), "oversized marker rejected");

            // Next free slot is Arena 5; claiming it allows reuse.
            var w1 = Mc264ClientSession.findOwnWorld(saves, "my_mod", "Arena");
            check(w1 != null && "Arena 5".equals(w1.levelId()) && !w1.exists(), "skips to Arena 5");
            java.nio.file.Path mine = Mc264ClientSession.claimNewOwnWorldFolder(saves, w1.levelId(), "my_mod");
            check(mine != null && Mc264ClientSession.isOwnedBy(saves, mine, "my_mod"), "claimed Arena 5 owned");
            var w2 = Mc264ClientSession.findOwnWorld(saves, "my_mod", "Arena");
            check(w2 != null && "Arena 5".equals(w2.levelId()) && w2.exists(), "reopens owned Arena 5");
            check("player".equals(java.nio.file.Files.readString(playerWorld.resolve("keep.txt"))), "player world untouched");

            // Path traversal rejected by claimNewOwnWorldFolder and findOwnWorld.
            check(Mc264ClientSession.findOwnWorld(saves, "my_mod", "../outside") == null, "find rejects traversal");
            check(Mc264ClientSession.claimNewOwnWorldFolder(saves, "../outside2", "my_mod") == null, "claim rejects traversal");
            check(Mc264ClientSession.findOwnWorld(saves, "my_mod", "CON") == null, "find rejects CON");

            // Symlink or Windows junction pointing at an owned directory outside saves must be rejected.
            java.nio.file.Path linkDir = saves.resolve("Linked");
            boolean linkCreated = false;
            try {
                java.nio.file.Files.createSymbolicLink(linkDir, outside);
                linkCreated = true;
            } catch (java.io.IOException | UnsupportedOperationException | SecurityException ignored) {
                if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
                    int rc = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", linkDir.toString(), outside.toString())
                        .redirectErrorStream(true).start().waitFor();
                    linkCreated = rc == 0;
                }
            }
            if (linkCreated) {
                check(!Mc264ClientSession.isSafeRealDirectory(saves, linkDir), "symlink/junction dir rejected");
                check(!Mc264ClientSession.isOwnedBy(saves, linkDir, "my_mod"), "symlink/junction not owned");
                var wl = Mc264ClientSession.findOwnWorld(saves, "my_mod", "Linked");
                check(wl != null && "Linked 2".equals(wl.levelId()) && !wl.exists(), "symlink/junction skipped");
                java.nio.file.Files.deleteIfExists(linkDir);
            }

            // Symlink marker file inside a real directory must be rejected when symlink creation is allowed.
            java.nio.file.Path symMarkerDir = java.nio.file.Files.createDirectory(saves.resolve("SymMarker"));
            java.nio.file.Path symMarker = symMarkerDir.resolve(Mc264ClientSession.OWNER_FILE);
            try {
                java.nio.file.Files.createSymbolicLink(symMarker, outside.resolve(Mc264ClientSession.OWNER_FILE));
                check(!Mc264ClientSession.isOwnedBy(saves, symMarkerDir, "my_mod"), "symlink marker rejected");
            } catch (java.io.IOException | UnsupportedOperationException | SecurityException ignored) {
                // Symlink privilege unavailable on this Windows host.
            }

            // All 99 candidates occupied by unowned directories -> fail closed (null).
            java.nio.file.Path fullSaves = java.nio.file.Files.createDirectory(root.resolve("full"));
            for (int i = 1; i <= 99; i++) {
                java.nio.file.Files.createDirectory(fullSaves.resolve(i == 1 ? "Busy" : "Busy " + i));
            }
            check(Mc264ClientSession.findOwnWorld(fullSaves, "my_mod", "Busy") == null, "99 taken fails closed");
        } finally {
            try (var walk = java.nio.file.Files.walk(root)) {
                for (java.nio.file.Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    java.nio.file.Files.deleteIfExists(p);
                }
            }
        }
    }

    private static byte[] encodeMhpFill(float x, float y, float w, float h, int rgba0, int rgba1, int flags) {
        byte[] buf = new byte[HudPhaseCodec.CMD_FILL_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.put(0, (byte) HudPhaseCodec.CMD_FILL);
        bb.put(1, (byte) flags);
        bb.putInt(4, HudPhaseCodec.CMD_FILL_BYTES);
        bb.putFloat(8, x);
        bb.putFloat(12, y);
        bb.putFloat(16, w);
        bb.putFloat(20, h);
        bb.putInt(24, rgba0);
        bb.putInt(28, rgba1);
        return buf;
    }

    private static void testReplayFillGradients() {
        record Call(boolean gradient, int x0, int y0, int x1, int y1, int argb0, int argb1, org.joml.Matrix3x2f pose) {}
        org.joml.Matrix3x2fStack stack = new org.joml.Matrix3x2fStack(8);
        java.util.List<Call> calls = new java.util.ArrayList<>();
        Mc264HudPhases.FillSink sink = new Mc264HudPhases.FillSink() {
            @Override public org.joml.Matrix3x2fStack pose() { return stack; }
            @Override public void fill(int x0, int y0, int x1, int y1, int argb) {
                calls.add(new Call(false, x0, y0, x1, y1, argb, argb, new org.joml.Matrix3x2f(stack)));
            }
            @Override public void fillGradient(int x0, int y0, int x1, int y1, int argb0, int argb1) {
                calls.add(new Call(true, x0, y0, x1, y1, argb0, argb1, new org.joml.Matrix3x2f(stack)));
            }
        };
        org.joml.Matrix3x2f identity = new org.joml.Matrix3x2f();
        int gradH = HudPhaseCodec.SURF_FLAG_GRAD_H;

        // 1. Opaque red fading out to transparent red (issue #1231): vertical and horizontal.
        byte[] fadeOutV = encodeMhpFill(10f, 20f, 100f, 40f, 0xFF0000CC, 0xFF000000, 0);
        checkEq(1, HudPhaseCodec.validateStream(fadeOutV, fadeOutV.length, 1), "fade-out V valid MHP1");
        Mc264HudPhases.replayFill(sink, fadeOutV, 0, 0);
        checkEq(1, calls.size(), "fade-out V emits 1 call");
        Call c = calls.get(0);
        check(c.gradient() && c.x0() == 10 && c.y0() == 20 && c.x1() == 110 && c.y1() == 60, "fade-out V rect");
        checkEq(0xCCFF0000, c.argb0(), "fade-out V argb0");
        checkEq(0x00FF0000, c.argb1(), "fade-out V argb1 keeps RGB with alpha 0");

        calls.clear();
        byte[] fadeOutH = encodeMhpFill(10f, 20f, 100f, 40f, 0xFF0000CC, 0xFF000000, gradH);
        Mc264HudPhases.replayFill(sink, fadeOutH, 0, gradH);
        checkEq(1, calls.size(), "fade-out H emits 1 call");
        c = calls.get(0);
        check(c.gradient() && c.x0() == 0 && c.y0() == 0 && c.x1() == 1 && c.y1() == 1, "fade-out H unit quad");
        checkEq(0xCCFF0000, c.argb0(), "fade-out H argb0");
        checkEq(0x00FF0000, c.argb1(), "fade-out H argb1");
        check(stack.equals(identity, 1e-6f), "fade-out H restores pose stack");
        // Verify ColoredRectangleRenderState's col1 edge (y=0) maps to left (x=10) and col2 edge (y=1) to right (x=110).
        org.joml.Vector2f p = new org.joml.Vector2f();
        c.pose().transformPosition(0f, 0f, p);
        check(Math.abs(p.x - 10f) < 1e-3f && Math.abs(p.y - 60f) < 1e-3f, "grad H (0,0) -> bottom-left");
        c.pose().transformPosition(1f, 0f, p);
        check(Math.abs(p.x - 10f) < 1e-3f && Math.abs(p.y - 20f) < 1e-3f, "grad H (1,0) -> top-left");
        c.pose().transformPosition(0f, 1f, p);
        check(Math.abs(p.x - 110f) < 1e-3f && Math.abs(p.y - 60f) < 1e-3f, "grad H (0,1) -> bottom-right");
        c.pose().transformPosition(1f, 1f, p);
        check(Math.abs(p.x - 110f) < 1e-3f && Math.abs(p.y - 20f) < 1e-3f, "grad H (1,1) -> top-right");
        check(c.pose().determinant() > 0f, "grad H preserves positive winding");

        // 2. Transparent red fading in to opaque red: vertical (fractional coords) and horizontal.
        calls.clear();
        Mc264HudPhases.replayFill(sink, encodeMhpFill(1.5f, 2.5f, 50f, 20f, 0xFF000000, 0xFF0000CC, 0), 0, 0);
        checkEq(1, calls.size(), "fade-in V emits 1 call");
        c = calls.get(0);
        check(c.gradient() && c.argb0() == 0x00FF0000 && c.argb1() == 0xCCFF0000, "fade-in V colors");
        check(stack.equals(identity, 1e-6f), "fade-in V fractional restores pose stack");

        calls.clear();
        Mc264HudPhases.replayFill(sink, encodeMhpFill(0f, 0f, 50f, 20f, 0xFF000000, 0xFF0000CC, gradH), 0, gradH);
        checkEq(1, calls.size(), "fade-in H emits 1 call");
        check(calls.get(0).gradient() && calls.get(0).argb0() == 0x00FF0000 && calls.get(0).argb1() == 0xCCFF0000,
            "fade-in H colors");

        // 3. Near-black transparent end color (0x00000100) and transparent-black start (0x00000000 -> 0x000000FF).
        calls.clear();
        Mc264HudPhases.replayFill(sink, encodeMhpFill(0f, 0f, 10f, 10f, 0x000000CC, 0x00000100, 0), 0, 0);
        check(calls.size() == 1 && calls.get(0).gradient() && calls.get(0).argb1() == 0x00000001,
            "fade to 0x00000100 is a gradient");
        calls.clear();
        Mc264HudPhases.replayFill(sink, encodeMhpFill(0f, 0f, 10f, 10f, 0x00000000, 0x000000FF, 0), 0, 0);
        check(calls.size() == 1 && calls.get(0).gradient()
            && calls.get(0).argb0() == 0x00000000 && calls.get(0).argb1() == 0xFF000000,
            "0x00000000 -> 0x000000FF is a gradient");

        // 4. rgba1 == 0x00000000 means "no gradient" (solid rgba0), matching packages/engine/ui/lib.blood.
        for (int fl : new int[] { 0, gradH }) {
            calls.clear();
            Mc264HudPhases.replayFill(sink, encodeMhpFill(0f, 0f, 10f, 10f, 0xFF0000CC, 0x00000000, fl), 0, fl);
            check(calls.size() == 1 && !calls.get(0).gradient() && calls.get(0).argb0() == 0xCCFF0000,
                "rgba1 == 0 is solid (flags=" + fl + ")");
        }

        // 5. rgba1 == rgba0 is solid.
        for (int fl : new int[] { 0, gradH }) {
            calls.clear();
            Mc264HudPhases.replayFill(sink, encodeMhpFill(0f, 0f, 10f, 10f, 0xFF0000CC, 0xFF0000CC, fl), 0, fl);
            check(calls.size() == 1 && !calls.get(0).gradient() && calls.get(0).argb0() == 0xCCFF0000,
                "rgba1 == rgba0 is solid (flags=" + fl + ")");
        }

        // 6. Both stops transparent (including distinct RGB with alpha 0) are skipped.
        for (int[] pair : new int[][] {
            { 0x00000000, 0x00000000 },
            { 0xFF000000, 0x00000000 },
            { 0xFF000000, 0xFF000000 },
            { 0xFF000000, 0x00FF0000 },
        }) {
            calls.clear();
            Mc264HudPhases.replayFill(sink, encodeMhpFill(0f, 0f, 10f, 10f, pair[0], pair[1], 0), 0, 0);
            Mc264HudPhases.replayFill(sink, encodeMhpFill(0f, 0f, 10f, 10f, pair[0], pair[1], gradH), 0, gradH);
            checkEq(0, calls.size(), "both-transparent skipped: " + Integer.toHexString(pair[0]) + " -> " + Integer.toHexString(pair[1]));
        }
    }

    private static void testCrosshairOffsetBlit() {
        Mc264HudPhases.blitCrosshairSprite(null, null, null, 312, 172, 15, 15);

        org.joml.Matrix3x2fStack stack = new org.joml.Matrix3x2fStack(8);
        org.joml.Matrix3x2f identity = new org.joml.Matrix3x2f();
        int[] poseCalls = new int[1];
        int[] blitCalls = new int[1];
        boolean[] throwOnBlit = new boolean[1];
        org.joml.Matrix3x2f captured = new org.joml.Matrix3x2f();
        int[] rect = new int[4];
        Mc264HudPhases.CrosshairBlitSink sink = new Mc264HudPhases.CrosshairBlitSink() {
            @Override public org.joml.Matrix3x2fStack pose() {
                poseCalls[0]++;
                return stack;
            }
            @Override public void blitSprite(
                net.minecraft.client.gui.GuiPipeline pipeline,
                net.minecraft.resources.Identifier sprite,
                int x, int y, int width, int height
            ) {
                blitCalls[0]++;
                captured.set(stack);
                rect[0] = x; rect[1] = y; rect[2] = width; rect[3] = height;
                if (throwOnBlit[0]) {
                    throw new IllegalStateException("boom");
                }
            }
        };

        Mc264HudPhases.blitCrosshairWithOffset(sink, 0L, null, null, 312, 172, 15, 15);
        long rawNegZeroNan = (Float.floatToRawIntBits(-0.0f) & 0xFFFF_FFFFL)
            | ((long) Float.floatToRawIntBits(Float.NaN) << 32);
        Mc264HudPhases.blitCrosshairWithOffset(sink, rawNegZeroNan, null, null, 312, 172, 15, 15);
        checkEq(0, poseCalls[0], "zero/NaN crosshair offset skips pose()");
        checkEq(2, blitCalls[0], "zero/NaN crosshair offset still blits");

        long pk = HudPhaseCodec.packCrosshairOffset(0.5f, -0.25f);
        Mc264HudPhases.blitCrosshairWithOffset(sink, pk, null, null, 312, 172, 15, 15);
        checkEq(1, poseCalls[0], "fractional offset uses pose()");
        checkEq(3, blitCalls[0], "fractional offset blits once");
        check(rect[0] == 312 && rect[1] == 172 && rect[2] == 15 && rect[3] == 15, "crosshair rect preserved");
        org.joml.Vector2f p = new org.joml.Vector2f();
        captured.transformPosition(312f, 172f, p);
        check(Math.abs(p.x - 312.5f) < 1e-5f && Math.abs(p.y - 171.75f) < 1e-5f, "fractional translate applied");
        check(stack.equals(identity, 1e-6f), "pose restored after blit");

        long rawHuge = (Float.floatToRawIntBits(9999.0f) & 0xFFFF_FFFFL)
            | ((long) Float.floatToRawIntBits(-9999.0f) << 32);
        throwOnBlit[0] = true;
        boolean caught = false;
        try {
            Mc264HudPhases.blitCrosshairWithOffset(sink, rawHuge, null, null, 0, 0, 15, 15);
        } catch (IllegalStateException expected) {
            caught = true;
        }
        check(caught, "blit exception propagates");
        captured.transformPosition(0f, 0f, p);
        check(p.x == 2048.0f && p.y == -2048.0f, "oversized offset clamped before translate");
        check(stack.equals(identity, 1e-6f), "pose restored on exception");
    }

    private static void testHealthHeightArmorTop() {
        // 1-row vanilla (20 max HP): heartRows=1, rowHeight=11 -> healthTop - 10.
        checkEq(190, Mc264HudPhases.resolveArmorTop(200, 1, 11, 0), "1-row vanilla unset");
        checkEq(190, Mc264HudPhases.resolveArmorTop(200, 1, 11, -5), "negative treated as unset");
        checkEq(0, Mc264HudPhases.armorShiftY(200, 1, 11, 10), "1-row height=10 is zero shift");
        // 5-row vanilla (100 max HP, #1365): heartRows=5, rowHeight=7 -> healthTop - 38.
        checkEq(162, Mc264HudPhases.resolveArmorTop(200, 5, 7, 0), "5-row vanilla unset");
        checkEq(190, Mc264HudPhases.resolveArmorTop(200, 5, 7, 10), "5-row height=10 -> healthTop - 10");
        checkEq(28, Mc264HudPhases.armorShiftY(200, 5, 7, 10), "5-row height=10 shifts down +28");
        // Taller custom bar (2 rows = 20 px) on 1-row vanilla shifts up -10.
        checkEq(180, Mc264HudPhases.resolveArmorTop(200, 1, 11, 20), "1-row height=20 -> healthTop - 20");
        checkEq(-10, Mc264HudPhases.armorShiftY(200, 1, 11, 20), "1-row height=20 shifts up -10");
        // Oversized height clamps to INSET_MAX_PX (2048).
        checkEq(200 - HudPhaseCodec.INSET_MAX_PX,
            Mc264HudPhases.resolveArmorTop(200, 1, 11, 9999), "height clamped to INSET_MAX_PX");
        // No-op / null-safe exit and tail when no adapter is active.
        Mc264HudPhases.onArmorExit(null);
        Mc264HudPhases.onArmorTail(null, null, 200, 5, 7, 100);
        checkEq(HudPhaseCodec.MHC1_INSET_HEALTH_HEIGHT_OFF,
            HudPhaseCodec.mhc1InsetOffset(HudPhaseCodec.INSET_HEALTH_HEIGHT),
            "INSET_HEALTH_HEIGHT maps to offset 160");
        checkEq(HudPhaseCodec.MHC1_INSET_CHAT_OFF,
            HudPhaseCodec.mhc1InsetOffset(HudPhaseCodec.INSET_CHAT),
            "INSET_CHAT maps to offset 164");

        // #1511: Ui.capture_mouse() world-input suppression predicate.
        check(Mc264Adapter.shouldSuppressMouseForUiCapture(true, false, false, false, false),
            "i1511: suppresses press/scroll when ungrabbed with no screen/overlay");
        check(!Mc264Adapter.shouldSuppressMouseForUiCapture(false, false, false, false, false),
            "i1511: idle false never suppresses");
        check(!Mc264Adapter.shouldSuppressMouseForUiCapture(true, true, false, false, false),
            "i1511: release always passes through");
        check(!Mc264Adapter.shouldSuppressMouseForUiCapture(true, false, true, false, false),
            "i1511: open vanilla/pause screen is never blocked");
        check(!Mc264Adapter.shouldSuppressMouseForUiCapture(true, false, false, true, false),
            "i1511: grabbed in-world cursor is never blocked");
        check(!Mc264Adapter.shouldSuppressMouseForUiCapture(true, false, false, false, true),
            "i1511: active overlay is never blocked");

        // HUD_INSET_CHAT (#1403): zero-alloc no-op when 0, pre-scale GUI-px shift, and inverse mouse alignment.
        org.joml.Matrix3x2f pose = new org.joml.Matrix3x2f();
        int[] updateCalls = new int[1];
        net.minecraft.client.gui.components.ChatComponent.ChatGraphicsAccess access =
            new net.minecraft.client.gui.components.ChatComponent.ChatGraphicsAccess() {
                @Override
                public void updatePose(java.util.function.Consumer<org.joml.Matrix3x2f> updater) {
                    updateCalls[0]++;
                    updater.accept(pose);
                }
                @Override public void fill(int x0, int y0, int x1, int y1, int color) {}
                @Override public boolean handleMessage(int y, float alpha, net.minecraft.util.FormattedCharSequence text) { return false; }
                @Override public void handleTag(int x0, int y0, int x1, int y1, float alpha, net.minecraft.client.multiplayer.chat.GuiMessageTag tag) {}
                @Override public void handleTagIcon(int x, int y, boolean hovered, net.minecraft.client.multiplayer.chat.GuiMessageTag tag, net.minecraft.client.multiplayer.chat.GuiMessageTag.Icon icon) {}
            };
        Mc264HudPhases.onChatBeforeUpdatePose(null);
        Mc264HudPhases.onChatBeforeUpdatePose(access);
        Mc264HudPhases.applyChatInset(access, 0);
        checkEq(0, updateCalls[0], "chat inset 0 / no adapter is a no-op");

        // Positive (+10) shifts UP by 10 logical GUI px even at chatScale = 0.5; inverse shifts mouseY by +10.
        pose.identity();
        Mc264HudPhases.applyChatInset(access, 10);
        pose.scale(0.5f, 0.5f).translate(4.0f, 0.0f);
        org.joml.Vector2f pt = pose.transformPosition(0.0f, 200.0f, new org.joml.Vector2f());
        check(Math.abs(pt.x - 2.0f) < 1e-4f && Math.abs(pt.y - 90.0f) < 1e-4f,
            "chat inset +10 moves (0,200) at 0.5x to (2,90), got " + pt);
        org.joml.Vector2f inv = pose.invert(new org.joml.Matrix3x2f()).transformPosition(2.0f, 90.0f, new org.joml.Vector2f());
        check(Math.abs(inv.x) < 1e-4f && Math.abs(inv.y - 200.0f) < 1e-4f,
            "chat inset +10 inverse maps (2,90) back to (0,200), got " + inv);

        // Negative (-7) shifts DOWN by 7 logical GUI px (Chat Animation slide-in).
        pose.identity();
        Mc264HudPhases.applyChatInset(access, -7);
        pose.scale(1.0f, 1.0f).translate(4.0f, 0.0f);
        pt = pose.transformPosition(0.0f, 200.0f, new org.joml.Vector2f());
        check(Math.abs(pt.x - 4.0f) < 1e-4f && Math.abs(pt.y - 207.0f) < 1e-4f,
            "chat inset -7 moves (0,200) to (4,207), got " + pt);
        inv = pose.invert(new org.joml.Matrix3x2f()).transformPosition(4.0f, 207.0f, new org.joml.Vector2f());
        check(Math.abs(inv.x) < 1e-4f && Math.abs(inv.y - 200.0f) < 1e-4f,
            "chat inset -7 inverse maps (4,207) back to (0,200), got " + inv);

        // Clamped to [-2048, +2048].
        pose.identity();
        Mc264HudPhases.applyChatInset(access, -9999);
        check(Math.abs(pose.m21() - 2048.0f) < 1e-4f, "chat inset -9999 clamped to +2048 translate Y");
        pose.identity();
        Mc264HudPhases.applyChatInset(access, 9999);
        check(Math.abs(pose.m21() + 2048.0f) < 1e-4f, "chat inset +9999 clamped to -2048 translate Y");
    }

    private static byte[] encodeMhpSprite(
        float sx, float sy, float sw, float sh,
        float dx, float dy, float dw, float dh,
        int tintRgba, int transform
    ) {
        byte[] buf = new byte[HudPhaseCodec.CMD_SPRITE_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.put(0, (byte) HudPhaseCodec.CMD_SPRITE);
        bb.put(1, (byte) transform);
        bb.putInt(4, HudPhaseCodec.CMD_SPRITE_BYTES);
        bb.putLong(8, 0x1234L);
        bb.putFloat(16, sx);
        bb.putFloat(20, sy);
        bb.putFloat(24, sw);
        bb.putFloat(28, sh);
        bb.putFloat(32, dx);
        bb.putFloat(36, dy);
        bb.putFloat(40, dw);
        bb.putFloat(44, dh);
        bb.putInt(48, tintRgba);
        return buf;
    }

    private static void testReplaySpriteBlendInvert() {
        // Verify 26.4.1 GuiPipeline.CROSSHAIR is textured and uses BlendFunction.INVERT.
        var cv = net.minecraft.client.renderer.pipeline.variant.GuiRenderPipelineVariant.CROSSHAIR;
        check(cv.isTextured(), "CROSSHAIR variant is textured");
        check(cv.colorTargetState().blendFunction().equals(
                java.util.Optional.of(com.mojang.renderpearl.api.pipeline.BlendFunction.INVERT)),
            "CROSSHAIR variant uses BlendFunction.INVERT");
        check(net.minecraft.client.gui.GuiPipeline.CROSSHAIR != net.minecraft.client.gui.GuiPipeline.TEXTURED,
            "CROSSHAIR != TEXTURED");
        check(net.minecraft.client.gui.GuiPipeline.CROSSHAIR != net.minecraft.client.gui.GuiPipeline.INVERT,
            "CROSSHAIR != untextured INVERT");

        record BlitCall(
            net.minecraft.client.gui.GuiPipeline pipeline,
            int x, int y, float u, float v, int w, int h, int uw, int vh, int tw, int th, int argb,
            org.joml.Matrix3x2f pose
        ) {}
        org.joml.Matrix3x2fStack stack = new org.joml.Matrix3x2fStack(8);
        org.joml.Matrix3x2f identity = new org.joml.Matrix3x2f();
        java.util.List<BlitCall> calls = new java.util.ArrayList<>();
        Mc264HudPhases.SpriteReplaySink sink = new Mc264HudPhases.SpriteReplaySink() {
            @Override public org.joml.Matrix3x2fStack pose() { return stack; }
            @Override public void blit(
                net.minecraft.client.gui.GuiPipeline pipeline,
                net.minecraft.resources.Identifier textureId,
                int x, int y, float u, float v, int w, int h, int uw, int vh, int tw, int th, int argb
            ) {
                calls.add(new BlitCall(pipeline, x, y, u, v, w, h, uw, vh, tw, th, argb, new org.joml.Matrix3x2f(stack)));
            }
        };
        Mc264HudPhases.SpriteRef ref = new Mc264HudPhases.SpriteRef(null, 16, 16);
        int inv = HudPhaseCodec.SPRITE_BLEND_INVERT;

        // 1. Default sprite uses GuiPipeline.TEXTURED and respects tint (including alpha-0 skip).
        byte[] norm = encodeMhpSprite(0f, 0f, 16f, 16f, 10f, 20f, 16f, 16f, 0xFF000080, 0);
        checkEq(1, HudPhaseCodec.validateStream(norm, norm.length, 1), "normal sprite valid");
        Mc264HudPhases.replaySprite(sink, ref, norm, 0, 0);
        checkEq(1, calls.size(), "normal sprite emits 1 blit");
        check(calls.get(0).pipeline() == net.minecraft.client.gui.GuiPipeline.TEXTURED, "normal uses TEXTURED");
        checkEq(0x80FF0000, calls.get(0).argb(), "normal preserves tint");

        calls.clear();
        byte[] normZero = encodeMhpSprite(0f, 0f, 16f, 16f, 10f, 20f, 16f, 16f, 0xFF000000, 0);
        Mc264HudPhases.replaySprite(sink, ref, normZero, 0, 0);
        checkEq(0, calls.size(), "normal alpha-0 skipped");

        // 2. SPRITE_BLEND_INVERT uses GuiPipeline.CROSSHAIR and ignores tint (always -1 / 0xFFFFFFFF), even when tint == 0.
        for (int tint : new int[] { 0xFFFFFFFF, 0xFF000080, 0x00000000 }) {
            calls.clear();
            byte[] b = encodeMhpSprite(0f, 0f, 16f, 16f, 10f, 20f, 16f, 16f, tint, inv);
            checkEq(1, HudPhaseCodec.validateStream(b, b.length, 1), "invert sprite valid");
            Mc264HudPhases.replaySprite(sink, ref, b, 0, inv);
            checkEq(1, calls.size(), "invert sprite emits 1 blit (tint=" + Integer.toHexString(tint) + ")");
            check(calls.get(0).pipeline() == net.minecraft.client.gui.GuiPipeline.CROSSHAIR, "invert uses CROSSHAIR");
            checkEq(-1, calls.get(0).argb(), "invert forces argb -1");
            check(calls.get(0).x() == 10 && calls.get(0).y() == 20 && calls.get(0).w() == 16 && calls.get(0).h() == 16,
                "invert exact rect");
        }

        // 3. Composes cleanly with rotation, flips, and fractional destination (rotated/scaled branch).
        calls.clear();
        int xf = inv | 1 | HudPhaseCodec.SPRITE_FLIP_X | HudPhaseCodec.SPRITE_FLIP_Y; // 90 CW + flip X/Y + invert
        byte[] rot = encodeMhpSprite(0f, 0f, 16f, 4f, 10.5f, 20.5f, 8f, 32f, 0x11223344, xf);
        checkEq(1, HudPhaseCodec.validateStream(rot, rot.length, 1), "invert+rot+flip valid");
        Mc264HudPhases.replaySprite(sink, ref, rot, 0, xf);
        checkEq(1, calls.size(), "invert+rot+flip emits 1 blit");
        BlitCall rc = calls.get(0);
        check(rc.pipeline() == net.minecraft.client.gui.GuiPipeline.CROSSHAIR, "rotated invert uses CROSSHAIR");
        checkEq(-1, rc.argb(), "rotated invert forces argb -1");
        check(rc.u() == 16f && rc.uw() == -16 && rc.v() == 4f && rc.vh() == -4, "flips preserved with invert");
        check(rc.w() == 32 && rc.h() == 8 && rc.pose().determinant() > 0f, "90 CW dims and winding preserved");
        check(stack.equals(identity, 1e-6f), "pose restored after rotated invert");

        // 4. Reserved bit 0x20 is rejected fail-closed.
        calls.clear();
        byte[] bad = encodeMhpSprite(0f, 0f, 16f, 16f, 0f, 0f, 16f, 16f, 0xFFFFFFFF, 0x20);
        checkEq(-1, HudPhaseCodec.validateStream(bad, bad.length, 1), "0x20 rejected by validateStream");
        Mc264HudPhases.replaySprite(sink, ref, bad, 0, 0x20);
        checkEq(0, calls.size(), "0x20 rejected by replaySprite");
    }
    private static byte[] encodeShowToastSync(int ownerSlot, long id, int flags, byte[] title, byte[] body) {
        byte[] buf = new byte[ClientMediaCodec.SHOW_TOAST_REQ_HDR_BYTES + title.length + body.length];
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.putInt(ownerSlot);
        bb.putLong(id);
        bb.putInt(flags);
        bb.putShort((short) title.length);
        bb.putShort((short) body.length);
        bb.put(title);
        bb.put(body);
        return buf;
    }

    private static void testShowToastGuardsLruAndRateLimit() {
        Mc264ClientVoices.resetToasts();
        try {
            // 1. Constants and sync-op framing/validation guards (no Minecraft instance needed).
            checkEq(616, ClientMediaCodec.SYNC_OP_SHOW_TOAST, "SYNC_OP_SHOW_TOAST == 616");
            checkEq(20, ClientMediaCodec.SHOW_TOAST_REQ_HDR_BYTES, "SHOW_TOAST_REQ_HDR_BYTES == 20");
            checkEq(0, ClientMediaCodec.TOAST_FLAG_NONE, "TOAST_FLAG_NONE == 0");
            checkEq(1, ClientMediaCodec.TOAST_FLAG_JSON, "TOAST_FLAG_JSON == 1");
            checkEq(1, ClientMediaCodec.TOAST_FLAGS_MASK, "TOAST_FLAGS_MASK == 1");
            checkEq(256, ClientMediaCodec.toastTitleMaxBytes(0), "plain title max 256");
            checkEq(1024, ClientMediaCodec.toastTitleMaxBytes(1), "json title max 1024");
            checkEq(512, ClientMediaCodec.toastBodyMaxBytes(0), "plain body max 512");
            checkEq(2048, ClientMediaCodec.toastBodyMaxBytes(1), "json body max 2048");

            byte[] out = new byte[1];
            byte[] hi = "Hi".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] empty = new byte[0];
            byte[] okReq = encodeShowToastSync(0, 7L, 0, hi, empty);
            checkEq(-1, Mc264ClientVoices.handleSyncCall(null, 616, okReq, okReq.length, out, 1),
                "null adapter rejected for 616");
            checkEq(-1, Mc264ClientVoices.syncShowToast(null, null, null, 20, out, 1), "null in");
            checkEq(-1, Mc264ClientVoices.syncShowToast(null, null, okReq, 19, out, 1), "short in");
            checkEq(-1, Mc264ClientVoices.syncShowToast(null, null, okReq, okReq.length, out, 0), "zero outCap");
            checkEq(-1, Mc264ClientVoices.syncShowToast(null, null, okReq, okReq.length - 1, out, 1), "len mismatch");
            byte[] badSlot = encodeShowToastSync(1024, 7L, 0, hi, empty);
            checkEq(-1, Mc264ClientVoices.syncShowToast(null, null, badSlot, badSlot.length, out, 1), "slot >= 1024");
            byte[] negSlot = encodeShowToastSync(-1, 7L, 0, hi, empty);
            checkEq(-1, Mc264ClientVoices.syncShowToast(null, null, negSlot, negSlot.length, out, 1), "slot < 0");
            byte[] badFlags = encodeShowToastSync(0, 7L, 2, hi, empty);
            checkEq(-1, Mc264ClientVoices.syncShowToast(null, null, badFlags, badFlags.length, out, 1), "unknown flag 0x2");
            out[0] = 1;
            checkEq(1, Mc264ClientVoices.syncShowToast(null, null, okReq, okReq.length, out, 1), "null mc returns 1");
            checkEq((byte) 0, out[0], "null mc returns false");

            // 2. Strict UTF-8, NUL, empty, and byte-limit checks.
            check(Mc264ClientVoices.decodeStrictToastUtf8(empty, 0, 0, false, 256) == null, "empty title rejected");
            checkEq("", Mc264ClientVoices.decodeStrictToastUtf8(empty, 0, 0, true, 512), "empty body allowed");
            byte[] t256 = "a".repeat(256).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] t257 = "a".repeat(257).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            check(Mc264ClientVoices.decodeStrictToastUtf8(t256, 0, 256, false, 256) != null, "256 B title ok");
            check(Mc264ClientVoices.decodeStrictToastUtf8(t257, 0, 257, false, 256) == null, "257 B title rejected");
            byte[] nul = new byte[] { 'a', 0, 'b' };
            check(Mc264ClientVoices.decodeStrictToastUtf8(nul, 0, 3, false, 256) == null, "NUL rejected");
            byte[] badUtf8 = new byte[] { (byte) 0xC3, (byte) 0x28 };
            check(Mc264ClientVoices.decodeStrictToastUtf8(badUtf8, 0, 2, false, 256) == null, "invalid UTF-8 rejected");
            byte[] overlong = new byte[] { (byte) 0xC0, (byte) 0xAF };
            check(Mc264ClientVoices.decodeStrictToastUtf8(overlong, 0, 2, false, 256) == null, "overlong UTF-8 rejected");
            byte[] goodUtf8 = new byte[] { (byte) 0xE2, (byte) 0x9C, (byte) 0x93 };
            check(Mc264ClientVoices.decodeStrictToastUtf8(goodUtf8, 0, 3, false, 256) != null, "valid 3-byte UTF-8 ok");

            // 3. Per-(ownerSlot, id) scoping, distinct from all 12 vanilla SystemToastId constants.
            java.util.Set<net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId> active =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            java.util.List<net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId> seen =
                new java.util.ArrayList<>();
            int[] updates = new int[1];
            Mc264ClientVoices.ToastSink sink = new Mc264ClientVoices.ToastSink() {
                @Override
                public boolean isPresent(net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId token) {
                    return active.contains(token);
                }

                @Override
                public void addOrUpdate(
                    net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId token,
                    net.minecraft.network.chat.Component title,
                    net.minecraft.network.chat.Component body
                ) {
                    if (!active.add(token)) {
                        updates[0]++;
                    }
                    seen.add(token);
                }

                @Override
                public void forceHide(net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId token) {
                    active.remove(token);
                }
            };

            long t0 = 10_000_000_000L;
            check(Mc264ClientVoices.submitToast(1, 42L, null, null, t0, sink), "slot 1 id 42 added");
            check(Mc264ClientVoices.submitToast(2, 42L, null, null, t0, sink), "slot 2 id 42 added");
            var tok1 = Mc264ClientVoices.peekToastId(1, 42L);
            var tok2 = Mc264ClientVoices.peekToastId(2, 42L);
            check(tok1 != null && tok2 != null && tok1 != tok2, "same id in different slots gets distinct tokens");
            var vanilla = List.of(
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.NARRATOR_TOGGLE,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.WORLD_BACKUP,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.PACK_LOAD_FAILURE,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.WORLD_ACCESS_FAILURE,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.PACK_COPY_FAILURE,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.FILE_DROP_FAILURE,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.LOW_DISK_SPACE,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.CHUNK_LOAD_FAILURE,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.CHUNK_SAVE_FAILURE,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.UNSECURE_SERVER_WARNING,
                net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.FRIEND_SYSTEM_NOTIFICATION
            );
            for (var v : vanilla) {
                check(tok1 != v && !tok1.equals(v), "mod token distinct from vanilla SystemToastId");
            }

            // 4. Rolling 8/sec rate limit; updates on already-present (ownerSlot, id) bypass it.
            for (int i = 0; i < 6; i++) {
                check(Mc264ClientVoices.submitToast(1, 100L + i, null, null, t0 + i, sink), "add #" + (3 + i));
            }
            checkEq(8, active.size(), "8 active after first burst");
            check(!Mc264ClientVoices.submitToast(1, 999L, null, null, t0 + 100, sink), "9th new toast in 1s rejected");
            check(Mc264ClientVoices.peekToastId(1, 999L) == null, "rate-limited toast does not enter LRU");
            check(Mc264ClientVoices.submitToast(1, 42L, null, null, t0 + 100, sink), "update bypasses 8/s limit");
            checkEq(1, updates[0], "update reused existing active token");
            check(seen.get(seen.size() - 1) == tok1, "update passed same SystemToastId");

            // 5. 16 active/queued cap across a second window; updates still bypass; 17th rejected.
            long t1 = t0 + ClientMediaCodec.TOAST_RATE_WINDOW_NS + 10;
            for (int i = 0; i < 8; i++) {
                check(Mc264ClientVoices.submitToast(1, 200L + i, null, null, t1 + i, sink), "second burst #" + i);
            }
            checkEq(16, active.size(), "16 active at queue cap");
            long t2 = t1 + ClientMediaCodec.TOAST_RATE_WINDOW_NS + 10;
            check(!Mc264ClientVoices.submitToast(1, 300L, null, null, t2, sink), "17th active toast rejected");
            check(Mc264ClientVoices.submitToast(2, 42L, null, null, t2, sink), "update bypasses 16 queued cap");
            checkEq(2, updates[0], "second update counted");

            // 6. Bounded 64-entry LRU evicts eldest inactive entry and never evicts a still-active toast.
            active.clear();
            active.add(tok1); // keep (1, 42) active while churning 70 inactive IDs
            long ts = t2 + ClientMediaCodec.TOAST_RATE_WINDOW_NS;
            for (int i = 0; i < 70; i++) {
                ts += ClientMediaCodec.TOAST_RATE_WINDOW_NS;
                check(Mc264ClientVoices.submitToast(3, 1000L + i, null, null, ts, sink), "churn #" + i);
                var ct = Mc264ClientVoices.peekToastId(3, 1000L + i);
                active.remove(ct);
            }
            checkEq(ClientMediaCodec.TOAST_MAX_IDS, Mc264ClientVoices.trackedToastIdCount(), "LRU capped at 64");
            check(Mc264ClientVoices.peekToastId(1, 42L) == tok1, "active toast preserved during LRU eviction");
            check(Mc264ClientVoices.peekToastId(2, 42L) == null, "eldest inactive toast evicted");
            check(Mc264ClientVoices.peekToastId(3, 1069L) != null, "newest toast retained");

            // 7. Per-slot clear via SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT and full reset().
            byte[] clrReq = new byte[] { 3, 0, 0, 0 };
            checkEq(1, Mc264ClientVoices.handleSyncCall(null, ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT,
                clrReq, 4, out, 1), "clear slot 3 via sync op 603");
            checkEq(1, Mc264ClientVoices.trackedToastIdCount(), "only slot 1 remains after clearing slot 3");
            check(Mc264ClientVoices.peekToastId(1, 42L) == tok1, "slot 1 untouched by slot 3 clear");
            Mc264ClientVoices.reset();
            checkEq(0, Mc264ClientVoices.trackedToastIdCount(), "reset clears all tracked toast tokens");

            // 8. Full 26.4.1 runtime CP: strict sanitized JSON component parsing and plain text.
            boolean hasFullRuntime;
            try {
                ClassLoader cl = Mc264PillarNPr2Test.class.getClassLoader();
                Class.forName("org.slf4j.Logger", false, cl);
                Class.forName("io.netty.handler.codec.DecoderException", false, cl);
                hasFullRuntime = true;
            } catch (ClassNotFoundException ex) {
                hasFullRuntime = false;
            }
            if (hasFullRuntime) {
                ToastJsonBootstrapChecks.run();
            }
        } finally {
            Mc264ClientVoices.resetToasts();
        }
    }

    /** Isolated so CI's 18-JAR compile-only CP never initializes ComponentSerialization or Bootstrap. */
    private static final class ToastJsonBootstrapChecks {
        private ToastJsonBootstrapChecks() {}

        static void run() {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var regs = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
            var regOps = regs.createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);

            var plain = Mc264ClientVoices.parseToastComponent(regOps, "Armor low", false, null);
            check(plain != null && "Armor low".equals(plain.getString()), "plain toast literal");
            check(Mc264ClientVoices.parseToastComponent(regOps, "a\0b", false, null) == null, "plain NUL rejected");
            check(Mc264ClientVoices.parseToastComponent(regOps, "", false, null) == null, "empty rejected");

            var tr = Mc264ClientVoices.parseToastComponent(regOps,
                "{\"translate\":\"dab.warn\",\"fallback\":\"Low %s\",\"with\":[\"Helmet\"]}", true, null);
            check(tr != null && "Low Helmet".equals(tr.getString()), "JSON translatable+fallback+with");

            var kb = Mc264ClientVoices.parseToastComponent(regOps, "{\"keybind\":\"key.inventory\"}", true, null);
            check(kb != null && kb.getContents() instanceof net.minecraft.network.chat.contents.KeybindContents,
                "JSON keybind");

            var styled = Mc264ClientVoices.parseToastComponent(regOps,
                "{\"text\":\"Warn\",\"color\":\"#FF5555\",\"bold\":true}", true, null);
            check(styled != null && "Warn".equals(styled.getString()), "JSON styled text");

            for (String bad : List.of(
                "{bad",
                "null",
                "{\"text\":\"x\"} trailing",
                "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op me\"}}",
                "{\"text\":\"x\",\"click_event\":{\"action\":\"open_file\",\"path\":\"/etc/passwd\"}}",
                "{\"nbt\":\"Health\",\"entity\":\"@p\"}",
                "{\"selector\":\"@a\"}",
                "{\"score\":{\"name\":\"@p\",\"objective\":\"o\"}}",
                "[".repeat(64) + "]".repeat(64)
            )) {
                check(Mc264ClientVoices.parseToastComponent(regOps, bad, true, null) == null,
                    "toast JSON rejects malformed/unsafe: " + bad.substring(0, Math.min(24, bad.length())));
            }
        }
    }
}
