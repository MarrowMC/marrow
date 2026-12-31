package com.marrow.mc264;

import com.marrow.hostcore.PerfAccelConfig;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;

/**
 * Runtime gates and startup ablation switches for the
 * {@code ChunkStatus.FEATURES} accelerator. Parallel dispatch changes cross-chunk decoration
 * order relative to vanilla's serial ConsecutiveExecutor. Overlapping 3x3 writes can be
 * schedule-dependent, so parallelism requires -Dmarrow.accel.features.parallel=true
 * at startup and is disabled under vanilla_parity.
 *
 * <p>Disabled by default on bare Marrow. Enable with {@code -Dmarrow.accel.features=true} or
 * {@code -Dmarrow.accel.force=true}; ablate individual paths via
 * {@code -Dmarrow.accel.disable=feature_region_cache,feature_ore_fast,feature_deco_cache}.
 */
public final class FeatureAccelState {
    public static final boolean EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.features"));
    public static final boolean FORCE = !EXPLICIT_OFF
        && (Boolean.getBoolean("marrow.accel.features") || Boolean.getBoolean("marrow.accel.force"));
    public static volatile boolean featureAccel = FORCE;
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    public static final boolean PARALLEL_EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.features.parallel"));
    public static final boolean FORCE_PARALLEL =
        !EXPLICIT_OFF && !PARALLEL_EXPLICIT_OFF && PerfAccelConfig.resolveFeaturesParallel();
    public static volatile boolean parallelFeatures = FORCE_PARALLEL;
    static final LongAdder parallelTasks = new LongAdder();
    static final LongAdder parallelWaitQueued = new LongAdder();
    static final LongAdder parallelSerialFallbacks = new LongAdder();
    static final LongAdder regionLookups = new LongAdder();
    static final LongAdder veins = new LongAdder();
    static final LongAdder merges = new LongAdder();

    private static final Set<String> DISABLED =
        parseDisableSet(System.getProperty("marrow.accel.disable", ""));
    private static final boolean DISABLE_ALL =
        DISABLED.contains("all") || DISABLED.contains("features");
    private static final boolean REGION_ENABLED =
        !DISABLE_ALL && !DISABLED.contains("feature_region_cache");
    private static final boolean ORE_ENABLED =
        !DISABLE_ALL && !DISABLED.contains("feature_ore_fast");
    private static final boolean DECO_ENABLED =
        !DISABLE_ALL && !DISABLED.contains("feature_deco_cache");

    static {
        if (STATS) {
            try {
                Thread hook = new Thread(
                    () -> System.err.println(
                        "[marrow] features regionLookups=" + regionLookups.sum()
                            + " veins=" + veins.sum()
                            + " merges=" + merges.sum()
                            + " parallelTasks=" + parallelTasks.sum()
                            + " parallelWaitQueued=" + parallelWaitQueued.sum()
                            + " parallelSerialFallbacks=" + parallelSerialFallbacks.sum()),
                    "marrow-feature-accel-stats");
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM shutdown is already in progress.
            }
        }
    }

    private static final boolean PARALLEL_ENABLED = allowsParallel(DISABLED);

    static boolean allowsParallel(Set<String> disabled) {
        return !disabled.contains("all") && !disabled.contains("features") && !disabled.contains("feature_parallel");
    }

    public static boolean isParallelFeaturesEnabled() {
        return parallelFeatures && !EXPLICIT_OFF && !PARALLEL_EXPLICIT_OFF
            && PARALLEL_ENABLED && !PerfAccelConfig.isVesselFeatureAccelDisabled();
    }

    private FeatureAccelState() {}

    /**
     * Updates {@link #featureAccel} from whether a locally installed Vessel pack requests feature
     * acceleration, preserving {@link #FORCE} and honoring {@link #EXPLICIT_OFF}.
     */
    public static void syncFromVessel(boolean vesselRequested) {
        featureAccel = !EXPLICIT_OFF && (FORCE || vesselRequested);
    }

    /** Parses a comma-separated {@code marrow.accel.disable} list into lowercase trimmed tokens. */
    static Set<String> parseDisableSet(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> out = new HashSet<>();
        for (String part : raw.split(",")) {
            String tok = part.trim().toLowerCase(Locale.ROOT);
            if (!tok.isEmpty()) {
                out.add(tok);
            }
        }
        return Set.copyOf(out);
    }

    /** Returns {@code true} when feature acceleration is enabled and not bypassed by Vessel config. */
    public static boolean isActive() {
        return featureAccel && !EXPLICIT_OFF && !PerfAccelConfig.isVesselFeatureAccelDisabled();
    }

    /** Returns {@code true} when the {@code WorldGenRegion} 3x3 section/biome read cache is active. */
    public static boolean isRegionCacheEnabled() {
        return REGION_ENABLED && isActive();
    }

    /** Returns {@code true} when the {@code OreFeature.doPlace} fast path is active. */
    public static boolean isOreFastEnabled() {
        return ORE_ENABLED && isActive();
    }

    /** Returns {@code true} when decoration setup caching is active. */
    public static boolean isDecoCacheEnabled() {
        return DECO_ENABLED && isActive();
    }
}
