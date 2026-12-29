package com.marrow.mc264;

import com.marrow.hostcore.PerfAccelConfig;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/** Default-off 26.4.1 server synchronization gates and optional diagnostic counters. */
public final class NetSyncAccelState {
    public static final boolean EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.net_sync"));
    public static final boolean FORCE = !EXPLICIT_OFF
        && (Boolean.getBoolean("marrow.accel.net_sync") || Boolean.getBoolean("marrow.accel.force"));
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");
    public static volatile boolean netSyncAccel = FORCE;

    public static final boolean DISABLE_CHUNK_SENDER;
    public static final boolean DISABLE_CHUNK_SENDER_TOPK;
    public static final boolean DISABLE_TRACKING_VIEW;

    public static final LongAdder senderK1Hits = new LongAdder();
    public static final LongAdder senderTopKHits = new LongAdder();
    public static final LongAdder senderFallbacks = new LongAdder();
    public static final LongAdder trackingViewFastHits = new LongAdder();
    public static final LongAdder trackingViewEqualsHits = new LongAdder();
    public static final LongAdder trackingViewFallbacks = new LongAdder();
    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean();

    static {
        Set<String> disabled = new HashSet<>();
        for (String part : System.getProperty("marrow.accel.disable", "").split(",")) {
            disabled.add(part.trim().toLowerCase(Locale.ROOT));
        }
        boolean all = disabled.contains("all") || disabled.contains("net_sync");
        DISABLE_CHUNK_SENDER = all || disabled.contains("net_chunk_sender");
        DISABLE_CHUNK_SENDER_TOPK = DISABLE_CHUNK_SENDER || disabled.contains("net_chunk_sender_topk");
        DISABLE_TRACKING_VIEW = all || disabled.contains("net_tracking_view");
        if (STATS) {
            Thread hook = new Thread(NetSyncAccelState::printStatsOnce, "marrow-net-sync-accel-stats");
            hook.setDaemon(true);
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // Shutdown already started.
            }
        }
    }

    private NetSyncAccelState() {}

    /**
     * Updates {@link #netSyncAccel} from whether a locally installed Vessel pack requests network
     * synchronization acceleration, preserving {@link #FORCE} and honoring {@link #EXPLICIT_OFF}.
     */
    public static void syncFromVessel(boolean vesselRequested) {
        netSyncAccel = !EXPLICIT_OFF && (FORCE || vesselRequested);
    }

    /** Returns {@code true} when network sync acceleration is enabled and not bypassed by Vessel config. */
    public static boolean isActive() {
        return netSyncAccel && !EXPLICIT_OFF && !PerfAccelConfig.isVesselNetSyncAccelDisabled();
    }

    public static boolean isChunkSenderEnabled() {
        return !DISABLE_CHUNK_SENDER && isActive();
    }

    public static boolean isChunkSenderTopKEnabled() {
        return !DISABLE_CHUNK_SENDER_TOPK && isActive();
    }

    public static boolean isTrackingViewEnabled() {
        return !DISABLE_TRACKING_VIEW && isActive();
    }

    public static String statsSummary() {
        return "netSyncAccel=" + netSyncAccel
            + " sender(k1=" + senderK1Hits.sum() + ",topK=" + senderTopKHits.sum()
            + ",fallbacks=" + senderFallbacks.sum() + ")"
            + " tracking(fast=" + trackingViewFastHits.sum() + ",equals=" + trackingViewEqualsHits.sum()
            + ",fallbacks=" + trackingViewFallbacks.sum() + ")";
    }

    public static void printStatsOnce() {
        if (STATS && STATS_PRINTED.compareAndSet(false, true)) {
            System.err.println("[Marrow] NetSyncAccel stats: " + statsSummary());
        }
    }

    public static void resetStats() {
        senderK1Hits.reset();
        senderTopKHits.reset();
        senderFallbacks.reset();
        trackingViewFastHits.reset();
        trackingViewEqualsHits.reset();
        trackingViewFallbacks.reset();
    }
}
