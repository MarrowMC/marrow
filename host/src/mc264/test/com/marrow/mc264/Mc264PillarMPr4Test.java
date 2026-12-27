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
        check(HudPhaseCodec.SUPPRESS_VALID_MASK == 0x3FFFF, "SUPPRESS_VALID_MASK == 0x3FFFF");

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

        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            System.out.println("[Mc264PillarMPr4Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarMPr4Test] PASS (" + checks + " checks; bootstrap skipped on compile-only CP)");
        }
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
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.syncHooksMask();
                Mc264Adapter ad = new Mc264Adapter(rt);

                List<CapturedTaken> takenEvents = new java.util.ArrayList<>();
                final int[] preCalls = { 0 };
                final int[] preConsume = { 0 };
                be.onDispatch = hb -> {
                    if (hb == preWord) {
                        preCalls[0]++;
                        if (preConsume[0] > 0) {
                            rt.hostFrame().putInt(HostAbi.HF_COMBAT_LOOT_MAILBOX + 64L, preConsume[0]);
                        }
                        return 0;
                    }
                    if (hb == srvWord) {
                        takenEvents.add(readMpt1(rt.hostFrame(), HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN));
                        return HostAbi.OUT_CANCEL_EVENT;
                    }
                    if (hb == cliWord) {
                        takenEvents.add(readMpt1(rt.hostFrame(), HostCoreRuntime.EXT_HOOK_ID_CLIENT_ITEM_PICKUP));
                        return HostAbi.OUT_CANCEL_EVENT;
                    }
                    return 0;
                };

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
                } finally {
                    rt.shutdown();
                }
                runIssue1290PickupChecks(tmp);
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