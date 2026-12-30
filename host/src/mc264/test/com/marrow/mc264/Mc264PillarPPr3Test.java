package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.GlowItemFrame;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Unit tests for Pillar P PR 3 ({@code GAP-JDT-01..08}, {@code GAP-IF-01/02}, {@code GAP-TC-07}):
 * constants, {@code MITD} v2 dual stacked item bars (plus v1 backwards-compat & fail-closed checks),
 * {@code entity_save_nbt} tag stripping, per-slot {@code ENT_CTRL_*} merge & cleanup,
 * {@code setTarget} ignore rules & {@code TRAIT_STAT_MOB_DETECT_RANGE_MULT},
 * {@code TRAIT_PHASE_WALLS} floor math & {@code activePhaseCount},
 * {@code TRAIT_NO_AIR_MINE_PENALTY} / {@code TRAIT_STAT_BREAK_SPEED_MULT} {@code MTR1} round-trip,
 * and {@code MTR1_FLAG_BREAK_POS} per-player per-position break-speed overrides.
 */
public final class Mc264PillarPPr3Test {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkEq(long expected, long actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 1e-4f;
    }

    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarPPr3Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        testConstants();
        try {
            testEntitySaveStrip();
        } catch (NoClassDefFoundError | ExceptionInInitializerError ex) {
            System.out.println("[Mc264PillarPPr3Test] NOTE: skipped CompoundTag strip check (compile-only CP)");
        }
        testEntityFlagsMergeAndClear();
        testTargetIgnoreAndDetectRange();
        testTraitsScalarsAndMtr1();
        testBreakPosOverridesAndMtr1();
        testPhaseFloorMath();
        testMitdV2DecodeAndFailClosed();
        testSyncCallGuards();
        if (hasBootstrapRuntimeDeps()) {
            InvisibleBootstrapChecks.run();
        } else {
            System.out.println("[Mc264PillarPPr3Test] NOTE: skipped InvisibleBootstrapChecks (compile-only MARROW_MC264_CP)");
        }
        System.out.println("[Mc264PillarPPr3Test] PASS (" + checks + " checks)");
    }

    private static void testConstants() {
        checkEq(511, CombatEntityCodec.SYNC_OP_ENTITY_SAVE_NBT, "SYNC_OP_ENTITY_SAVE_NBT");
        checkEq(512, CombatEntityCodec.SYNC_OP_TICK_BLOCK_ENTITY, "SYNC_OP_TICK_BLOCK_ENTITY");
        checkEq(513, CombatEntityCodec.SYNC_OP_ENTITY_SET_FLAGS, "SYNC_OP_ENTITY_SET_FLAGS");
        checkEq(514, CombatEntityCodec.SYNC_OP_ENTITY_SET_TARGET, "SYNC_OP_ENTITY_SET_TARGET");
        checkEq(515, CombatEntityCodec.SYNC_OP_ENTITY_SET_AIR_SUPPLY, "SYNC_OP_ENTITY_SET_AIR_SUPPLY");
        checkEq(516, CombatEntityCodec.SYNC_OP_PLAYER_SET_BREAK_SPEED_MULT, "SYNC_OP_PLAYER_SET_BREAK_SPEED_MULT");
        for (int op = 511; op <= 516; op++) {
            check(CombatEntityCodec.isCombatEntitySyncOp(op), "op " + op + " in CombatEntityCodec range");
        }
        checkEq(0x1F, CombatEntityCodec.ENTITY_SAVE_FLAGS_MASK, "ENTITY_SAVE_FLAGS_MASK");
        checkEq(65_536, CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES, "ENTITY_SAVE_SNBT_MAX_BYTES");
        checkEq(256, CombatEntityCodec.TICK_BE_MAX_PER_CALL, "TICK_BE_MAX_PER_CALL");
        checkEq(1 << 4, CombatEntityCodec.ENT_CTRL_INVISIBLE, "ENT_CTRL_INVISIBLE");
        checkEq(1 << 5, CombatEntityCodec.ENT_CTRL_AGGRESSIVE, "ENT_CTRL_AGGRESSIVE");
        checkEq(0x3F, CombatEntityCodec.ENT_CTRL_FLAGS_MASK, "ENT_CTRL_FLAGS_MASK");
        checkEq(3, HostCallCodec.CRAFT_KIND_SMITHING, "CRAFT_KIND_SMITHING");
        checkEq(4, HostCallCodec.CRAFT_KIND_FUEL_CONSUME, "CRAFT_KIND_FUEL_CONSUME");
        checkEq(5, HostCallCodec.CRAFT_KIND_REMAINDER, "CRAFT_KIND_REMAINDER");
        checkEq(1 << 2, HostCallCodec.BE_FLAG_HAS_TICKER, "BE_FLAG_HAS_TICKER");
        checkEq(1 << 20, ServerEventCodec.ED_FLAG_NO_AI, "ED_FLAG_NO_AI");
        checkEq(1 << 21, ServerEventCodec.ED_FLAG_NO_GRAVITY, "ED_FLAG_NO_GRAVITY");
        checkEq(1 << 22, ServerEventCodec.ED_FLAG_SILENT, "ED_FLAG_SILENT");
        checkEq(1 << 19, WearablesCodec.TRAIT_PHASE_WALLS, "TRAIT_PHASE_WALLS");
        checkEq(1 << 20, WearablesCodec.TRAIT_NO_AIR_MINE_PENALTY, "TRAIT_NO_AIR_MINE_PENALTY");
        checkEq(1 << 21, WearablesCodec.TRAIT_STAY_FROM_OWNER, "TRAIT_STAY_FROM_OWNER");
        checkEq((1 << 22) - 1, WearablesCodec.TRAIT_MASK, "TRAIT_MASK 22 bits");
        checkEq(12, WearablesCodec.TRAIT_STAT_MOB_DETECT_RANGE_MULT, "TRAIT_STAT_MOB_DETECT_RANGE_MULT");
        checkEq(13, WearablesCodec.TRAIT_STAT_BREAK_SPEED_MULT, "TRAIT_STAT_BREAK_SPEED_MULT");
        checkEq(21, WearablesCodec.TRAIT_STAT_MAX, "TRAIT_STAT_MAX");
        check(WearablesCodec.traitStatDefault(12) == 1.0f, "detect mult default 1.0");
        check(WearablesCodec.traitStatDefault(13) == 1.0f, "break speed mult default 1.0");
        checkEq(1 << 19, ItemExtras.FLAG_DYNAMIC_FUEL, "FLAG_DYNAMIC_FUEL");
        checkEq(1 << 20, ItemExtras.FLAG_ITEM_ENTITY_FLUID_EVENT, "FLAG_ITEM_ENTITY_FLUID_EVENT");
        checkEq(1 << 23, ItemExtras.FLAG_DYNAMIC_CRAFT_REMAINDER, "FLAG_DYNAMIC_CRAFT_REMAINDER");
        checkEq((1 << 24) - 1, ItemExtras.FLAGS_MASK, "ItemExtras.FLAGS_MASK 24 bits");
        checkEq(2, ItemDisplay.VERSION_V2, "MITD VERSION_V2");
        checkEq(1 << 3, ItemDisplay.BAR_FLAG_SECONDARY_ROW, "BAR_FLAG_SECONDARY_ROW");
        checkEq(1 << 4, ItemDisplay.BAR_FLAG_MISSING_IS_FULL, "BAR_FLAG_MISSING_IS_FULL");
        checkEq(31, ItemDisplay.BAR_FLAGS_MASK, "BAR_FLAGS_MASK");
        checkEq(5, HostCoreRuntime.ENTITY_EVENT_ITEM_IN_FLUID, "ENTITY_EVENT_ITEM_IN_FLUID");
        checkEq(1, HostCoreRuntime.ITEM_FLUID_FLAG_WATER, "ITEM_FLUID_FLAG_WATER");
        checkEq(2, HostCoreRuntime.ITEM_FLUID_FLAG_LAVA, "ITEM_FLUID_FLAG_LAVA");
        checkEq(4, HostCoreRuntime.ITEM_FLUID_FLAG_SOURCE, "ITEM_FLUID_FLAG_SOURCE");
    }

    private static void testEntitySaveStrip() {
        CompoundTag t = new CompoundTag();
        t.putString("id", "minecraft:sheep");
        t.putByte("Color", (byte) 14);
        t.putString("UUID", "u");
        t.putString("Pos", "p");
        t.putString("Motion", "m");
        t.putString("Rotation", "r");
        t.putFloat("fall_distance", 3.0f);
        t.putInt("PortalCooldown", 10);
        t.putString("Passengers", "x");
        t.putString("Inventory", "i");
        t.putString("equipment", "e");
        t.putString("active_effects", "a");
        t.putString("ActiveEffects", "A");
        Mc264EntityControl.stripEntitySaveTag(t, CombatEntityCodec.ENTITY_SAVE_STRIP_UUID
            | CombatEntityCodec.ENTITY_SAVE_STRIP_POS);
        check(!t.contains("UUID") && !t.contains("Pos") && !t.contains("Motion")
            && !t.contains("Rotation") && !t.contains("fall_distance") && !t.contains("PortalCooldown"),
            "UUID + Pos stripped");
        check(t.contains("Passengers") && t.contains("Inventory") && t.contains("active_effects"),
            "unselected keys preserved");
        Mc264EntityControl.stripEntitySaveTag(t, CombatEntityCodec.ENTITY_SAVE_STRIP_PASSENGERS
            | CombatEntityCodec.ENTITY_SAVE_STRIP_INVENTORY
            | CombatEntityCodec.ENTITY_SAVE_STRIP_EFFECTS);
        check(!t.contains("Passengers") && !t.contains("Inventory") && !t.contains("equipment")
            && !t.contains("active_effects") && !t.contains("ActiveEffects"), "remaining keys stripped");
        check(t.contains("id") && t.getByteOr("Color", (byte) 0) == 14, "id and Color preserved");
    }

    private static void testEntityFlagsMergeAndClear() {
        Mc264EntityControl.resetServer();
        try {
            checkEq(-1, Mc264EntityControl.setFlagsForTest(1, 7, 1, 1, 0), "reject overlapping set/clear");
            checkEq(-1, Mc264EntityControl.setFlagsForTest(1, 7,
                CombatEntityCodec.ENT_CTRL_INVISIBLE, CombatEntityCodec.ENT_CTRL_INVISIBLE, 0),
                "reject overlapping INVISIBLE");
            checkEq(-1, Mc264EntityControl.setFlagsForTest(1, 7,
                CombatEntityCodec.ENT_CTRL_AGGRESSIVE, CombatEntityCodec.ENT_CTRL_AGGRESSIVE, 0),
                "reject overlapping AGGRESSIVE");
            checkEq(-1, Mc264EntityControl.setFlagsForTest(1, 7, 1 << 6, 0, 0), "reject unknown set flag bit");
            checkEq(-1, Mc264EntityControl.setFlagsForTest(1, 7, 0, 1 << 6, 0), "reject unknown clear flag bit");
            checkEq(1, Mc264EntityControl.setFlagsForTest(1, 7, CombatEntityCodec.ENT_CTRL_NO_AI, 0, 0), "slot 1 NO_AI");
            checkEq(3, Mc264EntityControl.setFlagsForTest(2, 7,
                CombatEntityCodec.ENT_CTRL_NO_AI | CombatEntityCodec.ENT_CTRL_NO_GRAVITY, 0, 0), "slot 2 NO_AI+NO_GRAV");
            checkEq(3 | CombatEntityCodec.ENT_CTRL_INVISIBLE, Mc264EntityControl.setFlagsForTest(1, 7,
                CombatEntityCodec.ENT_CTRL_INVISIBLE, 0, CombatEntityCodec.ENT_CTRL_INVISIBLE),
                "slot 1 INVISIBLE with baseline");
            checkEq(CombatEntityCodec.ENT_CTRL_INVISIBLE, Mc264EntityControl.baselineBitsForTest(7),
                "INVISIBLE baseline captured");
            Mc264EntityControl.clearSlot(null, null, 1);
            checkEq(3, Mc264EntityControl.mergedFlagsForTest(7), "slot 2 keeps NO_AI+NO_GRAV");
            checkEq(0, Mc264EntityControl.baselineBitsForTest(7), "INVISIBLE baseline released on slot 1 clear");
            Mc264EntityControl.clearSlot(null, null, 2);
            checkEq(0, Mc264EntityControl.mergedFlagsForTest(7), "evicted when all slots cleared");
        } finally {
            Mc264EntityControl.resetServer();
        }
    }

    private static void testTargetIgnoreAndDetectRange() {
        Mc264EntityControl.resetServer();
        try {
            check(Mc264EntityControl.putIgnoreRule(1, 100, 5, 200L), "add ignore rule");
            check(Mc264EntityControl.isTargetIgnored(100, 5, 199L), "ignored before expiry");
            check(!Mc264EntityControl.isTargetIgnored(100, 6, 199L), "other entity not ignored");
            check(!Mc264EntityControl.isTargetIgnored(100, 5, 200L), "expired at expireTick");
            check(Mc264EntityControl.putIgnoreRule(2, 101, 0, 500L), "wildcard ignore all");
            check(Mc264EntityControl.isTargetIgnored(101, 999, 10L), "wildcard ignores any target");
            Mc264EntityControl.clearSlot(null, null, 2);
            check(!Mc264EntityControl.isTargetIgnored(101, 999, 10L), "slot clear removes ignore");
            check(Mc264EntityControl.isBeyondDetectRange(100.0, 16.0, 0.5f), "10 > 8 vetoed");
            check(!Mc264EntityControl.isBeyondDetectRange(49.0, 16.0, 0.5f), "7 <= 8 allowed");
            check(!Mc264EntityControl.isBeyondDetectRange(10000.0, 16.0, 1.0f), "mult 1.0 never vetoes");
            check(Mc264EntityControl.isBeyondDetectRange(0.0, 16.0, 0.0f), "mult 0.0 always vetoes");
        } finally {
            Mc264EntityControl.resetServer();
        }
    }

    private static void testTraitsScalarsAndMtr1() {
        Mc264Attributes.clearAllTraitsForTest();
        Mc264EntityTraits.resetServer();
        Mc264EntityTraits.resetRemoteClient();
        try {
            checkEq(0, Mc264Attributes.activePhaseCount(), "initial phase count 0");
            check(Mc264Attributes.setTraitsForTest(1, 55, WearablesCodec.TRAIT_PHASE_WALLS, 0, 0, 0), "set phase");
            checkEq(1, Mc264Attributes.activePhaseCount(), "phase count 1");
            check(Mc264Attributes.setTraitsForTest(1, 55, WearablesCodec.TRAIT_NO_AIR_MINE_PENALTY, 0, 0, 0), "set no-air");
            checkEq(1, Mc264Attributes.activePhaseCount(), "phase count still 1");
            check(Mc264Attributes.setTraitsForTest(1, 55, 0, WearablesCodec.TRAIT_PHASE_WALLS, 0, 0), "clear phase");
            checkEq(0, Mc264Attributes.activePhaseCount(), "phase count back to 0");
            check(Mc264Attributes.setTraitsForTest(1, 55, WearablesCodec.TRAIT_STAY_FROM_OWNER, 0, 0, 0), "set stay-from-owner");
            checkEq(0, Mc264Attributes.activePhaseCount(), "stay-from-owner does not bump phase count");
            check((Mc264Attributes.traitMaskOfId(55) & WearablesCodec.TRAIT_STAY_FROM_OWNER) != 0, "stay-from-owner stored");
            check(Mc264EntityTraits.filterUnableToMoveToOwner(true, null), "filterUnableToMoveToOwner preserves true");
            check(!Mc264EntityTraits.filterUnableToMoveToOwner(false, null), "filterUnableToMoveToOwner null stays false");
            check(!Mc264EntityTraits.filterSitWhenOrderedCanUse(false, null), "i1960: filterSitWhenOrderedCanUse preserves false");
            check(Mc264EntityTraits.filterSitWhenOrderedCanUse(true, null), "i1960: filterSitWhenOrderedCanUse null stays true");
            check(Mc264Attributes.setTraitsForTest(2, 55, WearablesCodec.TRAIT_STAY_FROM_OWNER, 0, 0, 0), "slot 2 stay-from-owner");
            Mc264Attributes.clearTraitsForSlot(2);
            check((Mc264Attributes.traitMaskOfId(55) & WearablesCodec.TRAIT_STAY_FROM_OWNER) != 0, "stay-from-owner kept while slot 1 holds it");
            check(Mc264Attributes.setTraitsForTest(1, 55, 0, WearablesCodec.TRAIT_STAY_FROM_OWNER, 0, 0), "clear stay-from-owner");
            check((Mc264Attributes.traitMaskOfId(55) & WearablesCodec.TRAIT_STAY_FROM_OWNER) == 0, "stay-from-owner cleared");
            check(!Mc264Attributes.setTraitsForTest(1, 55, 1 << 22, 0, 0, 0), "reject bit 22 set");
            check(!Mc264Attributes.setTraitsForTest(1, 55, 0, 1 << 22, 0, 0), "reject bit 22 clear");

            check(Mc264EntityTraits.setScalar(1, 55, WearablesCodec.TRAIT_STAT_MOB_DETECT_RANGE_MULT, 0.5f), "detect 0.5");
            check(Mc264EntityTraits.setScalar(2, 55, WearablesCodec.TRAIT_STAT_MOB_DETECT_RANGE_MULT, 0.5f), "detect 0.5 #2");
            check(Mc264EntityTraits.setScalar(1, 55, WearablesCodec.TRAIT_STAT_BREAK_SPEED_MULT, 2.5f), "break 2.5");
            check(Mc264EntityTraits.setScalar(2, 55, WearablesCodec.TRAIT_STAT_BREAK_SPEED_MULT, 4.0f), "break 4.0");
            Mc264EntityTraits.MergedScalars sc = Mc264EntityTraits.serverScalarsOf(55);
            check(near(sc.mobDetectRangeMult(), 0.25f), "merged detect mult 0.25");
            check(near(sc.breakSpeedMult(), 10.0f), "merged break mult 10.0");

            byte[] pkt = Mc264EntityTraits.encodeMtr1(55, WearablesCodec.TRAIT_PHASE_WALLS, sc);
            checkEq(WearablesCodec.MTR1_SET_BYTES, pkt.length, "MTR1 44 B");
            check(Mc264EntityTraits.onClientTraitsPayload(pkt), "MTR1 decode");
            checkEq(1, Mc264EntityTraits.activeRemotePhaseCount(), "remote phase count 1");
            check(near(Mc264EntityTraits.remoteBreakSpeedMultForTest(55), 10.0f), "remote break mult 10.0");

            // Legacy 40-byte MTR1 frame still accepted with default breakSpeedMult = 1.0f.
            byte[] legacy = new byte[WearablesCodec.MTR1_SET_BYTES_V1];
            System.arraycopy(pkt, 0, legacy, 0, legacy.length);
            check(Mc264EntityTraits.onClientTraitsPayload(legacy), "legacy 40 B MTR1 accepted");
            check(near(Mc264EntityTraits.remoteBreakSpeedMultForTest(55), 1.0f), "legacy defaults break mult 1.0");

            byte[] clr = Mc264EntityTraits.encodeMtr1(55, 0, Mc264EntityTraits.MergedScalars.DEFAULT);
            check(Mc264EntityTraits.onClientTraitsPayload(clr), "MTR1 clear");
            checkEq(0, Mc264EntityTraits.activeRemotePhaseCount(), "remote phase count 0 after clear");
        } finally {
            Mc264Attributes.clearAllTraitsForTest();
            Mc264EntityTraits.resetServer();
            Mc264EntityTraits.resetRemoteClient();
        }
    }

    private static void testBreakPosOverridesAndMtr1() {
        Mc264EntityControl.resetServer();
        Mc264EntityControl.resetRemoteClient();
        try {
            check(Mc264EntityControl.setBreakPosForTest(1, 9, 0, 10, -60, 20, 0.5f), "set slot 1");
            check(Mc264EntityControl.setBreakPosForTest(2, 9, 0, 10, -60, 20, 0.5f), "set slot 2");
            check(near(Mc264EntityControl.lookupBreakPosMult(9, false, 0, 10, -60, 20), 0.25f), "merged 0.25");
            check(near(Mc264EntityControl.lookupBreakPosMult(9, false, 0, 11, -60, 20), 1.0f), "other pos 1.0");
            check(Mc264EntityControl.setBreakPosForTest(1, 9, 0, 10, -60, 20, 1.0f), "clear slot 1 via 1.0");
            check(near(Mc264EntityControl.lookupBreakPosMult(9, false, 0, 10, -60, 20), 0.5f), "slot 2 remains");
            Mc264EntityControl.clearSlot(null, null, 2);
            check(near(Mc264EntityControl.lookupBreakPosMult(9, false, 0, 10, -60, 20), 1.0f), "cleared");

            byte[] frame = Mc264EntityControl.encodeBreakPosMtr1(9, 3, -1, 4, 64, -8, 10000.0f);
            checkEq(WearablesCodec.MTR1_BREAK_POS_BYTES, frame.length, "MTR1 break pos 36 B");
            check(Mc264EntityTraits.onClientTraitsPayload(frame), "MTR1 break pos decoded");
            check(near(Mc264EntityControl.lookupBreakPosMult(9, true, -1, 4, 64, -8), 10000.0f), "remote 10000x");
            Mc264EntityTraits.resetRemoteClient();
            check(near(Mc264EntityControl.lookupBreakPosMult(9, true, -1, 4, 64, -8), 1.0f), "remote reset clears");
        } finally {
            Mc264EntityControl.resetServer();
            Mc264EntityControl.resetRemoteClient();
        }
    }

    private static void testPhaseFloorMath() {
        // Standing on y=-60 (floor block y=-61 -> maxY=-60.0): keep floor.
        check(Mc264EntityTraits.isPhaseFloorShape(-60.0, -60.08, -60.0), "keep floor under feet");
        // Wall at y=-60 (maxY=-59.0) while standing on y=-60: phase through.
        check(!Mc264EntityTraits.isPhaseFloorShape(-59.0, -60.0, -60.0), "phase through wall at feet");
        // Wall at y=-59 (maxY=-58.0): phase through.
        check(!Mc264EntityTraits.isPhaseFloorShape(-58.0, -60.0, -60.0), "phase through wall at head");
        // Bottom slab at y=-60 (maxY=-59.5): keep for step-up.
        check(Mc264EntityTraits.isPhaseFloorShape(-59.5, -60.0, -60.0), "keep slab for step-up");
        // Falling fast from y=-59.0 toward floor maxY=-60.0 (expanded box.minY=-61.2): keep floor.
        check(Mc264EntityTraits.isPhaseFloorShape(-60.0, -61.2, -59.0), "keep floor when falling fast");
    }

    private static byte[] buildMitdMcnt(int version, int[] barItemIdx, int[] barFlags) {
        byte[] id = "jdt:time_wand".getBytes(StandardCharsets.UTF_8);
        byte[] k1 = "jdt:fe".getBytes(StandardCharsets.UTF_8);
        byte[] k2 = "jdt:fluid".getBytes(StandardCharsets.UTF_8);
        int poolLen = id.length + k1.length + k2.length;
        int itemOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = itemOff + ItemDef88.STRIDE;
        int mitdOff = (poolOff + poolLen + 7) & ~7;
        int barCount = barItemIdx.length;
        int total = mitdOff + ItemDisplay.HEADER_BYTES + barCount * ItemDisplay.BAR_STRIDE;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, ItemDisplay.CONTENT_FLAG_ITEM_DISPLAY);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        int itemDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(itemDir, itemOff);
        bb.putInt(itemDir + 4, 1);
        bb.putInt(itemDir + 8, ItemDef88.STRIDE);
        bb.putInt(ItemDisplay.MCNT_MITD_DIR_EXT_OFF, mitdOff);
        ItemDef88 def = new ItemDef88(
            0, "jdt:time_wand", Xxh64.hash("jdt:time_wand"), 0, id.length,
            1, 0, 0, 0, ItemDef88.ITEM_PLAIN, 0, 0,
            0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f,
            0, 0L, 0, 0, com.marrow.hostcore.McntDefs.CREATIVE_TAB_UNASSIGNED, 0);
        def.encodeRecord(raw, itemOff);
        // String pool
        System.arraycopy(id, 0, raw, poolOff, id.length);
        System.arraycopy(k1, 0, raw, poolOff + id.length, k1.length);
        System.arraycopy(k2, 0, raw, poolOff + id.length + k1.length, k2.length);
        // MITD header
        bb.putInt(mitdOff, ItemDisplay.MAGIC);
        bb.putShort(mitdOff + 4, (short) version);
        bb.putShort(mitdOff + 6, (short) 0);
        bb.putInt(mitdOff + 8, barCount);
        bb.putInt(mitdOff + 12, 0);
        for (int i = 0; i < barCount; i++) {
            int rec = mitdOff + ItemDisplay.HEADER_BYTES + i * ItemDisplay.BAR_STRIDE;
            boolean sec = (barFlags[i] & ItemDisplay.BAR_FLAG_SECONDARY_ROW) != 0;
            bb.putInt(rec, barItemIdx[i]);
            bb.put(rec + 4, (byte) ItemDisplay.BAR_VIS_ALWAYS);
            bb.put(rec + 5, (byte) ItemDisplay.BAR_COLOR_FIXED_RGB);
            bb.put(rec + 6, (byte) barFlags[i]);
            bb.putLong(rec + 8, sec ? 8000L : 100_000L);
            bb.putInt(rec + 16, sec ? 0x0033CCFF : 0x00FF3333);
            bb.putInt(rec + 24, sec ? id.length + k1.length : id.length);
            bb.putInt(rec + 28, sec ? k2.length : k1.length);
        }
        return raw;
    }

    private static void expectMitdReject(byte[] raw, String label) {
        boolean threw = false;
        try {
            ItemDef88.decodeTableFromMcnt(raw);
        } catch (IllegalArgumentException ex) {
            threw = true;
        }
        check(threw, "MITD rejects " + label);
    }

    private static void testMitdV2DecodeAndFailClosed() {
        // Dual bar (primary + secondary) in MITD v2.
        ItemDef88[] dual = ItemDef88.decodeTableFromMcnt(
            buildMitdMcnt(2, new int[] { 0, 0 }, new int[] { 0, ItemDisplay.BAR_FLAG_SECONDARY_ROW }));
        check(dual[0].display.hasBar() && dual[0].display.hasSecondaryBar(), "dual bars decoded");
        check("jdt:fe".equals(dual[0].display.bar.valueKey()), "primary key");
        check("jdt:fluid".equals(dual[0].display.secondaryBar.valueKey()), "secondary key");
        checkEq(0x0033CCFF, dual[0].display.secondaryBar.fixedRgb(), "secondary color");
        check(dual[0].display.secondaryBar.secondaryRow(), "secondaryRow() true");

        // Secondary-only bar in MITD v2.
        ItemDef88[] secOnly = ItemDef88.decodeTableFromMcnt(
            buildMitdMcnt(2, new int[] { 0 }, new int[] { ItemDisplay.BAR_FLAG_SECONDARY_ROW }));
        check(!secOnly[0].display.hasBar() && secOnly[0].display.hasSecondaryBar(), "secondary-only decoded");

        // Fail-closed cases.
        expectMitdReject(buildMitdMcnt(1, new int[] { 0 }, new int[] { ItemDisplay.BAR_FLAG_SECONDARY_ROW }),
            "v1 with SECONDARY_ROW");
        expectMitdReject(buildMitdMcnt(1, new int[] { 0, 0 }, new int[] { 0, 0 }), "v1 duplicate item_idx");
        expectMitdReject(buildMitdMcnt(2, new int[] { 0, 0 }, new int[] { 0, 0 }), "v2 duplicate primary");
        expectMitdReject(buildMitdMcnt(2, new int[] { 0, 0 },
            new int[] { ItemDisplay.BAR_FLAG_SECONDARY_ROW, 0 }), "v2 secondary before primary");
        expectMitdReject(buildMitdMcnt(2, new int[] { 0, 0 },
            new int[] { ItemDisplay.BAR_FLAG_SECONDARY_ROW, ItemDisplay.BAR_FLAG_SECONDARY_ROW }), "v2 duplicate secondary");
        expectMitdReject(buildMitdMcnt(3, new int[] { 0 }, new int[] { 0 }), "v3 unsupported");
        // BAR_FLAG_MISSING_IS_FULL (bit 4) is accepted on v1 primary and v2 primary + secondary.
        ItemDef88[] v1Full = ItemDef88.decodeTableFromMcnt(
            buildMitdMcnt(1, new int[] { 0 }, new int[] { ItemDisplay.BAR_FLAG_MISSING_IS_FULL }));
        check(v1Full[0].display.bar.missingIsFull(), "v1 primary missingIsFull()");
        ItemDef88[] v2Full = ItemDef88.decodeTableFromMcnt(
            buildMitdMcnt(2, new int[] { 0, 0 }, new int[] {
                ItemDisplay.BAR_FLAG_MISSING_IS_FULL,
                ItemDisplay.BAR_FLAG_SECONDARY_ROW | ItemDisplay.BAR_FLAG_MISSING_IS_FULL
            }));
        check(v2Full[0].display.bar.missingIsFull() && v2Full[0].display.secondaryBar.missingIsFull()
            && v2Full[0].display.secondaryBar.secondaryRow(), "v2 dual missingIsFull()");
        expectMitdReject(buildMitdMcnt(2, new int[] { 0 }, new int[] { 1 << 5 }), "unknown bar flag bit 5");
        expectMitdReject(buildMitdMcnt(1, new int[] { 0 }, new int[] { 1 << 5 }), "v1 unknown bar flag bit 5");

        // #1610: BAR_COLOR_RAMP decode on v2 primary + secondary and fail-closed reserved2/full_rgb checks.
        byte[] rampRaw = buildMitdMcnt(2, new int[] { 0, 0 }, new int[] { 0, ItemDisplay.BAR_FLAG_SECONDARY_ROW });
        ByteBuffer rbb = ByteBuffer.wrap(rampRaw).order(ByteOrder.LITTLE_ENDIAN);
        int rMitd = rbb.getInt(ItemDisplay.MCNT_MITD_DIR_EXT_OFF);
        int r0 = rMitd + ItemDisplay.HEADER_BYTES;
        int r1 = r0 + ItemDisplay.BAR_STRIDE;
        rbb.put(r0 + 5, (byte) ItemDisplay.BAR_COLOR_RAMP);
        rbb.putInt(r0 + 16, 0x00FF_8000);
        rbb.putInt(r0 + 20, 0x0000_FF00);
        rbb.put(r1 + 5, (byte) ItemDisplay.BAR_COLOR_RAMP);
        rbb.putInt(r1 + 16, 0x00FF_0000);
        rbb.putInt(r1 + 20, 0x0000_FFFF);
        ItemDef88[] rampDec = ItemDef88.decodeTableFromMcnt(rampRaw);
        checkEq(ItemDisplay.BAR_COLOR_RAMP, rampDec[0].display.bar.colorMode(), "i1610: primary ramp mode");
        checkEq(0x0000_FF00, rampDec[0].display.bar.fullRgb(), "i1610: primary fullRgb");
        checkEq(ItemDisplay.BAR_COLOR_RAMP, rampDec[0].display.secondaryBar.colorMode(), "i1610: secondary ramp mode");
        checkEq(0x0000_FFFF, rampDec[0].display.secondaryBar.fullRgb(), "i1610: secondary fullRgb");

        byte[] badCol = rampRaw.clone();
        badCol[r0 + 5] = (byte) (ItemDisplay.BAR_COLOR_MAX + 1);
        expectMitdReject(badCol, "i1610: unknown color_mode 4");

        byte[] badRsv = rampRaw.clone();
        badRsv[r0 + 5] = (byte) ItemDisplay.BAR_COLOR_FIXED_RGB;
        expectMitdReject(badRsv, "i1610: non-zero full_rgb on FIXED_RGB");

        byte[] badHi = rampRaw.clone();
        badHi[r0 + 23] = 1;
        expectMitdReject(badHi, "i1610: non-zero top byte in full_rgb");
    }

    private static void testSyncCallGuards() {
        byte[] out = new byte[16];
        checkEq(-2, Mc264EntityControl.syncEntitySaveNbt(null, null, new byte[8], 8, out, 16), "save_nbt bad len");
        checkEq(8, Mc264EntityControl.syncEntitySaveNbt(null, null, new byte[16], 16, out, 16), "save_nbt null srv -> -1");
        checkEq(-1L, com.marrow.hostcore.PlayerOpsCodec.le64(out, 0), "save_nbt returns -1");
        checkEq(2, Mc264EntityControl.syncTickBlockEntity(null, null, new byte[20], 20, out, 16), "tick_be null srv -> 0");
        checkEq(0, WearablesCodec.le16u(out, 0), "tick_be returns 0");
        checkEq(1, Mc264EntityControl.syncEntitySetFlags(null, null, new byte[20], 20, out, 16), "set_flags null -> false");
        checkEq(0, out[0], "set_flags false");
        byte[] badFlags = new byte[20];
        ByteBuffer.wrap(badFlags).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, 1).putLong(4, (1L << 32) | 7L).putInt(12, 1 << 6).putInt(16, 0);
        out[0] = 1;
        checkEq(1, Mc264EntityControl.syncEntitySetFlags(null, null, badFlags, 20, out, 16), "set_flags bit 6 -> false");
        checkEq(0, out[0], "set_flags bit 6 false");
        checkEq(1, Mc264EntityControl.syncEntitySetTarget(null, null, new byte[32], 32, out, 16), "set_target null -> false");
        checkEq(0, out[0], "set_target false");
        checkEq(1, Mc264EntityControl.syncEntitySetAirSupply(null, null, new byte[12], 12, out, 16), "set_air null -> false");
        checkEq(0, out[0], "set_air false");
        checkEq(1, Mc264EntityControl.syncPlayerSetBreakSpeedMult(null, null, new byte[32], 32, out, 16), "break_pos null -> false");
        checkEq(0, out[0], "break_pos false");
        // 540: entity_set_melee guards (compile-only 18-JAR CP).
        checkEq(540, CombatEntityCodec.SYNC_OP_ENTITY_SET_MELEE, "i1451: SYNC_OP_ENTITY_SET_MELEE");
        check(CombatEntityCodec.isCombatEntitySyncOp(540), "i1451: 540 in CombatEntityCodec range");
        checkEq(24, CombatEntityCodec.ENTITY_SET_MELEE_SYNC_REQ_BYTES, "i1451: req bytes");
        check(CombatEntityCodec.ENTITY_MELEE_MAX_DAMAGE == 10_000.0f, "i1451: max damage");
        check(CombatEntityCodec.ENTITY_MELEE_MAX_SPEED == 16.0f, "i1451: max speed");
        checkEq(1024, CombatEntityCodec.ENTITY_MELEE_MAX_PER_SLOT, "i1451: max per slot");
        checkEq(4096, CombatEntityCodec.ENTITY_MELEE_MAX_TOTAL, "i1451: max total");
        check(Mc264EntityControl.isValidMeleeArgs(1L, 10_000.0f, 16.0f), "i1451: max valid");
        check(Mc264EntityControl.isValidMeleeArgs(1L, 0.0f, 0.0f), "i1451: remove speed 0 valid");
        check(Mc264EntityControl.isValidMeleeArgs(1L, -2.0f, -5.0f), "i1451: remove neg speed valid");
        check(!Mc264EntityControl.isValidMeleeArgs(0L, 1.0f, 1.0f), "i1451: null entity invalid");
        check(!Mc264EntityControl.isValidMeleeArgs(1L, 10_000.5f, 1.0f), "i1451: over max damage");
        check(!Mc264EntityControl.isValidMeleeArgs(1L, 1.0f, 0.0f), "i1451: zero speed on add");
        check(!Mc264EntityControl.isValidMeleeArgs(1L, 1.0f, 16.1f), "i1451: over max speed");
        check(!Mc264EntityControl.isValidMeleeArgs(1L, Float.NaN, 1.0f), "i1451: NaN damage");
        check(!Mc264EntityControl.isValidMeleeArgs(1L, 0.0f, Float.NaN), "i1451: NaN speed on remove");
        check(!Mc264EntityControl.isValidMeleeArgs(1L, Float.POSITIVE_INFINITY, 1.0f), "i1451: Inf damage");
        byte[] mlReq = new byte[24];
        ByteBuffer.wrap(mlReq).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, 1).putLong(4, (1L << 32) | 11L).putFloat(12, 3.0f).putFloat(16, 1.2f).put(20, (byte) 2);
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityControl.syncEntitySetMelee(null, null, mlReq, 24, out, 0), "i1451: outCap 0");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityControl.syncEntitySetMelee(null, null, mlReq, 24, null, 1), "i1451: null out");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetMelee(null, null, null, 24, out, 1), "i1451: null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetMelee(null, null, mlReq, 23, out, 1), "i1451: short in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetMelee(null, null, new byte[25], 25, out, 1), "i1451: long in");
        mlReq[22] = 1;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetMelee(null, null, mlReq, 24, out, 1), "i1451: non-zero pad");
        mlReq[22] = 0;
        ByteBuffer.wrap(mlReq).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 1024);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetMelee(null, null, mlReq, 24, out, 1), "i1451: slot 1024");
        ByteBuffer.wrap(mlReq).order(ByteOrder.LITTLE_ENDIAN).putInt(0, -1);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetMelee(null, null, mlReq, 24, out, 1), "i1451: neg slot");
        ByteBuffer.wrap(mlReq).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 1);
        out[0] = 1;
        checkEq(1, Mc264EntityControl.syncEntitySetMelee(null, null, mlReq, 24, out, 1), "i1451: null srv -> 1 B");
        checkEq(0, out[0], "i1451: null srv -> false");
        out[0] = 1;
        checkEq(1, Mc264EntityControl.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_SET_MELEE, mlReq, 24, out, 1),
            "i1451: handleSyncCall routes 540");
        checkEq(0, out[0], "i1451: handleSyncCall false");
        // 528: entity_set_custom_name guards (compile-only 18-JAR CP).
        checkEq(528, CombatEntityCodec.SYNC_OP_ENTITY_SET_CUSTOM_NAME, "SYNC_OP_ENTITY_SET_CUSTOM_NAME");
        check(CombatEntityCodec.isCombatEntitySyncOp(528), "528 in CombatEntityCodec range");
        checkEq(0, CombatEntityCodec.ENTITY_NAME_FLAG_NONE, "ENTITY_NAME_FLAG_NONE");
        checkEq(1, CombatEntityCodec.ENTITY_NAME_FLAG_JSON, "ENTITY_NAME_FLAG_JSON");
        checkEq(1, CombatEntityCodec.ENTITY_NAME_FLAGS_MASK, "ENTITY_NAME_FLAGS_MASK");
        checkEq(512, CombatEntityCodec.ENTITY_NAME_MAX_BYTES, "ENTITY_NAME_MAX_BYTES");
        checkEq(2048, CombatEntityCodec.ENTITY_NAME_JSON_MAX_BYTES, "ENTITY_NAME_JSON_MAX_BYTES");
        checkEq(16, CombatEntityCodec.ENTITY_SET_CUSTOM_NAME_HDR_BYTES, "ENTITY_SET_CUSTOM_NAME_HDR_BYTES");
        checkEq(2064, CombatEntityCodec.ENTITY_SET_CUSTOM_NAME_MAX_REQ_BYTES, "ENTITY_SET_CUSTOM_NAME_MAX_REQ_BYTES");

        byte[] cnClear = new byte[16];
        ByteBuffer.wrap(cnClear).order(ByteOrder.LITTLE_ENDIAN).putLong(0, (1L << 32) | 9L).putInt(8, 0).putInt(12, 0);
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityControl.syncEntitySetCustomName(null, null, cnClear, 16, out, 0), "set_custom_name outCap 0");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityControl.syncEntitySetCustomName(null, null, cnClear, 16, null, 1), "set_custom_name null out");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetCustomName(null, null, null, 16, out, 1), "set_custom_name null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetCustomName(null, null, cnClear, 15, out, 1), "set_custom_name short");
        byte[] cnMismatch = new byte[18];
        ByteBuffer.wrap(cnMismatch).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 1L).putInt(8, 0).putInt(12, 1);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetCustomName(null, null, cnMismatch, 18, out, 1), "set_custom_name len mismatch");
        byte[] cnNeg = new byte[16];
        ByteBuffer.wrap(cnNeg).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 1L).putInt(8, 0).putInt(12, -1);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetCustomName(null, null, cnNeg, 16, out, 1), "set_custom_name neg len");
        byte[] cnBadFlag = new byte[16];
        ByteBuffer.wrap(cnBadFlag).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 1L).putInt(8, 2).putInt(12, 0);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetCustomName(null, null, cnBadFlag, 16, out, 1), "set_custom_name unknown flag");
        byte[] cnOverPlain = new byte[16 + 513];
        ByteBuffer.wrap(cnOverPlain).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 1L).putInt(8, 0).putInt(12, 513);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetCustomName(null, null, cnOverPlain, cnOverPlain.length, out, 1),
            "set_custom_name plain 513 rejected");
        byte[] cnOverJson = new byte[16 + 2049];
        ByteBuffer.wrap(cnOverJson).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(0, 1L).putInt(8, CombatEntityCodec.ENTITY_NAME_FLAG_JSON).putInt(12, 2049);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntitySetCustomName(null, null, cnOverJson, cnOverJson.length, out, 1),
            "set_custom_name json 2049 rejected");

        // --- 534: WorldWrite.entity_merge_nbt framing & null-server guards ---
        checkEq(534, CombatEntityCodec.SYNC_OP_ENTITY_MERGE_NBT, "entity_merge_nbt op id");
        checkEq(12, CombatEntityCodec.ENTITY_MERGE_NBT_HDR_BYTES, "entity_merge_nbt hdr bytes");
        checkEq(65_548, CombatEntityCodec.ENTITY_MERGE_NBT_MAX_REQ_BYTES, "entity_merge_nbt max req bytes");
        byte[] mnEmpty = new byte[12];
        ByteBuffer.wrap(mnEmpty).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 1L).putInt(8, 0);
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityControl.syncEntityMergeNbt(null, null, mnEmpty, 12, out, 0), "entity_merge_nbt outCap 0");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityControl.syncEntityMergeNbt(null, null, mnEmpty, 12, null, 1), "entity_merge_nbt null out");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntityMergeNbt(null, null, null, 12, out, 1), "entity_merge_nbt null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntityMergeNbt(null, null, mnEmpty, 11, out, 1), "entity_merge_nbt short");
        byte[] mnMismatch = new byte[14];
        ByteBuffer.wrap(mnMismatch).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 1L).putInt(8, 1);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntityMergeNbt(null, null, mnMismatch, 14, out, 1), "entity_merge_nbt len mismatch");
        byte[] mnNeg = new byte[12];
        ByteBuffer.wrap(mnNeg).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 1L).putInt(8, -1);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntityMergeNbt(null, null, mnNeg, 12, out, 1), "entity_merge_nbt neg len");
        byte[] mnOver = new byte[12 + 65_537];
        ByteBuffer.wrap(mnOver).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 1L).putInt(8, 65_537);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityControl.syncEntityMergeNbt(null, null, mnOver, mnOver.length, out, 1),
            "entity_merge_nbt 65537 rejected");
        checkEq(1, Mc264EntityControl.syncEntityMergeNbt(null, null, mnEmpty, 12, out, 1),
            "entity_merge_nbt empty replies 1B");
        checkEq(0, out[0], "entity_merge_nbt empty -> false");
        byte[] mnOk = new byte[14];
        ByteBuffer.wrap(mnOk).order(ByteOrder.LITTLE_ENDIAN).putLong(0, 1L).putInt(8, 2);
        mnOk[12] = '{';
        mnOk[13] = '}';
        checkEq(1, Mc264EntityControl.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_MERGE_NBT, mnOk, 14, out, 1),
            "entity_merge_nbt null srv replies 1B");
        checkEq(0, out[0], "entity_merge_nbt null srv -> false");

        // --- #1632: WorldRead.entity_allied framing & null-server guards ---
        checkEq(549, CombatEntityCodec.SYNC_OP_ENTITY_ALLIED, "entity_allied op id");
        checkEq(16, CombatEntityCodec.ENTITY_ALLIED_REQ_BYTES, "entity_allied req bytes");
        byte[] eaReq = new byte[16];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityInspect.syncEntityAllied(null, null, null, 16, out, 1), "entity_allied null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityInspect.syncEntityAllied(null, null, eaReq, 15, out, 1), "entity_allied short in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityInspect.syncEntityAllied(null, null, eaReq, 16, out, 0), "entity_allied outCap 0");
        checkEq(1, Mc264EntityInspect.syncEntityAllied(null, null, eaReq, 16, out, 1), "entity_allied null srv 1B");
        checkEq(0, out[0], "entity_allied null srv -> false");
        // --- #1843: WorldRead.entity_can_take_effect framing & null-server guards ---
        checkEq(559, CombatEntityCodec.SYNC_OP_ENTITY_CAN_TAKE_EFFECT, "i1843: op id");
        checkEq(20, CombatEntityCodec.ENTITY_CAN_TAKE_EFFECT_REQ_BYTES, "i1843: req bytes");
        byte[] ectReq = new byte[20];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_CAN_TAKE_EFFECT, ectReq, 19, out, 1), "i1843: short in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_CAN_TAKE_EFFECT, ectReq, 20, out, 0), "i1843: outCap 0");
        ectReq[17] = 1;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_CAN_TAKE_EFFECT, ectReq, 20, out, 1), "i1843: nonzero pad");
        ectReq[17] = 0;
        out[0] = 9;
        checkEq(1,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_CAN_TAKE_EFFECT, ectReq, 20, out, 1), "i1843: null srv 1B");
        checkEq(0, out[0], "i1843: null srv -> false");
        // --- #1849: entity_frozen_ticks & entity_set_frozen_ticks framing & null-server guards ---
        checkEq(560, CombatEntityCodec.SYNC_OP_ENTITY_FROZEN_TICKS, "i1849: get op id");
        checkEq(561, CombatEntityCodec.SYNC_OP_ENTITY_SET_FROZEN_TICKS, "i1849: set op id");
        checkEq(1200, CombatEntityCodec.ENTITY_FROZEN_TICKS_MAX, "i1849: max");
        checkEq(140, CombatEntityCodec.ENTITY_FROZEN_TICKS_REQUIRED, "i1849: required");
        byte[] ftGetReq = new byte[8];
        byte[] ftGetOut = new byte[4];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_FROZEN_TICKS, ftGetReq, 7, ftGetOut, 4), "i1849: get short");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_FROZEN_TICKS, ftGetReq, 8, ftGetOut, 3), "i1849: get small out");
        checkEq(4,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_FROZEN_TICKS, ftGetReq, 8, ftGetOut, 4), "i1849: get null srv 4B");
        checkEq(-1, com.marrow.hostcore.PlayerOpsCodec.le32(ftGetOut, 0), "i1849: get null srv -> -1");
        // --- #1865: entity_fire_ticks framing & null-server guards ---
        checkEq(563, CombatEntityCodec.SYNC_OP_ENTITY_FIRE_TICKS, "i1865: op id");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_FIRE_TICKS, ftGetReq, 7, ftGetOut, 4), "i1865: short req");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_FIRE_TICKS, ftGetReq, 8, ftGetOut, 3), "i1865: small out");
        com.marrow.hostcore.PlayerOpsCodec.putLe64(ftGetReq, 0, (1L << 32) | 5L);
        checkEq(4,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_FIRE_TICKS, ftGetReq, 8, ftGetOut, 4), "i1865: null srv 4B");
        checkEq(-1, com.marrow.hostcore.PlayerOpsCodec.le32(ftGetOut, 0), "i1865: null srv -> -1");
        com.marrow.hostcore.PlayerOpsCodec.putLe64(ftGetReq, 0, 0L);
        byte[] ftSetReq = new byte[12];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_SET_FROZEN_TICKS, ftSetReq, 11, out, 1), "i1849: set short");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_SET_FROZEN_TICKS, ftSetReq, 12, out, 0), "i1849: set small out");
        out[0] = 9;
        checkEq(1,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_SET_FROZEN_TICKS, ftSetReq, 12, out, 1), "i1849: set null srv 1B");
        checkEq(0, out[0], "i1849: set null srv -> false");
        // --- #2280: entity_animate framing & validation ---
        {
            checkEq(566, CombatEntityCodec.SYNC_OP_ENTITY_ANIMATE, "i2280: op id");
            byte[] ea = new byte[CombatEntityCodec.ENTITY_ANIMATE_REQ_BYTES];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_ANIMATE, ea, 11, out, 1), "i2280: short");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_ANIMATE, ea, 12, out, 0), "i2280: small out");
            HostCallCodec.putLe64(ea, 0, (1L << 32) | 7L);
            HostCallCodec.putLe32(ea, 8, 258);
            out[0] = 9;
            checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_ANIMATE, ea, 12, out, 1), "i2280: bad action 1B");
            checkEq(0, out[0], "i2280: bad action -> false");
            HostCallCodec.putLe32(ea, 8, CombatEntityCodec.ENTITY_ANIM_ATTACK);
            out[0] = 9;
            checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_ANIMATE, ea, 12, out, 1), "i2280: null srv 1B");
            checkEq(0, out[0], "i2280: null srv -> false");
            check(!Mc264EntityControl.applyEntityAnimate(null, CombatEntityCodec.ENTITY_ANIM_ATTACK), "i2280: null entity");
        }
        // --- #1871: mob_target_rule framing, normalization, deny-wins, clearSlot, stop ---
        Mc264ServerPolicy.reset();
        try {
            checkEq(565, CombatEntityCodec.SYNC_OP_MOB_TARGET_RULE, "i1871: op id");
            byte[] mtr = new byte[24];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_MOB_TARGET_RULE, mtr, 23, out, 1), "i1871: short");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_MOB_TARGET_RULE, mtr, 24, out, 0), "i1871: small out");
            HostCallCodec.putLe32(mtr, 0, com.marrow.hostcore.ServerPolicyCodec.MAX_MOD_SLOTS);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_MOB_TARGET_RULE, mtr, 24, out, 1), "i1871: bad slot");
            HostCallCodec.putLe32(mtr, 0, 1);
            out[0] = 9;
            checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_MOB_TARGET_RULE, mtr, 24, out, 1), "i1871: zero hash 1B");
            checkEq(0, out[0], "i1871: zero hash -> false");
            check(!Mc264ServerPolicy.hasAnyMobTargetRule(), "i1871: idle false");
            check(!Mc264ServerPolicy.setMobTargetRule(1, 0L, 2L, 1), "i1871: mob_type 0 rejected");
            check(!Mc264ServerPolicy.setMobTargetRule(1, 2L, 0L, 1), "i1871: target_type 0 rejected");
            check(Mc264ServerPolicy.setMobTargetRule(1, 10L, 20L, 7), "i1871: slot1 allow");
            checkEq(1, Mc264ServerPolicy.resolveMobTargetRule(10L, 20L), "i1871: normalized +1");
            check(Mc264ServerPolicy.setMobTargetRule(2, 10L, 20L, -9), "i1871: slot2 deny");
            checkEq(-1, Mc264ServerPolicy.resolveMobTargetRule(10L, 20L), "i1871: deny wins");
            Mc264ServerPolicy.clearSlot(2);
            checkEq(1, Mc264ServerPolicy.resolveMobTargetRule(10L, 20L), "i1871: clearSlot 2 -> allow");
            check(Mc264ServerPolicy.setMobTargetRule(1, 10L, 20L, 0), "i1871: slot1 clear");
            check(!Mc264ServerPolicy.hasAnyMobTargetRule(), "i1871: idle after clear");
            // #1966: idle and null/non-combat guards on 18-JAR CP.
            check(!Mc264ServerPolicy.onTargetingSelectorTest((t, sl) -> false, null, null, true, null),
                "i1966: idle false preserved");
            check(Mc264ServerPolicy.onTargetingSelectorTest((t, sl) -> true, null, null, true, null),
                "i1966: idle true preserved");
            check(Mc264ServerPolicy.setMobTargetRule(1, 10L, 20L, 1), "i1966: enable rule");
            check(!Mc264ServerPolicy.onTargetingSelectorTest((t, sl) -> false, null, null, false, null),
                "i1966: non-combat null preserved");
            check(!Mc264ServerPolicy.onTargetingSelectorTest((t, sl) -> false, null, null, true, null),
                "i1966: null attacker/target/level preserved");
        } finally {
            Mc264ServerPolicy.reset();
        }
        out[0] = 1;
        checkEq(1, Mc264EntityCombat.handleSyncCall(
            null, null, CombatEntityCodec.SYNC_OP_ENTITY_SET_CUSTOM_NAME, cnClear, 16, out, 1),
            "set_custom_name routed via Mc264EntityCombat");
        checkEq(0, out[0], "set_custom_name null srv -> false");
        out[0] = 1;
        checkEq(1, Mc264EntityControl.handleSyncCall(
            null, null, CombatEntityCodec.SYNC_OP_ENTITY_SET_CUSTOM_NAME, cnClear, 16, out, 1),
            "set_custom_name routed via Mc264EntityControl");
        checkEq(0, out[0], "set_custom_name null srv -> false (direct)");
    }

    /** Isolated so compile-only {@code MARROW_MC264_CP} never loads {@code Bootstrap} or entities. */
    private static final class InvisibleBootstrapChecks {
        private static Object unsafe;
        private static int nextEntityId = 2000;

        private static final class TestServerLevel extends ServerLevel {
            net.minecraft.core.RegistryAccess regAccess;

            TestServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public int getNextEntityId() {
                return nextEntityId++;
            }

            @Override
            public net.minecraft.core.RegistryAccess registryAccess() {
                return regAccess;
            }

            @Override
            public long getGameTime() {
                return 1000L;
            }
        }

        @SuppressWarnings("unchecked")
        private static <E> net.minecraft.core.Registry<E> copyLookupToRegistry(HolderLookup.RegistryLookup<E> src) {
            net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<E>> rk =
                (net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<E>>)
                    (net.minecraft.resources.ResourceKey<?>) src.key();
            net.minecraft.core.MappedRegistry<E> reg =
                new net.minecraft.core.MappedRegistry<>(rk, com.mojang.serialization.Lifecycle.stable());
            src.listElements().forEach(h ->
                reg.register(h.key(), h.value(), net.minecraft.core.RegistrationInfo.BUILT_IN));
            return reg;
        }

        private static net.minecraft.core.RegistryAccess toRegistryAccess(HolderLookup.Provider lookup) {
            net.minecraft.core.RegistryAccess base = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
            java.util.Map<net.minecraft.resources.ResourceKey<?>, net.minecraft.core.Registry<?>> cache =
                new java.util.HashMap<>();
            return new net.minecraft.core.RegistryAccess() {
                @Override
                @SuppressWarnings("unchecked")
                public <E> java.util.Optional<net.minecraft.core.Registry<E>> lookup(
                    net.minecraft.resources.ResourceKey<? extends net.minecraft.core.Registry<? extends E>> key
                ) {
                    java.util.Optional<net.minecraft.core.Registry<E>> b = base.lookup(key);
                    if (b.isPresent()) return b;
                    net.minecraft.core.Registry<?> cached = cache.get(key);
                    if (cached != null) return java.util.Optional.of((net.minecraft.core.Registry<E>) cached);
                    return lookup.lookup(key).map(rl -> {
                        net.minecraft.core.Registry<E> copied = copyLookupToRegistry(rl);
                        cache.put(key, copied);
                        return copied;
                    });
                }

                @Override
                public java.util.stream.Stream<RegistryEntry<?>> registries() {
                    return base.registries();
                }
            };
        }

        private static <T> T alloc(Class<T> cls) throws Exception {
            return cls.cast(Class.forName("sun.misc.Unsafe")
                .getMethod("allocateInstance", Class.class).invoke(unsafe, cls));
        }

        private static void setField(Object o, Class<?> c, String name, Object val) throws Exception {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            f.set(o, val);
        }

        private static CompoundTag saveAdditional(Entity e, Class<?> owner, HolderLookup.Provider lookup) throws Exception {
            TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, lookup);
            Method m = owner.getDeclaredMethod("addAdditionalSaveData", ValueOutput.class);
            m.setAccessible(true);
            m.invoke(e, out);
            return out.buildResult();
        }

        private static void readAdditional(Entity e, Class<?> owner, HolderLookup.Provider lookup, CompoundTag tag) throws Exception {
            ValueInput in = TagValueInput.create(ProblemReporter.DISCARDING, lookup, tag);
            Method m = owner.getDeclaredMethod("readAdditionalSaveData", ValueInput.class);
            m.setAccessible(true);
            m.invoke(e, in);
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            unsafe = uf.get(null);

            ServerLevel lvl = alloc(TestServerLevel.class);
            setField(lvl, Level.class, "isClientSide", false);
            setField(lvl, Level.class, "random", RandomSource.create(1L));
            setField(lvl, Level.class, "dimension", Level.OVERWORLD);
            HolderLookup.Provider lookup = VanillaRegistries.createWorldLookup();

            int inv = CombatEntityCodec.ENT_CTRL_INVISIBLE;
            Mc264EntityControl.resetServer();
            try {
                // 1. ItemFrame (non-living, non-Mob): set, NBT save/reload, and post-restart untracked clear.
                ItemFrame frame = new ItemFrame(lvl, new BlockPos(0, 64, 0), Direction.NORTH);
                frame.setId(501);
                check(!frame.isInvisible(), "ItemFrame starts visible");
                check(Mc264EntityControl.applyEntityFlags(1, frame, inv, 0), "ItemFrame set INVISIBLE");
                check(frame.isInvisible(), "ItemFrame isInvisible after set");
                check((Mc264EntityControl.readFlagBits(frame) & inv) != 0, "ItemFrame readFlagBits INVISIBLE");
                check(!Mc264EntityControl.applyEntityFlags(1, frame, 1 << 6, 0), "ItemFrame rejects bit 6");
                // #2281: ENT_CTRL_AGGRESSIVE safely ignored on non-Mob, applied/cleared on Mob.
                int agg = CombatEntityCodec.ENT_CTRL_AGGRESSIVE;
                check(Mc264EntityControl.applyEntityFlags(1, frame, agg, 0), "i2281: ItemFrame ignores AGGRESSIVE");
                check((Mc264EntityControl.readFlagBits(frame) & agg) == 0, "i2281: ItemFrame readFlagBits not AGGRESSIVE");
                check(Mc264EntityControl.applyEntityFlags(1, frame, 0, agg), "i2281: ItemFrame clears AGGRESSIVE");

                check(!Mc264EntityControl.applyEntityFlags(1, frame, inv, inv), "ItemFrame rejects overlap");

                CompoundTag frameTag = saveAdditional(frame, ItemFrame.class, lookup);
                check(frameTag.getBooleanOr("Invisible", false), "ItemFrame saves Invisible:true");

                // Simulate server stop (resetServer drops map without reverting entity) + reload.
                Mc264EntityControl.resetServer();
                check(frame.isInvisible(), "resetServer leaves ItemFrame invisible");
                ItemFrame reloadedFrame = new ItemFrame(lvl, new BlockPos(0, 64, 0), Direction.NORTH);
                reloadedFrame.setId(502);
                readAdditional(reloadedFrame, ItemFrame.class, lookup, frameTag);
                check(reloadedFrame.isInvisible(), "ItemFrame reloads Invisible:true");
                check(Mc264EntityControl.applyEntityFlags(1, reloadedFrame, 0, inv),
                    "untracked explicit clear on reloaded ItemFrame");
                check(!reloadedFrame.isInvisible(), "reloaded ItemFrame visible after clear");

                // 2. GlowItemFrame inherits ItemFrame save/load of Invisible.
                GlowItemFrame glow = new GlowItemFrame(lvl, new BlockPos(1, 64, 0), Direction.SOUTH);
                glow.setId(503);
                check(Mc264EntityControl.applyEntityFlags(1, glow, inv, 0), "GlowItemFrame set INVISIBLE");
                CompoundTag glowTag = saveAdditional(glow, ItemFrame.class, lookup);
                check(glowTag.getBooleanOr("Invisible", false), "GlowItemFrame saves Invisible:true");
                GlowItemFrame reloadedGlow = new GlowItemFrame(lvl, new BlockPos(1, 64, 0), Direction.SOUTH);
                reloadedGlow.setId(504);
                readAdditional(reloadedGlow, ItemFrame.class, lookup, glowTag);
                check(reloadedGlow.isInvisible(), "GlowItemFrame reloads Invisible:true");

                // 3. ArmorStand: set, survives updateInvisibilityStatus, persists in NBT, multi-slot merge, baseline.
                ArmorStand stand = new ArmorStand(EntityTypes.ARMOR_STAND, lvl);
                stand.setId(505);
                check(Mc264EntityControl.applyEntityFlags(1, stand, inv, 0), "ArmorStand slot 1 set INVISIBLE");
                check(Mc264EntityControl.applyEntityFlags(2, stand, inv, 0), "ArmorStand slot 2 set INVISIBLE");
                Method standUpdate = ArmorStand.class.getDeclaredMethod("updateInvisibilityStatus");
                standUpdate.setAccessible(true);
                standUpdate.invoke(stand);
                check(stand.isInvisible(), "ArmorStand stays invisible after updateInvisibilityStatus");

                CompoundTag standTag = saveAdditional(stand, ArmorStand.class, lookup);
                check(standTag.getBooleanOr("Invisible", false), "ArmorStand saves Invisible:true");
                ArmorStand reloadedStand = new ArmorStand(EntityTypes.ARMOR_STAND, lvl);
                reloadedStand.setId(506);
                readAdditional(reloadedStand, ArmorStand.class, lookup, standTag);
                check(reloadedStand.isInvisible(), "ArmorStand reloads Invisible:true");
                check(Mc264EntityControl.applyEntityFlags(1, reloadedStand, inv, 0),
                    "claim INVISIBLE on already-invisible ArmorStand");
                checkEq(inv, Mc264EntityControl.baselineBitsForTest(506),
                    "already-invisible ArmorStand captures INVISIBLE baseline");
                check(Mc264EntityControl.applyEntityFlags(1, reloadedStand, 0, inv),
                    "explicit clear on already-invisible ArmorStand");
                check(!reloadedStand.isInvisible(), "explicit clear turns ArmorStand visible");
                checkEq(0, Mc264EntityControl.baselineBitsForTest(506),
                    "explicit clear drops ArmorStand baseline");

                check(Mc264EntityControl.applyEntityFlags(1, stand, 0, inv), "ArmorStand slot 1 clear");
                check(stand.isInvisible(), "ArmorStand stays invisible while slot 2 holds INVISIBLE");
                check(Mc264EntityControl.applyEntityFlags(2, stand, 0, inv), "ArmorStand slot 2 clear");
                check(!stand.isInvisible(), "ArmorStand visible once both slots clear");

                // 4. Non-ArmorStand LivingEntity (Zombie): setInvisible works, no Invisible NBT,
                //    updateInvisibilityStatus resets it when no invisibility effect is active.
                ClientLevel mobLvl = alloc(ClientLevel.class);
                setField(mobLvl, Level.class, "isClientSide", false);
                setField(mobLvl, Level.class, "random", RandomSource.create(2L));
                setField(mobLvl, Level.class, "dimension", Level.OVERWORLD);
                Zombie aggZombie = new Zombie(EntityTypes.ZOMBIE, mobLvl);
                aggZombie.setId(590);
                check(!aggZombie.isAggressive(), "i2281: Zombie starts non-aggressive");
                check(Mc264EntityControl.applyEntityFlags(1, aggZombie, agg, 0), "i2281: Zombie set AGGRESSIVE");
                check(aggZombie.isAggressive() && (Mc264EntityControl.readFlagBits(aggZombie) & agg) != 0,
                    "i2281: Zombie isAggressive after set");
                check(Mc264EntityControl.applyEntityFlags(1, aggZombie, 0, agg), "i2281: Zombie clear AGGRESSIVE");
                check(!aggZombie.isAggressive() && (Mc264EntityControl.readFlagBits(aggZombie) & agg) == 0,
                    "i2281: Zombie non-aggressive after clear");
                // #2280: applyEntityAnimate rejects non-LivingEntity swing, unknown action, Player, and removed entity;
                //        swings Zombie on non-ServerLevel stub (startIfAble succeeds without chunkSource).
                check(!Mc264EntityControl.applyEntityAnimate(frame, CombatEntityCodec.ENTITY_ANIM_SWING_MAIN_HAND),
                    "i2280: non-LivingEntity rejects swing");
                check(!Mc264EntityControl.applyEntityAnimate(aggZombie, 258), "i2280: rejects action > 257");
                check(!Mc264EntityControl.applyEntityAnimate(aggZombie, -1), "i2280: rejects negative action");
                net.minecraft.server.level.ServerPlayer fakeSp = (net.minecraft.server.level.ServerPlayer)
                    unsafe.getClass().getMethod("allocateInstance", Class.class)
                        .invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
                check(!Mc264EntityControl.applyEntityAnimate(fakeSp, 24), "i2280: Player rejects perm event 24");
                check(!Mc264EntityControl.applyEntityAnimate(fakeSp, CombatEntityCodec.ENTITY_ANIM_SWING_MAIN_HAND),
                    "i2280: Player rejects swing");
                check(!Mc264EntityControl.applyEntityAnimate(aggZombie, CombatEntityCodec.ENTITY_ANIM_ATTACK),
                    "i2280: raw event requires ServerLevel");
                check(Mc264EntityControl.applyEntityAnimate(aggZombie, CombatEntityCodec.ENTITY_ANIM_SWING_MAIN_HAND),
                    "i2280: Zombie swing main hand");
                check(aggZombie.isSwinging(), "i2280: Zombie isSwinging after main hand swing");
                aggZombie.discard();
                check(!Mc264EntityControl.applyEntityAnimate(aggZombie, CombatEntityCodec.ENTITY_ANIM_ATTACK),
                    "i2280: removed entity rejected");
                Zombie zombie = new Zombie(EntityTypes.ZOMBIE, mobLvl);
                // #1870: entity_set_target returns false when Mob.setTarget/asValidTarget refuses the target.
                var golem = new net.minecraft.world.entity.animal.golem.IronGolem(EntityTypes.IRON_GOLEM, mobLvl);
                var creeper = new net.minecraft.world.entity.monster.Creeper(EntityTypes.CREEPER, mobLvl);
                check(!Mc264EntityControl.applyExplicitMobTarget(golem, creeper), "i1870: golem refuses creeper -> false");
                check(golem.getTarget() == null, "i1870: golem target stays null");
                check(Mc264EntityControl.applyExplicitMobTarget(golem, zombie), "i1870: golem accepts zombie -> true");
                check(golem.getTarget() == zombie, "i1870: golem target is zombie");
                check(Mc264EntityControl.applyExplicitMobTarget(golem, null), "i1870: clearing target -> true");
                check(golem.getTarget() == null, "i1870: golem target cleared");
                // #1871: real 26.4.1 filterMobCanAttack (IronGolem vs Creeper allow, deny wins, self/dead/invuln untouchable).
                long golemH = com.marrow.hostcore.Xxh64.hash("minecraft:iron_golem");
                long creeperH = com.marrow.hostcore.Xxh64.hash("minecraft:creeper");
                long zombieH = com.marrow.hostcore.Xxh64.hash("minecraft:zombie");
                Mc264ServerPolicy.reset();
                try {
                    check(!Mc264ServerPolicy.filterMobCanAttack(false, golem, creeper), "i1871: default false");
                    check(Mc264ServerPolicy.setMobTargetRule(1, golemH, creeperH, 1), "i1871: allow golem->creeper");
                    check(!Mc264ServerPolicy.filterMobCanAttack(false, golem, creeper), "i1871: ClientLevel ignored");
                    setField(golem, net.minecraft.world.entity.Entity.class, "level", lvl);
                    check(Mc264ServerPolicy.filterMobCanAttack(false, golem, creeper), "i1871: golem allowed creeper");
                    var invulnCreeper = new net.minecraft.world.entity.monster.Creeper(EntityTypes.CREEPER, mobLvl) {
                        @Override public boolean isInvulnerable() { return true; }
                    };
                    check(!Mc264ServerPolicy.filterMobCanAttack(false, golem, invulnCreeper), "i1871: invulnerable untouchable");
                    check(Mc264ServerPolicy.setMobTargetRule(1, golemH, golemH, 1), "i1871: allow golem->golem");
                    check(!Mc264ServerPolicy.filterMobCanAttack(false, golem, golem), "i1871: self untouchable");
                    check(Mc264ServerPolicy.setMobTargetRule(1, golemH, zombieH, -1), "i1871: deny golem->zombie");
                    check(!Mc264ServerPolicy.filterMobCanAttack(true, golem, zombie), "i1871: golem denied zombie");
                    creeper.setHealth(0.0f);
                    check(!Mc264ServerPolicy.filterMobCanAttack(false, golem, creeper), "i1871: dead untouchable");

                    // #1966: combat TargetingConditions selector honors mob_target_rule while keeping
                    // non-combat, range, LOS, and canAttack checks intact.
                    Mc264ServerPolicy.reset();
                    StubIronGolem tcGolem = new StubIronGolem(mobLvl);
                    setField(tcGolem, net.minecraft.world.entity.Entity.class, "level", lvl);
                    tcGolem.setId(1966);
                    tcGolem.setPosRaw(0.0, 64.0, 0.0);
                    var tcCreeper = new net.minecraft.world.entity.monster.Creeper(EntityTypes.CREEPER, mobLvl) {
                        @Override public net.minecraft.world.scores.PlayerTeam getTeam() { return null; }
                    };
                    tcCreeper.setId(1967);
                    tcCreeper.setPosRaw(4.0, 64.0, 0.0);
                    // Exact 26.4.1 IronGolem.registerGoals selector: target instanceof Enemy && !(target instanceof Creeper).
                    net.minecraft.world.entity.ai.targeting.TargetingConditions.Selector golemSel =
                        (t, sl) -> t instanceof net.minecraft.world.entity.monster.Enemy
                            && !(t instanceof net.minecraft.world.entity.monster.Creeper);
                    var combatTc = net.minecraft.world.entity.ai.targeting.TargetingConditions.forCombat()
                        .range(10.0)
                        .ignoreInvisibilityTesting()
                        .selector((t, sl) -> Mc264ServerPolicy.onTargetingSelectorTest(golemSel, t, sl, true, tcGolem));
                    var nonCombatTc = net.minecraft.world.entity.ai.targeting.TargetingConditions.forNonCombat()
                        .range(10.0)
                        .ignoreInvisibilityTesting()
                        .selector((t, sl) -> Mc264ServerPolicy.onTargetingSelectorTest(golemSel, t, sl, false, tcGolem));

                    // Default (no rule): creeper rejected, zombie accepted by selector.
                    check(!Mc264ServerPolicy.onTargetingSelectorTest(golemSel, tcCreeper, lvl, true, tcGolem),
                        "i1966: default rejects creeper");
                    check(!combatTc.test(lvl, tcGolem, tcCreeper), "i1966: default combatTc rejects creeper");
                    check(Mc264ServerPolicy.onTargetingSelectorTest(golemSel, zombie, lvl, true, tcGolem),
                        "i1966: default accepts zombie");

                    // ALLOW golem -> creeper: combat selector and full TargetingConditions accept; non-combat & null attacker unaffected.
                    check(Mc264ServerPolicy.setMobTargetRule(1, golemH, creeperH, 1), "i1966: allow golem->creeper");
                    check(Mc264ServerPolicy.onTargetingSelectorTest(golemSel, tcCreeper, lvl, true, tcGolem),
                        "i1966: ALLOW overrides combat selector");
                    check(!Mc264ServerPolicy.onTargetingSelectorTest(golemSel, tcCreeper, lvl, false, tcGolem),
                        "i1966: ALLOW leaves non-combat selector false");
                    check(!Mc264ServerPolicy.onTargetingSelectorTest(golemSel, tcCreeper, lvl, true, null),
                        "i1966: ALLOW ignores null attacker");
                    check(!nonCombatTc.test(lvl, tcGolem, tcCreeper), "i1966: nonCombatTc unaffected");
                    check(combatTc.test(lvl, tcGolem, tcCreeper), "i1966: ALLOW combatTc accepts creeper in range with LOS");

                    // Range, LOS, and canAttack remain enforced.
                    tcCreeper.setPosRaw(25.0, 64.0, 0.0);
                    check(!combatTc.test(lvl, tcGolem, tcCreeper), "i1966: range still enforced");
                    tcCreeper.setPosRaw(4.0, 64.0, 0.0);
                    tcGolem.hasLos = false;
                    tcGolem.getSensing().tick();
                    check(!combatTc.test(lvl, tcGolem, tcCreeper), "i1966: LOS still enforced");
                    tcGolem.hasLos = true;
                    tcGolem.getSensing().tick();
                    tcGolem.forceCanAttackFalse = true;
                    check(!combatTc.test(lvl, tcGolem, tcCreeper), "i1966: canAttack still enforced");
                    tcGolem.forceCanAttackFalse = false;
                    check(!Mc264ServerPolicy.onTargetingSelectorTest(golemSel, invulnCreeper, lvl, true, tcGolem),
                        "i1966: invulnerable creeper still rejected");

                    // DENY wins over ALLOW and rejects zombie even though golemSel returns true.
                    check(Mc264ServerPolicy.setMobTargetRule(2, golemH, creeperH, -1), "i1966: deny golem->creeper");
                    check(!Mc264ServerPolicy.onTargetingSelectorTest(golemSel, tcCreeper, lvl, true, tcGolem),
                        "i1966: DENY wins over ALLOW");
                    check(!combatTc.test(lvl, tcGolem, tcCreeper), "i1966: DENY combatTc rejects creeper");
                    check(Mc264ServerPolicy.setMobTargetRule(1, golemH, zombieH, -1), "i1966: deny golem->zombie");
                    check(!Mc264ServerPolicy.onTargetingSelectorTest(golemSel, zombie, lvl, true, tcGolem),
                        "i1966: DENY rejects zombie in combat selector");
                    check(Mc264ServerPolicy.onTargetingSelectorTest(golemSel, zombie, lvl, false, tcGolem),
                        "i1966: DENY leaves non-combat selector true");
                } finally {
                    Mc264ServerPolicy.reset();
                }
                // #1843: real 26.4.1 entity_can_take_effect checks (Zombie, Spider, WitherBoss, EnderDragon, ItemFrame, dead).
                long speedH = com.marrow.hostcore.Xxh64.hash("minecraft:speed");
                long poisonH = com.marrow.hostcore.Xxh64.hash("minecraft:poison");
                long unknownEffH = com.marrow.hostcore.Xxh64.hash("marrow_test:no_such_effect");
                check(!Mc264EntityInspect.canEntityTakeEffect(null, speedH, 0), "i1843: null entity");
                check(!Mc264EntityInspect.canEntityTakeEffect(frame, speedH, 0), "i1843: non-living ItemFrame");
                check(!Mc264EntityInspect.canEntityTakeEffect(zombie, 0L, 0), "i1843: zero effect_hash");
                check(!Mc264EntityInspect.canEntityTakeEffect(zombie, unknownEffH, 0), "i1843: unknown effect");
                check(Mc264EntityInspect.canEntityTakeEffect(zombie, speedH, 1), "i1843: zombie takes speed");
                // #1849: real 26.4.1 entity_frozen_ticks & entity_set_frozen_ticks (clamp, IMMUNE_TO_FREEZING, thaw=0, null).
                byte[] ftBuf = new byte[4];
                // #1865: real 26.4.1 entity_fire_ticks (null, negative -fireImmuneTicks clamp, positive, clearFire).
                checkEq(4, Mc264EntityInspect.encodeEntityFireTicks(null, ftBuf), "i1865: null len");
                checkEq(-1, com.marrow.hostcore.PlayerOpsCodec.le32(ftBuf, 0), "i1865: null -> -1");
                zombie.setRemainingFireTicks(-20);
                Mc264EntityInspect.encodeEntityFireTicks(zombie, ftBuf);
                checkEq(0, com.marrow.hostcore.PlayerOpsCodec.le32(ftBuf, 0), "i1865: negative clamped to 0");
                zombie.setRemainingFireTicks(160);
                Mc264EntityInspect.encodeEntityFireTicks(zombie, ftBuf);
                checkEq(160, com.marrow.hostcore.PlayerOpsCodec.le32(ftBuf, 0), "i1865: positive 160");
                zombie.clearFire();
                Mc264EntityInspect.encodeEntityFireTicks(zombie, ftBuf);
                checkEq(0, com.marrow.hostcore.PlayerOpsCodec.le32(ftBuf, 0), "i1865: clearFire -> 0");
                checkEq(4, Mc264EntityInspect.encodeEntityFrozenTicks(null, ftBuf), "i1849: null len");
                checkEq(-1, com.marrow.hostcore.PlayerOpsCodec.le32(ftBuf, 0), "i1849: null -> -1");
                checkEq(140, zombie.getTicksRequiredToFreeze(), "i1849: vanilla required == 140");
                check(Mc264EntityInspect.applyEntityFrozenTicks(zombie, 5000), "i1849: clamp high ok");
                Mc264EntityInspect.encodeEntityFrozenTicks(zombie, ftBuf);
                checkEq(1200, com.marrow.hostcore.PlayerOpsCodec.le32(ftBuf, 0), "i1849: clamped to 1200");
                var etRegF = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE;
                etRegF.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                    net.minecraft.core.registries.Registries.ENTITY_TYPE,
                    java.util.Map.of(net.minecraft.tags.EntityTypeTags.IMMUNE_TO_FREEZING,
                        java.util.List.of(etRegF.wrapAsHolder(EntityTypes.ZOMBIE))))).apply();
                try {
                    check(!Mc264EntityInspect.applyEntityFrozenTicks(zombie, 100), "i1849: immune refuses >0");
                    checkEq(1200, zombie.getTicksFrozen(), "i1849: immune keeps prior");
                    check(Mc264EntityInspect.applyEntityFrozenTicks(zombie, -5), "i1849: immune allows thaw to 0");
                    checkEq(0, zombie.getTicksFrozen(), "i1849: thawed to 0");
                } finally {
                    etRegF.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                        net.minecraft.core.registries.Registries.ENTITY_TYPE, java.util.Map.of())).apply();
                }
                var spider = new net.minecraft.world.entity.monster.spider.Spider(EntityTypes.SPIDER, mobLvl);
                check(Mc264EntityInspect.canEntityTakeEffect(spider, speedH, 0), "i1843: spider takes speed");
                var wither = alloc(net.minecraft.world.entity.boss.wither.WitherBoss.class);
                check(!Mc264EntityInspect.canEntityTakeEffect(wither, speedH, 0), "i1843: wither refuses speed");
                var dragon = alloc(net.minecraft.world.entity.boss.enderdragon.EnderDragon.class);
                check(!Mc264EntityInspect.canEntityTakeEffect(dragon, speedH, 0), "i1843: dragon refuses speed");
                Zombie deadZ = new Zombie(EntityTypes.ZOMBIE, mobLvl);
                deadZ.setHealth(0.0f);
                check(!Mc264EntityInspect.canEntityTakeEffect(deadZ, speedH, 0), "i1843: dead zombie refuses speed");
                var etReg = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE;
                etReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                    net.minecraft.core.registries.Registries.ENTITY_TYPE,
                    java.util.Map.of(
                        net.minecraft.tags.EntityTypeTags.IMMUNE_TO_POISON,
                        java.util.List.of(etReg.wrapAsHolder(EntityTypes.ZOMBIE), etReg.wrapAsHolder(EntityTypes.SPIDER))))).apply();
                try {
                    check(!Mc264EntityInspect.canEntityTakeEffect(zombie, poisonH, 0), "i1843: zombie refuses poison");
                    check(!Mc264EntityInspect.canEntityTakeEffect(spider, poisonH, 0), "i1843: spider refuses poison");
                    check(Mc264EntityInspect.canEntityTakeEffect(zombie, speedH, 0), "i1843: zombie still takes speed");
                } finally {
                    etReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                        net.minecraft.core.registries.Registries.ENTITY_TYPE, java.util.Map.of())).apply();
                }
                zombie.setId(507);
                check(Mc264EntityControl.applyEntityFlags(1, zombie, inv, 0), "Zombie set INVISIBLE");
                check(zombie.isInvisible(), "Zombie isInvisible after set");
                TagValueOutput zOut = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, lookup);
                zombie.saveWithoutId(zOut);
                check(!zOut.buildResult().contains("Invisible"), "base Entity/Zombie does not save Invisible tag");
                Method livingUpdate = LivingEntity.class.getDeclaredMethod("updateInvisibilityStatus");
                livingUpdate.setAccessible(true);
                livingUpdate.invoke(zombie);
                check(!zombie.isInvisible(), "Zombie updateInvisibilityStatus recomputes from active effects");

                // 5. Rejects null, removed entities, and players.
                check(!Mc264EntityControl.applyEntityFlags(1, null, inv, 0), "reject null entity");
                frame.setRemoved(Entity.RemovalReason.DISCARDED);
                check(!Mc264EntityControl.applyEntityFlags(1, frame, inv, 0), "reject removed entity");
                ServerPlayer player = alloc(ServerPlayer.class);
                check(!Mc264EntityControl.applyEntityFlags(1, player, inv, 0), "reject ServerPlayer");

                // 6. Issue #1356: WorldWrite.entity_set_custom_name (plain, strict JSON, clear, persistenceRequired, guards).
                var jsonOps = lookup.createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
                var diag = new com.marrow.hostcore.HostDiagRing(32, 0L);
                int fNone = CombatEntityCodec.ENTITY_NAME_FLAG_NONE;
                int fJson = CombatEntityCodec.ENTITY_NAME_FLAG_JSON;

                check(!zombie.hasCustomName(), "i1356: zombie starts unnamed");
                check(!zombie.isPersistenceRequired(), "i1356: zombie starts non-persistent");
                byte[] bessie = "Bessie".getBytes(StandardCharsets.UTF_8);
                check(Mc264EntityControl.applyEntityCustomName(zombie, bessie, 0, bessie.length, fNone, jsonOps, diag),
                    "i1356: plain set on Zombie");
                check(zombie.hasCustomName() && "Bessie".equals(zombie.getCustomName().getString()),
                    "i1356: plain name readback");
                check(!zombie.isPersistenceRequired(), "i1356: setting name does not set persistenceRequired");

                // Multibyte UTF-8 and exact 512 B plain limit.
                byte[] utf8 = "Caf\u00e9 \uD83D\uDC04".getBytes(StandardCharsets.UTF_8);
                check(Mc264EntityControl.applyEntityCustomName(zombie, utf8, 0, utf8.length, fNone, jsonOps, diag),
                    "i1356: multibyte UTF-8 set");
                check("Caf\u00e9 \uD83D\uDC04".equals(zombie.getCustomName().getString()), "i1356: multibyte readback");
                byte[] p512 = "n".repeat(512).getBytes(StandardCharsets.UTF_8);
                check(Mc264EntityControl.applyEntityCustomName(zombie, p512, 0, p512.length, fNone, jsonOps, diag),
                    "i1356: 512 B plain accepted");
                checkEq(512, zombie.getCustomName().getString().length(), "i1356: 512 B plain length");
                byte[] p513 = "n".repeat(513).getBytes(StandardCharsets.UTF_8);
                check(!Mc264EntityControl.applyEntityCustomName(zombie, p513, 0, p513.length, fNone, jsonOps, diag),
                    "i1356: 513 B plain rejected");

                // Styled JSON set (literal + extra + translate fallback + keybind).
                byte[] jGood = "{\"text\":\"Sir \",\"color\":\"gold\",\"bold\":true,\"extra\":[{\"translate\":\"entity.test.moo\",\"fallback\":\"Moo\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
                check(Mc264EntityControl.applyEntityCustomName(zombie, jGood, 0, jGood.length, fJson, jsonOps, diag),
                    "i1356: styled JSON accepted");
                check("Sir Moo".equals(zombie.getCustomName().getString()), "i1356: styled JSON plain text");
                check(zombie.getCustomName().getStyle().isBold(), "i1356: styled JSON preserves bold");
                check(!zombie.isPersistenceRequired(), "i1356: JSON name does not set persistenceRequired");

                // Invalid / unsafe inputs must fail without altering existing custom name.
                String[] badJsons = {
                    "{bad",
                    "null",
                    "42",
                    "[]",
                    "{}",
                    "{\"text\":\"a\\u0000b\"}",
                    "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op evil\"}}",
                    "{\"text\":\"x\",\"click_event\":{\"action\":\"open_file\",\"path\":\"/etc/passwd\"}}",
                    "{\"text\":\"x\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\"}}",
                    "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://example.com\"}}",
                    "{\"text\":\"x\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/hi\"}}",
                    "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":1}}",
                    "{\"text\":\"x\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/op\"}}",
                    "{\"text\":\"x\",\"hoverEvent\":{\"action\":\"show_text\",\"value\":\"hi\"}}",
                    "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_text\",\"value\":{\"text\":\"b\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\"}}}}",
                    "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:diamond\",\"components\":{\"minecraft:custom_name\":{\"text\":\"b\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\"}}}}}",
                    "{\"selector\":\"@a\"}",
                    "{\"nbt\":\"Items\",\"block\":\"0 0 0\"}",
                    "{\"score\":{\"name\":\"@p\",\"objective\":\"kills\"}}",
                    "{\"type\":\"object\",\"object\":\"player\",\"player\":\"Notch\"}",
                    "{\"text\":\"a\",\"extra\":[{\"selector\":\"@e\"}]}",
                    "[".repeat(18) + "\"a\"" + "]".repeat(18),
                    "{\"text\":\"" + "x".repeat(513) + "\"}",
                    "{\"translate\":\"" + "%1$s".repeat(20) + "\",\"with\":[\"" + "A".repeat(30) + "\"]}",
                    "{\"text\":\"ok\",\"insertion\":\"" + "a".repeat(2040) + "\"}"
                };
                for (String bj : badJsons) {
                    byte[] raw = bj.getBytes(StandardCharsets.UTF_8);
                    check(!Mc264EntityControl.applyEntityCustomName(zombie, raw, 0, raw.length, fJson, jsonOps, diag),
                        "i1356: reject bad JSON: " + bj.substring(0, Math.min(48, bj.length())));
                    check("Sir Moo".equals(zombie.getCustomName().getString()),
                        "i1356: rejected JSON leaves existing name intact");
                }
                byte[] badUtf8 = new byte[] { (byte) 0xC3, (byte) 0x28 };
                check(!Mc264EntityControl.applyEntityCustomName(zombie, badUtf8, 0, badUtf8.length, fNone, jsonOps, diag),
                    "i1356: reject invalid UTF-8");
                byte[] rawNul = new byte[] { 'a', 0, 'b' };
                check(!Mc264EntityControl.applyEntityCustomName(zombie, rawNul, 0, rawNul.length, fNone, jsonOps, diag),
                    "i1356: reject raw NUL plain");
                check(!Mc264EntityControl.applyEntityCustomName(zombie, rawNul, 0, rawNul.length, fJson, jsonOps, diag),
                    "i1356: reject raw NUL JSON");
                check(!Mc264EntityControl.applyEntityCustomName(zombie, bessie, 0, bessie.length, 2, jsonOps, diag),
                    "i1356: reject unknown flag");
                check("Sir Moo".equals(zombie.getCustomName().getString()),
                    "i1356: rejected plain/flag leaves existing name intact");

                // Clear with "" (flags == 0 and flags == JSON), and preserve pre-existing persistenceRequired.
                check(Mc264EntityControl.applyEntityCustomName(zombie, new byte[0], 0, 0, fNone, jsonOps, diag),
                    "i1356: clear with empty plain");
                check(!zombie.hasCustomName() && zombie.getCustomName() == null, "i1356: custom name is null after clear");
                check(!zombie.isPersistenceRequired(), "i1356: clearing keeps persistenceRequired false");

                zombie.setPersistenceRequired();
                check(Mc264EntityControl.applyEntityCustomName(zombie, bessie, 0, bessie.length, fNone, jsonOps, diag),
                    "i1356: set on persistent zombie");
                check(Mc264EntityControl.applyEntityCustomName(zombie, new byte[0], 0, 0, fJson, jsonOps, diag),
                    "i1356: clear with empty JSON flag");
                check(!zombie.hasCustomName(), "i1356: cleared with JSON flag");
                check(zombie.isPersistenceRequired(), "i1356: clearing does not clear persistenceRequired");

                // Non-Mob entity (ArmorStand) works; null, removed, and ServerPlayer are rejected.
                check(Mc264EntityControl.applyEntityCustomName(stand, bessie, 0, bessie.length, fNone, jsonOps, diag),
                    "i1356: ArmorStand set");
                check("Bessie".equals(stand.getCustomName().getString()), "i1356: ArmorStand readback");
                check(!Mc264EntityControl.applyEntityCustomName(null, bessie, 0, bessie.length, fNone, jsonOps, diag),
                    "i1356: reject null entity");
                check(!Mc264EntityControl.applyEntityCustomName(frame, bessie, 0, bessie.length, fNone, jsonOps, diag),
                    "i1356: reject removed entity");
                check(!Mc264EntityControl.applyEntityCustomName(player, bessie, 0, bessie.length, fNone, jsonOps, diag),
                    "i1356: reject ServerPlayer");
                check(!Mc264EntityControl.applyEntityCustomName(player, new byte[0], 0, 0, fNone, jsonOps, diag),
                    "i1356: reject ServerPlayer clear");

                // Exact 2048 B JSON accepted; keybind accepted.
                String j2048 = "{\"text\":\"ok\",\"insertion\":\"" + "a".repeat(2048 - 28) + "\"}";
                byte[] j2048b = j2048.getBytes(StandardCharsets.UTF_8);
                checkEq(2048, j2048b.length, "i1356: j2048 exact byte len");
                check(Mc264EntityControl.applyEntityCustomName(stand, j2048b, 0, j2048b.length, fJson, jsonOps, diag),
                    "i1356: 2048 B JSON accepted");
                check("ok".equals(stand.getCustomName().getString()), "i1356: 2048 B JSON plain text");
                byte[] jKb = "{\"keybind\":\"key.jump\"}".getBytes(StandardCharsets.UTF_8);
                check(Mc264EntityControl.applyEntityCustomName(stand, jKb, 0, jKb.length, fJson, jsonOps, diag),
                    "i1356: keybind JSON accepted");

                // --- #1418: WorldWrite.entity_merge_nbt on real bootstrapped 26.4.1 entities ---
                ArmorStand mergeStand = new ArmorStand(EntityTypes.ARMOR_STAND, lvl);
                mergeStand.setId(590);
                mergeStand.setPos(2.0, 64.0, 3.0);
                java.util.UUID origUuid = mergeStand.getUUID();
                check(!mergeStand.showArms(), "i1418: ArmorStand starts without arms");
                byte[] armsPatch = "{ShowArms:1b,Small:1b,NoBasePlate:1b,UUID:[I;1,2,3,4],id:\"minecraft:pig\"}"
                    .getBytes(StandardCharsets.UTF_8);
                check(Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, armsPatch, 0, armsPatch.length),
                    "i1418: merge ShowArms/Small/NoBasePlate succeeds");
                check(mergeStand.showArms(), "i1418: ShowArms applied");
                check(mergeStand.isSmall(), "i1418: Small applied");
                check(mergeStand.showBasePlate() == false, "i1418: NoBasePlate applied");
                check(origUuid.equals(mergeStand.getUUID()), "i1418: UUID preserved after merge");

                // No-op merges return true and keep UUID.
                byte[] noopEmpty = "{}".getBytes(StandardCharsets.UTF_8);
                check(Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, noopEmpty, 0, noopEmpty.length),
                    "i1418: {} no-op returns true");
                byte[] noopSame = "{ShowArms:1b}".getBytes(StandardCharsets.UTF_8);
                check(Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, noopSame, 0, noopSame.length),
                    "i1418: identical field no-op returns true");
                check(origUuid.equals(mergeStand.getUUID()), "i1418: UUID preserved after no-op");

                // Empty, whitespace, invalid UTF-8, NUL, malformed, and oversized rejected.
                check(!Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, new byte[0], 0, 0),
                    "i1418: reject empty");
                byte[] ws = "   ".getBytes(StandardCharsets.UTF_8);
                check(!Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, ws, 0, ws.length),
                    "i1418: reject whitespace");
                byte[] mnBadUtf8 = new byte[] { '{', (byte) 0xFF, '}' };
                check(!Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, mnBadUtf8, 0, mnBadUtf8.length),
                    "i1418: reject invalid UTF-8");
                byte[] nulSnbt = "{a:\"x\0y\"}".getBytes(StandardCharsets.UTF_8);
                check(!Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, nulSnbt, 0, nulSnbt.length),
                    "i1418: reject raw NUL");
                byte[] badSnbt = "{ShowArms:".getBytes(StandardCharsets.UTF_8);
                check(!Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, badSnbt, 0, badSnbt.length),
                    "i1418: reject malformed SNBT");
                byte[] overSnbt = ("{Tags:[\"" + "a".repeat(65_530) + "\"]}").getBytes(StandardCharsets.UTF_8);
                check(!Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, overSnbt, 0, overSnbt.length),
                    "i1418: reject > 64 KiB SNBT");

                // Operator-only escalation tags and forbidden nested payloads rejected.
                for (String bad : new String[] {
                    "{Command:\"op @a\"}",
                    "{SpawnData:{entity:{id:\"minecraft:zombie\"}}}",
                    "{SpawnPotentials:[]}",
                    "{TileEntityData:{id:\"minecraft:command_block\"}}",
                    "{Nested:{Command:\"say hi\"}}",
                    "{components:{\"minecraft:block_entity_data\":{id:\"minecraft:command_block\"}}}",
                    "{components:{\"minecraft:entity_data\":{id:\"minecraft:command_block_minecart\"}}}",
                    "{Passengers:[{id:\"minecraft:command_block_minecart\"}]}",
                    "{Passengers:[{id:\"minecraft:falling_block\"}]}",
                    "{Pos:[30000000.0d,64.0d,0.0d]}",
                    "{Pos:[0.0d,20000000.0d,0.0d]}",
                    "{Pos:[1.0d,2.0d]}",
                    "{Motion:[10.1d,0.0d,0.0d]}",
                    "{Rotation:[0.0f,90.5f]}",
                    "{Rotation:[4000000.0f,0.0f]}",
                }) {
                    byte[] bb = bad.getBytes(StandardCharsets.UTF_8);
                    check(!Mc264EntityControl.applyEntityMergeNbt(mergeStand, null, lookup, bb, 0, bb.length),
                        "i1418: reject " + bad);
                }
                // Direct CompoundTag non-finite Pos/Motion/Rotation check (NaN / Infinity).
                CompoundTag nanPos = new CompoundTag();
                net.minecraft.nbt.ListTag nanList = new net.minecraft.nbt.ListTag();
                nanList.add(net.minecraft.nbt.DoubleTag.valueOf(Double.NaN));
                nanList.add(net.minecraft.nbt.DoubleTag.valueOf(64.0));
                nanList.add(net.minecraft.nbt.DoubleTag.valueOf(0.0));
                nanPos.put("Pos", nanList);
                check(!Mc264EntityControl.validateEntityMergePatch(nanPos, null), "i1418: reject NaN Pos");
                CompoundTag infMot = new CompoundTag();
                net.minecraft.nbt.ListTag infList = new net.minecraft.nbt.ListTag();
                infList.add(net.minecraft.nbt.DoubleTag.valueOf(Double.POSITIVE_INFINITY));
                infList.add(net.minecraft.nbt.DoubleTag.valueOf(0.0));
                infList.add(net.minecraft.nbt.DoubleTag.valueOf(0.0));
                infMot.put("Motion", infList);
                check(!Mc264EntityControl.validateEntityMergePatch(infMot, null), "i1418: reject Inf Motion");

                // Null, removed, Player, MinecartCommandBlock, MinecartSpawner, FallingBlockEntity rejected.
                check(!Mc264EntityControl.applyEntityMergeNbt(null, null, lookup, noopEmpty, 0, noopEmpty.length),
                    "i1418: reject null entity");
                check(!Mc264EntityControl.applyEntityMergeNbt(frame, null, lookup, noopEmpty, 0, noopEmpty.length),
                    "i1418: reject removed entity");
                check(!Mc264EntityControl.applyEntityMergeNbt(player, null, lookup, noopEmpty, 0, noopEmpty.length),
                    "i1418: reject ServerPlayer");
                net.minecraft.world.entity.vehicle.minecart.MinecartCommandBlock cmdCart =
                    alloc(net.minecraft.world.entity.vehicle.minecart.MinecartCommandBlock.class);
                setField(cmdCart, Entity.class, "type", EntityTypes.COMMAND_BLOCK_MINECART);
                check(!Mc264EntityControl.applyEntityMergeNbt(cmdCart, null, lookup, noopEmpty, 0, noopEmpty.length),
                    "i1418: reject MinecartCommandBlock");
                net.minecraft.world.entity.vehicle.minecart.MinecartSpawner spCart =
                    alloc(net.minecraft.world.entity.vehicle.minecart.MinecartSpawner.class);
                setField(spCart, Entity.class, "type", EntityTypes.SPAWNER_MINECART);
                check(!Mc264EntityControl.applyEntityMergeNbt(spCart, null, lookup, noopEmpty, 0, noopEmpty.length),
                    "i1418: reject MinecartSpawner");
                net.minecraft.world.entity.item.FallingBlockEntity fb =
                    alloc(net.minecraft.world.entity.item.FallingBlockEntity.class);
                setField(fb, Entity.class, "type", EntityTypes.FALLING_BLOCK);
                check(!Mc264EntityControl.applyEntityMergeNbt(fb, null, lookup, noopEmpty, 0, noopEmpty.length),
                    "i1418: reject FallingBlockEntity");

                // 7. Issue #1451: WorldWrite.entity_set_melee (goal-driven vs brain-driven, replace, remove, lifecycle, fallback hit).
                TestServerLevel hitSl = alloc(TestServerLevel.class);
                setField(hitSl, Level.class, "isClientSide", false);
                setField(hitSl, Level.class, "random", RandomSource.create(9L));
                setField(hitSl, Level.class, "dimension", Level.OVERWORLD);
                setField(hitSl, ServerLevel.class, "environmentAttributes",
                    net.minecraft.world.attribute.EnvironmentAttributeSystem.builder().build());
                var stubSrv = alloc(net.minecraft.server.dedicated.DedicatedServer.class);
                setField(stubSrv, net.minecraft.server.MinecraftServer.class, "debugSubscribers",
                    new net.minecraft.util.debug.ServerDebugSubscribers(stubSrv));
                setField(hitSl, ServerLevel.class, "server", stubSrv);
                hitSl.regAccess = toRegistryAccess(lookup);
                var cow = new net.minecraft.world.entity.animal.cow.Cow(EntityTypes.COW, hitSl);
                cow.setId(601);
                var pig = new net.minecraft.world.entity.animal.pig.Pig(EntityTypes.PIG, hitSl);
                pig.setId(602);
                var sheep = new net.minecraft.world.entity.animal.sheep.Sheep(EntityTypes.SHEEP, hitSl);
                sheep.setId(603);
                var chicken = new net.minecraft.world.entity.animal.chicken.Chicken(EntityTypes.CHICKEN, hitSl);
                chicken.setId(604);
                var rabbit = new net.minecraft.world.entity.animal.rabbit.Rabbit(EntityTypes.RABBIT, hitSl);
                rabbit.setId(605);
                var wolf = new net.minecraft.world.entity.animal.wolf.Wolf(EntityTypes.WOLF, hitSl);
                wolf.setId(606);
                var villager = new net.minecraft.world.entity.npc.villager.Villager(EntityTypes.VILLAGER, hitSl);
                villager.setId(607);
                var goat = new net.minecraft.world.entity.animal.goat.Goat(EntityTypes.GOAT, hitSl);
                goat.setId(608);
                var piglin = new net.minecraft.world.entity.monster.piglin.Piglin(EntityTypes.PIGLIN, hitSl);
                piglin.setId(609);

                check(cow.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE) == null,
                    "i1451: Cow lacks ATTACK_DAMAGE");
                check(wolf.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE) != null,
                    "i1451: Wolf has ATTACK_DAMAGE");
                check(Mc264EntityControl.isGoalDrivenPathfinder(cow), "i1451: Cow is goal-driven");
                check(Mc264EntityControl.isGoalDrivenPathfinder(pig), "i1451: Pig is goal-driven");
                check(Mc264EntityControl.isGoalDrivenPathfinder(sheep), "i1451: Sheep is goal-driven");
                check(Mc264EntityControl.isGoalDrivenPathfinder(chicken), "i1451: Chicken is goal-driven");
                check(Mc264EntityControl.isGoalDrivenPathfinder(rabbit), "i1451: Rabbit is goal-driven");
                check(Mc264EntityControl.isGoalDrivenPathfinder(wolf), "i1451: Wolf is goal-driven");
                var srvZombie = new Zombie(EntityTypes.ZOMBIE, hitSl);
                srvZombie.setId(610);
                check(Mc264EntityControl.isGoalDrivenPathfinder(srvZombie), "i1451: Zombie is goal-driven");
                check(!Mc264EntityControl.isGoalDrivenPathfinder(villager), "i1451: Villager is brain-driven");
                check(!Mc264EntityControl.isGoalDrivenPathfinder(goat), "i1451: Goat is brain-driven");
                check(!Mc264EntityControl.isGoalDrivenPathfinder(piglin), "i1451: Piglin is brain-driven");

                check(!Mc264EntityControl.applyEntityMelee(1, villager, 3.0f, 1.0f, 1), "i1451: reject Villager");
                check(!Mc264EntityControl.applyEntityMelee(1, goat, 3.0f, 1.0f, 1), "i1451: reject Goat");
                check(!Mc264EntityControl.applyEntityMelee(1, piglin, 3.0f, 1.0f, 1), "i1451: reject Piglin");
                check(!Mc264EntityControl.applyEntityMelee(1, stand, 3.0f, 1.0f, 1), "i1451: reject ArmorStand");
                check(!Mc264EntityControl.applyEntityMelee(1, player, 3.0f, 1.0f, 1), "i1451: reject ServerPlayer");
                check(!Mc264EntityControl.applyEntityMelee(1, null, 3.0f, 1.0f, 1), "i1451: reject null");
                check(!Mc264EntityControl.applyEntityMelee(1, cow, 0.0f, 0.0f, 0), "i1451: remove absent -> false");
                check(!Mc264EntityControl.applyEntityMelee(1, cow, 10_001.0f, 1.0f, 1), "i1451: reject >10000 dmg");
                check(!Mc264EntityControl.applyEntityMelee(1, cow, 2.0f, 0.0f, 1), "i1451: reject 0 speed");
                check(!Mc264EntityControl.applyEntityMelee(1, cow, 2.0f, 17.0f, 1), "i1451: reject >16 speed");

                int cowBaseGoals = cow.getGoalSelector().getAvailableGoals().size();
                check(Mc264EntityControl.applyEntityMelee(1, cow, 3.0f, 1.2f, 2), "i1451: install on Cow");
                checkEq(cowBaseGoals + 1, cow.getGoalSelector().getAvailableGoals().size(), "i1451: +1 goal");
                checkEq(1, Mc264EntityControl.activeMeleeGoalCount(), "i1451: count 1");
                // Replace same (slot, mob): no duplicate, updated priority & fallbackDamage.
                check(Mc264EntityControl.applyEntityMelee(1, cow, 5.5f, 1.4f, 0), "i1451: replace on Cow");
                checkEq(cowBaseGoals + 1, cow.getGoalSelector().getAvailableGoals().size(), "i1451: no dup on replace");
                checkEq(1, Mc264EntityControl.activeMeleeGoalCount(), "i1451: count still 1");
                int foundPrio = -1;
                float foundDmg = -1.0f;
                for (net.minecraft.world.entity.ai.goal.WrappedGoal wg : cow.getGoalSelector().getAvailableGoals()) {
                    if (wg.getGoal() instanceof Mc264EntityControl.MarrowMeleeAttackGoal mg) {
                        foundPrio = wg.getPriority();
                        foundDmg = mg.fallbackDamage;
                    }
                }
                checkEq(0, foundPrio, "i1451: replaced priority 0");
                check(foundDmg == 5.5f, "i1451: replaced fallbackDamage 5.5");

                // Second slot installs independently; removing slot 1 leaves slot 2.
                check(Mc264EntityControl.applyEntityMelee(2, cow, 2.0f, 1.0f, 4), "i1451: slot 2 on Cow");
                checkEq(cowBaseGoals + 2, cow.getGoalSelector().getAvailableGoals().size(), "i1451: +2 goals");
                check(Mc264EntityControl.applyEntityMelee(1, cow, 0.0f, 0.0f, 0), "i1451: remove slot 1");
                check(!Mc264EntityControl.applyEntityMelee(1, cow, -1.0f, 0.0f, 0), "i1451: remove slot 1 again -> false");
                checkEq(cowBaseGoals + 1, cow.getGoalSelector().getAvailableGoals().size(), "i1451: slot 2 remains");

                // Mc264CollisionPolicy.clearSlot detaches slot 2.
                Mc264CollisionPolicy.clearSlot(null, 2);
                checkEq(cowBaseGoals, cow.getGoalSelector().getAvailableGoals().size(), "i1451: clearSlot detaches");
                checkEq(0, Mc264EntityControl.activeMeleeGoalCount(), "i1451: count 0 after clearSlot");

                // Dead & removed mobs rejected and pruned on next insert; removeEntity & resetServer detach.
                check(Mc264EntityControl.applyEntityMelee(1, pig, 2.0f, 1.0f, 1), "i1451: install Pig");
                check(Mc264EntityControl.applyEntityMelee(1, sheep, 2.0f, 1.0f, 1), "i1451: install Sheep");
                check(Mc264EntityControl.applyEntityMelee(1, chicken, 1.0f, 1.0f, 1), "i1451: install Chicken");
                check(Mc264EntityControl.applyEntityMelee(1, rabbit, 1.5f, 1.2f, 1), "i1451: install Rabbit");
                check(Mc264EntityControl.applyEntityMelee(1, wolf, 4.0f, 1.0f, 3), "i1451: install Wolf");
                pig.setHealth(0.0f);
                check(!Mc264EntityControl.applyEntityMelee(1, pig, 2.0f, 1.0f, 1), "i1451: reject dead Pig");
                setField(sheep, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                check(!Mc264EntityControl.applyEntityMelee(1, sheep, 2.0f, 1.0f, 1), "i1451: reject removed Sheep");
                check(Mc264EntityControl.applyEntityMelee(1, cow, 2.0f, 1.0f, 1), "i1451: install Cow triggers prune");
                checkEq(4, Mc264EntityControl.activeMeleeGoalCount(), "i1451: dead/removed pruned (chicken,rabbit,wolf,cow)");
                Mc264EntityControl.removeEntity(cow.getId());
                checkEq(cowBaseGoals, cow.getGoalSelector().getAvailableGoals().size(), "i1451: removeEntity detaches");
                checkEq(3, Mc264EntityControl.activeMeleeGoalCount(), "i1451: count 3 after removeEntity");
                int chickenBase = chicken.getGoalSelector().getAvailableGoals().size() - 1;
                Mc264EntityControl.resetServer();
                checkEq(0, Mc264EntityControl.activeMeleeGoalCount(), "i1451: count 0 after resetServer");
                checkEq(chickenBase, chicken.getGoalSelector().getAvailableGoals().size(), "i1451: resetServer detaches");

                // Fallback melee hit on Cow (no ATTACK_DAMAGE) deals fallbackDamage and sets lastHurtMob without throwing;
                // Wolf (has ATTACK_DAMAGE) delegates to vanilla doHurtTarget.
                var dtHolder = net.minecraft.core.Holder.direct(
                    new net.minecraft.world.damagesource.DamageType("mob", 0.1f));
                final var mobAtkSrc = new net.minecraft.world.damagesource.DamageSource(dtHolder, cow);
                final class StubDamageSources extends net.minecraft.world.damagesource.DamageSources {
                    net.minecraft.world.damagesource.DamageSource src;
                    StubDamageSources() { super(null); }
                    @Override
                    public net.minecraft.world.damagesource.DamageSource mobAttack(LivingEntity attacker) {
                        return src;
                    }
                }
                StubDamageSources stubDs = alloc(StubDamageSources.class);
                stubDs.src = mobAtkSrc;
                final float[] recordedDmg = { -1.0f };
                final boolean[] doHurtCalled = { false };
                var testCow = new net.minecraft.world.entity.animal.cow.Cow(EntityTypes.COW, hitSl) {
                    @Override
                    public net.minecraft.world.damagesource.DamageSources damageSources() {
                        return stubDs;
                    }
                    @Override
                    public boolean isWithinMeleeAttackRange(LivingEntity t) { return true; }
                    @Override
                    public boolean hasLineOfSight(Entity t) { return true; }
                    @Override
                    public void swingForAttack(net.minecraft.world.InteractionHand hand) {}
                    @Override
                    public void causeExtraKnockback(Entity t, float kb, net.minecraft.world.phys.Vec3 prev,
                        net.minecraft.world.damagesource.DamageSource s, float amt, boolean flag) {}
                };
                testCow.setId(620);
                var testTarget = new net.minecraft.world.entity.animal.pig.Pig(EntityTypes.PIG, hitSl) {
                    @Override
                    public boolean hurtServer(ServerLevel sl, net.minecraft.world.damagesource.DamageSource src, float amt) {
                        recordedDmg[0] = amt;
                        return true;
                    }
                };
                testTarget.setId(621);
                check(Mc264EntityControl.performFallbackMeleeHit(hitSl, testCow, testTarget, 6.5f),
                    "i1451: fallback hit returns true");
                check(recordedDmg[0] == 6.5f, "i1451: fallback hit dealt 6.5, got " + recordedDmg[0]);
                check(testCow.getLastHurtMob() == testTarget, "i1451: fallback hit sets lastHurtMob");

                var testWolf = new net.minecraft.world.entity.animal.wolf.Wolf(EntityTypes.WOLF, hitSl) {
                    @Override
                    public boolean isWithinMeleeAttackRange(LivingEntity t) { return true; }
                    @Override
                    public boolean hasLineOfSight(Entity t) { return true; }
                    @Override
                    public void swingForAttack(net.minecraft.world.InteractionHand hand) {}
                    @Override
                    public boolean doHurtTarget(ServerLevel sl, Entity target) {
                        doHurtCalled[0] = true;
                        return true;
                    }
                };
                testWolf.setId(622);
                setField(testWolf, Entity.class, "level", hitSl);
                var wolfGoal = new Mc264EntityControl.MarrowMeleeAttackGoal(testWolf, 1.0, 99.0f);
                wolfGoal.checkAndPerformAttack(testTarget);
                check(doHurtCalled[0], "i1451: Wolf delegates to vanilla doHurtTarget");

                // #1960: TRAIT_STAY_FROM_OWNER keeps an unordered tamed pet from sitting when its owner is away.
                LivingEntity[] ownerRef = { null };
                var sitWolf = new net.minecraft.world.entity.animal.wolf.Wolf(EntityTypes.WOLF, hitSl) {
                    @Override public boolean isTame() { return true; }
                    @Override public boolean isInWater() { return false; }
                    @Override public boolean onGround() { return true; }
                    @Override public LivingEntity getOwner() { return ownerRef[0]; }
                };
                sitWolf.setId(1960);
                setField(sitWolf, Entity.class, "level", hitSl);
                var sitGoal = new net.minecraft.world.entity.ai.goal.SitWhenOrderedToGoal(sitWolf);
                ServerLevel otherSl = (ServerLevel) Class.forName("sun.misc.Unsafe")
                    .getMethod("allocateInstance", Class.class)
                    .invoke(unsafe, ServerLevel.class);
                var awayOwner = new net.minecraft.world.entity.animal.wolf.Wolf(EntityTypes.WOLF, hitSl);
                setField(awayOwner, Entity.class, "level", otherSl);

                Mc264Attributes.clearTraitsForSlot(1);
                try {
                    // Without trait: null owner and other-level owner both return vanilla true.
                    sitWolf.setOrderedToSit(false);
                    ownerRef[0] = null;
                    check(sitGoal.canUse() && Mc264EntityTraits.filterSitWhenOrderedCanUse(sitGoal.canUse(), sitWolf),
                        "i1960: without trait + null owner -> true");
                    ownerRef[0] = awayOwner;
                    check(sitGoal.canUse() && Mc264EntityTraits.filterSitWhenOrderedCanUse(sitGoal.canUse(), sitWolf),
                        "i1960: without trait + other-level owner -> true");

                    // With TRAIT_STAY_FROM_OWNER and !isOrderedToSit: null/other-level owner -> false.
                    check(Mc264Attributes.setTraitsForTest(1, 1960, WearablesCodec.TRAIT_STAY_FROM_OWNER, 0, 0, 0),
                        "i1960: set TRAIT_STAY_FROM_OWNER");
                    ownerRef[0] = null;
                    check(sitGoal.canUse() && !Mc264EntityTraits.filterSitWhenOrderedCanUse(sitGoal.canUse(), sitWolf),
                        "i1960: trait + !ordered + null owner -> false");
                    check(!sitGoal.canContinueToUse(), "i1960: canContinueToUse is false when !ordered");
                    ownerRef[0] = awayOwner;
                    check(sitGoal.canUse() && !Mc264EntityTraits.filterSitWhenOrderedCanUse(sitGoal.canUse(), sitWolf),
                        "i1960: trait + !ordered + other-level owner -> false");
                    check(!sitGoal.canContinueToUse(), "i1960: canContinueToUse false for other-level owner");

                    // With TRAIT_STAY_FROM_OWNER and explicit isOrderedToSit: stays true.
                    sitWolf.setOrderedToSit(true);
                    ownerRef[0] = null;
                    check(sitGoal.canUse() && Mc264EntityTraits.filterSitWhenOrderedCanUse(sitGoal.canUse(), sitWolf),
                        "i1960: trait + ordered + null owner -> true");
                    check(sitGoal.canContinueToUse(), "i1960: canContinueToUse true when ordered");
                    ownerRef[0] = awayOwner;
                    check(sitGoal.canUse() && Mc264EntityTraits.filterSitWhenOrderedCanUse(sitGoal.canUse(), sitWolf),
                        "i1960: trait + ordered + other-level owner -> true");

                    // Clearing trait restores vanilla true.
                    sitWolf.setOrderedToSit(false);
                    ownerRef[0] = null;
                    check(Mc264Attributes.setTraitsForTest(1, 1960, 0, WearablesCodec.TRAIT_STAY_FROM_OWNER, 0, 0),
                        "i1960: clear TRAIT_STAY_FROM_OWNER");
                    check(Mc264EntityTraits.filterSitWhenOrderedCanUse(sitGoal.canUse(), sitWolf),
                        "i1960: cleared trait + null owner -> true");
                } finally {
                    Mc264Attributes.clearTraitsForSlot(1);
                }
            } finally {
                Mc264EntityControl.resetServer();
            }
        }

        private static final class StubIronGolem extends net.minecraft.world.entity.animal.golem.IronGolem {
            boolean hasLos = true;
            boolean forceCanAttackFalse;

            StubIronGolem(net.minecraft.world.level.Level level) {
                super(EntityTypes.IRON_GOLEM, level);
            }

            @Override
            public boolean canAttack(LivingEntity t) {
                if (forceCanAttackFalse) return false;
                return Mc264ServerPolicy.filterMobCanAttack(super.canAttack(t), this, t);
            }

            @Override
            public boolean hasLineOfSight(Entity e) {
                return hasLos;
            }

            @Override
            public net.minecraft.world.scores.PlayerTeam getTeam() {
                return null;
            }
        }
    }
}