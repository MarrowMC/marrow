package com.marrow.mc264;

import com.marrow.hostcore.HostQueryCodec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Pure, slim 18-JAR {@code MARROW_MC264_CP}-safe tests for {@link Mc264UnihexFont}.
 * Uses only tiny synthetic {@code .hex} and {@code .zip} bytes (zero Mojang/Unifont assets).
 */
public final class Mc264UnihexFontTest {
    private static int checks;

    // Synthetic 16x16 (64 hex chars) and 8x16 (32 hex chars) bitmap rows.
    private static final String HEX_6771_BASE = "6771:" + "0180".repeat(16);
    private static final String HEX_6771_JP = "6771:" + "00C0".repeat(16);
    private static final String HEX_4EAC_BASE = "4EAC:" + "8001".repeat(16);
    private static final String HEX_3042_HIRA = "3042:" + "3C42".repeat(16);
    private static final String HEX_30A2_KATA = "30A2:" + "7E04".repeat(16);
    private static final String HEX_AC00_HANGUL = "AC00:" + "5555".repeat(16);
    private static final String HEX_00E9_NARROW = "00E9:" + "3C".repeat(16);
    private static final String HEX_1F600_SUPP = "1F600:" + "AA55".repeat(16);

    private static final String SAMPLE_UNIFONT_JSON = """
        {
          "providers": [
            {
              "type": "unihex",
              "hex_file": "minecraft:font/unifont_jp.zip",
              "size_overrides": [
                {
                  "__ranges": ["CJK Unified Ideographs"],
                  "from": "\\u3200",
                  "to": "\\u9FFF",
                  "left": 0,
                  "right": 15
                }
              ],
              "filter": { "jp": true }
            },
            {
              "type": "unihex",
              "hex_file": "minecraft:font/unifont.zip",
              "size_overrides": [
                {
                  "__ranges": ["Hiragana", "Katakana"],
                  "from": "\\u3001",
                  "to": "\\u30FF",
                  "left": 0,
                  "right": 15
                },
                {
                  "from": "\\u3200",
                  "to": "\\u9FFF",
                  "left": 0,
                  "right": 15
                },
                {
                  "from": "\\uAC00",
                  "to": "\\uD7AF",
                  "left": 1,
                  "right": 15
                }
              ]
            }
          ]
        }
        """;

    private Mc264UnihexFontTest() {}

    public static void main(String[] args) throws Exception {
        testLazyZeroLoadAndInvalidInputs();
        testJpFilterOrderAndSizeOverrides();
        testJpEnabledPrefersPatchAndFallsThrough();
        testUniformFilterAndInvalidate();
        testFailClosedMissingCorruptAndOversized();
        testItemComponentsRoutesOpUnihexGlyph();
        System.out.println("[Mc264UnihexFontTest] PASS (" + checks + " checks)");
    }

