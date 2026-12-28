package com.marrow.mc264.bloodstream;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipRunner;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.device.GpuDevice;
import java.util.Arrays;
import java.util.OptionalLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 4-frame ring-buffered GPU timestamp profiler publishing {@code bloodstream.gpu_stats} at ~10 Hz.
 *
 * <p>Uses non-blocking {@link GpuQueryPool#getValues(int, int)} readback and never overwrites a
 * slot whose previous queries are still in flight (required because Vulkan's
 * {@code writeTimestamp} calls {@code vkResetQueryPool} on the host before recording).
 * Gracefully outputs {@code -1} when timestamps are unavailable (for example Metal 3).
 *
 * <p>When {@code -Dmarrow.bloodstream.gpu_profile=true} is set, external {@code .zip} shaderpacks
 * additionally record 8 contiguous per-stage GPU timestamps (fitting inside the existing
 * {@link #TS_COUNT} = 13 queries per ring slot), publish {@code bloodstream.zip_gpu_stats} at
 * ~10 Hz, and emit a compact summary line every ~2 seconds. Skipped stages report
 * {@link #US_INACTIVE} ({@code -2}, logged as {@code inactive}); active stages without GPU
 * timestamps report {@link #US_UNAVAILABLE} ({@code -1}, logged as {@code unavailable}).
 * The 17-field {@code bloodstream.gpu_stats} format stays unchanged in both modes.
 */
public final class BloodstreamProfiler implements AutoCloseable, BloodstreamZipRunner.StageMarker {
    /** Opt-in host-only JVM property enabling per-stage ZIP shaderpack GPU profiling. */
    public static final String PROP_GPU_PROFILE = HostCoreRuntime.PROP_BLOODSTREAM_GPU_PROFILE;
    /** Ephemeral 17-integer CSV telemetry key (kept stable for {@code bloodstream} consumers). */
    public static final String CFG_GPU_STATS = "bloodstream.gpu_stats";
    /** Ephemeral structured per-stage ZIP shaderpack GPU telemetry key (opt-in). */
    public static final String CFG_ZIP_GPU_STATS = "bloodstream.zip_gpu_stats";

    /** Sentinel timing value (microseconds) when GPU timestamps are unsupported or not yet ready. */
    public static final long US_UNAVAILABLE = -1L;
    /** Sentinel timing value (microseconds) when a ZIP stage was skipped on the sampled frame. */
    public static final long US_INACTIVE = -2L;

    public static final int TS_START = 0;
    public static final int TS_AFTER_SHADOW = 1;
    public static final int TS_AFTER_GBUF = 2;
    public static final int TS_AFTER_SKY = 3;
    public static final int TS_AFTER_GI = 4;
    public static final int TS_AFTER_VOL = 5;
    public static final int TS_AFTER_DEFERRED = 6;
    public static final int TS_AFTER_TRANS = 7;
    public static final int TS_AFTER_TAA = 8;
    public static final int TS_AFTER_BLOOM = 9;
    public static final int TS_AFTER_STYLE = 10;
    public static final int TS_AFTER_FINAL = 11;
    public static final int TS_END = 12;
    public static final int TS_COUNT = 13;

    public static final int ZIP_STAGE_BEGIN = BloodstreamZipRunner.PROFILE_STAGE_BEGIN;
    public static final int ZIP_STAGE_SHADOW = BloodstreamZipRunner.PROFILE_STAGE_SHADOW;
    public static final int ZIP_STAGE_PREPARE = BloodstreamZipRunner.PROFILE_STAGE_PREPARE;
    public static final int ZIP_STAGE_GBUFFERS = BloodstreamZipRunner.PROFILE_STAGE_GBUFFERS;
    public static final int ZIP_STAGE_DEFERRED = BloodstreamZipRunner.PROFILE_STAGE_DEFERRED;
    public static final int ZIP_STAGE_TRANSLUCENT = BloodstreamZipRunner.PROFILE_STAGE_TRANSLUCENT;
    public static final int ZIP_STAGE_COMPOSITE = BloodstreamZipRunner.PROFILE_STAGE_COMPOSITE;
    public static final int ZIP_STAGE_FINAL = BloodstreamZipRunner.PROFILE_STAGE_FINAL;
    public static final int ZIP_STAGE_COUNT = BloodstreamZipRunner.PROFILE_STAGE_COUNT;
    /** Closing timestamp index for a staged ZIP frame ({@code 0..9} fits within {@link #TS_COUNT}). */
    public static final int ZIP_TS_END = ZIP_STAGE_COUNT + 1;
    /** Number of contiguous timestamps written for a staged ZIP frame. */
    public static final int ZIP_TS_COUNT = ZIP_STAGE_COUNT + 2;

    private static final String[] ZIP_STAGE_NAMES = {
        "begin",
        "shadow",
        "prepare",
        "gbuffers",
        "deferred",
        "translucent",
        "composite",
        "final"
    };

    private static final byte MODE_BUILTIN = 0;
    private static final byte MODE_ZIP_TOTAL = 1;
    private static final byte MODE_ZIP_STAGED = 2;
    private static final byte MODE_DISCARD = 3;

    public static final int RING_SIZE = 4;
    public static final long SAMPLE_INTERVAL_NS = 50_000_000L; // 50 ms (~20 Hz; avoids 13 ALL_COMMANDS timestamps/frame)
    public static final long PUBLISH_INTERVAL_NS = 100_000_000L; // 100 ms (~10 Hz)
    public static final long LOG_INTERVAL_NS = 2_000_000_000L; // 2 s periodic local debug summary
    private static final int ZIP_HISTORY_SIZE = 64; // power of two; ~3.2 s at 20 Hz

    private final boolean zipProfileEnabled;
    private final LongSupplier nanoClock;
    private final Consumer<String> logSink;
    private final BiConsumer<String, String> configSink;

    private GpuQueryPool pool;
    private boolean initAttempted;
    private boolean supported;
    private double periodNs;

    private final boolean[] slotPending = new boolean[RING_SIZE];
    private final byte[] slotMode = new byte[RING_SIZE];
    private final int[] slotQueryCount = new int[RING_SIZE];
    private final int[] slotGeneration = new int[RING_SIZE];
    private final int[] slotZipActiveMask = new int[RING_SIZE];
    private final int[] slotZipPasses = new int[RING_SIZE];
    private final int[] slotZipDepthCopies = new int[RING_SIZE];
    private final int[] slotZipColorBlits = new int[RING_SIZE];
    private final int[] slotZipMipRebuilds = new int[RING_SIZE];

    private final long[] lastUs = new long[12]; // total, shadow, gbuf, sky, gi, vol, deferred, trans, taa, bloom, style, final
    private final long[] lastZipStageUs = new long[ZIP_STAGE_COUNT];
    private final long[] zipTotalRing = new long[ZIP_HISTORY_SIZE];
    private final long[] zipTotalScratch = new long[ZIP_HISTORY_SIZE];
    private final StringBuilder sb = new StringBuilder(256);

    private int ringCursor;
    private int activeSlot = -1;
    private int activeWrittenCount;
    private int activeZipStageCount;
    private int frameZipActiveMask;
    private int generation;
    private boolean lastFrameWasZip;
    private long lastSampleNs;
    private long lastPublishNs;
    private long lastZipLogNs;
    private long lastSwapUs;
    private long frameSeq;

    private long lastZipTotalUs = US_UNAVAILABLE;
    private int lastZipActiveMask;
    private int lastZipPasses;
    private int lastZipDepthCopies;
    private int lastZipColorBlits;
    private int lastZipMipRebuilds;
    private boolean hasZipFrame;
    private boolean hasZipSample;
    private int zipTotalCursor;
    private int zipTotalCount;

    /** Creates a profiler reading {@link #PROP_GPU_PROFILE} from JVM system properties. */
    public BloodstreamProfiler() {
        this(Boolean.getBoolean(PROP_GPU_PROFILE), System::nanoTime, System.out::println, null);
    }

    /** Creates a profiler with explicit ZIP profiling toggle, clock, log sink, and fallback config sink. */
    public BloodstreamProfiler(
        boolean zipProfileEnabled,
        LongSupplier nanoClock,
        Consumer<String> logSink,
        BiConsumer<String, String> configSink
    ) {
        this.zipProfileEnabled = zipProfileEnabled;
        this.nanoClock = nanoClock != null ? nanoClock : System::nanoTime;
        this.logSink = logSink;
        this.configSink = configSink;
        Arrays.fill(lastUs, US_UNAVAILABLE);
        Arrays.fill(lastZipStageUs, US_UNAVAILABLE);
    }

    /** Returns {@code true} when opt-in per-stage ZIP shaderpack GPU profiling is enabled. */
    public boolean isZipProfileEnabled() {
        return zipProfileEnabled;
    }

    /** Returns {@code true} when GPU timestamp queries initialized and remain healthy. */
    public boolean isSupported() {
        return supported;
    }

    /** Begins a built-in Bloodstream v2 frame. */
    public void beginFrame(GpuDevice device, CommandEncoder encoder) {
        beginFrameInternal(device, encoder, false);
    }

    /** Begins an external {@code .zip} shaderpack frame. */
    public void beginZipFrame(GpuDevice device, CommandEncoder encoder) {
        beginFrameInternal(device, encoder, true);
    }

    private void beginFrameInternal(GpuDevice device, CommandEncoder encoder, boolean isZip) {
        if (frameSeq > 0L && lastFrameWasZip != isZip) {
            invalidateStats();
        }
        lastFrameWasZip = isZip;
        frameSeq++;
        activeSlot = -1;
        activeWrittenCount = 0;
        activeZipStageCount = 0;
        frameZipActiveMask = 0;

        if (!initAttempted) {
            initAttempted = true;
            float period = device != null && device.getDeviceInfo() != null
                ? device.getDeviceInfo().timestampPeriod() : 0.0f;
            if (period > 0.0f && Float.isFinite(period)) {
                try {
                    pool = device.createTimestampQueryPool(RING_SIZE * TS_COUNT);
                    periodNs = period;
                    supported = pool != null;
                } catch (RuntimeException ex) {
                    supported = false;
                    pool = null;
                    System.err.println("[bloodstream] GPU timestamp queries unavailable: " + ex.getMessage());
                }
            } else {
                supported = false;
            }
        }
        if (!supported || pool == null) {
            return;
        }

        long now = nanoClock.getAsLong();
        if (lastSampleNs != 0L && now - lastSampleNs < SAMPLE_INTERVAL_NS) {
            return;
        }
        lastSampleNs = now;
        // Drain any completed pending slots before opening a new timestamped frame.
        for (int i = 0; i < RING_SIZE; i++) {
            int s = (ringCursor + i) & (RING_SIZE - 1);
            if (slotPending[s] && tryReadSlot(s)) {
                slotPending[s] = false;
            }
            if (!supported) {
                return;
            }
        }
        int slot = ringCursor;
        if (slotPending[slot]) {
            // Slot is still in flight on the GPU (or backend is a no-op like Metal 3); skip reusing it.
            return;
        }
        ringCursor = (ringCursor + 1) & (RING_SIZE - 1);
        activeSlot = slot;
        mark(encoder, TS_START);
        if (activeSlot >= 0) {
            activeWrittenCount = 1;
        }
    }

    /** Writes a timestamp query at {@code index} within the active ring slot, if sampling. */
    public void mark(CommandEncoder encoder, int index) {
        if (!supported || activeSlot < 0 || pool == null || index < 0 || index >= TS_COUNT) {
            return;
        }
        try {
            encoder.writeTimestamp(pool, activeSlot * TS_COUNT + index);
        } catch (RuntimeException ex) {
            disableTimestamps("Disabling GPU timestamp queries after error: " + ex.getMessage());
        }
    }

    @Override
    public void onStageEnd(CommandEncoder encoder, int stage, boolean active) {
        if (!zipProfileEnabled || stage < 0 || stage >= ZIP_STAGE_COUNT) {
            return;
        }
        if (active) {
            frameZipActiveMask |= (1 << stage);
        }
        if (activeSlot >= 0 && stage == activeZipStageCount) {
            int tsIdx = stage + 1;
            mark(encoder, tsIdx);
            if (activeSlot >= 0) {
                activeZipStageCount++;
                activeWrittenCount = tsIdx + 1;
            }
        }
    }

    /** Records the latest pack/preset swap latency in microseconds. */
    public void recordSwapUs(long swapUs) {
        if (swapUs >= 0L) {
            this.lastSwapUs = swapUs;
        }
    }

    /**
     * Marks all currently in-flight ring slots stale without resetting or overwriting them on the
     * GPU, and clears cached readouts and rolling ZIP totals. Call on pack load, unload, or mode
     * switch so older samples cannot leak into the new pack's telemetry.
     */
    public void invalidateStats() {
        generation++;
        Arrays.fill(lastUs, US_UNAVAILABLE);
        resetZipReadout();
    }

    private void resetZipReadout() {
        lastZipTotalUs = US_UNAVAILABLE;
        Arrays.fill(lastZipStageUs, US_UNAVAILABLE);
        lastZipActiveMask = 0;
        lastZipPasses = 0;
        lastZipDepthCopies = 0;
        lastZipColorBlits = 0;
        lastZipMipRebuilds = 0;
        hasZipFrame = false;
        hasZipSample = false;
        zipTotalCursor = 0;
        zipTotalCount = 0;
        lastZipLogNs = 0L;
    }

    private void disableTimestamps(String message) {
        supported = false;
        activeSlot = -1;
        Arrays.fill(lastUs, US_UNAVAILABLE);
        hasZipSample = false;
        lastZipTotalUs = US_UNAVAILABLE;
        zipTotalCursor = 0;
        zipTotalCount = 0;
        for (int s = 0; s < ZIP_STAGE_COUNT; s++) {
            lastZipStageUs[s] = hasZipFrame && (lastZipActiveMask & (1 << s)) == 0
                ? US_INACTIVE : US_UNAVAILABLE;
        }
        System.err.println("[bloodstream] " + message);
    }

    /** Ends a built-in Bloodstream v2 frame. */
    public void endFrame(
        CommandEncoder encoder,
        HostCoreRuntime runtime,
        int shadowSections,
        int shadowDraws,
        int emitters
    ) {
        if (activeSlot >= 0) {
            mark(encoder, TS_END);
            if (activeSlot >= 0) {
                slotMode[activeSlot] = MODE_BUILTIN;
                slotQueryCount[activeSlot] = TS_COUNT;
                slotGeneration[activeSlot] = generation;
                slotPending[activeSlot] = true;
            }
            activeSlot = -1;
        }
        long now = nanoClock.getAsLong();
        if (canPublish(runtime) && (lastPublishNs == 0L || now - lastPublishNs >= PUBLISH_INTERVAL_NS)) {
            lastPublishNs = now;
            publish(runtime, shadowSections, shadowDraws, emitters);
        }
    }

    /** Ends an external {@code .zip} shaderpack frame without per-frame operation counters. */
    public void endZipFrame(
        CommandEncoder encoder,
        HostCoreRuntime runtime,
        int shadowSections,
        int shadowDraws,
        boolean forcePublish
    ) {
        endZipFrame(encoder, runtime, shadowSections, shadowDraws, 0, 0, 0, 0, forcePublish);
    }

    /**
     * Ends an external {@code .zip} shaderpack frame. Uses 2 timestamps (total-only) by default,
     * or {@link #ZIP_TS_COUNT} timestamps plus per-frame counters when
     * {@link #isZipProfileEnabled()} is {@code true}.
     */
    public void endZipFrame(
        CommandEncoder encoder,
        HostCoreRuntime runtime,
        int shadowSections,
        int shadowDraws,
        int activePasses,
        int depthCopies,
        int colorBlits,
        int mipRebuilds,
        boolean forcePublish
    ) {
        if (activeSlot >= 0) {
            if (zipProfileEnabled) {
                if (activeZipStageCount == ZIP_STAGE_COUNT) {
                    mark(encoder, ZIP_TS_END);
                    if (activeSlot >= 0) {
                        slotMode[activeSlot] = MODE_ZIP_STAGED;
                        slotQueryCount[activeSlot] = ZIP_TS_COUNT;
                        slotGeneration[activeSlot] = generation;
                        slotZipActiveMask[activeSlot] = frameZipActiveMask;
                        slotZipPasses[activeSlot] = activePasses;
                        slotZipDepthCopies[activeSlot] = depthCopies;
                        slotZipColorBlits[activeSlot] = colorBlits;
                        slotZipMipRebuilds[activeSlot] = mipRebuilds;
                        slotPending[activeSlot] = true;
                    }
                } else {
                    // Stage markers were incomplete; drain only written queries and discard.
                    slotMode[activeSlot] = MODE_DISCARD;
                    slotQueryCount[activeSlot] = activeWrittenCount;
                    slotGeneration[activeSlot] = generation;
                    slotPending[activeSlot] = true;
                }
            } else {
                mark(encoder, TS_AFTER_SHADOW);
                if (activeSlot >= 0) {
                    slotMode[activeSlot] = MODE_ZIP_TOTAL;
                    slotQueryCount[activeSlot] = 2;
                    slotGeneration[activeSlot] = generation;
                    slotPending[activeSlot] = true;
                }
            }
            activeSlot = -1;
        }

        if (zipProfileEnabled) {
            hasZipFrame = true;
            if (!hasZipSample || !supported) {
                lastZipActiveMask = frameZipActiveMask;
                lastZipPasses = activePasses;
                lastZipDepthCopies = depthCopies;
                lastZipColorBlits = colorBlits;
                lastZipMipRebuilds = mipRebuilds;
                lastZipTotalUs = US_UNAVAILABLE;
                for (int s = 0; s < ZIP_STAGE_COUNT; s++) {
                    lastZipStageUs[s] = (frameZipActiveMask & (1 << s)) != 0 ? US_UNAVAILABLE : US_INACTIVE;
                }
            }
        }

        long now = nanoClock.getAsLong();
        if (canPublish(runtime) && (forcePublish || lastPublishNs == 0L || now - lastPublishNs >= PUBLISH_INTERVAL_NS)) {
            lastPublishNs = now;
            publish(runtime, shadowSections, shadowDraws, 0);
            if (zipProfileEnabled) {
                publishZip(runtime);
            }
        }
        if (zipProfileEnabled && logSink != null && hasZipFrame) {
            if (lastZipLogNs == 0L) {
                lastZipLogNs = now;
            } else if (now - lastZipLogNs >= LOG_INTERVAL_NS) {
                lastZipLogNs = now;
                logSink.accept(formatZipLogLine());
            }
        }
    }

    /**
     * Aborts an in-progress ZIP frame that failed or returned early. Any timestamps already
     * recorded into the active ring slot stay marked pending and are drained and discarded without
     * waiting on unwritten query indices or publishing partial telemetry.
     */
    public void abortZipFrame() {
        if (activeSlot >= 0) {
            if (activeWrittenCount > 0) {
                slotMode[activeSlot] = MODE_DISCARD;
                slotQueryCount[activeSlot] = activeWrittenCount;
                slotGeneration[activeSlot] = generation;
                slotPending[activeSlot] = true;
            }
            activeSlot = -1;
        }
        activeWrittenCount = 0;
        activeZipStageCount = 0;
        frameZipActiveMask = 0;
    }

    /** Clears cached telemetry and publishes unavailable ({@code -1}) stats after an error. */
    public void publishError(HostCoreRuntime runtime) {
        invalidateStats();
        if (!canPublish(runtime)) {
            return;
        }
        publish(runtime, 0, 0, 0);
        if (zipProfileEnabled) {
            publishZip(runtime);
        }
    }

    private boolean tryReadSlot(int slot) {
        try {
            int count = slotQueryCount[slot];
            if (count <= 0) {
                return true;
            }
            OptionalLong[] vals = pool.getValues(slot * TS_COUNT, count);
            if (vals == null || vals.length < count) {
                return false;
            }
            for (int i = 0; i < count; i++) {
                if (vals[i] == null || vals[i].isEmpty()) {
                    return false;
                }
            }
            byte mode = slotMode[slot];
            if (mode == MODE_DISCARD || slotGeneration[slot] != generation) {
                return true;
            }
            if (mode == MODE_ZIP_TOTAL) {
                Arrays.fill(lastUs, US_UNAVAILABLE);
                lastUs[0] = deltaUs(vals[0].getAsLong(), vals[1].getAsLong());
                return true;
            }
            if (mode == MODE_ZIP_STAGED) {
                long total = deltaUs(vals[TS_START].getAsLong(), vals[ZIP_TS_END].getAsLong());
                Arrays.fill(lastUs, US_UNAVAILABLE);
                lastUs[0] = total;
                lastZipTotalUs = total;
                int mask = slotZipActiveMask[slot];
                lastZipActiveMask = mask;
                for (int s = 0; s < ZIP_STAGE_COUNT; s++) {
                    if ((mask & (1 << s)) == 0) {
                        lastZipStageUs[s] = US_INACTIVE;
                    } else {
                        lastZipStageUs[s] = deltaUs(vals[s].getAsLong(), vals[s + 1].getAsLong());
                    }
                }
                lastZipPasses = slotZipPasses[slot];
                lastZipDepthCopies = slotZipDepthCopies[slot];
                lastZipColorBlits = slotZipColorBlits[slot];
                lastZipMipRebuilds = slotZipMipRebuilds[slot];
                hasZipSample = true;
                if (total >= 0L) {
                    zipTotalRing[zipTotalCursor] = total;
                    zipTotalCursor = (zipTotalCursor + 1) & (ZIP_HISTORY_SIZE - 1);
                    if (zipTotalCount < ZIP_HISTORY_SIZE) {
                        zipTotalCount++;
                    }
                }
                return true;
            }
            long t0 = vals[TS_START].getAsLong();
            long tEnd = vals[TS_END].getAsLong();
            lastUs[0] = deltaUs(t0, tEnd);
            lastUs[1] = deltaUs(t0, vals[TS_AFTER_SHADOW].getAsLong());
            lastUs[2] = deltaUs(vals[TS_AFTER_SHADOW].getAsLong(), vals[TS_AFTER_GBUF].getAsLong());
            lastUs[3] = deltaUs(vals[TS_AFTER_GBUF].getAsLong(), vals[TS_AFTER_SKY].getAsLong());
            lastUs[4] = deltaUs(vals[TS_AFTER_SKY].getAsLong(), vals[TS_AFTER_GI].getAsLong());
            lastUs[5] = deltaUs(vals[TS_AFTER_GI].getAsLong(), vals[TS_AFTER_VOL].getAsLong());
            lastUs[6] = deltaUs(vals[TS_AFTER_VOL].getAsLong(), vals[TS_AFTER_DEFERRED].getAsLong());
            lastUs[7] = deltaUs(vals[TS_AFTER_DEFERRED].getAsLong(), vals[TS_AFTER_TRANS].getAsLong());
            lastUs[8] = deltaUs(vals[TS_AFTER_TRANS].getAsLong(), vals[TS_AFTER_TAA].getAsLong());
            lastUs[9] = deltaUs(vals[TS_AFTER_TAA].getAsLong(), vals[TS_AFTER_BLOOM].getAsLong());
            lastUs[10] = deltaUs(vals[TS_AFTER_BLOOM].getAsLong(), vals[TS_AFTER_STYLE].getAsLong());
            lastUs[11] = deltaUs(vals[TS_AFTER_STYLE].getAsLong(), vals[TS_AFTER_FINAL].getAsLong());
            return true;
        } catch (RuntimeException ex) {
            disableTimestamps("Failed reading GPU timestamp queries: " + ex.getMessage());
            return false;
        }
    }

    private long deltaUs(long a, long b) {
        if (Long.compareUnsigned(b, a) < 0) {
            return 0L;
        }
        long diff = b - a;
        if (diff < 0L) {
            return 0L;
        }
        double ns = (double) diff * periodNs;
        if (!Double.isFinite(ns) || ns < 0.0) {
            return US_UNAVAILABLE;
        }
        return Math.round(ns * 0.001);
    }

    private boolean canPublish(HostCoreRuntime runtime) {
        return runtime != null || configSink != null;
    }

    private void emitConfig(HostCoreRuntime runtime, String key, String value) {
        if (runtime != null) {
            runtime.setConfig(key, value);
        } else if (configSink != null) {
            configSink.accept(key, value);
        }
    }

    private void publish(HostCoreRuntime runtime, int shadowSections, int shadowDraws, int emitters) {
        sb.setLength(0);
        for (int i = 0; i < 12; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(lastUs[i]);
        }
        sb.append(',').append(shadowSections);
        sb.append(',').append(shadowDraws);
        sb.append(',').append(emitters);
        sb.append(',').append(lastSwapUs);
        sb.append(',').append(frameSeq);
        emitConfig(runtime, CFG_GPU_STATS, sb.toString());
    }

    private void publishZip(HostCoreRuntime runtime) {
        emitConfig(runtime, CFG_ZIP_GPU_STATS, formatZipStats());
    }

    /** Formats the latest structured {@link #CFG_ZIP_GPU_STATS} payload. */
    public String formatZipStats() {
        sb.setLength(0);
        sb.append("v1,total=").append(lastZipTotalUs);
        for (int s = 0; s < ZIP_STAGE_COUNT; s++) {
            sb.append(',').append(ZIP_STAGE_NAMES[s]).append('=').append(lastZipStageUs[s]);
        }
        sb.append(",passes=").append(lastZipPasses);
        sb.append(",depth_copies=").append(lastZipDepthCopies);
        sb.append(",color_blits=").append(lastZipColorBlits);
        sb.append(",mip_rebuilds=").append(lastZipMipRebuilds);
        sb.append(",frame=").append(frameSeq);
        return sb.toString();
    }

    /** Formats the compact single-line periodic local debug log for ZIP shaderpack profiling. */
    public String formatZipLogLine() {
        sb.setLength(0);
        sb.append("[bloodstream-zip] gpu total=");
        appendStageValue(sb, lastZipTotalUs);
        if (zipTotalCount > 0) {
            int n = zipTotalCount;
            System.arraycopy(zipTotalRing, 0, zipTotalScratch, 0, n);
            Arrays.sort(zipTotalScratch, 0, n);
            long p50 = zipTotalScratch[nearestRankIndex(n, 50)];
            long p95 = zipTotalScratch[nearestRankIndex(n, 95)];
            sb.append(" (p50=");
            appendMs(sb, p50);
            sb.append(" p95=");
            appendMs(sb, p95);
            sb.append(" n=").append(n).append(')');
        }
        for (int s = 0; s < ZIP_STAGE_COUNT; s++) {
            sb.append(' ').append(ZIP_STAGE_NAMES[s]).append('=');
            appendStageValue(sb, lastZipStageUs[s]);
        }
        sb.append(" | passes=").append(lastZipPasses);
        sb.append(" depthCopies=").append(lastZipDepthCopies);
        sb.append(" colorBlits=").append(lastZipColorBlits);
        sb.append(" mipRebuilds=").append(lastZipMipRebuilds);
        return sb.toString();
    }

    private static int nearestRankIndex(int n, int pct) {
        int idx = ((n * pct + 99) / 100) - 1;
        if (idx < 0) {
            return 0;
        }
        return Math.min(idx, n - 1);
    }

    private static void appendStageValue(StringBuilder out, long us) {
        if (us == US_INACTIVE) {
            out.append("inactive");
        } else if (us < 0L) {
            out.append("unavailable");
        } else {
            appendMs(out, us);
        }
    }

    private static void appendMs(StringBuilder out, long us) {
        // Round microseconds to nearest 0.01 ms (10 us) without allocating or depending on Locale.
        long hundredths = (us >= Long.MAX_VALUE - 5L) ? (Long.MAX_VALUE / 10L) : ((us + 5L) / 10L);
        long whole = hundredths / 100L;
        long frac = hundredths % 100L;
        out.append(whole).append('.');
        if (frac < 10L) {
            out.append('0');
        }
        out.append(frac).append("ms");
    }

    @Override
    public void close() {
        if (pool != null) {
            pool.close();
            pool = null;
        }
        supported = false;
        initAttempted = false;
        periodNs = 0.0;
        ringCursor = 0;
        activeSlot = -1;
        activeWrittenCount = 0;
        activeZipStageCount = 0;
        frameZipActiveMask = 0;
        generation = 0;
        lastFrameWasZip = false;
        lastSampleNs = 0L;
        lastPublishNs = 0L;
        lastSwapUs = 0L;
        frameSeq = 0L;
        Arrays.fill(slotPending, false);
        Arrays.fill(slotMode, MODE_BUILTIN);
        Arrays.fill(slotQueryCount, 0);
        Arrays.fill(slotGeneration, 0);
        Arrays.fill(slotZipActiveMask, 0);
        Arrays.fill(slotZipPasses, 0);
        Arrays.fill(slotZipDepthCopies, 0);
        Arrays.fill(slotZipColorBlits, 0);
        Arrays.fill(slotZipMipRebuilds, 0);
        Arrays.fill(lastUs, US_UNAVAILABLE);
        resetZipReadout();
    }
}
