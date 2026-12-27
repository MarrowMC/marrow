package com.marrow.mc264;

import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Xxh64;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackLinkedSet;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

/**
 * Unit tests for exact integer XP math ({@link Mc264XpOps}), {@code MITD} v1 decoding
 * ({@link ItemDisplay}), custom item fill bars / dynamic {@code isFoil} / {@code ITEM_NO_ANVIL} /
 * anchored multi-tab placements ({@link Mc264ItemDisplay}), and {@link McntDefs#BLK_AIR}.
 */
public final class Mc264PillarGPr1Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264PillarGPr1Test() {}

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

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarGPr1Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) {
        testExactXpMath();
        testMitdDecodeAndFailClosed();
        testBarWidthMath();
        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            System.out.println("[Mc264PillarGPr1Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarGPr1Test] PASS (" + checks + " pure checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static float simulateSetExperiencePoints(int rem, int level) {
        float need = (float) Mc264XpOps.xpNeededForNextLevel(level);
        float maxP = (need - 1.0f) / need;
        return Math.clamp((float) rem / need, 0.0f, maxP);
    }

    private static void testExactXpMath() {
        long running = 0L;
        for (int lvl = 0; lvl <= Mc264XpOps.MAX_I32_XP_LEVEL; lvl++) {
            long exact = Mc264XpOps.xpForLevel(lvl);
            if (exact != running) {
                throw new AssertionError("xpForLevel(" + lvl + ")=" + exact + " != " + running);
            }
            int gotLvl = Mc264XpOps.levelForTotalXp((int) exact);
            if (gotLvl != lvl) {
                throw new AssertionError("levelForTotalXp(" + exact + ")=" + gotLvl + " != " + lvl);
            }
            if (lvl > 0 && Mc264XpOps.levelForTotalXp((int) exact - 1) != lvl - 1) {
                throw new AssertionError("levelForTotalXp(" + (exact - 1) + ") != " + (lvl - 1));
            }
            running += Mc264XpOps.xpNeededForNextLevel(lvl);
        }
        checks++;
        checkEq(550L, Mc264XpOps.xpForLevel(20), "level 20 is 550 XP");
        checkEq(20, Mc264XpOps.levelForTotalXp(550), "550 XP lands on level 20");
        checkEq(30970L, Mc264XpOps.xpForLevel(100), "level 100 is 30970 XP");
        checkEq(2_147_407_943L, Mc264XpOps.xpForLevel(21_863), "level 21863 XP");
        check(Mc264XpOps.xpForLevel(21_864) > Integer.MAX_VALUE, "level 21864 exceeds i32");

        // Zero XP duplication above 2^24 through ServerPlayer.setExperiencePoints's f32 encoding.
        int[] samples = { 0, 1, 549, 550, 551, 1395, 30_970, 16_777_217, 20_000_000, 50_000_000, 100_000_000, Integer.MAX_VALUE };
        for (int xp : samples) {
            int lvl = Mc264XpOps.levelForTotalXp(xp);
            int rem = xp - (int) Mc264XpOps.xpForLevel(lvl);
            float prog = simulateSetExperiencePoints(rem, lvl);
            checkEq((long) xp, Mc264XpOps.totalXpFromLevelAndProgress(lvl, prog), "round-trip XP " + xp);
        }

        // Post-enchanting: level 27 (1089 XP) - 100 = 989 (level 25), ignoring stale totalExperience=1395.
        checkEq(989, Mc264XpOps.computeNextTotalXp(27, 0.0f, -100), "lvl 27 - 100");
        checkEq(25, Mc264XpOps.levelForTotalXp(989), "989 XP is level 25");
        checkEq(0, Mc264XpOps.computeNextTotalXp(0, 0.0f, -500), "clamp at 0");
        checkEq(Integer.MAX_VALUE, Mc264XpOps.computeNextTotalXp(21_863, 0.0f, Integer.MAX_VALUE), "clamp at i32.MAX");
        checkEq(0L, Mc264XpOps.totalXpFromLevelAndProgress(-5, Float.NaN), "negative lvl + NaN prog");

        // Score delta clamping (no i32 wrap, no-op drain stays 0).
        checkEq(0, Mc264XpOps.computeClampedScoreDelta(0, 0L, 0), "no-op drain score delta");
        checkEq(7, Mc264XpOps.computeClampedScoreDelta(Integer.MAX_VALUE - 7, 0L, 100), "score overflow clamp");
        checkEq(-5, Mc264XpOps.computeClampedScoreDelta(Integer.MIN_VALUE + 5, 100L, 0), "score underflow clamp");
        checkEq(-100, Mc264XpOps.computeClampedScoreDelta(100, 100L, 0), "score symmetric subtract");

        // Vanilla PLAYER_LEVELUP milestone (first crossed multiple of 5).
        checkEq(0, Mc264XpOps.firstLevelUpSoundMilestone(0, 4), "0->4 no milestone");
        checkEq(5, Mc264XpOps.firstLevelUpSoundMilestone(0, 5), "0->5 milestone 5");
        checkEq(5, Mc264XpOps.firstLevelUpSoundMilestone(3, 12), "3->12 first milestone 5");
        checkEq(10, Mc264XpOps.firstLevelUpSoundMilestone(5, 10), "5->10 milestone 10");
        checkEq(0, Mc264XpOps.firstLevelUpSoundMilestone(5, 9), "5->9 no milestone");
        checkEq(0, Mc264XpOps.firstLevelUpSoundMilestone(10, 5), "10->5 level drop no milestone");
        checkEq(5, Mc264XpOps.firstLevelUpSoundMilestone(-3, 6), "-3->6 clamps base to 0");

        // #1384: XP_KEEP_SCORE score-delta predicate and SYNC_OP_PLAYER_ADD_XP_EX wire validation.
        checkEq(536, com.marrow.hostcore.CombatEntityCodec.SYNC_OP_PLAYER_ADD_XP_EX, "xpex: op == 536");
        checkEq(0, com.marrow.hostcore.CombatEntityCodec.XP_FLAG_NONE, "xpex: NONE == 0");
        checkEq(1, com.marrow.hostcore.CombatEntityCodec.XP_KEEP_SCORE, "xpex: KEEP_SCORE == 1");
        checkEq(1, com.marrow.hostcore.CombatEntityCodec.XP_FLAGS_MASK, "xpex: MASK == 1");
        check(Mc264XpOps.shouldApplyScoreDelta(-100, false, false), "xpex: neg applies by default");
        check(Mc264XpOps.shouldApplyScoreDelta(100, false, false), "xpex: pos applies by default");
        check(!Mc264XpOps.shouldApplyScoreDelta(-100, true, false), "xpex: neg skipped when dying");
        check(Mc264XpOps.shouldApplyScoreDelta(100, true, false), "xpex: pos applies when dying");
        check(!Mc264XpOps.shouldApplyScoreDelta(0, false, false), "xpex: zero skipped");
        check(!Mc264XpOps.shouldApplyScoreDelta(-100, false, true), "xpex: KEEP_SCORE skips neg");
        check(!Mc264XpOps.shouldApplyScoreDelta(100, false, true), "xpex: KEEP_SCORE skips pos");
        check(!Mc264XpOps.shouldApplyScoreDelta(100, true, true), "xpex: KEEP_SCORE skips pos dying");

        byte[] req = new byte[12];
        byte[] out = new byte[4];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264XpOps.syncPlayerAddXpEx(null, null, null, 12, out, 4), "xpex: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264XpOps.syncPlayerAddXpEx(null, null, req, 11, out, 4), "xpex: short inLen");
        com.marrow.hostcore.PlayerOpsCodec.putLe32(req, 8, 2);
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264XpOps.syncPlayerAddXpEx(null, null, req, 12, out, 4), "xpex: unknown flag bit 1");
        com.marrow.hostcore.PlayerOpsCodec.putLe32(req, 8, com.marrow.hostcore.CombatEntityCodec.XP_KEEP_SCORE);
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264XpOps.syncPlayerAddXpEx(null, null, req, 12, out, 3), "xpex: outCap < 4");
        checkEq(4, Mc264XpOps.syncPlayerAddXpEx(null, null, req, 12, out, 4), "xpex: null srv -> 4B -1");
        checkEq(-1, com.marrow.hostcore.PlayerOpsCodec.le32(out, 0), "xpex: null srv val == -1");
    }

    private static void testBarWidthMath() {
        checkEq(0, Mc264ItemDisplay.computeBarWidth(0L, 1395L, false), "empty floor");
        checkEq(13, Mc264ItemDisplay.computeBarWidth(1395L, 1395L, false), "full floor");
        checkEq(13, Mc264ItemDisplay.computeBarWidth(5000L, 1395L, false), "over-full clamp");
        checkEq(6, Mc264ItemDisplay.computeBarWidth(698L, 1395L, false), "half floor");
        checkEq(7, Mc264ItemDisplay.computeBarWidth(698L, 1395L, true), "half round");
        checkEq(6, Mc264ItemDisplay.computeBarWidth(Long.MAX_VALUE / 2L, Long.MAX_VALUE, false), "i64.MAX half floor");
        checkEq(0, Mc264ItemDisplay.computeBarWidth(10L, 0L, false), "zero max");
    }

    private static byte[] buildMinimalMitdMcnt(int version, int headerRsv, int visMode, int rgb, int tabFlags) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] idSpan = addStr(pool, "xpbook:xp_tome");
        int[] valSpan = addStr(pool, "xpbook:stored_xp");
        int[] maxSpan = addStr(pool, "xpbook:max_xp");
        int[] tab1Span = addStr(pool, "minecraft:functional_blocks");
        int[] anc1Span = addStr(pool, "minecraft:enchanting_table");
        int[] tab2Span = addStr(pool, "minecraft:ingredients");
        int[] anc2Span = addStr(pool, "minecraft:book");
        byte[] poolBytes = pool.toByteArray();

        int itemOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = itemOff + ItemDef88.STRIDE;
        int mitdOff = (poolOff + poolBytes.length + 7) & ~7;
        int total = mitdOff + ItemDisplay.HEADER_BYTES + ItemDisplay.BAR_STRIDE + 2 * ItemDisplay.TAB_STRIDE;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, ItemDisplay.CONTENT_FLAG_ITEM_DISPLAY);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);

        int itemDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(itemDir, itemOff);
        bb.putInt(itemDir + 4, 1);
        bb.putInt(itemDir + 8, ItemDef88.STRIDE);
        bb.putInt(ItemDisplay.MCNT_MITD_DIR_EXT_OFF, mitdOff);

        ItemDef88 def = new ItemDef88(
            0, "xpbook:xp_tome", Xxh64.hash("xpbook:xp_tome"), idSpan[0], idSpan[1],
            1, 0, 0, 0, ItemDef88.ITEM_PLAIN, 0, 0,
            0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f,
            ItemDef88.ITEM_NO_ANVIL, 0L, 0, 0, McntDefs.CREATIVE_TAB_UNASSIGNED, 0);
        def.encodeRecord(raw, itemOff);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        bb.putInt(mitdOff, ItemDisplay.MAGIC);
        bb.putShort(mitdOff + 4, (short) version);
        bb.putShort(mitdOff + 6, (short) headerRsv);
        bb.putInt(mitdOff + 8, 1);
        bb.putInt(mitdOff + 12, 2);

        int b = mitdOff + ItemDisplay.HEADER_BYTES;
        bb.putInt(b, 0);
        raw[b + 4] = (byte) visMode;
        raw[b + 5] = (byte) ItemDisplay.BAR_COLOR_HSV_DURABILITY;
        raw[b + 6] = (byte) ItemDisplay.BAR_FLAG_FOIL_WHEN_POSITIVE;
        bb.putLong(b + 8, 1395L);
        bb.putInt(b + 16, rgb);
        bb.putInt(b + 24, valSpan[0]);
        bb.putInt(b + 28, valSpan[1]);
        bb.putInt(b + 32, maxSpan[0]);
        bb.putInt(b + 36, maxSpan[1]);

        int t0 = b + ItemDisplay.BAR_STRIDE;
        bb.putInt(t0, 0);
        bb.putInt(t0 + 4, tabFlags);
        bb.putInt(t0 + 8, tab1Span[0]);
        bb.putInt(t0 + 12, tab1Span[1]);
        bb.putInt(t0 + 16, anc1Span[0]);
        bb.putInt(t0 + 20, anc1Span[1]);

        int t1 = t0 + ItemDisplay.TAB_STRIDE;
        bb.putInt(t1, 0);
        bb.putInt(t1 + 4, 0);
        bb.putInt(t1 + 8, tab2Span[0]);
        bb.putInt(t1 + 12, tab2Span[1]);
        bb.putInt(t1 + 16, anc2Span[0]);
        bb.putInt(t1 + 20, anc2Span[1]);
        return raw;
    }

    private static int[] addStr(ByteArrayOutputStream pool, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        int off = pool.size();
        pool.writeBytes(b);
        return new int[] { off, b.length };
    }

    private static void expectReject(byte[] raw, String label) {
        boolean threw = false;
        try {
            ItemDef88.decodeTableFromMcnt(raw);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "MITD rejects " + label);
    }

    private static void testMitdDecodeAndFailClosed() {
        byte[] ok = buildMinimalMitdMcnt(1, 0, ItemDisplay.BAR_VIS_ALWAYS, 0, 0);
        ItemDef88[] items = ItemDef88.decodeTableFromMcnt(ok, 5);
        checkEq(1, items.length, "decoded 1 item");
        ItemDef88 it = items[0].withDefId(9).withTabId(McntDefs.CREATIVE_TAB_UNASSIGNED);
        check(it.isNoAnvil(), "ITEM_NO_ANVIL set");
        check(it.display.hasBar() && it.display.hasTabPlacements(), "display preserved across withDefId");
        checkEq("xpbook:stored_xp", it.display.bar.valueKey(), "valueKey");
        checkEq("xpbook:max_xp", it.display.bar.maxKey(), "maxKey");
        checkEq(1395L, it.display.bar.defaultMax(), "defaultMax");
        check(it.display.bar.foilWhenPositive(), "foilWhenPositive");
        checkEq(2, it.display.tabPlacements.size(), "2 tab placements");
        checkEq("minecraft:functional_blocks", it.display.tabPlacements.get(0).tabId(), "tab 0");
        checkEq("minecraft:enchanting_table", it.display.tabPlacements.get(0).afterItemId(), "anchor 0");
        checkEq("minecraft:ingredients", it.display.tabPlacements.get(1).tabId(), "tab 1");
        checkEq("minecraft:book", it.display.tabPlacements.get(1).afterItemId(), "anchor 1");

        expectReject(buildMinimalMitdMcnt(3, 0, ItemDisplay.BAR_VIS_ALWAYS, 0, 0), "bad version");
        expectReject(buildMinimalMitdMcnt(1, 1, ItemDisplay.BAR_VIS_ALWAYS, 0, 0), "non-zero header reserved");
        expectReject(buildMinimalMitdMcnt(1, 0, 99, 0, 0), "bad visMode");
        expectReject(buildMinimalMitdMcnt(1, 0, ItemDisplay.BAR_VIS_ALWAYS, 0xFF000000, 0), "upper RGB byte");
        expectReject(buildMinimalMitdMcnt(1, 0, ItemDisplay.BAR_VIS_ALWAYS, 0,
            ItemDisplay.TAB_PLACE_PARENT_ONLY | ItemDisplay.TAB_PLACE_SEARCH_ONLY), "both parent+search only");
    }

    private static final class BootstrapRunner {
        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }

            // 1. Custom fill bar & dynamic isFoil evaluation on real bootstrapped ItemStacks.
            ItemDisplay.BarDef tomeBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_ALWAYS, ItemDisplay.BAR_COLOR_HSV_DURABILITY,
                ItemDisplay.BAR_FLAG_FOIL_WHEN_POSITIVE, 1395L, 0,
                "xpbook:stored_xp", "xpbook:max_xp", "");

            ItemStack empty = new ItemStack(Items.BOOK);
            check(Mc264ItemDisplay.isBarVisible(empty, tomeBar), "empty tome bar visible (ALWAYS)");
            checkEq(0, Mc264ItemDisplay.getBarWidth(empty, tomeBar), "empty tome bar width 0");
            checkEq(Mth.hsvToRgb(0.0f, 1.0f, 1.0f), Mc264ItemDisplay.getBarColor(empty, tomeBar), "empty tome bar red");
            check(!Mc264ItemDisplay.isFoil(empty, tomeBar), "empty tome not glinted");

            ItemStack mid = new ItemStack(Items.BOOK);
            CompoundTag midTag = new CompoundTag();
            midTag.putInt("xpbook:stored_xp", 698);
            mid.set(DataComponents.CUSTOM_DATA, CustomData.of(midTag));
            check(Mc264ItemDisplay.isBarVisible(mid, tomeBar), "mid tome bar visible");
            checkEq(6, Mc264ItemDisplay.getBarWidth(mid, tomeBar), "mid tome bar width floor(13*698/1395)=6");
            check(Mc264ItemDisplay.isFoil(mid, tomeBar), "mid tome glinted dynamically");

            // Per-stack max_key override.
            CompoundTag capTag = new CompoundTag();
            capTag.putInt("xpbook:stored_xp", 500);
            capTag.putInt("xpbook:max_xp", 500);
            ItemStack full = new ItemStack(Items.BOOK);
            full.set(DataComponents.CUSTOM_DATA, CustomData.of(capTag));
            check(Mc264ItemDisplay.isBarVisible(full, tomeBar), "full tome bar visible (ALWAYS)");
            checkEq(13, Mc264ItemDisplay.getBarWidth(full, tomeBar), "full tome bar width 13 with max_key");
            checkEq(Mth.hsvToRgb(1.0f / 3.0f, 1.0f, 1.0f), Mc264ItemDisplay.getBarColor(full, tomeBar), "full tome bar green");

            // Legacy damage-remaining foil-only rule (BAR_VIS_NONE).
            ItemDisplay.BarDef legacyBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NONE, ItemDisplay.BAR_COLOR_HSV_DURABILITY,
                ItemDisplay.BAR_FLAG_FOIL_WHEN_POSITIVE | ItemDisplay.BAR_FLAG_USE_DAMAGE_REMAINING,
                1395L, 0, "", "", "");
            ItemStack legEmpty = new ItemStack(Items.DIAMOND_SWORD);
            legEmpty.setDamageValue(1395);
            check(!Mc264ItemDisplay.isFoil(legEmpty, legacyBar), "legacy damage=1395 has no foil");
            ItemStack legSome = new ItemStack(Items.DIAMOND_SWORD);
            legSome.setDamageValue(1000);
            check(Mc264ItemDisplay.isFoil(legSome, legacyBar), "legacy damage=1000 has foil");

            // Custom-data color & visibility modes (PARTIAL, NON_EMPTY, NOT_FULL).
            ItemDisplay.BarDef colorBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_PARTIAL, ItemDisplay.BAR_COLOR_FROM_CUSTOM_DATA,
                0, 100L, 0x00112233, "m:v", "", "m:c");
            ItemDisplay.BarDef nonEmptyBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NON_EMPTY, ItemDisplay.BAR_COLOR_FIXED_RGB,
                0, 100L, 0x00336699, "m:v", "", "");
            ItemDisplay.BarDef notFullBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NOT_FULL, ItemDisplay.BAR_COLOR_FIXED_RGB,
                0, 100L, 0x00336699, "m:v", "", "");
            ItemStack probe = new ItemStack(Items.PAPER);
            check(!Mc264ItemDisplay.isBarVisible(probe, colorBar), "PARTIAL hidden at 0");
            check(!Mc264ItemDisplay.isBarVisible(probe, nonEmptyBar), "NON_EMPTY hidden at 0");

            // BAR_FLAG_MISSING_IS_FULL (#1499): primary and secondary rows.
            ItemDisplay.BarDef drillAlways = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_ALWAYS, ItemDisplay.BAR_COLOR_HSV_DURABILITY,
                ItemDisplay.BAR_FLAG_MISSING_IS_FULL | ItemDisplay.BAR_FLAG_FOIL_WHEN_POSITIVE,
                12_000L, 0, "demo:energy", "demo:energy_max", "");
            ItemDisplay.BarDef drillNonEmpty = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NON_EMPTY, ItemDisplay.BAR_COLOR_FIXED_RGB,
                ItemDisplay.BAR_FLAG_MISSING_IS_FULL, 12_000L, 0x0033CCFF, "demo:energy", "", "");
            ItemDisplay.BarDef drillNotFull = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NOT_FULL, ItemDisplay.BAR_COLOR_FIXED_RGB,
                ItemDisplay.BAR_FLAG_MISSING_IS_FULL, 12_000L, 0x0033CCFF, "demo:energy", "", "");
            ItemDisplay.BarDef drillPartial = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_PARTIAL, ItemDisplay.BAR_COLOR_FIXED_RGB,
                ItemDisplay.BAR_FLAG_MISSING_IS_FULL, 12_000L, 0x0033CCFF, "demo:energy", "", "");

            ItemStack fresh = new ItemStack(Items.IRON_PICKAXE);
            check(Mc264ItemDisplay.isBarVisible(fresh, drillAlways), "i1499: fresh ALWAYS visible");
            check(Mc264ItemDisplay.isBarVisible(fresh, drillNonEmpty), "i1499: fresh NON_EMPTY visible");
            check(!Mc264ItemDisplay.isBarVisible(fresh, drillNotFull), "i1499: fresh NOT_FULL hidden");
            check(!Mc264ItemDisplay.isBarVisible(fresh, drillPartial), "i1499: fresh PARTIAL hidden");
            checkEq(13, Mc264ItemDisplay.getBarWidth(fresh, drillAlways), "i1499: fresh width 13");
            checkEq(Mth.hsvToRgb(1.0f / 3.0f, 1.0f, 1.0f), Mc264ItemDisplay.getBarColor(fresh, drillAlways), "i1499: fresh green");
            check(Mc264ItemDisplay.isFoil(fresh, drillAlways), "i1499: fresh foil when missing is full");

            // Unrelated custom_data key still counts as missing.
            ItemStack unrelated = new ItemStack(Items.IRON_PICKAXE);
            CompoundTag uTag = new CompoundTag();
            uTag.putInt("demo:other", 1);
            unrelated.set(DataComponents.CUSTOM_DATA, CustomData.of(uTag));
            checkEq(13, Mc264ItemDisplay.getBarWidth(unrelated, drillAlways), "i1499: unrelated key still full");

            // Explicit 0 (int and long) stays 0 (empty).
            ItemStack zeroInt = new ItemStack(Items.IRON_PICKAXE);
            CompoundTag ziTag = new CompoundTag();
            ziTag.putInt("demo:energy", 0);
            zeroInt.set(DataComponents.CUSTOM_DATA, CustomData.of(ziTag));
            check(Mc264ItemDisplay.isBarVisible(zeroInt, drillAlways), "i1499: zero ALWAYS visible");
            check(!Mc264ItemDisplay.isBarVisible(zeroInt, drillNonEmpty), "i1499: zero NON_EMPTY hidden");
            check(Mc264ItemDisplay.isBarVisible(zeroInt, drillNotFull), "i1499: zero NOT_FULL visible");
            check(!Mc264ItemDisplay.isBarVisible(zeroInt, drillPartial), "i1499: zero PARTIAL hidden");
            checkEq(0, Mc264ItemDisplay.getBarWidth(zeroInt, drillAlways), "i1499: zero int width 0");
            checkEq(Mth.hsvToRgb(0.0f, 1.0f, 1.0f), Mc264ItemDisplay.getBarColor(zeroInt, drillAlways), "i1499: zero int red");
            check(!Mc264ItemDisplay.isFoil(zeroInt, drillAlways), "i1499: zero int no foil");

            ItemStack zeroLong = new ItemStack(Items.IRON_PICKAXE);
            CompoundTag zlTag = new CompoundTag();
            zlTag.putLong("demo:energy", 0L);
            zeroLong.set(DataComponents.CUSTOM_DATA, CustomData.of(zlTag));
            checkEq(0, Mc264ItemDisplay.getBarWidth(zeroLong, drillAlways), "i1499: zero long width 0");

            // Partial value uses stored value.
            ItemStack half = new ItemStack(Items.IRON_PICKAXE);
            CompoundTag hTag = new CompoundTag();
            hTag.putInt("demo:energy", 6_000);
            half.set(DataComponents.CUSTOM_DATA, CustomData.of(hTag));
            checkEq(6, Mc264ItemDisplay.getBarWidth(half, drillAlways), "i1499: half width 6");
            check(Mc264ItemDisplay.isBarVisible(half, drillPartial), "i1499: half PARTIAL visible");

            // default_max == 0 with max_key present vs absent.
            ItemDisplay.BarDef dynCap = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NON_EMPTY, ItemDisplay.BAR_COLOR_HSV_DURABILITY,
                ItemDisplay.BAR_FLAG_MISSING_IS_FULL | ItemDisplay.BAR_FLAG_FOIL_WHEN_POSITIVE,
                0L, 0, "demo:energy", "demo:energy_max", "");
            check(!Mc264ItemDisplay.isBarVisible(fresh, dynCap) && Mc264ItemDisplay.getBarWidth(fresh, dynCap) == 0
                && !Mc264ItemDisplay.isFoil(fresh, dynCap), "i1499: zero capacity stays empty");
            ItemStack withMax = new ItemStack(Items.IRON_PICKAXE);
            CompoundTag wmTag = new CompoundTag();
            wmTag.putInt("demo:energy_max", 500);
            withMax.set(DataComponents.CUSTOM_DATA, CustomData.of(wmTag));
            check(Mc264ItemDisplay.isBarVisible(withMax, dynCap) && Mc264ItemDisplay.getBarWidth(withMax, dynCap) == 13
                && Mc264ItemDisplay.isFoil(withMax, dynCap), "i1499: missing value resolves to max_key");

            // Secondary row (BAR_FLAG_SECONDARY_ROW | BAR_FLAG_MISSING_IS_FULL).
            ItemDisplay.BarDef secBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NON_EMPTY, ItemDisplay.BAR_COLOR_FIXED_RGB,
                ItemDisplay.BAR_FLAG_SECONDARY_ROW | ItemDisplay.BAR_FLAG_MISSING_IS_FULL,
                0L, 0x0033CCFF, "demo:coolant", "demo:coolant_max", "");
            ItemStack secFresh = new ItemStack(Items.IRON_PICKAXE);
            CompoundTag sfTag = new CompoundTag();
            sfTag.putInt("demo:coolant_max", 400);
            secFresh.set(DataComponents.CUSTOM_DATA, CustomData.of(sfTag));
            check(Mc264ItemDisplay.isBarVisible(secFresh, secBar) && Mc264ItemDisplay.getBarWidth(secFresh, secBar) == 13,
                "i1499: secondary row missing value is full (max_key)");
            ItemStack secZero = new ItemStack(Items.IRON_PICKAXE);
            CompoundTag szTag = new CompoundTag();
            szTag.putInt("demo:coolant_max", 400);
            szTag.putInt("demo:coolant", 0);
            secZero.set(DataComponents.CUSTOM_DATA, CustomData.of(szTag));
            check(!Mc264ItemDisplay.isBarVisible(secZero, secBar) && Mc264ItemDisplay.getBarWidth(secZero, secBar) == 0,
                "i1499: secondary row explicit 0 stays empty");

            // USE_DAMAGE_REMAINING takes precedence over MISSING_IS_FULL.
            ItemDisplay.BarDef dmgBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_ALWAYS, ItemDisplay.BAR_COLOR_HSV_DURABILITY,
                ItemDisplay.BAR_FLAG_USE_DAMAGE_REMAINING | ItemDisplay.BAR_FLAG_MISSING_IS_FULL,
                100L, 0, "", "", "");
            ItemStack worn = new ItemStack(Items.DIAMOND_SWORD);
            worn.setDamageValue(100);
            checkEq(0, Mc264ItemDisplay.getBarWidth(worn, dmgBar), "i1499: damage remaining ignores missingIsFull");
            check(Mc264ItemDisplay.isBarVisible(probe, notFullBar), "NOT_FULL visible at 0");
            checkEq(0x00112233, Mc264ItemDisplay.getBarColor(probe, colorBar), "color fallback to fixedRgb");
            checkEq(0x00336699, Mc264ItemDisplay.getBarColor(probe, nonEmptyBar), "fixedRgb mode");
            CompoundTag ct = new CompoundTag();
            ct.putInt("m:v", 50);
            ct.putInt("m:c", 0x00ABCDEF);
            probe.set(DataComponents.CUSTOM_DATA, CustomData.of(ct));
            check(Mc264ItemDisplay.isBarVisible(probe, colorBar), "PARTIAL visible at 50/100");
            check(Mc264ItemDisplay.isBarVisible(probe, nonEmptyBar), "NON_EMPTY visible at 50/100");
            check(Mc264ItemDisplay.isBarVisible(probe, notFullBar), "NOT_FULL visible at 50/100");
            checkEq(0x00ABCDEF, Mc264ItemDisplay.getBarColor(probe, colorBar), "color from custom_data");
            ct.putInt("m:v", 100);
            probe.set(DataComponents.CUSTOM_DATA, CustomData.of(ct));
            check(!Mc264ItemDisplay.isBarVisible(probe, colorBar), "PARTIAL hidden at 100/100");
            check(Mc264ItemDisplay.isBarVisible(probe, nonEmptyBar), "NON_EMPTY visible at 100/100");
            check(!Mc264ItemDisplay.isBarVisible(probe, notFullBar), "NOT_FULL hidden at 100/100");

            // #1610: BAR_COLOR_RAMP HSV shortest-arc interpolation (primary + secondary, achromatic, clamping).
            ItemDisplay.BarDef rgRamp = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_ALWAYS, ItemDisplay.BAR_COLOR_RAMP, 0,
                100L, 0x00FF_0000, "demo:e", "", "", 0x0000_FF00);
            for (int v = 0; v <= 100; v += 5) {
                ItemStack rs = new ItemStack(Items.STICK);
                CompoundTag rt = new CompoundTag();
                rt.putInt("demo:e", v);
                rs.set(DataComponents.CUSTOM_DATA, CustomData.of(rt));
                float f = v / 100.0f;
                int want = net.minecraft.util.Mth.hsvToRgb(f / 3.0f, 1.0f, 1.0f) & 0x00FF_FFFF;
                checkEq(want, Mc264ItemDisplay.getBarColor(rs, rgRamp), "i1610: red->green matches vanilla at " + v);
            }
            // Clamping outside [0, 1] and exact endpoints.
            checkEq(0x00FF_8000, Mc264ItemDisplay.lerpHsvRgb(0x00FF_8000, 0x0000_FF00, -0.5f), "i1610: clamp < 0");
            checkEq(0x0000_FF00, Mc264ItemDisplay.lerpHsvRgb(0x00FF_8000, 0x0000_FF00, 1.5f), "i1610: clamp > 1");
            // Shortest arc across hue 0/1 boundary: magenta (300 deg) -> yellow (60 deg) passes through red (0 deg).
            checkEq(0x00FF_0000, Mc264ItemDisplay.lerpHsvRgb(0x00FF_00FF, 0x00FF_FF00, 0.5f), "i1610: shortest arc wraps through red");
            // Achromatic endpoints keep the other endpoint's hue (white/gray/black -> green stays green, no red sweep).
            int wgMid = Mc264ItemDisplay.lerpHsvRgb(0x00FF_FFFF, 0x0000_FF00, 0.5f);
            check(((wgMid >> 8) & 0xFF) == 0xFF && ((wgMid >> 16) & 0xFF) == (wgMid & 0xFF) && (wgMid & 0xFF) > 0x60 && (wgMid & 0xFF) < 0xA0,
                "i1610: white->green keeps green hue: 0x" + Integer.toHexString(wgMid));
            int bgMid = Mc264ItemDisplay.lerpHsvRgb(0x0000_0000, 0x0000_FF00, 0.5f);
            check(((bgMid >> 8) & 0xFF) > ((bgMid >> 16) & 0xFF) && ((bgMid >> 16) & 0xFF) == (bgMid & 0xFF),
                "i1610: black->green keeps green hue: 0x" + Integer.toHexString(bgMid));
            int gwMid = Mc264ItemDisplay.lerpHsvRgb(0x0000_FF00, 0x0080_8080, 0.5f);
            check(((gwMid >> 8) & 0xFF) > ((gwMid >> 16) & 0xFF) && ((gwMid >> 16) & 0xFF) == (gwMid & 0xFF),
                "i1610: green->gray keeps green hue: 0x" + Integer.toHexString(gwMid));
            // Secondary row uses the same getBarColor path.
            ItemDisplay.BarDef secRamp = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_ALWAYS, ItemDisplay.BAR_COLOR_RAMP, ItemDisplay.BAR_FLAG_SECONDARY_ROW,
                3000L, 0x00FF_8000, "demo:energy", "", "", 0x0000_FF00);
            ItemStack sHalf = new ItemStack(Items.STICK);
            CompoundTag shTag = new CompoundTag();
            shTag.putInt("demo:energy", 1500);
            sHalf.set(DataComponents.CUSTOM_DATA, CustomData.of(shTag));
            checkEq(Mc264ItemDisplay.lerpHsvRgb(0x00FF_8000, 0x0000_FF00, 0.5f),
                Mc264ItemDisplay.getBarColor(sHalf, secRamp), "i1610: secondary row ramp at 50%");

            // 2. ITEM_NO_ANVIL allows vanilla items and null/empty containers cleanly.
            SimpleContainer inv = new SimpleContainer(2);
            inv.setItem(0, new ItemStack(Items.IRON_SWORD));
            inv.setItem(1, new ItemStack(Items.IRON_INGOT));
            check(!Mc264ItemDisplay.shouldVetoAnvil(inv), "vanilla items allowed in anvil");
            check(!Mc264ItemDisplay.shouldVetoAnvil(null), "null container allowed in anvil");
            check(!Mc264ItemDisplay.isNoAnvil(ItemStack.EMPTY), "empty stack allowed in anvil");

            // 3. Anchored multi-tab placement (including chained anchor, move, missing anchor, PARENT_ONLY).
            Set<ItemStack> display = ItemStackLinkedSet.createTypeAndComponentsSet();
            Set<ItemStack> search = ItemStackLinkedSet.createTypeAndComponentsSet();
            for (Item it : List.of(Items.PAPER, Items.BOOK, Items.WRITABLE_BOOK, Items.COMPASS)) {
                display.add(new ItemStack(it));
                search.add(new ItemStack(it));
            }
            List<Mc264ItemDisplay.PlacedItem> placed = List.of(
                new Mc264ItemDisplay.PlacedItem(Items.COMPASS, Identifier.parse("minecraft:book"), 0),
                new Mc264ItemDisplay.PlacedItem(Items.CLOCK, Identifier.parse("minecraft:compass"), 0),
                new Mc264ItemDisplay.PlacedItem(Items.APPLE, Identifier.parse("minecraft:does_not_exist"), 0),
                new Mc264ItemDisplay.PlacedItem(Items.STICK, Identifier.parse("minecraft:paper"), ItemDisplay.TAB_PLACE_PARENT_ONLY)
            );
            Mc264ItemDisplay.applyTabPlacements(display, search, placed, FeatureFlags.DEFAULT_FLAGS);
            List<Item> dOrder = new ArrayList<>();
            for (ItemStack s : display) { dOrder.add(s.getItem()); }
            List<Item> sOrder = new ArrayList<>();
            for (ItemStack s : search) { sOrder.add(s.getItem()); }
            checkEq(
                List.of(Items.PAPER, Items.STICK, Items.BOOK, Items.COMPASS, Items.CLOCK, Items.WRITABLE_BOOK, Items.APPLE),
                dOrder, "display tab anchored order");
            checkEq(
                List.of(Items.PAPER, Items.BOOK, Items.COMPASS, Items.CLOCK, Items.WRITABLE_BOOK, Items.APPLE),
                sOrder, "search tab omits PARENT_ONLY");

            // 4. MarrowBlockItem placement guard defaults to false outside place().
            check(!MarrowBlockItem.isInsideBlockItemPlace(), "not inside BlockItem.place");

            // 5. #1384: Mc264XpOps.applyAddExperiencePoints respects keepScore for negative and positive deltas.
            // Build the ServerPlayer subclass via ClassFile at runtime so the 18-JAR compile-only CP
            // does not need com.mojang.authlib.GameProfile from ServerPlayer's constructor.
            final net.minecraft.server.level.ServerPlayer sp;
            final java.lang.reflect.Field scoreField;
            final java.lang.reflect.Field callsField;
            try {
                var cdSelf = java.lang.constant.ClassDesc.of("com.marrow.mc264.ScoreTrackingPlayerStub");
                var cdSuper = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
                var cdInt = java.lang.constant.ConstantDescs.CD_int;
                var cf = java.lang.classfile.ClassFile.of();
                int pub = java.lang.classfile.ClassFile.ACC_PUBLIC;
                byte[] bytes = cf.build(cdSelf, cb -> {
                    cb.withFlags(pub | java.lang.classfile.ClassFile.ACC_FINAL);
                    cb.withSuperclass(cdSuper);
                    cb.withField("score", cdInt, pub);
                    cb.withField("increaseCalls", cdInt, pub);
                    cb.withMethodBody("getScore", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"), pub,
                        code -> code.aload(0).getfield(cdSelf, "score", cdInt).ireturn());
                    cb.withMethodBody("increaseScore", java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"), pub,
                        code -> code
                            .aload(0).aload(0).getfield(cdSelf, "score", cdInt).iload(1).iadd().putfield(cdSelf, "score", cdInt)
                            .aload(0).aload(0).getfield(cdSelf, "increaseCalls", cdInt).iconst_1().iadd().putfield(cdSelf, "increaseCalls", cdInt)
                            .return_());
                    cb.withMethodBody("isDeadOrDying", java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"), pub,
                        code -> code.iconst_0().ireturn());
                    cb.withMethodBody("giveExperienceLevels", java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"), pub,
                        code -> code.return_());
                });
                Class<?> stubCls = java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object u = uf.get(null);
                sp = (net.minecraft.server.level.ServerPlayer) uc.getMethod("allocateInstance", Class.class).invoke(u, stubCls);
                scoreField = stubCls.getField("score");
                callsField = stubCls.getField("increaseCalls");
                sp.experienceLevel = 20; // 550 XP
                sp.experienceProgress = 0.0f;
                sp.totalExperience = 550;
                scoreField.setInt(sp, 500);
                checkEq(450, Mc264XpOps.applyAddExperiencePoints(sp, -100, true), "xpex-boot: 550 - 100 keepScore");
                checkEq(500, scoreField.getInt(sp), "xpex-boot: score stays 500 on neg keepScore");
                checkEq(0, callsField.getInt(sp), "xpex-boot: increaseScore not called on neg keepScore");
                checkEq(500, Mc264XpOps.applyAddExperiencePoints(sp, 50, true), "xpex-boot: 450 + 50 keepScore");
                checkEq(500, scoreField.getInt(sp), "xpex-boot: score stays 500 on pos keepScore");
                checkEq(0, callsField.getInt(sp), "xpex-boot: increaseScore not called on pos keepScore");
                checkEq(400, Mc264XpOps.applyAddExperiencePoints(sp, -100, false), "xpex-boot: 500 - 100 default");
                checkEq(400, scoreField.getInt(sp), "xpex-boot: score drops to 400 when keepScore=false");
                checkEq(1, callsField.getInt(sp), "xpex-boot: increaseScore called once");
                checkEq(450, Mc264XpOps.applyAddExperiencePoints(sp, 50), "xpex-boot: 2-arg overload adds score");
                checkEq(450, scoreField.getInt(sp), "xpex-boot: score rises to 450");
                checkEq(450, Mc264XpOps.applyAddExperiencePoints(sp, 0, true), "xpex-boot: delta 0 no-op");
                checkEq(2, callsField.getInt(sp), "xpex-boot: delta 0 does not touch score");
            } catch (Exception ex) {
                throw new AssertionError("xpex-boot: ScoreTrackingPlayerStub failed", ex);
            }
        }
    }
}
