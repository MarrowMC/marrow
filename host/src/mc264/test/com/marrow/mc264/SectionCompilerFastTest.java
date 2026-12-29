package com.marrow.mc264;

import com.marrow.hostcore.Mc264TerrainHooks.MetaHolder;
import com.marrow.hostcore.Mc264TerrainHooks.RegionAccess;
import com.marrow.hostcore.Mc264TerrainHooks.SectionCopyAccess;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.WaterFluid;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Focused unit and vanilla-parity tests for fast {@code SectionCompiler.compile} helpers in
 * {@link RenderpearlTerrainAccel}:
 * <ol>
 *   <li>Pure slim-18-JAR-safe checks: {@code unpackBits4} / {@code unpackBitsGeneral} (1..8 bits),
 *       {@code classifyQuadShape} across all 6 faces, {@code FastLightCache.anchorForSection}
 *       origin/getter invalidation, {@code tryPrepareQuadAoFast} anchor/getter mismatch fallback,
 *       {@code tryCompileSectionFast} gating and {@code RenderSectionRegion} subclass fallback,
 *       and {@code quadShapeCache} reset on {@code BlockStateModelSet} / level reload.</li>
 *   <li>Full-runtime checks (when full MC 26.4.1 runtime CP is present): {@code RegionBlockCache}
 *       lifecycle ({@code MODE_UNIFORM}, {@code MODE_PALETTE}, {@code MODE_FALLBACK}, negative
 *       coordinates, {@code [-2..17]} border fetch, malformed {@code pid >= pSize} fallback,
 *       {@code detach()}), bit-exact {@code tryPrepareQuadAoFast} parity against vanilla
 *       {@link BlockModelLighter#prepareQuadAmbientOcclusion}, and bit-exact
 *       {@code tesselateFluidFast} parity against vanilla {@link FluidRenderer#tesselate}.</li>
 * </ol>
 */
public final class SectionCompilerFastTest {
    private static int checks;

    private SectionCompilerFastTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static boolean hasRuntimeClasspath() {
        ClassLoader cl = SectionCompilerFastTest.class.getClassLoader();
        return cl != null
            && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("io/netty/handler/codec/ByteToMessageDecoder.class") != null;
    }

    // -------------------------------------------------------------------------
    // Part A: Pure slim-18-JAR-safe checks (no Bootstrap / SLF4J / LWJGL)
    // -------------------------------------------------------------------------

    private static void testBitUnpacking() {
        Random rng = new Random(0x5EED2641L);
        byte[] dst = new byte[4096];
        for (int bits = 1; bits <= 8; bits++) {
            int maxVal = (1 << bits) - 1;
            int valuesPerLong = 64 / bits;
            int words = (4096 + valuesPerLong - 1) / valuesPerLong;
            long[] raw = new long[words];
            int[] expected = new int[4096];
            for (int i = 0; i < 4096; i++) {
                int v = (i == 0) ? 0 : (i == 4095) ? maxVal : rng.nextInt(maxVal + 1);
                expected[i] = v;
                int wordIdx = i / valuesPerLong;
                int bitOff = (i - wordIdx * valuesPerLong) * bits;
                raw[wordIdx] |= ((long) v) << bitOff;
            }
            Arrays.fill(dst, (byte) -1);
            if (bits == 4) {
                RenderpearlTerrainAccel.RegionBlockCache.unpackBits4(raw, dst);
            } else {
                RenderpearlTerrainAccel.RegionBlockCache.unpackBitsGeneral(raw, bits, valuesPerLong, dst);
            }
            for (int i = 0; i < 4096; i++) {
                int got = dst[i] & 0xFF;
                check(got == expected[i],
                    "bits=" + bits + " idx=" + i + " expected=" + expected[i] + " got=" + got);
            }
        }
        // #3742: exhaustive single-lane SWAR check for allPaletteIdsBelow across pSize 1..255,
        // byte value 0..255, and all 8 lanes (with adjacent lanes at pSize - 1 to catch carries),
        // plus boundary indices 0, 7, 8, 2048, 4095 and pSize <= 0 / >= 256.
        byte[] buf = new byte[4096];
        check(!RenderpearlTerrainAccel.RegionBlockCache.allPaletteIdsBelow(buf, 0), "i3742: pSize=0 rejected");
        Arrays.fill(buf, (byte) 0xFF);
        check(RenderpearlTerrainAccel.RegionBlockCache.allPaletteIdsBelow(buf, 256), "i3742: pSize=256 accepted");
        int[] probePositions = { 0, 7, 8, 2048, 4095 };
        for (int pSize = 1; pSize <= 255; pSize++) {
            byte maxOk = (byte) (pSize - 1);
            Arrays.fill(buf, maxOk);
            check(RenderpearlTerrainAccel.RegionBlockCache.allPaletteIdsBelow(buf, pSize),
                "i3742: all maxOk pSize=" + pSize);
            for (int lane = 0; lane < 8; lane++) {
                int idx = 16 + lane;
                for (int v = 0; v <= 255; v++) {
                    buf[idx] = (byte) v;
                    boolean want = v < pSize;
                    boolean got = RenderpearlTerrainAccel.RegionBlockCache.allPaletteIdsBelow(buf, pSize);
                    if (got != want) {
                        check(false, "i3742: pSize=" + pSize + " lane=" + lane + " v=" + v + " got=" + got);
                    }
                }
                buf[idx] = maxOk;
            }
            for (int pos : probePositions) {
                buf[pos] = (byte) pSize;
                check(!RenderpearlTerrainAccel.RegionBlockCache.allPaletteIdsBelow(buf, pSize),
                    "i3742: reject pSize=" + pSize + " at pos=" + pos);
                buf[pos] = maxOk;
            }
        }
    }

    private static BakedQuad makeDummyQuad() {
        Vector3f z = new Vector3f(0.0f, 0.0f, 0.0f);
        return new BakedQuad(z, z, z, z, 0L, 0L, 0L, 0L, null, null);
    }

    private static BakedQuad makeAxisQuad(Direction dir, float plane, float uMin, float uMax, float vMin, float vMax) {
        return makeAxisQuad(dir, plane, plane, uMin, uMax, vMin, vMax);
    }

    private static BakedQuad makeAxisQuad(
        Direction dir, float plane0, float plane1, float uMin, float uMax, float vMin, float vMax
    ) {
        Vector3f p0, p1, p2, p3;
        switch (dir) {
            case DOWN -> {
                p0 = new Vector3f(uMin, plane0, vMin);
                p1 = new Vector3f(uMax, plane0, vMin);
                p2 = new Vector3f(uMax, plane1, vMax);
                p3 = new Vector3f(uMin, plane1, vMax);
            }
            case UP -> {
                p0 = new Vector3f(uMin, plane0, vMin);
                p1 = new Vector3f(uMin, plane1, vMax);
                p2 = new Vector3f(uMax, plane1, vMax);
                p3 = new Vector3f(uMax, plane0, vMin);
            }
            case NORTH -> {
                p0 = new Vector3f(uMax, vMax, plane0);
                p1 = new Vector3f(uMax, vMin, plane1);
                p2 = new Vector3f(uMin, vMin, plane1);
                p3 = new Vector3f(uMin, vMax, plane0);
            }
            case SOUTH -> {
                p0 = new Vector3f(uMin, vMax, plane0);
                p1 = new Vector3f(uMin, vMin, plane1);
                p2 = new Vector3f(uMax, vMin, plane1);
                p3 = new Vector3f(uMax, vMax, plane0);
            }
            case WEST -> {
                p0 = new Vector3f(plane0, vMax, uMin);
                p1 = new Vector3f(plane1, vMin, uMin);
                p2 = new Vector3f(plane1, vMin, uMax);
                p3 = new Vector3f(plane0, vMax, uMax);
            }
            case EAST -> {
                p0 = new Vector3f(plane0, vMax, uMax);
                p1 = new Vector3f(plane1, vMin, uMax);
                p2 = new Vector3f(plane1, vMin, uMin);
                p3 = new Vector3f(plane0, vMax, uMin);
            }
            default -> throw new AssertionError(dir);
        }
        return new BakedQuad(p0, p1, p2, p3, 0L, 0L, 0L, 0L, dir,
            new BakedQuad.MaterialInfo(null, ChunkSectionLayer.SOLID, null, null, null, -1, null, 0));
    }

    private static void testClassifyQuadShape() {
        for (Direction dir : Direction.values()) {
            boolean positive = dir == Direction.UP || dir == Direction.SOUTH || dir == Direction.EAST;
            float outer = positive ? 1.0f : 0.0f;
            float inset = 0.5f;

            // Full boundary face: non-partial and always cubic.
            BakedQuad fullOuter = makeAxisQuad(dir, outer, 0.0f, 1.0f, 0.0f, 1.0f);
            int fOuter = RenderpearlTerrainAccel.classifyQuadShape(fullOuter);
            check((fOuter & 1) == 0, dir + " full outer must not be partial");
            check((fOuter & 2) != 0, dir + " full outer must be QUAD_FLAG_CUBIC_ALWAYS");

            // Full planar inset face (plane=0.5): non-partial, needs full collision shape for faceCubic.
            BakedQuad fullInset = makeAxisQuad(dir, inset, 0.0f, 1.0f, 0.0f, 1.0f);
            int fInset = RenderpearlTerrainAccel.classifyQuadShape(fullInset);
            check((fInset & 1) == 0, dir + " full inset must not be partial");
            check((fInset & 2) == 0 && (fInset & 4) != 0, dir + " full inset must require collision check");

            // Non-planar (tilted) full-span face: non-partial and never cubic.
            BakedQuad tilted = makeAxisQuad(dir, 0.25f, 0.75f, 0.0f, 1.0f, 0.0f, 1.0f);
            int fTilted = RenderpearlTerrainAccel.classifyQuadShape(tilted);
            check((fTilted & 1) == 0, dir + " tilted full-span must not be partial");
            check((fTilted & 2) == 0 && (fTilted & 4) == 0, dir + " tilted face must not be cubic");

            // Partial face (slab half-face): must set QUAD_FLAG_PARTIAL.
            BakedQuad partial = makeAxisQuad(dir, outer, 0.0f, 0.5f, 0.0f, 1.0f);
            int fPartial = RenderpearlTerrainAccel.classifyQuadShape(partial);
            check((fPartial & 1) != 0, dir + " half-face must be partial");
        }
    }

    private static void testFastLightCacheAnchoringAndAoMismatch() {
        RenderpearlTerrainAccel.FastLightCache flc = new RenderpearlTerrainAccel.FastLightCache();
        Object getterA = new Object();
        Object getterB = new Object();
        flc.enabled = true;
        flc.anchorForSection(getterA, 14, 62, -18);
        short s0 = flc.stamp;
        flc.colorStamp[0] = s0;
        flc.colorVal[0] = 0x00F000F0;

        // Re-anchoring same getter at same origin keeps stamps intact.
        flc.anchorForSection(getterA, 14, 62, -18);
        check(flc.stamp == s0 && flc.colorStamp[0] == s0, "same getter + origin keeps stamp");

        // Re-anchoring same getter at DIFFERENT origin must reset stamps.
        flc.anchorForSection(getterA, 30, 62, -18);
        check(flc.stamp != s0 && flc.colorStamp[0] != flc.stamp, "different origin must reset stamp");
        short s1 = flc.stamp;
        flc.colorStamp[0] = s1;

        // Re-anchoring different getter at same origin must also reset stamps.
        flc.anchorForSection(getterB, 30, 62, -18);
        check(flc.stamp != s1 && flc.colorStamp[0] != flc.stamp, "different getter must reset stamp");

        // tryPrepareQuadAoFast must reject anchor origin mismatch, getter mismatch, and disabled cache.
        boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            RenderpearlTerrainAccel.RegionBlockCache rbc = new RenderpearlTerrainAccel.RegionBlockCache();
            rbc.baseX = 14;
            rbc.baseY = 62;
            rbc.baseZ = -18;
            StubRegionGetter rg = new StubRegionGetter(rbc);
            StubMetaHolder mh = new StubMetaHolder(flc);
            BakedQuad q = makeDummyQuad();
            QuadInstance qi = new QuadInstance();

            // Wrong getter -> false (checked before pos is dereferenced)
            flc.anchorForSection(getterB, 14, 62, -18);
            check(!RenderpearlTerrainAccel.tryPrepareQuadAoFast(mh, rg, null, null, q, qi),
                "tryPrepareQuadAoFast rejects getter mismatch");

            // Same getter, wrong origin -> false
            flc.anchorForSection(rg, 30, 62, -18);
            check(!RenderpearlTerrainAccel.tryPrepareQuadAoFast(mh, rg, null, null, q, qi),
                "tryPrepareQuadAoFast rejects baseX mismatch");

            // Disabled cache -> false
            flc.anchorForSection(rg, 14, 62, -18);
            flc.enabled = false;
            check(!RenderpearlTerrainAccel.tryPrepareQuadAoFast(mh, rg, null, null, q, qi),
                "tryPrepareQuadAoFast rejects disabled cache");

            // Unanchored cache -> false
            flc.enabled = true;
            flc.anchored = false;
            check(!RenderpearlTerrainAccel.tryPrepareQuadAoFast(mh, rg, null, null, q, qi),
                "tryPrepareQuadAoFast rejects unanchored cache");

            // Stamp rollover at 0xFFFF must clear aoPacked, colorStamp, and shadeStamp and wrap to 1.
            flc.anchorForSection(rg, 14, 62, -18);
            flc.stamp = (short) 0xFFFF;
            flc.colorStamp[42] = (short) 1;
            flc.aoPacked[42] = 1L | RenderpearlTerrainAccel.FastLightCache.AO_FLAG_HAS_SAMPLE;
            flc.reset();
            check(flc.stamp == (short) 1, "stamp wraps from 0xFFFF to 1");
            check(flc.colorStamp[42] == 0 && flc.aoPacked[42] == 0L,
                "stamp rollover clears aoPacked and colorStamp");
            check(!flc.hasRetainedLightRefs(), "reset retains no light refs");
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
        }
    }

    private static <T> T allocateWithoutCtor(Class<T> type) throws Exception {
        Class<?> uc = Class.forName("sun.misc.Unsafe");
        java.lang.reflect.Field f = uc.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        return type.cast(uc.getMethod("allocateInstance", Class.class).invoke(unsafe, type));
    }

    private static final class SubclassRenderSectionRegion extends RenderSectionRegion implements RegionAccess {
        SubclassRenderSectionRegion() {
            super(null, 0, 0, 0, new SectionCopy[27]);
        }

        @Override public int marrow$minSectionX() { return -1; }
        @Override public int marrow$minSectionY() { return -1; }
        @Override public int marrow$minSectionZ() { return -1; }
        @Override public Object[] marrow$sections() { return new Object[27]; }
        @Override public Object marrow$getRegionCache() { return null; }
        @Override public void marrow$setRegionCache(Object cache) {}
    }

    private static void testTryCompileSectionFastGatingPure() throws Exception {
        boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            net.minecraft.client.renderer.SectionBufferBuilderPack dummyPack =
                allocateWithoutCtor(net.minecraft.client.renderer.SectionBufferBuilderPack.class);

            // Bare Marrow: terrainRebuildEnabled == false -> null.
            RenderpearlTerrainAccel.terrainRebuildEnabled = false;
            check(RenderpearlTerrainAccel.tryCompileSectionFast(
                true, false, null, null, null, null, null, null, dummyPack
            ) == null, "bare Marrow returns null");

            // Enabled, null guards -> null.
            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            check(RenderpearlTerrainAccel.tryCompileSectionFast(
                true, false, null, null, null, null, null, null, dummyPack
            ) == null, "null sectionPos returns null");
            check(RenderpearlTerrainAccel.tryCompileSectionFast(
                true, false, null, null, null, null, null, null, null
            ) == null, "null pack returns null");
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
        }
    }

    private static void testRenderSectionRegionSubclassFallback() throws Exception {
        boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            net.minecraft.client.renderer.SectionBufferBuilderPack dummyPack =
                allocateWithoutCtor(net.minecraft.client.renderer.SectionBufferBuilderPack.class);
            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            // Subclass of RenderSectionRegion implementing RegionAccess must STILL fail exact-class guard.
            RenderSectionRegion sub = allocateWithoutCtor(SubclassRenderSectionRegion.class);
            check(sub.getClass() != RenderSectionRegion.class && sub instanceof RegionAccess,
                "subclass has distinct runtime class and implements RegionAccess");
            check(RenderpearlTerrainAccel.tryCompileSectionFast(
                true, false, null, null, null, SectionPos.of(0, 0, 0), sub, null, dummyPack
            ) == null, "RenderSectionRegion subclass falls back to vanilla");
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
        }
    }

    private static void testQuadShapeCacheResetOnModelSetChange() {
        RenderpearlTerrainAccel.CompileContext ctx = new RenderpearlTerrainAccel.CompileContext();
        BlockStateModelSet setA = new BlockStateModelSet(Map.of(), null);
        BlockStateModelSet setB = new BlockStateModelSet(Map.of(), null);

        BakedQuad q1 = makeDummyQuad();
        BakedQuad q2 = makeDummyQuad();
        ctx.quadShapeCache.put(q1, 2);
        ctx.quadShapeCache.put(q2, 2);
        check(ctx.quadShapeCache.size() == 2, "quadShapeCache populated");

        // Bind setA, verify entries remain while modelSet is unchanged.
        ctx.cachedModelSetRef = new java.lang.ref.WeakReference<>(setA);
        ctx.cachedCutoutLeaves = false;
        check(ctx.quadShapeCache.size() == 2, "quadShapeCache retains entries while modelSet unchanged");

        // Switch to setB: getModelEntry checks prevSet != modelSet and clears quadShapeCache first.
        boolean threwNullState = false;
        try {
            ctx.getModelEntry(setB, false, null);
        } catch (NullPointerException expected) {
            threwNullState = true;
        }
        check(threwNullState, "null state hits model lookup after modelSet check");
        check(ctx.quadShapeCache.isEmpty(), "quadShapeCache cleared when BlockStateModelSet changes");

        // Also verify clearModelCaches() clears all caches cleanly.
        ctx.quadShapeCache.put(q1, 2);
        check(ctx.quadShapeCache.size() == 1, "quadShapeCache repopulated");
        ctx.clearModelCaches();
        check(ctx.quadShapeCache.isEmpty() && ctx.modelCache.isEmpty()
            && ctx.cachedModelSetRef == null && ctx.cachedFluidModelSetRef == null
            && ctx.cachedModelRendererRef == null && ctx.cachedFluidRendererRef == null,
            "clearModelCaches clears all model/renderer references");
    }

    private static final class StubMetaSectionBufferBuilder extends SectionBufferBuilder implements MetaHolder {
        private Object meta;

        StubMetaSectionBufferBuilder(ChunkSectionLayer layer) {
            super(null, PrimitiveTopology.QUADS, layer);
        }

        @Override public Object marrow$getMeta() { return meta; }
        @Override public void marrow$setMeta(Object meta) { this.meta = meta; }
    }

    private static int registerWithVanillaFallback(
        SectionBufferBuilder sbb,
        BakedQuad quad,
        ArrayList<BakedQuad> bakedQuads,
        ChunkSectionLayer layer,
        Object2IntOpenHashMap<BakedQuad> vanillaCache
    ) {
        int idx = RenderpearlTerrainAccel.tryGetOrRegisterBakedQuad(sbb, quad, bakedQuads, layer, vanillaCache);
        if (idx >= 0) {
            return idx;
        }
        int next = bakedQuads.size();
        int existing = vanillaCache.putIfAbsent(quad, next);
        if (existing != -1) {
            return existing;
        }
        bakedQuads.add(quad);
        return next;
    }

    private static void testFluidQuadCachePureAndOverflow() {
        RenderpearlTerrainAccel.FluidQuadCache fqc = new RenderpearlTerrainAccel.FluidQuadCache();
        long uv0 = UVPair.pack(0.0f, 0.0f);
        long uv1 = UVPair.pack(0.0f, 0.25f);
        long uv2 = UVPair.pack(0.25f, 0.25f);
        long uv3 = UVPair.pack(0.25f, 0.0f);

        // Exact float-bit distinction (+0.0f vs -0.0f, 1-ULP difference, 1-bit UV difference) & identity reuse.
        BakedQuad posZero = fqc.getOrCreate(0.0f, 0.5f, 0.0f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f, 1.0f, 1.0f, 0.5f, 0.0f,
            uv0, uv1, uv2, uv3, null);
        BakedQuad posZeroHit = fqc.getOrCreate(0.0f, 0.5f, 0.0f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f, 1.0f, 1.0f, 0.5f, 0.0f,
            uv0, uv1, uv2, uv3, null);
        check(posZero != null && posZero == posZeroHit && posZero.materialInfo() == null,
            "identical key returns exact canonical BakedQuad instance");
        BakedQuad negZero = fqc.getOrCreate(-0.0f, 0.5f, 0.0f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f, 1.0f, 1.0f, 0.5f, 0.0f,
            uv0, uv1, uv2, uv3, null);
        check(negZero != null && posZero != negZero && !posZero.equals(negZero), "+0.0f and -0.0f do not collide");
        BakedQuad ulpDiff = fqc.getOrCreate(0.0f, Math.nextUp(0.5f), 0.0f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f, 1.0f, 1.0f, 0.5f, 0.0f,
            uv0, uv1, uv2, uv3, null);
        check(ulpDiff != null && ulpDiff != posZero && !ulpDiff.equals(posZero), "1-ULP vertex difference does not collide");
        BakedQuad uvDiff = fqc.getOrCreate(0.0f, 0.5f, 0.0f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f, 1.0f, 1.0f, 0.5f, 0.0f,
            uv0 ^ 1L, uv1, uv2, uv3, null);
        check(uvDiff != null && uvDiff != posZero && !uvDiff.equals(posZero), "1-bit UV difference does not collide");

        // getOrCreateBack shares immutable Vector3f instances with fwd and caches canonically.
        BakedQuad back0 = fqc.getOrCreateBack(posZero, uv0, uv3, uv2, uv1, null);
        BakedQuad back1 = fqc.getOrCreateBack(posZero, uv0, uv3, uv2, uv1, null);
        check(back0 != null && back0 == back1 && back0.position0() == posZero.position0()
            && back0.position1() == posZero.position3(),
            "getOrCreateBack caches canonically and shares corner Vector3f instances");

        // Bounded overflow: fill to MAX_ENTRIES, verify existing entries still hit and new entry returns null.
        fqc.clear();
        check(fqc.size == 0, "clear resets size to 0");
        BakedQuad firstEntry = null;
        for (int i = 0; i < RenderpearlTerrainAccel.FluidQuadCache.MAX_ENTRIES; i++) {
            float y = 0.0001f * (i + 1);
            BakedQuad q = fqc.getOrCreate(0.0f, y, 0.0f, 0.0f, y, 1.0f, 1.0f, y, 1.0f, 1.0f, y, 0.0f,
                uv0, uv1, uv2, uv3, null);
            check(q != null, "insert " + i + " succeeds below MAX_ENTRIES");
            if (i == 0) firstEntry = q;
        }
        check(fqc.size == RenderpearlTerrainAccel.FluidQuadCache.MAX_ENTRIES, "size reached MAX_ENTRIES");
        check(fqc.getOrCreate(0.0f, 0.0001f, 0.0f, 0.0f, 0.0001f, 1.0f, 1.0f, 0.0001f, 1.0f, 1.0f, 0.0001f, 0.0f,
            uv0, uv1, uv2, uv3, null) == firstEntry, "existing entry still hits when full");
        check(fqc.getOrCreate(0.0f, 0.9999f, 0.0f, 0.0f, 0.9999f, 1.0f, 1.0f, 0.9999f, 1.0f, 1.0f, 0.9999f, 0.0f,
            uv0, uv1, uv2, uv3, null) == null, "overflow returns null cleanly");

        // Between-section flush triggers above FLUSH_THRESHOLD and restores insert capacity.
        fqc.maybeFlushBetweenSections();
        check(fqc.size == 0, "maybeFlushBetweenSections flushes when size >= FLUSH_THRESHOLD");
        check(fqc.getOrCreate(0.0f, 0.001f, 0.0f, 1.0f, 0.001f, 0.0f, 1.0f, 0.001f, 1.0f, 0.0f, 0.001f, 1.0f,
            uv0, uv3, uv2, uv1, null) != null, "insert works after flush");
    }

    private static void testFluidQuadCacheFlatUpDownDirections() {
        RenderpearlTerrainAccel.FluidQuadCache fqc = new RenderpearlTerrainAccel.FluidQuadCache();
        long uv0 = UVPair.pack(0.0f, 0.0f);
        long uv1 = UVPair.pack(0.0f, 0.25f);
        long uv2 = UVPair.pack(0.25f, 0.25f);
        long uv3 = UVPair.pack(0.25f, 0.0f);

        // Tier 1 flat UP: single-sided then upgraded to double-sided, and MRU slot 0/1 reuse.
        float hWater = 0.8878889f;
        float hLava = 0.7767778f;
        check(fqc.getOrCreateFlatUpPair(hWater, uv0, uv1, uv2, uv3, false), "flat UP single-sided created");
        BakedQuad wFwd0 = fqc.pairFwd;
        check(wFwd0 != null && fqc.pairBack == null && wFwd0.direction() == Direction.UP && wFwd0.materialInfo() == null,
            "flat UP single-sided fields");
        check(fqc.getOrCreateFlatUpPair(hWater, uv0, uv1, uv2, uv3, true), "flat UP upgraded to double-sided");
        BakedQuad wFwd1 = fqc.pairFwd;
        BakedQuad wBack1 = fqc.pairBack;
        check(wFwd1 == wFwd0 && wBack1 != null && wBack1.direction() == Direction.DOWN,
            "flat UP upgrade reuses canonical fwd and creates back");
        check(wBack1.position0() == wFwd0.position0() && wBack1.position1() == wFwd0.position3(),
            "flat UP back shares immutable corner Vector3f instances with fwd");

        // Second flat UP height enters MRU slot 0 while water shifts to MRU slot 1.
        check(fqc.getOrCreateFlatUpPair(hLava, uv0, uv1, uv2, uv3, true), "second flat UP height created");
        BakedQuad lFwd = fqc.pairFwd;
        BakedQuad lBack = fqc.pairBack;
        check(lFwd != wFwd0 && lBack != wBack1, "distinct height produces distinct canonical quads");
        check(fqc.getOrCreateFlatUpPair(hWater, uv0, uv1, uv2, uv3, true), "MRU slot 1 hit for water");
        check(fqc.pairFwd == wFwd0 && fqc.pairBack == wBack1, "MRU slot 1 returns exact canonical instances");

        // Cross-face canonical equality: UP back at y=0.001f and flat DOWN at y=0.001f share the exact same BakedQuad.
        long dUv0 = uv0, dUv1 = uv3, dUv2 = uv2, dUv3 = uv1;
        BakedQuad downQ = fqc.getOrCreateFlatDown(0.001f, dUv0, dUv1, dUv2, dUv3);
        check(downQ != null && downQ.direction() == Direction.DOWN, "flat DOWN created");
        check(fqc.getOrCreateFlatDown(0.001f, dUv0, dUv1, dUv2, dUv3) == downQ, "flat DOWN MRU hit");
        check(fqc.getOrCreateFlatUpPair(0.001f, uv0, uv1, uv2, uv3, true), "flat UP at y=0.001f created");
        check(fqc.pairBack == downQ && fqc.pairBack.equals(downQ),
            "UP backward at y=0.001f shares exact canonical instance with DOWN forward");

        // Direction separation.
        BakedQuad upQ = fqc.getOrCreate(0.0f, 0.5f, 0.0f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f, 1.0f, 1.0f, 0.5f, 0.0f,
            uv0, uv1, uv2, uv3, Direction.UP);
        BakedQuad northQ = fqc.getOrCreate(0.0f, 0.5f, 0.0f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f, 1.0f, 1.0f, 0.5f, 0.0f,
            uv0, uv1, uv2, uv3, Direction.NORTH);
        check(upQ != northQ && !upQ.equals(northQ), "direction difference does not collide");

        // Tier 1 overflow behavior when backing table is full.
        fqc.clear();
        for (int i = 0; i < RenderpearlTerrainAccel.FluidQuadCache.MAX_ENTRIES; i++) {
            float y = 0.0001f * (i + 1);
            fqc.getOrCreate(0.0f, y, 0.0f, 0.0f, y, 1.0f, 1.0f, y, 1.0f, 1.0f, y, 0.0f,
                uv0, uv1, uv2, uv3, Direction.UP);
        }
        check(!fqc.getOrCreateFlatUpPair(0.9999f, uv0, uv1, uv2, uv3, true), "flat UP overflow returns false cleanly");
        check(fqc.getOrCreateFlatDown(0.9999f, dUv0, dUv1, dUv2, dUv3) == null, "flat DOWN overflow returns null cleanly");
    }

    private static void testTryGetOrRegisterFluidQuadDedupAndBackfill() {
        boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
        RenderpearlTerrainAccel.CompileContext ctx = RenderpearlTerrainAccel.compileContextForTest();
        try {
            long uv0 = UVPair.pack(0.0f, 0.0f);
            long uv1 = UVPair.pack(0.0f, 0.25f);
            long uv2 = UVPair.pack(0.25f, 0.25f);
            long uv3 = UVPair.pack(0.25f, 0.0f);
            BakedQuad canonFwd = new BakedQuad(
                new Vector3f(0f, 0.8878889f, 0f), new Vector3f(0f, 0.8878889f, 1f),
                new Vector3f(1f, 0.8878889f, 1f), new Vector3f(1f, 0.8878889f, 0f),
                uv0, uv1, uv2, uv3, null, null
            );
            BakedQuad canonBack = new BakedQuad(
                canonFwd.position0(), canonFwd.position3(), canonFwd.position2(), canonFwd.position1(),
                uv0, uv3, uv2, uv1, null, null
            );
            BakedQuad freshEqualFwd = new BakedQuad(
                new Vector3f(0f, 0.8878889f, 0f), new Vector3f(0f, 0.8878889f, 1f),
                new Vector3f(1f, 0.8878889f, 1f), new Vector3f(1f, 0.8878889f, 0f),
                uv0, uv1, uv2, uv3, null, null
            );
            BakedQuad blockQuad = new BakedQuad(
                new Vector3f(0f, 1f, 0f), new Vector3f(0f, 1f, 1f),
                new Vector3f(1f, 1f, 1f), new Vector3f(1f, 1f, 0f),
                0L, 0L, 0L, 0L, null,
                new BakedQuad.MaterialInfo(null, ChunkSectionLayer.SOLID, null, null, null, -1, null, 0)
            );
            check(canonFwd != freshEqualFwd && canonFwd.equals(freshEqualFwd),
                "freshEqualFwd is distinct object equal by value to canonFwd");

            // 0. Bare Marrow: terrainRebuildEnabled == false must always return -1.
            RenderpearlTerrainAccel.terrainRebuildEnabled = false;
            ctx.canonicalFluidQuad = canonFwd;
            StubMetaSectionBufferBuilder bareSbb = new StubMetaSectionBufferBuilder(ChunkSectionLayer.TRANSLUCENT);
            Object2IntOpenHashMap<BakedQuad> bareVanilla = new Object2IntOpenHashMap<>();
            bareVanilla.defaultReturnValue(-1);
            check(RenderpearlTerrainAccel.tryGetOrRegisterBakedQuad(
                bareSbb, canonFwd, new ArrayList<>(), ChunkSectionLayer.TRANSLUCENT, bareVanilla) == -1,
                "bare Marrow returns -1 even for canonical fluid quad");

            RenderpearlTerrainAccel.terrainRebuildEnabled = true;

            // 1. Pure canonical alternating pair (ocean surface): zero vanillaCache touches, exact MRU hits.
            StubMetaSectionBufferBuilder sbb1 = new StubMetaSectionBufferBuilder(ChunkSectionLayer.TRANSLUCENT);
            ArrayList<BakedQuad> list1 = new ArrayList<>();
            Object2IntOpenHashMap<BakedQuad> van1 = new Object2IntOpenHashMap<>();
            van1.defaultReturnValue(-1);
            for (int i = 0; i < 16; i++) {
                ctx.canonicalFluidQuad = canonFwd;
                check(registerWithVanillaFallback(sbb1, canonFwd, list1, ChunkSectionLayer.TRANSLUCENT, van1) == 0,
                    "pure canonical fwd idx == 0 iter=" + i);
                ctx.canonicalFluidQuad = canonBack;
                check(registerWithVanillaFallback(sbb1, canonBack, list1, ChunkSectionLayer.TRANSLUCENT, van1) == 1,
                    "pure canonical back idx == 1 iter=" + i);
            }
            check(list1.size() == 2
                && (RenderpearlTerrainAccel.DISABLE_FLUID_QUAD_CACHE ? van1.size() == 2 : van1.isEmpty()),
                "pure canonical fluid path deduplicates to 2 entries (vanillaCache empty iff enabled)");
            RenderpearlTerrainAccel.onSectionBufferBuilt(
                null, sbb1, ChunkSectionLayer.TRANSLUCENT, PrimitiveTopology.QUADS, list1);

            // 2. Canonical first, then non-canonical equal: backfills vanillaCache so zero duplicates occur.
            StubMetaSectionBufferBuilder sbb2 = new StubMetaSectionBufferBuilder(ChunkSectionLayer.TRANSLUCENT);
            ArrayList<BakedQuad> list2 = new ArrayList<>();
            Object2IntOpenHashMap<BakedQuad> van2 = new Object2IntOpenHashMap<>();
            van2.defaultReturnValue(-1);
            ctx.canonicalFluidQuad = canonFwd;
            check(registerWithVanillaFallback(sbb2, canonFwd, list2, ChunkSectionLayer.TRANSLUCENT, van2) == 0,
                "ordering2 canonical first idx == 0");
            ctx.canonicalFluidQuad = null;
            check(registerWithVanillaFallback(sbb2, freshEqualFwd, list2, ChunkSectionLayer.TRANSLUCENT, van2) == 0,
                "ordering2 non-canonical equal dedups to idx == 0 via backfill");
            ctx.canonicalFluidQuad = canonFwd;
            check(registerWithVanillaFallback(sbb2, canonFwd, list2, ChunkSectionLayer.TRANSLUCENT, van2) == 0,
                "ordering2 subsequent canonical still dedups to idx == 0");
            check(list2.size() == 1, "ordering2 no duplicate BakedQuad registered");
            RenderpearlTerrainAccel.onSectionBufferBuilt(
                null, sbb2, ChunkSectionLayer.TRANSLUCENT, PrimitiveTopology.QUADS, list2);

            // 3. Non-canonical first, then canonical equal: sees !vanillaCache.isEmpty() and dedups cleanly.
            StubMetaSectionBufferBuilder sbb3 = new StubMetaSectionBufferBuilder(ChunkSectionLayer.TRANSLUCENT);
            ArrayList<BakedQuad> list3 = new ArrayList<>();
            Object2IntOpenHashMap<BakedQuad> van3 = new Object2IntOpenHashMap<>();
            van3.defaultReturnValue(-1);
            ctx.canonicalFluidQuad = null;
            check(registerWithVanillaFallback(sbb3, freshEqualFwd, list3, ChunkSectionLayer.TRANSLUCENT, van3) == 0,
                "ordering3 non-canonical first idx == 0");
            ctx.canonicalFluidQuad = canonFwd;
            check(registerWithVanillaFallback(sbb3, canonFwd, list3, ChunkSectionLayer.TRANSLUCENT, van3) == 0,
                "ordering3 canonical equal dedups to idx == 0");
            check(list3.size() == 1, "ordering3 no duplicate BakedQuad registered");
            RenderpearlTerrainAccel.onSectionBufferBuilt(
                null, sbb3, ChunkSectionLayer.TRANSLUCENT, PrimitiveTopology.QUADS, list3);

            // 4. Block quad, then non-canonical fluid, then canonical equal fluid.
            StubMetaSectionBufferBuilder sbb4 = new StubMetaSectionBufferBuilder(ChunkSectionLayer.TRANSLUCENT);
            ArrayList<BakedQuad> list4 = new ArrayList<>();
            Object2IntOpenHashMap<BakedQuad> van4 = new Object2IntOpenHashMap<>();
            van4.defaultReturnValue(-1);
            ctx.canonicalFluidQuad = null;
            check(registerWithVanillaFallback(sbb4, blockQuad, list4, ChunkSectionLayer.TRANSLUCENT, van4) == 0,
                "ordering4 block quad idx == 0");
            check(registerWithVanillaFallback(sbb4, freshEqualFwd, list4, ChunkSectionLayer.TRANSLUCENT, van4) == 1,
                "ordering4 non-canonical fluid idx == 1");
            ctx.canonicalFluidQuad = canonFwd;
            check(registerWithVanillaFallback(sbb4, canonFwd, list4, ChunkSectionLayer.TRANSLUCENT, van4) == 1,
                "ordering4 canonical equal dedups to idx == 1");
            check(list4.size() == 2, "ordering4 exact 2 unique quads");
            RenderpearlTerrainAccel.onSectionBufferBuilt(
                null, sbb4, ChunkSectionLayer.TRANSLUCENT, PrimitiveTopology.QUADS, list4);

            // 5. Non-canonical fluid, then block quad (creates BuilderState), then canonical equal fluid.
            StubMetaSectionBufferBuilder sbb5 = new StubMetaSectionBufferBuilder(ChunkSectionLayer.TRANSLUCENT);
            ArrayList<BakedQuad> list5 = new ArrayList<>();
            Object2IntOpenHashMap<BakedQuad> van5 = new Object2IntOpenHashMap<>();
            van5.defaultReturnValue(-1);
            ctx.canonicalFluidQuad = null;
            check(registerWithVanillaFallback(sbb5, freshEqualFwd, list5, ChunkSectionLayer.TRANSLUCENT, van5) == 0,
                "ordering5 non-canonical fluid idx == 0");
            check(registerWithVanillaFallback(sbb5, blockQuad, list5, ChunkSectionLayer.TRANSLUCENT, van5) == 1,
                "ordering5 block quad idx == 1");
            ctx.canonicalFluidQuad = canonFwd;
            check(registerWithVanillaFallback(sbb5, canonFwd, list5, ChunkSectionLayer.TRANSLUCENT, van5) == 0,
                "ordering5 canonical equal dedups to idx == 0 even after block quad created BuilderState");
            check(list5.size() == 2, "ordering5 exact 2 unique quads");
            RenderpearlTerrainAccel.onSectionBufferBuilt(
                null, sbb5, ChunkSectionLayer.TRANSLUCENT, PrimitiveTopology.QUADS, list5);

            // 6. Verify pooled BuilderState reset cleanly after release (hasNonCanonicalFluid cleared).
            StubMetaSectionBufferBuilder sbb6 = new StubMetaSectionBufferBuilder(ChunkSectionLayer.TRANSLUCENT);
            ArrayList<BakedQuad> list6 = new ArrayList<>();
            Object2IntOpenHashMap<BakedQuad> van6 = new Object2IntOpenHashMap<>();
            van6.defaultReturnValue(-1);
            ctx.canonicalFluidQuad = canonFwd;
            check(registerWithVanillaFallback(sbb6, canonFwd, list6, ChunkSectionLayer.TRANSLUCENT, van6) == 0,
                "post-release pooled BuilderState accepts canonical fluid cleanly");
            check(RenderpearlTerrainAccel.DISABLE_FLUID_QUAD_CACHE ? van6.size() == 1 : van6.isEmpty(),
                "post-release pooled BuilderState respects fluid_quad_cache state");
            RenderpearlTerrainAccel.onSectionBufferBuilt(
                null, sbb6, ChunkSectionLayer.TRANSLUCENT, PrimitiveTopology.QUADS, list6);
        } finally {
            ctx.canonicalFluidQuad = null;
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
        }
    }

    private static long standaloneVisOracle(boolean[] solid) {
        int solidCount = 0;
        for (boolean b : solid) {
            if (b) {
                solidCount++;
            }
        }
        if (solidCount < 256) {
            return ClientArrivalAccel.ALL_VIS_BITS;
        }
        if (solidCount >= 4096) {
            return 0L;
        }
        boolean[] visited = new boolean[4096];
        int[] q = new int[4096];
        long bits = 0L;
        for (int y0 = 0; y0 < 16; y0++) {
            for (int z0 = 0; z0 < 16; z0++) {
                for (int x0 = 0; x0 < 16; x0++) {
                    if (x0 != 0 && x0 != 15 && y0 != 0 && y0 != 15 && z0 != 0 && z0 != 15) {
                        continue;
                    }
                    int start = (y0 << 8) | (z0 << 4) | x0;
                    if (solid[start] || visited[start]) {
                        continue;
                    }
                    visited[start] = true;
                    int head = 0;
                    int tail = 0;
                    q[tail++] = start;
                    int faceMask = 0;
                    while (head < tail) {
                        int cur = q[head++];
                        int x = cur & 15;
                        int z = (cur >>> 4) & 15;
                        int y = cur >>> 8;
                        if (y == 0) faceMask |= 1 << ClientArrivalAccel.DIR_DOWN;
                        else if (!solid[cur - 256] && !visited[cur - 256]) { visited[cur - 256] = true; q[tail++] = cur - 256; }
                        if (y == 15) faceMask |= 1 << ClientArrivalAccel.DIR_UP;
                        else if (!solid[cur + 256] && !visited[cur + 256]) { visited[cur + 256] = true; q[tail++] = cur + 256; }
                        if (z == 0) faceMask |= 1 << ClientArrivalAccel.DIR_NORTH;
                        else if (!solid[cur - 16] && !visited[cur - 16]) { visited[cur - 16] = true; q[tail++] = cur - 16; }
                        if (z == 15) faceMask |= 1 << ClientArrivalAccel.DIR_SOUTH;
                        else if (!solid[cur + 16] && !visited[cur + 16]) { visited[cur + 16] = true; q[tail++] = cur + 16; }
                        if (x == 0) faceMask |= 1 << ClientArrivalAccel.DIR_WEST;
                        else if (!solid[cur - 1] && !visited[cur - 1]) { visited[cur - 1] = true; q[tail++] = cur - 1; }
                        if (x == 15) faceMask |= 1 << ClientArrivalAccel.DIR_EAST;
                        else if (!solid[cur + 1] && !visited[cur + 1]) { visited[cur + 1] = true; q[tail++] = cur + 1; }
                    }
                    for (int a = 0; a < 6; a++) {
                        if ((faceMask & (1 << a)) == 0) continue;
                        for (int b = 0; b < 6; b++) {
                            if ((faceMask & (1 << b)) != 0) bits |= 1L << (a * 6 + b);
                        }
                    }
                }
            }
        }
        return bits;
    }

    private static void verifyPureVisBits(String label, boolean[] solid, int[] queue) {
        long expected = standaloneVisOracle(solid);
        long[] opaque = new long[64];
        int solidCount = 0;
        for (int i = 0; i < 4096; i++) {
            if (solid[i]) {
                opaque[i >>> 6] |= 1L << i;
                solidCount++;
            }
        }
        long actual = ClientArrivalAccel.computeVisibilityBitsFromOpaque(opaque, solidCount, queue);
        check(actual == expected,
            "pure visBits mismatch for " + label
                + ": expected=0x" + Long.toHexString(expected)
                + " actual=0x" + Long.toHexString(actual));
    }

    private static void testFastVisGraphPure() {
        check(!RenderpearlTerrainAccel.DISABLE_FAST_VISGRAPH || RenderpearlTerrainAccel.isDisabled("fast_visgraph")
            || RenderpearlTerrainAccel.DISABLE_FAST_COMPILE,
            "DISABLE_FAST_VISGRAPH matches ablation state");

        int[] q = new int[4096];
        // Boundary: 255 vs 256 vs 257 on a dividing wall.
        boolean[] wall255 = new boolean[4096];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                if (x != 15 || z != 15) {
                    wall255[(8 << 8) | (z << 4) | x] = true;
                }
            }
        }
        verifyPureVisBits("wall_255", wall255, q);
        boolean[] wall256 = wall255.clone();
        wall256[(8 << 8) | (15 << 4) | 15] = true;
        verifyPureVisBits("wall_256", wall256, q);
        boolean[] wall257 = wall256.clone();
        wall257[(7 << 8) | (0 << 4) | 0] = true;
        verifyPureVisBits("wall_257", wall257, q);

        // 4095 interior air vs 4095 edge air vs 4096 solid.
        boolean[] full = new boolean[4096];
        Arrays.fill(full, true);
        verifyPureVisBits("full_4096", full, q);
        boolean[] holeInterior = full.clone();
        holeInterior[(8 << 8) | (8 << 4) | 8] = false;
        verifyPureVisBits("hole_4095_interior", holeInterior, q);
        boolean[] holeEdge = full.clone();
        holeEdge[(8 << 8) | (8 << 4) | 0] = false;
        verifyPureVisBits("hole_4095_edge", holeEdge, q);
        boolean[] holeCorner = full.clone();
        holeCorner[0] = false;
        verifyPureVisBits("hole_4095_corner", holeCorner, q);

        // 3D checkerboard (every boundary air voxel is an isolated component).
        boolean[] checker3d = new boolean[4096];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    checker3d[(y << 8) | (z << 4) | x] = ((x + y + z) & 1) == 0;
                }
            }
        }
        verifyPureVisBits("checker_3d", checker3d, q);
    }

    private static final class StubMetaHolder implements MetaHolder {
        private Object meta;

        StubMetaHolder(Object meta) {
            this.meta = meta;
        }

        @Override public Object marrow$getMeta() { return meta; }
        @Override public void marrow$setMeta(Object meta) { this.meta = meta; }
    }

    private static final class StubRegionGetter implements BlockAndTintGetter, RegionAccess {
        private Object cache;

        StubRegionGetter(Object cache) {
            this.cache = cache;
        }

        @Override public int marrow$minSectionX() { return 0; }
        @Override public int marrow$minSectionY() { return 0; }
        @Override public int marrow$minSectionZ() { return 0; }
        @Override public Object[] marrow$sections() { return new Object[27]; }
        @Override public Object marrow$getRegionCache() { return cache; }
        @Override public void marrow$setRegionCache(Object cache) { this.cache = cache; }
        @Override public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }
        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) { return -1; }
        @Override public LevelLightEngine getLightEngine() { return null; }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) { return null; }
        @Override public FluidState getFluidState(BlockPos pos) { return null; }
        @Override public int getHeight() { return 384; }
        @Override public int getMinY() { return -64; }
    }

    // -------------------------------------------------------------------------
    // Part B: Full-runtime vanilla-parity checks (requires Bootstrap / SLF4J)
    // -------------------------------------------------------------------------

    private static final class BootstrapRunner {
        private BootstrapRunner() {}

        static void runAll() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            testClassifyQuadShape();
            testFluidQuadCacheFlatUpDownDirections();
            testTryGetOrRegisterFluidQuadDedupAndBackfill();
            testRenderSectionRegionSubclassFallback();
            testQuadShapeCacheResetOnModelSetChange();
            testRegionBlockCacheLifecycle();
            testFastVisGraphVanillaParity();
            testTryPrepareQuadAoFastParity();
            testFusedAoEdgeCasesParity();
            testPublishedLightDataLayerCacheParity();
            testTesselateFluidFastParity();
        }

        private static void assertVisibilitySetMatches(String label, VisibilitySet expected, VisibilitySet actual) {
            Direction[] dirs = Direction.values();
            for (Direction d1 : dirs) {
                for (Direction d2 : dirs) {
                    boolean exp = expected.visibilityBetween(d1, d2);
                    boolean act = actual.visibilityBetween(d1, d2);
                    check(exp == act,
                        label + ": visibilityBetween(" + d1 + ", " + d2 + ") expected=" + exp + " actual=" + act);
                }
            }
            check(expected.toString().equals(actual.toString()), label + ": VisibilitySet.toString() mismatch");
        }

        private static void assertVisGraphParity(
            String label,
            RenderpearlTerrainAccel.CompileContext ctx,
            boolean[] solid,
            int originX, int originY, int originZ
        ) {
            VisGraph vg = new VisGraph();
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            long[] opaque = ctx.visOpaqueBits;
            if (ctx.visOpaqueDirty) {
                Arrays.fill(opaque, 0L);
                ctx.visOpaqueDirty = false;
            }
            int solidCount = 0;
            for (int z = 0; z < 16; z++) {
                int vzOff = z << 4;
                for (int y = 0; y < 16; y++) {
                    int visYZ = (y << 8) | vzOff;
                    for (int x = 0; x < 16; x++) {
                        int visIdx = visYZ | x;
                        if (solid[visIdx]) {
                            cursor.set(originX + x, originY + y, originZ + z);
                            vg.setOpaque(cursor);
                            opaque[visIdx >>> 6] |= 1L << visIdx;
                            solidCount++;
                        }
                    }
                }
            }
            if (solidCount > 0) {
                ctx.visOpaqueDirty = true;
            }
            VisibilitySet expected = vg.resolve();
            VisibilitySet actual = RenderpearlTerrainAccel.resolveVisibilitySetFast(ctx, opaque, solidCount);
            assertVisibilitySetMatches(label, expected, actual);
        }

        private static boolean[] makeHollowBox() {
            boolean[] box = new boolean[4096];
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (x == 0 || x == 15 || y == 0 || y == 15 || z == 0 || z == 15) {
                            box[(y << 8) | (z << 4) | x] = true;
                        }
                    }
                }
            }
            return box;
        }

        private static void testModelCacheOverflowSaturation() {
            // #3797: Once modelCache reaches MODEL_CACHE_MAX (4,096), late hot states are admitted
            // into the bounded 2-way LRU overflow table (512 slots) with 0 repeated lookups, while
            // cutout changes, model-set swaps, and clearModelCaches() invalidate both tiers.
            BlockState[] states = new BlockState[4352];
            int idx = 0;
            for (BlockState st : net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY) {
                states[idx++] = st;
                if (idx == states.length) break;
            }
            check(idx == states.length, "enough bootstrapped BlockStates for saturation test");
            final int[] lookups = { 0 };
            var map = new java.util.IdentityHashMap<BlockState, net.minecraft.client.renderer.block.dispatch.BlockStateModel>() {
                private static final long serialVersionUID = 1L;
                @Override public net.minecraft.client.renderer.block.dispatch.BlockStateModel getOrDefault(
                    Object k, net.minecraft.client.renderer.block.dispatch.BlockStateModel def
                ) {
                    lookups[0]++;
                    return super.getOrDefault(k, def);
                }
            };
            var qb = new net.minecraft.client.resources.model.geometry.QuadCollection.Builder();
            var mi = new BakedQuad.MaterialInfo(null, null, null, null, null, -1, null, 0);
            for (Direction d : Direction.values()) {
                qb.addCulledFace(d, new BakedQuad(
                    new org.joml.Vector3f(0, 0, 0), new org.joml.Vector3f(1, 0, 0),
                    new org.joml.Vector3f(1, 1, 0), new org.joml.Vector3f(0, 1, 0),
                    0, 0, 0, 0, d, mi));
            }
            var modelA = new net.minecraft.client.renderer.block.dispatch.SingleVariant(
                new net.minecraft.client.resources.model.SimpleModelWrapper(qb.build(), true, null));
            var modelB = new net.minecraft.client.renderer.block.dispatch.SingleVariant(
                new net.minecraft.client.resources.model.SimpleModelWrapper(qb.build(), true, null));
            for (BlockState s : states) map.put(s, modelA);
            var setA = new BlockStateModelSet(map, modelA);
            var ctx = new RenderpearlTerrainAccel.CompileContext();
            for (int i = 0; i < 4096; i++) ctx.getModelEntry(setA, true, states[i]);
            check(ctx.modelCache.size() == 4096 && ctx.modelOverflowKeys == null,
                "overflow table stays null at 4,096 states");
            for (int i = 4096; i < states.length; i++) ctx.getModelEntry(setA, true, states[i]);
            check(ctx.modelCache.size() == 4096 && ctx.modelOverflowKeys != null
                && ctx.modelOverflowKeys.length == RenderpearlTerrainAccel.CompileContext.MODEL_OVERFLOW_SETS * 2,
                "overflow table stays bounded at 512 slots past 4,096 states");
            var late = ctx.getModelEntry(setA, true, states[4351]);
            var first = ctx.getModelEntry(setA, true, states[0]);
            lookups[0] = 0;
            boolean sameLate = true, sameFirst = true;
            for (int i = 0; i < 64; i++) {
                if (ctx.getModelEntry(setA, true, states[4351]) != late) sameLate = false;
                if (ctx.getModelEntry(setA, true, states[0]) != first) sameFirst = false;
            }
            check(lookups[0] == 0 && sameLate && sameFirst,
                "repeated late and first states hit cache with 0 lookups, got " + lookups[0]);
            // Cutout toggle invalidates overflow tier.
            var afterCutout = ctx.getModelEntry(setA, false, states[4351]);
            check(afterCutout != late && ctx.modelCache.size() == 1, "cutout toggle invalidates overflow entry");
            // Re-saturate and swap modelSet.
            for (int i = 0; i < states.length; i++) ctx.getModelEntry(setA, false, states[i]);
            var setB = new BlockStateModelSet(new java.util.IdentityHashMap<>(), modelB);
            var afterSwap = ctx.getModelEntry(setB, false, states[4351]);
            check(afterSwap.model == modelB, "modelSet swap invalidates overflow entry");
            // clearModelCaches releases overflow arrays.
            ctx.clearModelCaches();
            check(ctx.modelOverflowKeys == null && ctx.modelOverflowVals == null,
                "clearModelCaches releases overflow arrays");
        }

        private static void testFastVisGraphVanillaParity() {
            testModelCacheOverflowSaturation();
            RenderpearlTerrainAccel.CompileContext ctx = new RenderpearlTerrainAccel.CompileContext();
            check(ctx.visOpaqueBits.length == 64 && !ctx.visOpaqueDirty && ctx.visQueue == null,
                "fresh CompileContext vis scratch starts clean with lazy queue");

            // 1. Empty (0 solids): visOpaqueDirty stays false, visQueue stays null.
            assertVisGraphParity("empty_0", ctx, new boolean[4096], 0, 0, 0);
            check(!ctx.visOpaqueDirty && ctx.visQueue == null,
                "0-solid compile keeps visOpaqueDirty=false and visQueue=null");

            // 2. Sparse (< 256 solids): 1, 100, 255 solids (even 255 of 256 on a dividing plane).
            boolean[] oneSolid = new boolean[4096];
            oneSolid[(3 << 8) | (5 << 4) | 7] = true;
            assertVisGraphParity("sparse_1", ctx, oneSolid, 0, 64, 0);
            check(ctx.visOpaqueDirty && ctx.visQueue == null,
                "sparse < 256 marks opaque dirty without allocating BFS queue");

            boolean[] sparse255 = new boolean[4096];
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (x != 15 || z != 15) {
                        sparse255[(8 << 8) | (z << 4) | x] = true;
                    }
                }
            }
            assertVisGraphParity("boundary_255", ctx, sparse255, -32, -64, -16);
            check(ctx.visQueue == null, "255 solids still short-circuits before allocating BFS queue");

            // 3. Exact threshold boundaries: 256 (dividing wall), 257, and 256 scattered (early-exit all-6-faces).
            boolean[] wall256 = sparse255.clone();
            wall256[(8 << 8) | (15 << 4) | 15] = true;
            assertVisGraphParity("boundary_256_wall", ctx, wall256, -32, -64, -16);
            check(ctx.visQueue != null && ctx.visQueue.length == 4096,
                "256 solids triggers BFS and lazily allocates 4096-int queue");

            boolean[] wall257 = wall256.clone();
            wall257[(4 << 8) | (2 << 4) | 9] = true;
            assertVisGraphParity("boundary_257_wall", ctx, wall257, 16, 0, -48);

            boolean[] scattered256 = new boolean[4096];
            for (int i = 0; i < 256; i++) {
                scattered256[(i * 13) & 4095] = true;
            }
            assertVisGraphParity("boundary_256_scattered", ctx, scattered256, 0, 0, 0);

            // 4. Full & near-full boundaries: 4096, 4095 interior air, 4095 single air on each face & corner.
            boolean[] allSolid = new boolean[4096];
            Arrays.fill(allSolid, true);
            assertVisGraphParity("boundary_4096", ctx, allSolid, -16, -16, -16);

            boolean[] airInterior4095 = allSolid.clone();
            airInterior4095[(7 << 8) | (8 << 4) | 9] = false;
            assertVisGraphParity("boundary_4095_interior", ctx, airInterior4095, 0, 0, 0);

            int[][] faceHoles = {
                { 8, 0, 8 }, { 8, 15, 8 }, { 8, 8, 0 }, { 8, 8, 15 }, { 0, 8, 8 }, { 15, 8, 8 },
                { 0, 0, 0 }, { 15, 15, 15 }, { 0, 15, 0 }, { 15, 0, 15 }
            };
            for (int i = 0; i < faceHoles.length; i++) {
                boolean[] g = allSolid.clone();
                g[(faceHoles[i][1] << 8) | (faceHoles[i][2] << 4) | faceHoles[i][0]] = false;
                assertVisGraphParity("boundary_4095_hole_" + i, ctx, g, -48, 32, 16);
            }

            // 5. All 6 individual sealed faces and 5-sealed / 1-open boxes.
            for (int face = 0; face < 6; face++) {
                boolean[] singleFace = new boolean[4096];
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            boolean onFace = switch (face) {
                                case 0 -> y == 0;
                                case 1 -> y == 15;
                                case 2 -> z == 0;
                                case 3 -> z == 15;
                                case 4 -> x == 0;
                                default -> x == 15;
                            };
                            if (onFace) {
                                singleFace[(y << 8) | (z << 4) | x] = true;
                            }
                        }
                    }
                }
                assertVisGraphParity("sealed_face_" + face, ctx, singleFace, 0, 0, 0);
            }

            // 6. Single-voxel pinholes in a sealed hollow box.
            boolean[] hollow = makeHollowBox();
            assertVisGraphParity("hollow_sealed", ctx, hollow, 0, 0, 0);

            boolean[] pinWest = hollow.clone();
            pinWest[(6 << 8) | (9 << 4) | 0] = false;
            assertVisGraphParity("pinhole_west_only", ctx, pinWest, 0, 0, 0);

            boolean[] pinWestEast = pinWest.clone();
            pinWestEast[(10 << 8) | (3 << 4) | 15] = false;
            assertVisGraphParity("pinhole_west_east", ctx, pinWestEast, 0, 0, 0);

            boolean[] pinNorthSouth = hollow.clone();
            pinNorthSouth[(5 << 8) | (0 << 4) | 5] = false;
            pinNorthSouth[(11 << 8) | (15 << 4) | 12] = false;
            assertVisGraphParity("pinhole_north_south", ctx, pinNorthSouth, 0, 0, 0);

            boolean[] pinDownUp = hollow.clone();
            pinDownUp[(0 << 8) | (4 << 4) | 4] = false;
            pinDownUp[(15 << 8) | (12 << 4) | 12] = false;
            assertVisGraphParity("pinhole_down_up", ctx, pinDownUp, 0, 0, 0);

            boolean[] pinCorner = hollow.clone();
            pinCorner[(15 << 8) | (15 << 4) | 15] = false;
            assertVisGraphParity("pinhole_corner_eus", ctx, pinCorner, 0, 0, 0);

            // 7. Cave tunnels: winding 1x1x1 tunnel, disconnected twin tunnels, T-junction.
            boolean[] windingCave = allSolid.clone();
            for (int x = 0; x <= 7; x++) windingCave[(3 << 8) | (4 << 4) | x] = false;
            for (int z = 4; z <= 12; z++) windingCave[(3 << 8) | (z << 4) | 7] = false;
            for (int y = 3; y <= 15; y++) windingCave[(y << 8) | (12 << 4) | 7] = false;
            assertVisGraphParity("cave_winding_west_up", ctx, windingCave, -64, -32, -16);

            boolean[] twinTunnels = allSolid.clone();
            for (int z = 0; z < 16; z++) twinTunnels[(4 << 8) | (z << 4) | 8] = false;   // N <-> S at y=4
            for (int x = 0; x < 16; x++) twinTunnels[(11 << 8) | (8 << 4) | x] = false;  // W <-> E at y=11
            assertVisGraphParity("cave_twin_disconnected", ctx, twinTunnels, 0, 0, 0);

            boolean[] tJunction = allSolid.clone();
            for (int y = 0; y <= 8; y++) tJunction[(y << 8) | (8 << 4) | 8] = false;     // DOWN
            for (int x = 8; x < 16; x++) tJunction[(8 << 8) | (8 << 4) | x] = false;     // EAST
            for (int z = 0; z <= 8; z++) tJunction[(8 << 8) | (z << 4) | 8] = false;     // NORTH
            assertVisGraphParity("cave_t_junction", ctx, tJunction, 0, 0, 0);

            // 8. Checkerboard walls & 3D checkerboard.
            boolean[] checkerWall1 = new boolean[4096];
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (((x + z) & 1) == 0) {
                        checkerWall1[(8 << 8) | (z << 4) | x] = true;
                    }
                }
            }
            assertVisGraphParity("checker_wall_single", ctx, checkerWall1, 0, 0, 0);

            boolean[] checkerWallDouble = new boolean[4096];
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (((x + z) & 1) == 0) {
                        checkerWallDouble[(7 << 8) | (z << 4) | x] = true;
                    } else {
                        checkerWallDouble[(8 << 8) | (z << 4) | x] = true;
                    }
                }
            }
            assertVisGraphParity("checker_wall_double_sealed", ctx, checkerWallDouble, 0, 0, 0);

            boolean[] checker3d = new boolean[4096];
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        checker3d[(y << 8) | (z << 4) | x] = ((x + y + z) & 1) == 0;
                    }
                }
            }
            assertVisGraphParity("checker_3d_2048", ctx, checker3d, 0, 0, 0);

            // 9. Recovery after simulated exception-dirty state + subsequent empty section.
            Arrays.fill(ctx.visOpaqueBits, -1L);
            ctx.visOpaqueDirty = true;
            assertVisGraphParity("post_dirty_recovery_tunnel", ctx, twinTunnels, 0, 0, 0);
            assertVisGraphParity("post_tunnel_empty", ctx, new boolean[4096], 0, 0, 0);

            // 10. Nested compile isolation: outer marks first half, nested runs cross-wall, outer finishes.
            RenderpearlTerrainAccel.CompileContext outer = new RenderpearlTerrainAccel.CompileContext();
            outer.active = true;
            Arrays.fill(outer.visOpaqueBits, 0L);
            int outerSolid = 0;
            for (int i = 0; i < 2048; i++) {
                if (windingCave[i]) {
                    outer.visOpaqueBits[i >>> 6] |= 1L << i;
                    outerSolid++;
                }
            }
            // Nested compile uses a fresh CompileContext (matching tryCompileSectionFast when outer.active).
            RenderpearlTerrainAccel.CompileContext inner = new RenderpearlTerrainAccel.CompileContext();
            assertVisGraphParity("nested_inner_twin", inner, twinTunnels, 0, 0, 0);
            for (int i = 2048; i < 4096; i++) {
                if (windingCave[i]) {
                    outer.visOpaqueBits[i >>> 6] |= 1L << i;
                    outerSolid++;
                }
            }
            outer.visOpaqueDirty = true;
            VisGraph expectedOuterVg = new VisGraph();
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (windingCave[(y << 8) | (z << 4) | x]) {
                            pos.set(x, y, z);
                            expectedOuterVg.setOpaque(pos);
                        }
                    }
                }
            }
            VisibilitySet outerActual = RenderpearlTerrainAccel.resolveVisibilitySetFast(
                outer, outer.visOpaqueBits, outerSolid
            );
            assertVisibilitySetMatches("nested_outer_winding", expectedOuterVg.resolve(), outerActual);

            // 11. Exhaustive applyVisibilityBits check across all 64 face-subset masks + 0L + ALL_VIS_BITS.
            Direction[] dirs = Direction.values();
            for (int faceMask = 0; faceMask < 64; faceMask++) {
                VisibilitySet expSet = new VisibilitySet();
                long visBits = 0L;
                for (int d1 = 0; d1 < 6; d1++) {
                    if ((faceMask & (1 << d1)) == 0) continue;
                    for (int d2 = 0; d2 < 6; d2++) {
                        if ((faceMask & (1 << d2)) != 0) {
                            expSet.set(dirs[d1], dirs[d2], true);
                            visBits |= 1L << (d1 * 6 + d2);
                        }
                    }
                }
                VisibilitySet actSet = new VisibilitySet();
                RenderpearlTerrainAccel.applyVisibilityBits(actSet, visBits);
                assertVisibilitySetMatches("applyVisibilityBits_mask_" + faceMask, expSet, actSet);
            }

            // 12. 240 randomized mixed sections spanning sparse, percolation, and near-solid densities.
            Random rng = new Random(0x2641FA57L);
            int[] densitiesPct = { 5, 10, 20, 40, 60, 68, 72, 75, 80, 88, 95, 98 };
            for (int d : densitiesPct) {
                for (int trial = 0; trial < 20; trial++) {
                    boolean[] grid = new boolean[4096];
                    for (int i = 0; i < 4096; i++) {
                        grid[i] = rng.nextInt(100) < d;
                    }
                    assertVisGraphParity("rand_" + d + "_" + trial, ctx, grid, -16 * trial, 16 * (trial & 3), 16 * d);
                }
            }
        }

        private static final class StubSectionCopy implements SectionCopyAccess {
            private final PalettedContainer<BlockState> section;

            StubSectionCopy(PalettedContainer<BlockState> section) {
                this.section = section;
            }

            @Override public Object marrow$section() { return section; }
            @Override public Object marrow$blockEntities() { return Map.of(); }
        }

        private static void testRegionBlockCacheLifecycle() {
            Strategy<BlockState> strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
            BlockState air = Blocks.AIR.defaultBlockState();
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState water = Blocks.WATER.defaultBlockState();
            BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState();
            BlockState chest = Blocks.CHEST.defaultBlockState();

            RenderpearlTerrainAccel.RegionBlockCache rbc = new RenderpearlTerrainAccel.RegionBlockCache();
            Object[] snap = new Object[2];
            Object[] sections = new Object[27];

            // 1. MODE_UNIFORM: all-air returns false.
            PalettedContainer<BlockState> emptySec = new PalettedContainer<>(air, strategy);
            sections[13] = new StubSectionCopy(emptySec);
            check(!rbc.beginAndUnpackCenter(-32, -64, -16, -3, -5, -2, sections, emptySec, air, snap),
                "uniform air section returns false");

            // 2. MODE_UNIFORM: uniform stone returns true and serves center + negative border coords.
            PalettedContainer<BlockState> borderWest = new PalettedContainer<>(air, strategy);
            borderWest.set(15, 3, 5, water);
            borderWest.set(14, 3, 5, leaves);
            sections[12] = new StubSectionCopy(borderWest); // rx=0, ry=1, rz=1 -> x in [-48..-33]
            PalettedContainer<BlockState> stoneSec = new PalettedContainer<>(stone, strategy);
            sections[13] = new StubSectionCopy(stoneSec);
            check(rbc.beginAndUnpackCenter(-32, -64, -16, -3, -5, -2, sections, stoneSec, stone, snap),
                "uniform stone returns true");
            check(rbc.centerMode == RenderpearlTerrainAccel.RegionBlockCache.MODE_UNIFORM, "MODE_UNIFORM set");
            check(rbc.getOrFetch(-32, -64, -16) == stone, "uniform center read at negative origin");
            check(rbc.getOrFetch(-17, -49, -1) == stone, "uniform center read at max corner");
            check(rbc.getOrFetch(-33, -61, -11) == water, "border -1 X read from neighbor section");
            check(rbc.getOrFetch(-34, -61, -11) == leaves, "border -2 X read from neighbor section");
            check(rbc.getOrFetch(-35, -61, -11) == null, "out of [-2..17] returns null");
            check(rbc.getOrFetch(-16, -61, -11) == air, "null neighbor section returns AIR");

            // 3. MODE_FALLBACK: non-MarrowPalettedContainerAccess PalettedContainer caches in states[].
            PalettedContainer<BlockState> mixedSec = new PalettedContainer<>(air, strategy);
            mixedSec.set(0, 0, 0, stone);
            mixedSec.set(7, 8, 9, water);
            sections[13] = new StubSectionCopy(mixedSec);
            check(rbc.beginAndUnpackCenter(-32, -64, -16, -3, -5, -2, sections, mixedSec, null, snap),
                "fallback mode returns true");
            check(rbc.centerMode == RenderpearlTerrainAccel.RegionBlockCache.MODE_FALLBACK, "MODE_FALLBACK set");
            int idx789 = ((8 + 2) * 20 + (9 + 2)) * 20 + (7 + 2);
            check(rbc.getCenterFallback(7, 8, 9, idx789) == water, "fallback read returns water");
            check(rbc.getCenterFallback(7, 8, 9, idx789) == water, "fallback cached read returns water");

            // 4. MODE_PALETTE via unpackSimplePalette: 4-bit and 5-bit LinearPalette + flags + fluids.
            List<BlockState> palEntries = List.of(air, stone, water, leaves, chest);
            Palette<BlockState> pal4 = LinearPalette.create(4, palEntries);
            SimpleBitStorage sbs4 = new SimpleBitStorage(4, 4096);
            sbs4.set(0, 1); // (0,0,0) = stone
            sbs4.set((2 << 8) | (3 << 4) | 4, 2); // (4,2,3) = water
            sbs4.set((5 << 8) | (6 << 4) | 7, 4); // (7,5,6) = chest
            check(rbc.unpackSimplePalette(pal4, sbs4) == 1, "unpackSimplePalette 4-bit returns 1");
            check(rbc.centerMode == RenderpearlTerrainAccel.RegionBlockCache.MODE_PALETTE, "MODE_PALETTE set");
            check((rbc.palFlags[0] & RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_AIR) != 0, "pal 0 air flag");
            check((rbc.palFlags[1] & RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_SOLID) != 0, "pal 1 solid flag");
            check((rbc.palFlags[2] & RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_FLUID) != 0
                && rbc.palFluid[2] == Fluids.WATER, "pal 2 water flag + fluid");
            check((rbc.palFlags[4] & RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_BE) != 0, "pal 4 BE flag");
            check(rbc.getOrFetch(-32, -64, -16) == stone, "palette center read (0,0,0)");
            check(rbc.getOrFetch(-28, -62, -13) == water, "palette center read (4,2,3)");
            check(rbc.getOrFetch(-25, -59, -10) == chest, "palette center read (7,5,6)");

            // #3971 (full CP): isUniformAirRow on real unpacked palette (including non-zero CAVE_AIR).
            check(!RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(rbc.centerIds, rbc.palFlags, 0),
                "i3971: row with stone at (0,0,0) is not uniform air");
            check(!RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(rbc.centerIds, rbc.palFlags, (2 << 8) | (3 << 4)),
                "i3971: row with water at (4,2,3) is not uniform air");
            check(!RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(rbc.centerIds, rbc.palFlags, (5 << 8) | (6 << 4)),
                "i3971: row with chest at (7,5,6) is not uniform air");
            check(RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(rbc.centerIds, rbc.palFlags, 16),
                "i3971: untouched AIR row is uniform air");
            Palette<BlockState> palCave = LinearPalette.create(4,
                List.of(stone, Blocks.CAVE_AIR.defaultBlockState(), air));
            SimpleBitStorage sbsCave = new SimpleBitStorage(4, 4096);
            for (int x = 0; x < 16; x++) {
                sbsCave.set(16 + x, 1); // row 1: all CAVE_AIR (non-zero pid 1)
                sbsCave.set(32 + x, (x & 1) == 0 ? 1 : 2); // row 2: alternating CAVE_AIR and AIR
            }
            check(rbc.unpackSimplePalette(palCave, sbsCave) == 1, "i3971: unpackSimplePalette cave air");
            check(!RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(rbc.centerIds, rbc.palFlags, 0),
                "i3971: all-stone pid 0 row is not uniform air");
            check(RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(rbc.centerIds, rbc.palFlags, 16),
                "i3971: all-CAVE_AIR pid 1 row is uniform air");
            check(!RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(rbc.centerIds, rbc.palFlags, 32),
                "i3971: mixed CAVE_AIR/AIR row falls through to scalar check");

            // 5. Defensive out-of-range pid >= pSize returns -1 to fall back safely.
            SimpleBitStorage badSbs = new SimpleBitStorage(4, 4096);
            badSbs.set(17, 12); // >= palEntries.size() == 5
            check(rbc.unpackSimplePalette(pal4, badSbs) == -1, "malformed pid >= pSize returns -1");

            // 6. detach() clears all references.
            rbc.detach();
            check(rbc.palSize == 0 && rbc.uniform == null && rbc.fallbackCenter == null, "detach resets fields");
            for (int i = 0; i < 27; i++) {
                check(rbc.containers[i] == null, "detach clears containers[" + i + "]");
            }
            for (int i = 0; i < 8; i++) {
                check(rbc.palTable[i] == null && rbc.palFluid[i] == null && rbc.palModels[i] == null,
                    "detach clears palette tables[" + i + "]");
            }
        }

        private static final class MockWorld implements BlockAndTintGetter, RegionAccess {
            private final Map<BlockPos, BlockState> blocks = new HashMap<>();
            private final Map<BlockPos, Integer> blockLights = new HashMap<>();
            private final Map<BlockPos, Integer> skyLights = new HashMap<>();
            private Object regionCache;

            void set(int x, int y, int z, BlockState state) {
                blocks.put(new BlockPos(x, y, z), state);
            }

            void setLight(int x, int y, int z, int blockLight, int skyLight) {
                BlockPos p = new BlockPos(x, y, z);
                blockLights.put(p, blockLight);
                skyLights.put(p, skyLight);
            }

            void populateCache(RenderpearlTerrainAccel.RegionBlockCache rbc, int ox, int oy, int oz) {
                rbc.originX = ox;
                rbc.originY = oy;
                rbc.originZ = oz;
                rbc.baseX = ox - 2;
                rbc.baseY = oy - 2;
                rbc.baseZ = oz - 2;
                rbc.centerMode = RenderpearlTerrainAccel.RegionBlockCache.MODE_FALLBACK;
                rbc.stamp = 7;
                for (int dy = 0; dy < 20; dy++) {
                    for (int dz = 0; dz < 20; dz++) {
                        for (int dx = 0; dx < 20; dx++) {
                            int idx = (dy * 20 + dz) * 20 + dx;
                            rbc.states[idx] = getBlockState(new BlockPos(rbc.baseX + dx, rbc.baseY + dy, rbc.baseZ + dz));
                            rbc.stamps[idx] = rbc.stamp;
                        }
                    }
                }
                this.regionCache = rbc;
            }

            @Override public BlockState getBlockState(BlockPos pos) {
                return blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }

            @Override public FluidState getFluidState(BlockPos pos) {
                return getBlockState(pos).getFluidState();
            }

            @Override public int getBrightness(LightLayer layer, BlockPos pos) {
                return layer == LightLayer.SKY
                    ? skyLights.getOrDefault(pos, 12)
                    : blockLights.getOrDefault(pos, 4);
            }

            @Override public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }
            @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) { return 0x3F76E4; }
            @Override public LevelLightEngine getLightEngine() { return null; }
            @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
            @Override public int getHeight() { return 384; }
            @Override public int getMinY() { return -64; }
            @Override public int marrow$minSectionX() { return 0; }
            @Override public int marrow$minSectionY() { return 0; }
            @Override public int marrow$minSectionZ() { return 0; }
            @Override public Object[] marrow$sections() { return new Object[27]; }
            @Override public Object marrow$getRegionCache() { return regionCache; }
            @Override public void marrow$setRegionCache(Object cache) { this.regionCache = cache; }
        }

        private static void testTryPrepareQuadAoFastParity() {
            boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
            try {
                RenderpearlTerrainAccel.terrainRebuildEnabled = true;
                MockWorld world = new MockWorld();
                int ox = 16, oy = 64, oz = -32;
                int px = ox + 5, py = oy + 5, pz = oz + 5;
                BlockState stone = Blocks.STONE.defaultBlockState();
                BlockState glass = Blocks.GLASS.defaultBlockState();
                BlockState glowstone = Blocks.GLOWSTONE.defaultBlockState();
                world.set(px, py, pz, stone);

                // Populate varied neighbors around (px, py, pz) including solid occluders on multiple corners
                // to exercise both normal corner averaging and Mojang's corner-0 occluded fallback.
                world.set(px + 1, py + 1, pz, stone);
                world.set(px, py + 1, pz - 1, stone);
                world.set(px - 1, py + 1, pz + 1, stone);
                world.set(px + 1, py - 1, pz + 1, stone);
                world.set(px - 1, py, pz - 1, glowstone);
                world.set(px + 1, py, pz + 1, glass);

                Random rng = new Random(0xA02641L);
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        for (int dx = -2; dx <= 2; dx++) {
                            world.setLight(px + dx, py + dy, pz + dz, rng.nextInt(16), rng.nextInt(16));
                        }
                    }
                }

                RenderpearlTerrainAccel.RegionBlockCache rbc = new RenderpearlTerrainAccel.RegionBlockCache();
                world.populateCache(rbc, ox, oy, oz);

                RenderpearlTerrainAccel.FastLightCache flc = new RenderpearlTerrainAccel.FastLightCache();
                flc.enabled = true;
                flc.anchorForSection(world, rbc.baseX, rbc.baseY, rbc.baseZ);
                StubMetaHolder lightHolder = new StubMetaHolder(flc);

                BlockModelLighter vanillaLighter = new BlockModelLighter();
                BlockPos pos = new BlockPos(px, py, pz);

                BlockState slab = Blocks.STONE_SLAB.defaultBlockState();
                for (Direction dir : Direction.values()) {
                    boolean positive = dir == Direction.UP || dir == Direction.SOUTH || dir == Direction.EAST;
                    float outer = positive ? 1.0f : 0.0f;
                    // Test faceCubic == true (full boundary face on stone) AND faceCubic == false (inset face on slab).
                    for (boolean cubic : new boolean[] { true, false }) {
                        BlockState testState = cubic ? stone : slab;
                        BakedQuad quad = makeAxisQuad(dir, cubic ? outer : 0.5f, 0.0f, 1.0f, 0.0f, 1.0f);
                        QuadInstance expected = new QuadInstance();
                        QuadInstance actual = new QuadInstance();

                        vanillaLighter.prepareQuadAmbientOcclusion(world, testState, pos, quad, expected);
                        boolean handled = RenderpearlTerrainAccel.tryPrepareQuadAoFast(
                            lightHolder, world, testState, pos, quad, actual
                        );
                        check(handled, "tryPrepareQuadAoFast handled " + dir + " cubic=" + cubic);
                        for (int v = 0; v < 4; v++) {
                            check(actual.getLightCoords(v) == expected.getLightCoords(v),
                                "AO light mismatch " + dir + " cubic=" + cubic + " v=" + v
                                    + " got=" + actual.getLightCoords(v) + " exp=" + expected.getLightCoords(v));
                            check(actual.getBrightness(v) == expected.getBrightness(v),
                                "AO brightness mismatch " + dir + " cubic=" + cubic + " v=" + v
                                    + " got=" + actual.getBrightness(v) + " exp=" + expected.getBrightness(v));
                        }
                    }
                }
            } finally {
                RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
            }
        }

        private static void assertAoQuadParity(
            String label,
            BlockModelLighter vanillaLighter,
            StubMetaHolder lightHolder,
            MockWorld world,
            BlockState callerState,
            BlockPos pos,
            BakedQuad quad
        ) {
            QuadInstance expected = new QuadInstance();
            QuadInstance actual = new QuadInstance();
            vanillaLighter.prepareQuadAmbientOcclusion(world, callerState, pos, quad, expected);
            boolean handled = RenderpearlTerrainAccel.tryPrepareQuadAoFast(
                lightHolder, world, callerState, pos, quad, actual
            );
            check(handled, label + ": expected tryPrepareQuadAoFast to handle quad");
            for (int v = 0; v < 4; v++) {
                check(actual.getLightCoords(v) == expected.getLightCoords(v),
                    label + " light v=" + v + " got=" + actual.getLightCoords(v) + " exp=" + expected.getLightCoords(v));
                check(actual.getBrightness(v) == expected.getBrightness(v),
                    label + " bright v=" + v + " got=" + actual.getBrightness(v) + " exp=" + expected.getBrightness(v));
            }
        }

        private static void testFusedAoEdgeCasesParity() {
            boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
            try {
                RenderpearlTerrainAccel.terrainRebuildEnabled = true;
                MockWorld world = new MockWorld();
                int ox = 32, oy = 64, oz = -48;
                int px = ox + 6, py = oy + 6, pz = oz + 6;
                BlockState stone = Blocks.STONE.defaultBlockState();
                BlockState slab = Blocks.STONE_SLAB.defaultBlockState();
                BlockState magma = Blocks.MAGMA_BLOCK.defaultBlockState();
                BlockState glowstone = Blocks.GLOWSTONE.defaultBlockState();
                BlockState torch = Blocks.TORCH.defaultBlockState();
                BlockState amethyst = Blocks.AMETHYST_CLUSTER.defaultBlockState();
                BlockState glass = Blocks.GLASS.defaultBlockState();

                check(magma.emissiveRendering(), "MAGMA_BLOCK must have emissiveRendering() == true");
                check(!glowstone.emissiveRendering() && glowstone.getLightEmission() == 15,
                    "GLOWSTONE emission == 15");
                check(!amethyst.emissiveRendering() && amethyst.getLightEmission() == 5,
                    "AMETHYST_CLUSTER emission == 5");

                // Place varied emissive, light-emitting, solid, and transparent neighbors.
                world.set(px, py, pz, stone);
                world.set(px + 1, py + 1, pz, magma);      // emissive corner
                world.set(px - 1, py + 1, pz, glowstone);  // emission=15 corner
                world.set(px, py + 1, pz - 1, amethyst);   // emission=5 corner (tested both below & above floor)
                world.set(px, py + 1, pz + 1, torch);      // emission=14 corner
                world.set(px + 1, py + 1, pz + 1, glass);
                // Place opaque non-permeable blocks at permeability probes (y = py + 2) for UP face
                // so diagonals 2 and 3 exercise vanilla's occluded corner-0 fallback (sh0/l0, NOT sh1/l1).
                world.set(px + 1, py + 2, pz, stone);
                world.set(px - 1, py + 2, pz, stone);
                world.set(px, py + 2, pz - 1, stone);
                world.set(px, py + 2, pz + 1, stone);
                // Give distinct lighting to every neighbor so corner-0 vs corner-1 or raw vs floored is unmistakable.
                world.setLight(px + 1, py + 1, pz, 1, 2);   // magma raw light (should be FULL_BRIGHT in AO, raw in getPacked)
                world.setLight(px - 1, py + 1, pz, 2, 7);   // glowstone raw block=2 < 15 -> floored to 15, sky=7 preserved
                world.setLight(px, py + 1, pz - 1, 9, 3);   // amethyst raw block=9 > 5 -> stays 9
                world.setLight(px, py + 1, pz + 1, 3, 11);  // torch raw block=3 < 14 -> floored to 14
                world.setLight(px, py + 1, pz, 4, 6);
                world.setLight(px, py, pz, 2, 5);
                world.setLight(px + 1, py, pz, 6, 8);
                world.setLight(px - 1, py, pz, 10, 12);
                world.setLight(px, py, pz - 1, 1, 14);
                world.setLight(px, py, pz + 1, 8, 2);

                // Adjacent non-cubic test block at (px + 2, py, pz): region has glowstone, solid neighbor on EAST,
                // caller passes slab (state != regionState at center).
                int nx = px + 2;
                world.set(nx, py, pz, glowstone);
                world.set(nx + 1, py, pz, stone); // solid neighbor on EAST
                world.setLight(nx, py, pz, 3, 9);
                world.setLight(nx + 1, py, pz, 1, 4);

                // Second non-cubic test block at (px - 2, py, pz): region has stone, solid neighbor on WEST,
                // caller passes magma (emissive callerState != non-emissive regionState).
                int mx = px - 2;
                world.set(mx, py, pz, stone);
                world.set(mx - 1, py, pz, stone);
                world.setLight(mx, py, pz, 2, 6);
                world.setLight(mx - 1, py, pz, 5, 11);

                RenderpearlTerrainAccel.RegionBlockCache rbc = new RenderpearlTerrainAccel.RegionBlockCache();
                world.populateCache(rbc, ox, oy, oz);
                RenderpearlTerrainAccel.FastLightCache flc = new RenderpearlTerrainAccel.FastLightCache();
                flc.enabled = true;
                flc.anchorForSection(world, rbc.baseX, rbc.baseY, rbc.baseZ);
                StubMetaHolder lightHolder = new StubMetaHolder(flc);
                BlockModelLighter vanillaLighter = new BlockModelLighter();

                // 1. Run UP face twice (cold miss + warm fused hit) exercising emissive, emission floor, and occluded diagonals.
                BlockPos pos = new BlockPos(px, py, pz);
                BakedQuad upQuad = makeAxisQuad(Direction.UP, 1.0f, 0.0f, 1.0f, 0.0f, 1.0f);
                assertAoQuadParity("up_emissive_occluded_cold", vanillaLighter, lightHolder, world, stone, pos, upQuad);
                assertAoQuadParity("up_emissive_occluded_warm", vanillaLighter, lightHolder, world, stone, pos, upQuad);

                // Verify raw getPacked at magma and glowstone did NOT get polluted with FULL_BRIGHT or emission floor.
                int rawMagma = flc.getPacked(world, new BlockPos(px + 1, py + 1, pz));
                check(rawMagma == LightCoordsUtil.pack(1, 2),
                    "getPacked at magma stays raw (1,2), got=" + rawMagma);
                int rawGlow = flc.getPacked(world, new BlockPos(px - 1, py + 1, pz));
                check(rawGlow == LightCoordsUtil.pack(2, 7),
                    "getPacked at glowstone stays raw (2,7), got=" + rawGlow);

                // 2. Partial quad must still return false (fallback to vanilla).
                BakedQuad partialUp = makeAxisQuad(Direction.UP, 1.0f, 0.0f, 0.5f, 0.0f, 1.0f);
                check(!RenderpearlTerrainAccel.tryPrepareQuadAoFast(
                    lightHolder, world, stone, pos, partialUp, new QuadInstance()),
                    "partial quad must return false");

                // 3. Caller-state != region-state at center (non-cubic inset face with solid neighbor):
                // First warm fused AO at (nx, py, pz) by sampling it as a neighbor of (nx, py - 1, pz),
                // then run non-cubic inset EAST face with callerState = slab (emission 0) != regionState = glowstone (emission 15).
                BlockPos belowNx = new BlockPos(nx, py - 1, pz);
                assertAoQuadParity("warm_nx_center_as_neighbor", vanillaLighter, lightHolder, world, stone, belowNx, upQuad);
                BlockPos nxPos = new BlockPos(nx, py, pz);
                BakedQuad insetEast = makeAxisQuad(Direction.EAST, 0.5f, 0.0f, 1.0f, 0.0f, 1.0f);
                assertAoQuadParity("caller_slab_region_glowstone_cold", vanillaLighter, lightHolder, world, slab, nxPos, insetEast);
                assertAoQuadParity("caller_slab_region_glowstone_warm", vanillaLighter, lightHolder, world, slab, nxPos, insetEast);

                // Reverse: region has stone, caller passes magma (emissive) on inset WEST face with solid neighbor.
                BlockPos belowMx = new BlockPos(mx, py - 1, pz);
                assertAoQuadParity("warm_mx_center_as_neighbor", vanillaLighter, lightHolder, world, stone, belowMx, upQuad);
                BlockPos mxPos = new BlockPos(mx, py, pz);
                BakedQuad insetWest = makeAxisQuad(Direction.WEST, 0.5f, 0.0f, 1.0f, 0.0f, 1.0f);
                assertAoQuadParity("caller_magma_region_stone_cold", vanillaLighter, lightHolder, world, magma, mxPos, insetWest);
                assertAoQuadParity("caller_magma_region_stone_warm", vanillaLighter, lightHolder, world, magma, mxPos, insetWest);
                // Subsequent neighbor lookup of (mx, py, pz) as region stone must NOT see magma's FULL_BRIGHT.
                assertAoQuadParity("post_caller_magma_region_stone_intact", vanillaLighter, lightHolder, world, stone, belowMx, upQuad);

                // 4. Nested compile lifecycle: inner onLightCacheEnable/Disable resets stamp & disables outer cache.
                short beforeNested = flc.stamp;
                RenderpearlTerrainAccel.onLightCacheEnable(lightHolder);
                check(flc.stamp != beforeNested && flc.enabled && !flc.anchored,
                    "nested onLightCacheEnable bumps stamp and clears anchor");
                RenderpearlTerrainAccel.onLightCacheDisable(lightHolder);
                check(!flc.enabled && !flc.anchored && !flc.hasRetainedLightRefs(),
                    "nested onLightCacheDisable clears enabled, anchor, and light refs");
                check(!RenderpearlTerrainAccel.tryPrepareQuadAoFast(
                    lightHolder, world, stone, pos, upQuad, new QuadInstance()),
                    "outer compile falls back safely after nested disable");
            } finally {
                RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
            }
        }

        private static final class StubLightChunkGetter implements LightChunkGetter {
            private final BlockGetter level = new BlockGetter() {
                @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
                @Override public BlockState getBlockState(BlockPos pos) { return Blocks.AIR.defaultBlockState(); }
                @Override public FluidState getFluidState(BlockPos pos) { return Fluids.EMPTY.defaultFluidState(); }
                @Override public int getHeight() { return 384; }
                @Override public int getMinY() { return -64; }
            };

            @Override public LightChunk getChunkForLighting(int cx, int cz) { return null; }
            @Override public BlockGetter getLevel() { return level; }
        }

        private static RenderSectionRegion makeRealRenderSectionRegion(LevelLightEngine lle) throws Exception {
            RenderSectionRegion region = allocateWithoutCtor(RenderSectionRegion.class);
            Field fLight = RenderSectionRegion.class.getDeclaredField("lightEngine");
            fLight.setAccessible(true);
            fLight.set(region, lle);
            Field fCard = RenderSectionRegion.class.getDeclaredField("cardinalLighting");
            fCard.setAccessible(true);
            fCard.set(region, CardinalLighting.DEFAULT);
            return region;
        }

        private static final class SubclassLevelLightEngine extends LevelLightEngine {
            private final int fixedBlock;
            private final int fixedSky;

            SubclassLevelLightEngine(int fixedBlock, int fixedSky) {
                super(new StubLightChunkGetter(), true, true);
                this.fixedBlock = fixedBlock;
                this.fixedSky = fixedSky;
            }

            @Override
            public net.minecraft.world.level.lighting.LayerLightEventListener getLayerListener(LightLayer layer) {
                int val = layer == LightLayer.SKY ? fixedSky : fixedBlock;
                return new net.minecraft.world.level.lighting.LayerLightEventListener() {
                    @Override public DataLayer getDataLayerData(SectionPos pos) { return null; }
                    @Override public int getLightValue(BlockPos pos) { return val; }
                    @Override public void checkBlock(BlockPos pos) {}
                    @Override public boolean hasLightWork() { return false; }
                    @Override public int runLightUpdates() { return 0; }
                    @Override public void updateSectionStatus(SectionPos pos, boolean isEmpty) {}
                    @Override public void setLightEnabled(net.minecraft.world.level.ChunkPos pos, boolean enabled) {}
                    @Override public void propagateLightSources(net.minecraft.world.level.ChunkPos pos) {}
                };
            }
        }

        private static void testPublishedLightDataLayerCacheParity() throws Exception {
            StubLightChunkGetter chunkGetter = new StubLightChunkGetter();
            // Center section (1, 4, -2) -> blocks x in [16..31], y in [64..79], z in [-32..-17].
            int csx = 1, csy = 4, csz = -2;
            int ox = csx << 4, oy = csy << 4, oz = csz << 4;

            // --- Case 1: Overworld (block + sky) with mixed, homogeneous, column-top, missing-below-top,
            // queued-vs-published, and concurrent swap invalidation ---
            LevelLightEngine overworld = new LevelLightEngine(chunkGetter, true, true);

            // Non-homogeneous block & sky layers in center section (1, 4, -2).
            DataLayer centerBlock = new DataLayer();
            DataLayer centerSky = new DataLayer();
            Random rng = new Random(0x2641CAFE);
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        centerBlock.set(x, y, z, rng.nextInt(16));
                        centerSky.set(x, y, z, rng.nextInt(16));
                    }
                }
            }
            // Homogeneous block layer (default=9, data==null) and homogeneous sky layer (default=11, data==null)
            // in neighbor section (0, 4, -2).
            DataLayer homoBlock = new DataLayer(9);
            DataLayer homoSky = new DataLayer(11);
            check(homoBlock.isDefinitelyHomogenous() && homoSky.isDefinitelyHomogenous(),
                "homogeneous layers start with null data[]");

            // Column (2, -2): place a sky layer ONLY at sy = 7 (above the 3x3x3 neighborhood [3..5]!)
            // with varied values at y = 0, and leave sy = 4 missing so sky lookup at (2, 4, -2) must
            // fall back to vanilla upward search beyond the 3x3x3 neighborhood!
            DataLayer highSky = new DataLayer();
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    highSky.set(x, 0, z, (x + z) & 15);
                    highSky.set(x, 5, z, 15);
                }
            }
            // Column (1, -1): leave untracked in sky topSections (top == currentLowestY -> sky == 15).
            // Section (1, 5, -2): above center (sy == top -> sky == 15) when top == 5.

            SectionPos spCenter = SectionPos.of(csx, csy, csz);
            SectionPos spWest = SectionPos.of(csx - 1, csy, csz);
            SectionPos spHighEast = SectionPos.of(csx + 1, csy + 3, csz);

            overworld.updateSectionStatus(spCenter, false);
            overworld.queueSectionData(LightLayer.BLOCK, spCenter, centerBlock);
            overworld.queueSectionData(LightLayer.SKY, spCenter, centerSky);

            overworld.updateSectionStatus(spWest, false);
            overworld.queueSectionData(LightLayer.BLOCK, spWest, homoBlock);
            overworld.queueSectionData(LightLayer.SKY, spWest, homoSky);

            overworld.updateSectionStatus(spHighEast, false);
            overworld.queueSectionData(LightLayer.SKY, spHighEast, highSky);

            // Publish all initial layers into visibleSectionData.
            overworld.runLightUpdates();

            // Queue an UNPUBLISHED block layer for spCenter: vanilla brightness reads visibleSectionData,
            // NOT queuedSections! Our cache must ignore queuedSections and match DEFAULT.packedBrightness.
            DataLayer queuedOnlyBlock = new DataLayer(15);
            overworld.queueSectionData(LightLayer.BLOCK, spCenter, queuedOnlyBlock);

            RenderSectionRegion region = makeRealRenderSectionRegion(overworld);
            RenderpearlTerrainAccel.FastLightCache flc = new RenderpearlTerrainAccel.FastLightCache();
            flc.enabled = true;
            flc.anchorForSection(region, ox - 2, oy - 2, oz - 2);
            BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();

            // Verify bit-exact parity across the entire 20x20x20 grid (including all borders and columns).
            int checkedSamples = 0;
            for (int dy = 0; dy < 20; dy += 3) {
                for (int dz = 0; dz < 20; dz += 3) {
                    for (int dx = 0; dx < 20; dx += 3) {
                        int x = ox - 2 + dx, y = oy - 2 + dy, z = oz - 2 + dz;
                        BlockPos bp = new BlockPos(x, y, z);
                        int exp = LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(region, bp);
                        int got = flc.fetchPackedBrightness(region, x, y, z, null, scratch);
                        check(got == exp,
                            "overworld light parity at (" + x + "," + y + "," + z + ") got=" + got + " exp=" + exp);
                        checkedSamples++;
                    }
                }
            }
            // Specifically check critical border & special coordinates:
            int[][] specialCoords = {
                { ox, oy, oz },                   // center non-homogeneous (ignores queuedOnlyBlock!)
                { ox + 15, oy + 15, oz + 15 },    // center max corner
                { ox - 1, oy + 3, oz + 5 },       // west homogeneous (block=9, sky=11)
                { ox - 2, oy + 7, oz + 9 },       // west homogeneous -2 border
                { ox + 5, oy + 16, oz + 5 },      // above center: sy == top -> sky == 15
                { ox + 5, oy + 3, oz + 16 },      // untracked column (1, -1): top == currentLowestY -> sky == 15
                { ox + 16, oy + 7, oz + 3 },      // east column missing sky below top (sy=4 < top=8) -> samples highSky y=0!
                { ox + 17, oy + 12, oz + 8 },     // east column +2 border missing sky below top -> samples highSky y=0!
            };
            for (int[] c : specialCoords) {
                BlockPos bp = new BlockPos(c[0], c[1], c[2]);
                int exp = LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(region, bp);
                int got = flc.fetchPackedBrightness(region, c[0], c[1], c[2], null, scratch);
                check(got == exp,
                    "special light parity at (" + c[0] + "," + c[1] + "," + c[2] + ") got=" + got + " exp=" + exp);
            }
            // Verify west homogeneous layers were NEVER mutated by getData().
            check(homoBlock.isDefinitelyHomogenous() && homoSky.isDefinitelyHomogenous(),
                "homogeneous DataLayers must remain unallocated (data == null) after reads");
            check(checkedSamples > 300, "checked >300 grid samples");

            // Now publish the queued block layer (swaps block visibleSectionData ONLY, sky stays same).
            overworld.runLightUpdates();
            BlockPos bpCenter = new BlockPos(ox + 2, oy + 2, oz + 2);
            int expAfterBlockSwap = LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(region, bpCenter);
            int gotAfterBlockSwap = flc.fetchPackedBrightness(region, ox + 2, oy + 2, oz + 2, null, scratch);
            check(LightCoordsUtil.block(expAfterBlockSwap) == 15, "published block layer now 15");
            check(gotAfterBlockSwap == expAfterBlockSwap,
                "concurrent block visibleSectionData swap invalidates cache immediately: got="
                    + gotAfterBlockSwap + " exp=" + expAfterBlockSwap);

            // Now publish a new sky layer for spWest (swaps sky visibleSectionData ONLY).
            overworld.queueSectionData(LightLayer.SKY, spWest, new DataLayer(4));
            overworld.runLightUpdates();
            BlockPos bpWest = new BlockPos(ox - 1, oy + 3, oz + 5);
            int expAfterSkySwap = LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(region, bpWest);
            int gotAfterSkySwap = flc.fetchPackedBrightness(region, ox - 1, oy + 3, oz + 5, null, scratch);
            check(LightCoordsUtil.sky(expAfterSkySwap) == 4 && LightCoordsUtil.block(expAfterSkySwap) == 9,
                "published west sky layer now 4, block still 9");
            check(gotAfterSkySwap == expAfterSkySwap,
                "concurrent sky visibleSectionData swap invalidates cache immediately: got="
                    + gotAfterSkySwap + " exp=" + expAfterSkySwap);

            // Reset must release every light storage / map / DataLayer reference.
            flc.reset();
            check(!flc.hasRetainedLightRefs(), "flc.reset() releases all light storage and DataLayer references");

            // --- Case 2: Nether / absent sky engine (blockLight=true, skyLight=false) ---
            LevelLightEngine nether = new LevelLightEngine(chunkGetter, true, false);
            DataLayer netherBlock = new DataLayer();
            netherBlock.set(3, 4, 5, 13);
            nether.updateSectionStatus(spCenter, false);
            nether.queueSectionData(LightLayer.BLOCK, spCenter, netherBlock);
            nether.runLightUpdates();

            RenderSectionRegion netherRegion = makeRealRenderSectionRegion(nether);
            flc.anchorForSection(netherRegion, ox - 2, oy - 2, oz - 2);
            BlockPos bpNether = new BlockPos(ox + 3, oy + 4, oz + 5);
            int expNether = LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(netherRegion, bpNether);
            int gotNether = flc.fetchPackedBrightness(netherRegion, ox + 3, oy + 4, oz + 5, null, scratch);
            check(expNether == LightCoordsUtil.pack(13, 0) && gotNether == expNether,
                "Nether (no sky engine) returns block=13, sky=0: got=" + gotNether + " exp=" + expNether);
            BlockPos bpNetherEmpty = new BlockPos(ox - 1, oy + 4, oz + 5);
            int expNetherEmpty = LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(netherRegion, bpNetherEmpty);
            int gotNetherEmpty = flc.fetchPackedBrightness(netherRegion, ox - 1, oy + 4, oz + 5, null, scratch);
            check(expNetherEmpty == 0 && gotNetherEmpty == 0,
                "Nether empty section returns 0");
            flc.reset();
            check(!flc.hasRetainedLightRefs(), "Nether reset clears all refs");

            // --- Case 3: Custom LevelLightEngine subclass must fall back cleanly to vanilla ---
            SubclassLevelLightEngine customLle = new SubclassLevelLightEngine(7, 12);
            RenderSectionRegion customRegion = makeRealRenderSectionRegion(customLle);
            flc.anchorForSection(customRegion, ox - 2, oy - 2, oz - 2);
            int gotCustom = flc.fetchPackedBrightness(customRegion, ox + 1, oy + 1, oz + 1, null, scratch);
            check(gotCustom == LightCoordsUtil.pack(7, 12),
                "custom LevelLightEngine subclass falls back to vanilla: got=" + gotCustom);
            flc.reset();
        }

        private static final class FakeSprite extends TextureAtlasSprite {
            private float u0, u1, v0, v1;

            private FakeSprite() {
                super(null, null, 16, 16, 0, 0, 0);
            }

            static FakeSprite of(float u0, float u1, float v0, float v1) throws Exception {
                FakeSprite s = allocateWithoutCtor(FakeSprite.class);
                s.u0 = u0;
                s.u1 = u1;
                s.v0 = v0;
                s.v1 = v1;
                return s;
            }

            @Override public float getU0() { return u0; }
            @Override public float getU1() { return u1; }
            @Override public float getV0() { return v0; }
            @Override public float getV1() { return v1; }
            @Override public float getU(float frac) { return u0 + (u1 - u0) * frac; }
            @Override public float getV(float frac) { return v0 + (v1 - v0) * frac; }
        }

        private record EmittedFluidQuad(
            ChunkSectionLayer layer, float ox, float oy, float oz,
            BakedQuad quad, int tint, int shade, int light
        ) {}

        private static List<EmittedFluidQuad> assertFluidParity(
            String label,
            FluidStateModelSet modelSet,
            MockWorld world,
            int ox, int oy, int oz,
            int lx, int ly, int lz
        ) {
            List<EmittedFluidQuad> cachedOut = assertFluidParityMode(
                label + "[cached]", modelSet, world, ox, oy, oz, lx, ly, lz, true);
            assertFluidParityMode(
                label + "[uncached]", modelSet, world, ox, oy, oz, lx, ly, lz, false);
            return cachedOut;
        }

        private static List<EmittedFluidQuad> assertFluidParityMode(
            String label,
            FluidStateModelSet modelSet,
            MockWorld world,
            int ox, int oy, int oz,
            int lx, int ly, int lz,
            boolean useQuadCache
        ) {
            RenderpearlTerrainAccel.RegionBlockCache rbc = new RenderpearlTerrainAccel.RegionBlockCache();
            world.populateCache(rbc, ox, oy, oz);
            RenderpearlTerrainAccel.FastLightCache flc = new RenderpearlTerrainAccel.FastLightCache();
            flc.enabled = true;
            flc.anchorForSection(world, rbc.baseX, rbc.baseY, rbc.baseZ);

            int wx = ox + lx, wy = oy + ly, wz = oz + lz;
            BlockPos pos = new BlockPos(wx, wy, wz);
            BlockState bs = world.getBlockState(pos);
            FluidState fs = bs.getFluidState();

            List<EmittedFluidQuad> expected = new ArrayList<>();
            FluidRenderer vanilla = new FluidRenderer(modelSet);
            vanilla.tesselate(world, pos, (layer, x, y, z, q, tint, shade, light) ->
                expected.add(new EmittedFluidQuad(layer, x, y, z, q, tint, shade, light)), bs, fs);

            List<EmittedFluidQuad> actual = new ArrayList<>();
            int idx = ((ly + 2) * 20 + (lz + 2)) * 20 + (lx + 2);
            BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();
            RenderpearlTerrainAccel.tesselateFluidFast(
                RenderpearlTerrainAccel.compileContextForTest(),
                modelSet, world, rbc, flc, pos, scratch,
                wx, wy, wz, lx, ly, lz, idx,
                (layer, x, y, z, q, tint, shade, light) ->
                    actual.add(new EmittedFluidQuad(layer, x, y, z, q, tint, shade, light)),
                bs, fs, useQuadCache
            );

            check(actual.size() == expected.size(),
                label + ": quad count mismatch got=" + actual.size() + " exp=" + expected.size());
            for (int i = 0; i < expected.size(); i++) {
                EmittedFluidQuad a = actual.get(i);
                EmittedFluidQuad e = expected.get(i);
                check(a.layer == e.layer && a.ox == e.ox && a.oy == e.oy && a.oz == e.oz
                    && a.tint == e.tint && a.shade == e.shade && a.light == e.light,
                    label + " quad[" + i + "] meta mismatch: got=" + a + " exp=" + e);
                check(a.quad.direction() == e.quad.direction() && a.quad.materialInfo() == e.quad.materialInfo(),
                    label + " quad[" + i + "] dir/material mismatch");
                boolean vertical = a.quad.direction() == Direction.UP || a.quad.direction() == Direction.DOWN;
                for (int v = 0; v < 4; v++) {
                    Vector3fc ap = a.quad.position(v);
                    Vector3fc ep = e.quad.position(v);
                    if (vertical) {
                        check(Float.floatToIntBits(ap.x()) == Float.floatToIntBits(ep.x())
                            && Float.floatToIntBits(ap.y()) == Float.floatToIntBits(ep.y())
                            && Float.floatToIntBits(ap.z()) == Float.floatToIntBits(ep.z()),
                            label + " quad[" + i + "] vertical pos[" + v + "] not bit-exact: got=" + ap + " exp=" + ep);
                    } else {
                        check(Math.abs(ap.x() - ep.x()) <= 1e-6f
                            && Math.abs(ap.y() - ep.y()) <= 1e-6f
                            && Math.abs(ap.z() - ep.z()) <= 1e-6f,
                            label + " quad[" + i + "] pos[" + v + "] mismatch: got=" + ap + " exp=" + ep);
                    }
                    check(a.quad.packedUV(v) == e.quad.packedUV(v),
                        label + " quad[" + i + "] uv[" + v + "] mismatch");
                }
            }
            return actual;
        }

        private static final class CustomFlowWaterFluid extends WaterFluid {
            private net.minecraft.core.Holder.Reference<Fluid> holder;

            CustomFlowWaterFluid() {
                super(Fluid.Properties.of());
            }

            @SuppressWarnings("unchecked")
            static CustomFlowWaterFluid create() throws Exception {
                CustomFlowWaterFluid f = allocateWithoutCtor(CustomFlowWaterFluid.class);
                java.lang.reflect.Method m = net.minecraft.core.Holder.Reference.class.getMethod(
                    "createIntrusive", net.minecraft.core.HolderOwner.class, Object.class);
                f.holder = (net.minecraft.core.Holder.Reference<Fluid>) m.invoke(null, null, f);
                return f;
            }

            @SuppressWarnings("deprecation")
            @Override public net.minecraft.core.Holder.Reference<Fluid> builtInRegistryHolder() { return holder; }
            @Override public float getOwnHeight(FluidState state) { return 8.0f / 9.0f; }
            @Override public boolean isEmpty() { return false; }
            @Override public Vec3 getFlow(BlockGetter level, BlockPos pos, FluidState fluidState) {
                return new Vec3(1.0, 0.0, 0.0);
            }
        }

        private static void testTesselateFluidFastParity() throws Exception {
            Material.Baked still = new Material.Baked(FakeSprite.of(0.0f, 0.25f, 0.0f, 0.25f), false);
            Material.Baked flowing = new Material.Baked(FakeSprite.of(0.25f, 0.5f, 0.0f, 0.25f), false);
            Material.Baked overlay = new Material.Baked(FakeSprite.of(0.5f, 0.75f, 0.0f, 0.25f), false);
            FluidModel waterModel = new FluidModel(ChunkSectionLayer.TRANSLUCENT, still, flowing, overlay, null);
            FluidModel lavaModel = new FluidModel(ChunkSectionLayer.SOLID, still, flowing, null, null);
            Map<Fluid, FluidModel> map = Map.of(
                Fluids.WATER, waterModel,
                Fluids.LAVA, lavaModel
            );
            FluidStateModelSet modelSet = new FluidStateModelSet(map, waterModel);

            int ox = 0, oy = 64, oz = 0;
            int lx = 4, ly = 4, lz = 4;
            int wx = ox + lx, wy = oy + ly, wz = oz + lz;

            // Case 1: Isolated still water surrounded by air (all 6 faces, double-sided).
            MockWorld w1 = new MockWorld();
            w1.set(wx, wy, wz, Blocks.WATER.defaultBlockState());
            w1.setLight(wx, wy, wz, 5, 13);
            w1.setLight(wx, wy + 1, wz, 3, 15);
            w1.setLight(wx, wy - 1, wz, 9, 10);
            assertFluidParity("still_isolated", modelSet, w1, ox, oy, oz, lx, ly, lz);

            // Case 2: Flowing water with sloped corner heights + glass & leaves overlay neighbors.
            MockWorld w2 = new MockWorld();
            BlockState flow5 = Fluids.WATER.getFlowing(5).createLegacyBlock();
            BlockState flow3 = Fluids.WATER.getFlowing(3).createLegacyBlock();
            w2.set(wx, wy, wz, flow5);
            w2.set(wx + 1, wy, wz, flow3);
            w2.set(wx - 1, wy, wz, Blocks.WATER.defaultBlockState());
            w2.set(wx, wy, wz - 1, Blocks.GLASS.defaultBlockState());
            w2.set(wx, wy, wz + 1, Blocks.OAK_LEAVES.defaultBlockState());
            w2.set(wx, wy - 1, wz, Blocks.STONE.defaultBlockState());
            assertFluidParity("flowing_overlay", modelSet, w2, ox, oy, oz, lx, ly, lz);

            // Case 3: UP occlusion check when water height < 1.0f (top solid block does NOT occlude UP face).
            MockWorld w3 = new MockWorld();
            w3.set(wx, wy, wz, Blocks.WATER.defaultBlockState());
            w3.set(wx, wy + 1, wz, Blocks.STONE.defaultBlockState());
            assertFluidParity("up_solid_height_lt_1", modelSet, w3, ox, oy, oz, lx, ly, lz);

            // Case 4: Full-height fluid (same fluid above -> hCenter == 1.0f, renderUp == false, full side height).
            MockWorld w4 = new MockWorld();
            w4.set(wx, wy, wz, Blocks.WATER.defaultBlockState());
            w4.set(wx, wy + 1, wz, Blocks.WATER.defaultBlockState());
            assertFluidParity("full_height_water_above", modelSet, w4, ox, oy, oz, lx, ly, lz);

            // Case 5: Lava with null overlayMaterial and glowing emission.
            MockWorld w5 = new MockWorld();
            w5.set(wx, wy, wz, Blocks.LAVA.defaultBlockState());
            w5.set(wx, wy, wz - 1, Blocks.GLASS.defaultBlockState());
            w5.set(wx, wy - 1, wz, Blocks.STONE.defaultBlockState());
            assertFluidParity("lava_no_overlay", modelSet, w5, ox, oy, oz, lx, ly, lz);

            // Case 6: Ocean surface interior (flat still water) + canonical quad identity reuse across blocks.
            MockWorld wOcean = new MockWorld();
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    wOcean.set(wx + dx, wy, wz + dz, Blocks.WATER.defaultBlockState());
                    wOcean.set(wx + dx, wy - 1, wz + dz, Blocks.WATER.defaultBlockState());
                }
            }
            List<EmittedFluidQuad> oceanA = assertFluidParity("ocean_interior_A", modelSet, wOcean, ox, oy, oz, lx, ly, lz);
            List<EmittedFluidQuad> oceanB = assertFluidParity("ocean_interior_B", modelSet, wOcean, ox, oy, oz, lx + 1, ly, lz);
            check(oceanA.size() == 2 && oceanB.size() == 2, "ocean surface emits fwd+back UP pair");
            check(oceanA.get(0).quad == oceanB.get(0).quad && oceanA.get(1).quad == oceanB.get(1).quad,
                "adjacent ocean surface blocks reuse exact canonical BakedQuad instances");

            // Case 7: Shoreline still water next to solid stone/sand (empty neighbors with solid below -> zero flow).
            MockWorld wShore = new MockWorld();
            wShore.set(wx, wy, wz, Blocks.WATER.defaultBlockState());
            wShore.set(wx - 1, wy, wz, Blocks.WATER.defaultBlockState());
            wShore.set(wx + 1, wy, wz, Blocks.STONE.defaultBlockState());
            wShore.set(wx + 1, wy - 1, wz, Blocks.STONE.defaultBlockState());
            wShore.set(wx, wy, wz - 1, Blocks.SAND.defaultBlockState());
            wShore.set(wx, wy - 1, wz - 1, Blocks.SAND.defaultBlockState());
            wShore.set(wx, wy, wz + 1, Blocks.WATER.defaultBlockState());
            wShore.set(wx, wy - 1, wz, Blocks.SAND.defaultBlockState());
            assertFluidParity("shoreline_solid", modelSet, wShore, ox, oy, oz, lx, ly, lz);

            // Case 8: Water flowing over a ledge (air neighbor with water directly below it -> non-zero flow).
            MockWorld wLedge = new MockWorld();
            wLedge.set(wx, wy, wz, Blocks.WATER.defaultBlockState());
            wLedge.set(wx, wy - 1, wz, Blocks.STONE.defaultBlockState());
            wLedge.set(wx + 1, wy - 1, wz, Fluids.WATER.getFlowing(8).createLegacyBlock());
            assertFluidParity("ledge_water_below_flow", modelSet, wLedge, ox, oy, oz, lx, ly, lz);

            // Case 9: Falling water with solid wall + horizontal gradient (exercises isFalling() fallback).
            MockWorld wFall = new MockWorld();
            wFall.set(wx, wy, wz, Fluids.WATER.getFlowing(8).createLegacyBlock());
            wFall.set(wx + 1, wy, wz, Fluids.WATER.getFlowing(4).createLegacyBlock());
            wFall.set(wx - 1, wy, wz, Blocks.STONE.defaultBlockState());
            wFall.set(wx, wy - 1, wz, Blocks.WATER.defaultBlockState());
            assertFluidParity("falling_horizontal_grad", modelSet, wFall, ox, oy, oz, lx, ly, lz);

            // Case 10: Flat water surface with diagonal fluid-above column -> raises NE corner to 1.0f.
            MockWorld wDiagAbove = new MockWorld();
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    wDiagAbove.set(wx + dx, wy, wz + dz, Blocks.WATER.defaultBlockState());
                    wDiagAbove.set(wx + dx, wy - 1, wz + dz, Blocks.WATER.defaultBlockState());
                }
            }
            wDiagAbove.set(wx + 1, wy + 1, wz - 1, Blocks.WATER.defaultBlockState());
            assertFluidParity("diagonal_water_above", modelSet, wDiagAbove, ox, oy, oz, lx, ly, lz);

            // Case 11a: Solid ceiling over entire 3x3 at y+1 -> shouldRenderBackwardUpFace == false (1 UP quad).
            MockWorld wClosedCeil = new MockWorld();
            wClosedCeil.set(wx, wy, wz, Blocks.WATER.defaultBlockState());
            wClosedCeil.set(wx, wy - 1, wz, Blocks.WATER.defaultBlockState());
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    wClosedCeil.set(wx + dx, wy, wz + dz, Blocks.WATER.defaultBlockState());
                    wClosedCeil.set(wx + dx, wy + 1, wz + dz, Blocks.STONE.defaultBlockState());
                }
            }
            List<EmittedFluidQuad> closedQ = assertFluidParity("solid_ceiling_enclosed", modelSet, wClosedCeil, ox, oy, oz, lx, ly, lz);
            check(closedQ.size() == 1, "fully enclosed solid ceiling emits single-sided UP quad");

            // Case 11b: Solid ceiling with 1 diagonal air gap at y+1 -> shouldRenderBackwardUpFace == true (2 UP quads).
            wClosedCeil.set(wx + 1, wy + 1, wz + 1, Blocks.AIR.defaultBlockState());
            List<EmittedFluidQuad> openCornerQ = assertFluidParity("solid_ceiling_open_corner", modelSet, wClosedCeil, ox, oy, oz, lx, ly, lz);
            check(openCornerQ.size() == 2, "solid ceiling with diagonal air gap emits double-sided UP quad");

            // Case 12: Waterlogged bottom slab surrounded by water + air above.
            MockWorld wSlab = new MockWorld();
            BlockState wlSlab = Blocks.OAK_SLAB.defaultBlockState()
                .setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                .setValue(BlockStateProperties.WATERLOGGED, Boolean.TRUE);
            wSlab.set(wx, wy, wz, wlSlab);
            wSlab.set(wx - 1, wy, wz, Blocks.WATER.defaultBlockState());
            wSlab.set(wx + 1, wy, wz, Blocks.AIR.defaultBlockState());
            wSlab.set(wx, wy - 1, wz, Blocks.STONE.defaultBlockState());
            assertFluidParity("waterlogged_slab", modelSet, wSlab, ox, oy, oz, lx, ly, lz);

            // Case 13: Custom WaterFluid subclass overriding getFlow() -> exact-class guard falls back cleanly.
            check(RenderpearlTerrainAccel.isVanillaFlowingFluid(Fluids.WATER), "Fluids.WATER is vanilla");
            check(RenderpearlTerrainAccel.isVanillaFlowingFluid(Fluids.LAVA), "Fluids.LAVA is vanilla");
            CustomFlowWaterFluid customFluid = CustomFlowWaterFluid.create();
            check(!RenderpearlTerrainAccel.isVanillaFlowingFluid(customFluid),
                "WaterFluid subclass must fail exact-class guard");
            FluidState customFs = new FluidState(
                customFluid,
                new net.minecraft.world.level.block.state.properties.Property<?>[0],
                new Comparable<?>[0]
            );
            FluidStateModelSet customModelSet = new FluidStateModelSet(Map.of(customFluid, waterModel), waterModel);
            MockWorld wCustom = new MockWorld();
            RenderpearlTerrainAccel.RegionBlockCache customRbc = new RenderpearlTerrainAccel.RegionBlockCache();
            wCustom.populateCache(customRbc, ox, oy, oz);
            RenderpearlTerrainAccel.FastLightCache customFlc = new RenderpearlTerrainAccel.FastLightCache();
            customFlc.enabled = true;
            customFlc.anchorForSection(wCustom, customRbc.baseX, customRbc.baseY, customRbc.baseZ);
            BlockPos customPos = new BlockPos(wx, wy, wz);
            int customIdx = ((ly + 2) * 20 + (lz + 2)) * 20 + (lx + 2);
            List<EmittedFluidQuad> expCustom = new ArrayList<>();
            new FluidRenderer(customModelSet).tesselate(wCustom, customPos,
                (layer, x, y, z, q, tint, shade, light) ->
                    expCustom.add(new EmittedFluidQuad(layer, x, y, z, q, tint, shade, light)),
                Blocks.AIR.defaultBlockState(), customFs);
            List<EmittedFluidQuad> actCustom = new ArrayList<>();
            RenderpearlTerrainAccel.tesselateFluidFast(
                RenderpearlTerrainAccel.compileContextForTest(),
                customModelSet, wCustom, customRbc, customFlc, customPos, new BlockPos.MutableBlockPos(),
                wx, wy, wz, lx, ly, lz, customIdx,
                (layer, x, y, z, q, tint, shade, light) ->
                    actCustom.add(new EmittedFluidQuad(layer, x, y, z, q, tint, shade, light)),
                Blocks.AIR.defaultBlockState(), customFs, true
            );
            check(actCustom.size() == expCustom.size() && !actCustom.isEmpty(),
                "custom fluid quad count matches vanilla");
            check(actCustom.get(0).quad.packedUV0() == expCustom.get(0).quad.packedUV0()
                && actCustom.get(0).quad.packedUV1() == expCustom.get(0).quad.packedUV1()
                && actCustom.get(0).quad.packedUV2() == expCustom.get(0).quad.packedUV2()
                && actCustom.get(0).quad.packedUV3() == expCustom.get(0).quad.packedUV3(),
                "custom fluid uses overridden getFlow() flowing UVs");

            // Case 14: FluidStateModelSet change (resource reload) clears FluidQuadCache and emits updated UVs.
            Material.Baked stillReloaded = new Material.Baked(FakeSprite.of(0.5f, 0.75f, 0.5f, 0.75f), false);
            FluidModel waterReloaded = new FluidModel(ChunkSectionLayer.TRANSLUCENT, stillReloaded, flowing, overlay, null);
            FluidStateModelSet reloadedSet = new FluidStateModelSet(Map.of(Fluids.WATER, waterReloaded), waterReloaded);
            List<EmittedFluidQuad> oceanReloaded = assertFluidParity(
                "ocean_reloaded_model_set", reloadedSet, wOcean, ox, oy, oz, lx, ly, lz);
            check(oceanReloaded.get(0).quad != oceanA.get(0).quad
                && oceanReloaded.get(0).quad.packedUV0() != oceanA.get(0).quad.packedUV0(),
                "modelSet change invalidates cached fluid quads and emits new atlas UVs");

            // Case 15: Biome tint blending preserves per-block tint while still reusing canonical BakedQuad.
            BlockTintSource posTint = new BlockTintSource() {
                @Override public int color(BlockState state) { return 0x3F76E4; }
                @Override public int colorInWorld(BlockState state, BlockAndTintGetter level, BlockPos pos) {
                    return 0xFF000000 | ((pos.getX() * 17) & 0xFF) << 16 | ((pos.getZ() * 31) & 0xFF);
                }
            };
            FluidModel tintedWater = new FluidModel(ChunkSectionLayer.TRANSLUCENT, still, flowing, overlay, posTint);
            FluidStateModelSet tintedSet = new FluidStateModelSet(Map.of(Fluids.WATER, tintedWater), tintedWater);
            List<EmittedFluidQuad> tintA = assertFluidParity("biome_tint_A", tintedSet, wOcean, ox, oy, oz, lx, ly, lz);
            List<EmittedFluidQuad> tintB = assertFluidParity("biome_tint_B", tintedSet, wOcean, ox, oy, oz, lx + 1, ly, lz);
            check(tintA.get(0).tint != tintB.get(0).tint, "adjacent blocks have distinct biome tints");
            check(tintA.get(0).quad == tintB.get(0).quad && tintA.get(1).quad == tintB.get(1).quad,
                "distinct biome tints still reuse exact canonical BakedQuad instances");
        }
    }

    private static void testIssue3971UniformAirRowSkipPure() {
        byte[] ids = new byte[4096];
        byte[] flags = new byte[256];
        int airFlag = RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_AIR;
        int[] nonAirFlags = {
            RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_SOLID,
            RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_FLUID,
            RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_BE,
            RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_MODEL,
        };

        // 1. Palette with no air IDs never skips (including all-0 and all-255 rows).
        Arrays.fill(flags, (byte) RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_SOLID);
        Arrays.fill(ids, 0, 16, (byte) 0);
        Arrays.fill(ids, 4080, 4096, (byte) 255);
        check(!RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(ids, flags, 0), "i3971: no-air pid 0");
        check(!RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(ids, flags, 4080), "i3971: no-air pid 255");

        // 2. Uniform air rows for unsigned IDs across 0..255 (including 128 and 255 sign boundary),
        //    at rowBase = 0, 2048, and 4080, with non-air neighbors and single-cell breaks at x=0..15.
        int[] airIds = { 0, 1, 7, 127, 128, 255 };
        int[] bases = { 0, 2048, 4080 };
        for (int aid : airIds) {
            int solidId = (aid == 2) ? 3 : 2;
            Arrays.fill(flags, (byte) 0);
            flags[aid] = (byte) airFlag;
            flags[solidId] = (byte) nonAirFlags[aid & 3];
            Arrays.fill(ids, (byte) solidId);
            for (int base : bases) {
                Arrays.fill(ids, base, base + 16, (byte) aid);
                check(RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(ids, flags, base),
                    "i3971: uniform air pid=" + aid + " base=" + base);
                for (int x = 0; x < 16; x++) {
                    ids[base + x] = (byte) solidId;
                    check(!RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(ids, flags, base),
                        "i3971: single non-air pid=" + aid + " base=" + base + " x=" + x);
                    ids[base + x] = (byte) aid;
                }
                Arrays.fill(ids, base, base + 16, (byte) solidId);
            }
        }

        // 3. Alternating distinct air IDs return false (handled by scalar air check).
        Arrays.fill(flags, (byte) 0);
        flags[0] = (byte) airFlag;
        flags[255] = (byte) airFlag;
        for (int x = 0; x < 16; x++) {
            ids[x] = (byte) ((x & 1) == 0 ? 0 : 255);
        }
        check(!RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(ids, flags, 0),
            "i3971: alternating air IDs 0/255 not marked uniform");

        // 4. Ordered Z -> Y -> X non-air dispatch parity across 200 randomized sections.
        Random rng = new Random(0x3971_2641L);
        int[] outScalar = new int[4096];
        int[] outSkip = new int[4096];
        for (int t = 0; t < 200; t++) {
            Arrays.fill(flags, (byte) 0);
            int a0 = rng.nextInt(256);
            int a1 = rng.nextInt(256);
            boolean hasAir = (t % 10) != 0;
            for (int p = 0; p < 256; p++) {
                flags[p] = (byte) nonAirFlags[p & 3];
            }
            if (hasAir) {
                flags[a0] = (byte) airFlag;
                flags[a1] = (byte) airFlag;
            }
            for (int row = 0; row < 256; row++) {
                int base = row << 4;
                int mode = rng.nextInt(5);
                if (mode == 0) {
                    Arrays.fill(ids, base, base + 16, (byte) a0);
                } else if (mode == 1) {
                    Arrays.fill(ids, base, base + 16, (byte) a1);
                } else if (mode == 2) {
                    Arrays.fill(ids, base, base + 16, (byte) a0);
                    ids[base + rng.nextInt(16)] = (byte) rng.nextInt(256);
                } else if (mode == 3) {
                    for (int x = 0; x < 16; x++) ids[base + x] = (byte) (rng.nextBoolean() ? a0 : a1);
                } else {
                    for (int x = 0; x < 16; x++) ids[base + x] = (byte) rng.nextInt(256);
                }
            }
            int ns = 0;
            int nk = 0;
            for (int z = 0; z < 16; z++) {
                int czOff = z << 4;
                for (int y = 0; y < 16; y++) {
                    int base = (y << 8) | czOff;
                    for (int x = 0; x < 16; x++) {
                        int ci = base | x;
                        int pid = ids[ci] & 0xFF;
                        int pf = flags[pid] & 0xFF;
                        if ((pf & airFlag) == 0) outScalar[ns++] = (ci << 16) | (pid << 8) | pf;
                    }
                    if (RenderpearlTerrainAccel.RegionBlockCache.isUniformAirRow(ids, flags, base)) {
                        continue;
                    }
                    for (int x = 0; x < 16; x++) {
                        int ci = base | x;
                        int pid = ids[ci] & 0xFF;
                        int pf = flags[pid] & 0xFF;
                        if ((pf & airFlag) == 0) outSkip[nk++] = (ci << 16) | (pid << 8) | pf;
                    }
                }
            }
            check(ns == nk && Arrays.equals(outScalar, 0, ns, outSkip, 0, nk),
                "i3971: ordered dispatch parity mismatch on trial " + t);
        }
    }

    /** Suite entrypoint invoked by {@code build-core.sh} and {@code build-core.ps1}. */
    public static void main(String[] args) throws Exception {
        testBitUnpacking();
        testFastLightCacheAnchoringAndAoMismatch();
        testTryCompileSectionFastGatingPure();
        testFluidQuadCachePureAndOverflow();
        testFastVisGraphPure();
        testIssue3971UniformAirRowSkipPure();
        if (hasRuntimeClasspath()) {
            BootstrapRunner.runAll();
            System.out.println("[SectionCompilerFastTest] PASS (" + checks + " checks, full runtime)");
        } else {
            System.out.println("[SectionCompilerFastTest] PASS (" + checks + " pure checks; skipped Bootstrap runtime on slim CP)");
        }
    }
}
