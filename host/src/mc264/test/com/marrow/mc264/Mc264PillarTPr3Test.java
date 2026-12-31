package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.ModExportWriter;
import com.marrow.hostcore.ScreenMetaCodec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * Direct-typed Minecraft {@code 26.4.1} unit tests for Pillar T PR 3:
 * <ul>
 *   <li>{@code GAP-LC-03}: {@link ScreenMetaCodec#TARGET_CREATE_WORLD_MORE},
 *       {@link ScreenMetaCodec#KIND_CREATE_WORLD}, {@link Mc264Hooks#CLS_CREATE_WORLD_MORE_TAB},
 *       and {@link Mc264ScreenHooks#onCreateWorldMoreTabInit}</li>
 *   <li>{@code GAP-LC-07}: {@link HostCallCodec#BEV_START_SLEEP} and
 *       {@link Mc264BlockLifecycle#isBedInRange} / {@link Mc264BlockLifecycle#onStartSleepInBed}</li>
 *   <li>{@code GAP-LC-08}: {@code Files} common-side mask ({@code 0x1879D}), server-side
 *       {@link ModExportWriter#handleHostQuery} ({@code .json/.txt/.csv} allowed, {@code .png}
 *       rejected), {@link HostQueryCodec#OP_FILES_WRITE_CONFIG} /
 *       {@link ModExportWriter#writeConfigJson} ({@code .json}-only, {@code <= 1 MiB}, strict
 *       UTF-8, symlink/traversal/quota guards), and {@link ScreenMetaCodec#FOLDER_MOD_CONFIG}</li>
 * </ul>
 */
public final class Mc264PillarTPr3Test {
    private static final byte[] VALID_PNG = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0
    };
    private static int checks;

    private Mc264PillarTPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        check(expected == null ? actual == null : expected.equals(actual),
            msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException", false, Mc264PillarTPr3Test.class.getClassLoader());
            Class.forName("org.slf4j.LoggerFactory", false, Mc264PillarTPr3Test.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        boolean runtimeCp = hasRuntimeCp();
        testConstantsAndHooks();
        testPlayerSleepContract();
        testFarmlandTrampleContract();
        testMonsterPreventsRestContract();
        testBlockBreakCommittedContract();
        testItemLostContract();
        testChatMessageContract();
        testStackClicksContract();
        testScreenMetaCreateWorldAndModConfig();
        testServerExportsAndConfigJson();
        if (runtimeCp) {
            testRuntimeScreenHooksAndBedInRange();
            PlayerSleepBootstrapChecks.run();
        }
        System.out.println("[Mc264PillarTPr3Test] PASS (" + checks + " checks, runtimeCp=" + runtimeCp + ")");
    }

    private static void testConstantsAndHooks() {
        checkEq(2, ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, "TARGET_CREATE_WORLD_MORE");
        checkEq(14, ScreenMetaCodec.KIND_CREATE_WORLD, "KIND_CREATE_WORLD");
        checkEq(6, ScreenMetaCodec.FOLDER_MOD_CONFIG, "FOLDER_MOD_CONFIG");
        checkEq(13, HostCallCodec.BEV_START_SLEEP, "BEV_START_SLEEP");
        checkEq(14, HostCallCodec.BEV_OPEN_CHANGED, "BEV_OPEN_CHANGED");
        checkEq(0, HostCallCodec.OPEN_CAUSE_REDSTONE, "OPEN_CAUSE_REDSTONE");
        checkEq(1, HostCallCodec.OPEN_CAUSE_ENTITY, "OPEN_CAUSE_ENTITY");
        checkEq(2, HostCallCodec.OPEN_CAUSE_EXPLOSION, "OPEN_CAUSE_EXPLOSION");
        checkEq(1 << 7, HostCallCodec.BEV_FLAG_OPEN, "BEV_FLAG_OPEN");
        checkEq(1L << 60, HostCoreRuntime.BLOCK_EVENT_ACTIVE_BIT, "BLOCK_EVENT_ACTIVE_BIT");
        checkEq(43, HostQueryCodec.OP_FILES_WRITE_CONFIG, "OP_FILES_WRITE_CONFIG");
        checkEq(1024 * 1024, ModExportWriter.MAX_CONFIG_FILE_BYTES, "MAX_CONFIG_FILE_BYTES");
        checkEq(-12, ModExportWriter.ERR_BAD_UTF8, "ERR_BAD_UTF8");
        checkEq(0x1879DL, HostCoreRuntime.SVC_DEDICATED_SERVER_MASK, "SVC_DEDICATED_SERVER_MASK");
        check((HostCoreRuntime.SVC_CLIENT_ONLY_BITS & (1L << 15)) == 0L, "Files not in SVC_CLIENT_ONLY_BITS");
        check((HostCoreRuntime.SVC_DEDICATED_SERVER_MASK & (1L << 15)) != 0L, "Files in SVC_DEDICATED_SERVER_MASK");
        check((HostCoreRuntime.SVC_CLIENT_REMOTE_MASK & (1L << 15)) != 0L, "Files in SVC_CLIENT_REMOTE_MASK");
        check((TrustedServersStore.SVC_REMOTE_SENSITIVE_MASK & TrustedServersStore.SVC_BIT_FILES) != 0L,
            "Files stays sensitive in TrustedServersStore");

        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATE_WORLD_WORLD_TAB, true),
            "dedicated server skips CreateWorldScreen$WorldTab");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATE_WORLD_WORLD_TAB, false),
            "client targets CreateWorldScreen$WorldTab");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATE_WORLD_MORE_TAB, true),
            "dedicated server skips CreateWorldScreen$MoreTab");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATE_WORLD_MORE_TAB, false),
            "client targets CreateWorldScreen$MoreTab");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER_PLAYER, true),
            "dedicated server targets ServerPlayer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DOOR_BLOCK, true),
            "dedicated server targets DoorBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TRAP_DOOR_BLOCK, true),
            "dedicated server targets TrapDoorBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FENCE_GATE_BLOCK, true),
            "dedicated server targets FenceGateBlock");
    }

    private static void testScreenMetaCreateWorldAndModConfig() {
        check(ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_FULL_ROW_AFTER_ICONS),
            "CREATE_WORLD_MORE allows FULL_ROW_AFTER_ICONS");
        check(ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_ICON_ROW),
            "CREATE_WORLD_MORE allows ICON_ROW");
        check(!ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_CLASSIC_SHIFT_AFTER_KEY),
            "CREATE_WORLD_MORE rejects CLASSIC_SHIFT_AFTER_KEY");
        check(!ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_REPLACE_BY_KEY),
            "CREATE_WORLD_MORE rejects REPLACE_BY_KEY");
        check(!ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_SPLIT_RIGHT_OF_KEY),
            "CREATE_WORLD_MORE rejects SPLIT_RIGHT_OF_KEY");
        check(!ScreenMetaCodec.isValidTargetPlacement(3, ScreenMetaCodec.PLACE_ICON_ROW),
            "unknown target 3 rejected");

        checkEq("config", ScreenMetaCodec.knownFolderName(ScreenMetaCodec.FOLDER_MOD_CONFIG), "FOLDER_MOD_CONFIG name");
        check(ScreenMetaCodec.knownFolderName(7) == null, "folder 7 null");

        byte[] mod = "lostcities".getBytes(StandardCharsets.UTF_8);
        byte[] ok = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_CONFIG, mod);
        ScreenMetaCodec.ScreenAction act = ScreenMetaCodec.decodeAction(ok, ok.length);
        check(act != null && act.byteArg() == ScreenMetaCodec.FOLDER_MOD_CONFIG && "lostcities".equals(act.text()),
            "decode FOLDER_MOD_CONFIG with modId");
        byte[] noMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_CONFIG, null);
        check(ScreenMetaCodec.decodeAction(noMod, noMod.length) == null,
            "reject FOLDER_MOD_CONFIG without modId");
        byte[] badMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_CONFIG, "../other".getBytes(StandardCharsets.UTF_8));
        check(ScreenMetaCodec.decodeAction(badMod, badMod.length) == null,
            "reject FOLDER_MOD_CONFIG traversal modId");
        byte[] marrowMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_CONFIG, "marrow".getBytes(StandardCharsets.UTF_8));
        check(ScreenMetaCodec.decodeAction(marrowMod, marrowMod.length) == null,
            "reject FOLDER_MOD_CONFIG reserved marrow modId");
        byte[] cfgNoMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_CONFIG, null);
        ScreenMetaCodec.ScreenAction cfgAct = ScreenMetaCodec.decodeAction(cfgNoMod, cfgNoMod.length);
        check(cfgAct != null && cfgAct.byteArg() == ScreenMetaCodec.FOLDER_CONFIG && cfgAct.text().isEmpty(),
            "FOLDER_CONFIG still decodes without modId");

        // #1781 Option A: built-in 16x16 workbench icon PNG (18-JAR safe).
        byte[] wbPng = MarrowPackResources.builtinWorkbenchIconPng();
        check(wbPng.length > 64 && (wbPng[0] & 0xFF) == 0x89 && wbPng[1] == 'P' && wbPng[2] == 'N' && wbPng[3] == 'G',
            "i1781: workbench icon PNG signature");
        check(MarrowPackResources.matchesBuiltinWorkbenchIconPrefix("textures/gui/sprites"),
            "i1781: matches gui/sprites atlas prefix");
        check(MarrowPackResources.matchesBuiltinWorkbenchIconPrefix("textures/gui/sprites/icon"),
            "i1781: matches gui/sprites/icon prefix");
        check(!MarrowPackResources.matchesBuiltinWorkbenchIconPrefix("shaders/core"),
            "i1781: does not match shaders/core");
        try {
            java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(wbPng));
            check(img != null && img.getWidth() == 16 && img.getHeight() == 16, "i1781: 16x16 decoded PNG");
            check((img.getRGB(0, 0) >>> 24) == 0 && (img.getRGB(15, 15) >>> 24) == 0, "i1781: transparent corners");
            int opaque = 0;
            int outline = 0xFF1A1B20;
            boolean allEnclosed = true;
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    int argb = img.getRGB(x, y);
                    if ((argb >>> 24) == 0) continue;
                    opaque++;
                    if (argb != outline) {
                        if (x == 0 || y == 0 || x == 15 || y == 15
                            || (img.getRGB(x - 1, y) >>> 24) == 0
                            || (img.getRGB(x + 1, y) >>> 24) == 0
                            || (img.getRGB(x, y - 1) >>> 24) == 0
                            || (img.getRGB(x, y + 1) >>> 24) == 0) {
                            allEnclosed = false;
                        }
                    }
                }
            }
            check(opaque > 40 && allEnclosed, "i1781: crisp enclosed 1px outline (opaque=" + opaque + ")");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("i1781: failed to decode workbench icon PNG", ioe);
        }

    }

    private static void testRuntimeScreenHooksAndBedInRange() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        // #1781 Option A: Mc264ScreenHooks dev-mode gate, Locale.ROOT formatting, and MarrowPackResources serving.
        ScreenMetaCodec.MenuButton loaderWb = new ScreenMetaCodec.MenuButton(
            ScreenMetaCodec.LOADER_OWNER_SLOT, 1L, ScreenMetaCodec.TARGET_TITLE, ScreenMetaCodec.PLACE_ICON_ROW,
            false, ScreenMetaCodec.BUILTIN_SCREEN_WORKBENCH, 0, "", "Workbench",
            "Workbench: open the Mod Workbench", "marrow:icon/workbench", "", "");
        ScreenMetaCodec.MenuButton loaderTl = new ScreenMetaCodec.MenuButton(
            ScreenMetaCodec.LOADER_OWNER_SLOT, 2L, ScreenMetaCodec.TARGET_TITLE, ScreenMetaCodec.PLACE_ICON_ROW,
            false, 0xFF02, 0, "", "Timeline", "", "", "", "");
        ScreenMetaCodec.MenuButton modWb = new ScreenMetaCodec.MenuButton(
            0, 3L, ScreenMetaCodec.TARGET_TITLE, ScreenMetaCodec.PLACE_ICON_ROW,
            false, ScreenMetaCodec.BUILTIN_SCREEN_WORKBENCH, 0, "", "Workbench", "", "", "", "");
        ScreenMetaCodec.MenuButton modNormal = new ScreenMetaCodec.MenuButton(
            0, 4L, ScreenMetaCodec.TARGET_TITLE, ScreenMetaCodec.PLACE_ICON_ROW,
            false, 0x0010, 0, "", "Cfg", "", "", "", "");
        check(!Mc264ScreenHooks.shouldAcceptMenuButton(loaderWb, false), "i1781: loader wb blocked when !devMode");
        check(Mc264ScreenHooks.shouldAcceptMenuButton(loaderWb, true), "i1781: loader wb allowed in devMode");
        check(!Mc264ScreenHooks.shouldAcceptMenuButton(loaderTl, true), "i1781: loader 0xFF02 blocked even in devMode");
        check(!Mc264ScreenHooks.shouldAcceptMenuButton(modWb, true), "i1781: mod 0xFF01 blocked even in devMode");
        check(Mc264ScreenHooks.shouldAcceptMenuButton(modNormal, false), "i1781: mod normal button allowed");
        check("0xFF01".equals(Mc264ScreenHooks.formatBuiltinScreenId(0xFF01)), "i1781: formatBuiltinScreenId");
        // #4141: startup fade-skip gate (bare 0-mod vanilla parity, explicit override, vessel, and startup-only latch).
        check(!Mc264ScreenHooks.resolveSkipTitleFade(null, false, false), "i4141: bare 0-mod keeps fade");
        check(!Mc264ScreenHooks.resolveSkipTitleFade("", false, false), "i4141: blank prop keeps fade");
        check(Mc264ScreenHooks.resolveSkipTitleFade("true", false, false), "i4141: explicit true enables on bare");
        check(Mc264ScreenHooks.resolveSkipTitleFade("true", true, true), "i4141: explicit true overrides parity");
        check(!Mc264ScreenHooks.resolveSkipTitleFade("false", true, false), "i4141: explicit false overrides vessel");
        check(!Mc264ScreenHooks.resolveSkipTitleFade("off", true, false), "i4141: explicit off overrides vessel");
        check(Mc264ScreenHooks.resolveSkipTitleFade(null, true, false), "i4141: local vessel active skips fade");
        check(!Mc264ScreenHooks.resolveSkipTitleFade(null, true, true), "i4141: vessel vanilla_parity keeps fade");
        String prevSkip = System.getProperty(com.marrow.hostcore.HostCoreRuntime.PROP_SKIP_TITLE_FADE);
        try {
            System.clearProperty(com.marrow.hostcore.HostCoreRuntime.PROP_SKIP_TITLE_FADE);
            check(!Mc264ScreenHooks.shouldSkipTitleFade(), "i4141: default shouldSkipTitleFade false");
            System.setProperty(com.marrow.hostcore.HostCoreRuntime.PROP_SKIP_TITLE_FADE, "true");
            check(Mc264ScreenHooks.shouldSkipTitleFade(), "i4141: prop true shouldSkipTitleFade");
            System.setProperty(com.marrow.hostcore.HostCoreRuntime.PROP_SKIP_TITLE_FADE, "false");
            check(!Mc264ScreenHooks.shouldSkipTitleFade(), "i4141: prop false shouldSkipTitleFade");
        } finally {
            if (prevSkip == null) {
                System.clearProperty(com.marrow.hostcore.HostCoreRuntime.PROP_SKIP_TITLE_FADE);
            } else {
                System.setProperty(com.marrow.hostcore.HostCoreRuntime.PROP_SKIP_TITLE_FADE, prevSkip);
            }
        }
        Mc264ScreenHooks.resetStartupOverlayLatchForTest();
        check(!Mc264ScreenHooks.claimStartupOverlaySkip(false, -1L, true), "i4141: unfinished reload ignored");
        check(!Mc264ScreenHooks.claimStartupOverlaySkip(true, 100L, true), "i4141: fadeIn reload ignored");
        check(Mc264ScreenHooks.claimStartupOverlaySkip(false, 100L, true), "i4141: first startup overlay skipped");
        check(!Mc264ScreenHooks.claimStartupOverlaySkip(false, 200L, true), "i4141: later error-recovery reload keeps fade");
        Mc264ScreenHooks.resetStartupOverlayLatchForTest();
        check(!Mc264ScreenHooks.claimStartupOverlaySkip(false, 100L, false), "i4141: disabled startup not skipped");
        check(!Mc264ScreenHooks.claimStartupOverlaySkip(false, 200L, true), "i4141: latch still prevents later skip");
        Mc264ScreenHooks.resetStartupOverlayLatchForTest();
        Mc264ScreenHooks.onLoadingOverlayTick(null, false, 100L);
        {
            var vp = new com.marrow.hostcore.VirtualPackV2(com.marrow.hostcore.HostAbi.MC_26_4_1);
            var loc = new net.minecraft.server.packs.PackLocationInfo(
                MarrowPackResources.PACK_ID, net.minecraft.network.chat.Component.literal("Marrow"),
                net.minecraft.server.packs.repository.PackSource.BUILT_IN, java.util.Optional.empty());
            var mpr = new MarrowPackResources(loc, vp);
            var wid = net.minecraft.resources.Identifier.fromNamespaceAndPath("marrow", MarrowPackResources.WORKBENCH_ICON_PNG_PATH);
            check(mpr.getNamespaces(net.minecraft.server.packs.PackType.CLIENT_RESOURCES).contains("marrow"), "i1781: marrow ns");
            check(mpr.getResource(net.minecraft.server.packs.PackType.CLIENT_RESOURCES, wid) != null, "i1781: getResource serves workbench.png");
            check(mpr.getResource(net.minecraft.server.packs.PackType.SERVER_DATA, wid) == null, "i1781: not served as server data");
            java.util.List<String> listed = new java.util.ArrayList<>();
            mpr.listResources(net.minecraft.server.packs.PackType.CLIENT_RESOURCES, "marrow", "textures/gui/sprites", (id, sup) -> listed.add(id.toString()));
            check(listed.contains("marrow:textures/gui/sprites/icon/workbench.png"), "i1781: listResources includes workbench.png");
        }

        // Null-safe guard on onCreateWorldMoreTabInit and isAllowOverMenuScreen.
        Mc264ScreenHooks.onCreateWorldMoreTabInit(null, null);
        check(!Mc264ScreenHooks.isAllowOverMenuScreen(null), "null not allowed over menu");
        check(!Mc264ScreenHooks.isAllowOverMenuScreen("not a screen"), "non-screen not allowed over menu");
        // #1562: editor-screen allowlist is separate from isAllowOverMenuScreen and excludes InBedChatScreen/DeathScreen.
        check(!Mc264ScreenHooks.isAllowOverEditorScreen(null), "i1562: null not editor");
        check(Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.ChatScreen.class), "i1562: ChatScreen");
        check(!Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.InBedChatScreen.class), "i1562: InBedChatScreen excluded");
        check(Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen.class), "i1562: AbstractSignEditScreen");
        check(Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.inventory.BookEditScreen.class), "i1562: BookEditScreen");
        check(Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.inventory.AnvilScreen.class), "i1562: AnvilScreen");
        // #1975: any AbstractContainerScreen is suspendable on a cancelled left-click, never as an unclicked menu parent.
        check(Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class), "i1975: AbstractContainerScreen");
        check(Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.inventory.InventoryScreen.class), "i1975: InventoryScreen");
        check(Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen.class), "i1975: CreativeModeInventoryScreen");
        check(Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.inventory.ContainerScreen.class), "i1975: ContainerScreen");
        check(Mc264ScreenHooks.isAllowOverMenuScreenClass(net.minecraft.client.gui.screens.TitleScreen.class), "i1975: TitleScreen is menu parent");
        check(!Mc264ScreenHooks.isAllowOverMenuScreenClass(net.minecraft.client.gui.screens.inventory.InventoryScreen.class), "i1975: InventoryScreen not menu parent");
        check(!Mc264ScreenHooks.isAllowOverMenuScreenClass(net.minecraft.client.gui.screens.inventory.ContainerScreen.class), "i1975: ContainerScreen not menu parent");
        check(!Mc264ScreenHooks.isAllowOverMenuScreenClass(net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen.class), "i1975: CreativeModeInventoryScreen not menu parent");
        check(!Mc264ScreenHooks.isAllowOverMenuScreenClass(null), "i1975: null class not menu parent");
        check(!Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.DeathScreen.class), "i1562: DeathScreen excluded");
        check(!Mc264ScreenHooks.isAllowOverEditorScreenClass(net.minecraft.client.gui.screens.TitleScreen.class), "i1562: TitleScreen excluded");
        check(!Mc264ScreenHooks.isEditorParentStillValid(null, null, null), "i1562: null editor invalid");
        checkEq(1 << 7, HostCoreRuntime.MC_SCREEN_ALLOW_OVER_EDITOR, "i1562: MC_SCREEN_ALLOW_OVER_EDITOR bit 7");
        checkEq(1 << 9, HostCoreRuntime.OPEN_SCREEN_FLAG_ALLOW_OVER_EDITOR, "i1562: OPEN_SCREEN_FLAG_ALLOW_OVER_EDITOR bit 9");
        Mc264ScreenHooks.invokeScreenRemoved(null);
        Mc264ScreenHooks.invokeScreenInit(null, 320, 240);
        // --- #1683: SCREEN_EV_CONTAINER & SCREEN_EV_HAS_LIST ---
        checkEq(0, Mc264ScreenHooks.screenTraitFlags(null, true), "i1683: null screen flags 0");
        check(!Mc264ScreenHooks.hasScrollingList(null), "i1683: null screen no list");
        check(Mc264ScreenHooks.isContainerScreenClass(net.minecraft.client.gui.screens.inventory.AnvilScreen.class), "i1683: AnvilScreen is container");
        check(Mc264ScreenHooks.isContainerScreenClass(net.minecraft.client.gui.screens.inventory.ContainerScreen.class), "i1683: ContainerScreen is container");
        check(Mc264ScreenHooks.isContainerScreenClass(net.minecraft.client.gui.screens.inventory.InventoryScreen.class), "i1683: InventoryScreen is container");
        check(!Mc264ScreenHooks.isContainerScreenClass(net.minecraft.client.gui.screens.TitleScreen.class), "i1683: TitleScreen not container");
        check(!Mc264ScreenHooks.isContainerScreenClass(net.minecraft.client.gui.screens.ChatScreen.class), "i1683: ChatScreen not container");
        net.minecraft.client.gui.components.AbstractScrollArea scroll =
            new net.minecraft.client.gui.components.AbstractScrollArea(
                0, 0, 100, 100, net.minecraft.network.chat.Component.empty(),
                net.minecraft.client.gui.components.AbstractScrollArea.defaultSettings(10)) {
                @Override protected int contentHeight() { return 200; }
                @Override protected void extractWidgetRenderState(net.minecraft.client.gui.GuiGraphicsExtractor g) {}
                @Override protected void updateWidgetNarration(net.minecraft.client.gui.narration.NarrationElementOutput o) {}
            };
        check(Mc264ScreenHooks.isScrollingListWidget(scroll), "i1683: AbstractScrollArea detected");
        check(Mc264ScreenHooks.containsScrollingList(java.util.List.of(scroll), 0, new int[] { 256 }), "i1683: direct child");
        java.util.function.Function<java.util.List<net.minecraft.client.gui.components.events.GuiEventListener>,
            net.minecraft.client.gui.components.events.ContainerEventHandler> wrap = kids ->
            new net.minecraft.client.gui.components.events.ContainerEventHandler() {
                @Override public java.util.List<? extends net.minecraft.client.gui.components.events.GuiEventListener> children() { return kids; }
                @Override public boolean isDragging() { return false; }
                @Override public void setDragging(boolean d) {}
                @Override public net.minecraft.client.gui.components.events.GuiEventListener getFocused() { return null; }
                @Override public void setFocused(net.minecraft.client.gui.components.events.GuiEventListener f) {}
            };
        net.minecraft.client.gui.components.events.GuiEventListener nested = scroll;
        for (int d = 0; d < Mc264ScreenHooks.MAX_LIST_SCAN_DEPTH; d++) {
            nested = wrap.apply(java.util.List.of(nested));
        }
        check(Mc264ScreenHooks.containsScrollingList(java.util.List.of(nested), 0, new int[] { 256 }), "i1683: nested at max depth");
        net.minecraft.client.gui.components.events.GuiEventListener tooDeep = wrap.apply(java.util.List.of(nested));
        check(!Mc264ScreenHooks.containsScrollingList(java.util.List.of(tooDeep), 0, new int[] { 256 }), "i1683: beyond max depth ignored");
        java.util.List<net.minecraft.client.gui.components.events.GuiEventListener> cycle = new java.util.ArrayList<>();
        net.minecraft.client.gui.components.events.ContainerEventHandler cycNode = wrap.apply(cycle);
        cycle.add(cycNode);
        check(!Mc264ScreenHooks.containsScrollingList(cycle, 0, new int[] { 256 }), "i1683: cycle terminates");
        BlockPos head = new BlockPos(0, 64, -4);
        // Bottom center of head is (0.5, 64.0, -3.5); foot (facing=NORTH -> opposite=SOUTH) is (0, 64, -3) -> (0.5, 64.0, -2.5).
        check(Mc264BlockLifecycle.isBedInRange(0.5, 64.0, -3.5, head, Direction.NORTH), "on head");
        check(Mc264BlockLifecycle.isBedInRange(3.5, 66.0, -0.5, head, Direction.NORTH), "head exact boundary");
        check(Mc264BlockLifecycle.isBedInRange(0.5, 64.0, 0.5, head, Direction.NORTH), "reachable via foot only");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 64.0, 0.5, head, null), "no facing excludes foot");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 64.0, 0.51, head, Direction.NORTH), "beyond foot z");
        check(!Mc264BlockLifecycle.isBedInRange(3.51, 64.0, -3.5, head, Direction.NORTH), "beyond x");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 66.01, -3.5, head, Direction.NORTH), "beyond y");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 61.99, -3.5, head, Direction.NORTH), "below y");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 64.0, -3.5, null, Direction.NORTH), "null pos");
        check(Mc264BlockLifecycle.onStartSleepInBed(null, null, null, null, head) == null, "null player returns null");
    }

    private static void testServerExportsAndConfigJson() throws IOException {
        Path tmp = Files.createTempDirectory("marrow-pt3-");
        try {
            ModExportWriter.resetRateLimits();
            byte[] json = "{\"profile\":\"biosphere\"}\n".getBytes(StandardCharsets.UTF_8);
            byte[] txt = "hello\n".getBytes(StandardCharsets.UTF_8);
            byte[] csv = "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[4];

            // Dedicated server exports: .json, .txt, .csv allowed; .png rejected with ERR_BAD_EXT.
            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, encodeHq("lostcities", "parts/wall.json", json), out), "dedi json len");
            checkEq(ModExportWriter.OK, le32(out), "dedi json ok");
            check(Arrays.equals(json, Files.readAllBytes(tmp.resolve("exports/lostcities/parts/wall.json"))), "dedi json bytes");

            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, encodeHq("lostcities", "note.txt", txt), out), "dedi txt len");
            checkEq(ModExportWriter.OK, le32(out), "dedi txt ok");

            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, encodeHq("lostcities", "stats.CSV", csv), out), "dedi csv len");
            checkEq(ModExportWriter.OK, le32(out), "dedi csv ok");

            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, encodeHq("lostcities", "shot.png", VALID_PNG), out), "dedi png len");
            checkEq(ModExportWriter.ERR_BAD_EXT, le32(out), "dedi png rejected");
            check(!Files.exists(tmp.resolve("exports/lostcities/shot.png")), "dedi png not written");

            // Client still allows .png.
            checkEq(4L, ModExportWriter.handleHostQuery(tmp, false, encodeHq("lostcities", "shot.png", VALID_PNG), out), "client png len");
            checkEq(ModExportWriter.OK, le32(out), "client png ok");

            // Config JSON writes strictly under <gameDir>/config/<mod_id>/.
            checkEq(4L, ModExportWriter.handleConfigHostQuery(tmp, encodeHq("lostcities", "profiles/custom.json", json), out), "cfg json len");
            checkEq(ModExportWriter.OK, le32(out), "cfg json ok");
            check(Arrays.equals(json, Files.readAllBytes(tmp.resolve("config/lostcities/profiles/custom.json"))), "cfg json bytes");

            // Overwrite existing config JSON.
            byte[] json2 = "{\"profile\":\"ancient\",\"name\":\"caf\u00e9 \uD83C\uDF06\"}\n".getBytes(StandardCharsets.UTF_8);
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "profiles/custom.json", json2, 0, json2.length),
                "cfg json overwrite utf8 multibyte");
            check(Arrays.equals(json2, Files.readAllBytes(tmp.resolve("config/lostcities/profiles/custom.json"))), "cfg json2 bytes");

            // Extension, path, mod_id, size, and strict UTF-8 rejections.
            for (String badExt : new String[] { "a.txt", "a.csv", "a.png", "a.toml", "a.jar", ".json", "noext" }) {
                checkEq(ModExportWriter.ERR_BAD_EXT,
                    ModExportWriter.writeConfigJson(tmp, "lostcities", badExt, json, 0, json.length),
                    "cfg reject ext " + badExt);
            }
            for (String badPath : new String[] { "", "/a.json", "a.json/", "../other/a.json", "a\\b.json", "a.json:ads", "CON.json", "sub/./a.json" }) {
                checkEq(ModExportWriter.ERR_BAD_PATH,
                    ModExportWriter.writeConfigJson(tmp, "lostcities", badPath, json, 0, json.length),
                    "cfg reject path " + badPath);
            }
            checkEq(ModExportWriter.ERR_BAD_PATH,
                ModExportWriter.writeConfigJson(tmp, "marrow", "a.json", json, 0, json.length), "cfg reject marrow");
            checkEq(ModExportWriter.ERR_BAD_PATH,
                ModExportWriter.writeConfigJson(tmp, "../evil", "a.json", json, 0, json.length), "cfg reject bad mod");

            byte[] exact1M = new byte[ModExportWriter.MAX_CONFIG_FILE_BYTES];
            Arrays.fill(exact1M, (byte) ' ');
            exact1M[0] = '{';
            exact1M[exact1M.length - 1] = '}';
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "exact.json", exact1M, 0, exact1M.length),
                "cfg exact 1 MiB ok");
            byte[] over1M = new byte[ModExportWriter.MAX_CONFIG_FILE_BYTES + 1];
            Arrays.fill(over1M, (byte) ' ');
            checkEq(ModExportWriter.ERR_TOO_LARGE,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "over.json", over1M, 0, over1M.length),
                "cfg > 1 MiB rejected");

            // Invalid UTF-8: stray cont, truncated 2B, overlong 2B, UTF-16 surrogate, > U+10FFFF.
            byte[][] badUtf8 = new byte[][] {
                new byte[] { (byte) 0x80 },
                new byte[] { (byte) 0xC3 },
                new byte[] { (byte) 0xC0, (byte) 0xAF },
                new byte[] { (byte) 0xED, (byte) 0xA0, (byte) 0x80 },
                new byte[] { (byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80 },
                new byte[] { (byte) 0xE0, (byte) 0x80, (byte) 0xAF },
                new byte[] { (byte) 0xF0, (byte) 0x80, (byte) 0x80, (byte) 0xAF },
            };
            for (int i = 0; i < badUtf8.length; i++) {
                checkEq(ModExportWriter.ERR_BAD_UTF8,
                    ModExportWriter.writeConfigJson(tmp, "lostcities", "bad.json", badUtf8[i], 0, badUtf8[i].length),
                    "cfg reject bad utf8 #" + i);
            }
            check(!Files.exists(tmp.resolve("config/lostcities/bad.json")), "bad utf8 wrote nothing");

            // ensureModConfigDir creates config/<modId> and rejects invalid IDs.
            Path cfgDir = ModExportWriter.ensureModConfigDir(tmp, "lostcities");
            check(cfgDir != null && Files.isDirectory(cfgDir), "ensureModConfigDir ok");
            check(ModExportWriter.ensureModConfigDir(tmp, "../x") == null, "ensureModConfigDir rejects traversal");
            check(ModExportWriter.ensureModConfigDir(tmp, "marrow") == null, "ensureModConfigDir rejects marrow");

            // Invalid UTF-8 in host-query relPath is rejected.
            byte[] badPathHq = encodeHqRaw("lostcities".getBytes(StandardCharsets.UTF_8),
                new byte[] { (byte) 0xFF, '.', 'j', 's', 'o', 'n' }, json);
            checkEq(4L, ModExportWriter.handleConfigHostQuery(tmp, badPathHq, out), "bad path utf8 len");
            checkEq(ModExportWriter.ERR_BAD_PATH, le32(out), "bad path utf8 rejected");

            // Invalid mod_id / directory collision.
            Files.createDirectories(tmp.resolve("config/lostcities/dir.json"));
            checkEq(ModExportWriter.ERR_NOT_FILE,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "dir.json", json, 0, json.length),
                "cfg reject dir leaf");
            checkEq(ModExportWriter.ERR_NOT_DIR,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "profiles/custom.json/child.json", json, 0, json.length),
                "cfg reject file ancestor");
        } finally {
            ModExportWriter.resetRateLimits();
            try (Stream<Path> s = Files.walk(tmp)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            } catch (IOException ignored) {
            }
        }
    }

    private static byte[] encodeHq(String modId, String relPath, byte[] data) {
        return encodeHqRaw(
            modId.getBytes(StandardCharsets.UTF_8),
            relPath.getBytes(StandardCharsets.UTF_8),
            data
        );
    }

    private static byte[] encodeHqRaw(byte[] m, byte[] p, byte[] data) {
        ByteBuffer bb = ByteBuffer.allocate(12 + m.length + p.length + data.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(m.length).putInt(p.length).putInt(data.length);
        bb.put(m).put(p).put(data);
        return bb.array();
    }

    private static int le32(byte[] b) {
        return (b[0] & 0xFF) | ((b[1] & 0xFF) << 8) | ((b[2] & 0xFF) << 16) | ((b[3] & 0xFF) << 24);
    }

    private static byte[] encodeMsa1OpenFolder(int folderKind, byte[] modId) {
        int extra = modId == null ? 0 : (4 + modId.length);
        ByteBuffer bb = ByteBuffer.allocate(ScreenMetaCodec.MSA1_HEADER_BYTES + 4 + extra).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(ScreenMetaCodec.MSA1_MAGIC);
        bb.putShort((short) ScreenMetaCodec.MSA1_VERSION);
        bb.putShort((short) ScreenMetaCodec.ACT_OPEN_KNOWN_FOLDER);
        bb.putInt(2);
        bb.put((byte) folderKind);
        bb.put((byte) 0);
        bb.putShort((short) 0);
        if (modId != null) {
            bb.putInt(modId.length);
            bb.put(modId);
        }
        return bb.array();
    }

    private static void testPlayerSleepContract() throws IOException {
        checkEq(23, HostCoreRuntime.EXT_HOOK_ID_PLAYER_SLEEP, "i1348: EXT_HOOK_ID_PLAYER_SLEEP");
        checkEq(0x3150_534D, HostCoreRuntime.PLAYER_SLEEP_MAGIC, "i1348: MSP1 magic");
        checkEq(1, HostCoreRuntime.PLAYER_SLEEP_VERSION, "i1348: MSP1 version");
        checkEq(32, HostCoreRuntime.PLAYER_SLEEP_BYTES, "i1348: MSP1 bytes");
        checkEq(0, HostCoreRuntime.SLEEP_RESULT_OK, "i1348: SLEEP_RESULT_OK");
        checkEq(1, HostCoreRuntime.SLEEP_RESULT_NOT_POSSIBLE_HERE, "i1348: SLEEP_RESULT_NOT_POSSIBLE_HERE");
        checkEq(2, HostCoreRuntime.SLEEP_RESULT_NOT_POSSIBLE_NOW, "i1348: SLEEP_RESULT_NOT_POSSIBLE_NOW");
        checkEq(3, HostCoreRuntime.SLEEP_RESULT_TOO_FAR_AWAY, "i1348: SLEEP_RESULT_TOO_FAR_AWAY");
        checkEq(4, HostCoreRuntime.SLEEP_RESULT_OBSTRUCTED, "i1348: SLEEP_RESULT_OBSTRUCTED");
        checkEq(5, HostCoreRuntime.SLEEP_RESULT_NOT_SAFE, "i1348: SLEEP_RESULT_NOT_SAFE");
        checkEq(6, HostCoreRuntime.SLEEP_RESULT_OTHER, "i1348: SLEEP_RESULT_OTHER");

        // #1852: .PlayerWake contract and scoped night-skip lifecycle.
        checkEq(41, HostCoreRuntime.EXT_HOOK_ID_PLAYER_WAKE, "i1852: EXT_HOOK_ID_PLAYER_WAKE");
        checkEq(0x4B57_504D, HostCoreRuntime.PLAYER_WAKE_MAGIC, "i1852: MPWK magic");
        checkEq(24, HostCoreRuntime.PLAYER_WAKE_BYTES, "i1852: MPWK bytes");
        Mc264BlockLifecycle.clearPlayerWakeScope();
        check(!Mc264BlockLifecycle.isInNightSkipWake(), "i1852: initially not in night skip");
        checkEq(0L, Mc264BlockLifecycle.pendingSleepSkippedTicks(), "i1852: initially skipped 0");
        Mc264BlockLifecycle.recordPendingSleepSkipped(10_500L);
        Mc264BlockLifecycle.onBeginWakeUpAllPlayers();
        check(Mc264BlockLifecycle.isInNightSkipWake(), "i1852: in night skip");
        checkEq(10_500L, Mc264BlockLifecycle.pendingSleepSkippedTicks(), "i1852: skipped 10500");
        Mc264BlockLifecycle.onEndWakeUpAllPlayers();
        check(!Mc264BlockLifecycle.isInNightSkipWake(), "i1852: cleared after end");
        checkEq(0L, Mc264BlockLifecycle.pendingSleepSkippedTicks(), "i1852: skipped cleared after end");
        Mc264BlockLifecycle.recordPendingSleepSkipped(500L);
        Mc264BlockLifecycle.onBeginWakeUpAllPlayers();
        Mc264BlockLifecycle.reset();
        check(!Mc264BlockLifecycle.isInNightSkipWake() && Mc264BlockLifecycle.pendingSleepSkippedTicks() == 0L,
            "i1852: reset clears scope");
        Mc264BlockLifecycle.onBeforeStopSleepInBed(null);
        Mc264BlockLifecycle.onAfterStopSleepInBed(null);
        Mc264BlockLifecycle.handlePlayerWake(null, null, HostCoreRuntime.WAKE_LEFT_BED, 0L);

        for (boolean dedi : new boolean[] { false, true }) {
            boolean found = false;
            for (com.marrow.hostcore.ClassFileHooker.Hook h : Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER, dedi)) {
                if ("startSleepInBed".equals(h.methodName())
                    && h.point() == com.marrow.hostcore.ClassFileHooker.Point.TAIL_FILTER_RETURN
                    && Mc264Hooks.BLOCK_LIFECYCLE.equals(h.targetOwner())
                    && "onAfterStartSleepInBed".equals(h.targetName())) {
                    found = true;
                }
            }
            check(found, "i1348: ServerPlayer.startSleepInBed TAIL_FILTER_RETURN present (dedi=" + dedi + ")");
        }

        // Bytecode audit: zero reflection and zero net/minecraft/client/* in the .PlayerSleep helpers.
        byte[] clsBytes;
        try (var in = Mc264PillarTPr3Test.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264BlockLifecycle.class")) {
            check(in != null, "i1348: Mc264BlockLifecycle.class readable");
            clsBytes = in.readAllBytes();
        }
        var cm = java.lang.classfile.ClassFile.of().parse(clsBytes);
        int audited = 0;
        for (var mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            if (!"onAfterStartSleepInBed".equals(mn)
                && !"handleAfterStartSleepInBed".equals(mn)
                && !"classifySleepResult".equals(mn)) {
                continue;
            }
            audited++;
            for (var ce : mm.code().orElseThrow()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    String owner = ii.owner().asInternalName();
                    check(!owner.startsWith("java/lang/reflect/"), "i1348: no reflection in " + mn + ": " + owner);
                    check(!owner.startsWith("java/lang/invoke/MethodHandle"), "i1348: no MH in " + mn + ": " + owner);
                    check(!("java/lang/Class".equals(owner) && "forName".equals(ii.name().stringValue())),
                        "i1348: no Class.forName in " + mn);
                    check(!owner.startsWith("net/minecraft/client/"), "i1348: no client ref in " + mn + ": " + owner);
                } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                    String owner = fi.owner().asInternalName();
                    check(!owner.startsWith("net/minecraft/client/"), "i1348: no client field in " + mn + ": " + owner);
                }
            }
        }
        checkEq(3, audited, "i1348: audited all 3 .PlayerSleep methods");
    }

    private static void testStackClicksContract() throws IOException {
        check(!Mc264StackClicks.isActive(), "i1484: inactive by default");
        check(!Mc264ItemUses.isActive(), "i1645: inactive by default");
        check(!Mc264ItemBreaks.isActive(), "i1722: inactive by default");
        check(!Mc264EntityAdds.isActive(), "i1851: inactive by default");
        check(!Mc264PlantSupport.isActive(), "i2018: inactive by default");
        try (var is = Mc264PillarTPr3Test.class.getClassLoader().getResourceAsStream("com/marrow/mc264/Mc264PlantSupport.class")) {
            check(is != null, "i2018: Mc264PlantSupport.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i2018: no reflection in " + mm.methodName());
                        check(!owner.startsWith("net/minecraft/client/"), "i2018: no client ref in " + mm.methodName());
                    }
                }
            }
        }
        // Worldgen exclusion type hierarchy (26.4.1): ServerLevel & ClientLevel extend Level; WorldGenRegion & EmptyBlockGetter do not.
        check(net.minecraft.world.level.Level.class.isAssignableFrom(net.minecraft.server.level.ServerLevel.class),
            "i2018: ServerLevel is a Level");
        check(!net.minecraft.world.level.Level.class.isAssignableFrom(net.minecraft.server.level.WorldGenRegion.class),
            "i2018: WorldGenRegion is not a Level");
        check(!net.minecraft.world.level.Level.class.isAssignableFrom(net.minecraft.world.level.EmptyBlockGetter.class),
            "i2018: EmptyBlockGetter is not a Level");
        // Additive-only idle fast path.
        check(Mc264PlantSupport.filterVegetationCanSurvive(true, null, null, null), "i2018: true stays true when idle");
        check(!Mc264PlantSupport.filterVegetationCanSurvive(false, null, null, null), "i2018: false stays false when idle");
        try (var is = Mc264PillarTPr3Test.class.getClassLoader().getResourceAsStream("com/marrow/mc264/Mc264EntityAdds.class")) {
            check(is != null, "i1851: Mc264EntityAdds.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i1851: no reflection in " + mm.methodName());
                        check(!owner.startsWith("net/minecraft/client/"), "i1851: no client ref in " + mm.methodName());
                    }
                }
            }
        }
        checkEq(0, Mc264WorldOps.encodeBrokenSlot(null, null), "i1722: null slot -> 0");
        try (var is = Mc264PillarTPr3Test.class.getClassLoader().getResourceAsStream("com/marrow/mc264/Mc264ItemBreaks.class")) {
            check(is != null, "i1722: Mc264ItemBreaks.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i1722: no reflection in " + mm.methodName());
                        check(!owner.startsWith("net/minecraft/client/"), "i1722: no client ref in " + mm.methodName());
                    }
                }
            }
        }
        try (var is = Mc264PillarTPr3Test.class.getClassLoader().getResourceAsStream("com/marrow/mc264/Mc264ItemUses.class")) {
            check(is != null, "i1645: Mc264ItemUses.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i1645: no reflection in " + mm.methodName());
                        check(!owner.startsWith("net/minecraft/client/"), "i1645: no client ref in " + mm.methodName());
                    }
                }
            }
        }
        for (boolean dedi : new boolean[] { true, false }) {
            var hs = Mc264Hooks.hooksFor(Mc264Hooks.CLS_ITEM_STACK, dedi);
            check(hs.stream().anyMatch(h -> "overrideStackedOnOther".equals(h.methodName()) && "onOverrideStackedOnOther".equals(h.targetName())),
                "i1484: overrideStackedOnOther hook dedi=" + dedi);
            check(hs.stream().anyMatch(h -> "overrideOtherStackedOnMe".equals(h.methodName()) && "onOverrideOtherStackedOnMe".equals(h.targetName())),
                "i1484: overrideOtherStackedOnMe hook dedi=" + dedi);
        }
        try (var is = Mc264PillarTPr3Test.class.getClassLoader().getResourceAsStream("com/marrow/mc264/Mc264StackClicks.class")) {
            check(is != null, "i1484: Mc264StackClicks.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i1484: no reflection in " + mm.methodName());
                        check(!owner.startsWith("net/minecraft/client/"), "i1484: no client ref in " + mm.methodName());
                    }
                }
            }
        }
    }

    private static void testChatMessageContract() throws IOException {
        checkEq(33, HostCoreRuntime.EXT_HOOK_ID_CHAT_MESSAGE, "i1482: EXT_HOOK_ID_CHAT_MESSAGE");
        checkEq(0x314D_434D, HostCoreRuntime.CHAT_MESSAGE_MAGIC, "i1482: MCM1 magic");
        checkEq(24, HostCoreRuntime.CHAT_MESSAGE_BYTES, "i1482: MCM1 bytes");
        for (boolean dedi : new boolean[] { true, false }) {
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_GAME_NET, dedi).stream()
                    .anyMatch(h -> "broadcastChatMessage".equals(h.methodName()) && "onBroadcastChatMessage".equals(h.targetName())),
                "i1482: SGPLI.broadcastChatMessage hook dedi=" + dedi);
        }
        try (var is = Mc264PillarTPr3Test.class.getClassLoader().getResourceAsStream("com/marrow/mc264/Mc264PlayerOps.class")) {
            check(is != null, "i1482: Mc264PlayerOps.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int audited = 0;
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"onBroadcastChatMessage".equals(mn) && !"parseChatMessageJsonComponent".equals(mn)
                    && !"syncChatMessageText".equals(mn) && !"syncChatMessageSet".equals(mn)) {
                    continue;
                }
                audited++;
                if (mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i1482: no reflection in " + mn);
                        check(!owner.startsWith("net/minecraft/client/"), "i1482: no client ref in " + mn);
                    }
                }
            }
            checkEq(4, audited, "i1482: audited 4 ChatMessage methods");
        }
        // Outside .ChatMessage, syncChatMessageText returns -1 and syncChatMessageSet returns 0.
        byte[] tOut = new byte[16];
        checkEq(4, Mc264PlayerOps.syncChatMessageText(null, 0, tOut, tOut.length), "i1482: text outside len");
        checkEq(-1, (tOut[0] & 0xFF) | ((tOut[1] & 0xFF) << 8) | ((tOut[2] & 0xFF) << 16) | ((tOut[3] & 0xFF) << 24),
            "i1482: text outside == -1");
        byte[] sOut = new byte[1];
        byte[] sIn = "\0{\"text\":\"hi\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        checkEq(1, Mc264PlayerOps.syncChatMessageSet(null, null, sIn, sIn.length, sOut, 1), "i1482: set outside len");
        checkEq(0, sOut[0], "i1482: set outside == 0");
    }

    private static void testItemLostContract() throws IOException {
        checkEq(29, HostCoreRuntime.EXT_HOOK_ID_ITEM_LOST, "i1429: EXT_HOOK_ID_ITEM_LOST");
        checkEq(0x314C_494D, HostCoreRuntime.ITEM_LOST_MAGIC, "i1429: MIL1 magic");
        checkEq(1, HostCoreRuntime.ITEM_LOST_VERSION, "i1429: MIL1 version");
        checkEq(80, HostCoreRuntime.ITEM_LOST_BYTES, "i1429: MIL1 bytes");
        for (boolean dedi : new boolean[] { true, false }) {
            var ieHooks = Mc264Hooks.hooksFor(Mc264Hooks.CLS_ITEM_ENTITY, dedi);
            check(ieHooks.stream().anyMatch(h -> "tick".equals(h.methodName()) && "onItemEntityAgeDiscard".equals(h.targetName())),
                "i1429: ItemEntity.tick age discard hook dedi=" + dedi);
            check(ieHooks.stream().anyMatch(h -> "hurtServer".equals(h.methodName()) && "onItemEntityBeforeDamageDestroy".equals(h.targetName())),
                "i1429: ItemEntity.hurtServer onDestroyed hook dedi=" + dedi);
            check(ieHooks.stream().anyMatch(h -> "hurtServer".equals(h.methodName()) && "onItemEntityDamageDiscard".equals(h.targetName())),
                "i1429: ItemEntity.hurtServer discard hook dedi=" + dedi);
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ENTITY, dedi).stream()
                    .anyMatch(h -> "onBelowWorld".equals(h.methodName()) && "onEntityBelowWorldDiscard".equals(h.targetName())),
                "i1429: Entity.onBelowWorld discard hook dedi=" + dedi);
        }
        try (var is = Mc264PillarTPr3Test.class.getClassLoader().getResourceAsStream("com/marrow/mc264/Mc264PickupAnvil.class")) {
            check(is != null, "i1429: Mc264PickupAnvil.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int audited = 0;
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"onItemEntityAgeDiscard".equals(mn) && !"onItemEntityBeforeDamageDestroy".equals(mn)
                    && !"onItemEntityDamageDiscard".equals(mn) && !"onEntityBelowWorldDiscard".equals(mn)
                    && !"captureItemLoss".equals(mn)) {
                    continue;
                }
                audited++;
                if (mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i1429: no reflection in " + mn);
                        check(!owner.startsWith("net/minecraft/client/"), "i1429: no client ref in " + mn);
                    }
                }
            }
            checkEq(5, audited, "i1429: audited 5 ItemLost methods");
        }
    }

    private static final class StubItemEntity extends net.minecraft.world.entity.item.ItemEntity implements ItemEntityAccess {
        net.minecraft.world.item.ItemStack stubStack;
        net.minecraft.world.entity.EntityReference<net.minecraft.world.entity.Entity> stubThrower;
        int removeCalls;

        StubItemEntity() {
            super(null, null);
        }

        @Override public net.minecraft.world.item.ItemStack getItem() { return stubStack; }
        @Override public net.minecraft.world.entity.EntityReference<net.minecraft.world.entity.Entity> marrow$getThrower() { return stubThrower; }
        @Override public void remove(net.minecraft.world.entity.Entity.RemovalReason reason) {
            removeCalls++;
            setRemoved(reason);
        }
    }

    private record CapturedLoss(
        int reason, int dim, int count, long entityBits, double x, double y, double z,
        long throwerHi, long throwerLo, long itemHash, int metaId
    ) {}

    private static void testBlockBreakCommittedContract() throws IOException {
        checkEq(28, HostCoreRuntime.EXT_HOOK_ID_BLOCK_BREAK_COMMITTED, "i1420: EXT_HOOK_ID_BLOCK_BREAK_COMMITTED");
        checkEq(0x3142_424D, HostCoreRuntime.BLOCK_BREAK_COMMITTED_MAGIC, "i1420: MBB1 magic");
        checkEq(1, HostCoreRuntime.BLOCK_BREAK_COMMITTED_VERSION, "i1420: MBB1 version");
        checkEq(64, HostCoreRuntime.BLOCK_BREAK_COMMITTED_BYTES, "i1420: MBB1 bytes");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE, true).stream().anyMatch(h ->
            "destroyBlock".equals(h.methodName()) && "onDestroyBlockRemove".equals(h.targetName())),
            "i1420: server hooks destroyBlock removeBlock");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE, false).stream().anyMatch(h ->
            "destroyBlock".equals(h.methodName()) && "onDestroyBlockRemove".equals(h.targetName())),
            "i1420: client hooks destroyBlock removeBlock");
        try (var is = Mc264PillarTPr3Test.class.getClassLoader().getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
            check(is != null, "i1420: Mc264Adapter.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int audited = 0;
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"onDestroyBlockRemove".equals(mn) && !"onPassiveBlockBreakCommitted".equals(mn)
                    && !"onAfterDestroyBlock".equals(mn)) {
                    continue;
                }
                audited++;
                if (mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i1420: no reflection in " + mn);
                        check(!owner.startsWith("net/minecraft/client/"), "i1420: no client ref in " + mn);
                    }
                }
            }
            checkEq(3, audited, "i1420: audited 3 BlockBreakCommitted adapter methods");
        }
    }

    private static final class PlantStubLevel extends net.minecraft.server.level.ServerLevel {
        java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> blocks;
        PlantStubLevel() {
            super(null, null, null, null, null, null, null, false);
        }
        @Override
        public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
            net.minecraft.world.level.block.state.BlockState st = blocks != null ? blocks.get(pos) : null;
            return st != null ? st : net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        }
    }

    private static final class BreakStubLevel extends net.minecraft.server.level.ServerLevel {
        java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> blocks;
        boolean removeReturns = true;
        boolean firePassiveOnRemove;
        BlockPos sideEffectPos;
        net.minecraft.world.level.block.state.BlockState sideEffectState;

        BreakStubLevel() {
            super(null, null, null, null, null, null, null, false);
        }

        @Override
        public net.minecraft.world.level.block.state.BlockState getBlockState(BlockPos pos) {
            var st = blocks.get(pos);
            return st != null ? st : net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        }

        @Override
        public boolean removeBlock(BlockPos pos, boolean isMoving) {
            if (!removeReturns) return false;
            var prev = blocks.remove(pos);
            if (prev == null || prev.isAir()) return false;
            if (firePassiveOnRemove) {
                Mc264Adapter.onPassiveBlockBreakCommitted(this, pos, prev);
            }
            if (sideEffectPos != null && sideEffectState != null) {
                Mc264Adapter.onPassiveBlockBreakCommitted(this, sideEffectPos, sideEffectState);
            }
            return true;
        }

        @Override
        public void sendBlockUpdated(
            BlockPos pos,
            net.minecraft.world.level.block.state.BlockState oldState,
            net.minecraft.world.level.block.state.BlockState newState,
            int flags
        ) {}
    }

    private static Class<?> cachedBreakPlayerClass;

    private static Class<?> defineBreakPlayerClass() throws Exception {
        if (cachedBreakPlayerClass != null) return cachedBreakPlayerClass;
        var desc = java.lang.constant.ClassDesc.of("com.marrow.mc264.I1420BreakPlayer");
        var superDesc = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
        var stackDesc = java.lang.constant.ClassDesc.of("net.minecraft.world.item.ItemStack");
        var boolDesc = java.lang.constant.ConstantDescs.CD_boolean;
        int pub = java.lang.classfile.ClassFile.ACC_PUBLIC;
        byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
            cb.withFlags(pub | java.lang.classfile.ClassFile.ACC_FINAL);
            cb.withSuperclass(superDesc);
            cb.withField("mainHand", stackDesc, pub);
            cb.withField("creative", boolDesc, pub);
            cb.withField("canHarvest", boolDesc, pub);
            cb.withField("restricted", boolDesc, pub);
            cb.withMethodBody("getMainHandItem",
                java.lang.constant.MethodTypeDesc.ofDescriptor("()Lnet/minecraft/world/item/ItemStack;"),
                pub, code -> code.aload(0).getfield(desc, "mainHand", stackDesc).areturn());
            cb.withMethodBody("isCreative",
                java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"),
                pub, code -> code.aload(0).getfield(desc, "creative", boolDesc).ireturn());
            cb.withMethodBody("hasCorrectToolForDrops",
                java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/level/block/state/BlockState;)Z"),
                pub, code -> code.aload(0).getfield(desc, "canHarvest", boolDesc).ireturn());
            cb.withMethodBody("blockActionRestricted",
                java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/GameType;)Z"),
                pub, code -> code.aload(0).getfield(desc, "restricted", boolDesc).ireturn());
            cb.withMethodBody("isShiftKeyDown",
                java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"),
                pub, code -> code.iconst_0().ireturn());
            cb.withMethodBody("canUseGameMasterBlocks",
                java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"),
                pub, code -> code.iconst_0().ireturn());
        });
        cachedBreakPlayerClass = java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        return cachedBreakPlayerClass;
    }

    private record CapturedBreak(
        int flags, int dim, int x, int y, int z, int playerId, int stateId,
        int heldMetaId, long blockHash, long heldItemHash
    ) {}

    private static void testFarmlandTrampleContract() throws IOException {
        checkEq(25, HostCoreRuntime.EXT_HOOK_ID_FARMLAND_TRAMPLE, "i1379: EXT_HOOK_ID_FARMLAND_TRAMPLE");
        checkEq(0x3154_464D, HostCoreRuntime.FARMLAND_TRAMPLE_MAGIC, "i1379: MFT1 magic");
        checkEq(1, HostCoreRuntime.FARMLAND_TRAMPLE_VERSION, "i1379: MFT1 version");
        checkEq(40, HostCoreRuntime.FARMLAND_TRAMPLE_BYTES, "i1379: MFT1 bytes");

        for (boolean dedi : new boolean[] { false, true }) {
            var hooks = Mc264Hooks.hooksFor(Mc264Hooks.CLS_FARMLAND_BLOCK, dedi);
            checkEq(1, hooks.size(), "i1379: 1 FarmlandBlock hook (dedi=" + dedi + ")");
            var h = hooks.get(0);
            check("fallOn".equals(h.methodName())
                && h.point() == com.marrow.hostcore.ClassFileHooker.Point.REDIRECT_INVOKE
                && Mc264Hooks.BLOCK_LIFECYCLE.equals(h.targetOwner())
                && "onFarmlandTrample".equals(h.targetName()),
                "i1379: FarmlandBlock.fallOn REDIRECT_INVOKE present (dedi=" + dedi + ")");
        }

        byte[] clsBytes;
        try (var in = Mc264PillarTPr3Test.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264BlockLifecycle.class")) {
            check(in != null, "i1379: Mc264BlockLifecycle.class readable");
            clsBytes = in.readAllBytes();
        }
        var cm = java.lang.classfile.ClassFile.of().parse(clsBytes);
        int audited = 0;
        for (var mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            if (!"onFarmlandTrample".equals(mn) && !"handleFarmlandTrample".equals(mn)) {
                continue;
            }
            audited++;
            for (var ce : mm.code().orElseThrow()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    String owner = ii.owner().asInternalName();
                    check(!owner.startsWith("java/lang/reflect/"), "i1379: no reflection in " + mn);
                    check(!owner.startsWith("java/lang/invoke/MethodHandle"), "i1379: no MH in " + mn);
                    check(!("java/lang/Class".equals(owner) && "forName".equals(ii.name().stringValue())),
                        "i1379: no Class.forName in " + mn);
                    check(!owner.startsWith("net/minecraft/client/"), "i1379: no client ref in " + mn);
                } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                    check(!fi.owner().asInternalName().startsWith("net/minecraft/client/"),
                        "i1379: no client field in " + mn);
                }
            }
        }
        checkEq(2, audited, "i1379: audited both .FarmlandTrample methods");
    }

    private static void testMonsterPreventsRestContract() throws IOException {
        checkEq(30, HostCoreRuntime.EXT_HOOK_ID_MONSTER_PREVENTS_REST, "i1447: EXT_HOOK_ID_MONSTER_PREVENTS_REST");
        checkEq(0x3152_4D4D, HostCoreRuntime.MONSTER_REST_MAGIC, "i1447: MMR1 magic");
        checkEq(1, HostCoreRuntime.MONSTER_REST_VERSION, "i1447: MMR1 version");
        checkEq(24, HostCoreRuntime.MONSTER_REST_BYTES, "i1447: MMR1 bytes");
        for (boolean dedi : new boolean[] { false, true }) {
            boolean found = Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER, dedi).stream().anyMatch(h ->
                "lambda$startSleepInBed$0".equals(h.methodName())
                    && h.point() == com.marrow.hostcore.ClassFileHooker.Point.REDIRECT_INVOKE
                    && Mc264Hooks.BLOCK_LIFECYCLE.equals(h.targetOwner())
                    && "onMonsterPreventsRest".equals(h.targetName()));
            check(found, "i1447: ServerPlayer.lambda$startSleepInBed$0 REDIRECT_INVOKE (dedi=" + dedi + ")");
        }
        byte[] clsBytes;
        try (var in = Mc264PillarTPr3Test.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264BlockLifecycle.class")) {
            check(in != null, "i1447: Mc264BlockLifecycle.class readable");
            clsBytes = in.readAllBytes();
        }
        var cm = java.lang.classfile.ClassFile.of().parse(clsBytes);
        int audited = 0;
        for (var mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            if (!"onMonsterPreventsRest".equals(mn) && !"handleMonsterPreventsRest".equals(mn)) continue;
            audited++;
            for (var ce : mm.code().orElseThrow()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    String owner = ii.owner().asInternalName();
                    check(!owner.startsWith("java/lang/reflect/") && !owner.startsWith("net/minecraft/client/"),
                        "i1447: clean invoke in " + mn + ": " + owner);
                }
            }
        }
        checkEq(2, audited, "i1447: audited both .MonsterPreventsRest methods");
    }

    /** Lazy full-runtime checks so the 18-JAR compile-only CP never initializes Minecraft classes. */
    private static final class PlayerSleepBootstrapChecks {
        private record CapturedSleep(int playerId, int dim, int x, int y, int z, int result) {}
        private record CapturedTrample(int dim, int x, int y, int z, long entityBits, double fallDistance) {}

        private static final class CountingFarmlandBlock extends net.minecraft.world.level.block.FarmlandBlock {
            int turnCalls;
            CountingFarmlandBlock() {
                super(net.minecraft.world.level.block.Blocks.DIRT,
                    net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
                        .setId(net.minecraft.resources.ResourceKey.create(
                            net.minecraft.core.registries.Registries.BLOCK,
                            net.minecraft.resources.Identifier.fromNamespaceAndPath("marrow_test", "farmland_i1379"))));
            }
            @Override
            public void turnToBaseBlock(
                net.minecraft.world.entity.Entity entity,
                net.minecraft.world.level.block.state.BlockState state,
                net.minecraft.world.level.Level level,
                BlockPos pos
            ) {
                turnCalls++;
            }
        }

        private static void setField(Object obj, Class<?> cls, String name, Object val) throws Exception {
            java.lang.reflect.Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.set(obj, val);
        }

        private static void setExtMask(HostCoreRuntime rt, long hooksMask, long extMask) {
            rt.hostFrame().putLong(com.marrow.hostcore.HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
            com.marrow.hostcore.OffHeapRegion reg = rt.extHooksMaskRegion();
            check(reg != null, "i1348/bs: extHooksMaskRegion present");
            reg.storeLongRelease(0L, extMask);
            rt.syncHooksMask();
        }

        private static Class<?> defineSynthPlayerClass() throws Exception {
            String name = "com.marrow.mc264.I1348SynthPlayer";
            var desc = java.lang.constant.ClassDesc.of(name);
            var superDesc = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
            var ifaceDesc = java.lang.constant.ClassDesc.of("com.marrow.mc264.Mc264FakePlayer$SynthAccess");
            byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(superDesc);
                cb.withInterfaceSymbols(ifaceDesc);
                cb.withMethodBody("marrow$setAttackStrengthTicker",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    code -> code.return_());
            });
            return java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        }

        static void run() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var wl = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var rl = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(wl);
            for (var p : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(rl)) {
                p.apply();
            }

            var ok = com.mojang.datafixers.util.Either.<net.minecraft.world.entity.player.Player.BedSleepingProblem, net.minecraft.util.Unit>right(
                net.minecraft.util.Unit.INSTANCE);
            var tooFar = com.mojang.datafixers.util.Either.<net.minecraft.world.entity.player.Player.BedSleepingProblem, net.minecraft.util.Unit>left(
                net.minecraft.world.entity.player.Player.BedSleepingProblem.TOO_FAR_AWAY);
            var obstructed = com.mojang.datafixers.util.Either.<net.minecraft.world.entity.player.Player.BedSleepingProblem, net.minecraft.util.Unit>left(
                net.minecraft.world.entity.player.Player.BedSleepingProblem.OBSTRUCTED);
            var notSafe = com.mojang.datafixers.util.Either.<net.minecraft.world.entity.player.Player.BedSleepingProblem, net.minecraft.util.Unit>left(
                net.minecraft.world.entity.player.Player.BedSleepingProblem.NOT_SAFE);
            var other = com.mojang.datafixers.util.Either.<net.minecraft.world.entity.player.Player.BedSleepingProblem, net.minecraft.util.Unit>left(
                net.minecraft.world.entity.player.Player.BedSleepingProblem.OTHER_PROBLEM);

            var whenDark = net.minecraft.world.attribute.BedRule.CAN_SLEEP_WHEN_DARK;
            var strawRule = net.minecraft.world.attribute.BedRule.DESTROY_ON_LEAVE;
            var neverDestroy = net.minecraft.world.attribute.BedRule.DESTROY_ON_USE;
            var neverCustom = new net.minecraft.world.attribute.BedRule(
                net.minecraft.world.attribute.BedRule.Rule.NEVER,
                net.minecraft.world.attribute.BedRule.Rule.NEVER,
                false, false,
                java.util.Optional.of(net.minecraft.network.chat.Component.literal("No sleep in this realm")));
            var darkCustom = new net.minecraft.world.attribute.BedRule(
                net.minecraft.world.attribute.BedRule.Rule.WHEN_DARK,
                net.minecraft.world.attribute.BedRule.Rule.ALWAYS,
                false, false,
                java.util.Optional.of(net.minecraft.network.chat.Component.literal("Too bright")));
            var alwaysRule = new net.minecraft.world.attribute.BedRule(
                net.minecraft.world.attribute.BedRule.Rule.ALWAYS,
                net.minecraft.world.attribute.BedRule.Rule.ALWAYS,
                false, false,
                java.util.Optional.empty());
            var customProblem = com.mojang.datafixers.util.Either.<net.minecraft.world.entity.player.Player.BedSleepingProblem, net.minecraft.util.Unit>left(
                new net.minecraft.world.entity.player.Player.BedSleepingProblem(
                    net.minecraft.network.chat.Component.literal("custom")));

            checkEq(HostCoreRuntime.SLEEP_RESULT_OK, Mc264BlockLifecycle.classifySleepResult(ok, whenDark), "i1348/bs: OK");
            checkEq(HostCoreRuntime.SLEEP_RESULT_NOT_POSSIBLE_HERE,
                Mc264BlockLifecycle.classifySleepResult(com.mojang.datafixers.util.Either.left(neverDestroy.asProblem()), neverDestroy),
                "i1348/bs: NEVER empty message -> NOT_POSSIBLE_HERE");
            checkEq(HostCoreRuntime.SLEEP_RESULT_NOT_POSSIBLE_HERE,
                Mc264BlockLifecycle.classifySleepResult(com.mojang.datafixers.util.Either.left(neverCustom.asProblem()), neverCustom),
                "i1348/bs: NEVER custom message -> NOT_POSSIBLE_HERE");
            checkEq(HostCoreRuntime.SLEEP_RESULT_NOT_POSSIBLE_NOW,
                Mc264BlockLifecycle.classifySleepResult(com.mojang.datafixers.util.Either.left(whenDark.asProblem()), whenDark),
                "i1348/bs: CAN_SLEEP_WHEN_DARK -> NOT_POSSIBLE_NOW");
            checkEq(HostCoreRuntime.SLEEP_RESULT_NOT_POSSIBLE_NOW,
                Mc264BlockLifecycle.classifySleepResult(com.mojang.datafixers.util.Either.left(strawRule.asProblem()), strawRule),
                "i1348/bs: DESTROY_ON_LEAVE -> NOT_POSSIBLE_NOW");
            checkEq(HostCoreRuntime.SLEEP_RESULT_NOT_POSSIBLE_NOW,
                Mc264BlockLifecycle.classifySleepResult(com.mojang.datafixers.util.Either.left(darkCustom.asProblem()), darkCustom),
                "i1348/bs: WHEN_DARK custom message -> NOT_POSSIBLE_NOW");
            checkEq(HostCoreRuntime.SLEEP_RESULT_TOO_FAR_AWAY,
                Mc264BlockLifecycle.classifySleepResult(tooFar, whenDark), "i1348/bs: TOO_FAR_AWAY");
            checkEq(HostCoreRuntime.SLEEP_RESULT_OBSTRUCTED,
                Mc264BlockLifecycle.classifySleepResult(obstructed, whenDark), "i1348/bs: OBSTRUCTED");
            checkEq(HostCoreRuntime.SLEEP_RESULT_NOT_SAFE,
                Mc264BlockLifecycle.classifySleepResult(notSafe, whenDark), "i1348/bs: NOT_SAFE");
            checkEq(HostCoreRuntime.SLEEP_RESULT_OTHER,
                Mc264BlockLifecycle.classifySleepResult(other, neverDestroy),
                "i1348/bs: OTHER_PROBLEM singleton stays OTHER under NEVER empty-msg rule");
            checkEq(HostCoreRuntime.SLEEP_RESULT_OTHER,
                Mc264BlockLifecycle.classifySleepResult(customProblem, whenDark),
                "i1348/bs: unknown custom problem -> OTHER");
            checkEq(HostCoreRuntime.SLEEP_RESULT_OTHER,
                Mc264BlockLifecycle.classifySleepResult(com.mojang.datafixers.util.Either.left(whenDark.asProblem()), null),
                "i1348/bs: null rule -> OTHER");
            checkEq(HostCoreRuntime.SLEEP_RESULT_OTHER,
                Mc264BlockLifecycle.classifySleepResult(com.mojang.datafixers.util.Either.left(alwaysRule.asProblem()), alwaysRule),
                "i1348/bs: ALWAYS rule -> OTHER");
            checkEq(HostCoreRuntime.SLEEP_RESULT_OTHER,
                Mc264BlockLifecycle.classifySleepResult(null, whenDark), "i1348/bs: null outcome -> OTHER");

            // End-to-end handleAfterStartSleepInBed gating with real HostCoreRuntime + Mc264Adapter.
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            var srv = (net.minecraft.server.dedicated.DedicatedServer)
                alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
            setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
            check(srv.isSameThread(), "i1348/bs: stub server on current thread");

            var sl = (net.minecraft.server.level.ServerLevel)
                alloc.invoke(unsafe, net.minecraft.server.level.ServerLevel.class);
            setField(sl, net.minecraft.server.level.ServerLevel.class, "server", srv);
            setField(sl, net.minecraft.world.level.Level.class, "isClientSide", false);
            setField(sl, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);

            var sp = (net.minecraft.server.level.ServerPlayer)
                alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            setField(sp, net.minecraft.world.entity.Entity.class, "id", 53);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", sl);
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);

            Class<?> synthCls = defineSynthPlayerClass();
            var synth = (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, synthCls);
            setField(synth, net.minecraft.world.entity.Entity.class, "id", 54);
            setField(synth, net.minecraft.world.entity.Entity.class, "level", sl);
            setField(synth, net.minecraft.world.entity.Entity.class, "removalReason", null);
            check(Mc264FakePlayer.isSyntheticPlayer(synth), "i1348/bs: synth recognized");

            BlockPos bedPos = new BlockPos(-12, 64, 27);
            final long word = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_PLAYER_SLEEP;
            final long sleepBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_PLAYER_SLEEP);
            final long deathBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_PLAYER_DEATH);

            Path tmp = Files.createTempDirectory("marrow-i1348-");
            try {
                for (boolean dedi : new boolean[] { false, true }) {
                    StubSleepBackend be = new StubSleepBackend(com.marrow.hostcore.NativeBackend.create());
                    HostCoreRuntime rt = new HostCoreRuntime(
                        be, Files.createDirectories(tmp.resolve(dedi ? "ded" : "int")),
                        com.marrow.hostcore.HostAbi.MC_26_4_1, true, false, dedi);
                    try {
                        check(rt.init(0L), "i1348/bs: init dedi=" + dedi);
                        Mc264Adapter ad = new Mc264Adapter(rt);
                        java.util.List<CapturedSleep> events = new java.util.ArrayList<>();
                        be.onDispatch = hb -> {
                            if (hb == word) {
                                var f = be.currentFrame();
                                long base = com.marrow.hostcore.HostAbi.HF_COMBAT_LOOT_MAILBOX;
                                checkEq(HostCoreRuntime.PLAYER_SLEEP_MAGIC, f.getInt(base), "i1348/bs: magic");
                                checkEq(1, f.getShort(base + 4L) & 0xFFFF, "i1348/bs: ver");
                                checkEq(0, f.getByte(base + 7L) & 0xFF, "i1348/bs: res0");
                                checkEq(0, f.getInt(base + 28L), "i1348/bs: res1");
                                events.add(new CapturedSleep(
                                    f.getInt(base + 8L), f.getInt(base + 12L),
                                    f.getInt(base + 16L), f.getInt(base + 20L), f.getInt(base + 24L),
                                    f.getByte(base + 6L) & 0xFF));
                                return com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT
                                    | com.marrow.hostcore.HostAbi.OUT_CANCEL_INTERACT;
                            }
                            return 0;
                        };

                        // Unsubscribed and unrelated ext hook: zero dispatch, exact Either returned.
                        setExtMask(rt, 0L, 0L);
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, notSafe, sp, whenDark, bedPos) == notSafe,
                            "i1348/bs: unsub returns same Either");
                        setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, deathBit);
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, notSafe, sp, whenDark, bedPos) == notSafe,
                            "i1348/bs: other ext returns same Either");
                        checkEq(0, events.size(), "i1348/bs: unsub/other skipped");

                        // Subscribed: null guards, removed, synthetic, off-thread all skip and preserve Either.
                        setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, sleepBit);
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(null, notSafe, sp, whenDark, bedPos) == notSafe, "i1348/bs: null ad");
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, null, sp, whenDark, bedPos) == null, "i1348/bs: null outcome");
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, notSafe, null, whenDark, bedPos) == notSafe, "i1348/bs: null player");
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, notSafe, sp, whenDark, null) == notSafe, "i1348/bs: null pos");
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, notSafe, synth, whenDark, bedPos) == notSafe, "i1348/bs: synth");
                        setField(sp, net.minecraft.world.entity.Entity.class, "removalReason",
                            net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, notSafe, sp, whenDark, bedPos) == notSafe, "i1348/bs: removed");
                        setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
                        setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", new Thread("other"));
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, notSafe, sp, whenDark, bedPos) == notSafe, "i1348/bs: off-thread");
                        setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
                        checkEq(0, events.size(), "i1348/bs: all invalid gates skipped");

                        // Valid dispatch: NOT_SAFE and OK return exact Either even when backend returns cancel bits.
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, notSafe, sp, whenDark, bedPos) == notSafe,
                            "i1348/bs: NOT_SAFE returns same Either");
                        check(Mc264BlockLifecycle.handleAfterStartSleepInBed(ad, ok, sp, whenDark, bedPos) == ok,
                            "i1348/bs: OK returns same Either");
                        checkEq(2, events.size(), "i1348/bs: 2 events dispatched dedi=" + dedi);
                        checkEq(new CapturedSleep(53, 0, -12, 64, 27, HostCoreRuntime.SLEEP_RESULT_NOT_SAFE),
                            events.get(0), "i1348/bs: event 0 NOT_SAFE");
                        checkEq(new CapturedSleep(53, 0, -12, 64, 27, HostCoreRuntime.SLEEP_RESULT_OK),
                            events.get(1), "i1348/bs: event 1 OK");

                        // Issue #1379: handleFarmlandTrample gating, cancel, allow, and re-entrancy.
                        CountingFarmlandBlock farm = (CountingFarmlandBlock) alloc.invoke(unsafe, CountingFarmlandBlock.class);
                        var farmState = net.minecraft.world.level.block.Blocks.FARMLAND.defaultBlockState();
                        BlockPos farmPos = new BlockPos(-5, 63, 19);
                        final long ftWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_FARMLAND_TRAMPLE;
                        final long ftBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_FARMLAND_TRAMPLE);
                        java.util.List<CapturedTrample> tramples = new java.util.ArrayList<>();
                        boolean[] cancelNext = { false };
                        be.onDispatch = hb -> {
                            if (hb == ftWord) {
                                var f = be.currentFrame();
                                long base = com.marrow.hostcore.HostAbi.HF_COMBAT_LOOT_MAILBOX;
                                checkEq(HostCoreRuntime.FARMLAND_TRAMPLE_MAGIC, f.getInt(base), "i1379/bs: magic");
                                checkEq(1, f.getShort(base + 4L) & 0xFFFF, "i1379/bs: ver");
                                checkEq(0, f.getShort(base + 6L) & 0xFFFF, "i1379/bs: res");
                                tramples.add(new CapturedTrample(
                                    f.getInt(base + 8L), f.getInt(base + 12L), f.getInt(base + 16L),
                                    f.getInt(base + 20L), f.getLong(base + 24L),
                                    Double.longBitsToDouble(f.getLong(base + 32L))));
                                return cancelNext[0] ? com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT : 0;
                            }
                            return 0;
                        };
                        // Unsubscribed / unrelated / null adapter / off-thread -> calls turnToBaseBlock without dispatch.
                        setExtMask(rt, 0L, 0L);
                        Mc264BlockLifecycle.handleFarmlandTrample(ad, farm, sp, farmState, sl, farmPos, 2.25);
                        setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, deathBit);
                        Mc264BlockLifecycle.handleFarmlandTrample(ad, farm, sp, farmState, sl, farmPos, 2.25);
                        setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, ftBit);
                        Mc264BlockLifecycle.handleFarmlandTrample(null, farm, sp, farmState, sl, farmPos, 2.25);
                        Mc264BlockLifecycle.handleFarmlandTrample(ad, null, sp, farmState, sl, farmPos, 2.25);
                        setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", new Thread("ft-other"));
                        Mc264BlockLifecycle.handleFarmlandTrample(ad, farm, sp, farmState, sl, farmPos, 2.25);
                        setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
                        checkEq(4, farm.turnCalls, "i1379/bs: 4 pass-through turnToBaseBlock calls");
                        checkEq(0, tramples.size(), "i1379/bs: 0 dispatches on skipped gates");

                        // Allow -> dispatches and calls turnToBaseBlock.
                        cancelNext[0] = false;
                        Mc264BlockLifecycle.handleFarmlandTrample(ad, farm, sp, farmState, sl, farmPos, 2.25);
                        checkEq(5, farm.turnCalls, "i1379/bs: allow calls turnToBaseBlock");
                        checkEq(1, tramples.size(), "i1379/bs: allow dispatched");
                        checkEq(new CapturedTrample(0, -5, 63, 19, Mc264Adapter.liveEntityId(53), 2.25),
                            tramples.get(0), "i1379/bs: captured payload");

                        // Cancel -> dispatches and skips turnToBaseBlock.
                        cancelNext[0] = true;
                        Mc264BlockLifecycle.handleFarmlandTrample(ad, farm, sp, farmState, sl, farmPos, 4.5);
                        checkEq(5, farm.turnCalls, "i1379/bs: cancel skips turnToBaseBlock");
                        checkEq(2, tramples.size(), "i1379/bs: cancel dispatched");

                        // Issue #1420: .BlockBreakCommitted player/passive lifecycle, dedup, side-effect, and tool capture.
                        ad.install();
                        try {
                            BreakStubLevel bsl = (BreakStubLevel) alloc.invoke(unsafe, BreakStubLevel.class);
                            setField(bsl, net.minecraft.server.level.ServerLevel.class, "server", srv);
                            setField(bsl, net.minecraft.world.level.Level.class, "isClientSide", false);
                            setField(bsl, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);
                            bsl.blocks = new java.util.HashMap<>();
                            bsl.removeReturns = true;

                            Class<?> bspCls = defineBreakPlayerClass();
                            var bsp = (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, bspCls);
                            var fHand = bspCls.getField("mainHand");
                            var fCreative = bspCls.getField("creative");
                            var fHarvest = bspCls.getField("canHarvest");
                            var fRestricted = bspCls.getField("restricted");
                            setField(bsp, net.minecraft.world.entity.Entity.class, "id", 77);
                            setField(bsp, net.minecraft.world.entity.Entity.class, "level", bsl);
                            setField(bsp, net.minecraft.world.entity.Entity.class, "removalReason", null);
                            setField(bsp, net.minecraft.world.entity.player.Player.class, "abilities", new net.minecraft.world.entity.player.Abilities());
                            fHand.set(bsp, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_PICKAXE));
                            fCreative.setBoolean(bsp, false);
                            fHarvest.setBoolean(bsp, true);
                            fRestricted.setBoolean(bsp, false);

                            final long bbcWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_BLOCK_BREAK_COMMITTED;
                            final long bbcBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_BLOCK_BREAK_COMMITTED);
                            final var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
                            final var torch = net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState();
                            final long stoneHash = com.marrow.hostcore.Xxh64.hash("minecraft:stone");
                            final long torchHash = com.marrow.hostcore.Xxh64.hash("minecraft:torch");
                            final long pickHash = com.marrow.hostcore.Xxh64.hash("minecraft:diamond_pickaxe");
                            final int stoneId = net.minecraft.world.level.block.Block.getId(stone);
                            final int torchId = net.minecraft.world.level.block.Block.getId(torch);
                            java.util.List<CapturedBreak> breaks = new java.util.ArrayList<>();
                            int[] preBreakCalls = { 0 };
                            boolean[] cancelPreBreak = { false };
                            be.onDispatch = hb -> {
                                if (hb == com.marrow.hostcore.HostAbi.HOOK_BLOCK_BREAK) {
                                    preBreakCalls[0]++;
                                    return cancelPreBreak[0] ? com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT : 0;
                                }
                                if (hb == bbcWord) {
                                    var f = be.currentFrame();
                                    long base = com.marrow.hostcore.HostAbi.HF_COMBAT_LOOT_MAILBOX;
                                    breaks.add(new CapturedBreak(
                                        f.getInt(base + 8L), f.getInt(base + 12L), f.getInt(base + 16L),
                                        f.getInt(base + 20L), f.getInt(base + 24L), f.getInt(base + 28L),
                                        f.getInt(base + 32L), f.getInt(base + 36L),
                                        f.getLong(base + 40L), f.getLong(base + 48L)));
                                    return com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT;
                                }
                                return 0;
                            };

                            BlockPos bp = new BlockPos(10, 64, -20);
                            BlockPos tp = new BlockPos(10, 65, -20);

                            // 1. Unsubscribed -> zero dispatches.
                            setExtMask(rt, 0L, 0L);
                            bsl.blocks.put(bp, stone);
                            check(!Mc264Adapter.onBeforeDestroyBlock(bsl, bsp, bp, net.minecraft.world.level.GameType.SURVIVAL), "i1420/bs: unsub allow");
                            check(Mc264Adapter.onDestroyBlockRemove(bsl, bp, false), "i1420/bs: unsub removed");
                            Mc264Adapter.onAfterDestroyBlock();
                            Mc264Adapter.onPassiveBlockBreakCommitted(bsl, tp, torch);
                            checkEq(0, breaks.size(), "i1420/bs: unsub 0 breaks");

                            // 2. Player break (only .BlockBreakCommitted subscribed): suppresses duplicate passive at bp,
                            //    still fires side-effect passive at tp, keeps held pickaxe even after tool breaks,
                            //    and does NOT fire .BlockBreak.
                            setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, bbcBit);
                            bsl.blocks.put(bp, stone);
                            bsl.firePassiveOnRemove = true;
                            bsl.sideEffectPos = tp;
                            bsl.sideEffectState = torch;
                            check(!Mc264Adapter.onBeforeDestroyBlock(bsl, bsp, bp, net.minecraft.world.level.GameType.SURVIVAL), "i1420/bs: allow");
                            check(Mc264Adapter.onDestroyBlockRemove(bsl, bp, false), "i1420/bs: removed");
                            fHand.set(bsp, net.minecraft.world.item.ItemStack.EMPTY);
                            Mc264Adapter.onAfterDestroyBlock();
                            checkEq(0, preBreakCalls[0], "i1420/bs: .BlockBreak untouched when unsubscribed");
                            checkEq(2, breaks.size(), "i1420/bs: side-effect passive + 1 player break (no dup)");
                            checkEq(new CapturedBreak(0, 0, 10, 65, -20, 0, torchId, 0, torchHash, 0L),
                                breaks.get(0), "i1420/bs: side-effect torch passive event");
                            checkEq(new CapturedBreak(
                                HostCoreRuntime.BLOCK_BREAK_COMMITTED_FLAG_PLAYER
                                    | HostCoreRuntime.BLOCK_BREAK_COMMITTED_FLAG_CAN_HARVEST,
                                0, 10, 64, -20, 77, stoneId, 0, stoneHash, pickHash),
                                breaks.get(1), "i1420/bs: player break kept pre-break tool");

                            // 3. removeBlock returns false -> does not fire.
                            breaks.clear();
                            bsl.sideEffectPos = null;
                            bsl.blocks.put(bp, stone);
                            bsl.removeReturns = false;
                            fHand.set(bsp, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_PICKAXE));
                            check(!Mc264Adapter.onBeforeDestroyBlock(bsl, bsp, bp, net.minecraft.world.level.GameType.SURVIVAL), "i1420/bs: allow rm=false");
                            check(!Mc264Adapter.onDestroyBlockRemove(bsl, bp, false), "i1420/bs: rm=false");
                            Mc264Adapter.onAfterDestroyBlock();
                            checkEq(0, breaks.size(), "i1420/bs: rm=false does not fire");

                            // 4. playerWillDestroy removed block before removeBlock returned false -> fires once as player break.
                            bsl.blocks.put(bp, stone);
                            check(!Mc264Adapter.onBeforeDestroyBlock(bsl, bsp, bp, net.minecraft.world.level.GameType.SURVIVAL), "i1420/bs: allow pwd");
                            bsl.blocks.remove(bp);
                            Mc264Adapter.onPassiveBlockBreakCommitted(bsl, bp, stone);
                            check(!Mc264Adapter.onDestroyBlockRemove(bsl, bp, false), "i1420/bs: rm=false after pwd");
                            Mc264Adapter.onAfterDestroyBlock();
                            checkEq(1, breaks.size(), "i1420/bs: pwd removal fires once");
                            checkEq(77, breaks.get(0).playerId(), "i1420/bs: pwd removal attributed to player");

                            // 5. Adventure/spawn-protection restriction & creative sword (canDestroyBlock == false) -> no fire.
                            breaks.clear();
                            bsl.removeReturns = true;
                            bsl.blocks.put(bp, stone);
                            fRestricted.setBoolean(bsp, true);
                            check(!Mc264Adapter.onBeforeDestroyBlock(bsl, bsp, bp, net.minecraft.world.level.GameType.ADVENTURE), "i1420/bs: restricted returns false");
                            Mc264Adapter.onAfterDestroyBlock();
                            fRestricted.setBoolean(bsp, false);
                            fCreative.setBoolean(bsp, true);
                            fHand.set(bsp, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD));
                            check(!Mc264Adapter.onBeforeDestroyBlock(bsl, bsp, bp, net.minecraft.world.level.GameType.CREATIVE), "i1420/bs: creative sword returns false");
                            Mc264Adapter.onAfterDestroyBlock();
                            checkEq(0, breaks.size(), "i1420/bs: restricted/creative-sword do not fire");

                            // 6. Creative break with pickaxe sets CREATIVE flag.
                            fHand.set(bsp, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_PICKAXE));
                            check(!Mc264Adapter.onBeforeDestroyBlock(bsl, bsp, bp, net.minecraft.world.level.GameType.CREATIVE), "i1420/bs: creative allow");
                            check(Mc264Adapter.onDestroyBlockRemove(bsl, bp, false), "i1420/bs: creative removed");
                            Mc264Adapter.onAfterDestroyBlock();
                            checkEq(1, breaks.size(), "i1420/bs: creative fired once");
                            check((breaks.get(0).flags() & HostCoreRuntime.BLOCK_BREAK_COMMITTED_FLAG_CREATIVE) != 0,
                                "i1420/bs: creative flag set");

                            // 7. Cancelled by .BlockBreak -> vetoed, does not fire .BlockBreakCommitted.
                            breaks.clear();
                            fCreative.setBoolean(bsp, false);
                            bsl.blocks.put(bp, stone);
                            setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT | com.marrow.hostcore.HostAbi.HOOK_BLOCK_BREAK, bbcBit);
                            cancelPreBreak[0] = true;
                            check(Mc264Adapter.onBeforeDestroyBlock(bsl, bsp, bp, net.minecraft.world.level.GameType.SURVIVAL), "i1420/bs: vetoed by .BlockBreak");
                            checkEq(0, breaks.size(), "i1420/bs: cancelled break does not fire");
                            checkEq(0, rt.playerDestroyScopeDepth(), "i1420/bs: vetoed break leaves scope depth 0");

                            // Issue #1429: .ItemLost age, damage (pre-onDestroyed capture + GENERIC_KILL skip), void, and dedup.
                            final long ilWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ITEM_LOST;
                            final long ilBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_LOST);
                            final long diaHash = com.marrow.hostcore.Xxh64.hash("minecraft:diamond");
                            final java.util.UUID throwerUuid = new java.util.UUID(0x0102_0304_0506_0708L, 0x1112_1314_1516_1718L);
                            java.util.List<CapturedLoss> losses = new java.util.ArrayList<>();
                            be.onDispatch = hb -> {
                                if (hb == ilWord) {
                                    var f = be.currentFrame();
                                    long base = com.marrow.hostcore.HostAbi.HF_COMBAT_LOOT_MAILBOX;
                                    losses.add(new CapturedLoss(
                                        f.getByte(base + 6L) & 0xFF, f.getInt(base + 8L), f.getInt(base + 12L),
                                        f.getLong(base + 16L),
                                        Double.longBitsToDouble(f.getLong(base + 24L)),
                                        Double.longBitsToDouble(f.getLong(base + 32L)),
                                        Double.longBitsToDouble(f.getLong(base + 40L)),
                                        f.getLong(base + 48L), f.getLong(base + 56L),
                                        f.getLong(base + 64L), f.getInt(base + 72L)));
                                    return com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT;
                                }
                                return 0;
                            };
                            java.util.function.IntFunction<StubItemEntity> mkItem = id -> {
                                try {
                                    StubItemEntity ie = (StubItemEntity) alloc.invoke(unsafe, StubItemEntity.class);
                                    setField(ie, net.minecraft.world.entity.Entity.class, "id", id);
                                    setField(ie, net.minecraft.world.entity.Entity.class, "level", bsl);
                                    setField(ie, net.minecraft.world.entity.Entity.class, "position", new net.minecraft.world.phys.Vec3(3.5, 64.25, -7.75));
                                    setField(ie, net.minecraft.world.entity.Entity.class, "removalReason", null);
                                    setField(ie, net.minecraft.world.entity.Entity.class, "levelCallback", net.minecraft.world.level.entity.EntityInLevelCallback.NULL);
                                    setField(ie, net.minecraft.world.entity.Entity.class, "passengers", com.google.common.collect.ImmutableList.of());
                                    ie.stubStack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 5);
                                    ie.stubThrower = net.minecraft.world.entity.EntityReference.of(throwerUuid);
                                    return ie;
                                } catch (Exception ex) {
                                    throw new RuntimeException(ex);
                                }
                            };

                            // 1. Unsubscribed -> discards, no dispatch.
                            setExtMask(rt, 0L, 0L);
                            StubItemEntity ie0 = mkItem.apply(101);
                            Mc264PickupAnvil.onItemEntityAgeDiscard(ie0);
                            check(ie0.isRemoved() && losses.isEmpty(), "i1429/bs: unsub discards without dispatch");

                            // 2. AGE with offline thrower UUID, plus empty stack skip and already-removed skip.
                            setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, ilBit);
                            StubItemEntity ieAge = mkItem.apply(102);
                            Mc264PickupAnvil.onItemEntityAgeDiscard(ieAge);
                            check(ieAge.isRemoved() && losses.size() == 1, "i1429/bs: age fires once");
                            checkEq(new CapturedLoss(HostCoreRuntime.ITEM_LOST_AGE, 0, 5, Mc264Adapter.liveEntityId(102),
                                3.5, 64.25, -7.75, throwerUuid.getMostSignificantBits(), throwerUuid.getLeastSignificantBits(), diaHash, 0),
                                losses.get(0), "i1429/bs: age payload + offline thrower UUID");
                            Mc264PickupAnvil.onItemEntityAgeDiscard(ieAge);
                            StubItemEntity ieEmpty = mkItem.apply(103);
                            ieEmpty.stubStack = net.minecraft.world.item.ItemStack.EMPTY;
                            Mc264PickupAnvil.onItemEntityAgeDiscard(ieEmpty);
                            checkEq(1, losses.size(), "i1429/bs: already-removed and empty stack skipped");

                            // 3. DAMAGE captures stack before onDestroyed/mutation and fires after discard; GENERIC_KILL skipped.
                            var dtLookup = wl.lookupOrThrow(net.minecraft.core.registries.Registries.DAMAGE_TYPE);
                            var lavaSrc = new net.minecraft.world.damagesource.DamageSource(
                                dtLookup.getOrThrow(net.minecraft.world.damagesource.DamageTypes.LAVA));
                            var killSrc = new net.minecraft.world.damagesource.DamageSource(
                                dtLookup.getOrThrow(net.minecraft.world.damagesource.DamageTypes.GENERIC_KILL));
                            StubItemEntity ieDmg = mkItem.apply(104);
                            Mc264PickupAnvil.onItemEntityBeforeDamageDestroy(ieDmg.stubStack, ieDmg, bsl, lavaSrc);
                            ieDmg.stubStack.setCount(0); // simulate onDestroyed emptying stack
                            checkEq(1, losses.size(), "i1429/bs: damage not fired before discard");
                            Mc264PickupAnvil.onItemEntityDamageDiscard(ieDmg);
                            check(ieDmg.isRemoved() && losses.size() == 2 && losses.get(1).reason() == HostCoreRuntime.ITEM_LOST_DAMAGE
                                && losses.get(1).count() == 5, "i1429/bs: damage captured pre-onDestroyed count=5");
                            StubItemEntity ieKill = mkItem.apply(105);
                            Mc264PickupAnvil.onItemEntityBeforeDamageDestroy(ieKill.stubStack, ieKill, bsl, killSrc);
                            Mc264PickupAnvil.onItemEntityDamageDiscard(ieKill);
                            check(ieKill.isRemoved() && losses.size() == 2, "i1429/bs: GENERIC_KILL skipped");

                            // 4. VOID fires once; subsequent age discard on same tick does not double-fire.
                            StubItemEntity ieVoid = mkItem.apply(106);
                            ieVoid.stubThrower = null;
                            Mc264PickupAnvil.onEntityBelowWorldDiscard(ieVoid);
                            Mc264PickupAnvil.onEntityBelowWorldDiscard(ieVoid);
                            Mc264PickupAnvil.onItemEntityAgeDiscard(ieVoid);
                            check(ieVoid.isRemoved() && losses.size() == 3
                                && losses.get(2).reason() == HostCoreRuntime.ITEM_LOST_VOID
                                && losses.get(2).throwerHi() == 0L && losses.get(2).throwerLo() == 0L,
                                "i1429/bs: void fires once with zero thrower");

                            // 5. Off-thread skipped.
                            StubItemEntity ieOff = mkItem.apply(107);
                            setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", new Thread("il-other"));
                            Mc264PickupAnvil.onEntityBelowWorldDiscard(ieOff);
                            setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
                            check(ieOff.isRemoved() && losses.size() == 3, "i1429/bs: off-thread skipped");

                            // Issue #1482: .ChatMessage strict JSON component parser, sync ops, and withUnsignedContent.
                            var regOps = wl.createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
                            var showItemJson = "{\"text\":\"look at \",\"extra\":[{\"text\":\"[Sword]\",\"color\":\"aqua\","
                                + "\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:diamond_sword\",\"count\":1,"
                                + "\"components\":{\"minecraft:enchantments\":{\"minecraft:sharpness\":5}}}}]}";
                            var parsedItem = Mc264PlayerOps.parseChatMessageJsonComponent(regOps, showItemJson, null);
                            check(parsedItem != null && "look at [Sword]".equals(parsedItem.getString()),
                                "i1482/bs: enchanted show_item hover accepted");
                            check(Mc264PlayerOps.parseChatMessageJsonComponent(regOps,
                                "{\"text\":\"hi\",\"hover_event\":{\"action\":\"show_text\",\"value\":\"tip\"}}", null) != null,
                                "i1482/bs: show_text hover accepted");
                            // Rejected cases: all click_event, legacy hoverEvent, nbt/selector/score, NUL, unknown item, >16 KiB.
                            for (String badJson : new String[] {
                                "",
                                "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}",
                                "{\"text\":\"x\",\"click_event\":{\"action\":\"open_file\",\"path\":\"/etc/passwd\"}}",
                                "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://example.com\"}}",
                                "{\"text\":\"x\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\"}}",
                                "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:diamond\",\"components\":{\"minecraft:custom_name\":{\"text\":\"b\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}}}}",
                                "{\"text\":\"x\",\"hoverEvent\":{\"action\":\"show_text\",\"value\":\"hi\"}}",
                                "{\"selector\":\"@a\"}",
                                "{\"score\":{\"name\":\"@p\",\"objective\":\"x\"}}",
                                "{\"nbt\":\"a\",\"entity\":\"@p\"}",
                                "{\"text\":\"a\\u0000b\"}",
                                "{\"text\":\"a\0b\"}",
                                "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:does_not_exist\"}}",
                                "{\"text\":\"" + "a".repeat(16_384) + "\"}"
                            }) {
                                check(Mc264PlayerOps.parseChatMessageJsonComponent(regOps, badJson, null) == null,
                                    "i1482/bs: rejected unsafe/invalid JSON len=" + badJson.length());
                            }
                            // Verify syncChatMessageText (UTF-8 boundary) + syncChatMessageSet (stage/commit/rollback) + withUnsignedContent.
                            final long cmWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_CHAT_MESSAGE;
                            final long cmBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_CHAT_MESSAGE);
                            setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, cmBit);
                            be.onDispatch = hb -> {
                                if (hb == cmWord) {
                                    byte[] probe = new byte[4];
                                    checkEq(4, Mc264PlayerOps.syncChatMessageText(srv, 0, probe, 4), "i1482/bs: probe rc");
                                    int tot = (probe[0] & 0xFF) | ((probe[1] & 0xFF) << 8);
                                    checkEq(6, tot, "i1482/bs: probe total 6");
                                    byte[] trunc = new byte[8]; // 4 hdr + 4 body (stops mid 2-byte e-acute)
                                    int trc = Mc264PlayerOps.syncChatMessageText(srv, 0, trunc, 8);
                                    checkEq(7, trc, "i1482/bs: utf8 boundary stops at 3 bytes");
                                    byte[] sOut = new byte[1];
                                    byte[] stg = ("\0{\"text\":\"decorated\",\"color\":\"gold\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                                    checkEq(1, Mc264PlayerOps.syncChatMessageSet(null, ad, stg, stg.length, sOut, 1), "i1482/bs: stage rc");
                                    checkEq(1, sOut[0], "i1482/bs: stage ok");
                                    checkEq(1, Mc264PlayerOps.syncChatMessageSet(null, ad, new byte[] { 1 }, 1, sOut, 1), "i1482/bs: commit rc");
                                    checkEq(1, sOut[0], "i1482/bs: commit ok");
                                    byte[] stgBad = ("\0{\"text\":\"trapped\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                                    Mc264PlayerOps.syncChatMessageSet(null, ad, stgBad, stgBad.length, sOut, 1);
                                    Mc264PlayerOps.syncChatMessageSet(null, ad, new byte[] { 2 }, 1, sOut, 1);
                                }
                                return 0;
                            };
                            var origMsg = net.minecraft.network.chat.PlayerChatMessage.unsigned(throwerUuid, "hi \u00e9!");
                            var cmOut = rt.dispatchChatMessage(0, 77, origMsg.signedContent().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            check(cmOut != null && !cmOut.cancelled() && cmOut.overrideComponent() instanceof net.minecraft.network.chat.Component,
                                "i1482/bs: outcome has committed Component");
                            var decMsg = origMsg.withUnsignedContent((net.minecraft.network.chat.Component) cmOut.overrideComponent());
                            checkEq("hi \u00e9!", decMsg.signedContent(), "i1482/bs: signedContent preserved");
                            checkEq("decorated", decMsg.decoratedContent().getString(), "i1482/bs: decoratedContent updated");

                            // Issue #1484: Mc264StackClicks snapshot, suppression, tag reload, and self-dispatch skip.
                            try {
                                Mc264StackClicks.reset();
                                check(!Mc264StackClicks.isActive(), "i1484/bs: inactive after reset");
                                var scDefs = new com.marrow.hostcore.McntExtDir.StackClickDef[] {
                                    new com.marrow.hostcore.McntExtDir.StackClickDef(
                                        com.marrow.hostcore.Xxh64.hash("minecraft:shulker_box"), "minecraft:shulker_box", false),
                                    new com.marrow.hostcore.McntExtDir.StackClickDef(
                                        com.marrow.hostcore.Xxh64.hash("minecraft:leather_leggings"), "minecraft:leather_leggings", false),
                                    new com.marrow.hostcore.McntExtDir.StackClickDef(
                                        com.marrow.hostcore.Xxh64.hash("#minecraft:foot_armor"), "#minecraft:foot_armor", true)
                                };
                                Mc264StackClicks.apply(scDefs);
                                check(Mc264StackClicks.isActive(), "i1484/bs: active after apply");
                                check(Mc264StackClicks.matches(net.minecraft.world.item.Items.SHULKER_BOX), "i1484/bs: matches shulker_box");
                                check(Mc264StackClicks.matches(net.minecraft.world.item.Items.LEATHER_LEGGINGS), "i1484/bs: matches leather_leggings");
                                check(!Mc264StackClicks.matches(net.minecraft.world.item.Items.DIAMOND), "i1484/bs: skips unlisted diamond");
                                check(!Mc264StackClicks.matches(net.minecraft.world.item.Items.AIR), "i1484/bs: skips air");
                                Mc264StackClicks.onTagsUpdated();
                                check(Mc264StackClicks.matches(net.minecraft.world.item.Items.SHULKER_BOX), "i1484/bs: survives tag reload");
                                // Self-dispatching MarrowItem is excluded.
                                MarrowItem miStub = (MarrowItem) alloc.invoke(unsafe, MarrowItem.class);
                                check(Mc264StackClicks.isSelfDispatchingMarrowItem(miStub), "i1484/bs: MarrowItem self-dispatching");
                                check(!Mc264StackClicks.matches(miStub), "i1484/bs: MarrowItem never matched");
                                // Vanilla fallthrough when no player/result.
                                var sbStack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX);
                                check(!Mc264StackClicks.onOverrideStackedOnOther(
                                    net.minecraft.world.item.Items.SHULKER_BOX, sbStack, null,
                                    net.minecraft.world.inventory.ClickAction.SECONDARY, null),
                                    "i1484/bs: falls through to vanilla Item.overrideStackedOnOther");
                                // Remote vanilla suppression & restore.
                                Mc264StackClicks.suppressForRemoteVanilla();
                                check(!Mc264StackClicks.isActive() && Mc264StackClicks.isSuppressedForRemoteVanilla(),
                                    "i1484/bs: suppressed on remote vanilla");
                                Mc264StackClicks.clearRemoteVanillaSuppression(scDefs);
                                check(Mc264StackClicks.isActive() && Mc264StackClicks.matches(net.minecraft.world.item.Items.SHULKER_BOX),
                                    "i1484/bs: restored after suppression cleared");
                                Mc264StackClicks.revertToVanilla();
                                check(!Mc264StackClicks.isActive(), "i1484/bs: cleared on revertToVanilla");
                            } finally {
                                Mc264StackClicks.reset();
                            }
                            // Issue #1645: Mc264ItemUses snapshot, suppression, tag reload, and self-dispatch skip.
                            try {
                                Mc264ItemUses.reset();
                                var iuDefs = new com.marrow.hostcore.McntExtDir.ItemUseDef[] {
                                    new com.marrow.hostcore.McntExtDir.ItemUseDef(
                                        com.marrow.hostcore.Xxh64.hash("minecraft:bowl"), "minecraft:bowl", false),
                                    new com.marrow.hostcore.McntExtDir.ItemUseDef(
                                        com.marrow.hostcore.Xxh64.hash("minecraft:flint_and_steel"), "minecraft:flint_and_steel", false)
                                };
                                Mc264ItemUses.apply(iuDefs);
                                check(Mc264ItemUses.isActive(), "i1645/bs: active after apply");
                                check(Mc264ItemUses.matches(net.minecraft.world.item.Items.BOWL), "i1645/bs: matches bowl");
                                check(Mc264ItemUses.matches(net.minecraft.world.item.Items.FLINT_AND_STEEL), "i1645/bs: matches flint_and_steel");
                                check(!Mc264ItemUses.matches(net.minecraft.world.item.Items.SNOWBALL), "i1645/bs: skips unlisted snowball");
                                check(!Mc264ItemUses.matches(net.minecraft.world.item.Items.AIR), "i1645/bs: skips air");
                                Mc264ItemUses.onTagsUpdated();
                                check(Mc264ItemUses.matches(net.minecraft.world.item.Items.BOWL), "i1645/bs: survives tag reload");
                                MarrowItem miStub2 = (MarrowItem) alloc.invoke(unsafe, MarrowItem.class);
                                check(!Mc264ItemUses.matches(miStub2), "i1645/bs: skips MarrowItem");
                                Mc264ItemUses.suppressForRemoteVanilla();
                                check(!Mc264ItemUses.isActive() && Mc264ItemUses.isSuppressedForRemoteVanilla(), "i1645/bs: suppressed");
                                Mc264ItemUses.clearRemoteVanillaSuppression(iuDefs);
                                check(Mc264ItemUses.isActive() && Mc264ItemUses.matches(net.minecraft.world.item.Items.BOWL), "i1645/bs: restored");
                                Mc264ItemUses.revertToVanilla();
                                check(!Mc264ItemUses.isActive(), "i1645/bs: reverted");
                            } finally {
                                Mc264ItemUses.reset();
                            }
                            // Issue #1722: Mc264ItemBreaks snapshot, suppression, tag reload, and self-dispatch skip.
                            try {
                                Mc264ItemBreaks.reset();
                                var ibDefs = new com.marrow.hostcore.McntExtDir.ItemBreakDef[] {
                                    new com.marrow.hostcore.McntExtDir.ItemBreakDef(
                                        com.marrow.hostcore.Xxh64.hash("minecraft:golden_sword"), "minecraft:golden_sword", false),
                                    new com.marrow.hostcore.McntExtDir.ItemBreakDef(
                                        com.marrow.hostcore.Xxh64.hash("minecraft:leather_leggings"), "minecraft:leather_leggings", false)
                                };
                                Mc264ItemBreaks.apply(ibDefs);
                                check(Mc264ItemBreaks.isActive(), "i1722/bs: active");
                                checkEq(37, Mc264WorldOps.encodeBrokenSlot(null, net.minecraft.world.entity.EquipmentSlot.FEET), "i1722: feet -> 37");
                                checkEq(38, Mc264WorldOps.encodeBrokenSlot(null, net.minecraft.world.entity.EquipmentSlot.LEGS), "i1722: legs -> 38");
                                checkEq(39, Mc264WorldOps.encodeBrokenSlot(null, net.minecraft.world.entity.EquipmentSlot.CHEST), "i1722: chest -> 39");
                                checkEq(40, Mc264WorldOps.encodeBrokenSlot(null, net.minecraft.world.entity.EquipmentSlot.HEAD), "i1722: head -> 40");
                                checkEq(41, Mc264WorldOps.encodeBrokenSlot(null, net.minecraft.world.entity.EquipmentSlot.OFFHAND), "i1722: offhand -> 41");
                                check(Mc264ItemBreaks.matches(net.minecraft.world.item.Items.GOLDEN_SWORD), "i1722/bs: matches golden_sword");
                                check(Mc264ItemBreaks.matches(net.minecraft.world.item.Items.LEATHER_LEGGINGS), "i1722/bs: matches leather_leggings");
                                check(!Mc264ItemBreaks.matches(net.minecraft.world.item.Items.IRON_SWORD), "i1722/bs: skips unlisted iron_sword");
                                check(!Mc264ItemBreaks.matches(net.minecraft.world.item.Items.AIR), "i1722/bs: skips air");
                                Mc264ItemBreaks.onTagsUpdated();
                                check(Mc264ItemBreaks.matches(net.minecraft.world.item.Items.GOLDEN_SWORD), "i1722/bs: survives tag reload");
                                MarrowItem miStub3 = (MarrowItem) alloc.invoke(unsafe, MarrowItem.class);
                                check(!Mc264ItemBreaks.matches(miStub3), "i1722/bs: skips MarrowItem");
                                Mc264ItemBreaks.suppressForRemoteVanilla();
                                check(!Mc264ItemBreaks.isActive(), "i1722/bs: suppressed");
                                Mc264ItemBreaks.clearRemoteVanillaSuppression(ibDefs);
                                check(Mc264ItemBreaks.isActive() && Mc264ItemBreaks.matches(net.minecraft.world.item.Items.GOLDEN_SWORD), "i1722/bs: restored");
                                Mc264ItemBreaks.revertToVanilla();
                                check(!Mc264ItemBreaks.isActive(), "i1722/bs: reverted");
                            } finally {
                                Mc264ItemBreaks.reset();
                            }
                            // Issue #1799: apply() and matches() with #tag (and mixed #tag + plain item ID)
                            // must not crash when MappedRegistry tags are unbound, must keep snapshotDirty
                            // until tags bind, and must resolve tag members once bound (all 3 classes).
                            {
                                var itemReg = (net.minecraft.core.MappedRegistry<net.minecraft.world.item.Item>)
                                    net.minecraft.core.registries.BuiltInRegistries.ITEM;
                                var blockReg = (net.minecraft.core.MappedRegistry<net.minecraft.world.level.block.Block>)
                                    net.minecraft.core.registries.BuiltInRegistries.BLOCK;
                                java.lang.reflect.Field allTagsF =
                                    net.minecraft.core.MappedRegistry.class.getDeclaredField("allTags");
                                allTagsF.setAccessible(true);
                                Class<?> tagSetCls = Class.forName("net.minecraft.core.MappedRegistry$TagSet");
                                java.lang.reflect.Method unboundM = tagSetCls.getDeclaredMethod("unbound");
                                unboundM.setAccessible(true);
                                Object prevItemTags = allTagsF.get(itemReg);
                                Object prevBlockTags = allTagsF.get(blockReg);
                                var hoesTag = net.minecraft.tags.TagKey.create(
                                    net.minecraft.core.registries.Registries.ITEM,
                                    net.minecraft.resources.Identifier.parse("minecraft:hoes"));
                                try {
                                    allTagsF.set(itemReg, unboundM.invoke(null));
                                    allTagsF.set(blockReg, unboundM.invoke(null));
                                    boolean threwUnbound = false;
                                    try {
                                        itemReg.get(hoesTag);
                                    } catch (IllegalStateException expected) {
                                        threwUnbound = true;
                                    }
                                    check(threwUnbound, "i1799/bs: ITEM registry is genuinely unbound");
                                    check(Mc264BlockFacts.buildMtl1() == null, "i1799/bs: buildMtl1 returns null when BLOCK tags unbound");
                                    check(MarrowTagCookingRecipes.resolveFirstItem(hoesTag) == null, "i1799/bs: resolveFirstItem null when unbound");

                                    long hHoes = com.marrow.hostcore.Xxh64.hash("#minecraft:hoes");
                                    Mc264ItemUses.apply(new com.marrow.hostcore.McntExtDir.ItemUseDef[] {
                                        new com.marrow.hostcore.McntExtDir.ItemUseDef(hHoes, "#minecraft:hoes", true),
                                        new com.marrow.hostcore.McntExtDir.ItemUseDef(
                                            com.marrow.hostcore.Xxh64.hash("minecraft:bowl"), "minecraft:bowl", false)
                                    });
                                    Mc264StackClicks.apply(new com.marrow.hostcore.McntExtDir.StackClickDef[] {
                                        new com.marrow.hostcore.McntExtDir.StackClickDef(hHoes, "#minecraft:hoes", true),
                                        new com.marrow.hostcore.McntExtDir.StackClickDef(
                                            com.marrow.hostcore.Xxh64.hash("minecraft:shulker_box"), "minecraft:shulker_box", false)
                                    });
                                    Mc264ItemBreaks.apply(new com.marrow.hostcore.McntExtDir.ItemBreakDef[] {
                                        new com.marrow.hostcore.McntExtDir.ItemBreakDef(hHoes, "#minecraft:hoes", true),
                                        new com.marrow.hostcore.McntExtDir.ItemBreakDef(
                                            com.marrow.hostcore.Xxh64.hash("minecraft:golden_sword"), "minecraft:golden_sword", false)
                                    });
                                    check(Mc264ItemUses.isActive() && Mc264ItemUses.isSnapshotDirty(), "i1799/bs: ItemUses lazy on apply");
                                    check(Mc264StackClicks.isActive() && Mc264StackClicks.isSnapshotDirty(), "i1799/bs: StackClicks lazy on apply");
                                    check(Mc264ItemBreaks.isActive() && Mc264ItemBreaks.isSnapshotDirty(), "i1799/bs: ItemBreaks lazy on apply");

                                    // Calling matches() before tags bind resolves plain IDs, skips unbound tag, keeps dirty.
                                    check(Mc264ItemUses.matches(net.minecraft.world.item.Items.BOWL)
                                        && !Mc264ItemUses.matches(net.minecraft.world.item.Items.IRON_HOE)
                                        && Mc264ItemUses.isSnapshotDirty(), "i1799/bs: ItemUses unbound matches + stays dirty");
                                    check(Mc264StackClicks.matches(net.minecraft.world.item.Items.SHULKER_BOX)
                                        && !Mc264StackClicks.matches(net.minecraft.world.item.Items.IRON_HOE)
                                        && Mc264StackClicks.isSnapshotDirty(), "i1799/bs: StackClicks unbound matches + stays dirty");
                                    check(Mc264ItemBreaks.matches(net.minecraft.world.item.Items.GOLDEN_SWORD)
                                        && !Mc264ItemBreaks.matches(net.minecraft.world.item.Items.IRON_HOE)
                                        && Mc264ItemBreaks.isSnapshotDirty(), "i1799/bs: ItemBreaks unbound matches + stays dirty");

                                    // Bind #minecraft:hoes -> [iron_hoe] and confirm all three resolve it and clear dirty.
                                    itemReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                                        net.minecraft.core.registries.Registries.ITEM,
                                        java.util.Map.of(hoesTag, java.util.List.of(
                                            itemReg.wrapAsHolder(net.minecraft.world.item.Items.IRON_HOE))))).apply();
                                    check(Mc264ItemUses.matches(net.minecraft.world.item.Items.IRON_HOE)
                                        && Mc264ItemUses.matches(net.minecraft.world.item.Items.BOWL)
                                        && !Mc264ItemUses.matches(net.minecraft.world.item.Items.DIAMOND)
                                        && !Mc264ItemUses.isSnapshotDirty(), "i1799/bs: ItemUses resolves bound tag");
                                    check(Mc264StackClicks.matches(net.minecraft.world.item.Items.IRON_HOE)
                                        && Mc264StackClicks.matches(net.minecraft.world.item.Items.SHULKER_BOX)
                                        && !Mc264StackClicks.matches(net.minecraft.world.item.Items.DIAMOND)
                                        && !Mc264StackClicks.isSnapshotDirty(), "i1799/bs: StackClicks resolves bound tag");
                                    check(Mc264ItemBreaks.matches(net.minecraft.world.item.Items.IRON_HOE)
                                        && Mc264ItemBreaks.matches(net.minecraft.world.item.Items.GOLDEN_SWORD)
                                        && !Mc264ItemBreaks.matches(net.minecraft.world.item.Items.DIAMOND)
                                        && !Mc264ItemBreaks.isSnapshotDirty(), "i1799/bs: ItemBreaks resolves bound tag");
                                    check(MarrowTagCookingRecipes.resolveFirstItem(hoesTag) == net.minecraft.world.item.Items.IRON_HOE,
                                        "i1799/bs: resolveFirstItem resolves bound tag");

                                    // Server updateComponentsAndStaticRegistryTags tail hook marks all three dirty.
                                    Mc264WorldOps.onAfterServerComponentsReload();
                                    check(Mc264ItemUses.isSnapshotDirty()
                                        && Mc264StackClicks.isSnapshotDirty()
                                        && Mc264ItemBreaks.isSnapshotDirty(),
                                        "i1799/bs: onAfterServerComponentsReload marks all 3 dirty");
                                } finally {
                                    allTagsF.set(itemReg, prevItemTags);
                                    allTagsF.set(blockReg, prevBlockTags);
                                    Mc264ItemUses.reset();
                                    Mc264StackClicks.reset();
                                    Mc264ItemBreaks.reset();
                                }
                            }
                            // Issue #1851: Mc264EntityAdds lazy compilation, unbound ENTITY_TYPE tag guard,
                            // tag binding, PLAYER exclusion (even via tag), Mob/Player instance skip, and reload/suppression.
                            {
                                var entReg = (net.minecraft.core.MappedRegistry<net.minecraft.world.entity.EntityType<?>>)
                                    net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE;
                                java.lang.reflect.Field allTagsF =
                                    net.minecraft.core.MappedRegistry.class.getDeclaredField("allTags");
                                allTagsF.setAccessible(true);
                                Class<?> tagSetCls = Class.forName("net.minecraft.core.MappedRegistry$TagSet");
                                java.lang.reflect.Method unboundM = tagSetCls.getDeclaredMethod("unbound");
                                unboundM.setAccessible(true);
                                Object prevEntTags = allTagsF.get(entReg);
                                var boatTag = net.minecraft.tags.TagKey.create(
                                    net.minecraft.core.registries.Registries.ENTITY_TYPE,
                                    net.minecraft.resources.Identifier.parse("minecraft:boat"));
                                try {
                                    allTagsF.set(entReg, unboundM.invoke(null));
                                    var eaDefs = new com.marrow.hostcore.McntExtDir.EntityAddDef[] {
                                        new com.marrow.hostcore.McntExtDir.EntityAddDef(
                                            com.marrow.hostcore.Xxh64.hash("minecraft:tnt"), "minecraft:tnt", false),
                                        new com.marrow.hostcore.McntExtDir.EntityAddDef(
                                            com.marrow.hostcore.Xxh64.hash("#minecraft:boat"), "#minecraft:boat", true),
                                        new com.marrow.hostcore.McntExtDir.EntityAddDef(
                                            com.marrow.hostcore.Xxh64.hash("minecraft:player"), "minecraft:player", false)
                                    };
                                    Mc264EntityAdds.apply(eaDefs);
                                    check(Mc264EntityAdds.isActive() && Mc264EntityAdds.isSnapshotDirty(), "i1851/bs: lazy on apply");
                                    check(Mc264EntityAdds.matches(net.minecraft.world.entity.EntityTypes.TNT)
                                        && !Mc264EntityAdds.matches(net.minecraft.world.entity.EntityTypes.OAK_BOAT)
                                        && !Mc264EntityAdds.matches(net.minecraft.world.entity.EntityTypes.PLAYER)
                                        && Mc264EntityAdds.isSnapshotDirty(), "i1851/bs: unbound matches plain ID + stays dirty");
                                    // Bind #minecraft:boat -> [oak_boat, player]; PLAYER must still be excluded!
                                    entReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                                        net.minecraft.core.registries.Registries.ENTITY_TYPE,
                                        java.util.Map.of(boatTag, java.util.List.of(
                                            entReg.wrapAsHolder(net.minecraft.world.entity.EntityTypes.OAK_BOAT),
                                            entReg.wrapAsHolder(net.minecraft.world.entity.EntityTypes.PLAYER))))).apply();
                                    check(Mc264EntityAdds.matches(net.minecraft.world.entity.EntityTypes.OAK_BOAT)
                                        && Mc264EntityAdds.matches(net.minecraft.world.entity.EntityTypes.TNT)
                                        && !Mc264EntityAdds.matches(net.minecraft.world.entity.EntityTypes.PLAYER)
                                        && !Mc264EntityAdds.matches(net.minecraft.world.entity.EntityTypes.ARROW)
                                        && !Mc264EntityAdds.isSnapshotDirty(), "i1851/bs: bound tag resolves & excludes PLAYER");
                                    // Mob and Player instances are always skipped by matchesEntity.
                                    var mobStub = (net.minecraft.world.entity.Mob) alloc.invoke(unsafe, MarrowEntity.class);
                                    var plrStub = (net.minecraft.world.entity.player.Player) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
                                    check(!Mc264EntityAdds.matchesEntity(mobStub) && !Mc264EntityAdds.matchesEntity(plrStub),
                                        "i1851/bs: matchesEntity skips Mob and Player");
                                    Mc264CollisionPolicy.onTagsUpdated();
                                    check(Mc264EntityAdds.isSnapshotDirty(), "i1851/bs: onTagsUpdated marks dirty");
                                    Mc264EntityAdds.suppressForRemoteVanilla();
                                    check(!Mc264EntityAdds.isActive() && Mc264EntityAdds.isSuppressedForRemoteVanilla(), "i1851/bs: suppressed");
                                    Mc264EntityAdds.clearRemoteVanillaSuppression(eaDefs);
                                    check(Mc264EntityAdds.isActive() && Mc264EntityAdds.matches(net.minecraft.world.entity.EntityTypes.TNT), "i1851/bs: restored");
                                    Mc264EntityAdds.revertToVanilla();
                                    check(!Mc264EntityAdds.isActive(), "i1851/bs: reverted");
                                } finally {
                                    allTagsF.set(entReg, prevEntTags);
                                    Mc264EntityAdds.reset();
                                }
                            }
                            // Issue #2018: Mc264PlantSupport lazy compilation, unbound BLOCK tag safety,
                            // exact ID + #tag rules, Level vs WorldGenRegion, additive-only, DoublePlantBlock upper half,
                            // tag reload, remote-vanilla suppression, and reset().
                            {
                                var blkReg = (net.minecraft.core.MappedRegistry<net.minecraft.world.level.block.Block>)
                                    net.minecraft.core.registries.BuiltInRegistries.BLOCK;
                                java.lang.reflect.Field allTagsF =
                                    net.minecraft.core.MappedRegistry.class.getDeclaredField("allTags");
                                allTagsF.setAccessible(true);
                                Class<?> tagSetCls = Class.forName("net.minecraft.core.MappedRegistry$TagSet");
                                java.lang.reflect.Method unboundM = tagSetCls.getDeclaredMethod("unbound");
                                unboundM.setAccessible(true);
                                Object prevBlkTags = allTagsF.get(blkReg);
                                var flowersTag = net.minecraft.tags.TagKey.create(
                                    net.minecraft.core.registries.Registries.BLOCK,
                                    net.minecraft.resources.Identifier.parse("minecraft:flowers"));
                                var leavesTag = net.minecraft.tags.TagKey.create(
                                    net.minecraft.core.registries.Registries.BLOCK,
                                    net.minecraft.resources.Identifier.parse("minecraft:leaves"));
                                try {
                                    allTagsF.set(blkReg, unboundM.invoke(null));
                                    var plsDefs = new com.marrow.hostcore.McntExtDir.PlantSupportDef[] {
                                        new com.marrow.hostcore.McntExtDir.PlantSupportDef(
                                            com.marrow.hostcore.Xxh64.hash("minecraft:oak_sapling"),
                                            com.marrow.hostcore.Xxh64.hash("minecraft:stone"),
                                            "minecraft:oak_sapling", "minecraft:stone", false, false),
                                        new com.marrow.hostcore.McntExtDir.PlantSupportDef(
                                            com.marrow.hostcore.Xxh64.hash("#minecraft:flowers"),
                                            com.marrow.hostcore.Xxh64.hash("#minecraft:leaves"),
                                            "#minecraft:flowers", "#minecraft:leaves", true, true),
                                        new com.marrow.hostcore.McntExtDir.PlantSupportDef(
                                            com.marrow.hostcore.Xxh64.hash("minecraft:poppy"),
                                            com.marrow.hostcore.Xxh64.hash("minecraft:stone"),
                                            "minecraft:poppy", "minecraft:stone", false, false)
                                    };
                                    Mc264PlantSupport.apply(plsDefs);
                                    check(Mc264PlantSupport.isActive() && Mc264PlantSupport.isSnapshotDirty(),
                                        "i2018/bs: lazy on apply");
                                    // Unbound BLOCK tags do not throw; exact ID rules already work and snapshot stays dirty.
                                    check(Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.OAK_SAPLING,
                                            net.minecraft.world.level.block.Blocks.STONE)
                                        && !Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.POPPY,
                                            net.minecraft.world.level.block.Blocks.OAK_LEAVES)
                                        && Mc264PlantSupport.isSnapshotDirty(),
                                        "i2018/bs: unbound tags safe, exact ID works, stays dirty");

                                    // Bind #minecraft:flowers -> [poppy, sunflower, air], #minecraft:leaves -> [oak_leaves, air].
                                    blkReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                                        net.minecraft.core.registries.Registries.BLOCK,
                                        java.util.Map.of(
                                            flowersTag, java.util.List.of(
                                                blkReg.wrapAsHolder(net.minecraft.world.level.block.Blocks.POPPY),
                                                blkReg.wrapAsHolder(net.minecraft.world.level.block.Blocks.SUNFLOWER),
                                                blkReg.wrapAsHolder(net.minecraft.world.level.block.Blocks.AIR)),
                                            leavesTag, java.util.List.of(
                                                blkReg.wrapAsHolder(net.minecraft.world.level.block.Blocks.OAK_LEAVES),
                                                blkReg.wrapAsHolder(net.minecraft.world.level.block.Blocks.AIR))))).apply();

                                    check(Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.POPPY,
                                            net.minecraft.world.level.block.Blocks.OAK_LEAVES)
                                        && Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.POPPY,
                                            net.minecraft.world.level.block.Blocks.STONE)
                                        && Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.SUNFLOWER,
                                            net.minecraft.world.level.block.Blocks.OAK_LEAVES)
                                        && !Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.SUNFLOWER,
                                            net.minecraft.world.level.block.Blocks.STONE)
                                        && !Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.DANDELION,
                                            net.minecraft.world.level.block.Blocks.OAK_LEAVES)
                                        && !Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.POPPY,
                                            net.minecraft.world.level.block.Blocks.AIR)
                                        && !Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.AIR,
                                            net.minecraft.world.level.block.Blocks.OAK_LEAVES)
                                        && !Mc264PlantSupport.isSnapshotDirty(),
                                        "i2018/bs: bound tags resolve, COW soil sets stay isolated, AIR excluded");

                                    // Level vs WorldGenRegion + additive-only.
                                    var pLevel = (PlantStubLevel) alloc.invoke(unsafe, PlantStubLevel.class);
                                    pLevel.blocks = new java.util.HashMap<>();
                                    var pos = new net.minecraft.core.BlockPos(4, 65, 4);
                                    pLevel.blocks.put(pos.below(), net.minecraft.world.level.block.Blocks.OAK_LEAVES.defaultBlockState());
                                    var poppyState = net.minecraft.world.level.block.Blocks.POPPY.defaultBlockState();
                                    var dandState = net.minecraft.world.level.block.Blocks.DANDELION.defaultBlockState();
                                    var wgr = (net.minecraft.server.level.WorldGenRegion)
                                        alloc.invoke(unsafe, net.minecraft.server.level.WorldGenRegion.class);
                                    check(Mc264PlantSupport.filterVegetationCanSurvive(false, poppyState, pLevel, pos),
                                        "i2018/bs: allowed in Level on matching soil");
                                    check(!Mc264PlantSupport.filterVegetationCanSurvive(false, poppyState, wgr, pos),
                                        "i2018/bs: skipped in WorldGenRegion");
                                    check(!Mc264PlantSupport.filterVegetationCanSurvive(false, dandState, pLevel, pos),
                                        "i2018/bs: unmatched plant stays false");
                                    check(Mc264PlantSupport.filterVegetationCanSurvive(true, dandState, pLevel, pos),
                                        "i2018/bs: additive only (true stays true in Level)");
                                    check(Mc264PlantSupport.filterVegetationCanSurvive(true, dandState, wgr, pos),
                                        "i2018/bs: additive only (true stays true in WorldGenRegion)");

                                    // DoublePlantBlock upper half checks lower half directly (never soil / super.canSurvive).
                                    var sunLower = net.minecraft.world.level.block.Blocks.SUNFLOWER.defaultBlockState()
                                        .setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF,
                                            net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER);
                                    var sunUpper = net.minecraft.world.level.block.Blocks.SUNFLOWER.defaultBlockState()
                                        .setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF,
                                            net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
                                    check(!sunUpper.canSurvive(pLevel, pos),
                                        "i2018/bs: DoublePlantBlock upper half refuses oak_leaves directly below");
                                    check(Mc264PlantSupport.filterVegetationCanSurvive(false, sunLower, pLevel, pos),
                                        "i2018/bs: DoublePlantBlock lower half allowed on oak_leaves");
                                    pLevel.blocks.put(pos.below(), sunLower);
                                    check(sunUpper.canSurvive(pLevel, pos),
                                        "i2018/bs: DoublePlantBlock upper half accepts matching lower half");

                                    // Tag reload, remote-vanilla suppression, revert, and reset.
                                    Mc264CollisionPolicy.onTagsUpdated();
                                    check(Mc264PlantSupport.isSnapshotDirty(), "i2018/bs: onTagsUpdated marks dirty");
                                    Mc264PlantSupport.suppressForRemoteVanilla();
                                    check(!Mc264PlantSupport.isActive() && Mc264PlantSupport.isSuppressedForRemoteVanilla(),
                                        "i2018/bs: suppressed for remote vanilla");
                                    Mc264PlantSupport.clearRemoteVanillaSuppression(plsDefs);
                                    check(Mc264PlantSupport.isActive() && Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.OAK_SAPLING,
                                            net.minecraft.world.level.block.Blocks.STONE),
                                        "i2018/bs: restored after suppression");
                                    Mc264PlantSupport.revertToVanilla();
                                    check(!Mc264PlantSupport.isActive(), "i2018/bs: reverted");
                                    Mc264PlantSupport.apply(plsDefs);
                                    Mc264PlantSupport.reset();
                                    check(!Mc264PlantSupport.isActive() && !Mc264PlantSupport.isSuppressedForRemoteVanilla()
                                        && !Mc264PlantSupport.allows(
                                            net.minecraft.world.level.block.Blocks.OAK_SAPLING,
                                            net.minecraft.world.level.block.Blocks.STONE),
                                        "i2018/bs: reset clears state");
                                } finally {
                                    allTagsF.set(blkReg, prevBlkTags);
                                    Mc264PlantSupport.reset();
                                }
                            }
                        } finally {
                            ad.uninstall();
                        }

                        // Issue #1447: handleMonsterPreventsRest gating and true->false / false->true flips.
                        var zombie = (net.minecraft.world.entity.monster.zombie.Zombie)
                            alloc.invoke(unsafe, net.minecraft.world.entity.monster.zombie.Zombie.class);
                        setField(zombie, net.minecraft.world.entity.Entity.class, "id", 91);
                        setField(zombie, net.minecraft.world.entity.Entity.class, "level", sl);
                        setField(zombie, net.minecraft.world.entity.Entity.class, "removalReason", null);
                        final long mrWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_MONSTER_PREVENTS_REST;
                        final long mrBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_MONSTER_PREVENTS_REST);
                        int[] mrCalls = { 0 };
                        boolean[] mrReply = { false };
                        be.onDispatch = hb -> {
                            if (hb == mrWord) {
                                mrCalls[0]++;
                                var f = be.currentFrame();
                                long base = com.marrow.hostcore.HostAbi.HF_COMBAT_LOOT_MAILBOX;
                                checkEq(Mc264Adapter.liveEntityId(91), f.getLong(base + 16L), "i1447/bs: monster id");
                                checkEq(53, f.getInt(base + 8L), "i1447/bs: player id");
                                checkEq(1, f.getByte(base + 6L) & 0xFF, "i1447/bs: vanilla zombie prevents=true");
                                f.putByte(base + 6L, (byte) (mrReply[0] ? 1 : 0));
                            }
                            return 0;
                        };
                        setExtMask(rt, 0L, 0L);
                        check(Mc264BlockLifecycle.handleMonsterPreventsRest(ad, zombie, sl, sp), "i1447/bs: unsub -> true");
                        setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, mrBit);
                        check(!Mc264BlockLifecycle.handleMonsterPreventsRest(ad, null, sl, sp), "i1447/bs: null monster -> false");
                        check(Mc264BlockLifecycle.handleMonsterPreventsRest(null, zombie, sl, sp), "i1447/bs: null ad -> true");
                        check(Mc264BlockLifecycle.handleMonsterPreventsRest(ad, zombie, sl, synth), "i1447/bs: synth -> true");
                        setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", new Thread("mr-other"));
                        check(Mc264BlockLifecycle.handleMonsterPreventsRest(ad, zombie, sl, sp), "i1447/bs: off-thread -> true");
                        setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
                        checkEq(0, mrCalls[0], "i1447/bs: 0 calls on skipped gates");

                        mrReply[0] = false;
                        check(!Mc264BlockLifecycle.handleMonsterPreventsRest(ad, zombie, sl, sp), "i1447/bs: allow sleep");
                        mrReply[0] = true;
                        check(Mc264BlockLifecycle.handleMonsterPreventsRest(ad, zombie, sl, sp), "i1447/bs: keep awake");
                        checkEq(2, mrCalls[0], "i1447/bs: 2 calls");
                    } finally {
                        rt.shutdown();
                    }
                }
            } finally {
                try (Stream<Path> walk = Files.walk(tmp)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                    });
                } catch (IOException ignored) {}
            }
        }
    }

    private static final class StubSleepBackend implements com.marrow.hostcore.NativeBackend {
        private final com.marrow.hostcore.NativeBackend delegate;
        java.util.function.LongToIntFunction onDispatch = hookBit -> 0;

        StubSleepBackend(com.marrow.hostcore.NativeBackend delegate) { this.delegate = delegate; }
        @Override public String backendName() { return delegate.backendName(); }
        @Override public long hostCapBit() { return delegate.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        private final java.util.concurrent.ConcurrentHashMap<Long, com.marrow.hostcore.OffHeapRegion> regions =
            new java.util.concurrent.ConcurrentHashMap<>();
        private final ThreadLocal<com.marrow.hostcore.OffHeapRegion> activeFrame = new ThreadLocal<>();
        com.marrow.hostcore.OffHeapRegion currentFrame() { return activeFrame.get(); }
        @Override public com.marrow.hostcore.OffHeapRegion allocAligned(long bytes, long align) {
            var r = delegate.allocAligned(bytes, align);
            if (r != null && r.address() != 0L) regions.put(r.address(), r);
            return r;
        }
        @Override public int abiVersion() { return com.marrow.hostcore.HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) {
            var prev = activeFrame.get();
            activeFrame.set(regions.get(frameAddr));
            try {
                return onDispatch.applyAsInt(hookBit);
            } finally {
                if (prev != null) activeFrame.set(prev); else activeFrame.remove();
            }
        }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 0L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) { return 0; }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                delegate.storeLongRelease(outAddr, com.marrow.hostcore.HostAbi.ABI_SCHEMA_HASH);
                return 8L;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() { delegate.releaseFence(); }
        @Override public void acquireFence() { delegate.acquireFence(); }
        @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
        @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
    }
}