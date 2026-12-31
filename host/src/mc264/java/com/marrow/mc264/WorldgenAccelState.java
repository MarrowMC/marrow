package com.marrow.mc264;

import com.marrow.hostcore.PerfAccelConfig;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * Activation flags, static ablation kill-switches, and optional shutdown counters for Minecraft
 * {@code 26.4.1} worldgen biome-snapshot, palette-packing, and climate R-tree acceleration.
 *
 * <p>Disabled by default on bare Marrow. Enable via {@code -Dmarrow.accel.worldgen=true} or
 * {@code -Dmarrow.accel.force=true}, and ablate individual features via
 * {@code -Dmarrow.accel.disable=worldgen_biome_snapshot,worldgen_palette_pack,worldgen_climate_rtree}.
 * The legacy {@code worldgen_climate_cache} token also disables flat search.
 * Automatically bypassed when Vessel's master switch is off ({@code vessel.enabled=false}) or when
 * {@code vessel.profile} is {@code off} or {@code vanilla_parity}.
 * Contains zero client-only references so it loads cleanly on dedicated servers.
 */
public final class WorldgenAccelState {

    /** Explicit JVM opt-out ({@code -Dmarrow.accel.worldgen=false}); overrides Vessel and {@code force}. */
    public static final boolean EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.worldgen"));

    /** Standalone opt-in override (default {@code false}). */
    public static final boolean FORCE = !EXPLICIT_OFF
        && (Boolean.getBoolean("marrow.accel.worldgen") || Boolean.getBoolean("marrow.accel.force"));

    /** Explicit JVM opt-out ({@code -Dmarrow.accel.worldgen.compress_dormant=false}). */
    public static final boolean COMPRESS_DORMANT_EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.worldgen.compress_dormant"));

    /** Opt-in dormant chunk BitStorage compression (default {@code false}). */
    public static final boolean FORCE_COMPRESS_DORMANT = !COMPRESS_DORMANT_EXPLICIT_OFF
        && PerfAccelConfig.resolveWorldgenCompressDormant();

    /** Explicit JVM opt-out ({@code -Dmarrow.accel.worldgen.cold_spill=false}). */
    public static final boolean COLD_SPILL_EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.worldgen.cold_spill"));

    /** Opt-in Ring 2 whole-chunk NVMe mmap cold spill (default {@code false}). */
    public static final boolean FORCE_COLD_SPILL = !COLD_SPILL_EXPLICIT_OFF
        && PerfAccelConfig.resolveWorldgenColdSpill();

    /** Explicit JVM opt-out ({@code -Dmarrow.accel.worldgen.cold_spill.unload=false}). */
    public static final boolean COLD_SPILL_UNLOAD_EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.worldgen.cold_spill.unload"));

    /** Opt-in {@code MemorySegment.unload()} ({@code madvise(MADV_DONTNEED)}) on sealed cold slabs. */
    public static final boolean COLD_SPILL_UNLOAD = !COLD_SPILL_UNLOAD_EXPLICIT_OFF
        && PerfAccelConfig.resolveWorldgenColdSpillUnload();

    /** Prints {@link #statsSummary()} on JVM shutdown and enables counters when {@code true}. */
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Static ablation kill-switches parsed once from {@code -Dmarrow.accel.disable=...}. */
    public static final boolean DISABLE_BIOME_SNAPSHOT;
    public static final boolean DISABLE_PALETTE_PACK;
    public static final boolean DISABLE_CLIMATE_RTREE;
    public static final boolean DISABLE_HEIGHTMAP_PRIME;
    public static final boolean DISABLE_PALETTED_DETECTOR;
    public static final boolean DISABLE_ZERO_BIT_STORAGE;
    public static final boolean DISABLE_IMPOSTER_SECTIONS;
    public static final boolean DISABLE_INTERN_UNIFORM;
    public static final boolean DISABLE_COMPRESS_DORMANT;
    public static final boolean DISABLE_COLD_SPILL;

