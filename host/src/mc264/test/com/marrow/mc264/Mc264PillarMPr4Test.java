package com.marrow.mc264;

import com.marrow.hostcore.BlockBaseAssets;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongToIntFunction;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Unit checks for Pillar M PR 4 ({@code .ItemPickup}, {@code .AnvilEval},
 * {@code EFF_FLAG_PREVENT_TELEPORT}, {@code BLOCK_BASE_SKULL}/{@code WALL_SKULL},
 * {@code MSKL}/{@code MSMT}, HUD suppress bits {@code 5..7}, and potion/use-state codecs).
 */
public final class Mc264PillarMPr4Test {
    private static int checks;

    private Mc264PillarMPr4Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarMPr4Test] FAIL: " + msg);
    }

    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarMPr4Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static byte[] anvilReq(long ih, int meta, int count, int xp, int mat) {
        byte[] b = new byte[CombatEntityCodec.ANVIL_SET_RESULT_REQ_BYTES];
        Mc264PickupAnvil.putLe64(b, 0, ih);
        Mc264PickupAnvil.putLe32(b, 8, meta);
        Mc264PickupAnvil.putLe32(b, 12, count);
        Mc264PickupAnvil.putLe32(b, 16, xp);
        Mc264PickupAnvil.putLe32(b, 20, mat);
        return b;
    }

    public static void main(String[] args) throws Exception {
        // 1. Constants & disjoint sync-op range.
        check(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP == 13, "EXT_HOOK_ID_ITEM_PICKUP");
        check(HostCoreRuntime.EXT_HOOK_ID_ANVIL_EVAL == 14, "EXT_HOOK_ID_ANVIL_EVAL");
        check(HostCoreRuntime.ITEM_PICKUP_MAGIC == 0x3150_494D, "MIP1 magic");
        check(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN == 20, "EXT_HOOK_ID_ITEM_PICKUP_TAKEN");
        check(HostCoreRuntime.EXT_HOOK_ID_CLIENT_ITEM_PICKUP == 21, "EXT_HOOK_ID_CLIENT_ITEM_PICKUP");
        check(HostCoreRuntime.ITEM_PICKUP_TAKEN_MAGIC == 0x3154_504D, "MPT1 magic");
        check(HostCoreRuntime.ITEM_PICKUP_TAKEN_BYTES == 48, "MPT1 bytes");
        check(HostCoreRuntime.ITEM_PICKUP_TAKEN_FLAG_LOCAL_PLAYER == 1, "MPT1 local flag");
        check(!Mc264PickupAnvil.handleItemEntityInventoryAdd(null, null, null, null, null), "i1290: null inv");
        check(!Mc264PickupAnvil.onArrowPickup(null, null, null, null), "i1408: null arrow inv");
        check(HostCoreRuntime.itemPickupConsumed(7L | HostCoreRuntime.ITEM_PICKUP_CANCELLED_BIT) == 7
            && HostCoreRuntime.itemPickupCancelled(7L | HostCoreRuntime.ITEM_PICKUP_CANCELLED_BIT)
            && !HostCoreRuntime.itemPickupCancelled(7L), "i1408: packed result helpers");
        Mc264ClientParticles.onClientTakeItemEntity(null, null);
        Mc264ClientParticles.dispatchClientTakeItemEntity(null, null, 0, null);
        check(HostCoreRuntime.ANVIL_EVAL_MAGIC == 0x3156_414D, "MAV1 magic");
        check(CombatEntityCodec.SYNC_OP_ANVIL_SET_RESULT == 507, "sync 507");
        check(CombatEntityCodec.SYNC_OP_LOCAL_PLAYER_USE_STATE == 508, "sync 508");
        check(CombatEntityCodec.SYNC_OP_POTION_LIST == 509, "sync 509");
        check(CombatEntityCodec.SYNC_OP_POTION_ID == 510, "sync 510");
        check(CombatEntityCodec.isCombatEntitySyncOp(510), "510 in range");
        check(McntDefs.EFF_FLAG_PREVENT_TELEPORT == 2, "EFF_FLAG_PREVENT_TELEPORT");
        check(McntDefs.BLOCK_BASE_SKULL == 16 && McntDefs.BLOCK_BASE_WALL_SKULL == 17, "skull base ids");
        check(McntExtDir.ITEM_BASE_SMITHING_TEMPLATE == 4 && McntExtDir.ITEM_BASE_MAX == 6, "ITEM_BASE_SMITHING_TEMPLATE");
        check(McntExtDir.MSKL_MAGIC == 0x4C4B_534D && McntExtDir.STRIDE_SKULL_DEF == 40, "MSKL");
        check(McntExtDir.MSMT_MAGIC == 0x544D_534D && McntExtDir.STRIDE_SMITHING_TMPL == 56, "MSMT");

        // 2. HUD suppress bits 5..7.
        check(HudPhaseCodec.SUPPRESS_CROSSHAIR == (1 << 5), "SUPPRESS_CROSSHAIR");
        check(HudPhaseCodec.SUPPRESS_HOTBAR == (1 << 6), "SUPPRESS_HOTBAR");
        check(HudPhaseCodec.SUPPRESS_ALL_VANILLA == (1 << 7), "SUPPRESS_ALL_VANILLA");
        check((HudPhaseCodec.SUPPRESS_VALID_MASK & 0xFF) == 0xFF, "SUPPRESS_VALID_MASK keeps bits 0..7");
        check(HudPhaseCodec.SUPPRESS_VALID_MASK == 0x7FFFFF, "SUPPRESS_VALID_MASK == 0x7FFFFF");

        // 3. UTF-8 truncation never splits a multi-byte sequence.
        byte[] u = "ab\u00E9cd".getBytes(StandardCharsets.UTF_8);
        check(HostCoreRuntime.truncateUtf8Len(u, 3) == 2, "truncate before 2-byte char");
        check(HostCoreRuntime.truncateUtf8Len(u, 4) == 4, "truncate after 2-byte char");
        check(HostCoreRuntime.truncateUtf8Len(u, 128) == u.length, "no truncate when short");

        // 4. Anvil set-result fails closed outside active dispatch and on bad args.
        byte[] req = new byte[24];
        byte[] out = new byte[1];
        Mc264PickupAnvil.putLe64(req, 0, 0x1234L);
        Mc264PickupAnvil.putLe32(req, 12, 1);
        Mc264PickupAnvil.putLe32(req, 16, 2);
        Mc264PickupAnvil.putLe32(req, 20, 1);
        check(Mc264PickupAnvil.syncAnvilSetResult(req, 24, out, 1) == 1 && out[0] == 0,
            "anvil_set_result rejected outside dispatch");
        check(Mc264PickupAnvil.syncAnvilSetResult(req, 20, out, 1) == -1,
            "anvil_set_result rejects short req");
        Mc264PickupAnvil.putLe32(req, 16, -1);
        check(Mc264PickupAnvil.syncAnvilSetResult(req, 24, out, 1) == 1 && out[0] == 0,
            "anvil_set_result rejects negative xp");

        // 5. SmithingTemplateItem icon CSV parser (empty needs no Identifier.<clinit>; non-empty needs netty-codec).
        check(Mc264ItemProps.parseIconCsv("").isEmpty(), "parseIconCsv empty");
        check(Mc264ItemProps.parseIconCsv(null).isEmpty(), "parseIconCsv null");
        boolean hasNettyCodec = false;
        try {
            Class.forName("io.netty.handler.codec.DecoderException");
            hasNettyCodec = true;
        } catch (ClassNotFoundException ignored) {
            // compile-only MARROW_MC264_CP
        }
        if (hasNettyCodec) {
            List<Identifier> icons = Mc264ItemProps.parseIconCsv(
                "minecraft:container/slot/chestplate, , minecraft:container/slot/ingot, BAD!!ID");
            check(icons.size() == 2, "parseIconCsv keeps 2 valid ids");
            check(icons.get(0).toString().equals("minecraft:container/slot/chestplate"), "icon 0");
            check(icons.get(1).toString().equals("minecraft:container/slot/ingot"), "icon 1");
        }

        // 6. BlockBaseAssets synthesizes skull blockstate + 3D minecraft:head item def + skulls tag.
        McntDefs.BlockDef sk = new McntDefs.BlockDef(
            0, "sw:enderman_head", Xxh64.hash("sw:enderman_head"), 1.0f, 1.0f, 0, 0, 0,
            0, 0, 0, 0, 0, 0,
            new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SKULL, 0, "", 0));
        Map<String, String> assets = BlockBaseAssets.synthesizeClientAssets(sk, Set.of());
        check(assets.containsKey("blockstates/enderman_head.json"), "skull blockstate");
        check(assets.get("items/enderman_head.json").contains("\"kind\":\"sw:enderman_head\""), "skull 3D item def");
        check(BlockBaseAssets.isSynthesizedTagPath("tags/item/skulls.json"), "SYNTH_TAG_PATHS skulls");
        Map<String, String> tags = BlockBaseAssets.synthesizeDefaultTags(List.of(sk), Set.of("sw:enderman_head"));
        check(tags.containsKey("tags/item/skulls.json") && tags.get("tags/item/skulls.json").contains("sw:enderman_head"),
            "skull default item tag");

        // 7. Side targeting of new hooks.
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_ARROW, true), "server targets AbstractArrow");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ENDERMAN, true), "server targets Enderman");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SHULKER, true), "server targets Shulker");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_THROWN_ENDERPEARL, true), "server targets ThrownEnderpearl");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TELEPORT_RANDOMLY_EFFECT, true), "server targets TeleportRandomlyConsumeEffect");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ENDERMAN, true).size() == 1, "Enderman has 1 teleport hook");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SHULKER, true).size() == 2, "Shulker has 2 teleport hooks");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_THROWN_ENDERPEARL, true).size() == 1, "ThrownEnderpearl has 1 hook");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_TELEPORT_RANDOMLY_EFFECT, true).size() == 2, "TeleportRandomlyConsumeEffect has 2 hooks");
        check(!Mc264PlayerOps.shouldPreventEndermanTeleport(null, 1.0, 64.0, 1.0), "null enderman not cancelled");
        check(!Mc264PlayerOps.shouldCancelEntityTeleport(null, 0, 1.0, 64.0, 1.0), "null entity not cancelled");
        check(!Mc264PlayerOps.shouldPreventEnderPearlHit(null), "null pearl not cancelled");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SKULL_BLOCK_RENDERER, true), "server skips SkullBlockRenderer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SKULL_BLOCK_RENDERER, false), "client targets SkullBlockRenderer");

        // 8. Client-only use-state rejects malformed/NaN request without touching Minecraft.getInstance().
        byte[] usIn = new byte[4];
        byte[] usOut = new byte[20];
        Mc264PickupAnvil.putLe32(usIn, 0, Float.floatToRawIntBits(Float.NaN));
        check(Mc264EntityTraitsClient.syncLocalPlayerUseState(usIn, 4, usOut, 20) == -1, "use_state rejects NaN");
        check(Mc264EntityTraitsClient.syncLocalPlayerUseState(usIn, 3, usOut, 20) == -1, "use_state rejects short");

        // 9. Issue #901: syncAnvilSetResult canonical veto, malformed-tuple rejection, and precedence.
        testAnvilEvalVetoSyncOp();

        // 10. Issue #1320: bytecode contract for subscriber-gated refreshActingPlayer before pickup hooks.
        testIssue1320PickupRefreshBytecode();

        // 11. Issue #1321: bytecode contract for CriteriaTriggers.INVENTORY_CHANGED on consumed pickups.
        testIssue1321InventoryChangedBytecode();

        // 12. Issue #1322: bytecode contract and guards for .InventoryAdd.
        testIssue1322InventoryAddBytecode();

        // 13. Issue #1382: SYNC_OP_ANVIL_ADJUST bounds, merge, precedence, and AnvilMenu/AnvilScreen helpers.
        testIssue1382AnvilAdjust();

        // 14. Issue #1597: SYNC_OP_GRINDSTONE_SET_RESULT wire validation and lifecycle guards.
        testIssue1597GrindstoneSyncOp();

        // 15. Issue #1831: SYNC_OP_CRIT_SET wire validation, commit/rollback, and lifecycle guards.
        testIssue1831PlayerCritSyncOp();

        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            System.out.println("[Mc264PillarMPr4Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarMPr4Test] PASS (" + checks + " checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static byte[] critSetReq(boolean critical, float factor) {
        byte[] b = new byte[CombatEntityCodec.CRIT_SET_REQ_BYTES];
        b[0] = (byte) (critical ? 1 : 0);
        Mc264PickupAnvil.putLe32(b, 4, Float.floatToRawIntBits(factor));
        return b;
    }

    private static void testIssue1831PlayerCritSyncOp() {
        check(CombatEntityCodec.SYNC_OP_CRIT_SET == 558, "i1831: sync op 558");
        check(CombatEntityCodec.CRIT_SET_REQ_BYTES == 8, "i1831: req 8 B");
        check(CombatEntityCodec.isValidCritFactor(-1.0f), "i1831: -1 keep valid");
        check(CombatEntityCodec.isValidCritFactor(0.0f), "i1831: 0 valid");
        check(CombatEntityCodec.isValidCritFactor(16.0f), "i1831: 16 valid");
        check(!CombatEntityCodec.isValidCritFactor(Float.NaN), "i1831: NaN invalid");
        check(!CombatEntityCodec.isValidCritFactor(Float.POSITIVE_INFINITY), "i1831: +Inf invalid");
        check(!CombatEntityCodec.isValidCritFactor(-0.5f), "i1831: -0.5 invalid");
        check(!CombatEntityCodec.isValidCritFactor(16.01f), "i1831: 16.01 invalid");

        byte[] out = new byte[1];
        byte[] req = critSetReq(true, 2.5f);
        // Outside scope: rejected cleanly without throwing.
        check(Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_CRIT_SET, req, 8, out, 1) == 1
            && out[0] == 0, "i1831: rejected outside scope");
        check(Mc264EntityTraits.syncCritSet(req, 7, out, 1) == -1, "i1831: short req");
        check(Mc264EntityTraits.syncCritSet(req, 8, out, 0) == -1, "i1831: short out");
        byte[] badPad = critSetReq(true, 2.0f);
        badPad[2] = 1;
        check(Mc264EntityTraits.syncCritSet(badPad, 8, out, 1) == -1, "i1831: nonzero pad");
        check(!Mc264EntityTraits.onPlayerCrit(null, null, 5.0f, 1.0f, false), "i1831: null player false");
        check(Mc264EntityTraits.onPlayerCrit(null, null, 5.0f, 1.0f, true), "i1831: null player true");

        // Inside scope: commit, invalid does not wipe, -1 keeps prior, rollback restores committed.
        boolean res = Mc264EntityTraits.runWithCritScope(false, () -> {
            check(Mc264EntityTraits.syncCritSet(critSetReq(true, 2.5f), 8, out, 1) == 1 && out[0] == 1, "i1831: set 2.5");
            check(Mc264EntityTraits.syncCritSet(critSetReq(false, Float.NaN), 8, out, 1) == 1 && out[0] == 0, "i1831: NaN rejected");
            check(Mc264EntityTraits.syncCritSet(critSetReq(false, 17.0f), 8, out, 1) == 1 && out[0] == 0, "i1831: >16 rejected");
            check(Mc264EntityTraits.syncCritSet(new byte[] { CombatEntityCodec.CRIT_SET_COMMIT }, 1, out, 1) == 1 && out[0] == 1, "i1831: commit");
            // Trapping second slot stages false/0.0 then rolls back.
            check(Mc264EntityTraits.syncCritSet(critSetReq(false, 0.0f), 8, out, 1) == 1 && out[0] == 1, "i1831: stage trap");
            check(Mc264EntityTraits.syncCritSet(new byte[] { CombatEntityCodec.CRIT_SET_ROLLBACK }, 1, out, 1) == 1 && out[0] == 1, "i1831: rollback");
            // Third slot keeps factor with -1.0.
            check(Mc264EntityTraits.syncCritSet(critSetReq(true, -1.0f), 8, out, 1) == 1 && out[0] == 1, "i1831: keep -1");
            check(Mc264EntityTraits.syncCritSet(new byte[] { CombatEntityCodec.CRIT_SET_COMMIT }, 1, out, 1) == 1 && out[0] == 1, "i1831: commit 3");
        });
        check(res, "i1831: forced crit true");
        check(Mc264EntityTraits.scaleCriticalFactor(1.5f, null) == 2.5f, "i1831: consumes 2.5f");
        check(Mc264EntityTraits.scaleCriticalFactor(1.5f, null) == 1.5f, "i1831: consumed once");

        // Suppressing a vanilla crit leaves no pending factor.
        boolean sup = Mc264EntityTraits.runWithCritScope(true, () -> {
            Mc264EntityTraits.syncCritSet(critSetReq(false, 3.0f), 8, out, 1);
        });
        check(!sup, "i1831: suppressed crit false");
        check(Mc264EntityTraits.scaleCriticalFactor(1.5f, null) == 1.5f, "i1831: no pending factor when false");

        // Exception inside dispatch clears active scope and pending factor.
        boolean threw = false;
        try {
            Mc264EntityTraits.runWithCritScope(false, () -> {
                Mc264EntityTraits.syncCritSet(critSetReq(true, 4.0f), 8, out, 1);
                throw new IllegalStateException("boom");
            });
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "i1831: exception propagated");
        check(Mc264EntityTraits.syncCritSet(req, 8, out, 1) == 1 && out[0] == 0, "i1831: scope cleared after throw");
        check(Mc264EntityTraits.scaleCriticalFactor(1.5f, null) == 1.5f, "i1831: pending cleared after throw");

        // clearPendingCrit and resetCritState clear staged factor.
        Mc264EntityTraits.runWithCritScope(false, () -> Mc264EntityTraits.syncCritSet(critSetReq(true, 5.0f), 8, out, 1));
        Mc264EntityTraits.clearPendingCrit();
        check(Mc264EntityTraits.scaleCriticalFactor(1.5f, null) == 1.5f, "i1831: clearPendingCrit");
        Mc264EntityTraits.runWithCritScope(false, () -> Mc264EntityTraits.syncCritSet(critSetReq(true, 5.0f), 8, out, 1));
        Mc264EntityTraits.resetCritState();
        check(Mc264EntityTraits.scaleCriticalFactor(1.5f, null) == 1.5f, "i1831: resetCritState");
    }

    private static byte[] grindstoneReq(
        long rh, int rm, int rc, int xp,
        long th, int tm, int tc,
        long bh, int bm, int bc
    ) {
        byte[] b = new byte[CombatEntityCodec.GRINDSTONE_SET_RESULT_REQ_BYTES];
        Mc264PickupAnvil.putLe64(b, 0, rh);
        Mc264PickupAnvil.putLe32(b, 8, rm);
        Mc264PickupAnvil.putLe32(b, 12, rc);
        Mc264PickupAnvil.putLe32(b, 16, xp);
        Mc264PickupAnvil.putLe64(b, 20, th);
        Mc264PickupAnvil.putLe32(b, 28, tm);
        Mc264PickupAnvil.putLe32(b, 32, tc);
        Mc264PickupAnvil.putLe64(b, 36, bh);
        Mc264PickupAnvil.putLe32(b, 44, bm);
        Mc264PickupAnvil.putLe32(b, 48, bc);
        return b;
    }

    private static void testIssue1597GrindstoneSyncOp() {
        check(HostCoreRuntime.EXT_HOOK_ID_GRINDSTONE_EVAL == 36, "i1597: ext hook id 36");
        check(CombatEntityCodec.SYNC_OP_GRINDSTONE_SET_RESULT == 548, "i1597: sync 548");
        byte[] out = new byte[1];
        byte[] valid = grindstoneReq(0x1111L, 0, 1, -1, 0x2222L, 0, 1, 0L, 0, 0);
        // Outside active dispatch -> 0; bad lengths/control byte -> -1.
        check(Mc264PickupAnvil.syncGrindstoneSetResult(valid, 52, out, 1) == 1 && out[0] == 0,
            "i1597: rejected outside dispatch");
        check(Mc264PickupAnvil.syncGrindstoneSetResult(valid, 51, out, 1) == -1, "i1597: short req");
        check(Mc264PickupAnvil.syncGrindstoneSetResult(valid, 53, out, 1) == -1, "i1597: long req");
        check(Mc264PickupAnvil.syncGrindstoneSetResult(valid, 52, out, 0) == -1, "i1597: small out");
        check(Mc264PickupAnvil.syncGrindstoneSetResult(new byte[] { 9 }, 1, out, 1) == -1, "i1597: bad ctrl");
        check(Mc264PickupAnvil.syncGrindstoneSetResult(new byte[] { 1 }, 1, out, 1) == 1 && out[0] == 0,
            "i1597: commit outside dispatch returns 0");
        check(Mc264PickupAnvil.syncGrindstoneSetResult(new byte[] { 2 }, 1, out, 1) == 1 && out[0] == 0,
            "i1597: rollback outside dispatch returns 0");
        // Out-of-range xp and malformed stacks return 0.
        check(Mc264PickupAnvil.syncGrindstoneSetResult(grindstoneReq(0x11L, 0, 1, -2, 0L, 0, 0, 0L, 0, 0), 52, out, 1) == 1 && out[0] == 0,
            "i1597: xp -2 rejected");
        check(Mc264PickupAnvil.syncGrindstoneSetResult(grindstoneReq(0x11L, 0, 1, 1_000_001, 0L, 0, 0, 0L, 0, 0), 52, out, 1) == 1 && out[0] == 0,
            "i1597: xp > max rejected");
        check(Mc264PickupAnvil.syncGrindstoneSetResult(grindstoneReq(0x11L, 0, 100, 0, 0L, 0, 0, 0L, 0, 0), 52, out, 1) == 1 && out[0] == 0,
            "i1597: count 100 rejected");
        check(Mc264PickupAnvil.syncGrindstoneSetResult(grindstoneReq(0L, 0, 0, -1, 0L, 0, 0, 0L, 0, 0), 52, out, 1) == 1 && out[0] == 0,
            "i1597: non-canonical empty veto rejected");
        // Routed via Mc264EntityCombat (null server -> outside dispatch returns 0).
        check(Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_GRINDSTONE_SET_RESULT, valid, 52, out, 1) == 1 && out[0] == 0,
            "i1597: routed through Mc264EntityCombat");
        // Null guards.
        check(!Mc264PickupAnvil.applyGrindstoneEvalResult(null, null, null, null), "i1597: apply null");
        check(!Mc264PickupAnvil.onGrindstoneTake(null, null, null, null, null), "i1597: take null");
        Mc264PickupAnvil.onGrindstoneRemoved(null);
        Mc264PickupAnvil.reset();
    }

    private static void testAnvilEvalVetoSyncOp() throws Exception {
        byte[] out = new byte[1];
        byte[] vetoReq = anvilReq(0L, ComponentInternBridge.META_ID_EMPTY, 0, 0, 0);
        check(Mc264PickupAnvil.syncAnvilSetResult(vetoReq, 24, out, 1) == 1 && out[0] == 0,
            "i901: veto rejected outside active dispatch");
        check(Mc264PickupAnvil.applyAnvilEvalResult(null, null, null, null) == -1,
            "i901: applyAnvilEvalResult null returns -1");
        check(Mc264PickupAnvil.applyAnvilEvalResult(null, HostCoreRuntime.AnvilEvalResult.VETO, null, null) == -1,
            "i901: applyAnvilEvalResult null slots returns -1");

        Path tmp = Files.createTempDirectory("marrow-pm4-anvil-");
        try {
            StubAnvilBackend be = new StubAnvilBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i901: stub runtime init");
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.syncHooksMask();

                // Malformed empty/zero-count/invalid-meta/non-zero-cost/over-99 tuples are rejected.
                byte[][] bad = {
                    anvilReq(0L, 0, 1, 0, 0),
                    anvilReq(0x1234L, 0, 0, 0, 0),
                    anvilReq(0L, 5, 0, 0, 0),
                    anvilReq(0L, ComponentInternBridge.META_ID_INVALID, 0, 0, 0),
                    anvilReq(0L, 0, 0, 1, 0),
                    anvilReq(0L, 0, 0, 0, 1),
                    anvilReq(0L, 0, 0, -1, 0),
                    anvilReq(0L, 0, 0, 0, -1),
                    anvilReq(0x1234L, 0, 100, 0, 0),
                    anvilReq(0x1234L, ComponentInternBridge.META_ID_INVALID, 1, 0, 0),
                };
                be.onDispatch = hb -> {
                    for (int i = 0; i < bad.length; i++) {
                        out[0] = 1;
                        check(Mc264PickupAnvil.syncAnvilSetResult(bad[i], 24, out, 1) == 1 && out[0] == 0,
                            "i901: bad tuple rejected #" + i);
                    }
                    return 0;
                };
                check(rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "") == null,
                    "i901: rejected tuples pass to vanilla");

                // Custom override via sync op.
                byte[] ovReq = anvilReq(0x1234L, 0, 1, 3, 2);
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: override accepted");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalResult ov =
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(ov != null && !ov.isVeto() && ov.itemHash() == 0x1234L && ov.xpCost() == 3 && ov.materialCost() == 2,
                    "i901: override result preserved");

                // Canonical empty veto via sync op.
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(vetoReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: canonical veto accepted");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalResult v1 =
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(v1 != null && v1.isVeto(), "i901: canonical veto returned");

                // Multi-mod precedence: veto then override -> veto; override then veto -> veto; override + cancel -> veto.
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(vetoReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: veto first");
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: override second");
                    return 0;
                };
                check(HostCoreRuntime.AnvilEvalResult.VETO.equals(
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "")),
                    "i901: veto beats later override");

                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: override first");
                    check(Mc264PickupAnvil.syncAnvilSetResult(vetoReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: veto second");
                    return 0;
                };
                check(HostCoreRuntime.AnvilEvalResult.VETO.equals(
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "")),
                    "i901: veto beats earlier override");

                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: override before cancel");
                    return HostAbi.OUT_CANCEL_EVENT;
                };
                check(HostCoreRuntime.AnvilEvalResult.VETO.equals(
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "")),
                    "i901: OUT_CANCEL_EVENT beats sync override");
            } finally {
                rt.shutdown();
            }
        } finally {
            deleteDir(tmp);
        }
    }

    private static byte[] anvilAdjustReq(int limit, int renameCost) {
        byte[] b = new byte[CombatEntityCodec.ANVIL_ADJUST_REQ_BYTES];
        java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0, limit).putInt(4, renameCost);
        return b;
    }

    private static void testIssue1382AnvilAdjust() throws Exception {
        check(CombatEntityCodec.SYNC_OP_ANVIL_ADJUST == 535, "i1382: sync 535");
        check(CombatEntityCodec.ANVIL_ADJUST_REQ_BYTES == 8, "i1382: req 8 B");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ANVIL_ADJUST), "i1382: 535 in range");
        check(CombatEntityCodec.isValidAnvilAdjust(-1, -1), "i1382: valid (-1,-1)");
        check(CombatEntityCodec.isValidAnvilAdjust(0, 0), "i1382: valid (0,0)");
        check(CombatEntityCodec.isValidAnvilAdjust(1_000_000, 1_000_000), "i1382: valid max");
        check(!CombatEntityCodec.isValidAnvilAdjust(-2, 0), "i1382: reject limit -2");
        check(!CombatEntityCodec.isValidAnvilAdjust(0, -2), "i1382: reject rename -2");
        check(!CombatEntityCodec.isValidAnvilAdjust(1_000_001, 0), "i1382: reject limit > max");
        check(!CombatEntityCodec.isValidAnvilAdjust(0, 1_000_001), "i1382: reject rename > max");

        byte[] out = new byte[1];
        byte[] okReq = anvilAdjustReq(0, 1);
        check(Mc264PickupAnvil.syncAnvilAdjust(null, 8, out, 1) == -1, "i1382: null in");
        check(Mc264PickupAnvil.syncAnvilAdjust(okReq, 7, out, 1) == -1, "i1382: short inLen");
        check(Mc264PickupAnvil.syncAnvilAdjust(new byte[9], 9, out, 1) == -1, "i1382: long inLen");
        check(Mc264PickupAnvil.syncAnvilAdjust(new byte[4], 8, out, 1) == -1, "i1382: short in array");
        check(Mc264PickupAnvil.syncAnvilAdjust(okReq, 8, null, 1) == -1, "i1382: null out");
        check(Mc264PickupAnvil.syncAnvilAdjust(okReq, 8, out, 0) == -1, "i1382: zero outCap");
        check(Mc264PickupAnvil.syncAnvilAdjust(okReq, 8, new byte[0], 1) == -1, "i1382: empty out");
        // Outside active .AnvilEval -> false (also via Mc264EntityCombat).
        out[0] = 9;
        check(Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ANVIL_ADJUST, okReq, 8, out, 1) == 1
            && out[0] == 0, "i1382: rejected outside active dispatch");

        // effectiveLimit and PENDING_ANVIL_ADJUST helpers.
        check(Mc264PickupAnvil.activeAnvilLimit() == 40, "i1382: default limit 40");
        Mc264PickupAnvil.setPendingAnvilAdjustForTest(new HostCoreRuntime.AnvilAdjust(-1, -1));
        check(Mc264PickupAnvil.activeAnvilLimit() == 40, "i1382: -1 keeps 40");
        Mc264PickupAnvil.setPendingAnvilAdjustForTest(new HostCoreRuntime.AnvilAdjust(0, -1));
        check(Mc264PickupAnvil.activeAnvilLimit() == Integer.MAX_VALUE, "i1382: 0 -> MAX_VALUE");
        Mc264PickupAnvil.setPendingAnvilAdjustForTest(new HostCoreRuntime.AnvilAdjust(120, 1));
        check(Mc264PickupAnvil.activeAnvilLimit() == 120, "i1382: custom limit 120");
        Mc264PickupAnvil.clearActiveAnvilAdjust();
        check(Mc264PickupAnvil.activeAnvilLimit() == 40, "i1382: cleared back to 40");

        // shouldShowAnvilCost null/creative guards (slot-2 item cases tested in BootstrapRunner).
        check(Mc264PickupAnvil.shouldShowAnvilCost(true, null), "i1382: creative always shows cost");
        check(!Mc264PickupAnvil.shouldShowAnvilCost(false, null), "i1382: survival null menu keeps Too Expensive");

        // Active .AnvilEval dispatch: merge, bounds, and anvil_set_result / cancel precedence.
        Path tmp = Files.createTempDirectory("marrow-pm4-adj-");
        try {
            StubAnvilBackend be = new StubAnvilBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i1382: stub runtime init");
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.syncHooksMask();

                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilAdjust(anvilAdjustReq(-2, 1), 8, out, 1) == 1 && out[0] == 0, "i1382: bad -2");
                    check(Mc264PickupAnvil.syncAnvilAdjust(anvilAdjustReq(0, 1_000_001), 8, out, 1) == 1 && out[0] == 0, "i1382: bad >max");
                    check(Mc264PickupAnvil.syncAnvilAdjust(anvilAdjustReq(0, -1), 8, out, 1) == 1 && out[0] == 1, "i1382: set limit 0");
                    check(Mc264PickupAnvil.syncAnvilAdjust(anvilAdjustReq(-1, 1), 8, out, 1) == 1 && out[0] == 1, "i1382: merge rename 1");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalOutcome oc1 =
                    rt.dispatchAnvilEvalOutcome(1, 1L, 0, 0xAAAL, 0, 1, 0L, 0, 0, "Excalibur");
                check(oc1 != null && oc1.result() == null && oc1.adjust() != null
                    && oc1.adjust().limit() == 0 && oc1.adjust().renameCost() == 1,
                    "i1382: merged outcome (0, 1)");
                check(Mc264PickupAnvil.syncAnvilAdjust(okReq, 8, out, 1) == 1 && out[0] == 0,
                    "i1382: ThreadLocal cleared after dispatch");

                // anvil_set_result already called -> anvil_adjust returns false and result wins.
                byte[] ovReq = anvilReq(0x1234L, 0, 1, 3, 2);
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1, "i1382: set_result first");
                    check(Mc264PickupAnvil.syncAnvilAdjust(okReq, 8, out, 1) == 1 && out[0] == 0, "i1382: adjust rejected after set_result");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalOutcome oc2 =
                    rt.dispatchAnvilEvalOutcome(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(oc2 != null && oc2.result() != null && oc2.result().itemHash() == 0x1234L && oc2.adjust() == null,
                    "i1382: earlier set_result wins");

                // anvil_adjust called first, then anvil_set_result -> set_result wins.
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilAdjust(okReq, 8, out, 1) == 1 && out[0] == 1, "i1382: adjust first");
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1, "i1382: set_result second");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalOutcome oc3 =
                    rt.dispatchAnvilEvalOutcome(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(oc3 != null && oc3.result() != null && oc3.result().itemHash() == 0x1234L && oc3.adjust() == null,
                    "i1382: later set_result wins");

                // OUT_CANCEL_EVENT beats anvil_adjust.
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilAdjust(okReq, 8, out, 1) == 1 && out[0] == 1, "i1382: adjust before cancel");
                    return HostAbi.OUT_CANCEL_EVENT;
                };
                HostCoreRuntime.AnvilEvalOutcome oc4 =
                    rt.dispatchAnvilEvalOutcome(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(oc4 != null && HostCoreRuntime.AnvilEvalResult.VETO.equals(oc4.result()) && oc4.adjust() == null,
                    "i1382: cancel beats adjust");

                // --- #1751: anvil_adjust_wear validation, merge, precedence, and rollAnvilBreak ---
                byte[] wReq = new byte[8];
                check(com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(-1.0f, -1), "i1751: keep valid");
                check(com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(0.0f, 0), "i1751: 0,0 valid");
                check(com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(1.0f, Integer.MAX_VALUE), "i1751: 1,MAX valid");
                check(!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(-0.5f, -1), "i1751: -0.5 invalid");
                check(!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(-2.0f, -1), "i1751: -2 invalid");
                check(!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(1.01f, -1), "i1751: >1 invalid");
                check(!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(Float.NaN, -1), "i1751: NaN invalid");
                check(!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(Float.POSITIVE_INFINITY, -1), "i1751: Inf invalid");
                check(!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(0.0f, -2), "i1751: prior -2 invalid");
                check(Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ANVIL_ADJUST_WEAR, wReq, 7, out, 1) == com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG, "i1751: short req");
                check(Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ANVIL_ADJUST_WEAR, wReq, 8, out, 0) == com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL, "i1751: small out");
                check(Mc264PickupAnvil.syncAnvilAdjustWear(anvilAdjustReq(Float.floatToRawIntBits(0.0f), 0), 8, out, 1) == 1 && out[0] == 0, "i1751: rejected outside AnvilEval");
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilAdjustWear(anvilAdjustReq(Float.floatToRawIntBits(-0.5f), 0), 8, out, 1) == 1 && out[0] == 0, "i1751: bad -0.5");
                    check(Mc264PickupAnvil.syncAnvilAdjustWear(anvilAdjustReq(Float.floatToRawIntBits(0.0f), -2), 8, out, 1) == 1 && out[0] == 0, "i1751: bad prior -2");
                    check(Mc264PickupAnvil.syncAnvilAdjustWear(anvilAdjustReq(Float.floatToRawIntBits(0.0f), -1), 8, out, 1) == 1 && out[0] == 1, "i1751: set chance 0");
                    check(Mc264PickupAnvil.syncAnvilAdjustWear(anvilAdjustReq(Float.floatToRawIntBits(-1.0f), 3), 8, out, 1) == 1 && out[0] == 1, "i1751: merge prior 3");
                    check(Mc264PickupAnvil.syncAnvilAdjustWear(anvilAdjustReq(Float.floatToRawIntBits(0.5f), -1), 8, out, 1) == 1 && out[0] == 1, "i1751: override chance 0.5");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalOutcome oc5 =
                    rt.dispatchAnvilEvalOutcome(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(oc5 != null && oc5.result() == null && oc5.wear() != null
                    && oc5.wear().breakChance() == 0.5f && oc5.wear().priorWork() == 3, "i1751: merged wear (0.5, 3)");
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1, "i1751: set_result first");
                    check(Mc264PickupAnvil.syncAnvilAdjustWear(anvilAdjustReq(Float.floatToRawIntBits(0.0f), 0), 8, out, 1) == 1 && out[0] == 0, "i1751: wear rejected after set_result");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalOutcome oc6 =
                    rt.dispatchAnvilEvalOutcome(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(oc6 != null && oc6.result() != null && oc6.wear() == null, "i1751: set_result beats wear");
                net.minecraft.util.RandomSource rng = net.minecraft.util.RandomSource.create(1751L);
                Mc264PickupAnvil.setActiveTakeBreakChanceForTest(Float.valueOf(0.0f));
                check(Mc264PickupAnvil.rollAnvilBreak(rng) == 1.0f, "i1751: 0.0 never damages");
                Mc264PickupAnvil.setActiveTakeBreakChanceForTest(Float.valueOf(1.0f));
                check(Mc264PickupAnvil.rollAnvilBreak(rng) == 0.0f, "i1751: 1.0 always damages");
                Mc264PickupAnvil.onAnvilTakeEnd();
                // --- #1916: anvil_set_consume validation, requires anvil_set_result, reset on re-set, and onTake ---
                check(com.marrow.hostcore.ServerPolicyCodec.isValidAnvilConsume(-1, -1), "i1916: -1,-1 valid");
                check(com.marrow.hostcore.ServerPolicyCodec.isValidAnvilConsume(0, 0), "i1916: 0,0 valid");
                check(com.marrow.hostcore.ServerPolicyCodec.isValidAnvilConsume(99, 1), "i1916: 99,1 valid");
                check(!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilConsume(-2, 0), "i1916: -2 invalid");
                check(!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilConsume(0, 100), "i1916: 100 invalid");
                check(Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ANVIL_SET_CONSUME, wReq, 7, out, 1) == com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG, "i1916: short req");
                check(Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_ANVIL_SET_CONSUME, wReq, 8, out, 0) == com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL, "i1916: small out");
                check(Mc264PickupAnvil.syncAnvilSetConsume(anvilAdjustReq(0, 1), 8, out, 1) == 1 && out[0] == 0, "i1916: rejected outside AnvilEval");
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetConsume(anvilAdjustReq(0, 1), 8, out, 1) == 1 && out[0] == 0, "i1916: rejected before set_result");
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1, "i1916: set_result");
                    check(Mc264PickupAnvil.syncAnvilSetConsume(anvilAdjustReq(0, 1), 8, out, 1) == 1 && out[0] == 1, "i1916: set consume 0,1");
                    check(Mc264PickupAnvil.syncAnvilSetConsume(anvilAdjustReq(-2, 1), 8, out, 1) == 1 && out[0] == 0, "i1916: invalid preserves prior");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalOutcome oc7 =
                    rt.dispatchAnvilEvalOutcome(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(oc7 != null && oc7.consume() != null && oc7.consume().left() == 0 && oc7.consume().right() == 1, "i1916: outcome (0,1)");
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1, "i1916: set_result 1");
                    check(Mc264PickupAnvil.syncAnvilSetConsume(anvilAdjustReq(0, 0), 8, out, 1) == 1 && out[0] == 1, "i1916: set consume 0,0");
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1, "i1916: set_result 2 resets consume");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalOutcome oc8 =
                    rt.dispatchAnvilEvalOutcome(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(oc8 != null && oc8.result() != null && oc8.consume() == null, "i1916: reset on second set_result");
                Mc264PickupAnvil.reset();
            } finally {
                rt.shutdown();
            }
        } finally {
            deleteDir(tmp);
        }
    }

    private static List<String> invokedNames(java.lang.classfile.ClassModel cm, String methodName) {
        List<String> out = new java.util.ArrayList<>();
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if (!methodName.equals(mm.methodName().stringValue()) || mm.code().isEmpty()) continue;
            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    out.add(inv.name().stringValue());
                }
            }
        }
        return out;
    }

    private static void testIssue1320PickupRefreshBytecode() throws Exception {
        byte[] bytes;
        try (java.io.InputStream in = Mc264PillarMPr4Test.class.getResourceAsStream("Mc264PickupAnvil.class")) {
            check(in != null, "i1320: Mc264PickupAnvil.class readable");
            bytes = in.readAllBytes();
        }
        java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(bytes);

        List<String> ieCalls = invokedNames(cm, "handleItemEntityInventoryAdd");
        int firstGate = ieCalls.indexOf("hasActiveExtHook");
        int firstRefresh = ieCalls.indexOf("refreshActingPlayer");
        int preDisp = ieCalls.indexOf("dispatchItemPickup");
        check(firstGate >= 0 && firstRefresh > firstGate && preDisp > firstRefresh,
            "i1320: handleItemEntityInventoryAdd gates on hasActiveExtHook and refreshes before dispatchItemPickup: " + ieCalls);
        int takenCount = 0;
        for (int i = 0; i < ieCalls.size(); i++) {
            if ("dispatchItemPickupTaken".equals(ieCalls.get(i))) {
                takenCount++;
                check(i > 0 && "refreshActingPlayer".equals(ieCalls.get(i - 1)),
                    "i1320: refreshActingPlayer immediately precedes dispatchItemPickupTaken at " + i + ": " + ieCalls);
            }
        }
        check(takenCount == 2, "i1320: both dispatchItemPickupTaken sites guarded, got " + takenCount);

        List<String> arrowCalls = invokedNames(cm, "onArrowPickup");
        int aGate = arrowCalls.indexOf("hasActiveExtHook");
        int aRefresh = arrowCalls.indexOf("refreshActingPlayer");
        int aDisp = arrowCalls.indexOf("dispatchItemPickup");
        check(aGate >= 0 && aRefresh > aGate && aDisp > aRefresh,
            "i1320: onArrowPickup gates on hasActiveExtHook and refreshes before dispatchItemPickup: " + arrowCalls);

        // #1964: onAnvilCreateResult gates on hasActiveExtHook and refreshes acting player before dispatch.
        List<String> anvilCalls = invokedNames(cm, "onAnvilCreateResult");
        int avGate = anvilCalls.indexOf("hasActiveExtHook");
        int avRefresh = anvilCalls.indexOf("refreshActingPlayer");
        int avDisp = anvilCalls.indexOf("dispatchAnvilEvalOutcome");
        check(avGate >= 0 && avRefresh > avGate && avDisp > avRefresh,
            "i1964: onAnvilCreateResult gates on hasActiveExtHook and refreshes before dispatchAnvilEvalOutcome: " + anvilCalls);
    }

    private static void testIssue1321InventoryChangedBytecode() throws Exception {
        byte[] bytes;
        try (java.io.InputStream in = Mc264PillarMPr4Test.class.getResourceAsStream("Mc264PickupAnvil.class")) {
            check(in != null, "i1321: Mc264PickupAnvil.class readable");
            bytes = in.readAllBytes();
        }
        java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(bytes);
        List<String> helperCalls = invokedNames(cm, "triggerInventoryChangedForConsumed");
        check(helperCalls.contains("isSyntheticPlayer") && helperCalls.contains("getAdvancements")
            && helperCalls.contains("isAlive") && helperCalls.contains("trigger"),
            "i1321: triggerInventoryChangedForConsumed guards and invokes InventoryChangeTrigger.trigger: " + helperCalls);
        List<String> ieCalls = invokedNames(cm, "handleItemEntityInventoryAdd");
        int copyIdx = ieCalls.indexOf("copyWithCount");
        int setZeroIdx = ieCalls.indexOf("setCount");
        int shrinkIdx = ieCalls.indexOf("shrink");
        long trigCount = ieCalls.stream().filter("triggerInventoryChangedForConsumed"::equals).count();
        check(copyIdx >= 0 && copyIdx < setZeroIdx && copyIdx < shrinkIdx && trigCount == 2,
            "i1321: handleItemEntityInventoryAdd copies before setCount/shrink and triggers on full & partial: " + ieCalls);
        List<String> arrowCalls = invokedNames(cm, "onArrowPickup");
        int aCopy = arrowCalls.indexOf("copyWithCount");
        int aTrig = arrowCalls.indexOf("triggerInventoryChangedForConsumed");
        check(aCopy >= 0 && aTrig > aCopy,
            "i1321: onArrowPickup copies origin and triggers on consume: " + arrowCalls);
        Mc264PickupAnvil.triggerInventoryChangedForConsumed(null, null);
    }

    private static void testIssue1322InventoryAddBytecode() throws Exception {
        check(HostCoreRuntime.EXT_HOOK_ID_INVENTORY_ADD == 24, "i1322: EXT_HOOK_ID_INVENTORY_ADD == 24");
        check(CombatEntityCodec.PICKUP_KIND_ADDED == 2, "i1322: PICKUP_KIND_ADDED == 2");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_INVENTORY, true), "i1322: server targets Inventory");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_INVENTORY, false), "i1322: client targets Inventory");
        check(!Mc264PickupAnvil.onInventoryAdd(null, null), "i1322: null inv/stack");
        check(Mc264PickupAnvil.inventoryAddSuppressDepthForTest() == 0, "i1322: initial depth 0");
        Mc264PickupAnvil.enterArrowPlayerTouch();
        check(Mc264PickupAnvil.inventoryAddSuppressDepthForTest() == 1, "i1322: arrow enter depth 1");
        Mc264PickupAnvil.exitArrowPlayerTouch();
        Mc264PickupAnvil.exitArrowPlayerTouch();
        check(Mc264PickupAnvil.inventoryAddSuppressDepthForTest() == 0, "i1322: arrow exit clamps at 0");

        byte[] bytes;
        try (java.io.InputStream in = Mc264PillarMPr4Test.class.getResourceAsStream("Mc264PickupAnvil.class")) {
            check(in != null, "i1322: Mc264PickupAnvil.class readable");
            bytes = in.readAllBytes();
        }
        java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(bytes);
        List<String> calls = invokedNames(cm, "onInventoryAdd");
        int gate = calls.indexOf("hasActiveExtHook");
        int synth = calls.indexOf("isSyntheticPlayer");
        int srvThr = calls.indexOf("isOnServerThread");
        int ref = calls.indexOf("refreshActingPlayer");
        int disp = calls.indexOf("dispatchInventoryAdd");
        int copy = calls.indexOf("copyWithCount");
        int shrink = calls.indexOf("shrink");
        int trig = calls.indexOf("triggerInventoryChangedForConsumed");
        check(gate >= 0 && synth > gate && srvThr > synth && ref > srvThr && disp > ref
            && copy > disp && shrink > copy && trig > shrink,
            "i1322: onInventoryAdd guard/refresh/dispatch/shrink/trigger order: " + calls);
    }

    private static void deleteDir(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static final class BootstrapRunner {
        private record CapturedTaken(
            int extId, int flags, int playerId, int dim, long entity, long itemHash, int metaId, int taken, int remaining
        ) {}

        private static final class PickupStubLevel extends net.minecraft.server.level.ServerLevel {
            Map<Integer, net.minecraft.world.entity.Entity> entities;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            boolean clientSide;
            int nextId;

            PickupStubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() {
                return dimKey;
            }

            @Override
            public boolean isClientSide() {
                return clientSide;
            }

            @Override
            public net.minecraft.world.entity.Entity getEntity(int id) {
                return entities != null ? entities.get(id) : null;
            }

            @Override
            public int getNextEntityId() {
                return 5000 + (++nextId);
            }

            @Override
            public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            }

            @Override
            public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos pos) {
                return net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState();
            }

            net.minecraft.server.MinecraftServer stubServer;
            net.minecraft.server.level.ServerChunkCache stubChunkSource;
            net.minecraft.server.ServerScoreboard stubScoreboard;

            @Override
            public net.minecraft.server.MinecraftServer getServer() {
                return stubServer;
            }

            @Override
            public net.minecraft.server.level.ServerChunkCache getChunkSource() {
                return stubChunkSource != null ? stubChunkSource : super.getChunkSource();
            }

            @Override
            public net.minecraft.server.ServerScoreboard getScoreboard() {
                return stubScoreboard != null ? stubScoreboard : super.getScoreboard();
            }
        }

        private static final class RecordingChunkCache extends net.minecraft.server.level.ServerChunkCache {
            List<Integer> takeAmounts;

            RecordingChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public void sendToTrackingPlayers(
                net.minecraft.world.entity.Entity entity,
                net.minecraft.network.protocol.Packet<? super net.minecraft.network.protocol.game.ClientGamePacketListener> packet
            ) {
                if (packet instanceof net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket tp) {
                    takeAmounts.add(tp.amount());
                }
            }
        }

        private static final class RecordingStatsCounter extends net.minecraft.stats.ServerStatsCounter {
            int total;

            RecordingStatsCounter() {
                super(null, null);
            }

            @Override
            public void increment(net.minecraft.world.entity.player.Player player, net.minecraft.stats.Stat<?> stat, int amount) {
                total += amount;
            }
        }

        private static final class NoopContainerMenu extends net.minecraft.world.inventory.AbstractContainerMenu {
            NoopContainerMenu() {
                super(null, 0);
            }

            @Override
            public void broadcastChanges() {}

            @Override
            public ItemStack quickMoveStack(net.minecraft.world.entity.player.Player player, int slot) {
                return ItemStack.EMPTY;
            }

            @Override
            public boolean stillValid(net.minecraft.world.entity.player.Player player) {
                return true;
            }
        }

        private static final class PickupStubServer extends net.minecraft.server.dedicated.DedicatedServer {
            net.minecraft.server.ReloadableServerRegistries.Holder registries;
            Thread runningThread;

            @Override
            public Thread getRunningThread() {
                return runningThread;
            }

            PickupStubServer() {
                super(null, null, null, null, java.util.Optional.empty(), null, null, null, null, null);
            }

            @Override
            public net.minecraft.server.ReloadableServerRegistries.Holder reloadableRegistries() {
                return registries;
            }

            @Override
            public net.minecraft.server.permissions.LevelBasedPermissionSet getProfilePermissions(
                net.minecraft.server.players.NameAndId nameAndId
            ) {
                return net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(
                    net.minecraft.server.permissions.PermissionLevel.ALL);
            }
        }

        private static final class RecordingAdvancements extends net.minecraft.server.PlayerAdvancements {
            int triggerCalls;
            Map<net.minecraft.server.PlayerAdvancements.TriggerInstanceKey,
                net.minecraft.advancements.triggers.InventoryChangeTrigger.TriggerInstance> invTriggers;
            List<String> awarded;

            RecordingAdvancements() {
                super(null, null, null, null, null);
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T extends net.minecraft.advancements.CriterionTriggerInstance>
            Map<net.minecraft.server.PlayerAdvancements.TriggerInstanceKey, T> getTriggerMapForType(
                net.minecraft.advancements.triggers.CriterionTrigger<T> trigger
            ) {
                if (trigger == net.minecraft.advancements.triggers.CriteriaTriggers.INVENTORY_CHANGED) {
                    triggerCalls++;
                    return (Map<net.minecraft.server.PlayerAdvancements.TriggerInstanceKey, T>) (Map<?, ?>) invTriggers;
                }
                return null;
            }

            @Override
            public boolean award(net.minecraft.advancements.AdvancementHolder holder, String criterion) {
                awarded.add(criterion);
                return true;
            }
        }

        @SuppressWarnings("unchecked")
        private static <T> void defineEntityAccessor(
            net.minecraft.network.syncher.SynchedEntityData.Builder sb,
            Class<?> owner, String fieldName, T value
        ) throws Exception {
            java.lang.reflect.Field f = owner.getDeclaredField(fieldName);
            f.setAccessible(true);
            sb.define((net.minecraft.network.syncher.EntityDataAccessor<T>) f.get(null), value);
        }

        private static net.minecraft.network.syncher.SynchedEntityData buildPlayerSynchedData(
            net.minecraft.server.level.ServerPlayer sp
        ) throws Exception {
            net.minecraft.network.syncher.SynchedEntityData.Builder sb =
                new net.minecraft.network.syncher.SynchedEntityData.Builder(sp);
            Class<?> ec = net.minecraft.world.entity.Entity.class;
            defineEntityAccessor(sb, ec, "DATA_SHARED_FLAGS_ID", (byte) 0);
            defineEntityAccessor(sb, ec, "DATA_AIR_SUPPLY_ID", 300);
            defineEntityAccessor(sb, ec, "DATA_CUSTOM_NAME", java.util.Optional.empty());
            defineEntityAccessor(sb, ec, "DATA_CUSTOM_NAME_VISIBLE", false);
            defineEntityAccessor(sb, ec, "DATA_SILENT", false);
            defineEntityAccessor(sb, ec, "DATA_NO_GRAVITY", false);
            defineEntityAccessor(sb, ec, "DATA_POSE", net.minecraft.world.entity.Pose.STANDING);
            defineEntityAccessor(sb, ec, "DATA_TICKS_FROZEN", 0);
            java.lang.reflect.Method def = net.minecraft.world.entity.player.Player.class.getDeclaredMethod(
                "defineSynchedData", net.minecraft.network.syncher.SynchedEntityData.Builder.class);
            def.setAccessible(true);
            def.invoke(sp, sb);
            return sb.build();
        }

        private static long readPublishedSlotHash(HostCoreRuntime rt, int slot) {
            OffHeapRegion reg = rt.playerInvRegion();
            check(reg != null, "i1320/bs: playerInvRegion present");
            return reg.getLong((long) slot * com.marrow.hostcore.PlayerInvSync.PLAYER_SLOT_BYTES);
        }

        private static int readPublishedSlotCount(HostCoreRuntime rt, int slot) {
            OffHeapRegion reg = rt.playerInvRegion();
            check(reg != null, "i1320/bs: playerInvRegion present");
            return reg.getInt((long) slot * com.marrow.hostcore.PlayerInvSync.PLAYER_SLOT_BYTES + 8L);
        }

        private static void setExtMask(HostCoreRuntime rt, long hooksMask, long extMask) {
            rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
            OffHeapRegion extReg = rt.extHooksMaskRegion();
            check(extReg != null, "extHooksMaskRegion present");
            extReg.storeLongRelease(0L, extMask);
            rt.syncHooksMask();
        }

        private static void setField(Object obj, Class<?> cls, String name, Object val) throws Exception {
            java.lang.reflect.Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.set(obj, val);
        }

        private static CapturedTaken readMpt1(OffHeapRegion frame, int extId) {
            long base = HostAbi.HF_COMBAT_LOOT_MAILBOX;
            check(frame.getInt(base) == HostCoreRuntime.ITEM_PICKUP_TAKEN_MAGIC, "i1290: MPT1 magic");
            check((frame.getShort(base + 4L) & 0xFFFF) == HostCoreRuntime.ITEM_PICKUP_TAKEN_VERSION, "i1290: MPT1 ver");
            check(frame.getInt(base + 44L) == 0, "i1290: MPT1 reserved==0");
            return new CapturedTaken(
                extId,
                frame.getShort(base + 6L) & 0xFFFF,
                frame.getInt(base + 8L),
                frame.getInt(base + 12L),
                frame.getLong(base + 16L),
                frame.getLong(base + 24L),
                frame.getInt(base + 32L),
                frame.getInt(base + 36L),
                frame.getInt(base + 40L)
            );
        }

        private static void runIssue1290PickupChecks(Path tmp) throws Exception {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            PickupStubLevel level = (PickupStubLevel) alloc.invoke(unsafe, PickupStubLevel.class);
            level.entities = new java.util.HashMap<>();
            level.dimKey = net.minecraft.world.level.Level.OVERWORLD;
            level.clientSide = false;
            setField(level, net.minecraft.world.level.Level.class, "isClientSide", false);
            setField(level, net.minecraft.world.level.Level.class, "random", net.minecraft.util.RandomSource.create(1290L));
            setField(level, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);

            net.minecraft.server.level.ServerPlayer sp =
                (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            setField(sp, net.minecraft.world.entity.Entity.class, "id", 41);
            setField(sp, net.minecraft.world.entity.Entity.class, "type", net.minecraft.world.entity.EntityTypes.PLAYER);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", level);
            setField(sp, net.minecraft.world.entity.Entity.class, "position", new net.minecraft.world.phys.Vec3(1, 64, 2));
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
            net.minecraft.world.entity.player.PlayerEquipment eq = new net.minecraft.world.entity.player.PlayerEquipment(sp);
            net.minecraft.world.entity.player.Inventory inv = new net.minecraft.world.entity.player.Inventory(sp, eq);
            net.minecraft.world.entity.player.Abilities abilities = new net.minecraft.world.entity.player.Abilities();
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventory", inv);
            setField(sp, net.minecraft.world.entity.player.Player.class, "abilities", abilities);
            net.minecraft.server.level.ServerPlayerGameMode gm = new net.minecraft.server.level.ServerPlayerGameMode(sp);
            setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                net.minecraft.world.level.GameType.SURVIVAL);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);

            net.minecraft.server.level.ServerPlayer other =
                (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            setField(other, net.minecraft.world.entity.Entity.class, "id", 42);
            setField(other, net.minecraft.world.entity.Entity.class, "level", level);

            final long preWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP;
            final long srvWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN;
            final long cliWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_CLIENT_ITEM_PICKUP;
            final long dirtHash = Xxh64.hash("minecraft:dirt");
            final long swordHash = Xxh64.hash("minecraft:diamond_sword");

            StubAnvilBackend be = new StubAnvilBackend(NativeBackend.create());
            // Integrated (dedicatedServer = false) so both server and client hooks can be exercised.
            HostCoreRuntime rt = new HostCoreRuntime(
                be, Files.createDirectories(tmp.resolve("i1290")), HostAbi.MC_26_4_1, true, false, false);
            try {
                check(rt.init(0L), "i1290/bs: init");
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT,
                    HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP)
                        | HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN));
                Mc264Adapter ad = new Mc264Adapter(rt);

                List<CapturedTaken> takenEvents = new java.util.ArrayList<>();
                final int[] preCalls = { 0 };
                final int[] preConsume = { 0 };
                be.onDispatch = hb -> {
                    if (hb == preWord) {
                        preCalls[0]++;
                        if (preConsume[0] > 0) {
                            be.currentFrame().putInt(HostAbi.HF_COMBAT_LOOT_MAILBOX + 64L, preConsume[0]);
                        }
                        return 0;
                    }
                    if (hb == srvWord) {
                        takenEvents.add(readMpt1(be.currentFrame(), HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN));
                        return HostAbi.OUT_CANCEL_EVENT;
                    }
                    if (hb == cliWord) {
                        takenEvents.add(readMpt1(be.currentFrame(), HostCoreRuntime.EXT_HOOK_ID_CLIENT_ITEM_PICKUP));
                        return HostAbi.OUT_CANCEL_EVENT;
                    }
                    return 0;
                };

                // #1916: real SimpleContainer + ItemStack keep/shrink/re-set in onTake.
                {
                    int[] slot0Sets = new int[1];
                    net.minecraft.world.SimpleContainer sc = new net.minecraft.world.SimpleContainer(2) {
                        @Override public void setItem(int idx, ItemStack st) {
                            if (idx == 0) slot0Sets[0]++;
                            super.setItem(idx, st);
                        }
                    };
                    sc.setItem(0, new ItemStack(Items.ENCHANTED_BOOK, 1));
                    sc.setItem(1, new ItemStack(Items.BOOK, 5));
                    slot0Sets[0] = 0;
                    Mc264PickupAnvil.setActiveTakeConsumeForTest(new HostCoreRuntime.AnvilConsume(0, 1));
                    Mc264PickupAnvil.onAnvilTakeShrinkRight(sc.getItem(1), 3);
                    check(sc.getItem(1).getCount() == 5, "i1916: vanilla shrink skipped when right>=0");
                    Mc264PickupAnvil.onAnvilTakeSetItem(sc, 1, sc.getItem(1));
                    check(sc.getItem(1).getCount() == 4, "i1916: right shrunk by 1 -> 4");
                    Mc264PickupAnvil.onAnvilTakeSetItem(sc, 0, ItemStack.EMPTY);
                    check(sc.getItem(0).getCount() == 1 && slot0Sets[0] == 1, "i1916: left kept and re-set for createResult");
                    Mc264PickupAnvil.setActiveTakeConsumeForTest(new HostCoreRuntime.AnvilConsume(2, 0));
                    Mc264PickupAnvil.onAnvilTakeSetItem(sc, 1, ItemStack.EMPTY);
                    check(sc.getItem(1).getCount() == 4, "i1916: right kept at 4");
                    Mc264PickupAnvil.onAnvilTakeSetItem(sc, 0, ItemStack.EMPTY);
                    check(sc.getItem(0).isEmpty(), "i1916: left 1 - min(2,1) -> EMPTY");
                    Mc264PickupAnvil.onAnvilTakeEnd();
                }
                // 1. Full Survival pickup (64 dirt, empty inventory).
                ItemStack s1 = new ItemStack(Items.DIRT, 64);
                net.minecraft.world.entity.item.ItemEntity ie1 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, s1);
                boolean a1 = Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ie1.getItem(), ie1, sp);
                check(a1 && ie1.getItem().isEmpty(), "i1290/bs: full pickup returns true and empties stack");
                check(preCalls[0] == 1 && takenEvents.size() == 1, "i1290/bs: full pickup fires pre once + taken once");
                CapturedTaken t1 = takenEvents.get(0);
                check(t1.extId == 20 && t1.playerId == 41 && t1.dim == 0
                    && t1.entity == Mc264Adapter.liveEntityId(ie1.getId())
                    && t1.itemHash == dirtHash && t1.metaId == 0 && t1.taken == 64 && t1.remaining == 0 && t1.flags == 0,
                    "i1290/bs: full pickup payload " + t1);

                // 2. Full pickup of component-patched stack preserves item_hash and non-zero meta_id when stack empties.
                takenEvents.clear();
                ItemStack relic = new ItemStack(Items.DIAMOND_SWORD, 1);
                relic.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Relic"));
                int expectedMeta = ad.internItemStackMeta(relic);
                check(expectedMeta != 0 && expectedMeta != ComponentInternBridge.META_ID_INVALID,
                    "i1290/bs: relic meta interned");
                net.minecraft.world.entity.item.ItemEntity ie2 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, relic);
                boolean a2 = Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ie2.getItem(), ie2, sp);
                check(a2 && ie2.getItem().isEmpty() && takenEvents.size() == 1, "i1290/bs: relic picked up");
                CapturedTaken t2 = takenEvents.get(0);
                check(t2.itemHash == swordHash && t2.metaId == expectedMeta && t2.taken == 1 && t2.remaining == 0,
                    "i1290/bs: relic meta preserved after empty: " + t2);

                // 3. Partial Survival pickup: 64 dirt on ground, room for 20 (slot 0 has 44 dirt, 1..35 full of stone).
                //    Vanilla Inventory.add returns FALSE, yet 20 were inserted and 44 remain!
                takenEvents.clear();
                preCalls[0] = 0;
                for (int i = 0; i < 36; i++) {
                    inv.setItem(i, new ItemStack(Items.STONE, 64));
                }
                inv.setItem(0, new ItemStack(Items.DIRT, 44));
                net.minecraft.world.entity.item.ItemEntity ie3 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 64));
                boolean a3 = Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ie3.getItem(), ie3, sp);
                check(!a3, "i1290/bs: vanilla Inventory.add returns false on partial Survival pickup");
                check(inv.getItem(0).getCount() == 64 && ie3.getItem().getCount() == 44,
                    "i1290/bs: 20 inserted, 44 left on ground");
                check(preCalls[0] == 1 && takenEvents.size() == 1, "i1290/bs: partial pickup fires taken once");
                CapturedTaken t3 = takenEvents.get(0);
                check(t3.taken == 20 && t3.remaining == 44 && t3.itemHash == dirtHash,
                    "i1290/bs: partial pickup 20/44: " + t3);

                // 4. Full Survival inventory: remaining 44 dirt -> 0 taken -> NO .ItemPickupTaken event!
                takenEvents.clear();
                boolean a4 = Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ie3.getItem(), ie3, sp);
                check(!a4 && ie3.getItem().getCount() == 44 && takenEvents.isEmpty(),
                    "i1290/bs: full inventory emits zero taken events");

                // 5. Creative mode: room for 20, 64 on ground -> reports 20 (not 64 voided); then full -> zero events.
                abilities.instabuild = true;
                setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                    net.minecraft.world.level.GameType.CREATIVE);
                inv.setItem(0, new ItemStack(Items.DIRT, 44));
                net.minecraft.world.entity.item.ItemEntity ie5 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 64));
                boolean a5 = Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ie5.getItem(), ie5, sp);
                check(a5 && ie5.getItem().isEmpty() && takenEvents.size() == 1, "i1290/bs: creative partial");
                check(takenEvents.get(0).taken == 20 && takenEvents.get(0).remaining == 0,
                    "i1290/bs: creative excludes 44 voided: " + takenEvents.get(0));
                takenEvents.clear();
                net.minecraft.world.entity.item.ItemEntity ie5b =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 10));
                boolean a5b = Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ie5b.getItem(), ie5b, sp);
                check(a5b && ie5b.getItem().isEmpty() && takenEvents.isEmpty(),
                    "i1290/bs: creative full inv void emits zero taken events");

                // 6. .ItemPickup pre-hook full consume (0 to Inventory.add) and partial consume (10 of 30, 20 to inv).
                abilities.instabuild = false;
                setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                    net.minecraft.world.level.GameType.SURVIVAL);
                inv.setItem(0, ItemStack.EMPTY);
                preConsume[0] = 10;
                net.minecraft.world.entity.item.ItemEntity ie6a =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 10));
                check(Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ie6a.getItem(), ie6a, sp)
                    && ie6a.getItem().isEmpty() && takenEvents.isEmpty(),
                    "i1290/bs: full pre-consume skips Inventory.add and taken");
                net.minecraft.world.entity.item.ItemEntity ie6b =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 30));
                check(Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ie6b.getItem(), ie6b, sp)
                    && takenEvents.size() == 1 && takenEvents.get(0).taken == 20 && takenEvents.get(0).remaining == 0,
                    "i1290/bs: partial pre-consume reports 20 inserted into inventory");
                preConsume[0] = 0;

                // 7. Client handleTakeItemEntity path (Mc264ClientParticles.dispatchClientTakeItemEntity).
                takenEvents.clear();
                level.clientSide = true;
                ItemStack cRelic = new ItemStack(Items.DIAMOND_SWORD, 1);
                cRelic.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Relic"));
                net.minecraft.world.entity.item.ItemEntity cItem1 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, cRelic);
                net.minecraft.world.entity.item.ItemEntity cItem2 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 10));
                net.minecraft.world.entity.item.ItemEntity cRemoved =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 5));
                cRemoved.discard();
                net.minecraft.world.entity.ExperienceOrb orb =
                    new net.minecraft.world.entity.ExperienceOrb(level, 1, 64, 2, 7);
                net.minecraft.world.entity.monster.zombie.Zombie zombie =
                    (net.minecraft.world.entity.monster.zombie.Zombie) alloc.invoke(
                        unsafe, net.minecraft.world.entity.monster.zombie.Zombie.class);
                setField(zombie, net.minecraft.world.entity.Entity.class, "id", 5999);
                net.minecraft.world.entity.projectile.arrow.Arrow arrow =
                    (net.minecraft.world.entity.projectile.arrow.Arrow) alloc.invoke(
                        unsafe, net.minecraft.world.entity.projectile.arrow.Arrow.class);
                setField(arrow, net.minecraft.world.entity.Entity.class, "id", 5998);
                level.entities.put(arrow.getId(), arrow);
                level.entities.put(sp.getId(), sp);
                level.entities.put(other.getId(), other);
                level.entities.put(cItem1.getId(), cItem1);
                level.entities.put(cItem2.getId(), cItem2);
                level.entities.put(cRemoved.getId(), cRemoved);
                level.entities.put(orb.getId(), orb);
                level.entities.put(zombie.getId(), zombie);

                // Local player full pickup with component patch (does not mutate stack before vanilla shrink).
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(cItem1.getId(), sp.getId(), 1));
                check(takenEvents.size() == 1 && cItem1.getItem().getCount() == 1, "i1290/cli: local pickup fired, stack untouched");
                CapturedTaken ct1 = takenEvents.get(0);
                check(ct1.extId == 21 && ct1.playerId == 41 && ct1.itemHash == swordHash
                    && ct1.metaId == expectedMeta && ct1.taken == 1 && ct1.remaining == 0
                    && ct1.flags == HostCoreRuntime.ITEM_PICKUP_TAKEN_FLAG_LOCAL_PLAYER,
                    "i1290/cli: local payload " + ct1);

                // Other player partial packet amount (4 of 10 -> remaining 6, flags 0) + over-count clamp (15 of 10 -> remaining 0).
                takenEvents.clear();
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(cItem2.getId(), other.getId(), 4));
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(cItem2.getId(), other.getId(), 15));
                check(takenEvents.size() == 2
                    && takenEvents.get(0).playerId == 42 && takenEvents.get(0).taken == 4 && takenEvents.get(0).remaining == 6 && takenEvents.get(0).flags == 0
                    && takenEvents.get(1).taken == 15 && takenEvents.get(1).remaining == 0,
                    "i1290/cli: other player and clamp");

                // Filtered out: amount <= 0, ExperienceOrb, non-Player collector, removed ItemEntity, missing entity.
                takenEvents.clear();
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(cItem2.getId(), sp.getId(), 0));
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(cItem2.getId(), sp.getId(), -2));
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(orb.getId(), sp.getId(), 1));
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(arrow.getId(), sp.getId(), 1));
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(cItem2.getId(), zombie.getId(), 1));
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(cRemoved.getId(), sp.getId(), 1));
                Mc264ClientParticles.dispatchClientTakeItemEntity(ad, level, sp.getId(),
                    new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(999999, sp.getId(), 1));
                check(takenEvents.isEmpty(), "i1290/cli: non-item/non-player/zero/removed filtered");
            } finally {
                rt.shutdown();
            }
        }

        private static void runIssue1320RefreshChecks(Path tmp) throws Exception {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            PickupStubServer srv = (PickupStubServer) alloc.invoke(unsafe, PickupStubServer.class);
            PickupStubLevel level = (PickupStubLevel) alloc.invoke(unsafe, PickupStubLevel.class);
            level.entities = new java.util.HashMap<>();
            level.dimKey = net.minecraft.world.level.Level.OVERWORLD;
            level.clientSide = false;
            setField(level, net.minecraft.world.level.Level.class, "isClientSide", false);
            setField(level, net.minecraft.world.level.Level.class, "random", net.minecraft.util.RandomSource.create(1320L));
            setField(level, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);

            net.minecraft.server.level.ServerPlayer sp =
                (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            java.util.UUID uuid = java.util.UUID.fromString("13201320-0000-4000-8000-000000000001");
            Object profile = Class.forName("com.mojang.authlib.GameProfile")
                .getConstructor(java.util.UUID.class, String.class)
                .newInstance(uuid, "PickupTester");
            setField(sp, net.minecraft.world.entity.Entity.class, "id", 51);
            setField(sp, net.minecraft.world.entity.Entity.class, "uuid", uuid);
            setField(sp, net.minecraft.world.entity.Entity.class, "type", net.minecraft.world.entity.EntityTypes.PLAYER);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", level);
            setField(sp, net.minecraft.world.entity.Entity.class, "position", new net.minecraft.world.phys.Vec3(1, 64, 2));
            setField(sp, net.minecraft.world.entity.Entity.class, "blockPosition", new net.minecraft.core.BlockPos(1, 64, 2));
            setField(sp, net.minecraft.world.entity.Entity.class, "deltaMovement", net.minecraft.world.phys.Vec3.ZERO);
            setField(sp, net.minecraft.world.entity.Entity.class, "dimensions",
                net.minecraft.world.entity.EntityDimensions.fixed(0.6f, 1.8f));
            setField(sp, net.minecraft.world.entity.Entity.class, "eyeHeight", 1.62f);
            setField(sp, net.minecraft.world.entity.Entity.class, "random", net.minecraft.util.RandomSource.create(1320L));
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
            setField(sp, net.minecraft.world.entity.Entity.class, "fluidInteraction",
                new net.minecraft.world.entity.EntityFluidInteraction());
            setField(sp, net.minecraft.world.entity.Entity.class, "entityData", buildPlayerSynchedData(sp));
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "swingState",
                alloc.invoke(unsafe, Class.forName("net.minecraft.world.entity.LivingEntity$SwingState")));
            net.minecraft.world.entity.player.PlayerEquipment eq = new net.minecraft.world.entity.player.PlayerEquipment(sp);
            net.minecraft.world.entity.player.Inventory inv = new net.minecraft.world.entity.player.Inventory(sp, eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "useItem", ItemStack.EMPTY);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "activeEffects", new java.util.HashMap<>());
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "attributes",
                new net.minecraft.world.entity.ai.attributes.AttributeMap(
                    net.minecraft.world.entity.player.Player.createAttributes().build()));
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventory", inv);
            setField(sp, net.minecraft.world.entity.player.Player.class, "abilities",
                new net.minecraft.world.entity.player.Abilities());
            setField(sp, net.minecraft.world.entity.player.Player.class, "foodData", new net.minecraft.world.food.FoodData());
            setField(sp, net.minecraft.world.entity.player.Player.class, "gameProfile", profile);
            net.minecraft.world.inventory.InventoryMenu invMenu =
                new net.minecraft.world.inventory.InventoryMenu(inv, false, sp);
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventoryMenu", invMenu);
            sp.containerMenu = invMenu;
            net.minecraft.server.level.ServerPlayerGameMode gm = new net.minecraft.server.level.ServerPlayerGameMode(sp);
            setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                net.minecraft.world.level.GameType.SURVIVAL);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "server", srv);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "lastClientInput",
                net.minecraft.world.entity.player.Input.EMPTY);

            net.minecraft.world.entity.projectile.arrow.Arrow arrow =
                (net.minecraft.world.entity.projectile.arrow.Arrow) alloc.invoke(
                    unsafe, net.minecraft.world.entity.projectile.arrow.Arrow.class);
            setField(arrow, net.minecraft.world.entity.Entity.class, "id", 6001);
            setField(arrow, net.minecraft.world.entity.Entity.class, "level", level);
            setField(arrow, net.minecraft.world.entity.Entity.class, "position", new net.minecraft.world.phys.Vec3(1, 64, 2));
            setField(arrow, net.minecraft.world.entity.Entity.class, "removalReason", null);
            setField(arrow, net.minecraft.world.entity.projectile.arrow.AbstractArrow.class,
                "pickupItemStack", new ItemStack(Items.ARROW, 1));
            arrow.pickup = net.minecraft.world.entity.projectile.arrow.AbstractArrow.Pickup.ALLOWED;

            final long preBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP);
            final long takenBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN);
            final long deathBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_PLAYER_DEATH);
            final long preWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP;
            final long takenWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN;
            final long boxHash = Xxh64.hash("minecraft:shulker_box");
            final long appleHash = Xxh64.hash("minecraft:apple");
            final long dirtHash = Xxh64.hash("minecraft:dirt");
            final long goldHash = Xxh64.hash("minecraft:gold_ingot");
            final long spEid = Mc264Adapter.liveEntityId(sp.getId());

            StubAnvilBackend be = new StubAnvilBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(
                be, Files.createDirectories(tmp.resolve("i1320")), HostAbi.MC_26_4_1, true, false, false);
            java.lang.reflect.Field activeField = Mc264Adapter.class.getDeclaredField("active");
            activeField.setAccessible(true);
            Object prevActive = activeField.get(null);
            try {
                check(rt.init(0L), "i1320/bs: init");
                rt.hostFrame().putInt(0x1FCL, (int) (HostAbi.CAP_WORLD_READ | HostAbi.CAP_WORLD_WRITE));
                rt.hostFrame().putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, spEid);
                rt.syncHooksMask();
                check(rt.isEntityMirrorActive(), "i1320/bs: entity mirror active");

                Mc264Adapter ad = new Mc264Adapter(rt);
                activeField.set(null, ad);

                // Seed stale end-of-last-tick snapshot: slot 40 = shulker_box, slot 0 = apple.
                inv.setItem(40, new ItemStack(Items.SHULKER_BOX, 1));
                inv.setItem(0, new ItemStack(Items.APPLE, 1));
                Mc264Adapter.refreshActingPlayer(sp);
                int gen0 = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                check(gen0 > 0 && readPublishedSlotHash(rt, 40) == boxHash && readPublishedSlotHash(rt, 0) == appleHash,
                    "i1320/bs: baseline snapshot published");

                // 1. Unsubscribed (0) and unrelated ext hook (.PlayerDeath): zero refresh, zero dispatch.
                final int[] dispatches = { 0 };
                be.onDispatch = hb -> { dispatches[0]++; return 0; };
                setExtMask(rt, 0L, 0L);
                net.minecraft.world.entity.item.ItemEntity ie0 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 1));
                check(Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ie0.getItem(), ie0, sp), "i1320/bs: unsub add");
                check(!Mc264PickupAnvil.onArrowPickup(inv, ItemStack.EMPTY, arrow, sp), "i1320/bs: unsub arrow");
                check(rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN) == gen0 && dispatches[0] == 0,
                    "i1320/bs: unsub does not refresh or dispatch");

                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, deathBit);
                net.minecraft.world.entity.item.ItemEntity ie0b =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 1));
                check(Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ie0b.getItem(), ie0b, sp), "i1320/bs: other ext add");
                check(!Mc264PickupAnvil.onArrowPickup(inv, ItemStack.EMPTY, arrow, sp), "i1320/bs: other ext arrow");
                check(rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN) == gen0 && dispatches[0] == 0,
                    "i1320/bs: unrelated ext hook does not refresh or dispatch");

                // 2. .ItemPickup only: same-tick offhand swap (slot 40 <-> slot 0) is visible inside on_item_pickup,
                //    and no second refresh happens after Inventory.add because .ItemPickupTaken is unsubscribed.
                inv.clearContent();
                inv.setItem(40, new ItemStack(Items.SHULKER_BOX, 1));
                inv.setItem(0, new ItemStack(Items.APPLE, 1));
                Mc264Adapter.refreshActingPlayer(sp);
                int genBeforeSwap = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                // Swap without calling onServerTick.
                inv.setItem(40, new ItemStack(Items.APPLE, 1));
                inv.setItem(0, new ItemStack(Items.SHULKER_BOX, 1));
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, preBit);
                final long[] seenPre40 = { 0L };
                final long[] seenPre0 = { 0L };
                final int[] seenPreGen = { 0 };
                final int[] seenTaken = { 0 };
                be.onDispatch = hb -> {
                    if (hb == preWord) {
                        seenPreGen[0] = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                        seenPre40[0] = readPublishedSlotHash(rt, 40);
                        seenPre0[0] = readPublishedSlotHash(rt, 0);
                    } else if (hb == takenWord) {
                        seenTaken[0]++;
                    }
                    return 0;
                };
                net.minecraft.world.entity.item.ItemEntity ie1 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 5));
                check(Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ie1.getItem(), ie1, sp), "i1320/bs: pre-only add");
                check(seenPreGen[0] == genBeforeSwap + 1 && seenPre40[0] == appleHash && seenPre0[0] == boxHash,
                    "i1320/bs: on_item_pickup sees swapped slot 40=apple, slot 0=shulker_box");
                check(seenTaken[0] == 0 && rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN) == seenPreGen[0],
                    "i1320/bs: no post-add refresh when .ItemPickupTaken unsubscribed");

                // 3. .ItemPickupTaken only: skips pre-hook refresh, refreshes once after Inventory.add with new items.
                int genBeforeTaken = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, takenBit);
                final int[] seenPreCalls = { 0 };
                final int[] seenTakenGen = { 0 };
                final long[] seenTakenSlot1Hash = { 0L };
                final int[] seenTakenSlot1Count = { 0 };
                be.onDispatch = hb -> {
                    if (hb == preWord) seenPreCalls[0]++;
                    if (hb == takenWord) {
                        seenTakenGen[0] = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                        seenTakenSlot1Hash[0] = readPublishedSlotHash(rt, 1);
                        seenTakenSlot1Count[0] = readPublishedSlotCount(rt, 1);
                    }
                    return 0;
                };
                net.minecraft.world.entity.item.ItemEntity ie2 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 7));
                check(Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ie2.getItem(), ie2, sp), "i1320/bs: taken-only add");
                check(seenPreCalls[0] == 0 && seenTakenGen[0] == genBeforeTaken + 1,
                    "i1320/bs: taken-only refreshes exactly once after add");
                check(seenTakenSlot1Hash[0] == dirtHash && seenTakenSlot1Count[0] == 12,
                    "i1320/bs: on_item_pickup_taken sees 5+7=12 dirt in slot 1, got " + seenTakenSlot1Count[0]);
                // Arrow pickup is .ItemPickup-only, so .ItemPickupTaken-only must not refresh or dispatch.
                check(!Mc264PickupAnvil.onArrowPickup(inv, ItemStack.EMPTY, arrow, sp)
                    && rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN) == seenTakenGen[0]
                    && seenPreCalls[0] == 0,
                    "i1320/bs: arrow ignores .ItemPickupTaken-only");

                // 4. Both subscribed + partial consume: refreshes before .ItemPickup AND again before .ItemPickupTaken.
                int genBeforeBoth = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, preBit | takenBit);
                final int[] bothPreGen = { 0 };
                final int[] bothTakenGen = { 0 };
                final int[] bothTakenDirt = { 0 };
                be.onDispatch = hb -> {
                    if (hb == preWord) {
                        bothPreGen[0] = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                        be.currentFrame().putInt(HostAbi.HF_COMBAT_LOOT_MAILBOX + 64L, 4);
                    } else if (hb == takenWord) {
                        bothTakenGen[0] = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                        bothTakenDirt[0] = readPublishedSlotCount(rt, 1);
                    }
                    return 0;
                };
                net.minecraft.world.entity.item.ItemEntity ie3 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 10));
                check(Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ie3.getItem(), ie3, sp), "i1320/bs: both partial add");
                check(bothPreGen[0] == genBeforeBoth + 1 && bothTakenGen[0] == genBeforeBoth + 2 && bothTakenDirt[0] == 18,
                    "i1320/bs: both hooks get distinct fresh snapshots (12+6=18), got " + bothTakenDirt[0]);

                // 5. Same-tick double ItemEntity pickup after queued CMD_SET_PLAYER_SLOT in pickup #1.
                check(rt.playerInvSync().registerPlayer(spEid), "i1320/bs: register player");
                rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                    @Override
                    public boolean onApplyInventoryCommand(com.marrow.hostcore.PlayerInvSync.ValidatedCommand cmd) {
                        if (cmd.opcode() == HostAbi.CMD_SET_PLAYER_SLOT && cmd.slot() == 40
                            && cmd.itemHash() == goldHash) {
                            inv.setItem(40, new ItemStack(Items.GOLD_INGOT, cmd.count()));
                            return true;
                        }
                        return false;
                    }
                });
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, preBit);
                final int[] dblStep = { 0 };
                final long[] dbl2Slot40Hash = { 0L };
                final int[] dbl2Slot40Count = { 0 };
                be.onDispatch = hb -> {
                    if (hb == preWord) {
                        dblStep[0]++;
                        if (dblStep[0] == 1) {
                            byte[] raw = com.marrow.hostcore.PlayerInvSync.encodeSetPlayerSlotCmd(
                                40, 3, goldHash, spEid, 0);
                            check(rt.rings().serverCmd.tryPush(
                                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, raw, 0, raw.length)),
                                "i1320/bs: enqueue CMD_SET_PLAYER_SLOT");
                            be.currentFrame().putInt(HostAbi.HF_COMBAT_LOOT_MAILBOX + 64L, 2);
                        } else if (dblStep[0] == 2) {
                            dbl2Slot40Hash[0] = readPublishedSlotHash(rt, 40);
                            dbl2Slot40Count[0] = readPublishedSlotCount(rt, 40);
                            be.currentFrame().putInt(HostAbi.HF_COMBAT_LOOT_MAILBOX + 64L, 2);
                        }
                    }
                    return 0;
                };
                net.minecraft.world.entity.item.ItemEntity ie4a =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 2));
                net.minecraft.world.entity.item.ItemEntity ie4b =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 2));
                check(Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ie4a.getItem(), ie4a, sp), "i1320/bs: dbl #1");
                check(Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ie4b.getItem(), ie4b, sp), "i1320/bs: dbl #2");
                check(dbl2Slot40Hash[0] == goldHash && dbl2Slot40Count[0] == 3,
                    "i1320/bs: pickup #2 sees CMD_SET_PLAYER_SLOT drained from pickup #1");

                // 6. onArrowPickup refreshes after same-tick swap before dispatching PICKUP_KIND_ARROW.
                int genBeforeArrow = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                inv.setItem(40, new ItemStack(Items.SHULKER_BOX, 1));
                inv.setItem(0, new ItemStack(Items.APPLE, 1));
                final long[] arrowSlot40 = { 0L };
                final int[] arrowKind = { -1 };
                final int[] arrowGen = { 0 };
                be.onDispatch = hb -> {
                    if (hb == preWord) {
                        arrowGen[0] = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                        arrowKind[0] = be.currentFrame().getByte(HostAbi.HF_COMBAT_LOOT_MAILBOX + 6L) & 0xFF;
                        arrowSlot40[0] = readPublishedSlotHash(rt, 40);
                        be.currentFrame().putInt(HostAbi.HF_COMBAT_LOOT_MAILBOX + 64L, 1);
                    }
                    return 0;
                };
                check(Mc264PickupAnvil.onArrowPickup(inv, ItemStack.EMPTY, arrow, sp), "i1320/bs: arrow consumed");
                check(arrowKind[0] == CombatEntityCodec.PICKUP_KIND_ARROW
                    && arrowGen[0] == genBeforeArrow + 1
                    && arrowSlot40[0] == boxHash,
                    "i1320/bs: onArrowPickup refreshes before dispatch");

                // 7. Full inventory with .ItemPickupTaken only: taken == 0 -> zero refresh.
                for (int i = 0; i < 36; i++) {
                    inv.setItem(i, new ItemStack(Items.STONE, 64));
                }
                int genBeforeFull = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, takenBit);
                dispatches[0] = 0;
                be.onDispatch = hb -> { dispatches[0]++; return 0; };
                net.minecraft.world.entity.item.ItemEntity ieFull =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIRT, 4));
                check(!Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ieFull.getItem(), ieFull, sp), "i1320/bs: full");
                check(rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN) == genBeforeFull && dispatches[0] == 0,
                    "i1320/bs: full inv skips .ItemPickupTaken refresh");

                // 8. #1964: onAnvilCreateResult refreshes acting player (including XP level) before each
                //    same-tick .AnvilEval dispatch (e.g. shift-click repeat takes after giveExperienceLevels),
                //    and skips refresh when .AnvilEval is not subscribed.
                final long anvilBit = 1L << (HostCoreRuntime.EXT_HOOK_ID_ANVIL_EVAL - 1);
                final long anvilWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ANVIL_EVAL;
                net.minecraft.world.SimpleContainer anvilIn = new net.minecraft.world.SimpleContainer(2);
                anvilIn.setItem(0, new ItemStack(Items.BOOK, 10));
                anvilIn.setItem(1, new ItemStack(Items.ENCHANTED_BOOK, 1));
                net.minecraft.world.inventory.ResultContainer anvilOut = new net.minecraft.world.inventory.ResultContainer();
                net.minecraft.world.inventory.DataSlot anvilCost = net.minecraft.world.inventory.DataSlot.standalone();
                int genBeforeAnvil = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                // Unrelated ext hook only (takenBit): zero refresh, zero dispatch.
                check(Mc264PickupAnvil.onAnvilCreateResult(sp, anvilIn, anvilOut, anvilCost, "") == -1,
                    "i1964/bs: unsub anvil passes");
                check(rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN) == genBeforeAnvil && dispatches[0] == 0,
                    "i1964/bs: unrelated ext hook skips anvil refresh");

                java.lang.reflect.Field emrField = HostCoreRuntime.class.getDeclaredField("entityMirrorRing");
                emrField.setAccessible(true);
                com.marrow.hostcore.DualSpscRing emr = (com.marrow.hostcore.DualSpscRing) emrField.get(rt);
                check(emr != null, "i1964/bs: entityMirrorRing allocated");
                while (emr.tryPop() != null) { /* drain prior test batches */ }
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, anvilBit);
                final int[] seenAnvilGen = { 0, 0 };
                final int[] seenAnvilXp = { -1, -1 };
                final int[] anvilStep = { 0 };
                be.onDispatch = hb -> {
                    if (hb == anvilWord && anvilStep[0] < 2) {
                        int idx = anvilStep[0]++;
                        seenAnvilGen[idx] = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);
                        byte[] rec;
                        while ((rec = emr.tryPop()) != null) {
                            if (rec.length >= 92) {
                                java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(rec).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                                int flags = bb.getShort(4) & 0xFFFF;
                                int pc = bb.getShort(6) & 0xFFFF;
                                int ec = bb.getInt(8);
                                // MEM1_FLAG_HAS_PLAYER_XP = 1 << 3; 16 B header + 64 B player pose -> i32 LE xp_level.
                                if ((flags & (1 << 3)) != 0 && pc == 1 && ec == 0) {
                                    seenAnvilXp[idx] = bb.getInt(80);
                                }
                            }
                        }
                    }
                    return 0;
                };
                sp.experienceLevel = 5;
                check(Mc264PickupAnvil.onAnvilCreateResult(sp, anvilIn, anvilOut, anvilCost, "") == -1,
                    "i1964/bs: anvil eval #1");
                // Simulate AnvilMenu.onTake deducting 5 levels in the same tick without onServerTick.
                sp.experienceLevel = 0;
                check(Mc264PickupAnvil.onAnvilCreateResult(sp, anvilIn, anvilOut, anvilCost, "") == -1,
                    "i1964/bs: anvil eval #2");
                check(anvilStep[0] == 2
                    && seenAnvilGen[0] == genBeforeAnvil + 1
                    && seenAnvilGen[1] == genBeforeAnvil + 2,
                    "i1964/bs: both same-tick .AnvilEval calls refreshed player: "
                        + seenAnvilGen[0] + ", " + seenAnvilGen[1] + " (base " + genBeforeAnvil + ")");
                check(seenAnvilXp[0] == 5 && seenAnvilXp[1] == 0,
                    "i1964/bs: .AnvilEval saw fresh XP levels [5, 0], got ["
                        + seenAnvilXp[0] + ", " + seenAnvilXp[1] + "]");
            } finally {
                activeField.set(null, prevActive);
                rt.shutdown();
            }
        }

        private static void runIssue1321AdvancementChecks(Path tmp, HolderLookup.Provider reloadable) throws Exception {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            PickupStubServer srv = (PickupStubServer) alloc.invoke(unsafe, PickupStubServer.class);
            srv.registries = new net.minecraft.server.ReloadableServerRegistries.Holder(reloadable);
            PickupStubLevel level = (PickupStubLevel) alloc.invoke(unsafe, PickupStubLevel.class);
            level.entities = new java.util.HashMap<>();
            level.dimKey = net.minecraft.world.level.Level.OVERWORLD;
            level.clientSide = false;
            level.stubServer = srv;
            setField(level, net.minecraft.world.level.Level.class, "isClientSide", false);
            setField(level, net.minecraft.world.level.Level.class, "random", net.minecraft.util.RandomSource.create(1321L));
            setField(level, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);

            net.minecraft.server.level.ServerPlayer sp =
                (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            setField(sp, net.minecraft.world.entity.Entity.class, "id", 61);
            setField(sp, net.minecraft.world.entity.Entity.class, "type", net.minecraft.world.entity.EntityTypes.PLAYER);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", level);
            setField(sp, net.minecraft.world.entity.Entity.class, "position", new net.minecraft.world.phys.Vec3(1, 64, 2));
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
            setField(sp, net.minecraft.world.entity.Entity.class, "entityData", buildPlayerSynchedData(sp));
            net.minecraft.world.entity.player.PlayerEquipment eq = new net.minecraft.world.entity.player.PlayerEquipment(sp);
            net.minecraft.world.entity.player.Inventory inv = new net.minecraft.world.entity.player.Inventory(sp, eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "attributes",
                new net.minecraft.world.entity.ai.attributes.AttributeMap(
                    net.minecraft.world.entity.player.Player.createAttributes().build()));
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventory", inv);
            setField(sp, net.minecraft.world.entity.player.Player.class, "abilities",
                new net.minecraft.world.entity.player.Abilities());
            net.minecraft.server.level.ServerPlayerGameMode gm = new net.minecraft.server.level.ServerPlayerGameMode(sp);
            setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                net.minecraft.world.level.GameType.SURVIVAL);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "server", srv);
            sp.setHealth(20.0f);

            RecordingAdvancements adv = (RecordingAdvancements) alloc.invoke(unsafe, RecordingAdvancements.class);
            adv.invTriggers = new java.util.LinkedHashMap<>();
            adv.awarded = new java.util.ArrayList<>();
            net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> items = BuiltInRegistries.ITEM;
            adv.invTriggers.put(
                new net.minecraft.server.PlayerAdvancements.TriggerInstanceKey(null, "diamond_any"),
                net.minecraft.advancements.triggers.InventoryChangeTrigger.TriggerInstance.hasItems(Items.DIAMOND).triggerInstance());
            adv.invTriggers.put(
                new net.minecraft.server.PlayerAdvancements.TriggerInstanceKey(null, "diamond_exact_3"),
                net.minecraft.advancements.triggers.InventoryChangeTrigger.TriggerInstance.hasItems(
                    net.minecraft.advancements.predicates.ItemPredicate.Builder.item()
                        .of(items, Items.DIAMOND)
                        .withCount(net.minecraft.advancements.predicates.MinMaxBounds.Ints.exactly(3))
                ).triggerInstance());
            adv.invTriggers.put(
                new net.minecraft.server.PlayerAdvancements.TriggerInstanceKey(null, "diamond_exact_5"),
                net.minecraft.advancements.triggers.InventoryChangeTrigger.TriggerInstance.hasItems(
                    net.minecraft.advancements.predicates.ItemPredicate.Builder.item()
                        .of(items, Items.DIAMOND)
                        .withCount(net.minecraft.advancements.predicates.MinMaxBounds.Ints.exactly(5))
                ).triggerInstance());
            adv.invTriggers.put(
                new net.minecraft.server.PlayerAdvancements.TriggerInstanceKey(null, "arrow_1"),
                net.minecraft.advancements.triggers.InventoryChangeTrigger.TriggerInstance.hasItems(
                    net.minecraft.advancements.predicates.ItemPredicate.Builder.item()
                        .of(items, Items.ARROW)
                        .withCount(net.minecraft.advancements.predicates.MinMaxBounds.Ints.exactly(1))
                ).triggerInstance());
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "advancements", adv);

            net.minecraft.world.entity.projectile.arrow.Arrow arrow =
                (net.minecraft.world.entity.projectile.arrow.Arrow) alloc.invoke(
                    unsafe, net.minecraft.world.entity.projectile.arrow.Arrow.class);
            setField(arrow, net.minecraft.world.entity.Entity.class, "id", 6101);
            setField(arrow, net.minecraft.world.entity.Entity.class, "level", level);
            setField(arrow, net.minecraft.world.entity.Entity.class, "position", new net.minecraft.world.phys.Vec3(1, 64, 2));
            setField(arrow, net.minecraft.world.entity.Entity.class, "removalReason", null);
            ItemStack arrowOrigin = new ItemStack(Items.ARROW, 1);
            setField(arrow, net.minecraft.world.entity.projectile.arrow.AbstractArrow.class, "pickupItemStack", arrowOrigin);
            arrow.pickup = net.minecraft.world.entity.projectile.arrow.AbstractArrow.Pickup.ALLOWED;

            final long preWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP;
            final int[] consume = { 0 };
            StubAnvilBackend be = new StubAnvilBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(
                be, Files.createDirectories(tmp.resolve("i1321")), HostAbi.MC_26_4_1, true, false, true);
            java.lang.reflect.Field activeField = Mc264Adapter.class.getDeclaredField("active");
            activeField.setAccessible(true);
            Object prevActive = activeField.get(null);
            try {
                check(rt.init(0L), "i1321/bs: init");
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT,
                    HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP));
                Mc264Adapter ad = new Mc264Adapter(rt);
                activeField.set(null, ad);
                be.onDispatch = hb -> {
                    if (hb == preWord && consume[0] > 0) {
                        be.currentFrame().putInt(HostAbi.HF_COMBAT_LOOT_MAILBOX + 64L, consume[0]);
                    }
                    return 0;
                };

                // 1. consumed == 0: does NOT trigger INVENTORY_CHANGED from the consumed path.
                consume[0] = 0;
                net.minecraft.world.entity.item.ItemEntity ie0 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIAMOND, 5));
                check(Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ie0.getItem(), ie0, sp), "i1321/bs: c=0 add");
                check(adv.triggerCalls == 0 && adv.awarded.isEmpty(), "i1321/bs: c=0 skips trigger");
                inv.clearContent();

                // 2. Full consume (5 of 5 diamonds, inventory stays empty): triggers once with count=5.
                consume[0] = 5;
                net.minecraft.world.entity.item.ItemEntity ieFull =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIAMOND, 5));
                check(Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ieFull.getItem(), ieFull, sp), "i1321/bs: full");
                check(ieFull.getItem().isEmpty() && inv.isEmpty(), "i1321/bs: full empties entity, inv stays empty");
                check(adv.triggerCalls == 1 && adv.awarded.equals(List.of("diamond_any", "diamond_exact_5")),
                    "i1321/bs: full triggers once with count=5, got calls=" + adv.triggerCalls + " " + adv.awarded);

                // 3. Partial consume (3 of 5 diamonds, 2 go to inventory): triggers once with count=3.
                adv.triggerCalls = 0;
                adv.awarded.clear();
                consume[0] = 3;
                net.minecraft.world.entity.item.ItemEntity iePart =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIAMOND, 5));
                check(Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, iePart.getItem(), iePart, sp), "i1321/bs: partial");
                check(inv.getItem(0).is(Items.DIAMOND) && inv.getItem(0).getCount() == 2,
                    "i1321/bs: partial leaves 2 in inventory");
                check(adv.triggerCalls == 1 && adv.awarded.equals(List.of("diamond_any", "diamond_exact_3")),
                    "i1321/bs: partial triggers once with count=3, got calls=" + adv.triggerCalls + " " + adv.awarded);

                // 4. Arrow pickup: consumed == 0 delegates to inv.add and skips trigger; consumed == 1 triggers once without mutating origin.
                net.minecraft.world.entity.player.Inventory arrowInv =
                    new net.minecraft.world.entity.player.Inventory(sp, new net.minecraft.world.entity.player.PlayerEquipment(sp));
                adv.triggerCalls = 0;
                adv.awarded.clear();
                consume[0] = 0;
                check(Mc264PickupAnvil.onArrowPickup(arrowInv, new ItemStack(Items.ARROW, 1), arrow, sp), "i1321/bs: arrow c=0 delegates");
                check(arrowInv.getItem(0).is(Items.ARROW) && arrowInv.getItem(0).getCount() == 1,
                    "i1321/bs: arrow c=0 inserted into inv");
                check(adv.triggerCalls == 0 && adv.awarded.isEmpty() && arrowOrigin.getCount() == 1,
                    "i1321/bs: arrow c=0 skips trigger");

                arrowInv.clearContent();
                consume[0] = 1;
                check(Mc264PickupAnvil.onArrowPickup(arrowInv, new ItemStack(Items.ARROW, 1), arrow, sp), "i1321/bs: arrow c=1");
                check(arrowInv.isEmpty(), "i1321/bs: arrow c=1 skips inv.add");
                check(adv.triggerCalls == 1 && adv.awarded.equals(List.of("arrow_1")) && arrowOrigin.getCount() == 1,
                    "i1321/bs: arrow c=1 triggers once and leaves origin unmutated, got " + adv.awarded);

                // 4b. #1408: OUT_CANCEL_EVENT on .ItemPickup refuses unconsumed items and arrows.
                final long takenWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN;
                final boolean[] cancel = { true };
                final int[] takenCalls = { 0 };
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT,
                    HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP)
                        | HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN));
                be.onDispatch = hb -> {
                    if (hb == preWord) {
                        if (consume[0] > 0) {
                            be.currentFrame().putInt(HostAbi.HF_COMBAT_LOOT_MAILBOX + 64L, consume[0]);
                        }
                        return cancel[0] ? HostAbi.OUT_CANCEL_EVENT : 0;
                    }
                    if (hb == takenWord) {
                        takenCalls[0]++;
                    }
                    return 0;
                };
                RecordingChunkCache recChunks = (RecordingChunkCache) alloc.invoke(unsafe, RecordingChunkCache.class);
                recChunks.takeAmounts = new java.util.ArrayList<>();
                RecordingStatsCounter recStats = (RecordingStatsCounter) alloc.invoke(unsafe, RecordingStatsCounter.class);
                level.stubChunkSource = recChunks;
                level.stubScoreboard = new net.minecraft.server.ServerScoreboard(srv);
                setField(sp, net.minecraft.server.level.ServerPlayer.class, "stats", recStats);
                setField(sp, net.minecraft.world.entity.player.Player.class, "containerMenu",
                    alloc.invoke(unsafe, NoopContainerMenu.class));

                // 4b-i. consumed == 0 + cancel: entity untouched, no inv.add, no take/stat/INVENTORY_CHANGED/taken.
                inv.clearContent();
                adv.triggerCalls = 0;
                adv.awarded.clear();
                consume[0] = 0;
                net.minecraft.world.entity.item.ItemEntity ieCancel0 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIAMOND, 5));
                check(!Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ieCancel0.getItem(), ieCancel0, sp),
                    "i1408/bs: c=0 cancel returns false");
                check(ieCancel0.getItem().getCount() == 5 && !ieCancel0.isRemoved() && inv.isEmpty(),
                    "i1408/bs: c=0 cancel leaves entity untouched and inv empty");
                check(recChunks.takeAmounts.isEmpty() && recStats.total == 0
                    && adv.triggerCalls == 0 && takenCalls[0] == 0,
                    "i1408/bs: c=0 cancel skips take/stat/INVENTORY_CHANGED/taken");

                // 4b-ii. consumed == 3 of 5 + cancel: consumed 3 apply (shrink, take, stat, INVENTORY_CHANGED), 2 stay on ground, no taken.
                consume[0] = 3;
                net.minecraft.world.entity.item.ItemEntity ieCancelPart =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIAMOND, 5));
                check(!Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ieCancelPart.getItem(), ieCancelPart, sp),
                    "i1408/bs: partial cancel returns false");
                check(ieCancelPart.getItem().getCount() == 2 && !ieCancelPart.isRemoved() && inv.isEmpty(),
                    "i1408/bs: partial cancel leaves 2 on ground and skips inv.add");
                check(recChunks.takeAmounts.equals(List.of(3)) && recStats.total == 3,
                    "i1408/bs: partial cancel runs take/stat for consumed=3, got " + recChunks.takeAmounts + " stat=" + recStats.total);
                check(adv.triggerCalls == 1 && adv.awarded.equals(List.of("diamond_any", "diamond_exact_3")) && takenCalls[0] == 0,
                    "i1408/bs: partial cancel triggers INVENTORY_CHANGED(3) and skips .ItemPickupTaken");

                // 4b-iii. consumed == 5 of 5 + cancel: fully consumed, returns true so playerTouch discards entity, no taken.
                adv.triggerCalls = 0;
                adv.awarded.clear();
                consume[0] = 5;
                net.minecraft.world.entity.item.ItemEntity ieCancelFull =
                    new net.minecraft.world.entity.item.ItemEntity(level, 1, 64, 2, new ItemStack(Items.DIAMOND, 5));
                check(Mc264PickupAnvil.handleItemEntityInventoryAdd(ad, inv, ieCancelFull.getItem(), ieCancelFull, sp),
                    "i1408/bs: full consume + cancel returns true");
                check(ieCancelFull.getItem().isEmpty() && inv.isEmpty()
                    && adv.triggerCalls == 1 && adv.awarded.equals(List.of("diamond_any", "diamond_exact_5"))
                    && takenCalls[0] == 0,
                    "i1408/bs: full consume + cancel empties stack and triggers INVENTORY_CHANGED(5)");

                // 4b-iv. Arrow: consumed == 0 + cancel returns false without inserting or triggering; consumed == 1 + cancel consumes.
                arrowInv.clearContent();
                adv.triggerCalls = 0;
                adv.awarded.clear();
                consume[0] = 0;
                check(!Mc264PickupAnvil.onArrowPickup(arrowInv, new ItemStack(Items.ARROW, 1), arrow, sp),
                    "i1408/bs: arrow c=0 cancel returns false");
                check(arrowInv.isEmpty() && adv.triggerCalls == 0 && arrowOrigin.getCount() == 1 && !arrow.isRemoved(),
                    "i1408/bs: arrow c=0 cancel leaves arrow and inv untouched");

                consume[0] = 1;
                check(Mc264PickupAnvil.onArrowPickup(arrowInv, new ItemStack(Items.ARROW, 1), arrow, sp),
                    "i1408/bs: arrow c=1 cancel consumes");
                check(arrowInv.isEmpty() && adv.triggerCalls == 1 && adv.awarded.equals(List.of("arrow_1"))
                    && arrowOrigin.getCount() == 1,
                    "i1408/bs: arrow c=1 cancel triggers INVENTORY_CHANGED(1)");

                cancel[0] = false;
                consume[0] = 0;
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT,
                    HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP));

                // 5. Guards: empty/null stack, dead player, removed player, null advancements.
                adv.triggerCalls = 0;
                adv.awarded.clear();
                Mc264PickupAnvil.triggerInventoryChangedForConsumed(sp, null);
                Mc264PickupAnvil.triggerInventoryChangedForConsumed(sp, ItemStack.EMPTY);
                sp.setHealth(0.0f);
                Mc264PickupAnvil.triggerInventoryChangedForConsumed(sp, new ItemStack(Items.DIAMOND, 1));
                sp.setHealth(20.0f);
                setField(sp, net.minecraft.world.entity.Entity.class, "removalReason",
                    net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                Mc264PickupAnvil.triggerInventoryChangedForConsumed(sp, new ItemStack(Items.DIAMOND, 1));
                setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
                setField(sp, net.minecraft.server.level.ServerPlayer.class, "advancements", null);
                Mc264PickupAnvil.triggerInventoryChangedForConsumed(sp, new ItemStack(Items.DIAMOND, 1));
                check(adv.triggerCalls == 0 && adv.awarded.isEmpty(), "i1321/bs: invalid/dead/removed/null guards skip");
            } finally {
                activeField.set(null, prevActive);
                rt.shutdown();
            }
        }

        private static final class HookedInventory extends net.minecraft.world.entity.player.Inventory {
            HookedInventory(net.minecraft.world.entity.player.Player p, net.minecraft.world.entity.EntityEquipment eq) {
                super(p, eq);
            }

            @Override
            public boolean add(int slot, ItemStack stack) {
                if (Mc264PickupAnvil.onInventoryAdd(this, stack)) {
                    return true;
                }
                return super.add(slot, stack);
            }
        }

        private static void runIssue1322InventoryAddChecks(Path tmp, HolderLookup.Provider reloadable) throws Exception {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            PickupStubServer srv = (PickupStubServer) alloc.invoke(unsafe, PickupStubServer.class);
            srv.registries = new net.minecraft.server.ReloadableServerRegistries.Holder(reloadable);
            srv.runningThread = Thread.currentThread();
            PickupStubLevel level = (PickupStubLevel) alloc.invoke(unsafe, PickupStubLevel.class);
            level.entities = new java.util.HashMap<>();
            level.dimKey = net.minecraft.world.level.Level.OVERWORLD;
            level.clientSide = false;
            level.stubServer = srv;
            setField(level, net.minecraft.world.level.Level.class, "isClientSide", false);
            setField(level, net.minecraft.world.level.Level.class, "random", net.minecraft.util.RandomSource.create(1322L));
            setField(level, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);

            net.minecraft.server.level.ServerPlayer sp =
                (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            java.util.UUID uuid = java.util.UUID.fromString("13221322-0000-4000-8000-000000000001");
            Object profile = Class.forName("com.mojang.authlib.GameProfile")
                .getConstructor(java.util.UUID.class, String.class)
                .newInstance(uuid, "InvAddTester");
            setField(sp, net.minecraft.world.entity.Entity.class, "id", 71);
            setField(sp, net.minecraft.world.entity.Entity.class, "uuid", uuid);
            setField(sp, net.minecraft.world.entity.Entity.class, "type", net.minecraft.world.entity.EntityTypes.PLAYER);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", level);
            setField(sp, net.minecraft.world.entity.Entity.class, "position", new net.minecraft.world.phys.Vec3(3, 65, -4));
            setField(sp, net.minecraft.world.entity.Entity.class, "blockPosition", new net.minecraft.core.BlockPos(3, 65, -4));
            setField(sp, net.minecraft.world.entity.Entity.class, "deltaMovement", net.minecraft.world.phys.Vec3.ZERO);
            setField(sp, net.minecraft.world.entity.Entity.class, "dimensions",
                net.minecraft.world.entity.EntityDimensions.fixed(0.6f, 1.8f));
            setField(sp, net.minecraft.world.entity.Entity.class, "eyeHeight", 1.62f);
            setField(sp, net.minecraft.world.entity.Entity.class, "random", net.minecraft.util.RandomSource.create(1322L));
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
            setField(sp, net.minecraft.world.entity.Entity.class, "fluidInteraction",
                new net.minecraft.world.entity.EntityFluidInteraction());
            setField(sp, net.minecraft.world.entity.Entity.class, "entityData", buildPlayerSynchedData(sp));
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "swingState",
                alloc.invoke(unsafe, Class.forName("net.minecraft.world.entity.LivingEntity$SwingState")));
            net.minecraft.world.entity.player.PlayerEquipment eq = new net.minecraft.world.entity.player.PlayerEquipment(sp);
            HookedInventory inv = new HookedInventory(sp, eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "useItem", ItemStack.EMPTY);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "activeEffects", new java.util.HashMap<>());
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "attributes",
                new net.minecraft.world.entity.ai.attributes.AttributeMap(
                    net.minecraft.world.entity.player.Player.createAttributes().build()));
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventory", inv);
            setField(sp, net.minecraft.world.entity.player.Player.class, "abilities",
                new net.minecraft.world.entity.player.Abilities());
            setField(sp, net.minecraft.world.entity.player.Player.class, "foodData", new net.minecraft.world.food.FoodData());
            setField(sp, net.minecraft.world.entity.player.Player.class, "gameProfile", profile);
            net.minecraft.world.inventory.InventoryMenu invMenu =
                new net.minecraft.world.inventory.InventoryMenu(inv, false, sp);
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventoryMenu", invMenu);
            sp.containerMenu = invMenu;
            net.minecraft.server.level.ServerPlayerGameMode gm = new net.minecraft.server.level.ServerPlayerGameMode(sp);
            setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                net.minecraft.world.level.GameType.SURVIVAL);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "server", srv);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "lastClientInput",
                net.minecraft.world.entity.player.Input.EMPTY);
            sp.setHealth(20.0f);

            RecordingAdvancements adv = (RecordingAdvancements) alloc.invoke(unsafe, RecordingAdvancements.class);
            adv.invTriggers = new java.util.LinkedHashMap<>();
            adv.awarded = new java.util.ArrayList<>();
            net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> items = BuiltInRegistries.ITEM;
            adv.invTriggers.put(
                new net.minecraft.server.PlayerAdvancements.TriggerInstanceKey(null, "dia_64"),
                net.minecraft.advancements.triggers.InventoryChangeTrigger.TriggerInstance.hasItems(
                    net.minecraft.advancements.predicates.ItemPredicate.Builder.item()
                        .of(items, Items.DIAMOND)
                        .withCount(net.minecraft.advancements.predicates.MinMaxBounds.Ints.exactly(64))
                ).triggerInstance());
            adv.invTriggers.put(
                new net.minecraft.server.PlayerAdvancements.TriggerInstanceKey(null, "dia_20"),
                net.minecraft.advancements.triggers.InventoryChangeTrigger.TriggerInstance.hasItems(
                    net.minecraft.advancements.predicates.ItemPredicate.Builder.item()
                        .of(items, Items.DIAMOND)
                        .withCount(net.minecraft.advancements.predicates.MinMaxBounds.Ints.exactly(20))
                ).triggerInstance());
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "advancements", adv);

            final long preBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP);
            final long iadBit = HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_INVENTORY_ADD);
            final long preWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP;
            final long iadWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_INVENTORY_ADD;
            final long boxHash = Xxh64.hash("minecraft:shulker_box");
            final long appleHash = Xxh64.hash("minecraft:apple");
            final long diaHash = Xxh64.hash("minecraft:diamond");
            final long spEid = Mc264Adapter.liveEntityId(sp.getId());

            StubAnvilBackend be = new StubAnvilBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(
                be, Files.createDirectories(tmp.resolve("i1322")), HostAbi.MC_26_4_1, true, false, false);
            java.lang.reflect.Field activeField = Mc264Adapter.class.getDeclaredField("active");
            activeField.setAccessible(true);
            Object prevActive = activeField.get(null);
            try {
                check(rt.init(0L), "i1322/bs: init");
                rt.hostFrame().putInt(0x1FCL, (int) (HostAbi.CAP_WORLD_READ | HostAbi.CAP_WORLD_WRITE));
                rt.hostFrame().putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, spEid);
                rt.syncHooksMask();
                Mc264Adapter ad = new Mc264Adapter(rt);
                activeField.set(null, ad);

                inv.setItem(40, new ItemStack(Items.SHULKER_BOX, 1));
                Mc264Adapter.refreshActingPlayer(sp);
                int gen0 = rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN);

                final int[] preCalls = { 0 };
                final int[] iadCalls = { 0 };
                final int[] consume = { 0 };
                final long[] seenSlot40 = { 0L };
                final int[] seenKind = { -1 };
                final long[] seenEntity = { -1L };
                final long[] seenHash = { 0L };
                final boolean[] tryReenter = { false };
                be.onDispatch = hb -> {
                    if (hb == preWord) {
                        preCalls[0]++;
                    } else if (hb == iadWord) {
                        iadCalls[0]++;
                        long base = HostAbi.HF_COMBAT_LOOT_MAILBOX;
                        seenKind[0] = be.currentFrame().getByte(base + 6L) & 0xFF;
                        seenEntity[0] = be.currentFrame().getLong(base + 16L);
                        seenHash[0] = be.currentFrame().getLong(base + 24L);
                        seenSlot40[0] = readPublishedSlotHash(rt, 40);
                        if (tryReenter[0]) {
                            check(!Mc264PickupAnvil.onInventoryAdd(inv, new ItemStack(Items.DIAMOND, 1)),
                                "i1322/bs: re-entrant onInventoryAdd skipped");
                        }
                        if (consume[0] > 0) {
                            be.currentFrame().putInt(base + 64L, consume[0]);
                        }
                    }
                    return 0;
                };

                // 1. Unsubscribed and .ItemPickup-only: zero refresh, zero dispatch.
                setExtMask(rt, 0L, 0L);
                check(inv.add(new ItemStack(Items.DIRT, 4)), "i1322/bs: unsub add");
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, preBit);
                check(inv.add(new ItemStack(Items.DIRT, 4)), "i1322/bs: pickup-only add");
                check(iadCalls[0] == 0 && preCalls[0] == 0
                    && rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN) == gen0,
                    "i1322/bs: unsub/.ItemPickup-only zero overhead");

                // 2. Full consume (64 diamonds, like /give): refreshes live slot 40, empties stack, returns true,
                //    triggers INVENTORY_CHANGED once with count=64, does NOT insert into inv, does NOT call .ItemPickup.
                inv.clearContent();
                inv.setItem(40, new ItemStack(Items.APPLE, 1));
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, preBit | iadBit);
                consume[0] = 64;
                tryReenter[0] = true;
                ItemStack give64 = new ItemStack(Items.DIAMOND, 64);
                check(inv.add(give64), "i1322/bs: full consume returns true");
                check(give64.isEmpty() && inv.getItem(0).isEmpty(), "i1322/bs: full consume empties stack, skips inv");
                check(iadCalls[0] == 1 && preCalls[0] == 0
                    && seenKind[0] == CombatEntityCodec.PICKUP_KIND_ADDED
                    && seenEntity[0] == 0L && seenHash[0] == diaHash && seenSlot40[0] == appleHash,
                    "i1322/bs: full consume payload + live refresh");
                check(rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN) == gen0 + 1, "i1322/bs: gen bumped once");
                check(adv.triggerCalls == 1 && adv.awarded.equals(List.of("dia_64")),
                    "i1322/bs: full consume triggers INVENTORY_CHANGED(64), got " + adv.awarded);
                tryReenter[0] = false;

                // 3. Partial consume (20 of 50 diamonds): shrinks to 30, triggers INVENTORY_CHANGED(20),
                //    vanilla inserts remaining 30.
                iadCalls[0] = 0;
                adv.triggerCalls = 0;
                adv.awarded.clear();
                consume[0] = 20;
                ItemStack give50 = new ItemStack(Items.DIAMOND, 50);
                check(inv.add(give50), "i1322/bs: partial consume + vanilla insert returns true");
                check(give50.isEmpty() && inv.getItem(0).is(Items.DIAMOND) && inv.getItem(0).getCount() == 30,
                    "i1322/bs: remainder 30 inserted into slot 0");
                check(iadCalls[0] == 1 && adv.triggerCalls == 1 && adv.awarded.equals(List.of("dia_20")),
                    "i1322/bs: partial triggers INVENTORY_CHANGED(20), got " + adv.awarded);

                // 4. Partial consume when inventory is full: shrinks stack to remainder (30) and returns false.
                for (int i = 0; i < 36; i++) {
                    inv.setItem(i, new ItemStack(Items.STONE, 64));
                }
                iadCalls[0] = 0;
                adv.triggerCalls = 0;
                adv.awarded.clear();
                consume[0] = 20;
                ItemStack full50 = new ItemStack(Items.DIAMOND, 50);
                check(!inv.add(full50) && full50.getCount() == 30,
                    "i1322/bs: partial consume on full inv leaves 30 and returns false");
                check(adv.triggerCalls == 1 && adv.awarded.equals(List.of("dia_20")),
                    "i1322/bs: partial on full inv still triggers INVENTORY_CHANGED(20)");

                // 5. Suppressed inside ItemEntity.playerTouch (both with .ItemPickup and with .InventoryAdd-only!).
                inv.clearContent();
                inv.setItem(40, new ItemStack(Items.SHULKER_BOX, 1));
                iadCalls[0] = 0;
                preCalls[0] = 0;
                consume[0] = 64;
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, iadBit);
                net.minecraft.world.entity.item.ItemEntity ie1 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 3, 65, -4, new ItemStack(Items.DIAMOND, 5));
                check(Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ie1.getItem(), ie1, sp), "i1322/bs: ie add (iad-only)");
                check(iadCalls[0] == 0 && inv.getItem(0).getCount() == 5,
                    "i1322/bs: ItemEntity suppressed when only .InventoryAdd subscribed");
                setExtMask(rt, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, preBit | iadBit);
                net.minecraft.world.entity.item.ItemEntity ie2 =
                    new net.minecraft.world.entity.item.ItemEntity(level, 3, 65, -4, new ItemStack(Items.DIAMOND, 5));
                check(Mc264PickupAnvil.onItemEntityInventoryAdd(inv, ie2.getItem(), ie2, sp), "i1322/bs: ie add (both)");
                check(preCalls[0] == 1 && iadCalls[0] == 0 && inv.getItem(0).getCount() == 10,
                    "i1322/bs: ItemEntity fires .ItemPickup only, never .InventoryAdd");
                check(Mc264PickupAnvil.inventoryAddSuppressDepthForTest() == 0, "i1322/bs: depth restored after ie");

                // 6. Suppressed inside AbstractArrow.playerTouch (enter/exit) and restored cleanly after.
                Mc264PickupAnvil.enterArrowPlayerTouch();
                try {
                    check(inv.add(new ItemStack(Items.ARROW, 1)), "i1322/bs: arrow add");
                    check(iadCalls[0] == 0, "i1322/bs: suppressed inside arrow playerTouch");
                } finally {
                    Mc264PickupAnvil.exitArrowPlayerTouch();
                }
                check(Mc264PickupAnvil.inventoryAddSuppressDepthForTest() == 0, "i1322/bs: depth restored after arrow");

                // 7. Guards: empty stack, off-server-thread, removed player.
                check(!Mc264PickupAnvil.onInventoryAdd(inv, ItemStack.EMPTY), "i1322/bs: empty stack");
                srv.runningThread = new Thread("other-thread");
                check(!Mc264PickupAnvil.onInventoryAdd(inv, new ItemStack(Items.DIAMOND, 1)), "i1322/bs: off-thread");
                srv.runningThread = Thread.currentThread();
                setField(sp, net.minecraft.world.entity.Entity.class, "removalReason",
                    net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                check(!Mc264PickupAnvil.onInventoryAdd(inv, new ItemStack(Items.DIAMOND, 1)), "i1322/bs: removed player");
                setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
                check(iadCalls[0] == 0, "i1322/bs: guarded calls never dispatched");

                // 8. Over-consume clamped to stack count and seenSlot40 updated to shulker_box.
                consume[0] = 999;
                ItemStack s3 = new ItemStack(Items.DIAMOND, 3);
                check(inv.add(s3) && s3.isEmpty() && iadCalls[0] == 1 && seenSlot40[0] == boxHash,
                    "i1322/bs: post-guard normal add works and clamps");
                check(Mc264PickupAnvil.inventoryAddSuppressDepthForTest() == 0, "i1322/bs: final depth 0");
            } finally {
                activeField.set(null, prevActive);
                rt.shutdown();
            }
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }

            Path tmp = Files.createTempDirectory("marrow-pm4-anvil-bs-");
            try {
                StubAnvilBackend be = new StubAnvilBackend(NativeBackend.create());
                HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
                try {
                    check(rt.init(0L), "i901/bs: runtime init");
                    Mc264Adapter ad = new Mc264Adapter(rt);
                    ResultContainer resultSlots = new ResultContainer();
                    DataSlot cost = DataSlot.standalone();
                    long swordHash = Xxh64.hash("minecraft:diamond_sword");

                    // 1. Pass (null) returns -1 and leaves existing slot/cost untouched for vanilla.
                    resultSlots.setItem(0, new ItemStack(Items.IRON_SWORD));
                    cost.set(7);
                    check(Mc264PickupAnvil.applyAnvilEvalResult(ad, null, resultSlots, cost) == -1,
                        "i901/bs: pass returns -1");
                    check(resultSlots.getItem(0).is(Items.IRON_SWORD) && cost.get() == 7,
                        "i901/bs: pass leaves slot and cost unchanged");

                    // 2. Veto clears populated resultSlots[0], sets cost = 0, returns repairItemCountCost = 0,
                    //    and does not mark cost as a zero-cost pickup.
                    int vetoRc = Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, HostCoreRuntime.AnvilEvalResult.VETO, resultSlots, cost);
                    check(vetoRc == 0, "i901/bs: veto returns repairItemCountCost=0");
                    check(resultSlots.getItem(0).isEmpty(), "i901/bs: veto clears resultSlots[0]");
                    check(cost.get() == 0, "i901/bs: veto sets cost=0");
                    check(!Mc264PickupAnvil.isZeroCostAnvil(cost), "i901/bs: veto not in ZERO_COST_ANVILS");

                    // 3. Custom override populates output, cost, and repairItemCountCost.
                    int ovRc = Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, new HostCoreRuntime.AnvilEvalResult(swordHash, 0, 1, 4, 2), resultSlots, cost);
                    check(ovRc == 2, "i901/bs: override returns materialCost=2");
                    check(resultSlots.getItem(0).is(Items.DIAMOND_SWORD) && resultSlots.getItem(0).getCount() == 1,
                        "i901/bs: override sets diamond_sword");
                    check(cost.get() == 4, "i901/bs: override sets cost=4");
                    check(!Mc264PickupAnvil.isZeroCostAnvil(cost), "i901/bs: non-zero override not in ZERO_COST_ANVILS");

                    // 4. Zero-cost custom override marks ZERO_COST_ANVILS; subsequent veto clears it.
                    int zcRc = Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, new HostCoreRuntime.AnvilEvalResult(swordHash, 0, 1, 0, 1), resultSlots, cost);
                    check(zcRc == 1 && cost.get() == 0 && Mc264PickupAnvil.isZeroCostAnvil(cost),
                        "i901/bs: zero-cost override sets ZERO_COST_ANVILS");
                    int vetoAfterZc = Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, HostCoreRuntime.AnvilEvalResult.VETO, resultSlots, cost);
                    check(vetoAfterZc == 0 && resultSlots.getItem(0).isEmpty() && cost.get() == 0,
                        "i901/bs: veto after zero-cost clears output and cost");
                    check(!Mc264PickupAnvil.isZeroCostAnvil(cost),
                        "i901/bs: veto clears prior ZERO_COST_ANVILS entry");

                    // 5. Malformed non-veto records return -1 instead of clearing.
                    resultSlots.setItem(0, new ItemStack(Items.IRON_SWORD));
                    cost.set(3);
                    check(Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, new HostCoreRuntime.AnvilEvalResult(0L, 0, 1, 0, 0), resultSlots, cost) == -1,
                        "i901/bs: malformed zero-hash returns -1");
                    check(Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, new HostCoreRuntime.AnvilEvalResult(swordHash, 0, 0, 0, 0), resultSlots, cost) == -1,
                        "i901/bs: malformed zero-count returns -1");
                    check(resultSlots.getItem(0).is(Items.IRON_SWORD) && cost.get() == 3,
                        "i901/bs: malformed records leave slot unchanged");

                    // 6. Issue #1382: applyAnvilRenameCost (keep, 1, 0 -> ZERO_COST_ANVILS) & shouldShowAnvilCost.
                    cost.set(39);
                    Mc264PickupAnvil.setPendingAnvilAdjustForTest(new HostCoreRuntime.AnvilAdjust(0, -1));
                    Mc264PickupAnvil.applyAnvilRenameCost(cost);
                    check(cost.get() == 39 && !Mc264PickupAnvil.isZeroCostAnvil(cost),
                        "i1382/bs: rename_cost=-1 preserves vanilla cost");
                    Mc264PickupAnvil.setPendingAnvilAdjustForTest(new HostCoreRuntime.AnvilAdjust(-1, 1));
                    Mc264PickupAnvil.applyAnvilRenameCost(cost);
                    check(cost.get() == 1 && !Mc264PickupAnvil.isZeroCostAnvil(cost),
                        "i1382/bs: rename_cost=1 overrides cost");
                    Mc264PickupAnvil.setPendingAnvilAdjustForTest(new HostCoreRuntime.AnvilAdjust(-1, 0));
                    Mc264PickupAnvil.applyAnvilRenameCost(cost);
                    check(cost.get() == 0 && Mc264PickupAnvil.isZeroCostAnvil(cost),
                        "i1382/bs: rename_cost=0 sets cost=0 and marks ZERO_COST_ANVILS");
                    // Calling onAnvilCreateResult clears both PENDING_ANVIL_ADJUST and ZERO_COST_ANVILS.
                    check(Mc264PickupAnvil.onAnvilCreateResult(null, null, resultSlots, cost, "") == -1,
                        "i1382/bs: onAnvilCreateResult null player passes");
                    check(Mc264PickupAnvil.activeAnvilLimit() == 40 && !Mc264PickupAnvil.isZeroCostAnvil(cost),
                        "i1382/bs: onAnvilCreateResult clears pending adjust and ZERO_COST_ANVILS");

                    // shouldShowAnvilCost with a real 3-slot AbstractContainerMenu.
                    net.minecraft.world.SimpleContainer sc3 = new net.minecraft.world.SimpleContainer(3);
                    net.minecraft.world.inventory.AbstractContainerMenu stubMenu =
                        new net.minecraft.world.inventory.AbstractContainerMenu(null, 99) {
                            {
                                var sec = net.minecraft.world.inventory.Slot.Section.SECOND_INPUT;
                                addSlot(new net.minecraft.world.inventory.Slot(sc3, 0, 0, 0, sec));
                                addSlot(new net.minecraft.world.inventory.Slot(sc3, 1, 0, 0, sec));
                                addSlot(new net.minecraft.world.inventory.Slot(sc3, 2, 0, 0, sec));
                            }
                            @Override public ItemStack quickMoveStack(net.minecraft.world.entity.player.Player p, int i) { return ItemStack.EMPTY; }
                            @Override public boolean stillValid(net.minecraft.world.entity.player.Player p) { return true; }
                        };
                    check(!Mc264PickupAnvil.shouldShowAnvilCost(false, stubMenu),
                        "i1382/bs: empty slot 2 keeps Too Expensive in survival");
                    check(Mc264PickupAnvil.shouldShowAnvilCost(true, stubMenu),
                        "i1382/bs: creative returns true even when slot 2 empty");
                    sc3.setItem(2, new ItemStack(Items.DIAMOND_SWORD));
                    check(Mc264PickupAnvil.shouldShowAnvilCost(false, stubMenu),
                        "i1382/bs: populated slot 2 shows actual cost in survival");

                    // 7. Issue #1597: applyGrindstoneEvalResult, fail-closed remainder, applyGrindstoneTake, reset.
                    net.minecraft.world.entity.player.Inventory fakeInv =
                        new net.minecraft.world.entity.player.Inventory(null, new net.minecraft.world.entity.EntityEquipment());
                    net.minecraft.world.inventory.GrindstoneMenu gsMenu =
                        new net.minecraft.world.inventory.GrindstoneMenu(101, fakeInv);
                    // Confirm vanilla 26.4.1 mayPlace rejects plain BOOK and accepts damageable IRON_SWORD.
                    check(!gsMenu.getSlot(0).mayPlace(new ItemStack(Items.BOOK)), "i1597/bs: slot 0 rejects plain book");
                    check(!gsMenu.getSlot(1).mayPlace(new ItemStack(Items.BOOK)), "i1597/bs: slot 1 rejects plain book");
                    check(gsMenu.getSlot(0).mayPlace(new ItemStack(Items.IRON_SWORD)), "i1597/bs: slot 0 accepts sword");
                    long elytraHash = Mc264PortBeOps.itemHashOf(Items.ELYTRA);
                    long chestHash = Mc264PortBeOps.itemHashOf(Items.IRON_CHESTPLATE);
                    net.minecraft.world.Container gsRes = gsMenu.getSlot(2).container;
                    net.minecraft.world.Container gsRepair = gsMenu.getSlot(0).container;
                    gsRepair.setItem(0, new ItemStack(Items.ELYTRA));
                    gsRepair.setItem(1, new ItemStack(Items.IRON_SWORD));
                    // Bad remainder hash fails closed without overwriting resultSlots or staging override.
                    gsRes.setItem(0, new ItemStack(Items.IRON_SWORD));
                    check(!Mc264PickupAnvil.applyGrindstoneEvalResult(
                        ad, gsMenu,
                        new HostCoreRuntime.GrindstoneEvalResult(elytraHash, 0, 1, 0, 0xDEAD_BEEF_CAFE_0001L, 0, 1, 0L, 0, 0),
                        gsRes), "i1597/bs: unknown rem_top fails closed");
                    check(gsRes.getItem(0).is(Items.IRON_SWORD) && !Mc264PickupAnvil.hasGrindstoneOverrideForTest(gsMenu),
                        "i1597/bs: failed apply leaves result unchanged and no override");
                    // Valid split: result = ELYTRA, rem_top = IRON_CHESTPLATE, rem_bottom = EMPTY, xp = 0.
                    check(Mc264PickupAnvil.applyGrindstoneEvalResult(
                        ad, gsMenu,
                        new HostCoreRuntime.GrindstoneEvalResult(elytraHash, 0, 1, 0, chestHash, 0, 1, 0L, 0, 0),
                        gsRes), "i1597/bs: valid split applied");
                    check(gsRes.getItem(0).is(Items.ELYTRA) && Mc264PickupAnvil.hasGrindstoneOverrideForTest(gsMenu),
                        "i1597/bs: result set and override staged");
                    // Veto clears result slot and staged override.
                    check(Mc264PickupAnvil.applyGrindstoneEvalResult(
                        ad, gsMenu, HostCoreRuntime.GrindstoneEvalResult.VETO, gsRes), "i1597/bs: veto applied");
                    check(gsRes.getItem(0).isEmpty() && !Mc264PickupAnvil.hasGrindstoneOverrideForTest(gsMenu),
                        "i1597/bs: veto clears result and override");
                    // applyGrindstoneTake writes rem_top and rem_bottom into repairSlots 0 and 1.
                    Mc264PickupAnvil.applyGrindstoneTake(
                        gsMenu, net.minecraft.world.inventory.ContainerLevelAccess.NULL, gsRepair,
                        new Mc264PickupAnvil.GrindstoneOverride(0, new ItemStack(Items.IRON_CHESTPLATE), ItemStack.EMPTY));
                    check(gsRepair.getItem(0).is(Items.IRON_CHESTPLATE) && gsRepair.getItem(1).isEmpty(),
                        "i1597/bs: take writes rem_top and clears slot 1");
                    // onGrindstoneRemoved and reset clear staged overrides.
                    Mc264PickupAnvil.putGrindstoneOverrideForTest(gsMenu,
                        new Mc264PickupAnvil.GrindstoneOverride(-1, ItemStack.EMPTY, ItemStack.EMPTY));
                    check(Mc264PickupAnvil.hasGrindstoneOverrideForTest(gsMenu), "i1597/bs: staged before removed");
                    Mc264PickupAnvil.onGrindstoneRemoved(gsMenu);
                    check(!Mc264PickupAnvil.hasGrindstoneOverrideForTest(gsMenu), "i1597/bs: cleared on removed");
                    Mc264PickupAnvil.putGrindstoneOverrideForTest(gsMenu,
                        new Mc264PickupAnvil.GrindstoneOverride(5, ItemStack.EMPTY, ItemStack.EMPTY));
                    Mc264PickupAnvil.reset();
                    check(!Mc264PickupAnvil.hasGrindstoneOverrideForTest(gsMenu), "i1597/bs: cleared on reset");
                    check(Mc264PickupAnvil.computeVanillaGrindstoneXpMin(
                        new ItemStack(Items.IRON_SWORD), ItemStack.EMPTY) == 0, "i1597/bs: unenchanted xp min 0");
                } finally {
                    rt.shutdown();
                }
                runIssue1290PickupChecks(tmp);
                runIssue1320RefreshChecks(tmp);
                runIssue1321AdvancementChecks(tmp, reloadable);
                runIssue1322InventoryAddChecks(tmp, reloadable);
            } finally {
                deleteDir(tmp);
            }
        }
    }

    private static final class StubAnvilBackend implements NativeBackend {
        private final NativeBackend delegate;
        LongToIntFunction onDispatch = hookBit -> 0;

        StubAnvilBackend(NativeBackend delegate) {
            this.delegate = delegate;
        }

        @Override public String backendName() { return delegate.backendName(); }
        @Override public long hostCapBit() { return delegate.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        private final java.util.concurrent.ConcurrentHashMap<Long, OffHeapRegion> regions =
            new java.util.concurrent.ConcurrentHashMap<>();
        private final ThreadLocal<OffHeapRegion> activeFrame = new ThreadLocal<>();
        OffHeapRegion currentFrame() { return activeFrame.get(); }
        @Override public OffHeapRegion allocAligned(long bytes, long align) {
            OffHeapRegion r = delegate.allocAligned(bytes, align);
            if (r != null && r.address() != 0L) regions.put(r.address(), r);
            return r;
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) {
            OffHeapRegion prev = activeFrame.get();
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