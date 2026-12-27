package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import java.nio.charset.StandardCharsets;

/** Pure compile-only-CP unit tests for {@link Mc264BlockScene}, {@link ClientVfxCodec} 414..418, and {@link MarrowPackResources} grayscale shader. */
public final class Mc264BlockSceneTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkNear(float expected, float actual, float eps, String msg) {
        checks++;
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        try {
            testCodecAndShader();
            testColorAndFitDistance();
            testClipQuadY();
            testChunkedUpsertAndSlotIsolation();
            testScenePatchAndDirtySections();
            testWorldBlockAndUiQueueValidation();
        } finally {
            Mc264BlockScene.reset();
        }
        System.out.println("[Mc264BlockSceneTest] PASS (" + checks + " checks)");
    }

    private static void testCodecAndShader() {
        for (int op = 414; op <= 418; op++) {
            check(ClientVfxCodec.isClientSyncOp(op), "isClientSyncOp " + op);
            check(!ClientVfxCodec.isCommonSyncOp(op), "!isCommonSyncOp " + op);
        }
        check(!ClientVfxCodec.isClientSyncOp(413), "!isClientSyncOp 413");
        check(!ClientVfxCodec.isClientSyncOp(434), "!isClientSyncOp 434");
        check(ClientVfxCodec.isValidWorldBlockFlags(
            ClientVfxCodec.WORLD_BLOCK_FULLBRIGHT | ClientVfxCodec.WORLD_BLOCK_CLIP_UV_ADJUST | ClientVfxCodec.WORLD_BLOCK_GRAYSCALE),
            "valid world block flags");
        check(!ClientVfxCodec.isValidWorldBlockFlags(
            ClientVfxCodec.WORLD_BLOCK_CLIP_UV_ADJUST | ClientVfxCodec.WORLD_BLOCK_CLIP_UV_BOTTOM_UP),
            "mutually exclusive clip flags rejected");
        check(!ClientVfxCodec.isValidWorldBlockFlags(1 << 9), "reserved world block flag rejected");
        check(ClientVfxCodec.isValidBlockSceneScale(0.0f, 1.0f, 256.0f), "scale bounds ok");
        check(!ClientVfxCodec.isValidBlockSceneScale(-0.1f, 1.0f, 1.0f), "negative scale rejected");
        check(!ClientVfxCodec.isValidBlockSceneScale(Float.NaN, 1.0f, 1.0f), "NaN scale rejected");

        String fsh = new String(MarrowPackResources.builtinBlockGrayscaleFsh(), StandardCharsets.UTF_8);
        check(fsh.contains("0.299, 0.587, 0.114"), "grayscale shader uses Rec.601 luma");
        check(fsh.contains("ColorModulator"), "grayscale shader multiplies ColorModulator");
        check(MarrowPackResources.matchesBuiltinGrayscalePrefix("shaders"), "prefix shaders matches");
        check(MarrowPackResources.matchesBuiltinGrayscalePrefix("shaders/core"), "prefix shaders/core matches");
        check(!MarrowPackResources.matchesBuiltinGrayscalePrefix("textures"), "prefix textures rejected");
    }

    private static void testColorAndFitDistance() {
        check(Mc264BlockScene.multiplyColor(0xFFFFFFFF, 255, 0xFFFFFFFF) == 0xFFFFFFFF, "identity color");
        check(Mc264BlockScene.multiplyColor(0xFFFFFFFF, 255, 0xFF000080) == 0x80FF0000, "red half-alpha RGBA->ARGB");
        int shaded = Mc264BlockScene.multiplyColor(0xFFFFFFFF, 128, 0xFFFFFFFF);
        check(((shaded >>> 24) & 0xFF) == 255 && ((shaded >>> 16) & 0xFF) == 128, "brightness scales RGB only");

        float dSq = Mc264BlockScene.computeFitDistance(2.0f, 100, 100, 1.0f);
        float dNarrow = Mc264BlockScene.computeFitDistance(2.0f, 50, 100, 1.0f);
        float dZoom = Mc264BlockScene.computeFitDistance(2.0f, 100, 100, 2.0f);
        check(dNarrow > dSq, "narrow rect backs camera out to fit sphere");
        checkNear(dSq * 0.5f, dZoom, 1e-4f, "zoom 2x halves camera distance");
    }

    private static void testClipQuadY() {
        float[] side = {
            0, 0, 0, 0, 1, 255, 255, 255, 255,
            1, 0, 0, 1, 1, 255, 255, 255, 255,
            1, 1, 0, 1, 0, 255, 255, 255, 255,
            0, 1, 0, 0, 0, 255, 255, 255, 255,
        };
        float[] out = new float[72];

        int nGrow = Mc264BlockScene.clipQuadY(side, 0.0f, 0.5f, 1, false, out);
        check(nGrow == 1, "GROWUP emits 1 quad");
        float minY = 9, maxY = -9, minV = 9, maxV = -9;
        for (int i = 0; i < 4; i++) {
            minY = Math.min(minY, out[i * 9 + 1]);
            maxY = Math.max(maxY, out[i * 9 + 1]);
            minV = Math.min(minV, out[i * 9 + 4]);
            maxV = Math.max(maxV, out[i * 9 + 4]);
        }
        checkNear(0.0f, minY, 1e-4f, "GROWUP minY");
        checkNear(0.5f, maxY, 1e-4f, "GROWUP maxY");
        checkNear(0.5f, minV, 1e-4f, "GROWUP minV (mid texture)");
        checkNear(1.0f, maxV, 1e-4f, "GROWUP maxV (bottom texture)");

        int nRise = Mc264BlockScene.clipQuadY(side, 0.0f, 0.5f, 2, false, out);
        check(nRise == 1, "RISEUP emits 1 quad");
        minY = 9; maxY = -9; minV = 9; maxV = -9;
        for (int i = 0; i < 4; i++) {
            minY = Math.min(minY, out[i * 9 + 1]);
            maxY = Math.max(maxY, out[i * 9 + 1]);
            minV = Math.min(minV, out[i * 9 + 4]);
            maxV = Math.max(maxV, out[i * 9 + 4]);
        }
        checkNear(0.0f, minY, 1e-4f, "RISEUP minY");
        checkNear(0.5f, maxY, 1e-4f, "RISEUP maxY");
        checkNear(0.0f, minV, 1e-4f, "RISEUP minV (top texture)");
        checkNear(0.5f, maxV, 1e-4f, "RISEUP maxV (mid texture)");

        float[] top = {
            0, 1, 0, 0, 0, 255, 255, 255, 255,
            0, 1, 1, 0, 1, 255, 255, 255, 255,
            1, 1, 1, 1, 1, 255, 255, 255, 255,
            1, 1, 0, 1, 0, 255, 255, 255, 255,
        };
        check(Mc264BlockScene.clipQuadY(top, 0.0f, 0.5f, 1, true, out) == 1, "GROWUP caps UP face");
        checkNear(0.5f, out[1], 1e-4f, "GROWUP UP face clamped to 0.5");
        check(Mc264BlockScene.clipQuadY(top, 0.0f, 0.5f, 1, false, out) == 0, "GROWUP drops non-UP face above max");
        check(Mc264BlockScene.clipQuadY(top, 0.0f, 0.5f, 2, true, out) == 1, "RISEUP keeps UP face");
        checkNear(0.5f, out[1], 1e-4f, "RISEUP UP face shifted to 0.5");
        check(Mc264BlockScene.clipQuadY(side, 0.5f, 0.5f, 1, false, out) == 0, "zero-height clip dropped");
    }

    private static boolean upsertChunk(int slot, int sceneId, int flags, int total, int offset, int chunk, int stateId) {
        byte[] in = new byte[24 + chunk * 16];
        HostCallCodec.putLe32(in, 0, slot);
        HostCallCodec.putLe32(in, 4, sceneId);
        HostCallCodec.putLe32(in, 8, flags);
        HostCallCodec.putLe32(in, 12, total);
        HostCallCodec.putLe32(in, 16, offset);
        HostCallCodec.putLe32(in, 20, chunk);
        for (int i = 0; i < chunk; i++) {
            int o = 24 + i * 16;
            HostCallCodec.putLe32(in, o + 8, stateId);
            HostCallCodec.putLe32(in, o + 12, 0xFFFFFFFF);
        }
        byte[] out = new byte[1];
        int rc = Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT, in, in.length, out, 1);
        return rc == 1 && out[0] == 1;
    }

    private static void testChunkedUpsertAndSlotIsolation() {
        Mc264BlockScene.reset();
        int total = ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS;
        int sent = 0;
        while (sent < total) {
            int cn = Math.min(16_384, total - sent);
            check(upsertChunk(1, 10, ClientVfxCodec.SCENE_CULL_NEIGHBORS, total, sent, cn, 1), "chunk at " + sent);
            sent += cn;
        }
        check(Mc264BlockScene.retainedSceneCount() == 1, "1 scene committed");
        check(Mc264BlockScene.retainedTotalBlocks() == 100_000, "100k blocks retained");
        check(!upsertChunk(1, 10, ClientVfxCodec.SCENE_APPEND, 1, 0, 1, 1), "100,001 rejected");
        check(!upsertChunk(1, 11, 0, 20, 5, 5, 1), "out-of-order chunk rejected");
        check(upsertChunk(2, 10, 0, 4, 0, 4, 2), "slot 2 scene 10 ok");
        check(Mc264BlockScene.retainedTotalBlocks() == 100_004, "100,004 total");
        check(Mc264BlockScene.clearSlot(1) == 1, "clearSlot(1) removes 1");
        check(Mc264BlockScene.retainedSceneCount() == 1 && Mc264BlockScene.retainedTotalBlocks() == 4, "slot 2 preserved");
        byte[] freeReq = new byte[8];
        HostCallCodec.putLe32(freeReq, 0, 2);
        HostCallCodec.putLe32(freeReq, 4, 0);
        byte[] out = new byte[1];
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_FREE, freeReq, 8, out, 1) == 1 && out[0] == 1, "free(0) ok");
        check(Mc264BlockScene.retainedSceneCount() == 0 && Mc264BlockScene.retainedTotalBlocks() == 0, "all freed");
    }

    private static boolean upsertBlocks(int slot, int sceneId, int flags, int[][] entries) {
        int total = entries.length;
        if (total == 0) {
            return upsertChunk(slot, sceneId, flags, 0, 0, 0, 0);
        }
        int sent = 0;
        while (sent < total) {
            int cn = Math.min(16_384, total - sent);
            byte[] in = new byte[24 + cn * 16];
            HostCallCodec.putLe32(in, 0, slot);
            HostCallCodec.putLe32(in, 4, sceneId);
            HostCallCodec.putLe32(in, 8, flags);
            HostCallCodec.putLe32(in, 12, total);
            HostCallCodec.putLe32(in, 16, sent);
            HostCallCodec.putLe32(in, 20, cn);
            for (int i = 0; i < cn; i++) {
                int[] e = entries[sent + i];
                int o = 24 + i * 16;
                in[o] = (byte) e[0];
                in[o + 1] = (byte) (e[0] >>> 8);
                in[o + 2] = (byte) e[1];
                in[o + 3] = (byte) (e[1] >>> 8);
                in[o + 4] = (byte) e[2];
                in[o + 5] = (byte) (e[2] >>> 8);
                HostCallCodec.putLe32(in, o + 8, e[3]);
                HostCallCodec.putLe32(in, o + 12, e.length > 4 ? e[4] : 0xFFFFFFFF);
            }
            byte[] out = new byte[1];
            int rc = Mc264BlockScene.handleSyncCallUncheckedThread(
                ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT, in, in.length, out, 1);
            if (rc != 1 || out[0] != 1) return false;
            sent += cn;
        }
        return true;
    }

    private static boolean containsKey(long[] keys, long target) {
        for (long k : keys) {
            if (k == target) return true;
        }
        return false;
    }

    private static void testScenePatchAndDirtySections() {
        Mc264BlockScene.reset();
        check(ClientVfxCodec.SCENE_PATCH == (1 << 5), "SCENE_PATCH is bit 5");
        check(ClientVfxCodec.isValidSceneUpsertFlags(ClientVfxCodec.SCENE_PATCH), "SCENE_PATCH valid");
        check(!ClientVfxCodec.isValidSceneUpsertFlags(ClientVfxCodec.SCENE_PATCH | ClientVfxCodec.SCENE_APPEND),
            "SCENE_PATCH | SCENE_APPEND rejected");
        check(!ClientVfxCodec.isValidSceneUpsertFlags(1 << 6), "unknown bit 6 rejected");

        // Unknown scene rejected (both empty and non-empty).
        check(!upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH, new int[0][]), "empty patch on unknown scene rejected");
        check(!upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH, new int[][] { { 0, 0, 0, 5 } }),
            "patch on unknown scene rejected");

        int initFlags = ClientVfxCodec.SCENE_CULL_NEIGHBORS | ClientVfxCodec.SCENE_AMBIENT_OCCLUSION;
        check(upsertBlocks(1, 42, initFlags, new int[][] {
            { 5, 5, 5, 10, 0xFFFFFFFF },
            { 0, 0, 0, 11, 0xFFFFFFFF },
            { 15, 8, -1, 12, 0xFFFFFFFF },
        }), "initial upsert");
        check(Mc264BlockScene.sceneAllSectionsDirty(1, 42), "initial upsert marks all sections dirty");
        Mc264BlockScene.drainDirtySections(1, 42);
        Mc264BlockScene.clearScenePreviewDirtyForTest(1, 42);
        long rev0 = Mc264BlockScene.sceneRevision(1, 42);

        // Wrong slot, APPEND+PATCH, and unknown flag bits leave scene untouched.
        check(!upsertBlocks(2, 42, ClientVfxCodec.SCENE_PATCH, new int[][] { { 5, 5, 5, 99 } }), "wrong slot rejected");
        check(!upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH | ClientVfxCodec.SCENE_APPEND,
            new int[][] { { 5, 5, 5, 99 } }), "PATCH|APPEND rejected");
        check(!upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH | (1 << 6),
            new int[][] { { 5, 5, 5, 99 } }), "PATCH|unknown rejected");
        check(Mc264BlockScene.sceneRevision(1, 42) == rev0, "rejected patches do not bump revision");

        // Empty patch and removing an absent block are no-ops.
        check(upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH, new int[0][]), "empty patch ok");
        check(upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH, new int[][] { { 9, 9, 9, 0 } }), "remove absent ok");
        check(Mc264BlockScene.sceneRevision(1, 42) == rev0, "no-op patches do not bump revision");
        check(!Mc264BlockScene.scenePreviewDirty(1, 42), "no-op patch keeps preview clean");
        check(Mc264BlockScene.drainDirtySections(1, 42).length == 0, "no-op patch dirties 0 sections");

        // Interior replace dirties only its own section and preserves stored flags.
        check(upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH | ClientVfxCodec.SCENE_NO_FLUID,
            new int[][] { { 5, 5, 5, 20, 0x112233FF } }), "interior replace");
        check(Mc264BlockScene.sceneFlags(1, 42) == initFlags, "stored flags preserved on patch");
        check(Mc264BlockScene.sceneBlockCount(1, 42) == 3, "count unchanged on replace");
        check(Mc264BlockScene.sceneBlockState(1, 42, 5, 5, 5) == 20, "state replaced");
        check(Mc264BlockScene.sceneBlockTint(1, 42, 5, 5, 5) == 0x112233FF, "tint replaced");
        check(Mc264BlockScene.scenePreviewDirty(1, 42), "preview marked dirty on replace");
        check(!Mc264BlockScene.sceneAllSectionsDirty(1, 42), "patch does not set allSectionsDirty");
        long[] dInterior = Mc264BlockScene.drainDirtySections(1, 42);
        check(dInterior.length == 1 && dInterior[0] == Mc264BlockScene.packSectionKey(0, 0, 0),
            "interior block dirties only (0,0,0)");

        // Corner (0,0,0) removal dirties (0,0,0) and 3 negative face neighbors.
        check(upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH, new int[][] { { 0, 0, 0, 0 } }), "remove corner");
        check(Mc264BlockScene.sceneBlockCount(1, 42) == 2, "count decremented");
        check(Mc264BlockScene.sceneBlockState(1, 42, 0, 0, 0) == 0, "corner removed");
        long[] dCorner = Mc264BlockScene.drainDirtySections(1, 42);
        check(dCorner.length == 4
            && containsKey(dCorner, Mc264BlockScene.packSectionKey(0, 0, 0))
            && containsKey(dCorner, Mc264BlockScene.packSectionKey(-1, 0, 0))
            && containsKey(dCorner, Mc264BlockScene.packSectionKey(0, -1, 0))
            && containsKey(dCorner, Mc264BlockScene.packSectionKey(0, 0, -1)),
            "corner (0,0,0) dirties self + 3 negative neighbors");

        // Boundary (15, 8, -1) is in section (0, 0, -1) with local (15, 8, 15).
        check(upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH, new int[][] { { 15, 8, -1, 33 } }), "replace boundary");
        long[] dEdge = Mc264BlockScene.drainDirtySections(1, 42);
        check(dEdge.length == 3
            && containsKey(dEdge, Mc264BlockScene.packSectionKey(0, 0, -1))
            && containsKey(dEdge, Mc264BlockScene.packSectionKey(1, 0, -1))
            && containsKey(dEdge, Mc264BlockScene.packSectionKey(0, 0, 0)),
            "boundary (15,8,-1) dirties (0,0,-1), (1,0,-1), (0,0,0)");
        long packedNeg = Mc264BlockScene.packSectionKey(-2049, 0, 2048);
        check(Mc264BlockScene.unpackSectionX(packedNeg) == -2049
            && Mc264BlockScene.unpackSectionY(packedNeg) == 0
            && Mc264BlockScene.unpackSectionZ(packedNeg) == 2048, "section key unpack round-trip");

        // Duplicate (x,y,z) in same patch: last-write-wins (add->remove, replace->replace, remove->add).
        check(upsertBlocks(1, 42, ClientVfxCodec.SCENE_PATCH, new int[][] {
            { 7, 7, 7, 50 },
            { 7, 7, 7, 0 },
            { 5, 5, 5, 0 },
            { 5, 5, 5, 77 },
            { 8, 8, 8, 60 },
            { 8, 8, 8, 61 },
        }), "duplicate coords patch");
        check(Mc264BlockScene.sceneBlockCount(1, 42) == 3, "net count after dedup patch");
        check(Mc264BlockScene.sceneBlockState(1, 42, 7, 7, 7) == 0, "add then remove absent");
        check(Mc264BlockScene.sceneBlockState(1, 42, 5, 5, 5) == 77, "remove then add keeps last");
        check(Mc264BlockScene.sceneBlockState(1, 42, 8, 8, 8) == 61, "add then replace keeps last");

        // Prior duplicate coords from SCENE_APPEND are collapsed/removed cleanly.
        check(upsertBlocks(1, 43, 0, new int[][] { { 1, 2, 3, 10 }, { 1, 2, 3, 11 }, { 4, 5, 6, 12 } }), "dup scene");
        check(upsertBlocks(1, 43, ClientVfxCodec.SCENE_PATCH, new int[][] { { 1, 2, 3, 0 } }), "remove all dups");
        check(Mc264BlockScene.sceneBlockCount(1, 43) == 1
            && Mc264BlockScene.sceneBlockState(1, 43, 1, 2, 3) == 0
            && Mc264BlockScene.sceneBlockState(1, 43, 4, 5, 6) == 12, "dup coord fully removed");

        // Full 100,000-block scene: net-neutral replace+remove+add succeeds; net +1 fails without mutation.
        Mc264BlockScene.reset();
        int max = ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS;
        int[][] full = new int[max][4];
        for (int i = 0; i < max; i++) {
            full[i][0] = i % 100;
            full[i][1] = (i / 100) % 100;
            full[i][2] = i / 10_000;
            full[i][3] = 1;
        }
        check(upsertBlocks(1, 99, ClientVfxCodec.SCENE_CULL_NEIGHBORS, full), "upsert full 100k distinct");
        long revFull = Mc264BlockScene.sceneRevision(1, 99);
        check(!upsertBlocks(1, 99, ClientVfxCodec.SCENE_PATCH, new int[][] {
            { 0, 0, 0, 2 },
            { 200, 0, 0, 3 },
        }), "full scene net +1 rejected");
        check(Mc264BlockScene.sceneBlockCount(1, 99) == max
            && Mc264BlockScene.retainedTotalBlocks() == max
            && Mc264BlockScene.sceneBlockState(1, 99, 0, 0, 0) == 1
            && Mc264BlockScene.sceneBlockState(1, 99, 200, 0, 0) == 0
            && Mc264BlockScene.sceneRevision(1, 99) == revFull, "rejected overflow patch does not mutate");
        check(upsertBlocks(1, 99, ClientVfxCodec.SCENE_PATCH, new int[][] {
            { 0, 0, 0, 2 },
            { 1, 0, 0, 0 },
            { 200, 0, 0, 3 },
        }), "full scene replace+remove+add (net 0) accepted");
        check(Mc264BlockScene.sceneBlockCount(1, 99) == max
            && Mc264BlockScene.retainedTotalBlocks() == max
            && Mc264BlockScene.sceneBlockState(1, 99, 0, 0, 0) == 2
            && Mc264BlockScene.sceneBlockState(1, 99, 1, 0, 0) == 0
            && Mc264BlockScene.sceneBlockState(1, 99, 200, 0, 0) == 3, "net-0 patch applied atomically");

        // Multi-chunk patch (> 16,384 entries) replacing 20,000 existing blocks on a full 100k scene.
        int[][] bigPatch = new int[20_000][4];
        for (int i = 0; i < 20_000; i++) {
            int idx = 10_000 + i;
            bigPatch[i][0] = idx % 100;
            bigPatch[i][1] = (idx / 100) % 100;
            bigPatch[i][2] = idx / 10_000;
            bigPatch[i][3] = 7;
        }
        check(upsertBlocks(1, 99, ClientVfxCodec.SCENE_PATCH, bigPatch), "multi-chunk 20k patch on full scene");
        check(Mc264BlockScene.sceneBlockCount(1, 99) == max
            && Mc264BlockScene.sceneBlockState(1, 99, 0, 0, 1) == 7, "multi-chunk patch replaced blocks");
    }

    private static void testWorldBlockAndUiQueueValidation() {
        Mc264BlockScene.reset();
        byte[] wb = new byte[8 + 60];
        HostCallCodec.putLe32(wb, 0, 3);
        HostCallCodec.putLe32(wb, 4, 1);
        HostCallCodec.putLe64(wb, 8, Double.doubleToRawLongBits(1.0));
        HostCallCodec.putLe64(wb, 16, Double.doubleToRawLongBits(64.0));
        HostCallCodec.putLe64(wb, 24, Double.doubleToRawLongBits(2.0));
        HostCallCodec.putLe32(wb, 32, 1);
        HostCallCodec.putLe32(wb, 36, Float.floatToRawIntBits(1.0f));
        HostCallCodec.putLe32(wb, 40, Float.floatToRawIntBits(1.0f));
        HostCallCodec.putLe32(wb, 44, Float.floatToRawIntBits(1.0f));
        HostCallCodec.putLe32(wb, 48, 0xFFFFFF80);
        HostCallCodec.putLe32(wb, 52, Float.floatToRawIntBits(0.0f));
        HostCallCodec.putLe32(wb, 56, Float.floatToRawIntBits(0.6f));
        wb[61] = 15;
        wb[62] = 15;
        wb[64] = (byte) ClientVfxCodec.WORLD_BLOCK_CLIP_UV_ADJUST;
        byte[] out4 = new byte[4];
        int rc = Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_WORLD_BLOCK_DRAW, wb, wb.length, out4, 4);
        check(rc == 4 && HostCallCodec.getLe32(out4, 0) == 1, "world_block_draw accepts 1");
        check(Mc264BlockScene.hasPendingWorldDraws(), "hasPendingWorldDraws true");
        Mc264BlockScene.clearSlot(3);
        check(!Mc264BlockScene.hasPendingWorldDraws(), "clearSlot drops queued world blocks");

        byte[] ui = new byte[64];
        HostCallCodec.putLe32(ui, 0, 3);
        HostCallCodec.putLe32(ui, 4, 9);
        HostCallCodec.putLe32(ui, 8, ClientVfxCodec.UI_SCENE_GRAYSCALE);
        HostCallCodec.putLe32(ui, 20, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(ui, 24, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(ui, 44, Float.floatToRawIntBits(1.0f));
        HostCallCodec.putLe32(ui, 56, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(ui, 60, Float.floatToRawIntBits(128.0f));
        byte[] out1 = new byte[1];
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, ui, 64, out1, 1) == 1 && out1[0] == 0, "ui scene missing rejected");
        check(upsertChunk(3, 9, 0, 1, 0, 1, 1), "upsert scene 9");
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, ui, 64, out1, 1) == 1 && out1[0] == 1, "ui scene accepted");
        check(Mc264BlockScene.hasPendingUiScenes(), "hasPendingUiScenes true");
        Mc264BlockScene.endFrame();
        check(!Mc264BlockScene.hasPendingUiScenes(), "endFrame clears ui scenes");
    }
}