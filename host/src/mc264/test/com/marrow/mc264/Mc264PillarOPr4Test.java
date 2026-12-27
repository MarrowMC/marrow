package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * Unit tests for Pillar O PR 4 (.ExplosionDetonate, animal breeding, MPOI/MVPR,
 * client entity glow overrides, VANILLA_MENU_CRAFTING, and zero-cost anvil mayPickup).
 */
public final class Mc264PillarOPr4Test {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected " + expected + ", got " + actual + ")");
    }

    private static byte[] entityHitboxesReq(int slot, int repByte) {
        byte[] req = new byte[ClientVfxCodec.ENTITY_HITBOXES_SYNC_BYTES];
        ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).putInt(0, slot);
        req[4] = (byte) repByte;
        return req;
    }

    private static void testEntityHitboxesReplaceAndLifecycle() {
        Mc264EntityGlow.resetEntityHitboxes();
        try {
            check(!Mc264EntityGlow.shouldSuppressEntityHitboxes(), "hitboxes initially not suppressed");
            byte[] out = new byte[2];
            check(Mc264EntityGlow.syncEntityHitboxes(null, new byte[7], 7, out, 1) == -1, "reject short");
            check(Mc264EntityGlow.syncEntityHitboxes(null, new byte[9], 9, out, 1) == -1, "reject long");
            check(Mc264EntityGlow.syncEntityHitboxes(null, entityHitboxesReq(0, 1), 8, out, 0) == -1, "reject 0 outCap");
            check(Mc264EntityGlow.syncEntityHitboxes(null, entityHitboxesReq(-1, 1), 8, out, 1) == 1 && out[0] == 0, "reject neg slot");
            check(Mc264EntityGlow.syncEntityHitboxes(null, entityHitboxesReq(1024, 1), 8, out, 1) == 1 && out[0] == 0, "reject slot 1024");
            check(Mc264EntityGlow.syncEntityHitboxes(null, entityHitboxesReq(0, 2), 8, out, 1) == 1 && out[0] == 0, "reject replace=2");
            byte[] badPad = entityHitboxesReq(0, 1);
            badPad[5] = 1;
            check(Mc264EntityGlow.syncEntityHitboxes(null, badPad, 8, out, 1) == 1 && out[0] == 0, "reject non-zero pad");
            // Null Minecraft (no client/level) returns false without mutating replace.
            check(Mc264EntityGlow.syncEntityHitboxes(null, entityHitboxesReq(0, 1), 8, out, 1) == 1 && out[0] == 0, "null mc -> false");
            check(!Mc264EntityGlow.shouldSuppressEntityHitboxes(), "null mc does not set replace");

            // Per-slot ownership, dimension swap retention, clearSlot, and full reset.
            check(!Mc264EntityGlow.setEntityHitboxesReplace(-1, true), "set rejects -1");
            check(!Mc264EntityGlow.setEntityHitboxesReplace(1024, true), "set rejects 1024");
            check(Mc264EntityGlow.setEntityHitboxesReplace(1, true), "slot 1 replace=true");
            check(Mc264EntityGlow.shouldSuppressEntityHitboxes(), "suppressed with slot 1");
            check(Mc264EntityGlow.setEntityHitboxesReplace(1023, true), "slot 1023 replace=true");
            check(Mc264EntityGlow.setEntityHitboxesReplace(1, false), "slot 1 replace=false");
            check(Mc264EntityGlow.shouldSuppressEntityHitboxes(), "still suppressed by slot 1023");
            Mc264ClientParticles.onWorldSwap();
            check(Mc264EntityGlow.shouldSuppressEntityHitboxes(), "retained across dimension swap");
            Mc264ClientParticles.clearSlot(1023);
            check(!Mc264EntityGlow.shouldSuppressEntityHitboxes(), "clearSlot(1023) releases suppression");

            check(Mc264EntityGlow.setEntityHitboxesReplace(4, true), "slot 4 replace=true");
            Mc264ClientParticles.reset();
            check(!Mc264EntityGlow.shouldSuppressEntityHitboxes(), "reset clears suppression");
        } finally {
            Mc264EntityGlow.resetEntityHitboxes();
        }
    }

    public static void main(String[] args) {
        testEntityHitboxesReplaceAndLifecycle();
        // 1. Constants & ranges.
        checkEq(165, HostCallCodec.HC_ANIMAL_CAN_BREED_WITH, "HC_ANIMAL_CAN_BREED_WITH");
        checkEq(166, HostCallCodec.HC_ANIMAL_SET_IN_LOVE, "HC_ANIMAL_SET_IN_LOVE");
        checkEq(167, HostCallCodec.HC_EXPLOSION_TARGETS, "HC_EXPLOSION_TARGETS");
        checkEq(168, HostCallCodec.HC_EXPLOSION_REMOVE, "HC_EXPLOSION_REMOVE");
        checkEq(172, HostCallCodec.HC_ENTITY_SET_AGE, "HC_ENTITY_SET_AGE");
        checkEq(174, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, "HC_ENTITY_PLAY_AMBIENT_SOUND");
        checkEq(176, HostCallCodec.HC_ENTITY_PANIC, "HC_ENTITY_PANIC");
        for (int op = 165; op <= 168; op++) {
            check(HostCallCodec.isHostCallOp(op), "isHostCallOp " + op);
        }
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENTITY_SET_AGE), "isHostCallOp 172");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND), "isHostCallOp 174");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENTITY_PANIC), "isHostCallOp 176");
        checkEq(423, ClientVfxCodec.SYNC_OP_SET_ENTITY_GLOW_OVERRIDES, "SYNC_OP_SET_ENTITY_GLOW_OVERRIDES");
        check(ClientVfxCodec.isClientSyncOp(423), "isClientSyncOp 423");
        checkEq(426, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, "SYNC_OP_ENTITY_AGE_TICKS");
        check(!ClientVfxCodec.isClientSyncOp(426), "!isClientSyncOp 426");
        check(ClientVfxCodec.isCommonSyncOp(426), "isCommonSyncOp 426");
        checkEq(427, ClientVfxCodec.SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES, "SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES");
        check(ClientVfxCodec.isClientSyncOp(427), "isClientSyncOp 427");
        check(!ClientVfxCodec.isCommonSyncOp(427), "!isCommonSyncOp 427");
        checkEq(429, ClientVfxCodec.SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES, "SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES");
        check(ClientVfxCodec.isClientSyncOp(429), "isClientSyncOp 429");
        check(!ClientVfxCodec.isCommonSyncOp(429), "!isCommonSyncOp 429");
        check(!ClientVfxCodec.isClientSyncOp(460), "!isClientSyncOp 460");
        check(!ClientVfxCodec.isCommonSyncOp(430), "!isCommonSyncOp 430");
        checkEq(433, ClientVfxCodec.SYNC_OP_ENTITY_USE_ITEM_SHOW, "SYNC_OP_ENTITY_USE_ITEM_SHOW");
        check(ClientVfxCodec.isClientSyncOp(433), "isClientSyncOp 433");
        check(!ClientVfxCodec.isCommonSyncOp(433), "!isCommonSyncOp 433");
        check(!ClientVfxCodec.isCommonSyncOp(435), "!isCommonSyncOp 435");
        checkEq(16, ClientVfxCodec.ENTITY_USE_ITEM_SHOW_REQ_BYTES, "ENTITY_USE_ITEM_SHOW_REQ_BYTES");
        checkEq(434, ClientVfxCodec.SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN, "SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN");
        check(ClientVfxCodec.isClientSyncOp(434), "isClientSyncOp 434");
        check(!ClientVfxCodec.isCommonSyncOp(434), "!isCommonSyncOp 434");
        checkEq(16, ClientVfxCodec.ENTITY_NAME_TAG_SET_HIDDEN_SYNC_BYTES, "ENTITY_NAME_TAG_SET_HIDDEN_SYNC_BYTES");
        checkEq(256, ClientVfxCodec.ENTITY_NAME_TAG_HIDDEN_MAX_PER_SLOT, "ENTITY_NAME_TAG_HIDDEN_MAX_PER_SLOT");
        checkEq(1024, ClientVfxCodec.ENTITY_NAME_TAG_HIDDEN_MAX_GLOBAL, "ENTITY_NAME_TAG_HIDDEN_MAX_GLOBAL");
        checkEq(439, ClientVfxCodec.SYNC_OP_ENTITY_TEXTURE_SET, "SYNC_OP_ENTITY_TEXTURE_SET");
        checkEq(440, ClientVfxCodec.SYNC_OP_ENTITY_LAYERS_SET, "SYNC_OP_ENTITY_LAYERS_SET");
        check(ClientVfxCodec.isClientSyncOp(439) && ClientVfxCodec.isClientSyncOp(440), "isClientSyncOp tex/layers");
        check(!ClientVfxCodec.isCommonSyncOp(439) && !ClientVfxCodec.isCommonSyncOp(440), "!isCommonSyncOp tex/layers");
        checkEq(4, ClientVfxCodec.ENTITY_LAYERS_MAX, "ENTITY_LAYERS_MAX");
        checkEq(256, ClientVfxCodec.ENTITY_TEXTURE_MAX_BYTES, "ENTITY_TEXTURE_MAX_BYTES");
        checkEq(512, ClientVfxCodec.ENTITY_TEXTURE_MAX_PER_SLOT, "ENTITY_TEXTURE_MAX_PER_SLOT");
        checkEq(2048, ClientVfxCodec.ENTITY_TEXTURE_MAX_GLOBAL, "ENTITY_TEXTURE_MAX_GLOBAL");
        checkEq(256, ClientVfxCodec.ENTITY_GLOW_MAX_PER_SLOT, "ENTITY_GLOW_MAX_PER_SLOT");
        checkEq(4096, ClientVfxCodec.ENTITY_HIDDEN_MAX_PER_SLOT, "ENTITY_HIDDEN_MAX_PER_SLOT");
        checkEq(256, ClientVfxCodec.ENTITY_INVISIBLE_MAX_PER_SLOT, "ENTITY_INVISIBLE_MAX_PER_SLOT");
        checkEq(16, ClientVfxCodec.ENTITY_INVISIBLE_SYNC_HEADER_BYTES, "ENTITY_INVISIBLE_SYNC_HEADER_BYTES");

        checkEq(16, HostCoreRuntime.EXT_HOOK_ID_EXPLOSION_DETONATE, "EXT_HOOK_ID_EXPLOSION_DETONATE");
        checkEq(0x3158_454D, HostCoreRuntime.EXPLOSION_DETONATE_MAGIC, "EXPLOSION_DETONATE_MAGIC");
        checkEq(0, HostCallCodec.EXPLOSION_KEEP, "i1850: EXPLOSION_KEEP");
        checkEq(1, HostCallCodec.EXPLOSION_DESTROY, "i1850: EXPLOSION_DESTROY");
        checkEq(2, HostCallCodec.EXPLOSION_DESTROY_WITH_DECAY, "i1850: EXPLOSION_DESTROY_WITH_DECAY");
        checkEq(3, HostCallCodec.EXPLOSION_TRIGGER, "i1850: EXPLOSION_TRIGGER");
        checkEq(HostCallCodec.EXPLOSION_KEEP, Mc264ExplosionAnimalOps.blockInteractionCode(null), "i1850: null -> KEEP");
        checkEq(HostCallCodec.EXPLOSION_KEEP, Mc264ExplosionAnimalOps.blockInteractionCode(net.minecraft.world.level.Explosion.BlockInteraction.KEEP), "i1850: KEEP");
        checkEq(HostCallCodec.EXPLOSION_DESTROY, Mc264ExplosionAnimalOps.blockInteractionCode(net.minecraft.world.level.Explosion.BlockInteraction.DESTROY), "i1850: DESTROY");
        checkEq(HostCallCodec.EXPLOSION_DESTROY_WITH_DECAY, Mc264ExplosionAnimalOps.blockInteractionCode(net.minecraft.world.level.Explosion.BlockInteraction.DESTROY_WITH_DECAY), "i1850: DESTROY_WITH_DECAY");
        checkEq(HostCallCodec.EXPLOSION_TRIGGER, Mc264ExplosionAnimalOps.blockInteractionCode(net.minecraft.world.level.Explosion.BlockInteraction.TRIGGER_BLOCK), "i1850: TRIGGER_BLOCK");
        checkEq(1, PlayerOpsCodec.VANILLA_MENU_CRAFTING, "VANILLA_MENU_CRAFTING");

        checkEq(0x494F_504D, McntExtDir.MPOI_MAGIC, "MPOI_MAGIC");
        checkEq(32, McntExtDir.STRIDE_POI_TYPE, "STRIDE_POI_TYPE");
        checkEq(0x5250_564D, McntExtDir.MVPR_MAGIC, "MVPR_MAGIC");
        checkEq(1, McntExtDir.MVPR_VERSION, "MVPR_VERSION");
        checkEq(2, McntExtDir.MVPR_VERSION_V2, "MVPR_VERSION_V2");
        checkEq(48, McntExtDir.STRIDE_VILLAGER_PROF, "STRIDE_VILLAGER_PROF");
        checkEq(56, McntExtDir.STRIDE_VILLAGER_PROF_V2, "STRIDE_VILLAGER_PROF_V2");

        // 2. HostCallCodec 165..168 fail-closed checks.
        byte[] out = new byte[64];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, 165, new byte[16], 16, out, 64), "breed bad len");
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, 165, new byte[20], 20, out, 64), "breed null ad");
        checkEq(0, out[0], "breed null false");

        byte[] badTicks = new byte[16];
        HostCallCodec.putLe32(badTicks, 12, -5);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, 166, badTicks, 16, out, 64), "love neg ticks");
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, 166, new byte[16], 16, out, 64), "love null ad");
        checkEq(0, out[0], "love null false");

        byte[] badKind = new byte[12];
        badKind[0] = 2;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, 167, badKind, 12, out, 64), "targets bad kind");
        checkEq(8,
            Mc264ExplosionAnimalOps.handleHostCall(null, 167, new byte[12], 12, out, 64), "targets outside hook");
        checkEq(0, HostCallCodec.getLe32(out, 0), "targets total 0");

        byte[] remReq = new byte[12];
        HostCallCodec.putLe32(remReq, 4, 1);
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, 168, remReq, 12, out, 64), "remove outside hook");
        checkEq(0, out[0], "remove outside false");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, 168, remReq, 10, out, 64), "remove bad len");

        // SYNC_OP_EXPLOSION_TARGET_REMOVED (562): 8 B (kind:u8, pad:u8[3], index:u32) -> 1 B bool (#1856).
        checkEq(562, CombatEntityCodec.SYNC_OP_EXPLOSION_TARGET_REMOVED, "i1856: op id");
        checkEq(8, CombatEntityCodec.EXPLOSION_TARGET_REMOVED_REQ_BYTES, "i1856: req bytes");
        byte[] etrReq = new byte[8];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLOSION_TARGET_REMOVED, null, 8, out, 1), "i1856: null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLOSION_TARGET_REMOVED, etrReq, 7, out, 1), "i1856: short in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLOSION_TARGET_REMOVED, new byte[9], 9, out, 1), "i1856: long in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLOSION_TARGET_REMOVED, etrReq, 8, out, 0), "i1856: outCap 0");
        for (int p = 1; p <= 3; p++) {
            etrReq[p] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLOSION_TARGET_REMOVED, etrReq, 8, out, 1), "i1856: nonzero pad " + p);
            etrReq[p] = 0;
        }
        out[0] = 9;
        checkEq(1,
            Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLOSION_TARGET_REMOVED, etrReq, 8, out, 1), "i1856: null srv 1B");
        checkEq(0, out[0], "i1856: null srv false");
        check(!Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_BLOCKS, 0L), "i1856: outside hook false");
        boolean hasNettyCodec = Mc264PillarOPr4Test.class.getClassLoader()
            .getResource("io/netty/handler/codec/DecoderException.class") != null;
        net.minecraft.core.BlockPos[] testBlocks = new net.minecraft.core.BlockPos[3];
        if (hasNettyCodec) {
            testBlocks[0] = new net.minecraft.core.BlockPos(1, 64, 1);
            testBlocks[1] = new net.minecraft.core.BlockPos(2, 64, 2);
            testBlocks[2] = new net.minecraft.core.BlockPos(3, 64, 3);
        }
        Mc264ExplosionAnimalOps.withTestExplosion(
            testBlocks,
            new long[] { 101L, 202L },
            () -> {
                byte[] rOut = new byte[64];
                check(!Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_BLOCKS, 0L), "i1856: block 0 initially false");
                byte[] rmB = new byte[16];
                rmB[0] = (byte) HostCallCodec.EXPLOSION_TARGET_BLOCKS;
                HostCallCodec.putLe32(rmB, 4, 2);
                HostCallCodec.putLe32(rmB, 8, 0);
                HostCallCodec.putLe32(rmB, 12, 2);
                checkEq(1, Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_EXPLOSION_REMOVE, rmB, 16, rOut, 1), "i1856: rm blocks rc");
                checkEq(1, rOut[0], "i1856: rm blocks ok");
                byte[] rmE = new byte[12];
                rmE[0] = (byte) HostCallCodec.EXPLOSION_TARGET_ENTITIES;
                HostCallCodec.putLe32(rmE, 4, 1);
                HostCallCodec.putLe32(rmE, 8, 1);
                checkEq(1, Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_EXPLOSION_REMOVE, rmE, 12, rOut, 1), "i1856: rm entity rc");
                checkEq(1, rOut[0], "i1856: rm entity ok");
                // Snapshot indices stay unchanged (entities on both 18-JAR and 52-JAR; BlockPos coords on 52-JAR).
                byte[] eReq = new byte[12];
                eReq[0] = (byte) HostCallCodec.EXPLOSION_TARGET_ENTITIES;
                HostCallCodec.putLe32(eReq, 4, 1);
                HostCallCodec.putLe32(eReq, 8, 1);
                checkEq(16, Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_EXPLOSION_TARGETS, eReq, 12, rOut, 64), "i1856: entity targets len");
                checkEq(2, HostCallCodec.getLe32(rOut, 0), "i1856: entity targets total 2");
                checkEq(202L, HostCallCodec.getLe64(rOut, 8), "i1856: entity targets[1] == 202");
                byte[] tReq = new byte[12];
                tReq[0] = (byte) HostCallCodec.EXPLOSION_TARGET_BLOCKS;
                HostCallCodec.putLe32(tReq, 4, 1);
                HostCallCodec.putLe32(tReq, 8, hasNettyCodec ? 1 : 0);
                checkEq(hasNettyCodec ? 20 : 8, Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_EXPLOSION_TARGETS, tReq, 12, rOut, 64), "i1856: targets unchanged len");
                checkEq(3, HostCallCodec.getLe32(rOut, 0), "i1856: targets total 3");
                if (hasNettyCodec) {
                    checkEq(2, HostCallCodec.getLe32(rOut, 8), "i1856: targets[1].x == 2");
                }
                check(Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_BLOCKS, 0L), "i1856: block 0 removed");
                check(!Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_BLOCKS, 1L), "i1856: block 1 kept");
                check(Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_BLOCKS, 2L), "i1856: block 2 removed");
                check(!Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_BLOCKS, 3L), "i1856: block OOB");
                check(!Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_BLOCKS, 0xFFFF_FFFFL), "i1856: block u32 max");
                check(!Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_ENTITIES, 0L), "i1856: entity 0 kept");
                check(Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_ENTITIES, 1L), "i1856: entity 1 removed");
                check(!Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_ENTITIES, 2L), "i1856: entity OOB");
                check(!Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(2, 0L), "i1856: invalid kind");
                // Even inside an active callback, null server fails closed to false.
                checkEq(1, Mc264ExplosionAnimalOps.syncExplosionTargetRemoved(null, etrReq, 8, rOut, 1), "i1856: null srv in cb");
                checkEq(0, rOut[0], "i1856: null srv in cb false");
            });
        check(!Mc264ExplosionAnimalOps.isTargetRemovedInActiveCallback(HostCallCodec.EXPLOSION_TARGET_BLOCKS, 0L), "i1856: after exit false");
        // HC_ENTITY_SET_AGE (172): 12 B (entity_bits:u64, age:i32) -> 1 B bool.
        byte[] ageReq = new byte[12];
        HostCallCodec.putLe64(ageReq, 0, (1L << 32) | 42L);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, null, 12, out, 1),
            "set_age null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 11, out, 1),
            "set_age short inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, new byte[13], 13, out, 1),
            "set_age long inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, new byte[8], 12, out, 1),
            "set_age short backing array");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 12, null, 1),
            "set_age null out");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 12, out, 0),
            "set_age zero outCap");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 12, new byte[0], 1),
            "set_age empty out array");
        for (int age : new int[] { Integer.MIN_VALUE, -24_000, -1, 0, 1, 6_000, 120_000, Integer.MAX_VALUE }) {
            HostCallCodec.putLe32(ageReq, 8, age);
            out[0] = 9;
            checkEq(1,
                Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 12, out, 1),
                "set_age null ad accepts age " + age);
            checkEq(0, out[0], "set_age null ad returns false for age " + age);
        }
        check(!Mc264ExplosionAnimalOps.applyEntitySetAge(null, 0), "applyEntitySetAge null entity false");

        // HC_ENTITY_PLAY_AMBIENT_SOUND (174): 8 B (entity_bits:u64) -> 1 B bool.
        byte[] ambReq = new byte[8];
        HostCallCodec.putLe64(ambReq, 0, (1L << 32) | 42L);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, null, 8, out, 1),
            "ambient null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 7, out, 1),
            "ambient short inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, new byte[9], 9, out, 1),
            "ambient long inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, new byte[4], 8, out, 1),
            "ambient short backing array");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 8, null, 1),
            "ambient null out");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 8, out, 0),
            "ambient zero outCap");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 8, new byte[0], 1),
            "ambient empty out array");
        out[0] = 9;
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 8, out, 1),
            "ambient null ad returns 1 B");
        checkEq(0, out[0], "ambient null ad returns false");
        out[0] = 9;
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, new byte[8], 8, out, 1),
            "ambient zero entity returns 1 B");
        checkEq(0, out[0], "ambient zero entity returns false");
        check(!Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(null), "applyEntityPlayAmbientSound null entity false");

        // HC_ENTITY_PANIC (176): 20 B (entity_bits:u64, attacker_bits:u64, ticks:i32) -> 1 B bool.
        byte[] panicReq = new byte[20];
        HostCallCodec.putLe64(panicReq, 0, (1L << 32) | 42L);
        HostCallCodec.putLe64(panicReq, 8, (1L << 32) | 7L);
        HostCallCodec.putLe32(panicReq, 16, 100);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, null, 20, out, 1),
            "panic null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 19, out, 1),
            "panic short inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, new byte[21], 21, out, 1),
            "panic long inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, new byte[16], 20, out, 1),
            "panic short backing array");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 20, null, 1),
            "panic null out");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 20, out, 0),
            "panic zero outCap");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 20, new byte[0], 1),
            "panic empty out array");
        for (int ticks : new int[] { Integer.MIN_VALUE, -1, 0, 1, 100, 1_200, 1_201, Integer.MAX_VALUE }) {
            HostCallCodec.putLe32(panicReq, 16, ticks);
            out[0] = 9;
            checkEq(1,
                Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 20, out, 1),
                "panic null ad returns 1 B for ticks " + ticks);
            checkEq(0, out[0], "panic null ad returns false for ticks " + ticks);
        }
        check(!Mc264ExplosionAnimalOps.applyEntityPanic(null, null, 100), "applyEntityPanic null entity false");
        checkEq(0, Mc264ExplosionAnimalOps.activePanicCount(), "no active panics after rejected calls");
        verifyExplosionAnimalOpsBytecode();
        verifyPanicDamageTypeTags();

        // #1031: SYNC_OP_ENTITY_EYE_HEIGHT (34): 8 B (entity_bits:u64) -> 1 B (0) or 5 B (1, f32 LE).
        checkEq(34, PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT, "SYNC_OP_ENTITY_EYE_HEIGHT");
        checkEq(8, PlayerOpsCodec.ENTITY_EYE_HEIGHT_REQ_BYTES, "ENTITY_EYE_HEIGHT_REQ_BYTES");
        checkEq(5, PlayerOpsCodec.ENTITY_EYE_HEIGHT_RESP_BYTES, "ENTITY_EYE_HEIGHT_RESP_BYTES");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT), "isPlayerSyncOp 34");
        byte[] eyeReq = new byte[8];
        PlayerOpsCodec.putLe64(eyeReq, 0, (1L << 32) | 42L);
        byte[] eyeOut = new byte[5];
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, null, 8, eyeOut, 5), "eye_height null in");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, eyeReq, 7, eyeOut, 5), "eye_height short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, new byte[9], 9, eyeOut, 5), "eye_height long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, new byte[4], 8, eyeOut, 5), "eye_height short in array");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, eyeReq, 8, null, 5), "eye_height null out");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, eyeReq, 8, eyeOut, 4), "eye_height short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, eyeReq, 8, new byte[4], 5), "eye_height short out array");
        Mc264PlayerOps pOps = new Mc264PlayerOps(null);
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(eyeReq, 0, badId);
            eyeOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT, eyeReq, 8, eyeOut, 5),
                "eye_height routed before server-thread check for id=" + badId);
            checkEq(0, eyeOut[0], "eye_height absent for null srv/adapter id=" + badId);
        }
        eyeOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityEyeHeight(null, eyeOut), "encodeEntityEyeHeight null len");
        checkEq(0, eyeOut[0], "encodeEntityEyeHeight null absent");
        verifyEntityInspectEyeHeightBytecode();

        // #1381: SYNC_OP_ENTITY_OWNER (531, common, read-only): 8 B -> 1 B (0) or 9 B (1, u64 LE).
        checkEq(531, CombatEntityCodec.SYNC_OP_ENTITY_OWNER, "SYNC_OP_ENTITY_OWNER");
        checkEq(8, CombatEntityCodec.ENTITY_OWNER_REQ_BYTES, "ENTITY_OWNER_REQ_BYTES");
        checkEq(9, CombatEntityCodec.ENTITY_OWNER_RESP_BYTES, "ENTITY_OWNER_RESP_BYTES");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_OWNER), "isCombatEntitySyncOp 531");
        byte[] ownReq = new byte[8];
        PlayerOpsCodec.putLe64(ownReq, 0, (1L << 32) | 42L);
        byte[] ownOut = new byte[9];
        checkEq(-1, Mc264EntityInspect.syncEntityOwner(null, null, null, 8, ownOut, 9), "entity_owner null in");
        checkEq(-1, Mc264EntityInspect.syncEntityOwner(null, null, ownReq, 7, ownOut, 9), "entity_owner short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityOwner(null, null, new byte[9], 9, ownOut, 9), "entity_owner long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityOwner(null, null, new byte[4], 8, ownOut, 9), "entity_owner short in array");
        checkEq(-1, Mc264EntityInspect.syncEntityOwner(null, null, ownReq, 8, null, 9), "entity_owner null out");
        checkEq(-1, Mc264EntityInspect.syncEntityOwner(null, null, ownReq, 8, ownOut, 8), "entity_owner short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityOwner(null, null, ownReq, 8, new byte[8], 9), "entity_owner short out array");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(ownReq, 0, badId);
            ownOut[0] = 9;
            checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_OWNER, ownReq, 8, ownOut, 9),
                "entity_owner routed via Mc264EntityCombat for id=" + badId);
            checkEq(0, ownOut[0], "entity_owner absent for null srv/adapter id=" + badId);
        }
        ownOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityOwner(null, ownOut), "encodeEntityOwner null len");
        checkEq(0, ownOut[0], "encodeEntityOwner null absent");

        // #1866: SYNC_OP_ENTITY_OWNER_UUID (564, common, read-only): 8 B -> 1 B (0) or 17 B (1, hi/lo u64 LE).
        checkEq(564, CombatEntityCodec.SYNC_OP_ENTITY_OWNER_UUID, "SYNC_OP_ENTITY_OWNER_UUID");
        checkEq(8, CombatEntityCodec.ENTITY_OWNER_UUID_REQ_BYTES, "ENTITY_OWNER_UUID_REQ_BYTES");
        checkEq(17, CombatEntityCodec.ENTITY_OWNER_UUID_RESP_BYTES, "ENTITY_OWNER_UUID_RESP_BYTES");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_OWNER_UUID), "isCombatEntitySyncOp 564");
        byte[] ouReq = new byte[8];
        PlayerOpsCodec.putLe64(ouReq, 0, (1L << 32) | 42L);
        byte[] ouOut = new byte[17];
        checkEq(-1, Mc264EntityInspect.syncEntityOwnerUuid(null, null, null, 8, ouOut, 17), "entity_owner_uuid null in");
        checkEq(-1, Mc264EntityInspect.syncEntityOwnerUuid(null, null, ouReq, 7, ouOut, 17), "entity_owner_uuid short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityOwnerUuid(null, null, new byte[9], 9, ouOut, 17), "entity_owner_uuid long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityOwnerUuid(null, null, new byte[4], 8, ouOut, 17), "entity_owner_uuid short in array");
        checkEq(-1, Mc264EntityInspect.syncEntityOwnerUuid(null, null, ouReq, 8, null, 17), "entity_owner_uuid null out");
        checkEq(-1, Mc264EntityInspect.syncEntityOwnerUuid(null, null, ouReq, 8, ouOut, 16), "entity_owner_uuid short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityOwnerUuid(null, null, ouReq, 8, new byte[16], 17), "entity_owner_uuid short out array");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(ouReq, 0, badId);
            ouOut[0] = 9;
            checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_OWNER_UUID, ouReq, 8, ouOut, 17),
                "entity_owner_uuid routed via Mc264EntityCombat for id=" + badId);
            checkEq(0, ouOut[0], "entity_owner_uuid absent for null srv/adapter id=" + badId);
        }
        ouOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityOwnerUuid(null, ouOut), "encodeEntityOwnerUuid null len");
        checkEq(0, ouOut[0], "encodeEntityOwnerUuid null absent");

        // #1522: SYNC_OP_ARROW_COLOR (542, client-only, read-only): 8 B -> 1 B (0) or 5 B (1, rgba u32 LE).
        checkEq(542, CombatEntityCodec.SYNC_OP_ARROW_COLOR, "SYNC_OP_ARROW_COLOR");
        checkEq(8, CombatEntityCodec.ARROW_COLOR_REQ_BYTES, "ARROW_COLOR_REQ_BYTES");
        checkEq(5, CombatEntityCodec.ARROW_COLOR_RESP_BYTES, "ARROW_COLOR_RESP_BYTES");
        checkEq(-1, CombatEntityCodec.ARROW_NO_EFFECT_COLOR, "ARROW_NO_EFFECT_COLOR");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ARROW_COLOR), "isCombatEntitySyncOp 542");
        byte[] acReq = new byte[8];
        PlayerOpsCodec.putLe64(acReq, 0, (1L << 32) | 42L);
        byte[] acOut = new byte[5];
        checkEq(-1, Mc264EntityInspect.syncArrowColor(null, null, null, 8, acOut, 5), "arrow_color null in");
        checkEq(-1, Mc264EntityInspect.syncArrowColor(null, null, acReq, 7, acOut, 5), "arrow_color short inLen");
        checkEq(-1, Mc264EntityInspect.syncArrowColor(null, null, new byte[9], 9, acOut, 5), "arrow_color long inLen");
        checkEq(-1, Mc264EntityInspect.syncArrowColor(null, null, new byte[4], 8, acOut, 5), "arrow_color short in array");
        checkEq(-1, Mc264EntityInspect.syncArrowColor(null, null, acReq, 8, null, 5), "arrow_color null out");
        checkEq(-1, Mc264EntityInspect.syncArrowColor(null, null, acReq, 8, acOut, 4), "arrow_color short outCap");
        checkEq(-1, Mc264EntityInspect.syncArrowColor(null, null, acReq, 8, new byte[4], 5), "arrow_color short out array");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(acReq, 0, badId);
            acOut[0] = 9;
            checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ARROW_COLOR, acReq, 8, acOut, 5),
                "arrow_color routed via Mc264EntityCombat for id=" + badId);
            checkEq(0, acOut[0], "arrow_color absent for null srv/adapter id=" + badId);
        }
        checkEq(1, Mc264EntityInspect.encodeArrowColor(null, acOut), "encodeArrowColor null len");
        checkEq(0, acOut[0], "encodeArrowColor null absent");
        checkEq(1, Mc264EntityInspect.encodeArrowColorRaw(-1, acOut), "encodeArrowColorRaw -1 len");
        checkEq(0, acOut[0], "encodeArrowColorRaw -1 absent");
        // PotionContents.BASE_POTION_COLOR = -13083194 (0xFF385DC6) -> 0x385DC6FF.
        checkEq(5, Mc264EntityInspect.encodeArrowColorRaw(-13083194, acOut), "encodeArrowColorRaw base len");
        checkEq(1, acOut[0], "encodeArrowColorRaw base present");
        checkEq(0x385D_C6FF, PlayerOpsCodec.le32(acOut, 1), "encodeArrowColorRaw base rgba");
        // 24-bit custom_color (0x00123456) and white (0x00FFFFFF) become opaque 0xRRGGBBFF.
        checkEq(5, Mc264EntityInspect.encodeArrowColorRaw(0x0012_3456, acOut), "encodeArrowColorRaw custom len");
        checkEq(0x1234_56FF, PlayerOpsCodec.le32(acOut, 1), "encodeArrowColorRaw custom rgba");

        // #1602: SYNC_OP_ENTITY_MAX_HEALTH (both-side, read-only): 8 B -> 1 B (0) or 5 B (1, f32 LE).
        checkEq(546, CombatEntityCodec.SYNC_OP_ENTITY_MAX_HEALTH, "SYNC_OP_ENTITY_MAX_HEALTH");
        checkEq(8, CombatEntityCodec.ENTITY_MAX_HEALTH_REQ_BYTES, "ENTITY_MAX_HEALTH_REQ_BYTES");
        checkEq(5, CombatEntityCodec.ENTITY_MAX_HEALTH_RESP_BYTES, "ENTITY_MAX_HEALTH_RESP_BYTES");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_MAX_HEALTH), "isCombatEntitySyncOp max_health");
        byte[] mhReq = new byte[8];
        byte[] mhOut = new byte[5];
        checkEq(-1, Mc264EntityInspect.syncEntityMaxHealth(null, null, null, 8, mhOut, 5), "mh null in");
        checkEq(-1, Mc264EntityInspect.syncEntityMaxHealth(null, null, mhReq, 7, mhOut, 5), "mh short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityMaxHealth(null, null, new byte[9], 9, mhOut, 5), "mh long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityMaxHealth(null, null, mhReq, 8, null, 5), "mh null out");
        checkEq(-1, Mc264EntityInspect.syncEntityMaxHealth(null, null, mhReq, 8, mhOut, 4), "mh short outCap");
        for (long badId : new long[]{0L, 42L, 1L << 32, (1L << 32) | 42L}) {
            PlayerOpsCodec.putLe64(mhReq, 0, badId);
            mhOut[0] = 9;
            checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_MAX_HEALTH, mhReq, 8, mhOut, 5), "mh routed " + badId);
            checkEq(0, mhOut[0], "mh absent null srv/adapter " + badId);
        }
        checkEq(1, Mc264EntityInspect.encodeEntityMaxHealth(null, mhOut), "mh null entity len");
        checkEq(0, mhOut[0], "mh null entity absent");
        checkEq(1, Mc264EntityInspect.encodeEntityMaxHealthRaw(Float.NaN, mhOut), "mh NaN");
        checkEq(1, Mc264EntityInspect.encodeEntityMaxHealthRaw(Float.POSITIVE_INFINITY, mhOut), "mh +Inf");
        checkEq(1, Mc264EntityInspect.encodeEntityMaxHealthRaw(-1.0f, mhOut), "mh negative");
        checkEq(5, Mc264EntityInspect.encodeEntityMaxHealthRaw(-0.0f, mhOut), "mh -0.0 len");
        checkEq(0, PlayerOpsCodec.le32(mhOut, 1), "mh -0.0 folded to +0.0");
        checkEq(5, Mc264EntityInspect.encodeEntityMaxHealthRaw(26.0f, mhOut), "mh 26.0 len");

        // #1658: SYNC_OP_ENTITY_RIDING_POSITION (551) and SYNC_OP_ENTITY_PARTS (552), both-side read-only.
        checkEq(551, CombatEntityCodec.SYNC_OP_ENTITY_RIDING_POSITION, "i1658: riding pos op");
        checkEq(552, CombatEntityCodec.SYNC_OP_ENTITY_PARTS, "i1658: parts op");
        checkEq(25, CombatEntityCodec.ENTITY_RIDING_POS_RESP_BYTES, "i1658: riding pos resp");
        checkEq(772, CombatEntityCodec.ENTITY_PARTS_MAX_RESP_BYTES, "i1658: parts max resp");
        byte[] rpReq = new byte[8];
        byte[] rpOut = new byte[25];
        checkEq(-1, Mc264EntityInspect.syncEntityRidingPosition(null, null, null, 8, rpOut, 25), "i1658: rp null in");
        checkEq(-1, Mc264EntityInspect.syncEntityRidingPosition(null, null, rpReq, 7, rpOut, 25), "i1658: rp short in");
        checkEq(-1, Mc264EntityInspect.syncEntityRidingPosition(null, null, rpReq, 8, rpOut, 24), "i1658: rp short out");
        for (long badId : new long[]{0L, 42L, 1L << 32, (1L << 32) | 42L}) {
            PlayerOpsCodec.putLe64(rpReq, 0, badId);
            rpOut[0] = 9;
            checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_RIDING_POSITION, rpReq, 8, rpOut, 25), "i1658: rp routed " + badId);
            checkEq(0, rpOut[0], "i1658: rp absent " + badId);
        }
        checkEq(1, Mc264EntityInspect.encodeEntityRidingPosition(null, rpOut), "i1658: rp null entity");
        checkEq(1, Mc264EntityInspect.encodeEntityRidingPositionRaw(Double.NaN, 0.0, 0.0, rpOut), "i1658: rp NaN");
        checkEq(1, Mc264EntityInspect.encodeEntityRidingPositionRaw(0.0, Double.NEGATIVE_INFINITY, 0.0, rpOut), "i1658: rp -Inf");
        checkEq(25, Mc264EntityInspect.encodeEntityRidingPositionRaw(-0.0, 64.5, -3.25, rpOut), "i1658: rp valid len");
        checkEq(1, rpOut[0], "i1658: rp present");
        checkEq(0L, PlayerOpsCodec.le64(rpOut, 1), "i1658: rp -0.0 folded");
        checkEq(Double.doubleToRawLongBits(64.5), PlayerOpsCodec.le64(rpOut, 9), "i1658: rp y");
        checkEq(Double.doubleToRawLongBits(-3.25), PlayerOpsCodec.le64(rpOut, 17), "i1658: rp z");

        byte[] epOut = new byte[772];
        checkEq(-1, Mc264EntityInspect.syncEntityParts(null, null, null, 8, epOut, 772), "i1658: ep null in");
        checkEq(-1, Mc264EntityInspect.syncEntityParts(null, null, rpReq, 7, epOut, 772), "i1658: ep short in");
        checkEq(-1, Mc264EntityInspect.syncEntityParts(null, null, rpReq, 8, epOut, 3), "i1658: ep short out");
        checkEq(4, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_PARTS, rpReq, 8, epOut, 772), "i1658: ep routed absent");
        checkEq(0, PlayerOpsCodec.le32(epOut, 0), "i1658: ep count 0");
        net.minecraft.world.phys.AABB[] sample = new net.minecraft.world.phys.AABB[20];
        sample[0] = new net.minecraft.world.phys.AABB(-0.0, 1.0, 2.0, 3.0, 4.0, 5.0);
        sample[1] = new net.minecraft.world.phys.AABB(Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0);
        for (int i = 2; i < 20; i++) {
            sample[i] = new net.minecraft.world.phys.AABB(i, 0.0, 0.0, i + 1, 1.0, 1.0);
        }
        checkEq(772, Mc264EntityInspect.encodeEntityPartBoxes(sample, epOut, 772), "i1658: ep capped at 16");
        checkEq(16, PlayerOpsCodec.le32(epOut, 0), "i1658: ep count 16");
        checkEq(0L, PlayerOpsCodec.le64(epOut, 4), "i1658: ep -0.0 folded");
        checkEq(Double.doubleToRawLongBits(2.0), PlayerOpsCodec.le64(epOut, 52), "i1658: ep skipped NaN box");
        checkEq(52, Mc264EntityInspect.encodeEntityPartBoxes(sample, epOut, 60), "i1658: ep clamped to outCap");
        checkEq(1, PlayerOpsCodec.le32(epOut, 0), "i1658: ep count 1");

        // #1715: SYNC_OP_ENTITY_LEASH_HOLDER (553), both-side read-only: 8 B -> 8 B (0 = ENTITY_NULL).
        checkEq(553, CombatEntityCodec.SYNC_OP_ENTITY_LEASH_HOLDER, "i1715: leash holder op");
        checkEq(8, CombatEntityCodec.ENTITY_LEASH_HOLDER_REQ_BYTES, "i1715: req bytes");
        checkEq(8, CombatEntityCodec.ENTITY_LEASH_HOLDER_RESP_BYTES, "i1715: resp bytes");
        byte[] lhOut = new byte[8];
        checkEq(-1, Mc264EntityInspect.syncEntityLeashHolder(null, null, null, 8, lhOut, 8), "i1715: null in");
        checkEq(-1, Mc264EntityInspect.syncEntityLeashHolder(null, null, rpReq, 7, lhOut, 8), "i1715: short in");
        checkEq(-1, Mc264EntityInspect.syncEntityLeashHolder(null, null, new byte[9], 9, lhOut, 8), "i1715: long in");
        checkEq(-1, Mc264EntityInspect.syncEntityLeashHolder(null, null, rpReq, 8, null, 8), "i1715: null out");
        checkEq(-1, Mc264EntityInspect.syncEntityLeashHolder(null, null, rpReq, 8, lhOut, 7), "i1715: short out");
        for (long badId : new long[]{0L, 42L, 1L << 32, (1L << 32) | 42L}) {
            PlayerOpsCodec.putLe64(rpReq, 0, badId);
            PlayerOpsCodec.putLe64(lhOut, 0, 123L);
            checkEq(8, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_LEASH_HOLDER, rpReq, 8, lhOut, 8), "i1715: routed " + badId);
            checkEq(0L, PlayerOpsCodec.le64(lhOut, 0), "i1715: null for " + badId);
        }
        checkEq(8, Mc264EntityInspect.encodeEntityLeashHolder(null, lhOut), "i1715: null entity len");
        checkEq(0L, PlayerOpsCodec.le64(lhOut, 0), "i1715: null entity 0");
        checkEq(8, Mc264EntityInspect.encodeEntityLeashHolderId(0, lhOut), "i1715: id 0 len");
        checkEq(0L, PlayerOpsCodec.le64(lhOut, 0), "i1715: id 0 -> 0");
        checkEq(8, Mc264EntityInspect.encodeEntityLeashHolderId(77, lhOut), "i1715: id 77 len");
        checkEq(Mc264Adapter.liveEntityId(77), PlayerOpsCodec.le64(lhOut, 0), "i1715: id 77 packed");

        // #1733: SYNC_OP_LOCAL_PLAYER_ENTITY (554), client-only read-only: 0 B -> 8 B (0 = ENTITY_NULL).
        checkEq(554, CombatEntityCodec.SYNC_OP_LOCAL_PLAYER_ENTITY, "i1733: op");
        checkEq(0, CombatEntityCodec.LOCAL_PLAYER_ENTITY_REQ_BYTES, "i1733: req bytes");
        checkEq(8, CombatEntityCodec.LOCAL_PLAYER_ENTITY_RESP_BYTES, "i1733: resp bytes");
        byte[] lpOut = new byte[8];
        checkEq(-1, Mc264EntityTraitsClient.syncLocalPlayerEntity(null, 1, lpOut, 8), "i1733: non-empty in");
        checkEq(-1, Mc264EntityTraitsClient.syncLocalPlayerEntity(null, 0, null, 8), "i1733: null out");
        checkEq(-1, Mc264EntityTraitsClient.syncLocalPlayerEntity(null, 0, lpOut, 7), "i1733: short out");
        PlayerOpsCodec.putLe64(lpOut, 0, 999L);
        checkEq(8, Mc264EntityTraitsClient.syncLocalPlayerEntity(null, 0, lpOut, 8), "i1733: null mc len");
        checkEq(0L, PlayerOpsCodec.le64(lpOut, 0), "i1733: null mc -> 0");
        checkEq(8, Mc264EntityTraitsClient.encodeLocalPlayerEntityId(0, lpOut), "i1733: id 0 len");
        checkEq(0L, PlayerOpsCodec.le64(lpOut, 0), "i1733: id 0 -> 0");
        checkEq(8, Mc264EntityTraitsClient.encodeLocalPlayerEntityId(321, lpOut), "i1733: id 321 len");
        checkEq(Mc264Adapter.liveEntityId(321), PlayerOpsCodec.le64(lpOut, 0), "i1733: id 321 packed");

        // #1753: SYNC_OP_ENTITY_FUSE (555), both-side read-only: 8 B -> 4 B (-1 = absent/non-TNT).
        checkEq(555, CombatEntityCodec.SYNC_OP_ENTITY_FUSE, "i1753: op");
        checkEq(8, CombatEntityCodec.ENTITY_FUSE_REQ_BYTES, "i1753: req bytes");
        checkEq(4, CombatEntityCodec.ENTITY_FUSE_RESP_BYTES, "i1753: resp bytes");
        byte[] fuOut = new byte[4];
        checkEq(-1, Mc264EntityInspect.syncEntityFuse(null, null, null, 8, fuOut, 4), "i1753: null in");
        checkEq(-1, Mc264EntityInspect.syncEntityFuse(null, null, rpReq, 7, fuOut, 4), "i1753: short in");
        checkEq(-1, Mc264EntityInspect.syncEntityFuse(null, null, new byte[9], 9, fuOut, 4), "i1753: long in");
        checkEq(-1, Mc264EntityInspect.syncEntityFuse(null, null, rpReq, 8, null, 4), "i1753: null out");
        checkEq(-1, Mc264EntityInspect.syncEntityFuse(null, null, rpReq, 8, fuOut, 3), "i1753: short out");
        for (long badId : new long[]{0L, 42L, 1L << 32, (1L << 32) | 42L}) {
            PlayerOpsCodec.putLe64(rpReq, 0, badId);
            PlayerOpsCodec.putLe32(fuOut, 0, 99);
            checkEq(4, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_FUSE, rpReq, 8, fuOut, 4), "i1753: routed " + badId);
            checkEq(-1, PlayerOpsCodec.le32(fuOut, 0), "i1753: -1 for " + badId);
        }
        checkEq(4, Mc264EntityInspect.encodeEntityFuse(null, fuOut), "i1753: null entity len");
        checkEq(-1, PlayerOpsCodec.le32(fuOut, 0), "i1753: null entity -1");
        checkEq(4, Mc264EntityInspect.encodeEntityFuseRaw(-3, fuOut), "i1753: neg clamp len");
        checkEq(0, PlayerOpsCodec.le32(fuOut, 0), "i1753: neg clamped to 0");
        checkEq(4, Mc264EntityInspect.encodeEntityFuseRaw(0, fuOut), "i1753: 0 len");
        checkEq(0, PlayerOpsCodec.le32(fuOut, 0), "i1753: 0");
        checkEq(4, Mc264EntityInspect.encodeEntityFuseRaw(80, fuOut), "i1753: 80 len");
        checkEq(80, PlayerOpsCodec.le32(fuOut, 0), "i1753: 80");
        checkEq(1, mhOut[0], "mh 26.0 present");
        checkEq(Float.floatToRawIntBits(26.0f), PlayerOpsCodec.le32(mhOut, 1), "mh 26.0 bits");
        checkEq(5, Mc264EntityInspect.encodeArrowColorRaw(0x00FF_FFFF, acOut), "encodeArrowColorRaw white len");
        checkEq(0xFFFF_FFFF, PlayerOpsCodec.le32(acOut, 1), "encodeArrowColorRaw white rgba");
        checkEq(5, Mc264EntityInspect.encodeArrowColorRaw(0xFF00_0000, acOut), "encodeArrowColorRaw black len");
        checkEq(0x0000_00FF, PlayerOpsCodec.le32(acOut, 1), "encodeArrowColorRaw black rgba");

        // #1442: SYNC_OP_ENTITY_PLACEMENT (539, common, read-only): 12 B -> 1 B (0) or 41 B (1, dim, pos[3], yaw, pitch, body_yaw).
        checkEq(539, CombatEntityCodec.SYNC_OP_ENTITY_PLACEMENT, "SYNC_OP_ENTITY_PLACEMENT");
        checkEq(12, CombatEntityCodec.ENTITY_PLACEMENT_REQ_BYTES, "ENTITY_PLACEMENT_REQ_BYTES");
        checkEq(41, CombatEntityCodec.ENTITY_PLACEMENT_RESP_BYTES, "ENTITY_PLACEMENT_RESP_BYTES");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_PLACEMENT), "isCombatEntitySyncOp 539");
        byte[] plReq = new byte[12];
        PlayerOpsCodec.putLe64(plReq, 0, (1L << 32) | 42L);
        PlayerOpsCodec.putLe32(plReq, 8, Float.floatToRawIntBits(0.5f));
        byte[] plOut = new byte[41];
        checkEq(-1, Mc264EntityInspect.syncEntityPlacement(null, null, null, 12, plOut, 41), "entity_placement null in");
        checkEq(-1, Mc264EntityInspect.syncEntityPlacement(null, null, plReq, 11, plOut, 41), "entity_placement short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityPlacement(null, null, new byte[13], 13, plOut, 41), "entity_placement long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityPlacement(null, null, new byte[8], 12, plOut, 41), "entity_placement short in array");
        checkEq(-1, Mc264EntityInspect.syncEntityPlacement(null, null, plReq, 12, null, 41), "entity_placement null out");
        checkEq(-1, Mc264EntityInspect.syncEntityPlacement(null, null, plReq, 12, plOut, 40), "entity_placement short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityPlacement(null, null, plReq, 12, new byte[40], 41), "entity_placement short out array");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(plReq, 0, badId);
            plOut[0] = 9;
            checkEq(1, Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_ENTITY_PLACEMENT, plReq, 12, plOut, 41),
                "entity_placement routed via Mc264EntityCombat for id=" + badId);
            checkEq(0, plOut[0], "entity_placement absent for null srv/adapter id=" + badId);
        }
        for (float badPt : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            PlayerOpsCodec.putLe64(plReq, 0, (1L << 32) | 42L);
            PlayerOpsCodec.putLe32(plReq, 8, Float.floatToRawIntBits(badPt));
            plOut[0] = 9;
            checkEq(1, Mc264EntityInspect.syncEntityPlacement(null, null, plReq, 12, plOut, 41),
                "entity_placement non-finite pt=" + badPt);
            checkEq(0, plOut[0], "entity_placement absent for non-finite pt=" + badPt);
        }
        plOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityPlacement(null, 0.5f, plOut), "encodeEntityPlacement null len");
        checkEq(0, plOut[0], "encodeEntityPlacement null absent");

        // #1439: SYNC_OP_SET_BLOCKS_HIDDEN (437, client-only, mutating): 16 + 12*N B -> 4 B u32 ready count.
        {
            checkEq(437, com.marrow.hostcore.ClientVfxCodec.SYNC_OP_SET_BLOCKS_HIDDEN, "SYNC_OP_SET_BLOCKS_HIDDEN");
            check(com.marrow.hostcore.ClientVfxCodec.isClientSyncOp(437), "isClientSyncOp 437");
            check(!com.marrow.hostcore.ClientVfxCodec.isCommonSyncOp(437), "!isCommonSyncOp 437");
            checkEq(16, com.marrow.hostcore.ClientVfxCodec.BLOCKS_HIDDEN_SYNC_HEADER_BYTES, "BLOCKS_HIDDEN_SYNC_HEADER_BYTES");
            checkEq(16_384, com.marrow.hostcore.ClientVfxCodec.BLOCKS_HIDDEN_MAX_PER_CALL, "BLOCKS_HIDDEN_MAX_PER_CALL");
            checkEq(262_144, com.marrow.hostcore.ClientVfxCodec.BLOCKS_HIDDEN_MAX_GLOBAL, "BLOCKS_HIDDEN_MAX_GLOBAL");
            Mc264HiddenBlocks.onWorldSwap();
            try {
                byte[] out4 = new byte[4];
                it.unimi.dsi.fastutil.longs.LongOpenHashSet dirty = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
                byte[] req1 = new byte[28];
                PlayerOpsCodec.putLe32(req1, 0, 2);
                PlayerOpsCodec.putLe32(req1, 4, 0);
                PlayerOpsCodec.putLe32(req1, 8, 1);
                req1[12] = 1;
                PlayerOpsCodec.putLe32(req1, 16, 0);
                PlayerOpsCodec.putLe32(req1, 20, 64);
                PlayerOpsCodec.putLe32(req1, 24, 15);

                checkEq(-1, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, null, 28, out4, 4, dirty), "bh null in");
                checkEq(-1, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 15, out4, 4, dirty), "bh short hdr");
                checkEq(-1, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 27, out4, 4, dirty), "bh bad len");
                checkEq(-1, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 3, dirty), "bh short out");
                req1[12] = 2;
                checkEq(-1, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, dirty), "bh bad hidden byte");
                req1[12] = 1;
                req1[13] = 1;
                checkEq(-1, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, dirty), "bh nonzero pad");
                req1[13] = 0;
                check(!Mc264HiddenBlocks.hasAnyHidden(), "bh still empty after rejects");

                checkEq(4, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, dirty), "bh hide rc");
                checkEq(0, PlayerOpsCodec.le32(out4, 0), "bh hide initially unready");
                check(Mc264HiddenBlocks.hasAnyHidden(), "bh hasAnyHidden");
                check(Mc264HiddenBlocks.hasAnyPending(), "bh hasAnyPending");
                check(Mc264HiddenBlocks.isHidden(0, 0, 64, 15), "bh isHidden");
                check(Mc264HiddenBlocks.isHiddenBySlot(2, 0, 0, 64, 15), "bh isHiddenBySlot 2");
                check(!Mc264HiddenBlocks.isHiddenBySlot(3, 0, 0, 64, 15), "bh !isHiddenBySlot 3");
                long sec0 = Mc264HiddenBlocks.packSection(0, 4, 0);
                checkEq(4, dirty.size(), "bh 4 dirty sections (self + 3 faces)");
                check(dirty.contains(sec0), "bh dirty self");
                check(dirty.contains(Mc264HiddenBlocks.packSection(-1, 4, 0)), "bh dirty -X");
                check(dirty.contains(Mc264HiddenBlocks.packSection(0, 3, 0)), "bh dirty -Y");
                check(dirty.contains(Mc264HiddenBlocks.packSection(0, 4, 1)), "bh dirty +Z");

                long g1 = Mc264HiddenBlocks.hiddenGen(0, sec0);
                Mc264HiddenBlocks.markPublished(0, sec0, g1);
                check(!Mc264HiddenBlocks.hasAnyPending(), "bh pending cleared after publish");
                dirty.clear();
                checkEq(4, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, dirty), "bh poll rc");
                checkEq(1, PlayerOpsCodec.le32(out4, 0), "bh poll ready=1");
                checkEq(0, dirty.size(), "bh poll does not re-dirty");

                PlayerOpsCodec.putLe32(req1, 0, 3);
                checkEq(4, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, dirty), "bh slot3 hide");
                checkEq(1, PlayerOpsCodec.le32(out4, 0), "bh slot3 already hidden ready=1");
                checkEq(1, Mc264HiddenBlocks.totalHiddenCount(), "bh distinct count stays 1");
                PlayerOpsCodec.putLe32(req1, 0, 2);
                req1[12] = 0;
                checkEq(4, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, dirty), "bh slot2 unhide");
                checkEq(0, PlayerOpsCodec.le32(out4, 0), "bh still hidden by slot3 -> unready");
                check(Mc264HiddenBlocks.isHidden(0, 0, 64, 15), "bh stays hidden");
                check(!Mc264HiddenBlocks.isHiddenBySlot(2, 0, 0, 64, 15), "bh slot2 removed");

                PlayerOpsCodec.putLe32(req1, 0, 3);
                dirty.clear();
                checkEq(4, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, dirty), "bh slot3 unhide");
                checkEq(0, PlayerOpsCodec.le32(out4, 0), "bh unhide waits for publish");
                check(!Mc264HiddenBlocks.hasAnyHidden(), "bh no longer hidden");
                check(Mc264HiddenBlocks.hasAnyPending(), "bh unhide still pending");
                checkEq(4, dirty.size(), "bh unhide dirties self + 3 neighbors");
                long g2 = Mc264HiddenBlocks.hiddenGen(0, sec0);
                check(g2 > g1, "bh gen monotonic");
                Mc264HiddenBlocks.markPublished(0, sec0, g2);
                check(!Mc264HiddenBlocks.hasAnyPending(), "bh unhide pending cleared");
                checkEq(0L, Mc264HiddenBlocks.hiddenGen(0, sec0), "bh empty published section pruned");
                checkEq(4, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, dirty), "bh unhide poll");
                checkEq(1, PlayerOpsCodec.le32(out4, 0), "bh unhide ready=1");

                req1[12] = 1;
                PlayerOpsCodec.putLe32(req1, 4, 0);
                Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, null);
                PlayerOpsCodec.putLe32(req1, 4, -1);
                Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, req1, 28, out4, 4, null);
                byte[] clr = new byte[16];
                PlayerOpsCodec.putLe32(clr, 0, 3);
                PlayerOpsCodec.putLe32(clr, 4, 0);
                PlayerOpsCodec.putLe32(clr, 8, 0);
                clr[12] = 1;
                checkEq(4, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, clr, 16, out4, 4, null), "bh empty+true");
                check(Mc264HiddenBlocks.isHidden(0, 0, 64, 15), "bh empty+true is noop");
                clr[12] = 0;
                dirty.clear();
                checkEq(4, Mc264HiddenBlocks.syncSetBlocksHiddenUnchecked(null, clr, 16, out4, 4, dirty), "bh empty+false");
                check(!Mc264HiddenBlocks.isHidden(0, 0, 64, 15), "bh dim 0 cleared");
                check(Mc264HiddenBlocks.isHidden(-1, 0, 64, 15), "bh dim -1 preserved");
                checkEq(4, dirty.size(), "bh clearSlotDim dirties boundary");
                Mc264HiddenBlocks.clearSlot(3);
                check(!Mc264HiddenBlocks.hasAnyHidden(), "bh clearSlot clears all dims");
            } finally {
                Mc264HiddenBlocks.onWorldSwap();
            }
        }

        // #1154: SYNC_OP_VILLAGER_INFO (37, common) and SYNC_OP_VILLAGER_RESTOCK (38, server-only).
        checkEq(37, PlayerOpsCodec.SYNC_OP_VILLAGER_INFO, "SYNC_OP_VILLAGER_INFO");
        checkEq(38, PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK, "SYNC_OP_VILLAGER_RESTOCK");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_INFO), "isPlayerSyncOp 37");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK), "isPlayerSyncOp 38");
        byte[] vReq = new byte[8];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 42L);
        byte[] viOut = new byte[PlayerOpsCodec.VILLAGER_INFO_MAX_RESP_BYTES];
        byte[] vrOut = new byte[PlayerOpsCodec.VILLAGER_RESTOCK_RESP_BYTES];
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, null, 8, viOut, viOut.length), "villager_info null in");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 7, viOut, viOut.length), "villager_info short inLen");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 9, viOut, viOut.length), "villager_info long inLen");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, new byte[7], 8, viOut, viOut.length), "villager_info short in");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 8, null, 1), "villager_info null out");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 8, viOut, 0), "villager_info zero outCap");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 8, new byte[4], 5), "villager_info short out");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, null, 8, vrOut, 22), "villager_restock null in");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 7, vrOut, 22), "villager_restock short inLen");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 9, vrOut, 22), "villager_restock long inLen");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, new byte[7], 8, vrOut, 22), "villager_restock short in");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 8, null, 22), "villager_restock null out");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 8, vrOut, 21), "villager_restock short outCap");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 8, new byte[21], 22), "villager_restock short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            viOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_VILLAGER_INFO, vReq, 8, viOut, viOut.length),
                "villager_info routed before server-thread check for id=" + badId);
            checkEq(0, viOut[0], "villager_info absent for null srv/adapter id=" + badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK, vReq, 8, vrOut, 22),
                "villager_restock gated behind server-thread check for id=" + badId);
            vrOut[0] = 9;
            checkEq(1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 8, vrOut, 22),
                "syncVillagerRestock direct null srv absent len id=" + badId);
            checkEq(0, vrOut[0], "syncVillagerRestock direct null srv absent id=" + badId);
        }
        viOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeVillagerInfo(null, viOut, viOut.length), "encodeVillagerInfo null len");
        checkEq(0, viOut[0], "encodeVillagerInfo null absent");
        viOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeVillagerData(null, viOut, viOut.length), "encodeVillagerData null len");
        checkEq(0, viOut[0], "encodeVillagerData null absent");
        vrOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeVillagerRestock(null, vrOut, 22), "encodeVillagerRestock null len");
        checkEq(0, vrOut[0], "encodeVillagerRestock null absent");
        verifyEntityInspectVillagerBytecode();

        // #1168: SYNC_OP_ZOMBIE_VILLAGER_CONVERTING (42, common) and SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS (43, server-only).
        checkEq(42, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING, "SYNC_OP_ZOMBIE_VILLAGER_CONVERTING");
        checkEq(43, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS, "SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING), "isPlayerSyncOp 42");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS), "isPlayerSyncOp 43");
        byte[] zvcOut = new byte[PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES];
        byte[] zvtOut = new byte[PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 42L);
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, null, 8, zvcOut, 2), "zv_conv null in");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 7, zvcOut, 2), "zv_conv short inLen");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 9, zvcOut, 2), "zv_conv long inLen");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, new byte[7], 8, zvcOut, 2), "zv_conv short in");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 8, null, 2), "zv_conv null out");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 8, zvcOut, 1), "zv_conv short outCap");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 8, new byte[1], 2), "zv_conv short out");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, null, 8, zvtOut, 5), "zv_ticks null in");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 7, zvtOut, 5), "zv_ticks short inLen");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 9, zvtOut, 5), "zv_ticks long inLen");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, new byte[7], 8, zvtOut, 5), "zv_ticks short in");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 8, null, 5), "zv_ticks null out");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 8, zvtOut, 4), "zv_ticks short outCap");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 8, new byte[4], 5), "zv_ticks short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            zvcOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING, vReq, 8, zvcOut, 2),
                "zv_conv routed before server-thread check for id=" + badId);
            checkEq(0, zvcOut[0], "zv_conv absent for null srv/adapter id=" + badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS, vReq, 8, zvtOut, 5),
                "zv_ticks gated behind server-thread check for id=" + badId);
            zvtOut[0] = 9;
            checkEq(1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 8, zvtOut, 5),
                "syncZombieVillagerConversionTicks direct null srv absent len id=" + badId);
            checkEq(0, zvtOut[0], "syncZombieVillagerConversionTicks direct null srv absent id=" + badId);
        }
        zvcOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeZombieVillagerConverting(null, zvcOut, 2), "encodeZombieVillagerConverting null len");
        checkEq(0, zvcOut[0], "encodeZombieVillagerConverting null absent");
        zvtOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeZombieVillagerConversionTicks(null, zvtOut, 5), "encodeZombieVillagerConversionTicks null len");
        checkEq(0, zvtOut[0], "encodeZombieVillagerConversionTicks null absent");
        verifyEntityInspectZombieVillagerBytecode();

        // #1172: SYNC_OP_ENTITY_POSE_INFO (44, common: server and client thread).
        checkEq(44, PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO, "SYNC_OP_ENTITY_POSE_INFO");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO), "isPlayerSyncOp 44");
        byte[] epiOut = new byte[PlayerOpsCodec.ENTITY_POSE_INFO_RESP_BYTES];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 42L);
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, null, 8, epiOut, 6), "epi null in");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 7, epiOut, 6), "epi short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 9, epiOut, 6), "epi long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, new byte[7], 8, epiOut, 6), "epi short in");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 8, null, 6), "epi null out");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 8, epiOut, 5), "epi short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 8, new byte[5], 6), "epi short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            epiOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO, vReq, 8, epiOut, 6),
                "epi routed before server-thread check for id=" + badId);
            checkEq(0, epiOut[0], "epi absent for null srv/adapter id=" + badId);
        }
        epiOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityPoseInfo(null, epiOut, 6), "encodeEntityPoseInfo null len");
        checkEq(0, epiOut[0], "encodeEntityPoseInfo null absent");
        checkEq(-1, Mc264EntityInspect.encodeEntityPoseInfo(null, epiOut, 5), "encodeEntityPoseInfo short outCap");
        checkEq(-1, Mc264EntityInspect.encodeEntityPoseInfo(null, null, 6), "encodeEntityPoseInfo null out");
        verifyEntityInspectPoseInfoBytecode();
        // #1171: SYNC_OP_COPPER_GOLEM_WEATHER_STATE (45, common) and SYNC_OP_COPPER_GOLEM_IS_WAXED (46, server-only).
        checkEq(45, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE, "SYNC_OP_COPPER_GOLEM_WEATHER_STATE");
        checkEq(46, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED, "SYNC_OP_COPPER_GOLEM_IS_WAXED");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE), "isPlayerSyncOp 45");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED), "isPlayerSyncOp 46");
        byte[] cgwOut = new byte[PlayerOpsCodec.COPPER_GOLEM_WEATHER_STATE_RESP_BYTES];
        byte[] cgxOut = new byte[PlayerOpsCodec.COPPER_GOLEM_IS_WAXED_RESP_BYTES];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 44L);
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, null, 8, cgwOut, 2), "cg_ws null in");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 7, cgwOut, 2), "cg_ws short inLen");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 9, cgwOut, 2), "cg_ws long inLen");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, new byte[7], 8, cgwOut, 2), "cg_ws short in");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 8, null, 2), "cg_ws null out");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 8, cgwOut, 1), "cg_ws short outCap");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 8, new byte[1], 2), "cg_ws short out");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, null, 8, cgxOut, 2), "cg_wax null in");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 7, cgxOut, 2), "cg_wax short inLen");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 9, cgxOut, 2), "cg_wax long inLen");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, new byte[7], 8, cgxOut, 2), "cg_wax short in");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 8, null, 2), "cg_wax null out");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 8, cgxOut, 1), "cg_wax short outCap");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 8, new byte[1], 2), "cg_wax short out");
        for (long badId : new long[] { 0L, 44L, 1L << 32, (2L << 32) | 44L, (0x8000_0000L << 32) | 44L, (1L << 32) | 44L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            cgwOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE, vReq, 8, cgwOut, 2),
                "cg_ws routed before server-thread check for id=" + badId);
            checkEq(0, cgwOut[0], "cg_ws absent for null srv/adapter id=" + badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED, vReq, 8, cgxOut, 2),
                "cg_wax gated behind server-thread check for id=" + badId);
            cgxOut[0] = 9;
            checkEq(1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 8, cgxOut, 2),
                "syncCopperGolemIsWaxed direct null srv absent len id=" + badId);
            checkEq(0, cgxOut[0], "syncCopperGolemIsWaxed direct null srv absent id=" + badId);
        }
        cgwOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeCopperGolemWeatherState(null, cgwOut, 2), "encodeCopperGolemWeatherState null len");
        checkEq(0, cgwOut[0], "encodeCopperGolemWeatherState null absent");
        cgxOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeCopperGolemIsWaxed(null, cgxOut, 2), "encodeCopperGolemIsWaxed null len");
        checkEq(0, cgxOut[0], "encodeCopperGolemIsWaxed null absent");
        verifyEntityInspectCopperGolemBytecode();
        // #1209: SYNC_OP_MANNEQUIN_DESCRIPTION (47, client-only, read-only).
        checkEq(47, PlayerOpsCodec.SYNC_OP_MANNEQUIN_DESCRIPTION, "SYNC_OP_MANNEQUIN_DESCRIPTION");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_MANNEQUIN_DESCRIPTION), "isPlayerSyncOp 47");
        checkEq(8, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_REQ_BYTES, "MANNEQUIN_DESCRIPTION_REQ_BYTES");
        checkEq(10, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_HDR_BYTES, "MANNEQUIN_DESCRIPTION_HDR_BYTES");
        checkEq(1024, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_TEXT_BYTES, "MANNEQUIN_DESCRIPTION_MAX_TEXT_BYTES");
        checkEq(256, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_KEY_BYTES, "MANNEQUIN_DESCRIPTION_MAX_KEY_BYTES");
        checkEq(1290, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_RESP_BYTES, "MANNEQUIN_DESCRIPTION_MAX_RESP_BYTES");
        check(PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_RESP_BYTES <= 4096, "mannequin desc fits 4096 B scratch");
        byte[] mdOut = new byte[PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_RESP_BYTES];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 47L);
        checkEq(-1, Mc264EntityInspect.syncMannequinDescription(null, null, null, 8, mdOut, mdOut.length), "md null in");
        checkEq(-1, Mc264EntityInspect.syncMannequinDescription(null, null, vReq, 7, mdOut, mdOut.length), "md short inLen");
        checkEq(-1, Mc264EntityInspect.syncMannequinDescription(null, null, vReq, 9, mdOut, mdOut.length), "md long inLen");
        checkEq(-1, Mc264EntityInspect.syncMannequinDescription(null, null, new byte[7], 8, mdOut, mdOut.length), "md short in");
        checkEq(-1, Mc264EntityInspect.syncMannequinDescription(null, null, vReq, 8, null, 10), "md null out");
        checkEq(-1, Mc264EntityInspect.syncMannequinDescription(null, null, vReq, 8, mdOut, 9), "md short outCap");
        checkEq(-1, Mc264EntityInspect.syncMannequinDescription(null, null, vReq, 8, new byte[9], 10), "md short out");
        for (long badId : new long[] { 0L, 47L, 1L << 32, (2L << 32) | 47L, (0x8000_0000L << 32) | 47L, (1L << 32) | 47L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            mdOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_MANNEQUIN_DESCRIPTION, vReq, 8, mdOut, mdOut.length),
                "md routed before server-thread check for id=" + badId);
            checkEq(0, mdOut[0], "md unavailable for null srv/adapter id=" + badId);
        }
        checkEq(-1, Mc264EntityInspect.encodeMannequinDescription(null, null, 10), "encodeMannequinDescription null out");
        checkEq(-1, Mc264EntityInspect.encodeMannequinDescription(null, mdOut, 9), "encodeMannequinDescription short outCap");
        checkEq(10, Mc264EntityInspect.encodeMannequinDescription(null, mdOut, 10), "encodeMannequinDescription null -> absent 10 B");
        checkEq(1, mdOut[0] & 0xFF, "encodeMannequinDescription absent available=1");
        checkEq(0, mdOut[1] & 0xFF, "encodeMannequinDescription absent flags=0");
        checkEq(0, PlayerOpsCodec.le32(mdOut, 2), "encodeMannequinDescription absent total_bytes=0");
        Mc264BiomeClimate.ClientLookup stubBc = new Mc264BiomeClimate.ClientLookup() {
            @Override public boolean isClientThread() { return false; }
            @Override public net.minecraft.world.level.Level clientLevelForDim(int dim) { return null; }
            @Override public net.minecraft.world.entity.Entity clientEntityById(int mcId) { return null; }
            @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
            @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
        };
        check(stubBc.clientMannequinDescription(null) == null, "default ClientLookup.clientMannequinDescription fails closed");
        verifyEntityInspectMannequinBytecode();


        // #1159: SYNC_OP_ENTITY_EFFECTS_EX (39, server-only) + monotonic timing helpers.
        checkEq(39, PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX, "SYNC_OP_ENTITY_EFFECTS_EX");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX), "isPlayerSyncOp 39");
        checkEq(12, PlayerOpsCodec.ENTITY_EFFECTS_EX_REQ_BYTES, "ENTITY_EFFECTS_EX_REQ_BYTES");
        checkEq(2564, PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES, "ENTITY_EFFECTS_EX_MAX_RESP_BYTES");
        check(PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES <= 4096, "entity_effects_ex fits 4096 B scratch");
        byte[] eReq = new byte[12];
        PlayerOpsCodec.putLe64(eReq, 0, (1L << 32) | 42L);
        PlayerOpsCodec.putLe32(eReq, 8, 64);
        byte[] eOut = new byte[PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES];
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, null, 12, eOut, eOut.length), "eex null in");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 11, eOut, eOut.length), "eex short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 13, eOut, eOut.length), "eex long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, new byte[11], 12, eOut, eOut.length), "eex short in");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 12, null, 4), "eex null out");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 12, eOut, 3), "eex short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 12, new byte[3], 4), "eex short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(eReq, 0, badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX, eReq, 12, eOut, eOut.length),
                "entity_effects_ex gated behind server-thread check for id=" + badId);
            PlayerOpsCodec.putLe32(eOut, 0, 99);
            checkEq(4, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 12, eOut, eOut.length),
                "syncEntityEffectsEx direct null srv len id=" + badId);
            checkEq(0, PlayerOpsCodec.le32(eOut, 0), "syncEntityEffectsEx direct null srv count 0 id=" + badId);
        }
        checkEq(-1, Mc264EntityInspect.encodeEntityEffectsEx(null, 4, 100L, null, 4), "encodeEntityEffectsEx null out");
        checkEq(-1, Mc264EntityInspect.encodeEntityEffectsEx(null, 4, 100L, eOut, 3), "encodeEntityEffectsEx short outCap");
        PlayerOpsCodec.putLe32(eOut, 0, 99);
        checkEq(4, Mc264EntityInspect.encodeEntityEffectsEx(null, 4, 100L, eOut, eOut.length), "encodeEntityEffectsEx null entity len");
        checkEq(0, PlayerOpsCodec.le32(eOut, 0), "encodeEntityEffectsEx null entity count 0");
        checkEq(1L, Mc264EntityInspect.nonZeroNanoTime(0L), "nonZeroNanoTime maps 0L -> 1L");
        checkEq(-5L, Mc264EntityInspect.nonZeroNanoTime(-5L), "nonZeroNanoTime preserves negative");
        checkEq(42L, Mc264EntityInspect.nonZeroNanoTime(42L), "nonZeroNanoTime preserves positive");
        checkEq(com.marrow.hostcore.ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN,
            Mc264EntityInspect.elapsedMillis(10_000_000L, 0L), "elapsedMillis 0L stamp -> UNKNOWN");
        checkEq(0L, Mc264EntityInspect.elapsedMillis(1_000_000L, 5_000_000L), "elapsedMillis negative delta clamps to 0");
        checkEq(0L, Mc264EntityInspect.elapsedMillis(1_999_999L, 1_000_000L), "elapsedMillis sub-ms truncates to 0");
        checkEq(250L, Mc264EntityInspect.elapsedMillis(251_000_000L, 1_000_000L), "elapsedMillis exact 250 ms");
        // Signed subtraction handles System.nanoTime() wrap-around across Long.MAX_VALUE -> Long.MIN_VALUE.
        checkEq(5L, Mc264EntityInspect.elapsedMillis(Long.MIN_VALUE + 3_000_000L, Long.MAX_VALUE - 2_000_000L + 1L),
            "elapsedMillis handles nanoTime wrap-around");
        // Non-null MobEffectCategory.<clinit> touches StringRepresentable/ExtraCodecs (commons-lang3,
        // outside the 18-JAR compile-only CP); non-null enum values are tested in Mc264EntityInteractHookTest.
        checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_NEUTRAL,
            Mc264EntityInspect.effectCategoryCode(null), "cat null -> NEUTRAL");
        // Null-safe hook entry points.
        Mc264EntityInspect.onLivingEffectApplied(null, null);
        Mc264EntityInspect.onLivingEffectUpdated(null, null, true);
        Mc264EntityInspect.onLivingEffectUpdated(null, null, false);
        verifyEntityInspectEffectsExBytecode();

        // #1160: SYNC_OP_ENTITY_DROP_TIMER (40, server-only).
        checkEq(40, PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER, "SYNC_OP_ENTITY_DROP_TIMER");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER), "isPlayerSyncOp 40");
        byte[] dtOut = new byte[PlayerOpsCodec.ENTITY_DROP_TIMER_RESP_BYTES];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 42L);
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, null, 8, dtOut, 10), "drop_timer null in");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 7, dtOut, 10), "drop_timer short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 9, dtOut, 10), "drop_timer long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, new byte[7], 8, dtOut, 10), "drop_timer short in");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 8, null, 10), "drop_timer null out");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 8, dtOut, 9), "drop_timer short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 8, new byte[9], 10), "drop_timer short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER, vReq, 8, dtOut, 10),
                "drop_timer gated behind server-thread check for id=" + badId);
            dtOut[0] = 9;
            checkEq(1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 8, dtOut, 10),
                "syncEntityDropTimer direct null srv absent len id=" + badId);
            checkEq(0, dtOut[0], "syncEntityDropTimer direct null srv absent id=" + badId);
        }
        dtOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(null, dtOut, 10), "encodeEntityDropTimer null len");
        checkEq(0, dtOut[0], "encodeEntityDropTimer null absent");
        checkEq(-1, Mc264EntityInspect.encodeEntityDropTimer(null, null, 10), "encodeEntityDropTimer null out");
        checkEq(-1, Mc264EntityInspect.encodeEntityDropTimer(null, dtOut, 9), "encodeEntityDropTimer short outCap");
        checkEq(-1, Mc264EntityInspect.encodeEntityDropTimer(null, new byte[9], 10), "encodeEntityDropTimer short out");
        verifyEntityInspectDropTimerBytecode();

        // #1162: SYNC_OP_ENTITY_BLOCK_STATE (41, common): 8 B (entity_bits:u64) -> 1 B (0) or 5 B (1, u32 LE).
        checkEq(41, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, "SYNC_OP_ENTITY_BLOCK_STATE");
        checkEq(8, PlayerOpsCodec.ENTITY_BLOCK_STATE_REQ_BYTES, "ENTITY_BLOCK_STATE_REQ_BYTES");
        checkEq(5, PlayerOpsCodec.ENTITY_BLOCK_STATE_RESP_BYTES, "ENTITY_BLOCK_STATE_RESP_BYTES");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE), "isPlayerSyncOp 41");
        byte[] bsReq = new byte[8];
        PlayerOpsCodec.putLe64(bsReq, 0, (1L << 32) | 42L);
        byte[] bsOut = new byte[5];
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, null, 8, bsOut, 5), "block_state null in");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, bsReq, 7, bsOut, 5), "block_state short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, new byte[9], 9, bsOut, 5), "block_state long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, new byte[4], 8, bsOut, 5), "block_state short in array");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, bsReq, 8, null, 5), "block_state null out");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, bsReq, 8, bsOut, 4), "block_state short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, bsReq, 8, new byte[4], 5), "block_state short out array");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(bsReq, 0, badId);
            bsOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, bsReq, 8, bsOut, 5),
                "block_state routed before server-thread check for id=" + badId);
            checkEq(0, bsOut[0], "block_state absent for null srv/adapter id=" + badId);
        }
        checkEq(-1, Mc264EntityInspect.encodeEntityBlockState(null, null), "encodeEntityBlockState null out");
        checkEq(-1, Mc264EntityInspect.encodeEntityBlockState(null, new byte[4]), "encodeEntityBlockState short out");
        bsOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityBlockState(null, bsOut), "encodeEntityBlockState null len");
        checkEq(0, bsOut[0], "encodeEntityBlockState null absent");
        verifyDisplayAndFallingBlockBytecode();

        checkEq(HostCallCodec.HC_ERR_UNKNOWN_OP,
            Mc264ExplosionAnimalOps.handleHostCall(null, 199, new byte[0], 0, out, 64), "unknown op 199");

        // 3. Mc264EntityGlow per-slot union, replace, clearSlot, and reset.
        Mc264EntityGlow.reset();
        try {
            check(!Mc264EntityGlow.shouldGlowId(42), "initially empty");
            byte[] r = new byte[1];
            ByteBuffer b1 = ByteBuffer.allocate(8 + 16).order(ByteOrder.LITTLE_ENDIAN);
            b1.putInt(3).putInt(2).putLong((1L << 32) | 42L).putLong((1L << 32) | 99L);
            checkEq(1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "glow s3");
            checkEq(1, r[0], "glow s3 ok");
            check(Mc264EntityGlow.shouldGlowId(42) && Mc264EntityGlow.shouldGlowId(99), "42 & 99 glow");
            check(!Mc264EntityGlow.shouldGlowId(7), "7 not glowing");

            ByteBuffer b2 = ByteBuffer.allocate(8 + 16).order(ByteOrder.LITTLE_ENDIAN);
            b2.putInt(5).putInt(2).putLong((1L << 32) | 42L).putLong((1L << 32) | 7L);
            checkEq(1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, b2.array(), b2.capacity(), r, 1), "glow s5");
            checkEq(3, Mc264EntityGlow.activeUnionSize(), "union size 3");

            Mc264EntityGlow.clearSlot(3);
            check(Mc264EntityGlow.shouldGlowId(42), "42 still glowing via slot 5");
            check(Mc264EntityGlow.shouldGlowId(7), "7 still glowing via slot 5");
            check(!Mc264EntityGlow.shouldGlowId(99), "99 cleared with slot 3");

            // Empty slice clears slot 5.
            ByteBuffer bClr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            bClr.putInt(5).putInt(0);
            checkEq(1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, bClr.array(), 8, r, 1), "glow clear");
            checkEq(0, Mc264EntityGlow.activeUnionSize(), "union empty");
            check(!Mc264EntityGlow.shouldGlowId(42), "42 cleared");

            // Over-cap rejected.
            ByteBuffer bOver = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            bOver.putInt(1).putInt(257);
            checkEq(-1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, bOver.array(), 8, r, 1), "glow over cap");

            // #1070: Mc264EntityGlow hidden overrides per-slot union, glow independence, clearSlot, and reset.
            check(!Mc264EntityGlow.shouldHideId(42), "hidden initially empty");
            check(!Mc264EntityGlow.shouldHide(null), "shouldHide(null) false");
            check(!Mc264DetachedCamera.shouldVetoEntityRender(null), "shouldVetoEntityRender(null) false");
            checkEq(1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "glow s3 again");
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "hide s3");
            checkEq(1, r[0], "hide s3 ok");
            check(Mc264EntityGlow.shouldHideId(42) && Mc264EntityGlow.shouldHideId(99), "42 & 99 hidden");
            check(!Mc264EntityGlow.shouldHideId(7), "7 not hidden");

            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b2.array(), b2.capacity(), r, 1), "hide s5");
            checkEq(3, Mc264EntityGlow.activeHiddenUnionSize(), "hidden union size 3");

            // Clearing hidden on slot 3 leaves slot 3's glow overrides and slot 5's hidden overrides intact.
            ByteBuffer bClr3 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            bClr3.putInt(3).putInt(0);
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, bClr3.array(), 8, r, 1), "hide clear s3");
            check(Mc264EntityGlow.shouldGlowId(42) && Mc264EntityGlow.shouldGlowId(99), "glow s3 kept when hidden cleared");
            check(Mc264EntityGlow.shouldHideId(42) && Mc264EntityGlow.shouldHideId(7), "42 & 7 still hidden via s5");
            check(!Mc264EntityGlow.shouldHideId(99), "99 unhidden with s3");

            // gen == 0 (null EntityId with non-zero low bits) is ignored and clears the slot when alone.
            ByteBuffer bNull = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            bNull.putInt(5).putInt(1).putLong(42L);
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, bNull.array(), 16, r, 1), "hide gen0 ignored");
            checkEq(0, Mc264EntityGlow.activeHiddenUnionSize(), "hidden union empty after gen0-only");

            // clearSlot clears both glow and hidden for that slot.
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "hide s3 re-set");
            Mc264EntityGlow.clearSlot(3);
            checkEq(0, Mc264EntityGlow.activeUnionSize(), "clearSlot clears glow");
            checkEq(0, Mc264EntityGlow.activeHiddenUnionSize(), "clearSlot clears hidden");

            // Negative slot, over-cap, mismatched length, and null Minecraft thread guard.
            ByteBuffer bNegSlot = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            bNegSlot.putInt(-1).putInt(0);
            checkEq(-1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, bNegSlot.array(), 8, r, 1), "hide neg slot");
            ByteBuffer bOver4097 = ByteBuffer.allocate(8 + 4097 * 8).order(ByteOrder.LITTLE_ENDIAN);
            bOver4097.putInt(3).putInt(4097);
            for (int i = 0; i < 4097; i++) {
                bOver4097.putLong((1L << 32) | (10_000L + i));
            }
            checkEq(-1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, bOver4097.array(), bOver4097.capacity(), r, 1), "i1730: hide 4097 rejected");
            // #1730: 1,000 and 4,096 accepted; identical sorted ID list is a zero-rebuild no-op.
            ByteBuffer b1000 = ByteBuffer.allocate(8 + 1000 * 8).order(ByteOrder.LITTLE_ENDIAN);
            b1000.putInt(3).putInt(1000);
            for (int i = 0; i < 1000; i++) {
                b1000.putLong((1L << 32) | (20_000L + i));
            }
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1000.array(), b1000.capacity(), r, 1), "i1730: hide 1000");
            checkEq(1, r[0], "i1730: hide 1000 ok");
            checkEq(1000, Mc264EntityGlow.activeHiddenUnionSize(), "i1730: 1000 active");
            check(Mc264EntityGlow.shouldHideId(20_000) && Mc264EntityGlow.shouldHideId(20_999) && !Mc264EntityGlow.shouldHideId(21_000), "i1730: 1000 bounds");
            int[] snap1000 = Mc264EntityGlow.hiddenSnapshotForTest();
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1000.array(), b1000.capacity(), r, 1), "i1730: hide 1000 repeat");
            check(Mc264EntityGlow.hiddenSnapshotForTest() == snap1000, "i1730: identical list skips snapshot rebuild");
            ByteBuffer b1000Rev = ByteBuffer.allocate(8 + 1000 * 8).order(ByteOrder.LITTLE_ENDIAN);
            b1000Rev.putInt(3).putInt(1000);
            for (int i = 999; i >= 0; i--) {
                b1000Rev.putLong((1L << 32) | (20_000L + i));
            }
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1000Rev.array(), b1000Rev.capacity(), r, 1), "i1730: hide 1000 reversed");
            check(Mc264EntityGlow.hiddenSnapshotForTest() == snap1000, "i1730: identical sorted set skips snapshot rebuild");
            ByteBuffer b4096 = ByteBuffer.allocate(8 + 4096 * 8).order(ByteOrder.LITTLE_ENDIAN);
            b4096.putInt(3).putInt(4096);
            for (int i = 0; i < 4096; i++) {
                b4096.putLong((1L << 32) | (30_000L + i));
            }
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b4096.array(), b4096.capacity(), r, 1), "i1730: hide 4096");
            checkEq(1, r[0], "i1730: hide 4096 ok");
            checkEq(4096, Mc264EntityGlow.activeHiddenUnionSize(), "i1730: 4096 active");
            check(Mc264EntityGlow.hiddenSnapshotForTest() != snap1000, "i1730: changed list rebuilds snapshot");
            check(Mc264EntityGlow.shouldHideId(30_000) && Mc264EntityGlow.shouldHideId(34_095) && !Mc264EntityGlow.shouldHideId(20_000), "i1730: 4096 bounds");
            // 4097 rejected without clearing active 4096.
            checkEq(-1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, bOver4097.array(), bOver4097.capacity(), r, 1), "i1730: 4097 still rejected");
            checkEq(4096, Mc264EntityGlow.activeHiddenUnionSize(), "i1730: 4096 preserved after 4097 reject");
            Mc264EntityGlow.clearSlot(3);
            checkEq(0, Mc264EntityGlow.activeHiddenUnionSize(), "i1730: clearSlot after 4096");
            checkEq(-1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1.array(), 16, r, 1), "hide bad len");
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverrides(null, null, b1.array(), b1.capacity(), r, 1), "hide null mc");
            checkEq(0, r[0], "hide null mc returns false");

            // reset clears hidden too.
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "hide s3 before reset");
            Mc264EntityGlow.reset();
            checkEq(0, Mc264EntityGlow.activeHiddenUnionSize(), "reset clears hidden");

            // #1363: Mc264EntityGlow invisibility overrides (two independent sets, same-slot flip,
            // cross-slot force-visible-wins precedence, fast path, validation, clearSlot, reset, worldSwap).
            check(!Mc264EntityGlow.hasAnyInvisibleOverride(), "invis initially inactive");
            checkEq(Mc264EntityGlow.INVIS_NONE, Mc264EntityGlow.invisibleOverrideId(42), "invis 42 none");
            check(!Mc264EntityGlow.isEntityInvisibleForRender(null), "isEntityInvisibleForRender(null) false");
            check(!Mc264EntityGlow.isEntityInvisibleToForRender(null, null), "isEntityInvisibleToForRender(null,null) false");

            // Slot 3: force-invisible [42, 99], force-visible [7]; glow & hidden independent.
            checkEq(1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "invis: glow s3");
            byte[] ivS3T = buildInvisReq(3, true, (1L << 32) | 42L, (1L << 32) | 99L);
            byte[] ivS3F = buildInvisReq(3, false, (1L << 32) | 7L);
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3T, ivS3T.length, r, 1), "invis s3 true");
            checkEq(1, r[0], "invis s3 true ok");
            check(Mc264EntityGlow.hasAnyInvisibleOverride(), "invis active after s3 true");
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3F, ivS3F.length, r, 1), "invis s3 false");
            checkEq(Mc264EntityGlow.INVIS_FORCE_INVISIBLE, Mc264EntityGlow.invisibleOverrideId(42), "42 force invis");
            checkEq(Mc264EntityGlow.INVIS_FORCE_INVISIBLE, Mc264EntityGlow.invisibleOverrideId(99), "99 force invis");
            checkEq(Mc264EntityGlow.INVIS_FORCE_VISIBLE, Mc264EntityGlow.invisibleOverrideId(7), "7 force vis");
            checkEq(Mc264EntityGlow.INVIS_NONE, Mc264EntityGlow.invisibleOverrideId(123), "123 none");
            check(!Mc264EntityGlow.shouldHideId(42), "invis does not touch hidden");
            check(!Mc264EntityGlow.isEntityInvisibleForRender(null), "isEntityInvisibleForRender(null) while active");
            check(!Mc264EntityGlow.isEntityInvisibleToForRender(null, null), "isEntityInvisibleToForRender(null,null) while active");

            // Same-slot flip: moving 42 to force-visible removes 42 from slot 3's force-invisible set.
            byte[] ivS3FlipF = buildInvisReq(3, false, (1L << 32) | 42L, (1L << 32) | 7L);
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3FlipF, ivS3FlipF.length, r, 1), "invis s3 flip 42->false");
            checkEq(Mc264EntityGlow.INVIS_FORCE_VISIBLE, Mc264EntityGlow.invisibleOverrideId(42), "42 flipped vis");
            checkEq(1, Mc264EntityGlow.activeForceInvisibleUnionSize(), "only 99 remains in force-invis");
            checkEq(2, Mc264EntityGlow.activeForceVisibleUnionSize(), "42 & 7 in force-vis");

            // Reverse same-slot flip: moving 7 to force-invisible removes 7 from slot 3's force-visible set.
            byte[] ivS3FlipT = buildInvisReq(3, true, (1L << 32) | 99L, (1L << 32) | 7L);
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3FlipT, ivS3FlipT.length, r, 1), "invis s3 flip 7->true");
            checkEq(Mc264EntityGlow.INVIS_FORCE_INVISIBLE, Mc264EntityGlow.invisibleOverrideId(7), "7 flipped invis");
            checkEq(Mc264EntityGlow.INVIS_FORCE_VISIBLE, Mc264EntityGlow.invisibleOverrideId(42), "42 still vis");
            checkEq(1, Mc264EntityGlow.activeForceVisibleUnionSize(), "only 42 in force-vis");

            // Clearing slot 3's force-visible keeps slot 3's force-invisible and glow.
            byte[] ivS3ClrF = buildInvisReq(3, false);
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3ClrF, ivS3ClrF.length, r, 1), "invis s3 clr false");
            checkEq(Mc264EntityGlow.INVIS_NONE, Mc264EntityGlow.invisibleOverrideId(42), "42 cleared (not restored in s3)");
            checkEq(Mc264EntityGlow.INVIS_FORCE_INVISIBLE, Mc264EntityGlow.invisibleOverrideId(99), "99 kept invis");
            checkEq(Mc264EntityGlow.INVIS_FORCE_INVISIBLE, Mc264EntityGlow.invisibleOverrideId(7), "7 kept invis");
            check(Mc264EntityGlow.hasAnyInvisibleOverride(), "invis still active via s3 true");
            check(Mc264EntityGlow.shouldGlowId(42), "glow s3 kept");

            // Cross-slot precedence: slot 5 forces 99 visible -> visible wins over slot 3's force-invisible.
            byte[] ivS5F = buildInvisReq(5, false, (1L << 32) | 99L);
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS5F, ivS5F.length, r, 1), "invis s5 false 99");
            checkEq(Mc264EntityGlow.INVIS_FORCE_VISIBLE, Mc264EntityGlow.invisibleOverrideId(99), "cross-slot force-visible wins");
            // Re-setting slot 3 force-invisible does not override slot 5's force-visible (order-independent).
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3FlipT, ivS3FlipT.length, r, 1), "invis s3 re-set true");
            checkEq(Mc264EntityGlow.INVIS_FORCE_VISIBLE, Mc264EntityGlow.invisibleOverrideId(99), "cross-slot force-visible order-independent");
            // Clearing slot 5 via gen==0/null-only slice restores slot 3's force-invisible on 99.
            byte[] ivS5Null = buildInvisReq(5, false, 0L, 99L);
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS5Null, ivS5Null.length, r, 1), "invis s5 gen0 clears");
            checkEq(Mc264EntityGlow.INVIS_FORCE_INVISIBLE, Mc264EntityGlow.invisibleOverrideId(99), "99 restored to s3 force-invis");

            // Validation failures: neg slot, over-cap, short/mismatched len, invis>1, non-zero reserved, outCap==0, null mc.
            byte[] ivNeg = buildInvisReq(-1, true);
            checkEq(-1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivNeg, ivNeg.length, r, 1), "invis neg slot");
            ByteBuffer ivOver = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            ivOver.putInt(3).putInt(257).put((byte) 1);
            checkEq(-1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivOver.array(), 16, r, 1), "invis over cap");
            checkEq(-1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3T, 15, r, 1), "invis short hdr");
            checkEq(-1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3T, 24, r, 1), "invis bad len");
            checkEq(-1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3T, ivS3T.length, r, 0), "invis outCap 0");
            byte[] ivBadBool = buildInvisReq(3, true);
            ivBadBool[8] = 2;
            checkEq(-1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivBadBool, ivBadBool.length, r, 1), "invis bool=2");
            ivBadBool[8] = (byte) 0xFF;
            checkEq(-1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivBadBool, ivBadBool.length, r, 1), "invis bool=255");
            for (int ri = 9; ri < 16; ri++) {
                byte[] ivPad = buildInvisReq(3, false);
                ivPad[ri] = 1;
                checkEq(-1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivPad, ivPad.length, r, 1), "invis pad[" + ri + "]");
            }
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverrides(null, null, ivS3T, ivS3T.length, r, 1), "invis null mc");
            checkEq(0, r[0], "invis null mc returns false");
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3F, ivS3F.length, r, 1), "invis s3 add false");

            // clearSlot clears both sets for slot 3 and flips hasAnyInvisibleOverride back to false.
            Mc264EntityGlow.clearSlot(3);
            checkEq(0, Mc264EntityGlow.activeForceInvisibleUnionSize(), "clearSlot clears force-invis");
            checkEq(0, Mc264EntityGlow.activeForceVisibleUnionSize(), "clearSlot clears force-vis");
            check(!Mc264EntityGlow.hasAnyInvisibleOverride(), "clearSlot clears fast-path flag");

            // onWorldSwap and reset clear both sets.
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS3T, ivS3T.length, r, 1), "invis before worldSwap");
            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS5F, ivS5F.length, r, 1), "invis s5 before worldSwap");
            Mc264ClientParticles.onWorldSwap();
            check(!Mc264EntityGlow.hasAnyInvisibleOverride(), "onWorldSwap clears invis fast-path");
            checkEq(0, Mc264EntityGlow.activeForceInvisibleUnionSize(), "onWorldSwap clears force-invis");
            checkEq(0, Mc264EntityGlow.activeForceVisibleUnionSize(), "onWorldSwap clears force-vis");

            checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, ivS5F, ivS5F.length, r, 1), "invis before reset");
            Mc264EntityGlow.reset();
            check(!Mc264EntityGlow.hasAnyInvisibleOverride(), "reset clears invis fast-path");
            // #1397: Mc264EntityGlow.syncEntityUseItemShow pure validation & null guards.
            byte[] uiReq = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putLong((1L << 32) | 77L).put((byte) 1).array();
            checkEq(-1, Mc264EntityGlow.syncEntityUseItemShow(null, null, null, 16, r, 1), "useitem null in");
            checkEq(-1, Mc264EntityGlow.syncEntityUseItemShow(null, null, uiReq, 15, r, 1), "useitem 15B");
            checkEq(-1, Mc264EntityGlow.syncEntityUseItemShow(null, null, new byte[17], 17, r, 1), "useitem 17B");
            checkEq(-1, Mc264EntityGlow.syncEntityUseItemShow(null, null, uiReq, 16, r, 0), "useitem outCap 0");
            uiReq[8] = 2;
            checkEq(-1, Mc264EntityGlow.syncEntityUseItemShow(null, null, uiReq, 16, r, 1), "useitem hand 2");
            uiReq[8] = (byte) 0xFF;
            checkEq(-1, Mc264EntityGlow.syncEntityUseItemShow(null, null, uiReq, 16, r, 1), "useitem hand 255");
            uiReq[8] = 1;
            for (int ri = 9; ri < 16; ri++) {
                uiReq[ri] = 1;
                checkEq(-1, Mc264EntityGlow.syncEntityUseItemShow(null, null, uiReq, 16, r, 1), "useitem pad[" + ri + "]");
                uiReq[ri] = 0;
            }
            checkEq(1, Mc264EntityGlow.syncEntityUseItemShow(null, null, uiReq, 16, r, 1), "useitem null mc/ad");
            checkEq(0, r[0], "useitem null mc/ad -> false");
            check(!Mc264EntityGlow.tryShowEntityUseItem(null, null, 0), "useitem null entity -> false");
            // #1426: Mc264EntityGlow hide-only per-slot OR name-tag overrides, caps, lifecycle, and validation.
            check(!Mc264EntityGlow.hasAnyNameTagHidden(), "nt initially inactive");
            check(!Mc264EntityGlow.shouldHideNameTagId(42), "nt 42 initially false");
            Mc264EntityGlow.onAfterExtractNameTags(null, null);

            byte[] ntS1A = buildNameTagReq((1L << 32) | 42L, 1, true);
            byte[] ntS2A = buildNameTagReq((1L << 32) | 42L, 2, true);
            byte[] ntS1AClr = buildNameTagReq((1L << 32) | 42L, 1, false);
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntS1A, 16, r, 1), "nt s1 add 42");
            checkEq(1, r[0], "nt s1 add ok");
            check(Mc264EntityGlow.hasAnyNameTagHidden(), "nt active");
            check(Mc264EntityGlow.shouldHideNameTagId(42), "nt 42 hidden");
            // Idempotent re-add does not double-count.
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntS1A, 16, r, 1), "nt s1 dup 42");
            checkEq(1, r[0], "nt s1 dup ok");
            checkEq(1, Mc264EntityGlow.activeNameTagHiddenEntryCount(), "nt count 1 after dup");

            // Per-slot OR.
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntS2A, 16, r, 1), "nt s2 add 42");
            checkEq(2, Mc264EntityGlow.activeNameTagHiddenEntryCount(), "nt count 2");
            checkEq(1, Mc264EntityGlow.activeNameTagHiddenUnionSize(), "nt union 1");
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntS1AClr, 16, r, 1), "nt s1 clr 42");
            checkEq(1, r[0], "nt s1 clr ok");
            check(Mc264EntityGlow.shouldHideNameTagId(42), "nt 42 still hidden via s2");
            // Removing entity from ClientLevel (via Mc264HeldItemTint.onEntityRemoved) prunes it.
            Mc264HeldItemTint.onEntityRemoved(42);
            check(!Mc264EntityGlow.shouldHideNameTagId(42), "nt 42 pruned onEntityRemoved");
            check(!Mc264EntityGlow.hasAnyNameTagHidden(), "nt inactive after prune");
            checkEq(0, Mc264EntityGlow.activeNameTagHiddenEntryCount(), "nt count 0 after prune");

            // Null / gen==0 rejected with ok=0; bad wire rejected with -1; null mc -> ok=0.
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, buildNameTagReq(0L, 1, true), 16, r, 1), "nt null eid");
            checkEq(0, r[0], "nt null eid -> false");
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, buildNameTagReq(42L, 1, true), 16, r, 1), "nt gen0");
            checkEq(0, r[0], "nt gen0 -> false");
            checkEq(-1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, buildNameTagReq((1L << 32) | 42L, -1, true), 16, r, 1), "nt neg slot");
            checkEq(-1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntS1A, 15, r, 1), "nt 15B");
            checkEq(-1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntS1A, 16, r, 0), "nt outCap 0");
            byte[] ntBad = buildNameTagReq((1L << 32) | 42L, 1, true);
            ntBad[12] = 2;
            checkEq(-1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntBad, 16, r, 1), "nt hidden=2");
            ntBad[12] = 1;
            for (int ri = 13; ri < 16; ri++) {
                ntBad[ri] = 1;
                checkEq(-1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntBad, 16, r, 1), "nt pad[" + ri + "]");
                ntBad[ri] = 0;
            }
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHidden(null, null, ntS1A, 16, r, 1), "nt null mc");
            checkEq(0, r[0], "nt null mc -> false");

            // Per-slot cap (256) and global cap (1024 = 4 * 256) without dropping existing entries.
            for (int sl = 0; sl < 4; sl++) {
                for (int k = 1; k <= 256; k++) {
                    byte[] rq = buildNameTagReq((1L << 32) | (sl * 1000L + k), sl, true);
                    checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, rq, 16, r, 1), "nt fill");
                    checkEq(1, r[0], "nt fill ok");
                }
                byte[] overSl = buildNameTagReq((1L << 32) | (sl * 1000L + 999L), sl, true);
                checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, overSl, 16, r, 1), "nt over slot");
                checkEq(0, r[0], "nt over slot -> false");
            }
            checkEq(1024, Mc264EntityGlow.activeNameTagHiddenEntryCount(), "nt global 1024");
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, buildNameTagReq((1L << 32) | 99999L, 9, true), 16, r, 1), "nt over global");
            checkEq(0, r[0], "nt over global -> false");
            check(Mc264EntityGlow.shouldHideNameTagId(1), "nt existing entry kept");

            // clearSlot frees 256, resetNameTagHidden (pack swap) and onWorldSwap clear all.
            Mc264EntityGlow.clearSlot(0);
            checkEq(768, Mc264EntityGlow.activeNameTagHiddenEntryCount(), "nt clearSlot 0 -> 768");
            check(!Mc264EntityGlow.shouldHideNameTagId(1), "nt slot 0 entry cleared");
            check(Mc264EntityGlow.shouldHideNameTagId(1001), "nt slot 1 entry kept");
            Mc264EntityGlow.resetNameTagHidden();
            check(!Mc264EntityGlow.hasAnyNameTagHidden(), "nt resetNameTagHidden");
            checkEq(0, Mc264EntityGlow.activeNameTagHiddenEntryCount(), "nt count 0 after pack swap reset");

            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntS1A, 16, r, 1), "nt before worldSwap");
            Mc264ClientParticles.onWorldSwap();
            check(!Mc264EntityGlow.hasAnyNameTagHidden(), "nt cleared onWorldSwap");
            // #1714: Gpu.set_own_name_tag (per-slot OR, strict fairness predicate, lifecycle).
            Mc264EntityGlow.resetOwnNameTag();
            check(!Mc264EntityGlow.isOwnNameTagShown(), "ont initially false");
            check(Mc264EntityGlow.filterCameraEntityForNameTag(null) == null, "ont null mc");
            byte[] ontReq = new byte[8];
            com.marrow.hostcore.PlayerOpsCodec.putLe32(ontReq, 0, 1);
            ontReq[4] = 1;
            checkEq(-1, Mc264EntityGlow.syncSetOwnNameTag(null, new byte[7], 7, r, 1), "ont short");
            checkEq(-1, Mc264EntityGlow.syncSetOwnNameTag(null, new byte[9], 9, r, 1), "ont long");
            checkEq(-1, Mc264EntityGlow.syncSetOwnNameTag(null, ontReq, 8, r, 0), "ont 0 outCap");
            ontReq[4] = 2;
            check(Mc264EntityGlow.syncSetOwnNameTag(null, ontReq, 8, r, 1) == 1 && r[0] == 0, "ont bad flag");
            ontReq[4] = 1;
            ontReq[6] = 1;
            check(Mc264EntityGlow.syncSetOwnNameTag(null, ontReq, 8, r, 1) == 1 && r[0] == 0, "ont bad pad");
            ontReq[6] = 0;
            check(!Mc264EntityGlow.setOwnNameTag(-1, true), "ont neg slot");
            check(!Mc264EntityGlow.setOwnNameTag(1024, true), "ont slot 1024");
            check(Mc264EntityGlow.syncSetOwnNameTag(null, ontReq, 8, r, 1) == 1 && r[0] == 1, "ont slot 1 on");
            check(Mc264EntityGlow.isOwnNameTagShown(), "ont active");
            check(Mc264EntityGlow.setOwnNameTag(2, true), "ont slot 2 on");
            // Strict fairness invariant: only local player, never first person, never other entity, respects team visibility.
            check(!Mc264EntityGlow.shouldBypassOwnCameraEntity(false, true, false, null), "ont off -> false");
            check(!Mc264EntityGlow.shouldBypassOwnCameraEntity(true, false, false, null), "ont other entity -> false");
            check(!Mc264EntityGlow.shouldBypassOwnCameraEntity(true, true, true, null), "ont first person -> false");
            check(Mc264EntityGlow.shouldBypassOwnCameraEntity(true, true, false, null), "ont 3p no team -> true");
            try {
                var tvAlways = net.minecraft.world.scores.Team.Visibility.ALWAYS;
                var tvNever = net.minecraft.world.scores.Team.Visibility.NEVER;
                var tvHideOwn = net.minecraft.world.scores.Team.Visibility.HIDE_FOR_OWN_TEAM;
                var tvHideOther = net.minecraft.world.scores.Team.Visibility.HIDE_FOR_OTHER_TEAMS;
                check(Mc264EntityGlow.shouldBypassOwnCameraEntity(true, true, false, tvAlways), "ont team ALWAYS");
                check(Mc264EntityGlow.shouldBypassOwnCameraEntity(true, true, false, tvHideOther), "ont team HIDE_FOR_OTHER_TEAMS");
                check(!Mc264EntityGlow.shouldBypassOwnCameraEntity(true, true, false, tvNever), "ont team NEVER");
                check(!Mc264EntityGlow.shouldBypassOwnCameraEntity(true, true, false, tvHideOwn), "ont team HIDE_FOR_OWN_TEAM");
            } catch (NoClassDefFoundError | ExceptionInInitializerError e) {
                System.out.println("[Mc264PillarOPr4Test] SKIP Team.Visibility (compile-only CP): " + e);
            }
            // Survives same-session dimension swap; cleared on clearSlot (403), resetOwnNameTag (pack swap), and reset.
            Mc264ClientParticles.onWorldSwap();
            check(Mc264EntityGlow.isOwnNameTagShown(), "ont survives onWorldSwap");
            Mc264ClientParticles.clearSlot(1);
            check(Mc264EntityGlow.isOwnNameTagShown(), "ont OR keeps slot 2");
            check(Mc264EntityGlow.setOwnNameTag(2, false), "ont slot 2 off");
            check(!Mc264EntityGlow.isOwnNameTagShown(), "ont off when all cleared");
            check(Mc264EntityGlow.setOwnNameTag(3, true), "ont slot 3 on");
            Mc264ClientParticles.reset();
            check(!Mc264EntityGlow.isOwnNameTagShown(), "ont cleared on reset");
            // #1752: Gpu.set_name_tag_style (validation, highest-slot bg alpha, OR flags, NORMAL-only shadow, lifecycle).
            Mc264EntityGlow.resetNameTagStyle();
            check(!Mc264EntityGlow.isNameTagStyleActive(), "ntst initially inactive");
            check(Mc264EntityGlow.activeNameTagBackgroundAlpha() == -1.0f, "ntst idle bg -1");
            checkEq(0, Mc264EntityGlow.activeNameTagStyleFlags(), "ntst idle flags 0");
            check(Mc264EntityGlow.filterNameTagBackgroundOpacity(null, 0.25f) == 0.25f, "ntst idle fallback");
            byte[] ntstReq = new byte[12];
            com.marrow.hostcore.PlayerOpsCodec.putLe32(ntstReq, 0, 1);
            com.marrow.hostcore.PlayerOpsCodec.putLe32(ntstReq, 4, Float.floatToRawIntBits(-0.0f));
            com.marrow.hostcore.PlayerOpsCodec.putLe32(ntstReq, 8, ClientVfxCodec.NAME_TAG_SHADOW);
            checkEq(-1, Mc264EntityGlow.syncSetNameTagStyle(null, new byte[11], 11, r, 1), "ntst short");
            checkEq(-1, Mc264EntityGlow.syncSetNameTagStyle(null, new byte[13], 13, r, 1), "ntst long");
            checkEq(-1, Mc264EntityGlow.syncSetNameTagStyle(null, ntstReq, 12, r, 0), "ntst 0 outCap");
            check(Mc264EntityGlow.syncSetNameTagStyle(null, ntstReq, 12, r, 1) == 1 && r[0] == 1, "ntst slot 1 set");
            check(Mc264EntityGlow.isNameTagStyleActive(), "ntst active");
            checkEq(0, Float.floatToRawIntBits(Mc264EntityGlow.activeNameTagBackgroundAlpha()), "ntst -0 normalized to +0");
            check(Mc264EntityGlow.filterNameTagBackgroundOpacity(null, 0.25f) == 0.0f, "ntst replaces bg with 0");
            // Invalid inputs rejected without wiping slot 1.
            check(!Mc264EntityGlow.setNameTagStyle(1, Float.NaN, 0), "ntst reject NaN");
            check(!Mc264EntityGlow.setNameTagStyle(1, Float.POSITIVE_INFINITY, 0), "ntst reject +Inf");
            check(!Mc264EntityGlow.setNameTagStyle(1, Float.NEGATIVE_INFINITY, 0), "ntst reject -Inf");
            check(!Mc264EntityGlow.setNameTagStyle(1, -0.5f, 0), "ntst reject -0.5");
            check(!Mc264EntityGlow.setNameTagStyle(1, -1.1f, 0), "ntst reject -1.1");
            check(!Mc264EntityGlow.setNameTagStyle(1, 1.01f, 0), "ntst reject 1.01");
            check(!Mc264EntityGlow.setNameTagStyle(1, 0.5f, 2), "ntst reject unknown flag");
            check(!Mc264EntityGlow.setNameTagStyle(-1, 0.5f, 0), "ntst reject neg slot");
            check(!Mc264EntityGlow.setNameTagStyle(1024, 0.5f, 0), "ntst reject slot 1024");
            check(Mc264EntityGlow.activeNameTagBackgroundAlpha() == 0.0f && Mc264EntityGlow.activeNameTagStyleFlags() == 1, "ntst preserves slot 1");
            // Deterministic merge: highest-slot non-(-1) bg alpha wins; flags OR.
            check(Mc264EntityGlow.setNameTagStyle(4, 0.75f, 0), "ntst slot 4 set");
            check(Mc264EntityGlow.setNameTagStyle(2, 0.4f, 0), "ntst slot 2 set after 4");
            check(Mc264EntityGlow.activeNameTagBackgroundAlpha() == 0.75f, "ntst highest slot 4 wins");
            checkEq(ClientVfxCodec.NAME_TAG_SHADOW, Mc264EntityGlow.activeNameTagStyleFlags(), "ntst flags OR");
            check(Mc264EntityGlow.setNameTagStyle(5, -1.0f, ClientVfxCodec.NAME_TAG_SHADOW), "ntst slot 5 inherit bg");
            check(Mc264EntityGlow.activeNameTagBackgroundAlpha() == 0.75f, "ntst slot 5 -1 keeps slot 4 bg");
            // createNameTagSubmit: dropShadow only on NORMAL, never SEE_THROUGH.
            try {
                var mat = new org.joml.Matrix4f();
                var subNorm = Mc264EntityGlow.createNameTagSubmit(
                    mat, 0.0f, 0.0f, net.minecraft.util.FormattedCharSequence.EMPTY,
                    0xF000F0, -1, 0, net.minecraft.client.gui.Font.DisplayMode.NORMAL);
                var subSee = Mc264EntityGlow.createNameTagSubmit(
                    mat, 0.0f, 0.0f, net.minecraft.util.FormattedCharSequence.EMPTY,
                    0xF000F0, -1, 0x40000000, net.minecraft.client.gui.Font.DisplayMode.SEE_THROUGH);
                check(((net.minecraft.client.renderer.feature.TextFeatureRenderer.Content.Text) subNorm.content()).dropShadow(),
                    "ntst NORMAL has shadow");
                check(!((net.minecraft.client.renderer.feature.TextFeatureRenderer.Content.Text) subSee.content()).dropShadow(),
                    "ntst SEE_THROUGH has no shadow");
                var opts = new net.minecraft.client.renderer.state.OptionsRenderState();
                opts.backgroundForChatOnly = false;
                opts.textBackgroundOpacity = 0.6f;
                check(Mc264EntityGlow.filterNameTagBackgroundOpacity(opts, 0.25f) == 0.75f, "ntst overrides OptionsRenderState");
            } catch (NoClassDefFoundError | ExceptionInInitializerError e) {
                System.out.println("[Mc264PillarOPr4Test] SKIP TextFeatureRenderer/OptionsRenderState (compile-only CP): " + e);
            }
            // Lifecycle: survives onWorldSwap; cleared by (-1,0), clearSlot (403), and reset.
            Mc264ClientParticles.onWorldSwap();
            check(Mc264EntityGlow.isNameTagStyleActive(), "ntst survives onWorldSwap");
            Mc264ClientParticles.clearSlot(4);
            check(Mc264EntityGlow.activeNameTagBackgroundAlpha() == 0.4f, "ntst clearSlot(4) falls back to slot 2");
            check(Mc264EntityGlow.setNameTagStyle(2, -1.0f, 0), "ntst clear slot 2");
            check(Mc264EntityGlow.activeNameTagBackgroundAlpha() == 0.0f, "ntst falls back to slot 1");
            Mc264ClientParticles.clearSlot(1);
            check(Mc264EntityGlow.activeNameTagBackgroundAlpha() == -1.0f, "ntst only slot 5 -> inherit bg");
            check(Mc264EntityGlow.filterNameTagBackgroundOpacity(null, 0.25f) == 0.25f, "ntst inherit uses fallback");
            checkEq(ClientVfxCodec.NAME_TAG_SHADOW, Mc264EntityGlow.activeNameTagStyleFlags(), "ntst slot 5 shadow stays");
            Mc264ClientParticles.reset();
            check(!Mc264EntityGlow.isNameTagStyleActive(), "ntst cleared on reset");
            // #1646: Mc264EntityGlow name-tag suffix validation, ascending-slot ordering, caps, and lifecycle.
            check(!Mc264EntityGlow.hasAnyNameTagSuffix(), "nts initially inactive");
            check(" -2".equals(Mc264EntityGlow.decodeNameTagSuffix(" -2".getBytes(java.nio.charset.StandardCharsets.UTF_8), 0, 3)), "nts valid ascii");
            check(Mc264EntityGlow.decodeNameTagSuffix(new byte[]{'a', 0}, 0, 2) == null, "nts reject NUL");
            check(Mc264EntityGlow.decodeNameTagSuffix(new byte[]{'a', '\n'}, 0, 2) == null, "nts reject LF");
            check(Mc264EntityGlow.decodeNameTagSuffix(new byte[]{'a', 0x7F}, 0, 2) == null, "nts reject DEL");
            check(Mc264EntityGlow.decodeNameTagSuffix(new byte[]{(byte) 0xC2, (byte) 0x85}, 0, 2) == null, "nts reject C1");
            check(Mc264EntityGlow.decodeNameTagSuffix(new byte[]{(byte) 0xC2, (byte) 0xA7, 'c'}, 0, 3) == null, "nts reject section sign");
            check(Mc264EntityGlow.decodeNameTagSuffix(new byte[]{(byte) 0xFF, (byte) 0xFE}, 0, 2) == null, "nts reject invalid UTF-8");
            check(Mc264EntityGlow.decodeNameTagSuffix(new byte[33], 0, 33) == null, "nts reject >32B");

            byte[] ns3 = buildNameTagSuffixReq((1L << 32) | 42L, 3, 0x00FF_00FF, " [B]");
            byte[] ns1 = buildNameTagSuffixReq((1L << 32) | 42L, 1, 0xFF55_55FF, " -2");
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffixUnchecked(null, ns3, ns3.length, r, 1), "nts s3 set");
            checkEq(1, r[0], "nts s3 ok");
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffixUnchecked(null, ns1, ns1.length, r, 1), "nts s1 set");
            checkEq(1, r[0], "nts s1 ok");
            var gotNs = Mc264EntityGlow.lookupNameTagSuffixes(42);
            checkEq(2, gotNs.length, "nts len 2");
            check(" -2".equals(gotNs[0].text()) && " [B]".equals(gotNs[1].text()), "nts ascending slot order");
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffixUnchecked(null, buildNameTagSuffixReq(0L, 1, 0, "x"), 21, r, 1), "nts null eid");
            checkEq(0, r[0], "nts null eid -> false");
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffix(null, null, ns1, ns1.length, r, 1), "nts null mc");
            checkEq(0, r[0], "nts null mc -> false");
            Mc264HeldItemTint.onEntityRemoved(42);
            check(!Mc264EntityGlow.hasAnyNameTagSuffix(), "nts pruned onEntityRemoved");

            for (int sl = 0; sl < 4; sl++) {
                for (int k = 1; k <= 256; k++) {
                    byte[] rq = buildNameTagSuffixReq((1L << 32) | (sl * 1000L + k), sl, 0xFFFF_FFFF, "x");
                    checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffixUnchecked(null, rq, rq.length, r, 1), "nts fill");
                    checkEq(1, r[0], "nts fill ok");
                }
                byte[] over = buildNameTagSuffixReq((1L << 32) | (sl * 1000L + 999L), sl, 0xFFFF_FFFF, "x");
                checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffixUnchecked(null, over, over.length, r, 1), "nts over slot");
                checkEq(0, r[0], "nts over slot -> false");
                byte[] upd = buildNameTagSuffixReq((1L << 32) | (sl * 1000L + 1L), sl, 0xFFFF_FFFF, "y");
                checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffixUnchecked(null, upd, upd.length, r, 1), "nts upd at cap");
                checkEq(1, r[0], "nts upd ok");
            }
            checkEq(1024, Mc264EntityGlow.activeNameTagSuffixEntryCount(), "nts global 1024");
            byte[] overG = buildNameTagSuffixReq((1L << 32) | 99999L, 9, 0xFFFF_FFFF, "x");
            checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffixUnchecked(null, overG, overG.length, r, 1), "nts over global");
            checkEq(0, r[0], "nts over global -> false");
            Mc264EntityGlow.clearSlot(0);
            checkEq(768, Mc264EntityGlow.activeNameTagSuffixEntryCount(), "nts clearSlot 0 -> 768");
            Mc264ClientParticles.onWorldSwap();
            check(!Mc264EntityGlow.hasAnyNameTagSuffix() && Mc264EntityGlow.activeNameTagSuffixEntryCount() == 0, "nts cleared onWorldSwap");
            // #1491: Mc264EntityTextures validation, resolution, last-writer-wins, caps, lifecycle, and bytecode.
            check(!Mc264EntityTextures.hasAny(), "et initially inactive");
            checkEq(0x7812_3456, Mc264EntityTextures.rgbaToArgb(0x1234_5678), "et rgbaToArgb (18-JAR)");
            byte[] okId = "mymod:entity/skeleton/mossy".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            check(Mc264EntityTextures.isValidTextureIdBytes(okId, 0, okId.length), "et valid id bytes");
            for (String bad : new String[]{"", "no_ns", ":a", "m:", "m:a:b", "M:a", "m:A", "m:../a", "m:a..b", "m:./a", "m:/a", "m:a/", "m:a//b", ".:a", "m:a\0b", "m:a\nb"}) {
                byte[] bb = bad.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                check(!Mc264EntityTextures.isValidTextureIdBytes(bb, 0, bb.length), "et rejects bytes " + bad);
            }
            if (Mc264PillarOPr4Test.class.getClassLoader().getResource("io/netty/handler/codec/DecoderException.class") != null) {
            check("mymod:textures/entity/skeleton/mossy.png".equals(
                String.valueOf(Mc264EntityTextures.resolveTextureLocation("mymod:entity/skeleton/mossy"))),
                "et resolves short ns:path");
            check("mymod:textures/entity/skeleton/mossy.png".equals(
                String.valueOf(Mc264EntityTextures.resolveTextureLocation("mymod:textures/entity/skeleton/mossy.png"))),
                "et keeps explicit textures/*.png");
            check("mymod:textures/entity/skeleton/mossy.png".equals(
                String.valueOf(Mc264EntityTextures.resolveTextureLocation("mymod:entity/skeleton/mossy.png"))),
                "et prepends textures/ for *.png");
            for (String bad : new String[]{"", "no_ns", ":a", "m:", "m:a:b", "M:a", "m:A", "m:../a", "m:a..b", "m:./a", "m:/a", "m:a/", "m:a//b", "m:.png", "m:textures/.png", ".:a", "m:a\0b", "m:a\nb"}) {
                check(Mc264EntityTextures.resolveTextureLocation(bad) == null, "et rejects " + bad);
            }
            checkEq(0x7812_3456, Mc264EntityTextures.rgbaToArgb(0x1234_5678), "et rgbaToArgb");

            byte[] et1 = buildEntityTexReq((1L << 32) | 55L, 1, "mymod:entity/skeleton/mossy");
            byte[] et2 = buildEntityTexReq((1L << 32) | 55L, 2, "other:entity/skeleton/frost");
            byte[] et2Clr = buildEntityTexReq((1L << 32) | 55L, 2, "");
            checkEq(1, Mc264EntityTextures.syncEntityTextureSetUnchecked(null, et1, et1.length, r, 1), "et s1 set");
            checkEq(1, r[0], "et s1 ok");
            check(Mc264EntityTextures.hasAnyTexture() && !Mc264EntityTextures.hasAnyLayers(), "et tex flag only");
            check("mymod:textures/entity/skeleton/mossy.png".equals(Mc264EntityTextures.lookupTexture(55).toString()), "et s1 wins");
            checkEq(1, Mc264EntityTextures.syncEntityTextureSetUnchecked(null, et2, et2.length, r, 1), "et s2 set");
            check("other:textures/entity/skeleton/frost.png".equals(Mc264EntityTextures.lookupTexture(55).toString()), "et s2 last writer wins");
            checkEq(1, Mc264EntityTextures.syncEntityTextureSetUnchecked(null, et2Clr, et2Clr.length, r, 1), "et s2 clr");
            check("mymod:textures/entity/skeleton/mossy.png".equals(Mc264EntityTextures.lookupTexture(55).toString()), "et s1 restored");

            // Bad wire & null entity & null mc.
            byte[] etBad = buildEntityTexReq((1L << 32) | 55L, 1, "mymod:../x");
            checkEq(-1, Mc264EntityTextures.syncEntityTextureSetUnchecked(null, etBad, etBad.length, r, 1), "et rejects ..");
            checkEq(-1, Mc264EntityTextures.syncEntityTextureSetUnchecked(null, et1, et1.length - 1, r, 1), "et truncated");
            byte[] etNull = buildEntityTexReq(0L, 1, "m:a");
            checkEq(1, Mc264EntityTextures.syncEntityTextureSetUnchecked(null, etNull, etNull.length, r, 1), "et null eid");
            checkEq(0, r[0], "et null eid -> false");
            checkEq(1, Mc264EntityTextures.syncEntityTextureSet(null, null, et1, et1.length, r, 1), "et null mc");
            checkEq(0, r[0], "et null mc -> false");

            // Layers wire + last-writer-wins + onEntityRemoved.
            byte[] el1 = buildEntityLayersReq((1L << 32) | 55L, 1,
                new String[]{"m:mud", "m:eyes"}, new int[]{0x1122_33FF, 0xFF00_0080}, new boolean[]{false, true});
            checkEq(1, Mc264EntityTextures.syncEntityLayersSetUnchecked(null, el1, el1.length, r, 1), "el s1 set");
            checkEq(1, r[0], "el s1 ok");
            check(Mc264EntityTextures.hasAnyLayers(), "el flag active");
            Mc264EntityTextures.LayerSpec[] gotL = Mc264EntityTextures.lookupLayers(55);
            checkEq(2, gotL.length, "el len 2");
            checkEq(0xFF11_2233, gotL[0].tintArgb(), "el[0] argb");
            check(!gotL[0].glow() && gotL[1].glow(), "el glow flags");
            checkEq(0x80FF_0000, gotL[1].tintArgb(), "el[1] argb");
            byte[] el5 = new byte[16];
            el5[12] = 5;
            checkEq(-1, Mc264EntityTextures.syncEntityLayersSetUnchecked(null, el5, 16, r, 1), "el count 5 rejected");
            byte[] elBadGlow = el1.clone();
            elBadGlow[20] = 2;
            checkEq(-1, Mc264EntityTextures.syncEntityLayersSetUnchecked(null, elBadGlow, elBadGlow.length, r, 1), "el glow=2 rejected");

            Mc264HeldItemTint.onEntityRemoved(55);
            check(!Mc264EntityTextures.hasAny(), "et/el pruned onEntityRemoved");

            // Caps: 512 per slot, 2048 global (4 * 512), in-place update & clear allowed.
            var sampleTex = Mc264EntityTextures.resolveTextureLocation("m:t");
            var sampleTex2 = Mc264EntityTextures.resolveTextureLocation("m:u");
            for (int sl = 0; sl < 4; sl++) {
                for (int k = 1; k <= 512; k++) {
                    check(Mc264EntityTextures.setTexture(sl, sl * 1000 + k, sampleTex), "et fill");
                }
                check(!Mc264EntityTextures.setTexture(sl, sl * 1000 + 999, sampleTex), "et over slot cap");
                check(Mc264EntityTextures.setTexture(sl, sl * 1000 + 1, sampleTex2), "et in-place at cap");
            }
            checkEq(2048, Mc264EntityTextures.totalTextureEntries(), "et global 2048");
            check(!Mc264EntityTextures.setTexture(9, 99999, sampleTex), "et over global cap");
            check(Mc264EntityTextures.setTexture(9, 99999, null), "et clear at global cap");
            Mc264EntityTextures.clearSlot(0);
            checkEq(1536, Mc264EntityTextures.totalTextureEntries(), "et clearSlot 0 -> 1536");
            Mc264ClientParticles.onWorldSwap();
            check(!Mc264EntityTextures.hasAny() && Mc264EntityTextures.totalTextureEntries() == 0, "et cleared onWorldSwap");
            }
            verifyEntityTexturesBytecode();
            verifyEntityGlowBytecode();
        } finally {
            Mc264EntityGlow.reset();
            Mc264EntityTextures.reset();
        }

        // 4. Null-safe POI and anvil fast paths.
        check(!Mc264VillagerPoi.filterHasPoi(false, null), "filterHasPoi false");
        check(Mc264VillagerPoi.filterHasPoi(true, null), "filterHasPoi true");
        check(Mc264VillagerPoi.filterPoiForState(Optional.empty(), null).isEmpty(), "filterPoiForState empty");
        check(Mc264PickupAnvil.filterAnvilMayPickup(true, null, false, null), "anvil orig true");
        check(!Mc264PickupAnvil.filterAnvilMayPickup(false, null, true, null), "anvil null cost false");

        // 5. MVPR v2 Hero of the Village gift fast paths, validation, and bytecode contract (18-JAR safe).
        Mc264VillagerPoi.resetHeroGiftsForTest();
        try {
            check(!Mc264VillagerPoi.hasCustomHeroGifts(), "hero gifts initially empty");
            check(Mc264VillagerPoi.filterHeroGiftLootTable(null, null) == null, "filterHeroGift null/null");
            check(Mc264VillagerPoi.resolveHeroGiftLootTable(null, false, null) == null, "resolveHeroGift null adult");
            check(Mc264VillagerPoi.resolveHeroGiftLootTable(null, true, null) == null, "resolveHeroGift null baby");

            HostDiagRing diag = new HostDiagRing(32, 0L);
            check(!Mc264VillagerPoi.registerHeroGift(null, "mi:ind", null, diag), "null gift skipped");
            check(!Mc264VillagerPoi.registerHeroGift(null, "mi:ind", "", diag), "empty gift skipped");
            checkEq(0, diag.snapshot().size(), "empty/null gift emits no warning");

            String[] badColon = { "no_colon", ":path", "ns:", "ns:a:b" };
            for (String bad : badColon) {
                check(!Mc264VillagerPoi.registerHeroGift(null, "mi:ind", bad, diag), "reject " + bad);
            }
            checkEq(badColon.length,
                diag.snapshot().stream().filter(e -> "MVPR_GIFT".equals(e.code())).count(),
                "MVPR_GIFT warnings for malformed colon IDs");
            check(!Mc264VillagerPoi.hasCustomHeroGifts(), "hero gifts still empty after invalid IDs");
        } finally {
            Mc264VillagerPoi.resetHeroGiftsForTest();
        }
        verifyVillagerPoiBytecode();
        if (hasRuntimeDeps()) {
            HeroGiftRuntimeChecks.run();
            EntityInvisibleRuntimeChecks.run();
            EntityUseItemShowRuntimeChecks.run();
            EntityFuseRuntimeChecks.run();
        } else {
            System.out.println("[Mc264PillarOPr4Test] NOTE: skipped HeroGiftRuntimeChecks (compile-only MARROW_MC264_CP)");
        }

        System.out.println("[Mc264PillarOPr4Test] PASS (" + checks + " checks)");
    }

    private static void verifyEntityInspectEyeHeightBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesClient = false;
            boolean callsGetEyeHeight = false;
            boolean callsIsRemoved = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    if (ce.asInternalName().startsWith("net/minecraft/client/")) {
                        usesClient = true;
                    }
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    String desc = mr.type().stringValue();
                    if ("net/minecraft/world/entity/Entity".equals(owner) && "getEyeHeight".equals(name) && "()F".equals(desc)) {
                        callsGetEyeHeight = true;
                    } else if ("net/minecraft/world/entity/Entity".equals(owner) && "isRemoved".equals(name) && "()Z".equals(desc)) {
                        callsIsRemoved = true;
                    }
                }
            }
            check(!usesClient, "Mc264EntityInspect has zero net.minecraft.client refs");
            check(callsGetEyeHeight, "Mc264EntityInspect invokes Entity.getEyeHeight()F directly");
            check(callsIsRemoved, "Mc264EntityInspect invokes Entity.isRemoved()Z directly");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyEntityInspectEffectsExBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for effects_ex check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean callsWallClock = false;
            boolean callsNanoTime = false;
            boolean callsGetApplied = false;
            boolean callsSetApplied = false;
            boolean callsGetUpdated = false;
            boolean callsSetUpdated = false;
            boolean usesClient = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("net/minecraft/client/")) {
                    usesClient = true;
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if ("java/lang/System".equals(owner) && "currentTimeMillis".equals(name)) {
                        callsWallClock = true;
                    } else if ("java/lang/System".equals(owner) && "nanoTime".equals(name)) {
                        callsNanoTime = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    String owner = imr.owner().asInternalName();
                    String name = imr.name().stringValue();
                    if ("com/marrow/bridge/MarrowMobEffectInstanceAccess".equals(owner)) {
                        if ("marrow$getAppliedNanos".equals(name)) callsGetApplied = true;
                        else if ("marrow$setAppliedNanos".equals(name)) callsSetApplied = true;
                        else if ("marrow$getUpdatedNanos".equals(name)) callsGetUpdated = true;
                        else if ("marrow$setUpdatedNanos".equals(name)) callsSetUpdated = true;
                    }
                }
            }
            check(!usesClient, "Mc264EntityInspect has zero net.minecraft.client refs");
            check(!callsWallClock, "Mc264EntityInspect never uses System.currentTimeMillis");
            check(callsNanoTime, "Mc264EntityInspect uses monotonic System.nanoTime");
            check(callsGetApplied && callsSetApplied && callsGetUpdated && callsSetUpdated,
                "Mc264EntityInspect uses MarrowMobEffectInstanceAccess getters and setters");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyEntityInspectPoseInfoBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for pose info check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            for (var pe : cm.constantPool()) {
                if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                    check(!ce.asInternalName().startsWith("net/minecraft/client/"),
                        "Mc264EntityInspect must not reference net.minecraft.client.*: " + ce.asInternalName());
                }
            }
            java.lang.classfile.MethodModel enc = null;
            for (var mm : cm.methods()) {
                if ("encodeEntityPoseInfo".equals(mm.methodName().stringValue())) {
                    enc = mm;
                    break;
                }
            }
            check(enc != null && enc.code().isPresent(), "encodeEntityPoseInfo method with code present");
            boolean callsGetPose = false;
            boolean callsPoseId = false;
            boolean callsTamableSitPose = false;
            boolean callsPandaSit = false;
            boolean callsCamelSit = false;
            boolean callsFoxSit = false;
            boolean callsLivingSleep = false;
            boolean callsAxolotlDead = false;
            boolean callsArmadilloState = false;
            boolean readsRolling = false;
            for (var el : enc.code().get()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    String desc = inv.type().stringValue();
                    check(!owner.startsWith("java/lang/reflect/") && !owner.startsWith("java/lang/invoke/"),
                        "encodeEntityPoseInfo must not use reflection: " + owner + "." + name);
                    check(!"isOrderedToSit".equals(name) && !"setOrderedToSit".equals(name)
                        && !"setInSittingPose".equals(name) && !"setPose".equals(name)
                        && !"sit".equals(name) && !"sitDown".equals(name) && !"setSitting".equals(name)
                        && !"setSleeping".equals(name) && !"setPlayingDead".equals(name)
                        && !"switchToState".equals(name) && !"rollUp".equals(name) && !"rollOut".equals(name)
                        && !"startSleeping".equals(name) && !"stopSleeping".equals(name)
                        && !"isRolling".equals(name),
                        "encodeEntityPoseInfo must not read AI orders or mutate state: " + owner + "." + name);
                    if ("net/minecraft/world/entity/Entity".equals(owner) && "getPose".equals(name)
                        && "()Lnet/minecraft/world/entity/Pose;".equals(desc)) {
                        callsGetPose = true;
                    } else if ("net/minecraft/world/entity/Pose".equals(owner) && "id".equals(name) && "()I".equals(desc)) {
                        callsPoseId = true;
                    } else if ("net/minecraft/world/entity/TamableAnimal".equals(owner) && "isInSittingPose".equals(name) && "()Z".equals(desc)) {
                        callsTamableSitPose = true;
                    } else if ("net/minecraft/world/entity/animal/panda/Panda".equals(owner) && "isSitting".equals(name) && "()Z".equals(desc)) {
                        callsPandaSit = true;
                    } else if ("net/minecraft/world/entity/animal/camel/Camel".equals(owner) && "isCamelSitting".equals(name) && "()Z".equals(desc)) {
                        callsCamelSit = true;
                    } else if ("net/minecraft/world/entity/animal/fox/Fox".equals(owner) && "isSitting".equals(name) && "()Z".equals(desc)) {
                        callsFoxSit = true;
                    } else if ("net/minecraft/world/entity/LivingEntity".equals(owner) && "isSleeping".equals(name) && "()Z".equals(desc)) {
                        callsLivingSleep = true;
                    } else if ("net/minecraft/world/entity/animal/axolotl/Axolotl".equals(owner) && "isPlayingDead".equals(name) && "()Z".equals(desc)) {
                        callsAxolotlDead = true;
                    } else if ("net/minecraft/world/entity/animal/armadillo/Armadillo".equals(owner) && "getState".equals(name)
                        && "()Lnet/minecraft/world/entity/animal/armadillo/Armadillo$ArmadilloState;".equals(desc)) {
                        callsArmadilloState = true;
                    }
                } else if (el instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                    if ("net/minecraft/world/entity/animal/armadillo/Armadillo$ArmadilloState".equals(fi.owner().asInternalName())
                        && "ROLLING".equals(fi.name().stringValue())) {
                        readsRolling = true;
                    }
                }
            }
            check(callsGetPose, "encodeEntityPoseInfo calls Entity.getPose()");
            check(callsPoseId, "encodeEntityPoseInfo calls Pose.id()");
            check(callsTamableSitPose, "encodeEntityPoseInfo calls TamableAnimal.isInSittingPose()");
            check(callsPandaSit, "encodeEntityPoseInfo calls Panda.isSitting()");
            check(callsCamelSit, "encodeEntityPoseInfo calls Camel.isCamelSitting()");
            check(callsFoxSit, "encodeEntityPoseInfo calls Fox.isSitting()");
            check(callsLivingSleep, "encodeEntityPoseInfo calls LivingEntity.isSleeping()");
            check(callsAxolotlDead, "encodeEntityPoseInfo calls Axolotl.isPlayingDead()");
            check(callsArmadilloState, "encodeEntityPoseInfo calls Armadillo.getState()");
            check(readsRolling, "encodeEntityPoseInfo checks ArmadilloState.ROLLING");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyEntityInspectCopperGolemBytecode() {
        final String cgInternal = "net/minecraft/world/entity/animal/golem/CopperGolem";
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for copper golem check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean callsGetWeather = false;
            boolean callsIsWaxed = false;
            boolean callsForbidden = false;
            boolean refsSchedule = false;
            boolean refsClient = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if (cgInternal.equals(owner) && "getWeatherState".equals(name)
                        && "()Lnet/minecraft/world/level/block/WeatheringCopper$WeatherState;".equals(mr.type().stringValue())) {
                        callsGetWeather = true;
                    } else if (cgInternal.equals(owner) && "isWaxed".equals(name)
                        && "()Z".equals(mr.type().stringValue())) {
                        callsIsWaxed = true;
                    } else if (cgInternal.equals(owner) && ("setWeatherState".equals(name)
                        || "setWaxed".equals(name) || "updateWeathering".equals(name)
                        || "turnToStatue".equals(name))) {
                        callsForbidden = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.Utf8Entry ue) {
                    String s = ue.stringValue();
                    if (s.contains("nextWeatheringTick") || s.contains("next_weather_age")) {
                        refsSchedule = true;
                    }
                    if (s.contains("net/minecraft/client/")) {
                        refsClient = true;
                    }
                }
            }
            check(callsGetWeather, "Mc264EntityInspect invokes CopperGolem.getWeatherState()");
            check(callsIsWaxed, "Mc264EntityInspect invokes CopperGolem.isWaxed()Z");
            check(!callsForbidden, "Mc264EntityInspect never mutates CopperGolem state");
            check(!refsSchedule, "Mc264EntityInspect never references nextWeatheringTick or next_weather_age");
            check(!refsClient, "Mc264EntityInspect never references net/minecraft/client/");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
        // Confirm vanilla 26.4.1 CopperGolem.isWaxed() is public and checks nextWeatheringTick == -2L (IGNORE_WEATHERING_TICK).
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/" + cgInternal + ".class")) {
            check(in != null, "CopperGolem.class present");
            ClassModel cg = ClassFile.of().parse(in.readAllBytes());
            var isWaxed = cg.methods().stream()
                .filter(m -> "isWaxed".equals(m.methodName().stringValue()) && "()Z".equals(m.methodType().stringValue()))
                .findFirst().orElse(null);
            check(isWaxed != null && isWaxed.flags().has(java.lang.reflect.AccessFlag.PUBLIC),
                "CopperGolem.isWaxed()Z is public in 26.4.1");
            boolean readsNextTick = isWaxed.code().orElseThrow().elementStream().anyMatch(ce ->
                ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                    && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                    && "nextWeatheringTick".equals(fi.name().stringValue())
                    && "J".equals(fi.type().stringValue()));
            boolean loadsMinusTwo = isWaxed.code().orElseThrow().elementStream().anyMatch(ce ->
                ce instanceof java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction lci
                    && Long.valueOf(-2L).equals(lci.constantValue()));
            check(readsNextTick && loadsMinusTwo, "CopperGolem.isWaxed() compares nextWeatheringTick to -2L");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading CopperGolem.class", ex);
        }
    }

    private static void verifyEntityInspectMannequinBytecode() {
        final String manInternal = "net/minecraft/world/entity/decoration/Mannequin";
        final String cliManInternal = "net/minecraft/client/entity/ClientMannequin";
        for (String cls : new String[] {
            "/com/marrow/mc264/Mc264EntityInspect.class",
            "/com/marrow/mc264/Mc264BiomeClimate.class",
            "/com/marrow/mc264/Mc264BiomeClimate$ClientLookup.class"
        }) {
            try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream(cls)) {
                check(in != null, cls + " present for mannequin check");
                ClassModel cm = ClassFile.of().parse(in.readAllBytes());
                for (var pe : cm.constantPool()) {
                    if (pe instanceof java.lang.classfile.constantpool.Utf8Entry ue) {
                        String s = ue.stringValue();
                        check(!s.contains("net/minecraft/client/"), cls + " never references net/minecraft/client/");
                        check(!s.contains("java/lang/reflect/"), cls + " never uses java.lang.reflect");
                    } else if (pe instanceof MethodRefEntry mr) {
                        String owner = mr.owner().asInternalName();
                        String name = mr.name().stringValue();
                        if (manInternal.equals(owner)) {
                            check(!"setDescription".equals(name) && !"setHideDescription".equals(name)
                                && !"addAdditionalSaveData".equals(name) && !"readAdditionalSaveData".equals(name),
                                cls + " never mutates or serializes Mannequin");
                        }
                    }
                }
            } catch (java.io.IOException ex) {
                throw new AssertionError("failed reading " + cls, ex);
            }
        }
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264ClientParticles.class")) {
            check(in != null, "Mc264ClientParticles.class present for mannequin check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean callsBelowName = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof MethodRefEntry mr
                    && cliManInternal.equals(mr.owner().asInternalName())
                    && "belowNameDisplay".equals(mr.name().stringValue())
                    && "()Lnet/minecraft/network/chat/Component;".equals(mr.type().stringValue())) {
                    callsBelowName = true;
                }
            }
            check(callsBelowName, "Mc264ClientParticles invokes ClientMannequin.belowNameDisplay()");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264ClientParticles.class", ex);
        }
        // Confirm vanilla 26.4.1 ClientMannequin.belowNameDisplay() is public and delegates directly to getDescription().
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/" + cliManInternal + ".class")) {
            check(in != null, "ClientMannequin.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            var bnd = cm.methods().stream()
                .filter(m -> "belowNameDisplay".equals(m.methodName().stringValue())
                    && "()Lnet/minecraft/network/chat/Component;".equals(m.methodType().stringValue()))
                .findFirst().orElse(null);
            check(bnd != null && bnd.flags().has(java.lang.reflect.AccessFlag.PUBLIC),
                "ClientMannequin.belowNameDisplay() is public in 26.4.1");
            boolean callsGetDesc = bnd.code().orElseThrow().elementStream().anyMatch(ce ->
                ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                    && "getDescription".equals(ii.name().stringValue())
                    && "()Lnet/minecraft/network/chat/Component;".equals(ii.type().stringValue()));
            check(callsGetDesc, "ClientMannequin.belowNameDisplay() delegates to getDescription()");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading ClientMannequin.class", ex);
        }
        // Confirm vanilla 26.4.1 Mannequin.<clinit> builds DEFAULT_DESCRIPTION from entity.minecraft.mannequin.label.
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/" + manInternal + ".class")) {
            check(in != null, "Mannequin.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            var clinit = cm.methods().stream()
                .filter(m -> "<clinit>".equals(m.methodName().stringValue()))
                .findFirst().orElse(null);
            check(clinit != null, "Mannequin.<clinit> present");
            boolean loadsKey = clinit.code().orElseThrow().elementStream().anyMatch(ce ->
                ce instanceof java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction lci
                    && PlayerOpsCodec.MANNEQUIN_DEFAULT_DESCRIPTION_KEY.equals(lci.constantValue()));
            boolean storesDefault = clinit.code().orElseThrow().elementStream().anyMatch(ce ->
                ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                    && fi.opcode() == java.lang.classfile.Opcode.PUTSTATIC
                    && "DEFAULT_DESCRIPTION".equals(fi.name().stringValue()));
            check(loadsKey && storesDefault, "Mannequin.DEFAULT_DESCRIPTION uses entity.minecraft.mannequin.label");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mannequin.class", ex);
        }
    }

    private static void verifyEntityInspectZombieVillagerBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for zombie villager check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean callsIsConverting = false;
            boolean callsGetConvTime = false;
            boolean callsForbidden = false;
            boolean refsStarter = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if ("net/minecraft/world/entity/monster/zombie/ZombieVillager".equals(owner)
                        && "isConverting".equals(name) && "()Z".equals(mr.type().stringValue())) {
                        callsIsConverting = true;
                    } else if ("startConverting".equals(name) || "finishConversion".equals(name)
                        || "setVillagerConversionTime".equals(name)) {
                        callsForbidden = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    if ("com/marrow/bridge/MarrowZombieVillagerAccess".equals(imr.owner().asInternalName())
                        && "marrow$getVillagerConversionTime".equals(imr.name().stringValue())
                        && "()I".equals(imr.type().stringValue())) {
                        callsGetConvTime = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.Utf8Entry ue) {
                    if (ue.stringValue().contains("conversionStarter")) {
                        refsStarter = true;
                    }
                }
            }
            check(callsIsConverting, "Mc264EntityInspect invokes ZombieVillager.isConverting()Z");
            check(callsGetConvTime, "Mc264EntityInspect reads MarrowZombieVillagerAccess.marrow$getVillagerConversionTime()I");
            check(!callsForbidden, "Mc264EntityInspect never mutates ZombieVillager conversion state");
            check(!refsStarter, "Mc264EntityInspect never references conversionStarter");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyEntityInspectVillagerBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for villager check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean callsForbidden = false;
            boolean callsRawOffers = false;
            boolean callsRestocksToday = false;
            boolean callsLastRestock = false;
            boolean callsGetUses = false;
            boolean callsGetGameTime = false;
            boolean callsGetResourceKey = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if ("getOffers".equals(name) || "needsToRestock".equals(name) || "shouldRestock".equals(name)) {
                        callsForbidden = true;
                    } else if ("net/minecraft/world/item/trading/MerchantOffer".equals(owner) && "getUses".equals(name)) {
                        callsGetUses = true;
                    } else if (("net/minecraft/server/level/ServerLevel".equals(owner)
                        || "net/minecraft/world/level/Level".equals(owner)) && "getGameTime".equals(name)) {
                        callsGetGameTime = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    String owner = imr.owner().asInternalName();
                    String name = imr.name().stringValue();
                    if ("getOffers".equals(name) || "needsToRestock".equals(name) || "shouldRestock".equals(name)) {
                        callsForbidden = true;
                    } else if ("com/marrow/mc264/AbstractVillagerOffersAccess".equals(owner)
                        && "marrow$getRawOffers".equals(name)) {
                        callsRawOffers = true;
                    } else if ("com/marrow/bridge/MarrowVillagerAccess".equals(owner)
                        && "marrow$getNumberOfRestocksToday".equals(name)) {
                        callsRestocksToday = true;
                    } else if ("com/marrow/bridge/MarrowVillagerAccess".equals(owner)
                        && "marrow$getLastRestockGameTime".equals(name)) {
                        callsLastRestock = true;
                    } else if ("net/minecraft/core/Registry".equals(owner) && "getResourceKey".equals(name)) {
                        callsGetResourceKey = true;
                    }
                }
            }
            check(!callsForbidden, "Mc264EntityInspect never invokes getOffers/needsToRestock/shouldRestock");
            check(callsRawOffers, "Mc264EntityInspect reads AbstractVillagerOffersAccess.marrow$getRawOffers");
            check(callsRestocksToday, "Mc264EntityInspect reads MarrowVillagerAccess.marrow$getNumberOfRestocksToday");
            check(callsLastRestock, "Mc264EntityInspect reads MarrowVillagerAccess.marrow$getLastRestockGameTime");
            check(callsGetUses, "Mc264EntityInspect reads MerchantOffer.getUses");
            check(callsGetGameTime, "Mc264EntityInspect reads Level/ServerLevel.getGameTime");
            check(callsGetResourceKey, "Mc264EntityInspect uses Registry.getResourceKey (not DefaultedRegistry.getKey)");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/AbstractVillagerOffersAccess.class")) {
            check(in != null, "AbstractVillagerOffersAccess.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesClient = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("net/minecraft/client/")) {
                    usesClient = true;
                }
            }
            check(!usesClient, "AbstractVillagerOffersAccess has zero net.minecraft.client refs");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading AbstractVillagerOffersAccess.class", ex);
        }
    }

    private static void verifyEntityInspectDropTimerBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for drop timer check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean readsEggTime = false;
            boolean readsSniffCooldown = false;
            boolean callsScuteTime = false;
            boolean callsHasMemory = false;
            boolean callsTimeUntilExpiry = false;
            boolean callsBrainWrite = false;
            boolean usesReflect = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("java/lang/reflect/")) {
                    usesReflect = true;
                } else if (pe instanceof java.lang.classfile.constantpool.FieldRefEntry fr) {
                    String owner = fr.owner().asInternalName();
                    String name = fr.name().stringValue();
                    if ("net/minecraft/world/entity/animal/chicken/Chicken".equals(owner) && "eggTime".equals(name)) {
                        readsEggTime = true;
                    } else if ("net/minecraft/world/entity/ai/memory/MemoryModuleType".equals(owner)
                        && "SNIFF_COOLDOWN".equals(name)) {
                        readsSniffCooldown = true;
                    }
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if ("net/minecraft/world/entity/ai/Brain".equals(owner)) {
                        if ("hasMemoryValue".equals(name)) {
                            callsHasMemory = true;
                        } else if ("getTimeUntilExpiry".equals(name)) {
                            callsTimeUntilExpiry = true;
                        } else if ("setMemory".equals(name) || "setMemoryWithExpiry".equals(name)
                            || "eraseMemory".equals(name) || "tick".equals(name)) {
                            callsBrainWrite = true;
                        }
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    if ("com/marrow/bridge/MarrowArmadilloAccess".equals(imr.owner().asInternalName())
                        && "marrow$getScuteTime".equals(imr.name().stringValue())) {
                        callsScuteTime = true;
                    }
                }
            }
            check(!usesReflect, "Mc264EntityInspect has zero java.lang.reflect refs");
            check(readsEggTime, "Mc264EntityInspect reads Chicken.eggTime directly");
            check(callsScuteTime, "Mc264EntityInspect reads MarrowArmadilloAccess.marrow$getScuteTime");
            check(readsSniffCooldown, "Mc264EntityInspect references MemoryModuleType.SNIFF_COOLDOWN");
            check(callsHasMemory, "Mc264EntityInspect guards SNIFF_COOLDOWN with Brain.hasMemoryValue");
            check(callsTimeUntilExpiry, "Mc264EntityInspect reads Brain.getTimeUntilExpiry");
            check(!callsBrainWrite, "Mc264EntityInspect never mutates or ticks Brain");
            // Ensure encodeEntityDropTimer emits no L2I narrowing or PUTFIELD writes.
            var enc = cm.methods().stream()
                .filter(m -> "encodeEntityDropTimer".equals(m.methodName().stringValue()))
                .findFirst().orElseThrow();
            boolean narrowsOrWrites = enc.code().orElseThrow().elementStream().anyMatch(ce ->
                (ce instanceof java.lang.classfile.Instruction ins
                    && ins.opcode() == java.lang.classfile.Opcode.L2I)
                || (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                    && (fi.opcode() == java.lang.classfile.Opcode.PUTFIELD
                        || fi.opcode() == java.lang.classfile.Opcode.PUTSTATIC)));
            check(!narrowsOrWrites, "encodeEntityDropTimer never narrows long to int or writes fields");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyDisplayAndFallingBlockBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesClient = false;
            boolean callsBlockDisplayAcc = false;
            boolean callsFallingGetState = false;
            boolean callsBlockGetId = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("net/minecraft/client/")) {
                    usesClient = true;
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    String desc = mr.type().stringValue();
                    if ("net/minecraft/world/entity/item/FallingBlockEntity".equals(owner)
                        && "getBlockState".equals(name)
                        && "()Lnet/minecraft/world/level/block/state/BlockState;".equals(desc)) {
                        callsFallingGetState = true;
                    } else if ("net/minecraft/world/level/block/Block".equals(owner)
                        && "getId".equals(name)
                        && "(Lnet/minecraft/world/level/block/state/BlockState;)I".equals(desc)) {
                        callsBlockGetId = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    if ("com/marrow/mc264/BlockDisplayAccess".equals(imr.owner().asInternalName())
                        && "marrow$getBlockState".equals(imr.name().stringValue())
                        && "()Lnet/minecraft/world/level/block/state/BlockState;".equals(imr.type().stringValue())) {
                        callsBlockDisplayAcc = true;
                    }
                }
            }
            check(!usesClient, "Mc264EntityInspect has zero net.minecraft.client refs (#1162)");
            check(callsBlockDisplayAcc, "Mc264EntityInspect invokes BlockDisplayAccess.marrow$getBlockState");
            check(callsFallingGetState, "Mc264EntityInspect invokes FallingBlockEntity.getBlockState");
            check(callsBlockGetId, "Mc264EntityInspect invokes Block.getId(BlockState)I");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityExtras$Tracker.class")) {
            check(in != null, "Mc264EntityExtras$Tracker.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesClient = false;
            boolean usesReflect = false;
            boolean callsItemDisplayAcc = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    String cn = ce.asInternalName();
                    if (cn.startsWith("net/minecraft/client/")) usesClient = true;
                    if (cn.startsWith("java/lang/reflect/")) usesReflect = true;
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    if ("com/marrow/mc264/ItemDisplayAccess".equals(imr.owner().asInternalName())
                        && "marrow$getItemStack".equals(imr.name().stringValue())
                        && "()Lnet/minecraft/world/item/ItemStack;".equals(imr.type().stringValue())) {
                        callsItemDisplayAcc = true;
                    }
                }
            }
            check(!usesClient, "Mc264EntityExtras$Tracker has zero net.minecraft.client refs");
            check(!usesReflect, "Mc264EntityExtras$Tracker has zero java.lang.reflect refs");
            check(callsItemDisplayAcc, "Mc264EntityExtras$Tracker invokes ItemDisplayAccess.marrow$getItemStack");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityExtras$Tracker.class", ex);
        }
        for (String res : new String[] {
            "/com/marrow/mc264/ItemDisplayAccess.class",
            "/com/marrow/mc264/BlockDisplayAccess.class",
        }) {
            try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream(res)) {
                check(in != null, res + " present");
                ClassModel cm = ClassFile.of().parse(in.readAllBytes());
                boolean usesClient = false;
                for (var pe : cm.constantPool()) {
                    if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("net/minecraft/client/")) {
                        usesClient = true;
                    }
                }
                check(!usesClient, res + " has zero net.minecraft.client refs");
            } catch (java.io.IOException ex) {
                throw new AssertionError("failed reading " + res, ex);
            }
        }
    }

    private static void verifyExplosionAnimalOpsBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264ExplosionAnimalOps.class")) {
            check(in != null, "Mc264ExplosionAnimalOps.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesReflectOrClient = false;
            boolean callsSetAge = false;
            boolean callsCanBeABaby = false;
            boolean callsResetLove = false;
            boolean callsPlayAmbient = false;
            boolean callsStopping = false;
            boolean callsInChunkGen = false;
            boolean callsSetLastDamageSource = false;
            boolean callsCheckMemory = false;
            boolean callsSetMemoryWithExpiry = false;
            boolean callsForbiddenHurtOrAggro = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    String n = ce.asInternalName();
                    if (n.startsWith("java/lang/reflect/") || n.startsWith("net/minecraft/client/")) {
                        usesReflectOrClient = true;
                    }
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    String desc = mr.type().stringValue();
                    if ("net/minecraft/world/entity/AgeableMob".equals(owner) && "setAge".equals(name) && "(I)V".equals(desc)) {
                        callsSetAge = true;
                    } else if ("net/minecraft/world/entity/AgeableMob".equals(owner) && "canBeABaby".equals(name) && "()Z".equals(desc)) {
                        callsCanBeABaby = true;
                    } else if ("net/minecraft/world/entity/animal/Animal".equals(owner) && "resetLove".equals(name) && "()V".equals(desc)) {
                        callsResetLove = true;
                    } else if ("net/minecraft/world/entity/Mob".equals(owner) && "playAmbientSound".equals(name) && "()V".equals(desc)) {
                        callsPlayAmbient = true;
                    } else if ("com/marrow/mc264/Mc264Adapter".equals(owner) && "isServerStoppingOrStopped".equals(name) && "()Z".equals(desc)) {
                        callsStopping = true;
                    } else if ("com/marrow/mc264/Mc264StagedChunkGen".equals(owner) && "isInChunkGen".equals(name) && "(Lcom/marrow/mc264/Mc264Adapter;)Z".equals(desc)) {
                        callsInChunkGen = true;
                    } else if (("net/minecraft/world/entity/PathfinderMob".equals(owner)
                            || "net/minecraft/world/entity/LivingEntity".equals(owner))
                        && "setLastDamageSource".equals(name)
                        && "(Lnet/minecraft/world/damagesource/DamageSource;)V".equals(desc)) {
                        callsSetLastDamageSource = true;
                    } else if ("net/minecraft/world/entity/ai/Brain".equals(owner) && "checkMemory".equals(name)) {
                        callsCheckMemory = true;
                    } else if ("net/minecraft/world/entity/ai/Brain".equals(owner) && "setMemoryWithExpiry".equals(name)) {
                        callsSetMemoryWithExpiry = true;
                    } else if ("setLastHurtByMob".equals(name) || "hurtServer".equals(name)
                        || "playHurtSound".equals(name) || "knockback".equals(name)
                        || "thunderHit".equals(name)) {
                        callsForbiddenHurtOrAggro = true;
                    }
                }
            }
            check(!usesReflectOrClient, "Mc264ExplosionAnimalOps has zero reflection and zero client refs");
            check(callsSetAge, "Mc264ExplosionAnimalOps invokes AgeableMob.setAge(I)V directly");
            check(callsCanBeABaby, "Mc264ExplosionAnimalOps invokes AgeableMob.canBeABaby()Z directly");
            check(callsResetLove, "Mc264ExplosionAnimalOps invokes Animal.resetLove()V directly");
            check(callsPlayAmbient, "Mc264ExplosionAnimalOps invokes Mob.playAmbientSound()V directly");
            check(callsStopping, "Mc264ExplosionAnimalOps checks isServerStoppingOrStopped()");
            check(callsInChunkGen, "Mc264ExplosionAnimalOps checks Mc264StagedChunkGen.isInChunkGen");
            check(callsSetLastDamageSource, "Mc264ExplosionAnimalOps invokes setLastDamageSource directly");
            check(callsCheckMemory, "Mc264ExplosionAnimalOps invokes Brain.checkMemory directly");
            check(callsSetMemoryWithExpiry, "Mc264ExplosionAnimalOps invokes Brain.setMemoryWithExpiry directly");
            check(!callsForbiddenHurtOrAggro, "Mc264ExplosionAnimalOps never calls setLastHurtByMob/hurtServer/playHurtSound/knockback/thunderHit");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264ExplosionAnimalOps.class", ex);
        }
    }

    private static String readTagJson(String path) throws java.io.IOException {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream(path)) {
            check(in != null, "missing vanilla tag " + path);
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static void verifyPanicDamageTypeTags() {
        try {
            String causes = readTagJson("/data/minecraft/tags/damage_type/panic_causes.json");
            String env = readTagJson("/data/minecraft/tags/damage_type/panic_environmental_causes.json");
            String playerAtk = readTagJson("/data/minecraft/tags/damage_type/is_player_attack.json");
            String isFire = readTagJson("/data/minecraft/tags/damage_type/is_fire.json");
            check(causes.contains("\"#minecraft:panic_environmental_causes\""), "panic_causes includes panic_environmental_causes");
            check(causes.contains("\"minecraft:mob_attack\""), "panic_causes includes mob_attack");
            check(causes.contains("\"#minecraft:is_player_attack\""), "panic_causes includes is_player_attack");
            check(playerAtk.contains("\"minecraft:player_attack\""), "is_player_attack includes player_attack");
            check(env.contains("\"minecraft:lightning_bolt\""), "panic_environmental_causes includes lightning_bolt");
            check(!isFire.contains("\"minecraft:lightning_bolt\""), "lightning_bolt is not in is_fire");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading vanilla panic damage_type tags", ex);
        }
    }

    private static void verifyVillagerPoiBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264VillagerPoi.class")) {
            check(in != null, "Mc264VillagerPoi.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean foundFilter = false;
            String wantDesc = "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/world/entity/npc/villager/Villager;)Lnet/minecraft/resources/ResourceKey;";
            for (MethodModel mm : cm.methods()) {
                if ("filterHeroGiftLootTable".equals(mm.methodName().stringValue())
                    && wantDesc.equals(mm.methodType().stringValue())) {
                    int flags = mm.flags().flagsMask();
                    foundFilter = (flags & (ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC))
                        == (ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
                }
            }
            check(foundFilter, "Mc264VillagerPoi.filterHeroGiftLootTable public static descriptor");
            boolean usesReflect = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    String n = ce.asInternalName();
                    if (n.startsWith("java/lang/reflect/") || n.startsWith("net/minecraft/client/")) {
                        usesReflect = true;
                    }
                }
            }
            check(!usesReflect, "Mc264VillagerPoi has zero reflection and zero client refs");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264VillagerPoi.class", ex);
        }
    }

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = Mc264PillarOPr4Test.class.getClassLoader();
        return cl.getResource("io/netty/handler/codec/DecoderException.class") != null
            && cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null;
    }


    private static byte[] buildNameTagSuffixReq(long entityBits, int slot, int rgba, String text) {
        byte[] tb = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return ByteBuffer.allocate(ClientVfxCodec.ENTITY_NAME_TAG_SET_SUFFIX_SYNC_HDR_BYTES + tb.length)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(entityBits).putInt(slot).putInt(rgba).put((byte) tb.length).put((byte) 0).put((byte) 0).put((byte) 0).put(tb)
            .array();
    }

    private static byte[] buildNameTagReq(long entityBits, int slot, boolean hidden) {
        return ByteBuffer.allocate(ClientVfxCodec.ENTITY_NAME_TAG_SET_HIDDEN_SYNC_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(entityBits).putInt(slot).put((byte) (hidden ? 1 : 0))
            .array();
    }

    private static byte[] buildInvisReq(int slot, boolean invisible, long... ids) {
        ByteBuffer bb = ByteBuffer.allocate(ClientVfxCodec.ENTITY_INVISIBLE_SYNC_HEADER_BYTES + ids.length * 8)
            .order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(slot).putInt(ids.length).put((byte) (invisible ? 1 : 0));
        for (int i = 0; i < 7; i++) bb.put((byte) 0);
        for (long id : ids) bb.putLong(id);
        return bb.array();
    }

    private static byte[] buildEntityTexReq(long entityBits, int slot, String tex) {
        byte[] tb = tex.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return ByteBuffer.allocate(ClientVfxCodec.ENTITY_TEXTURE_SET_SYNC_HDR_BYTES + tb.length)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(entityBits).putInt(slot).putShort((short) tb.length).putShort((short) 0).put(tb)
            .array();
    }

    private static byte[] buildEntityLayersReq(long entityBits, int slot, String[] tex, int[] rgba, boolean[] glow) {
        int total = ClientVfxCodec.ENTITY_LAYERS_SET_SYNC_HDR_BYTES;
        byte[][] tbs = new byte[tex.length][];
        for (int i = 0; i < tex.length; i++) {
            tbs[i] = tex[i].getBytes(java.nio.charset.StandardCharsets.UTF_8);
            total += ClientVfxCodec.ENTITY_LAYER_ENTRY_HDR_BYTES + tbs[i].length;
        }
        ByteBuffer bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(entityBits).putInt(slot).put((byte) tex.length).put((byte) 0).put((byte) 0).put((byte) 0);
        for (int i = 0; i < tex.length; i++) {
            bb.putInt(rgba[i]).put((byte) (glow[i] ? 1 : 0)).put((byte) 0).putShort((short) tbs[i].length).put(tbs[i]);
        }
        return bb.array();
    }

    private static void verifyEntityTexturesBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityTextures.class")) {
            check(in != null, "Mc264EntityTextures.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean volTex = cm.fields().stream().anyMatch(f ->
                "hasAnyTexture".equals(f.fieldName().stringValue()) && "Z".equals(f.fieldType().stringValue())
                    && (f.flags().flagsMask() & ClassFile.ACC_VOLATILE) != 0);
            boolean volLay = cm.fields().stream().anyMatch(f ->
                "hasAnyLayers".equals(f.fieldName().stringValue()) && "Z".equals(f.fieldType().stringValue())
                    && (f.flags().flagsMask() & ClassFile.ACC_VOLATILE) != 0);
            boolean badRef = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    String n = ce.asInternalName();
                    if (n.startsWith("java/lang/reflect/") || n.startsWith("org/lwjgl/opengl/")) {
                        badRef = true;
                    }
                }
            }
            check(volTex && volLay, "Mc264EntityTextures has volatile boolean fast-path flags");
            check(!badRef, "Mc264EntityTextures has zero reflection and zero OpenGL");
        } catch (Exception ex) {
            throw new AssertionError("verifyEntityTexturesBytecode failed", ex);
        }
    }
    private static void verifyEntityGlowBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityGlow.class")) {
            check(in != null, "Mc264EntityGlow.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean foundInvis = false;
            boolean foundInvisTo = false;
            boolean foundVolatileFlag = false;
            for (var fm : cm.fields()) {
                if ("hasAnyInvisibleOverride".equals(fm.fieldName().stringValue())
                    && "Z".equals(fm.fieldType().stringValue())) {
                    foundVolatileFlag = (fm.flags().flagsMask() & ClassFile.ACC_VOLATILE) != 0;
                }
            }
            for (MethodModel mm : cm.methods()) {
                int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
                if ((mm.flags().flagsMask() & pubStatic) != pubStatic) continue;
                String n = mm.methodName().stringValue();
                String d = mm.methodType().stringValue();
                if ("isEntityInvisibleForRender".equals(n) && "(Lnet/minecraft/world/entity/Entity;)Z".equals(d)) {
                    foundInvis = true;
                } else if ("isEntityInvisibleToForRender".equals(n)
                    && "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/player/Player;)Z".equals(d)) {
                    foundInvisTo = true;
                }
            }
            check(foundVolatileFlag, "Mc264EntityGlow.hasAnyInvisibleOverride is volatile boolean");
            check(foundInvis, "Mc264EntityGlow.isEntityInvisibleForRender public static descriptor");
            check(foundInvisTo, "Mc264EntityGlow.isEntityInvisibleToForRender public static descriptor");
            boolean usesReflect = false;
            boolean mutatesEntity = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    String cn = ce.asInternalName();
                    if (cn.startsWith("java/lang/reflect/") || cn.equals("java/lang/invoke/MethodHandles")) {
                        usesReflect = true;
                    }
                    if (cn.equals("net/minecraft/network/syncher/SynchedEntityData")) {
                        mutatesEntity = true;
                    }
                } else if (pe instanceof MethodRefEntry mr) {
                    String mn = mr.name().stringValue();
                    if ("setInvisible".equals(mn) || "setSharedFlag".equals(mn) || "startUsingItem".equals(mn) || "setLivingEntityFlag".equals(mn)) {
                        mutatesEntity = true;
                    }
                }
            }
            check(!usesReflect, "Mc264EntityGlow has zero reflection");
            check(!mutatesEntity, "Mc264EntityGlow never mutates Entity invisibility or SynchedEntityData");
            boolean foundNtFlag = cm.fields().stream().anyMatch(fm ->
                "hasAnyNameTagHidden".equals(fm.fieldName().stringValue())
                    && "Z".equals(fm.fieldType().stringValue())
                    && (fm.flags().flagsMask() & ClassFile.ACC_VOLATILE) != 0);
            boolean foundNtHook = cm.methods().stream().anyMatch(mm ->
                "onAfterExtractNameTags".equals(mm.methodName().stringValue())
                    && "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)V".equals(mm.methodType().stringValue())
                    && (mm.flags().flagsMask() & (ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC)) == (ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC));
            check(foundNtFlag, "Mc264EntityGlow.hasAnyNameTagHidden is volatile boolean");
            check(foundNtHook, "Mc264EntityGlow.onAfterExtractNameTags public static descriptor");
            try (InputStream eiIn = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
                check(eiIn != null, "Mc264EntityInspect.class present");
                ClassModel eiCm = ClassFile.of().parse(eiIn.readAllBytes());
                boolean refsGlow = false;
                for (var pe : eiCm.constantPool()) {
                    if (pe instanceof ClassEntry ce && "com/marrow/mc264/Mc264EntityGlow".equals(ce.asInternalName())) {
                        refsGlow = true;
                    }
                }
                check(!refsGlow, "Mc264EntityInspect (ENTITY_FLAG_NAME_TAG_HIDDEN) never references Mc264EntityGlow");
            }
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityGlow.class", ex);
        }
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code Entity.<clinit>}. */
    private static final class EntityInvisibleRuntimeChecks {
        private static final class StubItemFrame extends net.minecraft.world.entity.decoration.ItemFrame {
            int stubId;
            boolean stubInvis;
            StubItemFrame() { super(null, null); }
            @Override public int getId() { return stubId; }
            @Override public boolean isInvisible() { return stubInvis; }
            @Override public void setInvisible(boolean v) { throw new AssertionError("must not mutate ItemFrame"); }
        }

        private static final class StubArmorStand extends net.minecraft.world.entity.decoration.ArmorStand {
            int stubId;
            boolean stubInvis;
            net.minecraft.world.scores.PlayerTeam stubTeam;
            StubArmorStand() { super(null, null); }
            @Override public int getId() { return stubId; }
            @Override public boolean isInvisible() { return stubInvis; }
            @Override public net.minecraft.world.scores.PlayerTeam getTeam() { return stubTeam; }
            @Override public void setInvisible(boolean v) { throw new AssertionError("must not mutate ArmorStand"); }
        }

        static void run() {
            if (Mc264PillarOPr4Test.class.getClassLoader().getResource("com/mojang/authlib/GameProfile.class") == null) {
                return;
            }
            try {
                runChecked();
            } catch (Exception ex) {
                throw new AssertionError("EntityInvisibleRuntimeChecks failed", ex);
            }
        }

        private static void runChecked() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();

            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            var uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            // Define a minimal ServerPlayer subclass without referencing GameProfile at compile time.
            var cdStub = java.lang.constant.ClassDesc.of("com.marrow.mc264.Invis1363StubPlayer");
            var cdSuper = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
            var cdTeam = java.lang.constant.ClassDesc.of("net.minecraft.world.scores.PlayerTeam");
            var cdBool = java.lang.constant.ConstantDescs.CD_boolean;
            byte[] pBytes = ClassFile.of().build(cdStub, cb -> {
                cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
                cb.withSuperclass(cdSuper);
                cb.withField("spec", cdBool, ClassFile.ACC_PUBLIC);
                cb.withField("team", cdTeam, ClassFile.ACC_PUBLIC);
                cb.withMethodBody("isSpectator", java.lang.constant.MethodTypeDesc.of(cdBool),
                    ClassFile.ACC_PUBLIC, code -> code.aload(0).getfield(cdStub, "spec", cdBool).ireturn());
                cb.withMethodBody("getTeam", java.lang.constant.MethodTypeDesc.of(cdTeam),
                    ClassFile.ACC_PUBLIC, code -> code.aload(0).getfield(cdStub, "team", cdTeam).areturn());
            });
            Class<?> stubPlayerCls = java.lang.invoke.MethodHandles.lookup().defineClass(pBytes);
            var specField = stubPlayerCls.getField("spec");
            var teamField = stubPlayerCls.getField("team");

            var player = (net.minecraft.world.entity.player.Player) alloc.invoke(unsafe, stubPlayerCls);
            var frame = (StubItemFrame) alloc.invoke(unsafe, StubItemFrame.class);
            frame.stubId = 101;
            frame.stubInvis = false;
            var stand = (StubArmorStand) alloc.invoke(unsafe, StubArmorStand.class);
            stand.stubId = 202;
            stand.stubInvis = true;

            var sb = new net.minecraft.world.scores.Scoreboard();
            var teamA = sb.addPlayerTeam("alpha");
            var teamB = sb.addPlayerTeam("beta");
            teamA.setSeeFriendlyInvisibles(true);

            byte[] r = new byte[1];
            Mc264EntityGlow.reset();
            try {
                // Fast path (no overrides): mirrors entity.isInvisible() / isInvisibleTo(player).
                check(!Mc264EntityGlow.isEntityInvisibleForRender(frame), "rt: visible frame default");
                check(Mc264EntityGlow.isEntityInvisibleForRender(stand), "rt: invisible stand default");
                check(Mc264EntityGlow.isEntityInvisibleToForRender(stand, player), "rt: invisible stand to survival");

                // Force visible item frame invisible (frame wood hidden, entity flag untouched).
                byte[] fInvis = buildInvisReq(1, true, (1L << 32) | 101L);
                checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, fInvis, fInvis.length, r, 1), "rt: set frame invis");
                check(Mc264EntityGlow.isEntityInvisibleForRender(frame), "rt: frame forced invisible");
                check(!frame.isInvisible(), "rt: frame entity itself unchanged");
                // Non-overridden stand still reads vanilla.
                check(Mc264EntityGlow.isEntityInvisibleForRender(stand), "rt: stand unaffected");
                check(Mc264EntityGlow.isEntityInvisibleToForRender(stand, player), "rt: stand isInvisibleTo unaffected");

                // Force invisible item frame and armor stand visible.
                frame.stubInvis = true;
                byte[] bothVis = buildInvisReq(1, false, (1L << 32) | 101L, (1L << 32) | 202L);
                checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, bothVis, bothVis.length, r, 1), "rt: set both vis");
                check(!Mc264EntityGlow.isEntityInvisibleForRender(frame), "rt: invisible frame forced visible");
                check(frame.isInvisible(), "rt: frame entity stays invisible");
                check(!Mc264EntityGlow.isEntityInvisibleForRender(stand), "rt: invisible stand forced visible");
                check(!Mc264EntityGlow.isEntityInvisibleToForRender(stand, player), "rt: forced-visible stand visible to player");
                check(stand.isInvisible(), "rt: stand entity stays invisible");

                // Force visible armor stand invisible: check survival, null player, spectator, same-team friendly, and other team.
                stand.stubInvis = false;
                byte[] sInvis = buildInvisReq(1, true, (1L << 32) | 202L);
                checkEq(1, Mc264EntityGlow.syncSetEntityInvisibleOverridesUnchecked(null, sInvis, sInvis.length, r, 1), "rt: set stand invis");
                check(Mc264EntityGlow.isEntityInvisibleForRender(stand), "rt: stand forced invisible");
                check(Mc264EntityGlow.isEntityInvisibleToForRender(stand, player), "rt: forced-invis stand hidden from survival");
                check(Mc264EntityGlow.isEntityInvisibleToForRender(stand, null), "rt: forced-invis stand null-player safe");

                specField.setBoolean(player, true);
                check(!Mc264EntityGlow.isEntityInvisibleToForRender(stand, player), "rt: spectator sees forced-invis stand translucent");
                specField.setBoolean(player, false);

                stand.stubTeam = teamA;
                teamField.set(player, teamA);
                check(!Mc264EntityGlow.isEntityInvisibleToForRender(stand, player), "rt: same team canSeeFriendlyInvisibles=true");
                teamA.setSeeFriendlyInvisibles(false);
                check(Mc264EntityGlow.isEntityInvisibleToForRender(stand, player), "rt: same team canSeeFriendlyInvisibles=false");
                teamA.setSeeFriendlyInvisibles(true);
                teamField.set(player, teamB);
                check(Mc264EntityGlow.isEntityInvisibleToForRender(stand, player), "rt: different team stays invisible");
                check(!stand.isInvisible(), "rt: stand entity still false");

                // #1426: onAfterExtractNameTags clears both nameTag and scoreText, keeps distanceToCameraSq,
                // and is hide-only (never populates null tags).
                var rs = new net.minecraft.client.renderer.entity.state.EntityRenderState();
                rs.distanceToCameraSq = 25.0;
                rs.nameTag = net.minecraft.network.chat.Component.literal("Alex");
                rs.scoreText = net.minecraft.network.chat.Component.literal("20 HP");
                Mc264EntityGlow.onAfterExtractNameTags(stand, rs);
                check(rs.nameTag != null && rs.scoreText != null, "nt rt: unhidden keeps nameTag & scoreText");

                byte[] ntHide = buildNameTagReq((1L << 32) | 202L, 1, true);
                checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntHide, 16, r, 1), "nt rt: hide stand");
                Mc264EntityGlow.onAfterExtractNameTags(frame, rs);
                check(rs.nameTag != null && rs.scoreText != null, "nt rt: other entity untouched");
                Mc264EntityGlow.onAfterExtractNameTags(stand, rs);
                check(rs.nameTag == null && rs.scoreText == null, "nt rt: clears both nameTag and scoreText");
                check(rs.distanceToCameraSq == 25.0, "nt rt: preserves distanceToCameraSq");

                byte[] ntShow = buildNameTagReq((1L << 32) | 202L, 1, false);
                checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntShow, 16, r, 1), "nt rt: unhide stand");
                Mc264EntityGlow.onAfterExtractNameTags(stand, rs);
                check(rs.nameTag == null && rs.scoreText == null, "nt rt: hide-only never restores null tag");

                // #1646: suffix NEVER reveals a null or hidden nameTag; preserves base style and appends in ascending slot order.
                byte[] sfx3 = buildNameTagSuffixReq((1L << 32) | 202L, 3, 0x00FF_00FF, " [VIP]");
                byte[] sfx1 = buildNameTagSuffixReq((1L << 32) | 202L, 1, 0xFF55_55FF, " -2");
                checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffixUnchecked(null, sfx3, sfx3.length, r, 1), "nts rt: s3");
                checkEq(1, Mc264EntityGlow.syncEntityNameTagSetSuffixUnchecked(null, sfx1, sfx1.length, r, 1), "nts rt: s1");
                Mc264EntityGlow.onAfterExtractNameTags(stand, rs);
                check(rs.nameTag == null, "nts rt: never reveals null nameTag");

                var baseTag = net.minecraft.network.chat.Component.literal("Steve").withColor(0x55FFFF);
                rs.nameTag = baseTag;
                Mc264EntityGlow.onAfterExtractNameTags(stand, rs);
                check("Steve -2 [VIP]".equals(rs.nameTag.getString()), "nts rt: appended in ascending slot order: " + rs.nameTag.getString());
                check(rs.nameTag.getStyle().getColor() != null && rs.nameTag.getStyle().getColor().getValue() == 0x55FFFF, "nts rt: base team color preserved");
                check("Steve".equals(baseTag.getString()), "nts rt: original Component not mutated");
                check(rs.nameTag.getSiblings().get(0).getStyle().getColor().getValue() == 0xFF5555, "nts rt: s1 rgb 0xFF5555");
                check(rs.nameTag.getSiblings().get(1).getStyle().getColor().getValue() == 0x00FF00, "nts rt: s3 rgb 0x00FF00");

                // Hidden via entity_name_tag_set_hidden -> still null even with suffix!
                checkEq(1, Mc264EntityGlow.syncEntityNameTagSetHiddenUnchecked(null, ntHide, 16, r, 1), "nts rt: hide");
                rs.nameTag = baseTag;
                Mc264EntityGlow.onAfterExtractNameTags(stand, rs);
                check(rs.nameTag == null, "nts rt: hidden suppresses suffix");
            } finally {
                Mc264EntityGlow.reset();
            }
        }
    }


    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code Entity.<clinit>}. */
    private static final class EntityUseItemShowRuntimeChecks {
        private static final class StubUseStand extends net.minecraft.world.entity.decoration.ArmorStand
            implements LivingEntityUseItemAccess {
            boolean alive = true;
            boolean using;
            net.minecraft.world.InteractionHand usedHand = net.minecraft.world.InteractionHand.MAIN_HAND;
            net.minecraft.world.item.ItemStack mainStack = net.minecraft.world.item.ItemStack.EMPTY;
            net.minecraft.world.item.ItemStack offStack = net.minecraft.world.item.ItemStack.EMPTY;
            net.minecraft.world.item.ItemStack stubUseItem = net.minecraft.world.item.ItemStack.EMPTY;
            int stubUseRemaining;

            StubUseStand() { super(null, null); }
            @Override public boolean isAlive() { return !isRemoved() && alive; }
            @Override public boolean isUsingItem() { return using; }
            @Override public net.minecraft.world.InteractionHand getUsedItemHand() { return usedHand; }
            @Override public net.minecraft.world.item.ItemStack getUseItem() { return stubUseItem; }
            @Override public net.minecraft.world.item.ItemStack getItemInHand(net.minecraft.world.InteractionHand h) {
                return h == net.minecraft.world.InteractionHand.MAIN_HAND ? mainStack : offStack;
            }
            @Override public void startUsingItem(net.minecraft.world.InteractionHand h) {
                throw new AssertionError("must not call startUsingItem");
            }
            @Override public void marrow$setUseItem(net.minecraft.world.item.ItemStack stack) {
                this.stubUseItem = stack;
            }
            @Override public void marrow$setUseItemRemaining(int ticks) {
                this.stubUseRemaining = ticks;
            }
        }

        private static final class UnpatchedStand extends net.minecraft.world.entity.decoration.ArmorStand {
            UnpatchedStand() { super(null, null); }
            @Override public boolean isAlive() { return true; }
            @Override public boolean isUsingItem() { return true; }
        }

        static void run() {
            if (Mc264PillarOPr4Test.class.getClassLoader().getResource("com/mojang/authlib/GameProfile.class") == null) {
                return;
            }
            try {
                runChecked();
            } catch (Exception ex) {
                throw new AssertionError("EntityUseItemShowRuntimeChecks failed", ex);
            }
        }

        private static void runChecked() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var regs = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (var pending : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(regs)) {
                pending.apply();
            }
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            var uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            var shield = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHIELD);
            var empty = net.minecraft.world.item.ItemStack.EMPTY;
            var frame = (net.minecraft.world.entity.decoration.ItemFrame) alloc.invoke(unsafe, net.minecraft.world.entity.decoration.ItemFrame.class);
            var unpatched = (UnpatchedStand) alloc.invoke(unsafe, UnpatchedStand.class);
            var local = (StubUseStand) alloc.invoke(unsafe, StubUseStand.class);
            var target = (StubUseStand) alloc.invoke(unsafe, StubUseStand.class);
            target.alive = true;
            target.using = true;
            target.usedHand = net.minecraft.world.InteractionHand.OFF_HAND;
            target.mainStack = empty;
            target.offStack = shield;
            target.stubUseItem = empty;
            target.stubUseRemaining = 0;

            int shieldDur = shield.getUseDuration(target);
            check(shieldDur > 0, "useitem rt: shield duration > 0");

            check(!Mc264EntityGlow.tryShowEntityUseItem(frame, local, 0), "useitem rt: non-living false");
            check(!Mc264EntityGlow.tryShowEntityUseItem(unpatched, local, 0), "useitem rt: unpatched false");
            check(!Mc264EntityGlow.tryShowEntityUseItem(target, target, 1), "useitem rt: local player false");
            check(!Mc264EntityGlow.tryShowEntityUseItem(target, local, -1), "useitem rt: hand -1 false");
            check(!Mc264EntityGlow.tryShowEntityUseItem(target, local, 2), "useitem rt: hand 2 false");
            check(!Mc264EntityGlow.tryShowEntityUseItem(target, local, 0), "useitem rt: wrong hand false");

            target.using = false;
            check(!Mc264EntityGlow.tryShowEntityUseItem(target, local, 1), "useitem rt: !isUsingItem false");
            target.using = true;

            target.alive = false;
            check(!Mc264EntityGlow.tryShowEntityUseItem(target, local, 1), "useitem rt: dead false");
            target.alive = true;

            var remField = net.minecraft.world.entity.Entity.class.getDeclaredField("removalReason");
            remField.setAccessible(true);
            remField.set(target, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            check(!Mc264EntityGlow.tryShowEntityUseItem(target, local, 1), "useitem rt: removed false");
            remField.set(target, null);

            target.offStack = empty;
            check(!Mc264EntityGlow.tryShowEntityUseItem(target, local, 1), "useitem rt: empty held false");
            target.offStack = shield;

            check(Mc264EntityGlow.tryShowEntityUseItem(target, local, 1), "useitem rt: offhand updated");
            check(target.stubUseItem == shield, "useitem rt: useItem == shield");
            checkEq(shieldDur, target.stubUseRemaining, "useitem rt: useItemRemaining == duration");

            target.stubUseRemaining = 123;
            check(!Mc264EntityGlow.tryShowEntityUseItem(target, local, 1), "useitem rt: already set false");
            checkEq(123, target.stubUseRemaining, "useitem rt: remaining preserved");

            target.stubUseItem = empty;
            target.stubUseRemaining = 0;
            target.usedHand = net.minecraft.world.InteractionHand.MAIN_HAND;
            target.mainStack = shield;
            check(Mc264EntityGlow.tryShowEntityUseItem(target, local, 0), "useitem rt: mainhand updated");
            check(target.stubUseItem == shield, "useitem rt: mainhand useItem == shield");
            checkEq(shieldDur, target.stubUseRemaining, "useitem rt: mainhand remaining == duration");
        }
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers entity {@code <clinit>}. */
    private static final class EntityFuseRuntimeChecks {
        private static final class StubSulfurCube extends net.minecraft.world.entity.monster.cubemob.SulfurCube {
            boolean primed;
            int fuseVal;
            StubSulfurCube() { super(null, null); }
            @Override public boolean isPrimed() { return primed; }
            @Override public int getFuse() { return fuseVal; }
        }

        private static final class StubMinecartTnt extends net.minecraft.world.entity.vehicle.minecart.MinecartTNT {
            boolean primed;
            int fuseVal;
            StubMinecartTnt() { super(null, null); }
            @Override public boolean isPrimed() { return primed; }
            @Override public int getFuse() { return fuseVal; }
        }

        private static final class StubPrimedTnt extends net.minecraft.world.entity.item.PrimedTnt {
            int fuseVal;
            StubPrimedTnt() { super(null, null); }
            @Override public int getFuse() { return fuseVal; }
        }

        private static final class StubCreeper extends net.minecraft.world.entity.monster.Creeper {
            StubCreeper() { super(null, null); }
        }

        @SuppressWarnings("unchecked")
        private static <T> T alloc(Object unsafe, java.lang.reflect.Method allocM, Class<T> cls) throws ReflectiveOperationException {
            return (T) allocM.invoke(unsafe, cls);
        }

        static void run() {
            try {
                runInner();
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError("i1897: EntityFuseRuntimeChecks failed", ex);
            }
        }

        private static void runInner() throws ReflectiveOperationException {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            java.lang.reflect.Method allocM = uc.getMethod("allocateInstance", Class.class);
            java.lang.reflect.Field remField = net.minecraft.world.entity.Entity.class.getDeclaredField("removalReason");
            remField.setAccessible(true);
            byte[] out = new byte[4];

            // Real SulfurCube.isPrimed() / getFuse() via private fuse field + stub for negative clamp.
            net.minecraft.world.entity.monster.cubemob.SulfurCube realCube =
                alloc(unsafe, allocM, net.minecraft.world.entity.monster.cubemob.SulfurCube.class);
            java.lang.reflect.Field cubeFuse =
                net.minecraft.world.entity.monster.cubemob.SulfurCube.class.getDeclaredField("fuse");
            cubeFuse.setAccessible(true);
            cubeFuse.setInt(realCube, -1);
            check(!realCube.isPrimed(), "i1897: real SulfurCube -1 unprimed");
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(realCube, out), "i1897: cube unprimed len");
            checkEq(-1, PlayerOpsCodec.le32(out, 0), "i1897: cube unprimed -1");
            cubeFuse.setInt(realCube, 0);
            check(realCube.isPrimed(), "i1897: real SulfurCube 0 primed");
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(realCube, out), "i1897: cube 0 len");
            checkEq(0, PlayerOpsCodec.le32(out, 0), "i1897: cube 0");
            cubeFuse.setInt(realCube, 35);
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(realCube, out), "i1897: cube 35 len");
            checkEq(35, PlayerOpsCodec.le32(out, 0), "i1897: cube 35");

            StubSulfurCube stubCube = alloc(unsafe, allocM, StubSulfurCube.class);
            stubCube.primed = true;
            stubCube.fuseVal = -2;
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(stubCube, out), "i1897: cube neg clamp len");
            checkEq(0, PlayerOpsCodec.le32(out, 0), "i1897: cube neg clamped to 0");
            stubCube.fuseVal = 20;
            remField.set(stubCube, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(stubCube, out), "i1897: cube removed len");
            checkEq(-1, PlayerOpsCodec.le32(out, 0), "i1897: cube removed -1");

            // Real MinecartTNT.isPrimed() / getFuse() via private fuse field + stub for removed.
            net.minecraft.world.entity.vehicle.minecart.MinecartTNT realCart =
                alloc(unsafe, allocM, net.minecraft.world.entity.vehicle.minecart.MinecartTNT.class);
            java.lang.reflect.Field cartFuse =
                net.minecraft.world.entity.vehicle.minecart.MinecartTNT.class.getDeclaredField("fuse");
            cartFuse.setAccessible(true);
            cartFuse.setInt(realCart, -1);
            check(!realCart.isPrimed(), "i1897: real MinecartTNT -1 unprimed");
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(realCart, out), "i1897: cart unprimed len");
            checkEq(-1, PlayerOpsCodec.le32(out, 0), "i1897: cart unprimed -1");
            cartFuse.setInt(realCart, 0);
            check(realCart.isPrimed(), "i1897: real MinecartTNT 0 primed");
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(realCart, out), "i1897: cart 0 len");
            checkEq(0, PlayerOpsCodec.le32(out, 0), "i1897: cart 0");
            cartFuse.setInt(realCart, 80);
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(realCart, out), "i1897: cart 80 len");
            checkEq(80, PlayerOpsCodec.le32(out, 0), "i1897: cart 80");

            StubMinecartTnt stubCart = alloc(unsafe, allocM, StubMinecartTnt.class);
            stubCart.primed = true;
            stubCart.fuseVal = 40;
            remField.set(stubCart, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(stubCart, out), "i1897: cart removed len");
            checkEq(-1, PlayerOpsCodec.le32(out, 0), "i1897: cart removed -1");

            // PrimedTnt still works; Creeper remains excluded (-1).
            StubPrimedTnt tnt = alloc(unsafe, allocM, StubPrimedTnt.class);
            tnt.fuseVal = 60;
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(tnt, out), "i1897: tnt 60 len");
            checkEq(60, PlayerOpsCodec.le32(out, 0), "i1897: tnt 60");
            remField.set(tnt, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(tnt, out), "i1897: tnt removed len");
            checkEq(-1, PlayerOpsCodec.le32(out, 0), "i1897: tnt removed -1");

            StubCreeper creeper = alloc(unsafe, allocM, StubCreeper.class);
            checkEq(4, Mc264EntityInspect.encodeEntityFuse(creeper, out), "i1897: creeper len");
            checkEq(-1, PlayerOpsCodec.le32(out, 0), "i1897: creeper -1");
        }
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code Identifier.<clinit>}. */
    private static final class HeroGiftRuntimeChecks {
        static void run() {
            Mc264VillagerPoi.resetHeroGiftsForTest();
            try {
                ResourceKey<VillagerProfession> indKey = ResourceKey.create(
                    Registries.VILLAGER_PROFESSION, Identifier.parse("modern_industrialization:industrialist"));
                ResourceKey<VillagerProfession> otherKey = ResourceKey.create(
                    Registries.VILLAGER_PROFESSION, Identifier.parse("aa:engineer"));
                String giftStr = "modern_industrialization:gameplay/hero_of_the_village/industrialist_gift";
                ResourceKey<LootTable> expectedGift = ResourceKey.create(
                    Registries.LOOT_TABLE, Identifier.parse(giftStr));

                HostDiagRing diag = new HostDiagRing(32, 0L);
                check(!Mc264VillagerPoi.registerHeroGift(indKey, "modern_industrialization:industrialist", "mi:BadUpper", diag),
                    "reject uppercase gift ID");
                check(!Mc264VillagerPoi.registerHeroGift(indKey, "modern_industrialization:industrialist", "mi:bad space", diag),
                    "reject space in gift ID");
                checkEq(2, diag.snapshot().stream().filter(e -> "MVPR_GIFT".equals(e.code())).count(),
                    "MVPR_GIFT warnings for invalid Identifier chars");
                check(!Mc264VillagerPoi.hasCustomHeroGifts(), "no custom gifts registered after invalid IDs");

                check(Mc264VillagerPoi.registerHeroGift(indKey, "modern_industrialization:industrialist", giftStr, diag),
                    "register valid hero gift");
                check(Mc264VillagerPoi.hasCustomHeroGifts(), "hasCustomHeroGifts true");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.UNEMPLOYED_GIFT, false, indKey)
                        .equals(expectedGift),
                    "adult custom profession resolves registered gift");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.BABY_VILLAGER_GIFT, true, indKey)
                        == BuiltInLootTables.BABY_VILLAGER_GIFT,
                    "baby villager keeps BABY_VILLAGER_GIFT");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.UNEMPLOYED_GIFT, false, otherKey)
                        == BuiltInLootTables.UNEMPLOYED_GIFT,
                    "unregistered profession keeps UNEMPLOYED_GIFT");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.ARMORER_GIFT, false, VillagerProfession.ARMORER)
                        == BuiltInLootTables.ARMORER_GIFT,
                    "vanilla profession keeps ARMORER_GIFT");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.UNEMPLOYED_GIFT, false, null)
                        == BuiltInLootTables.UNEMPLOYED_GIFT,
                    "null profession key keeps orig");
                check(Mc264VillagerPoi.filterHeroGiftLootTable(BuiltInLootTables.UNEMPLOYED_GIFT, null)
                        == BuiltInLootTables.UNEMPLOYED_GIFT,
                    "null villager keeps orig when gifts active");
            } finally {
                Mc264VillagerPoi.resetHeroGiftsForTest();
            }
            check(!Mc264VillagerPoi.hasCustomHeroGifts(), "reset clears custom gifts");
        }
    }
}