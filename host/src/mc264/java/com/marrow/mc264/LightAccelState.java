package com.marrow.mc264;

import com.marrow.hostcore.PerfAccelConfig;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * Activation flags, static ablation kill-switches, and optional shutdown counters for
 * Minecraft {@code 26.4.1} lighting tick acceleration.
 *
 * <p>Disabled by default on bare Marrow. Enable via {@code -Dmarrow.accel.light=true} or
 * {@code -Dmarrow.accel.force=true}, and ablate individual features via
 * {@code -Dmarrow.accel.disable=light_sky_height,light_threaded,light_eager_flush,light_cow,light_residency,light_block_bfs,light_sky_bfs}. Contains zero client-only
 * references so it loads cleanly on dedicated servers.
 */
public final class LightAccelState {

    /** Explicit JVM opt-out ({@code -Dmarrow.accel.light=false}); overrides Vessel and {@code force}. */
    public static final boolean EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.light"));

    /** Standalone opt-in override (default {@code false}). */
    public static final boolean FORCE = !EXPLICIT_OFF
        && (Boolean.getBoolean("marrow.accel.light") || Boolean.getBoolean("marrow.accel.force"));

    /** Prints {@link #statsSummary()} on JVM shutdown and enables counters when {@code true}. */
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Static ablation kill-switches parsed once from {@code -Dmarrow.accel.disable=...}. */
    public static final boolean DISABLE_SKY_HEIGHT;
    public static final boolean DISABLE_THREADED;
    public static final boolean DISABLE_EAGER_FLUSH;
    public static final boolean DISABLE_COW;
    public static final boolean DISABLE_RESIDENCY;

    enum Residency { OFF, UNIFORM, RAM, MMAP, MMAP_COL }

    static final Residency RESIDENCY = switch (PerfAccelConfig.resolveLightResidency()) {
        case "uniform" -> Residency.UNIFORM;
        case "ram" -> Residency.RAM;
        case "mmap" -> Residency.MMAP;
        case "mmap_col" -> Residency.MMAP_COL;
        default -> Residency.OFF;
    };
    static final boolean USE_MAPPED_LIGHT;
    static final int HOT_RADIUS = 12;
    static final int RING2_RADIUS = ring2Radius();
    static final boolean MMAP_UNLOAD = Boolean.getBoolean("marrow.accel.light.mmap_unload");

    public static final boolean DISABLE_BLOCK_BFS;
    public static final boolean DISABLE_SKY_BFS;

    /** Dynamic activation gate; {@code false} by default on bare Marrow. */
    public static volatile boolean lightAccel = FORCE;

    // Optional thread-safe counters (only incremented when STATS is true).
    public static final LongAdder skyHeightFastCalls = new LongAdder();
    public static final LongAdder skyHeightAirSectionsSkipped = new LongAdder();
    public static final LongAdder threadedCheckBlockCoalesced = new LongAdder();
    public static final LongAdder threadedCheckBlockDeduped = new LongAdder();
    public static final LongAdder threadedFlushes = new LongAdder();
    public static final LongAdder threadedEagerFlushes = new LongAdder();
    public static final LongAdder threadedSlicesSubmitted = new LongAdder();
    public static final LongAdder threadedRunUpdates = new LongAdder();
    static final LongAdder uniformLayers = new LongAdder();
    static final LongAdder compressedLayers = new LongAdder();
    static final LongAdder mappedBytes = new LongAdder();
    static final LongAdder coldColumns = new LongAdder();
    static final LongAdder directPromotions = new LongAdder();
    public static final LongAdder cowSnapshots = new LongAdder();
    public static final LongAdder cowDirtyBucketsCloned = new LongAdder();
    public static final LongAdder cowTopSectionsZeroCopy = new LongAdder();
    public static final LongAdder cowTopSectionsClones = new LongAdder();
    public static final LongAdder blockBfsRuns = new LongAdder();
    public static final LongAdder skyBfsRuns = new LongAdder();
    public static final LongAdder skyColumnDedupSkips = new LongAdder();

    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean(false);

