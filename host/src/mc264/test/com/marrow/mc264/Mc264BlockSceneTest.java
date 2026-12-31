package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerPolicyCodec;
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
            testPosedScenesHomeMathAndShaderRewrite();
            testBloodstreamPosedLooksAndShadowCache();
            testWorldBlockAndUiQueueValidation();
            testUiSceneScreenshotGuards4124();
            testMovingBlockColliders();
            testBlockColliderRegressions2188To2193();
            testBlockColliderClimbable2197();
            testBlockColliderRaycast();
            testBlockColliderFootsteps2198();
            testBlockColliderProjectiles2196();
            testBlockColliderCompressions2199();
            testBlockColliderTiltedSlopes2275();
            testBlockColliderAirborneCarry2276();
            testSceneAppendGrowth3147();
            testSortQuadsBackToFront3148();
            testBoundsFaceCounts3151();
            testGeometryRevisionTintOnly3162();
            testIncrementalPosedDelta3163();
            testSectionNativeStorageAndScale();
            testReviewRegressions();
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
        check(!ClientVfxCodec.isClientSyncOp(460), "!isClientSyncOp 460");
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
            int idx = offset + i;
            int x = idx % 100;
            int y = (idx / 100) % 100;
            int z = idx / 10_000;
            in[o] = (byte) x;
            in[o + 1] = (byte) (x >>> 8);
            in[o + 2] = (byte) y;
            in[o + 3] = (byte) (y >>> 8);
            in[o + 4] = (byte) z;
            in[o + 5] = (byte) (z >>> 8);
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
        check(Mc264BlockScene.retainedTotalBlocks() == total, "max blocks retained");
        check(!upsertBlocks(1, 10, ClientVfxCodec.SCENE_APPEND, new int[][] { { 200, 0, 0, 1 } }), "max+1 rejected");
        check(!upsertChunk(1, 11, 0, 20, 5, 5, 1), "out-of-order chunk rejected");
        check(upsertChunk(2, 10, 0, 4, 0, 4, 2), "slot 2 scene 10 ok");
        check(Mc264BlockScene.retainedTotalBlocks() == total + 4, "total+4");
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

        // Full BLOCK_SCENE_MAX_BLOCKS scene: net-neutral replace+remove+add succeeds; net +1 fails without mutation.
        Mc264BlockScene.reset();
        int max = ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS;
        int[][] full = new int[max][4];
        for (int i = 0; i < max; i++) {
            full[i][0] = i % 100;
            full[i][1] = (i / 100) % 100;
            full[i][2] = i / 10_000;
            full[i][3] = 1;
        }
        check(upsertBlocks(1, 99, ClientVfxCodec.SCENE_CULL_NEIGHBORS, full), "upsert full max distinct");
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

        // Multi-chunk patch (> 16,384 entries) replacing 20,000 existing blocks on a full max scene.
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

    private static boolean setHome(int slot, int sceneId, int x, int y, int z) {
        byte[] in = new byte[ClientVfxCodec.BLOCK_SCENE_HOME_SYNC_BYTES];
        HostCallCodec.putLe32(in, 0, slot);
        HostCallCodec.putLe32(in, 4, sceneId);
        HostCallCodec.putLe32(in, 8, x);
        HostCallCodec.putLe32(in, 12, y);
        HostCallCodec.putLe32(in, 16, z);
        byte[] out = new byte[1];
        int rc = Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_HOME, in, in.length, out, 1);
        return rc == 1 && out[0] == 1;
    }

    private static void encodePose(
        byte[] buf, int o, int sceneId, int flags,
        double x, double y, double z,
        float qx, float qy, float qz, float qw,
        float scale, int tint, int instance, long anchor
    ) {
        HostCallCodec.putLe32(buf, o, sceneId);
        HostCallCodec.putLe32(buf, o + 4, flags);
        HostCallCodec.putLe64(buf, o + 8, Double.doubleToRawLongBits(x));
        HostCallCodec.putLe64(buf, o + 16, Double.doubleToRawLongBits(y));
        HostCallCodec.putLe64(buf, o + 24, Double.doubleToRawLongBits(z));
        HostCallCodec.putLe32(buf, o + 32, 0);
        HostCallCodec.putLe32(buf, o + 36, 0);
        HostCallCodec.putLe32(buf, o + 40, 0);
        HostCallCodec.putLe32(buf, o + 44, Float.floatToRawIntBits(qx));
        HostCallCodec.putLe32(buf, o + 48, Float.floatToRawIntBits(qy));
        HostCallCodec.putLe32(buf, o + 52, Float.floatToRawIntBits(qz));
        HostCallCodec.putLe32(buf, o + 56, Float.floatToRawIntBits(qw));
        HostCallCodec.putLe32(buf, o + 60, Float.floatToRawIntBits(scale));
        HostCallCodec.putLe32(buf, o + 64, tint);
        HostCallCodec.putLe32(buf, o + 68, instance);
        HostCallCodec.putLe64(buf, o + 72, anchor);
    }

    private static void testPosedScenesHomeMathAndShaderRewrite() {
        Mc264BlockScene.reset();
        Mc264PosedBlockScene.setTerrainVshOverriddenForTest(false);
        try {
            check(ClientVfxCodec.BLOCK_SCENE_MAX_PER_SLOT == 1024, "1024 scenes/slot");
            check(ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_SCENES == 4096, "4096 total scenes");
            check(ClientVfxCodec.BLOCK_SCENE_MAX_POSED_PER_FRAME == 4096, "4096 posed/frame");
            check(ClientVfxCodec.isClientSyncOp(435) && ClientVfxCodec.isClientSyncOp(436), "435/436 client sync ops");
            check(!ClientVfxCodec.isCommonSyncOp(435) && !ClientVfxCodec.isCommonSyncOp(436), "435/436 not common");

            // Flag & quaternion validation.
            check(ClientVfxCodec.isValidScenePoseFlags(
                ClientVfxCodec.SCENE_POSE_PREPARE | ClientVfxCodec.SCENE_POSE_NO_SHADOW, 0L), "prepare|no_shadow ok");
            check(ClientVfxCodec.isValidScenePoseFlags(
                ClientVfxCodec.SCENE_POSE_ANCHORED | ClientVfxCodec.SCENE_POSE_ANCHOR_TURN, (1L << 32) | 5L), "anchored+turn ok");
            check(ClientVfxCodec.isValidScenePoseFlags(ClientVfxCodec.SCENE_POSE_NO_BLOCK_ENTITIES, 0L), "no_block_entities bit 4 ok");
            check(!ClientVfxCodec.isValidScenePoseFlags(1 << 5, 0L), "reserved bit 5 rejected");
            check(!ClientVfxCodec.isValidScenePoseFlags(1 << 6, 0L), "reserved bit 6 rejected");
            check(ClientVfxCodec.isClientSyncOp(441) && !ClientVfxCodec.isCommonSyncOp(441), "441 client sync op");
            check(Mc264BlockScene.syncBlockSceneBlockEntity(null, new byte[19], 19, new byte[1], 1) == -1, "scene BE short hdr");
            byte[] beOut = new byte[1];
            byte[] beUnknown = new byte[20];
            HostCallCodec.putLe32(beUnknown, 0, 1);
            HostCallCodec.putLe32(beUnknown, 4, 999);
            check(Mc264BlockScene.syncBlockSceneBlockEntity(null, beUnknown, 20, beOut, 1) == 1 && beOut[0] == 0, "scene BE unknown scene");
            check(!ClientVfxCodec.isValidScenePoseFlags(ClientVfxCodec.SCENE_POSE_ANCHOR_TURN, (1L << 32) | 5L),
                "anchor_turn without anchored rejected");
            check(!ClientVfxCodec.isValidScenePoseFlags(ClientVfxCodec.SCENE_POSE_ANCHORED, 0L),
                "anchored with null entity rejected");
            check(ClientVfxCodec.isValidUnitQuaternion(0f, 0f, 0f, 1f), "identity quat ok");
            check(ClientVfxCodec.isValidUnitQuaternion(0f, 0.70710677f, 0f, 0.70710677f), "90-deg quat ok");
            check(!ClientVfxCodec.isValidUnitQuaternion(0f, 0f, 0f, 1.02f), "non-unit quat rejected");
            check(!ClientVfxCodec.isValidUnitQuaternion(0f, 0f, 0f, 0f), "zero quat rejected");
            check(!ClientVfxCodec.isValidUnitQuaternion(Float.NaN, 0f, 0f, 1f), "NaN quat rejected");
            check(!ClientVfxCodec.isValidUnitQuaternion(Float.MAX_VALUE, 0f, 0f, 0f), "huge quat rejected");

            // block_scene_home rounding, dirtying, and lifecycle.
            check(Mc264PosedBlockScene.floorTo16(-1) == -16 && Mc264PosedBlockScene.floorTo16(17) == 16
                && Mc264PosedBlockScene.floorTo16(Integer.MIN_VALUE) == Integer.MIN_VALUE, "floorTo16");
            check(!setHome(1, 7, 0, 0, 0), "home on unknown scene rejected");
            check(upsertBlocks(1, 7, 0, new int[][] { { 0, 0, 0, 1 } }), "upsert scene 7");
            Mc264BlockScene.drainDirtySections(1, 7);
            long r0 = Mc264BlockScene.sceneRevision(1, 7);
            check(!setHome(2, 7, 0, 0, 0), "home on wrong slot rejected");
            check(setHome(1, 7, -1, 65, 17), "setHome ok");
            int[] h = Mc264BlockScene.sceneHome(1, 7);
            check(h != null && h[0] == -16 && h[1] == 64 && h[2] == 16, "home rounded down to 16");
            check(Mc264BlockScene.sceneAllSectionsDirty(1, 7) && Mc264BlockScene.sceneRevision(1, 7) == r0 + 1,
                "home change dirties all sections");
            Mc264BlockScene.drainDirtySections(1, 7);
            check(setHome(1, 7, -16, 64, 16), "same rounded home ok");
            check(!Mc264BlockScene.sceneAllSectionsDirty(1, 7) && Mc264BlockScene.sceneRevision(1, 7) == r0 + 1,
                "same rounded home is idempotent");
            check(upsertBlocks(1, 7, ClientVfxCodec.SCENE_PATCH, new int[][] { { 1, 0, 0, 2 } }), "patch scene 7");
            check(Mc264BlockScene.sceneHome(1, 7) != null, "patch preserves home");
            check(upsertBlocks(1, 7, 0, new int[][] { { 0, 0, 0, 3 } }), "replace scene 7");
            check(Mc264BlockScene.sceneHome(1, 7) == null, "full replace clears home");

            // Empty scene is immediately ready; non-empty unbaked scene queues and returns 0; invalid skipped.
            check(upsertBlocks(1, 8, 0, new int[0][]), "upsert empty scene 8");
            byte[] req = new byte[8 + 4 * 80];
            HostCallCodec.putLe32(req, 0, 1);
            HostCallCodec.putLe32(req, 4, 4);
            encodePose(req, 8, 8, 0, 0, 64, 0, 0, 0, 0, 1, 1f, 0xFFFFFFFF, 1, 0L);          // valid empty -> ready
            encodePose(req, 88, 7, 0, 0, 64, 0, 0, 0, 0, 1, 1f, 0xFFFFFFFF, 2, 0L);         // valid non-empty -> queued
            encodePose(req, 168, 7, 0, 0, 64, 0, 0, 0, 0, 2f, 1f, 0xFFFFFFFF, 3, 0L);       // bad quat -> skipped
            encodePose(req, 248, 999, 0, 0, 64, 0, 0, 0, 0, 1, 1f, 0xFFFFFFFF, 4, 0L);      // unknown scene -> skipped
            byte[] out4 = new byte[4];
            int rc = Mc264BlockScene.handleSyncCallUncheckedThread(
                ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED, req, req.length, out4, 4);
            check(rc == 4 && HostCallCodec.getLe32(out4, 0) == 1, "1 ready (empty scene)");
            check(Mc264PosedBlockScene.queuedPoseCount() == 2 && Mc264PosedBlockScene.hasActivePoses, "2 valid poses queued");

            // Resource-pack override returns 0 and queues nothing.
            Mc264PosedBlockScene.endFrame();
            check(Mc264PosedBlockScene.queuedPoseCount() == 0 && !Mc264PosedBlockScene.hasActivePoses, "endFrame clears poses");
            Mc264PosedBlockScene.setTerrainVshOverriddenForTest(true);
            rc = Mc264BlockScene.handleSyncCallUncheckedThread(
                ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED, req, req.length, out4, 4);
            check(rc == 4 && HostCallCodec.getLe32(out4, 0) == 0 && Mc264PosedBlockScene.queuedPoseCount() == 0,
                "overridden terrain.vsh returns 0");
            Mc264PosedBlockScene.setTerrainVshOverriddenForTest(false);

            // 4096/frame cap across slots + clearSlot cleanup.
            check(upsertBlocks(2, 8, 0, new int[0][]), "slot 2 empty scene 8");
            byte[] big = new byte[8 + 4096 * 80];
            HostCallCodec.putLe32(big, 0, 1);
            HostCallCodec.putLe32(big, 4, 4096);
            for (int i = 0; i < 4096; i++) {
                encodePose(big, 8 + i * 80, 8, 0, i, 64, 0, 0, 0, 0, 1, 1f, 0xFFFFFFFF, i, 0L);
            }
            rc = Mc264BlockScene.handleSyncCallUncheckedThread(
                ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED, big, big.length, out4, 4);
            check(rc == 4 && HostCallCodec.getLe32(out4, 0) == 4096, "4096 poses accepted");
            byte[] one2 = new byte[8 + 80];
            HostCallCodec.putLe32(one2, 0, 2);
            HostCallCodec.putLe32(one2, 4, 1);
            encodePose(one2, 8, 8, 0, 0, 64, 0, 0, 0, 0, 1, 1f, 0xFFFFFFFF, 1, 0L);
            rc = Mc264BlockScene.handleSyncCallUncheckedThread(
                ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED, one2, one2.length, out4, 4);
            check(rc == 4 && HostCallCodec.getLe32(out4, 0) == 0, "4097th pose across slots rejected");
            Mc264BlockScene.clearSlot(1);
            check(Mc264PosedBlockScene.queuedPoseCount() == 0, "clearSlot drops queued poses");

            // 1024 scenes per slot cap.
            Mc264BlockScene.reset();
            for (int id = 1; id <= 1024; id++) {
                if (!upsertBlocks(5, id, 0, new int[0][])) {
                    throw new AssertionError("FAIL: scene " + id + " should fit in 1024/slot");
                }
            }
            check(!upsertBlocks(5, 1025, 0, new int[0][]), "1025th scene in same slot rejected");
            check(upsertBlocks(6, 1, 0, new int[0][]), "other slot still accepted under global 4096 cap");

            // Double-precision camera-relative 3x4 pose matrix at x = 30,000,000.
            float[] m = new float[12];
            double s2 = Math.sqrt(0.5);
            Mc264PosedBlockScene.computePoseMatrix(
                30_000_000.25, 64.0, -20_000_000.5,
                30_000_000.0, 64.0, -20_000_000.0,
                0.0, 0.0, 0.0,
                0.0, s2, 0.0, s2, // +90 deg around +Y: (1,0,0) -> (0,0,-1)
                2.0,
                16, 0, 0, m
            );
            checkNear(0.25f, m[3], 1e-4f, "large-coord tx jitter-free");
            checkNear(0.0f, m[7], 1e-4f, "large-coord ty");
            checkNear(-32.5f, m[11], 1e-4f, "large-coord tz with rotated+scaled section origin");

            // Anchor yaw: MC yaw=90 (west, -X) turns (0,0,1) -> (-1,0,0).
            double[] p3 = { 0.0, 2.0, 1.0 };
            double[] q4 = { 0.0, 0.0, 0.0, 1.0 };
            Mc264PosedBlockScene.applyAnchorYaw(p3, q4, 90.0f);
            checkNear(-1.0f, (float) p3[0], 1e-5f, "anchor yaw 90 x");
            checkNear(2.0f, (float) p3[1], 1e-5f, "anchor yaw 90 y");
            checkNear(0.0f, (float) p3[2], 1e-5f, "anchor yaw 90 z");

            // Light packing and back-to-front quad sorting.
            int lb = Mc264PosedBlockScene.packLightBox(0, 2, 16, 16, 15, 16);
            check((lb & 31) == 0 && ((lb >>> 5) & 31) == 2 && ((lb >>> 10) & 31) == 16
                && ((lb >>> 15) & 31) == 16 && ((lb >>> 20) & 31) == 15 && ((lb >>> 25) & 31) == 16, "packLightBox");
            int lc = Mc264PosedBlockScene.packLightCorner(15.0f, 7.5f);
            check((lc & 0xFF) == 240 && ((lc >>> 8) & 0xFF) == 120, "packLightCorner");
            checkNear(7.5f, Mc264PosedBlockScene.easeLight(0f, 15f, 0.5f), 1e-5f, "easeLight");
            // Issue #2272: light sampling clamps Y within 12-bit BlockPos range and avoids 2048..4095 wrap.
            check(Mc264PosedBlockScene.clampLightSampleY(64, -64, 319) == 64, "i2272: in-range Y unchanged");
            check(Mc264PosedBlockScene.clampLightSampleY(2048, -64, 319) == 335, "i2272: 2048 clamped to maxY+16");
            check(Mc264PosedBlockScene.clampLightSampleY(2500, -64, 319) == 335, "i2272: 2500 clamped to maxY+16");
            check(Mc264PosedBlockScene.clampLightSampleY(4095, -64, 319) == 335, "i2272: 4095 clamped to maxY+16");
            check(Mc264PosedBlockScene.clampLightSampleY(10000, -64, 319) == 335, "i2272: >4095 clamped to maxY+16");
            check(Mc264PosedBlockScene.clampLightSampleY(Integer.MAX_VALUE, -64, 319) == 335, "i2272: MAX_VALUE clamped");
            check(Mc264PosedBlockScene.clampLightSampleY(-3000, -64, 319) == -80, "i2272: <-2048 clamped to minY-16");
            check(Mc264PosedBlockScene.clampLightSampleY(Integer.MIN_VALUE, -64, 319) == -80, "i2272: MIN_VALUE clamped");
            // Max-height custom dimension (-2032..2031) and extreme bounds stay inside [-2048, 2047].
            check(Mc264PosedBlockScene.clampLightSampleY(2048, -2032, 2031) == 2047, "i2272: tall dim upper 2047");
            check(Mc264PosedBlockScene.clampLightSampleY(-2049, -2032, 2031) == -2048, "i2272: tall dim lower -2048");
            check(Mc264PosedBlockScene.clampLightSampleY(5000, -2048, 2047) == 2047, "i2272: 12-bit cap upper");
            check(Mc264PosedBlockScene.clampLightSampleY(-5000, -2048, 2047) == -2048, "i2272: 12-bit cap lower");
            // Above-world returns (sky=15, block=0) with sky light, (0, 0) without (Nether/End); no glowstone bleed.
            for (int y : new int[] { 335, 2048, 2500, 4095, 5000, Integer.MAX_VALUE }) {
                check(Mc264PosedBlockScene.resolveLightLevels(y, -64, 319, true, 14, 0) == (15 << 4),
                    "i2272: above-world overworld y=" + y);
                check(Mc264PosedBlockScene.resolveLightLevels(y, -64, 319, false, 14, 15) == 0,
                    "i2272: above-world no-sky y=" + y);
            }
            // Within 15 blocks above maxY keeps sampled block light.
            check(Mc264PosedBlockScene.resolveLightLevels(320, -64, 319, true, 14, 15) == ((15 << 4) | 14),
                "i2272: maxY+1 keeps block light");
            // Below minY-15 zeroes block light and preserves sampled sky light (0 under bedrock, 15 in void).
            check(Mc264PosedBlockScene.resolveLightLevels(-3000, -64, 319, true, 12, 0) == 0,
                "i2272: below-world under bedrock");
            check(Mc264PosedBlockScene.resolveLightLevels(-3000, -64, 319, true, 12, 15) == (15 << 4),
                "i2272: below-world open void");
            check(Mc264PosedBlockScene.resolveLightLevels(-3000, -64, 319, false, 12, 15) == 0,
                "i2272: below-world no-sky");
            int[] ord = Mc264PosedBlockScene.sortQuadsBackToFront(
                new float[] { 0, 0, 1,  0, 0, 10,  0, 0, 5 }, 3, 0, 0, 0);
            check(ord[0] == 1 && ord[1] == 2 && ord[2] == 0, "quads sorted back-to-front");

            // TexelAllocator coalescing & growth.
            Mc264PosedBlockScene.TexelAllocator alloc = new Mc264PosedBlockScene.TexelAllocator(100);
            int a = alloc.alloc(30);
            int b = alloc.alloc(40);
            int c = alloc.alloc(30);
            check(a == 0 && b == 30 && c == 70 && alloc.alloc(1) == -1, "alloc full");
            alloc.free(a, 30);
            alloc.free(c, 30);
            alloc.free(b, 40);
            check(alloc.used() == 0 && alloc.alloc(100) == 0, "free coalesces all 3 blocks");
            alloc.growTo(200);
            check(alloc.alloc(100) == 100 && alloc.used() == 200, "growTo extends free tail");

            // Real 26.4.1 core/terrain.vsh rewrite (vanilla and TerrainShaderAccel-rewritten).
            try (java.io.InputStream is = Mc264BlockSceneTest.class.getResourceAsStream(
                "/assets/minecraft/shaders/core/terrain.vsh")) {
                check(is != null, "real core/terrain.vsh on classpath");
                if (is != null) {
                    String vanilla = new String(is.readAllBytes(), StandardCharsets.UTF_8);
                    check(Mc264PosedBlockScene.hasPosedVertexAnchors(vanilla), "vanilla terrain.vsh has posed anchors");
                    String posed = Mc264PosedBlockScene.rewritePosedTerrainVertex(vanilla);
                    check(posed.contains("MarrowPoseRow0") && posed.contains("MarrowPoseLight")
                        && posed.contains("marrow_posed_to_camera(vertexData.position)")
                        && posed.contains("marrow_posed_basis()")
                        && posed.contains("vertexColor *= marrow_posed_tint();"), "posed rewrite inserts helpers");
                    int decPos = posed.indexOf("decodeVertex(TerrainVertexBuffer");
                    int lightPos = posed.indexOf("marrowPosedBlendLight(vertexData.position");
                    int xformPos = posed.indexOf("vec3 pos = marrow_posed_to_camera");
                    int tintPos = posed.indexOf("vertexColor *= marrow_posed_tint();");
                    int texPos = posed.indexOf("texCoord0 = vertexData.UV0;");
                    check(decPos < lightPos && lightPos < xformPos && xformPos < tintPos && tintPos < texPos,
                        "posed rewrite order: decode -> light -> transform -> tint -> texCoord0");
                    check(Mc264PosedBlockScene.rewritePosedTerrainVertex(posed).equals(posed), "posed rewrite idempotent");

                    String accel = TerrainShaderAccel.rewriteTerrainVertex(vanilla, true, true);
                    check(Mc264PosedBlockScene.hasPosedVertexAnchors(accel), "accel terrain.vsh keeps posed anchors");
                    String accelPosed = Mc264PosedBlockScene.rewritePosedTerrainVertex(accel);
                    check(accelPosed.contains("marrow_posed_to_camera(vertexData.position)")
                        && accelPosed.contains(TerrainShaderAccel.COMPACT_QUAD_MARKER), "accel+posed rewrite ok");
                }
            } catch (java.io.IOException ex) {
                throw new AssertionError("FAIL reading core/terrain.vsh", ex);
            }
            ClassLoader cl = Mc264BlockSceneTest.class.getClassLoader();
            if (cl.getResource("io/netty/handler/codec/DecoderException.class") != null
                    && cl.getResource("com/mojang/util/UndashedUuid.class") != null) {
                testTransformShaderSourceIdentityGate();
            }
        } finally {
            Mc264PosedBlockScene.setTerrainVshOverriddenForTest(false);
        }
    }

    private static void testTransformShaderSourceIdentityGate() {
        long prevMask = com.marrow.bridge.MarrowBridge.activeHooksMask;
        boolean prevDraw = RenderpearlTerrainAccel.terrainDrawEnabled;
        boolean prevSp = TerrainShaderAccel.shaderpackActive;
        String prevClot = System.getProperty("marrow.clot");
        try {
            var other = net.minecraft.resources.Identifier.withDefaultNamespace("shaders/core/blit_screen.vsh");
            var vshId = net.minecraft.resources.Identifier.withDefaultNamespace("shaders/core/terrain.vsh");
            var fshId = net.minecraft.resources.Identifier.withDefaultNamespace("shaders/core/terrain.fsh");
            var vType = com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX;
            var fType = com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT;
            String sample = "void main() {}\n";
            // An invalid path in marrow.clot would throw InvalidPathException if shouldTransformShaders() ran.
            System.setProperty("marrow.clot", "bad\0path.clot");
            RenderpearlTerrainAccel.terrainDrawEnabled = true;
            TerrainShaderAccel.shaderpackActive = false;
            com.marrow.bridge.MarrowBridge.activeHooksMask = com.marrow.hostcore.HostAbi.HOOK_TERRAIN_DRAW;
            check(TerrainShaderAccel.transformShaderSource(sample, other, vType) == sample, "#3045: unrelated vsh identity");
            check(TerrainShaderAccel.transformShaderSource(sample, vshId, fType) == sample, "#3045: mismatched vsh type");
            check(TerrainShaderAccel.transformShaderSource(sample, fshId, vType) == sample, "#3045: mismatched fsh type");
            System.clearProperty("marrow.clot");
            try (var vin = Mc264BlockSceneTest.class.getClassLoader().getResourceAsStream("assets/minecraft/shaders/core/terrain.vsh");
                 var fin = Mc264BlockSceneTest.class.getClassLoader().getResourceAsStream("assets/minecraft/shaders/core/terrain.fsh")) {
                if (vin != null && fin != null) {
                    String rawV = new String(vin.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    String rawF = new String(fin.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    String rwV = TerrainShaderAccel.transformShaderSource(rawV, vshId, vType);
                    String rwF = TerrainShaderAccel.transformShaderSource(rawF, fshId, fType);
                    check(rwV.contains(TerrainShaderAccel.COMPACT_QUAD_MARKER), "#3045: terrain.vsh rewritten");
                    check(rwF.contains(TerrainShaderAccel.TERRAIN_FSH_MARKER), "#3045: terrain.fsh rewritten");
                    com.marrow.bridge.MarrowBridge.activeHooksMask = com.marrow.hostcore.HostAbi.HOOK_TERRAIN_DRAW
                        | com.marrow.hostcore.HostAbi.HOOK_WORLD_GBUFFER;
                    check(TerrainShaderAccel.transformShaderSource(rawV, vshId, vType) == rawV, "#3045: gbuffer skips vsh");
                    check(TerrainShaderAccel.transformShaderSource(rawF, fshId, fType) == rawF, "#3045: gbuffer skips fsh");
                    check(TerrainShaderAccel.transformShaderSource(sample, other, vType) == sample, "#3045: gbuffer unrelated");
                }
            } catch (java.io.IOException ex) {
                throw new AssertionError(ex);
            }
        } finally {
            com.marrow.bridge.MarrowBridge.activeHooksMask = prevMask;
            RenderpearlTerrainAccel.terrainDrawEnabled = prevDraw;
            TerrainShaderAccel.shaderpackActive = prevSp;
            if (prevClot != null) System.setProperty("marrow.clot", prevClot);
            else System.clearProperty("marrow.clot");
        }
    }

    private static Mc264PosedBlockScene.ShadowSection makeShadowSec(
        long id, long rev, double x, double y, double z, double r,
        double qx, double qy, double qz, double qw, int solidIdx
    ) {
        return new Mc264PosedBlockScene.ShadowSection(
            id, rev, x, y, z, r, 0, 0, 0, new float[12],
            qx, qy, qz, qw, 0xFFFFFFFF, 1, 1,
            0, 0, solidIdx, 0, 0, 0, 0, 0, 0, false
        );
    }

    private static void checkSpvMagic(byte[] spv, String label) {
        check(spv != null && spv.length >= 20 && (spv.length & 3) == 0, label + " non-empty aligned SPIR-V");
        if (spv != null && spv.length >= 4) {
            int magic = (spv[0] & 0xFF) | ((spv[1] & 0xFF) << 8) | ((spv[2] & 0xFF) << 16) | ((spv[3] & 0xFF) << 24);
            check(magic == 0x0723_0203, label + " SPIR-V magic");
        }
    }

    private static void testBloodstreamPosedLooksAndShadowCache() {
        // 1. Availability gate: vanilla & native Bloodstream v2 allowed; external BSZP & overridden terrain.vsh rejected.
        check(Mc264PosedBlockScene.isAvailableForState(false, false, false, false, false, false), "vanilla ok");
        check(Mc264PosedBlockScene.isAvailableForState(false, false, false, true, false, true),
            "native Look ok even when HOOK_WORLD_GBUFFER is set");
        check(Mc264PosedBlockScene.isAvailableForState(false, true, false, true, false, false),
            "native Look ignores vanilla pipeline fail");
        check(!Mc264PosedBlockScene.isAvailableForState(false, false, false, true, true, false),
            "native Look returns false when posed BS pipeline failed");
        check(!Mc264PosedBlockScene.isAvailableForState(false, false, true, false, false, false),
            "external BSZP shaderpack returns false");
        check(!Mc264PosedBlockScene.isAvailableForState(false, false, true, true, false, false),
            "BSZP overrides native Look");
        check(!Mc264PosedBlockScene.isAvailableForState(true, false, false, true, false, false),
            "overridden core/terrain.vsh returns false under Look");
        check(!Mc264PosedBlockScene.isAvailableForState(false, false, false, false, false, true),
            "external shaderpack/gbuffer without native Look returns false");

        // 2. Shadow eligibility: NO_SHADOW, PREPARE, and alpha < 128 skipped; alpha == 128 included.
        check(Mc264PosedBlockScene.isShadowEligible(0, 0xFFFFFFFF), "opaque casts shadow");
        check(Mc264PosedBlockScene.isShadowEligible(0, 0xFFFFFF80), "alpha 128 casts shadow");
        check(!Mc264PosedBlockScene.isShadowEligible(0, 0xFFFFFF7F), "alpha 127 skips shadow");
        check(!Mc264PosedBlockScene.isShadowEligible(ClientVfxCodec.SCENE_POSE_NO_SHADOW, 0xFFFFFFFF), "NO_SHADOW skips");
        check(!Mc264PosedBlockScene.isShadowEligible(ClientVfxCodec.SCENE_POSE_PREPARE, 0xFFFFFFFF), "PREPARE skips");

        // 3. PosedShadowCache: idle, arrival, sub-texel, >1 texel translate/rotate/scale, revision, departure, throttling.
        Mc264PosedBlockScene.PosedShadowCache cache = new Mc264PosedBlockScene.PosedShadowCache();
        double texel = 0.25;
        check(!cache.hadEntries(), "initially empty");
        check(!cache.shouldInvalidate(java.util.List.of(), texel, 1, 10), "idle stays cached");

        var s0 = makeShadowSec(1L, 1L, 10.0, 64.0, 10.0, 10.0, 0, 0, 0, 1, 36);
        check(cache.shouldInvalidate(java.util.List.of(s0), texel, 1, 10), "arrival invalidates");
        cache.commit(java.util.List.of(s0), 10);
        check(cache.hadEntries(), "hadEntries after commit");

        var sSub = makeShadowSec(1L, 1L, 10.1, 64.0, 10.0, 10.0, 0, 0, 0, 1, 36);
        check(!cache.shouldInvalidate(java.util.List.of(sSub), texel, 1, 11), "sub-texel move stays cached");

        var sMove = makeShadowSec(1L, 1L, 10.3, 64.0, 10.0, 10.0, 0, 0, 0, 1, 36);
        check(cache.shouldInvalidate(java.util.List.of(sMove), texel, 1, 11), ">1 texel move invalidates c1");

        // Rotate by ~2.3 deg around Y: chord at r=10 is 2*10*sin(0.02) ~= 0.40 > 0.25.
        double sh = Math.sin(0.02), ch = Math.cos(0.02);
        var sRot = makeShadowSec(1L, 1L, 10.0, 64.0, 10.0, 10.0, 0, sh, 0, ch, 36);
        check(cache.shouldInvalidate(java.util.List.of(sRot), texel, 1, 11), ">1 texel rotation invalidates");

        var sScale = makeShadowSec(1L, 1L, 10.0, 64.0, 10.0, 10.5, 0, 0, 0, 1, 36);
        check(cache.shouldInvalidate(java.util.List.of(sScale), texel, 1, 11), ">1 texel scale invalidates");

        var sRev = makeShadowSec(1L, 2L, 10.0, 64.0, 10.0, 10.0, 0, 0, 0, 1, 36);
        check(cache.shouldInvalidate(java.util.List.of(sRev), texel, 1, 11), "revision change invalidates");

        // Far-cascade throttling: c2 every 2nd frame, c3 every 4th frame; pending change is retained.
        check(!cache.shouldInvalidate(java.util.List.of(sMove), texel, 2, 11), "c2 throttled at +1");
        check(cache.shouldInvalidate(java.util.List.of(sMove), texel, 2, 12), "c2 allowed at +2");
        check(!cache.shouldInvalidate(java.util.List.of(sMove), texel, 3, 11), "c3 throttled at +1");
        check(!cache.shouldInvalidate(java.util.List.of(sMove), texel, 3, 13), "c3 throttled at +3");
        check(cache.shouldInvalidate(java.util.List.of(sMove), texel, 3, 14), "c3 allowed at +4");

        // Departure clears ghost shadow once, then returns to idle.
        check(cache.shouldInvalidate(java.util.List.of(), texel, 1, 15), "departure invalidates");
        cache.commit(java.util.List.of(), 15);
        check(!cache.hadEntries() && !cache.shouldInvalidate(java.util.List.of(), texel, 1, 16), "idle again after departure");

        // 4. All 5 precompiled Bloodstream v2 posed SPIR-V modules have valid headers.
        checkSpvMagic(com.marrow.mc264.bloodstream.BloodstreamSpirv.shadowTerrainSolidPosedVert(), "shadowTerrainSolidPosedVert");
        checkSpvMagic(com.marrow.mc264.bloodstream.BloodstreamSpirv.shadowTerrainPosedVert(), "shadowTerrainPosedVert");
        checkSpvMagic(com.marrow.mc264.bloodstream.BloodstreamSpirv.terrainGbufPosedVert(), "terrainGbufPosedVert");
        checkSpvMagic(com.marrow.mc264.bloodstream.BloodstreamSpirv.waterPosedVert(), "waterPosedVert");
        checkSpvMagic(com.marrow.mc264.bloodstream.BloodstreamSpirv.waterPosedFrag(), "waterPosedFrag");

        // 5. Hooked Bloodstream v2 posed GLSL 450 rewrite (GBUF, SHADOW_CUTOUT, SHADOW_SOLID) + optional native shaderc compile.
        try {
            java.util.Map<String, String> bsSrc = TerrainShaderHooks.loadBundledBloodstreamSources();
            String hookVsh = """
                void marrow_terrain_vertex(inout MarrowTerrainVertex v) {
                    #ifdef MARROW_POSED
                    if (marrow_posed_scene_id() != 0u) {
                        vec3 camP = marrow_posed_to_camera(v.localPos);
                        v.localPos.x += sin(v.gameTime + camP.y) * 0.05;
                    }
                    #endif
                }
                """;
            TerrainShaderHooks.Plan plan = TerrainShaderHooks.buildPlan(
                java.util.List.of(new TerrainShaderHooks.RawHook("windtest", hookVsh, null)),
                java.util.List.of("windtest"), 8, null, null);
            check(plan.hasVertexHooks(), "hook plan built");

            String gbuf = Mc264PosedBlockScene.rewriteBloodstreamPosedVertex(
                TerrainShaderHooks.composeBloodstreamGbufVertex(bsSrc, plan),
                Mc264PosedBlockScene.BsPosedKind.GBUF);
            String shCut = Mc264PosedBlockScene.rewriteBloodstreamPosedVertex(
                TerrainShaderHooks.composeBloodstreamShadowCutoutVertex(bsSrc, plan),
                Mc264PosedBlockScene.BsPosedKind.SHADOW_CUTOUT);
            String shSol = Mc264PosedBlockScene.rewriteBloodstreamPosedVertex(
                TerrainShaderHooks.composeBloodstreamShadowSolidVertex(bsSrc, plan),
                Mc264PosedBlockScene.BsPosedKind.SHADOW_SOLID);

            check(gbuf.indexOf("marrowPosedBlendLight01(tv.localPos") < gbuf.indexOf("marrow_run_terrain_vertex(marrowThV)"),
                "BS gbuf blends light before vertex hook");
            check(gbuf.indexOf("bsUnbakeCardinalAo(") < gbuf.indexOf("marrow_posed_basis() * tv.geoNormal"),
                "BS gbuf unbakes cardinal AO before rotating normal");
            check(gbuf.contains("marrow_posed_tint().rgb") && gbuf.contains("marrow_posed_basis() * tv.tangent.xyz"),
                "BS gbuf tints and rotates tangent");
            check(shCut.contains("marrow_posed_to_camera(marrowPosedBase)") && shCut.contains("marrow_posed_tint().rgb"),
                "BS shadow cutout transforms and tints");
            check(shSol.contains("marrowPosedBlendLight01(marrowThTv.localPos")
                && shSol.contains("marrow_posed_to_camera(marrowPosedBase)"),
                "BS shadow solid blends light for hook and transforms");

            // Compile with real shaderc when native library is on the classpath (full-runtime CP).
            try {
                var compiled = TerrainShaderHooks.compileBloodstreamPosedShaders(plan, null);
                checkSpvMagic(compiled.gbufVertSpv(), "hooked bs:terrain_gbuf_posed");
                checkSpvMagic(compiled.shadowSolidVertSpv(), "hooked bs:shadow_terrain_solid_posed");
                checkSpvMagic(compiled.shadowCutoutVertSpv(), "hooked bs:shadow_terrain_posed");
                System.out.println("[Mc264BlockSceneTest] shaderc compiled 3/3 hooked Bloodstream posed vertex shaders");
            } catch (UnsatisfiedLinkError | NoClassDefFoundError skip) {
                System.out.println("[Mc264BlockSceneTest] SKIP hooked BS shaderc compile (compile-only CP)");
            } catch (com.mojang.renderpearl.util.ShaderCompileException sce) {
                String msg = String.valueOf(sce.getMessage());
                if (msg.contains("UnsatisfiedLinkError") || msg.contains("NoClassDefFoundError")) {
                    System.out.println("[Mc264BlockSceneTest] SKIP hooked BS shaderc compile (compile-only CP)");
                } else {
                    throw sce;
                }
            }
        } catch (Exception ex) {
            throw new AssertionError("FAIL Bloodstream posed hook rewrite/compile", ex);
        }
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
        // #4051: 68 B explicit scene-local perspective camera payload, validation, ownership, and view math.
        byte[] cam = new byte[ClientVfxCodec.UI_BLOCK_SCENE_CAM_SYNC_BYTES];
        HostCallCodec.putLe32(cam, 0, 3);
        HostCallCodec.putLe32(cam, 4, 9);
        HostCallCodec.putLe32(cam, 8, ClientVfxCodec.UI_SCENE_GRAYSCALE);
        HostCallCodec.putLe32(cam, 20, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(cam, 24, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(cam, 28, Float.floatToRawIntBits(0.0f));
        HostCallCodec.putLe32(cam, 32, Float.floatToRawIntBits(0.0f));
        HostCallCodec.putLe32(cam, 36, Float.floatToRawIntBits(4.0f));
        HostCallCodec.putLe32(cam, 40, Float.floatToRawIntBits(2.0f));
        HostCallCodec.putLe32(cam, 44, Float.floatToRawIntBits(4.0f));
        HostCallCodec.putLe32(cam, 48, Float.floatToRawIntBits(70.0f));
        HostCallCodec.putLe32(cam, 60, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(cam, 64, Float.floatToRawIntBits(128.0f));
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, cam, 67, out1, 1) == -1, "i4051: 67 B rejected");
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, cam, 68, out1, 1) == 1 && out1[0] == 1, "i4051: 68 B accepted");
        // Foreign slot rejected.
        HostCallCodec.putLe32(cam, 0, 4);
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, cam, 68, out1, 1) == 1 && out1[0] == 0, "i4051: foreign slot rejected");
        HostCallCodec.putLe32(cam, 0, 3);
        // ORTHO flag rejected on explicit perspective camera.
        HostCallCodec.putLe32(cam, 8, ClientVfxCodec.UI_SCENE_ORTHO);
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, cam, 68, out1, 1) == 1 && out1[0] == 0, "i4051: ortho rejected");
        HostCallCodec.putLe32(cam, 8, 0);
        // Non-finite eye and out-of-range FOV rejected.
        HostCallCodec.putLe32(cam, 44, Float.floatToRawIntBits(Float.NaN));
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, cam, 68, out1, 1) == 1 && out1[0] == 0, "i4051: NaN eye rejected");
        HostCallCodec.putLe32(cam, 44, Float.floatToRawIntBits(-4.0f));
        HostCallCodec.putLe32(cam, 48, Float.floatToRawIntBits(150.0f));
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, cam, 68, out1, 1) == 1 && out1[0] == 0, "i4051: fov>140 rejected");
        // View matrix: crossing center (0,0,0) flips center's view-space Z sign; rotating yaw 180 swaps opposite walls.
        var mv = new org.joml.Matrix4f();
        var pt = new org.joml.Vector3f();
        Mc264BlockScene.buildExplicitCameraView(0.0f, 0.0f, 2.0f, 0.0f, 0.0f, mv).transformPosition(0.0f, 0.0f, 0.0f, pt);
        check(pt.z < -1.99f, "i4051: center in front when eye at +2Z");
        Mc264BlockScene.buildExplicitCameraView(0.0f, 0.0f, -2.0f, 0.0f, 0.0f, mv).transformPosition(0.0f, 0.0f, 0.0f, pt);
        check(pt.z > 1.99f, "i4051: center behind after crossing to -2Z");
        Mc264BlockScene.buildExplicitCameraView(0.0f, 0.0f, 0.0f, 180.0f, 0.0f, mv).transformPosition(0.0f, 0.0f, 5.0f, pt);
        check(pt.z < -4.99f, "i4051: yaw 180 faces +Z wall");
        check(Mc264BlockScene.UI_SCENE_CAM_Z_NEAR == 0.05f, "i4051: safe interior near plane");
        check(Mc264BlockScene.computeCameraFarPlane(0.0f, 0.0f, 500.0f, 0.0f, 0.0f, 0.0f, 10.0f) >= 540.0f, "i4051: far plane covers scene");
        Mc264BlockScene.endFrame();
    }

    private static void testUiSceneScreenshotGuards4124() {
        Mc264BlockScene.reset();
        check(ClientVfxCodec.UI_SCENE_SAVE_SCREENSHOT == (1 << 2), "i4124: flag bit 2");
        check((ClientVfxCodec.UI_SCENE_FLAGS_MASK & ClientVfxCodec.UI_SCENE_SAVE_SCREENSHOT) != 0, "i4124: in orbit mask");
        check((ClientVfxCodec.UI_SCENE_CAMERA_FLAGS_MASK & ClientVfxCodec.UI_SCENE_SAVE_SCREENSHOT) != 0, "i4124: in camera mask");
        check((ClientVfxCodec.UI_SCENE_CAMERA_FLAGS_MASK & ClientVfxCodec.UI_SCENE_ORTHO) == 0, "i4124: ortho still excluded from camera");

        check(upsertChunk(3, 9, 0, 1, 0, 1, 1), "i4124: upsert scene (3,9)");
        byte[] cam = new byte[ClientVfxCodec.UI_BLOCK_SCENE_CAM_SYNC_BYTES];
        HostCallCodec.putLe32(cam, 0, 3);
        HostCallCodec.putLe32(cam, 4, 9);
        HostCallCodec.putLe32(cam, 8, ClientVfxCodec.UI_SCENE_GRAYSCALE | ClientVfxCodec.UI_SCENE_SAVE_SCREENSHOT);
        HostCallCodec.putLe32(cam, 20, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(cam, 24, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(cam, 48, Float.floatToRawIntBits(70.0f));
        HostCallCodec.putLe32(cam, 60, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(cam, 64, Float.floatToRawIntBits(128.0f));
        byte[] out1 = new byte[1];
        Object screenA = new Object();
        Object screenB = new Object();
        long t0 = 10_000_000_000L;

        // Unknown flag bit rejected outright.
        HostCallCodec.putLe32(cam, 8, 1 << 3);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t0) == 1 && out1[0] == 0, "i4124: unknown flag rejected");
        HostCallCodec.putLe32(cam, 8, ClientVfxCodec.UI_SCENE_SAVE_SCREENSHOT);

        // No gesture or null screen: draw succeeds, screenshot not armed.
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t0) == 1 && out1[0] == 1, "i4124: draw ok without gesture");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: no gesture blocks arm");
        Mc264BlockScene.recordUserGestureAt(screenA, t0);
        check(Mc264BlockScene.syncUiBlockSceneForTest(null, cam, 68, out1, 1, t0 + 1_000L) == 1 && out1[0] == 1, "i4124: null screen draw ok");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: null screen blocks arm");

        // Gesture on a different screen or expired (>1s) is rejected.
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenB, cam, 68, out1, 1, t0 + 1_000L) == 1 && out1[0] == 1, "i4124: other screen draw ok");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: gesture screen mismatch blocks arm");
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t0 + ClientVfxCodec.UI_BLOCK_SCENE_SCREENSHOT_GESTURE_WINDOW_NS + 1L) == 1 && out1[0] == 1, "i4124: stale gesture draw ok");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: stale gesture blocks arm");
        Mc264BlockScene.endFrame();

        // Foreign slot rejected and does not consume gesture.
        long t1 = t0 + 5_000_000_000L;
        Mc264BlockScene.recordUserGestureAt(screenA, t1);
        HostCallCodec.putLe32(cam, 0, 4);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t1 + 1_000L) == 1 && out1[0] == 0, "i4124: foreign slot rejected");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: foreign slot does not arm");
        HostCallCodec.putLe32(cam, 0, 3);

        // Fresh gesture arms once; second call in same frame cannot replace or double-arm (max 1 pending).
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t1 + 2_000L) == 1 && out1[0] == 1, "i4124: arm succeeds");
        Mc264BlockScene.PendingScreenshot p1 = Mc264BlockScene.pendingScreenshotForTest();
        check(p1 != null && p1.slot() == 3 && p1.sceneId() == 9 && p1.screen() == screenA, "i4124: pending bound");
        Mc264BlockScene.recordUserGestureAt(screenA, t1 + 3_000L);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t1 + 4_000L) == 1 && out1[0] == 1, "i4124: second draw ok");
        check(Mc264BlockScene.pendingScreenshotForTest() == p1, "i4124: max 1 pending");

        // Oversized framebuffer dimensions rejected on claim.
        Mc264BlockScene.RetainedScene sc = Mc264BlockScene.retainedSceneForTest(3, 9);
        check(!Mc264BlockScene.claimPendingScreenshot(p1.token(), 3, 9, sc, screenA, ClientVfxCodec.UI_BLOCK_SCENE_SCREENSHOT_MAX_PX + 1, 128, t1 + 5_000L), "i4124: oversized px rejected");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: failed claim clears pending");

        // Cooldown (<1s) blocks re-arming even with a fresh gesture.
        Mc264BlockScene.recordUserGestureAt(screenA, t1 + 500_000_000L);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t1 + 500_000_000L) == 1 && out1[0] == 1, "i4124: cooldown draw ok");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: cooldown blocks arm");
        Mc264BlockScene.endFrame();

        // After cooldown, same gesture cannot be reused twice; valid claim marks in-flight and blocks next arm until finished.
        long t2 = t1 + 2_000_000_000L;
        Mc264BlockScene.recordUserGestureAt(screenA, t2);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t2) == 1 && out1[0] == 1, "i4124: arm after cooldown");
        Mc264BlockScene.PendingScreenshot p2 = Mc264BlockScene.pendingScreenshotForTest();
        check(p2 != null, "i4124: p2 armed");
        check(Mc264BlockScene.claimPendingScreenshot(p2.token(), 3, 9, sc, screenA, 512, 512, t2 + 1_000L), "i4124: valid claim");
        check(!Mc264BlockScene.claimPendingScreenshot(p2.token(), 3, 9, sc, screenA, 512, 512, t2 + 2_000L), "i4124: replay claim rejected");
        long t3 = t2 + 2_000_000_000L;
        Mc264BlockScene.recordUserGestureAt(screenA, t3);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t3) == 1 && out1[0] == 1, "i4124: in-flight draw ok");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: in-flight blocks arm");
        Mc264BlockScene.finishScreenshotInFlight(p2.token());
        Mc264BlockScene.endFrame();

        // Same gesture is still unconsumed only when not armed; arm and test screen-change cancel.
        long t4 = t3 + 2_000_000_000L;
        Mc264BlockScene.recordUserGestureAt(screenA, t4);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenA, cam, 68, out1, 1, t4) == 1 && out1[0] == 1, "i4124: arm p4");
        Mc264BlockScene.PendingScreenshot p4 = Mc264BlockScene.pendingScreenshotForTest();
        check(p4 != null, "i4124: p4 armed");
        Mc264BlockScene.onScreenChanged(screenB);
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: screen change cancels pending");
        check(!Mc264BlockScene.claimPendingScreenshot(p4.token(), 3, 9, sc, screenA, 128, 128, t4 + 1_000L), "i4124: cancelled token cannot claim");
        Mc264BlockScene.endFrame();

        // Scene replace cancels pending and bumps generation.
        long t5 = t4 + 2_000_000_000L;
        Mc264BlockScene.recordUserGestureAt(screenB, t5);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenB, cam, 68, out1, 1, t5) == 1 && out1[0] == 1, "i4124: arm p5");
        Mc264BlockScene.PendingScreenshot p5 = Mc264BlockScene.pendingScreenshotForTest();
        check(p5 != null, "i4124: p5 armed");
        long genBefore = sc.generation;
        check(upsertChunk(3, 9, 0, 1, 0, 1, 2), "i4124: replace scene (3,9)");
        check(sc.generation != genBefore, "i4124: replace bumps generation");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: replace cancels pending");
        Mc264BlockScene.endFrame();

        // Scene free and clearSlot cancel pending; endFrame clears unrendered pending.
        long t6 = t5 + 2_000_000_000L;
        Mc264BlockScene.recordUserGestureAt(screenB, t6);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenB, cam, 68, out1, 1, t6) == 1 && out1[0] == 1, "i4124: arm p6");
        check(Mc264BlockScene.pendingScreenshotForTest() != null, "i4124: p6 armed");
        byte[] free = new byte[8];
        HostCallCodec.putLe32(free, 0, 3);
        HostCallCodec.putLe32(free, 4, 9);
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_FREE, free, 8, out1, 1) == 1 && out1[0] == 1, "i4124: free scene");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: free cancels pending");

        check(upsertChunk(3, 9, 0, 1, 0, 1, 3), "i4124: recreate scene (3,9)");
        check(Mc264BlockScene.retainedSceneForTest(3, 9).generation != genBefore, "i4124: recreated scene has new generation");
        long t7 = t6 + 2_000_000_000L;
        Mc264BlockScene.recordUserGestureAt(screenB, t7);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenB, cam, 68, out1, 1, t7) == 1 && out1[0] == 1, "i4124: arm p7");
        Mc264BlockScene.clearSlot(3);
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: clearSlot cancels pending");

        check(upsertChunk(3, 9, 0, 1, 0, 1, 4), "i4124: recreate for endFrame");
        long t8 = t7 + 2_000_000_000L;
        Mc264BlockScene.recordUserGestureAt(screenB, t8);
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenB, cam, 68, out1, 1, t8) == 1 && out1[0] == 1, "i4124: arm p8");
        Mc264BlockScene.endFrame();
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: endFrame clears pending");

        // World swap / cancelPendingScreenshot clears pending and gesture screen.
        long t9 = t8 + 2_000_000_000L;
        Mc264BlockScene.recordUserGestureAt(screenB, t9);
        Mc264BlockScene.cancelPendingScreenshot();
        check(Mc264BlockScene.syncUiBlockSceneForTest(screenB, cam, 68, out1, 1, t9 + 1_000L) == 1 && out1[0] == 1, "i4124: post-cancel draw ok");
        check(Mc264BlockScene.pendingScreenshotForTest() == null, "i4124: cancel clears gesture");
        Mc264BlockScene.reset();
    }

    private static byte[] encodeSceneBlocks(int[][] entries) {
        byte[] buf = new byte[entries.length * ClientVfxCodec.SCENE_BLOCK_BYTES];
        for (int i = 0; i < entries.length; i++) {
            int o = i * ClientVfxCodec.SCENE_BLOCK_BYTES;
            int x = entries[i][0];
            int y = entries[i][1];
            int z = entries[i][2];
            int sid = entries[i][3];
            int pad = entries[i].length > 4 ? entries[i][4] : 0;
            buf[o] = (byte) x; buf[o + 1] = (byte) (x >>> 8);
            buf[o + 2] = (byte) y; buf[o + 3] = (byte) (y >>> 8);
            buf[o + 4] = (byte) z; buf[o + 5] = (byte) (z >>> 8);
            buf[o + 6] = (byte) pad; buf[o + 7] = (byte) (pad >>> 8);
            HostCallCodec.putLe32(buf, o + 8, sid);
            HostCallCodec.putLe32(buf, o + 12, 0xFFFF_FFFF);
        }
        return buf;
    }

    private static void testMovingBlockColliders() {
        Mc264BlockCollider.resetServer();
        Mc264ClientBlockCollider.reset();
        Mc264BlockScene.reset();
        try {
            final double[] slab = { 0.0, 0.0, 0.0, 1.0, 0.5, 1.0 };
            final double[] fence = { 0.375, 0.0, 0.375, 0.625, 1.5, 0.625 };
            Mc264BlockCollider.ShapeResolver resolver = sid -> switch (sid) {
                case 1 -> Mc264BlockCollider.FULL_BLOCK_BOXES;
                case 2 -> slab;
                case 3 -> fence;
                default -> Mc264BlockCollider.EMPTY_BOXES;
            };

            // Fast-path flags start false.
            check(!Mc264BlockCollider.hasAnyVolumes() && !Mc264BlockCollider.hasServerVolumes()
                && !Mc264BlockCollider.hasClientVolumes(), "i1440: empty fast-path flags");

            // Raw pose validation (including reserved bit 4, scale <= 0, scale > 256, non-unit quat, NaN).
            check(Mc264BlockCollider.isValidRawPose(1, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0f, 0L), "i1440: valid raw pose");
            check(Mc264BlockCollider.isValidRawPose(1,
                com.marrow.hostcore.ServerPolicyCodec.COLLIDER_POSE_TELEPORT
                    | com.marrow.hostcore.ServerPolicyCodec.COLLIDER_POSE_INTANGIBLE,
                0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0f, 0L), "i1440: teleport|intangible valid");
            check(!Mc264BlockCollider.isValidRawPose(0, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0f, 0L), "i1440: id 0 rejected");
            check(!Mc264BlockCollider.isValidRawPose(1, 1 << 4, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0f, 0L), "i1440: bit 4 rejected");
            check(!Mc264BlockCollider.isValidRawPose(1, ClientVfxCodec.SCENE_POSE_NO_SHADOW, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0f, 0L), "i1440: draw-only bit rejected");
            check(!Mc264BlockCollider.isValidRawPose(1, com.marrow.hostcore.ServerPolicyCodec.COLLIDER_POSE_ANCHOR_TURN, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0f, 7L), "i1440: anchor_turn without anchored rejected");
            check(!Mc264BlockCollider.isValidRawPose(1, com.marrow.hostcore.ServerPolicyCodec.COLLIDER_POSE_ANCHORED, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0f, 0L), "i1440: anchored null id rejected");
            check(!Mc264BlockCollider.isValidRawPose(1, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 0.0f, 0L), "i1440: scale 0 rejected");
            check(!Mc264BlockCollider.isValidRawPose(1, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, -1.0f, 0L), "i1440: scale <0 rejected");
            check(!Mc264BlockCollider.isValidRawPose(1, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 256.1f, 0L), "i1440: scale >256 rejected");
            check(!Mc264BlockCollider.isValidRawPose(1, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1.2f, 1.0f, 0L), "i1440: non-unit quat rejected");
            check(!Mc264BlockCollider.isValidRawPose(1, 0, Double.NaN, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0f, 0L), "i1440: NaN pos rejected");
            check(Mc264BlockCollider.Pose.create(0, 0, 31_000_000.0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null) == null, "i1440: OOB world XZ rejected");

            // Malformed wire / null-adapter safety.
            byte[] out1 = new byte[1];
            byte[] out4 = new byte[4];
            check(Mc264BlockCollider.hcUpsert(null, new byte[4], 4, out1, 1) == HostCallCodec.HC_ERR_BAD_ARG, "i1440: hcUpsert short");
            check(Mc264BlockCollider.hcPose(null, new byte[4], 4, out4, 4) == HostCallCodec.HC_ERR_BAD_ARG, "i1440: hcPose short");
            check(Mc264BlockCollider.hcFree(null, new byte[4], 4, out1, 1) == HostCallCodec.HC_ERR_BAD_ARG, "i1440: hcFree short");
            check(Mc264ClientBlockCollider.handleSyncCollide(null, null, new byte[4], 4, out4, 4) == -1, "i1440: client collide short");
            byte[] validEmptyPose = new byte[8];
            check(Mc264ClientBlockCollider.handleSyncCollide(null, null, validEmptyPose, 8, out4, 4) == 4
                && HostCallCodec.getLe32(out4, 0) == 0, "i1440: client collide null mc returns 0");

            // Chunked upsert, pad check, SCENE_APPEND, SCENE_PATCH.
            Mc264BlockCollider.ColliderWorld srv = Mc264BlockCollider.SERVER;
            byte[] badPad = encodeSceneBlocks(new int[][] { { 0, 0, 0, 1, 1 } });
            check(!srv.upsertChunk(1, 10, 0, 1, 0, 1, badPad, 0, resolver), "i1440: non-zero pad rejected");
            byte[] c0 = encodeSceneBlocks(new int[][] { { 0, 0, 0, 1 }, { 1, 0, 0, 1 } });
            byte[] c1 = encodeSceneBlocks(new int[][] { { 2, 0, 0, 1 }, { 2, 1, 0, 2 } }); // slab step at (2,1,0)
            check(!srv.upsertChunk(1, 10, 0, 4, 2, 2, c1, 0, resolver), "i1440: out-of-order chunk rejected");
            check(srv.upsertChunk(1, 10, 0, 4, 0, 2, c0, 0, resolver), "i1440: chunk 0 staged");
            check(!srv.hasVolume(1, 10), "i1440: not committed until final chunk");
            check(srv.upsertChunk(1, 10, 0, 4, 2, 2, c1, 0, resolver), "i1440: chunk 1 committed");
            check(srv.hasVolume(1, 10) && srv.totalBlocks() == 4, "i1440: 4 blocks committed");
            check(!Mc264BlockCollider.hasServerVolumes(), "i1440: unposed volume is not indexed");

            // SCENE_PATCH on unknown fails; append|patch fails; patch adds/removes atomically.
            byte[] patch = encodeSceneBlocks(new int[][] { { 3, 0, 0, 1 }, { 3, 1, 0, 1 }, { 3, 1, 0, 0 } });
            check(!srv.upsertChunk(1, 99, ClientVfxCodec.SCENE_PATCH, 3, 0, 3, patch, 0, resolver), "i1440: patch unknown fails");
            check(!srv.upsertChunk(1, 10, ClientVfxCodec.SCENE_APPEND | ClientVfxCodec.SCENE_PATCH, 3, 0, 3, patch, 0, resolver), "i1440: append|patch fails");
            check(srv.upsertChunk(1, 10, ClientVfxCodec.SCENE_PATCH, 3, 0, 3, patch, 0, resolver), "i1440: patch ok");
            check(srv.totalBlocks() == 5, "i1440: patch last-write-wins removed (3,1,0)");

            // Pose at (10, 64, 10): floor top is y = 65.0, slab at x=[12,13] top is y = 65.5.
            Mc264BlockCollider.Pose p0 = Mc264BlockCollider.Pose.create(0, 0, 10, 64, 10, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            Mc264BlockCollider.PoseTransition tr0 = srv.applyPose(1, 10, p0);
            check(tr0 != null && !tr0.shouldCarry(), "i1440: first pose does not carry");
            check(Mc264BlockCollider.hasServerVolumes() && Mc264BlockCollider.hasAnyVolumes(), "i1440: fast-path flags active");

            // Landing on floor + seamless walk across block seam x=10.5 -> 11.2.
            double[] land = srv.collideBox(null, 0, 10.2, 65.1, 10.2, 10.8, 66.9, 10.8,
                0.7, -0.5, 0.0, 0.7, -0.5, 0.0, false, 0.6f, 0.7, -0.5, 0.0);
            check(land != null, "i1440: floor hit");
            checkNear(0.7f, (float) land[0], 1e-5f, "i1440: seamless walk across x=11");
            checkNear(-0.1f, (float) land[1], 1e-5f, "i1440: stopped at y=65.0");
            check(land[4] == 1.0, "i1440: supportedByFloor set");

            // Step-up onto 0.5-high slab at x=[12,13] with maxUpStep=0.6.
            double[] step = srv.collideBox(null, 0, 11.3, 65.0, 10.2, 11.9, 66.8, 10.8,
                0.4, -0.08, 0.0, 0.4, -0.08, 0.0, true, 0.6f, 0.4, -0.08, 0.0);
            check(step != null, "i1440: slab step-up result");
            checkNear(0.4f, (float) step[0], 1e-5f, "i1440: stepped onto slab horizontally");
            checkNear(0.5f, (float) step[1], 1e-5f, "i1440: stepped up 0.5 blocks");

            // Sneak-edge / anti-fly probe.
            check(srv.intersectsAny(null, 0, 10.2, 64.4, 10.2, 10.8, 65.0, 10.8), "i1440: probe over floor hits");
            check(!srv.intersectsAny(null, 0, 8.2, 64.4, 10.2, 8.8, 65.0, 10.8), "i1440: probe past edge misses");
            check(!srv.intersectsAny(null, -1, 10.2, 64.4, 10.2, 10.8, 65.0, 10.8), "i1440: wrong dim misses");

            // 1.5-tall fence blocks entity at y = 65.2 (0.2 above block y=64..65).
            byte[] fenceBlk = encodeSceneBlocks(new int[][] { { 0, 0, 0, 3 } });
            check(srv.upsertChunk(1, 11, 0, 1, 0, 1, fenceBlk, 0, resolver), "i1440: fence upsert");
            srv.applyPose(1, 11, Mc264BlockCollider.Pose.create(0, 0, 50, 64, 50, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(srv.intersectsAny(null, 0, 50.2, 65.2, 50.2, 50.8, 67.0, 50.8), "i1440: 1.5-tall fence caught");

            // 45-degree rotated wall preserves tangential velocity.
            byte[] wallBlks = encodeSceneBlocks(new int[][] { { 0, 0, -1, 1 }, { 0, 0, 0, 1 }, { 0, 0, 1, 1 }, { 0, 1, -1, 1 }, { 0, 1, 0, 1 }, { 0, 1, 1, 1 } });
            check(srv.upsertChunk(1, 12, 0, 6, 0, 6, wallBlks, 0, resolver), "i1440: wall upsert");
            double half45 = Math.toRadians(45.0) * 0.5;
            Mc264BlockCollider.Pose rot45 = Mc264BlockCollider.Pose.create(
                0, 0, 100, 64, 100, 0, 0, 0, 0, Math.sin(half45), 0, Math.cos(half45), 1.0, null);
            srv.applyPose(1, 12, rot45);
            // Place entity just outside local x = 0 face (local x = -0.35, z = 0.0) and push along world +X (1, 0, 0).
            double[] wp = new double[3];
            rot45.localToWorld(-0.35, 0.0, 0.0, wp);
            double[] slide = srv.collideBox(null, 0, wp[0] - 0.3, 64.0, wp[2] - 0.3, wp[0] + 0.3, 65.8, wp[2] + 0.3,
                1.0, 0.0, 0.0, 1.0, 0.0, 0.0, true, 0.6f, 1.0, 0.0, 0.0);
            check(slide != null && slide[3] == 1.0, "i1440: rotated wall blocked");
            double tangSpeed = Math.hypot(slide[5], slide[6]);
            checkNear((float) Math.sqrt(0.5), (float) tangSpeed, 1e-3f, "i1440: tangential speed preserved along 45-deg wall");

            // Sideways volume (90 deg around +Z): local +X points to world +Y, so upAxis == 0, upSign == +1.
            byte[] sideBlk = encodeSceneBlocks(new int[][] { { 0, 0, 0, 1 } });
            check(srv.upsertChunk(1, 13, 0, 1, 0, 1, sideBlk, 0, resolver), "i1440: sideways upsert");
            double half90 = Math.toRadians(90.0) * 0.5;
            Mc264BlockCollider.Pose sidePose = Mc264BlockCollider.Pose.create(
                0, 0, 200, 64, 200, 0, 0, 0, 0, 0, Math.sin(half90), Math.cos(half90), 1.0, null);
            check(sidePose != null && sidePose.upAxis == 0 && sidePose.upSign == 1, "i1440: sideways upAxis=X, upSign=+1");
            srv.applyPose(1, 13, sidePose);
            // Local [0,1]x[0,1]x[0,1] rotated +90 deg around Z covers world x=[199,200], y=[64,65], z=[200,201].
            double[] sideLand = srv.collideBox(null, 0, 199.2, 65.2, 200.2, 199.8, 67.0, 200.8,
                0.0, -0.5, 0.0, 0.0, -0.5, 0.0, false, 0.6f, 0.0, -0.5, 0.0);
            check(sideLand != null && sideLand[4] == 1.0, "i1440: landed on sideways volume");
            checkNear(-0.2f, (float) sideLand[1], 1e-4f, "i1440: sideways floor top at y=65.0");

            // Carry yaw delta (90 deg clockwise in MC = -90 deg right-handed around +Y).
            Mc264BlockCollider.Pose turnPose = Mc264BlockCollider.Pose.create(
                0, 0, 10, 64, 10, 0, 0, 0, 0, Math.sin(-half90), 0, Math.cos(-half90), 1.0, null);
            checkNear(90.0f, Mc264BlockCollider.computeCarryYawDelta(p0, turnPose, 15.0f), 1e-3f, "i1440: carry yaw +90 deg");

            // Push-out when overlapping a block.
            Mc264BlockCollider.VolumeGeometry unitGeom = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                1, new short[] { 0 }, new short[] { 0 }, new short[] { 0 }, new int[] { 1 }, resolver);
            double[] push = Mc264BlockCollider.computePushOutWorld(unitGeom, p0, 10.2, 64.9, 10.2, 10.8, 66.7, 10.8);
            check(push != null && push[1] > 0.099 && push[1] < 0.101 && push[3] == 1.0, "i1440: push-out lifts 0.1 up");

            // TELEPORT, INTANGIBLE, and >64-block jump suppress carry.
            Mc264BlockCollider.Pose tpPose = Mc264BlockCollider.Pose.create(
                0, com.marrow.hostcore.ServerPolicyCodec.COLLIDER_POSE_TELEPORT, 12, 64, 10, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            check(!srv.applyPose(1, 10, tpPose).shouldCarry(), "i1440: TELEPORT skips carry");
            Mc264BlockCollider.Pose farPose = Mc264BlockCollider.Pose.create(
                0, 0, 200, 64, 10, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            check(!srv.applyPose(1, 10, farPose).shouldCarry(), "i1440: >64-block jump skips carry");
            Mc264BlockCollider.Pose intang = Mc264BlockCollider.Pose.create(
                0, com.marrow.hostcore.ServerPolicyCodec.COLLIDER_POSE_INTANGIBLE, 10, 64, 10, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            check(!srv.applyPose(1, 10, intang).shouldCarry(), "i1440: INTANGIBLE skips carry");
            check(!srv.intersectsAny(null, 0, 10.2, 64.4, 10.2, 10.8, 65.0, 10.8), "i1440: INTANGIBLE not solid");

            // 400-volume broadphase + oversized volume.
            for (int i = 0; i < 400; i++) {
                int vid = 1000 + i;
                check(srv.upsertChunk(2, vid, 0, 1, 0, 1, sideBlk, 0, resolver), "i1440: bulk upsert " + i);
                double vx = (i % 20) * 40.0;
                double vz = (i / 20) * 40.0;
                srv.applyPose(2, vid, Mc264BlockCollider.Pose.create(0, 0, vx, 100, vz, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            }
            check(srv.intersectsAny(null, 0, 80.2, 100.2, 120.2, 80.8, 100.8, 120.8), "i1440: 400-vol broadphase hit");
            check(!srv.intersectsAny(null, 0, 95.2, 100.2, 120.2, 95.8, 100.8, 120.8), "i1440: 400-vol broadphase miss");
            // Use 2 blocks at (0,0,0) and (3,0,3) scaled by 256 -> 768x768 world span (25x25 = 625 > MAX_BUCKET_CELLS=256).
            byte[] ovBlk = new byte[32];
            HostCallCodec.putLe32(ovBlk, 8, 1);
            ovBlk[16] = 3;
            ovBlk[20] = 3;
            HostCallCodec.putLe32(ovBlk, 24, 1);
            check(srv.upsertChunk(2, 2000, 0, 2, 0, 2, ovBlk, 0, resolver), "i1440: oversized upsert");
            srv.applyPose(2, 2000, Mc264BlockCollider.Pose.create(0, 0, 5000, 0, 5000, 0, 0, 0, 0, 0, 0, 1, 256.0, null));
            check(srv.intersectsAny(null, 0, 5100, 100, 5100, 5101, 101, 5101), "i1440: oversized volume hit");

            // Slot clear isolates slot 2 from slot 1, then clearing slot 1 drops fast-path flag.
            check(Mc264BlockCollider.clearServerSlot(2) == 401, "i1440: clearSlot 2 removes 401");
            check(Mc264BlockCollider.hasServerVolumes(), "i1440: slot 1 still active");
            check(Mc264BlockCollider.clearServerSlot(1) == 4, "i1440: clearSlot 1 removes 4");
            check(!Mc264BlockCollider.hasServerVolumes() && !Mc264BlockCollider.hasAnyVolumes(), "i1440: fast-path cleared");

            // Client collider reuses Mc264BlockScene revision without draining dirtySections; freeing scene frees collider.
            check(upsertChunk(4, 77, 0, 1, 0, 1, 1), "i1440: client scene 77 upsert");
            check(Mc264ClientBlockCollider.syncSceneGeometry(4, 77, resolver), "i1440: syncSceneGeometry ok");
            long rev1 = Mc264BlockCollider.CLIENT.sourceRevision(4, 77);
            check(rev1 >= 0L, "i1440: revision recorded");
            Mc264BlockScene.ColliderSnapshot unchanged = Mc264BlockScene.snapshotForCollider(4, 77, rev1);
            check(unchanged != null && !unchanged.changed(), "i1440: unchanged revision avoids copy");
            // Render pollPosedDelta must still see allDirty (collider snapshot did not drain it).
            Mc264BlockScene.PosedSyncDelta pd = Mc264BlockScene.pollPosedDelta(4, 77, -1L, false);
            check(pd != null && pd.changed() && pd.allDirty(), "i1440: dirtySections preserved for renderer");
            Mc264BlockCollider.CLIENT.applyPose(4, 77, p0);
            check(Mc264BlockCollider.hasClientVolumes() && Mc264BlockCollider.hasAnyVolumes(), "i1440: client fast-path active");
            byte[] freeReq = new byte[8];
            HostCallCodec.putLe32(freeReq, 0, 4);
            HostCallCodec.putLe32(freeReq, 4, 77);
            check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_FREE, freeReq, 8, out1, 1) == 1
                && out1[0] == 1, "i1440: free scene 77");
            check(!Mc264BlockCollider.CLIENT.hasVolume(4, 77) && !Mc264BlockCollider.hasClientVolumes()
                && !Mc264BlockCollider.hasAnyVolumes(), "i1440: freeing scene frees client collider");
        } finally {
            Mc264BlockCollider.resetServer();
            Mc264ClientBlockCollider.reset();
            Mc264BlockScene.reset();
        }
    }

    private static void testBlockColliderRegressions2188To2193() {
        Mc264BlockCollider.ShapeResolver full = sid -> sid == 0
            ? Mc264BlockCollider.EMPTY_BOXES
            : Mc264BlockCollider.FULL_BLOCK_BOXES;

        // #2193: extended collision shapes (all 6 signed axes, sparse & dense, overlap/clip/step/push).
        {
            double[][] overhangs = {
                { 0.0, 0.0, 0.0, 1.5, 1.0, 1.0 },
                { -0.5, 0.0, 0.0, 1.0, 1.0, 1.0 },
                { 0.0, 0.0, 0.0, 1.0, 2.5, 1.0 },
                { 0.0, -0.5, 0.0, 1.0, 1.0, 1.0 },
                { 0.0, 0.0, 0.0, 1.0, 1.0, 1.5 },
                { 0.0, 0.0, -0.5, 1.0, 1.0, 1.0 },
            };
            // Primary +X overhang with 1 block vs 2 blocks (unrelated cube at x=2) vs dense (16 blocks).
            Mc264BlockCollider.ShapeResolver rPosX = sid -> sid == 1 ? overhangs[0] : Mc264BlockCollider.FULL_BLOCK_BOXES;
            for (int mode = 0; mode < 3; mode++) {
                int n = mode == 0 ? 1 : (mode == 1 ? 2 : 16);
                short[] xs = new short[n], ys = new short[n], zs = new short[n];
                int[] ids = new int[n];
                xs[0] = 0; ids[0] = 1;
                if (n >= 2) { xs[1] = 2; ids[1] = 2; }
                for (int i = 2; i < n; i++) { xs[i] = (short) (4 + i); ids[i] = 2; }
                Mc264BlockCollider.VolumeGeometry g = Mc264BlockCollider.VolumeGeometry.buildFromArrays(n, xs, ys, zs, ids, rPosX);
                check(g.intersectsLocalBox(new double[] { 1.1, 0.9, 0.2, 1.4, 1.1, 0.8 }),
                    "i2193: +X overhang intersects mode=" + mode);
                double dy = g.collideAxis(1, new double[] { 1.1, 1.2, 0.2, 1.4, 2.0, 0.8 }, -0.5);
                checkNear(-0.2f, (float) dy, 1e-5f, "i2193: +X overhang collideAxis dy mode=" + mode);
                Mc264BlockCollider.Pose idPose = Mc264BlockCollider.Pose.create(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
                double[] push = Mc264BlockCollider.computePushOutWorld(g, idPose, 1.1, 0.9, 0.2, 1.4, 1.8, 0.8);
                check(push != null && push[1] > 0.099 && push[1] < 0.101, "i2193: +X overhang push-out mode=" + mode);
            }
            // All 6 signed axes with an unrelated distant block expanding bMin/bMax.
            double[][] probes = {
                { 1.1, 0.2, 0.2, 1.4, 0.8, 0.8 },
                { -0.4, 0.2, 0.2, -0.1, 0.8, 0.8 },
                { 0.2, 2.1, 0.2, 0.8, 2.4, 0.8 },
                { 0.2, -0.4, 0.2, 0.8, -0.1, 0.8 },
                { 0.2, 0.2, 1.1, 0.8, 0.8, 1.4 },
                { 0.2, 0.2, -0.4, 0.8, 0.8, -0.1 },
            };
            short[][] decoys = { { 3, 0, 0 }, { -3, 0, 0 }, { 0, 4, 0 }, { 0, -3, 0 }, { 0, 0, 3 }, { 0, 0, -3 } };
            for (int a = 0; a < 6; a++) {
                final double[] shape = overhangs[a];
                Mc264BlockCollider.VolumeGeometry g = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                    2,
                    new short[] { 0, decoys[a][0] },
                    new short[] { 0, decoys[a][1] },
                    new short[] { 0, decoys[a][2] },
                    new int[] { 1, 2 },
                    sid -> sid == 1 ? shape : Mc264BlockCollider.FULL_BLOCK_BOXES);
                check(g.intersectsLocalBox(probes[a]), "i2193: signed axis " + a + " overhang hit");
            }
            // Step-up onto an overhanging 0.5-tall ledge protruding into empty cell x=1 with decoy at x=3.
            Mc264BlockCollider.VolumeGeometry gStep = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                2, new short[] { 0, 3 }, new short[] { 0, 0 }, new short[] { 0, 0 }, new int[] { 1, 2 },
                sid -> sid == 1 ? new double[] { 0.0, 0.0, 0.0, 1.5, 0.5, 1.0 } : Mc264BlockCollider.FULL_BLOCK_BOXES);
            double[] sh = new double[8];
            int cn = gStep.collectStepHeights(new double[] { 1.6, 0.0, 0.2, 1.9, 1.8, 0.8 }, 1, 1, 0, 2, -0.4, 0.0, 0.6, sh);
            check(cn >= 1 && Math.abs(sh[0] - 0.5) < 1e-5, "i2193: overhang step height collected");
        }

        // #2189: flat two-volume walkway is symmetric and matches a single combined volume.
        for (int base : new int[] { 0, -100 }) {
            for (float stepH : new float[] { 0.6f, 0.0f }) {
                for (int order = 0; order < 3; order++) { // 0=combined, 1=A then B, 2=B then A
                    Mc264BlockCollider.ColliderWorld w = new Mc264BlockCollider.ColliderWorld(false);
                    try {
                        Mc264BlockCollider.Pose p = Mc264BlockCollider.Pose.create(0, 0, base, -1, base, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
                        if (order == 0) {
                            Mc264BlockCollider.VolumeGeometry g = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                                4, new short[] { 0, 1, 0, 1 }, new short[] { 0, 0, 0, 0 }, new short[] { 0, 0, 1, 1 },
                                new int[] { 1, 1, 1, 1 }, full);
                            w.syncFromScene(0, 1, 1, g, 4);
                            w.applyPose(0, 1, p);
                        } else {
                            Mc264BlockCollider.VolumeGeometry gA = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                                2, new short[] { 0, 1 }, new short[] { 0, 0 }, new short[] { 0, 0 }, new int[] { 1, 1 }, full);
                            Mc264BlockCollider.VolumeGeometry gB = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                                2, new short[] { 0, 1 }, new short[] { 0, 0 }, new short[] { 1, 1 }, new int[] { 1, 1 }, full);
                            int idA = order == 1 ? 1 : 2;
                            int idB = order == 1 ? 2 : 1;
                            w.syncFromScene(0, idA, 1, gA, 2);
                            w.syncFromScene(0, idB, 1, gB, 2);
                            w.applyPose(0, idA, p);
                            w.applyPose(0, idB, p);
                        }
                        for (int dir : new int[] { -1, 1 }) {
                            double z = base + (dir < 0 ? 1.35 : 0.65);
                            double y = 0.0;
                            double x = base + 1.0;
                            for (int k = 0; k < 4; k++) {
                                double dz = dir * 0.15;
                                double[] out = w.collideBox(null, 0, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3,
                                    0.0, -0.08, dz, 0.0, -0.08, dz, true, stepH, 0.0, -0.08, dz);
                                check(out != null && out[4] == 1.0, "i2189: supported base=" + base + " dir=" + dir);
                                y += out[1];
                                z += out[2];
                            }
                            double wantZ = base + (dir < 0 ? 0.75 : 1.25);
                            checkNear((float) wantZ, (float) z, 1e-4f,
                                "i2189: finalZ base=" + base + " step=" + stepH + " order=" + order + " dir=" + dir);
                            checkNear(0.0f, (float) y, 1e-5f, "i2189: finalY == 0");
                        }
                    } finally {
                        w.reset();
                    }
                }
            }
        }

        // #2188: slight hinge rotation on adjoining flap must not drop a straddling rider through a fixed floor.
        for (double angle : new double[] { -0.001, 0.001, -0.05, 0.05 }) {
            Mc264BlockCollider.ColliderWorld w = new Mc264BlockCollider.ColliderWorld(false);
            try {
                Mc264BlockCollider.VolumeGeometry fixed = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                    2, new short[] { 0, 0 }, new short[] { -1, -1 }, new short[] { -2, -1 }, new int[] { 1, 1 }, full);
                Mc264BlockCollider.VolumeGeometry flap = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                    1, new short[] { 0 }, new short[] { -1 }, new short[] { 0 }, new int[] { 1 }, full);
                w.syncFromScene(0, 1, 1, fixed, 2);
                w.syncFromScene(0, 2, 1, flap, 1);
                Mc264BlockCollider.Pose flat = Mc264BlockCollider.Pose.create(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
                w.applyPose(0, 1, flat);
                w.applyPose(0, 2, flat);
                Mc264BlockCollider.Pose tilted = Mc264BlockCollider.Pose.create(
                    0, 0, 0, 0, 0, 0, 0, 0, Math.sin(angle * 0.5), 0, 0, Math.cos(angle * 0.5), 1.0, null);
                Mc264BlockCollider.PoseTransition tr = w.applyPose(0, 2, tilted);
                double x = 0.5, y = 0.0, z = -0.23;
                Mc264BlockCollider.CarryStep cs = Mc264BlockCollider.computeCarryAndPush(
                    w, null, null, 42, tr, x, y, z, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3, 0.0f);
                if (cs != null && cs.moved()) {
                    x = cs.x(); y = cs.y(); z = cs.z();
                }
                check(y >= -1.0e-7, "i2188: carry kept y >= 0 for angle=" + angle + " got=" + y);
                // Step onto the fixed slab and probe downward 16 ticks: must never fall through y=0.
                for (int t = 0; t < 16; t++) {
                    double dz = t == 0 ? -0.16 : 0.0;
                    double[] out = w.collideBox(null, 0, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3,
                        0.0, -0.08, dz, 0.0, -0.08, dz, true, 0.6f, 0.0, -0.08, dz);
                    if (out != null) {
                        x += out[0]; y += out[1]; z += out[2];
                    } else {
                        y -= 0.08; z += dz;
                    }
                    check(y >= -1.0e-6, "i2188: stayed on fixed floor angle=" + angle + " tick=" + t + " y=" + y);
                }
            } finally {
                w.reset();
            }
        }

        // #2190: adjacent moving volumes carry a straddling rider once per tick (both orders, multi-tick, support transfer).
        for (boolean reverse : new boolean[] { false, true }) {
            Mc264BlockCollider.ColliderWorld w = new Mc264BlockCollider.ColliderWorld(false);
            try {
                Mc264BlockCollider.VolumeGeometry unit = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                    1, new short[] { 0 }, new short[] { 0 }, new short[] { 0 }, new int[] { 1 }, full);
                w.syncFromScene(0, 1, 1, unit, 1);
                w.syncFromScene(0, 2, 1, unit, 1);
                w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                w.applyPose(0, 2, Mc264BlockCollider.Pose.create(0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                double x = 1.0, y = 1.0, z = 0.5;
                for (int tick = 1; tick <= 3; tick++) {
                    w.beginTick();
                    double nz = 0.15 * tick;
                    Mc264BlockCollider.PoseTransition t1 = w.applyPose(0, 1,
                        Mc264BlockCollider.Pose.create(0, 0, 0, 0, nz, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                    Mc264BlockCollider.PoseTransition t2 = w.applyPose(0, 2,
                        Mc264BlockCollider.Pose.create(0, 0, 1, 0, nz, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                    Mc264BlockCollider.PoseTransition[] order = reverse
                        ? new Mc264BlockCollider.PoseTransition[] { t2, t1 }
                        : new Mc264BlockCollider.PoseTransition[] { t1, t2 };
                    for (Mc264BlockCollider.PoseTransition tr : order) {
                        Mc264BlockCollider.CarryStep cs = Mc264BlockCollider.computeCarryAndPush(
                            w, null, null, 7, tr, x, y, z, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3, 0.0f);
                        if (cs != null && cs.moved()) { x = cs.x(); y = cs.y(); z = cs.z(); }
                    }
                    checkNear((float) (0.5 + nz), (float) z, 1e-5f, "i2190: single carry tick=" + tick + " rev=" + reverse);
                }
                // Descending together (both poses applied before carry) carries rider smoothly down once.
                w.beginTick();
                Mc264BlockCollider.PoseTransition d1 = w.applyPose(0, 1,
                    Mc264BlockCollider.Pose.create(0, 0, 0, -0.2, 0.45, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                Mc264BlockCollider.PoseTransition d2 = w.applyPose(0, 2,
                    Mc264BlockCollider.Pose.create(0, 0, 1, -0.2, 0.45, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                for (Mc264BlockCollider.PoseTransition tr : new Mc264BlockCollider.PoseTransition[] { d1, d2 }) {
                    Mc264BlockCollider.CarryStep cs = Mc264BlockCollider.computeCarryAndPush(
                        w, null, null, 7, tr, x, y, z, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3, 0.0f);
                    if (cs != null && cs.moved()) { x = cs.x(); y = cs.y(); z = cs.z(); }
                }
                checkNear(0.8f, (float) y, 1e-5f, "i2190: co-descending carry once");
                // Second volume still pushes out even after first volume carried the entity in the same tick.
                w.beginTick();
                Mc264BlockCollider.PoseTransition s1 = w.applyPose(0, 1,
                    Mc264BlockCollider.Pose.create(0, 0, 0, -0.2, 0.55, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                Mc264BlockCollider.PoseTransition s2 = w.applyPose(0, 2,
                    Mc264BlockCollider.Pose.create(0, 0, 1, 0.1, 0.55, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                for (Mc264BlockCollider.PoseTransition tr : new Mc264BlockCollider.PoseTransition[] { s1, s2 }) {
                    Mc264BlockCollider.CarryStep cs = Mc264BlockCollider.computeCarryAndPush(
                        w, null, null, 7, tr, x, y, z, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3, 0.0f);
                    if (cs != null && cs.moved()) { x = cs.x(); y = cs.y(); z = cs.z(); }
                }
                check(y >= 1.1 - 1e-5, "i2190: non-carrier rising volume still pushes out y=" + y);
            } finally {
                w.reset();
            }
        }

        // #2191: rising two-block floor (and descending ceiling / side wall) clears item at the seam with zero overlap.
        {
            Mc264BlockCollider.VolumeGeometry two = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                2, new short[] { 0, 1 }, new short[] { 0, 0 }, new short[] { 0, 0 }, new int[] { 1, 1 }, full);
            Mc264BlockCollider.Pose p0 = Mc264BlockCollider.Pose.create(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            for (double rise : new double[] { 0.15, 0.25, 0.40, 0.75 }) {
                for (double ix : new double[] { 1.0, 0.85, 1.15 }) {
                    Mc264BlockCollider.Pose p1 = Mc264BlockCollider.Pose.create(0, 0, 0, rise, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
                    Mc264BlockCollider.PoseTransition tr = new Mc264BlockCollider.PoseTransition(
                        1L, two, p0, p1, new double[6], new double[6]);
                    double r = 0.125, h = 0.25, iy = 1.1, iz = 0.5;
                    Mc264BlockCollider.CarryStep cs = Mc264BlockCollider.computeCarryAndPush(
                        null, null, null, 1, tr, ix, iy, iz, ix - r, iy, iz - r, ix + r, iy + h, iz + r, 0.0f);
                    check(cs != null && cs.moved(), "i2191: pushed rise=" + rise + " ix=" + ix);
                    double[] lb = new double[6];
                    check(p1.toLocalBox(cs.x() - r, cs.y(), cs.z() - r, cs.x() + r, cs.y() + h, cs.z() + r, lb)
                        && !two.intersectsLocalBox(lb), "i2191: no overlap rise=" + rise + " ix=" + ix);
                    checkNear((float) (1.0 + rise), (float) cs.y(), 1e-3f, "i2191: lifted to top rise=" + rise + " ix=" + ix);
                }
            }
            // Static computePushOutWorld (no oldPose) also clears the seam without oscillating.
            Mc264BlockCollider.Pose p40 = Mc264BlockCollider.Pose.create(0, 0, 0, 0.40, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            double[] sp = Mc264BlockCollider.computePushOutWorld(two, p40, 0.875, 1.1, 0.375, 1.125, 1.35, 0.625);
            check(sp != null && sp[1] > 0.299 && sp[1] < 0.301, "i2191: static push-out clears seam upward");
            // Descending two-block ceiling pushes item downward without embedding.
            Mc264BlockCollider.Pose pDown = Mc264BlockCollider.Pose.create(0, 0, 0, -0.40, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            double[] dp = Mc264BlockCollider.computePushOutWorld(two, p0, pDown, 0.875, -0.35, 0.375, 1.125, -0.10, 0.625);
            check(dp != null && dp[1] < -0.299 && dp[1] > -0.301, "i2191: descending ceiling pushes down");
            // Side-wall push-out along +X remains intact.
            Mc264BlockCollider.Pose pSide = Mc264BlockCollider.Pose.create(0, 0, 0.40, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            double[] xp = Mc264BlockCollider.computePushOutWorld(two, p0, pSide, 2.1, 0.0, 0.2, 2.7, 1.8, 0.8);
            check(xp != null && xp[0] > 0.299 && xp[0] < 0.301, "i2191: side wall pushes +X");
        }

        // #2192: rotated collider must not restore displacement blocked by vanilla terrain (mirrored X and Z).
        for (int sign : new int[] { -1, 1 }) {
            Mc264BlockCollider.ColliderWorld w = new Mc264BlockCollider.ColliderWorld(true);
            try {
                Mc264BlockCollider.VolumeGeometry unit = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                    1, new short[] { 0 }, new short[] { 0 }, new short[] { 0 }, new int[] { 1 }, full);
                w.syncFromScene(0, 1, 1, unit, 1);
                // Entity width 0.6 flush against terrain wall on `sign` side of X, rotated 45-deg cube ahead on +Z.
                double yaw = sign < 0 ? -Math.PI / 4.0 : Math.PI / 4.0;
                double c = Math.cos(yaw), s = Math.sin(yaw);
                double cx = sign < 0 ? -0.7 : 0.7;
                double px = sign < 0 ? (cx + 0.45 * c - 0.5 * s) : (cx - 1.45 * c - 0.5 * s);
                double pz = sign < 0 ? (0.5 - 0.45 * s - 0.5 * c) : (0.5 + 1.45 * s - 0.5 * c);
                Mc264BlockCollider.Pose p = Mc264BlockCollider.Pose.create(
                    0, 0, px, 0, pz, 0, 0, 0, 0, Math.sin(yaw * 0.5), 0, Math.cos(yaw * 0.5), 1.0, null);
                w.applyPose(0, 1, p);
                double minX = cx - 0.3, maxX = cx + 0.3;
                check(!w.intersectsAny(null, 0, minX, 0.0, 0.2, maxX, 1.8, 0.8), "i2192: initially separate sign=" + sign);
                double reqX = sign * 0.1;
                double[] out = w.collideBox(null, 0, minX, 0.0, 0.2, maxX, 1.8, 0.8,
                    reqX, 0.0, 0.36, 0.0, 0.0, 0.36, true, 0.6f, reqX, 0.0, 0.36);
                check(out != null, "i2192: collided with rotated cube sign=" + sign);
                if (sign < 0) {
                    check(out[0] >= -1.0e-9, "i2192: no negative X restored got=" + out[0]);
                } else {
                    check(out[0] <= 1.0e-9, "i2192: no positive X restored got=" + out[0]);
                }
                check(!w.intersectsAny(null, 0, minX + out[0], out[1], 0.2 + out[2], maxX + out[0], 1.8 + out[1], 0.8 + out[2]),
                    "i2192: does not penetrate rotated cube sign=" + sign);
                // Unobstructed slide (reqX == vanX == 0) still slides freely along the rotated face.
                double[] free = w.collideBox(null, 0, minX, 0.0, 0.2, maxX, 1.8, 0.8,
                    0.0, 0.0, 0.36, 0.0, 0.0, 0.36, true, 0.6f, 0.0, 0.0, 0.36);
                check(free != null && free[0] * sign > 0.05, "i2192: unobstructed slide preserved sign=" + sign);
            } finally {
                w.reset();
            }
        }
    }

    private static void testBlockColliderClimbable2197() {
        // state 1 = solid backing cube, 2 = thin 3/16 ladder, 3 = non-solid vine, 4 = open trapdoor above ladder
        Mc264BlockCollider.ShapeResolver shapes = sid -> switch (sid) {
            case 1 -> Mc264BlockCollider.FULL_BLOCK_BOXES;
            case 2 -> new double[] { 0.0, 0.0, 0.0, 1.0, 1.0, 3.0 / 16.0 };
            case 4 -> new double[] { 0.0, 0.0, 0.0, 1.0, 1.0, 3.0 / 16.0 };
            default -> Mc264BlockCollider.EMPTY_BOXES;
        };
        Mc264BlockCollider.ClimbablePredicate climb = (sid, below) ->
            sid == 2 || sid == 3 || (sid == 4 && below == 2);

        Mc264BlockCollider.ColliderWorld w = new Mc264BlockCollider.ColliderWorld(false);
        try {
            // 1. Thin ladder column (y=0..2) + open trapdoor at y=3 beside backing cubes (z=-1).
            Mc264BlockCollider.VolumeGeometry ladderGeom = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                5,
                new short[] { 0, 0, 0, 0, 0 },
                new short[] { 0, 1, 2, 3, 0 },
                new short[] { 0, 0, 0, 0, -1 },
                new int[] { 2, 2, 2, 4, 1 },
                shapes);
            w.syncFromScene(0, 1, 1, ladderGeom, 5);
            Mc264BlockCollider.Pose p0 = Mc264BlockCollider.Pose.create(0, 0, 10, 64, 10, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            w.applyPose(0, 1, p0);

            // Entity at cell center z=10.5 (outside the 3/16 collision box [10, 10.1875]) is climbable!
            check(w.isOnClimbable(null, 0, 10.5, 64.5, 10.5, climb), "i2197: ladder cell center climbable");
            check(w.isOnClimbable(null, 0, 10.5, 67.2, 10.5, climb), "i2197: open trapdoor above ladder climbable");
            check(!w.isOnClimbable(null, 0, 10.5, 68.2, 10.5, climb), "i2197: above trapdoor not climbable");
            check(!w.isOnClimbable(null, 0, 10.5, 64.5, 11.2, climb), "i2197: outside ladder cell not climbable");
            check(!w.isOnClimbable(null, -1, 10.5, 64.5, 10.5, climb), "i2197: wrong dim not climbable");

            // 2. Non-solid vine-only volume is indexed and climbable, yet does not block solid collision.
            Mc264BlockCollider.VolumeGeometry vineGeom = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                1, new short[] { 0 }, new short[] { 0 }, new short[] { 0 }, new int[] { 3 }, shapes);
            check(!vineGeom.hasSolid && vineGeom.hasNonSolid, "i2197: vine is non-solid");
            w.syncFromScene(0, 2, 1, vineGeom, 1);
            w.applyPose(0, 2, Mc264BlockCollider.Pose.create(0, 0, 30, 64, 30, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(w.isOnClimbable(null, 0, 30.5, 64.5, 30.5, climb), "i2197: non-solid vine climbable");
            check(!w.intersectsAny(null, 0, 30.2, 64.2, 30.2, 30.8, 64.8, 30.8), "i2197: vine stays non-solid");

            // 3. Tilt guard: yaw 90 and pitch 30 climbable; pitch 60, 90 (sideways), 180 (upside-down) rejected.
            double[] wp = new double[3];
            for (double deg : new double[] { 0.0, 30.0, 60.0, 90.0, 180.0 }) {
                double half = Math.toRadians(deg) * 0.5;
                Mc264BlockCollider.Pose tp = Mc264BlockCollider.Pose.create(
                    0, 0, 10, 64, 10, 0, 0, 0, Math.sin(half), 0, 0, Math.cos(half), 1.0, null);
                w.applyPose(0, 1, tp);
                tp.localToWorld(0.5, 1.5, 0.5, wp);
                boolean expect = deg <= 45.0;
                check(w.isOnClimbable(null, 0, wp[0], wp[1], wp[2], climb) == expect,
                    "i2197: pitch " + deg + " expect=" + expect);
            }
            // Yaw-only 90 deg and scale 2.0 stay climbable.
            double hy = Math.toRadians(90.0) * 0.5;
            Mc264BlockCollider.Pose yp = Mc264BlockCollider.Pose.create(
                0, 0, 10, 64, 10, 0, 0, 0, 0, Math.sin(hy), 0, Math.cos(hy), 2.0, null);
            w.applyPose(0, 1, yp);
            yp.localToWorld(0.5, 1.5, 0.8, wp);
            check(w.isOnClimbable(null, 0, wp[0], wp[1], wp[2], climb), "i2197: yaw 90 + scale 2 climbable");

            // 4. Translating ladder carries a hanging climber without setting onGround=true.
            w.applyPose(0, 1, p0);
            w.beginTick();
            Mc264BlockCollider.Pose p1 = Mc264BlockCollider.Pose.create(0, 0, 10.25, 64.1, 10.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            Mc264BlockCollider.PoseTransition tr = w.applyPose(0, 1, p1);
            // Hanging at y=65.5, z=10.6 (bb.z=[10.3,10.9], not standing on any solid top).
            Mc264BlockCollider.CarryStep cs = Mc264BlockCollider.computeCarryAndPush(
                w, null, null, 9, tr, 10.5, 65.5, 10.6, 10.2, 65.5, 10.3, 10.8, 67.3, 10.9, 0.0f, climb);
            check(cs != null && cs.carried() && !cs.ground(), "i2197: climber carried without ground=true");
            checkNear(10.75f, (float) cs.x(), 1e-5f, "i2197: climber carried X");
            checkNear(65.6f, (float) cs.y(), 1e-5f, "i2197: climber carried Y");

            // 5. INTANGIBLE and freeVolume disable climbing.
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(
                0, com.marrow.hostcore.ServerPolicyCodec.COLLIDER_POSE_INTANGIBLE, 10.25, 64.1, 10, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(!w.isOnClimbable(null, 0, 10.75, 65.6, 10.6, climb), "i2197: intangible not climbable");
            w.freeVolume(Mc264BlockCollider.volumeKey(0, 2));
            check(!w.isOnClimbable(null, 0, 30.5, 64.5, 30.5, climb), "i2197: freed vine not climbable");
        } finally {
            w.reset();
        }
    }

    private static void testBlockColliderRaycast() {
        Mc264BlockCollider.resetServer();
        Mc264ClientBlockCollider.reset();
        try {
            byte[] in = new byte[72];
            byte[] out = new byte[88];
            check(Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_RAYCAST_BLOCK_COLLIDERS, in, 71, out, 88)
                == HostCallCodec.HC_ERR_BAD_ARG, "i2195: short in");
            check(Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_RAYCAST_BLOCK_COLLIDERS, in, 72, out, 87)
                == HostCallCodec.HC_ERR_TOO_SMALL, "i2195: small out");
            in[4] = 1;
            check(Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_RAYCAST_BLOCK_COLLIDERS, in, 72, out, 88)
                == HostCallCodec.HC_ERR_BAD_ARG, "i2195: nonzero pad");
            in[4] = 0;
            check(Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_RAYCAST_BLOCK_COLLIDERS, in, 72, out, 88) == 1
                && out[0] == 0, "i2195: null adapter -> miss");

            Mc264BlockCollider.ShapeResolver res = sid -> switch (sid) {
                case 1 -> Mc264BlockCollider.FULL_BLOCK_BOXES;
                case 2 -> new double[] { 0.0, 0.0, 0.0, 1.0, 0.5, 1.0 }; // bottom slab
                case 3 -> new double[] { 0.375, 0.0, 0.375, 0.625, 1.5, 0.625 }; // 1.5-tall fence
                default -> Mc264BlockCollider.EMPTY_BOXES;
            };
            Mc264BlockCollider.ColliderWorld srv = Mc264BlockCollider.SERVER;
            byte[] cube = encodeSceneBlocks(new int[][] { { 0, 0, 0, 1 } });
            // Identical ID 1 in slot 2 and slot 1 at (0, 80, 0) -> tie-breaks to slot 1.
            check(srv.upsertChunk(2, 1, 0, 1, 0, 1, cube, 0, res), "i2195: upsert s2/1");
            check(srv.upsertChunk(1, 1, 0, 1, 0, 1, cube, 0, res), "i2195: upsert s1/1");
            Mc264BlockCollider.Pose p80 = Mc264BlockCollider.Pose.create(0, 0, 0, 80, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            srv.applyPose(2, 1, p80);
            srv.applyPose(1, 1, p80);

            Mc264BlockCollider.RayHit h = srv.raycast(0, -1, 0.5, 82.0, 0.5, 0.0, -1.0, 0.0, 3.0);
            check(h != null && h.ownerSlot() == 1 && h.volumeId() == 1 && h.localFace() == 1
                && h.localX() == 0 && h.localY() == 0 && h.localZ() == 0
                && Math.abs(h.dist() - 1.0) < 1e-9 && Math.abs(h.hitY() - 81.0) < 1e-9
                && Math.abs(h.normalY() - 1.0) < 1e-9, "i2195: identity cube hit + tie-break to slot 1");
            check(Mc264BlockCollider.encodeRayHit(h, out) == 88 && out[0] == 1 && out[1] == 1, "i2195: encode 88B");
            Mc264BlockCollider.RayHit hOwn = srv.raycast(0, 2, 0.5, 82.0, 0.5, 0.0, -1.0, 0.0, 3.0);
            check(hOwn != null && hOwn.ownerSlot() == 2, "i2195: filterSlot=2");

            // Reflected ray from exact hit point does NOT self-hit (#2165).
            check(srv.raycast(0, -1, 0.5, 81.0, 0.5, 0.0, 1.0, 0.0, 3.0) == null, "i2195: reflected ray no self-hit");
            // Parallel tangent ray starting on a boundary face misses instead of setting HIT_INSIDE (#2669).
            check(srv.raycast(0, -1, 0.5, 81.0, 0.5, 1.0, 0.0, 0.0, 3.0) == null, "i2669: parallel roof ray misses");
            check(srv.raycast(0, -1, 0.5, 80.0, 0.5, 1.0, 0.0, 0.0, 3.0) == null, "i2669: parallel floor ray misses");
            check(srv.raycast(0, -1, 0.0, 80.5, 0.5, 0.0, 0.0, 1.0, 3.0) == null, "i2669: parallel west ray misses");
            Mc264BlockCollider.RayHit hInward = srv.raycast(0, -1, 0.5, 81.0, 0.5, 0.0, -1.0, 0.0, 3.0);
            check(hInward != null && hInward.dist() == 0.0 && hInward.localFace() == 1 && hInward.flags() == 0,
                "i2669: inward roof ray hits FACE_UP without HIT_INSIDE");
            Mc264BlockCollider.RayHit hInside = srv.raycast(0, -1, 0.5, 80.875, 0.5, 1.0, 0.0, 0.0, 3.0);
            check(hInside != null && hInside.dist() == 0.0
                && hInside.flags() == com.marrow.hostcore.ServerPolicyCodec.BLOCK_COLLIDER_HIT_INSIDE,
                "i2669: strictly interior ray sets HIT_INSIDE");
            // Wrong dim, zero/non-finite/oversized maxDist, zero dir.
            check(srv.raycast(-1, -1, 0.5, 82.0, 0.5, 0.0, -1.0, 0.0, 3.0) == null, "i2195: wrong dim");
            check(srv.raycast(0, -1, 0.5, 82.0, 0.5, 0.0, -1.0, 0.0, 0.0) == null, "i2195: zero maxDist");
            check(srv.raycast(0, -1, 0.5, 82.0, 0.5, 0.0, -1.0, 0.0, 256.5) == null, "i2195: >256 maxDist");
            check(srv.raycast(0, -1, 0.5, 82.0, 0.5, 0.0, 0.0, 0.0, 3.0) == null, "i2195: zero dir");
            check(srv.raycast(0, -1, Double.NaN, 82.0, 0.5, 0.0, -1.0, 0.0, 3.0) == null, "i2195: NaN origin");

            // Rotated 90 deg around +Y (local +Z -> world +X, local +X -> world -Z) & scaled 2x around pivot (0.5, 0.5, 0.5).
            double s45 = Math.sqrt(0.5);
            check(srv.upsertChunk(1, 2, 0, 1, 0, 1, cube, 0, res), "i2195: upsert rot");
            srv.applyPose(1, 2, Mc264BlockCollider.Pose.create(0, 0, 50, 80, 50, 0.5, 0.5, 0.5, 0, s45, 0, s45, 2.0, null));
            // World box spans [49..51]^3; ray from (53, 80, 50) along (-1, 0, 0) hits world +X face (= local +Z = FACE_SOUTH = 3) at dist 2.0.
            Mc264BlockCollider.RayHit hr = srv.raycast(0, -1, 53.0, 80.0, 50.0, -1.0, 0.0, 0.0, 10.0);
            check(hr != null && hr.volumeId() == 2 && hr.localFace() == 3
                && Math.abs(hr.dist() - 2.0) < 1e-9 && Math.abs(hr.normalX() - 1.0) < 1e-9,
                "i2195: rotated 90Y + scaled 2x hit");

            // Slab + 1.5-tall fence + negative cell (-1, 0, -2), plus horizontal ray hitting fence above y+1.
            byte[] mixed = encodeSceneBlocks(new int[][] { { 0, 0, 0, 3 }, { -1, 0, -2, 2 } });
            check(srv.upsertChunk(1, 3, 0, 2, 0, 2, mixed, 0, res), "i2195: upsert mixed");
            srv.applyPose(1, 3, Mc264BlockCollider.Pose.create(0, 0, 10, 64, 10, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.RayHit hf = srv.raycast(0, -1, 8.0, 65.25, 10.5, 1.0, 0.0, 0.0, 5.0);
            check(hf != null && hf.stateId() == 3 && hf.localFace() == 4 && Math.abs(hf.dist() - 2.375) < 1e-9,
                "i2195: 1.5-tall fence hit above y+1");
            Mc264BlockCollider.RayHit hs = srv.raycast(0, -1, 9.5, 66.0, 8.5, 0.0, -1.0, 0.0, 5.0);
            check(hs != null && hs.localX() == -1 && hs.localZ() == -2 && Math.abs(hs.dist() - 1.5) < 1e-9,
                "i2195: negative cell slab hit");

            // Intangible & freed skipped; CLIENT world is independent of SERVER.
            srv.applyPose(1, 3, Mc264BlockCollider.Pose.create(0, ServerPolicyCodec.COLLIDER_POSE_INTANGIBLE, 10, 64, 10, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(srv.raycast(0, -1, 8.0, 65.25, 10.5, 1.0, 0.0, 0.0, 5.0) == null, "i2195: intangible skipped");
            check(srv.freeVolume(Mc264BlockCollider.volumeKey(1, 2)), "i2195: free v2");
            check(srv.raycast(0, -1, 53.0, 80.0, 50.0, -1.0, 0.0, 0.0, 10.0) == null, "i2195: freed skipped");
            check(Mc264BlockCollider.CLIENT.raycast(0, -1, 0.5, 82.0, 0.5, 0.0, -1.0, 0.0, 3.0) == null, "i2195: CLIENT isolated from SERVER");
        } finally {
            Mc264BlockCollider.resetServer();
            Mc264ClientBlockCollider.reset();
        }
    }

    private static void testBlockColliderFootsteps2198() {
        final int OAK_PLANKS = 10;
        final int STONE = 20;
        Mc264BlockCollider.ShapeResolver full = sid -> sid == 0
            ? Mc264BlockCollider.EMPTY_BOXES
            : Mc264BlockCollider.FULL_BLOCK_BOXES;

        // 1. Suppression & MoverType rules.
        check(Mc264BlockCollider.isWalkingMoverType(net.minecraft.world.entity.MoverType.SELF), "i2198: SELF allowed");
        check(Mc264BlockCollider.isWalkingMoverType(net.minecraft.world.entity.MoverType.PLAYER), "i2198: PLAYER allowed");
        check(!Mc264BlockCollider.isWalkingMoverType(net.minecraft.world.entity.MoverType.PISTON), "i2198: PISTON blocked");
        check(!Mc264BlockCollider.isWalkingMoverType(net.minecraft.world.entity.MoverType.SHULKER_BOX), "i2198: SHULKER_BOX blocked");
        check(!Mc264BlockCollider.isWalkingMoverType(net.minecraft.world.entity.MoverType.SHULKER), "i2198: SHULKER blocked");
        check(Mc264BlockCollider.shouldEmitVolumeStep(false, false, false, false, false, false, false, false, false, false, true),
            "i2198: normal grounded walk emits");
        check(!Mc264BlockCollider.shouldEmitVolumeStep(false, true, false, false, false, false, false, false, false, false, true),
            "i2198: spectator suppressed");
        check(!Mc264BlockCollider.shouldEmitVolumeStep(false, false, false, false, false, false, false, true, false, false, true),
            "i2198: sneaking suppressed");
        check(!Mc264BlockCollider.shouldEmitVolumeStep(false, false, false, true, false, false, false, false, false, false, true),
            "i2198: silent suppressed");
        check(!Mc264BlockCollider.shouldEmitVolumeStep(false, false, false, false, true, false, false, false, false, false, true),
            "i2198: passenger suppressed");
        check(!Mc264BlockCollider.shouldEmitVolumeStep(false, false, false, false, false, false, true, false, false, false, true),
            "i2198: inWater suppressed");
        check(!Mc264BlockCollider.shouldEmitVolumeStep(false, false, false, false, false, false, false, false, false, true, true),
            "i2198: flying suppressed");
        check(!Mc264BlockCollider.shouldEmitVolumeStep(false, false, false, false, false, false, false, false, false, false, false),
            "i2198: airborne suppressed");

        Mc264BlockCollider.ColliderWorld w = new Mc264BlockCollider.ColliderWorld(false);
        try {
            // 10-block strip: x=0..4 oak planks, x=5..9 stone, top y=65.
            short[] xs = new short[10], ys = new short[10], zs = new short[10];
            int[] ids = new int[10];
            for (int i = 0; i < 10; i++) {
                xs[i] = (short) i;
                ids[i] = i < 5 ? OAK_PLANKS : STONE;
            }
            Mc264BlockCollider.VolumeGeometry strip = Mc264BlockCollider.VolumeGeometry.buildFromArrays(10, xs, ys, zs, ids, full);
            w.syncFromScene(0, 1, 1, strip, 10);
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));

            // 2. Walk across oak (0.5 -> 4.5) then stone (4.5 -> 9.5): verify exact material selection & cadence.
            int oakSteps = 0, stoneSteps = 0;
            for (int t = 0; t <= 45; t++) {
                double x = 0.5 + t * 0.2;
                int sid = w.recordStepAndPickState(null, 1, 0, x, 65.0, 0.5, x - 0.3, 65.0, 0.2, x + 0.3, 66.8, 0.8);
                if (sid != 0) {
                    if (x < 5.0) {
                        check(sid == OAK_PLANKS, "i2198: expected oak at x=" + x + " got=" + sid);
                        oakSteps++;
                    } else {
                        check(sid == STONE, "i2198: expected stone at x=" + x + " got=" + sid);
                        stoneSteps++;
                    }
                }
            }
            // 9.0 blocks * 0.6 = 5.4 -> 5 total steps (at accum > 1, 2, 3, 4, 5).
            check(oakSteps >= 2 && stoneSteps >= 2 && (oakSteps + stoneSteps) == 5,
                "i2198: cadence oak=" + oakSteps + " stone=" + stoneSteps);

            // 3. Passive carry (translation + yaw rotation) emits ZERO footsteps even if polled every tick!
            double rx = 2.5, ry = 65.0, rz = 0.5;
            check(w.recordStepAndPickState(null, 2, 0, rx, ry, rz, rx - 0.3, ry, rz - 0.3, rx + 0.3, ry + 1.8, rz + 0.3) == 0,
                "i2198: initial anchor silent");
            int carrySteps = 0;
            for (int t = 1; t <= 40; t++) {
                w.beginTick();
                double half = Math.toRadians(t * 3.0) * 0.5;
                Mc264BlockCollider.Pose np = Mc264BlockCollider.Pose.create(
                    0, 0, t * 0.25, 64.0, t * 0.1, 0, 0, 0, 0, Math.sin(half), 0, Math.cos(half), 1.0, null);
                Mc264BlockCollider.PoseTransition tr = w.applyPose(0, 1, np);
                Mc264BlockCollider.CarryStep cs = Mc264BlockCollider.computeCarryAndPush(
                    w, null, null, 2, tr, rx, ry, rz, rx - 0.3, ry, rz - 0.3, rx + 0.3, ry + 1.8, rz + 0.3, 0.0f);
                if (cs != null && cs.moved()) { rx = cs.x(); ry = cs.y(); rz = cs.z(); }
                if (w.recordStepAndPickState(null, 2, 0, rx, ry, rz, rx - 0.3, ry, rz - 0.3, rx + 0.3, ry + 1.8, rz + 0.3) != 0) {
                    carrySteps++;
                }
            }
            check(carrySteps == 0, "i2198: zero footsteps during passive carry, got=" + carrySteps);

            // 4. Walking against a translating deck (world X stays constant at 2.0 while deck slides -0.2/tick).
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            int treadmillSteps = 0;
            for (int t = 0; t <= 20; t++) {
                w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, -t * 0.2, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                if (w.recordStepAndPickState(null, 3, 0, 2.0, 65.0, 0.5, 1.7, 65.0, 0.2, 2.3, 66.8, 0.8) != 0) {
                    treadmillSteps++;
                }
            }
            // 4.0 blocks relative * 0.6 = 2.4 -> 2 steps.
            check(treadmillSteps == 2, "i2198: relative treadmill steps=" + treadmillSteps);

            // 5. Sneaking (clearStepAnchor) and teleport (> 4 blocks) do not emit a phantom burst step.
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 0, 64, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(w.recordStepAndPickState(null, 4, 0, 0.5, 65.0, 0.5, 0.2, 65.0, 0.2, 0.8, 66.8, 0.8) == 0, "i2198: anchor 4");
            w.clearStepAnchor(4);
            check(w.recordStepAndPickState(null, 4, 0, 3.5, 65.0, 0.5, 3.2, 65.0, 0.2, 3.8, 66.8, 0.8) == 0,
                "i2198: no phantom step after sneak");
            check(w.recordStepAndPickState(null, 4, 0, 9.0, 65.0, 0.5, 8.7, 65.0, 0.2, 9.3, 66.8, 0.8) == 0,
                "i2198: no phantom step after >4-block teleport");

            // 6. Edge fallback (foot center at z=1.15 outside [0,1], footprint [0.85, 1.45] still on stone).
            Mc264BlockCollider.SupportHit edge = w.findSupportingBlock(null, 0, 7.5, 65.0, 1.15, 7.2, 65.0, 0.85, 7.8, 66.8, 1.45);
            check(edge != null && edge.stateId() == STONE, "i2198: edge footprint fallback selects stone");
        } finally {
            w.reset();
        }
    }

    private static void testBlockColliderProjectiles2196() {
        Mc264BlockCollider.resetServer();
        try {
            check(!Mc264BlockCollider.hasServerProjectileVolumes(), "i2196: fast-path off initially");
            check(ServerPolicyCodec.COLLIDER_POSE_HIT_PROJECTILES == (1 << 7), "i2196: flag bit 7");
            check(ServerPolicyCodec.isValidColliderPoseFlags(ServerPolicyCodec.COLLIDER_POSE_HIT_PROJECTILES, 0L),
                "i2196: flag accepted on server pose");
            check((ClientVfxCodec.SCENE_POSE_COLLIDE_FLAGS_MASK & ServerPolicyCodec.COLLIDER_POSE_HIT_PROJECTILES) == 0,
                "i2196: flag not in client SCENE_POSE_COLLIDE_FLAGS_MASK");

            Mc264BlockCollider.ShapeResolver res = sid -> switch (sid) {
                case 1 -> Mc264BlockCollider.FULL_BLOCK_BOXES;
                case 2 -> new double[] { 0.0, 0.0, 0.0, 1.0, 1.0, 0.125 }; // thin wall
                default -> Mc264BlockCollider.EMPTY_BOXES;
            };
            Mc264BlockCollider.ColliderWorld srv = Mc264BlockCollider.SERVER;
            byte[] cube = encodeSceneBlocks(new int[][] { { 0, 0, 0, 1 } });
            check(srv.upsertChunk(1, 1, 0, 1, 0, 1, cube, 0, res), "i2196: upsert cube");

            // Default pose (without COLLIDER_POSE_HIT_PROJECTILES) does NOT intercept projectiles.
            srv.applyPose(1, 1, Mc264BlockCollider.Pose.create(0, 0, 0, 80, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(!Mc264BlockCollider.hasServerProjectileVolumes(), "i2196: opt-in only");
            check(Mc264BlockCollider.findCloserProjectileHit(srv, 0, 0.5, 80.5, -2.0, 0.5, 80.5, 5.0, 5.0) == null,
                "i2196: non-opted volume ignored");

            // Opt in at (0, 80, 0) with terrain stone at z = 3 (dist = 5.0 from z = -2): posed cube wins at dist = 2.0.
            srv.applyPose(1, 1, Mc264BlockCollider.Pose.create(
                0, ServerPolicyCodec.COLLIDER_POSE_HIT_PROJECTILES, 0, 80, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(Mc264BlockCollider.hasServerProjectileVolumes(), "i2196: fast-path on (same-bucket reindex)");
            Mc264BlockCollider.RayHit h = Mc264BlockCollider.findCloserProjectileHit(
                srv, 0, 0.5, 80.5, -2.0, 0.5, 80.5, 5.0, 5.0);
            check(h != null && h.volumeId() == 1 && h.localFace() == 2 && Math.abs(h.dist() - 2.0) < 1e-9,
                "i2196: posed cube beats farther terrain at dist 2.0");

            // Earlier terrain obstacle at dist = 1.5 wins; tied terrain at dist = 2.0 also wins.
            check(Mc264BlockCollider.findCloserProjectileHit(srv, 0, 0.5, 80.5, -2.0, 0.5, 80.5, 5.0, 1.5) == null,
                "i2196: earlier terrain wins");
            check(Mc264BlockCollider.findCloserProjectileHit(srv, 0, 0.5, 80.5, -2.0, 0.5, 80.5, 5.0, 2.0) == null,
                "i2196: tied terrain wins");

            // High-speed projectile (100 blocks/tick) crossing a rotated thin 0.125-thick plate.
            byte[] thin = encodeSceneBlocks(new int[][] { { 0, 0, 0, 2 } });
            check(srv.upsertChunk(1, 2, 0, 1, 0, 1, thin, 0, res), "i2196: upsert thin");
            double s45 = Math.sqrt(0.5);
            srv.applyPose(1, 2, Mc264BlockCollider.Pose.create(
                0, ServerPolicyCodec.COLLIDER_POSE_HIT_PROJECTILES, 20, 80, 20, 0.5, 0.5, 0.0625, 0, s45, 0, s45, 1.0, null));
            Mc264BlockCollider.RayHit ht = Mc264BlockCollider.findCloserProjectileHit(
                srv, 0, -30.0, 80.0, 20.0, 70.0, 80.0, 20.0, Double.POSITIVE_INFINITY);
            check(ht != null && ht.volumeId() == 2 && Math.abs(ht.dist() - 49.9375) < 1e-6,
                "i2196: high-speed hits rotated thin plate");

            // Intangible turns off projectile hit and drops fast-path when all cleared.
            srv.applyPose(1, 1, Mc264BlockCollider.Pose.create(
                0, ServerPolicyCodec.COLLIDER_POSE_HIT_PROJECTILES | ServerPolicyCodec.COLLIDER_POSE_INTANGIBLE,
                0, 80, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(Mc264BlockCollider.findCloserProjectileHit(srv, 0, 0.5, 80.5, -2.0, 0.5, 80.5, 5.0, 5.0) == null,
                "i2196: intangible skipped");
            check(Mc264BlockCollider.hasServerProjectileVolumes(), "i2196: v2 still active");
            check(srv.freeVolume(Mc264BlockCollider.volumeKey(1, 2)), "i2196: free v2");
            check(!Mc264BlockCollider.hasServerProjectileVolumes(), "i2196: fast-path off after free");
        } finally {
            Mc264BlockCollider.resetServer();
        }
    }

    private static void testBlockColliderCompressions2199() {
        Mc264BlockCollider.resetServer();
        Mc264ClientBlockCollider.reset();
        try {
            check(ServerPolicyCodec.COLLIDER_POSE_REPORT_COMPRESSION == (1 << 8), "i2199: flag bit 8");
            check(ServerPolicyCodec.isValidColliderPoseFlags(ServerPolicyCodec.COLLIDER_POSE_REPORT_COMPRESSION, 0L),
                "i2199: flag accepted on server pose");
            check((ClientVfxCodec.SCENE_POSE_COLLIDE_FLAGS_MASK & ServerPolicyCodec.COLLIDER_POSE_REPORT_COMPRESSION) == 0,
                "i2199: flag not in client SCENE_POSE_COLLIDE_FLAGS_MASK");

            // Host-sync handler validation.
            byte[] in = new byte[16];
            byte[] out = new byte[4 + 64 * ServerPolicyCodec.BLOCK_COLLIDER_COMPRESSION_BYTES];
            check(Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS, in, 15, out, out.length)
                == HostCallCodec.HC_ERR_BAD_ARG, "i2199: short req rejected");
            check(Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS, in, 16, out, 3)
                == HostCallCodec.HC_ERR_TOO_SMALL, "i2199: tiny out rejected");
            HostCallCodec.putLe32(in, 12, 1);
            check(Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS, in, 16, out, out.length)
                == HostCallCodec.HC_ERR_BAD_ARG, "i2199: nonzero pad rejected");
            HostCallCodec.putLe32(in, 12, 0);
            check(Mc264ServerPolicy.handleSyncCall(null, ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS, in, 16, out, out.length) == 4
                && HostCallCodec.getLe32(out, 0) == 0, "i2199: null adapter returns empty 4B");

            // 3x1x3 floor (slot 2, id 7) and fixed 3x1x3 ceiling (slot 1, id 10) at y = 82.
            Mc264BlockCollider.ShapeResolver full = sid -> sid == 0
                ? Mc264BlockCollider.EMPTY_BOXES
                : Mc264BlockCollider.FULL_BLOCK_BOXES;
            int[][] cells = new int[9][];
            int ci = 0;
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    cells[ci++] = new int[] { x, 0, z, 1 };
                }
            }
            byte[] slab = encodeSceneBlocks(cells);
            Mc264BlockCollider.ColliderWorld srv = Mc264BlockCollider.SERVER;
            check(srv.upsertChunk(1, 10, 0, 9, 0, 9, slab, 0, full), "i2199: upsert ceiling");
            check(srv.upsertChunk(2, 7, 0, 9, 0, 9, slab, 0, full), "i2199: upsert floor");
            srv.applyPose(1, 10, Mc264BlockCollider.Pose.create(0, 0, 0, 82.0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            int rep = ServerPolicyCodec.COLLIDER_POSE_REPORT_COMPRESSION;
            srv.applyPose(2, 7, Mc264BlockCollider.Pose.create(0, rep, 0, 79.0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));

            // 1. Unobstructed rise (79.0 -> 79.15, entity maxY 81.8 -> 81.95 <= 82.0): no event.
            Mc264BlockCollider.PoseTransition trFree = srv.applyPose(2, 7,
                Mc264BlockCollider.Pose.create(0, rep, 0, 79.15, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.computeCarryAndPush(srv, null, null, 99, trFree, 0.5, 80.0, 0.5, 0.2, 80.0, 0.2, 0.8, 81.8, 0.8, 0.0f);
            check(srv.encodeCompressions(0L, 16, out) == 4 && HostCallCodec.getLe32(out, 0) == 0,
                "i2199: unobstructed rise suppressed");

            // 2. Pinned rise WITHOUT opt-in flag: no event.
            srv.beginTick();
            Mc264BlockCollider.PoseTransition trNoFlag = srv.applyPose(2, 7,
                Mc264BlockCollider.Pose.create(0, 0, 0, 79.5, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.computeCarryAndPush(srv, null, null, 99, trNoFlag, 0.5, 80.15, 0.5, 0.2, 80.15, 0.2, 0.8, 81.95, 0.8, 0.0f);
            check(srv.encodeCompressions(0L, 16, out) == 4 && HostCallCodec.getLe32(out, 0) == 0,
                "i2199: non-opted pinned rise suppressed");

            // 3. Teleport and intangible poses WITH opt-in flag: suppressed.
            srv.beginTick();
            srv.applyPose(2, 7, Mc264BlockCollider.Pose.create(0, rep | ServerPolicyCodec.COLLIDER_POSE_TELEPORT,
                0, 79.2, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.PoseTransition trTp = srv.applyPose(2, 7,
                Mc264BlockCollider.Pose.create(0, rep | ServerPolicyCodec.COLLIDER_POSE_TELEPORT,
                    0, 79.5, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.computeCarryAndPush(srv, null, null, 99, trTp, 0.5, 80.2, 0.5, 0.2, 80.2, 0.2, 0.8, 82.0, 0.8, 0.0f);
            Mc264BlockCollider.PoseTransition trInt = srv.applyPose(2, 7,
                Mc264BlockCollider.Pose.create(0, rep | ServerPolicyCodec.COLLIDER_POSE_INTANGIBLE,
                    0, 79.6, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.computeCarryAndPush(srv, null, null, 99, trInt, 0.5, 80.2, 0.5, 0.2, 80.2, 0.2, 0.8, 82.0, 0.8, 0.0f);
            check(srv.encodeCompressions(0L, 16, out) == 4 && HostCallCodec.getLe32(out, 0) == 0,
                "i2199: teleport & intangible suppressed");

            // 4. Pinned rise WITH opt-in flag (79.2 -> 79.5, entity pinned at y=80.2..82.0 against ceiling y=82): recorded!
            srv.beginTick();
            srv.applyPose(2, 7, Mc264BlockCollider.Pose.create(0, rep, 0, 79.2, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.PoseTransition trCrush = srv.applyPose(2, 7,
                Mc264BlockCollider.Pose.create(0, rep, 0, 79.5, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.computeCarryAndPush(srv, null, null, 99, trCrush, 0.5, 80.2, 0.5, 0.2, 80.2, 0.2, 0.8, 82.0, 0.8, 0.0f);
            int nBytes = srv.encodeCompressions(0L, 16, out);
            check(nBytes == 52 && HostCallCodec.getLe32(out, 0) == 1, "i2199: 1 compression recorded");
            check(HostCallCodec.getLe64(out, 4) == 1L, "i2199: seq == 1");
            check(HostCallCodec.getLe64(out, 12) == ((1L << 32) | 99L), "i2199: entity handle");
            check(HostCallCodec.getLe32(out, 20) == 2 && HostCallCodec.getLe32(out, 24) == 7, "i2199: owner/volume");
            check(HostCallCodec.getLe32(out, 28) == 0, "i2199: dim == 0");
            float depth = Float.intBitsToFloat(HostCallCodec.getLe32(out, 32));
            float py = Float.intBitsToFloat(HostCallCodec.getLe32(out, 40));
            check(depth > 0.25f && depth < 0.35f && py > 0.25f, "i2199: depth/pushY ~0.3 got " + depth + "/" + py);
            check(HostCallCodec.getLe32(out, 48) == 0, "i2199: pad == 0");
            check(srv.encodeCompressions(1L, 16, out) == 4 && HostCallCodec.getLe32(out, 0) == 0,
                "i2199: after_seq=1 empty");

            // 5. Resolved overlap after ceiling is freed: no new event.
            srv.beginTick();
            check(srv.freeVolume(Mc264BlockCollider.volumeKey(1, 10)), "i2199: free ceiling");
            Mc264BlockCollider.PoseTransition trResolved = srv.applyPose(2, 7,
                Mc264BlockCollider.Pose.create(0, rep, 0, 79.6, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.computeCarryAndPush(srv, null, null, 99, trResolved, 0.5, 80.2, 0.5, 0.2, 80.2, 0.2, 0.8, 82.0, 0.8, 0.0f);
            check(srv.encodeCompressions(1L, 16, out) == 4 && HostCallCodec.getLe32(out, 0) == 0,
                "i2199: resolved push-out suppressed");

            // 6. Client-side world never records compressions.
            Mc264BlockCollider.ColliderWorld cli = Mc264BlockCollider.CLIENT;
            check(cli.upsertChunk(1, 10, 0, 9, 0, 9, slab, 0, full), "i2199: cli ceiling");
            check(cli.upsertChunk(2, 7, 0, 9, 0, 9, slab, 0, full), "i2199: cli floor");
            cli.applyPose(1, 10, Mc264BlockCollider.Pose.create(0, 0, 0, 82.0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            cli.applyPose(2, 7, Mc264BlockCollider.Pose.create(0, rep, 0, 79.2, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.PoseTransition trCli = cli.applyPose(2, 7,
                Mc264BlockCollider.Pose.create(0, rep, 0, 79.5, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.computeCarryAndPush(cli, null, null, 99, trCli, 0.5, 80.2, 0.5, 0.2, 80.2, 0.2, 0.8, 82.0, 0.8, 0.0f);
            check(cli.encodeCompressions(0L, 16, out) == 4 && HostCallCodec.getLe32(out, 0) == 0,
                "i2199: client world suppressed");

            // 7. Per-tick cap (128), beginTick reset, and ring cap (256) wraparound.
            Mc264BlockCollider.resetServer();
            for (int i = 0; i < 200; i++) {
                srv.recordCompression(i + 1, 1, 1, 0, 0.2f, 0.0f, 0.2f, 0.0f);
            }
            check(srv.encodeCompressions(127L, 64, out) == 52 && HostCallCodec.getLe64(out, 4) == 128L,
                "i2199: per-tick cap 128");
            srv.beginTick();
            for (int i = 0; i < 128; i++) {
                srv.recordCompression(i + 1, 1, 1, 0, 0.2f, 0.0f, 0.2f, 0.0f);
            }
            srv.beginTick();
            for (int i = 0; i < 10; i++) {
                srv.recordCompression(i + 1, 1, 1, 0, 0.2f, 0.0f, 0.2f, 0.0f);
            }
            // Total 266 recorded; ring retains 256 -> oldest is seq 11, newest is seq 266.
            check(srv.encodeCompressions(0L, 1, out) == 52 && HostCallCodec.getLe64(out, 4) == 11L,
                "i2199: ring wrap oldest seq 11");
            check(srv.encodeCompressions(265L, 64, out) == 52 && HostCallCodec.getLe64(out, 4) == 266L,
                "i2199: ring wrap newest seq 266");
        } finally {
            Mc264BlockCollider.resetServer();
            Mc264ClientBlockCollider.reset();
        }
    }

    private static void testBlockColliderTiltedSlopes2275() {
        Mc264BlockCollider.ShapeResolver full = sid -> sid == 1
            ? Mc264BlockCollider.FULL_BLOCK_BOXES : Mc264BlockCollider.EMPTY_BOXES;
        // 9x1x9 flat deck with top surface at local y = 0 (blocks at y = -1, x/z in [-4, 4]).
        int n = 81;
        short[] xs = new short[n], ys = new short[n], zs = new short[n];
        int[] sids = new int[n];
        int k = 0;
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                xs[k] = (short) x;
                ys[k] = -1;
                zs[k] = (short) z;
                sids[k] = 1;
                k++;
            }
        }
        Mc264BlockCollider.VolumeGeometry deck = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
            n, xs, ys, zs, sids, full);

        Mc264BlockCollider.ColliderWorld w = new Mc264BlockCollider.ColliderWorld(true);
        try {
            check(w.syncFromScene(0, 1, 1, deck, n), "i2275: sync deck");
            double grav = -0.0784;
            double walk = 0.216;

            // 1. Standing still (20 ticks) on 3, 15, 30, 44, and 44.9 deg tilts around Z and X: zero slide.
            for (double deg : new double[] { 3.0, 15.0, 30.0, 44.0, 44.9 }) {
                double half = Math.toRadians(deg) * 0.5;
                for (int axis = 0; axis < 2; axis++) {
                    double qx = axis == 1 ? Math.sin(half) : 0.0;
                    double qz = axis == 0 ? Math.sin(half) : 0.0;
                    Mc264BlockCollider.Pose p = Mc264BlockCollider.Pose.create(
                        0, 0, 0.0, 64.0, 0.0, 0.0, 0.0, 0.0, qx, 0.0, qz, Math.cos(half), 1.0, null);
                    w.applyPose(0, 1, p);
                    double x = 0.0, y = 64.0, z = 0.0;
                    for (int t = 0; t < 20; t++) {
                        double[] out = w.collideBox(null, 0, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3,
                            0.0, grav, 0.0, 0.0, grav, 0.0, true, 0.6f, 0.0, grav, 0.0);
                        check(out != null, "i2275: stand hit deg=" + deg + " axis=" + axis);
                        check(out[0] == 0.0 && out[2] == 0.0, "i2275: zero XZ slide deg=" + deg + " axis=" + axis);
                        check(Math.abs(out[1]) < 1.0e-9, "i2275: zero Y drift deg=" + deg + " got=" + out[1]);
                        check(out[3] == 0.0 && out[4] == 1.0, "i2275: supported without wallBlocked deg=" + deg);
                        x += out[0]; y += out[1]; z += out[2];
                    }
                    check(!w.intersectsAny(null, 0, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3),
                        "i2275: no overlap standing deg=" + deg);
                }
            }

            // 2. Falling straight down from 0.2 above a 15 deg deck lands vertically with zero sideways drift.
            {
                double half = Math.toRadians(15.0) * 0.5;
                w.applyPose(0, 1, Mc264BlockCollider.Pose.create(
                    0, 0, 0.0, 64.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, Math.sin(half), Math.cos(half), 1.0, null));
                double[] out = w.collideBox(null, 0, -0.3, 64.2, -0.3, 0.3, 66.0, 0.3,
                    0.0, -0.5, 0.0, 0.0, -0.5, 0.0, false, 0.6f, 0.0, -0.5, 0.0);
                check(out != null && out[0] == 0.0 && out[2] == 0.0, "i2275: vertical drop keeps XZ");
                checkNear(-0.2f, (float) out[1], 1.0e-5f, "i2275: vertical drop stops at deck");
                check(out[4] == 1.0 && out[3] == 0.0, "i2275: vertical drop grounded");
                check(!w.intersectsAny(null, 0, -0.3, 64.2 + out[1], -0.3, 0.3, 66.0 + out[1], 0.3),
                    "i2275: vertical drop no overlap");
            }

            // 3. Walking uphill, downhill, and diagonally on 3, 15, 30 deg preserves exact XZ speed.
            for (double deg : new double[] { 3.0, 15.0, 30.0 }) {
                double rad = Math.toRadians(deg);
                double half = rad * 0.5;
                w.applyPose(0, 1, Mc264BlockCollider.Pose.create(
                    0, 0, 0.0, 64.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, Math.sin(half), Math.cos(half), 1.0, null));
                // Uphill (+X) for 5 ticks.
                double x = 0.0, y = 64.0, z = 0.0;
                for (int t = 0; t < 5; t++) {
                    double[] up = w.collideBox(null, 0, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3,
                        walk, grav, 0.0, walk, grav, 0.0, true, 0.6f, walk, grav, 0.0);
                    check(up != null, "i2275: uphill hit deg=" + deg);
                    check(up[0] == walk && up[2] == 0.0, "i2275: uphill exact XZ deg=" + deg + " got=" + up[0]);
                    checkNear((float) (walk * Math.tan(rad)), (float) up[1], 1.0e-5f, "i2275: uphill Y deg=" + deg);
                    check(up[3] == 0.0 && up[4] == 1.0, "i2275: uphill no wallBlocked deg=" + deg);
                    x += up[0]; y += up[1]; z += up[2];
                    check(!w.intersectsAny(null, 0, x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3),
                        "i2275: uphill no overlap deg=" + deg + " t=" + t);
                }
                // Downhill (-X) from origin.
                double[] dn = w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    -walk, grav, 0.0, -walk, grav, 0.0, true, 0.6f, -walk, grav, 0.0);
                if (walk * Math.sin(rad) < -grav * Math.cos(rad)) {
                    check(dn != null && dn[0] == -walk && dn[2] == 0.0, "i2275: downhill exact XZ deg=" + deg);
                    checkNear((float) (-walk * Math.tan(rad)), (float) dn[1], 1.0e-5f, "i2275: downhill Y deg=" + deg);
                    check(dn[3] == 0.0 && dn[4] == 1.0, "i2275: downhill grounded deg=" + deg);
                } else {
                    // 30 deg: one tick of gravity stays above the dropping slope, so full XZ is unobstructed.
                    check(dn == null, "i2275: 30 deg downhill step-off unobstructed");
                }
                // Diagonal (+0.15, grav, +0.15).
                double[] dg = w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    0.15, grav, 0.15, 0.15, grav, 0.15, true, 0.6f, 0.15, grav, 0.15);
                check(dg != null && dg[0] == 0.15 && dg[2] == 0.15 && dg[3] == 0.0 && dg[4] == 1.0,
                    "i2275: diagonal exact XZ deg=" + deg);
                checkNear((float) (0.15 * Math.tan(rad)), (float) dg[1], 1.0e-5f, "i2275: diagonal Y deg=" + deg);
            }

            // 4. Jumping uphill on 15 deg is not clamped down to the slope.
            {
                double half = Math.toRadians(15.0) * 0.5;
                w.applyPose(0, 1, Mc264BlockCollider.Pose.create(
                    0, 0, 0.0, 64.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, Math.sin(half), Math.cos(half), 1.0, null));
                double[] jmp = w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    walk, 0.42, 0.0, walk, 0.42, 0.0, true, 0.6f, walk, 0.42, 0.0);
                check(jmp == null, "i2275: jump uphill unobstructed");
                // Vanilla-blocked upward Y (reqY=0.2, vanY=0.0) clamps uphill climb without penetrating the slope.
                double[] ceil = w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    walk, 0.2, 0.0, walk, 0.0, 0.0, true, 0.6f, walk, 0.2, 0.0);
                check(ceil != null && ceil[1] <= 1.0e-9, "i2275: blockPosY respected on uphill slope");
                check(!w.intersectsAny(null, 0, -0.3 + ceil[0], 64.0 + ceil[1], -0.3 + ceil[2],
                    0.3 + ceil[0], 65.8 + ceil[1], 0.3 + ceil[2]), "i2275: blockPosY no slope overlap");
                // NaN input produces no NaN output.
                check(w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    Double.NaN, grav, 0.0, Double.NaN, grav, 0.0, true, 0.6f, 0.0, grav, 0.0) == null,
                    "i2275: NaN delta ignored");
            }

            // 5. Scaled (0.5, 2.0) and inverted (180 + 15 deg, upSign == -1) tilted decks.
            for (double scale : new double[] { 0.5, 2.0 }) {
                double rad = Math.toRadians(15.0);
                double half = rad * 0.5;
                w.applyPose(0, 1, Mc264BlockCollider.Pose.create(
                    0, 0, 0.0, 64.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, Math.sin(half), Math.cos(half), scale, null));
                double[] st = w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    0.0, grav, 0.0, 0.0, grav, 0.0, true, 0.6f, 0.0, grav, 0.0);
                check(st != null && st[0] == 0.0 && st[2] == 0.0 && Math.abs(st[1]) < 1.0e-9,
                    "i2275: scaled stand scale=" + scale);
                double[] up = w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    walk, grav, 0.0, walk, grav, 0.0, true, 0.6f, walk, grav, 0.0);
                check(up != null && up[0] == walk, "i2275: scaled uphill XZ scale=" + scale);
                checkNear((float) (walk * Math.tan(rad)), (float) up[1], 1.0e-5f, "i2275: scaled uphill Y scale=" + scale);
            }
            {
                // Inverted deck: local y = -1 becomes the top face when rotated 195 deg around Z (pivot at y = -1).
                double half = Math.toRadians(195.0) * 0.5;
                Mc264BlockCollider.Pose inv = Mc264BlockCollider.Pose.create(
                    0, 0, 0.0, 64.0, 0.0, 0.0, -1.0, 0.0, 0.0, 0.0, Math.sin(half), Math.cos(half), 1.0, null);
                check(inv != null && inv.upAxis == 1 && inv.upSign == -1, "i2275: inverted upSign=-1");
                w.applyPose(0, 1, inv);
                double[] st = w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    0.0, grav, 0.0, 0.0, grav, 0.0, true, 0.6f, 0.0, grav, 0.0);
                check(st != null && st[0] == 0.0 && st[2] == 0.0 && Math.abs(st[1]) < 1.0e-9 && st[4] == 1.0,
                    "i2275: inverted tilted stand zero slide");
            }

            // 6. Wall on a 15 deg tilted deck blocks uphill walking with zero tunneling.
            {
                short[] wxs = new short[n + 6], wys = new short[n + 6], wzs = new short[n + 6];
                int[] wsids = new int[n + 6];
                System.arraycopy(xs, 0, wxs, 0, n);
                System.arraycopy(ys, 0, wys, 0, n);
                System.arraycopy(zs, 0, wzs, 0, n);
                System.arraycopy(sids, 0, wsids, 0, n);
                int wi = n;
                for (int wy = 0; wy < 2; wy++) {
                    for (int wz = -1; wz <= 1; wz++) {
                        wxs[wi] = 1; wys[wi] = (short) wy; wzs[wi] = (short) wz; wsids[wi] = 1; wi++;
                    }
                }
                Mc264BlockCollider.VolumeGeometry walled = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
                    wi, wxs, wys, wzs, wsids, full);
                w.syncFromScene(0, 2, 1, walled, wi);
                double half = Math.toRadians(15.0) * 0.5;
                Mc264BlockCollider.Pose wp = Mc264BlockCollider.Pose.create(
                    0, 0, 100.0, 64.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, Math.sin(half), Math.cos(half), 1.0, null);
                w.applyPose(0, 2, wp);
                // Place foot at local (0.6, 0, 0.5), 0.1 blocks before wall at local x = 1.0 (half-width 0.3).
                double[] pt = new double[3];
                wp.localToWorld(0.6, 0.0, 0.5, pt);
                double[] hit = w.collideBox(null, 0, pt[0] - 0.3, pt[1], pt[2] - 0.3, pt[0] + 0.3, pt[1] + 1.8, pt[2] + 0.3,
                    0.5, grav, 0.0, 0.5, grav, 0.0, true, 0.6f, 0.5, grav, 0.0);
                check(hit != null && hit[3] == 1.0 && hit[0] < 0.2, "i2275: tilted wall blocks uphill");
                check(!w.intersectsAny(null, 0, pt[0] - 0.3 + hit[0], pt[1] + hit[1], pt[2] - 0.3 + hit[2],
                    pt[0] + 0.3 + hit[0], pt[1] + 1.8 + hit[1], pt[2] + 0.3 + hit[2]),
                    "i2275: no tunneling through wall on tilted deck");
            }

            // 7. Exact 45 deg (walkable) vs 50 deg (steep, slides) around diagonal horizontal axis (1, 0, 1)/sqrt(2),
            //    where upAxis stays 1 (|r11| = cos(theta) > sin(theta)/sqrt(2) = |r10| = |r12|).
            {
                double invSqrt2 = Math.sqrt(0.5);
                double h45 = Math.toRadians(45.0) * 0.5;
                double s45 = Math.sin(h45) * invSqrt2;
                Mc264BlockCollider.Pose p45 = Mc264BlockCollider.Pose.create(
                    0, 0, 0.0, 64.0, 0.0, 0.0, 0.0, 0.0, s45, 0.0, s45, Math.cos(h45), 1.0, null);
                check(p45 != null && p45.upAxis == 1, "i2275: 45 deg diagonal keeps upAxis=1");
                w.applyPose(0, 1, p45);
                double[] st45 = w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    0.0, grav, 0.0, 0.0, grav, 0.0, true, 0.6f, 0.0, grav, 0.0);
                check(st45 != null && st45[0] == 0.0 && st45[2] == 0.0 && Math.abs(st45[1]) < 1.0e-9,
                    "i2275: exact 45 deg diagonal does not slide");

                double h50 = Math.toRadians(50.0) * 0.5;
                double s50 = Math.sin(h50) * invSqrt2;
                Mc264BlockCollider.Pose steep = Mc264BlockCollider.Pose.create(
                    0, 0, 0.0, 64.0, 0.0, 0.0, 0.0, 0.0, s50, 0.0, s50, Math.cos(h50), 1.0, null);
                check(steep != null && steep.upAxis == 1
                    && steep.upWorldY() < Mc264BlockCollider.WALKABLE_SLOPE_MIN_UP_DOT,
                    "i2275: 50 deg diagonal keeps upAxis=1 and is steeper than 45 deg");
                w.applyPose(0, 1, steep);
                double[] sl = w.collideBox(null, 0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    0.0, grav, 0.0, 0.0, grav, 0.0, true, 0.6f, 0.0, grav, 0.0);
                check(sl != null && Math.hypot(sl[0], sl[2]) > 0.01, "i2275: steep 50 deg slope still slides");
            }

            // 8. 60 deg single-axis tilt around Z flips upAxis to X and blocks horizontal travel as a wall.
            {
                double half = Math.toRadians(60.0) * 0.5;
                Mc264BlockCollider.Pose p60 = Mc264BlockCollider.Pose.create(
                    0, 0, 0.0, 64.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, Math.sin(half), Math.cos(half), 1.0, null);
                check(p60 != null && p60.upAxis == 0, "i2275: 60 deg flips upAxis to X");
                w.applyPose(0, 1, p60);
                double[] pt = new double[3];
                p60.localToWorld(0.0, 0.35, 0.0, pt);
                double[] blk = w.collideBox(null, 0, pt[0] - 0.3, pt[1], pt[2] - 0.3, pt[0] + 0.3, pt[1] + 1.8, pt[2] + 0.3,
                    0.5, 0.0, 0.0, 0.5, 0.0, 0.0, true, 0.6f, 0.5, 0.0, 0.0);
                check(blk != null && blk[3] == 1.0 && blk[0] < 0.25, "i2275: 60 deg tilted deck blocks as wall");
            }
        } finally {
            w.reset();
        }
    }

    private static void testBlockColliderAirborneCarry2276() {
        Mc264BlockCollider.ShapeResolver full = sid -> sid == 1
            ? Mc264BlockCollider.FULL_BLOCK_BOXES : Mc264BlockCollider.EMPTY_BOXES;
        // 9x1x9 ship deck: blocks at y = -1, x/z in [-4, 4] (solid x/z in [-4, 5], y in [-1, 0]).
        int n = 81;
        short[] xs = new short[n], ys = new short[n], zs = new short[n];
        int[] sids = new int[n];
        int k = 0;
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                xs[k] = (short) x; ys[k] = -1; zs[k] = (short) z; sids[k] = 1; k++;
            }
        }
        Mc264BlockCollider.VolumeGeometry deck = Mc264BlockCollider.VolumeGeometry.buildFromArrays(
            n, xs, ys, zs, sids, full);

        // 1. Eligibility predicate rejects every disqualifying state.
        check(Mc264BlockCollider.isAirCarryStateEligible(false, false, false, false, false, false, false, false),
            "i2276: normal airborne eligible");
        check(!Mc264BlockCollider.isAirCarryStateEligible(true, false, false, false, false, false, false, false), "i2276: removed");
        check(!Mc264BlockCollider.isAirCarryStateEligible(false, true, false, false, false, false, false, false), "i2276: noPhysics");
        check(!Mc264BlockCollider.isAirCarryStateEligible(false, false, true, false, false, false, false, false), "i2276: spectator");
        check(!Mc264BlockCollider.isAirCarryStateEligible(false, false, false, true, false, false, false, false), "i2276: riding");
        check(!Mc264BlockCollider.isAirCarryStateEligible(false, false, false, false, true, false, false, false), "i2276: swimming");
        check(!Mc264BlockCollider.isAirCarryStateEligible(false, false, false, false, false, true, false, false), "i2276: inLiquid");
        check(!Mc264BlockCollider.isAirCarryStateEligible(false, false, false, false, false, false, true, false), "i2276: fallFlying");
        check(!Mc264BlockCollider.isAirCarryStateEligible(false, false, false, false, false, false, false, true), "i2276: creativeFlying");

        // 2. clampReleaseVelocity handles zero, NaN, Infinity, extreme finite values, and clamping.
        check(Mc264BlockCollider.clampReleaseVelocity(0.0, 0.0, 0.0) == null, "i2276: clamp zero");
        check(Mc264BlockCollider.clampReleaseVelocity(Double.NaN, 0.0, 0.0) == null, "i2276: clamp NaN");
        check(Mc264BlockCollider.clampReleaseVelocity(0.0, Double.POSITIVE_INFINITY, 0.0) == null, "i2276: clamp Inf");
        double[] cBig = Mc264BlockCollider.clampReleaseVelocity(3.0e200, 0.0, 4.0e200);
        check(cBig != null && Double.isFinite(cBig[0]) && Double.isFinite(cBig[2]), "i2276: clamp overflow-safe");
        checkNear(2.4f, (float) cBig[0], 1.0e-5f, "i2276: clamp dir X");
        checkNear(3.2f, (float) cBig[2], 1.0e-5f, "i2276: clamp dir Z");

        // 3. Jump on a moving AND turning ship: lands at the exact same local (x, z) without setting ground.
        Mc264BlockCollider.ColliderWorld w = new Mc264BlockCollider.ColliderWorld(true);
        try {
            int pid = 99;
            long key1 = Mc264BlockCollider.volumeKey(0, 1);
            check(w.syncFromScene(0, 1, 1, deck, n), "i2276: sync deck");
            double sx = 0.0, sy = 64.0, sz = 0.0, shipYawRad = 0.0;
            Mc264BlockCollider.Pose p = Mc264BlockCollider.Pose.create(0, 0, sx, sy, sz, 0, 0, 0, 0, 0, 0, 1, 1.0, null);
            w.applyPose(0, 1, p);
            double px = 2.0, py = 64.0, pz = 0.0;
            float pyaw = 0.0f;

            // Tick 0: standing carry records carrier.
            w.beginTick();
            sx += 0.6; sy += 0.05; sz -= 0.2; shipYawRad -= Math.toRadians(5.0);
            Mc264BlockCollider.Pose pNext = Mc264BlockCollider.Pose.create(
                0, 0, sx, sy, sz, 0, 0, 0, 0, Math.sin(shipYawRad * 0.5), 0, Math.cos(shipYawRad * 0.5), 1.0, null);
            Mc264BlockCollider.PoseTransition tr = w.applyPose(0, 1, pNext);
            Mc264BlockCollider.CarryStep cs = Mc264BlockCollider.computeCarryAndPush(
                w, null, null, pid, tr, px, py, pz, px - 0.3, py, pz - 0.3, px + 0.3, py + 1.8, pz + 0.3,
                pyaw, null, true, true, true);
            check(cs != null && cs.carried() && cs.ground() && !cs.airborne(), "i2276: standing carry");
            check(w.airCarryVolumeKey() == key1, "i2276: carrier recorded");
            px = cs.x(); py = cs.y(); pz = cs.z(); pyaw += cs.dYaw();

            // Ticks 1..6: jump arc (relative height above deck: 0.42, 0.76, 1.02, 1.20, 0.80, 0.30).
            double[] relHeights = new double[] { 0.42, 0.76, 1.02, 1.20, 0.80, 0.30 };
            for (int t = 0; t < relHeights.length; t++) {
                w.beginTick();
                py = sy + relHeights[t];
                sx += 0.6; sy += 0.05; sz -= 0.2; shipYawRad -= Math.toRadians(5.0);
                pNext = Mc264BlockCollider.Pose.create(
                    0, 0, sx, sy, sz, 0, 0, 0, 0, Math.sin(shipYawRad * 0.5), 0, Math.cos(shipYawRad * 0.5), 1.0, null);
                tr = w.applyPose(0, 1, pNext);
                cs = Mc264BlockCollider.computeCarryAndPush(
                    w, null, null, pid, tr, px, py, pz, px - 0.3, py, pz - 0.3, px + 0.3, py + 1.8, pz + 0.3,
                    pyaw, null, true, true, false);
                check(cs != null && cs.carried() && cs.airborne() && !cs.ground(), "i2276: airborne carry t=" + t);
                checkNear(5.0f, cs.dYaw(), 1.0e-3f, "i2276: airborne yaw turn t=" + t);
                check(cs.releaseVx() == 0.0 && cs.releaseVy() == 0.0 && cs.releaseVz() == 0.0, "i2276: no premature release");
                px = cs.x(); py = cs.y(); pz = cs.z(); pyaw += cs.dYaw();
                double[] lp = new double[3];
                pNext.worldToLocal(px, py, pz, lp);
                checkNear(2.0f, (float) lp[0], 1.0e-4f, "i2276: local X preserved t=" + t);
                checkNear((float) relHeights[t], (float) lp[1], 1.0e-4f, "i2276: local Y preserved t=" + t);
                checkNear(0.0f, (float) lp[2], 1.0e-4f, "i2276: local Z preserved t=" + t);
            }

            // 4. Leaving proximity (horizontal, above, below) imparts linear velocity ONCE and clears.
            double[][] exits = new double[][] {
                { 7.5, 65.0, 0.0 },  // > 1.5 blocks past x = 5.0 (7.5 - 0.3 - 1.5 = 5.7 > 5.0)
                { 0.0, 68.5, 0.0 },  // > 4.0 blocks above y = 64.0
                { 0.0, 61.0, 0.0 },  // > 1.0 block below y = 63.0 (head at 62.8, clear of deck underside)
            };
            for (int ei = 0; ei < exits.length; ei++) {
                w.clearAirCarry();
                w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 0.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                w.beginTick();
                tr = w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 0.8, 64.0, -0.3, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                Mc264BlockCollider.computeCarryAndPush(
                    w, null, null, pid, tr, 0.0, 64.0, 0.0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                    0.0f, null, true, true, true);
                w.beginTick();
                double ex = 0.8 + exits[ei][0], ey = exits[ei][1], ez = -0.3 + exits[ei][2];
                tr = w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 1.6, 64.0, -0.6, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                Mc264BlockCollider.CarryStep rel = Mc264BlockCollider.computeCarryAndPush(
                    w, null, null, pid, tr, ex, ey, ez, ex - 0.3, ey, ez - 0.3, ex + 0.3, ey + 1.8, ez + 0.3,
                    0.0f, null, true, true, false);
                check(rel != null && !rel.carried() && !rel.moved(), "i2276: exit not carried ei=" + ei);
                checkNear(0.8f, (float) rel.releaseVx(), 1.0e-5f, "i2276: exit releaseVx ei=" + ei);
                checkNear(0.0f, (float) rel.releaseVy(), 1.0e-5f, "i2276: exit releaseVy ei=" + ei);
                checkNear(-0.3f, (float) rel.releaseVz(), 1.0e-5f, "i2276: exit releaseVz ei=" + ei);
                check(!w.hasAirCarry(), "i2276: cleared after release ei=" + ei);
                // Second tick must NOT impart again.
                w.beginTick();
                tr = w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 2.4, 64.0, -0.9, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
                check(Mc264BlockCollider.computeCarryAndPush(
                    w, null, null, pid, tr, ex, ey, ez, ex - 0.3, ey, ez - 0.3, ex + 0.3, ey + 1.8, ez + 0.3,
                    0.0f, null, true, true, false) == null, "i2276: release imparted only once ei=" + ei);
            }

            // 5. Fast ship (10 blocks/tick) clamps release speed to MAX_AIR_CARRY_RELEASE_SPEED via onAfterMove helper.
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 0.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            w.beginTick();
            tr = w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 10.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.computeCarryAndPush(
                w, null, null, pid, tr, 0.0, 64.0, 0.0, -0.3, 64.0, -0.3, 0.3, 65.8, 0.3,
                0.0f, null, true, true, true);
            // Still inside proximity -> null and stays tracked.
            check(w.checkAirCarryProximityOrRelease(null, pid, 0, 9.7, 65.0, -0.3, 10.3, 66.8, 0.3) == null
                && w.hasAirCarry(), "i2276: in-proximity stays tracked");
            // Step outside proximity -> clamped to 4.0 once.
            double[] rv = w.checkAirCarryProximityOrRelease(null, pid, 0, 17.2, 65.0, -0.3, 17.8, 66.8, 0.3);
            check(rv != null && !w.hasAirCarry(), "i2276: onAfterMove release clears");
            checkNear((float) Mc264BlockCollider.MAX_AIR_CARRY_RELEASE_SPEED, (float) rv[0], 1.0e-5f, "i2276: release clamped");

            // 6. Far player teleport (> 16 blocks) clears without imparting velocity.
            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            check(w.checkAirCarryProximityOrRelease(null, pid, 0, 200.0, 64.0, 0.0, 200.6, 65.8, 0.6) == null
                && !w.hasAirCarry(), "i2276: far /tp clears without fling");

            // 7. Stationary ship (sameTransform, and 2 idle ticks) zeros stored velocity.
            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 10.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(w.checkAirCarryProximityOrRelease(null, pid, 0, 17.2, 65.0, -0.3, 17.8, 66.8, 0.3) == null
                && !w.hasAirCarry(), "i2276: sameTransform zeros release velocity");
            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.beginTick(); // tick after move: still retains 1.0
            w.beginTick(); // full idle tick elapsed: zeros velocity
            check(w.checkAirCarryProximityOrRelease(null, pid, 0, 17.2, 65.0, -0.3, 17.8, 66.8, 0.3) == null
                && !w.hasAirCarry(), "i2276: idle tick zeros stale release velocity");

            // 8. Ineligible state (flying/swimming/etc.) and landing on something else clear with zero release.
            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.beginTick();
            tr = w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 10.5, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(Mc264BlockCollider.computeCarryAndPush(
                w, null, null, pid, tr, 10.0, 65.0, 0.0, 9.7, 65.0, -0.3, 10.3, 66.8, 0.3,
                0.0f, null, true, false, false) == null && !w.hasAirCarry(), "i2276: ineligible clears");

            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.beginTick();
            tr = w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 11.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(Mc264BlockCollider.computeCarryAndPush(
                w, null, null, pid, tr, 10.5, 65.0, 0.0, 10.2, 65.0, -0.3, 10.8, 66.8, 0.3,
                0.0f, null, true, true, true) == null && !w.hasAirCarry(), "i2276: landed elsewhere clears");

            // Switching support to volume 2 resets volume 1's velocity.
            check(w.syncFromScene(0, 2, 1, deck, n), "i2276: sync deck 2");
            w.applyPose(0, 2, Mc264BlockCollider.Pose.create(0, 0, 30.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            long key2 = Mc264BlockCollider.volumeKey(0, 2);
            w.recordAirCarryStep(pid, key1, 0, 1.5, 0.0, 0.0);
            w.noteAirCarrySupport(pid, key2, 0);
            check(w.airCarryVolumeKey() == key2, "i2276: switched to volume 2");
            check(w.releaseAirCarry(pid, key2, true) == null, "i2276: switch cleared old velocity");

            // 9. Volume teleport, intangible, dim change, >64-block jump, empty geom, freeVolume, clearSlot, reset.
            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(
                0, com.marrow.hostcore.ServerPolicyCodec.COLLIDER_POSE_TELEPORT, 12.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(!w.hasAirCarry(), "i2276: TELEPORT clears");

            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(
                0, com.marrow.hostcore.ServerPolicyCodec.COLLIDER_POSE_INTANGIBLE, 12.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(!w.hasAirCarry(), "i2276: INTANGIBLE clears");

            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 12.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(-1, 0, 12.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(!w.hasAirCarry(), "i2276: dim change clears");

            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 12.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.applyPose(0, 1, Mc264BlockCollider.Pose.create(0, 0, 100.0, 64.0, 0.0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            check(!w.hasAirCarry(), "i2276: >64-block jump clears");

            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.syncFromScene(0, 1, 2, Mc264BlockCollider.VolumeGeometry.EMPTY, 0);
            check(!w.hasAirCarry(), "i2276: empty geometry clears");

            w.syncFromScene(0, 1, 3, deck, n);
            w.recordAirCarryStep(pid, key1, 0, 1.0, 0.0, 0.0);
            w.freeVolume(key1);
            check(!w.hasAirCarry(), "i2276: freeVolume clears");

            w.recordAirCarryStep(pid, key2, 0, 1.0, 0.0, 0.0);
            w.clearSlot(0);
            check(!w.hasAirCarry(), "i2276: clearSlot clears");

            // resetClient / setClientTarget(null) clear global CLIENT state.
            Mc264BlockCollider.CLIENT.recordAirCarryStep(pid, key1, 0, 0.5, 0.0, 0.0);
            check(Mc264BlockCollider.CLIENT.hasAirCarry(), "i2276: CLIENT tracks");
            Mc264BlockCollider.setClientTarget(null);
            check(!Mc264BlockCollider.CLIENT.hasAirCarry(), "i2276: setClientTarget(null) clears");
            Mc264BlockCollider.CLIENT.recordAirCarryStep(pid, key1, 0, 0.5, 0.0, 0.0);
            Mc264ClientBlockCollider.reset();
            check(!Mc264BlockCollider.CLIENT.hasAirCarry(), "i2276: resetClient clears");
        } finally {
            w.reset();
            Mc264ClientBlockCollider.reset();
        }

        // 10. Server ColliderWorld never tracks airborne carry.
        Mc264BlockCollider.ColliderWorld srv = new Mc264BlockCollider.ColliderWorld(false);
        try {
            srv.recordAirCarryStep(1, Mc264BlockCollider.volumeKey(0, 1), 0, 1.0, 0.0, 0.0);
            check(!srv.hasAirCarry(), "i2276: server never tracks airborne carry");
        } finally {
            srv.reset();
        }
    }

    private static void testIncrementalPosedDelta3163() {
        Mc264BlockScene.reset();
        try {
            int slot = 3, sid = 3163;
            int total = 512;
            int[][] init = new int[total][5];
            for (int i = 0; i < total; i++) {
                init[i][0] = i & 7;
                init[i][1] = (i >>> 3) & 7;
                init[i][2] = (i >>> 6) & 7;
                init[i][3] = 1;
                init[i][4] = 0xFFFFFFFF;
            }
            check(upsertBlocks(slot, sid, 0, init), "i3163: init 512");

            // Initial sync is always a full copy.
            Mc264BlockScene.PosedSyncDelta d0 = Mc264BlockScene.pollPosedDelta(slot, sid, -1L, false);
            check(d0 != null && d0.changed() && d0.allDirty() && !d0.incremental() && d0.count() == total,
                "i3163: initial full sync");
            java.util.HashMap<Long, Long> mirror = new java.util.HashMap<>();
            for (int i = 0; i < d0.count(); i++) {
                mirror.put(Mc264BlockScene.packLocalPos(d0.xs()[i], d0.ys()[i], d0.zs()[i]),
                    (((long) d0.stateIds()[i]) << 32) | (d0.tints()[i] & 0xFFFFFFFFL));
            }

            // Interior 1-block RGB edit -> incremental delta of count 1 and 1 dirty section.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 1, 1, 1, 1, 0x112233FF },
            }), "i3163: interior patch");
            Mc264BlockScene.PosedSyncDelta d1 = Mc264BlockScene.pollPosedDelta(slot, sid, d0.revision(), false);
            check(d1.changed() && !d1.allDirty() && d1.incremental() && d1.count() == 1
                && d1.xs().length == 1 && d1.dirtySections().length == 1, "i3163: interior sparse delta");
            check(d1.xs()[0] == 1 && d1.ys()[0] == 1 && d1.zs()[0] == 1
                && d1.stateIds()[0] == 1 && d1.tints()[0] == 0x112233FF, "i3163: interior edit payload");
            // Old snapshot d0 is isolated from the patch.
            check(d0.tints()[1 + 8 + 64] == 0xFFFFFFFF, "i3163: d0 isolated");
            mirror.put(Mc264BlockScene.packLocalPos(1, 1, 1), (1L << 32) | 0x112233FFL);

            // Boundary edit at (1,0,0) -> 3 dirty sections, still count 1.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 1, 0, 0, 2, 0xAABBCCFF },
            }), "i3163: boundary patch");
            Mc264BlockScene.PosedSyncDelta d2 = Mc264BlockScene.pollPosedDelta(slot, sid, d1.revision(), false);
            check(d2.incremental() && !d2.allDirty() && d2.count() == 1 && d2.dirtySections().length == 3,
                "i3163: boundary 3 dirty sections");
            mirror.put(Mc264BlockScene.packLocalPos(1, 0, 0), (2L << 32) | 0xAABBCCFFL);

            // Coalescing multiple edits to the same block + deletion + negative-coord insert before poll.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 2, 2, 2, 3, 0x010203FF },
                { 3, 3, 3, 0, 0 },
            }), "i3163: edit+delete");
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 2, 2, 2, 4, 0x040506FF },
                { -5, -1, 17, 9, 0xFFFFFFFF },
            }), "i3163: overwrite+neg insert");
            Mc264BlockScene.PosedSyncDelta d3 = Mc264BlockScene.pollPosedDelta(slot, sid, d2.revision(), false);
            check(d3.incremental() && d3.count() == 3, "i3163: coalesced to 3 edits");
            for (int i = 0; i < d3.count(); i++) {
                long pk = Mc264BlockScene.packLocalPos(d3.xs()[i], d3.ys()[i], d3.zs()[i]);
                if (d3.stateIds()[i] == 0) mirror.remove(pk);
                else mirror.put(pk, (((long) d3.stateIds()[i]) << 32) | (d3.tints()[i] & 0xFFFFFFFFL));
            }
            // d1 remains isolated.
            check(d1.tints()[0] == 0x112233FF, "i3163: d1 isolated");

            // Exact parity against a forced full snapshot.
            Mc264BlockScene.PosedSyncDelta full = Mc264BlockScene.pollPosedDelta(slot, sid, d3.revision(), true);
            check(full.changed() && full.allDirty() && !full.incremental() && full.count() == mirror.size(),
                "i3163: forceFull returns full copy");
            boolean parity = true;
            for (int i = 0; i < full.count(); i++) {
                long pk = Mc264BlockScene.packLocalPos(full.xs()[i], full.ys()[i], full.zs()[i]);
                Long want = mirror.get(pk);
                long got = (((long) full.stateIds()[i]) << 32) | (full.tints()[i] & 0xFFFFFFFFL);
                if (want == null || want.longValue() != got) { parity = false; break; }
            }
            check(parity, "i3163: reconstructed mirror matches full snapshot");

            // Stale lastRevision falls back to full copy.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 1, 1, 1, 5, 0xFFFFFFFF },
            }), "i3163: patch for stale rev");
            Mc264BlockScene.PosedSyncDelta stale = Mc264BlockScene.pollPosedDelta(slot, sid, d0.revision(), false);
            check(stale.changed() && !stale.incremental() && stale.count() == mirror.size(), "i3163: stale rev full copy");

            // drainDirtySections invalidates pending sparse delta.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 1, 1, 1, 6, 0xFFFFFFFF },
            }), "i3163: patch before drain");
            Mc264BlockScene.drainDirtySections(slot, sid);
            Mc264BlockScene.PosedSyncDelta afterDrain = Mc264BlockScene.pollPosedDelta(slot, sid, stale.revision(), false);
            check(afterDrain.changed() && !afterDrain.incremental() && afterDrain.count() == mirror.size(),
                "i3163: drainDirtySections forces full copy");

            // BLOCK_SCENE_HOME and SCENE_APPEND invalidate pending sparse delta.
            byte[] homeReq = new byte[ClientVfxCodec.BLOCK_SCENE_HOME_SYNC_BYTES];
            byte[] out1 = new byte[1];
            HostCallCodec.putLe32(homeReq, 0, slot);
            HostCallCodec.putLe32(homeReq, 4, sid);
            HostCallCodec.putLe32(homeReq, 8, 16);
            check(Mc264BlockScene.handleSyncCallUncheckedThread(
                ClientVfxCodec.SYNC_OP_BLOCK_SCENE_HOME, homeReq, homeReq.length, out1, 1) == 1 && out1[0] == 1,
                "i3163: set home");
            Mc264BlockScene.PosedSyncDelta afterHome = Mc264BlockScene.pollPosedDelta(slot, sid, afterDrain.revision(), false);
            check(afterHome.allDirty() && !afterHome.incremental(), "i3163: home forces full copy");

            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_APPEND, new int[][] {
                { 10, 10, 10, 7, 0xFFFFFFFF },
            }), "i3163: append");
            Mc264BlockScene.PosedSyncDelta afterAppend = Mc264BlockScene.pollPosedDelta(slot, sid, afterHome.revision(), false);
            check(afterAppend.allDirty() && !afterAppend.incremental() && afterAppend.count() == mirror.size() + 1,
                "i3163: append forces full copy");

            // Overflowing the pending-edit cap (max(256, count/4) == 256) falls back to full copy.
            int[][] big = new int[260][5];
            for (int i = 0; i < 260; i++) {
                big[i][0] = i & 7;
                big[i][1] = (i >>> 3) & 7;
                big[i][2] = (i >>> 6) & 7;
                big[i][3] = 8;
                big[i][4] = 0xFFFFFFFF;
            }
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, big), "i3163: big patch");
            Mc264BlockScene.PosedSyncDelta afterBig = Mc264BlockScene.pollPosedDelta(slot, sid, afterAppend.revision(), false);
            check(afterBig.changed() && !afterBig.incremental() && afterBig.count() == mirror.size() + 2,
                "i3163: overflow falls back to full copy");
        } finally {
            Mc264BlockScene.reset();
        }
    }

    private static void testGeometryRevisionTintOnly3162() {
        Mc264BlockScene.reset();
        try {
            int slot = 3, sid = 3162;
            int[] resolves = { 0 };
            Mc264BlockCollider.ShapeResolver counting = stateId -> {
                resolves[0]++;
                return stateId == 0 ? Mc264BlockCollider.EMPTY_BOXES : Mc264BlockCollider.FULL_BLOCK_BOXES;
            };
            check(upsertBlocks(slot, sid, 0, new int[][] {
                { 0, 0, 0, 1, 0xFFFFFFFF },
                { 1, 1, 1, 1, 0xFFFFFFFF },
            }), "i3162: init");
            check(Mc264ClientBlockCollider.syncSceneGeometry(slot, sid, counting), "i3162: initial sync");
            check(resolves[0] > 0, "i3162: initial sync resolved");
            long g0 = Mc264BlockCollider.CLIENT.sourceRevision(slot, sid);
            long r0 = Mc264BlockScene.sceneRevision(slot, sid);
            int before = resolves[0];

            // RGB-only and alpha-only tint patches bump render revision, not geometry revision.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 1, 1, 1, 1, 0x123456FF },
            }), "i3162: rgb patch");
            check(Mc264BlockScene.sceneRevision(slot, sid) == r0 + 1, "i3162: render rev bumped");
            check(!Mc264BlockScene.snapshotForCollider(slot, sid, g0).changed(), "i3162: snapshot unchanged on rgb");
            check(Mc264ClientBlockCollider.syncSceneGeometry(slot, sid, counting), "i3162: sync after rgb");
            check(resolves[0] == before, "i3162: zero resolver calls on rgb patch");
            check(Mc264BlockCollider.CLIENT.sourceRevision(slot, sid) == g0, "i3162: geom rev unchanged");

            // State-ID change rebuilds.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 1, 1, 1, 2, 0x123456FF },
            }), "i3162: state patch");
            check(Mc264ClientBlockCollider.syncSceneGeometry(slot, sid, counting), "i3162: sync after state");
            long g1 = Mc264BlockCollider.CLIENT.sourceRevision(slot, sid);
            check(g1 != g0 && resolves[0] > before, "i3162: state change rebuilt");

            // Insertion rebuilds geometry (reusing cached shape for already-known state 1).
            before = resolves[0];
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 2, 0, 0, 1, 0xFFFFFFFF },
            }), "i3162: insert patch");
            check(Mc264ClientBlockCollider.syncSceneGeometry(slot, sid, counting), "i3162: sync after insert");
            long g2 = Mc264BlockCollider.CLIENT.sourceRevision(slot, sid);
            check(g2 != g1 && Mc264BlockCollider.CLIENT.currentGeometry(slot, sid).stateAt(2, 0, 0) == 1
                && resolves[0] == before, "i3162: insert rebuilt with cached shape");

            // Deletion rebuilds geometry (zero resolver calls needed).
            before = resolves[0];
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 2, 0, 0, 0, 0 },
            }), "i3162: delete patch");
            check(Mc264ClientBlockCollider.syncSceneGeometry(slot, sid, counting), "i3162: sync after delete");
            long g3 = Mc264BlockCollider.CLIENT.sourceRevision(slot, sid);
            check(g3 != g2 && Mc264BlockCollider.CLIENT.currentGeometry(slot, sid).stateAt(2, 0, 0) == 0
                && resolves[0] == before, "i3162: delete rebuilt with zero resolves");

            // Append and full replacement rebuild.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_APPEND, new int[][] {
                { 3, 0, 0, 1, 0xFFFFFFFF },
            }), "i3162: append");
            check(Mc264BlockScene.snapshotForCollider(slot, sid, g3).changed(), "i3162: append changes geom rev");
            check(upsertBlocks(slot, sid, 0, new int[][] {
                { 0, 0, 0, 1, 0xFFFFFFFF },
            }), "i3162: replace");
            check(Mc264ClientBlockCollider.syncSceneGeometry(slot, sid, counting), "i3162: sync after replace");
            long g4 = Mc264BlockCollider.CLIENT.sourceRevision(slot, sid);
            check(g4 != g3, "i3162: replace rebuilt");

            // Free + scene ID reuse gets a distinct monotonic geometry revision.
            byte[] freeReq = new byte[8];
            byte[] out1 = new byte[1];
            HostCallCodec.putLe32(freeReq, 0, slot);
            HostCallCodec.putLe32(freeReq, 4, sid);
            check(Mc264BlockScene.handleSyncCallUncheckedThread(
                ClientVfxCodec.SYNC_OP_BLOCK_SCENE_FREE, freeReq, 8, out1, 1) == 1 && out1[0] == 1, "i3162: free");
            check(upsertBlocks(slot, sid, 0, new int[][] {
                { 9, 9, 9, 3, 0xFFFFFFFF },
            }), "i3162: recreate same id");
            Mc264BlockScene.ColliderSnapshot reused = Mc264BlockScene.snapshotForCollider(slot, sid, g0);
            check(reused != null && reused.changed() && reused.revision() != g4, "i3162: reused id distinct geom rev");
            check(Mc264ClientBlockCollider.syncSceneGeometry(slot, sid, counting), "i3162: sync reused");
        } finally {
            Mc264ClientBlockCollider.reset();
            Mc264BlockScene.reset();
        }
    }

    private static void testBoundsFaceCounts3151() {
        Mc264BlockScene.reset();
        try {
            int slot = 3, sid = 3151;
            // 2x2x2 cube at [0..2)^3 plus an invisible block on x=0.
            check(upsertBlocks(slot, sid, 0, new int[][] {
                { 0, 0, 0, 1, 0xFFFFFFFF },
                { 0, 1, 0, 1, 0xFFFFFFFF },
                { 0, 0, 1, 1, 0xFFFFFFFF },
                { 0, 1, 1, 1, 0xFFFFFFFF },
                { 1, 0, 0, 1, 0xFFFFFFFF },
                { 1, 1, 0, 1, 0xFFFFFFFF },
                { 1, 0, 1, 1, 0xFFFFFFFF },
                { 1, 1, 1, 1, 0xFFFFFFFF },
                { 0, 5, 0, 1, 0xFFFFFF00 },
            }), "i3151: init");
            int rc0 = Mc264BlockScene.sceneBoundsRecomputeCount(slot, sid);

            // Tint-only edit on a visible corner must not double-count or rescan.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 0, 0, 1, 0xFF0000FF },
            }), "i3151: rgb edit");
            // Hide and restore 1 of 4 blocks on x=0 (corner touches minX, minY, minZ, each with 4 blocks).
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 0, 0, 1, 0xFF000000 },
            }), "i3151: hide corner");
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 0, 0, 1, 0xFFFFFFFF },
            }), "i3151: restore corner");
            // Remove invisible block: no rescan.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 5, 0, 0, 0 },
            }), "i3151: remove invisible");
            // Remove 3 of 4 blocks on x=0: still 1 left at (0,1,1), so no rescan.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 0, 0, 0, 0 },
                { 0, 1, 0, 0, 0 },
                { 0, 0, 1, 1, 0x00000000 },
            }), "i3151: remove 3 of 4 on x=0");
            check(Mc264BlockScene.sceneBoundsRecomputeCount(slot, sid) == rc0, "i3151: zero rescans while face populated");
            Mc264BlockScene.PosedSyncDelta d1 = Mc264BlockScene.pollPosedDelta(slot, sid, -1L, true);
            check(d1.hasBounds() && d1.minX() == 0 && d1.maxX() == 2 && d1.minY() == 0 && d1.maxY() == 2
                && d1.minZ() == 0 && d1.maxZ() == 2, "i3151: bounds still [0..2)^3");

            // Hide the last block on x=0 -> must rescan and shrink minX to 1.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 1, 1, 1, 0x00000000 },
            }), "i3151: hide last on x=0");
            check(Mc264BlockScene.sceneBoundsRecomputeCount(slot, sid) == rc0 + 1, "i3151: rescan on exhausted face");
            Mc264BlockScene.PosedSyncDelta d2 = Mc264BlockScene.pollPosedDelta(slot, sid, -1L, true);
            check(d2.hasBounds() && d2.minX() == 1 && d2.maxX() == 2, "i3151: minX shrunk to 1");

            // Thin plane x=1 (minX == 1, maxX == 2): removing 1 of 4 keeps bounds without rescan.
            int rc1 = Mc264BlockScene.sceneBoundsRecomputeCount(slot, sid);
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 1, 0, 0, 0, 0 },
            }), "i3151: remove 1 on thin plane");
            check(Mc264BlockScene.sceneBoundsRecomputeCount(slot, sid) == rc1, "i3151: thin plane no rescan");

            // Remove remaining 3 visible blocks -> hasBounds becomes false.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 1, 1, 0, 0, 0 },
                { 1, 0, 1, 0, 0 },
                { 1, 1, 1, 0, 0 },
            }), "i3151: remove final visible");
            Mc264BlockScene.PosedSyncDelta d3 = Mc264BlockScene.pollPosedDelta(slot, sid, -1L, true);
            check(!d3.hasBounds(), "i3151: empty visible bounds");

            // Re-insert via patch and append on same plane, then remove one.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 4, 4, 4, 2, 0xFFFFFFFF },
            }), "i3151: re-insert");
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_APPEND, new int[][] {
                { 4, 4, 5, 2, 0xFFFFFFFF },
            }), "i3151: append on same x/y");
            int rc2 = Mc264BlockScene.sceneBoundsRecomputeCount(slot, sid);
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 4, 4, 5, 0, 0 },
            }), "i3151: remove appended maxZ");
            check(Mc264BlockScene.sceneBoundsRecomputeCount(slot, sid) == rc2 + 1, "i3151: maxZ exhausted rescans");
            Mc264BlockScene.PosedSyncDelta d4 = Mc264BlockScene.pollPosedDelta(slot, sid, -1L, true);
            check(d4.hasBounds() && d4.minX() == 4 && d4.maxX() == 5 && d4.minZ() == 4 && d4.maxZ() == 5,
                "i3151: bounds back to single block");
        } finally {
            Mc264BlockScene.reset();
        }
    }

    private static void testSortQuadsBackToFront3148() {
        int[] sizes = { 0, 1, 2, 31, 32, 33, 64, 65, 257, 2048 };
        float[][] cams = { { 0.0f, 0.0f, 0.0f }, { 7.5f, -3.25f, 12.0f } };
        java.util.Random rng = new java.util.Random(3148L);
        for (int n : sizes) {
            float[] c = new float[n * 3];
            for (int i = 0; i < n; i++) {
                if (i % 17 == 0) {
                    c[i * 3] = 4.0f;
                    c[i * 3 + 1] = 4.0f;
                    c[i * 3 + 2] = 4.0f;
                } else {
                    c[i * 3] = rng.nextInt(9) - 4;
                    c[i * 3 + 1] = rng.nextInt(9) - 4;
                    c[i * 3 + 2] = rng.nextInt(9) - 4;
                }
            }
            if (n >= 4) {
                c[0] = Float.NaN;
                c[3] = Float.POSITIVE_INFINITY;
                c[6] = -0.0f;
                c[9] = Float.NaN;
            }
            for (float[] cam : cams) {
                float[] dist = new float[n];
                Integer[] ref = new Integer[n];
                for (int i = 0; i < n; i++) {
                    float dx = c[i * 3] - cam[0];
                    float dy = c[i * 3 + 1] - cam[1];
                    float dz = c[i * 3 + 2] - cam[2];
                    dist[i] = dx * dx + dy * dy + dz * dz;
                    ref[i] = i;
                }
                java.util.Arrays.sort(ref, (a, b) -> Float.compare(dist[b], dist[a]));
                int[] got = Mc264PosedBlockScene.sortQuadsBackToFront(c, n, cam[0], cam[1], cam[2]);
                check(got.length == n, "i3148: exact length " + n);
                boolean eq = true;
                for (int i = 0; i < n; i++) {
                    if (got[i] != ref[i]) { eq = false; break; }
                }
                check(eq, "i3148: exact stable Float.compare parity n=" + n);
            }
        }
        float[] sample = new float[128 * 3];
        int[] a = Mc264PosedBlockScene.sortQuadsBackToFrontScratch(sample, 128, 0, 0, 0);
        int[] b = Mc264PosedBlockScene.sortQuadsBackToFrontScratch(sample, 128, 1, 2, 3);
        check(a == b && a.length >= 2048, "i3148: scratch buffer reused without realloc");
    }

    private static void testSceneAppendGrowth3147() {
        Mc264BlockScene.reset();
        try {
            int slot = 3, sid = 3147;
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_CULL_NEIGHBORS, new int[0][]), "i3147: empty init");
            byte[] homeReq = new byte[ClientVfxCodec.BLOCK_SCENE_HOME_SYNC_BYTES];
            HostCallCodec.putLe32(homeReq, 0, slot);
            HostCallCodec.putLe32(homeReq, 4, sid);
            HostCallCodec.putLe32(homeReq, 8, 32);
            HostCallCodec.putLe32(homeReq, 12, 64);
            HostCallCodec.putLe32(homeReq, 16, -16);
            byte[] out1 = new byte[1];
            check(Mc264BlockScene.handleSyncCallUncheckedThread(
                ClientVfxCodec.SYNC_OP_BLOCK_SCENE_HOME, homeReq, homeReq.length, out1, 1) == 1 && out1[0] == 1,
                "i3147: set home");

            long revBefore = Mc264BlockScene.sceneRevision(slot, sid);
            int batches = 64, perBatch = 64;
            for (int b = 0; b < batches; b++) {
                int[][] blk = new int[perBatch][5];
                for (int i = 0; i < perBatch; i++) {
                    int idx = b * perBatch + i;
                    blk[i][0] = idx & 15;
                    blk[i][1] = (idx >>> 4) & 15;
                    blk[i][2] = (idx >>> 8) & 15;
                    blk[i][3] = 1 + (idx & 7);
                    blk[i][4] = 0xFFFFFFFF;
                }
                check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_APPEND | ClientVfxCodec.SCENE_CULL_NEIGHBORS, blk),
                    "i3147: append batch " + b);
            }
            check(Mc264BlockScene.sceneBlockCount(slot, sid) == batches * perBatch, "i3147: count 4096");
            check(Mc264BlockScene.sceneRevision(slot, sid) == revBefore + batches, "i3147: rev bumped per append");
            int[] home = Mc264BlockScene.sceneHome(slot, sid);
            check(home != null && home[0] == 32 && home[1] == 64 && home[2] == -16, "i3147: home preserved");

            // Invisible (alpha=0) and stateId=0 appends must not expand bounds; section-native drops stateId=0.
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_APPEND, new int[][] {
                { -500, 0, 0, 2, 0xFFFFFF00 },
                { 500, 0, 0, 0, 0xFFFFFFFF },
                { -3, 20, -7, 5, 0xFF00FF80 },
            }), "i3147: append bounds probe");
            Mc264BlockScene.PosedSyncDelta d = Mc264BlockScene.pollPosedDelta(slot, sid, -1L, false);
            check(d != null && d.changed() && d.allDirty() && d.count() == 4098, "i3147: full delta count");
            check(d.hasBounds() && d.minX() == -3 && d.maxX() == 16 && d.minY() == 0 && d.maxY() == 21
                && d.minZ() == -7 && d.maxZ() == 16, "i3147: incremental bounds exact");

            // Duplicate-coordinate append updates cell in place (deduplicated last-write-wins).
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_APPEND, new int[][] {
                { 0, 0, 0, 77, 0x112233FF },
            }), "i3147: dup append");
            check(Mc264BlockScene.sceneBlockState(slot, sid, 0, 0, 0) == 77, "i3147: dup last-write-wins");
            check(upsertBlocks(slot, sid, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 0, 0, 88, 0x445566FF },
            }), "i3147: patch after dup append");
            check(Mc264BlockScene.sceneBlockState(slot, sid, 0, 0, 0) == 88, "i3147: patched dup state");
            check(Mc264BlockScene.sceneBlockCount(slot, sid) == 4098, "i3147: deduped count stays 4098");
        } finally {
            Mc264BlockScene.reset();
        }
    }

    private static void testSectionNativeStorageAndScale() {
        Mc264BlockScene.reset();
        Mc264ClientBlockCollider.reset();
        try {
            // 1. Uniform compression + byte -> short palette promotion + COW snapshot isolation.
            Mc264BlockScene.SceneSection sec = new Mc264BlockScene.SceneSection();
            for (int i = 0; i < Mc264BlockScene.SceneSection.VOL; i++) {
                sec.setCell(i, 42, Mc264BlockScene.SceneSection.DEFAULT_TINT);
            }
            check(sec.count() == 4096 && sec.isUniform() && !sec.hasTintOverrides(), "section uniform compressed");
            sec.freeze();
            Mc264BlockScene.SceneSection copy = sec.copy();
            for (int i = 0; i < 300; i++) {
                copy.setCell(i, 100 + i, i == 0 ? 0x112233FF : Mc264BlockScene.SceneSection.DEFAULT_TINT);
            }
            check(sec.isUniform() && sec.getStateId(0) == 42, "frozen uniform section isolated");
            check(copy.paletteLen() >= 301 && copy.getStateId(299) == 399 && copy.getTint(0) == 0x112233FF,
                "byte->short promotion and lazy tint override");

            // 2. 250k single scene + >500k total across 3 scenes + section byte accounting.
            long t0 = System.nanoTime();
            int perScene = 250_000;
            for (int s = 1; s <= 3; s++) {
                int sent = 0;
                while (sent < perScene) {
                    int cn = Math.min(16_384, perScene - sent);
                    check(upsertChunk(7, s, s == 1 ? 0 : ClientVfxCodec.SCENE_CULL_NEIGHBORS, perScene, sent, cn, 10 + s),
                        "250k scene " + s + " offset " + sent);
                    sent += cn;
                }
            }
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            check(Mc264BlockScene.retainedTotalBlocks() == perScene * 3, "750k total retained");
            check(Mc264BlockScene.retainedTotalSectionBytes() > 0L, "section bytes tracked");

            // 3. COW reuse in Mc264ClientBlockCollider: 1-block patch reuses all other ColliderSections by identity.
            int[] resolves = { 0 };
            Mc264BlockCollider.ShapeResolver resolver = sid -> {
                resolves[0]++;
                return sid == 0 ? Mc264BlockCollider.EMPTY_BOXES
                    : (sid == 999 ? new double[] { 0.0, 0.0, 0.0, 1.0, 0.5, 1.0 } : Mc264BlockCollider.FULL_BLOCK_BOXES);
            };
            check(Mc264ClientBlockCollider.syncSceneGeometry(7, 1, resolver), "client collider sync 250k");
            Mc264BlockCollider.VolumeGeometry g0 = Mc264BlockCollider.CLIENT.currentGeometry(7, 1);
            check(g0 != null && g0.totalBlockCount == perScene && g0.sections.size() > 10, "250k collider sections");
            int resolvesAfterInit = resolves[0];
            check(upsertBlocks(7, 1, ClientVfxCodec.SCENE_PATCH, new int[][] { { 0, 0, 0, 999, 0xFFFFFFFF } }),
                "patch 1 block in 250k scene");
            check(Mc264ClientBlockCollider.syncSceneGeometry(7, 1, resolver), "client collider resync after 1-block patch");
            Mc264BlockCollider.VolumeGeometry g1 = Mc264BlockCollider.CLIENT.currentGeometry(7, 1);
            check(g1 != null && g1.totalBlockCount == perScene && resolves[0] == resolvesAfterInit + 1,
                "only new state resolved on 1-block patch");
            int reusedCount = 0;
            for (long sk : g1.sections.keySet()) {
                if (g0.sections.get(sk) == g1.sections.get(sk)) reusedCount++;
            }
            check(reusedCount == g1.sections.size() - 1, "all untouched collider sections reused by identity");

            // 4. Incremental server collider append + patch + raycast parity.
            Mc264BlockCollider.ColliderWorld cw = new Mc264BlockCollider.ColliderWorld(false);
            byte[] buf = new byte[16 * 4];
            for (int i = 0; i < 4; i++) {
                buf[i * 16] = (byte) i;
                HostCallCodec.putLe32(buf, i * 16 + 8, 1);
            }
            check(cw.upsertChunk(1, 5, 0, 4, 0, 4, buf, 0, resolver), "inc collider init");
            byte[] pbuf = new byte[16];
            pbuf[0] = 2;
            HostCallCodec.putLe32(pbuf, 8, 0);
            check(cw.upsertChunk(1, 5, ClientVfxCodec.SCENE_PATCH, 1, 0, 1, pbuf, 0, resolver), "inc collider delete");
            Mc264BlockCollider.VolumeGeometry vg = cw.currentGeometry(1, 5);
            check(vg.totalBlockCount == 3 && vg.stateAt(2, 0, 0) == 0 && vg.stateAt(3, 0, 0) == 1,
                "inc collider state parity");
            byte[] abuf = new byte[16];
            abuf[0] = 4;
            HostCallCodec.putLe32(abuf, 8, 999);
            check(cw.upsertChunk(1, 5, ClientVfxCodec.SCENE_APPEND, 1, 0, 1, abuf, 0, resolver), "inc collider append");
            vg = cw.currentGeometry(1, 5);
            check(vg.totalBlockCount == 4 && vg.stateAt(4, 0, 0) == 999, "inc collider append parity");

            // 5. Non-sky resolveLightLevels check.
            check(Mc264PosedBlockScene.resolveLightLevels(100, -64, 320, false, 7, 15) == 7,
                "!hasSky forces sky=0 and keeps block=7");
            check(Mc264PosedBlockScene.resolveLightLevels(400, -64, 320, false, 7, 15) == 0,
                "!hasSky above maxY returns 0");

            System.out.println("[Mc264BlockSceneTest] 750k section-native upsert+COW test: " + ms + " ms, sectionBytes="
                + Mc264BlockScene.retainedTotalSectionBytes());
        } finally {
            Mc264ClientBlockCollider.reset();
            Mc264BlockScene.reset();
        }
    }

    private static boolean hasRuntimeClasspath() {
        ClassLoader cl = Mc264BlockSceneTest.class.getClassLoader();
        return cl != null
            && cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null;
    }

    private static void testReviewRegressions() {
        Mc264BlockScene.reset();
        Mc264ClientBlockCollider.reset();
        try {
            Mc264BlockCollider.ShapeResolver halfSlabResolver = sid -> {
                if (sid == 0) return Mc264BlockCollider.EMPTY_BOXES;
                if (sid == 555) return new double[] { 0.0, 0.0, 0.0, 1.0, 0.5, 1.0 };
                return Mc264BlockCollider.FULL_BLOCK_BOXES;
            };

            // 1. Frozen section write guards.
            Mc264BlockScene.SceneSection fs = new Mc264BlockScene.SceneSection();
            fs.setCell(0, 5, Mc264BlockScene.SceneSection.DEFAULT_TINT);
            fs.freeze();
            boolean threwScene = false;
            try { fs.setCell(1, 6, Mc264BlockScene.SceneSection.DEFAULT_TINT); } catch (IllegalStateException ex) { threwScene = true; }
            check(threwScene, "rev: frozen SceneSection throws");
            Mc264BlockCollider.ColliderSection fc = new Mc264BlockCollider.ColliderSection();
            it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<double[]> tmpShapes = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
            fc.setCell(0, 5, tmpShapes, halfSlabResolver);
            fc.freeze();
            boolean threwCol = false;
            try { fc.setCell(1, 6, tmpShapes, halfSlabResolver); } catch (IllegalStateException ex) { threwCol = true; }
            check(threwCol, "rev: frozen ColliderSection throws");

            // 2. Sparse 1-block-per-section byte/section cap + transactional rollback (Mc264BlockScene).
            Mc264BlockScene.maxTotalSectionBytesForTest = 2_048L;
            Mc264BlockScene.maxSectionsPerSceneForTest = 4;
            check(upsertBlocks(1, 1, 0, new int[][] { { 0, 0, 0, 11 }, { 32, 0, 0, 12 } }), "rev: initial 2 sparse secs");
            long bytesBefore = Mc264BlockScene.retainedTotalSectionBytes();
            int secsBefore = Mc264BlockScene.retainedTotalSections();
            // Replace with 5 sparse sections must fail and keep original 2-section scene untouched.
            check(!upsertBlocks(1, 1, 0, new int[][] {
                { 0, 0, 0, 91 }, { 32, 0, 0, 92 }, { 64, 0, 0, 93 }, { 96, 0, 0, 94 }, { 128, 0, 0, 95 }
            }), "rev: replace exceeding section cap rejected");
            check(Mc264BlockScene.sceneBlockState(1, 1, 0, 0, 0) == 11
                && Mc264BlockScene.sceneBlockState(1, 1, 32, 0, 0) == 12
                && Mc264BlockScene.sceneBlockCount(1, 1) == 2
                && Mc264BlockScene.retainedTotalSectionBytes() == bytesBefore
                && Mc264BlockScene.retainedTotalSections() == secsBefore, "rev: scene preserved on failed replace");
            // SCENE_APPEND overflow rolls back cleanly.
            check(!upsertBlocks(1, 1, ClientVfxCodec.SCENE_APPEND, new int[][] {
                { 64, 0, 0, 20 }, { 96, 0, 0, 21 }, { 128, 0, 0, 22 }
            }), "rev: append exceeding section cap rejected");
            check(Mc264BlockScene.sceneBlockCount(1, 1) == 2
                && Mc264BlockScene.retainedTotalSectionBytes() == bytesBefore, "rev: append rollback exact");
            // delta <= 0 net-zero scatter patch exceeding section cap must fail.
            check(!upsertBlocks(1, 1, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 0, 0, 0 }, { 32, 0, 0, 0 },
                { 64, 0, 0, 1 }, { 96, 0, 0, 1 }, { 128, 0, 0, 1 }, { 160, 0, 0, 1 }, { 192, 0, 0, 1 }
            }), "rev: delta>0/scatter patch exceeding cap rejected");
            check(Mc264BlockScene.sceneBlockState(1, 1, 0, 0, 0) == 11, "rev: failed patch preserved scene");
            // delta <= 0 tint-only expansion beyond byte cap must fail without mutation.
            int[][] dense65 = new int[65][5];
            for (int i = 0; i < 65; i++) {
                dense65[i] = new int[] { i & 15, (i >>> 4) & 15, 0, 1, 0xFFFFFFFF };
            }
            Mc264BlockScene.maxTotalSectionBytesForTest = 6_000L;
            check(upsertBlocks(1, 2, 0, dense65), "rev: dense 65-block default-tint fits in 6KB");
            check(!upsertBlocks(1, 2, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 0, 0, 1, 0x112233FF }
            }), "rev: delta==0 tint-only expansion beyond byte cap rejected");
            check(Mc264BlockScene.sceneBlockTint(1, 2, 0, 0, 0) == 0xFFFFFFFF, "rev: rejected tint patch did not mutate");
            // Freeing returns section bytes and counts to zero.
            Mc264BlockScene.maxTotalSectionBytesForTest = -1L;
            Mc264BlockScene.maxSectionsPerSceneForTest = -1;
            check(upsertBlocks(1, 2, ClientVfxCodec.SCENE_PATCH, new int[][] { { 0, 0, 0, 1, 0x112233FF } }), "rev: tint patch ok");
            check(upsertBlocks(1, 2, ClientVfxCodec.SCENE_PATCH, new int[][] { { 0, 0, 0, 1, 0xFFFFFFFF } }), "rev: clear tint ok");
            Mc264BlockScene.clearSlot(1);
            check(Mc264BlockScene.retainedTotalSectionBytes() == 0L
                && Mc264BlockScene.retainedTotalSections() == 0
                && Mc264BlockScene.retainedTotalBlocksLong() == 0L, "rev: bytes/sections/blocks zero after clearSlot");

            // 3. Clearing tints frees dense tint array + early palette compaction keeps churn bounded.
            Mc264BlockScene.SceneSection ts = new Mc264BlockScene.SceneSection();
            for (int i = 0; i < 65; i++) ts.setCell(i, 1, 0xFFFFFFFF);
            int baseBytes = ts.sectionBytes();
            ts.setCell(0, 1, 0x123456FF);
            check(ts.hasTintOverrides() && ts.sectionBytes() > baseBytes + 16_000, "rev: tint allocates int[4096]");
            ts.setCell(0, 1, 0xFFFFFFFF);
            check(!ts.hasTintOverrides() && ts.sectionBytes() == baseBytes, "rev: clearing last tint frees int[4096]");
            for (int s = 100; s < 1_100; s++) ts.setCell(0, s, 0xFFFFFFFF);
            check(ts.paletteLen() <= 65 * 2 + 17 && ts.sectionBytes() < 8_192,
                "rev: early palette compaction caps churn (pal=" + ts.paletteLen() + ", bytes=" + ts.sectionBytes() + ")");
            Mc264BlockCollider.ColliderSection cs = new Mc264BlockCollider.ColliderSection();
            for (int i = 0; i < 65; i++) cs.setCell(i, 1, tmpShapes, halfSlabResolver);
            for (int s = 100; s < 1_100; s++) cs.setCell(0, s, tmpShapes, halfSlabResolver);
            check(cs.sectionBytes() < 8_192, "rev: collider early palette compaction caps churn");

            // 4. Collider byte/section caps, rollback, sparse fallback, and MIN_POSE_SCALE.
            Mc264BlockCollider.ColliderWorld cw = new Mc264BlockCollider.ColliderWorld(false);
            cw.maxSectionsPerVolumeForTest = 2;
            cw.maxTotalSectionBytesForTest = 2_048L;
            byte[] col2 = new byte[32];
            HostCallCodec.putLe32(col2, 8, 1);
            col2[16] = 64;
            HostCallCodec.putLe32(col2, 24, 1);
            check(cw.upsertChunk(1, 10, 0, 2, 0, 2, col2, 0, halfSlabResolver), "rev: col initial 2 secs");
            long colBytes0 = cw.totalSectionBytes();
            byte[] col3 = new byte[48];
            HostCallCodec.putLe32(col3, 8, 1);
            col3[16] = 64; HostCallCodec.putLe32(col3, 24, 1);
            col3[32] = 96; HostCallCodec.putLe32(col3, 40, 1);
            check(!cw.upsertChunk(1, 10, 0, 3, 0, 3, col3, 0, halfSlabResolver), "rev: col replace over section cap rejected");
            check(cw.totalSectionBytes() == colBytes0 && cw.totalBlocksLong() == 2L, "rev: col rollback exact");
            cw.maxSectionsPerVolumeForTest = -1;
            cw.maxTotalSectionBytesForTest = -1L;

            // Small-scale guard & wide-span sparse queries.
            check(Mc264BlockCollider.Pose.create(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0e-6, null) == null,
                "rev: scale < MIN_SCALE rejected");
            check(Mc264BlockCollider.Pose.create(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0.0009d, null) == null,
                "rev: 0.0009d scale rejected");
            Mc264BlockCollider.Pose tinyOk = Mc264BlockCollider.Pose.create(
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0e-3d, null);
            check(tinyOk != null, "rev: exact 1.0e-3d MIN_SCALE accepted");
            byte[] wide = new byte[32];
            HostCallCodec.putLe16(wide, 0, 32768); // -32768
            HostCallCodec.putLe16(wide, 4, 32768);
            HostCallCodec.putLe32(wide, 8, 1);
            HostCallCodec.putLe16(wide, 16, 32767);
            HostCallCodec.putLe16(wide, 20, 32767);
            HostCallCodec.putLe32(wide, 24, 1);
            check(cw.upsertChunk(1, 20, 0, 2, 0, 2, wide, 0, halfSlabResolver), "rev: wide-span 2-block volume");
            cw.applyPose(1, 20, tinyOk);
            Mc264BlockCollider.VolumeGeometry wg = cw.currentGeometry(1, 20);
            long qt0 = System.nanoTime();
            double[] qBox = { -32768.0, 0.0, -32768.0, -32767.0, 1.0, -32767.0 };
            check(wg.intersectsLocalBox(qBox), "rev: wide sparse intersects hit");
            check(wg.findSupportingState(new double[] { -32767.8, 0.9, -32767.8, -32767.2, 1.8, -32767.2 }, 1, 1, new double[1]) == 1,
                "rev: wide sparse support hit");
            check(Math.abs(wg.collideAxis(1, new double[] { -32767.8, 1.2, -32767.8, -32767.2, 2.0, -32767.2 }, -1.0) + 0.2) < 1e-6,
                "rev: wide sparse collideAxis hit");
            check(wg.collectStepHeights(new double[] { -32768.5, 0.0, -32767.8, -32767.9, 1.0, -32767.2 }, 1, 1, 0, 2, 1.0, 0.0, 1.5, new double[8]) == 1,
                "rev: wide sparse collectStepHeights hit");
            check(wg.computeMinPushLocal(new double[] { -32767.8, 0.8, -32767.8, -32767.2, 1.8, -32767.2 }, 1, 1, null, 2.0, new double[3]),
                "rev: wide sparse computeMinPushLocal hit");
            Mc264BlockCollider.RayHit wr = cw.raycast(0, 1, -33.0, 0.0005, -32.7675, 1.0, 0.0, 0.0, 100.0);
            long qMs = (System.nanoTime() - qt0) / 1_000_000L;
            check(wr != null && wr.volumeId() == 20 && wr.localX() == -32768 && qMs < 50L, "rev: wide sparse raycast fast+exact (" + qMs + " ms)");

            // Diagonal multi-section raycast + uniform half-slab ensureBounds.
            short[] mxs = { 0, 32, 64 };
            short[] mys = { 0, 32, 64 };
            short[] mzs = { 0, 32, 64 };
            int[] msids = { 1, 1, 1 };
            Mc264BlockCollider.VolumeGeometry mg = Mc264BlockCollider.VolumeGeometry.buildFromArrays(3, mxs, mys, mzs, msids, halfSlabResolver);
            cw.syncFromScene(1, 21, 1L, mg, 3);
            cw.applyPose(1, 21, Mc264BlockCollider.Pose.create(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1.0, null));
            Mc264BlockCollider.RayHit dr = cw.raycast(0, 1, -2.0, -2.0, -2.0, 1.0, 1.0, 1.0, 200.0);
            check(dr != null && dr.volumeId() == 21 && dr.localX() == 0 && dr.localY() == 0 && dr.localZ() == 0, "rev: diagonal ray hits nearest section");
            it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<double[]> slabShapes = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
            Mc264BlockCollider.ColliderSection uniSlab = Mc264BlockCollider.ColliderSection.fromPaletted(
                new int[] { 0, 555 }, null, null, 4096, slabShapes, halfSlabResolver, 0L);
            uniSlab.ensureBounds(0, 0, 0, slabShapes);
            check(uniSlab.solidCount() == 4096 && uniSlab.minY == 0.0 && uniSlab.maxY == 15.5, "rev: uniform custom-shape bounds exact");

            // 5. Out-of-range stateId caching guard + MOD_BLOCK_STATE_BIT + shapes pruning.
            int beSizeBefore = Mc264BlockScene.beStateCacheSizeForTest();
            check(!Mc264BlockScene.isEntityBlockStateId(-1), "rev: negative stateId rejected");
            int metaLenBefore = Mc264PosedBlockScene.stateMetaTableLenForTest();
            check(Mc264PosedBlockScene.stateMeta(-1) == Mc264PosedBlockScene.META_KNOWN, "rev: stateMeta negative sentinel");
            if (hasRuntimeClasspath()) {
                check(!Mc264BlockScene.isEntityBlockStateId(Integer.MAX_VALUE), "rev: MAX_VALUE stateId rejected");
                check(Mc264BlockScene.beStateCacheSizeForTest() == beSizeBefore, "rev: BE cache not grown on invalid ids");
                check(Mc264PosedBlockScene.stateMeta(999_999_999) == Mc264PosedBlockScene.META_KNOWN, "rev: stateMeta invalid sentinel");
                check(Mc264PosedBlockScene.stateMetaTableLenForTest() == metaLenBefore, "rev: stateMeta table not grown on invalid ids");
            }
            // Empty fromSparse must grow cleanly without 0 * 2 = 0 AIOOBE, and EMPTY_BOXES are never cached.
            it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<double[]> modShapes = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
            Mc264BlockCollider.ColliderSection emptySp = Mc264BlockCollider.ColliderSection.fromSparse(
                new short[0], new int[0], 0, modShapes, halfSlabResolver, 0L);
            int modBlockSid = com.marrow.hostcore.HostCoreRuntime.MOD_BLOCK_STATE_BIT | 7;
            emptySp.setCell(0, modBlockSid, modShapes, halfSlabResolver);
            check(emptySp.solidCount() == 1,
                "rev: empty fromSparse grows + MOD_BLOCK_STATE_BIT solid");
            // Unregistered/empty mod-block ID must not grow shapes cache.
            Mc264BlockCollider.ShapeResolver emptyModResolver = sid -> Mc264BlockCollider.EMPTY_BOXES;
            it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<double[]> emptyShapes = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
            check(Mc264BlockCollider.ColliderSection.classifyAndCacheShape(
                com.marrow.hostcore.HostCoreRuntime.MOD_BLOCK_STATE_BIT | 999, emptyShapes, emptyModResolver)
                == Mc264BlockCollider.ColliderSection.KIND_NON_SOLID && emptyShapes.isEmpty(),
                "rev: unregistered MOD_BLOCK_STATE_BIT returns non-solid without caching");
            // Collider SCENE_APPEND skips stateId == 0 while SCENE_PATCH deletes on stateId == 0.
            byte[] colAir = new byte[16];
            check(cw.upsertChunk(1, 30, 0, 1, 0, 1, col2, 0, halfSlabResolver), "rev: col30 init");
            check(cw.upsertChunk(1, 30, ClientVfxCodec.SCENE_APPEND, 1, 0, 1, colAir, 0, halfSlabResolver), "rev: col30 append air");
            check(cw.currentGeometry(1, 30).totalBlockCount == 1, "rev: collider SCENE_APPEND sid==0 preserves existing");
            check(cw.upsertChunk(1, 30, ClientVfxCodec.SCENE_PATCH, 1, 0, 1, colAir, 0, halfSlabResolver), "rev: col30 patch air");
            check(cw.currentGeometry(1, 30).totalBlockCount == 0, "rev: collider SCENE_PATCH sid==0 deletes existing");
            cw.upsertChunk(1, 30, 0, 1, 0, 1, col2, 0, halfSlabResolver);
            for (int inv = 0; inv < 100; inv++) {
                byte[] p = new byte[16];
                HostCallCodec.putLe32(p, 8, -1000 - inv);
                cw.upsertChunk(1, 30, ClientVfxCodec.SCENE_PATCH, 1, 0, 1, p, 0, halfSlabResolver);
            }
            check(cw.currentGeometry(1, 30).shapes.size() <= 4, "rev: negative stateIds never cached in shapes");

            // 6. SCENE_NO_FLUID lighting metadata + classifySection clears stale flags on delete/alpha=0.
            Mc264PosedBlockScene.metaProviderForTest = sid -> {
                if (sid == 50) { // lava-like: emissive=15, damp=15 raw; 0, 0 when SCENE_NO_FLUID
                    return Mc264PosedBlockScene.packStateMeta(false, false, false, false, false, 15, 15, 0, 0);
                }
                if (sid == 51) { // waterlogged sea pickle-like: water+em=6 raw; em=0, damp=1 when SCENE_NO_FLUID
                    return Mc264PosedBlockScene.packStateMeta(false, false, true, false, false, 6, 2, 0, 1);
                }
                return Mc264PosedBlockScene.packStateMeta(true, true, false, false, false, 0, 15, 0, 15);
            };
            check(upsertBlocks(3, 5, ClientVfxCodec.SCENE_NO_FLUID, new int[][] { { 0, 0, 0, 50 }, { 1, 0, 0, 51 } }), "rev: noFluid scene");
            Mc264BlockScene.PosedSectionSnapshot nfSnap = Mc264BlockScene.pollPosedSections(3, 5, -1L, true);
            Mc264PosedBlockScene.SceneSnapshot sNf = Mc264PosedBlockScene.SceneSnapshot.build(nfSnap, null, true, true);
            check(sNf.emissiveSections.isEmpty() && sNf.waterSections.isEmpty() && sNf.dampeningAt(0, 0, 0) == 1,
                "rev: SCENE_NO_FLUID strips emission, water, and dampening");
            check(upsertBlocks(3, 6, 0, new int[][] { { 0, 0, 0, 50, 0xFFFFFFFF }, { 1, 0, 0, 51, 0xFFFFFFFF } }), "rev: fluid scene");
            Mc264BlockScene.PosedSectionSnapshot fSnap0 = Mc264BlockScene.pollPosedSections(3, 6, -1L, true);
            Mc264PosedBlockScene.SceneSnapshot sF0 = Mc264PosedBlockScene.SceneSnapshot.build(fSnap0, null, true, true);
            check(!sF0.emissiveSections.isEmpty() && !sF0.waterSections.isEmpty() && sF0.dampeningAt(0, 0, 0) == 15,
                "rev: raw fluid scene keeps emission, water, and dampening");
            check(upsertBlocks(3, 6, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 0, 0, 50, 0xFFFFFF00 }, { 1, 0, 0, 0, 0xFFFFFFFF }
            }), "rev: alpha0 + delete patch");
            Mc264BlockScene.PosedSectionSnapshot fSnap1 = Mc264BlockScene.pollPosedSections(3, 6, fSnap0.revision(), false);
            Mc264PosedBlockScene.SceneSnapshot sF1 = Mc264PosedBlockScene.SceneSnapshot.build(fSnap1, sF0, true, false);
            check(sF1.emissiveSections.isEmpty() && sF1.waterSections.isEmpty(), "rev: stale section flags cleared on alpha0/delete");
            Mc264PosedBlockScene.metaProviderForTest = null;

            // 7. sourceSectionId reuse on tint-only patch, no strong SceneSection pin, and syncFromScene cap.
            check(upsertBlocks(4, 1, 0, new int[][] { { 0, 0, 0, 1, 0xFFFFFFFF } }), "rev: client scene");
            Mc264BlockScene.ColliderSectionSnapshot cs0 = Mc264BlockScene.snapshotSectionsForCollider(4, 1, -1L);
            java.lang.ref.WeakReference<Mc264BlockScene.SceneSection> oldRef = new java.lang.ref.WeakReference<>(cs0.sections().get(0L));
            cs0 = null;
            check(Mc264ClientBlockCollider.syncSceneGeometry(4, 1, halfSlabResolver), "rev: client sync 1");
            Mc264BlockCollider.VolumeGeometry cg0 = Mc264BlockCollider.CLIENT.currentGeometry(4, 1);
            check(upsertBlocks(4, 1, ClientVfxCodec.SCENE_PATCH, new int[][] { { 0, 0, 0, 1, 0x112233FF } }), "rev: tint-only patch");
            check(Mc264ClientBlockCollider.syncSceneGeometry(4, 1, halfSlabResolver), "rev: client sync after tint");
            check(Mc264BlockCollider.CLIENT.currentGeometry(4, 1).sections.get(0L) == cg0.sections.get(0L),
                "rev: tint-only patch reuses ColliderSection via geomSectionUid");
            check(upsertBlocks(4, 1, 0, new int[0][]), "rev: replace scene with empty");
            for (int gc = 0; gc < 4 && oldRef.get() != null; gc++) System.gc();
            check(oldRef.get() == null, "rev: replaced SceneSection not pinned by client collider");
            Mc264BlockCollider.CLIENT.maxSectionsPerVolumeForTest = 1;
            check(!Mc264BlockCollider.CLIENT.syncFromScene(4, 2, 1L, mg, 3), "rev: syncFromScene rejects over-cap");
            Mc264BlockCollider.CLIENT.maxSectionsPerVolumeForTest = -1;

            // 8. Staging bounds (chunkCount == 0 + entry/byte caps).
            byte[] zChunk = new byte[ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES];
            HostCallCodec.putLe32(zChunk, 0, 5);
            HostCallCodec.putLe32(zChunk, 4, 1);
            HostCallCodec.putLe32(zChunk, 12, 10); // total = 10, chunk = 0
            byte[] rep = new byte[1];
            Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT, zChunk, zChunk.length, rep, 1);
            check(rep[0] == 0, "rev: scene chunkCount==0 with total>0 rejected");
            check(!cw.upsertChunk(5, 1, 0, 10, 0, 0, new byte[0], 0, halfSlabResolver), "rev: collider chunkCount==0 rejected");
            Mc264BlockScene.maxStagingEntriesForTest = 1;
            check(upsertChunk(5, 2, 0, 10, 0, 1, 1), "rev: staging entry 1 accepted");
            check(!upsertChunk(5, 3, 0, 10, 0, 1, 1), "rev: staging entry 2 rejected");
            Mc264BlockScene.maxStagingEntriesForTest = -1;
            cw.maxStagingEntriesForTest = 1;
            check(cw.upsertChunk(5, 2, 0, 2, 0, 1, col2, 0, halfSlabResolver), "rev: col staging entry 1 accepted");
            check(!cw.upsertChunk(5, 3, 0, 2, 0, 1, col2, 0, halfSlabResolver), "rev: col staging entry 2 rejected");
            cw.maxStagingEntriesForTest = -1;

            // 9. SCENE_APPEND stateId == 0 parity (must not delete existing blocks).
            check(upsertBlocks(6, 1, 0, new int[][] { { 1, 2, 3, 15 } }), "rev: append parity init");
            check(upsertBlocks(6, 1, ClientVfxCodec.SCENE_APPEND, new int[][] { { 1, 2, 3, 0 } }), "rev: append air");
            check(Mc264BlockScene.sceneBlockState(6, 1, 1, 2, 3) == 15 && Mc264BlockScene.sceneBlockCount(6, 1) == 1,
                "rev: SCENE_APPEND stateId==0 does not delete existing block");
        } finally {
            Mc264PosedBlockScene.metaProviderForTest = null;
            Mc264ClientBlockCollider.reset();
            Mc264BlockScene.reset();
        }
    }
}
