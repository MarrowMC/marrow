package com.marrow.mc264;

import com.marrow.hostcore.Xxh64;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Batch small immutable records into 64 KiB writes to the shared cold arena. Each page
 * stays readable from RAM until its complete write succeeds. A failed write leaves the
 * original bytes intact. The worker never touches an engine, world or storage map.
 */
final class MmapLightStore implements AutoCloseable {
    static final int MAX_BLOB_BYTES = 65536;
    private static final int MAX_PENDING = 16;
    private static final AtomicLong NEXT_ID = new AtomicLong(1);
    private static final ThreadLocal<Verified> VERIFIED = ThreadLocal.withInitial(Verified::new);

    private static final class Verified {
        final byte[] bytes = new byte[MAX_BLOB_BYTES];
        long id;
    }

    private static final class Page {
        volatile Object data = new byte[MAX_BLOB_BYTES];
    }

    static final class Slice {
        private final Page page;
        private final int offset;
        private final int size;
        private final long digest;
        private final long id;
        private final int start;
        private final int length;

        private Slice(Page page, int offset, int size, long digest, long id, int start, int length) {
            this.page = page;
            this.offset = offset;
            this.size = size;
            this.digest = digest;
            this.id = id;
            this.start = start;
            this.length = length;
        }

        int length() { return length; }

        Slice subSlice(int relative, int count) {
            Objects.checkFromIndexSize(relative, count, length);
            return new Slice(page, offset, size, digest, id, start + relative, count);
        }

        // Validate the entire record, including the column directory, before using offsets.
        private byte[] verified() {
            Verified cache = VERIFIED.get();
            if (cache.id == id) return cache.bytes;
            cache.id = 0;
            Object data = page.data;
            if (data instanceof byte[] bytes) {
                System.arraycopy(bytes, offset, cache.bytes, 0, size);
            } else {
                ((MmapColdArena.SlabSlice) data).readInto(offset, cache.bytes, 0, size);
            }
            verify(cache.bytes, size, digest);
            cache.id = id;
            return cache.bytes;
        }

        int readInt(int relative) {
            Objects.checkFromIndexSize(relative, 4, length);
            byte[] bytes = verified();
            int i = start + relative;
            return (bytes[i] & 255) | ((bytes[i + 1] & 255) << 8)
                | ((bytes[i + 2] & 255) << 16) | (bytes[i + 3] << 24);
        }

        void copyTo(byte[] dst, int index) {
            System.arraycopy(verified(), start, dst, index, length);
        }
    }

    static void verify(byte[] data, int length, long digest) {
        if (Xxh64.hash(data, 0, length, 0) != digest) {
            throw new IllegalStateException("Corrupt light record");
        }
    }

    boolean awaitClosed(long timeout, TimeUnit unit) throws InterruptedException {
        return writer.awaitTermination(timeout, unit);
    }

    private final MmapColdArena arena;
    private final boolean server;
    private final long generation;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(MAX_PENDING + 1), Thread.ofPlatform().daemon().name("marrow-light-spill").factory());
    private Page tail;
    private int position;
    private volatile boolean failed;
    private boolean flushed;
    private boolean closed;

    MmapLightStore(MmapColdArena arena, boolean server) {
        this.arena = arena;
        this.server = server;
        this.generation = arena.generation();
        writer.allowCoreThreadTimeOut(true);
    }

    synchronized Slice append(byte[] src, int length) {
        if (closed || failed || length <= 0 || length > MAX_BLOB_BYTES || length > src.length) return null;
        if (tail != null && length > MAX_BLOB_BYTES - position) {
            if (writer.getQueue().size() >= MAX_PENDING) return null;
            flush();
        }
        if (tail == null) tail = new Page();
        int offset = position;
        System.arraycopy(src, 0, (byte[]) tail.data, offset, length);
        position += length;
        return new Slice(tail, offset, length, Xxh64.hash(src, 0, length, 0), NEXT_ID.getAndIncrement(), 0, length);
    }

    private void flush() {
        Page page = tail;
        int size = position;
        tail = null;
        position = 0;
        writer.execute(() -> {
            if (failed) return;
            var mapped = arena.writeLight((byte[]) page.data, size, server, generation);
            if (mapped == null) {
                failed = true;
                return;
            }
            page.data = mapped;
            if (LightAccelState.STATS) LightAccelState.mappedBytes.add(size);
        });
        flushed = true;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        // Published slices retain the partial tail. Reserve one queue slot for the close barrier.
        tail = null;
        if (flushed) writer.execute(() -> arena.sealLight(server, generation));
        writer.shutdown();
    }
}
