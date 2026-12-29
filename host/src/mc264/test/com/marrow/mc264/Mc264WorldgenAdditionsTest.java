package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JavaOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Climate;
import com.marrow.hostcore.Mc264WorldgenAccelHooks;
import com.marrow.hostcore.PerfAccelConfig;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Interval;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.Weighted;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.attribute.modifier.AttributeModifier;
import net.minecraft.world.attribute.modifier.MobSpawnSettingsModifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctionCompiler;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;

/**
 * Direct-typed Minecraft {@code 26.4.1} unit tests for {@link Mc264WorldgenAdditions}.
 *
 * <p>Skips cleanly on a compile-only {@code MARROW_MC264_CP}; pass {@code MARROW_MC264_RUNTIME_CP}
 * to execute against real {@link Bootstrap} registries.
 */
public final class Mc264WorldgenAdditionsTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private Mc264WorldgenAdditionsTest() {}

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = Mc264WorldgenAdditionsTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) {
        int standalone = WorldgenAccelStandalone.runAll();
        if (!hasRuntimeDeps()) {
            System.out.println(
                "[Mc264WorldgenAdditionsTest] PASS (" + standalone
                    + " standalone checks; Bootstrap tests SKIPPED on compile-only MARROW_MC264_CP)"
            );
            return;
        }
        int passed = standalone + Runner.runAll();
        System.out.println("[Mc264WorldgenAdditionsTest] PASS (" + passed + " checks)");
    }

    private static final class Runner {
        private static int checks;

        private Runner() {}

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        static int runAll() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            try {
                testMultiModPoolAndProcessorAdditions();
                testGroupCapFilteringFixedZeroAndRanged();
                testExtraDataLayerConfiguredFeatureRemap();
                testGridDensityFunctionSamplingAndRange();
                testGridDensityFunctionValidationErrors();
                testGridDensityFunctionCompression();
                testBiomeModifierAddSpawnsInjectionAndOrdering();
                testBiomeModifierAddSpawnsFailClosedAndBounds();
                testWorldgenAccelBiomeSnapshotParity();
                testWorldgenAccelPalettePackParity();
            } catch (IOException e) {
                throw new AssertionError("Unexpected IOException", e);
            } finally {
                Mc264WorldgenAdditions.reset();
                Mc264BiomeModifiers.reset();
            }
            return checks;
        }

        private static void testMultiModPoolAndProcessorAdditions() {
            Mc264WorldgenAdditions.reset();
            MappedRegistry<StructureProcessorList> procReg =
                new MappedRegistry<>(Registries.PROCESSOR_LIST, Lifecycle.stable());
            StructureProcessorList emptyProc = new StructureProcessorList(List.of());
            StructureProcessorList farmPlains = new StructureProcessorList(List.of(new RuleProcessor(List.of())));
            procReg.register(
                ResourceKey.create(Registries.PROCESSOR_LIST, Identifier.parse("minecraft:empty")),
                emptyProc, RegistrationInfo.BUILT_IN);
            procReg.register(
                ResourceKey.create(Registries.PROCESSOR_LIST, Identifier.parse("minecraft:farm_plains")),
                farmPlains, RegistrationInfo.BUILT_IN);

            MappedRegistry<StructureTemplatePool> poolReg =
                new MappedRegistry<>(Registries.TEMPLATE_POOL, Lifecycle.stable());
            StructureTemplatePool emptyPool = new StructureTemplatePool(Holder.direct(null), List.of());
            Holder.Reference<StructureTemplatePool> emptyHolder = poolReg.register(
                ResourceKey.create(Registries.TEMPLATE_POOL, Identifier.parse("minecraft:empty")),
                emptyPool, RegistrationInfo.BUILT_IN);
            StructurePoolElement baseHouse = StructurePoolElement.single("minecraft:village/plains/houses/plains_small_house_1")
                .apply(StructureTemplatePool.Projection.RIGID);
            // Immutable List.of(...) mirrors Codec.listOf() output in live RegistryDataLoader.
            StructureTemplatePool plainsHouses = new StructureTemplatePool(
                emptyHolder, List.of(Pair.of(baseHouse, Integer.valueOf(3))));
            poolReg.register(
                ResourceKey.create(Registries.TEMPLATE_POOL, Identifier.parse("minecraft:village/plains/houses")),
                plainsHouses, RegistrationInfo.BUILT_IN);

            List<Registry<?>> allRegs = new ArrayList<>();
            for (Registry<?> r : BuiltInRegistries.REGISTRY) {
                allRegs.add(r);
            }
            procReg.freeze();
            poolReg.freeze();
            allRegs.add(procReg);
            allRegs.add(poolReg);
            RegistryAccess access = new RegistryAccess.ImmutableRegistryAccess(allRegs);

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(vp, 0, "data/farmersdelight/marrow_worldgen/pool_additions.json",
                "{\"entries\":["
                    + "{\"pool\":\"minecraft:village/plains/houses\","
                    + "\"location\":\"farmersdelight:village/houses/plains_compost_pile\","
                    + "\"weight\":2,\"projection\":\"rigid\"},"
                    + "{\"pool\":\"other:missing_pool\",\"location\":\"farmersdelight:x\",\"weight\":1,\"optional\":true},"
                    + "{\"pool\":\"minecraft:village/plains/houses\",\"location\":\"farmersdelight:bad_w\",\"weight\":0},"
                    + "{\"pool\":\"minecraft:village/plains/houses\",\"location\":\"farmersdelight:bad_nf\",\"weight\":1,\"neoforge:conditions\":[]}"
                    + "]}");
            mountSingle(vp, 1, "data/fwaystones/marrow_worldgen/pool_additions.json",
                "{\"entries\":["
                    + "{\"pool\":\"minecraft:village/plains/houses\","
                    + "\"location\":\"fwaystones:village_waystone_a\","
                    + "\"weight\":2,\"projection\":\"terrain_matching\","
                    + "\"group\":\"fwaystones:village_waystone\",\"min_per_structure\":1,\"max_per_structure\":1},"
                    + "{\"pool\":\"minecraft:village/plains/houses\","
                    + "\"location\":\"fwaystones:village_waystone_b\","
                    + "\"weight\":1,\"element_type\":\"legacy_single\","
                    + "\"group\":\"fwaystones:village_waystone\",\"min_per_structure\":1,\"max_per_structure\":1}"
                    + "]}");
            mountSingle(vp, 2, "data/farmersdelight/marrow_worldgen/processor_additions.json",
                "{\"entries\":["
                    + "{\"target\":\"minecraft:farm_plains\",\"processors\":[{"
                    + "\"processor_type\":\"minecraft:rule\",\"rules\":[{"
                    + "\"input_predicate\":{\"predicate_type\":\"minecraft:random_block_match\",\"block\":\"minecraft:wheat\",\"probability\":0.1},"
                    + "\"location_predicate\":{\"predicate_type\":\"minecraft:always_true\"},"
                    + "\"output_state\":\"minecraft:carrots\""
                    + "}]}]},"
                    + "{\"target\":\"minecraft:farm_plains\",\"processors\":[{\"processor_type\":\"mymod:evil\"}]}"
                    + "]}");

            HostDiagRing diag = new HostDiagRing();
            Mc264WorldgenAdditions.ApplyResult res = Mc264WorldgenAdditions.apply(access, vp, diag);
            check(res.poolEntriesAdded() == 3, "3 valid pool entries added (got " + res.poolEntriesAdded() + ")");
            check(res.processorsAdded() == 1, "1 valid processor added (got " + res.processorsAdded() + ")");
            check(res.cappedGroups() == 1, "1 capped group registered (got " + res.cappedGroups() + ")");
            check(res.skipped() == 4, "4 invalid/optional-missing entries skipped (got " + res.skipped() + ")");
            check(plainsHouses.size() == 3 + 2 + 2 + 1, "pool size expanded to 8 (got " + plainsHouses.size() + ")");

            // Idempotent on repeat apply for the same RegistryAccess.
            Mc264WorldgenAdditions.ApplyResult repeat = Mc264WorldgenAdditions.apply(access, vp, diag);
            check(repeat.poolEntriesAdded() == 0 && plainsHouses.size() == 8, "repeat apply is idempotent");

            // Return filters expose augmented rawTemplates and processor list without mutating List.of().
            List<Pair<StructurePoolElement, Integer>> raw =
                Mc264WorldgenAdditions.filterRawTemplates(plainsHouses.getTemplates(), plainsHouses);
            check(raw.size() == 4, "filterRawTemplates has 1 base + 3 added (got " + raw.size() + ")");
            check(((SinglePoolElement) raw.get(1).getFirst()).getTemplateLocation().toString()
                .equals("farmersdelight:village/houses/plains_compost_pile"), "sorted namespace order: farmersdelight first");
            check(raw.get(2).getFirst().getProjection() == StructureTemplatePool.Projection.TERRAIN_MATCHING,
                "terrain_matching projection preserved");

            List<StructureProcessor> procs =
                Mc264WorldgenAdditions.filterProcessorList(farmPlains.list(), farmPlains);
            check(procs.size() == 2, "filterProcessorList has 1 base + 1 added (got " + procs.size() + ")");
            check(procs.get(1) instanceof RuleProcessor, "added processor is a real RuleProcessor");

            // Placing waystone_a caps BOTH waystone_a and waystone_b (shared group, max=1) while keeping compost pile.
            StructurePoolElement waystoneA = raw.get(2).getFirst();
            StructurePoolElement waystoneB = raw.get(3).getFirst();
            StructurePoolElement compost = raw.get(1).getFirst();
            List<PoolElementStructurePiece> pieces = new ArrayList<>();
            RandomSource rng = RandomSource.create(42L);
            List<StructurePoolElement> beforePlace = Mc264WorldgenAdditions.getShuffledTemplates(plainsHouses, rng, pieces);
            check(beforePlace.size() == 8 && beforePlace.contains(waystoneA) && beforePlace.contains(waystoneB),
                "before placing waystone, both variants remain eligible");

            pieces.add(makePiece(waystoneA));
            List<StructurePoolElement> afterPlace = Mc264WorldgenAdditions.getShuffledTemplates(plainsHouses, rng, pieces);
            check(afterPlace.size() == 5, "after placing 1 waystone, 3 waystone slots filtered out (got " + afterPlace.size() + ")");
            check(!afterPlace.contains(waystoneA) && !afterPlace.contains(waystoneB), "shared group blocks both variants");
            check(afterPlace.contains(compost) && afterPlace.contains(baseHouse), "uncapped pieces remain");

            // appendPoolElement rejects invalid weights.
            check(!Mc264WorldgenAdditions.appendPoolElement(plainsHouses, EmptyPoolElement.INSTANCE, 0), "weight 0 rejected");
            check(!Mc264WorldgenAdditions.appendPoolElement(plainsHouses, EmptyPoolElement.INSTANCE, 151), "weight 151 rejected");

            // reset() clears overrides cleanly.
            Mc264WorldgenAdditions.reset();
            check(Mc264WorldgenAdditions.filterProcessorList(farmPlains.list(), farmPlains).size() == 1,
                "reset clears processor overrides");
            check(Mc264WorldgenAdditions.filterRawTemplates(plainsHouses.getTemplates(), plainsHouses).size() == 1,
                "reset clears raw template overrides");
        }

        private static void testGroupCapFilteringFixedZeroAndRanged() {
            StructurePoolElement zeroEl = StructurePoolElement.single("demo:disabled")
                .apply(StructureTemplatePool.Projection.RIGID);
            StructurePoolElement rangedEl = StructurePoolElement.single("demo:ranged")
                .apply(StructureTemplatePool.Projection.RIGID);
            StructurePoolElement plainEl = StructurePoolElement.single("demo:plain")
                .apply(StructureTemplatePool.Projection.RIGID);

            IdentityHashMap<StructurePoolElement, Mc264WorldgenAdditions.GroupCap> groups = new IdentityHashMap<>();
            groups.put(zeroEl, new Mc264WorldgenAdditions.GroupCap("demo:zero", 0, 0));
            groups.put(rangedEl, new Mc264WorldgenAdditions.GroupCap("demo:ranged", 1, 2));
            Mc264WorldgenAdditions.installSnapshotForTest(null, null, groups);

            List<StructurePoolElement> candidates = List.of(plainEl, zeroEl, rangedEl);
            List<PoolElementStructurePiece> s0 = new ArrayList<>();
            List<StructurePoolElement> f0 = Mc264WorldgenAdditions.filterByGroupCaps(
                candidates, s0, RandomSource.create(1L), groups);
            check(!f0.contains(zeroEl) && f0.contains(plainEl) && f0.contains(rangedEl),
                "0..0 cap drops element immediately while 1..2 keeps it at count 0");

            // Ranged cap 1..2 must stay consistent for the same pieces list and always block at count 2.
            boolean sawCap1 = false;
            boolean sawCap2 = false;
            for (long seed = 0; seed < 32; seed++) {
                List<PoolElementStructurePiece> pieces = new ArrayList<>();
                pieces.add(makePiece(rangedEl));
                RandomSource rng = RandomSource.create(seed * 0x9E3779B97F4A7C15L + 12345L);
                boolean allowSecondA = Mc264WorldgenAdditions.filterByGroupCaps(candidates, pieces, rng, groups).contains(rangedEl);
                boolean allowSecondB = Mc264WorldgenAdditions.filterByGroupCaps(candidates, pieces, rng, groups).contains(rangedEl);
                check(allowSecondA == allowSecondB, "rolled cap is sticky for the same structure (seed=" + seed + ")");
                if (allowSecondA) {
                    sawCap2 = true;
                } else {
                    sawCap1 = true;
                }
                pieces.add(makePiece(rangedEl));
                check(!Mc264WorldgenAdditions.filterByGroupCaps(candidates, pieces, rng, groups).contains(rangedEl),
                    "count 2 always hits max_per_structure=2");
            }
            check(sawCap1 && sawCap2, "ranged cap 1..2 produces both 1 and 2 across seeds");
        }

        private static void testExtraDataLayerConfiguredFeatureRemap() throws IOException {
            String legacyOre = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":13,"
                + "\"discard_chance_on_air_exposure\":1.0,\"targets\":[{\"target\":"
                + "{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"},"
                + "\"state\":{\"Name\":\"minecraft:iron_ore\"}}]}}";
            String nativeWin = "{\"type\":\"minecraft:no_op\"}";
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountEntries(vp, 0, List.of(
                Map.entry("data/mekanism/worldgen/configured_feature/ore_fluorite_buried.json",
                    "{\"type\":\"mekanism:ore\",\"config\":{}}"),
                Map.entry("data/mekanism/worldgen/placed_feature/ore_fluorite_buried.json",
                    "{\"feature\":\"mekanism:ore_fluorite_buried\",\"placement\":[{\"type\":\"mekanism:disableable\"}]}"),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/configured_feature/ore_fluorite_buried.json",
                    legacyOre),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/ore_fluorite_buried.json",
                    "{\"feature\":\"mekanism:ore_fluorite_buried\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}"),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/feature/native_win.json", nativeWin),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/configured_feature/native_win.json", legacyOre),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/dangling.json",
                    "{\"feature\":\"mekanism:missing_ore\",\"placement\":[]}")
            ));
            MarrowPackResources.syncRuntimeRegistries(vp);

            PackLocationInfo loc = new PackLocationInfo(
                MarrowPackResources.PACK_ID, Component.literal("Marrow"), PackSource.BUILT_IN, Optional.empty());
            MarrowPackResources layer0 = new MarrowPackResources(loc, vp, 0);
            MarrowPackResources layer1 = new MarrowPackResources(loc, vp, 1);

            Identifier oreFeatId = Identifier.fromNamespaceAndPath(
                "mekanism", "worldgen/feature/ore_fluorite_buried.json");
            Identifier nativeWinId = Identifier.fromNamespaceAndPath(
                "mekanism", "worldgen/feature/native_win.json");
            Identifier orePlacedId = Identifier.fromNamespaceAndPath(
                "mekanism", "worldgen/placed_feature/ore_fluorite_buried.json");
            Identifier danglingId = Identifier.fromNamespaceAndPath(
                "mekanism", "worldgen/placed_feature/dangling.json");

            check(layer1.getResource(PackType.CLIENT_RESOURCES, oreFeatId) == null,
                "extra data layer ignores CLIENT_RESOURCES");
            IoSupplier<InputStream> directOre = layer1.getResource(PackType.SERVER_DATA, oreFeatId);
            check(directOre != null, "layer 1 getResource maps configured_feature -> worldgen/feature");
            String translated;
            try (InputStream in = directOre.get()) {
                translated = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            check(!translated.contains("\"config\"") && translated.contains("\"state\":\"minecraft:iron_ore\""),
                "layer 1 configured_feature is flattened via translateConfiguredFeature264: " + translated);

            IoSupplier<InputStream> directNative = layer1.getResource(PackType.SERVER_DATA, nativeWinId);
            check(directNative != null, "layer 1 native worldgen/feature served");
            try (InputStream in = directNative.get()) {
                check(nativeWin.equals(new String(in.readAllBytes(), StandardCharsets.UTF_8)),
                    "layer 1 native worldgen/feature takes precedence over legacy configured_feature");
            }

            Map<Identifier, String> listedFeatures = new LinkedHashMap<>();
            List<Identifier> listedOrder = new ArrayList<>();
            layer1.listResources(PackType.SERVER_DATA, "mekanism", "worldgen/feature", (id, sup) -> {
                listedOrder.add(id);
                try (InputStream in = sup.get()) {
                    listedFeatures.put(id, new String(in.readAllBytes(), StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            });
            check(listedOrder.size() == 2 && listedFeatures.containsKey(oreFeatId) && listedFeatures.containsKey(nativeWinId),
                "layer 1 listResources(worldgen/feature) emits mapped + native without duplicates: " + listedOrder);
            check(nativeWin.equals(listedFeatures.get(nativeWinId)),
                "layer 1 listResources keeps native worldgen/feature over legacy configured_feature");
            check(!listedFeatures.get(oreFeatId).contains("\"config\""),
                "layer 1 listResources translates legacy configured_feature");

            List<Identifier> listedWg = new ArrayList<>();
            layer1.listResources(PackType.SERVER_DATA, "mekanism", "worldgen", (id, sup) -> listedWg.add(id));
            check(listedWg.contains(oreFeatId), "layer 1 listResources(worldgen) includes mapped worldgen/feature");

            List<PackResources> stack = List.of(layer0, layer1);
            try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA, stack)) {
                Map<Identifier, Resource> feats = rm.listResources("worldgen/feature", id -> id.getPath().endsWith(".json"));
                Map<Identifier, Resource> placed = rm.listResources("worldgen/placed_feature", id -> id.getPath().endsWith(".json"));
                check(feats.containsKey(oreFeatId) && rm.getResource(oreFeatId).isPresent(),
                    "stacked ResourceManager resolves layer 1 worldgen/feature/ore_fluorite_buried.json");
                check(placed.containsKey(orePlacedId) && !placed.containsKey(danglingId),
                    "stacked ResourceManager keeps valid placed_feature and drops dangling placed_feature");
            }
        }

        private static void testGridDensityFunctionSamplingAndRange() throws IOException {
            // Confirm DENSITY_FUNCTION_TYPE and DENSITY_FUNCTION are server-only (not synced to clients).
            check(!RegistrySynchronization.isNetworkable(Registries.DENSITY_FUNCTION_TYPE),
                "DENSITY_FUNCTION_TYPE is not networkable");
            check(!RegistrySynchronization.isNetworkable(Registries.DENSITY_FUNCTION),
                "DENSITY_FUNCTION is not networkable");

            // 3x2 u8 row-major grid:
            //   z=0: [0, 127, 128]
            //   z=1: [255, 10, 42]
            byte[] u8Grid = new byte[] { 0, 127, (byte) 128, (byte) 255, 10, 42 };
            // 3x2 i16_le row-major grid (explicit little-endian bytes, incl. negative & extremes):
            //   z=0: [-32768, -64, -1]
            //   z=1: [0, 320, 32767]
            byte[] i16Grid = new byte[] {
                0x00, (byte) 0x80, // -32768 (0x8000 LE)
                (byte) 0xC0, (byte) 0xFF, // -64 (0xFFC0 LE)
                (byte) 0xFF, (byte) 0xFF, // -1 (0xFFFF LE)
                0x00, 0x00, // 0
                0x40, 0x01, // 320 (0x0140 LE; would be 16385 if misread as BE)
                (byte) 0xFF, 0x7F  // 32767 (0x7FFF LE)
            };
            // 2x1 u8 grid for scale/offset/range tests: [10, 20].
            byte[] smallU8 = new byte[] { 10, 20 };
            // 2x1 u8 grid for extra-layer override test.
            byte[] layer0Bin = new byte[] { 1, 2 };
            byte[] layer1Bin = new byte[] { 99, 100 };
            String dfJson = "{\"type\":\"marrow:grid\",\"file\":\"mymod:world/u8.bin\",\"width\":3,\"height\":2}";

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountBinaryEntries(vp, 0, List.of(
                Map.entry("data/mymod/marrow_worldgen/world/u8.bin", u8Grid),
                Map.entry("data/mymod/marrow_worldgen/world/i16.bin", i16Grid),
                Map.entry("data/mymod/marrow_worldgen/small.bin", smallU8),
                Map.entry("data/mymod/marrow_worldgen/empty.bin", new byte[0]),
                Map.entry("data/mymod/marrow_worldgen/layered.bin", layer0Bin),
                Map.entry("marrow_layers/1/data/mymod/marrow_worldgen/layered.bin", layer1Bin),
                Map.entry("data/mymod/marrow_worldgen/pool_additions.json", "{\"entries\":[]}".getBytes(StandardCharsets.UTF_8)),
                Map.entry("data/mymod/worldgen/density_function/heights.json", dfJson.getBytes(StandardCharsets.UTF_8))
            ));
            MarrowPackResources.syncRuntimeRegistries(vp);

            // MarrowPackResources serves the density_function JSON and keeps .bin out of worldgen/ listings.
            PackLocationInfo loc = new PackLocationInfo(
                MarrowPackResources.PACK_ID, Component.literal("Marrow"), PackSource.BUILT_IN, Optional.empty());
            try (MultiPackResourceManager rm = new MultiPackResourceManager(
                PackType.SERVER_DATA, List.of(new MarrowPackResources(loc, vp, 0)))) {
                Identifier heightsId = Identifier.fromNamespaceAndPath("mymod", "worldgen/density_function/heights.json");
                check(rm.getResource(heightsId).isPresent(), "MarrowPackResources serves marrow:grid density_function JSON");
                Map<Identifier, Resource> wgAll = rm.listResources("worldgen", id -> true);
                check(wgAll.containsKey(heightsId), "worldgen listing contains heights.json");
                check(wgAll.keySet().stream().noneMatch(id -> id.getPath().endsWith(".bin")),
                    "worldgen listing excludes marrow_worldgen .bin files");
            }

            Codec<MarrowGridDensityFunction> codec = MarrowGridDensityFunction.mapCodec(() -> vp).codec();
            SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;

            // 1. Default u8 grid: origin [0, 0], cell 1, outside 0.0, scale 1.0, offset 0.0.
            MarrowGridDensityFunction u8 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:world/u8.bin\",\"width\":3,\"height\":2}"
            )).getOrThrow();
            check(u8.format() == MarrowGridDensityFunction.Format.U8, "default format is u8");
            check(u8.cell() == 1 && u8.originX() == 0 && u8.originZ() == 0, "default cell/origin");
            check(u8.outside() == 0.0 && u8.scale() == 1.0 && u8.offset() == 0.0, "default outside/scale/offset");
            check(u8.domainAxes() == (DensityFunction.AXIS_X | DensityFunction.AXIS_Z), "domainAxes is AXIS_X | AXIS_Z");
            check(u8.rewriteChildren(fn -> fn) == u8, "rewriteChildren returns this");
            check(u8.compileSampler(null) == u8, "compileSampler returns immutable this without allocating");
            check(u8.codec() == MarrowGridDensityFunction.MAP_CODEC, "codec() returns registered MAP_CODEC");
            check(u8.range().equals(Interval.of(0.0f, 255.0f)), "u8 range is [0, 255], got " + u8.range());

            check(u8.sampleValue(ctx, 0, 0, 0) == 0.0f, "u8 (0,0)=0");
            check(u8.sampleValue(ctx, 1, 0, 0) == 127.0f, "u8 (1,0)=127");
            check(u8.sampleValue(ctx, 2, 0, 0) == 128.0f, "u8 (2,0)=128 (unsigned)");
            check(u8.sampleValue(ctx, 0, 0, 1) == 255.0f, "u8 (0,1)=255 (unsigned)");
            check(u8.sampleValue(ctx, 1, 0, 1) == 10.0f, "u8 (1,1)=10");
            check(u8.sampleValue(ctx, 2, 0, 1) == 42.0f, "u8 (2,1)=42");

            // No off-by-one at -1 and outside on all 4 edges (with cell=4, origin=[0,0]).
            MarrowGridDensityFunction u8Cell4 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:world/u8.bin\",\"width\":3,\"height\":2,\"cell\":4,\"outside\":-7.5}"
            )).getOrThrow();
            check(u8Cell4.sampleValue(ctx, -1, 0, 0) == -7.5f, "west edge x=-1 is outside (no off-by-one)");
            check(u8Cell4.sampleValue(ctx, 0, 0, -1) == -7.5f, "north edge z=-1 is outside (no off-by-one)");
            check(u8Cell4.sampleValue(ctx, 12, 0, 0) == -7.5f, "east edge x=12 is outside");
            check(u8Cell4.sampleValue(ctx, 0, 0, 8) == -7.5f, "south edge z=8 is outside");
            check(u8Cell4.sampleValue(ctx, 11, 0, 7) == 42.0f, "in-bounds corner (11,7)=42");
            check(u8Cell4.sampleValue(ctx, 3, 0, 3) == 0.0f, "cell (0,0) spans 0..3");
            check(u8Cell4.sampleValue(ctx, 4, 0, 3) == 127.0f, "cell (1,0) starts at x=4");
            check(u8Cell4.sampleValue(ctx, 0, 0, 4) == 255.0f, "cell (0,1) starts at z=4");
            check(u8Cell4.range().equals(Interval.of(-7.5f, 255.0f)), "range includes negative outside");

            // 2. i16_le with negative origin [-8, -4], cell 4 -> X in [-8, 4), Z in [-4, 4).
            MarrowGridDensityFunction i16 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:world/i16.bin\",\"width\":3,\"height\":2,\"format\":\"i16_le\","
                    + "\"cell\":4,\"origin\":[-8,-4],\"outside\":-999.0}"
            )).getOrThrow();
            check(i16.range().equals(Interval.of(-32768.0f, 32767.0f)), "i16_le range, got " + i16.range());
            // All 4 edges outside.
            check(i16.sampleValue(ctx, -9, 64, -4) == -999.0f, "i16 west edge x=-9 outside");
            check(i16.sampleValue(ctx, 4, 64, -4) == -999.0f, "i16 east edge x=4 outside");
            check(i16.sampleValue(ctx, -8, 64, -5) == -999.0f, "i16 north edge z=-5 outside");
            check(i16.sampleValue(ctx, -8, 64, 4) == -999.0f, "i16 south edge z=4 outside");
            // Cell boundaries across negative coords and -1 -> 0 transition.
            check(i16.sampleValue(ctx, -8, 0, -4) == -32768.0f, "i16 (-8,-4)=-32768");
            check(i16.sampleValue(ctx, -5, 0, -1) == -32768.0f, "i16 (-5,-1)=-32768");
            check(i16.sampleValue(ctx, -4, 0, -1) == -64.0f, "i16 (-4,-1)=-64");
            check(i16.sampleValue(ctx, -1, 0, -1) == -64.0f, "i16 (-1,-1)=-64 (no off-by-one at -1)");
            check(i16.sampleValue(ctx, 0, 0, -1) == -1.0f, "i16 (0,-1)=-1");
            check(i16.sampleValue(ctx, 3, 0, -4) == -1.0f, "i16 (3,-4)=-1");
            check(i16.sampleValue(ctx, -8, 0, 0) == 0.0f, "i16 (-8,0)=0");
            check(i16.sampleValue(ctx, -1, 0, 0) == 320.0f, "i16 (-1,0)=320 (LE check)");
            check(i16.sampleValue(ctx, 0, 0, 3) == 32767.0f, "i16 (0,3)=32767");
            check(i16.sampleValue(ctx, 3, 0, 3) == 32767.0f, "i16 (3,3)=32767");

            // Y-independence across full int range.
            for (int y : new int[] { Integer.MIN_VALUE, -64, -1, 0, 64, 319, Integer.MAX_VALUE }) {
                check(i16.sampleValue(ctx, -1, y, 0) == 320.0f, "y-independent at y=" + y);
                check(i16.sampleValue(ctx, -9, y, 0) == -999.0f, "outside y-independent at y=" + y);
            }

            // Extreme int origins (no 32-bit subtraction overflow).
            MarrowGridDensityFunction maxOrig = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[2147483647,2147483647],\"outside\":-1}"
            )).getOrThrow();
            check(maxOrig.sampleValue(ctx, Integer.MIN_VALUE, 0, Integer.MAX_VALUE) == -1.0f,
                "MIN_VALUE - MAX_VALUE does not overflow into bounds");
            check(maxOrig.sampleValue(ctx, Integer.MAX_VALUE, 0, Integer.MAX_VALUE) == 10.0f,
                "MAX_VALUE matches origin MAX_VALUE");
            MarrowGridDensityFunction minOrig = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[-2147483648,-2147483648],\"outside\":-1}"
            )).getOrThrow();
            check(minOrig.sampleValue(ctx, Integer.MAX_VALUE, 0, Integer.MIN_VALUE) == -1.0f,
                "MAX_VALUE - MIN_VALUE does not overflow into bounds");
            check(minOrig.sampleValue(ctx, Integer.MIN_VALUE, 0, Integer.MIN_VALUE) == 10.0f,
                "MIN_VALUE matches origin MIN_VALUE");
            check(minOrig.sampleValue(ctx, Integer.MIN_VALUE + 1, 0, Integer.MIN_VALUE) == 20.0f,
                "MIN_VALUE+1 matches cell (1,0)");

            // 3. scale and offset (positive, negative flipping min/max, and outside above/inside/below).
            MarrowGridDensityFunction posScaled = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":0.25,\"offset\":-3.0,\"outside\":0.0}"
            )).getOrThrow();
            // raw [10, 20] -> [-0.5, 2.0], outside 0.0 (inside)
            check(posScaled.sampleValue(ctx, 0, 0, 0) == -0.5f, "posScaled (0,0)=-0.5");
            check(posScaled.sampleValue(ctx, 1, 0, 0) == 2.0f, "posScaled (1,0)=2.0");
            check(posScaled.sampleValue(ctx, 2, 0, 0) == 0.0f, "posScaled outside is NOT scaled");
            check(posScaled.range().equals(Interval.of(-0.5f, 2.0f)), "posScaled range [-0.5, 2.0]");

            MarrowGridDensityFunction negScaled = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":-2.0,\"offset\":5.0,\"outside\":-20.0}"
            )).getOrThrow();
            // raw [10, 20] -> [-15.0, -35.0], outside -20.0 (inside)
            check(negScaled.sampleValue(ctx, 0, 0, 0) == -15.0f, "negScaled (0,0)=-15");
            check(negScaled.sampleValue(ctx, 1, 0, 0) == -35.0f, "negScaled (1,0)=-35");
            check(negScaled.range().equals(Interval.of(-35.0f, -15.0f)),
                "negScaled flips min/max to [-35, -15], got " + negScaled.range());

            MarrowGridDensityFunction outsideHigh = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":-1.0,\"offset\":0.0,\"outside\":50.0}"
            )).getOrThrow();
            check(outsideHigh.range().equals(Interval.of(-20.0f, 50.0f)),
                "range includes outside above mapped max, got " + outsideHigh.range());

            // 4. sampleVolume (step=1 and step>1) spanning in-bounds and out-of-bounds slices.
            DensityVolume[] vols = {
                new DensityVolume(16, 4, 12, -10, -64, -6),
                new DensityVolume(5, 3, 4, -10, 0, -5, 4, 8, 3)
            };
            for (DensityVolume vol : vols) {
                DensityBuffer buf = DensityBuffer.createUnpooled(vol.size());
                buf.fill(Float.NaN);
                i16.sampleVolume(ctx, buf, vol);
                for (int ix = 0; ix < vol.sizeX(); ix++) {
                    for (int iz = 0; iz < vol.sizeZ(); iz++) {
                        for (int iy = 0; iy < vol.sizeY(); iy++) {
                            float got = buf.get(vol.indexUnchecked(ix, iy, iz));
                            float want = i16.sampleValue(ctx, vol.blockX(ix), vol.blockY(iy), vol.blockZ(iz));
                            check(Float.compare(got, want) == 0,
                                "sampleVolume mismatch at (" + ix + "," + iy + "," + iz + "): got=" + got + " want=" + want);
                        }
                    }
                }
            }

            // 5. Vanilla 26.4.1 DensityFunctionCompiler + SliceUniformAxes + minecraft:cache integration.
            DensityFunction sliced = new DfRewriteRule.SliceUniformAxes(DensityFunction.ALL_AXES).rewrite(i16);
            check(sliced.domainAxes() == (DensityFunction.AXIS_X | DensityFunction.AXIS_Z),
                "SliceUniformAxes preserves XZ domainAxes");
            DensityFunctionCompiler compiler = new DensityFunctionCompiler(null);
            DensitySampler compiled = compiler.getSampler(DensityFunctions.cache(i16));
            check(compiled.sampleValue(ctx, -1, 128, 0) == 320.0f, "compiled cached grid samples ( -1, 128, 0 ) = 320");
            check(compiled.sampleValue(ctx, -9, 128, 0) == -999.0f, "compiled cached grid samples outside = -999");

            // 6. Extra data layer precedence (layer 1 overrides layer 0).
            MarrowGridDensityFunction layered = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:layered.bin\",\"width\":2,\"height\":1}"
            )).getOrThrow();
            check(layered.sampleValue(ctx, 0, 0, 0) == 99.0f && layered.sampleValue(ctx, 1, 0, 0) == 100.0f,
                "extra data layer 1 overrides layer 0 grid");

            // 7. Codec round-trip + equals/hashCode (including different bytes with same spec).
            JsonElement encI16 = codec.encodeStart(JsonOps.INSTANCE, i16).getOrThrow();
            MarrowGridDensityFunction decI16 = codec.parse(JsonOps.INSTANCE, encI16).getOrThrow();
            check(i16.equals(decI16) && i16.hashCode() == decI16.hashCode(), "i16_le codec round-trip equals/hashCode");
            check(decI16.range().equals(i16.range()), "i16_le round-trip preserves range");
            JsonElement encU8 = codec.encodeStart(JsonOps.INSTANCE, u8).getOrThrow();
            MarrowGridDensityFunction decU8 = codec.parse(JsonOps.INSTANCE, encU8).getOrThrow();
            check(u8.equals(decU8) && u8.hashCode() == decU8.hashCode(), "default u8 codec round-trip equals/hashCode");
            JsonElement encNeg = codec.encodeStart(JsonOps.INSTANCE, negScaled).getOrThrow();
            MarrowGridDensityFunction decNeg = codec.parse(JsonOps.INSTANCE, encNeg).getOrThrow();
            check(negScaled.equals(decNeg), "scaled codec round-trip equals");

            VirtualPackV2 vpAlt = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountBinaryEntries(vpAlt, 0, List.of(
                Map.entry("data/mymod/marrow_worldgen/small.bin", new byte[] { 10, 21 })
            ));
            MarrowGridDensityFunction altSmall = MarrowGridDensityFunction.mapCodec(() -> vpAlt).codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":0.25,\"offset\":-3.0,\"outside\":0.0}"
                )).getOrThrow();
            check(!posScaled.equals(altSmall), "same spec with different grid bytes are not equal");

            // 8. Concurrent lock-free sampling across worker threads.
            int threads = 4;
            AtomicReference<Throwable> threadErr = new AtomicReference<>();
            Thread[] workers = new Thread[threads];
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                workers[t] = new Thread(() -> {
                    try {
                        for (int k = 0; k < 200; k++) {
                            int y = (tid * 37) + k - 64;
                            if (i16.sampleValue(ctx, -1, y, 0) != 320.0f
                                || i16.sampleValue(ctx, -8, y, -4) != -32768.0f
                                || i16.sampleValue(ctx, 4, y, 0) != -999.0f) {
                                throw new AssertionError("concurrent sample mismatch");
                            }
                        }
                    } catch (Throwable ex) {
                        threadErr.compareAndSet(null, ex);
                    }
                });
                workers[t].start();
            }
            for (Thread w : workers) {
                try {
                    w.join(10_000L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("interrupted waiting for worker", ie);
                }
            }
            check(threadErr.get() == null, "concurrent sampling succeeded: " + threadErr.get());
        }

        private static void testGridDensityFunctionValidationErrors() {
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountBinaryEntries(vp, 0, List.of(
                Map.entry("data/mymod/marrow_worldgen/small.bin", new byte[] { 10, 20 }),
                Map.entry("data/mymod/marrow_worldgen/empty.bin", new byte[0]),
                Map.entry("data/mymod/marrow_worldgen/pool_additions.json", "{}".getBytes(StandardCharsets.UTF_8))
            ));
            Codec<MarrowGridDensityFunction> codec = MarrowGridDensityFunction.mapCodec(() -> vp).codec();

            // Missing file names file, expected size, and actual 0 bytes.
            DataResult<MarrowGridDensityFunction> missing = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:world/nope.bin\",\"width\":4,\"height\":5,\"format\":\"i16_le\"}"
            ));
            String missingMsg = missing.error().map(DataResult.Error::message).orElse("");
            check(missing.isError() && missingMsg.contains("mymod:world/nope.bin")
                    && missingMsg.contains("40 bytes") && missingMsg.contains("0 bytes"),
                "missing file error names file + expected/actual sizes: " + missingMsg);

            // Active MAP_CODEC with no mounted adapter/VirtualPackV2 fails closed with file + sizes.
            DataResult<MarrowGridDensityFunction> noPack = MarrowGridDensityFunction.MAP_CODEC.codec().parse(
                JsonOps.INSTANCE, JsonParser.parseString("{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1}")
            );
            String noPackMsg = noPack.error().map(DataResult.Error::message).orElse("");
            check(noPack.isError() && noPackMsg.contains("mymod:small.bin")
                    && noPackMsg.contains("2 bytes") && noPackMsg.contains("0 bytes"),
                "unmounted MAP_CODEC error names file + expected/actual sizes: " + noPackMsg);

            // Wrong size (too short, too long, and 0-byte) names file + both sizes.
            DataResult<MarrowGridDensityFunction> tooShort = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":2}"
            ));
            String shortMsg = tooShort.error().map(DataResult.Error::message).orElse("");
            check(tooShort.isError() && shortMsg.contains("mymod:small.bin")
                    && shortMsg.contains("4 bytes") && shortMsg.contains("2 bytes"),
                "too-short error names file + 4 and 2 bytes: " + shortMsg);

            DataResult<MarrowGridDensityFunction> tooLong = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":1,\"height\":1}"
            ));
            String longMsg = tooLong.error().map(DataResult.Error::message).orElse("");
            check(tooLong.isError() && longMsg.contains("mymod:small.bin")
                    && longMsg.contains("1 bytes") && longMsg.contains("2 bytes"),
                "too-long error names file + 1 and 2 bytes: " + longMsg);

            DataResult<MarrowGridDensityFunction> emptyFile = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:empty.bin\",\"width\":1,\"height\":1,\"format\":\"i16_le\"}"
            ));
            String emptyMsg = emptyFile.error().map(DataResult.Error::message).orElse("");
            check(emptyFile.isError() && emptyMsg.contains("mymod:empty.bin")
                    && emptyMsg.contains("2 bytes") && emptyMsg.contains("0 bytes"),
                "empty-file error names file + 2 and 0 bytes: " + emptyMsg);

            // Dimension bounds, overflow / > 64 MiB, cell bounds, format, origin length, float overflow, traversal.
            String[] badJsons = {
                "{\"file\":\"mymod:small.bin\",\"width\":0,\"height\":1}",
                "{\"file\":\"mymod:small.bin\",\"width\":-2,\"height\":1}",
                "{\"file\":\"mymod:small.bin\",\"width\":1,\"height\":0}",
                "{\"file\":\"mymod:small.bin\",\"width\":1,\"height\":-5}",
                "{\"file\":\"mymod:small.bin\",\"width\":65537,\"height\":1}",
                "{\"file\":\"mymod:small.bin\",\"width\":1,\"height\":65537}",
                "{\"file\":\"mymod:small.bin\",\"width\":2147483647,\"height\":2147483647}",
                "{\"file\":\"mymod:small.bin\",\"width\":8193,\"height\":8192}",
                "{\"file\":\"mymod:small.bin\",\"width\":8192,\"height\":4097,\"format\":\"i16_le\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":65536,\"height\":65536,\"format\":\"i16_le\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"cell\":0}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"cell\":-1}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"cell\":65537}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"i16\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"i16_be\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"u16\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"U8\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[]}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[0]}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[0,0,0]}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"outside\":1e100}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"outside\":-1e100}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":1e38}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"offset\":1e100}",
                "{\"file\":\"mymod:../small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:a/../../small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:./small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:a//small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:/small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:small.bin/\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:.hidden.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:sub/.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:a..b/small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"a..b:small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\".bad:small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:pool_additions.json\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:small\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:small.dat\",\"width\":2,\"height\":1}"
            };
            for (String bad : badJsons) {
                DataResult<MarrowGridDensityFunction> res = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(bad));
                check(res.isError(), "rejected invalid marrow:grid JSON: " + bad);
            }

            // Non-finite doubles (NaN, +Infinity, -Infinity) via JavaOps for outside, scale, and offset.
            for (String field : new String[] { "outside", "scale", "offset" }) {
                for (double badVal : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("file", "mymod:small.bin");
                    map.put("width", Integer.valueOf(2));
                    map.put("height", Integer.valueOf(1));
                    map.put(field, Double.valueOf(badVal));
                    DataResult<MarrowGridDensityFunction> res = codec.parse(JavaOps.INSTANCE, map);
                    check(res.isError(), "rejected non-finite " + field + "=" + badVal);
                }
            }
        }

        private static void testGridDensityFunctionCompression() {
            // 3x2 u8 and 3x2 i16_le grids (same values as raw sampling tests).
            byte[] u8Raw = new byte[] { 0, 127, (byte) 128, (byte) 255, 10, 42 };
            byte[] i16Raw = new byte[] {
                0x00, (byte) 0x80,
                (byte) 0xC0, (byte) 0xFF,
                (byte) 0xFF, (byte) 0xFF,
                0x00, 0x00,
                0x40, 0x01,
                (byte) 0xFF, 0x7F
            };
            // High-ratio (> 25:1) 512x512 u8 grid (262,144 bytes, mostly 64 with a few peaks).
            byte[] bigRaw = new byte[512 * 512];
            Arrays.fill(bigRaw, (byte) 64);
            bigRaw[0] = 12;
            bigRaw[100 * 512 + 200] = (byte) 250;
            bigRaw[511 * 512 + 511] = (byte) 199;
            byte[] bigZlib = deflateBytes(bigRaw, false, null);
            check(bigRaw.length > bigZlib.length * 25,
                "high-ratio fixture exceeds 25:1 (raw=" + bigRaw.length + ", zlib=" + bigZlib.length + ")");

            byte[] u8Zlib = deflateBytes(u8Raw, false, null);
            byte[] i16Zlib = deflateBytes(i16Raw, false, null);
            byte[] u8RawDeflate = deflateBytes(u8Raw, true, null); // RFC 1951 (no zlib header/Adler-32)
            byte[] u8ShortZlib = deflateBytes(Arrays.copyOf(u8Raw, u8Raw.length - 1), false, null);
            byte[] u8LongRaw = Arrays.copyOf(u8Raw, u8Raw.length + 1);
            u8LongRaw[u8Raw.length] = 77;
            byte[] u8LongZlib = deflateBytes(u8LongRaw, false, null);
            // Truncated mid-stream and truncated 1 byte from Adler-32 trailer.
            byte[] u8TruncMid = Arrays.copyOf(u8Zlib, Math.max(1, u8Zlib.length / 2));
            byte[] u8TruncTrailer = Arrays.copyOf(u8Zlib, u8Zlib.length - 1);
            // Trailing garbage byte after valid zlib stream.
            byte[] u8Trailing = Arrays.copyOf(u8Zlib, u8Zlib.length + 1);
            u8Trailing[u8Zlib.length] = 0x00;
            // Bad Adler-32 (flip last byte of 4-byte trailer).
            byte[] u8BadAdler = u8Zlib.clone();
            u8BadAdler[u8BadAdler.length - 1] ^= 0x01;
            // Corrupt payload byte (inside DEFLATE body, preserving header).
            byte[] u8CorruptBody = u8Zlib.clone();
            u8CorruptBody[2] ^= (byte) 0xFF;
            // Preset dictionary zlib stream (FDICT=1).
            byte[] u8DictZlib = deflateBytes(u8Raw, false, new byte[] { 1, 2, 3, 4 });
            // Gzip (RFC 1952) stream (must be rejected; only RFC 1950 zlib is accepted).
            byte[] u8Gzip = gzipBytes(u8Raw);
            // Zip-bomb fixture: 4 MiB of zeros deflated to a few KiB, decoded against a tiny 4x4 (16 B) grid.
            byte[] bombZlib = deflateBytes(new byte[4 * 1024 * 1024], false, null);
            check(bombZlib.length < 16 * 1024, "bomb fixture is compact: " + bombZlib.length + " bytes");

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountBinaryEntries(vp, 0, List.of(
                Map.entry("data/mymod/marrow_worldgen/u8_raw.bin", u8Raw),
                Map.entry("data/mymod/marrow_worldgen/u8_z.bin", u8Zlib),
                Map.entry("data/mymod/marrow_worldgen/i16_z.bin", i16Zlib),
                Map.entry("data/mymod/marrow_worldgen/big_z.bin", bigZlib),
                Map.entry("data/mymod/marrow_worldgen/u8_rfc1951.bin", u8RawDeflate),
                Map.entry("data/mymod/marrow_worldgen/u8_gzip.bin", u8Gzip),
                Map.entry("data/mymod/marrow_worldgen/u8_short_z.bin", u8ShortZlib),
                Map.entry("data/mymod/marrow_worldgen/u8_long_z.bin", u8LongZlib),
                Map.entry("data/mymod/marrow_worldgen/u8_trunc_mid.bin", u8TruncMid),
                Map.entry("data/mymod/marrow_worldgen/u8_trunc_trailer.bin", u8TruncTrailer),
                Map.entry("data/mymod/marrow_worldgen/u8_trailing.bin", u8Trailing),
                Map.entry("data/mymod/marrow_worldgen/u8_bad_adler.bin", u8BadAdler),
                Map.entry("data/mymod/marrow_worldgen/u8_corrupt.bin", u8CorruptBody),
                Map.entry("data/mymod/marrow_worldgen/u8_dict.bin", u8DictZlib),
                Map.entry("data/mymod/marrow_worldgen/empty.bin", new byte[0]),
                Map.entry("data/mymod/marrow_worldgen/bomb_z.bin", bombZlib)
            ));
            Codec<MarrowGridDensityFunction> codec = MarrowGridDensityFunction.mapCodec(() -> vp).codec();
            SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;

            // 1. Default and explicit "none" are unchanged and omit "compression" when encoded.
            MarrowGridDensityFunction defNone = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:u8_raw.bin\",\"width\":3,\"height\":2}"
            )).getOrThrow();
            MarrowGridDensityFunction expNone = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:u8_raw.bin\",\"width\":3,\"height\":2,\"compression\":\"none\"}"
            )).getOrThrow();
            check(defNone.compression() == MarrowGridDensityFunction.Compression.NONE, "default compression is none");
            check(defNone.equals(expNone), "default and explicit compression=none are equal");
            JsonElement encNone = codec.encodeStart(JsonOps.INSTANCE, expNone).getOrThrow();
            check(!encNone.getAsJsonObject().has("compression"), "default compression=none omitted on encode");

            // 2. Deflate u8.
            MarrowGridDensityFunction u8 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:u8_z.bin\",\"width\":3,\"height\":2,\"compression\":\"deflate\"}"
            )).getOrThrow();
            check(u8.compression() == MarrowGridDensityFunction.Compression.DEFLATE, "compression is deflate");
            check(u8.range().equals(Interval.of(0.0f, 255.0f)), "deflate u8 range [0, 255]");
            check(u8.sampleValue(ctx, 0, 0, 0) == 0.0f
                    && u8.sampleValue(ctx, 2, 0, 0) == 128.0f
                    && u8.sampleValue(ctx, 0, 0, 1) == 255.0f
                    && u8.sampleValue(ctx, 2, 0, 1) == 42.0f,
                "deflate u8 samples match raw");

            // 3. Deflate i16_le with scale/offset/origin/cell + codec round-trip.
            MarrowGridDensityFunction i16 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:i16_z.bin\",\"width\":3,\"height\":2,\"format\":\"i16_le\","
                    + "\"compression\":\"deflate\",\"cell\":4,\"origin\":[-8,-4],\"outside\":-999.0}"
            )).getOrThrow();
            check(i16.range().equals(Interval.of(-32768.0f, 32767.0f)), "deflate i16_le range");
            check(i16.sampleValue(ctx, -8, 0, -4) == -32768.0f
                    && i16.sampleValue(ctx, -1, 0, -1) == -64.0f
                    && i16.sampleValue(ctx, -1, 0, 0) == 320.0f
                    && i16.sampleValue(ctx, 3, 0, 3) == 32767.0f
                    && i16.sampleValue(ctx, 4, 0, 0) == -999.0f,
                "deflate i16_le samples match raw");
            JsonElement encI16 = codec.encodeStart(JsonOps.INSTANCE, i16).getOrThrow();
            check("deflate".equals(encI16.getAsJsonObject().get("compression").getAsString()),
                "deflate compression encoded on round-trip");
            MarrowGridDensityFunction decI16 = codec.parse(JsonOps.INSTANCE, encI16).getOrThrow();
            check(i16.equals(decI16) && i16.hashCode() == decI16.hashCode(),
                "deflate i16_le codec round-trip equals/hashCode");

            // 4. High-ratio (> 25:1) 512x512 u8 grid inflates cleanly.
            MarrowGridDensityFunction big = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:big_z.bin\",\"width\":512,\"height\":512,\"compression\":\"deflate\",\"outside\":0}"
            )).getOrThrow();
            check(big.sampleValue(ctx, 0, 0, 0) == 12.0f
                    && big.sampleValue(ctx, 1, 0, 0) == 64.0f
                    && big.sampleValue(ctx, 200, 0, 100) == 250.0f
                    && big.sampleValue(ctx, 511, 0, 511) == 199.0f
                    && big.sampleValue(ctx, 512, 0, 0) == 0.0f,
                "high-ratio deflate grid samples accurately");
            check(big.range().equals(Interval.of(0.0f, 250.0f)), "high-ratio deflate grid range [0, 250]");

            // 5. Strict fail-closed error cases (each naming file, VFS path, and expected inflated size).
            String[][] badStreams = {
                { "mymod:u8_short_z.bin", "3", "2", "6", "5 bytes" },
                { "mymod:u8_long_z.bin", "3", "2", "6", "exceeds 6 bytes" },
                { "mymod:u8_trunc_mid.bin", "3", "2", "6", "truncated" },
                { "mymod:u8_trunc_trailer.bin", "3", "2", "6", "truncated" },
                { "mymod:u8_trailing.bin", "3", "2", "6", "1 trailing byte" },
                { "mymod:u8_bad_adler.bin", "3", "2", "6", "RFC 1950" },
                { "mymod:u8_corrupt.bin", "3", "2", "6", "RFC 1950" },
                { "mymod:u8_rfc1951.bin", "3", "2", "6", "RFC 1950" },
                { "mymod:u8_gzip.bin", "3", "2", "6", "RFC 1950" },
                { "mymod:u8_dict.bin", "3", "2", "6", "dictionary" },
                { "mymod:empty.bin", "3", "2", "6", "0 bytes" },
                { "mymod:bomb_z.bin", "4", "4", "16", "exceeds 16 bytes" }
            };
            for (String[] tc : badStreams) {
                String fileId = tc[0];
                String rel = fileId.substring(fileId.indexOf(':') + 1);
                String vfsKey = "data/mymod/marrow_worldgen/" + rel;
                String json = "{\"file\":\"" + fileId + "\",\"width\":" + tc[1]
                    + ",\"height\":" + tc[2] + ",\"compression\":\"deflate\"}";
                DataResult<MarrowGridDensityFunction> res = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
                String msg = res.error().map(DataResult.Error::message).orElse("");
                check(res.isError()
                        && msg.contains(fileId)
                        && msg.contains(vfsKey)
                        && msg.contains(tc[3])
                        && msg.contains(tc[4]),
                    "rejected " + fileId + " with clear error (want '" + tc[4] + "'): " + msg);
            }

            // Declared size > 64 MiB with deflate is rejected before allocating.
            DataResult<MarrowGridDensityFunction> overMax = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:bomb_z.bin\",\"width\":16384,\"height\":16384,\"compression\":\"deflate\"}"
            ));
            check(overMax.isError() && overMax.error().map(DataResult.Error::message).orElse("").contains("exceeds maximum"),
                "deflate grid exceeding 64 MiB declared size rejected before allocation");

            // Unknown compression names fail closed.
            for (String badComp : new String[] { "gzip", "zlib", "zstd", "lz4", "raw", "DEFLATE", "NONE", "" }) {
                String json = "{\"file\":\"mymod:u8_z.bin\",\"width\":3,\"height\":2,\"compression\":\"" + badComp + "\"}";
                DataResult<MarrowGridDensityFunction> res = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
                check(res.isError(), "rejected unknown compression '" + badComp + "'");
            }
        }

        private static byte[] deflateBytes(byte[] input, boolean nowrap, byte[] dict) {
            Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, nowrap);
            try {
                if (dict != null) {
                    deflater.setDictionary(dict);
                }
                deflater.setInput(input);
                deflater.finish();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                while (!deflater.finished()) {
                    int n = deflater.deflate(buf);
                    if (n > 0) {
                        out.write(buf, 0, n);
                    }
                }
                return out.toByteArray();
            } finally {
                deflater.end();
            }
        }

        private static byte[] gzipBytes(byte[] input) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
                gz.write(input);
            } catch (IOException e) {
                throw new AssertionError("unexpected GZIPOutputStream failure", e);
            }
            return out.toByteArray();
        }

        private static void testBiomeModifierAddSpawnsInjectionAndOrdering() {
            Mc264BiomeModifiers.reset();
            MappedRegistry<Biome> biomeReg = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());

            MobSpawnSettings plainsBase = new MobSpawnSettings.Builder()
                .addSpawn(EntityTypes.ZOMBIE, 90, 4, 4)
                .addSpawn(EntityTypes.SHEEP, 12, 4, 4)
                .addMobSpawnCost(EntityTypes.ENDERMAN, 0.12, 1.0)
                .build();
            Biome plains = new Biome.BiomeBuilder()
                .hasPrecipitation(true).temperature(0.8f).downfall(0.4f)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0x3F76E4).build())
                .setAttribute(EnvironmentAttributes.CAN_PILLAGER_PATROL_SPAWN, Boolean.FALSE)
                .mobSpawnSettings(plainsBase)
                .generationSettings(BiomeGenerationSettings.EMPTY)
                .build();
            Biome forest = makeSpawnBiome(new MobSpawnSettings.Builder()
                .addSpawn(EntityTypes.SPIDER, 100, 4, 4)
                .build());
            Biome mushroomFields = makeSpawnBiome(new MobSpawnSettings.Builder()
                .addSpawn(EntityTypes.BAT, 10, 8, 8)
                .build());
            Biome deepDark = makeSpawnBiome(new MobSpawnSettings.Builder()
                .noSpawns(MobCategory.MONSTER)
                .noSpawns(MobCategory.AMBIENT)
                .build());
            Biome theEnd = makeSpawnBiome(new MobSpawnSettings.Builder()
                .addSpawn(EntityTypes.ENDERMAN, 10, 4, 4)
                .build());
            Biome bareBiome = new Biome.BiomeBuilder()
                .hasPrecipitation(false).temperature(0.5f).downfall(0.0f)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0x3F76E4).build())
                .generationSettings(BiomeGenerationSettings.EMPTY)
                .build();
            Biome overrideBiome = new Biome.BiomeBuilder()
                .hasPrecipitation(false).temperature(0.5f).downfall(0.0f)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0x3F76E4).build())
                .setAttribute(EnvironmentAttributes.NATURAL_MOB_SPAWNS,
                    new MobSpawnSettings.Builder().addSpawn(EntityTypes.SKELETON, 20, 1, 2).build())
                .generationSettings(BiomeGenerationSettings.EMPTY)
                .build();

            Holder.Reference<Biome> hPlains = regBiome(biomeReg, "minecraft:plains", plains);
            Holder.Reference<Biome> hForest = regBiome(biomeReg, "minecraft:forest", forest);
            Holder.Reference<Biome> hMushroom = regBiome(biomeReg, "minecraft:mushroom_fields", mushroomFields);
            Holder.Reference<Biome> hDeepDark = regBiome(biomeReg, "minecraft:deep_dark", deepDark);
            Holder.Reference<Biome> hEnd = regBiome(biomeReg, "minecraft:the_end", theEnd);
            regBiome(biomeReg, "mymod:bare_biome", bareBiome);
            regBiome(biomeReg, "mymod:override_biome", overrideBiome);

            biomeReg.bindTags(Map.of(
                TagKey.create(Registries.BIOME, Identifier.parse("minecraft:is_overworld")),
                List.of(hPlains, hForest, hMushroom, hDeepDark),
                TagKey.create(Registries.BIOME, Identifier.parse("minecraft:is_end")),
                List.of(hEnd),
                TagKey.create(Registries.BIOME, Identifier.parse("mymod:no_default_monsters")),
                List.of(hMushroom, hDeepDark),
                TagKey.create(Registries.BIOME, Identifier.parse("mymod:empty_tag")),
                List.of()
            ));
            biomeReg.freeze();

            RegistryAccess access = makeAccessWithBiomes(biomeReg);

            // Mount modz before moda to verify ordering depends on (priority, layer, namespace, entry), not slot order.
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(vp, 0, "data/modz/marrow_worldgen/biome_modifiers.json", """
                {
                  "add_spawns": [
                    {
                      "type": "marrow:add_spawns",
                      "priority": 50,
                      "biomes": "#minecraft:is_overworld",
                      "exclude_biomes": "#mymod:no_default_monsters",
                      "category": "MONSTER",
                      "spawners": [
                        { "type": "minecraft:slime", "weight": 100, "min_count": 2, "max_count": 4 }
                      ]
                    },
                    {
                      "priority": 100,
                      "biomes": ["minecraft:plains"],
                      "exclude_biomes": [],
                      "category": "monster",
                      "spawners": [
                        { "type": "minecraft:husk", "weight": 15, "min_count": 1, "max_count": 1 }
                      ]
                    }
                  ]
                }
                """);
            mountEntries(vp, 1, List.of(
                Map.entry("data/moda/marrow_worldgen/biome_modifiers.json", """
                    {
                      "add_spawns": [
                        {
                          "priority": 100,
                          "biomes": "#minecraft:is_overworld",
                          "exclude_biomes": ["minecraft:mushroom_fields", "minecraft:deep_dark"],
                          "category": "monster",
                          "spawners": [
                            { "type": "minecraft:witch", "weight": 5, "min_count": 1, "max_count": 1 },
                            { "type": "minecraft:zombie", "weight": 90, "min_count": 4, "max_count": 4 }
                          ]
                        },
                        {
                          "biomes": "#minecraft:is_end",
                          "exclude_biomes": "#mymod:empty_tag",
                          "category": "monster",
                          "spawners": [
                            { "type": "minecraft:endermite", "weight": 10, "min_count": 2, "max_count": 4 }
                          ]
                        },
                        {
                          "biomes": "minecraft:plains",
                          "category": "creature",
                          "spawners": [
                            { "type": "minecraft:fox", "weight": 8, "min_count": 2, "max_count": 4 }
                          ]
                        },
                        {
                          "biomes": "minecraft:plains",
                          "category": "monster",
                          "config_key": "moda.extra_spawn",
                          "config_default": false,
                          "spawners": [
                            { "type": "minecraft:blaze", "weight": 10, "min_count": 1, "max_count": 1 }
                          ]
                        },
                        {
                          "biomes": "minecraft:plains",
                          "category": "monster",
                          "config_key": "moda.enabled_spawn",
                          "config_default": false,
                          "spawners": [
                            { "type": "minecraft:stray", "weight": 7, "min_count": 1, "max_count": 3 }
                          ]
                        },
                        {
                          "biomes": ["mymod:bare_biome", "mymod:override_biome"],
                          "category": "ambient",
                          "spawners": [
                            { "type": "minecraft:bat", "weight": 6, "min_count": 2, "max_count": 2 }
                          ]
                        },
                        {
                          "biomes": "minecraft:deep_dark",
                          "category": "creature",
                          "spawners": [
                            { "type": "minecraft:wolf", "weight": 3, "min_count": 1, "max_count": 2 }
                          ]
                        }
                      ]
                    }
                    """),
                Map.entry("marrow_layers/1/data/moda/marrow_worldgen/biome_modifiers.json", """
                    {
                      "add_spawns": [
                        {
                          "priority": 100,
                          "biomes": "minecraft:plains",
                          "category": "monster",
                          "spawners": [
                            { "type": "minecraft:bogged", "weight": 12, "min_count": 1, "max_count": 2 }
                          ]
                        }
                      ]
                    }
                    """),
                Map.entry("marrow_layers/2/data/modb/marrow_worldgen/biome_modifiers.json", """
                    {
                      "add_spawns": [
                        {
                          "priority": 10,
                          "biomes": "minecraft:plains",
                          "category": "monster",
                          "spawners": [
                            { "type": "minecraft:breeze", "weight": 4, "min_count": 1, "max_count": 1 }
                          ]
                        }
                      ]
                    }
                    """)
            ));

            Mc264WorldgenConfig cfg = Mc264WorldgenConfig.fromMap(Map.of("moda.enabled_spawn", "true"));
            HostDiagRing diag = new HostDiagRing();
            long epochBefore = Mc264BiomeRegions.featureEpoch();
            Mc264BiomeModifiers.ApplyResult res = Mc264BiomeModifiers.apply(access, 42L, vp, cfg, diag);

            check(res.biomesModified() == 6, "add_spawns: 6 biomes modified, got " + res.biomesModified());
            // plains: 6 monster (zombie deduped) + 1 creature; forest: 3 monster; end: 1; bare: 1; override: 1; deep_dark: 1
            check(res.spawnsAdded() == 14, "add_spawns: 14 spawns added, got " + res.spawnsAdded());
            check(res.disabled() == 1, "add_spawns: 1 config-disabled entry, got " + res.disabled());
            check(res.skipped() == 0, "add_spawns: 0 skipped, got " + res.skipped());
            check(Mc264BiomeRegions.featureEpoch() == epochBefore,
                "add_spawns: spawn-only modifiers do not bump featureEpoch");

            // Lifecycle.stable() preserved on registry and entries.
            check(biomeReg.registryLifecycle() == Lifecycle.stable(),
                "add_spawns: biome registry Lifecycle.stable() preserved");
            check(biomeReg.registrationInfo(hPlains.key()).orElseThrow().lifecycle() == Lifecycle.stable(),
                "add_spawns: plains RegistrationInfo Lifecycle.stable() preserved");

            // Verify plains merged order, IntProvider types, preserved spawn_cost, and unrelated attribute.
            EnvironmentAttributeMap plainsOrig = plains.getAttributes();
            EnvironmentAttributeMap plainsFiltered = Mc264BiomeModifiers.filterBiomeAttributes(plainsOrig, plains);
            check(plainsFiltered != plainsOrig, "add_spawns: plains attributes wrapped");
            check(Mc264BiomeModifiers.filterBiomeAttributes(plainsOrig, plains) == plainsFiltered,
                "add_spawns: filterBiomeAttributes returns cached map instance");
            check(Boolean.FALSE.equals(plainsFiltered.applyModifier(
                EnvironmentAttributes.CAN_PILLAGER_PATROL_SPAWN, Boolean.TRUE)),
                "add_spawns: unrelated biome attribute preserved");
            EnvironmentAttributeMap.Entry<MobSpawnSettings, ?> plainsEntry =
                plainsFiltered.get(EnvironmentAttributes.NATURAL_MOB_SPAWNS);
            check(plainsEntry != null && plainsEntry.modifier() == MobSpawnSettingsModifier.overlay(),
                "add_spawns: plains keeps overlay modifier");
            MobSpawnSettings plainsMerged =
                plainsFiltered.applyModifier(EnvironmentAttributes.NATURAL_MOB_SPAWNS, MobSpawnSettings.EMPTY);
            check(plainsMerged == plainsEntry.argument(),
                "add_spawns: overlay over EMPTY returns cached MobSpawnSettings directly");
            check(plainsMerged.getMobSpawnCost(EntityTypes.ENDERMAN) != null,
                "add_spawns: plains spawn_cost preserved");

            List<Weighted<MobSpawnSettings.SpawnerData>> pm = plainsMerged.getMobsToSpawn(MobCategory.MONSTER).unwrap();
            check(pm.size() == 7, "add_spawns: plains monster count=7, got " + pm.size());
            checkSpawner(pm.get(0), EntityTypes.ZOMBIE, 90, 4, 4, "plains[0] vanilla zombie");
            checkSpawner(pm.get(1), EntityTypes.BREEZE, 4, 1, 1, "plains[1] prio 10 layer 2 modb breeze");
            checkSpawner(pm.get(2), EntityTypes.SLIME, 100, 2, 4, "plains[2] prio 50 layer 0 modz slime");
            checkSpawner(pm.get(3), EntityTypes.WITCH, 5, 1, 1, "plains[3] prio 100 layer 0 moda witch");
            checkSpawner(pm.get(4), EntityTypes.STRAY, 7, 1, 3, "plains[4] prio 100 layer 0 moda stray");
            checkSpawner(pm.get(5), EntityTypes.HUSK, 15, 1, 1, "plains[5] prio 100 layer 0 modz husk");
            checkSpawner(pm.get(6), EntityTypes.BOGGED, 12, 1, 2, "plains[6] prio 100 layer 1 moda bogged");
            check(pm.get(1).value().count() instanceof ConstantInt, "add_spawns: min==max uses ConstantInt");
            check(pm.get(2).value().count() instanceof UniformInt, "add_spawns: min<max uses UniformInt");

            List<Weighted<MobSpawnSettings.SpawnerData>> pc = plainsMerged.getMobsToSpawn(MobCategory.CREATURE).unwrap();
            check(pc.size() == 2, "add_spawns: plains creature count=2");
            checkSpawner(pc.get(0), EntityTypes.SHEEP, 12, 4, 4, "plains creature[0] sheep");
            checkSpawner(pc.get(1), EntityTypes.FOX, 8, 2, 4, "plains creature[1] fox");

            // Verify CODEC encodes cleanly and NETWORK_CODEC strips non-syncable NATURAL_MOB_SPAWNS.
            DataResult<JsonElement> fullEnc = EnvironmentAttributeMap.CODEC.encodeStart(JsonOps.INSTANCE, plainsFiltered);
            check(fullEnc.result().isPresent(), "add_spawns: EnvironmentAttributeMap.CODEC encodes merged map");
            DataResult<JsonElement> netEnc =
                EnvironmentAttributeMap.NETWORK_CODEC.encodeStart(JsonOps.INSTANCE, plainsFiltered);
            check(netEnc.result().isPresent()
                && !netEnc.result().get().getAsJsonObject().has("minecraft:gameplay/natural_mob_spawns"),
                "add_spawns: NETWORK_CODEC omits non-syncable natural_mob_spawns");

            // Forest got slime, witch, and zombie (not deduped on forest).
            MobSpawnSettings forestMerged = Mc264BiomeModifiers.filterBiomeAttributes(forest.getAttributes(), forest)
                .applyModifier(EnvironmentAttributes.NATURAL_MOB_SPAWNS, MobSpawnSettings.EMPTY);
            List<Weighted<MobSpawnSettings.SpawnerData>> fm = forestMerged.getMobsToSpawn(MobCategory.MONSTER).unwrap();
            check(fm.size() == 4, "add_spawns: forest monster count=4, got " + fm.size());
            checkSpawner(fm.get(0), EntityTypes.SPIDER, 100, 4, 4, "forest[0] spider");
            checkSpawner(fm.get(1), EntityTypes.SLIME, 100, 2, 4, "forest[1] slime");
            checkSpawner(fm.get(2), EntityTypes.WITCH, 5, 1, 1, "forest[2] witch");
            checkSpawner(fm.get(3), EntityTypes.ZOMBIE, 90, 4, 4, "forest[3] zombie");

            // Mushroom fields excluded and untouched.
            check(Mc264BiomeModifiers.filterBiomeAttributes(mushroomFields.getAttributes(), mushroomFields)
                == mushroomFields.getAttributes(), "add_spawns: mushroom_fields untouched");

            // Deep dark got creature wolf while preserving explicitly-empty MONSTER and AMBIENT categories.
            MobSpawnSettings ddMerged = Mc264BiomeModifiers.filterBiomeAttributes(deepDark.getAttributes(), deepDark)
                .applyModifier(EnvironmentAttributes.NATURAL_MOB_SPAWNS, MobSpawnSettings.EMPTY);
            check(ddMerged.definedCategories().contains(MobCategory.MONSTER)
                && ddMerged.getMobsToSpawn(MobCategory.MONSTER).isEmpty(),
                "add_spawns: deep_dark keeps explicit empty MONSTER");
            check(ddMerged.definedCategories().contains(MobCategory.AMBIENT)
                && ddMerged.getMobsToSpawn(MobCategory.AMBIENT).isEmpty(),
                "add_spawns: deep_dark keeps explicit empty AMBIENT");
            check(ddMerged.getMobsInCategory(MobCategory.WATER_CREATURE) == null,
                "add_spawns: deep_dark leaves undefined category undefined");
            check(ddMerged.getMobsToSpawn(MobCategory.CREATURE).unwrap().size() == 1,
                "add_spawns: deep_dark gained creature wolf");

            // The End got endermite.
            MobSpawnSettings endMerged = Mc264BiomeModifiers.filterBiomeAttributes(theEnd.getAttributes(), theEnd)
                .applyModifier(EnvironmentAttributes.NATURAL_MOB_SPAWNS, MobSpawnSettings.EMPTY);
            check(endMerged.getMobsToSpawn(MobCategory.MONSTER).unwrap().size() == 2, "add_spawns: end monster count=2");
            checkSpawner(endMerged.getMobsToSpawn(MobCategory.MONSTER).unwrap().get(1),
                EntityTypes.ENDERMITE, 10, 2, 4, "end[1] endermite");

            // Bare biome gained overlay NATURAL_MOB_SPAWNS; override biome preserved AttributeModifier.override().
            EnvironmentAttributeMap bareFiltered =
                Mc264BiomeModifiers.filterBiomeAttributes(bareBiome.getAttributes(), bareBiome);
            EnvironmentAttributeMap.Entry<MobSpawnSettings, ?> bareEntry =
                bareFiltered.get(EnvironmentAttributes.NATURAL_MOB_SPAWNS);
            check(bareEntry != null && bareEntry.modifier() == MobSpawnSettingsModifier.overlay(),
                "add_spawns: bare biome gets overlay modifier");
            check(bareFiltered.applyModifier(EnvironmentAttributes.NATURAL_MOB_SPAWNS, MobSpawnSettings.EMPTY)
                .getMobsToSpawn(MobCategory.AMBIENT).unwrap().size() == 1,
                "add_spawns: bare biome gets bat");

            EnvironmentAttributeMap ovFiltered =
                Mc264BiomeModifiers.filterBiomeAttributes(overrideBiome.getAttributes(), overrideBiome);
            EnvironmentAttributeMap.Entry<MobSpawnSettings, ?> ovEntry =
                ovFiltered.get(EnvironmentAttributes.NATURAL_MOB_SPAWNS);
            check(ovEntry != null && ovEntry.modifier() == AttributeModifier.<MobSpawnSettings>override(),
                "add_spawns: override biome preserves override modifier");
            MobSpawnSettings ovMerged = ovFiltered.applyModifier(EnvironmentAttributes.NATURAL_MOB_SPAWNS, plainsBase);
            check(ovMerged.getMobsToSpawn(MobCategory.CREATURE).isEmpty()
                && ovMerged.getMobsToSpawn(MobCategory.MONSTER).unwrap().size() == 1
                && ovMerged.getMobsToSpawn(MobCategory.AMBIENT).unwrap().size() == 1,
                "add_spawns: override biome still overrides base and appends bat");

            // Idempotent re-apply on same RegistryAccess; null-safe; reset restores original unmutated map.
            Mc264BiomeModifiers.ApplyResult repeat = Mc264BiomeModifiers.apply(access, 42L, vp, cfg, diag);
            check(repeat.spawnsAdded() == 0 && repeat.biomesModified() == 0, "add_spawns: repeat apply is idempotent");
            check(Mc264BiomeModifiers.filterBiomeAttributes(plainsOrig, null) == plainsOrig,
                "add_spawns: null biome returns original");
            Mc264BiomeModifiers.reset();
            check(Mc264BiomeModifiers.filterBiomeAttributes(plainsOrig, plains) == plainsOrig,
                "add_spawns: reset clears snapshot");
            check(plainsOrig.applyModifier(EnvironmentAttributes.NATURAL_MOB_SPAWNS, MobSpawnSettings.EMPTY)
                .getMobsToSpawn(MobCategory.MONSTER).unwrap().size() == 1,
                "add_spawns: original Biome attributes never mutated");

            // Extra-layer-only pack (empty layer 0) + wildcard "*" with exclude_biomes.
            VirtualPackV2 layerOnly = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(layerOnly, 0, "marrow_layers/1/data/only/marrow_worldgen/biome_modifiers.json", """
                {
                  "add_spawns": [
                    {
                      "biomes": "*",
                      "exclude_biomes": ["minecraft:mushroom_fields"],
                      "category": "ambient",
                      "spawners": [
                        { "type": "minecraft:bat", "weight": 3, "min_count": 1, "max_count": 2 }
                      ]
                    }
                  ]
                }
                """);
            Mc264BiomeModifiers.ApplyResult loRes =
                Mc264BiomeModifiers.apply(access, 42L, layerOnly, Mc264WorldgenConfig.EMPTY, diag);
            check(loRes.biomesModified() == 6 && loRes.spawnsAdded() == 6,
                "add_spawns: layer-1-only wildcard excludes mushroom_fields (got " + loRes + ")");
            check(Mc264BiomeModifiers.filterBiomeAttributes(mushroomFields.getAttributes(), mushroomFields)
                == mushroomFields.getAttributes(), "add_spawns: wildcard excluded mushroom_fields");
            Mc264BiomeModifiers.reset();
        }

        private static void testBiomeModifierAddSpawnsFailClosedAndBounds() {
            Mc264BiomeModifiers.reset();
            check(!Mc264BiomeModifiers.isAllowedNaturalSpawnEntity(null), "i914: null entity rejected");
            check(!Mc264BiomeModifiers.isAllowedNaturalSpawnEntity(EntityTypes.PLAYER), "i914: player rejected");
            check(!Mc264BiomeModifiers.isAllowedNaturalSpawnEntity(EntityTypes.FISHING_BOBBER),
                "i914: non-summonable fishing_bobber rejected");
            check(!Mc264BiomeModifiers.isAllowedNaturalSpawnEntity(EntityTypes.ARMOR_STAND),
                "i914: MISC armor_stand rejected");
            check(!Mc264BiomeModifiers.isAllowedNaturalSpawnEntity(EntityTypes.ITEM), "i914: MISC item rejected");
            check(!Mc264BiomeModifiers.isAllowedNaturalSpawnEntity(EntityTypes.COMMAND_BLOCK_MINECART),
                "i914: command_block_minecart rejected");
            check(!Mc264BiomeModifiers.isAllowedNaturalSpawnEntity(EntityTypes.SPAWNER_MINECART),
                "i914: spawner_minecart rejected");
            check(Mc264BiomeModifiers.isAllowedNaturalSpawnEntity(EntityTypes.SLIME), "i914: slime allowed");

            MappedRegistry<Biome> biomeReg = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
            Biome plains = makeSpawnBiome(MobSpawnSettings.EMPTY);
            Biome heavy = makeSpawnBiome(new MobSpawnSettings.Builder()
                .addSpawn(EntityTypes.ZOMBIE, Integer.MAX_VALUE - 5, 1, 1)
                .build());
            Holder.Reference<Biome> hPlains = regBiome(biomeReg, "minecraft:plains", plains);
            regBiome(biomeReg, "mymod:heavy", heavy);
            biomeReg.bindTags(Map.of(
                TagKey.create(Registries.BIOME, Identifier.parse("minecraft:is_overworld")),
                List.of(hPlains),
                TagKey.create(Registries.BIOME, Identifier.parse("mymod:empty_tag")),
                List.of()
            ));
            biomeReg.freeze();
            RegistryAccess access = makeAccessWithBiomes(biomeReg);

            String okSp = "[{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":1,\"max_count\":2}]";
            StringBuilder tooManySp = new StringBuilder("[");
            for (int i = 0; i <= Mc264BiomeModifiers.MAX_SPAWNERS_PER_ENTRY; i++) {
                if (i > 0) tooManySp.append(',');
                tooManySp.append("{\"type\":\"minecraft:creeper\",\"weight\":").append(i + 1)
                    .append(",\"min_count\":1,\"max_count\":1}");
            }
            tooManySp.append(']');

            String[] badEntries = new String[] {
                "\"not_an_object\"",
                "42",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + ",\"spawn_cost\":{}}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + ",\"neoforge:conditions\":[]}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + ",\"forge:conditions\":[]}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + ",\"fabric:load_conditions\":[]}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + ",\"quilt:load_conditions\":[]}",
                "{\"type\":\"neoforge:add_spawns\",\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"type\":\"marrow:remove_spawns\",\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"type\":123,\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"type\":null,\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"priority\":1.5,\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"priority\":\"10\",\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"optional\":\"true\",\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"config_key\":5,\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"config_default\":\"no\",\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"invert\":1,\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"category\":null,\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"category\":123,\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"bogus\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"misc\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"MISC\",\"spawners\":" + okSp + "}",
                "{\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":null,\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":[],\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":[123],\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"#\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\":plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"Bad:Id\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"neoforge:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"#neoforge:is_overworld\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"#forge:is_plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"#fabric:x\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"#quilt:x\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:does_not_exist\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"#minecraft:does_not_exist\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":[\"minecraft:plains\",\"minecraft:does_not_exist\"],\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":[\"*\",\"neoforge:bad\"],\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"#mymod:empty_tag\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"exclude_biomes\":null,\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"exclude_biomes\":\"*\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"exclude_biomes\":[\"#neoforge:no_default_monsters\"],\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"exclude_biomes\":[\"#minecraft:missing_excl\"],\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"exclude_biomes\":[\"#minecraft:missing_excl\"],\"optional\":true,\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"exclude_biomes\":[\"minecraft:missing_excl\"],\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"exclude_biomes\":[42],\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"exclude_biomes\":\"\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"exclude_biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"monster\"}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":{}}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":[]}",
                "{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + tooManySp + "}"
            };

            String[] badSpawners = new String[] {
                "\"bad\"",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"minCount\":1,\"maxCount\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":1,\"max_count\":2,\"spawn_cost\":{}}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":1,\"max_count\":2,\"forge:x\":true}",
                "{\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\":zombie\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"neoforge:mob\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"forge:mob\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"fabric:mob\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"quilt:mob\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"mymod:no_such_mob\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:player\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:fishing_bobber\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:armor_stand\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:item\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:command_block_minecart\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:spawner_minecart\",\"weight\":10,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":0,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":-5,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":1.5,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10.0,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":1e2,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":\"10\",\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":1000001,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":2147483648,\"min_count\":1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":1}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":0,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":-1,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":65,\"max_count\":65}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":1.5,\"max_count\":2}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":1,\"max_count\":0}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":1,\"max_count\":65}",
                "{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":4,\"max_count\":2}"
            };

            StringBuilder mixed = new StringBuilder("{\"add_spawns\":[");
            for (String be : badEntries) {
                mixed.append(be).append(',');
            }
            mixed.append("{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":[");
            for (String bs : badSpawners) {
                mixed.append(bs).append(',');
            }
            // Single valid sibling spawner at exact max weight and max group count boundary.
            mixed.append("{\"type\":\"minecraft:slime\",\"weight\":1000000,\"min_count\":64,\"max_count\":64}");
            mixed.append("]},");
            // Total-weight overflow guard on mymod:heavy (base = Integer.MAX_VALUE - 5): +10 rejected, +5 accepted.
            mixed.append("{\"biomes\":\"mymod:heavy\",\"category\":\"monster\",\"spawners\":[")
                .append("{\"type\":\"minecraft:creeper\",\"weight\":10,\"min_count\":1,\"max_count\":1},")
                .append("{\"type\":\"minecraft:slime\",\"weight\":5,\"min_count\":1,\"max_count\":1}")
                .append("]}]}");

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountEntries(vp, 0, List.of(
                Map.entry("data/badjson/marrow_worldgen/biome_modifiers.json", "{bad"),
                Map.entry("data/notarr/marrow_worldgen/biome_modifiers.json", "{\"add_spawns\":{}}"),
                Map.entry("data/rootcond/marrow_worldgen/biome_modifiers.json",
                    "{\"neoforge:conditions\":[],\"add_spawns\":[{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}]}"),
                Map.entry("data/rootfab/marrow_worldgen/biome_modifiers.json",
                    "{\"fabric:load_conditions\":[],\"add_spawns\":[{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}]}"),
                Map.entry("data/fabric/marrow_worldgen/biome_modifiers.json",
                    "{\"add_spawns\":[{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}]}"),
                Map.entry("data/quilt/marrow_worldgen/biome_modifiers.json",
                    "{\"add_spawns\":[{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":" + okSp + "}]}"),
                Map.entry("data/mixed/marrow_worldgen/biome_modifiers.json", mixed.toString())
            ));

            HostDiagRing diag = new HostDiagRing(512, 0L);
            Mc264BiomeModifiers.ApplyResult res =
                Mc264BiomeModifiers.apply(access, 7L, vp, Mc264WorldgenConfig.EMPTY, diag);
            check(res.spawnsAdded() == 2, "i914 fail-closed: only 2 valid spawns added, got " + res.spawnsAdded());
            int expectedSkipped = 4 + badEntries.length + badSpawners.length + 1; // 4 bad files + entries + spawners + 1 overflow
            check(res.skipped() == expectedSkipped,
                "i914 fail-closed: expected skipped=" + expectedSkipped + ", got " + res.skipped());
            check(diag.snapshot().stream().anyMatch(e -> "WG_BMOD_INVALID".equals(e.code())),
                "i914 fail-closed: emitted WG_BMOD_INVALID warnings");
            check(diag.snapshot().stream().anyMatch(e -> "WG_BMOD_MISSING".equals(e.code())),
                "i914 fail-closed: emitted WG_BMOD_MISSING warnings");

            List<Weighted<MobSpawnSettings.SpawnerData>> pm =
                Mc264BiomeModifiers.filterBiomeAttributes(plains.getAttributes(), plains)
                    .applyModifier(EnvironmentAttributes.NATURAL_MOB_SPAWNS, MobSpawnSettings.EMPTY)
                    .getMobsToSpawn(MobCategory.MONSTER).unwrap();
            check(pm.size() == 1, "i914 fail-closed: plains has only 1 valid spawner (no pig fallback), got " + pm.size());
            checkSpawner(pm.get(0), EntityTypes.SLIME, 1_000_000, 64, 64, "plains boundary slime");

            List<Weighted<MobSpawnSettings.SpawnerData>> hm =
                Mc264BiomeModifiers.filterBiomeAttributes(heavy.getAttributes(), heavy)
                    .applyModifier(EnvironmentAttributes.NATURAL_MOB_SPAWNS, MobSpawnSettings.EMPTY)
                    .getMobsToSpawn(MobCategory.MONSTER).unwrap();
            check(hm.size() == 2, "i914 overflow: heavy has base zombie + weight-5 slime, got " + hm.size());
            checkSpawner(hm.get(1), EntityTypes.SLIME, 5, 1, 1, "heavy exact MAX_VALUE fit");

            // optional: true skips missing biome/entity quietly, but still rejects loader-namespaced and player with WARN.
            Mc264BiomeModifiers.reset();
            VirtualPackV2 optVp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(optVp, 0, "data/opt/marrow_worldgen/biome_modifiers.json", """
                {
                  "add_spawns": [
                    {
                      "optional": true,
                      "biomes": ["minecraft:plains", "othermod:missing_biome"],
                      "category": "monster",
                      "spawners": [
                        { "type": "othermod:missing_mob", "weight": 5, "min_count": 1, "max_count": 1 },
                        { "type": "minecraft:player", "weight": 5, "min_count": 1, "max_count": 1 },
                        { "type": "neoforge:mob", "weight": 5, "min_count": 1, "max_count": 1 },
                        { "type": "minecraft:witch", "weight": 5, "min_count": 1, "max_count": 1 }
                      ]
                    }
                  ]
                }
                """);
            HostDiagRing optDiag = new HostDiagRing(64, 0L);
            Mc264BiomeModifiers.ApplyResult optRes =
                Mc264BiomeModifiers.apply(access, 7L, optVp, Mc264WorldgenConfig.EMPTY, optDiag);
            check(optRes.spawnsAdded() == 1 && optRes.skipped() == 3,
                "i914 optional: 1 added, 3 skipped (got " + optRes + ")");
            check(optDiag.snapshot().stream().noneMatch(e -> "WG_BMOD_MISSING".equals(e.code())),
                "i914 optional: no WG_BMOD_MISSING emitted");
            check(optDiag.snapshot().stream().filter(e -> "WG_BMOD_INVALID".equals(e.code())).count() == 2,
                "i914 optional: player and neoforge:mob still emit WG_BMOD_INVALID");

            // Per-(biome, category) cap of MAX_SPAWNERS_PER_BIOME_CATEGORY (512) across 3 entries of 200 distinct weights.
            Mc264BiomeModifiers.reset();
            StringBuilder capJson = new StringBuilder("{\"add_spawns\":[");
            for (int batch = 0; batch < 3; batch++) {
                if (batch > 0) capJson.append(',');
                capJson.append("{\"biomes\":\"minecraft:plains\",\"category\":\"monster\",\"spawners\":[");
                for (int j = 0; j < 200; j++) {
                    if (j > 0) capJson.append(',');
                    int w = batch * 200 + j + 1;
                    capJson.append("{\"type\":\"minecraft:slime\",\"weight\":").append(w)
                        .append(",\"min_count\":1,\"max_count\":1}");
                }
                capJson.append("]}");
            }
            capJson.append("]}");
            VirtualPackV2 capVp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(capVp, 0, "data/cap/marrow_worldgen/biome_modifiers.json", capJson.toString());
            Mc264BiomeModifiers.ApplyResult capRes =
                Mc264BiomeModifiers.apply(access, 7L, capVp, Mc264WorldgenConfig.EMPTY, null);
            check(capRes.spawnsAdded() == Mc264BiomeModifiers.MAX_SPAWNERS_PER_BIOME_CATEGORY
                && capRes.skipped() == 600 - Mc264BiomeModifiers.MAX_SPAWNERS_PER_BIOME_CATEGORY,
                "i914 cap: capped at 512 with 88 skipped (got " + capRes + ")");
            Mc264BiomeModifiers.reset();
        }

        private static void checkSpawner(
            Weighted<MobSpawnSettings.SpawnerData> actual,
            EntityType<?> type,
            int weight,
            int minCount,
            int maxCount,
            String label
        ) {
            check(actual.value().type() == type
                && actual.weight() == weight
                && actual.value().count().minInclusive() == minCount
                && actual.value().count().maxInclusive() == maxCount,
                label + ": got " + actual);
        }

        private static Biome makeSpawnBiome(MobSpawnSettings spawns) {
            return new Biome.BiomeBuilder()
                .hasPrecipitation(true).temperature(0.6f).downfall(0.6f)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0x3F76E4).build())
                .mobSpawnSettings(spawns)
                .generationSettings(BiomeGenerationSettings.EMPTY)
                .build();
        }

        private static Holder.Reference<Biome> regBiome(MappedRegistry<Biome> reg, String id, Biome biome) {
            return reg.register(ResourceKey.create(Registries.BIOME, Identifier.parse(id)), biome, RegistrationInfo.BUILT_IN);
        }

        private static RegistryAccess makeAccessWithBiomes(MappedRegistry<Biome> biomeReg) {
            List<Registry<?>> all = new ArrayList<>();
            for (Registry<?> r : BuiltInRegistries.REGISTRY) {
                all.add(r);
            }
            all.add(biomeReg);
            return new RegistryAccess.ImmutableRegistryAccess(all);
        }

        private static void mountBinaryEntries(VirtualPackV2 vp, int slot, List<Map.Entry<String, byte[]>> raw) {
            record E(byte[] path, long hash, byte[] data) {}
            List<E> sorted = new ArrayList<>(raw.size());
            for (Map.Entry<String, byte[]> kv : raw) {
                byte[] p = kv.getKey().getBytes(StandardCharsets.UTF_8);
                sorted.add(new E(p, Xxh64.hash(p, 0, p.length, 0L), kv.getValue()));
            }
            sorted.sort((a, b) -> Long.compareUnsigned(a.hash(), b.hash()));
            int n = sorted.size();
            byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
            ByteArrayOutputStream arena = new ByteArrayOutputStream();
            for (int i = 0; i < n; i++) {
                E e = sorted.get(i);
                int pOff = arena.size();
                arena.writeBytes(e.path());
                int dOff = arena.size();
                arena.writeBytes(e.data());
                bb.putLong(i * 8, e.hash());
                bb.putInt(8 * n + i * 4, pOff);
                bb.putInt(12 * n + i * 4, e.path().length);
                bb.putLong(16 * n + i * 8, dOff);
                bb.putInt(24 * n + i * 4, e.data().length);
                bb.putInt(28 * n + i * 4, 0);
            }
            vp.mountSlot(slot, vfs, arena.toByteArray());
        }

        private static void mountEntries(VirtualPackV2 vp, int slot, List<Map.Entry<String, String>> raw) {
            record E(byte[] path, long hash, byte[] data) {}
            List<E> sorted = new ArrayList<>(raw.size());
            for (Map.Entry<String, String> kv : raw) {
                byte[] p = kv.getKey().getBytes(StandardCharsets.UTF_8);
                byte[] d = kv.getValue().getBytes(StandardCharsets.UTF_8);
                sorted.add(new E(p, Xxh64.hash(p, 0, p.length, 0L), d));
            }
            sorted.sort((a, b) -> Long.compareUnsigned(a.hash(), b.hash()));
            int n = sorted.size();
            byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
            ByteArrayOutputStream arena = new ByteArrayOutputStream();
            for (int i = 0; i < n; i++) {
                E e = sorted.get(i);
                int pOff = arena.size();
                arena.writeBytes(e.path());
                int dOff = arena.size();
                arena.writeBytes(e.data());
                bb.putLong(i * 8, e.hash());
                bb.putInt(8 * n + i * 4, pOff);
                bb.putInt(12 * n + i * 4, e.path().length);
                bb.putLong(16 * n + i * 8, dOff);
                bb.putInt(24 * n + i * 4, e.data().length);
                bb.putInt(28 * n + i * 4, 0);
            }
            vp.mountSlot(slot, vfs, arena.toByteArray());
        }

        private static PoolElementStructurePiece makePiece(StructurePoolElement el) {
            return new PoolElementStructurePiece(
                null, el, BlockPos.ZERO, 0, Rotation.NONE,
                new BoundingBox(0, 0, 0, 1, 1, 1), LiquidSettings.APPLY_WATERLOGGING);
        }

        private static void mountSingle(VirtualPackV2 vp, int slot, String path, String content) {
            byte[] p = path.getBytes(StandardCharsets.UTF_8);
            byte[] d = content.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream arena = new ByteArrayOutputStream();
            arena.write(p, 0, p.length);
            arena.write(d, 0, d.length);
            while ((arena.size() & 63) != 0) {
                arena.write(0);
            }
            byte[] vfs = new byte[VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
            bb.putLong(0, Xxh64.hash(p, 0, p.length, 0L));
            bb.putInt(8, 0);
            bb.putInt(12, p.length);
            bb.putLong(16, p.length);
            bb.putInt(24, d.length);
            bb.putInt(28, 0);
            vp.mountSlot(slot, vfs, arena.toByteArray());
        }

        private static Biome makeTestBiome(int waterColor) {
            return new Biome.BiomeBuilder()
                .hasPrecipitation(false)
                .temperature(0.5f)
                .downfall(0.5f)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(waterColor).build())
                .mobSpawnSettings(net.minecraft.world.level.biome.MobSpawnSettings.EMPTY)
                .generationSettings(BiomeGenerationSettings.EMPTY)
                .build();
        }

        private static <T> void assertPackedEqual(
            net.minecraft.world.level.chunk.PalettedContainerRO.PackedData<T> expected,
            net.minecraft.world.level.chunk.PalettedContainerRO.PackedData<T> actual,
            String label
        ) {
            check(actual != null, label + ": actual non-null");
            check(expected.bitsPerEntry() == actual.bitsPerEntry(),
                label + ": bitsPerEntry " + expected.bitsPerEntry() + " vs " + actual.bitsPerEntry());
            List<T> ep = expected.paletteEntries();
            List<T> ap = actual.paletteEntries();
            check(ep.size() == ap.size(), label + ": palette size " + ep.size() + " vs " + ap.size());
            for (int i = 0; i < ep.size(); i++) {
                check(ep.get(i) == ap.get(i), label + ": palette[" + i + "] identity match");
            }
            check(expected.storage().isPresent() == actual.storage().isPresent(),
                label + ": storage presence match");
            if (expected.storage().isPresent()) {
                long[] el = expected.storage().get().toArray();
                long[] al = actual.storage().get().toArray();
                check(Arrays.equals(el, al), label + ": packed long[] exact match");
            }
        }

        private static void testWorldgenAccelBiomeSnapshotParity() {
            boolean orig = WorldgenAccelState.worldgenAccel;
            try {
                // Build 300 distinct Holder<Biome> entries in an IdMapper.
                net.minecraft.core.IdMapper<Holder<Biome>> biomeMap = new net.minecraft.core.IdMapper<>(300);
                List<Holder<Biome>> holders = new ArrayList<>(300);
                for (int i = 0; i < 300; i++) {
                    Holder<Biome> h = Holder.direct(makeTestBiome(0x100000 + i));
                    biomeMap.add(h);
                    holders.add(h);
                }
                net.minecraft.world.level.chunk.Strategy<net.minecraft.world.level.block.state.BlockState> blockStrat =
                    net.minecraft.world.level.chunk.Strategy.createForBlockStates(
                        net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY);
                net.minecraft.world.level.chunk.Strategy<Holder<Biome>> noiseStrat =
                    net.minecraft.world.level.chunk.Strategy.createForNoiseBiomes(biomeMap);
                net.minecraft.world.level.chunk.Strategy<Holder<Biome>> biomeStrat =
                    net.minecraft.world.level.chunk.Strategy.createForBiomes(biomeMap);
                net.minecraft.world.level.chunk.PalettedContainerFactory factory =
                    new net.minecraft.world.level.chunk.PalettedContainerFactory(
                        blockStrat,
                        net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),
                        null,
                        holders.get(0),
                        noiseStrat,
                        null,
                        biomeStrat,
                        null);

                // Default-off bypass.
                WorldgenAccelState.worldgenAccel = false;
                net.minecraft.world.level.ChunkPos pos0 = new net.minecraft.world.level.ChunkPos(-3, 5);
                net.minecraft.world.level.LevelHeightAccessor h8 =
                    net.minecraft.world.level.LevelHeightAccessor.create(-64, 128);
                net.minecraft.world.level.chunk.ProtoChunk bypassChunk =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h8, factory, null);
                check(!WorldgenAccelRuntime.tryFillChunkBiomes(bypassChunk, (x, y, z) -> holders.get(0), null),
                    "tryFillChunkBiomes bypasses when disabled");

                WorldgenAccelState.worldgenAccel = true;
                long seed = net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(-2295477193889152579L);

                // 1. 254-section tall chunk with uniform deep/sky, repeated mixed slices, and distinct margins.
                net.minecraft.world.level.LevelHeightAccessor h254 =
                    net.minecraft.world.level.LevelHeightAccessor.create(-2032, 254 * 16);
                net.minecraft.world.level.ChunkPos tallPos = new net.minecraft.world.level.ChunkPos(-643, 583);
                net.minecraft.world.level.chunk.ProtoChunk tallVanilla =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        tallPos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h254, factory, null);
                net.minecraft.world.level.chunk.ProtoChunk tallCompact =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        tallPos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h254, factory, null);
                int minQY = net.minecraft.core.QuartPos.fromSection(h254.getMinSectionY()) - 1;
                int ySize254 = 254 * 4 + 2;
                int maxQY = minQY + ySize254 - 1;
                java.util.concurrent.atomic.AtomicInteger calls254 = new java.util.concurrent.atomic.AtomicInteger();
                java.util.concurrent.atomic.AtomicInteger seenMinY = new java.util.concurrent.atomic.AtomicInteger(Integer.MAX_VALUE);
                java.util.concurrent.atomic.AtomicInteger seenMaxY = new java.util.concurrent.atomic.AtomicInteger(Integer.MIN_VALUE);
                net.minecraft.world.level.biome.NoiseBiomeResolver tallResolver = (qx, qy, qz) -> {
                    calls254.incrementAndGet();
                    seenMinY.accumulateAndGet(qy, Math::min);
                    seenMaxY.accumulateAndGet(qy, Math::max);
                    if (qy == minQY) {
                        return holders.get(7); // distinct bottom margin
                    }
                    if (qy == maxQY) {
                        return holders.get(8); // distinct top margin
                    }
                    int rel = qy - minQY;
                    if (rel < 400) {
                        return holders.get(0); // uniform deep
                    }
                    if (rel < 440) {
                        // 40 identical mixed vertical slices across 3x3 neighbor boundary.
                        int idx = Math.floorMod(qx * 3 + qz, 5) + 1;
                        return holders.get(idx);
                    }
                    return holders.get(6); // uniform sky
                };
                WorldgenAccelRuntime.CompactChunkBiomeResolver compact254 =
                    WorldgenAccelRuntime.createCompactBiomeResolver(tallCompact, tallResolver, seed);
                check(compact254 != null && !compact254.isOverflowed(), "254-section compact snapshot created");
                check(calls254.get() == 36 * ySize254,
                    "254-section exact callback count: " + calls254.get() + " vs " + (36 * ySize254));
                check(seenMinY.get() == minQY && seenMaxY.get() == maxQY,
                    "254-section top and bottom margins visited");
                check(compact254.distinctMixedSliceCount() == 1,
                    "254-section deduplicated 40 identical mixed slices into 1, got "
                        + compact254.distinctMixedSliceCount());
                tallCompact.fillBiomes(compact254);

                net.minecraft.world.level.biome.CachedChunkBiomeResolver vanilla254 =
                    new net.minecraft.world.level.biome.CachedChunkBiomeResolver(tallVanilla, tallResolver, seed);
                tallVanilla.fillBiomes(vanilla254);
                for (int s = 0; s < 254; s++) {
                    assertPackedEqual(
                        tallVanilla.getSection(s).getBiomes().pack(biomeStrat),
                        tallCompact.getSection(s).getBiomes().pack(biomeStrat),
                        "tall254 section " + s);
                }

                // 2. Mixed 3x3 neighbors on negative chunk coords: every block + getBiome() + pack().
                net.minecraft.world.level.biome.NoiseBiomeResolver mixedResolver = (qx, qy, qz) -> {
                    int h = qx * 73856093 ^ qy * 19349663 ^ qz * 83492791;
                    return holders.get(Math.floorMod(h, 12));
                };
                net.minecraft.world.level.chunk.ProtoChunk mixV =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h8, factory, null);
                net.minecraft.world.level.chunk.ProtoChunk mixC =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h8, factory, null);
                net.minecraft.world.level.biome.CachedChunkBiomeResolver vMix =
                    new net.minecraft.world.level.biome.CachedChunkBiomeResolver(mixV, mixedResolver, seed);
                WorldgenAccelRuntime.CompactChunkBiomeResolver cMix =
                    WorldgenAccelRuntime.createCompactBiomeResolver(mixC, mixedResolver, seed);
                mixV.fillBiomes(vMix);
                mixC.fillBiomes(cMix);
                boolean allBlocksMatch = true;
                for (int s = 0; s < 8; s++) {
                    var bv = mixV.getSection(s).getBiomes();
                    var bc = mixC.getSection(s).getBiomes();
                    for (int x = 0; x < 16; x++) {
                        for (int y = 0; y < 16; y++) {
                            for (int z = 0; z < 16; z++) {
                                if (bv.get(x, y, z) != bc.get(x, y, z)) {
                                    allBlocksMatch = false;
                                }
                            }
                        }
                    }
                    assertPackedEqual(bv.pack(biomeStrat), bc.pack(biomeStrat), "mixed section " + s);
                }
                check(allBlocksMatch, "mixed 8-section all 32768 blocks match by identity");
                int bx0 = pos0.getMinBlockX();
                int bz0 = pos0.getMinBlockZ();
                for (int i = 0; i < 16; i++) {
                    check(vMix.getBiome(bx0 + i, -64 + i * 7, bz0 + (15 - i))
                        == cMix.getBiome(bx0 + i, -64 + i * 7, bz0 + (15 - i)),
                        "direct getBiome parity i=" + i);
                }

                // 3. > 256 distinct biomes (300): overflow promotion without duplicate resolver callbacks.
                java.util.concurrent.atomic.AtomicInteger calls300 = new java.util.concurrent.atomic.AtomicInteger();
                net.minecraft.world.level.biome.NoiseBiomeResolver overResolver = (qx, qy, qz) -> {
                    calls300.incrementAndGet();
                    int idx = Math.floorMod((qy + 100) * 37 + (qx + 50) * 7 + (qz + 50), 300);
                    return holders.get(idx);
                };
                net.minecraft.world.level.chunk.ProtoChunk ovV =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h8, factory, null);
                net.minecraft.world.level.chunk.ProtoChunk ovC =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h8, factory, null);
                WorldgenAccelRuntime.CompactChunkBiomeResolver cOv =
                    WorldgenAccelRuntime.createCompactBiomeResolver(ovC, overResolver, seed);
                check(cOv != null && cOv.isOverflowed(), ">256 biomes triggers overflow promotion");
                check(calls300.get() == 36 * (8 * 4 + 2),
                    ">256 biomes invokes resolver exactly once per coord: " + calls300.get());
                ovC.fillBiomes(cOv);
                ovV.fillBiomes(new net.minecraft.world.level.biome.CachedChunkBiomeResolver(ovV, overResolver, seed));
                for (int s = 0; s < 8; s++) {
                    assertPackedEqual(
                        ovV.getSection(s).getBiomes().pack(biomeStrat),
                        ovC.getSection(s).getBiomes().pack(biomeStrat),
                        "overflow300 section " + s);
                }

                // 4. Aliased Holder<Biome> (distinct references that are .equals()).
                Biome sharedBiome = makeTestBiome(0xABCDEF);
                Holder<Biome> aliasA = Holder.direct(sharedBiome);
                Holder<Biome> aliasB = Holder.direct(sharedBiome);
                check(aliasA != aliasB && aliasA.equals(aliasB), "Holder.direct produces equal distinct refs");
                net.minecraft.world.level.LevelHeightAccessor h2 =
                    net.minecraft.world.level.LevelHeightAccessor.create(0, 32);
                net.minecraft.world.level.biome.NoiseBiomeResolver aliasResolver =
                    (qx, qy, qz) -> ((qx + qy + qz) & 1) == 0 ? aliasA : aliasB;
                net.minecraft.world.level.chunk.ProtoChunk alV =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h2, factory, null);
                net.minecraft.world.level.chunk.ProtoChunk alC =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h2, factory, null);
                alV.fillBiomes(new net.minecraft.world.level.biome.CachedChunkBiomeResolver(alV, aliasResolver, seed));
                alC.fillBiomes(WorldgenAccelRuntime.createCompactBiomeResolver(alC, aliasResolver, seed));
                for (int s = 0; s < 2; s++) {
                    assertPackedEqual(
                        alV.getSection(s).getBiomes().pack(biomeStrat),
                        alC.getSection(s).getBiomes().pack(biomeStrat),
                        "aliased section " + s);
                }

                // 4b. #3012: alternating two non-uniform 6x6 slices reuse the last two distinct arrays.
                net.minecraft.world.level.biome.NoiseBiomeResolver altResolver =
                    (qx, qy, qz) -> holders.get((qx + qz + ((qy + 1) & 1)) & 1);
                var altSnap = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                    -1, -1, -1, 98, altResolver, seed);
                check(altSnap.distinctMixedSliceCount() == 2,
                    "alternating A/B 98 slices deduped to 2 (got " + altSnap.distinctMixedSliceCount() + ")");
                net.minecraft.world.level.biome.NoiseBiomeResolver grpResolver =
                    (qx, qy, qz) -> holders.get((qx + qz + ((qy + 1) / 49)) & 1);
                var grpSnap = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                    -1, -1, -1, 98, grpResolver, seed);
                check(grpSnap.distinctMixedSliceCount() == 2,
                    "grouped 49A/49B slices deduped to 2");
                net.minecraft.world.level.biome.NoiseBiomeResolver uniqResolver =
                    (qx, qy, qz) -> holders.get(
                        ((qx + 1) * 6 + (qz + 1) == ((qy + 1) % 36)) ? 1 : (((qy + 1) / 36) & 1) * 2);
                var uniqSnap = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                    -1, -1, -1, 98, uniqResolver, seed);
                check(uniqSnap.distinctMixedSliceCount() == 98,
                    "non-repeating 98 slices stay distinct");
                // #3794: outer mixed-slice directory stays null for uniform and vertically layered columns.
                {
                    var uniSnap = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                        -1, -1, -1, 98, (qx, qy, qz) -> holders.get(0), seed);
                    check(!uniSnap.hasMixedSliceArray() && uniSnap.distinctMixedSliceCount() == 0,
                        "i3794: uniform column skips slices array");
                    net.minecraft.world.level.biome.NoiseBiomeResolver layRes =
                        (qx, qy, qz) -> holders.get(((qy + 1) / 4) & 1);
                    var laySnap = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                        -1, -1, -1, 98, layRes, seed);
                    check(!laySnap.hasMixedSliceArray() && laySnap.distinctMixedSliceCount() == 0,
                        "i3794: vertically layered column skips slices array");
                    var layV = new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h2, factory, null);
                    var layC = new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h2, factory, null);
                    layV.fillBiomes(new net.minecraft.world.level.biome.CachedChunkBiomeResolver(layV, layRes, seed));
                    layC.fillBiomes(WorldgenAccelRuntime.createCompactBiomeResolver(layC, layRes, seed));
                    for (int s = 0; s < 2; s++) {
                        assertPackedEqual(
                            layV.getSection(s).getBiomes().pack(biomeStrat),
                            layC.getSection(s).getBiomes().pack(biomeStrat),
                            "i3794: layered section " + s);
                    }
                    var lastMix = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                        -1, -1, -1, 98, (qx, qy, qz) -> holders.get(qy == 96 ? (qx & 1) : 0), seed);
                    check(lastMix.hasMixedSliceArray() && lastMix.distinctMixedSliceCount() == 1,
                        "i3794: last-slice mixed allocates slices array");
                    int[] calls = new int[1];
                    var lateNull = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                        -1, -1, -1, 98,
                        (qx, qy, qz) -> { calls[0]++; return (qy == 96 && qx == 4 && qz == 4) ? null : holders.get(0); },
                        seed);
                    check(lateNull.isOverflowed() && !lateNull.hasMixedSliceArray() && calls[0] == 98 * 36,
                        "i3794: late null promotes cleanly with 1 query per cell");
                }
                net.minecraft.world.level.chunk.ProtoChunk altV =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h2, factory, null);
                net.minecraft.world.level.chunk.ProtoChunk altC =
                    new net.minecraft.world.level.chunk.ProtoChunk(
                        pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h2, factory, null);
                altV.fillBiomes(new net.minecraft.world.level.biome.CachedChunkBiomeResolver(altV, altResolver, seed));
                altC.fillBiomes(WorldgenAccelRuntime.createCompactBiomeResolver(altC, altResolver, seed));
                for (int s = 0; s < 2; s++) {
                    assertPackedEqual(
                        altV.getSection(s).getBiomes().pack(biomeStrat),
                        altC.getSection(s).getBiomes().pack(biomeStrat),
                        "alternating A/B section " + s);
                }

                // 4c. #3013: exact Holder.Reference palettes stay on the zero-alloc bitset count path
                //     past 16 distinct biomes (including > 192 spanning all 4 64-bit words), while
                //     non-Reference holders (e.g. Holder.direct) still fall back to equals().
                var refReg = ResourceKey.<Biome>createRegistryKey(
                    Identifier.fromNamespaceAndPath("marrow_test", "biome_3013"));
                net.minecraft.core.HolderOwner<Biome> refOwner = new net.minecraft.core.HolderOwner<>() {};
                List<Holder<Biome>> refs200 = new ArrayList<>(200);
                for (int i = 0; i < 200; i++) {
                    refs200.add(Holder.Reference.createStandAlone(
                        refOwner, ResourceKey.create(refReg, Identifier.fromNamespaceAndPath("marrow_test", "b" + i))));
                }
                for (int distinct : new int[] { 16, 17, 200 }) {
                    net.minecraft.world.level.biome.NoiseBiomeResolver r = (qx, qy, qz) -> {
                        if (qy < 10) {
                            return refs200.get(qx & 1);
                        }
                        int idx = Math.floorMod((qy - 10) * 36 + (qx + 1) * 6 + (qz + 1), distinct);
                        return refs200.get(idx);
                    };
                    var snap = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(-1, -1, -1, 98, r, seed);
                    check(!snap.isOverflowed() && !snap.hasAliasedHolders(),
                        "exact Holder.Reference distinct=" + distinct + " keeps compact count path");
                    check(snap.countPossibleBiomesInSection(1) == 2,
                        "lower section count == 2 for distinct=" + distinct);
                    // Section starting at qy=11 (baseY=12 -> slices 11..16 = qy 10..15, 6*36=216 cells).
                    check(snap.countPossibleBiomesInSection(12) == distinct,
                        "upper section count == " + distinct);
                }
                // 16 Holder.Reference + 2 equal-but-distinct Holder.direct inserted after idMap promotion.
                net.minecraft.world.level.biome.NoiseBiomeResolver directAfter16 = (qx, qy, qz) -> {
                    if (qy < 10) {
                        return refs200.get(Math.floorMod((qx + 1) * 6 + (qz + 1), 16));
                    }
                    return ((qx + qz) & 1) == 0 ? aliasA : aliasB;
                };
                var snapDirAfter = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                    -1, -1, -1, 30, directAfter16, seed);
                check(snapDirAfter.hasAliasedHolders(),
                    "Holder.direct after 16 Holder.Reference enables equals() fallback");
                check(snapDirAfter.countPossibleBiomesInSection(15) == 1,
                    "aliased Holder.direct pair after 16 refs counts as 1");
                // 2 equal Holder.direct before promotion + 16 Holder.Reference.
                net.minecraft.world.level.biome.NoiseBiomeResolver directBefore16 = (qx, qy, qz) -> {
                    if (qy < 10) {
                        return ((qx + qz) & 1) == 0 ? aliasA : aliasB;
                    }
                    return refs200.get(Math.floorMod((qx + 1) * 6 + (qz + 1), 16));
                };
                var snapDirBefore = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                    -1, -1, -1, 30, directBefore16, seed);
                check(snapDirBefore.hasAliasedHolders() && snapDirBefore.countPossibleBiomesInSection(1) == 1,
                    "aliased Holder.direct pair before 16 refs counts as 1");
                // Single Holder.direct before promotion + 16 Holder.Reference + matching alias after promotion.
                net.minecraft.world.level.biome.NoiseBiomeResolver directSplit = (qx, qy, qz) -> {
                    if (qy < 2) {
                        return aliasA;
                    }
                    if (qy < 10) {
                        return refs200.get(Math.floorMod((qx + 1) * 6 + (qz + 1), 16));
                    }
                    return ((qx + qz) & 1) == 0 ? aliasA : aliasB;
                };
                var snapDirSplit = WorldgenAccelRuntime.CompactChunkBiomeResolver.snapshot(
                    -1, -1, -1, 30, directSplit, seed);
                check(snapDirSplit.hasAliasedHolders() && snapDirSplit.countPossibleBiomesInSection(15) == 1,
                    "split Holder.direct alias across promotion counts as 1");

                // 4d. #3158: corner fiddle ring cache parity across negative coords, seed changes,
                //     planar & alternating patterns, and reverse section-fill order.
                var negPos = new net.minecraft.world.level.ChunkPos(-7, -13);
                net.minecraft.world.level.biome.NoiseBiomeResolver checkerRes =
                    (qx, qy, qz) -> holders.get((qx + qy + qz) & 1);
                net.minecraft.world.level.biome.NoiseBiomeResolver planarRes =
                    (qx, qy, qz) -> holders.get(qx >= negPos.getMinBlockX() / 4 + 2 ? 1 : 0);
                for (long testSeed : new long[] { seed, -9876543210123L }) {
                    for (var nr : List.of(checkerRes, planarRes)) {
                        var nv = new net.minecraft.world.level.chunk.ProtoChunk(
                            negPos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h8, factory, null);
                        var nc = new net.minecraft.world.level.chunk.ProtoChunk(
                            negPos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h8, factory, null);
                        var vRes = new net.minecraft.world.level.biome.CachedChunkBiomeResolver(nv, nr, testSeed);
                        var cRes = WorldgenAccelRuntime.createCompactBiomeResolver(nc, nr, testSeed);
                        nv.fillBiomes(vRes);
                        nc.fillBiomes(cRes);
                        for (int s = 0; s < 8; s++) {
                            assertPackedEqual(
                                nv.getSection(s).getBiomes().pack(biomeStrat),
                                nc.getSection(s).getBiomes().pack(biomeStrat),
                                "fiddle ring negPos seed=" + testSeed + " sec=" + s);
                        }
                        // Reverse section order forces ring-slot eviction and re-fill.
                        for (int s = 7; s >= 0; s--) {
                            int minY = nc.getSectionYFromSectionIndex(s) * 16;
                            var rev = cRes.fillSection(
                                nc.getSection(s).getBiomes(), negPos.getMinBlockX(), minY, negPos.getMinBlockZ());
                            assertPackedEqual(
                                nv.getSection(s).getBiomes().pack(biomeStrat),
                                rev.pack(biomeStrat),
                                "fiddle ring reverse seed=" + testSeed + " sec=" + s);
                        }
                    }
                }

                // 5. Multi-threaded determinism across 4 threads.
                long[] refWords = mixV.getSection(3).getBiomes().pack(biomeStrat).storage().orElseThrow().toArray();
                List<Thread> threads = new ArrayList<>();
                AtomicReference<Throwable> err = new AtomicReference<>();
                for (int t = 0; t < 4; t++) {
                    Thread th = new Thread(() -> {
                        try {
                            net.minecraft.world.level.chunk.ProtoChunk pc =
                                new net.minecraft.world.level.chunk.ProtoChunk(
                                    pos0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h8, factory, null);
                            pc.fillBiomes(WorldgenAccelRuntime.createCompactBiomeResolver(pc, mixedResolver, seed));
                            long[] got = pc.getSection(3).getBiomes().pack(biomeStrat).storage().orElseThrow().toArray();
                            if (!Arrays.equals(refWords, got)) {
                                throw new AssertionError("multi-thread biome snapshot mismatch");
                            }
                        } catch (Throwable ex) {
                            err.compareAndSet(null, ex);
                        }
                    });
                    threads.add(th);
                    th.start();
                }
                for (Thread th : threads) {
                    try {
                        th.join(10_000L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(ie);
                    }
                }
                check(err.get() == null, "multi-thread biome snapshot determinism: " + err.get());

                // 6. Zero retained ChunkAccess / NoiseBiomeResolver references.
                java.lang.ref.WeakReference<Object>[] refs = createAndDropChunkSnapshot(pos0, h2, factory, holders.get(0), seed);
                check(WorldgenAccelStandalone.awaitCleared(refs[0], refs[1]),
                    "CompactChunkBiomeResolver retains zero chunk/resolver refs");
            } finally {
                WorldgenAccelState.worldgenAccel = orig;
            }
        }

        @SuppressWarnings("unchecked")
        private static java.lang.ref.WeakReference<Object>[] createAndDropChunkSnapshot(
            net.minecraft.world.level.ChunkPos pos,
            net.minecraft.world.level.LevelHeightAccessor h,
            net.minecraft.world.level.chunk.PalettedContainerFactory factory,
            Holder<Biome> biome,
            long seed
        ) {
            net.minecraft.world.level.chunk.ProtoChunk chunk =
                new net.minecraft.world.level.chunk.ProtoChunk(
                    pos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, h, factory, null);
            net.minecraft.world.level.biome.NoiseBiomeResolver res =
                new net.minecraft.world.level.biome.NoiseBiomeResolver() {
                    @Override
                    public Holder<Biome> getNoiseBiome(int x, int y, int z) {
                        return biome;
                    }
                };
            WorldgenAccelRuntime.CompactChunkBiomeResolver c =
                WorldgenAccelRuntime.createCompactBiomeResolver(chunk, res, seed);
            chunk.fillBiomes(c);
            return (java.lang.ref.WeakReference<Object>[]) new java.lang.ref.WeakReference<?>[] {
                new java.lang.ref.WeakReference<>(chunk),
                new java.lang.ref.WeakReference<>(res)
            };
        }

        private static <T> net.minecraft.world.level.chunk.PalettedContainerRO.PackedData<T> vanillaPackRef(
            net.minecraft.world.level.chunk.Palette<T> palette,
            net.minecraft.util.BitStorage storage,
            int entryCount,
            java.util.function.IntUnaryOperator bitsFn
        ) {
            net.minecraft.world.level.chunk.HashMapPalette<T> outPal =
                new net.minecraft.world.level.chunk.HashMapPalette<>(storage.getBits());
            int[] buf = new int[storage.getSize()];
            storage.unpack(buf);
            var noResize = net.minecraft.world.level.chunk.PaletteResize.<T>noResizeExpected();
            int lastOld = -1;
            int lastNew = -1;
            for (int i = 0; i < buf.length; i++) {
                int v = buf[i];
                if (v != lastOld) {
                    lastOld = v;
                    lastNew = outPal.idFor(palette.valueFor(v), noResize);
                }
                buf[i] = lastNew;
            }
            int outBits = bitsFn.applyAsInt(outPal.getSize());
            Optional<java.util.stream.LongStream> packed = outBits == 0
                ? Optional.empty()
                : Optional.of(Arrays.stream(
                    new net.minecraft.util.SimpleBitStorage(outBits, entryCount, buf).getRaw()));
            return new net.minecraft.world.level.chunk.PalettedContainerRO.PackedData<>(
                outPal.getEntries(), packed, outBits);
        }

        private static int strategyBits(
            net.minecraft.world.level.chunk.Strategy<?> strategy,
            int paletteSize
        ) {
            try {
                java.lang.reflect.Method m = net.minecraft.world.level.chunk.Strategy.class
                    .getDeclaredMethod("getConfigurationForPaletteSize", int.class);
                m.setAccessible(true);
                net.minecraft.world.level.chunk.Configuration cfg =
                    (net.minecraft.world.level.chunk.Configuration) m.invoke(strategy, Integer.valueOf(paletteSize));
                return cfg.bitsInStorage();
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

        @SuppressWarnings("unchecked")
        private static <T> Object[] readContainerData(net.minecraft.world.level.chunk.PalettedContainer<T> pc) {
            try {
                java.lang.reflect.Field df =
                    net.minecraft.world.level.chunk.PalettedContainer.class.getDeclaredField("data");
                df.setAccessible(true);
                Object data = df.get(pc);
                java.lang.reflect.Method pm = data.getClass().getDeclaredMethod("palette");
                java.lang.reflect.Method sm = data.getClass().getDeclaredMethod("storage");
                pm.setAccessible(true);
                sm.setAccessible(true);
                return new Object[] { pm.invoke(data), sm.invoke(data) };
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

        private static java.lang.ref.WeakReference<Object> packAndDrop200(boolean corruptTail) {
            List<Object> objs = new ArrayList<>(200);
            for (int i = 0; i < 200; i++) {
                objs.add(new Object());
            }
            java.lang.ref.WeakReference<Object> wr = new java.lang.ref.WeakReference<>(objs.get(199));
            var pal = net.minecraft.world.level.chunk.HashMapPalette.create(8, objs);
            int[] data = new int[256];
            for (int i = 0; i < 200; i++) {
                data[i] = i;
            }
            if (corruptTail) {
                data[255] = 250;
            }
            var sbs = new net.minecraft.util.SimpleBitStorage(8, 256, data);
            var res = WorldgenAccelRuntime.tryPackSnapshot(pal, sbs, 256, sz -> 8);
            check(corruptTail ? res == null : res != null, "packAndDrop200 corrupt=" + corruptTail);
            return wr;
        }

        @SuppressWarnings("unchecked")
        private static void testWorldgenAccelPalettePackParity() {
            boolean orig = WorldgenAccelState.worldgenAccel;
            try {
                net.minecraft.core.IdMapper<String> idMap = new net.minecraft.core.IdMapper<>(64);
                List<String> vals = new ArrayList<>();
                for (int i = 0; i < 40; i++) {
                    String s = new String("v" + i);
                    idMap.add(s);
                    vals.add(s);
                }
                var blockStrat = net.minecraft.world.level.chunk.Strategy.createForBlockStates(idMap);
                var biomeStrat = net.minecraft.world.level.chunk.Strategy.createForBiomes(idMap);
                java.util.function.IntUnaryOperator blockBits = sz -> strategyBits(blockStrat, sz);
                java.util.function.IntUnaryOperator biomeBits = sz -> strategyBits(biomeStrat, sz);

                // Default-off bypass.
                WorldgenAccelState.worldgenAccel = false;
                var zPal = new net.minecraft.world.level.chunk.SingleValuePalette<>(List.of(vals.get(0)));
                var zSto = new net.minecraft.util.ZeroBitStorage(4096);
                check(WorldgenAccelRuntime.tryPackSnapshot(zPal, zSto, 4096, blockBits) == null,
                    "pack bypasses when disabled");

                WorldgenAccelState.worldgenAccel = true;

                // 1. 0-bit ZeroBitStorage.
                var pc0 = new net.minecraft.world.level.chunk.PalettedContainer<>(vals.get(0), blockStrat);
                Object[] d0 = readContainerData(pc0);
                assertPackedEqual(
                    pc0.pack(blockStrat),
                    WorldgenAccelRuntime.tryPackSnapshot(
                        (net.minecraft.world.level.chunk.Palette<String>) d0[0],
                        (net.minecraft.util.BitStorage) d0[1], 4096, blockBits),
                    "pack 0-bit");
                // #3795: zero-bit inline single-entry list supports full mutable List contract and unpack.
                {
                    var pA = WorldgenAccelRuntime.tryPackSnapshot(
                        (net.minecraft.world.level.chunk.Palette<String>) d0[0],
                        (net.minecraft.util.BitStorage) d0[1], 4096, blockBits);
                    var pB = WorldgenAccelRuntime.tryPackSnapshot(
                        (net.minecraft.world.level.chunk.Palette<String>) d0[0],
                        (net.minecraft.util.BitStorage) d0[1], 4096, blockBits);
                    check(pA != null && pB != null, "i3795: packed non-null");
                    var unpacked = net.minecraft.world.level.chunk.PalettedContainer.unpack(blockStrat, pA).getOrThrow();
                    check(unpacked.get(0, 0, 0) == vals.get(0) && unpacked.get(15, 15, 15) == vals.get(0),
                        "i3795: unpack round-trip");
                    List<String> la = pA.paletteEntries();
                    List<String> lb = pB.paletteEntries();
                    check(la != lb && la instanceof java.util.RandomAccess, "i3795: distinct RandomAccess");
                    check(la.equals(List.of(vals.get(0))) && la.hashCode() == List.of(vals.get(0)).hashCode(),
                        "i3795: equals/hashCode");
                    boolean oob = false;
                    try { la.add(2, vals.get(1)); } catch (IndexOutOfBoundsException expected) { oob = true; }
                    check(oob && la.size() == 1, "i3795: add OOB throws without corrupting size");
                    check(la.set(0, null) == vals.get(0) && la.set(0, vals.get(1)) == null, "i3795: set incl null");
                    la.add(0, vals.get(0));
                    la.add(vals.get(2));
                    check(la.remove(1) == vals.get(1) && la.equals(List.of(vals.get(0), vals.get(2))),
                        "i3795: add/remove expand");
                    la.clear();
                    check(la.isEmpty() && lb.size() == 1 && lb.get(0) == vals.get(0),
                        "i3795: clear isolated from sibling pack");
                    lb.clear();
                    check(lb.isEmpty(), "i3795: direct clear on unexpanded list");
                }
                // #3796: direct PackBridge + Strategy dispatch without a capturing lambda.
                {
                    int[] bridgeCalls = new int[1];
                    int[] lastSize = new int[1];
                    Object[] lastStrat = new Object[1];
                    com.marrow.hostcore.Mc264WorldgenAccelHooks.PackBridge fakeBridge =
                        new com.marrow.hostcore.Mc264WorldgenAccelHooks.PackBridge() {
                            @Override public void marrow$readPackData(Object[] out) {}
                            @Override public int marrow$bitsInStorage(Object strat, int sz) {
                                bridgeCalls[0]++;
                                lastStrat[0] = strat;
                                lastSize[0] = sz;
                                return blockBits.applyAsInt(sz);
                            }
                        };
                    var zDirect = WorldgenAccelRuntime.tryPackSnapshot(zPal, zSto, 4096, null, fakeBridge, blockStrat);
                    check(zDirect != null && zDirect.bitsPerEntry() == 0 && bridgeCalls[0] == 1
                        && lastStrat[0] == blockStrat && lastSize[0] == 1,
                        "i3796: 0-bit direct bridge");
                    var p2 = net.minecraft.world.level.chunk.LinearPalette.create(4, List.of(vals.get(0), vals.get(1)));
                    var s2 = new net.minecraft.util.SimpleBitStorage(4, 64);
                    s2.set(0, 0);
                    s2.set(1, 1);
                    var mDirect = WorldgenAccelRuntime.tryPackSnapshot(p2, s2, 64, null, fakeBridge, blockStrat);
                    check(mDirect != null && mDirect.bitsPerEntry() == 4 && bridgeCalls[0] == 2 && lastSize[0] == 2,
                        "i3796: 4-bit direct bridge");
                    var s9 = new net.minecraft.util.SimpleBitStorage(9, 64);
                    check(WorldgenAccelRuntime.tryPackSnapshot(p2, s9, 64, null, fakeBridge, blockStrat) == null
                        && bridgeCalls[0] == 2,
                        "i3796: 9-bit rejects before calling bridge");
                    check(WorldgenAccelRuntime.tryPackSnapshot(zPal, zSto, 4096, null, null, blockStrat) == null,
                        "i3796: null fn and null bridge returns null");
                }

                // 2. 4-bit identity (including all 16 entries for early-exit).
                var pcId = new net.minecraft.world.level.chunk.PalettedContainer<>(vals.get(0), blockStrat);
                for (int i = 0; i < 16; i++) {
                    pcId.setUnchecked(i, 0, 0, vals.get(i));
                }
                Object[] dId = readContainerData(pcId);
                var fastId = WorldgenAccelRuntime.tryPackSnapshot(
                    (net.minecraft.world.level.chunk.Palette<String>) dId[0],
                    (net.minecraft.util.BitStorage) dId[1], 4096, blockBits);
                assertPackedEqual(pcId.pack(blockStrat), fastId, "pack 4-bit identity 16");

                // 3. 4-bit remapped (non-first-seen order + repeated/zero words).
                var pcRemap = new net.minecraft.world.level.chunk.PalettedContainer<>(vals.get(0), blockStrat);
                for (int i = 1; i <= 10; i++) {
                    pcRemap.setUnchecked(i, 5, 5, vals.get(i));
                }
                // Overwrite index 0 with vals.get(9) so first-seen order differs from palette order.
                pcRemap.setUnchecked(0, 0, 0, vals.get(9));
                pcRemap.setUnchecked(1, 0, 0, vals.get(4));
                for (int x = 0; x < 16; x++) {
                    pcRemap.setUnchecked(x, 2, 2, vals.get(3));
                    pcRemap.setUnchecked(x, 2, 3, vals.get(3));
                }
                Object[] dRe = readContainerData(pcRemap);
                assertPackedEqual(
                    pcRemap.pack(blockStrat),
                    WorldgenAccelRuntime.tryPackSnapshot(
                        (net.minecraft.world.level.chunk.Palette<String>) dRe[0],
                        (net.minecraft.util.BitStorage) dRe[1], 4096, blockBits),
                    "pack 4-bit remapped");

                // 4. 4-bit collapsing to single distinct value (outBits == 0).
                var pal4 = net.minecraft.world.level.chunk.LinearPalette.create(4, vals.subList(0, 5));
                int[] allTwo = new int[4096];
                Arrays.fill(allTwo, 2);
                var sbsAllTwo = new net.minecraft.util.SimpleBitStorage(4, 4096, allTwo);
                assertPackedEqual(
                    vanillaPackRef(pal4, sbsAllTwo, 4096, blockBits),
                    WorldgenAccelRuntime.tryPackSnapshot(pal4, sbsAllTwo, 4096, blockBits),
                    "pack 4-bit collapse to 0-bit");

                // 5. Cross-width remap (#3007): 4 -> 2, 8 -> 7 (256 palette / 128 live), and all
                //    shrinking transitions inBits 2..8 -> outBits 1..inBits-1 with dirty padding.
                int[] threeVals = new int[4096];
                threeVals[0] = 1;
                threeVals[1] = 2;
                threeVals[2] = 3;
                Arrays.fill(threeVals, 3, 4096, 1);
                var sbsThree = new net.minecraft.util.SimpleBitStorage(4, 4096, threeVals);
                var packed4to2 = WorldgenAccelRuntime.tryPackSnapshot(pal4, sbsThree, 4096, biomeBits);
                check(packed4to2 != null && packed4to2.bitsPerEntry() == 2,
                    "pack cross-width (4 -> 2) handled directly");
                assertPackedEqual(
                    vanillaPackRef(pal4, sbsThree, 4096, biomeBits),
                    packed4to2,
                    "pack cross-width (4 -> 2) parity");
                // Invalid / unsupported outBits still fall back to null.
                check(WorldgenAccelRuntime.tryPackSnapshot(pal4, sbsThree, 4096, sz -> -1) == null,
                    "pack negative outBits falls back to null");
                check(WorldgenAccelRuntime.tryPackSnapshot(pal4, sbsThree, 4096, sz -> 9) == null,
                    "pack outBits>8 falls back to null");
                check(WorldgenAccelRuntime.tryPackSnapshot(pal4, sbsThree, 4096, sz -> 1) == null,
                    "pack outBits too narrow for 3 entries falls back to null");

                List<String> vals256 = new ArrayList<>(256);
                for (int i = 0; i < 256; i++) {
                    vals256.add(new String("w" + i));
                }
                var pal256 = net.minecraft.world.level.chunk.HashMapPalette.create(8, vals256);
                int[] d128 = new int[4096];
                for (int i = 0; i < 4096; i++) {
                    // Non-identity first-use order from the upper half of the 256-entry palette.
                    d128[i] = 255 - (i < 128 ? i : ((i * 17) % 128));
                }
                var sbs128 = new net.minecraft.util.SimpleBitStorage(8, 4096, d128);
                var p8to7 = WorldgenAccelRuntime.tryPackSnapshot(pal256, sbs128, 4096, sz -> sz <= 128 ? 7 : 8);
                check(p8to7 != null && p8to7.bitsPerEntry() == 7, "pack 8 -> 7 (256/128) handled directly");
                assertPackedEqual(
                    vanillaPackRef(pal256, sbs128, 4096, sz -> sz <= 128 ? 7 : 8),
                    p8to7,
                    "pack 8 -> 7 (256/128) parity");
                for (int inB = 2; inB <= 8; inB++) {
                    int pSz = 1 << inB;
                    var pIn = inB <= 4
                        ? net.minecraft.world.level.chunk.LinearPalette.create(inB, vals256.subList(0, pSz))
                        : net.minecraft.world.level.chunk.HashMapPalette.create(inB, vals256.subList(0, pSz));
                    for (int outB = 1; outB < inB; outB++) {
                        int live = 1 << outB;
                        int cnt = 131; // partial tail word for most widths
                        int[] data = new int[cnt];
                        for (int i = 0; i < cnt; i++) {
                            data[i] = (pSz - 1) - (i % live);
                        }
                        var sIn = new net.minecraft.util.SimpleBitStorage(inB, cnt, data);
                        int vpl = 64 / inB;
                        long[] rw = sIn.getRaw();
                        if (vpl * inB < 64) {
                            long dh = -1L << (vpl * inB);
                            for (int w = 0; w < rw.length - 1; w++) {
                                rw[w] |= dh;
                            }
                        }
                        int tl = cnt - (rw.length - 1) * vpl;
                        if (tl * inB < 64) {
                            rw[rw.length - 1] |= -1L << (tl * inB);
                        }
                        final int fb = outB;
                        var got = WorldgenAccelRuntime.tryPackSnapshot(pIn, sIn, cnt, sz -> fb);
                        check(got != null, "pack shrink " + inB + "->" + outB + " non-null");
                        assertPackedEqual(
                            vanillaPackRef(pIn, sIn, cnt, sz -> fb),
                            got,
                            "pack shrink " + inB + "->" + outB + " dirty padding parity");
                    }
                }

                // 6. Non-power-of-two widths (3-bit and 5-bit) with dirty padding and trailing-lane bits.
                for (int bits : new int[] { 3, 5 }) {
                    int n = (bits == 3) ? 6 : 20;
                    int count = 65; // forces a partial tail word for both 3-bit (21/long) and 5-bit (12/long)
                    var pal = bits <= 4
                        ? net.minecraft.world.level.chunk.LinearPalette.create(bits, vals.subList(0, n))
                        : net.minecraft.world.level.chunk.HashMapPalette.create(bits, vals.subList(0, n));
                    int[] idData = new int[count];
                    int[] reData = new int[count];
                    for (int i = 0; i < count; i++) {
                        idData[i] = i % n;
                        reData[i] = (n - 1) - (i % n);
                    }
                    int vpl = 64 / bits;
                    long dirtyHigh = (vpl * bits < 64) ? (-1L << (vpl * bits)) : 0L;
                    int tail = count % vpl;
                    long dirtyTail = -1L << (tail * bits);
                    for (boolean remap : new boolean[] { false, true }) {
                        var sbs = new net.minecraft.util.SimpleBitStorage(bits, count, remap ? reData : idData);
                        long[] raw = sbs.getRaw();
                        for (int w = 0; w < raw.length - 1; w++) {
                            raw[w] |= dirtyHigh;
                        }
                        raw[raw.length - 1] |= dirtyTail;
                        final int fixedBits = bits;
                        java.util.function.IntUnaryOperator fn = sz -> fixedBits;
                        assertPackedEqual(
                            vanillaPackRef(pal, sbs, count, fn),
                            WorldgenAccelRuntime.tryPackSnapshot(pal, sbs, count, fn),
                            "pack " + bits + "-bit dirty padding remap=" + remap);
                    }
                }

                // 7. Aliased LinearPalette (same == ref at two IDs) and equal-but-distinct refs.
                String dup = new String("dup");
                String eqA = new String("eq");
                String eqB = new String("eq");
                var aliasPal = net.minecraft.world.level.chunk.LinearPalette.create(
                    4, List.of(dup, eqA, dup, eqB));
                int[] aliasData = new int[64];
                for (int i = 0; i < 64; i++) {
                    aliasData[i] = i & 3;
                }
                var aliasSbs = new net.minecraft.util.SimpleBitStorage(4, 64, aliasData);
                var aliasExpected = vanillaPackRef(aliasPal, aliasSbs, 64, sz -> 4);
                var aliasActual = WorldgenAccelRuntime.tryPackSnapshot(aliasPal, aliasSbs, 64, sz -> 4);
                assertPackedEqual(aliasExpected, aliasActual, "pack aliased + equal-distinct identity");
                check(aliasActual.paletteEntries().size() == 3, "aliased dup merged, eqA/eqB kept distinct");

                // 8. Mutation isolation after identity pack.
                int[] isoData = new int[64];
                isoData[0] = 0;
                isoData[1] = 1;
                var isoSbs = new net.minecraft.util.SimpleBitStorage(4, 64, isoData);
                var isoPacked = WorldgenAccelRuntime.tryPackSnapshot(pal4, isoSbs, 64, sz -> 4);
                long before = isoSbs.getRaw()[0];
                isoSbs.getRaw()[0] = ~before;
                check(isoPacked.storage().orElseThrow().toArray()[0] == before,
                    "identity pack clones raw long[]");

                // 9. Unsupported / malformed fallbacks.
                var sbs9 = new net.minecraft.util.SimpleBitStorage(9, 64);
                var pal9 = new net.minecraft.world.level.chunk.HashMapPalette<String>(9, vals.subList(0, 4));
                check(WorldgenAccelRuntime.tryPackSnapshot(pal9, sbs9, 64, sz -> 9) == null,
                    "pack bits>8 falls back to null");
                int[] badId = new int[64];
                badId[63] = 12; // >= pal4.getSize() (5)
                var sbsBad = new net.minecraft.util.SimpleBitStorage(4, 64, badId);
                check(WorldgenAccelRuntime.tryPackSnapshot(pal4, sbsBad, 64, sz -> 4) == null,
                    "pack oldId >= palSize falls back to null");
                var customSbs = new net.minecraft.util.SimpleBitStorage(4, 64) {};
                check(WorldgenAccelRuntime.tryPackSnapshot(pal4, customSbs, 64, sz -> 4) == null,
                    "pack custom BitStorage subclass falls back to null");

                // 10. #3008: SWAR tail validation when seenOldIds == palSize < maxIds.
                var pal15 = net.minecraft.world.level.chunk.LinearPalette.create(4, vals256.subList(0, 15));
                int[] d15 = new int[4096];
                for (int i = 0; i < 4096; i++) {
                    d15[i] = i < 15 ? i : ((i * 17) % 15);
                }
                var sbs15 = new net.minecraft.util.SimpleBitStorage(4, 4096, d15);
                assertPackedEqual(
                    vanillaPackRef(pal15, sbs15, 4096, sz -> 4),
                    WorldgenAccelRuntime.tryPackSnapshot(pal15, sbs15, 4096, sz -> 4),
                    "pack 4-bit 15/16 identity parity");
                d15[4095] = 15;
                check(WorldgenAccelRuntime.tryPackSnapshot(
                    pal15, new net.minecraft.util.SimpleBitStorage(4, 4096, d15), 4096, sz -> 4) == null,
                    "pack 4-bit 15-value rejects late corrupt ID 15 at tail");
                d15[4095] = 0;
                d15[2048] = 15;
                check(WorldgenAccelRuntime.tryPackSnapshot(
                    pal15, new net.minecraft.util.SimpleBitStorage(4, 4096, d15), 4096, sz -> 4) == null,
                    "pack 4-bit 15-value rejects corrupt ID 15 mid-section");
                long[] swarBuf = new long[2];
                for (int b = 1; b <= 8; b++) {
                    int maxV = 1 << b;
                    int vpl = 64 / b;
                    long dirtyFull = (vpl * b < 64) ? (-1L << (vpl * b)) : 0L;
                    int tailCnt = Math.max(1, vpl - 1);
                    long dirtyTail = (tailCnt * b < 64) ? (-1L << (tailCnt * b)) : 0L;
                    for (int ps = 1; ps < maxV; ps++) {
                        long okFull = dirtyFull;
                        for (int ln = 0; ln < vpl; ln++) {
                            okFull |= ((long) (ps - 1)) << (ln * b);
                        }
                        long okTail = dirtyTail;
                        for (int ln = 0; ln < tailCnt; ln++) {
                            okTail |= ((long) (ps - 1)) << (ln * b);
                        }
                        swarBuf[0] = okFull;
                        swarBuf[1] = okTail;
                        check(WorldgenAccelRuntime.allRemainingLanesBelow(swarBuf, 0, 1, tailCnt, b, vpl, ps),
                            "swar valid b=" + b + " ps=" + ps);
                        long laneMask = (long) (maxV - 1);
                        int hiShift = (vpl - 1) * b;
                        swarBuf[0] = (okFull & ~(laneMask << hiShift)) | (((long) ps) << hiShift);
                        check(!WorldgenAccelRuntime.allRemainingLanesBelow(swarBuf, 0, 1, tailCnt, b, vpl, ps),
                            "swar rejects ps in full word b=" + b + " ps=" + ps);
                        swarBuf[0] = okFull;
                        int tShift = (tailCnt - 1) * b;
                        swarBuf[1] = (okTail & ~(laneMask << tShift)) | (((long) (maxV - 1)) << tShift);
                        check(!WorldgenAccelRuntime.allRemainingLanesBelow(swarBuf, 0, 1, tailCnt, b, vpl, ps),
                            "swar rejects maxV-1 in tail word b=" + b + " ps=" + ps);
                    }
                }

                // 11. #3011: 170/171/256-entry 8-bit pack parity, equal-but-distinct refs, and zero retention.
                for (int n : new int[] { 170, 171, 256 }) {
                    List<String> eqVals = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) {
                        eqVals.add(new String("same"));
                    }
                    var pN = net.minecraft.world.level.chunk.HashMapPalette.create(8, eqVals);
                    int[] dN = new int[4096];
                    for (int i = 0; i < 4096; i++) {
                        dN[i] = (n - 1) - (i % n);
                    }
                    var sN = new net.minecraft.util.SimpleBitStorage(8, 4096, dN);
                    var gotN = WorldgenAccelRuntime.tryPackSnapshot(pN, sN, 4096, sz -> 8);
                    assertPackedEqual(vanillaPackRef(pN, sN, 4096, sz -> 8), gotN, "pack 8-bit n=" + n);
                    check(gotN.paletteEntries().size() == n, "pack 8-bit keeps " + n + " distinct refs");
                }
                java.lang.ref.WeakReference<Object> wrOk = packAndDrop200(false);
                java.lang.ref.WeakReference<Object> wrFail = packAndDrop200(true);
                check(WorldgenAccelStandalone.awaitCleared(wrOk, wrFail),
                    "PACK_SEEN_SCRATCH retains zero palette refs after success and fallback");

                // 12. #3159: sections cleared back to 1 live state (oldId=0, oldId=sz-1, and aliased
                //     duplicate == refs) return a compact 1-entry ArrayList without extra copy or
                //     changing partial-use / full-use parity.
                for (int sz : new int[] { 2, 16, 32, 64, 256 }) {
                    int b = sz <= 16 ? 4 : (32 - Integer.numberOfLeadingZeros(sz - 1));
                    var p = b <= 4
                        ? net.minecraft.world.level.chunk.LinearPalette.create(b, vals256.subList(0, sz))
                        : net.minecraft.world.level.chunk.HashMapPalette.create(b, vals256.subList(0, sz));
                    for (int kept : new int[] { 0, sz - 1 }) {
                        int[] one = new int[4096];
                        Arrays.fill(one, kept);
                        var sOne = new net.minecraft.util.SimpleBitStorage(b, 4096, one);
                        var got = WorldgenAccelRuntime.tryPackSnapshot(p, sOne, 4096, n -> n <= 1 ? 0 : b);
                        check(got != null && got.bitsPerEntry() == 0 && got.storage().isEmpty()
                            && got.paletteEntries().size() == 1
                            && got.paletteEntries().get(0) == vals256.get(kept),
                            "cleared sz=" + sz + " kept=" + kept + " single entry");
                        assertPackedEqual(
                            vanillaPackRef(p, sOne, 4096, n -> n <= 1 ? 0 : b),
                            got,
                            "cleared sz=" + sz + " kept=" + kept + " parity");
                    }
                }
                // Two distinct oldIds pointing to the same == reference still collapse to 1 entry.
                String shared = new String("only");
                var dupOnlyPal = net.minecraft.world.level.chunk.LinearPalette.create(
                    4, List.of(shared, new String("unused"), shared));
                int[] dupOnlyData = new int[64];
                for (int i = 0; i < 64; i++) {
                    dupOnlyData[i] = (i & 1) == 0 ? 0 : 2;
                }
                var dupOnlySbs = new net.minecraft.util.SimpleBitStorage(4, 64, dupOnlyData);
                var dupOnlyGot = WorldgenAccelRuntime.tryPackSnapshot(dupOnlyPal, dupOnlySbs, 64, n -> n <= 1 ? 0 : 4);
                check(dupOnlyGot != null && dupOnlyGot.bitsPerEntry() == 0
                    && dupOnlyGot.paletteEntries().size() == 1 && dupOnlyGot.paletteEntries().get(0) == shared,
                    "aliased single-state LinearPalette collapses to 1 entry");
                // Partial-use (256 palette, 2 live) and full-use (256/256) parity.
                int[] twoOf256 = new int[4096];
                twoOf256[4095] = 200;
                var sTwo = new net.minecraft.util.SimpleBitStorage(8, 4096, twoOf256);
                assertPackedEqual(
                    vanillaPackRef(pal256, sTwo, 4096, n -> n <= 1 ? 0 : 4),
                    WorldgenAccelRuntime.tryPackSnapshot(pal256, sTwo, 4096, n -> n <= 1 ? 0 : 4),
                    "partial 256/2 parity");
            } finally {
                WorldgenAccelState.worldgenAccel = orig;
            }
        }

    }

    /** Standalone WorldgenAccel checks that run without Bootstrap or runtime-only JARs. */
    private static final class WorldgenAccelStandalone {
        private static int checks;

        private WorldgenAccelStandalone() {}

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        static boolean awaitCleared(java.lang.ref.WeakReference<?>... refs) {
            for (int i = 0; i < 30; i++) {
                boolean allNull = true;
                for (var r : refs) {
                    if (r.get() != null) {
                        allNull = false;
                        break;
                    }
                }
                if (allNull) {
                    return true;
                }
                System.gc();
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            for (var r : refs) {
                if (r.get() != null) {
                    return false;
                }
            }
            return true;
        }

        private static final class MockLeaf implements Mc264WorldgenAccelHooks.RTreeLeafBridge {
            private final Climate.Parameter[] space;
            private final Object value;
            private int leafIdx = -1;

            MockLeaf(Climate.ParameterPoint pt, Object value) {
                this.space = new Climate.Parameter[] {
                    pt.temperature(), pt.humidity(), pt.continentalness(),
                    pt.erosion(), pt.depth(), pt.weirdness(),
                    new Climate.Parameter(pt.offset(), pt.offset())
                };
                this.value = value;
            }

            public Object[] marrow$parameterSpace() { return space; }
            public Object marrow$value() { return value; }
            public int marrow$getLeafIdx() { return leafIdx; }
            public void marrow$setLeafIdx(int idx) { this.leafIdx = idx; }
        }

        private static final class MockSubTree implements Mc264WorldgenAccelHooks.RTreeSubTreeBridge {
            private final Climate.Parameter[] space;
            private final Object[] children;

            MockSubTree(Object[] children) {
                this.children = children;
                long[] mins = new long[7];
                long[] maxs = new long[7];
                Arrays.fill(mins, Long.MAX_VALUE);
                Arrays.fill(maxs, Long.MIN_VALUE);
                for (Object c : children) {
                    Climate.Parameter[] ps = (Climate.Parameter[]) ((Mc264WorldgenAccelHooks.RTreeNodeBridge) c).marrow$parameterSpace();
                    for (int i = 0; i < 7; i++) {
                        mins[i] = Math.min(mins[i], ps[i].min());
                        maxs[i] = Math.max(maxs[i], ps[i].max());
                    }
                }
                this.space = new Climate.Parameter[7];
                for (int i = 0; i < 7; i++) {
                    this.space[i] = new Climate.Parameter(mins[i], maxs[i]);
                }
            }

            public Object[] marrow$parameterSpace() { return space; }
            public Object[] marrow$children() { return children; }
        }

        private static final class MockRTree implements Mc264WorldgenAccelHooks.RTreeBridge {
            private final Object root;
            private final ThreadLocal<Object> last = new ThreadLocal<>();
            private volatile Object flat;

            MockRTree(List<Pair<Climate.ParameterPoint, Integer>> entries) {
                List<Object> level = new ArrayList<>(entries.size());
                for (var e : entries) {
                    level.add(new MockLeaf(e.getFirst(), e.getSecond()));
                }
                while (level.size() > 1) {
                    List<Object> next = new ArrayList<>((level.size() + 5) / 6);
                    for (int i = 0; i < level.size(); i += 6) {
                        int end = Math.min(i + 6, level.size());
                        next.add(new MockSubTree(level.subList(i, end).toArray()));
                    }
                    level = next;
                }
                this.root = level.getFirst();
            }

            public Object marrow$root() { return root; }
            public ThreadLocal<Object> marrow$lastResult() { return last; }
            public Object marrow$getFlat() { return flat; }
            public void marrow$setFlat(Object v) { this.flat = v; }
        }

        private static void compare(Climate.ParameterList<Integer> vanilla, MockRTree flat,
                                    Climate.TargetPoint target) {
            Integer expected = vanilla.findValueIndex(target);
            Object actual = WorldgenAccelRuntime.tryFindClimate(flat, target);
            check(expected.equals(actual), "climate parity at " + target + " expected=" + expected + " actual=" + actual);
        }

        private static Climate.Parameter range(java.util.Random random) {
            long min = random.nextInt(20001) - 10000;
            return new Climate.Parameter(min, min + 1 + random.nextInt(4000));
        }

        // A wider offset range exercises the shortcut that vanilla singleton offsets cannot reach.
        private static final class ZeroDistanceTree implements Mc264WorldgenAccelHooks.RTreeBridge,
                Mc264WorldgenAccelHooks.RTreeLeafBridge {
            private final ThreadLocal<Object> last = new ThreadLocal<>();
            private Object flat;
            private int index = -1;

            public Object marrow$root() { return this; }
            public ThreadLocal<Object> marrow$lastResult() { return last; }
            public Object marrow$getFlat() { return flat; }
            public void marrow$setFlat(Object value) { flat = value; }
            public Object marrow$value() { return this; }
            public int marrow$getLeafIdx() { return index; }
            public void marrow$setLeafIdx(int value) { index = value; }
            public Object[] marrow$parameterSpace() {
                var z = new Climate.Parameter(0, 1);
                return new Climate.Parameter[] {z, z, z, z, z, z, z};
            }
        }

        private static void testClimate() {
            var random = new java.util.Random(2641);
            var entries = new ArrayList<Pair<Climate.ParameterPoint, Integer>>();
            for (int i = 0; i < 640; i++) {
                entries.add(Pair.of(new Climate.ParameterPoint(range(random), range(random), range(random),
                    range(random), range(random), range(random), random.nextInt(3000)), i));
            }
            var vanilla = new Climate.ParameterList<>(entries);
            var flat = new MockRTree(entries);
            long searches = WorldgenAccelState.climateFlatSearches.sum();
            for (int i = 0; i < 12000; i++) {
                compare(vanilla, flat, new Climate.TargetPoint(random.nextInt(24000) - 12000,
                    random.nextInt(24000) - 12000, random.nextInt(24000) - 12000,
                    random.nextInt(24000) - 12000, random.nextInt(24000) - 12000, random.nextInt(24000) - 12000));
            }
            if (WorldgenAccelState.STATS) {
                check(WorldgenAccelState.climateFlatSearches.sum() == searches + 12000, "all random searches accelerated");
            }
            var zero = new Climate.TargetPoint(0, 0, 0, 0, 0, 0);
            check(WorldgenAccelRuntime.tryFindClimate(flat, new Climate.TargetPoint(Long.MAX_VALUE, Long.MIN_VALUE, 0, 0, 0, 0))
                == WorldgenAccelRuntime.CLIMATE_MISS, "overflow falls back to CLIMATE_MISS");
            compare(vanilla, flat, zero);

            var z = new Climate.Parameter(0, 1);
            var left = new Climate.Parameter(-10, 0);
            var right = new Climate.Parameter(1, 11);
            var ties = List.of(Pair.of(new Climate.ParameterPoint(left, z, z, z, z, z, 0), 1),
                Pair.of(new Climate.ParameterPoint(right, z, z, z, z, z, 0), 2));
            vanilla = new Climate.ParameterList<>(ties);
            flat = new MockRTree(ties);
            for (long v : new long[] {0, -11, -10, -10, -1, 0, 1, 1, 0, 11, 12}) {
                compare(vanilla, flat, new Climate.TargetPoint(v, 0, 0, 0, 0, 0));
            }
            var synthetic = new ZeroDistanceTree();
            check(WorldgenAccelRuntime.tryFindClimate(synthetic, zero) == synthetic, "seed synthetic leaf");
            check(WorldgenAccelRuntime.tryFindClimate(synthetic, zero) == synthetic, "reuse true zero-distance hint");
            var shared = new MockRTree(ties);
            var threads = new ArrayList<java.util.concurrent.CompletableFuture<Void>>();
            for (int i = 0; i < 4; i++) {
                int expected = i % 2 + 1;
                threads.add(java.util.concurrent.CompletableFuture.runAsync(() -> {
                    WorldgenAccelRuntime.tryFindClimate(shared, new Climate.TargetPoint(expected == 1 ? -1 : 1, 0, 0, 0, 0, 0));
                    for (int n = 0; n < 1000; n++) {
                        if (!Integer.valueOf(expected).equals(WorldgenAccelRuntime.tryFindClimate(shared, zero))) {
                            throw new AssertionError("lost thread-local tie preference");
                        }
                    }
                }));
            }
            threads.forEach(java.util.concurrent.CompletableFuture::join);
            var single = new MockRTree(List.of(ties.getFirst()));
            check(Integer.valueOf(1).equals(WorldgenAccelRuntime.tryFindClimate(single, zero)), "single leaf root");
            var unsafe = new Climate.Parameter(1_000_001, 1_000_002);
            var extreme = new MockRTree(List.of(
                Pair.of(new Climate.ParameterPoint(unsafe, z, z, z, z, z, 0), 3)));
            check(WorldgenAccelRuntime.tryFindClimate(extreme, zero) == WorldgenAccelRuntime.CLIMATE_MISS,
                "out-of-range tree falls back");
            WorldgenAccelState.worldgenAccel = false;
            check(WorldgenAccelRuntime.tryFindClimate(flat, zero) == WorldgenAccelRuntime.CLIMATE_MISS,
                "disabled returns CLIMATE_MISS");
            WorldgenAccelState.worldgenAccel = true;
            PerfAccelConfig.applyConfig("vessel.profile", "vanilla_parity");
            check(WorldgenAccelRuntime.tryFindClimate(flat, zero) == WorldgenAccelRuntime.CLIMATE_MISS,
                "Vessel parity returns CLIMATE_MISS");
            PerfAccelConfig.resetFromSystemProperties();
        }

        private static final class MockHeightmap implements Mc264WorldgenAccelHooks.HeightmapBridge {
            final java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState> pred;
            final int[] heights = new int[256];
            final int[] writes = new int[256];

            MockHeightmap(java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState> pred, int minY) {
                this.pred = pred;
                Arrays.fill(this.heights, minY);
            }

            @Override public Object marrow$isOpaque() { return pred; }
            @Override public void marrow$setHeight(int x, int z, int y) {
                int idx = (z << 4) | x;
                heights[idx] = y;
                writes[idx]++;
            }
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static void testHeightmapPrime() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            var caveAir = net.minecraft.world.level.block.Blocks.CAVE_AIR.defaultBlockState();
            var water = net.minecraft.world.level.block.Blocks.WATER.defaultBlockState();
            var leaves = net.minecraft.world.level.block.Blocks.OAK_LEAVES.defaultBlockState();
            var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
            var bedrock = net.minecraft.world.level.block.Blocks.BEDROCK.defaultBlockState();
            var extraBlocks = new net.minecraft.world.level.block.state.BlockState[] {
                air, caveAir, water, leaves, stone, bedrock,
                net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.GRASS_BLOCK.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.SAND.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.GRAVEL.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.DEEPSLATE.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.GRANITE.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.DIORITE.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.ANDESITE.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.TUFF.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.COAL_ORE.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.IRON_ORE.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.GOLD_ORE.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.COPPER_ORE.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.GLASS.defaultBlockState()
            };

            java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState>[] preds =
                new java.util.function.Predicate[] {
                    net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE.isOpaque(),
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR.isOpaque(),
                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING.isOpaque(),
                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES.isOpaque(),
                    // Exotic predicate returning true for Blocks.AIR: vanilla skips Blocks.AIR before Predicate.test.
                    (java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState>) s -> true
                };

            var biomeReg = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
            var dummyBiome = new Biome.BiomeBuilder()
                .hasPrecipitation(false).temperature(0.5f).downfall(0.5f)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0x3F76E4).build())
                .mobSpawnSettings(MobSpawnSettings.EMPTY)
                .generationSettings(BiomeGenerationSettings.EMPTY).build();
            var biomeHolder = biomeReg.register(
                ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace("plains")),
                dummyBiome, RegistrationInfo.BUILT_IN);
            var biomeStrategy = net.minecraft.world.level.chunk.Strategy.createForBiomes(biomeReg.asHolderIdMap());
            var blockStrategy = net.minecraft.world.level.chunk.Strategy.createForBlockStates(net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY);

            var rng = new java.util.Random(2641007L);
            int minSecY = -4;
            int minY = minSecY << 4;
            int numSecs = 8;

            // Test 32 randomized multi-section chunks exercising ZeroBit (air/water/stone),
            // 4-bit LinearPalette, 5-bit HashMapPalette (20 entries), and unbridged fallback.
            for (int trial = 0; trial < 32; trial++) {
                var sections = new net.minecraft.world.level.chunk.LevelChunkSection[numSecs];
                var pals = new net.minecraft.world.level.chunk.Palette[numSecs];
                var stors = new net.minecraft.util.BitStorage[numSecs];
                for (int s = 0; s < numSecs; s++) {
                    var biomes = new net.minecraft.world.level.chunk.PalettedContainer<>(biomeHolder, biomeStrategy);
                    var states = new net.minecraft.world.level.chunk.PalettedContainer<>(air, blockStrategy);
                    var sec = new net.minecraft.world.level.chunk.LevelChunkSection(states, biomes);
                    int mode = (trial + s) % 6;
                    if (mode == 0) {
                        // Empty air section (ZeroBitStorage air).
                        pals[s] = net.minecraft.world.level.chunk.SingleValuePalette.create(0, List.of(air));
                        stors[s] = new net.minecraft.util.ZeroBitStorage(4096);
                    } else if (mode == 1) {
                        // Uniform water (ZeroBitStorage non-air, transparent to OCEAN_FLOOR).
                        for (int y = 0; y < 16; y++)
                            for (int z = 0; z < 16; z++)
                                for (int x = 0; x < 16; x++) sec.setBlockState(x, y, z, water, false);
                        pals[s] = net.minecraft.world.level.chunk.SingleValuePalette.create(0, List.of(water));
                        stors[s] = new net.minecraft.util.ZeroBitStorage(4096);
                    } else if (mode == 2) {
                        // Uniform stone (ZeroBitStorage opaque to all).
                        for (int y = 0; y < 16; y++)
                            for (int z = 0; z < 16; z++)
                                for (int x = 0; x < 16; x++) sec.setBlockState(x, y, z, stone, false);
                        pals[s] = net.minecraft.world.level.chunk.SingleValuePalette.create(0, List.of(stone));
                        stors[s] = new net.minecraft.util.ZeroBitStorage(4096);
                    } else if (mode == 3 || mode == 4) {
                        // 4-bit LinearPalette (6 entries: air, caveAir, water, leaves, stone, bedrock).
                        var lin = net.minecraft.world.level.chunk.LinearPalette.create(4, List.of(air, caveAir, water, leaves, stone, bedrock));
                        var sbs = new net.minecraft.util.SimpleBitStorage(4, 4096);
                        for (int y = 0; y < 16; y++) {
                            for (int z = 0; z < 16; z++) {
                                // Leave some full-air rows (word == 0L) to exercise 1-cycle zero-row skip.
                                if (mode == 3 && ((y + z + trial) & 3) == 0) continue;
                                for (int x = 0; x < 16; x++) {
                                    int r = rng.nextInt(16);
                                    int id = r < 9 ? 0 : (r - 8) % 6;
                                    var st = extraBlocks[id];
                                    if (id != 0) sec.setBlockState(x, y, z, st, false);
                                    sbs.set((y << 8) | (z << 4) | x, id);
                                }
                            }
                        }
                        pals[s] = lin;
                        stors[s] = sbs;
                    } else {
                        // 5-bit HashMapPalette (20 entries > LINEAR_PALETTE_LIMIT, exercises lazy palMask).
                        var hmPal = net.minecraft.world.level.chunk.HashMapPalette.create(5, Arrays.asList(extraBlocks));
                        var sbs = new net.minecraft.util.SimpleBitStorage(5, 4096);
                        for (int y = 0; y < 16; y++) {
                            for (int z = 0; z < 16; z++) {
                                for (int x = 0; x < 16; x++) {
                                    int r = rng.nextInt(28);
                                    int id = r < 10 ? 0 : r % extraBlocks.length;
                                    var st = extraBlocks[id];
                                    if (id != 0) sec.setBlockState(x, y, z, st, false);
                                    sbs.set((y << 8) | (z << 4) | x, id);
                                }
                            }
                        }
                        pals[s] = hmPal;
                        stors[s] = sbs;
                    }
                    sections[s] = sec;
                }

                // Reference vanilla top-down scan.
                int topSecIdx = numSecs - 1;
                while (topSecIdx >= 0 && sections[topSecIdx].hasOnlyAir()) topSecIdx--;
                int[][] expected = new int[preds.length][256];
                for (int p = 0; p < preds.length; p++) Arrays.fill(expected[p], minY);
                if (topSecIdx >= 0) {
                    int startY = ((minSecY + topSecIdx) << 4) + 15;
                    for (int x = 0; x < 16; x++) {
                        for (int z = 0; z < 16; z++) {
                            int rem = (1 << preds.length) - 1;
                            for (int y = startY; y >= minY && rem != 0; y--) {
                                int si = (y >> 4) - minSecY;
                                var sec = sections[si];
                                var st = sec.hasOnlyAir() ? air : sec.getBlockState(x, y & 15, z);
                                if (st.is(net.minecraft.world.level.block.Blocks.AIR)) continue;
                                for (int p = 0; p < preds.length; p++) {
                                    if ((rem & (1 << p)) != 0 && preds[p].test(st)) {
                                        expected[p][(z << 4) | x] = y + 1;
                                        rem &= ~(1 << p);
                                    }
                                }
                            }
                        }
                    }
                }

                // Compare both fast-path (explicit Palette/BitStorage) and unbridged fallback path.
                for (boolean useFast : new boolean[] { true, false }) {
                    var mocks = new MockHeightmap[preds.length];
                    for (int p = 0; p < preds.length; p++) mocks[p] = new MockHeightmap(preds[p], minY);
                    if (topSecIdx >= 0) {
                        WorldgenAccelRuntime.primeHeightmapsSections(
                            sections, minSecY, topSecIdx, mocks, preds, preds.length,
                            useFast ? pals : null, useFast ? stors : null);
                    }
                    for (int p = 0; p < preds.length; p++) {
                        check(Arrays.equals(expected[p], mocks[p].heights),
                            "heightmap parity trial=" + trial + " pred=" + p + " fast=" + useFast);
                    }
                }
            }
            // #3977 (full CP): Repeated 4-bit rows with rotated air indices (palMask[0] != 0),
            // section-boundary palette remaps sharing identical raw words, and never-matching predicate.
            {
                java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState>[] p3977 =
                    new java.util.function.Predicate[] {
                        net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE.isOpaque(),
                        net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR.isOpaque(),
                        net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING.isOpaque(),
                        net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES.isOpaque(),
                        (java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState>) s -> false
                    };
                var secs = new net.minecraft.world.level.chunk.LevelChunkSection[2];
                var pals = new net.minecraft.world.level.chunk.Palette[2];
                var stors = new net.minecraft.util.BitStorage[2];
                // Upper section (s=1): id 0 = water, id 1 = air, id 2 = leaves (repeated across ly=15..0).
                // Lower section (s=0): SAME raw word (all 0s), but id 0 = stone, id 1 = caveAir!
                // Must NOT skip ly=15 of s=0 because palette changed across the section boundary.
                List<net.minecraft.world.level.block.state.BlockState> upperList = List.of(water, air, leaves);
                List<net.minecraft.world.level.block.state.BlockState> lowerList = List.of(stone, caveAir, bedrock);
                for (int s = 0; s < 2; s++) {
                    var biomes = new net.minecraft.world.level.chunk.PalettedContainer<>(biomeHolder, biomeStrategy);
                    var states = new net.minecraft.world.level.chunk.PalettedContainer<>(air, blockStrategy);
                    var sec = new net.minecraft.world.level.chunk.LevelChunkSection(states, biomes);
                    var list = s == 1 ? upperList : lowerList;
                    var sbs = new net.minecraft.util.SimpleBitStorage(4, 4096);
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                int id = (s == 1 && y >= 10) ? 1 : (s == 1 && z == 3 && (y == 5 || y == 4 || y == 3) ? 2 : 0);
                                sec.setBlockState(x, y, z, list.get(id), false);
                                sbs.set((y << 8) | (z << 4) | x, id);
                            }
                        }
                    }
                    secs[s] = sec;
                    pals[s] = net.minecraft.world.level.chunk.LinearPalette.create(4, list);
                    stors[s] = sbs;
                }
                var fastM = new MockHeightmap[p3977.length];
                var refM = new MockHeightmap[p3977.length];
                for (int p = 0; p < p3977.length; p++) {
                    fastM[p] = new MockHeightmap(p3977[p], 0);
                    refM[p] = new MockHeightmap(p3977[p], 0);
                }
                WorldgenAccelRuntime.primeHeightmapsSections(secs, 0, 1, fastM, p3977, p3977.length, pals, stors);
                WorldgenAccelRuntime.primeHeightmapsSections(secs, 0, 1, refM, p3977, p3977.length, null, null);
                for (int p = 0; p < p3977.length; p++) {
                    check(Arrays.equals(refM[p].heights, fastM[p].heights),
                        "i3977: rotated/boundary heightmap parity pred=" + p);
                    check(Arrays.equals(refM[p].writes, fastM[p].writes),
                        "i3977: rotated/boundary write-count parity pred=" + p);
                    for (int w : fastM[p].writes) {
                        if (w > 1) check(false, "i3977: duplicate write pred=" + p + " count=" + w);
                    }
                }
            }

            check(WorldgenAccelRuntime.tryPrimeHeightmaps(null, java.util.Set.of()) == false, "null chunk falls back");
            WorldgenAccelState.worldgenAccel = false;
            check(WorldgenAccelRuntime.tryPrimeHeightmaps(null, null) == false, "disabled falls back");
            WorldgenAccelState.worldgenAccel = true;
        }

        private static void testIssue3977Packed4BitRowSkipStandalone() {
            // Slim-CP-safe (never touches Heightmap.Types or Bootstrap): verify
            // scanPacked4BitHeightmapSection matches a naive top-down 4-bit scan across
            // repeated rows, W -> 0 -> W gaps, palMask[0] != 0 (word == 0L at ly=15),
            // out-of-range nibble IDs (>= palSize), partial rowActive, and up to 31 predicates.
            var rng = new java.util.Random(0x3977_2641L);
            for (int trial = 0; trial < 120; trial++) {
                int n = (trial % 6 == 0) ? 31 : 1 + (trial % 5);
                int allMask = (n == 31) ? 0x7FFF_FFFF : ((1 << n) - 1);
                int palSize = 1 + rng.nextInt(16);
                int[] palMask = new int[16];
                for (int id = 0; id < palSize; id++) {
                    int r = rng.nextInt(4);
                    palMask[id] = r == 0 ? 0 : (r == 1 ? allMask : (rng.nextInt() & allMask));
                }
                if (trial % 3 == 0) palMask[0] = 0;
                else if (trial % 3 == 1) palMask[0] = allMask & ~1; // non-zero id 0 (e.g. water)
                long[] raw = new long[256];
                for (int z = 0; z < 16; z++) {
                    long cur = 0L;
                    for (int ly = 15; ly >= 0; ly--) {
                        int mode = rng.nextInt(5);
                        if (ly < 15 && (mode == 0 || mode == 1)) {
                            raw[(ly << 4) | z] = cur; // repeat row above
                        } else if (mode == 2) {
                            raw[(ly << 4) | z] = 0L; // zero row (tests W -> 0 -> W and !skipZero)
                            if (trial % 2 == 0) cur = 0L;
                        } else if (mode == 3) {
                            long w = 0L;
                            for (int x = 0; x < 16; x++) {
                                int id = rng.nextInt(palSize);
                                w |= ((long) id) << (x << 2);
                            }
                            raw[(ly << 4) | z] = w;
                            cur = w;
                        } else {
                            // Includes occasional nibble >= palSize (defensive skip).
                            long w = rng.nextLong();
                            raw[(ly << 4) | z] = w;
                            cur = w;
                        }
                    }
                }
                int[] remRef = new int[256];
                short[] actRef = new short[16];
                int activeRef = 0;
                for (int z = 0; z < 16; z++) {
                    int rb = 0;
                    for (int x = 0; x < 16; x++) {
                        int m = (trial % 4 == 0 && rng.nextInt(3) == 0) ? 0 : (allMask & (rng.nextBoolean() ? allMask : rng.nextInt()));
                        if (trial % 4 != 0) m = allMask;
                        remRef[(z << 4) | x] = m;
                        if (m != 0) {
                            rb |= 1 << x;
                            activeRef++;
                        }
                    }
                    actRef[z] = (short) rb;
                }
                int[] remFast = remRef.clone();
                short[] actFast = actRef.clone();
                var refB = new MockHeightmap[n];
                var fastB = new MockHeightmap[n];
                for (int p = 0; p < n; p++) {
                    refB[p] = new MockHeightmap(null, -999);
                    fastB[p] = new MockHeightmap(null, -999);
                }
                int secBaseY = (trial - 4) * 16;
                // Naive reference scan (no row skipping).
                for (int ly = 15; ly >= 0; ly--) {
                    int y1 = secBaseY + ly + 1;
                    for (int z = 0; z < 16; z++) {
                        long word = raw[(ly << 4) | z];
                        for (int x = 0; x < 16; x++) {
                            int xz = (z << 4) | x;
                            int rem = remRef[xz];
                            if (rem == 0) continue;
                            int id = (int) (word >>> (x << 2)) & 0xF;
                            if (id >= palSize) continue;
                            int hit = rem & palMask[id];
                            if (hit != 0) {
                                for (int p = 0; p < n; p++) {
                                    if ((hit & (1 << p)) != 0) refB[p].marrow$setHeight(x, z, y1);
                                }
                                rem &= ~hit;
                                remRef[xz] = rem;
                                if (rem == 0) {
                                    actRef[z] = (short) (actRef[z] & ~(1 << x));
                                    activeRef--;
                                }
                            }
                        }
                    }
                }
                int activeFast = WorldgenAccelRuntime.scanPacked4BitHeightmapSection(
                    raw, palMask, palSize, secBaseY, remFast, actFast,
                    countActive(actFast), fastB);
                boolean ok = activeFast == activeRef
                    && Arrays.equals(remRef, remFast)
                    && Arrays.equals(actRef, actFast);
                for (int p = 0; p < n && ok; p++) {
                    ok = Arrays.equals(refB[p].heights, fastB[p].heights)
                        && Arrays.equals(refB[p].writes, fastB[p].writes);
                    for (int w : fastB[p].writes) {
                        if (w > 1) { ok = false; break; }
                    }
                }
                check(ok, "i3977 standalone 4-bit parity trial=" + trial + " n=" + n + " palSize=" + palSize);
            }
        }

        private static int countActive(short[] rowActive) {
            int c = 0;
            for (short s : rowActive) c += Integer.bitCount(s & 0xFFFF);
            return c;
        }

        static int runAll() {
            checks = 0;
            boolean orig = WorldgenAccelState.worldgenAccel;
            try {
                if (!WorldgenAccelState.FORCE) {
                    check(!WorldgenAccelState.worldgenAccel, "worldgenAccel defaults to false");
                    check(!WorldgenAccelState.isActive(), "isActive defaults to false");
                }
                var dis = WorldgenAccelState.parseDisableSet(
                    " worldgen_biome_snapshot , WORLDGEN_PALETTE_PACK , worldgen_heightmap_prime ,, ");
                check(dis.size() == 3
                    && dis.contains("worldgen_biome_snapshot")
                    && dis.contains("worldgen_palette_pack")
                    && dis.contains("worldgen_heightmap_prime"), "parseDisableSet trims/lowercases");
                check(WorldgenAccelState.parseDisableSet(null).isEmpty(), "parseDisableSet null");
                check(WorldgenAccelState.parseDisableSet("").isEmpty(), "parseDisableSet empty");

                // Vessel master-off and vanilla_parity bypass.
                WorldgenAccelState.worldgenAccel = true;
                com.marrow.hostcore.PerfAccelConfig.resetFromSystemProperties();
                check(WorldgenAccelState.isActive(), "active when enabled and Vessel not off");
                com.marrow.hostcore.PerfAccelConfig.applyConfig("vessel.enabled", "false");
                check(!WorldgenAccelState.isActive(), "bypassed when vessel.enabled=false");
                com.marrow.hostcore.PerfAccelConfig.applyConfig("vessel.enabled", "true");
                check(WorldgenAccelState.isActive(), "active when vessel.enabled=true");
                com.marrow.hostcore.PerfAccelConfig.applyConfig("vessel.profile", "vanilla_parity");
                check(!WorldgenAccelState.isActive(), "bypassed when vessel.profile=vanilla_parity");
                com.marrow.hostcore.PerfAccelConfig.applyConfig("vessel.profile", "off");
                check(!WorldgenAccelState.isActive(), "bypassed when vessel.profile=off");
                com.marrow.hostcore.PerfAccelConfig.resetFromSystemProperties();
                check(WorldgenAccelState.isActive(), "active after reset");
                for (String prof : new String[] { "safe", "safe_mode", "balanced", "max", "low_memory", "full" }) {
                    PerfAccelConfig.resetFromSystemProperties();
                    PerfAccelConfig.applyConfig("vessel.profile", prof);
                    check(!PerfAccelConfig.isVesselWorldgenAccelDisabled() && WorldgenAccelState.isActive(),
                        "profile " + prof + " keeps WorldgenAccel active");
                }
                PerfAccelConfig.resetFromSystemProperties();
                PerfAccelConfig.applyConfig("worldgen_accel.enabled", "false");
                check(!WorldgenAccelState.isActive(), "worldgen_accel.enabled=false bypasses WorldgenAccelState");
                PerfAccelConfig.applyConfig("vessel.worldgen_accel", "true");
                check(WorldgenAccelState.isActive(), "canonical vessel.worldgen_accel=true overrides alias");
                PerfAccelConfig.applyConfig("vessel.worldgen_accel", "false");
                check(!WorldgenAccelState.isActive(), "vessel.worldgen_accel=false bypasses WorldgenAccelState");
                PerfAccelConfig.resetFromSystemProperties();
                WorldgenAccelState.syncFromVessel(true);
                check(WorldgenAccelState.worldgenAccel == !WorldgenAccelState.EXPLICIT_OFF,
                    "syncFromVessel(true) enables unless EXPLICIT_OFF");
                WorldgenAccelState.syncFromVessel(false);
                check(WorldgenAccelState.worldgenAccel == WorldgenAccelState.FORCE,
                    "syncFromVessel(false) restores FORCE");
                WorldgenAccelState.worldgenAccel = true;
                check(!WorldgenAccelRuntime.tryPrimeHeightmaps(null, java.util.Set.of()),
                    "null chunk falls back");
                WorldgenAccelState.worldgenAccel = false;
                check(!WorldgenAccelRuntime.tryPrimeHeightmaps(null, null),
                    "disabled falls back");
                WorldgenAccelState.worldgenAccel = true;
                testIssue3977Packed4BitRowSkipStandalone();
                if (hasRuntimeDeps()) {
                    testClimate();
                    testHeightmapPrime();
                }
            } finally {
                com.marrow.hostcore.PerfAccelConfig.resetFromSystemProperties();
                WorldgenAccelState.worldgenAccel = orig;
            }
            return checks;
        }
    }
}
