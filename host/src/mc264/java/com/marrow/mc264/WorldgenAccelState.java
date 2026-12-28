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
 * {@code -Dmarrow.accel.disable=worldgen_biome_snapshot,worldgen_palette_pack,worldgen_climate_cache}.
 * Automatically bypassed when Vessel's master switch is off ({@code vessel.enabled=false}) or when
 * {@code vessel.profile} is {@code off} or {@code vanilla_parity}.
 * Contains zero client-only references so it loads cleanly on dedicated servers.
 */
public final class WorldgenAccelState {

    /** Standalone opt-in override (default {@code false}). */
    public static final boolean FORCE =
        Boolean.getBoolean("marrow.accel.worldgen") || Boolean.getBoolean("marrow.accel.force");

    /** Prints {@link #statsSummary()} on JVM shutdown and enables counters when {@code true}. */
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Static ablation kill-switches parsed once from {@code -Dmarrow.accel.disable=...}. */
    public static final boolean DISABLE_BIOME_SNAPSHOT;
    public static final boolean DISABLE_PALETTE_PACK;
    public static final boolean DISABLE_CLIMATE_CACHE;

    /** Dynamic activation gate; {@code false} by default on bare Marrow. */
    public static volatile boolean worldgenAccel = FORCE;

    // Optional thread-safe counters (only incremented when STATS is true).
    public static final LongAdder biomeSnapshots = new LongAdder();
    public static final LongAdder biomeSnapshotOverflows = new LongAdder();
    public static final LongAdder biomeUniformSections = new LongAdder();
    public static final LongAdder biomeSlicesDeduped = new LongAdder();
    public static final LongAdder packZeroBitHits = new LongAdder();
    public static final LongAdder packIdentityHits = new LongAdder();
    public static final LongAdder packRemapHits = new LongAdder();
    public static final LongAdder packFallbacks = new LongAdder();
    public static final LongAdder climateHits = new LongAdder();
    public static final LongAdder climateMisses = new LongAdder();

    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean(false);

    static {
        Set<String> disabled = parseDisableSet(System.getProperty("marrow.accel.disable", ""));
        boolean all = disabled.contains("all") || disabled.contains("worldgen");
        DISABLE_BIOME_SNAPSHOT = all || disabled.contains("worldgen_biome_snapshot");
        DISABLE_PALETTE_PACK = all || disabled.contains("worldgen_palette_pack");
        DISABLE_CLIMATE_CACHE = all || disabled.contains("worldgen_climate_cache");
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

    /** Returns {@code true} when worldgen acceleration is enabled and not bypassed by Vessel config. */
    public static boolean isActive() {
        return worldgenAccel && !PerfAccelConfig.isVesselMasterOrParityDisabled();
    }

    /** Returns {@code true} when compact chunk biome snapshots are active. */
    public static boolean isBiomeSnapshotEnabled() {
        return !DISABLE_BIOME_SNAPSHOT && isActive();
    }

    /** Returns {@code true} when direct packed-word {@code PalettedContainer.pack} is active. */
    public static boolean isPalettePackEnabled() {
        return !DISABLE_PALETTE_PACK && isActive();
    }

    /** Returns {@code true} when exact-key {@code Climate.RTree} caching is active. */
    public static boolean isClimateCacheEnabled() {
        return !DISABLE_CLIMATE_CACHE && isActive();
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
        climateHits.reset();
        climateMisses.reset();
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
            + " climate(hits=" + climateHits.sum()
            + ",misses=" + climateMisses.sum() + ")";
    }

    private static void printStatsOnce() {
        if (STATS_PRINTED.compareAndSet(false, true)) {
            System.err.println(statsSummary());
        }
    }
}
