package com.marrow.mc264;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.UUID;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/** Append-only mappings. The active slab and each outstanding record own one reference. */
final class MmapColdArena {
    static final int SLAB_SIZE = 32 * 1024 * 1024;
    static final int MAX_RECORD_BYTES = 4 * 1024 * 1024;
    private static final Cleaner CLEANER = Cleaner.create();
    static final MmapColdArena INSTANCE = new MmapColdArena(
        Integer.getInteger("marrow.accel.worldgen.cold_spill.max_slabs", 32));

    private static final class MappedSlab {
        final MmapColdArena owner;
        final FileChannel channel;
        final Arena arena;
        final MemorySegment segment;
        final AtomicInteger references = new AtomicInteger(1);
        int writePos;

        MappedSlab(MmapColdArena owner, FileChannel channel, Arena arena, MemorySegment segment) {
            this.owner = owner;
            this.channel = channel;
            this.arena = arena;
            this.segment = segment;
        }

        void release() {
            if (references.decrementAndGet() == 0) {
                try {
                    arena.close();
                } finally {
                    owner.liveSlabs.decrement();
                }
            }
        }
    }

    static final class SlabSlice {
        final int length;
        private final int offset;
        private final SlabReleaser release;
        private final Cleaner.Cleanable cleanable;

        SlabSlice(MappedSlab slab, int offset, int length) {
            this.length = length;
            this.offset = offset;
            release = new SlabReleaser(slab, length);
            cleanable = CLEANER.register(this, release);
        }

        void readInto(byte[] dst) {
            readInto(0, dst, 0, length);
        }

