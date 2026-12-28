package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.MenuScreenCodec;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.PublishedSlotTable;
import com.marrow.hostcore.RegistryIdsCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.JsonOps;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Unit tests for Pillar H PR 2: {@link WearablesCodec} and {@link PublishedSlotTable} sync-op
 * disjointness, {@code MCRT} custom criterion-trigger parsing, {@link Mc264Wearables} attachment
 * decoding and slot cleanup, {@link Mc264Attributes} trait merging and cleanup, and (when full
 * runtime jars are present) {@code minecraft:attribute} in {@link Mc264RegistryIds} and
 * {@link Mc264Attributes.MarrowCriterionTrigger} JSON codec matching.
 */
public final class Mc264PillarHPr2Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "org/apache/commons/lang3/StringEscapeUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static int checks;

    private Mc264PillarHPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        testSyncOpDisjointnessAndFlags();
        testMcrtParseAndReject();
        testWearablesTableAndDecode();
        testHeldItemTintTableAndRendering();
        testHeldItemTextureTableAndLifecycle();
        testFirstPersonItemOffset();
        testFirstPersonArmOffset();
        testSlotTintTableAndMapping();
        testTraitsMergeAndCleanup();

        ClassLoader cl = Mc264PillarHPr2Test.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) {
                hasRuntime = false;
                break;
            }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }
            testRegistryIdsIncludesAttribute();
            testCriterionTriggerCodec(reloadable);
            testHeldItemTintQuadsAndDispatch();
            testHeldItemTintTranslucentSheets();
            SlotTintRuntimeChecks.run();
            System.out.println("[Mc264PillarHPr2Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarHPr2Test] PASS (" + checks + " checks, bootstrap skipped)");
        }
    }

    private static void testSyncOpDisjointnessAndFlags() {
        for (int op = 1; op <= PlayerOpsCodec.SYNC_OP_ENTITY_ITEM_TAKE; op++) {
            check(!PublishedSlotTable.isContainerSyncOp(op), "PlayerOps op " + op + " must not collide with container");
            check(!WearablesCodec.isClientSyncOp(op) && !WearablesCodec.isAttrSyncOp(op), "PlayerOps op " + op + " disjoint from wearables");
        }
        for (int op = WearablesCodec.SYNC_OP_CLIENT_BASE; op <= WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS; op++) {
            check(!DebugScreenCodec.isDebugSyncOp(op), "Wearables op " + op + " disjoint from debug");
            check(!PublishedSlotTable.isContainerSyncOp(op), "Wearables op " + op + " disjoint from container");
            check(op > HostCallCodec.HC_MOD_ITEM_PORT_MARK, "Wearables op " + op + " above HostCallCodec");
        }
        check(PlayerInvSync.PLAYER_FLAG_FALL_FLYING == (1 << 13), "PLAYER_FLAG_FALL_FLYING bit 13");
        check(MenuScreenCodec.SCREEN_FLAG_MOUNT == (1 << 11), "SCREEN_FLAG_MOUNT bit 11");
        check(HostCoreRuntime.EXT_HOOK_ID_DISPENSE == 8, "EXT_HOOK_ID_DISPENSE == 8");
        check(HostCoreRuntime.DISPENSE_MAGIC == 0x3153444D, "DISPENSE_MAGIC == MDS1");
        check(McntDefs.MCNT_MCRT_DIR_EXT_OFF == 0x0DC, "MCRT dir ext off == 0x0DC");
    }

    private static void testMcrtParseAndReject() {
        String id = "accessories:equip_accessory";
        byte[] idBytes = id.getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mcrtOff = (poolOff + idBytes.length + 7) & ~7;
        int total = mcrtOff + McntDefs.MCRT_HEADER_BYTES + McntDefs.STRIDE_CRITERION_TRIGGER;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntDefs.MCNT_FLAG_CRITERION_TRIGGERS);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, idBytes.length);
        bb.putInt(McntDefs.MCNT_MCRT_DIR_EXT_OFF, mcrtOff);
        System.arraycopy(idBytes, 0, raw, poolOff, idBytes.length);
        bb.putInt(mcrtOff, McntDefs.MCRT_MAGIC);
        bb.putInt(mcrtOff + 4, 1);
        bb.putInt(mcrtOff + 8, McntDefs.STRIDE_CRITERION_TRIGGER);
        bb.putInt(mcrtOff + 12, McntDefs.MCRT_VERSION);
        int rec = mcrtOff + McntDefs.MCRT_HEADER_BYTES;
        long h = Xxh64.hash(id);
        bb.putLong(rec, h);
        bb.putInt(rec + 8, 0);
        bb.putInt(rec + 12, idBytes.length);
        bb.putInt(rec + 16, 0);
        bb.putInt(rec + 20, 0);

        McntDefs.CriterionTriggerDef[] parsed = McntDefs.parseCriterionTriggers(raw);
        check(parsed.length == 1 && parsed[0].id().equals(id) && parsed[0].idHash() == h, "MCRT valid round-trip");

        bb.putInt(rec + 16, 1);
        boolean rejected = false;
        try {
            McntDefs.parseCriterionTriggers(raw);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "MCRT rejects non-zero reserved flags");
    }

    private static void testWearablesTableAndDecode() {
        Mc264Wearables.reset();
        try {
            byte[] req = new byte[16 + WearablesCodec.ATTACHMENT_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0, 3); // modSlot
            bb.putLong(4, (1L << 32) | 77L);
            bb.putInt(12, 1);
            req[16] = WearablesCodec.BONE_HEAD;
            req[17] = WearablesCodec.ATTACH_KIND_ITEM;
            req[18] = 5;
            req[19] = WearablesCodec.ATTACH_FLAG_HIDE_CAPE;
            bb.putInt(20, 0);
            bb.putLong(24, Xxh64.hash("minecraft:gold_helmet"));
            bb.putFloat(16 + 40, 1.0f);
            bb.putFloat(16 + 44, 1.0f);
            bb.putFloat(16 + 48, 1.0f);
            bb.putInt(16 + 52, 0xFFFF_FFFF);
            byte[] out = new byte[4];
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_SET, req, req.length, out, out.length) == 1 && out[0] == 1,
                "attachments_set succeeds");
            check(Mc264Wearables.activeEntityCount() == 1, "activeEntityCount == 1");

            // Reject NaN scale.
            bb.putFloat(16 + 40, Float.NaN);
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_SET, req, req.length, out, out.length) == 1 && out[0] == 0,
                "attachments_set rejects NaN");

            // Equip override for slot 4 (different modSlot 5).
            byte[] ov = new byte[28];
            ByteBuffer ob = ByteBuffer.wrap(ov).order(ByteOrder.LITTLE_ENDIAN);
            ob.putInt(0, 5);
            ob.putLong(4, (1L << 32) | 77L);
            ov[12] = WearablesCodec.EQUIP_SLOT_CHEST;
            ov[13] = WearablesCodec.EQUIP_OVERRIDE_HIDE;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_EQUIP_OVERRIDE, ov, ov.length, out, out.length) == 1 && out[0] == 1,
                "equip_override succeeds");

            // Clearing modSlot 3 leaves modSlot 5's override active.
            Mc264Wearables.clearSlot(3);
            check(Mc264Wearables.activeEntityCount() == 1, "modSlot 5 override retained after clearing slot 3");
            Mc264Wearables.clearSlot(5);
            check(Mc264Wearables.activeEntityCount() == 0, "entity evicted after clearing slot 5");

            // #2175: SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS (321) atomic copy-on-write batch update.
            {
                long eBits = (1L << 32) | 88L;
                byte[] setA = new byte[16 + 2 * WearablesCodec.ATTACHMENT_BYTES];
                ByteBuffer ba = ByteBuffer.wrap(setA).order(ByteOrder.LITTLE_ENDIAN);
                ba.putInt(0, 2); ba.putLong(4, eBits); ba.putInt(12, 2);
                // A[0]
                setA[16] = WearablesCodec.BONE_HEAD; setA[17] = WearablesCodec.ATTACH_KIND_ITEM; setA[18] = 5; setA[19] = 0;
                ba.putInt(20, 3); ba.putLong(24, 0x1111L);
                ba.putFloat(16 + 16, 0.1f); ba.putFloat(16 + 40, 1.0f); ba.putFloat(16 + 44, 1.0f); ba.putFloat(16 + 48, 1.0f);
                ba.putInt(16 + 52, 0xAABB_CCDD);
                // A[1]
                int a1o = 16 + WearablesCodec.ATTACHMENT_BYTES;
                setA[a1o] = WearablesCodec.BONE_BODY; setA[a1o + 1] = WearablesCodec.ATTACH_KIND_WINGS;
                setA[a1o + 2] = 8; setA[a1o + 3] = WearablesCodec.ATTACH_FLAG_HIDE_CAPE;
                ba.putInt(a1o + 4, 9); ba.putLong(a1o + 8, 0x2222L);
                ba.putFloat(a1o + 40, 1.0f); ba.putFloat(a1o + 44, 1.0f); ba.putFloat(a1o + 48, 1.0f);
                ba.putInt(a1o + 52, 0x1122_3344);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_SET, setA, setA.length, out, 1) == 1 && out[0] == 1,
                    "i2175: setA ok");

                byte[] setB = new byte[16 + WearablesCodec.ATTACHMENT_BYTES];
                ByteBuffer bbb = ByteBuffer.wrap(setB).order(ByteOrder.LITTLE_ENDIAN);
                bbb.putInt(0, 6); bbb.putLong(4, eBits); bbb.putInt(12, 1);
                setB[16] = WearablesCodec.BONE_RIGHT_ARM; setB[17] = WearablesCodec.ATTACH_KIND_ITEM; setB[18] = 0; setB[19] = 0;
                bbb.putLong(24, 0x3333L);
                bbb.putFloat(16 + 28, 45.0f); bbb.putFloat(16 + 40, 1.0f); bbb.putFloat(16 + 44, 1.0f); bbb.putFloat(16 + 48, 1.0f);
                bbb.putInt(16 + 52, 0xFFFF_FFFF);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_SET, setB, setB.length, out, 1) == 1 && out[0] == 1,
                    "i2175: setB ok");

                Mc264Wearables.Attachment[] beforeMerged = Mc264Wearables.mergedSnapshotForTest(88);
                Mc264Wearables.Attachment[] beforeB = Mc264Wearables.modSnapshotForTest(88, 6);
                check(beforeMerged != null && beforeMerged.length == 3, "i2175: merged len 3");
                Mc264Wearables.Attachment beforeA0 = beforeMerged[0];
                Mc264Wearables.Attachment beforeB0 = beforeMerged[2];

                // Update mod A index 1 only.
                byte[] upd1 = new byte[16 + WearablesCodec.ATTACHMENT_TRANSFORM_BYTES];
                ByteBuffer ub = ByteBuffer.wrap(upd1).order(ByteOrder.LITTLE_ENDIAN);
                ub.putInt(0, 2); ub.putLong(4, eBits); ub.putInt(12, 1);
                ub.putInt(16, 1);
                ub.putFloat(20, 0.25f); ub.putFloat(24, -0.5f); ub.putFloat(28, 1.0f);
                ub.putFloat(32, 15.0f); ub.putFloat(36, 90.0f); ub.putFloat(40, -30.0f);
                ub.putFloat(44, 1.5f); ub.putFloat(48, 0.75f); ub.putFloat(52, -1.0f);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, upd1, upd1.length, out, 1) == 1 && out[0] == 1,
                    "i2175: update A[1] ok");

                Mc264Wearables.Attachment[] afterMerged = Mc264Wearables.mergedSnapshotForTest(88);
                check(afterMerged != beforeMerged, "i2175: publishes new snapshot array");
                check(afterMerged[0] == beforeA0, "i2175: A[0] exact same Attachment instance");
                check(afterMerged[2] == beforeB0, "i2175: B[0] exact same Attachment instance");
                check(Mc264Wearables.modSnapshotForTest(88, 6) == beforeB, "i2175: mod B array untouched");
                Mc264Wearables.Attachment a1 = afterMerged[1];
                check(a1.bone() == WearablesCodec.BONE_BODY && a1.kind() == WearablesCodec.ATTACH_KIND_WINGS
                    && a1.displayCtx() == 8 && a1.flags() == WearablesCodec.ATTACH_FLAG_HIDE_CAPE
                    && a1.itemHash() == 0x2222L && a1.metaId() == 9 && a1.tintRgba() == 0x1122_3344,
                    "i2175: A[1] non-transform fields preserved");
                check(a1.tx() == 0.25f && a1.ry() == 90.0f && a1.sx() == 1.5f && a1.sz() == -1.0f,
                    "i2175: A[1] transform updated");

                // Rejected batches (valid entry 0 + invalid entry 1) leave snapshot reference untouched.
                byte[] upd2 = new byte[16 + 2 * WearablesCodec.ATTACHMENT_TRANSFORM_BYTES];
                ByteBuffer u2 = ByteBuffer.wrap(upd2).order(ByteOrder.LITTLE_ENDIAN);
                u2.putInt(0, 2); u2.putLong(4, eBits); u2.putInt(12, 2);
                u2.putInt(16, 0); u2.putFloat(20, 5.0f); u2.putFloat(44, 1.0f); u2.putFloat(48, 1.0f); u2.putFloat(52, 1.0f);
                int u2b = 16 + WearablesCodec.ATTACHMENT_TRANSFORM_BYTES;
                // Duplicate index 0
                u2.putInt(u2b, 0); u2.putFloat(u2b + 28, 1.0f); u2.putFloat(u2b + 32, 1.0f); u2.putFloat(u2b + 36, 1.0f);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, upd2, upd2.length, out, 1) == 1 && out[0] == 0,
                    "i2175: reject dup index");
                // Out-of-range index 2
                u2.putInt(u2b, 2);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, upd2, upd2.length, out, 1) == 1 && out[0] == 0,
                    "i2175: reject oob index");
                // NaN rotation
                u2.putInt(u2b, 1); u2.putFloat(u2b + 16, Float.NaN);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, upd2, upd2.length, out, 1) == 1 && out[0] == 0,
                    "i2175: reject NaN rot");
                // Out-of-bounds scale
                u2.putFloat(u2b + 16, 0.0f); u2.putFloat(u2b + 28, 16.5f);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, upd2, upd2.length, out, 1) == 1 && out[0] == 0,
                    "i2175: reject scale > 16");
                // Missing list (modSlot 9) and empty batch and short header
                ub.putInt(0, 9);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, upd1, upd1.length, out, 1) == 1 && out[0] == 0,
                    "i2175: reject missing slot list");
                byte[] emptyUpd = new byte[16];
                ByteBuffer.wrap(emptyUpd).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 2).putLong(4, eBits).putInt(12, 0);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, emptyUpd, 16, out, 1) == 1 && out[0] == 0,
                    "i2175: reject empty batch");
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, new byte[15], 15, out, 1) == -1,
                    "i2175: reject short header");
                check(Mc264Wearables.mergedSnapshotForTest(88) == afterMerged, "i2175: rejected batches mutated nothing");

                // clearSlot invalidates mod A updates; reset invalidates mod B updates.
                Mc264Wearables.clearSlot(2);
                ub.putInt(0, 2);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, upd1, upd1.length, out, 1) == 1 && out[0] == 0,
                    "i2175: clearSlot invalidates updates");
                Mc264Wearables.reset();
                ub.putInt(0, 6); ub.putInt(16, 0);
                check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS, upd1, upd1.length, out, 1) == 1 && out[0] == 0,
                    "i2175: reset invalidates updates");
            }
            check(Mc264Wearables.computeLight(0, WearablesCodec.ATTACH_FLAG_FULLBRIGHT, 0xFFFF_FFFF) == 0x00F0_00F0,
                "fullbright packed light");
        } finally {
            Mc264Wearables.reset();
        }
    }

    private static void testTraitsMergeAndCleanup() {
        Mc264Attributes.clearAllTraitsForTest();
        try {
            check(Mc264Attributes.setTraitsForTest(1, 50, WearablesCodec.TRAIT_PIGLIN_SAFE, 0, 2, 1), "set slot 1 traits");
            check(Mc264Attributes.setTraitsForTest(2, 50, WearablesCodec.TRAIT_DENY_PIGLIN, 0, 1, 3), "set slot 2 traits");
            check(!Mc264Attributes.setTraitsForTest(1, 50, 1 << 22, 0, 0, 0), "reject unknown trait bit");
            check(Mc264Attributes.activeTraitCount() == 1, "one tracked entity");
            Mc264Attributes.clearTraitsForSlot(1);
            check(Mc264Attributes.activeTraitCount() == 1, "still tracked while slot 2 active");
            Mc264Attributes.clearTraitsForSlot(2);
            check(Mc264Attributes.activeTraitCount() == 0, "evicted when all slots cleared");
        } finally {
            Mc264Attributes.clearAllTraitsForTest();
        }
        // #1748: opEntityEquipSet refreshes server EEX1 extras on both clear and set paths.
        try (var in = Mc264Attributes.class.getResourceAsStream("Mc264Attributes.class")) {
            check(in != null, "i1748: Mc264Attributes.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            int refreshCalls = 0;
            for (var mm : cm.methods()) {
                if ("opEntityEquipSet".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                    for (var el : mm.code().get()) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && "refreshServerEntityExtras".equals(inv.name().stringValue())) {
                            refreshCalls++;
                        }
                    }
                }
            }
            check(refreshCalls == 2, "i1748: opEntityEquipSet calls refreshServerEntityExtras on clear + set, got " + refreshCalls);
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void testRegistryIdsIncludesAttribute() {
        check(Mc264RegistryIds.STATIC_REGISTRY_COUNT == 10, "STATIC_REGISTRY_COUNT == 10");
        byte[] mrg = Mc264RegistryIds.buildStaticMrg1(new HostDiagRing());
        check(mrg != null && mrg.length > 0, "buildStaticMrg1 non-empty");
        long attrRegHash = Xxh64.hash(RegistryIdsCodec.REG_ATTRIBUTE);
        ByteBuffer bb = ByteBuffer.wrap(mrg).order(ByteOrder.LITTLE_ENDIAN);
        int count = bb.getInt(8);
        boolean found = false;
        for (int i = 0; i < count; i++) {
            int at = RegistryIdsCodec.MRG1_HEADER_BYTES + i * RegistryIdsCodec.MRG1_ENTRY_BYTES;
            if (bb.getLong(at) == attrRegHash) {
                found = true;
                break;
            }
        }
        check(found, "MRG1 static snapshot includes minecraft:attribute");
    }

    private static void testCriterionTriggerCodec(net.minecraft.core.HolderLookup.Provider lookup) {
        var ops = lookup.createSerializationContext(JsonOps.INSTANCE);
        var json = JsonParser.parseString("{\"item\":{\"items\":\"minecraft:elytra\"},\"slot\":\"cape\"}");
        var res = Mc264Attributes.MarrowCriterionTrigger.Instance.CODEC.parse(ops, json);
        check(res.isSuccess(), "MarrowCriterionTrigger.Instance parses JSON: " + res);
        var inst = res.getOrThrow();
        check(inst.matches(new ItemStack(Items.ELYTRA), "cape"), "matches elytra in cape slot");
        check(!inst.matches(new ItemStack(Items.ELYTRA), "ring"), "rejects wrong slot");
        check(!inst.matches(new ItemStack(Items.STICK), "cape"), "rejects wrong item");
    }

    private static byte[] heldTintReq(int modSlot, long entityBits, int hand, int rgba) {
        byte[] req = new byte[WearablesCodec.HELD_ITEM_TINT_REQ_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, modSlot);
        bb.putLong(4, entityBits);
        req[12] = (byte) hand;
        bb.putInt(16, rgba);
        return req;
    }

    private static byte[] slotTintReq(int modSlot, int slot, int rgba) {
        byte[] req = new byte[WearablesCodec.SLOT_TINT_REQ_BYTES];
        WearablesCodec.putLe32(req, 0, modSlot);
        req[4] = (byte) slot;
        req[5] = (byte) (slot >>> 8);
        WearablesCodec.putLe32(req, 8, rgba);
        return req;
    }

    private static void testSlotTintTableAndMapping() {
        Mc264Wearables.reset();
        try {
            check(!Mc264SlotTint.hasAny() && Mc264SlotTint.activeMask() == 0L, "slot tint initially inactive");
            check(Mc264SlotTint.totalEntryCount() == 0, "slot tint initially 0 entries");
            check(Mc264SlotTint.lookupPremulArgb(0) == -1, "inactive slot 0 returns -1");
            check(Mc264SlotTint.lookupPremulArgb(40) == -1, "inactive slot 40 returns -1");
            check(Mc264SlotTint.lookupPremulArgb(-1) == -1 && Mc264SlotTint.lookupPremulArgb(41) == -1,
                "out-of-range lookup returns -1");

            // Hud.extractItemHotbar seed -> local-player slot mapping.
            check(Mc264SlotTint.hudSeedToSlot(0) == -1, "seed 0 invalid");
            for (int i = 0; i < 9; i++) {
                check(Mc264SlotTint.hudSeedToSlot(i + 1) == i, "seed " + (i + 1) + " -> hotbar " + i);
            }
            check(Mc264SlotTint.hudSeedToSlot(10) == WearablesCodec.SLOT_TINT_OFFHAND, "seed 10 -> offhand 40");
            check(Mc264SlotTint.hudSeedToSlot(11) == -1, "seed 11 invalid");
            check(Mc264SlotTint.resolveLocalPlayerSlot(null, null) == -1, "null slot/inventory -> -1");

            // Sync-op framing and validation.
            byte[] out = new byte[4];
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, new byte[11], 11, out, 1) == -1,
                "slot tint reject short req");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, new byte[13], 13, out, 1) == -1,
                "slot tint reject long req");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, slotTintReq(0, 0, 0xFF00_00FF), 12, out, 0) == -1,
                "slot tint reject 0 outCap");
            byte[] badPad = slotTintReq(0, 0, 0xFF00_00FF);
            badPad[6] = 1;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, badPad, 12, out, 1) == 1 && out[0] == 0,
                "slot tint reject non-zero pad[0]");
            badPad[6] = 0;
            badPad[7] = (byte) 0x80;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, badPad, 12, out, 1) == 1 && out[0] == 0,
                "slot tint reject non-zero pad[1]");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, slotTintReq(0, 41, 0xFF00_00FF), 12, out, 1) == 1 && out[0] == 0,
                "slot tint reject slot 41");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, slotTintReq(0, 0xFFFF, 0xFF00_00FF), 12, out, 1) == 1 && out[0] == 0,
                "slot tint reject slot 65535");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, slotTintReq(-1, 0, 0xFF00_00FF), 12, out, 1) == 1 && out[0] == 0,
                "slot tint reject negative modSlot");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, slotTintReq(WearablesCodec.MAX_MOD_SLOTS, 0, 0xFF00_00FF), 12, out, 1) == 1 && out[0] == 0,
                "slot tint reject modSlot >= MAX");

            // Opaque, translucent (premultiplied), and alpha-0 (hidden) RGBA -> premul ARGB.
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_SLOT_TINT_SET, slotTintReq(1, 40, 0xFF00_00FF), 12, out, 1) == 1 && out[0] == 1,
                "set offhand opaque red");
            check(Mc264SlotTint.activeMask() == (1L << 40), "bit 40 set");
            check(Mc264SlotTint.lookupPremulArgb(40) == 0xFFFF_0000, "0xFF0000FF -> 0xFFFF0000");
            check(Mc264SlotTint.setTint(1, 0, 0xFF00_0080), "set slot 0 translucent red");
            check(Mc264SlotTint.lookupPremulArgb(0) == 0x8080_0000, "0xFF000080 -> premul 0x80800000");
            check(Mc264SlotTint.setTint(1, 39, 0xFF00_0000), "set slot 39 alpha-0");
            check(Mc264SlotTint.lookupPremulArgb(39) == 0, "0xFF000000 -> premul 0 (active, not -1)");
            check(Mc264SlotTint.setTint(1, 40, 0xFF00_00FF), "idempotent same-value update");
            check(Mc264SlotTint.totalEntryCount() == 3, "still 3 entries after idempotent update");

            // Multi-mod ownership: last writer wins; clearing via 0xFFFFFFFF restores prior mod.
            check(Mc264SlotTint.setTint(2, 40, 0x00FF_00FF), "mod 2 overrides offhand");
            check(Mc264SlotTint.lookupPremulArgb(40) == 0xFF00_FF00, "mod 2 wins");
            check(Mc264SlotTint.setTint(2, 40, WearablesCodec.SLOT_TINT_IDENTITY), "mod 2 clears via 0xFFFFFFFF");
            check(Mc264SlotTint.lookupPremulArgb(40) == 0xFFFF_0000, "mod 1 restored");
            // Re-writing same color from earlier mod promotes it back to last writer.
            check(Mc264SlotTint.setTint(2, 40, 0x00FF_00FF), "mod 2 overrides again");
            check(Mc264SlotTint.setTint(1, 40, 0xFF00_00FF), "mod 1 re-asserts");
            check(Mc264SlotTint.lookupPremulArgb(40) == 0xFFFF_0000, "mod 1 wins after re-assert");

            // entity_attachments_clear(null) must NOT clear slot tints; SYNC_OP_WEARABLES_CLEAR_SLOT MUST.
            byte[] clrAtt = new byte[12];
            WearablesCodec.putLe32(clrAtt, 0, 1);
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_CLEAR, clrAtt, 12, out, 1) == 1 && out[0] == 1,
                "attachments_clear(null) ok");
            check(Mc264SlotTint.lookupPremulArgb(40) == 0xFFFF_0000, "attachments_clear preserves slot tint");
            byte[] clrSlot = new byte[4];
            WearablesCodec.putLe32(clrSlot, 0, 1);
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_WEARABLES_CLEAR_SLOT, clrSlot, 4, out, 1) == 1 && out[0] == 1,
                "wearables_clear_slot(1) ok");
            check(Mc264SlotTint.lookupPremulArgb(40) == 0xFF00_FF00, "clearing mod 1 restores mod 2 on slot 40");
            check(Mc264SlotTint.activeMask() == (1L << 40), "only slot 40 remains active");
            check(Mc264SlotTint.setTint(2, 40, WearablesCodec.SLOT_TINT_CLEAR), "mod 2 clears via 0");
            check(!Mc264SlotTint.hasAny() && Mc264SlotTint.totalEntryCount() == 0, "empty after clear");

            // All 41 bits (0..=40) fit in activeMask without overflow.
            for (int s = 0; s <= WearablesCodec.SLOT_TINT_MAX_SLOT; s++) {
                check(Mc264SlotTint.setTint(0, s, 0x1234_56FF), "set slot " + s);
            }
            check(Mc264SlotTint.activeMask() == ((1L << 41) - 1L), "all 41 bits set");
            Mc264SlotTint.clearSlot(0);
            check(Mc264SlotTint.activeMask() == 0L && Mc264SlotTint.totalEntryCount() == 0, "clearSlot drops all 41");

            // Global cap (4096 = 128 * 32), in-place update, clear at cap, and Mc264Wearables.reset().
            for (int m = 0; m < 128; m++) {
                for (int s = 0; s < 32; s++) {
                    check(Mc264SlotTint.setTint(m, s, 0x2244_66FF), "cap fill m=" + m + " s=" + s);
                }
            }
            check(Mc264SlotTint.totalEntryCount() == WearablesCodec.SLOT_TINT_MAX_GLOBAL, "global cap 4096 reached");
            check(!Mc264SlotTint.setTint(128, 0, 0x4466_88FF), "global cap rejects 4097th");
            check(Mc264SlotTint.setTint(0, 0, 0x3355_77FF), "in-place update succeeds at global cap");
            check(Mc264SlotTint.lookupPremulArgb(0) == 0xFF33_5577, "in-place update promoted");
            check(Mc264SlotTint.setTint(128, 0, WearablesCodec.SLOT_TINT_CLEAR), "clear succeeds at global cap");
            Mc264SlotTint.clearSlot(0);
            check(Mc264SlotTint.totalEntryCount() == WearablesCodec.SLOT_TINT_MAX_GLOBAL - 32, "clearSlot frees 32");
            check(Mc264SlotTint.setTint(128, 0, 0x4466_88FF), "insert succeeds after clearSlot");
            Mc264Wearables.reset();
            check(!Mc264SlotTint.hasAny() && Mc264SlotTint.totalEntryCount() == 0, "Mc264Wearables.reset clears slot tints");
        } finally {
            Mc264Wearables.reset();
        }
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers client/item clinits. */
    private static final class SlotTintRuntimeChecks {
        private static final class FakeWrappedSlot extends net.minecraft.world.inventory.Slot
            implements com.marrow.hostcore.SlotWrapperAccess {
            private final net.minecraft.world.inventory.Slot target;

            FakeWrappedSlot(net.minecraft.world.inventory.Slot target, int menuIdx) {
                super(target.container, menuIdx, 0, 0, target.getSection());
                this.target = target;
            }

            @Override
            public Object marrow$targetSlot() {
                return target;
            }
        }

        static void run() {
            // 1. Slot resolution: player inventory (0..40), wrapped Creative SlotWrapper, chest rejected, 41 rejected.
            net.minecraft.world.SimpleContainer playerInv = new net.minecraft.world.SimpleContainer(43);
            net.minecraft.world.SimpleContainer chestInv = new net.minecraft.world.SimpleContainer(27);
            net.minecraft.world.inventory.Slot.Section sec = net.minecraft.world.inventory.Slot.Section.INVENTORY;
            net.minecraft.world.inventory.Slot hotbar0 = new net.minecraft.world.inventory.Slot(playerInv, 0, 0, 0, sec);
            net.minecraft.world.inventory.Slot armorHead = new net.minecraft.world.inventory.Slot(playerInv, 39, 0, 0, sec);
            net.minecraft.world.inventory.Slot offhand = new net.minecraft.world.inventory.Slot(playerInv, 40, 0, 0, sec);
            net.minecraft.world.inventory.Slot bodyArmor = new net.minecraft.world.inventory.Slot(playerInv, 41, 0, 0, sec);
            net.minecraft.world.inventory.Slot chest0 = new net.minecraft.world.inventory.Slot(chestInv, 0, 0, 0, sec);
            // Creative survival-inventory tab wraps offhand (containerSlot 40) at menu index 45, hotbar 0 at 36, armor head at 5.
            FakeWrappedSlot wrappedOffhand = new FakeWrappedSlot(offhand, 45);
            FakeWrappedSlot wrappedHotbar0 = new FakeWrappedSlot(hotbar0, 36);
            FakeWrappedSlot wrappedHead = new FakeWrappedSlot(armorHead, 5);
            FakeWrappedSlot wrappedChest = new FakeWrappedSlot(chest0, 0);

            check(Mc264SlotTint.resolveLocalPlayerSlot(hotbar0, playerInv) == 0, "hotbar 0 resolves to 0");
            check(Mc264SlotTint.resolveLocalPlayerSlot(armorHead, playerInv) == 39, "armor head resolves to 39");
            check(Mc264SlotTint.resolveLocalPlayerSlot(offhand, playerInv) == 40, "offhand resolves to 40");
            check(Mc264SlotTint.resolveLocalPlayerSlot(bodyArmor, playerInv) == -1, "slot 41 rejected");
            check(Mc264SlotTint.resolveLocalPlayerSlot(chest0, playerInv) == -1, "chest slot rejected");
            check(Mc264SlotTint.resolveLocalPlayerSlot(wrappedOffhand, playerInv) == 40, "wrapped offhand (menu 45) -> 40");
            check(Mc264SlotTint.resolveLocalPlayerSlot(wrappedHotbar0, playerInv) == 0, "wrapped hotbar 0 (menu 36) -> 0");
            check(Mc264SlotTint.resolveLocalPlayerSlot(wrappedHead, playerInv) == 39, "wrapped head (menu 5) -> 39");
            check(Mc264SlotTint.resolveLocalPlayerSlot(wrappedChest, playerInv) == -1, "wrapped non-player slot rejected");

            // 2. Blit-time tinting for both regular item-atlas blits and oversized_in_gui PiP blits.
            Mc264HudPhases.onGuiRenderStateReset();
            try {
                java.util.List<net.minecraft.client.renderer.state.gui.BlitRenderState> recorded = new java.util.ArrayList<>();
                net.minecraft.client.renderer.state.gui.GuiRenderState grs =
                    new net.minecraft.client.renderer.state.gui.GuiRenderState() {
                        @Override
                        public void addBlitToCurrentLayer(net.minecraft.client.renderer.state.gui.BlitRenderState b) {
                            recorded.add(b);
                        }
                    };
                net.minecraft.client.renderer.item.TrackingItemStackRenderState sharedTrack =
                    new net.minecraft.client.renderer.item.TrackingItemStackRenderState();
                net.minecraft.client.renderer.state.gui.GuiItemRenderState tinted =
                    new net.minecraft.client.renderer.state.gui.GuiItemRenderState(
                        new org.joml.Matrix3x2f(), sharedTrack, 0, 0, null);
                net.minecraft.client.renderer.state.gui.GuiItemRenderState untinted =
                    new net.minecraft.client.renderer.state.gui.GuiItemRenderState(
                        new org.joml.Matrix3x2f(), sharedTrack, 20, 0, null);
                net.minecraft.client.renderer.state.gui.GuiItemRenderState oversized =
                    new net.minecraft.client.renderer.state.gui.GuiItemRenderState(
                        new org.joml.Matrix3x2f(), sharedTrack, 40, 0, null);

                int prev = Mc264HudPhases.swapPendingItemTintPremulArgb(0x8080_0000);
                try {
                    Mc264HudPhases.onGuiRenderStateAddItem(tinted);
                } finally {
                    Mc264HudPhases.swapPendingItemTintPremulArgb(prev);
                }
                Mc264HudPhases.onGuiRenderStateAddItem(untinted);
                prev = Mc264HudPhases.swapPendingItemTintPremulArgb(0x0000_0000);
                try {
                    Mc264HudPhases.onGuiRenderStateAddItem(oversized);
                } finally {
                    Mc264HudPhases.swapPendingItemTintPremulArgb(prev);
                }

                net.minecraft.client.renderer.state.gui.BlitRenderState baseBlit =
                    new net.minecraft.client.renderer.state.gui.BlitRenderState(
                        null, null, new org.joml.Matrix3x2f(), 0, 0, 16, 16, 0f, 1f, 0f, 1f, -1, null, null);
                Mc264HudPhases.onItemAtlasAddBlit(grs, baseBlit, tinted);
                Mc264HudPhases.onItemAtlasAddBlit(grs, baseBlit, untinted);
                net.minecraft.client.renderer.state.gui.pip.OversizedItemRenderState pipState =
                    new net.minecraft.client.renderer.state.gui.pip.OversizedItemRenderState(oversized, 0, 0, 32, 32);
                Mc264HudPhases.onPipAddBlit(grs, baseBlit, pipState);

                check(recorded.size() == 3, "3 blits recorded");
                check(recorded.get(0).color() == 0x8080_0000, "tinted atlas blit carries premul ARGB");
                check(recorded.get(1) == baseBlit && recorded.get(1).color() == -1,
                    "untinted copy sharing TrackingItemStackRenderState stays -1 without realloc");
                check(recorded.get(2).color() == 0, "oversized alpha-0 PiP blit carries color 0");
            } finally {
                Mc264HudPhases.onGuiRenderStateReset();
            }
        }
    }

    private static void testHeldItemTintTableAndRendering() {
        Mc264Wearables.reset();
        try {
            check(!Mc264HeldItemTint.hasAny(), "initially inactive");
            check(Mc264HeldItemTint.lookupTintArgb(42, WearablesCodec.HELD_ITEM_TINT_HAND_OFF) == -1, "inactive lookup returns -1");

            byte[] out = new byte[1];
            long e42 = (1L << 32) | 42L;

            // Validation: length, outCap, pad bytes, hand, null entity, gen=1 id=0, unknown gen, modSlot bounds.
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, new byte[19], 19, out, 1) == -1, "reject short req");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, new byte[21], 21, out, 1) == -1, "reject long req");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, e42, 0, 0x00FF_00FF), 20, out, 0) == -1, "reject 0 outCap");
            byte[] badPad = heldTintReq(0, e42, 0, 0x00FF_00FF);
            badPad[14] = 1;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, badPad, 20, out, 1) == 1 && out[0] == 0, "reject non-zero pad");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, e42, 2, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject hand 2");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, 0L, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject null entity");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, 1L << 32, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject gen=1 id=0");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, (2L << 32) | 42L, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject unresolved gen=2");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(-1, e42, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject negative slot");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(WearablesCodec.MAX_MOD_SLOTS, e42, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject slot >= MAX");

            // 0xRRGGBBAA -> 0xAARRGGBB and independent hands.
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(1, e42, 1, 0x1234_5678), 20, out, 1) == 1 && out[0] == 1, "set offhand");
            check(Mc264HeldItemTint.lookupTintArgb(42, 1) == 0x7812_3456, "RGBA 0x12345678 -> ARGB 0x78123456");
            check(Mc264HeldItemTint.lookupTintArgb(42, 0) == -1, "main hand unaffected");
            check(Mc264HeldItemTint.setTint(1, 42, 1, 0x1234_5678), "idempotent same-value update");
            check(Mc264HeldItemTint.totalEntryCount() == 1, "still 1 entry after idempotent update");

            // Negative entity IDs preserve distinct unsigned packed keys.
            check(Mc264HeldItemTint.setTint(1, -5, 0, 0xAA00_00FF), "set negative entity id");
            check(Mc264HeldItemTint.lookupTintArgb(-5, 0) == 0xFFAA_0000, "lookup negative entity id");
            check(Mc264HeldItemTint.setTint(1, -5, 0, 0), "clear negative entity id");

            // Multi-slot ownership: last writer wins; clearing slot 2 restores slot 1.
            check(Mc264HeldItemTint.setTint(2, 42, 1, 0xFF00_00FF), "slot 2 overrides");
            check(Mc264HeldItemTint.lookupTintArgb(42, 1) == 0xFFFF_0000, "slot 2 wins");
            check(Mc264HeldItemTint.setTint(2, 42, 1, WearablesCodec.HELD_ITEM_TINT_IDENTITY), "slot 2 clears via 0xFFFFFFFF");
            check(Mc264HeldItemTint.lookupTintArgb(42, 1) == 0x7812_3456, "slot 1 restored after slot 2 clear");

            // entity_attachments_clear(null) must NOT clear held-item tints; SYNC_OP_WEARABLES_CLEAR_SLOT MUST.
            byte[] clrAtt = new byte[12];
            ByteBuffer.wrap(clrAtt).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 1).putLong(4, 0L);
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_CLEAR, clrAtt, 12, out, 1) == 1 && out[0] == 1, "attachments_clear(null) ok");
            check(Mc264HeldItemTint.lookupTintArgb(42, 1) == 0x7812_3456, "attachments_clear preserves held-item tint");
            byte[] clrSlot = new byte[4];
            ByteBuffer.wrap(clrSlot).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 1);
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_WEARABLES_CLEAR_SLOT, clrSlot, 4, out, 1) == 1 && out[0] == 1, "wearables_clear_slot ok");
            check(!Mc264HeldItemTint.hasAny() && Mc264HeldItemTint.totalEntryCount() == 0, "wearables_clear_slot clears held-item tint");

            // onEntityRemoved and pruneMissing.
            check(Mc264HeldItemTint.setTint(1, 42, 0, 0x00FF_00FF), "set 42 main");
            check(Mc264HeldItemTint.setTint(1, 42, 1, 0x00FF_00FF), "set 42 off");
            check(Mc264HeldItemTint.setTint(2, 42, 1, 0xFF00_00FF), "set 42 off slot 2");
            check(Mc264HeldItemTint.setTint(1, 43, 0, 0x0000_FFFF), "set 43 main");
            Mc264HeldItemTint.onEntityRemoved(42);
            check(Mc264HeldItemTint.lookupTintArgb(42, 0) == -1 && Mc264HeldItemTint.lookupTintArgb(42, 1) == -1, "onEntityRemoved drops both hands");
            check(Mc264HeldItemTint.totalEntryCount() == 1 && Mc264HeldItemTint.lookupTintArgb(43, 0) == 0xFF00_00FF, "entity 43 retained");
            check(Mc264HeldItemTint.pruneMissing(id -> id == 43) == 0, "pruneMissing keeps alive");
            check(Mc264HeldItemTint.pruneMissing(id -> false) == 1, "pruneMissing drops dead");
            check(!Mc264HeldItemTint.hasAny() && Mc264HeldItemTint.totalEntryCount() == 0, "empty after prune");

            // Per-slot cap (512) and global cap (4096 = 8 * 512), plus in-place update & clear at cap.
            for (int slot = 0; slot < 8; slot++) {
                for (int k = 1; k <= WearablesCodec.HELD_ITEM_TINT_MAX_PER_SLOT; k++) {
                    check(Mc264HeldItemTint.setTint(slot, k, 0, 0x2244_66FF), "cap fill slot " + slot + " k " + k);
                }
                check(!Mc264HeldItemTint.setTint(slot, 9999, 0, 0x2244_66FF), "per-slot cap rejects 513th");
                check(Mc264HeldItemTint.setTint(slot, 1, 0, 0x3355_77FF), "in-place update succeeds at per-slot cap");
            }
            check(Mc264HeldItemTint.totalEntryCount() == WearablesCodec.HELD_ITEM_TINT_MAX_GLOBAL, "global cap 4096 reached");
            check(!Mc264HeldItemTint.setTint(8, 1, 0, 0x4466_88FF), "global cap rejects 4097th");
            check(Mc264HeldItemTint.setTint(8, 1, 0, WearablesCodec.HELD_ITEM_TINT_CLEAR), "clear succeeds at global cap");
            Mc264HeldItemTint.clearSlot(0);
            check(Mc264HeldItemTint.totalEntryCount() == WearablesCodec.HELD_ITEM_TINT_MAX_GLOBAL - 512, "clearSlot frees 512");
            check(Mc264HeldItemTint.setTint(8, 1, 0, 0x4466_88FF), "insert succeeds after clearSlot");
            Mc264Wearables.reset();
            check(!Mc264HeldItemTint.hasAny() && Mc264HeldItemTint.totalEntryCount() == 0, "Mc264Wearables.reset clears tints");

            // Scoped SubmitNodeCollector wrapper: models (shield + ordered banner patterns + modelPart),
            // items (untinted -1, tinted 0, out-of-range 5), custom geometry, and zero leak.
            RecordingCollector rec = new RecordingCollector();
            int greenArgb = 0xFF00_FF00;
            net.minecraft.client.renderer.SubmitNodeCollector wrapped = Mc264HeldItemTint.wrapCollector(rec, greenArgb);
            com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();

            // Shield-like base (color -1) + outlineColor preserved.
            wrapped.submitModel(null, null, ps, (net.minecraft.client.renderer.rendertype.RenderType) null, 15, 0, -1, null, 0xFFAA_BBCC);
            check(rec.modelColors.size() == 1 && rec.modelColors.get(0) == 0xFF00_FF00, "model base -1 multiplied by green");
            check(rec.modelOutlines.get(0) == 0xFFAA_BBCC, "model outlineColor preserved");
            check(rec.modelOrders.get(0) == 0, "model base order 0");

            // Ordered banner pattern layer (yellow 0xFFFFFF00 * green 0xFF00FF00 -> 0xFF00FF00; 0xFF8080FF * 0xFF00FF00 -> 0xFF008000).
            wrapped.order(2).submitModel(null, null, ps, (net.minecraft.client.renderer.rendertype.RenderType) null, 15, 0, 0xFF80_80FF, null, 0);
            check(rec.modelColors.size() == 2 && rec.modelColors.get(1) == 0xFF00_8000, "ordered banner pattern multiplied");
            check(rec.modelOrders.get(1) == 2, "ordered banner pattern keeps order 2");

            // submitModelPart default method routes through 9-arg submitModel.
            net.minecraft.client.model.geom.ModelPart emptyPart = new net.minecraft.client.model.geom.ModelPart(java.util.List.of(), java.util.Map.of());
            wrapped.submitModelPart(emptyPart, ps, null, 15, 0, null, 0xFFFF_8080, 0);
            check(rec.modelColors.size() == 3 && rec.modelColors.get(2) == 0xFF00_8000, "submitModelPart multiplied");

            // Custom geometry vertex consumer chaining + color multiplication.
            wrapped.submitCustomGeometry(ps, null, (pose, vc) -> {
                vc.addVertex(0f, 0f, 0f).setColor(255, 128, 255, 255);
                vc.addVertex(1f, 0f, 0f).setColor(0xFFFF_40FF);
                vc.addVertex(2f, 0f, 0f, 0xFFFF_20FF, 0f, 0f, 0, 0, 0f, 1f, 0f);
            });
            check(rec.vcColors.size() == 3
                && rec.vcColors.get(0) == 0xFF00_8000
                && rec.vcColors.get(1) == 0xFF00_4000
                && rec.vcColors.get(2) == 0xFF00_2000, "custom geometry vertex colors multiplied across chained calls");
        } finally {
            Mc264Wearables.reset();
        }
    }

    /**
     * Exercises {@code BakedQuad}/{@code ItemQuads} remapping and 1P/3P dispatch. Gated on the
     * full runtime classpath because {@code Direction}, {@code ItemDisplayContext}, and
     * {@code HumanoidArm} initialize {@code StringRepresentable} -> {@code ExtraCodecs} ->
     * {@code org.apache.commons.lang3.StringEscapeUtils}, which is absent from the compile-only CP.
     */
    private static void testHeldItemTintQuadsAndDispatch() {
        Mc264Wearables.reset();
        try {
            byte[] out = new byte[1];
            long e42 = (1L << 32) | 42L;
            long e43 = (1L << 32) | 43L;
            RecordingCollector rec = new RecordingCollector();
            int greenArgb = 0xFF00_FF00;
            net.minecraft.client.renderer.SubmitNodeCollector wrapped = Mc264HeldItemTint.wrapCollector(rec, greenArgb);
            com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();

            // Regular item quads: untinted (-1), tinted (0), out-of-range (5).
            net.minecraft.client.resources.model.geometry.BakedQuad qUntinted = dummyQuad(-1, null);
            net.minecraft.client.resources.model.geometry.BakedQuad qTinted = dummyQuad(0, null);
            net.minecraft.client.resources.model.geometry.BakedQuad qOor = dummyQuad(5, null);
            java.util.List<net.minecraft.client.resources.model.geometry.BakedQuad> srcList = java.util.List.of(qUntinted, qTinted, qOor);
            net.minecraft.client.resources.model.geometry.ItemQuads srcQuads =
                new net.minecraft.client.resources.model.geometry.ItemQuads(srcList, srcList, java.util.List.of());
            int[] origTints = new int[] { 0xFFFF_8040 };
            wrapped.submitItem(ps, net.minecraft.world.item.ItemDisplayContext.FIRST_PERSON_RIGHT_HAND,
                15, 0, 0xFF11_2233, origTints, srcQuads, net.minecraft.client.renderer.item.ItemStackRenderState.FoilType.NONE);
            check(origTints[0] == 0xFFFF_8040, "caller tintLayers not mutated");
            check(srcQuads.solid().get(0).materialInfo().tintIndex() == -1, "source ItemQuads not mutated");
            check(rec.lastItemTints.length == 2 && rec.lastItemTints[0] == 0xFF00_8000 && rec.lastItemTints[1] == 0xFF00_FF00,
                "item tintLayers multiplied + fallback appended");
            check(rec.lastItemQuads.solid().get(0).materialInfo().tintIndex() == 1, "untinted quad remapped to fallback 1");
            check(rec.lastItemQuads.solid().get(1).materialInfo().tintIndex() == 0, "tinted quad keeps index 0");
            check(rec.lastItemQuads.solid().get(2).materialInfo().tintIndex() == 1, "out-of-range quad remapped to fallback 1");
            check(rec.lastItemOutline == 0xFF11_2233, "item outlineColor preserved");
            net.minecraft.client.resources.model.geometry.ItemQuads cached = rec.lastItemQuads;
            check(Mc264HeldItemTint.remapQuads(srcQuads, 1, false) == cached, "remapped ItemQuads cached");
            check(Mc264HeldItemTint.quadCacheSize() == 1, "quad cache size 1");
            Mc264HeldItemTint.clearQuadCache();
            check(Mc264HeldItemTint.quadCacheSize() == 0, "clearQuadCache empties cache");

            // First-person and third-person (right-handed and left-handed) dispatch + zero leak + alpha=0 skip.
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, e42, 1, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 1, "tint 42 offhand green");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, e43, 0, 0xFF00_0000), 20, out, 1) == 1 && out[0] == 1, "tint 43 main alpha 0");
            net.minecraft.client.renderer.item.ItemStackRenderState isrs = new net.minecraft.client.renderer.item.ItemStackRenderState();
            net.minecraft.client.renderer.item.ItemStackRenderState.LayerRenderState layer = isrs.newLayer();
            layer.setQuads(srcQuads);

            net.minecraft.client.renderer.state.level.PlayerRenderState prs = new net.minecraft.client.renderer.state.level.PlayerRenderState();
            net.minecraft.client.renderer.entity.state.AvatarRenderState ars = new net.minecraft.client.renderer.entity.state.AvatarRenderState();
            ars.id = 42;
            prs.avatarRenderState = ars;

            rec.itemSubmits = 0;
            Mc264HeldItemTint.submitFirstPersonItem(isrs, ps, rec, 15, 0, 0, prs, net.minecraft.world.InteractionHand.OFF_HAND);
            check(rec.itemSubmits == 1 && rec.lastItemTints.length == 1 && rec.lastItemTints[0] == 0xFF00_FF00, "1P offhand tinted green");
            Mc264HeldItemTint.submitFirstPersonItem(isrs, ps, rec, 15, 0, 0, prs, net.minecraft.world.InteractionHand.MAIN_HAND);
            check(rec.itemSubmits == 2 && rec.lastItemTints.length == 0 && rec.lastItemQuads == srcQuads, "1P main hand untinted (no leak)");

            // Third person: left-handed entity (mainArm = LEFT -> RIGHT arm is OFF_HAND!).
            TaggedArmedState lefty = new TaggedArmedState(42);
            lefty.mainArm = net.minecraft.world.entity.HumanoidArm.LEFT;
            Mc264HeldItemTint.submitThirdPersonItem(isrs, ps, rec, 15, 0, 0, lefty, net.minecraft.world.entity.HumanoidArm.RIGHT);
            check(rec.itemSubmits == 3 && rec.lastItemTints.length == 1 && rec.lastItemTints[0] == 0xFF00_FF00, "3P left-handed RIGHT arm (offhand) tinted");
            Mc264HeldItemTint.submitThirdPersonItem(isrs, ps, rec, 15, 0, 0, lefty, net.minecraft.world.entity.HumanoidArm.LEFT);
            check(rec.itemSubmits == 4 && rec.lastItemTints.length == 0 && rec.lastItemQuads == srcQuads, "3P left-handed LEFT arm (main) untinted");

            // Third person: non-zero RGB with alpha 0 skips submit.
            TaggedArmedState hidden = new TaggedArmedState(43);
            hidden.mainArm = net.minecraft.world.entity.HumanoidArm.RIGHT;
            Mc264HeldItemTint.submitThirdPersonItem(isrs, ps, rec, 15, 0, 0, hidden, net.minecraft.world.entity.HumanoidArm.RIGHT);
            check(rec.itemSubmits == 4, "alpha 0 non-zero RGB skips submit");

            // Third person: different untinted entity does not inherit tint.
            TaggedArmedState plain = new TaggedArmedState(99);
            plain.mainArm = net.minecraft.world.entity.HumanoidArm.RIGHT;
            Mc264HeldItemTint.submitThirdPersonItem(isrs, ps, rec, 15, 0, 0, plain, net.minecraft.world.entity.HumanoidArm.LEFT);
            check(rec.itemSubmits == 5 && rec.lastItemTints.length == 0 && rec.lastItemQuads == srcQuads, "other entity untinted");
        } finally {
            Mc264Wearables.reset();
        }
    }

    private static void testHeldItemTintTranslucentSheets() {
        Mc264HeldItemTint.clearQuadCache();
        try {
            net.minecraft.client.renderer.rendertype.RenderType cut = net.minecraft.client.renderer.Sheets.cutoutItemSheet();
            net.minecraft.client.renderer.rendertype.RenderType trans = net.minecraft.client.renderer.Sheets.translucentItemSheet();
            check(Mc264HeldItemTint.toTranslucentItemRenderType(cut) == trans, "cutoutItemSheet -> translucentItemSheet");
            check(Mc264HeldItemTint.toTranslucentItemRenderType(net.minecraft.client.renderer.Sheets.cutoutBlockItemSheet())
                == net.minecraft.client.renderer.Sheets.translucentBlockItemSheet(), "cutoutBlockItemSheet -> translucentBlockItemSheet");
            check(Mc264HeldItemTint.toTranslucentItemRenderType(net.minecraft.client.renderer.Sheets.cutoutItemGlintSheet())
                == net.minecraft.client.renderer.Sheets.translucentItemGlintSheet(), "cutoutItemGlintSheet -> translucentItemGlintSheet");
            net.minecraft.client.resources.model.geometry.BakedQuad q = dummyQuad(-1, cut);
            net.minecraft.client.resources.model.geometry.ItemQuads src =
                net.minecraft.client.resources.model.geometry.ItemQuads.split(java.util.List.of(q));
            check(src.solid().size() == 1 && src.translucent().isEmpty(), "source cutout quad starts in solid");
            net.minecraft.client.resources.model.geometry.ItemQuads out = Mc264HeldItemTint.remapQuads(src, 0, true);
            check(out.solid().isEmpty() && out.translucent().size() == 1, "alpha<255 moves cutout quad to translucent");
            check(out.translucent().get(0).materialInfo().itemRenderType() == trans, "remapped quad uses translucentItemSheet");
            check(out.translucent().get(0).materialInfo().tintIndex() == 0, "remapped quad uses fallback tintIndex 0");

            // Translucent banner pattern layer moves off forced-solid bannerPattern onto entityTranslucent.
            RecordingCollector rec = new RecordingCollector();
            net.minecraft.client.renderer.SubmitNodeCollector wrapped = Mc264HeldItemTint.wrapCollector(rec, 0x8000_FF00);
            com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();
            net.minecraft.client.renderer.rendertype.RenderType bp =
                net.minecraft.client.renderer.rendertype.RenderTypes.bannerPattern(net.minecraft.client.renderer.Sheets.SHIELD_SHEET);
            wrapped.order(1).submitModel(null, null, ps, bp, 15, 0, 0xFFFF_FFFF, null, 0);
            check(rec.lastModelRenderType == net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucent(
                net.minecraft.client.renderer.Sheets.SHIELD_SHEET), "alpha<255 upgrades shield bannerPattern to entityTranslucent");
            check(rec.modelColors.get(0) == 0x8000_FF00, "alpha<255 multiplies bannerPattern alpha and RGB");
        } finally {
            Mc264HeldItemTint.clearQuadCache();
        }
        // #1491: bootstrapped Mc264EntityTextures.resolveBaseTexture + onAfterSubmitBody.
        try {
            var tBase = Mc264EntityTextures.resolveTextureLocation("mymod:entity/skeleton/mossy");
            var tMud = Mc264EntityTextures.resolveTextureLocation("mymod:entity/skeleton/mud");
            var tMist = Mc264EntityTextures.resolveTextureLocation("mymod:entity/skeleton/mist");
            var tEyes = Mc264EntityTextures.resolveTextureLocation("mymod:entity/skeleton/eyes");
            check(Mc264EntityTextures.setTexture(1, 303, tBase), "et rt: setTexture");
            TaggedArmedState st = new TaggedArmedState(303);
            st.lightCoords = 0x0050_0060;
            st.outlineColor = 0x1234;
            check(Mc264EntityTextures.resolveBaseTexture(null, st) == tBase, "et rt: resolveBaseTexture hits override");
            check(Mc264EntityTextures.setLayers(1, 303, new Mc264EntityTextures.LayerSpec[]{
                new Mc264EntityTextures.LayerSpec(tMud, 0xFFAA_BBCC, false),
                new Mc264EntityTextures.LayerSpec(tMist, 0x8011_2233, false),
                new Mc264EntityTextures.LayerSpec(tEyes, 0xFFFF_0000, true),
                new Mc264EntityTextures.LayerSpec(tMud, 0x00FF_FFFF, false),
            }), "et rt: setLayers");
            var dummyModel = new net.minecraft.client.model.EntityModel<net.minecraft.client.renderer.entity.state.LivingEntityRenderState>(
                new net.minecraft.client.model.geom.ModelPart(java.util.List.of(), java.util.Map.of())) {};
            RecordingCollector rec = new RecordingCollector();
            Mc264EntityTextures.onAfterSubmitBody(st, new com.mojang.blaze3d.vertex.PoseStack(), rec, dummyModel);
            check(rec.modelOrders.equals(java.util.List.of(1, 2, 3)), "et rt: orders 1,2,3 (alpha=0 skipped)");
            check(rec.modelRenderTypes.get(0) == net.minecraft.client.renderer.rendertype.RenderTypes.entityCutout(tMud), "et rt: opaque -> entityCutout");
            check(rec.modelRenderTypes.get(1) == net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucent(tMist), "et rt: alpha<255 -> entityTranslucent");
            check(rec.modelRenderTypes.get(2) == net.minecraft.client.renderer.rendertype.RenderTypes.eyes(tEyes), "et rt: glow -> eyes");
            check(rec.modelLights.get(0) == 0x0050_0060 && rec.modelLights.get(2) == 0x00F0_00F0, "et rt: glow fullbright");
            check(rec.modelOverlays.get(2) == net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, "et rt: glow NO_OVERLAY");
            // Fully invisible to player -> skipped; translucent to player -> entityTranslucent.
            st.isInvisible = true;
            st.isInvisibleToPlayer = true;
            RecordingCollector recInv = new RecordingCollector();
            Mc264EntityTextures.onAfterSubmitBody(st, new com.mojang.blaze3d.vertex.PoseStack(), recInv, dummyModel);
            check(recInv.modelOrders.isEmpty(), "et rt: invisible to player skipped");
            st.isInvisibleToPlayer = false;
            RecordingCollector recSpec = new RecordingCollector();
            Mc264EntityTextures.onAfterSubmitBody(st, new com.mojang.blaze3d.vertex.PoseStack(), recSpec, dummyModel);
            check(recSpec.modelRenderTypes.get(0) == net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucent(tMud), "et rt: spectator translucent");
        } finally {
            Mc264EntityTextures.reset();
        }
        // #1497: bootstrapped isSupportedHeldItem + wrapCollector for ShieldModel, TridentModel, and non-supported models.
        check(Mc264HeldItemTint.isSupportedHeldItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHIELD)), "htex rt: shield supported");
        check(Mc264HeldItemTint.isSupportedHeldItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.TRIDENT)), "htex rt: trident supported");
        check(!Mc264HeldItemTint.isSupportedHeldItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_SWORD)), "htex rt: sword rejected");
        check(!Mc264HeldItemTint.isSupportedHeldItem(net.minecraft.world.item.ItemStack.EMPTY), "htex rt: empty rejected");
        var ovId = net.minecraft.resources.Identifier.fromNamespaceAndPath("marrow", "held_canvas_0");
        var shieldModel = new net.minecraft.client.model.object.equipment.ShieldModel(
            net.minecraft.client.model.object.equipment.ShieldModel.createLayer().bakeRoot());
        var tridentModel = new net.minecraft.client.model.object.projectile.TridentModel(
            net.minecraft.client.model.object.projectile.TridentModel.createLayer().bakeRoot());
        var otherModel = new net.minecraft.client.model.EntityModel<net.minecraft.client.renderer.entity.state.LivingEntityRenderState>(
            new net.minecraft.client.model.geom.ModelPart(java.util.List.of(), java.util.Map.of())) {};
        var ps = new com.mojang.blaze3d.vertex.PoseStack();
        RecordingCollector recTex = new RecordingCollector();
        var wrappedTex = Mc264HeldItemTint.wrapCollector(recTex, 0xFFFF_0000, ovId);
        wrappedTex.submitModel(shieldModel, net.minecraft.util.Unit.INSTANCE, ps, 15, 0, -1,
            net.minecraft.client.renderer.Sheets.SHIELD_BASE_NO_PATTERN, null, 0);
        wrappedTex.order(1).submitModel(shieldModel, net.minecraft.util.Unit.INSTANCE, ps,
            net.minecraft.client.renderer.rendertype.RenderTypes.bannerPattern(net.minecraft.client.renderer.Sheets.SHIELD_SHEET),
            15, 0, -1, null, 0);
        wrappedTex.order(2).submitModel(shieldModel, net.minecraft.util.Unit.INSTANCE, ps,
            net.minecraft.client.renderer.rendertype.RenderTypes.patternedShieldGlint(),
            15, 0, -1, null, 0);
        wrappedTex.submitModel(tridentModel, net.minecraft.util.Unit.INSTANCE, ps,
            net.minecraft.client.renderer.rendertype.RenderTypes.entitySolidGlint(net.minecraft.client.model.object.projectile.TridentModel.TEXTURE),
            15, 0, 0);
        var origRt = net.minecraft.client.renderer.rendertype.RenderTypes.entityCutout(
            net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "textures/entity/pig/pig.png"));
        wrappedTex.submitModel(otherModel, new TaggedArmedState(1), ps, origRt, 15, 0, -1, null, 0);
        check(recTex.modelRenderTypes.size() == 4, "htex rt: 4 submits (banner pattern suppressed)");
        check(recTex.modelRenderTypes.get(0) == net.minecraft.client.renderer.rendertype.RenderTypes.entityCutout(ovId), "htex rt: shield -> entityCutout(ovId)");
        check(recTex.modelColors.get(0) == 0xFFFF_0000, "htex rt: shield tinted red");
        check(recTex.modelRenderTypes.get(1) == net.minecraft.client.renderer.rendertype.RenderTypes.patternedShieldGlint(), "htex rt: patterned glint kept");
        check(recTex.modelRenderTypes.get(2) == net.minecraft.client.renderer.rendertype.RenderTypes.entitySolidGlint(ovId), "htex rt: trident glint -> entitySolidGlint(ovId)");
        check(recTex.modelRenderTypes.get(3) == origRt, "htex rt: other model untouched");
    }

    private static byte[] fpOffsetReq(int slot, int hand, float px, float py, float pz, float rx, float ry, float rz, float scale) {
        return java.nio.ByteBuffer.allocate(WearablesCodec.FIRST_PERSON_ITEM_OFFSET_REQ_BYTES)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(slot).put((byte) hand).put((byte) 0).put((byte) 0).put((byte) 0)
            .putFloat(px).putFloat(py).putFloat(pz)
            .putFloat(rx).putFloat(ry).putFloat(rz)
            .putFloat(scale)
            .array();
    }

    private static void testFirstPersonItemOffset() {
        Mc264HeldItemTint.resetFirstPersonOffsets();
        try {
            check(!Mc264HeldItemTint.hasAnyFirstPersonOffset(), "fp initially inactive");
            check(Mc264HeldItemTint.lookupFirstPersonOffset(0) == null, "fp main null");
            byte[] out = new byte[1];
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ITEM_OFFSET, new byte[35], 35, out, 1) == -1, "fp reject short");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ITEM_OFFSET, new byte[37], 37, out, 1) == -1, "fp reject long");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ITEM_OFFSET, fpOffsetReq(0, 0, 0, 0, 0, 0, 0, 0, 1), 36, out, 0) == -1, "fp reject 0 outCap");
            byte[] badPad = fpOffsetReq(0, 0, 0, 0, 0, 0, 0, 0, 1);
            badPad[6] = 1;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ITEM_OFFSET, badPad, 36, out, 1) == 1 && out[0] == 0, "fp reject pad");
            check(!Mc264HeldItemTint.setFirstPersonOffset(0, 2, 0, 0, 0, 0, 0, 0, 1), "fp reject hand 2");
            check(!Mc264HeldItemTint.setFirstPersonOffset(0, 0, 16.1f, 0, 0, 0, 0, 0, 1), "fp reject pos > 16");
            check(!Mc264HeldItemTint.setFirstPersonOffset(0, 0, Float.NaN, 0, 0, 0, 0, 0, 1), "fp reject NaN");
            check(!Mc264HeldItemTint.setFirstPersonOffset(0, 0, 0, 0, 0, -64.1f, 0, 0, 1), "fp reject rot < -64");
            check(!Mc264HeldItemTint.setFirstPersonOffset(0, 0, 0, 0, 0, 0, 0, 0, 0f), "fp reject scale 0");
            check(!Mc264HeldItemTint.setFirstPersonOffset(0, 0, 0, 0, 0, 0, 0, 0, 16.1f), "fp reject scale > 16");

            // Set + last-writer-wins + identity clear restores prior slot.
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ITEM_OFFSET,
                fpOffsetReq(1, 1, 0f, -0.3f, -0.0f, 0.25f, 0f, 0f, 0.7f), 36, out, 1) == 1 && out[0] == 1, "fp s1 set");
            check(Mc264HeldItemTint.hasAnyFirstPersonOffset() && !Mc264HeldItemTint.hasAny(), "fp active, tint inactive");
            check(Float.floatToRawIntBits(Mc264HeldItemTint.lookupFirstPersonOffset(1).pz()) == 0, "fp -0.0 folded");
            check(Mc264HeldItemTint.setFirstPersonOffset(2, 1, 0f, -0.5f, 0f, 0f, 0f, 0f, 0.5f), "fp s2 set");
            check(Mc264HeldItemTint.lookupFirstPersonOffset(1).scale() == 0.5f, "fp s2 wins");
            check(Mc264HeldItemTint.setFirstPersonOffset(2, 1, 0f, 0f, 0f, 0f, 0f, 0f, 1f), "fp s2 identity clear");
            check(Mc264HeldItemTint.lookupFirstPersonOffset(1).scale() == 0.7f, "fp s1 restored");

            // .Init-safe: survives Mc264Wearables.reset() (world swap / doWorldLoad), cleared by slot clear & resetFirstPersonOffsets.
            Mc264Wearables.reset();
            check(Mc264HeldItemTint.hasAnyFirstPersonOffset() && Mc264HeldItemTint.lookupFirstPersonOffset(1).scale() == 0.7f, "fp survives world reset");

            // PoseStack push/pop balance and transform application (including exception safety).
            var ps = new com.mojang.blaze3d.vertex.PoseStack();
            var before = new org.joml.Matrix4f(ps.last().pose());
            if (Mc264PillarHPr2Test.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null) {
                var isrs = new net.minecraft.client.renderer.item.ItemStackRenderState();
                Mc264HeldItemTint.submitFirstPersonItem(isrs, ps, new RecordingCollector(), 15, 0, 0, null, net.minecraft.world.InteractionHand.OFF_HAND);
                check(ps.last().pose().equals(before, 1e-6f), "fp PoseStack balanced after submit");
                var boom = new net.minecraft.client.renderer.item.ItemStackRenderState() {
                    @Override public void submit(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.SubmitNodeCollector c, int l, int o, int oc) {
                        throw new IllegalStateException("boom");
                    }
                };
                boolean threw = false;
                try {
                    Mc264HeldItemTint.submitFirstPersonItem(boom, ps, new RecordingCollector(), 15, 0, 0, null, net.minecraft.world.InteractionHand.OFF_HAND);
                } catch (IllegalStateException expected) {
                    threw = true;
                }
                check(threw && ps.last().pose().equals(before, 1e-6f), "fp PoseStack balanced on exception");
            }
            ps.pushPose();
            Mc264HeldItemTint.applyFirstPersonOffset(ps, new Mc264HeldItemTint.FirstPersonOffset(1f, -2f, 3f, 0f, 0f, 0f, 0.5f));
            check(Math.abs(ps.last().pose().m30() - 1f) < 1e-6f && Math.abs(ps.last().pose().m31() + 2f) < 1e-6f
                && Math.abs(ps.last().pose().m32() - 3f) < 1e-6f && Math.abs(ps.last().pose().m00() - 0.5f) < 1e-6f, "fp matrix translate+scale");
            ps.popPose();

            Mc264ClientParticles.clearSlot(1);
            check(!Mc264HeldItemTint.hasAnyFirstPersonOffset(), "fp cleared by slot clear 403");
            check(Mc264HeldItemTint.setFirstPersonOffset(3, 0, 0.1f, 0f, 0f, 0f, 0f, 0f, 1f), "fp s3 main");
            Mc264Wearables.clearSlot(3);
            check(!Mc264HeldItemTint.hasAnyFirstPersonOffset(), "fp cleared by wearables clearSlot 303");
            check(Mc264HeldItemTint.setFirstPersonOffset(3, 0, 0.1f, 0f, 0f, 0f, 0f, 0f, 1f), "fp s3 again");
            Mc264HeldItemTint.resetFirstPersonOffsets();
            check(!Mc264HeldItemTint.hasAnyFirstPersonOffset(), "fp cleared by resetFirstPersonOffsets");
        } finally {
            Mc264HeldItemTint.resetFirstPersonOffsets();
        }
    }
    private static void testFirstPersonArmOffset() {
        Mc264HeldItemTint.resetFirstPersonOffsets();
        try {
            check(!Mc264HeldItemTint.hasAnyFirstPersonArmOffset(), "fpa initially inactive");
            check(Mc264HeldItemTint.lookupFirstPersonArmOffset(0) == null, "fpa main null");
            byte[] out = new byte[1];
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ARM_OFFSET, new byte[35], 35, out, 1) == -1, "fpa reject short");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ARM_OFFSET, new byte[37], 37, out, 1) == -1, "fpa reject long");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ARM_OFFSET, fpOffsetReq(0, 0, 0, 0, 0, 0, 0, 0, 1), 36, out, 0) == -1, "fpa reject 0 outCap");
            byte[] badPad = fpOffsetReq(0, 0, 0.1f, 0, 0, 0, 0, 0, 1);
            badPad[6] = 1;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ARM_OFFSET, badPad, 36, out, 1) == 1 && out[0] == 0, "fpa reject pad");
            check(!Mc264HeldItemTint.setFirstPersonArmOffset(0, 2, 0, 0, 0, 0, 0, 0, 1), "fpa reject hand 2");
            check(!Mc264HeldItemTint.setFirstPersonArmOffset(0, 0, 16.1f, 0, 0, 0, 0, 0, 1), "fpa reject pos > 16");
            check(!Mc264HeldItemTint.setFirstPersonArmOffset(0, 0, Float.NaN, 0, 0, 0, 0, 0, 1), "fpa reject NaN");
            check(!Mc264HeldItemTint.setFirstPersonArmOffset(0, 0, 0, 0, 0, -64.1f, 0, 0, 1), "fpa reject rot < -64");
            check(!Mc264HeldItemTint.setFirstPersonArmOffset(0, 0, 0, 0, 0, 0, 0, 0, 0f), "fpa reject scale 0");
            check(!Mc264HeldItemTint.setFirstPersonArmOffset(0, 0, 0, 0, 0, 0, 0, 0, 16.1f), "fpa reject scale > 16");
            // Set via sync call; independent from item offset.
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_FIRST_PERSON_ARM_OFFSET,
                fpOffsetReq(1, 0, -0.0f, -0.25f, 0.1f, 0.0f, 0.5f, 0.0f, 0.7f), 36, out, 1) == 1 && out[0] == 1, "fpa s1 main");
            check(Mc264HeldItemTint.hasAnyFirstPersonArmOffset(), "fpa active");
            check(!Mc264HeldItemTint.hasAnyFirstPersonOffset(), "fpa independent from item offset");
            var m1 = Mc264HeldItemTint.lookupFirstPersonArmOffset(0);
            check(m1 != null && Float.floatToRawIntBits(m1.px()) == 0 && m1.py() == -0.25f && m1.scale() == 0.7f, "fpa s1 values");
            // Last-writer-wins across slots; identity restores slot 1.
            check(Mc264HeldItemTint.setFirstPersonArmOffset(2, 0, 0.2f, 0f, 0f, 0f, 0f, 0f, 0.5f), "fpa s2 main");
            check(Mc264HeldItemTint.lookupFirstPersonArmOffset(0).scale() == 0.5f, "fpa s2 wins");
            check(Mc264HeldItemTint.setFirstPersonArmOffset(2, 0, 0f, 0f, 0f, 0f, 0f, 0f, 1f), "fpa s2 identity clear");
            check(Mc264HeldItemTint.lookupFirstPersonArmOffset(0).scale() == 0.7f, "fpa s1 restored");
            // HumanoidArm -> hand mapping for right- and left-handed players.
            try {
                var R = net.minecraft.world.entity.HumanoidArm.RIGHT;
                var L = net.minecraft.world.entity.HumanoidArm.LEFT;
                check(Mc264HeldItemTint.handIndexForArm(R, R) == 0 && Mc264HeldItemTint.handIndexForArm(L, R) == 1, "fpa right-handed");
                check(Mc264HeldItemTint.handIndexForArm(L, L) == 0 && Mc264HeldItemTint.handIndexForArm(R, L) == 1, "fpa left-handed");
                check(Mc264HeldItemTint.handIndexForArm(R, null) == 0 && Mc264HeldItemTint.handIndexForArm(L, null) == 1, "fpa null mainArm");
            } catch (NoClassDefFoundError | ExceptionInInitializerError e) {
                System.out.println("[Mc264PillarHPr2Test] SKIP HumanoidArm (compile-only CP): " + e);
            }
            // Survives world reset(); cleared by 403, 303, and resetFirstPersonOffsets.
            Mc264HeldItemTint.reset();
            check(Mc264HeldItemTint.hasAnyFirstPersonArmOffset(), "fpa survives world reset");
            Mc264ClientParticles.clearSlot(1);
            check(!Mc264HeldItemTint.hasAnyFirstPersonArmOffset(), "fpa cleared by slot clear 403");
            check(Mc264HeldItemTint.setFirstPersonArmOffset(3, 1, 0.1f, 0f, 0f, 0f, 0f, 0f, 0.8f), "fpa s3 off");
            Mc264Wearables.clearSlot(3);
            check(!Mc264HeldItemTint.hasAnyFirstPersonArmOffset(), "fpa cleared by wearables clearSlot 303");
            check(Mc264HeldItemTint.setFirstPersonArmOffset(3, 0, 0.1f, 0f, 0f, 0f, 0f, 0f, 0.8f), "fpa s3 again");
            Mc264HeldItemTint.resetFirstPersonOffsets();
            check(!Mc264HeldItemTint.hasAnyFirstPersonArmOffset(), "fpa cleared by resetFirstPersonOffsets");
        } finally {
            Mc264HeldItemTint.resetFirstPersonOffsets();
        }
    }
    private static void testHeldItemTextureTableAndLifecycle() {
        Mc264HeldItemTint.reset();
        try {
            check(!Mc264HeldItemTint.hasAnyTexture(), "htex initially inactive");
            check(Mc264HeldItemTint.lookupTextureId(42, 1) == 0, "htex inactive lookup 0");
            byte[] out = new byte[1];
            long e42 = (1L << 32) | 42L;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET, new byte[19], 19, out, 1) == -1, "htex reject short");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET, new byte[21], 21, out, 1) == -1, "htex reject long");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET, heldTintReq(0, e42, 0, 5), 20, out, 0) == -1, "htex reject 0 outCap");
            byte[] badPad = heldTintReq(0, e42, 0, 5);
            badPad[13] = 1;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET, badPad, 20, out, 1) == 1 && out[0] == 0, "htex reject pad");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET, heldTintReq(0, e42, 2, 5), 20, out, 1) == 1 && out[0] == 0, "htex reject hand 2");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET, heldTintReq(0, 0L, 0, 5), 20, out, 1) == 1 && out[0] == 0, "htex reject null eid");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET, heldTintReq(0, e42, 0, 0x1000_0000), 20, out, 1) == 1 && out[0] == 0, "htex reject out-of-range texId");

            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET, heldTintReq(1, e42, 1, 10), 20, out, 1) == 1 && out[0] == 1, "htex s1 set");
            check(Mc264HeldItemTint.hasAnyTexture() && !Mc264HeldItemTint.hasAny(), "htex does not set tint hasAny");
            check(Mc264HeldItemTint.lookupTextureId(42, 1) == 10 && Mc264HeldItemTint.lookupTextureId(42, 0) == 0, "htex s1 offhand only");
            check(Mc264HeldItemTint.setTexture(2, 42, 1, 20), "htex s2 override");
            check(Mc264HeldItemTint.lookupTextureId(42, 1) == 20, "htex s2 wins");
            Mc264HeldItemTint.onTextureDestroyed(20);
            check(Mc264HeldItemTint.lookupTextureId(42, 1) == 10, "htex destroy 20 restores s1");
            check(Mc264HeldItemTint.totalTextureEntryCount() == 1, "htex count 1");

            check(Mc264HeldItemTint.setTexture(2, 43, 0, 30), "htex s2 43");
            Mc264ClientParticles.clearSlot(1);
            check(Mc264HeldItemTint.lookupTextureId(42, 1) == 0, "htex cleared by slot clear 403");
            check(Mc264HeldItemTint.lookupTextureId(43, 0) == 30, "htex s2 kept");
            Mc264HeldItemTint.onEntityRemoved(43);
            check(!Mc264HeldItemTint.hasAnyTexture() && Mc264HeldItemTint.totalTextureEntryCount() == 0, "htex pruned onEntityRemoved");

            for (int sl = 0; sl < 8; sl++) {
                for (int k = 1; k <= 512; k++) {
                    check(Mc264HeldItemTint.setTexture(sl, k, 0, 100 + sl), "htex fill");
                }
                check(!Mc264HeldItemTint.setTexture(sl, 9999, 0, 100 + sl), "htex per-slot cap");
                check(Mc264HeldItemTint.setTexture(sl, 1, 0, 200 + sl), "htex in-place at cap");
            }
            check(Mc264HeldItemTint.totalTextureEntryCount() == WearablesCodec.HELD_ITEM_TEXTURE_MAX_GLOBAL, "htex global 4096");
            check(!Mc264HeldItemTint.setTexture(8, 1, 0, 999), "htex global cap");
            check(Mc264HeldItemTint.setTexture(8, 1, 0, 0), "htex clear at global cap");
            Mc264Wearables.clearSlot(0);
            check(Mc264HeldItemTint.totalTextureEntryCount() == 4096 - 512, "htex wearables clearSlot frees 512");
            Mc264Wearables.reset();
            check(!Mc264HeldItemTint.hasAnyTexture() && Mc264HeldItemTint.totalTextureEntryCount() == 0, "htex reset clears all");
        } finally {
            Mc264HeldItemTint.reset();
        }
    }
    private static net.minecraft.client.resources.model.geometry.BakedQuad dummyQuad(
        int tintIndex, net.minecraft.client.renderer.rendertype.RenderType rt
    ) {
        org.joml.Vector3f v = new org.joml.Vector3f();
        net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo mi =
            new net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo(
                null, null, rt, rt, rt, tintIndex, null, 0);
        return new net.minecraft.client.resources.model.geometry.BakedQuad(
            v, v, v, v, 0L, 0L, 0L, 0L, net.minecraft.core.Direction.NORTH, mi);
    }

    private static final class TaggedArmedState extends net.minecraft.client.renderer.entity.state.ArmedEntityRenderState
        implements com.marrow.hostcore.EntityRenderStateAccess {
        private int eid;
        TaggedArmedState(int eid) { this.eid = eid; }
        @Override public int marrow$entityId() { return eid; }
        @Override public void marrow$setEntityId(int id) { this.eid = id; }
    }

    private static final class RecordingCollector implements net.minecraft.client.renderer.SubmitNodeCollector {
        private final RecordingCollector root;
        private final int order;
        final java.util.List<Integer> modelColors;
        final java.util.List<Integer> modelOutlines;
        final java.util.List<Integer> modelOrders;
        final java.util.List<Integer> modelLights;
        final java.util.List<Integer> modelOverlays;
        final java.util.List<net.minecraft.client.renderer.rendertype.RenderType> modelRenderTypes;
        final java.util.List<Integer> vcColors;
        net.minecraft.client.renderer.rendertype.RenderType lastModelRenderType;
        int[] lastItemTints;
        net.minecraft.client.resources.model.geometry.ItemQuads lastItemQuads;
        int lastItemOutline;
        int itemSubmits;

        RecordingCollector() {
            this.root = this;
            this.order = 0;
            this.modelColors = new java.util.ArrayList<>();
            this.modelOutlines = new java.util.ArrayList<>();
            this.modelOrders = new java.util.ArrayList<>();
            this.modelLights = new java.util.ArrayList<>();
            this.modelOverlays = new java.util.ArrayList<>();
            this.modelRenderTypes = new java.util.ArrayList<>();
            this.vcColors = new java.util.ArrayList<>();
        }

        private RecordingCollector(RecordingCollector root, int order) {
            this.root = root;
            this.order = order;
            this.modelColors = root.modelColors;
            this.modelOutlines = root.modelOutlines;
            this.modelOrders = root.modelOrders;
            this.modelLights = root.modelLights;
            this.modelOverlays = root.modelOverlays;
            this.modelRenderTypes = root.modelRenderTypes;
            this.vcColors = root.vcColors;
        }

        @Override public net.minecraft.client.renderer.OrderedSubmitNodeCollector order(int o) { return new RecordingCollector(root, o); }
        @Override public void submitShadow(com.mojang.blaze3d.vertex.PoseStack p, float r, java.util.List<net.minecraft.client.renderer.entity.state.EntityRenderState.ShadowPiece> s) {}
        @Override public void submitNameTag(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.world.phys.Vec3 v, int y, net.minecraft.network.chat.Component c, boolean b, int l, net.minecraft.client.renderer.state.level.CameraRenderState cam) {}
        @Override public void submitText(com.mojang.blaze3d.vertex.PoseStack p, float x, float y, net.minecraft.util.FormattedCharSequence t, boolean s, net.minecraft.client.gui.Font.DisplayMode m, int l, int c, int bg, int o) {}
        @Override public void submitTextBackground(com.mojang.blaze3d.vertex.PoseStack p, float x0, float y0, float x1, float y1, int c, net.minecraft.client.gui.Font.DisplayMode m, int l) {}
        @Override public void submitFlame(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.entity.state.EntityRenderState s, org.joml.Quaternionf q) {}
        @Override public void submitLeash(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.entity.state.EntityRenderState.LeashState s) {}
        @Override public <S> void submitModel(net.minecraft.client.model.Model<? super S> m, S s, com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.rendertype.RenderType rt, int l, int ov, int color, net.minecraft.client.renderer.texture.UvMapping uv, int outline) {
            root.modelColors.add(color);
            root.modelOutlines.add(outline);
            root.modelOrders.add(order);
            root.modelLights.add(l);
            root.modelOverlays.add(ov);
            root.modelRenderTypes.add(rt);
            root.lastModelRenderType = rt;
        }
        @Override public <S> void submitCrumblingOverlay(net.minecraft.client.model.Model<? super S> m, S s, com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.rendertype.RenderType rt, int l, int ov, int c, net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay co) {}
        @Override public void submitMovingBlock(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.block.MovingBlockRenderState s, int l) {}
        @Override public void submitBlockModel(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.rendertype.RenderType rt, java.util.List<net.minecraft.client.renderer.block.dispatch.BlockStateModelPart> parts, int[] t, int l, int ov, int o) {}
        @Override public void submitBreakingBlockModel(com.mojang.blaze3d.vertex.PoseStack p, java.util.List<net.minecraft.client.renderer.block.dispatch.BlockStateModelPart> parts, int prog, boolean f) {}
        @Override public void submitShapeOutline(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.world.phys.shapes.VoxelShape sh, net.minecraft.client.renderer.rendertype.RenderType rt, int c, float w, boolean f) {}
        @Override public void submitItem(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.world.item.ItemDisplayContext ctx, int l, int ov, int outline, int[] tints, net.minecraft.client.resources.model.geometry.ItemQuads quads, net.minecraft.client.renderer.item.ItemStackRenderState.FoilType foil) {
            root.lastItemTints = tints;
            root.lastItemQuads = quads;
            root.lastItemOutline = outline;
            root.itemSubmits++;
        }
        @Override public void submitCustomGeometry(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.rendertype.RenderType rt, net.minecraft.client.renderer.SubmitNodeCollector.CustomGeometryRenderer r) {
            r.render(p.last(), new com.mojang.blaze3d.vertex.VertexConsumer() {
                @Override public com.mojang.blaze3d.vertex.VertexConsumer addVertex(float x, float y, float z) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setColor(int cr, int cg, int cb, int ca) {
                    root.vcColors.add(((ca & 0xFF) << 24) | ((cr & 0xFF) << 16) | ((cg & 0xFF) << 8) | (cb & 0xFF));
                    return this;
                }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setColor(int argb) { root.vcColors.add(argb); return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv(float u, float v) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv1(int u, int v) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv2(int u, int v) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv3(float u, float v) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setNormal(float x, float y, float z) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setLineWidth(float w) { return this; }
            });
        }
        @Override public void submitQuadParticleGroup(net.minecraft.client.renderer.state.level.QuadParticleRenderState s) {}
        @Override public void submitGizmoPrimitives(net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives.Group g, net.minecraft.client.renderer.state.level.CameraRenderState c, boolean f) {}
    }
}