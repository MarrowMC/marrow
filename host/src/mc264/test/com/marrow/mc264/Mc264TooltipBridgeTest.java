package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongToIntFunction;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.multiplayer.chat.GuiMessageSource;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;

/**
 * Direct-typed Minecraft {@code 26.4.1} unit tests for {@link Mc264TooltipBridge}
 * (rich-text parsing, tooltip-line encoding, replay-command validation, RGBA/ARGB conversion),
 * {@link Mc264ItemComponents#isBlockedFromContainer}, and server-authoritative bundle-style
 * slot-stacking query/result validation.
 */
public final class Mc264TooltipBridgeTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class",
        "io/netty/handler/codec/DecoderException.class"
    };

    private Mc264TooltipBridgeTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264TooltipBridgeTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        int pure = PureClientTextChecks.run() + PureTooltipOffsetChecks.run() + PureTooltipMaxWidthChecks.run();
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println("[Mc264TooltipBridgeTest] PASS (" + pure + " pure checks; bootstrap skipped on compile-only MARROW_MC264_CP)");
            return;
        }
        int passed = pure + Runner.runAll() + TooltipWrapRuntimeChecks.run();
        System.out.println("[Mc264TooltipBridgeTest] PASS (" + passed + " checks)");
    }

    private record DecodedRun(int rgb, boolean hasColor, int flags, String font, String text) {}

    private static List<DecodedRun> decodeTextRuns(byte[] runs) {
        ByteBuffer b = ByteBuffer.wrap(runs).order(ByteOrder.LITTLE_ENDIAN);
        List<DecodedRun> out = new ArrayList<>();
        while (b.hasRemaining()) {
            if (b.remaining() < Mc264ClientText.TEXT_RUN_HDR_BYTES) {
                throw new AssertionError("FAIL: truncated TextRunSpan header, rem=" + b.remaining());
            }
            int rgb = b.getInt();
            int flags = b.get() & 0xFF;
            int hasColorRaw = b.get() & 0xFF;
            if (hasColorRaw > 1) {
                throw new AssertionError("FAIL: invalid hasColor byte " + hasColorRaw);
            }
            int fontLen = b.getShort() & 0xFFFF;
            int textLen = b.getInt();
            if (textLen <= 0 || fontLen + textLen > b.remaining()) {
                throw new AssertionError("FAIL: invalid run lengths font=" + fontLen + " text=" + textLen + " rem=" + b.remaining());
            }
            byte[] font = new byte[fontLen];
            byte[] text = new byte[textLen];
            b.get(font).get(text);
            out.add(new DecodedRun(rgb, hasColorRaw == 1, flags,
                new String(font, StandardCharsets.UTF_8), new String(text, StandardCharsets.UTF_8)));
        }
        return out;
    }

    /** Pure {@link Mc264TooltipBridge.MaxWidthState} checks safe on the 18-JAR compile-only {@code MARROW_MC264_CP}. */
    private static final class PureTooltipMaxWidthChecks {
        private static int checks;

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        private static byte[] req(int slot, int width) {
            byte[] b = new byte[com.marrow.hostcore.ClientVfxCodec.TOOLTIP_SET_MAX_WIDTH_SYNC_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0, slot);
            bb.putInt(4, width);
            return b;
        }

        static int run() {
            checks = 0;
            Mc264TooltipBridge.MaxWidthState.reset();
            try {
                check(Mc264TooltipBridge.MaxWidthState.effectiveMaxWidth == 0, "mw initially 0");
                byte[] out = new byte[1];
                check(Mc264TooltipBridge.MaxWidthState.syncSet(null, new byte[7], 7, out, 1) == -1, "mw reject short");
                check(Mc264TooltipBridge.MaxWidthState.syncSet(null, new byte[9], 9, out, 1) == -1, "mw reject long");
                check(Mc264TooltipBridge.MaxWidthState.syncSet(null, req(0, 100), 8, out, 0) == -1, "mw reject 0 outCap");
                check(Mc264TooltipBridge.MaxWidthState.syncSet(null, req(-1, 100), 8, out, 1) == 1 && out[0] == 0, "mw reject neg slot");
                check(Mc264TooltipBridge.MaxWidthState.syncSet(null, req(1024, 100), 8, out, 1) == 1 && out[0] == 0, "mw reject slot 1024");

                // Bounds: 16..=8192 accepted; 1..=15 and >8192 (including unsigned negative int) rejected without wiping.
                check(Mc264TooltipBridge.MaxWidthState.syncSet(null, req(1, 240), 8, out, 1) == 1 && out[0] == 1, "mw set 240");
                check(Mc264TooltipBridge.MaxWidthState.effectiveMaxWidth == 240, "mw eff 240");
                for (int bad : new int[] { 1, 15, 8193, -1, Integer.MIN_VALUE }) {
                    check(Mc264TooltipBridge.MaxWidthState.syncSet(null, req(1, bad), 8, out, 1) == 1 && out[0] == 0, "mw reject " + bad);
                    check(Mc264TooltipBridge.MaxWidthState.effectiveMaxWidth == 240, "mw keeps 240 after " + bad);
                }

                // Smallest non-zero across slots wins.
                check(Mc264TooltipBridge.MaxWidthState.setMaxWidth(2, 160), "mw slot 2 = 160");
                check(Mc264TooltipBridge.MaxWidthState.effectiveMaxWidth == 160, "mw min 160");
                check(Mc264TooltipBridge.MaxWidthState.setMaxWidth(3, 16), "mw slot 3 = 16");
                check(Mc264TooltipBridge.MaxWidthState.effectiveMaxWidth == 16, "mw min 16");
                check(Mc264TooltipBridge.MaxWidthState.setMaxWidth(3, 8192), "mw slot 3 = 8192");
                check(Mc264TooltipBridge.MaxWidthState.effectiveMaxWidth == 160, "mw min back to 160");

                // Per-slot clear via Mc264ClientParticles.clearSlot and 0.
                Mc264ClientParticles.clearSlot(2);
                check(Mc264TooltipBridge.MaxWidthState.effectiveMaxWidth == 240, "mw clearSlot(2) -> 240");
                check(Mc264TooltipBridge.MaxWidthState.setMaxWidth(1, 0), "mw slot 1 = 0");
                check(Mc264TooltipBridge.MaxWidthState.effectiveMaxWidth == 8192, "mw slot 3 remains 8192");

                // Reset via Mc264ClientParticles.reset() without triggering Mc264TooltipBridge.<clinit>.
                Mc264ClientParticles.reset();
                check(Mc264TooltipBridge.MaxWidthState.effectiveMaxWidth == 0, "mw reset -> 0");

                // #1681: PositionState pure validation, last-writer-wins, resolve math, and lifecycle.
                check(!Mc264TooltipBridge.PositionState.hasAny, "tp initially inactive");
                byte[] tpReq = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(1).putInt(20).putInt(4).putInt(0).array();
                check(Mc264TooltipBridge.PositionState.syncSet(null, new byte[15], 15, out, 1) == -1, "tp reject short");
                check(Mc264TooltipBridge.PositionState.syncSet(null, tpReq, 16, out, 1) == 1 && out[0] == 1, "tp s1 set");
                check(Mc264TooltipBridge.PositionState.hasAny, "tp active");
                long rFix = Mc264TooltipBridge.PositionState.resolve(Mc264TooltipBridge.PositionState.effective, 100, 120, 400, 300, 80, 60);
                check((int) (rFix >>> 32) == 20 && (int) rFix == 4, "tp fixed (20,4)");
                check(!Mc264TooltipBridge.PositionState.set(1, 8193, 0, 0), "tp reject x>8192");
                check(!Mc264TooltipBridge.PositionState.set(1, 0, 0, com.marrow.hostcore.ClientVfxCodec.TOOLTIP_POS_CENTER_X | com.marrow.hostcore.ClientVfxCodec.TOOLTIP_POS_KEEP_X), "tp reject conflict X");
                check(!Mc264TooltipBridge.PositionState.set(1, 0, 0, com.marrow.hostcore.ClientVfxCodec.TOOLTIP_POS_CLEAR | com.marrow.hostcore.ClientVfxCodec.TOOLTIP_POS_CENTER_Y), "tp reject clear+other");
                check(Mc264TooltipBridge.PositionState.set(2, 0, -5, com.marrow.hostcore.ClientVfxCodec.TOOLTIP_POS_KEEP_X | com.marrow.hostcore.ClientVfxCodec.TOOLTIP_POS_CENTER_Y), "tp s2 keepX+centerY");
                long rCy = Mc264TooltipBridge.PositionState.resolve(Mc264TooltipBridge.PositionState.effective, 100, 120, 400, 300, 80, 60);
                check((int) (rCy >>> 32) == 100 && (int) rCy == (300 - 60) / 2 - 5, "tp keepX+centerY");
                check(Mc264TooltipBridge.PositionState.set(2, 0, 0, com.marrow.hostcore.ClientVfxCodec.TOOLTIP_POS_CLEAR), "tp s2 clear");
                check(Mc264TooltipBridge.PositionState.effective.x() == 20, "tp s1 restored");
                Mc264ClientParticles.clearSlot(1);
                check(!Mc264TooltipBridge.PositionState.hasAny, "tp cleared on slot clear 403");
                check(Mc264TooltipBridge.PositionState.set(3, 10, 10, com.marrow.hostcore.ClientVfxCodec.TOOLTIP_POS_CENTER_X | com.marrow.hostcore.ClientVfxCodec.TOOLTIP_POS_CENTER_Y), "tp s3");
                Mc264ClientParticles.reset();
                check(!Mc264TooltipBridge.PositionState.hasAny, "tp cleared on reset");

                // #1700: ColorState pure validation, RGBA->ARGB, normalization, per-part merge & per-tooltip lifetime.
                check(!Mc264TooltipBridge.ColorState.hasAny, "tc initially inactive");
                check(Mc264TooltipBridge.ColorState.rgbaToArgb(0xFF8800CC) == 0xCCFF8800, "tc rgbaToArgb");
                byte[] tcReq = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(1).putInt(0xFFAA00FF).putInt(0).putInt(0).putInt(0).put((byte) 1).put((byte) 0).put((byte) 0).put((byte) 0).array();
                check(Mc264TooltipBridge.ColorState.syncSet(null, new byte[23], 23, out, 1) == -1, "tc reject short");
                byte[] tcBadPad = tcReq.clone();
                tcBadPad[21] = 1;
                check(Mc264TooltipBridge.ColorState.syncSet(null, tcBadPad, 24, out, 1) == 1 && out[0] == 0, "tc reject bad pad");
                check(Mc264TooltipBridge.ColorState.syncSet(null, tcReq, 24, out, 1) == 1 && out[0] == 1, "tc s1 set");
                check(Mc264TooltipBridge.ColorState.hasAny, "tc active");
                check(Mc264TooltipBridge.ColorState.effective.borderTop() == 0xFFAA00FF
                    && Mc264TooltipBridge.ColorState.effective.borderBottom() == 0xFFAA00FF
                    && Mc264TooltipBridge.ColorState.effective.bgTop() == 0, "tc single-end border copied");
                check(Mc264TooltipBridge.ColorState.set(2, 0, 0, 0, 0x100010F0, true), "tc s2 bg only");
                check(Mc264TooltipBridge.ColorState.effective.borderTop() == 0xFFAA00FF
                    && Mc264TooltipBridge.ColorState.effective.bgTop() == 0x100010F0
                    && Mc264TooltipBridge.ColorState.effective.bgBottom() == 0x100010F0, "tc per-part merge");
                // Bind to sword (key=100, src=10), stays on same tooltip, clears on different item/tooltip.
                Mc264TooltipBridge.ColorState.applyForTooltip(100L, 10L);
                check(Mc264TooltipBridge.ColorState.hasAny, "tc kept for sword");
                Mc264TooltipBridge.ColorState.endFrame();
                check(Mc264TooltipBridge.ColorState.hasAny, "tc kept after frame that drew sword");
                Mc264TooltipBridge.ColorState.onBeforeItemTooltipHook(10L);
                check(Mc264TooltipBridge.ColorState.hasAny, "tc kept for same sourceKey");
                Mc264TooltipBridge.ColorState.onBeforeItemTooltipHook(20L);
                check(!Mc264TooltipBridge.ColorState.hasAny, "tc cleared on different item sourceKey");
                // Non-item tooltip switch clears; empty frame clears; 403 clearSlot & reset clear.
                check(Mc264TooltipBridge.ColorState.set(1, 0x00FF00FF, 0x008800FF, 0, 0, true), "tc s1 re-set");
                Mc264TooltipBridge.ColorState.applyForTooltip(200L, 20L);
                Mc264TooltipBridge.ColorState.applyForTooltip(300L, 0L);
                check(!Mc264TooltipBridge.ColorState.hasAny, "tc cleared on different tooltip key");
                check(Mc264TooltipBridge.ColorState.set(1, 0x00FF00FF, 0, 0, 0, false), "tc s1 outside hook");
                Mc264TooltipBridge.ColorState.endFrame();
                check(!Mc264TooltipBridge.ColorState.hasAny, "tc cleared on frame with no tooltip");
                check(Mc264TooltipBridge.ColorState.set(1, 0x00FF00FF, 0, 0, 0, false), "tc s1 for clearSlot");
                Mc264ClientParticles.clearSlot(1);
                check(!Mc264TooltipBridge.ColorState.hasAny, "tc cleared on slot clear 403");
                check(Mc264TooltipBridge.ColorState.set(3, 0, 0, 0x112233FF, 0, false), "tc s3 for reset");
                Mc264ClientParticles.reset();
                check(!Mc264TooltipBridge.ColorState.hasAny, "tc cleared on reset");
            } finally {
                Mc264TooltipBridge.MaxWidthState.reset();
                Mc264TooltipBridge.PositionState.reset();
                Mc264TooltipBridge.ColorState.reset();
            }
            return checks;
        }
    }

    /** Full-runtime {@link Mc264TooltipBridge#toFormattedText} style-preservation and splitting checks. */
    private static final class TooltipWrapRuntimeChecks {
        private static int checks;

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        static int run() {
            checks = 0;
            net.minecraft.network.chat.Style redBold =
                net.minecraft.network.chat.Style.EMPTY.withColor(0xFF0000).withBold(true);
            net.minecraft.network.chat.Style blueItalic =
                net.minecraft.network.chat.Style.EMPTY.withColor(0x0000FF).withItalic(true);
            net.minecraft.util.FormattedCharSequence seq =
                net.minecraft.util.FormattedCharSequence.composite(
                    net.minecraft.util.FormattedCharSequence.forward("hello ", redBold),
                    net.minecraft.util.FormattedCharSequence.forward("world!", blueItalic));
            net.minecraft.network.chat.FormattedText ft = Mc264TooltipBridge.toFormattedText(seq);
            List<String> texts = new ArrayList<>();
            List<net.minecraft.network.chat.Style> styles = new ArrayList<>();
            ft.visitUnbounded((st, s) -> {
                styles.add(st);
                texts.add(s);
                return java.util.Optional.empty();
            }, net.minecraft.network.chat.Style.EMPTY);
            check(texts.equals(List.of("hello ", "world!")), "coalesced runs: " + texts);
            check(styles.equals(List.of(redBold, blueItalic)), "preserved per-run styles: " + styles);

            // Split with a fixed 6px-per-char StringSplitter at width 36 (6 chars/line).
            net.minecraft.client.StringSplitter splitter =
                new net.minecraft.client.StringSplitter((cp, st) -> 6.0f);
            List<net.minecraft.network.chat.FormattedText> lines =
                splitter.splitLines(ft, 36, net.minecraft.network.chat.Style.EMPTY);
            check(lines.size() == 2, "expected 2 wrapped lines, got " + lines.size());
            List<net.minecraft.network.chat.Style> line1Styles = new ArrayList<>();
            lines.get(1).visitUnbounded((st, s) -> {
                if (!s.isEmpty()) line1Styles.add(st);
                return java.util.Optional.empty();
            }, net.minecraft.network.chat.Style.EMPTY);
            check(!line1Styles.isEmpty() && line1Styles.get(0).equals(blueItalic),
                "wrapped line 2 preserves blueItalic style: " + line1Styles);
            check(Mc264TooltipBridge.toFormattedText(net.minecraft.util.FormattedCharSequence.EMPTY)
                == net.minecraft.network.chat.FormattedText.EMPTY, "empty seq -> EMPTY");

            // #1792: RTL (Hebrew, Arabic, mixed LTR/RTL) wrapping must not run FormattedBidiReorder twice
            // and must match font.split(component, width) line order, code points, and styles.
            net.minecraft.client.gui.Font monoFont = makeMonospaceFont(6.0f);
            net.minecraft.locale.Language prevLang = net.minecraft.locale.Language.getInstance();
            try {
                net.minecraft.locale.Language rtlLang = net.minecraft.client.resources.language.ClientLanguage.loadFrom(
                    net.minecraft.server.packs.resources.ResourceManager.Empty.INSTANCE, List.of(), true);
                net.minecraft.locale.Language ltrLang = net.minecraft.client.resources.language.ClientLanguage.loadFrom(
                    net.minecraft.server.packs.resources.ResourceManager.Empty.INSTANCE, List.of(), false);

                // 1. RTL default language: Hebrew, styled Hebrew, Arabic (incl. lam-alef shaping), mixed RTL+LTR.
                net.minecraft.locale.Language.inject(rtlLang);
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("\u05E9\u05DC\u05D5\u05DD \u05E2\u05D5\u05DC\u05DD \u05D8\u05D5\u05D1 \u05DE\u05D0\u05D5\u05D3"),
                    60, "hebrew rtlLang");
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("\u05E9\u05DC\u05D5\u05DD \u05E2\u05D5\u05DC\u05DD \u05D8\u05D5\u05D1"),
                    54, "hebrew 3-word asymmetric break");
                net.minecraft.network.chat.MutableComponent styledHeb =
                    net.minecraft.network.chat.Component.literal("\u05E9\u05DC\u05D5\u05DD").withStyle(redBold)
                        .append(net.minecraft.network.chat.Component.literal(" "))
                        .append(net.minecraft.network.chat.Component.literal("\u05E2\u05D5\u05DC\u05DD").withStyle(blueItalic))
                        .append(net.minecraft.network.chat.Component.literal(" "))
                        .append(net.minecraft.network.chat.Component.literal("\u05D8\u05D5\u05D1").withStyle(redBold));
                assertWrapMatchesFontSplit(monoFont, styledHeb, 54, "styled hebrew");
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("\u0645\u0631\u062D\u0628\u0627 \u0628\u0627\u0644\u0639\u0627\u0644\u0645 \u0627\u0644\u062C\u0645\u064A\u0644"),
                    78, "arabic shaped");
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("\u0633\u0644\u0627\u0645 \u0639\u0644\u064A\u0643\u0645 \u062C\u0645\u064A\u0639\u0627"),
                    66, "arabic lam-alef");
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("\u05E9\u05DC\u05D5\u05DD ABC \u05E2\u05D5\u05DC\u05DD"),
                    48, "mixed rtl+ltr+rtl");
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("\u05E9\u05DC\u05D5\u05DD hello"),
                    36, "two-run rtl+ltr under rtlLang");

                // Paired Component path handles multi-word embedded LTR split identically to font.split.
                net.minecraft.network.chat.Component multiLtrInRtl =
                    net.minecraft.network.chat.Component.literal("\u05E9\u05DC\u05D5\u05DD foo bar \u05E2\u05D5\u05DC\u05DD");
                net.minecraft.util.FormattedCharSequence multiSeq = multiLtrInRtl.getVisualOrderText();
                java.util.IdentityHashMap<net.minecraft.util.FormattedCharSequence, net.minecraft.network.chat.Component> srcMap =
                    new java.util.IdentityHashMap<>();
                srcMap.put(multiSeq, multiLtrInRtl);
                List<net.minecraft.util.FormattedCharSequence> wantMulti = monoFont.split(multiLtrInRtl, 54);
                List<net.minecraft.util.FormattedCharSequence> gotMulti =
                    Mc264TooltipBridge.splitTooltipLine(monoFont, multiSeq, 54, srcMap);
                check(seqSignature(gotMulti).equals(seqSignature(wantMulti)),
                    "i1792: paired Component multi-word LTR in RTL: got=" + seqSignature(gotMulti) + " want=" + seqSignature(wantMulti));

                // 2. LTR default language: pure LTR, Hebrew, and mixed LTR+RTL.
                net.minecraft.locale.Language.inject(ltrLang);
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("hello world from marrow"),
                    72, "pure ltr");
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("\u05E9\u05DC\u05D5\u05DD \u05E2\u05D5\u05DC\u05DD \u05D8\u05D5\u05D1"),
                    54, "hebrew under ltrLang");
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("hello \u05E9\u05DC\u05D5\u05DD world"),
                    66, "mixed ltr+rtl+ltr");
                assertWrapMatchesFontSplit(monoFont,
                    net.minecraft.network.chat.Component.literal("hello \u05E9\u05DC\u05D5\u05DD"),
                    36, "two-run ltr+rtl under ltrLang");

                // 3. wrapTooltipComponents returns null when width <= maxWidth (no-op fast path),
                // and shifts linesBeforeExtraSpace when a header line splits.
                net.minecraft.network.chat.Component shortHeb =
                    net.minecraft.network.chat.Component.literal("\u05E9\u05DC\u05D5\u05DD");
                check(Mc264TooltipBridge.wrapTooltipComponents(
                    monoFont, List.of(new StubTextTooltip(shortHeb.getVisualOrderText())), 200, 1) == null,
                    "i1792: width <= maxWidth returns null");
                net.minecraft.network.chat.Component longHeb =
                    net.minecraft.network.chat.Component.literal("\u05E9\u05DC\u05D5\u05DD \u05E2\u05D5\u05DC\u05DD \u05D8\u05D5\u05D1");
                Mc264TooltipBridge.WrappedTooltip wtHeb = Mc264TooltipBridge.wrapTooltipComponents(
                    monoFont, List.of(new StubTextTooltip(longHeb.getVisualOrderText())), 54, 1);
                check(wtHeb != null && wtHeb.components().size() == 2 && wtHeb.linesBeforeExtraSpace() == 2,
                    "i1792: wrapTooltipComponents splits Hebrew header and shifts linesBeforeExtraSpace");
                check(wtHeb.components().get(0).getWidth(monoFont) == 54
                    && wtHeb.components().get(1).getWidth(monoFont) == 18,
                    "i1792: wrapTooltipComponents Hebrew line widths (9 chars then 3 chars)");
            } finally {
                net.minecraft.locale.Language.inject(prevLang);
            }
            return checks;
        }

        private static void assertWrapMatchesFontSplit(
            net.minecraft.client.gui.Font font,
            net.minecraft.network.chat.Component comp,
            int maxWidth,
            String label
        ) {
            List<net.minecraft.util.FormattedCharSequence> want = font.split(comp, maxWidth);
            check(want.size() > 1, "i1792: " + label + " actually wraps (got " + want.size() + ")");
            net.minecraft.util.FormattedCharSequence visual = comp.getVisualOrderText();
            List<net.minecraft.util.FormattedCharSequence> got =
                Mc264TooltipBridge.splitTooltipLine(font, visual, maxWidth, null);
            List<String> wantSig = seqSignature(want);
            List<String> gotSig = seqSignature(got);
            check(gotSig.equals(wantSig), "i1792: " + label + " mismatch: got=" + gotSig + " want=" + wantSig);
        }

        private static List<String> seqSignature(List<net.minecraft.util.FormattedCharSequence> seqs) {
            List<String> out = new ArrayList<>(seqs.size());
            for (net.minecraft.util.FormattedCharSequence s : seqs) {
                StringBuilder sb = new StringBuilder();
                s.accept((idx, st, cp) -> {
                    sb.append(Integer.toHexString(cp)).append(':').append(st.hashCode()).append(',');
                    return true;
                });
                out.add(sb.toString());
            }
            return out;
        }

        private static final class StubTextTooltip
            extends net.minecraft.client.gui.screens.inventory.tooltip.ClientTextTooltip
            implements ClientTextTooltipAccess {
            private final net.minecraft.util.FormattedCharSequence seq;

            StubTextTooltip(net.minecraft.util.FormattedCharSequence seq) {
                super(seq);
                this.seq = seq;
            }

            @Override
            public net.minecraft.util.FormattedCharSequence marrow$getText() {
                return seq;
            }
        }

        private static net.minecraft.client.gui.Font makeMonospaceFont(float advance) {
            com.mojang.blaze3d.font.GlyphInfo info = com.mojang.blaze3d.font.GlyphInfo.simple(advance);
            net.minecraft.client.gui.font.glyphs.BakedGlyph glyph = new net.minecraft.client.gui.font.glyphs.BakedGlyph() {
                @Override
                public com.mojang.blaze3d.font.GlyphInfo info() {
                    return info;
                }

                @Override
                public net.minecraft.client.gui.font.TextRenderable.Styled createGlyph(
                    float x, float y, int color, int shadowColor,
                    net.minecraft.network.chat.Style style, float boldOffset, float shadowOffset
                ) {
                    return null;
                }
            };
            net.minecraft.client.gui.GlyphSource source = new net.minecraft.client.gui.GlyphSource() {
                @Override
                public net.minecraft.client.gui.font.glyphs.BakedGlyph getGlyph(int codePoint) {
                    return glyph;
                }

                @Override
                public net.minecraft.client.gui.font.glyphs.BakedGlyph getRandomGlyph(
                    net.minecraft.util.RandomSource random, int width
                ) {
                    return glyph;
                }
            };
            return new net.minecraft.client.gui.Font(new net.minecraft.client.gui.Font.Provider() {
                @Override
                public net.minecraft.client.gui.GlyphSource glyphs(net.minecraft.network.chat.FontDescription desc) {
                    return source;
                }

                @Override
                public net.minecraft.client.gui.font.glyphs.EffectGlyph effect() {
                    return null;
                }
            });
        }
    }

    /** Pure {@link Mc264TooltipBridge.OffsetState} checks safe on the 18-JAR compile-only {@code MARROW_MC264_CP}. */
    private static final class PureTooltipOffsetChecks {
        private static int checks;

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        private static byte[] req(int slot, int dx, int dy, int flags) {
            byte[] b = new byte[com.marrow.hostcore.ClientVfxCodec.TOOLTIP_SET_OFFSET_SYNC_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0, slot);
            bb.putInt(4, dx);
            bb.putInt(8, dy);
            b[12] = (byte) flags;
            return b;
        }

        static int run() {
            checks = 0;
            Mc264TooltipBridge.OffsetState.reset();
            try {
                check(!Mc264TooltipBridge.OffsetState.hasAny(), "initially inactive");
                byte[] out = new byte[2];
                check(Mc264TooltipBridge.OffsetState.syncSet(null, new byte[15], 15, out, 1) == -1, "reject short");
                check(Mc264TooltipBridge.OffsetState.syncSet(null, new byte[17], 17, out, 1) == -1, "reject long");
                check(Mc264TooltipBridge.OffsetState.syncSet(null, req(0, 1, 2, 0), 16, out, 0) == -1, "reject 0 outCap");
                check(Mc264TooltipBridge.OffsetState.syncSet(null, req(-1, 1, 2, 0), 16, out, 1) == 1 && out[0] == 0, "reject neg slot");
                check(Mc264TooltipBridge.OffsetState.syncSet(null, req(1024, 1, 2, 0), 16, out, 1) == 1 && out[0] == 0, "reject slot 1024");
                check(Mc264TooltipBridge.OffsetState.syncSet(null, req(0, 1, 2, 2), 16, out, 1) == 1 && out[0] == 0, "reject flags=2");
                byte[] badPad = req(0, 1, 2, 0);
                badPad[13] = 1;
                check(Mc264TooltipBridge.OffsetState.syncSet(null, badPad, 16, out, 1) == 1 && out[0] == 0, "reject pad");

                // Frame 1: tooltip A seen; scroll sets offsets from two slots, summed with saturating clamp.
                check(Mc264TooltipBridge.OffsetState.applyForTooltip(100L, 10L) == 0L, "frame 1 zero offset");
                Mc264TooltipBridge.OffsetState.endFrame();
                check(Mc264TooltipBridge.OffsetState.syncSet(null, req(1, 5000, -6000, 0), 16, out, 1) == 1 && out[0] == 1, "slot 1 set");
                check(Mc264TooltipBridge.OffsetState.syncSet(null, req(2, 99999, -5000, 0), 16, out, 1) == 1 && out[0] == 1, "slot 2 set clamped");
                check(Mc264TooltipBridge.OffsetState.sumDx() == 8192 && Mc264TooltipBridge.OffsetState.sumDy() == -8192, "sum saturates");

                // Frame 2: same tooltip A keeps offset.
                long p2 = Mc264TooltipBridge.OffsetState.applyForTooltip(100L, 10L);
                check(Mc264TooltipBridge.OffsetState.unpackDx(p2) == 8192 && Mc264TooltipBridge.OffsetState.unpackDy(p2) == -8192, "same tooltip keeps offset");
                Mc264TooltipBridge.OffsetState.endFrame();

                // Clearing slot 2 via Mc264ClientParticles.clearSlot leaves slot 1.
                Mc264ClientParticles.clearSlot(2);
                check(Mc264TooltipBridge.OffsetState.sumDx() == 5000 && Mc264TooltipBridge.OffsetState.sumDy() == -6000, "clearSlot(2) leaves slot 1");

                // Frame 3: different tooltip B resets offsets to (0, 0).
                check(Mc264TooltipBridge.OffsetState.applyForTooltip(200L, 20L) == 0L, "different tooltip resets");
                check(!Mc264TooltipBridge.OffsetState.hasAny(), "cleared on tooltip change");
                Mc264TooltipBridge.OffsetState.endFrame();

                // Frame 4: offset set on B, then a frame with no tooltip resets to (0, 0).
                check(Mc264TooltipBridge.OffsetState.setOffset(1, 0, 40, false), "set on B");
                Mc264TooltipBridge.OffsetState.endFrame();
                check(!Mc264TooltipBridge.OffsetState.hasAny(), "empty frame resets");

                // Offset set inside HOOK_ITEM_TOOLTIP for a new tooltip C applies on that same frame.
                Mc264TooltipBridge.OffsetState.applyForTooltip(200L, 20L);
                Mc264TooltipBridge.OffsetState.endFrame();
                Mc264TooltipBridge.OffsetState.setOffset(1, 0, 30, false);
                Mc264TooltipBridge.OffsetState.onBeforeItemTooltipHook(30L);
                check(!Mc264TooltipBridge.OffsetState.hasAny(), "stale offset cleared before new item hook");
                Mc264TooltipBridge.OffsetState.setOffset(1, 0, -24, true);
                long pC = Mc264TooltipBridge.OffsetState.applyForTooltip(300L, 30L);
                check(Mc264TooltipBridge.OffsetState.unpackDy(pC) == -24, "fresh in-hook offset applied");

                // Mc264ClientParticles.reset() clears all offsets without touching Mc264TooltipBridge.<clinit>.
                Mc264ClientParticles.reset();
                check(!Mc264TooltipBridge.OffsetState.hasAny(), "ClientParticles.reset clears offsets");
            } finally {
                Mc264TooltipBridge.OffsetState.reset();
            }
            return checks;
        }
    }

    /** Pure {@link Mc264ClientText} checks safe on the 18-JAR compile-only {@code MARROW_MC264_CP}. */
    private static final class PureClientTextChecks {
        private static int checks;

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        private static void checkEq(Object expected, Object actual, String msg) {
            checks++;
            if (!Objects.equals(expected, actual)) {
                throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
            }
        }

        static int run() {
            // 1. Account info: strictly name (0) and dashed UUID (1), never secrets, literal section signs.
            java.util.UUID id = new java.util.UUID(1L, 2L);
            net.minecraft.client.User user = new net.minecraft.client.User(
                "Alex", id, "secret-access-token-xyz", Optional.of("secret-xuid-999"), Optional.of("secret-cid-888"));
            Mc264ClientText.EncodedRuns accName = Mc264ClientText.encodeAccount(user, 0L);
            checkEq(List.of(new DecodedRun(0, false, 0, "", "Alex")), decodeTextRuns(accName.bytes()), "account 0 name");
            checkEq(accName.bytes().length, accName.totalBytes(), "account 0 total");
            Mc264ClientText.EncodedRuns accId = Mc264ClientText.encodeAccount(user, 1L);
            checkEq(List.of(new DecodedRun(0, false, 0, "", "00000000-0000-0001-0000-000000000002")),
                decodeTextRuns(accId.bytes()), "account 1 dashed UUID");
            for (long badIdx : new long[] { 2L, 3L, 4L, -1L, Long.MIN_VALUE, Long.MAX_VALUE }) {
                checkEq(0, Mc264ClientText.encodeAccount(user, badIdx).totalBytes(), "account rejects index " + badIdx);
            }
            checkEq(0, Mc264ClientText.encodeAccount(null, 0L).totalBytes(), "null user -> empty");
            net.minecraft.client.User nullFields = new net.minecraft.client.User(null, null, "tok", Optional.empty(), Optional.empty());
            checkEq(0, Mc264ClientText.encodeAccount(nullFields, 0L).totalBytes(), "null name -> empty");
            checkEq(0, Mc264ClientText.encodeAccount(nullFields, 1L).totalBytes(), "null uuid -> empty");
            net.minecraft.client.User secName = new net.minecraft.client.User("\u00a7cOffline", id, "tok", Optional.empty(), Optional.empty());
            checkEq(List.of(new DecodedRun(0, false, 0, "", "\u00a7cOffline")),
                decodeTextRuns(Mc264ClientText.encodeAccount(secName, 0L).bytes()), "account name preserves literal section sign");
            String raw0 = new String(accName.bytes(), StandardCharsets.ISO_8859_1);
            String raw1 = new String(accId.bytes(), StandardCharsets.ISO_8859_1);
            check(!raw0.contains("secret") && !raw1.contains("secret"), "no credential substring in account output");

            // 2. UTF-8 floor boundary across 1-, 2-, 3-, and 4-byte code points.
            byte[] u = "a\u00e9\uE001\uD83D\uDE00".getBytes(StandardCharsets.UTF_8); // 1 + 2 + 3 + 4 = 10 B
            checkEq(10, u.length, "utf8 sample len");
            checkEq(0, Mc264ClientText.utf8FloorBoundary(u, 0), "utf8 floor 0");
            checkEq(1, Mc264ClientText.utf8FloorBoundary(u, 1), "utf8 floor 1");
            checkEq(1, Mc264ClientText.utf8FloorBoundary(u, 2), "utf8 floor 2 (mid 2B)");
            checkEq(3, Mc264ClientText.utf8FloorBoundary(u, 3), "utf8 floor 3");
            checkEq(3, Mc264ClientText.utf8FloorBoundary(u, 4), "utf8 floor 4 (mid 3B)");
            checkEq(3, Mc264ClientText.utf8FloorBoundary(u, 5), "utf8 floor 5 (mid 3B)");
            checkEq(6, Mc264ClientText.utf8FloorBoundary(u, 6), "utf8 floor 6");
            checkEq(6, Mc264ClientText.utf8FloorBoundary(u, 9), "utf8 floor 9 (mid 4B)");
            checkEq(10, Mc264ClientText.utf8FloorBoundary(u, 10), "utf8 floor 10");

            // 3. RunWriter: oversized font (> 65535 B) dropped cleanly, UTF-8 & record-boundary truncation.
            byte[] hugeFont = new byte[65_536];
            java.util.Arrays.fill(hugeFont, (byte) 'a');
            Mc264ClientText.RunWriter wf = new Mc264ClientText.RunWriter(128);
            wf.writeRun(0xFF112233, true, 0xFF, hugeFont, "ok".getBytes(StandardCharsets.UTF_8));
            Mc264ClientText.EncodedRuns ef = wf.finish();
            checkEq(14, ef.totalBytes(), "oversized font dropped from total");
            checkEq(List.of(new DecodedRun(0x112233, true, HostQueryCodec.TT_STYLE_MASK, "", "ok")),
                decodeTextRuns(ef.bytes()), "oversized font does not wrap u16 and masks rgb/flags");

            // Budget 17 B = 12 B header + 5 B body -> cuts "a\u00e9\uE001" (6 B) cleanly to "a\u00e9" (3 B).
            Mc264ClientText.RunWriter wt = new Mc264ClientText.RunWriter(17);
            wt.writeRun(0x55FF55, true, 1, new byte[0], u);
            wt.writeRun(0, false, 0, new byte[0], "tail".getBytes(StandardCharsets.UTF_8));
            Mc264ClientText.EncodedRuns et = wt.finish();
            checkEq(22 + 16, et.totalBytes(), "truncated RunWriter keeps full totalBytes");
            checkEq(15, et.bytes().length, "truncated RunWriter stops on UTF-8 boundary");
            checkEq(List.of(new DecodedRun(0x55FF55, true, 1, "", "a\u00e9")),
                decodeTextRuns(et.bytes()), "truncated run remains a valid complete record");

            // Budget 20 B: first run (14 B) fits; second run header (12 B) does not fit in remaining 6 B.
            Mc264ClientText.RunWriter wr = new Mc264ClientText.RunWriter(20);
            wr.writeRun(0, false, 0, new byte[0], "hi".getBytes(StandardCharsets.UTF_8));
            wr.writeRun(0, false, 0, new byte[0], "world".getBytes(StandardCharsets.UTF_8));
            Mc264ClientText.EncodedRuns er = wr.finish();
            checkEq(14 + 17, er.totalBytes(), "record-boundary totalBytes");
            checkEq(14, er.bytes().length, "partial second record omitted");
            checkEq(List.of(new DecodedRun(0, false, 0, "", "hi")), decodeTextRuns(er.bytes()), "first record intact");

            // 4. Bounded 256-message ring, sidebar retention, disconnect clear, and request validation.
            Mc264PlayerTab tab = new Mc264PlayerTab();
            tab.setText(Component.literal("hdr"), Component.literal("ftr"));
            checkEq("hdr", tab.text(0L).getString(), "tab header");
            checkEq("ftr", tab.text(1L).getString(), "tab footer");
            check(tab.text(2L) == null && tab.text(-1L) == null, "tab text invalid kind");
            check(tab.entryName(0L) == null && tab.entryName(-1L) == null, "tab entry empty");
            tab.clear();
            check(tab.text(0L) == null && tab.text(1L) == null, "tab clear drops header/footer");

            Mc264ClientText ct = new Mc264ClientText(null, tab);
            ct.retainMessage(0L, Component.literal("ignored"), null);
            ct.retainMessage(1L, null, null);
            check(ct.message(0L) == null && ct.message(1L) == null, "seq 0 and null text ignored");
            for (long seq = 1L; seq <= Mc264ClientText.MESSAGE_CAP + 1L; seq++) {
                ct.retainMessage(seq, Component.literal("m" + seq), null);
            }
            check(ct.message(1L) == null, "oldest message evicted past 256");
            checkEq("m2", ct.message(2L).getString(), "seq 2 retained");
            checkEq("m257", ct.message(257L).getString(), "seq 257 retained");
            ct.retainSidebar(List.of(Component.literal("Title"), Component.literal("Line1")));
            checkEq("Title", ct.sidebarLine(0L).getString(), "sidebar 0");
            checkEq("Line1", ct.sidebarLine(1L).getString(), "sidebar 1");
            check(ct.sidebarLine(2L) == null && ct.sidebarLine(-1L) == null, "sidebar bounds");
            ct.clearMessages();
            check(ct.message(257L) == null && ct.sidebarLine(0L) == null, "clearMessages drops ring and sidebar");

            byte[] req = new byte[Mc264ClientText.REQ_BYTES];
            byte[] out = new byte[64];
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(999, req, out), "reject wrong op");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(HostQueryCodec.OP_CLIENT_TEXT, null, out), "reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(HostQueryCodec.OP_CLIENT_TEXT, req, null), "reject null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(HostQueryCodec.OP_CLIENT_TEXT, new byte[15], out), "reject short in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(HostQueryCodec.OP_CLIENT_TEXT, req, new byte[3]), "reject short out");
            for (int r = 1; r <= 3; r++) {
                byte[] bad = new byte[Mc264ClientText.REQ_BYTES];
                bad[r] = 1;
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(HostQueryCodec.OP_CLIENT_TEXT, bad, out), "reject reserved " + r);
            }
            req[0] = (byte) Mc264ClientText.SOURCE_COUNT;
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(HostQueryCodec.OP_CLIENT_TEXT, req, out), "reject source 9");
            req[0] = (byte) 0xFF;
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(HostQueryCodec.OP_CLIENT_TEXT, req, out), "reject source 255");
            checkEq(0, Mc264ClientText.encodeRuns(List.of()).totalBytes(), "empty lines -> 0");
            runHiddenMessageChecks();
            runDeltaTrackerChecks(ct);
            runTitleStateChecks(ct);
            runClientMessageKeyPureChecks();
            runHideSidebarCharsChecks();
            runTabPingTextChecks();
            runScoreboardChecks(ct);
            if (hasBootstrapRuntimeDeps()) {
                runIssue3737SidebarMirrorChecks();
            }
            runClientOptionChecks(ct);
            runPlayerSkinChecks(ct);
            runTooltipHideComponentPureChecks();
            return checks;
        }

        private static void runTooltipHideComponentPureChecks() {
            int op = HostQueryCodec.OP_TOOLTIP_HIDE_COMPONENT;
            checkEq(53, op, "i1248: OP_TOOLTIP_HIDE_COMPONENT == 53");
            checkEq(8, HostQueryCodec.TOOLTIP_HIDE_COMPONENT_REQ_BYTES, "i1248: req == 8");
            checkEq(1, HostQueryCodec.TOOLTIP_HIDE_COMPONENT_REPLY_BYTES, "i1248: reply == 1");
            checkEq(64, HostQueryCodec.TOOLTIP_HIDDEN_COMPONENTS_MAX, "i1248: max == 64");
            check(classHandleSwitchesOn("com/marrow/mc264/Mc264ItemComponents.class", op),
                "i1248: Mc264ItemComponents.handle switches on OP_TOOLTIP_HIDE_COMPONENT (53)");
            check(classHandleSwitchesOn("com/marrow/mc264/Mc264TooltipBridge.class", op),
                "i1248: Mc264TooltipBridge.handle switches on OP_TOOLTIP_HIDE_COMPONENT (53)");
            // Verify Mc264TooltipBridge uses zero java.lang.reflect.* references.
            try (var in = Mc264TooltipBridgeTest.class.getClassLoader()
                    .getResourceAsStream("com/marrow/mc264/Mc264TooltipBridge.class")) {
                check(in != null, "i1248: Mc264TooltipBridge.class readable");
                var cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
                boolean usesReflect = false;
                for (var pe : cm.constantPool()) {
                    if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce
                        && ce.asInternalName().startsWith("java/lang/reflect/")) {
                        usesReflect = true;
                    }
                }
                check(!usesReflect, "i1248: Mc264TooltipBridge has zero reflection");
            } catch (java.io.IOException ex) {
                throw new AssertionError("FAIL: i1248 classfile read", ex);
            }
        }

        private static boolean classHandleSwitchesOn(String resource, int targetCase) {
            try (var in = Mc264TooltipBridgeTest.class.getClassLoader().getResourceAsStream(resource)) {
                if (in == null) {
                    return false;
                }
                var cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
                for (var mm : cm.methods()) {
                    if (!"handle".equals(mm.methodName().stringValue())
                        || !"(I[B[B)J".equals(mm.methodType().stringValue())) {
                        continue;
                    }
                    var codeOpt = mm.code();
                    if (codeOpt.isEmpty()) {
                        continue;
                    }
                    for (var el : codeOpt.get()) {
                        if (el instanceof java.lang.classfile.instruction.LookupSwitchInstruction ls) {
                            for (var c : ls.cases()) {
                                if (c.caseValue() == targetCase) {
                                    return true;
                                }
                            }
                        } else if (el instanceof java.lang.classfile.instruction.TableSwitchInstruction ts) {
                            for (var c : ts.cases()) {
                                if (c.caseValue() == targetCase) {
                                    return true;
                                }
                            }
                        }
                    }
                }
                return false;
            } catch (java.io.IOException ex) {
                throw new AssertionError("FAIL: reading " + resource, ex);
            }
        }

        private static void runDeltaTrackerChecks(Mc264ClientText ct) {
            int op = HostQueryCodec.OP_DELTA_TRACKER;
            byte[] empty = new byte[0];
            byte[] out = new byte[HostQueryCodec.DELTA_TRACKER_REPLY_BYTES];
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, null, out), "delta: reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, empty, null), "delta: reject null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, new byte[1], out), "delta: reject non-empty in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, empty, new byte[15]), "delta: reject short out");

            Mc264HudPhases.clearDeltaTracker();
            check(!Mc264HudPhases.readDeltaTracker(out), "delta: unavailable outside frame");
            check(!Mc264HudPhases.readDeltaTracker(null), "delta: reject null buffer");
            check(!Mc264HudPhases.readDeltaTracker(new byte[15]), "delta: reject 15B buffer");

            // Real 26.4.1 DeltaTracker.Timer: normal frame + stability across repeated reads.
            net.minecraft.client.DeltaTracker.Timer timer =
                new net.minecraft.client.DeltaTracker.Timer(20.0f, 0L, ms -> ms);
            timer.advanceGameTime(25L);
            timer.advanceRealTime(20L);
            Mc264HudPhases.beginDeltaTrackerFrame(timer);
            try {
                check(Mc264HudPhases.readDeltaTracker(out), "delta: normal frame present");
                checkEq(0.4f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 0)), "delta: normal realtime");
                checkEq(0.5f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 4)), "delta: normal game_time");
                checkEq(0.5f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 8)), "delta: normal partial");
                checkEq(0.5f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 12)), "delta: normal partial ignore_freeze");

                // Mutating the timer mid-frame and nesting must not change the active snapshot.
                timer.advanceGameTime(40L);
                timer.advanceRealTime(40L);
                check(!Mc264HudPhases.beginDeltaTrackerIfAbsent(timer), "delta: ifAbsent skips inside frame");
                Mc264HudPhases.beginDeltaTrackerFrame(net.minecraft.client.DeltaTracker.ONE);
                Mc264HudPhases.endDeltaTrackerFrame();
                byte[] out2 = new byte[HostQueryCodec.DELTA_TRACKER_REPLY_BYTES];
                check(Mc264HudPhases.readDeltaTracker(out2), "delta: still active after inner exit");
                check(java.util.Arrays.equals(out, out2), "delta: identical across repeated reads in same frame");
            } finally {
                Mc264HudPhases.endDeltaTrackerFrame();
            }
            check(!Mc264HudPhases.readDeltaTracker(out), "delta: cleared after frame exit");

            // Paused frame: partial tick stays pinned at pausedDeltaTickResidual (0.8f from 40ms/50ms).
            timer.updatePauseState(true);
            timer.advanceGameTime(50L);
            timer.advanceRealTime(65L);
            Mc264HudPhases.beginDeltaTrackerFrame(timer);
            try {
                check(Mc264HudPhases.readDeltaTracker(out), "delta: paused frame present");
                checkEq(0.5f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 0)), "delta: paused realtime");
                checkEq(0.8f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 8)), "delta: paused partial pinned");
                checkEq(0.8f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 12)), "delta: paused partial ignore_freeze");
            } finally {
                Mc264HudPhases.endDeltaTrackerFrame();
            }
            timer.updatePauseState(false);

            // Tick-freeze frame: partial(false) == 1.0f, partial(true) == residual.
            timer.updateFrozenState(true);
            Mc264HudPhases.beginDeltaTrackerFrame(timer);
            try {
                check(Mc264HudPhases.readDeltaTracker(out), "delta: frozen frame present");
                checkEq(1.0f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 8)), "delta: frozen partial(false) == 1");
                checkEq(0.8f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 12)), "delta: frozen partial(true) == residual");
            } finally {
                Mc264HudPhases.endDeltaTrackerFrame();
            }
            timer.updateFrozenState(false);

            // Low-FPS / long frame (> 7.0 realtime ticks clamps to 0.5f in vanilla DeltaTracker.Timer).
            timer.advanceGameTime(550L); // +500ms = 10.0 ticks
            timer.advanceRealTime(565L); // +500ms = 10.0 ticks -> vanilla returns 0.5f
            Mc264HudPhases.beginDeltaTrackerFrame(timer);
            try {
                check(Mc264HudPhases.readDeltaTracker(out), "delta: long frame present");
                checkEq(0.5f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 0)), "delta: long frame realtime clamped by vanilla");
                checkEq(10.0f, Float.intBitsToFloat(Mc264ServerMenu.le32(out, 4)), "delta: long frame game_time 10 ticks");
            } finally {
                Mc264HudPhases.endDeltaTrackerFrame();
            }

            // -0.0f folds to +0.0f on all four fields.
            Mc264HudPhases.beginDeltaTrackerFrame(new net.minecraft.client.DeltaTracker() {
                @Override public float getGameTimeDeltaTicks() { return -0.0f; }
                @Override public float getGameTimeDeltaPartialTick(boolean ignoreFreeze) { return -0.0f; }
                @Override public float getRealtimeDeltaTicks() { return -0.0f; }
            });
            try {
                check(Mc264HudPhases.readDeltaTracker(out), "delta: -0.0 frame present");
                for (int off = 0; off < 16; off += 4) {
                    checkEq(0, Mc264ServerMenu.le32(out, off), "delta: -0.0 folded to +0.0 at " + off);
                }
            } finally {
                Mc264HudPhases.endDeltaTrackerFrame();
            }

            // Null and non-finite floats on any field are rejected (unavailable).
            Mc264HudPhases.beginDeltaTrackerFrame(null);
            check(!Mc264HudPhases.readDeltaTracker(out), "delta: null tracker unavailable");
            Mc264HudPhases.endDeltaTrackerFrame();
            for (float bad : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
                for (int slot = 0; slot < 4; slot++) {
                    final int s = slot;
                    Mc264HudPhases.beginDeltaTrackerFrame(new net.minecraft.client.DeltaTracker() {
                        @Override public float getRealtimeDeltaTicks() { return s == 0 ? bad : 0.25f; }
                        @Override public float getGameTimeDeltaTicks() { return s == 1 ? bad : 0.25f; }
                        @Override public float getGameTimeDeltaPartialTick(boolean ignoreFreeze) {
                            return (!ignoreFreeze && s == 2) || (ignoreFreeze && s == 3) ? bad : 0.25f;
                        }
                    });
                    check(!Mc264HudPhases.readDeltaTracker(out), "delta: non-finite rejected slot=" + slot + " val=" + bad);
                    Mc264HudPhases.endDeltaTrackerFrame();
                }
            }

            // Standalone ifAbsent + mid-frame reset/clear does not underflow depth.
            check(Mc264HudPhases.beginDeltaTrackerIfAbsent(net.minecraft.client.DeltaTracker.ONE), "delta: ifAbsent enters");
            Mc264HudPhases.reset();
            check(!Mc264HudPhases.readDeltaTracker(out), "delta: reset clears snapshot");
            Mc264HudPhases.endDeltaTrackerFrame();
            check(Mc264HudPhases.beginDeltaTrackerIfAbsent(net.minecraft.client.DeltaTracker.ZERO), "delta: enters cleanly after reset");
            check(Mc264HudPhases.readDeltaTracker(out), "delta: ZERO present");
            Mc264HudPhases.endDeltaTrackerFrame();
            check(!Mc264HudPhases.readDeltaTracker(out), "delta: cleared after standalone exit");
        }

        private static void runTitleStateChecks(Mc264ClientText ct) {
            int op = HostQueryCodec.OP_TITLE_STATE;
            checkEq(54, op, "title: OP_TITLE_STATE == 54");
            checkEq(0, HostQueryCodec.TITLE_STATE_REQ_BYTES, "title: req == 0");
            checkEq(16, HostQueryCodec.TITLE_STATE_REPLY_BYTES, "title: reply == 16");
            byte[] empty = new byte[0];
            byte[] out = new byte[HostQueryCodec.TITLE_STATE_REPLY_BYTES];
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, null, out), "title: reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, empty, null), "title: reject null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, new byte[1], out), "title: reject non-empty in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, empty, new byte[15]), "title: reject short out");

            check(!Mc264HudPhases.readTitleState(null, out), "title: null hud");
            check(!Mc264HudPhases.readTitleState(new Object(), out), "title: unpatched hud");
            HudTitleAccess nullTitle = new HudTitleAccess() {
                @Override public Component marrow$getTitle() { return null; }
                @Override public int marrow$getTitleTime() { return 50; }
                @Override public int marrow$getTitleFadeInTime() { return 10; }
                @Override public int marrow$getTitleStayTime() { return 70; }
                @Override public int marrow$getTitleFadeOutTime() { return 20; }
            };
            check(!Mc264HudPhases.readTitleState(nullTitle, null), "title: null out");
            check(!Mc264HudPhases.readTitleState(nullTitle, new byte[15]), "title: 15B out");
            check(!Mc264HudPhases.readTitleState(nullTitle, out), "title: null title -> false");

            // Bytecode audit: Mc264ItemComponents.handle switches on OP_TITLE_STATE (54).
            try (java.io.InputStream is = Mc264TooltipBridgeTest.class.getResourceAsStream("Mc264ItemComponents.class")) {
                check(is != null, "title: readable Mc264ItemComponents.class");
                var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean hasCase54 = false;
                for (var mm : cm.methods()) {
                    if (!"handle".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) continue;
                    for (var ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.TableSwitchInstruction ts) {
                            for (var c : ts.cases()) {
                                if (c.caseValue() == op) hasCase54 = true;
                            }
                        } else if (ce instanceof java.lang.classfile.instruction.LookupSwitchInstruction ls) {
                            for (var c : ls.cases()) {
                                if (c.caseValue() == op) hasCase54 = true;
                            }
                        }
                    }
                }
                check(hasCase54, "title: Mc264ItemComponents.handle switches on OP_TITLE_STATE (54)");
            } catch (java.io.IOException ioe) {
                throw new AssertionError("title: failed reading Mc264ItemComponents.class", ioe);
            }
        }

        private static void runClientMessageKeyPureChecks() {
            int op = HostQueryCodec.OP_CLIENT_MESSAGE_KEY;
            checkEq(55, op, "msgkey: OP_CLIENT_MESSAGE_KEY == 55");
            checkEq(8, HostQueryCodec.CLIENT_MESSAGE_KEY_REQ_BYTES, "msgkey: req == 8");
            checkEq(4, HostQueryCodec.CLIENT_MESSAGE_KEY_REPLY_HDR_BYTES, "msgkey: hdr == 4");
            checkEq(256, HostQueryCodec.CLIENT_MESSAGE_KEY_MAX_BYTES, "msgkey: max == 256");

            Mc264ClientText ct = new Mc264ClientText(null, null);
            byte[] req = new byte[HostQueryCodec.CLIENT_MESSAGE_KEY_REQ_BYTES];
            byte[] out = new byte[64];
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, null, out), "msgkey: reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, null), "msgkey: reject null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, new byte[7], out), "msgkey: reject 7B in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, new byte[9], out), "msgkey: reject 9B in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, new byte[3]), "msgkey: reject 3B out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, out), "msgkey: seq 0 -> ERR_NOT_FOUND");

            checkEq(0, Mc264ClientText.extractRootTranslationKey(null).length, "msgkey: null component -> empty");
            checkEq(0, Mc264ClientText.extractRootTranslationKey(Component.literal("hello")).length, "msgkey: literal -> empty");
            checkEq(0, Mc264ClientText.extractRootTranslationKey(Component.empty()).length, "msgkey: empty -> empty");
            checkEq(0, Mc264ClientText.extractRootTranslationKey(
                Component.empty().append(Component.empty()).append(Component.literal("x"))).length,
                "i1832: empty wrappers + literal -> empty");

            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.readMessageKey(0L, out), "msgkey: read seq 0");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.readMessageKey(1L, out), "msgkey: read missing");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.readMessageKey(1L, null), "msgkey: read null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.readMessageKey(1L, new byte[3]), "msgkey: read 3B out");

            // Literal message returns 4-byte header with total == 0; evicted past MESSAGE_CAP (256) -> ERR_NOT_FOUND.
            for (long seq = 1L; seq <= Mc264ClientText.MESSAGE_CAP + 1L; seq++) {
                ct.retainMessage(seq, Component.literal("m" + seq), null);
            }
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.readMessageKey(1L, out), "msgkey: seq 1 evicted");
            checkEq(4L, ct.readMessageKey(2L, out), "msgkey: seq 2 literal -> 4B");
            checkEq(0, Mc264ServerMenu.le32(out, 0), "msgkey: seq 2 total == 0");
            checkEq(4L, ct.readMessageKey(257L, out), "msgkey: seq 257 literal -> 4B");
            checkEq(0, Mc264ServerMenu.le32(out, 0), "msgkey: seq 257 total == 0");
            ct.clearMessages();
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.readMessageKey(257L, out), "msgkey: cleared -> ERR_NOT_FOUND");

            // Bytecode audit: Mc264ItemComponents.handle switches on OP_CLIENT_MESSAGE_KEY (55).
            try (java.io.InputStream is = Mc264TooltipBridgeTest.class.getResourceAsStream("Mc264ItemComponents.class")) {
                check(is != null, "msgkey: readable Mc264ItemComponents.class");
                var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean hasCase55 = false;
                for (var mm : cm.methods()) {
                    if (!"handle".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) continue;
                    for (var ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.TableSwitchInstruction ts) {
                            for (var c : ts.cases()) {
                                if (c.caseValue() == op) hasCase55 = true;
                            }
                        } else if (ce instanceof java.lang.classfile.instruction.LookupSwitchInstruction ls) {
                            for (var c : ls.cases()) {
                                if (c.caseValue() == op) hasCase55 = true;
                            }
                        }
                    }
                }
                check(hasCase55, "msgkey: Mc264ItemComponents.handle switches on OP_CLIENT_MESSAGE_KEY (55)");
            } catch (java.io.IOException ioe) {
                throw new AssertionError("msgkey: failed reading Mc264ItemComponents.class", ioe);
            }
        }

        private static void runTabPingTextChecks() {
            Mc264ClientText tab = new Mc264ClientText(null, null);
            int op = HostQueryCodec.OP_SET_TAB_PING_TEXT;
            int hdr = HostQueryCodec.SET_TAB_PING_TEXT_REQ_HDR_BYTES;
            byte[] out = new byte[1];
            byte[] req = new byte[hdr];
            checkEq(56, op, "tab-ping: OP_SET_TAB_PING_TEXT == 56");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, tab.handle(op, null, out), "tab-ping: reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, tab.handle(op, req, null), "tab-ping: reject null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, tab.handle(op, new byte[hdr - 1], out), "tab-ping: reject short in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, tab.handle(op, new byte[hdr + 33], out), "tab-ping: reject >32B text");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, tab.handle(op, req, new byte[0]), "tab-ping: reject short out");
            byte[] badFlags = new byte[hdr];
            badFlags[24] = 2;
            checkEq(HostQueryCodec.ERR_NOT_FOUND, tab.handle(op, badFlags, out), "tab-ping: reject unknown flags");
            byte[] badUtf8 = new byte[hdr + 1];
            badUtf8[hdr] = (byte) 0xFF;
            checkEq(HostQueryCodec.ERR_NOT_FOUND, tab.handle(op, badUtf8, out), "tab-ping: reject bad utf8");
            byte[] badSlot = new byte[hdr];
            badSlot[0] = (byte) 0xFF;
            badSlot[1] = (byte) 0xFF;
            badSlot[2] = (byte) 0xFF;
            badSlot[3] = (byte) 0xFF;
            checkEq(HostQueryCodec.ERR_NOT_FOUND, tab.handle(op, badSlot, out), "tab-ping: reject negative slot");

            // Strict UTF-8 + control character checks.
            checkEq("", Mc264ClientText.decodeValidTabPingText(new byte[0], 0, 0), "tab-ping: empty ok");
            checkEq("42ms", Mc264ClientText.decodeValidTabPingText("42ms".getBytes(java.nio.charset.StandardCharsets.UTF_8), 0, 4), "tab-ping: ascii ok");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { 0x00 }, 0, 1) == null, "tab-ping: NUL rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { 0x0A }, 0, 1) == null, "tab-ping: LF rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { 0x0D }, 0, 1) == null, "tab-ping: CR rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { 0x1F }, 0, 1) == null, "tab-ping: C0 rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { 0x7F }, 0, 1) == null, "tab-ping: DEL rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { (byte) 0xC2, (byte) 0x80 }, 0, 2) == null, "tab-ping: C1 0x80 rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { (byte) 0xC2, (byte) 0x9F }, 0, 2) == null, "tab-ping: C1 0x9F rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { (byte) 0xC0, (byte) 0xAF }, 0, 2) == null, "tab-ping: overlong 2B rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { (byte) 0xE0, (byte) 0x80, (byte) 0xAF }, 0, 3) == null, "tab-ping: overlong 3B rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { (byte) 0xED, (byte) 0xA0, (byte) 0x80 }, 0, 3) == null, "tab-ping: surrogate rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { (byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80 }, 0, 4) == null, "tab-ping: >U+10FFFF rejected");
            check(Mc264ClientText.decodeValidTabPingText(new byte[] { (byte) 0xC3 }, 0, 1) == null, "tab-ping: truncated rejected");
            check(!Mc264ClientText.isValidTabPingText("\uD800"), "tab-ping: unpaired high surrogate rejected");
            check(!Mc264ClientText.isValidTabPingText("\uDC00"), "tab-ping: unpaired low surrogate rejected");
            String ok32 = "0123456789abcdef0123456789abcdef";
            check(Mc264ClientText.isValidTabPingText(ok32), "tab-ping: 32B ok");
            check(!Mc264ClientText.isValidTabPingText(ok32 + "x"), "tab-ping: 33B rejected");

            // Per-slot ownership, highest slot wins, identical update no-op, remove, and 256 cap.
            check(!tab.hasTabPingText(), "tab-ping: initially empty");
            check(!tab.setTabPingText(-1, 1L, 2L, "1ms", -1, 0), "tab-ping: neg slot");
            check(!tab.setTabPingText(com.marrow.hostcore.ClientMediaCodec.MAX_MOD_SLOTS, 1L, 2L, "1ms", -1, 0), "tab-ping: oob slot");
            check(!tab.setTabPingText(1, 1L, 2L, "1ms", -1, 2), "tab-ping: bad flag");
            check(tab.setTabPingText(1, 10L, 20L, "42ms", 0x55FF55FF, HostQueryCodec.TAB_PING_FLAG_NONE), "tab-ping: slot 1 set");
            Mc264ClientText.TabPingEntry e1 = tab.lookupTabPingText(10L, 20L);
            check(e1 != null && "42ms".equals(e1.text()), "tab-ping: slot 1 lookup");
            check(tab.setTabPingText(1, 10L, 20L, "42ms", 0x55FF55FF, HostQueryCodec.TAB_PING_FLAG_NONE), "tab-ping: identical update");
            check(tab.lookupTabPingText(10L, 20L) == e1, "tab-ping: identical update reuses entry");
            check(tab.setTabPingText(5, 10L, 20L, "99ms", 0xFF5555FF, HostQueryCodec.TAB_PING_FLAG_KEEP_BARS), "tab-ping: slot 5 set");
            checkEq("99ms", tab.lookupTabPingText(10L, 20L).text(), "tab-ping: higher slot wins");
            check(tab.setTabPingText(1, 10L, 20L, "40ms", 0x55FF55FF, 0), "tab-ping: lower slot update");
            checkEq("99ms", tab.lookupTabPingText(10L, 20L).text(), "tab-ping: higher slot still wins");
            tab.clearTabPingTextForSlot(5);
            checkEq("40ms", tab.lookupTabPingText(10L, 20L).text(), "tab-ping: clearing slot 5 reveals slot 1");
            check(tab.setTabPingText(1, 10L, 20L, "", 0, 0), "tab-ping: empty removes");
            check(!tab.hasTabPingText() && tab.lookupTabPingText(10L, 20L) == null, "tab-ping: removed");
            for (int i = 0; i < HostQueryCodec.TAB_PING_TEXT_MAX_ENTRIES; i++) {
                check(tab.setTabPingText(1, 0xAAL, i, "1ms", -1, 0), "tab-ping: fill " + i);
            }
            check(tab.setTabPingText(1, 0xAAL, 0, ok32, -1, 1), "tab-ping: update when full");
            check(!tab.setTabPingText(1, 0xAAL, 999, "1ms", -1, 0), "tab-ping: 257th rejected");
            check(tab.setTabPingText(1, 0xAAL, 0, "", 0, 0), "tab-ping: remove when full");
            check(tab.setTabPingText(1, 0xAAL, 999, "2ms", -1, 0), "tab-ping: insert after remove");
            tab.clearTabPingText();
            check(!tab.hasTabPingText(), "tab-ping: clearTabPingText empties");

            // Layout math & overflow safety & inactive fast paths.
            checkEq(13, Mc264HudPhases.tabPingColumnWidth(6, false), "tab-ping: narrow keeps vanilla 13");
            checkEq(28, Mc264HudPhases.tabPingColumnWidth(24, false), "tab-ping: 24px replace -> 28");
            checkEq(40, Mc264HudPhases.tabPingColumnWidth(24, true), "tab-ping: 24px keep bars -> 40");
            checkEq(0, Mc264HudPhases.tabPingExtraWidthFor(13), "tab-ping: extra 0");
            checkEq(15, Mc264HudPhases.tabPingExtraWidthFor(28), "tab-ping: extra 15");
            checkEq(27, Mc264HudPhases.tabPingExtraWidthFor(40), "tab-ping: extra 27");
            checkEq(512, Mc264HudPhases.tabPingExtraWidthFor(Mc264HudPhases.tabPingColumnWidth(Integer.MAX_VALUE, true)),
                "tab-ping: extra clamped without overflow");
            checkEq(75, Mc264HudPhases.tabPingTextX(0, 100, 24, false), "tab-ping: textX replace");
            checkEq(63, Mc264HudPhases.tabPingTextX(0, 100, 24, true), "tab-ping: textX keep bars");
            Mc264HudPhases.setTabPingActive(false);
            checkEq(0, Mc264HudPhases.tabPingExtraWidth(null, null), "tab-ping: inactive extraWidth == 0");
            check(!Mc264HudPhases.onTabPingIcon(null, null, 100, 0, 0, null), "tab-ping: inactive onTabPingIcon == false");
            check(!Mc264HudPhases.onTablistHearts(null, null, 0, 0, 90, 20, 20, false), "tab-hearts: inactive == false");

            // Verify Mc264ItemComponents.handle routes OP_SET_TAB_PING_TEXT (55) and Mc264ClientText has no authlib/reflection.
            try (java.io.InputStream is = Mc264ItemComponents.class.getResourceAsStream("Mc264ItemComponents.class")) {
                check(is != null, "tab-ping: Mc264ItemComponents.class readable");
                boolean hasCase55 = false;
                for (var mm : java.lang.classfile.ClassFile.of().parse(is.readAllBytes()).methods()) {
                    if (!"handle".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) continue;
                    for (var ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.TableSwitchInstruction ts) {
                            for (var c : ts.cases()) {
                                if (c.caseValue() == op) hasCase55 = true;
                            }
                        } else if (ce instanceof java.lang.classfile.instruction.LookupSwitchInstruction ls) {
                            for (var c : ls.cases()) {
                                if (c.caseValue() == op) hasCase55 = true;
                            }
                        }
                    }
                }
                check(hasCase55, "tab-ping: Mc264ItemComponents.handle switches on OP_SET_TAB_PING_TEXT (56)");
            } catch (java.io.IOException ioe) {
                throw new AssertionError("tab-ping: failed reading Mc264ItemComponents.class", ioe);
            }
        }

        private static void runHideSidebarCharsChecks() {
            Mc264ClientText sidebar = new Mc264ClientText(null, null);
            int op = HostQueryCodec.OP_HIDE_SIDEBAR_CHARS;
            byte[] req = new byte[HostQueryCodec.HIDE_SIDEBAR_CHARS_REQ_BYTES];
            byte[] out = new byte[1];
            checkEq(HostQueryCodec.ERR_NOT_FOUND, sidebar.handle(op, null, out), "sidebar-hide: reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, sidebar.handle(op, req, null), "sidebar-hide: reject null out");
            for (int len : new int[] {0, 8, 11, 13}) {
                checkEq(HostQueryCodec.ERR_NOT_FOUND, sidebar.handle(op, new byte[len], out),
                    "sidebar-hide: reject request of " + len);
            }
            checkEq(HostQueryCodec.ERR_NOT_FOUND, sidebar.handle(op, req, new byte[0]), "sidebar-hide: reject short out");

            // Scalar-value and ownerSlot validation (including UTF-16 surrogates 0xD800..0xDFFF).
            check(sidebar.hideSidebarChars(1, 0xE000, 0xE001), "sidebar-hide: valid BMP PUA range accepted");
            check(sidebar.hideSidebarChars(1, 0xE000, 0xE001), "sidebar-hide: duplicate same-slot range deduplicated");
            check(sidebar.hideSidebarChars(1, 0x1F600, 0x10FFFF), "sidebar-hide: supplementary range accepted");
            check(!sidebar.hideSidebarChars(1, 0xE001, 0xE000), "sidebar-hide: reversed range refused");
            check(!sidebar.hideSidebarChars(1, -1, 0), "sidebar-hide: negative first refused");
            check(!sidebar.hideSidebarChars(1, 0, -1), "sidebar-hide: negative last refused");
            check(!sidebar.hideSidebarChars(1, 0xE000, Character.MAX_CODE_POINT + 1), "sidebar-hide: >MAX_CODE_POINT refused");
            check(!sidebar.hideSidebarChars(1, 0xD800, 0xD800), "sidebar-hide: high surrogate refused");
            check(!sidebar.hideSidebarChars(1, 0xDFFF, 0xDFFF), "sidebar-hide: low surrogate refused");
            check(!sidebar.hideSidebarChars(1, 0xD7FF, 0xD800), "sidebar-hide: range ending in surrogate refused");
            check(!sidebar.hideSidebarChars(1, 0xDFFF, 0xE000), "sidebar-hide: range starting in surrogate refused");
            check(!sidebar.hideSidebarChars(1, 0xD000, 0xE000), "sidebar-hide: range spanning surrogates refused");
            check(!sidebar.hideSidebarChars(-1, 0xE000, 0xE000), "sidebar-hide: negative slot refused");
            check(!sidebar.hideSidebarChars(com.marrow.hostcore.ClientMediaCodec.MAX_MOD_SLOTS, 0xE000, 0xE000),
                "sidebar-hide: OOB slot refused");
            check(!sidebar.hidesSidebarChars(), "sidebar-hide: queued range waits for next frame");

            net.minecraft.network.chat.Style bold = net.minecraft.network.chat.Style.EMPTY.withBold(true);
            net.minecraft.util.FormattedCharSequence passthrough =
                net.minecraft.util.FormattedCharSequence.forward("ok", net.minecraft.network.chat.Style.EMPTY);
            check(sidebar.filterSidebarLine(passthrough) == passthrough,
                "sidebar-hide: inactive frame returns sequence unchanged");
            check(sidebar.filterSidebarLine(null) == net.minecraft.util.FormattedCharSequence.EMPTY,
                "sidebar-hide: null sequence returns EMPTY");

            sidebar.beginFrame();
            check(sidebar.hidesSidebarChars(), "sidebar-hide: beginFrame activates queued ranges");
            net.minecraft.util.FormattedCharSequence line =
                sidebar.filterSidebarLine(net.minecraft.util.FormattedCharSequence.forward("\uE001a\uE000b\uE002", bold));
            // Real UTF-16 surrogate pair for U+1F600 through FormattedCharSequence.forward.
            net.minecraft.util.FormattedCharSequence supp =
                sidebar.filterSidebarLine(net.minecraft.util.FormattedCharSequence.forward("x\uD83D\uDE00y", bold));
            // Next frame replaces active ranges; already-built sequences keep their immutable snapshot.
            sidebar.beginFrame();
            check(!sidebar.hidesSidebarChars(), "sidebar-hide: ranges last one frame");
            StringBuilder shown = new StringBuilder();
            java.util.List<Integer> positions = new java.util.ArrayList<>();
            boolean[] stylesOk = { true };
            line.accept((pos, style, cp) -> {
                positions.add(pos);
                if (!style.isBold()) stylesOk[0] = false;
                return shown.appendCodePoint(cp) != null;
            });
            checkEq("ab\uE002", shown.toString(), "sidebar-hide: hidden BMP chars omitted on deferred draw");
            checkEq(List.of(0, 1, 2), positions, "sidebar-hide: surviving positions re-indexed from 0");
            check(stylesOk[0], "sidebar-hide: style preserved");
            StringBuilder suppShown = new StringBuilder();
            supp.accept((pos, style, cp) -> suppShown.appendCodePoint(cp) != null);
            checkEq("xy", suppShown.toString(), "sidebar-hide: hidden supplementary surrogate pair omitted");

            // Per-slot ownership: clearing slot 1 keeps slot 2's identical and distinct ranges (active and queued).
            check(sidebar.hideSidebarChars(1, 0xE000, 0xE000), "sidebar-hide: slot 1 shared");
            check(sidebar.hideSidebarChars(1, 0xE001, 0xE001), "sidebar-hide: slot 1 unique");
            check(sidebar.hideSidebarChars(2, 0xE000, 0xE000), "sidebar-hide: slot 2 shared");
            check(sidebar.hideSidebarChars(2, 0xE002, 0xE002), "sidebar-hide: slot 2 unique");
            sidebar.beginFrame();
            check(sidebar.hideSidebarChars(1, 0xE010, 0xE010), "sidebar-hide: slot 1 queued");
            check(sidebar.hideSidebarChars(2, 0xE011, 0xE011), "sidebar-hide: slot 2 queued");
            sidebar.clearSidebarHiddenForSlot(1);
            StringBuilder afterSlot1 = new StringBuilder();
            sidebar.filterSidebarLine(net.minecraft.util.FormattedCharSequence.forward(
                "\uE000\uE001\uE002z", net.minecraft.network.chat.Style.EMPTY))
                .accept((pos, style, cp) -> afterSlot1.appendCodePoint(cp) != null);
            checkEq("\uE001z", afterSlot1.toString(), "sidebar-hide: clearing slot 1 preserves slot 2 active ranges");
            sidebar.beginFrame();
            StringBuilder nextAfterSlot1 = new StringBuilder();
            sidebar.filterSidebarLine(net.minecraft.util.FormattedCharSequence.forward(
                "\uE010\uE011z", net.minecraft.network.chat.Style.EMPTY))
                .accept((pos, style, cp) -> nextAfterSlot1.appendCodePoint(cp) != null);
            checkEq("\uE010z", nextAfterSlot1.toString(), "sidebar-hide: clearing slot 1 preserves slot 2 queued ranges");
            sidebar.clearSidebarHiddenForSlot(2);
            check(!sidebar.hidesSidebarChars(), "sidebar-hide: clearing last owner deactivates filter");

            // 64-range cap (distinct ranges, plus same-slot duplicate still succeeds at cap).
            for (int i = 0; i < Mc264ClientText.SIDEBAR_HIDDEN_RANGES_MAX; i++) {
                check(sidebar.hideSidebarChars(3, 0xE000 + i, 0xE000 + i), "sidebar-hide: range fits up to max");
            }
            check(sidebar.hideSidebarChars(3, 0xE000, 0xE000), "sidebar-hide: duplicate fits at cap");
            check(!sidebar.hideSidebarChars(3, 0xE100, 0xE100), "sidebar-hide: range count is bounded at 64");

            // clearSidebarHidden clears both active and queued next-frame ranges.
            sidebar.beginFrame();
            check(sidebar.hideSidebarChars(3, 0xE000, 0xE000), "sidebar-hide: queue range for next frame");
            sidebar.clearSidebarHidden();
            check(!sidebar.hidesSidebarChars(), "sidebar-hide: clearSidebarHidden drops active ranges");
            sidebar.beginFrame();
            check(!sidebar.hidesSidebarChars(), "sidebar-hide: clearSidebarHidden drops queued ranges");
        }

        private static void runPlayerSkinChecks(Mc264ClientText ct) {
            int op = HostQueryCodec.OP_PLAYER_SKIN;
            byte[] req = new byte[Mc264PlayerSkins.REQ_BYTES];
            byte[] out = new byte[Mc264PlayerSkins.REPLY_BYTES];
            check(Mc264PlayerSkins.isRequest(req, out), "skin: valid request");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, null, out), "skin: reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, null), "skin: reject null out");
            for (int len : new int[] {0, 15, 17}) {
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, new byte[len], out), "skin: reject request of " + len);
            }
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, new byte[out.length - 1]), "skin: reject short out");

            check(Mc264PlayerSkins.isValidSourceDims(64, 64), "skin: 64x64 valid");
            check(Mc264PlayerSkins.isValidSourceDims(64, 32), "skin: 64x32 valid");
            check(Mc264PlayerSkins.isValidSourceDims(4096, 4096), "skin: 4096x4096 valid");
            check(!Mc264PlayerSkins.isValidSourceDims(0, 64), "skin: 0 width rejected");
            check(!Mc264PlayerSkins.isValidSourceDims(64, -1), "skin: negative height rejected");
            check(!Mc264PlayerSkins.isValidSourceDims(4097, 64), "skin: oversized width rejected");

            byte[] rgba = new byte[Mc264PlayerSkins.PIXEL_BYTES];
            rgba[0] = 7;
            rgba[rgba.length - 1] = 9;
            checkEq(HostQueryCodec.ERR_NOT_FOUND, Mc264PlayerSkins.reply(null, true, out), "skin: no pixels yet");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, Mc264PlayerSkins.reply(new byte[0], true, out), "skin: failed copy");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, Mc264PlayerSkins.reply(rgba, true, new byte[10]), "skin: short reply buf");
            checkEq(0, (int) out[0], "skin: nothing written without pixels");
            checkEq((long) out.length, Mc264PlayerSkins.reply(rgba, true, out), "skin: reply length");
            check(out[0] == Mc264PlayerSkins.MODEL_SLIM && out[1] == 7 && out[out.length - 1] == 9, "skin: slim reply");
            Mc264PlayerSkins.reply(rgba, false, out);
            checkEq(Mc264PlayerSkins.MODEL_WIDE, (int) out[0], "skin: wide reply");

            // Only listed tab-list players and the signed-in account; any other or null UUID starts nothing.
            java.util.UUID account = new java.util.UUID(1L, 2L);
            java.util.UUID other = new java.util.UUID(3L, 4L);
            int[] ownReads = {0};
            java.util.function.Supplier<String> own = () -> {
                ownReads[0]++;
                return "own";
            };
            check(Mc264PlayerSkins.select(null, null, account, own) == null, "skin: null uuid");
            check(Mc264PlayerSkins.select(other, null, account, own) == null, "skin: unknown uuid has no skin");
            check(Mc264PlayerSkins.select(other, null, null, own) == null, "skin: no account");
            checkEq("tab", Mc264PlayerSkins.select(other, () -> "tab", account, own), "skin: tab list player");
            checkEq("tab", Mc264PlayerSkins.select(account, () -> "tab", account, own), "skin: tab list entry comes first");
            checkEq(0, ownReads[0], "skin: own lookup untouched for other players");
            checkEq("own", Mc264PlayerSkins.select(account, null, account, own), "skin: signed-in account");

            // Startup profile is only read once done, starts at most once, and resets on clear().
            int[] starts = {0};
            java.util.function.Function<Object, java.util.function.Supplier<String>> start = result -> {
                starts[0]++;
                return () -> "skin of " + result;
            };
            java.util.concurrent.CompletableFuture<Object> profile = new java.util.concurrent.CompletableFuture<>();
            Mc264PlayerSkins.OwnLookup<String> lookup = new Mc264PlayerSkins.OwnLookup<>();
            check(lookup.get(null, start) == null && lookup.get(profile, start) == null, "skin: unfinished profile");
            check(!profile.isDone(), "skin: reading does not complete the profile");
            checkEq(0, starts[0], "skin: unfinished profile starts nothing");
            profile.complete("me");
            for (int i = 0; i < 3; i++) {
                checkEq("skin of me", lookup.get(profile, start), "skin: finished profile");
            }
            checkEq(1, starts[0], "skin: repeated reads start one lookup");
            lookup.clear();
            checkEq("skin of me", lookup.get(profile, start), "skin: clear resets own lookup");
            checkEq(2, starts[0], "skin: restarts once after clear");

            Mc264PlayerSkins.OwnLookup<String> failed = new Mc264PlayerSkins.OwnLookup<>();
            Mc264PlayerSkins.OwnLookup<String> cancelled = new Mc264PlayerSkins.OwnLookup<>();
            Mc264PlayerSkins.OwnLookup<String> missing = new Mc264PlayerSkins.OwnLookup<>();
            Mc264PlayerSkins.OwnLookup<String> noLookup = new Mc264PlayerSkins.OwnLookup<>();
            java.util.concurrent.CompletableFuture<Object> cfCancel = new java.util.concurrent.CompletableFuture<>();
            cfCancel.cancel(true);
            int[] nullStarts = {0};
            for (int i = 0; i < 3; i++) {
                check(failed.get(java.util.concurrent.CompletableFuture.failedFuture(new RuntimeException("offline")), start) == null,
                    "skin: failed profile");
                check(cancelled.get(cfCancel, start) == null, "skin: cancelled profile");
                check(missing.get(java.util.concurrent.CompletableFuture.completedFuture(null), start) == null,
                    "skin: missing profile");
                check(noLookup.get(profile, result -> {
                    nullStarts[0]++;
                    return null;
                }) == null, "skin: failed lookup");
            }
            checkEq(2, starts[0], "skin: failed, cancelled, and missing profiles start nothing");
            checkEq(1, nullStarts[0], "skin: a failed lookup is not repeated");

            // Bounded cache with atomic generation, transient cancel, and stale-generation drop.
            Mc264PlayerSkins.PixelCache<Integer> cache = new Mc264PlayerSkins.PixelCache<>();
            checkEq(-1L, cache.begin(null), "skin: null key rejected");
            for (int i = 0; i < Mc264PlayerSkins.MAX_IN_FLIGHT; i++) {
                check(cache.begin(i) == 0L && cache.begin(i) == -1L, "skin: a copy starts once");
            }
            checkEq(-1L, cache.begin(100), "skin: copies in flight are bounded");
            cache.cancel(0, 0L);
            check(cache.get(0) == null && cache.begin(0) == 0L, "skin: cancel allows retry without poisoning");
            cache.finish(0, 0L, rgba);
            check(cache.get(0) == rgba && cache.begin(0) == -1L, "skin: cached skin not copied again");
            check(cache.begin(100) == 0L, "skin: finished copy makes room");
            long before = cache.generation();
            cache.clear();
            long after = cache.begin(1);
            check(cache.get(0) == null && after == before + 1L, "skin: clear drops pixels and in-flight");
            cache.finish(1, before, rgba);
            check(cache.get(1) == null, "skin: stale copy from before clear is dropped");
            cache.cancel(1, before);
            checkEq(-1L, cache.begin(1), "skin: stale cancel does not drop current in-flight");
            cache.finish(1, after, new byte[0]);
            checkEq(-1L, cache.begin(1), "skin: failed copy is not retried every frame");
            for (int i = 0; i < Mc264PlayerSkins.MAX_CACHED; i++) {
                cache.finish(200 + i, cache.generation(), rgba);
            }
            check(cache.get(1) == null && cache.get(200) == rgba, "skin: LRU skin evicted");

            // Disconnect (clearMessages), resource reload, and closeSkins all advance generation.
            long g = ct.skins().generation();
            ct.clearMessages();
            checkEq(g + 1L, ct.skins().generation(), "skin: clearMessages drops pixels");
            ct.onResourcesReloaded();
            checkEq(g + 2L, ct.skins().generation(), "skin: resource reload drops pixels");
            ct.closeSkins(false);
            checkEq(g + 3L, ct.skins().generation(), "skin: closeSkins drops pixels");
        }

        private static void runClientOptionChecks(Mc264ClientText ct) {
            int op = HostQueryCodec.OP_CLIENT_OPTION;
            byte[] req = new byte[Mc264ClientOptions.REQ_HDR_BYTES + 3];
            req[16] = 'f';
            req[17] = 'o';
            req[18] = 'v';
            byte[] out = new byte[64];
            check(Mc264ClientOptions.isRequest(req), "opt: valid read request");
            byte[] nulName = new byte[Mc264ClientOptions.REQ_HDR_BYTES + 3];
            check(!Mc264ClientOptions.isRequest(nulName), "opt: reject NUL bytes in name");
            for (byte badChar : new byte[] { '\n', '\r', ':', '.', '/', ' ', (byte) 0x80 }) {
                byte[] bad = req.clone();
                bad[17] = badChar;
                check(!Mc264ClientOptions.isRequest(bad), "opt: reject invalid name byte " + (badChar & 0xFF));
            }
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, null, out), "opt: reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, null), "opt: reject null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, new byte[19]), "opt: reject short out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, new byte[Mc264ClientOptions.REQ_HDR_BYTES], out),
                "opt: reject empty name");
            byte[] tooLong = new byte[Mc264ClientOptions.REQ_HDR_BYTES + Mc264ClientOptions.NAME_MAX_BYTES + 1];
            java.util.Arrays.fill(tooLong, Mc264ClientOptions.REQ_HDR_BYTES, tooLong.length, (byte) 'a');
            check(!Mc264ClientOptions.isRequest(tooLong), "opt: reject name > 64 B");
            for (int r = 0; r < 16; r++) {
                byte[] bad = req.clone();
                bad[r] = 2;
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, bad, out), "opt: reject read header byte " + r);
            }
            byte[] writeReq = req.clone();
            writeReq[0] = 1;
            writeReq[8] = 1;
            check(Mc264ClientOptions.isRequest(writeReq), "opt: write request allows payload in bytes 8..15");

            // Position validation.
            check(Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_SLIDER, 0, 0.0), "opt: slider 0");
            check(Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_SLIDER, 0, 0.5), "opt: slider 0.5");
            check(Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_SLIDER, 0, 1.0), "opt: slider 1");
            check(!Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_SLIDER, 0, Double.NaN), "opt: slider NaN");
            check(!Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_SLIDER, 0, Double.POSITIVE_INFINITY), "opt: slider +Inf");
            check(!Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_SLIDER, 0, Double.NEGATIVE_INFINITY), "opt: slider -Inf");
            check(!Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_SLIDER, 0, -0.01), "opt: slider < 0");
            check(!Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_SLIDER, 0, 1.01), "opt: slider > 1");
            check(Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_CHOICE, 3, 2.0), "opt: choice last");
            check(!Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_CHOICE, 3, 3.0), "opt: choice oob");
            check(!Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_CHOICE, 0, 0.0), "opt: choice empty");
            check(!Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_TOGGLE, 2, 0.5), "opt: toggle frac");
            check(!Mc264ClientOptions.accepts(Mc264ClientOptions.KIND_TOGGLE, 3, 1.0), "opt: toggle bad count");
            check(!Mc264ClientOptions.accepts(99, 2, 0.0), "opt: unknown kind");

            // Excluded security/privacy/telemetry/fingerprinting/backend keys.
            for (String blocked : List.of(
                "chatLinksPrompt", "chatLinks", "onlyShowSecureChat", "skipMultiplayerWarning",
                "telemetryOptInExtra", "allowServerListing", "hideMatchedNames", "operatorItemsTab",
                "realmsNotifications", "lastServer", "soundDevice", "resourcePacks",
                "incompatibleResourcePacks", "key_key.jump", "syncChunkWrites", "useNativeTransport",
                "glDebugVerbosity", "version", "joinedFirstServer", "onboardAccessibility",
                "logIps", "allowCursorChanges", "fullscreenResolution", "overrideWidth",
                "overrideHeight", "hideServerAddress", "sharePresence", "inGameNotification",
                "quitShortcuts", "preferredGraphicsBackend", "preferDXGIPresent", "saveChatDrafts",
                "lang", "tutorialStep", "startedCleanly", "debugGuiScale"
            )) {
                check(!Mc264ClientOptions.isAllowed(blocked), "opt: excluded not readable: " + blocked);
                check(!Mc264ClientOptions.isSettable(blocked, false), "opt: excluded not writable: " + blocked);
            }
            // Read-only keys.
            for (String ro : List.of("hideLightningFlashes", "chatVisibility", "reducedDebugInfo", "narratorHotkey", "highContrast")) {
                check(Mc264ClientOptions.isAllowed(ro), "opt: read-only readable: " + ro);
                check(!Mc264ClientOptions.isSettable(ro, false), "opt: read-only not writable: " + ro);
            }
            // Headless-blocked writes.
            for (String hl : Mc264ClientOptions.HEADLESS_READ_ONLY_OPTIONS) {
                check(Mc264ClientOptions.isSettable(hl, false), "opt: writable non-headless: " + hl);
                check(!Mc264ClientOptions.isSettable(hl, true), "opt: refused headless: " + hl);
            }
            check(Mc264ClientOptions.isSettable("fov", true), "opt: fov writable headless");
            check(java.util.Collections.disjoint(Mc264ClientOptions.WRITABLE_OPTIONS, Mc264ClientOptions.READ_ONLY_OPTIONS),
                "opt: writable and read-only sets are disjoint");

            // Exact Java <-> Blood allowlist parity against packages/sdk/client_option.blood.
            Path bloodFile = Path.of("packages", "sdk", "client_option.blood");
            if (Files.isRegularFile(bloodFile)) {
                try {
                    String src = Files.readString(bloodFile, StandardCharsets.UTF_8);
                    checkEq(Mc264ClientOptions.READ_ONLY_OPTIONS, extractBloodMatchKeys(src, "client_option_is_read_only"),
                        "opt: Java/Blood READ_ONLY_OPTIONS parity");
                    checkEq(Mc264ClientOptions.WRITABLE_OPTIONS, extractBloodMatchKeys(src, "client_option_is_writable"),
                        "opt: Java/Blood WRITABLE_OPTIONS parity");
                } catch (java.io.IOException ioe) {
                    throw new AssertionError("FAIL: reading client_option.blood", ioe);
                }
            }

            // Reply encoding, UTF-8 truncation, and -0.0 normalization.
            byte[] reply = new byte[22];
            checkEq(22L, Mc264ClientOptions.reply(reply, Mc264ClientOptions.KIND_CHOICE, 3, -0.0, "caption"),
                "opt: caption cut to buffer");
            ByteBuffer b = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(Mc264ClientOptions.KIND_CHOICE, b.getInt(), "opt: reply kind");
            checkEq(3, b.getInt(), "opt: reply count");
            checkEq(0L, b.getLong(), "opt: -0.0 normalized to +0.0 bits");
            checkEq(7, b.getInt(), "opt: reply full text_len");
            checkEq("ca", new String(reply, 20, 2, StandardCharsets.UTF_8), "opt: caption prefix");
            checkEq(21L, Mc264ClientOptions.reply(new byte[22], Mc264ClientOptions.KIND_TOGGLE, 2, 1.0, "a\u00e9"),
                "opt: caption cut on UTF-8 boundary");
        }

        private static java.util.Set<String> extractBloodMatchKeys(String src, String fnName) {
            int start = src.indexOf("pub fn " + fnName + "(");
            if (start < 0) {
                throw new AssertionError("FAIL: missing " + fnName);
            }
            int end = src.indexOf("_ => false,", start);
            if (end < 0) {
                throw new AssertionError("FAIL: missing wildcard in " + fnName);
            }
            java.util.Set<String> keys = new java.util.HashSet<>();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([A-Za-z0-9_]+)\"\\s*=>\\s*true").matcher(src.substring(start, end));
            while (m.find()) {
                keys.add(m.group(1));
            }
            return keys;
        }

        private static void runIssue3737SidebarMirrorChecks() {
            int keep = com.marrow.hostcore.HudBridgeCodec.SIDEBAR_MAX_LINES - 1;
            net.minecraft.world.scores.PlayerScoreEntry[] scratch =
                new net.minecraft.world.scores.PlayerScoreEntry[keep];

            // 1. Bounded top-15 selection matches full ArrayList.sort (including hidden rows and ties).
            for (int n : new int[] { 0, 1, 15, 16, 64, 256, 1024, 4096 }) {
                Scoreboard sb = new Scoreboard();
                var obj = sb.addObjective("ranks",
                    net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                    Component.literal("Ranks"),
                    net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER,
                    false, null);
                java.util.Random rng = new java.util.Random(3737L + n);
                for (int i = 0; i < n; i++) {
                    String name = (i % 17 == 16 ? "#hid" : "p") + i;
                    sb.getOrCreatePlayerScore(net.minecraft.world.scores.ScoreHolder.forNameOnly(name), obj)
                        .set(rng.nextInt(50));
                }
                var raw = sb.listPlayerScores(obj);
                java.util.ArrayList<net.minecraft.world.scores.PlayerScoreEntry> ref = new java.util.ArrayList<>(raw.size());
                for (var e : raw) {
                    if (e != null && !e.isHidden()) ref.add(e);
                }
                ref.sort(Mc264Adapter.SIDEBAR_SCORE_ORDER);
                int expectCount = Math.min(ref.size(), keep);

                long[] cmps = new long[1];
                java.util.Comparator<net.minecraft.world.scores.PlayerScoreEntry> counting = (a, b) -> {
                    cmps[0]++;
                    return Mc264Adapter.SIDEBAR_SCORE_ORDER.compare(a, b);
                };
                int gotCount = Mc264Adapter.selectTopSidebarScores(raw, scratch, keep, counting);
                checkEq(expectCount, gotCount, "i3737: count n=" + n);
                for (int i = 0; i < gotCount; i++) {
                    check(scratch[i].equals(ref.get(i)), "i3737: entry parity n=" + n + " i=" + i);
                    scratch[i] = null;
                }
                if (n == 4096) {
                    check(cmps[0] < 8192L, "i3737: bounded comparisons at 4096, got " + cmps[0]);
                }
            }

            // Case-insensitive owner tie stability matches List.sort.
            var tieList = java.util.Arrays.asList(
                new net.minecraft.world.scores.PlayerScoreEntry("Alpha", 10, null, null),
                null,
                new net.minecraft.world.scores.PlayerScoreEntry("alpha", 10, null, null),
                new net.minecraft.world.scores.PlayerScoreEntry("#secret", 999, null, null),
                new net.minecraft.world.scores.PlayerScoreEntry("ALPHA", 10, null, null)
            );
            int tc = Mc264Adapter.selectTopSidebarScores(tieList, scratch, 2, Mc264Adapter.SIDEBAR_SCORE_ORDER);
            checkEq(2, tc, "i3737: tie limit 2");
            checkEq("Alpha", scratch[0].owner(), "i3737: tie first preserved");
            checkEq("alpha", scratch[1].owner(), "i3737: tie second preserved");
            checkEq(0, Mc264Adapter.selectTopSidebarScores(tieList, scratch, 0, Mc264Adapter.SIDEBAR_SCORE_ORDER),
                "i3737: limit 0 returns 0");

            // 2. SidebarMirrorState dirty-tracking, invalidation, and retry-on-failure.
            Scoreboard sb = new Scoreboard();
            var obj = sb.addObjective("live",
                net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                Component.literal("Title1"),
                net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER,
                false, null);
            sb.getOrCreatePlayerScore(net.minecraft.world.scores.ScoreHolder.forNameOnly("alice"), obj).set(10);
            var team = sb.addPlayerTeam("red");
            team.setPlayerPrefix(Component.literal("[R] "));
            sb.addPlayerToTeam("alice", team);

            Mc264Adapter.SidebarMirrorState state = new Mc264Adapter.SidebarMirrorState();
            byte[] buf = new byte[com.marrow.hostcore.HudBridgeCodec.MHD1_MAX_RECORD_BYTES];
            Object lang1 = new Object();
            Object lang2 = new Object();
            int[] publishes = new int[1];
            boolean[] allowPublish = new boolean[] { false };
            java.util.List<List<Component>> retained = new java.util.ArrayList<>();
            java.util.function.IntPredicate pub = len -> {
                if (!allowPublish[0]) return false;
                publishes[0]++;
                return true;
            };

            // Failed publish stays dirty and retries next tick.
            check(state.sync(sb, obj, lang1, buf, pub, retained::add), "i3737: first attempt ran");
            checkEq(0, publishes[0], "i3737: failed publish not counted");
            check(state.needsSync(sb, obj, lang1), "i3737: stays dirty after failed publish");

            allowPublish[0] = true;
            check(state.sync(sb, obj, lang1, buf, pub, retained::add), "i3737: retry ran");
            checkEq(1, publishes[0], "i3737: retry published");
            checkEq("[R] alice", retained.get(retained.size() - 1).get(1).getString(), "i3737: team prefix formatted");

            // Unchanged ticks skip completely.
            check(!state.needsSync(sb, obj, lang1), "i3737: clean after publish");
            check(!state.sync(sb, obj, lang1, buf, pub, retained::add), "i3737: unchanged tick skipped");
            checkEq(1, publishes[0], "i3737: no duplicate publish");

            // Score change + markDirty() rebuilds and publishes.
            sb.getOrCreatePlayerScore(net.minecraft.world.scores.ScoreHolder.forNameOnly("bob"), obj).set(50);
            state.markDirty();
            check(state.sync(sb, obj, lang1, buf, pub, retained::add), "i3737: dirty rebuild ran");
            checkEq(2, publishes[0], "i3737: new leader published");
            checkEq("bob", retained.get(retained.size() - 1).get(1).getString(), "i3737: bob is first");

            // Team formatting change + markDirty() rebuilds and publishes.
            team.setPlayerPrefix(Component.literal("[RED] "));
            state.markDirty();
            check(state.sync(sb, obj, lang1, buf, pub, retained::add), "i3737: team change rebuild ran");
            checkEq(3, publishes[0], "i3737: team change published");

            // Title change and Language instance change invalidate without explicit markDirty().
            obj.setDisplayName(Component.literal("Title2"));
            check(state.needsSync(sb, obj, lang1), "i3737: title change invalidates");
            check(state.sync(sb, obj, lang1, buf, pub, retained::add), "i3737: title rebuild ran");
            checkEq(4, publishes[0], "i3737: title change published");

            check(state.needsSync(sb, obj, lang2), "i3737: language change invalidates");
            check(state.sync(sb, obj, lang2, buf, pub, retained::add), "i3737: language rebuild ran");
            checkEq(4, publishes[0], "i3737: identical bytes not republished on lang change");
            check(!state.needsSync(sb, obj, lang2), "i3737: clean after lang rebuild");

            // Clearing objective retries on failed publish, then clears cleanly.
            allowPublish[0] = false;
            check(state.sync(null, null, null, buf, pub, retained::add), "i3737: clear attempted");
            check(state.isNonEmpty() && state.needsSync(null, null, null), "i3737: failed clear retries");
            allowPublish[0] = true;
            check(state.sync(null, null, null, buf, pub, retained::add), "i3737: clear retry ran");
            check(!state.isNonEmpty() && !state.needsSync(null, null, null), "i3737: cleared and clean");
            check(retained.get(retained.size() - 1).isEmpty(), "i3737: retained sidebar cleared");
        }

        private static void runScoreboardChecks(Mc264ClientText ct) {
            byte[] out = new byte[64];
            byte[] req = new byte[Mc264ClientText.REQ_BYTES];
            int op = HostQueryCodec.OP_SCOREBOARD;
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, null, out), "scores reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, null), "scores reject null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, new byte[15], out), "scores reject short in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, new byte[3]), "scores reject short out");
            for (int r : new int[] { 1, 2, 3, 8, 15 }) {
                byte[] bad = new byte[Mc264ClientText.REQ_BYTES];
                bad[r] = 1;
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, bad, out), "scores reject nonzero byte " + r);
            }
            req[0] = (byte) Mc264ClientText.SCOREBOARD_SLOT_COUNT;
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(op, req, out), "scores reject slot 19");

            // #2663: OP_SCOREBOARD_PAGE request validation, slicing, and same-frame cache.
            int pop = HostQueryCodec.OP_SCOREBOARD_PAGE;
            byte[] preq = new byte[HostQueryCodec.SCOREBOARD_PAGE_REQ_BYTES];
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(pop, null, out), "score_page reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(pop, preq, null), "score_page reject null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(pop, new byte[15], out), "score_page reject short in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(pop, preq, new byte[11]), "score_page reject short out");
            for (int r : new int[] { 1, 2, 3, 12, 15 }) {
                byte[] bad = new byte[HostQueryCodec.SCOREBOARD_PAGE_REQ_BYTES];
                bad[r] = 1;
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(pop, bad, out), "score_page reject nonzero byte " + r);
            }
            preq[0] = (byte) Mc264ClientText.SCOREBOARD_SLOT_COUNT;
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(pop, preq, out), "score_page reject slot 19");


            // Slice 4,096 synthetic 16-byte owners (98,316 B) across 2 full-row pages.
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream(98316);
            byte[] h8 = new byte[8];
            com.marrow.hostcore.PlayerOpsCodec.putLe32(h8, 0, 4096);
            com.marrow.hostcore.PlayerOpsCodec.putLe32(h8, 4, 4);
            baos.writeBytes(h8);
            baos.writeBytes("wins".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for (int i = 100000; i < 104096; i++) {
                byte[] nm = ("Racer00000" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                com.marrow.hostcore.PlayerOpsCodec.putLe32(h8, 0, 104096 - i);
                com.marrow.hostcore.PlayerOpsCodec.putLe32(h8, 4, nm.length);
                baos.writeBytes(h8);
                baos.writeBytes(nm);
            }
            byte[] big = baos.toByteArray();
            byte[] pbuf = new byte[65536];
            long r1 = Mc264ClientText.writeScorePageReply(big, 0L, pbuf, HostQueryCodec.SCOREBOARD_PAGE_MAX_BYTES);
            checkEq(HostQueryCodec.SCOREBOARD_PAGE_STATUS_OK, Mc264ServerMenu.le32(pbuf, 0), "score_page p1 ok");
            int next1 = Mc264ServerMenu.le32(pbuf, 8);
            checkEq(2729, next1, "score_page p1 next=2729");
            checkEq(12L + 12 + 2729 * 24, r1, "score_page p1 bytes");
            long r2 = Mc264ClientText.writeScorePageReply(big, next1, pbuf, HostQueryCodec.SCOREBOARD_PAGE_MAX_BYTES);
            checkEq(HostQueryCodec.SCOREBOARD_PAGE_STATUS_OK, Mc264ServerMenu.le32(pbuf, 0), "score_page p2 ok");
            checkEq(4096, Mc264ServerMenu.le32(pbuf, 8), "score_page p2 next=4096");
            checkEq(12L + 12 + 1367 * 24, r2, "score_page p2 bytes");
            // Exact boundary, split row, too small, end, out-of-range, absent.
            Mc264ClientText.writeScorePageReply(big, 0L, pbuf, 60);
            checkEq(2, Mc264ServerMenu.le32(pbuf, 8), "score_page exact 2 rows");
            Mc264ClientText.writeScorePageReply(big, 0L, pbuf, 59);
            checkEq(1, Mc264ServerMenu.le32(pbuf, 8), "score_page split -> 1 row");
            checkEq(12L, Mc264ClientText.writeScorePageReply(big, 0L, pbuf, 35), "score_page too small len");
            checkEq(HostQueryCodec.SCOREBOARD_PAGE_STATUS_TOO_SMALL, Mc264ServerMenu.le32(pbuf, 0), "score_page too small");
            checkEq(24L, Mc264ClientText.writeScorePageReply(big, 4096L, pbuf, 64), "score_page at end");
            checkEq(HostQueryCodec.SCOREBOARD_PAGE_STATUS_OUT_OF_RANGE,
                Mc264ClientText.writeScorePageReply(big, 4097L, pbuf, 64) == 12L ? Mc264ServerMenu.le32(pbuf, 0) : -1,
                "score_page out of range");
            Mc264ClientText.writeScorePageReply(new byte[0], 0L, pbuf, 64);
            checkEq(HostQueryCodec.SCOREBOARD_PAGE_STATUS_ABSENT, Mc264ServerMenu.le32(pbuf, 0), "score_page absent");
        }

        private static void runHiddenMessageChecks() {
            Mc264ClientText text = new Mc264ClientText(null, null);
            GuiMessage first = chatMsg("first");
            GuiMessage second = chatMsg("second");
            GuiMessage secondDup = chatMsg("second");
            text.retainMessage(1L, first.content(), first);
            text.retainMessage(2L, Component.literal("title"), null);
            text.retainMessage(3L, second.content(), second);
            checkEq(false, text.markHidden(0L), "hide: seq 0 rejected");
            checkEq(false, text.markHidden(2L), "hide: non-chat (title/actionbar) rejected");
            checkEq(false, text.markHidden(9L), "hide: unknown seq rejected");
            checkEq(true, text.markHidden(3L), "hide: chat message hidden");
            checkEq(false, text.markHidden(3L), "hide: already-hidden returns false");
            check(text.isHidden(second) && !text.isHidden(first) && !text.isHidden(secondDup),
                "hide: matches strictly by GuiMessage identity");
            checkEq("second", text.message(3L).getString(), "hide: retained text stays readable for Ui.client_text");

            // Push 99 more chat messages -> first (order 1) drops out of 100-msg window; second (order 2) stays.
            for (int i = 0; i < Mc264ClientText.CHAT_CAP - 1; i++) {
                GuiMessage more = chatMsg("more");
                text.retainMessage(10L + i, more.content(), more);
            }
            checkEq(false, text.markHidden(1L), "hide: oldest message past 100-cap rejected");
            checkEq(true, text.isHidden(second), "hide: 100th-newest message stays hidden");
            // One more chat message eagerly prunes `second` from `hidden` without another markHidden call.
            GuiMessage tip = chatMsg("tip");
            text.retainMessage(200L, tip.content(), tip);
            checkEq(false, text.isHidden(second), "hide: expired entry eagerly pruned on retainMessage");
            checkEq(0, text.hiddenCount(), "hide: hiddenCount drops to 0 after eviction");

            // clearMessages (HUD mirror pause) preserves hidden; clearHidden (F3+D / disconnect) invalidates old seqs.
            GuiMessage kept = chatMsg("kept");
            GuiMessage unhidden = chatMsg("unhidden");
            text.retainMessage(201L, kept.content(), kept);
            text.retainMessage(202L, unhidden.content(), unhidden);
            checkEq(true, text.markHidden(201L), "hide: kept hidden");
            text.clearHidden(null);
            checkEq(false, text.isHidden(kept), "hide: clearHidden drops hidden entries");
            checkEq(false, text.markHidden(202L), "hide: pre-clear message returns false after F3+D");
            checkEq("unhidden", text.message(202L).getString(), "hide: F3+D keeps Ui.client_text entry");

            GuiMessage afterClear = chatMsg("after");
            text.retainMessage(203L, afterClear.content(), afterClear);
            checkEq(true, text.markHidden(203L), "hide: post-clear message can be hidden");
            text.clearMessages();
            checkEq(true, text.isHidden(afterClear), "hide: stays hidden across clearMessages until clearHidden");
            text.clearHidden(null);
            checkEq(0, text.hiddenCount(), "hide: disconnect/uninstall clears hidden");

            // Filter restoration preserves saved vanilla filter when mc.player is already null.
            java.util.function.Predicate<GuiMessage> active = m -> false;
            java.util.function.Predicate<GuiMessage> saved = m -> m.source() == GuiMessageSource.SYSTEM_CLIENT;
            check(Mc264ClientText.selectRestoreFilter(active, saved) == active, "hide: prefers active player filter");
            check(Mc264ClientText.selectRestoreFilter(null, saved) == saved, "hide: preserves saved filter when player is null");
            check(Mc264ClientText.selectRestoreFilter(null, null).test(first), "hide: defaults to allow-all only when both null");

            // Request validation (before touching Minecraft.getInstance()).
            checkEq(HostQueryCodec.ERR_NOT_FOUND, text.handle(HostQueryCodec.OP_HIDE_CLIENT_MESSAGE, null, new byte[1]),
                "hide: reject null in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, text.handle(HostQueryCodec.OP_HIDE_CLIENT_MESSAGE, new byte[8], null),
                "hide: reject null out");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, text.handle(HostQueryCodec.OP_HIDE_CLIENT_MESSAGE, new byte[7], new byte[1]),
                "hide: reject short in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, text.handle(HostQueryCodec.OP_HIDE_CLIENT_MESSAGE, new byte[9], new byte[1]),
                "hide: reject long in");
            checkEq(HostQueryCodec.ERR_NOT_FOUND, text.handle(HostQueryCodec.OP_HIDE_CLIENT_MESSAGE, new byte[8], new byte[0]),
                "hide: reject empty out");
        }

        private static GuiMessage chatMsg(String text) {
            return new GuiMessage(0, Component.literal(text), null, GuiMessageSource.SYSTEM_SERVER, null);
        }
    }

    private static final class Runner {
        private static int checks;

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        private static void checkEq(Object expected, Object actual, String msg) {
            checks++;
            if (!Objects.equals(expected, actual)) {
                throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
            }
        }

        private static void runScoreboardBoardChecks() {
            checkEq(0, Mc264ClientText.encodeScores(null, DisplaySlot.LIST).length, "no scoreboard -> empty");

            Scoreboard board = new Scoreboard();
            Objective kills = board.addObjective("kills", ObjectiveCriteria.DUMMY, Component.literal("Kills"),
                ObjectiveCriteria.RenderType.INTEGER, false, null);
            board.getOrCreatePlayerScore(ScoreHolder.forNameOnly("Alex"), kills).set(3);
            board.getOrCreatePlayerScore(ScoreHolder.forNameOnly("#hidden"), kills).set(9);
            checkEq(0, Mc264ClientText.encodeScores(board, DisplaySlot.BELOW_NAME).length, "nothing shown -> empty");
            board.setDisplayObjective(DisplaySlot.BELOW_NAME, kills);
            ByteBuffer b = ByteBuffer.wrap(Mc264ClientText.encodeScores(board, DisplaySlot.BELOW_NAME))
                .order(ByteOrder.LITTLE_ENDIAN);
            checkEq(List.of("kills=2", "#hidden=9", "Alex=3"), List.of(score(b), score(b), score(b)),
                "objective name with entry count, then all owners by score");
            checkEq(0, b.remaining(), "no trailing score bytes");

            // #2663: same-frame per-slot cached sorted snapshot (refreshed on beginFrame / clearMessages).
            Mc264ClientText cacheCt = new Mc264ClientText(null, null);
            board.getOrCreatePlayerScore(ScoreHolder.forNameOnly("Zoe"), kills).set(3);
            byte[] snap1 = cacheCt.cachedScoresForFrame(board, DisplaySlot.BELOW_NAME.id());
            board.getOrCreatePlayerScore(ScoreHolder.forNameOnly("New"), kills).set(99);
            check(cacheCt.cachedScoresForFrame(board, DisplaySlot.BELOW_NAME.id()) == snap1,
                "score_page: same-frame snapshot reused");
            cacheCt.beginFrame();
            byte[] snap2 = cacheCt.cachedScoresForFrame(board, DisplaySlot.BELOW_NAME.id());
            check(snap2.length > snap1.length, "score_page: beginFrame refreshes snapshot");
            cacheCt.clearMessages();
            board.getOrCreatePlayerScore(ScoreHolder.forNameOnly("New2"), kills).set(100);
            byte[] snap3 = cacheCt.cachedScoresForFrame(board, DisplaySlot.BELOW_NAME.id());
            check(snap3.length > snap2.length, "score_page: clearMessages refreshes snapshot");
        }

        private static String score(ByteBuffer b) {
            int value = b.getInt();
            byte[] name = new byte[b.getInt()];
            b.get(name);
            return new String(name, StandardCharsets.UTF_8) + "=" + value;
        }

        private static final class SingleClassLoader extends ClassLoader {
            SingleClassLoader(ClassLoader parent) {
                super(parent);
            }

            Class<?> define(String binaryName, byte[] bytes) {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }

        private static void assertTitleState(Object hud, int ticksLeft, int fadeIn, int stay, int fadeOut, String msg) {
            byte[] out = new byte[HostQueryCodec.TITLE_STATE_REPLY_BYTES];
            check(Mc264HudPhases.readTitleState(hud, out), msg + " (present)");
            ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(ticksLeft, bb.getInt(0), msg + " ticks_left");
            checkEq(fadeIn, bb.getInt(4), msg + " fade_in");
            checkEq(stay, bb.getInt(8), msg + " stay");
            checkEq(fadeOut, bb.getInt(12), msg + " fade_out");
        }

        private static void runTitleStateBootstrapChecks() throws Exception {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            java.lang.reflect.Method alloc = uc.getMethod("allocateInstance", Class.class);

            // Patch real 26.4.1 Hud.class and verify with full-runtime ClassHierarchyResolver.
            ClassLoader baseCl = net.minecraft.client.gui.Hud.class.getClassLoader();
            byte[] raw;
            try (java.io.InputStream in = baseCl.getResourceAsStream(
                com.marrow.hostcore.Mc264Hooks.CLS_HUD + ".class")) {
                check(in != null, "title: Hud.class resource present");
                raw = in.readAllBytes();
            }
            var resolver = com.marrow.hostcore.ClassFileHooker.resolverFor(baseCl);
            byte[] patched = com.marrow.hostcore.Mc264Hooks.patchClass(
                com.marrow.hostcore.Mc264Hooks.CLS_HUD, raw, false, resolver);
            check(patched != null, "title: Mc264Hooks patches real 26.4.1 Hud");
            List<VerifyError> vErrs = com.marrow.hostcore.ClassFileHooker.verify(patched, resolver);
            check(vErrs.isEmpty(), "title: patched 26.4.1 Hud passes ClassFile.verify: " + vErrs);

            Class<?> patchedHudCls = new SingleClassLoader(baseCl)
                .define("net.minecraft.client.gui.Hud", patched);
            Object hud = alloc.invoke(unsafe, patchedHudCls);
            check(hud instanceof HudTitleAccess, "title: patched Hud implements HudTitleAccess");

            java.lang.reflect.Method mReset = patchedHudCls.getMethod("resetTitleTimes");
            java.lang.reflect.Method mSetTimes = patchedHudCls.getMethod("setTimes", int.class, int.class, int.class);
            java.lang.reflect.Method mSetTitle = patchedHudCls.getMethod("setTitle", Component.class);
            java.lang.reflect.Method mSetSub = patchedHudCls.getMethod("setSubtitle", Component.class);
            java.lang.reflect.Method mClear = patchedHudCls.getMethod("clearTitles");
            byte[] out = new byte[HostQueryCodec.TITLE_STATE_REPLY_BYTES];

            // Initial and subtitle-only: no active title.
            mReset.invoke(hud);
            check(!Mc264HudPhases.readTitleState(hud, out), "title: initial absent");
            mSetSub.invoke(hud, Component.literal("Sub only"));
            check(!Mc264HudPhases.readTitleState(hud, out), "title: subtitle-only absent");

            // Default times (10, 70, 20) -> 100 ticks left.
            mSetTitle.invoke(hud, Component.literal("Plains"));
            assertTitleState(hud, 100, 10, 70, 20, "title: default setTitle");

            // /title times updates durations and resets active titleTime; negative args keep prior values.
            mSetTimes.invoke(hud, 5, 200, 15);
            assertTitleState(hud, 220, 5, 200, 15, "title: custom setTimes");
            mSetTimes.invoke(hud, -1, 40, -1);
            assertTitleState(hud, 60, 5, 40, 15, "title: negative setTimes keeps prior");

            // resetTitleTimes() while active keeps remaining titleTime (60) and resets 10/70/20.
            mReset.invoke(hud);
            assertTitleState(hud, 60, 10, 70, 20, "title: resetTitleTimes mid-title");

            // Negative fade/stay fields (if ever present) clamp to 0; titleTime <= 0 returns false.
            java.lang.reflect.Field fTime = patchedHudCls.getDeclaredField("titleTime");
            java.lang.reflect.Field fIn = patchedHudCls.getDeclaredField("titleFadeInTime");
            java.lang.reflect.Field fStay = patchedHudCls.getDeclaredField("titleStayTime");
            java.lang.reflect.Field fOut = patchedHudCls.getDeclaredField("titleFadeOutTime");
            fTime.setAccessible(true);
            fIn.setAccessible(true);
            fStay.setAccessible(true);
            fOut.setAccessible(true);
            fIn.setInt(hud, -5);
            fStay.setInt(hud, -1);
            fOut.setInt(hud, Integer.MIN_VALUE);
            fTime.setInt(hud, Integer.MAX_VALUE);
            assertTitleState(hud, Integer.MAX_VALUE, 0, 0, 0, "title: negative fades clamped, max ticks_left");
            fTime.setInt(hud, 0);
            check(!Mc264HudPhases.readTitleState(hud, out), "title: titleTime == 0 absent");
            fTime.setInt(hud, -10);
            check(!Mc264HudPhases.readTitleState(hud, out), "title: titleTime < 0 absent");

            // /title clear clears title and titleTime.
            mReset.invoke(hud);
            mSetTitle.invoke(hud, Component.literal("Desert"));
            assertTitleState(hud, 100, 10, 70, 20, "title: before clearTitles");
            mClear.invoke(hud);
            check(!Mc264HudPhases.readTitleState(hud, out), "title: after clearTitles absent");

            // Zero-sum and int-overflow times produce titleTime <= 0 -> absent.
            mSetTimes.invoke(hud, 0, 0, 0);
            mSetTitle.invoke(hud, Component.literal("Instant"));
            check(!Mc264HudPhases.readTitleState(hud, out), "title: 0/0/0 absent");
            mSetTimes.invoke(hud, Integer.MAX_VALUE, 10, 10);
            mSetTitle.invoke(hud, Component.literal("Overflow"));
            check(!Mc264HudPhases.readTitleState(hud, out), "title: overflow titleTime absent");

            // HUD_SUPPRESS_TITLES does not hide readTitleState (extractTitle is vetoed, fields remain readable).
            mReset.invoke(hud);
            mSetTitle.invoke(hud, Component.literal("Suppressed"));
            com.marrow.hostcore.HostCoreRuntime stubRt =
                (com.marrow.hostcore.HostCoreRuntime) alloc.invoke(unsafe, com.marrow.hostcore.HostCoreRuntime.class);
            java.lang.reflect.Field fCaps = com.marrow.hostcore.HostCoreRuntime.class.getDeclaredField("activeCapsMask");
            fCaps.setAccessible(true);
            fCaps.setLong(stubRt, com.marrow.hostcore.HostAbi.CAP_HUD);
            Class<?> ohrCls = Class.forName("com.marrow.hostcore.OffHeapRegion");
            Object stubOhr = java.lang.reflect.Proxy.newProxyInstance(
                ohrCls.getClassLoader(),
                new Class<?>[] { ohrCls },
                (proxy, method, mArgs) -> {
                    if ("getInt".equals(method.getName()) && mArgs != null && mArgs.length == 1) {
                        long off = ((Number) mArgs[0]).longValue();
                        if (off == com.marrow.hostcore.HudPhaseCodec.MHC1_OFF) {
                            return Integer.valueOf(com.marrow.hostcore.HudPhaseCodec.MHC1_MAGIC);
                        }
                        if (off == com.marrow.hostcore.HudPhaseCodec.MHC1_SUPPRESS_OFF) {
                            return Integer.valueOf(com.marrow.hostcore.HudPhaseCodec.SUPPRESS_TITLES);
                        }
                    }
                    return Integer.valueOf(0);
                });
            Class<?> rrCls = Class.forName("com.marrow.hostcore.HostCoreRuntime$RetainedRegion");
            Object stubRr = alloc.invoke(unsafe, rrCls);
            java.lang.reflect.Field fRrReg = rrCls.getDeclaredField("region");
            fRrReg.setAccessible(true);
            fRrReg.set(stubRr, stubOhr);
            java.lang.reflect.Field fHudReg = com.marrow.hostcore.HostCoreRuntime.class.getDeclaredField("hudStateRegion");
            fHudReg.setAccessible(true);
            fHudReg.set(stubRt, stubRr);
            Mc264Adapter stubAd = (Mc264Adapter) alloc.invoke(unsafe, Mc264Adapter.class);
            java.lang.reflect.Field fRt = Mc264Adapter.class.getDeclaredField("runtime");
            java.lang.reflect.Field fActive = Mc264Adapter.class.getDeclaredField("active");
            fRt.setAccessible(true);
            fActive.setAccessible(true);
            fRt.set(stubAd, stubRt);
            Object prevActive = fActive.get(null);
            try {
                fActive.set(null, stubAd);
                check(Mc264HudPhases.shouldSuppressTitles(), "title: shouldSuppressTitles active");
                assertTitleState(hud, 100, 10, 70, 20, "title: readable while HUD_SUPPRESS_TITLES active");
            } finally {
                fActive.set(null, prevActive);
            }

            // Uninstalled (non-active) adapter fails closed to ERR_NOT_FOUND.
            Mc264ClientText uninstalledCt = new Mc264ClientText(stubAd, null);
            checkEq(HostQueryCodec.ERR_NOT_FOUND,
                uninstalledCt.handle(HostQueryCodec.OP_TITLE_STATE, new byte[0], out),
                "title: uninstalled adapter -> ERR_NOT_FOUND");
            checkEq(HostQueryCodec.ERR_NOT_FOUND,
                uninstalledCt.handle(HostQueryCodec.OP_CLIENT_MESSAGE_KEY,
                    ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1L).array(), new byte[16]),
                "msgkey: uninstalled adapter -> ERR_NOT_FOUND");

            // Unpatched Hud fails closed.
            Object unpatchedHud = alloc.invoke(unsafe, net.minecraft.client.gui.Hud.class);
            if (!(unpatchedHud instanceof HudTitleAccess)) {
                check(!Mc264HudPhases.readTitleState(unpatchedHud, out), "title: unpatched Hud absent");
            }

            // Null Minecraft instance -> ERR_NOT_FOUND.
            if (net.minecraft.client.Minecraft.getInstance() == null) {
                checkEq(HostQueryCodec.ERR_NOT_FOUND,
                    new Mc264ClientText(null, null).handle(HostQueryCodec.OP_TITLE_STATE, new byte[0], out),
                    "title: null Minecraft -> ERR_NOT_FOUND");
            }
        }


        private static void runClientMessageKeyBootstrapChecks() {
            Mc264ClientText ct = new Mc264ClientText(null, null);
            String tpKey = "commands.teleport.success.entity.single";
            ct.retainMessage(10L, Component.translatable(tpKey, "Alex", "Steve"), null);
            ct.retainMessage(11L, Component.translatableWithFallback("advancements.story.root.title", "Minecraft"), null);
            ct.retainMessage(12L, Component.literal("prefix ").append(Component.translatable("commands.help")), null);
            ct.retainMessage(13L, Component.translatable("death.attack.player", "Alex", "Steve").append(Component.literal("!")), null);
            // Multi-byte UTF-8 key: "k." (2B) + "\u00E9" (2B) + "\u2603" (3B) + "\uD83D\uDE00" (4B) = 11B.
            String utfKey = "k.\u00E9\u2603\uD83D\uDE00";
            ct.retainMessage(14L, Component.translatable(utfKey), null);
            // > 256 B key with a 3-byte char straddling byte 256 (255 'a' + "\u2603" -> clamped to 255).
            String longKey = "a".repeat(255) + "\u2603tail";
            ct.retainMessage(15L, Component.translatable(longKey), null);
            long hiSeq = (3L << 32) | 7L;
            ct.retainMessage(hiSeq, Component.translatable("chat.type.text", "Alex", "hi"), null);
            ct.retainMessage(16L, Component.translatable(""), null);

            byte[] out = new byte[4 + HostQueryCodec.CLIENT_MESSAGE_KEY_MAX_BYTES];
            long n10 = ct.readMessageKey(10L, out);
            checkEq(4L + tpKey.length(), n10, "msgkey rt: tp len");
            checkEq(tpKey.length(), Mc264ServerMenu.le32(out, 0), "msgkey rt: tp total");
            checkEq(tpKey, new String(out, 4, (int) n10 - 4, StandardCharsets.UTF_8), "msgkey rt: tp key");

            long n11 = ct.readMessageKey(11L, out);
            checkEq("advancements.story.root.title", new String(out, 4, (int) n11 - 4, StandardCharsets.UTF_8), "msgkey rt: fallback key");

            checkEq(4L, ct.readMessageKey(12L, out), "msgkey rt: literal root -> 4B");
            checkEq(0, Mc264ServerMenu.le32(out, 0), "msgkey rt: literal root total 0");
            long n13 = ct.readMessageKey(13L, out);
            checkEq("death.attack.player", new String(out, 4, (int) n13 - 4, StandardCharsets.UTF_8), "msgkey rt: translatable root");

            byte[] probe = new byte[4];
            checkEq(4L, ct.readMessageKey(14L, probe), "msgkey rt: probe 4B");
            checkEq(11, Mc264ServerMenu.le32(probe, 0), "msgkey rt: probe total 11");
            int[][] caps = { { 3, 2 }, { 4, 4 }, { 5, 4 }, { 6, 4 }, { 7, 7 }, { 10, 7 }, { 11, 11 } };
            for (int[] c : caps) {
                byte[] small = new byte[4 + c[0]];
                long nr = ct.readMessageKey(14L, small);
                checkEq(4L + c[1], nr, "msgkey rt: utf8 cap " + c[0] + " -> " + c[1]);
                checkEq(11, Mc264ServerMenu.le32(small, 0), "msgkey rt: utf8 total stays 11");
            }

            long n15 = ct.readMessageKey(15L, out);
            checkEq(4L + 255L, n15, "msgkey rt: long key clamped 255");
            checkEq(255, Mc264ServerMenu.le32(out, 0), "msgkey rt: long key total 255");
            checkEq("a".repeat(255), new String(out, 4, 255, StandardCharsets.UTF_8), "msgkey rt: long key bytes");

            long nHi = ct.readMessageKey(hiSeq, out);
            checkEq("chat.type.text", new String(out, 4, (int) nHi - 4, StandardCharsets.UTF_8), "msgkey rt: 64-bit seq");

            checkEq(4L, ct.readMessageKey(16L, out), "msgkey rt: empty translatable key -> 4B");

            // #1832: unwrap bounded empty-literal wrappers (e.g. CommandSourceStack.sendFailure).
            Component failedCmd = Component.empty()
                .append(Component.translatable("commands.generic.failed"))
                .withStyle(net.minecraft.ChatFormatting.RED);
            checkEq("commands.generic.failed",
                new String(Mc264ClientText.extractRootTranslationKey(failedCmd), StandardCharsets.UTF_8),
                "i1832: sendFailure empty+RED wrapper");
            Component wrap4 = Component.translatable("commands.generic.failed");
            for (int d = 0; d < Mc264ClientText.ROOT_KEY_MAX_UNWRAP_DEPTH; d++) {
                wrap4 = Component.empty().append(wrap4);
            }
            checkEq("commands.generic.failed",
                new String(Mc264ClientText.extractRootTranslationKey(wrap4), StandardCharsets.UTF_8),
                "i1832: 4-level empty wrapper allowed");
            Component wrap5 = Component.empty().append(wrap4);
            checkEq(0, Mc264ClientText.extractRootTranslationKey(wrap5).length,
                "i1832: 5-level empty wrapper cut off");
            checkEq(0, Mc264ClientText.extractRootTranslationKey(
                Component.literal("hi").append(Component.translatable("commands.foo"))).length,
                "i1832: non-empty literal root + translatable child -> 0");
            checkEq(0, Mc264ClientText.extractRootTranslationKey(
                Component.empty().append(Component.literal("x")).append(Component.translatable("commands.foo"))).length,
                "i1832: empty root + [literal, translatable] -> 0");
            checkEq(0, Mc264ClientText.extractRootTranslationKey(
                Component.empty()
                    .append(Component.empty().append(Component.literal("x")))
                    .append(Component.translatable("commands.foo"))).length,
                "i1832: empty root + [empty(literal), translatable] -> 0");
            checkEq("commands.foo",
                new String(Mc264ClientText.extractRootTranslationKey(
                    Component.empty().append(Component.empty()).append(Component.translatable("commands.foo"))),
                    StandardCharsets.UTF_8),
                "i1832: empty root skips completely empty leading sibling");
            checkEq(0, Mc264ClientText.extractRootTranslationKey(
                Component.empty().append(Component.keybind("key.jump")).append(Component.translatable("commands.foo"))).length,
                "i1832: empty root + [keybind, translatable] -> 0");
            net.minecraft.network.chat.MutableComponent manyEmpty = Component.empty();
            for (int i = 0; i < Mc264ClientText.ROOT_KEY_MAX_SIBLINGS; i++) {
                manyEmpty.append(Component.empty());
            }
            manyEmpty.append(Component.translatable("commands.foo"));
            checkEq(0, Mc264ClientText.extractRootTranslationKey(manyEmpty).length,
                "i1832: sibling scan bound stops at 8");
            checkEq(0, Mc264ServerMenu.le32(out, 0), "msgkey rt: empty translatable key total 0");

            if (net.minecraft.client.Minecraft.getInstance() == null) {
                byte[] req = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(10L).array();
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ct.handle(HostQueryCodec.OP_CLIENT_MESSAGE_KEY, req, out),
                    "msgkey rt: null Minecraft -> ERR_NOT_FOUND");
            }
        }

        static int runAll() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider regs = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(regs)) {
                p.apply();
            }

            runScoreboardBoardChecks();
            runTitleStateBootstrapChecks();
            runClientMessageKeyBootstrapChecks();
            // Issue #1186: verify authlib & SkinManager descriptors referenced by Mc264Hooks.patchLocalSkinAccess.
            ClassLoader cl = Mc264TooltipBridgeTest.class.getClassLoader();
            Class<?> prCls = Class.forName("com.mojang.authlib.services.ProfileResult", false, cl);
            Class<?> gpCls = Class.forName("com.mojang.authlib.GameProfile", false, cl);
            checkEq(gpCls, prCls.getMethod("profile").getReturnType(), "skin: ProfileResult.profile() -> GameProfile");
            checkEq(java.util.UUID.class, gpCls.getMethod("id").getReturnType(), "skin: GameProfile.id() -> UUID");
            checkEq(java.util.function.Supplier.class,
                net.minecraft.client.resources.SkinManager.class.getMethod("createLookup", gpCls, boolean.class).getReturnType(),
                "skin: SkinManager.createLookup(GameProfile, boolean) -> Supplier");
            // Issue #1361: verify PlayerInfo, PlayerTabOverlay$HealthState, and Mc264HudPhases hook descriptors.
            checkEq(gpCls, net.minecraft.client.multiplayer.PlayerInfo.class.getMethod("getProfile").getReturnType(),
                "tab: PlayerInfo.getProfile() -> GameProfile");
            Class<?> hsCls = Class.forName("net.minecraft.client.gui.components.PlayerTabOverlay$HealthState", false, cl);
            checkEq(int.class, hsCls.getMethod("displayedValue").getReturnType(), "tab: HealthState.displayedValue() -> int");
            checkEq(boolean.class, hsCls.getMethod("isBlinking", long.class).getReturnType(), "tab: HealthState.isBlinking(long) -> boolean");
            checkEq(int.class, Mc264HudPhases.class.getMethod("tabPingExtraWidth",
                net.minecraft.client.gui.components.PlayerTabOverlay.class, java.util.List.class).getReturnType(),
                "tab: Mc264HudPhases.tabPingExtraWidth signature");
            checkEq(boolean.class, Mc264HudPhases.class.getMethod("onTabPingIcon",
                net.minecraft.client.gui.components.PlayerTabOverlay.class,
                net.minecraft.client.gui.GuiGraphicsExtractor.class,
                int.class, int.class, int.class,
                net.minecraft.client.multiplayer.PlayerInfo.class).getReturnType(),
                "tab: Mc264HudPhases.onTabPingIcon signature");
            checkEq(boolean.class, Mc264HudPhases.class.getMethod("onTablistHearts",
                net.minecraft.client.gui.GuiGraphicsExtractor.class,
                java.util.UUID.class, int.class, int.class, int.class, int.class, int.class, boolean.class).getReturnType(),
                "tab: Mc264HudPhases.onTablistHearts signature");
            // Issue #1184: verify all PlayerModelPart and SoundSource keys match the explicit allowlist.
            for (net.minecraft.world.entity.player.PlayerModelPart part : net.minecraft.world.entity.player.PlayerModelPart.values()) {
                String k = "modelPart_" + part.getId();
                checkEq(part, Mc264ClientOptions.modelPart(k), "opt: modelPart " + k);
                check(Mc264ClientOptions.WRITABLE_OPTIONS.contains(k), "opt: allowlist contains " + k);
            }
            check(Mc264ClientOptions.modelPart("cape") == null, "opt: modelPart requires prefix");
            for (net.minecraft.sounds.SoundSource ss : net.minecraft.sounds.SoundSource.values()) {
                String k = "soundCategory_" + ss.getName();
                checkEq(ss, Mc264ClientOptions.soundSource(k), "opt: soundSource " + k);
                check(Mc264ClientOptions.WRITABLE_OPTIONS.contains(k), "opt: allowlist contains " + k);
            }
            check(Mc264ClientOptions.soundSource("soundCategory_unknown") == null, "opt: unknown soundSource");

            // 1. RGBA (0xRRGGBBAA) -> ARGB (0xAARRGGBB).
            checkEq(0xCC112233, Mc264TooltipBridge.rgbaToArgb(0x112233CC), "rgbaToArgb");
            checkEq(0xFFFFAA00, Mc264TooltipBridge.rgbaToArgb(0xFFAA00FF), "rgbaToArgb gold");
            checkEq(0xFF000000, Mc264TooltipBridge.rgbaToArgb(0x000000FF), "rgbaToArgb black");

            // 2. Rich-text parsing: legacy § codes, §#RRGGBB, base color/style, translatable.
            Component plain = Mc264TooltipBridge.parseRichComponent("Max. 9 blocks", 0xAAAAAAFF, HostQueryCodec.TT_STYLE_ITALIC);
            checkEq("Max. 9 blocks", plain.getString(), "plain text");
            checkEq(0xAAAAAA, plain.getStyle().getColor().getValue(), "plain base rgb");
            check(plain.getStyle().isItalic(), "plain italic");

            Component inherit = Mc264TooltipBridge.parseRichComponent("Empty Scroll", 0, 0);
            check(inherit.getStyle().getColor() == null, "rgba=0 inherits default color");
            check(!inherit.getStyle().isItalic(), "not italic by default");

            Component mixed = Mc264TooltipBridge.parseRichComponent("\u00A76Left Shift: \u00A7fview \u00A7#12AB34\u00A7lcontents\u00A7r!", 0x55FFFFFF, 0);
            checkEq("Left Shift: view contents!", mixed.getString(), "mixed stripped string");
            checkEq(4, mixed.getSiblings().size(), "mixed sibling count");
            checkEq(0xFFAA00, mixed.getSiblings().get(0).getStyle().getColor().getValue(), "gold span");
            checkEq(0xFFFFFF, mixed.getSiblings().get(1).getStyle().getColor().getValue(), "white span");
            checkEq(0x12AB34, mixed.getSiblings().get(2).getStyle().getColor().getValue(), "hex span");
            check(mixed.getSiblings().get(2).getStyle().isBold(), "hex bold");
            checkEq(0x55FFFF, mixed.getSiblings().get(3).getStyle().getColor().getValue(), "reset restores base");

            Component tr = Mc264TooltipBridge.parseRichComponent("item.minecraft.apple", 0, HostQueryCodec.TT_LINE_TRANSLATABLE);
            checkEq("Apple", tr.getString(), "translatable key resolves");

            // 3. encodeTooltipLinesResponse: full, probe, truncated prefix, multi-span, 64-line cap.
            Component l0 = Component.literal("Shulker Box").withStyle(Style.EMPTY.withColor(0xFFFF55));
            Component l1 = mixed;
            byte[] out = new byte[256];
            long written = Mc264TooltipBridge.encodeTooltipLinesResponse(List.of(l0, l1), out, 252);
            ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
            int fullLen = bb.getInt(0);
            checkEq(4L + fullLen, written, "full response length");
            checkEq(2, bb.getShort(4) & 0xFFFF, "line count 2");
            checkEq(0, bb.getShort(6) & 0xFFFF, "not truncated");
            checkEq(0xFFFF55FF, bb.getInt(8), "line 0 rgba");
            int l0Len = bb.getShort(14) & 0xFFFF;
            checkEq("Shulker Box", new String(out, 16, l0Len, StandardCharsets.UTF_8), "line 0 text");
            int l1Off = 16 + l0Len;
            checkEq(0xFFAA00FF, bb.getInt(l1Off), "line 1 primary gold rgba");
            int l1Len = bb.getShort(l1Off + 6) & 0xFFFF;
            String l1Str = new String(out, l1Off + 8, l1Len, StandardCharsets.UTF_8);
            check(l1Str.contains("\u00A7fview ") && l1Str.contains("\u00A7#12AB34\u00A7lcontents"), "line 1 preserves spans: " + l1Str);

            // Sizing probe (maxOut = 0).
            byte[] probe = new byte[4];
            checkEq(4L, Mc264TooltipBridge.encodeTooltipLinesResponse(List.of(l0, l1), probe, 0), "probe writes 4B");
            checkEq(fullLen, ByteBuffer.wrap(probe).order(ByteOrder.LITTLE_ENDIAN).getInt(0), "probe returns fullLen");

            // Truncated prefix keeps only line 0 and sets TT_LINES_TRUNCATED.
            byte[] small = new byte[32];
            long sw = Mc264TooltipBridge.encodeTooltipLinesResponse(List.of(l0, l1), small, 24);
            ByteBuffer sbb = ByteBuffer.wrap(small).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(fullLen, sbb.getInt(0), "truncated still reports fullLen");
            checkEq(1, sbb.getShort(4) & 0xFFFF, "truncated keeps 1 complete line");
            checkEq(HostQueryCodec.TT_LINES_TRUNCATED, sbb.getShort(6) & 0xFFFF, "truncated flag set");
            checkEq(4L + 4L + 8L + l0Len, sw, "truncated exact byte count");

            // 70 lines capped at 64 with TT_LINES_TRUNCATED.
            List<Component> many = new ArrayList<>();
            for (int i = 0; i < 70; i++) {
                many.add(Component.literal("L" + i));
            }
            byte[] big = new byte[4 + HostQueryCodec.TOOLTIP_MAX_QUERY_BYTES];
            Mc264TooltipBridge.encodeTooltipLinesResponse(many, big, HostQueryCodec.TOOLTIP_MAX_QUERY_BYTES);
            ByteBuffer bbb = ByteBuffer.wrap(big).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(64, bbb.getShort(4) & 0xFFFF, "capped at 64 lines");
            checkEq(HostQueryCodec.TT_LINES_TRUNCATED, bbb.getShort(6) & 0xFFFF, "64-line cap sets truncated");

            // 4. validateTooltipCmds: all 5 ops + malformed rejection.
            ByteBuffer cb = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
            cb.put((byte) HostQueryCodec.TT_CMD_FILL).putShort((short) -1).putShort((short) 0)
                .putShort((short) 64).putShort((short) 20).putInt(0x101018CC);
            byte[] texId = "minecraft:textures/gui/sprites/hud/food_full.png".getBytes(StandardCharsets.UTF_8);
            cb.put((byte) HostQueryCodec.TT_CMD_BLIT_TEX).putShort((short) 0).putShort((short) 0)
                .putShort((short) 9).putShort((short) 9).putFloat(0f).putFloat(0f)
                .putShort((short) 9).putShort((short) 9).putShort((short) 9).putShort((short) 9)
                .putInt(0xFFFFFFFF).putShort((short) texId.length).put(texId);
            byte[] sprId = "minecraft:hud/food_half".getBytes(StandardCharsets.UTF_8);
            cb.put((byte) HostQueryCodec.TT_CMD_BLIT_SPRITE).putShort((short) 10).putShort((short) 0)
                .putShort((short) 9).putShort((short) 9).putInt(0xFFFFFFFF)
                .putShort((short) sprId.length).put(sprId);
            byte[] lbl = "x4".getBytes(StandardCharsets.UTF_8);
            cb.put((byte) HostQueryCodec.TT_CMD_ITEM).put((byte) HostQueryCodec.TT_ITEM_DECORATIONS)
                .putShort((short) 20).putShort((short) 0).putLong(Xxh64.hash("minecraft:apple"))
                .putInt(0).putInt(4).putShort((short) lbl.length).put(lbl);
            byte[] txt = "x3".getBytes(StandardCharsets.UTF_8);
            cb.put((byte) HostQueryCodec.TT_CMD_TEXT).put((byte) HostQueryCodec.TT_TEXT_SHADOW)
                .putShort((short) 38).putShort((short) 4).putFloat(0.75f).putInt(0xFFFFFFFF)
                .putShort((short) txt.length).put(txt);
            int clen = cb.position();
            check(Mc264TooltipBridge.validateTooltipCmds(cb.array(), 0, clen), "valid 5-op cmd buffer");
            check(Mc264TooltipBridge.validateTooltipCmds(cb.array(), 0, 0), "empty cmd buffer valid");
            check(!Mc264TooltipBridge.validateTooltipCmds(cb.array(), 0, clen - 1), "truncated rejected");

            // Bad Identifier (uppercase) rejected.
            byte[] badId = "BAD:UPPER".getBytes(StandardCharsets.UTF_8);
            ByteBuffer badSpr = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            badSpr.put((byte) HostQueryCodec.TT_CMD_BLIT_SPRITE).putShort((short) 0).putShort((short) 0)
                .putShort((short) 9).putShort((short) 9).putInt(-1).putShort((short) badId.length).put(badId);
            check(!Mc264TooltipBridge.validateTooltipCmds(badSpr.array(), 0, badSpr.position()), "bad sprite id rejected");

            // NaN text scale rejected.
            ByteBuffer badTxt = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            badTxt.put((byte) HostQueryCodec.TT_CMD_TEXT).put((byte) 0).putShort((short) 0).putShort((short) 0)
                .putFloat(Float.NaN).putInt(-1).putShort((short) 0);
            check(!Mc264TooltipBridge.validateTooltipCmds(badTxt.array(), 0, badTxt.position()), "NaN scale rejected");

            // 5. isBlockedFromContainer: vanilla, ITEM_NO_CONTAINER_NEST, MITX canFit=false, ITEM_NO_CONTAINER_WHEN_META.
            check(!Mc264ItemComponents.isBlockedFromContainer(ItemStack.EMPTY), "empty allowed");
            check(!Mc264ItemComponents.isBlockedFromContainer(new ItemStack(Items.APPLE)), "apple allowed");
            ItemStack namedApple = new ItemStack(Items.APPLE);
            namedApple.set(DataComponents.CUSTOM_NAME, Component.literal("Named"));
            check(!Mc264ItemComponents.isBlockedFromContainer(namedApple), "named vanilla apple allowed");
            check(!Mc264ItemComponents.isBlockedFromContainerFlags(0, true, false), "plain marrow item allowed");
            check(!Mc264ItemComponents.isBlockedFromContainerFlags(0, true, true), "plain patched marrow item allowed");
            check(Mc264ItemComponents.isBlockedFromContainerFlags(ItemDef88.ITEM_NO_CONTAINER_NEST, true, false), "ITEM_NO_CONTAINER_NEST blocked");
            check(Mc264ItemComponents.isBlockedFromContainerFlags(0, false, false), "MITX canFit=false blocked");
            check(!Mc264ItemComponents.isBlockedFromContainerFlags(ItemDef88.ITEM_NO_CONTAINER_WHEN_META, true, false), "empty ITEM_NO_CONTAINER_WHEN_META allowed");
            check(Mc264ItemComponents.isBlockedFromContainerFlags(ItemDef88.ITEM_NO_CONTAINER_WHEN_META, true, true), "patched ITEM_NO_CONTAINER_WHEN_META blocked");

            // 6. Bundle-style slot-stacking session (OP_ITEM_STACK_CLICK_CONTEXT / SET_RESULT).
            Path tmp = Files.createTempDirectory("marrow-tt-test-");
            HostCoreRuntime rt = new HostCoreRuntime(NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false);
            HostDiagRing diag = rt.diagnostics();
            java.util.function.LongFunction<Item> resolver = h -> {
                for (Item it : BuiltInRegistries.ITEM) {
                    Identifier id = BuiltInRegistries.ITEM.getKey(it);
                    if (id != null && Xxh64.hash(id.toString()) == h) {
                        return it;
                    }
                }
                return null;
            };
            Mc264StackSerializer ser = new Mc264StackSerializer(() -> regs, resolver, diag);
            Mc264ItemComponents ic = new Mc264ItemComponents(
                rt, ser, () -> regs, resolver,
                st -> rt.componentBridge().internStack(st, ser),
                id -> null, null, null
            );

            long appleH = Xxh64.hash("minecraft:apple");
            long stickH = Xxh64.hash("minecraft:stick");
            long swordH = Xxh64.hash("minecraft:diamond_sword");
            SimpleContainer cont = new SimpleContainer(1);
            Slot normalSlot = new Slot(cont, 0, 0, 0, Slot.Section.INVENTORY);
            normalSlot.index = 5;
            Slot rejectSlot = new Slot(cont, 0, 0, 0, Slot.Section.RESULT) {
                @Override
                public boolean mayPlace(ItemStack s) {
                    return false;
                }
            };

            // Outside session returns ERR_NOT_FOUND / 0.
            byte[] ctxOut = new byte[48];
            byte[] boolOut = new byte[1];
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_CONTEXT, new byte[0], ctxOut), "no active ctx");
            checkEq(1L, ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, new byte[32], boolOut), "set_result outside len");
            checkEq((byte) 0, boolOut[0], "set_result outside false");

            // Valid ON_ME swap + invalid meta / over-max-stack / mismatched empty rejected.
            ItemStack[] res = ic.withTestStackClickSession(
                new ItemStack(Items.APPLE, 1), new ItemStack(Items.STICK, 2),
                normalSlot, HostQueryCodec.STACK_CLICK_ON_ME, HostQueryCodec.CLICK_ACTION_SECONDARY, true,
                () -> {
                    checkEq(48L, ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_CONTEXT, new byte[0], ctxOut), "ctx len");
                    ByteBuffer cbb = ByteBuffer.wrap(ctxOut).order(ByteOrder.LITTLE_ENDIAN);
                    checkEq(appleH, cbb.getLong(0), "ctx self hash");
                    checkEq(stickH, cbb.getLong(16), "ctx other hash");
                    checkEq(2, cbb.getInt(28), "ctx other count");
                    checkEq(5, cbb.getInt(40), "ctx slot index");
                    checkEq(HostQueryCodec.STACK_CLICK_ON_ME, cbb.get(44), "ctx kind");
                    checkEq(HostQueryCodec.CLICK_ACTION_SECONDARY, cbb.get(45), "ctx action");

                    // Reject unknown meta_id, over-max-stack (2 swords), and mismatched empty.
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(appleH, 99999, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "unknown meta rejected");
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(swordH, 0, 2, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "over max stack rejected");
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(appleH, 0, 0, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "mismatched empty rejected");

                    // Accept valid swap (sword x1 in slot, empty cursor).
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(swordH, 0, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 1, boolOut[0], "valid result accepted");
                }
            );
            check(res != null && res[0].is(Items.DIAMOND_SWORD) && res[1].isEmpty(), "staged result applied");

            // Clear-on-trap (0-byte payload) discards staged result.
            ItemStack[] cleared = ic.withTestStackClickSession(
                new ItemStack(Items.APPLE, 1), ItemStack.EMPTY,
                normalSlot, HostQueryCodec.STACK_CLICK_ON_ME, HostQueryCodec.CLICK_ACTION_SECONDARY, true,
                () -> {
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(stickH, 0, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 1, boolOut[0], "staged before trap");
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, new byte[0], boolOut);
                    checkEq((byte) 1, boolOut[0], "cleared on trap");
                }
            );
            check(cleared == null, "trap clear discards result");

            // slot.mayPlace == false and allowMod == false both reject.
            ItemStack[] blockedSlot = ic.withTestStackClickSession(
                new ItemStack(Items.APPLE, 1), ItemStack.EMPTY,
                rejectSlot, HostQueryCodec.STACK_CLICK_ON_ME, HostQueryCodec.CLICK_ACTION_SECONDARY, true,
                () -> {
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(stickH, 0, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "slot.mayPlace=false rejected");
                }
            );
            check(blockedSlot == null, "rejectSlot has no result");

            ItemStack[] noMod = ic.withTestStackClickSession(
                new ItemStack(Items.APPLE, 1), ItemStack.EMPTY,
                normalSlot, HostQueryCodec.STACK_CLICK_ON_ME, HostQueryCodec.CLICK_ACTION_SECONDARY, false,
                () -> {
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(stickH, 0, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "allowMod=false rejected");
                }
            );
            check(noMod == null, "noMod has no result");

            rt.shutdown();

            // 7. Issue #807: post-GUI Ui.tooltip_show_item dispatches HOOK_ITEM_TOOLTIP with
            // TT_FLAG_SHOW_ITEM when screenExtractDepth is 0, skips during active native dispatch,
            // restores depth/flags on throw, and blocks recursive Ui.tooltip_show_item loops.
            runPostGuiShowItemChecks(tmp.resolve("post-gui"), regs, resolver);

            // 8. Issue #1179: Ui.client_text styled run encoding, truncation, and item/menu reads.
            runStyledClientTextChecks();

            // 9. Issue #1248: Ui.tooltip_hide_component hides one registered DataComponentType
            // ephemerally via TooltipDisplay.withHidden without mutating the ItemStack.
            runTooltipHideComponentChecks(tmp.resolve("hide-comp"), regs, resolver);

            return checks;
        }

        private static void runStyledClientTextChecks() {
            Style icons = Style.EMPTY.withFont(
                new net.minecraft.network.chat.FontDescription.Resource(Identifier.parse("example:icons")));
            Style defFont = Style.EMPTY.withFont(net.minecraft.network.chat.FontDescription.DEFAULT);
            Component line = Component.literal("a")
                .append(Component.literal("b").withStyle(net.minecraft.ChatFormatting.GOLD, net.minecraft.ChatFormatting.BOLD))
                .append(Component.literal("c").withStyle(s -> s
                    .withColor(0x000000)
                    .withItalic(true)
                    .withUnderlined(true)
                    .withStrikethrough(true)
                    .withObfuscated(true)))
                .append(Component.literal("\uE001").withStyle(icons))
                .append(Component.literal("d").withStyle(defFont));
            Mc264ClientText.EncodedRuns enc = Mc264ClientText.encodeRuns(List.of(line));
            checkEq(enc.bytes().length, enc.totalBytes(), "ct: exact total for styled line");
            checkEq(List.of(
                new DecodedRun(0, false, 0, "", "a"),
                new DecodedRun(0xFFAA00, true, HostQueryCodec.TT_STYLE_BOLD, "", "b"),
                new DecodedRun(0x000000, true,
                    HostQueryCodec.TT_STYLE_ITALIC | HostQueryCodec.TT_STYLE_UNDERLINE
                        | HostQueryCodec.TT_STYLE_STRIKETHROUGH | HostQueryCodec.TT_STYLE_OBFUSCATED,
                    "", "c"),
                new DecodedRun(0, false, 0, "example:icons", "\uE001"),
                new DecodedRun(0, false, 0, "", "d")
            ), decodeTextRuns(enc.bytes()), "ct: colors, black, all 5 flags, custom and default fonts");

            // Legacy section codes and unstyled newline run separating lines.
            Mc264ClientText.EncodedRuns legacy = Mc264ClientText.encodeRuns(List.of(
                Component.literal("x\u00a7ay\u00a7oz\u00a7rw"),
                Component.literal("next")
            ));
            checkEq(List.of(
                new DecodedRun(0, false, 0, "", "x"),
                new DecodedRun(0x55FF55, true, 0, "", "y"),
                new DecodedRun(0x55FF55, true, HostQueryCodec.TT_STYLE_ITALIC, "", "z"),
                new DecodedRun(0, false, 0, "", "w"),
                new DecodedRun(0, false, 0, "", "\n"),
                new DecodedRun(0, false, 0, "", "next")
            ), decodeTextRuns(legacy.bytes()), "ct: legacy section codes and newline separator");

            // Translations resolve; click, hover, and insertion are omitted and coalesced.
            Component stripped = Component.literal("one")
                .append(Component.literal("Two").withStyle(s -> s
                    .withInsertion("SECRET_INSERT")
                    .withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/op SECRET_CMD"))
                    .withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(Component.literal("SECRET_HOVER")))));
            Mc264ClientText.EncodedRuns strippedEnc = Mc264ClientText.encodeRuns(List.of(stripped));
            checkEq(List.of(new DecodedRun(0, false, 0, "", "oneTwo")),
                decodeTextRuns(strippedEnc.bytes()), "ct: click/hover/insertion omitted and merged");
            String strippedRaw = new String(strippedEnc.bytes(), StandardCharsets.ISO_8859_1);
            check(!strippedRaw.contains("SECRET_"), "ct: zero click/hover/insertion bytes leaked");

            Mc264ClientText.EncodedRuns tr = Mc264ClientText.encodeRuns(List.of(
                Component.translatableWithFallback("marrow.test.missing_key", "Hello %s", "World")
            ));
            checkEq(List.of(new DecodedRun(0, false, 0, "", "Hello World")),
                decodeTextRuns(tr.bytes()), "ct: translatable fallback resolved");
            checkEq(0, Mc264ClientText.encodeRuns(List.of(Component.empty())).totalBytes(), "ct: empty component -> 0");

            // > CLIENT_TEXT_MAX_BYTES with 3-byte UTF-8 chars truncates cleanly without splitting UTF-8 or records.
            String bigGlyphs = "\uE001".repeat(25_000); // 75,000 UTF-8 bytes
            Mc264ClientText.EncodedRuns big = Mc264ClientText.encodeRuns(List.of(Component.literal(bigGlyphs)));
            checkEq(12 + 75_000, big.totalBytes(), "ct: big totalBytes reports full encoded length");
            check(big.bytes().length <= Mc264ClientText.MAX_BYTES, "ct: big bytes capped at CLIENT_TEXT_MAX_BYTES");
            List<DecodedRun> bigRuns = decodeTextRuns(big.bytes());
            checkEq(1, bigRuns.size(), "ct: big truncated to 1 valid complete run");
            int expectedChars = (Mc264ClientText.MAX_BYTES - 12) / 3;
            checkEq(expectedChars, bigRuns.getFirst().text().length(), "ct: big keeps exact whole 3-byte glyphs");
            check(bigRuns.getFirst().text().indexOf('\uFFFD') < 0, "ct: no replacement char on truncation");

            // ItemStack name + lore + menu slot + MENU_SLOT_CARRIED.
            check(Mc264ClientText.stackLines(ItemStack.EMPTY).isEmpty(), "ct: empty stack -> empty");
            ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
            sword.set(DataComponents.CUSTOM_NAME, Component.literal("Blade").withStyle(net.minecraft.ChatFormatting.AQUA));
            sword.set(DataComponents.LORE, new net.minecraft.world.item.component.ItemLore(List.of(
                Component.literal("Sharp")
            )));
            List<Component> swordLines = Mc264ClientText.stackLines(sword);
            checkEq(2, swordLines.size(), "ct: sword name + 1 lore line");
            List<DecodedRun> swordRuns = decodeTextRuns(Mc264ClientText.encodeRuns(swordLines).bytes());
            checkEq(new DecodedRun(0x55FFFF, true, HostQueryCodec.TT_STYLE_ITALIC, "", "Blade"),
                swordRuns.get(0), "ct: custom name styled aqua + italic");
            checkEq(new DecodedRun(0, false, 0, "", "\n"), swordRuns.get(1), "ct: newline between name and lore");
            checkEq(new DecodedRun(0xAA00AA, true, HostQueryCodec.TT_STYLE_ITALIC, "", "Sharp"),
                swordRuns.get(2), "ct: lore uses vanilla dark_purple + italic");

            SimpleContainer inv = new SimpleContainer(2);
            inv.setItem(0, sword);
            net.minecraft.world.inventory.AbstractContainerMenu menu =
                new net.minecraft.world.inventory.AbstractContainerMenu(null, 1) {
                    {
                        addSlot(new Slot(inv, 0, 0, 0, Slot.Section.INVENTORY));
                        addSlot(new Slot(inv, 1, 18, 0, Slot.Section.INVENTORY));
                    }
                    @Override
                    public ItemStack quickMoveStack(net.minecraft.world.entity.player.Player p, int idx) {
                        return ItemStack.EMPTY;
                    }
                    @Override
                    public boolean stillValid(net.minecraft.world.entity.player.Player p) {
                        return true;
                    }
                };
            ItemStack carried = new ItemStack(Items.APPLE);
            carried.set(DataComponents.CUSTOM_NAME, Component.literal("Carried"));
            menu.setCarried(carried);
            checkEq(2, Mc264ClientText.stackLines(menu, 0L).size(), "ct: menu slot 0");
            check(Mc264ClientText.stackLines(menu, 1L).isEmpty(), "ct: menu empty slot 1");
            check(Mc264ClientText.stackLines(menu, 2L).isEmpty(), "ct: menu oob slot 2");
            check(Mc264ClientText.stackLines(menu, -1L).isEmpty(), "ct: menu negative slot");
            checkEq("Carried", Mc264ClientText.stackLines(menu, Integer.toUnsignedLong(HostQueryCodec.MENU_SLOT_CARRIED))
                .getFirst().getString(), "ct: MENU_SLOT_CARRIED");
            check(Mc264ClientText.stackLines((net.minecraft.world.inventory.AbstractContainerMenu) null, 0L).isEmpty(),
                "ct: null menu");
            check(Mc264ClientText.entityText(null) == null, "ct: null entity -> null");
        }

        private static void runPostGuiShowItemChecks(
            Path dir,
            HolderLookup.Provider regs,
            java.util.function.LongFunction<Item> resolver
        ) throws Exception {
            Files.createDirectories(dir);
            StubTooltipBackend be = new StubTooltipBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(be, dir, HostAbi.MC_26_4_1, true, false, false);
            check(rt.init(0L), "i807: runtime init");
            try {
                OffHeapRegion fr = rt.hostFrame();
                fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ITEM_TOOLTIP | HostAbi.HOOK_HUD_2D);
                rt.syncHooksMask();

                Mc264StackSerializer ser = new Mc264StackSerializer(() -> regs, resolver, rt.diagnostics());
                java.util.function.ToIntFunction<ItemStack> interner = st -> rt.componentBridge().internStack(st, ser);
                Mc264ItemComponents ic = new Mc264ItemComponents(
                    rt, ser, () -> regs, resolver, interner, id -> null, null, null
                );
                Mc264TooltipBridge bridge = new Mc264TooltipBridge(interner, rt, ic);
                bridge.install();

                Item.TooltipContext ttCtx = Item.TooltipContext.EMPTY;
                long paperH = Xxh64.hash("minecraft:paper");
                long appleH = Xxh64.hash("minecraft:apple");
                long swordH = Xxh64.hash("minecraft:diamond_sword");
                ItemStack template = new ItemStack(Items.PAPER, 1);
                template.set(DataComponents.CUSTOM_NAME, Component.literal("Template"));
                int templateMeta = interner.applyAsInt(template);
                check(templateMeta > 0, "i807: template meta interned");

                byte[] boolOut = new byte[1];
                int[] tooltipCalls = new int[1];

                // 7a. Outside screen extraction (depth 0), HOOK_ITEM_TOOLTIP stays inactive.
                checkEq(0, bridge.screenExtractDepth(), "i807: initial depth 0");
                check(!bridge.canDispatchTooltipLines(), "i807: inactive at depth 0");
                check(bridge.dispatchTooltipLines(template, ttCtx, null, TooltipFlag.Default.NORMAL, 0) == null,
                    "i807: dispatchTooltipLines skipped at depth 0");
                check(Mc264TooltipBridge.onGetTooltipLines(template, ttCtx, null, TooltipFlag.Default.NORMAL) == null,
                    "i807: onGetTooltipLines skipped at depth 0");
                checkEq(0, tooltipCalls[0], "i807: zero dispatches at depth 0");

                // 7b. Post-GUI flush elevates screenExtractDepth (0 -> 1 -> 0), dispatches
                // HOOK_ITEM_TOOLTIP with TT_FLAG_SHOW_ITEM and request coords, and keeps added lines.
                checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                    packShowItem(paperH, templateMeta, 1, 120, 80), boolOut), "i807: queue len");
                checkEq((byte) 1, boolOut[0], "i807: queue accepted");
                check(bridge.canFlushPostGuiShowItem(), "i807: pending flush ready");
                check(!Mc264TooltipBridge.hasPendingPostGuiShowItem(null), "i807: null mc hasPending false");
                Mc264TooltipBridge.flushPostGuiShowItem(null);
                check(bridge.canFlushPostGuiShowItem(), "i807: null mc flush preserves request");

                int expectedFlags = HostQueryCodec.TT_FLAG_SHOW_ITEM | HostQueryCodec.TT_FLAG_SHIFT;
                be.onDispatch = hookBit -> {
                    if (hookBit != HostAbi.HOOK_ITEM_TOOLTIP) {
                        return 0;
                    }
                    tooltipCalls[0]++;
                    check(rt.isInNativeDispatch(), "i807: in native dispatch during hook");
                    checkEq(paperH, fr.getLong(HostAbi.HF_HELD_STACK), "i807: frame item hash");
                    checkEq(1, fr.getInt(HostAbi.HF_HELD_STACK + 8L), "i807: frame count");
                    checkEq(templateMeta, fr.getInt(HostAbi.HF_HELD_STACK + 12L), "i807: frame meta");
                    checkEq(expectedFlags, fr.getInt(HostAbi.HF_INTERACT_FLAGS), "i807: frame flags");

                    byte[] ctxBuf = new byte[HostQueryCodec.TOOLTIP_CONTEXT_BYTES];
                    checkEq((long) HostQueryCodec.TOOLTIP_CONTEXT_BYTES,
                        ic.handle(HostQueryCodec.OP_TOOLTIP_CONTEXT, new byte[0], ctxBuf), "i807: ctx len");
                    ByteBuffer cb = ByteBuffer.wrap(ctxBuf).order(ByteOrder.LITTLE_ENDIAN);
                    checkEq(paperH, cb.getLong(0), "i807: ctx hash");
                    checkEq(templateMeta, cb.getInt(8), "i807: ctx meta");
                    checkEq(1, cb.getInt(12), "i807: ctx count");
                    checkEq(expectedFlags, cb.getInt(16), "i807: ctx flags");
                    checkEq(-1, cb.getInt(20), "i807: ctx containerId");
                    checkEq(-1, cb.getInt(24), "i807: ctx slotIndex");
                    checkEq(120, cb.getInt(44), "i807: ctx mouseX");
                    checkEq(80, cb.getInt(48), "i807: ctx mouseY");
                    checkEq(HostQueryCodec.TT_KIND_LINES, cb.get(52), "i807: ctx kind");

                    byte[] addOut = new byte[1];
                    checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_ADD_LINE,
                        packAddLine("Name: MiniHouse", 0xAAAAAAFF, 0), addOut), "i807: add_line len");
                    checkEq((byte) 1, addOut[0], "i807: add_line accepted");

                    byte[] supOut = new byte[1];
                    ByteBuffer supIn = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(HostQueryCodec.TT_SUPPRESS_IMAGE);
                    checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_SUPPRESS, supIn.array(), supOut),
                        "i807: suppress len");
                    checkEq((byte) 1, supOut[0], "i807: suppress accepted");
                    return 1;
                };

                List<List<Component>> captured = new ArrayList<>();
                ItemStack[] emittedStack = new ItemStack[1];
                boolean flushed = bridge.flushPendingPostGuiShowItem((stack, x, y) -> {
                    emittedStack[0] = stack;
                    checkEq(120, x, "i807: emit x");
                    checkEq(80, y, "i807: emit y");
                    checkEq(1, stack.getCount(), "i807: emit count");
                    checkEq(1, bridge.screenExtractDepth(), "i807: depth elevated to 1");
                    check(bridge.canDispatchTooltipLines(), "i807: active during post-GUI flush");
                    List<Component> lines = bridge.dispatchTooltipLines(
                        stack, ttCtx, null, TooltipFlag.Default.NORMAL, HostQueryCodec.TT_FLAG_SHIFT);
                    captured.add(lines);
                    checkEq(Optional.empty(), Mc264TooltipBridge.onGetTooltipImage(stack),
                        "i807: pendingSession active for image suppression");
                });
                check(flushed, "i807: flush ran");
                checkEq(1, tooltipCalls[0], "i807: HOOK_ITEM_TOOLTIP dispatched once");
                checkEq(1, captured.size(), "i807: captured 1 tooltip");
                List<Component> lines = captured.get(0);
                check(lines != null && lines.size() == 2, "i807: title + mod line returned");
                checkEq("Template", lines.get(0).getString(), "i807: line 0 title");
                checkEq("Name: MiniHouse", lines.get(1).getString(), "i807: line 1 mod line");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth restored to 0");
                check(!bridge.canDispatchTooltipLines(), "i807: inactive after flush");
                check(!bridge.canFlushPostGuiShowItem(), "i807: one-shot consumed");
                check(Mc264TooltipBridge.onGetTooltipImage(emittedStack[0]) == null,
                    "i807: pendingSession cleared after flush");
                check(!bridge.flushPendingPostGuiShowItem((s, x, y) -> {
                    throw new AssertionError("should not re-emit consumed request");
                }), "i807: second flush is no-op");

                // 7c. Flush must NOT run (or drop pendingShowItem) while a native dispatch is active.
                int[] hudEmits = new int[1];
                int[] nestedTooltipCalls = new int[1];
                be.onDispatch = hookBit -> {
                    if (hookBit == HostAbi.HOOK_HUD_2D) {
                        check(rt.isInNativeDispatch(), "i807: inside HOOK_HUD_2D dispatch");
                        byte[] qOut = new byte[1];
                        ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                            packShowItem(swordH, 0, 99, 15, 25), qOut);
                        checkEq((byte) 1, qOut[0], "i807: queue allowed during on_hud_2d");
                        check(!bridge.canFlushPostGuiShowItem(), "i807: flush blocked in native dispatch");
                        check(!bridge.flushPendingPostGuiShowItem((s, x, y) -> hudEmits[0]++),
                            "i807: flushPending returns false in native dispatch");
                        checkEq(0, rt.dispatchItemTooltip(paperH, 1, templateMeta, 0),
                            "i807: dispatchItemTooltip blocked in native dispatch");
                        return 0;
                    }
                    if (hookBit == HostAbi.HOOK_ITEM_TOOLTIP) {
                        nestedTooltipCalls[0]++;
                        return 1;
                    }
                    return 0;
                };
                rt.onHud2d(0.5f);
                check(!rt.isInNativeDispatch(), "i807: exited HOOK_HUD_2D");
                checkEq(0, hudEmits[0], "i807: emitter not invoked during native dispatch");
                checkEq(0, nestedTooltipCalls[0], "i807: no nested tooltip dispatch during on_hud_2d");
                check(bridge.canFlushPostGuiShowItem(), "i807: queued request preserved until after dispatch");
                check(bridge.flushPendingPostGuiShowItem((stack, x, y) -> {
                    checkEq(1, stack.getCount(), "i807: count clamped to max stack size");
                    checkEq(15, x, "i807: preserved x");
                    checkEq(25, y, "i807: preserved y");
                    bridge.dispatchTooltipLines(stack, ttCtx, null, TooltipFlag.Default.NORMAL, 0);
                }), "i807: deferred flush succeeds after native dispatch");
                checkEq(1, nestedTooltipCalls[0], "i807: deferred tooltip dispatched once");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth 0 after deferred flush");

                // 7d. Recursive Ui.tooltip_show_item inside HOOK_ITEM_TOOLTIP (and inside post-GUI
                // flush) is rejected so it cannot loop synchronously or across frames.
                int[] recCalls = new int[1];
                int[] recEmits = new int[1];
                ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                    packShowItem(paperH, templateMeta, 1, 40, 50), boolOut);
                checkEq((byte) 1, boolOut[0], "i807: rec initial queue accepted");
                be.onDispatch = hookBit -> {
                    if (hookBit != HostAbi.HOOK_ITEM_TOOLTIP) {
                        return 0;
                    }
                    recCalls[0]++;
                    byte[] rOut = new byte[1];
                    checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                        packShowItem(appleH, 0, 1, 60, 70), rOut), "i807: rec show_item len");
                    checkEq((byte) 0, rOut[0], "i807: rec show_item rejected inside HOOK_ITEM_TOOLTIP");
                    check(!bridge.canFlushPostGuiShowItem(), "i807: rec canFlush false inside hook");
                    check(!bridge.flushPendingPostGuiShowItem((s, x, y) -> recEmits[0]++),
                        "i807: rec flush blocked inside hook");
                    check(bridge.dispatchTooltipLines(template, ttCtx, null, TooltipFlag.Default.NORMAL, 0) == null,
                        "i807: nested dispatchTooltipLines blocked inside hook");
                    return 1;
                };
                check(bridge.flushPendingPostGuiShowItem((stack, x, y) -> {
                    bridge.dispatchTooltipLines(stack, ttCtx, null, TooltipFlag.Default.NORMAL, 0);
                    byte[] rOut = new byte[1];
                    ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                        packShowItem(appleH, 0, 1, 60, 70), rOut);
                    checkEq((byte) 0, rOut[0], "i807: show_item rejected during post-GUI flush");
                    check(!bridge.flushPendingPostGuiShowItem((s, rx, ry) -> recEmits[0]++),
                        "i807: re-entrant flush blocked during post-GUI flush");
                }), "i807: rec outer flush ran");
                checkEq(1, recCalls[0], "i807: rec hook ran exactly once");
                checkEq(0, recEmits[0], "i807: rec nested emitter never ran");
                check(!bridge.canFlushPostGuiShowItem(), "i807: no cross-frame requeue left behind");
                check(!bridge.flushPendingPostGuiShowItem((s, x, y) -> recEmits[0]++),
                    "i807: next-frame flush is no-op");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth 0 after rec flush");

                // 7e. Exception inside emitter or HOOK_ITEM_TOOLTIP restores depth and clears flags.
                ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                    packShowItem(appleH, 0, 1, 10, 20), boolOut);
                checkEq((byte) 1, boolOut[0], "i807: fresh queue accepted after rec flush");
                be.onDispatch = hookBit -> {
                    throw new IllegalStateException("i807-hook-boom");
                };
                boolean threw = false;
                try {
                    bridge.flushPendingPostGuiShowItem((stack, x, y) ->
                        bridge.dispatchTooltipLines(stack, ttCtx, null, TooltipFlag.Default.NORMAL, 0));
                } catch (IllegalStateException expected) {
                    threw = true;
                }
                check(threw, "i807: hook exception propagated");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth restored after throw");
                check(!bridge.canDispatchTooltipLines(), "i807: inactive after throw");
                check(!bridge.canFlushPostGuiShowItem(), "i807: no pending after throw");
                check(!rt.isInNativeDispatch(), "i807: native dispatch cleared after throw");

                // Verify emittingShowItem / inPostGuiFlush were cleared and next request succeeds.
                ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                    packShowItem(appleH, 0, 1, 30, 35), boolOut);
                checkEq((byte) 1, boolOut[0], "i807: queue accepted after throw");
                int[] afterThrow = new int[1];
                be.onDispatch = hookBit -> {
                    if (hookBit == HostAbi.HOOK_ITEM_TOOLTIP) {
                        afterThrow[0]++;
                    }
                    return 0;
                };
                check(bridge.flushPendingPostGuiShowItem((stack, x, y) ->
                    bridge.dispatchTooltipLines(stack, ttCtx, null, TooltipFlag.Default.NORMAL, 0)),
                    "i807: flush succeeds after throw");
                checkEq(1, afterThrow[0], "i807: hook dispatched after throw recovery");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth 0 after recovery");

                // 7f. Nested depth restore (1 -> 2 -> 1) when an outer screen extract is active.
                Mc264TooltipBridge.onScreenExtractHead(null, null);
                try {
                    checkEq(1, bridge.screenExtractDepth(), "i807: outer depth 1");
                    ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                        packShowItem(appleH, 0, 1, 5, 6), boolOut);
                    checkEq((byte) 1, boolOut[0], "i807: nested queue accepted");
                    boolean nestedThrew = false;
                    try {
                        bridge.flushPendingPostGuiShowItem((stack, x, y) -> {
                            checkEq(2, bridge.screenExtractDepth(), "i807: nested depth 2");
                            throw new IllegalStateException("i807-nested-boom");
                        });
                    } catch (IllegalStateException expected) {
                        nestedThrew = true;
                    }
                    check(nestedThrew, "i807: nested throw propagated");
                    checkEq(1, bridge.screenExtractDepth(), "i807: outer depth 1 restored");
                } finally {
                    Mc264TooltipBridge.onScreenExtractExit();
                }
                checkEq(0, bridge.screenExtractDepth(), "i807: depth 0 after outer exit");
                bridge.reset();
            } finally {
                rt.shutdown();
            }
        }

        private static byte[] packU64(long v) {
            return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array();
        }

        private static byte[] packU32(int v) {
            return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array();
        }

        private static List<String> lineStrings(List<Component> lines) {
            List<String> out = new ArrayList<>(lines.size());
            for (Component c : lines) {
                out.add(c.getString());
            }
            return out;
        }

        private static void runTooltipHideComponentChecks(
            Path dir,
            HolderLookup.Provider regs,
            java.util.function.LongFunction<Item> resolver
        ) throws Exception {
            Files.createDirectories(dir);
            int op = HostQueryCodec.OP_TOOLTIP_HIDE_COMPONENT;
            long trimHash = Xxh64.hash("minecraft:trim");
            long enchHash = Xxh64.hash("minecraft:enchantments");
            long attrHash = Xxh64.hash("minecraft:attribute_modifiers");
            long dispHash = Xxh64.hash("minecraft:tooltip_display");
            long customNameHash = Xxh64.hash("minecraft:custom_name");
            long itemNameHash = Xxh64.hash("minecraft:item_name");
            long unknownHash = Xxh64.hash("minecraft:does_not_exist_1248");

            // Registry resolution via xxh64("ns:path", 0).
            check(Mc264TooltipBridge.resolveComponentType(0L) == null, "i1248: resolve 0 -> null");
            checkEq(DataComponents.TRIM, Mc264TooltipBridge.resolveComponentType(trimHash), "i1248: resolve trim");
            checkEq(DataComponents.ENCHANTMENTS, Mc264TooltipBridge.resolveComponentType(enchHash), "i1248: resolve enchantments");
            checkEq(DataComponents.ATTRIBUTE_MODIFIERS, Mc264TooltipBridge.resolveComponentType(attrHash), "i1248: resolve attribute_modifiers");
            checkEq(DataComponents.TOOLTIP_DISPLAY, Mc264TooltipBridge.resolveComponentType(dispHash), "i1248: resolve tooltip_display");
            checkEq(DataComponents.CUSTOM_NAME, Mc264TooltipBridge.resolveComponentType(customNameHash), "i1248: resolve custom_name");
            checkEq(DataComponents.ITEM_NAME, Mc264TooltipBridge.resolveComponentType(itemNameHash), "i1248: resolve item_name");
            check(Mc264TooltipBridge.resolveComponentType(unknownHash) == null, "i1248: resolve unknown -> null");

            StubTooltipBackend be = new StubTooltipBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(be, dir, HostAbi.MC_26_4_1, true, false, false);
            check(rt.init(0L), "i1248: runtime init");
            try {
                OffHeapRegion fr = rt.hostFrame();
                fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ITEM_TOOLTIP);
                rt.syncHooksMask();

                Mc264StackSerializer ser = new Mc264StackSerializer(() -> regs, resolver, rt.diagnostics());
                java.util.function.ToIntFunction<ItemStack> interner = st -> rt.componentBridge().internStack(st, ser);
                Mc264ItemComponents ic = new Mc264ItemComponents(
                    rt, ser, () -> regs, resolver, interner, id -> null, null, null
                );

                // Dedicated-server shape (no clientTooltipHandler installed) returns ERR_NOT_FOUND.
                byte[] out = new byte[1];
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ic.handle(op, packU64(trimHash), out),
                    "i1248: no client tooltip handler -> ERR_NOT_FOUND");

                Mc264TooltipBridge bridge = new Mc264TooltipBridge(interner, rt, ic);
                bridge.install();

                // Malformed buffers and calls outside HOOK_ITEM_TOOLTIP.
                checkEq(HostQueryCodec.ERR_NOT_FOUND, bridge.handle(op, null, out), "i1248: null in");
                checkEq(HostQueryCodec.ERR_NOT_FOUND, bridge.handle(op, packU64(trimHash), null), "i1248: null out");
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ic.handle(op, new byte[0], out), "i1248: 0B in");
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ic.handle(op, new byte[7], out), "i1248: 7B in");
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ic.handle(op, new byte[9], out), "i1248: 9B in");
                checkEq(HostQueryCodec.ERR_NOT_FOUND, ic.handle(op, packU64(trimHash), new byte[0]), "i1248: 0B out");
                out[0] = 1;
                checkEq(1L, ic.handle(op, packU64(trimHash), out), "i1248: outside hook len");
                checkEq((byte) 0, out[0], "i1248: outside hook -> false");
                out[0] = 1;
                checkEq(1L, ic.handle(op, packU64(0L), out), "i1248: zero outside hook len");
                checkEq((byte) 0, out[0], "i1248: zero outside hook -> false");

                // Real trimmed, enchanted, lored iron chestplate on 26.4.1.
                var gold = regs.lookupOrThrow(net.minecraft.core.registries.Registries.TRIM_MATERIAL)
                    .getOrThrow(net.minecraft.world.item.equipment.trim.TrimMaterials.GOLD);
                var coast = regs.lookupOrThrow(net.minecraft.core.registries.Registries.TRIM_PATTERN)
                    .getOrThrow(net.minecraft.world.item.equipment.trim.TrimPatterns.COAST);
                var trim = new net.minecraft.world.item.equipment.trim.ArmorTrim(gold, coast);
                var prot = regs.lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                    .getOrThrow(net.minecraft.world.item.enchantment.Enchantments.PROTECTION);
                // Bind empty tags on the standalone VanillaRegistries Holder.Reference so
                // Enchantment.getFullname's curse-tag check works outside a live server reload.
                java.lang.reflect.Method bindTags =
                    net.minecraft.core.Holder.Reference.class.getDeclaredMethod("bindTags", java.util.Collection.class);
                bindTags.setAccessible(true);
                bindTags.invoke(prot, List.of());

                ItemStack chest = new ItemStack(Items.IRON_CHESTPLATE, 1);
                chest.set(DataComponents.TRIM, trim);
                chest.enchant(prot, 4);
                chest.set(DataComponents.LORE, new net.minecraft.world.item.component.ItemLore(
                    List.of(Component.literal("Lore line 1248"))));
                var origDisplay = chest.get(DataComponents.TOOLTIP_DISPLAY);
                ItemStack beforeCopy = chest.copy();

                Item.TooltipContext ttCtx = Item.TooltipContext.EMPTY;
                List<Component> trimOnlyComps = new ArrayList<>();
                trim.addToTooltip(ttCtx, trimOnlyComps::add, TooltipFlag.Default.NORMAL, chest);
                List<String> trimOnly = lineStrings(trimOnlyComps);
                checkEq(3, trimOnly.size(), "i1248: vanilla armor trim emits 3 lines");
                String enchLine = net.minecraft.world.item.enchantment.Enchantment.getFullname(prot, 4).getString();

                List<String> baseline = lineStrings(chest.getTooltipLines(ttCtx, null, TooltipFlag.Default.NORMAL));
                for (String tl : trimOnly) {
                    check(baseline.contains(tl), "i1248: baseline contains trim line: " + tl);
                }
                check(baseline.contains(enchLine), "i1248: baseline contains enchantment line: " + enchLine);
                check(baseline.contains("Lore line 1248"), "i1248: baseline contains lore line");

                Mc264TooltipBridge.onScreenExtractHead(null, null);
                try {
                    // 9a. Hide minecraft:trim, verify dedup, zero/unknown rejection, other mod lines preserved, and non-mutation.
                    be.onDispatch = hookBit -> {
                        if (hookBit != HostAbi.HOOK_ITEM_TOOLTIP) {
                            return 0;
                        }
                        byte[] r = new byte[1];
                        checkEq(1L, ic.handle(op, packU64(trimHash), r), "i1248a: hide trim len");
                        checkEq((byte) 1, r[0], "i1248a: hide trim -> true");
                        r[0] = 0;
                        checkEq(1L, ic.handle(op, packU64(trimHash), r), "i1248a: dup trim len");
                        checkEq((byte) 1, r[0], "i1248a: dup trim -> true");
                        checkEq(1L, ic.handle(op, packU64(0L), r), "i1248a: zero len");
                        checkEq((byte) 0, r[0], "i1248a: zero -> false");
                        r[0] = 1;
                        checkEq(1L, ic.handle(op, packU64(unknownHash), r), "i1248a: unknown len");
                        checkEq((byte) 0, r[0], "i1248a: unknown -> false");
                        checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_ADD_LINE,
                            packAddLine("Trim: Coast (Gold)", 0xFFAA00FF, HostQueryCodec.TT_LINE_AFTER_TITLE), r),
                            "i1248a: add replacement len");
                        checkEq((byte) 1, r[0], "i1248a: add replacement -> true");
                        checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_ADD_LINE,
                            packAddLine("Other mod line", 0xAAAAAAFF, 0), r),
                            "i1248a: add other mod line len");
                        checkEq((byte) 1, r[0], "i1248a: add other mod line -> true");
                        return 1;
                    };
                    List<Component> noTrimComps = bridge.dispatchTooltipLines(
                        chest, ttCtx, null, TooltipFlag.Default.NORMAL, 0);
                    check(noTrimComps != null, "i1248a: returned modified lines");
                    List<String> noTrim = lineStrings(noTrimComps);
                    checkEq(baseline.get(0), noTrim.get(0), "i1248a: title preserved");
                    checkEq("Trim: Coast (Gold)", noTrim.get(1), "i1248a: after-title replacement line");
                    checkEq("Other mod line", noTrim.get(noTrim.size() - 1), "i1248a: other mod line preserved");
                    for (String tl : trimOnly) {
                        check(!noTrim.contains(tl), "i1248a: trim line hidden: " + tl);
                    }
                    check(noTrim.contains(enchLine), "i1248a: enchantment preserved");
                    check(noTrim.contains("Lore line 1248"), "i1248a: lore preserved");
                    checkEq(baseline.size() - trimOnly.size() + 2, noTrim.size(), "i1248a: exact line count");
                    check(ItemStack.matches(beforeCopy, chest), "i1248a: ItemStack not mutated");
                    checkEq(origDisplay, chest.get(DataComponents.TOOLTIP_DISPLAY), "i1248a: TOOLTIP_DISPLAY untouched");
                    checkEq(trim, chest.get(DataComponents.TRIM), "i1248a: TRIM untouched");
                    checkEq(baseline, lineStrings(chest.getTooltipLines(ttCtx, null, TooltipFlag.Default.NORMAL)),
                        "i1248a: vanilla getTooltipLines still matches baseline");

                    // 9b. Per-tooltip reset: next tooltip requesting only unknown/0 returns null (unchanged).
                    be.onDispatch = hookBit -> {
                        byte[] r = new byte[] { 1 };
                        checkEq(1L, ic.handle(op, packU64(unknownHash), r), "i1248b: unknown len");
                        checkEq((byte) 0, r[0], "i1248b: unknown -> false");
                        r[0] = 1;
                        checkEq(1L, ic.handle(op, packU64(0L), r), "i1248b: zero len");
                        checkEq((byte) 0, r[0], "i1248b: zero -> false");
                        return 1;
                    };
                    check(bridge.dispatchTooltipLines(chest, ttCtx, null, TooltipFlag.Default.NORMAL, 0) == null,
                        "i1248b: previous hidden component did not leak and unknown-only is unchanged");

                    // 9c. Hide minecraft:enchantments + coexist with tooltip_suppress (LORE | IMAGE).
                    be.onDispatch = hookBit -> {
                        byte[] r = new byte[1];
                        checkEq(1L, ic.handle(op, packU64(enchHash), r), "i1248c: hide ench len");
                        checkEq((byte) 1, r[0], "i1248c: hide ench -> true");
                        checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_SUPPRESS,
                            packU32(HostQueryCodec.TT_SUPPRESS_LORE | HostQueryCodec.TT_SUPPRESS_IMAGE), r),
                            "i1248c: suppress len");
                        checkEq((byte) 1, r[0], "i1248c: suppress -> true");
                        return 1;
                    };
                    List<Component> noEnchLoreComps = bridge.dispatchTooltipLines(
                        chest, ttCtx, null, TooltipFlag.Default.NORMAL, 0);
                    check(noEnchLoreComps != null, "i1248c: returned modified lines");
                    List<String> noEnchLore = lineStrings(noEnchLoreComps);
                    check(!noEnchLore.contains(enchLine), "i1248c: enchantment hidden");
                    check(!noEnchLore.contains("Lore line 1248"), "i1248c: lore hidden via tooltip_suppress");
                    for (String tl : trimOnly) {
                        check(noEnchLore.contains(tl), "i1248c: trim restored and visible: " + tl);
                    }
                    checkEq(Optional.empty(), Mc264TooltipBridge.onGetTooltipImage(chest),
                        "i1248c: TT_SUPPRESS_IMAGE preserved");
                    check(ItemStack.matches(beforeCopy, chest), "i1248c: ItemStack not mutated");

                    // 9d. Pre-existing DataComponents.TOOLTIP_DISPLAY is merged ephemerally and never mutated.
                    ItemStack preHidden = chest.copy();
                    var customDisp = net.minecraft.world.item.component.TooltipDisplay.DEFAULT
                        .withHidden(DataComponents.LORE, true);
                    preHidden.set(DataComponents.TOOLTIP_DISPLAY, customDisp);
                    be.onDispatch = hookBit -> {
                        byte[] r = new byte[1];
                        checkEq(1L, ic.handle(op, packU64(trimHash), r), "i1248d: hide trim len");
                        checkEq((byte) 1, r[0], "i1248d: hide trim -> true");
                        return 1;
                    };
                    List<String> merged = lineStrings(bridge.dispatchTooltipLines(
                        preHidden, ttCtx, null, TooltipFlag.Default.NORMAL, 0));
                    check(!merged.contains("Lore line 1248"), "i1248d: stack-hidden lore stays hidden");
                    for (String tl : trimOnly) {
                        check(!merged.contains(tl), "i1248d: hook-hidden trim hidden: " + tl);
                    }
                    check(merged.contains(enchLine), "i1248d: enchantment stays visible");
                    checkEq(customDisp, preHidden.get(DataComponents.TOOLTIP_DISPLAY),
                        "i1248d: pre-existing TOOLTIP_DISPLAY untouched");
                    checkEq(1, preHidden.get(DataComponents.TOOLTIP_DISPLAY).hiddenComponents().size(),
                        "i1248d: pre-existing hiddenComponents size stays 1");
                    check(!preHidden.get(DataComponents.TOOLTIP_DISPLAY).hiddenComponents().contains(DataComponents.TRIM),
                        "i1248d: TRIM not leaked into stack TOOLTIP_DISPLAY");

                    // 9e. Safe with tooltip_display, custom_name, and item_name (title and details stay intact).
                    ItemStack named = chest.copy();
                    named.set(DataComponents.CUSTOM_NAME, Component.literal("Hero Plate"));
                    ItemStack namedBefore = named.copy();
                    List<String> namedBase = lineStrings(named.getTooltipLines(ttCtx, null, TooltipFlag.Default.NORMAL));
                    be.onDispatch = hookBit -> {
                        byte[] r = new byte[1];
                        checkEq(1L, ic.handle(op, packU64(dispHash), r), "i1248e: tooltip_display len");
                        checkEq((byte) 1, r[0], "i1248e: tooltip_display -> true");
                        checkEq(1L, ic.handle(op, packU64(customNameHash), r), "i1248e: custom_name len");
                        checkEq((byte) 1, r[0], "i1248e: custom_name -> true");
                        checkEq(1L, ic.handle(op, packU64(itemNameHash), r), "i1248e: item_name len");
                        checkEq((byte) 1, r[0], "i1248e: item_name -> true");
                        return 1;
                    };
                    List<String> namedOut = lineStrings(bridge.dispatchTooltipLines(
                        named, ttCtx, null, TooltipFlag.Default.NORMAL, 0));
                    checkEq("Hero Plate", namedOut.get(0), "i1248e: custom name preserved");
                    checkEq(namedBase, namedOut, "i1248e: lines unchanged and no crash");
                    check(ItemStack.matches(namedBefore, named), "i1248e: named stack not mutated");

                    // 9f. Bounded at TOOLTIP_HIDDEN_COMPONENTS_MAX (64), dedup at cap returns true, unknown uses no slot.
                    List<Long> first64 = new ArrayList<>();
                    for (Identifier id : BuiltInRegistries.DATA_COMPONENT_TYPE.keySet()) {
                        long h = Xxh64.hash(id.toString());
                        if (h != 0L && h != trimHash && !first64.contains(h)) {
                            first64.add(h);
                            if (first64.size() == HostQueryCodec.TOOLTIP_HIDDEN_COMPONENTS_MAX) {
                                break;
                            }
                        }
                    }
                    checkEq(HostQueryCodec.TOOLTIP_HIDDEN_COMPONENTS_MAX, first64.size(),
                        "i1248f: registry has at least 64 non-trim components");
                    be.onDispatch = hookBit -> {
                        byte[] r = new byte[1];
                        checkEq(1L, ic.handle(op, packU64(unknownHash), r), "i1248f: unknown len");
                        checkEq((byte) 0, r[0], "i1248f: unknown -> false");
                        checkEq(1L, ic.handle(op, packU64(0L), r), "i1248f: zero len");
                        checkEq((byte) 0, r[0], "i1248f: zero -> false");
                        for (int i = 0; i < first64.size(); i++) {
                            r[0] = 0;
                            checkEq(1L, ic.handle(op, packU64(first64.get(i)), r), "i1248f: slot " + i + " len");
                            checkEq((byte) 1, r[0], "i1248f: slot " + i + " accepted");
                        }
                        // Duplicate of an already-hidden component still returns true at cap.
                        r[0] = 0;
                        checkEq(1L, ic.handle(op, packU64(first64.get(0)), r), "i1248f: dup at cap len");
                        checkEq((byte) 1, r[0], "i1248f: dup at cap -> true");
                        // 65th distinct component (minecraft:trim) is rejected.
                        r[0] = 1;
                        checkEq(1L, ic.handle(op, packU64(trimHash), r), "i1248f: 65th len");
                        checkEq((byte) 0, r[0], "i1248f: 65th -> false");
                        return 1;
                    };
                    List<String> cappedOut = lineStrings(bridge.dispatchTooltipLines(
                        chest, ttCtx, null, TooltipFlag.Default.NORMAL, 0));
                    for (String tl : trimOnly) {
                        check(cappedOut.contains(tl), "i1248f: rejected 65th trim stays visible: " + tl);
                    }

                    // 9g. Coexistence with TT_SUPPRESS_ALL and cap reset on next tooltip.
                    be.onDispatch = hookBit -> {
                        byte[] r = new byte[1];
                        checkEq(1L, ic.handle(op, packU64(trimHash), r), "i1248g: trim after cap reset len");
                        checkEq((byte) 1, r[0], "i1248g: trim after cap reset -> true");
                        checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_SUPPRESS,
                            packU32(HostQueryCodec.TT_SUPPRESS_ALL), r), "i1248g: suppress all len");
                        checkEq((byte) 1, r[0], "i1248g: suppress all -> true");
                        return 1;
                    };
                    List<Component> allSup = bridge.dispatchTooltipLines(
                        chest, ttCtx, null, TooltipFlag.Default.NORMAL, 0);
                    check(allSup != null && allSup.isEmpty(), "i1248g: TT_SUPPRESS_ALL returns empty list");
                    checkEq(Optional.empty(), Mc264TooltipBridge.onGetTooltipImage(chest),
                        "i1248g: TT_SUPPRESS_ALL hides tooltip image");

                    // 9h. Stack with hideTooltip=true (non-creative) stays hidden when hiding a component.
                    ItemStack hideAll = chest.copy();
                    hideAll.set(DataComponents.TOOLTIP_DISPLAY,
                        new net.minecraft.world.item.component.TooltipDisplay(
                            true, true, it.unimi.dsi.fastutil.objects.ReferenceSortedSets.emptySet()));
                    be.onDispatch = hookBit -> {
                        byte[] r = new byte[1];
                        checkEq(1L, ic.handle(op, packU64(trimHash), r), "i1248h: hide trim len");
                        checkEq((byte) 1, r[0], "i1248h: hide trim -> true");
                        return 1;
                    };
                    List<Component> hiddenAllOut = bridge.dispatchTooltipLines(
                        hideAll, ttCtx, null, TooltipFlag.Default.NORMAL, 0);
                    check(hiddenAllOut != null && hiddenAllOut.isEmpty(), "i1248h: hideTooltip=true stays empty");

                    // 9i. reset() clears active session, hidden components, and cached index cleanly.
                    be.onDispatch = hookBit -> {
                        byte[] r = new byte[1];
                        checkEq(1L, ic.handle(op, packU64(trimHash), r), "i1248i: hide trim before reset len");
                        checkEq((byte) 1, r[0], "i1248i: hide trim before reset -> true");
                        bridge.reset();
                        r[0] = 1;
                        checkEq(1L, ic.handle(op, packU64(enchHash), r), "i1248i: hide after reset len");
                        checkEq((byte) 0, r[0], "i1248i: hide after reset -> false");
                        return 1;
                    };
                    check(bridge.dispatchTooltipLines(chest, ttCtx, null, TooltipFlag.Default.NORMAL, 0) == null,
                        "i1248i: reset cleared active session hiddenComponents");
                    checkEq(DataComponents.TRIM, Mc264TooltipBridge.resolveComponentType(trimHash),
                        "i1248i: index rebuilds cleanly after reset");
                } finally {
                    Mc264TooltipBridge.onScreenExtractExit();
                }
                bridge.reset();
            } finally {
                rt.shutdown();
            }
        }

        private static byte[] packShowItem(long itemHash, int metaId, int count, int x, int y) {
            ByteBuffer b = ByteBuffer.allocate(HostQueryCodec.TOOLTIP_SHOW_REQ_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            b.putLong(itemHash).putInt(metaId).putInt(count).putInt(x).putInt(y);
            return b.array();
        }

        private static byte[] packAddLine(String text, int rgba, int flags) {
            byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
            ByteBuffer b = ByteBuffer.allocate(8 + utf8.length).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(rgba).put((byte) flags).put((byte) 0).putShort((short) utf8.length).put(utf8);
            return b.array();
        }

        private static byte[] packResult(long sh, int sm, int sc, long oh, int om, int oc) {
            ByteBuffer b = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            b.putLong(sh).putInt(sm).putInt(sc).putLong(oh).putInt(om).putInt(oc);
            return b.array();
        }

        private static final class StubTooltipBackend implements NativeBackend {
            private final NativeBackend delegate;
            LongToIntFunction onDispatch = hookBit -> 0;

            StubTooltipBackend(NativeBackend delegate) {
                this.delegate = delegate;
            }

            @Override public String backendName() { return delegate.backendName(); }
            @Override public long hostCapBit() { return delegate.hostCapBit(); }
            @Override public boolean bind(String absDllPath) { return true; }
            @Override public boolean isBound() { return true; }
            @Override public OffHeapRegion allocAligned(long bytes, long align) {
                return delegate.allocAligned(bytes, align);
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
            @Override public void shutdown() {}
            @Override public int dispatch(long frameAddr, long hookBit) {
                return onDispatch.applyAsInt(hookBit);
            }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) { return 0; }
            @Override public long query(long kind, long arg, long outAddr, long outCap) {
                if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                    delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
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
}
