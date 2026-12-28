package com.marrow.mc264;

import com.marrow.hostcore.Mc264WorldgenAccelHooks.PackBridge;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntUnaryOperator;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.util.BitStorage;
import net.minecraft.util.LinearCongruentialGenerator;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Runtime callbacks for {@link com.marrow.hostcore.Mc264WorldgenAccelHooks} on Minecraft
 * {@code 26.4.1}.
 *
 * <p>All three fast paths preserve exact vanilla semantics and fall back cleanly to vanilla on
 * unsupported layouts. No strong references to worlds, chunks, resolvers, palettes, or
 * {@code Climate.RTree} instances are retained across calls. Contains zero client-only references
 * so it loads cleanly on dedicated servers.
 */
public final class WorldgenAccelRuntime {

    /** Sentinel returned by {@link #lookupClimate} on a cache miss (distinct from {@code null} values). */
    public static final Object CLIMATE_MISS = new Object();

    private static final int MAX_COMPACT_SECTIONS = 4096;
    private static final int MAX_COMPACT_PALETTE = 256;
    private static final int LINEAR_PALETTE_LIMIT = 16;
    private static final int SLICE_SIZE = 6;
    private static final int SLICE_CELLS = SLICE_SIZE * SLICE_SIZE;
    private static final int CLIMATE_SLOTS = 32;
    private static final int CLIMATE_MASK = CLIMATE_SLOTS - 1;

    private static final AtomicLong CLIMATE_EPOCH = new AtomicLong(1L);

    /** Primitive-only scratch buffer for {@link #tryPack}; retains zero object references. */
    private static final ThreadLocal<int[]> PACK_REMAP_SCRATCH =
        ThreadLocal.withInitial(() -> new int[MAX_COMPACT_PALETTE]);

    /** Two-slot scratch array cleared immediately in {@code finally} after reading {@code data}. */
    private static final ThreadLocal<Object[]> PACK_PAIR_SCRATCH =
        ThreadLocal.withInitial(() -> new Object[2]);

    /** Per-thread weak-referenced direct-mapped cache for {@code Climate.RTree.search}. */
    private static final ThreadLocal<ClimateCache> CLIMATE_CACHE =
        ThreadLocal.withInitial(ClimateCache::new);

    private WorldgenAccelRuntime() {}

    /**
     * Invalidates all per-thread climate caches across every thread and clears the calling thread's
     * weak-reference slots immediately. Idle foreign threads hold only {@link WeakReference}s, so
     * unloaded worlds and {@code Climate.RTree} instances remain immediately collectable.
     */
    public static void clearCaches() {
        CLIMATE_EPOCH.incrementAndGet();
        CLIMATE_CACHE.remove();
    }

    // -------------------------------------------------------------------------
    // 1. Compact chunk biome snapshot (ChunkGenerator.lambda$createBiomes$0)
    // -------------------------------------------------------------------------

    /**
     * Replaces {@code new CachedChunkBiomeResolver(chunk, resolver, seed)} with a slice-deduplicated,
     * lazy-fiddle snapshot that avoids allocating {@code Holder[36 * ySize]} and
     * {@code double[108 * ySize]} on tall chunks.
     *
     * @return {@code true} if {@code chunk.fillBiomes} completed; {@code false} to run vanilla
     */
    @SuppressWarnings("deprecation") // Matches ChunkGenerator.lambda$createBiomes$0 calling RandomState.seed().
    public static boolean tryFillChunkBiomes(
        ChunkAccess chunk,
        NoiseBiomeResolver resolver,
        RandomState randomState
    ) {
        if (!WorldgenAccelState.isBiomeSnapshotEnabled()
            || chunk == null
            || resolver == null
            || randomState == null) {
            return false;
        }
        long seed = BiomeManager.obfuscateSeed(randomState.seed());
        CompactChunkBiomeResolver compact = createCompactBiomeResolver(chunk, resolver, seed);
        if (compact == null) {
            return false;
        }
        chunk.fillBiomes(compact);
        return true;
    }

    /** Builds a {@link CompactChunkBiomeResolver} snapshot, or {@code null} for out-of-range layouts. */
    static CompactChunkBiomeResolver createCompactBiomeResolver(
        ChunkAccess chunk,
        NoiseBiomeResolver resolver,
        long seed
    ) {
        int sectionsCount = chunk.getSectionsCount();
        if (sectionsCount <= 0 || sectionsCount > MAX_COMPACT_SECTIONS) {
            return null;
        }
        int minQuartX = QuartPos.fromSection(chunk.getPos().x()) - 1;
        int minQuartY = QuartPos.fromSection(chunk.getMinSectionY()) - 1;
        int minQuartZ = QuartPos.fromSection(chunk.getPos().z()) - 1;
        int ySize = sectionsCount * 4 + 2;
        return CompactChunkBiomeResolver.snapshot(
            minQuartX, minQuartY, minQuartZ, ySize, resolver, seed);
    }

