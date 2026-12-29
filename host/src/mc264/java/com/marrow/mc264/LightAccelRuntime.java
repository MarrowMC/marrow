package com.marrow.mc264;

import com.marrow.hostcore.Mc264LightAccelHooks.BlockStorageMapBridge;
import com.marrow.hostcore.Mc264LightAccelHooks.CowStateHolder;
import com.marrow.hostcore.Mc264LightAccelHooks.LightEngineBridge;
import com.marrow.hostcore.Mc264LightAccelHooks.LightStateHolder;
import com.marrow.hostcore.Mc264LightAccelHooks.LightStorageBridge;
import com.marrow.hostcore.Mc264LightAccelHooks.SkyStorageMapBridge;
import com.marrow.hostcore.Mc264WorldgenAccelHooks.PackBridge;
import com.marrow.mc264.CompactDataLayers.CompactDataLayer;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Runtime callbacks for {@link com.marrow.hostcore.Mc264LightAccelHooks} on Minecraft {@code 26.4.1}.
 *
 * <p>Implements two behavior-exact, default-off lighting tick optimizations with zero reflection,
 * zero {@code MethodHandle}/{@code VarHandle} lookups, and zero client-only references:
 * <ol>
 *   <li>Air-section skipping in {@code ChunkSkyLightSources.findLowestSourceBelow}, skipping
 *       empty 16-block {@code hasOnlyAir()} sections while preserving exact boundary edge
 *       occlusion checks against the block above.</li>
 *   <li>Packed {@code long} {@code checkBlock} coalescing in {@code ThreadedLevelLightEngine},
 *       flushing per-chunk {@code PRE_UPDATE} slices (capped at {@link #MAX_COALESCED_PER_BATCH})
 *       through vanilla's own {@code addTask(cx, cz, PRE_UPDATE, task)} chunk-priority queue
 *       before {@code tryScheduleUpdate()} and every chunk/section lifecycle transition (so
 *       vanilla {@code ChunkTaskDispatcher} priority and FIFO ordering are preserved with zero
 *       priority inversion), plus {@code ObjectArrayList.removeElements} draining in
 *       {@code runUpdate()}.</li>
 * </ol>
 */
public final class LightAccelRuntime {

    /** Maximum coalesced {@code checkBlock} positions per submitted {@code PRE_UPDATE} slice. */
    static final int MAX_COALESCED_PER_BATCH = 2048;

    /** Hard cap on buffered {@code checkBlock} positions per engine before an eager flush. */
    static final int MAX_PENDING_BLOCKS = 65_536;

    /** Matches {@code ThreadedLevelLightEngine.DEFAULT_BATCH_SIZE} in {@code 26.4.1}. */
    private static final int VANILLA_TASK_BATCH_SIZE = 1000;
    private static final int[] DX = { 0, 0, 0, 0, -1, 1 };
    private static final int[] DY = { -1, 1, 0, 0, 0, 0 };
    private static final int[] DZ = { 0, 0, -1, 1, 0, 0 };
    private static final int[] DLI = { -256, 256, -16, 16, -1, 1 };
    private static final Long2ObjectOpenHashMap<DataLayer> EMPTY_STUB_MAP = new Long2ObjectOpenHashMap<>(0);

    private LightAccelRuntime() {}

    /** Lazy holder for {@code Blocks.AIR} and {@code Blocks.BEDROCK} (never triggers {@code Bootstrap} on load). */
    private static final class BlockHolder {
        static final BlockState AIR = Blocks.AIR.defaultBlockState();
        static final BlockState BEDROCK = Blocks.BEDROCK.defaultBlockState();
    }

    /** Lazy holder for {@code Direction} and {@code QueueEntry} constants so compile-only loads stay minimal. */
    private static final class BfsConstants {
        static final Direction[] DIRS = {
            Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST
        };
        static final Direction[] OPP_DIRS = {
            Direction.UP, Direction.DOWN, Direction.SOUTH, Direction.NORTH, Direction.EAST, Direction.WEST
        };
        static final long PULL_LIGHT_IN_ENTRY = LightEngine.QueueEntry.decreaseAllDirections(1);
        static final long REMOVE_TOP_SKY_SOURCE_ENTRY = LightEngine.QueueEntry.decreaseAllDirections(15);
        static final long REMOVE_SKY_SOURCE_ENTRY = LightEngine.QueueEntry.decreaseSkipOneDirection(15, Direction.UP);
        /** Internal-only {@code sc.decQ} tag (vanilla {@code QueueEntry} uses bits 0..11): source remains 15. */
        static final long FLAG_SKIP_FULL_SKY_RETURN = 1L << 63;
        static final long REMOVE_SKY_SOURCE_KEEP_15_ENTRY = REMOVE_SKY_SOURCE_ENTRY | FLAG_SKIP_FULL_SKY_RETURN;
        static final long ADD_SKY_SOURCE_ENTRY = LightEngine.QueueEntry.increaseSkipOneDirection(15, false, Direction.UP);
        static final long[] DEC_SKIP_MASK = new long[6];
        static final long[] INC_ONLY_MASK = new long[6];
        static final long[] INC_SKIP_EMPTY_MASK = new long[6];
        static final long[] INC_SKIP_SOLID_MASK = new long[6];

        static {
            for (int d = 0; d < 6; d++) {
                Direction opp = OPP_DIRS[d];
                DEC_SKIP_MASK[d] = LightEngine.QueueEntry.decreaseSkipOneDirection(0, opp);
                INC_ONLY_MASK[d] = LightEngine.QueueEntry.increaseOnlyOneDirection(0, false, opp);
                INC_SKIP_EMPTY_MASK[d] = LightEngine.QueueEntry.increaseSkipOneDirection(0, true, opp);
                INC_SKIP_SOLID_MASK[d] = LightEngine.QueueEntry.increaseSkipOneDirection(0, false, opp);
            }
        }
    }

    // =========================================================================
    // 1. ChunkSkyLightSources.findLowestSourceBelow air-section skipping
    // =========================================================================

    private static boolean isEmptyShape(BlockState state) {
        return !state.canOcclude() || !state.useShapeForLightOcclusion();
    }

    private static final ThreadLocal<SkyFillScratch> SKY_FILL = ThreadLocal.withInitial(SkyFillScratch::new);

    public static boolean fillSkyLightSources(int minY, BitStorage heightmap, ChunkAccess chunk) {
        return fillSkyLightSources(minY, heightmap, chunk, null);
    }

    // Tests can supply pack bridges independently of the worldgen transformer.
    static boolean fillSkyLightSources(int minY, BitStorage heightmap, ChunkAccess chunk, PackBridge[] bridges) {
        if (!LightAccelState.isSkyHeightEnabled() || heightmap == null || chunk == null
            || heightmap.getSize() != 256) return false;
        int highest = chunk.getHighestFilledSectionIndex();
        if (highest == -1) {
            for (int i = 0; i < 256; i++) heightmap.set(i, 0);
            return true;
        }
        SkyFillScratch sc = SKY_FILL.get();
        try {
            Arrays.fill(sc.rowActive, (short) -1);
            sc.activeCols = 256;
            for (int idx = highest; idx >= 0 && sc.activeCols > 0; idx--) {
                LevelChunkSection sec = chunk.getSection(idx);
                if (sec == null || sec.hasOnlyAir()) {
                    // Vanilla forgets the upper face without testing the edge against air.
                    sc.clearComplex();
                    continue;
                }
                int base = chunk.getSectionYFromSectionIndex(idx) << 4;
                PackBridge bridge = bridges != null ? bridges[idx]
                    : sec.getStates() instanceof PackBridge pb ? pb : null;
                if (bridge == null || !sc.packed(bridge, base, minY, heightmap)) {
                    sc.fallback(sec, base, minY, heightmap);
                }
            }
            if (sc.activeCols > 0) sc.finish(heightmap, 0);
            return true;
        } finally {
            sc.clear();
        }
    }

    private static final class SkyFillScratch {
        private static final byte EMPTY = 1, STOP = 2, COMPLEX = 3;
        final short[] rowActive = new short[16];
        final short[] rowComplex = new short[16];
        final BlockState[] prevComplex = new BlockState[256];
        final byte[] palClass = new byte[256];
        final Object[] packPair = new Object[2];
        final VoxelShape[] down = new VoxelShape[64];
        final VoxelShape[] up = new VoxelShape[64];
        final boolean[] result = new boolean[64];
        long touched;
        int activeCols;
        int complexCount;

        void clearComplex() {
            if (complexCount == 0) return;
            for (int z = 0; z < 16; z++) {
                for (int r = rowComplex[z] & 65535; r != 0; r &= r - 1) {
                    prevComplex[z * 16 + Integer.numberOfTrailingZeros(r)] = null;
                }
                rowComplex[z] = 0;
            }
            complexCount = 0;
        }

        void clear() {
            packPair[0] = packPair[1] = null;
            clearComplex();
            while (touched != 0) {
                int slot = Long.numberOfTrailingZeros(touched);
                down[slot] = up[slot] = null;
                touched &= touched - 1;
            }
        }

        static byte classify(BlockState state) {
            return state.getLightDampening() != 0 ? STOP : isEmptyShape(state) ? EMPTY : COMPLEX;
        }

        boolean occluded(BlockState upper, BlockState lower) {
            VoxelShape emp = Shapes.empty();
            VoxelShape a = upper == null ? emp : LightEngine.getOcclusionShape(upper, Direction.DOWN);
            VoxelShape b = lower == null ? emp : LightEngine.getOcclusionShape(lower, Direction.UP);
            VoxelShape blk = Shapes.block();
            if (a == blk || b == blk) return true;
            if (a == emp && b == emp) return false;
            int sum = System.identityHashCode(a) + System.identityHashCode(b);
            int slot = (sum ^ (sum >>> 7)) & 63;
            VoxelShape ca = down[slot];
            VoxelShape cb = up[slot];
            if ((ca == a && cb == b) || (ca == b && cb == a)) {
                return result[slot];
            }
            return occludedMiss(a, b, slot);
        }

        private boolean occludedMiss(VoxelShape a, VoxelShape b, int slot) {
            boolean hit = Shapes.faceShapeOccludes(a, b);
            touched |= 1L << slot;
            down[slot] = a;
            up[slot] = b;
            result[slot] = hit;
            return hit;
        }

        void visit(int z, int x, int height, BitStorage map, byte kind, BlockState lower) {
            int col = (z << 4) | x;
            BlockState upper = prevComplex[col];
            if (kind == EMPTY && upper == null) return;
            if (kind == STOP || occluded(upper, lower)) {
                map.set(col, height);
                rowActive[z] = (short) (rowActive[z] & ~(1 << x));
                activeCols--;
                lower = null;
            }
            if (upper == null && lower != null) {
                rowComplex[z] = (short) (rowComplex[z] | (1 << x));
                complexCount++;
            } else if (upper != null && lower == null) {
                rowComplex[z] = (short) (rowComplex[z] & ~(1 << x));
                complexCount--;
            }
            prevComplex[col] = lower;
        }

        void finish(BitStorage map, int height) {
            for (int z = 0; z < 16; z++) {
                int zBase = z << 4;
                for (int r = rowActive[z] & 65535; r != 0; r &= r - 1) {
                    map.set(zBase | Integer.numberOfTrailingZeros(r), height);
                }
            }
            activeCols = 0;
        }

        void uniform(BlockState state, byte kind, int base, int minY, BitStorage map) {
            if (kind == STOP) {
                finish(map, Math.max(base + 16, minY) - minY);
                return;
            }
            if (kind == EMPTY && complexCount == 0) return;
            // After the second layer every remaining edge repeats the same pair.
            for (int y = 16; y >= (kind == EMPTY ? 16 : 15) && activeCols > 0; y--) {
                int height = Math.max(base + y, minY) - minY;
                for (int z = 0; z < 16; z++) {
                    int mask = kind == EMPTY ? rowComplex[z] : rowActive[z];
                    for (int r = mask & 65535; r != 0; r &= r - 1) {
                        visit(z, Integer.numberOfTrailingZeros(r), height, map, kind, state);
                    }
                }
            }
        }

        boolean packed(PackBridge bridge, int base, int minY, BitStorage map) {
            bridge.marrow$readPackData(packPair);
            if (!(packPair[0] instanceof Palette<?> pal)) return false;
            if (packPair[1] instanceof ZeroBitStorage) {
                BlockState state = (BlockState) pal.valueFor(0);
                byte kind = classify(state);
                uniform(kind == COMPLEX ? state : null, kind, base, minY, map);
                return true;
            }
            if (!(packPair[1] instanceof SimpleBitStorage bits) || bits.getSize() != 4096
                || !(pal instanceof LinearPalette<?> || pal instanceof HashMapPalette<?>)) return false;
            int size = pal.getSize();
            if (size < 1 || size > 256) return false;
            if (size <= 16) {
                boolean empty = true;
                for (int i = 0; i < size; i++) {
                    palClass[i] = classify((BlockState) pal.valueFor(i));
                    empty &= palClass[i] == EMPTY;
                }
                if (empty) {
                    uniform(null, EMPTY, base, minY, map);
                    return true;
                }
                long[] raw = bits.getRaw();
                if (bits.getBits() == 4 && raw != null && raw.length == 256) {
                    scanFour(raw, pal, size, base, minY, map);
                    return true;
                }
            } else {
                Arrays.fill(palClass, 0, size, (byte) 0);
            }
            scanBits(bits, pal, size, base, minY, map);
            return true;
        }

        private void finishRow(int z, int r, int height, BitStorage map) {
            int zBase = z << 4;
            int cx = rowComplex[z] & 65535;
            if (cx != 0) {
                for (int m = cx; m != 0; m &= m - 1) {
                    prevComplex[zBase | Integer.numberOfTrailingZeros(m)] = null;
                }
                complexCount -= Integer.bitCount(cx);
                rowComplex[z] = 0;
            }
            for (int m = r; m != 0; m &= m - 1) {
                map.set(zBase | Integer.numberOfTrailingZeros(m), height);
            }
            rowActive[z] = 0;
            activeCols -= Integer.bitCount(r);
        }

        void scanFour(long[] raw, Palette<?> pal, int size, int base, int minY, BitStorage map) {
            byte p0 = palClass[0];
            for (int y = 15; y >= 0 && activeCols > 0; y--) {
                int height = Math.max(base + y + 1, minY) - minY;
                int rowBase = y << 4;
                for (int z = 0; z < 16; z++) {
                    int r = rowActive[z] & 65535;
                    if (r == 0) continue;
                    long word = raw[rowBase | z];
                    int rc = rowComplex[z] & 65535;
                    if (word == 0L) {
                        if (p0 == EMPTY && rc == 0) continue;
                        if (p0 == STOP) {
                            finishRow(z, r, height, map);
                            continue;
                        }
                    }
                    int zBase = z << 4;
                    if (rc == 0) {
                        int nextR = r;
                        for (int m = r; m != 0; m &= m - 1) {
                            int x = Integer.numberOfTrailingZeros(m);
                            int id = (int) (word >>> (x << 2)) & 15;
                            if (id >= size) continue;
                            byte kind = palClass[id];
                            if (kind == EMPTY) continue;
                            if (kind == STOP) {
                                map.set(zBase | x, height);
                                nextR &= ~(1 << x);
                                activeCols--;
                            } else {
                                rowActive[z] = (short) nextR;
                                visit(z, x, height, map, COMPLEX, (BlockState) pal.valueFor(id));
                                nextR = rowActive[z] & 65535;
                            }
                        }
                        if (nextR != r) rowActive[z] = (short) nextR;
                    } else {
                        for (int m = r; m != 0; m &= m - 1) {
                            int x = Integer.numberOfTrailingZeros(m);
                            int id = (int) (word >>> (x << 2)) & 15;
                            if (id >= size) continue;
                            byte kind = palClass[id];
                            visit(z, x, height, map, kind, kind == COMPLEX ? (BlockState) pal.valueFor(id) : null);
                        }
                    }
                }
            }
        }

        void scanBits(SimpleBitStorage bits, Palette<?> pal, int size, int base, int minY, BitStorage map) {
            for (int y = 15; y >= 0 && activeCols > 0; y--) {
                int height = Math.max(base + y + 1, minY) - minY;
                int yBase = y << 8;
                for (int z = 0; z < 16; z++) {
                    int r = rowActive[z] & 65535;
                    if (r == 0) continue;
                    int zBase = z << 4;
                    int yzBase = yBase | zBase;
                    if (rowComplex[z] == 0) {
                        int nextR = r;
                        for (int m = r; m != 0; m &= m - 1) {
                            int x = Integer.numberOfTrailingZeros(m);
                            int id = bits.get(yzBase | x);
                            if (id < 0 || id >= size) continue;
                            byte kind = palClass[id];
                            if (kind == 0) palClass[id] = kind = classify((BlockState) pal.valueFor(id));
                            if (kind == EMPTY) continue;
                            if (kind == STOP) {
                                map.set(zBase | x, height);
                                nextR &= ~(1 << x);
                                activeCols--;
                            } else {
                                rowActive[z] = (short) nextR;
                                visit(z, x, height, map, COMPLEX, (BlockState) pal.valueFor(id));
                                nextR = rowActive[z] & 65535;
                            }
                        }
                        if (nextR != r) rowActive[z] = (short) nextR;
                    } else {
                        for (int m = r; m != 0; m &= m - 1) {
                            int x = Integer.numberOfTrailingZeros(m);
                            int id = bits.get(yzBase | x);
                            if (id < 0 || id >= size) continue;
                            byte kind = palClass[id];
                            if (kind == 0) palClass[id] = kind = classify((BlockState) pal.valueFor(id));
                            visit(z, x, height, map, kind, kind == COMPLEX ? (BlockState) pal.valueFor(id) : null);
                        }
                    }
                }
            }
        }

        void fallback(LevelChunkSection sec, int base, int minY, BitStorage map) {
            BlockState air = BlockHolder.AIR;
            for (int y = 15; y >= 0 && activeCols > 0; y--) {
                int height = Math.max(base + y + 1, minY) - minY;
                for (int z = 0; z < 16; z++) {
                    int r = rowActive[z] & 65535;
                    if (r == 0) continue;
                    int zBase = z << 4;
                    if (rowComplex[z] == 0) {
                        int nextR = r;
                        for (int m = r; m != 0; m &= m - 1) {
                            int x = Integer.numberOfTrailingZeros(m);
                            BlockState state = sec.getBlockState(x, y, z);
                            if (state == air) continue;
                            byte kind = classify(state);
                            if (kind == EMPTY) continue;
                            if (kind == STOP) {
                                map.set(zBase | x, height);
                                nextR &= ~(1 << x);
                                activeCols--;
                            } else {
                                rowActive[z] = (short) nextR;
                                visit(z, x, height, map, COMPLEX, state);
                                nextR = rowActive[z] & 65535;
                            }
                        }
                        if (nextR != r) rowActive[z] = (short) nextR;
                    } else {
                        for (int m = r; m != 0; m &= m - 1) {
                            int x = Integer.numberOfTrailingZeros(m);
                            BlockState state = sec.getBlockState(x, y, z);
                            byte kind = state == air ? EMPTY : classify(state);
                            visit(z, x, height, map, kind, kind == COMPLEX ? state : null);
                        }
                    }
                }
            }
        }
    }

    private static boolean isSkyEdgeOccluded(BlockState upper, BlockState lower) {
        if (lower.getLightDampening() != 0) {
            return true;
        }
        if (isEmptyShape(upper) && isEmptyShape(lower)) {
            return false;
        }
        VoxelShape upperShape = LightEngine.getOcclusionShape(upper, Direction.DOWN);
        VoxelShape lowerShape = LightEngine.getOcclusionShape(lower, Direction.UP);
        return Shapes.faceShapeOccludes(upperShape, lowerShape);
    }

    /**
     * Head hook for {@code ChunkSkyLightSources.findLowestSourceBelow}.
     *
     * <p>Returns {@link Integer#MIN_VALUE} to fall through to vanilla when disabled, when
     * {@code getter} is not a {@link ChunkAccess}, or on invalid inputs; otherwise returns the
     * exact vanilla result while skipping entire 16-block {@code hasOnlyAir()} sections.
     */
    public static int findLowestSourceBelow(
        int minYMinus1,
        BlockGetter getter,
        BlockPos startPos,
        BlockState startState
    ) {
        if (!LightAccelState.isSkyHeightEnabled()
            || minYMinus1 == Integer.MIN_VALUE
            || startPos == null
            || startState == null
            || !(getter instanceof ChunkAccess chunk)) {
            return Integer.MIN_VALUE;
        }
        LevelChunkSection[] secs = chunk.getSections();
        if (secs == null) {
            return Integer.MIN_VALUE;
        }
        if (LightAccelState.STATS) {
            LightAccelState.skyHeightFastCalls.increment();
        }
        int minSecY = chunk.getMinSectionY();
        int numSecs = secs.length;
        int lx = startPos.getX() & 15;
        int lz = startPos.getZ() & 15;
        BlockState air = BlockHolder.AIR;
        BlockState prev = startState;
        int y = startPos.getY() - 1;
        while (y >= minYMinus1) {
            int si = (y >> 4) - minSecY;
            if (si >= 0 && si < numSecs) {
                LevelChunkSection sec = secs[si];
                if (sec == null || sec.hasOnlyAir()) {
                    if (prev != air && isSkyEdgeOccluded(prev, air)) {
                        return y + 1;
                    }
                    prev = air;
                    y = ((si + minSecY) << 4) - 1;
                    if (LightAccelState.STATS) {
                        LightAccelState.skyHeightAirSectionsSkipped.increment();
                    }
                    continue;
                }
                BlockState cur = sec.getBlockState(lx, y & 15, lz);
                if (isSkyEdgeOccluded(prev, cur)) {
                    return y + 1;
                }
                prev = cur;
                y--;
            } else {
                if (prev != air && isSkyEdgeOccluded(prev, air)) {
                    return y + 1;
                }
                prev = air;
                y--;
            }
        }
        return minYMinus1;
    }

    // =========================================================================
    // 2. ThreadedLevelLightEngine checkBlock coalescing and fast runUpdate drain
    // =========================================================================

    private static final int LINEAR_DEDUP_LIMIT = 16;
    static final int MAX_POOLED_BITSETS = 32;
    /** Warm-tier upper bound on pooled 64-long section bitsets (128 KiB payload). */
    static final int MAX_WARM_POOLED_BITSETS = 256;
    static final int MAX_POOLED_BUCKETS = 32;
    /** Warm-tier upper bound on pooled {@link ChunkBucket} instances across wide flushes. */
    static final int MAX_WARM_POOLED_BUCKETS = 128;
    /** Maximum scratch {@code keys} length kept on a warm-tier pooled {@link ChunkBucket} (256 B). */
    static final int MAX_WARM_BUCKET_KEYS = 64;
    /** Consecutive sparse flushes before cooling warm-tier bitset/bucket pools back to base size. */
    static final int POOL_GRACE_FLUSHES = 4;
    /** Maximum reusable scratch {@code keys} length kept on a pooled {@link ChunkBucket} (16 KiB). */
    static final int MAX_RETAINED_BUCKET_KEYS = 4096;
    /** Maximum {@code extraSecBits} entry count retained (cleared) on a pooled {@link ChunkBucket}. */
    static final int MAX_RETAINED_EXTRA_SECS = 16;
    static final int ACTIVE_BASE_CAP = 64;
    /** Upper bound on {@code ThreadedState.active} slots kept warm across consecutive wide flushes. */
    static final int ACTIVE_MAX_WARM_CAP = 256;
    /** Consecutive quiet flushes ({@code <= 64} chunks) before shrinking {@code active} and {@code byChunk}. */
    static final int ACTIVE_GRACE_FLUSHES = 4;
    private static final int[] EMPTY_KEYS = new int[0];

    static final class FlushedChunk {
        final int cx;
        final int cz;
        final int[] keys;
        final int size;

        FlushedChunk(int cx, int cz, int[] keys, int size) {
            this.cx = cx;
            this.cz = cz;
            this.keys = keys;
            this.size = size;
        }
    }

    static final class ChunkBucket {
        int cx;
        int cz;
        long chunkKey;
        int[] keys;
        int size;
        /** Lazy per-section 4096-bit dedup table; null while {@code size <= LINEAR_DEDUP_LIMIT}. */
        int firstSecY = Integer.MIN_VALUE;
        long[] firstSecBits;
        /** Second inline section slot so edits straddling one section boundary avoid allocating a map. */
        int secondSecY = Integer.MIN_VALUE;
        long[] secondSecBits;
        int lastSecY = Integer.MIN_VALUE;
        long[] lastSecBits;
        Int2ObjectOpenHashMap<long[]> extraSecBits;

        void init(int cx, int cz, long chunkKey) {
            this.cx = cx;
            this.cz = cz;
            this.chunkKey = chunkKey;
            if (this.keys == null) {
                this.keys = new int[LINEAR_DEDUP_LIMIT];
            }
            this.size = 0;
            this.firstSecY = Integer.MIN_VALUE;
            this.firstSecBits = null;
            this.secondSecY = Integer.MIN_VALUE;
            this.secondSecBits = null;
            this.lastSecY = Integer.MIN_VALUE;
            this.lastSecBits = null;
            if (this.extraSecBits != null && !this.extraSecBits.isEmpty()) {
                this.extraSecBits.clear();
            }
        }

        boolean add(int localKey, int sy, int secIdx, ThreadedState pool) {
            if (firstSecBits == null) {
                int[] k = keys;
                int n = size;
                for (int i = 0; i < n; i++) {
                    if (k[i] == localKey) {
                        return false;
                    }
                }
                if (n < LINEAR_DEDUP_LIMIT) {
                    k[n] = localKey;
                    size = n + 1;
                    return true;
                }
                promoteToBitsets(pool);
            }
            long[] bits = getOrCreateSecBits(sy, pool);
            int word = secIdx >>> 6;
            long mask = 1L << secIdx;
            if ((bits[word] & mask) != 0L) {
                return false;
            }
            bits[word] |= mask;
            int[] k = keys;
            int n = size;
            if (n == k.length) {
                k = Arrays.copyOf(k, n << 1);
                keys = k;
            }
            k[n] = localKey;
            size = n + 1;
            return true;
        }

        private void promoteToBitsets(ThreadedState pool) {
            int[] k = keys;
            int n = size;
            for (int i = 0; i < n; i++) {
                int lk = k[i];
                int y = (lk << 12) >> 20;
                int sy = y >> 4;
                int idx = ((y & 15) << 8) | (lk & 0xFF);
                long[] bits = getOrCreateSecBits(sy, pool);
                bits[idx >>> 6] |= (1L << idx);
            }
        }

        private long[] getOrCreateSecBits(int sy, ThreadedState pool) {
            if (sy == lastSecY) {
                return lastSecBits;
            }
            if (sy == firstSecY) {
                lastSecY = sy;
                lastSecBits = firstSecBits;
                return firstSecBits;
            }
            if (sy == secondSecY) {
                lastSecY = sy;
                lastSecBits = secondSecBits;
                return secondSecBits;
            }
            if (firstSecBits == null) {
                long[] b = pool.borrowBitset();
                firstSecY = sy;
                firstSecBits = b;
                lastSecY = sy;
                lastSecBits = b;
                return b;
            }
            if (secondSecBits == null) {
                long[] b = pool.borrowBitset();
                secondSecY = sy;
                secondSecBits = b;
                lastSecY = sy;
                lastSecBits = b;
                return b;
            }
            Int2ObjectOpenHashMap<long[]> map = extraSecBits;
            if (map == null) {
                map = new Int2ObjectOpenHashMap<>(4);
                extraSecBits = map;
            }
            long[] b = map.get(sy);
            if (b == null) {
                b = pool.borrowBitset();
                map.put(sy, b);
            }
            lastSecY = sy;
            lastSecBits = b;
            return b;
        }

        FlushedChunk detachAndRecycleBitsets(ThreadedState pool) {
            int n = size;
            int[] detached;
            if (n == 0) {
                detached = EMPTY_KEYS;
                if (keys != null && keys.length > MAX_RETAINED_BUCKET_KEYS) {
                    keys = null;
                }
            } else if (keys.length > MAX_RETAINED_BUCKET_KEYS) {
                detached = keys;
                keys = null;
            } else {
                // Keep the bounded scratch array for the next borrow; hand queued slices an
                // exact-sized independent copy so reuse can never overwrite in-flight tasks.
                detached = Arrays.copyOf(keys, n);
            }
            FlushedChunk fc = new FlushedChunk(cx, cz, detached, n);
            size = 0;
            if (firstSecBits != null) {
                pool.returnBitset(firstSecBits);
                firstSecBits = null;
                firstSecY = Integer.MIN_VALUE;
            }
            if (secondSecBits != null) {
                pool.returnBitset(secondSecBits);
                secondSecBits = null;
                secondSecY = Integer.MIN_VALUE;
            }
            lastSecBits = null;
            lastSecY = Integer.MIN_VALUE;
            if (extraSecBits != null && !extraSecBits.isEmpty()) {
                int extraCount = extraSecBits.size();
                for (long[] b : extraSecBits.values()) {
                    pool.returnBitset(b);
                }
                if (extraCount <= MAX_RETAINED_EXTRA_SECS) {
                    extraSecBits.clear();
                } else {
                    extraSecBits = null;
                }
            }
            return fc;
        }

        void releaseWithoutPool() {
            keys = null;
            size = 0;
            firstSecBits = null;
            firstSecY = Integer.MIN_VALUE;
            secondSecBits = null;
            secondSecY = Integer.MIN_VALUE;
            lastSecBits = null;
            lastSecY = Integer.MIN_VALUE;
            extraSecBits = null;
        }
    }

    static final class ThreadedState {
        ChunkBucket[] active = new ChunkBucket[16];
        int activeCount;
        int wideFlushGrace;
        Long2ObjectOpenHashMap<ChunkBucket> byChunk;
        long lastChunkKey = Long.MIN_VALUE;
        ChunkBucket lastBucket;
        int totalPending;
        long[][] bitsetPool = new long[MAX_POOLED_BITSETS][];
        int bitsetPoolSize;
        int bitsetsBorrowed;
        int bitsetPoolGrace;
        ChunkBucket[] bucketPool = new ChunkBucket[MAX_POOLED_BUCKETS];
        int bucketPoolSize;
        int bucketPoolGrace;
        /** Lazily allocated and reused strictly on the engine's single-threaded {@code ConsecutiveExecutor}. */
        BlockPos.MutableBlockPos drainPos;
        volatile boolean hasPending;
        volatile boolean sweepPending;
        volatile boolean closed;

        long[] borrowBitset() {
            bitsetsBorrowed++;
            if (bitsetPoolSize > 0) {
                long[] b = bitsetPool[--bitsetPoolSize];
                bitsetPool[bitsetPoolSize] = null;
                return b;
            }
            return new long[64];
        }

        void returnBitset(long[] b) {
            int sz = bitsetPoolSize;
            if (sz >= MAX_WARM_POOLED_BITSETS) {
                return;
            }
            if (sz == bitsetPool.length) {
                bitsetPool = Arrays.copyOf(bitsetPool, Math.min(MAX_WARM_POOLED_BITSETS, sz << 1));
            }
            Arrays.fill(b, 0L);
            bitsetPool[sz] = b;
            bitsetPoolSize = sz + 1;
        }

        void trimBitsetPoolToBase() {
            int keep = Math.min(bitsetPoolSize, MAX_POOLED_BITSETS);
            if (bitsetPool.length > MAX_POOLED_BITSETS) {
                long[][] base = new long[MAX_POOLED_BITSETS][];
                System.arraycopy(bitsetPool, 0, base, 0, keep);
                bitsetPool = base;
            } else if (bitsetPoolSize > keep) {
                Arrays.fill(bitsetPool, keep, bitsetPoolSize, null);
            }
            bitsetPoolSize = keep;
        }

        ChunkBucket borrowBucket(int cx, int cz, long ck) {
            ChunkBucket b;
            if (bucketPoolSize > 0) {
                b = bucketPool[--bucketPoolSize];
                bucketPool[bucketPoolSize] = null;
            } else {
                b = new ChunkBucket();
            }
            b.init(cx, cz, ck);
            return b;
        }

        void returnBucket(ChunkBucket b) {
            int sz = bucketPoolSize;
            if (sz >= MAX_WARM_POOLED_BUCKETS) {
                return;
            }
            if (sz >= MAX_POOLED_BUCKETS) {
                // Keep warm-tier overflow buckets compact so idle bursts cannot pin large arrays.
                if (b.keys != null && b.keys.length > MAX_WARM_BUCKET_KEYS) {
                    b.keys = null;
                }
                b.extraSecBits = null;
            }
            if (sz == bucketPool.length) {
                bucketPool = Arrays.copyOf(bucketPool, Math.min(MAX_WARM_POOLED_BUCKETS, sz << 1));
            }
            bucketPool[sz] = b;
            bucketPoolSize = sz + 1;
        }

        void trimBucketPoolToBase() {
            int keep = Math.min(bucketPoolSize, MAX_POOLED_BUCKETS);
            if (bucketPool.length > MAX_POOLED_BUCKETS) {
                ChunkBucket[] base = new ChunkBucket[MAX_POOLED_BUCKETS];
                System.arraycopy(bucketPool, 0, base, 0, keep);
                bucketPool = base;
            } else if (bucketPoolSize > keep) {
                Arrays.fill(bucketPool, keep, bucketPoolSize, null);
            }
            bucketPoolSize = keep;
        }

        ChunkBucket getOrCreateBucket(int cx, int cz, long ck) {
            ChunkBucket last = lastBucket;
            if (last != null && ck == lastChunkKey) {
                return last;
            }
            if (activeCount == 0) {
                ChunkBucket b = borrowBucket(cx, cz, ck);
                active[0] = b;
                activeCount = 1;
                lastChunkKey = ck;
                lastBucket = b;
                return b;
            }
            Long2ObjectOpenHashMap<ChunkBucket> map = byChunk;
            if (map == null) {
                map = new Long2ObjectOpenHashMap<>(16, 0.5f);
                ChunkBucket first = active[0];
                map.put(first.chunkKey, first);
                byChunk = map;
            } else if (map.isEmpty()) {
                // After a flush clears byChunk, seed active[0] before inserting a second chunk.
                ChunkBucket first = active[0];
                map.put(first.chunkKey, first);
            }
            ChunkBucket b = map.get(ck);
            if (b == null) {
                b = borrowBucket(cx, cz, ck);
                map.put(ck, b);
                if (activeCount == active.length) {
                    active = Arrays.copyOf(active, activeCount << 1);
                }
                active[activeCount++] = b;
            }
            lastChunkKey = ck;
            lastBucket = b;
            return b;
        }
    }

    private static ThreadedState existingState(ThreadedLevelLightEngine self) {
        if (self instanceof LightStateHolder holder) {
            return (ThreadedState) holder.marrow$getLightState();
        }
        return null;
    }

    static ThreadedState getOrCreateState(ThreadedLevelLightEngine self) {
        if (!(self instanceof LightStateHolder holder)) {
            return null;
        }
        ThreadedState st = (ThreadedState) holder.marrow$getLightState();
        if (st != null) {
            return st;
        }
        synchronized (self) {
            st = (ThreadedState) holder.marrow$getLightState();
            if (st == null) {
                st = new ThreadedState();
                holder.marrow$setLightState(st);
            }
            return st;
        }
    }

    /** Head-veto hook for {@code ThreadedLevelLightEngine.checkBlock(BlockPos)}. */
    public static boolean onThreadedCheckBlock(ThreadedLevelLightEngine self, BlockPos pos) {
        if (!LightAccelState.isThreadedEnabled() || pos == null) {
            return false;
        }
        ThreadedState st = getOrCreateState(self);
        if (st == null) {
            return false;
        }
        int x = pos.getX();
        // Match BlockPos.asLong()'s 12-bit signed Y so sy agrees with promoteToBitsets for all inputs.
        int y = (pos.getY() << 20) >> 20;
        int z = pos.getZ();
        int cx = x >> 4;
        int cz = z >> 4;
        long ck = ChunkPos.pack(cx, cz);
        int lx = x & 15;
        int lz = z & 15;
        int localKey = ((y & 0xFFF) << 8) | (lz << 4) | lx;
        int sy = y >> 4;
        int secIdx = ((y & 15) << 8) | (lz << 4) | lx;
        boolean added;
        boolean needFlush;
        synchronized (st) {
            ChunkBucket bucket = st.getOrCreateBucket(cx, cz, ck);
            added = bucket.add(localKey, sy, secIdx, st);
            if (added) {
                st.totalPending++;
            }
            st.hasPending = true;
            needFlush = st.totalPending >= MAX_PENDING_BLOCKS;
        }
        if (LightAccelState.STATS) {
            LightAccelState.threadedCheckBlockCoalesced.increment();
            if (!added) {
                LightAccelState.threadedCheckBlockDeduped.increment();
            }
        }
        if (needFlush) {
            onThreadedFlush(self);
        }
        return true;
    }

    // TaskType is package-private. Only POST_UPDATE signals a completion barrier.
    public static void onThreadedTaskQueued(ThreadedLevelLightEngine self, Enum<?> type) {
        if (!LightAccelState.isEagerFlushEnabled() || type == null || type.ordinal() != 1 || self == null) {
            return;
        }
        scheduleEagerUpdate(self);
    }

    public static void onThreadedScheduledUpdateDone(ThreadedLevelLightEngine self) {
        if (!LightAccelState.isEagerFlushEnabled() || !(self instanceof LightStateHolder holder)) {
            return;
        }
        // After vanilla clears its scheduled flag, continue only for remaining queued tasks.
        Object tasks = holder.marrow$lightTasks();
        if (tasks instanceof ObjectList<?> list && !list.isEmpty()) {
            scheduleEagerUpdate(self);
        }
    }

    private static void scheduleEagerUpdate(ThreadedLevelLightEngine self) {
        if (LightAccelState.STATS) {
            LightAccelState.threadedEagerFlushes.increment();
        }
        self.tryScheduleUpdate();
    }

    /**
     * Head hook for {@code tryScheduleUpdate()} and all chunk/section lifecycle methods on
     * {@code ThreadedLevelLightEngine}. Flushes buffered {@code checkBlock} positions directly
     * from per-chunk buckets through vanilla's chunk-priority {@code addTask} with zero second-pass
     * re-bucketing, preserving exact causal ordering and {@code ChunkTaskDispatcher} priorities.
     */
    public static void onThreadedFlush(ThreadedLevelLightEngine self) {
        if (!(self instanceof LightStateHolder holder)) {
            return;
        }
        ThreadedState st = (ThreadedState) holder.marrow$getLightState();
        if (st == null || !st.hasPending) {
            return;
        }
        FlushedChunk single = null;
        FlushedChunk[] batch = null;
        int count;
        synchronized (st) {
            count = st.activeCount;
            if (count == 0) {
                st.hasPending = false;
                st.totalPending = 0;
                return;
            }
            if (count == 1) {
                ChunkBucket b = st.active[0];
                st.active[0] = null;
                single = b.detachAndRecycleBitsets(st);
                st.returnBucket(b);
            } else {
                batch = new FlushedChunk[count];
                for (int i = 0; i < count; i++) {
                    ChunkBucket b = st.active[i];
                    st.active[i] = null;
                    batch[i] = b.detachAndRecycleBitsets(st);
                    st.returnBucket(b);
                }
            }
            int usedBitsets = st.bitsetsBorrowed;
            st.bitsetsBorrowed = 0;
            if (usedBitsets > MAX_POOLED_BITSETS) {
                st.bitsetPoolGrace = POOL_GRACE_FLUSHES;
            } else if (st.bitsetPoolGrace > 1) {
                st.bitsetPoolGrace--;
            } else if (st.bitsetPoolSize > MAX_POOLED_BITSETS || st.bitsetPool.length > MAX_POOLED_BITSETS) {
                st.trimBitsetPoolToBase();
                st.bitsetPoolGrace = 0;
            }
            if (count > MAX_POOLED_BUCKETS) {
                st.bucketPoolGrace = POOL_GRACE_FLUSHES;
            } else if (st.bucketPoolGrace > 1) {
                st.bucketPoolGrace--;
            } else if (st.bucketPoolSize > MAX_POOLED_BUCKETS || st.bucketPool.length > MAX_POOLED_BUCKETS) {
                st.trimBucketPoolToBase();
                st.bucketPoolGrace = 0;
            }
            boolean shrinkWide = false;
            if (count > ACTIVE_MAX_WARM_CAP || st.active.length > ACTIVE_MAX_WARM_CAP) {
                shrinkWide = true;
                st.wideFlushGrace = 0;
            } else if (count > ACTIVE_BASE_CAP) {
                st.wideFlushGrace = ACTIVE_GRACE_FLUSHES;
            } else if (st.wideFlushGrace > 1) {
                st.wideFlushGrace--;
            } else if (st.active.length > ACTIVE_BASE_CAP) {
                shrinkWide = true;
                st.wideFlushGrace = 0;
            }
            if (shrinkWide) {
                st.active = new ChunkBucket[16];
            }
            st.activeCount = 0;
            st.totalPending = 0;
            st.lastBucket = null;
            st.lastChunkKey = Long.MIN_VALUE;
            if (st.byChunk != null) {
                st.byChunk.clear();
                if (shrinkWide) {
                    st.byChunk.trim(32);
                }
            }
            st.hasPending = false;
        }
        if (LightAccelState.STATS) {
            LightAccelState.threadedFlushes.increment();
        }
        if (single != null) {
            submitChunkSlices(holder, st, single);
        } else {
            for (int i = 0; i < count; i++) {
                submitChunkSlices(holder, st, batch[i]);
            }
        }
    }

    /** Head hook for {@code ThreadedLevelLightEngine.close()}: releases any buffered positions. */
    public static void onThreadedClose(ThreadedLevelLightEngine self) {
        boolean residency = LightAccelState.RESIDENCY != LightAccelState.Residency.OFF;
        ThreadedState st = residency ? getOrCreateState(self) : existingState(self);
        if (st == null) {
            return;
        }
        synchronized (st) {
            st.closed = true;
            st.sweepPending = false;
            for (int i = 0; i < st.activeCount; i++) {
                st.active[i].releaseWithoutPool();
                st.active[i] = null;
            }
            if (st.active.length > 16) {
                st.active = new ChunkBucket[16];
            }
            st.activeCount = 0;
            st.wideFlushGrace = 0;
            st.totalPending = 0;
            st.lastBucket = null;
            st.lastChunkKey = Long.MIN_VALUE;
            if (st.byChunk != null) {
                st.byChunk.clear();
                st.byChunk = null;
            }
            Arrays.fill(st.bitsetPool, 0, st.bitsetPoolSize, null);
            if (st.bitsetPool.length > MAX_POOLED_BITSETS) {
                st.bitsetPool = new long[MAX_POOLED_BITSETS][];
            }
            st.bitsetPoolSize = 0;
            st.bitsetsBorrowed = 0;
            st.bitsetPoolGrace = 0;
            Arrays.fill(st.bucketPool, 0, st.bucketPoolSize, null);
            if (st.bucketPool.length > MAX_POOLED_BUCKETS) {
                st.bucketPool = new ChunkBucket[MAX_POOLED_BUCKETS];
            }
            st.bucketPoolSize = 0;
            st.bucketPoolGrace = 0;
            st.hasPending = false;
        }
        if (residency) LightResidencyManager.closeEngine(self);
    }

    private static void submitChunkSlices(LightStateHolder holder, ThreadedState st, FlushedChunk fc) {
        int len = fc.size;
        int[] keys = fc.keys;
        int cx = fc.cx;
        int cz = fc.cz;
        for (int off = 0; off < len; off += MAX_COALESCED_PER_BATCH) {
            final int start = off;
            final int end = Math.min(off + MAX_COALESCED_PER_BATCH, len);
            if (LightAccelState.STATS) {
                LightAccelState.threadedSlicesSubmitted.increment();
            }
            holder.marrow$addPreUpdateTask(cx, cz, () -> applyBlockCheckSlice(holder, st, cx, cz, keys, start, end));
        }
    }

    private static void applyBlockCheckSlice(
        LightStateHolder holder, ThreadedState st, int cx, int cz, int[] keys, int start, int end
    ) {
        BlockPos.MutableBlockPos mp = st.drainPos;
        if (mp == null) {
            mp = new BlockPos.MutableBlockPos();
            st.drainPos = mp;
        }
        int baseX = cx << 4;
        int baseZ = cz << 4;
        for (int i = start; i < end; i++) {
            int k = keys[i];
            mp.set(baseX | (k & 15), (k << 12) >> 20, baseZ | ((k >>> 4) & 15));
            holder.marrow$superCheckBlock(mp);
        }
    }

    /**
     * Head-veto hook for {@code ThreadedLevelLightEngine.runUpdate()}. Preserves vanilla's exact
     * {@code PRE_UPDATE} -> {@code super.runLightUpdates()} -> {@code POST_UPDATE} batch order
     * (capped at {@code 1000}) while replacing {@code ObjectListIterator.remove()} with a single
     * {@code ObjectArrayList.removeElements(0, done)} in {@code finally}.
     */
    @SuppressWarnings("unchecked")
    public static boolean onThreadedRunUpdate(ThreadedLevelLightEngine self) {
        if (!LightAccelState.isThreadedEnabled() || !(self instanceof LightStateHolder holder)) {
            return false;
        }
        if (LightAccelState.STATS) {
            LightAccelState.threadedRunUpdates.increment();
        }
        ObjectList<Pair<?, Runnable>> tasks = (ObjectList<Pair<?, Runnable>>) holder.marrow$lightTasks();
        int count = Math.min(tasks.size(), VANILLA_TASK_BATCH_SIZE);
        for (int i = 0; i < count; i++) {
            Pair<?, Runnable> p = tasks.get(i);
            if (((Enum<?>) p.getFirst()).ordinal() == 0) {
                p.getSecond().run();
            }
        }
        holder.marrow$superRunLightUpdates();
        int done = 0;
        try {
            while (done < count) {
                Pair<?, Runnable> p = tasks.get(done);
                done++;
                if (((Enum<?>) p.getFirst()).ordinal() == 1) {
                    p.getSecond().run();
                }
            }
        } finally {
            if (done > 0) {
                if (done == tasks.size()) {
                    tasks.clear();
                } else if (tasks instanceof ObjectArrayList<?> oal) {
                    oal.removeElements(0, done);
                } else {
                    tasks.subList(0, done).clear();
                }
            }
        }
        return true;
    }

    /** Package-private test helper returning the number of currently buffered positions. */
    static int pendingCountForTest(ThreadedLevelLightEngine self) {
        ThreadedState st = existingState(self);
        if (st == null) {
            return 0;
        }
        synchronized (st) {
            return st.totalPending;
        }
    }

    // =========================================================================
    // 3. 64-Bucket Persistent COW DataLayerStorageMap (0.5f load factor)
    // =========================================================================

    static final class CowBuckets {
        static final int BUCKETS = 64;
        static final int MASK = BUCKETS - 1;
        private static final float BUCKET_LOAD_FACTOR = 0.5f;

        final Long2ObjectOpenHashMap<DataLayer>[] buckets;
        long dirtyMask;
        Long2ObjectOpenHashMap<DataLayer>[] lastSnapBuckets;
        boolean topSectionsDirty = true;
        Long2IntOpenHashMap lastSnapTopSections;
        int lastSnapLowestY = Integer.MIN_VALUE;

        // All of these belong to the updating map. Visible snapshots only need the immutable
        // uniform values and a frozen directory. Each directory entry pins its own slab.
        CompactDataLayers layers;
        private LightResidencyManager sweep;
        private volatile long[] settledCenters;
        private int quietBuckets;

        boolean settled(long[] centers) {
            return Arrays.equals(settledCenters, centers);
        }

        void invalidateResidency() {
            if (LightAccelState.RESIDENCY == LightAccelState.Residency.OFF) return;
            quietBuckets = 0;
            if (settledCenters != null) settledCenters = null;
        }

        void finishBucket(long[] centers, boolean changed) {
            if (changed) invalidateResidency();
            else if (++quietBuckets > BUCKETS) settledCenters = centers;
        }
        private boolean residencyClosed;
        private ColdDirectory cold;

        synchronized LightResidencyManager residency() {
            if (residencyClosed) return null;
            if (sweep == null) sweep = new LightResidencyManager();
            return sweep;
        }

        synchronized void closeResidency() {
            residencyClosed = true;
            if (sweep != null) {
                sweep.close();
                sweep = null;
            }
        }

        // A single unfurl must not copy the entire world's cold directory. Share each bucket
        // until its first write after publication, then detach it from all prior snapshots.
        private static final class ColdDirectory {
            private final Long2ObjectOpenHashMap<ColdColumnBlob>[] maps;
            private long shared;

            @SuppressWarnings("unchecked")
            ColdDirectory() {
                maps = (Long2ObjectOpenHashMap<ColdColumnBlob>[]) new Long2ObjectOpenHashMap<?>[BUCKETS];
            }

            ColdDirectory(ColdDirectory source) {
                maps = source.maps.clone();
                shared = source.shared = -1L;
            }

            Long2ObjectOpenHashMap<ColdColumnBlob> writable(int b) {
                if (maps[b] == null) maps[b] = new Long2ObjectOpenHashMap<>();
                else if ((shared & (1L << b)) != 0) maps[b] = maps[b].clone();
                shared &= ~(1L << b);
                return maps[b];
            }
        }

        ColdColumnBlob coldBlob(long key) {
            if (cold == null) return null;
            var map = cold.maps[bucketOf(key)];
            return map == null ? null : map.get(column(key));
        }

        CompactDataLayers layers() {
            if (layers == null) layers = new CompactDataLayers();
            return layers;
        }

        static long column(long key) {
            return key & ~0xfffffL;
        }

        static long section(long column, int y) {
            return column | (y & 0xfffffL);
        }

        private void unfurl(long key) {
            long column = column(key);
            ColdColumnBlob blob = coldBlob(key);
            if (blob == null) return;
            int b = bucketOf(key);
            int minY = blob.readInt(0);
            int mask = blob.readInt(4);
            cold.writable(b).remove(column);
            if (buckets[b] == null) buckets[b] = new Long2ObjectOpenHashMap<>(32, BUCKET_LOAD_FACTOR);
            int rank = 0;
            while (mask != 0) {
                int y = minY + Integer.numberOfTrailingZeros(mask);
                buckets[b].put(section(column, y), ColdColumnBlob.readEntry(blob, rank++, layers));
                mask &= mask - 1;
            }
            dirtyMask |= 1L << b;
        }

        boolean evictColumn(long column, int minY, int count, MmapLightStore store, DataLayer[] sections) {
            if (!ColdColumnBlob.fits(minY, count) || coldBlob(column) != null) return false;
            int b = bucketOf(column);
            Long2ObjectOpenHashMap<DataLayer> map = buckets[b];
            if (map == null) return false;
            for (int i = 0; i < count; i++) sections[i] = map.get(section(column, minY + i));
            ColdColumnBlob blob = ColdColumnBlob.packAndStore(store, minY, sections, count);
            if (blob == null) return false;
            layers();
            if (cold == null) cold = new ColdDirectory();
            cold.writable(b).put(column, blob);
            for (int i = 0; i < count; i++) {
                if (sections[i] != null) map.remove(section(column, minY + i));
            }
            dirtyMask |= 1L << b;
            if (LightAccelState.STATS) LightAccelState.coldColumns.increment();
            return true;
        }

        boolean trimBucket(int b, boolean evicted) {
            Long2ObjectOpenHashMap<DataLayer> map = buckets[b];
            if (map == null) return false;
            if (map.isEmpty()) {
                buckets[b] = null;
            } else if (evicted) {
                map.trim(Math.max(16, map.size() * 2));
            } else {
                return false;
            }
            dirtyMask |= 1L << b;
            return true;
        }

        @SuppressWarnings("unchecked")
        CowBuckets() {
            this.buckets = (Long2ObjectOpenHashMap<DataLayer>[]) new Long2ObjectOpenHashMap<?>[BUCKETS];
        }

        private CowBuckets(Long2ObjectOpenHashMap<DataLayer>[] buckets) {
            this.buckets = buckets;
        }

        /** Hashes chunk column {@code (cx, cz)} so all vertical sections of a column share 1 bucket. */
        static int bucketOf(long secPos) {
            int cx = (int) (secPos >> 42);
            int cz = (int) ((secPos << 22) >> 42);
            int fx = (cx ^ (cx >>> 6) ^ (cx >>> 12) ^ (cx >>> 18)) & MASK;
            int fz = (cz ^ (cz >>> 6) ^ (cz >>> 12) ^ (cz >>> 18)) & MASK;
            // Multiply fz by x^3 in GF(2^6) mod (x^6 + x + 1) so rows, columns, (x, x) diagonals,
            // strided coordinates, and 8x8/16x16/32x32 squares spread evenly across all 64 buckets.
            int hi = fz >>> 3;
            return fx ^ ((fz & 7) << 3) ^ hi ^ (hi << 1);
        }

        DataLayer get(long key) {
            Long2ObjectOpenHashMap<DataLayer> m = buckets[bucketOf(key)];
            DataLayer result = m == null ? null : m.get(key);
            if (result != null || cold == null) return result;
            ColdColumnBlob blob = coldBlob(key);
            return blob == null ? null : ColdColumnBlob.readSection(blob, (int) (key << 44 >> 44), layers);
        }

        boolean contains(long key) {
            Long2ObjectOpenHashMap<DataLayer> m = buckets[bucketOf(key)];
            if (m != null && m.containsKey(key)) return true;
            if (cold == null) return false;
            ColdColumnBlob blob = coldBlob(key);
            return blob != null && ColdColumnBlob.containsSection(blob, (int) (key << 44 >> 44));
        }

        void put(long key, DataLayer val) {
            if (cold != null) unfurl(key);
            int b = bucketOf(key);
            Long2ObjectOpenHashMap<DataLayer> m = buckets[b];
            if (m == null) {
                m = new Long2ObjectOpenHashMap<>(16, BUCKET_LOAD_FACTOR);
                buckets[b] = m;
            }
            dirtyMask |= (1L << b);
            invalidateResidency();
            m.put(key, val);
        }

        DataLayer remove(long key) {
            if (cold != null) unfurl(key);
            int b = bucketOf(key);
            Long2ObjectOpenHashMap<DataLayer> m = buckets[b];
            if (m == null) {
                return null;
            }
            int before = m.size();
            DataLayer prev = m.remove(key);
            if (m.size() != before) {
                invalidateResidency();
                dirtyMask |= (1L << b);
            }
            return prev;
        }

        DataLayer copyDataLayer(long key) {
            if (cold != null) unfurl(key);
            int b = bucketOf(key);
            Long2ObjectOpenHashMap<DataLayer> m = buckets[b];
            DataLayer previous = m == null ? null : m.get(key);
            if (previous == null) return null;
            dirtyMask |= (1L << b);
            invalidateResidency();
            DataLayer dl = previous.copy();
            m.put(key, dl);
            return dl;
        }

        private static Long2ObjectOpenHashMap<DataLayer> freeze(Long2ObjectOpenHashMap<DataLayer> source) {
            var frozen = source.clone();
            if (LightAccelState.RESIDENCY != LightAccelState.Residency.OFF) {
                var entries = frozen.long2ObjectEntrySet().fastIterator();
                while (entries.hasNext()) {
                    var entry = entries.next();
                    if (entry.getValue() instanceof CompactDataLayers.PackedDataLayer packed) {
                        entry.setValue(packed.publish());
                    }
                }
            }
            return frozen;
        }

        @SuppressWarnings("unchecked")
        CowBuckets snapshot() {
            long dm = this.dirtyMask;
            this.dirtyMask = 0L;
            Long2ObjectOpenHashMap<DataLayer>[] prev = this.lastSnapBuckets;
            Long2ObjectOpenHashMap<DataLayer>[] next;
            int clonedCount = 0;
            if (prev == null) {
                next = (Long2ObjectOpenHashMap<DataLayer>[]) new Long2ObjectOpenHashMap<?>[BUCKETS];
                for (int i = 0; i < BUCKETS; i++) {
                    Long2ObjectOpenHashMap<DataLayer> src = buckets[i];
                    if (src != null && !src.isEmpty()) {
                        next[i] = freeze(src);
                        clonedCount++;
                    }
                }
            } else if (dm == 0L) {
                next = prev;
            } else {
                next = Arrays.copyOf(prev, BUCKETS);
                if (LightAccelState.STATS) {
                    clonedCount = Long.bitCount(dm);
                }
                while (dm != 0L) {
                    int b = Long.numberOfTrailingZeros(dm);
                    dm &= dm - 1L;
                    Long2ObjectOpenHashMap<DataLayer> src = buckets[b];
                    next[b] = (src == null || src.isEmpty()) ? null : freeze(src);
                }
            }
            this.lastSnapBuckets = next;
            if (LightAccelState.STATS) {
                LightAccelState.cowSnapshots.increment();
                if (clonedCount > 0) {
                    LightAccelState.cowDirtyBucketsCloned.add(clonedCount);
                }
            }
            CowBuckets snapshot = new CowBuckets(next);
            snapshot.layers = layers;
            if (cold != null) snapshot.cold = new ColdDirectory(cold);
            return snapshot;
        }
    }

    /** Constructor tail hook for {@code DataLayerStorageMap.<init>}. */
    public static void onDataLayerMapInit(DataLayerStorageMap<?> self, Long2ObjectOpenHashMap<DataLayer> initial) {
        if (!LightAccelState.isCowEnabled() || initial == EMPTY_STUB_MAP || !(self instanceof CowStateHolder holder)) {
            return;
        }
        CowBuckets cb = new CowBuckets();
        if (initial != null && !initial.isEmpty()) {
            var it = initial.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                var e = it.next();
                cb.put(e.getLongKey(), e.getValue());
            }
        }
        holder.marrow$setCowState(cb);
    }

    /**
     * Marks {@code SkyDataLayerStorageMap.topSections} dirty whenever a sky section is added or
     * removed. Intentionally checks {@code cb != null} rather than {@code isCowEnabled()} so
     * toggling {@code lightAccel} off after map creation cannot leave a stale cached snapshot.
     */
    public static void markSkyTopSectionsDirty(SkyLightSectionStorage storage) {
        if (!(storage instanceof LightStorageBridge bridge)) {
            return;
        }
        Object upd = bridge.marrow$updatingSectionData();
        if (upd instanceof CowStateHolder holder) {
            CowBuckets cb = (CowBuckets) holder.marrow$getCowState();
            if (cb != null) {
                cb.topSectionsDirty = true;
            }
        }
    }

    /** Redirect target for {@code this.map.get(key)} inside {@code DataLayerStorageMap.getLayer}. */
    public static Object cowMapGet(Long2ObjectOpenHashMap<DataLayer> rawMap, long key, Object cowState) {
        return cowState != null ? ((CowBuckets) cowState).get(key) : rawMap.get(key);
    }

    /** Head hook for {@code DataLayerStorageMap.hasLayer} when COW buckets are attached. */
    public static boolean cowHasLayer(Object cowState, long key) {
        return ((CowBuckets) cowState).contains(key);
    }

    /** Head hook for {@code DataLayerStorageMap.setLayer} when COW buckets are attached. */
    public static void cowSetLayer(Object cowState, long key, DataLayer dl) {
        ((CowBuckets) cowState).put(key, dl);
    }

    /** Head hook for {@code DataLayerStorageMap.removeLayer} when COW buckets are attached. */
    public static DataLayer cowRemoveLayer(Object cowState, long key) {
        return ((CowBuckets) cowState).remove(key);
    }

    /** Queue-time collapse also covers maps constructed before dynamic acceleration was enabled. */
    public static DataLayer onQueueSectionData(DataLayer layer, DataLayerStorageMap<?> updating) {
        if (!LightAccelState.isResidencyEnabled() || layer == null || layer instanceof CompactDataLayer) return layer;
        CowBuckets cow = cowOf(updating);
        if (cow != null) return cow.layers().compact(layer, false);
        int value = layer.isDefinitelyHomogenous() ? layer.get(0, 0, 0) : LightByteCodec.detectUniform(layer.getData());
        return value < 0 ? layer : new CompactDataLayers.UniformDataLayer(value);
    }

    /** Never gate reads or writes on current configuration. Queued layers may outlive the opt-in. */
    public static DataLayer ensureMutableDataLayer(DataLayer layer, LayerLightSectionStorage<?> storage, long key) {
        if (!(layer instanceof CompactDataLayer)) return layer;
        DataLayer mutable = layer.copy();
        DataLayerStorageMap<?> updating = (DataLayerStorageMap<?>) ((LightStorageBridge) storage).marrow$updatingSectionData();
        updating.setLayer(key, mutable);
        updating.clearCache();
        return mutable;
    }

    public static byte[] readLightBytes(DataLayer layer) {
        return CompactDataLayers.readOnlyBytes(layer);
    }

    /** Head hook for {@code DataLayerStorageMap.copyDataLayer} when COW buckets are attached. */
    public static DataLayer cowCopyDataLayer(Object cowState, long key) {
        return ((CowBuckets) cowState).copyDataLayer(key);
    }

    /** Head hook for {@code BlockDataLayerStorageMap.copy()} when COW buckets are attached. */
    public static Object cowCopyBlockMap(DataLayerStorageMap<?> self, Object cowState) {
        Object copy = ((BlockStorageMapBridge) self).marrow$newBlockCowCopy(EMPTY_STUB_MAP);
        ((CowStateHolder) copy).marrow$setCowState(((CowBuckets) cowState).snapshot());
        return copy;
    }

    /** Head hook for {@code SkyDataLayerStorageMap.copy()} when COW buckets are attached. */
    public static Object cowCopySkyMap(DataLayerStorageMap<?> self, Object cowState) {
        CowBuckets cb = (CowBuckets) cowState;
        SkyStorageMapBridge bridge = (SkyStorageMapBridge) self;
        Long2IntOpenHashMap topSecs = (Long2IntOpenHashMap) bridge.marrow$topSections();
        int lowestY = bridge.marrow$currentLowestY();
        Long2IntOpenHashMap snapTop;
        if (cb.topSectionsDirty || cb.lastSnapTopSections == null || cb.lastSnapLowestY != lowestY
            || cb.lastSnapTopSections.defaultReturnValue() != topSecs.defaultReturnValue()) {
            snapTop = topSecs.clone();
            cb.lastSnapTopSections = snapTop;
            cb.lastSnapLowestY = lowestY;
            cb.topSectionsDirty = false;
            if (LightAccelState.STATS) {
                LightAccelState.cowTopSectionsClones.increment();
            }
        } else {
            snapTop = cb.lastSnapTopSections;
            if (LightAccelState.STATS) {
                LightAccelState.cowTopSectionsZeroCopy.increment();
            }
        }
        Object copy = bridge.marrow$newSkyCowCopy(EMPTY_STUB_MAP, snapTop, lowestY);
        ((CowStateHolder) copy).marrow$setCowState(cb.snapshot());
        return copy;
    }

    // =========================================================================
    // 4 & 5. Split, C2-inlineable BlockLightEngine & SkyLightEngine BFS
    // =========================================================================

    static final class EngineScratch {
        static final int SEC_CACHE_SIZE = 512;
        static final int CHUNK_CACHE_SIZE = 256;
        private static final int OCC_CACHE_SIZE = 64;
        private static final int OCC_CACHE_MASK = OCC_CACHE_SIZE - 1;
        private static final int INITIAL_QUEUE_CAP = 2048;
        private static final int MAX_RETAINED_QUEUE_CAP = 524_288;
        /** Upper bound (longs, 8 MiB) kept warm across consecutive oversized bursts before eviction. */
        private static final int MAX_WARM_QUEUE_CAP = MAX_RETAINED_QUEUE_CAP << 1;
        /** Consecutive passes at or below {@link #MAX_RETAINED_QUEUE_CAP} before dropping a warm queue. */
        static final int OVERSIZE_GRACE_PASSES = 4;
        /** Upper bound (longs, 512 KiB) retained on a drained vanilla {@link LongArrayFIFOQueue}. */
        static final int MAX_RETAINED_FIFO_CAP = 65_536;
        /** Consecutive sub-quarter drains before right-sizing a warm vanilla FIFO via {@code trim()}. */
        static final int FIFO_LOW_OCC_GRACE = 4;
        static final int NODE_SET_BASE_TRIM = 512;
        /** Upper bound (expected keys) kept warm in {@code blockNodesToCheck} across dense passes. */
        static final int NODE_SET_MAX_WARM = 16_384;
        /** Consecutive sparse passes ({@code <= 512} keys) before trimming {@code blockNodesToCheck}. */
        static final int NODE_SET_GRACE_PASSES = 4;
        static final int SKY_COL_BASE_TRIM = 256;
        /** Upper bound (expected columns) kept warm in {@link #updatedSkyCols} across dense passes. */
        static final int SKY_COL_MAX_WARM = 4_096;
        /** Consecutive sparse passes ({@code <= 256} columns) before trimming {@link #updatedSkyCols}. */
        static final int SKY_COL_GRACE_PASSES = 4;
        private static final long[] EMPTY_Q = new long[0];

        static final byte BLK_LOADED = 1;
        static final byte BLK_ALL_AIR = 2;
        static final byte BLK_ALL_OPAQUE = 4;
        static final byte BLK_HAS_EMIT = 8;

        final long[] secKey = new long[SEC_CACHE_SIZE];
        final DataLayer[] secDl = new DataLayer[SEC_CACHE_SIZE];
        final byte[][] secBytes = new byte[SEC_CACHE_SIZE][];
        final boolean[] secEmpty = new boolean[SEC_CACHE_SIZE];
        final LevelChunkSection[] secBlk = new LevelChunkSection[SEC_CACHE_SIZE];
        final byte[] secFlags = new byte[SEC_CACHE_SIZE];
        final long[][] secRaw4 = new long[SEC_CACHE_SIZE][];
        final short[] secPal = new short[SEC_CACHE_SIZE << 4];
        final int[] secAffMask = new int[SEC_CACHE_SIZE];
        final short[] secUsed = new short[SEC_CACHE_SIZE];
        final Object[] packPair = new Object[2];
        int secUsedCount;

        final long[] chkKey = new long[CHUNK_CACHE_SIZE];
        final LightChunk[] chkVal = new LightChunk[CHUNK_CACHE_SIZE];
        final short[] chkUsed = new short[CHUNK_CACHE_SIZE];
        int chkUsedCount;
        VoxelShape[] occA;
        VoxelShape[] occB;
        byte[] occVal;
        long occUsedMask;

        long[] decQ = EMPTY_Q;
        int decH;
        int decT;
        int decMask;
        private boolean decOversizeUsed;
        private int decOversizeGrace;
        long[] incQ = EMPTY_Q;
        int incH;
        int incT;
        int incMask;
        private boolean incOversizeUsed;
        private int incOversizeGrace;
        private int nodesTrimGrace;
        private int skyColsTrimGrace;
        private int fifoLowOccStreak;

        LongOpenHashSet updatedSkyCols;
        int[] skyPropHeights;
        BlockPos.MutableBlockPos mp;

        EngineScratch() {
            Arrays.fill(secKey, Long.MIN_VALUE);
            Arrays.fill(chkKey, Long.MIN_VALUE);
        }

        void clearCaches() {
            int sc = secUsedCount;
            if (sc != 0) {
                secUsedCount = 0;
                short[] su = secUsed;
                for (int i = 0; i < sc; i++) {
                    int s = su[i];
                    secKey[s] = Long.MIN_VALUE;
                    secDl[s] = null;
                    secBytes[s] = null;
                    secEmpty[s] = false;
                    secBlk[s] = null;
                    secFlags[s] = 0;
                    secRaw4[s] = null;
                    secAffMask[s] = 0;
                }
            }
            packPair[0] = null;
            packPair[1] = null;
            int cc = chkUsedCount;
            if (cc != 0) {
                chkUsedCount = 0;
                short[] cu = chkUsed;
                for (int i = 0; i < cc; i++) {
                    int s = cu[i];
                    chkKey[s] = Long.MIN_VALUE;
                    chkVal[s] = null;
                }
            }
            long om = occUsedMask;
            if (om != 0L) {
                occUsedMask = 0L;
                while (om != 0L) {
                    int s = Long.numberOfTrailingZeros(om);
                    om &= om - 1L;
                    occA[s] = null;
                    occB[s] = null;
                    occVal[s] = 0;
                }
            }
            decH = 0;
            decT = 0;
            incH = 0;
            incT = 0;
            if (decQ.length > MAX_RETAINED_QUEUE_CAP) {
                if (decQ.length <= MAX_WARM_QUEUE_CAP && decOversizeUsed) {
                    decOversizeGrace = OVERSIZE_GRACE_PASSES;
                } else if (decQ.length <= MAX_WARM_QUEUE_CAP && decOversizeGrace > 1) {
                    decOversizeGrace--;
                } else {
                    decQ = EMPTY_Q;
                    decMask = 0;
                    decOversizeGrace = 0;
                }
            } else {
                decOversizeGrace = 0;
            }
            decOversizeUsed = false;
            if (incQ.length > MAX_RETAINED_QUEUE_CAP) {
                if (incQ.length <= MAX_WARM_QUEUE_CAP && incOversizeUsed) {
                    incOversizeGrace = OVERSIZE_GRACE_PASSES;
                } else if (incQ.length <= MAX_WARM_QUEUE_CAP && incOversizeGrace > 1) {
                    incOversizeGrace--;
                } else {
                    incQ = EMPTY_Q;
                    incMask = 0;
                    incOversizeGrace = 0;
                }
            } else {
                incOversizeGrace = 0;
            }
            incOversizeUsed = false;
        }

        static int secSlot(int sx, int sy, int sz) {
            // Fold upper sy bits into the high bits of the 3-bit sx/sz fields so any 8x8x8 cube,
            // any 4x32x4 tall neighborhood, and any 256-section vertical column stay conflict-free.
            int yh = sy >> 3;
            int xm = (sx ^ ((yh & 1) << 2) ^ ((yh & 4) >>> 1) ^ ((yh & 16) >>> 4)) & 7;
            int zm = (sz ^ ((yh & 2) << 1) ^ ((yh & 8) >>> 2) ^ ((yh & 32) >>> 5)) & 7;
            return (xm << 6) | (zm << 3) | (sy & 7);
        }

        void pushDec(long pos, long entry) {
            int t = decT;
            long[] q = decQ;
            int live = t - decH;
            if (live >= q.length) {
                q = growDec();
                t = decT;
            } else if (live >= MAX_RETAINED_QUEUE_CAP) {
                decOversizeUsed = true;
            }
            int ti = t & decMask;
            q[ti] = pos;
            q[ti + 1] = entry;
            decT = t + 2;
        }

        private long[] growDec() {
            long[] old = decQ;
            int oldLen = old.length;
            if (oldLen == 0) {
                long[] nq = new long[INITIAL_QUEUE_CAP];
                decQ = nq;
                decMask = INITIAL_QUEUE_CAP - 1;
                decH = 0;
                decT = 0;
                return nq;
            }
            int newLen = oldLen << 1;
            if (newLen <= 0) {
                throw new OutOfMemoryError("Light BFS decrease queue overflow");
            }
            long[] nq = new long[newLen];
            int hi = decH & decMask;
            int first = oldLen - hi;
            System.arraycopy(old, hi, nq, 0, first);
            if (hi > 0) {
                System.arraycopy(old, 0, nq, first, hi);
            }
            decQ = nq;
            decMask = newLen - 1;
            decH = 0;
            decT = oldLen;
            if (newLen > MAX_RETAINED_QUEUE_CAP) {
                decOversizeUsed = true;
            }
            return nq;
        }

        void pushInc(long pos, long entry) {
            int t = incT;
            long[] q = incQ;
            int live = t - incH;
            if (live >= q.length) {
                q = growInc();
                t = incT;
            } else if (live >= MAX_RETAINED_QUEUE_CAP) {
                incOversizeUsed = true;
            }
            int ti = t & incMask;
            q[ti] = pos;
            q[ti + 1] = entry;
            incT = t + 2;
        }

        private long[] growInc() {
            long[] old = incQ;
            int oldLen = old.length;
            if (oldLen == 0) {
                long[] nq = new long[INITIAL_QUEUE_CAP];
                incQ = nq;
                incMask = INITIAL_QUEUE_CAP - 1;
                incH = 0;
                incT = 0;
                return nq;
            }
            int newLen = oldLen << 1;
            if (newLen <= 0) {
                throw new OutOfMemoryError("Light BFS increase queue overflow");
            }
            long[] nq = new long[newLen];
            int hi = incH & incMask;
            int first = oldLen - hi;
            System.arraycopy(old, hi, nq, 0, first);
            if (hi > 0) {
                System.arraycopy(old, 0, nq, first, hi);
            }
            incQ = nq;
            incMask = newLen - 1;
            incH = 0;
            incT = oldLen;
            if (newLen > MAX_RETAINED_QUEUE_CAP) {
                incOversizeUsed = true;
            }
            return nq;
        }

        void clearAndTrimNodes(LongOpenHashSet nodes) {
            int n = nodes.size();
            nodes.clear();
            if (n > NODE_SET_MAX_WARM) {
                nodes.trim(NODE_SET_BASE_TRIM);
                nodesTrimGrace = 0;
            } else if (n > NODE_SET_BASE_TRIM) {
                nodesTrimGrace = NODE_SET_GRACE_PASSES;
            } else if (nodesTrimGrace > 1) {
                nodesTrimGrace--;
            } else {
                nodes.trim(NODE_SET_BASE_TRIM);
                nodesTrimGrace = 0;
            }
        }

        void clearAndTrimSkyCols(LongOpenHashSet cols) {
            int n = cols.size();
            cols.clear();
            if (n > SKY_COL_MAX_WARM) {
                cols.trim(SKY_COL_BASE_TRIM);
                skyColsTrimGrace = 0;
            } else if (n > SKY_COL_BASE_TRIM) {
                skyColsTrimGrace = SKY_COL_GRACE_PASSES;
            } else if (skyColsTrimGrace > 1) {
                skyColsTrimGrace--;
            } else {
                cols.trim(SKY_COL_BASE_TRIM);
                skyColsTrimGrace = 0;
            }
        }

        void ensureEmptyIncCap(int vsz) {
            if (vsz > incQ.length) {
                if (vsz > (1 << 30)) {
                    throw new OutOfMemoryError("Light BFS increase queue overflow");
                }
                int cap = Math.max(INITIAL_QUEUE_CAP, Integer.highestOneBit(vsz - 1) << 1);
                incQ = new long[cap];
                incMask = cap - 1;
            }
            if (vsz > MAX_RETAINED_QUEUE_CAP) {
                incOversizeUsed = true;
            }
        }

        void drainIntoInc(LongArrayFIFOQueue vanInc) {
            int vsz = vanInc.size();
            if (vsz == 0) return;
            int cap = vanInc.capacity();
            // fastutil's dequeueLong() halves the backing array whenever length > 4 and
            // size() <= length / 4. Rotating each element back before clear() keeps size()
            // above the shrink threshold (and below expand()) with zero allocations and zero
            // reflection; exceptional spikes above MAX_RETAINED_FIFO_CAP are trimmed once empty.
            boolean canRotate = cap > 4 && (vsz - 1) > (cap >>> 2);
            if (vsz > 2) {
                if (canRotate || cap <= 4) {
                    fifoLowOccStreak = 0;
                } else if (++fifoLowOccStreak >= FIFO_LOW_OCC_GRACE) {
                    // Right-size to vsz + 1 before draining so this and subsequent steady
                    // smaller batches take the 0-byte rotate path instead of toArray().
                    vanInc.trim();
                    cap = vanInc.capacity();
                    canRotate = cap > 4 && (vsz - 1) > (cap >>> 2);
                    fifoLowOccStreak = 0;
                }
            }
            if (incH == incT) {
                ensureEmptyIncCap(vsz);
                long[] q = incQ;
                if (vsz == 2) {
                    q[0] = vanInc.firstLong();
                    q[1] = vanInc.lastLong();
                    vanInc.clear();
                } else if (vsz == 1) {
                    q[0] = vanInc.firstLong();
                    vanInc.clear();
                } else if (canRotate) {
                    for (int i = 0; i < vsz; i++) {
                        long v = vanInc.dequeueLong();
                        vanInc.enqueue(v);
                        q[i] = v;
                    }
                    vanInc.clear();
                } else if (cap > 4) {
                    long[] snap = vanInc.toArray();
                    System.arraycopy(snap, 0, q, 0, vsz);
                    vanInc.clear();
                } else {
                    for (int i = 0; i < vsz; i++) {
                        q[i] = vanInc.dequeueLong();
                    }
                }
                incH = 0;
                incT = vsz;
            } else if (vsz == 2) {
                long pos = vanInc.firstLong();
                long entry = vanInc.lastLong();
                vanInc.clear();
                pushInc(pos, entry);
            } else if (canRotate && (vsz & 1) == 0) {
                for (int i = 0; i < vsz; i += 2) {
                    long pos = vanInc.dequeueLong();
                    vanInc.enqueue(pos);
                    long entry = vanInc.dequeueLong();
                    vanInc.enqueue(entry);
                    pushInc(pos, entry);
                }
                vanInc.clear();
            } else if (cap > 4 && (vsz & 1) == 0) {
                long[] snap = vanInc.toArray();
                vanInc.clear();
                for (int i = 0; i < vsz; i += 2) {
                    pushInc(snap[i], snap[i + 1]);
                }
            } else {
                while (!vanInc.isEmpty()) {
                    pushInc(vanInc.dequeueLong(), vanInc.dequeueLong());
                }
            }
            if (vanInc.capacity() > MAX_RETAINED_FIFO_CAP) {
                vanInc.trim();
            }
        }

        int fetchSec(DataLayerStorageMap<?> updMap, CowBuckets cow, int sx, int sy, int sz) {
            long k = SectionPos.asLong(sx, sy, sz);
            int s = secSlot(sx, sy, sz);
            if (secKey[s] == k) {
                return s;
            }
            return fetchSecMiss(updMap, cow, s, k);
        }

        private int fetchSecMiss(DataLayerStorageMap<?> updMap, CowBuckets cow, int s, long k) {
            // Keep the primary slot's secBytes/secAffMask intact on 8-chunk X/Z collisions by
            // probing a closed 4-slot XOR subgroup (flipping bits 1..2 of xm and zm, leaving
            // xm&1, zm&1, and sy&7 unchanged so all 26 immediate neighbors stay in disjoint sets)
            // inside the existing 512-slot table with zero extra memory.
            int dst = s;
            if (secKey[s] != Long.MIN_VALUE) {
                int s2 = s ^ 0x120;
                long k2 = secKey[s2];
                if (k2 == k) {
                    return s2;
                }
                int s3 = s ^ 0x090;
                long k3 = secKey[s3];
                if (k3 == k) {
                    return s3;
                }
                int s4 = s ^ 0x1B0;
                long k4 = secKey[s4];
                if (k4 == k) {
                    return s4;
                }
                if (k2 == Long.MIN_VALUE) {
                    dst = s2;
                } else if (k3 == Long.MIN_VALUE) {
                    dst = s3;
                } else if (k4 == Long.MIN_VALUE) {
                    dst = s4;
                }
            }
            if (secKey[dst] == Long.MIN_VALUE) {
                secUsed[secUsedCount++] = (short) dst;
            }
            DataLayer dl = (cow != null) ? cow.get(k) : updMap.getLayer(k);
            secKey[dst] = k;
            secDl[dst] = dl;
            secBytes[dst] = null;
            secEmpty[dst] = (dl == null || dl.isEmpty());
            secBlk[dst] = null;
            secFlags[dst] = 0;
            secRaw4[dst] = null;
            secAffMask[dst] = 0;
            return dst;
        }

        byte[] ensureWritable(DataLayerStorageMap<?> updMap, CowBuckets cow, LongSet changed, int s, long k) {
            if (secKey[s] == k) {
                byte[] b = secBytes[s];
                if (b != null) {
                    return b;
                }
            }
            return ensureWritableMiss(updMap, cow, changed, s, k);
        }

        private byte[] ensureWritableMiss(DataLayerStorageMap<?> updMap, CowBuckets cow, LongSet changed, int s, long k) {
            if (secKey[s] != k) {
                s = fetchSecMiss(updMap, cow, s, k);
                byte[] existing = secBytes[s];
                if (existing != null) {
                    return existing;
                }
            }
            DataLayer dl = secDl[s];
            if (changed.add(k) || dl instanceof CompactDataLayer) {
                if (cow != null) {
                    dl = cow.copyDataLayer(k);
                    // Invalidate DataLayerStorageMap's 2-slot cache so subsequent vanilla reads
                    // (e.g. markNewInconsistencies or fallthrough) never see the pre-copy layer.
                    updMap.clearCache();
                } else {
                    dl = updMap.copyDataLayer(k);
                }
                secDl[s] = dl;
            }
            byte[] b = dl.getData();
            secBytes[s] = b;
            secEmpty[s] = false;
            return b;
        }

        LightChunk getChunk(LightChunkGetter src, int cx, int cz) {
            long k = ChunkPos.pack(cx, cz);
            int s = ((cx & 15) << 4) | (cz & 15);
            if (chkKey[s] == k) {
                return chkVal[s];
            }
            return getChunkMiss(src, cx, cz, s, k);
        }

        private LightChunk getChunkMiss(LightChunkGetter src, int cx, int cz, int s, long k) {
            // Keep the primary 16x16 slot untouched on conflict by probing three symmetric XOR
            // buddies (offset by 8/4/12 in both X and Z) inside the existing 256-slot table.
            int dst = s;
            if (chkKey[s] != Long.MIN_VALUE) {
                int s2 = s ^ 0x88;
                long k2 = chkKey[s2];
                if (k2 == k) {
                    return chkVal[s2];
                }
                int s3 = s ^ 0x44;
                long k3 = chkKey[s3];
                if (k3 == k) {
                    return chkVal[s3];
                }
                int s4 = s ^ 0xCC;
                long k4 = chkKey[s4];
                if (k4 == k) {
                    return chkVal[s4];
                }
                if (k2 == Long.MIN_VALUE) {
                    dst = s2;
                } else if (k3 == Long.MIN_VALUE) {
                    dst = s3;
                } else if (k4 == Long.MIN_VALUE) {
                    dst = s4;
                }
            }
            if (chkKey[dst] == Long.MIN_VALUE) {
                chkUsed[chkUsedCount++] = (short) dst;
            }
            LightChunk c = src.getChunkForLighting(cx, cz);
            chkKey[dst] = k;
            chkVal[dst] = c;
            return c;
        }

        LevelChunkSection getBlkSec(LightChunkGetter src, int s, int sx, int sy, int sz) {
            if ((secFlags[s] & BLK_LOADED) != 0) {
                return secBlk[s];
            }
            return getBlkSecMiss(src, s, sx, sy, sz);
        }

        LevelChunkSection getBlkSecMiss(LightChunkGetter src, int s, int sx, int sy, int sz) {
            LightChunk c = getChunk(src, sx, sz);
            LevelChunkSection bs = null;
            if (c instanceof ChunkAccess ca) {
                int idx = sy - ca.getMinSectionY();
                if (idx >= 0 && idx < ca.getSectionsCount()) {
                    bs = ca.getSection(idx);
                }
            }
            secBlk[s] = bs;
            secRaw4[s] = null;
            byte flags = BLK_LOADED | BLK_HAS_EMIT;
            if (bs != null) {
                if (bs.hasOnlyAir()) {
                    flags = BLK_LOADED | BLK_ALL_AIR;
                } else if (bs.getStates() instanceof PackBridge pb) {
                    flags = decodeBlkPack(pb, s);
                }
            }
            secFlags[s] = flags;
            return bs;
        }

        private byte decodeBlkPack(PackBridge pb, int s) {
            Object[] pair = packPair;
            pb.marrow$readPackData(pair);
            Object palObj = pair[0];
            Object stoObj = pair[1];
            pair[0] = null;
            pair[1] = null;
            if (!(palObj instanceof Palette<?> pal)) {
                return BLK_LOADED | BLK_HAS_EMIT;
            }
            try {
                if (stoObj instanceof ZeroBitStorage) {
                    BlockState st = (BlockState) pal.valueFor(0);
                    if (st == null) {
                        return BLK_LOADED | BLK_HAS_EMIT;
                    }
                    int em = Math.min(15, Math.max(0, st.getLightEmission()));
                    int rawDamp = st.getLightDampening();
                    byte flags = (byte) (BLK_LOADED | (em > 0 ? BLK_HAS_EMIT : 0));
                    if (rawDamp >= 15) {
                        return (byte) (flags | BLK_ALL_OPAQUE);
                    }
                    if (rawDamp <= 0 && isEmptyShape(st)) {
                        return (byte) (flags | BLK_ALL_AIR);
                    }
                    return flags;
                }
                if (!(stoObj instanceof SimpleBitStorage bits) || bits.getSize() != 4096
                    || !(pal instanceof LinearPalette<?> || pal instanceof HashMapPalette<?>)) {
                    return BLK_LOADED | BLK_HAS_EMIT;
                }
                int size = pal.getSize();
                if (size < 1 || size > 256) {
                    return BLK_LOADED | BLK_HAS_EMIT;
                }
                if (bits.getBits() == 4 && size <= 16) {
                    long[] raw = bits.getRaw();
                    if (raw != null && raw.length == 256) {
                        short[] pt = secPal;
                        int base = s << 4;
                        boolean anyEmit = false;
                        boolean allOpaque = true;
                        boolean allAirLike = true;
                        for (int id = 0; id < size; id++) {
                            BlockState st = (BlockState) pal.valueFor(id);
                            if (st == null) {
                                return BLK_LOADED | BLK_HAS_EMIT;
                            }
                            int rawDamp = st.getLightDampening();
                            int damp = Math.min(15, Math.max(1, rawDamp));
                            boolean emp = isEmptyShape(st);
                            int em = Math.min(15, Math.max(0, st.getLightEmission()));
                            if (em > 0) anyEmit = true;
                            if (rawDamp < 15) allOpaque = false;
                            if (rawDamp > 0 || !emp) allAirLike = false;
                            pt[base | id] = (short) (damp | (emp ? 16 : 0) | (em << 8));
                        }
                        for (int id = size; id < 16; id++) {
                            pt[base | id] = (short) -1;
                        }
                        byte flags = (byte) (BLK_LOADED | (anyEmit ? BLK_HAS_EMIT : 0));
                        if (allOpaque) {
                            if (anyEmit) secRaw4[s] = raw;
                            return (byte) (flags | BLK_ALL_OPAQUE);
                        }
                        if (allAirLike) {
                            if (anyEmit) secRaw4[s] = raw;
                            return (byte) (flags | BLK_ALL_AIR);
                        }
                        secRaw4[s] = raw;
                        return flags;
                    }
                }
                boolean anyEmit = false;
                boolean allOpaque = true;
                for (int id = 0; id < size; id++) {
                    BlockState st = (BlockState) pal.valueFor(id);
                    if (st == null) {
                        return BLK_LOADED | BLK_HAS_EMIT;
                    }
                    if (st.getLightEmission() > 0) anyEmit = true;
                    if (st.getLightDampening() < 15) allOpaque = false;
                }
                byte flags = (byte) (BLK_LOADED | (anyEmit ? BLK_HAS_EMIT : 0));
                return allOpaque ? (byte) (flags | BLK_ALL_OPAQUE) : flags;
            } catch (RuntimeException ignored) {
                secRaw4[s] = null;
                return BLK_LOADED | BLK_HAS_EMIT;
            }
        }

        boolean faceShapeOccludes(VoxelShape s1, VoxelShape s2) {
            VoxelShape blk = Shapes.block();
            if (s1 == blk || s2 == blk) {
                return true;
            }
            VoxelShape emp = Shapes.empty();
            if (s1 == emp && s2 == emp) {
                return false;
            }
            return faceShapeOccludesCached(s1, s2);
        }

        private boolean faceShapeOccludesCached(VoxelShape s1, VoxelShape s2) {
            int sum = System.identityHashCode(s1) + System.identityHashCode(s2);
            int slot = (sum ^ (sum >>> 7)) & OCC_CACHE_MASK;
            VoxelShape[] aArr = occA;
            if (aArr != null) {
                VoxelShape a = aArr[slot];
                VoxelShape b = occB[slot];
                if ((a == s1 && b == s2) || (a == s2 && b == s1)) {
                    return occVal[slot] == 2;
                }
            }
            return faceShapeOccludesMiss(s1, s2, slot);
        }

        private boolean faceShapeOccludesMiss(VoxelShape s1, VoxelShape s2, int slot) {
            boolean res = Shapes.faceShapeOccludes(s1, s2);
            if (occA == null) {
                occA = new VoxelShape[OCC_CACHE_SIZE];
                occB = new VoxelShape[OCC_CACHE_SIZE];
                occVal = new byte[OCC_CACHE_SIZE];
            }
            occA[slot] = s1;
            occB[slot] = s2;
            occVal[slot] = res ? (byte) 2 : (byte) 1;
            occUsedMask |= (1L << slot);
            return res;
        }

        BlockState getBlockStateFallback(
            LightChunkGetter src, int s, int sx, int sy, int sz, int x, int y, int z,
            BlockState air, BlockState bedrock
        ) {
            LevelChunkSection bs = secBlk[s];
            return (bs != null)
                ? bs.getBlockState(x & 15, y & 15, z & 15)
                : getBlockState(src, s, sx, sy, sz, x, y, z, air, bedrock);
        }

        BlockState getBlockState(
            LightChunkGetter src, int s, int sx, int sy, int sz, int x, int y, int z,
            BlockState air, BlockState bedrock
        ) {
            LevelChunkSection bs = getBlkSec(src, s, sx, sy, sz);
            if (bs != null) {
                return bs.hasOnlyAir() ? air : bs.getBlockState(x & 15, y & 15, z & 15);
            }
            LightChunk c = getChunk(src, sx, sz);
            if (c == null) {
                return bedrock;
            }
            if (c instanceof ChunkAccess) {
                return air;
            }
            BlockPos.MutableBlockPos pos = mp;
            if (pos == null) {
                pos = new BlockPos.MutableBlockPos();
                mp = pos;
            }
            return c.getBlockState(pos.set(x, y, z));
        }

        /**
         * Inserts every unmarked neighbor section in {@code [x0..x1] x [y0..y1] x [z0..z1]}
         * (where {@code 0/1/2} represent offsets {@code -1/0/+1} from {@code (sx, sy, sz)}) into
         * {@code affected} and records each inserted offset in {@link #secAffMask}{@code [s]}.
         * Because every caller's box contains {@code (1, 1, 1)}, {@code secAffMask[s]} stays
         * downward-closed toward the center bit {@code 13}, so testing the extreme offset bit(s)
         * suffices to prove all enclosed neighbors are already present.
         */
        private void addAffectedBox(
            LongSet affected, int s, int sx, int sy, int sz,
            int x0, int x1, int y0, int y1, int z0, int z1, int mask
        ) {
            for (int ix = x0; ix <= x1; ix++) {
                int bx = ix * 9;
                for (int iy = y0; iy <= y1; iy++) {
                    int bxy = bx + iy * 3;
                    for (int iz = z0; iz <= z1; iz++) {
                        int bit = 1 << (bxy + iz);
                        if ((mask & bit) == 0) {
                            mask |= bit;
                            affected.add(SectionPos.asLong(sx + ix - 1, sy + iy - 1, sz + iz - 1));
                        }
                    }
                }
            }
            secAffMask[s] = mask;
        }

        void markAffected(LongSet affected, int s, long k, int x, int y, int z) {
            int lx = x & 15, ly = y & 15, lz = z & 15;
            int cx = ((lx + 15) >>> 4) + ((lx + 1) >>> 4);
            int cy = ((ly + 15) >>> 4) + ((ly + 1) >>> 4);
            int cz = ((lz + 15) >>> 4) + ((lz + 1) >>> 4);
            int bit = 1 << (cx * 9 + cy * 3 + cz);
            if ((secAffMask[s] & bit) == 0) {
                markAffectedMiss(affected, s, k, x, y, z, bit);
            }
        }

        private void markAffectedMiss(LongSet affected, int s, long k, int x, int y, int z, int bit) {
            if (bit == (1 << 13)) {
                secAffMask[s] |= bit;
                affected.add(k);
                return;
            }
            int lx = x & 15, ly = y & 15, lz = z & 15;
            addAffectedBox(
                affected, s, x >> 4, y >> 4, z >> 4,
                (lx == 0) ? 0 : 1, (lx == 15) ? 2 : 1,
                (ly == 0) ? 0 : 1, (ly == 15) ? 2 : 1,
                (lz == 0) ? 0 : 1, (lz == 15) ? 2 : 1,
                secAffMask[s]);
        }

        void markAffectedStrip(
            LongSet affected, int s, long sk, int x, int z, int yLo, int yHi, boolean onEdgeXZ
        ) {
            int mask = secAffMask[s];
            int y0 = ((yLo & 15) == 0) ? 0 : 1;
            int y1 = ((yHi & 15) == 15) ? 2 : 1;
            if (!onEdgeXZ && y0 == 1 && y1 == 1) {
                if ((mask & (1 << 13)) == 0) {
                    secAffMask[s] = mask | (1 << 13);
                    affected.add(sk);
                }
                return;
            }
            int lx = x & 15, lz = z & 15;
            int x0 = (lx == 0) ? 0 : 1, x1 = (lx == 15) ? 2 : 1;
            int z0 = (lz == 0) ? 0 : 1, z1 = (lz == 15) ? 2 : 1;
            int cx = (x0 == 0) ? 0 : x1;
            int cz = (z0 == 0) ? 0 : z1;
            int base = cx * 9 + cz;
            int need = (1 << (base + y0 * 3)) | (1 << (base + y1 * 3));
            if ((mask & need) == need) {
                return;
            }
            addAffectedBox(affected, s, x >> 4, yLo >> 4, z >> 4, x0, x1, y0, y1, z0, z1, mask);
        }
    }

    private static EngineScratch scratchOf(LightEngineBridge bridge) {
        EngineScratch s = (EngineScratch) bridge.marrow$getEngineScratch();
        if (s == null) {
            s = new EngineScratch();
            bridge.marrow$setEngineScratch(s);
        }
        return s;
    }

    static CowBuckets cowOf(DataLayerStorageMap<?> map) {
        return (map instanceof CowStateHolder holder) ? (CowBuckets) holder.marrow$getCowState() : null;
    }

    private static int getNibble(byte[] arr, int lx, int ly, int lz) {
        int li = (ly << 8) | (lz << 4) | lx;
        int b = arr[li >>> 1];
        return ((li & 1) == 0 ? b : (b >>> 4)) & 15;
    }

    private static void setNibble(byte[] arr, int lx, int ly, int lz, int val) {
        int li = (ly << 8) | (lz << 4) | lx;
        int bi = li >>> 1;
        int old = arr[bi];
        arr[bi] = (byte) ((li & 1) == 0 ? ((old & 0xF0) | (val & 15)) : ((old & 0x0F) | ((val & 15) << 4)));
    }

    private static int fastGetEmission(
        LightChunkGetter chunkSrc, LongSet colsWithSrc, long posLong,
        int sx, int sz, BlockState st, BlockState air
    ) {
        if (st == air) {
            return 0;
        }
        int em = Mc264BlockExtras.hasAnyLightImitates()
            ? Mc264BlockExtras.getBlockLightEmission(st, chunkSrc, posLong)
            : st.getLightEmission();
        if (em <= 0) {
            return 0;
        }
        return colsWithSrc.contains(SectionPos.getZeroNode(sx, sz)) ? em : 0;
    }

    /**
     * Head hook for {@code LightEngine.runLightUpdates()}. Returns {@code -1} to fall through to
     * vanilla when disabled, on idle swaps, or on large initial worldgen seed batches.
     */
    public static int runLightUpdates(LightEngine<?, ?> self) {
        if (!(self instanceof LightEngineBridge bridge)) {
            return -1;
        }
        if (self instanceof BlockLightEngine ble && LightAccelState.isBlockBfsEnabled()) {
            return runBlockLightUpdates(ble, bridge);
        }
        if (self instanceof SkyLightEngine sle && LightAccelState.isSkyBfsEnabled()) {
            return runSkyLightUpdates(sle, bridge);
        }
        return -1;
    }

    private static int runBlockLightUpdates(BlockLightEngine ble, LightEngineBridge engBridge) {
        LongOpenHashSet nodes = (LongOpenHashSet) engBridge.marrow$blockNodesToCheck();
        LongArrayFIFOQueue vanDec = (LongArrayFIFOQueue) engBridge.marrow$decreaseQueue();
        LongArrayFIFOQueue vanInc = (LongArrayFIFOQueue) engBridge.marrow$increaseQueue();
        if (nodes.isEmpty() && vanDec.isEmpty() && vanInc.isEmpty()) {
            return -1;
        }
        if (!(engBridge.marrow$storage() instanceof LightStorageBridge stBridge)) {
            return -1;
        }
        if (LightAccelState.STATS) {
            LightAccelState.blockBfsRuns.increment();
        }
        EngineScratch sc = scratchOf(engBridge);
        int steps = 0;
        try {
            LightChunkGetter chunkSrc = (LightChunkGetter) engBridge.marrow$chunkSource();
            DataLayerStorageMap<?> updMap = (DataLayerStorageMap<?>) stBridge.marrow$updatingSectionData();
            CowBuckets cow = cowOf(updMap);
            LongSet changed = (LongSet) stBridge.marrow$changedSections();
            LongSet affected = (LongSet) stBridge.marrow$affectedSections();
            LongSet colsWithSrc = (LongSet) stBridge.marrow$columnsWithSources();

            boolean bulkInitial = nodes.isEmpty() && vanDec.isEmpty() && vanInc.size() > 512;
            while (!vanDec.isEmpty()) {
                sc.pushDec(vanDec.dequeueLong(), vanDec.dequeueLong());
            }
            if (!vanInc.isEmpty()) {
                if (bulkInitial) {
                    drainAndPreseedBlockInc(sc, vanInc, updMap, cow, changed, affected);
                } else {
                    sc.drainIntoInc(vanInc);
                }
            }

            BlockState air = BlockHolder.AIR;
            BlockState bedrock = BlockHolder.BEDROCK;
            if (!nodes.isEmpty()) {
                blockCheckNodes(sc, chunkSrc, updMap, cow, changed, affected, colsWithSrc, nodes, air, bedrock);
            }
            if (sc.decH != sc.decT) {
                steps += blockPropagateDecrease(sc, chunkSrc, updMap, cow, changed, affected, colsWithSrc, air, bedrock);
            }
            if (sc.incH != sc.incT) {
                steps += blockPropagateIncrease(sc, chunkSrc, updMap, cow, changed, affected, air, bedrock);
            }
        } finally {
            sc.clearCaches();
        }
        engBridge.marrow$clearChunkCache();
        stBridge.marrow$markNewInconsistencies(ble);
        stBridge.marrow$swapSectionMap();
        return steps;
    }

    static void blockCheckNodes(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap,
        CowBuckets cow, LongSet changed, LongSet affected, LongSet colsWithSrc,
        LongOpenHashSet nodes, BlockState air, BlockState bedrock
    ) {
        LongIterator it = nodes.iterator();
        while (it.hasNext()) {
            long pos = it.nextLong();
            int x = BlockPos.getX(pos);
            int y = BlockPos.getY(pos);
            int z = BlockPos.getZ(pos);
            int sx = x >> 4, sy = y >> 4, sz = z >> 4;
            int s = sc.fetchSec(updMap, cow, sx, sy, sz);
            DataLayer dl = sc.secDl[s];
            if (dl == null) {
                continue;
            }
            long sk = sc.secKey[s];
            BlockState st = sc.getBlockState(chunkSrc, s, sx, sy, sz, x, y, z, air, bedrock);
            int em = fastGetEmission(chunkSrc, colsWithSrc, pos, sx, sz, st, air);
            int old = sc.secEmpty[s]
                ? 0
                : (sc.secBytes[s] != null
                    ? getNibble(sc.secBytes[s], x & 15, y & 15, z & 15)
                    : dl.get(x & 15, y & 15, z & 15));
            if (em < old) {
                byte[] wb = sc.ensureWritable(updMap, cow, changed, s, sk);
                setNibble(wb, x & 15, y & 15, z & 15, 0);
                sc.markAffected(affected, s, sk, x, y, z);
                sc.pushDec(pos, LightEngine.QueueEntry.decreaseAllDirections(old));
            } else if (em < 15 && (!sc.secEmpty[s]
                || (x & 15) == 0 || (x & 15) == 15
                || (y & 15) == 0 || (y & 15) == 15
                || (z & 15) == 0 || (z & 15) == 15)) {
                // At em == 15 the emission queued below already saturates pos before any
                // neighbor's <=14 return from PULL_LIGHT_IN_ENTRY (threshold 0) is popped.
                sc.pushDec(pos, BfsConstants.PULL_LIGHT_IN_ENTRY);
            }
            if (em > 0) {
                sc.pushInc(pos, LightEngine.QueueEntry.increaseLightFromEmission(em, isEmptyShape(st)));
            }
        }
        sc.clearAndTrimNodes(nodes);
    }

    private static int blockPropagateDecrease(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap,
        CowBuckets cow, LongSet changed, LongSet affected, LongSet colsWithSrc,
        BlockState air, BlockState bedrock
    ) {
        long[] decSkip = BfsConstants.DEC_SKIP_MASK;
        long[] incOnly = BfsConstants.INC_ONLY_MASK;
        boolean hasLightImitates = Mc264BlockExtras.hasAnyLightImitates();
        int steps = 0;
        while (sc.decH != sc.decT) {
            int hi = sc.decH & sc.decMask;
            long pos = sc.decQ[hi];
            long entry = sc.decQ[hi + 1];
            sc.decH += 2;
            int thr = LightEngine.QueueEntry.getFromLevel(entry) - 1;
            int px = BlockPos.getX(pos), py = BlockPos.getY(pos), pz = BlockPos.getZ(pos);
            int psx = px >> 4, psy = py >> 4, psz = pz >> 4;
            int ps = sc.fetchSec(updMap, cow, psx, psy, psz);
            long pk = sc.secKey[ps];
            DataLayer pDl = sc.secDl[ps];
            byte[] pBytes = sc.secBytes[ps];
            boolean pEmpty = sc.secEmpty[ps];
            int plx = px & 15, ply = py & 15, plz = pz & 15;
            if (!pEmpty && pBytes != null && !hasLightImitates
                && plx > 0 && plx < 15 && ply > 0 && ply < 15 && plz > 0 && plz < 15) {
                byte pFlags = sc.secFlags[ps];
                if ((pFlags & EngineScratch.BLK_LOADED) == 0) {
                    sc.getBlkSecMiss(chunkSrc, ps, psx, psy, psz);
                    pFlags = sc.secFlags[ps];
                }
                if ((pFlags & EngineScratch.BLK_HAS_EMIT) == 0) {
                    propagateDecreaseInteriorNoEmit(sc, affected, ps, pk, pBytes, px, py, pz, plx, ply, plz, entry, thr);
                    steps++;
                    continue;
                }
                long[] pRaw4 = sc.secRaw4[ps];
                if (pRaw4 != null) {
                    propagateDecreaseInteriorRaw4(
                        sc, chunkSrc, affected, colsWithSrc, ps, pk, pBytes, pRaw4,
                        psx, psy, psz, px, py, pz, plx, ply, plz, entry, thr, air, bedrock);
                    steps++;
                    continue;
                }
            }

            for (int d = 0; d < 6; d++) {
                if ((entry & (1L << (d + 4))) == 0L) continue;
                int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                int nsx = nx >> 4, nsy = ny >> 4, nsz = nz >> 4;
                boolean sameSec = (nsx == psx && nsy == psy && nsz == psz);
                int ns;
                long nk;
                DataLayer nDl;
                byte[] nBytes;
                if (sameSec) {
                    if (pEmpty) continue;
                    ns = ps; nk = pk; nDl = pDl; nBytes = pBytes;
                } else {
                    ns = sc.fetchSec(updMap, cow, nsx, nsy, nsz);
                    if (sc.secEmpty[ns]) continue;
                    nDl = sc.secDl[ns]; nk = sc.secKey[ns]; nBytes = sc.secBytes[ns];
                }
                int nOld = (nBytes != null)
                    ? getNibble(nBytes, nx & 15, ny & 15, nz & 15)
                    : nDl.get(nx & 15, ny & 15, nz & 15);
                if (nOld == 0) continue;
                long nPos = BlockPos.asLong(nx, ny, nz);
                if (nOld <= thr) {
                    if ((sc.secFlags[ns] & EngineScratch.BLK_LOADED) == 0) {
                        sc.getBlkSecMiss(chunkSrc, ns, nsx, nsy, nsz);
                    }
                    int em = 0;
                    boolean nEmpty = true;
                    if (hasLightImitates) {
                        BlockState nSt = sc.getBlockState(chunkSrc, ns, nsx, nsy, nsz, nx, ny, nz, air, bedrock);
                        em = fastGetEmission(chunkSrc, colsWithSrc, nPos, nsx, nsz, nSt, air);
                        if (em > 0) nEmpty = isEmptyShape(nSt);
                    } else if ((sc.secFlags[ns] & EngineScratch.BLK_HAS_EMIT) != 0) {
                        long[] raw4 = sc.secRaw4[ns];
                        int prop = (raw4 != null)
                            ? sc.secPal[(ns << 4) | ((int) (raw4[((ny & 15) << 4) | (nz & 15)] >>> ((nx & 15) << 2)) & 15)]
                            : -1;
                        if (prop >= 0) {
                            int rawEm = (prop >>> 8) & 15;
                            if (rawEm > 0 && colsWithSrc.contains(SectionPos.getZeroNode(nsx, nsz))) {
                                em = rawEm;
                                nEmpty = (prop & 16) != 0;
                            }
                        } else {
                            BlockState nSt = sc.getBlockStateFallback(chunkSrc, ns, nsx, nsy, nsz, nx, ny, nz, air, bedrock);
                            em = fastGetEmission(chunkSrc, colsWithSrc, nPos, nsx, nsz, nSt, air);
                            if (em > 0) nEmpty = isEmptyShape(nSt);
                        }
                    }
                    byte[] wb = (nBytes != null) ? nBytes : sc.ensureWritable(updMap, cow, changed, ns, nk);
                    if (sameSec) { pBytes = wb; pEmpty = false; }
                    setNibble(wb, nx & 15, ny & 15, nz & 15, 0);
                    sc.markAffected(affected, ns, nk, nx, ny, nz);
                    if (em < nOld) {
                        sc.pushDec(nPos, decSkip[d] | nOld);
                    }
                    if (em > 0) {
                        sc.pushInc(nPos, LightEngine.QueueEntry.increaseLightFromEmission(em, nEmpty));
                    }
                } else {
                    sc.pushInc(nPos, incOnly[d] | nOld);
                }
            }
            steps++;
        }
        sc.decH = 0;
        sc.decT = 0;
        return steps;
    }

    private static void propagateDecreaseInteriorNoEmit(
        EngineScratch sc, LongSet affected, int ps, long pk, byte[] pBytes,
        int px, int py, int pz, int plx, int ply, int plz, long entry, int thr
    ) {
        long[] decSkip = BfsConstants.DEC_SKIP_MASK;
        long[] incOnly = BfsConstants.INC_ONLY_MASK;
        int pLi = (ply << 8) | (plz << 4) | plx;
        boolean noMark = (plx >= 2 && plx <= 13 && ply >= 2 && ply <= 13 && plz >= 2 && plz <= 13
            && (sc.secAffMask[ps] & (1 << 13)) != 0);
        boolean skipFullReturn = entry < 0L && thr == 14;
        for (int d = 0; d < 6; d++) {
            if ((entry & (1L << (d + 4))) == 0L) continue;
            int nLi = pLi + DLI[d];
            int bi = nLi >>> 1;
            int oldByte = pBytes[bi];
            int nOld = ((nLi & 1) == 0 ? oldByte : (oldByte >>> 4)) & 15;
            if (nOld == 0) continue;
            if (nOld <= thr) {
                int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                long nPos = BlockPos.asLong(nx, ny, nz);
                pBytes[bi] = (byte) ((nLi & 1) == 0 ? (oldByte & 0xF0) : (oldByte & 0x0F));
                if (!noMark) {
                    sc.markAffected(affected, ps, pk, nx, ny, nz);
                }
                sc.pushDec(nPos, decSkip[d] | nOld);
            } else if (!skipFullReturn) {
                int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                sc.pushInc(BlockPos.asLong(nx, ny, nz), incOnly[d] | nOld);
            }
        }
    }

    private static void propagateDecreaseInteriorRaw4(
        EngineScratch sc, LightChunkGetter chunkSrc, LongSet affected, LongSet colsWithSrc,
        int ps, long pk, byte[] pBytes, long[] pRaw4,
        int psx, int psy, int psz, int px, int py, int pz, int plx, int ply, int plz,
        long entry, int thr, BlockState air, BlockState bedrock
    ) {
        long[] decSkip = BfsConstants.DEC_SKIP_MASK;
        long[] incOnly = BfsConstants.INC_ONLY_MASK;
        short[] secPal = sc.secPal;
        int pPalBase = ps << 4;
        int pLi = (ply << 8) | (plz << 4) | plx;
        boolean noMark = (plx >= 2 && plx <= 13 && ply >= 2 && ply <= 13 && plz >= 2 && plz <= 13
            && (sc.secAffMask[ps] & (1 << 13)) != 0);
        int colChecked = 0; // 0 = unchecked, 1 = no src, 2 = has src
        for (int d = 0; d < 6; d++) {
            if ((entry & (1L << (d + 4))) == 0L) continue;
            int nLi = pLi + DLI[d];
            int bi = nLi >>> 1;
            int oldByte = pBytes[bi];
            int nOld = ((nLi & 1) == 0 ? oldByte : (oldByte >>> 4)) & 15;
            if (nOld == 0) continue;
            int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
            long nPos = BlockPos.asLong(nx, ny, nz);
            if (nOld <= thr) {
                int id = (int) (pRaw4[nLi >>> 4] >>> ((nLi & 15) << 2)) & 15;
                int prop = secPal[pPalBase | id];
                int em = 0;
                boolean nEmpty = true;
                if (prop >= 0) {
                    int rawEm = (prop >>> 8) & 15;
                    if (rawEm > 0) {
                        if (colChecked == 0) {
                            colChecked = colsWithSrc.contains(SectionPos.getZeroNode(psx, psz)) ? 2 : 1;
                        }
                        if (colChecked == 2) {
                            em = rawEm;
                            nEmpty = (prop & 16) != 0;
                        }
                    }
                } else {
                    BlockState nSt = sc.getBlockStateFallback(chunkSrc, ps, psx, psy, psz, nx, ny, nz, air, bedrock);
                    em = fastGetEmission(chunkSrc, colsWithSrc, nPos, psx, psz, nSt, air);
                    if (em > 0) nEmpty = isEmptyShape(nSt);
                }
                pBytes[bi] = (byte) ((nLi & 1) == 0 ? (oldByte & 0xF0) : (oldByte & 0x0F));
                if (!noMark) {
                    sc.markAffected(affected, ps, pk, nx, ny, nz);
                }
                if (em < nOld) {
                    sc.pushDec(nPos, decSkip[d] | nOld);
                }
                if (em > 0) {
                    sc.pushInc(nPos, LightEngine.QueueEntry.increaseLightFromEmission(em, nEmpty));
                }
            } else {
                sc.pushInc(nPos, incOnly[d] | nOld);
            }
        }
    }

    private static int fallbackInteriorProp(
        EngineScratch sc, LightChunkGetter chunkSrc, int ps, int psx, int psy, int psz,
        int nx, int ny, int nz, int d, int fromLvl, int nOld, BlockState air, BlockState bedrock
    ) {
        BlockState nSt = sc.getBlockStateFallback(chunkSrc, ps, psx, psy, psz, nx, ny, nz, air, bedrock);
        if (nSt == air) {
            return 1 | 16;
        }
        int damp = Math.min(15, Math.max(1, nSt.getLightDampening()));
        if (fromLvl - damp <= nOld) {
            return -1;
        }
        boolean nEmpty = isEmptyShape(nSt);
        if (!nEmpty && sc.faceShapeOccludes(
            Shapes.empty(), LightEngine.getOcclusionShape(nSt, BfsConstants.OPP_DIRS[d]))) {
            return -1;
        }
        return damp | (nEmpty ? 16 : 0);
    }

    private static boolean isOccludedFromEmpty(
        EngineScratch sc, LightChunkGetter chunkSrc, int ps, int psx, int psy, int psz,
        int nx, int ny, int nz, int d, BlockState air, BlockState bedrock
    ) {
        BlockState nSt = sc.getBlockState(chunkSrc, ps, psx, psy, psz, nx, ny, nz, air, bedrock);
        return sc.faceShapeOccludes(Shapes.empty(), LightEngine.getOcclusionShape(nSt, BfsConstants.OPP_DIRS[d]));
    }

    private static void propagateInteriorAir(
        EngineScratch sc, LongSet affected, int ps, long pk, byte[] pBytes,
        int px, int py, int pz, int plx, int ply, int plz, long entry, int maxNbr
    ) {
        long[] incSkipEmpty = BfsConstants.INC_SKIP_EMPTY_MASK;
        int pLi = (ply << 8) | (plz << 4) | plx;
        boolean noMark = (plx >= 2 && plx <= 13 && ply >= 2 && ply <= 13 && plz >= 2 && plz <= 13
            && (sc.secAffMask[ps] & (1 << 13)) != 0);
        for (int d = 0; d < 6; d++) {
            if ((entry & (1L << (d + 4))) == 0L) continue;
            int nLi = pLi + DLI[d];
            int bi = nLi >>> 1;
            int oldByte = pBytes[bi];
            int nOld = ((nLi & 1) == 0 ? oldByte : (oldByte >>> 4)) & 15;
            if (maxNbr <= nOld) continue;
            pBytes[bi] = (byte) ((nLi & 1) == 0 ? ((oldByte & 0xF0) | maxNbr) : ((oldByte & 0x0F) | (maxNbr << 4)));
            int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
            if (!noMark) {
                sc.markAffected(affected, ps, pk, nx, ny, nz);
            }
            if (maxNbr > 1) {
                sc.pushInc(BlockPos.asLong(nx, ny, nz), incSkipEmpty[d] | maxNbr);
            }
        }
    }

    private static void propagateInteriorRaw4(
        EngineScratch sc, LightChunkGetter chunkSrc, LongSet affected,
        int ps, long pk, byte[] pBytes, long[] pRaw4,
        int psx, int psy, int psz, int px, int py, int pz, int plx, int ply, int plz,
        long entry, int fromLvl, int maxNbr, BlockState air, BlockState bedrock
    ) {
        long[] incSkipEmpty = BfsConstants.INC_SKIP_EMPTY_MASK;
        long[] incSkipSolid = BfsConstants.INC_SKIP_SOLID_MASK;
        short[] secPal = sc.secPal;
        int pPalBase = ps << 4;
        int pLi = (ply << 8) | (plz << 4) | plx;
        boolean noMark = (plx >= 2 && plx <= 13 && ply >= 2 && ply <= 13 && plz >= 2 && plz <= 13
            && (sc.secAffMask[ps] & (1 << 13)) != 0);
        for (int d = 0; d < 6; d++) {
            if ((entry & (1L << (d + 4))) == 0L) continue;
            int nLi = pLi + DLI[d];
            int bi = nLi >>> 1;
            int oldByte = pBytes[bi];
            int nOld = ((nLi & 1) == 0 ? oldByte : (oldByte >>> 4)) & 15;
            if (maxNbr <= nOld) continue;
            int id = (int) (pRaw4[nLi >>> 4] >>> ((nLi & 15) << 2)) & 15;
            int prop = secPal[pPalBase | id];
            int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
            int newLvl;
            boolean nEmpty;
            if (prop >= 0) {
                newLvl = fromLvl - (prop & 15);
                if (newLvl <= nOld) continue;
                nEmpty = (prop & 16) != 0;
                if (!nEmpty && isOccludedFromEmpty(sc, chunkSrc, ps, psx, psy, psz, nx, ny, nz, d, air, bedrock)) {
                    continue;
                }
            } else {
                prop = fallbackInteriorProp(sc, chunkSrc, ps, psx, psy, psz, nx, ny, nz, d, fromLvl, nOld, air, bedrock);
                if (prop < 0) continue;
                newLvl = fromLvl - (prop & 15);
                nEmpty = (prop & 16) != 0;
            }
            pBytes[bi] = (byte) ((nLi & 1) == 0 ? ((oldByte & 0xF0) | newLvl) : ((oldByte & 0x0F) | (newLvl << 4)));
            if (!noMark) {
                sc.markAffected(affected, ps, pk, nx, ny, nz);
            }
            if (newLvl > 1) {
                sc.pushInc(BlockPos.asLong(nx, ny, nz),
                    (nEmpty ? incSkipEmpty[d] : incSkipSolid[d]) | newLvl);
            }
        }
    }

    private static void drainAndPreseedBlockInc(
        EngineScratch sc, LongArrayFIFOQueue vanInc,
        DataLayerStorageMap<?> updMap, CowBuckets cow,
        LongSet changed, LongSet affected
    ) {
        int vsz = vanInc.size();
        if (vsz == 0) return;
        boolean wasEmpty = sc.incH == sc.incT;
        sc.drainIntoInc(vanInc);
        if (wasEmpty) {
            long[] q = sc.incQ;
            int end = sc.incT;
            for (int t = 0; t < end; t += 2) {
                long entry = q[t + 1];
                if ((entry & 2048L) != 0L) {
                    long pos = q[t];
                    int px = BlockPos.getX(pos), py = BlockPos.getY(pos), pz = BlockPos.getZ(pos);
                    int ps = sc.fetchSec(updMap, cow, px >> 4, py >> 4, pz >> 4);
                    DataLayer pDl = sc.secDl[ps];
                    if (pDl != null) {
                        int fromLvl = (int) (entry & 15L);
                        byte[] pBytes = sc.secBytes[ps];
                        int stored = sc.secEmpty[ps]
                            ? 0
                            : (pBytes != null ? getNibble(pBytes, px & 15, py & 15, pz & 15) : pDl.get(px & 15, py & 15, pz & 15));
                        if (stored < fromLvl) {
                            long pk = sc.secKey[ps];
                            byte[] wb = (pBytes != null) ? pBytes : sc.ensureWritable(updMap, cow, changed, ps, pk);
                            setNibble(wb, px & 15, py & 15, pz & 15, fromLvl);
                            sc.markAffected(affected, ps, pk, px, py, pz);
                        }
                    }
                }
            }
        }
    }

    private static int blockPropagateIncrease(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap,
        CowBuckets cow, LongSet changed, LongSet affected,
        BlockState air, BlockState bedrock
    ) {
        Direction[] dirs = BfsConstants.DIRS;
        Direction[] oppDirs = BfsConstants.OPP_DIRS;
        long[] incSkipEmpty = BfsConstants.INC_SKIP_EMPTY_MASK;
        long[] incSkipSolid = BfsConstants.INC_SKIP_SOLID_MASK;
        int steps = 0;
        while (sc.incH != sc.incT) {
            int hi = sc.incH & sc.incMask;
            long pos = sc.incQ[hi];
            long entry = sc.incQ[hi + 1];
            sc.incH += 2;
            int px = BlockPos.getX(pos), py = BlockPos.getY(pos), pz = BlockPos.getZ(pos);
            int psx = px >> 4, psy = py >> 4, psz = pz >> 4;
            int ps = sc.fetchSec(updMap, cow, psx, psy, psz);
            DataLayer pDl = sc.secDl[ps];
            if (pDl == null) {
                steps++;
                continue;
            }
            byte[] pBytes = sc.secBytes[ps];
            boolean pEmpty = sc.secEmpty[ps];
            int stored = pEmpty
                ? 0
                : (pBytes != null ? getNibble(pBytes, px & 15, py & 15, pz & 15) : pDl.get(px & 15, py & 15, pz & 15));
            int fromLvl = (int) (entry & 15L);
            long pk = sc.secKey[ps];
            if ((entry & 2048L) != 0L && stored < fromLvl) {
                pBytes = sc.ensureWritable(updMap, cow, changed, ps, pk);
                pEmpty = false;
                setNibble(pBytes, px & 15, py & 15, pz & 15, fromLvl);
                sc.markAffected(affected, ps, pk, px, py, pz);
                stored = fromLvl;
            }
            if (stored == fromLvl) {
                boolean fromEmpty = (entry & 1024L) != 0L;
                int maxNbr = fromLvl - 1;
                int plx = px & 15, ply = py & 15, plz = pz & 15;
                if (fromEmpty && pBytes != null
                    && plx > 0 && plx < 15 && ply > 0 && ply < 15 && plz > 0 && plz < 15) {
                    byte pFlags = sc.secFlags[ps];
                    if ((pFlags & EngineScratch.BLK_LOADED) == 0) {
                        sc.getBlkSecMiss(chunkSrc, ps, psx, psy, psz);
                        pFlags = sc.secFlags[ps];
                    }
                    if ((pFlags & EngineScratch.BLK_ALL_OPAQUE) != 0) {
                        steps++;
                        continue;
                    }
                    if ((pFlags & EngineScratch.BLK_ALL_AIR) != 0) {
                        propagateInteriorAir(sc, affected, ps, pk, pBytes, px, py, pz, plx, ply, plz, entry, maxNbr);
                        steps++;
                        continue;
                    }
                    long[] pRaw4 = sc.secRaw4[ps];
                    if (pRaw4 != null) {
                        propagateInteriorRaw4(
                            sc, chunkSrc, affected, ps, pk, pBytes, pRaw4,
                            psx, psy, psz, px, py, pz, plx, ply, plz, entry, fromLvl, maxNbr, air, bedrock);
                        steps++;
                        continue;
                    }
                }
                BlockState fromState = null;

                for (int d = 0; d < 6; d++) {
                    if ((entry & (1L << (d + 4))) == 0L) continue;
                    int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                    int nsx = nx >> 4, nsy = ny >> 4, nsz = nz >> 4;
                    boolean sameSec = (nsx == psx && nsy == psy && nsz == psz);
                    int ns;
                    long nk;
                    DataLayer nDl;
                    byte[] nBytes;
                    boolean nSecEmpty;
                    if (sameSec) {
                        ns = ps; nk = pk; nDl = pDl; nBytes = pBytes; nSecEmpty = pEmpty;
                    } else {
                        ns = sc.fetchSec(updMap, cow, nsx, nsy, nsz);
                        nDl = sc.secDl[ns];
                        if (nDl == null) continue;
                        nk = sc.secKey[ns]; nBytes = sc.secBytes[ns]; nSecEmpty = sc.secEmpty[ns];
                    }
                    int nOld = nSecEmpty
                        ? 0
                        : (nBytes != null
                            ? getNibble(nBytes, nx & 15, ny & 15, nz & 15)
                            : nDl.get(nx & 15, ny & 15, nz & 15));
                    if (maxNbr <= nOld) continue;

                    byte nFlags = sc.secFlags[ns];
                    if ((nFlags & EngineScratch.BLK_LOADED) == 0) {
                        sc.getBlkSecMiss(chunkSrc, ns, nsx, nsy, nsz);
                        nFlags = sc.secFlags[ns];
                    }
                    BlockState nSt = null;
                    int newLvl;
                    boolean nEmpty;
                    if ((nFlags & EngineScratch.BLK_ALL_AIR) != 0) {
                        newLvl = maxNbr;
                        nEmpty = true;
                    } else if ((nFlags & EngineScratch.BLK_ALL_OPAQUE) != 0) {
                        continue;
                    } else {
                        long[] raw4 = sc.secRaw4[ns];
                        int prop = (raw4 != null)
                            ? sc.secPal[(ns << 4) | ((int) (raw4[((ny & 15) << 4) | (nz & 15)] >>> ((nx & 15) << 2)) & 15)]
                            : -1;
                        if (prop >= 0) {
                            newLvl = fromLvl - (prop & 15);
                            if (newLvl <= nOld) continue;
                            nEmpty = (prop & 16) != 0;
                        } else {
                            nSt = sc.getBlockStateFallback(chunkSrc, ns, nsx, nsy, nsz, nx, ny, nz, air, bedrock);
                            if (nSt == air) {
                                newLvl = maxNbr;
                                nEmpty = true;
                            } else {
                                newLvl = fromLvl - Math.max(1, nSt.getLightDampening());
                                if (newLvl <= nOld) continue;
                                nEmpty = isEmptyShape(nSt);
                            }
                        }
                    }
                    if (!fromEmpty || !nEmpty) {
                        if (fromState == null) {
                            fromState = fromEmpty
                                ? air
                                : sc.getBlockState(chunkSrc, ps, psx, psy, psz, px, py, pz, air, bedrock);
                        }
                        if (nSt == null) {
                            nSt = nEmpty
                                ? air
                                : sc.getBlockState(chunkSrc, ns, nsx, nsy, nsz, nx, ny, nz, air, bedrock);
                        }
                        if (sc.faceShapeOccludes(
                            LightEngine.getOcclusionShape(fromState, dirs[d]),
                            LightEngine.getOcclusionShape(nSt, oppDirs[d]))) {
                            continue;
                        }
                    }
                    byte[] wb = (nBytes != null) ? nBytes : sc.ensureWritable(updMap, cow, changed, ns, nk);
                    if (sameSec) { pBytes = wb; pEmpty = false; }
                    setNibble(wb, nx & 15, ny & 15, nz & 15, newLvl);
                    sc.markAffected(affected, ns, nk, nx, ny, nz);
                    if (newLvl > 1) {
                        sc.pushInc(BlockPos.asLong(nx, ny, nz),
                            (nEmpty ? incSkipEmpty[d] : incSkipSolid[d]) | newLvl);
                    }
                }
            }
            steps++;
        }
        sc.incH = 0;
        sc.incT = 0;
        return steps;
    }

    private static int getLowestSkyY(EngineScratch sc, LightChunkGetter src, int bx, int bz, int fallback) {
        LightChunk c = sc.getChunk(src, bx >> 4, bz >> 4);
        if (c == null) return fallback;
        ChunkSkyLightSources cs = c.getSkyLightSources();
        return cs == null ? fallback : cs.getLowestSourceY(bx & 15, bz & 15);
    }

    private static ChunkSkyLightSources skySources(
        LightChunkGetter source, int cx, int cz, ChunkSkyLightSources empty
    ) {
        LightChunk chunk = source.getChunkForLighting(cx, cz);
        ChunkSkyLightSources sources = chunk == null ? null : chunk.getSkyLightSources();
        return sources == null ? empty : sources;
    }

    private static final java.util.function.Predicate<BlockState> HAS_LIGHT_EMISSION =
        st -> st.getLightEmission() != 0;

    private static final long NIBBLE_ONES = 0x1111_1111_1111_1111L;

    private static final ThreadLocal<BlockPropScratch> BLOCK_PROP =
        ThreadLocal.withInitial(BlockPropScratch::new);

    private static final class BlockPropScratch {
        final Object[] packPair = new Object[2];
        long[] entries;
    }

    public static boolean propagateBlockLightSources(BlockLightEngine self, ChunkPos chunkPos) {
        return propagateBlockLightSources(self, chunkPos, null);
    }

    static boolean propagateBlockLightSources(BlockLightEngine self, ChunkPos chunkPos, PackBridge[] bridges) {
        if (!LightAccelState.isBlockBfsEnabled() || chunkPos == null || Mc264BlockExtras.hasAnyLightImitates()
            || !((Object) self instanceof LightEngineBridge bridge)) return false;
        LightChunkGetter source = (LightChunkGetter) bridge.marrow$chunkSource();
        LightChunk chunk = source.getChunkForLighting(chunkPos.x(), chunkPos.z());
        if (chunk != null && chunk.getClass() != ProtoChunk.class && chunk.getClass() != LevelChunk.class) {
            return false;
        }
        self.setLightEnabled(chunkPos, true);
        if (chunk == null) return true;
        ChunkAccess ca = (ChunkAccess) chunk;
        LevelChunkSection[] sections = ca.getSections();
        if (sections == null) return true;
        int minY = ca.getMinSectionY();
        int x = chunkPos.x() << 4, z = chunkPos.z() << 4;
        LongArrayFIFOQueue queue = (LongArrayFIFOQueue) bridge.marrow$increaseQueue();
        BlockPropScratch sc = null;
        try {
            for (int i = 0; i < sections.length; i++) {
                LevelChunkSection sec = sections[i];
                if (sec == null || sec.hasOnlyAir()) continue;
                int y = (minY + i) << 4;
                PackBridge pack = bridges != null ? bridges[i] : sec.getStates() instanceof PackBridge pb ? pb : null;
                if (pack != null) {
                    if (sc == null) sc = BLOCK_PROP.get();
                    if (scanBlockPack(pack, sc, queue, x, y, z)) continue;
                }
                if (!sec.maybeHas(HAS_LIGHT_EMISSION)) continue;
                scanBlockFallback(sec, queue, x, y, z);
            }
            return true;
        } finally {
            if (sc != null) {
                sc.packPair[0] = null;
                sc.packPair[1] = null;
            }
        }
    }

    private static void scanBlockFallback(
        LevelChunkSection sec, LongArrayFIFOQueue queue, int x, int y, int z
    ) {
        BlockState air = BlockHolder.AIR;
        for (int ly = 0; ly < 16; ly++) {
            int wy = y | ly;
            for (int lz = 0; lz < 16; lz++) {
                int wz = z | lz;
                for (int lx = 0; lx < 16; lx++) {
                    BlockState st = sec.getBlockState(lx, ly, lz);
                    if (st != air) {
                        long entry = emissionEntry(st);
                        if (entry != 0L) enqueueSource(queue, x | lx, wy, wz, entry);
                    }
                }
            }
        }
    }

    private static long emissionEntry(BlockState state) {
        int em = state.getLightEmission();
        return em == 0 ? 0L : LightEngine.QueueEntry.increaseLightFromEmission(em, isEmptyShape(state));
    }

    private static void enqueueSource(LongArrayFIFOQueue queue, int x, int y, int z, long entry) {
        queue.enqueue(BlockPos.asLong(x, y, z));
        queue.enqueue(entry);
    }

    private static boolean scanBlockPack(PackBridge pack, BlockPropScratch sc, LongArrayFIFOQueue queue,
                                         int x, int y, int z) {
        Object[] pair = sc.packPair;
        pack.marrow$readPackData(pair);
        if (!(pair[0] instanceof Palette<?> pal)) return false;
        if (pair[1] instanceof ZeroBitStorage) {
            long entry = emissionEntry((BlockState) pal.valueFor(0));
            if (entry != 0L) {
                for (int ly = 0; ly < 16; ly++) {
                    int wy = y | ly;
                    for (int lz = 0; lz < 16; lz++) {
                        int wz = z | lz;
                        for (int lx = 0; lx < 16; lx++) {
                            enqueueSource(queue, x | lx, wy, wz, entry);
                        }
                    }
                }
            }
            return true;
        }
        if (!(pair[1] instanceof SimpleBitStorage bits) || bits.getSize() != 4096
            || !(pal instanceof LinearPalette<?> || pal instanceof HashMapPalette<?>)) return false;
        int size = pal.getSize();
        if (size < 1 || size > 256) return false;
        long[] entries = sc.entries;
        if (entries == null) {
            entries = new long[256];
            sc.entries = entries;
        }
        int count = 0, id0 = 0, id1 = 0, id2 = 0;
        for (int id = 0; id < size; id++) {
            long e = emissionEntry((BlockState) pal.valueFor(id));
            entries[id] = e;
            if (e == 0L) continue;
            if (count == 0) id0 = id;
            else if (count == 1) id1 = id;
            else if (count == 2) id2 = id;
            count++;
        }
        if (count == 0) return true;
        long[] raw = bits.getRaw();
        if (bits.getBits() == 4 && size <= 16 && raw != null && raw.length == 256) {
            scanBlockEmitFour(raw, entries, size, count, id0, id1, id2, queue, x, y, z);
        } else {
            scanBlockEmitBits(bits, entries, size, queue, x, y, z);
        }
        return true;
    }

    // Reduce each nibble independently to its low bit, without cross-lane borrows.
    private static long matchingNibblesMask(long word, long idMask) {
        long diff = word ^ idMask;
        long t = diff | (diff >>> 1);
        return ((t | (t >>> 2)) & NIBBLE_ONES) ^ NIBBLE_ONES;
    }

    private static void scanBlockEmitFour(long[] raw, long[] entries, int size, int count,
                                          int id0, int id1, int id2, LongArrayFIFOQueue queue,
                                          int x, int y, int z) {
        // Each word is one X row. Rows advance in Z, then Y.
        if (count == 1) {
            long k0 = id0 * NIBBLE_ONES;
            long entry = entries[id0];
            for (int row = 0; row < 256; row++) {
                long eq = matchingNibblesMask(raw[row], k0);
                if (eq == 0L) continue;
                int wy = y | (row >>> 4), wz = z | (row & 15);
                do {
                    int lx = Long.numberOfTrailingZeros(eq) >>> 2;
                    enqueueSource(queue, x | lx, wy, wz, entry);
                    eq &= eq - 1L;
                } while (eq != 0L);
            }
            return;
        }
        if (count == 2) {
            long k0 = id0 * NIBBLE_ONES, k1 = id1 * NIBBLE_ONES;
            for (int row = 0; row < 256; row++) {
                long word = raw[row];
                long eq = matchingNibblesMask(word, k0) | matchingNibblesMask(word, k1);
                if (eq == 0L) continue;
                int wy = y | (row >>> 4), wz = z | (row & 15);
                do {
                    int lx = Long.numberOfTrailingZeros(eq) >>> 2;
                    int id = (int) (word >>> (lx << 2)) & 15;
                    enqueueSource(queue, x | lx, wy, wz, entries[id]);
                    eq &= eq - 1L;
                } while (eq != 0L);
            }
            return;
        }
        if (count == 3) {
            long k0 = id0 * NIBBLE_ONES, k1 = id1 * NIBBLE_ONES, k2 = id2 * NIBBLE_ONES;
            for (int row = 0; row < 256; row++) {
                long word = raw[row];
                long eq = matchingNibblesMask(word, k0)
                    | matchingNibblesMask(word, k1)
                    | matchingNibblesMask(word, k2);
                if (eq == 0L) continue;
                int wy = y | (row >>> 4), wz = z | (row & 15);
                do {
                    int lx = Long.numberOfTrailingZeros(eq) >>> 2;
                    int id = (int) (word >>> (lx << 2)) & 15;
                    enqueueSource(queue, x | lx, wy, wz, entries[id]);
                    eq &= eq - 1L;
                } while (eq != 0L);
            }
            return;
        }
        boolean skipZero = entries[0] == 0L;
        for (int row = 0; row < 256; row++) {
            long word = raw[row];
            if (word == 0L && skipZero) continue;
            int wy = y | (row >>> 4), wz = z | (row & 15);
            for (int lx = 0; lx < 16; lx++) {
                int id = (int) (word >>> (lx << 2)) & 15;
                if (id < size && entries[id] != 0L) enqueueSource(queue, x | lx, wy, wz, entries[id]);
            }
        }
    }

    static void scanBlockEmitBits(SimpleBitStorage bits, long[] entries, int size,
                                  LongArrayFIFOQueue queue, int x, int y, int z) {
        int b = bits.getBits();
        long[] raw = bits.getRaw();
        if (b >= 1 && b <= 31 && raw != null && bits.getSize() == 4096) {
            int vpl = 64 / b;
            int words = (4096 + vpl - 1) / vpl;
            if (raw.length >= words) {
                long mask = (1L << b) - 1L;
                boolean skipZero = entries[0] == 0L;
                int idx = 0;
                for (int w = 0; w < words; w++) {
                    long word = raw[w];
                    int rem = 4096 - idx;
                    int lanes = rem < vpl ? rem : vpl;
                    if (word == 0L && skipZero) {
                        idx += lanes;
                        continue;
                    }
                    for (int lane = 0; lane < lanes; lane++) {
                        int id = (int) (word & mask);
                        if (id < size) {
                            long e = entries[id];
                            if (e != 0L) {
                                int p = idx + lane;
                                enqueueSource(queue, x | (p & 15), y | (p >>> 8), z | ((p >>> 4) & 15), e);
                            }
                        }
                        word >>>= b;
                        if (word == 0L && skipZero) {
                            break;
                        }
                    }
                    idx += lanes;
                }
                return;
            }
        }
        for (int ly = 0; ly < 16; ly++) {
            int wy = y | ly;
            int yBase = ly << 8;
            for (int lz = 0; lz < 16; lz++) {
                int wz = z | lz;
                int yzBase = yBase | (lz << 4);
                for (int lx = 0; lx < 16; lx++) {
                    int id = bits.get(yzBase | lx);
                    if (id >= 0 && id < size && entries[id] != 0L) {
                        enqueueSource(queue, x | lx, wy, wz, entries[id]);
                    }
                }
            }
        }
    }

    /** Seed direct sky light and preserve vanilla increase queue order for the subsequent BFS. */
    public static boolean propagateSkyLightSources(
        SkyLightEngine self, ChunkPos chunkPos, ChunkSkyLightSources emptyChunkSources
    ) {
        // The agent adds the bridge to the superclass of the final SkyLightEngine.
        if (!LightAccelState.isSkyBfsEnabled() || chunkPos == null || emptyChunkSources == null
            || !((Object) self instanceof LightEngineBridge engBridge)
            || !(engBridge.marrow$storage() instanceof LightStorageBridge stBridge)
            || !(stBridge.marrow$updatingSectionData() instanceof SkyStorageMapBridge skyMapBridge)) {
            return false;
        }
        int cx = chunkPos.x(), cz = chunkPos.z();
        long colKey = SectionPos.getZeroNode(cx, cz);
        ((LongSet) stBridge.marrow$columnsWithSources()).add(colKey);
        int topSy = ((Long2IntOpenHashMap) skyMapBridge.marrow$topSections()).get(colKey);
        int botSy = skyMapBridge.marrow$currentLowestY();
        if (topSy <= botSy) {
            return true;
        }

        LightChunkGetter src = (LightChunkGetter) engBridge.marrow$chunkSource();
        ChunkSkyLightSources center = skySources(src, cx, cz, emptyChunkSources);
        ChunkSkyLightSources north = skySources(src, cx, cz - 1, emptyChunkSources);
        ChunkSkyLightSources south = skySources(src, cx, cz + 1, emptyChunkSources);
        ChunkSkyLightSources west = skySources(src, cx - 1, cz, emptyChunkSources);
        ChunkSkyLightSources east = skySources(src, cx + 1, cz, emptyChunkSources);

        // Pad the center with four border strips. Diagonal corners are never read.
        EngineScratch sc = scratchOf(engBridge);
        int[] h = sc.skyPropHeights;
        if (h == null) {
            h = new int[18 * 18];
            sc.skyPropHeights = h;
        }
        int minCenterH = Integer.MAX_VALUE, maxCenterH = Integer.MIN_VALUE;
        for (int z = 0; z < 16; z++) {
            int row = (z + 1) * 18 + 1;
            for (int x = 0; x < 16; x++) {
                int y = center.getLowestSourceY(x, z);
                h[row + x] = y;
                if (y < minCenterH) minCenterH = y;
                if (y > maxCenterH) maxCenterH = y;
            }
        }
        int maxNbrAll = maxCenterH;
        for (int i = 1; i <= 16; i++) {
            int n = north.getLowestSourceY(i - 1, 15);
            int s = south.getLowestSourceY(i - 1, 0);
            int w = west.getLowestSourceY(15, i - 1);
            int e = east.getLowestSourceY(0, i - 1);
            h[i] = n;
            h[17 * 18 + i] = s;
            h[i * 18] = w;
            h[i * 18 + 17] = e;
            int m = Math.max(Math.max(n, s), Math.max(w, e));
            if (m > maxNbrAll) maxNbrAll = m;
        }

        int baseX = cx << 4, baseZ = cz << 4;
        DataLayerStorageMap<?> updMap = (DataLayerStorageMap<?>) skyMapBridge;
        CowBuckets cow = cowOf(updMap);
        LongSet changed = (LongSet) stBridge.marrow$changedSections();
        LongArrayFIFOQueue vanInc = (LongArrayFIFOQueue) engBridge.marrow$increaseQueue();
        for (int sy = topSy - 1; sy >= botSy; sy--) {
            int secBot = sy << 4, secTop = secBot + 15;
            if (minCenterH > secTop) break;
            long secKey = SectionPos.asLong(cx, sy, cz);
            DataLayer dl = cow != null ? cow.get(secKey) : updMap.getLayer(secKey);
            if (dl == null) continue;

            if (maxCenterH <= secBot) {
                if (changed.add(secKey) || dl instanceof CompactDataLayer) {
                    DataLayer sunlight = new DataLayer(15);
                    if (cow != null) cow.put(secKey, sunlight);
                    else updMap.setLayer(secKey, sunlight);
                    updMap.clearCache();
                } else {
                    dl.fill(15);
                }
                if (maxNbrAll > secBot || maxCenterH == secBot) {
                    enqueueFullSunlitSection(h, vanInc, baseX, baseZ, secBot, secTop);
                }
                if (minCenterH >= secBot) break;
                continue;
            }

            if (changed.add(secKey) || dl instanceof CompactDataLayer) {
                dl = cow != null ? cow.copyDataLayer(secKey) : updMap.copyDataLayer(secKey);
                if (cow != null) updMap.clearCache();
            }
            fillPartialSunlitSection(h, dl.getData(), vanInc, baseX, baseZ, secBot, secTop);
            if (minCenterH >= secBot) break;
        }
        return true;
    }

    private static void enqueueFullSunlitSection(
        int[] h, LongArrayFIFOQueue vanInc, int baseX, int baseZ, int secBot, int secTop
    ) {
        for (int z = 0; z < 16; z++) {
            int row = (z + 1) * 18 + 1;
            int wz = baseZ | z;
            for (int x = 0; x < 16; x++) {
                int idx = row + x;
                int y0 = h[idx];
                int n = h[idx - 18], s = h[idx + 18], w = h[idx - 1], e = h[idx + 1];
                int maxNbr = Math.max(Math.max(n, s), Math.max(w, e));
                if (y0 < secBot && maxNbr <= secBot) continue;
                int start = maxNbr > secBot ? Math.min(secTop, maxNbr - 1) : secBot;
                int wx = baseX | x;
                for (int y = start; y >= secBot; y--) {
                    if (y == y0 || y < maxNbr) {
                        vanInc.enqueue(BlockPos.asLong(wx, y, wz));
                        vanInc.enqueue(LightEngine.QueueEntry.increaseSkySourceInDirections(
                            y == y0, y < n, y < s, y < w, y < e));
                    }
                }
            }
        }
    }

    private static void fillPartialSunlitSection(
        int[] h, byte[] wb, LongArrayFIFOQueue vanInc, int baseX, int baseZ, int secBot, int secTop
    ) {
        for (int z = 0; z < 16; z++) {
            int row = (z + 1) * 18 + 1;
            int wz = baseZ | z;
            int zOff = z << 3;
            for (int x = 0; x < 16; x++) {
                int idx = row + x;
                int y0 = h[idx];
                if (y0 > secTop) continue;
                int n = h[idx - 18], s = h[idx + 18], w = h[idx - 1], e = h[idx + 1];
                int maxNbr = Math.max(Math.max(n, s), Math.max(w, e));
                int yMin = Math.max(secBot, y0);
                int bi = (15 << 7) | zOff | (x >>> 1);
                byte orMask = (byte) ((x & 1) == 0 ? 0x0F : 0xF0);
                int fillOnlyEnd = Math.max(yMin, maxNbr);
                int y = secTop;
                for (; y >= fillOnlyEnd; y--) {
                    wb[bi] |= orMask;
                    bi -= 128;
                }
                if (y >= yMin) {
                    int wx = baseX | x;
                    for (; y >= yMin; y--) {
                        wb[bi] |= orMask;
                        bi -= 128;
                        vanInc.enqueue(BlockPos.asLong(wx, y, wz));
                        vanInc.enqueue(LightEngine.QueueEntry.increaseSkySourceInDirections(
                            y == y0, y < n, y < s, y < w, y < e));
                    }
                } else if (y0 >= secBot) {
                    vanInc.enqueue(BlockPos.asLong(baseX | x, y0, wz));
                    vanInc.enqueue(LightEngine.QueueEntry.increaseSkySourceInDirections(
                        true, y0 < n, y0 < s, y0 < w, y0 < e));
                }
            }
        }
    }

    private static int runSkyLightUpdates(SkyLightEngine sle, LightEngineBridge engBridge) {
        LongOpenHashSet nodes = (LongOpenHashSet) engBridge.marrow$blockNodesToCheck();
        LongArrayFIFOQueue vanDec = (LongArrayFIFOQueue) engBridge.marrow$decreaseQueue();
        LongArrayFIFOQueue vanInc = (LongArrayFIFOQueue) engBridge.marrow$increaseQueue();
        if (nodes.isEmpty() && vanDec.isEmpty() && vanInc.isEmpty()) {
            return -1;
        }
        if (!(engBridge.marrow$storage() instanceof LightStorageBridge stBridge)) {
            return -1;
        }
        DataLayerStorageMap<?> updMap = (DataLayerStorageMap<?>) stBridge.marrow$updatingSectionData();
        if (!(updMap instanceof SkyStorageMapBridge skyMapBridge)) {
            return -1;
        }
        if (LightAccelState.STATS) {
            LightAccelState.skyBfsRuns.increment();
        }
        EngineScratch sc = scratchOf(engBridge);
        int steps = 0;
        try {
            LightChunkGetter chunkSrc = (LightChunkGetter) engBridge.marrow$chunkSource();
            CowBuckets cow = cowOf(updMap);
            LongSet changed = (LongSet) stBridge.marrow$changedSections();
            LongSet affected = (LongSet) stBridge.marrow$affectedSections();
            LongSet colsWithSrc = (LongSet) stBridge.marrow$columnsWithSources();
            Long2IntOpenHashMap topSecs = (Long2IntOpenHashMap) skyMapBridge.marrow$topSections();
            int curLowestSecY = skyMapBridge.marrow$currentLowestY();

            while (!vanDec.isEmpty()) {
                sc.pushDec(vanDec.dequeueLong(), vanDec.dequeueLong());
            }
            if (!vanInc.isEmpty()) {
                sc.drainIntoInc(vanInc);
            }

            if (!nodes.isEmpty()) {
                skyCheckNodes(sc, chunkSrc, updMap, cow, changed, affected, colsWithSrc, topSecs, curLowestSecY, nodes);
            }
            if (sc.decH != sc.decT) {
                steps += skyPropagateDecrease(sc, updMap, cow, changed, affected, curLowestSecY);
            }
            if (sc.incH != sc.incT) {
                steps += skyPropagateIncrease(
                    sc, chunkSrc, updMap, cow, changed, affected, curLowestSecY, BlockHolder.AIR, BlockHolder.BEDROCK);
            }
        } finally {
            sc.clearCaches();
        }
        engBridge.marrow$clearChunkCache();
        stBridge.marrow$markNewInconsistencies(sle);
        stBridge.marrow$swapSectionMap();
        return steps;
    }

    static void skyCheckNodes(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        LongSet changed, LongSet affected, LongSet colsWithSrc, Long2IntOpenHashMap topSecs,
        int curLowestSecY, LongOpenHashSet nodes
    ) {
        // SkyLightSectionStorage initializes currentLowestY to Integer.MAX_VALUE before any section exists.
        int botBlock = (curLowestSecY == Integer.MAX_VALUE) ? Integer.MAX_VALUE : (curLowestSecY << 4);
        if (sc.updatedSkyCols == null) {
            sc.updatedSkyCols = new LongOpenHashSet(64, 0.5f);
        }
        LongOpenHashSet updatedCols = sc.updatedSkyCols;
        updatedCols.clear();
        LongIterator it = nodes.iterator();
        while (it.hasNext()) {
            long pos = it.nextLong();
            int x = BlockPos.getX(pos), y = BlockPos.getY(pos), z = BlockPos.getZ(pos);
            int sx = x >> 4, sy = y >> 4, sz = z >> 4;
            long colKey = SectionPos.getZeroNode(sx, sz);
            boolean colOn = colsWithSrc.contains(colKey);
            int lowestY = colOn ? getLowestSkyY(sc, chunkSrc, x, z, Integer.MAX_VALUE) : Integer.MAX_VALUE;
            if (lowestY != Integer.MAX_VALUE) {
                long xzKey = (((long) x) << 32) | (z & 0xFFFF_FFFFL);
                if (updatedCols.add(xzKey)) {
                    updateSkyColumnFast(
                        sc, chunkSrc, updMap, cow, changed, affected, topSecs,
                        curLowestSecY, botBlock, x, z, sx, sz, colKey, lowestY);
                } else if (LightAccelState.STATS) {
                    LightAccelState.skyColumnDedupSkips.increment();
                }
            }
            int s = sc.fetchSec(updMap, cow, sx, sy, sz);
            DataLayer dl = sc.secDl[s];
            if (dl == null) continue;
            int old = sc.secEmpty[s]
                ? 0
                : (sc.secBytes[s] != null
                    ? getNibble(sc.secBytes[s], x & 15, y & 15, z & 15)
                    : dl.get(x & 15, y & 15, z & 15));
            if (y >= lowestY) {
                // Still-valid level-15 sky source cannot be lowered by thr <= 14, so skip
                // 1-direction returns from level-15 neighbors (maxNbr = 14 <= 15).
                sc.pushDec(pos, old == 15
                    ? BfsConstants.REMOVE_SKY_SOURCE_KEEP_15_ENTRY
                    : BfsConstants.REMOVE_SKY_SOURCE_ENTRY);
                sc.pushInc(pos, BfsConstants.ADD_SKY_SOURCE_ENTRY);
            } else {
                if (old > 0) {
                    long sk = sc.secKey[s];
                    byte[] wb = sc.ensureWritable(updMap, cow, changed, s, sk);
                    setNibble(wb, x & 15, y & 15, z & 15, 0);
                    sc.markAffected(affected, s, sk, x, y, z);
                    sc.pushDec(pos, LightEngine.QueueEntry.decreaseAllDirections(old));
                } else if (!sc.secEmpty[s]
                    || (x & 15) == 0 || (x & 15) == 15
                    || (y & 15) == 0 || (y & 15) == 15
                    || (z & 15) == 0 || (z & 15) == 15) {
                    sc.pushDec(pos, BfsConstants.PULL_LIGHT_IN_ENTRY);
                }
            }
        }
        sc.clearAndTrimNodes(nodes);
        sc.clearAndTrimSkyCols(updatedCols);
    }

    private static void updateSkyColumnFast(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        LongSet changed, LongSet affected, Long2IntOpenHashMap topSecs, int curLowestSecY, int botBlock,
        int x, int z, int sx, int sz, long colKey, int lowestY
    ) {
        int lx = x & 15, lz = z & 15;
        boolean onEdgeXZ = (lx == 0 || lx == 15 || lz == 0 || lz == 15);
        if (lowestY > botBlock) {
            int startY = lowestY - 1;
            int rsy = startY >> 4;
            remLoop:
            while (rsy >= curLowestSecY) {
                int rs = sc.fetchSec(updMap, cow, sx, rsy, sz);
                DataLayer rdl = sc.secDl[rs];
                if (rdl != null) {
                    if (sc.secEmpty[rs]) break remLoop;
                    long rsk = sc.secKey[rs];
                    int secBot = rsy << 4;
                    int yTop = Math.min(secBot + 15, startY);
                    byte[] wb = sc.secBytes[rs];
                    boolean touched = false;
                    for (int ry = yTop; ry >= secBot; ry--) {
                        int val = (wb != null) ? getNibble(wb, lx, ry & 15, lz) : rdl.get(lx, ry & 15, lz);
                        if (val != 15) {
                            if (touched) sc.markAffectedStrip(affected, rs, rsk, x, z, ry + 1, yTop, onEdgeXZ);
                            break remLoop;
                        }
                        if (wb == null) wb = sc.ensureWritable(updMap, cow, changed, rs, rsk);
                        setNibble(wb, lx, ry & 15, lz, 0);
                        touched = true;
                        sc.pushDec(BlockPos.asLong(x, ry, z),
                            (ry == startY) ? BfsConstants.REMOVE_TOP_SKY_SOURCE_ENTRY : BfsConstants.REMOVE_SKY_SOURCE_ENTRY);
                    }
                    if (touched) sc.markAffectedStrip(affected, rs, rsk, x, z, secBot, yTop, onEdgeXZ);
                }
                rsy--;
            }
        }
        int startY = Math.max(lowestY, botBlock);
        int asy = startY >> 4;
        int topSy = topSecs.get(colKey);
        if (topSy != curLowestSecY) {
            boolean haveMaxNbr = false;
            int maxNbr = Integer.MIN_VALUE;
            addLoop:
            while (asy < topSy) {
                int as = sc.fetchSec(updMap, cow, sx, asy, sz);
                DataLayer adl = sc.secDl[as];
                if (adl != null) {
                    long ask = sc.secKey[as];
                    int secBot = asy << 4;
                    int secTop = secBot + 15;
                    int yStart = Math.max(secBot, startY);
                    byte[] wb = sc.secBytes[as];
                    boolean touched = false;
                    for (int ay = yStart; ay <= secTop; ay++) {
                        int val = sc.secEmpty[as]
                            ? 0
                            : (wb != null ? getNibble(wb, lx, ay & 15, lz) : adl.get(lx, ay & 15, lz));
                        if (val == 15) {
                            if (touched) sc.markAffectedStrip(affected, as, ask, x, z, yStart, ay - 1, onEdgeXZ);
                            break addLoop;
                        }
                        if (wb == null) wb = sc.ensureWritable(updMap, cow, changed, as, ask);
                        setNibble(wb, lx, ay & 15, lz, 15);
                        touched = true;
                        if (ay == lowestY) {
                            sc.pushInc(BlockPos.asLong(x, ay, z), BfsConstants.ADD_SKY_SOURCE_ENTRY);
                        } else {
                            if (!haveMaxNbr) {
                                maxNbr = maxNeighborSkyY(sc, chunkSrc, x, z, sx, sz, lx, lz, onEdgeXZ);
                                haveMaxNbr = true;
                            }
                            if (ay < maxNbr) {
                                sc.pushInc(BlockPos.asLong(x, ay, z), BfsConstants.ADD_SKY_SOURCE_ENTRY);
                            }
                        }
                    }
                    if (touched) sc.markAffectedStrip(affected, as, ask, x, z, yStart, secTop, onEdgeXZ);
                }
                asy++;
            }
        }
    }

    private static int maxNeighborSkyY(
        EngineScratch sc, LightChunkGetter chunkSrc,
        int x, int z, int sx, int sz, int lx, int lz, boolean onEdgeXZ
    ) {
        if (!onEdgeXZ) {
            LightChunk c = sc.getChunk(chunkSrc, sx, sz);
            ChunkSkyLightSources cs = (c != null) ? c.getSkyLightSources() : null;
            if (cs == null) {
                return Integer.MIN_VALUE;
            }
            int n1 = Math.max(cs.getLowestSourceY(lx - 1, lz), cs.getLowestSourceY(lx + 1, lz));
            int n2 = Math.max(cs.getLowestSourceY(lx, lz - 1), cs.getLowestSourceY(lx, lz + 1));
            return Math.max(n1, n2);
        }
        return Math.max(
            Math.max(getLowestSkyY(sc, chunkSrc, x - 1, z, Integer.MIN_VALUE),
                getLowestSkyY(sc, chunkSrc, x + 1, z, Integer.MIN_VALUE)),
            Math.max(getLowestSkyY(sc, chunkSrc, x, z - 1, Integer.MIN_VALUE),
                getLowestSkyY(sc, chunkSrc, x, z + 1, Integer.MIN_VALUE)));
    }

    static int skyPropagateDecrease(
        EngineScratch sc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        LongSet changed, LongSet affected, int curLowestSecY
    ) {
        long[] decSkip = BfsConstants.DEC_SKIP_MASK;
        long[] incOnly = BfsConstants.INC_ONLY_MASK;
        int steps = 0;
        while (sc.decH != sc.decT) {
            int hi = sc.decH & sc.decMask;
            long pos = sc.decQ[hi];
            long entry = sc.decQ[hi + 1];
            sc.decH += 2;
            int px = BlockPos.getX(pos), py = BlockPos.getY(pos), pz = BlockPos.getZ(pos);
            int psx = px >> 4, psy = py >> 4, psz = pz >> 4;
            int emptyBelow = ((py & 15) == 0 && ((px & 15) == 0 || (px & 15) == 15 || (pz & 15) == 0 || (pz & 15) == 15))
                ? countEmptyBelow(sc, updMap, cow, curLowestSecY, psx, psy, psz)
                : 0;
            int thr = ((int) (entry & 15L)) - 1;
            int ps = sc.fetchSec(updMap, cow, psx, psy, psz);
            long pk = sc.secKey[ps];
            DataLayer pDl = sc.secDl[ps];
            byte[] pBytes = sc.secBytes[ps];
            boolean pEmpty = sc.secEmpty[ps];
            int plx = px & 15, ply = py & 15, plz = pz & 15;
            if (!pEmpty && pBytes != null
                && plx > 0 && plx < 15 && ply > 0 && ply < 15 && plz > 0 && plz < 15) {
                propagateDecreaseInteriorNoEmit(sc, affected, ps, pk, pBytes, px, py, pz, plx, ply, plz, entry, thr);
                steps++;
                continue;
            }

            boolean skipFullReturn = entry < 0L && thr == 14;
            for (int d = 0; d < 6; d++) {
                if ((entry & (1L << (d + 4))) == 0L) continue;
                int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                int nsx = nx >> 4, nsy = ny >> 4, nsz = nz >> 4;
                boolean sameSec = (nsx == psx && nsy == psy && nsz == psz);
                int ns;
                long nk;
                DataLayer nDl;
                byte[] nBytes;
                if (sameSec) {
                    if (pEmpty) continue;
                    ns = ps; nk = pk; nDl = pDl; nBytes = pBytes;
                } else {
                    ns = sc.fetchSec(updMap, cow, nsx, nsy, nsz);
                    if (sc.secEmpty[ns]) continue;
                    nDl = sc.secDl[ns]; nk = sc.secKey[ns]; nBytes = sc.secBytes[ns];
                }
                int nOld = (nBytes != null)
                    ? getNibble(nBytes, nx & 15, ny & 15, nz & 15)
                    : nDl.get(nx & 15, ny & 15, nz & 15);
                if (nOld == 0) continue;
                if (nOld <= thr) {
                    long nPos = BlockPos.asLong(nx, ny, nz);
                    byte[] wb = (nBytes != null) ? nBytes : sc.ensureWritable(updMap, cow, changed, ns, nk);
                    if (sameSec) { pBytes = wb; pEmpty = false; }
                    setNibble(wb, nx & 15, ny & 15, nz & 15, 0);
                    sc.markAffected(affected, ns, nk, nx, ny, nz);
                    sc.pushDec(nPos, decSkip[d] | nOld);
                    if (emptyBelow != 0 && d >= 2) {
                        propagateFromEmpty(sc, updMap, cow, changed, affected, nx, ny, nz, d, nOld, false, emptyBelow);
                        // propagateFromEmpty probes non-adjacent sections that can alias/evict slot ps.
                        if (sc.secKey[ps] != pk) {
                            ps = sc.fetchSec(updMap, cow, psx, psy, psz);
                            pDl = sc.secDl[ps];
                            pBytes = sc.secBytes[ps];
                            pEmpty = sc.secEmpty[ps];
                        }
                    }
                } else if (!skipFullReturn) {
                    sc.pushInc(BlockPos.asLong(nx, ny, nz), incOnly[d] | nOld);
                }
            }
            steps++;
        }
        sc.decH = 0;
        sc.decT = 0;
        return steps;
    }

    private static int skyPropagateIncrease(
        EngineScratch sc, LightChunkGetter chunkSrc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        LongSet changed, LongSet affected, int curLowestSecY, BlockState air, BlockState bedrock
    ) {
        Direction[] dirs = BfsConstants.DIRS;
        Direction[] oppDirs = BfsConstants.OPP_DIRS;
        long[] incSkipEmpty = BfsConstants.INC_SKIP_EMPTY_MASK;
        long[] incSkipSolid = BfsConstants.INC_SKIP_SOLID_MASK;
        int steps = 0;
        while (sc.incH != sc.incT) {
            int hi = sc.incH & sc.incMask;
            long pos = sc.incQ[hi];
            long entry = sc.incQ[hi + 1];
            sc.incH += 2;
            int px = BlockPos.getX(pos), py = BlockPos.getY(pos), pz = BlockPos.getZ(pos);
            int psx = px >> 4, psy = py >> 4, psz = pz >> 4;
            int ps = sc.fetchSec(updMap, cow, psx, psy, psz);
            DataLayer pDl = sc.secDl[ps];
            if (pDl == null) {
                steps++;
                continue;
            }
            byte[] pBytes = sc.secBytes[ps];
            boolean pEmpty = sc.secEmpty[ps];
            int stored = pEmpty
                ? 0
                : (pBytes != null ? getNibble(pBytes, px & 15, py & 15, pz & 15) : pDl.get(px & 15, py & 15, pz & 15));
            int fromLvl = (int) (entry & 15L);
            long pk = sc.secKey[ps];
            if ((entry & 2048L) != 0L && stored < fromLvl) {
                pBytes = sc.ensureWritable(updMap, cow, changed, ps, pk);
                pEmpty = false;
                setNibble(pBytes, px & 15, py & 15, pz & 15, fromLvl);
                sc.markAffected(affected, ps, pk, px, py, pz);
                stored = fromLvl;
            }
            if (stored == fromLvl) {
                boolean fromEmpty = (entry & 1024L) != 0L;
                int maxNbr = fromLvl - 1;
                int plx = px & 15, ply = py & 15, plz = pz & 15;
                if (fromEmpty && pBytes != null
                    && plx > 0 && plx < 15 && ply > 0 && ply < 15 && plz > 0 && plz < 15) {
                    byte pFlags = sc.secFlags[ps];
                    if ((pFlags & EngineScratch.BLK_LOADED) == 0) {
                        sc.getBlkSecMiss(chunkSrc, ps, psx, psy, psz);
                        pFlags = sc.secFlags[ps];
                    }
                    if ((pFlags & EngineScratch.BLK_ALL_OPAQUE) != 0) {
                        steps++;
                        continue;
                    }
                    if ((pFlags & EngineScratch.BLK_ALL_AIR) != 0) {
                        propagateInteriorAir(sc, affected, ps, pk, pBytes, px, py, pz, plx, ply, plz, entry, maxNbr);
                        steps++;
                        continue;
                    }
                    long[] pRaw4 = sc.secRaw4[ps];
                    if (pRaw4 != null) {
                        propagateInteriorRaw4(
                            sc, chunkSrc, affected, ps, pk, pBytes, pRaw4,
                            psx, psy, psz, px, py, pz, plx, ply, plz, entry, fromLvl, maxNbr, air, bedrock);
                        steps++;
                        continue;
                    }
                }
                BlockState fromState = null;
                int emptyBelow = (ply == 0 && (plx == 0 || plx == 15 || plz == 0 || plz == 15))
                    ? countEmptyBelow(sc, updMap, cow, curLowestSecY, psx, psy, psz)
                    : 0;
                // countEmptyBelow probes (psx, psy - k, psz) which can alias/evict slot ps when k % 8 == 0.
                if (emptyBelow != 0 && sc.secKey[ps] != pk) {
                    ps = sc.fetchSec(updMap, cow, psx, psy, psz);
                    pDl = sc.secDl[ps];
                    pBytes = sc.secBytes[ps];
                    pEmpty = sc.secEmpty[ps];
                }

                for (int d = 0; d < 6; d++) {
                    if ((entry & (1L << (d + 4))) == 0L) continue;
                    int nx = px + DX[d], ny = py + DY[d], nz = pz + DZ[d];
                    int nsx = nx >> 4, nsy = ny >> 4, nsz = nz >> 4;
                    boolean sameSec = (nsx == psx && nsy == psy && nsz == psz);
                    int ns;
                    long nk;
                    DataLayer nDl;
                    byte[] nBytes;
                    boolean nSecEmpty;
                    if (sameSec) {
                        ns = ps; nk = pk; nDl = pDl; nBytes = pBytes; nSecEmpty = pEmpty;
                    } else {
                        ns = sc.fetchSec(updMap, cow, nsx, nsy, nsz);
                        nDl = sc.secDl[ns];
                        if (nDl == null) continue;
                        nk = sc.secKey[ns]; nBytes = sc.secBytes[ns]; nSecEmpty = sc.secEmpty[ns];
                    }
                    int nOld = nSecEmpty
                        ? 0
                        : (nBytes != null
                            ? getNibble(nBytes, nx & 15, ny & 15, nz & 15)
                            : nDl.get(nx & 15, ny & 15, nz & 15));
                    if (maxNbr <= nOld) continue;

                    byte nFlags = sc.secFlags[ns];
                    if ((nFlags & EngineScratch.BLK_LOADED) == 0) {
                        sc.getBlkSecMiss(chunkSrc, ns, nsx, nsy, nsz);
                        nFlags = sc.secFlags[ns];
                    }
                    BlockState nSt = null;
                    int newLvl;
                    boolean nEmpty;
                    if ((nFlags & EngineScratch.BLK_ALL_AIR) != 0) {
                        newLvl = maxNbr;
                        nEmpty = true;
                    } else if ((nFlags & EngineScratch.BLK_ALL_OPAQUE) != 0) {
                        continue;
                    } else {
                        long[] raw4 = sc.secRaw4[ns];
                        int prop = (raw4 != null)
                            ? sc.secPal[(ns << 4) | ((int) (raw4[((ny & 15) << 4) | (nz & 15)] >>> ((nx & 15) << 2)) & 15)]
                            : -1;
                        if (prop >= 0) {
                            newLvl = fromLvl - (prop & 15);
                            if (newLvl <= nOld) continue;
                            nEmpty = (prop & 16) != 0;
                        } else {
                            nSt = sc.getBlockStateFallback(chunkSrc, ns, nsx, nsy, nsz, nx, ny, nz, air, bedrock);
                            if (nSt == air) {
                                newLvl = maxNbr;
                                nEmpty = true;
                            } else {
                                newLvl = fromLvl - Math.max(1, nSt.getLightDampening());
                                if (newLvl <= nOld) continue;
                                nEmpty = isEmptyShape(nSt);
                            }
                        }
                    }
                    if (!fromEmpty || !nEmpty) {
                        if (fromState == null) {
                            fromState = fromEmpty
                                ? air
                                : sc.getBlockState(chunkSrc, ps, psx, psy, psz, px, py, pz, air, bedrock);
                        }
                        if (nSt == null) {
                            nSt = nEmpty
                                ? air
                                : sc.getBlockState(chunkSrc, ns, nsx, nsy, nsz, nx, ny, nz, air, bedrock);
                        }
                        if (sc.faceShapeOccludes(
                            LightEngine.getOcclusionShape(fromState, dirs[d]),
                            LightEngine.getOcclusionShape(nSt, oppDirs[d]))) {
                            continue;
                        }
                    }
                    byte[] wb = (nBytes != null) ? nBytes : sc.ensureWritable(updMap, cow, changed, ns, nk);
                    if (sameSec) { pBytes = wb; pEmpty = false; }
                    setNibble(wb, nx & 15, ny & 15, nz & 15, newLvl);
                    sc.markAffected(affected, ns, nk, nx, ny, nz);
                    if (newLvl > 1) {
                        sc.pushInc(BlockPos.asLong(nx, ny, nz),
                            (nEmpty ? incSkipEmpty[d] : incSkipSolid[d]) | newLvl);
                    }
                    if (emptyBelow != 0 && d >= 2) {
                        propagateFromEmpty(sc, updMap, cow, changed, affected, nx, ny, nz, d, newLvl, true, emptyBelow);
                        // propagateFromEmpty probes non-adjacent sections that can alias/evict slot ps.
                        if (sc.secKey[ps] != pk) {
                            ps = sc.fetchSec(updMap, cow, psx, psy, psz);
                            pDl = sc.secDl[ps];
                            pBytes = sc.secBytes[ps];
                            pEmpty = sc.secEmpty[ps];
                        }
                    }
                }
            }
            steps++;
        }
        sc.incH = 0;
        sc.incT = 0;
        return steps;
    }

    private static int countEmptyBelow(
        EngineScratch sc, DataLayerStorageMap<?> updMap, CowBuckets cow,
        int curLowestSecY, int psx, int psy, int psz
    ) {
        int count = 0;
        while (psy - count - 1 >= curLowestSecY) {
            int s = sc.fetchSec(updMap, cow, psx, psy - count - 1, psz);
            if (sc.secDl[s] != null) break;
            count++;
        }
        return count;
    }

    private static void propagateFromEmpty(
        EngineScratch sc, DataLayerStorageMap<?> updMap, CowBuckets cow, LongSet changed, LongSet affected,
        int nx, int ny, int nz, int dirIdx, int level, boolean increase, int emptyCount
    ) {
        int lx = nx & 15, lz = nz & 15;
        boolean crossed = switch (dirIdx) {
            case 2 -> lz == 15;
            case 3 -> lz == 0;
            case 4 -> lx == 15;
            case 5 -> lx == 0;
            default -> false;
        };
        if (!crossed) return;
        int nsx = nx >> 4, nsz = nz >> 4;
        int topSy = (ny >> 4) - 1;
        int botSy = topSy - emptyCount + 1;
        boolean onEdgeXZ = (lx == 0 || lx == 15 || lz == 0 || lz == 15);
        Direction opp = BfsConstants.OPP_DIRS[dirIdx];
        long qEntry = increase
            ? LightEngine.QueueEntry.increaseSkipOneDirection(level, true, opp)
            : LightEngine.QueueEntry.decreaseSkipOneDirection(level, opp);
        int writeVal = increase ? level : 0;
        boolean doEnqueue = !increase || level > 1;
        for (int sy = topSy; sy >= botSy; sy--) {
            int s = sc.fetchSec(updMap, cow, nsx, sy, nsz);
            if (sc.secDl[s] == null) continue;
            long sk = sc.secKey[s];
            byte[] wb = sc.ensureWritable(updMap, cow, changed, s, sk);
            int y0 = sy << 4;
            for (int ly = 15; ly >= 0; ly--) {
                setNibble(wb, lx, ly, lz, writeVal);
                if (doEnqueue) {
                    if (increase) sc.pushInc(BlockPos.asLong(nx, y0 + ly, nz), qEntry);
                    else sc.pushDec(BlockPos.asLong(nx, y0 + ly, nz), qEntry);
                }
            }
            sc.markAffectedStrip(affected, s, sk, nx, nz, y0, y0 + 15, onEdgeXZ);
        }
    }
}
