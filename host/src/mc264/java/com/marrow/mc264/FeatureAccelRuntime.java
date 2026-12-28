package com.marrow.mc264;

import com.marrow.hostcore.Mc264FeatureAccelHooks.FeaturePaletteBridge;
import com.marrow.hostcore.Mc264FeatureAccelHooks.FeaturePaletteDataBridge;
import com.marrow.hostcore.Mc264FeatureAccelHooks.RegionCacheBridge;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.BitStorage;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.feature.BlockReplacement;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/**
 * Runtime support for {@link com.marrow.hostcore.Mc264FeatureAccelHooks}: region-owned 3x3 read
 * cache, weak decoration setup caches, and worker-local {@link OreFeature} rasterization scratch.
 */
public final class FeatureAccelRuntime {
    private static final Map<Registry<Structure>, Map<Integer, List<Structure>>> STRUCTURE_GROUPS =
        new WeakHashMap<>();
    private static final Map<net.minecraft.world.level.chunk.ChunkGenerator, List<StepCache>> FEATURE_INDICES =
        new WeakHashMap<>();


    private FeatureAccelRuntime() {}

    /** Clears all cached decoration maps on server stop or adapter uninstall. */
    public static synchronized void clearCaches() {
        STRUCTURE_GROUPS.clear();
        synchronized (FEATURE_INDICES) {
            FEATURE_INDICES.clear();
        }
    }

    private static final class RegionCache {
        final ChunkAccess[] chunks = new ChunkAccess[9];
        final long[] keys = new long[4];
        final LevelChunkSection[] secs = new LevelChunkSection[4];
        final int minY;
        final int maxY;
        final int minSecY;
        final int secCount;
        final int centerX;
        final int centerZ;
        int lastSecX = Integer.MIN_VALUE;
        int lastSecY;
        int lastSecZ;
        int biomeValidated;
        LevelChunkSection lastSec;

        RegionCache(WorldGenRegion region) {
            this.minY = region.getMinY();
            this.maxY = region.getMaxY();
            this.minSecY = region.getMinSectionY();
            this.secCount = region.getSectionsCount();
            this.centerX = region.getCenter().x();
            this.centerZ = region.getCenter().z();
        }

        int chunkIndex(int blockX, int blockZ) {
            int dx = (blockX >> 4) - centerX + 1;
            int dz = (blockZ >> 4) - centerZ + 1;
            return (dx < 0 || dx > 2 || dz < 0 || dz > 2) ? -1 : (dx * 3 + dz);
        }

        LevelChunkSection section(int idx, int blockY) {
            int sy = blockY >> 4;
            int rel = sy - minSecY;
            long key = (long) idx * secCount + rel;
            int slot = (int) (key ^ (key >>> 2)) & 3;
            if (secs[slot] == null || keys[slot] != key) {
                secs[slot] = chunks[idx].getSection(rel);
                keys[slot] = key;
            }
            lastSecX = centerX + idx / 3 - 1;
            lastSecY = sy;
            lastSecZ = centerZ + idx % 3 - 1;
            lastSec = secs[slot];
            return lastSec;
        }

        LevelChunkSection read(WorldGenRegion region, int x, int y, int z) {
            if (y < minY || y > maxY) {
                return null;
            }
            if ((x >> 4) == lastSecX && (y >> 4) == lastSecY && (z >> 4) == lastSecZ) {
                return lastSec;
            }
            int idx = chunkIndex(x, z);
            if (idx < 0) {
                return null;
            }
            if (chunks[idx] == null) {
                chunks[idx] = region.getChunk(x >> 4, z >> 4);
                if (chunks[idx] == null) {
                    return null;
                }
            }
            return section(idx, y);
        }
    }

