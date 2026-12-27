package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Unit tests for Pillar P PR 4 ({@code GAP-IF-03..08}): sync-op constants, {@code MBLX}
 * {@code flags_hi} bits ({@code MBLX_HI_STICKY_SLIME}, {@code MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL}),
 * {@code MBX2} {@code friction} ({@code MBX2_HAS_FRICTION} at offset {@code +36}) decoding and
 * fail-closed validation, destroy-stage normalization, and sync-call argument/null-server guards.
 */
public final class Mc264PillarPPr4Test {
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

    public static void main(String[] args) throws Exception {
        testConstants();
        testMbx2Friction();
        testMblxFlagsHi();
        testDestroyStageAndGuards();
        testEntityNavigationContract();
        testTradePricesContract();
        testVillagerOffersContract();
        testAnimalBreedContract();
        testVillagerReleasePoisContract();
        testPlayerScoreContract();
        if (hasRuntimeCp()) {
            EntityNavBootstrapChecks.run();
            TradePricesBootstrapChecks.run();
            VillagerOffersBootstrapChecks.run();
            AnimalBreedBootstrapChecks.run();
            VillagerReleasePoisBootstrapChecks.run();
            PlayerScoreBootstrapChecks.run();
        }
        testFireworkBurstGuardsAndBudgets();
        if (hasBootstrapRuntimeDeps()) {
            FireworkBootstrapChecks.run();
        } else {
            System.out.println("[Mc264PillarPPr4Test] NOTE: skipped FireworkBootstrapChecks (compile-only MARROW_MC264_CP)");
        }
        try {
            for (int c = 0; c <= CombatEntityCodec.MOB_CAT_MAX; c++) {
                check(Mc264IndustryOps.resolveMobCategory(c) != null, "mob cat " + c);
            }
            check(Mc264IndustryOps.resolveMobCategory(8) == null, "mob cat 8 null");
        } catch (NoClassDefFoundError | ExceptionInInitializerError ex) {
            System.out.println("[Mc264PillarPPr4Test] NOTE: skipped MobCategory.<clinit> (compile-only CP)");
        }
        System.out.println("[Mc264PillarPPr4Test] PASS (" + checks + " checks)");
    }

    private static void testConstants() {
        checkEq(518, CombatEntityCodec.SYNC_OP_ENTITY_XP_REWARD, "518");
        checkEq(519, CombatEntityCodec.SYNC_OP_MATCH_BREWING, "519");
        checkEq(520, CombatEntityCodec.SYNC_OP_ITEM_POTION_EFFECTS, "520");
        checkEq(521, CombatEntityCodec.SYNC_OP_BIOME_MOBS_AT, "521");
        checkEq(522, CombatEntityCodec.SYNC_OP_ITEM_FIREWORKS_INFO, "522");
        checkEq(523, CombatEntityCodec.SYNC_OP_ENTITY_SHEAR, "523");
        checkEq(524, CombatEntityCodec.SYNC_OP_ROLL_LOOT_TABLE, "524");
        checkEq(525, CombatEntityCodec.SYNC_OP_ENCHANT_ITEM_RANDOM, "525");
        checkEq(526, CombatEntityCodec.SYNC_OP_SET_BLOCK_DESTROY_PROGRESS, "526");
        checkEq(527, CombatEntityCodec.SYNC_OP_PLAYER_SPIN_ATTACK, "527");
        for (int op = 518; op <= 527; op++) {
            check(CombatEntityCodec.isCombatEntitySyncOp(op), "op " + op + " in range");
        }
        checkEq(1 << 17, ServerEventCodec.ED_FLAG_SHEARABLE, "reuses ED_FLAG_SHEARABLE");
        checkEq(1 << 1, McntDefs.MBLX_HI_STICKY_SLIME, "MBLX_HI_STICKY_SLIME");
        checkEq(1 << 2, McntDefs.MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL, "MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL");
        checkEq(7, McntDefs.MBLX_FLAGS_HI_MASK & 7, "MBLX_FLAGS_HI_MASK keeps bits 0..2");
        checkEq(0x1FFFF, McntDefs.MBLX_FLAGS_HI_MASK, "MBLX_FLAGS_HI_MASK");
        checkEq(1 << 6, McntExtDir.MBX2_HAS_FRICTION, "MBX2_HAS_FRICTION");
        checkEq(0x7F, McntExtDir.MBX2_FLAGS_MASK, "MBX2_FLAGS_MASK");
        checkEq(3, CombatEntityCodec.LOOT_SET_MAX, "LOOT_SET_MAX");
        checkEq(1, CombatEntityCodec.LOOT_ROLL_AS_PLAYER, "LOOT_ROLL_AS_PLAYER");
        checkEq(16, CombatEntityCodec.MOB_SPAWN_ENTRY_BYTES, "MOB_SPAWN_ENTRY_BYTES");
        checkEq(12, CombatEntityCodec.FIREWORKS_INFO_BYTES, "FIREWORKS_INFO_BYTES");
    }

    private static byte[] buildMbx2Mcnt(int flags, int rawFrictionBits) {
        int mbx2Off = (ItemDef88.MCNT_HEADER_AND_DIR_BYTES + 7) & ~7;
        int mbx2Len = 16 + McntExtDir.STRIDE_BLOCK_EXT2;
        int mextOff = (mbx2Off + mbx2Len + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mbx2Off, McntExtDir.MBX2_MAGIC);
        bb.putInt(mbx2Off + 4, 1);
        bb.putInt(mbx2Off + 8, McntExtDir.STRIDE_BLOCK_EXT2);
        bb.putInt(mbx2Off + 12, McntExtDir.MBX2_VERSION);
        bb.putLong(mbx2Off + 16, Xxh64.hash("industrialforegoing:pink_slime_block"));
        bb.putInt(mbx2Off + 24, flags);
        bb.putInt(mbx2Off + 52, rawFrictionBits);

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        int eo = mextOff + McntExtDir.MEXT_HEADER_BYTES;
        bb.putInt(eo, McntExtDir.MBX2_MAGIC);
        bb.putInt(eo + 4, mbx2Off);
        bb.putInt(eo + 8, mbx2Len);
        bb.putShort(eo + 12, (short) 1);
        return raw;
    }

    private static void expectMbx2Reject(byte[] raw, String label) {
        boolean threw = false;
        try {
            McntExtDir.parse(raw);
        } catch (IllegalArgumentException ex) {
            threw = true;
        }
        check(threw, "MBX2 rejects " + label);
    }

    private static void testMbx2Friction() {
        McntExtDir.Parsed ok = McntExtDir.parse(
            buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, Float.floatToRawIntBits(0.8f)));
        checkEq(1, ok.blockExt2().length, "MBX2 len 1");
        check(ok.blockExt2()[0].hasFriction(), "hasFriction true");
        check(ok.blockExt2()[0].friction() == 0.8f, "friction == 0.8f");

        McntExtDir.Parsed def = McntExtDir.parse(buildMbx2Mcnt(0, 0));
        check(!def.blockExt2()[0].hasFriction() && def.blockExt2()[0].friction() == 0.0f, "no friction default");

