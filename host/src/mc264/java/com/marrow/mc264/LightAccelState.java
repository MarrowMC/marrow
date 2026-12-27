package com.marrow.mc264;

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
 * {@code -Dmarrow.accel.disable=light_sky_height,light_threaded}. Contains zero client-only
 * references so it loads cleanly on dedicated servers.
 */
public final class LightAccelState {

    /** Standalone opt-in override (default {@code false}). */
    public static final boolean FORCE =
        Boolean.getBoolean("marrow.accel.light") || Boolean.getBoolean("marrow.accel.force");

    /** Prints {@link #statsSummary()} on JVM shutdown and enables counters when {@code true}. */
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Static ablation kill-switches parsed once from {@code -Dmarrow.accel.disable=...}. */
    public static final boolean DISABLE_SKY_HEIGHT;
    public static final boolean DISABLE_THREADED;

    /** Dynamic activation gate; {@code false} by default on bare Marrow. */
    public static volatile boolean lightAccel = FORCE;

    // Optional thread-safe counters (only incremented when STATS is true).
    public static final LongAdder skyHeightFastCalls = new LongAdder();
    public static final LongAdder skyHeightAirSectionsSkipped = new LongAdder();
    public static final LongAdder threadedCheckBlockCoalesced = new LongAdder();
    public static final LongAdder threadedCheckBlockDeduped = new LongAdder();
    public static final LongAdder threadedFlushes = new LongAdder();
    public static final LongAdder threadedSlicesSubmitted = new LongAdder();
    public static final LongAdder threadedRunUpdates = new LongAdder();

    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean(false);

    static {
        Set<String> disabled = parseDisableSet(System.getProperty("marrow.accel.disable", ""));
        boolean all = disabled.contains("all") || disabled.contains("light");
        DISABLE_SKY_HEIGHT = all || disabled.contains("light_sky_height");
        DISABLE_THREADED = all || disabled.contains("light_threaded");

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

    /** Returns {@code true} when {@code ChunkSkyLightSources.findLowestSourceBelow} skipping is active. */
    public static boolean isSkyHeightEnabled() {
        return lightAccel && !DISABLE_SKY_HEIGHT;
    }

    /** Returns {@code true} when {@code ThreadedLevelLightEngine} coalescing and fast drain are active. */
    public static boolean isThreadedEnabled() {
        return lightAccel && !DISABLE_THREADED;
    }

    /** Formats a single-line summary of lighting acceleration activity for logs and benchmarks. */
    public static String statsSummary() {
        return "lightAccel=" + lightAccel
            + " skyHeight(calls=" + skyHeightFastCalls.sum()
            + ",airSectionsSkipped=" + skyHeightAirSectionsSkipped.sum() + ")"
            + " threaded(coalesced=" + threadedCheckBlockCoalesced.sum()
            + ",deduped=" + threadedCheckBlockDeduped.sum()
            + ",flushes=" + threadedFlushes.sum()
            + ",slices=" + threadedSlicesSubmitted.sum()
            + ",runs=" + threadedRunUpdates.sum() + ")";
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
        threadedSlicesSubmitted.reset();
        threadedRunUpdates.reset();
    }
}
