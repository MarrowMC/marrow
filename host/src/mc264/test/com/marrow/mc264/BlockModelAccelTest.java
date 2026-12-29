package com.marrow.mc264;

import com.marrow.hostcore.Mc264TerrainHooks.ModelRendererAccess;
import com.marrow.hostcore.Mc264TerrainHooks.RegionAccess;
import com.mojang.blaze3d.vertex.QuadInstance;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.SimpleModelWrapper;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.joml.Vector3f;

/**
 * Focused unit and vanilla-parity tests for {@link BlockModelAccel}:
 * <ol>
 *   <li>Slim-18-JAR-safe pure checks: {@code extractSingleVariantMeta} validation (exact
 *       {@link SingleVariant} + {@link SimpleModelWrapper}, empty/subset/unculled/tinted models,
 *       rejection of {@link WeightedVariants}, {@link SingleVariant} subclasses, and custom
 *       {@link BlockStateModelPart} implementations), {@link BlockModelAccel.ThreadScratch} epoch
 *       invalidation, bare-Marrow gating, and {@code cull == false} fast path.</li>
 *   <li>Full MC {@code 26.4.1} runtime parity checks (when full runtime CP is present):
 *       exhaustive {@code shouldRenderFaceFast} vs {@link Block#shouldRenderFace} across solid
 *       cubes, glass/stained glass/ice/slime/honey/leaves/iron bars/glass panes/mangrove roots/
 *       powder snow/barriers, stairs/slabs/fences/walls/trapdoors/snow layers; bit-exact
 *       tessellation parity against vanilla {@link ModelBlockRenderer#tesselateBlock} for AO and
 *       flat lighting, emissive blocks, offset blocks (tall grass/flowers), tinted and multi-tint
 *       blocks, boundary cells ({@code lx/ly/lz == 0 || 15}) and interior palette cells,
 *       exception safety of {@link TerrainMaterialClassifier} scope, and resource-reload epoch
 *       invalidation.</li>
 * </ol>
 */
public final class BlockModelAccelTest {
    private static int checks;

    private BlockModelAccelTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static boolean hasRuntimeClasspath() {
        ClassLoader cl = BlockModelAccelTest.class.getClassLoader();
        return cl != null
            && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("io/netty/handler/codec/ByteToMessageDecoder.class") != null;
    }

    private static BakedQuad makeQuad(Direction dir, float plane, float uMin, float uMax, float vMin, float vMax, int tintIndex) {
        Vector3f p0, p1, p2, p3;
        switch (dir) {
            case DOWN -> {
                p0 = new Vector3f(uMin, plane, vMin);
                p1 = new Vector3f(uMax, plane, vMin);
                p2 = new Vector3f(uMax, plane, vMax);
                p3 = new Vector3f(uMin, plane, vMax);
            }
            case UP -> {
                p0 = new Vector3f(uMin, plane, vMin);
                p1 = new Vector3f(uMin, plane, vMax);
                p2 = new Vector3f(uMax, plane, vMax);
                p3 = new Vector3f(uMax, plane, vMin);
            }
            case NORTH -> {
                p0 = new Vector3f(uMax, vMax, plane);
                p1 = new Vector3f(uMax, vMin, plane);
                p2 = new Vector3f(uMin, vMin, plane);
                p3 = new Vector3f(uMin, vMax, plane);
            }
            case SOUTH -> {
                p0 = new Vector3f(uMin, vMax, plane);
                p1 = new Vector3f(uMin, vMin, plane);
                p2 = new Vector3f(uMax, vMin, plane);
                p3 = new Vector3f(uMax, vMax, plane);
            }
            case WEST -> {
                p0 = new Vector3f(plane, vMax, uMin);
                p1 = new Vector3f(plane, vMin, uMin);
                p2 = new Vector3f(plane, vMin, uMax);
                p3 = new Vector3f(plane, vMax, uMax);
            }
            case EAST -> {
                p0 = new Vector3f(plane, vMax, uMax);
                p1 = new Vector3f(plane, vMin, uMax);
                p2 = new Vector3f(plane, vMin, uMin);
                p3 = new Vector3f(plane, vMax, uMin);
            }
            default -> throw new AssertionError(dir);
        }
        BakedQuad.MaterialInfo mat = new BakedQuad.MaterialInfo(
            null, ChunkSectionLayer.SOLID, null, null, null, tintIndex, null, 0
        );
        return new BakedQuad(p0, p1, p2, p3, 0L, 0L, 0L, 0L, dir, mat);
    }

    private static SingleVariant buildCubeModel(boolean ao, int tintIndex) {
        QuadCollection.Builder b = new QuadCollection.Builder();
        for (Direction d : Direction.values()) {
            float plane = (d == Direction.UP || d == Direction.SOUTH || d == Direction.EAST) ? 1.0f : 0.0f;
            b.addCulledFace(d, makeQuad(d, plane, 0.0f, 1.0f, 0.0f, 1.0f, tintIndex));
        }
        return new SingleVariant(new SimpleModelWrapper(b.build(), ao, null));
    }

    private static final class CustomSingleVariant extends SingleVariant {
        CustomSingleVariant(BlockStateModelPart part) {
            super(part);
        }
    }

    private static final class CustomPart implements BlockStateModelPart {
        @Override public List<BakedQuad> getQuads(Direction dir) { return List.of(); }
        @Override public boolean useAmbientOcclusion() { return true; }
        @Override public Material.Baked particleMaterial() { return null; }
        @Override public int materialFlags() { return 0; }
    }

    // -------------------------------------------------------------------------
    // Part A: Pure slim-18-JAR-safe checks (no Bootstrap / SLF4J)
    // -------------------------------------------------------------------------

