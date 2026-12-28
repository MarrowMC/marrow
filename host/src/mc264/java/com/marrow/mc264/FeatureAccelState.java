package com.marrow.mc264;

import com.marrow.hostcore.PerfAccelConfig;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;

/**
 * Runtime gates and startup ablation switches for the opt-in single-threaded
 * {@code ChunkStatus.FEATURES} accelerator.
 *
 * <p>Disabled by default on bare Marrow. Enable with {@code -Dmarrow.accel.features=true} or
 * {@code -Dmarrow.accel.force=true}; ablate individual paths via
 * {@code -Dmarrow.accel.disable=feature_region_cache,feature_ore_fast,feature_deco_cache}.
 */
public final class FeatureAccelState {
    public static final boolean FORCE =
        Boolean.getBoolean("marrow.accel.features") || Boolean.getBoolean("marrow.accel.force");
    public static volatile boolean featureAccel = FORCE;
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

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
                            + " merges=" + merges.sum()),
                    "marrow-feature-accel-stats");
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM shutdown is already in progress.
            }
        }
    }

    private FeatureAccelState() {}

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

    /** Returns {@code true} when feature acceleration is enabled and not blocked by Vessel parity/off mode. */
    public static boolean isActive() {
        return featureAccel && !PerfAccelConfig.isVesselMasterOrParityDisabled();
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