    private static RegionCache cacheFor(Object target) {
        if (!FeatureAccelState.isRegionCacheEnabled() || !(target instanceof RegionCacheBridge bridge)) {
            return null;
        }
        RegionCache cache = (RegionCache) bridge.marrow$getRegionCache();
        if (cache == null && bridge.marrow$writeRadius() == 1) {
            cache = new RegionCache((WorldGenRegion) target);
            bridge.marrow$setRegionCache(cache);
        }
        if (cache != null && FeatureAccelState.STATS) {
            FeatureAccelState.regionLookups.increment();
        }
        return cache;
    }

    /** Fast-path {@code WorldGenRegion.getBlockState}; returns {@code null} to fall back to vanilla. */
    public static BlockState getBlockState(Object target, BlockPos pos) {
        RegionCache cache = cacheFor(target);
        if (cache == null || pos == null) {
            return null;
        }
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        LevelChunkSection sec = cache.read((WorldGenRegion) target, x, y, z);
        if (sec == null) {
            return null;
        }
        return sec.hasOnlyAir() ? Blocks.AIR.defaultBlockState() : sec.getBlockState(x & 15, y & 15, z & 15);
    }

    /** Fast-path {@code WorldGenRegion.getFluidState}; returns {@code null} to fall back to vanilla. */
    public static FluidState getFluidState(Object target, BlockPos pos) {
        RegionCache cache = cacheFor(target);
        if (cache == null || pos == null) {
            return null;
        }
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        LevelChunkSection sec = cache.read((WorldGenRegion) target, x, y, z);
        if (sec == null) {
            return null;
        }
        return sec.hasOnlyAir() ? Fluids.EMPTY.defaultFluidState() : sec.getFluidState(x & 15, y & 15, z & 15);
    }

    /** Fast-path {@code LevelReader.getBiome(int, int, int)}; returns {@code null} to fall back to vanilla. */
    public static Holder<Biome> getBiome(Object target, int x, int y, int z) {
        RegionCache cache = cacheFor(target);
        if (cache == null) {
            return null;
        }
        int idx = cache.chunkIndex(x, z);
        if (idx < 0) {
            return null;
        }
        if ((cache.biomeValidated & (1 << idx)) == 0) {
            ChunkAccess chunk = ((WorldGenRegion) target).getChunk(x >> 4, z >> 4, ChunkStatus.BIOMES, false);
            if (chunk == null) {
                return null;
            }
            cache.chunks[idx] = chunk;
            cache.biomeValidated |= 1 << idx;
        }
        ChunkAccess chunk = cache.chunks[idx];
        if (chunk == null || !chunk.getHighestGeneratedStatus().isOrAfter(ChunkStatus.BIOMES)) {
            return null;
        }
        int cy = Math.clamp(y, cache.minY, cache.maxY);
        return cache.section(idx, cy).getBiome(x & 15, cy & 15, z & 15);
    }

    /** Returns an unmodifiable map grouping {@code reg}'s structures by {@code step().ordinal()}. */
    public static synchronized Map<Integer, List<Structure>> structures(Registry<Structure> reg) {
        Map<Integer, List<Structure>> cached = STRUCTURE_GROUPS.get(reg);
        if (cached != null) {
            return cached;
        }
        Map<Integer, List<Structure>> built = new HashMap<>();
        for (Structure structure : reg) {
            built.computeIfAbsent(structure.step().ordinal(), k -> new ArrayList<>()).add(structure);
        }
        Map<Integer, List<Structure>> frozen = new HashMap<>(built.size() * 2);
        for (Map.Entry<Integer, List<Structure>> e : built.entrySet()) {
            frozen.put(e.getKey(), List.copyOf(e.getValue()));
        }
        Map<Integer, List<Structure>> result = Collections.unmodifiableMap(frozen);
        STRUCTURE_GROUPS.put(reg, result);
        return result;
    }

    private static final class StepCache extends WeakReference<FeatureSorter.StepFeatureData> {
        final Map<HolderSet<PlacedFeature>, int[]> sets = new WeakHashMap<>();

