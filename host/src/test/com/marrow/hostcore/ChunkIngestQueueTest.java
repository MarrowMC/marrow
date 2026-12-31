package com.marrow.hostcore;

import java.util.List;

/** Focused correctness and regression tests for {@link ChunkIngestQueue}. */
public final class ChunkIngestQueueTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static ChunkIngestQueue.FlaggedSectionWriter uniformWriter() {
        return (r, d, sx, sy, sz, gen, pe, extra) ->
            ChunkIngestBridge.writeUniform(r, d, sx, sy, sz, gen, pe, 1, 15, 0, null, null, null, extra)
                ? ChunkIngestQueue.WriteOutcome.WRITTEN
                : ChunkIngestQueue.WriteOutcome.RING_FULL;
    }

    private static void testUnloadSkipsAndStopsEarlyOnPendingCount(OffHeapRegion ring) {
        ChunkIngestQueue.FlaggedSectionWriter writer = uniformWriter();

        // 1. Fully emitted tall column: unload skips section cancellation and queues one unload.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue q = new ChunkIngestQueue(512, 64, 512);
        check(q.enqueueColumnLoad(0, 1, 2, -4, 91), "2979: load 96-section col");
        check(q.drainFlagged(ring, 64, 96, List.of(), null, writer) == 96, "2979: drain all 96");
        check(q.pendingSectionCount() == 0 && !q.hasPendingColumnSections(0, 1, 2), "2979: drained");
        q.enqueueColumnUnload(0, 1, 2);
        check(q.pendingUnloadCount() == 1 && q.loadedColumnCount() == 0 && q.emittedColumnCount() == 0,
            "2979: fully emitted unload queued");

        // 2. Partially queued column (only bottom 2 of 96 sections still pending): cancels both, leaves 0.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue pq = new ChunkIngestQueue(512, 64, 512);
        check(pq.enqueueColumnLoad(0, 3, 4, -4, 91), "2979: load partial col");
        check(pq.drainFlagged(ring, 64, 94, List.of(), null, writer) == 94, "2979: drain 94");
        check(pq.pendingSectionCount() == 2 && pq.hasPendingColumnSections(0, 3, 4), "2979: 2 left");
        pq.enqueueColumnUnload(0, 3, 4);
        check(pq.pendingSectionCount() == 0 && !pq.hasPendingColumnSections(0, 3, 4), "2979: 2 cancelled");
        check(pq.pendingUnloadCount() == 1, "2979: partial unload queued");

        // 3. Single priority edit at the bottom of a drained tall column: cancels priority entry and stops.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue eq = new ChunkIngestQueue(512, 64, 512);
        check(eq.enqueueColumnLoad(0, 5, 6, -4, 91), "2979: load edit col");
        check(eq.drainFlagged(ring, 64, 96, List.of(), null, writer) == 96, "2979: drain edit col");
        check(eq.enqueueSection(0, 5, -4, 6, true), "2979: priority edit at minSy");
        check(eq.hasPendingSectionOrPriority(0, 5, -4, 6), "2979: priority present");
        eq.enqueueColumnUnload(0, 5, 6);
        check(eq.pendingSectionCount() == 0 && !eq.hasPendingSectionOrPriority(0, 5, -4, 6),
            "2979: priority edit cancelled");
        check(eq.pendingUnloadCount() == 1, "2979: edit col unload queued");

        // 4. Same-tick transient load+unload (preserveTransient=true) followed by hard unload.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue tq = new ChunkIngestQueue(512, 64, 512);
        check(tq.enqueueColumnLoad(0, 7, 8, -4, 19), "2979: load transient");
        tq.enqueueColumnUnload(0, 7, 8, true);
        check(tq.transientColumnCount() == 1 && tq.pendingSectionCount() == 24, "2979: transient preserved");
        tq.enqueueColumnUnload(0, 7, 8, false);
        check(tq.transientColumnCount() == 0 && tq.pendingSectionCount() == 0 && tq.pendingUnloadCount() == 0,
            "2979: transient cancelled without spurious unload");

        // 5. Same-tick non-preserved load+unload emits no unload and leaves no pending sections.
        check(tq.enqueueColumnLoad(0, 9, 10, -4, 19), "2979: load immediate");
        check(tq.enqueueSection(0, 9, 0, 10, false, ChunkIngestQueue.REASON_LIGHT), "2979: light merge");
        tq.enqueueColumnUnload(0, 9, 10, false);
        check(tq.isIdle() && !tq.hasPendingColumnSections(0, 9, 10), "2979: immediate load+unload idle");

        // 6. Shrunk height range leaves out-of-range pending count accurate without underflow.
        ChunkIngestQueue sq = new ChunkIngestQueue(512, 64, 512);
        check(sq.enqueueColumnLoad(0, 11, 12, 0, 3), "2979: load 0..3");
        check(sq.enqueueColumnLoad(0, 11, 12, 0, 1), "2979: shrink 0..1");
        sq.enqueueColumnUnload(0, 11, 12);
        check(sq.pendingSectionCount() == 2 && sq.hasPendingColumnSections(0, 11, 12),
            "2979: out-of-range count preserved");
        check(sq.drainFlagged(ring, 64, 64, List.of(), null, writer) == 0 && sq.isIdle(),
            "2979: stale out-of-range sections discarded on drain");
        check(!sq.hasPendingColumnSections(0, 11, 12), "2979: pending count reaches 0 after drain");
    }

    private static void testDuplicateColumnLoadFastPath(OffHeapRegion ring) {
        ChunkIngestQueue.FlaggedSectionWriter writer = uniformWriter();

        // 1. Repeated identical loads coalesce cleanly and preserve priority edits.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue q = new ChunkIngestQueue(512, 64, 512);
        check(q.enqueueColumnLoad(0, 0, 0, -4, 19), "2978: initial load");
        check(q.enqueueSection(0, 0, 5, 0, true), "2978: promote sy=5 to priority");
        check(q.enqueueColumnLoad(0, 0, 0, -4, 19), "2978: duplicate load");
        check(q.pendingSectionCount() == 24 && q.overflowedSections() == 0, "2978: count stays 24");
        int[] firstSy = { Integer.MIN_VALUE };
        boolean[] firstPe = { false };
        int w = q.drainFlagged(ring, 64, 1, List.of(), null, (r, d, sx, sy, sz, gen, pe, extra) -> {
            firstSy[0] = sy;
            firstPe[0] = pe;
            return writer.write(r, d, sx, sy, sz, gen, pe, extra);
        });
        check(w == 1 && firstSy[0] == 5 && firstPe[0], "2978: priority edit preserved");

        // 2. Partially drained column: re-enqueueing restores the drained section.
        check(q.pendingSectionCount() == 23, "2978: 23 left after partial drain");
        check(q.enqueueColumnLoad(0, 0, 0, -4, 19), "2978: reload after partial drain");
        check(q.pendingSectionCount() == 24, "2978: drained section re-queued");

        // 3. Changed (expanded) height range queues the new sections.
        check(q.enqueueColumnLoad(0, 0, 0, -4, 21), "2978: expand range");
        check(q.pendingSectionCount() == 26, "2978: 2 new sections queued");
        check(q.enqueueColumnLoad(0, 0, 0, -4, 21), "2978: duplicate expanded range");
        check(q.pendingSectionCount() == 26, "2978: expanded duplicate stays 26");

        // 4. Biome-only and light-only queued sections are upgraded to REASON_BLOCKS by enqueueColumnLoad.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue rq = new ChunkIngestQueue(512, 64, 512);
        check(rq.enqueueColumnLoad(0, 2, 2, 0, 3), "2978: initial 0..3");
        check(rq.drainFlagged(ring, 64, 4, List.of(), null, writer) == 4, "2978: drain 0..3");
        check(rq.enqueueColumnBiomes(0, 2, 2, 0, 3), "2978: queue biomes");
        check(rq.enqueueSection(0, 2, 1, 2, false, ChunkIngestQueue.REASON_LIGHT), "2978: queue light");
        check(rq.pendingSectionCount() == 4, "2978: 4 non-block sections");
        check(rq.enqueueColumnLoad(0, 2, 2, 0, 3), "2978: upgrade via enqueueColumnLoad");
        int[] sawNonBlock = { 0 };
        int rw = rq.drainFlagged(ring, 64, 4, List.of(), null, (r, d, sx, sy, sz, gen, pe, extra) -> {
            int mask = ChunkIngestBridge.FLAG_REASON_LIGHT_ONLY | ChunkIngestBridge.FLAG_REASON_BIOME_ONLY;
            if ((extra & mask) != 0) {
                sawNonBlock[0]++;
            }
            return writer.write(r, d, sx, sy, sz, gen, pe, extra);
        });
        check(rw == 4 && sawNonBlock[0] == 0, "2978: all upgraded to REASON_BLOCKS");

        // 5. Overflowed partial load is NOT marked full-block-loaded.
        ChunkIngestQueue oq = new ChunkIngestQueue(2, 8, 16);
        check(!oq.enqueueColumnLoad(0, 4, 4, 0, 3), "2978: overflow 4 into cap 2");
        check(oq.pendingSectionCount() == 2 && oq.overflowedSections() == 2, "2978: 2 queued, 2 overflowed");
        check(!oq.enqueueColumnLoad(0, 4, 4, 0, 3), "2978: repeat still reports overflow");
    }
    private static void testDeferredRefillSinglePassAndOrdering(OffHeapRegion ring) {
        ChunkIngestQueue.FlaggedSectionWriter writer = uniformWriter();

        // 1. Refilling 22 slots out of 4,096 deferred columns inspects each deferred column at most once.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue q = ChunkIngestQueue.forMirrorBudget(64 * 24);
        for (int x = 0; x < 64; x++) {
            check(q.enqueueColumnLoad(0, x, 0, -4, 19), "2974: init");
        }
        check(q.drainFlagged(ring, 4096, 64 * 24, List.of(), null, writer) == 64 * 24, "2974: fill");
        for (int x = 64; x < 64 + 4096; x++) {
            check(q.enqueueColumnLoad(0, x, 0, -4, 19), "2974: defer load");
        }
        while (!q.isIdle()) {
            check(q.drainFlagged(ring, 4096, 131_072, List.of(), null, writer) == 0, "2974: defer");
        }
        ChunkIngestBridge.resetRing(ring);
        for (int x = 0; x < 22; x++) {
            q.enqueueColumnUnload(0, x, 0);
        }
        int[] calls = { 0 };
        ChunkIngestQueue.ForcedColumnPredicate countPred = (d, cx, cz) -> {
            calls[0]++;
            return false;
        };
        java.util.ArrayList<Integer> admittedOrder = new java.util.ArrayList<>();
        int rec = q.drainFlagged(ring, 4096, 512, List.of(new ChunkIngestQueue.Anchor(0, 0, 0)), countPred,
            (r, d, sx, sy, sz, gen, pe, extra) -> {
                if (sy == -4) {
                    admittedOrder.add(sx);
                }
                return writer.write(r, d, sx, sy, sz, gen, pe, extra);
            });
        check(rec == 534 && q.evictedColumns() == 0 && q.pendingSectionCount() == 16, "2974: rec=" + rec);
        check(calls[0] == 4096, "2974: expected 4096 forced checks, got " + calls[0]);
        check(admittedOrder.size() == 22, "2974: 22 columns admitted");
        for (int i = 0; i < 22; i++) {
            check(admittedOrder.get(i) == 64 + i, "2974: nearest order at " + i + " got " + admittedOrder.get(i));
        }

        // 2. Forced precedence, stable insertion-order ties, mixed heights, and unload-before-load.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue mq = new ChunkIngestQueue(256, 64, 6);
        check(mq.enqueueColumnLoad(0, 0, 0, 0, 5), "2974: fill 6");
        check(mq.drainFlagged(ring, 64, 6, List.of(), null, writer) == 6, "2974: drain 6");
        // Enqueue 4 deferred columns: tie at dist^2=100 (x=10 then x=-10), far forced (x=500, h=2), closer (x=2, h=1).
        check(mq.enqueueColumnLoad(0, 10, 0, 0, 1), "2974: tie A");
        check(mq.enqueueColumnLoad(0, -10, 0, 0, 1), "2974: tie B");
        check(mq.enqueueColumnLoad(0, 500, 0, 0, 1), "2974: forced");
        check(mq.enqueueColumnLoad(0, 2, 0, 0, 0), "2974: close h=1");
        check(mq.drainFlagged(ring, 64, 64, List.of(), null, writer) == 0, "2974: defer all 4");
        ChunkIngestBridge.resetRing(ring);
        mq.enqueueColumnUnload(0, 0, 0);
        java.util.ArrayList<Integer> order = new java.util.ArrayList<>();
        boolean[] unloadFirst = { true };
        int[] endFlags = { 0 };
        int mw = mq.drainFlagged(ring, 64, 5, List.of(new ChunkIngestQueue.Anchor(0, 0, 0)),
            (d, cx, cz) -> cx == 500,
            (r, d, sx, sy, sz, gen, pe, extra) -> {
                if (mq.pendingUnloadCount() != 0) {
                    unloadFirst[0] = false;
                }
                if (sy == 0) {
                    order.add(sx);
                }
                if ((extra & ChunkIngestBridge.FLAG_COLUMN_END) != 0) {
                    endFlags[0]++;
                }
                return writer.write(r, d, sx, sy, sz, gen, pe, extra);
            });
        // 1 unload + 2 (x=500) + 1 (x=2) + 2 (x=10) = 6 records; x=-10 stays deferred (budget 6, only 1 left).
        check(mw == 6 && unloadFirst[0] && endFlags[0] == 3, "2974: mw=" + mw + " ends=" + endFlags[0]);
        check(order.equals(List.of(500, 2, 10)), "2974: order=" + order);
        check(mq.deferredColumnCount() == 1, "2974: tie B stays deferred");
    }
    private static void testVictimSelectionCachedPerDrain(OffHeapRegion ring) {
        ChunkIngestQueue.FlaggedSectionWriter writer = uniformWriter();

        // 1. Replacing 16 of 4,096 resident columns scans the resident set once (4,096 + 16 = 4,112 checks).
        ChunkIngestBridge.resetRing(ring);
        int n = 4096;
        ChunkIngestQueue q = ChunkIngestQueue.forMirrorBudget(n * 24);
        for (int x = 0; x < n; x++) {
            check(q.enqueueColumnLoad(0, x, 0, -4, 19), "2975: init");
        }
        check(q.drainFlagged(ring, 4096, n * 24, List.of(), null, writer) == n * 24, "2975: fill");
        ChunkIngestBridge.resetRing(ring);
        for (int x = n; x < n + 16; x++) {
            check(q.enqueueColumnLoad(0, x, 0, -4, 19), "2975: incoming");
        }
        int[] calls = { 0 };
        int rec = q.drainFlagged(ring, 4096, 512, List.of(new ChunkIngestQueue.Anchor(0, n + 1000, 0)),
            (d, cx, cz) -> {
                calls[0]++;
                return false;
            }, writer);
        check(rec == 400 && q.emittedColumnCount() == n && q.evictedColumns() == 16 && q.deferredColumnCount() == 16,
            "2975: rec=" + rec);
        check(calls[0] == n + 16, "2975: expected " + (n + 16) + " checks, got " + calls[0]);

        // 2. Evicting > 64 columns in one drain refills the bounded cache cleanly and preserves forced preference.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue bq = new ChunkIngestQueue(512, 256, 100);
        for (int x = 0; x < 100; x++) {
            check(bq.enqueueColumnLoad(0, x, 0, 0, 0), "2975: bq init");
        }
        check(bq.drainFlagged(ring, 256, 100, List.of(), null, writer) == 100, "2975: bq fill");
        ChunkIngestBridge.resetRing(ring);
        for (int x = 100; x < 180; x++) {
            check(bq.enqueueColumnLoad(0, x, 0, 0, 0), "2975: bq in");
        }
        // Force x=0 (farthest) so it must survive while x=1..80 are evicted in order.
        int brec = bq.drainFlagged(ring, 256, 100, List.of(new ChunkIngestQueue.Anchor(0, 500, 0)),
            (d, cx, cz) -> cx == 0, writer);
        check(brec == 160 && bq.evictedColumns() == 80 && bq.emittedColumnCount() == 100, "2975: brec=" + brec);
        java.util.ArrayList<Integer> evicted = new java.util.ArrayList<>();
        ChunkIngestBridge.SectionRecord r = ChunkIngestBridge.SectionRecord.preallocated();
        while (ChunkIngestBridge.readSection(ring, r)) {
            if (r.opMode == ChunkIngestBridge.OP_UNLOAD_COLUMN) {
                evicted.add(r.sx);
            }
        }
        check(evicted.size() == 80, "2975: 80 unload records");
        for (int i = 0; i < 80; i++) {
            check(evicted.get(i) == i + 1, "2975: victim " + i + " expected " + (i + 1) + " got " + evicted.get(i));
        }

        // 3. Newly emitted column in the same drain becomes eligible if an even closer column follows.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue nq = new ChunkIngestQueue(64, 32, 1);
        check(nq.enqueueColumnLoad(0, 0, 0, 0, 0), "2975: nq 0");
        check(nq.drainFlagged(ring, 32, 1, List.of(), null, writer) == 1, "2975: nq fill");
        ChunkIngestBridge.resetRing(ring);
        check(nq.enqueueColumnLoad(0, 50, 0, 0, 0), "2975: nq 50");
        check(nq.enqueueColumnLoad(0, 90, 0, 0, 0), "2975: nq 90");
        int nrec = nq.drainFlagged(ring, 32, 10, List.of(new ChunkIngestQueue.Anchor(0, 100, 0)), null, writer);
        check(nrec == 4 && nq.evictedColumns() == 2 && nq.emittedColumnCount() == 1, "2975: nrec=" + nrec);
    }
    private static void testDrainBoundsNonWrittenSections(OffHeapRegion ring) {
        ChunkIngestQueue.FlaggedSectionWriter writer = uniformWriter();

        // 1. 4,096 far 24-section columns (98,304 sections) with maxSections=512 are bounded per drain and converge.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue q = ChunkIngestQueue.forMirrorBudget(64 * 24);
        for (int x = 0; x < 64; x++) {
            check(q.enqueueColumnLoad(0, x, 0, -4, 19), "2977: init");
        }
        check(q.drainFlagged(ring, 4096, 64 * 24, List.of(), null, writer) == 64 * 24, "2977: fill");
        ChunkIngestBridge.resetRing(ring);
        for (int x = 64; x < 64 + 4096; x++) {
            check(q.enqueueColumnLoad(0, x, 0, -4, 19), "2977: far");
        }
        List<ChunkIngestQueue.Anchor> a0 = List.of(new ChunkIngestQueue.Anchor(0, 0, 0));
        int w0 = q.drainFlagged(ring, 4096, 512, a0, null, writer);
        int maxNonWritten = 512 * ChunkIngestQueue.DEFAULT_MAX_NON_WRITTEN_SECTIONS_FACTOR;
        int processed = 4096 * 24 - q.pendingSectionCount();
        check(w0 == 0 && ChunkIngestBridge.isEmpty(ring), "2977: 0 written");
        check(processed > 0 && processed < maxNonWritten + 24, "2977: bounded processed=" + processed);
        check(q.deferredColumnCount() * 24 == processed, "2977: atomic column deferral");

        // 2. Priority fairness: a player edit on a resident column drains immediately ahead of the far backlog.
        check(q.enqueueSection(0, 0, 0, 0, true), "2977: priority edit");
        int wp = q.drainFlagged(ring, 4096, 512, a0, null, writer);
        check(wp == 1, "2977: priority edit written despite backlog");

        // 3. View change + convergence: queue a closer column behind the backlog, drain until idle.
        ChunkIngestBridge.resetRing(ring);
        check(q.enqueueColumnLoad(0, -1, 0, -4, 19), "2977: closer col");
        int drains = 0;
        int totalWritten = 0;
        int prevPending = q.pendingSectionCount();
        while (!q.isIdle()) {
            totalWritten += q.drainFlagged(ring, 4096, 512, a0, null, writer);
            int curPending = q.pendingSectionCount();
            check(curPending < prevPending, "2977: strict forward progress");
            prevPending = curPending;
            check(++drains <= 128, "2977: converged within 128 drains");
        }
        check(totalWritten == 25 && q.evictedColumns() == 1 && q.deferredColumnCount() == 4097,
            "2977: closer col admitted (written=" + totalWritten + ", def=" + q.deferredColumnCount() + ")");

        // 4. SKIP storm is also bounded and converges.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue sq = new ChunkIngestQueue(1024, 64, 1024);
        for (int x = 0; x < 32; x++) {
            check(sq.enqueueColumnLoad(0, x, 0, 0, 15), "2977: skip load");
        }
        int[] skips = { 0 };
        ChunkIngestQueue.FlaggedSectionWriter skipWriter = (r, d, sx, sy, sz, gen, pe, extra) -> {
            skips[0]++;
            return ChunkIngestQueue.WriteOutcome.SKIP;
        };
        check(sq.drainFlagged(ring, 64, 32, List.of(), null, skipWriter) == 0, "2977: skip w=0");
        check(skips[0] == 32 * ChunkIngestQueue.DEFAULT_MAX_NON_WRITTEN_SECTIONS_FACTOR,
            "2977: skip bounded got " + skips[0]);
        while (!sq.isIdle()) {
            sq.drainFlagged(ring, 64, 32, List.of(), null, skipWriter);
        }
        check(skips[0] == 512, "2977: all 512 skipped");

        // 5. Atomic column deferral when maxSections=1 on a 24-section column.
        ChunkIngestQueue aq = new ChunkIngestQueue(128, 16, 24);
        check(aq.enqueueColumnLoad(0, 0, 0, -4, 19), "2977: aq fill");
        check(aq.drainFlagged(ring, 16, 24, List.of(), null, writer) == 24, "2977: aq drain");
        check(aq.enqueueColumnLoad(0, 10, 0, -4, 19), "2977: aq far");
        check(aq.drainFlagged(ring, 16, 1, a0, null, writer) == 0, "2977: aq defer");
        check(aq.isIdle() && aq.deferredColumnCount() == 1, "2977: whole 24-section col deferred");
    }
    private static void testIdleFullMirrorNoProgressCache(OffHeapRegion ring) {
        ChunkIngestQueue.FlaggedSectionWriter writer = uniformWriter();

        // 1. Keyed predicate: first idle drain scans 256 + 64 = 320; repeated unchanged drains make 0 calls.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue q = ChunkIngestQueue.forMirrorBudget(64 * 24);
        for (int x = 0; x < 64; x++) {
            check(q.enqueueColumnLoad(0, x, 0, -4, 19), "2976: init");
        }
        check(q.drainFlagged(ring, 4096, 64 * 24, List.of(), null, writer) == 64 * 24, "2976: fill");
        for (int x = 64; x < 64 + 256; x++) {
            check(q.enqueueColumnLoad(0, x, 0, -4, 19), "2976: far");
        }
        while (!q.isIdle()) {
            check(q.drainFlagged(ring, 4096, 131_072, List.of(), null, writer) == 0, "2976: defer");
        }
        ChunkIngestBridge.resetRing(ring);
        int[] calls = { 0 };
        int[] version = { 1 };
        java.util.HashSet<Integer> forcedX = new java.util.HashSet<>();
        ChunkIngestQueue.ForcedColumnPredicate keyed = new ChunkIngestQueue.ForcedColumnPredicate() {
            @Override
            public boolean isForced(int dim, int cx, int cz) {
                calls[0]++;
                return forcedX.contains(cx);
            }
            @Override
            public Object cacheKey() {
                return Integer.valueOf(version[0]);
            }
        };
        List<ChunkIngestQueue.Anchor> a0 = List.of(new ChunkIngestQueue.Anchor(0, 0, 0));
        check(q.drainFlagged(ring, 4096, 512, a0, keyed, writer) == 0, "2976: first idle");
        check(calls[0] == 320, "2976: first idle scanned " + calls[0]);
        for (int i = 0; i < 5; i++) {
            calls[0] = 0;
            check(q.drainFlagged(ring, 4096, 512, a0, keyed, writer) == 0, "2976: cached idle " + i);
            check(calls[0] == 0, "2976: expected 0 calls on cached idle drain, got " + calls[0]);
        }

        // 2. Ticket/forced coverage change (new cacheKey) invalidates and admits the newly forced column.
        forcedX.add(200);
        version[0] = 2;
        calls[0] = 0;
        int wf = q.drainFlagged(ring, 4096, 512, a0, keyed, writer);
        check(wf == 25 && q.evictedColumns() == 1 && calls[0] > 0, "2976: forced admitted wf=" + wf);

        // 3. Removing the forced ticket (new cacheKey) invalidates after settling and restores x=63.
        ChunkIngestBridge.resetRing(ring);
        check(q.drainFlagged(ring, 4096, 512, a0, keyed, writer) == 0, "2976: settle");
        calls[0] = 0;
        check(q.drainFlagged(ring, 4096, 512, a0, keyed, writer) == 0 && calls[0] == 0, "2976: cached after settle");
        forcedX.remove(200);
        version[0] = 3;
        int wu = q.drainFlagged(ring, 4096, 512, a0, keyed, writer);
        check(wu == 25 && q.evictedColumns() == 2, "2976: unforced evicted wu=" + wu);

        // 4. Anchor movement invalidates.
        ChunkIngestBridge.resetRing(ring);
        check(q.drainFlagged(ring, 4096, 512, a0, keyed, writer) == 0, "2976: settle 2");
        List<ChunkIngestQueue.Anchor> aFar = List.of(new ChunkIngestQueue.Anchor(0, 100, 0));
        int wm = q.drainFlagged(ring, 4096, 24, aFar, keyed, writer);
        check(wm == 25 && q.evictedColumns() == 3, "2976: anchor move admitted wm=" + wm);

        // 5. Budget increase invalidates (also checks forced == null caching).
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue bq = new ChunkIngestQueue(64, 16, 2);
        check(bq.enqueueColumnLoad(0, 0, 0, 0, 1), "2976: bq 0");
        check(bq.enqueueColumnLoad(0, 5, 0, 0, 1), "2976: bq 5");
        check(bq.drainFlagged(ring, 16, 16, a0, null, writer) == 2, "2976: bq fill");
        check(bq.drainFlagged(ring, 16, 16, a0, null, writer) == 0, "2976: bq idle 1");
        check(bq.drainFlagged(ring, 16, 16, a0, null, writer) == 0, "2976: bq idle 2");
        bq.setMaxMirrorSections(4);
        check(bq.drainFlagged(ring, 16, 16, a0, null, writer) == 2 && bq.deferredColumnCount() == 0,
            "2976: budget raise admitted deferred");

        // 6. Unkeyed predicate (cacheKey() == null) is never cached across drains.
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue uq = new ChunkIngestQueue(64, 16, 2);
        check(uq.enqueueColumnLoad(0, 0, 0, 0, 1), "2976: uq 0");
        check(uq.enqueueColumnLoad(0, 5, 0, 0, 1), "2976: uq 5");
        boolean[] force5 = { false };
        ChunkIngestQueue.ForcedColumnPredicate unkeyed = (d, cx, cz) -> force5[0] && cx == 5;
        check(uq.drainFlagged(ring, 16, 16, a0, unkeyed, writer) == 2, "2976: uq fill");
        check(uq.drainFlagged(ring, 16, 16, a0, unkeyed, writer) == 0, "2976: uq idle");
        force5[0] = true;
        check(uq.drainFlagged(ring, 16, 16, a0, unkeyed, writer) == 3, "2976: unkeyed sees mutation");
    }
    private static void testBatchedPendingCountOnPartialOverflow(OffHeapRegion ring) {
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue q = new ChunkIngestQueue(30, 64, 72);
        check(q.enqueueColumnLoad(0, 0, 0, -4, 19), "3892: first col fits");
        check(!q.enqueueColumnLoad(0, 1, 0, -4, 19), "3892: second col partially overflows");
        check(q.pendingSectionCount() == 30 && q.overflowedSections() == 18, "3892: 30 pending, 18 overflowed");
        check(q.hasPendingColumnSections(0, 1, 0), "3892: partial col tracked");
        q.enqueueColumnUnload(0, 1, 0);
        check(q.pendingSectionCount() == 24 && q.pendingUnloadCount() == 0, "3892: partial unload leaves 24");
        check(!q.hasPendingColumnSections(0, 1, 0), "3892: partial col cleared");
        check(q.drainFlagged(ring, 64, 64, List.of(), null, uniformWriter()) == 24 && q.isIdle(), "3892: drains idle");

        // Re-load with one already-pending priority section adds only the 23 new sections.
        check(q.enqueueSection(0, 0, 0, 0, true), "3892: priority edit");
        check(q.enqueueColumnLoad(0, 0, 0, -4, 19), "3892: reload over priority");
        check(q.pendingSectionCount() == 24, "3892: 24 total without double count");
        q.enqueueColumnUnload(0, 0, 0);
        check(q.pendingSectionCount() == 0 && !q.hasPendingColumnSections(0, 0, 0), "3892: reload cancelled cleanly");
    }

    private static void testDuplicateAndCrossDimAnchors(OffHeapRegion ring) {
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue q = new ChunkIngestQueue(64, 16, 2);
        // Resident: dim 0 at (0, 0). Deferred: dim 1 at (0, 0) and dim 0 at (50, 0).
        check(q.enqueueColumnLoad(0, 0, 0, 0, 1), "3893: load d0 (0,0)");
        check(q.drainFlagged(ring, 16, 16, List.of(), null, uniformWriter()) == 2, "3893: emit d0 (0,0)");
        check(q.enqueueColumnLoad(1, 0, 0, 0, 1), "3893: load d1 (0,0)");
        check(q.drainFlagged(ring, 16, 16, List.of(), null, uniformWriter()) == 0 && q.deferredColumnCount() == 1,
            "3893: d1 (0,0) deferred");
        // Repeated + interleaved anchors at dim 0 (0,0) and dim 0 (1,0) must not evict d0 (0,0) for d1 (0,0).
        var a0 = new ChunkIngestQueue.Anchor(0, 0, 0);
        var a1 = new ChunkIngestQueue.Anchor(0, 1, 0);
        check(q.drainFlagged(ring, 16, 16, List.of(a0, a0, a1, a0, a1), null, uniformWriter()) == 0,
            "3893: dup d0 anchors keep d0 (0,0)");
        // Same (cx, cz) in dim 1 must NOT be collapsed into dim 0 (0,0): d1 (0,0) is dist 0 vs d0 (0,0) dist 100^2.
        var a0Far = new ChunkIngestQueue.Anchor(0, 100, 0);
        var d1Zero = new ChunkIngestQueue.Anchor(1, 0, 0);
        int w = q.drainFlagged(ring, 16, 16, List.of(a0Far, d1Zero, a0Far, d1Zero), null, uniformWriter());
        check(w == 3 && q.evictedColumns() == 1, "3893: cross-dim anchor preserved w=" + w);
    }

    private static void testNoProgressAnchorReuseAndInvalidation(OffHeapRegion ring) {
        ChunkIngestBridge.resetRing(ring);
        ChunkIngestQueue q = new ChunkIngestQueue(64, 16, 4);
        // Resident: (0,0) and (100,0). Deferred: (2,0) and (200,0).
        check(q.enqueueColumnLoad(0, 0, 0, 0, 1), "3894: load (0,0)");
        check(q.enqueueColumnLoad(0, 100, 0, 0, 1), "3894: load (100,0)");
        check(q.drainFlagged(ring, 16, 16, List.of(), null, uniformWriter()) == 4, "3894: fill");
        check(q.enqueueColumnLoad(0, 2, 0, 0, 1), "3894: load (2,0)");
        check(q.enqueueColumnLoad(0, 200, 0, 0, 1), "3894: load (200,0)");
        var a0 = new ChunkIngestQueue.Anchor(0, 0, 0);
        var a100 = new ChunkIngestQueue.Anchor(0, 100, 0);
        // Both resident columns are at dist 0; (2,0) is dist 4, (200,0) is dist 10000 -> no progress.
        check(q.drainFlagged(ring, 16, 16, List.of(a0, a100), null, uniformWriter()) == 0, "3894: seed cache");
        // Distinct list with identical (and duplicated) anchors hits cache cleanly.
        check(q.drainFlagged(ring, 16, 16, List.of(a0, a0, a100, a0), null, uniformWriter()) == 0, "3894: repeat hit");
        // Prefix shrink: a100 leaves -> (100,0) is now dist 10000, (2,0) is dist 4 -> must evict (100,0) and admit (2,0).
        int ws = q.drainFlagged(ring, 16, 16, List.of(a0), null, uniformWriter());
        check(ws == 3 && q.evictedColumns() == 1, "3894: prefix shrink invalidates ws=" + ws);
        // Settle with [a0], then grow to [a0, a200] -> (200,0) dist 0 evicts (2,0) dist 4.
        check(q.drainFlagged(ring, 16, 16, List.of(a0), null, uniformWriter()) == 0, "3894: settle [a0]");
        var a200 = new ChunkIngestQueue.Anchor(0, 200, 0);
        int wg = q.drainFlagged(ring, 16, 16, List.of(a0, a200), null, uniformWriter());
        check(wg == 3 && q.evictedColumns() == 2, "3894: growth invalidates wg=" + wg);
        // Settle with [a0, a200], then mid-list mismatch [a0, a100] -> (100,0) dist 0 evicts (200,0) dist 10000.
        check(q.drainFlagged(ring, 16, 16, List.of(a0, a200), null, uniformWriter()) == 0, "3894: settle [a0,a200]");
        int wm = q.drainFlagged(ring, 16, 16, List.of(a0, a100), null, uniformWriter());
        check(wm == 3 && q.evictedColumns() == 3, "3894: mismatch invalidates wm=" + wm);

        // #3925: >64 distinct anchors (past ANCHOR_DEDUP_WINDOW) with a >64-apart repeat, interleaved
        // duplicates, and a late mismatch past index 64.
        var many = new java.util.ArrayList<ChunkIngestQueue.Anchor>(82);
        many.add(a0);
        for (int i = 1; i < 70; i++) {
            many.add(new ChunkIngestQueue.Anchor(0, -1000 - i, 0));
        }
        many.add(a100);
        many.add(new ChunkIngestQueue.Anchor(0, 0, 0)); // repeat >64 entries after index 0
        check(q.drainFlagged(ring, 16, 16, many, null, uniformWriter()) == 0, "3925: seed >64");
        var manyDup = new java.util.ArrayList<ChunkIngestQueue.Anchor>(many.size() + 2);
        for (int i = 0; i < many.size(); i++) {
            var an = many.get(i);
            manyDup.add(new ChunkIngestQueue.Anchor(an.dim(), an.cx(), an.cz()));
            if (i == 5 || i == 70) {
                manyDup.add(new ChunkIngestQueue.Anchor(an.dim(), an.cx(), an.cz()));
            }
        }
        check(q.drainFlagged(ring, 16, 16, manyDup, null, uniformWriter()) == 0, "3925: repeat >64 with dups");
        many.set(70, a200);
        int wl = q.drainFlagged(ring, 16, 16, many, null, uniformWriter());
        check(wl == 3 && q.evictedColumns() == 4, "3925: mismatch past 64 invalidates wl=" + wl);
    }

    public static void main(String[] args) {
        HostSuite.expectHostErrors();
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(new FfmNativeBackend());
        testUnloadSkipsAndStopsEarlyOnPendingCount(ring);
        testDuplicateColumnLoadFastPath(ring);
        testDeferredRefillSinglePassAndOrdering(ring);
        testVictimSelectionCachedPerDrain(ring);
        testDrainBoundsNonWrittenSections(ring);
        testIdleFullMirrorNoProgressCache(ring);
        testBatchedPendingCountOnPartialOverflow(ring);
        testDuplicateAndCrossDimAnchors(ring);
        testNoProgressAnchorReuseAndInvalidation(ring);
        testDrainFlaggedTimeBudgetAndWrapSafety(ring);
        System.out.println("ChunkIngestQueueTest: OK");
    }

    private static void testDrainFlaggedTimeBudgetAndWrapSafety(OffHeapRegion ring) {
        // Wrap-safe comparison across Long.MAX_VALUE -> Long.MIN_VALUE boundary.
        long nearMax = Long.MAX_VALUE - 1_000_000L;
        check(!ChunkIngestQueue.isDrainBudgetExceeded(nearMax, nearMax + 2_999_999L, 3_000_000L),
            "4138: wrap-safe under budget");
        check(ChunkIngestQueue.isDrainBudgetExceeded(nearMax, nearMax + 3_000_000L, 3_000_000L),
            "4138: wrap-safe at budget");
        check(!ChunkIngestQueue.isDrainBudgetExceeded(nearMax, nearMax + 10_000_000L, ChunkIngestQueue.NO_DRAIN_BUDGET_NANOS),
            "4138: NO_DRAIN_BUDGET_NANOS never expires");

        // Zero budget still makes forward progress of exactly 1 section per drain (never starves).
        ChunkIngestQueue q = new ChunkIngestQueue(512, 64, 512);
        q.enqueueColumnLoad(0, 1, 1, 0, 5); // 6 sections
        long[] clock = { nearMax };
        ChunkIngestQueue.FlaggedSectionWriter writer = (r, d, sx, sy, sz, gen, pe, extra) -> {
            clock[0] += 2_000_000L; // 2 ms per section
            return ChunkIngestQueue.WriteOutcome.WRITTEN;
        };
        int w0 = q.drainFlagged(ring, 16, 64, java.util.List.of(), null, 0L, () -> clock[0], writer);
        check(w0 == 1 && q.pendingSectionCount() == 5, "4138: zero budget writes 1 section, got " + w0);

        // 3 ms budget with 2 ms/section writes 2 sections (0ms -> write #1 -> 2ms < 3ms -> write #2 -> 4ms >= 3ms -> stop).
        clock[0] = nearMax;
        int w1 = q.drainFlagged(ring, 16, 64, java.util.List.of(), null, 3_000_000L, () -> clock[0], writer);
        check(w1 == 2 && q.pendingSectionCount() == 3, "4138: 3ms budget writes 2 sections across wrap, got " + w1);

        // Priority (block-edit) sections drain ahead of bulk loads even when budgeted, and unloads drain first.
        q.enqueueColumnLoad(0, 2, 2, 0, 0);
        q.enqueueColumnUnload(0, 2, 2);
        java.util.ArrayList<Boolean> edits = new java.util.ArrayList<>();
        check(q.enqueueSection(0, 1, 0, 1, true, ChunkIngestQueue.REASON_BLOCKS), "4138: enqueue priority");
        clock[0] = 100L;
        int w2 = q.drainFlagged(ring, 16, 64, java.util.List.of(), null, 1_000_000L, () -> clock[0],
            (r, d, sx, sy, sz, gen, pe, extra) -> {
                edits.add(pe);
                clock[0] += 5_000_000L;
                return ChunkIngestQueue.WriteOutcome.WRITTEN;
            });
        check(w2 >= 1 && edits.size() == 1 && edits.get(0), "4138: priority section drained first under budget");
        check(q.pendingUnloadCount() == 0, "4138: pending unloads drained before budgeted section stop");

        // Unbounded drain finishes all remaining sections cleanly (nothing dropped).
        int w3 = q.drainFlagged(ring, 16, 64, java.util.List.of(), null, uniformWriter());
        check(w3 == 3 && q.pendingSectionCount() == 0, "4138: remaining 3 sections preserved, got " + w3);
    }
}