    /**
     * Exact-parity replacement for {@code CachedChunkBiomeResolver} that snapshots all
     * {@code 6 * ySize * 6} quart noise biomes once upfront, deduplicates uniform and repeated
     * {@code 6x6} vertical slices, handles single-value sections directly, and computes corner
     * fiddle offsets lazily only for non-uniform interpolation cells.
     *
     * <p>Promotes in-place to a flat {@code Holder[]} if a chunk sees more than 256 distinct
     * {@code Holder} references or a {@code null} holder, so {@code resolver.getNoiseBiome} is
     * never invoked twice for the same coordinate.
     */
    static final class CompactChunkBiomeResolver implements BiomeResolver {
        private final int minQuartX;
        private final int minQuartY;
        private final int minQuartZ;
        private final int ySize;
        private final long seed;
        private final Holder<Biome>[] palette;
        private final short[] sliceUniform;
        private final byte[][] slices;
        private final boolean hasAliasedHolders;
        private final Holder<Biome>[] overflow;

        // Lazily allocated only if at least one non-uniform 2x2x2 interpolation cell is encountered.
        private double[] cornerFiddle;
        private Holder<Biome>[] cornerHolders;

        private CompactChunkBiomeResolver(
            int minQuartX,
            int minQuartY,
            int minQuartZ,
            int ySize,
            long seed,
            Holder<Biome>[] palette,
            short[] sliceUniform,
            byte[][] slices,
            boolean hasAliasedHolders,
            Holder<Biome>[] overflow
        ) {
            this.minQuartX = minQuartX;
            this.minQuartY = minQuartY;
            this.minQuartZ = minQuartZ;
            this.ySize = ySize;
            this.seed = seed;
            this.palette = palette;
            this.sliceUniform = sliceUniform;
            this.slices = slices;
            this.hasAliasedHolders = hasAliasedHolders;
            this.overflow = overflow;
        }

        @SuppressWarnings("unchecked")
        private static Holder<Biome>[] newHolderArray(int len) {
            return (Holder<Biome>[]) new Holder<?>[len];
        }

        static CompactChunkBiomeResolver snapshot(
            int minQuartX,
            int minQuartY,
            int minQuartZ,
            int ySize,
            NoiseBiomeResolver resolver,
            long seed
        ) {
            Holder<Biome>[] palette = newHolderArray(LINEAR_PALETTE_LIMIT);
            int paletteSize = 0;
            IdentityHashMap<Holder<Biome>, Integer> idMap = null;
            boolean hasAliased = false;
            Holder<Biome> lastHolder = null;
            int lastId = -1;

            short[] sliceUniform = new short[ySize];
            byte[][] slices = new byte[ySize][];
            byte[] scratch = new byte[SLICE_CELLS];
            byte[] prevMixed = null;
            Holder<Biome>[] overflow = null;
            long deduped = 0L;

            for (int y = 0; y < ySize; y++) {
                int qy = minQuartY + y;
                if (overflow != null) {
                    int base = y * SLICE_CELLS;
                    for (int x = 0; x < SLICE_SIZE; x++) {
                        int qx = minQuartX + x;
                        int row = base + x * SLICE_SIZE;
                        for (int z = 0; z < SLICE_SIZE; z++) {
                            overflow[row + z] = resolver.getNoiseBiome(qx, qy, minQuartZ + z);
                        }
                    }
                    continue;
                }

                int firstId = -1;
                boolean uniform = true;
                int xz = 0;
                for (int x = 0; x < SLICE_SIZE; x++) {
                    int qx = minQuartX + x;
                    for (int z = 0; z < SLICE_SIZE; z++, xz++) {
                        Holder<Biome> h = resolver.getNoiseBiome(qx, qy, minQuartZ + z);
                        if (overflow != null) {
                            overflow[y * SLICE_CELLS + xz] = h;
                            continue;
                        }
                        if (h == null) {
                            overflow = promoteToOverflow(
                                ySize, y, xz, palette, sliceUniform, slices, scratch);
                            overflow[y * SLICE_CELLS + xz] = null;
                            continue;
                        }
                        int id;
                        if (h == lastHolder) {
                            id = lastId;
                        } else {
                            id = -1;
                            if (idMap == null) {
                                for (int i = 0; i < paletteSize; i++) {
                                    Holder<Biome> existing = palette[i];
                                    if (existing == h) {
                                        id = i;
                                        break;
                                    }
                                    if (!hasAliased && existing.equals(h)) {
                                        hasAliased = true;
                                    }
                                }
                            } else {
                                Integer boxed = idMap.get(h);
                                if (boxed != null) {
                                    id = boxed.intValue();
                                }
                            }
                            if (id < 0) {
                                if (paletteSize >= MAX_COMPACT_PALETTE) {
                                    overflow = promoteToOverflow(
                                        ySize, y, xz, palette, sliceUniform, slices, scratch);
                                    overflow[y * SLICE_CELLS + xz] = h;
                                    if (WorldgenAccelState.STATS) {
                                        WorldgenAccelState.biomeSnapshotOverflows.increment();
                                    }
                                    continue;
                                }
                                if (paletteSize == palette.length) {
                                    int nextCap = Math.min(MAX_COMPACT_PALETTE, palette.length << 2);
                                    palette = Arrays.copyOf(palette, nextCap);
                                }
                                id = paletteSize++;
                                palette[id] = h;
                                if (idMap != null) {
                                    idMap.put(h, Integer.valueOf(id));
                                } else if (paletteSize > LINEAR_PALETTE_LIMIT) {
                                    idMap = new IdentityHashMap<>(64);
                                    for (int i = 0; i < paletteSize; i++) {
                                        idMap.put(palette[i], Integer.valueOf(i));
                                    }
                                    // Conservatively use equals() above 16 distinct references.
                                    hasAliased = true;
                                }
                            }
                            lastHolder = h;
                            lastId = id;
                        }
                        scratch[xz] = (byte) id;
                        if (xz == 0) {
                            firstId = id;
                        } else if (id != firstId) {
                            uniform = false;
                        }
                    }
                }

                if (overflow == null) {
                    if (uniform) {
                        sliceUniform[y] = (short) firstId;
                    } else {
                        sliceUniform[y] = -1;
                        if (prevMixed != null && Arrays.equals(scratch, prevMixed)) {
                            slices[y] = prevMixed;
                            deduped++;
                        } else {
                            byte[] copy = scratch.clone();
                            slices[y] = copy;
                            prevMixed = copy;
                        }
                    }
                }
            }

            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.biomeSnapshots.increment();
                if (deduped > 0L) {
                    WorldgenAccelState.biomeSlicesDeduped.add(deduped);
                }
            }
            if (overflow != null) {
                return new CompactChunkBiomeResolver(
                    minQuartX, minQuartY, minQuartZ, ySize, seed,
                    null, null, null, true, overflow);
            }
            return new CompactChunkBiomeResolver(
                minQuartX, minQuartY, minQuartZ, ySize, seed,
                palette, sliceUniform, slices, hasAliased, null);
        }