        StepCache(FeatureSorter.StepFeatureData step) {
            super(step);
        }
    }

    private static StepCache findStep(
        net.minecraft.world.level.chunk.ChunkGenerator generator,
        FeatureSorter.StepFeatureData step
    ) {
        List<StepCache> steps = FEATURE_INDICES.computeIfAbsent(generator, k -> new ArrayList<>());
        for (int i = steps.size() - 1; i >= 0; i--) {
            StepCache entry = steps.get(i);
            if (entry.refersTo(step)) {
                return entry;
            }
            if (entry.refersTo(null)) {
                steps.remove(i);
            }
        }
        StepCache entry = new StepCache(step);
        steps.add(entry);
        return entry;
    }

    /**
     * Merges {@code set}'s step-feature indices into {@code out}. Only immutable
     * {@link HolderSet.Direct} sets are cached so rebound {@code HolderSet.Named} tags never go stale.
     */
    public static void merge(
        HolderSet<PlacedFeature> set,
        IntSet out,
        FeatureSorter.StepFeatureData step,
        net.minecraft.world.level.chunk.ChunkGenerator generator
    ) {
        if (FeatureAccelState.STATS) {
            FeatureAccelState.merges.increment();
        }
        if (!(set instanceof HolderSet.Direct<?>)) {
            for (Holder<PlacedFeature> h : set) {
                out.add(step.indexMapping().applyAsInt(h.value()));
            }
            return;
        }
        int[] ids;
        synchronized (FEATURE_INDICES) {
            Map<HolderSet<PlacedFeature>, int[]> cache = findStep(generator, step).sets;
            ids = cache.get(set);
            if (ids == null) {
                ids = new int[set.size()];
                int i = 0;
                for (Holder<PlacedFeature> h : set) {
                    ids[i++] = step.indexMapping().applyAsInt(h.value());
                }
                Arrays.sort(ids);
                cache.put(set, ids);
            }
        }
        for (int id : ids) {
            out.add(id);
        }
    }

    /** Worker-local scratch for {@link OreFeature#doPlace}; retains no world or section refs between veins. */
    public static final class Ore {
        private static final ThreadLocal<Ore> LOCAL = ThreadLocal.withInitial(Ore::new);
        // Matches Direction.values(): DOWN, UP, NORTH, SOUTH, WEST, EAST.
        private static final int[] DX = { 0, 0, 0, 0, -1, 1 };
        private static final int[] DY = { -1, 1, 0, 0, 0, 0 };
        private static final int[] DZ = { 0, 0, -1, 1, 0, 0 };

        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private final BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        private double[] spheres = new double[0];
        private int[] lo = new int[0];
        private int[] hi = new int[0];
        private WorldGenLevel level;
        private int used;
        private Slot[] slots = { new Slot(), new Slot(), new Slot(), new Slot() };

        private Ore() {}

        /** Returns {@code true} when {@code ore} is an exact {@link OreFeature} placing into a {@link WorldGenRegion}. */
        public static boolean eligible(Object ore, Object world) {
            return FeatureAccelState.isOreFastEnabled()
                && ore != null
                && ore.getClass() == OreFeature.class
                && world instanceof WorldGenRegion
                && LOCAL.get().level == null;
        }

        /** Exact-parity fast path for Minecraft {@code 26.4.1} {@code OreFeature.doPlace}. */
        public static boolean vein(
            OreFeature ore,
            WorldGenLevel world,
            RandomSource rng,
            double ax, double bx,
            double az, double bz,
            double ay, double by,
            int x0, int z0, int width
        ) {
            if (FeatureAccelState.STATS) {
                FeatureAccelState.veins.increment();
            }
            Ore scratch = LOCAL.get();
            scratch.level = world;
            try {
                return scratch.raster(ore, rng, ax, bx, az, bz, ay, by, x0, z0, width);
            } finally {
                scratch.releaseAll();
            }
        }

