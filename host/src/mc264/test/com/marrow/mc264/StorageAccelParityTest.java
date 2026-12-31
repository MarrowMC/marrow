package com.marrow.mc264;

import com.marrow.hostcore.Mc264StorageAccelHooks.RegionFileBridge;
import com.marrow.hostcore.Mc264StorageAccelHooks.RegionFileStorageBridge;
import com.marrow.hostcore.PerfAccelConfig;
import com.marrow.mc264.StorageAccelState.CompressionMode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Random;
import java.util.Set;
import java.util.zip.InflaterInputStream;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/**
 * Verifies {@link StorageAccelState} defaults/parsing and {@link StorageAccelRuntime} stream
 * cleanup on a compile-only classpath, and when {@code HostCoreAgent} is attached verifies live
 * {@link RegionFileStorage}, {@link RegionFile}, {@link RegionFileVersion}, and {@link IOWorker}
 * parity, crash safety (copy-on-write sector retention before header commit), external {@code .mcc}
 * lifecycle, error-path durability/close cleanup, {@code sync=true} bypass, empty-write skipping,
 * compression cross-compatibility, and clean {@code force(true)} skipping.
 *
 * <p>Supports {@code --write-dir <dir>} (under {@code -javaagent}) paired with
 * {@code --verify-dir <dir>} (in a separate, unpatched vanilla JVM) to confirm written
 * {@code .mca} files reopen cleanly with unmodified vanilla {@link RegionFile}.
 */
public final class StorageAccelParityTest {
    private static final CompressionMode[] TEST_MODES = {
        CompressionMode.AUTO,
        CompressionMode.DEFLATE_1,
        CompressionMode.DEFLATE_2,
        CompressionMode.DEFLATE_4,
        CompressionMode.DEFLATE_6,
        CompressionMode.DEFLATE_9,
        CompressionMode.LZ4,
        CompressionMode.VANILLA
    };

    private static int checks;

