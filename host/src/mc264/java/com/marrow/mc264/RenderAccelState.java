package com.marrow.mc264;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreAgent;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Mc264RenderAccelHooks;
import com.marrow.hostcore.PerfAccelConfig;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Capability-gated activation flags, static ablation kill-switches, and lightweight counters
 * for Renderpearl backend, frontend, and frame-graph acceleration on Minecraft 26.4.1.
 *
 * <p>All acceleration is disabled by default on bare Marrow. It turns on only when
 * {@link HostAbi#HOOK_STATE_DEDUP} (bit 44) is active in the runtime hook mask, or when
 * {@code -Dmarrow.accel.force=true} is passed for standalone testing.
 */
public final class RenderAccelState {

    /** Hook bit enabling Renderpearl state deduplication and frame acceleration (bit 44). */
    public static final long HOOK_STATE_DEDUP = HostAbi.HOOK_STATE_DEDUP;

    /** Standalone override for smoke and ablation runs (default {@code false}). */
    public static final boolean FORCE = Boolean.getBoolean("marrow.accel.force");

    /** Prints {@link #statsSummary()} on shutdown when {@code true}. */
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Keeps Vulkan debug labels and diagnostic checkpoints enabled when {@code true}. */
    public static final boolean VK_DEBUG = Boolean.getBoolean("marrow.vk.debug");

    // Per-feature ablation kill-switches, parsed once from -Dmarrow.accel.disable=...
    public static final boolean DISABLE_BARRIERS;
    public static final boolean DISABLE_COPY_SRC_TRACK;
    public static final boolean DISABLE_FB_CACHE;
    public static final boolean DISABLE_BV_CACHE;
    public static final boolean DISABLE_PERSIST_MAP;
    public static final boolean DISABLE_NO_DEBUG;
    public static final boolean DISABLE_EMPTY_TRANSIENT;
    public static final boolean DISABLE_CLEAR_LAYOUT;
    public static final boolean DISABLE_UNIFIED_LAYOUTS;
    public static final boolean DISABLE_PIPE_CACHE;
    public static final boolean DISABLE_FE_DEDUP;
    public static final boolean DISABLE_VK_DEDUP;
    public static final boolean DISABLE_ASYNC_PRESENT;
    public static final boolean DISABLE_ASYNC_DXGI_PRESENT;
    public static final boolean DISABLE_FAST_FENCE_POLL;
    public static final boolean DISABLE_IN_FLIGHT_3;
    public static final boolean DISABLE_DEAD_CLEARS;
    public static final boolean DISABLE_SKY_CACHE;
    public static final boolean DISABLE_UBO_DEDUP;
    public static final boolean DISABLE_LIGHTMAP_DEDUP;
    public static final boolean DISABLE_SDL_EVENT;
    public static final boolean DISABLE_CLOUD_UBO;
    public static final boolean DISABLE_BLIT_SKY_DEPTH;
    public static final boolean DISABLE_MOVING_BLOCK;
    public static final boolean DISABLE_DEBUG_OVERLAY;
    public static final boolean DISABLE_MAIN_LOAD_STORE;
    public static final boolean DISABLE_FAST_PARTICLES;
    public static final boolean DISABLE_FAST_CLOUDS;
    /** Spin-wait iterations for async-present worker threads (0 on <= 2 CPUs). */
    public static final int ASYNC_PRESENT_WORKER_SPINS;
    /** Spin-wait iterations when draining an async present (0 on <= 2 CPUs). */
    public static final int ASYNC_PRESENT_WAIT_SPINS;

    /** Dynamic activation gate; {@code false} by default on bare Marrow. */
    public static volatile boolean stateDedup = FORCE;

    /** Set by {@link RenderpearlWorldBridge} while pre-translucent opaque-depth capture is armed so main depth is stored. */
    public static volatile boolean opaqueDepthCaptureArmed;

    /** Set from {@code GpuDebugOptions.useValidationLayers()} during Vulkan device creation. */
    public static volatile boolean validationLayersEnabled;

    /** Set when {@code VK_KHR_unified_image_layouts} is enabled on the created Vulkan device. */
    public static volatile boolean unifiedLayoutsActive;

    /** Set when a disk-backed {@code VkPipelineCache} was created on the Vulkan device. */
    public static volatile boolean pipelineCacheActive;

    /** Number of bytes loaded from the disk {@code VkPipelineCache} (0 on cold start). */
    public static volatile long pipelineCacheLoadedBytes;

    /** Number of bytes saved to the disk {@code VkPipelineCache} on device close. */
    public static volatile long pipelineCacheSavedBytes;

    // Lightweight counters (updated on the single Render thread).
    public static long barriersSkipped;
    public static long barriersEmitted;
    public static long copyReadBarriersSkipped;
    // Per-site barrier counts (updated only when STATS is true).
    public static long barriersEmitEnd;
    public static long barriersEmitGfx;
    public static long barriersEmitBufWrite;
    public static long barriersEmitBufCopy;
    public static long barriersEmitClear;
    public static long barriersEmitTexWrite;
    public static long barriersEmitBufToTex;
    public static long barriersEmitTexToBuf;
    public static long barriersEmitTexToTex;
    public static long fbCacheHits;
    public static long fbCacheMisses;
    public static long bvCacheHits;
    public static long bvCacheMisses;
    public static long persistMapHits;
    public static long persistMapMisses;
    public static long emptyTransientSkipped;
    public static long clearsSkipped;
    public static long mainColorClearsSkipped;
    public static long mainDepthStoresSkipped;
    public static long skyCacheHits;
    public static long skyCacheMisses;
    public static long uboWritesSkipped;
    public static long lightmapSkipped;
    public static long cloudRotatesSkipped;
    public static long fePipelineSkipped;
    public static long feUniformSkipped;
    public static long descUpdatesSkipped;
    public static long vkStateSkipped;
    public static long debugCallsSkipped;
    public static long asyncPresents;
    public static long asyncPresentWaits;
    public static long asyncDxgiPresents;
    public static long asyncDxgiPresentWaits;
    public static long fastFencePolls;
    public static long fastFencePollHits;
    public static long feUniformRepushFast;
    public static long movingBlockHits;
    public static long movingBlockMisses;
    public static long debugOverlaySkipped;
    public static long sdlEventReuses;
    public static long particleQuadsFast;
    public static long particleQuadsBulk;
    public static long cloudMeshesFast;

    private static volatile long lastBridgeMask;
    private record EarlyHookCache(
        long gen, String propA, String propB, long disabledMask, long checkedBits, long foundBits
    ) {}
    private static volatile EarlyHookCache earlyHookCache;
    private static final AtomicLong EARLY_CLOT_SCAN_COUNT = new AtomicLong();
    private static volatile long lastSyncedMask = Long.MIN_VALUE;

    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean(false);
    private static volatile Runnable preStatsShutdownCallback;

    static {
        Set<String> disabled = parseDisableSet(System.getProperty("marrow.accel.disable", ""));
        boolean all = disabled.contains("all");
        DISABLE_BARRIERS = all || disabled.contains("barriers");
        DISABLE_COPY_SRC_TRACK = all || disabled.contains("copy_src_track");
        DISABLE_FB_CACHE = all || disabled.contains("fb_cache");
        DISABLE_BV_CACHE = all || disabled.contains("bv_cache");
        DISABLE_PERSIST_MAP = all || disabled.contains("persist_map");
        DISABLE_NO_DEBUG = all || disabled.contains("no_debug");
        DISABLE_EMPTY_TRANSIENT = all || disabled.contains("empty_transient");
        DISABLE_CLEAR_LAYOUT = all || disabled.contains("clear_layout");
        DISABLE_UNIFIED_LAYOUTS = all || disabled.contains("unified_layouts");
        DISABLE_PIPE_CACHE = all || disabled.contains("pipe_cache");
        DISABLE_FE_DEDUP = all || disabled.contains("fe_dedup");
        DISABLE_VK_DEDUP = all || disabled.contains("vk_dedup");
        int procs = Runtime.getRuntime().availableProcessors();
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        boolean optInAsyncPresent = Boolean.getBoolean("marrow.accel.async_present");
        boolean optInAsyncDxgi = Boolean.getBoolean("marrow.accel.async_dxgi_present");
        ASYNC_PRESENT_WORKER_SPINS = procs <= 2 ? 0 : 256;
        ASYNC_PRESENT_WAIT_SPINS = procs <= 2 ? 0 : 512;
        // Default-off on Windows (avoids timer quantization and hybrid P+E-core wakeup spikes);
        // auto-enabled on POSIX when >= 2 CPUs are available, with 0 spin-wait on <= 2 CPUs.
        DISABLE_ASYNC_PRESENT = all || disabled.contains("async_present")
            || ((isWindows || procs < 2) && !optInAsyncPresent);
        DISABLE_ASYNC_DXGI_PRESENT = all || disabled.contains("async_dxgi_present")
            || disabled.contains("async_present") || !optInAsyncDxgi;
        DISABLE_FAST_FENCE_POLL = all || disabled.contains("fast_fence_poll");
        DISABLE_IN_FLIGHT_3 = all || disabled.contains("in_flight_3");
        DISABLE_DEAD_CLEARS = all || disabled.contains("dead_clears");
        DISABLE_SKY_CACHE = all || disabled.contains("sky_cache");
        DISABLE_UBO_DEDUP = all || disabled.contains("ubo_dedup");
        DISABLE_LIGHTMAP_DEDUP = all || disabled.contains("lightmap_dedup");
        DISABLE_SDL_EVENT = all || disabled.contains("sdl_event");
        DISABLE_CLOUD_UBO = all || disabled.contains("cloud_ubo");
        DISABLE_BLIT_SKY_DEPTH = all || disabled.contains("blit_sky_depth");
        DISABLE_MOVING_BLOCK = all || disabled.contains("moving_block");
        DISABLE_DEBUG_OVERLAY = all || disabled.contains("debug_overlay");
        DISABLE_MAIN_LOAD_STORE = all || disabled.contains("main_load_store");
        DISABLE_FAST_PARTICLES = all || disabled.contains("fast_particles");
        DISABLE_FAST_CLOUDS = all || disabled.contains("fast_clouds");

        if (STATS) {
            Thread hook = new Thread(RenderAccelState::printStatsOnce, "marrow-accel-stats");
            hook.setDaemon(true);
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM is already shutting down.
            }
        }
    }

    private RenderAccelState() {}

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

    /** Updates {@link #stateDedup} from a runtime {@code activeHooksMask}. */
    public static void syncFromHooksMask(long activeHooksMask) {
        if (activeHooksMask != lastSyncedMask) {
            lastSyncedMask = activeHooksMask;
            earlyHookCache = null;
        }
        stateDedup = FORCE || (activeHooksMask & HOOK_STATE_DEDUP) != 0L;
    }

    /** Clears cached early {@code .clot} hook-table scan results (both positive and negative). */
    public static void invalidateEarlyHookCache() {
        earlyHookCache = null;
    }

    /** Returns the cumulative number of {@code .clot} header scans performed by {@link #isEarlyHookRequested}. */
    public static long earlyClotScanCountForTest() {
        return EARLY_CLOT_SCAN_COUNT.get();
    }

    private static long effectiveMask(long rawMask) {
        if (PerfAccelConfig.disabledVesselHooksMask() == 0L) {
            return rawMask;
        }
        HostCoreRuntime rt = HostCoreAgent.Boot.activeRuntime();
        if (rt != null) {
            return rt.effectiveAccelHooksMask(rawMask);
        }
        return PerfAccelConfig.filterEarlyHooksMask(
            rawMask, System.getProperty("marrow.clot"), Mc264RenderAccelHooks.clotPaths());
    }

    /** Polls {@link MarrowBridge#activeHooksMask} once per frame and syncs on change. */
    public static void pollBridgeMask() {
        long mask = effectiveMask(MarrowBridge.activeHooksMask);
        if (mask != lastBridgeMask) {
            lastBridgeMask = mask;
            syncFromHooksMask(mask);
        }
    }

    /**
     * Returns {@code true} when device-creation-time features may enable because either
     * {@code -Dmarrow.accel.force=true} is set, {@link #stateDedup} is already active (and not
     * suppressed by Vessel config), the filtered {@link MarrowBridge#activeHooksMask} has bit 44,
     * or a mounted {@code .clot} mod table effectively declares {@link #HOOK_STATE_DEDUP}.
     */
    public static boolean isEarlyStateDedupRequested() {
        if (FORCE) {
            return true;
        }
        long disabled = PerfAccelConfig.disabledVesselHooksMask() & HOOK_STATE_DEDUP;
        if (stateDedup && disabled == 0L) {
            return true;
        }
        if ((effectiveMask(MarrowBridge.activeHooksMask) & HOOK_STATE_DEDUP) != 0L) {
            return true;
        }
        return isEarlyHookRequested(HOOK_STATE_DEDUP);
    }

    /**
     * Returns {@code true} when {@code -Dmarrow.accel.force=true} is set (for perf hook bits
     * {@code 40..44}), the filtered {@link MarrowBridge#activeHooksMask} contains {@code hookBit},
     * or any mounted {@code .clot} mod table effectively declares {@code hookBit} before native
     * init completes. Caches both negative and single-bit positive {@code .clot} scan outcomes per
     * mount generation, path strings, and disabled-Vessel mask, deduplicating identical paths.
     */
    public static boolean isEarlyHookRequested(long hookBit) {
        if (hookBit == 0L) {
            return false;
        }
        if (FORCE && (hookBit & PerfAccelConfig.PERF_HOOKS_MASK) != 0L) {
            return true;
        }
        if ((effectiveMask(MarrowBridge.activeHooksMask) & hookBit) != 0L) {
            return true;
        }
        String propA = System.getProperty("marrow.clot");
        String propB = Mc264RenderAccelHooks.clotPaths();
        if ((propA == null || propA.isBlank()) && (propB == null || propB.isBlank())) {
            return false;
        }
        long disabled = PerfAccelConfig.disabledVesselHooksMask();
        long gen = Mc264RenderAccelHooks.clotPathsGeneration();
        EarlyHookCache c = earlyHookCache;
        boolean sameKey = c != null && c.gen == gen && c.disabledMask == disabled
            && Objects.equals(c.propA, propA) && Objects.equals(c.propB, propB);
        if (sameKey && (c.checkedBits & hookBit) == hookBit) {
            return (c.foundBits & hookBit) != 0L;
        }
        boolean found = scanClotPropsDedup(propA, propB, hookBit, disabled);
        if (!found || Long.bitCount(hookBit) == 1) {
            long baseChecked = sameKey ? c.checkedBits : 0L;
            long baseFound = sameKey ? c.foundBits : 0L;
            long nextFound = found ? (baseFound | hookBit) : (baseFound & ~hookBit);
            earlyHookCache = new EarlyHookCache(gen, propA, propB, disabled, baseChecked | hookBit, nextFound);
        }
        return found;
    }

    private static boolean scanClotPropsDedup(String propA, String propB, long hookBit, long disabledVessel) {
        Set<Path> seen = new HashSet<>();
        if (scanClotProp(propA, hookBit, disabledVessel, seen)) {
            return true;
        }
        if (Objects.equals(propA, propB)) {
            return false;
        }
        return scanClotProp(propB, hookBit, disabledVessel, seen);
    }

    private static boolean scanClotProp(String prop, long hookBit, long disabledVessel, Set<Path> seen) {
        if (prop == null || prop.isBlank()) {
            return false;
        }
        String sep = File.pathSeparator;
        int len = prop.length();
        for (int i = 0, j; i <= len; i = j + sep.length()) {
            j = prop.indexOf(sep, i);
            if (j < 0) {
                j = len;
            }
            String seg = prop.substring(i, j).trim();
            if (seg.isEmpty()) {
                continue;
            }
            Path norm = Path.of(seg).toAbsolutePath().normalize();
            if (!seen.add(norm)) {
                continue;
            }
            EARLY_CLOT_SCAN_COUNT.incrementAndGet();
            if (PerfAccelConfig.clotDeclaresEffectiveHook(norm, hookBit, disabledVessel)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads only the {@code CLOTIMG1} header and {@code SECT_MOD_TABLE} (section 0) to check
     * whether any mod entry declares {@code hookBit}.
     */
    public static boolean clotDeclaresHook(Path path, long hookBit) {
        return PerfAccelConfig.clotDeclaresEffectiveHook(path, hookBit, 0L);
    }

    /** Registers a callback executed before printing shutdown stats (e.g. flushing VkPipelineCache). */
    public static void setPreStatsShutdownCallback(Runnable callback) {
        preStatsShutdownCallback = callback;
    }

    /**
     * Prints {@link #statsSummary()} directly to stdout (fd 1) at most once when {@link #STATS}
     * is enabled, bypassing Log4j's redirected {@code System.out} so it still prints after Log4j
     * stops during {@code System.exit}.
     */
    public static void printStatsOnce() {
        if (!STATS || !STATS_PRINTED.compareAndSet(false, true)) {
            return;
        }
        Runnable cb = preStatsShutdownCallback;
        if (cb != null) {
            try {
                cb.run();
            } catch (RuntimeException ignored) {
                // Best-effort flush during shutdown.
            }
        }
        byte[] line = ("[MarrowAccel] " + statsSummary() + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        try {
            // Do not close FileDescriptor.out; just write and flush.
            FileOutputStream rawOut = new FileOutputStream(FileDescriptor.out);
            rawOut.write(line);
            rawOut.flush();
        } catch (IOException e) {
            System.out.println("[MarrowAccel] " + statsSummary());
        }
    }

    /** Returns a compact single-line summary of acceleration counters and active device features. */
    public static String statsSummary() {
        return "active=" + stateDedup
            + " unifiedLayouts=" + unifiedLayoutsActive
            + " pipeCache=" + pipelineCacheActive
            + "(" + pipelineCacheLoadedBytes + "->" + pipelineCacheSavedBytes + "B)"
            + " barriers(skip=" + barriersSkipped + ",emit=" + barriersEmitted
            + ",copyReadSkip=" + copyReadBarriersSkipped + ")"
            + (STATS
                ? " barrierSites(end=" + barriersEmitEnd
                    + ",gfx=" + barriersEmitGfx
                    + ",bufW=" + barriersEmitBufWrite
                    + ",bufC=" + barriersEmitBufCopy
                    + ",clr=" + barriersEmitClear
                    + ",texW=" + barriersEmitTexWrite
                    + ",b2t=" + barriersEmitBufToTex
                    + ",t2b=" + barriersEmitTexToBuf
                    + ",t2t=" + barriersEmitTexToTex + ")"
                : "")
            + " fb(hit=" + fbCacheHits + ",miss=" + fbCacheMisses + ")"
            + " bv(hit=" + bvCacheHits + ",miss=" + bvCacheMisses + ")"
            + " map(hit=" + persistMapHits + ",miss=" + persistMapMisses + ")"
            + " emptyTransient=" + emptyTransientSkipped
            + " clearsSkip=" + clearsSkipped
            + " mainLS(clr=" + mainColorClearsSkipped + ",depth=" + mainDepthStoresSkipped + ")"
            + " sky(hit=" + skyCacheHits + ",miss=" + skyCacheMisses + ")"
            + " uboSkip=" + uboWritesSkipped
            + " lmSkip=" + lightmapSkipped
            + " cloudSkip=" + cloudRotatesSkipped
            + " fePipeSkip=" + fePipelineSkipped
            + " feUniSkip=" + feUniformSkipped
            + " descSkip=" + descUpdatesSkipped
            + " vkStateSkip=" + vkStateSkipped
            + " dbgSkip=" + debugCallsSkipped
            + " feRepush=" + feUniformRepushFast
            + " movBlk(hit=" + movingBlockHits + ",miss=" + movingBlockMisses + ")"
            + " particles(fast=" + particleQuadsFast + ",bulk=" + particleQuadsBulk + ")"
            + " cloudMeshFast=" + cloudMeshesFast
            + " dbgOvSkip=" + debugOverlaySkipped
            + " fencePoll(n=" + fastFencePolls + ",hit=" + fastFencePollHits + ")"
            + " sdlReuse=" + sdlEventReuses
            + " asyncPresent(n=" + asyncPresents + ",waits=" + asyncPresentWaits + ")"
            + " asyncDxgiPresent(n=" + asyncDxgiPresents + ",waits=" + asyncDxgiPresentWaits + ")";
    }
}