        private void releaseAll() {
            try {
                while (used > 0) {
                    Slot slot = slots[--used];
                    LevelChunkSection sec = slot.section;
                    slot.section = null;
                    slot.data = null;
                    slot.bits = null;
                    slot.size = 0;
                    slot.ready = false;
                    sec.release();
                }
            } finally {
                level = null;
                if (used > 0) {
                    releaseAll();
                }
            }
        }

        private boolean exposedOk(float chance, RandomSource rng, int x, int y, int z) {
            // !(chance > 0.0f) matches vanilla shouldSkipAirCheck (fcmpg; ifgt) including NaN.
            if (!(chance > 0.0f) || (chance < 1.0f && rng.nextFloat() >= chance)) {
                return true;
            }
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                Slot s = section(neighbor.set(nx, ny, nz));
                if (s == null || s.section.getBlockState(nx & 15, ny & 15, nz & 15).isAir()) {
                    return false;
                }
            }
            return true;
        }

        private boolean raster(
            OreFeature ore,
            RandomSource rng,
            double ax, double bx,
            double az, double bz,
            double ay, double by,
            int x0, int z0, int w
        ) {
            int n = ore.size();
            if (n <= 0 || w <= 0) {
                return false;
            }
            int area = w * w;
            if (spheres.length < 4 * n) {
                spheres = new double[4 * n];
            }
            if (lo.length < area) {
                lo = new int[area];
                hi = new int[area];
            }
            Arrays.fill(lo, 0, area, Integer.MAX_VALUE);
            Arrays.fill(hi, 0, area, Integer.MIN_VALUE);

            double[] v = spheres;
            double maxR = 0.0;
            for (int i = 0; i < n; i++) {
                float t = (float) i / (float) n;
                int k = 4 * i;
                v[k] = Mth.lerp((double) t, ax, bx);
                v[k + 1] = Mth.lerp((double) t, ay, by);
                v[k + 2] = Mth.lerp((double) t, az, bz);
                double scale = rng.nextDouble() * (double) n / 16.0;
                double radius = ((double) (Mth.sin((double) ((float) Math.PI * t)) + 1.0f) * scale + 1.0) / 2.0;
                v[k + 3] = radius;
                maxR = Math.max(maxR, radius);
            }

            // Matches 26.4.1 OreFeature.doPlace collinear step-distance culling.
            double step = Mth.length(bx - ax, by - ay, bz - az) / (double) n;
            for (int i = 0; i < n - 1; i++) {
                double r = v[4 * i + 3];
                if (r <= 0.0) {
                    continue;
                }
                for (int j = i + 1; j < n; j++) {
                    double other = v[4 * j + 3];
                    if (other <= 0.0) {
                        continue;
                    }
                    double dist = (double) (j - i) * step;
                    double diff = r - other;
                    if (diff * diff > dist * dist) {
                        if (diff > 0.0) {
                            v[4 * j + 3] = -1.0;
                        } else {
                            v[4 * i + 3] = -1.0;
                            break;
                        }
                    }
                    if (dist > maxR) {
                        break;
                    }
                }
            }

            int minY = level.getMinY();
            int maxY = level.getMaxY();
            int xMaxBound = x0 + w - 1;
            int zMaxBound = z0 + w - 1;
            int xmin = w;
            int xmax = -1;
            int zmin = w;
            int zmax = -1;
            for (int k = 0; k < 4 * n; k += 4) {
                double r = v[k + 3];
                if (r < 0.0) {
                    continue;
                }
                double rr = Mth.square(r);
                double x = v[k];
                double y = v[k + 1] - 0.5;
                double z = v[k + 2];
                int a = Math.max(Mth.floor(x - r), x0);
                int c = Math.max(Mth.floor(z - r), z0);
                int b = Math.clamp((long) Mth.floor(x + r), a, xMaxBound);
                int d = Math.clamp((long) Mth.floor(z + r), c, zMaxBound);
                xmin = Math.min(xmin, a - x0);
                xmax = Math.max(xmax, b - x0);
                zmin = Math.min(zmin, c - z0);
                zmax = Math.max(zmax, d - z0);
                for (int xx = a; xx <= b; xx++) {
                    double dx = (double) xx + 0.5 - x;
                    double left = rr - dx * dx;
                    if (left <= 0.0) {
                        continue;
                    }
                    int row = (xx - x0) * w - z0;
                    for (int zz = c; zz <= d; zz++) {
                        double dz = (double) zz + 0.5 - z;
                        double h2 = left - dz * dz;
                        if (h2 <= 0.0) {
                            continue;
                        }
                        double h = Math.sqrt(h2);
                        int l = Math.max(minY, Mth.floor(y - h) + 1);
                        int u = Math.min(maxY, Mth.ceil(y + h) - 1);
                        if (l > u) {
                            continue;
                        }
                        int idx = row + zz;
                        lo[idx] = Math.min(lo[idx], l);
                        hi[idx] = Math.max(hi[idx], u);
                    }
                }
            }
            return place(ore, rng, x0, z0, w, xmin, xmax, zmin, zmax);
        }

