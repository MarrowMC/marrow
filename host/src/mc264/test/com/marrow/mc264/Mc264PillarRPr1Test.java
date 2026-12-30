package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.Msh2ShapeReader;
import com.marrow.hostcore.RegistryIdsCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.PowerParticleOption;
import net.minecraft.core.particles.SpellParticleOption;
import net.minecraft.server.Bootstrap;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

/**
 * Unit tests for Pillar R PR 1: {@code MBLX_*} bits 27..30, {@code BEV_NOTE_BLOCK_PLAY} /
 * {@code BEV_FALL_ON} / {@code BEV_REPLY_SET_FALL_DIST}, {@code MEXT}/{@code MBAP} parsing,
 * {@link Mc264VirtualRedstone} (per-slot max merge, 4096 cap, slot clear, reset),
 * {@link Mc264BlockLifecycle} (per-slot flag overrides, {@code MBS1_BLOCK_FLAG_SET} round-trip,
 * {@code NoteBlockInstrument} hashes), {@code SOUND_SRC_RECORDS}, {@code SOUND_EVENT} in
 * {@link Mc264RegistryIds}, and {@code PowerParticleOption}/{@code SpellParticleOption}.
 */
public final class Mc264PillarRPr1Test {
    private static int checks;

    private Mc264PillarRPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarRPr1Test] " + msg);
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + ": expected " + exp + " got " + got);
    }

    private static void testConstants() {
        checkEq(1 << 27, McntDefs.MBLX_FALL_ON_EVENT, "MBLX_FALL_ON_EVENT");
        checkEq(1 << 28, McntDefs.MBLX_NO_WATERLOG_FULL_CUBE, "MBLX_NO_WATERLOG_FULL_CUBE");
        checkEq(1 << 29, McntDefs.MBLX_SUSTAIN_PLANT_WHEN_FULL, "MBLX_SUSTAIN_PLANT_WHEN_FULL");
        checkEq(1 << 30, McntDefs.MBLX_CLIMBABLE_PLAYER_DRY, "MBLX_CLIMBABLE_PLAYER_DRY");
        checkEq(0x7FFF_FFFF, McntDefs.MBLX_FLAGS_MASK & 0x7FFF_FFFF, "MBLX_FLAGS_MASK keeps bits 0..30");
        checkEq(0xFFFF_FFFF, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK hex");

        checkEq(10, HostCallCodec.BEV_NOTE_BLOCK_PLAY, "BEV_NOTE_BLOCK_PLAY");
        checkEq(11, HostCallCodec.BEV_FALL_ON, "BEV_FALL_ON");
        checkEq(1 << 2, HostCallCodec.BEV_REPLY_SET_FALL_DIST, "BEV_REPLY_SET_FALL_DIST");
        checkEq(7, HostCallCodec.BEV_REPLY_FLAGS_MASK, "BEV_REPLY_FLAGS_MASK");
        check(new HostCallCodec.BlockEventReply(HostCallCodec.BEV_REPLY_SET_FALL_DIST, 1234, 0).hasFallDist(), "hasFallDist");
        check(!HostCallCodec.BlockEventReply.PASS.hasFallDist(), "PASS !hasFallDist");

        checkEq(143, HostCallCodec.HC_COMPARATOR_SIGNAL, "HC_COMPARATOR_SIGNAL");
        checkEq(144, HostCallCodec.HC_SET_BLOCK_FLAG_OVERRIDE, "HC_SET_BLOCK_FLAG_OVERRIDE");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_COMPARATOR_SIGNAL), "134 isHostCallOp");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_SET_BLOCK_FLAG_OVERRIDE), "135 isHostCallOp");
        checkEq(6, HostCallCodec.MBS1_BLOCK_FLAG_SET, "MBS1_BLOCK_FLAG_SET");
        checkEq(McntDefs.MBLX_CLIMBABLE_PLAYER_DRY, HostCallCodec.BLOCK_FLAG_OVERRIDE_MASK, "BLOCK_FLAG_OVERRIDE_MASK");

        checkEq(HostAbi.SOUND_HAS_SOURCE | (2 << HostAbi.SOUND_SOURCE_SHIFT), HudPhaseCodec.SOUND_SRC_RECORDS, "SOUND_SRC_RECORDS");
        checkEq(2, HudPhaseCodec.decodeSoundSourceOrdinal(HudPhaseCodec.SOUND_SRC_RECORDS), "decode SOUND_SRC_RECORDS");
        checkEq(SoundSource.RECORDS.ordinal(), 2, "SoundSource.RECORDS.ordinal == 2");
        check("minecraft:sound_event".equals(RegistryIdsCodec.REG_SOUND_EVENT), "REG_SOUND_EVENT");
        checkEq(10, Mc264RegistryIds.STATIC_REGISTRY_COUNT, "STATIC_REGISTRY_COUNT");
    }

    private static byte[] buildMbapMcnt(long h0, long p0, float c0, int f0, long h1, long p1, float c1, int f1) {
        int hdrEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbapOff = (hdrEnd + 7) & ~7;
        int mbapLen = 16 + 2 * McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE;
        int mextOff = (mbapOff + mbapLen + 7) & ~7;
        int total = mextOff + 16 + 16;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mbapOff, McntExtDir.MBAP_MAGIC);
        bb.putInt(mbapOff + 4, 2);
        bb.putInt(mbapOff + 8, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE);
        bb.putInt(mbapOff + 12, McntExtDir.MBAP_VERSION);
        int r0 = mbapOff + 16;
        bb.putLong(r0, h0);
        bb.putLong(r0 + 8, p0);
        bb.putFloat(r0 + 16, c0);
        bb.putInt(r0 + 20, f0);
        int r1 = r0 + 24;
        bb.putLong(r1, h1);
        bb.putLong(r1 + 8, p1);
        bb.putFloat(r1 + 16, c1);
        bb.putInt(r1 + 20, f1);

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MBAP_MAGIC);
        bb.putInt(mextOff + 20, mbapOff);
        bb.putInt(mextOff + 24, mbapLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MBAP_VERSION);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMbapParse() {
        long h0 = 0x100L;
        long h1 = 0x8000_0000_0000_0001L; // unsigned > h0
        long p0 = Xxh64.hash("minecraft:cherry_leaves");
        long p1 = Xxh64.hash("minecraft:tinted_leaves");
        byte[] ok = buildMbapMcnt(
            h0, p0, 0.1f, McntExtDir.BLOCK_ANIM_PARTICLE_BELOW | McntExtDir.BLOCK_ANIM_PARTICLE_RAIN_DRIP,
            h1, p1, 0.01f, McntExtDir.BLOCK_ANIM_PARTICLE_TINT_LEAF | McntExtDir.BLOCK_ANIM_PARTICLE_BELOW);
        McntExtDir.Parsed parsed = McntExtDir.parse(ok);
        checkEq(2, McntExtDir.MBAP_VERSION_V2, "MBAP_VERSION_V2");
        checkEq(32, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2, "STRIDE_BLOCK_ANIM_PARTICLE_V2");
        checkEq(256, McntExtDir.BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES, "BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES");
        checkEq(4, McntExtDir.MBAP_VERSION_V4, "MBAP_VERSION_V4");
        checkEq(64, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V4, "STRIDE_BLOCK_ANIM_PARTICLE_V4");
        checkEq(256, McntExtDir.BLOCK_ANIM_PARTICLE_MAX_FILTER_BYTES, "BLOCK_ANIM_PARTICLE_MAX_FILTER_BYTES");
        checkEq(2, parsed.blockAnimParticles().length, "MBAP count");
        checkEq(h0, parsed.blockAnimParticles()[0].blockHash(), "MBAP[0] hash");
        check(parsed.blockAnimParticles()[0].chance() == 0.1f, "MBAP[0] chance");
        check(parsed.blockAnimParticles()[0].cfgKey().isEmpty(), "MBAP[0] v1 empty cfgKey");
        checkEq(h1, parsed.blockAnimParticles()[1].blockHash(), "MBAP[1] hash");
        check(parsed.blockAnimParticles()[1].cfgKey().isEmpty(), "MBAP[1] v1 empty cfgKey");

        // MBAP v2 (32 B) with one config-gated record and one ungated record.
        byte[] keyBytes = "quartzelv.displayParticles".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbapOff = (poolOff + keyBytes.length + 7) & ~7;
        int mbapLen = 16 + 2 * McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2;
        int mextOff = (mbapOff + mbapLen + 7) & ~7;
        int total = mextOff + 32;
        byte[] v2Raw = new byte[total];
        ByteBuffer v2 = ByteBuffer.wrap(v2Raw).order(ByteOrder.LITTLE_ENDIAN);
        v2.putInt(0, ItemDef88.MCNT_MAGIC);
        v2.putInt(4, 1);
        v2.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        v2.putLong(16, total);
        v2.putInt(24, poolOff);
        v2.putInt(28, keyBytes.length);
        v2.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        System.arraycopy(keyBytes, 0, v2Raw, poolOff, keyBytes.length);
        v2.putInt(mbapOff, McntExtDir.MBAP_MAGIC);
        v2.putInt(mbapOff + 4, 2);
        v2.putInt(mbapOff + 8, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2);
        v2.putInt(mbapOff + 12, McntExtDir.MBAP_VERSION_V2);
        int r0 = mbapOff + 16;
        v2.putLong(r0, h0);
        v2.putLong(r0 + 8, p0);
        v2.putFloat(r0 + 16, 1.0f);
        v2.putInt(r0 + 20, 0);
        v2.putInt(r0 + 24, 0);
        v2.putInt(r0 + 28, keyBytes.length);
        int r1 = r0 + McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2;
        v2.putLong(r1, h1);
        v2.putLong(r1 + 8, p1);
        v2.putFloat(r1 + 16, 0.5f);
        v2.putInt(r1 + 20, 0);
        v2.putInt(r1 + 24, 0);
        v2.putInt(r1 + 28, 0);
        v2.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        v2.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        v2.putShort(mextOff + 6, (short) 1);
        v2.putInt(mextOff + 16, McntExtDir.MBAP_MAGIC);
        v2.putInt(mextOff + 20, mbapOff);
        v2.putInt(mextOff + 24, mbapLen);
        v2.putShort(mextOff + 28, (short) McntExtDir.MBAP_VERSION_V2);
        McntExtDir.Parsed parsedV2 = McntExtDir.parse(v2Raw);
        checkEq(2, parsedV2.blockAnimParticles().length, "MBAP v2 count");
        check("quartzelv.displayParticles".equals(parsedV2.blockAnimParticles()[0].cfgKey()), "MBAP v2[0] cfgKey");
        check(parsedV2.blockAnimParticles()[1].cfgKey().isEmpty(), "MBAP v2[1] empty cfgKey");

        // Reject unsorted, zero chance, >1 chance, and bad flags.
        boolean threwUnsorted = false;
        try { McntExtDir.parse(buildMbapMcnt(h1, p0, 0.1f, 0, h0, p1, 0.1f, 0)); }
        catch (IllegalArgumentException ex) { threwUnsorted = true; }
        check(threwUnsorted, "MBAP rejects unsorted");

        boolean threwZero = false;
        try { McntExtDir.parse(buildMbapMcnt(h0, p0, 0.0f, 0, h1, p1, 0.1f, 0)); }
        catch (IllegalArgumentException ex) { threwZero = true; }
        check(threwZero, "MBAP rejects chance=0");

        boolean threwFlags = false;
        try { McntExtDir.parse(buildMbapMcnt(h0, p0, 0.1f, 8, h1, p1, 0.1f, 0)); }
        catch (IllegalArgumentException ex) { threwFlags = true; }
        check(threwFlags, "MBAP rejects unknown flags");

        // MBAP v3 constants and box rotation/sampling parity with Msh2ShapeReader.rotateFacing.
        checkEq(3, McntExtDir.MBAP_VERSION_V3, "MBAP_VERSION_V3");
        checkEq(56, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V3, "STRIDE_BLOCK_ANIM_PARTICLE_V3");
        checkEq(16, McntExtDir.BLOCK_ANIM_PARTICLE_MAX_PER_BLOCK, "BLOCK_ANIM_PARTICLE_MAX_PER_BLOCK");
        check(McntExtDir.BLOCK_ANIM_PARTICLE_BOX_MIN == -16.0f, "BLOCK_ANIM_PARTICLE_BOX_MIN");
        check(McntExtDir.BLOCK_ANIM_PARTICLE_BOX_MAX == 32.0f, "BLOCK_ANIM_PARTICLE_BOX_MAX");
        check(parsed.blockAnimParticles()[0].isFullBox(), "MBAP v1 isFullBox");
        check(parsedV2.blockAnimParticles()[0].isFullBox(), "MBAP v2 isFullBox");
        if (hasClass("org.apache.commons.lang3.StringEscapeUtils")) {
            testMbapV3RotationAndSampling();
        } else {
            System.out.println("[Mc264PillarRPr1Test] skipping Direction rotation checks (commons-lang3 not on compile CP)");
        }
    }

    private static final class CountingRandom implements RandomSource {
        private final RandomSource delegate;
        private final float fixedFloat;
        private final boolean useFixedFloat;
        int nextDoubleCalls;

        CountingRandom(long seed, boolean useFixedFloat, float fixedFloat) {
            this.delegate = RandomSource.create(seed);
            this.useFixedFloat = useFixedFloat;
            this.fixedFloat = fixedFloat;
        }

        @Override public RandomSource fork() { return delegate.fork(); }
        @Override public PositionalRandomFactory forkPositional() { return delegate.forkPositional(); }
        @Override public void setSeed(long seed) { delegate.setSeed(seed); }
        @Override public int nextInt() { return delegate.nextInt(); }
        @Override public int nextInt(int bound) { return delegate.nextInt(bound); }
        @Override public long nextLong() { return delegate.nextLong(); }
        @Override public boolean nextBoolean() { return delegate.nextBoolean(); }
        @Override public float nextFloat() { return useFixedFloat ? fixedFloat : delegate.nextFloat(); }
        @Override public double nextDouble() { nextDoubleCalls++; return delegate.nextDouble(); }
        @Override public double nextGaussian() { return delegate.nextGaussian(); }
    }

    private static void checkNear(double exp, double got, double eps, String msg) {
        check(Math.abs(exp - got) <= eps, msg + ": expected " + exp + " got " + got);
    }

    private static void testMbapV3RotationAndSampling() {
        check(Mc264BlockLifecycle.resolveAnimParticleFacing(null) == Direction.NORTH, "null state -> NORTH");
        float[][] cases = {
            { 1.0f, 2.0f, 3.0f, 5.0f, 7.0f, 11.0f },
            { -4.0f, 14.0f, -0.5f, 20.0f, 18.0f, 2.0f },
            { 8.0f, 14.72f, 12.32f, 8.0f, 14.72f, 12.32f },
            { 0.0f, 0.0f, 0.0f, 16.0f, 16.0f, 16.0f }
        };
        double[] got = new double[6];
        for (int ci = 0; ci < cases.length; ci++) {
            float[] c = cases[ci];
            McntExtDir.BlockAnimParticleDef def = new McntExtDir.BlockAnimParticleDef(
                1L, 2L, 1.0f, 0, "", c[0], c[1], c[2], c[3], c[4], c[5]);
            double[] unit = { c[0] / 16.0, c[1] / 16.0, c[2] / 16.0, c[3] / 16.0, c[4] / 16.0, c[5] / 16.0 };
            for (Direction dir : Direction.values()) {
                double[] exp = Msh2ShapeReader.rotateFacing(unit, Msh2ShapeReader.FACE_NORTH, dir.get3DDataValue());
                Mc264BlockLifecycle.rotateAnimParticleBox(def, dir, got);
                check(got[0] <= got[3] && got[1] <= got[4] && got[2] <= got[5],
                    "rotated box normalized case=" + ci + " dir=" + dir);
                for (int k = 0; k < 6; k++) {
                    checkNear(exp[k], got[k], 1e-12, "rotate parity case=" + ci + " dir=" + dir + " [" + k + "]");
                }
            }
        }

        // Vanilla wall torch flame point (8, 14.72, 12.32) == (0.5, 0.92, 0.77) facing NORTH.
        McntExtDir.BlockAnimParticleDef wallTip = new McntExtDir.BlockAnimParticleDef(
            1L, 2L, 1.0f, 0, "", 8.0f, 14.72f, 12.32f, 8.0f, 14.72f, 12.32f);
        CountingRandom rng = new CountingRandom(42L, true, 0.0f);
        double[] off = new double[3];
        Mc264BlockLifecycle.sampleAnimParticleOffset(wallTip, Direction.NORTH, rng, off);
        checkNear(0.5, off[0], 1e-6, "wall torch N x");
        checkNear(0.92, off[1], 1e-6, "wall torch N y");
        checkNear(0.77, off[2], 1e-6, "wall torch N z");
        Mc264BlockLifecycle.sampleAnimParticleOffset(wallTip, Direction.EAST, rng, off);
        checkNear(0.23, off[0], 1e-6, "wall torch E x");
        checkNear(0.92, off[1], 1e-6, "wall torch E y");
        checkNear(0.5, off[2], 1e-6, "wall torch E z");
        Mc264BlockLifecycle.sampleAnimParticleOffset(wallTip, Direction.SOUTH, rng, off);
        checkNear(0.5, off[0], 1e-6, "wall torch S x");
        checkNear(0.92, off[1], 1e-6, "wall torch S y");
        checkNear(0.23, off[2], 1e-6, "wall torch S z");
        Mc264BlockLifecycle.sampleAnimParticleOffset(wallTip, Direction.WEST, rng, off);
        checkNear(0.77, off[0], 1e-6, "wall torch W x");
        checkNear(0.92, off[1], 1e-6, "wall torch W y");
        checkNear(0.5, off[2], 1e-6, "wall torch W z");
        checkEq(0, rng.nextDoubleCalls, "fixed point never calls random.nextDouble()");

        // Flat 2D opening (minY == maxY) consumes nextDouble() only on X and Z.
        McntExtDir.BlockAnimParticleDef opening = new McntExtDir.BlockAnimParticleDef(
            1L, 2L, 1.0f, 0, "", 4.0f, 16.0f, 4.0f, 12.0f, 16.0f, 12.0f);
        Mc264BlockLifecycle.sampleAnimParticleOffset(opening, Direction.NORTH, rng, off);
        checkEq(2, rng.nextDoubleCalls, "2D box calls nextDouble() twice");
        check(off[1] == 1.0 && off[0] >= 0.25 && off[0] < 0.75 && off[2] >= 0.25 && off[2] < 0.75,
            "2D box sample in range with exact Y");

        // 3D asymmetric box samples stay inside rotated [min, max) for all 6 facings.
        McntExtDir.BlockAnimParticleDef asym = new McntExtDir.BlockAnimParticleDef(
            1L, 2L, 1.0f, 0, "", 1.0f, 2.0f, -2.0f, 5.0f, 7.0f, 1.0f);
        for (Direction dir : Direction.values()) {
            Mc264BlockLifecycle.rotateAnimParticleBox(asym, dir, got);
            for (int s = 0; s < 16; s++) {
                Mc264BlockLifecycle.sampleAnimParticleOffset(asym, dir, rng, off);
                check(off[0] >= got[0] && off[0] <= got[3]
                    && off[1] >= got[1] && off[1] <= got[4]
                    && off[2] >= got[2] && off[2] <= got[5],
                    "3D box sample in bounds dir=" + dir + " s=" + s);
            }
        }
    }

    private static boolean hasClass(String name) {
        try { Class.forName(name, false, Mc264PillarRPr1Test.class.getClassLoader()); return true; }
        catch (Throwable t) { return false; }
    }

    private static void testVirtualRedstone() {
        Mc264VirtualRedstone.reset();
        check(!Mc264VirtualRedstone.hasAny(), "initially empty");
        checkEq(0x0000_0000_0000_09C5L, Mc264VirtualRedstone.maxPackedNibbles(0x05C1L, 0x0945L), "maxPackedNibbles");
        if (!hasClass("io.netty.handler.codec.DecoderException")) {
            System.out.println("[Mc264PillarRPr1Test] skipping BlockPos virtual-redstone checks (compile-only CP)");
            return;
        }
        BlockPos p = new BlockPos(10, 64, -20);
        byte[] w1 = { 0, 5, 12, 0, 0, 0 };
        byte[] s1 = { 0, 3, 0, 0, 0, 0 };
        byte[] w2 = { 0, 9, 4, 0, 0, 0 };
        byte[] s2 = { 0, 1, 7, 0, 0, 0 };
        long pk1 = HostCallCodec.packRedstoneSided(w1, 0, s1, 0);
        long pk2 = HostCallCodec.packRedstoneSided(w2, 0, s2, 0);

        check(Mc264VirtualRedstone.setSided(null, 0, p, null, 1, pk1), "slot 1 set");
        check(Mc264VirtualRedstone.setSided(null, 0, p, null, 2, pk2), "slot 2 set");
        check(Mc264VirtualRedstone.hasAny(), "hasAny true");
        checkEq(1, Mc264VirtualRedstone.activeCount(), "merged 1 pos");
        long merged = Mc264VirtualRedstone.getMergedPacked(0, 10, 64, -20);
        checkEq(9, HostCallCodec.unpackRedstoneWeak(merged, 1), "merged weak UP=max(5,9)");
        checkEq(12, HostCallCodec.unpackRedstoneWeak(merged, 2), "merged weak NORTH=max(12,4)");
        checkEq(3, HostCallCodec.unpackRedstoneStrong(merged, 1), "merged strong UP=max(3,1)");
        checkEq(7, HostCallCodec.unpackRedstoneStrong(merged, 2), "merged strong NORTH=max(0,7)");

        // Clearing slot 2 leaves slot 1 intact.
        checkEq(1, Mc264VirtualRedstone.clearSlot(null, 2), "clearSlot 2 removed 1");
        checkEq(pk1, Mc264VirtualRedstone.getMergedPacked(0, 10, 64, -20), "slot 1 remains");

        // Clearing slot 1 empties and drops fast-path flag.
        checkEq(1, Mc264VirtualRedstone.clearSlot(null, 1), "clearSlot 1 removed 1");
        check(!Mc264VirtualRedstone.hasAny(), "hasAny false after clear");
        checkEq(0, Mc264VirtualRedstone.activeCount(), "activeCount 0");

        // Reject negative slot and enforce 4096 cap.
        check(!Mc264VirtualRedstone.setSided(null, 0, p, null, -1, pk1), "reject negative slot");
        for (int i = 0; i < Mc264VirtualRedstone.MAX_ENTRIES; i++) {
            check(Mc264VirtualRedstone.setSided(null, 0, new BlockPos(i, 64, 0), null, 3, pk1), "fill " + i);
        }
        check(!Mc264VirtualRedstone.setSided(null, 0, new BlockPos(99999, 64, 0), null, 3, pk1), "reject 4097th");
        // Updating existing position still succeeds at cap.
        check(Mc264VirtualRedstone.setSided(null, 0, new BlockPos(0, 64, 0), null, 3, pk2), "update at cap");
        // Mc264BlockExtras.reset() clears virtual redstone too.
        Mc264BlockExtras.reset();
        check(!Mc264VirtualRedstone.hasAny(), "reset via Mc264BlockExtras");
        checkEq(0, Mc264VirtualRedstone.activeCount(), "0 after reset");
    }

    private static void testFlagOverridesAndMbs1() {
        Mc264BlockLifecycle.reset();
        long bh = Xxh64.hash("dynamictrees:oak_branch");
        int bit = McntDefs.MBLX_CLIMBABLE_PLAYER_DRY;
        check(!Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "default enabled");
        checkEq(-1, Mc264BlockLifecycle.applyFlagOverride(0, bh, 1, false, false), "reject unsupported bit");
        checkEq(-1, Mc264BlockLifecycle.applyFlagOverride(0, 0L, bit, false, false), "reject zero hash");

        checkEq(bit, Mc264BlockLifecycle.applyFlagOverride(1, bh, bit, false, false), "slot 1 disable");
        checkEq(bit, Mc264BlockLifecycle.applyFlagOverride(2, bh, bit, false, false), "slot 2 disable");
        check(Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "disabled");
        check(Mc264BlockLifecycle.clearFlagOverridesBySlot(1), "clear slot 1");
        check(Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "still disabled by slot 2");
        checkEq(0, Mc264BlockLifecycle.applyFlagOverride(2, bh, bit, true, false), "slot 2 re-enable");
        check(!Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "re-enabled");
        checkEq(0, Mc264BlockLifecycle.disabledBlockCount(), "disabledBlockCount 0");

        // MBS1_BLOCK_FLAG_SET S2C round-trip + MBS1_CLEAR_SLOT + MBS1_RESET_ALL.
        byte[] frame = Mc264CollisionPolicy.encodeBlockFlagSet(4, bh, bit);
        check(Mc264CollisionPolicy.onClientPayload(null, frame), "apply MBS1_BLOCK_FLAG_SET");
        check(Mc264BlockLifecycle.isBlockFlagDisabled(true, bh, bit), "remote disabled");
        check(!Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "server unaffected");
        byte[] badFrame = Mc264CollisionPolicy.encodeBlockFlagSet(4, bh, 1);
        check(!Mc264CollisionPolicy.onClientPayload(null, badFrame), "reject bad MBS1 flag mask");
        check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeClearSlot(4)), "MBS1_CLEAR_SLOT");
        check(!Mc264BlockLifecycle.isBlockFlagDisabled(true, bh, bit), "remote cleared by slot");

        check(Mc264CollisionPolicy.onClientPayload(null, frame), "re-apply MBS1_BLOCK_FLAG_SET");
        check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeResetAll()), "MBS1_RESET_ALL");
        checkEq(0, Mc264BlockLifecycle.remoteDisabledBlockCount(), "remote cleared by reset");

        // Comparator & flag-override bad-arg checks (no server needed).
        byte[] out = new byte[1];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264VirtualRedstone.hcComparatorSignal(null, new byte[16], 16, out, 1), "comp bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264VirtualRedstone.hcComparatorSignal(null, new byte[17], 17, out, 0), "comp small out");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264BlockLifecycle.hcSetBlockFlagOverride(null, new byte[19], 19, out, 1), "flag bad len");
    }

    private static void testBootstrappedParticlesAndRegistry() {
        try {
            Class.forName("org.slf4j.LoggerFactory");
        } catch (ClassNotFoundException e) {
            System.out.println("[Mc264PillarRPr1Test] skipping Bootstrap checks (slf4j not on compile CP)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        ParticleOptions db = Mc264Adapter.toParticleOptions(ParticleTypes.DRAGON_BREATH, 0);
        check(db instanceof PowerParticleOption ppo && ppo.getPower() == 1.0f, "DRAGON_BREATH -> PowerParticleOption(1.0)");
        ParticleOptions ef0 = Mc264Adapter.toParticleOptions(ParticleTypes.EFFECT, 0);
        check(ef0 instanceof SpellParticleOption spo && spo.getPower() == 1.0f && spo.getRed() == 1.0f, "EFFECT(0) -> white SpellParticleOption");
        ParticleOptions efC = Mc264Adapter.toParticleOptions(ParticleTypes.INSTANT_EFFECT, 0xFF0000FF);
        check(efC instanceof SpellParticleOption spo && spo.getRed() == 1.0f && spo.getGreen() == 0.0f && spo.getBlue() == 0.0f,
            "INSTANT_EFFECT(red) -> red SpellParticleOption");

        for (NoteBlockInstrument inst : NoteBlockInstrument.values()) {
            checkEq(Xxh64.hash(inst.getSerializedName()), Mc264BlockLifecycle.instrumentHash(inst),
                "instrumentHash " + inst.getSerializedName());
        }

        byte[] mrg = Mc264RegistryIds.buildStaticMrg1(new com.marrow.hostcore.HostDiagRing());
        check(mrg != null && mrg.length > 0, "buildStaticMrg1 non-empty");
        long sndHash = Xxh64.hash(RegistryIdsCodec.REG_SOUND_EVENT);
        int cnt = HostCallCodec.getLe32(mrg, 8);
        checkEq(10, cnt, "MRG1 registry_count == 10");
        boolean foundSound = false;
        int payloadOff = RegistryIdsCodec.MRG1_HEADER_BYTES + cnt * RegistryIdsCodec.MRG1_ENTRY_BYTES;
        for (int i = 0; i < cnt; i++) {
            int at = RegistryIdsCodec.MRG1_HEADER_BYTES + i * RegistryIdsCodec.MRG1_ENTRY_BYTES;
            if (HostCallCodec.getLe64(mrg, at) == sndHash) {
                int off = HostCallCodec.getLe32(mrg, at + 8);
                int len = HostCallCodec.getLe32(mrg, at + 12);
                String text = new String(mrg, payloadOff + off, len, java.nio.charset.StandardCharsets.UTF_8);
                foundSound = text.contains("minecraft:block.note_block.harp\n");
                break;
            }
        }
        check(foundSound, "MRG1 includes minecraft:sound_event with note_block.harp");

        // MarrowBlock caches per-block MBAP enabled state across epochs without client-only refs.
        try {
            java.lang.reflect.Field fr = net.minecraft.core.MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            fr.setBoolean(net.minecraft.core.registries.BuiltInRegistries.BLOCK, false);
            java.lang.reflect.Field ih =
                net.minecraft.core.MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            ih.set(net.minecraft.core.registries.BuiltInRegistries.BLOCK, new java.util.IdentityHashMap<>());
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("unfreeze BLOCK registry failed", ex);
        }
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.block.Block> elvKey =
            net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.BLOCK,
                net.minecraft.resources.Identifier.fromNamespaceAndPath("quartzelv", "elevator"));
        long elvHash = Xxh64.hash("quartzelv:elevator");
        MarrowBlock elv = new MarrowBlock(
            0,
            net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(elvKey),
            false, null, null, null);
        elv.configureExtras(elvHash, 0, null);
        check(elv.isAnimParticleEnabled(null), "MarrowBlock null runtime defaults enabled");
        Mc264BlockLifecycle.onAnimateTick(null, elv.blockHash(), null, null, null);

        // Verify MarrowBlock.isAnimParticleEnabled flips true -> false -> true with HostCoreRuntime epoch.
        java.util.concurrent.atomic.AtomicInteger cfgState =
            new java.util.concurrent.atomic.AtomicInteger(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_BOOL_UNSET);
        com.marrow.hostcore.NativeBackend realAlloc = com.marrow.hostcore.NativeBackend.create();
        java.util.HashMap<Long, com.marrow.hostcore.OffHeapRegion> stubRegions = new java.util.HashMap<>();
        com.marrow.hostcore.NativeBackend stubBe = (com.marrow.hostcore.NativeBackend) java.lang.reflect.Proxy.newProxyInstance(
            com.marrow.hostcore.NativeBackend.class.getClassLoader(),
            new Class<?>[] { com.marrow.hostcore.NativeBackend.class },
            (proxy, method, margs) -> switch (method.getName()) {
                case "backendName" -> "stub";
                case "hostCapBit" -> Long.valueOf(0L);
                case "isBound", "bind" -> Boolean.TRUE;
                case "abiVersion" -> Integer.valueOf(HostAbi.ABI_VERSION);
                case "allocAligned" -> {
                    com.marrow.hostcore.OffHeapRegion r =
                        realAlloc.allocAligned(((Long) margs[0]).longValue(), ((Long) margs[1]).longValue());
                    stubRegions.put(Long.valueOf(r.address()), r);
                    yield r;
                }
                case "query" -> {
                    long kind = ((Long) margs[0]).longValue();
                    if (kind == com.marrow.hostcore.HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                        long outAddr = ((Long) margs[2]).longValue();
                        long outLen = ((Long) margs[3]).longValue();
                        if (outAddr != 0L && outLen >= 8L) {
                            com.marrow.hostcore.OffHeapRegion r = stubRegions.get(Long.valueOf(outAddr));
                            if (r != null) {
                                r.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                            }
                        }
                        yield Long.valueOf(8L);
                    }
                    yield Long.valueOf(0L);
                }
                case "setConfig" -> com.marrow.hostcore.HostCoreRuntime.CTL_CFG_GET_BOOL.equals(margs[1])
                    ? Integer.valueOf(cfgState.get())
                    : Integer.valueOf(0);
                default -> {
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) yield Boolean.FALSE;
                    if (rt == int.class) yield Integer.valueOf(0);
                    if (rt == long.class) yield Long.valueOf(0L);
                    yield null;
                }
            });
        java.nio.file.Path tmpDir;
        try {
            tmpDir = java.nio.file.Files.createTempDirectory("marrow-pr1-mbap-");
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
        com.marrow.hostcore.HostCoreRuntime rt = new com.marrow.hostcore.HostCoreRuntime(
            stubBe, tmpDir, HostAbi.MC_26_4_1, true, false, false);
        try {
            byte[] kb = "quartzelv.displayParticles".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            int pOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
            int mOff = (pOff + kb.length + 7) & ~7;
            int mLen = 16 + McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2;
            int eOff = (mOff + mLen + 7) & ~7;
            int tot = eOff + 32;
            byte[] raw = new byte[tot];
            ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0, ItemDef88.MCNT_MAGIC);
            bb.putInt(4, 1);
            bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
            bb.putLong(16, tot);
            bb.putInt(24, pOff);
            bb.putInt(28, kb.length);
            bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, eOff);
            System.arraycopy(kb, 0, raw, pOff, kb.length);
            bb.putInt(mOff, McntExtDir.MBAP_MAGIC);
            bb.putInt(mOff + 4, 1);
            bb.putInt(mOff + 8, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2);
            bb.putInt(mOff + 12, McntExtDir.MBAP_VERSION_V2);
            bb.putLong(mOff + 16, elvHash);
            bb.putLong(mOff + 24, Xxh64.hash("minecraft:reverse_portal"));
            bb.putFloat(mOff + 32, 1.0f);
            bb.putInt(mOff + 36, 0);
            bb.putInt(mOff + 40, 0);
            bb.putInt(mOff + 44, kb.length);
            bb.putInt(eOff, McntExtDir.MEXT_MAGIC);
            bb.putShort(eOff + 4, (short) McntExtDir.MEXT_VERSION);
            bb.putShort(eOff + 6, (short) 1);
            bb.putInt(eOff + 16, McntExtDir.MBAP_MAGIC);
            bb.putInt(eOff + 20, mOff);
            bb.putInt(eOff + 24, mLen);
            bb.putShort(eOff + 28, (short) McntExtDir.MBAP_VERSION_V2);
            check(rt.init(0L), "stub rt init");
            rt.mergeExtBlockDefs(McntExtDir.parse(raw));
            check(elv.isAnimParticleEnabled(rt), "MarrowBlock unset -> enabled");
            cfgState.set(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_BOOL_FALSE);
            rt.setControl(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_RELOAD_LOCAL, "");
            check(!elv.isAnimParticleEnabled(rt), "MarrowBlock reload false -> disabled");
            check(rt.activeBlockAnimParticle(elvHash) == null, "activeBlockAnimParticle null when disabled");
            cfgState.set(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_BOOL_TRUE);
            rt.setControl(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_RELOAD_LOCAL, "");
            check(elv.isAnimParticleEnabled(rt), "MarrowBlock reload true -> enabled");
            check(rt.activeBlockAnimParticle(elvHash) != null, "activeBlockAnimParticle restored");
            check(Mc264BlockLifecycle.resolveAnimParticleFacing(elv.defaultBlockState()) == Direction.NORTH,
                "non-facing MarrowBlock -> NORTH");
            Mc264BlockLifecycle.onAnimateTick(rt, elvHash, elv.defaultBlockState(), null, BlockPos.ZERO, null);

            // MBAP v3 multi-binding + HORIZONTAL_FACING and 6-way FACING dispatch (#1260).
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.block.Block> wtKey =
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.BLOCK,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("aquatictorches", "wall_torch"));
            long wtHash = Xxh64.hash("aquatictorches:wall_torch");
            MarrowBlock wallTorch = new MarrowBlock(
                1, McntDefs.STATE_FACING,
                net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(wtKey),
                false, null, null, rt);
            wallTorch.configureExtras(wtHash, 0, null);

            net.minecraft.resources.ResourceKey<net.minecraft.world.level.block.Block> nzKey =
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.BLOCK,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("aquatictorches", "nozzle"));
            long nzHash = Xxh64.hash("aquatictorches:nozzle");
            MarrowBlock nozzle = new MarrowBlock(
                2, McntDefs.STATE_FACING_6,
                net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(nzKey),
                false, null, null, rt);
            nozzle.configureExtras(nzHash, 0, null);

            long pSmoke = Xxh64.hash("minecraft:smoke");
            long pFlame = Xxh64.hash("minecraft:flame");
            McntExtDir.BlockAnimParticleDef nzDef = new McntExtDir.BlockAnimParticleDef(
                nzHash, pSmoke, 1.0f, 0, "", 6.0f, 6.0f, -0.5f, 10.0f, 10.0f, 0.5f);
            McntExtDir.Parsed empty = McntExtDir.Parsed.EMPTY;
            rt.mergeExtBlockDefs(new McntExtDir.Parsed(
                empty.entries(), empty.gameEvents(), empty.spawnEggs(), empty.projExtras(),
                empty.itemExt2(), empty.itemAttrMods(), empty.skulls(), empty.smithingTemplates(),
                empty.blockTints(),
                new McntExtDir.BlockAnimParticleDef[] {
                    new McntExtDir.BlockAnimParticleDef(wtHash, pSmoke, 1.0f, 0, "aquatictorches.smoke", 8f, 14.72f, 12.32f, 8f, 14.72f, 12.32f),
                    new McntExtDir.BlockAnimParticleDef(wtHash, pFlame, 1.0f, 0, "", 8f, 14.72f, 12.32f, 8f, 14.72f, 12.32f),
                    nzDef
                },
                empty.blockTintProcs(), empty.spawnPlacements(), empty.zombies(), empty.blockExt2(),
                empty.poiTypes(), empty.villagerProfs(), empty.potions(), empty.entityExts(),
                empty.vanillaBlockLights(), empty.blockOpenSounds(), empty.blockCloneItems(), empty.beaconEffects(), empty.blockModels(), empty.stackClicks(), empty.toolChanges(), empty.raiders(), empty.villagerThreats(), empty.itemUses(), empty.itemBreaks(), empty.itemModels(), empty.blockComparatorProps(), empty.entitySounds(), empty.entityAdds(), empty.trimMaterialIcons(), empty.blockSignalProps(), empty.plantSupports(), empty.intComponents(), empty.itemIntCompDefaults(), empty.blockShapeAliases(), empty.blockHeldOutlines()));

            record Emitted(ParticleOptions opts, double x, double y, double z) {}
            BlockPos pos = new BlockPos(10, 64, -20);
            CountingRandom cr = new CountingRandom(7L, true, 0.0f);
            Direction[] horiz = { Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST };
            double[][] expWt = {
                { 10.5, 64.92, -19.23 },
                { 10.23, 64.92, -19.5 },
                { 10.5, 64.92, -19.77 },
                { 10.77, 64.92, -19.5 }
            };
            for (int di = 0; di < horiz.length; di++) {
                BlockState st = wallTorch.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, horiz[di]);
                check(Mc264BlockLifecycle.resolveAnimParticleFacing(st) == horiz[di], "wallTorch facing " + horiz[di]);
                List<Emitted> out = new ArrayList<>();
                Mc264BlockLifecycle.dispatchAnimParticles(rt, wtHash, st, null, pos, cr,
                    (o, x, y, z) -> out.add(new Emitted(o, x, y, z)));
                checkEq(2, out.size(), "wallTorch emits 2 particles for " + horiz[di]);
                check(out.get(0).opts() == ParticleTypes.SMOKE, "wallTorch[0] is SMOKE");
                check(out.get(1).opts() == ParticleTypes.FLAME, "wallTorch[1] is FLAME");
                for (int ei = 0; ei < 2; ei++) {
                    checkNear(expWt[di][0], out.get(ei).x(), 1e-6, "wallTorch " + horiz[di] + " x");
                    checkNear(expWt[di][1], out.get(ei).y(), 1e-6, "wallTorch " + horiz[di] + " y");
                    checkNear(expWt[di][2], out.get(ei).z(), 1e-6, "wallTorch " + horiz[di] + " z");
                }
            }
            checkEq(0, cr.nextDoubleCalls, "wallTorch fixed-point dispatch calls nextDouble() 0 times");

            // Gate smoke off -> wallTorch stays enabled and emits only FLAME.
            cfgState.set(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_BOOL_FALSE);
            rt.setControl(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_RELOAD_LOCAL, "");
            check(wallTorch.isAnimParticleEnabled(rt), "wallTorch stays enabled with ungated flame");
            List<Emitted> flameOnly = new ArrayList<>();
            Mc264BlockLifecycle.dispatchAnimParticles(rt, wtHash, wallTorch.defaultBlockState(), null, pos, cr,
                (o, x, y, z) -> flameOnly.add(new Emitted(o, x, y, z)));
            checkEq(1, flameOnly.size(), "wallTorch emits 1 particle when smoke gated off");
            check(flameOnly.get(0).opts() == ParticleTypes.FLAME, "wallTorch remaining particle is FLAME");

            // 6-way FACING nozzle (including UP and DOWN).
            double[] rbox = new double[6];
            for (Direction dir : Direction.values()) {
                BlockState st = nozzle.defaultBlockState().setValue(BlockStateProperties.FACING, dir);
                check(Mc264BlockLifecycle.resolveAnimParticleFacing(st) == dir, "nozzle facing " + dir);
                Mc264BlockLifecycle.rotateAnimParticleBox(nzDef, dir, rbox);
                List<Emitted> out = new ArrayList<>();
                Mc264BlockLifecycle.dispatchAnimParticles(rt, nzHash, st, null, pos, cr,
                    (o, x, y, z) -> out.add(new Emitted(o, x, y, z)));
                checkEq(1, out.size(), "nozzle emits 1 particle for " + dir);
                Emitted em = out.get(0);
                check(em.x() >= pos.getX() + rbox[0] && em.x() <= pos.getX() + rbox[3]
                    && em.y() >= pos.getY() + rbox[1] && em.y() <= pos.getY() + rbox[4]
                    && em.z() >= pos.getZ() + rbox[2] && em.z() <= pos.getZ() + rbox[5],
                    "nozzle particle in rotated box for " + dir);
            }

            // Issue #1421: MBAP v4 state_filter pre-resolved once per block, rotated with HORIZONTAL_FACING,
            // unknown prop/value matches 0 states and warns once, and cache clears on reset / epoch bump.
            Mc264BlockLifecycle.clearAnimParticleFilterCache();
            long stoveHash = Xxh64.hash("ends_delight:end_stove");
            rt.mergeExtBlockDefs(new McntExtDir.Parsed(
                empty.entries(), empty.gameEvents(), empty.spawnEggs(), empty.projExtras(),
                empty.itemExt2(), empty.itemAttrMods(), empty.skulls(), empty.smithingTemplates(),
                empty.blockTints(),
                new McntExtDir.BlockAnimParticleDef[] {
                    new McntExtDir.BlockAnimParticleDef(stoveHash, pFlame, 1.0f, 0, "", 8f, 4f, -0.5f, 8f, 4f, -0.5f, "lit=true"),
                    new McntExtDir.BlockAnimParticleDef(stoveHash, pSmoke, 1.0f, 0, "", 8f, 8f, 8f, 8f, 8f, 8f, "lit=true,facing=east"),
                    new McntExtDir.BlockAnimParticleDef(stoveHash, pFlame, 1.0f, 0, "", 8f, 8f, 8f, 8f, 8f, 8f, "bogus=true"),
                    new McntExtDir.BlockAnimParticleDef(stoveHash, pSmoke, 1.0f, 0, "", 8f, 8f, 8f, 8f, 8f, 8f, "lit=maybe")
                },
                empty.blockTintProcs(), empty.spawnPlacements(), empty.zombies(), empty.blockExt2(),
                empty.poiTypes(), empty.villagerProfs(), empty.potions(), empty.entityExts(),
                empty.vanillaBlockLights(), empty.blockOpenSounds(), empty.blockCloneItems(), empty.beaconEffects(), empty.blockModels(), empty.stackClicks(), empty.toolChanges(), empty.raiders(), empty.villagerThreats(), empty.itemUses(), empty.itemBreaks(), empty.itemModels(), empty.blockComparatorProps(), empty.entitySounds(), empty.entityAdds(), empty.trimMaterialIcons(), empty.blockSignalProps(), empty.plantSupports(), empty.intComponents(), empty.itemIntCompDefaults(), empty.blockShapeAliases(), empty.blockHeldOutlines()));

            BlockState furnaceBase = net.minecraft.world.level.block.Blocks.FURNACE.defaultBlockState();
            for (Direction dir : horiz) {
                BlockState unlit = furnaceBase.setValue(BlockStateProperties.HORIZONTAL_FACING, dir)
                    .setValue(BlockStateProperties.LIT, false);
                List<Emitted> offOut = new ArrayList<>();
                Mc264BlockLifecycle.dispatchAnimParticles(rt, stoveHash, unlit, null, pos, cr,
                    (o, x, y, z) -> offOut.add(new Emitted(o, x, y, z)));
                checkEq(0, offOut.size(), "i1421: unlit stove emits 0 for " + dir);

                BlockState lit = unlit.setValue(BlockStateProperties.LIT, true);
                List<Emitted> onOut = new ArrayList<>();
                Mc264BlockLifecycle.dispatchAnimParticles(rt, stoveHash, lit, null, pos, cr,
                    (o, x, y, z) -> onOut.add(new Emitted(o, x, y, z)));
                int want = dir == Direction.EAST ? 2 : 1;
                checkEq(want, onOut.size(), "i1421: lit stove count for " + dir);
                check(onOut.get(0).opts() == ParticleTypes.FLAME, "i1421: lit stove flame " + dir);
                if (dir == Direction.NORTH) {
                    checkNear(pos.getZ() - 0.5 / 16.0, onOut.get(0).z(), 1e-6, "i1421: north front z");
                } else if (dir == Direction.SOUTH) {
                    checkNear(pos.getZ() + 1.0 + 0.5 / 16.0, onOut.get(0).z(), 1e-6, "i1421: south front z");
                } else if (dir == Direction.EAST) {
                    checkNear(pos.getX() + 1.0 + 0.5 / 16.0, onOut.get(0).x(), 1e-6, "i1421: east front x");
                    check(onOut.get(1).opts() == ParticleTypes.SMOKE, "i1421: east lit smoke");
                }
            }
            checkEq(1, Mc264BlockLifecycle.animFilterCacheBlockCount(), "i1421: 1 block cached");

            // Issue #1885: MBAP v5 tinted + scaled dust and entity_effect in dispatchAnimParticles.
            long rtHash = Xxh64.hash("ct:redstone_torch");
            long pDust = Xxh64.hash("minecraft:dust");
            long pEff = Xxh64.hash("minecraft:entity_effect");
            rt.mergeExtBlockDefs(new McntExtDir.Parsed(
                empty.entries(), empty.gameEvents(), empty.spawnEggs(), empty.projExtras(),
                empty.itemExt2(), empty.itemAttrMods(), empty.skulls(), empty.smithingTemplates(),
                empty.blockTints(),
                new McntExtDir.BlockAnimParticleDef[] {
                    new McntExtDir.BlockAnimParticleDef(rtHash, pDust, 1.0f, McntExtDir.BLOCK_ANIM_PARTICLE_HAS_TINT,
                        "", 8f, 4f, 8f, 8f, 4f, 8f, "", 0xFF00_00FF, 1.5f),
                    new McntExtDir.BlockAnimParticleDef(rtHash, pEff, 1.0f, McntExtDir.BLOCK_ANIM_PARTICLE_HAS_TINT,
                        "", 8f, 4f, 8f, 8f, 4f, 8f, "", 0x00FF_0080, 1.0f)
                },
                empty.blockTintProcs(), empty.spawnPlacements(), empty.zombies(), empty.blockExt2(),
                empty.poiTypes(), empty.villagerProfs(), empty.potions(), empty.entityExts(),
                empty.vanillaBlockLights(), empty.blockOpenSounds(), empty.blockCloneItems(), empty.beaconEffects(), empty.blockModels(), empty.stackClicks(), empty.toolChanges(), empty.raiders(), empty.villagerThreats(), empty.itemUses(), empty.itemBreaks(), empty.itemModels(), empty.blockComparatorProps(), empty.entitySounds(), empty.entityAdds(), empty.trimMaterialIcons(), empty.blockSignalProps(), empty.plantSupports(), empty.intComponents(), empty.itemIntCompDefaults(), empty.blockShapeAliases(), empty.blockHeldOutlines()));
            List<Emitted> tintOut = new ArrayList<>();
            Mc264BlockLifecycle.dispatchAnimParticles(rt, rtHash, furnaceBase, null, pos, cr,
                (o, x, y, z) -> tintOut.add(new Emitted(o, x, y, z)));
            checkEq(2, tintOut.size(), "i1885: emitted 2 tinted particles");
            check(tintOut.get(0).opts() instanceof net.minecraft.core.particles.DustParticleOptions, "i1885: dust opts");
            net.minecraft.core.particles.DustParticleOptions dpo =
                (net.minecraft.core.particles.DustParticleOptions) tintOut.get(0).opts();
            checkNear(1.0, dpo.getColor().x(), 1e-4, "i1885: dust red");
            checkNear(0.0, dpo.getColor().y(), 1e-4, "i1885: dust green");
            checkNear(0.0, dpo.getColor().z(), 1e-4, "i1885: dust blue");
            checkNear(1.5, dpo.getScale(), 1e-4, "i1885: dust scale 1.5");
            check(tintOut.get(1).opts() instanceof net.minecraft.core.particles.ColorParticleOption, "i1885: entity_effect opts");
            net.minecraft.core.particles.ColorParticleOption cpo =
                (net.minecraft.core.particles.ColorParticleOption) tintOut.get(1).opts();
            checkNear(0.0, cpo.getRed(), 1e-3, "i1885: eff r");
            checkNear(1.0, cpo.getGreen(), 1e-3, "i1885: eff g");
            checkNear(0x80 / 255.0, cpo.getAlpha(), 2e-3, "i1885: eff a");
            Mc264BlockLifecycle.reset();
            checkEq(0, Mc264BlockLifecycle.animFilterCacheBlockCount(), "i1421: reset clears filter cache");
        } finally {
            Mc264BlockLifecycle.clearAnimParticleFilterCache();
            rt.shutdown();
            try { java.nio.file.Files.deleteIfExists(tmpDir); } catch (java.io.IOException ignored) {}
        }
    }

    public static void main(String[] args) {
        testConstants();
        testMbapParse();
        testVirtualRedstone();
        testFlagOverridesAndMbs1();
        testBootstrappedParticlesAndRegistry();
        System.out.println("[Mc264PillarRPr1Test] PASS (" + checks + " checks)");
    }
}