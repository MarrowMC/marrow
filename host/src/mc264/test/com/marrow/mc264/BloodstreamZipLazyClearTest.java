package com.marrow.mc264;

import com.marrow.mc264.bloodstream.BloodstreamProfiler;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipTargets.PendingClears;
import com.marrow.mc264.metal.MetalBackend;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.GpuDevice;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Pure-Java unit tests for {@link PendingClears} lazy {@code LoadOp.CLEAR} folding and
 * {@link MetalBackend#tryGenerateMipmaps} null/non-Metal fast-path handling.
 */
public final class BloodstreamZipLazyClearTest {
    private static int checks;

    private BloodstreamZipLazyClearTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testBeginConsumeAndDrop() {
        PendingClears pc = new PendingClears();
        int[] ctRead = new int[16];
        ctRead[0] = 0;
        ctRead[1] = 1;
        ctRead[5] = 1;
        int[] scRead = { 0, 1 };

        // Clear colortex0 (side 0), colortex1 (side 1), colortex5 (side 1); leave colortex2 (history) untouched.
        int ctMask = (1 << 0) | (1 << 1) | (1 << 5);
        pc.beginFrame(ctMask, ctRead, true, false, true, true, 0b11, scRead);

        check(pc.isColortex(0, 0) && !pc.isColortex(0, 1), "ct0 armed on read side 0 only");
        check(pc.isColortex(1, 1) && !pc.isColortex(1, 0), "ct1 armed on read side 1 only");
        check(!pc.isColortex(2, 0) && !pc.isColortex(2, 1), "ct2 history not armed");
        check(pc.isDepth(0) && pc.isDepth(1) && !pc.isDepth(2), "depth0/1 armed, depth2 skipped");
        check(pc.isShadow(0) && pc.isShadow(1), "shadow0/1 armed");
        check(pc.isShadowcolor(0, 0) && !pc.isShadowcolor(0, 1), "sc0 armed on side 0");
        check(pc.isShadowcolor(1, 1) && !pc.isShadowcolor(1, 0), "sc1 armed on side 1");

        // First attach folds LoadOp.CLEAR; second attach loads.
        check(pc.consumeColortex(0, 0), "ct0 first consume folds clear");
        check(!pc.consumeColortex(0, 0), "ct0 second consume is load");
        check(pc.consumeDepth(0) && !pc.consumeDepth(0), "depth0 consumed once");
        check(pc.consumeShadow(0) && !pc.consumeShadow(0), "shadow0 consumed once");
        check(pc.consumeShadowcolor(0, 0) && !pc.consumeShadowcolor(0, 0), "sc0 consumed once");

        // DontLoad drops pending clear without issuing a clear.
        pc.dropColortex(1, 1);
        check(!pc.isColortex(1, 1) && !pc.consumeColortex(1, 1), "ct1 dropped on DontLoad");
        pc.dropShadowcolor(1, 1);
        check(!pc.isShadowcolor(1, 1), "sc1 dropped on DontLoad");

        // Next frame with flipped readIdx resets stale side bits and disables shadow when absent.
        ctRead[5] = 0;
        pc.beginFrame(1 << 5, ctRead, false, true, false, true, 0b11, scRead);
        check(pc.isColortex(5, 0) && !pc.isColortex(5, 1), "ct5 old side cleared on beginFrame");
        check(pc.isDepth(0) && !pc.isDepth(1) && pc.isDepth(2), "depth0/2 armed, depth1 skipped");
        check(!pc.isShadow(0) && !pc.isShadow(1), "no shadow bits when hasShadow=false");
        check(!pc.isShadowcolor(0, 0) && !pc.isShadowcolor(1, 1), "no sc bits when hasShadow=false");
    }

    private static void testCopyPropagationAndDrop() {
        PendingClears pc = new PendingClears();
        int[] ctRead = new int[16];
        int[] scRead = { 0, 0 };
        pc.beginFrame(0b11, ctRead, true, true, true, true, 0b01, scRead);

        // Read-while-write copy while src is still pending clear: skip GPU copy, keep src pending, mark dst pending.
        check(!pc.onCopyColortexMip0(0, 0, 1), "copy skipped when ct0 src pending");
        check(pc.isColortex(0, 0), "ct0 src stays pending for LoadOp.CLEAR fold");
        check(pc.isColortex(0, 1), "ct0 dst marked pending for lazy sample flush");

        // After src is rendered, copying src -> dst must execute and drop dst's pending clear.
        check(pc.consumeColortex(0, 0), "ct0 src consumed on attach");
        check(pc.onCopyColortexMip0(0, 0, 1), "copy runs when ct0 src already written");
        check(!pc.isColortex(0, 1), "ct0 dst pending clear dropped after full copy");

        // Depth0 -> depth1/2 while depth0 still pending clear skips copy and arms dst.
        pc.dropDepth(1);
        check(!pc.onCopyDepth0To(1), "depth0->1 skipped when depth0 pending");
        check(pc.isDepth(0) && pc.isDepth(1), "depth0 kept and depth1 armed");
        check(pc.consumeDepth(0), "depth0 consumed");
        check(pc.onCopyDepth0To(1) && !pc.isDepth(1), "depth0->1 runs and drops depth1 pending");
        check(pc.onCopyDepth0To(2) && !pc.isDepth(2), "depth0->2 runs and drops depth2 pending");

        // Shadow0 -> shadow1 while shadow0 still pending clear skips copy; after render drops shadow1.
        pc.dropShadow(1);
        check(!pc.onCopyShadow0To1() && pc.isShadow(0) && pc.isShadow(1), "shadow0->1 skipped when pending");
        check(pc.consumeShadow(0), "shadow0 consumed");
        check(pc.onCopyShadow0To1() && !pc.isShadow(1), "shadow0->1 runs and drops shadow1 pending");
    }

    private static void testHazardRedirectionAndResets() {
        check(PendingClears.resolveSampledDepthMask(0b101, true) == 0b110, "depth0 redirected to depth1");
        check(PendingClears.resolveSampledDepthMask(0b101, false) == 0b101, "depth0 unchanged when detached");
        check(PendingClears.resolveSampledDepthMask(0b010, true) == 0b010, "depth1 stays depth1");

        check(PendingClears.resolveSampledShadowMask(0b01, true) == 0b10, "shadow0 redirected to shadow1");
        check(PendingClears.resolveSampledShadowMask(0b11, true) == 0b10, "shadow0|1 collapses to shadow1");
        check(PendingClears.resolveSampledShadowMask(0b01, false) == 0b01, "shadow0 unchanged when detached");

        int[] sampleSide = new int[16];
        int[] attSide = new int[16];
        sampleSide[3] = 1;
        attSide[3] = 1;
        check(PendingClears.resolveSampledColortexSide(3, sampleSide, 1 << 3, attSide) == 0,
            "ct3 flips away from attached side");
        check(PendingClears.resolveSampledColortexSide(3, sampleSide, 0, attSide) == 1,
            "ct3 keeps sample side when detached");
        attSide[3] = 0;
        check(PendingClears.resolveSampledColortexSide(3, sampleSide, 1 << 3, attSide) == 1,
            "ct3 keeps sample side when opposite side attached");

        int[] scRead = { 0, 1 };
        int[] scAtt = { 0, 0 };
        check(PendingClears.resolveSampledShadowcolorSide(0, scRead, 0b01, scAtt, true) == -1,
            "aliased attached sc0 returns -1 (dummy)");
        check(PendingClears.resolveSampledShadowcolorSide(0, scRead, 0b01, scAtt, false) == 1,
            "ping-pong attached sc0 flips to side 1");
        check(PendingClears.resolveSampledShadowcolorSide(1, scRead, 0b10, scAtt, false) == 1,
            "ping-pong sc1 reading opposite side stays 1");

        PendingClears pc = new PendingClears();
        pc.beginFrame(0xFFFF, new int[16], true, true, true, true, 0b11, new int[2]);
        pc.resetViewport();
        check(!pc.isColortex(0, 0) && !pc.isDepth(0) && pc.isShadow(0) && pc.isShadowcolor(0, 0),
            "resetViewport preserves shadow clears");
        pc.resetShadow();
        check(!pc.isShadow(0) && !pc.isShadowcolor(0, 0), "resetShadow clears shadow bits");

        pc.beginFrame(1, new int[16], true, true, true, true, 0b01, new int[2]);
        pc.resetAll();
        check(!pc.isColortex(0, 0) && !pc.isDepth(0) && !pc.isShadow(0) && !pc.isShadowcolor(0, 0),
            "resetAll clears everything");

        check(!MetalBackend.tryGenerateMipmaps(null), "tryGenerateMipmaps(null) returns false");
    }


    private static final class FakeQueryPool implements GpuQueryPool {
        final int size;
        final OptionalLong[] values;
        final boolean[] written;
        int writeCount;
        int maxIndexWritten = -1;
        int lastGetCount;
        int overwriteWhilePending;
        boolean closed;
        boolean throwOnRead;

        FakeQueryPool(int size) {
            this.size = size;
            this.values = new OptionalLong[size];
            this.written = new boolean[size];
            Arrays.fill(this.values, OptionalLong.empty());
        }

        void recordWrite(int index) {
            if (index < 0 || index >= size) {
                throw new AssertionError("query index out of bounds: " + index + " (size=" + size + ")");
            }
            if (written[index] && values[index].isEmpty()) {
                overwriteWhilePending++;
            }
            written[index] = true;
            values[index] = OptionalLong.empty();
            writeCount++;
            if (index > maxIndexWritten) {
                maxIndexWritten = index;
            }
        }

        void completeSlot(int slot, long... ticks) {
            int base = slot * BloodstreamProfiler.TS_COUNT;
            for (int i = 0; i < ticks.length; i++) {
                values[base + i] = OptionalLong.of(ticks[i]);
            }
        }

        @Override
        public int size() {
            return size;
        }

        @Override
        public OptionalLong getValue(int index) {
            return values[index];
        }

        @Override
        public OptionalLong[] getValues(int offset, int count) {
            if (throwOnRead) {
                throw new IllegalStateException("synthetic read failure");
            }
            lastGetCount = count;
            OptionalLong[] out = new OptionalLong[count];
            for (int i = 0; i < count; i++) {
                out[i] = values[offset + i];
            }
            return out;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static GpuDevice fakeDevice(float timestampPeriod, FakeQueryPool[] poolHolder, boolean returnNull, boolean throwOnCreate) {
        DeviceInfo info = new DeviceInfo(
            "fake", "fake", "0", true, "vulkan", timestampPeriod,
            null, null, Set.of(), null, null);
        return (GpuDevice) Proxy.newProxyInstance(
            GpuDevice.class.getClassLoader(),
            new Class<?>[] { GpuDevice.class },
            (proxy, method, args) -> {
                String name = method.getName();
                if ("getDeviceInfo".equals(name)) {
                    return info;
                }
                if ("createTimestampQueryPool".equals(name)) {
                    if (throwOnCreate) {
                        throw new UnsupportedOperationException("no timestamps");
                    }
                    if (returnNull) {
                        return null;
                    }
                    FakeQueryPool p = new FakeQueryPool((Integer) args[0]);
                    poolHolder[0] = p;
                    return p;
                }
                throw new UnsupportedOperationException("unexpected GpuDevice call: " + name);
            });
    }

    private static CommandEncoder fakeEncoder(FakeQueryPool[] poolHolder, boolean[] throwOnWrite) {
        return (CommandEncoder) Proxy.newProxyInstance(
            CommandEncoder.class.getClassLoader(),
            new Class<?>[] { CommandEncoder.class },
            (proxy, method, args) -> {
                if ("writeTimestamp".equals(method.getName())) {
                    if (throwOnWrite != null && throwOnWrite[0]) {
                        throw new IllegalStateException("synthetic write failure");
                    }
                    poolHolder[0].recordWrite((Integer) args[1]);
                    return null;
                }
                throw new UnsupportedOperationException("unexpected CommandEncoder call: " + method.getName());
            });
    }

    private static void markAllZipStages(BloodstreamProfiler prof, CommandEncoder enc, int activeMask) {
        for (int s = 0; s < BloodstreamProfiler.ZIP_STAGE_COUNT; s++) {
            prof.onStageEnd(enc, s, (activeMask & (1 << s)) != 0);
        }
    }

    private static void testProfilerDefaultOffPreservesGpuStats() {
        check(BloodstreamProfiler.ZIP_TS_COUNT <= BloodstreamProfiler.TS_COUNT,
            "ZIP_TS_COUNT fits inside existing TS_COUNT");
        check("marrow.bloodstream.gpu_profile".equals(BloodstreamProfiler.PROP_GPU_PROFILE),
            "PROP_GPU_PROFILE avoids bloodstream.profile and bloodstream.zip_profile collision");

        long[] now = { 1_000_000_000L };
        List<String> logs = new ArrayList<>();
        Map<String, String> cfg = new HashMap<>();
        FakeQueryPool[] pool = new FakeQueryPool[1];
        GpuDevice dev = fakeDevice(1.0f, pool, false, false);
        CommandEncoder enc = fakeEncoder(pool, null);

        try (BloodstreamProfiler prof = new BloodstreamProfiler(false, () -> now[0], logs::add, cfg::put)) {
            check(!prof.isZipProfileEnabled(), "default off");
            prof.beginZipFrame(dev, enc);
            markAllZipStages(prof, enc, 0xFF); // ignored when off
            prof.endZipFrame(enc, null, 12, 14, 18, 3, 1, 2, true);
            check(pool[0].writeCount == 2, "profiling-off writes exactly 2 timestamps, got " + pool[0].writeCount);
            check(!cfg.containsKey(BloodstreamProfiler.CFG_ZIP_GPU_STATS), "zip_gpu_stats not published when off");

            pool[0].completeSlot(0, 1_000_000L, 3_500_000L); // 2500 us
            now[0] += 3_000_000_000L; // > 2 s and > sample/publish interval
            prof.beginZipFrame(dev, enc);
            prof.endZipFrame(enc, null, 12, 14, 18, 3, 1, 2, false);

            String gs = cfg.get(BloodstreamProfiler.CFG_GPU_STATS);
            check(gs != null, "gpu_stats published");
            String[] fields = gs.split(",", -1);
            check(fields.length == 17, "gpu_stats has 17 fields, got " + fields.length);
            check("2500".equals(fields[0]), "gpu_stats total_us=2500, got " + fields[0]);
            for (int i = 1; i < 12; i++) {
                check("-1".equals(fields[i]), "gpu_stats field " + i + " is -1 in ZIP mode, got " + fields[i]);
            }
            check("12".equals(fields[12]) && "14".equals(fields[13]) && "0".equals(fields[14]),
                "gpu_stats shadow counters preserved: " + gs);
            check(!cfg.containsKey(BloodstreamProfiler.CFG_ZIP_GPU_STATS), "zip_gpu_stats still absent when off");
            check(logs.isEmpty(), "no periodic log when off");
        }
        check(pool[0].closed, "close() closes query pool");
    }

    private static void testProfilerZipStageMathInactiveZeroAndCounters() {
        long[] now = { 1_000_000_000L };
        List<String> logs = new ArrayList<>();
        Map<String, String> cfg = new HashMap<>();
        FakeQueryPool[] pool = new FakeQueryPool[1];
        // 2.0 ns/tick -> 500 ticks = 1 us.
        GpuDevice dev = fakeDevice(2.0f, pool, false, false);
        CommandEncoder enc = fakeEncoder(pool, null);

        // Skip begin (0) and prepare (2); run shadow (1), gbuffers (3), deferred (4, 0 us!),
        // translucent (5), composite (6), final (7).
        int mask = (1 << BloodstreamProfiler.ZIP_STAGE_SHADOW)
            | (1 << BloodstreamProfiler.ZIP_STAGE_GBUFFERS)
            | (1 << BloodstreamProfiler.ZIP_STAGE_DEFERRED)
            | (1 << BloodstreamProfiler.ZIP_STAGE_TRANSLUCENT)
            | (1 << BloodstreamProfiler.ZIP_STAGE_COMPOSITE)
            | (1 << BloodstreamProfiler.ZIP_STAGE_FINAL);

        try (BloodstreamProfiler prof = new BloodstreamProfiler(true, () -> now[0], logs::add, cfg::put)) {
            prof.beginZipFrame(dev, enc);
            markAllZipStages(prof, enc, mask);
            prof.endZipFrame(enc, null, 20, 25, 18, 3, 1, 2, true);
            check(pool[0].writeCount == BloodstreamProfiler.ZIP_TS_COUNT,
                "staged ZIP writes 10 timestamps, got " + pool[0].writeCount);
            // Before slot 0 drains, active stages are -1 (unavailable), skipped stages are -2 (inactive).
            String before = cfg.get(BloodstreamProfiler.CFG_ZIP_GPU_STATS);
            check(before.equals(
                "v1,total=-1,begin=-2,shadow=-1,prepare=-2,gbuffers=-1,deferred=-1,translucent=-1,composite=-1,final=-1,"
                    + "passes=18,depth_copies=3,color_blits=1,mip_rebuilds=2,frame=1"),
                "pre-drain zip_gpu_stats mismatch: " + before);
            check(logs.isEmpty(), "no log emitted on first frame");

            // Complete slot 0 (ticks in 2 ns units; 500 ticks = 1 us):
            // 0->1 (begin, inactive): 50 us (ignored because inactive)
            // 1->2 (shadow): 1234 us -> 1.23ms
            // 2->3 (prepare, inactive): 0 us
            // 3->4 (gbuffers): 905 us -> 0.91ms (rounds half up)
            // 4->5 (deferred, active): 0 us -> 0.00ms (distinct from inactive!)
            // 5->6 (translucent): 300 us -> 0.30ms
            // 6->7 (composite): 800 us -> 0.80ms
            // 7->8 (final): 200 us -> 0.20ms
            // 8->9 (end): 11 us -> total = 3500 us -> 3.50ms
            long u = 500L;
            pool[0].completeSlot(0,
                0L,
                50 * u,
                1284 * u,
                1284 * u,
                2189 * u,
                2189 * u,
                2489 * u,
                3289 * u,
                3489 * u,
                3500 * u);

            // Frame 2 has DIFFERENT counters (99, 9, 9, 9); published stats must carry slot 0's counters (18, 3, 1, 2).
            now[0] += 1_000_000_000L; // +1 s (< 2 s log interval)
            prof.beginZipFrame(dev, enc);
            markAllZipStages(prof, enc, 0xFF);
            prof.endZipFrame(enc, null, 21, 26, 99, 9, 9, 9, false);

            String after = cfg.get(BloodstreamProfiler.CFG_ZIP_GPU_STATS);
            check(after.equals(
                "v1,total=3500,begin=-2,shadow=1234,prepare=-2,gbuffers=905,deferred=0,translucent=300,composite=800,final=200,"
                    + "passes=18,depth_copies=3,color_blits=1,mip_rebuilds=2,frame=2"),
                "drained zip_gpu_stats mismatch: " + after);
            String gs = cfg.get(BloodstreamProfiler.CFG_GPU_STATS);
            String[] fields = gs.split(",", -1);
            check(fields.length == 17 && "3500".equals(fields[0]) && "-1".equals(fields[1]),
                "gpu_stats stays 17-field backwards-compatible when profiling on: " + gs);
            check(logs.isEmpty(), "log throttled before 2 s");

            // Advance to +2 s from frame 1 (without completing slot 1 yet) -> emits log for slot 0.
            now[0] += 1_000_000_000L;
            prof.beginZipFrame(dev, enc);
            markAllZipStages(prof, enc, 0xFF);
            prof.endZipFrame(enc, null, 21, 26, 99, 9, 9, 9, false);
            check(logs.size() == 1, "expected 1 log line at 2 s, got " + logs.size());
            String expectedLog = "[bloodstream-zip] gpu total=3.50ms (p50=3.50ms p95=3.50ms n=1) "
                + "begin=inactive shadow=1.23ms prepare=inactive gbuffers=0.91ms deferred=0.00ms "
                + "translucent=0.30ms composite=0.80ms final=0.20ms | "
                + "passes=18 depthCopies=3 colorBlits=1 mipRebuilds=2";
            check(expectedLog.equals(logs.get(0)), "log line mismatch:\n  got:  " + logs.get(0) + "\n  want: " + expectedLog);
        }
    }

    private static void testProfilerUnavailableBackends() {
        float[] badPeriods = { 0.0f, -1.0f, Float.NaN, Float.POSITIVE_INFINITY };
        for (float p : badPeriods) {
            long[] now = { 1_000_000_000L };
            List<String> logs = new ArrayList<>();
            Map<String, String> cfg = new HashMap<>();
            FakeQueryPool[] pool = new FakeQueryPool[1];
            GpuDevice dev = fakeDevice(p, pool, false, false);
            CommandEncoder enc = fakeEncoder(pool, null);
            try (BloodstreamProfiler prof = new BloodstreamProfiler(true, () -> now[0], logs::add, cfg::put)) {
                int mask = (1 << BloodstreamProfiler.ZIP_STAGE_GBUFFERS) | (1 << BloodstreamProfiler.ZIP_STAGE_FINAL);
                prof.beginZipFrame(dev, enc);
                markAllZipStages(prof, enc, mask);
                prof.endZipFrame(enc, null, 0, 0, 5, 1, 2, 0, true);
                check(!prof.isSupported() && pool[0] == null, "unsupported for period=" + p);
                now[0] += BloodstreamProfiler.LOG_INTERVAL_NS;
                prof.beginZipFrame(dev, enc);
                markAllZipStages(prof, enc, mask);
                prof.endZipFrame(enc, null, 0, 0, 5, 1, 2, 0, false);
                check(logs.size() == 1, "logs unavailable summary for period=" + p);
                String line = logs.get(0);
                check(line.contains("total=unavailable") && line.contains("begin=inactive")
                        && line.contains("gbuffers=unavailable") && line.contains("final=unavailable")
                        && line.contains("passes=5 depthCopies=1 colorBlits=2 mipRebuilds=0")
                        && !line.contains("p50="),
                    "unexpected unavailable log: " + line);
            }
        }

        // Null pool and throwing createTimestampQueryPool.
        for (boolean throwCreate : new boolean[] { false, true }) {
            FakeQueryPool[] pool = new FakeQueryPool[1];
            GpuDevice dev = fakeDevice(1.0f, pool, !throwCreate, throwCreate);
            CommandEncoder enc = fakeEncoder(pool, null);
            Map<String, String> cfg = new HashMap<>();
            try (BloodstreamProfiler prof = new BloodstreamProfiler(true, () -> 1_000_000_000L, null, cfg::put)) {
                prof.beginZipFrame(dev, enc);
                markAllZipStages(prof, enc, 1 << BloodstreamProfiler.ZIP_STAGE_FINAL);
                prof.endZipFrame(enc, null, 0, 0, 1, 0, 0, 0, true);
                check(!prof.isSupported(), "unsupported when null/throw pool");
                check(cfg.get(BloodstreamProfiler.CFG_ZIP_GPU_STATS).contains("total=-1,begin=-2,")
                        && cfg.get(BloodstreamProfiler.CFG_ZIP_GPU_STATS).contains(",final=-1,"),
                    "null/throw pool reports -1 active and -2 inactive");
            }
        }

        // Mid-frame writeTimestamp failure disables timestamps cleanly without throwing.
        FakeQueryPool[] pool = new FakeQueryPool[1];
        boolean[] throwWrite = { false };
        GpuDevice dev = fakeDevice(1.0f, pool, false, false);
        CommandEncoder enc = fakeEncoder(pool, throwWrite);
        Map<String, String> cfg = new HashMap<>();
        try (BloodstreamProfiler prof = new BloodstreamProfiler(true, () -> 1_000_000_000L, null, cfg::put)) {
            prof.beginZipFrame(dev, enc);
            throwWrite[0] = true;
            markAllZipStages(prof, enc, 1 << BloodstreamProfiler.ZIP_STAGE_SHADOW);
            prof.endZipFrame(enc, null, 0, 0, 2, 1, 0, 0, true);
            check(!prof.isSupported(), "disabled after writeTimestamp error");
            check(cfg.get(BloodstreamProfiler.CFG_ZIP_GPU_STATS).contains("total=-1,begin=-2,shadow=-1,"),
                "reports unavailable after writeTimestamp error");
        }
    }

    private static void testProfilerRingWrapInFlightAbortAndModeSwitch() {
        long[] now = { 1_000_000_000L };
        Map<String, String> cfg = new HashMap<>();
        FakeQueryPool[] pool = new FakeQueryPool[1];
        GpuDevice dev = fakeDevice(1.0f, pool, false, false);
        CommandEncoder enc = fakeEncoder(pool, null);

        try (BloodstreamProfiler prof = new BloodstreamProfiler(true, () -> now[0], null, cfg::put)) {
            // Fill all 4 ring slots without completing any on the GPU.
            for (int i = 0; i < BloodstreamProfiler.RING_SIZE; i++) {
                prof.beginZipFrame(dev, enc);
                markAllZipStages(prof, enc, 0xFF);
                prof.endZipFrame(enc, null, 0, 0, 10 + i, 0, 0, 0, false);
                now[0] += BloodstreamProfiler.SAMPLE_INTERVAL_NS;
            }
            int writesAfter4 = pool[0].writeCount;
            check(writesAfter4 == 4 * BloodstreamProfiler.ZIP_TS_COUNT, "4 slots filled: " + writesAfter4);

            // 5th frame must NOT overwrite in-flight slot 0.
            prof.beginZipFrame(dev, enc);
            markAllZipStages(prof, enc, 0xFF);
            prof.endZipFrame(enc, null, 0, 0, 99, 0, 0, 0, false);
            check(pool[0].writeCount == writesAfter4, "in-flight slot 0 not overwritten");
            check(pool[0].overwriteWhilePending == 0, "zero pending overwrites");

            // Complete slot 0 (1000 us total) -> next sample drains slot 0 and reuses slot 0.
            pool[0].completeSlot(0, 0L, 100_000L, 200_000L, 300_000L, 400_000L, 500_000L, 600_000L, 700_000L, 800_000L, 1_000_000L);
            now[0] += BloodstreamProfiler.PUBLISH_INTERVAL_NS;
            prof.beginZipFrame(dev, enc);
            // Simulate an aborted frame after writing TS_START (0) + 2 stages (1, 2) = 3 queries.
            prof.onStageEnd(enc, 0, true);
            prof.onStageEnd(enc, 1, true);
            prof.abortZipFrame();
            check(pool[0].writeCount == writesAfter4 + 3, "aborted frame wrote 3 queries into reused slot 0");
            check(pool[0].overwriteWhilePending == 0, "still zero pending overwrites");
            check(prof.formatZipStats().startsWith("v1,total=1000,"), "slot 0 drained before abort: " + prof.formatZipStats());

            // Complete ONLY the 3 written queries of aborted slot 0 (plus slots 1..3), then switch to built-in mode.
            // Stale ZIP slots 1..3 must be drained and discarded (never leak into built-in lastUs!).
            pool[0].completeSlot(0, 0L, 10_000L, 20_000L);
            for (int s = 1; s < 4; s++) {
                pool[0].completeSlot(s, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 9_000_000L);
            }
            now[0] += BloodstreamProfiler.PUBLISH_INTERVAL_NS;
            prof.beginFrame(dev, enc);
            for (int ts = 1; ts < BloodstreamProfiler.TS_END; ts++) {
                prof.mark(enc, ts);
            }
            prof.endFrame(enc, null, 4, 5, 6);
            String gsAfterSwitch = cfg.get(BloodstreamProfiler.CFG_GPU_STATS);
            check(gsAfterSwitch.startsWith("-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,4,5,6,"),
                "stale ZIP slots discarded on switch to built-in: " + gsAfterSwitch);

            // Complete the built-in slot (slot 1, 13 timestamps, 100 us per step -> 1200 us total).
            long[] builtinTicks = new long[BloodstreamProfiler.TS_COUNT];
            for (int i = 0; i < builtinTicks.length; i++) {
                builtinTicks[i] = i * 100_000L;
            }
            pool[0].completeSlot(1, builtinTicks);
            now[0] += BloodstreamProfiler.PUBLISH_INTERVAL_NS;
            prof.beginFrame(dev, enc);
            for (int ts = 1; ts < BloodstreamProfiler.TS_END; ts++) {
                prof.mark(enc, ts);
            }
            prof.endFrame(enc, null, 4, 5, 6);
            String gsBuiltin = cfg.get(BloodstreamProfiler.CFG_GPU_STATS);
            check(gsBuiltin.startsWith("1200,100,100,100,100,100,100,100,100,100,100,100,4,5,6,"),
                "built-in 13-timestamp readout intact: " + gsBuiltin);

            // Switch back to ZIP while built-in slot 2 is in flight -> slot 2 is drained & discarded.
            pool[0].completeSlot(2, builtinTicks);
            now[0] += BloodstreamProfiler.PUBLISH_INTERVAL_NS;
            prof.beginZipFrame(dev, enc);
            markAllZipStages(prof, enc, 1 << BloodstreamProfiler.ZIP_STAGE_FINAL);
            prof.endZipFrame(enc, null, 0, 0, 1, 0, 0, 0, true);
            check(cfg.get(BloodstreamProfiler.CFG_GPU_STATS).startsWith("-1,-1,"),
                "stale built-in slot discarded on switch back to ZIP");
            check(cfg.get(BloodstreamProfiler.CFG_ZIP_GPU_STATS).startsWith("v1,total=-1,begin=-2,"),
                "ZIP readout cleared on switch back");
            check(pool[0].maxIndexWritten < BloodstreamProfiler.RING_SIZE * BloodstreamProfiler.TS_COUNT,
                "all query indices within pool bounds");
            check(pool[0].overwriteWhilePending == 0, "no overwrite across mode switches");
        }
    }

    private static void testProfilerRollingPercentiles() {
        long[] now = { 1_000_000_000L };
        List<String> logs = new ArrayList<>();
        FakeQueryPool[] pool = new FakeQueryPool[1];
        GpuDevice dev = fakeDevice(1.0f, pool, false, false);
        CommandEncoder enc = fakeEncoder(pool, null);

        try (BloodstreamProfiler prof = new BloodstreamProfiler(true, () -> now[0], logs::add, null)) {
            // Feed 20 samples: 1000, 2000, ..., 20000 us (1..20 ms).
            for (int i = 0; i < 20; i++) {
                int slot = i & 3;
                prof.beginZipFrame(dev, enc);
                markAllZipStages(prof, enc, 1 << BloodstreamProfiler.ZIP_STAGE_FINAL);
                prof.endZipFrame(enc, null, 0, 0, 1, 0, 0, 0, false);
                long totalNs = (i + 1L) * 1_000_000L;
                pool[0].completeSlot(slot, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, totalNs, totalNs);
                now[0] += BloodstreamProfiler.SAMPLE_INTERVAL_NS;
            }
            // Drain the 20th sample and trigger the 2 s log (20 * 50 ms = 1 s, add 1 s more).
            now[0] += 1_000_000_000L;
            prof.beginZipFrame(dev, enc);
            markAllZipStages(prof, enc, 1 << BloodstreamProfiler.ZIP_STAGE_FINAL);
            prof.endZipFrame(enc, null, 0, 0, 1, 0, 0, 0, false);
            check(logs.size() == 1, "expected 1 percentile log, got " + logs.size());
            // Nearest-rank for n=20: p50 -> index 9 (10.00ms), p95 -> index 18 (19.00ms).
            check(logs.get(0).contains("total=20.00ms (p50=10.00ms p95=19.00ms n=20)"),
                "percentile mismatch: " + logs.get(0));
        }
    }

    public static void main(String[] args) {
        testBeginConsumeAndDrop();
        testCopyPropagationAndDrop();
        testHazardRedirectionAndResets();
        testProfilerDefaultOffPreservesGpuStats();
        testProfilerZipStageMathInactiveZeroAndCounters();
        testProfilerUnavailableBackends();
        testProfilerRingWrapInFlightAbortAndModeSwitch();
        testProfilerRollingPercentiles();
        System.out.println("[BloodstreamZipLazyClearTest] PASS (" + checks + " checks)");
    }
}