        private static int match(List<BlockReplacement> rules, BlockState state, BlockPos p, RandomSource rng) {
            for (int i = 0; i < rules.size(); i++) {
                if (rules.get(i).target().test(state, p, rng)) {
                    return i;
                }
            }
            return -1;
        }

        private Slot section(BlockPos p) {
            int j = level.getSectionIndex(p.getY());
            if (j < 0 || j >= level.getSectionsCount()) {
                return null;
            }
            long key = SectionPos.asLong(p);
            for (int i = 0; i < used; i++) {
                if (slots[i].key == key) {
                    return slots[i];
                }
            }
            if (used == slots.length) {
                int oldLen = slots.length;
                slots = Arrays.copyOf(slots, oldLen * 2);
                for (int i = oldLen; i < slots.length; i++) {
                    slots[i] = new Slot();
                }
            }
            LevelChunkSection sec = level.getChunk(p.getX() >> 4, p.getZ() >> 4).getSection(j);
            sec.acquire();
            Slot slot = slots[used++];
            slot.section = sec;
            slot.key = key;
            return slot;
        }

        private boolean place(
            OreFeature ore,
            RandomSource rng,
            int x0, int z0, int width,
            int xmin, int xmax, int zmin, int zmax
        ) {
            List<BlockReplacement> rules = ore.targetStates();
            boolean pure = rules.size() <= 128;
            for (int i = 0; pure && i < rules.size(); i++) {
                Class<?> cls = rules.get(i).target().getClass();
                pure = cls == TagMatchTest.class || cls == BlockMatchTest.class || cls == BlockStateMatchTest.class;
            }
            float discardChance = ore.discardChanceOnAirExposure();
            boolean changed = false;
            for (int a = xmin; a <= xmax; a++) {
                int x = x0 + a;
                int row = a * width;
                for (int b = zmin; b <= zmax; b++) {
                    int idx = row + b;
                    int l = lo[idx];
                    if (l == Integer.MAX_VALUE) {
                        continue;
                    }
                    int h = hi[idx];
                    int z = z0 + b;
                    boolean whole = level.ensureCanWrite(pos.set(x, l, z))
                        && (l == h || level.ensureCanWrite(pos.set(x, h, z)));
                    Slot slot = null;
                    int sy = Integer.MIN_VALUE;
                    for (int y = l; y <= h; y++) {
                        pos.setY(y);
                        if (!whole && !level.ensureCanWrite(pos)) {
                            continue;
                        }
                        int curSy = y >> 4;
                        if (sy != curSy) {
                            sy = curSy;
                            slot = section(pos);
                            if (slot != null && pure && !slot.ready) {
                                slot.sync(rules, pos, rng);
                            }
                        }
                        if (slot == null) {
                            continue;
                        }
                        int r;
                        int id = -1;
                        int blockIdx = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
                        if (pure && slot.data != null) {
                            if (!slot.any) {
                                if (whole) {
                                    y = Math.min(h, y | 15);
                                }
                                continue;
                            }
                            id = slot.size == 1 ? 0 : slot.bits.get(blockIdx);
                            r = slot.table[id];
                        } else {
                            r = match(rules, slot.section.getBlockState(x & 15, y & 15, z & 15), pos, rng);
                        }
                        if (r >= 0 && exposedOk(discardChance, rng, x, y, z)) {
                            if (id >= 0 && slot.direct[id] >= 0) {
                                slot.bits.set(blockIdx, slot.direct[id]);
                                changed = true;
                                continue;
                            }
                            slot.section.setBlockState(x & 15, y & 15, z & 15, rules.get(r).state(), false);
                            changed = true;
                            if (id >= 0 && slot.ids[r] < 0) {
                                slot.sync(rules, pos, rng);
                            }
                        }
                    }
                }
            }
            return changed;
        }