    private static void testExtractSingleVariantMetaPure() {
        ArrayList<BlockStateModelPart> scratchParts = new ArrayList<>(4);

        // SingleVariantMeta invariants (pure, zero MC clinit).
        BlockModelAccel.SingleVariantMeta mEmpty = new BlockModelAccel.SingleVariantMeta(
            true, 0, new BakedQuad[6][], null, null, false
        );
        check(mEmpty.empty && mEmpty.useAmbientOcclusion && !mEmpty.hasAnyTintedQuad,
            "empty SingleVariantMeta invariants");
        BakedQuad[][] oneDir = new BakedQuad[6][];
        oneDir[1] = new BakedQuad[1];
        BlockModelAccel.SingleVariantMeta mNonEmpty = new BlockModelAccel.SingleVariantMeta(
            false, 1 << 1, oneDir, null, null, true
        );
        check(!mNonEmpty.empty && !mNonEmpty.useAmbientOcclusion && mNonEmpty.hasAnyTintedQuad,
            "non-empty SingleVariantMeta invariants");

        // Rejections that do not trigger Direction/SimpleModelWrapper <clinit>.
        check(BlockModelAccel.extractSingleVariantMeta(null, null, scratchParts) == null, "null model rejected");
        SingleVariant subCls = new CustomSingleVariant(new CustomPart());
        check(BlockModelAccel.extractSingleVariantMeta(subCls, null, scratchParts) == null,
            "SingleVariant subclass rejected");
        SingleVariant customPartModel = new SingleVariant(new CustomPart());
        check(BlockModelAccel.extractSingleVariantMeta(customPartModel, null, scratchParts) == null,
            "custom BlockStateModelPart rejected");
        check(scratchParts.isEmpty(), "scratchParts cleared after rejected extract");
    }

