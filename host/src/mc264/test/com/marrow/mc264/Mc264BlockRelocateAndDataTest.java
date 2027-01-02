package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerPolicyCodec;
import com.marrow.hostcore.VersionPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * Pure unit tests for {@link Mc264BlockData} (chunk sidecar storage, owner isolation,
 * collision-safe two-phase cyclic relocation, {@code MBD1} persistence round-trip with CRC-32,
 * and {@code MBS1_BLOCK_DATA_SET} client sync) and {@link Mc264BlockRelocate} (deferred batch
 * validation and FIFO draining).
 *
 * <p>Runs unconditionally on compile-only {@code MARROW_MC264_CP} without Minecraft bootstrap.
 */
public final class Mc264BlockRelocateAndDataTest {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static byte[] encodeEntry(
        int srcDim, int srcX, int srcY, int srcZ,
        int dstDim, int dstX, int dstY, int dstZ,
        long blockHash, int rotYSteps, int flags
    ) {
        byte[] b = new byte[ServerPolicyCodec.BLOCK_RELOCATE_ENTRY_BYTES];
        HostCallCodec.putLe32(b, 0, srcDim);
        HostCallCodec.putLe32(b, 4, srcX);
        HostCallCodec.putLe32(b, 8, srcY);
        HostCallCodec.putLe32(b, 12, srcZ);
        HostCallCodec.putLe32(b, 16, dstDim);
        HostCallCodec.putLe32(b, 20, dstX);
        HostCallCodec.putLe32(b, 24, dstY);
        HostCallCodec.putLe32(b, 28, dstZ);
        HostCallCodec.putLe64(b, 32, blockHash);
        b[40] = (byte) rotYSteps;
        HostCallCodec.putLe32(b, 44, flags);
        return b;
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p.length;
        byte[] out = new byte[total];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }

    public static void main(String[] args) throws IOException {
        testBlockDataCrudOwnerIsolationAndLimits();
        testBlockDataCyclicTwoPhaseRelocationAndSync();
        testBlockDataChunkWatchAndVirtualTrackingSync();
        testBlockDataPersistenceRoundTripAndCorruption();
        testBlockDataMbs1FrameRoundTrip();
        testDeferredRelocateQueueValidationAndDrain();
        testBackwardsSchemaHashCompat();
        System.out.println("[Mc264BlockRelocateAndDataTest] PASS (" + passed + " checks)");
    }