        private static Holder<Biome>[] promoteToOverflow(
            int ySize,
            int curY,
            int curXz,
            Holder<Biome>[] palette,
            short[] sliceUniform,
            byte[][] slices,
            byte[] scratch
        ) {
            Holder<Biome>[] out = newHolderArray(ySize * SLICE_CELLS);
            for (int py = 0; py < curY; py++) {
                int base = py * SLICE_CELLS;
                int u = sliceUniform[py];
                if (u >= 0) {
                    Arrays.fill(out, base, base + SLICE_CELLS, palette[u]);
                } else {
                    byte[] s = slices[py];
                    for (int i = 0; i < SLICE_CELLS; i++) {
                        out[base + i] = palette[s[i] & 0xFF];
                    }
                }
            }
            int curBase = curY * SLICE_CELLS;
            for (int i = 0; i < curXz; i++) {
                out[curBase + i] = palette[scratch[i] & 0xFF];
            }
            return out;
        }

        boolean isOverflowed() {
            return overflow != null;
        }

        int distinctMixedSliceCount() {
            if (slices == null) {
                return 0;
            }
            IdentityHashMap<byte[], Boolean> seen = new IdentityHashMap<>();
            for (byte[] s : slices) {
                if (s != null) {
                    seen.put(s, Boolean.TRUE);
                }
            }
            return seen.size();
        }

        private int getPaletteId(int x, int y, int z) {
            int u = sliceUniform[y];
            return u >= 0 ? u : (slices[y][x * SLICE_SIZE + z] & 0xFF);
        }

        private Holder<Biome> getNoiseBiome(int x, int y, int z) {
            if (overflow != null) {
                return overflow[y * SLICE_CELLS + x * SLICE_SIZE + z];
            }
            return palette[getPaletteId(x, y, z)];
        }

        @Override
        public PalettedContainer<Holder<Biome>> fillSection(
            PalettedContainerRO<Holder<Biome>> existing,
            int minBlockX,
            int minBlockY,
            int minBlockZ
        ) {
            int baseY = QuartPos.fromBlock(minBlockY) - minQuartY;
            if (overflow == null && baseY >= 1 && baseY + 4 < ySize) {
                int u = sliceUniform[baseY - 1];
                if (u >= 0
                    && sliceUniform[baseY] == u
                    && sliceUniform[baseY + 1] == u
                    && sliceUniform[baseY + 2] == u
                    && sliceUniform[baseY + 3] == u
                    && sliceUniform[baseY + 4] == u) {
                    if (WorldgenAccelState.STATS) {
                        WorldgenAccelState.biomeUniformSections.increment();
                    }
                    return existing.recreate(palette[u], 0);
                }
            }
            int count = countPossibleBiomesInSection(baseY);
            Holder<Biome> first = getNoiseBiome(1, baseY, 1);
            PalettedContainer<Holder<Biome>> container = existing.recreate(first, Mth.ceillog2(count));
            if (count > 1) {
                fillUpscaledBiomes(container, minBlockX, minBlockY, minBlockZ, baseY - 1);
            } else if (WorldgenAccelState.STATS) {
                WorldgenAccelState.biomeUniformSections.increment();
            }
            return container;
        }

        private int countPossibleBiomesInSection(int baseY) {
            if (overflow == null && !hasAliasedHolders) {
                long b0 = 0L;
                long b1 = 0L;
                long b2 = 0L;
                long b3 = 0L;
                byte[] prevSlice = null;
                for (int dy = 0; dy < SLICE_SIZE; dy++) {
                    int sy = baseY + dy - 1;
                    int u = sliceUniform[sy];
                    if (u >= 0) {
                        switch (u >>> 6) {
                            case 0 -> b0 |= 1L << u;
                            case 1 -> b1 |= 1L << u;
                            case 2 -> b2 |= 1L << u;
                            default -> b3 |= 1L << u;
                        }
                    } else {
                        byte[] s = slices[sy];
                        if (s == prevSlice) {
                            continue;
                        }
                        prevSlice = s;
                        for (int i = 0; i < SLICE_CELLS; i++) {
                            int id = s[i] & 0xFF;
                            switch (id >>> 6) {
                                case 0 -> b0 |= 1L << id;
                                case 1 -> b1 |= 1L << id;
                                case 2 -> b2 |= 1L << id;
                                default -> b3 |= 1L << id;
                            }
                        }
                    }
                }
                return Long.bitCount(b0) + Long.bitCount(b1) + Long.bitCount(b2) + Long.bitCount(b3);
            }
            ObjectArraySet<Holder<Biome>> set = new ObjectArraySet<>(1);
            for (int x = 0; x < SLICE_SIZE; x++) {
                for (int z = 0; z < SLICE_SIZE; z++) {
                    for (int dy = 0; dy < SLICE_SIZE; dy++) {
                        set.add(getNoiseBiome(x, baseY + dy - 1, z));
                    }
                }
            }
            return set.size();
        }