    private static void testEpochInvalidationAndGatingPure() {
        BlockModelAccel.ThreadScratch scratch = new BlockModelAccel.ThreadScratch();
        int ep0 = BlockModelAccel.currentCacheEpoch();
        scratch.ensureEpoch();
        check(scratch.localEpoch == ep0, "ThreadScratch syncs to current cacheEpoch");
        SingleVariant dummySv = new SingleVariant(new CustomPart());
        BlockModelAccel.SingleVariantMeta dummyMeta = new BlockModelAccel.SingleVariantMeta(
            true, 0, new BakedQuad[6][], null, null, false
        );
        scratch.lastModel = dummySv;
        scratch.lastMeta = dummyMeta;
        scratch.svCache.put(dummySv, dummyMeta);

        BlockModelAccel.invalidateCaches();
        check(BlockModelAccel.currentCacheEpoch() != ep0, "invalidateCaches bumps epoch");
        scratch.ensureEpoch();
        check(scratch.lastModel == null && scratch.lastMeta == null && scratch.svCache.isEmpty(),
            "ensureEpoch clears ThreadScratch caches on epoch bump");

        // Gating: bare Marrow (terrainRebuildEnabled == false) must return false / -1.
        boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            RenderpearlTerrainAccel.terrainRebuildEnabled = false;
            check(!BlockModelAccel.tryTesselateBlockFast(null, null, 0f, 0f, 0f, null, null, null, dummySv, 0L),
                "bare Marrow tryTesselateBlockFast -> false");
            check(BlockModelAccel.tryShouldRenderFaceFast(false, null, null, null, null) == -1,
                "bare Marrow tryShouldRenderFaceFast -> -1");

            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            if (!RenderpearlTerrainAccel.DISABLE_FAST_MODEL_CULL) {
                check(BlockModelAccel.tryShouldRenderFaceFast(false, null, null, null, null) == 1,
                    "cull == false fast path returns 1");
                check(BlockModelAccel.tryShouldRenderFaceFast(true, null, null, null, null) == -1,
                    "null getter returns -1 fallback");
                check(!BlockModelAccel.tryTesselateBlockFast(null, null, 0f, 0f, 0f, null, null, null, dummySv, 0L),
                    "null renderer/args returns false fallback");
            }
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
        }
    }

    // -------------------------------------------------------------------------
    // Part B: Full MC 26.4.1 runtime parity checks (requires Bootstrap)
    // -------------------------------------------------------------------------

    private static final class RuntimeRunner {
        private static final Direction[] DIRS = Direction.values();

        private record EmittedQuad(
            float ox, float oy, float oz,
            BakedQuad quad,
            int color,
            int l0, int l1, int l2, int l3,
            short b0, short b1, short b2, short b3,
            int matTag
        ) {}

        /**
         * Test harness subclass mirroring the exact {@link ModelRendererAccess} fields injected
         * onto {@link ModelBlockRenderer} at runtime by {@code Mc264TerrainHooks}.
         */
        private static final class InstrumentedModelBlockRenderer extends ModelBlockRenderer implements ModelRendererAccess {
            final BlockModelLighter testLighter = new BlockModelLighter();
            final QuadInstance testQi = new QuadInstance();
            final BlockPos.MutableBlockPos testScratchPos = new BlockPos.MutableBlockPos();
            final boolean testAo;
            final boolean testCull;
            final BlockColors testColors;

            InstrumentedModelBlockRenderer(boolean ao, boolean cull, BlockColors colors) {
                super(ao, cull, colors);
                this.testAo = ao;
                this.testCull = cull;
                this.testColors = colors;
            }

            @Override public Object marrow$lighter() { return testLighter; }
            @Override public boolean marrow$ambientOcclusion() { return testAo; }
            @Override public boolean marrow$cull() { return testCull; }
            @Override public Object marrow$blockColors() { return testColors; }
            @Override public Object marrow$quadInstance() { return testQi; }
            @Override public Object marrow$scratchPos() { return testScratchPos; }
        }

        private static final class MockWorld implements BlockAndTintGetter, RegionAccess {
            final Map<BlockPos, BlockState> blocks = new HashMap<>();
            final Map<BlockPos, Integer> blockLights = new HashMap<>();
            final Map<BlockPos, Integer> skyLights = new HashMap<>();
            Object regionCache;

            void set(int x, int y, int z, BlockState bs) {
                blocks.put(new BlockPos(x, y, z), bs);
            }

            void setLight(int x, int y, int z, int block, int sky) {
                BlockPos p = new BlockPos(x, y, z);
                blockLights.put(p, block);
                skyLights.put(p, sky);
            }

            void populateCacheFallback(RenderpearlTerrainAccel.RegionBlockCache rbc, int ox, int oy, int oz) {
                rbc.originX = ox;
                rbc.originY = oy;
                rbc.originZ = oz;
                rbc.baseX = ox - 2;
                rbc.baseY = oy - 2;
                rbc.baseZ = oz - 2;
                rbc.centerMode = RenderpearlTerrainAccel.RegionBlockCache.MODE_FALLBACK;
                rbc.stamp++;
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

            void populateCachePalette(RenderpearlTerrainAccel.RegionBlockCache rbc, int ox, int oy, int oz) {
                populateCacheFallback(rbc, ox, oy, oz);
                Map<BlockState, Integer> palMap = new HashMap<>();
                int nextPid = 0;
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            BlockState bs = getBlockState(new BlockPos(ox + x, oy + y, oz + z));
                            Integer pid = palMap.get(bs);
                            if (pid == null) {
                                pid = nextPid++;
                                palMap.put(bs, pid);
                                rbc.palTable[pid] = bs;
                                int f = 0;
                                if (bs.isAir()) {
                                    f = RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_AIR;
                                } else {
                                    if (bs.isSolidRender()) f |= RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_SOLID;
                                    if (bs.getRenderShape() == net.minecraft.world.level.block.RenderShape.MODEL) {
                                        f |= RenderpearlTerrainAccel.RegionBlockCache.PAL_FLAG_MODEL;
                                    }
                                }
                                rbc.palFlags[pid] = (byte) f;
                            }
                            rbc.centerIds[(y << 8) | (z << 4) | x] = (byte) pid.intValue();
                        }
                    }
                }
                rbc.palSize = nextPid;
                rbc.centerMode = RenderpearlTerrainAccel.RegionBlockCache.MODE_PALETTE;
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
                    ? skyLights.getOrDefault(pos, 11)
                    : blockLights.getOrDefault(pos, 5);
            }

            @Override public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }
            @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
                return 0xFF000000 | (((pos.getX() * 31 + pos.getZ() * 17) & 0xFFFFFF));
            }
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

        static void runAll() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            testExtractSingleVariantMetaFull();
            testShouldRenderFaceParityMatrix();
            testSingleVariantTessellationParity();
            testBoundaryAndInteriorPaletteParity();
            testMultiTintAndExceptionSafety();
            testResourceReloadInvalidation();
        }

        private static void testExtractSingleVariantMetaFull() {
            RandomSource rng = RandomSource.createThreadLocalInstance(0L);
            ArrayList<BlockStateModelPart> scratchParts = new ArrayList<>(4);

            SingleVariant cube = buildCubeModel(true, -1);
            BlockModelAccel.SingleVariantMeta mCube = BlockModelAccel.extractSingleVariantMeta(cube, rng, scratchParts);
            check(mCube != null, "exact SingleVariant(SimpleModelWrapper) extracted");
            check(mCube.useAmbientOcclusion, "cube AO flag preserved");
            check(mCube.nonEmptyDirMask == 0x3F, "cube has all 6 directional bits set");
            check(mCube.unculledQuads == null, "cube has no unculled quads");
            check(!mCube.hasAnyTintedQuad, "cube untinted");
            check(!mCube.empty, "cube non-empty");

            QuadCollection.Builder sub = new QuadCollection.Builder();
            sub.addCulledFace(Direction.UP, makeQuad(Direction.UP, 1.0f, 0.0f, 1.0f, 0.0f, 1.0f, 0));
            sub.addCulledFace(Direction.NORTH, makeQuad(Direction.NORTH, 0.0f, 0.0f, 1.0f, 0.0f, 0.5f, -1));
            sub.addUnculledFace(makeQuad(Direction.EAST, 0.5f, 0.0f, 1.0f, 0.0f, 1.0f, 1));
            SingleVariant partial = new SingleVariant(new SimpleModelWrapper(sub.build(), false, null));
            BlockModelAccel.SingleVariantMeta mPart = BlockModelAccel.extractSingleVariantMeta(partial, rng, scratchParts);
            check(mPart != null && !mPart.useAmbientOcclusion && mPart.hasAnyTintedQuad,
                "partial SingleVariant extracted");
            int expectedMask = (1 << Direction.UP.ordinal()) | (1 << Direction.NORTH.ordinal());
            check(mPart.nonEmptyDirMask == expectedMask, "partial dir mask exact");
            check(mPart.dirQuads[Direction.DOWN.ordinal()] == null, "empty dir slot is null");
            check(mPart.unculledQuads != null && mPart.unculledQuads.length == 1, "unculled quad captured");
            check((mPart.unculledShapeFlags[0] & RenderpearlTerrainAccel.QUAD_FLAG_CUBIC_NEEDS_COLLISION) != 0,
                "inset full unculled quad flagged CUBIC_NEEDS_COLLISION");

            SingleVariant emptyModel = new SingleVariant(new SimpleModelWrapper(QuadCollection.EMPTY, true, null));
            BlockModelAccel.SingleVariantMeta mEmpty = BlockModelAccel.extractSingleVariantMeta(emptyModel, rng, scratchParts);
            check(mEmpty != null && mEmpty.empty, "empty SingleVariant marked empty");

            WeightedVariants weighted = new WeightedVariants(WeightedList.of(emptyModel));
            check(BlockModelAccel.extractSingleVariantMeta(weighted, rng, scratchParts) == null,
                "WeightedVariants rejected");
        }

        private static void testShouldRenderFaceParityMatrix() {
            List<BlockState> states = List.of(
                Blocks.AIR.defaultBlockState(),
                Blocks.STONE.defaultBlockState(),
                Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.GLOWSTONE.defaultBlockState(),
                Blocks.GLASS.defaultBlockState(),
                Blocks.STAINED_GLASS.white().defaultBlockState(),
                Blocks.STAINED_GLASS.red().defaultBlockState(),
                Blocks.TINTED_GLASS.defaultBlockState(),
                Blocks.ICE.defaultBlockState(),
                Blocks.SLIME_BLOCK.defaultBlockState(),
                Blocks.HONEY_BLOCK.defaultBlockState(),
                Blocks.BARRIER.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState(),
                Blocks.SPRUCE_LEAVES.defaultBlockState(),
                Blocks.IRON_BARS.defaultBlockState(),
                Blocks.GLASS_PANE.defaultBlockState(),
                Blocks.MANGROVE_ROOTS.defaultBlockState(),
                Blocks.POWDER_SNOW.defaultBlockState(),
                Blocks.WATER.defaultBlockState(),
                Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH).setValue(StairBlock.HALF, Half.BOTTOM),
                Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST).setValue(StairBlock.HALF, Half.TOP),
                Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP),
                Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.COBBLESTONE_WALL.defaultBlockState(),
                Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, false).setValue(TrapDoorBlock.HALF, Half.BOTTOM),
                Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true).setValue(TrapDoorBlock.HALF, Half.TOP),
                Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 1),
                Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4),
                Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 8),
                Blocks.CARPET.white().defaultBlockState(),
                Blocks.SHORT_GRASS.defaultBlockState(),
                Blocks.POPPY.defaultBlockState()
            );

            BlockModelAccel.ThreadScratch scratch = new BlockModelAccel.ThreadScratch();
            for (boolean cutoutLeaves : new boolean[] { true, false }) {
                LeavesBlock.setCutoutLeaves(cutoutLeaves);
                // Run two passes: pass 0 exercises cold ShapePairCache misses, pass 1 exercises hot hits.
                for (int pass = 0; pass < 2; pass++) {
                    for (BlockState a : states) {
                        for (BlockState b : states) {
                            for (int d = 0; d < 6; d++) {
                                Direction dir = DIRS[d];
                                boolean expected = Block.shouldRenderFace(a, b, dir);
                                boolean actual = BlockModelAccel.shouldRenderFaceFast(a, b, dir, d, scratch);
                                check(actual == expected,
                                    "shouldRenderFaceFast mismatch cutout=" + cutoutLeaves + " pass=" + pass
                                        + " state=" + a + " neighbor=" + b + " dir=" + dir
                                        + " got=" + actual + " exp=" + expected);
                            }
                        }
                    }
                }
            }
            LeavesBlock.setCutoutLeaves(true);
        }

        private static List<EmittedQuad> runVanilla(
            boolean ao, boolean cull, BlockColors colors,
            MockWorld world, BlockPos pos, BlockState state, BlockStateModel model,
            float x, float y, float z
        ) {
            List<EmittedQuad> out = new ArrayList<>();
            ModelBlockRenderer mbr = new ModelBlockRenderer(ao, cull, colors);
            int prev = TerrainMaterialClassifier.beginBlock(world, pos, state);
            try {
                mbr.tesselateBlock((ox, oy, oz, quad, qi) -> out.add(new EmittedQuad(
                    ox, oy, oz, quad, qi.getColor(),
                    qi.getLightCoords(0), qi.getLightCoords(1), qi.getLightCoords(2), qi.getLightCoords(3),
                    qi.getBrightness(0), qi.getBrightness(1), qi.getBrightness(2), qi.getBrightness(3),
                    TerrainMaterialClassifier.resolveQuadTag(quad)
                )), x, y, z, world, pos, state, model, 0L);
            } finally {
                TerrainMaterialClassifier.endBlock(prev);
            }
            return out;
        }

        private static List<EmittedQuad> runFastViaHook(
            boolean ao, boolean cull, BlockColors colors,
            MockWorld world, BlockPos pos, BlockState state, BlockStateModel model,
            float x, float y, float z
        ) {
            List<EmittedQuad> out = new ArrayList<>();
            InstrumentedModelBlockRenderer mbr = new InstrumentedModelBlockRenderer(ao, cull, colors);
            boolean handled = BlockModelAccel.tryTesselateBlockFast(
                mbr, (ox, oy, oz, quad, qi) -> out.add(new EmittedQuad(
                    ox, oy, oz, quad, qi.getColor(),
                    qi.getLightCoords(0), qi.getLightCoords(1), qi.getLightCoords(2), qi.getLightCoords(3),
                    qi.getBrightness(0), qi.getBrightness(1), qi.getBrightness(2), qi.getBrightness(3),
                    TerrainMaterialClassifier.resolveQuadTag(quad)
                )), x, y, z, world, pos, state, model, 0L
            );
            check(handled, "tryTesselateBlockFast handled SingleVariant for " + state);
            return out;
        }

        private static void assertQuadsEqual(String label, List<EmittedQuad> actual, List<EmittedQuad> expected) {
            check(actual.size() == expected.size(),
                label + ": quad count got=" + actual.size() + " exp=" + expected.size());
            for (int i = 0; i < expected.size(); i++) {
                EmittedQuad a = actual.get(i);
                EmittedQuad e = expected.get(i);
                check(Float.compare(a.ox, e.ox) == 0 && Float.compare(a.oy, e.oy) == 0 && Float.compare(a.oz, e.oz) == 0,
                    label + " quad[" + i + "] offset mismatch: got=(" + a.ox + "," + a.oy + "," + a.oz
                        + ") exp=(" + e.ox + "," + e.oy + "," + e.oz + ")");
                check(a.quad == e.quad, label + " quad[" + i + "] BakedQuad identity mismatch");
                check(a.color == e.color, label + " quad[" + i + "] color got=" + a.color + " exp=" + e.color);
                check(a.l0 == e.l0 && a.l1 == e.l1 && a.l2 == e.l2 && a.l3 == e.l3,
                    label + " quad[" + i + "] light mismatch: got=" + a + " exp=" + e);
                check(a.b0 == e.b0 && a.b1 == e.b1 && a.b2 == e.b2 && a.b3 == e.b3,
                    label + " quad[" + i + "] brightness mismatch: got=" + a + " exp=" + e);
                check(a.matTag == e.matTag,
                    label + " quad[" + i + "] material tag got=" + a.matTag + " exp=" + e.matTag);
            }
        }

        private static void testSingleVariantTessellationParity() {
            boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
            try {
                RenderpearlTerrainAccel.terrainRebuildEnabled = true;
                BlockColors colors = BlockColors.createDefault();

                MockWorld world = new MockWorld();
                int ox = 32, oy = 64, oz = -16;
                Random rng = new Random(0x2641BEEFL);
                for (int dy = -2; dy < 18; dy++) {
                    for (int dz = -2; dz < 18; dz++) {
                        for (int dx = -2; dx < 18; dx++) {
                            world.setLight(ox + dx, oy + dy, oz + dz, rng.nextInt(16), rng.nextInt(16));
                        }
                    }
                }

                // Build a diverse neighborhood around (ox+5, oy+5, oz+5).
                int px = ox + 5, py = oy + 5, pz = oz + 5;
                BlockPos pos = new BlockPos(px, py, pz);
                world.set(px - 1, py, pz, Blocks.STONE.defaultBlockState());
                world.set(px + 1, py, pz, Blocks.GLASS.defaultBlockState());
                world.set(px, py - 1, pz, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
                world.set(px, py + 1, pz, Blocks.OAK_LEAVES.defaultBlockState());
                world.set(px, py, pz - 1, Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.SOUTH));
                world.set(px, py, pz + 1, Blocks.AIR.defaultBlockState());

                SingleVariant cubeAoUntinted = buildCubeModel(true, -1);
                SingleVariant cubeAoTinted = buildCubeModel(true, 0);
                SingleVariant cubeFlat = buildCubeModel(false, -1);

                // Cross + inset unculled model (for flowers / grass / torches).
                QuadCollection.Builder crossB = new QuadCollection.Builder();
                crossB.addUnculledFace(makeQuad(Direction.NORTH, 0.5f, 0.1f, 0.9f, 0.0f, 0.8f, 0));
                crossB.addUnculledFace(makeQuad(Direction.SOUTH, 0.5f, 0.1f, 0.9f, 0.0f, 0.8f, 0));
                crossB.addUnculledFace(makeQuad(Direction.UP, 1.0f, 0.0f, 1.0f, 0.0f, 1.0f, -1));
                SingleVariant crossModel = new SingleVariant(new SimpleModelWrapper(crossB.build(), false, null));

                BlockState[] testStates = {
                    Blocks.OAK_PLANKS.defaultBlockState(),
                    Blocks.GLOWSTONE.defaultBlockState(),
                    Blocks.GLASS.defaultBlockState(),
                    Blocks.OAK_LEAVES.defaultBlockState(),
                    Blocks.GRASS_BLOCK.defaultBlockState(),
                    Blocks.SHORT_GRASS.defaultBlockState(),
                    Blocks.POPPY.defaultBlockState(),
                    Blocks.TORCH.defaultBlockState(),
                    Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH),
                    Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                };
                SingleVariant[] testModels = {
                    cubeAoUntinted, cubeAoUntinted, cubeAoUntinted, cubeAoTinted,
                    cubeAoTinted, crossModel, crossModel, crossModel, cubeFlat, cubeAoUntinted
                };

                RenderpearlTerrainAccel.RegionBlockCache rbc = new RenderpearlTerrainAccel.RegionBlockCache();
                RenderpearlTerrainAccel.FastLightCache flc = new RenderpearlTerrainAccel.FastLightCache();
                RenderpearlTerrainAccel.CompileContext ctx = RenderpearlTerrainAccel.currentCompileContext();

                for (boolean cutoutLeaves : new boolean[] { true, false }) {
                    LeavesBlock.setCutoutLeaves(cutoutLeaves);
                    for (int i = 0; i < testStates.length; i++) {
                        BlockState bs = testStates[i];
                        SingleVariant model = testModels[i];
                        world.set(px, py, pz, bs);
                        world.populateCacheFallback(rbc, ox, oy, oz);
                        flc.enabled = true;
                        flc.anchorForSection(world, rbc.baseX, rbc.baseY, rbc.baseZ);
                        ctx.activeLightCache = flc;
                        try {
                            for (boolean ao : new boolean[] { true, false }) {
                                for (boolean cull : new boolean[] { true, false }) {
                                    List<EmittedQuad> exp = runVanilla(ao, cull, colors, world, pos, bs, model, 5f, 5f, 5f);
                                    List<EmittedQuad> act = runFastViaHook(ao, cull, colors, world, pos, bs, model, 5f, 5f, 5f);
                                    assertQuadsEqual("sv[" + bs + "] ao=" + ao + " cull=" + cull + " cut=" + cutoutLeaves, act, exp);
                                }
                            }
                        } finally {
                            ctx.activeLightCache = null;
                        }
                    }
                }
                LeavesBlock.setCutoutLeaves(true);
            } finally {
                RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
            }
        }

        private static void testBoundaryAndInteriorPaletteParity() {
            boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
            try {
                RenderpearlTerrainAccel.terrainRebuildEnabled = true;
                BlockColors colors = BlockColors.createDefault();
                MockWorld world = new MockWorld();
                int ox = -48, oy = 0, oz = 64;

                Random rng = new Random(0xC0FFEE2641L);
                BlockState[] palettePool = {
                    Blocks.AIR.defaultBlockState(),
                    Blocks.STONE.defaultBlockState(),
                    Blocks.GLASS.defaultBlockState(),
                    Blocks.OAK_LEAVES.defaultBlockState(),
                    Blocks.GLOWSTONE.defaultBlockState(),
                    Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                };
                for (int dy = -2; dy < 18; dy++) {
                    for (int dz = -2; dz < 18; dz++) {
                        for (int dx = -2; dx < 18; dx++) {
                            world.set(ox + dx, oy + dy, oz + dz, palettePool[rng.nextInt(palettePool.length)]);
                            world.setLight(ox + dx, oy + dy, oz + dz, rng.nextInt(16), rng.nextInt(16));
                        }
                    }
                }

                RenderpearlTerrainAccel.RegionBlockCache rbc = new RenderpearlTerrainAccel.RegionBlockCache();
                world.populateCachePalette(rbc, ox, oy, oz);
                RenderpearlTerrainAccel.FastLightCache flc = new RenderpearlTerrainAccel.FastLightCache();
                flc.enabled = true;
                flc.anchorForSection(world, rbc.baseX, rbc.baseY, rbc.baseZ);
                RenderpearlTerrainAccel.CompileContext ctx = RenderpearlTerrainAccel.currentCompileContext();

                SingleVariant cube = buildCubeModel(true, 0);
                BlockModelAccel.SingleVariantMeta meta = BlockModelAccel.extractSingleVariantMeta(
                    cube, ctx.scratchRandom, ctx.scratchParts
                );
                check(meta != null, "meta extracted for boundary test");

                // Test boundary corners, edges, faces (lx/ly/lz == 0 || 15) and interior cells.
                int[][] coords = {
                    { 0, 0, 0 }, { 15, 0, 0 }, { 0, 15, 0 }, { 0, 0, 15 },
                    { 15, 15, 15 }, { 0, 7, 8 }, { 15, 7, 8 }, { 7, 0, 8 },
                    { 7, 15, 8 }, { 7, 8, 0 }, { 7, 8, 15 }, { 1, 1, 1 },
                    { 7, 7, 7 }, { 14, 14, 14 }
                };

                for (boolean ao : new boolean[] { true, false }) {
                    InstrumentedModelBlockRenderer fastMbr = new InstrumentedModelBlockRenderer(ao, true, colors);
                    for (int[] c : coords) {
                        int lx = c[0], ly = c[1], lz = c[2];
                        int wx = ox + lx, wy = oy + ly, wz = oz + lz;
                        BlockPos pos = new BlockPos(wx, wy, wz);
                        BlockState bs = world.getBlockState(pos);
                        if (bs.isAir()) {
                            bs = Blocks.OAK_LEAVES.defaultBlockState();
                            world.set(wx, wy, wz, bs);
                            world.populateCachePalette(rbc, ox, oy, oz);
                        }
                        boolean interior = lx > 0 && lx < 15 && ly > 0 && ly < 15 && lz > 0 && lz < 15;
                        int idx = ((ly + 2) * 20 + (lz + 2)) * 20 + (lx + 2);
                        int cIdx = (ly << 8) | (lz << 4) | lx;

                        List<EmittedQuad> exp = runVanilla(ao, true, colors, world, pos, bs, cube, lx, ly, lz);
                        List<EmittedQuad> act = new ArrayList<>();
                        BlockModelAccel.tesselateSingleVariantCore(
                            fastMbr,
                            (qx, qy, qz, quad, qi) -> act.add(new EmittedQuad(
                                qx, qy, qz, quad, qi.getColor(),
                                qi.getLightCoords(0), qi.getLightCoords(1), qi.getLightCoords(2), qi.getLightCoords(3),
                                qi.getBrightness(0), qi.getBrightness(1), qi.getBrightness(2), qi.getBrightness(3),
                                TerrainMaterialClassifier.resolveQuadTag(quad)
                            )),
                            lx, ly, lz, world, rbc, flc, idx, cIdx, interior,
                            wx, wy, wz, pos, bs, meta, ctx.modelScratch
                        );
                        assertQuadsEqual("cell(" + lx + "," + ly + "," + lz + ") ao=" + ao + " int=" + interior, act, exp);
                    }
                }

                // Verify ModelBlockRenderer subclasses fall back to overridden tesselateBlock
                // rather than bypassing it via tesselateSectionSingleVariant.
                int[] subclassDelegated = { 0 };
                ModelBlockRenderer subclassMbr = new ModelBlockRenderer(true, true, colors) {
                    @Override
                    public void tesselateBlock(
                        net.minecraft.client.renderer.block.BlockQuadOutput out, float x, float y, float z,
                        BlockAndTintGetter g, BlockPos p, BlockState st, BlockStateModel m, long seed
                    ) {
                        subclassDelegated[0]++;
                    }
                };
                BlockModelAccel.tesselateSectionSingleVariant(
                    subclassMbr, (qx, qy, qz, quad, qi) -> {},
                    0, 0, 0, world, rbc, flc, (2 * 20 + 2) * 20 + 2, 0, false,
                    ox, oy, oz, new BlockPos(ox, oy, oz), Blocks.STONE.defaultBlockState(), cube, meta, ctx
                );
                check(subclassDelegated[0] == 1, "ModelBlockRenderer subclass delegates to tesselateBlock");

                // Verify malformed tintIndex < -1 falls back cleanly (extractSingleVariantMeta -> null).
                BakedQuad badTintDir = makeQuad(Direction.UP, 1.0f, 0.0f, 1.0f, 0.0f, 1.0f, -2);
                QuadCollection badTintQc = new QuadCollection.Builder().addCulledFace(Direction.UP, badTintDir).build();
                SingleVariant badTintSv = new SingleVariant(new SimpleModelWrapper(badTintQc, true, null));
                check(
                    BlockModelAccel.extractSingleVariantMeta(badTintSv, ctx.scratchRandom, ctx.scratchParts) == null,
                    "directional quad with tintIndex < -1 rejected"
                );
                BakedQuad badTintUnc = makeQuad(Direction.NORTH, 0.0f, 0.0f, 1.0f, 0.0f, 1.0f, -3);
                QuadCollection badTintUncQc = new QuadCollection.Builder().addUnculledFace(badTintUnc).build();
                SingleVariant badTintUncSv = new SingleVariant(new SimpleModelWrapper(badTintUncQc, true, null));
                check(
                    BlockModelAccel.extractSingleVariantMeta(badTintUncSv, ctx.scratchRandom, ctx.scratchParts) == null,
                    "unculled quad with tintIndex < -1 rejected"
                );
            } finally {
                RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
            }
        }

        private static void testMultiTintAndExceptionSafety() {
            boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
            try {
                RenderpearlTerrainAccel.terrainRebuildEnabled = true;

                int[] callCounts = new int[4];
                BlockTintSource s0 = new BlockTintSource() {
                    @Override public int color(BlockState st) { return 0xFF112233; }
                    @Override public int colorInWorld(BlockState st, BlockAndTintGetter g, BlockPos p) {
                        callCounts[0]++;
                        return 0xFF112233;
                    }
                };
                BlockTintSource s1 = new BlockTintSource() {
                    @Override public int color(BlockState st) { return 0xFF445566; }
                    @Override public int colorInWorld(BlockState st, BlockAndTintGetter g, BlockPos p) {
                        callCounts[1]++;
                        return 0xFF445566;
                    }
                };
                BlockTintSource s2 = new BlockTintSource() {
                    @Override public int color(BlockState st) { return 0xFF778899; }
                    @Override public int colorInWorld(BlockState st, BlockAndTintGetter g, BlockPos p) {
                        callCounts[2]++;
                        return 0xFF778899;
                    }
                };
                BlockColors customColors = new BlockColors();
                customColors.register(List.of(s0, s1, s2), Blocks.OAK_PLANKS);

                QuadCollection.Builder qb = new QuadCollection.Builder();
                qb.addCulledFace(Direction.DOWN, makeQuad(Direction.DOWN, 0.0f, 0f, 1f, 0f, 1f, 0));
                qb.addCulledFace(Direction.UP, makeQuad(Direction.UP, 1.0f, 0f, 1f, 0f, 1f, 0));
                qb.addCulledFace(Direction.NORTH, makeQuad(Direction.NORTH, 0.0f, 0f, 1f, 0f, 1f, 1));
                qb.addCulledFace(Direction.SOUTH, makeQuad(Direction.SOUTH, 1.0f, 0f, 1f, 0f, 1f, 2));
                qb.addCulledFace(Direction.WEST, makeQuad(Direction.WEST, 0.0f, 0f, 1f, 0f, 1f, 5)); // out of range -> -1
                qb.addCulledFace(Direction.EAST, makeQuad(Direction.EAST, 1.0f, 0f, 1f, 0f, 1f, -1)); // untinted -> -1
                qb.addUnculledFace(makeQuad(Direction.UP, 0.5f, 0f, 1f, 0f, 1f, 2)); // cached hit on index 2
                SingleVariant multiTintModel = new SingleVariant(new SimpleModelWrapper(qb.build(), true, null));

                MockWorld world = new MockWorld();
                BlockPos pos = new BlockPos(10, 64, 10);
                BlockState planks = Blocks.OAK_PLANKS.defaultBlockState();
                world.set(10, 64, 10, planks);

                for (boolean ao : new boolean[] { true, false }) {
                    Arrays.fill(callCounts, 0);
                    List<EmittedQuad> exp = runVanilla(ao, true, customColors, world, pos, planks, multiTintModel, 0f, 0f, 0f);
                    int[] expCalls = callCounts.clone();

                    Arrays.fill(callCounts, 0);
                    List<EmittedQuad> act = runFastViaHook(ao, true, customColors, world, pos, planks, multiTintModel, 0f, 0f, 0f);
                    assertQuadsEqual("multiTint ao=" + ao, act, exp);
                    check(Arrays.equals(callCounts, expCalls),
                        "tint source evaluated once per index (ao=" + ao + "): got=" + Arrays.toString(callCounts)
                            + " exp=" + Arrays.toString(expCalls));
                }

                // Exception safety: throwing inside BlockQuadOutput must restore TerrainMaterialClassifier tag.
                int beforeTag = TerrainMaterialClassifier.currentTag();
                InstrumentedModelBlockRenderer mbr = new InstrumentedModelBlockRenderer(true, true, customColors);
                BlockState poppy = Blocks.POPPY.defaultBlockState();
                world.set(10, 64, 10, poppy);
                boolean caught = false;
                try {
                    BlockModelAccel.tryTesselateBlockFast(
                        mbr, (qx, qy, qz, quad, qi) -> {
                            check(TerrainMaterialClassifier.unpackMaterial(TerrainMaterialClassifier.currentTag())
                                == TerrainMaterialClassifier.MAT_FLOWER, "flower tag active inside output callback");
                            throw new RuntimeException("boom");
                        },
                        0f, 0f, 0f, world, pos, poppy, multiTintModel, 0L
                    );
                } catch (RuntimeException expected) {
                    caught = "boom".equals(expected.getMessage());
                }
                check(caught, "exception propagated cleanly");
                check(TerrainMaterialClassifier.currentTag() == beforeTag,
                    "TerrainMaterialClassifier tag restored after exception");
            } finally {
                RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
            }
        }

        private static void testResourceReloadInvalidation() {
            int ep0 = BlockModelAccel.currentCacheEpoch();
            RenderpearlTerrainAccel.onLevelReset();
            int ep1 = BlockModelAccel.currentCacheEpoch();
            check(ep1 != ep0, "RenderpearlTerrainAccel.onLevelReset bumps BlockModelAccel epoch");

            RenderpearlTerrainAccel.CompileContext ctx = RenderpearlTerrainAccel.currentCompileContext();
            SingleVariant cube = buildCubeModel(true, -1);
            BlockModelAccel.SingleVariantMeta m1 = ctx.modelScratch.getOrExtract(cube, ctx.scratchRandom, ctx.scratchParts);
            RenderpearlTerrainAccel.onLevelReset();
            BlockModelAccel.SingleVariantMeta m2 = ctx.modelScratch.getOrExtract(cube, ctx.scratchRandom, ctx.scratchParts);
            check(m1 != null && m2 != null && m1 != m2, "onLevelReset invalidates cached SingleVariantMeta");

            // #3866: distinct BlockStates sharing one SingleVariant reuse one immutable SingleVariantMeta.
            var noteStates = net.minecraft.world.level.block.Blocks.NOTE_BLOCK.getStateDefinition().getPossibleStates();
            SingleVariant shared = buildCubeModel(true, -1);
            SingleVariant other = buildCubeModel(false, 0);
            SingleVariant custom = new SingleVariant(new CustomPart());
            var map = new java.util.IdentityHashMap<net.minecraft.world.level.block.state.BlockState,
                net.minecraft.client.renderer.block.dispatch.BlockStateModel>();
            for (int i = 0; i < 25; i++) map.put(noteStates.get(i), shared);
            map.put(noteStates.get(25), other);
            map.put(noteStates.get(26), custom);
            var set1 = new net.minecraft.client.renderer.block.BlockStateModelSet(map, shared);
            var wctx = new RenderpearlTerrainAccel.CompileContext();
            var entries = new java.util.IdentityHashMap<Object, Boolean>();
            var first = wctx.getModelEntry(set1, true, noteStates.get(0));
            check(first.singleVariantMeta != null, "i3866: shared meta extracted");
            entries.put(first, Boolean.TRUE);
            for (int i = 1; i < 25; i++) {
                var ei = wctx.getModelEntry(set1, true, noteStates.get(i));
                entries.put(ei, Boolean.TRUE);
                check(ei.singleVariantMeta == first.singleVariantMeta, "i3866: state " + i + " shares SingleVariantMeta");
            }
            check(entries.size() == 25, "i3866: 25 distinct ModelEntry objects");
            var eOther = wctx.getModelEntry(set1, true, noteStates.get(25));
            check(eOther.singleVariantMeta != null && eOther.singleVariantMeta != first.singleVariantMeta,
                "i3866: distinct SingleVariant gets distinct meta");
            check(wctx.getModelEntry(set1, true, noteStates.get(26)).singleVariantMeta == null,
                "i3866: custom part stays null");
            var eCutout = wctx.getModelEntry(set1, false, noteStates.get(0));
            check(eCutout != first && eCutout.singleVariantMeta == first.singleVariantMeta,
                "i3866: cutout toggle refreshes ModelEntry while reusing meta on same modelSet");
            var set2 = new net.minecraft.client.renderer.block.BlockStateModelSet(map, shared);
            var eSwap = wctx.getModelEntry(set2, false, noteStates.get(0));
            check(eSwap.singleVariantMeta != null && eSwap.singleVariantMeta != first.singleVariantMeta,
                "i3866: modelSet swap invalidates shared meta");
            RenderpearlTerrainAccel.onLevelReset();
            var eEpoch = wctx.getModelEntry(set2, false, noteStates.get(1));
            check(eEpoch.singleVariantMeta != null && eEpoch.singleVariantMeta != eSwap.singleVariantMeta,
                "i3866: epoch bump invalidates shared meta on miss");
        }
    }

    /** Suite entrypoint invoked by {@code build-core.sh} and {@code build-core.ps1}. */
    public static void main(String[] args) {
        testExtractSingleVariantMetaPure();
        testEpochInvalidationAndGatingPure();
        if (hasRuntimeClasspath()) {
            RuntimeRunner.runAll();
            System.out.println("[BlockModelAccelTest] PASS (" + checks + " checks, full runtime)");
        } else {
            System.out.println("[BlockModelAccelTest] PASS (" + checks + " pure checks; skipped Bootstrap runtime on slim CP)");
        }
    }
}
