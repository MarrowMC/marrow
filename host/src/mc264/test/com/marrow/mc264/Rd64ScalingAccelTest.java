package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.InvokeInstruction;

/**
 * Slim-classpath unit tests for RD-64 CPU scaling invariants (#4200):
 * lazy {@code dirtyVisIndex} construction, {@code 4x4}-chunk macro-column frustum classification,
 * snapshot-skipping on unchanged {@code visibleSectionsEpoch}, and {@code Mc264ServerState}
 * empty-chunk skip + 1 Hz block-entity count refresh gating.
 */
public final class Rd64ScalingAccelTest {
    private static int checks;

    private Rd64ScalingAccelTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testLazyDirtyVisIndexPolicy() {
        // 1. Moving (visibleSectionsEpoch changing every frame) never builds dirtyVisIndex.
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(5, 0, true, false, false, 60_000)
            == RenderpearlTerrainAccel.DIRTY_MODE_FULL, "vis changed -> FULL without index build");
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(0, 0, true, false, false, 60_000)
            == RenderpearlTerrainAccel.DIRTY_MODE_FULL, "vis changed with 0 drained -> FULL");
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(5, 0, false, true, false, 60_000)
            == RenderpearlTerrainAccel.DIRTY_MODE_FULL, "tracker changed -> FULL");
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(-1, 0, true, true, true, 60_000)
            == RenderpearlTerrainAccel.DIRTY_MODE_FULL, "queue overflow -> FULL");
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(3, 1, true, true, true, 60_000)
            == RenderpearlTerrainAccel.DIRTY_MODE_FULL, "deferred pending -> FULL");

        // 2. Stable vis with 0 drained skips without building dirtyVisIndex.
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(0, 0, true, true, false, 60_000)
            == RenderpearlTerrainAccel.DIRTY_MODE_SKIP, "stable vis + 0 drained -> SKIP (no build)");

        // 3. First stable-vis non-empty batch lazily builds the index once; subsequent batches reuse it.
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(4, 0, true, true, false, 60_000)
            == RenderpearlTerrainAccel.DIRTY_MODE_BUILD_AND_INCREMENTAL, "first stable dirty batch -> BUILD");
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(4, 0, true, true, true, 60_000)
            == RenderpearlTerrainAccel.DIRTY_MODE_INCREMENTAL, "subsequent stable dirty batch -> INCREMENTAL");

        // 4. Above MAX_DIRTY_VIS_INDEX (131,072) stays on FULL without building a huge map.
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(4, 0, true, true, false, 131_072)
            == RenderpearlTerrainAccel.DIRTY_MODE_BUILD_AND_INCREMENTAL, "at MAX_DIRTY_VIS_INDEX -> BUILD");
        check(RenderpearlTerrainAccel.chooseDirtyExtractMode(4, 0, true, true, false, 131_073)
            == RenderpearlTerrainAccel.DIRTY_MODE_FULL, "above MAX_DIRTY_VIS_INDEX -> FULL");
    }

    private static void testMacroColumnFrustumAndSnapshotSkip() {
        // Axis-aligned frustum box: x in [-100, 100], y in [-200, 200], z in [0, 500].
        // Plane convention: a*x + b*y + c*z + d >= 0 is inside.
        float[] planes = new float[] {
            1f, 0f, 0f, 100f,   // x >= -100
            -1f, 0f, 0f, 100f,  // x <= 100
            0f, 1f, 0f, 200f,   // y >= -200
            0f, -1f, 0f, 200f,  // y <= 200
            0f, 0f, 1f, 0f,     // z >= 0 (near, off=16)
            0f, 0f, -1f, 500f,  // z <= 500 (far, off=20)
        };

        RenderpearlTerrainAccel.DrawState st = new RenderpearlTerrainAccel.DrawState();
        System.arraycopy(planes, 0, st.frustumPlanes, 0, planes.length);
        st.curCamX = 0.0;
        st.curCamY = 64.0;
        st.curCamZ = 0.0;
        st.curPadFrustum = false;
        st.curMinCullSlack = Double.POSITIVE_INFINITY;
        st.curNearFarCulled = false;
        st.beginMacroColPass(-64, 256); // relY in [-130, 194], strictly inside [-200, 200]

        // Strictly inside macro-column: x in [0, 64] (padded [-2, 66]), z in [64, 128] (padded [62, 130]).
        int sIn = RenderpearlTerrainAccel.classifyMacroColumn(st, 16, 80);
        check(sIn == RenderpearlTerrainAccel.MACRO_COL_INSIDE, "strictly inside macro-column -> INSIDE");
        // Different section in same 4x4 macro-column hits cached entry.
        check(RenderpearlTerrainAccel.classifyMacroColumn(st, 48, 112)
            == RenderpearlTerrainAccel.MACRO_COL_INSIDE, "same macro-column cache hit -> INSIDE");
        check(Double.isInfinite(st.curMinCullSlack) && !st.curNearFarCulled, "INSIDE leaves slack/nearFar untouched");

        // Straddling x = 100: macro-column x in [64, 128] (padded [62, 130]), z in [64, 128].
        int sPart = RenderpearlTerrainAccel.classifyMacroColumn(st, 64, 64);
        check(sPart == RenderpearlTerrainAccel.MACRO_COL_PARTIAL, "straddling macro-column -> PARTIAL");

        // Negative-coord macro-column straddling x = -100: ox = -80 -> mx = -128 (padded [-130, -62]).
        check(RenderpearlTerrainAccel.classifyMacroColumn(st, -80, 64)
            == RenderpearlTerrainAccel.MACRO_COL_PARTIAL, "negative straddling macro-column -> PARTIAL");

        // Strictly outside side plane x >= -100: ox = -208 -> mx = -256 (padded [-258, -190]), slack = 90.
        int sOutSide = RenderpearlTerrainAccel.classifyMacroColumn(st, -208, 64);
        check(sOutSide == RenderpearlTerrainAccel.MACRO_COL_OUTSIDE, "outside side plane -> OUTSIDE");
        check(Math.abs(st.curMinCullSlack - 90.0) < 1e-4, "conservative side slack == 90, got " + st.curMinCullSlack);
        check(!st.curNearFarCulled, "side-plane cull does not set curNearFarCulled");

        // Strictly outside far plane z <= 500: oz = 512 -> mz = 512 (padded [510, 578]), slack = 10.
        int sOutFar = RenderpearlTerrainAccel.classifyMacroColumn(st, 0, 512);
        check(sOutFar == RenderpearlTerrainAccel.MACRO_COL_OUTSIDE, "outside far plane -> OUTSIDE");
        check(Math.abs(st.curMinCullSlack - 10.0) < 1e-4, "conservative far slack == 10, got " + st.curMinCullSlack);
        check(st.curNearFarCulled, "far-plane cull sets curNearFarCulled");

        // Padded rotation frustum (limit=16) ignores near/far planes in a new pass (stamp advances).
        st.curPadFrustum = true;
        st.curMinCullSlack = Double.POSITIVE_INFINITY;
        st.curNearFarCulled = false;
        st.beginMacroColPass(-64, 256);
        check(RenderpearlTerrainAccel.classifyMacroColumn(st, 0, 512)
            == RenderpearlTerrainAccel.MACRO_COL_INSIDE, "new pass + padded frustum ignores far plane");

        // Stamp wrap clears stale entries cleanly.
        st.macroColStamp = RenderpearlTerrainAccel.MACRO_COL_MAX_STAMP;
        st.beginMacroColPass(-64, 256);
        check(st.macroColStamp == 1, "macroColStamp wraps cleanly to 1");

        // Snapshot skip when (epoch, ref, size) are unchanged.
        Object listA = new Object();
        Object listB = new Object();
        Object[] elems = new Object[] { "s0", "s1", "s2" };
        check(st.snapshotVisibleSectionsIfChanged(listA, elems, 3, 10L), "first snapshot copies");
        check(!st.snapshotVisibleSectionsIfChanged(listA, elems, 3, 10L), "same (ref, size, epoch) skips copy");
        check(st.snapshotVisibleSectionsIfChanged(listA, elems, 3, 11L), "new epoch copies");
        check(st.snapshotVisibleSectionsIfChanged(listB, elems, 3, 11L), "new list ref copies");
        check(st.snapshotVisibleSectionsIfChanged(listB, elems, 2, 11L), "new size copies");
        st.invalidateCache();
        check(st.cachedVisSnapEpoch == -1L && st.cachedVisSnapRef == null && st.cachedVisSize == 0,
            "invalidateCache clears snapshot metadata");
        check(st.snapshotVisibleSectionsIfChanged(listB, elems, 2, 11L), "post-invalidate copies again");
    }

    private static void testServerStateBlockEntityScaling() {
        Mc264ServerState.reset();
        try {
            // 1. Empty/non-positive chunks must NOT be inserted into SEEN_BE_CHUNKS.
            LongOpenHashSet seen = new LongOpenHashSet();
            long total = 0L;
            for (long k = 0; k < 1000; k++) {
                total = Mc264ServerState.accumulateChunkBlockEntities(total, seen, k, 0);
            }
            total = Mc264ServerState.accumulateChunkBlockEntities(total, seen, 9999L, -3);
            check(total == 0L && seen.isEmpty(), "empty chunks do not populate seen set");

            // Non-empty chunks still deduplicate and saturate.
            total = Mc264ServerState.accumulateChunkBlockEntities(total, seen, 42L, 2);
            total = Mc264ServerState.accumulateChunkBlockEntities(total, seen, 42L, 2);
            total = Mc264ServerState.accumulateChunkBlockEntities(total, seen, 43L, 5);
            check(total == 7L && seen.size() == 2, "non-empty chunks dedup cleanly");
            check(Mc264ServerState.accumulateChunkBlockEntities(Long.MAX_VALUE - 1L, seen, 44L, 10)
                == Long.MAX_VALUE, "saturates at Long.MAX_VALUE");

            // 2. 1 Hz refresh gating (20 ticks), immediate on first tick / server change / tick rollback / reset.
            Object srvA = new Object();
            Object srvB = new Object();
            check(Mc264ServerState.shouldRefreshBlockEntityCount(srvA, 100), "first tick refreshes");
            Mc264ServerState.noteBlockEntityCountPublished(srvA, 100);
            check(!Mc264ServerState.shouldRefreshBlockEntityCount(srvA, 100), "same tick skips");
            check(!Mc264ServerState.shouldRefreshBlockEntityCount(srvA, 119), "tick +19 skips");
            check(Mc264ServerState.shouldRefreshBlockEntityCount(srvA, 120), "tick +20 refreshes");
            Mc264ServerState.noteBlockEntityCountPublished(srvA, 120);
            check(Mc264ServerState.shouldRefreshBlockEntityCount(srvB, 121), "new server refreshes immediately");
            Mc264ServerState.noteBlockEntityCountPublished(srvB, 121);
            check(Mc264ServerState.shouldRefreshBlockEntityCount(srvB, 5), "tick rollback refreshes immediately");
            Mc264ServerState.noteBlockEntityCountPublished(srvB, 5);
            Mc264ServerState.reset();
            check(Mc264ServerState.shouldRefreshBlockEntityCount(srvB, 6), "reset forces immediate refresh");
        } finally {
            Mc264ServerState.reset();
        }
    }

    private static void assertChunkSectionReadsGuarded(String resource, String expectedMethod, String expectedCall)
        throws Exception {
        ClassLoader cl = Rd64ScalingAccelTest.class.getClassLoader();
        byte[] bytes;
        try (InputStream in = cl.getResourceAsStream(resource)) {
            check(in != null, resource + " readable");
            bytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        String coldOwner = "com/marrow/mc264/ColdChunkStore";
        String lcOwner = "net/minecraft/world/level/chunk/LevelChunk";
        String caOwner = "net/minecraft/world/level/chunk/ChunkAccess";
        boolean sawExpected = false;
        for (MethodModel mm : cm.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mn = mm.methodName().stringValue();
            boolean sawSpilled = false;
            boolean sawBranchAfterSpilled = false;
            for (CodeElement el : mm.code().get()) {
                if (el instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    if (coldOwner.equals(owner) && "isSpilled".equals(name)) {
                        sawSpilled = true;
                        sawBranchAfterSpilled = false;
                    } else if ((lcOwner.equals(owner) || caOwner.equals(owner))
                        && ("getSection".equals(name) || "getSections".equals(name))) {
                        check(sawSpilled && sawBranchAfterSpilled,
                            resource + "#" + mn + " must guard " + name + " with ColdChunkStore.isSpilled");
                        if (expectedMethod.equals(mn) && expectedCall.equals(name)) {
                            sawExpected = true;
                        }
                    }
                } else if (sawSpilled && el instanceof BranchInstruction) {
                    sawBranchAfterSpilled = true;
                }
            }
        }
        check(sawExpected, resource + "#" + expectedMethod + " calls guarded " + expectedCall);
    }

    private static void testColdSpillOcclusionGuards() throws Exception {
        check(HostAbi.ABI_SCHEMA_HASH == 0x115DB6A9205AF6A3L, "ABI_SCHEMA_HASH preserved");
        check(!ColdChunkStore.isSpilled(null), "ColdChunkStore.isSpilled(null) is false");
        assertChunkSectionReadsGuarded(
            "com/marrow/mc264/RenderpearlTerrainAccel.class", "isChunkSectionAllOpaque", "getSection");
        assertChunkSectionReadsGuarded(
            "com/marrow/mc264/ClientArrivalAccel.class", "resolveOcclusionMesh", "getSections");
    }

    public static void main(String[] args) throws Exception {
        testLazyDirtyVisIndexPolicy();
        testMacroColumnFrustumAndSnapshotSkip();
        testServerStateBlockEntityScaling();
        testColdSpillOcclusionGuards();
        System.out.println("Rd64ScalingAccelTest OK (" + checks + " checks)");
    }
}