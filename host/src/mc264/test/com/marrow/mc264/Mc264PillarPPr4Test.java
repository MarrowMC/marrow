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

    public static void main(String[] args) {
        testConstants();
        testMbx2Friction();
        testMblxFlagsHi();
        testDestroyStageAndGuards();
        testEntityNavigationContract();
        if (hasRuntimeCp()) {
            EntityNavBootstrapChecks.run();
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
        checkEq(0x7FFF, McntDefs.MBLX_FLAGS_HI_MASK, "MBLX_FLAGS_HI_MASK");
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
}