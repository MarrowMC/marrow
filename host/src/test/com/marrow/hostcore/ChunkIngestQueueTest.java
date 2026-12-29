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
    public static void main(String[] args) {
        HostSuite.expectHostErrors();
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(new FfmNativeBackend());
        testUnloadSkipsAndStopsEarlyOnPendingCount(ring);
        testDuplicateColumnLoadFastPath(ring);
        System.out.println("ChunkIngestQueueTest: OK");
    }
}