        private void fillUpscaledBiomes(
            PalettedContainer<Holder<Biome>> container,
            int minBlockX,
            int minBlockY,
            int minBlockZ,
            int cellBaseY
        ) {
            boolean aligned = minBlockX == QuartPos.toBlock(minQuartX + 1)
                && minBlockZ == QuartPos.toBlock(minQuartZ + 1)
                && (minBlockY & 3) == 0;
            for (int cx = 0; cx < 5; cx++) {
                int x0 = getInterpolationCellStart(cx);
                int x1 = getInterpolationCellEnd(cx);
                for (int cz = 0; cz < 5; cz++) {
                    int z0 = getInterpolationCellStart(cz);
                    int z1 = getInterpolationCellEnd(cz);
                    for (int cy = 0; cy < 5; cy++) {
                        int y0 = getInterpolationCellStart(cy);
                        int y1 = getInterpolationCellEnd(cy);
                        int cyAbs = cellBaseY + cy;
                        if (isUniformCell(cx, cyAbs, cz)) {
                            container.fillUnchecked(
                                x0, y0, z0, x1, y1, z1, getNoiseBiome(cx, cyAbs, cz));
                        } else if (aligned) {
                            fillCellAligned(
                                container, cx, cyAbs, cz,
                                minBlockX, minBlockY, minBlockZ,
                                x0, y0, z0, x1, y1, z1);
                        } else {
                            for (int lx = x0; lx <= x1; lx++) {
                                for (int lz = z0; lz <= z1; lz++) {
                                    for (int ly = y0; ly <= y1; ly++) {
                                        container.setUnchecked(
                                            lx, ly, lz,
                                            getBiome(minBlockX + lx, minBlockY + ly, minBlockZ + lz));
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        private boolean isUniformCell(int x, int y, int z) {
            if (overflow == null && !hasAliasedHolders) {
                int id0 = getPaletteId(x, y, z);
                return id0 == getPaletteId(x, y, z + 1)
                    && id0 == getPaletteId(x, y + 1, z)
                    && id0 == getPaletteId(x, y + 1, z + 1)
                    && id0 == getPaletteId(x + 1, y, z)
                    && id0 == getPaletteId(x + 1, y, z + 1)
                    && id0 == getPaletteId(x + 1, y + 1, z)
                    && id0 == getPaletteId(x + 1, y + 1, z + 1);
            }
            Holder<Biome> h0 = getNoiseBiome(x, y, z);
            return h0.equals(getNoiseBiome(x, y, z + 1))
                && h0.equals(getNoiseBiome(x, y + 1, z))
                && h0.equals(getNoiseBiome(x, y + 1, z + 1))
                && h0.equals(getNoiseBiome(x + 1, y, z))
                && h0.equals(getNoiseBiome(x + 1, y, z + 1))
                && h0.equals(getNoiseBiome(x + 1, y + 1, z))
                && h0.equals(getNoiseBiome(x + 1, y + 1, z + 1));
        }

        private void fillCellAligned(
            PalettedContainer<Holder<Biome>> container,
            int cx,
            int cy,
            int cz,
            int minBlockX,
            int minBlockY,
            int minBlockZ,
            int x0,
            int y0,
            int z0,
            int x1,
            int y1,
            int z1
        ) {
            double[] cf = this.cornerFiddle;
            Holder<Biome>[] ch = this.cornerHolders;
            if (cf == null) {
                cf = new double[24];
                ch = newHolderArray(8);
                this.cornerFiddle = cf;
                this.cornerHolders = ch;
            }
            for (int c = 0; c < 8; c++) {
                int lx = (c & 4) == 0 ? cx : cx + 1;
                int ly = (c & 2) == 0 ? cy : cy + 1;
                int lz = (c & 1) == 0 ? cz : cz + 1;
                ch[c] = getNoiseBiome(lx, ly, lz);
                long s = prepareFiddleSeed(seed, minQuartX + lx, minQuartY + ly, minQuartZ + lz);
                int off = c * 3;
                cf[off] = getFiddle(s);
                s = LinearCongruentialGenerator.next(s, seed);
                cf[off + 1] = getFiddle(s);
                s = LinearCongruentialGenerator.next(s, seed);
                cf[off + 2] = getFiddle(s);
            }
            for (int lx = x0; lx <= x1; lx++) {
                double fx = ((minBlockX + lx - 2) & 3) / 4.0;
                for (int lz = z0; lz <= z1; lz++) {
                    double fz = ((minBlockZ + lz - 2) & 3) / 4.0;
                    for (int ly = y0; ly <= y1; ly++) {
                        double fy = ((minBlockY + ly - 2) & 3) / 4.0;
                        int bestCorner = 0;
                        double bestDist = Double.POSITIVE_INFINITY;
                        for (int c = 0; c < 8; c++) {
                            double dx = (c & 4) == 0 ? fx : fx - 1.0;
                            double dy = (c & 2) == 0 ? fy : fy - 1.0;
                            double dz = (c & 1) == 0 ? fz : fz - 1.0;
                            int off = c * 3;
                            // Exact CachedChunkBiomeResolver.getFiddledDistance addition order: x + y + z.
                            double dist = Mth.square(dx + cf[off])
                                + Mth.square(dy + cf[off + 1])
                                + Mth.square(dz + cf[off + 2]);
                            if (bestDist > dist) {
                                bestCorner = c;
                                bestDist = dist;
                            }
                        }
                        container.setUnchecked(lx, ly, lz, ch[bestCorner]);
                    }
                }
            }
            Arrays.fill(ch, null);
        }

        @Override
        public Holder<Biome> getBiome(int bx, int by, int bz) {
            int sx = bx - 2;
            int sy = by - 2;
            int sz = bz - 2;
            int qx = (sx >> 2) - minQuartX;
            int qy = (sy >> 2) - minQuartY;
            int qz = (sz >> 2) - minQuartZ;
            double fx = (sx & 3) / 4.0;
            double fy = (sy & 3) / 4.0;
            double fz = (sz & 3) / 4.0;
            int bestCorner = 0;
            double bestDist = Double.POSITIVE_INFINITY;
            for (int c = 0; c < 8; c++) {
                boolean xLow = (c & 4) == 0;
                boolean yLow = (c & 2) == 0;
                boolean zLow = (c & 1) == 0;
                int cx = xLow ? qx : qx + 1;
                int cy = yLow ? qy : qy + 1;
                int cz = zLow ? qz : qz + 1;
                double dx = xLow ? fx : fx - 1.0;
                double dy = yLow ? fy : fy - 1.0;
                double dz = zLow ? fz : fz - 1.0;
                long s = prepareFiddleSeed(seed, minQuartX + cx, minQuartY + cy, minQuartZ + cz);
                double fdx = getFiddle(s);
                s = LinearCongruentialGenerator.next(s, seed);
                double fdy = getFiddle(s);
                s = LinearCongruentialGenerator.next(s, seed);
                double fdz = getFiddle(s);
                double dist = Mth.square(dx + fdx) + Mth.square(dy + fdy) + Mth.square(dz + fdz);
                if (bestDist > dist) {
                    bestCorner = c;
                    bestDist = dist;
                }
            }
            int rx = (bestCorner & 4) == 0 ? qx : qx + 1;
            int ry = (bestCorner & 2) == 0 ? qy : qy + 1;
            int rz = (bestCorner & 1) == 0 ? qz : qz + 1;
            return getNoiseBiome(rx, ry, rz);
        }

        private static int getInterpolationCellStart(int cell) {
            return Math.max(QuartPos.toBlock(cell) - 2, 0);
        }

        private static int getInterpolationCellEnd(int cell) {
            return Math.min(QuartPos.toBlock(cell) + 2, 16) - 1;
        }

        private static long prepareFiddleSeed(long seed, int qx, int qy, int qz) {
            long s = seed;
            s = LinearCongruentialGenerator.next(s, qx);
            s = LinearCongruentialGenerator.next(s, qy);
            s = LinearCongruentialGenerator.next(s, qz);
            s = LinearCongruentialGenerator.next(s, qx);
            s = LinearCongruentialGenerator.next(s, qy);
            s = LinearCongruentialGenerator.next(s, qz);
            return s;
        }

        private static double getFiddle(long s) {
            double d = (double) Math.floorMod(s >> 24, 1024) / 1024.0;
            return (d - 0.5) * 0.9;
        }
    }

    // -------------------------------------------------------------------------
    // 2. Direct packed-word PalettedContainer.pack
    // -------------------------------------------------------------------------

    /**
     * Fast path for {@code PalettedContainer.pack(Strategy)} handling 0-bit single-value storage,
     * identity palettes, and same-width ({@code 1..8}-bit) palette remaps directly on packed
     * {@code long[]} words. Returns {@code null} to fall back cleanly to vanilla on cross-width,
     * {@code > 8}-bit, custom, or malformed containers.
     */
    @SuppressWarnings("unchecked")
    public static <T> PalettedContainerRO.PackedData<T> tryPack(
        PalettedContainer<T> container,
        Strategy<T> strategy
    ) {
        if (!WorldgenAccelState.isPalettePackEnabled()
            || container == null
            || strategy == null
            || !(container instanceof PackBridge bridge)) {
            return null;
        }
        container.acquire();
        try {
            Object[] pair = PACK_PAIR_SCRATCH.get();
            Palette<T> palette;
            BitStorage storage;
            try {
                bridge.marrow$readPackData(pair);
                palette = (Palette<T>) pair[0];
                storage = (BitStorage) pair[1];
            } finally {
                pair[0] = null;
                pair[1] = null;
            }
            return tryPackSnapshot(
                palette,
                storage,
                strategy.entryCount(),
                size -> bridge.marrow$bitsInStorage(strategy, size));
        } finally {
            container.release();
        }
    }

    /**
     * Package-private core of {@link #tryPack} so parity tests can exercise exact
     * {@code (palette, storage)} combinations including dirty padding bits and aliased palettes.
     */
    static <T> PalettedContainerRO.PackedData<T> tryPackSnapshot(
        Palette<T> palette,
        BitStorage storage,
        int entryCount,
        IntUnaryOperator bitsInStorageFn
    ) {
        if (!WorldgenAccelState.isPalettePackEnabled()
            || palette == null
            || storage == null
            || entryCount <= 0
            || storage.getSize() != entryCount) {
            return null;
        }
        Class<?> palCls = palette.getClass();
        if (palCls != SingleValuePalette.class
            && palCls != LinearPalette.class
            && palCls != HashMapPalette.class) {
            return recordPackFallback();
        }

        if (storage.getClass() == ZeroBitStorage.class) {
            T v0 = palette.valueFor(0);
            if (v0 == null || bitsInStorageFn.applyAsInt(1) != 0) {
                return recordPackFallback();
            }
            ArrayList<T> entries = new ArrayList<>(1);
            entries.add(v0);
            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.packZeroBitHits.increment();
            }
            return new PalettedContainerRO.PackedData<>(entries, Optional.empty(), 0);
        }

        if (storage.getClass() != SimpleBitStorage.class) {
            return recordPackFallback();
        }
        SimpleBitStorage sbs = (SimpleBitStorage) storage;
        int bits = sbs.getBits();
        if (bits < 1 || bits > 8) {
            return recordPackFallback();
        }
        int maxIds = 1 << bits;
        int palSize = palette.getSize();
        if (palSize <= 0 || palSize > maxIds) {
            return recordPackFallback();
        }
        int valuesPerLong = 64 / bits;
        int expectedWords = (entryCount + valuesPerLong - 1) / valuesPerLong;
        long[] raw = sbs.getRaw();
        if (raw == null || raw.length != expectedWords) {
            return recordPackFallback();
        }

        int mask = maxIds - 1;
        int[] oldToNew = PACK_REMAP_SCRATCH.get();
        Arrays.fill(oldToNew, 0, palSize, -1);
        ArrayList<T> entries = new ArrayList<>(palSize);
        IdentityHashMap<T, Integer> seenValues = null;
        boolean identity = true;
        int seenOldIds = 0;
        int lastOld = -1;
        boolean haveLastWord = false;
        long lastWord = 0L;
        int lastWordIdx = expectedWords - 1;
        int tailCount = entryCount - lastWordIdx * valuesPerLong;

        // Pass 1: discover first-seen palette order using reference identity (==), matching
        // HashMapPalette / CrudeIncrementalIntIdentityHashBiMap.
        for (int w = 0; w < expectedWords; w++) {
            long word = raw[w];
            int count = (w == lastWordIdx) ? tailCount : valuesPerLong;
            if (word == 0L && oldToNew[0] >= 0) {
                continue;
            }
            if (haveLastWord && word == lastWord && count == valuesPerLong) {
                continue;
            }
            long cur = word;
            for (int lane = 0; lane < count; lane++) {
                int oldId = (int) cur & mask;
                cur >>>= bits;
                if (oldId == lastOld) {
                    continue;
                }
                lastOld = oldId;
                if (oldId >= palSize) {
                    return recordPackFallback();
                }
                if (oldToNew[oldId] >= 0) {
                    continue;
                }
                T val = palette.valueFor(oldId);
                if (val == null) {
                    return recordPackFallback();
                }
                int newId = -1;
                if (seenValues == null) {
                    int n = entries.size();
                    for (int i = 0; i < n; i++) {
                        if (entries.get(i) == val) {
                            newId = i;
                            break;
                        }
                    }
                } else {
                    Integer boxed = seenValues.get(val);
                    if (boxed != null) {
                        newId = boxed.intValue();
                    }
                }
                if (newId < 0) {
                    newId = entries.size();
                    entries.add(val);
                    if (seenValues != null) {
                        seenValues.put(val, Integer.valueOf(newId));
                    } else if (entries.size() > LINEAR_PALETTE_LIMIT) {
                        seenValues = new IdentityHashMap<>(palSize * 2);
                        for (int i = 0; i < entries.size(); i++) {
                            seenValues.put(entries.get(i), Integer.valueOf(i));
                        }
                    }
                }
                oldToNew[oldId] = newId;
                if (newId != oldId) {
                    identity = false;
                }
                seenOldIds++;
            }
            if (count == valuesPerLong) {
                lastWord = word;
                haveLastWord = true;
            }
            // Only stop early when every representable bit pattern has been mapped so a corrupt
            // oldId >= palSize in a later word still falls back to vanilla.
            if (seenOldIds == maxIds) {
                break;
            }
        }

        int outBits = bitsInStorageFn.applyAsInt(entries.size());
        if (outBits == 0) {
            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.packZeroBitHits.increment();
            }
            return new PalettedContainerRO.PackedData<>(entries, Optional.empty(), 0);
        }
        if (outBits != bits) {
            return recordPackFallback();
        }

        int usedBitsPerFullWord = valuesPerLong * bits;
        if (identity) {
            long[] out = raw.clone();
            if (usedBitsPerFullWord < 64) {
                long fullMask = (1L << usedBitsPerFullWord) - 1L;
                for (int w = 0; w < lastWordIdx; w++) {
                    out[w] &= fullMask;
                }
            }
            int tailBits = tailCount * bits;
            if (tailBits < 64) {
                out[lastWordIdx] &= (1L << tailBits) - 1L;
            }
            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.packIdentityHits.increment();
            }
            return new PalettedContainerRO.PackedData<>(entries, Optional.of(Arrays.stream(out)), outBits);
        }

        long[] out = new long[expectedWords];
        if (bits == 4) {
            remap4Bit(raw, out, oldToNew, lastWordIdx, tailCount);
        } else {
            remapGeneral(raw, out, oldToNew, bits, mask, valuesPerLong, lastWordIdx, tailCount);
        }
        if (WorldgenAccelState.STATS) {
            WorldgenAccelState.packRemapHits.increment();
        }
        return new PalettedContainerRO.PackedData<>(entries, Optional.of(Arrays.stream(out)), outBits);
    }

    private static void remap4Bit(
        long[] raw,
        long[] out,
        int[] oldToNew,
        int lastWordIdx,
        int tailCount
    ) {
        long zeroWord = oldToNew[0] >= 0 ? (oldToNew[0] & 0xFL) * 0x1111_1111_1111_1111L : 0L;
        boolean haveZero = oldToNew[0] >= 0;
        boolean havePrev = false;
        long prevIn = 0L;
        long prevOut = 0L;
        int fullWords = (tailCount == 16) ? (lastWordIdx + 1) : lastWordIdx;
        for (int w = 0; w < fullWords; w++) {
            long word = raw[w];
            if (word == 0L && haveZero) {
                out[w] = zeroWord;
                continue;
            }
            if (havePrev && word == prevIn) {
                out[w] = prevOut;
                continue;
            }
            long packed = 0L;
            long cur = word;
            for (int shift = 0; shift < 64; shift += 4) {
                packed |= ((long) oldToNew[(int) cur & 0xF]) << shift;
                cur >>>= 4;
            }
            out[w] = packed;
            prevIn = word;
            prevOut = packed;
            havePrev = true;
        }
        if (tailCount < 16) {
            long cur = raw[lastWordIdx];
            long packed = 0L;
            int shift = 0;
            for (int lane = 0; lane < tailCount; lane++, shift += 4) {
                packed |= ((long) oldToNew[(int) cur & 0xF]) << shift;
                cur >>>= 4;
            }
            out[lastWordIdx] = packed;
        }
    }

    private static void remapGeneral(
        long[] raw,
        long[] out,
        int[] oldToNew,
        int bits,
        int mask,
        int valuesPerLong,
        int lastWordIdx,
        int tailCount
    ) {
        boolean havePrev = false;
        long prevIn = 0L;
        long prevOut = 0L;
        int fullWords = (tailCount == valuesPerLong) ? (lastWordIdx + 1) : lastWordIdx;
        for (int w = 0; w < fullWords; w++) {
            long word = raw[w];
            if (havePrev && word == prevIn) {
                out[w] = prevOut;
                continue;
            }
            long packed = 0L;
            long cur = word;
            int shift = 0;
            for (int lane = 0; lane < valuesPerLong; lane++, shift += bits) {
                packed |= ((long) oldToNew[(int) cur & mask]) << shift;
                cur >>>= bits;
            }
            out[w] = packed;
            prevIn = word;
            prevOut = packed;
            havePrev = true;
        }
        if (tailCount < valuesPerLong) {
            long cur = raw[lastWordIdx];
            long packed = 0L;
            int shift = 0;
            for (int lane = 0; lane < tailCount; lane++, shift += bits) {
                packed |= ((long) oldToNew[(int) cur & mask]) << shift;
                cur >>>= bits;
            }
            out[lastWordIdx] = packed;
        }
    }

    private static <T> PalettedContainerRO.PackedData<T> recordPackFallback() {
        if (WorldgenAccelState.STATS) {
            WorldgenAccelState.packFallbacks.increment();
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // 3. Exact-key Climate.RTree.search cache
    // -------------------------------------------------------------------------

    /**
     * Checks the calling thread's weak-referenced cache for an exact match on
     * {@code (tree, metric, target)} and compatible {@code lastResult} leaf.
     *
     * <p>A hit is valid only when {@code currentPrev == foundLeaf} (starting a search from the
     * winning leaf of the exact same key can only prune a superset of subtrees, preserving ties,
     * offsets, and {@code long} overflow semantics without modifying {@code lastResult}) or when
     * {@code currentPrev == prevLeaf} (identical inputs to the recorded search, updating
     * {@code lastResult} to {@code foundLeaf}).
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static Object lookupClimate(
        Object tree,
        Climate.TargetPoint target,
        Object metric,
        ThreadLocal lastResult,
        Object currentPrev
    ) {
        if (!WorldgenAccelState.isClimateCacheEnabled()
            || tree == null
            || target == null
            || metric == null
            || lastResult == null) {
            return CLIMATE_MISS;
        }
        long epoch = CLIMATE_EPOCH.get();
        ClimateCache cache = CLIMATE_CACHE.get();
        if (cache.epoch != epoch) {
            cache.clear(epoch);
            return recordClimateMiss();
        }
        if (cache.treeRef == null || cache.treeRef.get() != tree
            || cache.metricRef == null || cache.metricRef.get() != metric) {
            return recordClimateMiss();
        }
        long t = target.temperature();
        long h = target.humidity();
        long c = target.continentalness();
        long e = target.erosion();
        long d = target.depth();
        long w = target.weirdness();
        ClimateSlot slot = cache.slots[climateSlotIndex(t, h, c, e, d, w)];
        if (slot.gen != cache.gen
            || slot.t != t || slot.h != h || slot.c != c
            || slot.e != e || slot.d != d || slot.w != w) {
            return recordClimateMiss();
        }
        Object foundLeaf = slot.foundLeafRef != null ? slot.foundLeafRef.get() : null;
        if (foundLeaf == null) {
            return recordClimateMiss();
        }
        Object value;
        if (slot.valueIsNull) {
            value = null;
        } else {
            value = slot.valueRef != null ? slot.valueRef.get() : null;
            if (value == null) {
                return recordClimateMiss();
            }
        }
        if (currentPrev == foundLeaf) {
            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.climateHits.increment();
            }
            return value;
        }
        boolean prevMatches = slot.prevWasNull
            ? (currentPrev == null)
            : (currentPrev != null && slot.prevLeafRef != null && slot.prevLeafRef.get() == currentPrev);
        if (prevMatches) {
            lastResult.set(foundLeaf);
            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.climateHits.increment();
            }
            return value;
        }
        return recordClimateMiss();
    }

    /** Records a completed {@code Climate.RTree.search} result in the calling thread's weak cache. */
    public static void recordClimate(
        Object value,
        Object tree,
        Climate.TargetPoint target,
        Object metric,
        Object prevLeaf,
        Object foundLeaf
    ) {
        if (!WorldgenAccelState.isClimateCacheEnabled()
            || tree == null
            || target == null
            || metric == null
            || foundLeaf == null) {
            return;
        }
        long epoch = CLIMATE_EPOCH.get();
        ClimateCache cache = CLIMATE_CACHE.get();
        if (cache.epoch != epoch) {
            cache.clear(epoch);
        }
        if (cache.treeRef == null || cache.treeRef.get() != tree
            || cache.metricRef == null || cache.metricRef.get() != metric) {
            cache.resetOwner(tree, metric);
        }
        long t = target.temperature();
        long h = target.humidity();
        long c = target.continentalness();
        long e = target.erosion();
        long d = target.depth();
        long w = target.weirdness();
        ClimateSlot slot = cache.slots[climateSlotIndex(t, h, c, e, d, w)];
        slot.t = t;
        slot.h = h;
        slot.c = c;
        slot.e = e;
        slot.d = d;
        slot.w = w;
        if (prevLeaf == null) {
            slot.prevWasNull = true;
            slot.prevLeafRef = null;
        } else {
            slot.prevWasNull = false;
            if (slot.prevLeafRef == null || slot.prevLeafRef.get() != prevLeaf) {
                slot.prevLeafRef = new WeakReference<>(prevLeaf);
            }
        }
        if (slot.foundLeafRef == null || slot.foundLeafRef.get() != foundLeaf) {
            slot.foundLeafRef = new WeakReference<>(foundLeaf);
        }
        if (value == null) {
            slot.valueIsNull = true;
            slot.valueRef = null;
        } else {
            slot.valueIsNull = false;
            if (slot.valueRef == null || slot.valueRef.get() != value) {
                slot.valueRef = new WeakReference<>(value);
            }
        }
        slot.gen = cache.gen;
    }

    private static Object recordClimateMiss() {
        if (WorldgenAccelState.STATS) {
            WorldgenAccelState.climateMisses.increment();
        }
        return CLIMATE_MISS;
    }

    private static int climateSlotIndex(long t, long h, long c, long e, long d, long w) {
        long x = t * 0x9E3779B97F4A7C15L;
        x ^= h * 0xBF58476D1CE4E5B9L;
        x ^= c * 0x94D049BB133111EBL;
        x ^= e * 0xD6E8FEB866AFD5B5L;
        x ^= d * 0xA0761D6478BD642FL;
        x ^= w * 0xE7037ED1A0B428DBL;
        x ^= x >>> 32;
        x ^= x >>> 16;
        return (int) x & CLIMATE_MASK;
    }

    private static final class ClimateSlot {
        int gen;
        long t;
        long h;
        long c;
        long e;
        long d;
        long w;
        boolean prevWasNull;
        boolean valueIsNull;
        WeakReference<Object> prevLeafRef;
        WeakReference<Object> foundLeafRef;
        WeakReference<Object> valueRef;

        void clearRefs() {
            gen = 0;
            prevWasNull = false;
            valueIsNull = false;
            prevLeafRef = null;
            foundLeafRef = null;
            valueRef = null;
        }
    }

    private static final class ClimateCache {
        long epoch;
        int gen = 1;
        WeakReference<Object> treeRef;
        WeakReference<Object> metricRef;
        final ClimateSlot[] slots = new ClimateSlot[CLIMATE_SLOTS];

        ClimateCache() {
            for (int i = 0; i < CLIMATE_SLOTS; i++) {
                slots[i] = new ClimateSlot();
            }
        }

        void clear(long newEpoch) {
            this.epoch = newEpoch;
            this.treeRef = null;
            this.metricRef = null;
            for (int i = 0; i < CLIMATE_SLOTS; i++) {
                slots[i].clearRefs();
            }
            this.gen = 1;
        }

        void resetOwner(Object tree, Object metric) {
            this.treeRef = new WeakReference<>(tree);
            this.metricRef = new WeakReference<>(metric);
            for (int i = 0; i < CLIMATE_SLOTS; i++) {
                slots[i].clearRefs();
            }
            this.gen = (this.gen == Integer.MAX_VALUE) ? 1 : (this.gen + 1);
        }
    }
}