    /** Dynamic activation gate; {@code false} by default on bare Marrow. */
    public static volatile boolean worldgenAccel = FORCE;

    /** Dynamic opt-in gate for dormant chunk BitStorage compression; {@code false} by default. */
    public static volatile boolean compressDormant = FORCE_COMPRESS_DORMANT;

    // Optional thread-safe counters (only incremented when STATS is true).
    public static final LongAdder biomeSnapshots = new LongAdder();
    public static final LongAdder biomeSnapshotOverflows = new LongAdder();
    public static final LongAdder biomeUniformSections = new LongAdder();
    public static final LongAdder biomeSlicesDeduped = new LongAdder();
    public static final LongAdder packZeroBitHits = new LongAdder();
    public static final LongAdder packIdentityHits = new LongAdder();
    public static final LongAdder packRemapHits = new LongAdder();
    public static final LongAdder packFallbacks = new LongAdder();
    public static final LongAdder climateFlatSearches = new LongAdder();
    public static final LongAdder climateMinDistHits = new LongAdder();
    public static final LongAdder climateFallbacks = new LongAdder();
    public static final LongAdder heightmapPrimeCalls = new LongAdder();
    public static final LongAdder heightmapSectionsSkipped = new LongAdder();
    public static final LongAdder heightmapFastSections = new LongAdder();
    public static final LongAdder palettedDetectorsElided = new LongAdder();
    public static final LongAdder zeroBitStorageInternHits = new LongAdder();
    public static final LongAdder dormantSectionsCompressed = new LongAdder();
    public static final LongAdder dormantSrvComp = new LongAdder();
    public static final LongAdder dormantCliComp = new LongAdder();
    public static final LongAdder dormantSectionsSkipped = new LongAdder();
    public static final LongAdder dormantBytesRaw = new LongAdder();
    public static final LongAdder dormantBytesCompressed = new LongAdder();
    public static final LongAdder dormantDecompressions = new LongAdder();
    public static final LongAdder dormantSnapDecompressions = new LongAdder();
    public static final LongAdder dormantReadOnlyDecodes = new LongAdder();
    public static final LongAdder coldChunksSpilled = new LongAdder();
    public static final LongAdder coldSrvSpilled = new LongAdder();
    public static final LongAdder coldCliSpilled = new LongAdder();
    public static final LongAdder coldSpillRawBytes = new LongAdder();
    public static final LongAdder coldSpillStoredBytes = new LongAdder();
    public static final LongAdder coldFaultIns = new LongAdder();
    public static final LongAdder coldFaultInTotalNs = new LongAdder();
    public static final LongAdder coldZeroFaultFastHits = new LongAdder();
    public static final LongAdder coldSaveSnapshots = new LongAdder();
    public static final LongAdder coldPrefetches = new LongAdder();

    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean(false);