        void readInto(int relative, byte[] dst, int start, int count) {
            java.util.Objects.checkFromIndexSize(relative, count, length);
            try {
                synchronized (release) {
                    if (release.released) throw new IllegalStateException("Released cold record");
                    MemorySegment.copy(release.slab.segment, ValueLayout.JAVA_BYTE, offset + relative, dst, start, count);
                }
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        void release() {
            cleanable.clean();
        }
    }

    /** The cleaning action must never retain the slice, its handle or its chunk. */
    private static final class SlabReleaser implements Runnable {
        final MappedSlab slab;
        final int length;
        boolean released;

        SlabReleaser(MappedSlab slab, int length) {
            this.slab = slab;
            this.length = length;
        }

        @Override
        public synchronized void run() {
            if (released) return;
            released = true;
            slab.owner.liveBytes.add(-length);
            slab.release();
        }
    }

    // Chunk and lighting streams seal independently but share the disk and slab limits.
    private final MappedSlab[] active = new MappedSlab[4];
    private final long[] streamGen = new long[4];
    private final int maxSlabs;
    private boolean failed;
    private volatile com.marrow.hostcore.HostDiagRing diagnostics;
    private volatile long generation;
    private Path game = Path.of("");

    synchronized void configure(Path gameDir, com.marrow.hostcore.HostDiagRing ring) {
        seal();
        sealStream(2);
        sealStream(3);
        generation++;
        game = gameDir == null ? Path.of("") : gameDir;
        diagnostics = ring;
        failed = false;
    }
    final LongAdder liveSlabs = new LongAdder();
    final LongAdder unloadCalls = new LongAdder();
    final LongAdder liveBytes = new LongAdder();

    MmapColdArena(int maxSlabs) {
        this.maxSlabs = Math.max(0, maxSlabs);
    }

    SlabSlice write(byte[] src, int len) {
        return write(src, len, true);
    }

    SlabSlice write(byte[] src, int len, boolean server) {
        return append(src, len, server ? 0 : 1);
    }

    long generation() {
        return generation;
    }

    synchronized long streamGeneration(boolean server) {
        return streamGen[server ? 0 : 1];
    }

    synchronized boolean canAcceptChunk(boolean server) {
        return !failed && (active[server ? 0 : 1] != null || liveSlabs.sum() < maxSlabs);
    }

    // An asynchronous chunk write queued before seal or uninstall must not reopen a slab.
    synchronized SlabSlice writeChunk(
        byte[] src, int len, boolean server, long expectedGeneration, long expectedStreamGeneration
    ) {
        int idx = server ? 0 : 1;
        if (generation != expectedGeneration || streamGen[idx] != expectedStreamGeneration) {
            return null;
        }
        return append(src, len, idx);
    }

    // An asynchronous write queued before uninstall must not open a slab in a new game.
    synchronized SlabSlice writeLight(byte[] src, int len, boolean server, long expectedGeneration) {
        return generation == expectedGeneration ? append(src, len, server ? 2 : 3) : null;
    }

    private synchronized SlabSlice append(byte[] src, int len, int index) {
        if (failed || src == null || len <= 0 || len > src.length || len > MAX_RECORD_BYTES) return null;
        MappedSlab slab = active[index];
        try {
            if (slab == null || len > SLAB_SIZE - slab.writePos) {
                sealStream(index);
                if (liveSlabs.sum() >= maxSlabs) return null;
                slab = openSlab();
                active[index] = slab;
                liveSlabs.increment();
            }
            // Publish only bytes successfully written through the channel. Never dirty a sparse mapping.
            int offset = slab.writePos;
            ByteBuffer data = ByteBuffer.wrap(src, 0, len);
            while (data.hasRemaining()) {
                if (slab.channel.write(data, offset + data.position()) <= 0) {
                    throw new IOException("Short spill write");
                }
            }
            slab.writePos += len;
            slab.references.incrementAndGet();
            liveBytes.add(len);
            return new SlabSlice(slab, offset, len);
        } catch (IOException | RuntimeException failure) {
            failed = true;
            for (int i = 0; i < active.length; i++) sealStream(i);
            warn("Disabled new spills", failure);
            return null;
        }
    }

    synchronized void seal() {
        seal(true);
        seal(false);
    }

    synchronized void seal(boolean server) {
        int idx = server ? 0 : 1;
        streamGen[idx]++;
        sealStream(idx);
    }

    synchronized void sealLight(boolean server, long expectedGeneration) {
        if (generation == expectedGeneration) sealStream(server ? 2 : 3);
    }

    private void sealStream(int index) {
        MappedSlab slab = active[index];
        if (slab == null) return;
        active[index] = null;
        try {
            slab.channel.close();
            if ((index < 2 ? WorldgenAccelState.COLD_SPILL_UNLOAD : LightAccelState.MMAP_UNLOAD)
                    && slab.references.get() > 1) {
                slab.segment.unload();
                unloadCalls.increment();
            }
        } catch (IOException | RuntimeException failure) {
            warn("Cannot close or unload spill slab", failure);
        } finally {
            slab.release();
        }
    }

    private void warn(String message, Exception failure) {
        if (diagnostics != null) diagnostics.warn("COLD_SPILL_IO", message + ": " + failure);
    }

    private MappedSlab openSlab() throws IOException {
        String dir = System.getProperty("marrow.accel.worldgen.cold_spill.dir", "").trim();
        Path base = dir.isEmpty() ? game.resolve(".marrow/cache/cold-spill") : Path.of(dir);
        Files.createDirectories(base);
        var store = Files.getFileStore(base);
        if ("tmpfs".equalsIgnoreCase(store.type()) || "ramfs".equalsIgnoreCase(store.type())) {
            throw new IOException("Select a disk-backed spill directory");
        }
        if (store.getUsableSpace() < 2L * SLAB_SIZE) throw new IOException("Low spill disk space");
        boolean posix = Files.getFileAttributeView(base, PosixFileAttributeView.class) != null;
        Path path = base.resolve("marrow-cold-" + UUID.randomUUID() + ".mmap");
        Set<OpenOption> options = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
            StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE, LinkOption.NOFOLLOW_LINKS);
        // DELETE_ON_CLOSE unlinks immediately on the Unix provider. Never reopen the name.
        FileChannel channel = posix
            ? FileChannel.open(path, options, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rw-------")))
            : FileChannel.open(path, options);
        Arena arena = Arena.ofShared();
        try {
            // Reserve address space only. Append through the channel before any mapped read.
            if (channel.write(ByteBuffer.allocate(1), SLAB_SIZE - 1L) != 1) {
                throw new IOException("Cannot extend spill slab");
            }
            return new MappedSlab(this, channel, arena,
                channel.map(FileChannel.MapMode.READ_ONLY, 0, SLAB_SIZE, arena));
        } catch (IOException | RuntimeException | Error failure) {
            arena.close();
            try {
                channel.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }
}
