package com.marrow.mc264;

import com.marrow.hostcore.PerfAccelConfig;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * Activation flags, compression policy, static ablation kill-switches, and optional shutdown
 * counters for Minecraft {@code 26.4.1} Anvil region-file storage acceleration.
 *
 * <p>Disabled by default on bare Marrow. Enable via {@code -Dmarrow.accel.storage=true} or
 * {@code -Dmarrow.accel.force=true}, select compression via
 * {@code -Dmarrow.storage.compression=auto|deflate1..deflate9|lz4|vanilla}, and ablate individual
 * features via
 * {@code -Dmarrow.accel.disable=storage_skip_empty,storage_compression,storage_batch_header,storage_skip_clean_force}.
 * Contains zero client-only references so it loads cleanly on dedicated servers.
 */
public final class StorageAccelState {

    /** Configured chunk compression mode when storage acceleration is active. */
    public enum CompressionMode {
        /**
         * Preserves any non-default {@code RegionFileVersion.getSelected()} (such as dedicated
         * server {@code region-file-compression=lz4} or {@code none}), and accelerates
         * {@code VERSION_DEFLATE} writes from level 6 to level 1 (standard Anvil deflate id=2).
         */
        AUTO(1, false),
        DEFLATE_1(1, true),
        DEFLATE_2(2, true),
        DEFLATE_3(3, true),
        DEFLATE_4(4, true),
        DEFLATE_5(5, true),
        DEFLATE_6(6, true),
        DEFLATE_7(7, true),
        DEFLATE_8(8, true),
        DEFLATE_9(9, true),
        /** Selects vanilla Minecraft {@code VERSION_LZ4} (id=4) for both singleplayer and servers. */
        LZ4(-1, true),
        /** Disables compression override entirely, leaving vanilla defaults untouched. */
        VANILLA(-1, false);

        private final int deflateLevel;
        private final boolean overridesSelected;

        CompressionMode(int deflateLevel, boolean overridesSelected) {
            this.deflateLevel = deflateLevel;
            this.overridesSelected = overridesSelected;
        }

        /** Target zlib level (1..9) when writing {@code VERSION_DEFLATE}, or {@code -1} if N/A. */
        public int deflateLevel() {
            return deflateLevel;
        }

        /** Whether this mode explicitly overrides {@code RegionFileVersion.getSelected()}. */
        public boolean overridesSelected() {
            return overridesSelected;
        }
    }

    /** Explicit JVM opt-out ({@code -Dmarrow.accel.storage=false}); overrides Vessel and {@code force}. */
    public static final boolean EXPLICIT_OFF =
        PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.storage"));

    /** Standalone opt-in override (default {@code false}). */
    public static final boolean FORCE = !EXPLICIT_OFF
        && (Boolean.getBoolean("marrow.accel.storage") || Boolean.getBoolean("marrow.accel.force"));

    /** Prints {@link #statsSummary()} on JVM shutdown and enables counters when {@code true}. */
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Static ablation kill-switches parsed once from {@code -Dmarrow.accel.disable=...}. */
    public static final boolean DISABLE_SKIP_EMPTY;
    public static final boolean DISABLE_COMPRESSION;
    public static final boolean DISABLE_BATCH_HEADER;
    public static final boolean DISABLE_SKIP_CLEAN_FORCE;

    /** Dynamic activation gate; {@code false} by default on bare Marrow. */
    public static volatile boolean storageAccel = FORCE;

    /** Dynamic compression policy (initialized from {@code -Dmarrow.storage.compression} or premain {@code vessel.bcfg}). */
    public static volatile CompressionMode compressionMode =
        parseCompressionMode(initialCompressionSetting());

    private static String initialCompressionSetting() {
        String raw = System.getProperty("marrow.storage.compression");
        if (raw != null && !raw.isBlank()) {
            return raw;
        }
        return PerfAccelConfig.resolveStorageCompression();
    }

    // Optional thread-safe counters (only incremented when STATS is true).
    public static final LongAdder emptyWritesSkipped = new LongAdder();
    public static final LongAdder deflateFastStreams = new LongAdder();
    public static final LongAdder lz4SelectedCalls = new LongAdder();
    public static final LongAdder headerWritesDeferred = new LongAdder();
    public static final LongAdder headerFlushes = new LongAdder();
    public static final LongAdder sectorsDeferredFreed = new LongAdder();
    public static final LongAdder cleanForcesSkipped = new LongAdder();
    public static final LongAdder forcesPerformed = new LongAdder();

    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean(false);

