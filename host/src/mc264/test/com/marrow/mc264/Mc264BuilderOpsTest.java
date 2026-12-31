package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.PlayerOpsCodec;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Unit tests for Pillar L PR 2: {@code Mc264ItemDisplay} 9-byte tagged {@code marrow:energy},
 * {@code SET_BLOCK_SKIP_BE_SIDEEFFECTS}, {@code MBLX_FULL_SHADE_BRIGHTNESS},
 * {@code GAP-ED-01} Creative mining flags, {@code GAP-ED-02} runtime container-nesting flags &
 * {@code FLAG_NO_CONTAINER_NEST}, {@link Mc264Clipboard} strict UTF-8 / gating, and
 * {@link Mc264BlockEntityNbt} enchantment exclusion filter.
 */
public final class Mc264BuilderOpsTest {
    private static int checks;

    private Mc264BuilderOpsTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264BuilderOpsTest] " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("[Mc264BuilderOpsTest] " + msg + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) throws IOException {
        // 1. Mc264ItemDisplay.decodeNumericPayload: 4B, 8B, and canonical 9B tagged marrow:energy.
        byte[] b4 = new byte[4];
        HostCallCodec.putLe32(b4, 0, 123_456);
        checkEq(123_456L, Mc264ItemDisplay.decodeNumericPayload(b4, 0, 4).longValue(), "4B i32");

        byte[] b8 = new byte[8];
        HostCallCodec.putLe64(b8, 0, 5_000_000_000L);
        checkEq(5_000_000_000L, Mc264ItemDisplay.decodeNumericPayload(b8, 0, 8).longValue(), "8B i64");

        for (int tag = 1; tag <= 4; tag++) {
            byte[] b9 = new byte[12]; // non-zero offset test
            b9[2] = (byte) tag;
            HostCallCodec.putLe64(b9, 3, 500_000L + tag);
            Long got = Mc264ItemDisplay.decodeNumericPayload(b9, 2, 9);
            check(got != null && got.longValue() == 500_000L + tag, "9B tagged NBT tag=" + tag);
        }
        byte[] b9Bad = new byte[9];
        b9Bad[0] = 0; // TAG_END
        check(Mc264ItemDisplay.decodeNumericPayload(b9Bad, 0, 9) == null, "9B tag=0 rejected");
        b9Bad[0] = 5; // TAG_FLOAT
        check(Mc264ItemDisplay.decodeNumericPayload(b9Bad, 0, 9) == null, "9B tag=5 rejected");
        b9Bad[0] = 8; // TAG_STRING
        check(Mc264ItemDisplay.decodeNumericPayload(b9Bad, 0, 9) == null, "9B tag=8 rejected");
        check(Mc264ItemDisplay.decodeNumericPayload(b9Bad, 0, 7) == null, "7B rejected");

        // 2. Additive flag masks.
        check((Mc264BlockExtras.SET_BLOCK_FLAGS_MASK & 256) == 256, "SET_BLOCK_SKIP_BE_SIDEEFFECTS=256");
        check((Mc264BlockExtras.SET_BLOCK_FLAGS_MASK & 512) == 512, "SET_BLOCK_SKIP_ON_PLACE=512");
        checkEq(1 << 18, McntDefs.MBLX_FULL_SHADE_BRIGHTNESS, "MBLX_FULL_SHADE_BRIGHTNESS");
        checkEq(0xFFFF_FFFF, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK");
        checkEq(0xFF, HostCallCodec.MINING_FLAGS_MASK, "MINING_FLAGS_MASK");
        checkEq(1 << 3, HostCallCodec.MINING_FLAG_CREATIVE_MINE_FRONT, "MINE_FRONT");
        checkEq(1 << 4, HostCallCodec.MINING_FLAG_CREATIVE_MINE_SIDE, "MINE_SIDE");
        checkEq(1 << 5, HostCallCodec.MINING_FLAG_CREATIVE_NO_BREAK_FRONT, "NO_BREAK_FRONT");
        checkEq(1 << 6, HostCallCodec.MINING_FLAG_CREATIVE_NO_BREAK_SIDE, "NO_BREAK_SIDE");
        checkEq(1 << 7, HostCallCodec.MINING_FLAG_KEEP_HARDNESS, "KEEP_HARDNESS");
        checkEq(4, PlayerOpsCodec.ITEM_RT_ALLOW_CONTAINER_NEST, "ITEM_RT_ALLOW");
        checkEq(8, PlayerOpsCodec.ITEM_RT_DENY_CONTAINER_NEST, "ITEM_RT_DENY");
        checkEq(16, PlayerOpsCodec.ITEM_RT_RESET_CONTAINER_NEST, "ITEM_RT_RESET");
        checkEq(127, PlayerOpsCodec.ITEM_RT_MASK, "ITEM_RT_MASK");
        checkEq(1 << 21, ItemDetailsCodec.FLAG_NO_CONTAINER_NEST, "FLAG_NO_CONTAINER_NEST");
        checkEq(0x003F_FFFF, ItemDetailsCodec.FLAG_MASK, "ItemDetails FLAG_MASK");

        // 3. BlockMiningOverride compat constructor & creative-mode fields.
        HostCoreRuntime.BlockMiningOverride ov5 = new HostCoreRuntime.BlockMiningOverride(2.0f, 1, 0, true, false);
        check(!ov5.keepHardness() && ov5.creativeFrontMode() == 0 && ov5.creativeSideMode() == 0, "5-arg compat");
        HostCoreRuntime.BlockMiningOverride ov8 = new HostCoreRuntime.BlockMiningOverride(
            0.0f, 0, 0, false, false,
            HostCoreRuntime.CREATIVE_MINE, HostCoreRuntime.CREATIVE_NO_BREAK, true);
        check(ov8.hasCreativeMode() && ov8.keepHardness(), "8-arg creative + keepHardness");

        // 4. Mc264Clipboard strict UTF-8 and null/denied fail-closed behavior.
        byte[] okUtf8 = "hello-bg2-\u00E9".getBytes(StandardCharsets.UTF_8);
        check("hello-bg2-\u00E9".equals(Mc264Clipboard.decodeStrictUtf8(okUtf8, 0, okUtf8.length)), "valid utf8");
        byte[] badUtf8 = new byte[] { (byte) 0xC3, (byte) 0x28 };
        check(Mc264Clipboard.decodeStrictUtf8(badUtf8, 0, 2) == null, "malformed utf8 rejected");
        byte[] cin = new byte[8];
        byte[] cout = new byte[16];
        checkEq(8, Mc264Clipboard.handleSyncCall(null, null, DebugScreenCodec.SYNC_OP_CLIPBOARD_GET, cin, 8, cout, 16), "clip get len");
        checkEq(-1L, HostCallCodec.getLe64(cout, 0), "clip get denied without screen");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CLIPBOARD_GET), "211 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CLIPBOARD_SET), "212 in debug sync range");

        // 5. Mc264BlockEntityNbt enchant filter & reset.
        Mc264BlockEntityNbt.reset();
        try {
            Mc264BlockEntityNbt.setEnchantFilterForTest(0x10L, HostCallCodec.ENCH_DENY_PRIMARY, new long[] { 0x99L, 0x42L });
            checkEq(1, Mc264BlockEntityNbt.enchantFilterCountForTest(), "filter count 1");
            check(Mc264BlockEntityNbt.isEnchantDeniedForTest(0x10L, 0x42L, HostCallCodec.ENCH_DENY_PRIMARY), "denies primary 0x42");
            check(!Mc264BlockEntityNbt.isEnchantDeniedForTest(0x10L, 0x42L, HostCallCodec.ENCH_DENY_SUPPORTED), "allows supported 0x42");
            check(!Mc264BlockEntityNbt.isEnchantDeniedForTest(0x10L, 0x55L, HostCallCodec.ENCH_DENY_PRIMARY), "allows silk 0x55");
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ENCHANTMENT, true).size() == 7, "7 Enchantment hooks");
        } finally {
            Mc264BlockEntityNbt.reset();
            Mc264Clipboard.reset();
        }
        checkEq(0, Mc264BlockEntityNbt.enchantFilterCountForTest(), "reset clears filters");

        // 6. Issue #939: BlockMiningOverride.min_tool_tier parity with BlockDef.min_tool_tier (0..=5).
        testToolTierParityAndValidation();
        testToolTierExemplarBytecodeContract();
        testChatInputContract();
        testEnchantAllowRulesContract();
        testRollBlockLootToolContract();
        if (hasBootstrapRuntimeDeps()) {
            ToolTierBootstrapChecks.run();
            AdventurePlaceBootstrapChecks.run();
            ChatInputEditBoxChecks.run();
            EnchantRulesBootstrapChecks.run();
            RollBlockLootBootstrapChecks.run();
        } else {
            System.out.println("[Mc264BuilderOpsTest] NOTE: skipped ToolTierBootstrapChecks and AdventurePlaceBootstrapChecks (compile-only MARROW_MC264_CP)");
        }

        System.out.println("[Mc264BuilderOpsTest] PASS (" + checks + " checks)");
    }

    /**
     * Issue #1098 pure checks (runs on the 18-JAR compile-only {@code MARROW_MC264_CP}):
     * sync-op gating, vanilla {@code SharedConstants.MAX_CHAT_LENGTH} / {@code StringUtil} parity,
     * and bytecode verification that {@link Mc264ScreenText} uses zero reflection, checks
     * {@code isSameThread()}, and never submits chat or closes {@code ChatScreen}.
     */
    private static void testDebugHideLinesContract() {
        Mc264DebugScreen.clearAllHiddenLines();
        try {
            check(!Mc264DebugScreen.hasHiddenPrefixes(), "i1419: starts empty");
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264DebugScreen.handleHideLines(new byte[8], 8, out, 0), "i1419: outCap 0");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264DebugScreen.handleHideLines(new byte[7], 7, out, 1), "i1419: short hdr");
            byte[] badSlot = new byte[8];
            HostCallCodec.putLe32(badSlot, 0, 1024);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264DebugScreen.handleHideLines(badSlot, 8, out, 1), "i1419: slot 1024");
            byte[] p3 = "Debug charts:\r\nFluid: minecraft:empty\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] req3 = new byte[8 + p3.length];
            HostCallCodec.putLe32(req3, 0, 3);
            HostCallCodec.putLe32(req3, 4, p3.length);
            System.arraycopy(p3, 0, req3, 8, p3.length);
            checkEq(1, Mc264DebugScreen.handleHideLines(req3, req3.length, out, 1), "i1419: set slot 3 rc");
            checkEq(1, out[0], "i1419: set slot 3 ok");
            check(Mc264DebugScreen.hasHiddenPrefixes(), "i1419: active flag true");
            checkEq(2, Mc264DebugScreen.activeHiddenPrefixCount(), "i1419: 2 active");
            byte[] badCtrl = new byte[] { 3, 0, 0, 0, 3, 0, 0, 0, 'a', 0, 'b' };
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264DebugScreen.handleHideLines(badCtrl, badCtrl.length, out, 1), "i1419: NUL rejected");
            checkEq(2, Mc264DebugScreen.activeHiddenPrefixCount(), "i1419: prior prefixes kept on bad arg");
            Mc264DebugScreen.onDisconnect();
            checkEq(2, Mc264DebugScreen.activeHiddenPrefixCount(), "i1419: kept across disconnect");
            net.minecraft.client.gui.components.debug.DebugGroup vanGroup =
                net.minecraft.client.gui.components.debug.DebugGroup.Builder.titled("Help").build();
            net.minecraft.client.gui.components.debug.DebugGroupContents van =
                new net.minecraft.client.gui.components.debug.DebugGroupContents(vanGroup);
            van.lines().add("\u00A7eDebug charts: [F3+1] Profiler");
            van.lines().add("To edit: press F3+F6");
            van.addFact("Fluid", net.minecraft.network.chat.Component.literal("minecraft:empty"));
            van.addFact("Fluid", net.minecraft.network.chat.Component.literal("minecraft:water"));
            check(!Mc264DebugScreen.filterHiddenVanillaLines(van), "i1419: non-empty group kept");
            checkEq(1, van.lines().size(), "i1419: formatted Debug charts line removed");
            check("To edit: press F3+F6".equals(van.lines().get(0)), "i1419: other line kept");
            checkEq(1, van.facts().size(), "i1419: empty fluid fact removed, water kept");
            net.minecraft.client.gui.components.debug.DebugGroupContents onlyHidden =
                new net.minecraft.client.gui.components.debug.DebugGroupContents(vanGroup);
            onlyHidden.lines().add("Debug charts: hidden");
            check(Mc264DebugScreen.shouldSuppressDebugColumnAdd(onlyHidden), "i1419: emptied group vetoed");
            net.minecraft.client.gui.components.debug.DebugGroup modGroup =
                net.minecraft.client.gui.components.debug.DebugGroup.Builder.titled("MyMod").build();
            Mc264DebugScreen.registerModGroupForTest(modGroup);
            try {
                net.minecraft.client.gui.components.debug.DebugGroupContents mod =
                    new net.minecraft.client.gui.components.debug.DebugGroupContents(modGroup);
                mod.lines().add("Debug charts: mod line");
                check(!Mc264DebugScreen.filterHiddenVanillaLines(mod), "i1419: mod group not vetoed");
                checkEq(1, mod.lines().size(), "i1419: mod line untouched");
            } finally {
                Mc264DebugScreen.unregisterModGroupForTest(modGroup);
            }
            byte[] clr3 = new byte[4];
            HostCallCodec.putLe32(clr3, 0, 3);
            checkEq(1, Mc264ClientVoices.handleSyncCall(
                null, com.marrow.hostcore.ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT, clr3, 4, out, 1),
                "i1419: 603 clears slot");
            check(!Mc264DebugScreen.hasHiddenPrefixes(), "i1419: empty after 603");
            // --- #1680: entry-scoped <entry_id>|<prefix> and whole-entry <entry_id>| ---
            check(Mc264DebugScreen.setHiddenLinesForSlot(1, new String[] {
                "minecraft:looking_at_fluid_state|Type",
                "minecraft:looking_at_fluid_tags|"
            }), "i1680: set scoped rules");
            java.util.List<String> seen = new java.util.ArrayList<>();
            net.minecraft.client.gui.components.debug.DebugScreenDisplayer rec =
                new net.minecraft.client.gui.components.debug.DebugScreenDisplayer() {
                    @Override public void addPriorityLine(String line) { seen.add("P:" + line); }
                    @Override public void addToGroup(net.minecraft.client.gui.components.debug.DebugGroup g, java.util.Collection<String> ls) {
                        for (String l : ls) seen.add("L:" + l);
                    }
                    @Override public void addToGroup(net.minecraft.client.gui.components.debug.DebugGroup g, String l) { seen.add("L:" + l); }
                    @Override public void addFactToGroup(net.minecraft.client.gui.components.debug.DebugGroup g, String label, java.util.function.Consumer<net.minecraft.client.gui.components.debug.DebugFact> c) {
                        seen.add("F:" + label);
                    }
                    @Override public void addToGroup(net.minecraft.client.gui.components.debug.DebugGroup g, net.minecraft.client.gui.components.debug.DebugCustomRenderer r) { seen.add("R"); }
                };
            net.minecraft.client.gui.components.debug.DebugScreenEntry fakeEntry = (d, lv, cc, sc) -> {
                d.addFactToGroup(vanGroup, "Type", f -> f.value("minecraft:empty"));
                d.addFactToGroup(vanGroup, "Coordinates", f -> f.value("0 64 0"));
                d.addToGroup(vanGroup, "Type line");
                d.addToGroup(vanGroup, "Keep line");
            };
            Mc264DebugScreen.dispatchScopedEntryDisplay(fakeEntry, rec, null, null, null, "minecraft:looking_at_fluid_state");
            checkEq(2, seen.size(), "i1680: scoped entry kept 2 of 4");
            check(seen.contains("F:Coordinates") && seen.contains("L:Keep line"), "i1680: scoped kept Coordinates & Keep line");
            seen.clear();
            Mc264DebugScreen.dispatchScopedEntryDisplay(fakeEntry, rec, null, null, null, "minecraft:looking_at_block_state");
            checkEq(4, seen.size(), "i1680: unrelated entry untouched");
            seen.clear();
            Mc264DebugScreen.dispatchScopedEntryDisplay(fakeEntry, rec, null, null, null, "minecraft:looking_at_fluid_tags");
            checkEq(0, seen.size(), "i1680: whole-entry rule skips display");
            Mc264DebugScreen.clearAllHiddenLines();

            for (int s = 0; s < 8; s++) {
                String[] arr = new String[128];
                for (int i = 0; i < 128; i++) arr[i] = "s" + s + "_" + i;
                check(Mc264DebugScreen.setHiddenLinesForSlot(s, arr), "i1680: slot " + s + " fills cap");
            }
            checkEq(1024, Mc264DebugScreen.activeHiddenPrefixCount(), "i1680: 1024 active");
            check(!Mc264DebugScreen.setHiddenLinesForSlot(8, new String[] { "overflow" }), "i1680: 1025 rejected");
            checkEq(1024, Mc264DebugScreen.activeHiddenPrefixCount(), "i1680: 1024 preserved");
            check(Mc264DebugScreen.setHiddenLinesForSlot(0, new String[] { "only" }), "i1680: shrink at cap ok");
            checkEq(897, Mc264DebugScreen.activeHiddenPrefixCount(), "i1680: 897 after shrink");
            Mc264DebugScreen.resetAll();
            check(!Mc264DebugScreen.hasHiddenPrefixes(), "i1419: resetAll clears");
        } finally {
            Mc264DebugScreen.clearAllHiddenLines();
        }
    }

    private static void testScreenshotClipboardContract() throws IOException {
        // Never touches the real OS clipboard: uses an injected fake ClipboardSink.
        Mc264ScreenshotClipboard.resetForTest();
        try {
            byte[] pngA = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4 };
            byte[] pngB = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 5, 6, 7, 8 };
            byte[] pngC = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 9, 10, 11, 12 };
            check(!Mc264ScreenshotClipboard.hasPngSignature(new byte[] { 1, 2, 3 }), "i1488: bad sig");
            check(Mc264ScreenshotClipboard.retainForTest(10, 10, "bad.png", new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }, 1024) == null,
                "i1488: reject non-PNG");
            check(Mc264ScreenshotClipboard.retainForTest(10, 10, "big.png", pngA, 8) == null,
                "i1488: reject > maxTotalBytes");

            // Last-2 ring eviction and basename-only sanitization.
            var e1 = Mc264ScreenshotClipboard.retainForTest(100, 50, "D:\\secret\\dir\\one.png", pngA, 1024);
            var e2 = Mc264ScreenshotClipboard.retainForTest(200, 60, "/home/alice/screenshots/two.png", pngB, 1024);
            var e3 = Mc264ScreenshotClipboard.retainForTest(300, 70, "C:three.png", pngC, 1024);
            check(e1 != null && e1.id() == 1 && "one.png".equals(e1.basename()), "i1488: e1 basename");
            check(e2 != null && e2.id() == 2 && "two.png".equals(e2.basename()), "i1488: e2 basename");
            check(e3 != null && e3.id() == 3 && "three.png".equals(e3.basename()), "i1488: e3 basename");
            checkEq(2, Mc264ScreenshotClipboard.retainedCount(), "i1488: ring cap 2");
            check(Mc264ScreenshotClipboard.lookup(1) == null, "i1488: e1 evicted");
            check(Mc264ScreenshotClipboard.lookup(2) != null && Mc264ScreenshotClipboard.lookup(3) != null, "i1488: e2/e3 kept");

            // Total-byte cap evicts both older entries when needed.
            byte[] pngBig = new byte[20];
            System.arraycopy(pngA, 0, pngBig, 0, 8);
            var e4 = Mc264ScreenshotClipboard.retainForTest(400, 80, "four.png", pngBig, 24);
            check(e4 != null && e4.id() == 4, "i1488: e4 retained");
            checkEq(1, Mc264ScreenshotClipboard.retainedCount(), "i1488: byte cap evicted older");
            checkEq(20L, Mc264ScreenshotClipboard.retainedBytes(), "i1488: retainedBytes == 20");

            // readBoundedPng checks.
            java.nio.file.Path tmpPng = java.nio.file.Files.createTempFile("marrow-i1488-", ".png");
            try {
                java.nio.file.Files.write(tmpPng, pngA);
                check(Mc264ScreenshotClipboard.readBoundedPng(tmpPng, 12).length == 12, "i1488: readBoundedPng ok");
                check(Mc264ScreenshotClipboard.readBoundedPng(tmpPng, 11) == null, "i1488: readBoundedPng over cap");
                java.nio.file.Files.write(tmpPng, new byte[] { 'n', 'o', 't', 'p', 'n', 'g', '!', '!' });
                check(Mc264ScreenshotClipboard.readBoundedPng(tmpPng, 64) == null, "i1488: readBoundedPng bad sig");
            } finally {
                java.nio.file.Files.deleteIfExists(tmpPng);
            }

            // Headless, unknown ID, unavailable sink, and 4/sec sliding-window rate limit.
            java.util.concurrent.atomic.AtomicInteger writes = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicBoolean avail = new java.util.concurrent.atomic.AtomicBoolean(false);
            Mc264ScreenshotClipboard.ClipboardSink fake = new Mc264ScreenshotClipboard.ClipboardSink() {
                @Override public boolean isAvailable() { return avail.get(); }
                @Override public boolean write(Mc264ScreenshotClipboard.Entry e) { writes.incrementAndGet(); return true; }
            };
            long t0 = 10_000_000_000L;
            check(!Mc264ScreenshotClipboard.requestCopy(4, true, t0, fake, null, false), "i1488: headless rejected");
            check(!Mc264ScreenshotClipboard.requestCopy(0, false, t0, fake, null, false), "i1488: id 0 rejected");
            check(!Mc264ScreenshotClipboard.requestCopy(1, false, t0, fake, null, false), "i1488: evicted id rejected");
            check(!Mc264ScreenshotClipboard.requestCopy(4, false, t0, fake, null, false), "i1488: unavailable sink rejected");
            avail.set(true);
            for (int i = 0; i < 4; i++) {
                check(Mc264ScreenshotClipboard.requestCopy(4, false, t0 + i * 100_000_000L, fake, null, false),
                    "i1488: rate allow " + i);
            }
            check(!Mc264ScreenshotClipboard.requestCopy(4, false, t0 + 500_000_000L, fake, null, false),
                "i1488: 5th within 1s rate-limited");
            check(Mc264ScreenshotClipboard.requestCopy(4, false, t0 + 1_000_000_000L, fake, null, false),
                "i1488: allowed after 1s window slides");
            checkEq(5, writes.get(), "i1488: exact 5 fake writes");

            // Async daemon worker dispatch (off caller thread, still fake sink).
            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<String> threadName = new java.util.concurrent.atomic.AtomicReference<>();
            Mc264ScreenshotClipboard.ClipboardSink asyncFake = new Mc264ScreenshotClipboard.ClipboardSink() {
                @Override public boolean isAvailable() { return true; }
                @Override public boolean write(Mc264ScreenshotClipboard.Entry e) {
                    threadName.set(Thread.currentThread().getName());
                    latch.countDown();
                    return true;
                }
            };
            check(Mc264ScreenshotClipboard.requestCopy(4, false, t0 + 5_000_000_000L, asyncFake, null, true),
                "i1488: async queued");
            try {
                check(latch.await(5, java.util.concurrent.TimeUnit.SECONDS), "i1488: async worker ran");
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new AssertionError("i1488: interrupted waiting for worker", ie);
            }
            check("marrow-screenshot-clipboard".equals(threadName.get()), "i1488: ran on daemon worker");

            // handleSyncCall bounds and null adapter fail-closed.
            byte[] out = new byte[1];
            checkEq(-1, Mc264ScreenshotClipboard.handleSyncCall(null, null, new byte[3], 3, out, 1), "i1488: short req");
            checkEq(-1, Mc264ScreenshotClipboard.handleSyncCall(null, null, new byte[4], 4, out, 0), "i1488: short out");
            checkEq(1, Mc264ScreenshotClipboard.handleSyncCall(null, null, new byte[4], 4, out, 1), "i1488: null ad len");
            checkEq(0, out[0], "i1488: null ad false");

            // CF_DIBV5 124-byte BITMAPV5HEADER + bottom-up BGRA pixel encoding.
            // 2x2 top-down ARGB: row0=[red, green], row1=[blue, semi-white].
            int[] px = { 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0x80112233 };
            byte[] dib = Mc264ScreenshotClipboard.encodeDibV5(2, 2, px);
            check(dib != null && dib.length == 124 + 16, "i1488: dib length");
            checkEq(124, HostCallCodec.getLe32(dib, 0), "i1488: bV5Size");
            checkEq(2, HostCallCodec.getLe32(dib, 4), "i1488: bV5Width");
            checkEq(2, HostCallCodec.getLe32(dib, 8), "i1488: bV5Height bottom-up");
            checkEq(1, HostCallCodec.getLe16(dib, 12), "i1488: bV5Planes");
            checkEq(32, HostCallCodec.getLe16(dib, 14), "i1488: bV5BitCount");
            checkEq(3, HostCallCodec.getLe32(dib, 16), "i1488: BI_BITFIELDS");
            checkEq(16, HostCallCodec.getLe32(dib, 20), "i1488: bV5SizeImage");
            checkEq(0x00FF0000, HostCallCodec.getLe32(dib, 40), "i1488: R mask");
            checkEq(0x0000FF00, HostCallCodec.getLe32(dib, 44), "i1488: G mask");
            checkEq(0x000000FF, HostCallCodec.getLe32(dib, 48), "i1488: B mask");
            checkEq(0xFF000000, HostCallCodec.getLe32(dib, 52), "i1488: A mask");
            checkEq(0x73524742, HostCallCodec.getLe32(dib, 56), "i1488: LCS_sRGB");
            checkEq(4, HostCallCodec.getLe32(dib, 108), "i1488: LCS_GM_IMAGES");
            // Bottom row first (row1): blue (FF,00,00,FF), then 0x80112233 (33,22,11,80).
            checkEq(0xFF, dib[124] & 0xFF, "i1488: r1c0 B");
            checkEq(0x00, dib[125] & 0xFF, "i1488: r1c0 G");
            checkEq(0x00, dib[126] & 0xFF, "i1488: r1c0 R");
            checkEq(0xFF, dib[127] & 0xFF, "i1488: r1c0 A");
            checkEq(0x33, dib[128] & 0xFF, "i1488: r1c1 B");
            checkEq(0x22, dib[129] & 0xFF, "i1488: r1c1 G");
            checkEq(0x11, dib[130] & 0xFF, "i1488: r1c1 R");
            checkEq(0x80, dib[131] & 0xFF, "i1488: r1c1 A");
            // Top row second (row0): red (00,00,FF,FF), green (00,FF,00,FF).
            checkEq(0xFF, dib[134] & 0xFF, "i1488: r0c0 R");
            checkEq(0xFF, dib[137] & 0xFF, "i1488: r0c1 G");
            check(Mc264ScreenshotClipboard.encodeDibV5(0, 2, px) == null, "i1488: dib zero w");
            check(Mc264ScreenshotClipboard.encodeDibV5(2, 2, new int[3]) == null, "i1488: dib short px");
            check(Mc264ScreenshotClipboard.encodeDibV5(100_000, 100_000, px) == null, "i1488: dib overflow");

            // Linux & macOS explicit argv resolution (zero shell interpolation).
            var wl = Mc264ScreenshotClipboard.resolveLinuxCommand(
                java.util.Map.of("WAYLAND_DISPLAY", "wayland-0", "DISPLAY", ":0"),
                n -> "wl-copy".equals(n) ? java.nio.file.Path.of("/usr/bin/wl-copy") : null);
            check(wl != null && wl.size() == 3 && "--type".equals(wl.get(1)) && "image/png".equals(wl.get(2)),
                "i1488: wayland wl-copy argv");
            var x11 = Mc264ScreenshotClipboard.resolveLinuxCommand(
                java.util.Map.of("WAYLAND_DISPLAY", "wayland-0", "DISPLAY", ":0"),
                n -> "xclip".equals(n) ? java.nio.file.Path.of("/usr/bin/xclip") : null);
            check(x11 != null && x11.size() == 6 && "-selection".equals(x11.get(1)) && "image/png".equals(x11.get(4)),
                "i1488: x11 xclip fallback argv");
            check(Mc264ScreenshotClipboard.resolveLinuxCommand(java.util.Map.of("DISPLAY", ":0"), n -> null) == null,
                "i1488: missing linux tool -> null");
            check(Mc264ScreenshotClipboard.resolveLinuxCommand(java.util.Map.of(), n -> java.nio.file.Path.of("/usr/bin/xclip")) == null,
                "i1488: no display -> null");
            var macArgv = Mc264ScreenshotClipboard.buildMacOsCommand("/usr/bin/osascript", java.nio.file.Path.of("a'b;c.png"));
            check("--".equals(macArgv.get(macArgv.size() - 2)), "i1488: macos -- separator");
            check(macArgv.get(macArgv.size() - 1).endsWith("a'b;c.png"), "i1488: macos path in argv only");
            for (int i = 0; i < macArgv.size() - 2; i++) {
                check(!macArgv.get(i).contains("a'b;c.png"), "i1488: macos path never interpolated");
            }

            // On Windows, verify FFM downcall bindings resolve without touching the clipboard.
            if (Mc264ScreenshotClipboard.isWindows()) {
                check(Mc264ScreenshotClipboard.isWin32FfmAvailable(), "i1488: Win32 FFM symbols bound");
            }

            // Bytecode audit: zero java.awt, zero reflection, zero OpenGL, zero /bin/sh.
            try (java.io.InputStream is = Mc264ScreenshotClipboard.class.getResourceAsStream("Mc264ScreenshotClipboard.class")) {
                check(is != null, "i1488: class readable");
                var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                for (var entry : cm.constantPool()) {
                    if (entry instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                        String in = ce.asInternalName();
                        check(!in.startsWith("java/awt/") && !in.startsWith("javax/imageio/")
                            && !in.startsWith("java/lang/reflect/") && !in.startsWith("org/lwjgl/opengl/"),
                            "i1488: forbidden class ref " + in);
                    } else if (entry instanceof java.lang.classfile.constantpool.Utf8Entry ue) {
                        String s = ue.stringValue();
                        check(!"/bin/sh".equals(s) && !"cmd.exe".equals(s), "i1488: no shell string " + s);
                    }
                }
            }

            Mc264ScreenshotClipboard.reset();
            checkEq(0, Mc264ScreenshotClipboard.retainedCount(), "i1488: reset clears ring");
            checkEq(0L, Mc264ScreenshotClipboard.retainedBytes(), "i1488: reset clears bytes");
        } finally {
            Mc264ScreenshotClipboard.resetForTest();
        }
    }

    private static void testChatInputContract() throws IOException {
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET), "213 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET), "214 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_DEBUG_HIDE_LINES), "215 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_OPEN_CHAT), "216 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_SCREEN_OFFSET), "217 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CLIPBOARD_SET_SCREENSHOT), "218 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_HISTORY_GET), "219 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_HISTORY_ADD), "220 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_EDITOR_INSERT), "221 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_CHAT_HISTORY_LIMIT), "222 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_CHAT_KEEP), "223 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_HEART_BLINK), "224 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_CHAT_LINE_STYLE), "225 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CONTEXTUAL_BAR), "226 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_LINE_DECORATE), "227 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_LINE_HIDE), "228 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_TOAST_SUPPRESS), "229 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SCREEN_BUTTON_HIDE), "230 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_CREATE_WORLD_SEED), "231 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_GAMEPAD_STATE_GET), "232 in debug sync range");
        check(!DebugScreenCodec.isDebugSyncOp(233), "233 outside debug sync range");
        {
            byte[] gpReq = new byte[4];
            byte[] gpOut = new byte[32];
            checkEq(-1, Mc264Gamepad.handleSyncGet(null, null, null, 4, gpOut, 32), "i3418: null req");
            checkEq(-1, Mc264Gamepad.handleSyncGet(null, null, gpReq, 3, gpOut, 32), "i3418: short req");
            checkEq(-1, Mc264Gamepad.handleSyncGet(null, null, gpReq, 4, gpOut, 31), "i3418: short out");
            checkEq(-1, Mc264Gamepad.handleSyncGet(null, null, gpReq, 4, null, 32), "i3418: null out");
            gpReq[0] = 4;
            checkEq(-1, Mc264Gamepad.handleSyncGet(null, null, gpReq, 4, gpOut, 32), "i3418: oob slot 4");
            gpReq[0] = 0;
            java.util.Arrays.fill(gpOut, (byte) 0x55);
            checkEq(32, Mc264Gamepad.handleSyncGet(null, null, gpReq, 4, gpOut, 32), "i3418: null ad -> disconnected 32 B");
            checkEq(0, gpOut[0] & 0xFF, "i3418: disconnected flag 0");
            checkEq(0, gpOut[31] & 0xFF, "i3418: disconnected tail 0");
            Mc264Gamepad.reset();
        }
        {
            byte[] cwReq = new byte[DebugScreenCodec.SET_CREATE_WORLD_SEED_SYNC_BYTES];
            byte[] cwOut = new byte[4];
            checkEq(-1, Mc264HudPhases.handleSetCreateWorldSeed(null, cwReq, 7, cwOut, 4), "i2212: short req");
            checkEq(-1, Mc264HudPhases.handleSetCreateWorldSeed(null, cwReq, 8, cwOut, 3), "i2212: short out");
            com.marrow.hostcore.PlayerOpsCodec.putLe64(cwReq, 0, -2295477193889152579L);
            checkEq(4, Mc264HudPhases.handleSetCreateWorldSeed(null, cwReq, 8, cwOut, 4), "i2212: null mc rc");
            checkEq(DebugScreenCodec.CREATE_WORLD_SEED_UNAVAILABLE, com.marrow.hostcore.PlayerOpsCodec.le32(cwOut, 0), "i2212: null mc UNAVAILABLE");
        }
        // #1657: Ui.set_heart_blink per-slot suppression, bounds, and lifecycle.
        Mc264HudPhases.resetHeartBlink();
        try {
            byte[] hbReq = new byte[5];
            byte[] hbOut = new byte[1];
            check(!Mc264HudPhases.isHeartBlinkSuppressed(), "i1657: initially not suppressed");
            check(Mc264HudPhases.filterHeartBlink(true), "i1657: true passes through");
            check(!Mc264HudPhases.filterHeartBlink(false), "i1657: false stays false");
            checkEq(-1, Mc264HudPhases.handleSetHeartBlink(null, 5, hbOut, 1), "i1657: null in");
            checkEq(-1, Mc264HudPhases.handleSetHeartBlink(hbReq, 4, hbOut, 1), "i1657: short in");
            checkEq(-1, Mc264HudPhases.handleSetHeartBlink(hbReq, 5, hbOut, 0), "i1657: short out");
            hbReq[4] = 2;
            checkEq(-1, Mc264HudPhases.handleSetHeartBlink(hbReq, 5, hbOut, 1), "i1657: invalid flag 2");
            HostCallCodec.putLe32(hbReq, 0, -1); hbReq[4] = 0;
            checkEq(1, Mc264HudPhases.handleSetHeartBlink(hbReq, 5, hbOut, 1), "i1657: neg slot len");
            checkEq(0, hbOut[0], "i1657: neg slot false");
            HostCallCodec.putLe32(hbReq, 0, 1024);
            checkEq(1, Mc264HudPhases.handleSetHeartBlink(hbReq, 5, hbOut, 1), "i1657: over slot len");
            checkEq(0, hbOut[0], "i1657: over slot false");
            HostCallCodec.putLe32(hbReq, 0, 1); hbReq[4] = 0;
            checkEq(1, Mc264HudPhases.handleSetHeartBlink(hbReq, 5, hbOut, 1), "i1657: slot 1 off");
            checkEq(1, hbOut[0], "i1657: slot 1 ok");
            check(Mc264HudPhases.isHeartBlinkSuppressed() && !Mc264HudPhases.filterHeartBlink(true), "i1657: suppressed");
            // Duplicate false on same slot does not double-count.
            check(Mc264HudPhases.setHeartBlink(1, false) && Mc264HudPhases.heartBlinkSuppressedSlotCount() == 1, "i1657: idempotent");
            check(Mc264HudPhases.setHeartBlink(1023, false) && Mc264HudPhases.heartBlinkSuppressedSlotCount() == 2, "i1657: slot 1023 off");
            // Disconnect reset() preserves .Init-safe heart-blink suppression.
            Mc264HudPhases.reset();
            check(Mc264HudPhases.isHeartBlinkSuppressed(), "i1657: survives disconnect reset");
            // Clearing slot 1 keeps slot 1023 suppressed.
            Mc264HudPhases.clearHeartBlinkSlot(1);
            check(Mc264HudPhases.isHeartBlinkSuppressed() && Mc264HudPhases.heartBlinkSuppressedSlotCount() == 1, "i1657: slot 1023 still active");
            // Enabling slot 1023 restores blinking.
            HostCallCodec.putLe32(hbReq, 0, 1023); hbReq[4] = 1;
            checkEq(1, Mc264HudPhases.handleSetHeartBlink(hbReq, 5, hbOut, 1), "i1657: slot 1023 on");
            check(!Mc264HudPhases.isHeartBlinkSuppressed() && Mc264HudPhases.filterHeartBlink(true), "i1657: restored");
            // resetAll() clears on client close / uninstall.
            check(Mc264HudPhases.setHeartBlink(7, false), "i1657: slot 7 off");
            Mc264HudPhases.resetAll();
            check(!Mc264HudPhases.isHeartBlinkSuppressed() && Mc264HudPhases.heartBlinkSuppressedSlotCount() == 0, "i1657: resetAll clears");
        } finally {
            Mc264HudPhases.resetHeartBlink();
        }
        byte[] eiOut = new byte[1];
        checkEq(1, Mc264ScreenText.handleEditorInsert(null, null, new byte[] { 'a' }, 1, eiOut, 1), "i1563: null mc -> 1 B");
        checkEq(0, eiOut[0], "i1563: null mc -> false");
        checkEq(1, Mc264ScreenText.handleEditorInsert(null, null, new byte[0], 0, eiOut, 1), "i1563: empty -> 1 B false");
        checkEq(-1, Mc264ScreenText.handleEditorInsert(null, null, new byte[] { 'a' }, 1, eiOut, 0), "i1563: short out");
        checkEq(-1, Mc264ScreenText.handleEditorInsert(null, null, null, 1, eiOut, 1), "i1563: null in");
        check(!Mc264ScreenText.insertIntoEditBox(null, "a"), "i1563: null EditBox");
        check(!Mc264ScreenText.insertIntoMultilineTextField(null, "a"), "i1563: null MultilineTextField");
        testDebugHideLinesContract();
        testScreenshotClipboardContract();
        checkEq(net.minecraft.SharedConstants.MAX_CHAT_LENGTH,
            com.marrow.hostcore.HudBridgeCodec.CHAT_INPUT_MAX_CHARS, "MAX_CHAT_LENGTH == 256");

        String[] samples = {
            "", "hello", "/tp @s 1 2 3",
            "a".repeat(256), "a".repeat(257),
            "\u4E2D".repeat(256), "\u4E2D".repeat(256) + "a",
            "\uD83D\uDE00".repeat(128), "\uD83D\uDE00".repeat(128) + "a",
            "a\nb", "a\rb", "a\tb", "a\0b", "a\u007Fb", "a\u00A7b",
            "\uD83D", "\uDE00", null
        };
        for (String s : samples) {
            check(Mc264ScreenText.isAllowedVanillaChatText(s)
                    == com.marrow.hostcore.HudBridgeCodec.isValidChatInput(s),
                "vanilla/codec chat validity parity for len=" + (s == null ? -1 : s.length()));
        }

        byte[] out = new byte[com.marrow.hostcore.HudBridgeCodec.CHAT_INPUT_MAX_WIRE_BYTES];
        checkEq(12, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, null, 0, out, out.length), "get null -> closed 12 B");
        checkEq(0, out[0], "get null present=0");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, new byte[1], 1, out, out.length), "get bad inLen");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, null, 0, out, 11), "get short out");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, null, 0, null, 12), "get null out");

        byte[] setReq = new byte[10];
        HostCallCodec.putLe32(setReq, 0, 2);
        HostCallCodec.putLe32(setReq, 4, 2);
        setReq[8] = 'h';
        setReq[9] = 'i';
        out[0] = 9;
        checkEq(1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, setReq, 10, out, 1), "set null -> 1 B");
        checkEq(0, out[0], "set null -> false");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, setReq, 7, out, 1), "set short hdr");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, setReq, 9, out, 1), "set len mismatch");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, setReq, 10, out, 0), "set short out");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, null, 10, out, 1), "set null in");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, 215, null, 0, out, out.length), "unknown op -> -1");
        checkEq(12, Mc264ScreenText.readChatInput(null, out, out.length), "readChatInput(null) -> closed");
        check(!Mc264ScreenText.applyChatInput(null, null, "hi", 0), "applyChatInput(null) -> false");

        byte[] clsBytes;
        try (InputStream in = Mc264BuilderOpsTest.class.getClassLoader()
            .getResourceAsStream("com/marrow/mc264/Mc264ScreenText.class")) {
            check(in != null, "Mc264ScreenText.class readable");
            clsBytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(clsBytes);
        boolean getChecksThread = false;
        boolean setChecksThread = false;
        boolean applySetsValue = false;
        boolean applyMovesCursor = false;
        boolean applyUpdatesSuggestions = false;
        for (MethodModel mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            boolean isChatMethod = mn.equals("handleChatInputSyncCall")
                || mn.equals("handleChatInputGet")
                || mn.equals("handleChatInputSet")
                || mn.equals("readChatInput")
                || mn.equals("applyChatInput");
            if (mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    check(!owner.startsWith("java/lang/reflect/")
                            && !owner.equals("java/lang/invoke/MethodHandles")
                            && !(owner.equals("java/lang/Class") && name.startsWith("getDeclared")),
                        "Mc264ScreenText zero reflection: " + mn + " -> " + owner + "." + name);
                    if (isChatMethod) {
                        check(!name.equals("handleChatInput")
                                && !name.equals("sendChat")
                                && !name.equals("sendCommand")
                                && !name.equals("sendUnvalidatedCommand")
                                && !name.equals("onClose")
                                && !name.equals("setScreen"),
                            "chat input never submits or closes: " + mn + " -> " + owner + "." + name);
                    }
                    if (mn.equals("handleChatInputGet") && name.equals("isSameThread")) getChecksThread = true;
                    if (mn.equals("handleChatInputSet") && name.equals("isSameThread")) setChecksThread = true;
                    if (mn.equals("applyChatInput") && owner.equals("net/minecraft/client/gui/components/EditBox")
                        && name.equals("setValue")) applySetsValue = true;
                    if (mn.equals("applyChatInput") && owner.equals("net/minecraft/client/gui/components/EditBox")
                        && name.equals("moveCursorTo")) applyMovesCursor = true;
                    if (mn.equals("applyChatInput")
                        && owner.equals("net/minecraft/client/gui/components/CommandSuggestions")
                        && name.equals("updateCommandInfo")) applyUpdatesSuggestions = true;
                }
            }
        }
        check(getChecksThread, "handleChatInputGet checks isSameThread");
        check(setChecksThread, "handleChatInputSet checks isSameThread");
        check(applySetsValue, "applyChatInput calls EditBox.setValue");
        check(applyMovesCursor, "applyChatInput calls EditBox.moveCursorTo");
        check(applyUpdatesSuggestions, "applyChatInput calls CommandSuggestions.updateCommandInfo");

        // #1483: Ui.open_chat (SYNC_OP_OPEN_CHAT = 216) contract & pure gates.
        checkEq(216, DebugScreenCodec.SYNC_OP_OPEN_CHAT, "SYNC_OP_OPEN_CHAT == 216");
        check(Mc264ScreenText.isChatTextAllowedByAbilities("", true, false), "empty with msg");
        check(Mc264ScreenText.isChatTextAllowedByAbilities("", false, true), "empty with cmd");
        check(!Mc264ScreenText.isChatTextAllowedByAbilities("", false, false), "empty denied");
        check(Mc264ScreenText.isChatTextAllowedByAbilities("/msg a ", false, true), "cmd allowed");
        check(!Mc264ScreenText.isChatTextAllowedByAbilities("/msg a ", true, false), "cmd denied");
        check(Mc264ScreenText.isChatTextAllowedByAbilities("hi", true, false), "msg allowed");
        check(!Mc264ScreenText.isChatTextAllowedByAbilities("hi", false, true), "msg denied");
        check(!Mc264ScreenText.isChatTextAllowedByAbilities(null, true, true), "null denied");

        check(Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, false, false, false, false, false, false, false, false, true), "open_chat no screen");
        check(Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, false, false, false, false, true, false, false, false, true), "open_chat already chat");
        check(Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, false, false, false, false, false, true, true, true, true), "open_chat closable screen");
        check(!Mc264ScreenText.canOpenChatState(false, false, false, true, true, true, true, false, false, false, false, false, false, false, false, true), "open_chat off-thread");
        check(!Mc264ScreenText.canOpenChatState(true, true, false, true, true, true, true, false, false, false, false, false, false, false, false, true), "open_chat headless");
        check(!Mc264ScreenText.canOpenChatState(true, false, true, true, true, true, true, false, false, false, false, false, false, false, false, true), "open_chat dedicated");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, false, true, true, true, false, false, false, false, false, false, false, false, true), "open_chat no level");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, true, false, true, true, false, false, false, false, false, false, false, false, true), "open_chat no player");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, true, true, false, true, false, false, false, false, false, false, false, false, true), "open_chat no conn");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, true, false, false, false, false, false, false, false, true), "open_chat overlay");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, false, true, false, false, false, false, false, false, true), "open_chat dead");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, false, false, true, false, false, false, false, false, true), "open_chat removed");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, false, false, false, true, false, false, false, false, true), "open_chat death screen");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, false, false, false, false, false, true, false, true, true), "open_chat !shouldCloseOnEsc");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, false, false, false, false, false, true, true, false, true), "open_chat protected screen");
        check(!Mc264ScreenText.canOpenChatState(true, false, false, true, true, true, true, false, false, false, false, false, false, false, false, false), "open_chat disallowed");

        byte[] hi = "hi".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        checkEq(-1, Mc264ScreenText.handleOpenChat(null, null, null, 2, out, 1), "open_chat null in");
        checkEq(-1, Mc264ScreenText.handleOpenChat(null, null, hi, -1, out, 1), "open_chat neg len");
        checkEq(-1, Mc264ScreenText.handleOpenChat(null, null, hi, 3, out, 1), "open_chat short backing");
        checkEq(-1, Mc264ScreenText.handleOpenChat(null, null, hi, 2, null, 1), "open_chat null out");
        checkEq(-1, Mc264ScreenText.handleOpenChat(null, null, hi, 2, out, 0), "open_chat zero outCap");
        out[0] = 9;
        checkEq(1, Mc264ScreenText.handleOpenChat(null, null, null, 0, out, 1), "open_chat empty null mc");
        checkEq(0, out[0], "open_chat empty null mc -> false");
        checkEq(1, Mc264ScreenText.handleOpenChat(null, null, "a\nb".getBytes(java.nio.charset.StandardCharsets.UTF_8), 3, out, 1), "open_chat newline -> 1B");
        checkEq(0, out[0], "open_chat newline -> false");
        // #1486: Ui.set_screen_offset (SYNC_OP_SET_SCREEN_OFFSET = 217) state, pose, PiP & mouse math.
        Mc264ScreenOffset.reset();
        checkEq(217, DebugScreenCodec.SYNC_OP_SET_SCREEN_OFFSET, "SYNC_OP_SET_SCREEN_OFFSET == 217");
        check(!Mc264ScreenOffset.isActive(), "screen_offset initially inactive");
        byte[] soReq = new byte[DebugScreenCodec.SCREEN_OFFSET_SYNC_BYTES];
        checkEq(-1, Mc264ScreenOffset.handleSyncSet(null, null, 12, out, 1), "screen_offset null in");
        checkEq(-1, Mc264ScreenOffset.handleSyncSet(null, soReq, 11, out, 1), "screen_offset short len");
        checkEq(-1, Mc264ScreenOffset.handleSyncSet(null, new byte[8], 12, out, 1), "screen_offset short backing");
        checkEq(-1, Mc264ScreenOffset.handleSyncSet(null, soReq, 12, null, 1), "screen_offset null out");
        checkEq(-1, Mc264ScreenOffset.handleSyncSet(null, soReq, 12, out, 0), "screen_offset zero outCap");
        out[0] = 9;
        checkEq(1, Mc264ScreenOffset.handleSyncSet(null, soReq, 12, out, 1), "screen_offset null mc -> 1B");
        checkEq(0, out[0], "screen_offset null mc -> false");

        Object scrA = new Object();
        Object scrB = new Object();
        check(!Mc264ScreenOffset.setOffset(0, 0.0f, -9.0f, null), "non-zero with no screen rejected");
        check(Mc264ScreenOffset.setOffset(0, 0.0f, 0.0f, null), "(0,0) with no screen allowed");
        check(!Mc264ScreenOffset.setOffset(-1, 1.0f, 1.0f, scrA), "neg slot rejected");
        check(!Mc264ScreenOffset.setOffset(1024, 1.0f, 1.0f, scrA), "over slot rejected");
        check(!Mc264ScreenOffset.setOffset(0, Float.NaN, 0.0f, scrA), "NaN dx rejected");
        check(!Mc264ScreenOffset.setOffset(0, 0.0f, Float.POSITIVE_INFINITY, scrA), "+Inf dy rejected");
        check(!Mc264ScreenOffset.setOffset(0, Float.NEGATIVE_INFINITY, 0.0f, scrA), "-Inf dx rejected");
        check(Mc264ScreenOffset.setOffset(1, 3000.0f, -9.0f, scrA), "slot 1 set");
        check(Mc264ScreenOffset.isActive(), "active after slot 1");
        check(Mc264ScreenOffset.setOffset(2, 2000.0f, 4.0f, scrA), "slot 2 set");
        check(Mc264ScreenOffset.totalDx() == 4096.0f && Mc264ScreenOffset.totalDy() == -5.0f, "multi-slot sum clamped");
        check(!Mc264ScreenOffset.setOffset(2, Float.NaN, 1.0f, scrA), "NaN keeps prior slot 2");
        check(Mc264ScreenOffset.totalDx() == 4096.0f && Mc264ScreenOffset.totalDy() == -5.0f, "sum unchanged after NaN");
        // Cancelling slots turn off active fast path, yet clearSlot restores the remaining slot.
        check(Mc264ScreenOffset.setOffset(1, 12.0f, -9.0f, scrA), "slot 1 update");
        check(Mc264ScreenOffset.setOffset(2, -12.0f, 9.0f, scrA), "slot 2 cancels slot 1");
        check(!Mc264ScreenOffset.isActive(), "cancelled sum is inactive");
        checkEq(2, Mc264ScreenOffset.activeSlotCount(), "both cancelling slots retained");
        Mc264ScreenOffset.clearSlot(2);
        check(Mc264ScreenOffset.isActive() && Mc264ScreenOffset.totalDx() == 12.0f && Mc264ScreenOffset.totalDy() == -9.0f, "clearSlot restores slot 1");
        // Same-screen notification preserves offset; different screen or null clears it.
        Mc264ScreenOffset.onScreenChanged(scrA);
        check(Mc264ScreenOffset.isActive(), "same screen preserves offset");
        // Mouse shift applies only to boundScreen.
        net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(
            100.0, 50.0, new net.minecraft.client.input.MouseButtonInfo(0, 0));
        net.minecraft.client.input.MouseButtonEvent evA = Mc264ScreenOffset.shiftMouseEvent(scrA, ev);
        check(evA.x() == 88.0 && evA.y() == 59.0, "shiftMouseEvent subtracts (dx, dy)");
        check(Mc264ScreenOffset.shiftMouseEvent(scrB, ev) == ev, "shiftMouseEvent ignores other screen");
        check(Mc264ScreenOffset.shiftMouseX(scrA, 100.0) == 88.0 && Mc264ScreenOffset.shiftMouseY(scrA, 50.0) == 59.0, "shiftMouseX/Y");
        check(Mc264ScreenOffset.shiftMouseX(scrB, 100.0) == 100.0, "shiftMouseX ignores other screen");
        // Pose push/pop, nested background counter-translation, mouse/scissor filters, and mid-frame reset.
        org.joml.Matrix3x2fStack pose = new org.joml.Matrix3x2fStack(8);
        Mc264ScreenOffset.beginRenderPose(pose, 12.0f, -9.0f);
        check(pose.m20 == 12.0f && pose.m21 == -9.0f, "pose translated by (+dx, +dy)");
        checkEq(88, Mc264ScreenOffset.filterMouseX(100, false), "filterMouseX shifted");
        checkEq(59, Mc264ScreenOffset.filterMouseY(50, false), "filterMouseY shifted");
        checkEq(-1, Mc264ScreenOffset.filterMouseX(-1, true), "filterMouseX keeps suppressed -1");
        checkEq(-1, Mc264ScreenOffset.filterMouseY(-1, true), "filterMouseY keeps suppressed -1");
        checkEq(100, Mc264ScreenOffset.filterScissorPointX(88), "filterScissorPointX restores screen space");
        checkEq(50, Mc264ScreenOffset.filterScissorPointY(100, 59), "filterScissorPointY restores screen space");
        Mc264ScreenOffset.beginBackgroundPose(pose);
        Mc264ScreenOffset.beginBackgroundPose(pose); // nested (extractBackground -> extractTransparentBackground)
        check(pose.m20 == 0.0f && pose.m21 == 0.0f, "background counter-translated once to (0, 0)");
        checkEq(100, Mc264ScreenOffset.filterMouseX(100, false), "background keeps raw mouseX");
        Mc264ScreenOffset.endBackgroundPose(pose);
        check(pose.m20 == 0.0f && pose.m21 == 0.0f, "still unshifted while outer bg active");
        Mc264ScreenOffset.endBackgroundPose(pose);
        check(pose.m20 == 12.0f && pose.m21 == -9.0f, "pose restored after background");
        // PiP entity bounds shift while already-transformed scissorArea stays untouched.
        net.minecraft.client.gui.navigation.ScreenRectangle sc = new net.minecraft.client.gui.navigation.ScreenRectangle(38, 1, 49, 70);
        net.minecraft.client.renderer.state.gui.pip.GuiEntityRenderState pip0 =
            new net.minecraft.client.renderer.state.gui.pip.GuiEntityRenderState(
                null, new org.joml.Vector3f(), new org.joml.Quaternionf(), null, 26, 10, 75, 80, 30.0f, sc);
        net.minecraft.client.renderer.state.gui.pip.GuiEntityRenderState pip1 =
            (net.minecraft.client.renderer.state.gui.pip.GuiEntityRenderState) Mc264ScreenOffset.shiftPip(pip0, 12, -9);
        check(pip1.x0() == 38 && pip1.y0() == 1 && pip1.x1() == 87 && pip1.y1() == 71, "PiP entity rect shifted");
        check(pip1.scissorArea() == sc, "PiP scissorArea not double-shifted");
        check(pip1.bounds() != null && pip1.bounds().left() == 38 && pip1.bounds().top() == 1
            && pip1.bounds().width() == 49 && pip1.bounds().height() == 70, "PiP bounds recomputed");
        // Mid-frame reset still lets endRenderPose cleanly pop (including a leaked bg push on throw).
        Mc264ScreenOffset.beginBackgroundPose(pose);
        Mc264ScreenOffset.onScreenChanged(scrB);
        check(!Mc264ScreenOffset.isActive() && Mc264ScreenOffset.activeSlotCount() == 0, "screen change clears offsets");
        Mc264ScreenOffset.endRenderPose(pose);
        check(pose.m20 == 0.0f && pose.m21 == 0.0f, "endRenderPose pops cleanly after mid-frame reset");
        checkEq(100, Mc264ScreenOffset.filterMouseX(100, false), "filterMouseX inactive after exit");
        check(Mc264ScreenOffset.setOffset(3, 5.0f, 5.0f, scrB), "slot 3 on scrB");
        Mc264ScreenOffset.onScreenChanged(null);
        check(!Mc264ScreenOffset.isActive() && Mc264ScreenOffset.activeSlotCount() == 0, "null screen clears offsets");
        // -0.0 clears and folds to +0.0; clear works when no screen is open.
        check(Mc264ScreenOffset.setOffset(3, 5.0f, 5.0f, scrB), "slot 3 set again");
        check(Mc264ScreenOffset.setOffset(3, -0.0f, -0.0f, null), "(-0,-0) clears even with null screen");
        check(!Mc264ScreenOffset.isActive() && Float.floatToRawIntBits(Mc264ScreenOffset.totalDx()) == 0, "folded +0.0");
        Mc264ScreenOffset.reset();

        // #1763: Ui.set_death_screen validation, highest-slot precedence, fade math, disconnect & reset.
        Mc264DeathScreen.resetAll();
        try {
            check(!Mc264DeathScreen.isActive() && Mc264DeathScreen.activeStyle() == null, "ds initially inactive");
            check(!Mc264DeathScreen.onExtractBackground(null, null), "ds bg null fast-path");
            check(!Mc264DeathScreen.onVisitText(null, null), "ds text null fast-path");
            checkEq(-1, Mc264DeathScreen.handleSyncSetDeathScreen(new byte[35], 35, out, 1), "ds short req");
            byte[] dsReq = new byte[36];
            HostCallCodec.putLe32(dsReq, 0, 1024);
            checkEq(-1, Mc264DeathScreen.handleSyncSetDeathScreen(dsReq, 36, out, 1), "ds slot 1024 rejected");
            HostCallCodec.putLe32(dsReq, 0, 2);
            HostCallCodec.putLe32(dsReq, 20, 101);
            checkEq(-1, Mc264DeathScreen.handleSyncSetDeathScreen(dsReq, 36, out, 1), "ds fade 101 rejected");
            // Slot 2 sets title + extra; slot 5 overrides; clearing slot 5 restores slot 2.
            check(Mc264DeathScreen.setForSlot(2, "YOU DIED", 0xAA0000FF, 3.0f, 0x00000000, 0x200000CC, 40,
                com.marrow.hostcore.ClientMediaCodec.DEATH_SCREEN_CUSTOM_BG | com.marrow.hostcore.ClientMediaCodec.DEATH_SCREEN_HIDE_SCORE,
                "X: 10 Y: 64 Z: -5", 0xCCCCCCFF), "ds slot 2 set");
            check(Mc264DeathScreen.setForSlot(5, "SLAIN", 0, -1.0f, 0, 0, 0, 0, "", 0), "ds slot 5 set");
            check(Mc264DeathScreen.isActive() && "SLAIN".equals(Mc264DeathScreen.activeStyle().title()), "ds highest slot wins");
            check(Mc264DeathScreen.activeStyle().effectiveTitleScale() == 2.0f, "ds -1 scale -> 2.0f");
            Mc264DeathScreen.clearSlot(5);
            check("YOU DIED".equals(Mc264DeathScreen.activeStyle().title()), "ds clear slot 5 restores slot 2");
            checkEq(0x00000000, Mc264DeathScreen.activeStyle().bgTopArgb(), "ds transparent custom bg top");
            checkEq(0xCC200000, Mc264DeathScreen.activeStyle().bgBottomArgb(), "ds custom bg bottom ARGB");
            // Fade math.
            check(Mc264DeathScreen.computeFade(0, 0) == 1.0f, "ds fade 0 ticks -> 1.0");
            check(Mc264DeathScreen.computeFade(0, 40) == 0.0f, "ds fade start -> 0.0");
            check(Mc264DeathScreen.computeFade(20, 40) == 0.5f, "ds fade mid -> 0.5");
            check(Mc264DeathScreen.computeFade(80, 40) == 1.0f, "ds fade clamped -> 1.0");
            checkEq(0x80112233, Mc264DeathScreen.scaleArgbAlpha(0xFF112233, 0.5f), "ds scaleArgbAlpha half");
            checkEq(0x00112233, Mc264DeathScreen.scaleArgbAlpha(0xFF112233, 0.0f), "ds scaleArgbAlpha zero");
            // Disconnect clears transient extra while keeping local style; extra-only slot is removed.
            check(Mc264DeathScreen.setForSlot(9, "", 0, 0.0f, 0, 0, 0, 0, "coords", 0), "ds extra-only slot 9");
            Mc264DeathScreen.onDisconnect();
            checkEq(1, Mc264DeathScreen.activeSlotCount(), "ds disconnect removes extra-only slot 9");
            check("".equals(Mc264DeathScreen.activeStyle().extra()) && "YOU DIED".equals(Mc264DeathScreen.activeStyle().title()),
                "ds disconnect clears extra and keeps local title");
            // All-default clears slot 2.
            check(Mc264DeathScreen.setForSlot(2, "", 0, 0.0f, 0, 0, 0, 0, "", 0), "ds default clears slot 2");
            check(!Mc264DeathScreen.isActive(), "ds inactive after clear");
        } finally {
            Mc264DeathScreen.resetAll();
        }

        // #1682: Ui.set_screen_backdrop & Ui.set_hotbar_selection_offset state, math & lifecycle.
        check(!Mc264ScreenOffset.isBackdropActive(), "backdrop initially inactive");
        check(Mc264ScreenOffset.backdropAlpha() == 1.0f && Mc264ScreenOffset.backdropBlur() == 1.0f, "backdrop default (1,1)");
        byte[] bdReq = new byte[12];
        checkEq(-1, Mc264ScreenOffset.handleSyncSetBackdrop(null, bdReq, 11, out, 1), "backdrop short len");
        checkEq(-1, Mc264ScreenOffset.handleSyncSetBackdrop(null, bdReq, 12, out, 0), "backdrop zero outCap");
        checkEq(1, Mc264ScreenOffset.handleSyncSetBackdrop(null, bdReq, 12, out, 1), "backdrop null mc -> 1B");
        checkEq(0, out[0], "backdrop null mc -> false");
        check(!Mc264ScreenOffset.setBackdrop(0, 0.5f, 0.5f, null), "backdrop non-(1,1) with null screen rejected");
        check(Mc264ScreenOffset.setBackdrop(0, 1.0f, 1.0f, null), "backdrop (1,1) with null screen allowed");
        check(!Mc264ScreenOffset.setBackdrop(-1, 0.5f, 0.5f, scrA), "backdrop neg slot rejected");
        check(!Mc264ScreenOffset.setBackdrop(1024, 0.5f, 0.5f, scrA), "backdrop over slot rejected");
        check(!Mc264ScreenOffset.setBackdrop(0, Float.NaN, 1.0f, scrA), "backdrop NaN rejected");
        check(!Mc264ScreenOffset.setBackdrop(0, 1.0f, Float.POSITIVE_INFINITY, scrA), "backdrop +Inf rejected");
        check(!Mc264ScreenOffset.setBackdrop(0, -0.01f, 1.0f, scrA), "backdrop <0 rejected");
        check(!Mc264ScreenOffset.setBackdrop(0, 1.0f, 2.01f, scrA), "backdrop >2 rejected");
        check(Mc264ScreenOffset.setBackdrop(1, 0.5f, 1.5f, scrA), "backdrop slot 1 set");
        check(Mc264ScreenOffset.isBackdropActive(), "backdrop active after slot 1");
        check(Mc264ScreenOffset.setBackdrop(2, 0.5f, 2.0f, scrA), "backdrop slot 2 set");
        check(Mc264ScreenOffset.backdropAlpha() == 0.25f && Mc264ScreenOffset.backdropBlur() == 2.0f, "backdrop multiplied & clamped");
        check(!Mc264ScreenOffset.setBackdrop(2, 3.0f, 1.0f, scrA), "backdrop invalid keeps prior");
        check(Mc264ScreenOffset.backdropAlpha() == 0.25f && Mc264ScreenOffset.backdropBlur() == 2.0f, "backdrop unchanged after invalid");
        check(Mc264ScreenOffset.setBackdrop(1, 0.5f, 0.5f, scrA), "backdrop slot 1 0.5");
        check(Mc264ScreenOffset.setBackdrop(2, 2.0f, 2.0f, scrA), "backdrop slot 2 cancels to 1.0");
        check(!Mc264ScreenOffset.isBackdropActive() && Mc264ScreenOffset.backdropSlotCount() == 2, "backdrop cancelled slots retained");
        Mc264ScreenOffset.clearSlot(2);
        check(Mc264ScreenOffset.isBackdropActive() && Mc264ScreenOffset.backdropAlpha() == 0.5f, "backdrop clearSlot restores slot 1");
        check(Mc264ScreenOffset.setBackdrop(1, -0.0f, -0.0f, scrA), "backdrop -0.0 allowed");
        check(Float.floatToRawIntBits(Mc264ScreenOffset.backdropAlpha()) == 0 && Mc264ScreenOffset.shouldSkipBlurEffect(), "backdrop 0 folds +0 and skips blur");
        checkEq(0x00101010, Mc264ScreenOffset.scaleArgbAlpha(0xC0101010, 0.0f), "scaleArgbAlpha 0");
        checkEq(0x60101010, Mc264ScreenOffset.scaleArgbAlpha(0xC0101010, 0.5f), "scaleArgbAlpha 0.5");
        checkEq(0xFF101010, Mc264ScreenOffset.scaleArgbAlpha(0xC0101010, 2.0f), "scaleArgbAlpha clamped 255");
        checkEq(0, Mc264ScreenOffset.scaleBlurRadius(5, 0.0f), "scaleBlurRadius 0");
        checkEq(3, Mc264ScreenOffset.scaleBlurRadius(5, 0.5f), "scaleBlurRadius 0.5");
        checkEq(10, Mc264ScreenOffset.scaleBlurRadius(5, 2.0f), "scaleBlurRadius 2.0");

        check(!Mc264ScreenOffset.isHotbarSelectionActive(), "hotbar initially inactive");
        byte[] hbReq = new byte[8];
        checkEq(-1, Mc264ScreenOffset.handleSyncSetHotbarSelectionOffset(null, hbReq, 7, out, 1), "hotbar short len");
        checkEq(1, Mc264ScreenOffset.handleSyncSetHotbarSelectionOffset(null, hbReq, 8, out, 1), "hotbar null mc -> 1B");
        checkEq(0, out[0], "hotbar null mc -> false");
        check(!Mc264ScreenOffset.setHotbarSelectionOffset(-1, 5.0f), "hotbar neg slot");
        check(!Mc264ScreenOffset.setHotbarSelectionOffset(1024, 5.0f), "hotbar over slot");
        check(!Mc264ScreenOffset.setHotbarSelectionOffset(0, Float.NaN), "hotbar NaN");
        check(!Mc264ScreenOffset.setHotbarSelectionOffset(0, 2048.5f), "hotbar >2048");
        check(!Mc264ScreenOffset.setHotbarSelectionOffset(0, -2048.5f), "hotbar <-2048");
        check(Mc264ScreenOffset.setHotbarSelectionOffset(1, 1500.0f), "hotbar slot 1");
        check(Mc264ScreenOffset.setHotbarSelectionOffset(2, 1000.0f), "hotbar slot 2");
        check(Mc264ScreenOffset.isHotbarSelectionActive() && Mc264ScreenOffset.hotbarSelectionDx() == 2048.0f, "hotbar sum clamped");
        // Screen change clears backdrop, NOT hotbar selection offset.
        Mc264ScreenOffset.onScreenChanged(scrB);
        check(!Mc264ScreenOffset.isBackdropActive() && Mc264ScreenOffset.backdropSlotCount() == 0, "screen change clears backdrop");
        check(Mc264ScreenOffset.isHotbarSelectionActive() && Mc264ScreenOffset.hotbarSelectionDx() == 2048.0f, "screen change keeps hotbar offset");
        // Cancelling hotbar slots retained until clearSlot.
        check(Mc264ScreenOffset.setHotbarSelectionOffset(1, 10.0f), "hotbar s1 10");
        check(Mc264ScreenOffset.setHotbarSelectionOffset(2, -10.0f), "hotbar s2 -10");
        check(!Mc264ScreenOffset.isHotbarSelectionActive() && Mc264ScreenOffset.hotbarSelectionSlotCount() == 2, "hotbar cancelled retained");
        Mc264ClientParticles.clearSlot(2);
        check(Mc264ScreenOffset.isHotbarSelectionActive() && Mc264ScreenOffset.hotbarSelectionDx() == 10.0f, "hotbar clearSlot restores s1");
        check(Mc264ScreenOffset.setHotbarSelectionOffset(1, -0.0f), "hotbar -0 clears");
        check(!Mc264ScreenOffset.isHotbarSelectionActive() && Mc264ScreenOffset.hotbarSelectionSlotCount() == 0, "hotbar empty after -0");
        check(Mc264ScreenOffset.setBackdrop(3, 0.4f, 0.4f, scrB), "backdrop s3");
        check(Mc264ScreenOffset.setHotbarSelectionOffset(3, -8.0f), "hotbar s3");
        Mc264ClientParticles.reset();
        check(!Mc264ScreenOffset.isBackdropActive() && !Mc264ScreenOffset.isHotbarSelectionActive(), "reset clears backdrop & hotbar");
        // #1521: Ui.chat_history (219) & Ui.chat_history_add (220) contract & ArrayListDeque ordering.
        checkEq(219, DebugScreenCodec.SYNC_OP_CHAT_HISTORY_GET, "SYNC_OP_CHAT_HISTORY_GET == 219");
        checkEq(220, DebugScreenCodec.SYNC_OP_CHAT_HISTORY_ADD, "SYNC_OP_CHAT_HISTORY_ADD == 220");
        // #1633: Ui.set_chat_history_limit (SYNC_OP_SET_CHAT_HISTORY_LIMIT = 222) contract & max-wins state.
        Mc264ChatPolicy.reset();
        checkEq(222, DebugScreenCodec.SYNC_OP_SET_CHAT_HISTORY_LIMIT, "SYNC_OP_SET_CHAT_HISTORY_LIMIT == 222");
        checkEq(100, Mc264ChatPolicy.historyLimit(), "chat limit default 100");
        byte[] clReq = new byte[DebugScreenCodec.CHAT_HISTORY_LIMIT_SYNC_BYTES];
        checkEq(-1, Mc264ChatPolicy.handleSetHistoryLimit(null, null, 8, out, 1), "chat limit null in");
        checkEq(-1, Mc264ChatPolicy.handleSetHistoryLimit(null, clReq, 7, out, 1), "chat limit short len");
        checkEq(-1, Mc264ChatPolicy.handleSetHistoryLimit(null, new byte[4], 8, out, 1), "chat limit short backing");
        checkEq(-1, Mc264ChatPolicy.handleSetHistoryLimit(null, clReq, 8, null, 1), "chat limit null out");
        checkEq(-1, Mc264ChatPolicy.handleSetHistoryLimit(null, clReq, 8, out, 0), "chat limit zero outCap");
        com.marrow.hostcore.PlayerOpsCodec.putLe32(clReq, 0, 1);
        com.marrow.hostcore.PlayerOpsCodec.putLe32(clReq, 4, 2000);
        checkEq(1, Mc264ChatPolicy.handleSetHistoryLimit(null, clReq, 8, out, 1), "chat limit early-init null mc");
        checkEq(1, out[0], "chat limit early-init ok");
        checkEq(2000, Mc264ChatPolicy.historyLimit(), "chat limit 2000");
        check(!Mc264ChatPolicy.setHistoryLimit(-1, 500), "chat limit neg slot");
        check(!Mc264ChatPolicy.setHistoryLimit(1024, 500), "chat limit over slot");
        check(!Mc264ChatPolicy.setHistoryLimit(1, 1), "chat limit 1 rejected");
        check(!Mc264ChatPolicy.setHistoryLimit(1, 99), "chat limit 99 rejected");
        check(!Mc264ChatPolicy.setHistoryLimit(1, 16_385), "chat limit 16385 rejected");
        check(!Mc264ChatPolicy.setHistoryLimit(1, -1), "chat limit u32 max rejected");
        checkEq(2000, Mc264ChatPolicy.historyLimit(), "invalid keeps prior 2000");
        check(Mc264ChatPolicy.setHistoryLimit(2, 500), "slot 2 500");
        checkEq(2000, Mc264ChatPolicy.historyLimit(), "max wins (2000 > 500)");
        check(Mc264ChatPolicy.setHistoryLimit(2, 16_384), "slot 2 16384");
        checkEq(16_384, Mc264ChatPolicy.historyLimit(), "max wins 16384");
        Mc264ChatPolicy.clearSlot(2);
        checkEq(2000, Mc264ChatPolicy.historyLimit(), "clearSlot 2 falls back to 2000");
        check(Mc264ChatPolicy.setHistoryLimit(1, 0), "slot 1 clear via 0");
        checkEq(100, Mc264ChatPolicy.historyLimit(), "empty restores 100");
        checkEq(0, Mc264ChatPolicy.activeLimitSlotCount(), "no active limit slots");
        // ArrayListDeque grows past initial 100 and trimRecent evicts oldest.
        net.minecraft.util.ArrayListDeque<String> bigDq = new net.minecraft.util.ArrayListDeque<>(100);
        for (int i = 0; i < 250; i++) bigDq.addLast("line-" + i);
        checkEq(250, bigDq.size(), "ArrayListDeque grows past 100");
        Mc264ChatPolicy.trimRecent(bigDq, 100);
        checkEq(100, bigDq.size(), "trimRecent shrinks to 100");
        check("line-150".equals(bigDq.peekFirst()) && "line-249".equals(bigDq.peekLast()), "trimRecent keeps newest 100");
        Mc264ChatPolicy.reset();
        // #1758: Ui.screen_button_hide (SYNC_OP_SCREEN_BUTTON_HIDE = 230) wire guard & SCREEN_BUTTON_CLOSE_GAP geometry.
        {
            byte[] sbReq = new byte[DebugScreenCodec.SCREEN_BUTTON_HIDE_SYNC_BYTES];
            checkEq(-1, Mc264HudPhases.handleScreenButtonHide(null, sbReq, 11, out, 1), "i1758: short req");
            com.marrow.hostcore.PlayerOpsCodec.putLe64(sbReq, 0, com.marrow.hostcore.ComponentInternBridge.xxh64("menu.online"));
            com.marrow.hostcore.PlayerOpsCodec.putLe32(sbReq, 8, DebugScreenCodec.SCREEN_BUTTON_CLOSE_GAP);
            checkEq(1, Mc264HudPhases.handleScreenButtonHide(null, sbReq, 12, out, 1), "i1758: null mc rc");
            checkEq(0, out[0], "i1758: null mc false");

            // Case 1: 2-button half-width row (PauseScreen 204 px: 138..236 and 244..342) -> widen survivor.
            int[] xs1 = { 138, 138 };
            int[] ys1 = { 120, 144 };
            int[] ws1 = { 98, 204 };
            int[] hs1 = { 20, 20 };
            boolean[] p1 = { false, false };
            DebugScreenCodec.applyScreenButtonCloseGap(xs1, ys1, ws1, hs1, p1, 244, 120, 98, 20, 480);
            checkEq(138, xs1[0], "i1758: widen x");
            checkEq(204, ws1[0], "i1758: widen w");
            checkEq(144, ys1[1], "i1758: lower row stays when sibling widened");

            // Case 2: full-width TitleScreen menu.online (140, 124, 200, 20) -> shift lower rows + flanking icons, keep credits pinned.
            int[] xs2 = { 140, 116, 140, 242, 344, 300 };
            int[] ys2 = { 100, 160, 160, 160, 160, 260 };
            int[] ws2 = { 200, 20, 98, 98, 20, 170 };
            int[] hs2 = { 20, 20, 20, 20, 20, 10 };
            boolean[] p2 = { false, false, false, false, false, true };
            DebugScreenCodec.applyScreenButtonCloseGap(xs2, ys2, ws2, hs2, p2, 140, 124, 200, 20, 480);
            checkEq(100, ys2[0], "i1758: above untouched");
            checkEq(136, ys2[1], "i1758: left flank shifted");
            checkEq(136, ys2[2], "i1758: options shifted");
            checkEq(136, ys2[3], "i1758: quit shifted");
            checkEq(136, ys2[4], "i1758: right flank shifted");
            checkEq(260, ys2[5], "i1758: credits pinned");

            // Case 3: 3-icon row (206, 230, 254; center 240), hide middle (230) -> re-center 2 icons (218, 242).
            int[] xs3 = { 206, 254 };
            int[] ys3 = { 144, 144 };
            int[] ws3 = { 20, 20 };
            int[] hs3 = { 20, 20 };
            boolean[] p3 = { false, false };
            DebugScreenCodec.applyScreenButtonCloseGap(xs3, ys3, ws3, hs3, p3, 230, 144, 20, 20, 480);
            checkEq(218, xs3[0], "i1758: icon 0 recentered");
            checkEq(242, xs3[1], "i1758: icon 1 recentered");
        }
        // #1757: Ui.set_toast_suppress (SYNC_OP_SET_TOAST_SUPPRESS = 229) per-slot OR, invalid bits, SystemToastId safety.
        Mc264HudPhases.resetToastSuppress();
        try {
            checkEq(0, Mc264HudPhases.activeToastSuppressMask(), "i1757: default 0");
            check(!Mc264HudPhases.shouldSuppressNowPlayingToast(), "i1757: now playing default false");
            byte[] tsReq = new byte[DebugScreenCodec.TOAST_SUPPRESS_SYNC_BYTES];
            checkEq(-1, Mc264HudPhases.handleSetToastSuppress(null, tsReq, 7, out, 1), "i1757: short req");
            com.marrow.hostcore.PlayerOpsCodec.putLe32(tsReq, 0, 1);
            com.marrow.hostcore.PlayerOpsCodec.putLe32(tsReq, 4, DebugScreenCodec.TOAST_UNSECURE_SERVER | DebugScreenCodec.TOAST_NOW_PLAYING);
            checkEq(1, Mc264HudPhases.handleSetToastSuppress(null, tsReq, 8, out, 1), "i1757: set rc");
            checkEq(1, out[0], "i1757: set ok");
            check(Mc264HudPhases.shouldSuppressNowPlayingToast(), "i1757: now playing suppressed");
            // Unknown bit rejected without wiping prior mask.
            check(!Mc264HudPhases.setToastSuppress(1, 0x40), "i1757: unknown bit rejected");
            checkEq(DebugScreenCodec.TOAST_UNSECURE_SERVER | DebugScreenCodec.TOAST_NOW_PLAYING,
                Mc264HudPhases.activeToastSuppressMask(), "i1757: prior preserved");
            // Multi-slot OR + clearSlot.
            check(Mc264HudPhases.setToastSuppress(2, DebugScreenCodec.TOAST_RECIPE | DebugScreenCodec.TOAST_FRIEND), "i1757: slot 2");
            checkEq(DebugScreenCodec.TOAST_UNSECURE_SERVER | DebugScreenCodec.TOAST_NOW_PLAYING
                | DebugScreenCodec.TOAST_RECIPE | DebugScreenCodec.TOAST_FRIEND,
                Mc264HudPhases.activeToastSuppressMask(), "i1757: OR combined");
            Mc264HudPhases.clearToastSuppressSlot(1);
            checkEq(DebugScreenCodec.TOAST_RECIPE | DebugScreenCodec.TOAST_FRIEND,
                Mc264HudPhases.activeToastSuppressMask(), "i1757: slot 1 cleared");
            // SystemToastId classification: only UNSECURE_SERVER_WARNING and FRIEND_SYSTEM_NOTIFICATION; never errors or Ui.show_toast.
            checkEq(DebugScreenCodec.TOAST_UNSECURE_SERVER,
                Mc264HudPhases.classifySystemToastIdBit(net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.UNSECURE_SERVER_WARNING),
                "i1757: unsecure server");
            checkEq(DebugScreenCodec.TOAST_FRIEND,
                Mc264HudPhases.classifySystemToastIdBit(net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.FRIEND_SYSTEM_NOTIFICATION),
                "i1757: friend sys");
            checkEq(0, Mc264HudPhases.classifySystemToastIdBit(net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.LOW_DISK_SPACE), "i1757: low disk kept");
            checkEq(0, Mc264HudPhases.classifySystemToastIdBit(net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.CHUNK_LOAD_FAILURE), "i1757: chunk load kept");
            checkEq(0, Mc264HudPhases.classifySystemToastIdBit(net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.CHUNK_SAVE_FAILURE), "i1757: chunk save kept");
            checkEq(0, Mc264HudPhases.classifySystemToastIdBit(net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.PACK_LOAD_FAILURE), "i1757: pack load kept");
            checkEq(0, Mc264HudPhases.classifySystemToastIdBit(net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId.WORLD_ACCESS_FAILURE), "i1757: world access kept");
            checkEq(0, Mc264HudPhases.classifySystemToastIdBit(new net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId()), "i1757: Ui.show_toast fresh token kept");
            check(Mc264HudPhases.setToastSuppress(2, 0), "i1757: slot 2 cleared via 0");
            checkEq(0, Mc264HudPhases.activeToastSuppressMask(), "i1757: back to 0");
        } finally {
            Mc264HudPhases.resetToastSuppress();
        }
        // #1713: Ui.chat_line_decorate (227) & Ui.chat_line_hide (228): ordering, OR, eviction, clear, dirty flag.
        Mc264ChatPolicy.reset();
        try {
            check(!Mc264ChatPolicy.isLineEditsActive(), "i1713: inactive by default");
            Object m1 = new Object();
            Object m2 = new Object();
            // Unknown seq rejected when setting; no-op clear returns true.
            check(!Mc264ChatPolicy.setChatLineDecoration(1, 1L, "[t] ", ""), "i1713: unknown seq decor rejected");
            check(!Mc264ChatPolicy.setChatLineHidden(1, 1L, true), "i1713: unknown seq hide rejected");
            check(Mc264ChatPolicy.setChatLineDecoration(1, 1L, "", ""), "i1713: clear unknown ok");
            check(Mc264ChatPolicy.setChatLineHidden(1, 1L, false), "i1713: unhide unknown ok");
            check(!Mc264ChatPolicy.isDisplayDirty(), "i1713: still clean");

            Mc264ChatPolicy.onChatMessageRecorded(1L, m1);
            Mc264ChatPolicy.onChatMessageRecorded(2L, m2);
            // Slot 3 then slot 1 -> ascending slot order (1 then 3).
            check(Mc264ChatPolicy.setChatLineDecoration(3, 1L, "B3:", " (3)"), "i1713: slot 3 decor");
            check(Mc264ChatPolicy.setChatLineDecoration(1, 1L, "[12:00] ", "!"), "i1713: slot 1 decor");
            check(Mc264ChatPolicy.isLineEditsActive() && Mc264ChatPolicy.isDisplayDirty(), "i1713: active & dirty");
            Mc264ChatPolicy.Decoration cd = Mc264ChatPolicy.combinedDecoration(m1);
            check(cd != null && "[12:00] B3:".equals(cd.before()) && "! (3)".equals(cd.after()), "i1713: ascending slot order");
            check(Mc264ChatPolicy.combinedDecoration(m2) == null, "i1713: m2 undecorated");

            // Wire handler for hide (13 B) + per-(slot, seq) OR.
            byte[] hReq = new byte[DebugScreenCodec.CHAT_LINE_HIDE_SYNC_BYTES];
            com.marrow.hostcore.PlayerOpsCodec.putLe32(hReq, 0, 1);
            com.marrow.hostcore.PlayerOpsCodec.putLe64(hReq, 4, 2L);
            hReq[12] = 1;
            checkEq(1, Mc264ChatPolicy.handleChatLineHide(null, hReq, 13, out, 1), "i1713: hide rc");
            checkEq(1, out[0], "i1713: hide ok");
            check(Mc264ChatPolicy.setChatLineHidden(3, 2L, true), "i1713: slot 3 hide");
            check(Mc264ChatPolicy.isMessageHidden(m2), "i1713: m2 hidden");
            Mc264ChatPolicy.clearSlot(1);
            check(Mc264ChatPolicy.isMessageHidden(m2), "i1713: m2 still hidden by slot 3");
            Mc264ChatPolicy.Decoration cd2 = Mc264ChatPolicy.combinedDecoration(m1);
            check(cd2 != null && "B3:".equals(cd2.before()) && " (3)".equals(cd2.after()), "i1713: slot 1 removed");

            // Wire handler for decorate (rejects section sign).
            byte[] dReq = new byte[18];
            com.marrow.hostcore.PlayerOpsCodec.putLe32(dReq, 0, 3);
            com.marrow.hostcore.PlayerOpsCodec.putLe64(dReq, 4, 1L);
            dReq[12] = 2; dReq[13] = 0; dReq[14] = 0; dReq[15] = 0;
            dReq[16] = (byte) 0xC2; dReq[17] = (byte) 0xA7;
            checkEq(1, Mc264ChatPolicy.handleChatLineDecorate(null, dReq, 18, out, 1), "i1713: bad decor rc");
            checkEq(0, out[0], "i1713: section sign rejected");

            // Eviction past default historyLimit (100) prunes m1 and m2 edits.
            for (long s = 3L; s <= 102L; s++) {
                Mc264ChatPolicy.onChatMessageRecorded(s, new Object());
            }
            check(!Mc264ChatPolicy.isLineEditsActive(), "i1713: evicted edits pruned");
            check(Mc264ChatPolicy.combinedDecoration(m1) == null && !Mc264ChatPolicy.isMessageHidden(m2), "i1713: pruned");

            // onChatMessagesCleared clears edits and resets dirty.
            Object m103 = new Object();
            Mc264ChatPolicy.onChatMessageRecorded(103L, m103);
            check(Mc264ChatPolicy.setChatLineHidden(3, 103L, true), "i1713: hide 103");
            Mc264ChatPolicy.onChatMessagesCleared();
            check(!Mc264ChatPolicy.isLineEditsActive() && !Mc264ChatPolicy.isDisplayDirty(), "i1713: cleared on clearMessages");
        } finally {
            Mc264ChatPolicy.reset();
        }
        // #1678: Ui.set_chat_line_style (SYNC_OP_SET_CHAT_LINE_STYLE = 225) max fade_in_ms, OR flags, fade math, clear.
        Mc264ChatPolicy.reset();
        try {
            check(!Mc264ChatPolicy.isLineStyleActive(), "i1678: inactive by default");
            byte[] lsReq = new byte[DebugScreenCodec.CHAT_LINE_STYLE_SYNC_BYTES];
            checkEq(-1, Mc264ChatPolicy.handleSetChatLineStyle(null, lsReq, 11, out, 1), "i1678: short req");
            com.marrow.hostcore.PlayerOpsCodec.putLe32(lsReq, 0, 1);
            com.marrow.hostcore.PlayerOpsCodec.putLe32(lsReq, 4, 200);
            com.marrow.hostcore.PlayerOpsCodec.putLe32(lsReq, 8, 0);
            checkEq(1, Mc264ChatPolicy.handleSetChatLineStyle(null, lsReq, 12, out, 1), "i1678: set slot 1 rc");
            checkEq(1, out[0], "i1678: set slot 1 ok");
            check(Mc264ChatPolicy.isLineStyleActive() && Mc264ChatPolicy.fadeInMs() == 200 && Mc264ChatPolicy.lineFlags() == 0,
                "i1678: slot 1 active");
            // Invalid values rejected without wiping prior value.
            check(!Mc264ChatPolicy.setChatLineStyle(1, 2001, 0), "i1678: >2000 rejected");
            check(!Mc264ChatPolicy.setChatLineStyle(1, 100, 2), "i1678: unknown flag rejected");
            checkEq(200, Mc264ChatPolicy.fadeInMs(), "i1678: prior preserved");
            // Multi-slot: max fade_in_ms, OR flags.
            check(Mc264ChatPolicy.setChatLineStyle(2, 100, DebugScreenCodec.CHAT_LINE_HIDE_INDICATOR), "i1678: slot 2 ok");
            checkEq(200, Mc264ChatPolicy.fadeInMs(), "i1678: max fade 200");
            checkEq(DebugScreenCodec.CHAT_LINE_HIDE_INDICATOR, Mc264ChatPolicy.lineFlags(), "i1678: OR flags");
            // Fade math: newly added message fades 0 -> 0.5 -> 1.0 (multiplied by vanilla alpha 0.8);
            // untracked (re-laid-out / old) message stays at 0.8.
            Object msgNew = new Object();
            Object msgOld = new Object();
            long t0 = 1_000_000_000L;
            Mc264ChatPolicy.recordArrivalAt(msgNew, t0);
            check(Math.abs(Mc264ChatPolicy.computeFadeAlpha(0.8f, msgOld, t0) - 0.8f) < 1e-5f, "i1678: old msg no fade");
            check(Mc264ChatPolicy.computeFadeAlpha(0.8f, msgNew, t0) == 0.0f, "i1678: t=0 alpha 0");
            check(Math.abs(Mc264ChatPolicy.computeFadeAlpha(0.8f, msgNew, t0 + 100_000_000L) - 0.4f) < 1e-5f, "i1678: t=half alpha 0.4");
            check(Math.abs(Mc264ChatPolicy.computeFadeAlpha(0.8f, msgNew, t0 + 200_000_000L) - 0.8f) < 1e-5f, "i1678: t=end alpha 0.8");
            // Clear slot 1 -> falls back to slot 2 (100 ms, HIDE_INDICATOR); clear slot 2 -> inactive.
            Mc264ChatPolicy.clearSlot(1);
            checkEq(100, Mc264ChatPolicy.fadeInMs(), "i1678: slot 1 cleared -> 100");
            check(Mc264ChatPolicy.setChatLineStyle(2, 0, 0), "i1678: slot 2 (0,0) clears");
            check(!Mc264ChatPolicy.isLineStyleActive(), "i1678: inactive after clear");
        } finally {
            Mc264ChatPolicy.reset();
        }
        // #1638: Ui.set_chat_keep (SYNC_OP_SET_CHAT_KEEP = 223) per-slot OR & disconnect clear matrix.
        Mc264ChatPolicy.reset();
        checkEq(223, DebugScreenCodec.SYNC_OP_SET_CHAT_KEEP, "SYNC_OP_SET_CHAT_KEEP == 223");
        checkEq(0, Mc264ChatPolicy.keepFlags(), "chat keep default 0");
        byte[] ckReq = new byte[DebugScreenCodec.CHAT_KEEP_SYNC_BYTES];
        checkEq(-1, Mc264ChatPolicy.handleSetChatKeep(null, null, 8, out, 1), "chat keep null in");
        checkEq(-1, Mc264ChatPolicy.handleSetChatKeep(null, ckReq, 7, out, 1), "chat keep short len");
        checkEq(-1, Mc264ChatPolicy.handleSetChatKeep(null, ckReq, 8, null, 1), "chat keep null out");
        checkEq(-1, Mc264ChatPolicy.handleSetChatKeep(null, ckReq, 8, out, 0), "chat keep zero outCap");
        com.marrow.hostcore.PlayerOpsCodec.putLe32(ckReq, 0, 1);
        ckReq[4] = DebugScreenCodec.CHAT_KEEP_MESSAGES;
        ckReq[5] = 1; // non-zero pad rejected
        checkEq(1, Mc264ChatPolicy.handleSetChatKeep(null, ckReq, 8, out, 1), "chat keep bad pad -> 1B");
        checkEq(0, out[0], "chat keep bad pad -> false");
        ckReq[5] = 0;
        checkEq(1, Mc264ChatPolicy.handleSetChatKeep(null, ckReq, 8, out, 1), "chat keep early-init ok");
        checkEq(1, out[0], "chat keep slot 1 true");
        checkEq(DebugScreenCodec.CHAT_KEEP_MESSAGES, Mc264ChatPolicy.keepFlags(), "chat keep MESSAGES");
        check(!Mc264ChatPolicy.setChatKeep(1, 4), "chat keep unknown bit rejected");
        check(!Mc264ChatPolicy.setChatKeep(-1, 1), "chat keep neg slot");
        check(!Mc264ChatPolicy.setChatKeep(1024, 1), "chat keep over slot");
        checkEq(DebugScreenCodec.CHAT_KEEP_MESSAGES, Mc264ChatPolicy.keepFlags(), "unknown bit keeps prior");
        check(Mc264ChatPolicy.setChatKeep(2, DebugScreenCodec.CHAT_KEEP_SENT), "slot 2 SENT");
        checkEq(DebugScreenCodec.CHAT_KEEP_MASK, Mc264ChatPolicy.keepFlags(), "OR -> 0x3");
        // All (flags, clearSent) disconnect actions.
        checkEq(Mc264ChatPolicy.ACTION_CLEAR_ALL, Mc264ChatPolicy.disconnectClearAction(0, true), "0,true -> ALL");
        checkEq(Mc264ChatPolicy.ACTION_CLEAR_MESSAGES_ONLY, Mc264ChatPolicy.disconnectClearAction(0, false), "0,false -> MSG");
        checkEq(Mc264ChatPolicy.ACTION_CLEAR_SENT_ONLY, Mc264ChatPolicy.disconnectClearAction(1, true), "MSG,true -> SENT_ONLY");
        checkEq(Mc264ChatPolicy.ACTION_KEEP_ALL, Mc264ChatPolicy.disconnectClearAction(1, false), "MSG,false -> KEEP_ALL");
        checkEq(Mc264ChatPolicy.ACTION_CLEAR_MESSAGES_ONLY, Mc264ChatPolicy.disconnectClearAction(2, true), "SENT,true -> MSG_ONLY");
        checkEq(Mc264ChatPolicy.ACTION_CLEAR_MESSAGES_ONLY, Mc264ChatPolicy.disconnectClearAction(2, false), "SENT,false -> MSG_ONLY");
        checkEq(Mc264ChatPolicy.ACTION_KEEP_ALL, Mc264ChatPolicy.disconnectClearAction(3, true), "BOTH,true -> KEEP_ALL");
        checkEq(Mc264ChatPolicy.ACTION_KEEP_ALL, Mc264ChatPolicy.disconnectClearAction(3, false), "BOTH,false -> KEEP_ALL");
        // clearSentDeque clears recentChat and re-seeds persisted CommandHistory.
        net.minecraft.util.ArrayListDeque<String> sentDq = new net.minecraft.util.ArrayListDeque<>(10);
        sentDq.addLast("hi");
        sentDq.addLast("/home");
        Mc264ChatPolicy.clearSentDeque(sentDq, java.util.List.of("/saved1", "/saved2"));
        checkEq(2, sentDq.size(), "clearSentDeque re-seeded");
        check("/saved1".equals(sentDq.peekFirst()) && "/saved2".equals(sentDq.peekLast()), "clearSentDeque order");
        Mc264ChatPolicy.clearSlot(1);
        checkEq(DebugScreenCodec.CHAT_KEEP_SENT, Mc264ChatPolicy.keepFlags(), "clearSlot 1 leaves SENT");
        check(Mc264ChatPolicy.setChatKeep(2, 0), "slot 2 clear via 0");
        checkEq(0, Mc264ChatPolicy.keepFlags(), "empty restores 0");
        Mc264ChatPolicy.reset();
        byte[] chReq = new byte[4];
        byte[] chOut = new byte[64];
        checkEq(-1, Mc264ScreenText.handleChatHistoryGet(null, null, 4, chOut, 64), "chat_history null in");
        checkEq(-1, Mc264ScreenText.handleChatHistoryGet(null, chReq, 3, chOut, 64), "chat_history short len");
        checkEq(-1, Mc264ScreenText.handleChatHistoryGet(null, chReq, 4, null, 64), "chat_history null out");
        checkEq(-1, Mc264ScreenText.handleChatHistoryGet(null, chReq, 4, chOut, 3), "chat_history short outCap");
        checkEq(4, Mc264ScreenText.handleChatHistoryGet(null, chReq, 4, chOut, 64), "chat_history null mc -> 4B");
        checkEq(-1, com.marrow.hostcore.PlayerOpsCodec.le32(chOut, 0), "chat_history null mc -> -1");
        checkEq(-1, Mc264ScreenText.handleChatHistoryAdd(null, null, 2, out, 1), "chat_history_add null in");
        checkEq(-1, Mc264ScreenText.handleChatHistoryAdd(null, hi, -1, out, 1), "chat_history_add neg len");
        checkEq(-1, Mc264ScreenText.handleChatHistoryAdd(null, hi, 2, null, 1), "chat_history_add null out");
        checkEq(-1, Mc264ScreenText.handleChatHistoryAdd(null, hi, 2, out, 0), "chat_history_add zero outCap");
        out[0] = 9;
        checkEq(1, Mc264ScreenText.handleChatHistoryAdd(null, hi, 2, out, 1), "chat_history_add null mc -> 1B");
        checkEq(0, out[0], "chat_history_add null mc -> false");
        net.minecraft.util.ArrayListDeque<String> dq = new net.minecraft.util.ArrayListDeque<>(100);
        dq.addLast("/oldest");
        dq.addLast("middle");
        dq.addLast("/newest");
        checkEq(11, DebugScreenCodec.encodeChatHistoryReply(dq, 0L, chOut, 64), "deque idx 0 len");
        checkEq(7, com.marrow.hostcore.PlayerOpsCodec.le32(chOut, 0), "deque idx 0 total");
        check("/newest".equals(new String(chOut, 4, 7, java.nio.charset.StandardCharsets.UTF_8)), "deque idx 0 newest");
        checkEq(4, DebugScreenCodec.encodeChatHistoryReply(dq, 0L, chOut, 4), "deque idx 0 probe");
        checkEq(7, com.marrow.hostcore.PlayerOpsCodec.le32(chOut, 0), "deque idx 0 probe total");
        checkEq(11, DebugScreenCodec.encodeChatHistoryReply(dq, 2L, chOut, 64), "deque idx 2 len");
        check("/oldest".equals(new String(chOut, 4, 7, java.nio.charset.StandardCharsets.UTF_8)), "deque idx 2 oldest");
        checkEq(4, DebugScreenCodec.encodeChatHistoryReply(dq, 3L, chOut, 64), "deque idx 3 oob");
        checkEq(-1, com.marrow.hostcore.PlayerOpsCodec.le32(chOut, 0), "deque idx 3 -> -1");
        checkEq(4, DebugScreenCodec.encodeChatHistoryReply(dq, 0xFFFF_FFFFL, chOut, 64), "deque u32 max oob");
        checkEq(-1, com.marrow.hostcore.PlayerOpsCodec.le32(chOut, 0), "deque u32 max -> -1");

        boolean openChecksThread = false;
        boolean openChecksEsc = false;
        boolean openChecksAbilities = false;
        boolean openSchedules = false;
        for (MethodModel mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            if (mm.code().isEmpty()) continue;
            if (mn.equals("handleOpenChat") || mn.equals("openChatNow") || mn.equals("isOpenChatAllowedNow")) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String name = inv.name().stringValue();
                        check(!name.equals("handleChatInput") && !name.equals("sendChat")
                                && !name.equals("sendCommand") && !name.equals("sendUnvalidatedCommand"),
                            "open_chat never submits: " + mn + "." + name);
                        if (name.equals("isSameThread")) openChecksThread = true;
                        if (name.equals("shouldCloseOnEsc")) openChecksEsc = true;
                        if (name.equals("chatAbilities")) openChecksAbilities = true;
                        if (name.equals("schedule")) openSchedules = true;
                    }
                }
            }
        }
        check(openChecksThread && openChecksEsc && openChecksAbilities && openSchedules,
            "open_chat checks thread/esc/abilities and schedules during dispatch");
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code EditBox.<clinit>}. */
    private static final class ChatInputEditBoxChecks {
        static void run() {
            net.minecraft.client.gui.components.EditBox box = new net.minecraft.client.gui.components.EditBox(
                null, 0, 0, 200, 12, net.minecraft.network.chat.Component.translatable("chat.editBox"));
            box.setMaxLength(net.minecraft.SharedConstants.MAX_CHAT_LENGTH);
            java.util.List<String> edits = new java.util.ArrayList<>();
            box.setResponder(edits::add);

            // Seed a selection, then replace with mixed ASCII + 2B + 3B + 4B emoji and mid-surrogate cursor.
            box.setValue("old text");
            box.setCursorPosition(0);
            box.setHighlightPos(3);
            edits.clear();

            String mixed = "a\u00E9\u4E2D\uD83D\uDE00z";
            check(Mc264ScreenText.applyChatInput(box, null, mixed, 4), "applyChatInput mixed ok");
            check(mixed.equals(box.getValue()), "EditBox value updated");
            checkEq(3, box.getCursorPosition(), "mid-surrogate cursor stepped back to 3");
            check("".equals(box.getHighlighted()), "selection cleared");
            checkEq(1, edits.size(), "responder invoked once");
            check(mixed.equals(edits.get(0)), "responder received new text");

            byte[] out = new byte[com.marrow.hostcore.HudBridgeCodec.CHAT_INPUT_MAX_WIRE_BYTES];
            int n = Mc264ScreenText.readChatInput(box, out, out.length);
            checkEq(23, n, "readChatInput len");
            checkEq(1, out[0], "readChatInput present=1");
            checkEq(6, HostCallCodec.getLe32(out, 4), "readChatInput utf8 cursor=6");
            checkEq(11, HostCallCodec.getLe32(out, 8), "readChatInput utf8 len=11");
            check(mixed.equals(new String(out, 12, 11, StandardCharsets.UTF_8)), "readChatInput text");

            // Disallowed input is rejected without modifying EditBox or firing responder.
            edits.clear();
            check(!Mc264ScreenText.applyChatInput(box, null, "bad\nline", 0), "newline rejected");
            check(!Mc264ScreenText.applyChatInput(box, null, "bad\u00A7c", 0), "section sign rejected");
            check(!Mc264ScreenText.applyChatInput(box, null, "x".repeat(257), 0), "257 chars rejected");
            check(mixed.equals(box.getValue()), "rejected edit leaves value intact");
            checkEq(3, box.getCursorPosition(), "rejected edit leaves cursor intact");
            checkEq(0, edits.size(), "rejected edit does not fire responder");

            // 256-char BMP draft (768 UTF-8 bytes) and cursor at end.
            String bmp256 = "\u4E2D".repeat(256);
            check(Mc264ScreenText.applyChatInput(box, null, bmp256, 999), "applyChatInput 256 bmp ok");
            checkEq(256, box.getCursorPosition(), "cursor clamped to 256");
            checkEq(780, Mc264ScreenText.readChatInput(box, out, out.length), "readChatInput 780 B");
            checkEq(768, HostCallCodec.getLe32(out, 4), "readChatInput utf8 cursor=768");
        }
    }

    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264BuilderOpsTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static byte[] encodeMiningReq(int kind, int flags, int tier, int perm, float value, long blockHash) {
        byte[] req = new byte[32];
        req[0] = (byte) kind;
        req[1] = (byte) flags;
        req[2] = (byte) tier;
        req[3] = (byte) perm;
        HostCallCodec.putLe32(req, 4, Float.floatToRawIntBits(value));
        HostCallCodec.putLe64(req, 8, blockHash);
        return req;
    }

    private static void testToolTierParityAndValidation() throws IOException {
        checkEq(0, McntDefs.TOOL_TIER_HAND, "McntDefs.TOOL_TIER_HAND");
        checkEq(1, McntDefs.TOOL_TIER_WOOD, "McntDefs.TOOL_TIER_WOOD");
        checkEq(2, McntDefs.TOOL_TIER_STONE, "McntDefs.TOOL_TIER_STONE");
        checkEq(3, McntDefs.TOOL_TIER_IRON, "McntDefs.TOOL_TIER_IRON");
        checkEq(4, McntDefs.TOOL_TIER_DIAMOND, "McntDefs.TOOL_TIER_DIAMOND");
        checkEq(5, McntDefs.TOOL_TIER_NETHERITE, "McntDefs.TOOL_TIER_NETHERITE");
        checkEq(5, McntDefs.TOOL_TIER_MAX, "McntDefs.TOOL_TIER_MAX");

        checkEq(McntDefs.TOOL_TIER_HAND, HostCallCodec.TOOL_TIER_HAND, "HostCallCodec.TOOL_TIER_HAND");
        checkEq(McntDefs.TOOL_TIER_WOOD, HostCallCodec.TOOL_TIER_WOOD, "HostCallCodec.TOOL_TIER_WOOD");
        checkEq(McntDefs.TOOL_TIER_STONE, HostCallCodec.TOOL_TIER_STONE, "HostCallCodec.TOOL_TIER_STONE");
        checkEq(McntDefs.TOOL_TIER_IRON, HostCallCodec.TOOL_TIER_IRON, "HostCallCodec.TOOL_TIER_IRON");
        checkEq(McntDefs.TOOL_TIER_DIAMOND, HostCallCodec.TOOL_TIER_DIAMOND, "HostCallCodec.TOOL_TIER_DIAMOND");
        checkEq(McntDefs.TOOL_TIER_NETHERITE, HostCallCodec.TOOL_TIER_NETHERITE, "HostCallCodec.TOOL_TIER_NETHERITE");
        checkEq(McntDefs.TOOL_TIER_MAX, HostCallCodec.TOOL_TIER_MAX, "HostCallCodec.TOOL_TIER_MAX");

        for (int t = McntDefs.TOOL_TIER_HAND; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
            check(Mc264CraftBlockOps.isValidToolTier(t), "isValidToolTier(" + t + ")");
        }
        for (int bad : new int[] { Integer.MIN_VALUE, -1, 6, 7, 255, Integer.MAX_VALUE }) {
            check(!Mc264CraftBlockOps.isValidToolTier(bad), "!isValidToolTier(" + bad + ")");
            check(!Mc264CraftBlockOps.meetsToolTier(null, null, bad), "meetsToolTier rejects " + bad);
        }
        check(Mc264CraftBlockOps.meetsToolTier(null, null, McntDefs.TOOL_TIER_HAND), "hand tier allows null player");
        for (int t = McntDefs.TOOL_TIER_WOOD; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
            check(!Mc264CraftBlockOps.meetsToolTier(null, null, t), "tier " + t + " rejects null player");
        }

        Path tmp = Files.createTempDirectory("marrow-bops-939-");
        HostCoreRuntime rt = new HostCoreRuntime(NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false);
        try {
            byte[] out = new byte[1];
            long hash = 0x9390_BEEFL;
            for (int t = McntDefs.TOOL_TIER_HAND; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
                byte[] req = encodeMiningReq(
                    HostCallCodec.MINING_KIND_BLOCK, HostCallCodec.MINING_FLAG_SET_TIER, t, 0, 4.0f, hash);
                checkEq(1, Mc264CraftBlockOps.applySetBlockMining(rt, req, 32, out, 1), "apply tier " + t + " rc");
                checkEq(1, out[0], "apply tier " + t + " ok");
                HostCoreRuntime.BlockMiningOverride got = rt.getBlockMiningOverride(hash);
                check(got != null && got.hasTier() && got.minToolTier() == t && got.hardness() == 4.0f,
                    "stored tier " + t);
            }

            // Out-of-range tiers (6..=255) fail closed without overwriting the stored netherite override.
            for (int bad : new int[] { 6, 7, 255 }) {
                byte[] req = encodeMiningReq(
                    HostCallCodec.MINING_KIND_BLOCK, HostCallCodec.MINING_FLAG_SET_TIER, bad, 0, 1.0f, hash);
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264CraftBlockOps.applySetBlockMining(rt, req, 32, out, 1), "reject block tier " + bad);
                checkEq(0, out[0], "reject block tier " + bad + " out=0");

                byte[] posReq = encodeMiningReq(HostCallCodec.MINING_KIND_POS, 0, bad, 0, 1.0f, 0L);
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264CraftBlockOps.applySetBlockMining(rt, posReq, 32, out, 1), "reject pos tier " + bad);
            }
            // Permission level remains bounded to 0..=4.
            byte[] badPerm = encodeMiningReq(
                HostCallCodec.MINING_KIND_BLOCK,
                HostCallCodec.MINING_FLAG_SET_TIER | HostCallCodec.MINING_FLAG_SET_PERM,
                McntDefs.TOOL_TIER_NETHERITE, 5, 1.0f, hash);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CraftBlockOps.applySetBlockMining(rt, badPerm, 32, out, 1), "reject perm 5");

            HostCoreRuntime.BlockMiningOverride kept = rt.getBlockMiningOverride(hash);
            check(kept != null && kept.minToolTier() == McntDefs.TOOL_TIER_NETHERITE && kept.hardness() == 4.0f,
                "rejected calls keep prior netherite override");

            byte[] clr = encodeMiningReq(
                HostCallCodec.MINING_KIND_BLOCK, HostCallCodec.MINING_FLAG_CLEAR, 0, 0, 0.0f, hash);
            checkEq(1, Mc264CraftBlockOps.applySetBlockMining(rt, clr, 32, out, 1), "clear rc");
            checkEq(1, out[0], "clear ok");
            check(rt.getBlockMiningOverride(hash) == null, "cleared override");
        } finally {
            rt.shutdown();
            try (Stream<Path> walk = Files.walk(tmp)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    /**
     * Verifies {@link Mc264CraftBlockOps#toolTierExemplar} switch targets directly from bytecode
     * so the canonical {@code 1..=5} mapping is enforced even on the 18-JAR compile-only
     * {@code MARROW_MC264_CP} without initializing {@code Blocks}.
     */
    private static void testToolTierExemplarBytecodeContract() throws IOException {
        byte[] bytes;
        try (InputStream in = Mc264BuilderOpsTest.class.getClassLoader()
            .getResourceAsStream("com/marrow/mc264/Mc264CraftBlockOps.class")) {
            check(in != null, "Mc264CraftBlockOps.class present");
            bytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        MethodModel target = null;
        for (MethodModel mm : cm.methods()) {
            if ("toolTierExemplar".equals(mm.methodName().stringValue())) {
                target = mm;
                break;
            }
        }
        check(target != null && target.code().isPresent(), "toolTierExemplar has code");
        List<CodeElement> elems = target.code().get().elementList();
        List<SwitchCase> cases = null;
        Label defaultLabel = null;
        Map<Label, Integer> labelIdx = new HashMap<>();
        for (int i = 0; i < elems.size(); i++) {
            CodeElement ce = elems.get(i);
            if (ce instanceof LabelTarget lt) {
                labelIdx.put(lt.label(), Integer.valueOf(i));
            } else if (ce instanceof TableSwitchInstruction ts) {
                cases = ts.cases();
                defaultLabel = ts.defaultTarget();
            } else if (ce instanceof LookupSwitchInstruction ls) {
                cases = ls.cases();
                defaultLabel = ls.defaultTarget();
            }
        }
        check(cases != null && defaultLabel != null, "toolTierExemplar uses switch");
        Map<Integer, String> mapped = new HashMap<>();
        for (SwitchCase sc : cases) {
            Integer idx = labelIdx.get(sc.target());
            check(idx != null, "switch case label resolved for " + sc.caseValue());
            mapped.put(Integer.valueOf(sc.caseValue()), firstBlocksFieldOrNull(elems, idx.intValue()));
        }
        checkEq(5, mapped.size(), "toolTierExemplar has 5 tier cases");
        check("STONE".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_WOOD))),
            "tier 1 (wood/gold) -> Blocks.STONE, got " + mapped.get(Integer.valueOf(1)));
        check("IRON_ORE".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_STONE))),
            "tier 2 (stone/copper) -> Blocks.IRON_ORE, got " + mapped.get(Integer.valueOf(2)));
        check("DIAMOND_ORE".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_IRON))),
            "tier 3 (iron) -> Blocks.DIAMOND_ORE, got " + mapped.get(Integer.valueOf(3)));
        check("OBSIDIAN".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_DIAMOND))),
            "tier 4 (diamond) -> Blocks.OBSIDIAN, got " + mapped.get(Integer.valueOf(4)));
        check("ANCIENT_DEBRIS".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_NETHERITE))),
            "tier 5 (netherite) -> Blocks.ANCIENT_DEBRIS, got " + mapped.get(Integer.valueOf(5)));
        Integer defIdx = labelIdx.get(defaultLabel);
        check(defIdx != null && "NULL".equals(firstBlocksFieldOrNull(elems, defIdx.intValue())),
            "default tier -> null");
    }

    private static String firstBlocksFieldOrNull(List<CodeElement> elems, int start) {
        for (int i = start; i < elems.size(); i++) {
            CodeElement ce = elems.get(i);
            if (ce instanceof FieldInstruction fi
                && fi.opcode() == Opcode.GETSTATIC
                && "net/minecraft/world/level/block/Blocks".equals(fi.owner().asInternalName())) {
                return fi.name().stringValue();
            }
            if (ce instanceof ConstantInstruction ci && ci.opcode() == Opcode.ACONST_NULL) {
                return "NULL";
            }
        }
        return "UNKNOWN";
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never loads {@code Bootstrap} or {@code Blocks}. */
    private static final class ToolTierBootstrapChecks {
        private ToolTierBootstrapChecks() {}

        static void run() {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();

            var blockReg = net.minecraft.core.registries.BuiltInRegistries.BLOCK;
            var stone = net.minecraft.world.level.block.Blocks.STONE;
            var ironOre = net.minecraft.world.level.block.Blocks.IRON_ORE;
            var diamondOre = net.minecraft.world.level.block.Blocks.DIAMOND_ORE;
            var obsidian = net.minecraft.world.level.block.Blocks.OBSIDIAN;
            var debris = net.minecraft.world.level.block.Blocks.ANCIENT_DEBRIS;

            check(Mc264CraftBlockOps.toolTierExemplar(-1) == null, "exemplar(-1) null");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_HAND) == null, "exemplar(0) null");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_WOOD) == stone, "exemplar(1) STONE");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_STONE) == ironOre, "exemplar(2) IRON_ORE");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_IRON) == diamondOre, "exemplar(3) DIAMOND_ORE");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_DIAMOND) == obsidian, "exemplar(4) OBSIDIAN");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_NETHERITE) == debris, "exemplar(5) ANCIENT_DEBRIS");
            check(Mc264CraftBlockOps.toolTierExemplar(6) == null, "exemplar(6) null");

            for (int t = McntDefs.TOOL_TIER_WOOD; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
                var ex = Mc264CraftBlockOps.toolTierExemplar(t);
                check(ex != null && ex.defaultBlockState().requiresCorrectToolForDrops(),
                    "exemplar(" + t + ") requiresCorrectToolForDrops");
            }

            // Bind vanilla-equivalent pickaxe & incorrect_for_* tags for the 5 exemplar blocks.
            var hStone = blockReg.wrapAsHolder(stone);
            var hIron = blockReg.wrapAsHolder(ironOre);
            var hDiamond = blockReg.wrapAsHolder(diamondOre);
            var hObsidian = blockReg.wrapAsHolder(obsidian);
            var hDebris = blockReg.wrapAsHolder(debris);
            Map<net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block>,
                List<net.minecraft.core.Holder<net.minecraft.world.level.block.Block>>> tags = new HashMap<>();
            tags.put(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE,
                List.of(hStone, hIron, hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_WOODEN_TOOL,
                List.of(hIron, hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_GOLD_TOOL,
                List.of(hIron, hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_STONE_TOOL,
                List.of(hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_COPPER_TOOL,
                List.of(hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_IRON_TOOL,
                List.of(hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_DIAMOND_TOOL, List.of());
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_NETHERITE_TOOL, List.of());
            blockReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                net.minecraft.core.registries.Registries.BLOCK, tags)).apply();

            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var reloadableLookup = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (var pending : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadableLookup)) {
                pending.apply();
            }

            // Modded netherite-tier pickaxe (non-netherite_ item ID, INCORRECT_FOR_NETHERITE_TOOL deny rule).
            var moddedNetherite = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
            moddedNetherite.set(
                net.minecraft.core.component.DataComponents.TOOL,
                new net.minecraft.world.item.component.Tool(
                    List.of(
                        net.minecraft.world.item.component.Tool.Rule.deniesDrops(
                            reloadableLookup.getOrThrow(net.minecraft.tags.BlockTags.INCORRECT_FOR_NETHERITE_TOOL)),
                        net.minecraft.world.item.component.Tool.Rule.minesAndDrops(
                            reloadableLookup.getOrThrow(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE), 12.0f)
                    ),
                    1.0f, 1, true
                )
            );
            // Netherite pickaxe whose TOOL component is downgraded to diamond tier.
            var downgradedNetherite = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_PICKAXE);
            downgradedNetherite.set(
                net.minecraft.core.component.DataComponents.TOOL,
                new net.minecraft.world.item.component.Tool(
                    List.of(
                        net.minecraft.world.item.component.Tool.Rule.deniesDrops(
                            reloadableLookup.getOrThrow(net.minecraft.tags.BlockTags.INCORRECT_FOR_DIAMOND_TOOL)),
                        net.minecraft.world.item.component.Tool.Rule.minesAndDrops(
                            reloadableLookup.getOrThrow(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE), 8.0f)
                    ),
                    1.0f, 1, true
                )
            );

            checkStackMaxTier("empty/hand", net.minecraft.world.item.ItemStack.EMPTY, McntDefs.TOOL_TIER_HAND);
            checkStackMaxTier("wooden_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WOODEN_PICKAXE), McntDefs.TOOL_TIER_WOOD);
            checkStackMaxTier("golden_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GOLDEN_PICKAXE), McntDefs.TOOL_TIER_WOOD);
            checkStackMaxTier("stone_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE_PICKAXE), McntDefs.TOOL_TIER_STONE);
            checkStackMaxTier("copper_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COPPER_PICKAXE), McntDefs.TOOL_TIER_STONE);
            checkStackMaxTier("iron_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_PICKAXE), McntDefs.TOOL_TIER_IRON);
            checkStackMaxTier("diamond_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_PICKAXE), McntDefs.TOOL_TIER_DIAMOND);
            checkStackMaxTier("netherite_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_PICKAXE), McntDefs.TOOL_TIER_NETHERITE);
            checkStackMaxTier("modded_netherite_tool", moddedNetherite, McntDefs.TOOL_TIER_NETHERITE);
            checkStackMaxTier("downgraded_netherite_pickaxe", downgradedNetherite, McntDefs.TOOL_TIER_DIAMOND);
            checkStackMaxTier("netherite_ingot", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_INGOT), McntDefs.TOOL_TIER_HAND);
            checkStackMaxTier("netherite_sword", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_SWORD), McntDefs.TOOL_TIER_HAND);
            checkStackMaxTier("netherite_shovel", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_SHOVEL), McntDefs.TOOL_TIER_HAND);

            check(!Mc264CraftBlockOps.isNetheriteTool(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_INGOT)),
                "netherite_ingot is not a netherite tool");
            check(!Mc264CraftBlockOps.isNetheriteTool(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_PICKAXE)),
                "diamond_pickaxe is not a netherite tool");
            check(!Mc264CraftBlockOps.isNetheriteTool(downgradedNetherite),
                "downgraded netherite_pickaxe is not a netherite tool");
            check(Mc264CraftBlockOps.isNetheriteTool(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_PICKAXE)),
                "netherite_pickaxe is a netherite tool");
            check(Mc264CraftBlockOps.isNetheriteTool(moddedNetherite),
                "modded harvest_tier=4 tool is a netherite tool");
        }

        private static void checkStackMaxTier(String label, net.minecraft.world.item.ItemStack stack, int maxTier) {
            for (int t = McntDefs.TOOL_TIER_HAND; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
                boolean want = t <= maxTier;
                boolean got = Mc264CraftBlockOps.stackMeetsToolTier(stack, t);
                check(got == want, label + " tier=" + t + " expected=" + want + " actual=" + got);
            }
            for (int bad : new int[] { -1, 6, 255 }) {
                check(!Mc264CraftBlockOps.stackMeetsToolTier(stack, bad), label + " rejects tier=" + bad);
            }
        }
    }

    /**
     * Issue #1246 compile-only-safe contract tests for {@link Mc264EnchantRules}:
     * wire validation, per-slot ownership, item/tag namespace isolation, unsigned pair symmetry,
     * 4096 caps, coalesced and chunked {@code MBS1} S2C sync, atomic fail-closed decoding,
     * server/remote table separation, and dedicated-server / zero-reflection bytecode hygiene.
     */
    private static void testEnchantAllowRulesContract() throws IOException {
        Mc264BlockEntityNbt.reset();
        try {
            // 1. Bytecode hygiene: zero net/minecraft/client/ and zero java/lang/reflect/.
            try (InputStream is = Mc264EnchantRules.class.getResourceAsStream("Mc264EnchantRules.class")) {
                check(is != null, "i1246: Mc264EnchantRules.class readable");
                ClassModel cm = ClassFile.of().parse(is.readAllBytes());
                for (var entry : cm.constantPool()) {
                    if (entry instanceof java.lang.classfile.constantpool.Utf8Entry u) {
                        String s = u.stringValue();
                        check(!s.contains("net/minecraft/client/"), "i1246: no client ref in Mc264EnchantRules: " + s);
                        check(!s.contains("java/lang/reflect/"), "i1246: no reflection in Mc264EnchantRules: " + s);
                    }
                }
            }

            // 2. Host-call wire validation (routed through Mc264BlockEntityNbt.handleHostCall).
            byte[] out = new byte[4];
            byte[] req = new byte[24];
            HostCallCodec.putLe32(req, 0, 1);
            HostCallCodec.putLe64(req, 4, 0x100L);
            HostCallCodec.putLe64(req, 12, 0x200L);
            HostCallCodec.putLe32(req, 20, HostCallCodec.ENCHANT_ALLOW_SUPPORTED);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, null, 24, out, 1),
                "i1246: items null in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, req, 23, out, 1),
                "i1246: items short in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, new byte[25], 25, out, 1),
                "i1246: items long in");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, req, 24, out, 0),
                "i1246: items short out");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, req, 24, null, 1),
                "i1246: items null out");
            out[0] = 9;
            checkEq(1,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, req, 24, out, 1),
                "i1246: items null adapter returns 1 B");
            checkEq(0, out[0], "i1246: items null adapter returns false");

            byte[] bad = req.clone();
            HostCallCodec.putLe32(bad, 0, -1);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, bad, 24, out, 1),
                "i1246: items neg slot");
            HostCallCodec.putLe32(bad, 0, 1024);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, bad, 24, out, 1),
                "i1246: items slot 1024");
            bad = req.clone();
            HostCallCodec.putLe32(bad, 20, 8);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, bad, 24, out, 1),
                "i1246: items unknown flag");
            bad = req.clone();
            HostCallCodec.putLe64(bad, 4, 0L);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, bad, 24, out, 1),
                "i1246: items zero ench");
            bad = req.clone();
            HostCallCodec.putLe64(bad, 12, 0L);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS, bad, 24, out, 1),
                "i1246: items zero target");

            byte[] preq = new byte[24];
            HostCallCodec.putLe32(preq, 0, 2);
            HostCallCodec.putLe64(preq, 4, 0x10L);
            HostCallCodec.putLe64(preq, 12, 0x20L);
            preq[20] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY_PAIR, preq, 23, out, 1),
                "i1778: deny pair short req");
            // #1783: enchantment_deny wire validation, OR semantics, slot clear, and reset.
            byte[] dreq = new byte[20];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY, dreq, 19, out, 1),
                "i1783: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY, dreq, 20, out, 0),
                "i1783: small out");
            HostCallCodec.putLe32(dreq, 0, 1);
            HostCallCodec.putLe64(dreq, 4, 0xABCDL);
            HostCallCodec.putLe32(dreq, 12, 0);
            dreq[16] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY, dreq, 20, out, 1),
                "i1783: sources=0 rejected");
            HostCallCodec.putLe32(dreq, 12, 2);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY, dreq, 20, out, 1),
                "i1783: unknown source bit rejected");
            HostCallCodec.putLe32(dreq, 12, com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE);
            dreq[17] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY, dreq, 20, out, 1),
                "i1783: nonzero pad rejected");
            dreq[17] = 0;
            out[0] = 9;
            checkEq(1,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY, dreq, 20, out, 1),
                "i1783: null adapter ok=0");
            checkEq(0, out[0], "i1783: null adapter out=0");
            check(!Mc264EnchantRules.hasAnyTableDenyRules(), "i1783: idle false");
            check(Mc264EnchantRules.setSourceDenyServer(1, 0xABCDL, com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE, true), "i1783: slot1 deny");
            check(Mc264EnchantRules.setSourceDenyServer(2, 0xABCDL, com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE, true), "i1783: slot2 deny");
            check(Mc264EnchantRules.hasAnyTableDenyRules(), "i1783: active true");
            check(Mc264EnchantRules.isEnchantmentDenied(0xABCDL, com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE), "i1783: denied");
            check(Mc264EnchantRules.setSourceDenyServer(1, 0xABCDL, com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE, false), "i1783: slot1 clear");
            check(Mc264EnchantRules.isEnchantmentDenied(0xABCDL, com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE), "i1783: slot2 keeps deny");
            check(Mc264EnchantRules.clearSlot(2), "i1783: clearSlot 2");
            check(!Mc264EnchantRules.hasAnyTableDenyRules(), "i1783: idle after clearSlot");
            check(!Mc264EnchantRules.isEnchantmentDenied(0xABCDL, com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE), "i1783: cleared");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_PAIR, preq, 23, out, 1),
                "i1246: pair short in");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_PAIR, preq, 24, out, 0),
                "i1246: pair short out");
            out[0] = 9;
            checkEq(1,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_PAIR, preq, 24, out, 1),
                "i1246: pair null adapter returns 1 B");
            checkEq(0, out[0], "i1246: pair null adapter returns false");
            bad = preq.clone();
            bad[20] = 2;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_PAIR, bad, 24, out, 1),
                "i1246: pair allow=2");
            bad = preq.clone();
            bad[22] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_PAIR, bad, 24, out, 1),
                "i1246: pair nonzero pad");
            bad = preq.clone();
            HostCallCodec.putLe64(bad, 12, 0x10L);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_ALLOW_PAIR, bad, 24, out, 1),
                "i1246: pair self");

            // 3. Per-slot ownership, OR-merging, item vs tag isolation, and coalesced sync.
            check(!Mc264EnchantRules.hasAnyItemRules() && !Mc264EnchantRules.hasAnyPairRules(), "i1246: initially empty");
            long looting = 0xAA01L;
            long axe = 0xBB01L;
            long shared = 0xCC01L;
            check(Mc264EnchantRules.setItemRuleServer(1, looting, axe, HostCallCodec.ENCHANT_ALLOW_SUPPORTED), "i1246: s1 sup");
            check(Mc264EnchantRules.setItemRuleServer(2, looting, axe, HostCallCodec.ENCHANT_ALLOW_PRIMARY), "i1246: s2 pri");
            checkEq(HostCallCodec.ENCHANT_ALLOW_MODE_MASK,
                Mc264EnchantRules.mergedItemModeForTest(looting, axe, false, false), "i1246: merged sup|pri");
            checkEq(2, Mc264EnchantRules.serverItemRuleCount(), "i1246: 2 slot entries");
            checkEq(1, Mc264EnchantRules.serverMergedItemRuleCount(), "i1246: 1 merged entry");

            // Coalesced into a single 1-record frame (12 + 20 = 32 B).
            List<byte[]> delta1 = Mc264EnchantRules.drainPendingSyncFrames();
            checkEq(1, delta1.size(), "i1246: coalesced 1 frame");
            checkEq(32, delta1.get(0).length, "i1246: coalesced 1 record");
            check(!Mc264EnchantRules.isSyncDirtyForTest(), "i1246: clean after drain");

            // Duplicate rule from slot 3 does not change merged mode -> no sync dirty!
            check(Mc264EnchantRules.setItemRuleServer(3, looting, axe, HostCallCodec.ENCHANT_ALLOW_SUPPORTED), "i1246: s3 dup sup");
            check(!Mc264EnchantRules.isSyncDirtyForTest(), "i1246: redundant slot rule not dirty");
            // Removing slot 1 keeps SUPPORTED (from slot 3) and PRIMARY (from slot 2) -> still not dirty!
            check(Mc264EnchantRules.setItemRuleServer(1, looting, axe, HostCallCodec.ENCHANT_ALLOW_NONE), "i1246: s1 clear");
            check(!Mc264EnchantRules.isSyncDirtyForTest(), "i1246: still merged sup|pri");
            // Removing slot 3 drops SUPPORTED, leaving PRIMARY -> dirty!
            check(Mc264EnchantRules.setItemRuleServer(3, looting, axe, HostCallCodec.ENCHANT_ALLOW_NONE), "i1246: s3 clear");
            checkEq(HostCallCodec.ENCHANT_ALLOW_PRIMARY,
                Mc264EnchantRules.mergedItemModeForTest(looting, axe, false, false), "i1246: only pri remains");
            check(Mc264EnchantRules.isSyncDirtyForTest(), "i1246: merged drop marks dirty");

            // Item vs tag same-hash namespace isolation.
            check(Mc264EnchantRules.setItemRuleServer(2, looting, shared, HostCallCodec.ENCHANT_ALLOW_SUPPORTED), "i1246: shared item");
            check(Mc264EnchantRules.setItemRuleServer(2, looting, shared,
                HostCallCodec.ENCHANT_ALLOW_PRIMARY | HostCallCodec.ENCHANT_ALLOW_TARGET_TAG), "i1246: shared tag");
            check(Mc264EnchantRules.setItemRuleServer(2, looting, shared, HostCallCodec.ENCHANT_ALLOW_NONE), "i1246: clear shared item");
            checkEq(0, Mc264EnchantRules.mergedItemModeForTest(looting, shared, false, false), "i1246: item cleared");
            checkEq(HostCallCodec.ENCHANT_ALLOW_PRIMARY,
                Mc264EnchantRules.mergedItemModeForTest(looting, shared, true, false), "i1246: tag preserved");
            check(Mc264EnchantRules.setItemRuleServer(2, looting, shared, HostCallCodec.ENCHANT_ALLOW_TARGET_TAG), "i1246: clear shared tag");
            checkEq(0, Mc264EnchantRules.mergedItemModeForTest(looting, shared, true, false), "i1246: tag cleared");

            // 4. Symmetric unsigned pair canonicalization and refcounting.
            long hi = 0xFFFF_FFFF_FFFF_0001L;
            long lo = 0x0000_0000_0000_0002L;
            Mc264EnchantRules.PairKey pk = Mc264EnchantRules.PairKey.of(hi, lo);
            check(pk.lo() == lo && pk.hi() == hi, "i1246: unsigned canonical (lo, hi)");
            check(!Mc264EnchantRules.setPairRuleServer(1, hi, hi, true), "i1246: reject self pair");
            check(!Mc264EnchantRules.setPairRuleServer(1, 0L, lo, true), "i1246: reject zero pair");
            check(Mc264EnchantRules.setPairRuleServer(1, hi, lo, true), "i1246: s1 pair");
            check(Mc264EnchantRules.setPairRuleServer(2, lo, hi, true), "i1246: s2 pair rev");
            check(Mc264EnchantRules.isPairAllowedForTest(hi, lo, false), "i1246: pair (hi, lo)");
            check(Mc264EnchantRules.isPairAllowedForTest(lo, hi, false), "i1246: pair (lo, hi)");
            check(!Mc264EnchantRules.isPairAllowedForTest(hi, hi, false), "i1246: self never allowed");
            checkEq(2, Mc264EnchantRules.serverPairRuleCount(), "i1246: 2 slot pairs");
            checkEq(1, Mc264EnchantRules.serverMergedPairRuleCount(), "i1246: 1 merged pair");

            // 5. S2C round-trip into REMOTE without touching SERVER + clearSlot isolation.
            for (byte[] f : Mc264EnchantRules.encodeFullSnapshotFrames()) {
                check(Mc264CollisionPolicy.onClientPayload(null, f), "i1246: apply snapshot frame");
            }
            checkEq(HostCallCodec.ENCHANT_ALLOW_PRIMARY,
                Mc264EnchantRules.mergedItemModeForTest(looting, axe, false, true), "i1246: remote item synced");
            check(Mc264EnchantRules.isPairAllowedForTest(hi, lo, true), "i1246: remote pair synced");

            Mc264EnchantRules.drainPendingSyncFrames();
            Mc264CollisionPolicy.clearSlot(null, 2);
            checkEq(0, Mc264EnchantRules.mergedItemModeForTest(looting, axe, false, false), "i1246: s2 item cleared");
            check(Mc264EnchantRules.isPairAllowedForTest(hi, lo, false), "i1246: s1 pair survives s2 clear");
            for (byte[] f : Mc264EnchantRules.drainPendingSyncFrames()) {
                check(Mc264CollisionPolicy.onClientPayload(null, f), "i1246: apply clearSlot delta");
            }
            checkEq(0, Mc264EnchantRules.mergedItemModeForTest(looting, axe, false, true), "i1246: remote item cleared by delta");
            check(Mc264EnchantRules.isPairAllowedForTest(hi, lo, true), "i1246: remote pair survives s2 clear");

            // 6. Malformed MBS1 frames rejected atomically (no partial mutation).
            byte[] twoRec = Mc264EnchantRules.encodeItemsFrame(
                new Mc264EnchantRules.ItemRuleKey[] {
                    new Mc264EnchantRules.ItemRuleKey(0x501L, 0x601L, false),
                    new Mc264EnchantRules.ItemRuleKey(0x502L, 0x602L, false),
                },
                new int[] { HostCallCodec.ENCHANT_ALLOW_SUPPORTED, 0x10 }, // 2nd record invalid flag
                0, 2, false);
            check(!Mc264CollisionPolicy.onClientPayload(null, twoRec), "i1246: reject bad 2nd item rec");
            checkEq(0, Mc264EnchantRules.remoteItemRuleCount(), "i1246: atomic reject left remote items empty");

            byte[] emptyNoReset = Mc264EnchantRules.encodeItemsFrame(
                new Mc264EnchantRules.ItemRuleKey[0], new int[0], 0, 0, false);
            check(!Mc264CollisionPolicy.onClientPayload(null, emptyNoReset), "i1246: reject empty without RESET_FIRST");
            byte[] badFrameFlag = Mc264EnchantRules.encodeItemsFrame(
                new Mc264EnchantRules.ItemRuleKey[0], new int[0], 0, 0, true);
            HostCallCodec.putLe16(badFrameFlag, 10, 2);
            check(!Mc264CollisionPolicy.onClientPayload(null, badFrameFlag), "i1246: reject bad frameFlags");

            byte[] badPair = Mc264EnchantRules.encodePairsFrame(
                new Mc264EnchantRules.PairKey[] {
                    new Mc264EnchantRules.PairKey(0x701L, 0x702L),
                    new Mc264EnchantRules.PairKey(0x703L, 0x703L),
                },
                new boolean[] { true, true }, 0, 2, false);
            check(!Mc264CollisionPolicy.onClientPayload(null, badPair), "i1246: reject self pair frame");
            checkEq(1, Mc264EnchantRules.remotePairRuleCount(), "i1246: atomic reject preserved remote pairs");
            byte[] badPairPad = Mc264EnchantRules.encodePairsFrame(
                new Mc264EnchantRules.PairKey[] { new Mc264EnchantRules.PairKey(0x701L, 0x702L) },
                new boolean[] { true }, 0, 1, false);
            badPairPad[12 + 17] = 1;
            check(!Mc264CollisionPolicy.onClientPayload(null, badPairPad), "i1246: reject pair nonzero pad");
            badPairPad[12 + 17] = 0;
            badPairPad[12 + 16] = 2;
            check(!Mc264CollisionPolicy.onClientPayload(null, badPairPad), "i1246: reject pair allow=2");

            // MBS1_RESET_ALL and resetRemoteClient clear REMOTE only, never SERVER.
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeResetAll()), "i1246: MBS1_RESET_ALL");
            checkEq(0, Mc264EnchantRules.remotePairRuleCount(), "i1246: remote cleared on RESET_ALL");
            check(Mc264EnchantRules.isPairAllowedForTest(hi, lo, false), "i1246: server untouched by RESET_ALL");

            // 7. 4096 caps, chunking (4 x 1024), remote cap, and dirty-overflow RESET_FIRST resync.
            Mc264EnchantRules.reset();
            for (int i = 1; i <= HostCallCodec.ENCHANT_ALLOW_MAX_ITEM_RULES; i++) {
                check(Mc264EnchantRules.setItemRuleServer(0, 1L, i, HostCallCodec.ENCHANT_ALLOW_SUPPORTED),
                    "i1246: fill item " + i);
                check(Mc264EnchantRules.setPairRuleServer(0, 1L, i + 1L, true),
                    "i1246: fill pair " + i);
            }
            check(!Mc264EnchantRules.setItemRuleServer(0, 1L, 99_999L, HostCallCodec.ENCHANT_ALLOW_SUPPORTED),
                "i1246: item cap 4096");
            check(!Mc264EnchantRules.setPairRuleServer(0, 1L, 99_999L, true),
                "i1246: pair cap 4096");
            // Updating existing key at cap succeeds.
            check(Mc264EnchantRules.setItemRuleServer(0, 1L, 1L, HostCallCodec.ENCHANT_ALLOW_PRIMARY),
                "i1246: update item at cap");

            List<byte[]> snapFrames = Mc264EnchantRules.encodeFullSnapshotFrames();
            checkEq(8, snapFrames.size(), "i1246: 4 item chunks + 4 pair chunks");
            for (byte[] f : snapFrames) {
                check(f.length <= 12 + 1024 * 20 && f.length < MarrowPayload.MAX_PAYLOAD_BYTES,
                    "i1246: frame bounded " + f.length);
                check(Mc264CollisionPolicy.onClientPayload(null, f), "i1246: apply full chunk");
            }
            checkEq(4096, Mc264EnchantRules.remoteItemRuleCount(), "i1246: remote 4096 items");
            checkEq(4096, Mc264EnchantRules.remotePairRuleCount(), "i1246: remote 4096 pairs");

            // Remote 4097th rejected atomically; update/remove at 4096 succeeds.
            byte[] overflowItem = Mc264EnchantRules.encodeItemsFrame(
                new Mc264EnchantRules.ItemRuleKey[] { new Mc264EnchantRules.ItemRuleKey(1L, 88_888L, false) },
                new int[] { HostCallCodec.ENCHANT_ALLOW_SUPPORTED }, 0, 1, false);
            check(!Mc264CollisionPolicy.onClientPayload(null, overflowItem), "i1246: remote item cap 4096");
            checkEq(4096, Mc264EnchantRules.remoteItemRuleCount(), "i1246: remote still 4096");
            byte[] overflowPair = Mc264EnchantRules.encodePairsFrame(
                new Mc264EnchantRules.PairKey[] { new Mc264EnchantRules.PairKey(1L, 88_888L) },
                new boolean[] { true }, 0, 1, false);
            check(!Mc264CollisionPolicy.onClientPayload(null, overflowPair), "i1246: remote pair cap 4096");
            checkEq(4096, Mc264EnchantRules.remotePairRuleCount(), "i1246: remote pairs still 4096");

            // Trigger dirty-queue overflow (>4096 distinct keys in one tick) then clear all -> RESET_FIRST empty frame.
            check(Mc264EnchantRules.setItemRuleServer(0, 1L, 1L, HostCallCodec.ENCHANT_ALLOW_NONE), "i1246: rm 1");
            check(Mc264EnchantRules.setItemRuleServer(0, 1L, 77_777L, HostCallCodec.ENCHANT_ALLOW_SUPPORTED), "i1246: add 77777");
            check(Mc264EnchantRules.setPairRuleServer(0, 1L, 2L, false), "i1246: rm p2");
            check(Mc264EnchantRules.setPairRuleServer(0, 1L, 77_777L, true), "i1246: add p77777");
            Mc264EnchantRules.clearSlot(0);
            List<byte[]> resync = Mc264EnchantRules.drainPendingSyncFrames();
            checkEq(2, resync.size(), "i1246: 2 empty RESET_FIRST frames");
            for (byte[] f : resync) {
                checkEq(12, f.length, "i1246: empty RESET_FIRST is 12 B");
                checkEq(HostCallCodec.MBS1_ENCHANT_FRAME_RESET_FIRST, HostCallCodec.getLe16(f, 10), "i1246: RESET_FIRST set");
                check(Mc264CollisionPolicy.onClientPayload(null, f), "i1246: apply RESET_FIRST empty");
            }
            checkEq(0, Mc264EnchantRules.remoteItemRuleCount(), "i1246: remote items cleared by RESET_FIRST");
            checkEq(0, Mc264EnchantRules.remotePairRuleCount(), "i1246: remote pairs cleared by RESET_FIRST");
            check(!Mc264EnchantRules.hasAnyItemRules() && !Mc264EnchantRules.hasAnyPairRules(), "i1246: fast-path flags false");
        } finally {
            Mc264BlockEntityNbt.reset();
        }
    }

    /**
     * Real bootstrapped Minecraft 26.4.1 checks for {@link Mc264EnchantRules} and
     * {@link Mc264BlockEntityNbt} enchantment hooks (isolated from compile-only CP).
     */
    private static final class EnchantRulesBootstrapChecks {
        private EnchantRulesBootstrapChecks() {}

        static void run() {
            Mc264BlockEntityNbt.reset();
            Mc264CollisionPolicy.onTagsUpdated();
            try {
                var itemReg = net.minecraft.core.registries.BuiltInRegistries.ITEM;
                var swordStack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_SWORD);
                var axeStack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_AXE);
                var dAxeStack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_AXE);
                var bowStack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BOW);
                var emptyStack = net.minecraft.world.item.ItemStack.EMPTY;

                var swordOnly = net.minecraft.core.HolderSet.direct(swordStack.typeHolder());
                var swordAndAxe = net.minecraft.core.HolderSet.direct(swordStack.typeHolder(), axeStack.typeHolder());
                var bowOnly = net.minecraft.core.HolderSet.direct(bowStack.typeHolder());
                var cost = net.minecraft.world.item.enchantment.Enchantment.constantCost(1);

                var enchReg = new net.minecraft.core.MappedRegistry<>(
                    net.minecraft.core.registries.Registries.ENCHANTMENT,
                    com.mojang.serialization.Lifecycle.stable());
                var kLooting = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.ENCHANTMENT,
                    net.minecraft.resources.Identifier.parse("minecraft:looting"));
                var kSharp = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.ENCHANTMENT,
                    net.minecraft.resources.Identifier.parse("minecraft:sharpness"));
                var kMending = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.ENCHANTMENT,
                    net.minecraft.resources.Identifier.parse("minecraft:mending"));
                var kInfinity = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.ENCHANTMENT,
                    net.minecraft.resources.Identifier.parse("minecraft:infinity"));

                // Looting omits primary_items (Optional.empty()), matching vanilla 26.4.1 looting.json.
                var looting = new net.minecraft.world.item.enchantment.Enchantment(
                    net.minecraft.network.chat.Component.literal("Looting"),
                    net.minecraft.world.item.enchantment.Enchantment.definition(
                        swordOnly, 2, 3, cost, cost, 4, net.minecraft.world.entity.EquipmentSlotGroup.MAINHAND),
                    net.minecraft.core.HolderSet.empty(),
                    net.minecraft.core.component.DataComponentMap.EMPTY);
                // Sharpness has supported = sword+axe, primary = sword, matching vanilla sharpness.json.
                var sharpness = new net.minecraft.world.item.enchantment.Enchantment(
                    net.minecraft.network.chat.Component.literal("Sharpness"),
                    net.minecraft.world.item.enchantment.Enchantment.definition(
                        swordAndAxe, swordOnly, 10, 5, cost, cost, 1, net.minecraft.world.entity.EquipmentSlotGroup.MAINHAND),
                    net.minecraft.core.HolderSet.empty(),
                    net.minecraft.core.component.DataComponentMap.EMPTY);
                var mending = new net.minecraft.world.item.enchantment.Enchantment(
                    net.minecraft.network.chat.Component.literal("Mending"),
                    net.minecraft.world.item.enchantment.Enchantment.definition(
                        bowOnly, 2, 1, cost, cost, 4, net.minecraft.world.entity.EquipmentSlotGroup.ANY),
                    net.minecraft.core.HolderSet.empty(),
                    net.minecraft.core.component.DataComponentMap.EMPTY);
                var hLooting = enchReg.register(kLooting, looting, net.minecraft.core.RegistrationInfo.BUILT_IN);
                var hSharp = enchReg.register(kSharp, sharpness, net.minecraft.core.RegistrationInfo.BUILT_IN);
                var hMending = enchReg.register(kMending, mending, net.minecraft.core.RegistrationInfo.BUILT_IN);
                var infinity = new net.minecraft.world.item.enchantment.Enchantment(
                    net.minecraft.network.chat.Component.literal("Infinity"),
                    net.minecraft.world.item.enchantment.Enchantment.definition(
                        bowOnly, 1, 1, cost, cost, 8, net.minecraft.world.entity.EquipmentSlotGroup.MAINHAND),
                    net.minecraft.core.HolderSet.direct(hMending),
                    net.minecraft.core.component.DataComponentMap.EMPTY);
                var hInfinity = enchReg.register(kInfinity, infinity, net.minecraft.core.RegistrationInfo.BUILT_IN);
                enchReg.freeze();
                check(hLooting != null && hSharp != null, "i1246: registered test enchantments");

                long lootingH = com.marrow.hostcore.Xxh64.hash("minecraft:looting");
                long sharpH = com.marrow.hostcore.Xxh64.hash("minecraft:sharpness");
                long mendingH = com.marrow.hostcore.Xxh64.hash("minecraft:mending");
                long infinityH = com.marrow.hostcore.Xxh64.hash("minecraft:infinity");
                long axeH = com.marrow.hostcore.Xxh64.hash("minecraft:iron_axe");
                long tagH = com.marrow.hostcore.Xxh64.hash("example:i1246_axes");

                java.util.IdentityHashMap<net.minecraft.world.item.enchantment.Enchantment, Long> idx =
                    new java.util.IdentityHashMap<>();
                idx.put(looting, Long.valueOf(lootingH));
                idx.put(sharpness, Long.valueOf(sharpH));
                idx.put(mending, Long.valueOf(mendingH));
                idx.put(infinity, Long.valueOf(infinityH));
                Mc264BlockEntityNbt.setEnchantIndexForTest(enchReg, idx);

                // Baseline before any rules.
                check(!Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, axeStack), "i1246: base looting axe sup false");
                check(!Mc264BlockEntityNbt.filterAllowPrimaryEnchant(false, looting, axeStack), "i1246: base looting axe pri false");
                check(!Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hMending), "i1246: base inf+mend false");
                check(!net.minecraft.world.item.enchantment.Enchantment.areCompatible(hInfinity, hMending),
                    "i1246: vanilla inf+mend incompatible");

                // SUPPORTED-only on Looting (empty primaryItems): must NOT leak into isPrimaryItem!
                check(Mc264EnchantRules.setItemRuleServer(0, lootingH, axeH, HostCallCodec.ENCHANT_ALLOW_SUPPORTED),
                    "i1246: allow looting axe SUPPORTED");
                check(Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, axeStack), "i1246: looting axe sup true");
                check(!Mc264BlockEntityNbt.filterAllowPrimaryEnchant(true, looting, axeStack),
                    "i1246: SUPPORTED-only does not leak into isPrimaryItem when primaryItems empty");
                check(Mc264BlockEntityNbt.filterAllowPrimaryEnchant(true, looting, swordStack),
                    "i1246: vanilla-supported sword stays primary");
                check(!Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, emptyStack),
                    "i1246: empty stack never allowed");

                // PRIMARY-only on Looting + Sharpness (independent of SUPPORTED).
                check(Mc264EnchantRules.setItemRuleServer(0, lootingH, axeH, HostCallCodec.ENCHANT_ALLOW_PRIMARY),
                    "i1246: allow looting axe PRIMARY only");
                check(!Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, axeStack),
                    "i1246: PRIMARY-only does not imply SUPPORTED");
                check(Mc264BlockEntityNbt.filterAllowPrimaryEnchant(false, looting, axeStack),
                    "i1246: PRIMARY-only allows isPrimaryItem");
                check(Mc264EnchantRules.setItemRuleServer(0, sharpH, axeH, HostCallCodec.ENCHANT_ALLOW_PRIMARY),
                    "i1246: allow sharpness axe PRIMARY");
                check(Mc264BlockEntityNbt.filterAllowPrimaryEnchant(false, sharpness, axeStack),
                    "i1246: sharpness axe primary true");

                // SUPPORTED | PRIMARY on Looting + Iron Axe.
                check(Mc264EnchantRules.setItemRuleServer(0, lootingH, axeH,
                    HostCallCodec.ENCHANT_ALLOW_SUPPORTED | HostCallCodec.ENCHANT_ALLOW_PRIMARY),
                    "i1246: allow looting axe both");
                check(Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, axeStack), "i1246: both sup");
                check(Mc264BlockEntityNbt.filterAllowPrimaryEnchant(true, looting, axeStack), "i1246: both pri");

                // Tag rule + reload invalidation via onTagsUpdated().
                var axesTag = net.minecraft.tags.TagKey.create(
                    net.minecraft.core.registries.Registries.ITEM,
                    net.minecraft.resources.Identifier.parse("example:i1246_axes"));
                check(Mc264EnchantRules.setItemRuleServer(1, lootingH, tagH,
                    HostCallCodec.ENCHANT_ALLOW_SUPPORTED | HostCallCodec.ENCHANT_ALLOW_TARGET_TAG),
                    "i1246: allow looting tag");
                check(!Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, dAxeStack),
                    "i1246: unbound tag fails closed");
                itemReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                    net.minecraft.core.registries.Registries.ITEM,
                    Map.of(axesTag, List.of(dAxeStack.typeHolder())))).apply();
                Mc264CollisionPolicy.onTagsUpdated();
                check(Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, dAxeStack),
                    "i1246: diamond axe matches bound tag");
                check(!Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, bowStack),
                    "i1246: bow does not match tag");
                itemReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                    net.minecraft.core.registries.Registries.ITEM,
                    Map.of(axesTag, List.of(bowStack.typeHolder())))).apply();
                Mc264CollisionPolicy.onTagsUpdated();
                check(!Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, dAxeStack),
                    "i1246: diamond axe dropped after tag reload");
                check(Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, bowStack),
                    "i1246: bow matches after tag reload");

                // Explicit item_set_enchant_filter deny wins over enchantment_allow_items on MarrowItem.
                long modItemH = com.marrow.hostcore.Xxh64.hash("example:i1246_blade");
                var modKey = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.ITEM,
                    net.minecraft.resources.Identifier.parse("example:i1246_blade"));
                MarrowItem modItem;
                try {
                    java.lang.reflect.Field fr = net.minecraft.core.MappedRegistry.class.getDeclaredField("frozen");
                    fr.setAccessible(true);
                    fr.setBoolean(itemReg, false);
                    java.lang.reflect.Field ih = net.minecraft.core.MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
                    ih.setAccessible(true);
                    ih.set(itemReg, new java.util.IdentityHashMap<>());
                    modItem = new MarrowItem(77, new net.minecraft.world.item.Item.Properties().setId(modKey), null);
                    net.minecraft.core.Registry.register(itemReg, modKey, modItem);
                    ih.set(itemReg, null);
                    fr.setBoolean(itemReg, true);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError("i1246: failed to register test MarrowItem", e);
                }
                var modStack = new net.minecraft.world.item.ItemStack(
                    net.minecraft.core.Holder.direct(modItem, net.minecraft.core.component.DataComponentMap.EMPTY));
                check(Mc264EnchantRules.setItemRuleServer(0, lootingH, modItemH,
                    HostCallCodec.ENCHANT_ALLOW_SUPPORTED | HostCallCodec.ENCHANT_ALLOW_PRIMARY),
                    "i1246: allow looting modItem");
                check(Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, modStack), "i1246: modItem allowed before deny");
                Mc264BlockEntityNbt.setEnchantFilterForTest(modItemH,
                    HostCallCodec.ENCH_DENY_SUPPORTED | HostCallCodec.ENCH_DENY_PRIMARY, new long[] { lootingH });
                check(Mc264BlockEntityNbt.shouldDenySupportedEnchant(looting, modStack), "i1246: deny head veto sup");
                check(Mc264BlockEntityNbt.shouldDenyPrimaryEnchant(looting, modStack), "i1246: deny head veto pri");
                check(!Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, modStack), "i1246: deny beats allow sup");
                check(!Mc264BlockEntityNbt.filterAllowPrimaryEnchant(false, looting, modStack), "i1246: deny beats allow pri");

                // Pair compatibility (Holder.Reference and Holder.Direct, both orders, self rejected).
                check(Mc264EnchantRules.setPairRuleServer(0, infinityH, mendingH, true), "i1246: allow inf+mend");
                check(Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hMending), "i1246: inf+mend true");
                check(Mc264BlockEntityNbt.filterAreCompatible(false, hMending, hInfinity), "i1246: mend+inf true");
                check(!Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hInfinity), "i1246: inf+inf false");
                check(!Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, null), "i1246: null false");
                check(Mc264BlockEntityNbt.filterAreCompatible(false,
                    net.minecraft.core.Holder.direct(infinity), net.minecraft.core.Holder.direct(mending)),
                    "i1246: direct holders resolved via identity index");

                // Server vs remote-client parity after MBS1 sync.
                Mc264EnchantRules.setTestSideOverride(2);
                check(!Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, axeStack),
                    "i1246: remote empty before sync");
                check(!Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hMending),
                    "i1246: remote pair empty before sync");
                for (byte[] f : Mc264EnchantRules.drainPendingSyncFrames()) {
                    check(Mc264CollisionPolicy.onClientPayload(null, f), "i1246: sync to remote");
                }
                check(Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, axeStack),
                    "i1246: remote looting axe sup parity");
                check(Mc264BlockEntityNbt.filterAllowPrimaryEnchant(false, sharpness, axeStack),
                    "i1246: remote sharpness axe pri parity");
                check(Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, bowStack),
                    "i1246: remote tag rule parity");
                check(Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hMending),
                    "i1246: remote inf+mend parity");

                // #1778: enchantment_deny_pair wins over vanilla (orig=true) and allow_pair, symmetric, MBS1-synced, slot-cleared.
                Mc264EnchantRules.setTestSideOverride(1);
                check(!Mc264EnchantRules.hasAnyDenyPairRules(), "i1778: no deny initially");
                check(Mc264EnchantRules.setDenyPairRuleServer(1, mendingH, infinityH, true), "i1778: slot1 deny mend+inf");
                check(Mc264EnchantRules.hasAnyDenyPairRules(), "i1778: hasAnyDenyPairRules true");
                check(!Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hMending), "i1778: deny beats allow");
                check(!Mc264BlockEntityNbt.filterAreCompatible(true, hInfinity, hMending), "i1778: deny beats vanilla");
                check(!Mc264BlockEntityNbt.filterAreCompatible(true, hMending, hInfinity), "i1778: deny symmetric");
                Mc264EnchantRules.setTestSideOverride(2);
                check(Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hMending), "i1778: remote still allowed before sync");
                for (byte[] f : Mc264EnchantRules.drainPendingSyncFrames()) {
                    check(Mc264CollisionPolicy.onClientPayload(null, f), "i1778: sync deny to remote");
                }
                check(!Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hMending), "i1778: remote deny beats allow");
                check(!Mc264BlockEntityNbt.filterAreCompatible(true, hInfinity, hMending), "i1778: remote deny beats vanilla");
                Mc264EnchantRules.setTestSideOverride(1);
                check(Mc264EnchantRules.clearSlot(1), "i1778: clearSlot 1 removes deny");
                check(Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hMending), "i1778: allow restored on server");
                for (byte[] f : Mc264EnchantRules.drainPendingSyncFrames()) {
                    check(Mc264CollisionPolicy.onClientPayload(null, f), "i1778: sync deny clear to remote");
                }
                Mc264EnchantRules.setTestSideOverride(2);
                check(Mc264BlockEntityNbt.filterAreCompatible(false, hInfinity, hMending), "i1778: allow restored on remote");
                check(!Mc264EnchantRules.hasAnyDenyPairRules(), "i1778: no deny after clear");
                // #1783: selectTableEnchantments filters denied enchantment for minecraft:book before the roll.
                net.minecraft.world.item.ItemStack bookStack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BOOK);
                check(Mc264EnchantRules.setSourceDenyServer(4, infinityH, com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE, true), "i1783: deny infinity at table");
                java.util.List<net.minecraft.world.item.enchantment.EnchantmentInstance> rolled =
                    Mc264BlockEntityNbt.selectTableEnchantments(net.minecraft.util.RandomSource.create(1783L), bookStack, 30,
                        java.util.stream.Stream.of(hInfinity));
                check(rolled.isEmpty(), "i1783: book table roll excludes denied infinity");
                check(Mc264EnchantRules.clearSlot(4), "i1783: clearSlot 4");

                // When launched with patched Enchantment.class prepended, verify live hooked methods too.
                if (Boolean.getBoolean("marrow.test.patchedEnchantment")) {
                    // Server side (1) and remote client side (2) match identically on real Enchantment + EnchantmentHelper.
                    for (int side : new int[] { 1, 2 }) {
                        Mc264EnchantRules.setTestSideOverride(side);
                        check(looting.canEnchant(axeStack), "i1246 patched side=" + side + ": looting.canEnchant(axe)");
                        check(looting.isSupportedItem(axeStack), "i1246 patched side=" + side + ": looting.isSupportedItem(axe)");
                        check(looting.isPrimaryItem(axeStack), "i1246 patched side=" + side + ": looting.isPrimaryItem(axe)");
                        check(sharpness.isPrimaryItem(axeStack), "i1246 patched side=" + side + ": sharpness.isPrimaryItem(axe)");
                        check(net.minecraft.world.item.enchantment.Enchantment.areCompatible(hInfinity, hMending),
                            "i1246 patched side=" + side + ": areCompatible(inf, mend)");
                        check(!net.minecraft.world.item.enchantment.Enchantment.areCompatible(hInfinity, hInfinity),
                            "i1246 patched side=" + side + ": !areCompatible(inf, inf)");
                        check(net.minecraft.world.item.enchantment.EnchantmentHelper.isEnchantmentCompatible(
                            List.of(hInfinity), hMending),
                            "i1246 patched side=" + side + ": isEnchantmentCompatible");
                        var avail = net.minecraft.world.item.enchantment.EnchantmentHelper.getAvailableEnchantmentResults(
                            1, axeStack, Stream.of(hLooting, hSharp));
                        checkEq(2, avail.size(), "i1246 patched side=" + side + ": table offers looting+sharpness");
                        check(!looting.canEnchant(modStack), "i1246 patched side=" + side + ": deny beats allow canEnchant");
                        check(!looting.isPrimaryItem(modStack), "i1246 patched side=" + side + ": deny beats allow isPrimaryItem");
                    }
                    // Verify SUPPORTED-only does NOT appear in getAvailableEnchantmentResults for Looting!
                    Mc264EnchantRules.setTestSideOverride(1);
                    check(Mc264EnchantRules.setItemRuleServer(0, lootingH, axeH, HostCallCodec.ENCHANT_ALLOW_SUPPORTED),
                        "i1246 patched: downgrade looting axe to SUPPORTED-only");
                    check(looting.canEnchant(axeStack), "i1246 patched: SUPPORTED-only canEnchant true");
                    check(looting.isSupportedItem(axeStack), "i1246 patched: SUPPORTED-only isSupportedItem true");
                    check(!looting.isPrimaryItem(axeStack), "i1246 patched: SUPPORTED-only isPrimaryItem false");
                    var availSupOnly = net.minecraft.world.item.enchantment.EnchantmentHelper.getAvailableEnchantmentResults(
                        1, axeStack, Stream.of(hLooting));
                    checkEq(0, availSupOnly.size(), "i1246 patched: SUPPORTED-only excluded from table");
                    System.out.println("[Mc264BuilderOpsTest] patched Enchantment.class live checks OK");
                }

                // Disconnect clears remote rules while server stays intact.
                Mc264CollisionPolicy.resetRemoteClient();
                Mc264EnchantRules.setTestSideOverride(2);
                check(!Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, axeStack),
                    "i1246: remote cleared on disconnect");
                Mc264EnchantRules.setTestSideOverride(1);
                check(Mc264BlockEntityNbt.filterAllowSupportedEnchant(false, looting, axeStack),
                    "i1246: server intact after remote disconnect");
            } finally {
                net.minecraft.core.registries.BuiltInRegistries.ITEM.prepareTagReload(
                    new net.minecraft.tags.TagLoader.LoadResult<>(
                        net.minecraft.core.registries.Registries.ITEM, Map.of())).apply();
                Mc264CollisionPolicy.onTagsUpdated();
                Mc264BlockEntityNbt.reset();
            }
        }
    }

    /** {@code place_block_as} in Adventure mode. Isolated for the same reason as {@link ToolTierBootstrapChecks}. */
    private static final class AdventurePlaceBootstrapChecks {
        private AdventurePlaceBootstrapChecks() {}

        static void run() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(4, 64, 4);
            net.minecraft.world.item.Item ladder = net.minecraft.world.item.Items.LADDER;
            net.minecraft.world.item.ItemStack none = net.minecraft.world.item.ItemStack.EMPTY;
            net.minecraft.world.item.ItemStack plain = new net.minecraft.world.item.ItemStack(ladder);
            net.minecraft.world.item.ItemStack onStone = new net.minecraft.world.item.ItemStack(ladder);
            onStone.set(net.minecraft.core.component.DataComponents.CAN_PLACE_ON, new net.minecraft.world.item.AdventureModePredicate(
                List.of(net.minecraft.advancements.predicates.BlockPredicate.Builder.block()
                    .of(net.minecraft.core.registries.BuiltInRegistries.BLOCK, net.minecraft.world.level.block.Blocks.STONE)
                    .build())));

            for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
                net.minecraft.world.level.LevelReader level = levelWith(pos.relative(dir), net.minecraft.world.level.block.Blocks.STONE);
                check(!Mc264BlockOps.mayPlaceInAdventure(level, pos, ladder, plain, none), "no can_place_on, stone " + dir);
                check(Mc264BlockOps.mayPlaceInAdventure(level, pos, ladder, onStone, none), "main hand, stone " + dir);
                check(Mc264BlockOps.mayPlaceInAdventure(level, pos, ladder, plain, onStone), "offhand, stone " + dir);
                check(!Mc264BlockOps.mayPlaceInAdventure(level, pos, net.minecraft.world.item.Items.TORCH, onStone, none),
                    "another item than the held one");
                check(!Mc264BlockOps.mayPlaceInAdventure(level, pos, null, onStone, none), "no item");
            }
            net.minecraft.world.level.LevelReader dirt = levelWith(pos.below(), net.minecraft.world.level.block.Blocks.DIRT);
            check(!Mc264BlockOps.mayPlaceInAdventure(dirt, pos, ladder, onStone, none), "against another block");
            net.minecraft.world.level.LevelReader far = levelWith(pos.below(2), net.minecraft.world.level.block.Blocks.STONE);
            check(!Mc264BlockOps.mayPlaceInAdventure(far, pos, ladder, onStone, none), "stone that is not next to it");
        }

        /** A level of air with one block in it. */
        private static net.minecraft.world.level.LevelReader levelWith(
            net.minecraft.core.BlockPos at, net.minecraft.world.level.block.Block block
        ) {
            return (net.minecraft.world.level.LevelReader) java.lang.reflect.Proxy.newProxyInstance(
                Mc264BuilderOpsTest.class.getClassLoader(),
                new Class<?>[] { net.minecraft.world.level.LevelReader.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasChunkAt" -> true;
                    case "getBlockState" -> (at.equals(args[0]) ? block : net.minecraft.world.level.block.Blocks.AIR).defaultBlockState();
                    case "getBlockEntity" -> null;
                    default -> throw new UnsupportedOperationException(method.toString());
                });
        }
    }

    /**
     * Issue #4121 pure checks (runs on the 18-JAR compile-only {@code MARROW_MC264_CP}):
     * flag/sentinel constants, {@code HC_ROLL_BLOCK_LOOT} checked vs unchecked refusal gating,
     * and bytecode verification that {@code hcRollBlockLoot} delegates tool construction to
     * {@code resolveRollLootTool} without falling back to {@code new ItemStack(ItemLike)}.
     */
    private static void testRollBlockLootToolContract() throws IOException {
        checkEq(1 << 3, HostCallCodec.ROLL_LOOT_CHECKED, "i4121: ROLL_LOOT_CHECKED");
        checkEq(0x0F, HostCallCodec.ROLL_LOOT_FLAGS_MASK, "i4121: ROLL_LOOT_FLAGS_MASK");
        checkEq(0xFFFF_FFFF, HostCallCodec.ROLL_LOOT_REFUSED, "i4121: ROLL_LOOT_REFUSED");

        byte[] req = new byte[44];
        byte[] out = new byte[20];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ROLL_BLOCK_LOOT, req, 43, out, 20),
            "i4121: short inLen");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ROLL_BLOCK_LOOT, req, 44, out, 3),
            "i4121: short outCap");

        // Null adapter: 0 when unchecked, ROLL_LOOT_REFUSED when ROLL_LOOT_CHECKED is set.
        HostCallCodec.putLe32(req, 36, 0);
        HostCallCodec.putLe32(req, 40, 1);
        checkEq(4, Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ROLL_BLOCK_LOOT, req, 44, out, 20),
            "i4121: null adapter unchecked rc");
        checkEq(0, HostCallCodec.getLe32(out, 0), "i4121: null adapter unchecked count");

        HostCallCodec.putLe32(req, 36, HostCallCodec.ROLL_LOOT_CHECKED);
        checkEq(4, Mc264BlockEntityNbt.handleHostCall(null, HostCallCodec.HC_ROLL_BLOCK_LOOT, req, 44, out, 20),
            "i4121: null adapter checked rc");
        checkEq(HostCallCodec.ROLL_LOOT_REFUSED, HostCallCodec.getLe32(out, 0),
            "i4121: null adapter checked refused");

        // Bytecode contract: hcRollBlockLoot invokes resolveRollLootTool and never calls new ItemStack;
        // resolveRollLootTool constructs ItemStack at most once (for the synthetic NETHERITE_PICKAXE).
        byte[] clsBytes;
        try (InputStream is = Mc264BlockEntityNbt.class.getResourceAsStream("Mc264BlockEntityNbt.class")) {
            check(is != null, "i4121: Mc264BlockEntityNbt.class readable");
            clsBytes = is.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(clsBytes);
        boolean sawHc = false;
        boolean hcCallsResolve = false;
        int hcNewStack = 0;
        boolean sawResolve = false;
        int resolveNewStack = 0;
        for (MethodModel mm : cm.methods()) {
            String name = mm.methodName().stringValue();
            if ("hcRollBlockLoot".equals(name) && mm.code().isPresent()) {
                sawHc = true;
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && "resolveRollLootTool".equals(inv.name().stringValue())) {
                        hcCallsResolve = true;
                    } else if (ce instanceof java.lang.classfile.instruction.NewObjectInstruction no
                        && "net/minecraft/world/item/ItemStack".equals(no.className().asInternalName())) {
                        hcNewStack++;
                    }
                }
            } else if ("resolveRollLootTool".equals(name) && mm.code().isPresent()) {
                sawResolve = true;
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.NewObjectInstruction no
                        && "net/minecraft/world/item/ItemStack".equals(no.className().asInternalName())) {
                        resolveNewStack++;
                    }
                }
            }
        }
        check(sawHc && hcCallsResolve, "i4121: hcRollBlockLoot calls resolveRollLootTool");
        checkEq(0, hcNewStack, "i4121: hcRollBlockLoot has no direct new ItemStack fallback");
        check(sawResolve, "i4121: resolveRollLootTool present");
        checkEq(1, resolveNewStack, "i4121: resolveRollLootTool only allocates synthetic pickaxe");
    }

    /** Issue #4121 bootstrapped checks for {@link Mc264BlockEntityNbt#resolveRollLootTool}. */
    private static final class RollBlockLootBootstrapChecks {
        private RollBlockLootBootstrapChecks() {}

        static void run() throws IOException {
            Path tmp = Files.createTempDirectory("marrow-mc264-i4121-");
            try {
                HostCoreRuntime rt = new HostCoreRuntime(
                    NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
                Mc264Adapter ad = new Mc264Adapter(rt);
                net.minecraft.core.RegistryAccess.Frozen regs =
                    net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                        net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
                Mc264StackSerializer ser = new Mc264StackSerializer(() -> regs, ad::resolveItemByHash, rt.diagnostics());
                rt.setComponentSerializer(ser);

                long axeHash = com.marrow.hostcore.Xxh64.hash("minecraft:diamond_axe");
                long airHash = com.marrow.hostcore.Xxh64.hash("minecraft:air");
                long unknownHash = com.marrow.hostcore.Xxh64.hash("marrow_test:no_such_tool");

                // 1. No tool / synthetic Silk Touch pickaxe.
                net.minecraft.world.item.ItemStack none = Mc264BlockEntityNbt.resolveRollLootTool(ad, 0L, 0, false);
                check(none != null && none.isEmpty(), "i4121: toolHash=0 without silk -> EMPTY");
                net.minecraft.world.item.ItemStack synth = Mc264BlockEntityNbt.resolveRollLootTool(ad, 0L, 0, true);
                check(synth != null && synth.is(net.minecraft.world.item.Items.NETHERITE_PICKAXE),
                    "i4121: toolHash=0 with silk -> NETHERITE_PICKAXE");

                // 2. Intentionally plain axe (meta 0) succeeds with empty patch.
                net.minecraft.world.item.ItemStack plain = Mc264BlockEntityNbt.resolveRollLootTool(ad, axeHash, 0, false);
                check(plain != null && plain.is(net.minecraft.world.item.Items.DIAMOND_AXE)
                    && plain.getComponentsPatch().isEmpty(), "i4121: plain axe succeeds");

                // 3. Valid interned patched axe preserves components and returns an independent copy.
                net.minecraft.world.item.ItemStack patched =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_AXE);
                patched.set(net.minecraft.core.component.DataComponents.DAMAGE, 7);
                int metaId = ad.internItemStackMeta(patched);
                check(metaId != com.marrow.hostcore.ComponentInternBridge.META_ID_EMPTY
                    && metaId != com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID,
                    "i4121: patched axe interned");
                net.minecraft.world.item.ItemStack rebuilt =
                    Mc264BlockEntityNbt.resolveRollLootTool(ad, axeHash, metaId, false);
                check(rebuilt != null && rebuilt.is(net.minecraft.world.item.Items.DIAMOND_AXE),
                    "i4121: patched axe rebuilt");
                checkEq(7, rebuilt.getDamageValue(), "i4121: patched axe keeps DAMAGE=7");

                // 4. Unknown non-zero non-sentinel metaId returns null (never a plain axe) and logs ROLL_LOOT_TOOL.
                int beforeDiags = countDiag(rt, "ROLL_LOOT_TOOL");
                check(Mc264BlockEntityNbt.resolveRollLootTool(ad, axeHash, 0x8000_BEEF, false) == null,
                    "i4121: unknown metaId refused");
                check(countDiag(rt, "ROLL_LOOT_TOOL") > beforeDiags, "i4121: ROLL_LOOT_TOOL diagnostic recorded");

                // 5. META_ID_INVALID returns null.
                check(Mc264BlockEntityNbt.resolveRollLootTool(
                    ad, axeHash, com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID, false) == null,
                    "i4121: META_ID_INVALID refused");

                // 6. Missing StackSerializer for a known non-empty metaId returns null.
                rt.setComponentSerializer(null);
                check(Mc264BlockEntityNbt.resolveRollLootTool(ad, axeHash, metaId, false) == null,
                    "i4121: missing serializer refused");
                rt.setComponentSerializer(ser);

                // 7. Unknown/air toolHash: EMPTY when meta == 0, refused (null) when meta != 0.
                net.minecraft.world.item.ItemStack unkPlain =
                    Mc264BlockEntityNbt.resolveRollLootTool(ad, unknownHash, 0, false);
                check(unkPlain != null && unkPlain.isEmpty(), "i4121: unknown hash meta=0 -> EMPTY");
                check(Mc264BlockEntityNbt.resolveRollLootTool(ad, unknownHash, metaId, false) == null,
                    "i4121: unknown hash meta!=0 refused");
                net.minecraft.world.item.ItemStack airPlain =
                    Mc264BlockEntityNbt.resolveRollLootTool(ad, airHash, 0, false);
                check(airPlain != null && airPlain.isEmpty(), "i4121: air meta=0 -> EMPTY");
                check(Mc264BlockEntityNbt.resolveRollLootTool(ad, airHash, metaId, false) == null,
                    "i4121: air meta!=0 refused");

                // 8. Non-null adapter with null server: 0 unchecked, ROLL_LOOT_REFUSED checked.
                byte[] req = new byte[44];
                byte[] out = new byte[20];
                HostCallCodec.putLe32(req, 40, 1);
                checkEq(4, Mc264BlockEntityNbt.handleHostCall(ad, HostCallCodec.HC_ROLL_BLOCK_LOOT, req, 44, out, 20),
                    "i4121: null server unchecked rc");
                checkEq(0, HostCallCodec.getLe32(out, 0), "i4121: null server unchecked count");
                HostCallCodec.putLe32(req, 36, HostCallCodec.ROLL_LOOT_CHECKED);
                checkEq(4, Mc264BlockEntityNbt.handleHostCall(ad, HostCallCodec.HC_ROLL_BLOCK_LOOT, req, 44, out, 20),
                    "i4121: null server checked rc");
                checkEq(HostCallCodec.ROLL_LOOT_REFUSED, HostCallCodec.getLe32(out, 0),
                    "i4121: null server checked refused");
            } finally {
                try (Stream<Path> walk = Files.walk(tmp)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                    });
                }
            }
        }

        private static int countDiag(HostCoreRuntime rt, String code) {
            int n = 0;
            for (com.marrow.hostcore.HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if (code.equals(e.code())) n++;
            }
            return n;
        }
    }
}