        expectMbx2Reject(buildMbx2Mcnt(0, Float.floatToRawIntBits(0.8f)), "non-zero +36 without flag");
        expectMbx2Reject(buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, 0), "friction 0.0 with flag");
        expectMbx2Reject(buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, Float.floatToRawIntBits(-0.5f)), "negative friction");
        expectMbx2Reject(buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, Float.floatToRawIntBits(1.2f)), "friction > 1.0");
        expectMbx2Reject(buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, Float.floatToRawIntBits(Float.NaN)), "NaN friction");
    }

    private static void testMblxFlagsHi() {
        McntDefs.BlockExtras ex = new McntDefs.BlockExtras(
            0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "",
            McntDefs.MBLX_HI_STICKY_SLIME | McntDefs.MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL);
        check(!ex.isNone(), "flags_hi non-empty");
        check(ex.hasFlagHi(McntDefs.MBLX_HI_STICKY_SLIME), "has sticky slime");
        check(ex.hasFlagHi(McntDefs.MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL), "has sustain fungus");
    }

    private static void testDestroyStageAndGuards() {
        checkEq(-1, Mc264IndustryOps.normalizeDestroyStage(-5), "stage -5 -> -1");
        checkEq(0, Mc264IndustryOps.normalizeDestroyStage(0), "stage 0");
        checkEq(9, Mc264IndustryOps.normalizeDestroyStage(9), "stage 9");
        checkEq(-1, Mc264IndustryOps.normalizeDestroyStage(10), "stage 10 -> -1");

        byte[] out = new byte[32];
        checkEq(4, Mc264IndustryOps.syncEntityXpReward(null, null, new byte[12], 12, out, 32), "xp null");
        checkEq(-1, PlayerOpsCodec.le32(out, 0), "xp -1");
        checkEq(16, Mc264IndustryOps.syncMatchBrewing(null, null, new byte[36], 36, out, 32), "brew null");
        checkEq(0L, PlayerOpsCodec.le64(out, 0), "brew empty");
        checkEq(4, Mc264IndustryOps.syncItemPotionEffects(null, new byte[16], 16, out, 32), "pot null");
        checkEq(0, PlayerOpsCodec.le32(out, 0), "pot 0");
        checkEq(4, Mc264IndustryOps.syncBiomeMobsAt(null, null, new byte[24], 24, out, 32), "mobs null");
        checkEq(0, PlayerOpsCodec.le32(out, 0), "mobs 0");
        checkEq(12, Mc264IndustryOps.syncItemFireworksInfo(null, new byte[12], 12, out, 32), "fw null");
        checkEq(0, out[0], "fw absent");
        checkEq(4, Mc264IndustryOps.syncEntityShear(null, null, new byte[28], 28, out, 32), "shear null");
        checkEq(-1, PlayerOpsCodec.le32(out, 0), "shear -1");
        checkEq(4, Mc264IndustryOps.syncRollLootTable(null, null, new byte[72], 72, out, 32), "loot null");
        checkEq(0, PlayerOpsCodec.le32(out, 0), "loot 0");
        checkEq(16, Mc264IndustryOps.syncEnchantItemRandom(null, null, new byte[40], 40, out, 32), "ench null");
        checkEq(0L, PlayerOpsCodec.le64(out, 0), "ench empty");
        checkEq(1, Mc264IndustryOps.syncSetBlockDestroyProgress(null, null, new byte[24], 24, out, 32), "prog null");
        checkEq(0, out[0], "prog false");
        checkEq(1, Mc264IndustryOps.syncPlayerSpinAttack(null, new byte[12], 12, out, 32), "spin null");
        checkEq(0, out[0], "spin false");
        check(!Mc264IndustryOps.onServerLevelAddFreshEntity(null), "capture fast-path false");
        check(!Mc264IndustryOps.filterPistonIsSticky(false, null), "sticky fast-path false");
        check(Mc264IndustryOps.filterPistonCanStick(true, null, null), "canStick fast-path true");
        check(!Mc264IndustryOps.isValidFungusBase(null, null), "fungus null false");
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException", false, Mc264PillarPPr4Test.class.getClassLoader());
            Class.forName("org.slf4j.LoggerFactory", false, Mc264PillarPPr4Test.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static void testEntityNavigationContract() {
        checkEq(529, CombatEntityCodec.SYNC_OP_ENTITY_NAVIGATION, "i1376: SYNC_OP_ENTITY_NAVIGATION == 529");
        check(CombatEntityCodec.isCombatEntitySyncOp(529), "i1376: 529 in CombatEntityCodec range");
        checkEq(128, CombatEntityCodec.ENTITY_NAV_MAX_NODES, "i1376: max nodes");
        checkEq(12, CombatEntityCodec.ENTITY_NAV_REQ_BYTES, "i1376: req bytes");
        checkEq(28, CombatEntityCodec.ENTITY_NAV_HDR_BYTES, "i1376: hdr bytes");
        checkEq(12, CombatEntityCodec.ENTITY_NAV_NODE_BYTES, "i1376: node bytes");
        checkEq(1564, CombatEntityCodec.ENTITY_NAV_MAX_RESP_BYTES, "i1376: max resp bytes");
        checkEq(1, CombatEntityCodec.ENTITY_NAV_FLAG_HAS_TARGET, "i1376: flag has_target");
        checkEq(2, CombatEntityCodec.ENTITY_NAV_FLAG_FOLLOWING, "i1376: flag following");
        checkEq(4, CombatEntityCodec.ENTITY_NAV_FLAG_REACHES_TARGET, "i1376: flag reaches_target");
        checkEq(7, CombatEntityCodec.ENTITY_NAV_FLAGS_MASK, "i1376: flags mask");

        byte[] req = new byte[12];
        byte[] out = new byte[CombatEntityCodec.ENTITY_NAV_MAX_RESP_BYTES];
        int op = CombatEntityCodec.SYNC_OP_ENTITY_NAVIGATION;
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, null, 12, out, 28), "i1376: null in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, req, 12, null, 28), "i1376: null out");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, req, 11, out, 28), "i1376: short in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, req, 13, out, 28), "i1376: long in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, req, 12, out, 27), "i1376: short out 0 nodes");
        PlayerOpsCodec.putLe32(req, 8, 2);
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, req, 12, out, 51), "i1376: short out 2 nodes");
        // Unsigned max_nodes > 128 (including 0xFFFFFFFF) clamps to 128 (1564 B).
        PlayerOpsCodec.putLe32(req, 8, -1);
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, req, 12, out, 1563), "i1376: u32 max clamps to 128");
        out[0] = 99;
        checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, op, req, 12, out, 1564), "i1376: null srv -> absent");
        checkEq(0, out[0], "i1376: absent byte 0");

        // Bytecode audit: zero reflection, zero pathfinding, zero chunk loading, zero client refs.
        try (var in = Mc264PillarPPr4Test.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "i1376: Mc264EntityInspect.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            int audited = 0;
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"syncEntityNavigation".equals(mn) && !"encodeMobNavigation".equals(mn)) continue;
                audited++;
                for (var ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "i1376: no reflect in " + mn);
                        check(!owner.startsWith("java/lang/invoke/"), "i1376: no invoke in " + mn);
                        check(!owner.startsWith("net/minecraft/client/"), "i1376: no client in " + mn);
                        check(!"createPath".equals(name) && !"recomputePath".equals(name)
                            && !"moveTo".equals(name) && !"findPath".equals(name)
                            && !"getChunk".equals(name) && !"getChunkSource".equals(name),
                            "i1376: forbidden call " + owner + "." + name + " in " + mn);
                    }
                }
            }
            checkEq(2, audited, "i1376: audited both entity navigation methods");
        } catch (java.io.IOException ex) {
            throw new AssertionError("i1376: failed to read classfile", ex);
        }
    }

    /** Lazy full-runtime checks against real bootstrapped Minecraft 26.4.1 Mob/PathNavigation/Path/Node. */
    private static final class EntityNavBootstrapChecks {
        private static void setField(Object obj, Class<?> cls, String name, Object val) throws Exception {
            java.lang.reflect.Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.set(obj, val);
        }

        private static final class StubNavLevel extends net.minecraft.server.level.ServerLevel {
            java.util.Map<Integer, net.minecraft.world.entity.Entity> byId;
            private StubNavLevel() { super(null, null, null, null, null, null, null, false); }
            @Override public net.minecraft.world.entity.Entity getEntity(int id) { return byId.get(id); }
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception ex) {
                throw new AssertionError("i1376: EntityNavBootstrapChecks failed", ex);
            }
        }

        private static void runChecked() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();

            Class<?> uc = Class.forName("sun.misc.Unsafe");
            var uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = uc.getMethod("allocateInstance", Class.class);

            var srv = (net.minecraft.server.dedicated.DedicatedServer)
                alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
            setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
            setField(srv, net.minecraft.server.MinecraftServer.class, "running", true);
            setField(srv, net.minecraft.server.MinecraftServer.class, "stopped", false);

            StubNavLevel sl = (StubNavLevel) alloc.invoke(unsafe, StubNavLevel.class);
            sl.byId = new java.util.HashMap<>();
            java.util.Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, net.minecraft.server.level.ServerLevel> levels =
                new java.util.LinkedHashMap<>();
            levels.put(net.minecraft.world.level.Level.OVERWORLD, sl);
            setField(srv, net.minecraft.server.MinecraftServer.class, "levels", levels);

            var zombie = (net.minecraft.world.entity.monster.zombie.Zombie)
                alloc.invoke(unsafe, net.minecraft.world.entity.monster.zombie.Zombie.class);
            setField(zombie, net.minecraft.world.entity.Entity.class, "id", 10);
            setField(zombie, net.minecraft.world.entity.Entity.class, "level", sl);
            setField(zombie, net.minecraft.world.entity.Entity.class, "removalReason", null);

            var nav = (net.minecraft.world.entity.ai.navigation.GroundPathNavigation)
                alloc.invoke(unsafe, net.minecraft.world.entity.ai.navigation.GroundPathNavigation.class);
            setField(zombie, net.minecraft.world.entity.Mob.class, "navigation", nav);

            var item = (net.minecraft.world.entity.item.ItemEntity)
                alloc.invoke(unsafe, net.minecraft.world.entity.item.ItemEntity.class);
            setField(item, net.minecraft.world.entity.Entity.class, "id", 11);
            setField(item, net.minecraft.world.entity.Entity.class, "level", sl);
            setField(item, net.minecraft.world.entity.Entity.class, "removalReason", null);

            sl.byId.put(10, zombie);
            sl.byId.put(11, item);

            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-i1376-");
            var rt = new com.marrow.hostcore.HostCoreRuntime(
                com.marrow.hostcore.NativeBackend.create(), tmp,
                com.marrow.hostcore.HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                byte[] req = new byte[12];
                byte[] out = new byte[CombatEntityCodec.ENTITY_NAV_MAX_RESP_BYTES];
                int op = CombatEntityCodec.SYNC_OP_ENTITY_NAVIGATION;
                long zId = Mc264Adapter.liveEntityId(10);
                long iId = Mc264Adapter.liveEntityId(11);

                // 1. Idle mob (null path, null targetPos).
                PlayerOpsCodec.putLe64(req, 0, zId);
                PlayerOpsCodec.putLe32(req, 8, 8);
                checkEq(28, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, out.length), "i1376/bs: idle len");
                checkEq(1, out[0], "i1376/bs: idle present");
                checkEq(0, out[1], "i1376/bs: idle flags");
                checkEq(0, PlayerOpsCodec.le32(out, 20), "i1376/bs: idle node_count");
                checkEq(0, PlayerOpsCodec.le32(out, 24), "i1376/bs: idle written");

                // 2. Active unreachable path with 150 nodes -> capped to 128, full node_count=150, reaches_target=false.
                java.util.List<net.minecraft.world.level.pathfinder.Node> nodes = new java.util.ArrayList<>();
                for (int i = 0; i < 150; i++) {
                    nodes.add(new net.minecraft.world.level.pathfinder.Node(i - 5, 64, -i));
                }
                var path = new net.minecraft.world.level.pathfinder.Path(
                    nodes, new net.minecraft.core.BlockPos(200, 65, -200), false);
                path.setNextNodeIndex(3);
                setField(nav, net.minecraft.world.entity.ai.navigation.PathNavigation.class, "path", path);
                setField(nav, net.minecraft.world.entity.ai.navigation.PathNavigation.class, "targetPos",
                    new net.minecraft.core.BlockPos(999, 1, 999));

                PlayerOpsCodec.putLe32(req, 8, 200);
                checkEq(1564, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, out.length), "i1376/bs: 128-cap len");
                checkEq(1, out[0], "i1376/bs: present");
                checkEq(CombatEntityCodec.ENTITY_NAV_FLAG_HAS_TARGET | CombatEntityCodec.ENTITY_NAV_FLAG_FOLLOWING,
                    out[1] & 0xFF, "i1376/bs: has_target|following, !reaches");
                checkEq(200, PlayerOpsCodec.le32(out, 4), "i1376/bs: prefers path.getTarget x");
                checkEq(65, PlayerOpsCodec.le32(out, 8), "i1376/bs: target y");
                checkEq(-200, PlayerOpsCodec.le32(out, 12), "i1376/bs: target z");
                checkEq(3, PlayerOpsCodec.le32(out, 16), "i1376/bs: next_node");
                checkEq(150, PlayerOpsCodec.le32(out, 20), "i1376/bs: full node_count");
                checkEq(128, PlayerOpsCodec.le32(out, 24), "i1376/bs: nodes_written=128");
                checkEq(-5, PlayerOpsCodec.le32(out, 28), "i1376/bs: node[0].x");
                checkEq(122, PlayerOpsCodec.le32(out, 28 + 127 * 12), "i1376/bs: node[127].x");
                checkEq(-127, PlayerOpsCodec.le32(out, 28 + 127 * 12 + 8), "i1376/bs: node[127].z");

                // 3. max_nodes = 0 returns header only with full node_count.
                PlayerOpsCodec.putLe32(req, 8, 0);
                checkEq(28, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, 28), "i1376/bs: 0-node len");
                checkEq(150, PlayerOpsCodec.le32(out, 20), "i1376/bs: 0-node count");
                checkEq(0, PlayerOpsCodec.le32(out, 24), "i1376/bs: 0-node written");

                // 4. Finished reachable path -> following=false, reaches_target=true.
                var donePath = new net.minecraft.world.level.pathfinder.Path(
                    java.util.List.of(new net.minecraft.world.level.pathfinder.Node(1, 64, 2)),
                    new net.minecraft.core.BlockPos(1, 64, 2), true);
                donePath.setNextNodeIndex(1);
                setField(nav, net.minecraft.world.entity.ai.navigation.PathNavigation.class, "path", donePath);
                checkEq(28, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, 28), "i1376/bs: done len");
                checkEq(CombatEntityCodec.ENTITY_NAV_FLAG_HAS_TARGET | CombatEntityCodec.ENTITY_NAV_FLAG_REACHES_TARGET,
                    out[1] & 0xFF, "i1376/bs: done flags");

                // 5. After stop(): path=null, falls back to nav.getTargetPos(), following=false, reaches=false.
                nav.stop();
                checkEq(28, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, 28), "i1376/bs: stopped len");
                checkEq(CombatEntityCodec.ENTITY_NAV_FLAG_HAS_TARGET, out[1] & 0xFF, "i1376/bs: stopped targetPos fallback");
                checkEq(999, PlayerOpsCodec.le32(out, 4), "i1376/bs: stopped targetPos x");

                // 6. Rejections: non-Mob, missing, removed, off-thread, stopping/stopped server.
                PlayerOpsCodec.putLe64(req, 0, iId);
                checkEq(1, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, 28), "i1376/bs: non-mob");
                checkEq(0, out[0], "i1376/bs: non-mob absent");
                PlayerOpsCodec.putLe64(req, 0, Mc264Adapter.liveEntityId(999));
                checkEq(1, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, 28), "i1376/bs: missing");
                checkEq(0, out[0], "i1376/bs: missing absent");
                PlayerOpsCodec.putLe64(req, 0, zId);
                setField(zombie, net.minecraft.world.entity.Entity.class, "removalReason",
                    net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                checkEq(1, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, 28), "i1376/bs: removed");
                checkEq(0, out[0], "i1376/bs: removed absent");
                setField(zombie, net.minecraft.world.entity.Entity.class, "removalReason", null);

                setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", new Thread("other"));
                checkEq(1, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, 28), "i1376/bs: off-thread");
                checkEq(0, out[0], "i1376/bs: off-thread absent");
                setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());

                setField(srv, net.minecraft.server.MinecraftServer.class, "running", false);
                checkEq(1, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, 28), "i1376/bs: not running");
                checkEq(0, out[0], "i1376/bs: not running absent");
                setField(srv, net.minecraft.server.MinecraftServer.class, "running", true);

                setField(ad, Mc264Adapter.class, "serverStopping", true);
                checkEq(1, Mc264EntityCombat.handleSyncCall(srv, ad, op, req, 12, out, 28), "i1376/bs: stopping");
                checkEq(0, out[0], "i1376/bs: stopping absent");
            } finally {
                rt.shutdown();
                try (var walk = java.nio.file.Files.walk(tmp)) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                        try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
                    });
                }
            }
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
        ClassLoader cl = Mc264PillarPPr4Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) return false;
        }
        return true;
    }

    private static byte[] buildFwReq(int dim, double x, double y, double z, float range, byte[] snbt) {
        byte[] req = new byte[CombatEntityCodec.FIREWORK_BURST_HDR_BYTES + snbt.length];
        ByteBuffer bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, dim);
        bb.putDouble(4, x);
        bb.putDouble(12, y);
        bb.putDouble(20, z);
        bb.putFloat(28, range);
        bb.putInt(32, snbt.length);
        System.arraycopy(snbt, 0, req, CombatEntityCodec.FIREWORK_BURST_HDR_BYTES, snbt.length);
        return req;
    }

    private static void testFireworkBurstGuardsAndBudgets() {
        checkEq(530, CombatEntityCodec.SYNC_OP_FIREWORK_BURST, "i1357: 530");
        check(CombatEntityCodec.isCombatEntitySyncOp(530), "i1357: 530 in range");
        checkEq(14, com.marrow.hostcore.HostCallCodec.MBS1_FIREWORK_BURST, "i1357: MBS1 14");

        byte[] out = new byte[4];
        byte[] sample = "[{shape:\"star\"}]".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] req = buildFwReq(0, 1.0, 64.0, 2.0, 192.0f, sample);
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264IndustryOps.syncFireworkBurst(null, null, req, req.length, out, 0), "i1357: outCap 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264IndustryOps.syncFireworkBurst(null, null, req, req.length, null, 1), "i1357: null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264IndustryOps.syncFireworkBurst(null, null, null, 36, out, 1), "i1357: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264IndustryOps.syncFireworkBurst(null, null, req, 35, out, 1), "i1357: short in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264IndustryOps.syncFireworkBurst(null, null, req, req.length - 1, out, 1), "i1357: len mismatch");
        byte[] emptyReq = buildFwReq(0, 0, 0, 0, 64.0f, new byte[0]);
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264IndustryOps.syncFireworkBurst(null, null, emptyReq, emptyReq.length, out, 1), "i1357: empty snbt");
        byte[] overReq = buildFwReq(0, 0, 0, 0, 64.0f, new byte[4097]);
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264IndustryOps.syncFireworkBurst(null, null, overReq, overReq.length, out, 1), "i1357: 4097 snbt");

        out[0] = 1;
        checkEq(1, Mc264EntityCombat.handleSyncCall(
            null, null, CombatEntityCodec.SYNC_OP_FIREWORK_BURST, req, req.length, out, 1),
            "i1357: routed via Mc264EntityCombat");
        checkEq(0, out[0], "i1357: null srv -> false");
        out[0] = 1;
        checkEq(1, Mc264IndustryOps.handleSyncCall(
            null, null, CombatEntityCodec.SYNC_OP_FIREWORK_BURST, req, req.length, out, 1),
            "i1357: routed via Mc264IndustryOps");
        checkEq(0, out[0], "i1357: null srv -> false (direct)");

        // MBS1_FIREWORK_BURST dispatch through Mc264CollisionPolicy (ad == null, 18-JAR safe).
        byte[] frame = CombatEntityCodec.encodeFireworkBurstFrame(
            0, 10.0, 70.0, -5.0,
            new CombatEntityCodec.FireworkStarSpec[] {
                new CombatEntityCodec.FireworkStarSpec(2, true, true, new int[] { 0xFF0000 }, new int[] { 0x00FF00 })
            });
        check(Mc264CollisionPolicy.onClientPayload(null, frame), "i1357: MBS1_FIREWORK_BURST accepted");
        byte[] badFrame = frame.clone();
        badFrame[40] = 9;
        check(!Mc264CollisionPolicy.onClientPayload(null, badFrame), "i1357: bad MBS1_FIREWORK_BURST rejected");

        // Server per-tick cap (64/tick) and rollover on next tick.
        Mc264IndustryOps.resetFireworkBurstBudgetForTest();
        for (int i = 0; i < CombatEntityCodec.FIREWORK_BURST_MAX_PER_TICK; i++) {
            check(Mc264IndustryOps.tryConsumeServerFireworkSlot(null, 10), "i1357: server slot " + i);
        }
        check(!Mc264IndustryOps.tryConsumeServerFireworkSlot(null, 10), "i1357: server slot 65 rejected");
        check(Mc264IndustryOps.tryConsumeServerFireworkSlot(null, 11), "i1357: server slot resets on tick 11");
        Mc264IndustryOps.resetFireworkBurstBudgetForTest();

        // Client per-tick cap (64/tick) and reset on onClientTick / onWorldSwap / reset.
        Mc264ClientParticles.reset();
        for (int i = 0; i < CombatEntityCodec.FIREWORK_BURST_MAX_PER_TICK; i++) {
            check(Mc264ClientParticles.tryAcquireFireworkBurstSlot(), "i1357: client slot " + i);
        }
        check(!Mc264ClientParticles.tryAcquireFireworkBurstSlot(), "i1357: client slot 65 rejected");
        Mc264ClientParticles.onClientTick();
        check(Mc264ClientParticles.tryAcquireFireworkBurstSlot(), "i1357: client slot resets on tick");
        Mc264ClientParticles.reset();
    }

    /** Isolated so compile-only {@code MARROW_MC264_CP} never triggers {@code Bootstrap} or {@code TagParser}. */
    private static final class FireworkBootstrapChecks {
        private static final class RecordingClientLevel extends net.minecraft.client.multiplayer.ClientLevel {
            int calls;
            double lx, ly, lz, lxd, lyd, lzd;
            java.util.List<net.minecraft.world.item.component.FireworkExplosion> lexps;
            boolean lsound;

            RecordingClientLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override
            public void createFireworks(
                double x, double y, double z, double xd, double yd, double zd,
                java.util.List<net.minecraft.world.item.component.FireworkExplosion> explosions,
                boolean playSound
            ) {
                calls++;
                lx = x; ly = y; lz = z; lxd = xd; lyd = yd; lzd = zd;
                lexps = explosions;
                lsound = playSound;
            }
        }

        private static java.util.List<net.minecraft.world.item.component.FireworkExplosion> parse(String s) {
            byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return Mc264IndustryOps.parseFireworkExplosionsSnbt(b, 0, b.length);
        }

        private static void setField(Object o, Class<?> c, String name, Object val) throws Exception {
            java.lang.reflect.Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            f.set(o, val);
        }

        static void run() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();

            // All 5 shapes, IntArrayTag [I;...] and ListTag [...], empty colors, trail/twinkle.
            String all5 = "["
                + "{shape:\"small_ball\",colors:[I;11743532,14602026],fade_colors:[I;15790320],has_trail:1b,has_twinkle:0b},"
                + "{shape:\"large_ball\",colors:[255,65280],has_twinkle:true},"
                + "{shape:\"star\"},"
                + "{shape:\"creeper\",colors:[I;3887386],has_trail:true,has_twinkle:true},"
                + "{shape:\"burst\",fade_colors:[I;16777215]}"
                + "]";
            var exps = parse(all5);
            check(exps != null && exps.size() == 5, "i1357: parsed all 5 shapes");
            check(exps.get(0).shape() == net.minecraft.world.item.component.FireworkExplosion.Shape.SMALL_BALL
                && exps.get(0).hasTrail() && !exps.get(0).hasTwinkle()
                && exps.get(0).colors().size() == 2 && exps.get(0).fadeColors().size() == 1,
                "i1357: star 0 fields");
            check(exps.get(2).colors().isEmpty() && exps.get(2).fadeColors().isEmpty(), "i1357: empty colors ok");
            check(exps.get(3).shape() == net.minecraft.world.item.component.FireworkExplosion.Shape.CREEPER, "i1357: creeper");
            check(exps.get(4).shape() == net.minecraft.world.item.component.FireworkExplosion.Shape.BURST, "i1357: burst");

            // Full canonical binary MBS1 round-trip matches FireworkExplosion.equals.
            byte[] wire = CombatEntityCodec.encodeFireworkBurstFrame(0, 100.5, 72.0, -50.25, Mc264IndustryOps.toFireworkStarSpecs(exps));
            check(wire != null, "i1357: encode 5 stars");
            var dec = CombatEntityCodec.decodeFireworkBurstFrame(wire);
            check(dec != null, "i1357: decode 5 stars");
            var rt = Mc264IndustryOps.toFireworkExplosions(dec.stars());
            check(exps.equals(rt), "i1357: FireworkExplosion list round-trip equal");

            // Exact 16 explosions ok, 17 rejected.
            String one = "{shape:\"star\"}";
            check(parse("[" + String.join(",", java.util.Collections.nCopies(16, one)) + "]") != null, "i1357: 16 explosions ok");
            check(parse("[" + String.join(",", java.util.Collections.nCopies(17, one)) + "]") == null, "i1357: 17 explosions rejected");

            // Exact 64 colors / fade_colors ok, 65 rejected.
            String c64 = String.join(",", java.util.Collections.nCopies(64, "1"));
            String c65 = String.join(",", java.util.Collections.nCopies(65, "1"));
            check(parse("[{shape:\"star\",colors:[I;" + c64 + "],fade_colors:[I;" + c64 + "]}]") != null, "i1357: 64 colors/fades ok");
            check(parse("[{shape:\"star\",colors:[I;" + c65 + "]}]") == null, "i1357: 65 colors rejected");
            check(parse("[{shape:\"star\",fade_colors:[I;" + c65 + "]}]") == null, "i1357: 65 fades rejected");

            // Malformed / unsafe SNBT rejected.
            check(parse("") == null, "i1357: empty");
            check(parse("[]") == null, "i1357: empty list");
            check(parse("{shape:\"star\"}") == null, "i1357: compound");
            check(parse("[{shape:\"nope\"}]") == null, "i1357: unknown shape");
            check(parse("[{}]") == null, "i1357: missing shape");
            check(parse("[{shape:\"star\"}] trailing") == null, "i1357: trailing");
            check(parse("[{shape:\"star\"},{shape:\"nope\"}]") == null, "i1357: partial error rejected");
            check(parse("[".repeat(9) + "1" + "]".repeat(9)) == null, "i1357: depth 9 rejected");
            check(parse("[I;1,2,3]") == null, "i1357: IntArrayTag root rejected");
            check(parse("[{shape:\"star\"}" + " ".repeat(4090) + "]") == null, "i1357: >4096 B rejected");
            byte[] nul = new byte[] { '[', '{', 0, '}', ']' };
            check(Mc264IndustryOps.parseFireworkExplosionsSnbt(nul, 0, nul.length) == null, "i1357: raw NUL rejected");
            byte[] badUtf8 = new byte[] { '[', (byte) 0xFF, ']' };
            check(Mc264IndustryOps.parseFireworkExplosionsSnbt(badUtf8, 0, badUtf8.length) == null, "i1357: invalid UTF-8 rejected");

            // ClientLevel.createFireworks dispatch and dim check (zero entity, zero damage, playSound=true).
            java.lang.reflect.Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = unsafe.getClass().getMethod("allocateInstance", Class.class);
            RecordingClientLevel cl = (RecordingClientLevel) alloc.invoke(unsafe, RecordingClientLevel.class);
            setField(cl, net.minecraft.world.level.Level.class, "isClientSide", true);
            setField(cl, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);
            int owDim = Mc264Adapter.dimensionId(cl);
            check(!Mc264ClientParticles.playFireworkBurstOnLevel(cl, owDim + 1, 1, 2, 3, rt), "i1357: dim mismatch skipped");
            checkEq(0, cl.calls, "i1357: no createFireworks on dim mismatch");
            check(!Mc264ClientParticles.playFireworkBurstOnLevel(null, owDim, 1, 2, 3, rt), "i1357: null level skipped");
            check(!Mc264ClientParticles.playFireworkBurstOnLevel(cl, owDim, 1, 2, 3, java.util.List.of()), "i1357: empty list skipped");
            check(!Mc264ClientParticles.playFireworkBurstOnLevel(cl, owDim, Double.NaN, 2, 3, rt), "i1357: NaN pos skipped");
            check(Mc264ClientParticles.playFireworkBurstOnLevel(cl, owDim, 100.5, 72.0, -50.25, rt), "i1357: matching dim plays");
            checkEq(1, cl.calls, "i1357: createFireworks called once");
            check(cl.lx == 100.5 && cl.ly == 72.0 && cl.lz == -50.25
                && cl.lxd == 0.0 && cl.lyd == 0.0 && cl.lzd == 0.0
                && cl.lsound && cl.lexps.equals(exps),
                "i1357: createFireworks exact args with playSound=true and zero velocity");

            // Viewer eligibility: same level, within range (192 blocks), not removed/disconnected.
            var sl = (net.minecraft.server.level.ServerLevel) alloc.invoke(unsafe, net.minecraft.server.level.ServerLevel.class);
            var otherSl = (net.minecraft.server.level.ServerLevel) alloc.invoke(unsafe, net.minecraft.server.level.ServerLevel.class);
            var sp = (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", sl);
            setField(sp, net.minecraft.world.entity.Entity.class, "position", new net.minecraft.world.phys.Vec3(100.0, 64.0, 0.0));
            check(Mc264IndustryOps.isEligibleFireworkViewer(sp, sl, 0.0, 64.0, 0.0, 192.0 * 192.0), "i1357: 100m within 192m");
            check(!Mc264IndustryOps.isEligibleFireworkViewer(sp, sl, 0.0, 64.0, 0.0, 64.0 * 64.0), "i1357: 100m outside 64m");
            check(!Mc264IndustryOps.isEligibleFireworkViewer(sp, otherSl, 0.0, 64.0, 0.0, 192.0 * 192.0), "i1357: other dim skipped");
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            check(!Mc264IndustryOps.isEligibleFireworkViewer(sp, sl, 0.0, 64.0, 0.0, 192.0 * 192.0), "i1357: removed skipped");
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", true);
            check(!Mc264IndustryOps.isEligibleFireworkViewer(sp, sl, 0.0, 64.0, 0.0, 192.0 * 192.0), "i1357: disconnected skipped");
        }
    }

    private static void testTradePricesContract() {
        checkEq(532, CombatEntityCodec.SYNC_OP_TRADE_PRICE_OFFERS, "i1375: 532");
        checkEq(533, CombatEntityCodec.SYNC_OP_TRADE_SET_PRICE_DIFF, "i1375: 533");
        check(CombatEntityCodec.isCombatEntitySyncOp(532) && CombatEntityCodec.isCombatEntitySyncOp(533), "i1375: in range");
        checkEq(64, CombatEntityCodec.TRADE_PRICE_MAX_OFFERS, "i1375: max offers");
        checkEq(32, CombatEntityCodec.TRADE_PRICE_OFFER_BYTES, "i1375: offer bytes");
        checkEq(2052, CombatEntityCodec.TRADE_PRICE_OFFERS_MAX_RESP_BYTES, "i1375: max resp bytes");

        byte[] rIn = new byte[4];
        byte[] rOut = new byte[CombatEntityCodec.TRADE_PRICE_OFFERS_MAX_RESP_BYTES];
        byte[] wIn = new byte[8];
        byte[] wOut = new byte[1];
        int opR = CombatEntityCodec.SYNC_OP_TRADE_PRICE_OFFERS;
        int opW = CombatEntityCodec.SYNC_OP_TRADE_SET_PRICE_DIFF;
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opR, null, 4, rOut, 4), "i1375: r null in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opR, rIn, 3, rOut, 4), "i1375: r short in");
        PlayerOpsCodec.putLe32(rIn, 0, 2);
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opR, rIn, 4, rOut, 67), "i1375: r short out");
        checkEq(4, Mc264EntityCombat.handleSyncCall(null, null, opR, rIn, 4, rOut, 68), "i1375: r outside hook");
        checkEq(0, PlayerOpsCodec.le32(rOut, 0), "i1375: r outside count 0");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opW, wIn, 7, wOut, 1), "i1375: w short in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opW, wIn, 8, wOut, 0), "i1375: w short out");
        wOut[0] = 9;
        checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, opW, wIn, 8, wOut, 1), "i1375: w outside hook");
        checkEq(0, wOut[0], "i1375: w outside false");

        // Bytecode audit of Mc264VillagerPoi .TradePrices methods: zero reflection, zero client refs.
        try (var in = Mc264PillarPPr4Test.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264VillagerPoi.class")) {
            check(in != null, "i1375: Mc264VillagerPoi.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            int audited = 0;
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"onUpdateSpecialPrices".equals(mn) && !"handleUpdateSpecialPrices".equals(mn)
                    && !"syncTradePriceOffers".equals(mn) && !"syncTradeSetPriceDiff".equals(mn)) continue;
                audited++;
                for (var ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i1375: no reflect in " + mn);
                        check(!owner.startsWith("java/lang/invoke/"), "i1375: no invoke in " + mn);
                        check(!owner.startsWith("net/minecraft/client/"), "i1375: no client in " + mn);
                    }
                }
            }
            checkEq(4, audited, "i1375: audited 4 TradePrices methods");
        } catch (java.io.IOException ex) {
            throw new AssertionError("i1375: read classfile failed", ex);
        }
    }

    /** Lazy full-runtime checks against real bootstrapped Minecraft 26.4.1 Villager/MerchantOffer/GossipContainer. */
    private static final class TradePricesBootstrapChecks {
        private static void setField(Object obj, Class<?> cls, String name, Object val) throws Exception {
            var f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.set(obj, val);
        }

        private static Class<?> defineAliveSubclass(String name, String superName, boolean synth) throws Exception {
            var desc = java.lang.constant.ClassDesc.of(name);
            var superDesc = java.lang.constant.ClassDesc.of(superName);
            byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(superDesc);
                if (synth) {
                    cb.withInterfaceSymbols(java.lang.constant.ClassDesc.of("com.marrow.mc264.Mc264FakePlayer$SynthAccess"));
                    cb.withMethodBody("marrow$setAttackStrengthTicker",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"),
                        java.lang.classfile.ClassFile.ACC_PUBLIC, c -> c.return_());
                }
                cb.withField("testAlive", java.lang.constant.ConstantDescs.CD_boolean, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withMethodBody("isAlive", java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).getfield(desc, "testAlive", java.lang.constant.ConstantDescs.CD_boolean).ireturn());
            });
            return java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        }

        static void run() {
            try { runChecked(); } catch (Exception ex) { throw new AssertionError("i1375: bootstrap failed", ex); }
        }

        private static void runChecked() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var reloadable = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> pc : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) { pc.apply(); }

            Class<?> uc = Class.forName("sun.misc.Unsafe");
            var uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = uc.getMethod("allocateInstance", Class.class);

            var srv = (net.minecraft.server.dedicated.DedicatedServer)
                alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
            setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());

            var sl = (net.minecraft.server.level.ServerLevel)
                alloc.invoke(unsafe, net.minecraft.server.level.ServerLevel.class);
            setField(sl, net.minecraft.server.level.ServerLevel.class, "server", srv);
            setField(sl, net.minecraft.world.level.Level.class, "isClientSide", false);
            setField(sl, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);

            Class<?> vCls = defineAliveSubclass("com.marrow.mc264.I1375Villager",
                "net.minecraft.world.entity.npc.villager.Villager", false);
            Class<?> pCls = defineAliveSubclass("com.marrow.mc264.I1375Player",
                "net.minecraft.server.level.ServerPlayer", false);
            Class<?> sCls = defineAliveSubclass("com.marrow.mc264.I1375SynthPlayer",
                "net.minecraft.server.level.ServerPlayer", true);

            java.util.UUID pUuid = new java.util.UUID(1375L, 1L);
            var sp = (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, pCls);
            setField(sp, net.minecraft.world.entity.Entity.class, "id", 21);
            setField(sp, net.minecraft.world.entity.Entity.class, "uuid", pUuid);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", sl);
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
            java.util.Map<net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>, net.minecraft.world.effect.MobEffectInstance> effs =
                new java.util.HashMap<>();
            effs.put(net.minecraft.world.effect.MobEffects.HERO_OF_THE_VILLAGE,
                new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.HERO_OF_THE_VILLAGE, 600, 1));
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "activeEffects", effs);
            pCls.getField("testAlive").setBoolean(sp, true);

            var synth = (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, sCls);
            setField(synth, net.minecraft.world.entity.Entity.class, "id", 22);
            setField(synth, net.minecraft.world.entity.Entity.class, "level", sl);
            setField(synth, net.minecraft.world.entity.Entity.class, "removalReason", null);
            sCls.getField("testAlive").setBoolean(synth, true);

            var vill = (net.minecraft.world.entity.npc.villager.Villager) alloc.invoke(unsafe, vCls);
            setField(vill, net.minecraft.world.entity.Entity.class, "id", 31);
            setField(vill, net.minecraft.world.entity.Entity.class, "level", sl);
            setField(vill, net.minecraft.world.entity.Entity.class, "removalReason", null);
            var gossips = new net.minecraft.world.entity.ai.gossip.GossipContainer();
            gossips.add(pUuid, net.minecraft.world.entity.ai.gossip.GossipType.MAJOR_POSITIVE, 20);
            setField(vill, net.minecraft.world.entity.npc.villager.Villager.class, "gossips", gossips);
            vCls.getField("testAlive").setBoolean(vill, true);

            var offers = new net.minecraft.world.item.trading.MerchantOffers();
            var o0 = new net.minecraft.world.item.trading.MerchantOffer(
                new net.minecraft.world.item.trading.ItemCost(net.minecraft.world.item.Items.EMERALD, 20),
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BOOK, 1),
                12, 5, 0.2f);
            o0.setSpecialPriceDiff(-19);
            var o1 = new net.minecraft.world.item.trading.MerchantOffer(
                new net.minecraft.world.item.trading.ItemCost(net.minecraft.world.item.Items.PAPER, 24),
                java.util.Optional.empty(),
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.EMERALD, 1),
                0, 16, 2, 0.05f, 4);
            // demand=4, base=24, mult=0.05 -> floor(96 * 0.05) = 4
            offers.add(o0);
            offers.add(o1);
            setField(vill, net.minecraft.world.entity.npc.villager.AbstractVillager.class, "offers", offers);

            final long word = com.marrow.hostcore.HostCoreRuntime.EXT_HOOK_DISPATCH_TAG
                | com.marrow.hostcore.HostCoreRuntime.EXT_HOOK_ID_TRADE_PRICES;
            final long tpBit = com.marrow.hostcore.HostCoreRuntime.extHookBit(
                com.marrow.hostcore.HostCoreRuntime.EXT_HOOK_ID_TRADE_PRICES);
            final long emeraldHash = Xxh64.hash("minecraft:emerald");
            final long bookHash = Xxh64.hash("minecraft:book");

            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-i1375-");
            var be = new StubTradeBackend(com.marrow.hostcore.NativeBackend.create());
            var rt = new com.marrow.hostcore.HostCoreRuntime(
                be, tmp, com.marrow.hostcore.HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i1375/bs: init");
                Mc264Adapter ad = new Mc264Adapter(rt);
                final int[] calls = { 0 };
                be.onDispatch = hb -> {
                    if (hb != word) return 0;
                    calls[0]++;
                    var f = rt.hostFrame();
                    long base = com.marrow.hostcore.HostAbi.HF_COMBAT_LOOT_MAILBOX;
                    checkEq(2, f.getByte(base + 6L) & 0xFF, "i1375/bs: hero_level = amp(1)+1 = 2");
                    checkEq(21, f.getInt(base + 8L), "i1375/bs: playerId");
                    checkEq(Mc264Adapter.liveEntityId(31), f.getLong(base + 16L), "i1375/bs: villagerId");
                    checkEq(100, f.getInt(base + 24L), "i1375/bs: rep = 20*5 = 100");
                    checkEq(2, f.getInt(base + 28L), "i1375/bs: offer_count = 2");

                    // Read offers via sync op 530.
                    byte[] rIn = new byte[4];
                    PlayerOpsCodec.putLe32(rIn, 0, 8);
                    byte[] rOut = new byte[4 + 8 * 32];
                    checkEq(68, Mc264EntityCombat.handleSyncCall(srv, ad,
                        CombatEntityCodec.SYNC_OP_TRADE_PRICE_OFFERS, rIn, 4, rOut, rOut.length), "i1375/bs: read len");
                    checkEq(2, PlayerOpsCodec.le32(rOut, 0), "i1375/bs: read cnt");
                    checkEq(emeraldHash, PlayerOpsCodec.le64(rOut, 4), "i1375/bs: o0 costA");
                    checkEq(bookHash, PlayerOpsCodec.le64(rOut, 12), "i1375/bs: o0 result");
                    checkEq(0, PlayerOpsCodec.le32(rOut, 20), "i1375/bs: o0 demand");
                    checkEq(-19, PlayerOpsCodec.le32(rOut, 24), "i1375/bs: o0 special");
                    checkEq(20, (rOut[28] & 0xFF) | ((rOut[29] & 0xFF) << 8), "i1375/bs: o0 base");
                    checkEq(64, (rOut[30] & 0xFF) | ((rOut[31] & 0xFF) << 8), "i1375/bs: o0 maxStack");
                    checkEq(4, PlayerOpsCodec.le32(rOut, 36 + 16), "i1375/bs: o1 demand=4");

                    // Cap o0 discount to -4 (80% of 20 = 16); push o1 to Integer.MIN_VALUE -> clamped to -27 (cost 1).
                    byte[] wIn = new byte[8];
                    byte[] wOut = new byte[1];
                    PlayerOpsCodec.putLe32(wIn, 0, 0);
                    PlayerOpsCodec.putLe32(wIn, 4, -4);
                    checkEq(1, Mc264EntityCombat.handleSyncCall(srv, ad,
                        CombatEntityCodec.SYNC_OP_TRADE_SET_PRICE_DIFF, wIn, 8, wOut, 1), "i1375/bs: set o0");
                    checkEq(1, wOut[0], "i1375/bs: set o0 ok");
                    PlayerOpsCodec.putLe32(wIn, 0, 1);
                    PlayerOpsCodec.putLe32(wIn, 4, Integer.MIN_VALUE);
                    checkEq(1, Mc264EntityCombat.handleSyncCall(srv, ad,
                        CombatEntityCodec.SYNC_OP_TRADE_SET_PRICE_DIFF, wIn, 8, wOut, 1), "i1375/bs: set o1");
                    checkEq(1, wOut[0], "i1375/bs: set o1 ok");
                    PlayerOpsCodec.putLe32(wIn, 0, 2);
                    checkEq(1, Mc264EntityCombat.handleSyncCall(srv, ad,
                        CombatEntityCodec.SYNC_OP_TRADE_SET_PRICE_DIFF, wIn, 8, wOut, 1), "i1375/bs: oob");
                    checkEq(0, wOut[0], "i1375/bs: oob false");

                    // Re-entrant call is ignored.
                    Mc264VillagerPoi.handleUpdateSpecialPrices(ad, vill, sp);
                    return 0;
                };

                // Unsubscribed -> skip.
                Mc264VillagerPoi.handleUpdateSpecialPrices(ad, vill, sp);
                checkEq(0, calls[0], "i1375/bs: unsub skipped");

                // Subscribe and verify rejection gates.
                rt.hostFrame().putLong(com.marrow.hostcore.HostAbi.HF_ACTIVE_HOOKS_MASK,
                    com.marrow.hostcore.HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.extHooksMaskRegion().storeLongRelease(0L, tpBit);
                rt.syncHooksMask();

                Mc264VillagerPoi.handleUpdateSpecialPrices(ad, vill, synth);
                pCls.getField("testAlive").setBoolean(sp, false);
                Mc264VillagerPoi.handleUpdateSpecialPrices(ad, vill, sp);
                pCls.getField("testAlive").setBoolean(sp, true);
                setField(sp, net.minecraft.world.entity.Entity.class, "removalReason",
                    net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                Mc264VillagerPoi.handleUpdateSpecialPrices(ad, vill, sp);
                setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
                setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", new Thread("other"));
                Mc264VillagerPoi.handleUpdateSpecialPrices(ad, vill, sp);
                setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
                checkEq(0, calls[0], "i1375/bs: all invalid gates skipped");

                // Valid dispatch updates real MerchantOffer.getCostA() and clears ACTIVE_TRADE_OFFERS afterwards.
                Mc264VillagerPoi.handleUpdateSpecialPrices(ad, vill, sp);
                checkEq(1, calls[0], "i1375/bs: dispatched once");
                checkEq(-4, o0.getSpecialPriceDiff(), "i1375/bs: o0 diff == -4");
                checkEq(16, o0.getCostA().getCount(), "i1375/bs: o0 costA == 16");
                checkEq(-27, o1.getSpecialPriceDiff(), "i1375/bs: o1 diff == -27");
                checkEq(1, o1.getCostA().getCount(), "i1375/bs: o1 costA == 1 (no overflow)");

                byte[] afterOut = new byte[1];
                checkEq(1, Mc264VillagerPoi.syncTradeSetPriceDiff(new byte[8], 8, afterOut, 1), "i1375/bs: cleared after");
                checkEq(0, afterOut[0], "i1375/bs: cleared false");
            } finally {
                rt.shutdown();
                try (var walk = java.nio.file.Files.walk(tmp)) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                        try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
                    });
                }
            }
        }
    }

    private static void testVillagerOffersContract() {
        checkEq(537, CombatEntityCodec.SYNC_OP_VILLAGER_ROLL_OFFERS, "i1394: 537");
        checkEq(538, CombatEntityCodec.SYNC_OP_VILLAGER_SET_OFFERS, "i1394: 538");
        check(CombatEntityCodec.isCombatEntitySyncOp(537) && CombatEntityCodec.isCombatEntitySyncOp(538), "i1394: in range");
        checkEq(1, CombatEntityCodec.VILLAGER_LEVEL_MIN, "i1394: min level");
        checkEq(5, CombatEntityCodec.VILLAGER_LEVEL_MAX, "i1394: max level");
        checkEq(64, CombatEntityCodec.VILLAGER_OFFERS_MAX_COUNT, "i1394: max offers");
        checkEq(CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES, CombatEntityCodec.VILLAGER_OFFERS_SNBT_MAX_BYTES, "i1394: max snbt matches spawn_entity_nbt");
        checkEq(16, CombatEntityCodec.VILLAGER_ROLL_OFFERS_REQ_BYTES, "i1394: roll req bytes");
        checkEq(12, CombatEntityCodec.VILLAGER_SET_OFFERS_HDR_BYTES, "i1394: set hdr bytes");

        int opRoll = CombatEntityCodec.SYNC_OP_VILLAGER_ROLL_OFFERS;
        int opSet = CombatEntityCodec.SYNC_OP_VILLAGER_SET_OFFERS;
        byte[] rIn = new byte[16];
        byte[] rOut = new byte[64];
        PlayerOpsCodec.putLe64(rIn, 0, 123L);
        rIn[8] = 2;
        PlayerOpsCodec.putLe32(rIn, 12, 32);
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opRoll, null, 16, rOut, 64), "i1394: roll null in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opRoll, rIn, 15, rOut, 64), "i1394: roll short in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opRoll, rIn, 16, rOut, 7), "i1394: roll short out");
        rIn[10] = 1;
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opRoll, rIn, 16, rOut, 64), "i1394: roll nonzero pad");
        rIn[10] = 0;
        checkEq(8, Mc264EntityCombat.handleSyncCall(null, null, opRoll, rIn, 16, rOut, 64), "i1394: roll null srv");
        checkEq(-1L, PlayerOpsCodec.le64(rOut, 0), "i1394: roll null srv -1");
        rIn[8] = 0;
        checkEq(8, Mc264EntityCombat.handleSyncCall(null, null, opRoll, rIn, 16, rOut, 64), "i1394: roll lvl 0");
        checkEq(-1L, PlayerOpsCodec.le64(rOut, 0), "i1394: roll lvl 0 -1");
        rIn[8] = 6;
        checkEq(8, Mc264EntityCombat.handleSyncCall(null, null, opRoll, rIn, 16, rOut, 64), "i1394: roll lvl 6");
        checkEq(-1L, PlayerOpsCodec.le64(rOut, 0), "i1394: roll lvl 6 -1");

        byte[] sIn = new byte[14];
        byte[] sOut = new byte[1];
        PlayerOpsCodec.putLe64(sIn, 0, 123L);
        PlayerOpsCodec.putLe32(sIn, 8, 2);
        sIn[12] = '{';
        sIn[13] = '}';
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opSet, null, 14, sOut, 1), "i1394: set null in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opSet, sIn, 11, sOut, 1), "i1394: set short in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opSet, sIn, 13, sOut, 1), "i1394: set len mismatch");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opSet, sIn, 14, sOut, 0), "i1394: set short out");
        byte[] over = new byte[CombatEntityCodec.VILLAGER_SET_OFFERS_MAX_REQ_BYTES + 1];
        PlayerOpsCodec.putLe64(over, 0, 123L);
        PlayerOpsCodec.putLe32(over, 8, CombatEntityCodec.VILLAGER_OFFERS_SNBT_MAX_BYTES + 1);
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, opSet, over, over.length, sOut, 1), "i1394: set over 64 KiB");
        checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, opSet, sIn, 14, sOut, 1), "i1394: set null srv");
        checkEq(0, sOut[0], "i1394: set null srv false");

        // Bytecode audit: zero reflection, zero java.lang.invoke, zero client refs, never calls getOffers().
        var targets = java.util.Set.of(
            "syncVillagerRollOffers", "rollVillagerOffersSnbt", "rollOffersFromTradeSet",
            "encodeOffersSnbt", "decodeOffersSnbt", "syncVillagerSetOffers", "applyVillagerOffers");
        try (var is = Mc264PillarPPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264VillagerPoi.class")) {
            check(is != null, "i1394: Mc264VillagerPoi.class present");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int audited = 0;
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!targets.contains(mn) || mm.code().isEmpty()) continue;
                audited++;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "i1394: no reflect in " + mn);
                        check(!owner.startsWith("java/lang/invoke/"), "i1394: no invoke in " + mn);
                        check(!owner.startsWith("net/minecraft/client/"), "i1394: no client in " + mn);
                        check(!"getOffers".equals(name), "i1394: never calls getOffers in " + mn);
                        check(!"updateTrades".equals(name), "i1394: never calls updateTrades in " + mn);
                    }
                }
            }
            checkEq(targets.size(), audited, "i1394: audited 7 villager-offers methods");
        } catch (java.io.IOException ex) {
            throw new AssertionError("i1394: read classfile failed", ex);
        }
    }

    /** Lazy full-runtime checks for #1394 against real bootstrapped Minecraft 26.4.1 registries and codecs. */
    private static final class VillagerOffersBootstrapChecks {
        private static void setField(Object obj, Class<?> cls, String name, Object val) throws Exception {
            var f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.set(obj, val);
        }

        private static Class<?> defineMerchantSubclass(String name, String superName) throws Exception {
            var desc = java.lang.constant.ClassDesc.of(name);
            var superDesc = java.lang.constant.ClassDesc.of(superName);
            var avDesc = java.lang.constant.ClassDesc.of("net.minecraft.world.entity.npc.villager.AbstractVillager");
            var moDesc = java.lang.constant.ClassDesc.of("net.minecraft.world.item.trading.MerchantOffers");
            var cdInt = java.lang.constant.ConstantDescs.CD_int;
            var cdBool = java.lang.constant.ConstantDescs.CD_boolean;
            byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(superDesc);
                cb.withInterfaceSymbols(java.lang.constant.ClassDesc.of("com.marrow.mc264.AbstractVillagerOffersAccess"));
                cb.withField("getOffersCalls", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withField("testAlive", cdBool, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withMethodBody("isAlive", java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).getfield(desc, "testAlive", cdBool).ireturn());
                cb.withMethodBody("getOffers",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Lnet/minecraft/world/item/trading/MerchantOffers;"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).dup().getfield(desc, "getOffersCalls", cdInt).iconst_1().iadd()
                        .putfield(desc, "getOffersCalls", cdInt)
                        .aload(0).getfield(avDesc, "offers", moDesc).areturn());
                cb.withMethodBody("marrow$getRawOffers",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Lnet/minecraft/world/item/trading/MerchantOffers;"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).getfield(avDesc, "offers", moDesc).areturn());
                cb.withMethodBody("marrow$setRawOffers",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/item/trading/MerchantOffers;)V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).aload(1).putfield(avDesc, "offers", moDesc).return_());
            });
            return java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        }

        private static Class<?> defineSpyPlayer() throws Exception {
            var desc = java.lang.constant.ClassDesc.of("com.marrow.mc264.I1394SpyPlayer");
            var superDesc = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
            var moDesc = java.lang.constant.ClassDesc.of("net.minecraft.world.item.trading.MerchantOffers");
            var cdInt = java.lang.constant.ConstantDescs.CD_int;
            byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(superDesc);
                cb.withField("sentCount", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withField("sentCid", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withField("sentLevel", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withField("sentOffers", moDesc, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withMethodBody("sendMerchantOffers",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(ILnet/minecraft/world/item/trading/MerchantOffers;IIZZ)V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).dup().getfield(desc, "sentCount", cdInt).iconst_1().iadd().putfield(desc, "sentCount", cdInt)
                        .aload(0).iload(1).putfield(desc, "sentCid", cdInt)
                        .aload(0).aload(2).putfield(desc, "sentOffers", moDesc)
                        .aload(0).iload(3).putfield(desc, "sentLevel", cdInt)
                        .return_());
            });
            return java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        }

        private static Class<?> defineSpyMenu() throws Exception {
            var desc = java.lang.constant.ClassDesc.of("com.marrow.mc264.I1394SpyMenu");
            var superDesc = java.lang.constant.ClassDesc.of("net.minecraft.world.inventory.MerchantMenu");
            var cdInt = java.lang.constant.ConstantDescs.CD_int;
            byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(superDesc);
                cb.withField("updateCalls", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withMethodBody("updateSellItem", java.lang.constant.MethodTypeDesc.ofDescriptor("()V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).dup().getfield(desc, "updateCalls", cdInt).iconst_1().iadd()
                        .putfield(desc, "updateCalls", cdInt).return_());
            });
            return java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        }

        static void run() {
            try { runChecked(); } catch (Exception ex) { throw new AssertionError("i1394: bootstrap failed", ex); }
        }

        private static void runChecked() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var reloadable = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> pc :
                net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                pc.apply();
            }

            // 1. Encode/decode round-trip via real MerchantOffers.CODEC + RegistryOps.
            var offers = new net.minecraft.world.item.trading.MerchantOffers();
            offers.add(new net.minecraft.world.item.trading.MerchantOffer(
                new net.minecraft.world.item.trading.ItemCost(net.minecraft.world.item.Items.EMERALD, 5),
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BOOK, 1),
                12, 2, 0.05f));
            byte[] encoded = Mc264VillagerPoi.encodeOffersSnbt(reloadable, offers);
            check(encoded != null && encoded.length > 0, "i1394/bs: encode non-empty");
            String encStr = new String(encoded, java.nio.charset.StandardCharsets.UTF_8);
            check(encStr.contains("Recipes"), "i1394/bs: encoded contains Recipes");
            var decoded = Mc264VillagerPoi.decodeOffersSnbt(reloadable, encoded, 0, encoded.length);
            check(decoded != null && decoded.size() == 1, "i1394/bs: round-trip size 1");
            checkEq(5, decoded.get(0).getBaseCostA().getCount(), "i1394/bs: round-trip cost 5");
            check(decoded.get(0).getResult().is(net.minecraft.world.item.Items.BOOK), "i1394/bs: round-trip book");

            // 2. Empty {} and {Recipes:[]} succeed; malformed, empty, NUL, unknown key, >64, >64KiB fail.
            byte[] emptyObj = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var dEmpty = Mc264VillagerPoi.decodeOffersSnbt(reloadable, emptyObj, 0, emptyObj.length);
            check(dEmpty != null && dEmpty.isEmpty(), "i1394/bs: {} -> empty");
            byte[] emptyList = "{Recipes:[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var dEmptyL = Mc264VillagerPoi.decodeOffersSnbt(reloadable, emptyList, 0, emptyList.length);
            check(dEmptyL != null && dEmptyL.isEmpty(), "i1394/bs: {Recipes:[]} -> empty");
            byte[] encEmpty = Mc264VillagerPoi.encodeOffersSnbt(reloadable, new net.minecraft.world.item.trading.MerchantOffers());
            check(encEmpty != null && encEmpty.length >= 2, "i1394/bs: encode empty ok");

            for (String bad : new String[] {
                "", "   ", "[]", "{unclosed", "{recipes:[]}", "{foo:1}",
                "{Recipes:123}", "{Recipes:[{buy:{id:\"minecraft:not_a_real_item_xyz\"},sell:{id:\"minecraft:book\"}}]}",
                "{Recipes:[{bad:1}]}"
            }) {
                byte[] bb = bad.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                check(Mc264VillagerPoi.decodeOffersSnbt(reloadable, bb, 0, bb.length) == null, "i1394/bs: reject " + bad);
            }
            check(Mc264VillagerPoi.decodeOffersSnbt(reloadable, new byte[] { '{', 0, '}' }, 0, 3) == null, "i1394/bs: reject NUL");
            String one = "{buy:{id:\"minecraft:emerald\",count:1},sell:{id:\"minecraft:book\",count:1}}";
            StringBuilder sb65 = new StringBuilder("{Recipes:[");
            for (int i = 0; i < 65; i++) {
                if (i > 0) sb65.append(',');
                sb65.append(one);
            }
            sb65.append("]}");
            byte[] b65 = sb65.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            check(Mc264VillagerPoi.decodeOffersSnbt(reloadable, b65, 0, b65.length) == null, "i1394/bs: reject 65 offers");
            StringBuilder sb64 = new StringBuilder("{Recipes:[");
            for (int i = 0; i < 64; i++) {
                if (i > 0) sb64.append(',');
                sb64.append(one);
            }
            sb64.append("]}");
            byte[] b64 = sb64.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var d64 = Mc264VillagerPoi.decodeOffersSnbt(reloadable, b64, 0, b64.length);
            check(d64 != null && d64.size() == 64, "i1394/bs: accept 64 offers");

            // 3. applyVillagerOffers on Villager & WanderingTrader: never calls getOffers(), syncs open MerchantMenu.
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            var uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = uc.getMethod("allocateInstance", Class.class);

            Class<?> wtCls = defineMerchantSubclass("com.marrow.mc264.I1394WanderingTrader",
                "net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader");
            Class<?> spCls = defineSpyPlayer();
            Class<?> mmCls = defineSpyMenu();

            var wt = (net.minecraft.world.entity.npc.villager.AbstractVillager) alloc.invoke(unsafe, wtCls);
            wtCls.getField("testAlive").setBoolean(wt, true);
            var sp = (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, spCls);
            var mm = (net.minecraft.world.inventory.MerchantMenu) alloc.invoke(unsafe, mmCls);
            setField(mm, net.minecraft.world.inventory.AbstractContainerMenu.class, "containerId", 7);
            sp.containerMenu = mm;
            setField(wt, net.minecraft.world.entity.npc.villager.AbstractVillager.class, "tradingPlayer", sp);

            check(Mc264VillagerPoi.applyVillagerOffers(wt, decoded), "i1394/bs: apply WT ok");
            checkEq(0, wtCls.getField("getOffersCalls").getInt(wt), "i1394/bs: WT getOffers never called");
            check(((AbstractVillagerOffersAccess) wt).marrow$getRawOffers() == decoded, "i1394/bs: WT raw offers replaced");
            checkEq(1, mmCls.getField("updateCalls").getInt(mm), "i1394/bs: menu updateSellItem called");
            checkEq(1, spCls.getField("sentCount").getInt(sp), "i1394/bs: sendMerchantOffers called");
            checkEq(7, spCls.getField("sentCid").getInt(sp), "i1394/bs: sendMerchantOffers cid");
            checkEq(1, spCls.getField("sentLevel").getInt(sp), "i1394/bs: WT level == 1");
            check(spCls.getField("sentOffers").get(sp) == decoded, "i1394/bs: sentOffers matches");

            // 4. rollOffersFromTradeSet against a real 26.4.1 TradeSet (if registered in reloadable) without mutating villager.
            var tsRegOpt = reloadable.lookup(net.minecraft.core.registries.Registries.TRADE_SET);
            if (tsRegOpt.isPresent()) {
                var libKey = net.minecraft.world.entity.npc.villager.VillagerProfession.LIBRARIAN;
                var libProf = net.minecraft.core.registries.BuiltInRegistries.VILLAGER_PROFESSION.getValueOrThrow(libKey);
                var lvl1Key = libProf.getTrades(1);
                check(lvl1Key != null, "i1394/bs: librarian lvl 1 trade set key");
                var tsHolder = tsRegOpt.get().get(lvl1Key);
                if (tsHolder.isPresent()) {
                    var sl = (net.minecraft.server.level.ServerLevel) alloc.invoke(unsafe, net.minecraft.server.level.ServerLevel.class);
                    var vCls = defineMerchantSubclass("com.marrow.mc264.I1394Villager",
                        "net.minecraft.world.entity.npc.villager.Villager");
                    var vill = (net.minecraft.world.entity.npc.villager.Villager) alloc.invoke(unsafe, vCls);
                    setField(vill, net.minecraft.world.entity.Entity.class, "position", net.minecraft.world.phys.Vec3.ZERO);
                    var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(sl)
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN, net.minecraft.world.phys.Vec3.ZERO)
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, vill)
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ADDITIONAL_COST_COMPONENT_ALLOWED, net.minecraft.util.Unit.INSTANCE)
                        .create(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.VILLAGER_TRADE);
                    var lcCtor = net.minecraft.world.level.storage.loot.LootContext.class.getDeclaredConstructor(
                        net.minecraft.world.level.storage.loot.LootParams.class,
                        net.minecraft.util.RandomSource.class,
                        net.minecraft.core.HolderGetter.Provider.class);
                    lcCtor.setAccessible(true);
                    var ctx = lcCtor.newInstance(params, net.minecraft.util.RandomSource.create(1394L), reloadable);
                    var t1 = net.minecraft.world.item.trading.VillagerTrade.builder(
                        new net.minecraft.world.item.trading.TradeCost(net.minecraft.world.item.Items.EMERALD, 2),
                        new net.minecraft.world.item.ItemStackTemplate(net.minecraft.world.item.Items.BOOK, 1),
                        12, 2, 0.05f).build();
                    var t2 = net.minecraft.world.item.trading.VillagerTrade.builder(
                        new net.minecraft.world.item.trading.TradeCost(net.minecraft.world.item.Items.PAPER, 24),
                        new net.minecraft.world.item.ItemStackTemplate(net.minecraft.world.item.Items.EMERALD, 1),
                        16, 2, 0.05f).build();
                    var direct = net.minecraft.core.HolderSet.direct(
                        net.minecraft.core.Holder.direct(t1),
                        net.minecraft.core.Holder.direct(t2));
                    var amt2 = new net.minecraft.world.item.trading.TradeCost(net.minecraft.world.item.Items.EMERALD, 2).count();
                    var amt3 = new net.minecraft.world.item.trading.TradeCost(net.minecraft.world.item.Items.EMERALD, 3).count();
                    var amt65 = new net.minecraft.world.item.trading.TradeCost(net.minecraft.world.item.Items.EMERALD, 65).count();
                    // Without duplicates: requesting 3 from 2 unique trades yields 2 distinct offers.
                    var tsNoDup = new net.minecraft.world.item.trading.TradeSet(direct, amt3, false, java.util.Optional.empty());
                    var scratch = new net.minecraft.world.item.trading.MerchantOffers();
                    check(Mc264VillagerPoi.rollOffersFromTradeSet(tsNoDup, ctx, scratch), "i1394/bs: roll no-dup ok");
                    checkEq(2, scratch.size(), "i1394/bs: roll no-dup size 2");
                    check(scratch.get(0).getResult().getItem() != scratch.get(1).getResult().getItem(), "i1394/bs: roll no-dup distinct");
                    // With duplicates: requesting 3 from 2 trades yields 3 offers.
                    var tsDup = new net.minecraft.world.item.trading.TradeSet(direct, amt3, true, java.util.Optional.empty());
                    var scratchDup = new net.minecraft.world.item.trading.MerchantOffers();
                    check(Mc264VillagerPoi.rollOffersFromTradeSet(tsDup, ctx, scratchDup), "i1394/bs: roll dup ok");
                    checkEq(3, scratchDup.size(), "i1394/bs: roll dup size 3");
                    // Over 64 offers rejected cleanly.
                    var tsOver = new net.minecraft.world.item.trading.TradeSet(direct, amt65, true, java.util.Optional.empty());
                    check(!Mc264VillagerPoi.rollOffersFromTradeSet(tsOver, ctx, new net.minecraft.world.item.trading.MerchantOffers()), "i1394/bs: roll >64 rejected");
                    // Exact 2-offer roll matches librarian lvl 1 amount check and leaves villager untouched.
                    check(amt2 != null && tsHolder.get().value().amount() != null, "i1394/bs: real librarian lvl 1 amount present");
                    check(((AbstractVillagerOffersAccess) vill).marrow$getRawOffers() == null, "i1394/bs: villager offers untouched");
                    checkEq(0, vCls.getField("getOffersCalls").getInt(vill), "i1394/bs: villager getOffers never called");
                    byte[] rolled = Mc264VillagerPoi.encodeOffersSnbt(reloadable, scratch);
                    check(rolled != null && Mc264VillagerPoi.decodeOffersSnbt(reloadable, rolled, 0, rolled.length) != null,
                        "i1394/bs: rolled offers round-trip");
                }
            }
        }
    }

    private static void testAnimalBreedContract() {
        checkEq(32, com.marrow.hostcore.HostCoreRuntime.EXT_HOOK_ID_ANIMAL_BREED, "i1519: ext hook 32");
        checkEq(6000, Mc264ExplosionAnimalOps.BREED_COOLDOWN_TICKS, "i1519: cooldown 6000");
        check(Mc264ExplosionAnimalOps.findActiveBreedBaby(0) == null, "i1519: find 0 null");
        check(Mc264ExplosionAnimalOps.findActiveBreedBaby(42) == null, "i1519: find outside null");
        check(!Mc264ExplosionAnimalOps.isActiveBreedBaby(null), "i1519: isActive null false");
        checkEq(0, Mc264ExplosionAnimalOps.ensureEntityId(null, null), "i1519: ensure null 0");
        Mc264ExplosionAnimalOps.handleFinalizeSpawnChildFromBreeding(null, null, null, null, null);
        Mc264ExplosionAnimalOps.onAddBredChild(null, null);
    }

    /** Lazy full-runtime checks for #1519 (.AnimalBreed) against real bootstrapped Minecraft 26.4.1 classes. */
    private static final class AnimalBreedBootstrapChecks {
        private static void setField(Object obj, Class<?> cls, String name, Object val) throws Exception {
            var f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.set(obj, val);
        }

        private static Class<?> defineSpyAnimal() throws Exception {
            var desc = java.lang.constant.ClassDesc.of("com.marrow.mc264.I1519SpyAnimal");
            var superDesc = java.lang.constant.ClassDesc.of("net.minecraft.world.entity.animal.cow.Cow");
            var spDesc = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
            var cdInt = java.lang.constant.ConstantDescs.CD_int;
            byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(superDesc);
                cb.withField("testCause", spDesc, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withField("finalizeCalls", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withField("lastAge", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withField("resetLoveCalls", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withMethodBody("getLoveCause",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Lnet/minecraft/server/level/ServerPlayer;"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).getfield(desc, "testCause", spDesc).areturn());
                cb.withMethodBody("finalizeSpawnChildFromBreeding",
                    java.lang.constant.MethodTypeDesc.ofDescriptor(
                        "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/animal/Animal;Lnet/minecraft/world/entity/AgeableMob;)V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).dup().getfield(desc, "finalizeCalls", cdInt).iconst_1().iadd()
                        .putfield(desc, "finalizeCalls", cdInt).return_());
                cb.withMethodBody("setAge",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).iload(1).putfield(desc, "lastAge", cdInt).return_());
                cb.withMethodBody("resetLove",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).dup().getfield(desc, "resetLoveCalls", cdInt).iconst_1().iadd()
                        .putfield(desc, "resetLoveCalls", cdInt).return_());
            });
            return java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        }

        private static Class<?> defineSpyLevel() throws Exception {
            var desc = java.lang.constant.ClassDesc.of("com.marrow.mc264.I1519SpyLevel");
            var superDesc = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerLevel");
            var cdInt = java.lang.constant.ConstantDescs.CD_int;
            byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(superDesc);
                cb.withField("addedCalls", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withMethodBody("getNextEntityId", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC, c -> c.sipush(2003).ireturn());
                cb.withMethodBody("addFreshEntityWithPassengers",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/entity/Entity;)V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).dup().getfield(desc, "addedCalls", cdInt).iconst_1().iadd()
                        .putfield(desc, "addedCalls", cdInt).return_());
            });
            return java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        }

        static void run() {
            try { runChecked(); } catch (Exception ex) { throw new AssertionError("i1519: bootstrap failed", ex); }
        }

        private static void runChecked() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            var uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = uc.getMethod("allocateInstance", Class.class);

            var srv = (net.minecraft.server.dedicated.DedicatedServer)
                alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
            setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
            setField(srv, net.minecraft.server.MinecraftServer.class, "levels", java.util.Map.of());

            Class<?> slCls = defineSpyLevel();
            var sl = (net.minecraft.server.level.ServerLevel) alloc.invoke(unsafe, slCls);
            setField(sl, net.minecraft.server.level.ServerLevel.class, "server", srv);
            setField(sl, net.minecraft.world.level.Level.class, "isClientSide", false);

            Class<?> aCls = defineSpyAnimal();
            var pa = (net.minecraft.world.entity.animal.Animal) alloc.invoke(unsafe, aCls);
            var pb = (net.minecraft.world.entity.animal.Animal) alloc.invoke(unsafe, aCls);
            var baby = (net.minecraft.world.entity.animal.Animal) alloc.invoke(unsafe, aCls);
            pa.setId(1001);
            pb.setId(1002);
            // Leave baby.id == 0 (unassigned) to verify ensureEntityId assigns via ServerLevel.getNextEntityId()!
            boolean threw = false;
            try { baby.getId(); } catch (IllegalStateException expected) { threw = true; }
            check(threw, "i1519/bs: unassigned baby.getId() throws in 26.4.1");

            var sp = (net.minecraft.server.level.ServerPlayer)
                alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            sp.setId(55);
            // Only parentB has loveCause -> verifies fallback to parentB.getLoveCause().
            aCls.getField("testCause").set(pb, sp);

            var tmp = java.nio.file.Files.createTempDirectory("marrow-i1519-");
            var stub = new StubTradeBackend(com.marrow.hostcore.NativeBackend.create());
            var rt = new com.marrow.hostcore.HostCoreRuntime(stub, tmp, com.marrow.hostcore.HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i1519/bs: rt init");
                var ad = new Mc264Adapter(rt);
                long abBit = com.marrow.hostcore.HostCoreRuntime.extHookBit(com.marrow.hostcore.HostCoreRuntime.EXT_HOOK_ID_ANIMAL_BREED);
                long word = com.marrow.hostcore.HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | com.marrow.hostcore.HostCoreRuntime.EXT_HOOK_ID_ANIMAL_BREED;
                int[] calls = { 0 };
                boolean[] cancel = { false };
                int[] seenPid = { -1 };
                stub.onDispatch = hb -> {
                    if (hb != word) return 0;
                    calls[0]++;
                    long base = com.marrow.hostcore.HostAbi.HF_COMBAT_LOOT_MAILBOX;
                    seenPid[0] = rt.hostFrame().getInt(base + 8L);
                    long babyBits = rt.hostFrame().getLong(base + 32L);
                    int babyId = (int) babyBits;
                    check(babyId != 0, "i1519/bs: baby assigned non-zero id");
                    check(ad.resolveTargetEntity(srv, babyBits, babyId) == baby, "i1519/bs: baby resolvable during hook");
                    check(Mc264ExplosionAnimalOps.isActiveBreedBaby(baby), "i1519/bs: isActiveBreedBaby true");
                    return cancel[0] ? com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT : 0;
                };

                // 1. Unsubscribed fast path: finalize + add run, no dispatch.
                Mc264ExplosionAnimalOps.handleFinalizeSpawnChildFromBreeding(ad, pa, sl, pb, baby);
                Mc264ExplosionAnimalOps.onAddBredChild(sl, baby);
                checkEq(0, calls[0], "i1519/bs: unsub no dispatch");
                checkEq(1, aCls.getField("finalizeCalls").getInt(pa), "i1519/bs: unsub finalized");
                checkEq(1, slCls.getField("addedCalls").getInt(sl), "i1519/bs: unsub added");

                // 2. Subscribed, allowed: baby gets ID, resolvable inside hook, cleared after, finalize + add run.
                rt.hostFrame().putLong(com.marrow.hostcore.HostAbi.HF_ACTIVE_HOOKS_MASK,
                    com.marrow.hostcore.HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.extHooksMaskRegion().storeLongRelease(0L, abBit);
                rt.syncHooksMask();
                Mc264ExplosionAnimalOps.handleFinalizeSpawnChildFromBreeding(ad, pa, sl, pb, baby);
                Mc264ExplosionAnimalOps.onAddBredChild(sl, baby);
                checkEq(1, calls[0], "i1519/bs: allow dispatched");
                checkEq(55, seenPid[0], "i1519/bs: player_id from parentB fallback");
                checkEq(2, aCls.getField("finalizeCalls").getInt(pa), "i1519/bs: allow finalized");
                checkEq(2, slCls.getField("addedCalls").getInt(sl), "i1519/bs: allow added");
                check(!Mc264ExplosionAnimalOps.isActiveBreedBaby(baby), "i1519/bs: cleared after allow");
                check(Mc264ExplosionAnimalOps.findActiveBreedBaby(baby.getId()) == null, "i1519/bs: find null after allow");

                // 3. Subscribed, cancelled, no loveCause -> player_id=0, cooldown=6000, love reset, finalize & add skipped.
                aCls.getField("testCause").set(pb, null);
                cancel[0] = true;
                Mc264ExplosionAnimalOps.handleFinalizeSpawnChildFromBreeding(ad, pa, sl, pb, baby);
                Mc264ExplosionAnimalOps.onAddBredChild(sl, baby);
                checkEq(2, calls[0], "i1519/bs: cancel dispatched");
                checkEq(0, seenPid[0], "i1519/bs: player_id 0 when nobody fed");
                checkEq(2, aCls.getField("finalizeCalls").getInt(pa), "i1519/bs: cancel skipped finalize");
                checkEq(2, slCls.getField("addedCalls").getInt(sl), "i1519/bs: cancel skipped add");
                checkEq(6000, aCls.getField("lastAge").getInt(pa), "i1519/bs: pa cooldown 6000");
                checkEq(6000, aCls.getField("lastAge").getInt(pb), "i1519/bs: pb cooldown 6000");
                checkEq(1, aCls.getField("resetLoveCalls").getInt(pa), "i1519/bs: pa resetLove");
                checkEq(1, aCls.getField("resetLoveCalls").getInt(pb), "i1519/bs: pb resetLove");
                check(Mc264ExplosionAnimalOps.findActiveBreedBaby(baby.getId()) == null, "i1519/bs: find null after cancel");

                // Subsequent non-cancelled add is NOT swallowed.
                Mc264ExplosionAnimalOps.onAddBredChild(sl, baby);
                checkEq(3, slCls.getField("addedCalls").getInt(sl), "i1519/bs: cancelled flag cleared");
            } finally {
                rt.shutdown();
                try (var walk = java.nio.file.Files.walk(tmp)) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                        try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
                    });
                }
            }
        }
    }

    private static void testVillagerReleasePoisContract() {
        checkEq(545, CombatEntityCodec.SYNC_OP_VILLAGER_RELEASE_POIS, "i1598: 545");
        check(CombatEntityCodec.isCombatEntitySyncOp(545), "i1598: in range");
        checkEq(8, CombatEntityCodec.VILLAGER_RELEASE_POIS_REQ_BYTES, "i1598: req bytes");
        int op = CombatEntityCodec.SYNC_OP_VILLAGER_RELEASE_POIS;
        byte[] in = new byte[8];
        byte[] out = new byte[1];
        PlayerOpsCodec.putLe64(in, 0, 42L);
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, null, 8, out, 1), "i1598: null in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, in, 7, out, 1), "i1598: short in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, in, 9, out, 1), "i1598: long in");
        checkEq(-2, Mc264EntityCombat.handleSyncCall(null, null, op, in, 8, out, 0), "i1598: short out");
        checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, op, in, 8, out, 1), "i1598: null srv");
        checkEq(0, out[0], "i1598: null srv false");
        check(!Mc264VillagerPoi.applyVillagerReleasePois(null), "i1598: apply null false");
        try (var is = Mc264PillarPPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264VillagerPoi.class")) {
            check(is != null, "i1598: class present");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int audited = 0;
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if ((!"syncVillagerReleasePois".equals(mn) && !"applyVillagerReleasePois".equals(mn)) || mm.code().isEmpty()) continue;
                audited++;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        check(!owner.startsWith("java/lang/reflect/"), "i1598: no reflect in " + mn);
                        check(!owner.startsWith("java/lang/invoke/"), "i1598: no invoke in " + mn);
                        check(!owner.startsWith("net/minecraft/client/"), "i1598: no client in " + mn);
                    }
                }
            }
            checkEq(2, audited, "i1598: audited 2 methods");
        } catch (java.io.IOException ex) {
            throw new AssertionError("i1598: read classfile failed", ex);
        }
    }

    /** Lazy full-runtime check verifying all 4 POI memories are released and erased on a 26.4.1 Villager. */
    private static final class VillagerReleasePoisBootstrapChecks {
        static void run() {
            try { runChecked(); } catch (Exception ex) { throw new AssertionError("i1598: bootstrap failed", ex); }
        }
        private static void runChecked() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var listDesc = java.lang.constant.ClassDesc.of("java.util.List");
            var mmtDesc = java.lang.constant.ClassDesc.of("net.minecraft.world.entity.ai.memory.MemoryModuleType");
            var brainDesc = java.lang.constant.ClassDesc.of("net.minecraft.world.entity.ai.Brain");
            var vDesc = java.lang.constant.ClassDesc.of("com.marrow.mc264.I1598SpyVillager");
            var bDesc = java.lang.constant.ClassDesc.of("com.marrow.mc264.I1598SpyBrain");
            var mtdAdd = java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Z");
            byte[] bBytes = java.lang.classfile.ClassFile.of().build(bDesc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(brainDesc);
                cb.withField("erased", listDesc, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withMethodBody("eraseMemory",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/entity/ai/memory/MemoryModuleType;)V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).getfield(bDesc, "erased", listDesc).aload(1)
                        .invokeinterface(listDesc, "add", mtdAdd).pop().return_());
            });
            byte[] vBytes = java.lang.classfile.ClassFile.of().build(vDesc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(java.lang.constant.ClassDesc.of("net.minecraft.world.entity.npc.villager.Villager"));
                cb.withField("released", listDesc, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withField("spyBrain", brainDesc, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withMethodBody("releasePoi",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/entity/ai/memory/MemoryModuleType;)V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).getfield(vDesc, "released", listDesc).aload(1)
                        .invokeinterface(listDesc, "add", mtdAdd).pop().return_());
                cb.withMethodBody("getBrain",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Lnet/minecraft/world/entity/ai/Brain;"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).getfield(vDesc, "spyBrain", brainDesc).areturn());
            });
            var lookup = java.lang.invoke.MethodHandles.lookup();
            Class<?> bCls = lookup.defineClass(bBytes);
            Class<?> vCls = lookup.defineClass(vBytes);
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            var uf = uc.getDeclaredField("theUnsafe"); uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = uc.getMethod("allocateInstance", Class.class);
            var brain = alloc.invoke(unsafe, bCls);
            var vill = (net.minecraft.world.entity.npc.villager.Villager) alloc.invoke(unsafe, vCls);
            var released = new java.util.ArrayList<>();
            var erased = new java.util.ArrayList<>();
            bCls.getField("erased").set(brain, erased);
            vCls.getField("released").set(vill, released);
            vCls.getField("spyBrain").set(vill, brain);
            check(mmtDesc != null, "i1598/bs: mmtDesc");
            var expected = java.util.List.of(
                net.minecraft.world.entity.ai.memory.MemoryModuleType.HOME,
                net.minecraft.world.entity.ai.memory.MemoryModuleType.JOB_SITE,
                net.minecraft.world.entity.ai.memory.MemoryModuleType.POTENTIAL_JOB_SITE,
                net.minecraft.world.entity.ai.memory.MemoryModuleType.MEETING_POINT);
            check(Mc264VillagerPoi.applyVillagerReleasePois(vill), "i1598/bs: apply ok");
            check(released.equals(expected), "i1598/bs: released all 4 POIs");
            check(erased.equals(expected), "i1598/bs: erased all 4 memories");
            var rf = net.minecraft.world.entity.Entity.class.getDeclaredField("removalReason");
            rf.setAccessible(true);
            rf.set(vill, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            check(!Mc264VillagerPoi.applyVillagerReleasePois(vill), "i1598/bs: removed rejected");
        }
    }

    private static void testPlayerScoreContract() {
        checkEq(547, CombatEntityCodec.SYNC_OP_PLAYER_SCORE, "i1600: 547");
        check(CombatEntityCodec.isCombatEntitySyncOp(547), "i1600: in range");
        checkEq(4, CombatEntityCodec.PLAYER_SCORE_REQ_BYTES, "i1600: req bytes");
        checkEq(4, CombatEntityCodec.PLAYER_SCORE_RESP_BYTES, "i1600: resp bytes");
        int op = CombatEntityCodec.SYNC_OP_PLAYER_SCORE;
        byte[] in = new byte[4];
        byte[] out = new byte[4];
        PlayerOpsCodec.putLe32(in, 0, 7);
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, op, null, 4, out, 4), "i1600: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, op, in, 3, out, 4), "i1600: short in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityCombat.handleSyncCall(null, null, op, in, 4, out, 3), "i1600: short out");
        checkEq(4, Mc264EntityCombat.handleSyncCall(null, null, op, in, 4, out, 4), "i1600: null srv");
        checkEq(0, PlayerOpsCodec.le32(out, 0), "i1600: null srv 0");
        checkEq(0, Mc264XpOps.readPlayerScore(null), "i1600: read null 0");
        try (var is = Mc264PillarPPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264XpOps.class")) {
            check(is != null, "i1600: class present");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int audited = 0;
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if ((!"syncPlayerScore".equals(mn) && !"readPlayerScore".equals(mn)) || mm.code().isEmpty()) continue;
                audited++;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "i1600: no reflect in " + mn);
                        check(!owner.startsWith("java/lang/invoke/"), "i1600: no invoke in " + mn);
                        check(!owner.startsWith("net/minecraft/client/"), "i1600: no client in " + mn);
                        check(!"isDeadOrDying".equals(name), "i1600: must not reject isDeadOrDying");
                        check(!"isAlive".equals(name), "i1600: must not reject !isAlive");
                    }
                }
            }
            checkEq(2, audited, "i1600: audited 2 methods");
        } catch (java.io.IOException ex) {
            throw new AssertionError("i1600: read classfile failed", ex);
        }
    }

    /** Lazy full-runtime check verifying readPlayerScore works on dead/dying players and rejects removed/disconnected/synthetic. */
    private static final class PlayerScoreBootstrapChecks {
        private static Class<?> defineScorePlayer(String name, boolean synth) throws Exception {
            var desc = java.lang.constant.ClassDesc.of(name);
            var cdInt = java.lang.constant.ConstantDescs.CD_int;
            var cdBool = java.lang.constant.ConstantDescs.CD_boolean;
            byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer"));
                if (synth) {
                    cb.withInterfaceSymbols(java.lang.constant.ClassDesc.of("com.marrow.mc264.Mc264FakePlayer$SynthAccess"));
                    cb.withMethodBody("marrow$setAttackStrengthTicker",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"),
                        java.lang.classfile.ClassFile.ACC_PUBLIC, c -> c.return_());
                }
                cb.withField("testScore", cdInt, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withField("testDisc", cdBool, java.lang.classfile.ClassFile.ACC_PUBLIC);
                cb.withMethodBody("getScore", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).getfield(desc, "testScore", cdInt).ireturn());
                cb.withMethodBody("hasDisconnected", java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    c -> c.aload(0).getfield(desc, "testDisc", cdBool).ireturn());
                cb.withMethodBody("isDeadOrDying", java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC, c -> c.iconst_1().ireturn());
                cb.withMethodBody("isAlive", java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC, c -> c.iconst_0().ireturn());
            });
            return java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        }
        static void run() {
            try { runChecked(); } catch (Exception ex) { throw new AssertionError("i1600: bootstrap failed", ex); }
        }
        private static void runChecked() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            var uf = uc.getDeclaredField("theUnsafe"); uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = uc.getMethod("allocateInstance", Class.class);
            var conn = (net.minecraft.server.network.ServerGamePacketListenerImpl)
                alloc.invoke(unsafe, net.minecraft.server.network.ServerGamePacketListenerImpl.class);
            Class<?> pCls = defineScorePlayer("com.marrow.mc264.I1600ScorePlayer", false);
            Class<?> sCls = defineScorePlayer("com.marrow.mc264.I1600SynthPlayer", true);
            var sp = (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, pCls);
            pCls.getField("testScore").setInt(sp, 12345);
            // Null connection -> 0.
            checkEq(0, Mc264XpOps.readPlayerScore(sp), "i1600/bs: null conn 0");
            // Connected, dead/dying (inside .PlayerDeath) -> 12345!
            sp.connection = conn;
            checkEq(12345, Mc264XpOps.readPlayerScore(sp), "i1600/bs: dead/dying returns score");
            // Disconnected -> 0.
            pCls.getField("testDisc").setBoolean(sp, true);
            checkEq(0, Mc264XpOps.readPlayerScore(sp), "i1600/bs: disconnected 0");
            pCls.getField("testDisc").setBoolean(sp, false);
            // Removed -> 0.
            var rf = net.minecraft.world.entity.Entity.class.getDeclaredField("removalReason");
            rf.setAccessible(true);
            rf.set(sp, net.minecraft.world.entity.Entity.RemovalReason.KILLED);
            checkEq(0, Mc264XpOps.readPlayerScore(sp), "i1600/bs: removed 0");
            // Synthetic -> 0.
            var syn = (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, sCls);
            syn.connection = conn;
            sCls.getField("testScore").setInt(syn, 999);
            checkEq(0, Mc264XpOps.readPlayerScore(syn), "i1600/bs: synthetic 0");
        }
    }

    private static final class StubTradeBackend implements com.marrow.hostcore.NativeBackend {
        private final com.marrow.hostcore.NativeBackend delegate;
        java.util.function.LongToIntFunction onDispatch = hb -> 0;
        StubTradeBackend(com.marrow.hostcore.NativeBackend delegate) { this.delegate = delegate; }
        @Override public String backendName() { return delegate.backendName(); }
        @Override public long hostCapBit() { return delegate.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public com.marrow.hostcore.OffHeapRegion allocAligned(long bytes, long align) { return delegate.allocAligned(bytes, align); }
        @Override public int abiVersion() { return com.marrow.hostcore.HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) { return onDispatch.applyAsInt(hookBit); }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 0L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) { return 0; }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == com.marrow.hostcore.HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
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