    static {
        Set<String> disabled = parseDisableSet(System.getProperty("marrow.accel.disable", ""));
        boolean all = disabled.contains("all") || disabled.contains("light");
        DISABLE_SKY_HEIGHT = all || disabled.contains("light_sky_height");
        DISABLE_THREADED = all || disabled.contains("light_threaded");
        DISABLE_EAGER_FLUSH = all || disabled.contains("light_eager_flush");
        DISABLE_RESIDENCY = all || disabled.contains("light_residency");
        DISABLE_COW = all || disabled.contains("light_cow");
        USE_MAPPED_LIGHT = !EXPLICIT_OFF && !DISABLE_RESIDENCY
            && (RESIDENCY == Residency.MMAP || RESIDENCY == Residency.MMAP_COL);
        DISABLE_BLOCK_BFS = all || disabled.contains("light_block_bfs");
        DISABLE_SKY_BFS = all || disabled.contains("light_sky_bfs");

        if (STATS) {
            Thread hook = new Thread(LightAccelState::printStatsOnce, "marrow-light-accel-stats");
            hook.setDaemon(true);
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM is already shutting down.
            }
        }
    }

    private LightAccelState() {}

    private static int ring2Radius() {
        try {
            return Math.max(HOT_RADIUS, Integer.parseInt(System.getProperty("marrow.accel.light.ring2_radius", "24").trim()));
        } catch (NumberFormatException ignored) {
            return 24;
        }
    }

    /** Only an explicit residency mode can opt into changing the representation of light data. */
    public static boolean isResidencyEnabled() {
        return RESIDENCY != Residency.OFF && !DISABLE_RESIDENCY && isActive();
    }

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
        return out;
    }

    /**
     * Updates {@link #lightAccel} from whether a locally installed Vessel pack requests lighting
     * acceleration, preserving {@link #FORCE} and honoring {@link #EXPLICIT_OFF}.
     */
    public static void syncFromVessel(boolean vesselRequested) {
        lightAccel = !EXPLICIT_OFF && (FORCE || vesselRequested);
    }

    /** Returns {@code true} when lighting acceleration is enabled and not bypassed by Vessel config. */
    public static boolean isActive() {
        return lightAccel && !EXPLICIT_OFF && !PerfAccelConfig.isVesselLightAccelDisabled();
    }

    /** Returns {@code true} when {@code ChunkSkyLightSources.findLowestSourceBelow} skipping is active. */
    public static boolean isSkyHeightEnabled() {
        return !DISABLE_SKY_HEIGHT && isActive();
    }

    public static boolean isEagerFlushEnabled() {
        return !DISABLE_EAGER_FLUSH && isActive();
    }

    /** Returns {@code true} when {@code ThreadedLevelLightEngine} coalescing and fast drain are active. */
    public static boolean isThreadedEnabled() {
        return !DISABLE_THREADED && isActive();
    }

    /** Returns {@code true} when 64-bucket COW {@code DataLayerStorageMap} storage is active. */
    public static boolean isCowEnabled() {
        return !DISABLE_COW && isActive();
    }

    /** Returns {@code true} when the in-place {@code BlockLightEngine} BFS fast path is active. */
    public static boolean isBlockBfsEnabled() {
        return !DISABLE_BLOCK_BFS && isActive();
    }

    /** Returns {@code true} when the in-place {@code SkyLightEngine} BFS fast path is active. */
    public static boolean isSkyBfsEnabled() {
        return !DISABLE_SKY_BFS && isActive();
    }

    /** Formats a single-line summary of lighting acceleration activity for logs and benchmarks. */
    public static String statsSummary() {
        return "lightAccel=" + lightAccel
            + " skyHeight(calls=" + skyHeightFastCalls.sum()
            + ",airSectionsSkipped=" + skyHeightAirSectionsSkipped.sum() + ")"
            + " threaded(coalesced=" + threadedCheckBlockCoalesced.sum()
            + ",deduped=" + threadedCheckBlockDeduped.sum()
            + ",flushes=" + threadedFlushes.sum()
            + ",eagerFlushes=" + threadedEagerFlushes.sum()
            + ",slices=" + threadedSlicesSubmitted.sum()
            + ",runs=" + threadedRunUpdates.sum() + ")"
            + " cow(snaps=" + cowSnapshots.sum()
            + ",dirtyBuckets=" + cowDirtyBucketsCloned.sum()
            + ",topZeroCopy=" + cowTopSectionsZeroCopy.sum()
            + ",topClones=" + cowTopSectionsClones.sum() + ")"
            + " residency(mode=" + RESIDENCY + ",uniform=" + uniformLayers.sum()
            + ",compressed=" + compressedLayers.sum() + ",mappedBytes=" + mappedBytes.sum()
            + ",columns=" + coldColumns.sum() + ",directPromotions=" + directPromotions.sum() + ")"
            + " bfs(blockRuns=" + blockBfsRuns.sum()
            + ",skyRuns=" + skyBfsRuns.sum()
            + ",skyColDedup=" + skyColumnDedupSkips.sum() + ")";
    }

    /** Prints {@link #statsSummary()} once when {@link #STATS} is enabled. */
    public static void printStatsOnce() {
        if (!STATS || !STATS_PRINTED.compareAndSet(false, true)) {
            return;
        }
        System.err.println("[Marrow] LightAccel stats: " + statsSummary());
    }

    /** Resets all diagnostic counters (intended for tests and benchmark phases). */
    public static void resetStats() {
        skyHeightFastCalls.reset();
        skyHeightAirSectionsSkipped.reset();
        threadedCheckBlockCoalesced.reset();
        threadedCheckBlockDeduped.reset();
        threadedFlushes.reset();
        threadedEagerFlushes.reset();
        threadedSlicesSubmitted.reset();
        threadedRunUpdates.reset();
        uniformLayers.reset();
        compressedLayers.reset();
        mappedBytes.reset();
        coldColumns.reset();
        directPromotions.reset();
        cowSnapshots.reset();
        cowDirtyBucketsCloned.reset();
        cowTopSectionsZeroCopy.reset();
        cowTopSectionsClones.reset();
        blockBfsRuns.reset();
        skyBfsRuns.reset();
        skyColumnDedupSkips.reset();
    }
}
