package com.marrow.mc264;

import com.marrow.hostcore.Mc264LightAccelHooks.LightStateHolder;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTaskDispatcher;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.util.thread.ConsecutiveExecutor;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/**
 * Verifies {@link LightAccelState} defaults/kill-switches on a compile-only classpath and,
 * when full Minecraft runtime dependencies are present, checks bit-exact parity of
 * {@link LightAccelRuntime#findLowestSourceBelow} (toggling {@code lightAccel = false} when
 * calling vanilla so {@code -javaagent} runs never compare the hook against itself) and, when
 * {@code HostCoreAgent} is attached, {@link ThreadedLevelLightEngine} coalescing, barriers,
 * ordering, and {@code close()} cleanup against a vanilla {@link LevelLightEngine}.
 */
public final class LightAccelParityTest {
    private static int checks;

    private LightAccelParityTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = LightAccelParityTest.class.getClassLoader();
        return cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null;
    }

    private static void testCompileOnlyStateAndClassload() {
        if (!LightAccelState.FORCE) {
            check(!LightAccelState.lightAccel, "lightAccel defaults to false");
        }
        Set<String> disabled = LightAccelState.parseDisableSet("light_sky_height, LIGHT_THREADED , ");
        check(disabled.equals(Set.of("light_sky_height", "light_threaded")),
            "parseDisableSet normalizes tokens");
        check(LightAccelState.parseDisableSet("").isEmpty(), "empty disable set");
        check(LightAccelState.parseDisableSet(null).isEmpty(), "null disable set");
        check(LightAccelRuntime.MAX_COALESCED_PER_BATCH == 2048, "slice cap is 2048");
        check(LightAccelRuntime.MAX_PENDING_BLOCKS == 65_536, "pending cap is 65536");
        LightAccelState.resetStats();
        check(LightAccelState.statsSummary().contains("skyHeight("), "statsSummary includes skyHeight");
        check(LightAccelState.statsSummary().contains("threaded("), "statsSummary includes threaded");

        // Compile-only ChunkBucket dedup, negative/extreme Y round-trip, linear->bitset promotion,
        // multi-section extraSecBits, pool recycling, and post-flush byChunk re-seeding (A -> B -> flush -> A -> B -> A).
        LightAccelRuntime.ThreadedState st = new LightAccelRuntime.ThreadedState();
        LightAccelRuntime.ChunkBucket b = st.borrowBucket(-3, 5, 0L);
        int[] testYs = { -2048, -64, -1, 0, 15, 16, 64, 319, 2047 };
        for (int i = 0; i < testYs.length; i++) {
            int y = testYs[i];
            int lx = i & 15;
            int lz = (i * 3) & 15;
            int lk = ((y & 0xFFF) << 8) | (lz << 4) | lx;
            int secIdx = ((y & 15) << 8) | (lz << 4) | lx;
            check(b.add(lk, y >> 4, secIdx, st), "linear add unique y=" + y);
            check(!b.add(lk, y >> 4, secIdx, st), "linear dedup duplicate y=" + y);
        }
        check(b.firstSecBits == null, "stays in linear mode below 16 entries");
        for (int i = 0; i < 40; i++) {
            int y = (i % 2 == 0) ? (-64 + (i % 16)) : (304 + (i % 16));
            int lx = (i + 1) & 15;
            int lz = (i * 5) & 15;
            int lk = ((y & 0xFFF) << 8) | (lz << 4) | lx;
            int secIdx = ((y & 15) << 8) | (lz << 4) | lx;
            b.add(lk, y >> 4, secIdx, st);
            check(!b.add(lk, y >> 4, secIdx, st), "bitset dedup duplicate i=" + i);
        }
        check(b.firstSecBits != null && b.extraSecBits != null, "promoted to multi-section bitsets");
        LightAccelRuntime.FlushedChunk fc = b.detachAndRecycleBitsets(st);
        check(fc.cx == -3 && fc.cz == 5 && fc.size >= testYs.length, "detached FlushedChunk preserves coords/size");
        for (int i = 0; i < testYs.length; i++) {
            int k = fc.keys[i];
            check(((k << 12) >> 20) == testYs[i], "sign-extended Y round-trip for y=" + testYs[i]);
            check((k & 15) == (i & 15), "lx round-trip");
            check(((k >>> 4) & 15) == ((i * 3) & 15), "lz round-trip");
        }
        check(st.bitsetPoolSize > 0, "recycled bitsets into pool on detach");
        st.returnBucket(b);
        check(st.bucketPoolSize == 1, "recycled bucket into pool");

        // Regression: after clearing a non-null byChunk map, A -> B -> A must reuse A's bucket (no duplicate).
        LightAccelRuntime.ChunkBucket a1 = st.getOrCreateBucket(1, 2, 101L);
        LightAccelRuntime.ChunkBucket b1 = st.getOrCreateBucket(3, 4, 202L);
        check(a1 != b1 && st.activeCount == 2 && st.byChunk != null, "first multi-chunk wave populates byChunk");
        st.active[0] = null;
        st.active[1] = null;
        st.activeCount = 0;
        st.lastBucket = null;
        st.lastChunkKey = Long.MIN_VALUE;
        st.byChunk.clear();
        LightAccelRuntime.ChunkBucket a2 = st.getOrCreateBucket(1, 2, 101L);
        LightAccelRuntime.ChunkBucket b2 = st.getOrCreateBucket(3, 4, 202L);
        LightAccelRuntime.ChunkBucket a2Again = st.getOrCreateBucket(1, 2, 101L);
        check(a2 != b2 && a2Again == a2 && st.activeCount == 2, "post-flush A -> B -> A reuses active[0] bucket");
    }

    private static final class BootstrapRunner {
        private static final int MIN_Y = -64;
        private static final int HEIGHT = 384;

        private static final LevelHeightAccessor OVERWORLD_HEIGHT = new LevelHeightAccessor() {
            @Override public int getHeight() { return HEIGHT; }
            @Override public int getMinY() { return MIN_Y; }
        };

        static boolean run() throws Throwable {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            MethodHandles.Lookup l =
                MethodHandles.privateLookupIn(ChunkSkyLightSources.class, MethodHandles.lookup());
            MethodHandle vanillaFindLowest = l.findVirtual(
                ChunkSkyLightSources.class,
                "findLowestSourceBelow",
                MethodType.methodType(int.class, BlockGetter.class, BlockPos.class, BlockState.class)
            );

            PalettedContainerFactory factory = createMinimalFactory();
            ProtoChunk chunk = new ProtoChunk(
                new ChunkPos(0, 0), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, (BlendingData) null);

            BlockState air = Blocks.AIR.defaultBlockState();
            BlockState caveAir = Blocks.CAVE_AIR.defaultBlockState();
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState glass = Blocks.GLASS.defaultBlockState();
            BlockState water = Blocks.WATER.defaultBlockState();
            BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState();
            BlockState topSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
            BlockState botSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
            BlockState topStair = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.TOP);
            BlockState botStair = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.BOTTOM);
            BlockState[] palette = {
                air, air, air, air, air, stone, glass, water, leaves, topSlab, botSlab, topStair, botStair
            };

            Random rng = new Random(0x5EED_2641L);
            LevelChunkSection[] sections = chunk.getSections();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    if (x == 0 && z == 0) {
                        // All-air column with CAVE_AIR inside the [128, 240) air-only band.
                        setBlock(chunk, sections, x, 160, z, caveAir);
                        continue;
                    }
                    if (x == 1 && z == 0) {
                        setBlock(chunk, sections, x, 250, z, stone);
                        setBlock(chunk, sections, x, -60, z, topSlab);
                        continue;
                    }
                    if (x == 2 && z == 0) {
                        setBlock(chunk, sections, x, 16, z, botSlab);
                        setBlock(chunk, sections, x, 15, z, topSlab);
                        continue;
                    }
                    if (x == 3 && z == 0) {
                        // Bottom slab directly above an empty air section (y=240 above [128,240)).
                        setBlock(chunk, sections, x, 240, z, botSlab);
                        continue;
                    }
                    if (x == 4 && z == 0) {
                        // Bottom slab at exact MIN_Y (-64), directly above minYMinus1 (-65).
                        setBlock(chunk, sections, x, MIN_Y, z, botSlab);
                        continue;
                    }
                    int sparseBands = 1 + rng.nextInt(4);
                    for (int b = 0; b < sparseBands; b++) {
                        int y = rng.nextBoolean() ? (MIN_Y + rng.nextInt(192)) : (240 + rng.nextInt(80));
                        BlockState st = palette[rng.nextInt(palette.length)];
                        if (st != air) {
                            setBlock(chunk, sections, x, y, z, st);
                        }
                    }
                }
            }

            ChunkSkyLightSources sources = new ChunkSkyLightSources(OVERWORLD_HEIGHT);
            sources.fillFrom(chunk);
            int minYMinus1 = MIN_Y - 1;

            boolean prevEnabled = LightAccelState.lightAccel;
            try {
                BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
                int[] probeYs = { 320, 319, 251, 240, 128, 65, 64, 17, 16, 0, -48, -63, -64 };
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        for (int y : probeYs) {
                            mp.set(x, y, z);
                            BlockState startState = chunk.getBlockState(mp);
                            // Disable hook so vanillaFindLowest always executes unmodified vanilla code.
                            LightAccelState.lightAccel = false;
                            int expected = (int) vanillaFindLowest.invokeExact(
                                sources, (BlockGetter) chunk, (BlockPos) mp, startState);
                            LightAccelState.lightAccel = true;
                            int actual = LightAccelRuntime.findLowestSourceBelow(
                                minYMinus1, chunk, mp, startState);
                            check(actual == expected,
                                "findLowestSourceBelow mismatch at (" + x + "," + y + "," + z
                                    + "): expected=" + expected + " actual=" + actual);
                        }
                    }
                }

                // Sentinel checks: disabled, null args, MIN_VALUE minY.
                LightAccelState.lightAccel = false;
                mp.set(0, 319, 0);
                check(LightAccelRuntime.findLowestSourceBelow(minYMinus1, chunk, mp, air) == Integer.MIN_VALUE,
                    "disabled hook returns MIN_VALUE");
                LightAccelState.lightAccel = true;
                check(LightAccelRuntime.findLowestSourceBelow(Integer.MIN_VALUE, chunk, mp, air) == Integer.MIN_VALUE,
                    "MIN_VALUE minY falls through");
                check(LightAccelRuntime.findLowestSourceBelow(minYMinus1, chunk, null, air) == Integer.MIN_VALUE,
                    "null startPos falls through");
                check(LightAccelRuntime.findLowestSourceBelow(minYMinus1, chunk, mp, null) == Integer.MIN_VALUE,
                    "null startState falls through");

                if (LightStateHolder.class.isAssignableFrom(ThreadedLevelLightEngine.class)) {
                    testThreadedCoalescingAndBarriers(factory);
                    return true;
                }
                return false;
            } finally {
                LightAccelState.lightAccel = prevEnabled;
            }
        }

        private static void testThreadedCoalescingAndBarriers(PalettedContainerFactory factory) throws Exception {
            ProtoChunk[] vanChunks = new ProtoChunk[9];
            ProtoChunk[] optChunks = new ProtoChunk[9];
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState torch = Blocks.TORCH.defaultBlockState();
            BlockState glowstone = Blocks.GLOWSTONE.defaultBlockState();
            BlockState air = Blocks.AIR.defaultBlockState();
            for (int i = 0; i < 9; i++) {
                int cx = (i % 3) - 1;
                int cz = (i / 3) - 1;
                vanChunks[i] = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                optChunks[i] = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        setBlock(vanChunks[i], vanChunks[i].getSections(), x, 64, z, stone);
                        setBlock(optChunks[i], optChunks[i].getSections(), x, 64, z, stone);
                    }
                }
                vanChunks[i].initializeLightSources();
                optChunks[i].initializeLightSources();
            }

            LevelLightEngine van = new LevelLightEngine(makeChunkGetter(vanChunks), true, true);
            for (int i = 0; i < 9; i++) {
                ChunkPos cp = vanChunks[i].getPos();
                for (int sy = -4; sy < 20; sy++) {
                    van.updateSectionStatus(SectionPos.of(cp, sy), vanChunks[i].getSection(sy + 4).hasOnlyAir());
                }
                van.setLightEnabled(cp, true);
                van.propagateLightSources(cp);
            }
            van.runLightUpdates();

            ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "light-parity-worker");
                t.setDaemon(true);
                return t;
            });
            try {
                ConsecutiveExecutor exec = new ConsecutiveExecutor(pool, "light-parity");
                ChunkTaskDispatcher dispatcher = new ChunkTaskDispatcher(exec, pool);
                ChunkMap stubChunkMap = allocateStubChunkMap();
                ThreadedLevelLightEngine opt =
                    new ThreadedLevelLightEngine(makeChunkGetter(optChunks), stubChunkMap, true, exec, dispatcher);

                LightAccelState.lightAccel = true;
                for (int i = 0; i < 9; i++) {
                    ChunkPos cp = optChunks[i].getPos();
                    for (int sy = -4; sy < 20; sy++) {
                        opt.updateSectionStatus(SectionPos.of(cp, sy), optChunks[i].getSection(sy + 4).hasOnlyAir());
                    }
                    opt.setLightEnabled(cp, true);
                    opt.propagateLightSources(cp);
                }
                // Immediately enqueue a checkBlock right after setLightEnabled (without draining first)
                // to verify no priority inversion ahead of chunk-priority setLightEnabled.
                setBlock(vanChunks[4], vanChunks[4].getSections(), 8, 65, 8, glowstone);
                setBlock(optChunks[4], optChunks[4].getSections(), 8, 65, 8, glowstone);
                van.checkBlock(new BlockPos(8, 65, 8));
                opt.checkBlock(new BlockPos(8, 65, 8));
                check(LightAccelRuntime.pendingCountForTest(opt) == 1, "checkBlock buffered before flush");
                van.runLightUpdates();
                drainThreaded(opt);
                check(LightAccelRuntime.pendingCountForTest(opt) == 0, "pending cleared after drain");

                // Burst > 2048 unique checkBlock edits (forcing multi-slice batching + dedup) + mid-burst barrier.
                Random rng = new Random(0xBEEF_2641L);
                BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
                for (int n = 0; n < 2400; n++) {
                    int x = (n % 48) - 16;
                    int z = ((n / 48) % 48) - 16;
                    int y = 65 + (n / (48 * 48));
                    BlockState st = (n % 7 == 0) ? glowstone : (n % 5 == 0) ? torch : (n % 3 == 0) ? stone : air;
                    int idx = ((z >> 4) + 1) * 3 + ((x >> 4) + 1);
                    setBlock(vanChunks[idx], vanChunks[idx].getSections(), x & 15, y, z & 15, st);
                    setBlock(optChunks[idx], optChunks[idx].getSections(), x & 15, y, z & 15, st);
                    mp.set(x, y, z);
                    vanChunks[idx].getSkyLightSources().update(vanChunks[idx], x & 15, y, z & 15);
                    optChunks[idx].getSkyLightSources().update(optChunks[idx], x & 15, y, z & 15);
                    van.checkBlock(mp);
                    opt.checkBlock(mp);
                    if (n % 4 == 0) {
                        opt.checkBlock(mp);
                    }
                }
                opt.tryScheduleUpdate();
                check(LightAccelRuntime.pendingCountForTest(opt) == 0, "tryScheduleUpdate flushes pending");

                for (int n = 0; n < 400; n++) {
                    int x = rng.nextInt(48) - 16;
                    int z = rng.nextInt(48) - 16;
                    int y = (n % 8 == 0) ? (-64 + (n % 16)) : (68 + (n % 16));
                    BlockState st = (n % 5 == 0) ? glowstone : (n % 3 == 0) ? stone : air;
                    int idx = ((z >> 4) + 1) * 3 + ((x >> 4) + 1);
                    setBlock(vanChunks[idx], vanChunks[idx].getSections(), x & 15, y, z & 15, st);
                    setBlock(optChunks[idx], optChunks[idx].getSections(), x & 15, y, z & 15, st);
                    mp.set(x, y, z);
                    vanChunks[idx].getSkyLightSources().update(vanChunks[idx], x & 15, y, z & 15);
                    optChunks[idx].getSkyLightSources().update(optChunks[idx], x & 15, y, z & 15);
                    van.checkBlock(mp);
                    opt.checkBlock(mp);
                    if (n == 200) {
                        SectionPos sp = SectionPos.of(0, 5, 0);
                        van.updateSectionStatus(sp, false);
                        opt.updateSectionStatus(sp, false);
                        check(LightAccelRuntime.pendingCountForTest(opt) == 0, "barrier flushes pending");
                    }
                }
                van.runLightUpdates();
                drainThreaded(opt);

                for (int y = -64; y <= -48; y++) {
                    for (int z = -16; z < 32; z++) {
                        for (int x = -16; x < 32; x++) {
                            mp.set(x, y, z);
                            int vb = van.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                            int ob = opt.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                            check(vb == ob, "neg-y block light mismatch at " + mp + ": van=" + vb + " opt=" + ob);
                            int vs = van.getLayerListener(LightLayer.SKY).getLightValue(mp);
                            int os = opt.getLayerListener(LightLayer.SKY).getLightValue(mp);
                            check(vs == os, "neg-y sky light mismatch at " + mp + ": van=" + vs + " opt=" + os);
                        }
                    }
                }
                for (int y = 56; y <= 92; y++) {
                    for (int z = -16; z < 32; z++) {
                        for (int x = -16; x < 32; x++) {
                            mp.set(x, y, z);
                            int vb = van.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                            int ob = opt.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                            check(vb == ob, "block light mismatch at " + mp + ": van=" + vb + " opt=" + ob);
                            int vs = van.getLayerListener(LightLayer.SKY).getLightValue(mp);
                            int os = opt.getLayerListener(LightLayer.SKY).getLightValue(mp);
                            check(vs == os, "sky light mismatch at " + mp + ": van=" + vs + " opt=" + os);
                        }
                    }
                }

                // close() clears any remaining buffered positions without throwing.
                opt.checkBlock(new BlockPos(0, 70, 0));
                check(LightAccelRuntime.pendingCountForTest(opt) == 1, "buffered before close");
                opt.close();
                check(LightAccelRuntime.pendingCountForTest(opt) == 0, "close clears pending");
                dispatcher.close();
                exec.close();
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
        }

        private static final class StubChunkMap extends ChunkMap {
            StubChunkMap() {
                super(null, null, null, null, null, null, null, null, null, null, 0, false);
            }

            @Override
            protected IntSupplier getChunkQueueLevel(long chunkPos) {
                return () -> 33;
            }
        }

        private static ChunkMap allocateStubChunkMap() throws Exception {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);
            return (ChunkMap) alloc.invoke(unsafe, StubChunkMap.class);
        }

        private static LightChunkGetter makeChunkGetter(ProtoChunk[] chunks) {
            return new LightChunkGetter() {
                @Override
                public LightChunk getChunkForLighting(int cx, int cz) {
                    if (cx < -1 || cx > 1 || cz < -1 || cz > 1) return null;
                    return chunks[(cz + 1) * 3 + (cx + 1)];
                }

                @Override
                public BlockGetter getLevel() {
                    return new BlockGetter() {
                        @Override public BlockEntity getBlockEntity(BlockPos p) { return null; }
                        @Override public BlockState getBlockState(BlockPos p) {
                            int cx = p.getX() >> 4, cz = p.getZ() >> 4;
                            if (cx < -1 || cx > 1 || cz < -1 || cz > 1) return Blocks.AIR.defaultBlockState();
                            return chunks[(cz + 1) * 3 + (cx + 1)].getBlockState(p);
                        }
                        @Override public FluidState getFluidState(BlockPos p) { return getBlockState(p).getFluidState(); }
                        @Override public int getHeight() { return HEIGHT; }
                        @Override public int getMinY() { return MIN_Y; }
                    };
                }
            };
        }

        private static void drainThreaded(ThreadedLevelLightEngine opt) throws Exception {
            List<CompletableFuture<?>> futures = new ArrayList<>(9);
            for (int cz = -1; cz <= 1; cz++) {
                for (int cx = -1; cx <= 1; cx++) {
                    futures.add(opt.waitForPendingTasks(cx, cz));
                }
            }
            CompletableFuture<Void> all = CompletableFuture.allOf(futures.toArray(CompletableFuture<?>[]::new));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (!all.isDone()) {
                opt.tryScheduleUpdate();
                if (System.nanoTime() > deadline) {
                    throw new AssertionError("Timed out draining ThreadedLevelLightEngine");
                }
                Thread.sleep(1);
            }
            all.join();
        }

        private static void setBlock(
            ProtoChunk chunk, LevelChunkSection[] sections, int lx, int y, int lz, BlockState state
        ) {
            int si = (y >> 4) - chunk.getMinSectionY();
            sections[si].setBlockState(lx, y & 15, lz, state, false);
        }

        private static PalettedContainerFactory createMinimalFactory() {
            Strategy<BlockState> blockStrategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
            Holder<Biome> dummyBiome = Holder.direct(null);
            IdMap<Holder<Biome>> biomeIdMap = new IdMap<>() {
                @Override public int getId(Holder<Biome> v) { return 0; }
                @Override public Holder<Biome> byId(int id) { return dummyBiome; }
                @Override public int size() { return 1; }
                @Override public Iterator<Holder<Biome>> iterator() {
                    return Collections.singletonList(dummyBiome).iterator();
                }
            };
            Strategy<Holder<Biome>> biomeStrategy = Strategy.createForBiomes(biomeIdMap);
            return new PalettedContainerFactory(
                blockStrategy, Blocks.AIR.defaultBlockState(), null,
                dummyBiome, biomeStrategy, null, biomeStrategy, null);
        }
    }

    public static void main(String[] args) throws Throwable {
        testCompileOnlyStateAndClassload();
        if (hasBootstrapRuntimeDeps()) {
            boolean threaded = BootstrapRunner.run();
            System.out.println("[LightAccelParityTest] PASS (" + checks
                + " checks, bootstrap=true, agentThreaded=" + threaded + ")");
        } else {
            System.out.println("[LightAccelParityTest] PASS (" + checks + " checks, bootstrap=false)");
        }
    }
}
