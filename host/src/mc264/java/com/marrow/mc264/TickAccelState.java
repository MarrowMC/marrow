package com.marrow.mc264;

import com.marrow.hostcore.PerfAccelConfig;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/** Opt-in server simulation accelerators. An explicit tick opt-out takes precedence over force. */
public final class TickAccelState {
    public static final boolean EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.ticks"));
    public static final boolean FORCE = PerfAccelConfig.resolveHostAccelGate(
        System.getProperty("marrow.accel.ticks"), Boolean.getBoolean("marrow.accel.force"), false);
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");
    public static volatile boolean tickAccel = FORCE;

    public static final boolean DISABLE_POS;
    public static final boolean DISABLE_FUTURE;
    public static final boolean DISABLE_PROBE;
    public static final boolean DISABLE_SPAWN;
    public static final boolean DISABLE_PACK;
    public static final boolean DISABLE_SIM;

    public static final LongAdder posSamples = new LongAdder();
    public static final LongAdder posMaterialized = new LongAdder();
    public static final LongAdder futureSkips = new LongAdder();
    public static final LongAdder probes = new LongAdder();
    public static final LongAdder smallPacks = new LongAdder();
    public static final LongAdder spawnHits = new LongAdder();
    public static final LongAdder simScans = new LongAdder();
    private static final AtomicBoolean PRINTED = new AtomicBoolean();

    static {
        Set<String> disabled = parseDisableSet(System.getProperty("marrow.accel.disable", ""));
        boolean all = disabled.contains("all") || disabled.contains("ticks");
        DISABLE_POS = all || disabled.contains("ticks_pos");
        DISABLE_FUTURE = all || disabled.contains("ticks_future");
        DISABLE_PROBE = all || disabled.contains("ticks_probe");
        DISABLE_SPAWN = all || disabled.contains("ticks_spawn");
        DISABLE_PACK = all || disabled.contains("ticks_pack");
        DISABLE_SIM = all || disabled.contains("ticks_sim");
        if (STATS) {
            Thread hook = new Thread(TickAccelState::printStatsOnce, "marrow-tick-accel-stats");
            hook.setDaemon(true);
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException shuttingDown) {
                printStatsOnce();
            }
        }
    }

    private TickAccelState() {}

    static Set<String> parseDisableSet(String raw) {
        if (raw == null || raw.isBlank()) return Set.of();
        Set<String> disabled = new HashSet<>();
        for (String part : raw.split(",")) {
            String name = part.trim().toLowerCase(Locale.ROOT);
            if (!name.isEmpty()) disabled.add(name);
        }
        return Set.copyOf(disabled);
    }

    public static boolean isActive() {
        return tickAccel && !EXPLICIT_OFF && !PerfAccelConfig.isVesselMasterOrParityDisabled();
    }

    public static boolean isPosEnabled() { return !DISABLE_POS && isActive(); }
    public static boolean isFutureEnabled() { return !DISABLE_FUTURE && isActive(); }
    public static boolean isProbeEnabled() { return !DISABLE_PROBE && isActive(); }
    public static boolean isSpawnEnabled() { return !DISABLE_SPAWN && isActive(); }
    public static boolean isPackEnabled() { return !DISABLE_PACK && isActive(); }
    public static boolean isSimEnabled() { return !DISABLE_SIM && isActive(); }

    public static String statsSummary() {
        return "tickAccel=" + tickAccel + " posSamples=" + posSamples.sum()
            + " posMaterialized=" + posMaterialized.sum() + " futureSkips=" + futureSkips.sum()
            + " probes=" + probes.sum() + " smallPacks=" + smallPacks.sum() + " spawnHits=" + spawnHits.sum()
            + " simScans=" + simScans.sum();
    }

    public static void printStatsOnce() {
        if (STATS && PRINTED.compareAndSet(false, true)) {
            System.err.println("[Marrow] TickAccel stats: " + statsSummary());
        }
    }

    public static void resetStats() {
        posSamples.reset();
        posMaterialized.reset();
        futureSkips.reset();
        probes.reset();
        smallPacks.reset();
        spawnHits.reset();
        simScans.reset();
    }
}
