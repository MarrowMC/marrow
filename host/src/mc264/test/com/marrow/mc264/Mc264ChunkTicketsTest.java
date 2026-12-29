package com.marrow.mc264;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Focused correctness and regression tests for {@link Mc264ChunkTickets}. */
public final class Mc264ChunkTicketsTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static void testDeferredDirtyFlushExactOnceAndReentry() {
        try {
            // 1. 8,192 deferred removals: exact-once removal and 0 residual dirty entries.
            Mc264ChunkTickets.reset();
            HashSet<Integer> removed = new HashSet<>();
            int[] removeCalls = { 0 };
            Mc264ChunkTickets.TicketSink sink = new Mc264ChunkTickets.TicketSink() {
                @Override
                public boolean add(int d, int x, int z, int r) {
                    return true;
                }
                @Override
                public boolean remove(int d, int x, int z, int r) {
                    removeCalls[0]++;
                    check(removed.add(x), "3086: duplicate remove for x=" + x);
                    return true;
                }
            };
            for (int i = 0; i < 8192; i++) {
                check(Mc264ChunkTickets.applyTicking(i / 4096, 0, i, 0, 0, 72_000, sink), "3086: add " + i);
            }
            int cleared = Mc264ChunkTickets.clearSlotTicking(0, null) + Mc264ChunkTickets.clearSlotTicking(1, null);
            check(cleared == 8192 && Mc264ChunkTickets.pendingTickingDirtyCount() == 8192, "3086: queued 8192");
            check(Mc264ChunkTickets.tickTicking(sink) == 0, "3086: 0 expired");
            check(removeCalls[0] == 8192 && removed.size() == 8192, "3086: exact-once 8192");
            check(Mc264ChunkTickets.pendingTickingDirtyCount() == 0 && !Mc264ChunkTickets.hasAny(), "3086: idle");

            // 2. Callback re-entry: re-adding the same chunk and clearing another inside sink.remove.
            Mc264ChunkTickets.reset();
            List<String> ops = new ArrayList<>();
            boolean[] reentered = { false };
            Mc264ChunkTickets.TicketSink[] ref = new Mc264ChunkTickets.TicketSink[1];
            ref[0] = new Mc264ChunkTickets.TicketSink() {
                @Override
                public boolean add(int d, int x, int z, int r) {
                    ops.add("+" + x + ":" + r);
                    return true;
                }
                @Override
                public boolean remove(int d, int x, int z, int r) {
                    ops.add("-" + x + ":" + r);
                    if (x == 1 && !reentered[0]) {
                        reentered[0] = true;
                        check(Mc264ChunkTickets.applyTicking(2, 0, 1, 0, 1, 100, ref[0]), "3086: reenter add");
                        Mc264ChunkTickets.clearSlotTicking(3, null);
                    }
                    return true;
                }
            };
            check(Mc264ChunkTickets.applyTicking(1, 0, 1, 0, 0, 100, ref[0]), "3086: init 1");
            check(Mc264ChunkTickets.applyTicking(3, 0, 2, 0, 0, 100, ref[0]), "3086: init 2");
            Mc264ChunkTickets.clearSlotTicking(1, null);
            Mc264ChunkTickets.tickTicking(ref[0]);
            check(Mc264ChunkTickets.installedTickingRadius(0, 1, 0) == 1, "3086: re-added r=1 installed");
            check(Mc264ChunkTickets.installedTickingRadius(0, 2, 0) == -1, "3086: slot 3 removed");
            check(Mc264ChunkTickets.pendingTickingDirtyCount() == 0, "3086: no residual dirty");

            // 3. Failed install rolls back cleanly with no residual dirty.
            Mc264ChunkTickets.reset();
            Mc264ChunkTickets.TicketSink failSink = new Mc264ChunkTickets.TicketSink() {
                @Override
                public boolean add(int d, int x, int z, int r) {
                    return x != 9;
                }
                @Override
                public boolean remove(int d, int x, int z, int r) {
                    return true;
                }
            };
            check(!Mc264ChunkTickets.applyTicking(0, 0, 9, 0, 0, 50, failSink), "3086: fail add");
            check(Mc264ChunkTickets.activeTickingLeaseCount() == 0
                && Mc264ChunkTickets.pendingTickingDirtyCount() == 0
                && !Mc264ChunkTickets.hasAny(), "3086: fail rollback");
        } finally {
            Mc264ChunkTickets.reset();
        }
    }

    private static void testRenewalSkipsUnchangedGeometryAndFlushesDirty() {
        try {
            Mc264ChunkTickets.reset();
            int[] adds = { 0 };
            int[] rems = { 0 };
            Mc264ChunkTickets.TicketSink sink = new Mc264ChunkTickets.TicketSink() {
                @Override public boolean add(int d, int x, int z, int r) { adds[0]++; return true; }
                @Override public boolean remove(int d, int x, int z, int r) { rems[0]++; return true; }
            };
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 1, 3, sink), "3092: s0");
            check(Mc264ChunkTickets.applyTicking(1, 0, 5, 5, 2, 5, sink), "3092: s1");
            for (int s = 2; s < 64; s++) {
                check(Mc264ChunkTickets.applyTicking(s, 0, 5, 5, 0, 10, sink), "3092: s" + s);
            }
            check(Mc264ChunkTickets.applyTicking(99, 0, 77, 77, 0, 10, sink), "3092: s99");
            check(Mc264ChunkTickets.clearSlotTicking(99, null) == 1, "3092: defer s99");
            check(Mc264ChunkTickets.pendingTickingDirtyCount() == 1, "3092: 1 dirty");
            adds[0] = 0;
            rems[0] = 0;
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 1, 3, sink), "3092: noop renew");
            check(adds[0] == 0 && rems[0] == 1 && Mc264ChunkTickets.pendingTickingDirtyCount() == 0,
                "3092: deferred flushed without re-adding (5,5)");
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 0, 1, sink), "3092: smaller noop");
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 1, 8, sink), "3092: extend s0");
            check(adds[0] == 0 && Mc264ChunkTickets.installedTickingRadius(0, 5, 5) == 2, "3092: still r=2");
            for (int t = 0; t < 4; t++) {
                check(Mc264ChunkTickets.tickTicking(sink) == 0, "3092: tick " + t);
            }
            check(Mc264ChunkTickets.tickTicking(sink) == 1, "3092: s1 expires at 5");
            check(Mc264ChunkTickets.installedTickingRadius(0, 5, 5) == 1, "3092: coalesced down to r=1");
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 3, 2, sink), "3092: expand s0 to r=3");
            check(Mc264ChunkTickets.installedTickingRadius(0, 5, 5) == 3, "3092: upgraded to r=3");
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 0, 0, sink), "3092: release s0");
            check(Mc264ChunkTickets.installedTickingRadius(0, 5, 5) == 0, "3092: coalesced to r=0");
        } finally {
            Mc264ChunkTickets.reset();
        }
    }
    private static void testNextExpiryEarlyExitAndBoundaries() {
        try {
            Mc264ChunkTickets.reset();
            int[] rems = { 0 };
            Mc264ChunkTickets.TicketSink sink = new Mc264ChunkTickets.TicketSink() {
                @Override public boolean add(int d, int x, int z, int r) { return true; }
                @Override public boolean remove(int d, int x, int z, int r) { rems[0]++; return true; }
            };
            check(Mc264ChunkTickets.applyTicking(0, 0, 1, 0, 0, 100, sink), "3093: far");
            check(Mc264ChunkTickets.tickTicking(sink) == 0, "3093: t=1");
            check(Mc264ChunkTickets.applyTicking(0, 0, 2, 0, 0, 2, sink), "3093: short -> t=3");
            check(Mc264ChunkTickets.tickTicking(sink) == 0, "3093: t=2");
            check(Mc264ChunkTickets.applyTicking(0, 0, 2, 0, 0, 3, sink), "3093: extend -> t=5");
            check(Mc264ChunkTickets.tickTicking(sink) == 0, "3093: t=3 stale wakeup");
            check(Mc264ChunkTickets.tickTicking(sink) == 0, "3093: t=4");
            check(Mc264ChunkTickets.tickTicking(sink) == 1 && rems[0] == 1, "3093: t=5 exact expiry");
            check(Mc264ChunkTickets.applyTicking(1, 0, 3, 0, 0, 500, sink), "3093: s1");
            check(Mc264ChunkTickets.clearSlotTicking(1, null) == 1, "3093: defer s1");
            check(Mc264ChunkTickets.tickTicking(sink) == 0 && rems[0] == 2
                && Mc264ChunkTickets.pendingTickingDirtyCount() == 0, "3093: dirty flushed before expiry");
            Mc264ChunkTickets.reset();
            rems[0] = 0;
            check(Mc264ChunkTickets.applyTicking(0, 0, 9, 0, 0, 1, sink), "3093: post-reset t=1");
            check(Mc264ChunkTickets.tickTicking(sink) == 1 && rems[0] == 1, "3093: post-reset expiry");
        } finally {
            Mc264ChunkTickets.reset();
        }
    }
    private static void testPerSlotOwnershipIndex() {
        try {
            Mc264ChunkTickets.reset();
            boolean[] failNext = { false };
            int[] rems = { 0 };
            Mc264ChunkTickets.TicketSink sink = new Mc264ChunkTickets.TicketSink() {
                @Override public boolean add(int d, int x, int z, int r) { return !failNext[0]; }
                @Override public boolean remove(int d, int x, int z, int r) { rems[0]++; return true; }
            };
            check(Mc264ChunkTickets.applyTicking(1, 0, 0, 0, 2, 100, sink), "3091: s1 r2");
            check(Mc264ChunkTickets.applyTicking(2, 0, 0, 0, 1, 100, sink), "3091: s2 r1");
            check(Mc264ChunkTickets.applyTicking(1, 0, 10, 0, 0, 100, sink), "3091: s1 (10,0)");
            check(Mc264ChunkTickets.applyTicking(1, 0, 11, 0, 0, 1, sink), "3091: s1 (11,0) t1");
            check(Mc264ChunkTickets.applyTicking(1, 0, 12, 0, 0, 100, sink), "3091: s1 (12,0)");
            check(Mc264ChunkTickets.applyTicking(1, 0, 12, 0, 0, 0, sink), "3091: release (12,0)");
            failNext[0] = true;
            check(!Mc264ChunkTickets.applyTicking(1, 0, 13, 0, 0, 100, sink), "3091: fail (13,0)");
            failNext[0] = false;
            check(Mc264ChunkTickets.tickTicking(sink) == 1, "3091: expire (11,0)");
            check(Mc264ChunkTickets.activeTickingChunkCountForSlot(1) == 26, "3091: s1 chunks 26");
            check(Mc264ChunkTickets.activeTickingChunkCountForSlot(2) == 9, "3091: s2 chunks 9");
            check(Mc264ChunkTickets.activeTickingChunkCount() == 35, "3091: total 35");
            check(Mc264ChunkTickets.clearSlotTicking(1, sink) == 2, "3091: clear s1 == 2");
            check(Mc264ChunkTickets.clearSlotTicking(1, sink) == 0, "3091: repeat clear s1 == 0");
            check(Mc264ChunkTickets.activeTickingChunkCountForSlot(1) == 0, "3091: s1 chunks 0");
            check(Mc264ChunkTickets.activeTickingChunkCount() == 9, "3091: total 9");
            check(Mc264ChunkTickets.installedTickingRadius(0, 0, 0) == 1, "3091: (0,0) r1");
            check(Mc264ChunkTickets.installedTickingRadius(0, 10, 0) == -1, "3091: (10,0) gone");
            check(Mc264ChunkTickets.clearSlotTicking(2, sink) == 1, "3091: clear s2 == 1");
            check(!Mc264ChunkTickets.hasAny() && Mc264ChunkTickets.activeTickingChunkCount() == 0, "3091: idle");
        } finally {
            Mc264ChunkTickets.reset();
        }
    }
    private static void testSnapshotReuseAndInvalidation() {
        try {
            Mc264ChunkTickets.reset();
            boolean[] failNext = { false };
            Mc264ChunkTickets.TicketSink sink = new Mc264ChunkTickets.TicketSink() {
                @Override public boolean add(int d, int x, int z, int r) { return !failNext[0]; }
                @Override public boolean remove(int d, int x, int z, int r) { return true; }
            };
            check(Mc264ChunkTickets.snapshotCoveredPredicate() == null, "3085: idle null");
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 0, 10, sink), "3085: add (5,5)");
            var p1 = Mc264ChunkTickets.snapshotCoveredPredicate();
            var p2 = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(p1 != null && p1 == p2, "3085: unchanged returns same instance");

            // Pure expiry extension reuses the exact same snapshot instance.
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 0, 50, sink), "3085: extend");
            var p3 = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(p3 == p1, "3085: expiry-only extension reuses snapshot");

            // Radius expansion invalidates and leaves old snapshot isolated.
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 2, 50, sink), "3085: expand r=2");
            var p4 = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(p4 != p1 && p4.isForced(0, 7, 7) && !p1.isForced(0, 7, 7), "3085: old snapshot isolated");

            // Failed install does not leak into subsequent snapshot.
            failNext[0] = true;
            check(!Mc264ChunkTickets.applyTicking(0, 0, 99, 99, 0, 10, sink), "3085: fail (99,99)");
            failNext[0] = false;
            var p5 = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(p5 != null && !p5.isForced(0, 99, 99) && p5.isForced(0, 7, 7), "3085: failed install excluded");

            // Adding in LOADING pool invalidates combined predicate.
            check(Mc264ChunkTickets.apply(0, -1, 3, 3, 0, 1, sink), "3085: loading add");
            var p6 = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(p6 != p5 && p6.isForced(-1, 3, 3) && !p5.isForced(-1, 3, 3), "3085: loading included");

            // Expiry in LOADING pool invalidates.
            check(Mc264ChunkTickets.tick(sink) == 1, "3085: loading expire");
            var p7 = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(p7 != p6 && !p7.isForced(-1, 3, 3) && p6.isForced(-1, 3, 3), "3085: expired excluded");

            // Release + reset invalidate back to null.
            check(Mc264ChunkTickets.applyTicking(0, 0, 5, 5, 0, 0, sink), "3085: release");
            check(Mc264ChunkTickets.snapshotCoveredPredicate() == null, "3085: null after release");
            check(Mc264ChunkTickets.applyTicking(0, 0, 1, 1, 0, 10, sink), "3085: re-add");
            check(Mc264ChunkTickets.snapshotCoveredPredicate() != null, "3085: non-null after re-add");
            Mc264ChunkTickets.reset();
            check(Mc264ChunkTickets.snapshotCoveredPredicate() == null, "3085: null after reset");
        } finally {
            Mc264ChunkTickets.reset();
        }
    }
    private static void testIndexedCoverageParityAndEdges() {
        try {
            Mc264ChunkTickets.reset();
            Mc264ChunkTickets.TicketSink sink = new Mc264ChunkTickets.TicketSink() {
                @Override public boolean add(int d, int x, int z, int r) { return true; }
                @Override public boolean remove(int d, int x, int z, int r) { return true; }
            };
            // Record brute-force reference quads across >8 dims, (0,0) sentinel, negative/boundary coords,
            // both pools, and >8 r>0 overlapping squares (exercising both rect expansion and packed points).
            ArrayList<int[]> ref = new ArrayList<>();
            int[] dims = { -1, 0, 1, 2, 3, 4, 5, 6, 7, 8, 42 };
            for (int i = 0; i < dims.length; i++) {
                check(Mc264ChunkTickets.applyTicking(0, dims[i], 0, 0, 0, 100, sink), "3084: zero " + i);
                ref.add(new int[] { dims[i], 0, 0, 0 });
            }
            // Boundary coords
            check(Mc264ChunkTickets.apply(0, -1, -1_875_000, 1_875_000, 4, 100, sink), "3084: boundary");
            ref.add(new int[] { -1, -1_875_000, 1_875_000, 4 });
            // 12 overlapping r>0 squares in dim 0 (forces expansion) + 20 r=0 points
            java.util.Random rng = new java.util.Random(3084L);
            for (int i = 0; i < 12; i++) {
                int cx = rng.nextInt(41) - 20;
                int cz = rng.nextInt(41) - 20;
                int r = 1 + rng.nextInt(4);
                check(Mc264ChunkTickets.applyTicking(1, 0, cx, cz, r, 100, sink), "3084: sq " + i);
                ref.add(new int[] { 0, cx, cz, r });
            }
            for (int i = 0; i < 20; i++) {
                int cx = rng.nextInt(101) - 50;
                int cz = rng.nextInt(101) - 50;
                check(Mc264ChunkTickets.applyTicking(2, 0, cx, cz, 0, 100, sink), "3084: pt " + i);
                ref.add(new int[] { 0, cx, cz, 0 });
            }
            // 1 large r=16 square in dim 1 (stays in rects since rectCount <= 8)
            check(Mc264ChunkTickets.applyTicking(3, 1, 100, -100, 16, 2, sink), "3084: r16");
            ref.add(new int[] { 1, 100, -100, 16 });

            var pred = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(pred != null, "3084: pred non-null");

            // Exact edge inclusivity on r=16 and boundary r=4
            check(pred.isForced(1, 84, -116) && pred.isForced(1, 116, -84), "3084: r16 corners in");
            check(!pred.isForced(1, 83, -100) && !pred.isForced(1, 117, -100)
                && !pred.isForced(1, 100, -117) && !pred.isForced(1, 100, -83), "3084: r16 outside");
            check(pred.isForced(-1, -1_875_004, 1_875_004) && !pred.isForced(-1, -1_875_005, 1_875_000),
                "3084: boundary edge");
            check(!pred.isForced(999, 0, 0), "3084: absent dim");

            // Exhaustive randomized parity against brute-force reference
            for (int q = 0; q < 5000; q++) {
                int d = q % 5 == 0 ? dims[rng.nextInt(dims.length)] : 0;
                int cx = rng.nextInt(121) - 60;
                int cz = rng.nextInt(121) - 60;
                boolean expected = false;
                for (int[] t : ref) {
                    if (t[0] == d && cx >= t[1] - t[3] && cx <= t[1] + t[3]
                        && cz >= t[2] - t[3] && cz <= t[2] + t[3]) {
                        expected = true;
                        break;
                    }
                }
                check(pred.isForced(d, cx, cz) == expected,
                    "3084: mismatch at (" + d + "," + cx + "," + cz + ")");
            }

            // Expire the r=16 ticket in dim 1 and verify updated snapshot drops it while keeping (0,0).
            check(Mc264ChunkTickets.tickTicking(sink) == 0, "3084: t1");
            check(Mc264ChunkTickets.tickTicking(sink) == 1, "3084: t2 expire r16");
            var pred2 = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(pred2 != null && !pred2.isForced(1, 100, -100) && pred2.isForced(1, 0, 0),
                "3084: r16 gone, (0,0) kept");
        } finally {
            Mc264ChunkTickets.reset();
        }
    }
    public static void main(String[] args) {
        testDeferredDirtyFlushExactOnceAndReentry();
        testRenewalSkipsUnchangedGeometryAndFlushesDirty();
        testNextExpiryEarlyExitAndBoundaries();
        testPerSlotOwnershipIndex();
        testSnapshotReuseAndInvalidation();
        testIndexedCoverageParityAndEdges();
        System.out.println("Mc264ChunkTicketsTest: OK");
    }
}