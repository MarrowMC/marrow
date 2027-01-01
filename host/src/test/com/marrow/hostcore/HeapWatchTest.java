package com.marrow.hostcore;

/** When the out-of-memory notice shows, and how much memory it names. */
public final class HeapWatchTest {
    private static final long MAX = 1000;
    private static int checks;

    private HeapWatchTest() {}

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    /** Runs checks with {collecting percent, kept} each, and returns the one that notified, or -1. */
    private static int notified(int[]... samples) {
        HeapWatch watch = new HeapWatch();
        long now = 0;
        long collected = 0;
        int at = -1;
        for (int i = 0; i < samples.length; i++) {
            check(!watch.due(now + HeapWatch.CHECK_MS - 1), "too early");
            now += HeapWatch.CHECK_MS;
            collected += HeapWatch.CHECK_MS * samples[i][0] / 100;
            if (watch.due(now) && watch.check(now, collected, samples[i][1], MAX)) {
                check(at == -1, "told twice");
                at = i;
            }
        }
        return at;
    }

    public static void main(String[] args) {
        int[] full = {110, 950};
        int[] loading = {110, 600};
        int[] playing = {5, 900};
        check(notified(full, full, full, full, full, full, full, full, full, full, full) == 4, "full heap tells once");
        check(notified(full, full, full, full, playing, full, full, full, full, playing) == -1, "a tight load that recovers");
        check(notified(playing, playing, playing, playing, playing, playing) == -1, "full heap that still plays");
        check(notified(loading, loading, loading, loading, loading, loading) == -1, "busy collector with free heap");
        check(notified(playing, full, full, full, full, full) == 5, "later in the session");

        check(HeapWatch.suggestMb(2048, 16_000) == 4096, "2 GB");
        check(HeapWatch.suggestMb(4096, 32_000) == 6144, "4 GB");
        check(HeapWatch.suggestMb(6144, 48_000) == 10_240, "6 GB");
        check(HeapWatch.suggestMb(6144, 16_384) == 8192, "half of the computer's memory at most");
        check(HeapWatch.suggestMb(8192, 16_384) == 0, "nothing left to give");
        check(HeapWatch.advice(4096, 32_000)
            .equals("It may use 4 GB and all of it is full. Allow 6 GB in your launcher."), "advice");
        check(HeapWatch.advice(1536, 4096)
            .equals("It may use 1.5 GB and all of it is full. Allow 2 GB in your launcher."), "part of a gigabyte");
        check(HeapWatch.advice(4096, 8192).equals(
            "It may use 4 GB and all of it is full. Lower the render distance or play with fewer mods."), "no raise");
        System.out.println("[HeapWatchTest] PASS (" + checks + " checks)");
    }
}
