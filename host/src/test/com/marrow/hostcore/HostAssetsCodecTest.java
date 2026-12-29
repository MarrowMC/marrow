package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Unit tests for {@link HostAssetsCodec} ({@code MLC2} v2 and {@code MSPR} v1). */
public final class HostAssetsCodecTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        testLocaleTagNormalization();
        testMlc2EncodingAndValidation();
        testMlc2DirectUtf8AndCapBoundaries();
        testMsprAliasesAndBundle();
        testMsprAddOwnedParityAndIsolation();
        testRequiredSpritePathValidation();
        testSpriteRequireScratchGrowthAndRelease();
        testHostLocaleAndSpritesRegionsReleaseOnReloadAndClear();
        System.out.println("HostAssetsCodecTest: OK (" + checks + " checks)");
    }

    private static void testHostLocaleAndSpritesRegionsReleaseOnReloadAndClear() {
        FfmNativeBackend ffm = new FfmNativeBackend();
        java.util.ArrayList<OffHeapRegion> created = new java.util.ArrayList<>();
        int[] nextRc = new int[] { 0 };
        boolean[] throwNext = new boolean[] { false };
        boolean[] wasOpenDuringSetConfig = new boolean[] { true };
        NativeBackend proxy = (NativeBackend) java.lang.reflect.Proxy.newProxyInstance(
            HostAssetsCodecTest.class.getClassLoader(),
            new Class<?>[] { NativeBackend.class },
            (_, m, args) -> {
                String name = m.getName();
                if ("isBound".equals(name)) return Boolean.TRUE;
                if ("setConfig".equals(name)) {
                    String val = (String) args[2];
                    if (!val.isEmpty() && !created.isEmpty()) {
                        OffHeapRegion newest = created.get(created.size() - 1);
                        if (newest.isClosed()) wasOpenDuringSetConfig[0] = false;
                    }
                    if (throwNext[0]) {
                        throwNext[0] = false;
                        throw new IllegalStateException("synthetic setConfig error");
                    }
                    int rc = nextRc[0];
                    nextRc[0] = 0;
                    return Integer.valueOf(rc);
                }
                Object res = m.invoke(ffm, args);
                if ("allocAlignedCloseable".equals(name) || "allocAligned".equals(name)) {
                    created.add((OffHeapRegion) res);
                }
                return res;
            }
        );
        HostCoreRuntime rt = new HostCoreRuntime(
            proxy, java.nio.file.Path.of("."), HostAbi.MC_26_4_1, true, false, false
        );
        // Ignore permanent ABI regions allocated during HostCoreRuntime construction.
        created.clear();

        Map<String, String> langMap = new LinkedHashMap<>();
        for (int i = 0; i < 64; i++) {
            langMap.put("item.marrow.k" + i, "Value " + i);
        }
        byte[] mlc2 = HostAssetsCodec.encodeMlc2SingleLocale("en_us", langMap);
        byte[] png = new byte[4096];
        png[0] = 1;

        for (int epoch = 1; epoch <= 8; epoch++) {
            HostAssetsCodec.SpriteBundleBuilder sb =
                new HostAssetsCodec.SpriteBundleBuilder(epoch, HostAssetsCodec.MSPR_MAX_BYTES);
            check(sb.add("marrow", "textures/gui/sprites/icon.png", png, 0), "i3354: add sprite " + epoch);
            byte[] mspr = sb.build();
            check(rt.publishHostLocaleRegion(mlc2), "i3354: publish locale " + epoch);
            check(rt.publishHostSpritesRegion(mspr), "i3354: publish sprites " + epoch);
            int live = 0;
            for (OffHeapRegion r : created) {
                check(r instanceof AutoCloseable, "i3354: region is AutoCloseable");
                if (!r.isClosed()) live++;
            }
            check(live == 2, "i3354: exactly 2 live regions after reload " + epoch + " (got " + live + ")");
        }
        check(wasOpenDuringSetConfig[0], "i3354: new region is open during synchronous setConfig");

        // Rejected replacement (rc < 0) and throwing setConfig close the candidate and keep the prior region live.
        OffHeapRegion prevLocale = rt.hostLocaleRegionForTest();
        OffHeapRegion prevSprites = rt.hostSpritesRegionForTest();
        nextRc[0] = -2;
        check(!rt.publishHostLocaleRegion(mlc2), "i3354: rejected locale returns false");
        check(rt.hostLocaleRegionForTest() == prevLocale && !prevLocale.isClosed(),
            "i3354: prior locale stays live on rejection");
        check(created.get(created.size() - 1).isClosed(), "i3354: rejected candidate closed");

        throwNext[0] = true;
        HostAssetsCodec.SpriteBundleBuilder sb9 =
            new HostAssetsCodec.SpriteBundleBuilder(9, HostAssetsCodec.MSPR_MAX_BYTES);
        sb9.add("marrow", "textures/gui/sprites/icon.png", png, 0);
        check(!rt.publishHostSpritesRegion(sb9.build()), "i3354: throwing sprites returns false");
        check(rt.hostSpritesRegionForTest() == prevSprites && !prevSprites.isClosed(),
            "i3354: prior sprites stay live on throw");
        check(created.get(created.size() - 1).isClosed(), "i3354: thrown candidate closed");

        // Clear closes the remaining active regions deterministically.
        rt.clearHostLocaleRegion();
        rt.clearHostSpritesRegion();
        check(!rt.hasHostLocaleRegion() && !rt.hasHostSpritesRegion(), "i3354: both cleared");
        for (OffHeapRegion r : created) {
            check(r.isClosed(), "i3354: every region closed after clear");
        }
    }

    private static void testMsprAddOwnedParityAndIsolation() {
        byte[] p1 = new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 };
        byte[] p2 = new byte[] { 10, 20, 30, 40 };
        byte[] p1Copy = java.util.Arrays.copyOf(p1, p1.length);
        byte[] p2Copy = java.util.Arrays.copyOf(p2, p2.length);

        HostAssetsCodec.SpriteBundleBuilder bCopy =
            new HostAssetsCodec.SpriteBundleBuilder(7, HostAssetsCodec.MSPR_MAX_BYTES);
        HostAssetsCodec.SpriteBundleBuilder bOwned =
            new HostAssetsCodec.SpriteBundleBuilder(7, HostAssetsCodec.MSPR_MAX_BYTES);

        check(bCopy.add("marrow", "textures/gui/sprites/heart.png", p1Copy, 0), "copy add p1");
        // Mutating caller array after public add() must not affect serialized output.
        p1Copy[0] = 99;
        check(bCopy.add("marrow", "textures/block/water_still.png", p2Copy,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, 16, 16), "copy add animated p2");
        check(!bCopy.add("marrow", "textures/gui/sprites/heart.png", p2Copy, 0), "copy rejects dup");
        check(!bCopy.add("marrow", "textures/gui/sprites/bad.png", p2Copy, 0, 16, 16), "copy rejects dims w/o flag");

        check(bOwned.addOwned("marrow", "textures/gui/sprites/heart.png", p1, 0), "owned add p1");
        check(bOwned.addOwned("marrow", "textures/block/water_still.png", p2,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, 16, 16), "owned add animated p2");
        check(!bOwned.addOwned("marrow", "textures/gui/sprites/heart.png", p2, 0), "owned rejects dup");
        check(!bOwned.addOwned("marrow", "textures/gui/sprites/bad.png", p2, 0, 16, 16), "owned rejects dims w/o flag");

        byte[] outCopy = bCopy.build();
        byte[] outOwned = bOwned.build();
        check(java.util.Arrays.equals(outCopy, outOwned), "addOwned output matches add byte-for-byte");
        check(bCopy.blobCount() == bOwned.blobCount() && bCopy.entryCount() == bOwned.entryCount(),
            "addOwned counts match add");

        // Budget rejection on addOwned increments skippedOverBudget without storing the blob.
        HostAssetsCodec.SpriteBundleBuilder bTight = new HostAssetsCodec.SpriteBundleBuilder(1, 64);
        check(!bTight.addOwned("marrow", "textures/gui/sprites/big.png", new byte[128], 0), "owned over budget");
        check(bTight.blobCount() == 0 && bTight.skippedOverBudget() == 1, "owned over budget tracked");
    }

    private static void testMlc2DirectUtf8AndCapBoundaries() {
        // Verify Xxh64 ASCII fast path matches byte[] hashing across all tail/stripe boundaries.
        StringBuilder sb = new StringBuilder();
        for (int len = 0; len <= 80; len++) {
            String s = sb.toString();
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            check(Xxh64.hash(s, 0L) == Xxh64.hash(b, 0L), "xxh64 ascii seed0 len=" + len);
            check(Xxh64.hash(s, 0x1234_5678_9ABC_DEF0L) == Xxh64.hash(b, 0x1234_5678_9ABC_DEF0L),
                "xxh64 ascii seeded len=" + len);
            sb.append((char) (0x20 + (len % 95)));
        }
        String nonAsciiKey = "k.caf\u00E9.\u5C0F\u9EA6.\uD83D\uDD25";
        check(Xxh64.hash(nonAsciiKey) == Xxh64.hash(nonAsciiKey.getBytes(StandardCharsets.UTF_8), 0L),
            "xxh64 non-ascii matches UTF-8 bytes");

        // ASCII, 2-byte, 3-byte, 4-byte supplementary, unpaired surrogates, empty, repeated, and nulls.
        Map<String, String> map = new LinkedHashMap<>();
        map.put("k.empty", "");
        map.put("k.ascii", "Hello, Marrow!");
        map.put("k.repeat1", "Shared value");
        map.put("k.repeat2", "Shared value");
        map.put("k.two", "caf\u00E9 \u00DF \u07FF");
        map.put("k.three", "\u0800 \u5C0F\u9EA6 \uFFFF");
        map.put("k.four", "\uD83D\uDD25\uD83C\uDF0D");
        map.put("k.lone_hi", "a\uD800b");
        map.put("k.lone_hi_end", "a\uD800");
        map.put("k.lone_lo", "a\uDC00b");
        map.put(nonAsciiKey, "ok");
        map.put("k.null_val", null);
        map.put(null, "null_key");

        byte[] encoded = HostAssetsCodec.encodeMlc2SingleLocale("en_us", map);
        check(encoded != null && HostAssetsCodec.hasValidMlc2Header(encoded, HostAssetsCodec.MLC2_MAX_BYTES),
            "mlc2 mixed utf8 valid");

        // Exact cap accepted; cap - 1 rejected.
        byte[] exact = HostAssetsCodec.encodeMlc2SingleLocale("en_us", map, encoded.length);
        check(exact != null && java.util.Arrays.equals(encoded, exact), "mlc2 exact cap matches");
        check(HostAssetsCodec.encodeMlc2SingleLocale("en_us", map, encoded.length - 1) == null,
            "mlc2 cap - 1 returns null");

        // Verify every entry's raw UTF-8 bytes match String.getBytes(UTF_8) identically.
        ByteBuffer bb = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN);
        int count = bb.getInt(16);
        check(count == 11, "mlc2 skips null key and null value");
        int entriesOff = HostAssetsCodec.MLC2_HEADER_BYTES + HostAssetsCodec.MLC2_DIR_BYTES;
        int poolOff = entriesOff + count * HostAssetsCodec.MLC2_ENTRY_BYTES;
        Map<Long, byte[]> expectedByHash = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                expectedByHash.put(Xxh64.hash(e.getKey()), e.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        for (int i = 0; i < count; i++) {
            int eo = entriesOff + i * HostAssetsCodec.MLC2_ENTRY_BYTES;
            long h = bb.getLong(eo);
            int vOff = bb.getInt(eo + 8);
            int vLen = bb.getInt(eo + 12);
            byte[] got = java.util.Arrays.copyOfRange(encoded, poolOff + vOff, poolOff + vOff + vLen);
            byte[] want = expectedByHash.get(h);
            check(want != null && java.util.Arrays.equals(want, got), "mlc2 utf8 exact for entry " + i);
        }
    }

    private static void testLocaleTagNormalization() {
        check("en_us".equals(HostAssetsCodec.normalizeLocaleTag("en_us")), "en_us unchanged");
        check("de_de".equals(HostAssetsCodec.normalizeLocaleTag("DE_de")), "lowercased");
        check("0123456789abcdef".equals(HostAssetsCodec.normalizeLocaleTag("0123456789ABCDEF")), "16-byte tag ok");
        check(HostAssetsCodec.normalizeLocaleTag(null) == null, "null rejected");
        check(HostAssetsCodec.normalizeLocaleTag("") == null, "empty rejected");
        check(HostAssetsCodec.normalizeLocaleTag("0123456789abcdef0") == null, "17-byte tag rejected");
        check(HostAssetsCodec.normalizeLocaleTag("en us") == null, "space rejected");
        check(HostAssetsCodec.normalizeLocaleTag("en\u0000us") == null, "nul rejected");
        check(HostAssetsCodec.normalizeLocaleTag("en_\u00e9") == null, "non-ascii rejected");
    }

    private static void testMlc2EncodingAndValidation() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("block.minecraft.wheat", "Weizenpflanzen");
        map.put("entity.minecraft.cow", "Kuh");
        map.put("effect.minecraft.speed", "Schnelligkeit");
        map.put("potion.potency.1", "II");
        map.put("unicode.sample", "\u5c0f\u9ea6");

        byte[] de = HostAssetsCodec.encodeMlc2SingleLocale("DE_DE", map);
        check(de != null && HostAssetsCodec.hasValidMlc2Header(de, HostAssetsCodec.MLC2_MAX_BYTES), "de_de valid");
        ByteBuffer bb = ByteBuffer.wrap(de).order(ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(0) == HostAssetsCodec.MLC2_MAGIC, "MLC2 magic");
        check(bb.getInt(4) == 2, "MLC2 version");
        check(bb.getInt(8) == 1, "locale_count=1");
        check(bb.getInt(12) == HostAssetsCodec.MLC2_NO_DEFAULT, "non-en_us has NO_DEFAULT");
        check(bb.getInt(16) == 5, "total_entries=5");
        byte[] tag = new byte[16];
        bb.position(24);
        bb.get(tag);
        check("de_de".equals(new String(tag, 0, 5, StandardCharsets.US_ASCII)), "tag=de_de");
        check(tag[5] == 0 && tag[15] == 0, "tag zero-padded");

        int entriesOff = 48;
        int poolOff = entriesOff + 5 * 16;
        long prev = 0L;
        int foundWheat = 0;
        for (int i = 0; i < 5; i++) {
            int eo = entriesOff + i * 16;
            long h = bb.getLong(eo);
            if (i > 0) {
                check(Long.compareUnsigned(prev, h) < 0, "strictly ascending unsigned hash");
            }
            prev = h;
            int vo = bb.getInt(eo + 8);
            int vl = bb.getInt(eo + 12);
            String val = new String(de, poolOff + vo, vl, StandardCharsets.UTF_8);
            if (h == Xxh64.hash("block.minecraft.wheat")) {
                check("Weizenpflanzen".equals(val), "wheat translation matches");
                foundWheat++;
            }
        }
        check(foundWheat == 1, "wheat present once");

        byte[] en = HostAssetsCodec.encodeMlc2SingleLocale("en_us", Map.of("a", "b"));
        check(en != null && ByteBuffer.wrap(en).order(ByteOrder.LITTLE_ENDIAN).getInt(12) == 0, "en_us default_idx=0");

        byte[] empty = HostAssetsCodec.encodeMlc2SingleLocale("en_us", Map.of());
        check(empty != null && empty.length == 48 && HostAssetsCodec.hasValidMlc2Header(empty, 1024), "empty valid");

        check(HostAssetsCodec.encodeMlc2SingleLocale("en_us", map, 64) == null, "over budget returns null");
        check(!HostAssetsCodec.hasValidMlc2Header(new byte[10], 1024), "truncated rejected");
        byte[] trailing = new byte[empty.length + 1];
        System.arraycopy(empty, 0, trailing, 0, empty.length);
        check(!HostAssetsCodec.hasValidMlc2Header(trailing, 1024), "trailing byte rejected");
    }

    private static void testMsprAliasesAndBundle() {
        List<String> heart = HostAssetsCodec.aliasesForResource("minecraft", "textures/gui/sprites/hud/heart/full.png");
        check(heart.equals(List.of(
            "minecraft:textures/gui/sprites/hud/heart/full.png",
            "assets/minecraft/textures/gui/sprites/hud/heart/full.png",
            "minecraft:hud/heart/full"
        )), "gui sprite aliases");

        List<String> water = HostAssetsCodec.aliasesForResource("minecraft", "textures/block/water_still.png");
        check(water.equals(List.of(
            "minecraft:textures/block/water_still.png",
            "assets/minecraft/textures/block/water_still.png",
            "minecraft:block/water_still"
        )), "fluid block aliases");

        List<String> fluid = HostAssetsCodec.aliasesForResource("mymod", "textures/fluid/oil_still.png");
        check(fluid.contains("mymod:fluid/oil_still"), "fluid dir alias");

        List<String> tcIron = HostAssetsCodec.aliasesForResource(
            "tconstruct", "textures/block/fluid/molten/ore/iron/still.png");
        check(tcIron.equals(List.of(
            "tconstruct:textures/block/fluid/molten/ore/iron/still.png",
            "assets/tconstruct/textures/block/fluid/molten/ore/iron/still.png",
            "tconstruct:block/fluid/molten/ore/iron/still"
        )), "nested block fluid sprite aliases");

        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/water_still.png"), "water_still animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/lava_flow.png"), "lava_flow animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/thatch_flowing.png"), "thatch_flowing animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/fluid/molten/ore/iron/still.png"), "nested still animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/fluid/molten/ore/iron/flow.png"), "nested flow animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/fluid/molten/ore/iron/flowing.png"), "nested flowing animated");
        check(!HostAssetsCodec.isAnimatedFluidPath("textures/gui/sprites/hud/heart/full.png"), "heart not animated");
        check(!HostAssetsCodec.isAnimatedFluidPath("textures/block/stone.png"), "stone not animated");
        check(!HostAssetsCodec.isAnimatedFluidPath("textures/block/water_still.png.mcmeta"), "mcmeta not animated");
        check(!HostAssetsCodec.isAnimatedFluidPath(null), "null not animated");

        check("textures/block/fluid/molten/ore/iron/still.png".equals(
            HostAssetsCodec.spritePathToTexturePath("block/fluid/molten/ore/iron/still")), "spritePath -> texturePath");
        check("textures/block/water_still.png".equals(
            HostAssetsCodec.spritePathToTexturePath("textures/block/water_still.png")), "already texturePath");
        check("textures/block/custom.png".equals(
            HostAssetsCodec.spritePathToTexturePath("block/custom.png")), "png suffix preserved");
        check(HostAssetsCodec.spritePathToTexturePath(null) == null, "null spritePath rejected");
        check(HostAssetsCodec.spritePathToTexturePath("") == null, "empty spritePath rejected");
        check(HostAssetsCodec.spritePathToTexturePath("block/../secret") == null, "traversal spritePath rejected");

        byte[] pngA = new byte[] { (byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4 };
        byte[] pngB = new byte[] { (byte) 0x89, 'P', 'N', 'G', 9, 8 };
        HostAssetsCodec.SpriteBundleBuilder b = new HostAssetsCodec.SpriteBundleBuilder(7, 4096);
        check(b.add("minecraft", "textures/gui/sprites/hud/heart/full.png", pngA, 0), "add heart");
        check(!b.add("minecraft", "textures/gui/sprites/hud/heart/full.png", pngB, 0), "duplicate skipped");
        check(b.add("minecraft", "textures/block/water_still.png", pngB,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME | HostAssetsCodec.MSPR_FLAG_PACK_OVERRIDE), "add water");
        check(!b.add("minecraft", "textures/gui/bad.png", pngA, 0x80), "unknown flag rejected");
        check(b.blobCount() == 2 && b.entryCount() == 6, "deduped 2 blobs, 6 aliases");

        byte[] raw = b.build();
        check(HostAssetsCodec.hasValidMsprHeader(raw, 4096), "MSPR valid");
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(0) == HostAssetsCodec.MSPR_MAGIC, "MSPR magic");
        check(bb.getInt(4) == 1, "MSPR version");
        check(bb.getInt(8) == 6, "entry_count=6");
        check(bb.getInt(12) == 2, "blob_count=2");
        check(bb.getInt(16) == pngA.length + pngB.length, "shared pool bytes");
        check(bb.getInt(20) == 7, "epoch=7");

        long prev = 0L;
        int heartMatches = 0;
        int heartOff = -1;
        for (int i = 0; i < 6; i++) {
            int eo = 24 + i * 24;
            long h = bb.getLong(eo);
            if (i > 0) {
                check(Long.compareUnsigned(prev, h) < 0, "MSPR strictly ascending hash");
            }
            prev = h;
            check(bb.getInt(eo + 20) == 0, "reserved=0");
            if (h == Xxh64.hash("minecraft:hud/heart/full")
                || h == Xxh64.hash("minecraft:textures/gui/sprites/hud/heart/full.png")) {
                int off = bb.getInt(eo + 8);
                if (heartOff < 0) {
                    heartOff = off;
                } else {
                    check(heartOff == off, "aliases share one PNG blob offset");
                }
                check(bb.getInt(eo + 12) == pngA.length, "heart len");
                heartMatches++;
            }
        }
        check(heartMatches == 2, "both heart aliases found");

        // Budget enforcement skips oversized entries without corrupting prior entries.
        HostAssetsCodec.SpriteBundleBuilder tight = new HostAssetsCodec.SpriteBundleBuilder(1, 24 + 3 * 24 + 8);
        check(tight.add("minecraft", "textures/gui/sprites/hud/a.png", pngA, 0), "fits exact budget");
        check(!tight.add("minecraft", "textures/gui/sprites/hud/b.png", pngB, 0), "exceeds budget");
        check(tight.skippedOverBudget() == 1, "skippedOverBudget=1");
        check(HostAssetsCodec.hasValidMsprHeader(tight.build(), 4096), "tight bundle still valid");

        // Zero epoch rejected.
        byte[] badEpoch = raw.clone();
        ByteBuffer.wrap(badEpoch).order(ByteOrder.LITTLE_ENDIAN).putInt(20, 0);
        check(!HostAssetsCodec.hasValidMsprHeader(badEpoch, 4096), "zero epoch rejected");

        // Issue #1050: packFrameDims, peekPngDimensions, and explicit animated frame-0 dims in MSPR.
        check(HostAssetsCodec.packFrameDims(7, 5) == (7 | (5 << 16)), "packFrameDims 7x5");
        check(HostAssetsCodec.packFrameDims(65535, 65535) == 0xFFFF_FFFF, "packFrameDims max u16");
        check(HostAssetsCodec.packFrameDims(0, 5) == 0, "packFrameDims zero w");
        check(HostAssetsCodec.packFrameDims(7, 0) == 0, "packFrameDims zero h");
        check(HostAssetsCodec.packFrameDims(-1, 5) == 0, "packFrameDims neg w");
        check(HostAssetsCodec.packFrameDims(65536, 1) == 0, "packFrameDims overflow w");
        check(HostAssetsCodec.packFrameDims(1, 65536) == 0, "packFrameDims overflow h");

        byte[] ihdr = new byte[] {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13, 'I', 'H', 'D', 'R',
            0, 0, 0, 7, 0, 0, 0, 10
        };
        check(HostAssetsCodec.peekPngDimensions(ihdr) == ((7L << 32) | 10L), "peekPngDimensions 7x10");
        check(HostAssetsCodec.peekPngDimensions(null) == 0L, "peekPngDimensions null");
        check(HostAssetsCodec.peekPngDimensions(pngA) == 0L, "peekPngDimensions short");
        byte[] badIhdr = ihdr.clone();
        badIhdr[16] = (byte) 0x80; // negative signed width
        check(HostAssetsCodec.peekPngDimensions(badIhdr) == 0L, "peekPngDimensions high-bit w rejected");
        byte[] zeroIhdr = ihdr.clone();
        zeroIhdr[23] = 0;
        check(HostAssetsCodec.peekPngDimensions(zeroIhdr) == 0L, "peekPngDimensions zero h rejected");

        HostAssetsCodec.SpriteBundleBuilder anim = new HostAssetsCodec.SpriteBundleBuilder(9, 4096);
        check(!anim.add("minecraft", "textures/gui/sprites/hud/arrow.png", ihdr, 0, 7, 5),
            "frameDims without FIRST_FRAME rejected");
        check(!anim.add("minecraft", "textures/gui/sprites/hud/arrow.png", ihdr,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, 7, 0), "half-zero frameDims rejected");
        check(!anim.add("minecraft", "textures/gui/sprites/hud/arrow.png", ihdr,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, 70000, 5), "oversized frameDims rejected");
        check(anim.add("minecraft", "textures/gui/sprites/hud/arrow.png", ihdr,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, 7, 5), "animated 7x5 added");
        byte[] animRaw = anim.build();
        check(HostAssetsCodec.hasValidMsprHeader(animRaw, 4096), "animated MSPR valid");
        ByteBuffer abb = ByteBuffer.wrap(animRaw).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 3; i++) {
            int eo = 24 + i * 24;
            check(abb.getInt(eo + 16) == HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, "anim flag set");
            check(abb.getInt(eo + 20) == (7 | (5 << 16)), "anim frameDims packed");
        }
    }

    private static void testRequiredSpritePathValidation() {
        check(HostAssetsCodec.SPRITE_REQUIRE_MAX == 512, "SPRITE_REQUIRE_MAX == 512");
        check(HostAssetsCodec.SPRITE_REQUIRE_MAX_PATH_BYTES == 256, "SPRITE_REQUIRE_MAX_PATH_BYTES == 256");
        check(HostAssetsCodec.SPRITE_REQUIRE_MAX_DIM == 4096, "SPRITE_REQUIRE_MAX_DIM == 4096");
        check(HostAssetsCodec.isValidRequiredSpritePath("minecraft:textures/entity/experience/experience_orb.png"), "orb valid");
        check(HostAssetsCodec.isValidRequiredSpritePath("minecraft:textures/painting/kebab.png"), "painting valid");
        check(HostAssetsCodec.isValidRequiredSpritePath("a:textures/b.png"), "min 16-byte valid");
        check(HostAssetsCodec.isValidRequiredSpritePath("my_mod-1.0:textures/sub_1/a-b.c.png"), "punct valid");

        String[] bad = {
            null, "", "textures/entity/experience/experience_orb.png", ":textures/a.png",
            ".:textures/a.png", "..:textures/a.png", "Minecraft:textures/a.png",
            "minecraft:textures/A.png", "minecraft:a:textures/b.png",
            "minecraft:models/item/a.png", "minecraft:textures/a.json",
            "minecraft:textures/a.PNG", "minecraft:textures/.png",
            "minecraft:textures/sub/.png", "minecraft:textures/../a.png",
            "minecraft:textures/a..b.png", "minecraft:textures/./a.png",
            "minecraft:textures//a.png", "minecraft:textures/a\\b.png",
            "minecraft:textures/a b.png", "minecraft:textures/a.png\0",
            "minecraft:textures/a\nb.png", "minecraft:textures/\u00E9.png",
        };
        for (String s : bad) {
            check(!HostAssetsCodec.isValidRequiredSpritePath(s), "rejected: " + s);
        }
        String p256 = "minecraft:textures/" + "a".repeat(256 - 19 - 4) + ".png";
        String p257 = "minecraft:textures/" + "a".repeat(257 - 19 - 4) + ".png";
        check(p256.length() == 256 && HostAssetsCodec.isValidRequiredSpritePath(p256), "256-byte valid");
        check(p257.length() == 257 && !HostAssetsCodec.isValidRequiredSpritePath(p257), "257-byte rejected");
        check(!HostAssetsCodec.isValidRequiredSpritePathBytes(null, 0, 16), "null bytes rejected");
        byte[] framed = ("XXXX" + "a:textures/b.png" + "YY").getBytes(StandardCharsets.US_ASCII);
        check(HostAssetsCodec.isValidRequiredSpritePathBytes(framed, 4, 16), "offset slice valid");
        check(!HostAssetsCodec.isValidRequiredSpritePathBytes(framed, 4, 100), "oob slice rejected");
        check(HostAssetsCodec.aliasesForResource("minecraft", "textures/entity/experience/experience_orb.png")
            .equals(List.of(
                "minecraft:textures/entity/experience/experience_orb.png",
                "assets/minecraft/textures/entity/experience/experience_orb.png")),
            "orb aliases exact");
    }

    private static void testSpriteRequireScratchGrowthAndRelease() {
        // Capacity helper: 4 KiB floor, power-of-two doubling, clamped to MSPR_MAX_PNG_BYTES (4 MiB).
        final int maxPng = HostAssetsCodec.MSPR_MAX_PNG_BYTES;
        check(HostCoreRuntime.nextSpriteRequireScratchCapacity(0L, 24) == 4096, "cap floor 4096");
        check(HostCoreRuntime.nextSpriteRequireScratchCapacity(0L, 4096) == 4096, "cap exact 4096");
        check(HostCoreRuntime.nextSpriteRequireScratchCapacity(4096L, 4097) == 8192, "cap doubles to 8192");
        check(HostCoreRuntime.nextSpriteRequireScratchCapacity(0L, 30_621) == 32_768, "cap 30621 -> 32768");
        check(HostCoreRuntime.nextSpriteRequireScratchCapacity(16_384L, 3 * 1024 * 1024) == maxPng, "cap clamps 3MiB -> 4MiB");
        check(HostCoreRuntime.nextSpriteRequireScratchCapacity(0L, maxPng) == maxPng, "cap exact max");

        // 64 distinct payloads from 4,200 B to 30,660 B (step 420 B).
        java.util.ArrayList<byte[]> base = new java.util.ArrayList<>();
        for (int i = 0; i < 64; i++) {
            int len = 4200 + i * 420;
            byte[] buf = new byte[len];
            for (int k = 0; k < len; k++) {
                buf[k] = (byte) ((i * 31 + k * 7 + 3) & 0xFF);
            }
            base.add(buf);
        }

        long[] incStats = runSpriteRequireOrder(base);
        check(incStats[0] == 3L, "increasing allocs == 3 (got " + incStats[0] + ")");
        check(incStats[1] == 8192L + 16_384L + 32_768L, "increasing cumulative == 57344 (got " + incStats[1] + ")");
        check(incStats[2] == 1L && incStats[3] == 32_768L, "increasing live == 1 region / 32768 B");
        check(incStats[4] == 0L, "increasing live after shutdown == 0");

        java.util.ArrayList<byte[]> dec = new java.util.ArrayList<>(base);
        java.util.Collections.reverse(dec);
        long[] decStats = runSpriteRequireOrder(dec);
        check(decStats[0] == 1L && decStats[1] == 32_768L, "decreasing allocs == 1 / 32768 B");
        check(decStats[2] == 1L && decStats[3] == 32_768L && decStats[4] == 0L, "decreasing live & shutdown");

        java.util.ArrayList<byte[]> shuf = new java.util.ArrayList<>(base);
        java.util.Collections.shuffle(shuf, new java.util.Random(41L));
        long[] shufStats = runSpriteRequireOrder(shuf);
        check(shufStats[0] <= 3L && shufStats[1] <= 57_344L, "shuffled bounded (got " + shufStats[0] + " / " + shufStats[1] + ")");
        check(shufStats[2] == 1L && shufStats[3] == 32_768L && shufStats[4] == 0L, "shuffled live & shutdown");

        System.out.println("i3330: inc=" + incStats[0] + "/" + incStats[1] + "B(live=" + incStats[3] + "B)"
            + " dec=" + decStats[0] + "/" + decStats[1] + "B"
            + " shuf=" + shufStats[0] + "/" + shufStats[1] + "B");
    }

    private static long[] runSpriteRequireOrder(List<byte[]> payloads) {
        final FfmNativeBackend ffm = new FfmNativeBackend();
        final java.util.ArrayList<OffHeapRegion> seen = new java.util.ArrayList<>();
        final long[] cumulative = new long[1];
        final boolean[] observe = new boolean[1];
        final NativeBackend proxy = (NativeBackend) java.lang.reflect.Proxy.newProxyInstance(
            HostAssetsCodecTest.class.getClassLoader(),
            new Class<?>[] { NativeBackend.class },
            (p, method, args) -> {
                String name = method.getName();
                if (observe[0] && "isBound".equals(name)) {
                    return Boolean.TRUE;
                }
                if ("shutdown".equals(name)) {
                    return null;
                }
                Object res = method.invoke(ffm, args);
                if (observe[0] && "allocAlignedCloseable".equals(name)) {
                    OffHeapRegion r = (OffHeapRegion) res;
                    check(r instanceof AutoCloseable, "scratch region is AutoCloseable");
                    check((r.address() & 63L) == 0L, "scratch region 64-byte aligned");
                    seen.add(r);
                    cumulative[0] += r.byteSize();
                } else if (observe[0] && "allocAligned".equals(name)) {
                    throw new AssertionError("stageSpriteRequirePng must use allocAlignedCloseable");
                }
                return res;
            }
        );
        HostCoreRuntime host = new HostCoreRuntime(
            proxy, java.nio.file.Path.of("."), HostAbi.MC_26_4_1, true, false, false
        );
        observe[0] = true;
        // Invalid inputs rejected without allocating.
        check(host.stageSpriteRequirePng(null) == 0L, "null png rejected");
        check(host.stageSpriteRequirePng(new byte[23]) == 0L, "short png rejected");
        check(host.stageSpriteRequirePng(new byte[HostAssetsCodec.MSPR_MAX_PNG_BYTES + 1]) == 0L, "oversized png rejected");
        check(seen.isEmpty(), "rejected inputs do not allocate");

        for (byte[] png : payloads) {
            long addr = host.stageSpriteRequirePng(png);
            check(addr != 0L && (addr & 63L) == 0L, "staged addr aligned and non-zero");
            OffHeapRegion cur = host.spriteRequireScratchForTest();
            check(cur != null && cur.address() == addr && !cur.isClosed(), "current scratch active");
            byte[] copy = new byte[png.length];
            cur.getBytes(0L, copy, 0, png.length);
            check(java.util.Arrays.equals(png, copy), "staged bytes match input");
        }
        // Oversized input after staging leaves current scratch intact.
        OffHeapRegion beforeBad = host.spriteRequireScratchForTest();
        check(host.stageSpriteRequirePng(new byte[HostAssetsCodec.MSPR_MAX_PNG_BYTES + 1]) == 0L, "oversized after stage rejected");
        check(host.spriteRequireScratchForTest() == beforeBad && !beforeBad.isClosed(), "existing scratch preserved");

        long liveCount = 0L;
        long liveBytes = 0L;
        for (OffHeapRegion r : seen) {
            if (!r.isClosed()) {
                liveCount++;
                liveBytes += r.byteSize();
            }
        }
        host.shutdown();
        long liveAfterShutdown = 0L;
        for (OffHeapRegion r : seen) {
            if (!r.isClosed()) {
                liveAfterShutdown++;
            }
        }
        check(host.spriteRequireScratchForTest() == null, "scratch cleared on shutdown");
        return new long[] { seen.size(), cumulative[0], liveCount, liveBytes, liveAfterShutdown };
    }
}
