package com.marrow.mc264;

import com.marrow.hostcore.BulkNetScheduler;
import com.marrow.hostcore.BulkNetScheduler.LinkState;
import com.marrow.hostcore.BulkNetScheduler.RxSink;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Unit tests for {@link Mc264BulkNet} per-tick entity-ID player indexing (#3336). */
public final class Mc264BulkNetTest {
    private static int checks;

    private record FakePlayer(int id, String tag) {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        Int2ObjectOpenHashMap<FakePlayer> idx = new Int2ObjectOpenHashMap<>();

        // Join + null entries + first-match semantics on duplicate IDs.
        FakePlayer p1 = new FakePlayer(10, "a");
        FakePlayer p1Dup = new FakePlayer(10, "a-dup");
        FakePlayer p2 = new FakePlayer(20, "b");
        Mc264BulkNet.indexById(Arrays.asList(null, p1, p2, p1Dup), FakePlayer::id, idx);
        check(idx.size() == 2, "two distinct ids indexed");
        check(idx.get(10) == p1, "first-match preserved for duplicate id");
        check(idx.get(20) == p2, "second player found");
        check(idx.get(99) == null, "missing player returns null");

        // Respawn replacing the player instance (same entity ID and new entity ID) + leave.
        FakePlayer p1RespawnSameId = new FakePlayer(10, "a-respawn");
        FakePlayer p3 = new FakePlayer(30, "c");
        Mc264BulkNet.indexById(List.of(p1RespawnSameId, p3), FakePlayer::id, idx);
        check(idx.size() == 2, "stale entries cleared on rebuild");
        check(idx.get(10) == p1RespawnSameId, "respawned instance replaces old one");
        check(idx.get(20) == null, "departed player absent");
        check(idx.get(30) == p3, "joined player present");

        // Server stop / empty list clears index cleanly.
        Mc264BulkNet.indexById(List.of(), FakePlayer::id, idx);
        check(idx.isEmpty(), "empty rebuild clears index");

        // Linear O(P) ID reads per tick across BulkNetScheduler.drainTick (instead of P * (P + 1)).
        LinkState stable = new LinkState(true, true, 1_000_000L, false);
        RxSink sink = new RxSink() {
            @Override public boolean pushData(byte[] r) { throw new AssertionError(); }
            @Override public boolean pushControl(byte[] r) { return true; }
        };
        long now = 1_000_000_000L;
        for (int n : new int[] { 1, 4, 16, 64, 200, 512 }) {
            BulkNetScheduler sched = new BulkNetScheduler(true, null);
            ArrayList<FakePlayer> players = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                int id = 512 + i;
                players.add(new FakePlayer(id, "p" + i));
                sched.onMarrowPeerReady(id, false);
                sched.updatePlayerPos(id, 0, 0, 0);
            }
            sched.drainTick(now += 50_000_000L, 0.0, _ -> stable, (_, _) -> true);
            sched.flushRx(sink);

            int[] idReads = new int[1];
            int[] probes = new int[1];
            try {
                Mc264BulkNet.indexById(players, fp -> { idReads[0]++; return fp.id(); }, idx);
                long sent = sched.drainTick(
                    now += 50_000_000L,
                    0.0,
                    peerId -> {
                        probes[0]++;
                        return idx.get(peerId) != null ? stable : LinkState.DISCONNECTED;
                    },
                    (_, _) -> { throw new AssertionError("unexpected frame"); }
                );
                check(sent == 0L && sched.flushRx(sink) == 0, "idle tick n=" + n);
            } finally {
                idx.clear();
            }
            check(idReads[0] == n, "linear player id reads n=" + n + " got=" + idReads[0]);
            check(probes[0] == 2 * n, "both link probe sweeps served n=" + n);
            check(idx.isEmpty(), "index cleared after tick n=" + n);
        }

        System.out.println("[Mc264BulkNetTest] PASS (" + checks + " checks)");
    }
}