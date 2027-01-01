package com.marrow.hostcore;

/**
 * Notices when the heap is full and the game does little but collect garbage: collections take most
 * of {@code BUSY_CHECKS} checks in a row and still leave the heap nearly full.
 *
 * <p>Frame times do not tell. Under Minecraft's default ZGC a full heap can kill the game without
 * one long frame. Loading a world into a tight heap also collects nonstop, but gets through it in
 * less time than this waits.
 */
public final class HeapWatch {
    static final long CHECK_MS = 5000;
    static final int BUSY_CHECKS = 5;
    private static final long STEP_MB = 2048;

    private long checkedMs;
    private long collectedMs;
    private int busyChecks;
    private boolean told;

    /** Whether {@link #check} is due. Call once per frame. */
    public boolean due(long nowMs) {
        return !told && nowMs - checkedMs >= CHECK_MS;
    }

    /**
     * Returns {@code true} once per session, when the player should be told. {@code collectingMs} is
     * the time spent collecting so far, and {@code keptBytes} is what the last collections left.
     */
    public boolean check(long nowMs, long collectingMs, long keptBytes, long maxBytes) {
        if (told) {
            return false;
        }
        long elapsedMs = nowMs - checkedMs;
        long deltaCollectedMs = collectingMs - collectedMs;
        boolean busy = elapsedMs > 0
            && maxBytes > 0
            && deltaCollectedMs >= 0
            && deltaCollectedMs >= elapsedMs / 4 * 3
            && keptBytes >= maxBytes / 4 * 3;
        checkedMs = nowMs;
        collectedMs = collectingMs;
        busyChecks = busy ? busyChecks + 1 : 0;
        told = busyChecks >= BUSY_CHECKS;
        return told;
    }

    /**
     * Half again as much memory, in the 2 GB steps launchers offer, up to half of the computer's.
     * Returns {@code 0} when the computer has no more to give.
     */
    public static long suggestMb(long maxMb, long ramMb) {
        if (maxMb <= 0 || ramMb <= 0 || maxMb > Long.MAX_VALUE / 3) {
            return 0;
        }
        long wanted = Math.ceilDiv(maxMb * 3 / 2, STEP_MB) * STEP_MB;
        long most = ramMb / 2 / STEP_MB * STEP_MB;
        long suggested = Math.min(wanted, most);
        return suggested > maxMb ? suggested : 0;
    }

    /** The toast's second line. */
    public static String advice(long maxMb, long ramMb) {
        long suggested = suggestMb(maxMb, ramMb);
        String todo = suggested == 0
            ? "Lower the render distance or play with fewer mods."
            : "Allow " + gigabytes(suggested) + " in your launcher.";
        return "It may use " + gigabytes(maxMb) + " and all of it is full. " + todo;
    }

    private static String gigabytes(long mb) {
        long tenths = Math.round(mb / 102.4);
        return tenths % 10 == 0 ? tenths / 10 + " GB" : tenths / 10 + "." + tenths % 10 + " GB";
    }
}
