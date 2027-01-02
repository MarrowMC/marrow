package com.marrow.mc264;

import com.marrow.hostcore.Mc264TerrainHooks;
import com.marrow.hostcore.PerfAccelConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.core.SectionPos;

/**
 * Slim-classpath unit tests for RD-64 streaming and occlusion scaling (#4204):
 * incremental {@code RotatingSectionStorage.repositionCenter}, async {@code ColdChunkStore}
 * handle/backpressure/generation invariants, and {@code vessel.bcfg} {@code forward_presend}
 * resolution (with safe {@code 1..2} lead clamp).
 */
public final class Rd64StreamingAccelTest {
    private static int checks;

    private Rd64StreamingAccelTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static final class FakeVal implements RotatingSectionStorage.Value {
        long node;

        FakeVal(long node) {
            this.node = node;
        }

        @Override
        public void setSectionNode(long n) {
            this.node = n;
        }

        @Override
        public long getSectionNode() {
            return this.node;
        }
    }

    private static final class FakeStorage implements Mc264TerrainHooks.RotatingStorageAccess {
        final int radius, minY, sizeY, sizeXZ;
        final FakeVal[] vals;
        SectionPos center = SectionPos.of(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE);
        int reads;

        FakeStorage(int radius, int minY, int maxY) {
            this.radius = radius;
            this.minY = minY;
            this.sizeY = maxY - minY + 1;
            this.sizeXZ = radius * 2 + 1;
            this.vals = new FakeVal[sizeXZ * sizeXZ * sizeY];
            for (int ix = 0; ix < sizeXZ; ix++) {
                for (int iy = 0; iy < sizeY; iy++) {
                    for (int iz = 0; iz < sizeXZ; iz++) {
                        int idx = (iz * sizeY + iy) * sizeXZ + ix;
                        vals[idx] = new FakeVal(SectionPos.asLong(ix, minY + iy, iz));
                    }
                }
            }
        }

        @Override
        public Object marrow$getValueAt(int index) {
            reads++;
            return vals[index];
        }

        @Override
        public void marrow$setCenterSectionPos(Object pos) {
            this.center = (SectionPos) pos;
        }

        boolean vanillaReposition(SectionPos next) {
            if (next.equals(center)) return false;
            int minX = next.x() - radius;
            int minZ = next.z() - radius;
            for (int ix = 0; ix < sizeXZ; ix++) {
                int sx = minX + Math.floorMod(ix - minX, sizeXZ);
                for (int iz = 0; iz < sizeXZ; iz++) {
                    int sz = minZ + Math.floorMod(iz - minZ, sizeXZ);
                    for (int iy = 0; iy < sizeY; iy++) {
                        int sy = minY + iy;
                        FakeVal v = vals[(iz * sizeY + iy) * sizeXZ + ix];
                        long target = SectionPos.asLong(sx, sy, sz);
                        if (v.getSectionNode() != target) {
                            v.setSectionNode(target);
                        }
                    }
                }
            }
            center = next;
            return true;
        }

        boolean fastReposition(SectionPos next) {
            reads = 0;
            int rc = ClientArrivalAccel.tryRepositionCenter(this, next, center, radius, minY, sizeY, sizeXZ);
            if (rc >= 0) return rc != 0;
            return vanillaReposition(next);
        }
    }

    private static void assertSame(FakeStorage a, FakeStorage b, String label) {
        check(a.center.equals(b.center), label + ": center matches");
        for (int i = 0; i < a.vals.length; i++) {
            if (a.vals[i].node != b.vals[i].node) {
                throw new AssertionError("FAIL: " + label + " mismatch at idx=" + i);
            }
        }
        checks++;
    }

