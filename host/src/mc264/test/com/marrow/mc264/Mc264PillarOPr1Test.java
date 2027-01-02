package com.marrow.mc264;

import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerPolicyCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.MimicCodec;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Compile-classpath unit tests for Pillar O PR 1: {@code IMITATE_*} flags, {@code MBLX_*} flags,
 * {@code ED_FLAG_PISTON_IGNORE}, {@code MEXT}/{@code MBTN} parsing, {@link Mc264CollisionPolicy}
 * (tables, null-entity verdict, blast resistance, {@code MBS1} S2C round-trip, slot clear, reset),
 * and {@link Mc264MimicModels} batched per-position block tints.
 */
public final class Mc264PillarOPr1Test {
    private static int checks;

    private Mc264PillarOPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarOPr1Test] " + msg);
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + ": expected " + exp + " got " + got);
    }

    private static void testConstantsAndChannel() {
        checkEq(1 << 2, Mc264BlockExtras.IMITATE_SHAPE, "IMITATE_SHAPE");
        checkEq(1 << 3, Mc264BlockExtras.IMITATE_COLLISION_SHAPE, "IMITATE_COLLISION_SHAPE");
        checkEq(1 << 4, Mc264BlockExtras.IMITATE_EMPTY_OUTLINE, "IMITATE_EMPTY_OUTLINE");
        checkEq(1 << 5, Mc264BlockExtras.IMITATE_EXPLOSION_RESISTANCE, "IMITATE_EXPLOSION_RESISTANCE");
        checkEq(1 << 6, Mc264BlockExtras.IMITATE_REDSTONE, "IMITATE_REDSTONE");
        checkEq(1 << 7, Mc264BlockExtras.IMITATE_CLONE_GHOST_SUFFIX, "IMITATE_CLONE_GHOST_SUFFIX");
        checkEq(1 << 8, Mc264BlockExtras.IMITATE_LIGHT, "IMITATE_LIGHT");
        checkEq(1 << 9, Mc264BlockExtras.IMITATE_FRICTION, "IMITATE_FRICTION");
        checkEq(0x3FF, Mc264BlockExtras.IMITATE_FLAGS_MASK, "IMITATE_FLAGS_MASK");

        // Sanitization guards for IMITATE_FRICTION (non-finite, negative, zero, and out-of-range).
        check(Mc264BlockExtras.sanitizeFriction(0.98f, 0.6f) == 0.98f, "sanitizeFriction ice");
        check(Mc264BlockExtras.sanitizeFriction(0.989f, 0.6f) == 0.989f, "sanitizeFriction blue ice");
        check(Mc264BlockExtras.sanitizeFriction(1.0f, 0.6f) == 1.0f, "sanitizeFriction 1.0");
        check(Mc264BlockExtras.sanitizeFriction(1.5f, 0.6f) == 1.0f, "sanitizeFriction clamps > 1");
        check(Mc264BlockExtras.sanitizeFriction(0.0f, 0.6f) == 0.6f, "sanitizeFriction rejects 0");
        check(Mc264BlockExtras.sanitizeFriction(-0.5f, 0.6f) == 0.6f, "sanitizeFriction rejects negative");
        check(Mc264BlockExtras.sanitizeFriction(Float.NaN, 0.6f) == 0.6f, "sanitizeFriction rejects NaN");
        check(Mc264BlockExtras.sanitizeFriction(Float.POSITIVE_INFINITY, 0.6f) == 0.6f, "sanitizeFriction rejects +Inf");
        check(Mc264BlockExtras.sanitizeFriction(Float.NEGATIVE_INFINITY, 0.6f) == 0.6f, "sanitizeFriction rejects -Inf");
        check(Mc264BlockExtras.sanitizeMovementFactor(0.4f, 1.0f) == 0.4f, "sanitizeMovementFactor soul sand");
        check(Mc264BlockExtras.sanitizeMovementFactor(0.0f, 1.0f) == 0.0f, "sanitizeMovementFactor allows 0");
        check(Mc264BlockExtras.sanitizeMovementFactor(25.0f, 1.0f) == 16.0f, "sanitizeMovementFactor clamps > 16");
        check(Mc264BlockExtras.sanitizeMovementFactor(-0.1f, 1.0f) == 1.0f, "sanitizeMovementFactor rejects negative");
        check(Mc264BlockExtras.sanitizeMovementFactor(Float.NaN, 1.0f) == 1.0f, "sanitizeMovementFactor rejects NaN");
        check(Mc264BlockExtras.sanitizeMovementFactor(Float.POSITIVE_INFINITY, 1.0f) == 1.0f, "sanitizeMovementFactor rejects +Inf");
        check(!Mc264BlockExtras.hasAnyLightImitates(), "no light imitates initially");
        check(!Mc264BlockExtras.hasAnyFrictionImitates(), "no friction imitates initially");

        checkEq(1 << 19, McntDefs.MBLX_SKIP_SAME_NEIGHBOR, "MBLX_SKIP_SAME_NEIGHBOR");
        checkEq(1 << 20, McntDefs.MBLX_EMPTY_OCCLUSION, "MBLX_EMPTY_OCCLUSION");
        checkEq(1 << 21, McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, "MBLX_LIGHT_DAMPEN_WHEN_ACTIVE");
        checkEq(1 << 22, McntDefs.MBLX_FORCE_SOLID_ON, "MBLX_FORCE_SOLID_ON");
        checkEq(1 << 23, McntDefs.MBLX_NO_LOOT_TABLE, "MBLX_NO_LOOT_TABLE");
        checkEq(1 << 24, McntDefs.MBLX_LIGHT_FROM_PROP, "MBLX_LIGHT_FROM_PROP");
        checkEq(1 << 25, McntDefs.MBLX_SIGNAL_SOURCE_PROP, "MBLX_SIGNAL_SOURCE_PROP");
        checkEq(1 << 26, McntDefs.MBLX_NO_MOB_SPAWN, "MBLX_NO_MOB_SPAWN");
        checkEq(0xFFFF_FFFF, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK");

        checkEq(1 << 14, ServerEventCodec.ED_FLAG_PISTON_IGNORE, "ED_FLAG_PISTON_IGNORE");
        check(McntDefs.DEFAULT_CHANNELS.contains(HostCallCodec.CHANNEL_BLOCK_SYNC), "marrow:block_sync in DEFAULT_CHANNELS");
        check(HostCallCodec.isReservedChannel("marrow:block_sync"), "marrow:block_sync reserved");
        check(HostCallCodec.isReservedChannelHash(HostCallCodec.CHANNEL_BLOCK_SYNC_HASH), "marrow:block_sync hash reserved");
        check(!HostCallCodec.isReservedChannel("marrow:raw"), "marrow:raw not reserved by HostCallCodec");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_BLOCK_TINT_BATCH), "421 is client sync op");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_SET_COLLISION_POLICY), "130 is host call op");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_BLOCK_POLICY_CLEAR_SLOT), "133 is host call op");
    }

    private static void testMbtnParse() {
        int hdrEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbtnOff = (hdrEnd + 7) & ~7;
        int mbtnLen = 16 + 2 * McntExtDir.STRIDE_BLOCK_TINT;
        int mextOff = (mbtnOff + mbtnLen + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        long h = Xxh64.hash("mysticalagriculture:inferium_farmland");
        bb.putInt(mbtnOff, McntExtDir.MBTN_MAGIC);
        bb.putInt(mbtnOff + 4, 2);
        bb.putInt(mbtnOff + 8, McntExtDir.STRIDE_BLOCK_TINT);
        bb.putInt(mbtnOff + 12, McntExtDir.MBTN_VERSION);
        bb.putLong(mbtnOff + 16, h);
        bb.put(mbtnOff + 24, (byte) 0);
        bb.put(mbtnOff + 25, (byte) McntExtDir.BLOCK_TINT_CONSTANT);
        bb.putShort(mbtnOff + 26, (short) 0);
        bb.putInt(mbtnOff + 28, 0xFF748E00);
        bb.putLong(mbtnOff + 32, h);
        bb.put(mbtnOff + 40, (byte) 2);
        bb.put(mbtnOff + 41, (byte) McntExtDir.BLOCK_TINT_GRASS);
        bb.putShort(mbtnOff + 42, (short) 0);
        bb.putInt(mbtnOff + 44, 0);

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBTN_MAGIC);
        bb.putInt(mextOff + 20, mbtnOff);
        bb.putInt(mextOff + 24, mbtnLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MBTN_VERSION);
        bb.putShort(mextOff + 30, (short) 0);

        McntExtDir.Parsed p = McntExtDir.parse(raw);
        checkEq(2, p.blockTints().length, "MBTN count");
        checkEq(h, p.blockTints()[0].blockHash(), "MBTN[0] hash");
        checkEq(0xFF748E00, p.blockTints()[0].tintArgb(), "MBTN[0] argb");
        checkEq(2, p.blockTints()[1].tintIndex(), "MBTN[1] idx");
        checkEq(McntExtDir.BLOCK_TINT_GRASS, p.blockTints()[1].tintKind(), "MBTN[1] kind");

        // Non-zero argb on biome tint rejected.
        bb.putInt(mbtnOff + 44, 1);
        boolean rejected = false;
        try { McntExtDir.parse(raw); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "MBTN rejects non-zero argb on biome tint");

        // Duplicate (hash, tint_index) rejected.
        bb.putInt(mbtnOff + 44, 0);
        bb.put(mbtnOff + 40, (byte) 0);
        rejected = false;
        try { McntExtDir.parse(raw); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "MBTN rejects duplicate (hash, tint_index)");
    }

    private static void testCollisionPolicyAndMbs1() {
        Mc264CollisionPolicy.reset();
        try {
            Mc264CollisionPolicy.Rule[] rules = {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_HOSTILE, true, 0L, 0L),
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_PLAYER, false, 0L, 0L),
            };
            check(!Mc264CollisionPolicy.setPolicyServer(1, 0, 0, rules), "reject policyId=0");
            check(!Mc264CollisionPolicy.setPolicyServer(1, 1, 0x80, rules), "reject bad flags");
            check(Mc264CollisionPolicy.setPolicyServer(1, 7,
                HostCallCodec.COLL_POLICY_DEFAULT_SOLID | HostCallCodec.COLL_POLICY_INSET_CONTACT, rules), "set policy");
            Mc264CollisionPolicy.Policy pol = new Mc264CollisionPolicy.Policy(
                1, 7, HostCallCodec.COLL_POLICY_DEFAULT_SOLID | HostCallCodec.COLL_POLICY_INSET_CONTACT, rules);
            check(Mc264CollisionPolicy.evaluatePolicy(pol, null) == Mc264CollisionPolicy.Verdict.SOLID_INSET,
                "null entity default solid + inset");
            Mc264CollisionPolicy.Policy passPol = new Mc264CollisionPolicy.Policy(1, 8, 0, rules);
            check(Mc264CollisionPolicy.evaluatePolicy(passPol, null) == Mc264CollisionPolicy.Verdict.PASS,
                "null entity default pass");

            long p1 = Mc264CollisionPolicy.packPos(10, 64, -5);
            long p2 = Mc264CollisionPolicy.packPos(11, 64, -5);
            checkEq(0, Mc264CollisionPolicy.setBlockPoliciesServer(2, 0, 7, new long[] { p1 }).length,
                "slot 2 cannot bind slot 1's policy");
            checkEq(2, Mc264CollisionPolicy.setBlockPoliciesServer(1, 0, 7, new long[] { p1, p2 }).length,
                "bind 2 blocks");
            checkEq(0, Mc264CollisionPolicy.setBlockPoliciesServer(2, 0, 0, new long[] { p1 }).length,
                "slot 2 cannot clear slot 1's binding");
            checkEq(2, Mc264CollisionPolicy.serverBlockPolicyCount(), "2 server bindings");

            // Blast resistance + clamping + NO_ENTITY_DESTROY.
            check(!Mc264CollisionPolicy.setBlastResistanceServer(1, 0, 10, 64, -5, Float.NaN, 0), "reject NaN");
            check(!Mc264CollisionPolicy.setBlastResistanceServer(1, 0, 10, 64, -5, 100.0f, 0x2), "reject bad blast flag");
            check(Mc264CollisionPolicy.setBlastResistanceServer(1, 0, 10, 64, -5, 9_000_000.0f,
                HostCallCodec.BLAST_FLAG_NO_ENTITY_DESTROY), "set blast res");
            check(Mc264CollisionPolicy.lookupBlastResistance(0, p1) == HostCallCodec.BLAST_RESISTANCE_MAX, "clamped to bedrock");
            check(Mc264CollisionPolicy.isEntityDestroyBlocked(0, p1), "entity destroy blocked");
            check(!Mc264CollisionPolicy.isEntityDestroyBlocked(0, p2), "other pos not blocked");

            // MBS1 S2C round-trip into remote client maps (separate from server maps).
            byte[] polFrame = Mc264CollisionPolicy.encodePolicySet(1, 7, HostCallCodec.COLL_POLICY_INSET_CONTACT, rules);
            byte[] blkFrame = Mc264CollisionPolicy.encodeBlockPolicySet(1, 0, 7, new long[] { p1, p2 }, 0, 2);
            check(Mc264CollisionPolicy.onClientPayload(null, polFrame), "decode MBS1_POLICY_SET");
            check(Mc264CollisionPolicy.onClientPayload(null, blkFrame), "decode MBS1_BLOCK_POLICY_SET");
            checkEq(1, Mc264CollisionPolicy.remotePolicyCount(), "1 remote policy");
            checkEq(2, Mc264CollisionPolicy.remoteBlockPolicyCount(), "2 remote bindings");
            // Corrupt magic rejected.
            polFrame[0] ^= 1;
            check(!Mc264CollisionPolicy.onClientPayload(null, polFrame), "reject corrupt MBS1");
            // Remote clear-slot clears remote only.
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeClearSlot(1)), "decode MBS1_CLEAR_SLOT");
            checkEq(0, Mc264CollisionPolicy.remotePolicyCount(), "remote policy cleared");
            checkEq(0, Mc264CollisionPolicy.remoteBlockPolicyCount(), "remote bindings cleared");
            checkEq(2, Mc264CollisionPolicy.serverBlockPolicyCount(), "server bindings untouched by remote clear");

            // Server clearSlot cleans policies, bindings, and blast overrides for slot 1 only.
            check(Mc264CollisionPolicy.setBlastResistanceServer(2, 0, 11, 64, -5, 50.0f, 0), "slot 2 blast");
            Mc264CollisionPolicy.clearSlot(null, 1);
            checkEq(0, Mc264CollisionPolicy.serverPolicyCount(), "slot 1 policies cleared");
            checkEq(0, Mc264CollisionPolicy.serverBlockPolicyCount(), "slot 1 bindings cleared");
            check(!Mc264CollisionPolicy.isEntityDestroyBlocked(0, p1), "slot 1 blast cleared");
            checkEq(1, Mc264CollisionPolicy.blastOverrideCount(), "slot 2 blast kept");

            // Remote IMITATE_EMPTY_OUTLINE with stateId=0 round-trip.
            byte[] imFrame = new byte[10 + 28];
            HostCallCodec.putLe32(imFrame, 0, HostCallCodec.MBS1_MAGIC);
            imFrame[4] = (byte) HostCallCodec.MBS1_VERSION;
            imFrame[6] = (byte) HostCallCodec.MBS1_IMITATE_SET;
            imFrame[8] = 1;
            HostCallCodec.putLe32(imFrame, 10, 0);
            HostCallCodec.putLe64(imFrame, 14, p1);
            HostCallCodec.putLe32(imFrame, 22, 0);
            HostCallCodec.putLe32(imFrame, 26, 0);
            HostCallCodec.putLe32(imFrame, 30, Mc264BlockExtras.IMITATE_EMPTY_OUTLINE);
            HostCallCodec.putLe32(imFrame, 34, 3);
            check(Mc264CollisionPolicy.onClientPayload(null, imFrame), "decode MBS1_IMITATE_SET empty outline");
            checkEq(1, Mc264BlockExtras.remoteImitateCount(), "1 remote imitate");
            checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "empty outline is not large collision");
            check(!Mc264BlockExtras.hasAnyLargeImitates(), "no large imitates for empty outline");
            check(!Mc264BlockExtras.hasAnyLightImitates(), "no light imitates for empty outline");
            check(!Mc264BlockExtras.hasAnyFrictionImitates(), "no friction imitates for empty outline");
            // Unknown bit 10 is rejected fail-closed by both MBS1_IMITATE_SET and HC_SET_BLOCK_IMITATE.
            byte[] badFrame = encodeImitateFrame(0, p2, 0, 0.0f, Mc264BlockExtras.IMITATE_EMPTY_OUTLINE | (1 << 10), 3);
            check(Mc264CollisionPolicy.onClientPayload(null, badFrame), "MBS1 frame parses");
            checkEq(1, Mc264BlockExtras.remoteImitateCount(), "unknown flag bit ignored in remote MBS1_IMITATE_SET");
            byte[] badHc = new byte[32];
            HostCallCodec.putLe32(badHc, 16, 1);
            HostCallCodec.putLe32(badHc, 24, 1 << 10);
            byte[] badOut = new byte[1];
            checkEq(1, Mc264BlockExtras.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_IMITATE, badHc, 32, badOut, 1),
                "HC_SET_BLOCK_IMITATE returns 1-byte bool for unknown flag");
            checkEq(0, badOut[0], "HC_SET_BLOCK_IMITATE rejects bit 10");
            HostCallCodec.putLe32(badHc, 24, Mc264BlockExtras.IMITATE_LIGHT | (1 << 31));
            checkEq(1, Mc264BlockExtras.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_IMITATE, badHc, 32, badOut, 1),
                "HC_SET_BLOCK_IMITATE returns 1-byte bool for bit 31");
            checkEq(0, badOut[0], "HC_SET_BLOCK_IMITATE rejects bit 31");
            // IMITATE_LIGHT / IMITATE_FRICTION with stateId=0 clears (never inserts).
            check(Mc264CollisionPolicy.onClientPayload(null,
                encodeImitateFrame(0, p1, 0, 0.0f, Mc264BlockExtras.IMITATE_LIGHT, 3)), "remote light stateId=0 clears");
            checkEq(0, Mc264BlockExtras.remoteImitateCount(), "remote imitate cleared by stateId=0 with IMITATE_LIGHT");
            Mc264CollisionPolicy.resetRemoteClient();
            checkEq(0, Mc264BlockExtras.remoteImitateCount(), "remote imitate cleared on disconnect");
            checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large imitate count stays 0");
        } finally {
            Mc264BlockExtras.reset();
        }
    }

    private static void testIssue910TagMatchersAndBlockTypePolicy() {
        checkEq(9, HostCallCodec.COLL_MATCH_ENTITY_TAG, "COLL_MATCH_ENTITY_TAG");
        checkEq(10, HostCallCodec.COLL_MATCH_ITEM_TAG, "COLL_MATCH_ITEM_TAG");
        checkEq(11, HostCallCodec.COLL_MATCH_VEHICLE, "COLL_MATCH_VEHICLE");
        checkEq(12, HostCallCodec.COLL_MATCH_CONTROLLING_RIDER, "COLL_MATCH_CONTROLLING_RIDER");
        checkEq(12, HostCallCodec.COLL_MATCH_MAX, "COLL_MATCH_MAX");
        checkEq(4096, HostCallCodec.COLL_POLICY_MAX_BLOCK_TYPES_PER_SLOT, "COLL_POLICY_MAX_BLOCK_TYPES_PER_SLOT");
        checkEq(171, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, "HC_SET_BLOCK_TYPE_COLLISION_POLICY");
        checkEq(9, HostCallCodec.MBS1_BLOCK_TYPE_POLICY_SET, "MBS1_BLOCK_TYPE_POLICY_SET");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY), "171 is host call op");

        long entTag = Xxh64.hash("example:can_pass_leaves");
        long itemTag = Xxh64.hash("example:seeds");
        long leavesA = Xxh64.hash("example:oak_leaves");
        long leavesB = Xxh64.hash("example:birch_leaves");

        // decodeRules accepts COLL_MATCH_ENTITY_TAG (9), COLL_MATCH_ITEM_TAG (10) with keyHi == 0,
        // and COLL_MATCH_VEHICLE (11) with keyHi == 0 && keyLo == 0; rejects matchKind == 12.
        byte[] raw = new byte[HostCallCodec.COLL_RULE_BYTES * 2];
        raw[0] = (byte) HostCallCodec.COLL_MATCH_ENTITY_TAG;
        raw[1] = 0;
        HostCallCodec.putLe64(raw, 16, entTag);
        raw[24] = (byte) HostCallCodec.COLL_MATCH_ITEM_TAG;
        raw[25] = 0;
        HostCallCodec.putLe64(raw, 40, itemTag);
        Mc264CollisionPolicy.Rule[] dec = Mc264CollisionPolicy.decodeRules(raw, 0, 2);
        check(dec != null && dec.length == 2, "decode tag rules");
        checkEq(HostCallCodec.COLL_MATCH_ENTITY_TAG, dec[0].matchKind(), "dec[0] kind");
        checkEq(entTag, dec[0].keyLo(), "dec[0] keyLo");
        checkEq(HostCallCodec.COLL_MATCH_ITEM_TAG, dec[1].matchKind(), "dec[1] kind");
        checkEq(itemTag, dec[1].keyLo(), "dec[1] keyLo");

        HostCallCodec.putLe64(raw, 8, 1L);
        check(Mc264CollisionPolicy.decodeRules(raw, 0, 2) == null, "reject entity tag keyHi != 0");
        HostCallCodec.putLe64(raw, 8, 0L);
        HostCallCodec.putLe64(raw, 32, 1L);
        check(Mc264CollisionPolicy.decodeRules(raw, 0, 2) == null, "reject item tag keyHi != 0");
        HostCallCodec.putLe64(raw, 32, 0L);
        raw[0] = 13;
        check(Mc264CollisionPolicy.decodeRules(raw, 0, 2) == null, "reject matchKind 13");
        byte[] vehRaw = new byte[HostCallCodec.COLL_RULE_BYTES];
        vehRaw[0] = (byte) HostCallCodec.COLL_MATCH_VEHICLE;
        Mc264CollisionPolicy.Rule[] vehDec = Mc264CollisionPolicy.decodeRules(vehRaw, 0, 1);
        check(vehDec != null && vehDec.length == 1 && vehDec[0].matchKind() == HostCallCodec.COLL_MATCH_VEHICLE
            && !vehDec[0].solid(), "decode COLL_MATCH_VEHICLE");
        HostCallCodec.putLe64(vehRaw, 8, 1L);
        check(Mc264CollisionPolicy.decodeRules(vehRaw, 0, 1) == null, "reject COLL_MATCH_VEHICLE keyHi != 0");
        HostCallCodec.putLe64(vehRaw, 8, 0L);
        HostCallCodec.putLe64(vehRaw, 16, 1L);
        check(Mc264CollisionPolicy.decodeRules(vehRaw, 0, 1) == null, "reject COLL_MATCH_VEHICLE keyLo != 0");
        check(!Mc264CollisionPolicy.setPolicyServer(1, 55, 0, new Mc264CollisionPolicy.Rule[] {
            new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_VEHICLE, false, 0L, 1L)
        }), "setPolicyServer rejects COLL_MATCH_VEHICLE keyLo != 0");
        byte[] riderRaw = new byte[HostCallCodec.COLL_RULE_BYTES];
        riderRaw[0] = (byte) HostCallCodec.COLL_MATCH_CONTROLLING_RIDER;
        Mc264CollisionPolicy.Rule[] riderDec = Mc264CollisionPolicy.decodeRules(riderRaw, 0, 1);
        check(riderDec != null && riderDec.length == 1
            && riderDec[0].matchKind() == HostCallCodec.COLL_MATCH_CONTROLLING_RIDER
            && !riderDec[0].solid(), "decode COLL_MATCH_CONTROLLING_RIDER");
        HostCallCodec.putLe64(riderRaw, 8, 1L);
        check(Mc264CollisionPolicy.decodeRules(riderRaw, 0, 1) == null, "reject COLL_MATCH_CONTROLLING_RIDER keyHi != 0");
        HostCallCodec.putLe64(riderRaw, 8, 0L);
        HostCallCodec.putLe64(riderRaw, 16, 1L);
        check(Mc264CollisionPolicy.decodeRules(riderRaw, 0, 1) == null, "reject COLL_MATCH_CONTROLLING_RIDER keyLo != 0");
        check(!Mc264CollisionPolicy.setPolicyServer(1, 56, 0, new Mc264CollisionPolicy.Rule[] {
            new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_CONTROLLING_RIDER, false, 1L, 0L)
        }), "setPolicyServer rejects COLL_MATCH_CONTROLLING_RIDER keyHi != 0");
        check(Mc264CollisionPolicy.isVanillaAirHash(Xxh64.hash("minecraft:air")), "isVanillaAirHash air");
        check(Mc264CollisionPolicy.isVanillaAirHash(Xxh64.hash("minecraft:cave_air")), "isVanillaAirHash cave_air");
        check(Mc264CollisionPolicy.isVanillaAirHash(Xxh64.hash("minecraft:void_air")), "isVanillaAirHash void_air");
        check(!Mc264CollisionPolicy.isVanillaAirHash(Xxh64.hash("minecraft:oak_leaves")), "isVanillaAirHash oak_leaves false");
        check(!Mc264CollisionPolicy.onClientPayload(null,
            Mc264CollisionPolicy.encodeBlockTypePolicySet(1, Xxh64.hash("minecraft:air"), 1)),
            "remote MBS1 rejects minecraft:air");
        check(!Mc264CollisionPolicy.onClientPayload(null,
            Mc264CollisionPolicy.encodeBlockTypePolicySet(1, Xxh64.hash("minecraft:cave_air"), 1)),
            "remote MBS1 rejects minecraft:cave_air");
        check(!Mc264CollisionPolicy.onClientPayload(null,
            Mc264CollisionPolicy.encodeBlockTypePolicySet(1, Xxh64.hash("minecraft:void_air"), 1)),
            "remote MBS1 rejects minecraft:void_air");
        check(!Mc264CollisionPolicy.hasVanillaTypePolicies(), "no vanilla type policies initially");

        Mc264CollisionPolicy.reset();
        try {
            // Host-call validation without a live server.
            byte[] hcIn = new byte[16];
            byte[] hcOut = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 15, hcOut, 1),
                "HC 171 rejects short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 16, hcOut, 0),
                "HC 171 rejects small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 16, hcOut, 1),
                "HC 171 rejects zero blockHash");
            HostCallCodec.putLe32(hcIn, 0, -1);
            HostCallCodec.putLe64(hcIn, 4, leavesA);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 16, hcOut, 1),
                "HC 171 rejects neg slot");
            HostCallCodec.putLe32(hcIn, 0, 1);
            HostCallCodec.putLe32(hcIn, 12, 1);
            checkEq(1,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 16, hcOut, 1),
                "HC 171 replies 1B without server");
            checkEq(0, hcOut[0], "HC 171 returns false without server");

            // setPolicyServer rejects invalid tag rules and accepts valid ones without touching MC <clinit>.
            Mc264CollisionPolicy.Rule[] badTag = {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ENTITY_TAG, false, 7L, entTag),
            };
            check(!Mc264CollisionPolicy.setPolicyServer(1, 1, 0, badTag), "setPolicyServer rejects keyHi != 0");
            Mc264CollisionPolicy.Rule[] leafRules = {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ENTITY_TAG, false, 0L, entTag),
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ITEM_TAG, false, 0L, itemTag),
            };
            Mc264CollisionPolicy.Rule[] solidRules = {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, true, 0L, 0L),
            };
            check(Mc264CollisionPolicy.setPolicyServer(1, 1, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, leafRules), "set leaf policy");
            check(Mc264CollisionPolicy.setPolicyServer(1, 2, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, solidRules), "set solid policy");
            check(Mc264CollisionPolicy.setPolicyServer(2, 1, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, solidRules), "set slot 2 policy");

            check(!Mc264CollisionPolicy.hasAnyBlockPolicies(), "inactive before binding");
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(-1, leavesA, 1), "reject neg slot");
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(1, 0L, 1), "reject zero hash");
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(1, leavesA, 99), "reject unknown policy");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, leavesA, 0), "idempotent clear when unbound");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, leavesA, 1), "bind leavesA");
            check(Mc264CollisionPolicy.hasAnyBlockPolicies(), "active after block-type binding");
            checkEq(1, Mc264CollisionPolicy.serverBlockTypePolicyCount(), "1 block-type binding");

            // Cross-slot isolation: slot 2 cannot overwrite or clear slot 1's block-type binding.
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(2, leavesA, 1), "slot 2 cannot overwrite");
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(2, leavesA, 0), "slot 2 cannot clear");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(2, leavesB, 1), "slot 2 binds leavesB");

            // Per-position takes precedence over per-block-type default.
            long p1 = Mc264CollisionPolicy.packPos(3, 70, 3);
            long p2 = Mc264CollisionPolicy.packPos(4, 70, 3);
            Mc264CollisionPolicy.Policy lp = Mc264CollisionPolicy.lookupPolicy(false, true, 0, p1, leavesA);
            check(lp != null && lp.policyId() == 1, "fallback to block-type policy 1");
            checkEq(1, Mc264CollisionPolicy.setBlockPoliciesServer(1, 0, 2, new long[] { p1 }).length, "bind pos override");
            lp = Mc264CollisionPolicy.lookupPolicy(false, true, 0, p1, leavesA);
            check(lp != null && lp.policyId() == 2, "per-position policy 2 overrides block-type");
            lp = Mc264CollisionPolicy.lookupPolicy(false, true, 0, p2, leavesA);
            check(lp != null && lp.policyId() == 1, "other pos keeps block-type policy 1");
            check(Mc264CollisionPolicy.lookupPolicy(false, false, 0, 0L, 0L) == null, "zero hash returns null");

            // Deleting policy 1 clears its block-type binding without touching policy 2 or slot 2.
            check(Mc264CollisionPolicy.setPolicyServer(1, 1, 0, new Mc264CollisionPolicy.Rule[0]), "delete policy 1");
            check(Mc264CollisionPolicy.lookupPolicy(false, true, 0, p2, leavesA) == null, "leavesA cleared on policy delete");
            checkEq(1, Mc264CollisionPolicy.serverBlockTypePolicyCount(), "slot 2 leavesB kept");

            // Per-slot cap (4096), replace at cap, other slot independent, clearSlot releases cap.
            check(Mc264CollisionPolicy.setPolicyServer(3, 1, 0, solidRules), "slot 3 policy 1");
            check(Mc264CollisionPolicy.setPolicyServer(3, 2, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, solidRules), "slot 3 policy 2");
            for (int i = 0; i < HostCallCodec.COLL_POLICY_MAX_BLOCK_TYPES_PER_SLOT; i++) {
                boolean ok = Mc264CollisionPolicy.setBlockTypePolicyServer(3, 1_000_000L + i, 1);
                if (!ok) check(false, "slot 3 bind " + i + " failed before cap");
            }
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(3, 2_000_000L, 1), "slot 3 blocked at 4096 cap");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(3, 1_000_000L, 2), "slot 3 replace at cap succeeds");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(2, 2_000_000L, 1), "slot 2 unaffected by slot 3 cap");
            // Deleting policy 2 frees 1 slot entry for slot 3.
            check(Mc264CollisionPolicy.setPolicyServer(3, 2, 0, new Mc264CollisionPolicy.Rule[0]), "slot 3 delete policy 2");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(3, 2_000_001L, 1), "slot 3 rebinds after delete freed cap");
            Mc264CollisionPolicy.clearSlot(null, 3);
            checkEq(2, Mc264CollisionPolicy.serverBlockTypePolicyCount(), "slot 3 cleared, slot 2's 2 kept");
            Mc264CollisionPolicy.clearSlot(null, 1);
            Mc264CollisionPolicy.clearSlot(null, 2);
            checkEq(0, Mc264CollisionPolicy.serverBlockTypePolicyCount(), "all server type bindings cleared");
            check(!Mc264CollisionPolicy.hasAnyBlockPolicies(), "inactive after all cleared");

            // MBS1_BLOCK_TYPE_POLICY_SET round-trip + validation + remote cleanup.
            byte[] pol1 = Mc264CollisionPolicy.encodePolicySet(1, 1, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, leafRules);
            byte[] pol2 = Mc264CollisionPolicy.encodePolicySet(1, 2, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, solidRules);
            byte[] bt1 = Mc264CollisionPolicy.encodeBlockTypePolicySet(1, leavesA, 1);
            checkEq(24, bt1.length, "MBS1_BLOCK_TYPE_POLICY_SET is 24 bytes");
            check(!Mc264CollisionPolicy.onClientPayload(null, java.util.Arrays.copyOf(bt1, 23)), "reject truncated bt frame");
            check(!Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(-1, leavesA, 1)), "reject neg slot bt frame");
            check(!Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(1, 0L, 1)), "reject zero hash bt frame");
            check(Mc264CollisionPolicy.onClientPayload(null, pol1), "remote policy 1 with tag rules");
            check(Mc264CollisionPolicy.onClientPayload(null, pol2), "remote policy 2");
            check(Mc264CollisionPolicy.onClientPayload(null, bt1), "apply MBS1_BLOCK_TYPE_POLICY_SET");
            check(Mc264CollisionPolicy.hasAnyBlockPolicies(), "active on remote block-type binding");
            checkEq(1, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "1 remote type binding");
            // Remote per-position overrides remote block-type.
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockPolicySet(1, 0, 2, new long[] { p1 }, 0, 1)), "remote pos override");
            checkEq(2, Mc264CollisionPolicy.lookupPolicy(true, true, 0, p1, leavesA).policyId(), "remote pos precedence");
            checkEq(1, Mc264CollisionPolicy.lookupPolicy(true, true, 0, p2, leavesA).policyId(), "remote type fallback");
            // Wrong slot clear is ignored; owning slot clear removes it.
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(2, leavesA, 0)), "remote wrong-slot clear frame ok");
            checkEq(1, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote wrong-slot clear ignored");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(1, leavesA, 0)), "remote owner clear");
            checkEq(0, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote type binding cleared");
            // Empty-rules MBS1_POLICY_SET clears remote type binding too.
            check(Mc264CollisionPolicy.onClientPayload(null, bt1), "re-apply remote bt1");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodePolicySet(1, 1, 0, new Mc264CollisionPolicy.Rule[0])), "remote delete policy 1");
            checkEq(0, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote policy delete clears type binding");
            // MBS1_CLEAR_SLOT and MBS1_RESET_ALL clear remote type bindings.
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(1, leavesA, 2)), "re-apply slot 1");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(2, leavesB, 1)), "apply slot 2");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeClearSlot(1)), "remote clear slot 1");
            checkEq(1, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote slot 2 kept");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeResetAll()), "remote reset all");
            checkEq(0, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote reset clears all");
            check(!Mc264CollisionPolicy.hasAnyBlockPolicies(), "inactive after remote reset");
        } finally {
            Mc264BlockExtras.reset();
        }
    }

    private static void testBlockTintBatch() {
        Mc264MimicModels.reset();
        try {
            checkEq(0xFF96FFC8, Mc264MimicModels.rgbaToArgb(0x96FFC8FF), "rgbaToArgb opaque");
            checkEq(0x40FFFFFF, Mc264MimicModels.rgbaToArgb(0xFFFFFF40), "rgbaToArgb 0.25 alpha");
            checkEq(0xFF96FFC8, Mc264MimicModels.multiplyArgb(0xFFFFFFFF, 0xFF96FFC8), "multiplyArgb white identity");
            checkEq(0x40804020, Mc264MimicModels.multiplyArgb(0xFFFFFFFF, 0x40804020), "multiplyArgb alpha");

            byte[] req = new byte[16 + 2 * 12];
            HostCallCodec.putLe32(req, 0, 5); // slot
            HostCallCodec.putLe32(req, 4, 0); // dim
            HostCallCodec.putLe32(req, 8, 0x96FFC8FF); // tint_rgba
            HostCallCodec.putLe32(req, 12, 2); // count
            HostCallCodec.putLe32(req, 16, 1); HostCallCodec.putLe32(req, 20, 64); HostCallCodec.putLe32(req, 24, 2);
            HostCallCodec.putLe32(req, 28, 3); HostCallCodec.putLe32(req, 32, 64); HostCallCodec.putLe32(req, 36, 4);
            byte[] out = new byte[4];
            checkEq(4, Mc264MimicModels.syncSetBlockTintBatch(null, req, req.length, out, out.length), "tint batch rc");
            checkEq(2, HostCallCodec.getLe32(out, 0), "tint batch applied");
            checkEq(2, Mc264MimicModels.totalTintCount(), "totalTintCount=2");
            check(Mc264MimicModels.hasAnyTints(), "hasAnyTints");

            // Slot 6 cannot clear slot 5's tint.
            byte[] clr = new byte[16 + 12];
            HostCallCodec.putLe32(clr, 0, 6);
            HostCallCodec.putLe32(clr, 4, 0);
            HostCallCodec.putLe32(clr, 8, 0);
            HostCallCodec.putLe32(clr, 12, 1);
            HostCallCodec.putLe32(clr, 16, 1); HostCallCodec.putLe32(clr, 20, 64); HostCallCodec.putLe32(clr, 24, 2);
            checkEq(4, Mc264MimicModels.syncSetBlockTintBatch(null, clr, clr.length, out, out.length), "other slot clear rc");
            checkEq(0, HostCallCodec.getLe32(out, 0), "other slot clear 0");

            // #839: MRHI_RES_BLOCK_MIMIC_CLEAR must not wipe synchronous block tints.
            ByteBuffer mimicClr = ByteBuffer.allocate(MimicCodec.BLOCK_MIMIC_CLEAR_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            mimicClr.putInt(0, MimicCodec.MRHI_RES_BLOCK_MIMIC_CLEAR);
            mimicClr.putInt(4, 5);
            check(Mc264MimicModels.applyResourcePacket(mimicClr, null, null), "mimic clear slot 5 ok");
            checkEq(2, Mc264MimicModels.totalTintCount(), "mimic clear slot 5 keeps tints");
            mimicClr.putInt(4, MimicCodec.ALL_SLOTS);
            check(Mc264MimicModels.applyResourcePacket(mimicClr, null, null), "mimic clear ALL_SLOTS ok");
            checkEq(2, Mc264MimicModels.totalTintCount(), "mimic clear ALL_SLOTS keeps tints");

            // clearTintsBySlot(5) removes both.
            checkEq(2, Mc264MimicModels.clearTintsBySlot(5), "clearTintsBySlot(5)");
            checkEq(0, Mc264MimicModels.totalTintCount(), "totalTintCount=0");
            check(!Mc264MimicModels.hasAnyTints(), "!hasAnyTints");

            // SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT still clears slot 5 tints on disable/quarantine/unload.
            checkEq(4, Mc264MimicModels.syncSetBlockTintBatch(null, req, req.length, out, out.length), "tint batch re-add rc");
            byte[] slotReq = new byte[4];
            HostCallCodec.putLe32(slotReq, 0, 5);
            byte[] slotOut = new byte[1];
            checkEq(1, Mc264ClientParticles.handleSyncCall(
                null, ClientVfxCodec.SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT, slotReq, slotReq.length, slotOut, slotOut.length),
                "SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT rc");
            checkEq(0, Mc264MimicModels.totalTintCount(), "totalTintCount=0 after client VFX clear");
            check(!Mc264MimicModels.hasAnyTints(), "!hasAnyTints after client VFX clear");
        } finally {
            Mc264MimicModels.reset();
        }
    }

    private static byte[] encodeMoveCheckHc(int ownerSlot, int playerId, int enabledByte, String modId) {
        byte[] mid = modId == null ? new byte[0] : modId.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] buf = new byte[com.marrow.hostcore.ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_HC_HDR_BYTES + mid.length];
        HostCallCodec.putLe32(buf, 0, ownerSlot);
        HostCallCodec.putLe32(buf, 4, playerId);
        buf[8] = (byte) enabledByte;
        buf[9] = (byte) mid.length;
        System.arraycopy(mid, 0, buf, 10, mid.length);
        return buf;
    }

    private static void testIssue1636MapOffMapMarkerUnit() {
        Mc264ServerPolicy.reset();
        try {
            int op = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SET_MAP_OFF_MAP_MARKER;
            byte[] req = new byte[5];
            byte[] out = new byte[1];
            HostCallCodec.putLe32(req, 0, 1);
            req[4] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, op, null, 5, out, 1), "i1636: null in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, op, req, 4, out, 1), "i1636: short in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, op, new byte[6], 6, out, 1), "i1636: long in");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, op, req, 5, out, 0), "i1636: small out");
            req[4] = 2;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, op, req, 5, out, 1), "i1636: keep=2 rejected");
            req[4] = 1;
            HostCallCodec.putLe32(req, 0, -1);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, op, req, 5, out, 1), "i1636: neg slot");
            HostCallCodec.putLe32(req, 0, 1024);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, op, req, 5, out, 1), "i1636: slot>=1024");
            HostCallCodec.putLe32(req, 0, 1);
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, op, req, 5, out, 1), "i1636: null ad returns 1");
            checkEq(0, out[0], "i1636: null ad ok=0");

            check(!Mc264ServerPolicy.hasAnyMapOffMapMarker(), "i1636: initially false");
            check(Mc264ServerPolicy.mapPlayerIsInside(63.0f, -63.0f, null), "i1636: inside boundary");
            check(!Mc264ServerPolicy.mapPlayerIsInside(63.5f, 0.0f, null), "i1636: outside boundary");
            check(!Mc264ServerPolicy.mapPlayerIsInside(Float.NaN, 0.0f, null), "i1636: NaN is outside");

            check(Mc264ServerPolicy.setMapOffMapMarker(0, true), "i1636: set 0");
            check(Mc264ServerPolicy.setMapOffMapMarker(63, true), "i1636: set 63");
            check(Mc264ServerPolicy.setMapOffMapMarker(64, true), "i1636: set 64");
            check(Mc264ServerPolicy.setMapOffMapMarker(1023, true), "i1636: set 1023");
            check(Mc264ServerPolicy.hasAnyMapOffMapMarker(), "i1636: active");
            check(!Mc264ServerPolicy.mapPlayerIsInside(500.0f, 0.0f, null), "i1636: null level ignored");

            check(Mc264ServerPolicy.setMapOffMapMarker(0, false), "i1636: clear 0");
            check(Mc264ServerPolicy.hasAnyMapOffMapMarker(), "i1636: still active after 0");
            Mc264ServerPolicy.clearSlot(63);
            Mc264ServerPolicy.clearSlot(64);
            check(Mc264ServerPolicy.hasAnyMapOffMapMarker(), "i1636: still active (1023)");
            Mc264ServerPolicy.clearSlot(1023);
            check(!Mc264ServerPolicy.hasAnyMapOffMapMarker(), "i1636: inactive after all cleared");

            check(Mc264ServerPolicy.setMapOffMapMarker(512, true), "i1636: set 512");
            Mc264ServerPolicy.reset();
            check(!Mc264ServerPolicy.hasAnyMapOffMapMarker(), "i1636: inactive after reset");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1640MapCreateImageUnit() {
        Mc264ServerPolicy.reset();
        try {
            int op = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_MAP_CREATE_IMAGE;
            byte[] req = new byte[16388];
            byte[] out = new byte[4];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, op, null, 16388, out, 4), "i1640: null in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, op, req, 16387, out, 4), "i1640: short in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, op, new byte[16389], 16389, out, 4), "i1640: long in");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, op, req, 16388, out, 3), "i1640: small out");
            checkEq(4, Mc264ServerPolicy.handleSyncCall(null, op, req, 16388, out, 4), "i1640: null ad returns 4");
            checkEq(-1, HostCallCodec.getLe32(out, 0), "i1640: null ad id=-1");

            // Per-tick quota: 64 allowed per tick, 65th denied, next tick resets, reset() clears.
            for (int i = 0; i < 64; i++) {
                check(Mc264ServerPolicy.tryConsumeMapCreateQuota(100), "i1640: quota " + i);
            }
            check(!Mc264ServerPolicy.tryConsumeMapCreateQuota(100), "i1640: 65th denied on tick 100");
            check(Mc264ServerPolicy.tryConsumeMapCreateQuota(101), "i1640: tick 101 resets quota");
            Mc264ServerPolicy.reset();
            for (int i = 0; i < 64; i++) {
                check(Mc264ServerPolicy.tryConsumeMapCreateQuota(101), "i1640: quota after reset " + i);
            }
            check(!Mc264ServerPolicy.tryConsumeMapCreateQuota(101), "i1640: 65th denied after reset");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1654MapScanForAndDimFlagsUnit() {
        Mc264ServerPolicy.reset();
        try {
            int opFor = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN_FOR;
            int opDim = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DIMENSION_FLAGS;
            byte[] req = new byte[12];
            byte[] out1 = new byte[1];
            byte[] out4 = new byte[4];
            HostCallCodec.putLe32(req, 0, 0);
            HostCallCodec.putLe32(req, 4, -1);
            HostCallCodec.putLe32(req, 8, 40);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opFor, req, 12, out1, 1), "i1654: neg mapId rejected");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opFor, req, 11, out1, 1), "i1654: short req");
            HostCallCodec.putLe32(req, 4, 7);
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opFor, req, 12, out1, 0), "i1654: small out");
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opFor, req, 12, out1, 1), "i1654: null ad rc=1");
            checkEq(0, out1[0], "i1654: null ad ok=0");

            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDim, new byte[3], 3, out4, 4), "i1654: dim short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opDim, new byte[4], 4, out4, 3), "i1654: dim small out");
            checkEq(4, Mc264ServerPolicy.handleSyncCall(null, opDim, new byte[4], 4, out4, 4), "i1654: dim null ad rc=4");
            checkEq(0, HostCallCodec.getLe32(out4, 0), "i1654: dim null ad -> 0");

            int opDay = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DIMENSION_IS_DAY;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDay, new byte[3], 3, out1, 1), "i4001: short req");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDay, new byte[5], 5, out1, 1), "i4001: long req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opDay, new byte[4], 4, out1, 0), "i4001: small out");
            out1[0] = 9;
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opDay, new byte[4], 4, out1, 1), "i4001: null ad rc=1");
            checkEq(0, out1[0], "i4001: null ad -> None (0)");

            int opDrop = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DROP_CONTAINER_STACK;
            byte[] out12 = new byte[12];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDrop, new byte[39], 39, out12, 12), "i4002: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opDrop, new byte[40], 40, out12, 11), "i4002: small out");
            checkEq(12, Mc264ServerPolicy.handleSyncCall(null, opDrop, new byte[40], 40, out12, 12), "i4002: null ad rc=12");
            checkEq(com.marrow.hostcore.ServerPolicyCodec.DROP_ERR_DENIED, HostCallCodec.getLe32(out12, 0), "i4002: null ad denied");
            checkEq(0L, HostCallCodec.getLe64(out12, 4), "i4002: null ad accepted=0");

            int opCmdOk = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_COMMAND_SEND_SUCCESS;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opCmdOk, new byte[1], 1, out1, 1), "i4004: empty json");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opCmdOk, new byte[] { 2, '{' }, 2, out1, 1), "i4004: bad flag");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opCmdOk, new byte[16386], 16386, out1, 1), "i4004: oversize");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opCmdOk, new byte[] { 0, '{' }, 2, out1, 0), "i4004: small out");
            out1[0] = 9;
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opCmdOk, new byte[] { 0, '{' }, 2, out1, 1), "i4004: null ad rc=1");
            checkEq(0, out1[0], "i4004: null ad -> false");
            check(!Mc264Brigadier.pushExecSource(null) && Mc264Brigadier.currentExecSource() == null, "i4004: null source ignored");

            // #4022: SYNC_OP_SCHEDULE_BLOCK_TICK framing, delay bounds, null adapter, and tick overrides.
            int opSbt = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SCHEDULE_BLOCK_TICK;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opSbt, new byte[19], 19, out1, 1), "i4022: short req");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opSbt, new byte[21], 21, out1, 1), "i4022: long req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opSbt, new byte[20], 20, out1, 0), "i4022: small out");
            byte[] sbtReq = new byte[20];
            HostCallCodec.putLe32(sbtReq, 16, 20);
            out1[0] = 9;
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opSbt, sbtReq, 20, out1, 1), "i4022: null ad rc=1");
            checkEq(0, out1[0], "i4022: null ad -> false");
            check(!Mc264ServerPolicy.isValidScheduleBlockTickDelay(0), "i4022: delay 0 invalid");
            check(!Mc264ServerPolicy.isValidScheduleBlockTickDelay(-1), "i4022: delay u32::MAX invalid");
            check(Mc264ServerPolicy.isValidScheduleBlockTickDelay(1), "i4022: delay 1 valid");
            check(Mc264ServerPolicy.isValidScheduleBlockTickDelay(com.marrow.hostcore.ServerPolicyCodec.SCHEDULE_BLOCK_TICK_MAX_DELAY),
                "i4022: max delay valid");
            check(!Mc264ServerPolicy.isValidScheduleBlockTickDelay(com.marrow.hostcore.ServerPolicyCodec.SCHEDULE_BLOCK_TICK_MAX_DELAY + 1),
                "i4022: max+1 delay invalid");
            check(!Mc264ServerPolicy.isSchedulableModBlock(null), "i4022: null block not schedulable");
            if (hasBootstrapRuntimeDeps()) {
                try {
                    var mbTick = MarrowBlock.class.getDeclaredMethod(
                        "tick",
                        net.minecraft.world.level.block.state.BlockState.class,
                        net.minecraft.server.level.ServerLevel.class,
                        net.minecraft.core.BlockPos.class,
                        net.minecraft.util.RandomSource.class);
                    var mlbTick = Mc264Fluids.MarrowLiquidBlock.class.getDeclaredMethod(
                        "tick",
                        net.minecraft.world.level.block.state.BlockState.class,
                        net.minecraft.server.level.ServerLevel.class,
                        net.minecraft.core.BlockPos.class,
                        net.minecraft.util.RandomSource.class);
                    check(mbTick != null && mlbTick != null, "i4022: MarrowBlock and MarrowLiquidBlock override tick");
                } catch (NoSuchMethodException ex) {
                    check(false, "i4022: missing tick override: " + ex);
                }
            }

            // #4023: SYNC_OP_MAP_INFO framing, null adapter, negative id, and pure encoder.
            int opMi = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_MAP_INFO;
            byte[] out16 = new byte[16];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opMi, new byte[3], 3, out16, 16), "i4023: short req");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opMi, new byte[5], 5, out16, 16), "i4023: long req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opMi, new byte[4], 4, out16, 15), "i4023: small out");
            out16[0] = 9;
            checkEq(16, Mc264ServerPolicy.handleSyncCall(null, opMi, new byte[4], 4, out16, 16), "i4023: null ad rc=16");
            checkEq(0, out16[0], "i4023: null ad -> None");
            byte[] negMi = new byte[4];
            HostCallCodec.putLe32(negMi, 0, -1);
            checkEq(16, Mc264ServerPolicy.handleSyncCall(null, opMi, negMi, 4, out16, 16), "i4023: neg id rc=16");
            checkEq(0, out16[0], "i4023: neg id -> None");
            checkEq(16, Mc264ServerPolicy.encodeMapInfo(out16, -128, 512, -1, 3, true), "i4023: encode len");
            check(out16[0] == 1 && out16[1] == 3 && out16[2] == 1 && out16[3] == 0
                && HostCallCodec.getLe32(out16, 4) == -128
                && HostCallCodec.getLe32(out16, 8) == 512
                && HostCallCodec.getLe32(out16, 12) == -1, "i4023: encode fields");
            checkEq(16, Mc264ServerPolicy.encodeMapInfo(out16, 0, 0, 0, 5, false), "i4023: scale>4 len");
            checkEq(0, out16[0], "i4023: scale>4 -> None");

            // #4028: SYNC_OP_PLAYER_RECIPE_CRAFTED framing, count bounds, and null adapter.
            int opRc = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_PLAYER_RECIPE_CRAFTED;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opRc, new byte[15], 15, out1, 1), "i4028: short req");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opRc, new byte[529], 529, out1, 1), "i4028: oversize req");
            byte[] rcBadCnt = new byte[16];
            HostCallCodec.putLe32(rcBadCnt, 0, 7);
            HostCallCodec.putLe32(rcBadCnt, 4, 1);
            HostCallCodec.putLe64(rcBadCnt, 8, 0x1234L);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opRc, rcBadCnt, 16, out1, 1), "i4028: mismatched count");
            byte[] rcOk = new byte[24];
            HostCallCodec.putLe32(rcOk, 0, 7);
            HostCallCodec.putLe32(rcOk, 4, 1);
            HostCallCodec.putLe64(rcOk, 8, 0x1234L);
            HostCallCodec.putLe64(rcOk, 16, 0x5678L);
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opRc, rcOk, 24, out1, 0), "i4028: small out");
            out1[0] = 9;
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opRc, rcOk, 24, out1, 1), "i4028: null ad rc=1");
            checkEq(0, out1[0], "i4028: null ad -> false");

            // #4030: SYNC_OP_POI_FIND framing, null adapter, and pure nearest-first encoder.
            int opPoi = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_POI_FIND;
            byte[] poiOut = new byte[64];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opPoi, new byte[31], 31, poiOut, 64), "i4030: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opPoi, new byte[32], 32, poiOut, 3), "i4030: small out");
            byte[] poiReq = new byte[32];
            HostCallCodec.putLe32(poiReq, 16, 32);
            HostCallCodec.putLe32(poiReq, 20, 8);
            HostCallCodec.putLe64(poiReq, 24, 0x1111L);
            checkEq(4, Mc264ServerPolicy.handleSyncCall(null, opPoi, poiReq, 32, poiOut, 64), "i4030: null ad rc=4");
            checkEq(0, HostCallCodec.getLe32(poiOut, 0), "i4030: null ad count=0");
            var poiHits = new java.util.ArrayList<Mc264ServerPolicy.PoiHit>();
            poiHits.add(new Mc264ServerPolicy.PoiHit(100L, 10, 64, 0, 0, 0xAAAL));
            poiHits.add(new Mc264ServerPolicy.PoiHit(25L, 3, 64, 4, 1, 0xBBBL));
            poiHits.add(new Mc264ServerPolicy.PoiHit(25L, 2, 64, 4, 2, 0xCCCL));
            checkEq(52, Mc264ServerPolicy.encodePoiHits(poiHits, 2, poiOut, 64), "i4030: encode 2 hits");
            checkEq(2, HostCallCodec.getLe32(poiOut, 0), "i4030: count=2");
            checkEq(2, HostCallCodec.getLe32(poiOut, 4), "i4030: tie-break x=2 first");
            checkEq(2, HostCallCodec.getLe32(poiOut, 16), "i4030: freeTickets=2");
            checkEq(3, HostCallCodec.getLe32(poiOut, 28), "i4030: x=3 second");

            // #4027: SYNC_OP_OPEN_MERCHANT_MENU framing, reserved field, null adapter, and null trader guard.
            int opOmm = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_OPEN_MERCHANT_MENU;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opOmm, new byte[15], 15, out1, 1), "i4027: short req");
            byte[] ommBad = new byte[16];
            HostCallCodec.putLe32(ommBad, 4, 1);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opOmm, ommBad, 16, out1, 1), "i4027: rsv != 0");
            byte[] ommOk = new byte[16];
            HostCallCodec.putLe32(ommOk, 0, 7);
            HostCallCodec.putLe64(ommOk, 8, 42L);
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opOmm, ommOk, 16, out1, 0), "i4027: small out");
            out1[0] = 9;
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opOmm, ommOk, 16, out1, 1), "i4027: null ad rc=1");
            checkEq(0, out1[0], "i4027: null ad -> false");
            check(!Mc264ServerPolicy.isMerchantMenuStillValid(null, null, null), "i4027: null trader -> false");

            // #4026: SYNC_OP_FISHING_SET_BITE framing, null adapter, and pure applyFishingSetBite.
            int opFsb = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_FISHING_SET_BITE;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opFsb, new byte[11], 11, out1, 1), "i4026: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opFsb, new byte[12], 12, out1, 0), "i4026: small out");
            byte[] fsbReq = new byte[12];
            HostCallCodec.putLe64(fsbReq, 0, 55L);
            HostCallCodec.putLe32(fsbReq, 8, 40);
            out1[0] = 9;
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opFsb, fsbReq, 12, out1, 1), "i4026: null ad rc=1");
            checkEq(0, out1[0], "i4026: null ad -> false");
            final int[] fhState = { 0, 120, 30 }; // nibble, lured, hooked
            var fakeFh = new com.marrow.bridge.MarrowFishingHookAccess() {
                @Override public int marrow$getNibble() { return fhState[0]; }
                @Override public int marrow$getTimeUntilLured() { return fhState[1]; }
                @Override public void marrow$setTimeUntilLured(int t) { fhState[1] = t; }
                @Override public int marrow$getTimeUntilHooked() { return fhState[2]; }
                @Override public void marrow$setTimeUntilHooked(int t) { fhState[2] = t; }
            };
            check(!Mc264ServerPolicy.applyFishingSetBite(fakeFh, -2), "i4026: ticks < -1 rejected");
            check(Mc264ServerPolicy.applyFishingSetBite(fakeFh, 40) && fhState[1] == 40 && fhState[2] == 0, "i4026: ticks=40");
            check(Mc264ServerPolicy.applyFishingSetBite(fakeFh, -1) && fhState[1] == Integer.MAX_VALUE && fhState[2] == 0, "i4026: ticks=-1");
            check(Mc264ServerPolicy.applyFishingSetBite(fakeFh, 0) && fhState[1] == 0 && fhState[2] == 0, "i4026: ticks=0");
            fhState[0] = 10;
            check(!Mc264ServerPolicy.applyFishingSetBite(fakeFh, 20), "i4026: already biting rejected");

            // #4025: SYNC_OP_DISPENSE_ITEM framing, facing/reserved checks, null adapter, and pure encoder.
            int opDi = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DISPENSE_ITEM;
            byte[] diOut = new byte[20];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDi, new byte[39], 39, diOut, 20), "i4025: short req");
            byte[] diReq = new byte[40];
            HostCallCodec.putLe32(diReq, 16, 6);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDi, diReq, 40, diOut, 20), "i4025: facing 6");
            HostCallCodec.putLe32(diReq, 16, 2);
            HostCallCodec.putLe32(diReq, 36, 1);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDi, diReq, 40, diOut, 20), "i4025: rsv2 != 0");
            HostCallCodec.putLe32(diReq, 36, 0);
            HostCallCodec.putLe32(diReq, 20, 4);
            HostCallCodec.putLe64(diReq, 24, 0x1234L);
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opDi, diReq, 40, diOut, 19), "i4025: small out");
            diOut[0] = 9;
            checkEq(20, Mc264ServerPolicy.handleSyncCall(null, opDi, diReq, 40, diOut, 20), "i4025: null ad rc=20");
            checkEq(0, diOut[0], "i4025: null ad -> None");
            checkEq(20, Mc264ServerPolicy.encodeDispenseItemResp(diOut, true, 0L, 0, 0), "i4025: empty rem len");
            check(diOut[0] == 1 && HostCallCodec.getLe64(diOut, 4) == 0L && HostCallCodec.getLe32(diOut, 12) == 0,
                "i4025: Some(empty) encoded");
            checkEq(20, Mc264ServerPolicy.encodeDispenseItemResp(diOut, true, 0xABCDL, 3, 7), "i4025: rem len");
            check(diOut[0] == 1 && HostCallCodec.getLe64(diOut, 4) == 0xABCDL
                && HostCallCodec.getLe32(diOut, 12) == 3 && HostCallCodec.getLe32(diOut, 16) == 7,
                "i4025: Some(stack) encoded");

            // #4029: SYNC_OP_PLAYER_SLEEP_AT framing, height bounds, +0.125 offset, and sleeper cleanup.
            {
                int opPs = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_PLAYER_SLEEP_AT;
                byte[] psOut = new byte[1];
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, opPs, new byte[23], 23, psOut, 1), "i4029: short req");
                byte[] psReq = new byte[24];
                checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                    Mc264ServerPolicy.handleSyncCall(null, opPs, psReq, 24, psOut, 0), "i4029: small out");
                HostCallCodec.putLe32(psReq, 0, 2);
                HostCallCodec.putLe32(psReq, 4, 7);
                HostCallCodec.putLe32(psReq, 8, 1);
                HostCallCodec.putLe32(psReq, 12, 64);
                HostCallCodec.putLe32(psReq, 16, 2);
                HostCallCodec.putLe32(psReq, 20, Float.floatToRawIntBits(0.5625f));
                psOut[0] = 0;
                checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opPs, psReq, 24, psOut, 1), "i4029: null ad rc=1");
                checkEq(com.marrow.hostcore.HostCoreRuntime.SLEEP_RESULT_OTHER, psOut[0] & 0xFF,
                    "i4029: null ad -> SLEEP_RESULT_OTHER (not OK)");
                check(Mc264ServerPolicy.isValidSleepHeight(0.0f), "i4029: h=0 ok");
                check(Mc264ServerPolicy.isValidSleepHeight(0.5625f), "i4029: h=0.5625 ok");
                check(Mc264ServerPolicy.isValidSleepHeight(2.0f), "i4029: h=2 ok");
                check(!Mc264ServerPolicy.isValidSleepHeight(-0.01f), "i4029: h<0 rejected");
                check(!Mc264ServerPolicy.isValidSleepHeight(2.01f), "i4029: h>2 rejected");
                check(!Mc264ServerPolicy.isValidSleepHeight(Float.NaN), "i4029: NaN rejected");
                check(!Mc264ServerPolicy.isValidSleepHeight(Float.POSITIVE_INFINITY), "i4029: Inf rejected");
                check(Mc264ServerPolicy.customSleepPosY(64, 0.5625f) == 64.6875, "i4029: +0.125 Y offset");
                check(Mc264ServerPolicy.filterCheckBedExists(true, null), "i4029: orig true preserved");
                check(!Mc264ServerPolicy.filterCheckBedExists(false, null), "i4029: null entity false");
                java.util.UUID u1 = new java.util.UUID(0L, 40291L);
                java.util.UUID u2 = new java.util.UUID(0L, 40292L);
                java.util.UUID u3 = new java.util.UUID(0L, 40293L);
                Mc264ServerPolicy.putCustomSleeperForTest(u1, new Mc264ServerPolicy.CustomSleep(null, 1, 64, 2, 0.5625f, 3));
                Mc264ServerPolicy.putCustomSleeperForTest(u2, new Mc264ServerPolicy.CustomSleep(null, 2, 64, 2, 0.5625f, 4));
                Mc264ServerPolicy.putCustomSleeperForTest(u3, new Mc264ServerPolicy.CustomSleep(null, 3, 64, 2, 0.5625f, 3));
                Mc264ServerPolicy.clearSlot(3);
                check(!Mc264ServerPolicy.hasCustomSleeperForTest(u1) && !Mc264ServerPolicy.hasCustomSleeperForTest(u3),
                    "i4029: clearSlot drops owned sleepers");
                check(Mc264ServerPolicy.hasCustomSleeperForTest(u2), "i4029: clearSlot keeps other slot");
                Mc264ServerPolicy.onPlayerLeave(u2);
                check(!Mc264ServerPolicy.hasCustomSleeperForTest(u2), "i4029: onPlayerLeave drops sleeper");
                Mc264ServerPolicy.putCustomSleeperForTest(u1, new Mc264ServerPolicy.CustomSleep(null, 1, 64, 2, 0.5625f, 1));
                Mc264ServerPolicy.onBeforeServerStop(null, null);
                check(!Mc264ServerPolicy.hasCustomSleeperForTest(u1), "i4029: onBeforeServerStop clears all");
            }
            // #4031: SYNC_OP_WEAPON_AMMO_RULE framing, merge, unsigned tie-break, dupe-free Infinity, MBS1 sync, cleanup.
            {
                Mc264WeaponAmmoRules.reset();
                int opWa = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_WEAPON_AMMO_RULE;
                byte[] waOut = new byte[1];
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, opWa, new byte[23], 23, waOut, 1), "i4031: short req");
                byte[] waReq = new byte[24];
                checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                    Mc264ServerPolicy.handleSyncCall(null, opWa, waReq, 24, waOut, 0), "i4031: small out");
                HostCallCodec.putLe32(waReq, 0, 1);
                HostCallCodec.putLe32(waReq, 4, com.marrow.hostcore.ServerPolicyCodec.AMMO_RULE_PREFER);
                HostCallCodec.putLe64(waReq, 8, 0x10L);
                HostCallCodec.putLe64(waReq, 16, 0x20L);
                waOut[0] = 9;
                checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opWa, waReq, 24, waOut, 1), "i4031: null ad rc=1");
                checkEq(0, waOut[0], "i4031: null ad -> false");

                long bow = 0x100L;
                long arrowLo = 0x0000_0000_0000_0020L;
                long arrowHi = 0xFFFF_0000_0000_0010L; // negative signed, larger unsigned
                int PREFER = com.marrow.hostcore.ServerPolicyCodec.AMMO_RULE_PREFER;
                int INF = com.marrow.hostcore.ServerPolicyCodec.AMMO_RULE_INFINITY;
                int INF_NO = com.marrow.hostcore.ServerPolicyCodec.AMMO_RULE_INFINITY_WITHOUT_AMMO;

                check(!Mc264WeaponAmmoRules.setServerRule(0, 0L, arrowLo, PREFER), "i4031: weapon 0 rejected");
                check(!Mc264WeaponAmmoRules.setServerRule(0, bow, 0L, PREFER), "i4031: ammo 0 rejected");
                check(!Mc264WeaponAmmoRules.setServerRule(0, bow, arrowLo, 8), "i4031: bad flag rejected");
                check(!Mc264WeaponAmmoRules.setServerRule(1024, bow, arrowLo, PREFER), "i4031: bad slot rejected");

                check(Mc264WeaponAmmoRules.setServerRule(1, bow, arrowHi, INF_NO), "i4031: slot 1 set");
                check(Mc264WeaponAmmoRules.setServerRule(2, bow, arrowLo, PREFER | INF_NO), "i4031: slot 2 set");
                check(Mc264WeaponAmmoRules.setServerRule(3, bow, arrowLo, INF), "i4031: slot 3 set");
                checkEq(PREFER | INF | INF_NO, Mc264WeaponAmmoRules.mergedFlagsForTest(false, bow, arrowLo), "i4031: merged OR");
                long[] order = Mc264WeaponAmmoRules.infNoAmmoOrderForTest(false, bow);
                check(order.length == 2 && order[0] == arrowLo && order[1] == arrowHi, "i4031: unsigned tie-break order");

                // Dupe guard: INFINITY_WITHOUT_AMMO alone also forces ammo use to 0 when weapon has Infinity.
                checkEq(0, Mc264WeaponAmmoRules.computeFilteredAmmoUse(1, bow, arrowHi, true), "i4031: INF_NO forces 0");
                checkEq(1, Mc264WeaponAmmoRules.computeFilteredAmmoUse(1, bow, arrowHi, false), "i4031: no Infinity keeps 1");
                checkEq(0, Mc264WeaponAmmoRules.computeFilteredAmmoUse(1, bow, arrowLo, true), "i4031: INF forces 0");
                checkEq(1, Mc264WeaponAmmoRules.computeFilteredAmmoUse(1, bow, 0x999L, true), "i4031: unrelated ammo keeps 1");

                // MBS1 snapshot + delta sync to remote table.
                java.util.List<byte[]> full = Mc264WeaponAmmoRules.encodeFullSnapshotFrames();
                checkEq(1, full.size(), "i4031: 1 snapshot frame");
                check(Mc264WeaponAmmoRules.applyRemoteFrame(null, full.get(0)), "i4031: apply remote snapshot");
                checkEq(PREFER | INF | INF_NO, Mc264WeaponAmmoRules.mergedFlagsForTest(true, bow, arrowLo), "i4031: remote merged");
                checkEq(INF_NO, Mc264WeaponAmmoRules.mergedFlagsForTest(true, bow, arrowHi), "i4031: remote hi");
                Mc264WeaponAmmoRules.drainPendingSyncFrames();

                // Malformed MBS1 frame rejected atomically.
                byte[] bad = full.get(0).clone();
                HostCallCodec.putLe32(bad, HostCallCodec.MBS1_WEAPON_AMMO_HDR_BYTES + 16, 0x80);
                check(!Mc264WeaponAmmoRules.applyRemoteFrame(null, bad), "i4031: bad remote flags rejected");

                // clearSlot(2) keeps slot 3's INF and sends delta.
                Mc264WeaponAmmoRules.clearSlot(2);
                checkEq(INF, Mc264WeaponAmmoRules.mergedFlagsForTest(false, bow, arrowLo), "i4031: clearSlot keeps slot 3");
                java.util.List<byte[]> delta = Mc264WeaponAmmoRules.drainPendingSyncFrames();
                checkEq(1, delta.size(), "i4031: 1 delta frame");
                check(Mc264WeaponAmmoRules.applyRemoteFrame(null, delta.get(0)), "i4031: apply delta");
                checkEq(INF, Mc264WeaponAmmoRules.mergedFlagsForTest(true, bow, arrowLo), "i4031: remote updated by delta");

                // Disconnect clears remote only; reset clears both.
                Mc264WeaponAmmoRules.resetRemoteClient();
                checkEq(0, Mc264WeaponAmmoRules.mergedFlagsForTest(true, bow, arrowLo), "i4031: remote cleared");
                checkEq(INF, Mc264WeaponAmmoRules.mergedFlagsForTest(false, bow, arrowLo), "i4031: server kept");
                Mc264WeaponAmmoRules.reset();
                check(!Mc264WeaponAmmoRules.hasAnyRules(), "i4031: reset clears all");
            }
            // #4032: Admin.world_backup_start / world_backup_status framing, safety guards, zip, keep, cap, space, timeout, cancel.
            {
                Mc264WorldBackup.resetForTest();
                int opBs = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_WORLD_BACKUP_START;
                int opBt = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_WORLD_BACKUP_STATUS;
                byte[] bOut = new byte[1];
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, opBs, new byte[39], 39, bOut, 1), "i4032: short start req");
                byte[] bReq = new byte[40];
                HostCallCodec.putLe32(bReq, 0, 2);
                HostCallCodec.putLe32(bReq, 4, 2);
                bReq[8] = 'o'; bReq[9] = 'k'; bReq[10] = 1; // non-zero trailing pad
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, opBs, bReq, 40, bOut, 1), "i4032: dirty pad rejected");
                bReq[10] = 0;
                checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                    Mc264ServerPolicy.handleSyncCall(null, opBs, bReq, 40, bOut, 0), "i4032: small start out");
                checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opBs, bReq, 40, bOut, 1), "i4032: null ad start rc=1");
                checkEq(0, bOut[0], "i4032: null ad start -> false");

                byte[] stOut = new byte[48];
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, opBt, new byte[1], 1, stOut, 48), "i4032: status non-empty req");
                checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                    Mc264ServerPolicy.handleSyncCall(null, opBt, new byte[0], 0, stOut, 47), "i4032: status small out");
                checkEq(48, Mc264ServerPolicy.handleSyncCall(null, opBt, new byte[0], 0, stOut, 48), "i4032: status rc=48");
                checkEq(com.marrow.hostcore.ServerPolicyCodec.BACKUP_STATE_IDLE, stOut[0] & 0xFF, "i4032: status idle");

                // Real temp-dir backup checks (zero MC <clinit>).
                try {
                java.nio.file.Path root = java.nio.file.Files.createTempDirectory("marrow-i4032-");
                try {
                    java.nio.file.Path gameDir = java.nio.file.Files.createDirectories(root.resolve("game"));
                    java.nio.file.Path worldDir = java.nio.file.Files.createDirectories(gameDir.resolve("saves").resolve("My World!"));
                    java.nio.file.Files.writeString(worldDir.resolve("level.dat"), "hello-world");
                    java.nio.file.Files.writeString(worldDir.resolve("session.lock"), "LOCKED");
                    java.nio.file.Files.writeString(worldDir.resolve("foo.msav.tmp"), "TEMP");
                    java.nio.file.Path sub = java.nio.file.Files.createDirectories(worldDir.resolve("data").resolve("marrow"));
                    java.nio.file.Files.writeString(sub.resolve("demo.msav"), "MSAVDATA");

                    // Unsafe path: gameDir == worldDir (backups would live inside worldDir).
                    var unsafe = Mc264WorldBackup.runBackupSync(worldDir, worldDir, "hourly", 2,
                        new java.util.concurrent.atomic.AtomicBoolean(false), () -> 0L, 1_000_000L,
                        () -> 10L * 1024 * 1024 * 1024, java.time.Instant.parse("2026-12-30T00:00:00Z"));
                    checkEq(com.marrow.hostcore.ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH, unsafe.error(), "i4032: overlap rejected");

                    // Insufficient disk space.
                    var noSpace = Mc264WorldBackup.runBackupSync(gameDir, worldDir, "hourly", 2,
                        new java.util.concurrent.atomic.AtomicBoolean(false), () -> 0L, 1_000_000L,
                        () -> 100L * 1024 * 1024, java.time.Instant.parse("2026-12-30T00:00:00Z"));
                    checkEq(com.marrow.hostcore.ServerPolicyCodec.BACKUP_ERR_NO_SPACE, noSpace.error(), "i4032: low space rejected");

                    // Timeout & cancel leave zero .tmp files.
                    var timedOut = Mc264WorldBackup.runBackupSync(gameDir, worldDir, "hourly", 2,
                        new java.util.concurrent.atomic.AtomicBoolean(false), () -> 2_000_000L, 1_000_000L,
                        () -> 10L * 1024 * 1024 * 1024, java.time.Instant.parse("2026-12-30T00:00:00Z"));
                    checkEq(com.marrow.hostcore.ServerPolicyCodec.BACKUP_ERR_TIMEOUT, timedOut.error(), "i4032: timeout");
                    var cancelled = Mc264WorldBackup.runBackupSync(gameDir, worldDir, "hourly", 2,
                        new java.util.concurrent.atomic.AtomicBoolean(true), () -> 0L, 1_000_000L,
                        () -> 10L * 1024 * 1024 * 1024, java.time.Instant.parse("2026-12-30T00:00:00Z"));
                    checkEq(com.marrow.hostcore.ServerPolicyCodec.BACKUP_STATE_CANCELLED, cancelled.state(), "i4032: cancelled");

                    // Seed a vanilla backup and a different-label backup; verify keep=2 never touches them.
                    java.nio.file.Path bDir = gameDir.resolve("backups");
                    java.nio.file.Path vanillaZip = bDir.resolve("2026-12-29_00-00-00_My World!.zip");
                    java.nio.file.Files.writeString(vanillaZip, "vanilla");
                    var other = Mc264WorldBackup.runBackupSync(gameDir, worldDir, "daily", 2,
                        new java.util.concurrent.atomic.AtomicBoolean(false), () -> 0L, 1_000_000L,
                        () -> 10L * 1024 * 1024 * 1024, java.time.Instant.parse("2026-12-30T00:00:01Z"));
                    checkEq(com.marrow.hostcore.ServerPolicyCodec.BACKUP_STATE_OK, other.state(), "i4032: daily ok");
                    checkEq(2L, other.filesDone(), "i4032: 2 regular files (skipped session.lock & .tmp)");
                    check(other.zipBytes() > 0L, "i4032: zipBytes > 0");

                    for (int i = 2; i <= 4; i++) {
                        var r = Mc264WorldBackup.runBackupSync(gameDir, worldDir, "hourly", 2,
                            new java.util.concurrent.atomic.AtomicBoolean(false), () -> 0L, 1_000_000L,
                            () -> 10L * 1024 * 1024 * 1024, java.time.Instant.parse("2026-12-30T00:00:0" + i + "Z"));
                        checkEq(com.marrow.hostcore.ServerPolicyCodec.BACKUP_STATE_OK, r.state(), "i4032: hourly " + i + " ok");
                    }
                    check(java.nio.file.Files.exists(vanillaZip), "i4032: vanilla zip untouched");
                    int hourlyCnt = 0, dailyCnt = 0, tmpCnt = 0;
                    java.nio.file.Path sampleZip = null;
                    try (var ds = java.nio.file.Files.newDirectoryStream(bDir)) {
                        for (var p : ds) {
                            String fn = p.getFileName().toString();
                            if (fn.endsWith(".tmp")) tmpCnt++;
                            else if (fn.contains("-hourly-")) { hourlyCnt++; sampleZip = p; }
                            else if (fn.contains("-daily-")) dailyCnt++;
                        }
                    }
                    checkEq(2, hourlyCnt, "i4032: keep=2 pruned oldest hourly");
                    checkEq(1, dailyCnt, "i4032: daily untouched");
                    checkEq(0, tmpCnt, "i4032: zero leftover .tmp");
                    // Verify zip entries exclude session.lock and .tmp.
                    java.util.Set<String> entries = new java.util.HashSet<>();
                    try (var zf = new java.util.zip.ZipFile(sampleZip.toFile())) {
                        var en = zf.entries();
                        while (en.hasMoreElements()) entries.add(en.nextElement().getName());
                    }
                    check(entries.contains("my_world_/level.dat") && entries.contains("my_world_/data/marrow/demo.msav")
                        && entries.size() == 2, "i4032: exact zip entries " + entries);

                    // Per-world 64 cap blocks label-rotation DoS (currently 3 Marrow zips exist; add 61 more).
                    String wp = Mc264WorldBackup.worldPrefix(worldDir.toRealPath());
                    for (int i = 0; i < 61; i++) {
                        java.nio.file.Files.writeString(bDir.resolve(wp + "rot" + i + "-2026-12-30_01-00-00-0001.zip"), "x");
                    }
                    var capped = Mc264WorldBackup.runBackupSync(gameDir, worldDir, "fresh", 1,
                        new java.util.concurrent.atomic.AtomicBoolean(false), () -> 0L, 1_000_000L,
                        () -> 10L * 1024 * 1024 * 1024, java.time.Instant.parse("2026-12-30T02:00:00Z"));
                    checkEq(com.marrow.hostcore.ServerPolicyCodec.BACKUP_ERR_CAP_REACHED, capped.error(), "i4032: per-world 64 cap");
                    // Same-label hourly with keep=2 prunes 1 so total stays 64 -> allowed!
                    var stillOk = Mc264WorldBackup.runBackupSync(gameDir, worldDir, "hourly", 2,
                        new java.util.concurrent.atomic.AtomicBoolean(false), () -> 0L, 1_000_000L,
                        () -> 10L * 1024 * 1024 * 1024, java.time.Instant.parse("2026-12-30T02:00:01Z"));
                    checkEq(com.marrow.hostcore.ServerPolicyCodec.BACKUP_STATE_OK, stillOk.state(), "i4032: hourly within cap ok");
                } finally {
                    try (var walk = java.nio.file.Files.walk(root)) {
                        for (var p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                            java.nio.file.Files.deleteIfExists(p);
                        }
                    }
                    Mc264WorldBackup.resetForTest();
                }
                } catch (java.io.IOException ioe) {
                    throw new RuntimeException("i4032 temp-dir IO failed", ioe);
                }
            }
            // #4049: SYNC_OP_SHOULD_TICK_BLOCKS_AT framing and null adapter.
            int opStba = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SHOULD_TICK_BLOCKS_AT;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opStba, new byte[11], 11, out1, 1), "i4049: short req");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opStba, new byte[13], 13, out1, 1), "i4049: long req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opStba, new byte[12], 12, out1, 0), "i4049: small out");
            out1[0] = 9;
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opStba, new byte[12], 12, out1, 1), "i4049: null ad rc=1");
            checkEq(0, out1[0], "i4049: null ad -> false");

            // #4050: SYNC_OP_DAMAGE_STACK framing, reserved field, null adapter, and pure encoder.
            int opDs = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DAMAGE_STACK;
            byte[] dsOut = new byte[20];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDs, new byte[27], 27, dsOut, 20), "i4050: short req");
            byte[] dsReq = new byte[28];
            HostCallCodec.putLe32(dsReq, 4, 1);
            HostCallCodec.putLe64(dsReq, 8, 0x1234L);
            HostCallCodec.putLe32(dsReq, 16, 1);
            HostCallCodec.putLe32(dsReq, 20, 5);
            HostCallCodec.putLe32(dsReq, 24, 1);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDs, dsReq, 28, dsOut, 20), "i4050: rsv != 0");
            HostCallCodec.putLe32(dsReq, 24, 0);
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opDs, dsReq, 28, dsOut, 19), "i4050: small out");
            checkEq(20, Mc264ServerPolicy.handleSyncCall(null, opDs, dsReq, 28, dsOut, 20), "i4050: null ad rc=20");
            check(dsOut[0] == com.marrow.hostcore.ServerPolicyCodec.STACK_DAMAGE_REFUSED
                && HostCallCodec.getLe64(dsOut, 4) == 0x1234L
                && HostCallCodec.getLe32(dsOut, 16) == 5, "i4050: refused preserves original");
            checkEq(20, Mc264ServerPolicy.encodeDamageStackResp(
                dsOut, com.marrow.hostcore.ServerPolicyCodec.STACK_DAMAGE_BROKEN, 0x1234L, 1, 5), "i4050: broken len");
            check(dsOut[0] == com.marrow.hostcore.ServerPolicyCodec.STACK_DAMAGE_BROKEN
                && HostCallCodec.getLe64(dsOut, 4) == 0L && HostCallCodec.getLe32(dsOut, 12) == 0, "i4050: broken empty");
            checkEq(20, Mc264ServerPolicy.encodeDamageStackResp(
                dsOut, com.marrow.hostcore.ServerPolicyCodec.STACK_DAMAGE_DAMAGED, 0x1234L, 1, 6), "i4050: damaged len");
            check(dsOut[0] == com.marrow.hostcore.ServerPolicyCodec.STACK_DAMAGE_DAMAGED
                && HostCallCodec.getLe64(dsOut, 4) == 0x1234L && HostCallCodec.getLe32(dsOut, 16) == 6, "i4050: damaged meta");

            // #4057: SYNC_OP_DIMENSION_SUN_ANGLE framing, null adapter, and pure wrap encoder.
            int opDsa = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DIMENSION_SUN_ANGLE;
            byte[] dsaOut = new byte[8];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, opDsa, new byte[3], 3, dsaOut, 8), "i4057: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, opDsa, new byte[4], 4, dsaOut, 7), "i4057: small out");
            dsaOut[0] = 9;
            checkEq(8, Mc264ServerPolicy.handleSyncCall(null, opDsa, new byte[4], 4, dsaOut, 8), "i4057: null ad rc=8");
            checkEq(0, dsaOut[0], "i4057: null ad -> None");
            Mc264ServerPolicy.encodeSunAngleResp(dsaOut, true, -10.0f);
            check(dsaOut[0] == 1 && Float.intBitsToFloat(HostCallCodec.getLe32(dsaOut, 4)) == 350.0f, "i4057: -10 -> 350");
            Mc264ServerPolicy.encodeSunAngleResp(dsaOut, true, 360.0f);
            check(dsaOut[0] == 1 && Float.intBitsToFloat(HostCallCodec.getLe32(dsaOut, 4)) == 0.0f, "i4057: 360 -> 0");
            Mc264ServerPolicy.encodeSunAngleResp(dsaOut, true, Float.NaN);
            checkEq(0, dsaOut[0], "i4057: NaN -> None");
            // #4119: Mc264ServerPolicy.onServerLevelPreTick null guard & resolveDimensionTypeId.
            Mc264ServerPolicy.onServerLevelPreTick(null);
            check(Mc264ServerPolicy.resolveDimensionTypeId(null) == null, "i4119: null holder -> null");
            if (hasBootstrapRuntimeDeps()) {
                check(Mc264ServerPolicy.resolveDimensionTypeId(net.minecraft.core.Holder.direct("inline")) == null,
                    "i4119: direct/unregistered holder -> null");
            }

            // SYNC_OP_ENTITY_PICK_RADIUS (463, common, read-only): framing, null/bad IDs, and pure encoder.
            {
                int opEpr = com.marrow.hostcore.ClientVfxCodec.SYNC_OP_ENTITY_PICK_RADIUS;
                byte[] eIn = new byte[8];
                byte[] eOut = new byte[5];
                checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, opEpr, null, 8, eOut, 5), "epr: null in");
                checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, opEpr, eIn, 7, eOut, 5), "epr: short inLen");
                checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, opEpr, new byte[4], 8, eOut, 5), "epr: short in");
                checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, opEpr, eIn, 8, eOut, 4), "epr: short outCap");
                checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, opEpr, eIn, 8, new byte[4], 5), "epr: short out");
                eOut[0] = 9;
                checkEq(1, Mc264BiomeClimate.handleSyncCall(null, null, opEpr, eIn, 8, eOut, 5), "epr: null eid len");
                checkEq(0, eOut[0], "epr: null eid -> None");
                checkEq(5, Mc264BiomeClimate.encodePickRadiusValue(true, 1.0f, eOut), "epr: 1.0 len");
                check(eOut[0] == 1 && Float.intBitsToFloat(HostCallCodec.getLe32(eOut, 1)) == 1.0f, "epr: 1.0 val");
                checkEq(5, Mc264BiomeClimate.encodePickRadiusValue(true, -0.0f, eOut), "epr: -0.0 len");
                check(eOut[0] == 1 && HostCallCodec.getLe32(eOut, 1) == 0, "epr: -0.0 -> +0.0");
                checkEq(1, Mc264BiomeClimate.encodePickRadiusValue(true, -0.5f, eOut), "epr: neg -> None");
                checkEq(0, eOut[0], "epr: neg tag");
                checkEq(1, Mc264BiomeClimate.encodePickRadiusValue(true, Float.NaN, eOut), "epr: NaN -> None");
                checkEq(1, Mc264BiomeClimate.encodePickRadiusValue(true, Float.POSITIVE_INFINITY, eOut), "epr: +Inf -> None");
                checkEq(1, Mc264BiomeClimate.encodePickRadiusValue(false, 1.0f, eOut), "epr: absent -> None");
            }

            // #4055: Mc264BreakingRedirect framing, ownership, two-breaker redirect, expiry, cancel, caps, and cleanup.
            {
                Mc264BreakingRedirect.reset();
                byte[] rOut = new byte[1];
                byte[] rIn = new byte[com.marrow.hostcore.ClientVfxCodec.RETARGET_BREAKING_OVERLAY_SYNC_BYTES];
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264BreakingRedirect.syncRetarget(null, new byte[39], 39, rOut, 1), "i4055: short req");
                checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                    Mc264BreakingRedirect.syncRetarget(null, rIn, 40, rOut, 0), "i4055: small out");
                HostCallCodec.putLe32(rIn, 0, 1024);
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264BreakingRedirect.syncRetarget(null, rIn, 40, rOut, 1), "i4055: bad slot");
                HostCallCodec.putLe32(rIn, 0, 1);
                rOut[0] = 9;
                checkEq(1, Mc264BreakingRedirect.syncRetarget(null, rIn, 40, rOut, 1), "i4055: null mc rc=1");
                checkEq(0, rOut[0], "i4055: null mc -> false");

                long modH = com.marrow.hostcore.Xxh64.hash("dyson_demo");
                check(Mc264BreakingRedirect.isNamespaceOwned("dyson_demo", modH), "i4055: own ns");
                check(!Mc264BreakingRedirect.isNamespaceOwned("minecraft", com.marrow.hostcore.Xxh64.hash("minecraft")), "i4055: reject vanilla");
                check(!Mc264BreakingRedirect.isNamespaceOwned("other_mod", modH), "i4055: reject other ns");
                check(!Mc264BreakingRedirect.isNamespaceOwned("", modH), "i4055: reject empty ns");
                check(!Mc264BreakingRedirect.isNamespaceOwned("dyson_demo", 0L), "i4055: reject zero hash");

                // Verify clearSlot/onWorldSwap stay safe on slim CP without Minecraft/netty-codec.
                Mc264ClientParticles.clearSlot(3);
                Mc264BreakingRedirect.onWorldSwap();
                check(!Mc264BreakingRedirect.hasAny(), "i4055: slim empty");
                // BlockPos -> Vec3i.<clinit> needs netty-codec (absent from CI's slim 18-JAR compile-only CP).
                if (hasBootstrapRuntimeDeps()) {
                var map = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<java.util.SortedSet<net.minecraft.server.level.BlockDestructionProgress>>();
                long srcA = net.minecraft.core.BlockPos.asLong(10, 64, 10);
                long srcB = net.minecraft.core.BlockPos.asLong(11, 64, 10);
                long dst = net.minecraft.core.BlockPos.asLong(10, 64, 11);
                long other = net.minecraft.core.BlockPos.asLong(20, 64, 20);
                var p7 = new net.minecraft.server.level.BlockDestructionProgress(7, net.minecraft.core.BlockPos.of(srcA));
                p7.setProgress(2);
                p7.updateTick(100L);
                var p9 = new net.minecraft.server.level.BlockDestructionProgress(9, net.minecraft.core.BlockPos.of(srcB));
                p9.setProgress(5);
                p9.updateTick(100L);
                map.computeIfAbsent(srcA, k -> new java.util.TreeSet<>()).add(p7);
                map.computeIfAbsent(srcB, k -> new java.util.TreeSet<>()).add(p9);

                // Reject mismatched source and expired entry (> 400 ticks).
                check(Mc264BreakingRedirect.planRetarget(map, 100L, 1, modH, 7, other, dst) == null, "i4055: mismatch src");
                check(Mc264BreakingRedirect.planRetarget(map, 501L, 1, modH, 7, srcA, dst) == null, "i4055: expired src");
                check(!Mc264BreakingRedirect.hasAny(), "i4055: still empty after rejects");

                // Redirect two breakers (7 and 9) to the same controller dst.
                var m7 = Mc264BreakingRedirect.planRetarget(map, 120L, 1, modH, 7, srcA, dst);
                map.remove(srcA);
                var d7 = new net.minecraft.server.level.BlockDestructionProgress(7, net.minecraft.core.BlockPos.of(dst));
                d7.setProgress(2);
                d7.updateTick(100L);
                var dstSet = map.computeIfAbsent(dst, k -> new java.util.TreeSet<>());
                dstSet.add(d7);
                var m9 = Mc264BreakingRedirect.planRetarget(map, 120L, 1, modH, 9, srcB, dst);
                map.remove(srcB);
                var d9 = new net.minecraft.server.level.BlockDestructionProgress(9, net.minecraft.core.BlockPos.of(dst));
                d9.setProgress(5);
                d9.updateTick(100L);
                dstSet.add(d9);
                check(m7 == p7 && m9 == p9 && Mc264BreakingRedirect.activeCount() == 2, "i4055: two breakers planned");

                // Cross-slot hijack rejected; same-slot idempotent re-call returns d7 with orig tick.
                check(Mc264BreakingRedirect.planRetarget(map, 130L, 2, modH, 7, srcA, dst) == null, "i4055: cross-slot rejected");
                check(Mc264BreakingRedirect.planRetarget(map, 130L, 1, modH, 7, srcA, dst) == d7, "i4055: idempotent");

                // Incoming stage update on srcA matches; cancel on 9 clears only 9; new target on 7 clears 7.
                check(Mc264BreakingRedirect.matchIncoming(map, 130L, 7, srcA, 4) != null, "i4055: stage update matches");
                check(Mc264BreakingRedirect.matchIncoming(map, 130L, 9, srcB, -1) == null, "i4055: cancel clears 9");
                checkEq(1, Mc264BreakingRedirect.activeCount(), "i4055: 7 remains after 9 cancel");
                check(Mc264BreakingRedirect.matchIncoming(map, 130L, 7, other, 1) == null, "i4055: new target clears 7");
                check(!Mc264BreakingRedirect.hasAny(), "i4055: empty after both cleared");

                // Expired redirect does not hijack a fresh mining session.
                map.clear();
                map.computeIfAbsent(srcA, k -> new java.util.TreeSet<>()).add(p7);
                check(Mc264BreakingRedirect.planRetarget(map, 100L, 1, modH, 7, srcA, dst) == p7, "i4055: re-plan 7");
                map.clear();
                map.computeIfAbsent(dst, k -> new java.util.TreeSet<>()).add(d7);
                check(Mc264BreakingRedirect.matchIncoming(map, 501L, 7, srcA, 0) == null, "i4055: expired cleared on incoming");
                check(!Mc264BreakingRedirect.hasAny(), "i4055: empty after expiry");

                // Per-slot cap (64) and clearSlot isolation + onWorldSwap reset.
                map.clear();
                for (int i = 0; i < 65; i++) {
                    long sp = net.minecraft.core.BlockPos.asLong(100 + i, 64, 0);
                    var pi = new net.minecraft.server.level.BlockDestructionProgress(1000 + i, net.minecraft.core.BlockPos.of(sp));
                    pi.setProgress(1);
                    pi.updateTick(100L);
                    map.computeIfAbsent(sp, k -> new java.util.TreeSet<>()).add(pi);
                    var res = Mc264BreakingRedirect.planRetarget(map, 100L, 3, modH, 1000 + i, sp, dst);
                    if (i < 64) {
                        check(res == pi, "i4055: cap accept " + i);
                        var di = new net.minecraft.server.level.BlockDestructionProgress(1000 + i, net.minecraft.core.BlockPos.of(dst));
                        di.setProgress(1);
                        di.updateTick(100L);
                        map.computeIfAbsent(dst, k -> new java.util.TreeSet<>()).add(di);
                    } else {
                        check(res == null, "i4055: cap reject 65th");
                    }
                }
                long sp4 = net.minecraft.core.BlockPos.asLong(300, 64, 0);
                var p4 = new net.minecraft.server.level.BlockDestructionProgress(2000, net.minecraft.core.BlockPos.of(sp4));
                p4.setProgress(3);
                p4.updateTick(100L);
                map.computeIfAbsent(sp4, k -> new java.util.TreeSet<>()).add(p4);
                check(Mc264BreakingRedirect.planRetarget(map, 100L, 4, modH, 2000, sp4, dst) == p4, "i4055: slot 4 independent");
                Mc264ClientParticles.clearSlot(3);
                checkEq(1, Mc264BreakingRedirect.activeCount(), "i4055: clearSlot(3) keeps slot 4");
                Mc264BreakingRedirect.onWorldSwap();
                check(!Mc264BreakingRedirect.hasAny(), "i4055: onWorldSwap clears all");
                }
            }

            // #4000: Mc264ClientText.encodeBreakingOverlays sorting, stage filter, truncation, and probe.
            {
                var map = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<java.util.SortedSet<net.minecraft.server.level.BlockDestructionProgress>>();
                byte[] bo = new byte[64];
                checkEq(com.marrow.hostcore.HostQueryCodec.ERR_NOT_FOUND,
                    Mc264ClientText.encodeBreakingOverlays(map, 4, new byte[7]), "i4000: short out");
                checkEq(8L, Mc264ClientText.encodeBreakingOverlays(map, 4, bo), "i4000: empty");
                checkEq(0, HostCallCodec.getLe32(bo, 0), "i4000: empty total");
                // BlockPos -> Vec3i.<clinit> needs netty-codec (absent from CI's slim 18-JAR compile-only CP).
                if (hasBootstrapRuntimeDeps()) {
                    var p1 = new net.minecraft.server.level.BlockDestructionProgress(19, new net.minecraft.core.BlockPos(11, 64, -5));
                    p1.setProgress(7);
                    var p2 = new net.minecraft.server.level.BlockDestructionProgress(7, new net.minecraft.core.BlockPos(10, 64, -5));
                    p2.setProgress(2);
                    var pBad = new net.minecraft.server.level.BlockDestructionProgress(99, new net.minecraft.core.BlockPos(10, 64, -5));
                    pBad.setProgress(10);
                    var s1 = new java.util.TreeSet<net.minecraft.server.level.BlockDestructionProgress>();
                    s1.add(p1);
                    var s2 = new java.util.TreeSet<net.minecraft.server.level.BlockDestructionProgress>();
                    s2.add(p2);
                    s2.add(pBad);
                    map.put(p1.getPos().asLong(), s1);
                    map.put(p2.getPos().asLong(), s2);
                    checkEq(8L, Mc264ClientText.encodeBreakingOverlays(map, 0, bo), "i4000: probe len");
                    checkEq(2, HostCallCodec.getLe32(bo, 0), "i4000: probe total=2");
                    checkEq(0, HostCallCodec.getLe32(bo, 4), "i4000: probe written=0");
                    checkEq(28L, Mc264ClientText.encodeBreakingOverlays(map, 1, bo), "i4000: trunc len");
                    checkEq(2, HostCallCodec.getLe32(bo, 0), "i4000: trunc total=2");
                    checkEq(1, HostCallCodec.getLe32(bo, 4), "i4000: trunc written=1");
                    checkEq(7, HostCallCodec.getLe32(bo, 8), "i4000: sorted first breaker=7");
                    checkEq(2, bo[24] & 0xFF, "i4000: stage=2");
                    checkEq(48L, Mc264ClientText.encodeBreakingOverlays(map, 8, bo), "i4000: full len");
                    checkEq(19, HostCallCodec.getLe32(bo, 28), "i4000: sorted second breaker=19");
                    checkEq(7, bo[44] & 0xFF, "i4000: stage=7");
                }
            }

            // Last-writer-wins and [-2048, 2031] bounds.
            check(!Mc264ServerPolicy.setMapScanFor(0, -1, 40), "i1654: neg mapId");
            check(Mc264ServerPolicy.setMapScanFor(0, 7, -2048), "i1654: min -2048");
            checkEq(-2048, (int) Mc264ServerPolicy.lookupMapScanFor(7), "i1654: lookup -2048");
            check(Mc264ServerPolicy.setMapScanFor(1, 7, 2031), "i1654: max 2031");
            checkEq(2031, (int) Mc264ServerPolicy.lookupMapScanFor(7), "i1654: slot 1 wins");
            check(Mc264ServerPolicy.setMapScanFor(1, 7, 2032), "i1654: clear 2032");
            checkEq(-2048, (int) Mc264ServerPolicy.lookupMapScanFor(7), "i1654: fallback slot 0");
            check(Mc264ServerPolicy.setMapScanFor(0, 7, -2049), "i1654: clear -2049");
            check(!Mc264ServerPolicy.hasAnyMapScanFor(), "i1654: empty");

            // 1024/slot and 4096 global caps.
            for (int slot = 0; slot < 4; slot++) {
                for (int i = 0; i < 1024; i++) {
                    check(Mc264ServerPolicy.setMapScanFor(slot, slot * 2000 + i, 50), "i1654: fill " + slot + ":" + i);
                }
                check(!Mc264ServerPolicy.setMapScanFor(slot, slot * 2000 + 1500, 50), "i1654: per-slot cap 1024");
            }
            checkEq(4096, Mc264ServerPolicy.mapScanForEntryCount(), "i1654: global 4096");
            check(!Mc264ServerPolicy.setMapScanFor(4, 99999, 50), "i1654: global cap 4096");
            check(Mc264ServerPolicy.setMapScanFor(0, 0, 77), "i1654: update at cap succeeds");
            checkEq(77, (int) Mc264ServerPolicy.lookupMapScanFor(0), "i1654: updated value");
            Mc264ServerPolicy.clearSlot(0);
            checkEq(3072, Mc264ServerPolicy.mapScanForEntryCount(), "i1654: 3072 after clearSlot(0)");
            check(Mc264ServerPolicy.setMapScanFor(4, 99999, 50), "i1654: insert after clearSlot");
            Mc264ServerPolicy.reset();
            checkEq(0, Mc264ServerPolicy.mapScanForEntryCount(), "i1654: 0 after reset");
            check(!Mc264ServerPolicy.hasAnyMapScanFor(), "i1654: inactive after reset");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1401MapScanUnit() {
        Mc264ServerPolicy.reset();
        try {
            byte[] req = new byte[12];
            byte[] out = new byte[1];
            HostCallCodec.putLe32(req, 0, 1);
            HostCallCodec.putLe32(req, 4, -1);
            HostCallCodec.putLe32(req, 8, 64);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN, null, 12, out, 1), "i1401: null in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN, req, 11, out, 1), "i1401: short in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN, new byte[13], 13, out, 1), "i1401: long in");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN, req, 12, out, 0), "i1401: small out");
            HostCallCodec.putLe32(req, 0, -1);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN, req, 12, out, 1), "i1401: neg slot");
            HostCallCodec.putLe32(req, 0, 1024);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN, req, 12, out, 1), "i1401: slot>=1024");
            HostCallCodec.putLe32(req, 0, 1);
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN, req, 12, out, 1), "i1401: null ad returns 1");
            checkEq(0, out[0], "i1401: null ad ok=0");

            check(!Mc264ServerPolicy.hasAnyMapScan(), "i1401: initially empty");
            checkEq(0L, Mc264ServerPolicy.lookupMapScan(-1), "i1401: lookup empty");

            // Per-slot ownership + last-writer-wins + out-of-bounds clear (including MIN_VALUE/MAX_VALUE).
            check(Mc264ServerPolicy.setMapScan(1, -1, 64, 0, 255), "i1401: slot 1 set 64");
            check(Mc264ServerPolicy.hasAnyMapScan(), "i1401: active");
            checkEq(64, (int) Mc264ServerPolicy.lookupMapScan(-1), "i1401: nether=64");
            check(Mc264ServerPolicy.setMapScan(2, -1, 48, 0, 255), "i1401: slot 2 set 48");
            checkEq(48, (int) Mc264ServerPolicy.lookupMapScan(-1), "i1401: last writer slot 2 wins");
            // Slot 1 updating moves it to latest writer.
            check(Mc264ServerPolicy.setMapScan(1, -1, 80, 0, 255), "i1401: slot 1 update 80");
            checkEq(80, (int) Mc264ServerPolicy.lookupMapScan(-1), "i1401: slot 1 now latest");
            // Slot 1 clears with -1 (below minY=0) -> falls back to slot 2's 48.
            check(Mc264ServerPolicy.setMapScan(1, -1, -1, 0, 255), "i1401: slot 1 clear -1");
            checkEq(48, (int) Mc264ServerPolicy.lookupMapScan(-1), "i1401: falls back to slot 2");
            // Slot 1 clearing again is idempotent and does not remove slot 2.
            check(Mc264ServerPolicy.setMapScan(1, -1, Integer.MIN_VALUE, 0, 255), "i1401: idempotent clear");
            checkEq(48, (int) Mc264ServerPolicy.lookupMapScan(-1), "i1401: slot 2 preserved");
            // Slot 2 clears with 256 (above maxY=255).
            check(Mc264ServerPolicy.setMapScan(2, -1, 256, 0, 255), "i1401: slot 2 clear 256");
            check(!Mc264ServerPolicy.hasAnyMapScan(), "i1401: empty after clear");

            // Negative Y in Overworld [-64, 319] preserves exact sign bit in packed long.
            check(Mc264ServerPolicy.setMapScan(0, 0, -64, -64, 319), "i1401: overworld -64");
            long owHit = Mc264ServerPolicy.lookupMapScan(0);
            check(owHit != 0L && (int) owHit == -64, "i1401: lookup -64 exact");
            check(Mc264ServerPolicy.setMapScan(0, 0, 0, -64, 319), "i1401: overworld 0");
            long owZero = Mc264ServerPolicy.lookupMapScan(0);
            check(owZero != 0L && (int) owZero == 0, "i1401: lookup 0 distinct from absent");
            Mc264ServerPolicy.clearSlot(0);
            check(!Mc264ServerPolicy.hasAnyMapScan(), "i1401: clearSlot empties");

            // 256-entry cap + update-at-cap + clearSlot + reset.
            for (int i = 0; i < 256; i++) {
                check(Mc264ServerPolicy.setMapScan(i, -1, 32 + (i & 63), 0, 255), "i1401: fill " + i);
            }
            checkEq(256, Mc264ServerPolicy.mapScanEntryCount(), "i1401: at cap 256");
            check(!Mc264ServerPolicy.setMapScan(256, -1, 50, 0, 255), "i1401: rejects 257th entry");
            check(Mc264ServerPolicy.setMapScan(0, -1, 99, 0, 255), "i1401: update existing at cap succeeds");
            checkEq(99, (int) Mc264ServerPolicy.lookupMapScan(-1), "i1401: updated entry wins");
            Mc264ServerPolicy.clearSlot(0);
            checkEq(255, Mc264ServerPolicy.mapScanEntryCount(), "i1401: 255 after clearSlot(0)");
            check(Mc264ServerPolicy.setMapScan(256, -1, 50, 0, 255), "i1401: insert after clearSlot succeeds");
            Mc264ServerPolicy.reset();
            checkEq(0, Mc264ServerPolicy.mapScanEntryCount(), "i1401: 0 after reset");
            check(!Mc264ServerPolicy.hasAnyMapScan(), "i1401: inactive after reset");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1373PlayerMovementCheck() throws Exception {
        Mc264ServerPolicy.reset();
        try {
            // Wire validation on 18-JAR compile-only CP.
            byte[] out = new byte[1];
            byte[] ok = encodeMoveCheckHc(1, 7, 0, "im_fast");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 1099, ok, ok.length, out, 1), "i1373: unknown op");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 900, null, 10, out, 1), "i1373: null in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 900, ok, 9, out, 1), "i1373: short in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 900, ok, ok.length - 1, out, 1), "i1373: mismatched modIdLen");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 900, new byte[75], 75, out, 1), "i1373: oversized in");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, 900, ok, ok.length, out, 0), "i1373: small out");
            byte[] badSlot = encodeMoveCheckHc(1024, 7, 0, "im_fast");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 900, badSlot, badSlot.length, out, 1), "i1373: slot>=1024");
            byte[] negSlot = encodeMoveCheckHc(-1, 7, 0, "im_fast");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 900, negSlot, negSlot.length, out, 1), "i1373: slot<0");
            byte[] badEn = encodeMoveCheckHc(1, 7, 2, "im_fast");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 900, badEn, badEn.length, out, 1), "i1373: enabled>1");
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, 900, ok, ok.length, out, 1), "i1373: null ad returns 1");
            checkEq(0, out[0], "i1373: null ad returns false");
            check(!Mc264ServerPolicy.shouldSkipMovementCheck(null), "i1373: null listener false");
            check(!Mc264ServerPolicy.hasAnyMovementCheckDisabled(), "i1373: initially empty fast path");

            // Per-slot BitSet ownership + deduped/rate-limited audit log.
            com.marrow.hostcore.HostDiagRing diag = new com.marrow.hostcore.HostDiagRing();
            java.util.UUID p1 = java.util.UUID.fromString("13731373-0000-4000-8000-000000000001");
            java.util.UUID p2 = java.util.UUID.fromString("13731373-0000-4000-8000-000000000002");
            long t0 = 1_000_000_000L;
            check(Mc264ServerPolicy.setMovementCheck(p1, "Alice", 2, "im_fast\n\r", false, diag, t0),
                "i1373: first disable logs audit line");
            check(Mc264ServerPolicy.hasAnyMovementCheckDisabled() && Mc264ServerPolicy.isMovementCheckDisabled(p1),
                "i1373: p1 disabled");
            check(!Mc264ServerPolicy.isMovementCheckDisabled(p2), "i1373: p2 unaffected");
            // Repeat call every tick is deduped (even after cooldown).
            check(!Mc264ServerPolicy.setMovementCheck(p1, "Alice", 2, "im_fast", false, diag,
                t0 + Mc264ServerPolicy.AUDIT_COOLDOWN_NANOS * 2), "i1373: repeat disable deduped");
            // Mod B (slot 5) also disables p1 -> logs once for slot 5.
            check(Mc264ServerPolicy.setMovementCheck(p1, "Alice", 5, "fast_boats", false, diag, t0 + 100),
                "i1373: second slot disable logs once");
            // Mod A re-enables p1 -> Mod B keeps p1 disabled!
            check(!Mc264ServerPolicy.setMovementCheck(p1, "Alice", 2, "im_fast", true, diag, t0 + 200),
                "i1373: re-enable does not log disable");
            check(Mc264ServerPolicy.isMovementCheckDisabled(p1), "i1373: p1 stays disabled while slot 5 holds it");
            // Rapid toggle by Mod A within cooldown is rate-limited.
            check(!Mc264ServerPolicy.setMovementCheck(p1, "Alice", 2, "im_fast", false, diag, t0 + 300),
                "i1373: rapid re-disable rate-limited");
            // Re-enable and re-disable after cooldown logs again.
            Mc264ServerPolicy.setMovementCheck(p1, "Alice", 2, "im_fast", true, diag, t0 + 400);
            check(Mc264ServerPolicy.setMovementCheck(p1, "Alice", 2, "im_fast", false, diag,
                t0 + Mc264ServerPolicy.AUDIT_COOLDOWN_NANOS + 500), "i1373: re-disable after cooldown logs");

            // Mc264CollisionPolicy.clearSlot(2) keeps slot 5; clearSlot(5) restores p1 and clears fast-path flag.
            Mc264CollisionPolicy.clearSlot(null, 2);
            check(Mc264ServerPolicy.isMovementCheckDisabled(p1), "i1373: clearSlot(2) keeps slot 5");
            Mc264CollisionPolicy.clearSlot(null, 5);
            check(!Mc264ServerPolicy.isMovementCheckDisabled(p1) && !Mc264ServerPolicy.hasAnyMovementCheckDisabled(),
                "i1373: clearSlot(5) clears p1 and fast-path flag");

            // Player leave clears only that player; reset clears all.
            Mc264ServerPolicy.setMovementCheck(p1, "Alice", 2, "", false, diag, t0);
            Mc264ServerPolicy.setMovementCheck(p2, "Bob", 2, "", false, diag, t0);
            Mc264ServerPolicy.onPlayerLeave(p1);
            check(!Mc264ServerPolicy.isMovementCheckDisabled(p1) && Mc264ServerPolicy.isMovementCheckDisabled(p2),
                "i1373: onPlayerLeave clears only p1");
            Mc264CollisionPolicy.reset();
            check(!Mc264ServerPolicy.hasAnyMovementCheckDisabled(), "i1373: reset clears all");

            String json = diag.toJson();
            check(json.contains(Mc264ServerPolicy.DIAG_MOVEMENT_CHECK_DISABLED)
                && json.contains("im_fast") && json.contains("fast_boats")
                && json.contains("Alice") && json.contains("slot:2"),
                "i1373: audit log names mod_id and player: " + json);

            // Bytecode check: Mc264Adapter wires Mc264ServerPolicy.reset, onPlayerLeave, and handleSyncCall.
            try (java.io.InputStream in = Mc264PillarOPr1Test.class.getResourceAsStream("Mc264Adapter.class")) {
                check(in != null, "i1373: Mc264Adapter.class present");
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
                int resets = 0;
                boolean sawLeave = false;
                boolean sawSync = false;
                for (java.lang.classfile.MethodModel mm : cm.methods()) {
                    if (mm.code().isEmpty()) continue;
                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && "com/marrow/mc264/Mc264ServerPolicy".equals(inv.owner().asInternalName())) {
                            String n = inv.name().stringValue();
                            if ("reset".equals(n)) resets++;
                            else if ("onPlayerLeave".equals(n)) sawLeave = true;
                            else if ("handleSyncCall".equals(n)) sawSync = true;
                        }
                    }
                }
                check(resets >= 3 && sawLeave && sawSync,
                    "i1373: Mc264Adapter wires reset(>=3)/onPlayerLeave/handleSyncCall, got resets=" + resets);
            }
            try (java.io.InputStream in = Mc264PillarOPr1Test.class.getResourceAsStream("Mc264ServerPolicy.class")) {
                check(in != null, "i1373: Mc264ServerPolicy.class present");
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
                boolean sawSynth = false;
                for (java.lang.classfile.MethodModel mm : cm.methods()) {
                    if (!"isEligibleMovementCheckPlayer".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) continue;
                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && "isSyntheticPlayer".equals(inv.name().stringValue())) {
                            sawSynth = true;
                        }
                    }
                }
                check(sawSynth, "i1373: isEligibleMovementCheckPlayer rejects synthetic players");
            }
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static byte[] encodeMergeRuleHc(int ownerSlot, long tagHash, float radius, float radiusY) {
        byte[] buf = new byte[com.marrow.hostcore.ServerPolicyCodec.ITEM_MERGE_RULE_HC_REQ_BYTES];
        HostCallCodec.putLe32(buf, 0, ownerSlot);
        HostCallCodec.putLe64(buf, 4, tagHash);
        HostCallCodec.putLe32(buf, 12, Float.floatToRawIntBits(radius));
        HostCallCodec.putLe32(buf, 16, Float.floatToRawIntBits(radiusY));
        return buf;
    }

    private static void testIssue1374ItemMergeRule() {
        Mc264ServerPolicy.reset();
        try {
            byte[] out = new byte[1];
            byte[] ok = encodeMergeRuleHc(1, 0L, 2.0f, 0.5f);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, null, 20, out, 1), "i1374: null in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, ok, 19, out, 1), "i1374: short in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, new byte[21], 21, out, 1), "i1374: long in");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, 901, ok, 20, out, 0), "i1374: small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, encodeMergeRuleHc(1024, 0L, 1f, 0f), 20, out, 1), "i1374: bad slot");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, encodeMergeRuleHc(1, 0L, Float.NaN, 0f), 20, out, 1), "i1374: NaN r");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, encodeMergeRuleHc(1, 0L, 1f, Float.POSITIVE_INFINITY), 20, out, 1), "i1374: Inf ry");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, encodeMergeRuleHc(1, 0L, Float.NEGATIVE_INFINITY, 0f), 20, out, 1), "i1374: -Inf r");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, encodeMergeRuleHc(1, 0L, 16.01f, 0f), 20, out, 1), "i1374: r>16");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, encodeMergeRuleHc(1, 0L, 1f, 16.01f), 20, out, 1), "i1374: ry>16");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 901, encodeMergeRuleHc(1, 0L, 0f, -0.1f), 20, out, 1), "i1374: ry<0");
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, 901, ok, 20, out, 1), "i1374: null ad rc");
            checkEq(0, out[0], "i1374: null ad false");
            check(!Mc264ServerPolicy.hasAnyItemMergeRule(), "i1374: empty fast path");
            check(!Mc264ServerPolicy.shouldBlockItemMerge(null), "i1374: null entity false");

            // Snapshot ordering, -0.0 normalization, per-slot ownership, and onTagsUpdated refresh.
            check(Mc264ServerPolicy.setItemMergeRule(2, 0L, 3.0f, 1.0f), "i1374: s2 default");
            check(Mc264ServerPolicy.setItemMergeRule(1, 0L, 1.5f, 0.5f), "i1374: s1 default");
            check(Mc264ServerPolicy.setItemMergeRule(2, 100L, 4.0f, 2.0f), "i1374: s2 tag 100");
            check(Mc264ServerPolicy.setItemMergeRule(1, 200L, -0.0f, -0.0f), "i1374: s1 tag 200 -0.0");
            Mc264ServerPolicy.MergeSnapshot snap = Mc264ServerPolicy.itemMergeSnapshot();
            check(snap.hasZeroRadius && snap.defaultRule.radius() == 1.5f, "i1374: smallest default wins");
            check(snap.tagRules.length == 2 && snap.tagRules[0].tagHash() == 200L
                && Float.floatToRawIntBits(snap.tagRules[0].radius()) == 0
                && snap.tagRules[1].tagHash() == 100L, "i1374: tagRules sorted by smallest radius, +0.0");
            long ep0 = snap.tagEpoch;
            Mc264CollisionPolicy.onTagsUpdated();
            Mc264ServerPolicy.MergeSnapshot snap2 = Mc264ServerPolicy.itemMergeSnapshot();
            check(snap2 != snap && snap2.tagEpoch == ep0 + 1, "i1374: onTagsUpdated publishes fresh snapshot");

            // Removing slot 1's rules via clearSlot leaves slot 2 and clears hasZeroRadius.
            Mc264CollisionPolicy.clearSlot(null, 1);
            Mc264ServerPolicy.MergeSnapshot snap3 = Mc264ServerPolicy.itemMergeSnapshot();
            check(!snap3.hasZeroRadius && snap3.defaultRule.radius() == 3.0f && snap3.tagRules.length == 1,
                "i1374: clearSlot(1) preserves slot 2");
            check(Mc264ServerPolicy.setItemMergeRule(2, 0L, -1.0f, 0.0f), "i1374: remove s2 default");
            check(Mc264ServerPolicy.setItemMergeRule(2, 100L, -1.0f, -9.0f), "i1374: remove s2 tag");
            check(!Mc264ServerPolicy.hasAnyItemMergeRule() && Mc264ServerPolicy.itemMergeRuleCount() == 0,
                "i1374: empty after remove");

            // 256-rule cap: replace/remove succeed at cap, 257th rejected.
            for (int i = 0; i < com.marrow.hostcore.ServerPolicyCodec.ITEM_MERGE_MAX_RULES; i++) {
                check(Mc264ServerPolicy.setItemMergeRule(i & 3, 10_000L + i, 1.0f, 0.0f), "i1374: fill " + i);
            }
            check(!Mc264ServerPolicy.setItemMergeRule(0, 999_999L, 1.0f, 0.0f), "i1374: 257th rejected");
            check(Mc264ServerPolicy.setItemMergeRule(0, 10_000L, 2.0f, 1.0f), "i1374: replace at cap ok");
            check(Mc264ServerPolicy.setItemMergeRule(0, 10_000L, -1.0f, 0.0f), "i1374: remove at cap ok");
            check(Mc264ServerPolicy.setItemMergeRule(0, 999_999L, 1.0f, 0.0f), "i1374: insert after remove ok");
            Mc264CollisionPolicy.reset();
            check(!Mc264ServerPolicy.hasAnyItemMergeRule() && Mc264ServerPolicy.itemMergeRuleCount() == 0,
                "i1374: reset clears all");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static byte[] encodeFoodPolicyHc(int slot, int playerId, int val) {
        byte[] b = new byte[12];
        HostCallCodec.putLe32(b, 0, slot);
        HostCallCodec.putLe32(b, 4, playerId);
        HostCallCodec.putLe32(b, 8, val);
        return b;
    }

    private static void testIssue1485PlayerFoodMaxAndHungerRules() {
        Mc264ServerPolicy.reset();
        try {
            byte[] out = new byte[1];
            // Wire validation for 905 and 906.
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 913, encodeFoodPolicyHc(1, 7, 60), 11, out, 1), "i1485: 905 short");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, 913, encodeFoodPolicyHc(1, 7, 60), 12, out, 0), "i1485: 905 small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 913, encodeFoodPolicyHc(1, 7, 0), 12, out, 1), "i1485: max 0");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 913, encodeFoodPolicyHc(1, 7, 10_001), 12, out, 1), "i1485: max 10001");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 913, encodeFoodPolicyHc(1024, 7, 60), 12, out, 1), "i1485: bad slot");
            checkEq(1,
                Mc264ServerPolicy.handleSyncCall(null, 914, encodeFoodPolicyHc(1, 7, ServerPolicyCodec.HUNGER_RULE_PEACEFUL), 12, out, 1), "i1862: peaceful mask valid (null ad)");
            checkEq(0, out[0], "i1862: peaceful null ad false");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 914, encodeFoodPolicyHc(1, 7, 16), 12, out, 1), "i1862: bad mask 16");
            check(!Mc264ServerPolicy.isHungerPeacefulOff(null), "i1862: null player false");
            checkEq(-1, Mc264ServerPolicy.classifyPrecipPlace(null), "i1873: null state -1");
            check(!Mc264ServerPolicy.onPrecipSetBlockAndUpdate(null, null, null), "i1873: null setBlock false");
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, 913, encodeFoodPolicyHc(1, 7, 60), 12, out, 1), "i1485: null ad rc");
            checkEq(0, out[0], "i1485: null ad false");
            check(!Mc264ServerPolicy.hasAnyFoodMaxOrClient() && !Mc264ServerPolicy.hasAnyHungerRulesOff(), "i1485: idle");

            // Per-(UUID, slot) resolution: highest max wins; 20 removes slot; hunger rules OR-combine; 0 removes slot.
            java.util.UUID u = java.util.UUID.fromString("14851485-0000-4000-8000-000000000001");
            checkEq(10, Mc264ServerPolicy.setPlayerFoodMax(u, 1, 10), "i1485: s1=10");
            checkEq(60, Mc264ServerPolicy.setPlayerFoodMax(u, 2, 60), "i1485: s2=60 highest wins");
            checkEq(10, Mc264ServerPolicy.setPlayerFoodMax(u, 2, 20), "i1485: s2=20 removes, back to 10");
            checkEq(1, Mc264ServerPolicy.setPlayerHungerRulesOff(u, 1, 1), "i1485: s1 DRAIN");
            checkEq(7, Mc264ServerPolicy.setPlayerHungerRulesOff(u, 2, 6), "i1485: s2 HEAL|STARVE OR=7");
            checkEq(15, Mc264ServerPolicy.setPlayerHungerRulesOff(u, 2, 6 | ServerPolicyCodec.HUNGER_RULE_PEACEFUL), "i1862: s2 +PEACEFUL OR=15");
            checkEq(1, Mc264ServerPolicy.setPlayerHungerRulesOff(u, 2, 0), "i1485: s2=0 removes");
            Mc264ServerPolicy.clearSlot(1);
            checkEq(20, Mc264ServerPolicy.effectiveFoodMax(u), "i1485: clearSlot resets max");
            checkEq(0, Mc264ServerPolicy.effectiveHungerRulesOff(u), "i1485: clearSlot resets rules");
            check(!Mc264ServerPolicy.hasAnyFoodMaxOrClient() && !Mc264ServerPolicy.hasAnyHungerRulesOff(), "i1485: idle after clear");

            // onPlayerLeave clears both.
            Mc264ServerPolicy.setPlayerFoodMax(u, 3, 100);
            Mc264ServerPolicy.setPlayerHungerRulesOff(u, 3, 4);
            Mc264ServerPolicy.onPlayerLeave(u);
            checkEq(20, Mc264ServerPolicy.effectiveFoodMax(u), "i1485: leave resets max");
            checkEq(0, Mc264ServerPolicy.effectiveHungerRulesOff(u), "i1485: leave resets rules");

            // HUD scaling: 0 -> 0, >= max -> 20, 1..max-1 -> 1..19.
            checkEq(0, Mc264ServerPolicy.scaleFoodForHud(0, 60), "i1485: hud 0/60");
            checkEq(1, Mc264ServerPolicy.scaleFoodForHud(1, 10_000), "i1485: hud 1/10000");
            checkEq(10, Mc264ServerPolicy.scaleFoodForHud(30, 60), "i1485: hud 30/60");
            checkEq(19, Mc264ServerPolicy.scaleFoodForHud(59, 60), "i1485: hud 59/60 never 20");
            checkEq(20, Mc264ServerPolicy.scaleFoodForHud(60, 60), "i1485: hud 60/60");
            checkEq(20, Mc264ServerPolicy.scaleFoodForHud(1, 1), "i1485: hud 1/1");
            checkEq(0, Mc264ServerPolicy.scaleFoodForHud(0, 1), "i1485: hud 0/1");
            checkEq(15, Mc264ServerPolicy.scaleFoodForHud(15, 20), "i1485: hud 15/20");

            // MBS1_PLAYER_FOOD_MAX (15) encode/decode + resetRemoteClient.
            checkEq(15, HostCallCodec.MBS1_PLAYER_FOOD_MAX, "i1485: MBS1_PLAYER_FOOD_MAX == 15");
            byte[] frame = Mc264ServerPolicy.encodeFoodMaxFrame(60);
            checkEq(12, frame.length, "i1485: frame len 12");
            check(Mc264ServerPolicy.onClientFoodMaxFrame(frame), "i1485: apply frame 60");
            checkEq(60, Mc264ServerPolicy.clientFoodMax(), "i1485: clientFoodMax 60");
            check(Mc264ServerPolicy.hasAnyFoodMaxOrClient(), "i1485: client flag active");
            net.minecraft.world.food.FoodData fd = new net.minecraft.world.food.FoodData();
            fd.setFoodLevel(20);
            check(Mc264ServerPolicy.filterNeedsFood(false, fd), "i1485: 20 < 60 needsFood");
            checkEq(60, Mc264ServerPolicy.clampFoodAdd(99L, 0, 20, fd), "i1485: clampFoodAdd 60");
            fd.setFoodLevel(60);
            check(!Mc264ServerPolicy.filterNeedsFood(true, fd), "i1485: 60 >= 60 full");
            check(!Mc264ServerPolicy.onClientFoodMaxFrame(Mc264ServerPolicy.encodeFoodMaxFrame(0)), "i1485: reject frame 0");
            check(!Mc264ServerPolicy.onClientFoodMaxFrame(Mc264ServerPolicy.encodeFoodMaxFrame(10_001)), "i1485: reject frame 10001");
            check(!Mc264ServerPolicy.onClientFoodMaxFrame(new byte[11]), "i1485: reject short frame");
            Mc264CollisionPolicy.resetRemoteClient();
            checkEq(20, Mc264ServerPolicy.clientFoodMax(), "i1485: resetRemoteClient -> 20");
            check(!Mc264ServerPolicy.hasAnyFoodMaxOrClient(), "i1485: idle after client reset");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static byte[] encodeBossBarSetHc(int slot, long key, float prog, int color, int overlay, int flags, byte[] name) {
        byte[] b = new byte[24 + name.length];
        HostCallCodec.putLe32(b, 0, slot);
        HostCallCodec.putLe64(b, 4, key);
        HostCallCodec.putLe32(b, 12, Float.floatToRawIntBits(prog));
        b[16] = (byte) color;
        b[17] = (byte) overlay;
        b[18] = (byte) name.length;
        b[19] = (byte) (name.length >>> 8);
        HostCallCodec.putLe32(b, 20, flags);
        System.arraycopy(name, 0, b, 24, name.length);
        return b;
    }


    private static void testIssue1969Waypoints() {
        Mc264ServerPolicy.reset();
        try {
            final int opSet = ServerPolicyCodec.SYNC_OP_WAYPOINT_SET;
            final int opRm = ServerPolicyCodec.SYNC_OP_WAYPOINT_REMOVE;
            byte[] out = new byte[1];
            byte[] req = new byte[ServerPolicyCodec.WAYPOINT_SET_SYNC_BYTES];
            HostCallCodec.putLe32(req, 0, 2); // ownerSlot
            HostCallCodec.putLe32(req, 4, 7); // playerId
            HostCallCodec.putLe64(req, 8, 100L); // key
            HostCallCodec.putLe32(req, 16, 10);
            HostCallCodec.putLe32(req, 20, 64);
            HostCallCodec.putLe32(req, 24, -20);
            HostCallCodec.putLe32(req, 28, 0x00FF5500);
            HostCallCodec.putLe64(req, 32, 0L);

            checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264ServerPolicy.handleSyncCall(null, opSet, req, 40, out, 0), "i1969: set small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, req, 39, out, 1), "i1969: set short in");
            HostCallCodec.putLe32(req, 28, 0x0100_0000);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, req, 40, out, 1), "i1969: bad color");
            HostCallCodec.putLe32(req, 28, ServerPolicyCodec.WAYPOINT_COLOR_DEFAULT);
            HostCallCodec.putLe32(req, 16, 30_000_001);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, req, 40, out, 1), "i1969: bad x");
            HostCallCodec.putLe32(req, 16, 10);
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opSet, req, 40, out, 1), "i1969: null ad ok");
            checkEq(0, out[0], "i1969: null ad false");

            byte[] rm = new byte[ServerPolicyCodec.WAYPOINT_REMOVE_SYNC_BYTES];
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264ServerPolicy.handleSyncCall(null, opRm, rm, 16, out, 0), "i1969: rm small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opRm, rm, 15, out, 1), "i1969: rm short in");
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opRm, rm, 16, out, 1), "i1969: rm null ad ok");
            checkEq(0, out[0], "i1969: rm null ad false");

            // Deterministic, domain-separated v3 UUIDs scoped to (ownerSlot, key).
            java.util.UUID u1 = Mc264ServerPolicy.waypointUuid(1, 5L);
            java.util.UUID u1b = Mc264ServerPolicy.waypointUuid(1, 5L);
            java.util.UUID u2 = Mc264ServerPolicy.waypointUuid(2, 5L);
            java.util.UUID u3 = Mc264ServerPolicy.waypointUuid(1, 6L);
            check(u1.equals(u1b) && !u1.equals(u2) && !u1.equals(u3) && u1.version() == 3, "i1969: uuid scoping");
            check(!Mc264ServerPolicy.hasAnyWaypoint(), "i1969: idle");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1585BossBars() {
        Mc264ServerPolicy.reset();
        try {
            final int opSet = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_BOSS_BAR_SET;
            final int opPl = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_BOSS_BAR_SET_PLAYER;
            final int opRm = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_BOSS_BAR_REMOVE;
            byte[] out = new byte[1];
            byte[] nm = "Invoker".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] ok = encodeBossBarSetHc(1, 42L, 0.5f, 2, 1, 7, nm);
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264ServerPolicy.handleSyncCall(null, opSet, ok, ok.length, out, 0), "i1585: small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, ok, 23, out, 1), "i1585: short hdr");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, Float.NaN, 0, 0, 0, nm), ok.length, out, 1), "i1585: NaN");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, 1.01f, 0, 0, 0, nm), ok.length, out, 1), "i1585: >1");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, -0.01f, 0, 0, 0, nm), ok.length, out, 1), "i1585: <0");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, 0.5f, 7, 0, 0, nm), ok.length, out, 1), "i1585: bad color");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, 0.5f, 0, 5, 0, nm), ok.length, out, 1), "i1585: bad overlay");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, 0.5f, 0, 0, 16, nm), ok.length, out, 1), "i1585: bad flag");
            byte[] nul = new byte[] { 'a', 0, 'b' };
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, 0.5f, 0, 0, 0, nul), 27, out, 1), "i1585: NUL");
            byte[] badUtf8 = new byte[] { (byte) 0xFF, (byte) 0xFE };
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, 0.5f, 0, 0, 0, badUtf8), 26, out, 1), "i1585: bad utf8");
            byte[] bigPlain = new byte[257];
            java.util.Arrays.fill(bigPlain, (byte) 'x');
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, 0.5f, 0, 0, 0, bigPlain), 24 + 257, out, 1), "i1585: plain >256");
            // 257 B is accepted on the wire when BOSS_BAR_FLAG_JSON (8) is set (returns false only because ad == null).
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, opSet, encodeBossBarSetHc(1, 1L, 0.5f, 0, 0, 8, bigPlain), 24 + 257, out, 1), "i1585: json 257 ok");
            checkEq(0, out[0], "i1585: null ad false");
            byte[] pl = new byte[17];
            pl[16] = 2;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opPl, pl, 17, out, 1), "i1585: vis=2");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opRm, new byte[11], 11, out, 1), "i1585: rm short");
            check(!Mc264ServerPolicy.hasAnyBossBar(), "i1585: idle");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static byte[] encodeGeListenHc(int slot, long key, int dim, double x, double y, double z, float r, int flags) {
        byte[] b = new byte[48];
        HostCallCodec.putLe32(b, 0, slot);
        HostCallCodec.putLe64(b, 4, key);
        HostCallCodec.putLe32(b, 12, dim);
        HostCallCodec.putLe64(b, 16, Double.doubleToRawLongBits(x));
        HostCallCodec.putLe64(b, 24, Double.doubleToRawLongBits(y));
        HostCallCodec.putLe64(b, 32, Double.doubleToRawLongBits(z));
        HostCallCodec.putLe32(b, 40, Float.floatToRawIntBits(r));
        HostCallCodec.putLe32(b, 44, flags);
        return b;
    }

    private static void testIssue1821PlayerDisplayName() {
        Mc264ServerPolicy.reset();
        try {
            byte[] req = new byte[12];
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_PLAYER_DISPLAY_NAME, req, 11, out, 1),
                "i1821: short hdr");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_PLAYER_DISPLAY_NAME, req, 12, out, 0),
                "i1821: small out");
            HostCallCodec.putLe32(req, 0, ServerPolicyCodec.MAX_MOD_SLOTS);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_PLAYER_DISPLAY_NAME, req, 12, out, 1),
                "i1821: bad slot");
            HostCallCodec.putLe32(req, 0, 1);
            HostCallCodec.putLe32(req, 4, 7);
            req[10] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_PLAYER_DISPLAY_NAME, req, 12, out, 1),
                "i1821: nonzero pad");
            req[10] = 0;
            req[8] = 3;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_PLAYER_DISPLAY_NAME, req, 12, out, 1),
                "i1821: len mismatch");
            req[8] = 0;
            out[0] = 9;
            checkEq(1,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_PLAYER_DISPLAY_NAME, req, 12, out, 1),
                "i1821: null adapter ok=0");
            checkEq(0, out[0], "i1821: null adapter out=0");

            // JSON validation rejects bad UTF-8, NUL, oversized, malformed, and click_event.
            check(Mc264ServerPolicy.parsePlayerDisplayNameJson(null, null, new byte[] { (byte) 0xFF }, 0, 1) == null, "i1821: bad utf8");
            check(Mc264ServerPolicy.parsePlayerDisplayNameJson(null, null, new byte[2049], 0, 2049) == null, "i1821: >2048");
            byte[] badJson = "{nope".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            check(Mc264ServerPolicy.parsePlayerDisplayNameJson(null, null, badJson, 0, badJson.length) == null, "i1821: bad json");
            byte[] clickJson = "{\"text\":\"Bob\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op a\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            check(Mc264ServerPolicy.parsePlayerDisplayNameJson(null, null, clickJson, 0, clickJson.length) == null, "i1821: click_event rejected");
            byte[] nulJson = "{\"text\":\"a\0b\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            check(Mc264ServerPolicy.parsePlayerDisplayNameJson(null, null, nulJson, 0, nulJson.length) == null, "i1821: raw nul rejected");

            boolean hasCodec = false;
            try {
                Class.forName("io.netty.handler.codec.DecoderException", false, Mc264PillarOPr1Test.class.getClassLoader());
                Class.forName("org.slf4j.LoggerFactory", false, Mc264PillarOPr1Test.class.getClassLoader());
                hasCodec = true;
            } catch (ClassNotFoundException ignored) {}
            if (hasCodec) {
                net.minecraft.SharedConstants.tryDetectVersion();
                net.minecraft.server.Bootstrap.bootStrap();
                byte[] okJson = "{\"text\":\"[VIP] Shadow\",\"color\":\"aqua\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                net.minecraft.network.chat.Component parsed =
                    Mc264ServerPolicy.parsePlayerDisplayNameJson(null, null, okJson, 0, okJson.length);
                check(parsed != null && "[VIP] Shadow".equals(parsed.getString()), "i1821: valid json parsed");
                byte[] escNul = "{\"text\":\"a\\u0000b\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                check(Mc264ServerPolicy.parsePlayerDisplayNameJson(null, null, escNul, 0, escNul.length) == null, "i1821: escaped nul rejected");
                // #1873: classifyPrecipPlace on real 26.4.1 BlockStates.
                checkEq(HostCoreRuntime.PRECIP_PLACE_ICE,
                    Mc264ServerPolicy.classifyPrecipPlace(net.minecraft.world.level.block.Blocks.ICE.defaultBlockState()),
                    "i1873: ice -> (0, 0)");
                checkEq((1 << 8) | HostCoreRuntime.PRECIP_PLACE_SNOW,
                    Mc264ServerPolicy.classifyPrecipPlace(net.minecraft.world.level.block.Blocks.SNOW.defaultBlockState()),
                    "i1873: snow default -> (1, 1)");
                checkEq((5 << 8) | HostCoreRuntime.PRECIP_PLACE_SNOW,
                    Mc264ServerPolicy.classifyPrecipPlace(
                        net.minecraft.world.level.block.Blocks.SNOW.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, Integer.valueOf(5))),
                    "i1873: snow 5 -> (1, 5)");
                checkEq((8 << 8) | HostCoreRuntime.PRECIP_PLACE_SNOW,
                    Mc264ServerPolicy.classifyPrecipPlace(
                        net.minecraft.world.level.block.Blocks.SNOW.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, Integer.valueOf(8))),
                    "i1873: snow 8 -> (1, 8)");
                checkEq(-1,
                    Mc264ServerPolicy.classifyPrecipPlace(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()),
                    "i1873: stone -> -1");
                // #1915: classifyPortalKind & resolvePortalTargetDim on real 26.4.1 portal blocks.
                checkEq(HostCoreRuntime.PORTAL_KIND_OTHER, Mc264ServerPolicy.classifyPortalKind(null), "i1915: null -> OTHER");
                checkEq(HostCoreRuntime.PORTAL_KIND_NETHER,
                    Mc264ServerPolicy.classifyPortalKind(new net.minecraft.world.entity.PortalProcessor(
                        (net.minecraft.world.level.block.Portal) net.minecraft.world.level.block.Blocks.NETHER_PORTAL, BlockPos.ZERO)),
                    "i1915: nether portal");
                checkEq(HostCoreRuntime.PORTAL_KIND_END,
                    Mc264ServerPolicy.classifyPortalKind(new net.minecraft.world.entity.PortalProcessor(
                        (net.minecraft.world.level.block.Portal) net.minecraft.world.level.block.Blocks.END_PORTAL, BlockPos.ZERO)),
                    "i1915: end portal");
                checkEq(HostCoreRuntime.PORTAL_KIND_END_GATEWAY,
                    Mc264ServerPolicy.classifyPortalKind(new net.minecraft.world.entity.PortalProcessor(
                        (net.minecraft.world.level.block.Portal) net.minecraft.world.level.block.Blocks.END_GATEWAY, BlockPos.ZERO)),
                    "i1915: end gateway");
                checkEq(-1, Mc264ServerPolicy.resolvePortalTargetDim(Level.OVERWORLD, null, HostCoreRuntime.PORTAL_KIND_NETHER, 0), "i1915: ow->nether");
                checkEq(0, Mc264ServerPolicy.resolvePortalTargetDim(Level.NETHER, null, HostCoreRuntime.PORTAL_KIND_NETHER, -1), "i1915: nether->ow");
                checkEq(1, Mc264ServerPolicy.resolvePortalTargetDim(Level.OVERWORLD, null, HostCoreRuntime.PORTAL_KIND_END, 0), "i1915: ow->end");
                checkEq(0, Mc264ServerPolicy.resolvePortalTargetDim(Level.END, Level.OVERWORLD, HostCoreRuntime.PORTAL_KIND_END, 1), "i1915: end->ow");
                checkEq(1, Mc264ServerPolicy.resolvePortalTargetDim(Level.END, null, HostCoreRuntime.PORTAL_KIND_END_GATEWAY, 1), "i1915: gateway same dim");
                check(Mc264ServerPolicy.onPortalGetDestination(null, null, null) == null, "i1915: null guard");
                // #1927: null guards for .ContainerOpen entry points.
                Mc264ServerPolicy.onContainerIncrementOpeners(null, null, null, null, null);
                Mc264ServerPolicy.onContainerDecrementOpeners(null, null, null, null, null);
                Mc264ServerPolicy.onContainerRecheckOpeners(null, null, null, 2, 0);
                Mc264ServerPolicy.onContainerRecheckOpeners(null, null, null, 1, 1);
                Mc264ServerPolicy.onShulkerBoxStartOpen(null, null, 1);
                Mc264ServerPolicy.onShulkerBoxStopOpen(null, null, 0);
                // #1896: per-pos ItemStack copy isolation, slot clear, pos clear, and reset.
                long pk = BlockPos.asLong(10, 64, -20);
                var goldH = net.minecraft.core.registries.BuiltInRegistries.ITEM.wrapAsHolder(net.minecraft.world.item.Items.GOLD_INGOT);
                if (goldH instanceof net.minecraft.core.Holder.Reference<?> ref) {
                    ref.bindComponents(net.minecraft.core.component.DataComponentMap.EMPTY);
                }
                net.minecraft.world.item.ItemStack trophy = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GOLD_INGOT, 5);
                trophy.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Dragon Trophy"));
                check(Mc264ServerPolicy.putBlockPickItem(2, 0, pk, trophy), "i1896: put ok");
                check(Mc264ServerPolicy.hasAnyBlockPickItem(), "i1896: active");
                trophy.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Mutated"));
                net.minecraft.world.item.ItemStack got = Mc264ServerPolicy.lookupBlockPickItem(0, pk);
                check(got != null && got.getCount() == 1
                    && "Dragon Trophy".equals(got.getHoverName().getString()), "i1896: defensive copy + count 1");
                got.setCount(9);
                checkEq(1, Mc264ServerPolicy.lookupBlockPickItem(0, pk).getCount(), "i1896: lookup returns fresh copy");
                Mc264ServerPolicy.clearSlot(3);
                check(Mc264ServerPolicy.lookupBlockPickItem(0, pk) != null, "i1896: other slot kept");
                Mc264ServerPolicy.clearSlot(2);
                check(!Mc264ServerPolicy.hasAnyBlockPickItem() && Mc264ServerPolicy.lookupBlockPickItem(0, pk) == null,
                    "i1896: owner slot cleared");
                check(Mc264ServerPolicy.putBlockPickItem(1, 0, pk, trophy), "i1896: re-put");
                Mc264ServerPolicy.clearBlockPickItem(0, pk);
                check(!Mc264ServerPolicy.hasAnyBlockPickItem(), "i1896: pos cleared");
                check(Mc264ServerPolicy.putBlockPickItem(1, 0, pk, trophy), "i1896: re-put 2");
                Mc264ServerPolicy.reset();
                check(!Mc264ServerPolicy.hasAnyBlockPickItem(), "i1896: reset cleared");

            }

            // Highest active slot wins, clearSlot restores lower slot, onPlayerLeave & stop clear.
            java.util.UUID u1 = java.util.UUID.fromString("18211821-0000-4000-8000-000000000001");
            java.util.UUID u2 = java.util.UUID.fromString("18211821-0000-4000-8000-000000000002");
            check(!Mc264ServerPolicy.hasAnyPlayerDisplayName(), "i1821: idle false");
            net.minecraft.network.chat.Component c1 = net.minecraft.network.chat.Component.literal("Nick1");
            net.minecraft.network.chat.Component c5 = net.minecraft.network.chat.Component.literal("Nick5");
            net.minecraft.network.chat.Component c3 = net.minecraft.network.chat.Component.literal("Nick3");
            check(Mc264ServerPolicy.setPlayerDisplayNameForUuid(u1, 1, c1), "i1821: slot1");
            check(Mc264ServerPolicy.setPlayerDisplayNameForUuid(u1, 5, c5), "i1821: slot5");
            check(Mc264ServerPolicy.setPlayerDisplayNameForUuid(u1, 3, c3), "i1821: slot3");
            check(Mc264ServerPolicy.hasAnyPlayerDisplayName(), "i1821: active true");
            check("Nick5".equals(Mc264ServerPolicy.getPlayerDisplayNameOverride(u1).getString()), "i1821: highest slot5 wins");
            check(Mc264ServerPolicy.getPlayerDisplayNameOverride(u2) == null, "i1821: other player untouched");
            Mc264ServerPolicy.clearSlot(5);
            check("Nick3".equals(Mc264ServerPolicy.getPlayerDisplayNameOverride(u1).getString()), "i1821: clearSlot 5 -> slot3");
            check(Mc264ServerPolicy.setPlayerDisplayNameForUuid(u1, 3, null), "i1821: clear slot3");
            check("Nick1".equals(Mc264ServerPolicy.getPlayerDisplayNameOverride(u1).getString()), "i1821: slot1 restored");
            check(Mc264ServerPolicy.filterPlayerDisplayName(c1, null) == c1, "i1821: null player passthrough");
            check(Mc264ServerPolicy.filterTabListDisplayName(null, null) == null, "i1821: null sp passthrough");
            Mc264ServerPolicy.onPlayerLeave(u1);
            check(!Mc264ServerPolicy.hasAnyPlayerDisplayName(), "i1821: leave clears");
            check(Mc264ServerPolicy.setPlayerDisplayNameForUuid(u2, 2, c1), "i1821: u2 slot2");
            Mc264ServerPolicy.onBeforeServerStop(null, null);
            check(!Mc264ServerPolicy.hasAnyPlayerDisplayName(), "i1821: stop clears");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1892CommandArgEntities() {
        Mc264Brigadier.clearActiveServerContexts();
        try {
            checkEq(944, ServerPolicyCodec.SYNC_OP_COMMAND_ARG_ENTITIES, "i1892: sync op");
            check(ServerPolicyCodec.isValidCommandArgName("player"), "i1892: valid name");
            check(!ServerPolicyCodec.isValidCommandArgName(""), "i1892: empty invalid");
            check(!ServerPolicyCodec.isValidCommandArgName("a\nb"), "i1892: C0 invalid");
            check(!ServerPolicyCodec.isValidCommandArgName("a\u007Fb"), "i1892: DEL invalid");
            check(!ServerPolicyCodec.isValidCommandArgName("a\u0085b"), "i1892: C1 invalid");

            byte[] req = new byte[] { 1, 0, 0, 0, 'p' };
            byte[] out = new byte[64];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_COMMAND_ARG_ENTITIES, req, 3, out, 64),
                "i1892: short hdr");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_COMMAND_ARG_ENTITIES, req, 5, out, 11),
                "i1892: small out");
            req[2] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_COMMAND_ARG_ENTITIES, req, 5, out, 64),
                "i1892: nonzero pad");
            req[2] = 0;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_COMMAND_ARG_ENTITIES, req, 4, out, 64),
                "i1892: len mismatch");
            checkEq(12,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_COMMAND_ARG_ENTITIES, req, 5, out, 64),
                "i1892: null adapter 12B");
            checkEq(-1L, HostCallCodec.getLe64(out, 0), "i1892: null adapter total=-1");
            checkEq(0, HostCallCodec.getLe32(out, 8), "i1892: null adapter copied=0");

            // Outside .CommandExec -> -1; empty list -> 0.
            checkEq(12, Mc264Brigadier.resolveCommandArgEntities(null, "target", out, 64), "i1892: null ctx 12B");
            checkEq(-1L, HostCallCodec.getLe64(out, 0), "i1892: null ctx total=-1");
            checkEq(12, Mc264Brigadier.encodeCommandArgEntities(java.util.List.of(), out, 64), "i1892: empty 12B");
            checkEq(0L, HostCallCodec.getLe64(out, 0), "i1892: empty total=0");

            // Non-EntitySelector arg and unknown arg on a real Brigadier CommandContext -> -1, plus nested push/pop.
            var range = com.mojang.brigadier.context.StringRange.between(0, 3);
            var ctx1 = new com.mojang.brigadier.context.CommandContext<net.minecraft.commands.CommandSourceStack>(
                null, "foo 5",
                java.util.Map.of("count", new com.mojang.brigadier.context.ParsedArgument<>(0, 1, Integer.valueOf(5))),
                null, null, java.util.List.of(), range, null, null, false);
            var ctx2 = new com.mojang.brigadier.context.CommandContext<net.minecraft.commands.CommandSourceStack>(
                null, "bar", java.util.Map.of(), null, null, java.util.List.of(), range, null, null, false);
            Mc264Brigadier.pushServerContext(ctx1);
            Mc264Brigadier.pushServerContext(ctx2);
            check(Mc264Brigadier.currentServerContext() == ctx2, "i1892: nested top is ctx2");
            Mc264Brigadier.popServerContext();
            check(Mc264Brigadier.currentServerContext() == ctx1, "i1892: popped back to ctx1");
            checkEq(12, Mc264Brigadier.resolveCommandArgEntities(ctx1, "missing", out, 64), "i1892: missing 12B");
            checkEq(-1L, HostCallCodec.getLe64(out, 0), "i1892: missing -> -1");
            checkEq(12, Mc264Brigadier.resolveCommandArgEntities(ctx1, "count", out, 64), "i1892: non-selector 12B");
            checkEq(-1L, HostCallCodec.getLe64(out, 0), "i1892: non-selector -> -1");
            Mc264ServerPolicy.reset();
            check(Mc264Brigadier.currentServerContext() == null, "i1892: reset clears stack");
        } finally {
            Mc264Brigadier.clearActiveServerContexts();
        }
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code WeatherData.<clinit>}. */
    private static final class WeatherTimersRuntimeChecks {
        static void run() {
            byte[] out = new byte[16];
            var wd = new net.minecraft.world.level.saveddata.WeatherData(300, 2400, 900, true, true);
            checkEq(16, Mc264ServerPolicy.encodeWeatherTimers(wd, out), "i1917 rt: WeatherData 16B");
            checkEq(1, out[0], "i1917 rt: present");
            checkEq(1, out[1], "i1917 rt: raining");
            checkEq(1, out[2], "i1917 rt: thundering");
            checkEq(0, out[3], "i1917 rt: pad 0");
            checkEq(300, HostCallCodec.getLe32(out, 4), "i1917 rt: clear");
            checkEq(2400, HostCallCodec.getLe32(out, 8), "i1917 rt: rain");
            checkEq(900, HostCallCodec.getLe32(out, 12), "i1917 rt: thunder");
        }
    }

    private static void testIssue1863DragonKilledBefore() {
        byte[] out = new byte[1];
        checkEq(943, ServerPolicyCodec.SYNC_OP_DRAGON_KILLED_BEFORE, "i1863: sync op");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_DRAGON_KILLED_BEFORE, new byte[1], 1, out, 1),
            "i1863: non-empty req rejected");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_DRAGON_KILLED_BEFORE, new byte[0], 0, out, 0),
            "i1863: small out");
        out[0] = 9;
        checkEq(1,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_DRAGON_KILLED_BEFORE, null, 0, out, 1),
            "i1863: null adapter 1B");
        checkEq(0, out[0], "i1863: null adapter -> None (0)");
        checkEq(0, Mc264ServerPolicy.encodeDragonKilledBefore(null), "i1863: null fight -> 0");

        // #1970: SYNC_OP_PLAYER_STAT (951, server-only, read-only): 16 B -> 4 B (i32 LE).
        byte[] psReq = new byte[16];
        byte[] psOut = new byte[4];
        checkEq(951, ServerPolicyCodec.SYNC_OP_PLAYER_STAT, "i1970: sync op");
        checkEq(16, ServerPolicyCodec.PLAYER_STAT_REQ_BYTES, "i1970: req bytes");
        checkEq(4, ServerPolicyCodec.PLAYER_STAT_RESP_BYTES, "i1970: resp bytes");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_STAT, null, 16, psOut, 4),
            "i1970: null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_STAT, psReq, 15, psOut, 4),
            "i1970: short in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_STAT, new byte[17], 17, psOut, 4),
            "i1970: long in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_STAT, psReq, 16, psOut, 3),
            "i1970: small outCap");
        psReq[5] = 1;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_STAT, psReq, 16, psOut, 4),
            "i1970: nonzero pad rejected");
        psReq[5] = 0;
        HostCallCodec.putLe32(psReq, 0, 7);
        psReq[4] = 0;
        HostCallCodec.putLe64(psReq, 8, 12345L);
        HostCallCodec.putLe32(psOut, 0, 99);
        checkEq(4,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_STAT, psReq, 16, psOut, 4),
            "i1970: null adapter returns 4 B");
        checkEq(0, HostCallCodec.getLe32(psOut, 0), "i1970: null adapter writes 0");
        checkEq(7, com.marrow.hostcore.PlayerOpsCodec.STAT_ENTITY_KILLED, "i1983: STAT_ENTITY_KILLED");
        checkEq(8, com.marrow.hostcore.PlayerOpsCodec.STAT_ENTITY_KILLED_BY, "i1983: STAT_ENTITY_KILLED_BY");
        checkEq(8, com.marrow.hostcore.PlayerOpsCodec.STAT_TYPE_MAX, "i1983: STAT_TYPE_MAX");
        psReq[4] = 9;
        HostCallCodec.putLe32(psOut, 0, 77);
        checkEq(4,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_STAT, psReq, 16, psOut, 4),
            "i1983: stat_type 9 returns 4 B");
        checkEq(0, HostCallCodec.getLe32(psOut, 0), "i1983: stat_type 9 writes 0");
        // #2181: SYNC_OP_PLAYER_TRACKS_CHUNK (958, server-only, read-only): 16 B -> 1 B bool.
        byte[] ptcIn = new byte[16];
        byte[] ptcOut = new byte[1];
        checkEq(958, ServerPolicyCodec.SYNC_OP_PLAYER_TRACKS_CHUNK, "i2181: sync op");
        checkEq(16, ServerPolicyCodec.PLAYER_TRACKS_CHUNK_REQ_BYTES, "i2181: req bytes");
        checkEq(1, ServerPolicyCodec.PLAYER_TRACKS_CHUNK_RESP_BYTES, "i2181: resp bytes");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_TRACKS_CHUNK, ptcIn, 15, ptcOut, 1),
            "i2181: short in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_TRACKS_CHUNK, ptcIn, 16, ptcOut, 0),
            "i2181: small outCap");
        HostCallCodec.putLe32(ptcIn, 0, 7);
        ptcOut[0] = 9;
        checkEq(1,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_TRACKS_CHUNK, ptcIn, 16, ptcOut, 1),
            "i2181: null adapter 1B");
        checkEq(0, ptcOut[0], "i2181: null adapter -> false");
        check(!Mc264Adapter.isPlayerTrackingChunk(null, null, 0, 0), "i2181: null level/player -> false");
        // Bytecode check: isPlayerTrackingChunk calls ChunkMap.isChunkTracked + isSyntheticPlayer (no getPlayers/getChunk/send),
        // and isLocalOwnerTrackingChunk + hcPlayerTracksChunk both share isPlayerTrackingChunk.
        try (java.io.InputStream is = Mc264Adapter.class.getResourceAsStream("Mc264Adapter.class")) {
            check(is != null, "i2181: Mc264Adapter.class readable");
            if (is != null) {
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean callsTracked = false, callsSynth = false, callsBad = false, ownerShares = false, ownerGetsList = false;
                for (java.lang.classfile.MethodModel mm : cm.methods()) {
                    String name = mm.methodName().stringValue();
                    if (name.equals("isPlayerTrackingChunk")) {
                        for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                            if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                String mn = inv.name().stringValue();
                                if (mn.equals("isChunkTracked")) callsTracked = true;
                                if (mn.equals("isSyntheticPlayer")) callsSynth = true;
                                if (mn.equals("getPlayers") || mn.equals("getChunk") || mn.equals("send")) callsBad = true;
                            }
                        }
                    } else if (name.equals("isLocalOwnerTrackingChunk")) {
                        for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                            if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                String mn = inv.name().stringValue();
                                if (mn.equals("isPlayerTrackingChunk")) ownerShares = true;
                                if (mn.equals("getPlayers")) ownerGetsList = true;
                            }
                        }
                    }
                }
                check(callsTracked && callsSynth && !callsBad,
                    "i2181: isPlayerTrackingChunk uses ChunkMap.isChunkTracked + isSyntheticPlayer without getPlayers/getChunk/send");
                check(ownerShares && !ownerGetsList,
                    "i2181: isLocalOwnerTrackingChunk shares isPlayerTrackingChunk without allocating getPlayers list");
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
        // #2154: SYNC_OP_PLAYER_KNOWN_MOVEMENT (957, server-only, read-only): 4 B -> 1 B (0) or 32 B.
        byte[] kmIn = new byte[4];
        byte[] kmOut = new byte[32];
        checkEq(957, ServerPolicyCodec.SYNC_OP_PLAYER_KNOWN_MOVEMENT, "i2154: sync op");
        checkEq(4, ServerPolicyCodec.PLAYER_KNOWN_MOVEMENT_REQ_BYTES, "i2154: req bytes");
        checkEq(32, ServerPolicyCodec.PLAYER_KNOWN_MOVEMENT_RESP_BYTES, "i2154: resp bytes");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_KNOWN_MOVEMENT, kmIn, 3, kmOut, 32),
            "i2154: short in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_KNOWN_MOVEMENT, kmIn, 4, kmOut, 31),
            "i2154: small outCap");
        HostCallCodec.putLe32(kmIn, 0, 7);
        kmOut[0] = 9;
        checkEq(1,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_KNOWN_MOVEMENT, kmIn, 4, kmOut, 32),
            "i2154: null adapter 1B");
        checkEq(0, kmOut[0], "i2154: null adapter -> None");
        checkEq(1, Mc264ServerPolicy.encodePlayerKnownMovement(null, kmOut), "i2154: null Vec3 -> None");
        checkEq(1, Mc264ServerPolicy.encodePlayerKnownMovement(new net.minecraft.world.phys.Vec3(Double.NaN, 0.0, 0.0), kmOut),
            "i2154: NaN -> None");
        checkEq(1, Mc264ServerPolicy.encodePlayerKnownMovement(new net.minecraft.world.phys.Vec3(0.0, Double.NEGATIVE_INFINITY, 0.0), kmOut),
            "i2154: -Inf -> None");
        java.util.Arrays.fill(kmOut, (byte) 0x7F);
        checkEq(32, Mc264ServerPolicy.encodePlayerKnownMovement(new net.minecraft.world.phys.Vec3(0.25, -0.0784, 0.5), kmOut),
            "i2154: encode 32B");
        checkEq(1, kmOut[0], "i2154: present=1");
        checkEq(0, kmOut[1] | kmOut[2] | kmOut[3] | kmOut[4] | kmOut[5] | kmOut[6] | kmOut[7], "i2154: pad zero");
        checkEq(Double.doubleToRawLongBits(0.25), HostCallCodec.getLe64(kmOut, 8), "i2154: vx");
        checkEq(Double.doubleToRawLongBits(-0.0784), HostCallCodec.getLe64(kmOut, 16), "i2154: vy");
        checkEq(Double.doubleToRawLongBits(0.5), HostCallCodec.getLe64(kmOut, 24), "i2154: vz");
        try (java.io.InputStream is = Mc264ServerPolicy.class.getResourceAsStream("Mc264ServerPolicy.class")) {
            if (is != null) {
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean callsKnown = false;
                boolean callsSynth = false;
                boolean callsDelta = false;
                for (java.lang.classfile.MethodModel mm : cm.methods()) {
                    if (!mm.methodName().equalsString("hcPlayerKnownMovement")) continue;
                    for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            String mn = inv.name().stringValue();
                            if (mn.equals("getKnownMovement")) callsKnown = true;
                            if (mn.equals("isSyntheticPlayer")) callsSynth = true;
                            if (mn.equals("getDeltaMovement")) callsDelta = true;
                        }
                    }
                }
                check(callsKnown && callsSynth && !callsDelta,
                    "i2154: hcPlayerKnownMovement calls getKnownMovement + isSyntheticPlayer (not getDeltaMovement)");
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
        // #2376: SYNC_OP_PLAYER_MOVEMENT_SAMPLE (961, server-only, read-only): 4 B -> 1 B (0) or 48 B.
        byte[] msIn = new byte[4];
        byte[] msOut = new byte[48];
        checkEq(961, ServerPolicyCodec.SYNC_OP_PLAYER_MOVEMENT_SAMPLE, "i2376: sync op");
        checkEq(4, ServerPolicyCodec.PLAYER_MOVEMENT_SAMPLE_REQ_BYTES, "i2376: req bytes");
        checkEq(48, ServerPolicyCodec.PLAYER_MOVEMENT_SAMPLE_RESP_BYTES, "i2376: resp bytes");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_MOVEMENT_SAMPLE, msIn, 3, msOut, 48),
            "i2376: short in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_MOVEMENT_SAMPLE, msIn, 4, msOut, 47),
            "i2376: small outCap");
        HostCallCodec.putLe32(msIn, 0, 7);
        msOut[0] = 9;
        checkEq(1,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_MOVEMENT_SAMPLE, msIn, 4, msOut, 48),
            "i2376: null adapter 1B");
        checkEq(0, msOut[0], "i2376: null adapter -> None");
        checkEq(1, Mc264ServerPolicy.encodePlayerMovementSample(0, Double.NaN, 0.0, 0.0, 0.0f, 0.0f, 1L, msOut),
            "i2376: NaN x -> None");
        checkEq(1, Mc264ServerPolicy.encodePlayerMovementSample(0, 0.0, 0.0, 0.0, Float.POSITIVE_INFINITY, 0.0f, 1L, msOut),
            "i2376: +Inf yaw -> None");
        java.util.Arrays.fill(msOut, (byte) 0x7F);
        checkEq(48, Mc264ServerPolicy.encodePlayerMovementSample(-1, 12.5, 80.25, -34.75, 90.0f, -15.5f, -1L, msOut),
            "i2376: encode 48B");
        checkEq(1, msOut[0], "i2376: present=1");
        checkEq(0, msOut[1] | msOut[2] | msOut[3], "i2376: pad zero");
        checkEq(-1, HostCallCodec.getLe32(msOut, 4), "i2376: dim");
        checkEq(Double.doubleToRawLongBits(12.5), HostCallCodec.getLe64(msOut, 8), "i2376: x");
        checkEq(Double.doubleToRawLongBits(80.25), HostCallCodec.getLe64(msOut, 16), "i2376: y");
        checkEq(Double.doubleToRawLongBits(-34.75), HostCallCodec.getLe64(msOut, 24), "i2376: z");
        checkEq(Float.floatToRawIntBits(90.0f), HostCallCodec.getLe32(msOut, 32), "i2376: yaw");
        checkEq(Float.floatToRawIntBits(-15.5f), HostCallCodec.getLe32(msOut, 36), "i2376: pitch");
        checkEq(-1L, HostCallCodec.getLe64(msOut, 40), "i2376: discontinuities u64 max");
        java.util.UUID u2376 = new java.util.UUID(0x2376L, 1L);
        checkEq(0L, Mc264ServerPolicy.playerMoveDiscontinuities(u2376), "i2376: starts 0");
        checkEq(1L, Mc264ServerPolicy.recordPlayerMoveDiscontinuity(u2376), "i2376: bump 1");
        checkEq(2L, Mc264ServerPolicy.recordPlayerMoveDiscontinuity(u2376), "i2376: bump 2");
        Mc264ServerPolicy.onPlayerTeleport(null);
        Mc264ServerPolicy.onPlayerLeave(u2376);
        checkEq(0L, Mc264ServerPolicy.playerMoveDiscontinuities(u2376), "i2376: cleared on leave");
        checkEq(1L, Mc264ServerPolicy.recordPlayerMoveDiscontinuity(u2376), "i2376: bump after rejoin");
        Mc264ServerPolicy.reset();
        checkEq(0L, Mc264ServerPolicy.playerMoveDiscontinuities(u2376), "i2376: cleared on reset");
        // #2153: SYNC_OP_SWEEP_PLAYER (956, common, read-only): 32 B -> 1 B (0) or 32 B.
        byte[] swIn = new byte[32];
        byte[] swOut = new byte[32];
        checkEq(956, ServerPolicyCodec.SYNC_OP_SWEEP_PLAYER, "i2153: sync op");
        checkEq(32, ServerPolicyCodec.PLAYER_SWEEP_REQ_BYTES, "i2153: req bytes");
        checkEq(32, ServerPolicyCodec.PLAYER_SWEEP_RESP_BYTES, "i2153: resp bytes");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SWEEP_PLAYER, swIn, 31, swOut, 32),
            "i2153: short in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SWEEP_PLAYER, swIn, 32, swOut, 31),
            "i2153: small outCap");
        swIn[4] = 1;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SWEEP_PLAYER, swIn, 32, swOut, 32),
            "i2153: nonzero pad");
        swIn[4] = 0;
        HostCallCodec.putLe32(swIn, 0, 7);
        HostCallCodec.putLe64(swIn, 8, Double.doubleToRawLongBits(2.0));
        swOut[0] = 9;
        checkEq(1,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SWEEP_PLAYER, swIn, 32, swOut, 32),
            "i2153: null adapter 1B");
        checkEq(0, swOut[0], "i2153: null adapter -> None");
        check(Mc264ServerPolicy.isValidSweepDelta(8.0, -8.0, 0.0), "i2153: +-8.0 valid");
        check(!Mc264ServerPolicy.isValidSweepDelta(8.0001, 0.0, 0.0), "i2153: >8 invalid");
        check(!Mc264ServerPolicy.isValidSweepDelta(Double.NaN, 0.0, 0.0), "i2153: NaN invalid");
        check(!Mc264ServerPolicy.isValidSweepDelta(0.0, Double.POSITIVE_INFINITY, 0.0), "i2153: Inf invalid");
        // 1-block BlockCollisions margin: [5.2..15.2] touches x=16 (chunk 1), while [5.2..14.2] stays in chunk 0.
        check(!Mc264ServerPolicy.hasUnloadedSweepChunk(
            new net.minecraft.world.phys.AABB(5.2, 64.0, 5.2, 14.2, 65.8, 14.2),
            (cx, cz) -> cx == 0 && cz == 0), "i2153: interior chunk 0 loaded");
        check(Mc264ServerPolicy.hasUnloadedSweepChunk(
            new net.minecraft.world.phys.AABB(5.2, 64.0, 5.2, 15.2, 65.8, 14.2),
            (cx, cz) -> cx == 0 && cz == 0), "i2153: 1-block margin catches unloaded chunk 1");
        checkEq(ServerPolicyCodec.PLAYER_SWEEP_HIT_X_POS | ServerPolicyCodec.PLAYER_SWEEP_HIT_Y_NEG
                | ServerPolicyCodec.PLAYER_SWEEP_HIT_Z_NEG | ServerPolicyCodec.PLAYER_SWEEP_FLAG_UNLOADED
                | ServerPolicyCodec.PLAYER_SWEEP_HIT_BORDER,
            Mc264ServerPolicy.computeSweepFlags(2.0, -1.0, -3.0, 1.0, -0.5, -2.0, true, true),
            "i2153: flags +X -Y -Z unloaded border");
        checkEq(ServerPolicyCodec.PLAYER_SWEEP_HIT_X_NEG | ServerPolicyCodec.PLAYER_SWEEP_HIT_Y_POS
                | ServerPolicyCodec.PLAYER_SWEEP_HIT_Z_POS,
            Mc264ServerPolicy.computeSweepFlags(-2.0, 1.0, 3.0, -1.0, 0.5, 2.0, false, false),
            "i2153: flags -X +Y +Z");
        checkEq(32, Mc264ServerPolicy.encodePlayerSweep(1.5, -0.25, 0.0, ServerPolicyCodec.PLAYER_SWEEP_HIT_X_POS, swOut),
            "i2153: encode 32B");
        checkEq(1, swOut[0], "i2153: present=1");
        checkEq(ServerPolicyCodec.PLAYER_SWEEP_HIT_X_POS, HostCallCodec.getLe32(swOut, 4), "i2153: encoded flags");
        checkEq(Double.doubleToRawLongBits(1.5), HostCallCodec.getLe64(swOut, 8), "i2153: encoded dx");
        checkEq(1, Mc264ServerPolicy.encodePlayerSweep(Double.NaN, 0.0, 0.0, 0, swOut), "i2153: encode NaN -> None");
        checkEq(1, Mc264ServerPolicy.encodePlayerSweep(0.0, 0.0, 0.0, 0x100, swOut), "i2153: encode bad flag -> None");
        // Bytecode check: sweepPlayerBox delegates to Entity.collideBoundingBox and never moves the player.
        try (java.io.InputStream is = Mc264ServerPolicy.class.getResourceAsStream("Mc264ServerPolicy.class")) {
            check(is != null, "i2153: Mc264ServerPolicy.class readable");
            if (is != null) {
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean callsCollide = false;
                boolean callsEntityCols = false;
                boolean callsMutate = false;
                for (java.lang.classfile.MethodModel mm : cm.methods()) {
                    if (!mm.methodName().equalsString("sweepPlayerBox")) continue;
                    for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            String mn = inv.name().stringValue();
                            if (mn.equals("collideBoundingBox")) callsCollide = true;
                            if (mn.equals("getEntityCollisions")) callsEntityCols = true;
                            if (mn.equals("setPos") || mn.equals("move") || mn.equals("setBoundingBox")) callsMutate = true;
                        }
                    }
                }
                check(callsCollide && callsEntityCols && !callsMutate,
                    "i2153: sweepPlayerBox calls collideBoundingBox + getEntityCollisions without mutating player");
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
        // #2042: SYNC_OP_BLOCK_CHANGE_STATUS (954, common, read-only): 0 B -> 24 B.
        byte[] bcsOut = new byte[24];
        checkEq(954, ServerPolicyCodec.SYNC_OP_BLOCK_CHANGE_STATUS, "i2042: sync op");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_CHANGE_STATUS, new byte[1], 1, bcsOut, 24),
            "i2042: non-empty in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_CHANGE_STATUS, null, 0, bcsOut, 23),
            "i2042: small outCap");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_CHANGE_STATUS, null, 0, new byte[23], 24),
            "i2042: small out array");
        java.util.Arrays.fill(bcsOut, (byte) 0x7F);
        checkEq(24,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_CHANGE_STATUS, null, 0, bcsOut, 24),
            "i2042: null adapter 24B");
        checkEq(0L, HostCallCodec.getLe64(bcsOut, 0), "i2042: null adapter seq 0");
        checkEq(0L, HostCallCodec.getLe64(bcsOut, 8), "i2042: null adapter dropped 0");
        checkEq(0L, HostCallCodec.getLe64(bcsOut, 16), "i2042: null adapter epoch 0");
        // #2041: SYNC_OP_SERVER_TICK_STATE (953, server-only, read-only): 0 B -> 1 B (0) or 8 B.
        byte[] tsOut = new byte[8];
        checkEq(953, ServerPolicyCodec.SYNC_OP_SERVER_TICK_STATE, "i2041: sync op");
        checkEq(0, ServerPolicyCodec.SERVER_TICK_STATE_REQ_BYTES, "i2041: req bytes");
        checkEq(8, ServerPolicyCodec.SERVER_TICK_STATE_RESP_BYTES, "i2041: resp bytes");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SERVER_TICK_STATE, new byte[1], 1, tsOut, 8),
            "i2041: non-empty in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SERVER_TICK_STATE, null, 0, tsOut, 7),
            "i2041: small outCap");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SERVER_TICK_STATE, null, 0, new byte[7], 8),
            "i2041: small out array");
        tsOut[0] = 9;
        checkEq(1,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SERVER_TICK_STATE, null, 0, tsOut, 8),
            "i2041: null adapter 1B");
        checkEq(0, tsOut[0], "i2041: null adapter -> None");
        checkEq(1, Mc264ServerPolicy.encodeServerTickState(null, tsOut), "i2041: null manager 1B");
        checkEq(0, tsOut[0], "i2041: null manager -> None");
        checkEq(1, Mc264ServerPolicy.encodeServerTickStateRaw(true, false, false, false, Float.NaN, tsOut), "i2041: NaN -> None");
        checkEq(1, Mc264ServerPolicy.encodeServerTickStateRaw(true, false, false, false, 0.0f, tsOut), "i2041: 0 -> None");
        // Exercise real 26.4.1 TickRateManager: normal -> freeze -> step 2 (first & last!) -> frozen -> unfreeze.
        net.minecraft.world.TickRateManager trm = new net.minecraft.world.TickRateManager();
        trm.tick();
        checkEq(8, Mc264ServerPolicy.encodeTickRateManager(trm, false, tsOut), "i2041: normal 8B");
        checkEq(1, tsOut[0], "i2041: normal present");
        checkEq(ServerPolicyCodec.SERVER_TICK_FLAG_RUNS_NORMALLY, tsOut[1] & 0xFF, "i2041: normal flags");
        checkEq(0, tsOut[2] | tsOut[3], "i2041: pad zero");
        checkEq(Float.floatToRawIntBits(20.0f), HostCallCodec.getLe32(tsOut, 4), "i2041: default 20 TPS");
        trm.setFrozen(true);
        trm.tick();
        checkEq(8, Mc264ServerPolicy.encodeTickRateManager(trm, false, tsOut), "i2041: frozen 8B");
        checkEq(ServerPolicyCodec.SERVER_TICK_FLAG_FROZEN, tsOut[1] & 0xFF, "i2041: frozen idle flags");
        trm.setFrozenTicksToRun(2);
        trm.tick(); // first step (frozenTicksToRun: 2 -> 1, runGameElements: true)
        checkEq(8, Mc264ServerPolicy.encodeTickRateManager(trm, false, tsOut), "i2041: step 1/2 8B");
        int stepFlags = ServerPolicyCodec.SERVER_TICK_FLAG_RUNS_NORMALLY
            | ServerPolicyCodec.SERVER_TICK_FLAG_FROZEN
            | ServerPolicyCodec.SERVER_TICK_FLAG_STEPPING;
        checkEq(stepFlags, tsOut[1] & 0xFF, "i2041: step 1/2 runs_normally + frozen + stepping");
        trm.tick(); // last step (frozenTicksToRun: 1 -> 0, runGameElements: true)
        checkEq(8, Mc264ServerPolicy.encodeTickRateManager(trm, false, tsOut), "i2041: step 2/2 8B");
        checkEq(stepFlags, tsOut[1] & 0xFF, "i2041: step 2/2 (last) runs_normally + frozen + stepping");
        trm.tick(); // back to frozen idle
        checkEq(8, Mc264ServerPolicy.encodeTickRateManager(trm, false, tsOut), "i2041: post-step frozen 8B");
        checkEq(ServerPolicyCodec.SERVER_TICK_FLAG_FROZEN, tsOut[1] & 0xFF, "i2041: post-step frozen flags");
        trm.setFrozen(false);
        trm.setTickRate(10.0f);
        trm.tick();
        checkEq(8, Mc264ServerPolicy.encodeTickRateManager(trm, true, tsOut), "i2041: sprint 8B");
        checkEq(ServerPolicyCodec.SERVER_TICK_FLAG_RUNS_NORMALLY | ServerPolicyCodec.SERVER_TICK_FLAG_SPRINTING,
            tsOut[1] & 0xFF, "i2041: sprint flags");
        checkEq(Float.floatToRawIntBits(10.0f), HostCallCodec.getLe32(tsOut, 4), "i2041: 10 TPS");
        // #1917: SYNC_OP_WEATHER_TIMERS (947, server-only, read-only): 4 B -> 1 B (0) or 16 B.
        byte[] wtReq = new byte[4];
        byte[] wtOut = new byte[16];
        checkEq(947, ServerPolicyCodec.SYNC_OP_WEATHER_TIMERS, "i1917: sync op");
        checkEq(4, ServerPolicyCodec.WEATHER_TIMERS_REQ_BYTES, "i1917: req bytes");
        checkEq(16, ServerPolicyCodec.WEATHER_TIMERS_RESP_BYTES, "i1917: resp bytes");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_WEATHER_TIMERS, null, 4, wtOut, 16),
            "i1917: null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_WEATHER_TIMERS, wtReq, 3, wtOut, 16),
            "i1917: short in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_WEATHER_TIMERS, new byte[5], 5, wtOut, 16),
            "i1917: long in");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_WEATHER_TIMERS, wtReq, 4, wtOut, 15),
            "i1917: small outCap");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_WEATHER_TIMERS, wtReq, 4, new byte[15], 16),
            "i1917: small out array");
        wtOut[0] = 9;
        checkEq(1,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_WEATHER_TIMERS, wtReq, 4, wtOut, 16),
            "i1917: null adapter 1B");
        checkEq(0, wtOut[0], "i1917: null adapter -> None");
        wtOut[0] = 9;
        checkEq(1, Mc264ServerPolicy.encodeWeatherTimers(null, wtOut), "i1917: null WeatherData 1B");
        checkEq(0, wtOut[0], "i1917: null WeatherData -> None");
        wtOut[3] = 7;
        checkEq(16, Mc264ServerPolicy.encodeWeatherTimersRaw(-5, 1200, -1, true, false, wtOut), "i1917: raw 16B");
        checkEq(1, wtOut[0], "i1917: present");
        checkEq(1, wtOut[1], "i1917: raining");
        checkEq(0, wtOut[2], "i1917: not thundering");
        checkEq(0, wtOut[3], "i1917: pad zero");
        checkEq(0, HostCallCodec.getLe32(wtOut, 4), "i1917: clear clamped to 0");
        checkEq(1200, HostCallCodec.getLe32(wtOut, 8), "i1917: rain 1200");
        checkEq(0, HostCallCodec.getLe32(wtOut, 12), "i1917: thunder clamped to 0");
        try {
            Class.forName("org.apache.commons.lang3.StringEscapeUtils");
            WeatherTimersRuntimeChecks.run();
        } catch (ClassNotFoundException ignored) {
            // Compile-only 18-JAR CP: skip WeatherData.<clinit>.
        }

        // #1896: block_set_pick_item sync-op framing, null-adapter, and idle fast path.
        checkEq(945, ServerPolicyCodec.SYNC_OP_BLOCK_SET_PICK_ITEM, "i1896: sync op 945");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_SET_PICK_ITEM, new byte[31], 31, out, 1),
            "i1896: short req rejected");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_SET_PICK_ITEM, new byte[32], 32, out, 0),
            "i1896: small out rejected");
        byte[] badSlot = new byte[32];
        HostCallCodec.putLe32(badSlot, 0, ServerPolicyCodec.MAX_MOD_SLOTS);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_SET_PICK_ITEM, badSlot, 32, out, 1),
            "i1896: bad slot rejected");
        out[0] = 9;
        checkEq(1,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_SET_PICK_ITEM, new byte[32], 32, out, 1),
            "i1896: null adapter rc=1");
        checkEq(0, out[0], "i1896: null adapter false");
        check(!Mc264ServerPolicy.hasAnyBlockPickItem(), "i1896: initially idle");
        check(Mc264ServerPolicy.resolveBlockPickItem(null, null) == null, "i1896: null level null");

        // #4133: SYNC_OP_BLOCK_PICK_ITEM framing, encoder, and MBS1_BLOCK_PICK_ITEM_SET S2C round-trip.
        byte[] bpOut = new byte[16];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_PICK_ITEM, new byte[15], 15, bpOut, 16),
            "i4133: short req");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_PICK_ITEM, null, 16, bpOut, 16),
            "i4133: null req");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_PICK_ITEM, new byte[16], 16, bpOut, 15),
            "i4133: small out");
        checkEq(16,
            Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_PICK_ITEM, new byte[16], 16, bpOut, 16),
            "i4133: null adapter -> 16 B absent");
        checkEq(0, bpOut[0], "i4133: null adapter absent");
        checkEq(16, Mc264ServerPolicy.encodeBlockPickItemResp(bpOut, 0x1234_5678_9ABC_DEF0L, 42), "i4133: enc len");
        check(bpOut[0] == 1 && bpOut[1] == 0 && bpOut[2] == 0 && bpOut[3] == 0
            && HostCallCodec.getLe32(bpOut, 4) == 42
            && HostCallCodec.getLe64(bpOut, 8) == 0x1234_5678_9ABC_DEF0L, "i4133: enc payload");
        Mc264ServerPolicy.encodeBlockPickItemResp(bpOut, 0x1234L, com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID);
        checkEq(0, bpOut[0], "i4133: enc rejects META_ID_INVALID");
        long rpk = Mc264CollisionPolicy.packPos(7, 64, -9);
        byte[] fSet = Mc264ServerPolicy.encodeBlockPickItemFrame(3, 0, rpk, 0xCAFE_BABEL);
        checkEq(32, fSet.length, "i4133: MBS1 frame 32 B");
        check(Mc264CollisionPolicy.onClientPayload(null, fSet), "i4133: MBS1 set ok");
        check(Mc264ServerPolicy.lookupRemoteBlockPickItemHash(0, rpk) == 0xCAFE_BABEL, "i4133: remote lookup");
        check(!Mc264CollisionPolicy.onClientPayload(null, java.util.Arrays.copyOf(fSet, 31)), "i4133: MBS1 short rejected");
        check(!Mc264CollisionPolicy.onClientPayload(null,
            Mc264ServerPolicy.encodeBlockPickItemFrame(-1, 0, rpk, 0x11L)), "i4133: MBS1 bad slot rejected");
        check(!Mc264CollisionPolicy.onClientPayload(null,
            Mc264ServerPolicy.encodeBlockPickItemFrame(3, 0, rpk, HostCallCodec.CLIENT_RENDER_STACK_KEY_TAG | (2L << 20) | 9L)),
            "i4133: MBS1 render key rejected");
        Mc264ServerPolicy.clearRemoteBlockPickItemsForSlot(4);
        check(Mc264ServerPolicy.lookupRemoteBlockPickItemHash(0, rpk) == 0xCAFE_BABEL, "i4133: other slot kept");
        Mc264ServerPolicy.clearRemoteBlockPickItemsForSlot(3);
        check(Mc264ServerPolicy.lookupRemoteBlockPickItemHash(0, rpk) == 0L, "i4133: owner slot cleared");
        check(Mc264CollisionPolicy.onClientPayload(null, fSet), "i4133: MBS1 re-set");
        check(Mc264CollisionPolicy.onClientPayload(null,
            Mc264ServerPolicy.encodeBlockPickItemFrame(0, 0, rpk, 0L)), "i4133: MBS1 clear");
        check(Mc264ServerPolicy.lookupRemoteBlockPickItemHash(0, rpk) == 0L, "i4133: cleared by 0 hash");
        check(Mc264CollisionPolicy.onClientPayload(null, fSet), "i4133: MBS1 re-set 2");
        Mc264ServerPolicy.resetRemoteClient();
        check(Mc264ServerPolicy.lookupRemoteBlockPickItemHash(0, rpk) == 0L, "i4133: resetRemoteClient cleared");
    }

    private static void testIssue1789MinecartMaxSpeed() {
        Mc264ServerPolicy.reset();
        try {
            check(com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(0.0f), "i1789: 0.0 valid");
            check(com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(-0.0f), "i1789: -0.0 valid");
            check(com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(4.0f), "i1789: 4.0 valid");
            check(com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(10.0f), "i1898: 10.0 valid");
            check(com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(-1.0f), "i1789: neg clear valid");
            check(!com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(10.01f), "i1898: >10.0 invalid");
            check(!com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(Float.NaN), "i1789: NaN invalid");
            check(!com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(Float.POSITIVE_INFINITY), "i1789: +Inf invalid");
            check(!com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(Float.NEGATIVE_INFINITY), "i1789: -Inf invalid");

            // Wire validation via Mc264EntityCombat.handleSyncCall.
            byte[] req = new byte[16];
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264EntityCombat.handleSyncCall(null, null, com.marrow.hostcore.CombatEntityCodec.SYNC_OP_SET_MINECART_MAX_SPEED, req, 15, out, 1),
                "i1789: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264EntityCombat.handleSyncCall(null, null, com.marrow.hostcore.CombatEntityCodec.SYNC_OP_SET_MINECART_MAX_SPEED, req, 16, out, 0),
                "i1789: small out");
            HostCallCodec.putLe32(req, 0, ServerPolicyCodec.MAX_MOD_SLOTS);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264EntityCombat.handleSyncCall(null, null, com.marrow.hostcore.CombatEntityCodec.SYNC_OP_SET_MINECART_MAX_SPEED, req, 16, out, 1),
                "i1789: bad slot");
            HostCallCodec.putLe32(req, 0, 1);
            HostCallCodec.putLe64(req, 4, 0L);
            HostCallCodec.putLe32(req, 12, Float.floatToRawIntBits(1.0f));
            out[0] = 9;
            checkEq(1,
                Mc264EntityCombat.handleSyncCall(null, null, com.marrow.hostcore.CombatEntityCodec.SYNC_OP_SET_MINECART_MAX_SPEED, req, 16, out, 1),
                "i1789: ENTITY_NULL returns ok=0");
            checkEq(0, out[0], "i1789: ENTITY_NULL out=0");

            // Lowest active slot wins, water halving, invalid does not wipe prior, clearSlot, stop.
            Object k1 = new Object();
            Object k2 = new Object();
            check(!Mc264ServerPolicy.hasAnyMinecartMaxSpeed(), "i1789: idle false");
            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 1, 1.5f), "i1789: slot1 1.5");
            check(Mc264ServerPolicy.hasAnyMinecartMaxSpeed(), "i1789: active true");
            check(Mc264ServerPolicy.resolveMinecartMaxSpeedForKey(0.4, k1, false) == 1.5, "i1789: dry 1.5");
            check(Mc264ServerPolicy.resolveMinecartMaxSpeedForKey(0.2, k1, true) == 0.75, "i1789: water 0.75");
            check(Mc264ServerPolicy.resolveMinecartMaxSpeedForKey(0.4, k2, false) == 0.4, "i1789: other cart untouched");
            check(!Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 1, 10.5f), "i1898: >10 rejected");
            check(!Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 1, Float.NaN), "i1789: NaN rejected");
            check(Mc264ServerPolicy.resolveMinecartMaxSpeedForKey(0.4, k1, false) == 1.5, "i1789: prior preserved");

            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 2, 0.8f), "i1789: slot2 0.8");
            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 3, 2.0f), "i1789: slot3 2.0");
            check(Math.abs(Mc264ServerPolicy.resolveMinecartMaxSpeedForKey(0.4, k1, false) - 0.8) < 1e-6, "i1789: lowest 0.8 wins");
            Mc264ServerPolicy.clearSlot(2);
            check(Mc264ServerPolicy.resolveMinecartMaxSpeedForKey(0.4, k1, false) == 1.5, "i1789: clearSlot 2 -> 1.5");
            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 1, -1.0f), "i1789: clear slot1");
            check(Mc264ServerPolicy.resolveMinecartMaxSpeedForKey(0.4, k1, false) == 2.0, "i1789: slot3 2.0");
            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 3, -0.0f), "i1789: -0.0 sets 0.0");
            check(Mc264ServerPolicy.resolveMinecartMaxSpeedForKey(0.4, k1, false) == 0.0, "i1789: 0.0 stops cart");
            Mc264ServerPolicy.onBeforeServerStop(null, null);
            check(!Mc264ServerPolicy.hasAnyMinecartMaxSpeed(), "i1789: stop clears");
            check(Mc264ServerPolicy.filterMinecartMaxSpeed(0.4, null) == 0.4, "i1789: null behavior");

            // #1898: OldMinecartBehavior.moveAlongTrack Math.min(2.0, horizDist) cap scaling.
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeed(2.0, 5.0, null) == 2.0, "i1898: idle/null exact 2.0");
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 5.0, k1, false, true) == 2.0, "i1898: idle key exact 2.0");
            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 1, 2.0f), "i1898: set 2.0 (40 b/s)");
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 5.0, k2, false, true) == 2.0, "i1898: other cart exact 2.0");
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 5.0, k1, false, false) == 2.0, "i1898: 2.0 empty cap 2.0");
            check(Math.abs(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 5.0, k1, false, true) - (2.0 / 0.75)) < 1e-12, "i1898: 2.0 ridden cap 2.0/0.75");
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 1.2, k1, false, true) == 1.2, "i1898: below cap unchanged");
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 5.0, k1, true, true) == 2.0, "i1898: 2.0 in water (1.0 eff) stays 2.0");
            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 1, 4.0f), "i1898: set 4.0");
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 20.0, k1, false, false) == 4.0, "i1898: 4.0 empty cap 4.0");
            check(Math.abs(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 20.0, k1, true, true) - (2.0 / 0.75)) < 1e-12, "i1898: 4.0 water ridden cap 2.0/0.75");
            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 1, 10.0f), "i1898: set 10.0 (200 b/s)");
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 20.0, k1, false, false) == 10.0, "i1898: 10.0 empty cap 10.0");
            check(Math.abs(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 20.0, k1, false, true) - (10.0 / 0.75)) < 1e-12, "i1898: 10.0 ridden cap 10.0/0.75");
            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 1, 0.8f), "i1898: set 0.8");
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 5.0, k1, false, true) == 2.0, "i1898: 0.8 keeps vanilla 2.0");
            check(Mc264ServerPolicy.setMinecartMaxSpeedForKey(k1, null, 1, -1.0f), "i1898: clear");
            check(Mc264ServerPolicy.clampOldMinecartHorizontalSpeedForKey(2.0, 5.0, k1, false, true) == 2.0, "i1898: cleared back to 2.0");
            check(Mc264ServerPolicy.filterMinecartEntityMaxSpeed(0.2, null) == 0.2, "i1789: null cart");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1740PlaySoundToPlayer() {
        Mc264ServerPolicy.reset();
        try {
            // Flags validation.
            check(ServerPolicyCodec.isValidPlaySoundToPlayerFlags(0), "i1740: flags 0 valid");
            check(ServerPolicyCodec.isValidPlaySoundToPlayerFlags(com.marrow.hostcore.HostAbi.SOUND_UI_2D), "i1740: UI_2D valid");
            check(ServerPolicyCodec.isValidPlaySoundToPlayerFlags(com.marrow.hostcore.HostAbi.SOUND_SRC_PLAYERS), "i1740: SRC_PLAYERS valid");
            for (int ord = 0; ord < com.marrow.hostcore.HudPhaseCodec.SOUND_SOURCE_COUNT; ord++) {
                int fl = com.marrow.hostcore.HostAbi.SOUND_HAS_SOURCE
                    | (ord << com.marrow.hostcore.HostAbi.SOUND_SOURCE_SHIFT)
                    | com.marrow.hostcore.HostAbi.SOUND_UI_2D;
                check(ServerPolicyCodec.isValidPlaySoundToPlayerFlags(fl), "i1740: ord " + ord + " valid");
            }
            int badOrd = com.marrow.hostcore.HostAbi.SOUND_HAS_SOURCE | (11 << com.marrow.hostcore.HostAbi.SOUND_SOURCE_SHIFT);
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerFlags(badOrd), "i1740: ord 11 invalid");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerFlags(1 << com.marrow.hostcore.HostAbi.SOUND_SOURCE_SHIFT), "i1740: stray ord without HAS_SOURCE");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerFlags(1), "i1740: SOUND_LOOP rejected");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerFlags(2), "i1740: SOUND_UPDATE rejected");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerFlags(4), "i1740: SOUND_STOP rejected");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerFlags(0x8000), "i1740: high bit rejected");

            // Args validation.
            check(ServerPolicyCodec.isValidPlaySoundToPlayerArgs(0, 64, 0, 1.0f, 1.2f, 0), "i1740: basic valid");
            check(ServerPolicyCodec.isValidPlaySoundToPlayerArgs(0, 0, 0, 0.0f, 0.0f, 0), "i1740: zero vol/pitch valid");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerArgs(Double.NaN, 0, 0, 1.0f, 1.0f, 0), "i1740: NaN x");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerArgs(0, Double.POSITIVE_INFINITY, 0, 1.0f, 1.0f, 0), "i1740: Inf y");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerArgs(0, 0, 0, -0.1f, 1.0f, 0), "i1740: neg vol");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerArgs(0, 0, 0, 1.0f, -0.1f, 0), "i1740: neg pitch");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerArgs(0, 0, 0, Float.NaN, 1.0f, 0), "i1740: NaN vol");
            check(!ServerPolicyCodec.isValidPlaySoundToPlayerArgs(0, 0, 0, 1.0f, Float.POSITIVE_INFINITY, 0), "i1740: Inf pitch");

            // Wire validation via handleSyncCall (null adapter).
            byte[] req = new byte[48];
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAY_SOUND_TO_PLAYER, req, 47, out, 1),
                "i1740: short req");
            {
                byte[] wReq = new byte[12];
                byte[] wOut = new byte[] { 9 };
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_WORLD_WEATHER, wReq, 11, wOut, 1),
                    "eio37: weather short req");
                checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                    Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_WORLD_WEATHER, wReq, 12, wOut, 0),
                    "eio37: weather small out");
                wReq[4] = 3;
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_WORLD_WEATHER, wReq, 12, wOut, 1),
                    "eio37: weather bad kind");
                wReq[4] = 1;
                wReq[5] = 1;
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_WORLD_WEATHER, wReq, 12, wOut, 1),
                    "eio37: weather nonzero pad");
                wReq[5] = 0;
                HostCallCodec.putLe32(wReq, 8, 1_000_001);
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_WORLD_WEATHER, wReq, 12, wOut, 1),
                    "eio37: weather dur > 1M");
                HostCallCodec.putLe32(wReq, 8, 1200);
                checkEq(1,
                    Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_WORLD_WEATHER, wReq, 12, wOut, 1),
                    "eio37: weather null adapter -> 1B");
                checkEq(0, wOut[0], "eio37: weather null adapter -> false");
                checkEq(1200, Mc264ServerPolicy.resolveWeatherDuration(1, 1200, null), "eio37: explicit dur kept");
            }
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAY_SOUND_TO_PLAYER, req, 48, out, 0),
                "i1740: small out");
            HostCallCodec.putLe32(req, 0, 7);
            HostCallCodec.putLe64(req, 4, 0x1234L);
            HostCallCodec.putLe32(req, 36, Float.floatToRawIntBits(1.0f));
            HostCallCodec.putLe32(req, 40, Float.floatToRawIntBits(1.2f));
            req[46] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAY_SOUND_TO_PLAYER, req, 48, out, 1),
                "i1740: nonzero pad");
            req[46] = 0;
            req[44] = 1; // SOUND_LOOP
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAY_SOUND_TO_PLAYER, req, 48, out, 1),
                "i1740: bad flag req");
            req[44] = (byte) com.marrow.hostcore.HostAbi.SOUND_UI_2D;
            out[0] = 9;
            checkEq(1,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAY_SOUND_TO_PLAYER, req, 48, out, 1),
                "i1740: null adapter ok=0");
            checkEq(0, out[0], "i1740: null adapter out=0");

            // Per-tick rate limit (128/tick), resets on next tick and on reset().
            for (int i = 0; i < ServerPolicyCodec.PLAY_SOUND_TO_PLAYER_MAX_PER_TICK; i++) {
                if (!Mc264ServerPolicy.tryConsumePlayerSoundSlot(null, 10)) {
                    check(false, "i1740: budget slot " + i);
                }
            }
            check(!Mc264ServerPolicy.tryConsumePlayerSoundSlot(null, 10), "i1740: 129th in tick 10 rejected");
            check(Mc264ServerPolicy.tryConsumePlayerSoundSlot(null, 11), "i1740: tick 11 resets budget");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1701PlayerSprintBlocked() {
        Mc264ServerPolicy.reset();
        try {
            checkEq(18, HostCallCodec.MBS1_PLAYER_SPRINT_BLOCKED, "i1701: MBS1_PLAYER_SPRINT_BLOCKED");
            checkEq(9, HostCallCodec.MBS1_PLAYER_SPRINT_BLOCKED_BYTES, "i1701: MBS1 bytes");

            // Wire validation via handleSyncCall (null adapter).
            byte[] req = new byte[9];
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_SPRINT_BLOCKED, req, 8, out, 1),
                "i1701: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_SPRINT_BLOCKED, req, 9, out, 0),
                "i1701: small out");
            HostCallCodec.putLe32(req, 0, 1);
            HostCallCodec.putLe32(req, 4, 7);
            req[8] = 2;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_SPRINT_BLOCKED, req, 9, out, 1),
                "i1701: flag=2 invalid");
            HostCallCodec.putLe32(req, 0, ServerPolicyCodec.MAX_MOD_SLOTS);
            req[8] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_SPRINT_BLOCKED, req, 9, out, 1),
                "i1701: bad slot");
            HostCallCodec.putLe32(req, 0, 1);
            out[0] = 9;
            checkEq(1,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_SPRINT_BLOCKED, req, 9, out, 1),
                "i1701: null adapter ok=0");
            checkEq(0, out[0], "i1701: null adapter out=0");

            // Per-(UUID, ownerSlot) OR semantics and lifecycle.
            java.util.UUID u1 = new java.util.UUID(1701L, 1L);
            java.util.UUID u2 = new java.util.UUID(1701L, 2L);
            check(!Mc264ServerPolicy.isPlayerSprintBlocked(u1), "i1701: default false");
            check(Mc264ServerPolicy.setPlayerSprintBlocked(u1, 1, true), "i1701: slot1 true");
            check(Mc264ServerPolicy.setPlayerSprintBlocked(u1, 2, true), "i1701: slot2 true");
            check(Mc264ServerPolicy.setPlayerSprintBlocked(u1, 1, false), "i1701: slot1 false keeps slot2");
            check(!Mc264ServerPolicy.isPlayerSprintBlocked(u2), "i1701: u2 untouched");
            Mc264ServerPolicy.clearSlot(2);
            check(!Mc264ServerPolicy.isPlayerSprintBlocked(u1), "i1701: clearSlot 2 unblocks");

            check(Mc264ServerPolicy.setPlayerSprintBlocked(u1, 3, true), "i1701: slot3 true");
            Mc264ServerPolicy.onPlayerLeave(u1);
            check(!Mc264ServerPolicy.isPlayerSprintBlocked(u1), "i1701: onPlayerLeave clears");

            check(Mc264ServerPolicy.setPlayerSprintBlocked(u2, 0, true), "i1701: u2 slot0 true");
            Mc264ServerPolicy.onBeforeServerStop(null, null);
            check(!Mc264ServerPolicy.isPlayerSprintBlocked(u2), "i1701: onBeforeServerStop clears");

            // Null/idle hook guards.
            check(!Mc264ServerPolicy.shouldBlockSetSprinting(null, true), "i1701: null entity");
            check(!Mc264ServerPolicy.shouldBlockSetSprinting(null, false), "i1701: sprinting=false");
            check(Mc264ServerPolicy.filterClientSprintingPossible(true, null), "i1701: client null player");
            check(!Mc264ServerPolicy.filterClientSprintingPossible(false, null), "i1701: client orig false");

            // MBS1_PLAYER_SPRINT_BLOCKED encode/decode, fail-closed, resetRemoteClient.
            check(!Mc264ServerPolicy.isClientSprintBlocked(), "i1701: client default false");
            byte[] fOn = Mc264ServerPolicy.encodeSprintBlockedFrame(true);
            byte[] fOff = Mc264ServerPolicy.encodeSprintBlockedFrame(false);
            checkEq(9, fOn.length, "i1701: frame len");
            check(Mc264ServerPolicy.onClientSprintBlockedFrame(fOn), "i1701: apply true");
            check(Mc264ServerPolicy.isClientSprintBlocked(), "i1701: client true");
            byte[] bad = fOn.clone();
            bad[8] = 2;
            check(!Mc264ServerPolicy.onClientSprintBlockedFrame(bad), "i1701: reject flag=2");
            check(!Mc264ServerPolicy.onClientSprintBlockedFrame(java.util.Arrays.copyOf(fOn, 8)), "i1701: reject short");
            check(Mc264ServerPolicy.isClientSprintBlocked(), "i1701: bad frame fails closed");
            check(Mc264ServerPolicy.onClientSprintBlockedFrame(fOff), "i1701: apply false");
            check(!Mc264ServerPolicy.isClientSprintBlocked(), "i1701: client false");
            check(Mc264ServerPolicy.onClientSprintBlockedFrame(fOn), "i1701: reapply true");
            Mc264ServerPolicy.resetRemoteClient();
            check(!Mc264ServerPolicy.isClientSprintBlocked(), "i1701: resetRemoteClient clears");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1637BoatFriction() {
        Mc264ServerPolicy.reset();
        try {
            checkEq(16, HostCallCodec.MBS1_BOAT_FRICTION, "i1637: MBS1_BOAT_FRICTION");
            check(ServerPolicyCodec.isValidBoatFrictionArgs(1L, 0.0f), "i1637: 0.0 valid");
            check(ServerPolicyCodec.isValidBoatFrictionArgs(1L, 0.6f), "i1637: 0.6 valid");
            check(ServerPolicyCodec.isValidBoatFrictionArgs(1L, 0.989f), "i1637: blue ice valid");
            check(ServerPolicyCodec.isValidBoatFrictionArgs(1L, 1.0f), "i1637: 1.0 valid");
            check(ServerPolicyCodec.isValidBoatFrictionArgs(1L, -1.0f), "i1637: neg remove valid");
            check(!ServerPolicyCodec.isValidBoatFrictionArgs(0L, 0.6f), "i1637: hash 0 invalid");
            check(!ServerPolicyCodec.isValidBoatFrictionArgs(1L, 1.001f), "i1637: >1.0 invalid");
            check(!ServerPolicyCodec.isValidBoatFrictionArgs(1L, Float.NaN), "i1637: NaN invalid");
            check(!ServerPolicyCodec.isValidBoatFrictionArgs(1L, Float.NEGATIVE_INFINITY), "i1637: -Inf invalid");
            check(!ServerPolicyCodec.isValidBoatFrictionArgs(1L, Float.POSITIVE_INFINITY), "i1637: +Inf invalid");

            // Wire validation.
            byte[] req = new byte[16];
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_BOAT_FRICTION, req, 15, out, 1),
                "i1637: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_BOAT_FRICTION, req, 16, out, 0),
                "i1637: small out");
            HostCallCodec.putLe32(req, 0, 1);
            HostCallCodec.putLe64(req, 4, 0L);
            HostCallCodec.putLe32(req, 12, Float.floatToRawIntBits(0.6f));
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_BOAT_FRICTION, req, 16, out, 1),
                "i1637: zero hash req");
            HostCallCodec.putLe64(req, 4, 42L);
            HostCallCodec.putLe32(req, 12, Float.floatToRawIntBits(1.5f));
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_BOAT_FRICTION, req, 16, out, 1),
                "i1637: >1.0 req");
            HostCallCodec.putLe32(req, 12, Float.floatToRawIntBits(0.6f));
            out[0] = 9;
            checkEq(1,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_SET_BOAT_FRICTION, req, 16, out, 1),
                "i1637: null adapter ok=0");
            checkEq(0, out[0], "i1637: null adapter out=0");

            // Highest slot wins, remove with negative, clearSlot restores lower slot, dirty flag.
            long packedIce = 0x1CE0_0001L;
            check(!Mc264ServerPolicy.hasAnyBoatFriction(), "i1637: idle false");
            check(Mc264ServerPolicy.setBoatFriction(1, packedIce, 0.6f), "i1637: slot1 0.6");
            check(Mc264ServerPolicy.hasAnyBoatFriction(), "i1637: active true");
            check(Mc264ServerPolicy.isBoatFrictionSyncDirty(), "i1637: sync dirty");
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, false, 0.98f) == 0.6f, "i1637: server 0.6");
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, true, 0.98f) == 0.6f, "i1637: sp client shares server");
            check(Mc264ServerPolicy.setBoatFriction(3, packedIce, 0.75f), "i1637: slot3 0.75");
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, false, 0.98f) == 0.75f, "i1637: highest slot 3 wins");
            check(Mc264ServerPolicy.setBoatFriction(2, packedIce, 0.5f), "i1637: slot2 0.5");
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, false, 0.98f) == 0.75f, "i1637: slot3 still wins");
            Mc264ServerPolicy.clearSlot(3);
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, false, 0.98f) == 0.5f, "i1637: slot2 wins after clearSlot 3");
            check(Mc264ServerPolicy.setBoatFriction(2, packedIce, -1.0f), "i1637: remove slot2");
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, false, 0.98f) == 0.6f, "i1637: slot1 wins");

            // MBS1_BOAT_FRICTION encode/decode, remote separation, fail-closed validation, resetRemoteClient.
            byte[] frame = Mc264ServerPolicy.encodeBoatFrictionFrame(java.util.Map.of(Long.valueOf(packedIce), Float.valueOf(0.42f)));
            checkEq(24, frame.length, "i1637: 1-entry frame len");
            check(Mc264ServerPolicy.onClientBoatFrictionFrame(frame), "i1637: apply remote frame");
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, true, 0.98f) == 0.42f, "i1637: remote client sees 0.42");
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, false, 0.98f) == 0.6f, "i1637: server unaffected");

            byte[] bad = frame.clone();
            HostCallCodec.putLe32(bad, 20, Float.floatToRawIntBits(1.2f));
            check(!Mc264ServerPolicy.onClientBoatFrictionFrame(bad), "i1637: reject >1.0 frame");
            HostCallCodec.putLe32(bad, 20, Float.floatToRawIntBits(-0.5f));
            check(!Mc264ServerPolicy.onClientBoatFrictionFrame(bad), "i1637: reject neg frame");
            HostCallCodec.putLe64(bad, 12, 0L);
            HostCallCodec.putLe32(bad, 20, Float.floatToRawIntBits(0.5f));
            check(!Mc264ServerPolicy.onClientBoatFrictionFrame(bad), "i1637: reject zero hash frame");
            check(!Mc264ServerPolicy.onClientBoatFrictionFrame(java.util.Arrays.copyOf(frame, 23)), "i1637: reject truncated frame");
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, true, 0.98f) == 0.42f, "i1637: bad frames fail closed");

            Mc264ServerPolicy.resetRemoteClient();
            check(Mc264ServerPolicy.resolveBoatFrictionHash(packedIce, true, 0.98f) == 0.6f, "i1637: resetRemoteClient clears remote");
            Mc264ServerPolicy.onBeforeServerStop(null, null);
            check(!Mc264ServerPolicy.hasAnyBoatFriction(), "i1637: stop clears server");

            // Empty frame clears remote map.
            check(Mc264ServerPolicy.onClientBoatFrictionFrame(frame), "i1637: reapply remote");
            check(Mc264ServerPolicy.hasAnyBoatFriction(), "i1637: remote sets flag");
            check(Mc264ServerPolicy.onClientBoatFrictionFrame(Mc264ServerPolicy.encodeBoatFrictionFrame(java.util.Map.of())), "i1637: empty frame");
            check(!Mc264ServerPolicy.hasAnyBoatFriction(), "i1637: empty frame clears flag");

            // Caps: 256/slot, 1024 global.
            for (int i = 0; i < 256; i++) {
                if (!Mc264ServerPolicy.setBoatFriction(0, 10_000L + i, 0.6f)) {
                    check(false, "i1637: slot0 fill " + i);
                }
            }
            check(!Mc264ServerPolicy.setBoatFriction(0, 99_999L, 0.6f), "i1637: 257th slot0 rejected");
            check(Mc264ServerPolicy.setBoatFriction(0, 10_000L, 0.7f), "i1637: update at cap ok");
            for (int sl = 1; sl <= 3; sl++) {
                for (int i = 0; i < 256; i++) {
                    if (!Mc264ServerPolicy.setBoatFriction(sl, 10_000L * (sl + 1) + i, 0.6f)) {
                        check(false, "i1637: slot " + sl + " fill " + i);
                    }
                }
            }
            checkEq(1024, Mc264ServerPolicy.boatFrictionEntryCount(), "i1637: global 1024");
            check(!Mc264ServerPolicy.setBoatFriction(4, 999_999L, 0.6f), "i1637: 1025th global rejected");
            check(Mc264ServerPolicy.setBoatFriction(4, 999_999L, -1.0f), "i1637: remove missing at cap ok");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1631PlayerWearScale() {
        Mc264ServerPolicy.reset();
        try {
            check(ServerPolicyCodec.isValidWearScale(0.0f), "i1631: 0.0 valid");
            check(ServerPolicyCodec.isValidWearScale(100.0f), "i1631: 100.0 valid");
            check(!ServerPolicyCodec.isValidWearScale(-0.1f), "i1631: neg invalid");
            check(!ServerPolicyCodec.isValidWearScale(100.1f), "i1631: >100 invalid");
            check(!ServerPolicyCodec.isValidWearScale(Float.NaN), "i1631: NaN invalid");
            check(!ServerPolicyCodec.isValidWearScale(Float.POSITIVE_INFINITY), "i1631: Inf invalid");

            // Wire validation.
            byte[] req = new byte[20];
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_WEAR_SCALE, req, 19, out, 1),
                "i1631: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_WEAR_SCALE, req, 20, out, 0),
                "i1631: small out");
            HostCallCodec.putLe32(req, 0, 1);
            HostCallCodec.putLe32(req, 4, 7);
            HostCallCodec.putLe64(req, 8, 0L);
            HostCallCodec.putLe32(req, 16, Float.floatToRawIntBits(Float.NaN));
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_WEAR_SCALE, req, 20, out, 1),
                "i1631: NaN req");
            HostCallCodec.putLe32(req, 16, Float.floatToRawIntBits(0.5f));
            out[0] = 9;
            checkEq(1,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_WEAR_SCALE, req, 20, out, 1),
                "i1631: null adapter ok=0");
            checkEq(0, out[0], "i1631: null adapter out=0");

            // Precedence: specific item > min matching tag > wildcard 0, multiplied across slots.
            java.util.UUID u1 = new java.util.UUID(1631L, 1L);
            long goldPick = 1001L;
            long goldAxe = 1002L;
            long ironPick = 1003L;
            long tagGold = 2001L;
            long tagPicks = 2002L;
            java.util.Map<Long, long[]> tags = java.util.Map.of(
                Long.valueOf(tagGold), new long[] { goldPick, goldAxe },
                Long.valueOf(tagPicks), new long[] { goldPick, ironPick }
            );
            check(Mc264ServerPolicy.setPlayerWearScale(u1, 1, 0L, 0.8f), "i1631: slot1 wildcard");
            check(Mc264ServerPolicy.setPlayerWearScale(u1, 1, tagPicks, 0.5f), "i1631: slot1 tagPicks");
            check(Mc264ServerPolicy.setPlayerWearScale(u1, 1, tagGold, 0.25f), "i1631: slot1 tagGold");
            check(Mc264ServerPolicy.setPlayerWearScale(u1, 1, goldPick, 2.0f), "i1631: slot1 exact goldPick");
            check(Mc264ServerPolicy.effectiveWearScaleFor(u1, goldPick, tags) == 2.0f, "i1631: exact beats tag");
            check(Mc264ServerPolicy.effectiveWearScaleFor(u1, goldAxe, tags) == 0.25f, "i1631: tag beats wildcard");
            check(Mc264ServerPolicy.effectiveWearScaleFor(u1, ironPick, tags) == 0.5f, "i1631: tagPicks");
            check(Mc264ServerPolicy.effectiveWearScaleFor(u1, 9999L, tags) == 0.8f, "i1631: wildcard");

            // Remove exact -> min of matching tags (0.25 vs 0.5) = 0.25.
            check(Mc264ServerPolicy.setPlayerWearScale(u1, 1, goldPick, 1.0f), "i1631: remove exact");
            check(Mc264ServerPolicy.effectiveWearScaleFor(u1, goldPick, tags) == 0.25f, "i1631: min matching tag");

            // Multi-slot multiply & 0.0 stops wear.
            check(Mc264ServerPolicy.setPlayerWearScale(u1, 2, 0L, 0.5f), "i1631: slot2 wildcard");
            check(Mc264ServerPolicy.effectiveWearScaleFor(u1, goldPick, tags) == 0.125f, "i1631: 0.25*0.5");
            check(Mc264ServerPolicy.setPlayerWearScale(u1, 3, goldPick, 0.0f), "i1631: slot3 0.0");
            check(Mc264ServerPolicy.effectiveWearScaleFor(u1, goldPick, tags) == 0.0f, "i1631: 0.0 stops wear");

            // Stochastic rounding.
            checkEq(0, Mc264ServerPolicy.roundScaledWear(10, 0.0f, 0.0), "i1631: round 0");
            checkEq(2, Mc264ServerPolicy.roundScaledWear(10, 0.25f, 0.5), "i1631: round 2.5 down at 0.5");
            checkEq(3, Mc264ServerPolicy.roundScaledWear(10, 0.25f, 0.49), "i1631: round 2.5 up at 0.49");
            checkEq(1, Mc264ServerPolicy.roundScaledWear(1, 0.5f, 0.1), "i1631: round 0.5 up");
            checkEq(0, Mc264ServerPolicy.roundScaledWear(1, 0.5f, 0.9), "i1631: round 0.5 down");
            checkEq(Integer.MAX_VALUE, Mc264ServerPolicy.roundScaledWear(Integer.MAX_VALUE, 100.0f, 0.0), "i1631: clamp max");

            // Lifecycle: clearSlot & onPlayerLeave keep global count exact.
            checkEq(5, Mc264ServerPolicy.wearRuleCount(), "i1631: count 5");
            Mc264ServerPolicy.clearSlot(3);
            checkEq(4, Mc264ServerPolicy.wearRuleCount(), "i1631: count 4 after clearSlot");
            Mc264ServerPolicy.onPlayerLeave(u1);
            checkEq(0, Mc264ServerPolicy.wearRuleCount(), "i1631: count 0 after leave");

            // Per-(slot, player) cap = 16 (update at cap still allowed).
            for (int i = 1; i <= 16; i++) {
                check(Mc264ServerPolicy.setPlayerWearScale(u1, 0, 5000L + i, 0.5f), "i1631: cap fill " + i);
            }
            check(!Mc264ServerPolicy.setPlayerWearScale(u1, 0, 5099L, 0.5f), "i1631: 17th rejected");
            check(Mc264ServerPolicy.setPlayerWearScale(u1, 0, 5001L, 0.25f), "i1631: update at cap ok");
            check(Mc264ServerPolicy.setPlayerWearScale(u1, 0, 5099L, 1.0f), "i1631: remove missing at cap ok");

            // Global cap = 2048 (128 players * 16 rules).
            Mc264ServerPolicy.onBeforeServerStop(null, null);
            checkEq(0, Mc264ServerPolicy.wearRuleCount(), "i1631: stop clears");
            for (int p = 0; p < 128; p++) {
                java.util.UUID up = new java.util.UUID(16310L, p);
                for (int r = 0; r < 16; r++) {
                    if (!Mc264ServerPolicy.setPlayerWearScale(up, 0, 100L + r, 0.5f)) {
                        check(false, "i1631: global fill failed at " + p + "," + r);
                    }
                }
            }
            checkEq(2048, Mc264ServerPolicy.wearRuleCount(), "i1631: global 2048");
            check(!Mc264ServerPolicy.setPlayerWearScale(new java.util.UUID(16310L, 999L), 0, 1L, 0.5f), "i1631: 2049th rejected");
            Mc264ServerPolicy.onTagsUpdated();
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1630PlayerExhaustionScale() {
        Mc264ServerPolicy.reset();
        try {
            check(ServerPolicyCodec.isValidExhaustionScale(0.0f), "i1630: 0.0 valid");
            check(ServerPolicyCodec.isValidExhaustionScale(-0.0f), "i1630: -0.0 valid");
            check(ServerPolicyCodec.isValidExhaustionScale(0.75f), "i1630: 0.75 valid");
            check(ServerPolicyCodec.isValidExhaustionScale(1.0f), "i1630: 1.0 valid");
            check(ServerPolicyCodec.isValidExhaustionScale(100.0f), "i1630: 100.0 valid");
            check(!ServerPolicyCodec.isValidExhaustionScale(-0.01f), "i1630: neg invalid");
            check(!ServerPolicyCodec.isValidExhaustionScale(100.01f), "i1630: >100 invalid");
            check(!ServerPolicyCodec.isValidExhaustionScale(Float.NaN), "i1630: NaN invalid");
            check(!ServerPolicyCodec.isValidExhaustionScale(Float.POSITIVE_INFINITY), "i1630: +Inf invalid");
            check(!ServerPolicyCodec.isValidExhaustionScale(Float.NEGATIVE_INFINITY), "i1630: -Inf invalid");

            // Wire validation via handleSyncCall (null adapter).
            byte[] req = new byte[12];
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE, req, 11, out, 1),
                "i1630: short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE, req, 12, out, 0),
                "i1630: small out");
            HostCallCodec.putLe32(req, 0, 0);
            HostCallCodec.putLe32(req, 4, 7);
            HostCallCodec.putLe32(req, 8, Float.floatToRawIntBits(Float.NaN));
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE, req, 12, out, 1),
                "i1630: NaN req");
            HostCallCodec.putLe32(req, 8, Float.floatToRawIntBits(100.5f));
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE, req, 12, out, 1),
                "i1630: >100 req");
            HostCallCodec.putLe32(req, 0, ServerPolicyCodec.MAX_MOD_SLOTS);
            HostCallCodec.putLe32(req, 8, Float.floatToRawIntBits(0.5f));
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE, req, 12, out, 1),
                "i1630: bad slot");
            HostCallCodec.putLe32(req, 0, 1);
            out[0] = 9;
            checkEq(1,
                Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE, req, 12, out, 1),
                "i1630: null adapter returns ok=0");
            checkEq(0, out[0], "i1630: null adapter out=0");

            // Multi-slot multiply, clamp, 0.0 override, 0.5*2.0 cancellation, and 1.0 removal.
            java.util.UUID u1 = new java.util.UUID(1630L, 1L);
            java.util.UUID u2 = new java.util.UUID(1630L, 2L);
            check(Mc264ServerPolicy.effectiveExhaustionScale(u1) == 1.0f, "i1630: default 1.0");
            check(Mc264ServerPolicy.setPlayerExhaustionScale(u1, 1, 0.5f) == 0.5f, "i1630: slot1 0.5");
            check(Mc264ServerPolicy.setPlayerExhaustionScale(u1, 2, 0.5f) == 0.25f, "i1630: slot1*slot2 0.25");
            check(Math.abs(Mc264ServerPolicy.scaleExhaustionFor(u1, 4.0f) - 1.0f) < 1e-6f, "i1630: 4*0.25=1");
            check(Mc264ServerPolicy.scaleExhaustionFor(u2, 4.0f) == 4.0f, "i1630: other player untouched");
            check(Mc264ServerPolicy.setPlayerExhaustionScale(u1, 2, 2.0f) == 1.0f, "i1630: 0.5*2.0=1.0");
            check(Mc264ServerPolicy.setPlayerExhaustionScale(u1, 1, 1.0f) == 2.0f, "i1630: removing slot1 leaves slot2=2.0");
            check(Mc264ServerPolicy.setPlayerExhaustionScale(u1, 3, 100.0f) == 200.0f, "i1630: 2*100=200");
            check(Mc264ServerPolicy.setPlayerExhaustionScale(u1, 4, 100.0f) == 10_000.0f, "i1630: clamped to 10000");
            check(Mc264ServerPolicy.setPlayerExhaustionScale(u1, 5, -0.0f) == 0.0f, "i1630: 0.0 zeroes product");
            check(Mc264ServerPolicy.scaleExhaustionFor(u1, 4.0f) == 0.0f, "i1630: scaled 0.0");

            // clearSlot, onPlayerLeave, onBeforeServerStop (including cancelled 0.5*2.0 pair).
            Mc264ServerPolicy.clearSlot(5);
            check(Mc264ServerPolicy.effectiveExhaustionScale(u1) == 10_000.0f, "i1630: clearSlot 5");
            Mc264ServerPolicy.onPlayerLeave(u1);
            check(Mc264ServerPolicy.effectiveExhaustionScale(u1) == 1.0f, "i1630: onPlayerLeave");
            Mc264ServerPolicy.setPlayerExhaustionScale(u2, 1, 0.5f);
            Mc264ServerPolicy.setPlayerExhaustionScale(u2, 2, 2.0f);
            Mc264ServerPolicy.onBeforeServerStop(null, null);
            Mc264ServerPolicy.setPlayerExhaustionScale(u2, 1, 1.0f);
            check(Mc264ServerPolicy.effectiveExhaustionScale(u2) == 1.0f, "i1630: onBeforeServerStop clears cancelled pair");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    private static void testIssue1588GameEvents() {
        Mc264ServerPolicy.reset();
        try {
            final int opL = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_GAME_EVENT_LISTEN;
            final int opP = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_GAME_EVENTS;
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264ServerPolicy.handleSyncCall(null, opL, new byte[48], 48, out, 0), "i1588: small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opL, new byte[47], 47, out, 1), "i1588: short in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opL, encodeGeListenHc(1, 1L, 0, Double.NaN, 0, 0, 8f, 0), 48, out, 1), "i1588: NaN x");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opL, encodeGeListenHc(1, 1L, 0, 0, 0, 0, 64.1f, 0), 48, out, 1), "i1588: r>64");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opL, encodeGeListenHc(1, 1L, 0, 0, 0, 0, 8f, 2), 48, out, 1), "i1588: bad flag");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264ServerPolicy.handleSyncCall(null, opP, new byte[16], 16, new byte[3], 3), "i1588: poll small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, opP, new byte[15], 15, new byte[4], 4), "i1588: poll short in");
            check(!Mc264ServerPolicy.hasAnyGameEventListener(), "i1588: idle");

            // Deduplication per slot (lowest key wins), occlusion flag, and 128-entry ring wrap.
            check(Mc264ServerPolicy.setGameEventListener(1, 20L, 0, 0, 64, 0, 12f, 0), "i1588: s1 k20");
            check(Mc264ServerPolicy.setGameEventListener(1, 10L, 0, 0, 64, 0, 12f, 1), "i1588: s1 k10 occ");
            check(Mc264ServerPolicy.setGameEventListener(2, 5L, 0, 0, 64, 0, 12f, 1), "i1588: s2 k5 occ");
            // Unoccluded: hits s1 (k10) and s2 (k5).
            checkEq(2, Mc264ServerPolicy.recordGameEventForTest(0xAA, 0, 3, 64, 4, 77L, 9, false), "i1588: 2 slots hit");
            // Occluded: s1 k10 blocked so falls through to s1 k20 (no occ); s2 k5 blocked!
            checkEq(1, Mc264ServerPolicy.recordGameEventForTest(0xBB, 0, 3, 64, 4, 0L, 0, true), "i1588: occ filters s2");
            // Out of range / wrong dim: 0 hits.
            checkEq(0, Mc264ServerPolicy.recordGameEventForTest(0xCC, 0, 20, 64, 0, 0L, 0, false), "i1588: oor");
            checkEq(0, Mc264ServerPolicy.recordGameEventForTest(0xCC, -1, 0, 64, 0, 0L, 0, false), "i1588: wrong dim");

            byte[] pBuf = new byte[4 + 128 * 64];
            int nb = Mc264ServerPolicy.pollGameEvents(1, 0L, 16, pBuf, pBuf.length);
            checkEq(4 + 2 * 64, nb, "i1588: s1 2 events");
            checkEq(2, HostCallCodec.getLe32(pBuf, 0), "i1588: cnt 2");
            check(HostCallCodec.getLe64(pBuf, 4) == 1L && HostCallCodec.getLe64(pBuf, 12) == 10L
                && HostCallCodec.getLe64(pBuf, 20) == 0xAAL && HostCallCodec.getLe64(pBuf, 60) == 77L
                && HostCallCodec.getLe32(pBuf, 32) == 9, "i1588: ev1 exact");
            check(HostCallCodec.getLe64(pBuf, 68) == 2L && HostCallCodec.getLe64(pBuf, 76) == 20L
                && HostCallCodec.getLe64(pBuf, 84) == 0xBBL, "i1588: ev2 exact");
            // Cursor after_seq = 1 returns only seq 2.
            checkEq(4 + 64, Mc264ServerPolicy.pollGameEvents(1, 1L, 16, pBuf, pBuf.length), "i1588: cursor");
            check(HostCallCodec.getLe64(pBuf, 4) == 2L, "i1588: cursor seq 2");

            // Overflow 128-entry ring -> oldest dropped, newest 128 kept oldest-first.
            for (int i = 0; i < 140; i++) {
                Mc264ServerPolicy.recordGameEventForTest(0x1000L + i, 0, 0, 64, 0, 0L, 0, false);
            }
            int nbFull = Mc264ServerPolicy.pollGameEvents(1, 0L, 128, pBuf, pBuf.length);
            checkEq(4 + 128 * 64, nbFull, "i1588: ring capped at 128");
            check(HostCallCodec.getLe64(pBuf, 4) == 15L && HostCallCodec.getLe64(pBuf, 4 + 127 * 64) == 142L,
                "i1588: ring oldest=15 newest=142");

            // radius <= 0 removes; clearSlot clears listeners + ring.
            check(Mc264ServerPolicy.setGameEventListener(1, 10L, 0, 0, 0, 0, 0.0f, 0), "i1588: rm k10");
            checkEq(2, Mc264ServerPolicy.gameEventListenerCount(), "i1588: 2 left");
            Mc264CollisionPolicy.clearSlot(null, 1);
            checkEq(1, Mc264ServerPolicy.gameEventListenerCount(), "i1588: 1 left after clearSlot");
            checkEq(4, Mc264ServerPolicy.pollGameEvents(1, 0L, 16, pBuf, pBuf.length), "i1588: ring cleared");
            Mc264ServerPolicy.reset();
            // Caps: 64/slot, 512 global (8 * 64).
            for (int s = 0; s < 8; s++) {
                for (int i = 0; i < 64; i++) {
                    check(Mc264ServerPolicy.setGameEventListener(s, i, 0, 0, 0, 0, 1f, 0), "i1588: fill");
                }
                check(!Mc264ServerPolicy.setGameEventListener(s, 999L, 0, 0, 0, 0, 1f, 0), "i1588: 65th rejected");
            }
            check(!Mc264ServerPolicy.setGameEventListener(9, 0L, 0, 0, 0, 0, 1f, 0), "i1588: 513th rejected");
            Mc264ServerPolicy.onBeforeServerStop(null, null);
            check(!Mc264ServerPolicy.hasAnyGameEventListener(), "i1588: stop clears all");
        } finally {
            Mc264ServerPolicy.reset();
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
        ClassLoader cl = Mc264PillarOPr1Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) return false;
        }
        return true;
    }

    private static byte[] encodeImitateFrame(int dim, long posLong, int stateId, float maxProg, int flags, int slot) {
        byte[] frame = new byte[10 + 28];
        HostCallCodec.putLe32(frame, 0, HostCallCodec.MBS1_MAGIC);
        frame[4] = (byte) HostCallCodec.MBS1_VERSION;
        frame[6] = (byte) HostCallCodec.MBS1_IMITATE_SET;
        frame[8] = 1;
        HostCallCodec.putLe32(frame, 10, dim);
        HostCallCodec.putLe64(frame, 14, posLong);
        HostCallCodec.putLe32(frame, 22, stateId);
        HostCallCodec.putLe32(frame, 26, Float.floatToRawIntBits(maxProg));
        HostCallCodec.putLe32(frame, 30, flags);
        HostCallCodec.putLe32(frame, 34, slot);
        return frame;
    }

    /**
     * Isolated from {@link Mc264PillarOPr1Test} so compile-only {@code MARROW_MC264_CP} never
     * loads {@link Bootstrap} or {@link Blocks}. Regression suite for #827 ({@code > 1.0}-tall
     * {@code IMITATE_COLLISION_SHAPE} targets such as fences, walls, and closed fence gates).
     */
    private static final class BootstrapRunner {
        private static final class PolicyStubServer extends net.minecraft.server.dedicated.DedicatedServer {
            boolean sameThread = true;
            net.minecraft.server.dedicated.DedicatedPlayerList stubPlayers;

            PolicyStubServer() {
                super(null, null, null, null, java.util.Optional.empty(), null, null, null, null, null);
            }

            @Override
            public boolean isSameThread() {
                return sameThread;
            }

            @Override
            public net.minecraft.server.dedicated.DedicatedPlayerList getPlayerList() {
                return stubPlayers;
            }
        }

        private static void setPrivField(Object obj, Class<?> cls, String name, Object val) throws Exception {
            java.lang.reflect.Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.set(obj, val);
        }

        @SuppressWarnings("unchecked")
        private static void testIssue1636MapOffMapMarkerBootstrap(
            Object unsafe, ClassLoader cl, ClassHierarchyResolver resolver
        ) throws Exception {
            Mc264ServerPolicy.reset();
            try {
                StubLevel srv = makeLevel(unsafe, Level.OVERWORLD, false);
                StubLevel cli = makeLevel(unsafe, Level.OVERWORLD, true);

                byte[] raw;
                try (InputStream in = cl.getResourceAsStream(Mc264Hooks.CLS_MAP_ITEM_SAVED_DATA + ".class")) {
                    check(in != null, "i1636: MapItemSavedData.class present");
                    raw = in.readAllBytes();
                }
                byte[] patched = Mc264Hooks.patchClass(Mc264Hooks.CLS_MAP_ITEM_SAVED_DATA, raw, true, resolver);
                check(patched != null && ClassFileHooker.verify(patched, resolver).isEmpty(),
                    "i1636: server-patched MapItemSavedData verifies cleanly");
                String bin = Mc264Hooks.CLS_MAP_ITEM_SAVED_DATA.replace('/', '.');
                ClassLoader nestLoader = new ClassLoader(cl) {
                    @Override
                    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                        if (name.equals(bin) || name.startsWith(bin + "$")) {
                            Class<?> loaded = findLoadedClass(name);
                            if (loaded == null) {
                                byte[] bytes = name.equals(bin) ? patched : null;
                                if (bytes == null) {
                                    try (InputStream is = cl.getResourceAsStream(name.replace('.', '/') + ".class")) {
                                        if (is == null) throw new ClassNotFoundException(name);
                                        bytes = is.readAllBytes();
                                    } catch (java.io.IOException ioe) {
                                        throw new ClassNotFoundException(name, ioe);
                                    }
                                }
                                loaded = defineClass(name, bytes, 0, bytes.length);
                            }
                            if (resolve) resolveClass(loaded);
                            return loaded;
                        }
                        return super.loadClass(name, resolve);
                    }
                };
                Class<?> dataCls = nestLoader.loadClass(bin);
                var mCreate = dataCls.getMethod("createFresh",
                    double.class, double.class, byte.class, boolean.class, boolean.class, ResourceKey.class);
                var mAdd = dataCls.getDeclaredMethod("addDecoration",
                    net.minecraft.core.Holder.class, net.minecraft.world.level.LevelAccessor.class,
                    String.class, double.class, double.class, double.class,
                    net.minecraft.network.chat.Component.class);
                mAdd.setAccessible(true);
                Field fDecs = dataCls.getDeclaredField("decorations");
                fDecs.setAccessible(true);

                var playerType = net.minecraft.world.level.saveddata.maps.MapDecorationTypes.PLAYER;
                var offMapType = net.minecraft.world.level.saveddata.maps.MapDecorationTypes.PLAYER_OFF_MAP;
                var offLimitsType = net.minecraft.world.level.saveddata.maps.MapDecorationTypes.PLAYER_OFF_LIMITS;

                Object normal = mCreate.invoke(null, 0.0, 0.0, (byte) 0, true, false, Level.OVERWORLD);
                Object unlimited = mCreate.invoke(null, 0.0, 0.0, (byte) 0, true, true, Level.OVERWORLD);
                Map<String, net.minecraft.world.level.saveddata.maps.MapDecoration> nDecs =
                    (Map<String, net.minecraft.world.level.saveddata.maps.MapDecoration>) fDecs.get(normal);
                Map<String, net.minecraft.world.level.saveddata.maps.MapDecoration> uDecs =
                    (Map<String, net.minecraft.world.level.saveddata.maps.MapDecoration>) fDecs.get(unlimited);

                mAdd.invoke(normal, playerType, srv, "near", 200.0, 0.0, 90.0, null);
                mAdd.invoke(normal, playerType, srv, "far", 5000.0, 5000.0, 90.0, null);
                mAdd.invoke(unlimited, playerType, srv, "far", 5000.0, 5000.0, 90.0, null);
                check(nDecs.get("near") != null && nDecs.get("near").type().equals(offMapType),
                    "i1636: baseline near is PLAYER_OFF_MAP");
                check(nDecs.get("far") == null, "i1636: baseline far is hidden on normal map");
                check(uDecs.get("far") != null && uDecs.get("far").type().equals(offLimitsType),
                    "i1636: baseline far is PLAYER_OFF_LIMITS on unlimited map");

                check(Mc264ServerPolicy.setMapOffMapMarker(2, true), "i1636: enable slot 2");
                mAdd.invoke(normal, playerType, srv, "near", 200.0, 0.0, 90.0, null);
                mAdd.invoke(normal, playerType, srv, "far", 5000.0, -5000.0, 180.0, null);
                mAdd.invoke(unlimited, playerType, srv, "far", 5000.0, 5000.0, 90.0, null);
                var dNear = nDecs.get("near");
                var dFar = nDecs.get("far");
                check(dNear != null && dNear.type().equals(playerType) && dNear.x() == 127 && dNear.rot() == 4,
                    "i1636: enabled near keeps PLAYER at edge with rot=4, got " + dNear);
                check(dFar != null && dFar.type().equals(playerType) && dFar.x() == 127 && dFar.y() == -128 && dFar.rot() == 8,
                    "i1636: enabled far keeps PLAYER at corner with rot=8, got " + dFar);
                check(uDecs.get("far") != null && uDecs.get("far").type().equals(playerType),
                    "i1636: enabled unlimited far keeps PLAYER");

                mAdd.invoke(normal, playerType, cli, "cli_near", 200.0, 0.0, 90.0, null);
                check(nDecs.get("cli_near") != null && nDecs.get("cli_near").type().equals(offMapType),
                    "i1636: client level stays PLAYER_OFF_MAP");

                check(Mc264ServerPolicy.setMapOffMapMarker(2, false), "i1636: disable slot 2");
                mAdd.invoke(normal, playerType, srv, "far", 5000.0, -5000.0, 180.0, null);
                check(nDecs.get("far") == null, "i1636: disabled hides far marker again");
            } finally {
                Mc264ServerPolicy.reset();
            }
        }

        private static void testIssue1640MapCreateImageBootstrap() {
            Mc264ServerPolicy.reset();
            try {
                // Every byte 0..255 sanitizes cleanly and never throws in MapColor.getColorFromPackedId.
                for (int b = 0; b < 256; b++) {
                    byte s = Mc264ServerPolicy.sanitizeMapColorByte((byte) b);
                    int base = b >>> 2;
                    if (base <= 61) {
                        checkEq(b, s & 0xFF, "i1640: valid map color preserved " + b);
                    } else {
                        checkEq(0, s & 0xFF, "i1640: unassigned map color clamped to 0: " + b);
                    }
                    int argb = net.minecraft.world.level.material.MapColor.getColorFromPackedId(s);
                    if ((s & 0xFF) == 0) {
                        checkEq(0, argb, "i1640: color 0 is transparent");
                    }
                }
                byte[] pixels = new byte[16388];
                for (int z = 0; z < 128; z++) {
                    for (int x = 0; x < 128; x++) {
                        pixels[4 + z * 128 + x] = (byte) (((x + z) & 1) == 0 ? 4 : 247);
                    }
                }
                pixels[4 + 10 * 128 + 5] = (byte) 255; // unassigned -> 0
                var data = Mc264ServerPolicy.buildLockedMapImage(Level.OVERWORLD, pixels, 4);
                byte[] miOut = new byte[16];
                var freshMi = net.minecraft.world.level.saveddata.maps.MapItemSavedData.createFresh(
                    128.0, -256.0, (byte) 2, false, false, Level.OVERWORLD).locked();
                Mc264ServerPolicy.encodeMapInfo(miOut, freshMi.centerX, freshMi.centerZ, 0, freshMi.scale, freshMi.locked);
                check(miOut[0] == 1 && miOut[1] == 2 && miOut[2] == 1
                    && HostCallCodec.getLe32(miOut, 4) == freshMi.centerX
                    && HostCallCodec.getLe32(miOut, 8) == freshMi.centerZ, "i4023: MapItemSavedData fields");
                check(data.locked, "i1640: map is locked");
                check(data.isDirty(), "i1640: map is marked dirty for persistence");
                checkEq(16384, data.colors.length, "i1640: 128x128 colors");
                checkEq(4, data.colors[0] & 0xFF, "i1640: (0,0) == 4");
                checkEq(247, data.colors[1] & 0xFF, "i1640: (1,0) == 247");
                checkEq(0, data.colors[10 * 128 + 5] & 0xFF, "i1640: (5,10) sanitized 255 -> 0");
                checkEq(4, data.colors[127 * 128 + 127] & 0xFF, "i1640: (127,127) == 4");
                checkEq(-1, Mc264ServerPolicy.createMapImage(null, pixels, 4, 1), "i1640: null level -> -1");
            } finally {
                Mc264ServerPolicy.reset();
            }
        }

        private static void testIssue1654MapScanForAndDimFlagsBootstrap(Object unsafe) throws Exception {
            Mc264ServerPolicy.reset();
            try {
                var alloc = Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class);
                net.minecraft.world.level.dimension.DimensionType netherDt =
                    new net.minecraft.world.level.dimension.DimensionType(
                        true, false, true, false, 8.0, 0, 256, 128,
                        null, 0.1f, null, null, null, null, null, java.util.Optional.empty());
                net.minecraft.world.level.dimension.DimensionType overworldDt =
                    new net.minecraft.world.level.dimension.DimensionType(
                        false, true, false, false, 1.0, -64, 384, 384,
                        null, 0.0f, null, null, null, null, null, java.util.Optional.empty());

                StubLevel nether = makeLevel(unsafe, Level.NETHER, false);
                nether.minY = 0; nether.height = 256; nether.dimType = netherDt;
                StubLevel overworld = makeLevel(unsafe, Level.OVERWORLD, false);
                overworld.minY = -64; overworld.height = 384; overworld.dimType = overworldDt;
                StubLevelChunk chunk = (StubLevelChunk) alloc.invoke(unsafe, StubLevelChunk.class);
                chunk.owner = nether;

                checkEq(0, Mc264ServerPolicy.dimensionFlagsOf(null), "i1654: null -> 0");
                checkEq(com.marrow.hostcore.ServerPolicyCodec.DIM_FLAG_LOADED
                    | com.marrow.hostcore.ServerPolicyCodec.DIM_FLAG_HAS_CEILING
                    | com.marrow.hostcore.ServerPolicyCodec.DIM_FLAG_HAS_FIXED_TIME,
                    Mc264ServerPolicy.dimensionFlagsOf(nether), "i1654/i4118: nether flags");
                checkEq(com.marrow.hostcore.ServerPolicyCodec.DIM_FLAG_LOADED
                    | com.marrow.hostcore.ServerPolicyCodec.DIM_FLAG_HAS_SKY_LIGHT,
                    Mc264ServerPolicy.dimensionFlagsOf(overworld), "i1654: overworld flags");
                // #4118: fixed-time skylit dimension vs rotating skylit dimension (day and night).
                net.minecraft.world.level.dimension.DimensionType fixedSkyDt =
                    new net.minecraft.world.level.dimension.DimensionType(
                        true, true, false, false, 1.0, -64, 384, 384,
                        null, 0.0f, null, null, null, null, null, java.util.Optional.empty());
                StubLevel fixedSky = makeLevel(unsafe, Level.END, false);
                fixedSky.minY = -64; fixedSky.height = 384; fixedSky.dimType = fixedSkyDt;
                checkEq(com.marrow.hostcore.ServerPolicyCodec.DIM_FLAG_LOADED
                    | com.marrow.hostcore.ServerPolicyCodec.DIM_FLAG_HAS_SKY_LIGHT
                    | com.marrow.hostcore.ServerPolicyCodec.DIM_FLAG_HAS_FIXED_TIME,
                    Mc264ServerPolicy.dimensionFlagsOf(fixedSky), "i4118: fixed-time skylit flags");
                check(!fixedSky.isBrightOutside(), "i4118: fixed-time skylit isBrightOutside false");
                check(!fixedSky.isDarkOutside(), "i4118: fixed-time skylit isDarkOutside false");
                check(overworld.isBrightOutside(), "i4118: rotating skylit day isBrightOutside true");
                checkEq(0, Mc264ServerPolicy.dimensionFlagsOf(overworld)
                    & com.marrow.hostcore.ServerPolicyCodec.DIM_FLAG_HAS_FIXED_TIME,
                    "i4118: rotating skylit has no fixed-time bit");

                // #4133: resolveAndEncodeBlockPickItem on air, vanilla stone (not masked by Marrow-only override),
                // and MarrowBlockRef (server, integrated-client, and remote-client MBS1 override).
                byte[] rOut = new byte[16];
                BlockPos bp = new BlockPos(10, 64, -20);
                long bpk = bp.asLong();
                Mc264ServerPolicy.resolveAndEncodeBlockPickItem(null, overworld, 0, bp,
                    net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), rOut);
                checkEq(0, rOut[0], "i4133: air -> absent");
                var stoneH = net.minecraft.core.registries.BuiltInRegistries.ITEM.wrapAsHolder(net.minecraft.world.item.Items.STONE);
                if (stoneH instanceof net.minecraft.core.Holder.Reference<?> ref) {
                    ref.bindComponents(net.minecraft.core.component.DataComponentMap.EMPTY);
                }
                var goldH = net.minecraft.core.registries.BuiltInRegistries.ITEM.wrapAsHolder(net.minecraft.world.item.Items.GOLD_INGOT);
                if (goldH instanceof net.minecraft.core.Holder.Reference<?> ref) {
                    ref.bindComponents(net.minecraft.core.component.DataComponentMap.EMPTY);
                }
                net.minecraft.world.item.ItemStack goldStack =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GOLD_INGOT, 1);
                check(Mc264ServerPolicy.putBlockPickItem(1, 0, bpk, goldStack), "i4133: put override");
                Mc264ServerPolicy.resolveAndEncodeBlockPickItem(null, overworld, 0, bp,
                    net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), rOut);
                checkEq(1, rOut[0], "i4133: stone present");
                checkEq(0, HostCallCodec.getLe32(rOut, 4), "i4133: stone meta 0");
                check(HostCallCodec.getLe64(rOut, 8) == com.marrow.hostcore.Xxh64.hash("minecraft:stone"),
                    "i4133: vanilla stone not masked by Marrow-only override");
                Mc264ServerPolicy.clearBlockPickItem(0, bpk);

                // Per-map rule wins over per-dimension rule, and clamps to [minY, maxY].
                check(Mc264ServerPolicy.setMapScan(0, -1, 64, 0, 255), "i1654: dim rule 64");
                check(Mc264ServerPolicy.setMapScanFor(0, 42, 90), "i1654: map 42 rule 90");
                check(Mc264ServerPolicy.setMapScanFor(0, 43, 500), "i1654: map 43 rule 500");
                var ws = net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE;
                checkEq(64, Mc264ServerPolicy.mapScanHeight(chunk, ws, 0, 0, nether), "i1654: default dim 64");
                Mc264ServerPolicy.withActiveMapScanFor(42, () -> {
                    check(!Mc264ServerPolicy.mapHasCeiling(netherDt, nether), "i1654: map 42 no ceiling");
                    checkEq(90, Mc264ServerPolicy.mapScanHeight(chunk, ws, 0, 0, nether), "i1654: map 42 wins (90)");
                });
                Mc264ServerPolicy.withActiveMapScanFor(43, () ->
                    checkEq(255, Mc264ServerPolicy.mapScanHeight(chunk, ws, 0, 0, nether), "i1654: map 43 clamped to 255"));
                Mc264ServerPolicy.withActiveMapScanFor(99, () ->
                    checkEq(64, Mc264ServerPolicy.mapScanHeight(chunk, ws, 0, 0, nether), "i1654: map 99 falls back to dim 64"));
                // Per-map rule alone (no dim rule) also suppresses ceiling.
                check(Mc264ServerPolicy.setMapScan(0, -1, -1, 0, 255), "i1654: clear dim rule");
                check(Mc264ServerPolicy.mapHasCeiling(netherDt, nether), "i1654: no active map -> ceiling");
                Mc264ServerPolicy.withActiveMapScanFor(42, () ->
                    check(!Mc264ServerPolicy.mapHasCeiling(netherDt, nether), "i1654: map 42 alone suppresses ceiling"));
                check(Mc264ServerPolicy.mapHasCeiling(netherDt, nether), "i1654: restored after scope");
            } finally {
                Mc264ServerPolicy.reset();
            }
        }

        private static void testIssue1401MapScanBootstrap(
            Object unsafe, ClassLoader cl, ClassHierarchyResolver resolver
        ) throws Exception {
            Mc264ServerPolicy.reset();
            var alloc = Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class);
            try {
                net.minecraft.world.level.dimension.DimensionType ceilingType =
                    new net.minecraft.world.level.dimension.DimensionType(
                        true, false, true, false, 8.0, 0, 256, 128,
                        null, 0.1f, null, null, null, null, null, java.util.Optional.empty());
                check(ceilingType.hasCeiling(), "i1401: ceilingType.hasCeiling");

                StubLevel nether = makeLevel(unsafe, Level.NETHER, false);
                nether.blocks.clear();
                nether.minY = 0;
                nether.height = 256;
                nether.dimType = ceilingType;
                StubLevelChunk chunk = (StubLevelChunk) alloc.invoke(unsafe, StubLevelChunk.class);
                chunk.owner = nether;
                chunk.cpos = new net.minecraft.world.level.ChunkPos(0, 0);
                nether.mapChunk = chunk;

                StubLevel cliNether = makeLevel(unsafe, Level.NETHER, true);
                cliNether.minY = 0;
                cliNether.height = 256;
                cliNether.dimType = ceilingType;

                // Map center (0,0), scale 0: step 0->1 scans mapX=65 (worldX=1).
                // (1, *, 0): bedrock roof at 127, air 64..33, netherrack at 32.
                // (1, *, 1): bedrock roof at 127, solid gold_block at 64, netherrack at 32.
                // (1, *, 2): bedrock roof at 127, air 64..32, lava at 31, netherrack at 30.
                // (1, *, 3): bedrock roof at 127, all air 64..0 (must terminate cleanly with MapColor.NONE).
                // (1, *, 4): diamond_block at 0 (minY) and emerald_block at 255 (maxY).
                for (int z = 0; z <= 4; z++) {
                    nether.put(new BlockPos(1, 127, z), Blocks.BEDROCK.defaultBlockState());
                }
                nether.put(new BlockPos(1, 32, 0), Blocks.NETHERRACK.defaultBlockState());
                nether.put(new BlockPos(1, 64, 1), Blocks.GOLD_BLOCK.defaultBlockState());
                nether.put(new BlockPos(1, 32, 1), Blocks.NETHERRACK.defaultBlockState());
                nether.put(new BlockPos(1, 31, 2), Blocks.LAVA.defaultBlockState());
                nether.put(new BlockPos(1, 30, 2), Blocks.NETHERRACK.defaultBlockState());
                nether.put(new BlockPos(1, 0, 4), Blocks.DIAMOND_BLOCK.defaultBlockState());
                nether.put(new BlockPos(1, 255, 4), Blocks.EMERALD_BLOCK.defaultBlockState());

                net.minecraft.server.level.ServerPlayer player =
                    (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
                setPrivField(player, net.minecraft.world.entity.Entity.class, "id", 1401);
                Field fPos = net.minecraft.world.entity.Entity.class.getDeclaredField("position");
                fPos.setAccessible(true);
                fPos.set(player, new net.minecraft.world.phys.Vec3(0.0, 64.0, 0.0));

                byte[] rawMap;
                try (InputStream in = cl.getResourceAsStream(Mc264Hooks.CLS_MAP_ITEM + ".class")) {
                    check(in != null, "i1401: MapItem.class present");
                    rawMap = in.readAllBytes();
                }
                byte[] patched = Mc264Hooks.patchClass(Mc264Hooks.CLS_MAP_ITEM, rawMap, true, resolver);
                check(patched != null && ClassFileHooker.verify(patched, resolver).isEmpty(),
                    "i1401: server-patched MapItem verifies cleanly");
                String bin = Mc264Hooks.CLS_MAP_ITEM.replace('/', '.');
                Class<?> mapCls = new SingleClassLoader(cl, bin, patched).loadClass(bin);
                Object mapItem = alloc.invoke(unsafe, mapCls);
                var mUpdate = mapCls.getMethod("update",
                    Level.class, net.minecraft.world.entity.Entity.class,
                    net.minecraft.world.level.saveddata.maps.MapItemSavedData.class);

                // Baseline (no override): ceiling noise is strictly DIRT or STONE.
                var dataNoise = net.minecraft.world.level.saveddata.maps.MapItemSavedData.createFresh(
                    0.0, 0.0, (byte) 0, false, false, Level.NETHER);
                mUpdate.invoke(mapItem, nether, player, dataNoise);
                int noiseColorId = (dataNoise.colors[65 + 64 * 128] & 0xFF) >> 2;
                int dirtId = Blocks.DIRT.defaultBlockState().getMapColor(nether, BlockPos.ZERO).id;
                int stoneId = Blocks.STONE.defaultBlockState().getMapColor(nether, BlockPos.ZERO).id;
                check(noiseColorId == dirtId || noiseColorId == stoneId,
                    "i1401: baseline nether map draws dirt/stone noise, got " + noiseColorId);

                // Override dim=-1 to y=64: client level still sees hasCeiling=true and height=127.
                check(Mc264ServerPolicy.setMapScan(1, -1, 64, nether.getMinY(), nether.getMaxY()),
                    "i1401: set nether scan y=64");
                check(!Mc264ServerPolicy.mapHasCeiling(ceilingType, nether), "i1401: server hasCeiling=false");
                check(Mc264ServerPolicy.mapHasCeiling(ceilingType, cliNether), "i1401: client ignored");
                checkEq(64, Mc264ServerPolicy.mapScanHeight(
                    chunk, net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, 1, 0, nether),
                    "i1401: server mapScanHeight=64");
                checkEq(127, Mc264ServerPolicy.mapScanHeight(
                    chunk, net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, 1, 0, cliNether),
                    "i1401: client mapScanHeight stays 127");

                var data64 = net.minecraft.world.level.saveddata.maps.MapItemSavedData.createFresh(
                    0.0, 0.0, (byte) 0, false, false, Level.NETHER);
                mUpdate.invoke(mapItem, nether, player, data64);
                int c0 = (data64.colors[65 + 64 * 128] & 0xFF) >> 2;
                int c1 = (data64.colors[65 + 65 * 128] & 0xFF) >> 2;
                int c2 = (data64.colors[65 + 66 * 128] & 0xFF) >> 2;
                int c3 = (data64.colors[65 + 67 * 128] & 0xFF) >> 2;
                checkEq(Blocks.NETHERRACK.defaultBlockState().getMapColor(nether, BlockPos.ZERO).id, c0,
                    "i1401: (1,0) scans through air to netherrack at 32");
                checkEq(Blocks.GOLD_BLOCK.defaultBlockState().getMapColor(nether, BlockPos.ZERO).id, c1,
                    "i1401: (1,1) stops immediately on solid gold_block at 64");
                checkEq(Blocks.LAVA.defaultBlockState().getMapColor(nether, BlockPos.ZERO).id, c2,
                    "i1401: (1,2) scans to lava at 31");
                checkEq(net.minecraft.world.level.material.MapColor.NONE.id, c3,
                    "i1401: (1,3) all-air column terminates cleanly at MapColor.NONE");

                // Boundary y = minY (0) and y = maxY (255).
                check(Mc264ServerPolicy.setMapScan(1, -1, 0, 0, 255), "i1401: set y=minY=0");
                var data0 = net.minecraft.world.level.saveddata.maps.MapItemSavedData.createFresh(
                    0.0, 0.0, (byte) 0, false, false, Level.NETHER);
                mUpdate.invoke(mapItem, nether, player, data0);
                checkEq(Blocks.DIAMOND_BLOCK.defaultBlockState().getMapColor(nether, BlockPos.ZERO).id,
                    (data0.colors[65 + 68 * 128] & 0xFF) >> 2, "i1401: y=0 reads diamond_block at minY");

                check(Mc264ServerPolicy.setMapScan(1, -1, 255, 0, 255), "i1401: set y=maxY=255");
                var data255 = net.minecraft.world.level.saveddata.maps.MapItemSavedData.createFresh(
                    0.0, 0.0, (byte) 0, false, false, Level.NETHER);
                mUpdate.invoke(mapItem, nether, player, data255);
                checkEq(Blocks.EMERALD_BLOCK.defaultBlockState().getMapColor(nether, BlockPos.ZERO).id,
                    (data255.colors[65 + 68 * 128] & 0xFF) >> 2, "i1401: y=255 reads emerald_block at maxY");

                // Custom dimension isolation + caching.
                ResourceKey<Level> customKey = ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION,
                    net.minecraft.resources.Identifier.parse("map_test:cavern"));
                int customId = Mc264WorldIdentity.dimensionId(customKey);
                StubLevel custom = makeLevel(unsafe, customKey, false);
                custom.minY = -32;
                custom.height = 128; // maxY = 95
                custom.dimType = ceilingType;
                check(Mc264ServerPolicy.mapHasCeiling(ceilingType, custom), "i1401: custom dim unaffected");
                check(Mc264ServerPolicy.setMapScan(1, customId, 50, -32, 95), "i1401: set custom dim 50");
                check(!Mc264ServerPolicy.mapHasCeiling(ceilingType, custom), "i1401: custom dim hasCeiling=false");
                checkEq(50, Mc264ServerPolicy.mapScanHeight(
                    chunk, net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, 0, 0, custom),
                    "i1401: custom dim height 50");

                // Removing override restores ceiling noise.
                check(Mc264ServerPolicy.setMapScan(1, -1, Integer.MIN_VALUE, 0, 255), "i1401: clear nether");
                check(Mc264ServerPolicy.mapHasCeiling(ceilingType, nether), "i1401: nether ceiling restored");
            } finally {
                Mc264ServerPolicy.reset();
            }
        }

        private static void testIssue1373MovementCheckBootstrap(
            Object unsafe, Mc264Adapter adapter, com.marrow.hostcore.HostCoreRuntime rt
        ) throws Exception {
            java.lang.reflect.Method alloc = unsafe.getClass().getMethod("allocateInstance", Class.class);
            PolicyStubServer srv = (PolicyStubServer) alloc.invoke(unsafe, PolicyStubServer.class);
            srv.sameThread = true;
            net.minecraft.server.dedicated.DedicatedPlayerList pl =
                (net.minecraft.server.dedicated.DedicatedPlayerList) alloc.invoke(
                    unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
            java.util.List<net.minecraft.server.level.ServerPlayer> playerList = new java.util.ArrayList<>();
            setPrivField(pl, net.minecraft.server.players.PlayerList.class, "players", playerList);
            srv.stubPlayers = pl;

            java.util.UUID uuid = java.util.UUID.fromString("13731373-1111-4000-8000-000000000077");
            Object profile = Class.forName("com.mojang.authlib.GameProfile")
                .getConstructor(java.util.UUID.class, String.class).newInstance(uuid, "Runner");
            net.minecraft.server.level.ServerPlayer sp =
                (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            setPrivField(sp, net.minecraft.world.entity.Entity.class, "id", 77);
            setPrivField(sp, net.minecraft.world.entity.Entity.class, "uuid", uuid);
            setPrivField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
            setPrivField(sp, net.minecraft.world.entity.player.Player.class, "gameProfile", profile);
            setPrivField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);
            playerList.add(sp);

            net.minecraft.server.network.ServerGamePacketListenerImpl listener =
                (net.minecraft.server.network.ServerGamePacketListenerImpl) alloc.invoke(
                    unsafe, net.minecraft.server.network.ServerGamePacketListenerImpl.class);
            listener.player = sp;

            java.lang.reflect.Field srvF = Mc264Adapter.class.getDeclaredField("server");
            srvF.setAccessible(true);
            Object prevSrv = srvF.get(adapter);
            java.lang.reflect.Field stopF = Mc264Adapter.class.getDeclaredField("serverStopping");
            stopF.setAccessible(true);
            boolean prevStop = stopF.getBoolean(adapter);
            Mc264ServerPolicy.reset();
            try {
                srvF.set(adapter, srv);
                stopF.setBoolean(adapter, false);
                byte[] out = new byte[1];
                byte[] dis = encodeMoveCheckHc(3, 77, 0, "im_fast");
                byte[] en = encodeMoveCheckHc(3, 77, 1, "im_fast");

                // Reject player_id == 0 and missing player.
                byte[] z = encodeMoveCheckHc(3, 0, 0, "im_fast");
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 900, z, z.length, out, 1), "i1373/bs: pid 0 rc");
                checkEq(0, out[0], "i1373/bs: pid 0 false");
                byte[] miss = encodeMoveCheckHc(3, 999, 0, "im_fast");
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 900, miss, miss.length, out, 1), "i1373/bs: miss rc");
                checkEq(0, out[0], "i1373/bs: miss false");

                // Reject off-thread, stopping server, disconnected, removed.
                srv.sameThread = false;
                Mc264ServerPolicy.handleSyncCall(adapter, 900, dis, dis.length, out, 1);
                checkEq(0, out[0], "i1373/bs: off-thread false");
                srv.sameThread = true;

                stopF.setBoolean(adapter, true);
                Mc264ServerPolicy.handleSyncCall(adapter, 900, dis, dis.length, out, 1);
                checkEq(0, out[0], "i1373/bs: stopping false");
                stopF.setBoolean(adapter, false);

                setPrivField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", true);
                Mc264ServerPolicy.handleSyncCall(adapter, 900, dis, dis.length, out, 1);
                checkEq(0, out[0], "i1373/bs: disconnected false");
                setPrivField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);

                setPrivField(sp, net.minecraft.world.entity.Entity.class, "removalReason",
                    net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                Mc264ServerPolicy.handleSyncCall(adapter, 900, dis, dis.length, out, 1);
                checkEq(0, out[0], "i1373/bs: removed false");
                setPrivField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);

                // Valid disable -> shouldSkipMovementCheck(listener) true, false when removed, false after re-enable.
                check(!Mc264ServerPolicy.shouldSkipMovementCheck(listener), "i1373/bs: default false");
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 900, dis, dis.length, out, 1), "i1373/bs: dis rc");
                checkEq(1, out[0], "i1373/bs: dis true");
                check(Mc264ServerPolicy.shouldSkipMovementCheck(listener), "i1373/bs: skip true");
                check(rt.diagnostics().toJson().contains("Runner"), "i1373/bs: audit log has player name");

                setPrivField(sp, net.minecraft.world.entity.Entity.class, "removalReason",
                    net.minecraft.world.entity.Entity.RemovalReason.KILLED);
                check(!Mc264ServerPolicy.shouldSkipMovementCheck(listener), "i1373/bs: removed never skipped");
                setPrivField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);

                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 900, en, en.length, out, 1), "i1373/bs: en rc");
                checkEq(1, out[0], "i1373/bs: en true");
                check(!Mc264ServerPolicy.shouldSkipMovementCheck(listener), "i1373/bs: skip false after enable");

                // Disable again and verify onPlayerLeave(ServerPlayer) clears it.
                Mc264ServerPolicy.handleSyncCall(adapter, 900, dis, dis.length, out, 1);
                check(Mc264ServerPolicy.shouldSkipMovementCheck(listener), "i1373/bs: re-disabled");
                Mc264ServerPolicy.onPlayerLeave(sp);
                check(!Mc264ServerPolicy.shouldSkipMovementCheck(listener), "i1373/bs: cleared on leave");
            } finally {
                srvF.set(adapter, prevSrv);
                stopF.setBoolean(adapter, prevStop);
                Mc264ServerPolicy.reset();
            }
        }

        private static final class StubMergeItemEntity extends net.minecraft.world.entity.item.ItemEntity {
            net.minecraft.world.item.ItemStack stack;
            private StubMergeItemEntity() { super(null, 0.0, 0.0, 0.0, net.minecraft.world.item.ItemStack.EMPTY); }
            @Override public net.minecraft.world.item.ItemStack getItem() { return stack; }
        }

        private static net.minecraft.world.entity.item.ItemEntity allocStubItemEntity(
            Object unsafe, java.lang.reflect.Method alloc, net.minecraft.world.level.Level lvl,
            net.minecraft.world.item.ItemStack stack
        ) throws Exception {
            StubMergeItemEntity e = (StubMergeItemEntity) alloc.invoke(unsafe, StubMergeItemEntity.class);
            java.lang.reflect.Field lf = net.minecraft.world.entity.Entity.class.getDeclaredField("level");
            lf.setAccessible(true);
            lf.set(e, lvl);
            e.stack = stack;
            return e;
        }

        private static void testIssue1448RandomTickPolicyBootstrap(
            Object unsafe, Mc264Adapter adapter, ServerLevel serverLevel
        ) throws Exception {
            Mc264ServerPolicy.reset();
            java.lang.reflect.Method alloc = unsafe.getClass().getMethod("allocateInstance", Class.class);
            PolicyStubServer srv = (PolicyStubServer) alloc.invoke(unsafe, PolicyStubServer.class);
            srv.sameThread = true;
            Field srvField = Mc264Adapter.class.getDeclaredField("server");
            srvField.setAccessible(true);
            Object prevSrv = srvField.get(adapter);
            srvField.set(adapter, srv);
            try {
                byte[] out = new byte[1];
                long wheat = com.marrow.hostcore.Xxh64.hash("minecraft:wheat");
                long unknown = com.marrow.hostcore.Xxh64.hash("marrow_test:does_not_exist_1448");
                // Unknown block rejected for rate < 1.0 and watch = true.
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 906, encodeRtRateHc(0, unknown, 0.0f), 16, out, 1), "i1448/boot: unknown rate rc");
                checkEq(0, out[0], "i1448/boot: unknown rate rejected");
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 907, encodeRtWatchHc(0, unknown, 1), 13, out, 1), "i1448/boot: unknown watch rc");
                checkEq(0, out[0], "i1448/boot: unknown watch rejected");
                // Off-thread rejected.
                srv.sameThread = false;
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 906, encodeRtRateHc(0, wheat, 0.0f), 16, out, 1), "i1448/boot: off-thread rc");
                checkEq(0, out[0], "i1448/boot: off-thread rejected");
                srv.sameThread = true;
                // Known block accepted; rate == 0.0 skips BlockState.randomTick without touching level/random.
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 906, encodeRtRateHc(0, wheat, 0.0f), 16, out, 1), "i1448/boot: wheat 0.0 rc");
                checkEq(1, out[0], "i1448/boot: wheat 0.0 ok");
                Mc264ServerPolicy.onBlockRandomTick(
                    net.minecraft.world.level.block.Blocks.WHEAT.defaultBlockState(),
                    null, net.minecraft.core.BlockPos.ZERO, null);
                // Watch accepted and removed cleanly.
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 907, encodeRtWatchHc(0, wheat, 1), 13, out, 1), "i1448/boot: wheat watch rc");
                checkEq(1, out[0], "i1448/boot: wheat watch ok");
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 907, encodeRtWatchHc(0, wheat, 0), 13, out, 1), "i1448/boot: wheat unwatch rc");
                checkEq(1, out[0], "i1448/boot: wheat unwatch ok");
                checkEq(1, Mc264ServerPolicy.handleSyncCall(adapter, 906, encodeRtRateHc(0, wheat, 1.0f), 16, out, 1), "i1448/boot: wheat clear rc");
                checkEq(1, out[0], "i1448/boot: wheat clear ok");
                check(!Mc264ServerPolicy.hasAnyRandomTickRule(), "i1448/boot: inactive after clear");
            } finally {
                srvField.set(adapter, prevSrv);
                Mc264ServerPolicy.reset();
            }
        }

        private static void testIssue1374ItemMergeRuleBootstrap(
            Object unsafe, Mc264Adapter adapter, ServerLevel serverLevel, ServerLevel clientLevel
        ) throws Exception {
            java.lang.reflect.Method alloc = unsafe.getClass().getMethod("allocateInstance", Class.class);
            PolicyStubServer srv = (PolicyStubServer) alloc.invoke(unsafe, PolicyStubServer.class);
            srv.sameThread = true;

            net.minecraft.tags.TagKey<net.minecraft.world.item.Item> wideTag =
                net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM,
                    net.minecraft.resources.Identifier.parse("example:merge_wide"));
            net.minecraft.tags.TagKey<net.minecraft.world.item.Item> blockTag =
                net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM,
                    net.minecraft.resources.Identifier.parse("example:merge_never"));
            long wideHash = Xxh64.hash("example:merge_wide");
            long blockHash = Xxh64.hash("example:merge_never");
            net.minecraft.core.Holder.Reference<net.minecraft.world.item.Item> cobbleH =
                BuiltInRegistries.ITEM.getOrThrow(net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.parse("minecraft:cobblestone")));
            net.minecraft.core.Holder.Reference<net.minecraft.world.item.Item> diamondH =
                BuiltInRegistries.ITEM.getOrThrow(net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.parse("minecraft:diamond")));
            BuiltInRegistries.ITEM.prepareTagReload(
                new net.minecraft.tags.TagLoader.LoadResult<>(
                    net.minecraft.core.registries.Registries.ITEM,
                    Map.of(wideTag, List.of(cobbleH, diamondH), blockTag, List.of(diamondH)))).apply();
            Mc264CollisionPolicy.onTagsUpdated();

            net.minecraft.core.Holder.Reference<net.minecraft.world.item.Item> dirtH =
                BuiltInRegistries.ITEM.getOrThrow(net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.parse("minecraft:dirt")));
            cobbleH.bindComponents(net.minecraft.core.component.DataComponentMap.EMPTY);
            diamondH.bindComponents(net.minecraft.core.component.DataComponentMap.EMPTY);
            dirtH.bindComponents(net.minecraft.core.component.DataComponentMap.EMPTY);
            net.minecraft.world.entity.item.ItemEntity cobble = allocStubItemEntity(
                unsafe, alloc, serverLevel, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 1));
            net.minecraft.world.entity.item.ItemEntity diamond = allocStubItemEntity(
                unsafe, alloc, serverLevel, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 1));
            net.minecraft.world.entity.item.ItemEntity dirt = allocStubItemEntity(
                unsafe, alloc, serverLevel, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIRT, 1));
            net.minecraft.world.entity.item.ItemEntity cliDiamond = allocStubItemEntity(
                unsafe, alloc, clientLevel, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 1));
            net.minecraft.world.phys.AABB base = new net.minecraft.world.phys.AABB(0, 0, 0, 1, 1, 1);

            java.lang.reflect.Field srvF = Mc264Adapter.class.getDeclaredField("server");
            srvF.setAccessible(true);
            Object prevSrv = srvF.get(adapter);
            java.lang.reflect.Field stopF = Mc264Adapter.class.getDeclaredField("serverStopping");
            stopF.setAccessible(true);
            boolean prevStop = stopF.getBoolean(adapter);
            Mc264ServerPolicy.reset();
            try {
                srvF.set(adapter, srv);
                stopF.setBoolean(adapter, false);
                byte[] out = new byte[1];

                // Default (no rules): vanilla inflate (0.5, 0.0, 0.5), never blocked.
                check(!Mc264ServerPolicy.shouldBlockItemMerge(cobble), "i1374/bs: default not blocked");
                check(Mc264ServerPolicy.inflateItemMergeBox(base, 0.5, 0.0, 0.5, cobble).equals(base.inflate(0.5, 0.0, 0.5)),
                    "i1374/bs: default box");

                // Off-thread and stopping server fail closed.
                byte[] allReq = encodeMergeRuleHc(1, 0L, 2.0f, 0.75f);
                srv.sameThread = false;
                Mc264ServerPolicy.handleSyncCall(adapter, 901, allReq, 20, out, 1);
                checkEq(0, out[0], "i1374/bs: off-thread false");
                srv.sameThread = true;
                stopF.setBoolean(adapter, true);
                Mc264ServerPolicy.handleSyncCall(adapter, 901, allReq, 20, out, 1);
                checkEq(0, out[0], "i1374/bs: stopping false");
                stopF.setBoolean(adapter, false);

                // Apply all-items (2.0, 0.75), wideTag (5.0, 1.5), blockTag (0.0, 0.0).
                Mc264ServerPolicy.handleSyncCall(adapter, 901, allReq, 20, out, 1);
                checkEq(1, out[0], "i1374/bs: set all");
                Mc264ServerPolicy.handleSyncCall(adapter, 901, encodeMergeRuleHc(1, wideHash, 5.0f, 1.5f), 20, out, 1);
                checkEq(1, out[0], "i1374/bs: set wide");
                Mc264ServerPolicy.handleSyncCall(adapter, 901, encodeMergeRuleHc(2, blockHash, 0.0f, 0.0f), 20, out, 1);
                checkEq(1, out[0], "i1374/bs: set never");

                // dirt -> all-items (2.0, 0.75); cobble -> wideTag (5.0, 1.5); diamond -> blockTag (0.0, blocked!).
                check(Mc264ServerPolicy.inflateItemMergeBox(base, 0.5, 0.0, 0.5, dirt).equals(base.inflate(2.0, 0.75, 2.0)),
                    "i1374/bs: dirt uses all-items rule");
                check(Mc264ServerPolicy.inflateItemMergeBox(base, 0.5, 0.0, 0.5, cobble).equals(base.inflate(5.0, 1.5, 5.0)),
                    "i1374/bs: cobble tag rule beats all-items");
                check(!Mc264ServerPolicy.shouldBlockItemMerge(cobble) && !Mc264ServerPolicy.shouldBlockItemMerge(dirt),
                    "i1374/bs: cobble/dirt not blocked");
                check(Mc264ServerPolicy.shouldBlockItemMerge(diamond),
                    "i1374/bs: diamond blocked by smallest matching tag rule (0.0)");
                // Client-side level is ignored.
                check(!Mc264ServerPolicy.shouldBlockItemMerge(cliDiamond), "i1374/bs: client level ignored");
                check(Mc264ServerPolicy.inflateItemMergeBox(base, 0.5, 0.0, 0.5, cliDiamond).equals(base.inflate(0.5, 0.0, 0.5)),
                    "i1374/bs: client level keeps vanilla box");

                // Tag reload removes diamond from blockTag -> diamond immediately falls back to wideTag (5.0, 1.5).
                BuiltInRegistries.ITEM.prepareTagReload(
                    new net.minecraft.tags.TagLoader.LoadResult<>(
                        net.minecraft.core.registries.Registries.ITEM,
                        Map.of(wideTag, List.of(cobbleH, diamondH), blockTag, List.of()))).apply();
                Mc264CollisionPolicy.onTagsUpdated();
                check(!Mc264ServerPolicy.shouldBlockItemMerge(diamond), "i1374/bs: diamond unblocked after tag reload");
                check(Mc264ServerPolicy.inflateItemMergeBox(base, 0.5, 0.0, 0.5, diamond).equals(base.inflate(5.0, 1.5, 5.0)),
                    "i1374/bs: diamond uses wideTag after tag reload");
            } finally {
                srvF.set(adapter, prevSrv);
                stopF.setBoolean(adapter, prevStop);
                Mc264ServerPolicy.reset();
            }
        }


        private static void testIssue1969WaypointsBootstrap() {
            Mc264ServerPolicy.reset();
            try {
                var defStyle = Mc264ServerPolicy.resolveWaypointStyle(null, 0L);
                var defStyle2 = Mc264ServerPolicy.resolveWaypointStyle(null, com.marrow.hostcore.Xxh64.hash("minecraft:default"));
                var bowStyle = Mc264ServerPolicy.resolveWaypointStyle(null, com.marrow.hostcore.Xxh64.hash("minecraft:bowtie"));
                var badStyle = Mc264ServerPolicy.resolveWaypointStyle(null, com.marrow.hostcore.Xxh64.hash("minecraft:nope"));
                check(defStyle == net.minecraft.world.waypoints.WaypointStyleAssets.DEFAULT, "i1969b: style 0 -> DEFAULT");
                check(defStyle2 == net.minecraft.world.waypoints.WaypointStyleAssets.DEFAULT, "i1969b: style default");
                check(bowStyle == net.minecraft.world.waypoints.WaypointStyleAssets.BOWTIE, "i1969b: style bowtie");
                check(badStyle == null, "i1969b: unknown style null");

                java.util.UUID p1 = java.util.UUID.fromString("00000000-0000-4000-8000-000000001969");
                java.util.List<net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket> pkts = new java.util.ArrayList<>();
                var over = net.minecraft.world.level.Level.OVERWORLD;
                var nether = net.minecraft.world.level.Level.NETHER;

                // 1. Insert -> add (1 pkt).
                checkEq(1, Mc264ServerPolicy.upsertWaypoint(1, p1, 10L, over, 1, 64, 2, 0x00112233, defStyle, pkts::add), "i1969b: add");
                checkEq(1, pkts.size(), "i1969b: add pkt");
                // 2. Identical -> no-op (0 pkts).
                pkts.clear();
                checkEq(4, Mc264ServerPolicy.upsertWaypoint(1, p1, 10L, over, 1, 64, 2, 0x00112233, defStyle, pkts::add), "i1969b: noop");
                checkEq(0, pkts.size(), "i1969b: noop pkt");
                // 3. Position-only change -> update (1 pkt).
                pkts.clear();
                checkEq(2, Mc264ServerPolicy.upsertWaypoint(1, p1, 10L, over, 5, 64, 2, 0x00112233, defStyle, pkts::add), "i1969b: pos update");
                checkEq(1, pkts.size(), "i1969b: pos update pkt");
                // 4. Icon (color/style) change -> remove + add (2 pkts).
                pkts.clear();
                checkEq(3, Mc264ServerPolicy.upsertWaypoint(1, p1, 10L, over, 5, 64, 2, 0x00445566, bowStyle, pkts::add), "i1969b: icon replace");
                checkEq(2, pkts.size(), "i1969b: icon replace pkts");
                // 5. Different mod slot cannot remove slot 1's waypoint.
                pkts.clear();
                check(!Mc264ServerPolicy.removeWaypointEntry(2, p1, 10L, pkts::add), "i1969b: cross-slot remove blocked");
                checkEq(1, Mc264ServerPolicy.waypointCountForTest(), "i1969b: still 1");
                // 6. Dimension change prunes old overworld waypoint (remove + add).
                pkts.clear();
                checkEq(1, Mc264ServerPolicy.upsertWaypoint(1, p1, 20L, nether, 0, 70, 0, ServerPolicyCodec.WAYPOINT_COLOR_DEFAULT, defStyle, pkts::add), "i1969b: dim change add");
                checkEq(2, pkts.size(), "i1969b: dim prune + add");
                checkEq(1, Mc264ServerPolicy.waypointCountForTest(), "i1969b: only nether left");
                // 7. Per-(mod, player) cap = 64.
                for (int k = 100; k < 163; k++) {
                    checkEq(1, Mc264ServerPolicy.upsertWaypoint(1, p1, k, nether, k, 64, 0, 0, defStyle, null), "i1969b: fill " + k);
                }
                checkEq(64, Mc264ServerPolicy.waypointCountForTest(), "i1969b: cap 64");
                checkEq(0, Mc264ServerPolicy.upsertWaypoint(1, p1, 999L, nether, 0, 64, 0, 0, defStyle, null), "i1969b: 65th refused");
                // Slot 2 still has its own 64-entry quota for p1.
                checkEq(1, Mc264ServerPolicy.upsertWaypoint(2, p1, 1L, nether, 0, 64, 0, 0, defStyle, null), "i1969b: slot 2 ok");
                // 8. clearSlot(1) clears slot 1 only.
                Mc264ServerPolicy.clearSlot(1);
                checkEq(1, Mc264ServerPolicy.waypointCountForTest(), "i1969b: clearSlot 1");
                // 9. onPlayerLeave clears remaining.
                Mc264ServerPolicy.onPlayerLeave(p1);
                checkEq(0, Mc264ServerPolicy.waypointCountForTest(), "i1969b: leave clears");
                check(!Mc264ServerPolicy.hasAnyWaypoint(), "i1969b: idle after leave");
            } finally {
                Mc264ServerPolicy.reset();
            }
        }

        private static void testIssue1585BossBarsBootstrap() {
            Mc264ServerPolicy.reset();
            try {
                var c1 = net.minecraft.network.chat.Component.literal("Invoker");
                var c2 = net.minecraft.network.chat.Component.literal("Invoker II");
                check(Mc264ServerPolicy.setBossBar(1, 10L, c1, 0.75f, 5, 2, 0x7), "i1585/bs: create");
                var ev = Mc264ServerPolicy.getBossBar(1, 10L);
                check(ev != null && ev.getProgress() == 0.75f
                    && ev.getColor() == net.minecraft.world.BossEvent.BossBarColor.PURPLE
                    && ev.getOverlay() == net.minecraft.world.BossEvent.BossBarOverlay.NOTCHED_10
                    && ev.shouldDarkenScreen() && ev.shouldPlayBossMusic() && ev.shouldCreateWorldFog(),
                    "i1585/bs: initial fields");
                // Update in place preserves the same ServerBossEvent UUID/instance.
                check(Mc264ServerPolicy.setBossBar(1, 10L, c2, 0.25f, 2, 0, 0), "i1585/bs: update");
                check(Mc264ServerPolicy.getBossBar(1, 10L) == ev && ev.getProgress() == 0.25f
                    && ev.getColor() == net.minecraft.world.BossEvent.BossBarColor.RED
                    && !ev.shouldDarkenScreen() && !ev.shouldPlayBossMusic() && !ev.shouldCreateWorldFog(),
                    "i1585/bs: updated fields");
                // Same key in slot 2 is isolated from slot 1.
                check(Mc264ServerPolicy.setBossBar(2, 10L, c1, 1.0f, 0, 0, 0), "i1585/bs: s2 same key");
                check(Mc264ServerPolicy.removeBossBar(1, 10L), "i1585/bs: rm s1");
                check(!Mc264ServerPolicy.removeBossBar(1, 10L), "i1585/bs: rm s1 again false");
                check(Mc264ServerPolicy.getBossBar(2, 10L) != null, "i1585/bs: s2 untouched");
                Mc264ServerPolicy.reset();
                // Caps: 64/slot, 256 global (4 slots * 64 = 256).
                for (int s = 0; s < 4; s++) {
                    for (int i = 0; i < 64; i++) {
                        check(Mc264ServerPolicy.setBossBar(s, i, c1, 1.0f, 0, 0, 0), "i1585/bs: fill " + s + ":" + i);
                    }
                    check(!Mc264ServerPolicy.setBossBar(s, 999L, c1, 1.0f, 0, 0, 0), "i1585/bs: 65th rejected");
                    check(Mc264ServerPolicy.setBossBar(s, 0L, c2, 0.5f, 1, 1, 0), "i1585/bs: update at cap ok");
                }
                checkEq(256, Mc264ServerPolicy.bossBarCount(), "i1585/bs: global 256");
                check(!Mc264ServerPolicy.setBossBar(5, 0L, c1, 1.0f, 0, 0, 0), "i1585/bs: 257th rejected");
                Mc264CollisionPolicy.clearSlot(null, 2);
                checkEq(192, Mc264ServerPolicy.bossBarCount(), "i1585/bs: clearSlot(2) -> 192");
                checkEq(0, Mc264ServerPolicy.bossBarCountForSlot(2), "i1585/bs: s2 count 0");
                Mc264ServerPolicy.onBeforeServerStop(null, null);
                check(!Mc264ServerPolicy.hasAnyBossBar() && Mc264ServerPolicy.bossBarCount() == 0, "i1585/bs: stop clears all");
            } finally {
                Mc264ServerPolicy.reset();
            }
        }

        private static final double HALF_WIDTH = 0.125;
        private static final double STAND_HEIGHT = 0.9875;
        private static final double EPS = 1.0e-6;

        private static final class StubLightEngine extends net.minecraft.server.level.ThreadedLevelLightEngine {
            List<BlockPos> checked;

            StubLightEngine() {
                super(null, null, false, null, null);
            }

            @Override
            public void checkBlock(BlockPos pos) {
                if (checked != null) checked.add(pos.immutable());
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            StubLightEngine lightEngine;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.server.level.ThreadedLevelLightEngine getLightEngine() {
                return lightEngine;
            }
        }

        private static final class StubLevelChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Level owner;
            net.minecraft.world.level.ChunkPos cpos;

            StubLevelChunk() {
                super(null, null);
            }

            @Override
            public Level getLevel() {
                return owner;
            }

            @Override
            public net.minecraft.world.level.ChunkPos getPos() {
                return cpos;
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return owner.getBlockState(pos);
            }

            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public int getHeight(net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z) {
                return 127;
            }
        }

        private static final class StubCollisionContext extends net.minecraft.world.phys.shapes.EntityCollisionContext {
            StubCollisionContext(net.minecraft.world.entity.Entity entity) {
                super(false, false, 64.0, net.minecraft.world.item.ItemStack.EMPTY, false, entity);
            }
        }

        private static final class StubLiving extends net.minecraft.world.entity.decoration.ArmorStand {
            Level lvl;
            BlockPos atPos;
            BlockPos belowPos;
            boolean grounded;
            boolean hasPassenger;
            net.minecraft.world.entity.LivingEntity controller;
            net.minecraft.world.entity.Entity controlledVehicle;

            @Override
            public net.minecraft.world.entity.Entity getControlledVehicle() {
                return controlledVehicle;
            }

            StubLiving() {
                super(null, null);
            }

            @Override
            public Level level() {
                return lvl;
            }

            @Override
            public BlockPos blockPosition() {
                return atPos;
            }

            @Override
            public BlockPos getBlockPosBelowThatAffectsMyMovement() {
                return belowPos;
            }

            @Override
            public boolean onGround() {
                return grounded;
            }

            @Override
            public boolean isInLiquid() {
                return false;
            }

            @Override
            public boolean isVehicle() {
                return hasPassenger || controller != null;
            }

            @Override
            public net.minecraft.world.entity.LivingEntity getControllingPassenger() {
                return controller;
            }
        }

        /** Loads one entire package inside a child loader so package-private/protected access stays valid. */
        private static final class PackagePatchLoader extends ClassLoader {
            private final String pkgPrefix;
            private final String patchedName;
            private final byte[] patchedBytes;

            PackagePatchLoader(ClassLoader parent, String pkgPrefix, String patchedName, byte[] patchedBytes) {
                super(parent);
                this.pkgPrefix = pkgPrefix;
                this.patchedName = patchedName;
                this.patchedBytes = patchedBytes;
            }

            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith(pkgPrefix)) {
                    synchronized (getClassLoadingLock(name)) {
                        Class<?> c = findLoadedClass(name);
                        if (c == null) {
                            byte[] bytes;
                            if (name.equals(patchedName)) {
                                bytes = patchedBytes;
                            } else {
                                String res = name.replace('.', '/') + ".class";
                                try (InputStream in = getParent().getResourceAsStream(res)) {
                                    if (in == null) throw new ClassNotFoundException(name);
                                    bytes = in.readAllBytes();
                                } catch (IOException ex) {
                                    throw new ClassNotFoundException(name, ex);
                                }
                            }
                            c = defineClass(name, bytes, 0, bytes.length);
                        }
                        if (resolve) resolveClass(c);
                        return c;
                    }
                }
                return super.loadClass(name, resolve);
            }
        }

        private static final class StubLevel extends ServerLevel {
            private Map<Long, BlockState> blocks;
            private ResourceKey<Level> dimKey;
            private boolean clientSide;
            private StubChunkCache chunkCache;
            private net.minecraft.world.level.dimension.DimensionType dimType;
            private StubLevelChunk mapChunk;
            private int minY;
            private int height;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            void put(BlockPos pos, BlockState state) {
                blocks.put(pos.asLong(), state);
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return blocks.getOrDefault(pos.asLong(), Blocks.AIR.defaultBlockState());
            }

            @Override
            public BlockGetter getChunkForCollisions(int chunkX, int chunkZ) {
                return this;
            }

            @Override
            public boolean isClientSide() {
                return clientSide;
            }

            @Override
            public ResourceKey<Level> dimension() {
                return dimKey;
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean hasChunk(int chunkX, int chunkZ) {
                return true;
            }

            @Override
            public boolean isInValidBounds(BlockPos pos) {
                return pos.getY() >= -64 && pos.getY() < 320;
            }

            @Override
            public int getMinY() {
                return height > 0 ? minY : -64;
            }

            @Override
            public int getHeight() {
                return height > 0 ? height : 384;
            }

            @Override
            public net.minecraft.world.level.dimension.DimensionType dimensionType() {
                return dimType;
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunk(int cx, int cz) {
                return mapChunk;
            }

            @Override
            public net.minecraft.server.level.ServerChunkCache getChunkSource() {
                return chunkCache;
            }

            @Override
            public net.minecraft.server.MinecraftServer getServer() {
                return null;
            }
        }

        private static final class SingleClassLoader extends ClassLoader {
            private final String targetName;
            private final byte[] targetBytes;

            SingleClassLoader(ClassLoader parent, String targetName, byte[] targetBytes) {
                super(parent);
                this.targetName = targetName;
                this.targetBytes = targetBytes;
            }

            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (targetName.equals(name)) {
                    synchronized (getClassLoadingLock(name)) {
                        Class<?> c = findLoadedClass(name);
                        if (c == null) {
                            c = defineClass(name, targetBytes, 0, targetBytes.length);
                        }
                        if (resolve) resolveClass(c);
                        return c;
                    }
                }
                return super.loadClass(name, resolve);
            }
        }

        private static StubLevel makeLevel(Object unsafe, ResourceKey<Level> dim, boolean clientSide) throws Exception {
            StubLevel lvl = StubLevel.class.cast(
                Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(unsafe, StubLevel.class));
            lvl.blocks = new HashMap<>();
            lvl.dimKey = dim;
            lvl.clientSide = clientSide;
            // Stone floor at y = 63 (top surface y = 64.0) under the test column.
            for (int x = -4; x <= 0; x++) {
                for (int z = 0; z <= 10; z++) {
                    lvl.put(new BlockPos(x, 63, z), Blocks.STONE.defaultBlockState());
                }
            }
            return lvl;
        }

        private static Constructor<?> loadPatchedBlockCollisions(
            ClassLoader parent, byte[] raw, boolean dedicatedServer, ClassHierarchyResolver resolver
        ) throws Exception {
            byte[] patched = Mc264Hooks.patchClass(Mc264Hooks.CLS_BLOCK_COLLISIONS, raw, dedicatedServer, resolver);
            check(patched != null && patched.length > 0, "patched BlockCollisions (dedicated=" + dedicatedServer + ")");
            List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
            check(errs.isEmpty(), "verified patched BlockCollisions (dedicated=" + dedicatedServer + "): " + errs);
            String binName = Mc264Hooks.CLS_BLOCK_COLLISIONS.replace('/', '.');
            Class<?> cls = new SingleClassLoader(parent, binName, patched).loadClass(binName);
            return cls.getConstructor(
                CollisionGetter.class, CollisionContext.class, AABB.class, boolean.class, BiFunction.class);
        }

        private static List<VoxelShape> collectShapes(Constructor<?> ctor, CollisionGetter level, AABB box)
            throws Exception {
            BiFunction<BlockPos.MutableBlockPos, VoxelShape, VoxelShape> provider = (p, s) -> s;
            Iterator<?> it = (Iterator<?>) ctor.newInstance(level, CollisionContext.empty(), box, Boolean.FALSE, provider);
            List<VoxelShape> out = new ArrayList<>();
            while (it.hasNext()) {
                out.add((VoxelShape) it.next());
            }
            return out;
        }

        private static List<BlockPos> collectPositions(Constructor<?> ctor, CollisionGetter level, AABB box)
            throws Exception {
            BiFunction<BlockPos.MutableBlockPos, VoxelShape, BlockPos> provider = (p, s) -> p.immutable();
            Iterator<?> it = (Iterator<?>) ctor.newInstance(level, CollisionContext.empty(), box, Boolean.FALSE, provider);
            List<BlockPos> out = new ArrayList<>();
            while (it.hasNext()) {
                out.add((BlockPos) it.next());
            }
            return out;
        }

        private static AABB smallStandBox(double x, double y, double z) {
            return new AABB(x - HALF_WIDTH, y, z - HALF_WIDTH, x + HALF_WIDTH, y + STAND_HEIGHT, z + HALF_WIDTH);
        }

        private static double simulateDrop(Constructor<?> ctor, CollisionGetter level, double x, double startY, double z)
            throws Exception {
            AABB box = smallStandBox(x, startY, z);
            double vy = 0.0;
            for (int tick = 0; tick < 25; tick++) {
                vy -= 0.08;
                List<VoxelShape> shapes = collectShapes(ctor, level, box.expandTowards(0.0, vy, 0.0));
                double dy = Shapes.collide(Direction.Axis.Y, box, shapes, vy);
                box = box.move(0.0, dy, 0.0);
                vy = (dy != vy) ? 0.0 : vy * 0.98;
            }
            return box.minY;
        }

        private static double simulateMoveZ(
            Constructor<?> ctor, CollisionGetter level, double x, double y, double startZ, double dz
        ) throws Exception {
            AABB box = smallStandBox(x, y, startZ);
            List<VoxelShape> shapes = collectShapes(ctor, level, box.expandTowards(0.0, 0.0, dz));
            double actual = Shapes.collide(Direction.Axis.Z, box, shapes, dz);
            box = box.move(0.0, 0.0, actual);
            return 0.5 * (box.minZ + box.maxZ);
        }

        private static void checkNear(double exp, double got, String msg) {
            check(Math.abs(exp - got) <= EPS, msg + ": expected " + exp + " got " + got);
        }

        private static net.minecraft.world.level.chunk.LightChunkGetter makeLightChunkGetter(StubLevel level) {
            return new net.minecraft.world.level.chunk.LightChunkGetter() {
                @Override
                public net.minecraft.world.level.chunk.LightChunk getChunkForLighting(int cx, int cz) {
                    return new net.minecraft.world.level.chunk.LightChunk() {
                        @Override
                        public void findBlockLightSources(java.util.function.BiConsumer<BlockPos, BlockState> out) {
                            for (Map.Entry<Long, BlockState> e : level.blocks.entrySet()) {
                                long pl = e.getKey().longValue();
                                int bx = BlockPos.getX(pl);
                                int bz = BlockPos.getZ(pl);
                                if ((bx >> 4) == cx && (bz >> 4) == cz && e.getValue().getLightEmission() != 0) {
                                    out.accept(new BlockPos(bx, BlockPos.getY(pl), bz), e.getValue());
                                }
                            }
                        }

                        @Override
                        public net.minecraft.world.level.lighting.ChunkSkyLightSources getSkyLightSources() {
                            return null;
                        }

                        @Override
                        public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos) {
                            return null;
                        }

                        @Override
                        public BlockState getBlockState(BlockPos pos) {
                            return level.getBlockState(pos);
                        }

                        @Override
                        public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) {
                            return net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState();
                        }

                        @Override
                        public int getHeight() {
                            return 384;
                        }

                        @Override
                        public int getMinY() {
                            return -64;
                        }
                    };
                }

                @Override
                public BlockGetter getLevel() {
                    return level;
                }
            };
        }

        private static Object newPatchedBlockLightEngine(
            ClassLoader parent, byte[] rawBle, boolean dedicated, ClassHierarchyResolver resolver,
            net.minecraft.world.level.chunk.LightChunkGetter getter
        ) throws Exception {
            byte[] patched = Mc264Hooks.patchClass(Mc264Hooks.CLS_BLOCK_LIGHT_ENGINE, rawBle, dedicated, resolver);
            check(patched != null && patched.length > 0, "patched BlockLightEngine (dedicated=" + dedicated + ")");
            List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
            check(errs.isEmpty(), "verified patched BlockLightEngine (dedicated=" + dedicated + "): " + errs);
            String bin = Mc264Hooks.CLS_BLOCK_LIGHT_ENGINE.replace('/', '.');
            PackagePatchLoader loader = new PackagePatchLoader(
                parent, "net.minecraft.world.level.lighting.", bin, patched);
            Class<?> cls = loader.loadClass(bin);
            return cls.getConstructor(net.minecraft.world.level.chunk.LightChunkGetter.class).newInstance(getter);
        }

        private static void testIssue1325ImitateLightAndFriction(
            Object unsafe, Mc264Adapter adapter, MarrowBlock facade, ClassLoader cl, ClassHierarchyResolver resolver
        ) throws Exception {
            Mc264BlockExtras.reset();
            var alloc = Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class);

            MarrowBlock brightFacade = adapter.registerBlock(
                1325, "elev_test:bright_facade",
                BlockBehaviour.Properties.of().lightLevel(_ -> 15),
                false, Shapes.block(), Shapes.block());
            // Custom block with non-finite/out-of-range movement values to verify runtime clamping/fallback.
            MarrowBlock weirdBlock = adapter.registerBlock(
                1326, "elev_test:weird_surface",
                BlockBehaviour.Properties.of().friction(Float.NaN).speedFactor(42.0f).jumpFactor(-2.0f),
                false, Shapes.block(), Shapes.block());

            BlockState facadeState = facade.defaultBlockState();
            BlockState brightState = brightFacade.defaultBlockState();
            BlockState light7 = Blocks.REDSTONE_TORCH.defaultBlockState();
            BlockState light12 = Blocks.LIGHT.defaultBlockState()
                .setValue(net.minecraft.world.level.block.LightBlock.LEVEL, 12);
            BlockState light14 = Blocks.TORCH.defaultBlockState();
            BlockState light15 = Blocks.REDSTONE_LAMP.defaultBlockState()
                .setValue(net.minecraft.world.level.block.RedstoneLampBlock.LIT, true);
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState ice = Blocks.ICE.defaultBlockState();
            BlockState blueIce = Blocks.BLUE_ICE.defaultBlockState();
            BlockState slime = Blocks.SLIME_BLOCK.defaultBlockState();
            BlockState soulSand = Blocks.SOUL_SAND.defaultBlockState();
            BlockState honey = Blocks.HONEY_BLOCK.defaultBlockState();
            checkEq(0, facadeState.getLightEmission(), "i1325 facade base light 0");
            checkEq(15, brightState.getLightEmission(), "i1325 brightFacade base light 15");
            checkEq(7, light7.getLightEmission(), "i1325 redstone_torch light 7");
            checkEq(12, light12.getLightEmission(), "i1325 light[level=12] is 12");
            checkEq(14, light14.getLightEmission(), "i1325 torch light 14");
            checkEq(15, light15.getLightEmission(), "i1325 lit redstone_lamp light 15");

            ResourceKey<Level> customDimKey = ResourceKey.create(
                net.minecraft.core.registries.Registries.DIMENSION,
                net.minecraft.resources.Identifier.parse("elev_test:pocket"));
            int customDimId = Mc264WorldIdentity.dimensionId(customDimKey);

            StubLevel srvLvl = makeLevel(unsafe, Level.OVERWORLD, false);
            srvLvl.blocks.clear();
            StubLightEngine srvLe = (StubLightEngine) alloc.invoke(unsafe, StubLightEngine.class);
            srvLe.checked = new ArrayList<>();
            StubChunkCache srvCc = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
            srvCc.lightEngine = srvLe;
            srvLvl.chunkCache = srvCc;

            StubLevel netherLvl = makeLevel(unsafe, Level.NETHER, false);
            netherLvl.blocks.clear();
            StubLevel customLvl = makeLevel(unsafe, customDimKey, false);
            customLvl.blocks.clear();
            StubLevel cliLvl = makeLevel(unsafe, Level.OVERWORLD, true);
            cliLvl.blocks.clear();

            List<String> clientChecks = new ArrayList<>();
            Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                @Override public Level levelForDim(int dim) { return dim == 0 ? cliLvl : null; }
                @Override public net.minecraft.world.entity.player.Player localPlayer() { return null; }
                @Override public boolean isClientThread() { return true; }
                @Override public void scheduleLightCheck(int dim, long posLong, boolean afterQueuedLight) {
                    clientChecks.add(dim + ":" + posLong + ":" + afterQueuedLight);
                }
            });

            // 1. Two instances of the SAME MarrowBlock in chunk (0, 0) emitting light 7 and 12.
            BlockPos posA = new BlockPos(2, 70, 2);
            BlockPos posB = new BlockPos(12, 70, 12);
            BlockPos posBright = new BlockPos(2, 70, 12);
            srvLvl.put(posA, facadeState);
            srvLvl.put(posB, facadeState);
            srvLvl.put(posBright, brightState);
            netherLvl.put(posA, facadeState);
            customLvl.put(posA, facadeState);
            cliLvl.put(posA, facadeState);
            cliLvl.put(posB, facadeState);

            byte[] rawBle;
            try (InputStream in = cl.getResourceAsStream(Mc264Hooks.CLS_BLOCK_LIGHT_ENGINE + ".class")) {
                check(in != null, "BlockLightEngine.class present");
                rawBle = in.readAllBytes();
            }
            var srvGetter = makeLightChunkGetter(srvLvl);
            var cliGetter = makeLightChunkGetter(cliLvl);
            Object ble = newPatchedBlockLightEngine(cl, rawBle, true, resolver, srvGetter);
            Class<?> bleCls = ble.getClass();
            var mUpdateSec = bleCls.getMethod("updateSectionStatus", net.minecraft.core.SectionPos.class, boolean.class);
            var mSetEnabled = bleCls.getMethod("setLightEnabled", net.minecraft.world.level.ChunkPos.class, boolean.class);
            var mCheckBlock = bleCls.getMethod("checkBlock", BlockPos.class);
            var mRun = bleCls.getMethod("runLightUpdates");
            var mGetVal = bleCls.getMethod("getLightValue", BlockPos.class);

            net.minecraft.world.level.ChunkPos cp0 = new net.minecraft.world.level.ChunkPos(0, 0);
            mUpdateSec.invoke(ble, net.minecraft.core.SectionPos.of(0, 4, 0), false);
            mSetEnabled.invoke(ble, cp0, true);
            mRun.invoke(ble);

            // Reject unknown flag bits, accept IMITATE_LIGHT.
            check(!setImitate(adapter, 0, posA, Block.getId(light7), 1 << 10, 1), "i1325 reject bit 10");
            check(!Mc264BlockExtras.hasAnyLightImitates(), "i1325 still no light imitates");
            check(setImitate(adapter, 0, posA, Block.getId(light7), Mc264BlockExtras.IMITATE_LIGHT, 1),
                "i1325 set posA light 7");
            check(setImitate(adapter, 0, posB, Block.getId(light12), Mc264BlockExtras.IMITATE_LIGHT, 1),
                "i1325 set posB light 12");
            check(setImitate(adapter, 0, posBright, Block.getId(stone), Mc264BlockExtras.IMITATE_LIGHT, 2),
                "i1325 set posBright stone (0)");
            check(Mc264BlockExtras.hasAnyLightImitates(), "i1325 hasAnyLightImitates true");
            checkEq(3, Mc264BlockExtras.lightImitateCount(), "i1325 lightImitateCount 3");
            check(!Mc264BlockExtras.hasAnyFrictionImitates(), "i1325 IMITATE_LIGHT does not set friction flag");
            // Dedicated-server adapter does not invoke client lookup.
            checkEq(0, clientChecks.size(), "i1325 dedicated adapter skips client light lookup");

            // Direct hook checks: dimension isolation, custom dim, non-MarrowBlock, self-imitation.
            checkEq(7, Mc264BlockExtras.getLightEmission(facadeState, srvLvl, posA), "i1325 getLightEmission posA=7");
            checkEq(12, Mc264BlockExtras.getLightEmission(facadeState, srvLvl, posB), "i1325 getLightEmission posB=12");
            checkEq(0, Mc264BlockExtras.getLightEmission(brightState, srvLvl, posBright), "i1325 bright->stone=0");
            checkEq(0, Mc264BlockExtras.getLightEmission(facadeState, netherLvl, posA), "i1325 nether isolated");
            checkEq(0, Mc264BlockExtras.getLightEmission(facadeState, customLvl, posA), "i1325 custom dim isolated");
            checkEq(0, Mc264BlockExtras.getLightEmission(stone, srvLvl, posA), "i1325 vanilla stone unaffected");
            check(setImitate(adapter, customDimId, posA, Block.getId(light14), Mc264BlockExtras.IMITATE_LIGHT, 1),
                "i1325 set custom dim light 14");
            checkEq(14, Mc264BlockExtras.getLightEmission(facadeState, customLvl, posA), "i1325 custom dim=14");
            checkEq(14, Mc264BlockExtras.getLightEmission(facadeState, customLvl, posA), "i1325 custom dim cached=14");
            // Self-imitation falls back to own base emission.
            BlockPos posSelf = new BlockPos(6, 70, 6);
            check(setImitate(adapter, 0, posSelf, Block.getId(brightState), Mc264BlockExtras.IMITATE_LIGHT, 1),
                "i1325 set self imitate");
            checkEq(15, Mc264BlockExtras.getLightEmission(brightState, srvLvl, posSelf), "i1325 self imitate ignored");
            check(setImitate(adapter, 0, posSelf, 0, 0, 1), "i1325 clear self imitate");

            // Real patched BlockLightEngine.checkBlock + runLightUpdates (posA=7, posB=12, posBright=0).
            mCheckBlock.invoke(ble, posA);
            mCheckBlock.invoke(ble, posB);
            mCheckBlock.invoke(ble, posBright);
            mRun.invoke(ble);
            checkEq(7, ((Integer) mGetVal.invoke(ble, posA)).intValue(), "i1325 BLE posA == 7");
            checkEq(6, ((Integer) mGetVal.invoke(ble, posA.above())).intValue(), "i1325 BLE posA.above == 6");
            checkEq(12, ((Integer) mGetVal.invoke(ble, posB)).intValue(), "i1325 BLE posB == 12");
            checkEq(11, ((Integer) mGetVal.invoke(ble, posB.above())).intValue(), "i1325 BLE posB.above == 11");
            checkEq(0, ((Integer) mGetVal.invoke(ble, posBright)).intValue(), "i1325 BLE posBright->stone == 0");

            // Update posA 7 -> 15 -> 0 (clear) and verify decrease propagation.
            check(setImitate(adapter, 0, posA, Block.getId(light15), Mc264BlockExtras.IMITATE_LIGHT, 1),
                "i1325 posA -> 15");
            mCheckBlock.invoke(ble, posA);
            mRun.invoke(ble);
            checkEq(15, ((Integer) mGetVal.invoke(ble, posA)).intValue(), "i1325 BLE posA == 15");
            checkEq(14, ((Integer) mGetVal.invoke(ble, posA.above())).intValue(), "i1325 BLE posA.above == 14");
            check(setImitate(adapter, 0, posA, 0, 0, 1), "i1325 clear posA");
            mCheckBlock.invoke(ble, posA);
            mRun.invoke(ble);
            checkEq(0, ((Integer) mGetVal.invoke(ble, posA)).intValue(), "i1325 BLE posA cleared == 0");
            checkEq(0, ((Integer) mGetVal.invoke(ble, posA.above())).intValue(), "i1325 BLE posA.above cleared == 0");
            // posB (12) is 20 Manhattan blocks away, still 12.
            checkEq(12, ((Integer) mGetVal.invoke(ble, posB)).intValue(), "i1325 BLE posB still 12");

            // 2. Real patched BlockLightEngine.propagateLightSources (chunk relight) seeds base-0 posB (12)
            //    and suppresses base-15 posBright (imitating stone 0).
            Object bleRelight = newPatchedBlockLightEngine(cl, rawBle, true, resolver, srvGetter);
            Class<?> brCls = bleRelight.getClass();
            brCls.getMethod("updateSectionStatus", net.minecraft.core.SectionPos.class, boolean.class)
                .invoke(bleRelight, net.minecraft.core.SectionPos.of(0, 4, 0), false);
            brCls.getMethod("propagateLightSources", net.minecraft.world.level.ChunkPos.class)
                .invoke(bleRelight, cp0);
            brCls.getMethod("runLightUpdates").invoke(bleRelight);
            var brGet = brCls.getMethod("getLightValue", BlockPos.class);
            checkEq(12, ((Integer) brGet.invoke(bleRelight, posB)).intValue(), "i1325 relight seeds posB=12");
            checkEq(11, ((Integer) brGet.invoke(bleRelight, posB.above())).intValue(), "i1325 relight posB.above=11");
            checkEq(0, ((Integer) brGet.invoke(bleRelight, posBright)).intValue(), "i1325 relight suppresses posBright=0");
            // Also verify brightFacade imitating light 7 relights to 7 (not 15).
            check(setImitate(adapter, 0, posBright, Block.getId(light7), Mc264BlockExtras.IMITATE_LIGHT, 2),
                "i1325 posBright -> 7");
            Object bleRelight7 = newPatchedBlockLightEngine(cl, rawBle, true, resolver, srvGetter);
            Class<?> br7Cls = bleRelight7.getClass();
            br7Cls.getMethod("updateSectionStatus", net.minecraft.core.SectionPos.class, boolean.class)
                .invoke(bleRelight7, net.minecraft.core.SectionPos.of(0, 4, 0), false);
            br7Cls.getMethod("propagateLightSources", net.minecraft.world.level.ChunkPos.class)
                .invoke(bleRelight7, cp0);
            br7Cls.getMethod("runLightUpdates").invoke(bleRelight7);
            checkEq(7, ((Integer) br7Cls.getMethod("getLightValue", BlockPos.class).invoke(bleRelight7, posBright)).intValue(),
                "i1325 relight posBright=7 (not 15)");

            // 3. onChunkLoaded, onBlockChanged, and clearImitate(level, dim, pos) trigger checkBlock.
            StubLevelChunk srvChunk = (StubLevelChunk) alloc.invoke(unsafe, StubLevelChunk.class);
            srvChunk.owner = srvLvl;
            srvChunk.cpos = cp0;
            srvLe.checked.clear();
            Mc264BlockExtras.onChunkLoaded(srvChunk);
            check(srvLe.checked.contains(posB) && srvLe.checked.contains(posBright),
                "i1325 onChunkLoaded queues checkBlock for active IMITATE_LIGHT positions");

            // Placing/updating MarrowBlock at posB triggers checkBlock without clearing.
            srvLe.checked.clear();
            Mc264BlockExtras.onBlockChanged(srvChunk, posB);
            checkEq(1, srvLe.checked.size(), "i1325 onBlockChanged on MarrowBlock checks light");
            checkEq(12, Mc264BlockExtras.getLightEmission(facadeState, srvLvl, posB), "i1325 posB kept");

            // Replacing MarrowBlock with stone (e.g. set_block_flags without UPDATE_NEIGHBORS) clears & checks light.
            srvLvl.put(posB, stone);
            srvLe.checked.clear();
            Mc264BlockExtras.onBlockChanged(srvChunk, posB);
            checkEq(1, srvLe.checked.size(), "i1325 onBlockChanged to stone checks light");
            checkEq(0, Mc264BlockExtras.getLightEmission(facadeState, srvLvl, posB), "i1325 posB cleared on replace");
            srvLvl.put(posB, facadeState);

            // Block break via clearImitate(level, dim, pos) triggers checkBlock and restores base 15.
            srvLe.checked.clear();
            Mc264BlockExtras.clearImitate(srvLvl, 0, posBright);
            check(srvLe.checked.contains(posBright), "i1325 clearImitate calls checkBlock");
            checkEq(15, Mc264BlockExtras.getLightEmission(brightState, srvLvl, posBright), "i1325 posBright restored to 15");

            // 4. Server vs remote-client MBS1_IMITATE_SET isolation + client checkBlock notifications.
            clientChecks.clear();
            check(setImitate(adapter, 0, posA, Block.getId(light14), Mc264BlockExtras.IMITATE_LIGHT, 1),
                "i1325 server posA=14");
            // Remote client receives IMITATE_LIGHT=7 at posA (different from server's 14).
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                encodeImitateFrame(0, posA.asLong(), Block.getId(light7), 0.0f, Mc264BlockExtras.IMITATE_LIGHT, 5)),
                "i1325 remote MBS1 posA=7");
            checkEq(1, clientChecks.size(), "i1325 remote MBS1 schedules client checkBlock");
            check(clientChecks.get(0).equals("0:" + posA.asLong() + ":false"), "i1325 remote checkBlock immediate");
            // Same block & same emission is a no-op for checkBlock.
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                encodeImitateFrame(0, posA.asLong(), Block.getId(light7), 0.0f,
                    Mc264BlockExtras.IMITATE_LIGHT | Mc264BlockExtras.IMITATE_SHAPE, 5)),
                "i1325 remote MBS1 same light");
            checkEq(1, clientChecks.size(), "i1325 remote unchanged light skips redundant checkBlock");
            // Changing emission triggers checkBlock.
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                encodeImitateFrame(0, posA.asLong(), Block.getId(light12), 0.0f, Mc264BlockExtras.IMITATE_LIGHT, 5)),
                "i1325 remote MBS1 posA=12");
            checkEq(2, clientChecks.size(), "i1325 remote changed light schedules checkBlock");
            // Server sees 14, remote client sees 12 (and client-patched BlockLightEngine sees 12).
            checkEq(14, Mc264BlockExtras.getBlockLightEmission(facadeState, srvGetter, posA.asLong()),
                "i1325 server still 14");
            checkEq(12, Mc264BlockExtras.getBlockLightEmission(facadeState, cliGetter, posA.asLong()),
                "i1325 remote client sees 12");
            Object cliBle = newPatchedBlockLightEngine(cl, rawBle, false, resolver, cliGetter);
            Class<?> cbCls = cliBle.getClass();
            cbCls.getMethod("updateSectionStatus", net.minecraft.core.SectionPos.class, boolean.class)
                .invoke(cliBle, net.minecraft.core.SectionPos.of(0, 4, 0), false);
            cbCls.getMethod("setLightEnabled", net.minecraft.world.level.ChunkPos.class, boolean.class)
                .invoke(cliBle, cp0, true);
            cbCls.getMethod("checkBlock", BlockPos.class).invoke(cliBle, posA);
            cbCls.getMethod("runLightUpdates").invoke(cliBle);
            checkEq(12, ((Integer) cbCls.getMethod("getLightValue", BlockPos.class).invoke(cliBle, posA)).intValue(),
                "i1325 client BLE posA == 12");
            // Client chunk load schedules deferred (afterQueuedLight=true) checkBlock.
            StubLevelChunk cliChunk = (StubLevelChunk) alloc.invoke(unsafe, StubLevelChunk.class);
            cliChunk.owner = cliLvl;
            cliChunk.cpos = cp0;
            clientChecks.clear();
            Mc264BlockExtras.onChunkLoaded(cliChunk);
            checkEq(1, clientChecks.size(), "i1325 client onChunkLoaded schedules check");
            check(clientChecks.get(0).equals("0:" + posA.asLong() + ":true"), "i1325 client onChunkLoaded deferred");
            // Remote MBS1_CLEAR_SLOT clears slot 5 and schedules client checkBlock.
            clientChecks.clear();
            check(Mc264CollisionPolicy.onClientPayload(adapter, Mc264CollisionPolicy.encodeClearSlot(5)),
                "i1325 remote clear slot 5");
            checkEq(0, Mc264BlockExtras.remoteLightImitateCount(), "i1325 remote light count 0 after clear slot");
            checkEq(1, clientChecks.size(), "i1325 remote clear slot schedules checkBlock");
            // Remote with only a non-light entry does NOT leak server's light entry at posA.
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                encodeImitateFrame(0, posB.asLong(), Block.getId(stone), 0.0f, Mc264BlockExtras.IMITATE_SHAPE, 5)),
                "i1325 remote shape-only entry");
            checkEq(0, Mc264BlockExtras.getBlockLightEmission(facadeState, cliGetter, posA.asLong()),
                "i1325 remote client does not leak server light table");
            Mc264CollisionPolicy.resetRemoteClient();
            Mc264BlockExtras.clearImitatesBySlot(adapter, 1);
            checkEq(0, Mc264BlockExtras.lightImitateCount(), "i1325 server light count 0 after slot clear");
            check(!Mc264BlockExtras.hasAnyLightImitates(), "i1325 hasAnyLightImitates false after clear");

            // 5. Concurrent lock-free reader smoke test (ServerLighting thread vs writer).
            java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean(false);
            java.util.concurrent.atomic.AtomicReference<Throwable> err = new java.util.concurrent.atomic.AtomicReference<>();
            Thread reader = new Thread(() -> {
                try {
                    while (!stop.get()) {
                        int v = Mc264BlockExtras.getBlockLightEmission(facadeState, srvGetter, posA.asLong());
                        if (v != 0 && v != 7 && v != 12) {
                            throw new AssertionError("unexpected concurrent emission: " + v);
                        }
                    }
                } catch (Throwable t) {
                    err.set(t);
                }
            }, "i1325-light-reader");
            reader.start();
            try {
                for (int i = 0; i < 200; i++) {
                    int mod = i % 3;
                    if (mod == 0) setImitate(adapter, 0, posA, Block.getId(light7), Mc264BlockExtras.IMITATE_LIGHT, 1);
                    else if (mod == 1) setImitate(adapter, 0, posA, Block.getId(light12), Mc264BlockExtras.IMITATE_LIGHT, 1);
                    else setImitate(adapter, 0, posA, 0, 0, 1);
                }
            } finally {
                stop.set(true);
                reader.join(5000);
            }
            check(err.get() == null, "i1325 concurrent light reader clean: " + err.get());
            Mc264BlockExtras.reset();

            // 6. IMITATE_FRICTION: friction, speedFactor, jumpFactor, self-imitation, clamping, and real patched
            //    Leashable.angularFriction + AbstractBoat.getGroundFriction.
            BlockPos floorIce = new BlockPos(4, 63, 4);
            BlockPos floorStone = new BlockPos(5, 63, 4);
            BlockPos insidePos = new BlockPos(4, 64, 4);
            srvLvl.put(floorIce, facadeState);
            srvLvl.put(floorStone, stone);
            srvLvl.put(insidePos, facadeState);
            cliLvl.put(floorIce, facadeState);

            StubLiving ent = (StubLiving) alloc.invoke(unsafe, StubLiving.class);
            ent.lvl = srvLvl;
            ent.atPos = insidePos;
            ent.belowPos = floorIce;
            ent.grounded = true;

            // IMITATE_LIGHT alone does not affect friction.
            check(setImitate(adapter, 0, floorIce, Block.getId(ice), Mc264BlockExtras.IMITATE_LIGHT, 1),
                "i1325 ice light-only");
            check(!Mc264BlockExtras.hasAnyFrictionImitates(), "i1325 no friction imitates yet");
            checkNear(0.6f, Mc264BlockExtras.getBlockFrictionBelow(facade, ent), "i1325 light-only keeps 0.6 friction");

            // ICE (0.98), BLUE_ICE (0.989), SLIME_BLOCK (0.8).
            check(setImitate(adapter, 0, floorIce, Block.getId(ice), Mc264BlockExtras.IMITATE_FRICTION, 1),
                "i1325 floorIce -> ice");
            check(Mc264BlockExtras.hasAnyFrictionImitates(), "i1325 hasAnyFrictionImitates true");
            check(!Mc264BlockExtras.hasAnyLightImitates(), "i1325 replacing light with friction clears light flag");
            checkEq(1, Mc264BlockExtras.frictionImitateCount(), "i1325 friction count 1");
            checkNear(0.98f, Mc264BlockExtras.getBlockFrictionBelow(facade, ent), "i1325 ice friction below");
            checkNear(0.98f, Mc264BlockExtras.getBlockFrictionAt(facade, ent, floorIce), "i1325 ice friction at");
            checkNear(0.98f, Mc264EntityTraits.getBlockFriction(facade, ent, floorIce), "i1325 LivingEntity ice friction");
            checkNear(0.6f, Mc264BlockExtras.getBlockFrictionBelow(Blocks.STONE, ent), "i1325 vanilla stone ignores friction");
            checkNear(0.6f, Mc264BlockExtras.getBlockFrictionAt(facade, ent, floorStone), "i1325 unrelated pos stays 0.6");

            // Real patched Leashable.angularFriction(Entity).
            byte[] rawLeash;
            try (InputStream in = cl.getResourceAsStream(Mc264Hooks.CLS_LEASHABLE + ".class")) {
                check(in != null, "Leashable.class present");
                rawLeash = in.readAllBytes();
            }
            byte[] patchedLeash = Mc264Hooks.patchClass(Mc264Hooks.CLS_LEASHABLE, rawLeash, true, resolver);
            check(ClassFileHooker.verify(patchedLeash, resolver).isEmpty(), "i1325 verified patched Leashable");
            String leashBin = Mc264Hooks.CLS_LEASHABLE.replace('/', '.');
            Class<?> leashCls = new SingleClassLoader(cl, leashBin, patchedLeash).loadClass(leashBin);
            float angFric = ((Float) leashCls.getMethod("angularFriction", net.minecraft.world.entity.Entity.class)
                .invoke(null, ent)).floatValue();
            checkNear(0.98f * 0.91f, angFric, "i1325 patched Leashable.angularFriction on ice facade");

            // BLUE_ICE (0.989) + real patched AbstractBoat.getGroundFriction() straddling floorIce and floorStone.
            check(setImitate(adapter, 0, floorIce, Block.getId(blueIce), Mc264BlockExtras.IMITATE_FRICTION, 1),
                "i1325 floorIce -> blue_ice");
            checkNear(0.989f, Mc264BlockExtras.getBlockFrictionBelow(facade, ent), "i1325 blue_ice friction");
            byte[] rawBoat;
            try (InputStream in = cl.getResourceAsStream(Mc264Hooks.CLS_ABSTRACT_BOAT + ".class")) {
                check(in != null, "AbstractBoat.class present");
                rawBoat = in.readAllBytes();
            }
            byte[] patchedBoat = Mc264Hooks.patchClass(Mc264Hooks.CLS_ABSTRACT_BOAT, rawBoat, true, resolver);
            check(ClassFileHooker.verify(patchedBoat, resolver).isEmpty(), "i1325 verified patched AbstractBoat");
            String boatAbsBin = Mc264Hooks.CLS_ABSTRACT_BOAT.replace('/', '.');
            PackagePatchLoader boatLoader = new PackagePatchLoader(
                cl, "net.minecraft.world.entity.vehicle.boat.", boatAbsBin, patchedBoat);
            Class<?> boatCls = boatLoader.loadClass("net.minecraft.world.entity.vehicle.boat.Boat");
            Object boat = alloc.invoke(unsafe, boatCls);
            Field fLevel = net.minecraft.world.entity.Entity.class.getDeclaredField("level");
            fLevel.setAccessible(true);
            fLevel.set(boat, srvLvl);
            Field fBb = net.minecraft.world.entity.Entity.class.getDeclaredField("bb");
            fBb.setAccessible(true);
            fBb.set(boat, new AABB(4.2, 64.0, 4.2, 5.8, 64.5, 4.8));
            float boatFric = ((Float) boatCls.getMethod("getGroundFriction").invoke(boat)).floatValue();
            checkNear((0.989f + 0.6f) * 0.5f, boatFric, "i1325 patched AbstractBoat straddling blue_ice facade + stone");

            // SLIME_BLOCK, SOUL_SAND (speed 0.4), HONEY_BLOCK (speed 0.4, jump 0.5) at both blockPosition and below.
            check(setImitate(adapter, 0, floorIce, Block.getId(slime), Mc264BlockExtras.IMITATE_FRICTION, 1),
                "i1325 floorIce -> slime");
            checkNear(0.8f, Mc264BlockExtras.getBlockFrictionBelow(facade, ent), "i1325 slime friction");
            check(setImitate(adapter, 0, floorIce, Block.getId(soulSand), Mc264BlockExtras.IMITATE_FRICTION, 1),
                "i1325 floorIce -> soul_sand");
            checkNear(0.4f, Mc264BlockExtras.getBlockSpeedFactor(facade, ent, true), "i1325 soul_sand speed below");
            checkNear(1.0f, Mc264BlockExtras.getBlockSpeedFactor(facade, ent, false), "i1325 insidePos still 1.0");
            check(setImitate(adapter, 0, insidePos, Block.getId(honey), Mc264BlockExtras.IMITATE_FRICTION, 1),
                "i1325 insidePos -> honey");
            checkNear(0.4f, Mc264BlockExtras.getBlockSpeedFactor(facade, ent, false), "i1325 honey speed at blockPos");
            checkNear(0.5f, Mc264BlockExtras.getBlockJumpFactor(facade, ent, false), "i1325 honey jump at blockPos");
            checkNear(1.0f, Mc264BlockExtras.getBlockJumpFactor(facade, ent, true), "i1325 soul_sand jump below 1.0");
            check(setImitate(adapter, 0, floorIce, Block.getId(honey), Mc264BlockExtras.IMITATE_FRICTION, 1),
                "i1325 floorIce -> honey");
            checkNear(0.5f, Mc264BlockExtras.getBlockJumpFactor(facade, ent, true), "i1325 honey jump below");

            // Non-finite / out-of-range block properties are sanitized cleanly.
            check(setImitate(adapter, 0, floorIce, Block.getId(weirdBlock.defaultBlockState()),
                Mc264BlockExtras.IMITATE_FRICTION, 1), "i1325 floorIce -> weird");
            checkNear(0.6f, Mc264BlockExtras.getBlockFrictionBelow(facade, ent), "i1325 NaN friction falls back to 0.6");
            checkNear(16.0f, Mc264BlockExtras.getBlockSpeedFactor(facade, ent, true), "i1325 speed 42 clamps to 16");
            checkNear(1.0f, Mc264BlockExtras.getBlockJumpFactor(facade, ent, true), "i1325 jump -2 falls back to 1.0");

            // Self-imitation ignored.
            check(setImitate(adapter, 0, floorIce, Block.getId(facadeState), Mc264BlockExtras.IMITATE_FRICTION, 1),
                "i1325 floorIce -> self");
            check(Mc264BlockExtras.resolveImitateFrictionBlock(facade, ent, floorIce) == facade,
                "i1325 self friction returns self");

            // Remote client IMITATE_FRICTION sync + isolation + resetRemoteClient.
            StubLiving cliEnt = (StubLiving) alloc.invoke(unsafe, StubLiving.class);
            cliEnt.lvl = cliLvl;
            cliEnt.atPos = insidePos;
            cliEnt.belowPos = floorIce;
            cliEnt.grounded = true;
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                encodeImitateFrame(0, floorIce.asLong(), Block.getId(blueIce), 0.0f, Mc264BlockExtras.IMITATE_FRICTION, 7)),
                "i1325 remote blue_ice friction");
            checkEq(1, Mc264BlockExtras.remoteFrictionImitateCount(), "i1325 remote friction count 1");
            checkNear(0.989f, Mc264BlockExtras.getBlockFrictionBelow(facade, cliEnt), "i1325 remote client blue_ice");
            checkNear(0.6f, Mc264BlockExtras.getBlockFrictionBelow(facade, ent), "i1325 server unaffected by remote");
            Mc264CollisionPolicy.resetRemoteClient();
            checkEq(0, Mc264BlockExtras.remoteFrictionImitateCount(), "i1325 remote friction cleared on disconnect");

            Mc264BlockExtras.reset();
            checkEq(0, Mc264BlockExtras.frictionImitateCount(), "i1325 friction count 0 after reset");
            checkEq(0, Mc264BlockExtras.lightImitateCount(), "i1325 light count 0 after reset");
            check(!Mc264BlockExtras.hasAnyFrictionImitates(), "i1325 no friction imitates after reset");
            check(!Mc264BlockExtras.hasAnyLightImitates(), "i1325 no light imitates after reset");
            Mc264BlockOps.setClientLookup(null);
        }

        private static void testIssue1372VanillaCollisionPolicy(
            Object unsafe, Mc264Adapter adapter, MarrowBlock facade, Block gratePane
        ) throws Exception {
            Mc264CollisionPolicy.reset();
            var alloc = Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class);

            long oakLeavesH = Xxh64.hash("minecraft:oak_leaves");
            long stoneH = Xxh64.hash("minecraft:stone");
            long wartH = Xxh64.hash("minecraft:nether_wart_block");
            long slabH = Xxh64.hash("minecraft:oak_slab");
            long airH = Xxh64.hash("minecraft:air");
            long caveAirH = Xxh64.hash("minecraft:cave_air");
            long voidAirH = Xxh64.hash("minecraft:void_air");
            long unknownH = Xxh64.hash("minecraft:definitely_not_a_block");
            long facadeH = facade.blockHash();
            long paneH = Xxh64.hash("example:grate_pane");

            // 1. Target resolution: accepts MarrowBlockRef and non-air vanilla; rejects air variants, unknown, 0.
            check(Mc264CollisionPolicy.resolvePolicyTargetBlock(adapter, oakLeavesH) == Blocks.OAK_LEAVES,
                "i1372 resolves oak_leaves");
            check(Mc264CollisionPolicy.resolvePolicyTargetBlock(adapter, stoneH) == Blocks.STONE,
                "i1372 resolves stone");
            check(Mc264CollisionPolicy.resolvePolicyTargetBlock(adapter, facadeH) == facade,
                "i1372 resolves MarrowBlock");
            check(Mc264CollisionPolicy.resolvePolicyTargetBlock(adapter, paneH) == gratePane,
                "i1372 resolves MarrowPaneBlock");
            check(Mc264CollisionPolicy.isSupportedBlockTypeHash(adapter, oakLeavesH), "i1372 oak_leaves supported");
            check(!Mc264CollisionPolicy.isMarrowBlockHash(adapter, oakLeavesH), "i1372 oak_leaves not MarrowBlockRef");
            check(!Mc264CollisionPolicy.isSupportedBlockTypeHash(adapter, airH), "i1372 rejects air");
            check(!Mc264CollisionPolicy.isSupportedBlockTypeHash(adapter, caveAirH), "i1372 rejects cave_air");
            check(!Mc264CollisionPolicy.isSupportedBlockTypeHash(adapter, voidAirH), "i1372 rejects void_air");
            check(!Mc264CollisionPolicy.isSupportedBlockTypeHash(adapter, unknownH), "i1372 rejects unknown");
            check(!Mc264CollisionPolicy.isSupportedBlockTypeHash(adapter, 0L), "i1372 rejects 0");

            StubLevel srvLvl = makeLevel(unsafe, Level.OVERWORLD, false);
            StubLevel cliLvl = makeLevel(unsafe, Level.OVERWORLD, true);
            BlockPos pos = new BlockPos(0, 65, 0);
            BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState();
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState wart = Blocks.NETHER_WART_BLOCK.defaultBlockState();
            BlockState dirt = Blocks.DIRT.defaultBlockState();
            BlockState slab = Blocks.OAK_SLAB.defaultBlockState();
            BlockState facadeState = facade.defaultBlockState();

            StubLiving rider = (StubLiving) alloc.invoke(unsafe, StubLiving.class);
            rider.lvl = srvLvl;
            StubLiving mount = (StubLiving) alloc.invoke(unsafe, StubLiving.class);
            mount.lvl = srvLvl;
            mount.controller = rider;
            StubLiving passiveCarrier = (StubLiving) alloc.invoke(unsafe, StubLiving.class);
            passiveCarrier.lvl = srvLvl;
            passiveCarrier.hasPassenger = true;
            passiveCarrier.controller = null;
            net.minecraft.world.entity.item.ItemEntity itemEnt =
                (net.minecraft.world.entity.item.ItemEntity) alloc.invoke(unsafe, net.minecraft.world.entity.item.ItemEntity.class);

            CollisionContext riderCtx = new StubCollisionContext(rider);
            CollisionContext mountCtx = new StubCollisionContext(mount);
            CollisionContext carrierCtx = new StubCollisionContext(passiveCarrier);
            CollisionContext itemCtx = new StubCollisionContext(itemEnt);
            CollisionContext emptyCtx = CollisionContext.empty();
            CollisionContext posCtx = CollisionContext.positionContext(65.0);

            // 2. Policies: pass-all (flags=0), living-only (Passable Foliage), vehicle-only (Leaf Me Alone), inset.
            check(Mc264CollisionPolicy.setPolicyServer(1, 1, 0, new Mc264CollisionPolicy.Rule[] {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, false, 0L, 0L),
            }), "i1372 pass-all policy");
            check(Mc264CollisionPolicy.setPolicyServer(1, 2, HostCallCodec.COLL_POLICY_DEFAULT_SOLID,
                new Mc264CollisionPolicy.Rule[] {
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_NON_LIVING, true, 0L, 0L),
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, false, 0L, 0L),
                }), "i1372 living-only policy");
            check(Mc264CollisionPolicy.setPolicyServer(1, 3, HostCallCodec.COLL_POLICY_DEFAULT_SOLID,
                new Mc264CollisionPolicy.Rule[] {
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_VEHICLE, false, 0L, 0L),
                }), "i1372 vehicle-only policy");
            check(Mc264CollisionPolicy.setPolicyServer(1, 4,
                HostCallCodec.COLL_POLICY_DEFAULT_SOLID | HostCallCodec.COLL_POLICY_INSET_CONTACT,
                new Mc264CollisionPolicy.Rule[] {
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_VEHICLE, false, 0L, 0L),
                }), "i1372 vehicle-pass solid-inset policy");

            // Binding only a MarrowBlock keeps hasVanillaTypePolicies == false.
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, facadeH, 1), "i1372 bind facade");
            check(Mc264CollisionPolicy.hasAnyBlockPolicies(), "i1372 anyBlockPolicies true for facade");
            check(!Mc264CollisionPolicy.hasVanillaTypePolicies(), "i1372 hasVanillaTypePolicies stays false for MarrowBlock");
            checkEq(0, Mc264CollisionPolicy.serverVanillaTypePolicyCount(), "i1372 vanilla count 0");

            // Reject air variants and unknown hashes via applyBlockTypePolicyServer.
            check(!Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, airH, 1), "i1372 apply rejects air");
            check(!Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, caveAirH, 1), "i1372 apply rejects cave_air");
            check(!Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, voidAirH, 1), "i1372 apply rejects void_air");
            check(!Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, unknownH, 1), "i1372 apply rejects unknown");
            check(!Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, unknownH, 0), "i1372 apply rejects unbound unknown clear");
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(1, oakLeavesH, 1, Blocks.AIR), "i1372 rejects AIR Block");

            // 3. Smallest example from #1372: pass-all (flags=0) on minecraft:oak_leaves.
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, oakLeavesH, 1), "i1372 bind oak_leaves pass-all");
            check(Mc264CollisionPolicy.hasVanillaTypePolicies(), "i1372 hasVanillaTypePolicies true");
            checkEq(1, Mc264CollisionPolicy.serverVanillaTypePolicyCount(), "i1372 vanilla count 1");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, riderCtx) == Shapes.empty(),
                "i1372 oak_leaves pass-all living");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, emptyCtx) == Shapes.empty(),
                "i1372 oak_leaves flags=0 empty ctx uses defaultSolid=false");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, posCtx) == Shapes.empty(),
                "i1372 oak_leaves flags=0 non-EntityCollisionContext uses defaultSolid=false");
            // EmptyBlockGetter (e.g. BlockStateBase.initCache) is never overridden.
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(
                leaves, net.minecraft.world.level.EmptyBlockGetter.INSTANCE, pos, emptyCtx) == null,
                "i1372 EmptyBlockGetter stays null");
            // Unbound vanilla block and MarrowBlockRef return null from vanilla override hook.
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(dirt, srvLvl, pos, riderCtx) == null,
                "i1372 unbound dirt stays null");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(facadeState, srvLvl, pos, riderCtx) == null,
                "i1372 MarrowBlock skipped by vanilla hook");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(gratePane.defaultBlockState(), srvLvl, pos, riderCtx) == null,
                "i1372 MarrowBlockRef skipped by vanilla hook");
            // Integrated-server client level (no remote entries) shares server vanilla table.
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, cliLvl, pos, riderCtx) == Shapes.empty(),
                "i1372 integrated client sees server vanilla policy");
            // LevelChunk BlockGetter resolves owning Level.
            StubLevelChunk srvChunk = (StubLevelChunk) alloc.invoke(unsafe, StubLevelChunk.class);
            srvChunk.owner = srvLvl;
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvChunk, pos, riderCtx) == Shapes.empty(),
                "i1372 LevelChunk getter resolves Level");

            // 4. Passable Foliage: living passes, ItemEntity and empty/position contexts stay solid (null).
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, oakLeavesH, 2), "i1372 replace with living-only");
            checkEq(1, Mc264CollisionPolicy.serverVanillaTypePolicyCount(), "i1372 replace keeps count 1");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, riderCtx) == Shapes.empty(),
                "i1372 living passes leaves");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, itemCtx) == null,
                "i1372 ItemEntity blocked by leaves");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, emptyCtx) == null,
                "i1372 DEFAULT_SOLID empty ctx stays solid");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, posCtx) == null,
                "i1372 DEFAULT_SOLID position ctx stays solid");

            // 5. Leaf Me Alone: COLL_MATCH_VEHICLE matches ONLY entities with getControllingPassenger() != null.
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, oakLeavesH, 3), "i1372 replace with vehicle-only");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, mountCtx) == Shapes.empty(),
                "i1372 mount with controlling passenger passes");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, carrierCtx) == null,
                "i1372 vehicle with non-controlling passenger stays solid");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, riderCtx) == null,
                "i1372 unmounted rider stays solid");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, itemCtx) == null,
                "i1372 item stays solid");
            // 5b. #1659: COLL_MATCH_CONTROLLING_RIDER matches ONLY entities with getControlledVehicle() != null,
            //     and overrideVanillaVisualShape mirrors PASS for Camera.getMaxZoom (ClipContext.Block.VISUAL).
            check(Mc264CollisionPolicy.setPolicyServer(1, 9, HostCallCodec.COLL_POLICY_DEFAULT_SOLID,
                new Mc264CollisionPolicy.Rule[] {
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_CONTROLLING_RIDER, false, 0L, 0L),
                }), "i1659 controlling-rider policy");
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, oakLeavesH, 9), "i1659 bind rider-only");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, riderCtx) == null,
                "i1659 rider on foot stays solid");
            check(Mc264CollisionPolicy.overrideVanillaVisualShape(leaves, cliLvl, pos, riderCtx) == null,
                "i1659 rider on foot visual stays default");
            rider.controlledVehicle = mount;
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, riderCtx) == Shapes.empty(),
                "i1659 controlling rider passes (server)");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, cliLvl, pos, riderCtx) == Shapes.empty(),
                "i1659 controlling rider passes (client)");
            check(Mc264CollisionPolicy.overrideVanillaVisualShape(leaves, cliLvl, pos, riderCtx) == Shapes.empty(),
                "i1659 controlling rider visual shape empty (Camera.getMaxZoom)");
            check(Mc264CollisionPolicy.overrideVanillaVisualShape(leaves, cliLvl, pos, emptyCtx) == null,
                "i1659 empty ctx visual shape untouched");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, mountCtx) == null,
                "i1659 mount itself does not match COLL_MATCH_CONTROLLING_RIDER");
            rider.controlledVehicle = null;
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, oakLeavesH, 3), "i1659 restore vehicle-only");

            // 5c. #1660: set_block_type_inside_effect, makeStuckInBlock fallDistance preservation, once-per-block, MBS1 sync.
            check(!Mc264CollisionPolicy.hasInsideEffects(), "i1660 initially empty");
            check(!Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, 0L, 0.5f, 0.5f, 0.5f), "i1660 reject 0");
            check(!Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, airH, 0.5f, 0.5f, 0.5f), "i1660 reject air");
            check(!Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, unknownH, 0.5f, 0.5f, 0.5f), "i1660 reject unknown");
            check(!Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, oakLeavesH, Float.NaN, 1.0f, 1.0f), "i1660 reject NaN");
            check(!Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, oakLeavesH, -0.1f, 1.0f, 1.0f), "i1660 reject <0");
            check(!Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, oakLeavesH, 1.0f, 1.1f, 1.0f), "i1660 reject >1");
            check(Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, oakLeavesH, 0.5f, 0.75f, 0.5f), "i1660 bind oak_leaves");
            check(Mc264CollisionPolicy.hasInsideEffects(), "i1660 active");
            check(!Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 2, oakLeavesH, 0.2f, 0.2f, 0.2f), "i1660 slot 2 cannot overwrite");
            check(!Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 2, oakLeavesH, 1.0f, 1.0f, 1.0f), "i1660 slot 2 cannot clear");
            rider.fallDistance = 10.0d;
            rider.tickCount = 100;
            Mc264CollisionPolicy.onEntityInside(leaves, srvLvl, pos, rider);
            check(Math.abs(rider.fallDistance - 5.0d) < 1e-6, "i1660 fall_scale=0.5 halves instead of zeroing");
            // Same block on next tick does not re-scale fallDistance.
            rider.tickCount = 101;
            Mc264CollisionPolicy.onEntityInside(leaves, srvLvl, pos, rider);
            check(Math.abs(rider.fallDistance - 5.0d) < 1e-6, "i1660 same block next tick not re-scaled");
            // New block below scales again once.
            Mc264CollisionPolicy.onEntityInside(leaves, srvLvl, pos.below(), rider);
            check(Math.abs(rider.fallDistance - 2.5d) < 1e-6, "i1660 next block scales once");
            // fall_scale=1.0 preserves fallDistance even while makeStuckInBlock runs.
            check(Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, oakLeavesH, 0.5f, 0.5f, 1.0f), "i1660 update fall_scale=1");
            rider.fallDistance = 8.0d;
            rider.tickCount = 110;
            Mc264CollisionPolicy.onEntityInside(leaves, srvLvl, pos, rider);
            check(Math.abs(rider.fallDistance - 8.0d) < 1e-6, "i1660 fall_scale=1 preserves fallDistance");
            // fall_scale=0.0 with speed=1.0 zeroes fallDistance without makeStuckInBlock.
            check(Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, oakLeavesH, 1.0f, 1.0f, 0.0f), "i1660 update fall_scale=0");
            Mc264CollisionPolicy.onEntityInside(leaves, srvLvl, pos, rider);
            check(rider.fallDistance == 0.0d, "i1660 fall_scale=0 zeroes fallDistance");
            // Clear via (1, 1, 1).
            check(Mc264CollisionPolicy.applyBlockTypeInsideEffectServer(adapter, 1, oakLeavesH, 1.0f, 1.0f, 1.0f), "i1660 clear");
            check(!Mc264CollisionPolicy.hasInsideEffects(), "i1660 cleared");
            // MBS1_BLOCK_TYPE_INSIDE_EFFECT_SET (17) round-trip + resetRemoteClient.
            byte[] ieFrame = Mc264CollisionPolicy.encodeBlockTypeInsideEffectSet(1, oakLeavesH, 0.6f, 0.8f, 0.5f);
            checkEq(32, ieFrame.length, "i1660 MBS1 frame is 32 B");
            check(Mc264CollisionPolicy.onClientPayload(adapter, ieFrame), "i1660 apply remote MBS1");
            checkEq(1, Mc264CollisionPolicy.remoteInsideEffectCount(), "i1660 remote count 1");
            check(!Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodeBlockTypeInsideEffectSet(1, airH, 0.5f, 0.5f, 0.5f)), "i1660 remote rejects air");
            Mc264CollisionPolicy.resetRemoteClient();
            checkEq(0, Mc264CollisionPolicy.remoteInsideEffectCount(), "i1660 remote reset");
            // SOLID_INSET and non-full slab (SOLID keeps vanilla shape).
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, slabH, 3), "i1372 bind slab");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(slab, srvLvl, pos, riderCtx) == null,
                "i1372 slab SOLID preserves vanilla shape");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(slab, srvLvl, pos, mountCtx) == Shapes.empty(),
                "i1372 slab PASS returns empty");
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, oakLeavesH, 4), "i1372 bind inset");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, riderCtx)
                == Mc264CollisionPolicy.insetShape(), "i1372 SOLID_INSET returns insetShape");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, mountCtx) == Shapes.empty(),
                "i1372 SOLID_INSET policy still lets vehicle pass");

            // Cross-slot ownership guard.
            check(!Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 2, oakLeavesH, 0),
                "i1372 slot 2 cannot clear slot 1 vanilla binding");

            // 6. Suffocation and view-blocking suppression only for entities allowed to pass.
            //    In 26.4.1, default isSuffocating checks BlockTags.CAUSES_SUFFOCATION (datapack-bound).
            Field fr = MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            fr.setBoolean(BuiltInRegistries.BLOCK, true);
            BuiltInRegistries.BLOCK.prepareTagReload(
                new net.minecraft.tags.TagLoader.LoadResult<>(
                    net.minecraft.core.registries.Registries.BLOCK,
                    Map.of(net.minecraft.tags.BlockTags.CAUSES_SUFFOCATION, List.of(
                        BuiltInRegistries.BLOCK.get(net.minecraft.resources.Identifier.parse("minecraft:stone")).orElseThrow(),
                        BuiltInRegistries.BLOCK.get(net.minecraft.resources.Identifier.parse("minecraft:nether_wart_block")).orElseThrow(),
                        BuiltInRegistries.BLOCK.get(net.minecraft.resources.Identifier.parse("minecraft:dirt")).orElseThrow(),
                        BuiltInRegistries.BLOCK.get(net.minecraft.resources.Identifier.parse("xnet_test:facade")).orElseThrow()
                    )))).apply();
            AABB headBox = new AABB(pos);
            check(stone.isSuffocating(srvLvl, pos), "i1372 stone isSuffocating baseline");
            check(facadeState.isSuffocating(srvLvl, pos), "i1372 facade isSuffocating baseline");
            check(wart.isSuffocating(srvLvl, pos), "i1372 nether_wart_block isSuffocating baseline");
            check(!leaves.isSuffocating(srvLvl, pos), "i1372 oak_leaves not suffocating baseline");
            check(stone.isViewBlocking(srvLvl, pos, headBox), "i1372 stone isViewBlocking baseline");
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, stoneH, 3), "i1372 bind stone vehicle-only");
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, wartH, 2), "i1372 bind wart living-only");
            check(!Mc264CollisionPolicy.isSuffocatingForEntity(stone, srvLvl, pos, mount),
                "i1372 controlled mount does not suffocate in passable stone");
            check(Mc264CollisionPolicy.isSuffocatingForEntity(stone, srvLvl, pos, rider),
                "i1372 unmounted rider still suffocates in stone");
            check(Mc264CollisionPolicy.isSuffocatingForEntity(stone, srvLvl, pos, passiveCarrier),
                "i1372 uncontrolled carrier still suffocates in stone");
            check(Mc264CollisionPolicy.isSuffocatingForEntity(stone, srvLvl, pos, null),
                "i1372 null entity still suffocates in stone");
            check(Mc264CollisionPolicy.isSuffocatingForEntity(dirt, srvLvl, pos, mount),
                "i1372 unbound dirt still suffocates mount");
            check(!Mc264CollisionPolicy.isSuffocatingForEntity(wart, srvLvl, pos, rider),
                "i1372 living does not suffocate in passable nether_wart_block");
            check(!Mc264CollisionPolicy.isSuffocatingForEntity(facadeState, srvLvl, pos, rider),
                "i1372 passable MarrowBlock does not suffocate");
            check(!Mc264CollisionPolicy.isViewBlockingForEntity(stone, srvLvl, pos, headBox, mount),
                "i1372 view overlay hidden for passable entity");
            check(Mc264CollisionPolicy.isViewBlockingForEntity(stone, srvLvl, pos, headBox, rider),
                "i1372 view overlay kept for blocked entity");
            check(Mc264CollisionPolicy.isViewBlockingForEntity(stone, srvLvl, pos, headBox, null),
                "i1372 view overlay kept for null entity");

            // In-place policy update takes effect immediately without rebinding.
            check(Mc264CollisionPolicy.setPolicyServer(1, 3, HostCallCodec.COLL_POLICY_DEFAULT_SOLID,
                new Mc264CollisionPolicy.Rule[] {
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, false, 0L, 0L),
                }), "i1372 update policy 3 in place");
            check(!Mc264CollisionPolicy.isSuffocatingForEntity(stone, srvLvl, pos, rider),
                "i1372 in-place update makes stone passable for rider");

            // 7. Cleanup paths: explicit clear, policy delete, clearSlot.
            checkEq(4, Mc264CollisionPolicy.serverVanillaTypePolicyCount(), "i1372 4 vanilla bindings");
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, wartH, 0), "i1372 clear wart");
            checkEq(3, Mc264CollisionPolicy.serverVanillaTypePolicyCount(), "i1372 3 after clear");
            check(Mc264CollisionPolicy.setPolicyServer(1, 3, 0, new Mc264CollisionPolicy.Rule[0]), "i1372 delete policy 3");
            checkEq(1, Mc264CollisionPolicy.serverVanillaTypePolicyCount(), "i1372 1 after deleting policy 3 (stone+slab)");
            check(Mc264CollisionPolicy.isSuffocatingForEntity(stone, srvLvl, pos, mount),
                "i1372 stone suffocates again after policy delete");
            Mc264CollisionPolicy.clearSlot(adapter, 1);
            checkEq(0, Mc264CollisionPolicy.serverVanillaTypePolicyCount(), "i1372 0 after clearSlot");
            check(!Mc264CollisionPolicy.hasVanillaTypePolicies(), "i1372 hasVanillaTypePolicies false after clearSlot");

            // 8. Remote-client MBS1 sync and strict server/remote isolation.
            check(Mc264CollisionPolicy.setPolicyServer(1, 9, 0, new Mc264CollisionPolicy.Rule[] {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, false, 0L, 0L),
            }), "i1372 server policy 9");
            check(Mc264CollisionPolicy.applyBlockTypePolicyServer(adapter, 1, stoneH, 9), "i1372 server binds stone");

            Mc264CollisionPolicy.Rule[] vehRules = {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_VEHICLE, false, 0L, 0L),
            };
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodePolicySet(2, 5, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, vehRules)),
                "i1372 remote policy 5 with COLL_MATCH_VEHICLE");
            // Remote rejects air and unknown hashes when adapter is present.
            check(!Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodeBlockTypePolicySet(2, airH, 5)), "i1372 remote rejects air");
            check(!Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodeBlockTypePolicySet(2, unknownH, 5)), "i1372 remote rejects unknown");
            // Remote with only a remote policy does NOT leak server's stone binding.
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(stone, cliLvl, pos, riderCtx) == null,
                "i1372 remote client does not leak server stone policy");
            // Remote binds oak_leaves -> vehicle-only; server does NOT see remote's oak_leaves.
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodeBlockTypePolicySet(2, oakLeavesH, 5)), "i1372 remote binds oak_leaves");
            checkEq(1, Mc264CollisionPolicy.remoteVanillaTypePolicyCount(), "i1372 remote vanilla count 1");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, cliLvl, pos, mountCtx) == Shapes.empty(),
                "i1372 remote mount passes oak_leaves");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, cliLvl, pos, riderCtx) == null,
                "i1372 remote rider blocked by oak_leaves");
            check(Mc264CollisionPolicy.overrideVanillaCollisionShape(leaves, srvLvl, pos, mountCtx) == null,
                "i1372 server does not see remote oak_leaves policy");
            // Remote explicit clear, policy delete, clearSlot, and disconnect reset.
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodeBlockTypePolicySet(2, oakLeavesH, 0)), "i1372 remote clears oak_leaves");
            checkEq(0, Mc264CollisionPolicy.remoteVanillaTypePolicyCount(), "i1372 remote vanilla 0 after clear");
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodeBlockTypePolicySet(2, oakLeavesH, 5)), "i1372 remote rebinds oak_leaves");
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodePolicySet(2, 5, 0, new Mc264CollisionPolicy.Rule[0])),
                "i1372 remote deletes policy 5");
            checkEq(0, Mc264CollisionPolicy.remoteVanillaTypePolicyCount(), "i1372 remote vanilla 0 after policy delete");
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodePolicySet(2, 5, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, vehRules)),
                "i1372 remote re-adds policy 5");
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodeBlockTypePolicySet(2, oakLeavesH, 5)), "i1372 remote rebinds for clearSlot");
            check(Mc264CollisionPolicy.onClientPayload(adapter, Mc264CollisionPolicy.encodeClearSlot(2)),
                "i1372 remote MBS1_CLEAR_SLOT");
            checkEq(0, Mc264CollisionPolicy.remoteVanillaTypePolicyCount(), "i1372 remote vanilla 0 after clearSlot");
            // Server still has stone, so hasVanillaTypePolicies remains true until server reset.
            check(Mc264CollisionPolicy.hasVanillaTypePolicies(), "i1372 server stone keeps flag true");
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodePolicySet(2, 5, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, vehRules)),
                "i1372 remote re-adds for disconnect");
            check(Mc264CollisionPolicy.onClientPayload(adapter,
                Mc264CollisionPolicy.encodeBlockTypePolicySet(2, oakLeavesH, 5)), "i1372 remote rebinds for disconnect");
            Mc264CollisionPolicy.resetRemoteClient();
            checkEq(0, Mc264CollisionPolicy.remoteVanillaTypePolicyCount(), "i1372 remote vanilla 0 after disconnect");
            checkEq(1, Mc264CollisionPolicy.serverVanillaTypePolicyCount(), "i1372 server stone untouched by disconnect");
            Mc264CollisionPolicy.reset();
            checkEq(0, Mc264CollisionPolicy.serverVanillaTypePolicyCount(), "i1372 server vanilla 0 after reset");
            check(!Mc264CollisionPolicy.hasVanillaTypePolicies(), "i1372 hasVanillaTypePolicies false after reset");
        }

        private static boolean setImitate(
            Mc264Adapter ad, int dim, BlockPos pos, int stateId, int flags, int ownerSlot
        ) {
            byte[] in = new byte[32];
            HostCallCodec.putLe32(in, 0, dim);
            HostCallCodec.putLe32(in, 4, pos.getX());
            HostCallCodec.putLe32(in, 8, pos.getY());
            HostCallCodec.putLe32(in, 12, pos.getZ());
            HostCallCodec.putLe32(in, 16, stateId);
            HostCallCodec.putLe32(in, 20, Float.floatToRawIntBits(0.0f));
            HostCallCodec.putLe32(in, 24, flags);
            HostCallCodec.putLe32(in, 28, ownerSlot);
            byte[] out = new byte[1];
            int rc = Mc264BlockExtras.handleHostCall(ad, HostCallCodec.HC_SET_BLOCK_IMITATE, in, in.length, out, out.length);
            return rc == 1 && out[0] == 1;
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            Field fr = MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            fr.setBoolean(BuiltInRegistries.BLOCK, false);
            Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            ih.set(BuiltInRegistries.BLOCK, new IdentityHashMap<>());

            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            Path tmpDir = Files.createTempDirectory("mc264-imitate-tall");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmpDir, HostAbi.MC_26_4_1, true, false, true);
            Mc264BlockExtras.reset();
            try {
                Mc264Adapter adapter = new Mc264Adapter(rt);
                MarrowBlock facade = adapter.registerBlock(
                    827, "xnet_test:facade", BlockBehaviour.Properties.of(), false, Shapes.block(), Shapes.block());
                BlockState facadeState = facade.defaultBlockState();
                check(!facade.hasDynamicShape(), "facade keeps static shape cache");
                check(!facadeState.hasLargeCollisionShape(), "base facade hasLargeCollisionShape is false");

                BlockState oakFence = Blocks.OAK_FENCE.defaultBlockState();
                BlockState cobbleWall = Blocks.COBBLESTONE_WALL.defaultBlockState();
                BlockState closedGate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, false);
                BlockState openGate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, true);
                BlockState bottomSlab = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
                check(oakFence.hasLargeCollisionShape(), "oak_fence is large collision (1.5 tall)");
                check(cobbleWall.hasLargeCollisionShape(), "cobblestone_wall is large collision (1.5 tall)");
                check(closedGate.hasLargeCollisionShape(), "closed oak_fence_gate is large collision (1.5 tall)");
                check(!openGate.hasLargeCollisionShape(), "open oak_fence_gate is not large collision");
                check(!bottomSlab.hasLargeCollisionShape(), "bottom oak_slab is not large collision");

                ClassLoader cl = Mc264PillarOPr1Test.class.getClassLoader();
                byte[] rawBc;
                try (InputStream in = cl.getResourceAsStream(Mc264Hooks.CLS_BLOCK_COLLISIONS + ".class")) {
                    check(in != null, "BlockCollisions.class present on classpath");
                    rawBc = in.readAllBytes();
                }
                ClassHierarchyResolver resolver = ClassFileHooker.resolverFor(cl);
                Constructor<?> unpatched = BlockCollisions.class.getConstructor(
                    CollisionGetter.class, CollisionContext.class, AABB.class, boolean.class, BiFunction.class);
                Constructor<?> serverPatched = loadPatchedBlockCollisions(cl, rawBc, true, resolver);
                Constructor<?> clientPatched = loadPatchedBlockCollisions(cl, rawBc, false, resolver);

                BlockPos realFencePos = new BlockPos(-2, 64, 2);
                BlockPos facadePos = new BlockPos(-2, 64, 5);
                BlockPos otherFacadePos = new BlockPos(-2, 64, 8);

                StubLevel serverLevel = makeLevel(unsafe, Level.OVERWORLD, false);
                serverLevel.put(realFencePos, oakFence);
                serverLevel.put(facadePos, facadeState);
                serverLevel.put(otherFacadePos, facadeState);

                StubLevel netherLevel = makeLevel(unsafe, Level.NETHER, false);
                netherLevel.put(facadePos, facadeState);

                StubLevel clientLevel = makeLevel(unsafe, Level.OVERWORLD, true);
                clientLevel.put(facadePos, facadeState);

                int bothFlags = Mc264BlockExtras.IMITATE_SHAPE | Mc264BlockExtras.IMITATE_COLLISION_SHAPE;

                // 1. Imitate oak_fence at (-2, 64, 5) via HC_SET_BLOCK_IMITATE.
                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), bothFlags, 1), "set oak_fence imitate");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "largeImitateCount after oak_fence");
                check(Mc264BlockExtras.hasAnyLargeImitates(), "hasAnyLargeImitates after oak_fence");
                check(!facadeState.hasLargeCollisionShape(), "raw BlockState cache remains false");
                check(Mc264BlockExtras.hasLargeCollisionShape(facadeState, serverLevel, facadePos),
                    "hook returns true for oak_fence facade pos");
                check(!Mc264BlockExtras.hasLargeCollisionShape(facadeState, serverLevel, otherFacadePos),
                    "hook returns false for unrelated MarrowBlock pos");
                check(!Mc264BlockExtras.hasLargeCollisionShape(facadeState, netherLevel, facadePos),
                    "hook returns false in other dimension");
                check(!Mc264BlockExtras.hasLargeCollisionShape(Blocks.STONE.defaultBlockState(), serverLevel, facadePos),
                    "hook returns false for non-MarrowBlock");
                check(!Mc264BlockExtras.hasLargeCollisionShape(facadeState, serverLevel, null),
                    "hook returns false for null pos");
                check(!Mc264BlockExtras.hasLargeCollisionShape(facadeState, null, facadePos),
                    "hook returns false for null CollisionGetter");

                // Negative control: unpatched BlockCollisions reproduces #827 (drops through to 64.0).
                checkNear(65.5, simulateDrop(unpatched, serverLevel, -1.5, 66.0, 2.5), "unpatched real oak_fence");
                checkNear(64.0, simulateDrop(unpatched, serverLevel, -1.5, 66.0, 5.5),
                    "unpatched oak_fence facade drops through (#827 repro)");

                // Patched BlockCollisions matches the real oak_fence across all four #827 probes.
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 2.5), "fr real oak_fence");
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "fc oak_fence facade");
                checkNear(64.0, simulateDrop(serverPatched, serverLevel, -1.15, 65.2, 5.5), "fs beside fence post");
                checkNear(5.75, simulateMoveZ(serverPatched, serverLevel, -1.5, 64.0, 6.2, -0.8),
                    "fh horizontal push into fence facade");
                // Entity.checkSupportingBlock-style thin probe at y = [65.5 - 1e-6, 65.5].
                AABB supportProbe = new AABB(-1.5 - HALF_WIDTH, 65.5 - 1.0e-6, 5.5 - HALF_WIDTH,
                    -1.5 + HALF_WIDTH, 65.5, 5.5 + HALF_WIDTH);
                check(collectPositions(serverPatched, serverLevel, supportProbe).contains(facadePos),
                    "supporting-block probe finds (-2, 64, 5) at y=65.5");
                // Unrelated facade at (-2, 64, 8) keeps its 1.0-tall base collision.
                checkNear(65.0, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 8.5), "unrelated facade");

                // 2. Replace with cobblestone_wall (1.5 tall): count stays 1, stops at 65.5.
                check(setImitate(adapter, 0, facadePos, Block.getId(cobbleWall), bothFlags, 1),
                    "replace with cobblestone_wall");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "largeImitateCount stays 1 for wall");
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "cobblestone_wall facade");

                // 3. Replace with closed oak_fence_gate (1.5 tall), then open oak_fence_gate (empty).
                check(setImitate(adapter, 0, facadePos, Block.getId(closedGate), bothFlags, 1),
                    "replace with closed oak_fence_gate");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "largeImitateCount stays 1 for closed gate");
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "closed fence gate facade");

                check(setImitate(adapter, 0, facadePos, Block.getId(openGate), bothFlags, 1),
                    "replace with open oak_fence_gate");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "largeImitateCount drops to 0 for open gate");
                checkNear(64.0, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "open fence gate facade");

                // 4. Replace with bottom oak_slab (0.5 tall) and with IMITATE_SHAPE-only oak_fence.
                check(setImitate(adapter, 0, facadePos, Block.getId(bottomSlab), bothFlags, 1),
                    "replace with bottom oak_slab");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "largeImitateCount stays 0 for slab");
                checkNear(64.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "bottom slab facade");

                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), Mc264BlockExtras.IMITATE_SHAPE, 1),
                    "set oak_fence IMITATE_SHAPE only");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "IMITATE_SHAPE alone does not increment count");
                checkNear(65.0, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5),
                    "IMITATE_SHAPE alone keeps base 1.0 collision");

                // 5. Counter lifecycle: clearImitatesBySlot, clearImitate, stateId=0 clear, reset.
                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), bothFlags, 1), "slot 1 fence");
                check(setImitate(adapter, 0, otherFacadePos, Block.getId(cobbleWall), bothFlags, 2), "slot 2 wall");
                checkEq(2, Mc264BlockExtras.largeImitateCount(), "2 large imitates");
                check(Mc264BlockExtras.clearImitatesBySlot(1), "clearImitatesBySlot(1)");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "1 large imitate after slot 1 clear");
                checkNear(65.0, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "slot 1 cleared to base");
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 8.5), "slot 2 wall preserved");
                Mc264BlockExtras.clearImitate(0, otherFacadePos);
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "0 large imitates after clearImitate");

                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), bothFlags, 1), "re-set fence");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "1 large imitate before stateId=0 clear");
                check(setImitate(adapter, 0, facadePos, 0, 0, 1), "clear via stateId=0");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "0 large imitates after stateId=0 clear");

                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), bothFlags, 1), "re-set fence for reset");
                Mc264BlockExtras.reset();
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "0 large imitates after reset");

                // 6. Remote-client MBS1_IMITATE_SET path with client-patched BlockCollisions.
                long facadeLong = facadePos.asLong();
                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(oakFence), 0.0f, bothFlags, 3)),
                    "remote oak_fence MBS1");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "server large count stays 0");
                checkEq(1, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count is 1");
                checkNear(65.5, simulateDrop(clientPatched, clientLevel, -1.5, 66.0, 5.5),
                    "remote client oak_fence facade");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(cobbleWall), 0.0f, bothFlags, 3)),
                    "remote cobblestone_wall MBS1");
                checkEq(1, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count stays 1 for wall");
                checkNear(65.5, simulateDrop(clientPatched, clientLevel, -1.5, 66.0, 5.5),
                    "remote client cobblestone_wall facade");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(bottomSlab), 0.0f, bothFlags, 3)),
                    "remote oak_slab MBS1");
                checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count drops to 0 for slab");
                checkNear(64.5, simulateDrop(clientPatched, clientLevel, -1.5, 66.0, 5.5),
                    "remote client oak_slab facade");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(oakFence), 0.0f, bothFlags, 3)),
                    "remote oak_fence for clear-slot");
                check(Mc264CollisionPolicy.onClientPayload(adapter, Mc264CollisionPolicy.encodeClearSlot(3)),
                    "remote MBS1_CLEAR_SLOT");
                checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count 0 after clear-slot");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(oakFence), 0.0f, bothFlags, 3)),
                    "remote oak_fence for delta clear");
                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, 0, 0.0f, 0, 3)),
                    "remote delta clear");
                checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count 0 after delta clear");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(oakFence), 0.0f, bothFlags, 3)),
                    "remote oak_fence for disconnect");
                Mc264CollisionPolicy.resetRemoteClient();
                checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count 0 after disconnect");
                check(!Mc264BlockExtras.hasAnyLargeImitates(), "no large imitates remaining");

                // --- Issue #910: unbound-tag safety, PendingTags.apply(), tag reload, and block-type collision ---
                Mc264CollisionPolicy.reset();
                long facadeHash = Xxh64.hash("xnet_test:facade");
                checkEq(facadeHash, facade.blockHash(), "registerBlock populates MarrowBlock.blockHash");
                check(Mc264CollisionPolicy.isMarrowBlockHash(adapter, facadeHash), "MarrowBlock accepted");
                check(!Mc264CollisionPolicy.isMarrowBlockHash(adapter, Xxh64.hash("minecraft:stone")), "vanilla stone rejected");
                check(!Mc264CollisionPolicy.isMarrowBlockHash(adapter, Xxh64.hash("minecraft:oak_leaves")), "vanilla oak_leaves rejected");
                check(!Mc264CollisionPolicy.isMarrowBlockHash(adapter, Xxh64.hash("example:nope")), "unknown block rejected");
                check(!Mc264CollisionPolicy.isMarrowBlockHash(adapter, 0L), "zero block hash rejected");

                ResourceKey<Block> paneKey = ResourceKey.create(
                    net.minecraft.core.registries.Registries.BLOCK,
                    net.minecraft.resources.Identifier.parse("example:grate_pane"));
                MarrowBlockBases.MarrowPaneBlock gratePane = new MarrowBlockBases.MarrowPaneBlock(
                    911, BlockBehaviour.Properties.of().setId(paneKey), rt);
                net.minecraft.core.Registry.register(BuiltInRegistries.BLOCK, paneKey, gratePane);
                long paneHash = Xxh64.hash("example:grate_pane");
                check(Mc264CollisionPolicy.isMarrowBlockHash(adapter, paneHash), "MarrowPaneBlock accepted as MarrowBlockRef");

                ResourceKey<Block> fallKey = ResourceKey.create(
                    net.minecraft.core.registries.Registries.BLOCK,
                    net.minecraft.resources.Identifier.parse("example:loose_dust"));
                MarrowBlockBases.MarrowFallingBlock looseDust = new MarrowBlockBases.MarrowFallingBlock(
                    912, 0xDBD3A0, BlockBehaviour.Properties.of().setId(fallKey), rt);
                net.minecraft.core.Registry.register(BuiltInRegistries.BLOCK, fallKey, looseDust);
                long fallHash = Xxh64.hash("example:loose_dust");
                check(Mc264CollisionPolicy.isMarrowBlockHash(adapter, fallHash), "MarrowFallingBlock accepted as MarrowBlockRef");

                net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> passLeavesTag =
                    net.minecraft.tags.TagKey.create(
                        net.minecraft.core.registries.Registries.ENTITY_TYPE,
                        net.minecraft.resources.Identifier.parse("example:can_pass_leaves"));
                net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> reloadTag =
                    net.minecraft.tags.TagKey.create(
                        net.minecraft.core.registries.Registries.ENTITY_TYPE,
                        net.minecraft.resources.Identifier.parse("example:reload_pass"));
                net.minecraft.tags.TagKey<net.minecraft.world.item.Item> seedsTag =
                    net.minecraft.tags.TagKey.create(
                        net.minecraft.core.registries.Registries.ITEM,
                        net.minecraft.resources.Identifier.parse("example:seeds"));
                long passLeavesHash = Xxh64.hash("example:can_pass_leaves");
                long reloadHash = Xxh64.hash("example:reload_pass");
                long seedsHash = Xxh64.hash("example:seeds");

                var beeHolder = BuiltInRegistries.ENTITY_TYPE.get(net.minecraft.resources.Identifier.parse("minecraft:bee")).orElseThrow();
                var cowHolder = BuiltInRegistries.ENTITY_TYPE.get(net.minecraft.resources.Identifier.parse("minecraft:cow")).orElseThrow();
                var seedHolder = BuiltInRegistries.ITEM.get(net.minecraft.resources.Identifier.parse("minecraft:wheat_seeds")).orElseThrow();
                var stoneHolder = BuiltInRegistries.ITEM.get(net.minecraft.resources.Identifier.parse("minecraft:stone")).orElseThrow();

                // Truly unbound MappedRegistry (TagSet.unbound() throws IllegalStateException) and unbound Holder.Reference.
                MappedRegistry<net.minecraft.world.entity.EntityType<?>> unboundReg = new MappedRegistry<>(
                    net.minecraft.core.registries.Registries.ENTITY_TYPE,
                    com.mojang.serialization.Lifecycle.stable());
                check(Mc264CollisionPolicy.buildTagIndex(unboundReg) == null,
                    "buildTagIndex returns null on unbound MappedRegistry");
                var unboundHolder = net.minecraft.core.Holder.Reference.createStandAlone(
                    unboundReg,
                    ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE,
                        net.minecraft.resources.Identifier.parse("example:unbound_entity")));
                check(!Mc264CollisionPolicy.safeHolderIs(unboundHolder, passLeavesTag),
                    "safeHolderIs returns false on unbound Holder.Reference");

                // Before PendingTags.apply(): bootstrapped all-empty registries must fail closed and not poison cache.
                check(Mc264CollisionPolicy.buildTagIndex(BuiltInRegistries.ENTITY_TYPE) == null,
                    "buildTagIndex returns null for all-empty bootstrapped ENTITY_TYPE");
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, passLeavesHash),
                    "unbound entity tag fails closed");
                check(!Mc264CollisionPolicy.matchesItemHolderTag(seedHolder, seedsHash),
                    "unbound item tag fails closed");

                // Prepare and apply tags; ensure unbound probe did not poison the cache.
                net.minecraft.core.Registry.PendingTags<net.minecraft.world.entity.EntityType<?>> pendingEnt =
                    BuiltInRegistries.ENTITY_TYPE.prepareTagReload(
                        new net.minecraft.tags.TagLoader.LoadResult<>(
                            net.minecraft.core.registries.Registries.ENTITY_TYPE,
                            Map.of(passLeavesTag, List.of(beeHolder))));
                net.minecraft.core.Registry.PendingTags<net.minecraft.world.item.Item> pendingItem =
                    BuiltInRegistries.ITEM.prepareTagReload(
                        new net.minecraft.tags.TagLoader.LoadResult<>(
                            net.minecraft.core.registries.Registries.ITEM,
                            Map.of(seedsTag, List.of(seedHolder))));
                // Still before apply(): must remain non-matching and not throw.
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, passLeavesHash),
                    "pending entity tag before apply fails closed");
                check(!Mc264CollisionPolicy.matchesItemHolderTag(seedHolder, seedsHash),
                    "pending item tag before apply fails closed");

                pendingEnt.apply();
                pendingItem.apply();
                check(Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, passLeavesHash),
                    "bee matches example:can_pass_leaves after PendingTags.apply");
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(cowHolder, passLeavesHash),
                    "cow does not match example:can_pass_leaves");
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, Xxh64.hash("example:unknown")),
                    "unknown entity tag fails closed");
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, 0L),
                    "zero entity tag hash fails closed");
                check(Mc264CollisionPolicy.matchesItemHolderTag(seedHolder, seedsHash),
                    "wheat_seeds matches example:seeds after PendingTags.apply");
                check(!Mc264CollisionPolicy.matchesItemHolderTag(stoneHolder, seedsHash),
                    "stone does not match example:seeds");
                check(!Mc264CollisionPolicy.matchesItemHolderTag(seedHolder, 0L),
                    "zero item tag hash fails closed");

                // Tag reload: swap membership and add a brand-new tag, then invalidate via onTagsUpdated().
                BuiltInRegistries.ENTITY_TYPE.prepareTagReload(
                    new net.minecraft.tags.TagLoader.LoadResult<>(
                        net.minecraft.core.registries.Registries.ENTITY_TYPE,
                        Map.of(passLeavesTag, List.of(), reloadTag, List.of(cowHolder)))).apply();
                Mc264CollisionPolicy.onTagsUpdated();
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, passLeavesHash),
                    "bee no longer matches after tag reload");
                check(Mc264CollisionPolicy.matchesEntityTypeHolderTag(cowHolder, reloadHash),
                    "cow matches newly added tag after onTagsUpdated");

                // Real MarrowBlock and MarrowPaneBlock getCollisionShape with block-type default + pos precedence.
                Mc264CollisionPolicy.Rule[] passAll = {
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, false, 0L, 0L),
                };
                Mc264CollisionPolicy.Rule[] solidAll = {
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, true, 0L, 0L),
                };
                check(Mc264CollisionPolicy.setPolicyServer(1, 10, 0, passAll), "bootstrap pass policy");
                check(Mc264CollisionPolicy.setPolicyServer(1, 11,
                    HostCallCodec.COLL_POLICY_DEFAULT_SOLID | HostCallCodec.COLL_POLICY_INSET_CONTACT, solidAll),
                    "bootstrap solid inset policy");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, facadeHash, 10), "bind facade type default");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, paneHash, 10), "bind pane type default");
                check(facadeState.getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "MarrowBlock uses block-type default PASS");
                check(facadeState.getCollisionShape(serverLevel, otherFacadePos, CollisionContext.empty()).isEmpty(),
                    "other MarrowBlock pos also uses block-type default PASS");
                check(gratePane.defaultBlockState().getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "MarrowPaneBlock uses block-type default PASS");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, fallHash, 10), "bind falling type default");
                check(looseDust.defaultBlockState().getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "MarrowFallingBlock uses block-type default PASS");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, fallHash, 11), "bind falling solid inset");
                check(looseDust.defaultBlockState().getCollisionShape(serverLevel, facadePos, CollisionContext.empty())
                    == Mc264CollisionPolicy.insetShape(), "MarrowFallingBlock uses SOLID_INSET");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, fallHash, 0), "clear falling type default");
                check(!looseDust.defaultBlockState().getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "MarrowFallingBlock restores full collision after clear");
                // Per-position binding overrides block-type default at facadePos only.
                checkEq(1, Mc264CollisionPolicy.setBlockPoliciesServer(1, 0, 11, new long[] { facadePos.asLong() }).length,
                    "bind facadePos override");
                check(facadeState.getCollisionShape(serverLevel, facadePos, CollisionContext.empty())
                    == Mc264CollisionPolicy.insetShape(), "per-position overrides block-type default");
                check(facadeState.getCollisionShape(serverLevel, otherFacadePos, CollisionContext.empty()).isEmpty(),
                    "otherFacadePos stays on block-type default");
                // Removing facadePos clears only the per-position override, leaving the block-type default active.
                Mc264CollisionPolicy.clearPos(serverLevel, 0, facadePos);
                check(facadeState.getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "clearPos preserves block-type default");
                // Remote client level uses MBS1_BLOCK_TYPE_POLICY_SET.
                Mc264CollisionPolicy.reset();
                check(Mc264CollisionPolicy.onClientPayload(adapter,
                    Mc264CollisionPolicy.encodePolicySet(1, 10, 0, passAll)), "remote pass policy");
                check(Mc264CollisionPolicy.onClientPayload(adapter,
                    Mc264CollisionPolicy.encodeBlockTypePolicySet(1, facadeHash, 10)), "remote facade type default");
                check(facadeState.getCollisionShape(clientLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "remote client MarrowBlock uses MBS1 block-type default PASS");
                check(!facadeState.getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "server level unaffected by remote-only block-type binding");
                Mc264CollisionPolicy.resetRemoteClient();
                check(!facadeState.getCollisionShape(clientLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "remote client restored to solid after disconnect");

                // --- Issue #1325: IMITATE_LIGHT and IMITATE_FRICTION ---
                testIssue1325ImitateLightAndFriction(unsafe, adapter, facade, cl, resolver);

                // --- Issue #1372: vanilla block-type collision policies, no suffocation, COLL_MATCH_VEHICLE ---
                testIssue1372VanillaCollisionPolicy(unsafe, adapter, facade, gratePane);
                testIssue1373MovementCheckBootstrap(unsafe, adapter, rt);
                testIssue1401MapScanBootstrap(unsafe, cl, resolver);
                testIssue1654MapScanForAndDimFlagsBootstrap(unsafe);
                testIssue1640MapCreateImageBootstrap();
                // #1983: STAT_ENTITY_KILLED (7) and STAT_ENTITY_KILLED_BY (8) resolve via BuiltInRegistries.ENTITY_TYPE; 9+ fails closed.
                {
                    Mc264PlayerOps pops = new Mc264PlayerOps(null);
                    long zombieH = Xxh64.hash("minecraft:zombie");
                    long missingH = Xxh64.hash("minecraft:definitely_not_an_entity");
                    net.minecraft.world.entity.EntityType<?> zombieType =
                        BuiltInRegistries.ENTITY_TYPE.getValue(net.minecraft.resources.Identifier.withDefaultNamespace("zombie"));
                    check(zombieType != null, "i1983/bs: zombie EntityType registered");
                    check(pops.resolveStat(null, com.marrow.hostcore.PlayerOpsCodec.STAT_ENTITY_KILLED, zombieH)
                            == net.minecraft.stats.Stats.ENTITY_KILLED.get(zombieType),
                        "i1983/bs: STAT_ENTITY_KILLED zombie");
                    check(pops.resolveStat(null, com.marrow.hostcore.PlayerOpsCodec.STAT_ENTITY_KILLED_BY, zombieH)
                            == net.minecraft.stats.Stats.ENTITY_KILLED_BY.get(zombieType),
                        "i1983/bs: STAT_ENTITY_KILLED_BY zombie");
                    check(pops.resolveStat(null, com.marrow.hostcore.PlayerOpsCodec.STAT_ENTITY_KILLED, missingH) == null,
                        "i1983/bs: unknown entity returns null");
                    check(pops.resolveStat(null, com.marrow.hostcore.PlayerOpsCodec.STAT_ENTITY_KILLED_BY, 0L) == null,
                        "i1983/bs: zero hash returns null");
                    check(pops.resolveStat(null, 9, zombieH) == null,
                        "i1983/bs: stat_type 9 returns null");
                    check(pops.resolveStat(null, 255, zombieH) == null,
                        "i1983/bs: stat_type 255 returns null");
                }
                testIssue1636MapOffMapMarkerBootstrap(unsafe, cl, resolver);
                testIssue1374ItemMergeRuleBootstrap(unsafe, adapter, serverLevel, clientLevel);
                testIssue1585BossBarsBootstrap();
                testIssue1969WaypointsBootstrap();
                testIssue1448RandomTickPolicyBootstrap(unsafe, adapter, serverLevel);
            } finally {
                Mc264BlockOps.setClientLookup(null);
                Mc264BlockExtras.reset();
                rt.shutdown();
                try (Stream<Path> walk = Files.walk(tmpDir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                    });
                }
            }
        }
    }

    private static byte[] encodeRtRateHc(int slot, long blockHash, float rate) {
        byte[] b = new byte[com.marrow.hostcore.ServerPolicyCodec.RANDOM_TICK_RATE_HC_REQ_BYTES];
        HostCallCodec.putLe32(b, 0, slot);
        HostCallCodec.putLe64(b, 4, blockHash);
        HostCallCodec.putLe32(b, 12, Float.floatToRawIntBits(rate));
        return b;
    }

    private static byte[] encodeRtWatchHc(int slot, long blockHash, int watch) {
        byte[] b = new byte[com.marrow.hostcore.ServerPolicyCodec.RANDOM_TICK_WATCH_HC_REQ_BYTES];
        HostCallCodec.putLe32(b, 0, slot);
        HostCallCodec.putLe64(b, 4, blockHash);
        b[12] = (byte) watch;
        return b;
    }

    private static void testIssue1448RandomTickPolicy() {
        Mc264ServerPolicy.reset();
        try {
            byte[] out = new byte[1];
            long wheat = com.marrow.hostcore.Xxh64.hash("minecraft:wheat");
            check(!Mc264ServerPolicy.hasAnyRandomTickRule(), "i1448: initially inactive");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 906, null, 16, out, 1), "i1448: null in 904");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 906, encodeRtRateHc(0, 0L, 0.5f), 16, out, 1), "i1448: zero hash 904");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 906, encodeRtRateHc(0, wheat, Float.NaN), 16, out, 1), "i1448: NaN 904");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 906, encodeRtRateHc(0, wheat, 1.1f), 16, out, 1), "i1448: >1 904");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 906, encodeRtRateHc(0, wheat, -0.1f), 16, out, 1), "i1448: <0 904");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 907, encodeRtWatchHc(0, wheat, 2), 13, out, 1), "i1448: bad watch byte");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, 906, encodeRtRateHc(0, wheat, 0.5f), 16, out, 0), "i1448: too small 904");
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, 906, encodeRtRateHc(0, wheat, 0.5f), 16, out, 1), "i1448: null ad rc");
            checkEq(0, out[0], "i1448: null ad false");

            // Multiplied across slots, 1.0 removes only caller.
            check(Mc264ServerPolicy.setRandomTickRate(1, wheat, 0.5f), "i1448: slot 1 0.5");
            check(Mc264ServerPolicy.setRandomTickRate(2, wheat, 0.5f), "i1448: slot 2 0.5");
            check(Mc264ServerPolicy.hasAnyRandomTickRule(), "i1448: active");
            check(Mc264ServerPolicy.effectiveRandomTickRate(wheat) == 0.25f, "i1448: 0.5*0.5=0.25");
            check(Mc264ServerPolicy.setRandomTickRate(1, wheat, 1.0f), "i1448: slot 1 clear");
            check(Mc264ServerPolicy.effectiveRandomTickRate(wheat) == 0.5f, "i1448: slot 2 remains 0.5");

            // Watches + clearSlot.
            check(Mc264ServerPolicy.setRandomTickWatch(2, wheat, true), "i1448: slot 2 watch");
            check(Mc264ServerPolicy.isRandomTickWatched(wheat), "i1448: watched");
            Mc264ServerPolicy.clearSlot(2);
            check(!Mc264ServerPolicy.isRandomTickWatched(wheat), "i1448: unwatched after clearSlot");
            check(!Mc264ServerPolicy.hasAnyRandomTickRule(), "i1448: inactive after clearSlot");

            // --- #1642: WorldWrite.mob_grief_watch framing, wildcard, caps, clearSlot, reset ---
            long ender = com.marrow.hostcore.Xxh64.hash("minecraft:enderman");
            long zombie = com.marrow.hostcore.Xxh64.hash("minecraft:zombie");
            check(!Mc264ServerPolicy.hasAnyMobGriefWatch(), "i1642: initially inactive");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 928, null, 13, out, 1), "i1642: null in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, 928, encodeRtWatchHc(0, ender, 2), 13, out, 1), "i1642: bad watch byte");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, 928, encodeRtWatchHc(0, ender, 1), 13, out, 0), "i1642: too small");
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, 928, encodeRtWatchHc(0, 0L, 1), 13, out, 1), "i1642: wildcard null ad rc");
            checkEq(0, out[0], "i1642: wildcard null ad false");
            check(Mc264ServerPolicy.setMobGriefWatch(1, ender, true), "i1642: slot 1 ender");
            check(Mc264ServerPolicy.hasAnyMobGriefWatch(), "i1642: active");
            check(Mc264ServerPolicy.isMobGriefWatched(ender), "i1642: ender watched");
            check(!Mc264ServerPolicy.isMobGriefWatched(zombie), "i1642: zombie not watched");
            check(Mc264ServerPolicy.setMobGriefWatch(2, 0L, true), "i1642: slot 2 wildcard");
            check(Mc264ServerPolicy.isMobGriefWatched(zombie), "i1642: zombie watched via wildcard");
            Mc264ServerPolicy.clearSlot(2);
            check(!Mc264ServerPolicy.isMobGriefWatched(zombie), "i1642: zombie unwatched after slot 2 clear");
            check(Mc264ServerPolicy.isMobGriefWatched(ender), "i1642: ender still watched by slot 1");
            Mc264ServerPolicy.clearSlot(1);
            check(!Mc264ServerPolicy.hasAnyMobGriefWatch(), "i1642: inactive after slot 1 clear");
            for (int i = 0; i < 256; i++) {
                check(Mc264ServerPolicy.setMobGriefWatch(3, 1000L + i, true), "i1642: slot cap fill " + i);
            }
            check(!Mc264ServerPolicy.setMobGriefWatch(3, 9999L, true), "i1642: slot cap 256 enforced");
            for (int s = 4; s <= 6; s++) {
                for (int i = 0; i < 256; i++) {
                    check(Mc264ServerPolicy.setMobGriefWatch(s, 10000L * s + i, true), "i1642: global fill");
                }
            }
            check(!Mc264ServerPolicy.setMobGriefWatch(7, 88888L, true), "i1642: global cap 1024 enforced");
            check(!Mc264ServerPolicy.isMobGriefCancelled(null, null, null, null, 0), "i1642: null mob safe");
            check(!Mc264ServerPolicy.onSnowGolemCanPlaceSnow(null, null, null, null), "i1872: null snow golem args safe");
            Mc264ServerPolicy.reset();
            check(!Mc264ServerPolicy.hasAnyMobGriefWatch(), "i1642: inactive after reset");
            // #1872: SnowGolem watch uses the same per-slot mob_grief_watch table and idle fast path.
            long snowGolemHash = com.marrow.hostcore.Xxh64.hash("minecraft:snow_golem");
            check(!Mc264ServerPolicy.isMobGriefWatched(snowGolemHash), "i1872: snow_golem initially unwatched");
            check(Mc264ServerPolicy.setMobGriefWatch(1, snowGolemHash, true), "i1872: watch snow_golem");
            check(Mc264ServerPolicy.hasAnyMobGriefWatch(), "i1872: active for snow_golem");
            check(Mc264ServerPolicy.isMobGriefWatched(snowGolemHash), "i1872: snow_golem watched");
            check(!Mc264ServerPolicy.isMobGriefWatched(ender), "i1872: enderman not watched");
            check(!Mc264ServerPolicy.onSnowGolemCanPlaceSnow(null, null, null, null), "i1872: null args safe while watched");
            Mc264ServerPolicy.reset();
            check(!Mc264ServerPolicy.hasAnyMobGriefWatch(), "i1872: inactive after snow_golem reset");

            // Bounds: 1024/slot, 4096 global.
            for (int s = 0; s < 4; s++) {
                for (int i = 0; i < 1024; i++) {
                    check(Mc264ServerPolicy.setRandomTickRate(s, 0x10000L + i, 0.5f), "i1448: fill rate");
                }
                check(!Mc264ServerPolicy.setRandomTickRate(s, 0x99999L, 0.5f), "i1448: per-slot cap 1024");
            }
            check(!Mc264ServerPolicy.setRandomTickRate(5, 0x99999L, 0.5f), "i1448: global cap 4096");
            // Updating an existing key still succeeds at cap.
            check(Mc264ServerPolicy.setRandomTickRate(0, 0x10000L, 0.25f), "i1448: update at cap");
            Mc264ServerPolicy.reset();
            check(!Mc264ServerPolicy.hasAnyRandomTickRule(), "i1448: inactive after reset");
        } finally {
            Mc264ServerPolicy.reset();
        }
    }

    public static void main(String[] args) throws Exception {
        testConstantsAndChannel();
        testMbtnParse();
        testCollisionPolicyAndMbs1();
        testIssue910TagMatchersAndBlockTypePolicy();
        testBlockTintBatch();
        testIssue1373PlayerMovementCheck();
        testIssue1401MapScanUnit();
        testIssue1654MapScanForAndDimFlagsUnit();
        testIssue1640MapCreateImageUnit();
        testIssue1636MapOffMapMarkerUnit();
        testIssue1374ItemMergeRule();
        testIssue1448RandomTickPolicy();
        testIssue1485PlayerFoodMaxAndHungerRules();
        testIssue1585BossBars();
        testIssue1969Waypoints();
        testIssue1588GameEvents();
        testIssue1630PlayerExhaustionScale();
        testIssue1631PlayerWearScale();
        testIssue1637BoatFriction();
        testIssue1701PlayerSprintBlocked();
        testIssue1740PlaySoundToPlayer();
        testIssue1789MinecartMaxSpeed();
        testIssue1863DragonKilledBefore();
        testIssue1892CommandArgEntities();
        testIssue1821PlayerDisplayName();
        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            System.out.println("[Mc264PillarOPr1Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarOPr1Test] PASS (" + checks + " checks, bootstrap skipped)");
        }
    }
}
