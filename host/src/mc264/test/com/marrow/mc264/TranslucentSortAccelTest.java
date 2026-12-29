package com.marrow.mc264;

import com.google.common.primitives.Floats;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Random;

/**
 * Deterministic byte-for-byte parity tests for {@link TranslucentSortAccel} against vanilla
 * {@link VertexSorting} and {@link MeshData.SortState}.
 *
 * <p>Covers empty, single-quad, small, medium, radix-8, radix-11, {@code >16384}-quad ({@code INT}),
 * unpooled {@code >65536}-quad, coplanar/equal-distance stability, already-sorted, strictly
 * reverse-sorted, reverse-with-ties, special IEEE-754 floats ({@code NaN} payloads, {@code +0.0f}
 * vs {@code -0.0f}, infinities), mutable {@link Vector3f} references, bare-Marrow gating, and
 * (when LWJGL natives are present) direct {@link ByteBufferBuilder} / {@link MemoryUtil} paths.
 */
public final class TranslucentSortAccelTest {
    private static int checks;

    private TranslucentSortAccelTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testBareMarrowGate() {
        boolean prev = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            RenderpearlTerrainAccel.terrainRebuildEnabled = false;
            CompactVectorArray cva = new CompactVectorArray(4);
            cva.set(0, 1f, 2f, 3f);
            ByteBuffer bb = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
            check(!TranslucentSortAccel.isEnabled(), "disabled when terrainRebuildEnabled=false");
            check(TranslucentSortAccel.tryCreateByDistance(1f, 2f, 3f) == null, "byDistance(fff) null on bare Marrow");
            check(TranslucentSortAccel.tryCreateByDistance(new Vector3f(1f, 2f, 3f)) == null,
                "byDistance(vec) null on bare Marrow");
            check(TranslucentSortAccel.tryCreateByFunction(v -> v.x()) == null,
                "byFunction null on bare Marrow");
            check(TranslucentSortAccel.tryBuildSortedIndexBuffer(cva, IndexType.SHORT, null, VertexSorting.DISTANCE_TO_ORIGIN)
                    == TranslucentSortAccel.UNHANDLED,
                "tryBuildSortedIndexBuffer UNHANDLED on bare Marrow");
            check(!TranslucentSortAccel.tryWriteSortedIndexBuffer(cva, IndexType.SHORT, bb, VertexSorting.DISTANCE_TO_ORIGIN),
                "tryWriteSortedIndexBuffer false on bare Marrow");
            check(!TranslucentSortAccel.tryDecodeVanillaQuadCentroids(bb, 4, null, cva, 0),
                "tryDecodeVanillaQuadCentroids false on bare Marrow");
            check(!TranslucentSortAccel.tryDecodeQuadCentroids(bb, 4, null, cva, 0),
                "tryDecodeQuadCentroids false on bare Marrow");
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prev;
        }
    }

    private static void testUnpackPositionChannelLut() {
        for (int v = -512; v < 512; v++) {
            float expected = SectionBufferBuilder.unpackPositionChannel(v);
            float actual = TranslucentSortAccel.UNPACK_POS_CHANNEL[v & 0xFF];
            check(Float.floatToRawIntBits(expected) == Float.floatToRawIntBits(actual),
                "unpackPositionChannel bit-exact for v=" + v);
        }
    }

    private static void testKeyTotalOrder() {
        float[] specials = {
            Float.NEGATIVE_INFINITY,
            -Float.MAX_VALUE,
            -1e10f,
            -1.0f,
            -Float.MIN_NORMAL,
            -Float.MIN_VALUE,
            -0.0f,
            +0.0f,
            Float.MIN_VALUE,
            Float.MIN_NORMAL,
            1.0f,
            1e10f,
            Float.MAX_VALUE,
            Float.POSITIVE_INFINITY,
            Float.NaN,
            Float.intBitsToFloat(0x7FC00001),
            Float.intBitsToFloat(0xFFC00001),
            Float.intBitsToFloat(0x7F800001)
        };
        for (int i = 0; i < specials.length; i++) {
            for (int j = 0; j < specials.length; j++) {
                float a = specials[i];
                float b = specials[j];
                int expected = Integer.signum(Floats.compare(b, a));
                int sCmp = Integer.signum(Integer.compare(
                    TranslucentSortAccel.signedDescKey(a),
                    TranslucentSortAccel.signedDescKey(b)));
                int uCmp = Integer.signum(Integer.compareUnsigned(
                    TranslucentSortAccel.unsignedDescKey(a),
                    TranslucentSortAccel.unsignedDescKey(b)));
                check(sCmp == expected, "signedDescKey order mismatch for " + a + " vs " + b);
                check(uCmp == expected, "unsignedDescKey order mismatch for " + a + " vs " + b);
            }
        }
    }

    private static byte[] vanillaSortBytes(
        CompactVectorArray cva,
        IndexType indexType,
        VertexSorting vanillaSorting,
        ByteOrder order
    ) {
        int totalBytes = cva.size() * 6 * indexType.bytes;
        ByteBuffer buf = ByteBuffer.allocate(totalBytes).order(order);
        MeshData.SortState state = new MeshData.SortState(cva, indexType);
        state.writeSortedIndexBuffer(buf, vanillaSorting);
        return buf.array();
    }

    private static void assertByteExactByteBuffer(
        String label,
        CompactVectorArray cva,
        IndexType indexType,
        VertexSorting vanillaSorting,
        VertexSorting fastSorting,
        ByteOrder order,
        boolean direct,
        int leadingPad
    ) {
        byte[] expected = vanillaSortBytes(cva, indexType, vanillaSorting, order);
        int totalBytes = expected.length;
        ByteBuffer buf = direct
            ? ByteBuffer.allocateDirect(leadingPad + totalBytes + 16).order(order)
            : ByteBuffer.allocate(leadingPad + totalBytes + 16).order(order);
        for (int i = 0; i < buf.capacity(); i++) {
            buf.put(i, (byte) 0x5A);
        }
        buf.position(leadingPad);
        boolean handled = TranslucentSortAccel.tryWriteSortedIndexBuffer(cva, indexType, buf, fastSorting);
        check(handled, label + ": handled");
        check(buf.position() == leadingPad + totalBytes, label + ": cursor advanced");
        byte[] actual = new byte[totalBytes];
        for (int i = 0; i < totalBytes; i++) {
            actual[i] = buf.get(leadingPad + i);
        }
        check(Arrays.equals(expected, actual), label + ": byte-for-byte parity");
        for (int i = 0; i < leadingPad; i++) {
            check(buf.get(i) == (byte) 0x5A, label + ": leading guard untouched");
        }
        for (int i = leadingPad + totalBytes; i < buf.capacity(); i++) {
            check(buf.get(i) == (byte) 0x5A, label + ": trailing guard untouched");
        }
        int[] vanIdx = vanillaSorting.sort(cva);
        int[] fastIdx = fastSorting.sort(cva);
        check(Arrays.equals(vanIdx, fastIdx), label + ": direct sort() int[] parity");
    }

    private static CompactVectorArray randomMesh(int n, long seed) {
        Random r = new Random(seed);
        CompactVectorArray cva = new CompactVectorArray(n);
        for (int i = 0; i < n; i++) {
            cva.set(i, r.nextFloat() * 16f, r.nextFloat() * 16f, r.nextFloat() * 16f);
        }
        return cva;
    }

    private static CompactVectorArray coplanarTiesMesh(int n, long seed) {
        Random r = new Random(seed);
        CompactVectorArray cva = new CompactVectorArray(n);
        float[] radii = { 0f, 1f, 2f, 4f, 8f };
        for (int i = 0; i < n; i++) {
            float rad = radii[r.nextInt(radii.length)];
            // Place points on symmetric axis permutations so exact float distances tie heavily.
            int perm = i % 6;
            float x = perm < 2 ? rad : 0f;
            float y = (perm == 2 || perm == 3) ? rad : 0f;
            float z = perm >= 4 ? rad : 0f;
            if ((perm & 1) == 1) {
                x = -x;
                y = -y;
                z = -z;
            }
            cva.set(i, x, y, z);
        }
        return cva;
    }

    private static CompactVectorArray orderedMesh(int n, boolean ascendingDist, boolean withTies) {
        CompactVectorArray cva = new CompactVectorArray(n);
        for (int i = 0; i < n; i++) {
            int bucket = withTies ? (i / 3) : i;
            float d = ascendingDist ? (float) bucket : (float) (n - bucket);
            cva.set(i, d, 0f, 0f);
        }
        return cva;
    }

    private static void testSizesAndDistributions() {
        boolean prev = RenderpearlTerrainAccel.terrainRebuildEnabled;
        RenderpearlTerrainAccel.terrainRebuildEnabled = true;
        try {
            int[] sizes = { 0, 1, 2, 3, 15, 16, 47, 48, 49, 64, 128, 255, 256, 257, 300, 512, 1024, 4096, 8192, 16385, 20000 };
            for (int n : sizes) {
                IndexType it = n > 16384 ? IndexType.INT : IndexType.SHORT;
                float cx = 7.3f, cy = 4.2f, cz = 8.9f;
                VertexSorting van = VertexSorting.byDistance(cx, cy, cz);
                VertexSorting fast = TranslucentSortAccel.tryCreateByDistance(cx, cy, cz);

                CompactVectorArray rand = randomMesh(n, 1000L + n);
                assertByteExactByteBuffer("rand-" + n + "-LE", rand, it, van, fast, ByteOrder.LITTLE_ENDIAN, false, 0);
                if (n <= 512 || n == 16385) {
                    assertByteExactByteBuffer("rand-" + n + "-BE", rand, it, van, fast, ByteOrder.BIG_ENDIAN, false, 4);
                    assertByteExactByteBuffer("rand-" + n + "-direct", rand, it, van, fast, ByteOrder.LITTLE_ENDIAN, true, 8);
                }

                // Heavy coplanar / equal-distance ties (stability test).
                if (n <= 4096 || n == 16385) {
                    CompactVectorArray ties = coplanarTiesMesh(n, 2000L + n);
                    assertByteExactByteBuffer("ties-" + n, ties, it,
                        VertexSorting.DISTANCE_TO_ORIGIN, VertexSorting.DISTANCE_TO_ORIGIN,
                        ByteOrder.LITTLE_ENDIAN, false, 0);
                }

                // Already-sorted, strictly reverse-sorted, and reverse-with-ties (stability trap!).
                if (n == 2 || n == 48 || n == 256 || n == 512 || n == 8192) {
                    CompactVectorArray alreadyDesc = orderedMesh(n, false, false);
                    CompactVectorArray strictlyAsc = orderedMesh(n, true, false);
                    CompactVectorArray ascWithTies = orderedMesh(n, true, true);
                    CompactVectorArray allEqual = new CompactVectorArray(n);
                    for (int i = 0; i < n; i++) allEqual.set(i, 3.5f, 3.5f, 3.5f);

                    VertexSorting vanOrigin = VertexSorting.byDistance(0f, 0f, 0f);
                    VertexSorting fastOrigin = TranslucentSortAccel.tryCreateByDistance(0f, 0f, 0f);
                    assertByteExactByteBuffer("already-" + n, alreadyDesc, it, vanOrigin, fastOrigin, ByteOrder.LITTLE_ENDIAN, false, 0);
                    assertByteExactByteBuffer("strictRev-" + n, strictlyAsc, it, vanOrigin, fastOrigin, ByteOrder.LITTLE_ENDIAN, false, 0);
                    assertByteExactByteBuffer("revTies-" + n, ascWithTies, it, vanOrigin, fastOrigin, ByteOrder.LITTLE_ENDIAN, false, 0);
                    assertByteExactByteBuffer("allEqual-" + n, allEqual, it, vanOrigin, fastOrigin, ByteOrder.LITTLE_ENDIAN, false, 0);
                }
            }

            // Exercise unpooled > MAX_POOLED_QUADS path (65537 quads, INT index).
            CompactVectorArray huge = randomMesh(TranslucentSortAccel.MAX_POOLED_QUADS + 1, 9999L);
            assertByteExactByteBuffer("huge-65537", huge, IndexType.INT,
                VertexSorting.byDistance(12.5f, -3.2f, 44.1f),
                TranslucentSortAccel.tryCreateByDistance(12.5f, -3.2f, 44.1f),
                ByteOrder.LITTLE_ENDIAN, false, 0);
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prev;
        }
    }

    private static void testSpecialFloatsAndFactories() {
        boolean prev = RenderpearlTerrainAccel.terrainRebuildEnabled;
        RenderpearlTerrainAccel.terrainRebuildEnabled = true;
        try {
            // 1. Mutable Vector3f reference semantics.
            Vector3f mutableCam = new Vector3f(0f, 0f, 0f);
            VertexSorting vanRef = VertexSorting.byDistance(mutableCam);
            VertexSorting fastRef = TranslucentSortAccel.tryCreateByDistance(mutableCam);
            CompactVectorArray mesh = randomMesh(300, 777L);
            mutableCam.set(15.5f, -2.0f, 9.25f);
            assertByteExactByteBuffer("mutable-ref", mesh, IndexType.SHORT, vanRef, fastRef, ByteOrder.LITTLE_ENDIAN, false, 0);

            // 2. ORTHOGRAPHIC_Z (negative and positive z, -0.0f, +0.0f, NaN, Inf).
            CompactVectorArray ortho = new CompactVectorArray(320);
            float[] specialZ = {
                Float.NaN, Float.intBitsToFloat(0x7FC00001), Float.intBitsToFloat(0xFFC00001),
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                +0.0f, -0.0f, 0.0f, -0.0f, 1.5f, -1.5f, 100.0f, -100.0f, Float.MAX_VALUE, -Float.MAX_VALUE
            };
            Random r = new Random(555L);
            for (int i = 0; i < ortho.size(); i++) {
                float z = i < specialZ.length ? specialZ[i] : (r.nextFloat() * 40f - 20f);
                ortho.set(i, 0f, 0f, z);
            }
            assertByteExactByteBuffer("orthoZ-320", ortho, IndexType.SHORT,
                VertexSorting.ORTHOGRAPHIC_Z, VertexSorting.ORTHOGRAPHIC_Z, ByteOrder.LITTLE_ENDIAN, false, 0);

            // 3. FunctionSorting with arbitrary negative/NaN/zero/Inf values (both small and radix paths).
            for (int n : new int[] { 20, 300, 8200 }) {
                CompactVectorArray fnMesh = new CompactVectorArray(n);
                for (int i = 0; i < n; i++) {
                    float val = i < specialZ.length ? specialZ[i] : (float) Math.sin(i * 0.37) * 50f;
                    fnMesh.set(i, val, (float) i, 0f);
                }
                VertexSorting.DistanceFunction fn = v -> v.x();
                VertexSorting vanFn = VertexSorting.byDistance(fn);
                VertexSorting fastFn = TranslucentSortAccel.tryCreateByFunction(fn);
                assertByteExactByteBuffer("fn-" + n, fnMesh, IndexType.SHORT, vanFn, fastFn, ByteOrder.LITTLE_ENDIAN, false, 0);
            }

            // 4. NaN / Inf / overflow centroids in FixedDistanceSorting.
            CompactVectorArray nanMesh = new CompactVectorArray(300);
            for (int i = 0; i < 300; i++) {
                if (i % 29 == 0) nanMesh.set(i, Float.NaN, 1f, 2f);
                else if (i % 31 == 0) nanMesh.set(i, Float.intBitsToFloat(0xFFC00042), 1f, 2f);
                else if (i % 37 == 0) nanMesh.set(i, Float.POSITIVE_INFINITY, 0f, 0f);
                else if (i % 41 == 0) nanMesh.set(i, Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE);
                else if (i % 43 == 0) nanMesh.set(i, 1f, 2f, 3f); // exact 0 distance tie
                else nanMesh.set(i, r.nextFloat() * 16f, r.nextFloat() * 16f, r.nextFloat() * 16f);
            }
            assertByteExactByteBuffer("nan-inf-300", nanMesh, IndexType.SHORT,
                VertexSorting.byDistance(1f, 2f, 3f),
                TranslucentSortAccel.tryCreateByDistance(1f, 2f, 3f),
                ByteOrder.LITTLE_ENDIAN, false, 0);

            // 5. Insufficient buffer space returns false without mutating position.
            ByteBuffer tooSmall = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN);
            tooSmall.position(2);
            check(!TranslucentSortAccel.tryWriteSortedIndexBuffer(
                randomMesh(4, 1L), IndexType.SHORT, tooSmall, VertexSorting.DISTANCE_TO_ORIGIN),
                "too-small buffer returns false");
            check(tooSmall.position() == 2, "too-small buffer keeps position");

            // 6. Custom unknown VertexSorting still gets fast index write, and empty/oversized preserve single-call contract.
            int[] customCalls = { 0 };
            VertexSorting custom = c -> {
                customCalls[0]++;
                int len = c.size();
                int[] out = new int[len];
                for (int i = 0; i < len; i++) out[i] = (i * 7 + 3) % len;
                return out;
            };
            assertByteExactByteBuffer("custom-vs", randomMesh(64, 888L), IndexType.SHORT,
                custom, custom, ByteOrder.LITTLE_ENDIAN, false, 0);
            customCalls[0] = 0;
            check(!TranslucentSortAccel.tryWriteSortedIndexBuffer(
                new CompactVectorArray(0), IndexType.SHORT,
                ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN), custom),
                "empty custom VertexSorting falls through to vanilla");
            check(customCalls[0] == 0, "empty fallthrough does not double-invoke custom VertexSorting");

            int[] oversizedCalls = { 0 };
            VertexSorting oversized = c -> {
                oversizedCalls[0]++;
                return new int[8]; // larger than c.size() == 2
            };
            boolean threwOverflow = false;
            try {
                TranslucentSortAccel.tryWriteSortedIndexBuffer(
                    randomMesh(2, 12L), IndexType.SHORT,
                    ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN), oversized);
            } catch (java.nio.BufferOverflowException expected) {
                threwOverflow = true;
            }
            check(threwOverflow && oversizedCalls[0] == 1,
                "oversized custom VertexSorting throws BufferOverflowException once");

            // 7. Custom Vector3fc subclass falls back to vanilla (null from tryCreateByDistance).
            Vector3f customSub = new Vector3f(1f, 2f, 3f) {
                @Override
                public float distanceSquared(org.joml.Vector3fc v) {
                    return 42.0f;
                }
            };
            check(TranslucentSortAccel.tryCreateByDistance(customSub) == null,
                "custom Vector3f subclass falls back to vanilla");

            // 8. Reentrant DistanceFunction (nested radix sort inside outer radix sort) stays bit-exact.
            CompactVectorArray innerMesh = randomMesh(300, 9191L);
            CompactVectorArray outerMesh = randomMesh(300, 9292L);
            VertexSorting innerFast = TranslucentSortAccel.tryCreateByDistance(2f, 3f, 4f);
            VertexSorting innerVan = VertexSorting.byDistance(2f, 3f, 4f);
            int[] expectedInner = innerVan.sort(innerMesh);
            VertexSorting.DistanceFunction reentrantFn = v -> {
                if (v.x() > 14.0f) {
                    int[] nested = innerFast.sort(innerMesh);
                    check(Arrays.equals(expectedInner, nested), "reentrant nested sort parity");
                }
                return v.x() * v.x() + v.y() * v.y() + v.z() * v.z();
            };
            assertByteExactByteBuffer("reentrant-radix-300", outerMesh, IndexType.SHORT,
                VertexSorting.byDistance(reentrantFn),
                TranslucentSortAccel.tryCreateByFunction(reentrantFn),
                ByteOrder.LITTLE_ENDIAN, false, 0);

            // 9. CompactVectorArray subclass with negative size() falls back cleanly.
            CompactVectorArray negCva = new CompactVectorArray(0) {
                @Override
                public int size() {
                    return -1;
                }
            };
            check(!TranslucentSortAccel.tryWriteSortedIndexBuffer(
                negCva, IndexType.SHORT,
                ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN),
                VertexSorting.DISTANCE_TO_ORIGIN),
                "negative size() falls back to vanilla");
            check(TranslucentSortAccel.tryBuildSortedIndexBuffer(
                negCva, IndexType.SHORT, null, VertexSorting.DISTANCE_TO_ORIGIN) == TranslucentSortAccel.UNHANDLED,
                "negative size() tryBuildSortedIndexBuffer returns UNHANDLED");
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prev;
        }
    }

    private static boolean hasLwjglNatives() {
        try {
            long p = MemoryUtil.nmemAlloc(16L);
            if (p == 0L) {
                return false;
            }
            MemoryUtil.nmemFree(p);
            return true;
        } catch (UnsatisfiedLinkError | NoClassDefFoundError | ExceptionInInitializerError ignored) {
            return false;
        }
    }

    private static boolean hasTracyAndCommons() {
        try {
            Class.forName("com.mojang.jtracy.TracyClient", false, TranslucentSortAccelTest.class.getClassLoader());
            Class.forName("org.apache.commons.lang3.mutable.MutableLong", false, TranslucentSortAccelTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    private static void testNativeMemoryPaths() {
        if (!hasLwjglNatives()) {
            System.out.println("[TranslucentSortAccelTest] skipping MemoryUtil/ByteBufferBuilder native checks (slim classpath without liblwjgl)");
            return;
        }
        boolean prev = RenderpearlTerrainAccel.terrainRebuildEnabled;
        RenderpearlTerrainAccel.terrainRebuildEnabled = true;
        try {
            // 1. Verify writeIndicesDirect byte-for-byte on both aligned and unaligned (+2B) native addresses
            //    for SHORT and INT (exercises unaligned MemoryUtil writes under MemoryBackendFFM + Checks.DEBUG).
            for (IndexType it : new IndexType[] { IndexType.SHORT, IndexType.INT }) {
                int n = it == IndexType.INT ? 16385 : 301;
                CompactVectorArray cva = randomMesh(n, 4242L + n);
                VertexSorting van = VertexSorting.byDistance(5.5f, 6.2f, 7.1f);
                byte[] expected = vanillaSortBytes(cva, it, van, ByteOrder.nativeOrder());
                int[] order = van.sort(cva);
                long raw = MemoryUtil.nmemAlloc(expected.length + 16L);
                try {
                    for (long misalign : new long[] { 0L, 2L, 4L }) {
                        long addr = raw + misalign;
                        TranslucentSortAccel.writeIndicesDirect(order, n, addr, it == IndexType.INT);
                        byte[] actual = new byte[expected.length];
                        for (int i = 0; i < expected.length; i++) {
                            actual[i] = MemoryUtil.memGetByte(addr + i);
                        }
                        check(Arrays.equals(expected, actual),
                            "writeIndicesDirect parity (" + it + ", misalign=" + misalign + ")");
                    }
                } finally {
                    MemoryUtil.nmemFree(raw);
                }
            }

            // 2. Verify tryDecodeVanillaQuadCentroids bit-for-bit against vanilla MeshData.decodeQuadCentroidsFromPerFaceData.
            ChunkSectionLayer layer = ChunkSectionLayer.TRANSLUCENT;
            int faceCount = 64;
            int bakedCount = 16;
            int faceSize = layer.vertexBufferFaceSize();
            int bakedSize = layer.vertexBufferBakedFaceSize();
            int total = faceCount * faceSize + bakedCount * bakedSize;
            ByteBuffer vb = ByteBuffer.allocateDirect(total).order(ByteOrder.nativeOrder());
            Random r = new Random(31415L);
            long base = MemoryUtil.memAddress(vb);
            for (int i = 0; i < faceCount; i++) {
                long fp = base + (long) i * faceSize;
                int posPacked = (r.nextInt(256)) | (r.nextInt(256) << 8) | (r.nextInt(256) << 16);
                MemoryUtil.memPutInt(fp, posPacked);
                MemoryUtil.memPutInt(fp + 20L, r.nextInt(bakedCount));
            }
            long bakedBase = base + (long) faceCount * faceSize;
            for (int b = 0; b < bakedCount; b++) {
                long bp = bakedBase + (long) b * bakedSize;
                for (int off = 0; off + 4 <= bakedSize; off += 4) {
                    MemoryUtil.memPutFloat(bp + off, (r.nextFloat() - 0.5f) * 4f);
                }
            }
            CompactVectorArray vanCva = new CompactVectorArray(faceCount);
            CompactVectorArray fastCva = new CompactVectorArray(faceCount);
            MeshData.decodeQuadCentroidsFromPerFaceData(vb, faceCount * 4, layer, vanCva, 0);
            boolean decoded = TranslucentSortAccel.tryDecodeVanillaQuadCentroids(vb, faceCount * 4, layer, fastCva, 0);
            check(decoded, "tryDecodeVanillaQuadCentroids handled");
            for (int i = 0; i < faceCount; i++) {
                check(Float.floatToRawIntBits(vanCva.getX(i)) == Float.floatToRawIntBits(fastCva.getX(i)), "centroid X " + i);
                check(Float.floatToRawIntBits(vanCva.getY(i)) == Float.floatToRawIntBits(fastCva.getY(i)), "centroid Y " + i);
                check(Float.floatToRawIntBits(vanCva.getZ(i)) == Float.floatToRawIntBits(fastCva.getZ(i)), "centroid Z " + i);
            }

            // 3. Verify ByteBufferBuilder + tryBuildSortedIndexBuffer against vanilla SortState.buildSortedIndexBuffer
            //    when full runtime libraries (Tracy + commons-lang3) are available.
            if (hasTracyAndCommons()) {
                int[] builderSizes = { 1, 2, 3, 16, 48, 256, 512, 4096, 8192, 16385 };
                for (int n : builderSizes) {
                    IndexType it = n > 16384 ? IndexType.INT : IndexType.SHORT;
                    CompactVectorArray cva = randomMesh(n, 7000L + n);
                    VertexSorting vanSort = VertexSorting.byDistance(9.1f, 3.3f, -4.7f);
                    VertexSorting fastSort = TranslucentSortAccel.tryCreateByDistance(9.1f, 3.3f, -4.7f);
                    try (ByteBufferBuilder vanBuilder = new ByteBufferBuilder(Math.max(256, n * 6 * it.bytes + 12));
                         ByteBufferBuilder fastBuilder = new ByteBufferBuilder(Math.max(256, n * 6 * it.bytes + 12))) {
                        // Reserve 2 bytes on fastBuilder to force a 2-byte-aligned pointer (unaligned for INT/LONG);
                        // align vanBuilder to it.bytes so vanilla's aligned MemoryUtil.memPutShort/Int also works under FFM+Debug.
                        vanBuilder.reserve(it.bytes);
                        fastBuilder.reserve(2);
                        try (ByteBufferBuilder.Result p1 = vanBuilder.build();
                             ByteBufferBuilder.Result p2 = fastBuilder.build()) {
                            check(p1 != null && p2 != null, "prefix reservation non-null");
                            MeshData.SortState state = new MeshData.SortState(cva, it);
                            Object fastObj = TranslucentSortAccel.tryBuildSortedIndexBuffer(cva, it, fastBuilder, fastSort);
                            check(fastObj != TranslucentSortAccel.UNHANDLED, "builder handled for n=" + n);
                            try (ByteBufferBuilder.Result vanRes = state.buildSortedIndexBuffer(vanBuilder, vanSort);
                                 ByteBufferBuilder.Result fastRes = (ByteBufferBuilder.Result) fastObj) {
                                check(vanRes != null && fastRes != null, "builder result non-null for n=" + n);
                                ByteBuffer vbVan = vanRes.byteBuffer();
                                ByteBuffer vbFast = fastRes.byteBuffer();
                                check(vbVan.remaining() == vbFast.remaining(), "builder byte length for n=" + n);
                                int len = vbVan.remaining();
                                for (int i = 0; i < len; i++) {
                                    if (vbVan.get(i) != vbFast.get(i)) {
                                        throw new AssertionError("FAIL: builder byte mismatch at " + i + " for n=" + n);
                                    }
                                }
                                checks++;
                            }
                        }
                    }
                }
                // Custom VertexSorting returning int[0] returns null (not UNHANDLED) so hook never double-invokes.
                int[] emptyCustomCalls = { 0 };
                VertexSorting emptyCustom = c -> {
                    emptyCustomCalls[0]++;
                    return new int[0];
                };
                try (ByteBufferBuilder emptyBuilder = new ByteBufferBuilder(64)) {
                    Object res = TranslucentSortAccel.tryBuildSortedIndexBuffer(
                        randomMesh(4, 1L), IndexType.SHORT, emptyBuilder, emptyCustom);
                    check(res == null && emptyCustomCalls[0] == 1,
                        "custom VertexSorting returning int[0] is handled once with null result");
                }
                System.out.println("[TranslucentSortAccelTest] verified native MemoryUtil + ByteBufferBuilder paths");
            }
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prev;
        }
    }

    public static void main(String[] args) {
        testBareMarrowGate();
        testUnpackPositionChannelLut();
        testKeyTotalOrder();
        testSizesAndDistributions();
        testSpecialFloatsAndFactories();
        testNativeMemoryPaths();
        testOrderedSkipsHistogramAllocation();
        System.out.println("[TranslucentSortAccelTest] PASS (" + checks + " checks)");
    }

    private static void testOrderedSkipsHistogramAllocation() {
        boolean prev = RenderpearlTerrainAccel.terrainRebuildEnabled;
        RenderpearlTerrainAccel.terrainRebuildEnabled = true;
        try {
            java.lang.reflect.Field sf = TranslucentSortAccel.class.getDeclaredField("TL_SCRATCH");
            sf.setAccessible(true);
            ThreadLocal<?> tl = (ThreadLocal<?>) sf.get(null);
            java.lang.reflect.Field hf = tl.get().getClass().getDeclaredField("hist8");
            hf.setAccessible(true);

            int n = 257;
            CompactVectorArray ordered = new CompactVectorArray(n);
            CompactVectorArray reversed = new CompactVectorArray(n);
            for (int i = 0; i < n; i++) {
                ordered.set(i, (float) (n - i), 0f, 0f);
                reversed.set(i, (float) (i + 1), 0f, 0f);
            }
            ByteBuffer buf = ByteBuffer.allocate(n * 12).order(ByteOrder.nativeOrder());

            tl.remove();
            check(TranslucentSortAccel.tryWriteSortedIndexBuffer(
                ordered, IndexType.SHORT, buf, VertexSorting.DISTANCE_TO_ORIGIN), "ordered 257 handled");
            check(hf.get(tl.get()) == null, "ordered 257 skips hist8 allocation/fill");

            buf.clear();
            tl.remove();
            check(TranslucentSortAccel.tryWriteSortedIndexBuffer(
                reversed, IndexType.SHORT, buf, VertexSorting.DISTANCE_TO_ORIGIN), "reversed 257 handled");
            check(hf.get(tl.get()) == null, "strictly reversed 257 skips hist8 allocation/fill");

            buf.clear();
            tl.remove();
            check(TranslucentSortAccel.tryWriteSortedIndexBuffer(
                randomMesh(n, 3240L), IndexType.SHORT, buf, VertexSorting.DISTANCE_TO_ORIGIN), "unsorted 257 handled");
            check(hf.get(tl.get()) != null, "unsorted 257 allocates hist8");
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prev;
        }
    }
}
