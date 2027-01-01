package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Pure-{@code java.base} little-endian codec for {@code CMD_MRHI_RESOURCE} sub-ops {@code 26..28}
 * and {@code 38}: {@code Gpu.world_item_draw}, {@code Gpu.world_text_draw}, {@code Ui.entity}, and
 * {@code Gpu.player_arm_draw}.
 *
 * <p>Matches {@code packages/sdk/world_render.blood} and
 * {@code packages/runtime/world_render_bridge.blood} byte-for-byte without changing
 * {@link HostAbi#ABI_SCHEMA_HASH}.
 */
public final class WorldRenderCodec {
    /** {@code CMD_MRHI_RESOURCE} sub-op: batch of {@code WorldItemInstance} records ({@code 16 + n * 72} B). */
    public static final int MRHI_RES_WORLD_ITEMS = 26;
    /** {@code CMD_MRHI_RESOURCE} sub-op: batch of {@code WorldTextCmd} records + UTF-8 pool ({@code 16 + n * 64 + pool [+ n * 4]} B). */
    public static final int MRHI_RES_WORLD_TEXT = 27;
    /** {@code CMD_MRHI_RESOURCE} sub-op: single {@code Ui.entity} 3D preview ({@code 72} B). */
    public static final int MRHI_RES_UI_ENTITY = 28;
    /** {@code CMD_MRHI_RESOURCE} sub-op: single {@code Gpu.player_arm_draw} command ({@code 48} B). */
    public static final int MRHI_RES_PLAYER_ARM = 38;

    public static final int HEADER_BYTES = 16;
    public static final int WORLD_ITEM_BYTES = 72;
    public static final int WORLD_TEXT_BYTES = 64;
    public static final int WORLD_TEXT_OUTLINE_BYTES = 4;
    public static final int UI_ENTITY_BYTES = 72;
    public static final int PLAYER_ARM_BYTES = 48;

    /** {@link #MRHI_RES_PLAYER_ARM} flags bit 0: draw the player's main-hand arm ({@code 0} = off-hand). */
    public static final int PLAYER_ARM_FLAG_MAIN_HAND = 1;
    /** {@link #MRHI_RES_PLAYER_ARM} flags bit 1: apply the hand pass's hurt tilt, view bob, and turn sway before the mod's pose. */
    public static final int PLAYER_ARM_FLAG_FOLLOW_HAND = 1 << 1;
    public static final int PLAYER_ARM_FLAG_VALID_MASK = PLAYER_ARM_FLAG_MAIN_HAND | PLAYER_ARM_FLAG_FOLLOW_HAND;

    /** {@link #MRHI_RES_UI_ENTITY} flags bit 0 ({@code hdr[4..8]}): keep live entity {@code yRot}/{@code xRot}. */
    public static final int ENTITY_UI_KEEP_LOOK = 1 << 0;
    /** {@link #MRHI_RES_UI_ENTITY} flags bit 1 ({@code hdr[4..8]}): render before vanilla {@code GuiRenderer.render()}. */
    public static final int ENTITY_UI_HUD_LAYER = 1 << 1;
    /** {@link #MRHI_RES_UI_ENTITY} flags bit 2 ({@code hdr[4..8]}): {@code entityBits} is a {@code u32} interned preview handle owned by the mod slot at {@code [68..72]}. */
    public static final int ENTITY_UI_PREVIEW = 1 << 2;
    /** Bitmask of all valid {@link #MRHI_RES_UI_ENTITY} flag bits ({@code 0x07}). */
    public static final int ENTITY_UI_FLAGS_MASK = ENTITY_UI_KEEP_LOOK | ENTITY_UI_HUD_LAYER | ENTITY_UI_PREVIEW;

    /** {@link #MRHI_RES_WORLD_TEXT} header flag ({@code hdr[12..16]} bit 0): trailing {@code count * 4} B of {@code 0xRRGGBBAA} outline colors. */
    public static final int TEXT_HDR_FLAG_OUTLINES = 1;
    public static final int TEXT_HDR_FLAG_VALID_MASK = TEXT_HDR_FLAG_OUTLINES;

    public static final int MAX_WORLD_ITEMS_PER_FRAME = 4096;
    public static final int MAX_HAND_ITEMS_PER_FRAME = 64;
    public static final int MAX_WORLD_TEXTS_PER_FRAME = 4096;
    public static final int MAX_WORLD_TEXT_LEN = 512;
    public static final int MAX_WORLD_TEXT_POOL_BYTES = 262_144;
    public static final int MAX_UI_ENTITIES_PER_FRAME = 32;
    public static final int MAX_PLAYER_ARMS_PER_FRAME = 16;
    public static final float MAX_SCALE = 64.0f;
    public static final float MAX_UI_ENTITY_SCALE = 1024.0f;

    public static final int ITEM_DISPLAY_MAX = 9; // ON_SHELF
    public static final int SPACE_WORLD = 0;
    public static final int SPACE_FIRST_PERSON_MAIN_HAND = 1;
    public static final int SPACE_FIRST_PERSON_OFF_HAND = 2;
    public static final int SPACE_CAMERA = 3;

    public static final int ITEM_FLAG_FULLBRIGHT = 1;
    public static final int ITEM_FLAG_FLAT_LIGHT = 1 << 1;
    public static final int ITEM_FLAG_AUTO_LIGHT = 1 << 2;
    public static final int ITEM_FLAG_DEPTH_BIAS = 1 << 3;
    public static final int ITEM_FLAG_MIN_LIGHT = 1 << 4;
    public static final int ITEM_FLAG_BLOCK_STATE = 1 << 5;
    public static final int ITEM_FLAG_BLOCK_CORNER_ORIGIN = 1 << 6;
    public static final int ITEM_FLAG_ENTITY_PHASE = 1 << 7;
    /** Apply Minecraft's full white flash overlay ({@code OverlayTexture.u(1.0f)}). */
    public static final int ITEM_FLAG_OVERLAY_WHITE = 1 << 8;
    /** Apply Minecraft's red hurt overlay ({@code OverlayTexture.v(true)}). */
    public static final int ITEM_FLAG_OVERLAY_HURT = 1 << 9;
    public static final int ITEM_FLAG_VALID_MASK =
        ITEM_FLAG_FULLBRIGHT | ITEM_FLAG_FLAT_LIGHT | ITEM_FLAG_AUTO_LIGHT
            | ITEM_FLAG_DEPTH_BIAS | ITEM_FLAG_MIN_LIGHT
            | ITEM_FLAG_BLOCK_STATE | ITEM_FLAG_BLOCK_CORNER_ORIGIN | ITEM_FLAG_ENTITY_PHASE
            | ITEM_FLAG_OVERLAY_WHITE | ITEM_FLAG_OVERLAY_HURT;
    private static final int ITEM_FLAGS_EXCLUSIVE = ITEM_FLAG_ENTITY_PHASE | ITEM_FLAG_FLAT_LIGHT;

    public static final int TEXT_ALIGN_MASK = 3;
    public static final int TEXT_ALIGN_LEFT = 0;
    public static final int TEXT_ALIGN_CENTER = 1;
    public static final int TEXT_ALIGN_RIGHT = 2;
    public static final int TEXT_FLAG_SHADOW = 1 << 2;
    public static final int TEXT_FLAG_FULLBRIGHT = 1 << 3;
    public static final int TEXT_FLAG_POLYGON_OFFSET = 1 << 4;
    public static final int TEXT_FLAG_SEE_THROUGH = 1 << 5;
    public static final int TEXT_FLAG_BILLBOARD = 1 << 6;
    public static final int TEXT_FLAG_VCENTER = 1 << 7;
    public static final int TEXT_FLAG_AUTO_LIGHT = 1 << 8;
    public static final int TEXT_FLAG_MIN_LIGHT = 1 << 9;
    public static final int TEXT_FLAG_CAMERA_SPACE = 1 << 10;
    public static final int TEXT_FLAG_VALID_MASK =
        TEXT_ALIGN_MASK | TEXT_FLAG_SHADOW | TEXT_FLAG_FULLBRIGHT | TEXT_FLAG_POLYGON_OFFSET
            | TEXT_FLAG_SEE_THROUGH | TEXT_FLAG_BILLBOARD | TEXT_FLAG_VCENTER
            | TEXT_FLAG_AUTO_LIGHT | TEXT_FLAG_MIN_LIGHT | TEXT_FLAG_CAMERA_SPACE;

    /**
     * Bounded per-thread scratch and per-batch UTF-8 slice cache for {@link #decodeWorldTexts}.
     * {@link #reset()} clears every {@link String} reference at the end of each batch so no decoded
     * label or packet data is retained across frames.
     */
    private static final class TextDecodeScratch {
        private static final int CACHE_SIZE = 64;
        private static final int CACHE_MASK = CACHE_SIZE - 1;

        byte[] cur = new byte[MAX_WORLD_TEXT_LEN];
        byte[] last = new byte[MAX_WORLD_TEXT_LEN];
        int lastOff = -1;
        int lastLen = -1;
        String lastStr;

        final int[] offs = new int[CACHE_SIZE];
        final int[] lens = new int[CACHE_SIZE];
        final int[] hashes = new int[CACHE_SIZE];
        final String[] strs = new String[CACHE_SIZE];
        final int[] touched = new int[CACHE_SIZE];
        int touchedCount;

        String decode(
            ByteBuffer bb, int poolBase, byte[] heapArr, int heapPoolBase,
            int textOff, int textLen, boolean dedup
        ) {
            if (!dedup) {
                if (heapArr != null) {
                    return new String(heapArr, heapPoolBase + textOff, textLen, StandardCharsets.UTF_8);
                }
                bb.get(poolBase + textOff, cur, 0, textLen);
                return new String(cur, 0, textLen, StandardCharsets.UTF_8);
            }
            if (lastStr != null && textOff == lastOff && textLen == lastLen) {
                return lastStr;
            }
            byte[] srcBytes;
            int srcOff;
            if (heapArr != null) {
                srcBytes = heapArr;
                srcOff = heapPoolBase + textOff;
                if (lastStr != null && textLen == lastLen
                    && Arrays.equals(
                        heapArr, srcOff, srcOff + textLen,
                        heapArr, heapPoolBase + lastOff, heapPoolBase + lastOff + textLen)) {
                    return lastStr;
                }
            } else {
                bb.get(poolBase + textOff, cur, 0, textLen);
                srcBytes = cur;
                srcOff = 0;
                if (lastStr != null && textLen == lastLen
                    && Arrays.equals(cur, 0, textLen, last, 0, textLen)) {
                    return lastStr;
                }
            }
            int h = hashSlice(srcBytes, srcOff, textLen);
            int slot = h & CACHE_MASK;
            String cached = strs[slot];
            if (cached != null && lens[slot] == textLen && hashes[slot] == h
                && (offs[slot] == textOff
                    || sliceEquals(bb, poolBase + offs[slot], heapArr, heapPoolBase + offs[slot],
                        srcBytes, srcOff, textLen))) {
                rememberLast(cached, textOff, textLen, heapArr == null);
                return cached;
            }
            String s = new String(srcBytes, srcOff, textLen, StandardCharsets.UTF_8);
            if (cached == null) {
                touched[touchedCount++] = slot;
            }
            offs[slot] = textOff;
            lens[slot] = textLen;
            hashes[slot] = h;
            strs[slot] = s;
            rememberLast(s, textOff, textLen, heapArr == null);
            return s;
        }

        private void rememberLast(String s, int textOff, int textLen, boolean swapScratch) {
            lastStr = s;
            lastOff = textOff;
            lastLen = textLen;
            if (swapScratch) {
                byte[] tmp = last;
                last = cur;
                cur = tmp;
            }
        }

        void reset() {
            lastStr = null;
            lastOff = -1;
            lastLen = -1;
            for (int i = 0; i < touchedCount; i++) {
                strs[touched[i]] = null;
            }
            touchedCount = 0;
        }

        private static int hashSlice(byte[] b, int off, int len) {
            int h = 0x811C9DC5;
            if (len <= 16) {
                for (int i = 0; i < len; i++) {
                    h = (h ^ (b[off + i] & 0xFF)) * 0x01000193;
                }
            } else {
                // O(1) fingerprint for bucket selection; sliceEquals always verifies all bytes.
                int head = (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                    | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
                int m = off + (len >>> 1) - 2;
                int mid = (b[m] & 0xFF) | ((b[m + 1] & 0xFF) << 8)
                    | ((b[m + 2] & 0xFF) << 16) | ((b[m + 3] & 0xFF) << 24);
                int t = off + len - 4;
                int tail = (b[t] & 0xFF) | ((b[t + 1] & 0xFF) << 8)
                    | ((b[t + 2] & 0xFF) << 16) | ((b[t + 3] & 0xFF) << 24);
                h = (h ^ len) * 0x01000193;
                h = (h ^ head) * 0x01000193;
                h = (h ^ mid) * 0x01000193;
                h = (h ^ tail) * 0x01000193;
            }
            return h ^ (h >>> 16);
        }

        private static boolean sliceEquals(
            ByteBuffer bb, int bbOff, byte[] heapArr, int heapOff,
            byte[] srcBytes, int srcOff, int len
        ) {
            if (heapArr != null) {
                return Arrays.equals(heapArr, heapOff, heapOff + len, srcBytes, srcOff, srcOff + len);
            }
            for (int i = 0; i < len; i++) {
                if (bb.get(bbOff + i) != srcBytes[srcOff + i]) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final ThreadLocal<TextDecodeScratch> TEXT_SCRATCH =
        ThreadLocal.withInitial(TextDecodeScratch::new);

    private WorldRenderCodec() {}

    /** Decoded {@code WorldItemInstance}. */
    public record WorldItem(
        long itemHash, int metaId, int displayCtx, int space, int blockLight, int skyLight,
        double x, double y, double z,
        float qx, float qy, float qz, float qw,
        float sx, float sy, float sz,
        int flags
    ) {}

    /**
     * Reusable, bounded, single-thread (render-thread-owned) structure-of-arrays buffer for decoded
     * {@code WorldItemInstance} records. Avoids allocating one {@link WorldItem} record per drawn
     * item each frame; call {@link #toRecord(int)} when an immutable value must escape.
     */
    public static final class WorldItemBuffer {
        private static final long[] EMPTY_LONGS = new long[0];
        private static final int[] EMPTY_INTS = new int[0];
        private static final double[] EMPTY_DOUBLES = new double[0];
        private static final float[] EMPTY_FLOATS = new float[0];

        private final int maxCapacity;
        private int size;
        private long[] itemHash = EMPTY_LONGS;
        private int[] metaId = EMPTY_INTS;
        private int[] packed = EMPTY_INTS;
        private int[] flags = EMPTY_INTS;
        private double[] x = EMPTY_DOUBLES;
        private double[] y = EMPTY_DOUBLES;
        private double[] z = EMPTY_DOUBLES;
        private float[] qx = EMPTY_FLOATS;
        private float[] qy = EMPTY_FLOATS;
        private float[] qz = EMPTY_FLOATS;
        private float[] qw = EMPTY_FLOATS;
        private float[] sx = EMPTY_FLOATS;
        private float[] sy = EMPTY_FLOATS;
        private float[] sz = EMPTY_FLOATS;

        /** Creates an empty buffer that grows lazily up to {@code maxCapacity} items. */
        public WorldItemBuffer(int maxCapacity) {
            if (maxCapacity < 0) {
                throw new IllegalArgumentException("maxCapacity < 0: " + maxCapacity);
            }
            this.maxCapacity = maxCapacity;
        }

        /** Returns the number of stored items. */
        public int size() { return size; }

        /** Returns {@code true} when no items are stored. */
        public boolean isEmpty() { return size == 0; }

        /** Resets the logical size to zero while keeping backing arrays for reuse. */
        public void clear() { size = 0; }

        /** Shrinks the logical size to {@code newSize} ({@code 0 <= newSize <= size()}). */
        public void truncate(int newSize) {
            if (newSize < 0 || newSize > size) {
                throw new IndexOutOfBoundsException("newSize=" + newSize + " size=" + size);
            }
            size = newSize;
        }

        /** Copies all fields of slot {@code src} into slot {@code dst} for in-place compaction. */
        public void copySlot(int src, int dst) {
            Objects.checkIndex(src, size);
            Objects.checkIndex(dst, size);
            if (src == dst) return;
            itemHash[dst] = itemHash[src];
            metaId[dst] = metaId[src];
            packed[dst] = packed[src];
            flags[dst] = flags[src];
            x[dst] = x[src];
            y[dst] = y[src];
            z[dst] = z[src];
            qx[dst] = qx[src];
            qy[dst] = qy[src];
            qz[dst] = qz[src];
            qw[dst] = qw[src];
            sx[dst] = sx[src];
            sy[dst] = sy[src];
            sz[dst] = sz[src];
        }

        boolean add(
            long itemHash, int metaId, int displayCtx, int space, int blockLight, int skyLight,
            double x, double y, double z,
            float qx, float qy, float qz, float qw,
            float sx, float sy, float sz,
            int flags
        ) {
            int i = size;
            if (i >= maxCapacity) return false;
            if (i == this.itemHash.length) {
                int next = Math.min(maxCapacity, i == 0 ? 16 : i << 1);
                this.itemHash = Arrays.copyOf(this.itemHash, next);
                this.metaId = Arrays.copyOf(this.metaId, next);
                this.packed = Arrays.copyOf(this.packed, next);
                this.flags = Arrays.copyOf(this.flags, next);
                this.x = Arrays.copyOf(this.x, next);
                this.y = Arrays.copyOf(this.y, next);
                this.z = Arrays.copyOf(this.z, next);
                this.qx = Arrays.copyOf(this.qx, next);
                this.qy = Arrays.copyOf(this.qy, next);
                this.qz = Arrays.copyOf(this.qz, next);
                this.qw = Arrays.copyOf(this.qw, next);
                this.sx = Arrays.copyOf(this.sx, next);
                this.sy = Arrays.copyOf(this.sy, next);
                this.sz = Arrays.copyOf(this.sz, next);
            }
            this.itemHash[i] = itemHash;
            this.metaId[i] = metaId;
            this.packed[i] = (displayCtx & 0xFF)
                | ((space & 0xFF) << 8)
                | ((blockLight & 0xF) << 16)
                | ((skyLight & 0xF) << 20);
            this.flags[i] = flags;
            this.x[i] = x;
            this.y[i] = y;
            this.z[i] = z;
            this.qx[i] = qx;
            this.qy[i] = qy;
            this.qz[i] = qz;
            this.qw[i] = qw;
            this.sx[i] = sx;
            this.sy[i] = sy;
            this.sz[i] = sz;
            size = i + 1;
            return true;
        }

        public long itemHash(int i) { return itemHash[Objects.checkIndex(i, size)]; }
        public int metaId(int i) { return metaId[Objects.checkIndex(i, size)]; }
        public int displayCtx(int i) { return packed[Objects.checkIndex(i, size)] & 0xFF; }
        public int space(int i) { return (packed[Objects.checkIndex(i, size)] >>> 8) & 0xFF; }
        public int blockLight(int i) { return (packed[Objects.checkIndex(i, size)] >>> 16) & 0xF; }
        public int skyLight(int i) { return (packed[Objects.checkIndex(i, size)] >>> 20) & 0xF; }
        /** Returns the 1-based posed WRI space index ({@code 0} = Pass 0 world rendering). */
        public int spaceIndex(int i) { return (packed[Objects.checkIndex(i, size)] >>> 24) & 0xFF; }

        /** Tags slots {@code [fromIdx, toIdx)} with posed WRI {@code spaceIndex} ({@code 0..255}). */
        public void setSpaceIndexRange(int fromIdx, int toIdx, int spaceIndex) {
            int sBits = (spaceIndex & 0xFF) << 24;
            int end = Math.min(size, toIdx);
            for (int i = Math.max(0, fromIdx); i < end; i++) {
                packed[i] = (packed[i] & 0x00FF_FFFF) | sBits;
            }
        }
        public double x(int i) { return x[Objects.checkIndex(i, size)]; }
        public double y(int i) { return y[Objects.checkIndex(i, size)]; }
        public double z(int i) { return z[Objects.checkIndex(i, size)]; }
        public float qx(int i) { return qx[Objects.checkIndex(i, size)]; }
        public float qy(int i) { return qy[Objects.checkIndex(i, size)]; }
        public float qz(int i) { return qz[Objects.checkIndex(i, size)]; }
        public float qw(int i) { return qw[Objects.checkIndex(i, size)]; }
        public float sx(int i) { return sx[Objects.checkIndex(i, size)]; }
        public float sy(int i) { return sy[Objects.checkIndex(i, size)]; }
        public float sz(int i) { return sz[Objects.checkIndex(i, size)]; }
        public int flags(int i) { return flags[Objects.checkIndex(i, size)]; }

        /** Materializes an immutable {@link WorldItem} copy of slot {@code i}. */
        public WorldItem toRecord(int i) {
            Objects.checkIndex(i, size);
            int p = packed[i];
            return new WorldItem(
                itemHash[i], metaId[i], p & 0xFF, (p >>> 8) & 0xFF, (p >>> 16) & 0xF, (p >>> 20) & 0xF,
                x[i], y[i], z[i], qx[i], qy[i], qz[i], qw[i], sx[i], sy[i], sz[i], flags[i]);
        }
    }

    /** Decoded {@code WorldTextCmd} with materialized UTF-8 string and optional 8-way outline ARGB ({@code 0} = none). */
    public record WorldText(
        double x, double y, double z,
        float qx, float qy, float qz, float qw,
        float scale, int argb, int bgArgb, int outlineArgb,
        int blockLight, int skyLight, int flags,
        String text
    ) {}

    /** Decoded {@code Ui.entity} preview command. */
    public record UiEntity(
        long entityBits, long typeHash,
        float rx, float ry, float rw, float rh,
        float cx, float cy, float cw, float ch,
        float scale, float yawDeg, float pitchDeg,
        int flags, int slot
    ) {
        public UiEntity(
            long entityBits, long typeHash,
            float rx, float ry, float rw, float rh,
            float cx, float cy, float cw, float ch,
            float scale, float yawDeg, float pitchDeg
        ) {
            this(entityBits, typeHash, rx, ry, rw, rh, cx, cy, cw, ch, scale, yawDeg, pitchDeg, 0, 0);
        }

        public UiEntity(
            long entityBits, long typeHash,
            float rx, float ry, float rw, float rh,
            float cx, float cy, float cw, float ch,
            float scale, float yawDeg, float pitchDeg,
            int flags
        ) {
            this(entityBits, typeHash, rx, ry, rw, rh, cx, cy, cw, ch, scale, yawDeg, pitchDeg, flags, 0);
        }
    }

    /** Decoded {@code Gpu.player_arm_draw} command in {@link #SPACE_CAMERA}. */
    public record PlayerArm(
        boolean mainHand,
        float x, float y, float z,
        float qx, float qy, float qz, float qw,
        float sx, float sy, float sz,
        boolean followHand
    ) {}

    /** Converts canonical {@code 0xRRGGBBAA} into Minecraft {@code 0xAARRGGBB}. */
    public static int rgbaToArgb(int rgba) {
        return ((rgba & 0xFF) << 24) | (rgba >>> 8);
    }

    private static boolean quatValid(float qx, float qy, float qz, float qw) {
        if (!Float.isFinite(qx) || !Float.isFinite(qy) || !Float.isFinite(qz) || !Float.isFinite(qw)) {
            return false;
        }
        double lsq = (double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw;
        return Double.isFinite(lsq) && lsq > 1.0e-10;
    }

    private static boolean scaleValid(float s) {
        return Float.isFinite(s) && s != 0.0f && Math.abs(s) <= MAX_SCALE;
    }

    /**
     * Decodes an {@link #MRHI_RES_WORLD_ITEMS} packet into {@code worldOut}, {@code mainHandOut},
     * {@code offHandOut}, and {@code cameraOut}, honoring per-frame caps. Returns the number of
     * appended items, or {@code -1} on malformed framing.
     */
    public static int decodeWorldItems(
        ByteBuffer src,
        List<WorldItem> worldOut,
        List<WorldItem> mainHandOut,
        List<WorldItem> offHandOut,
        List<WorldItem> cameraOut
    ) {
        if (src == null) return -1;
        ByteBuffer bb = src.order() == ByteOrder.LITTLE_ENDIAN
            ? src
            : src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        int count = validateWorldItemsHeader(bb, base, bb.remaining());
        if (count < 0) return -1;

        int added = 0;
        for (int i = 0; i < count; i++) {
            int handNow = mainHandOut.size() + offHandOut.size() + cameraOut.size();
            if (worldOut.size() + handNow >= MAX_WORLD_ITEMS_PER_FRAME) break;
            int o = base + HEADER_BYTES + i * WORLD_ITEM_BYTES;
            int space = bb.get(o + 13) & 0xFF;
            if (space != SPACE_WORLD && handNow >= MAX_HAND_ITEMS_PER_FRAME) continue;
            long itemHash = bb.getLong(o);
            int metaId = bb.getInt(o + 8);
            int dctx = bb.get(o + 12) & 0xFF;
            int bl = Math.min(15, bb.get(o + 14) & 0xFF);
            int sl = Math.min(15, bb.get(o + 15) & 0xFF);
            double x = bb.getDouble(o + 16);
            double y = bb.getDouble(o + 24);
            double z = bb.getDouble(o + 32);
            float qx = bb.getFloat(o + 40);
            float qy = bb.getFloat(o + 44);
            float qz = bb.getFloat(o + 48);
            float qw = bb.getFloat(o + 52);
            float sx = bb.getFloat(o + 56);
            float sy = bb.getFloat(o + 60);
            float sz = bb.getFloat(o + 64);
            int flags = bb.getShort(o + 68) & 0xFFFF;
            if (!worldItemValid(itemHash, metaId, dctx, space, x, y, z, qx, qy, qz, qw, sx, sy, sz, flags)) {
                continue;
            }
            WorldItem item = new WorldItem(
                itemHash, metaId, dctx, space, bl, sl, x, y, z, qx, qy, qz, qw, sx, sy, sz, flags);
            if (space == SPACE_WORLD) {
                worldOut.add(item);
            } else if (space == SPACE_FIRST_PERSON_MAIN_HAND) {
                mainHandOut.add(item);
            } else if (space == SPACE_FIRST_PERSON_OFF_HAND) {
                offHandOut.add(item);
            } else {
                cameraOut.add(item);
            }
            added++;
        }
        return added;
    }

    /**
     * Zero-allocation overload of {@link #decodeWorldItems(ByteBuffer, List, List, List, List)}
     * (once the destination {@link WorldItemBuffer}s have grown to their steady-state size).
     * Returns the number of appended items, or {@code -1} on malformed framing.
     */
    public static int decodeWorldItems(
        ByteBuffer src,
        WorldItemBuffer worldOut,
        WorldItemBuffer mainHandOut,
        WorldItemBuffer offHandOut,
        WorldItemBuffer cameraOut
    ) {
        return decodeWorldItems(src, worldOut, mainHandOut, offHandOut, cameraOut, 0);
    }

    /**
     * Zero-allocation overload of {@link #decodeWorldItems(ByteBuffer, WorldItemBuffer, WorldItemBuffer, WorldItemBuffer, WorldItemBuffer)}
     * accounting for {@code reservedCount} already-queued items outside the supplied destination buffers.
     */
    public static int decodeWorldItems(
        ByteBuffer src,
        WorldItemBuffer worldOut,
        WorldItemBuffer mainHandOut,
        WorldItemBuffer offHandOut,
        WorldItemBuffer cameraOut,
        int reservedCount
    ) {
        if (src == null) return -1;
        ByteBuffer bb = src.order() == ByteOrder.LITTLE_ENDIAN
            ? src
            : src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        int count = validateWorldItemsHeader(bb, base, bb.remaining());
        if (count < 0) return -1;

        int reserved = Math.max(0, reservedCount);
        int added = 0;
        for (int i = 0; i < count; i++) {
            int handNow = (mainHandOut != null ? mainHandOut.size() : 0)
                + (offHandOut != null ? offHandOut.size() : 0)
                + (cameraOut != null ? cameraOut.size() : 0);
            if (worldOut.size() + handNow + reserved >= MAX_WORLD_ITEMS_PER_FRAME) break;
            int o = base + HEADER_BYTES + i * WORLD_ITEM_BYTES;
            int space = bb.get(o + 13) & 0xFF;
            if (space != SPACE_WORLD) {
                if (handNow >= MAX_HAND_ITEMS_PER_FRAME) continue;
                if (space == SPACE_FIRST_PERSON_MAIN_HAND && mainHandOut == null) continue;
                if (space == SPACE_FIRST_PERSON_OFF_HAND && offHandOut == null) continue;
                if (space == SPACE_CAMERA && cameraOut == null) continue;
            }
            long itemHash = bb.getLong(o);
            int metaId = bb.getInt(o + 8);
            int dctx = bb.get(o + 12) & 0xFF;
            int bl = Math.min(15, bb.get(o + 14) & 0xFF);
            int sl = Math.min(15, bb.get(o + 15) & 0xFF);
            double x = bb.getDouble(o + 16);
            double y = bb.getDouble(o + 24);
            double z = bb.getDouble(o + 32);
            float qx = bb.getFloat(o + 40);
            float qy = bb.getFloat(o + 44);
            float qz = bb.getFloat(o + 48);
            float qw = bb.getFloat(o + 52);
            float sx = bb.getFloat(o + 56);
            float sy = bb.getFloat(o + 60);
            float sz = bb.getFloat(o + 64);
            int flags = bb.getShort(o + 68) & 0xFFFF;
            if (!worldItemValid(itemHash, metaId, dctx, space, x, y, z, qx, qy, qz, qw, sx, sy, sz, flags)) {
                continue;
            }
            WorldItemBuffer dst;
            if (space == SPACE_WORLD) {
                dst = worldOut;
            } else if (space == SPACE_FIRST_PERSON_MAIN_HAND) {
                dst = mainHandOut;
            } else if (space == SPACE_FIRST_PERSON_OFF_HAND) {
                dst = offHandOut;
            } else {
                dst = cameraOut;
            }
            if (dst != null && dst.add(itemHash, metaId, dctx, space, bl, sl, x, y, z, qx, qy, qz, qw, sx, sy, sz, flags)) {
                added++;
            }
        }
        return added;
    }

    private static int validateWorldItemsHeader(ByteBuffer bb, int base, int rem) {
        if (rem < HEADER_BYTES || bb.getInt(base) != MRHI_RES_WORLD_ITEMS) return -1;
        int count = bb.getInt(base + 4);
        if (count < 0 || count > MAX_WORLD_ITEMS_PER_FRAME) return -1;
        if (rem != HEADER_BYTES + count * WORLD_ITEM_BYTES) return -1;
        return count;
    }

    private static boolean worldItemValid(
        long itemHash, int metaId, int dctx, int space,
        double x, double y, double z,
        float qx, float qy, float qz, float qw,
        float sx, float sy, float sz,
        int flags
    ) {
        boolean isBlockById = (flags & ITEM_FLAG_BLOCK_STATE) != 0 && metaId != 0;
        return (itemHash != 0L || isBlockById)
            && metaId != -1
            && dctx <= ITEM_DISPLAY_MAX
            && space <= SPACE_CAMERA
            && (flags & ~ITEM_FLAG_VALID_MASK) == 0
            && (flags & ITEM_FLAGS_EXCLUSIVE) != ITEM_FLAGS_EXCLUSIVE
            && !(space == SPACE_CAMERA && (flags & ITEM_FLAG_ENTITY_PHASE) != 0)
            && Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && quatValid(qx, qy, qz, qw)
            && scaleValid(sx) && scaleValid(sy) && scaleValid(sz);
    }

    /**
     * Decodes an {@link #MRHI_RES_WORLD_TEXT} packet into {@code out}, honoring
     * {@link #MAX_WORLD_TEXTS_PER_FRAME}. Returns the number of appended commands, or {@code -1}
     * on malformed framing.
     */
    public static int decodeWorldTexts(ByteBuffer src, List<WorldText> out) {
        return decodeWorldTexts(src, out, out);
    }

    /**
     * Decodes {@link #MRHI_RES_WORLD_TEXT}, routing {@link #TEXT_FLAG_CAMERA_SPACE} commands into
     * {@code cameraOut} and all other commands into {@code worldOut} under a shared
     * {@link #MAX_WORLD_TEXTS_PER_FRAME} cap.
     */
    public static int decodeWorldTexts(ByteBuffer src, List<WorldText> worldOut, List<WorldText> cameraOut) {
        return decodeWorldTexts(src, worldOut, cameraOut, 0);
    }

    /**
     * Decodes {@link #MRHI_RES_WORLD_TEXT}, routing {@link #TEXT_FLAG_CAMERA_SPACE} commands into
     * {@code cameraOut} and accounting for {@code reservedCount} already-queued texts under
     * {@link #MAX_WORLD_TEXTS_PER_FRAME}.
     */
    public static int decodeWorldTexts(
        ByteBuffer src, List<WorldText> worldOut, List<WorldText> cameraOut, int reservedCount
    ) {
        if (src == null) return -1;
        ByteBuffer bb = src.order() == ByteOrder.LITTLE_ENDIAN
            ? src
            : src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        int rem = bb.remaining();
        if (rem < HEADER_BYTES || bb.getInt(base) != MRHI_RES_WORLD_TEXT) return -1;
        int count = bb.getInt(base + 4);
        int poolLen = bb.getInt(base + 8);
        int hdrFlags = bb.getInt(base + 12);
        if (count < 0 || count > MAX_WORLD_TEXTS_PER_FRAME
            || poolLen < 0 || poolLen > MAX_WORLD_TEXT_POOL_BYTES
            || (hdrFlags & ~TEXT_HDR_FLAG_VALID_MASK) != 0) {
            return -1;
        }
        boolean hasOutlines = (hdrFlags & TEXT_HDR_FLAG_OUTLINES) != 0;
        long expected = (long) HEADER_BYTES + (long) count * WORLD_TEXT_BYTES + poolLen
            + (hasOutlines ? (long) count * WORLD_TEXT_OUTLINE_BYTES : 0L);
        if (rem != expected) return -1;
        int used = ((worldOut == cameraOut || cameraOut == null)
            ? worldOut.size()
            : (worldOut.size() + cameraOut.size())) + Math.max(0, reservedCount);
        if (count == 0 || used >= MAX_WORLD_TEXTS_PER_FRAME) return 0;

        int poolBase = base + HEADER_BYTES + count * WORLD_TEXT_BYTES;
        int outlinesBase = poolBase + poolLen;
        byte[] heapArr = bb.hasArray() ? bb.array() : null;
        int heapPoolBase = heapArr != null ? bb.arrayOffset() + poolBase : 0;
        boolean dedup = count > 1;
        TextDecodeScratch scratch = null;

        int added = 0;
        try {
            for (int i = 0; i < count && used < MAX_WORLD_TEXTS_PER_FRAME; i++) {
                int o = base + HEADER_BYTES + i * WORLD_TEXT_BYTES;
                double x = bb.getDouble(o);
                double y = bb.getDouble(o + 8);
                double z = bb.getDouble(o + 16);
                float qx = bb.getFloat(o + 24);
                float qy = bb.getFloat(o + 28);
                float qz = bb.getFloat(o + 32);
                float qw = bb.getFloat(o + 36);
                float scale = bb.getFloat(o + 40);
                int rgba = bb.getInt(o + 44);
                int bgRgba = bb.getInt(o + 48);
                int textOff = bb.getInt(o + 52);
                int textLen = bb.getShort(o + 56) & 0xFFFF;
                int bl = Math.min(15, bb.get(o + 58) & 0xFF);
                int sl = Math.min(15, bb.get(o + 59) & 0xFF);
                int flags = bb.getShort(o + 60) & 0xFFFF;
                if ((flags & ~TEXT_FLAG_VALID_MASK) != 0 || (flags & TEXT_ALIGN_MASK) > TEXT_ALIGN_RIGHT) continue;
                if ((flags & TEXT_FLAG_CAMERA_SPACE) != 0 && cameraOut == null) continue;
                if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) continue;
                if ((flags & TEXT_FLAG_BILLBOARD) == 0 && !quatValid(qx, qy, qz, qw)) continue;
                if (!Float.isFinite(scale) || scale <= 0.0f || scale > MAX_SCALE) continue;
                if (textLen <= 0 || textLen > MAX_WORLD_TEXT_LEN || textOff < 0 || textOff > poolLen - textLen) continue;
                int argb = rgbaToArgb(rgba);
                if ((argb >>> 24) == 0) continue;
                int outlineArgb = 0;
                if (hasOutlines) {
                    int rawOutlineArgb = rgbaToArgb(bb.getInt(outlinesBase + i * WORLD_TEXT_OUTLINE_BYTES));
                    if ((rawOutlineArgb >>> 24) != 0) {
                        outlineArgb = rawOutlineArgb;
                    }
                }
                String text;
                if (!dedup && heapArr != null) {
                    text = new String(heapArr, heapPoolBase + textOff, textLen, StandardCharsets.UTF_8);
                } else {
                    if (scratch == null) {
                        scratch = TEXT_SCRATCH.get();
                    }
                    text = scratch.decode(bb, poolBase, heapArr, heapPoolBase, textOff, textLen, dedup);
                }
                List<WorldText> dst = (flags & TEXT_FLAG_CAMERA_SPACE) != 0 ? cameraOut : worldOut;
                dst.add(new WorldText(x, y, z, qx, qy, qz, qw, scale, argb, rgbaToArgb(bgRgba), outlineArgb, bl, sl, flags, text));
                added++;
                used++;
            }
        } finally {
            if (scratch != null && dedup) {
                scratch.reset();
            }
        }
        return added;
    }

    /** Decodes a single 72-byte {@link #MRHI_RES_UI_ENTITY} packet, or returns {@code null} if invalid. */
    public static UiEntity decodeUiEntity(ByteBuffer src) {
        if (src == null) return null;
        ByteBuffer bb = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        if (bb.remaining() != UI_ENTITY_BYTES || bb.getInt(base) != MRHI_RES_UI_ENTITY) return null;
        int flags = bb.getInt(base + 4);
        if ((flags & ~ENTITY_UI_FLAGS_MASK) != 0) return null;
        long entityBits = bb.getLong(base + 8);
        long typeHash = bb.getLong(base + 16);
        if (entityBits == 0L && typeHash == 0L) return null;
        int slot = 0;
        if ((flags & ENTITY_UI_PREVIEW) != 0) {
            slot = bb.getInt(base + 68);
            if (typeHash == 0L || (entityBits >>> 32) != 0L
                || slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS) {
                return null;
            }
        }
        float rx = bb.getFloat(base + 24);
        float ry = bb.getFloat(base + 28);
        float rw = bb.getFloat(base + 32);
        float rh = bb.getFloat(base + 36);
        float cx = bb.getFloat(base + 40);
        float cy = bb.getFloat(base + 44);
        float cw = bb.getFloat(base + 48);
        float ch = bb.getFloat(base + 52);
        float scale = bb.getFloat(base + 56);
        float yaw = bb.getFloat(base + 60);
        float pitch = bb.getFloat(base + 64);
        if (!Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rw) || !Float.isFinite(rh)
            || rw <= 0.0f || rh <= 0.0f
            || !Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(cw) || !Float.isFinite(ch)
            || cw <= 0.0f || ch <= 0.0f
            || !Float.isFinite(scale) || scale < 0.0f || scale > MAX_UI_ENTITY_SCALE
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return null;
        }
        return new UiEntity(entityBits, typeHash, rx, ry, rw, rh, cx, cy, cw, ch, scale, yaw, pitch, flags, slot);
    }

    /** Decodes a single 48-byte {@link #MRHI_RES_PLAYER_ARM} packet, or returns {@code null} if invalid. */
    public static PlayerArm decodePlayerArm(ByteBuffer src) {
        if (src == null) return null;
        ByteBuffer bb = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        if (bb.remaining() != PLAYER_ARM_BYTES || bb.getInt(base) != MRHI_RES_PLAYER_ARM) return null;
        int flags = bb.getInt(base + 4);
        if ((flags & ~PLAYER_ARM_FLAG_VALID_MASK) != 0) return null;
        float x = bb.getFloat(base + 8);
        float y = bb.getFloat(base + 12);
        float z = bb.getFloat(base + 16);
        float qx = bb.getFloat(base + 20);
        float qy = bb.getFloat(base + 24);
        float qz = bb.getFloat(base + 28);
        float qw = bb.getFloat(base + 32);
        float sx = bb.getFloat(base + 36);
        float sy = bb.getFloat(base + 40);
        float sz = bb.getFloat(base + 44);
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
            || !quatValid(qx, qy, qz, qw)
            || !scaleValid(sx) || !scaleValid(sy) || !scaleValid(sz)) {
            return null;
        }
        return new PlayerArm(
            (flags & PLAYER_ARM_FLAG_MAIN_HAND) != 0,
            x, y, z, qx, qy, qz, qw, sx, sy, sz,
            (flags & PLAYER_ARM_FLAG_FOLLOW_HAND) != 0);
    }
}
