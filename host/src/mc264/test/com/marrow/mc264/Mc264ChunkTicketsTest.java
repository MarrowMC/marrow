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

    public static void main(String[] args) {
        testDeferredDirtyFlushExactOnceAndReentry();
        System.out.println("Mc264ChunkTicketsTest: OK");
    }
}