    private static void testLazyZeroLoadAndInvalidInputs() {
        AtomicInteger opens = new AtomicInteger();
        Mc264UnihexFont.ResourceOpener opener = id -> {
            opens.incrementAndGet();
            return null;
        };
        Mc264UnihexFont font = new Mc264UnihexFont();
        byte[] out = new byte[HostQueryCodec.UNIHEX_GLYPH_MAX_REPLY_BYTES];

        check(!font.isProvidersLoaded(), "not loaded on construction");
        checkEq(0, font.loadedZipCount(), "zero zips on construction");
        // ASCII, negative, surrogate, > U+10FFFF, null opener, and short buffer never touch resources.
        checkEq(HostQueryCodec.ERR_NOT_FOUND, font.lookup(opener, 'A', false, false, out), "ASCII rejected");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, font.lookup(opener, 0x7F, false, false, out), "DEL rejected");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, font.lookup(opener, -1, false, false, out), "negative rejected");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, font.lookup(opener, 0xD800, false, false, out), "high surrogate rejected");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, font.lookup(opener, 0xDFFF, false, false, out), "low surrogate rejected");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, font.lookup(opener, 0x110000, false, false, out), ">U+10FFFF rejected");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, font.lookup((Mc264UnihexFont.ResourceOpener) null, 0x6771, false, false, out), "null opener");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, font.lookup(opener, 0x6771, false, false, new byte[16]), "short out buf");
        checkEq(0, opens.get(), "zero resource opens for rejected/ASCII calls");
        check(!font.isProvidersLoaded(), "null opener does not latch loaded=true");
    }

    private static void testJpFilterOrderAndSizeOverrides() throws IOException {
        Map<String, byte[]> files = sampleFiles();
        Map<String, Integer> openCounts = new HashMap<>();
        Mc264UnihexFont.ResourceOpener opener = countingOpener(files, openCounts);
        Mc264UnihexFont font = new Mc264UnihexFont();
        byte[] out = new byte[160];

        // jp=false must skip unifont_jp.zip without ever opening it.
        long r1 = font.lookup(opener, 0x6771, false, false, out);
        assertReply(out, r1, true, 0, 15, HEX_6771_BASE, "U+6771 base");
        checkEq(1, openCounts.getOrDefault(Mc264UnihexFont.UNIFONT_JSON_ID, 0), "unifont.json opened once");
        checkEq(0, openCounts.getOrDefault("minecraft:font/unifont_jp.zip", 0), "unifont_jp.zip skipped when jp=false");
        checkEq(1, openCounts.getOrDefault("minecraft:font/unifont.zip", 0), "unifont.zip opened once");

        // Subsequent lookups reuse cached zip table with zero extra opens.
        assertReply(out, font.lookup(opener, 0x4EAC, false, false, out), true, 0, 15, HEX_4EAC_BASE, "U+4EAC base");
        assertReply(out, font.lookup(opener, 0x3042, false, false, out), true, 0, 15, HEX_3042_HIRA, "U+3042 hiragana");
        assertReply(out, font.lookup(opener, 0x30A2, false, false, out), true, 0, 15, HEX_30A2_KATA, "U+30A2 katakana");
        assertReply(out, font.lookup(opener, 0xAC00, false, false, out), true, 1, 15, HEX_AC00_HANGUL, "U+AC00 hangul 1..15");
        assertReply(out, font.lookup(opener, 0x00E9, false, false, out), false, 0, 0, HEX_00E9_NARROW, "U+00E9 narrow 8x16");
        assertReply(out, font.lookup(opener, 0x1F600, false, false, out), false, 0, 0, HEX_1F600_SUPP, "U+1F600 supp");
        checkEq(0L, font.lookup(opener, 0x9999, false, false, out), "absent glyph returns 0");
        checkEq(1, openCounts.getOrDefault("minecraft:font/unifont.zip", 0), "unifont.zip still opened only once");
    }

    private static void testJpEnabledPrefersPatchAndFallsThrough() throws IOException {
        Map<String, byte[]> files = sampleFiles();
        Map<String, Integer> openCounts = new HashMap<>();
        Mc264UnihexFont.ResourceOpener opener = countingOpener(files, openCounts);
        Mc264UnihexFont font = new Mc264UnihexFont();
        byte[] out = new byte[160];

        // jp=true hits unifont_jp.zip first without opening unifont.zip yet.
        assertReply(out, font.lookup(opener, 0x6771, true, false, out), true, 0, 15, HEX_6771_JP, "U+6771 jp variant");
        checkEq(1, openCounts.getOrDefault("minecraft:font/unifont_jp.zip", 0), "unifont_jp.zip opened");
        checkEq(0, openCounts.getOrDefault("minecraft:font/unifont.zip", 0), "unifont.zip not opened on jp hit");

        // Codepoint missing from jp patch falls through to unifont.zip.
        assertReply(out, font.lookup(opener, 0x4EAC, true, false, out), true, 0, 15, HEX_4EAC_BASE, "U+4EAC fallthrough");
        checkEq(1, openCounts.getOrDefault("minecraft:font/unifont.zip", 0), "unifont.zip opened on fallthrough");
    }

    private static void testUniformFilterAndInvalidate() throws IOException {
        String json = """
            {"providers":[
              {"type":"unihex","hex_file":"font/uni_only.zip","filter":{"uniform":true}}
            ]}
            """;
        Map<String, byte[]> files = new HashMap<>();
        files.put(Mc264UnihexFont.UNIFONT_JSON_ID, json.getBytes(StandardCharsets.UTF_8));
        files.put("minecraft:font/uni_only.zip", makeZip(Map.of("a.hex", HEX_6771_BASE + "\n")));
        Map<String, Integer> opens = new HashMap<>();
        Mc264UnihexFont.ResourceOpener opener = countingOpener(files, opens);
        Mc264UnihexFont font = new Mc264UnihexFont();
        byte[] out = new byte[160];

        checkEq(0L, font.lookup(opener, 0x6771, false, false, out), "uniform=false skips uniform-only provider");
        checkEq(0, opens.getOrDefault("minecraft:font/uni_only.zip", 0), "uni_only.zip not opened");
        assertReply(out, font.lookup(opener, 0x6771, false, true, out), false, 0, 0, HEX_6771_BASE, "uniform=true matches");

        // Replace zip and invalidate (simulating resource-pack reload).
        files.put("minecraft:font/uni_only.zip", makeZip(Map.of("a.hex", HEX_6771_JP + "\n")));
        font.invalidate();
        check(!font.isProvidersLoaded() && font.loadedZipCount() == 0, "invalidate clears state");
        assertReply(out, font.lookup(opener, 0x6771, false, true, out), false, 0, 0, HEX_6771_JP, "reloaded glyph");
    }

    private static void testFailClosedMissingCorruptAndOversized() throws IOException {
        byte[] out = new byte[160];

        // Missing unifont.json, empty stub, malformed JSON, traversal hex_file, non-zip hex_file.
        checkEq(0L, new Mc264UnihexFont().lookup(id -> null, 0x6771, false, false, out), "missing json -> 0");
        check(Mc264UnihexFont.parseUnifontJson("{\"providers\":[]}".getBytes(StandardCharsets.UTF_8)).isEmpty(), "empty stub");
        check(Mc264UnihexFont.parseUnifontJson("{bad".getBytes(StandardCharsets.UTF_8)).isEmpty(), "malformed json");
        check(Mc264UnihexFont.parseUnifontJson(
            "{\"providers\":[{\"type\":\"unihex\",\"hex_file\":\"minecraft:font/../evil.zip\"}]}".getBytes(StandardCharsets.UTF_8)
        ).isEmpty(), "traversal hex_file rejected");
        check(Mc264UnihexFont.parseUnifontJson(
            "{\"providers\":[{\"type\":\"unihex\",\"hex_file\":\"minecraft:font/a.hex\"}]}".getBytes(StandardCharsets.UTF_8)
        ).isEmpty(), "non-zip hex_file rejected");
        check(Mc264UnihexFont.parseUnifontJson(
            "{\"providers\":[{\"type\":\"unihex\",\"hex_file\":\"minecraft:font/a.zip\",\"size_overrides\":[{\"from\":\"a\",\"to\":\"b\",\"left\":5,\"right\":2}]}]}"
                .getBytes(StandardCharsets.UTF_8)
        ).isEmpty(), "inverted size_override rejected");

        String oneJson = "{\"providers\":[{\"type\":\"unihex\",\"hex_file\":\"minecraft:font/u.zip\"}]}";
        byte[] oneJsonBytes = oneJson.getBytes(StandardCharsets.UTF_8);
        byte[] validZip = makeZip(Map.of("LICENSE.txt", "synthetic", "u.hex", HEX_6771_BASE + "\r\n" + HEX_4EAC_BASE));

        // Missing zip, non-zip bytes, truncated zip, traversal zip entry.
        checkEq(0L, lookupSingle(new Mc264UnihexFont(), oneJsonBytes, null, 0x6771, out), "missing zip");
        checkEq(0L, lookupSingle(new Mc264UnihexFont(), oneJsonBytes, "not a zip".getBytes(StandardCharsets.UTF_8), 0x6771, out), "non-zip");
        checkEq(0L, lookupSingle(new Mc264UnihexFont(), oneJsonBytes, Arrays.copyOf(validZip, 20), 0x6771, out), "truncated zip");
        byte[] travZip = makeZip(Map.of("../escape.hex", HEX_6771_BASE + "\n"));
        checkEq(0L, lookupSingle(new Mc264UnihexFont(), oneJsonBytes, travZip, 0x6771, out), "traversal zip entry");

        // Oversized compressed zip, oversized uncompressed .hex, too many entries, too many glyphs.
        checkEq(0L, lookupSingle(new Mc264UnihexFont(validZip.length - 1, 1024 * 1024, 64, 1024), oneJsonBytes, validZip, 0x6771, out),
            "oversized compressed zip");
        checkEq(0L, lookupSingle(new Mc264UnihexFont(1024 * 1024, 32, 64, 1024), oneJsonBytes, validZip, 0x6771, out),
            "oversized uncompressed hex");
        checkEq(0L, lookupSingle(new Mc264UnihexFont(1024 * 1024, 1024 * 1024, 1, 1024), oneJsonBytes, validZip, 0x6771, out),
            "too many zip entries");
        checkEq(0L, lookupSingle(new Mc264UnihexFont(1024 * 1024, 1024 * 1024, 64, 1), oneJsonBytes, validZip, 0x6771, out),
            "too many glyphs");

        // Exact limits succeed (and handle CRLF + final line without trailing newline).
        assertReply(out, lookupSingle(new Mc264UnihexFont(validZip.length, 1024, 2, 2), oneJsonBytes, validZip, 0x4EAC, out),
            false, 0, 0, HEX_4EAC_BASE, "exact limits succeed");
    }

    private static void testItemComponentsRoutesOpUnihexGlyph() throws IOException {
        try (var is = Mc264UnihexFontTest.class.getResourceAsStream("Mc264ItemComponents.class")) {
            check(is != null, "Mc264ItemComponents.class readable");
            byte[] bytes = is.readAllBytes();
            var cf = java.lang.classfile.ClassFile.of().parse(bytes);
            boolean saw61 = false;
            for (var m : cf.methods()) {
                if (!"handle".equals(m.methodName().stringValue()) || m.code().isEmpty()) {
                    continue;
                }
                for (var el : m.code().get()) {
                    if (el instanceof java.lang.classfile.instruction.TableSwitchInstruction ts) {
                        for (var c : ts.cases()) {
                            if (c.caseValue() == HostQueryCodec.OP_UNIHEX_GLYPH) {
                                saw61 = true;
                            }
                        }
                    } else if (el instanceof java.lang.classfile.instruction.LookupSwitchInstruction ls) {
                        for (var c : ls.cases()) {
                            if (c.caseValue() == HostQueryCodec.OP_UNIHEX_GLYPH) {
                                saw61 = true;
                            }
                        }
                    }
                }
            }
            check(saw61, "Mc264ItemComponents.handle switches on OP_UNIHEX_GLYPH (61)");
        }
    }

    private static long lookupSingle(Mc264UnihexFont font, byte[] json, byte[] zip, int cp, byte[] out) {
        return font.lookup(id -> {
            if (Mc264UnihexFont.UNIFONT_JSON_ID.equals(id)) {
                return new ByteArrayInputStream(json);
            }
            if ("minecraft:font/u.zip".equals(id) && zip != null) {
                return new ByteArrayInputStream(zip);
            }
            return null;
        }, cp, false, false, out);
    }

    private static Map<String, byte[]> sampleFiles() throws IOException {
        String baseHex = String.join("\n",
            HEX_00E9_NARROW,
            "BADLINE",
            HEX_3042_HIRA,
            HEX_30A2_KATA,
            HEX_4EAC_BASE,
            HEX_6771_BASE,
            HEX_AC00_HANGUL,
            HEX_1F600_SUPP
        ) + "\n";
        Map<String, byte[]> files = new HashMap<>();
        files.put(Mc264UnihexFont.UNIFONT_JSON_ID, SAMPLE_UNIFONT_JSON.getBytes(StandardCharsets.UTF_8));
        files.put("minecraft:font/unifont_jp.zip", makeZip(Map.of("LICENSE.txt", "synthetic", "jp.hex", HEX_6771_JP + "\n")));
        files.put("minecraft:font/unifont.zip", makeZip(Map.of("LICENSE.txt", "synthetic", "all.hex", baseHex)));
        return files;
    }

    private static Mc264UnihexFont.ResourceOpener countingOpener(Map<String, byte[]> files, Map<String, Integer> counts) {
        return id -> {
            counts.merge(id, 1, Integer::sum);
            byte[] b = files.get(id);
            return b != null ? new ByteArrayInputStream(b) : null;
        };
    }

    private static byte[] makeZip(Map<String, String> entries) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private static void assertReply(byte[] out, long rc, boolean hasOv, int left, int right, String expectedLine, String label) {
        int expLen = HostQueryCodec.UNIHEX_GLYPH_REPLY_HDR_BYTES + expectedLine.length();
        checkEq((long) expLen, rc, label + " reply len");
        checkEq(hasOv ? HostQueryCodec.UNIHEX_FLAG_HAS_OVERRIDE : 0, out[0] & 0xFF, label + " flags");
        checkEq(left, out[1] & 0xFF, label + " ov_left");
        checkEq(right, out[2] & 0xFF, label + " ov_right");
        checkEq(expectedLine.length(), out[3] & 0xFF, label + " line_len");
        String got = new String(out, HostQueryCodec.UNIHEX_GLYPH_REPLY_HDR_BYTES, expectedLine.length(), StandardCharsets.US_ASCII);
        check(expectedLine.equals(got), label + " line mismatch: " + got);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        checks++;
    }

    private static void checkEq(long exp, long got, String msg) {
        if (exp != got) {
            throw new AssertionError("FAIL: " + msg + " (expected " + exp + ", got " + got + ")");
        }
        checks++;
    }
}