    private static void testIncrementalRepositionCenter() {
        boolean prev = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            FakeStorage ref = new FakeStorage(4, -4, 3); // 9x9x8 = 648
            FakeStorage fast = new FakeStorage(4, -4, 3);

            // Bare Marrow (disabled) returns -1 (vanilla fallback).
            RenderpearlTerrainAccel.terrainRebuildEnabled = false;
            check(ClientArrivalAccel.tryRepositionCenter(
                fast, SectionPos.of(0, 0, 0), SectionPos.of(0, 0, 0), 4, -4, 8, 9) == -1,
                "bare Marrow returns -1");

            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            // Uninitialized sentinel falls back to vanilla (-1).
            check(ClientArrivalAccel.tryRepositionCenter(
                fast, SectionPos.of(10, 2, -10), fast.center, 4, -4, 8, 9) == -1,
                "MIN_VALUE sentinel returns -1");
            check(ref.vanillaReposition(SectionPos.of(10, 2, -10)), "ref init");
            check(fast.fastReposition(SectionPos.of(10, 2, -10)), "fast init");
            assertSame(ref, fast, "init");

            // Equal center -> 0, 0 reads.
            check(!fast.fastReposition(SectionPos.of(10, 2, -10)) && fast.reads == 0, "equal center -> false, 0 reads");

            // Vertical-only move -> true, 0 reads!
            check(ref.vanillaReposition(SectionPos.of(10, 5, -10)), "ref vertical");
            check(fast.fastReposition(SectionPos.of(10, 5, -10)) && fast.reads == 0, "vertical-only -> 0 reads");
            assertSame(ref, fast, "vertical");

            // +1 X step visits exactly 1 * sizeXZ * sizeY = 72 nodes (vs 648).
            check(ref.vanillaReposition(SectionPos.of(11, 5, -10)), "ref +X");
            check(fast.fastReposition(SectionPos.of(11, 5, -10)) && fast.reads == 9 * 8,
                "+1 X visits 72 nodes, got " + fast.reads);
            assertSame(ref, fast, "+X");

            // Diagonal (-1, +1) visits (9 + 8) * 8 = 136 nodes (corner visited once).
            check(ref.vanillaReposition(SectionPos.of(10, 5, -9)), "ref diag");
            check(fast.fastReposition(SectionPos.of(10, 5, -9)) && fast.reads == (9 + 8) * 8,
                "diag (-1,+1) visits 136 nodes, got " + fast.reads);
            assertSame(ref, fast, "diag");

            // Teleport (|dx| >= sizeXZ) returns -1 fallback.
            check(ClientArrivalAccel.tryRepositionCenter(
                fast, SectionPos.of(100, 0, -9), fast.center, 4, -4, 8, 9) == -1,
                "teleport falls back to vanilla");

            // Randomized walk across positive/negative boundaries matches vanilla bit-for-bit.
            Random rng = new Random(4204L);
            int cx = 10, cy = 5, cz = -9;
            for (int step = 0; step < 60; step++) {
                cx += rng.nextInt(19) - 9;
                cy += rng.nextInt(5) - 2;
                cz += rng.nextInt(19) - 9;
                SectionPos next = SectionPos.of(cx, cy, cz);
                boolean r1 = ref.vanillaReposition(next);
                boolean r2 = fast.fastReposition(next);
                check(r1 == r2, "step " + step + " return matches");
                assertSame(ref, fast, "step " + step);
            }
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prev;
        }
    }

    private static void testAsyncColdSpillHandleAndArena() throws Exception {
        // 1. Backpressure reservation bounds.
        check(!ColdChunkStore.tryReserveAsync(0), "reject 0 bytes");
        check(!ColdChunkStore.tryReserveAsync((int) ColdChunkStore.MAX_ASYNC_PENDING_BYTES + 1), "reject oversized");
        int baseChunks = ColdChunkStore.pendingAsyncChunksForTest();
        check(baseChunks == 0 && ColdChunkStore.pendingAsyncBytesForTest() == 0L, "starts empty");
        int half = (int) (ColdChunkStore.MAX_ASYNC_PENDING_BYTES / 2L);
        check(ColdChunkStore.tryReserveAsync(half), "reserve half 1");
        check(ColdChunkStore.tryReserveAsync(half), "reserve half 2");
        check(!ColdChunkStore.tryReserveAsync(1), "byte cap blocks +1");
        ColdChunkStore.releaseAsyncReservation(half);
        ColdChunkStore.releaseAsyncReservation(half);
        check(ColdChunkStore.pendingAsyncChunksForTest() == 0 && ColdChunkStore.pendingAsyncBytesForTest() == 0L,
            "released cleanly");

        // 2. MmapColdArena generation + streamGeneration gating and ColdSpillHandle transitions.
        Path tmp = Files.createTempDirectory("marrow-rd64-cold-");
        MmapColdArena arena = new MmapColdArena(2);
        try {
            arena.configure(tmp, null);
            long gen = arena.generation();
            long sgen = arena.streamGeneration(true);
            byte[] payload = "cold-chunk-payload-4204".getBytes(StandardCharsets.UTF_8);

            // Failed write (null slice) retains pendingBytes for zero data loss.
            ColdChunkStore.ColdSpillHandle h1 = new ColdChunkStore.ColdSpillHandle(
                null, null, payload, 123L, payload.length, (byte) 0, (byte) 1, 1L, 0L);
            check(!h1.installSlice(null) && h1.pendingBytes == payload, "null slice keeps pendingBytes");

            // Stale streamGeneration (after seal) and stale generation (after configure) are rejected.
            arena.seal(true);
            check(arena.writeChunk(payload, payload.length, true, gen, sgen) == null,
                "stale streamGen rejected after seal(true)");
            long sgen2 = arena.streamGeneration(true);
            check(sgen2 > sgen, "seal(true) bumps streamGen");

            // Valid write succeeds when disk-backed (skip slab assertion on tmpfs/ramfs).
            MmapColdArena.SlabSlice slice = arena.writeChunk(payload, payload.length, true, gen, sgen2);
            if (slice != null) {
                check(h1.installSlice(slice) && h1.pendingBytes == null && h1.slice == slice,
                    "installSlice promotes and drops pendingBytes");
                synchronized (h1) {
                    h1.releaseLocked();
                }
                check(h1.released && h1.slice == null && arena.liveBytes.sum() == 0L,
                    "releaseLocked frees slice");

                // Release-before-install immediately releases the late slice (no leak).
                MmapColdArena.SlabSlice late = arena.writeChunk(payload, payload.length, true, gen, sgen2);
                check(late != null, "second write succeeds");
                ColdChunkStore.ColdSpillHandle h2 = new ColdChunkStore.ColdSpillHandle(
                    null, null, payload, 123L, payload.length, (byte) 0, (byte) 1, 1L, 0L);
                synchronized (h2) {
                    h2.releaseLocked();
                }
                check(!h2.installSlice(late) && arena.liveBytes.sum() == 0L,
                    "late installSlice after release frees slice immediately");
            }

            arena.configure(tmp, null);
            check(arena.writeChunk(payload, payload.length, true, gen, sgen2) == null,
                "stale generation rejected after configure");
        } finally {
            arena.configure(null, null);
            try (var walk = Files.walk(tmp)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                });
            }
        }
    }

    private static void testForwardPresendVesselBcfg() throws Exception {
        String prevFp = System.getProperty("marrow.accel.net_sync.forward_presend");
        String prevLead = System.getProperty("marrow.accel.net_sync.forward_presend_lead");
        Path tmp = Files.createTempDirectory("marrow-rd64-bcfg-");
        try {
            System.clearProperty("marrow.accel.net_sync.forward_presend");
            System.clearProperty("marrow.accel.net_sync.forward_presend_lead");
            PerfAccelConfig.resetFromSystemProperties();
            check(!PerfAccelConfig.resolveNetSyncForwardPresend(), "default forward_presend is false");
            check(PerfAccelConfig.resolveNetSyncForwardPresendLead() == 2, "default lead is 2");

            Path cfgDir = tmp.resolve("config");
            Files.createDirectories(cfgDir);
            Files.writeString(cfgDir.resolve("vessel.bcfg"),
                "forward_presend = true\nforward_presend_lead = 9\n", StandardCharsets.UTF_8);
            check(PerfAccelConfig.loadVesselPremainConfig(tmp) == 2, "loads 2 forward_presend keys");
            check(PerfAccelConfig.resolveNetSyncForwardPresend(), "vessel.bcfg opts into forward_presend");
            check(PerfAccelConfig.resolveNetSyncForwardPresendLead() == 2, "lead clamped to 2 (ClientChunkCache rd+3)");

            Files.writeString(cfgDir.resolve("vessel.bcfg"),
                "forward_presend = true\nforward_presend_lead = 1\n", StandardCharsets.UTF_8);
            PerfAccelConfig.loadVesselPremainConfig(tmp);
            check(PerfAccelConfig.resolveNetSyncForwardPresendLead() == 1, "lead=1 accepted");

            // Explicit JVM -D overrides vessel.bcfg.
            System.setProperty("marrow.accel.net_sync.forward_presend", "false");
            check(!PerfAccelConfig.resolveNetSyncForwardPresend(), "-D=false overrides vessel.bcfg");
            System.clearProperty("marrow.accel.net_sync.forward_presend");

            // vanilla_parity disables vessel.bcfg forward_presend.
            Files.writeString(cfgDir.resolve("vessel.bcfg"),
                "profile = vanilla_parity\nforward_presend = true\nforward_presend_lead = 1\n", StandardCharsets.UTF_8);
            PerfAccelConfig.loadVesselPremainConfig(tmp);
            check(!PerfAccelConfig.resolveNetSyncForwardPresend(), "vanilla_parity disables forward_presend");
            check(PerfAccelConfig.resolveNetSyncForwardPresendLead() == 2, "vanilla_parity resets lead to default 2");
        } finally {
            if (prevFp != null) System.setProperty("marrow.accel.net_sync.forward_presend", prevFp);
            else System.clearProperty("marrow.accel.net_sync.forward_presend");
            if (prevLead != null) System.setProperty("marrow.accel.net_sync.forward_presend_lead", prevLead);
            else System.clearProperty("marrow.accel.net_sync.forward_presend_lead");
            PerfAccelConfig.resetFromSystemProperties();
            try (var walk = Files.walk(tmp)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                });
            }
        }
    }

    private static boolean hasSectionPosRuntime() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException", false,
                Rd64StreamingAccelTest.class.getClassLoader());
            SectionPos.of(0, 0, 0);
            return true;
        } catch (ClassNotFoundException | NoClassDefFoundError | ExceptionInInitializerError e) {
            System.out.println("[Rd64StreamingAccelTest] SKIP repositionCenter (compile-only MARROW_MC264_CP): " + e);
            return false;
        }
    }

    private static void testOcclusionInvalidateStep() {
        boolean prev = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            RenderpearlTerrainAccel.terrainRebuildEnabled = false;
            check(ClientArrivalAccel.occlusionInvalidateStepForDistance(16) == 8.0d, "bare RD16 -> 8.0");
            check(ClientArrivalAccel.occlusionInvalidateStepForDistance(32) == 8.0d, "bare RD32 -> 8.0");
            check(ClientArrivalAccel.occlusionInvalidateStepForDistance(64) == 8.0d, "bare RD64 -> 8.0");

            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            check(ClientArrivalAccel.occlusionInvalidateStep(null) == 8.0d, "null ViewArea -> 8.0");
            check(ClientArrivalAccel.occlusionInvalidateStepForDistance(0) == 8.0d, "RD0 -> 8.0");
            check(ClientArrivalAccel.occlusionInvalidateStepForDistance(16) == 8.0d, "RD16 -> 8.0");
            check(ClientArrivalAccel.occlusionInvalidateStepForDistance(32) == 8.0d, "RD32 -> 8.0");
            check(ClientArrivalAccel.occlusionInvalidateStepForDistance(33) == 16.0d, "RD33 -> 16.0");
            check(ClientArrivalAccel.occlusionInvalidateStepForDistance(64) == 16.0d, "RD64 -> 16.0");
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prev;
        }
    }

    public static void main(String[] args) throws Exception {
        boolean ranReposition = false;
        if (hasSectionPosRuntime()) {
            testIncrementalRepositionCenter();
            ranReposition = true;
        }
        testOcclusionInvalidateStep();
        testAsyncColdSpillHandleAndArena();
        testForwardPresendVesselBcfg();
        System.out.println("[Rd64StreamingAccelTest] PASS (" + checks + " checks, repositionCenter=" + ranReposition + ")");
    }
}