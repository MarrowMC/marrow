package com.marrow.mc264;

import com.marrow.hostcore.Mc264FeatureAccelHooks;
import com.marrow.hostcore.PerfAccelConfig;
import com.mojang.serialization.Lifecycle;
import it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.BlockReplacement;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RandomBlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleTest;

/**
 * Verifies {@link FeatureAccelState} gating (always) and exact vanilla parity of transformed
 * {@code 26.4.1} classes in a fresh {@code -javaagent} JVM (when full bootstrap deps are present).
 */
public final class FeatureAccelParityTest {
    private static int checks;

    private FeatureAccelParityTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = FeatureAccelParityTest.class.getClassLoader();
        return cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null
            && cl.getResource("org/apache/logging/log4j/LogManager.class") != null
            && cl.getResource("org/apache/commons/lang3/StringUtils.class") != null
            && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && cl.getResource("com/mojang/authlib/GameProfile.class") != null;
    }

    private static void testCompileOnlyState() {
        if (!FeatureAccelState.FORCE) {
            check(!FeatureAccelState.featureAccel, "featureAccel defaults to false");
            check(!FeatureAccelState.isActive(), "isActive defaults to false");
        }
        check(FeatureAccelState.parseDisableSet(null).isEmpty(), "null disable set");
        check(FeatureAccelState.parseDisableSet("  ").isEmpty(), "blank disable set");
        check(FeatureAccelState.parseDisableSet("feature_ore_fast, FEATURE_DECO_CACHE , ")
            .equals(Set.of("feature_ore_fast", "feature_deco_cache")), "parseDisableSet normalizes");

        boolean prev = FeatureAccelState.featureAccel;
        boolean prevParallel = FeatureAccelState.parallelFeatures;
        try {
            FeatureAccelState.syncFromVessel(true);
            check(FeatureAccelState.isActive() == !FeatureAccelState.EXPLICIT_OFF, "local Vessel activation");
            check(FeatureAccelState.parallelFeatures == FeatureAccelState.FORCE_PARALLEL,
                "Vessel preserves independent parallel opt-in");
            FeatureAccelState.syncFromVessel(false);
            check(FeatureAccelState.isActive() == FeatureAccelState.FORCE, "Vessel removed");
            FeatureAccelState.featureAccel = true;
            FeatureAccelState.parallelFeatures = true;
            check(FeatureAccelState.isActive() == !FeatureAccelState.EXPLICIT_OFF, "explicit opt-out wins");
            PerfAccelConfig.applyConfig("vessel.profile", "vanilla_parity");
            FeatureAccelState.syncFromVessel(true);
            check(!FeatureAccelState.isActive(), "disabled under vanilla_parity");
            check(!FeatureAccelState.isParallelFeaturesEnabled(), "parallel disabled under vanilla_parity");
            PerfAccelConfig.applyConfig("vessel.profile", "off");
            check(!FeatureAccelState.isActive(), "disabled under off");
            check(!FeatureAccelState.isParallelFeaturesEnabled(), "parallel disabled under off");

            // Direct per-module bypass without calling syncFromVessel (canonical vessel.* wins).
            PerfAccelConfig.resetFromSystemProperties();
            FeatureAccelState.featureAccel = true;
            FeatureAccelState.parallelFeatures = true;
            check(FeatureAccelState.isActive() == !FeatureAccelState.EXPLICIT_OFF, "active after reset");
            PerfAccelConfig.applyConfig("feature_accel.enabled", "false");
            check(!FeatureAccelState.isActive(), "feature_accel.enabled=false bypasses immediately");
            check(!FeatureAccelState.isParallelFeaturesEnabled(),
                "feature_accel.enabled=false bypasses parallel immediately");
            PerfAccelConfig.applyConfig("vessel.feature_accel", "true");
            check(FeatureAccelState.isActive() == !FeatureAccelState.EXPLICIT_OFF,
                "canonical vessel.feature_accel=true overrides feature_accel.enabled=false");
            PerfAccelConfig.applyConfig("vessel.feature_accel", "false");
            check(!FeatureAccelState.isActive(), "vessel.feature_accel=false bypasses immediately");
            check(!FeatureAccelState.isParallelFeaturesEnabled(),
                "vessel.feature_accel=false bypasses parallel immediately");
            PerfAccelConfig.applyConfig("feature_accel.enabled", "true");
            check(!FeatureAccelState.isActive(),
                "canonical vessel.feature_accel=false overrides feature_accel.enabled=true");
        } finally {
            FeatureAccelState.featureAccel = prev;
            FeatureAccelState.parallelFeatures = prevParallel;
            PerfAccelConfig.resetFromSystemProperties();
        }
    }

    private static Class<?> loadFreshFeatureAccelState(byte[] bytes) {
        ClassLoader parent = FeatureAccelParityTest.class.getClassLoader();
        ClassLoader isolated = new ClassLoader(parent) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (FeatureAccelState.class.getName().equals(name)) {
                    Class<?> existing = findLoadedClass(name);
                    if (existing == null) {
                        existing = defineClass(name, bytes, 0, bytes.length);
                    }
                    if (resolve) {
                        resolveClass(existing);
                    }
                    return existing;
                }
                return super.loadClass(name, resolve);
            }
        };
        try {
            return Class.forName(FeatureAccelState.class.getName(), true, isolated);
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    private static void testIsolatedExplicitOffAndForcePrecedence() throws Exception {
        byte[] bytes;
        try (java.io.InputStream in = FeatureAccelParityTest.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/FeatureAccelState.class")) {
            check(in != null, "FeatureAccelState.class readable");
            bytes = in.readAllBytes();
        }
        java.util.Properties saved = System.getProperties();
        System.setProperties((java.util.Properties) saved.clone());
        try {
            // -Dmarrow.accel.features=false overrides both -Dmarrow.accel.force=true and Vessel.
            System.setProperty("marrow.accel.force", "true");
            System.setProperty("marrow.accel.features", "false");
            Class<?> offCls = loadFreshFeatureAccelState(bytes);
            check(offCls.getField("EXPLICIT_OFF").getBoolean(null), "isolated EXPLICIT_OFF=true");
            check(!offCls.getField("FORCE").getBoolean(null), "isolated FORCE=false when explicitly off");
            offCls.getMethod("syncFromVessel", boolean.class).invoke(null, true);
            check(!(Boolean) offCls.getMethod("isActive").invoke(null), "isolated EXPLICIT_OFF blocks Vessel");

            // Per-module vessel.feature_accel=false bypasses isActive() even when FORCE=true.
            System.clearProperty("marrow.accel.features");
            Class<?> forceCls = loadFreshFeatureAccelState(bytes);
            check(forceCls.getField("FORCE").getBoolean(null), "isolated FORCE=true");
            check((Boolean) forceCls.getMethod("isActive").invoke(null), "isolated FORCE active by default");
            PerfAccelConfig.applyConfig("vessel.feature_accel", "false");
            check(!(Boolean) forceCls.getMethod("isActive").invoke(null),
                "isolated vessel.feature_accel=false bypasses FORCE");
        } finally {
            System.setProperties(saved);
            PerfAccelConfig.resetFromSystemProperties();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "agent-run".equals(args[0])) {
            runTransformedParity();
            return;
        }
        testCompileOnlyState();
        testIsolatedExplicitOffAndForcePrecedence();
        if (PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.features"))) {
            check(FeatureAccelState.EXPLICIT_OFF && !FeatureAccelState.FORCE, "explicit false overrides force");
        }
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println("[FeatureAccelParityTest] PASS (" + checks + " checks; bootstrap parity SKIPPED on compile-only CP)");
            return;
        }
        Path agentJar = Files.createTempFile("marrow-feature-accel-test-", ".jar");
        try {
            Manifest mf = new Manifest();
            mf.getMainAttributes().putValue("Manifest-Version", "1.0");
            mf.getMainAttributes().putValue("Premain-Class", Agent.class.getName());
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(agentJar), mf)) {
                out.finish();
            }
            List<String> cmd = new ArrayList<>();
            cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            cmd.add("--enable-native-access=ALL-UNNAMED");
            cmd.add("-Dmarrow.accel.features=true");
            cmd.add("-Dmarrow.accel.stats=true");
            cmd.add("-javaagent:" + agentJar);
            cmd.add("-cp");
            cmd.add(System.getProperty("java.class.path"));
            cmd.add(FeatureAccelParityTest.class.getName());
            cmd.add("agent-run");
            int rc = new ProcessBuilder(cmd).inheritIO().start().waitFor();
            check(rc == 0, "agent-run child exited " + rc);
        } finally {
            Files.deleteIfExists(agentJar);
        }
        System.out.println("[FeatureAccelParityTest] PASS (" + checks + " checks)");
    }

    /** Minimal test-only {@link ClassFileTransformer} applying {@link Mc264FeatureAccelHooks}. */
    public static final class Agent implements ClassFileTransformer {
        public static void premain(String args, Instrumentation inst) {
            inst.addTransformer(new Agent());
        }

        @Override
        public byte[] transform(
            ClassLoader loader, String className, Class<?> redefined, ProtectionDomain domain, byte[] buf
        ) {
            if (className == null || !Mc264FeatureAccelHooks.targetClasses(true).contains(className)) {
                return null;
            }
            ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
            return Mc264FeatureAccelHooks.patchClass(
                className, buf, true, ClassHierarchyResolver.ofResourceParsing(cl));
        }
    }

    private static final LevelHeightAccessor HEIGHT = LevelHeightAccessor.create(0, 32);

    private static final class TestRegion extends WorldGenRegion {
        Map<Long, ProtoChunk> chunks;
        PalettedContainerFactory factory;
        int biomeValidations;

        TestRegion() {
            super(null, null, null, null);
        }

        @Override
        public int getMinY() {
            return 0;
        }

        @Override
        public int getHeight() {
            return 32;
        }

        @Override
        public ChunkPos getCenter() {
            return ChunkPos.ZERO;
        }

        @Override
        public boolean isClientSide() {
            return false;
        }

        @Override
        public boolean ensureCanWrite(BlockPos pos) {
            int cx = pos.getX() >> 4;
            int cz = pos.getZ() >> 4;
            return cx >= -1 && cx <= 1 && cz >= -1 && cz <= 1;
        }

        @Override
        public boolean anyHeightMatches(Heightmap.Types type, int x0, int z0, int x1, int z1, int minY, int maxY) {
            return true;
        }

        @Override
        public ChunkAccess getChunk(int cx, int cz) {
            long key = ChunkPos.pack(cx, cz);
            return chunks.computeIfAbsent(key, k -> {
                ProtoChunk pc = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, HEIGHT, factory, null);
                pc.setPersistedStatus(ChunkStatus.BIOMES);
                return pc;
            });
        }

        @Override
        public ChunkAccess getChunk(int cx, int cz, ChunkStatus status, boolean create) {
            if (status == ChunkStatus.BIOMES) {
                biomeValidations++;
            }
            return getChunk(cx, cz);
        }
    }

    private static TestRegion newRegion(Object unsafe, PalettedContainerFactory factory, int writeRadius, boolean mixed)
        throws Exception {
        TestRegion r = (TestRegion) unsafe.getClass()
            .getMethod("allocateInstance", Class.class)
            .invoke(unsafe, TestRegion.class);
        r.chunks = new HashMap<>();
        r.factory = factory;
        Field wr = WorldGenRegion.class.getDeclaredField("writeRadius");
        wr.setAccessible(true);
        wr.setInt(r, writeRadius);
        for (int cx = -1; cx <= 1; cx++) {
            for (int cz = -1; cz <= 1; cz++) {
                ProtoChunk pc = (ProtoChunk) r.getChunk(cx, cz);
                for (int sy = 0; sy < 2; sy++) {
                    LevelChunkSection sec = pc.getSection(sy);
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                BlockState st = Blocks.STONE.defaultBlockState();
                                if (mixed) {
                                    if (x == 0 && y == 8) {
                                        st = Blocks.AIR.defaultBlockState();
                                    } else if ((x + y + z) % 7 == 0) {
                                        st = Blocks.WATER.defaultBlockState();
                                    } else if ((x + z) % 5 == 0) {
                                        st = Blocks.IRON_ORE.defaultBlockState();
                                    }
                                }
                                sec.setBlockState(x, y, z, st, false);
                            }
                        }
                    }
                }
            }
        }
        return r;
    }

    private static short[] readCounters(LevelChunkSection sec) throws Exception {
        String[] names = { "nonEmptyBlockCount", "tickingBlockCount", "fluidCount", "tickingFluidCount" };
        short[] out = new short[names.length];
        for (int i = 0; i < names.length; i++) {
            Field f = LevelChunkSection.class.getDeclaredField(names[i]);
            f.setAccessible(true);
            out[i] = f.getShort(sec);
        }
        return out;
    }

    private static void compareVein(
        Object unsafe, PalettedContainerFactory factory, boolean mixed,
        RuleTest rule, BlockState replacement, float chance, long seed
    ) throws Exception {
        TestRegion vanilla = newRegion(unsafe, factory, 1, mixed);
        TestRegion fast = newRegion(unsafe, factory, 1, mixed);
        OreFeature ore = new OreFeature(List.of(new BlockReplacement(rule, replacement)), 12, chance);
        BlockPos origin = new BlockPos(14, 15, 14);
        RandomSource ra = RandomSource.create(seed);
        RandomSource rb = RandomSource.create(seed);

        FeatureAccelState.featureAccel = false;
        boolean placedA = ore.place(vanilla, null, ra, origin);
        FeatureAccelState.featureAccel = true;
        check(FeatureAccelRuntime.Ore.eligible(ore, fast), "OreFeature eligible");
        boolean placedB = ore.place(fast, null, rb, origin);

        check(placedA == placedB, "placed matches seed=" + seed + " mixed=" + mixed + " chance=" + chance);
        check(ra.nextLong() == rb.nextLong(), "RNG state matches seed=" + seed + " mixed=" + mixed + " chance=" + chance);
        check(vanilla.chunks.keySet().equals(fast.chunks.keySet()), "touched chunks match");
        for (Long key : vanilla.chunks.keySet()) {
            for (int sy = 0; sy < 2; sy++) {
                LevelChunkSection sa = vanilla.chunks.get(key).getSection(sy);
                LevelChunkSection sb = fast.chunks.get(key).getSection(sy);
                check(Arrays.equals(readCounters(sa), readCounters(sb)), "section counters match sy=" + sy);
                for (int i = 0; i < 4096; i++) {
                    int x = i & 15;
                    int z = (i >> 4) & 15;
                    int y = i >> 8;
                    check(sa.getBlockState(x, y, z) == sb.getBlockState(x, y, z), "block matches at " + i);
                }
            }
        }
    }

    private static void runTransformedParity() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var lookup = VanillaRegistries.createWorldLookup();
        MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        Holder.Reference<Biome> plains = biomes.register(
            Biomes.PLAINS,
            lookup.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS).value(),
            RegistrationInfo.BUILT_IN);
        biomes.freeze();
        PalettedContainerFactory factory = PalettedContainerFactory.create(biomes);

        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);

        check(FeatureAccelState.isActive(), "agent-run active");

        // 1. Region cache (writeRadius == 1 vs 0, out-of-bounds, biome clamping & single validation).
        TestRegion reg = newRegion(unsafe, factory, 1, false);
        BlockPos p = new BlockPos(2, 5, 3);
        reg.getChunk(0, 0).setBlockState(p, Blocks.WATER.defaultBlockState(), 0);
        check(reg.getBlockState(p) == Blocks.WATER.defaultBlockState(), "cached getBlockState");
        check(!reg.getFluidState(p).isEmpty(), "cached getFluidState");
        check(FeatureAccelRuntime.getBlockState(reg, new BlockPos(2, 40, 3)) == null, "above maxY falls back");
        check(FeatureAccelRuntime.getBlockState(reg, new BlockPos(2, -1, 3)) == null, "below minY falls back");
        check(FeatureAccelRuntime.getFluidState(reg, new BlockPos(40, 5, 3)) == null, "outside 3x3 falls back");
        check(reg.getBiome(2, -5, 3) == plains && reg.getBiome(2, 100, 3) == plains, "biome clamped");
        check(reg.biomeValidations == 1, "biome validated once per chunk");

        TestRegion reg0 = newRegion(unsafe, factory, 0, false);
        check(FeatureAccelRuntime.getBlockState(reg0, p) == null, "writeRadius=0 bypasses cache");

        // 2. OreFeature subclass is excluded from fast path.
        OreFeature sub = new OreFeature(Blocks.STONE.defaultBlockState() != null
            ? List.of(new BlockReplacement(new BlockMatchTest(Blocks.STONE), Blocks.IRON_ORE.defaultBlockState()))
            : List.of(), 4, 0.0f) {};
        check(!FeatureAccelRuntime.Ore.eligible(sub, reg), "OreFeature subclass excluded");

        // 3. Exact OreFeature parity (including ticking REDSTONE_ORE counter transitions & RNG).
        int veins = 0;
        for (boolean mixed : new boolean[] { false, true }) {
            for (float chance : new float[] { 0.0f, 0.5f, 1.0f }) {
                for (long seed = 0; seed < 3; seed++) {
                    compareVein(unsafe, factory, mixed, new BlockMatchTest(Blocks.STONE),
                        Blocks.IRON_ORE.defaultBlockState(), chance, seed);
                    compareVein(unsafe, factory, mixed, new BlockMatchTest(Blocks.STONE),
                        Blocks.REDSTONE_ORE.defaultBlockState(), chance, seed + 100L);
                    compareVein(unsafe, factory, mixed, new RandomBlockMatchTest(Blocks.STONE, 0.7f),
                        Blocks.IRON_ORE.defaultBlockState(), chance, seed + 200L);
                    veins += 3;
                }
            }
        }
        check(FeatureAccelState.veins.sum() == veins, "all " + veins + " veins took fast path");

        // 4. Decoration caches (unmodifiable structures map, Direct cached, Named not cached).
        MappedRegistry<Structure> structures = new MappedRegistry<>(Registries.STRUCTURE, Lifecycle.stable());
        lookup.lookupOrThrow(Registries.STRUCTURE).listElements()
            .forEach(h -> structures.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        structures.freeze();
        Map<Integer, List<Structure>> expected =
            structures.stream().collect(Collectors.groupingBy(s -> s.step().ordinal()));
        Map<Integer, List<Structure>> got = FeatureAccelRuntime.structures(structures);
        check(!expected.isEmpty() && got.equals(expected), "structures grouping matches");
        boolean threw = false;
        try {
            got.clear();
        } catch (UnsupportedOperationException expectedEx) {
            threw = true;
        }
        check(threw, "structures map is unmodifiable");

        List<PlacedFeature> features = lookup.lookupOrThrow(Registries.PLACED_FEATURE)
            .listElements().limit(3).map(Holder::value).toList();
        FeatureSorter.StepFeatureData step = new FeatureSorter.StepFeatureData(features, features::indexOf);
        HolderSet<PlacedFeature> direct =
            HolderSet.direct(Holder.direct(features.get(2)), Holder.direct(features.get(0)));
        FlatLevelSource gen = new FlatLevelSource(
            new FlatLevelGeneratorSettings(Optional.empty(), plains, List.of()));
        for (int i = 0; i < 2; i++) {
            IntLinkedOpenHashSet out = new IntLinkedOpenHashSet();
            FeatureAccelRuntime.merge(direct, out, step, gen);
            check(Arrays.equals(out.toIntArray(), new int[] { 0, 2 }), "direct merge " + i);
        }
        MappedRegistry<PlacedFeature> pfReg = new MappedRegistry<>(Registries.PLACED_FEATURE, Lifecycle.stable());
        Holder.Reference<PlacedFeature> h1 = pfReg.register(
            net.minecraft.resources.ResourceKey.create(Registries.PLACED_FEATURE,
                Identifier.fromNamespaceAndPath("marrowtest", "f1")),
            features.get(1), RegistrationInfo.BUILT_IN);
        TagKey<PlacedFeature> tagKey = TagKey.create(
            Registries.PLACED_FEATURE, Identifier.fromNamespaceAndPath("marrowtest", "dyn"));
        pfReg.freeze();
        pfReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
            Registries.PLACED_FEATURE, Map.of(tagKey, List.of()))).apply();
        HolderSet.Named<PlacedFeature> named = pfReg.getOrThrow(tagKey);
        IntLinkedOpenHashSet namedOut = new IntLinkedOpenHashSet();
        FeatureAccelRuntime.merge(named, namedOut, step, gen);
        check(namedOut.isEmpty(), "named merge empty");
        pfReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
            Registries.PLACED_FEATURE, Map.of(tagKey, List.of(h1)))).apply();
        FeatureAccelRuntime.merge(pfReg.getOrThrow(tagKey), namedOut, step, gen);
        check(Arrays.equals(namedOut.toIntArray(), new int[] { 1 }), "named merge reflects tag rebind");

        check(FeatureAccelState.regionLookups.sum() > 0, "regionLookups incremented");
        check(FeatureAccelState.merges.sum() == 4, "merges incremented");
        FeatureAccelRuntime.clearCaches();
        System.out.println("[FeatureAccelParityTest:agent] PASS (" + veins + " veins, " + checks + " checks)");
    }
}
