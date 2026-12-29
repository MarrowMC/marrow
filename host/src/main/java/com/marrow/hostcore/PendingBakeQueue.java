package com.marrow.hostcore;

import java.util.Arrays;

/**
 * Bounded, thread-safe, slot-coalescing FIFO queue of pending item-icon GPU bake requests.
 *
 * <p>Re-enqueueing a {@code slot} that is already queued replaces its pending {@code itemKey} in
 * place while preserving FIFO order, so rapid scrolling never wastes GPU bakes on overwritten atlas
 * slots and queue depth never exceeds {@code maxSlots}.
 *
 * <p>Backed by slot-indexed primitive arrays forming an intrusive doubly-linked FIFO list so
 * {@link #enqueue}, {@link #remove}, and {@link #clear} perform zero heap allocations and run in
 * O(1) (O(size) for {@link #clear}).
 */
public final class PendingBakeQueue {
    /** One pending {@code (slot, itemKey)} icon bake request. */
    public record BakeReq(int slot, long itemKey) {}

    private static final int NONE = -1;

    private final int maxSlots;
    /** Pending item key per slot; {@code 0L} indicates the slot is not currently queued. */
    private final long[] keys;
    private final int[] prev;
    private final int[] next;
    private int head = NONE;
    private int tail = NONE;
    private volatile int size;

    /** Creates a queue accepting slot indices in {@code [0, maxSlots)}. */
    public PendingBakeQueue(int maxSlots) {
        if (maxSlots <= 0) {
            throw new IllegalArgumentException("maxSlots must be positive: " + maxSlots);
        }
        this.maxSlots = maxSlots;
        this.keys = new long[maxSlots];
        this.prev = new int[maxSlots];
        this.next = new int[maxSlots];
        Arrays.fill(this.prev, NONE);
        Arrays.fill(this.next, NONE);
    }

    /** Returns the exclusive upper bound on valid slot indices and maximum queue depth. */
    public int maxSlots() {
        return maxSlots;
    }

    /**
     * Enqueues {@code (slot, itemKey)}, overwriting any stale pending request for the same
     * {@code slot} in place while preserving FIFO order.
     *
     * @return {@code true} if accepted, or {@code false} if {@code slot} is out of range or
     *     {@code itemKey == 0L}.
     */
    public synchronized boolean enqueue(int slot, long itemKey) {
        if (slot < 0 || slot >= maxSlots || itemKey == 0L) {
            return false;
        }
        if (keys[slot] != 0L) {
            keys[slot] = itemKey;
            return true;
        }
        keys[slot] = itemKey;
        prev[slot] = tail;
        next[slot] = NONE;
        if (tail == NONE) {
            head = slot;
        } else {
            next[tail] = slot;
        }
        tail = slot;
        size = size + 1;
        return true;
    }

    /** Removes and returns the oldest pending request, or {@code null} when empty. */
    public synchronized BakeReq poll() {
        int s = head;
        if (s == NONE) {
            return null;
        }
        long key = keys[s];
        int n = next[s];
        keys[s] = 0L;
        prev[s] = NONE;
        next[s] = NONE;
        head = n;
        if (n == NONE) {
            tail = NONE;
        } else {
            prev[n] = NONE;
        }
        size = size - 1;
        return new BakeReq(s, key);
    }

    /** Returns {@code true} when no bake requests are queued. */
    public boolean isEmpty() {
        return size == 0;
    }

    /** Returns the current number of distinct queued slots ({@code 0..maxSlots}). */
    public int size() {
        return size;
    }

    /**
     * Removes any pending bake request for {@code slot}.
     *
     * @return {@code true} if a pending request was removed.
     */
    public synchronized boolean remove(int slot) {
        if (slot < 0 || slot >= maxSlots || keys[slot] == 0L) {
            return false;
        }
        int p = prev[slot];
        int n = next[slot];
        if (p == NONE) {
            head = n;
        } else {
            next[p] = n;
        }
        if (n == NONE) {
            tail = p;
        } else {
            prev[n] = p;
        }
        keys[slot] = 0L;
        prev[slot] = NONE;
        next[slot] = NONE;
        size = size - 1;
        return true;
    }

    /** Discards all queued bake requests. */
    public synchronized void clear() {
        int cur = head;
        while (cur != NONE) {
            int n = next[cur];
            keys[cur] = 0L;
            prev[cur] = NONE;
            next[cur] = NONE;
            cur = n;
        }
        head = NONE;
        tail = NONE;
        size = 0;
    }
}