    private StorageAccelParityTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = StorageAccelParityTest.class.getClassLoader();
        return cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null
            && cl.getResource("it/unimi/dsi/fastutil/longs/Long2ObjectLinkedOpenHashMap.class") != null
            && cl.getResource("net/jpountz/lz4/LZ4BlockOutputStream.class") != null;
    }

    private static boolean isAgentPatched() {
        return RegionFileStorageBridge.class.isAssignableFrom(RegionFileStorage.class)
            && RegionFileBridge.class.isAssignableFrom(RegionFile.class);
    }

    private static void testCompileOnlyStateAndStreams() throws Exception {
        if (!StorageAccelState.FORCE) {
            check(!StorageAccelState.storageAccel, "storageAccel defaults to false");
            check(!StorageAccelState.isActive(), "isActive defaults to false");
        }
        boolean prevStorage = StorageAccelState.storageAccel;
        try {
            StorageAccelState.syncFromVessel(true);
            check(StorageAccelState.isActive() == !StorageAccelState.EXPLICIT_OFF, "local Vessel storage activation");
            StorageAccelState.syncFromVessel(false);
            check(StorageAccelState.isActive() == StorageAccelState.FORCE, "Vessel removed resets storageAccel");
            StorageAccelState.storageAccel = true;
            PerfAccelConfig.applyConfig("vessel.profile", "vanilla_parity");
            check(!StorageAccelState.isActive(), "disabled under vanilla_parity");
            check(!StorageAccelState.isSkipEmptyWriteEnabled(), "skipEmpty disabled under vanilla_parity");
            check(!StorageAccelState.isCompressionEnabled(), "compression disabled under vanilla_parity");
            PerfAccelConfig.applyConfig("vessel.profile", "off");
            check(!StorageAccelState.isActive(), "disabled under off");
            PerfAccelConfig.resetFromSystemProperties();
            check(StorageAccelState.isActive() == !StorageAccelState.EXPLICIT_OFF, "active after reset");
            PerfAccelConfig.applyConfig("storage_accel.enabled", "false");
            check(!StorageAccelState.isActive(), "storage_accel.enabled=false bypasses immediately");
            PerfAccelConfig.applyConfig("vessel.storage_accel", "true");
            check(StorageAccelState.isActive() == !StorageAccelState.EXPLICIT_OFF,
                "canonical vessel.storage_accel=true overrides storage_accel.enabled=false");
            PerfAccelConfig.applyConfig("vessel.storage_accel", "false");
            check(!StorageAccelState.isActive(), "vessel.storage_accel=false bypasses immediately");
            PerfAccelConfig.applyConfig("storage_accel.enabled", "true");
            check(!StorageAccelState.isActive(),
                "canonical vessel.storage_accel=false overrides storage_accel.enabled=true");
        } finally {
            StorageAccelState.storageAccel = prevStorage;
            PerfAccelConfig.resetFromSystemProperties();
        }
        Set<String> disabled = StorageAccelState.parseDisableSet(
            "storage_skip_empty, STORAGE_BATCH_HEADER , storage_skip_clean_force ");
        check(disabled.equals(Set.of(
            "storage_skip_empty", "storage_batch_header", "storage_skip_clean_force")),
            "parseDisableSet normalizes storage tokens");
        check(StorageAccelState.parseDisableSet("").isEmpty(), "empty disable set");
        check(StorageAccelState.parseDisableSet(null).isEmpty(), "null disable set");

        check(StorageAccelState.parseCompressionMode("auto") == CompressionMode.AUTO, "parse auto");
        check(StorageAccelState.parseCompressionMode("deflate1") == CompressionMode.DEFLATE_1, "parse deflate1");
        check(StorageAccelState.parseCompressionMode("ZLIB4") == CompressionMode.DEFLATE_4, "parse ZLIB4");
        check(StorageAccelState.parseCompressionMode("6") == CompressionMode.DEFLATE_6, "parse 6");
        check(StorageAccelState.parseCompressionMode("deflate9") == CompressionMode.DEFLATE_9, "parse deflate9");
        check(StorageAccelState.parseCompressionMode("lz4") == CompressionMode.LZ4, "parse lz4");
        check(StorageAccelState.parseCompressionMode("vanilla") == CompressionMode.VANILLA, "parse vanilla");
        check(StorageAccelState.parseCompressionMode("") == CompressionMode.AUTO, "blank -> auto");
        check(StorageAccelState.parseCompressionMode(null) == CompressionMode.AUTO, "null -> auto");
        check(StorageAccelRuntime.HEADER_BATCH_LIMIT == 32, "batch limit is 32");

        StorageAccelState.resetStats();
        String summary = StorageAccelState.statsSummary();
        check(summary.contains("storageAccel="), "statsSummary has storageAccel");
        check(summary.contains("header("), "statsSummary has header");
        check(summary.contains("force("), "statsSummary has force");

        // Null output stream must fail before allocating a native Deflater.
        boolean nullThrew = false;
        try (OutputStream _ = new StorageAccelRuntime.OwnedDeflaterOutputStream(null, 1)) {
            check(false, "expected NullPointerException for null OutputStream");
        } catch (NullPointerException expected) {
            nullThrew = true;
        }
        check(nullThrew, "OwnedDeflaterOutputStream rejects null OutputStream");

        // Verify OwnedDeflaterOutputStream produces standard zlib readable by JDK InflaterInputStream.
        byte[] payload = new byte[16384];
        new Random(42L).nextBytes(payload);
        for (int i = 0; i < 8192; i++) {
            payload[i] = (byte) (i & 15);
        }
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        StorageAccelRuntime.OwnedDeflaterOutputStream okStream =
            new StorageAccelRuntime.OwnedDeflaterOutputStream(compressed, 1);
        try (okStream) {
            okStream.write(payload);
        }
        check(okStream.isEnded(), "OwnedDeflaterOutputStream ends Deflater on normal close");
        byte[] roundTripped;
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(compressed.toByteArray()))) {
            roundTripped = in.readAllBytes();
        }
        check(Arrays.equals(payload, roundTripped), "OwnedDeflaterOutputStream round-trip exact");

        // Verify OwnedDeflaterOutputStream ends native Deflater even when underlying stream throws on close().
        OutputStream throwing = new OutputStream() {
            @Override public void write(int b) {}
            @Override public void write(byte[] b, int off, int len) {}
            @Override public void close() throws IOException {
                throw new IOException("simulated close failure");
            }
        };
        boolean threw = false;
        StorageAccelRuntime.OwnedDeflaterOutputStream owned =
            new StorageAccelRuntime.OwnedDeflaterOutputStream(throwing, 1);
        try {
            owned.write(payload, 0, 128);
            owned.close();
        } catch (IOException expected) {
            threw = true;
        }
        check(threw, "OwnedDeflaterOutputStream propagates close IOException");
        check(owned.isEnded(), "OwnedDeflaterOutputStream ends Deflater even after close IOException");
        boolean secondThrew = false;
        try {
            owned.close();
        } catch (IOException unexpected) {
            secondThrew = true;
        }
        check(!secondThrew, "OwnedDeflaterOutputStream second close is a no-op");

        // #3456: PooledDeflateOutputStream parity, reuse, level change, nesting, concurrency,
        // failure discard, use-after-close, pool cap, and releasePooledDeflaters().
        StorageAccelRuntime.releasePooledDeflaters();
        check(StorageAccelRuntime.pooledDeflaterCount() == 0, "i3456: pool starts empty");
        boolean pooledNullThrew = false;
        try (OutputStream _ = new StorageAccelRuntime.PooledDeflateOutputStream(null, 1)) {
            check(false, "i3456: expected NPE for null out");
        } catch (NullPointerException expected) {
            pooledNullThrew = true;
        }
        check(pooledNullThrew && StorageAccelRuntime.pooledDeflaterCount() == 0, "i3456: null out leaves pool empty");

        // Byte-for-byte parity vs OwnedDeflaterOutputStream across levels 1, 4, 9 and write shapes.
        for (int level : new int[]{1, 4, 9, 1}) {
            ByteArrayOutputStream ref = new ByteArrayOutputStream();
            try (OutputStream o = new java.io.BufferedOutputStream(
                new StorageAccelRuntime.OwnedDeflaterOutputStream(ref, level), 8192)) {
                o.write(payload[0]);
                o.write(payload, 1, 100);
                o.flush();
                o.write(payload, 101, payload.length - 101);
            }
            ByteArrayOutputStream got = new ByteArrayOutputStream();
            OutputStream p = new StorageAccelRuntime.PooledDeflateOutputStream(got, level);
            p.write(payload[0]);
            p.write(payload, 1, 100);
            p.flush();
            p.write(payload, 101, payload.length - 101);
            p.close();
            p.close(); // idempotent double-close
            boolean wacThrew = false;
            try {
                p.write(1);
            } catch (IOException expected) {
                wacThrew = true;
            }
            check(wacThrew, "i3456: write after close throws IOException");
            check(Arrays.equals(ref.toByteArray(), got.toByteArray()), "i3456: exact zlib parity level=" + level);
            check(StorageAccelRuntime.pooledDeflaterCount() == 1, "i3456: scratch reused across sequential writes");
        }

        // Nested streams borrow distinct scratches and respect MAX_POOLED_DEFLATERS on release.
        int nestedCount = StorageAccelRuntime.MAX_POOLED_DEFLATERS + 3;
        ByteArrayOutputStream[] sinks = new ByteArrayOutputStream[nestedCount];
        OutputStream[] outs = new OutputStream[nestedCount];
        for (int i = 0; i < nestedCount; i++) {
            sinks[i] = new ByteArrayOutputStream();
            outs[i] = new StorageAccelRuntime.PooledDeflateOutputStream(sinks[i], 1);
            outs[i].write(payload, 0, 512 + i);
        }
        for (int i = nestedCount - 1; i >= 0; i--) {
            outs[i].close();
            try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(sinks[i].toByteArray()))) {
                check(Arrays.equals(Arrays.copyOf(payload, 512 + i), in.readAllBytes()), "i3456: nested round-trip " + i);
            }
        }
        check(StorageAccelRuntime.pooledDeflaterCount() == StorageAccelRuntime.MAX_POOLED_DEFLATERS,
            "i3456: pool capped at MAX_POOLED_DEFLATERS");

        // Failed write or close discards the scratch (never returns it to pool) and still closes target.
        StorageAccelRuntime.releasePooledDeflaters();
        boolean[] targetClosed = new boolean[1];
        OutputStream failWrite = new OutputStream() {
            @Override public void write(int b) throws IOException { throw new IOException("boom"); }
            @Override public void write(byte[] b, int off, int len) throws IOException { throw new IOException("boom"); }
            @Override public void close() { targetClosed[0] = true; }
        };
        boolean fwThrew = false;
        try (OutputStream o = new StorageAccelRuntime.PooledDeflateOutputStream(failWrite, 1)) {
            o.write(payload);
        } catch (IOException expected) {
            fwThrew = true;
        }
        check(fwThrew && targetClosed[0], "i3456: failed write propagates and closes target");
        check(StorageAccelRuntime.pooledDeflaterCount() == 0, "i3456: failed scratch discarded, not pooled");

        // Concurrent writers produce valid independent zlib streams.
        Thread[] threads = new Thread[4];
        Throwable[] errs = new Throwable[4];
        for (int ti = 0; ti < threads.length; ti++) {
            final int id = ti;
            threads[ti] = new Thread(() -> {
                try {
                    for (int k = 0; k < 16; k++) {
                        ByteArrayOutputStream bs = new ByteArrayOutputStream();
                        try (OutputStream o = new StorageAccelRuntime.PooledDeflateOutputStream(bs, (id % 2 == 0) ? 1 : 2)) {
                            o.write(payload, 0, 1024 + id * 37 + k);
                        }
                        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(bs.toByteArray()))) {
                            if (!Arrays.equals(Arrays.copyOf(payload, 1024 + id * 37 + k), in.readAllBytes())) {
                                throw new AssertionError("concurrent mismatch");
                            }
                        }
                    }
                } catch (Throwable t) {
                    errs[id] = t;
                }
            });
            threads[ti].start();
        }
        for (int ti = 0; ti < threads.length; ti++) {
            threads[ti].join();
            check(errs[ti] == null, "i3456: concurrent worker " + ti + " ok");
        }
        StorageAccelRuntime.releasePooledDeflaters();
        check(StorageAccelRuntime.pooledDeflaterCount() == 0, "i3456: releasePooledDeflaters drains pool");
    }

    private static RegionStorageInfo testInfo() {
        return new RegionStorageInfo(
            "test",
            ResourceKey.create(Registries.DIMENSION, Identifier.withDefaultNamespace("overworld")),
            "chunk"
        );
    }

    private static CompoundTag sampleChunkTag(int cx, int cz, int rev, int extraBytes) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("DataVersion", 4700);
        tag.putInt("xPos", cx);
        tag.putInt("zPos", cz);
        tag.putInt("rev", rev);
        byte[] data = new byte[extraBytes];
        for (int i = 0; i < extraBytes; i++) {
            data[i] = (byte) ((cx * 31 + cz * 17 + rev * 13 + (i / 16)) & 0xFF);
        }
        tag.putByteArray("payload", data);
        return tag;
    }

    private static int readHeaderEntry(Path mca, ChunkPos pos) throws IOException {
        byte[] hdr = new byte[4096];
        try (var ch = Files.newByteChannel(mca)) {
            ByteBuffer buf = ByteBuffer.wrap(hdr);
            while (buf.hasRemaining()) {
                if (ch.read(buf) < 0) {
                    break;
                }
            }
        }
        int idx = pos.getRegionLocalX() + pos.getRegionLocalZ() * 32;
        return ByteBuffer.wrap(hdr).getInt(idx * 4);
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            });
        }
    }

    private static void testSkipEmptyWrite(Path base) throws Exception {
        Path dir = base.resolve("skip-empty");
        Files.createDirectories(dir);
        RegionStorageInfo info = testInfo();

        StorageAccelState.storageAccel = true;
        StorageAccelState.compressionMode = CompressionMode.AUTO;
        try (RegionFileStorage rfs = new RegionFileStorage(info, dir, false)) {
            for (int rx = 0; rx < 2; rx++) {
                for (int rz = 0; rz < 2; rz++) {
                    for (int i = 0; i < 16; i++) {
                        rfs.write(new ChunkPos(rx * 32 + i, rz * 32), null);
                    }
                }
            }
            rfs.flush();
        }
        try (var ls = Files.list(dir)) {
            check(ls.count() == 0L, "null writes on nonexistent regions created zero .mca files");
        }

        ChunkPos p0 = new ChunkPos(1, 2);
        CompoundTag t0 = sampleChunkTag(1, 2, 1, 2048);
        try (RegionFileStorage rfs = new RegionFileStorage(info, dir, false)) {
            rfs.write(p0, t0);
            check(t0.equals(rfs.read(p0)), "written chunk reads back before clear");
            rfs.write(p0, null);
            check(rfs.read(p0) == null, "null write on existing chunk clears it");
            rfs.flush();
        }
        StorageAccelState.storageAccel = false;
        try (RegionFileStorage rfs = new RegionFileStorage(info, dir, false)) {
            check(rfs.read(p0) == null, "cleared chunk stays null after reopen in vanilla mode");
        }
    }

    private static void writeCodecFixtures(Path base) throws Exception {
        RegionStorageInfo info = testInfo();
        for (CompressionMode mode : TEST_MODES) {
            Path dir = base.resolve("codec-" + mode.name());
            Files.createDirectories(dir);
            RegionFileVersion.configure("deflate");
            StorageAccelState.storageAccel = true;
            StorageAccelState.compressionMode = mode;

            if (mode == CompressionMode.LZ4) {
                check(RegionFileVersion.getSelected() == RegionFileVersion.VERSION_LZ4,
                    "LZ4 mode selects VERSION_LZ4");
            } else {
                check(RegionFileVersion.getSelected() == RegionFileVersion.VERSION_DEFLATE,
                    mode + " selects VERSION_DEFLATE");
            }

            try (RegionFileStorage rfs = new RegionFileStorage(info, dir, false)) {
                for (int i = 0; i < 8; i++) {
                    ChunkPos pos = new ChunkPos(i, 0);
                    rfs.write(pos, sampleChunkTag(i, 0, mode.ordinal(), 8192));
                }
                // Overwrite chunk 0 inside the same batch to exercise deferred sector reuse on reopen.
                rfs.write(new ChunkPos(0, 0), sampleChunkTag(0, 0, 100 + mode.ordinal(), 8192));
                rfs.flush();
            }
        }
    }

    private static void verifyCodecFixturesVanilla(Path base) throws Exception {
        RegionStorageInfo info = testInfo();
        StorageAccelState.storageAccel = false;
        RegionFileVersion.configure("deflate");
        for (CompressionMode mode : TEST_MODES) {
            Path dir = base.resolve("codec-" + mode.name());
            try (RegionFileStorage rfs = new RegionFileStorage(info, dir, false)) {
                for (int i = 0; i < 8; i++) {
                    ChunkPos pos = new ChunkPos(i, 0);
                    int rev = i == 0 ? 100 + mode.ordinal() : mode.ordinal();
                    CompoundTag expected = sampleChunkTag(i, 0, rev, 8192);
                    CompoundTag actual = rfs.read(pos);
                    check(expected.equals(actual), "vanilla reads back exact tag written under " + mode + " chunk " + i);
                }
            }
        }
    }

    private static void testCompressionCrossCompatibility(Path base) throws Exception {
        writeCodecFixtures(base);
        verifyCodecFixturesVanilla(base);

        // AUTO mode must respect dedicated server RegionFileVersion.configure("lz4") and "none".
        StorageAccelState.storageAccel = true;
        StorageAccelState.compressionMode = CompressionMode.AUTO;
        RegionFileVersion.configure("lz4");
        check(RegionFileVersion.getSelected() == RegionFileVersion.VERSION_LZ4,
            "AUTO respects server.properties lz4");
        RegionFileVersion.configure("none");
        check(RegionFileVersion.getSelected() == RegionFileVersion.VERSION_NONE,
            "AUTO respects server.properties none");
        RegionFileVersion.configure("deflate");
    }

    private static void testBatchHeaderCrashSafetyAndSyncBypass(Path base) throws Exception {
        Path dir = base.resolve("batch-crash");
        Path snapDir = base.resolve("batch-crash-snap");
        Files.createDirectories(dir);
        Files.createDirectories(snapDir);
        RegionStorageInfo info = testInfo();
        Path mca = dir.resolve("r.0.0.mca");

        StorageAccelState.storageAccel = true;
        StorageAccelState.compressionMode = CompressionMode.DEFLATE_1;

        ChunkPos c0 = new ChunkPos(0, 0);
        CompoundTag v1 = sampleChunkTag(0, 0, 1, 8192);
        CompoundTag v2 = sampleChunkTag(0, 0, 2, 8192);

        try (RegionFile rf = new RegionFile(info, mca, dir, false)) {
            RegionFileBridge bridge = (RegionFileBridge) rf;
            check(!bridge.marrow$isSync(), "non-sync RegionFile reports isSync=false");

            try (DataOutputStream out = rf.getChunkDataOutputStream(c0)) {
                NbtIo.write(v1, out);
            }
            rf.flush();
            check(!bridge.marrow$isDirtyForForce(), "flush clears dirtyForForce");

            int diskEntryV1 = readHeaderEntry(mca, c0);
            check(diskEntryV1 != 0, "on-disk header has v1 entry after flush");

            // Overwrite c0 with v2 (header deferred) and write 5 more chunks before flush.
            try (DataOutputStream out = rf.getChunkDataOutputStream(c0)) {
                NbtIo.write(v2, out);
            }
            check(bridge.marrow$isDirtyForForce(), "write marks dirtyForForce");
            for (int i = 1; i <= 5; i++) {
                try (DataOutputStream out = rf.getChunkDataOutputStream(new ChunkPos(i, 0))) {
                    NbtIo.write(sampleChunkTag(i, 0, 10 + i, 8192), out);
                }
            }

            try (DataInputStream in = rf.getChunkDataInputStream(c0)) {
                check(v2.equals(NbtIo.read(in)), "in-memory read sees v2 before header flush");
            }

            int diskEntryBeforeFlush = readHeaderEntry(mca, c0);
            check(diskEntryBeforeFlush == diskEntryV1,
                "header write was batched (on-disk header still points to v1 sector before flush)");

            // Copy live bytes to an isolated snapshot so crashReader.close() cannot pad the live file.
            Path snapMca = snapDir.resolve("r.0.0.mca");
            Files.copy(mca, snapMca);
            StorageAccelState.storageAccel = false;
            try (RegionFile crashReader = new RegionFile(info, snapMca, snapDir, false)) {
                try (DataInputStream in = crashReader.getChunkDataInputStream(c0)) {
                    check(v1.equals(NbtIo.read(in)),
                        "crash snapshot still decodes intact v1 from retained sector");
                }
            }

            // Even with storageAccel flipped OFF, pending dirty header must still flush.
            rf.flush();
        }

        StorageAccelState.storageAccel = false;
        try (RegionFile verify = new RegionFile(info, mca, dir, false)) {
            try (DataInputStream in = verify.getChunkDataInputStream(c0)) {
                check(v2.equals(NbtIo.read(in)), "post-flush reopen decodes v2");
            }
            for (int i = 1; i <= 5; i++) {
                try (DataInputStream in = verify.getChunkDataInputStream(new ChunkPos(i, 0))) {
                    check(sampleChunkTag(i, 0, 10 + i, 8192).equals(NbtIo.read(in)),
                        "post-flush reopen decodes chunk " + i);
                }
            }
        }

        // Batch-cap auto-flush at HEADER_BATCH_LIMIT (32).
        Path capMca = dir.resolve("r.1.0.mca");
        StorageAccelState.storageAccel = true;
        try (RegionFile rf = new RegionFile(info, capMca, dir, false)) {
            for (int i = 0; i < StorageAccelRuntime.HEADER_BATCH_LIMIT; i++) {
                try (DataOutputStream out = rf.getChunkDataOutputStream(new ChunkPos(32 + i, 0))) {
                    NbtIo.write(sampleChunkTag(32 + i, 0, 1, 1024), out);
                }
            }
            check(readHeaderEntry(capMca, new ChunkPos(32, 0)) != 0,
                "reaching HEADER_BATCH_LIMIT (32) commits header automatically");
        }

        // sync=true bypasses header batching and clean-force skipping.
        Path syncMca = dir.resolve("r.2.0.mca");
        StorageAccelState.storageAccel = true;
        try (RegionFile rf = new RegionFile(info, syncMca, dir, true)) {
            RegionFileBridge bridge = (RegionFileBridge) rf;
            check(bridge.marrow$isSync(), "sync RegionFile reports isSync=true");
            try (DataOutputStream out = rf.getChunkDataOutputStream(new ChunkPos(64, 0))) {
                NbtIo.write(sampleChunkTag(64, 0, 1, 1024), out);
            }
            check(readHeaderEntry(syncMca, new ChunkPos(64, 0)) != 0,
                "sync=true writes header immediately without deferral");
        }
        long skippedBefore = StorageAccelState.cleanForcesSkipped.sum();
        try (RegionFile rf = new RegionFile(info, syncMca, dir, true)) {
            check(!StorageAccelRuntime.onRegionFlush(rf),
                "sync=true clean flush falls through to vanilla force(true)");
            rf.flush();
        }
        check(StorageAccelState.cleanForcesSkipped.sum() == skippedBefore,
            "sync=true does not increment cleanForcesSkipped");
    }

    private static void testOversizedExternalMccLifecycle(Path base) throws Exception {
        Path dir = base.resolve("external-mcc");
        Files.createDirectories(dir);
        RegionStorageInfo info = testInfo();
        Path mca = dir.resolve("r.0.0.mca");
        ChunkPos pos = new ChunkPos(3, 4);
        Path mcc = dir.resolve("c.3.4.mcc");

        byte[] raw1 = new byte[1_200_000];
        new Random(12345L).nextBytes(raw1);
        CompoundTag big1 = new CompoundTag();
        big1.putByteArray("raw", raw1);

        byte[] raw2 = new byte[1_200_000];
        new Random(67890L).nextBytes(raw2);
        CompoundTag big2 = new CompoundTag();
        big2.putByteArray("raw", raw2);

        CompoundTag smallTag = sampleChunkTag(3, 4, 99, 512);

        StorageAccelState.storageAccel = true;
        StorageAccelState.compressionMode = CompressionMode.DEFLATE_1;
        try (RegionFile rf = new RegionFile(info, mca, dir, false)) {
            try (DataOutputStream out = rf.getChunkDataOutputStream(pos)) {
                NbtIo.write(big1, out);
            }
            check(Files.isRegularFile(mcc), "oversized chunk created external c.3.4.mcc");

            // Shrink to inline (deferred header): c.3.4.mcc must remain until header commits.
            try (DataOutputStream out = rf.getChunkDataOutputStream(pos)) {
                NbtIo.write(smallTag, out);
            }
            check(Files.isRegularFile(mcc),
                "external c.3.4.mcc retained until deferred inline header commits");

            // Grow back to oversized before flush: prior deferred delete must run BEFORE big2 moves in.
            try (DataOutputStream out = rf.getChunkDataOutputStream(pos)) {
                NbtIo.write(big2, out);
            }
            rf.flush();
            check(Files.isRegularFile(mcc),
                "new oversized c.3.4.mcc preserved after inline->oversized transition");
            try (DataInputStream in = rf.getChunkDataInputStream(pos)) {
                check(big2.equals(NbtIo.read(in)), "regrown oversized chunk decodes big2");
            }

            // Shrink again and flush: c.3.4.mcc must be deleted once inline header commits.
            try (DataOutputStream out = rf.getChunkDataOutputStream(pos)) {
                NbtIo.write(smallTag, out);
            }
            check(Files.isRegularFile(mcc), "c.3.4.mcc retained on second shrink before flush");
            rf.flush();
            check(!Files.exists(mcc), "external c.3.4.mcc deleted once inline header committed");
        }

        StorageAccelState.storageAccel = false;
        try (RegionFile verify = new RegionFile(info, mca, dir, false)) {
            try (DataInputStream in = verify.getChunkDataInputStream(pos)) {
                check(smallTag.equals(NbtIo.read(in)), "reopened shrunk chunk decodes exact smallTag");
            }
        }
    }

    private static void testErrorPathsAndCounterBalance(Path base) throws Exception {
        Path dir = base.resolve("error-paths");
        Files.createDirectories(dir);
        RegionStorageInfo info = testInfo();
        StorageAccelState.storageAccel = true;
        StorageAccelState.compressionMode = CompressionMode.DEFLATE_1;

        int baseline = StorageAccelRuntime.pendingDirtyHeaderCount();

        // 1. Failed flush() keeps headerDirty and dirtyForForce true; close() balances counter.
        Path failMca = dir.resolve("r.0.0.mca");
        RegionFile rf = new RegionFile(info, failMca, dir, false);
        RegionFileBridge bridge = (RegionFileBridge) rf;
        try (DataOutputStream out = rf.getChunkDataOutputStream(new ChunkPos(0, 0))) {
            NbtIo.write(sampleChunkTag(0, 0, 1, 512), out);
        }
        check(StorageAccelRuntime.pendingDirtyHeaderCount() == baseline + 1, "pending count incremented");
        FileChannel ch = (FileChannel) bridge.marrow$fileChannel();
        ch.close(); // Simulate broken channel so writeHeader() throws ClosedChannelException.

        boolean flushFailed = false;
        try {
            rf.flush();
        } catch (IOException expected) {
            flushFailed = true;
        }
        check(flushFailed, "flush propagates writeHeader IOException");
        StorageAccelRuntime.RegionFileState st =
            (StorageAccelRuntime.RegionFileState) bridge.marrow$getStorageState();
        check(st != null && st.headerDirty, "failed flush keeps headerDirty=true");
        check(bridge.marrow$isDirtyForForce(), "failed flush keeps dirtyForForce=true");
        check(StorageAccelRuntime.pendingDirtyHeaderCount() == baseline + 1,
            "failed flush keeps pending count elevated");

        boolean closeFailed = false;
        try {
            rf.close();
        } catch (IOException expected) {
            closeFailed = true;
        }
        check(closeFailed, "close propagates writeHeader IOException");
        check(!ch.isOpen(), "channel remains closed after failed close");
        check(StorageAccelRuntime.pendingDirtyHeaderCount() == baseline,
            "failed close balances pendingDirtyHeaderCount");

        // 2. Failed deferred .mcc delete during close() still closes the open FileChannel.
        Path mccFailDir = base.resolve("error-mcc-close");
        Files.createDirectories(mccFailDir);
        Path mccFailMca = mccFailDir.resolve("r.0.0.mca");
        ChunkPos p = new ChunkPos(1, 1);
        // Place a non-empty directory at c.1.1.mcc so Files.deleteIfExists throws DirectoryNotEmptyException.
        Path blocker = mccFailDir.resolve("c.1.1.mcc");
        Files.createDirectories(blocker);
        Files.writeString(blocker.resolve("keep"), "x");

        RegionFile rf2 = new RegionFile(info, mccFailMca, mccFailDir, false);
        FileChannel ch2 = (FileChannel) ((RegionFileBridge) rf2).marrow$fileChannel();
        try (DataOutputStream out = rf2.getChunkDataOutputStream(p)) {
            NbtIo.write(sampleChunkTag(1, 1, 2, 512), out);
        }
        boolean mccCloseFailed = false;
        try {
            rf2.close();
        } catch (IOException expected) {
            mccCloseFailed = true;
        }
        check(mccCloseFailed, "close propagates deferred .mcc delete IOException");
        check(!ch2.isOpen(), "close still closes FileChannel when deferred .mcc delete throws");
        check(readHeaderEntry(mccFailMca, p) != 0, "header was still committed before .mcc delete failed");
        check(StorageAccelRuntime.pendingDirtyHeaderCount() == baseline,
            "pendingDirtyHeaderCount balanced after .mcc delete failure");

        // 3. flushDirtyHeaders and onIoWorkerAfterStoreFailure continue past a failing region.
        Path multiDir = base.resolve("error-multi");
        Files.createDirectories(multiDir);
        ChunkPos r0 = new ChunkPos(0, 0);
        ChunkPos r1 = new ChunkPos(32, 0);
        RegionFileStorage rfs = new RegionFileStorage(info, multiDir, false);
        try {
            rfs.write(r0, sampleChunkTag(0, 0, 1, 512));
            rfs.write(r1, sampleChunkTag(32, 0, 1, 512));
            RegionFileStorageBridge rfsBridge = (RegionFileStorageBridge) (Object) rfs;
            RegionFile rf0 = (RegionFile) rfsBridge.marrow$getRegionFile(r0, false);
            ((FileChannel) ((RegionFileBridge) rf0).marrow$fileChannel()).close();

            // Invoke failure-path drain with empty pendingWrites: r0 fails, r1 MUST still flush.
            StorageAccelRuntime.onIoWorkerAfterStoreFailure(new LinkedHashMap<>(), rfs);
            check(readHeaderEntry(multiDir.resolve("r.1.0.mca"), r1) != 0,
                "flushDirtyHeaders flushes healthy r.1.0.mca even when r.0.0.mca fails");
        } finally {
            try {
                rfs.close();
            } catch (IOException ignored) {
                // Expected from intentionally closed r.0.0.mca channel.
            }
        }
        check(StorageAccelRuntime.pendingDirtyHeaderCount() == baseline,
            "pendingDirtyHeaderCount balanced after multi-region error close");
    }

    private static void testCleanForceTracking(Path base) throws Exception {
        Path dir = base.resolve("clean-force");
        Files.createDirectories(dir);
        RegionStorageInfo info = testInfo();
        Path mca = dir.resolve("r.0.0.mca");

        // Pre-tracking write while storageAccel=false must still mark dirtyForForce=true.
        StorageAccelState.storageAccel = false;
        try (RegionFile rf = new RegionFile(info, mca, dir, false)) {
            RegionFileBridge bridge = (RegionFileBridge) rf;
            try (DataOutputStream out = rf.getChunkDataOutputStream(new ChunkPos(0, 0))) {
                NbtIo.write(sampleChunkTag(0, 0, 1, 2048), out);
            }
            check(bridge.marrow$isDirtyForForce(), "write while disabled still sets dirtyForForce");
            StorageAccelState.storageAccel = true;
            rf.flush();
            check(!bridge.marrow$isDirtyForForce(), "flush after enabling clears dirtyForForce");
        }

        StorageAccelState.storageAccel = true;
        StorageAccelState.compressionMode = CompressionMode.DEFLATE_1;
        try (RegionFile rf = new RegionFile(info, mca, dir, false)) {
            RegionFileBridge bridge = (RegionFileBridge) rf;
            check(!bridge.marrow$isDirtyForForce(), "freshly opened existing RegionFile is clean");
            try (DataInputStream in = rf.getChunkDataInputStream(new ChunkPos(0, 0))) {
                check(sampleChunkTag(0, 0, 1, 2048).equals(NbtIo.read(in)), "read-only open reads chunk");
            }
            check(!bridge.marrow$isDirtyForForce(), "read does not dirty RegionFile");
            rf.flush();
            check(!bridge.marrow$isDirtyForForce(), "clean flush keeps dirtyForForce false");
        }

        try (RegionFile rf = new RegionFile(info, mca, dir, false)) {
            RegionFileBridge bridge = (RegionFileBridge) rf;
            rf.clear(new ChunkPos(5, 5));
            check(!bridge.marrow$isDirtyForForce(), "clear on absent chunk does not dirty RegionFile");
            rf.clear(new ChunkPos(0, 0));
            check(bridge.marrow$isDirtyForForce(), "clear on existing chunk dirties RegionFile");
            rf.flush();
            check(!bridge.marrow$isDirtyForForce(), "flush after clear resets dirtyForForce");
        }
    }

    private static final class TestIoWorker extends IOWorker {
        TestIoWorker(RegionStorageInfo info, Path dir, boolean sync) {
            super(info, dir, sync);
        }
    }

    private static void testIoWorkerBurstEndFlush(Path base) throws Exception {
        Path dir = base.resolve("ioworker-drain");
        Path snapDir = base.resolve("ioworker-snap");
        Files.createDirectories(dir);
        Files.createDirectories(snapDir);
        RegionStorageInfo info = testInfo();
        Path mca = dir.resolve("r.0.0.mca");

        StorageAccelState.storageAccel = true;
        StorageAccelState.compressionMode = CompressionMode.DEFLATE_1;
        ChunkPos c0 = new ChunkPos(2, 3);
        CompoundTag t0 = sampleChunkTag(2, 3, 7, 4096);

        try (TestIoWorker worker = new TestIoWorker(info, dir, false)) {
            worker.store(new ChunkPos(64, 64), (CompoundTag) null).join();
            check(!Files.exists(dir.resolve("r.2.2.mca")),
                "IOWorker null write does not create empty r.2.2.mca");

            worker.store(c0, t0).join();
            check(Files.isRegularFile(mca), "IOWorker store created r.0.0.mca");
            check(readHeaderEntry(mca, c0) != 0,
                "IOWorker queue drain commits deferred header before store future completes");

            for (int i = 0; i < 12; i++) {
                worker.store(new ChunkPos(i, 1), sampleChunkTag(i, 1, 20 + i, 2048));
            }
            worker.synchronize(false).join();

            Files.copy(mca, snapDir.resolve("r.0.0.mca"));
            StorageAccelState.storageAccel = false;
            try (RegionFileStorage verify = new RegionFileStorage(info, snapDir, false)) {
                check(t0.equals(verify.read(c0)), "vanilla reader sees IOWorker single chunk before close");
                for (int i = 0; i < 12; i++) {
                    check(sampleChunkTag(i, 1, 20 + i, 2048).equals(verify.read(new ChunkPos(i, 1))),
                        "vanilla reader sees IOWorker burst chunk " + i + " before close");
                }
            }
            StorageAccelState.storageAccel = true;
        }
    }

    public static void main(String[] args) throws Exception {
        Path writeDir = null;
        Path verifyDir = null;
        for (int i = 0; i + 1 < args.length; i++) {
            if ("--write-dir".equals(args[i])) {
                writeDir = Path.of(args[++i]);
            } else if ("--verify-dir".equals(args[i])) {
                verifyDir = Path.of(args[++i]);
            }
        }

        if (verifyDir != null) {
            check(hasRuntimeDeps(), "runtime deps present for --verify-dir");
            check(!isAgentPatched(), "--verify-dir must run on unpatched vanilla RegionFile");
            verifyCodecFixturesVanilla(verifyDir);
            System.out.println("[StorageAccelParityTest] PASS (" + checks
                + " checks, mode=vanilla-verify)");
            return;
        }

        testCompileOnlyStateAndStreams();
        boolean ranRuntime = false;
        if (hasRuntimeDeps() && isAgentPatched()) {
            ranRuntime = true;
            boolean origAccel = StorageAccelState.storageAccel;
            CompressionMode origMode = StorageAccelState.compressionMode;
            Path tmp = Files.createTempDirectory("marrow-storage-accel-test-");
            try {
                testSkipEmptyWrite(tmp);
                testCompressionCrossCompatibility(tmp);
                testBatchHeaderCrashSafetyAndSyncBypass(tmp);
                testOversizedExternalMccLifecycle(tmp);
                testErrorPathsAndCounterBalance(tmp);
                testCleanForceTracking(tmp);
                testIoWorkerBurstEndFlush(tmp);
                if (writeDir != null) {
                    Files.createDirectories(writeDir);
                    writeCodecFixtures(writeDir);
                }
            } finally {
                StorageAccelState.storageAccel = origAccel;
                StorageAccelState.compressionMode = origMode;
                RegionFileVersion.configure("deflate");
                deleteTree(tmp);
                Util.shutdownExecutors();
            }
        } else if (writeDir != null) {
            throw new AssertionError("--write-dir requires runtime deps and -javaagent");
        }
        System.out.println("[StorageAccelParityTest] PASS (" + checks
            + " checks, runtime=" + ranRuntime + ")");
    }
}
