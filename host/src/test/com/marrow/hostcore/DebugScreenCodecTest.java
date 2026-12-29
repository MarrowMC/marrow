package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Unit tests for {@link DebugScreenCodec}: {@code MDK1}, {@code DebugOverlayState},
 * {@code parseSoundChannels}, {@code MDT1} encoding + strict {@code reducedDebugInfo} and
 * {@code !hasWorldRead} redaction, {@code MDE1} filtering/truncation, and {@code MDG1}
 * encoding + empty return under {@code reducedDebugInfo}.
 */
public final class DebugScreenCodecTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkEq(long exp, long act, String msg) {
        checks++;
        if (exp != act) throw new AssertionError("FAIL: " + msg + " (expected=" + exp + ", actual=" + act + ")");
    }

    private static String readStr16(ByteBuffer bb) {
        int n = bb.getShort() & 0xFFFF;
        byte[] b = new byte[n];
        bb.get(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    public static void main(String[] args) {
        testFlagsAndSoundParser();
        testTelemetryAndRedaction();
        testEntriesSnapshot();
        testTargetAndRedaction();
        testChatInputCodec();
        testHideLinePrefixes();
        System.out.println("[DebugScreenCodecTest] PASS (" + checks + " checks)");
    }

    private static void testFlagsAndSoundParser() {
        check(DebugScreenCodec.isDebugSyncOp(200) && DebugScreenCodec.isDebugSyncOp(226), "sync op range");
        check(!DebugScreenCodec.isDebugSyncOp(199) && !DebugScreenCodec.isDebugSyncOp(233) && !DebugScreenCodec.isDebugSyncOp(HostCallCodec.HC_BLOCK_OPS_BASE) && !DebugScreenCodec.isDebugSyncOp(HostCallCodec.HC_BLOCK_TOOL_CHECK), "sync op outside");
        check(DebugScreenCodec.isValidEntryFlags(DebugScreenCodec.ENTRY_FLAG_DEFAULT_IN_OVERLAY | DebugScreenCodec.ENTRY_FLAG_PREFER_LEFT), "valid left");
        check(!DebugScreenCodec.isValidEntryFlags(DebugScreenCodec.ENTRY_FLAG_PREFER_LEFT | DebugScreenCodec.ENTRY_FLAG_PREFER_RIGHT), "both sides rejected");
        check(!DebugScreenCodec.isValidEntryFlags(0x10), "reserved flag rejected");

        checkEq(1, DebugScreenCodec.OPT_RENDER_DISTANCE, "OPT_RENDER_DISTANCE");
        checkEq(2, DebugScreenCodec.OPT_SIMULATION_DISTANCE, "OPT_SIMULATION_DISTANCE");
        checkEq(3, DebugScreenCodec.OPT_PARTICLES, "OPT_PARTICLES");
        checkEq(4, DebugScreenCodec.OPT_BIOME_BLEND_RADIUS, "OPT_BIOME_BLEND_RADIUS");
        checkEq(5, DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, "OPT_HIDE_LIGHTNING_FLASHES");
        checkEq(6, DebugScreenCodec.OPT_WEATHER_RADIUS, "OPT_WEATHER_RADIUS");
        for (int id = 1; id <= 6; id++) {
            check(DebugScreenCodec.isKnownClientOption(id), "known client opt " + id);
        }
        check(!DebugScreenCodec.isKnownClientOption(0), "opt 0 unknown");
        check(!DebugScreenCodec.isKnownClientOption(7), "opt 7 unknown");
        check(!DebugScreenCodec.isKnownClientOption(-1), "opt -1 unknown");
        check(!DebugScreenCodec.isKnownClientOption(99), "opt 99 unknown");
        for (int id = 1; id <= 4; id++) {
            check(DebugScreenCodec.isWritableClientOption(id), "writable client opt " + id);
        }
        check(!DebugScreenCodec.isWritableClientOption(DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES),
            "OPT_HIDE_LIGHTNING_FLASHES is read-only");
        check(!DebugScreenCodec.isWritableClientOption(0), "opt 0 not writable");
        check(!DebugScreenCodec.isWritableClientOption(6), "opt 6 not writable");
        check(!DebugScreenCodec.isWritableClientOption(-1), "opt -1 not writable");
        check(!DebugScreenCodec.isWritableClientOption(99), "opt 99 not writable");

        int[] ch = new int[4];
        check(DebugScreenCodec.parseSoundChannels("3/247 static + 1/8 streaming", ch), "parse sound");
        checkEq(3, ch[0], "u1");
        checkEq(247, ch[1], "m1");
        checkEq(1, ch[2], "u2");
        checkEq(8, ch[3], "m2");
        check(!DebugScreenCodec.parseSoundChannels("muted", ch), "reject bad sound");
        check(!DebugScreenCodec.parseSoundChannels("-1/10 static + 0/8 streaming", ch), "reject neg sound");

        byte[] mdk = new byte[DebugScreenCodec.DEBUG_KEY_MAILBOX_BYTES];
        check(DebugScreenCodec.encodeDebugKeyMailbox(mdk, 77, 16, InputDpiNormalizer.MOD_SHIFT), "encode MDK1");
        ByteBuffer bb = ByteBuffer.wrap(mdk).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDK1_MAGIC, bb.getInt(0), "MDK1 magic");
        checkEq(77, bb.getInt(8), "MDK1 key");
        checkEq(16, bb.getInt(12), "MDK1 scancode");
        checkEq(InputDpiNormalizer.MOD_SHIFT, bb.get(16) & 0xFF, "MDK1 mods");
        check(!DebugScreenCodec.encodeDebugKeyMailbox(mdk, -1, 0, 0), "MDK1 neg key rejected");
    }

    private static DebugScreenCodec.Telemetry sampleTelemetry() {
        DebugScreenCodec.Telemetry t = new DebugScreenCodec.Telemetry();
        t.flags = DebugScreenCodec.MDT1_IN_LEVEL | DebugScreenCodec.MDT1_HAS_CAMERA
            | DebugScreenCodec.MDT1_HAS_VEHICLE | DebugScreenCodec.MDT1_SMART_CULL
            | DebugScreenCodec.MDT1_HAS_SERVER_CHUNK | DebugScreenCodec.MDT1_HAS_LOCAL_DIFFICULTY
            | DebugScreenCodec.MDT1_HAS_SPAWN_STATE | DebugScreenCodec.MDT1_HAS_SOUND_CHANNELS
            | DebugScreenCodec.MDT1_INSIDE_BUILD_HEIGHT | DebugScreenCodec.MDT1_VSYNC;
        t.fps = 144;
        t.fpsLimit = 260;
        t.cloudStatus = 2;
        t.graphicsPresetOrd = 1;
        t.slimeChunk = DebugScreenCodec.SLIME_YES;
        t.camX = 1234.5; t.camY = 64.0; t.camZ = -987.25;
        t.vehX = 1230.0; t.vehY = 63.0; t.vehZ = -980.0;
        t.camYaw = 45.0f; t.camPitch = -12.5f;
        t.chunkRelX = 2; t.chunkRelY = 0; t.chunkRelZ = 4;
        t.clientChunksMax = 729; t.clientChunksLoaded = 441;
        t.serverChunksLoaded = 500; t.forceloadedChunks = 4; t.spawnableChunks = 289;
        t.rawBrightness = 15; t.clientSkyLight = 15; t.clientBlockLight = 7;
        t.serverSkyLight = 15; t.serverBlockLight = 7;
        t.clientHeightmapMask = 0x3A; t.serverHeightmapMask = 0x3A;
        t.clientHeightmaps[1] = 64; t.serverHeightmaps[1] = 64;
        t.localDifficulty = 2.25f; t.clampedDifficulty = 0.125f;
        t.overworldClockTime = 6000L;
        t.renderedEntities = 12; t.totalEntities = 40;
        t.mobCounts[0] = 9; t.mobCounts[1] = 5;
        t.soundStaticUsed = 2; t.soundStaticMax = 247; t.soundStreamUsed = 1; t.soundStreamMax = 8;
        t.mood = 0.42f;
        t.memMax = 4096L; t.memTotal = 2048L; t.memFree = 1024L; t.gcCount = 7L; t.allocRateBps = 512L;
        t.windowW = 1280; t.windowH = 720; t.gpuUtilPct = 33.5;
        t.clockYear = 2026; t.clockMonth = 12; t.clockDay = 25;
        t.clockHour = 11; t.clockMinute = 30; t.clockSecond = 15; t.clockDayOfWeek = 5; t.clockMillis = 123;
        t.mcVersion = "26.4.1"; t.launchedVersion = "26.4.1"; t.clientBrand = "vanilla";
        t.graphicsPreset = "fancy"; t.postEffects = "minecraft:blur"; t.serverBrand = "vanilla";
        t.dimensionId = "minecraft:overworld"; t.biomeId = "minecraft:plains"; t.particles = "10";
        t.javaVersion = "25"; t.cpuInfo = "16x CPU"; t.gpuVendor = "NVIDIA"; t.gpuName = "GPU";
        t.graphicsApi = "Vulkan"; t.gpuDriver = "570.0";
        return t;
    }

    private static void testTelemetryAndRedaction() {
        byte[] out = new byte[DebugScreenCodec.MDT1_MAX_BYTES];
        // 1. Full (not reduced, hasWorldRead=true)
        int nFull = DebugScreenCodec.encodeTelemetry(sampleTelemetry(), false, true, out, out.length);
        check(nFull > DebugScreenCodec.MDT1_FIXED_BYTES, "full MDT1 encoded");
        ByteBuffer bf = ByteBuffer.wrap(out, 0, nFull).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDT1_MAGIC, bf.getInt(0), "magic");
        checkEq(DebugScreenCodec.MDT1_FIXED_BYTES, bf.getShort(6) & 0xFFFF, "fixed bytes");
        check(bf.getDouble(56) == 1234.5, "full camX");
        checkEq(DebugScreenCodec.SLIME_YES, bf.get(30) & 0xFF, "full slime");
        checkEq(2026, bf.getInt(360), "clock year");
        checkEq(123, bf.getShort(370) & 0xFFFF, "clock millis");

        // 2. Strict reducedDebugInfo redaction
        int nRed = DebugScreenCodec.encodeTelemetry(sampleTelemetry(), true, true, out, out.length);
        check(nRed > DebugScreenCodec.MDT1_FIXED_BYTES, "reduced MDT1 encoded");
        ByteBuffer br = ByteBuffer.wrap(out, 0, nRed).order(ByteOrder.LITTLE_ENDIAN);
        int rFlags = br.getInt(8);
        check((rFlags & DebugScreenCodec.MDT1_REDUCED_DEBUG) != 0, "REDUCED_DEBUG set");
        check((rFlags & (DebugScreenCodec.MDT1_HAS_VEHICLE | DebugScreenCodec.MDT1_SMART_CULL
            | DebugScreenCodec.MDT1_HAS_SERVER_CHUNK | DebugScreenCodec.MDT1_HAS_LOCAL_DIFFICULTY
            | DebugScreenCodec.MDT1_HAS_SPAWN_STATE | DebugScreenCodec.MDT1_HAS_SOUND_CHANNELS)) == 0,
            "sensitive flags cleared");
        checkEq(144, br.getInt(12), "fps preserved");
        checkEq(0, br.get(28) & 0xFF, "clouds redacted");
        checkEq(0, br.get(29) & 0xFF, "graphics preset ord redacted");
        checkEq(DebugScreenCodec.SLIME_UNKNOWN, br.get(30) & 0xFF, "slime redacted");
        check(br.getDouble(56) == 0.0 && br.getDouble(64) == 0.0 && br.getDouble(72) == 0.0, "cam xyz redacted");
        check(br.getDouble(80) == 0.0 && br.getDouble(88) == 0.0 && br.getDouble(96) == 0.0, "veh xyz redacted");
        check(br.getFloat(104) == 0.0f && br.getFloat(108) == 0.0f, "yaw/pitch redacted");
        checkEq(2, br.get(112) & 0xFF, "chunkRelX kept");
        checkEq(0, br.get(113) & 0xFF, "chunkRelY kept");
        checkEq(4, br.get(114) & 0xFF, "chunkRelZ kept");
        for (int off = 132; off <= 168; off += 4) {
            checkEq(0, br.getInt(off), "chunks/light redacted @" + off);
        }
        checkEq(0, br.get(172) & 0xFF, "client hm mask redacted");
        checkEq(0, br.get(173) & 0xFF, "server hm mask redacted");
        checkEq(0, br.getInt(180), "client hm[1] redacted");
        checkEq(0, br.getInt(204), "server hm[1] redacted");
        check(br.getFloat(224) == 0.0f && br.getFloat(228) == 0.0f, "difficulty redacted");
        checkEq(0L, br.getLong(232), "overworldClockTime redacted");
        checkEq(0, br.getInt(248), "mobCounts[0] redacted");
        checkEq(0, br.getInt(280), "sound static redacted");
        check(br.getFloat(296) == 0.0f, "mood redacted");
        checkEq(4096L, br.getLong(304), "memMax preserved");
        br.position(DebugScreenCodec.MDT1_FIXED_BYTES);
        String[] rs = new String[15];
        for (int i = 0; i < 15; i++) rs[i] = readStr16(br);
        check("26.4.1".equals(rs[0]), "mcVersion preserved");
        check(rs[3].isEmpty(), "graphicsPreset redacted");
        check(rs[4].isEmpty(), "postEffects redacted");
        check(rs[6].isEmpty(), "dimensionId redacted");
        check(rs[7].isEmpty(), "biomeId redacted");
        check("Vulkan".equals(rs[13]), "graphicsApi preserved");

        // 3. !hasWorldRead redaction also clears chunkRel and entity counts
        int nNoWr = DebugScreenCodec.encodeTelemetry(sampleTelemetry(), false, false, out, out.length);
        ByteBuffer bw = ByteBuffer.wrap(out, 0, nNoWr).order(ByteOrder.LITTLE_ENDIAN);
        check((bw.getInt(8) & DebugScreenCodec.MDT1_WORLD_REDACTED) != 0, "WORLD_REDACTED set");
        checkEq(0, bw.get(112) & 0xFF, "chunkRelX cleared without WorldRead");
        checkEq(0, bw.getInt(244), "totalEntities cleared without WorldRead");
        check(bw.getDouble(56) == 0.0, "camX cleared without WorldRead");
    }

    private static void testEntriesSnapshot() {
        List<DebugScreenCodec.EntryGroup> list = new ArrayList<>();
        list.add(new DebugScreenCodec.EntryGroup(
            DebugScreenCodec.SIDE_LEFT, 0, "appleskin:food_stats", "Food Stats",
            List.of(), List.of(new DebugScreenCodec.Fact("Hunger", "20"))));
        list.add(new DebugScreenCodec.EntryGroup(
            DebugScreenCodec.SIDE_RIGHT, DebugScreenCodec.REC_ALLOWED_IN_REDUCED, "demo:safe", "Safe",
            List.of("ok"), List.of()));
        byte[] out = new byte[DebugScreenCodec.MDE1_MAX_BYTES];
        int n1 = DebugScreenCodec.encodeEntriesSnapshot(list, false, out, out.length);
        ByteBuffer b1 = ByteBuffer.wrap(out, 0, n1).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDE1_MAGIC, b1.getInt(0), "MDE1 magic");
        checkEq(2, b1.getInt(8), "both entries when not reduced");

        int n2 = DebugScreenCodec.encodeEntriesSnapshot(list, true, out, out.length);
        ByteBuffer b2 = ByteBuffer.wrap(out, 0, n2).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDE1_HDR_REDUCED_DEBUG, b2.getShort(6) & 0xFFFF, "MDE1 reduced flag");
        checkEq(1, b2.getInt(8), "only ALLOWED_IN_REDUCED kept");
    }

    private static void testTargetAndRedaction() {
        DebugScreenCodec.TargetState blk = new DebugScreenCodec.TargetState(
            1, 63, -2, "minecraft:grass_block",
            List.of(new DebugScreenCodec.StateProp("snowy", "false", DebugScreenCodec.PROP_FALSE)),
            List.of("minecraft:dirt", "minecraft:mineable/shovel"));
        DebugScreenCodec.TargetEntity ent = new DebugScreenCodec.TargetEntity("minecraft:cow", List.of());
        byte[] out = new byte[DebugScreenCodec.MDG1_MAX_BYTES];
        // Strict invariant: returns 0 under reducedDebugInfo!
        checkEq(0, DebugScreenCodec.encodeTarget(true, blk, null, ent, out, out.length), "MDG1 empty under reduced");
        checkEq(0, DebugScreenCodec.encodeTarget(false, null, null, null, out, out.length), "MDG1 empty when miss");
        int n = DebugScreenCodec.encodeTarget(false, blk, null, ent, out, out.length);
        check(n > 8, "MDG1 encoded");
        ByteBuffer bb = ByteBuffer.wrap(out, 0, n).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDG1_MAGIC, bb.getInt(0), "MDG1 magic");
        checkEq(DebugScreenCodec.MDG1_HAS_BLOCK | DebugScreenCodec.MDG1_HAS_ENTITY, bb.getShort(6) & 0xFFFF, "MDG1 flags");
    }

    private static void testChatInputCodec() {
        checkEq(213, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, "SYNC_OP_CHAT_INPUT_GET");
        checkEq(214, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, "SYNC_OP_CHAT_INPUT_SET");
        checkEq(256, HudBridgeCodec.CHAT_INPUT_MAX_CHARS, "CHAT_INPUT_MAX_CHARS");
        checkEq(768, HudBridgeCodec.CHAT_INPUT_MAX_BYTES, "CHAT_INPUT_MAX_BYTES");
        checkEq(12, HudBridgeCodec.CHAT_INPUT_HDR_BYTES, "CHAT_INPUT_HDR_BYTES");
        checkEq(780, HudBridgeCodec.CHAT_INPUT_MAX_WIRE_BYTES, "CHAT_INPUT_MAX_WIRE_BYTES");

        // Validation: ASCII, BMP 3-byte, surrogate pairs, disallowed chars, unpaired surrogates.
        check(HudBridgeCodec.isValidChatInput(""), "empty valid");
        check(HudBridgeCodec.isValidChatInput("a".repeat(256)), "256 ascii valid");
        check(!HudBridgeCodec.isValidChatInput("a".repeat(257)), "257 ascii rejected");
        String bmp256 = "\u4E2D".repeat(256);
        check(HudBridgeCodec.isValidChatInput(bmp256), "256 bmp valid");
        check(!HudBridgeCodec.isValidChatInput(bmp256 + "a"), "257 bmp rejected");
        String emoji128 = "\uD83D\uDE00".repeat(128);
        check(HudBridgeCodec.isValidChatInput(emoji128), "128 emoji (256 utf16) valid");
        check(!HudBridgeCodec.isValidChatInput(emoji128 + "!"), "128 emoji + 1 rejected");
        check(!HudBridgeCodec.isValidChatInput(null), "null rejected");
        check(!HudBridgeCodec.isValidChatInput("a\nb"), "newline rejected");
        check(!HudBridgeCodec.isValidChatInput("a\rb"), "cr rejected");
        check(!HudBridgeCodec.isValidChatInput("a\tb"), "tab rejected");
        check(!HudBridgeCodec.isValidChatInput("a\0b"), "nul rejected");
        check(!HudBridgeCodec.isValidChatInput("a\u007Fb"), "del rejected");
        check(!HudBridgeCodec.isValidChatInput("a\u00A7b"), "section sign rejected");
        check(!HudBridgeCodec.isValidChatInput("a\uD83Db"), "lone high surrogate rejected");
        check(!HudBridgeCodec.isValidChatInput("a\uDE00b"), "lone low surrogate rejected");

        byte[] badUtf8 = new byte[] { (byte) 0xC3, (byte) 0x28 };
        check(HudBridgeCodec.decodeChatInputText(badUtf8, 0, badUtf8.length) == null, "malformed utf8 rejected");
        byte[] bmpBytes = bmp256.getBytes(StandardCharsets.UTF_8);
        checkEq(768, bmpBytes.length, "bmp256 768 bytes");
        check(bmp256.equals(HudBridgeCodec.decodeChatInputText(bmpBytes, 0, bmpBytes.length)), "bmp256 decode");
        check(HudBridgeCodec.decodeChatInputText(new byte[769], 0, 769) == null, "769 bytes rejected");

        // UTF-16 <-> UTF-8 cursor conversions on "a" + U+00E9 + U+4E2D + U+1F600 + "z".
        // UTF-16 indices: a=0, e=1, cjk=2, hi=3, lo=4, z=5, end=6
        // UTF-8 offsets:  a=0, e=1..3, cjk=3..6, emoji=6..10, z=10..11, end=11
        String mixed = "a\u00E9\u4E2D\uD83D\uDE00z";
        byte[] mb = mixed.getBytes(StandardCharsets.UTF_8);
        checkEq(11, mb.length, "mixed utf8 len");
        checkEq(0, HudBridgeCodec.utf16ToUtf8Cursor(mixed, -5), "u16 -5 -> 0");
        checkEq(0, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 0), "u16 0 -> 0");
        checkEq(1, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 1), "u16 1 -> 1");
        checkEq(3, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 2), "u16 2 -> 3");
        checkEq(6, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 3), "u16 3 -> 6");
        checkEq(6, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 4), "u16 4 mid-surrogate -> 6");
        checkEq(10, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 5), "u16 5 -> 10");
        checkEq(11, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 6), "u16 6 -> 11");
        checkEq(11, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 99), "u16 99 -> 11");

        checkEq(0, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 0L), "u8 0 -> 0");
        checkEq(1, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 1L), "u8 1 -> 1");
        checkEq(1, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 2L), "u8 2 mid -> 1");
        checkEq(2, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 3L), "u8 3 -> 2");
        checkEq(2, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 5L), "u8 5 mid -> 2");
        checkEq(3, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 6L), "u8 6 -> 3");
        checkEq(3, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 9L), "u8 9 mid -> 3");
        checkEq(5, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 10L), "u8 10 -> 5");
        checkEq(6, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 11L), "u8 11 -> 6");
        checkEq(6, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 0xFFFF_FFFFL), "u8 max -> 6");

        // Wire encoding.
        byte[] out = new byte[HudBridgeCodec.CHAT_INPUT_MAX_WIRE_BYTES];
        checkEq(-1, HudBridgeCodec.encodeChatInput(out, 11, false, null, 0), "short closed buf");
        checkEq(12, HudBridgeCodec.encodeChatInput(out, out.length, false, "x", 1), "closed len");
        checkEq(0, out[0], "closed present=0");
        checkEq(23, HudBridgeCodec.encodeChatInput(out, out.length, true, mixed, 4), "open mixed len");
        ByteBuffer bb = ByteBuffer.wrap(out, 0, 23).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(1, out[0], "open present=1");
        checkEq(0, out[1] | out[2] | out[3], "open pad=0");
        checkEq(6, bb.getInt(4), "open cursor=6");
        checkEq(11, bb.getInt(8), "open text_len=11");
        check(mixed.equals(new String(out, 12, 11, StandardCharsets.UTF_8)), "open text");
        checkEq(-1, HudBridgeCodec.encodeChatInput(out, 22, true, mixed, 4), "short open buf");
        checkEq(12, HudBridgeCodec.encodeChatInput(out, out.length, true, "a\uD83D", 1), "unpaired surrogate -> closed");
        checkEq(0, out[0], "unpaired surrogate present=0");
        checkEq(12, HudBridgeCodec.encodeChatInput(out, out.length, true, "a".repeat(257), 0), "over 256 -> closed");
        checkEq(0, out[0], "over 256 present=0");
        checkEq(780, HudBridgeCodec.encodeChatInput(out, out.length, true, bmp256, 256), "max 780 B");
    }

    private static void testHideLinePrefixes() {
        checkEq(215, DebugScreenCodec.SYNC_OP_DEBUG_HIDE_LINES, "SYNC_OP_DEBUG_HIDE_LINES");
        checkEq(216, DebugScreenCodec.SYNC_OP_OPEN_CHAT, "SYNC_OP_OPEN_CHAT");
        checkEq(217, DebugScreenCodec.SYNC_OP_SET_SCREEN_OFFSET, "SYNC_OP_SET_SCREEN_OFFSET");
        checkEq(12, DebugScreenCodec.SCREEN_OFFSET_SYNC_BYTES, "SCREEN_OFFSET_SYNC_BYTES");
        checkEq(1024, DebugScreenCodec.SCREEN_OFFSET_MAX_MOD_SLOTS, "SCREEN_OFFSET_MAX_MOD_SLOTS");
        check(DebugScreenCodec.clampScreenOffset(9999.0f) == 4096.0f, "clamp +4096");
        check(DebugScreenCodec.clampScreenOffset(-9999.0f) == -4096.0f, "clamp -4096");
        checkEq(0, Float.floatToRawIntBits(DebugScreenCodec.clampScreenOffset(-0.0f)), "fold -0.0");
        check(DebugScreenCodec.clampScreenOffsetSum(5000.0) == 4096.0f, "clamp sum +4096");
        check(DebugScreenCodec.clampScreenOffsetSum(-5000.0) == -4096.0f, "clamp sum -4096");
        checkEq(218, DebugScreenCodec.SYNC_OP_CLIPBOARD_SET_SCREENSHOT, "SYNC_OP_CLIPBOARD_SET_SCREENSHOT");
        checkEq(219, DebugScreenCodec.SYNC_OP_CHAT_HISTORY_GET, "SYNC_OP_CHAT_HISTORY_GET");
        checkEq(220, DebugScreenCodec.SYNC_OP_CHAT_HISTORY_ADD, "SYNC_OP_CHAT_HISTORY_ADD");
        checkEq(222, DebugScreenCodec.SYNC_OP_SET_CHAT_HISTORY_LIMIT, "SYNC_OP_SET_CHAT_HISTORY_LIMIT");
        checkEq(223, DebugScreenCodec.SYNC_OP_SET_CHAT_KEEP, "SYNC_OP_SET_CHAT_KEEP");
        check(DebugScreenCodec.isValidChatKeepFlags(0) && DebugScreenCodec.isValidChatKeepFlags(3), "keep flags 0..3 valid");
        check(!DebugScreenCodec.isValidChatKeepFlags(4) && !DebugScreenCodec.isValidChatKeepFlags(-1), "keep flags unknown invalid");
        check(DebugScreenCodec.isValidChatHistoryLimit(0), "limit 0 valid");
        check(!DebugScreenCodec.isValidChatHistoryLimit(1), "limit 1 invalid");
        check(!DebugScreenCodec.isValidChatHistoryLimit(99), "limit 99 invalid");
        check(DebugScreenCodec.isValidChatHistoryLimit(100), "limit 100 valid");
        check(DebugScreenCodec.isValidChatHistoryLimit(16_384), "limit 16384 valid");
        check(!DebugScreenCodec.isValidChatHistoryLimit(16_385), "limit 16385 invalid");
        check(!DebugScreenCodec.isValidChatHistoryLimit(-1), "limit -1 invalid");
        checkEq(221, DebugScreenCodec.SYNC_OP_EDITOR_INSERT, "SYNC_OP_EDITOR_INSERT");
        checkEq(224, DebugScreenCodec.SYNC_OP_SET_HEART_BLINK, "SYNC_OP_SET_HEART_BLINK");
        checkEq(5, DebugScreenCodec.HEART_BLINK_SYNC_BYTES, "HEART_BLINK_SYNC_BYTES");
        checkEq(226, DebugScreenCodec.SYNC_OP_CONTEXTUAL_BAR, "SYNC_OP_CONTEXTUAL_BAR");
        checkEq(227, DebugScreenCodec.SYNC_OP_CHAT_LINE_DECORATE, "SYNC_OP_CHAT_LINE_DECORATE");
        checkEq(228, DebugScreenCodec.SYNC_OP_CHAT_LINE_HIDE, "SYNC_OP_CHAT_LINE_HIDE");
        checkEq(229, DebugScreenCodec.SYNC_OP_SET_TOAST_SUPPRESS, "SYNC_OP_SET_TOAST_SUPPRESS");
        checkEq(230, DebugScreenCodec.SYNC_OP_SCREEN_BUTTON_HIDE, "SYNC_OP_SCREEN_BUTTON_HIDE");
        checkEq(12, DebugScreenCodec.SCREEN_BUTTON_HIDE_SYNC_BYTES, "SCREEN_BUTTON_HIDE_SYNC_BYTES");
        checkEq(231, DebugScreenCodec.SYNC_OP_SET_CREATE_WORLD_SEED, "SYNC_OP_SET_CREATE_WORLD_SEED");
        check(DebugScreenCodec.isDebugSyncOp(231), "i2212: 231 in debug sync range");
        checkEq(232, DebugScreenCodec.SYNC_OP_GAMEPAD_STATE_GET, "SYNC_OP_GAMEPAD_STATE_GET");
        check(DebugScreenCodec.isDebugSyncOp(232), "i3418: 232 in debug sync range");
        check(!DebugScreenCodec.isDebugSyncOp(233), "i3418: 233 outside debug sync range");
        checkEq(4, DebugScreenCodec.GAMEPAD_MAX_SLOTS, "GAMEPAD_MAX_SLOTS");
        checkEq(4, DebugScreenCodec.GAMEPAD_STATE_REQ_BYTES, "GAMEPAD_STATE_REQ_BYTES");
        checkEq(32, DebugScreenCodec.GAMEPAD_STATE_WIRE_BYTES, "GAMEPAD_STATE_WIRE_BYTES");
        checkEq(26, DebugScreenCodec.GAMEPAD_BUTTON_COUNT, "GAMEPAD_BUTTON_COUNT");
        checkEq(0x03FF_FFFF, DebugScreenCodec.GAMEPAD_BUTTON_MASK, "GAMEPAD_BUTTON_MASK");
        check(DebugScreenCodec.normalizeGamepadStick(Short.MIN_VALUE) == -1.0f, "i3418: stick -32768 -> -1");
        check(DebugScreenCodec.normalizeGamepadStick((short) 0) == 0.0f, "i3418: stick 0 -> 0");
        check(DebugScreenCodec.normalizeGamepadStick(Short.MAX_VALUE) == 1.0f, "i3418: stick 32767 -> 1");
        check(DebugScreenCodec.normalizeGamepadTrigger((short) -100) == 0.0f, "i3418: trigger neg -> 0");
        check(DebugScreenCodec.normalizeGamepadTrigger((short) 0) == 0.0f, "i3418: trigger 0 -> 0");
        check(DebugScreenCodec.normalizeGamepadTrigger(Short.MAX_VALUE) == 1.0f, "i3418: trigger 32767 -> 1");
        {
            byte[] gp = new byte[32];
            checkEq(-1, DebugScreenCodec.encodeGamepadDisconnected(null, 32), "i3418: null out");
            checkEq(-1, DebugScreenCodec.encodeGamepadDisconnected(gp, 31), "i3418: short out");
            checkEq(32, DebugScreenCodec.encodeGamepadState(
                gp, 32, true, 0xFFFF_FFFF, -2.0f, Float.NaN, 0.5f, -0.0f, -0.5f, 2.5f), "i3418: encode ok");
            checkEq(1, gp[0] & 0xFF, "i3418: connected=1");
            checkEq(0, gp[1] | gp[2] | gp[3], "i3418: pad=0");
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(gp).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            checkEq(0x03FF_FFFF, bb.getInt(4), "i3418: buttons masked");
            check(bb.getFloat(8) == -1.0f, "i3418: lx clamped -1");
            check(bb.getFloat(12) == 0.0f, "i3418: ly NaN -> 0");
            check(bb.getFloat(16) == 0.5f, "i3418: rx 0.5");
            checkEq(0, bb.getInt(20), "i3418: ry -0.0 -> +0.0");
            check(bb.getFloat(24) == 0.0f, "i3418: lt clamped 0");
            check(bb.getFloat(28) == 1.0f, "i3418: rt clamped 1");
            checkEq(32, DebugScreenCodec.encodeGamepadState(
                gp, 32, false, 7, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f), "i3418: encode disconnected");
            for (int i = 0; i < 32; i++) {
                checkEq(0, gp[i] & 0xFF, "i3418: disconnected byte " + i + " zero");
            }
        }
        checkEq(8, DebugScreenCodec.SET_CREATE_WORLD_SEED_SYNC_BYTES, "SET_CREATE_WORLD_SEED_SYNC_BYTES");
        checkEq(0, DebugScreenCodec.CREATE_WORLD_SEED_UNAVAILABLE, "i2212: UNAVAILABLE=0");
        checkEq(1, DebugScreenCodec.CREATE_WORLD_SEED_APPLIED, "i2212: APPLIED=1");
        checkEq(2, DebugScreenCodec.CREATE_WORLD_SEED_ALREADY_SET, "i2212: ALREADY_SET=2");
        checkEq(3, DebugScreenCodec.CREATE_WORLD_SEED_WRONG_PARENT, "i2212: WRONG_PARENT=3");
        {
            String[] box = { "" };
            String[] uiState = { "" };
            java.util.function.Consumer<String> set = v -> { box[0] = v; uiState[0] = v; };
            checkEq(DebugScreenCodec.CREATE_WORLD_SEED_APPLIED,
                DebugScreenCodec.applyCreateWorldSeedIfEmpty(box[0], uiState[0], -2295477193889152579L, set),
                "i2212: empty -> APPLIED");
            check("-2295477193889152579".equals(box[0]) && "-2295477193889152579".equals(uiState[0]),
                "i2212: canonical negative seed set on both box and uiState");
            box[0] = "845123"; uiState[0] = "845123";
            checkEq(DebugScreenCodec.CREATE_WORLD_SEED_ALREADY_SET,
                DebugScreenCodec.applyCreateWorldSeedIfEmpty(box[0], uiState[0], -1799L, set),
                "i2212: pre-entered -> ALREADY_SET");
            check("845123".equals(box[0]) && "845123".equals(uiState[0]), "i2212: 845123 untouched");
            box[0] = ""; uiState[0] = "845123";
            checkEq(DebugScreenCodec.CREATE_WORLD_SEED_ALREADY_SET,
                DebugScreenCodec.applyCreateWorldSeedIfEmpty(box[0], uiState[0], -1799L, set),
                "i2212: non-empty uiState -> ALREADY_SET");
            box[0] = "   "; uiState[0] = "  ";
            checkEq(DebugScreenCodec.CREATE_WORLD_SEED_APPLIED,
                DebugScreenCodec.applyCreateWorldSeedIfEmpty(box[0], uiState[0], Long.MIN_VALUE, set),
                "i2212: whitespace-only -> APPLIED");
            check("-9223372036854775808".equals(box[0]), "i2212: Long.MIN_VALUE canonical");
            checkEq(DebugScreenCodec.CREATE_WORLD_SEED_UNAVAILABLE,
                DebugScreenCodec.applyCreateWorldSeedIfEmpty("", "", 1L, null),
                "i2212: null setter -> UNAVAILABLE");
        }
        check(DebugScreenCodec.isValidScreenButtonFlags(0) && DebugScreenCodec.isValidScreenButtonFlags(1), "i1758: valid flags");
        check(!DebugScreenCodec.isValidScreenButtonFlags(2), "i1758: invalid flags");
        for (String pk : new String[] { "menu.quit", "menu.returnToGame", "menu.returnToMenu", "menu.disconnect", "menu.savingLevel", "menu.options", "menu.mods", "marrow.menu.mods", "title.credits" }) {
            check(DebugScreenCodec.isProtectedScreenButtonKey(pk), "i1758: protected " + pk);
        }
        for (String ok : new String[] { "menu.online", "menu.sendFeedback", "menu.reportBugs", "menu.other_players", "menu.shareToLan", "options.worldOptions.button" }) {
            check(!DebugScreenCodec.isProtectedScreenButtonKey(ok), "i1758: allowed " + ok);
        }
        checkEq(8, DebugScreenCodec.TOAST_SUPPRESS_SYNC_BYTES, "TOAST_SUPPRESS_SYNC_BYTES");
        checkEq(0x3F, DebugScreenCodec.TOAST_SUPPRESS_VALID_MASK, "TOAST_SUPPRESS_VALID_MASK");
        check(DebugScreenCodec.isValidToastSuppressMask(0) && DebugScreenCodec.isValidToastSuppressMask(0x3F), "i1757: valid mask");
        check(!DebugScreenCodec.isValidToastSuppressMask(0x40) && !DebugScreenCodec.isValidToastSuppressMask(-1), "i1757: invalid mask");
        check("".equals(DebugScreenCodec.decodeChatLineDecorAffix(new byte[0], 0, 0)), "i1713: empty ok");
        check(" (3)".equals(DebugScreenCodec.decodeChatLineDecorAffix(" (3)".getBytes(java.nio.charset.StandardCharsets.UTF_8), 0, 4)), "i1713: ascii ok");
        check(DebugScreenCodec.decodeChatLineDecorAffix(new byte[] { 'a', '\n' }, 0, 2) == null, "i1713: newline rejected");
        check(DebugScreenCodec.decodeChatLineDecorAffix(new byte[] { 0 }, 0, 1) == null, "i1713: NUL rejected");
        check(DebugScreenCodec.decodeChatLineDecorAffix(new byte[] { 0x7F }, 0, 1) == null, "i1713: DEL rejected");
        check(DebugScreenCodec.decodeChatLineDecorAffix(new byte[] { (byte) 0xC2, (byte) 0x85 }, 0, 2) == null, "i1713: C1 rejected");
        check(DebugScreenCodec.decodeChatLineDecorAffix(new byte[] { (byte) 0xC2, (byte) 0xA7 }, 0, 2) == null, "i1713: section sign rejected");
        check(DebugScreenCodec.decodeChatLineDecorAffix(new byte[] { (byte) 0xFF }, 0, 1) == null, "i1713: bad utf8 rejected");
        byte[] over129 = new byte[129]; java.util.Arrays.fill(over129, (byte) 'x');
        check(DebugScreenCodec.decodeChatLineDecorAffix(over129, 0, 129) == null, "i1713: >128 rejected");
        check(DebugScreenCodec.decodeChatLineDecorAffix(over129, 0, 128) != null, "i1713: 128 ok");
        checkEq(0, HudPhaseCodec.HUD_BAR_NONE, "HUD_BAR_NONE");
        checkEq(1, HudPhaseCodec.HUD_BAR_EXPERIENCE, "HUD_BAR_EXPERIENCE");
        checkEq(2, HudPhaseCodec.HUD_BAR_LOCATOR, "HUD_BAR_LOCATOR");
        checkEq(3, HudPhaseCodec.HUD_BAR_JUMP, "HUD_BAR_JUMP");
        check(HudPhaseCodec.isValidContextualBar(0) && HudPhaseCodec.isValidContextualBar(3), "contextual bar valid");
        check(!HudPhaseCodec.isValidContextualBar(-1) && !HudPhaseCodec.isValidContextualBar(4), "contextual bar invalid");
        checkEq(225, DebugScreenCodec.SYNC_OP_SET_CHAT_LINE_STYLE, "SYNC_OP_SET_CHAT_LINE_STYLE");
        checkEq(12, DebugScreenCodec.CHAT_LINE_STYLE_SYNC_BYTES, "CHAT_LINE_STYLE_SYNC_BYTES");
        check(DebugScreenCodec.isValidChatLineStyle(0, 0) && DebugScreenCodec.isValidChatLineStyle(2000, 1), "chat line style valid");
        check(!DebugScreenCodec.isValidChatLineStyle(-1, 0) && !DebugScreenCodec.isValidChatLineStyle(2001, 0) && !DebugScreenCodec.isValidChatLineStyle(0, 2), "chat line style invalid");
        checkEq(256, DebugScreenCodec.EDITOR_INSERT_MAX_BYTES, "EDITOR_INSERT_MAX_BYTES");
        byte[] star = "\u2605".getBytes(StandardCharsets.UTF_8);
        check("\u2605".equals(DebugScreenCodec.decodeEditorInsertText(star, 0, star.length, false)), "editor insert symbol");
        check(" ".equals(DebugScreenCodec.decodeEditorInsertText(new byte[] { ' ' }, 0, 1, false)), "editor insert space");
        check(DebugScreenCodec.decodeEditorInsertText(new byte[0], 0, 0, true) == null, "editor insert empty");
        check(DebugScreenCodec.decodeEditorInsertText("a".repeat(257).getBytes(StandardCharsets.UTF_8), 0, 257, true) == null, "editor insert >256");
        check("a\nb".equals(DebugScreenCodec.decodeEditorInsertText("a\nb".getBytes(StandardCharsets.UTF_8), 0, 3, true)), "editor insert nl allowed");
        check(DebugScreenCodec.decodeEditorInsertText("a\nb".getBytes(StandardCharsets.UTF_8), 0, 3, false) == null, "editor insert nl denied");
        check(DebugScreenCodec.decodeEditorInsertText("\n".repeat(14).getBytes(StandardCharsets.UTF_8), 0, 14, true) == null, "editor insert >14 lines");
        check(DebugScreenCodec.decodeEditorInsertText(new byte[] { 'a', 0, 'b' }, 0, 3, true) == null, "editor insert nul");
        check(DebugScreenCodec.decodeEditorInsertText(new byte[] { 'a', 0x7F }, 0, 2, true) == null, "editor insert del");
        check(DebugScreenCodec.decodeEditorInsertText(new byte[] { (byte) 0xC2, (byte) 0xA7 }, 0, 2, true) == null, "editor insert section");
        check(DebugScreenCodec.decodeEditorInsertText(new byte[] { (byte) 0xC3, 0x28 }, 0, 2, true) == null, "editor insert bad utf8");
        check("/home".equals(DebugScreenCodec.decodeChatHistoryAddLine("/home".getBytes(StandardCharsets.UTF_8), 0, 5)), "history add valid");
        check(DebugScreenCodec.decodeChatHistoryAddLine(new byte[0], 0, 0) == null, "history add empty");
        check(DebugScreenCodec.decodeChatHistoryAddLine("   ".getBytes(StandardCharsets.UTF_8), 0, 3) == null, "history add spaces");
        check(DebugScreenCodec.decodeChatHistoryAddLine("/".getBytes(StandardCharsets.UTF_8), 0, 1) == null, "history add bare slash");
        check(DebugScreenCodec.decodeChatHistoryAddLine("a\nb".getBytes(StandardCharsets.UTF_8), 0, 3) == null, "history add newline");
        check(DebugScreenCodec.decodeChatHistoryAddLine(new byte[] { (byte) 0xC2, (byte) 0xA7, 'a' }, 0, 3) == null, "history add section sign");
        check(DebugScreenCodec.decodeChatHistoryAddLine(new byte[] { (byte) 0xFF }, 0, 1) == null, "history add invalid utf8");
        check(DebugScreenCodec.decodeChatHistoryAddLine("a".repeat(257).getBytes(StandardCharsets.UTF_8), 0, 257) == null, "history add over 256");
        byte[] chBuf = new byte[16];
        checkEq(5, DebugScreenCodec.encodeChatHistoryReply(java.util.List.of("a\u00E9b"), 0L, chBuf, 6), "history reply utf8 boundary");
        checkEq(4, PlayerOpsCodec.le32(chBuf, 0), "history reply total=4");
        checkEq('a', chBuf[4], "history reply kept ascii");
        checkEq(128, DebugScreenCodec.DEBUG_HIDE_LINES_MAX_PER_SLOT, "max per slot");
        checkEq(128, DebugScreenCodec.DEBUG_HIDE_LINE_MAX_BYTES, "max line bytes");
        checkEq(4096, DebugScreenCodec.DEBUG_HIDE_LINES_MAX_TOTAL_BYTES, "max total bytes");
        checkEq(1024, DebugScreenCodec.DEBUG_HIDE_LINES_MAX_GLOBAL, "max global");
        String[] empty = DebugScreenCodec.parseHideLinePrefixes(new byte[0], 0, 0);
        check(empty != null && empty.length == 0, "empty clears");
        byte[] blanks = "\n\r\n\n".getBytes(StandardCharsets.UTF_8);
        String[] bp = DebugScreenCodec.parseHideLinePrefixes(blanks, 0, blanks.length);
        check(bp != null && bp.length == 0, "blank lines ignored");
        byte[] sample = "Debug charts:\r\n\nTo edit:\nDebug charts:\n".getBytes(StandardCharsets.UTF_8);
        String[] sp = DebugScreenCodec.parseHideLinePrefixes(sample, 0, sample.length);
        check(sp != null && sp.length == 2 && "Debug charts:".equals(sp[0]) && "To edit:".equals(sp[1]), "CRLF + dedup");
        StringBuilder sb128 = new StringBuilder();
        for (int i = 0; i < 128; i++) sb128.append("p").append(i).append('\n');
        byte[] b128 = sb128.toString().getBytes(StandardCharsets.UTF_8);
        String[] p128 = DebugScreenCodec.parseHideLinePrefixes(b128, 0, b128.length);
        check(p128 != null && p128.length == 128, "128 prefixes accepted");
        sb128.append("p128\n");
        byte[] b129 = sb128.toString().getBytes(StandardCharsets.UTF_8);
        check(DebugScreenCodec.parseHideLinePrefixes(b129, 0, b129.length) == null, "129 prefixes rejected");
        byte[] scopedOk = "minecraft:looking_at_fluid_state|\nminecraft:looking_at_fluid_state|Type\nminecraft:sub/a_1.0-b|x|y\n"
            .getBytes(StandardCharsets.UTF_8);
        String[] sc = DebugScreenCodec.parseHideLinePrefixes(scopedOk, 0, scopedOk.length);
        check(sc != null && sc.length == 3, "i1680: scoped rules accepted");
        for (String badId : new String[] { "|Type", "no_colon|", ":path|", "minecraft:|", "Minecraft:foo|", "minecraft:a:b|", "minecraft:bad space|Type", "mine/craft:foo|" }) {
            byte[] bb = badId.getBytes(StandardCharsets.UTF_8);
            check(DebugScreenCodec.parseHideLinePrefixes(bb, 0, bb.length) == null, "i1680: bad entry id rejected: " + badId);
        }
        byte[] l128 = "a".repeat(128).getBytes(StandardCharsets.UTF_8);
        check(DebugScreenCodec.parseHideLinePrefixes(l128, 0, l128.length) != null, "128 B line ok");
        byte[] l129 = "a".repeat(129).getBytes(StandardCharsets.UTF_8);
        check(DebugScreenCodec.parseHideLinePrefixes(l129, 0, l129.length) == null, "129 B line rejected");
        byte[] over4k = "\n".repeat(4097).getBytes(StandardCharsets.UTF_8);
        check(DebugScreenCodec.parseHideLinePrefixes(over4k, 0, over4k.length) == null, "4097 B rejected");
        check(DebugScreenCodec.parseHideLinePrefixes(new byte[] { (byte) 0xFF }, 0, 1) == null, "bad utf8");
        for (String bad : new String[] { "a\0b", "a\tb", "a\rb", "a\u007Fb", "a\u0085b" }) {
            byte[] bb = bad.getBytes(StandardCharsets.UTF_8);
            check(DebugScreenCodec.parseHideLinePrefixes(bb, 0, bb.length) == null, "control rejected");
        }
    }
}
