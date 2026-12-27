package com.marrow.hostcore;

import com.marrow.bridge.MarrowFoodDataAccess;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Unit tests for {@link ClassFileHooker#implementFieldAccessors}, {@link PlayerOpsCodec},
 * {@link PlayerInvSync#encodePlayerExtRecord}, {@link WorldMetaCodec} ops 11..14,
 * {@link McntDefs#parseCustomStats}, and {@link FfmNativeBackend#bindHostSyncCall}.
 */
public final class PlayerOpsTest {
    private PlayerOpsTest() {}

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static final class BytesLoader extends ClassLoader {
        BytesLoader(ClassLoader parent) {
            super(parent);
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    private static void testFieldAccessorInjection() throws Exception {
        String internal = "com/marrow/testgen/FakeFoodData";
        ClassDesc cd = ClassDesc.ofInternalName(internal);
        byte[] raw = ClassFile.of().build(cd, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("exhaustionLevel", ConstantDescs.CD_float, ClassFile.ACC_PRIVATE);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void);
                code.aload(0);
                code.loadConstant(1.25f);
                code.putfield(cd, "exhaustionLevel", ConstantDescs.CD_float);
                code.return_();
            });
            cb.withMethodBody("raw", MethodTypeDesc.ofDescriptor("()F"), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.getfield(cd, "exhaustionLevel", ConstantDescs.CD_float);
                code.freturn();
            });
        });

        List<ClassFileHooker.FieldAccessor> accs = List.of(
            new ClassFileHooker.FieldAccessor("exhaustionLevel", "F", "marrow$getExhaustion", "marrow$setExhaustion")
        );
        byte[] patched = ClassFileHooker.implementFieldAccessors(
            raw, Mc264Hooks.IFACE_FOOD_DATA_ACCESS, accs, ClassFileHooker.resolverFor(PlayerOpsTest.class.getClassLoader())
        );
        check(patched != null, "implementFieldAccessors returns patched bytes");
        List<VerifyError> errs = ClassFileHooker.verify(
            patched, ClassFileHooker.resolverFor(PlayerOpsTest.class.getClassLoader())
        );
        check(errs.isEmpty(), "patched FakeFoodData verifies cleanly: " + errs);

        // Idempotent second pass returns null.
        byte[] again = ClassFileHooker.implementFieldAccessors(
            patched, Mc264Hooks.IFACE_FOOD_DATA_ACCESS, accs, ClassFileHooker.resolverFor(PlayerOpsTest.class.getClassLoader())
        );
        check(again == null, "second implementFieldAccessors pass is a no-op");

        // Missing field fails loudly.
        boolean threw = false;
        try {
            ClassFileHooker.implementFieldAccessors(
                raw, Mc264Hooks.IFACE_FOOD_DATA_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor("nope", "F", "marrow$getExhaustion", null)),
                null
            );
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "missing field throws IllegalArgumentException");

        // Load and invoke through MarrowFoodDataAccess.
        BytesLoader loader = new BytesLoader(PlayerOpsTest.class.getClassLoader());
        Class<?> cls = loader.define("com.marrow.testgen.FakeFoodData", patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        check(inst instanceof MarrowFoodDataAccess, "implements MarrowFoodDataAccess");
        MarrowFoodDataAccess access = (MarrowFoodDataAccess) inst;
        check(access.marrow$getExhaustion() == 1.25f, "reads initial exhaustionLevel=1.25");
        access.marrow$setExhaustion(3.75f);
        check(access.marrow$getExhaustion() == 3.75f, "writes exhaustionLevel=3.75");
        float direct = (Float) cls.getMethod("raw").invoke(inst);
        check(direct == 3.75f, "underlying private field updated to 3.75");
    }

    private static void testCodecs() {
        byte[] buf = new byte[128];
        checkEq(0, PlayerInvSync.encodePlayerExtRecord(buf, 0, 0L, 1.0f, 1.62f, 2, 7), "reject eid=0");
        checkEq(24, PlayerInvSync.encodePlayerExtRecord(buf, 0, 0x1_0000_002AL, Float.NaN, -2.0f, 9, 0xFF), "encode ext");
        checkEq(0x1_0000_002AL, PlayerOpsCodec.le64(buf, 0), "ext eid");
        check(Float.intBitsToFloat(PlayerOpsCodec.le32(buf, 8)) == 0.0f, "ext NaN exhaustion sanitized");
        check(Float.intBitsToFloat(PlayerOpsCodec.le32(buf, 12)) == 0.0f, "ext negative eye sanitized");
        checkEq(4, buf[16] & 0xFF, "ext perm clamped to 4");
        checkEq(PlayerInvSync.PLAYER_EXT_FLAG_MASK, buf[17] & 0xFF, "ext flags masked");

        checkEq(32, PlayerOpsCodec.encodeContainerSlot(buf, 0, 5, 0xFFFF, 12, 0x1234L, 77, 3, 250), "encode slot");
        checkEq(5, PlayerOpsCodec.le16(buf, 0), "slot idx");
        checkEq(PlayerOpsCodec.CONTAINER_SLOT_FLAG_MASK, PlayerOpsCodec.le16(buf, 2), "slot flags masked");
        checkEq(12, PlayerOpsCodec.le32(buf, 4), "slot count");
        checkEq(0x1234L, PlayerOpsCodec.le64(buf, 8), "slot hash");
        checkEq(77, PlayerOpsCodec.le32(buf, 16), "slot meta_id");
        checkEq(3, PlayerOpsCodec.le32(buf, 20), "slot damage");
        checkEq(250, PlayerOpsCodec.le32(buf, 24), "slot max_damage");
        checkEq(0, PlayerOpsCodec.le32(buf, 28), "slot pad0");

        checkEq(32, PlayerOpsCodec.encodeContainerSlot(buf, 0, 9, 0x3F, 0, 0x1234L, 77, 3, 250), "encode empty slot");
        checkEq(9, PlayerOpsCodec.le16(buf, 0), "empty slot idx preserved");
        checkEq(0, PlayerOpsCodec.le64(buf, 8), "empty slot hash zeroed");
        checkEq(0, PlayerOpsCodec.le32(buf, 16), "empty slot meta zeroed");

        checkEq(36, PlayerOpsCodec.encodeDamageResponse(buf, 0, true, false, 2, 19, 20, 0xABCL, 1, 1, 42), "damage resp");
        checkEq(1, buf[0], "damage applied");
        checkEq(0, buf[1], "damage not broke");
        checkEq(2, PlayerOpsCodec.le16(buf, 2), "damage slot");
        checkEq(19, PlayerOpsCodec.le32(buf, 4), "damage remaining");
        checkEq(20, PlayerOpsCodec.le32(buf, 8), "damage max");
        checkEq(42, PlayerOpsCodec.le32(buf, 28), "damage meta");

        checkEq(16, WorldMetaCodec.encodeGameRulesHeader(buf, 0, -1, 2, WorldMetaCodec.GAME_RULES_FLAG_REPLACE), "gr hdr");
        checkEq(16, WorldMetaCodec.encodeGameRuleEntry(buf, 16, 0x111L, 99, WorldMetaCodec.GAME_RULE_KIND_BOOL), "gr bool");
        checkEq(1, PlayerOpsCodec.le32(buf, 24), "gr bool normalized to 1");
        checkEq(16, WorldMetaCodec.encodeGameRuleEntry(buf, 32, 0x222L, -7, WorldMetaCodec.GAME_RULE_KIND_INT), "gr int");
        checkEq(-7, PlayerOpsCodec.le32(buf, 40), "gr int preserved");
        checkEq(0, WorldMetaCodec.encodeGameRuleEntry(buf, 48, 0x333L, 0, 9), "gr bad kind rejected");
        checkEq(12, WorldMetaCodec.encodeGameRulesRemove(buf, 0, -1), "gr remove");
        checkEq(72, WorldMetaCodec.encodeDimBoundsSet(buf, 0, 0, 1, -100.0, -100.0, 100.0, 100.0, -64, 384, 0, 0, 16), "dim bounds");
        checkEq(0, WorldMetaCodec.encodeDimBoundsSet(buf, 0, 0, 0, Double.NaN, 0, 1, 1, -64, 384, 0, 0, 0), "dim bounds NaN");
        checkEq(24, WorldMetaCodec.encodeEnderChestRev(buf, 0, 42L, 3L), "ec rev");
        checkEq(0, WorldMetaCodec.encodeEnderChestRev(buf, 0, 0L, 3L), "ec rev eid=0");
    }

    private static byte[] buildMcntWithStats(String id1, long h1, int fmt1, String id2, long h2, int fmt2, int version, byte padByte) {
        byte[] b1 = id1.getBytes(StandardCharsets.UTF_8);
        byte[] b2 = id2.getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = b1.length + b2.length;
        int mcstOff = (poolOff + poolLen + 7) & ~7;
        int total = mcstOff + McntDefs.MCST_HEADER_BYTES + 2 * McntDefs.STRIDE_CUSTOM_STAT;
        byte[] raw = new byte[total];
        PlayerOpsCodec.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        PlayerOpsCodec.putLe32(raw, 4, 1);
        PlayerOpsCodec.putLe32(raw, 8, 1 | McntDefs.MCNT_FLAG_CUSTOM_STATS);
        PlayerOpsCodec.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        PlayerOpsCodec.putLe64(raw, 16, total);
        PlayerOpsCodec.putLe32(raw, 24, poolOff);
        PlayerOpsCodec.putLe32(raw, 28, poolLen);
        PlayerOpsCodec.putLe32(raw, McntDefs.MCNT_MCST_DIR_EXT_OFF, mcstOff);
        System.arraycopy(b1, 0, raw, poolOff, b1.length);
        System.arraycopy(b2, 0, raw, poolOff + b1.length, b2.length);
        PlayerOpsCodec.putLe32(raw, mcstOff, McntDefs.MCST_MAGIC);
        PlayerOpsCodec.putLe32(raw, mcstOff + 4, 2);
        PlayerOpsCodec.putLe32(raw, mcstOff + 8, McntDefs.STRIDE_CUSTOM_STAT);
        PlayerOpsCodec.putLe32(raw, mcstOff + 12, version);
        int r0 = mcstOff + McntDefs.MCST_HEADER_BYTES;
        PlayerOpsCodec.putLe64(raw, r0, h1);
        PlayerOpsCodec.putLe32(raw, r0 + 8, 0);
        PlayerOpsCodec.putLe32(raw, r0 + 12, b1.length);
        raw[r0 + 16] = (byte) fmt1;
        raw[r0 + 17] = padByte;
        int r1 = r0 + McntDefs.STRIDE_CUSTOM_STAT;
        PlayerOpsCodec.putLe64(raw, r1, h2);
        PlayerOpsCodec.putLe32(raw, r1 + 8, b1.length);
        PlayerOpsCodec.putLe32(raw, r1 + 12, b2.length);
        raw[r1 + 16] = (byte) fmt2;
        return raw;
    }

    private static void expectBadMcst(byte[] raw, String label) {
        boolean threw = false;
        try {
            McntDefs.parseCustomStats(raw);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "parseCustomStats rejects " + label);
    }

    private static void testMcstParser() {
        // Unsigned ordering: 10 < 0xFFFF_FFFF_FFFF_0000L.
        byte[] ok = buildMcntWithStats("demo:use_wand", 10L, McntDefs.STAT_FMT_DEFAULT,
            "demo:walked", 0xFFFF_FFFF_FFFF_0000L, McntDefs.STAT_FMT_DISTANCE, 1, (byte) 0);
        McntDefs.CustomStatDef[] defs = McntDefs.parseCustomStats(ok);
        checkEq(2, defs.length, "parsed 2 custom stats");
        check("demo:use_wand".equals(defs[0].id()) && defs[0].formatter() == McntDefs.STAT_FMT_DEFAULT, "stat 0");
        check("demo:walked".equals(defs[1].id()) && defs[1].formatter() == McntDefs.STAT_FMT_DISTANCE, "stat 1");

        expectBadMcst(buildMcntWithStats("a:b", 20L, 0, "a:c", 10L, 0, 1, (byte) 0), "unsorted");
        expectBadMcst(buildMcntWithStats("a:b", 10L, 0, "a:c", 10L, 0, 1, (byte) 0), "duplicate");
        expectBadMcst(buildMcntWithStats("a:b", 10L, 4, "a:c", 20L, 0, 1, (byte) 0), "bad formatter");
        expectBadMcst(buildMcntWithStats("a:b", 10L, 0, "a:c", 20L, 0, 2, (byte) 0), "bad version");
        expectBadMcst(buildMcntWithStats("a:b", 10L, 0, "a:c", 20L, 0, 1, (byte) 1), "non-zero pad");

        byte[] noFlag = new byte[ItemDef88.MCNT_HEADER_AND_DIR_BYTES];
        PlayerOpsCodec.putLe32(noFlag, 0, ItemDef88.MCNT_MAGIC);
        checkEq(0, McntDefs.parseCustomStats(noFlag).length, "absent MCST returns empty");
    }

    @SuppressWarnings("restricted")
    private static void testFfmSyncUpcall() throws Throwable {
        FfmNativeBackend ffm = new FfmNativeBackend();
        final MethodHandle[] callRef = new MethodHandle[1];
        long addr = ffm.bindHostSyncCall((op, in, inLen, out, outCap) -> {
            if (op == 99) {
                throw new RuntimeException("boom");
            }
            if (op == 77) {
                // Re-entrant call on same thread must fail closed with -1.
                try {
                    int nested = (int) callRef[0].invokeExact(1, 0L, 0, 0L, 0);
                    out[0] = (byte) (nested == -1 ? 1 : 0);
                    return 1;
                } catch (Throwable t) {
                    return -1;
                }
            }
            if (op == 1 && inLen == 4 && outCap >= 4) {
                int v = PlayerOpsCodec.le32(in, 0);
                PlayerOpsCodec.putLe32(out, 0, v + 5);
                return 4;
            }
            if (op == PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT
                && outCap >= PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES) {
                if (!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(in, inLen)) {
                    return -1;
                }
                int slen = PlayerOpsCodec.le32(in, 4);
                boolean ok = slen == 0
                    || (in[PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES] == '{'
                        && in[inLen - 1] == '}');
                PlayerOpsCodec.putLe64(out, 0, ok ? ((1L << 32) | Integer.toUnsignedLong(slen)) : 0L);
                return PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES;
            }
            return -1;
        });
        check(addr != 0L, "bindHostSyncCall returns non-zero stub address");
        FunctionDescriptor fd = FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT,
            ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT
        );
        MethodHandle down = Linker.nativeLinker().downcallHandle(MemorySegment.ofAddress(addr), fd);
        callRef[0] = down;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment inSeg = arena.allocate(16);
            MemorySegment outSeg = arena.allocate(16);
            inSeg.set(ValueLayout.JAVA_INT_UNALIGNED.withOrder(java.nio.ByteOrder.LITTLE_ENDIAN), 0, 37);
            int rc = (int) down.invokeExact(1, inSeg.address(), 4, outSeg.address(), 16);
            checkEq(4, rc, "upcall returns 4 bytes");
            int got = outSeg.get(ValueLayout.JAVA_INT_UNALIGNED.withOrder(java.nio.ByteOrder.LITTLE_ENDIAN), 0);
            checkEq(42, got, "upcall round-trip 37+5=42");

            int errRc = (int) down.invokeExact(99, 0L, 0, 0L, 0);
            checkEq(-1, errRc, "upcall catches exception and returns -1");

            int reRc = (int) down.invokeExact(77, 0L, 0, outSeg.address(), 16);
            checkEq(1, reRc, "re-entrant outer returns 1");
            checkEq(1, outSeg.get(ValueLayout.JAVA_BYTE, 0), "re-entrant inner rejected with -1");

            // Large SYNC_OP_SPAWN_ENTITY_NBT (32 KiB, exact 64 KiB, and 64 KiB + 1) through FFM heap-spill path.
            for (int slen : new int[] { 1024, PlayerOpsCodec.SNBT_MAX_BYTES, 32_768, CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES }) {
                byte[] req = makeSyncSpawnReq(slen, 0x1234_5678L, 1.5, 64.0, -2.5);
                MemorySegment bigIn = arena.allocate(req.length);
                MemorySegment.copy(req, 0, bigIn, ValueLayout.JAVA_BYTE, 0, req.length);
                int src = (int) down.invokeExact(
                    PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT, bigIn.address(), req.length, outSeg.address(), 8);
                checkEq(8, src, "ffm spawn_entity_nbt rc for slen=" + slen);
                long eid = outSeg.get(ValueLayout.JAVA_LONG_UNALIGNED.withOrder(java.nio.ByteOrder.LITTLE_ENDIAN), 0);
                checkEq((1L << 32) | slen, eid, "ffm spawn_entity_nbt live eid for slen=" + slen);
            }
            byte[] over = makeSyncSpawnReq(CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES + 1, 0x1234_5678L, 0.0, 64.0, 0.0);
            MemorySegment overIn = arena.allocate(over.length);
            MemorySegment.copy(over, 0, overIn, ValueLayout.JAVA_BYTE, 0, over.length);
            int overRc = (int) down.invokeExact(
                PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT, overIn.address(), over.length, outSeg.address(), 8);
            checkEq(-1, overRc, "ffm spawn_entity_nbt rejects 64 KiB + 1");

            checkEq(0L, ffm.bindHostSyncCall(null), "clearing handler returns 0");
            int afterClear = (int) down.invokeExact(1, inSeg.address(), 4, outSeg.address(), 16);
            checkEq(-1, afterClear, "upcall after clear returns -1");
        }
    }

    private static byte[] makeSyncSpawnReq(int snbtLen, long typeHash, double x, double y, double z) {
        int hdr = PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES;
        byte[] req = new byte[hdr + snbtLen];
        PlayerOpsCodec.putLe32(req, 0, -1);
        PlayerOpsCodec.putLe32(req, 4, snbtLen);
        PlayerOpsCodec.putLe64(req, 8, Double.doubleToRawLongBits(x));
        PlayerOpsCodec.putLe64(req, 16, Double.doubleToRawLongBits(y));
        PlayerOpsCodec.putLe64(req, 24, Double.doubleToRawLongBits(z));
        PlayerOpsCodec.putLe64(req, 32, typeHash);
        if (snbtLen >= 6) {
            java.util.Arrays.fill(req, hdr, req.length, (byte) 'x');
            req[hdr] = '{';
            req[hdr + 1] = 'a';
            req[hdr + 2] = ':';
            req[hdr + 3] = '"';
            req[req.length - 2] = '"';
            req[req.length - 1] = '}';
        }
        return req;
    }

    private static void testSpawnEntityNbtSyncCodec() {
        checkEq(32, PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT, "SYNC_OP_SPAWN_ENTITY_NBT == 32");
        checkEq(40, PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES, "sync spawn hdr == 40");
        checkEq(8, PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES, "sync spawn resp == 8");
        checkEq(16_384, PlayerOpsCodec.SNBT_MAX_BYTES, "SNBT_MAX_BYTES stays 16 KiB");
        checkEq(65_536, CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES, "ENTITY_SAVE_SNBT_MAX_BYTES == 64 KiB");
        checkEq(2_048, PlayerOpsCodec.SNBT_MAX_NODES, "SNBT_MAX_NODES stays 2048");
        checkEq(8_192, PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES, "ENTITY_SPAWN_SNBT_MAX_NODES == 8192");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT), "in player sync op range");

        for (int slen : new int[] { 0, 1024, 16_384, 16_385, 32_768, 65_536 }) {
            byte[] req = makeSyncSpawnReq(slen, 0xCAFE_BABEL, 1.0, 64.0, -3.0);
            check(PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(req, req.length), "valid slen=" + slen);
        }
        byte[] over = makeSyncSpawnReq(65_537, 0xCAFE_BABEL, 1.0, 64.0, -3.0);
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(over, over.length), "reject 64 KiB + 1");
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(null, 40), "reject null");
        byte[] ok = makeSyncSpawnReq(16, 0xCAFE_BABEL, 1.0, 64.0, -3.0);
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(ok, 39), "reject short hdr");
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(ok, ok.length - 1), "reject truncated inLen");
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(ok, ok.length + 1), "reject inLen > buf.length");
        PlayerOpsCodec.putLe32(ok, 4, -1);
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(ok, ok.length), "reject negative snbtLen");
        PlayerOpsCodec.putLe32(ok, 4, Integer.MAX_VALUE);
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(ok, ok.length), "reject MAX_VALUE snbtLen");
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(makeSyncSpawnReq(16, 0L, 1.0, 2.0, 3.0), 56),
            "reject zero typeHash");
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(makeSyncSpawnReq(16, 1L, Double.NaN, 2.0, 3.0), 56),
            "reject NaN x");
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(
            makeSyncSpawnReq(16, 1L, 1.0, Double.POSITIVE_INFINITY, 3.0), 56), "reject +Inf y");
        check(!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(
            makeSyncSpawnReq(16, 1L, 1.0, 2.0, Double.NEGATIVE_INFINITY), 56), "reject -Inf z");
    }

    private static void testPlayerSetGameModeSyncCodec() {
        checkEq(33, PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE, "SYNC_OP_PLAYER_SET_GAME_MODE == 33");
        checkEq(5, PlayerOpsCodec.PLAYER_SET_GAME_MODE_REQ_BYTES, "set game mode req == 5");
        checkEq(1, PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES, "set game mode resp == 1");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE), "in player sync op range");
        for (int m = PlayerInvSync.GAME_MODE_SURVIVAL; m <= PlayerInvSync.GAME_MODE_SPECTATOR; m++) {
            check(PlayerOpsCodec.isValidGameMode(m), "valid game mode " + m);
        }
        for (int bad : new int[] { Integer.MIN_VALUE, -1, 4, 5, 127, 255, Integer.MAX_VALUE }) {
            check(!PlayerOpsCodec.isValidGameMode(bad), "invalid game mode " + bad);
        }
    }

    private static void testPlayerSaveSyncCodec() {
        checkEq(48, PlayerOpsCodec.SYNC_OP_PLAYER_SAVE, "SYNC_OP_PLAYER_SAVE == 48");
        checkEq(4, PlayerOpsCodec.PLAYER_SAVE_REQ_BYTES, "player save req == 4");
        checkEq(1, PlayerOpsCodec.PLAYER_SAVE_RESP_BYTES, "player save resp == 1");
        checkEq(1000L, PlayerOpsCodec.PLAYER_SAVE_COOLDOWN_MS, "player save cooldown ms == 1000");
        checkEq(1_000_000_000L, PlayerOpsCodec.PLAYER_SAVE_COOLDOWN_NS, "player save cooldown ns == 1s");
        checkEq(16, PlayerOpsCodec.PLAYER_SAVE_MAX_PER_TICK, "player save max per tick == 16");
        checkEq(1024, PlayerOpsCodec.PLAYER_SAVE_MAX_PENDING, "player save max pending == 1024");
        checkEq(4096, PlayerOpsCodec.PLAYER_SAVE_MAX_TRACKED, "player save max tracked == 4096");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_SAVE), "48 in player sync op range");
    }

    private static void testPlayerUseBlockSyncCodec() {
        checkEq(35, PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK, "SYNC_OP_PLAYER_USE_BLOCK == 35");
        checkEq(21, PlayerOpsCodec.PLAYER_USE_BLOCK_REQ_BYTES, "player use block req == 21");
        checkEq(22, PlayerOpsCodec.PLAYER_USE_BLOCK_EX_REQ_BYTES, "player use block ex req == 22");
        checkEq(1, PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED, "PLAYER_USE_FLAG_DEFERRED == 1");
        checkEq(2, PlayerOpsCodec.PLAYER_USE_FLAG_ITEM_ON, "PLAYER_USE_FLAG_ITEM_ON == 2");
        checkEq(4, PlayerOpsCodec.PLAYER_USE_FLAG_OFF_HAND, "PLAYER_USE_FLAG_OFF_HAND == 4");
        checkEq(7, PlayerOpsCodec.PLAYER_USE_FLAG_MASK, "PLAYER_USE_FLAG_MASK == 7");
        checkEq(1, PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES, "player use block resp == 1");
        checkEq(4, PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH, "player use block max depth == 4");
        checkEq(256, PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PENDING, "player use block max pending == 256");
        checkEq(1024, PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PER_DRAIN, "player use block max per drain == 1024");
        check(PlayerOpsCodec.isValidPlayerUseBlockFlags(0), "flags 0 valid");
        check(PlayerOpsCodec.isValidPlayerUseBlockFlags(PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED), "flags DEFERRED valid");
        check(PlayerOpsCodec.isValidPlayerUseBlockFlags(
            PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED | PlayerOpsCodec.PLAYER_USE_FLAG_ITEM_ON), "flags DEFERRED|ITEM_ON valid");
        check(PlayerOpsCodec.isValidPlayerUseBlockFlags(
            PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED | PlayerOpsCodec.PLAYER_USE_FLAG_ITEM_ON | PlayerOpsCodec.PLAYER_USE_FLAG_OFF_HAND),
            "flags DEFERRED|ITEM_ON|OFF_HAND valid");
        for (int bad : new int[] { -1, 2, 4, 5, 6, 8, 0x80, 0xFF, Integer.MIN_VALUE }) {
            check(!PlayerOpsCodec.isValidPlayerUseBlockFlags(bad), "invalid use block flags " + bad);
        }
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK), "in player sync op range");
        for (int f = 0; f <= 5; f++) {
            check(PlayerOpsCodec.isValidBlockFace(f), "valid block face " + f);
        }
        for (int bad : new int[] { Integer.MIN_VALUE, -1, 6, 7, 127, 255, Integer.MAX_VALUE }) {
            check(!PlayerOpsCodec.isValidBlockFace(bad), "invalid block face " + bad);
        }
    }

    private static void testPlayerRespawnSyncCodec() {
        checkEq(36, PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN, "SYNC_OP_PLAYER_RESPAWN == 36");
        checkEq(4, PlayerOpsCodec.PLAYER_RESPAWN_REQ_BYTES, "player respawn req == 4");
        checkEq(25, PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES, "player respawn resp == 25");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN), "in player sync op range");

        byte[] buf = new byte[32];
        java.util.Arrays.fill(buf, (byte) 0x5A);
        int n = PlayerOpsCodec.encodePlayerRespawn(buf, 3, 25, -1, 10, -64, -32, -135.5f, 12.25f, true);
        checkEq(25, n, "encodePlayerRespawn returns 25");
        checkEq(0x5A, buf[2] & 0xFF, "prefix untouched");
        checkEq(0x5A, buf[28] & 0xFF, "suffix untouched");
        checkEq(-1, PlayerOpsCodec.le32(buf, 3), "dim");
        checkEq(10, PlayerOpsCodec.le32(buf, 7), "x");
        checkEq(-64, PlayerOpsCodec.le32(buf, 11), "y");
        checkEq(-32, PlayerOpsCodec.le32(buf, 15), "z");
        checkEq(Float.floatToRawIntBits(-135.5f), PlayerOpsCodec.le32(buf, 19), "yaw bits");
        checkEq(Float.floatToRawIntBits(12.25f), PlayerOpsCodec.le32(buf, 23), "pitch bits");
        checkEq(1, buf[27] & 0xFF, "forced true");

        checkEq(25, PlayerOpsCodec.encodePlayerRespawn(buf, 0, 25, 0x4000_002A, Integer.MIN_VALUE, 319, Integer.MAX_VALUE, 0.0f, -90.0f, false),
            "encodePlayerRespawn unforced custom dim");
        checkEq(0x4000_002A, PlayerOpsCodec.le32(buf, 0), "custom dim");
        checkEq(Integer.MIN_VALUE, PlayerOpsCodec.le32(buf, 4), "min x");
        checkEq(319, PlayerOpsCodec.le32(buf, 8), "y 319");
        checkEq(Integer.MAX_VALUE, PlayerOpsCodec.le32(buf, 12), "max z");
        checkEq(0, buf[24] & 0xFF, "forced false");

        checkEq(-1, PlayerOpsCodec.encodePlayerRespawn(null, 0, 25, 0, 0, 0, 0, 0f, 0f, false), "null dst");
        checkEq(-1, PlayerOpsCodec.encodePlayerRespawn(buf, -1, 25, 0, 0, 0, 0, 0f, 0f, false), "neg off");
        checkEq(-1, PlayerOpsCodec.encodePlayerRespawn(buf, 0, 24, 0, 0, 0, 0, 0f, 0f, false), "short cap");
        checkEq(-1, PlayerOpsCodec.encodePlayerRespawn(buf, 8, 25, 0, 0, 0, 0, 0f, 0f, false), "off + cap > len");
        checkEq(-1, PlayerOpsCodec.encodePlayerRespawn(buf, Integer.MAX_VALUE, 25, 0, 0, 0, 0, 0f, 0f, false), "off overflow");
        for (float bad : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            checkEq(-1, PlayerOpsCodec.encodePlayerRespawn(buf, 0, 25, 0, 0, 0, 0, bad, 0f, false), "bad yaw");
            checkEq(-1, PlayerOpsCodec.encodePlayerRespawn(buf, 0, 25, 0, 0, 0, 0, 0f, bad, false), "bad pitch");
        }
    }

    private static void testVillagerSyncCodecs() {
        checkEq(37, PlayerOpsCodec.SYNC_OP_VILLAGER_INFO, "SYNC_OP_VILLAGER_INFO == 37");
        checkEq(8, PlayerOpsCodec.VILLAGER_INFO_REQ_BYTES, "villager info req == 8");
        checkEq(29, PlayerOpsCodec.VILLAGER_INFO_HDR_BYTES, "villager info hdr == 29");
        checkEq(256, PlayerOpsCodec.VILLAGER_INFO_MAX_NAME_BYTES, "villager info max name == 256");
        checkEq(256, PlayerOpsCodec.VILLAGER_INFO_MAX_KEY_BYTES, "villager info max key == 256");
        checkEq(541, PlayerOpsCodec.VILLAGER_INFO_MAX_RESP_BYTES, "villager info max resp == 541");
        checkEq(1, PlayerOpsCodec.VILLAGER_FLAG_HAS_WORK_SOUND, "VILLAGER_FLAG_HAS_WORK_SOUND == 1");
        checkEq(1, PlayerOpsCodec.VILLAGER_FLAG_MASK, "VILLAGER_FLAG_MASK == 1");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_INFO), "37 in player sync op range");

        checkEq(38, PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK, "SYNC_OP_VILLAGER_RESTOCK == 38");
        checkEq(8, PlayerOpsCodec.VILLAGER_RESTOCK_REQ_BYTES, "villager restock req == 8");
        checkEq(22, PlayerOpsCodec.VILLAGER_RESTOCK_RESP_BYTES, "villager restock resp == 22");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK), "38 in player sync op range");

        byte[] buf = new byte[560];
        java.util.Arrays.fill(buf, (byte) 0x5A);
        int n = PlayerOpsCodec.encodeVillagerInfo(
            buf, 4, 541,
            0x1122_3344_5566_7788L, 0x8877_6655_4433_2211L,
            3, PlayerOpsCodec.VILLAGER_FLAG_HAS_WORK_SOUND,
            "Librarian", "entity.minecraft.villager.librarian");
        checkEq(29 + 9 + 35, n, "encodeVillagerInfo len");
        checkEq(0x5A, buf[3] & 0xFF, "prefix untouched");
        checkEq(1, buf[4] & 0xFF, "present tag");
        checkEq(0x1122_3344_5566_7788L, PlayerOpsCodec.le64(buf, 5), "prof hash");
        checkEq(0x8877_6655_4433_2211L, PlayerOpsCodec.le64(buf, 13), "type hash");
        checkEq(3, PlayerOpsCodec.le32(buf, 21), "level");
        checkEq(1, PlayerOpsCodec.le32(buf, 25), "flags");
        checkEq(9, (buf[29] & 0xFF) | ((buf[30] & 0xFF) << 8), "name len");
        checkEq(35, (buf[31] & 0xFF) | ((buf[32] & 0xFF) << 8), "key len");
        check("Librarian".equals(new String(buf, 33, 9, java.nio.charset.StandardCharsets.UTF_8)), "name utf8");
        check("entity.minecraft.villager.librarian".equals(
            new String(buf, 42, 35, java.nio.charset.StandardCharsets.UTF_8)), "key utf8");

        // Negative level clamps to 0; null strings encode as empty; multibyte UTF-8 truncates on code-point boundary.
        String mb = "a".repeat(255) + "\u00E9";
        int nm = PlayerOpsCodec.encodeVillagerInfo(buf, 0, 541, 0L, 0L, -7, 0, mb, mb);
        checkEq(29 + 255 + 255, nm, "multibyte clamp drops split 2-byte char");
        checkEq(0, PlayerOpsCodec.le32(buf, 17), "negative level clamped to 0");
        checkEq(255, (buf[25] & 0xFF) | ((buf[26] & 0xFF) << 8), "clamped name len");
        checkEq(255, (buf[27] & 0xFF) | ((buf[28] & 0xFF) << 8), "clamped key len");
        checkEq(29, PlayerOpsCodec.encodeVillagerInfo(buf, 0, 29, 1L, 2L, 1, 0, null, null), "null strings empty");

        // Invalid bounds and unknown flags rejected.
        checkEq(-1, PlayerOpsCodec.encodeVillagerInfo(null, 0, 29, 0L, 0L, 1, 0, "", ""), "null dst");
        checkEq(-1, PlayerOpsCodec.encodeVillagerInfo(buf, -1, 29, 0L, 0L, 1, 0, "", ""), "neg off");
        checkEq(-1, PlayerOpsCodec.encodeVillagerInfo(buf, 0, 28, 0L, 0L, 1, 0, "", ""), "short hdr cap");
        checkEq(-1, PlayerOpsCodec.encodeVillagerInfo(buf, 0, 29, 0L, 0L, 1, 0, "x", ""), "short payload cap");
        checkEq(-1, PlayerOpsCodec.encodeVillagerInfo(buf, 540, 29, 0L, 0L, 1, 0, "", ""), "off + cap > len");
        checkEq(-1, PlayerOpsCodec.encodeVillagerInfo(buf, Integer.MAX_VALUE, 29, 0L, 0L, 1, 0, "", ""), "off overflow");
        checkEq(-1, PlayerOpsCodec.encodeVillagerInfo(buf, 0, 541, 0L, 0L, 1, 2, "", ""), "unknown flag bit");

        // VillagerRestock codec.
        byte[] rb = new byte[32];
        java.util.Arrays.fill(rb, (byte) 0x5A);
        checkEq(22, PlayerOpsCodec.encodeVillagerRestock(rb, 2, 22, true, 2, 12_345L, 24_345L), "restock len");
        checkEq(0x5A, rb[1] & 0xFF, "restock prefix untouched");
        checkEq(1, rb[2] & 0xFF, "restock present");
        checkEq(1, rb[3] & 0xFF, "restock hasUsed true");
        checkEq(2, PlayerOpsCodec.le32(rb, 4), "restocksToday 2");
        checkEq(12_345L, PlayerOpsCodec.le64(rb, 8), "lastRestockGameTime");
        checkEq(24_345L, PlayerOpsCodec.le64(rb, 16), "gameTime");

        checkEq(22, PlayerOpsCodec.encodeVillagerRestock(rb, 0, 22, false, -3, 0L, Long.MAX_VALUE), "restock clamp");
        checkEq(0, rb[1] & 0xFF, "restock hasUsed false");
        checkEq(0, PlayerOpsCodec.le32(rb, 2), "negative restocksToday clamped to 0");
        checkEq(Long.MAX_VALUE, PlayerOpsCodec.le64(rb, 14), "max gameTime");

        checkEq(-1, PlayerOpsCodec.encodeVillagerRestock(null, 0, 22, false, 0, 0L, 0L), "restock null dst");
        checkEq(-1, PlayerOpsCodec.encodeVillagerRestock(rb, -1, 22, false, 0, 0L, 0L), "restock neg off");
        checkEq(-1, PlayerOpsCodec.encodeVillagerRestock(rb, 0, 21, false, 0, 0L, 0L), "restock short cap");
        checkEq(-1, PlayerOpsCodec.encodeVillagerRestock(rb, 12, 22, false, 0, 0L, 0L), "restock off + cap > len");
        checkEq(-1, PlayerOpsCodec.encodeVillagerRestock(rb, Integer.MAX_VALUE, 22, false, 0, 0L, 0L), "restock overflow");
    }

    private static void testEntityDropTimerSyncCodec() {
        checkEq(40, PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER, "SYNC_OP_ENTITY_DROP_TIMER == 40");
        checkEq(8, PlayerOpsCodec.ENTITY_DROP_TIMER_REQ_BYTES, "drop timer req == 8");
        checkEq(10, PlayerOpsCodec.ENTITY_DROP_TIMER_RESP_BYTES, "drop timer resp == 10");
        checkEq(1, PlayerOpsCodec.ENTITY_DROP_TIMER_EGG, "ENTITY_DROP_TIMER_EGG == 1");
        checkEq(2, PlayerOpsCodec.ENTITY_DROP_TIMER_SCUTE, "ENTITY_DROP_TIMER_SCUTE == 2");
        checkEq(3, PlayerOpsCodec.ENTITY_DROP_TIMER_SNIFF, "ENTITY_DROP_TIMER_SNIFF == 3");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER), "40 in player sync op range");
        check(!PlayerOpsCodec.isValidEntityDropTimerKind(0), "kind 0 invalid");
        check(PlayerOpsCodec.isValidEntityDropTimerKind(1), "kind 1 valid");
        check(PlayerOpsCodec.isValidEntityDropTimerKind(2), "kind 2 valid");
        check(PlayerOpsCodec.isValidEntityDropTimerKind(3), "kind 3 valid");
        check(!PlayerOpsCodec.isValidEntityDropTimerKind(4), "kind 4 invalid");
        check(!PlayerOpsCodec.isValidEntityDropTimerKind(-1), "kind -1 invalid");
        check(!PlayerOpsCodec.isValidEntityDropTimerKind(257), "kind 257 invalid");

        byte[] buf = new byte[20];
        java.util.Arrays.fill(buf, (byte) 0x5A);
        checkEq(10, PlayerOpsCodec.encodeEntityDropTimer(buf, 3, 10, PlayerOpsCodec.ENTITY_DROP_TIMER_EGG, 0L), "egg 0 len");
        checkEq(0x5A, buf[2] & 0xFF, "drop timer prefix untouched");
        checkEq(0x5A, buf[13] & 0xFF, "drop timer suffix untouched");
        checkEq(1, buf[3] & 0xFF, "drop timer present");
        checkEq(1, buf[4] & 0xFF, "drop timer kind egg");
        checkEq(0L, PlayerOpsCodec.le64(buf, 5), "drop timer ticks 0");

        checkEq(10, PlayerOpsCodec.encodeEntityDropTimer(buf, 0, 10, PlayerOpsCodec.ENTITY_DROP_TIMER_SCUTE, -42L), "scute neg len");
        checkEq(2, buf[1] & 0xFF, "drop timer kind scute");
        checkEq(-42L, PlayerOpsCodec.le64(buf, 2), "drop timer ticks -42");

        long big = 5_000_000_000L;
        checkEq(10, PlayerOpsCodec.encodeEntityDropTimer(buf, 0, 10, PlayerOpsCodec.ENTITY_DROP_TIMER_SNIFF, big), "sniff big len");
        checkEq(3, buf[1] & 0xFF, "drop timer kind sniff");
        checkEq(big, PlayerOpsCodec.le64(buf, 2), "drop timer ticks > Integer.MAX_VALUE");

        checkEq(10, PlayerOpsCodec.encodeEntityDropTimer(buf, 0, 10, PlayerOpsCodec.ENTITY_DROP_TIMER_SNIFF, Long.MAX_VALUE - 1L), "sniff max-1");
        checkEq(Long.MAX_VALUE - 1L, PlayerOpsCodec.le64(buf, 2), "drop timer ticks max-1");
        checkEq(10, PlayerOpsCodec.encodeEntityDropTimer(buf, 0, 10, PlayerOpsCodec.ENTITY_DROP_TIMER_SNIFF, Long.MIN_VALUE), "sniff min");
        checkEq(Long.MIN_VALUE, PlayerOpsCodec.le64(buf, 2), "drop timer ticks min");

        checkEq(-1, PlayerOpsCodec.encodeEntityDropTimer(null, 0, 10, 1, 0L), "drop timer null dst");
        checkEq(-1, PlayerOpsCodec.encodeEntityDropTimer(buf, -1, 10, 1, 0L), "drop timer neg off");
        checkEq(-1, PlayerOpsCodec.encodeEntityDropTimer(buf, 0, 9, 1, 0L), "drop timer short cap");
        checkEq(-1, PlayerOpsCodec.encodeEntityDropTimer(buf, 11, 10, 1, 0L), "drop timer off + cap > len");
        checkEq(-1, PlayerOpsCodec.encodeEntityDropTimer(buf, Integer.MAX_VALUE, 10, 1, 0L), "drop timer overflow");
        checkEq(-1, PlayerOpsCodec.encodeEntityDropTimer(buf, 0, 10, 0, 0L), "drop timer kind 0 rejected");
        checkEq(-1, PlayerOpsCodec.encodeEntityDropTimer(buf, 0, 10, 4, 0L), "drop timer kind 4 rejected");
        checkEq(-1, PlayerOpsCodec.encodeEntityDropTimer(buf, 0, 10, 257, 0L), "drop timer kind 257 rejected");
    }

    private static void testZombieVillagerConversionSyncCodecs() {
        checkEq(42, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING, "SYNC_OP_ZOMBIE_VILLAGER_CONVERTING == 42");
        checkEq(8, PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERTING_REQ_BYTES, "zv converting req == 8");
        checkEq(2, PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES, "zv converting resp == 2");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING), "42 in player sync op range");

        checkEq(43, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS, "SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS == 43");
        checkEq(8, PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERSION_TICKS_REQ_BYTES, "zv ticks req == 8");
        checkEq(5, PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES, "zv ticks resp == 5");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS), "43 in player sync op range");

        byte[] buf = new byte[12];
        java.util.Arrays.fill(buf, (byte) 0x5A);
        checkEq(2, PlayerOpsCodec.encodeZombieVillagerConverting(buf, 3, 2, true), "zv conv true len");
        checkEq(0x5A, buf[2] & 0xFF, "zv conv prefix untouched");
        checkEq(1, buf[3] & 0xFF, "zv conv present");
        checkEq(1, buf[4] & 0xFF, "zv conv true");
        checkEq(2, PlayerOpsCodec.encodeZombieVillagerConverting(buf, 0, 2, false), "zv conv false len");
        checkEq(1, buf[0] & 0xFF, "zv conv false present");
        checkEq(0, buf[1] & 0xFF, "zv conv false");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConverting(null, 0, 2, true), "zv conv null dst");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConverting(buf, -1, 2, true), "zv conv neg off");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConverting(buf, 0, 1, true), "zv conv short cap");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConverting(buf, 11, 2, true), "zv conv off + cap > len");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConverting(buf, Integer.MAX_VALUE, 2, true), "zv conv overflow");

        java.util.Arrays.fill(buf, (byte) 0x5A);
        checkEq(5, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, 2, 5, 3600), "zv ticks len");
        checkEq(0x5A, buf[1] & 0xFF, "zv ticks prefix untouched");
        checkEq(1, buf[2] & 0xFF, "zv ticks present");
        checkEq(3600, PlayerOpsCodec.le32(buf, 3), "zv ticks 3600");
        checkEq(5, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, 0, 5, 1), "zv ticks min 1");
        checkEq(1, PlayerOpsCodec.le32(buf, 1), "zv ticks 1");
        checkEq(5, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, 0, 5, Integer.MAX_VALUE), "zv ticks max");
        checkEq(Integer.MAX_VALUE, PlayerOpsCodec.le32(buf, 1), "zv ticks MAX_VALUE");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, 0, 5, 0), "zv ticks 0 rejected");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, 0, 5, -1), "zv ticks -1 rejected");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, 0, 5, Integer.MIN_VALUE), "zv ticks MIN rejected");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConversionTicks(null, 0, 5, 10), "zv ticks null dst");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, -1, 5, 10), "zv ticks neg off");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, 0, 4, 10), "zv ticks short cap");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, 8, 5, 10), "zv ticks off + cap > len");
        checkEq(-1, PlayerOpsCodec.encodeZombieVillagerConversionTicks(buf, Integer.MAX_VALUE, 5, 10), "zv ticks overflow");
    }

    private static void testEntityPoseInfoSyncCodec() {
        checkEq(44, PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO, "SYNC_OP_ENTITY_POSE_INFO == 44");
        checkEq(8, PlayerOpsCodec.ENTITY_POSE_INFO_REQ_BYTES, "entity pose info req == 8");
        checkEq(6, PlayerOpsCodec.ENTITY_POSE_INFO_RESP_BYTES, "entity pose info resp == 6");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO), "44 in player sync op range");
        checkEq(1, PlayerOpsCodec.ENTITY_POSTURE_SITTING, "ENTITY_POSTURE_SITTING bit 0");
        checkEq(2, PlayerOpsCodec.ENTITY_POSTURE_SLEEPING, "ENTITY_POSTURE_SLEEPING bit 1");
        checkEq(4, PlayerOpsCodec.ENTITY_POSTURE_PLAYING_DEAD, "ENTITY_POSTURE_PLAYING_DEAD bit 2");
        checkEq(8, PlayerOpsCodec.ENTITY_POSTURE_ROLLING, "ENTITY_POSTURE_ROLLING bit 3");

        byte[] buf = new byte[12];
        java.util.Arrays.fill(buf, (byte) 0x5A);
        int flags = PlayerOpsCodec.ENTITY_POSTURE_SITTING | PlayerOpsCodec.ENTITY_POSTURE_ROLLING | (1 << 31);
        checkEq(6, PlayerOpsCodec.encodeEntityPoseInfo(buf, 2, 6, 10, flags), "pose info len");
        checkEq(0x5A, buf[1] & 0xFF, "pose info prefix untouched");
        checkEq(1, buf[2] & 0xFF, "pose info present");
        checkEq(10, buf[3] & 0xFF, "pose info poseId 10");
        checkEq(flags, PlayerOpsCodec.le32(buf, 4), "pose info flags preserved including high bit");
        checkEq(0x5A, buf[8] & 0xFF, "pose info suffix untouched");

        checkEq(6, PlayerOpsCodec.encodeEntityPoseInfo(buf, 0, 6, 0, 0), "pose info min poseId 0");
        checkEq(0, buf[1] & 0xFF, "pose info poseId 0");
        checkEq(0, PlayerOpsCodec.le32(buf, 2), "pose info flags 0");
        checkEq(6, PlayerOpsCodec.encodeEntityPoseInfo(buf, 0, 6, 255, -1), "pose info max poseId 255");
        checkEq(255, buf[1] & 0xFF, "pose info poseId 255");
        checkEq(-1, PlayerOpsCodec.le32(buf, 2), "pose info all flags bits");

        checkEq(-1, PlayerOpsCodec.encodeEntityPoseInfo(buf, 0, 6, -1, 0), "pose info neg poseId rejected");
        checkEq(-1, PlayerOpsCodec.encodeEntityPoseInfo(buf, 0, 6, 256, 0), "pose info poseId 256 rejected");
        checkEq(-1, PlayerOpsCodec.encodeEntityPoseInfo(null, 0, 6, 0, 0), "pose info null dst");
        checkEq(-1, PlayerOpsCodec.encodeEntityPoseInfo(buf, -1, 6, 0, 0), "pose info neg off");
        checkEq(-1, PlayerOpsCodec.encodeEntityPoseInfo(buf, 0, 5, 0, 0), "pose info short cap");
        checkEq(-1, PlayerOpsCodec.encodeEntityPoseInfo(buf, 7, 6, 0, 0), "pose info off + cap > len");
        checkEq(-1, PlayerOpsCodec.encodeEntityPoseInfo(buf, Integer.MAX_VALUE, 6, 0, 0), "pose info overflow");
    }

    private static void testCopperGolemSyncCodecs() {
        checkEq(45, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE, "SYNC_OP_COPPER_GOLEM_WEATHER_STATE == 45");
        checkEq(8, PlayerOpsCodec.COPPER_GOLEM_WEATHER_STATE_REQ_BYTES, "cg weather req == 8");
        checkEq(2, PlayerOpsCodec.COPPER_GOLEM_WEATHER_STATE_RESP_BYTES, "cg weather resp == 2");
        checkEq(0, PlayerOpsCodec.COPPER_WEATHER_UNAFFECTED, "COPPER_WEATHER_UNAFFECTED == 0");
        checkEq(1, PlayerOpsCodec.COPPER_WEATHER_EXPOSED, "COPPER_WEATHER_EXPOSED == 1");
        checkEq(2, PlayerOpsCodec.COPPER_WEATHER_WEATHERED, "COPPER_WEATHER_WEATHERED == 2");
        checkEq(3, PlayerOpsCodec.COPPER_WEATHER_OXIDIZED, "COPPER_WEATHER_OXIDIZED == 3");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE), "45 in player sync op range");

        checkEq(46, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED, "SYNC_OP_COPPER_GOLEM_IS_WAXED == 46");
        checkEq(8, PlayerOpsCodec.COPPER_GOLEM_IS_WAXED_REQ_BYTES, "cg waxed req == 8");
        checkEq(2, PlayerOpsCodec.COPPER_GOLEM_IS_WAXED_RESP_BYTES, "cg waxed resp == 2");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED), "46 in player sync op range");

        byte[] buf = new byte[12];
        java.util.Arrays.fill(buf, (byte) 0x5A);
        for (int s = 0; s <= 3; s++) {
            checkEq(2, PlayerOpsCodec.encodeCopperGolemWeatherState(buf, 3, 2, s), "cg weather len " + s);
            checkEq(0x5A, buf[2] & 0xFF, "cg weather prefix untouched");
            checkEq(1, buf[3] & 0xFF, "cg weather present");
            checkEq(s, buf[4] & 0xFF, "cg weather state " + s);
            checkEq(0x5A, buf[5] & 0xFF, "cg weather suffix untouched");
        }
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemWeatherState(buf, 0, 2, -1), "cg weather -1 rejected");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemWeatherState(buf, 0, 2, 4), "cg weather 4 rejected");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemWeatherState(buf, 0, 2, 256), "cg weather 256 rejected");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemWeatherState(buf, 0, 2, Integer.MIN_VALUE), "cg weather MIN rejected");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemWeatherState(null, 0, 2, 0), "cg weather null dst");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemWeatherState(buf, -1, 2, 0), "cg weather neg off");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemWeatherState(buf, 0, 1, 0), "cg weather short cap");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemWeatherState(buf, 11, 2, 0), "cg weather off + cap > len");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemWeatherState(buf, Integer.MAX_VALUE, 2, 0), "cg weather overflow");

        java.util.Arrays.fill(buf, (byte) 0x5A);
        checkEq(2, PlayerOpsCodec.encodeCopperGolemIsWaxed(buf, 2, 2, true), "cg waxed true len");
        checkEq(0x5A, buf[1] & 0xFF, "cg waxed prefix untouched");
        checkEq(1, buf[2] & 0xFF, "cg waxed present");
        checkEq(1, buf[3] & 0xFF, "cg waxed true");
        checkEq(2, PlayerOpsCodec.encodeCopperGolemIsWaxed(buf, 0, 2, false), "cg waxed false len");
        checkEq(1, buf[0] & 0xFF, "cg waxed false present");
        checkEq(0, buf[1] & 0xFF, "cg waxed false");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemIsWaxed(null, 0, 2, true), "cg waxed null dst");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemIsWaxed(buf, -1, 2, true), "cg waxed neg off");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemIsWaxed(buf, 0, 1, true), "cg waxed short cap");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemIsWaxed(buf, 11, 2, true), "cg waxed off + cap > len");
        checkEq(-1, PlayerOpsCodec.encodeCopperGolemIsWaxed(buf, Integer.MAX_VALUE, 2, true), "cg waxed overflow");
    }

    private static void testMannequinDescriptionSyncCodec() {
        checkEq(47, PlayerOpsCodec.SYNC_OP_MANNEQUIN_DESCRIPTION, "SYNC_OP_MANNEQUIN_DESCRIPTION == 47");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_MANNEQUIN_DESCRIPTION), "47 in player sync op range");
        checkEq(8, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_REQ_BYTES, "mannequin desc req == 8");
        checkEq(10, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_HDR_BYTES, "mannequin desc hdr == 10");
        checkEq(1024, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_TEXT_BYTES, "mannequin desc max text == 1024");
        checkEq(256, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_KEY_BYTES, "mannequin desc max key == 256");
        checkEq(1290, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_RESP_BYTES, "mannequin desc max resp == 1290");
        check(PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_RESP_BYTES <= 4096, "mannequin desc fits 4096 B FFM scratch");
        checkEq(1, PlayerOpsCodec.MANNEQUIN_DESC_FLAG_PRESENT, "MANNEQUIN_DESC_FLAG_PRESENT bit 0");
        checkEq(2, PlayerOpsCodec.MANNEQUIN_DESC_FLAG_DEFAULT, "MANNEQUIN_DESC_FLAG_DEFAULT bit 1");
        check("entity.minecraft.mannequin.label".equals(PlayerOpsCodec.MANNEQUIN_DEFAULT_DESCRIPTION_KEY),
            "MANNEQUIN_DEFAULT_DESCRIPTION_KEY matches 26.4.1");

        byte[] buf = new byte[1300];
        java.util.Arrays.fill(buf, (byte) 0x5A);

        // Absent canonicalizes isDefault/text/key away to 10 bytes.
        checkEq(10, PlayerOpsCodec.encodeMannequinDescription(buf, 3, 10, false, true, "ignored", "ignored.key"),
            "absent canonical len");
        checkEq(0x5A, buf[2] & 0xFF, "absent prefix untouched");
        checkEq(1, buf[3] & 0xFF, "absent available tag");
        checkEq(0, buf[4] & 0xFF, "absent flags 0");
        checkEq(0, PlayerOpsCodec.le32(buf, 5), "absent total_bytes 0");
        checkEq(0, PlayerOpsCodec.le16(buf, 9), "absent text_len 0");
        checkEq(0, PlayerOpsCodec.le16(buf, 11), "absent key_len 0");
        checkEq(0x5A, buf[13] & 0xFF, "absent suffix untouched");

        // Empty present component (distinct from absent).
        checkEq(10, PlayerOpsCodec.encodeMannequinDescription(buf, 0, buf.length, true, false, "", ""),
            "empty present len");
        checkEq(1, buf[0] & 0xFF, "empty available");
        checkEq(PlayerOpsCodec.MANNEQUIN_DESC_FLAG_PRESENT, buf[1] & 0xFF, "empty flags PRESENT only");
        checkEq(0, PlayerOpsCodec.le32(buf, 2), "empty total_bytes 0");
        checkEq(0, PlayerOpsCodec.le16(buf, 6), "empty text_len 0");
        checkEq(0, PlayerOpsCodec.le16(buf, 8), "empty key_len 0");

        // Default component.
        String defKey = PlayerOpsCodec.MANNEQUIN_DEFAULT_DESCRIPTION_KEY;
        int defLen = PlayerOpsCodec.encodeMannequinDescription(buf, 0, buf.length, true, true, "NPC", defKey);
        checkEq(10 + 3 + defKey.length(), defLen, "default len");
        checkEq(PlayerOpsCodec.MANNEQUIN_DESC_FLAG_PRESENT | PlayerOpsCodec.MANNEQUIN_DESC_FLAG_DEFAULT,
            buf[1] & 0xFF, "default flags");
        checkEq(3, PlayerOpsCodec.le32(buf, 2), "default total_bytes");
        checkEq(3, PlayerOpsCodec.le16(buf, 6), "default text_len");
        checkEq(defKey.length(), PlayerOpsCodec.le16(buf, 8), "default key_len");
        check("NPC".equals(new String(buf, 10, 3, java.nio.charset.StandardCharsets.UTF_8)), "default text");
        check(defKey.equals(new String(buf, 13, defKey.length(), java.nio.charset.StandardCharsets.UTF_8)), "default key");

        // UTF-8 boundary truncation: 2-byte, 3-byte, and 4-byte code points straddling byte 1024.
        String s2 = "a".repeat(1023) + "\u00E9" + "z"; // 1023 + 2 + 1 = 1026 B
        int n2 = PlayerOpsCodec.encodeMannequinDescription(buf, 0, buf.length, true, false, s2, null);
        checkEq(10 + 1023, n2, "2-byte boundary cuts at 1023");
        checkEq(1026, PlayerOpsCodec.le32(buf, 2), "2-byte total_bytes == 1026");
        checkEq(1023, PlayerOpsCodec.le16(buf, 6), "2-byte text_len == 1023");
        check("a".repeat(1023).equals(new String(buf, 10, 1023, java.nio.charset.StandardCharsets.UTF_8)), "2-byte kept");

        String s3 = "a".repeat(1022) + "\u4E2D" + "!"; // 1022 + 3 + 1 = 1026 B
        int n3 = PlayerOpsCodec.encodeMannequinDescription(buf, 0, buf.length, true, false, s3, "");
        checkEq(10 + 1022, n3, "3-byte boundary cuts at 1022");
        checkEq(1026, PlayerOpsCodec.le32(buf, 2), "3-byte total_bytes == 1026");
        checkEq(1022, PlayerOpsCodec.le16(buf, 6), "3-byte text_len == 1022");

        String s4 = "a".repeat(1021) + "\uD83D\uDE00" + "xy"; // 1021 + 4 + 2 = 1027 B
        int n4 = PlayerOpsCodec.encodeMannequinDescription(buf, 0, buf.length, true, false, s4, "");
        checkEq(10 + 1021, n4, "4-byte boundary cuts at 1021");
        checkEq(1027, PlayerOpsCodec.le32(buf, 2), "4-byte total_bytes == 1027");
        checkEq(1021, PlayerOpsCodec.le16(buf, 6), "4-byte text_len == 1021");

        // Surrogate pair split at UTF-16 index 1024 (1023 'a' + high + low).
        String s4b = "a".repeat(1023) + "\uD83D\uDE00"; // 1027 B
        int n4b = PlayerOpsCodec.encodeMannequinDescription(buf, 0, buf.length, true, false, s4b, "");
        checkEq(10 + 1023, n4b, "4-byte surrogate at 1023 cuts at 1023");
        checkEq(1027, PlayerOpsCodec.le32(buf, 2), "4-byte surrogate total_bytes == 1027");

        // Exact 1024-byte fit with 4-byte emoji + 256-byte key truncation on 3-byte boundary.
        String sExact = "a".repeat(1020) + "\uD83D\uDE00";
        String kOver = "k".repeat(255) + "\u4E2D"; // 258 B -> cuts at 255
        int nEx = PlayerOpsCodec.encodeMannequinDescription(buf, 0, PlayerOpsCodec.MANNEQUIN_DESCRIPTION_MAX_RESP_BYTES,
            true, false, sExact, kOver);
        checkEq(10 + 1024 + 255, nEx, "exact 1024 text + 255 key");
        checkEq(1024, PlayerOpsCodec.le32(buf, 2), "exact total_bytes == 1024");
        checkEq(1024, PlayerOpsCodec.le16(buf, 6), "exact text_len == 1024");
        checkEq(255, PlayerOpsCodec.le16(buf, 8), "key truncated to 255");

        // utf8ByteLength matches StandardCharsets.UTF_8 including unpaired surrogates.
        for (String sample : new String[] {
            "", "ascii", "caf\u00E9", "\u4E2D\u6587", "\uD83D\uDE00",
            "x\uD800y", "x\uDC00y", "\uD800", "\uDC00", "\uD800\uD83D\uDE00\uDC00",
            "a".repeat(1023) + "\uD800" + "b"
        }) {
            checkEq(sample.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                PlayerOpsCodec.utf8ByteLength(sample), "utf8ByteLength parity");
        }

        // Bounds and short-cap rejections.
        checkEq(-1, PlayerOpsCodec.encodeMannequinDescription(null, 0, 10, false, false, null, null), "null dst");
        checkEq(-1, PlayerOpsCodec.encodeMannequinDescription(buf, -1, 10, false, false, null, null), "neg off");
        checkEq(-1, PlayerOpsCodec.encodeMannequinDescription(buf, 0, 9, false, false, null, null), "short cap absent");
        checkEq(-1, PlayerOpsCodec.encodeMannequinDescription(buf, 0, 12, true, false, "NPC", ""), "short cap text");
        checkEq(-1, PlayerOpsCodec.encodeMannequinDescription(buf, 1295, 10, false, false, null, null), "off+cap > len");
        checkEq(-1, PlayerOpsCodec.encodeMannequinDescription(buf, Integer.MAX_VALUE, 10, false, false, null, null), "overflow");
    }

    private static void testPlayerPlaceFromSlotSyncCodec() {
        checkEq(49, PlayerOpsCodec.SYNC_OP_PLAYER_PLACE_FROM_SLOT, "SYNC_OP_PLAYER_PLACE_FROM_SLOT == 49");
        checkEq(48, PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_REQ_BYTES, "place from slot req == 48");
        checkEq(24, PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_RESP_BYTES, "place from slot resp == 24");
        checkEq(4, PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_MAX_DEPTH, "place from slot max depth == 4");
        checkEq(36, PlayerOpsCodec.PLAYER_PLACE_MAIN_SLOTS, "place main slots == 36");
        checkEq(40, PlayerOpsCodec.PLAYER_PLACE_SLOT_OFFHAND, "place offhand slot == 40");
        check(PlayerOpsCodec.PLAYER_PLACE_MAX_REACH == 64.0d, "place max reach == 64.0");
        check(PlayerOpsCodec.PLAYER_PLACE_HIT_MAX_OFFSET == 1.0000001d, "place hit max offset == 1.0000001");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_PLACE_FROM_SLOT), "49 in player sync op range");

        for (int s = 0; s < 36; s++) {
            check(PlayerOpsCodec.isValidPlayerPlaceSlot(s), "valid place slot " + s);
        }
        check(PlayerOpsCodec.isValidPlayerPlaceSlot(40), "valid offhand slot 40");
        for (int bad : new int[] { Integer.MIN_VALUE, -1, 36, 37, 38, 39, 41, 42,
                PlayerOpsCodec.SLOT_OFF_HAND, PlayerOpsCodec.SLOT_MAIN_HAND, 0xFFFF, Integer.MAX_VALUE }) {
            check(!PlayerOpsCodec.isValidPlayerPlaceSlot(bad), "invalid place slot " + bad);
        }

        check(PlayerOpsCodec.isValidBlockHit(-12, 64, 105, -11.5d, 65.0d, 105.25d), "valid hit on top face");
        check(PlayerOpsCodec.isValidBlockHit(0, 0, 0, 1.5d, -0.5d, 0.5d), "valid hit at 1.0 from center");
        check(!PlayerOpsCodec.isValidBlockHit(0, 0, 0, 1.5000001d, 0.5d, 0.5d), "reject hit at exact +1.0000001");
        check(!PlayerOpsCodec.isValidBlockHit(0, 0, 0, -0.5000002d, 0.5d, 0.5d), "reject hit past -1.0000001");
        check(!PlayerOpsCodec.isValidBlockHit(-12, 64, 105, 0.5d, 1.0d, 0.5d), "reject block-local hit");
        for (double bad : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
            check(!PlayerOpsCodec.isValidBlockHit(0, 0, 0, bad, 0.5d, 0.5d), "reject bad hx");
            check(!PlayerOpsCodec.isValidBlockHit(0, 0, 0, 0.5d, bad, 0.5d), "reject bad hy");
            check(!PlayerOpsCodec.isValidBlockHit(0, 0, 0, 0.5d, 0.5d, bad), "reject bad hz");
        }

        byte[] buf = new byte[32];
        java.util.Arrays.fill(buf, (byte) 0x5A);
        checkEq(24, PlayerOpsCodec.encodePlayerPlaceFromSlotResponse(buf, 4, true, 0x0102_0304_0506_0708L, 12, 64, 99), "encode ok");
        checkEq(1, buf[4] & 0xFF, "ok == 1");
        checkEq(0, buf[5] & 0xFF, "pad1 == 0");
        checkEq(0, buf[6] & 0xFF, "pad2 == 0");
        checkEq(0, buf[7] & 0xFF, "pad3 == 0");
        checkEq(99, PlayerOpsCodec.le32(buf, 8), "meta_id");
        check(PlayerOpsCodec.le64(buf, 12) == 0x0102_0304_0506_0708L, "item_hash");
        checkEq(12, PlayerOpsCodec.le32(buf, 20), "count");
        checkEq(64, PlayerOpsCodec.le32(buf, 24), "max_stack");

        checkEq(24, PlayerOpsCodec.encodePlayerPlaceFromSlotResponse(buf, 0, false, 0xDEADL, 5, 64, 7), "encode fail clears");
        for (int i = 0; i < 24; i++) {
            checkEq(0, buf[i] & 0xFF, "fail byte " + i + " == 0");
        }
        checkEq(-1, PlayerOpsCodec.encodePlayerPlaceFromSlotResponse(null, 0, true, 0L, 0, 0, 0), "null dst");
        checkEq(-1, PlayerOpsCodec.encodePlayerPlaceFromSlotResponse(buf, -1, true, 0L, 0, 0, 0), "neg off");
        checkEq(-1, PlayerOpsCodec.encodePlayerPlaceFromSlotResponse(buf, 9, true, 0L, 0, 0, 0), "short dst");
        checkEq(-1, PlayerOpsCodec.encodePlayerPlaceFromSlotResponse(buf, Integer.MAX_VALUE, true, 0L, 0, 0, 0), "off overflow");
    }

    public static void main(String[] args) throws Throwable {
        testFieldAccessorInjection();
        testCodecs();
        testSpawnEntityNbtSyncCodec();
        testPlayerSetGameModeSyncCodec();
        testPlayerUseBlockSyncCodec();
        testPlayerSaveSyncCodec();
        testPlayerPlaceFromSlotSyncCodec();
        testPlayerRespawnSyncCodec();
        testVillagerSyncCodecs();
        testEntityDropTimerSyncCodec();
        testZombieVillagerConversionSyncCodecs();
        testEntityPoseInfoSyncCodec();
        testCopperGolemSyncCodecs();
        testMannequinDescriptionSyncCodec();
        testMcstParser();
        testFfmSyncUpcall();
        System.out.println("PlayerOpsTest: OK");
    }
}
