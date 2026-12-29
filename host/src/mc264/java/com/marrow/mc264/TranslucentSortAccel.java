package com.marrow.mc264;

import com.marrow.hostcore.Mc264TerrainHooks;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Zero-allocation, bit-exact translucent quad sorting and index-buffer emission for
 * Minecraft {@code 26.4.1}'s {@link VertexSorting}, {@link com.mojang.blaze3d.vertex.MeshData},
 * and {@link com.mojang.blaze3d.vertex.MeshData.SortState}.
 *
 * <p>Gated on {@link RenderpearlTerrainAccel#terrainRebuildEnabled} and ablatable via
 * {@code -Dmarrow.accel.disable=fast_translucent_sort}. When disabled (including bare Marrow),
 * all hooks return immediately and vanilla code runs untouched.
 *
 * <p>Ordering contract: every sort path reproduces exact descending {@code Float.compare}
 * order on exact {@code org.joml.Math.fma} squared distances (including {@code NaN} canonical
 * ordering, {@code +0.0f} vs {@code -0.0f}, infinities, and stable tie-breaking by original
 * quad index).
 */
public final class TranslucentSortAccel {
    private static final boolean IS_LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;

    /** Maximum quad count retained in per-thread scratch arrays (65536 quads = 512 KiB/array). */
    static final int MAX_POOLED_QUADS = 65_536;
    /** Cutoff below which packed in-place insertion sort runs directly. */
    private static final int INSERTION_THRESHOLD = 48;
    /** Cutoff below which in-place Introsort runs; above this, O(N) fused radix sort runs. */
    private static final int RADIX8_THRESHOLD = 256;
    /** Cutoff above which 3-pass 11-11-10-bit radix sort replaces 4-pass 8-bit radix sort. */
    private static final int RADIX11_THRESHOLD = 8_192;
    /** Sub-range insertion cutoff inside Introsort. */
    private static final int QSORT_INSERTION_CUTOFF = 24;

    private static final int COMPACT_BAKED_QUAD_BYTES = 64;

    /** Sentinel returned by {@link #tryBuildSortedIndexBuffer} when the hook defers to vanilla. */
    public static final Object UNHANDLED = new Object();

    /**
     * Exact 256-entry lookup table matching {@code SectionBufferBuilder.unpackPositionChannel(int)}:
     * {@code ((v & 255) - 7) / 15.0f}.
     */
    static final float[] UNPACK_POS_CHANNEL = buildUnpackPosTable();

    private static final ThreadLocal<SortScratch> TL_SCRATCH = ThreadLocal.withInitial(SortScratch::new);

    private static final AtomicLong STAT_SORTS = new AtomicLong();
    private static final AtomicLong STAT_QUADS = new AtomicLong();
    private static final AtomicLong STAT_ALREADY_SORTED = new AtomicLong();
    private static final AtomicLong STAT_RADIX_SORTS = new AtomicLong();
    private static final AtomicLong STAT_CENTROID_DECODES = new AtomicLong();

    private TranslucentSortAccel() {}

    private static float[] buildUnpackPosTable() {
        float[] lut = new float[256];
        for (int i = 0; i < 256; i++) {
            lut[i] = (float) (i - 7) / 15.0f;
        }
        return lut;
    }

    /** Returns {@code true} when fast translucent sorting is active. */
    public static boolean isEnabled() {
        return RenderpearlTerrainAccel.terrainRebuildEnabled
            && !RenderpearlTerrainAccel.DISABLE_FAST_TRANSLUCENT_SORT;
    }

    /** Returns an optional stats fragment appended to {@link RenderpearlTerrainAccel#statsSummary()}. */
    static String statsSummary() {
        long sorts = STAT_SORTS.get();
        long quads = STAT_QUADS.get();
        long sortedFast = STAT_ALREADY_SORTED.get();
        long radix = STAT_RADIX_SORTS.get();
        long decodes = STAT_CENTROID_DECODES.get();
        if (sorts == 0L && decodes == 0L) {
            return "";
        }
        return String.format(
            Locale.ROOT,
            " translucentSort(calls=%d,quads=%d,inOrder=%d,radix=%d,decodes=%d)",
            sorts, quads, sortedFast, radix, decodes
        );
    }

    // -------------------------------------------------------------------------
    // 1. VertexSorting factory hooks
    // -------------------------------------------------------------------------

    /** Hook at the head of {@code VertexSorting.byDistance(float, float, float)}. */
    public static VertexSorting tryCreateByDistance(float x, float y, float z) {
        if (!isEnabled()) {
            return null;
        }
        return new FixedDistanceSorting(x, y, z);
    }

    /** Hook at the head of {@code VertexSorting.byDistance(Vector3fc)}. */
    public static VertexSorting tryCreateByDistance(Vector3fc origin) {
        if (!isEnabled() || origin == null || origin.getClass() != Vector3f.class) {
            return null;
        }
        return new RefDistanceSorting((Vector3f) origin);
    }

    /** Hook at the head of {@code VertexSorting.byDistance(VertexSorting$DistanceFunction)}. */
    public static VertexSorting tryCreateByFunction(VertexSorting.DistanceFunction fn) {
        if (!isEnabled() || fn == null) {
            return null;
        }
        return new FunctionSorting(fn);
    }

    // -------------------------------------------------------------------------
    // 2. MeshData$SortState hooks
    // -------------------------------------------------------------------------

    /**
     * Hook at the head of {@code MeshData$SortState.buildSortedIndexBuffer}.
     * Returns {@link #UNHANDLED} to fall back to vanilla, or a {@link ByteBufferBuilder.Result}
     * (possibly {@code null} when zero bytes were reserved) when handled.
     */
    public static Object tryBuildSortedIndexBuffer(
        CompactVectorArray centroids,
        IndexType indexType,
        ByteBufferBuilder buffer,
        VertexSorting sorting
    ) {
        if (!isEnabled() || centroids == null || buffer == null || sorting == null) {
            return UNHANDLED;
        }
        boolean isInt;
        if (indexType == IndexType.SHORT) {
            isInt = false;
        } else if (indexType == IndexType.INT) {
            isInt = true;
        } else {
            return UNHANDLED;
        }
        int n = centroids.size();
        if (n < 0) {
            return UNHANDLED;
        }
        int bytesPerQuad = isInt ? 24 : 12;
        if ((long) n * bytesPerQuad > Integer.MAX_VALUE) {
            return UNHANDLED;
        }
        if (n == 0) {
            if (sorting instanceof FixedDistanceSorting
                || sorting == VertexSorting.DISTANCE_TO_ORIGIN
                || sorting instanceof RefDistanceSorting
                || sorting == VertexSorting.ORTHOGRAPHIC_Z
                || sorting instanceof FunctionSorting) {
                buffer.reserve(0);
                return buffer.build();
            }
            return UNHANDLED;
        }
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_SORTS.incrementAndGet();
            STAT_QUADS.addAndGet(n);
        }

        if (sorting instanceof FixedDistanceSorting fixed) {
            sortByDistanceToBuilder(centroids, n, fixed.x, fixed.y, fixed.z, buffer, isInt, bytesPerQuad);
            return buffer.build();
        }
        if (sorting == VertexSorting.DISTANCE_TO_ORIGIN) {
            sortByDistanceToBuilder(centroids, n, 0.0f, 0.0f, 0.0f, buffer, isInt, bytesPerQuad);
            return buffer.build();
        }
        if (sorting instanceof RefDistanceSorting ref) {
            Vector3f o = ref.origin;
            sortByDistanceToBuilder(centroids, n, o.x, o.y, o.z, buffer, isInt, bytesPerQuad);
            return buffer.build();
        }
        if (sorting == VertexSorting.ORTHOGRAPHIC_Z) {
            sortByOrthoZToBuilder(centroids, n, buffer, isInt, bytesPerQuad);
            return buffer.build();
        }
        if (sorting instanceof FunctionSorting func) {
            sortByFunctionToBuilder(centroids, n, func.fn, buffer, isInt, bytesPerQuad);
            return buffer.build();
        }

        // Arbitrary custom VertexSorting: preserve exact single-call order, still avoid MutableLong + 6x IntConsumer.
        int[] order = sorting.sort(centroids);
        int outCount = order.length;
        int totalBytes = Math.multiplyExact(outCount, bytesPerQuad);
        long ptr = buffer.reserve(totalBytes);
        if (outCount > 0) {
            writeIndicesDirect(order, outCount, ptr, isInt);
        }
        return buffer.build();
    }

    /**
     * Hook at the head of {@code MeshData$SortState.writeSortedIndexBuffer(ByteBuffer, VertexSorting)}.
     * Returns {@code true} when handled, or {@code false} to fall back to vanilla.
     */
    public static boolean tryWriteSortedIndexBuffer(
        CompactVectorArray centroids,
        IndexType indexType,
        ByteBuffer buffer,
        VertexSorting sorting
    ) {
        if (!isEnabled() || centroids == null || buffer == null || sorting == null) {
            return false;
        }
        boolean isInt;
        if (indexType == IndexType.SHORT) {
            isInt = false;
        } else if (indexType == IndexType.INT) {
            isInt = true;
        } else {
            return false;
        }
        int n = centroids.size();
        if (n < 0) {
            return false;
        }
        if (n == 0) {
            if (sorting instanceof FixedDistanceSorting
                || sorting == VertexSorting.DISTANCE_TO_ORIGIN
                || sorting instanceof RefDistanceSorting
                || sorting == VertexSorting.ORTHOGRAPHIC_Z
                || sorting instanceof FunctionSorting) {
                return true;
            }
            return false;
        }
        int bytesPerQuad = isInt ? 24 : 12;
        long totalBytesLong = (long) n * bytesPerQuad;
        if (totalBytesLong > buffer.remaining()) {
            return false; // let vanilla throw BufferOverflowException
        }
        int totalBytes = (int) totalBytesLong;
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_SORTS.incrementAndGet();
            STAT_QUADS.addAndGet(n);
        }

        int startPos = buffer.position();
        if (sorting instanceof FixedDistanceSorting fixed) {
            sortByDistanceToByteBuffer(centroids, n, fixed.x, fixed.y, fixed.z, buffer, startPos, isInt);
            buffer.position(startPos + totalBytes);
            return true;
        }
        if (sorting == VertexSorting.DISTANCE_TO_ORIGIN) {
            sortByDistanceToByteBuffer(centroids, n, 0.0f, 0.0f, 0.0f, buffer, startPos, isInt);
            buffer.position(startPos + totalBytes);
            return true;
        }
        if (sorting instanceof RefDistanceSorting ref) {
            Vector3f o = ref.origin;
            sortByDistanceToByteBuffer(centroids, n, o.x, o.y, o.z, buffer, startPos, isInt);
            buffer.position(startPos + totalBytes);
            return true;
        }
        if (sorting == VertexSorting.ORTHOGRAPHIC_Z) {
            sortByOrthoZToByteBuffer(centroids, n, buffer, startPos, isInt);
            buffer.position(startPos + totalBytes);
            return true;
        }
        if (sorting instanceof FunctionSorting func) {
            sortByFunctionToByteBuffer(centroids, n, func.fn, buffer, startPos, isInt);
            buffer.position(startPos + totalBytes);
            return true;
        }

        int[] order = sorting.sort(centroids);
        long needed = (long) order.length * bytesPerQuad;
        if (needed > buffer.remaining()) {
            throw new java.nio.BufferOverflowException();
        }
        writeIndicesByteBuffer(order, order.length, buffer, startPos, isInt);
        buffer.position(startPos + (int) needed);
        return true;
    }

    // -------------------------------------------------------------------------
    // 3. Centroid decode optimizations (MeshData)
    // -------------------------------------------------------------------------

    /**
     * Fast-path decode for compact 64-byte {@code BakedQuad} translucent meshes, using the
     * 256-entry position-channel LUT and direct {@code CompactVectorArray} array access.
     */
    static void decodeCompactQuadCentroids(
        ByteBuffer buf,
        int vertexCount,
        ChunkSectionLayer layer,
        CompactVectorArray out,
        int outOffset
    ) {
        int faceCount = vertexCount >>> 2;
        if (faceCount <= 0) {
            return;
        }
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_CENTROID_DECODES.incrementAndGet();
        }
        int faceSize = layer.vertexBufferFaceSize();
        long faceBase = MemoryUtil.memAddress(buf);
        long bakedBase = faceBase + (long) faceCount * faceSize;
        float[] lut = UNPACK_POS_CHANNEL;
        float[] dst = tryGetWritableContents(out, outOffset, faceCount);
        long fp = faceBase;
        if (dst != null) {
            int o = outOffset * 3;
            for (int i = 0; i < faceCount; i++, fp += faceSize, o += 3) {
                int posPacked = MemoryUtil.memGetIntUnaligned(fp);
                int bqIdx = MemoryUtil.memGetIntUnaligned(fp + 20L);
                float ox = lut[posPacked & 0xFF];
                float oy = lut[(posPacked >>> 8) & 0xFF];
                float oz = lut[(posPacked >>> 16) & 0xFF];
                long qp = bakedBase + (long) bqIdx * COMPACT_BAKED_QUAD_BYTES;
                long c0 = MemoryUtil.memGetLongUnaligned(qp);
                long c2 = MemoryUtil.memGetLongUnaligned(qp + 32L);
                float x0 = RenderpearlTerrainAccel.unpackCompactCoord((int) c0) + ox;
                float y0 = RenderpearlTerrainAccel.unpackCompactCoord((int) (c0 >>> 21)) + oy;
                float z0 = RenderpearlTerrainAccel.unpackCompactCoord((int) (c0 >>> 42)) + oz;
                float x2 = RenderpearlTerrainAccel.unpackCompactCoord((int) c2) + ox;
                float y2 = RenderpearlTerrainAccel.unpackCompactCoord((int) (c2 >>> 21)) + oy;
                float z2 = RenderpearlTerrainAccel.unpackCompactCoord((int) (c2 >>> 42)) + oz;
                dst[o] = (x0 + x2) * 0.5f;
                dst[o + 1] = (y0 + y2) * 0.5f;
                dst[o + 2] = (z0 + z2) * 0.5f;
            }
        } else {
            for (int i = 0; i < faceCount; i++, fp += faceSize) {
                int posPacked = MemoryUtil.memGetIntUnaligned(fp);
                int bqIdx = MemoryUtil.memGetIntUnaligned(fp + 20L);
                float ox = lut[posPacked & 0xFF];
                float oy = lut[(posPacked >>> 8) & 0xFF];
                float oz = lut[(posPacked >>> 16) & 0xFF];
                long qp = bakedBase + (long) bqIdx * COMPACT_BAKED_QUAD_BYTES;
                long c0 = MemoryUtil.memGetLongUnaligned(qp);
                long c2 = MemoryUtil.memGetLongUnaligned(qp + 32L);
                float x0 = RenderpearlTerrainAccel.unpackCompactCoord((int) c0) + ox;
                float y0 = RenderpearlTerrainAccel.unpackCompactCoord((int) (c0 >>> 21)) + oy;
                float z0 = RenderpearlTerrainAccel.unpackCompactCoord((int) (c0 >>> 42)) + oz;
                float x2 = RenderpearlTerrainAccel.unpackCompactCoord((int) c2) + ox;
                float y2 = RenderpearlTerrainAccel.unpackCompactCoord((int) (c2 >>> 21)) + oy;
                float z2 = RenderpearlTerrainAccel.unpackCompactCoord((int) (c2 >>> 42)) + oz;
                out.set(outOffset + i, (x0 + x2) * 0.5f, (y0 + y2) * 0.5f, (z0 + z2) * 0.5f);
            }
        }
    }

    /**
     * Fast-path decode for vanilla (non-compact) {@code MeshData.decodeQuadCentroidsFromPerFaceData}.
     * Replaces 6 {@code ByteBuffer.getFloat} calls and 3 float divisions per quad with direct
     * {@link MemoryUtil#memGetFloat} reads and the 256-entry LUT while keeping bit-exact float math.
     */
    static boolean tryDecodeVanillaQuadCentroids(
        ByteBuffer buf,
        int vertexCount,
        ChunkSectionLayer layer,
        CompactVectorArray out,
        int outOffset
    ) {
        if (!isEnabled() || buf == null || layer == null || out == null
            || !buf.isDirect() || buf.order() != ByteOrder.nativeOrder() || buf.position() != 0) {
            return false;
        }
        int faceCount = vertexCount / 4;
        if (faceCount <= 0) {
            return true;
        }
        int faceSize = layer.vertexBufferFaceSize();
        int bakedFaceSize = layer.vertexBufferBakedFaceSize();
        int corner2Off = (bakedFaceSize / 4) * 2;
        long limit = buf.limit();
        long facesBytes = (long) faceCount * faceSize;
        if (faceSize < 24 || bakedFaceSize < 12 || corner2Off < 0
            || corner2Off + 12 > bakedFaceSize || facesBytes > limit) {
            return false;
        }
        long maxBakedCountLong = (limit - facesBytes) / bakedFaceSize;
        int maxBakedCount = maxBakedCountLong > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) maxBakedCountLong;
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_CENTROID_DECODES.incrementAndGet();
        }

        long faceBase = MemoryUtil.memAddress(buf);
        long bakedBase = faceBase + facesBytes;
        float[] lut = UNPACK_POS_CHANNEL;
        float[] dst = tryGetWritableContents(out, outOffset, faceCount);
        long fp = faceBase;
        if (dst != null) {
            int o = outOffset * 3;
            for (int i = 0; i < faceCount; i++, fp += faceSize, o += 3) {
                int posPacked = MemoryUtil.memGetIntUnaligned(fp);
                int bqIdx = MemoryUtil.memGetIntUnaligned(fp + 20L);
                if (Integer.compareUnsigned(bqIdx, maxBakedCount) >= 0) {
                    return false;
                }
                float ox = lut[posPacked & 0xFF];
                float oy = lut[(posPacked >>> 8) & 0xFF];
                float oz = lut[(posPacked >>> 16) & 0xFF];
                long qp0 = bakedBase + (long) bqIdx * bakedFaceSize;
                long qp2 = qp0 + corner2Off;
                float x0 = MemoryUtil.memGetFloatUnaligned(qp0) + ox;
                float y0 = MemoryUtil.memGetFloatUnaligned(qp0 + 4L) + oy;
                float z0 = MemoryUtil.memGetFloatUnaligned(qp0 + 8L) + oz;
                float x2 = MemoryUtil.memGetFloatUnaligned(qp2) + ox;
                float y2 = MemoryUtil.memGetFloatUnaligned(qp2 + 4L) + oy;
                float z2 = MemoryUtil.memGetFloatUnaligned(qp2 + 8L) + oz;
                dst[o] = (x0 + x2) * 0.5f;
                dst[o + 1] = (y0 + y2) * 0.5f;
                dst[o + 2] = (z0 + z2) * 0.5f;
            }
        } else {
            for (int i = 0; i < faceCount; i++, fp += faceSize) {
                int posPacked = MemoryUtil.memGetIntUnaligned(fp);
                int bqIdx = MemoryUtil.memGetIntUnaligned(fp + 20L);
                if (Integer.compareUnsigned(bqIdx, maxBakedCount) >= 0) {
                    return false;
                }
                float ox = lut[posPacked & 0xFF];
                float oy = lut[(posPacked >>> 8) & 0xFF];
                float oz = lut[(posPacked >>> 16) & 0xFF];
                long qp0 = bakedBase + (long) bqIdx * bakedFaceSize;
                long qp2 = qp0 + corner2Off;
                float x0 = MemoryUtil.memGetFloatUnaligned(qp0) + ox;
                float y0 = MemoryUtil.memGetFloatUnaligned(qp0 + 4L) + oy;
                float z0 = MemoryUtil.memGetFloatUnaligned(qp0 + 8L) + oz;
                float x2 = MemoryUtil.memGetFloatUnaligned(qp2) + ox;
                float y2 = MemoryUtil.memGetFloatUnaligned(qp2 + 4L) + oy;
                float z2 = MemoryUtil.memGetFloatUnaligned(qp2 + 8L) + oz;
                out.set(outOffset + i, (x0 + x2) * 0.5f, (y0 + y2) * 0.5f, (z0 + z2) * 0.5f);
            }
        }
        return true;
    }

    /**
     * Hook at the head of {@code MeshData.decodeQuadCentroids(ByteBuffer, int, VertexFormat, CompactVectorArray, int)}.
     * Accelerates {@code StagedVertexBuffer} translucent quad centroid decoding with direct memory reads.
     */
    public static boolean tryDecodeQuadCentroids(
        ByteBuffer buf,
        int vertexCount,
        VertexFormat format,
        CompactVectorArray out,
        int outOffset
    ) {
        if (!isEnabled() || buf == null || format == null || out == null
            || !buf.isDirect() || buf.order() != ByteOrder.nativeOrder()) {
            return false;
        }
        VertexFormatElement posElem = format.getElement("Position");
        if (posElem == null) {
            return false; // let vanilla throw IllegalArgumentException
        }
        int count = vertexCount / 4;
        if (count <= 0) {
            return true;
        }
        int vSize = format.getVertexSize();
        int posOff = posElem.offset();
        long qSize = (long) vSize * 4L;
        long v2Off = (long) vSize * 2L;
        if (vSize < 12 || posOff < 0 || posOff > vSize - 12 || (long) count * qSize > buf.remaining()) {
            return false;
        }
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_CENTROID_DECODES.incrementAndGet();
        }
        long p0 = MemoryUtil.memAddress(buf) + posOff;
        float[] dst = tryGetWritableContents(out, outOffset, count);
        if (dst != null) {
            int o = outOffset * 3;
            for (int i = 0; i < count; i++, p0 += qSize, o += 3) {
                long p2 = p0 + v2Off;
                float x0 = MemoryUtil.memGetFloatUnaligned(p0);
                float y0 = MemoryUtil.memGetFloatUnaligned(p0 + 4L);
                float z0 = MemoryUtil.memGetFloatUnaligned(p0 + 8L);
                float x2 = MemoryUtil.memGetFloatUnaligned(p2);
                float y2 = MemoryUtil.memGetFloatUnaligned(p2 + 4L);
                float z2 = MemoryUtil.memGetFloatUnaligned(p2 + 8L);
                dst[o] = (x0 + x2) * 0.5f;
                dst[o + 1] = (y0 + y2) * 0.5f;
                dst[o + 2] = (z0 + z2) * 0.5f;
            }
        } else {
            for (int i = 0; i < count; i++, p0 += qSize) {
                long p2 = p0 + v2Off;
                float x0 = MemoryUtil.memGetFloatUnaligned(p0);
                float y0 = MemoryUtil.memGetFloatUnaligned(p0 + 4L);
                float z0 = MemoryUtil.memGetFloatUnaligned(p0 + 8L);
                float x2 = MemoryUtil.memGetFloatUnaligned(p2);
                float y2 = MemoryUtil.memGetFloatUnaligned(p2 + 4L);
                float z2 = MemoryUtil.memGetFloatUnaligned(p2 + 8L);
                out.set(outOffset + i, (x0 + x2) * 0.5f, (y0 + y2) * 0.5f, (z0 + z2) * 0.5f);
            }
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // 4. Key encoding (bit-exact IEEE-754 descending Float.compare order)
    // -------------------------------------------------------------------------

    /**
     * Maps {@code float d} to a signed {@code int} key whose ascending signed order matches
     * descending {@code Float.compare(b, a)} order (NaN first, then +Inf, ..., +0.0f, -0.0f, ..., -Inf).
     * All NaN bit patterns map to the same key via {@link Float#floatToIntBits(float)}.
     */
    static int signedDescKey(float d) {
        int bits = Float.floatToIntBits(d);
        return ~(bits ^ ((bits >> 31) & 0x7FFFFFFF));
    }

    /**
     * Maps {@code float d} to an unsigned 32-bit key (stored in {@code int}) whose ascending
     * unsigned order matches descending {@code Float.compare(b, a)} order.
     */
    static int unsignedDescKey(float d) {
        int bits = Float.floatToIntBits(d);
        return bits >= 0 ? (bits ^ 0x7FFFFFFF) : bits;
    }

    /** Exact distance-squared formula matching JOML {@code Vector3f.distanceSquared(Vector3fc)}. */
    static float distanceSquaredExact(float ox, float oy, float oz, float cx, float cy, float cz) {
        float dx = ox - cx;
        float dy = oy - cy;
        float dz = oz - cz;
        return org.joml.Math.fma(dx, dx, org.joml.Math.fma(dy, dy, dz * dz));
    }

    // -------------------------------------------------------------------------
    // 5. Direct ByteBufferBuilder sort + emit pipelines (zero allocation)
    // -------------------------------------------------------------------------

    private static void sortByDistanceToBuilder(
        CompactVectorArray centroids,
        int n,
        float ox,
        float oy,
        float oz,
        ByteBufferBuilder buffer,
        boolean isInt,
        int bytesPerQuad
    ) {
        if (n == 1) {
            long ptr = buffer.reserve(bytesPerQuad);
            emitOneQuadDirect(ptr, 0, isInt);
            return;
        }
        float[] coords = tryGetContents(centroids);
        if (n == 2) {
            float d0;
            float d1;
            if (coords != null) {
                d0 = distanceSquaredExact(ox, oy, oz, coords[0], coords[1], coords[2]);
                d1 = distanceSquaredExact(ox, oy, oz, coords[3], coords[4], coords[5]);
            } else {
                d0 = distanceSquaredExact(ox, oy, oz, centroids.getX(0), centroids.getY(0), centroids.getZ(0));
                d1 = distanceSquaredExact(ox, oy, oz, centroids.getX(1), centroids.getY(1), centroids.getZ(1));
            }
            long ptr = buffer.reserve(bytesPerQuad << 1);
            emitTwoQuadsDirect(ptr, signedDescKey(d0) <= signedDescKey(d1), isInt);
            return;
        }

        SortScratch s = borrowScratch();
        try {
            if (n <= RADIX8_THRESHOLD) {
                long[] pairs = s.acquirePairA(n);
                int orderState = fillDistanceSignedPairs(centroids, coords, n, ox, oy, oz, pairs);
                long ptr = buffer.reserve(n * bytesPerQuad);
                if (orderState == ORDER_ASCENDING) {
                    recordAlreadySorted();
                    emitIdentityDirect(n, ptr, isInt);
                    return;
                }
                if (orderState == ORDER_STRICTLY_REVERSE) {
                    recordAlreadySorted();
                    emitReverseIdentityDirect(n, ptr, isInt);
                    return;
                }
                sortSmallPairs(pairs, n);
                emitPairsDirect(pairs, n, ptr, isInt);
                return;
            }

            if (n < RADIX11_THRESHOLD) {
                sortByDistanceRadix8ToBuilder(s, centroids, coords, n, ox, oy, oz, buffer, isInt, bytesPerQuad);
            } else {
                sortByDistanceRadix11ToBuilder(s, centroids, coords, n, ox, oy, oz, buffer, isInt, bytesPerQuad);
            }
        } finally {
            s.inUse = false;
        }
    }

    private static void sortByOrthoZToBuilder(
        CompactVectorArray centroids,
        int n,
        ByteBufferBuilder buffer,
        boolean isInt,
        int bytesPerQuad
    ) {
        if (n == 1) {
            long ptr = buffer.reserve(bytesPerQuad);
            emitOneQuadDirect(ptr, 0, isInt);
            return;
        }
        float[] coords = tryGetContents(centroids);
        if (n == 2) {
            float d0 = -(coords != null ? coords[2] : centroids.getZ(0));
            float d1 = -(coords != null ? coords[5] : centroids.getZ(1));
            long ptr = buffer.reserve(bytesPerQuad << 1);
            emitTwoQuadsDirect(ptr, signedDescKey(d0) <= signedDescKey(d1), isInt);
            return;
        }
        SortScratch s = borrowScratch();
        try {
            if (n <= RADIX8_THRESHOLD) {
                long[] pairs = s.acquirePairA(n);
                int orderState = fillOrthoZSignedPairs(centroids, coords, n, pairs);
                long ptr = buffer.reserve(n * bytesPerQuad);
                if (orderState == ORDER_ASCENDING) {
                    recordAlreadySorted();
                    emitIdentityDirect(n, ptr, isInt);
                    return;
                }
                if (orderState == ORDER_STRICTLY_REVERSE) {
                    recordAlreadySorted();
                    emitReverseIdentityDirect(n, ptr, isInt);
                    return;
                }
                sortSmallPairs(pairs, n);
                emitPairsDirect(pairs, n, ptr, isInt);
                return;
            }
            long[] src = s.acquirePairA(n);
            long state = fillOrthoZUnsignedPairs(centroids, coords, n, src);
            if (n < RADIX11_THRESHOLD) {
                finishRadix8ToBuilder(s, state, n, src, buffer, isInt, bytesPerQuad);
            } else {
                finishRadix11ToBuilder(s, state, n, src, buffer, isInt, bytesPerQuad);
            }
        } finally {
            s.inUse = false;
        }
    }

    private static void sortByFunctionToBuilder(
        CompactVectorArray centroids,
        int n,
        VertexSorting.DistanceFunction fn,
        ByteBufferBuilder buffer,
        boolean isInt,
        int bytesPerQuad
    ) {
        SortScratch s = borrowScratch();
        try {
            Vector3f v = s.vec;
            float[] coords = tryGetContents(centroids);
            if (n == 1) {
                // Still invoke fn once to preserve any side effect / exception contract.
                evalFunction(centroids, coords, 0, v, fn);
                long ptr = buffer.reserve(bytesPerQuad);
                emitOneQuadDirect(ptr, 0, isInt);
                return;
            }
            if (n <= RADIX8_THRESHOLD) {
                long[] pairs = s.acquirePairA(n);
                int orderState = fillFunctionSignedPairs(centroids, coords, n, v, fn, pairs);
                long ptr = buffer.reserve(n * bytesPerQuad);
                if (orderState == ORDER_ASCENDING) {
                    recordAlreadySorted();
                    emitIdentityDirect(n, ptr, isInt);
                    return;
                }
                if (orderState == ORDER_STRICTLY_REVERSE) {
                    recordAlreadySorted();
                    emitReverseIdentityDirect(n, ptr, isInt);
                    return;
                }
                sortSmallPairs(pairs, n);
                emitPairsDirect(pairs, n, ptr, isInt);
                return;
            }
            long[] src = s.acquirePairA(n);
            long state = fillFunctionUnsignedPairs(centroids, coords, n, v, fn, src);
            if (n < RADIX11_THRESHOLD) {
                finishRadix8ToBuilder(s, state, n, src, buffer, isInt, bytesPerQuad);
            } else {
                finishRadix11ToBuilder(s, state, n, src, buffer, isInt, bytesPerQuad);
            }
        } finally {
            s.inUse = false;
        }
    }

    // -------------------------------------------------------------------------
    // 6. ByteBuffer sort + emit pipelines (StagedVertexBuffer & tests)
    // -------------------------------------------------------------------------

    private static void sortByDistanceToByteBuffer(
        CompactVectorArray centroids,
        int n,
        float ox,
        float oy,
        float oz,
        ByteBuffer buf,
        int startPos,
        boolean isInt
    ) {
        if (n == 1) {
            emitOneQuadByteBuffer(buf, startPos, 0, isInt);
            return;
        }
        float[] coords = tryGetContents(centroids);
        if (n == 2) {
            float d0;
            float d1;
            if (coords != null) {
                d0 = distanceSquaredExact(ox, oy, oz, coords[0], coords[1], coords[2]);
                d1 = distanceSquaredExact(ox, oy, oz, coords[3], coords[4], coords[5]);
            } else {
                d0 = distanceSquaredExact(ox, oy, oz, centroids.getX(0), centroids.getY(0), centroids.getZ(0));
                d1 = distanceSquaredExact(ox, oy, oz, centroids.getX(1), centroids.getY(1), centroids.getZ(1));
            }
            emitTwoQuadsByteBuffer(buf, startPos, signedDescKey(d0) <= signedDescKey(d1), isInt);
            return;
        }
        SortScratch s = borrowScratch();
        try {
            if (n <= RADIX8_THRESHOLD) {
                long[] pairs = s.acquirePairA(n);
                int orderState = fillDistanceSignedPairs(centroids, coords, n, ox, oy, oz, pairs);
                if (orderState == ORDER_ASCENDING) {
                    recordAlreadySorted();
                    emitIdentityByteBuffer(n, buf, startPos, isInt);
                    return;
                }
                if (orderState == ORDER_STRICTLY_REVERSE) {
                    recordAlreadySorted();
                    emitReverseIdentityByteBuffer(n, buf, startPos, isInt);
                    return;
                }
                sortSmallPairs(pairs, n);
                emitPairsByteBuffer(pairs, n, buf, startPos, isInt);
                return;
            }
            long[] src = s.acquirePairA(n);
            long state = fillDistanceUnsignedPairs(centroids, coords, n, ox, oy, oz, src);
            long[] sorted = n < RADIX11_THRESHOLD
                ? finishRadix8Pairs(s, state, n, src)
                : finishRadix11Pairs(s, state, n, src);
            if (sorted == null) {
                recordAlreadySorted();
                if (decodeOrderState(state) == ORDER_STRICTLY_REVERSE) {
                    emitReverseIdentityByteBuffer(n, buf, startPos, isInt);
                } else {
                    emitIdentityByteBuffer(n, buf, startPos, isInt);
                }
                return;
            }
            emitPairsByteBuffer(sorted, n, buf, startPos, isInt);
        } finally {
            s.inUse = false;
        }
    }

    private static void sortByOrthoZToByteBuffer(
        CompactVectorArray centroids,
        int n,
        ByteBuffer buf,
        int startPos,
        boolean isInt
    ) {
        if (n == 1) {
            emitOneQuadByteBuffer(buf, startPos, 0, isInt);
            return;
        }
        float[] coords = tryGetContents(centroids);
        if (n == 2) {
            float d0 = -(coords != null ? coords[2] : centroids.getZ(0));
            float d1 = -(coords != null ? coords[5] : centroids.getZ(1));
            emitTwoQuadsByteBuffer(buf, startPos, signedDescKey(d0) <= signedDescKey(d1), isInt);
            return;
        }
        SortScratch s = borrowScratch();
        try {
            if (n <= RADIX8_THRESHOLD) {
                long[] pairs = s.acquirePairA(n);
                int orderState = fillOrthoZSignedPairs(centroids, coords, n, pairs);
                if (orderState == ORDER_ASCENDING) {
                    recordAlreadySorted();
                    emitIdentityByteBuffer(n, buf, startPos, isInt);
                    return;
                }
                if (orderState == ORDER_STRICTLY_REVERSE) {
                    recordAlreadySorted();
                    emitReverseIdentityByteBuffer(n, buf, startPos, isInt);
                    return;
                }
                sortSmallPairs(pairs, n);
                emitPairsByteBuffer(pairs, n, buf, startPos, isInt);
                return;
            }
            long[] src = s.acquirePairA(n);
            long state = fillOrthoZUnsignedPairs(centroids, coords, n, src);
            long[] sorted = n < RADIX11_THRESHOLD
                ? finishRadix8Pairs(s, state, n, src)
                : finishRadix11Pairs(s, state, n, src);
            if (sorted == null) {
                recordAlreadySorted();
                if (decodeOrderState(state) == ORDER_STRICTLY_REVERSE) {
                    emitReverseIdentityByteBuffer(n, buf, startPos, isInt);
                } else {
                    emitIdentityByteBuffer(n, buf, startPos, isInt);
                }
                return;
            }
            emitPairsByteBuffer(sorted, n, buf, startPos, isInt);
        } finally {
            s.inUse = false;
        }
    }

    private static void sortByFunctionToByteBuffer(
        CompactVectorArray centroids,
        int n,
        VertexSorting.DistanceFunction fn,
        ByteBuffer buf,
        int startPos,
        boolean isInt
    ) {
        SortScratch s = borrowScratch();
        try {
            Vector3f v = s.vec;
            float[] coords = tryGetContents(centroids);
            if (n == 1) {
                evalFunction(centroids, coords, 0, v, fn);
                emitOneQuadByteBuffer(buf, startPos, 0, isInt);
                return;
            }
            if (n <= RADIX8_THRESHOLD) {
                long[] pairs = s.acquirePairA(n);
                int orderState = fillFunctionSignedPairs(centroids, coords, n, v, fn, pairs);
                if (orderState == ORDER_ASCENDING) {
                    recordAlreadySorted();
                    emitIdentityByteBuffer(n, buf, startPos, isInt);
                    return;
                }
                if (orderState == ORDER_STRICTLY_REVERSE) {
                    recordAlreadySorted();
                    emitReverseIdentityByteBuffer(n, buf, startPos, isInt);
                    return;
                }
                sortSmallPairs(pairs, n);
                emitPairsByteBuffer(pairs, n, buf, startPos, isInt);
                return;
            }
            long[] src = s.acquirePairA(n);
            long state = fillFunctionUnsignedPairs(centroids, coords, n, v, fn, src);
            long[] sorted = n < RADIX11_THRESHOLD
                ? finishRadix8Pairs(s, state, n, src)
                : finishRadix11Pairs(s, state, n, src);
            if (sorted == null) {
                recordAlreadySorted();
                if (decodeOrderState(state) == ORDER_STRICTLY_REVERSE) {
                    emitReverseIdentityByteBuffer(n, buf, startPos, isInt);
                } else {
                    emitIdentityByteBuffer(n, buf, startPos, isInt);
                }
                return;
            }
            emitPairsByteBuffer(sorted, n, buf, startPos, isInt);
        } finally {
            s.inUse = false;
        }
    }

    // -------------------------------------------------------------------------
    // 7. Standalone int[] sort (for direct VertexSorting.sort(CompactVectorArray) callers)
    // -------------------------------------------------------------------------

    static int[] sortByDistanceToArray(CompactVectorArray centroids, float ox, float oy, float oz) {
        int n = centroids.size();
        if (n < 0) {
            throw new NegativeArraySizeException(Integer.toString(n));
        }
        if (n == 0) {
            return new int[0];
        }
        if (n == 1) {
            return new int[] { 0 };
        }
        float[] coords = tryGetContents(centroids);
        if (n == 2) {
            float d0 = coords != null
                ? distanceSquaredExact(ox, oy, oz, coords[0], coords[1], coords[2])
                : distanceSquaredExact(ox, oy, oz, centroids.getX(0), centroids.getY(0), centroids.getZ(0));
            float d1 = coords != null
                ? distanceSquaredExact(ox, oy, oz, coords[3], coords[4], coords[5])
                : distanceSquaredExact(ox, oy, oz, centroids.getX(1), centroids.getY(1), centroids.getZ(1));
            return signedDescKey(d0) <= signedDescKey(d1) ? new int[] { 0, 1 } : new int[] { 1, 0 };
        }
        SortScratch s = borrowScratch();
        try {
            int[] out = new int[n];
            if (n <= RADIX8_THRESHOLD) {
                long[] pairs = s.acquirePairA(n);
                int orderState = fillDistanceSignedPairs(centroids, coords, n, ox, oy, oz, pairs);
                if (orderState == ORDER_ASCENDING) {
                    return fillIdentityArray(out, n);
                }
                if (orderState == ORDER_STRICTLY_REVERSE) {
                    return fillReverseArray(out, n);
                }
                sortSmallPairs(pairs, n);
                return extractIndices(pairs, out, n);
            }
            long[] src = s.acquirePairA(n);
            long state = fillDistanceUnsignedPairs(centroids, coords, n, ox, oy, oz, src);
            long[] sorted = n < RADIX11_THRESHOLD
                ? finishRadix8Pairs(s, state, n, src)
                : finishRadix11Pairs(s, state, n, src);
            if (sorted == null) {
                return decodeOrderState(state) == ORDER_STRICTLY_REVERSE
                    ? fillReverseArray(out, n)
                    : fillIdentityArray(out, n);
            }
            return extractIndices(sorted, out, n);
        } finally {
            s.inUse = false;
        }
    }

    static int[] sortByFunctionToArray(CompactVectorArray centroids, VertexSorting.DistanceFunction fn) {
        int n = centroids.size();
        if (n < 0) {
            throw new NegativeArraySizeException(Integer.toString(n));
        }
        if (n == 0) {
            return new int[0];
        }
        SortScratch s = borrowScratch();
        try {
            Vector3f v = s.vec;
            float[] coords = tryGetContents(centroids);
            if (n == 1) {
                evalFunction(centroids, coords, 0, v, fn);
                return new int[] { 0 };
            }
            int[] out = new int[n];
            if (n <= RADIX8_THRESHOLD) {
                long[] pairs = s.acquirePairA(n);
                int orderState = fillFunctionSignedPairs(centroids, coords, n, v, fn, pairs);
                if (orderState == ORDER_ASCENDING) {
                    return fillIdentityArray(out, n);
                }
                if (orderState == ORDER_STRICTLY_REVERSE) {
                    return fillReverseArray(out, n);
                }
                sortSmallPairs(pairs, n);
                return extractIndices(pairs, out, n);
            }
            long[] src = s.acquirePairA(n);
            long state = fillFunctionUnsignedPairs(centroids, coords, n, v, fn, src);
            long[] sorted = n < RADIX11_THRESHOLD
                ? finishRadix8Pairs(s, state, n, src)
                : finishRadix11Pairs(s, state, n, src);
            if (sorted == null) {
                return decodeOrderState(state) == ORDER_STRICTLY_REVERSE
                    ? fillReverseArray(out, n)
                    : fillIdentityArray(out, n);
            }
            return extractIndices(sorted, out, n);
        } finally {
            s.inUse = false;
        }
    }

    // -------------------------------------------------------------------------
    // 8. Key-fill + fused-histogram loops
    // -------------------------------------------------------------------------

    private static final int ORDER_UNSORTED = 0;
    private static final int ORDER_ASCENDING = 1;
    private static final int ORDER_STRICTLY_REVERSE = 2;

    private static long packRadixState(int orderState, int diff) {
        return (((long) orderState) << 32) | (diff & 0xFFFFFFFFL);
    }

    private static int decodeOrderState(long state) {
        return (int) (state >>> 32);
    }

    private static int fillDistanceSignedPairs(
        CompactVectorArray centroids,
        float[] coords,
        int n,
        float ox,
        float oy,
        float oz,
        long[] pairs
    ) {
        boolean asc = true;
        boolean strictDesc = true;
        int prevK = 0;
        if (coords != null) {
            for (int i = 0, o = 0; i < n; i++, o += 3) {
                int k = signedDescKey(distanceSquaredExact(ox, oy, oz, coords[o], coords[o + 1], coords[o + 2]));
                if (i > 0) {
                    if (k < prevK) asc = false;
                    if (k >= prevK) strictDesc = false;
                }
                prevK = k;
                pairs[i] = (((long) k) << 32) | (long) i;
            }
        } else {
            for (int i = 0; i < n; i++) {
                int k = signedDescKey(distanceSquaredExact(
                    ox, oy, oz, centroids.getX(i), centroids.getY(i), centroids.getZ(i)));
                if (i > 0) {
                    if (k < prevK) asc = false;
                    if (k >= prevK) strictDesc = false;
                }
                prevK = k;
                pairs[i] = (((long) k) << 32) | (long) i;
            }
        }
        return asc ? ORDER_ASCENDING : (strictDesc ? ORDER_STRICTLY_REVERSE : ORDER_UNSORTED);
    }

    private static int fillOrthoZSignedPairs(
        CompactVectorArray centroids,
        float[] coords,
        int n,
        long[] pairs
    ) {
        boolean asc = true;
        boolean strictDesc = true;
        int prevK = 0;
        if (coords != null) {
            for (int i = 0, o = 2; i < n; i++, o += 3) {
                int k = signedDescKey(-coords[o]);
                if (i > 0) {
                    if (k < prevK) asc = false;
                    if (k >= prevK) strictDesc = false;
                }
                prevK = k;
                pairs[i] = (((long) k) << 32) | (long) i;
            }
        } else {
            for (int i = 0; i < n; i++) {
                int k = signedDescKey(-centroids.getZ(i));
                if (i > 0) {
                    if (k < prevK) asc = false;
                    if (k >= prevK) strictDesc = false;
                }
                prevK = k;
                pairs[i] = (((long) k) << 32) | (long) i;
            }
        }
        return asc ? ORDER_ASCENDING : (strictDesc ? ORDER_STRICTLY_REVERSE : ORDER_UNSORTED);
    }

    private static int fillFunctionSignedPairs(
        CompactVectorArray centroids,
        float[] coords,
        int n,
        Vector3f v,
        VertexSorting.DistanceFunction fn,
        long[] pairs
    ) {
        boolean asc = true;
        boolean strictDesc = true;
        int prevK = 0;
        for (int i = 0; i < n; i++) {
            int k = signedDescKey(evalFunction(centroids, coords, i, v, fn));
            if (i > 0) {
                if (k < prevK) asc = false;
                if (k >= prevK) strictDesc = false;
            }
            prevK = k;
            pairs[i] = (((long) k) << 32) | (long) i;
        }
        return asc ? ORDER_ASCENDING : (strictDesc ? ORDER_STRICTLY_REVERSE : ORDER_UNSORTED);
    }

    private static long fillDistanceUnsignedPairs(
        CompactVectorArray centroids,
        float[] coords,
        int n,
        float ox,
        float oy,
        float oz,
        long[] src
    ) {
        boolean asc = true;
        boolean strictDesc = true;
        int firstK = 0;
        int prevK = 0;
        int diff = 0;
        if (coords != null) {
            for (int i = 0, o = 0; i < n; i++, o += 3) {
                int k = unsignedDescKey(distanceSquaredExact(ox, oy, oz, coords[o], coords[o + 1], coords[o + 2]));
                if (i == 0) {
                    firstK = k;
                } else {
                    int cmp = Integer.compareUnsigned(prevK, k);
                    if (cmp > 0) asc = false;
                    if (cmp <= 0) strictDesc = false;
                    diff |= (k ^ firstK);
                }
                prevK = k;
                src[i] = (((long) k) << 32) | (long) i;
            }
        } else {
            for (int i = 0; i < n; i++) {
                int k = unsignedDescKey(distanceSquaredExact(
                    ox, oy, oz, centroids.getX(i), centroids.getY(i), centroids.getZ(i)));
                if (i == 0) {
                    firstK = k;
                } else {
                    int cmp = Integer.compareUnsigned(prevK, k);
                    if (cmp > 0) asc = false;
                    if (cmp <= 0) strictDesc = false;
                    diff |= (k ^ firstK);
                }
                prevK = k;
                src[i] = (((long) k) << 32) | (long) i;
            }
        }
        int orderState = asc ? ORDER_ASCENDING : (strictDesc ? ORDER_STRICTLY_REVERSE : ORDER_UNSORTED);
        return packRadixState(orderState, diff);
    }

    private static long fillOrthoZUnsignedPairs(
        CompactVectorArray centroids,
        float[] coords,
        int n,
        long[] src
    ) {
        boolean asc = true;
        boolean strictDesc = true;
        int firstK = 0;
        int prevK = 0;
        int diff = 0;
        for (int i = 0; i < n; i++) {
            int k = unsignedDescKey(-(coords != null ? coords[i * 3 + 2] : centroids.getZ(i)));
            if (i == 0) {
                firstK = k;
            } else {
                int cmp = Integer.compareUnsigned(prevK, k);
                if (cmp > 0) asc = false;
                if (cmp <= 0) strictDesc = false;
                diff |= (k ^ firstK);
            }
            prevK = k;
            src[i] = (((long) k) << 32) | (long) i;
        }
        int orderState = asc ? ORDER_ASCENDING : (strictDesc ? ORDER_STRICTLY_REVERSE : ORDER_UNSORTED);
        return packRadixState(orderState, diff);
    }

    private static long fillFunctionUnsignedPairs(
        CompactVectorArray centroids,
        float[] coords,
        int n,
        Vector3f v,
        VertexSorting.DistanceFunction fn,
        long[] src
    ) {
        boolean asc = true;
        boolean strictDesc = true;
        int firstK = 0;
        int prevK = 0;
        int diff = 0;
        for (int i = 0; i < n; i++) {
            int k = unsignedDescKey(evalFunction(centroids, coords, i, v, fn));
            if (i == 0) {
                firstK = k;
            } else {
                int cmp = Integer.compareUnsigned(prevK, k);
                if (cmp > 0) asc = false;
                if (cmp <= 0) strictDesc = false;
                diff |= (k ^ firstK);
            }
            prevK = k;
            src[i] = (((long) k) << 32) | (long) i;
        }
        int orderState = asc ? ORDER_ASCENDING : (strictDesc ? ORDER_STRICTLY_REVERSE : ORDER_UNSORTED);
        return packRadixState(orderState, diff);
    }

    private static int[] buildHist8(SortScratch s, long[] src, int n, int diff) {
        int[] h = s.acquireHist8();
        boolean p0 = (diff & 0xFF) != 0;
        boolean p1 = (diff & 0xFF00) != 0;
        boolean p2 = (diff & 0xFF_0000) != 0;
        boolean p3 = (diff >>> 24) != 0;
        if (p0) Arrays.fill(h, 0, 256, 0);
        if (p1) Arrays.fill(h, 256, 512, 0);
        if (p2) Arrays.fill(h, 512, 768, 0);
        if (p3) Arrays.fill(h, 768, 1024, 0);
        for (int i = 0; i < n; i++) {
            int k = (int) (src[i] >>> 32);
            if (p0) h[k & 0xFF]++;
            if (p1) h[256 + ((k >>> 8) & 0xFF)]++;
            if (p2) h[512 + ((k >>> 16) & 0xFF)]++;
            if (p3) h[768 + (k >>> 24)]++;
        }
        return h;
    }

    private static int[] buildHist11(SortScratch s, long[] src, int n, int diff) {
        int[] h = s.acquireHist11();
        boolean p0 = (diff & 0x7FF) != 0;
        boolean p1 = ((diff >>> 11) & 0x7FF) != 0;
        boolean p2 = (diff >>> 22) != 0;
        if (p0) Arrays.fill(h, 0, 2048, 0);
        if (p1) Arrays.fill(h, 2048, 4096, 0);
        if (p2) Arrays.fill(h, 4096, 5120, 0);
        for (int i = 0; i < n; i++) {
            int k = (int) (src[i] >>> 32);
            if (p0) h[k & 0x7FF]++;
            if (p1) h[2048 + ((k >>> 11) & 0x7FF)]++;
            if (p2) h[4096 + (k >>> 22)]++;
        }
        return h;
    }

    private static float evalFunction(
        CompactVectorArray centroids,
        float[] coords,
        int i,
        Vector3f v,
        VertexSorting.DistanceFunction fn
    ) {
        if (coords != null) {
            int o = i * 3;
            v.set(coords[o], coords[o + 1], coords[o + 2]);
            return fn.apply(v);
        }
        return fn.apply(centroids.get(i, v));
    }

    // -------------------------------------------------------------------------
    // 9. Hybrid sorting kernels (Insertion, Introsort, Fused 8-bit & 11-bit Radix)
    // -------------------------------------------------------------------------

    private static void sortSmallPairs(long[] pairs, int n) {
        if (n <= INSERTION_THRESHOLD) {
            insertionSortLong(pairs, 0, n - 1);
        } else {
            introSortLong(pairs, 0, n - 1, 16);
        }
    }

    private static void insertionSortLong(long[] a, int lo, int hi) {
        for (int i = lo + 1; i <= hi; i++) {
            long e = a[i];
            int j = i - 1;
            if (a[j] > e) {
                do {
                    a[j + 1] = a[j];
                    j--;
                } while (j >= lo && a[j] > e);
                a[j + 1] = e;
            }
        }
    }

    private static void introSortLong(long[] a, int lo, int hi, int depthLimit) {
        while (hi - lo > QSORT_INSERTION_CUTOFF) {
            if (depthLimit == 0) {
                heapSortLong(a, lo, hi);
                return;
            }
            depthLimit--;
            int mid = (lo + hi) >>> 1;
            if (a[mid] < a[lo]) { long t = a[lo]; a[lo] = a[mid]; a[mid] = t; }
            if (a[hi] < a[lo]) { long t = a[lo]; a[lo] = a[hi]; a[hi] = t; }
            if (a[hi] < a[mid]) { long t = a[mid]; a[mid] = a[hi]; a[hi] = t; }
            long pivot = a[mid];
            int i = lo;
            int j = hi;
            while (true) {
                while (a[++i] < pivot) {}
                while (a[--j] > pivot) {}
                if (i >= j) break;
                long t = a[i]; a[i] = a[j]; a[j] = t;
            }
            if (j - lo < hi - j) {
                introSortLong(a, lo, j, depthLimit);
                lo = j + 1;
            } else {
                introSortLong(a, j + 1, hi, depthLimit);
                hi = j;
            }
        }
        insertionSortLong(a, lo, hi);
    }

    private static void heapSortLong(long[] a, int lo, int hi) {
        int len = hi - lo + 1;
        for (int k = (len >>> 1) - 1; k >= 0; k--) {
            siftDown(a, lo, k, len);
        }
        for (int end = len - 1; end > 0; end--) {
            long t = a[lo];
            a[lo] = a[lo + end];
            a[lo + end] = t;
            siftDown(a, lo, 0, end);
        }
    }

    private static void siftDown(long[] a, int lo, int k, int len) {
        long val = a[lo + k];
        int half = len >>> 1;
        while (k < half) {
            int child = (k << 1) + 1;
            int right = child + 1;
            long cVal = a[lo + child];
            if (right < len && a[lo + right] > cVal) {
                child = right;
                cVal = a[lo + right];
            }
            if (val >= cVal) {
                break;
            }
            a[lo + k] = cVal;
            k = child;
        }
        a[lo + k] = val;
    }

    private static void sortByDistanceRadix8ToBuilder(
        SortScratch s,
        CompactVectorArray centroids,
        float[] coords,
        int n,
        float ox,
        float oy,
        float oz,
        ByteBufferBuilder buffer,
        boolean isInt,
        int bytesPerQuad
    ) {
        long[] src = s.acquirePairA(n);
        long state = fillDistanceUnsignedPairs(centroids, coords, n, ox, oy, oz, src);
        finishRadix8ToBuilder(s, state, n, src, buffer, isInt, bytesPerQuad);
    }

    private static void sortByDistanceRadix11ToBuilder(
        SortScratch s,
        CompactVectorArray centroids,
        float[] coords,
        int n,
        float ox,
        float oy,
        float oz,
        ByteBufferBuilder buffer,
        boolean isInt,
        int bytesPerQuad
    ) {
        long[] src = s.acquirePairA(n);
        long state = fillDistanceUnsignedPairs(centroids, coords, n, ox, oy, oz, src);
        finishRadix11ToBuilder(s, state, n, src, buffer, isInt, bytesPerQuad);
    }

    private static void finishRadix8ToBuilder(
        SortScratch s,
        long state,
        int n,
        long[] src,
        ByteBufferBuilder buffer,
        boolean isInt,
        int bytesPerQuad
    ) {
        int orderState = decodeOrderState(state);
        if (orderState == ORDER_ASCENDING) {
            recordAlreadySorted();
            long ptr = buffer.reserve(n * bytesPerQuad);
            emitIdentityDirect(n, ptr, isInt);
            return;
        }
        if (orderState == ORDER_STRICTLY_REVERSE) {
            recordAlreadySorted();
            long ptr = buffer.reserve(n * bytesPerQuad);
            emitReverseIdentityDirect(n, ptr, isInt);
            return;
        }
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_RADIX_SORTS.incrementAndGet();
        }
        int diff = (int) state;
        int[] h = buildHist8(s, src, n, diff);
        int lastPass = 3;
        while (lastPass > 0 && ((diff >>> (lastPass << 3)) & 0xFF) == 0) {
            lastPass--;
        }
        long[] dst = null;
        for (int p = 0; p < lastPass; p++) {
            int shift = p << 3;
            if (((diff >>> shift) & 0xFF) == 0) {
                continue;
            }
            if (dst == null) {
                dst = s.acquirePairB(n);
            }
            int base = p << 8;
            prefixSum(h, base, 256);
            int kShift = 32 + shift;
            for (int i = 0; i < n; i++) {
                long e = src[i];
                dst[h[base + (int) ((e >>> kShift) & 0xFFL)]++] = e;
            }
            long[] tmp = src;
            src = dst;
            dst = tmp;
        }
        int base = lastPass << 8;
        prefixSum(h, base, 256);
        int kShift = 32 + (lastPass << 3);
        long ptr = buffer.reserve(n * bytesPerQuad);
        scatterFinalPassDirect(src, n, h, base, kShift, 0xFFL, ptr, isInt);
    }

    private static void finishRadix11ToBuilder(
        SortScratch s,
        long state,
        int n,
        long[] src,
        ByteBufferBuilder buffer,
        boolean isInt,
        int bytesPerQuad
    ) {
        int orderState = decodeOrderState(state);
        if (orderState == ORDER_ASCENDING) {
            recordAlreadySorted();
            long ptr = buffer.reserve(n * bytesPerQuad);
            emitIdentityDirect(n, ptr, isInt);
            return;
        }
        if (orderState == ORDER_STRICTLY_REVERSE) {
            recordAlreadySorted();
            long ptr = buffer.reserve(n * bytesPerQuad);
            emitReverseIdentityDirect(n, ptr, isInt);
            return;
        }
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_RADIX_SORTS.incrementAndGet();
        }
        int diff = (int) state;
        int[] h = buildHist11(s, src, n, diff);
        int lastPass = ((diff >>> 22) != 0) ? 2 : (((diff >>> 11) & 0x7FF) != 0 ? 1 : 0);
        long[] dst = null;
        if (lastPass > 0 && (diff & 0x7FF) != 0) {
            dst = s.acquirePairB(n);
            prefixSum(h, 0, 2048);
            for (int i = 0; i < n; i++) {
                long e = src[i];
                dst[h[(int) ((e >>> 32) & 0x7FFL)]++] = e;
            }
            long[] tmp = src; src = dst; dst = tmp;
        }
        if (lastPass > 1 && ((diff >>> 11) & 0x7FF) != 0) {
            if (dst == null) {
                dst = s.acquirePairB(n);
            }
            prefixSum(h, 2048, 2048);
            for (int i = 0; i < n; i++) {
                long e = src[i];
                dst[h[2048 + (int) ((e >>> 43) & 0x7FFL)]++] = e;
            }
            long[] tmp = src; src = dst; dst = tmp;
        }
        int base = lastPass == 0 ? 0 : (lastPass == 1 ? 2048 : 4096);
        int size = lastPass == 2 ? 1024 : 2048;
        int kShift = lastPass == 0 ? 32 : (lastPass == 1 ? 43 : 54);
        long mask = lastPass == 2 ? 0x3FFL : 0x7FFL;
        prefixSum(h, base, size);
        long ptr = buffer.reserve(n * bytesPerQuad);
        scatterFinalPassDirect(src, n, h, base, kShift, mask, ptr, isInt);
    }

    private static long[] finishRadix8Pairs(SortScratch s, long state, int n, long[] src) {
        int orderState = decodeOrderState(state);
        if (orderState != ORDER_UNSORTED) {
            return null;
        }
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_RADIX_SORTS.incrementAndGet();
        }
        int diff = (int) state;
        int[] h = buildHist8(s, src, n, diff);
        long[] dst = s.acquirePairB(n);
        for (int p = 0; p < 4; p++) {
            int shift = p << 3;
            if (((diff >>> shift) & 0xFF) == 0) {
                continue;
            }
            int base = p << 8;
            prefixSum(h, base, 256);
            int kShift = 32 + shift;
            for (int i = 0; i < n; i++) {
                long e = src[i];
                dst[h[base + (int) ((e >>> kShift) & 0xFFL)]++] = e;
            }
            long[] tmp = src; src = dst; dst = tmp;
        }
        return src;
    }

    private static long[] finishRadix11Pairs(SortScratch s, long state, int n, long[] src) {
        int orderState = decodeOrderState(state);
        if (orderState != ORDER_UNSORTED) {
            return null;
        }
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_RADIX_SORTS.incrementAndGet();
        }
        int diff = (int) state;
        int[] h = buildHist11(s, src, n, diff);
        long[] dst = s.acquirePairB(n);
        if ((diff & 0x7FF) != 0) {
            prefixSum(h, 0, 2048);
            for (int i = 0; i < n; i++) {
                long e = src[i];
                dst[h[(int) ((e >>> 32) & 0x7FFL)]++] = e;
            }
            long[] tmp = src; src = dst; dst = tmp;
        }
        if (((diff >>> 11) & 0x7FF) != 0) {
            prefixSum(h, 2048, 2048);
            for (int i = 0; i < n; i++) {
                long e = src[i];
                dst[h[2048 + (int) ((e >>> 43) & 0x7FFL)]++] = e;
            }
            long[] tmp = src; src = dst; dst = tmp;
        }
        if ((diff >>> 22) != 0) {
            prefixSum(h, 4096, 1024);
            for (int i = 0; i < n; i++) {
                long e = src[i];
                dst[h[4096 + (int) ((e >>> 54) & 0x3FFL)]++] = e;
            }
            long[] tmp = src; src = dst; dst = tmp;
        }
        return src;
    }

    private static void prefixSum(int[] h, int base, int count) {
        int sum = 0;
        int end = base + count;
        for (int b = base; b < end; b++) {
            int c = h[b];
            h[b] = sum;
            sum += c;
        }
    }

    // -------------------------------------------------------------------------
    // 10. Packed direct MemoryUtil index writers (6 indices per quad)
    // -------------------------------------------------------------------------

    private static void scatterFinalPassDirect(
        long[] src,
        int n,
        int[] h,
        int base,
        int kShift,
        long mask,
        long addr,
        boolean isInt
    ) {
        if (IS_LITTLE_ENDIAN) {
            if (isInt) {
                for (int i = 0; i < n; i++) {
                    long e = src[i];
                    int outPos = h[base + (int) ((e >>> kShift) & mask)]++;
                    long p = addr + (long) outPos * 24L;
                    long v = ((long) (((int) e) << 2)) & 0xFFFFFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, v | ((v | 1L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 8L, (v | 2L) | ((v | 2L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 16L, (v | 3L) | (v << 32));
                }
            } else {
                for (int i = 0; i < n; i++) {
                    long e = src[i];
                    int outPos = h[base + (int) ((e >>> kShift) & mask)]++;
                    long p = addr + (long) outPos * 12L;
                    long b = (((int) e) << 2) & 0xFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                    MemoryUtil.memPutIntUnaligned(p + 8L, (int) (b | 3L | (b << 16)));
                }
            }
        } else {
            long stride = isInt ? 24L : 12L;
            for (int i = 0; i < n; i++) {
                long e = src[i];
                int outPos = h[base + (int) ((e >>> kShift) & mask)]++;
                emitOneQuadDirect(addr + (long) outPos * stride, (int) e, isInt);
            }
        }
    }

    private static void emitOneQuadDirect(long p, int q, boolean isInt) {
        if (IS_LITTLE_ENDIAN) {
            if (isInt) {
                long v = ((long) (q << 2)) & 0xFFFFFFFFL;
                MemoryUtil.memPutLongUnaligned(p, v | ((v | 1L) << 32));
                MemoryUtil.memPutLongUnaligned(p + 8L, (v | 2L) | ((v | 2L) << 32));
                MemoryUtil.memPutLongUnaligned(p + 16L, (v | 3L) | (v << 32));
            } else {
                long b = (q << 2) & 0xFFFFL;
                MemoryUtil.memPutLongUnaligned(p, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                MemoryUtil.memPutIntUnaligned(p + 8L, (int) (b | 3L | (b << 16)));
            }
        } else {
            int v = q << 2;
            if (isInt) {
                MemoryUtil.memPutIntUnaligned(p, v);
                MemoryUtil.memPutIntUnaligned(p + 4L, v + 1);
                MemoryUtil.memPutIntUnaligned(p + 8L, v + 2);
                MemoryUtil.memPutIntUnaligned(p + 12L, v + 2);
                MemoryUtil.memPutIntUnaligned(p + 16L, v + 3);
                MemoryUtil.memPutIntUnaligned(p + 20L, v);
            } else {
                MemoryUtil.memPutShortUnaligned(p, (short) v);
                MemoryUtil.memPutShortUnaligned(p + 2L, (short) (v + 1));
                MemoryUtil.memPutShortUnaligned(p + 4L, (short) (v + 2));
                MemoryUtil.memPutShortUnaligned(p + 6L, (short) (v + 2));
                MemoryUtil.memPutShortUnaligned(p + 8L, (short) (v + 3));
                MemoryUtil.memPutShortUnaligned(p + 10L, (short) v);
            }
        }
    }

    private static void emitTwoQuadsDirect(long p, boolean firstBeforeSecond, boolean isInt) {
        int q0 = firstBeforeSecond ? 0 : 1;
        int q1 = firstBeforeSecond ? 1 : 0;
        long stride = isInt ? 24L : 12L;
        emitOneQuadDirect(p, q0, isInt);
        emitOneQuadDirect(p + stride, q1, isInt);
    }

    private static void emitIdentityDirect(int n, long addr, boolean isInt) {
        long p = addr;
        if (IS_LITTLE_ENDIAN) {
            if (isInt) {
                for (int i = 0; i < n; i++, p += 24L) {
                    long v = ((long) (i << 2)) & 0xFFFFFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, v | ((v | 1L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 8L, (v | 2L) | ((v | 2L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 16L, (v | 3L) | (v << 32));
                }
            } else {
                for (int i = 0; i < n; i++, p += 12L) {
                    long b = (i << 2) & 0xFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                    MemoryUtil.memPutIntUnaligned(p + 8L, (int) (b | 3L | (b << 16)));
                }
            }
        } else {
            long stride = isInt ? 24L : 12L;
            for (int i = 0; i < n; i++, p += stride) {
                emitOneQuadDirect(p, i, isInt);
            }
        }
    }

    private static void emitReverseIdentityDirect(int n, long addr, boolean isInt) {
        long p = addr;
        if (IS_LITTLE_ENDIAN) {
            if (isInt) {
                for (int i = n - 1; i >= 0; i--, p += 24L) {
                    long v = ((long) (i << 2)) & 0xFFFFFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, v | ((v | 1L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 8L, (v | 2L) | ((v | 2L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 16L, (v | 3L) | (v << 32));
                }
            } else {
                for (int i = n - 1; i >= 0; i--, p += 12L) {
                    long b = (i << 2) & 0xFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                    MemoryUtil.memPutIntUnaligned(p + 8L, (int) (b | 3L | (b << 16)));
                }
            }
        } else {
            long stride = isInt ? 24L : 12L;
            for (int i = n - 1; i >= 0; i--, p += stride) {
                emitOneQuadDirect(p, i, isInt);
            }
        }
    }

    private static void emitPairsDirect(long[] pairs, int n, long addr, boolean isInt) {
        long p = addr;
        if (IS_LITTLE_ENDIAN) {
            if (isInt) {
                for (int i = 0; i < n; i++, p += 24L) {
                    long v = ((long) (((int) pairs[i]) << 2)) & 0xFFFFFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, v | ((v | 1L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 8L, (v | 2L) | ((v | 2L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 16L, (v | 3L) | (v << 32));
                }
            } else {
                for (int i = 0; i < n; i++, p += 12L) {
                    long b = (((int) pairs[i]) << 2) & 0xFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                    MemoryUtil.memPutIntUnaligned(p + 8L, (int) (b | 3L | (b << 16)));
                }
            }
        } else {
            long stride = isInt ? 24L : 12L;
            for (int i = 0; i < n; i++, p += stride) {
                emitOneQuadDirect(p, (int) pairs[i], isInt);
            }
        }
    }

    static void writeIndicesDirect(int[] order, int n, long addr, boolean isInt) {
        long p = addr;
        if (IS_LITTLE_ENDIAN) {
            if (isInt) {
                for (int i = 0; i < n; i++, p += 24L) {
                    long v = ((long) (order[i] << 2)) & 0xFFFFFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, v | ((v | 1L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 8L, (v | 2L) | ((v | 2L) << 32));
                    MemoryUtil.memPutLongUnaligned(p + 16L, (v | 3L) | (v << 32));
                }
            } else {
                for (int i = 0; i < n; i++, p += 12L) {
                    long b = (order[i] << 2) & 0xFFFFL;
                    MemoryUtil.memPutLongUnaligned(p, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                    MemoryUtil.memPutIntUnaligned(p + 8L, (int) (b | 3L | (b << 16)));
                }
            }
        } else {
            long stride = isInt ? 24L : 12L;
            for (int i = 0; i < n; i++, p += stride) {
                emitOneQuadDirect(p, order[i], isInt);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 11. ByteBuffer index writers (little-endian packed + big-endian fallback)
    // -------------------------------------------------------------------------

    private static void emitOneQuadByteBuffer(ByteBuffer buf, int pos, int q, boolean isInt) {
        if (buf.order() == ByteOrder.LITTLE_ENDIAN) {
            if (isInt) {
                long v = ((long) (q << 2)) & 0xFFFFFFFFL;
                buf.putLong(pos, v | ((v | 1L) << 32));
                buf.putLong(pos + 8, (v | 2L) | ((v | 2L) << 32));
                buf.putLong(pos + 16, (v | 3L) | (v << 32));
            } else {
                long b = (q << 2) & 0xFFFFL;
                buf.putLong(pos, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                buf.putInt(pos + 8, (int) (b | 3L | (b << 16)));
            }
        } else {
            int v = q << 2;
            if (isInt) {
                buf.putInt(pos, v);
                buf.putInt(pos + 4, v + 1);
                buf.putInt(pos + 8, v + 2);
                buf.putInt(pos + 12, v + 2);
                buf.putInt(pos + 16, v + 3);
                buf.putInt(pos + 20, v);
            } else {
                buf.putShort(pos, (short) v);
                buf.putShort(pos + 2, (short) (v + 1));
                buf.putShort(pos + 4, (short) (v + 2));
                buf.putShort(pos + 6, (short) (v + 2));
                buf.putShort(pos + 8, (short) (v + 3));
                buf.putShort(pos + 10, (short) v);
            }
        }
    }

    private static void emitTwoQuadsByteBuffer(ByteBuffer buf, int pos, boolean firstBeforeSecond, boolean isInt) {
        int q0 = firstBeforeSecond ? 0 : 1;
        int q1 = firstBeforeSecond ? 1 : 0;
        int stride = isInt ? 24 : 12;
        emitOneQuadByteBuffer(buf, pos, q0, isInt);
        emitOneQuadByteBuffer(buf, pos + stride, q1, isInt);
    }

    private static void emitIdentityByteBuffer(int n, ByteBuffer buf, int startPos, boolean isInt) {
        int pos = startPos;
        if (buf.order() == ByteOrder.LITTLE_ENDIAN) {
            if (isInt) {
                for (int i = 0; i < n; i++, pos += 24) {
                    long v = ((long) (i << 2)) & 0xFFFFFFFFL;
                    buf.putLong(pos, v | ((v | 1L) << 32));
                    buf.putLong(pos + 8, (v | 2L) | ((v | 2L) << 32));
                    buf.putLong(pos + 16, (v | 3L) | (v << 32));
                }
            } else {
                for (int i = 0; i < n; i++, pos += 12) {
                    long b = (i << 2) & 0xFFFFL;
                    buf.putLong(pos, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                    buf.putInt(pos + 8, (int) (b | 3L | (b << 16)));
                }
            }
        } else {
            int stride = isInt ? 24 : 12;
            for (int i = 0; i < n; i++, pos += stride) {
                emitOneQuadByteBuffer(buf, pos, i, isInt);
            }
        }
    }

    private static void emitReverseIdentityByteBuffer(int n, ByteBuffer buf, int startPos, boolean isInt) {
        int pos = startPos;
        if (buf.order() == ByteOrder.LITTLE_ENDIAN) {
            if (isInt) {
                for (int i = n - 1; i >= 0; i--, pos += 24) {
                    long v = ((long) (i << 2)) & 0xFFFFFFFFL;
                    buf.putLong(pos, v | ((v | 1L) << 32));
                    buf.putLong(pos + 8, (v | 2L) | ((v | 2L) << 32));
                    buf.putLong(pos + 16, (v | 3L) | (v << 32));
                }
            } else {
                for (int i = n - 1; i >= 0; i--, pos += 12) {
                    long b = (i << 2) & 0xFFFFL;
                    buf.putLong(pos, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                    buf.putInt(pos + 8, (int) (b | 3L | (b << 16)));
                }
            }
        } else {
            int stride = isInt ? 24 : 12;
            for (int i = n - 1; i >= 0; i--, pos += stride) {
                emitOneQuadByteBuffer(buf, pos, i, isInt);
            }
        }
    }

    private static void emitPairsByteBuffer(long[] pairs, int n, ByteBuffer buf, int startPos, boolean isInt) {
        int pos = startPos;
        if (buf.order() == ByteOrder.LITTLE_ENDIAN) {
            if (isInt) {
                for (int i = 0; i < n; i++, pos += 24) {
                    long v = ((long) (((int) pairs[i]) << 2)) & 0xFFFFFFFFL;
                    buf.putLong(pos, v | ((v | 1L) << 32));
                    buf.putLong(pos + 8, (v | 2L) | ((v | 2L) << 32));
                    buf.putLong(pos + 16, (v | 3L) | (v << 32));
                }
            } else {
                for (int i = 0; i < n; i++, pos += 12) {
                    long b = (((int) pairs[i]) << 2) & 0xFFFFL;
                    buf.putLong(pos, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                    buf.putInt(pos + 8, (int) (b | 3L | (b << 16)));
                }
            }
        } else {
            int stride = isInt ? 24 : 12;
            for (int i = 0; i < n; i++, pos += stride) {
                emitOneQuadByteBuffer(buf, pos, (int) pairs[i], isInt);
            }
        }
    }

    private static void writeIndicesByteBuffer(int[] order, int n, ByteBuffer buf, int startPos, boolean isInt) {
        int pos = startPos;
        if (buf.order() == ByteOrder.LITTLE_ENDIAN) {
            if (isInt) {
                for (int i = 0; i < n; i++, pos += 24) {
                    long v = ((long) (order[i] << 2)) & 0xFFFFFFFFL;
                    buf.putLong(pos, v | ((v | 1L) << 32));
                    buf.putLong(pos + 8, (v | 2L) | ((v | 2L) << 32));
                    buf.putLong(pos + 16, (v | 3L) | (v << 32));
                }
            } else {
                for (int i = 0; i < n; i++, pos += 12) {
                    long b = (order[i] << 2) & 0xFFFFL;
                    buf.putLong(pos, (b * 0x0001_0001_0001_0001L) | 0x0002_0002_0001_0000L);
                    buf.putInt(pos + 8, (int) (b | 3L | (b << 16)));
                }
            }
        } else {
            int stride = isInt ? 24 : 12;
            for (int i = 0; i < n; i++, pos += stride) {
                emitOneQuadByteBuffer(buf, pos, order[i], isInt);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 12. Helpers, specialized VertexSorting implementations, and Scratch pool
    // -------------------------------------------------------------------------

    private static float[] tryGetContents(CompactVectorArray centroids) {
        if (centroids.getClass() == CompactVectorArray.class
            && centroids instanceof Mc264TerrainHooks.CompactVectorAccess acc) {
            return acc.marrow$contents();
        }
        return null;
    }

    private static float[] tryGetWritableContents(CompactVectorArray out, int outOffset, int count) {
        if (out.getClass() == CompactVectorArray.class
            && out instanceof Mc264TerrainHooks.CompactVectorAccess acc
            && outOffset >= 0) {
            float[] dst = acc.marrow$contents();
            if (dst != null && ((long) outOffset + count) * 3L <= dst.length) {
                return dst;
            }
        }
        return null;
    }

    private static void recordAlreadySorted() {
        if (RenderpearlTerrainAccel.STATS_ENABLED) {
            STAT_ALREADY_SORTED.incrementAndGet();
        }
    }

    private static int[] fillIdentityArray(int[] out, int n) {
        for (int i = 0; i < n; i++) {
            out[i] = i;
        }
        return out;
    }

    private static int[] fillReverseArray(int[] out, int n) {
        for (int i = 0, j = n - 1; i < n; i++, j--) {
            out[i] = j;
        }
        return out;
    }

    private static int[] extractIndices(long[] pairs, int[] out, int n) {
        for (int i = 0; i < n; i++) {
            out[i] = (int) pairs[i];
        }
        return out;
    }

    /** Lightweight {@link VertexSorting} holding immutable primitive coordinates. */
    static final class FixedDistanceSorting implements VertexSorting {
        final float x;
        final float y;
        final float z;

        FixedDistanceSorting(float x, float y, float z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public int[] sort(CompactVectorArray centroids) {
            return sortByDistanceToArray(centroids, x, y, z);
        }
    }

    /** Lightweight {@link VertexSorting} preserving live {@link Vector3f} reference semantics. */
    static final class RefDistanceSorting implements VertexSorting {
        final Vector3f origin;

        RefDistanceSorting(Vector3f origin) {
            this.origin = origin;
        }

        @Override
        public int[] sort(CompactVectorArray centroids) {
            return sortByDistanceToArray(centroids, origin.x, origin.y, origin.z);
        }
    }

    /** Lightweight {@link VertexSorting} wrapping a custom {@link DistanceFunction}. */
    static final class FunctionSorting implements VertexSorting {
        final DistanceFunction fn;

        FunctionSorting(DistanceFunction fn) {
            this.fn = fn;
        }

        @Override
        public int[] sort(CompactVectorArray centroids) {
            return sortByFunctionToArray(centroids, fn);
        }
    }

    private static SortScratch borrowScratch() {
        SortScratch s = TL_SCRATCH.get();
        if (!s.inUse) {
            s.inUse = true;
            return s;
        }
        SortScratch nested = new SortScratch();
        nested.inUse = true;
        return nested;
    }

    /** Bounded per-thread reusable scratch workspace. */
    private static final class SortScratch {
        boolean inUse;
        final Vector3f vec = new Vector3f();
        long[] pairA = new long[256];
        long[] pairB;
        int[] hist8;
        int[] hist11;

        long[] acquirePairA(int n) {
            if (n > MAX_POOLED_QUADS) {
                return new long[n];
            }
            if (pairA.length < n) {
                pairA = new long[Math.min(MAX_POOLED_QUADS, nextPow2(n))];
            }
            return pairA;
        }

        long[] acquirePairB(int n) {
            if (n > MAX_POOLED_QUADS) {
                return new long[n];
            }
            if (pairB == null || pairB.length < n) {
                pairB = new long[Math.min(MAX_POOLED_QUADS, nextPow2(n))];
            }
            return pairB;
        }

        int[] acquireHist8() {
            if (hist8 == null) {
                hist8 = new int[256 * 4];
            }
            return hist8;
        }

        int[] acquireHist11() {
            if (hist11 == null) {
                hist11 = new int[2048 + 2048 + 1024];
            }
            return hist11;
        }

        private static int nextPow2(int n) {
            int p = Integer.highestOneBit(n - 1) << 1;
            return p > 0 ? p : MAX_POOLED_QUADS;
        }
    }
}