    static {
        Set<String> disabled = parseDisableSet(System.getProperty("marrow.accel.disable", ""));
        boolean all = disabled.contains("all") || disabled.contains("worldgen");
        DISABLE_BIOME_SNAPSHOT = all || disabled.contains("worldgen_biome_snapshot");
        DISABLE_PALETTE_PACK = all || disabled.contains("worldgen_palette_pack");
        DISABLE_CLIMATE_RTREE = all || disabled.contains("worldgen_climate_cache")
            || disabled.contains("worldgen_climate_rtree");
        DISABLE_HEIGHTMAP_PRIME = all || disabled.contains("worldgen_heightmap_prime");
        DISABLE_PALETTED_DETECTOR = all || disabled.contains("worldgen_paletted_detector");
        DISABLE_ZERO_BIT_STORAGE = all || disabled.contains("worldgen_zero_bit_storage");
        DISABLE_IMPOSTER_SECTIONS = all || disabled.contains("worldgen_imposter_sections");
        DISABLE_INTERN_UNIFORM = all || disabled.contains("worldgen_intern_uniform");
        DISABLE_COMPRESS_DORMANT = all || disabled.contains("worldgen_compress_dormant");
        DISABLE_COLD_SPILL = all || disabled.contains("worldgen_cold_spill");
        if (STATS) {
            Thread hook = new Thread(WorldgenAccelState::printStatsOnce, "marrow-worldgen-accel-stats");
            hook.setDaemon(true);
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM already shutting down.
            }
        }
    }

    private WorldgenAccelState() {}

    /**
     * Updates {@link #worldgenAccel} from whether a locally installed Vessel pack requests worldgen
     * acceleration, preserving {@link #FORCE} and honoring {@link #EXPLICIT_OFF}.
     */
    public static void syncFromVessel(boolean vesselRequested) {
        worldgenAccel = !EXPLICIT_OFF && (FORCE || vesselRequested);
    }

    /** Returns {@code true} when worldgen acceleration is enabled and not bypassed by Vessel config. */
    public static boolean isActive() {
        return worldgenAccel && !EXPLICIT_OFF && !PerfAccelConfig.isVesselWorldgenAccelDisabled();
    }

    /** Returns {@code true} when compact chunk biome snapshots are active. */
    public static boolean isBiomeSnapshotEnabled() {
        return !DISABLE_BIOME_SNAPSHOT && isActive();
    }

    /** Returns {@code true} when direct packed-word {@code PalettedContainer.pack} is active. */
    public static boolean isPalettePackEnabled() {
        return !DISABLE_PALETTE_PACK && isActive();
    }

    /** Returns {@code true} when flat {@code Climate.RTree} search is active. */
    public static boolean isClimateRTreeEnabled() {
        return !DISABLE_CLIMATE_RTREE && isActive();
    }

    /** Returns {@code true} when section-outer {@code Heightmap.primeHeightmaps} is active. */
    public static boolean isHeightmapPrimeEnabled() {
        return !DISABLE_HEIGHTMAP_PRIME && isActive();
    }

    /** Returns {@code true} when shared no-op {@code PalettedContainer} threading detectors are active. */
    public static boolean isPalettedDetectorElisionEnabled() {
        return !DISABLE_PALETTED_DETECTOR && isActive();
    }

    /** Returns {@code true} when canonical {@code ZeroBitStorage} singletons are active. */
    public static boolean isZeroBitStorageInternEnabled() {
        return !DISABLE_ZERO_BIT_STORAGE && isActive();
    }

    public static boolean isImposterSectionElisionEnabled() {
        return !DISABLE_IMPOSTER_SECTIONS && isActive();
    }

    public static boolean isInternUniformEnabled() {
        return !DISABLE_INTERN_UNIFORM && isActive();
    }

    /** Returns {@code true} when opt-in dormant chunk {@code SimpleBitStorage} compression is active. */
    public static boolean isCompressDormantEnabled() {
        return !DISABLE_COMPRESS_DORMANT && !COMPRESS_DORMANT_EXPLICIT_OFF
            && compressDormant && isActive();
    }

    /** Returns {@code true} when opt-in Ring 2 whole-chunk NVMe mmap cold spill is active. */
    public static boolean isColdSpillEnabled() {
        return !DISABLE_COLD_SPILL && !COLD_SPILL_EXPLICIT_OFF
            && FORCE_COLD_SPILL && isActive();
    }

    /** Parses a comma-separated {@code marrow.accel.disable} list into lowercase trimmed tokens. */
    public static Set<String> parseDisableSet(String raw) {
        Set<String> out = new HashSet<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String part : raw.split(",")) {
            String tok = part.trim().toLowerCase(Locale.ROOT);
            if (!tok.isEmpty()) {
                out.add(tok);
            }
        }
        return out;
    }

    /** Resets all optional diagnostic counters to zero. */
    public static void resetStats() {
        biomeSnapshots.reset();
        biomeSnapshotOverflows.reset();
        biomeUniformSections.reset();
        biomeSlicesDeduped.reset();
        packZeroBitHits.reset();
        packIdentityHits.reset();
        packRemapHits.reset();
        packFallbacks.reset();
        climateFlatSearches.reset();
        climateMinDistHits.reset();
        climateFallbacks.reset();
        heightmapPrimeCalls.reset();
        heightmapSectionsSkipped.reset();
        heightmapFastSections.reset();
        palettedDetectorsElided.reset();
        zeroBitStorageInternHits.reset();
        dormantSectionsCompressed.reset();
        dormantSrvComp.reset();
        dormantCliComp.reset();
        dormantSectionsSkipped.reset();
        dormantBytesRaw.reset();
        dormantBytesCompressed.reset();
        dormantDecompressions.reset();
        dormantSnapDecompressions.reset();
        dormantReadOnlyDecodes.reset();
        coldChunksSpilled.reset();
        coldSrvSpilled.reset();
        coldCliSpilled.reset();
        coldSpillRawBytes.reset();
        coldSpillStoredBytes.reset();
        coldFaultIns.reset();
        coldFaultInTotalNs.reset();
        coldZeroFaultFastHits.reset();
        coldSaveSnapshots.reset();
        coldPrefetches.reset();
    }

    /** Formats a single-line summary of current activation state and counters. */
    public static String statsSummary() {
        return "[marrow-worldgen-accel] worldgenAccel=" + worldgenAccel
            + " active=" + isActive()
            + " biome(snapshots=" + biomeSnapshots.sum()
            + ",overflows=" + biomeSnapshotOverflows.sum()
            + ",uniformSections=" + biomeUniformSections.sum()
            + ",dedupedSlices=" + biomeSlicesDeduped.sum() + ")"
            + " pack(zero=" + packZeroBitHits.sum()
            + ",identity=" + packIdentityHits.sum()
            + ",remap=" + packRemapHits.sum()
            + ",fallback=" + packFallbacks.sum() + ")"
            + " climate(searches=" + climateFlatSearches.sum()
            + ",minDistHits=" + climateMinDistHits.sum()
            + ",fallbacks=" + climateFallbacks.sum() + ")"
            + " heightmap(calls=" + heightmapPrimeCalls.sum()
            + ",skipped=" + heightmapSectionsSkipped.sum()
            + ",fast=" + heightmapFastSections.sum() + ")"
            + " mem(detectors=" + palettedDetectorsElided.sum()
            + ",zeroBit=" + zeroBitStorageInternHits.sum()
            + ",dormantComp=" + dormantSectionsCompressed.sum()
            + "(srv=" + dormantSrvComp.sum() + ",cli=" + dormantCliComp.sum() + ")"
            + ",dormantSkip=" + dormantSectionsSkipped.sum()
            + ",dormantRawB=" + dormantBytesRaw.sum()
            + ",dormantCompB=" + dormantBytesCompressed.sum()
            + ",dormantDecomp=" + dormantDecompressions.sum()
            + ",dormantSnapDecomp=" + dormantSnapDecompressions.sum()
            + ",dormantRoDecode=" + dormantReadOnlyDecodes.sum()
            + ",coldSpill=" + coldChunksSpilled.sum()
            + "(srv=" + coldSrvSpilled.sum() + ",cli=" + coldCliSpilled.sum() + ")"
            + ",coldRawB=" + coldSpillRawBytes.sum()
            + ",coldStoredB=" + coldSpillStoredBytes.sum()
            + ",coldFaultIn=" + coldFaultIns.sum()
            + ",coldFaultNs=" + coldFaultInTotalNs.sum()
            + ",coldZeroFault=" + coldZeroFaultFastHits.sum()
            + ",coldSaveSnap=" + coldSaveSnapshots.sum()
            + ",coldPrefetch=" + coldPrefetches.sum()
            + ")";
    }

    private static void printStatsOnce() {
        if (STATS_PRINTED.compareAndSet(false, true)) {
            System.err.println(statsSummary());
        }
    }
}