        private static final class Slot {
            long key;
            LevelChunkSection section;
            FeaturePaletteDataBridge data;
            BitStorage bits;
            int size;
            boolean any;
            boolean ready;
            final byte[] table = new byte[256];
            final int[] direct = new int[256];
            final int[] ids = new int[128];

            private static boolean sameCounters(BlockState a, BlockState b) {
                FluidState fa = a.getFluidState();
                FluidState fb = b.getFluidState();
                return a.isAir() == b.isAir()
                    && a.isRandomlyTicking() == b.isRandomlyTicking()
                    && fa.isEmpty() == fb.isEmpty()
                    && fa.isRandomlyTicking() == fb.isRandomlyTicking();
            }

            void sync(List<BlockReplacement> rules, BlockPos p, RandomSource rng) {
                ready = true;
                Object raw = section.getStates() instanceof FeaturePaletteBridge bridge
                    ? bridge.marrow$featureData()
                    : null;
                if (!(raw instanceof FeaturePaletteDataBridge d)
                    || !(d.marrow$featureStorage() instanceof BitStorage storage)
                    || !(d.marrow$featurePalette() instanceof Palette<?> palette)
                    || !(palette instanceof LinearPalette
                        || palette instanceof HashMapPalette
                        || palette instanceof SingleValuePalette)) {
                    data = null;
                    bits = null;
                    size = 0;
                    return;
                }
                int n = palette.getSize();
                if (n <= 0 || n > 256 || storage.getSize() != 4096) {
                    data = null;
                    bits = null;
                    size = 0;
                    return;
                }
                if (data == d && size == n) {
                    return;
                }
                data = d;
                bits = storage;
                size = n;
                any = false;
                Arrays.fill(ids, 0, rules.size(), -2);
                // ZeroBitStorage / SingleValuePalette must promote via setBlockState before direct writes.
                boolean canDirect = storage instanceof SimpleBitStorage
                    && (palette instanceof LinearPalette || palette instanceof HashMapPalette);
                for (int i = 0; i < n; i++) {
                    BlockState from = (BlockState) palette.valueFor(i);
                    int r = match(rules, from, p, rng);
                    table[i] = (byte) r;
                    direct[i] = -1;
                    if (r >= 0) {
                        any = true;
                        BlockState to = rules.get(r).state();
                        if (ids[r] == -2) {
                            ids[r] = -1;
                            for (int j = 0; j < n; j++) {
                                if (palette.valueFor(j) == to) {
                                    ids[r] = j;
                                    break;
                                }
                            }
                        }
                        if (canDirect && ids[r] >= 0 && sameCounters(from, to)) {
                            direct[i] = ids[r];
                        }
                    }
                }
            }
        }
    }
}