    private static void testBlockDataCrudOwnerIsolationAndLimits() {
        Mc264BlockData.Store store = new Mc264BlockData.Store();
        long modA = 0x1111_2222_3333_4444L;
        long modB = 0x5555_6666_7777_8888L;

        // Invalid inputs fail cleanly.
        check(!store.set(0L, 0, 1, 64, 1, new byte[]{1}, 0).ok, "reject zero owner");
        check(!store.set(modA, 0, 1, 64, 1, new byte[]{1}, 0x2).ok, "reject bad flags");
        check(!store.set(modA, 0, 1, 64, 1, new byte[ServerPolicyCodec.BLOCK_DATA_MAX_BYTES + 1], 0).ok,
            "reject > 64 KiB blob");

        byte[] pA = new byte[]{10, 20, 30, 40};
        Mc264BlockData.SetOutcome o1 = store.set(modA, 0, 1, 64, 1, pA, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        check(o1.ok && o1.syncDelta != null && Arrays.equals(o1.syncDelta.data, pA), "set synced blob emits delta");
        long rev1 = store.rev(modA, 0, 1, 64, 1);
        check(rev1 > 0L, "rev > 0 after set");

        byte[] out = new byte[16];
        check(store.get(modA, 0, 1, 64, 1, out, 0, 2) == 4L, "too small buffer returns positive required_len");
        check(store.get(modA, 0, 1, 64, 1, out, 0, 16) == 4L, "get copies exact payload");
        check(Arrays.equals(Arrays.copyOf(out, 4), pA), "payload matches");

        // 1-byte payload empty-slice probe returns 1 (unambiguous vs -1 absent).
        check(store.get(modB, 0, 1, 64, 1, new byte[0], 0, 0) == -1L, "absent empty probe returns -1");
        check(store.set(modB, 0, 2, 64, 2, new byte[]{0x7F}, 0).ok, "set 1-byte payload");
        check(store.get(modB, 0, 2, 64, 2, new byte[0], 0, 0) == 1L, "1-byte empty probe returns 1");
        store.set(modB, 0, 2, 64, 2, new byte[0], 0);

        // Full 32-bit Y coordinate keying: y=0 and y=4096 in the same chunk must never alias.
        check(store.set(modA, 0, 5, 0, 5, new byte[]{11}, 0).ok, "set y=0");
        check(store.set(modA, 0, 5, 4096, 5, new byte[]{22, 33}, 0).ok, "set y=4096");
        check(store.set(modA, 0, 5, -4096, 5, new byte[]{44, 55, 66}, 0).ok, "set y=-4096");
        check(store.get(modA, 0, 5, 0, 5, out, 0, 16) == 1L && out[0] == 11, "y=0 preserved");
        check(store.get(modA, 0, 5, 4096, 5, out, 0, 16) == 2L && out[0] == 22, "y=4096 distinct");
        check(store.get(modA, 0, 5, -4096, 5, out, 0, 16) == 3L && out[0] == 44, "y=-4096 distinct");
        store.removeAt(0, 5, 0, 5);
        store.removeAt(0, 5, 4096, 5);
        store.removeAt(0, 5, -4096, 5);

        // Global byte cap, entry cap, and applyClientMirror bucket-leak check.
        Mc264BlockData.Store tinyStore = new Mc264BlockData.Store(10L, 2);
        check(tinyStore.set(modA, 0, 0, 0, 0, new byte[6], 0).ok, "tinyStore first entry within caps");
        check(!tinyStore.set(modB, 0, 1, 0, 0, new byte[6], 0).ok, "tinyStore rejects global byte overflow across distinct mods");
        check(tinyStore.set(modB, 0, 1, 0, 0, new byte[2], 0).ok, "tinyStore second entry within caps");
        check(!tinyStore.set(modB, 0, 2, 0, 0, new byte[1], 0).ok, "tinyStore rejects global entry count overflow");
        check(!tinyStore.applyClientMirror(modA, 7, 100, 64, 100, 1L, 0, new byte[1]), "applyClientMirror returns false on cap reject");
        check(tinyStore.bucketCountForTest(7) == 0, "applyClientMirror leaks zero empty ChunkBuckets on reject");

        // Owner isolation: modB cannot read modA's blob and writes independently at same pos.
        check(store.get(modB, 0, 1, 64, 1, out, 0, 16) == -1L, "owner B sees absent");
        check(store.rev(modB, 0, 1, 64, 1) == 0L, "owner B rev == 0");
        byte[] pB = new byte[]{99, 88};
        Mc264BlockData.SetOutcome oB = store.set(modB, 0, 1, 64, 1, pB, 0);
        check(oB.ok && oB.syncDelta == null, "unsynced write emits no client delta");
        check(store.get(modA, 0, 1, 64, 1, out, 0, 16) == 4L, "owner A intact after owner B write");
        check(store.get(modB, 0, 1, 64, 1, out, 0, 16) == 2L && out[0] == 99 && out[1] == 88, "owner B reads own blob");

        // Overwriting bumps rev; clearing sync flag emits deletion delta.
        Mc264BlockData.SetOutcome o2 = store.set(modA, 0, 1, 64, 1, new byte[]{77}, 0);
        check(o2.ok && o2.syncDelta != null && o2.syncDelta.data.length == 0, "clearing sync flag emits delete delta");
        check(store.rev(modA, 0, 1, 64, 1) > rev1, "overwrite bumps rev");

        // Empty payload deletes only calling owner.
        check(store.set(modA, 0, 1, 64, 1, new byte[0], 0).ok, "empty payload deletes owner A");
        check(store.rev(modA, 0, 1, 64, 1) == 0L, "owner A deleted");
        check(store.rev(modB, 0, 1, 64, 1) > 0L, "owner B survives owner A delete");

        // removeAt cleans all owners and emits sync deletion deltas for synced entries.
        store.set(modA, 0, 1, 64, 1, new byte[]{1, 2}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        List<Mc264BlockData.SyncDelta> remDeltas = store.removeAt(0, 1, 64, 1);
        check(remDeltas.size() == 1 && remDeltas.get(0).ownerModHash == modA && remDeltas.get(0).data.length == 0,
            "removeAt emits delete delta for synced owner");
        check(store.isEmpty(), "store empty after removeAt");
    }

    private static void testBlockDataCyclicTwoPhaseRelocationAndSync() {
        Mc264BlockData.Store store = new Mc264BlockData.Store();
        long modA = 0xAAAA_0001L;
        long modB = 0xBBBB_0002L;

        store.set(modA, 0, 1, 64, 1, new byte[]{1}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        store.set(modA, 0, 2, 64, 1, new byte[]{2, 2}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        store.set(modA, 0, 3, 64, 1, new byte[]{3, 3, 3}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        store.set(modB, 0, 1, 64, 1, new byte[]{9}, 0);

        long r1 = store.rev(modA, 0, 1, 64, 1);
        long r2 = store.rev(modA, 0, 2, 64, 1);
        long r3 = store.rev(modA, 0, 3, 64, 1);

        // Cyclic 3-way swap: (1->2, 2->3, 3->1)
        List<Mc264BlockData.Move> cycle = List.of(
            new Mc264BlockData.Move(0, 1, 64, 1, 0, 2, 64, 1),
            new Mc264BlockData.Move(0, 2, 64, 1, 0, 3, 64, 1),
            new Mc264BlockData.Move(0, 3, 64, 1, 0, 1, 64, 1)
        );
        List<Mc264BlockData.SyncDelta> deltas = store.relocateBatch(cycle);
        // All 3 synced positions are both src and dst for modA -> 3 upserts, 0 spurious deletes!
        check(deltas.size() == 3, "cyclic swap emits exactly 3 upsert deltas and 0 deletes");

        byte[] out = new byte[8];
        check(store.get(modA, 0, 2, 64, 1, out, 0, 8) == 1L && out[0] == 1, "A1 moved cleanly to 2");
        check(store.get(modA, 0, 3, 64, 1, out, 0, 8) == 2L && out[0] == 2, "A2 moved cleanly to 3");
        check(store.get(modA, 0, 1, 64, 1, out, 0, 8) == 3L && out[0] == 3, "A3 moved cleanly to 1");
        check(store.get(modB, 0, 2, 64, 1, out, 0, 8) == 1L && out[0] == 9, "B1 moved cleanly to 2");
        check(store.rev(modA, 0, 2, 64, 1) > r1, "rev bumped on relocate (1->2)");
        check(store.rev(modA, 0, 3, 64, 1) > r2, "rev bumped on relocate (2->3)");
        check(store.rev(modA, 0, 1, 64, 1) > r3, "rev bumped on relocate (3->1)");

        // Cross-dim non-cyclic move emits 1 delete at vacated src + 1 upsert at new dst.
        List<Mc264BlockData.SyncDelta> crossDeltas = store.relocateBatch(List.of(
            new Mc264BlockData.Move(0, 2, 64, 1, 7, 100, 70, -50)
        ));
        check(crossDeltas.size() == 2, "cross-dim move emits 1 delete + 1 upsert");
        check(crossDeltas.get(0).dim == 0 && crossDeltas.get(0).data.length == 0, "first delta deletes vacated src");
        check(crossDeltas.get(1).dim == 7 && crossDeltas.get(1).data.length == 1 && crossDeltas.get(1).data[0] == 1,
            "second delta upserts new dst");

        // Unsynced moved entry overwriting a previously synced destination emits a client delete delta.
        long modC = 0xCCCC_0003L;
        store.set(modC, 0, 10, 64, 10, new byte[]{5}, 0);
        store.set(modC, 0, 11, 64, 11, new byte[]{6}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        List<Mc264BlockData.SyncDelta> ovDeltas = store.relocateBatch(List.of(
            new Mc264BlockData.Move(0, 10, 64, 10, 0, 11, 64, 11)
        ));
        check(ovDeltas.size() == 1, "unsynced overwrite of synced dst emits 1 delete delta");
        check(ovDeltas.get(0).ownerModHash == modC && ovDeltas.get(0).x == 11 && ovDeltas.get(0).data.length == 0,
            "overwrite delete delta targets dst with empty payload");
    }

    private static void testBlockDataChunkWatchAndVirtualTrackingSync() {
        Mc264BlockData.Store store = new Mc264BlockData.Store();
        Mc264PosedSpaceRegistry.Registry spaces = new Mc264PosedSpaceRegistry.Registry();
        long modA = 0xAAAA_1001L;

        // Direct chunk (0, cx=6, cz=12): coords [96..111, *, 192..207].
        store.set(modA, 0, 100, 64, 200, new byte[]{1, 2}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        store.set(modA, 0, 101, 64, 200, new byte[]{3}, 0); // unsynced
        store.set(modA, 0, 200, 64, 200, new byte[]{4}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT); // other chunk

        // Source-space entries in dim 99: (5, 65, 5) is inside space [0..15, 60..75, 0..15], (50, 65, 50) is outside.
        store.set(modA, 99, 5, 65, 5, new byte[]{9, 8}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        store.set(modA, 99, 6, 65, 5, new byte[]{7}, 0); // unsynced
        store.set(modA, 99, 50, 65, 50, new byte[]{6}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT); // outside space

        int sid = spaces.upsert(
            1, 0, 0, 99, 0,
            0, 60, 0, 15, 75, 15,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        check(sid != 0, "register posed space overlapping world chunk (0, 6, 12)");

        List<Mc264BlockData.DataEntry> watchEntries = Mc264BlockData.collectSyncedEntriesForChunkWatch(store, spaces, 0, 6, 12);
        check(watchEntries.size() == 2, "chunk watch collects 1 direct synced + 1 virtual posed-space synced entry");
        boolean sawDirect = false;
        boolean sawVirtual = false;
        for (Mc264BlockData.DataEntry e : watchEntries) {
            if (e.dim == 0 && e.x == 100 && e.z == 200) sawDirect = true;
            if (e.dim == 99 && e.x == 5 && e.z == 5) sawVirtual = true;
        }
        check(sawDirect && sawVirtual, "chunk watch includes both direct and virtual-tracked synced entries");

        // Unrelated chunk (0, 0, 0) returns empty list.
        check(Mc264BlockData.collectSyncedEntriesForChunkWatch(store, spaces, 0, 0, 0).isEmpty(),
            "unrelated chunk watch returns empty");

        // Large scaled space bounds (max span 4096 x scale 200) must not overflow chunk comparison.
        Mc264PosedSpaceRegistry.Registry hugeSpaces = new Mc264PosedSpaceRegistry.Registry();
        int hugeSid = hugeSpaces.upsert(
            2, 0, 0, 99, 0,
            0, 60, 0, 4095, 75, 4095,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0,
            0.0f, 0.0f, 0.0f, 1.0f, 200.0f, 0
        );
        check(hugeSid != 0, "register large scaled posed space");
        List<Mc264BlockData.DataEntry> hugeEntries =
            Mc264BlockData.collectSyncedEntriesForChunkWatch(store, hugeSpaces, 0, 6, 12);
        check(hugeEntries.size() == 3, "large scaled space collects direct + both synced src entries without overflow");

        // Empty store fast path returns empty immediately even with null registry.
        Mc264BlockData.Store emptyStore = new Mc264BlockData.Store();
        check(emptyStore.isEmpty(), "empty store isEmpty()");
        check(Mc264BlockData.collectSyncedEntriesForChunkWatch(emptyStore, null, 0, 0, 0).isEmpty(),
            "empty store chunk watch returns empty");
    }

    private static void testBlockDataPersistenceRoundTripAndCorruption() throws IOException {
        Path tmpDir = Files.createTempDirectory("marrow-b4-bd-test-");
        try {
            Mc264BlockData.Store s1 = new Mc264BlockData.Store();
            long modA = 0xCAFE_BABE_0000_0001L;
            long modB = 0xCAFE_BABE_0000_0002L;
            s1.set(modA, 0, -33, 64, 19, new byte[]{1, 2, 3, 4, 5}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
            s1.set(modB, 0, -33, 64, 19, new byte[]{42}, 0);
            s1.set(modA, 5, 4096, 128, -4096, new byte[]{9, 8, 7}, 0);
            long revBefore = s1.rev(modA, 5, 4096, 128, -4096);
            check(s1.saveDirtyDimensions(tmpDir), "saveDirtyDimensions succeeds");
            check(Files.isRegularFile(tmpDir.resolve("marrow").resolve("block_data").resolve("dim_0.mbd1")),
                "dim_0.mbd1 written");
            check(Files.isRegularFile(tmpDir.resolve("marrow").resolve("block_data").resolve("dim_5.mbd1")),
                "dim_5.mbd1 written");

            Mc264BlockData.Store s2 = new Mc264BlockData.Store();
            int loaded = s2.loadAllDimensions(tmpDir);
            check(loaded == 3, "loaded all 3 persisted entries");
            byte[] out = new byte[16];
            check(s2.get(modA, 0, -33, 64, 19, out, 0, 16) == 5L && out[4] == 5, "dim 0 modA restored");
            check(s2.get(modB, 0, -33, 64, 19, out, 0, 16) == 1L && out[0] == 42, "dim 0 modB restored");
            check(s2.get(modA, 5, 4096, 128, -4096, out, 0, 16) == 3L && out[0] == 9, "dim 5 modA restored");
            check(s2.rev(modA, 5, 4096, 128, -4096) == revBefore, "rev preserved across reload");
            // Subsequent write gets strictly higher rev than reloaded max rev.
            s2.set(modA, 5, 4096, 128, -4096, new byte[]{11}, 0);
            check(s2.rev(modA, 5, 4096, 128, -4096) > revBefore, "rev stays monotonic after reload");

            // Removing all entries in dim 5 deletes dim_5.mbd1 on next save.
            s2.removeAt(5, 4096, 128, -4096);
            check(s2.saveDirtyDimensions(tmpDir), "save after clearing dim 5 succeeds");
            check(!Files.exists(tmpDir.resolve("marrow").resolve("block_data").resolve("dim_5.mbd1")),
                "empty dim_5.mbd1 removed");

            // Corrupting CRC-32 causes file to be skipped cleanly, backed up to .corrupt, without throwing.
            Path dim0 = tmpDir.resolve("marrow").resolve("block_data").resolve("dim_0.mbd1");
            byte[] bytes = Files.readAllBytes(dim0);
            bytes[bytes.length - 1] = (byte) (bytes[bytes.length - 1] ^ 0xFF);
            Files.write(dim0, bytes);
            Mc264BlockData.Store s3 = new Mc264BlockData.Store();
            check(s3.loadAllDimensions(tmpDir) == 0 && s3.isEmpty(), "corrupt CRC skipped cleanly");
            check(Files.isRegularFile(tmpDir.resolve("marrow").resolve("block_data").resolve("dim_0.mbd1.corrupt")),
                "corrupt file backed up to .corrupt");
        } finally {
            deleteDir(tmpDir);
        }
    }

    private static void testBlockDataMbs1FrameRoundTrip() {
        Mc264BlockData.clearRemoteClient();
        long modA = 0xDEAD_1234L;
        byte[] frame = Mc264BlockData.encodeMbs1Set(3, 10, 64, -20, modA, 55L, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT, new byte[]{7, 8, 9});
        check(Mc264BlockData.applyRemoteSetFrame(frame), "applyRemoteSetFrame upsert");
        byte[] out = new byte[8];
        check(Mc264BlockData.CLIENT.get(modA, 3, 10, 64, -20, out, 0, 8) == 3L && out[2] == 9, "CLIENT mirror populated");
        check(Mc264BlockData.CLIENT.rev(modA, 3, 10, 64, -20) == 55L, "CLIENT rev preserved");

        // Out-of-range coordinates return false from applyRemoteSetFrame.
        byte[] badCoordFrame = Mc264BlockData.encodeMbs1Set(3, ServerPolicyCodec.BLOCK_RELOCATE_MAX_XZ + 1, 64, 0, modA, 1L, 0, new byte[]{1});
        check(!Mc264BlockData.applyRemoteSetFrame(badCoordFrame), "applyRemoteSetFrame returns false on out-of-range coords");

        // applyRemoteClearAllFrame requires exact 8-byte frame.
        check(!Mc264BlockData.applyRemoteClearAllFrame(new byte[9]), "applyRemoteClearAllFrame rejects non-8-byte frame");
        check(Mc264BlockData.applyRemoteClearAllFrame(new byte[8]), "applyRemoteClearAllFrame accepts 8-byte frame");
        check(Mc264BlockData.CLIENT.isEmpty(), "CLIENT cleared by applyRemoteClearAllFrame");

        // Batched S2C frame round-trip (MBS1_BLOCK_DATA_BATCH).
        Mc264BlockData.Store tmpSrv = new Mc264BlockData.Store();
        tmpSrv.set(modA, 3, 1, 64, 1, new byte[]{10, 11}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        tmpSrv.set(modA, 3, 2, 64, 1, new byte[]{20, 21, 22}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        List<Mc264BlockData.DataEntry> snap = tmpSrv.snapshotSyncedEntriesInChunk(3, 0, 0);
        byte[] batchFrame = Mc264BlockData.encodeMbs1Batch(snap, 0, snap.size());
        check(Mc264BlockData.applyRemoteBatchFrame(batchFrame), "applyRemoteBatchFrame succeeds");
        check(Mc264BlockData.CLIENT.get(modA, 3, 1, 64, 1, out, 0, 8) == 2L && out[0] == 10, "batch entry 1 applied");
        check(Mc264BlockData.CLIENT.get(modA, 3, 2, 64, 1, out, 0, 8) == 3L && out[2] == 22, "batch entry 2 applied");

        byte[] delFrame = Mc264BlockData.encodeMbs1Set(3, 10, 64, -20, modA, 0L, 0, new byte[0]);
        check(Mc264BlockData.applyRemoteSetFrame(delFrame), "applyRemoteSetFrame delete");
        check(Mc264BlockData.CLIENT.get(modA, 3, 10, 64, -20, out, 0, 8) == -1L, "CLIENT entry deleted");
        Mc264BlockData.clearRemoteClient();
    }

    private static void testDeferredRelocateQueueValidationAndDrain() {
        Mc264BlockRelocate.DeferredRelocateQueue q = new Mc264BlockRelocate.DeferredRelocateQueue();
        byte[] e1 = encodeEntry(0, 1, 64, 1, 0, 2, 64, 1, 100L, 1, 0x09);
        byte[] e2 = encodeEntry(0, 2, 64, 1, 0, 1, 64, 1, 200L, 1, 0x09);
        byte[] dupSrc = concat(e1, encodeEntry(0, 1, 64, 1, 0, 9, 64, 1, 0L, 0, 0));
        byte[] dupDst = concat(e1, encodeEntry(0, 9, 64, 1, 0, 2, 64, 1, 0L, 0, 0));
        byte[] badRot = encodeEntry(0, 1, 64, 1, 0, 2, 64, 1, 0L, 4, 0);
        byte[] badPad = encodeEntry(0, 1, 64, 1, 0, 2, 64, 1, 0L, 0, 0);
        badPad[41] = 1;

        check(q.enqueue(1, new byte[0], 0, 0) == 0L, "reject empty batch");
        check(q.enqueue(1, dupSrc, 0, 2) == 0L, "reject duplicate src");
        check(q.enqueue(1, dupDst, 0, 2) == 0L, "reject duplicate dst");
        check(q.enqueue(1, badRot, 0, 1) == 0L, "reject rotYSteps > 3");
        check(q.enqueue(1, badPad, 0, 1) == 0L, "reject non-zero pad0");

        // Per-slot cap (16) rejects 17th batch for slot 9 while allowing slot 10.
        for (int i = 0; i < ServerPolicyCodec.BLOCK_RELOCATE_MAX_PENDING_PER_SLOT; i++) {
            check(q.enqueue(9, e1, 0, 1) > 0L, "per-slot enqueue " + i);
        }
        check(q.enqueue(9, e1, 0, 1) == 0L, "per-slot cap rejects 17th batch for slot 9");
        check(q.enqueue(10, e1, 0, 1) > 0L, "other slot 10 still accepted");
        q.clear();

        byte[] valid = concat(e1, e2);
        long b1 = q.enqueue(1, valid, 0, 2);
        long b2 = q.enqueue(2, e1, 0, 1);
        check(b1 > 0L && b2 > b1 && q.pendingCount() == 2, "monotonic batch IDs queued");
        Mc264BlockRelocate.QueuedBatch first = q.poll();
        check(first != null && first.batchId == b1 && first.count == 2 && first.rotYSteps == 1 && first.flags == 0x09,
            "FIFO poll preserves metadata");
        Mc264BlockRelocate.QueuedBatch second = q.poll();
        check(second != null && second.batchId == b2 && second.count == 1, "second batch polled");
        check(q.isEmpty(), "queue empty after drain");

        // clearSlot(ownerSlot) drops only matching slot's queued batches while preserving others.
        long s1a = q.enqueue(3, e1, 0, 1);
        long s2 = q.enqueue(4, e2, 0, 1);
        long s1b = q.enqueue(3, valid, 0, 2);
        check(s1a > 0L && s2 > 0L && s1b > 0L && q.pendingCount() == 3, "queued 3 batches across slots 3 and 4");
        check(q.clearSlot(3) == 2, "clearSlot(3) drops both slot-3 batches");
        check(q.pendingCount() == 1, "slot-4 batch remains");
        Mc264BlockRelocate.QueuedBatch rem = q.poll();
        check(rem != null && rem.batchId == s2 && rem.ownerSlot == 4, "retained batch belongs to slot 4");
        check(q.isEmpty(), "queue empty after polling retained batch");
    }

    private static void testBackwardsSchemaHashCompat() {
        // Verify relocateBatch purges non-relocating ghost data at overwritten dst and evictChunk bounds client RAM.
        Mc264BlockData.Store ghostStore = new Mc264BlockData.Store();
        check(ghostStore.set(0x1111L, 0, 1, 64, 1, new byte[] { 1, 2 }, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT).ok,
            "seed src owner1");
        check(ghostStore.set(0x2222L, 0, 5, 64, 5, new byte[] { 9, 8 }, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT).ok,
            "seed ghost dst owner2");
        List<Mc264BlockData.SyncDelta> gDeltas = ghostStore.relocateBatch(
            List.of(new Mc264BlockData.Move(0, 1, 64, 1, 0, 5, 64, 5))
        );
        check(ghostStore.rev(0x1111L, 0, 5, 64, 5) > 0L, "owner1 migrated to dst");
        check(ghostStore.rev(0x2222L, 0, 5, 64, 5) == 0L, "overwritten ghost owner2 purged at dst");
        boolean sawGhostDelete = false;
        for (Mc264BlockData.SyncDelta d : gDeltas) {
            if (d.ownerModHash == 0x2222L && d.x == 5 && d.y == 64 && d.z == 5 && d.data.length == 0) {
                sawGhostDelete = true;
            }
        }
        check(sawGhostDelete, "client delete delta emitted for purged ghost owner2");
        check(ghostStore.evictChunk(0, 5 >> 4, 5 >> 4) == 1, "evictChunk removes chunk entries");
        check(ghostStore.isEmpty(), "store empty after evictChunk");

        // Destination chunk capacity pre-check prevents silent data loss when moving into a full chunk.
        Mc264BlockData.Store capStore = new Mc264BlockData.Store();
        long modCap = 0x7777L;
        for (int i = 0; i < ServerPolicyCodec.BLOCK_DATA_MAX_ENTRIES_PER_MOD_PER_CHUNK; i++) {
            int lx = i & 15;
            int lz = (i >> 4) & 15;
            int ly = i >> 8;
            check(capStore.set(modCap, 0, 16 + lx, ly, lz, new byte[]{1}, 0).ok, "fill dst chunk " + i);
        }
        check(capStore.set(modCap, 0, 0, 0, 0, new byte[]{99}, 0).ok, "seed src outside full chunk");
        List<Mc264BlockData.Move> overflowMove = List.of(new Mc264BlockData.Move(0, 0, 0, 0, 0, 16, 100, 0));
        check(!capStore.canRelocateBatch(overflowMove), "canRelocateBatch rejects overflow");
        Mc264BlockData.RelocateOutcome ovOut = capStore.relocateBatchWithRollback(overflowMove);
        check(!ovOut.ok && ovOut.deltas.isEmpty(), "relocateBatchWithRollback rejects without mutating");
        byte[] capOut = new byte[4];
        check(capStore.get(modCap, 0, 0, 0, 0, capOut, 0, 4) == 1L && capOut[0] == 99, "src preserved on cap reject");

        // Rollback restores both moved src and evicted dst atomically.
        Mc264BlockData.Store rbStore = new Mc264BlockData.Store();
        rbStore.set(0x11L, 0, 1, 64, 1, new byte[]{10}, 0);
        rbStore.set(0x22L, 0, 2, 64, 2, new byte[]{20}, 0);
        Mc264BlockData.RelocateOutcome rbOut = rbStore.relocateBatchWithRollback(
            List.of(new Mc264BlockData.Move(0, 1, 64, 1, 0, 2, 64, 2))
        );
        check(rbOut.ok && rbStore.rev(0x11L, 0, 2, 64, 2) > 0L && rbStore.rev(0x22L, 0, 2, 64, 2) == 0L, "moved before rollback");
        rbStore.rollbackRelocate(rbOut);
        check(rbStore.get(0x11L, 0, 1, 64, 1, capOut, 0, 4) == 1L && capOut[0] == 10, "src restored by rollback");
        check(rbStore.get(0x22L, 0, 2, 64, 2, capOut, 0, 4) == 1L && capOut[0] == 20, "evicted dst restored by rollback");
        check(rbStore.rev(0x11L, 0, 2, 64, 2) == 0L, "moved dst removed by rollback");

        // removeAtMatchingRevs removes stale pre-placement entries while preserving data written inside on_block_place.
        Mc264BlockData.Store placeStore = new Mc264BlockData.Store();
        placeStore.set(0x101L, 0, 3, 64, 3, new byte[]{1}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        placeStore.set(0x202L, 0, 3, 64, 3, new byte[]{2}, 0);
        long[] prevRevs = placeStore.snapshotOwnerRevsAt(0, 3, 64, 3);
        check(prevRevs != null && prevRevs.length == 4, "snapshotOwnerRevsAt captured both owners");
        // Simulate on_block_place overwriting owner 0x202 and adding new owner 0x303.
        placeStore.set(0x202L, 0, 3, 64, 3, new byte[]{22}, 0);
        placeStore.set(0x303L, 0, 3, 64, 3, new byte[]{33}, 0);
        List<Mc264BlockData.SyncDelta> placeDeltas = placeStore.removeAtMatchingRevs(0, 3, 64, 3, prevRevs);
        check(placeDeltas.size() == 1 && placeDeltas.get(0).ownerModHash == 0x101L, "only unchanged synced owner emitted delete");
        check(placeStore.rev(0x101L, 0, 3, 64, 3) == 0L, "unchanged pre-existing owner removed on commit");
        check(placeStore.get(0x202L, 0, 3, 64, 3, capOut, 0, 4) == 1L && capOut[0] == 22, "overwritten owner preserved");
        check(placeStore.get(0x303L, 0, 3, 64, 3, capOut, 0, 4) == 1L && capOut[0] == 33, "new owner written in on_block_place preserved");

        // applyRemoteBatchFrame propagates false when any entry is dropped (e.g. invalid ownerModHash == 0).
        Mc264BlockData.CLIENT.clearAll();
        byte[] badBatch = Mc264BlockData.encodeMbs1Batch(
            List.of(new Mc264BlockData.DataEntry(0L, 0, 1, 64, 1, 1L, 0, new byte[]{7})), 0, 1
        );
        check(!Mc264BlockData.applyRemoteBatchFrame(badBatch), "applyRemoteBatchFrame returns false when entry dropped");

        // syncedRev returns 0L for non-synced entries so delete deltas at vacated synced coords are not suppressed.
        Mc264BlockData.Store syncRevStore = new Mc264BlockData.Store();
        syncRevStore.set(0x55L, 0, 4, 64, 4, new byte[]{1}, 0);
        check(syncRevStore.rev(0x55L, 0, 4, 64, 4) > 0L, "non-synced entry has positive rev");
        check(syncRevStore.syncedRev(0x55L, 0, 4, 64, 4) == 0L, "non-synced entry has syncedRev == 0");
        syncRevStore.set(0x55L, 0, 4, 64, 4, new byte[]{2}, ServerPolicyCodec.BLOCK_DATA_FLAG_SYNC_CLIENT);
        check(syncRevStore.syncedRev(0x55L, 0, 4, 64, 4) == syncRevStore.rev(0x55L, 0, 4, 64, 4), "synced entry reports matching syncedRev");

        // Current (1086-op), PR #4220 (1085-op), Branch 4 (1084-op), Branch 3, Branch 2, Branch 1, main, 0.3.29, and 0.3.28 schema hashes must remain loadable.
        check(VersionPolicy.SDK_SCHEMA_HASH == 0x3F443D40B23D632CL, "current canonical schema hash");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0x3F443D40B23D632CL), "current schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xA63AECBAA0AA30F5L), "1085-op schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xFAD9F24E036A4D1FL), "Branch 4 schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xB7B87DDD341AC2F6L), "Branch 3 schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xA9D317B917B14730L), "Branch 2 schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xBB471CFBDF794CACL), "Branch 1 schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xC0A1FC72FDBAD0CEL), "v0.3.31 1067-op schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xD00194369BC0651AL), "prior main 1059-op schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0x9B81E7C2A305F701L), "0.3.29 schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xFF2E53DBCE241E47L), "prior 1057-op schema hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0x8F404B6796D99DF1L), "0.3.28 schema hash compatible");
    }

    private static void deleteDir(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) return;
        try (var stream = Files.walk(dir)) {
            List<Path> paths = stream.sorted((a, b) -> b.compareTo(a)).toList();
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        }
    }
}
