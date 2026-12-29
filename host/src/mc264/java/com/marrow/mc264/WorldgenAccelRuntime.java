package com.marrow.mc264;

import com.marrow.hostcore.Mc264WorldgenAccelHooks.HeightmapBridge;
import com.marrow.hostcore.Mc264WorldgenAccelHooks.PackBridge;
import com.marrow.hostcore.Mc264WorldgenAccelHooks.RTreeBridge;
import com.marrow.hostcore.Mc264WorldgenAccelHooks.RTreeLeafBridge;
import com.marrow.hostcore.Mc264WorldgenAccelHooks.RTreeNodeBridge;
import com.marrow.hostcore.Mc264WorldgenAccelHooks.RTreeSubTreeBridge;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.RandomAccess;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import java.util.function.Predicate;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.levelgen.Heightmap;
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

    /** Sentinel returned by {@link #tryFindClimate} for vanilla fallback (distinct from {@code null} values). */
    public static final Object CLIMATE_MISS = new Object();

    private static final int MAX_COMPACT_SECTIONS = 4096;
    private static final int MAX_COMPACT_PALETTE = 256;
    private static final int LINEAR_PALETTE_LIMIT = 16;
    private static final int SLICE_SIZE = 6;
    private static final int SLICE_CELLS = SLICE_SIZE * SLICE_SIZE;
    /**
     * Mutable single-element {@link java.util.List} storing its initial entry inline to avoid a
     * separate 1-element {@code Object[]} on zero-bit palette packs; expands on structural edits.
     */
    private static final class SingleEntryList<T> extends AbstractList<T> implements RandomAccess {
        private T single;
        private ArrayList<T> overflow;

        SingleEntryList(T value) {
            this.single = value;
        }

        private ArrayList<T> expand() {
            ArrayList<T> list = this.overflow;
            if (list == null) {
                list = new ArrayList<>(2);
                list.add(this.single);
                this.single = null;
                this.overflow = list;
            }
            return list;
        }

        @Override
        public int size() {
            return overflow != null ? overflow.size() : 1;
        }

        @Override
        public T get(int index) {
            if (overflow != null) {
                return overflow.get(index);
            }
            Objects.checkIndex(index, 1);
            return single;
        }

        @Override
        public T set(int index, T element) {
            if (overflow != null) {
                return overflow.set(index, element);
            }
            Objects.checkIndex(index, 1);
            T prev = single;
            single = element;
            return prev;
        }

        @Override
        public void add(int index, T element) {
            if (overflow == null) {
                Objects.checkIndex(index, 2);
            }
            expand().add(index, element);
            modCount++;
        }

        @Override
        public T remove(int index) {
            if (overflow == null) {
                Objects.checkIndex(index, 1);
            }
            T removed = expand().remove(index);
            modCount++;
            return removed;
        }

        @Override
        public void clear() {
            if (overflow == null) {
                single = null;
                overflow = new ArrayList<>(0);
            } else {
                overflow.clear();
            }
            modCount++;
        }
    }

    /** Primitive-only scratch buffer for {@link #tryPack}; retains zero object references. */
    private static final ThreadLocal<int[]> PACK_REMAP_SCRATCH =
        ThreadLocal.withInitial(() -> new int[MAX_COMPACT_PALETTE]);

    /** Two-slot scratch array cleared immediately in {@code finally} after reading {@code data}. */
    private static final ThreadLocal<Object[]> PACK_PAIR_SCRATCH =
        ThreadLocal.withInitial(() -> new Object[2]);

    private static final int PACK_SEEN_CAP = 512; // 2x MAX_COMPACT_PALETTE (load factor <= 0.5)
    private static final int PACK_SEEN_MASK = PACK_SEEN_CAP - 1;

    /**
     * Bounded open-addressed reference-identity table for {@link #tryPackSnapshot} when a section
     * exceeds {@link #LINEAR_PALETTE_LIMIT} distinct values. Avoids per-call
     * {@link IdentityHashMap} allocation and {@code Integer} boxing; cleared in {@code finally}
     * before returning so zero palette object references are retained across calls.
     */
    private static final ThreadLocal<PackSeenScratch> PACK_SEEN_SCRATCH =
        ThreadLocal.withInitial(PackSeenScratch::new);

    private static final class PackSeenScratch {
        final Object[] keys = new Object[PACK_SEEN_CAP];
        final int[] ids = new int[PACK_SEEN_CAP];
        final int[] touched = new int[MAX_COMPACT_PALETTE];
        int touchedCount;

        int findOrInsert(Object val, int nextId) {
            int h = System.identityHashCode(val);
            int slot = (h ^ (h >>> 16)) & PACK_SEEN_MASK;
            while (true) {
                Object k = keys[slot];
                if (k == val) {
                    return ids[slot];
                }
                if (k == null) {
                    keys[slot] = val;
                    ids[slot] = nextId;
                    touched[touchedCount++] = slot;
                    return -1;
                }
                slot = (slot + 1) & PACK_SEEN_MASK;
            }
        }

        void clear() {
            for (int i = 0; i < touchedCount; i++) {
                keys[touched[i]] = null;
            }
            touchedCount = 0;
        }
    }

    private static final int FIDDLE_RING_PLANES = 8; // >= SLICE_SIZE (6); retains 2 overlapping Y planes across sections
    private static final int FIDDLE_RING_MASK = FIDDLE_RING_PLANES - 1;
    private static final int FIDDLE_RING_SLOTS = FIDDLE_RING_PLANES * SLICE_CELLS;

    /**
     * Primitive-only 8-Y-plane ring cache of biome corner fiddle offsets {@code (fx, fy, fz)} for
     * {@link CompactChunkBiomeResolver#fillUpscaledBiomes}. Retains zero object references and is
     * never accessed on uniform sections.
     */
    private static final ThreadLocal<BiomeFiddleScratch> BIOME_FIDDLE_SCRATCH =
        ThreadLocal.withInitial(BiomeFiddleScratch::new);

    private static final class BiomeFiddleScratch {
        final double[] offsets = new double[FIDDLE_RING_SLOTS * 3];
        final int[] tagLy = new int[FIDDLE_RING_SLOTS];
        long seed;
        int minQuartX;
        int minQuartY;
        int minQuartZ;
        boolean valid;

        void bind(long s, int mqx, int mqy, int mqz) {
            if (!valid || seed != s || minQuartX != mqx || minQuartY != mqy || minQuartZ != mqz) {
                Arrays.fill(tagLy, -1);
                seed = s;
                minQuartX = mqx;
                minQuartY = mqy;
                minQuartZ = mqz;
                valid = true;
            }
        }
    }

    /** Primitive-only scratch buffers for {@link #tryPrimeHeightmaps}; retains zero object references. */
    private static final ThreadLocal<HeightmapScratch> HEIGHTMAP_SCRATCH =
        ThreadLocal.withInitial(HeightmapScratch::new);

    private static final class HeightmapScratch {
        final int[] colRem = new int[256];
        final short[] rowActive = new short[16];
        final int[] palMask = new int[MAX_COMPACT_PALETTE];
    }

    private WorldgenAccelRuntime() {}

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
            // Exact Holder.Reference inherits Object.equals (reference identity) on MC 26.4.1.
            boolean allIdentityHolders = true;
            Holder<Biome> lastHolder = null;
            int lastId = -1;

            short[] sliceUniform = new short[ySize];
            byte[][] slices = null;
            byte[] scratch = new byte[SLICE_CELLS];
            byte[] prevMixed0 = null;
            byte[] prevMixed1 = null;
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
                                if (h.getClass() != Holder.Reference.class) {
                                    allIdentityHolders = false;
                                }
                                id = paletteSize++;
                                palette[id] = h;
                                if (idMap != null) {
                                    idMap.put(h, Integer.valueOf(id));
                                    if (!allIdentityHolders) {
                                        hasAliased = true;
                                    }
                                } else if (paletteSize > LINEAR_PALETTE_LIMIT) {
                                    idMap = new IdentityHashMap<>(64);
                                    for (int i = 0; i < paletteSize; i++) {
                                        idMap.put(palette[i], Integer.valueOf(i));
                                    }
                                    // Only fall back to equals() above 16 when a non-Holder.Reference
                                    // (e.g. Holder.Direct or subclass) could alias by value.
                                    if (!allIdentityHolders) {
                                        hasAliased = true;
                                    }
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
                        if (slices == null) {
                            slices = new byte[ySize][];
                        }
                        if (prevMixed0 != null && Arrays.equals(scratch, prevMixed0)) {
                            slices[y] = prevMixed0;
                            deduped++;
                        } else if (prevMixed1 != null && Arrays.equals(scratch, prevMixed1)) {
                            slices[y] = prevMixed1;
                            prevMixed1 = prevMixed0;
                            prevMixed0 = slices[y];
                            deduped++;
                        } else {
                            byte[] copy = scratch.clone();
                            slices[y] = copy;
                            prevMixed1 = prevMixed0;
                            prevMixed0 = copy;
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

        boolean hasAliasedHolders() {
            return hasAliasedHolders;
        }

        boolean hasMixedSliceArray() {
            return slices != null;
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

        int countPossibleBiomesInSection(int baseY) {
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
            BiomeFiddleScratch fiddleCache = null;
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
                            if (fiddleCache == null) {
                                fiddleCache = BIOME_FIDDLE_SCRATCH.get();
                                fiddleCache.bind(seed, minQuartX, minQuartY, minQuartZ);
                            }
                            fillCellAligned(
                                container, fiddleCache, cx, cyAbs, cz,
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
            BiomeFiddleScratch fiddleCache,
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
                int slot = ((ly & FIDDLE_RING_MASK) * SLICE_CELLS) + lx * SLICE_SIZE + lz;
                int coff = slot * 3;
                if (fiddleCache.tagLy[slot] != ly) {
                    long s = prepareFiddleSeed(seed, minQuartX + lx, minQuartY + ly, minQuartZ + lz);
                    fiddleCache.offsets[coff] = getFiddle(s);
                    s = LinearCongruentialGenerator.next(s, seed);
                    fiddleCache.offsets[coff + 1] = getFiddle(s);
                    s = LinearCongruentialGenerator.next(s, seed);
                    fiddleCache.offsets[coff + 2] = getFiddle(s);
                    fiddleCache.tagLy[slot] = ly;
                }
                int off = c * 3;
                cf[off] = fiddleCache.offsets[coff];
                cf[off + 1] = fiddleCache.offsets[coff + 1];
                cf[off + 2] = fiddleCache.offsets[coff + 2];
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
     * identity palettes, and {@code 1..8}-bit same-width or cross-width palette remaps directly on
     * packed {@code long[]} words. Returns {@code null} to fall back cleanly to vanilla on
     * {@code > 8}-bit, invalid output width, custom, or malformed containers.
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
                null,
                bridge,
                strategy);
        } finally {
            container.release();
        }
    }

    private static int resolveBitsInStorage(
        IntUnaryOperator bitsInStorageFn,
        PackBridge bridge,
        Object strategy,
        int paletteSize
    ) {
        return bridge != null
            ? bridge.marrow$bitsInStorage(strategy, paletteSize)
            : bitsInStorageFn.applyAsInt(paletteSize);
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
        return tryPackSnapshot(palette, storage, entryCount, bitsInStorageFn, null, null);
    }

    static <T> PalettedContainerRO.PackedData<T> tryPackSnapshot(
        Palette<T> palette,
        BitStorage storage,
        int entryCount,
        IntUnaryOperator bitsInStorageFn,
        PackBridge bridge,
        Strategy<T> strategy
    ) {
        if (!WorldgenAccelState.isPalettePackEnabled()
            || palette == null
            || storage == null
            || (bridge == null && bitsInStorageFn == null)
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
            if (v0 == null || resolveBitsInStorage(bitsInStorageFn, bridge, strategy, 1) != 0) {
                return recordPackFallback();
            }
            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.packZeroBitHits.increment();
            }
            return new PalettedContainerRO.PackedData<>(new SingleEntryList<>(v0), Optional.empty(), 0);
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
        // Hold the first live value locally so a section cleared back to 1 state allocates
        // ArrayList(1) instead of retaining the historical palSize capacity.
        T firstVal = null;
        ArrayList<T> entries = null;
        PackSeenScratch seenScratch = null;
        boolean identity = true;
        int seenOldIds = 0;
        int lastOld = -1;
        boolean haveLastWord = false;
        long lastWord = 0L;
        int lastWordIdx = expectedWords - 1;
        int tailCount = entryCount - lastWordIdx * valuesPerLong;

        // Pass 1: discover first-seen palette order using reference identity (==), matching
        // HashMapPalette / CrudeIncrementalIntIdentityHashBiMap.
        try {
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
                if (firstVal == null) {
                    firstVal = val;
                    newId = 0;
                } else if (entries == null) {
                    if (val == firstVal) {
                        newId = 0;
                    } else {
                        entries = new ArrayList<>(palSize);
                        entries.add(firstVal);
                        entries.add(val);
                        newId = 1;
                    }
                } else if (seenScratch == null) {
                    int n = entries.size();
                    for (int i = 0; i < n; i++) {
                        if (entries.get(i) == val) {
                            newId = i;
                            break;
                        }
                    }
                    if (newId < 0) {
                        newId = n;
                        entries.add(val);
                        if (entries.size() > LINEAR_PALETTE_LIMIT) {
                            seenScratch = PACK_SEEN_SCRATCH.get();
                            for (int i = 0; i < entries.size(); i++) {
                                seenScratch.findOrInsert(entries.get(i), i);
                            }
                        }
                    }
                } else {
                    int candidate = entries.size();
                    int existing = seenScratch.findOrInsert(val, candidate);
                    if (existing >= 0) {
                        newId = existing;
                    } else {
                        newId = candidate;
                        entries.add(val);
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
            // Once every valid palette ID has been mapped, validate remaining words with a
            // branchless SWAR check (when palSize < maxIds) so a corrupt oldId >= palSize in a
            // later word still falls back to vanilla without decoding every lane.
            if (seenOldIds == palSize) {
                if (palSize < maxIds && w < lastWordIdx
                    && !allRemainingLanesBelow(raw, w + 1, lastWordIdx, tailCount, bits, valuesPerLong, palSize)) {
                    return recordPackFallback();
                }
                break;
            }
        }
        } finally {
            if (seenScratch != null) {
                seenScratch.clear();
            }
        }

        if (entries == null) {
            entries = new ArrayList<>(1);
            entries.add(firstVal);
        }
        int outBits = resolveBitsInStorage(bitsInStorageFn, bridge, strategy, entries.size());
        if (outBits == 0) {
            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.packZeroBitHits.increment();
            }
            return new PalettedContainerRO.PackedData<>(entries, Optional.empty(), 0);
        }
        if (outBits != bits) {
            if (outBits < 1 || outBits > 8 || entries.size() > (1 << outBits)) {
                return recordPackFallback();
            }
            int outValuesPerLong = 64 / outBits;
            int outWords = (entryCount + outValuesPerLong - 1) / outValuesPerLong;
            long[] out = new long[outWords];
            remapCrossWidth(raw, out, oldToNew, bits, mask, valuesPerLong, outBits, outValuesPerLong, lastWordIdx, tailCount);
            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.packRemapHits.increment();
            }
            return new PalettedContainerRO.PackedData<>(entries, Optional.of(Arrays.stream(out)), outBits);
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

    private static void remapCrossWidth(
        long[] raw,
        long[] out,
        int[] oldToNew,
        int inBits,
        int inMask,
        int inValuesPerLong,
        int outBits,
        int outValuesPerLong,
        int lastWordIdx,
        int tailCount
    ) {
        int outWordIdx = 0;
        int outLane = 0;
        int outShift = 0;
        long outWord = 0L;
        for (int w = 0; w <= lastWordIdx; w++) {
            long cur = raw[w];
            int count = (w == lastWordIdx) ? tailCount : inValuesPerLong;
            for (int lane = 0; lane < count; lane++) {
                int newId = oldToNew[(int) cur & inMask];
                cur >>>= inBits;
                outWord |= ((long) newId) << outShift;
                outLane++;
                if (outLane == outValuesPerLong) {
                    out[outWordIdx++] = outWord;
                    outWord = 0L;
                    outLane = 0;
                    outShift = 0;
                } else {
                    outShift += outBits;
                }
            }
        }
        if (outLane > 0) {
            out[outWordIdx] = outWord;
        }
    }

    /** Bitmask with bit 0 set in every {@code bits}-wide lane of a 64-bit word (for {@code bits} in 1..8). */
    private static final long[] PACK_LANE_ONES = buildPackLaneOnes();

    private static long[] buildPackLaneOnes() {
        long[] out = new long[9];
        for (int bits = 1; bits <= 8; bits++) {
            int vpl = 64 / bits;
            long m = 0L;
            for (int lane = 0; lane < vpl; lane++) {
                m |= 1L << (lane * bits);
            }
            out[bits] = m;
        }
        return out;
    }

    /**
     * Branchless SWAR check verifying every active {@code bits}-wide lane in
     * {@code raw[startWord..lastWordIdx]} is strictly less than {@code palSize}
     * ({@code 1 <= bits <= 8}, {@code 1 <= palSize < (1 << bits)}). Ignores unused upper padding
     * bits in full words and unused trailing lanes in {@code raw[lastWordIdx]}.
     */
    static boolean allRemainingLanesBelow(
        long[] raw,
        int startWord,
        int lastWordIdx,
        int tailCount,
        int bits,
        int valuesPerLong,
        int palSize
    ) {
        long ones = PACK_LANE_ONES[bits];
        int half = 1 << (bits - 1);
        long hiMask = ones << (bits - 1);
        long loMask = ones * (half - 1);
        int fullEnd = (tailCount == valuesPerLong) ? (lastWordIdx + 1) : lastWordIdx;
        long bad = 0L;
        if (palSize <= half) {
            long add = ones * (half - palSize);
            for (int w = startWord; w < fullEnd; w++) {
                long word = raw[w];
                bad |= (((word & loMask) + add) | word) & hiMask;
            }
            if (tailCount < valuesPerLong && startWord <= lastWordIdx) {
                long tail = raw[lastWordIdx] & ((1L << (tailCount * bits)) - 1L);
                bad |= (((tail & loMask) + add) | tail) & hiMask;
            }
        } else {
            long add = ones * ((half << 1) - palSize);
            for (int w = startWord; w < fullEnd; w++) {
                long word = raw[w];
                bad |= ((word & loMask) + add) & word & hiMask;
            }
            if (tailCount < valuesPerLong && startWord <= lastWordIdx) {
                long tail = raw[lastWordIdx] & ((1L << (tailCount * bits)) - 1L);
                bad |= ((tail & loMask) + add) & tail & hiMask;
            }
        }
        return bad == 0L;
    }

    private static <T> PalettedContainerRO.PackedData<T> recordPackFallback() {
        if (WorldgenAccelState.STATS) {
            WorldgenAccelState.packFallbacks.increment();
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // 3. Flat default-metric climate search. Only the owning tree retains the index.

    public static Object tryFindClimate(Object index, Climate.TargetPoint target) {
        if (!WorldgenAccelState.isClimateRTreeEnabled() || !(index instanceof RTreeBridge tree)
            || target == null) {
            return climateFallback();
        }
        long t = target.temperature(), h = target.humidity(), c = target.continentalness();
        long e = target.erosion(), d = target.depth(), w = target.weirdness();
        if (!safeAll(t, h, c, e, d, w)) {
            return climateFallback();
        }
        Object compiled = tree.marrow$getFlat();
        if (compiled == null) {
            compiled = compile(tree);
        }
        if (!(compiled instanceof FlatRTree flat) || !flat.overflowSafe) {
            return climateFallback();
        }
        ThreadLocal<Object> last = tree.marrow$lastResult();
        Object previous = last.get();
        int hint = previous instanceof RTreeLeafBridge leaf ? leaf.marrow$getLeafIdx() : -1;
        if (previous != null && (hint < 0 || hint >= flat.leafNodes.length || flat.leafNodes[hint] != previous)) {
            return climateFallback();
        }
        if (WorldgenAccelState.STATS) {
            WorldgenAccelState.climateFlatSearches.increment();
        }
        int best = flat.search(t, h, c, e, d, w, hint);
        if (best != hint) {
            last.set(flat.leafNodes[best]);
        }
        return flat.leafValues[best];
    }

    private static Object compile(RTreeBridge tree) {
        synchronized (tree) {
            Object compiled = tree.marrow$getFlat();
            if (compiled == null) {
                Object root = tree.marrow$root();
                Counts counts = new Counts();
                compiled = counts.visit(root) ? new FlatRTree(root, counts) : CLIMATE_MISS;
                tree.marrow$setFlat(compiled);
            }
            return compiled;
        }
    }

    private static Object climateFallback() {
        if (WorldgenAccelState.STATS) {
            WorldgenAccelState.climateFallbacks.increment();
        }
        return CLIMATE_MISS;
    }

    // Even seven squared differences of 2,000,001 fit comfortably in a signed long.
    private static final long SAFE_LIMIT = 1_000_000L;

    private static boolean safe(long v) {
        return ((v + SAFE_LIMIT) | (SAFE_LIMIT - v)) >= 0L;
    }

    private static boolean safeAll(long t, long h, long c, long e, long d, long w) {
        long bad = (t + SAFE_LIMIT) | (SAFE_LIMIT - t)
            | (h + SAFE_LIMIT) | (SAFE_LIMIT - h)
            | (c + SAFE_LIMIT) | (SAFE_LIMIT - c)
            | (e + SAFE_LIMIT) | (SAFE_LIMIT - e)
            | (d + SAFE_LIMIT) | (SAFE_LIMIT - d)
            | (w + SAFE_LIMIT) | (SAFE_LIMIT - w);
        return bad >= 0L;
    }

    private static final class Counts {
        int nodes;
        int leaves;

        boolean visit(Object node) {
            if (!(node instanceof RTreeNodeBridge bridge)
                || !(bridge.marrow$parameterSpace() instanceof Climate.Parameter[] space)
                || space.length != 7 || ++nodes > Integer.MAX_VALUE / 13) {
                return false;
            }
            if (node instanceof RTreeLeafBridge) {
                leaves++;
                return true;
            }
            if (!(node instanceof RTreeSubTreeBridge branch)) {
                return false;
            }
            Object[] children = branch.marrow$children();
            for (Object child : children) {
                if (!visit(child)) {
                    return false;
                }
            }
            return children.length != 0;
        }
    }

    private static final class FlatRTree {
        final long[] bounds;
        final int[] childStart;
        final int[] childEnd;
        final Object[] leafValues;
        final Object[] leafNodes;
        final int[] leafNodeIds;
        final long minLeafOffsetSq;
        boolean overflowSafe = true;

        FlatRTree(Object root, Counts counts) {
            bounds = new long[counts.nodes * 13];
            childStart = new int[counts.nodes];
            childEnd = new int[counts.nodes];
            leafValues = new Object[counts.leaves];
            leafNodes = new Object[counts.leaves];
            leafNodeIds = new int[counts.leaves];
            long[] minOff = { Long.MAX_VALUE };
            Counts alloc = new Counts();
            alloc.nodes = 1; // node 0 is root
            // Contiguous-child layout: siblings of every SubTree live at [childStart[id]..childEnd[id]).
            populateNode(0, root, alloc, minOff);
            minLeafOffsetSq = minOff[0];
        }

        private void populateNode(int id, Object node, Counts alloc, long[] minOff) {
            int base = id * 13;
            Climate.Parameter[] space = (Climate.Parameter[]) ((RTreeNodeBridge) node).marrow$parameterSpace();
            for (int i = 0; i < 7; i++) {
                Climate.Parameter p = space[i];
                overflowSafe &= safe(p.min()) && safe(p.max());
                if (i < 6) {
                    bounds[base + i * 2] = p.min();
                    bounds[base + i * 2 + 1] = p.max();
                }
            }
            long offset = space[6].distance(0L);
            long offsetSq = offset * offset;
            bounds[base + 12] = offsetSq;
            if (node instanceof RTreeLeafBridge leaf) {
                int idx = alloc.leaves++;
                childStart[id] = ~idx;
                childEnd[id] = -1;
                leafNodes[idx] = leaf;
                leafValues[idx] = leaf.marrow$value();
                leafNodeIds[idx] = id;
                leaf.marrow$setLeafIdx(idx);
                if (offsetSq < minOff[0]) {
                    minOff[0] = offsetSq;
                }
            } else {
                Object[] children = ((RTreeSubTreeBridge) node).marrow$children();
                int start = alloc.nodes;
                int end = start + children.length;
                alloc.nodes = end;
                childStart[id] = start;
                childEnd[id] = end;
                for (int c = 0; c < children.length; c++) {
                    populateNode(start + c, children[c], alloc, minOff);
                }
            }
        }

        // Under SAFE_LIMIT (1,000,000), 7 * (2,000,001)^2 = 28,000,028,000,007 < 2^45, so any
        // valid squared distance fits in 45 bits and packs with an 18-bit leaf index (<= 262,143)
        // in one non-negative signed long without allocating or touching a ThreadLocal.
        private static final int PACKED_LEAF_BITS = 18;
        private static final int PACKED_LEAF_MASK = (1 << PACKED_LEAF_BITS) - 1;
        private static final long PACKED_DIST_MAX = (1L << 45) - 1L;

        int search(long t, long h, long c, long e, long d, long w, int hint) {
            long best = hint < 0 ? Long.MAX_VALUE : distanceFull(leafNodeIds[hint], t, h, c, e, d, w);
            // No leaf can strictly beat the global minimum leaf offset squared (1L for vanilla singleton offsets).
            if (best <= minLeafOffsetSq) {
                if (WorldgenAccelState.STATS) {
                    WorldgenAccelState.climateMinDistHits.increment();
                }
                return hint;
            }
            if (childStart[0] < 0) {
                return ~childStart[0];
            }
            if (leafNodes.length <= PACKED_LEAF_MASK) {
                long initBest = hint < 0 ? PACKED_DIST_MAX : best;
                return (int) (walkPacked(0, hint, initBest, t, h, c, e, d, w) & PACKED_LEAF_MASK);
            }
            long[] bestOut = { best };
            return walkLarge(0, hint, bestOut, t, h, c, e, d, w);
        }

        private long walkPacked(int id, int winner, long best, long t, long h, long c, long e, long d, long w) {
            long[] b = this.bounds;
            int[] cs = this.childStart;
            int end = this.childEnd[id];
            for (int i = cs[id]; i < end; i++) {
                int off = i * 13;
                long dist = b[off + 12];
                if (dist >= best) continue;
                dist += square(b, off, t);
                dist += square(b, off + 2, h);
                if (dist >= best) continue;
                dist += square(b, off + 4, c);
                dist += square(b, off + 6, e);
                if (dist >= best) continue;
                dist += square(b, off + 8, d);
                dist += square(b, off + 10, w);
                if (dist >= best) continue;
                int start = cs[i];
                if (start < 0) {
                    winner = ~start;
                    best = dist;
                } else {
                    // Recursion only replaces the incumbent on strict improvement and returns both.
                    long packed = walkPacked(i, winner, best, t, h, c, e, d, w);
                    best = packed >>> PACKED_LEAF_BITS;
                    winner = (int) (packed & PACKED_LEAF_MASK);
                }
                if (best <= minLeafOffsetSq) {
                    break;
                }
            }
            return (best << PACKED_LEAF_BITS) | (winner & PACKED_LEAF_MASK);
        }

        private int walkLarge(int id, int winner, long[] bestOut, long t, long h, long c, long e, long d, long w) {
            long[] b = this.bounds;
            int[] cs = this.childStart;
            int end = this.childEnd[id];
            long best = bestOut[0];
            for (int i = cs[id]; i < end; i++) {
                int off = i * 13;
                long dist = b[off + 12];
                if (dist >= best) continue;
                dist += square(b, off, t);
                dist += square(b, off + 2, h);
                if (dist >= best) continue;
                dist += square(b, off + 4, c);
                dist += square(b, off + 6, e);
                if (dist >= best) continue;
                dist += square(b, off + 8, d);
                dist += square(b, off + 10, w);
                if (dist >= best) continue;
                int start = cs[i];
                if (start < 0) {
                    winner = ~start;
                    best = dist;
                    bestOut[0] = dist;
                } else {
                    winner = walkLarge(i, winner, bestOut, t, h, c, e, d, w);
                    best = bestOut[0];
                }
                if (best <= minLeafOffsetSq) {
                    break;
                }
            }
            return winner;
        }

        private long distanceFull(int id, long t, long h, long c, long e, long d, long w) {
            long[] b = this.bounds;
            int i = id * 13;
            return square(b, i, t) + square(b, i + 2, h) + square(b, i + 4, c) + square(b, i + 6, e)
                + square(b, i + 8, d) + square(b, i + 10, w) + b[i + 12];
        }

        private static long square(long[] b, int i, long v) {
            // MC 26.4.1 uses an exclusive upper bound.
            long above = v - b[i + 1] + 1L;
            long delta = above > 0L ? above : Math.max(b[i] - v, 0L);
            return delta * delta;
        }
    }

    // -------------------------------------------------------------------------
    // 4. Section-outer Heightmap.primeHeightmaps fast path
    // -------------------------------------------------------------------------

    /**
     * Exact-parity section-outer replacement for {@code Heightmap.primeHeightmaps(ChunkAccess, Set)}.
     *
     * <p>Skips empty and uniform transparent sections in O(1), evaluates each unique palette entry's
     * opaque bitmask at most once per section, tracks remaining heightmaps per column in an
     * {@code int} bitmask, and scans 4-bit {@code SimpleBitStorage} rows directly from packed
     * {@code long} words. Falls back to vanilla for non-standard chunks or unsupported layouts.
     *
     * @return {@code true} when priming completed; {@code false} to run vanilla
     */
    @SuppressWarnings("unchecked")
    public static boolean tryPrimeHeightmaps(ChunkAccess chunk, Set<Heightmap.Types> types) {
        if (!WorldgenAccelState.isHeightmapPrimeEnabled() || chunk == null || types == null) {
            return false;
        }
        if (types.isEmpty()) {
            return true;
        }
        int n = types.size();
        if (n > 31) {
            return false;
        }
        Class<?> chunkCls = chunk.getClass();
        if (chunkCls != ProtoChunk.class && chunkCls != LevelChunk.class) {
            return false;
        }
        LevelChunkSection[] sections = chunk.getSections();
        int minY = chunk.getMinY();
        int minSecY = chunk.getMinSectionY();
        if (sections == null || (minSecY << 4) != minY || sections.length != chunk.getSectionsCount()) {
            return false;
        }
        HeightmapBridge[] bridges = new HeightmapBridge[n];
        Predicate<BlockState>[] preds = (Predicate<BlockState>[]) new Predicate<?>[n];
        int hi = 0;
        for (Heightmap.Types t : types) {
            Heightmap hm = chunk.getOrCreateHeightmapUnprimed(t);
            if (!(hm instanceof HeightmapBridge bridge)) {
                return false;
            }
            Object rawPred = bridge.marrow$isOpaque();
            if (!(rawPred instanceof Predicate<?>)) {
                return false;
            }
            bridges[hi] = bridge;
            preds[hi] = (Predicate<BlockState>) rawPred;
            hi++;
        }
        int topSecIdx = chunk.getHighestFilledSectionIndex();
        if (topSecIdx < 0) {
            if (WorldgenAccelState.STATS) {
                WorldgenAccelState.heightmapPrimeCalls.increment();
            }
            return true;
        }
        if (topSecIdx >= sections.length) {
            return false;
        }
        primeHeightmapsSections(sections, minSecY, topSecIdx, bridges, preds, n);
        return true;
    }

    /**
     * Package-private core of {@link #tryPrimeHeightmaps} so unit tests can verify exact parity
     * across synthetic {@code ZeroBitStorage}, 4-bit, multi-bit, and fallback sections.
     */
    @SuppressWarnings("unchecked")
    static void primeHeightmapsSections(
        LevelChunkSection[] sections,
        int minSecY,
        int topSecIdx,
        HeightmapBridge[] bridges,
        Predicate<BlockState>[] preds,
        int n
    ) {
        primeHeightmapsSections(sections, minSecY, topSecIdx, bridges, preds, n, null, null);
    }

    /**
     * Package-private test hook allowing unit tests to supply explicit {@code (palette, storage)}
     * pairs when {@code PalettedContainer} is not bytecode-woven with {@link PackBridge}.
     */
    @SuppressWarnings("unchecked")
    static void primeHeightmapsSections(
        LevelChunkSection[] sections,
        int minSecY,
        int topSecIdx,
        HeightmapBridge[] bridges,
        Predicate<BlockState>[] preds,
        int n,
        Palette<BlockState>[] testPalettes,
        BitStorage[] testStorages
    ) {
        if (WorldgenAccelState.STATS) {
            WorldgenAccelState.heightmapPrimeCalls.increment();
        }
        HeightmapScratch scratch = HEIGHTMAP_SCRATCH.get();
        int[] colRem = scratch.colRem;
        short[] rowActive = scratch.rowActive;
        int[] palMask = scratch.palMask;
        Object[] pair = PACK_PAIR_SCRATCH.get();

        int allMask = (1 << n) - 1;
        Arrays.fill(colRem, allMask);
        Arrays.fill(rowActive, (short) 0xFFFF);
        int activeCols = 256;

        for (int secIdx = topSecIdx; secIdx >= 0 && activeCols > 0; secIdx--) {
            LevelChunkSection sec = sections[secIdx];
            if (sec == null || sec.hasOnlyAir()) {
                if (WorldgenAccelState.STATS) {
                    WorldgenAccelState.heightmapSectionsSkipped.increment();
                }
                continue;
            }
            int secBaseY = (minSecY + secIdx) << 4;
            PalettedContainer<BlockState> states = sec.getStates();
            Palette<BlockState> palette = testPalettes != null ? testPalettes[secIdx] : null;
            BitStorage storage = testStorages != null ? testStorages[secIdx] : null;
            if (palette == null && storage == null && states instanceof PackBridge pb) {
                try {
                    pb.marrow$readPackData(pair);
                    palette = (Palette<BlockState>) pair[0];
                    storage = (BitStorage) pair[1];
                } finally {
                    pair[0] = null;
                    pair[1] = null;
                }
            }

            if (storage instanceof ZeroBitStorage && palette != null) {
                BlockState v0 = palette.valueFor(0);
                int m = opaqueMask(v0, preds, n);
                if (m == 0) {
                    if (WorldgenAccelState.STATS) {
                        WorldgenAccelState.heightmapSectionsSkipped.increment();
                    }
                    continue;
                }
                if (WorldgenAccelState.STATS) {
                    WorldgenAccelState.heightmapFastSections.increment();
                }
                int yTop = secBaseY + 16;
                for (int z = 0; z < 16; z++) {
                    int rb = rowActive[z] & 0xFFFF;
                    if (rb == 0) continue;
                    int zBase = z << 4;
                    int nextRb = rb;
                    while (rb != 0) {
                        int x = Integer.numberOfTrailingZeros(rb);
                        rb &= rb - 1;
                        int xz = zBase | x;
                        int rem = colRem[xz];
                        int hit = rem & m;
                        if (hit != 0) {
                            applyHeightHits(bridges, x, z, yTop, hit);
                            rem &= ~hit;
                            colRem[xz] = rem;
                            if (rem == 0) {
                                nextRb &= ~(1 << x);
                                activeCols--;
                            }
                        }
                    }
                    rowActive[z] = (short) nextRb;
                }
                continue;
            }

            if (storage instanceof SimpleBitStorage sbs
                && sbs.getSize() == 4096
                && palette != null
                && (palette.getClass() == LinearPalette.class || palette.getClass() == HashMapPalette.class)) {
                int palSize = palette.getSize();
                if (palSize > 0 && palSize <= MAX_COMPACT_PALETTE) {
                    int bits = sbs.getBits();
                    long[] raw = sbs.getRaw();
                    boolean precomputed = palSize <= LINEAR_PALETTE_LIMIT;
                    if (precomputed) {
                        int union = 0;
                        for (int id = 0; id < palSize; id++) {
                            int pm = opaqueMask(palette.valueFor(id), preds, n);
                            palMask[id] = pm;
                            union |= pm;
                        }
                        if (union == 0) {
                            if (WorldgenAccelState.STATS) {
                                WorldgenAccelState.heightmapSectionsSkipped.increment();
                            }
                            continue;
                        }
                    } else {
                        Arrays.fill(palMask, 0, palSize, -1);
                    }

                    if (WorldgenAccelState.STATS) {
                        WorldgenAccelState.heightmapFastSections.increment();
                    }

                    if (bits == 4 && precomputed && raw != null && raw.length == 256) {
                        activeCols = scanPacked4BitHeightmapSection(
                            raw, palMask, palSize, secBaseY, colRem, rowActive, activeCols, bridges);
                    } else {
                        for (int ly = 15; ly >= 0 && activeCols > 0; ly--) {
                            int y1 = secBaseY + ly + 1;
                            int yBase = ly << 8;
                            for (int z = 0; z < 16; z++) {
                                int rb = rowActive[z] & 0xFFFF;
                                if (rb == 0) continue;
                                int zBase = z << 4;
                                int yzBase = yBase | zBase;
                                int nextRb = rb;
                                while (rb != 0) {
                                    int x = Integer.numberOfTrailingZeros(rb);
                                    rb &= rb - 1;
                                    int id = sbs.get(yzBase | x);
                                    if (id < 0 || id >= palSize) continue;
                                    int pm = palMask[id];
                                    if (pm < 0) {
                                        pm = opaqueMask(palette.valueFor(id), preds, n);
                                        palMask[id] = pm;
                                    }
                                    if (pm == 0) continue;
                                    int xz = zBase | x;
                                    int rem = colRem[xz];
                                    int hit = rem & pm;
                                    if (hit != 0) {
                                        applyHeightHits(bridges, x, z, y1, hit);
                                        rem &= ~hit;
                                        colRem[xz] = rem;
                                        if (rem == 0) {
                                            nextRb &= ~(1 << x);
                                            activeCols--;
                                        }
                                    }
                                }
                                rowActive[z] = (short) nextRb;
                            }
                        }
                    }
                    continue;
                }
            }

            // General fallback for GlobalPalette, unbridged containers, or >256-entry palettes.
            for (int ly = 15; ly >= 0 && activeCols > 0; ly--) {
                int y1 = secBaseY + ly + 1;
                for (int z = 0; z < 16; z++) {
                    int rb = rowActive[z] & 0xFFFF;
                    if (rb == 0) continue;
                    int zBase = z << 4;
                    int nextRb = rb;
                    while (rb != 0) {
                        int x = Integer.numberOfTrailingZeros(rb);
                        rb &= rb - 1;
                        BlockState st = sec.getBlockState(x, ly, z);
                        if (st == null || st.is(Blocks.AIR)) continue;
                        int xz = zBase | x;
                        int rem = colRem[xz];
                        int hit = 0;
                        int bitsToTest = rem;
                        while (bitsToTest != 0) {
                            int bi = Integer.numberOfTrailingZeros(bitsToTest);
                            bitsToTest &= bitsToTest - 1;
                            if (preds[bi].test(st)) {
                                hit |= (1 << bi);
                            }
                        }
                        if (hit != 0) {
                            applyHeightHits(bridges, x, z, y1, hit);
                            rem &= ~hit;
                            colRem[xz] = rem;
                            if (rem == 0) {
                                nextRb &= ~(1 << x);
                                activeCols--;
                            }
                        }
                    }
                    rowActive[z] = (short) nextRb;
                }
            }
        }
    }

    private static int opaqueMask(BlockState state, Predicate<BlockState>[] preds, int n) {
        if (state == null || state.is(Blocks.AIR)) {
            return 0;
        }
        int m = 0;
        for (int i = 0; i < n; i++) {
            if (preds[i].test(state)) {
                m |= (1 << i);
            }
        }
        return m;
    }

    /**
     * Scans one 4-bit precomputed section ({@code raw.length == 256}, 16 nibbles per X-row)
     * top-down per Z slice. Because {@code colRem} only loses bits and every row in {@code raw}
     * shares the same {@code palMask}, any row whose 64-bit word matches the last processed row
     * above it in the same section and Z slice cannot satisfy a new predicate bit and is skipped.
     */
    static int scanPacked4BitHeightmapSection(
        long[] raw,
        int[] palMask,
        int palSize,
        int secBaseY,
        int[] colRem,
        short[] rowActive,
        int activeCols,
        HeightmapBridge[] bridges
    ) {
        boolean skipZero = palMask[0] == 0;
        for (int z = 0; z < 16 && activeCols > 0; z++) {
            int active = rowActive[z] & 0xFFFF;
            if (active == 0) continue;
            int zBase = z << 4;
            long prevWord = 0L;
            for (int ly = 15; ly >= 0; ly--) {
                long word = raw[(ly << 4) | z];
                if (word == 0L && skipZero) continue;
                if (ly < 15 && word == prevWord) continue;
                prevWord = word;
                int y1 = secBaseY + ly + 1;
                int rb = active;
                while (rb != 0) {
                    int x = Integer.numberOfTrailingZeros(rb);
                    rb &= rb - 1;
                    int id = (int) (word >>> (x << 2)) & 0xF;
                    if (id >= palSize) continue;
                    int pm = palMask[id];
                    if (pm == 0) continue;
                    int xz = zBase | x;
                    int rem = colRem[xz];
                    int hit = rem & pm;
                    if (hit != 0) {
                        applyHeightHits(bridges, x, z, y1, hit);
                        rem &= ~hit;
                        colRem[xz] = rem;
                        if (rem == 0) {
                            active &= ~(1 << x);
                            activeCols--;
                        }
                    }
                }
                if (active == 0) break;
            }
            rowActive[z] = (short) active;
        }
        return activeCols;
    }

    private static void applyHeightHits(HeightmapBridge[] bridges, int x, int z, int y1, int hitMask) {
        int m = hitMask;
        while (m != 0) {
            int bi = Integer.numberOfTrailingZeros(m);
            m &= m - 1;
            bridges[bi].marrow$setHeight(x, z, y1);
        }
    }
}
