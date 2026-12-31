package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Focused tests for {@link PerfAccelConfig#loadVesselPremainConfig(Path)} and premain precedence
 * ({@code explicit -Dmarrow.* JVM property > vessel.bcfg > default}) across render-distance,
 * worldgen, light residency, and local net-sync knobs.
 */
public final class PerfAccelVesselBcfgTest {

    private static final String[] MANAGED_PROPS = {
        Mc264RenderDistanceHooks.PROP_MAX_RENDER_DISTANCE,
        "marrow.accel.worldgen",
        "marrow.accel.worldgen.compress_dormant",
        "marrow.accel.worldgen.cold_spill",
        "marrow.accel.worldgen.cold_spill.unload",
        "marrow.accel.features",
        "marrow.accel.features.parallel",
        "marrow.accel.storage",
        "marrow.storage.compression",
        "marrow.accel.light",
        "marrow.accel.light.residency",
        "marrow.accel.net_sync",
        "marrow.accel.net_sync.local_max_chunks_per_tick",
        "marrow.accel.disable",
        "marrow.vessel.enabled",
        "marrow.vessel.profile",
        "marrow.vessel.worldgen_accel",
        "marrow.vessel.feature_accel",
        "marrow.vessel.storage_accel",
        "marrow.vessel.light_accel",
        "marrow.vessel.net_sync_accel",
    };

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void writeVesselBcfg(Path gameDir, String content) throws Exception {
        Path cfgDir = gameDir.resolve("config");
        Files.createDirectories(cfgDir);
        Files.writeString(cfgDir.resolve("vessel.bcfg"), content, StandardCharsets.UTF_8);
    }

    private static void clearManagedProps() {
        for (String k : MANAGED_PROPS) {
            System.clearProperty(k);
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> saved = new LinkedHashMap<>();
        for (String k : MANAGED_PROPS) {
            saved.put(k, System.getProperty(k));
        }
        Path tmp = Files.createTempDirectory("marrow-vessel-bcfg-test-");
        try {
            testMissingMalformedOversizedAndSymlink(tmp);
            testBarePrefixedAndSectionParsing(tmp);
            testJvmPrecedenceAndDisableFlags(tmp);
            testMasterProfileAndPerModuleBypass(tmp);
            testRuntimeApplyConfigCannotFlipFrozenStartupKnobs(tmp);
            System.out.println("PerfAccelVesselBcfgTest: PASS");
        } finally {
            for (Map.Entry<String, String> e : saved.entrySet()) {
                if (e.getValue() == null) {
                    System.clearProperty(e.getKey());
                } else {
                    System.setProperty(e.getKey(), e.getValue());
                }
            }
            PerfAccelConfig.resetFromSystemProperties();
            deleteTree(tmp);
        }
    }

    private static void testMissingMalformedOversizedAndSymlink(Path root) throws Exception {
        clearManagedProps();
        PerfAccelConfig.resetFromSystemProperties();

        // Missing file -> 0 loaded, all defaults.
        Path missing = root.resolve("missing");
        Files.createDirectories(missing);
        check(PerfAccelConfig.loadVesselPremainConfig(missing) == 0, "missing file loads 0");
        assertDefaults("missing");

        // Malformed lines are skipped silently; valid lines still load.
        Path malformed = root.resolve("malformed");
        writeVesselBcfg(malformed, "\uFEFF# comment\n; semi\n// slash\nnot_a_pair\n=orphan\nmax_render_distance = abc\nlocal_max_chunks_per_tick = nope\n");
        check(PerfAccelConfig.loadVesselPremainConfig(malformed) == 2, "malformed valid keys still load");
        check(Mc264RenderDistanceHooks.configuredMaxRenderDistance() == 32, "invalid rd falls back to 32");
        check(PerfAccelConfig.resolveNetSyncLocalMaxChunksPerTick() == 64, "invalid local_max falls back to 64");

        // Oversized (> 64 KiB) file is ignored silently.
        Path huge = root.resolve("huge");
        StringBuilder sb = new StringBuilder(70_000);
        sb.append("max_render_distance = 96\n");
        while (sb.length() < 66_000) {
            sb.append("# padding line for oversized vessel.bcfg test\n");
        }
        writeVesselBcfg(huge, sb.toString());
        check(PerfAccelConfig.loadVesselPremainConfig(huge) == 0, "oversized file skipped");
        assertDefaults("oversized");

        // Invalid UTF-8 bytes fail silently.
        Path badUtf8 = root.resolve("bad-utf8");
        Files.createDirectories(badUtf8.resolve("config"));
        Files.write(badUtf8.resolve("config").resolve("vessel.bcfg"),
            new byte[] { 'm', 'a', 'x', '_', 'r', 'e', 'n', 'd', 'e', 'r', '_', 'd', 'i', 's', 't', 'a', 'n', 'c', 'e', '=', '6', '4', '\n', (byte) 0xFF, (byte) 0xFE });
        check(PerfAccelConfig.loadVesselPremainConfig(badUtf8) == 0, "invalid UTF-8 vessel.bcfg rejected");
        assertDefaults("bad-utf8");

        // Symlinked vessel.bcfg and symlinked config/ dir are rejected via NOFOLLOW_LINKS.
        Path target = root.resolve("real-vessel.bcfg");
        Files.writeString(target, "max_render_distance = 96\ncold_spill = true\n", StandardCharsets.UTF_8);
        Path symDir = root.resolve("symlinked");
        Files.createDirectories(symDir.resolve("config"));
        Path realCfgDir = root.resolve("real-config-dir");
        Files.createDirectories(realCfgDir);
        Files.writeString(realCfgDir.resolve("vessel.bcfg"), "max_render_distance = 96\ncold_spill = true\n", StandardCharsets.UTF_8);
        Path symCfgParent = root.resolve("symlinked-cfg-dir");
        Files.createDirectories(symCfgParent);
        try {
            Files.createSymbolicLink(symDir.resolve("config").resolve("vessel.bcfg"), target);
            check(PerfAccelConfig.loadVesselPremainConfig(symDir) == 0, "symlinked vessel.bcfg rejected");
            assertDefaults("symlink-file");
            Files.createSymbolicLink(symCfgParent.resolve("config"), realCfgDir);
            check(PerfAccelConfig.loadVesselPremainConfig(symCfgParent) == 0, "symlinked config/ dir rejected");
            assertDefaults("symlink-dir");
        } catch (FileSystemException | UnsupportedOperationException | SecurityException ignored) {
            // Filesystems or non-admin Windows runs without symlink privileges skip only the symlink assertions.
        }
    }

    private static void testBarePrefixedAndSectionParsing(Path root) throws Exception {
        clearManagedProps();
        PerfAccelConfig.resetFromSystemProperties();

        // Bare subkeys (written by Marrow mod_cfg persistence / Mod Config UI).
        Path bare = root.resolve("bare");
        writeVesselBcfg(bare,
            "# Marrow mod configuration (vessel)\n"
            + "max_render_distance = 64\n"
            + "compress_dormant = true\n"
            + "cold_spill = true\n"
            + "cold_spill_unload = true\n"
            + "features_parallel = true\n"
            + "storage_compression = \"lz4\"\n"
            + "light_residency = \"mmap_col\"\n"
            + "local_max_chunks_per_tick = 256\n"
            + "unrelated_key = 999\n");
        check(PerfAccelConfig.loadVesselPremainConfig(bare) == 8, "bare keys load 8 tracked entries");
        check(Mc264RenderDistanceHooks.configuredMaxRenderDistance() == 64, "bare rd=64");
        check(Mc264RenderDistanceHooks.targetClasses(false, Mc264RenderDistanceHooks.configuredMaxRenderDistance()).size() == 4,
            "rd=64 enables client RD patch targets");
        check(PerfAccelConfig.resolveWorldgenCompressDormant(), "bare compress_dormant=true");
        check(PerfAccelConfig.resolveWorldgenColdSpill(), "bare cold_spill=true");
        check(PerfAccelConfig.resolveWorldgenColdSpillUnload(), "bare cold_spill_unload=true");
        check(Mc264WorldgenAccelHooks.targetClasses(true).contains(Mc264WorldgenAccelHooks.CLS_LEVEL_CHUNK),
            "bare cold_spill=true enables cold targets");
        check(PerfAccelConfig.resolveFeaturesParallel(), "bare features_parallel=true");
        check(Mc264FeatureAccelHooks.parallelRequested(), "bare features_parallel enables parallel hooks");
        check(Mc264FeatureAccelHooks.targetClasses(true).contains("net/minecraft/world/level/chunk/status/ChunkStatusTasks"),
            "bare features_parallel adds ChunkStatusTasks target");
        check("lz4".equals(PerfAccelConfig.resolveStorageCompression()), "bare storage_compression=lz4");
        check("mmap_col".equals(PerfAccelConfig.resolveLightResidency()), "bare light_residency=mmap_col");
        check(Mc264LightAccelHooks.residencyRequested(), "bare light_residency enables light residency hooks");
        check(PerfAccelConfig.resolveNetSyncLocalMaxChunksPerTick() == 256, "bare local_max=256");

        // vessel.-prefixed keys and clamping.
        Path prefixed = root.resolve("prefixed");
        writeVesselBcfg(prefixed,
            "vessel.max_render_distance = 200\n"
            + "vessel.light_residency = RAM\n"
            + "vessel.storage_compression = ZLIB4\n"
            + "vessel.local_max_chunks_per_tick = 999\n");
        check(PerfAccelConfig.loadVesselPremainConfig(prefixed) == 4, "prefixed keys load 4 entries");
        check(Mc264RenderDistanceHooks.configuredMaxRenderDistance() == 125, "prefixed rd clamped to 125");
        check(!PerfAccelConfig.resolveWorldgenColdSpill(), "cold_spill resets to false on reload");
        check(!PerfAccelConfig.resolveWorldgenColdSpillUnload(), "cold_spill_unload resets to false on reload");
        check(!PerfAccelConfig.resolveFeaturesParallel(), "features_parallel resets to false on reload");
        check("deflate4".equals(PerfAccelConfig.resolveStorageCompression()), "prefixed storage_compression canonicalized");
        check("ram".equals(PerfAccelConfig.resolveLightResidency()), "prefixed light_residency canonicalized");
        check(PerfAccelConfig.resolveNetSyncLocalMaxChunksPerTick() == 512, "local_max clamped to 512");

        // [vessel] section header syntax.
        Path sectioned = root.resolve("sectioned");
        writeVesselBcfg(sectioned, "[vessel]\nmax_render_distance = 48\nlocal_max_chunks_per_tick = 16\nstorage_compression = bogus\n");
        check(PerfAccelConfig.loadVesselPremainConfig(sectioned) == 3, "[vessel] section loads 3 entries");
        check(Mc264RenderDistanceHooks.configuredMaxRenderDistance() == 48, "sectioned rd=48");
        check(PerfAccelConfig.resolveNetSyncLocalMaxChunksPerTick() == 64, "local_max clamped to floor 64");
        check("auto".equals(PerfAccelConfig.resolveStorageCompression()), "invalid storage_compression falls back to auto");
    }

    private static void testJvmPrecedenceAndDisableFlags(Path root) throws Exception {
        clearManagedProps();
        Path dir = root.resolve("prec");
        writeVesselBcfg(dir,
            "enabled = true\n"
            + "max_render_distance = 96\n"
            + "compress_dormant = true\n"
            + "cold_spill = true\n"
            + "cold_spill_unload = true\n"
            + "features_parallel = true\n"
            + "storage_compression = lz4\n"
            + "light_residency = mmap_col\n"
            + "local_max_chunks_per_tick = 256\n");

        // Explicit JVM properties override vessel.bcfg in both directions (including turning off).
        System.setProperty(Mc264RenderDistanceHooks.PROP_MAX_RENDER_DISTANCE, "32");
        System.setProperty("marrow.accel.worldgen.compress_dormant", "false");
        System.setProperty("marrow.accel.worldgen.cold_spill", "false");
        System.setProperty("marrow.accel.worldgen.cold_spill.unload", "false");
        System.setProperty("marrow.accel.features.parallel", "false");
        System.setProperty("marrow.storage.compression", "vanilla");
        System.setProperty("marrow.accel.light.residency", "off");
        System.setProperty("marrow.accel.net_sync.local_max_chunks_per_tick", "128");
        PerfAccelConfig.resetFromSystemProperties();
        PerfAccelConfig.loadVesselPremainConfig(dir);

        check(Mc264RenderDistanceHooks.configuredMaxRenderDistance() == 32, "JVM rd=32 overrides bcfg 96");
        check(!PerfAccelConfig.resolveWorldgenCompressDormant(), "JVM compress_dormant=false overrides bcfg");
        check(!PerfAccelConfig.resolveWorldgenColdSpill(), "JVM cold_spill=false overrides bcfg");
        check(!PerfAccelConfig.resolveWorldgenColdSpillUnload(), "JVM cold_spill.unload=false overrides bcfg");
        check(!Mc264WorldgenAccelHooks.targetClasses(true).contains(Mc264WorldgenAccelHooks.CLS_LEVEL_CHUNK),
            "JVM cold_spill=false keeps cold targets untouched");
        check(!PerfAccelConfig.resolveFeaturesParallel(), "JVM features.parallel=false overrides bcfg");
        check(!Mc264FeatureAccelHooks.parallelRequested(), "JVM features.parallel=false disables parallel hooks");
        check("vanilla".equals(PerfAccelConfig.resolveStorageCompression()), "JVM storage.compression=vanilla overrides bcfg");
        check("off".equals(PerfAccelConfig.resolveLightResidency()), "JVM light.residency=off overrides bcfg");
        check(!Mc264LightAccelHooks.residencyRequested(), "JVM light.residency=off disables residency hooks");
        check(PerfAccelConfig.resolveNetSyncLocalMaxChunksPerTick() == 128, "JVM local_max=128 overrides bcfg 256");

        // Explicit -Dmarrow.accel.features=false suppresses bcfg features_parallel=true.
        clearManagedProps();
        System.setProperty("marrow.accel.features", "false");
        PerfAccelConfig.resetFromSystemProperties();
        PerfAccelConfig.loadVesselPremainConfig(dir);
        check(!PerfAccelConfig.resolveFeaturesParallel(), "JVM accel.features=false suppresses features_parallel");
        check(!Mc264FeatureAccelHooks.parallelRequested(), "JVM accel.features=false keeps parallel hooks off");

        // Ablation tokens and explicit module JVM opt-outs disable premain hooks even with bcfg enabled.
        clearManagedProps();
        System.setProperty("marrow.accel.disable", "worldgen_cold_spill,light_residency,feature_parallel");
        PerfAccelConfig.resetFromSystemProperties();
        PerfAccelConfig.loadVesselPremainConfig(dir);
        check(!Mc264WorldgenAccelHooks.targetClasses(true).contains(Mc264WorldgenAccelHooks.CLS_LEVEL_CHUNK),
            "disable token worldgen_cold_spill suppresses cold targets");
        check(!Mc264LightAccelHooks.residencyRequested(), "disable token light_residency suppresses hooks");
        check(!Mc264FeatureAccelHooks.parallelRequested(), "disable token feature_parallel suppresses hooks");

        // Explicit -Dmarrow.vessel.enabled=false overrides bcfg enabled=true.
        clearManagedProps();
        System.setProperty("marrow.vessel.enabled", "false");
        PerfAccelConfig.resetFromSystemProperties();
        PerfAccelConfig.loadVesselPremainConfig(dir);
        assertDefaults("JVM -Dmarrow.vessel.enabled=false overrides bcfg");

        // Explicit -Dmarrow.vessel.enabled=true overrides bcfg enabled=false.
        clearManagedProps();
        writeVesselBcfg(dir, "enabled = false\nmax_render_distance = 64\n");
        System.setProperty("marrow.vessel.enabled", "true");
        PerfAccelConfig.resetFromSystemProperties();
        PerfAccelConfig.loadVesselPremainConfig(dir);
        check(Mc264RenderDistanceHooks.configuredMaxRenderDistance() == 64,
            "JVM -Dmarrow.vessel.enabled=true overrides bcfg enabled=false");
    }

    private static void testMasterProfileAndPerModuleBypass(Path root) throws Exception {
        clearManagedProps();
        Path dir = root.resolve("bypass");

        // Master off and vanilla_parity/off profiles bypass all 5 knobs.
        for (String header : new String[] { "enabled = false\n", "profile = off\n", "profile = vanilla_parity\n" }) {
            writeVesselBcfg(dir,
                header
                + "max_render_distance = 96\n"
                + "compress_dormant = true\n"
                + "cold_spill = true\n"
                + "cold_spill_unload = true\n"
                + "features_parallel = true\n"
                + "storage_compression = lz4\n"
                + "light_residency = mmap_col\n"
                + "local_max_chunks_per_tick = 256\n");
            PerfAccelConfig.resetFromSystemProperties();
            PerfAccelConfig.loadVesselPremainConfig(dir);
            assertDefaults("bypass " + header.trim());
        }

        // Per-module opt-outs bypass only their owning subsystem.
        writeVesselBcfg(dir,
            "max_render_distance = 80\n"
            + "worldgen_accel = false\n"
            + "compress_dormant = true\n"
            + "cold_spill = true\n"
            + "cold_spill_unload = true\n"
            + "feature_accel = false\n"
            + "features_parallel = true\n"
            + "storage_accel = false\n"
            + "storage_compression = lz4\n"
            + "light_accel = false\n"
            + "light_residency = mmap_col\n"
            + "net_sync_accel = false\n"
            + "local_max_chunks_per_tick = 256\n");
        PerfAccelConfig.resetFromSystemProperties();
        PerfAccelConfig.loadVesselPremainConfig(dir);
        check(Mc264RenderDistanceHooks.configuredMaxRenderDistance() == 80, "per-module off keeps rd=80");
        check(!PerfAccelConfig.resolveWorldgenCompressDormant(), "worldgen_accel=false bypasses compress_dormant");
        check(!PerfAccelConfig.resolveWorldgenColdSpill(), "worldgen_accel=false bypasses cold_spill");
        check(!PerfAccelConfig.resolveWorldgenColdSpillUnload(), "worldgen_accel=false bypasses cold_spill_unload");
        check(!Mc264WorldgenAccelHooks.targetClasses(true).contains(Mc264WorldgenAccelHooks.CLS_LEVEL_CHUNK),
            "worldgen_accel=false keeps cold targets untouched");
        check(!PerfAccelConfig.resolveFeaturesParallel(), "feature_accel=false bypasses features_parallel");
        check(!Mc264FeatureAccelHooks.parallelRequested(), "feature_accel=false keeps parallel hooks off");
        check("auto".equals(PerfAccelConfig.resolveStorageCompression()), "storage_accel=false bypasses storage_compression");
        check("off".equals(PerfAccelConfig.resolveLightResidency()), "light_accel=false bypasses light_residency");
        check(!Mc264LightAccelHooks.residencyRequested(), "light_accel=false keeps light residency hooks off");
        check(PerfAccelConfig.resolveNetSyncLocalMaxChunksPerTick() == 64, "net_sync_accel=false bypasses local_max");
    }

    private static void testRuntimeApplyConfigCannotFlipFrozenStartupKnobs(Path root) throws Exception {
        clearManagedProps();

        // 1. Frozen ON at premain: runtime applyConfig (e.g., Mods -> Configure or setConfig) must NOT
        //    flip startup-only instrumentation gates, while live dynamic bypass masks still update.
        Path onDir = root.resolve("freeze-on");
        writeVesselBcfg(onDir,
            "max_render_distance = 80\n"
            + "compress_dormant = true\n"
            + "cold_spill = true\n"
            + "cold_spill_unload = true\n"
            + "features_parallel = true\n"
            + "storage_compression = lz4\n"
            + "light_residency = mmap_col\n"
            + "local_max_chunks_per_tick = 256\n");
        PerfAccelConfig.resetFromSystemProperties();
        PerfAccelConfig.loadVesselPremainConfig(onDir);

        PerfAccelConfig.applyConfig("vessel.enabled", "false");
        PerfAccelConfig.applyConfig("vessel.max_render_distance", "32");
        PerfAccelConfig.applyConfig("vessel.compress_dormant", "false");
        PerfAccelConfig.applyConfig("vessel.cold_spill", "false");
        PerfAccelConfig.applyConfig("vessel.cold_spill_unload", "false");
        PerfAccelConfig.applyConfig("vessel.features_parallel", "false");
        PerfAccelConfig.applyConfig("vessel.storage_compression", "vanilla");
        PerfAccelConfig.applyConfig("vessel.light_residency", "off");
        PerfAccelConfig.applyConfig("vessel.local_max_chunks_per_tick", "64");
        PerfAccelConfig.applyConfig("vessel.light_accel", "false");
        PerfAccelConfig.applyConfig("vessel.worldgen_accel", "false");
        PerfAccelConfig.applyConfig("vessel.feature_accel", "false");
        PerfAccelConfig.applyConfig("vessel.storage_accel", "false");
        PerfAccelConfig.applyConfig("vessel.net_sync_accel", "false");

        check(PerfAccelConfig.isVesselMasterOrParityDisabled(), "runtime applyConfig still updates live bypass");
        check(Mc264RenderDistanceHooks.configuredMaxRenderDistance() == 80, "frozen rd stays 80 across runtime applyConfig");
        check(PerfAccelConfig.resolveWorldgenCompressDormant(), "frozen compress_dormant stays true across runtime applyConfig");
        check(PerfAccelConfig.resolveWorldgenColdSpill(), "frozen cold_spill stays true across runtime applyConfig");
        check(PerfAccelConfig.resolveWorldgenColdSpillUnload(), "frozen cold_spill_unload stays true across runtime applyConfig");
        check(Mc264WorldgenAccelHooks.targetClasses(true).contains(Mc264WorldgenAccelHooks.CLS_LEVEL_CHUNK),
            "frozen coldRequested stays true across runtime applyConfig");
        check(PerfAccelConfig.resolveFeaturesParallel(), "frozen features_parallel stays true across runtime applyConfig");
        check(Mc264FeatureAccelHooks.parallelRequested(), "frozen parallelRequested stays true across runtime applyConfig");
        check("lz4".equals(PerfAccelConfig.resolveStorageCompression()),
            "frozen storage_compression stays lz4 across runtime applyConfig");
        check("mmap_col".equals(PerfAccelConfig.resolveLightResidency()),
            "frozen light_residency stays mmap_col across runtime applyConfig");
        check(Mc264LightAccelHooks.residencyRequested(),
            "frozen residencyRequested stays true across runtime applyConfig");
        check(PerfAccelConfig.resolveNetSyncLocalMaxChunksPerTick() == 256,
            "frozen local_max stays 256 across runtime applyConfig");

        // 2. Frozen OFF at premain: runtime applyConfig enabling knobs must NOT turn on lazy instrumentation.
        PerfAccelConfig.resetFromSystemProperties();
        PerfAccelConfig.applyConfig("vessel.max_render_distance", "96");
        PerfAccelConfig.applyConfig("vessel.compress_dormant", "true");
        PerfAccelConfig.applyConfig("vessel.cold_spill", "true");
        PerfAccelConfig.applyConfig("vessel.cold_spill_unload", "true");
        PerfAccelConfig.applyConfig("vessel.features_parallel", "true");
        PerfAccelConfig.applyConfig("vessel.storage_compression", "lz4");
        PerfAccelConfig.applyConfig("vessel.light_residency", "mmap_col");
        PerfAccelConfig.applyConfig("vessel.local_max_chunks_per_tick", "256");
        assertDefaults("runtime applyConfig cannot enable frozen-off startup knobs");
    }

    private static void assertDefaults(String label) {
        check(Mc264RenderDistanceHooks.configuredMaxRenderDistance() == 32, label + ": rd=32");
        check(!PerfAccelConfig.resolveWorldgenCompressDormant(), label + ": compress_dormant=false");
        check(!PerfAccelConfig.resolveWorldgenColdSpill(), label + ": cold_spill=false");
        check(!PerfAccelConfig.resolveWorldgenColdSpillUnload(), label + ": cold_spill_unload=false");
        check(!Mc264WorldgenAccelHooks.targetClasses(true).contains(Mc264WorldgenAccelHooks.CLS_LEVEL_CHUNK),
            label + ": no cold targets");
        check(!PerfAccelConfig.resolveFeaturesParallel(), label + ": features_parallel=false");
        check(!Mc264FeatureAccelHooks.parallelRequested(), label + ": no parallel feature hooks");
        check("auto".equals(PerfAccelConfig.resolveStorageCompression()), label + ": storage_compression=auto");
        check("off".equals(PerfAccelConfig.resolveLightResidency()), label + ": light_residency=off");
        check(!Mc264LightAccelHooks.residencyRequested(), label + ": no light residency hooks");
        check(PerfAccelConfig.resolveNetSyncLocalMaxChunksPerTick() == 64, label + ": local_max=64");
    }

    private static void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        } catch (Exception ignored) {
        }
    }
}