    static {
        Set<String> disabled = parseDisableSet(System.getProperty("marrow.accel.disable", ""));
        boolean all = disabled.contains("all") || disabled.contains("storage");
        DISABLE_SKIP_EMPTY = all || disabled.contains("storage_skip_empty");
        DISABLE_COMPRESSION = all || disabled.contains("storage_compression");
        DISABLE_BATCH_HEADER = all || disabled.contains("storage_batch_header");
        DISABLE_SKIP_CLEAN_FORCE = all || disabled.contains("storage_skip_clean_force");

        if (STATS) {
            Thread hook = new Thread(StorageAccelState::printStatsOnce, "marrow-storage-accel-stats");
            hook.setDaemon(true);
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM is already shutting down.
            }
        }
    }

    private StorageAccelState() {}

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

    static CompressionMode parseCompressionMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return CompressionMode.AUTO;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "auto" -> CompressionMode.AUTO;
            case "deflate1", "zlib1", "1" -> CompressionMode.DEFLATE_1;
            case "deflate2", "zlib2", "2" -> CompressionMode.DEFLATE_2;
            case "deflate3", "zlib3", "3" -> CompressionMode.DEFLATE_3;
            case "deflate4", "zlib4", "4" -> CompressionMode.DEFLATE_4;
            case "deflate5", "zlib5", "5" -> CompressionMode.DEFLATE_5;
            case "deflate6", "zlib6", "6" -> CompressionMode.DEFLATE_6;
            case "deflate7", "zlib7", "7" -> CompressionMode.DEFLATE_7;
            case "deflate8", "zlib8", "8" -> CompressionMode.DEFLATE_8;
            case "deflate9", "zlib9", "9" -> CompressionMode.DEFLATE_9;
            case "lz4" -> CompressionMode.LZ4;
            case "vanilla", "default", "off" -> CompressionMode.VANILLA;
            default -> {
                System.err.println("[Marrow] Unknown -Dmarrow.storage.compression='" + raw
                    + "'; falling back to auto (valid: auto, deflate1..deflate9, lz4, vanilla)");
                yield CompressionMode.AUTO;
            }
        };
    }

    /**
     * Updates {@link #storageAccel} from whether a locally installed Vessel pack requests storage
     * acceleration, preserving {@link #FORCE} and honoring {@link #EXPLICIT_OFF}.
     */
    public static void syncFromVessel(boolean vesselRequested) {
        storageAccel = !EXPLICIT_OFF && (FORCE || vesselRequested);
    }

    /** Returns {@code true} when storage acceleration is enabled and not bypassed by Vessel config. */
    public static boolean isActive() {
        return storageAccel && !EXPLICIT_OFF && !PerfAccelConfig.isVesselStorageAccelDisabled();
    }

    /** Returns {@code true} when skipping empty {@code .mca} creation on {@code null} writes is active. */
    public static boolean isSkipEmptyWriteEnabled() {
        return isActive() && !DISABLE_SKIP_EMPTY;
    }

    /** Returns {@code true} when storage compression tuning is active. */
    public static boolean isCompressionEnabled() {
        return isActive() && !DISABLE_COMPRESSION && compressionMode != CompressionMode.VANILLA;
    }

    /** Returns {@code true} when crash-safe batched region header writes are active. */
    public static boolean isBatchHeaderEnabled() {
        return isActive() && !DISABLE_BATCH_HEADER;
    }

    /** Returns {@code true} when skipping redundant {@code FileChannel.force(true)} on clean files is active. */
    public static boolean isSkipCleanForceEnabled() {
        return isActive() && !DISABLE_SKIP_CLEAN_FORCE;
    }

    /** Formats a single-line summary of storage acceleration activity for logs and benchmarks. */
    public static String statsSummary() {
        return "storageAccel=" + storageAccel
            + " compression=" + compressionMode
            + " emptySkipped=" + emptyWritesSkipped.sum()
            + " deflateFast=" + deflateFastStreams.sum()
            + " lz4Selected=" + lz4SelectedCalls.sum()
            + " header(deferred=" + headerWritesDeferred.sum()
            + ",flushes=" + headerFlushes.sum()
            + ",sectorsFreed=" + sectorsDeferredFreed.sum() + ")"
            + " force(cleanSkipped=" + cleanForcesSkipped.sum()
            + ",performed=" + forcesPerformed.sum() + ")";
    }

    /** Prints {@link #statsSummary()} once when {@link #STATS} is enabled. */
    public static void printStatsOnce() {
        if (!STATS || !STATS_PRINTED.compareAndSet(false, true)) {
            return;
        }
        System.err.println("[Marrow] StorageAccel stats: " + statsSummary());
    }

    /** Resets all diagnostic counters (intended for tests and benchmark phases). */
    public static void resetStats() {
        emptyWritesSkipped.reset();
        deflateFastStreams.reset();
        lz4SelectedCalls.reset();
        headerWritesDeferred.reset();
        headerFlushes.reset();
        sectorsDeferredFreed.reset();
        cleanForcesSkipped.reset();
        forcesPerformed.reset();
    }
}
