package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongToIntFunction;
import java.util.stream.Stream;

/**
 * Compile-classpath unit tests for Pillar O PR 2: sync-op constants, validation helpers,
 * and JDK 25 {@link ClassFile}-generated {@code MarrowSyntheticPlayer} bytecode structure
 * (verifying zero {@code authlib} compile dependency and all safety overrides).
 */
public final class Mc264PillarOPr2Test {
    private static int checks;

    private Mc264PillarOPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarOPr2Test] " + msg);
    }

    public static void main(String[] args) throws Exception {
        for (int op = HostCallCodec.HC_BLOCK_TOOL_CHECK_FOR; op <= HostCallCodec.HC_FLUID_PLACE_BLOCK; op++) {
            check(HostCallCodec.isHostCallOp(op), "isHostCallOp " + op);
        }
        check(HostCallCodec.SYNTH_ACT_REQ_BYTES == 128, "SYNTH_ACT_REQ_BYTES == 128");
        check(HostCallCodec.SYNTH_MAX_OVERFLOW == 40, "SYNTH_MAX_OVERFLOW == 40");
        check(HostCallCodec.SYNTH_FLAGS_MASK == 0x3F, "SYNTH_FLAGS_MASK == 0x3F");
        check(HostCallCodec.DMG_EX_AS_PLAYER == 1
            && HostCallCodec.DMG_EX_SUPPRESS_DROPS == 2
            && HostCallCodec.DMG_EX_INDIRECT == 4
            && HostCallCodec.DMG_EX_FLAGS_MASK == (HostCallCodec.DMG_EX_AS_PLAYER | HostCallCodec.DMG_EX_SUPPRESS_DROPS | HostCallCodec.DMG_EX_INDIRECT)
            && HostCallCodec.DMG_EX_MAX_LOOTING == 10, "DMG_EX");
        check(Mc264FakePlayer.isValidDamageExArgs(1L, 0.0f, 0), "dmg_ex valid 0");
        check(Mc264FakePlayer.isValidDamageExArgs(1L, 5.0f, HostCallCodec.DMG_EX_AS_PLAYER), "dmg_ex valid as_player");
        check(Mc264FakePlayer.isValidDamageExArgs(1L, 5.0f, HostCallCodec.DMG_EX_SUPPRESS_DROPS), "dmg_ex valid suppress_drops");
        check(Mc264FakePlayer.isValidDamageExArgs(1L, 5.0f, HostCallCodec.DMG_EX_INDIRECT), "dmg_ex valid indirect");
        check(Mc264FakePlayer.isValidDamageExArgs(1L, 5.0f,
            HostCallCodec.DMG_EX_AS_PLAYER | HostCallCodec.DMG_EX_SUPPRESS_DROPS | HostCallCodec.DMG_EX_INDIRECT), "dmg_ex valid combined");
        check(!Mc264FakePlayer.isValidDamageExArgs(0L, 5.0f, 0), "dmg_ex reject null target");
        check(!Mc264FakePlayer.isValidDamageExArgs(1L, -0.1f, 0), "dmg_ex reject negative");
        check(!Mc264FakePlayer.isValidDamageExArgs(1L, Float.NaN, 0), "dmg_ex reject NaN");
        check(!Mc264FakePlayer.isValidDamageExArgs(1L, Float.POSITIVE_INFINITY, 0), "dmg_ex reject Inf");
        check(!Mc264FakePlayer.isValidDamageExArgs(1L, 5.0f, 1 << 3), "dmg_ex reject unknown bit 3");
        check(!Mc264FakePlayer.isValidDamageExArgs(1L, 5.0f, 0x8000_0000), "dmg_ex reject sign bit");
        check(!Mc264FakePlayer.pushSuppressDeathLoot(null), "dmg_ex push null");
        Mc264FakePlayer.popSuppressDeathLoot(null);
        check(!Mc264FakePlayer.isDeathLootSuppressed(null), "dmg_ex null not suppressed");
        check(!Mc264Adapter.shouldSuppressDeathLoot(null), "shouldSuppressDeathLoot null");
        check(HostCallCodec.FLUID_PLACE_FLAGS_MASK == 7, "FLUID_PLACE_FLAGS_MASK");

        check(Mc264FakePlayer.isValidSynthKindAndFlags(1, 0x3F, 5, 40), "valid synth args");
        check(!Mc264FakePlayer.isValidSynthKindAndFlags(0, 0, 0, 0), "reject kind 0");
        check(!Mc264FakePlayer.isValidSynthKindAndFlags(5, 0, 0, 0), "reject kind 5");
        check(!Mc264FakePlayer.isValidSynthKindAndFlags(1, 0x40, 0, 0), "reject bad flag");
        check(!Mc264FakePlayer.isValidSynthKindAndFlags(1, 0, 6, 0), "reject face 6");
        check(!Mc264FakePlayer.isValidSynthKindAndFlags(1, 0, 0, 41), "reject overflow 41");
        check(Mc264FakePlayer.isValidWorldCoord(0, 64, 0), "valid coord");
        check(!Mc264FakePlayer.isValidWorldCoord(Double.NaN, 64, 0), "reject NaN");
        check(!Mc264FakePlayer.isValidWorldCoord(30_000_001, 64, 0), "reject OOB X");
        check(!Mc264FakePlayer.isValidWorldCoord(0, 20_000_001, 0), "reject OOB Y");

        // Parse and verify generated MarrowSyntheticPlayer bytecode!
        byte[] bytes = Mc264FakePlayer.buildSyntheticPlayerClassBytes();
        check(bytes.length > 200, "generated bytecode non-empty");
        ClassModel cm = ClassFile.of().parse(bytes);
        check("com/marrow/mc264/MarrowSyntheticPlayer".equals(cm.thisClass().asInternalName()), "thisClass");
        check("net/minecraft/server/level/ServerPlayer".equals(cm.superclass().orElseThrow().asInternalName()), "superclass");
        Set<String> methods = new HashSet<>();
        for (MethodModel mm : cm.methods()) {
            methods.add(mm.methodName().stringValue() + mm.methodType().stringValue());
        }
        check(methods.contains("openMenu(Lnet/minecraft/world/MenuProvider;)Ljava/util/OptionalInt;"), "openMenu override");
        check(methods.contains("isSpectator()Z"), "isSpectator override");
        check(methods.contains("isCreative()Z"), "isCreative override");
        check(methods.contains("canUseGameMasterBlocks()Z"), "canUseGameMasterBlocks override");
        check(methods.contains("gameMode()Lnet/minecraft/world/level/GameType;"), "gameMode override");
        check(methods.contains("awardStat(Lnet/minecraft/stats/Stat;I)V"), "awardStat override");
        check(methods.contains("hurtServer(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z"), "hurtServer override");
        check(methods.contains("marrow$setAttackStrengthTicker(I)V"), "SynthAccess method");
        check(methods.contains("createCookie(Ljava/util/UUID;Ljava/lang/String;)Lnet/minecraft/server/network/CommonListenerCookie;"), "createCookie");

        // Verify null-adapter/bad-arg fail-closed behavior.
        byte[] out = new byte[64];
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, new byte[10], 10, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "synth bad len");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_APPLY_DAMAGE_EX, new byte[36], 36, out, 64) == 1
            && out[0] == 0, "apply_damage_ex null adapter");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_ENDER_CHEST_TRANSFER, new byte[32], 32, out, 64) == 8
            && HostCallCodec.getLe64(out, 0) == 0L, "ender chest null adapter");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_ENTITY_TELEPORT, new byte[48], 48, out, 64) == 8
            && HostCallCodec.getLe64(out, 0) == 0L, "teleport null adapter (48 B)");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_ENTITY_TELEPORT, new byte[72], 72, out, 64) == 8
            && HostCallCodec.getLe64(out, 0) == 0L, "teleport_vel null adapter (72 B)");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_ENTITY_TELEPORT, new byte[47], 47, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "teleport bad len 47");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_ENTITY_TELEPORT, new byte[71], 71, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "teleport bad len 71");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_ENTITY_TELEPORT, new byte[48], 48, out, 7)
            == HostCallCodec.HC_ERR_TOO_SMALL, "teleport outCap too small");
        testEntityTeleportVelAndMirrorUpsert();
        check(Mc264FluidWorldOps.handleHostCall(null, HostCallCodec.HC_FLUID_PLACE_BLOCK, new byte[28], 28, out, 64) == 1
            && out[0] == HostCallCodec.FLUID_PLACE_FAILED, "fluid_place null adapter");
        check(Mc264FluidWorldOps.handleHostCall(null, HostCallCodec.HC_FLUID_PICKUP_BLOCK, new byte[20], 20, out, 64) == 24
            && HostCallCodec.getLe32(out, 0) == 0, "fluid_pickup null adapter");
        check(!Mc264FakePlayer.isSyntheticPlayer(null), "null is not synthetic player");
        check(cm.interfaces().stream().anyMatch(
            i -> "com/marrow/mc264/Mc264FakePlayer$SynthAccess".equals(i.asInternalName())),
            "MarrowSyntheticPlayer implements SynthAccess");
        testIssue855RefreshActingPlayerGuards();
        testIssue2009LocalC2sDrainBytecode();
        testIssue859SynthGuardPreChecks();
        testIssue859SynthGuardBytecode();
        testIssue927SuppressDropsBytecode();
        testIssue1239PreChecksAndBytecode();
        if (hasRuntimeDeps()) {
            Issue859RuntimeChecks.run();
        } else {
            System.out.println(
                "[Mc264PillarOPr2Test] NOTE: skipped Issue859RuntimeChecks (compile-only MARROW_MC264_CP)");
        }
        Mc264FakePlayer.reset();

        // --- Issue #833: entity_set_carrier (HC_ENTITY_SET_CARRIER = 164, MBS1_CARRIER_SET = 8) ---
        check(HostCallCodec.HC_ENTITY_SET_CARRIER == 164, "HC_ENTITY_SET_CARRIER == 164");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENTITY_SET_CARRIER), "164 isHostCallOp");
        check(HostCallCodec.MBS1_CARRIER_SET == 8, "MBS1_CARRIER_SET == 8");
        check(HostCallCodec.CARRIER_REQ_BYTES == 76, "CARRIER_REQ_BYTES == 76");
        check(HostCallCodec.CARRIER_HOST_REQ_BYTES == 80, "CARRIER_HOST_REQ_BYTES == 80");
        check(HostCallCodec.MBS1_CARRIER_FRAME_BYTES == 84, "MBS1_CARRIER_FRAME_BYTES == 84");
        check(HostCallCodec.CARRIER_FLAGS_MASK == HostCallCodec.CARRIER_FLAG_RELATIVE, "CARRIER_FLAGS_MASK");

        // Argument validation (valid, clear, null, non-finite, OOB, unknown flags, TTL, step, overflow).
        check(Mc264EntityCarrier.isValidArgs(1L, 0, 64, 0, 10, 80, -5, 100L, 20, 0), "carrier valid locked");
        check(Mc264EntityCarrier.isValidArgs(1L, 0, 64, 0, 10, 64, 0, 0L, 20, HostCallCodec.CARRIER_FLAG_RELATIVE),
            "carrier valid relative");
        check(Mc264EntityCarrier.isValidArgs(1L, 0, 0, 0, 1000, 0, 0, 0L, 0, 0), "carrier valid clear");
        check(Mc264EntityCarrier.isValidArgs(1L, 0, 64, 0, 16.0, 64, 0, 10L, 1, 0), "carrier exact max step");
        check(!Mc264EntityCarrier.isValidArgs(0L, 0, 64, 0, 0, 64, 0, 0L, 10, 0), "carrier reject null entity");
        check(!Mc264EntityCarrier.isValidArgs(0L, 0, 0, 0, 0, 0, 0, 0L, 0, 0), "carrier reject null clear");
        check(!Mc264EntityCarrier.isValidArgs(1L, Double.NaN, 0, 0, 0, 0, 0, 0L, 0, 0), "carrier reject NaN start");
        check(!Mc264EntityCarrier.isValidArgs(1L, 0, 0, 0, 0, Double.POSITIVE_INFINITY, 0, 0L, 10, 0), "carrier reject Inf end");
        check(!Mc264EntityCarrier.isValidArgs(1L, 30_000_001, 0, 0, 30_000_001, 0, 0, 0L, 10, 0), "carrier reject OOB X");
        check(!Mc264EntityCarrier.isValidArgs(1L, 0, -20_000_001, 0, 0, -20_000_001, 0, 0L, 10, 0), "carrier reject OOB Y");
        check(!Mc264EntityCarrier.isValidArgs(1L, 0, 0, 0, 0, 0, 0, 0L, 10, 1 << 1), "carrier reject unknown flag");
        check(!Mc264EntityCarrier.isValidArgs(1L, 0, 0, 0, 0, 0, 0, 0L, 0, 1 << 1), "carrier reject unknown flag on clear");
        check(!Mc264EntityCarrier.isValidArgs(1L, 0, 0, 0, 0, 0, 0, 0L, HostCallCodec.CARRIER_MAX_DURATION_TICKS + 1, 0),
            "carrier reject over-max duration");
        check(!Mc264EntityCarrier.isValidArgs(1L, 0, 0, 0, 0, 0, 0, 0L, -1, 0), "carrier reject u32 high-bit duration");
        check(!Mc264EntityCarrier.isValidArgs(1L, 0, 0, 0, 16.01, 0, 0, 0L, 1, 0), "carrier reject over-max step");
        check(!Mc264EntityCarrier.isValidArgs(1L, 0, 0, 0, 0, 0, 0, -1L, 10, 0), "carrier reject u64 high-bit startTick");
        check(!Mc264EntityCarrier.isValidArgs(1L, 0, 0, 0, 0, 0, 0, Long.MAX_VALUE - 5L, 10, 0),
            "carrier reject endTick overflow");

        // Progress and lerp math.
        check(Mc264EntityCarrier.progress(100L, 20, 99L, 0.9) == 0.0, "progress before start");
        check(Mc264EntityCarrier.progress(100L, 20, 100L, 0.0) == 0.0, "progress at start");
        check(Math.abs(Mc264EntityCarrier.progress(100L, 20, 110L, 0.5) - 0.525) < 1e-12, "progress with partialTick");
        check(Math.abs(Mc264EntityCarrier.progress(100L, 20, 110L, Double.NaN) - 0.5) < 1e-12, "progress NaN partialTick");
        check(Mc264EntityCarrier.progress(100L, 20, 120L, 0.0) == 1.0, "progress at end");
        check(Mc264EntityCarrier.progress(100L, 20, 150L, 0.5) == 1.0, "progress past end");
        check(Mc264EntityCarrier.lerp(10.0, 30.0, 0.0) == 10.0, "lerp exact 0");
        check(Mc264EntityCarrier.lerp(10.0, 30.0, 1.0) == 30.0, "lerp exact 1");
        check(Mc264EntityCarrier.lerp(10.0, 30.0, 0.25) == 15.0, "lerp quarter");

        // HostCall fail-closed checks.
        check(Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_CARRIER, new byte[76], 76, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "carrier bad len");
        check(Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_CARRIER, new byte[80], 80, out, 0)
            == HostCallCodec.HC_ERR_TOO_SMALL, "carrier out too small");
        check(Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_CARRIER, new byte[80], 80, out, 64) == 1
            && out[0] == 0, "carrier null adapter returns false");

        // MBS1_CARRIER_SET encode/decode round-trip + remote client lifecycle.
        Mc264EntityCarrier.reset();
        Mc264EntityCarrier.CarrierSpec s1 = new Mc264EntityCarrier.CarrierSpec(
            3, 42, 0, 0, 1.5, 64.0, -2.5, 11.5, 84.0, 7.5, 500L, 40);
        Mc264EntityCarrier.CarrierSpec s2 = new Mc264EntityCarrier.CarrierSpec(
            7, 43, -1, HostCallCodec.CARRIER_FLAG_RELATIVE, 0.0, 70.0, 0.0, 8.0, 70.0, 0.0, 500L, 20);
        byte[] f1 = Mc264EntityCarrier.encodeMbs1(s1);
        check(f1.length == 84 && s1.equals(Mc264EntityCarrier.decodeMbs1(f1)), "MBS1_CARRIER_SET round-trip");
        byte[] bad = f1.clone();
        HostCallCodec.putLe32(bad, 20, 4);
        check(!Mc264CollisionPolicy.onClientPayload(null, bad), "MBS1_CARRIER_SET reject bad flags");
        byte[] badSlot = f1.clone();
        HostCallCodec.putLe32(badSlot, 8, -1);
        check(!Mc264CollisionPolicy.onClientPayload(null, badSlot), "MBS1_CARRIER_SET reject neg slot");
        byte[] trunc = java.util.Arrays.copyOf(f1, 80);
        check(!Mc264CollisionPolicy.onClientPayload(null, trunc), "MBS1_CARRIER_SET reject truncated");

        check(Mc264CollisionPolicy.onClientPayload(null, f1), "apply MBS1_CARRIER_SET s1");
        check(Mc264CollisionPolicy.onClientPayload(null, Mc264EntityCarrier.encodeMbs1(s2)), "apply MBS1_CARRIER_SET s2");
        check(Mc264EntityCarrier.remoteCount() == 2 && s1.equals(Mc264EntityCarrier.clientSpecFor(42)), "remote s1 stored");
        check(s2.equals(Mc264EntityCarrier.clientSpecFor(43)), "remote s2 stored");
        long seq0 = Mc264EntityCarrier.clearSeq();
        check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeClearSlot(3)), "MBS1_CLEAR_SLOT 3");
        check(Mc264EntityCarrier.clientSpecFor(42) == null && Mc264EntityCarrier.clientSpecFor(43) != null,
            "MBS1_CLEAR_SLOT isolates slot");
        check(Mc264EntityCarrier.clearSeq() > seq0, "clearSeq bumped on slot clear");
        Mc264EntityCarrier.clearRemoteExceptDim(0);
        check(Mc264EntityCarrier.remoteCount() == 0, "clearRemoteExceptDim drops nether carrier");

        check(Mc264CollisionPolicy.onClientPayload(null, f1), "re-apply s1");
        byte[] clr1 = Mc264EntityCarrier.encodeMbs1(new Mc264EntityCarrier.CarrierSpec(
            3, 42, 0, 0, 0, 0, 0, 0, 0, 0, 0L, 0));
        check(Mc264CollisionPolicy.onClientPayload(null, clr1) && Mc264EntityCarrier.remoteCount() == 0,
            "MBS1_CARRIER_SET duration=0 clears");
        check(Mc264CollisionPolicy.onClientPayload(null, f1), "re-apply s1 before reset");
        check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeResetAll())
            && Mc264EntityCarrier.remoteCount() == 0, "MBS1_RESET_ALL clears carriers");

        // Server-side slot isolation, clearSeq, and CARRIER_MAX_ACTIVE cap.
        check(Mc264EntityCarrier.putServerForTest(s1), "put server s1");
        check(Mc264EntityCarrier.putServerForTest(s2), "put server s2");
        check(s1.equals(Mc264EntityCarrier.clientSpecFor(42)), "integrated client reads server spec");
        check(Mc264EntityCarrier.clearSlot(3) && !Mc264EntityCarrier.clearSlot(3), "clearSlot 3 once");
        check(Mc264EntityCarrier.serverCount() == 1 && Mc264EntityCarrier.serverSpecFor(43) != null, "s2 preserved");
        Mc264EntityCarrier.reset();
        for (int i = 1; i <= HostCallCodec.CARRIER_MAX_ACTIVE; i++) {
            boolean ok = Mc264EntityCarrier.putServerForTest(
                new Mc264EntityCarrier.CarrierSpec(1, i, 0, 0, 0, 64, 0, 1, 64, 0, 10L, 20));
            if (!ok) {
                throw new AssertionError("[Mc264PillarOPr2Test] failed to insert carrier " + i);
            }
        }
        check(!Mc264EntityCarrier.putServerForTest(
            new Mc264EntityCarrier.CarrierSpec(1, HostCallCodec.CARRIER_MAX_ACTIVE + 1, 0, 0, 0, 64, 0, 1, 64, 0, 10L, 20)),
            "CARRIER_MAX_ACTIVE rejects new entry");
        check(Mc264EntityCarrier.putServerForTest(
            new Mc264EntityCarrier.CarrierSpec(1, 1, 0, 0, 0, 64, 0, 2, 64, 0, 10L, 20)),
            "CARRIER_MAX_ACTIVE allows replacing existing entry");
        Mc264EntityCarrier.reset();
        check(!Mc264EntityCarrier.hasAny(), "reset clears all carriers");

        // Bytecode check: zero reflection in both carrier classes; zero client refs in Mc264EntityCarrier.
        verifyCarrierClass("com/marrow/mc264/Mc264EntityCarrier.class", true);
        verifyCarrierClass("com/marrow/mc264/Mc264EntityCarrierClient.class", false);

        System.out.println("[Mc264PillarOPr2Test] PASS (" + checks + " checks)");
    }

    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = Mc264PillarOPr2Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) return false;
        }
        return true;
    }

    private static byte[] synthReq(
        int kind, int face, int maxOverflow, int flags, int dim,
        int hitX, int hitY, int hitZ,
        double ax, double ay, double az,
        float yaw, float pitch,
        double hx, double hy, double hz,
        long heldHash, int heldCount, int heldMeta,
        long targetBits, long rsv
    ) {
        byte[] b = new byte[HostCallCodec.SYNTH_ACT_REQ_BYTES];
        b[0] = (byte) kind;
        b[1] = (byte) face;
        b[2] = (byte) (maxOverflow & 0xFF);
        b[3] = (byte) ((maxOverflow >>> 8) & 0xFF);
        HostCallCodec.putLe32(b, 4, flags);
        HostCallCodec.putLe32(b, 8, dim);
        HostCallCodec.putLe32(b, 12, hitX);
        HostCallCodec.putLe32(b, 16, hitY);
        HostCallCodec.putLe32(b, 20, hitZ);
        HostCallCodec.putLe64(b, 24, 0L);
        HostCallCodec.putLe64(b, 32, 0L);
        HostCallCodec.putLe64(b, 40, Double.doubleToRawLongBits(ax));
        HostCallCodec.putLe64(b, 48, Double.doubleToRawLongBits(ay));
        HostCallCodec.putLe64(b, 56, Double.doubleToRawLongBits(az));
        HostCallCodec.putLe32(b, 64, Float.floatToRawIntBits(yaw));
        HostCallCodec.putLe32(b, 68, Float.floatToRawIntBits(pitch));
        HostCallCodec.putLe64(b, 72, Double.doubleToRawLongBits(hx));
        HostCallCodec.putLe64(b, 80, Double.doubleToRawLongBits(hy));
        HostCallCodec.putLe64(b, 88, Double.doubleToRawLongBits(hz));
        HostCallCodec.putLe64(b, 96, heldHash);
        HostCallCodec.putLe32(b, 104, heldCount);
        HostCallCodec.putLe32(b, 108, heldMeta);
        HostCallCodec.putLe64(b, 112, targetBits);
        HostCallCodec.putLe64(b, 120, rsv);
        return b;
    }

    private static void testIssue859SynthGuardPreChecks() {
        byte[] out = new byte[64];
        byte[] valid = synthReq(
            HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
            2, 64, 2, 2.5, 64.0, 2.5, 0.0f, 0.0f, 2.5, 65.0, 2.5,
            0L, 0, ComponentInternBridge.META_ID_EMPTY, 0L, 0L);

        check(!Mc264FakePlayer.isInSyntheticAction(), "i859: initially not in synth");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, null, 128, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "i859: null in");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, valid, 128, null, 64)
            == HostCallCodec.HC_ERR_TOO_SMALL, "i859: null out");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, valid, 128, out, 27)
            == HostCallCodec.HC_ERR_TOO_SMALL, "i859: outCap < 28");

        byte[][] invalidReqs = {
            synthReq(1, 1, 0, 0, 0, 0, 64, 0, 0, 64, 0, 0, 0, 0, 64, 0, 0L, 0, 0, 0L, 1L),
            synthReq(0, 1, 0, 0, 0, 0, 64, 0, 0, 64, 0, 0, 0, 0, 64, 0, 0L, 0, 0, 0L, 0L),
            synthReq(1, 1, 0, 0, 0, 0, 64, 0, Double.NaN, 64, 0, 0, 0, 0, 64, 0, 0L, 0, 0, 0L, 0L),
            synthReq(1, 1, 0, 0, 0, 0, 64, 0, 0, 64, 0, Float.NaN, 0, 0, 64, 0, 0L, 0, 0, 0L, 0L),
            synthReq(1, 1, 0, 0, 0, 0, 64, 0, 0, 64, 0, 0, 0, 0, 64, 0, 123L, 100, 0, 0L, 0L),
            synthReq(1, 1, 0, 0, 0, 0, 64, 0, 0, 64, 0, 0, 0, 0, 64, 0, 123L, 1, ComponentInternBridge.META_ID_INVALID, 0L, 0L),
            valid,
        };
        for (int i = 0; i < invalidReqs.length; i++) {
            int rc = Mc264FakePlayer.handleHostCall(
                null, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, invalidReqs[i], 128, out, 64);
            check(rc == 28 && (out[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_INVALID,
                "i859: pre-check case " + i + " returns INVALID");
            check(!Mc264FakePlayer.isInSyntheticAction(),
                "i859: pre-check case " + i + " leaves IN_SYNTH cleared");
        }
        testIssue4013DeferredSynthQueueAndFraming();
    }

    private static void testIssue4013DeferredSynthQueueAndFraming() {
        byte[] valid = synthReq(
            HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 2, 0, 0,
            4, 63, 6, 4.5, 64.0, 8.5, 0.0f, 0.0f, 4.5, 64.0, 6.5,
            0x1234L, 1, 7, 0L, 0L);
        byte[] badEnt = synthReq(
            HostCallCodec.SYNTH_ACT_INTERACT_ENTITY, 1, 0, 0, 0,
            0, 64, 0, 0.5, 64.0, 0.5, 0.0f, 0.0f, 0.5, 64.0, 0.5,
            0L, 0, 0, 0L, 0L);
        check(Mc264FakePlayer.isValidSynthReqBytes(valid), "i4013: valid req bytes");
        check(!Mc264FakePlayer.isValidSynthReqBytes(badEnt), "i4013: entity req requires non-zero target");

        byte[] subOut = new byte[16];
        byte[] takeOut = new byte[668];
        byte[] takeIn = new byte[8];
        check(Mc264FakePlayer.hcSyntheticPlayerActLater(null, null, 128, subOut, 16) == HostCallCodec.HC_ERR_BAD_ARG, "i4013: later null in");
        check(Mc264FakePlayer.hcSyntheticPlayerActLater(null, valid, 127, subOut, 16) == HostCallCodec.HC_ERR_BAD_ARG, "i4013: later short in");
        check(Mc264FakePlayer.hcSyntheticPlayerActLater(null, valid, 128, subOut, 15) == HostCallCodec.HC_ERR_TOO_SMALL, "i4013: later short out");
        check(Mc264FakePlayer.hcSyntheticPlayerActLater(null, valid, 128, subOut, 16) == 16
            && HostCallCodec.getLe64(subOut, 0) == 0L
            && (subOut[8] & 0xFF) == HostCallCodec.SYNTH_STATUS_INVALID, "i4013: later null adapter -> INVALID");
        check(Mc264FakePlayer.hcSyntheticPlayerActTake(null, null, 8, takeOut, 28) == HostCallCodec.HC_ERR_BAD_ARG, "i4013: take null in");
        check(Mc264FakePlayer.hcSyntheticPlayerActTake(null, takeIn, 7, takeOut, 28) == HostCallCodec.HC_ERR_BAD_ARG, "i4013: take short in");
        check(Mc264FakePlayer.hcSyntheticPlayerActTake(null, takeIn, 8, takeOut, 27) == HostCallCodec.HC_ERR_TOO_SMALL, "i4013: take short out");
        check(Mc264FakePlayer.hcSyntheticPlayerActTake(null, takeIn, 8, takeOut, 28) == 28
            && (takeOut[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_INVALID, "i4013: take null adapter -> INVALID");
        check(Mc264FakePlayer.drainDeferredSyntheticActs(null, null) == 0, "i4013: drain null -> 0");

        // Pure DeferredSynthQueue: FIFO, PENDING (non-destructive), once-only take with overflow,
        // queue-full, depth cap, cancel preserving held stack, TTL expiry, and clear/epoch bump.
        var q = new Mc264FakePlayer.DeferredSynthQueue();
        long t1 = q.enqueue(valid, 0, 100L);
        check(t1 == 1L && q.pendingSize() == 1, "i4013: enqueue t1");
        int prc = q.take(t1, takeOut, 668, 100L);
        check(prc == 28 && (takeOut[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_PENDING
            && HostCallCodec.getLe64(takeOut, 12) == 0x1234L
            && HostCallCodec.getLe32(takeOut, 24) == 7, "i4013: pending preserves held");
        check(q.pendingSize() == 1, "i4013: pending take does not remove");

        var e1 = q.poll();
        check(e1 != null && e1.ticket() == t1 && e1.depth() == 1, "i4013: poll t1 depth=1");
        byte[] rep = new byte[44];
        rep[0] = (byte) HostCallCodec.SYNTH_STATUS_CONSUMED;
        HostCallCodec.putLe32(rep, 4, 1);
        HostCallCodec.putLe32(rep, 8, 14);
        HostCallCodec.putLe64(rep, 12, 0x1234L);
        HostCallCodec.putLe32(rep, 20, 1);
        HostCallCodec.putLe32(rep, 24, 8);
        HostCallCodec.putLe64(rep, 28, 0x9999L);
        HostCallCodec.putLe32(rep, 36, 2);
        HostCallCodec.putLe32(rep, 40, 0);
        q.complete(t1, rep, 44, 100L);
        int trc = q.take(t1, takeOut, 668, 105L);
        check(trc == 44 && (takeOut[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_CONSUMED
            && HostCallCodec.getLe32(takeOut, 4) == 1
            && HostCallCodec.getLe64(takeOut, 28) == 0x9999L, "i4013: take returns consumed + overflow");
        int trc2 = q.take(t1, takeOut, 668, 105L);
        check(trc2 == 28 && (takeOut[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_INVALID, "i4013: replay returns INVALID");

        // Depth cap.
        check(q.enqueue(valid, HostCallCodec.SYNTH_ACT_MAX_DEPTH, 105L) == -HostCallCodec.SYNTH_STATUS_DENIED,
            "i4013: depth cap rejects with DENIED");
        // Queue-full cap.
        long firstPending = 0L;
        for (int i = 0; i < HostCallCodec.SYNTH_ACT_MAX_PENDING; i++) {
            long tk = q.enqueue(valid, 0, 105L);
            check(tk > 0L, "i4013: fill pending " + i);
            if (i == 0) firstPending = tk;
        }
        check(q.enqueue(valid, 0, 105L) == -HostCallCodec.SYNTH_STATUS_QUEUE_FULL, "i4013: queue full");
        check(q.cancelAllPending(106L) == HostCallCodec.SYNTH_ACT_MAX_PENDING && q.isEmpty(), "i4013: cancelAllPending");
        int crc = q.take(firstPending, takeOut, 668, 106L);
        check(crc == 28 && (takeOut[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_CANCELLED
            && HostCallCodec.getLe64(takeOut, 12) == 0x1234L, "i4013: cancelled preserves held");

        // TTL expiry.
        long tExp = q.enqueue(valid, 0, 200L);
        q.poll();
        q.complete(tExp, rep, 44, 200L);
        int erc = q.take(tExp, takeOut, 668, 200L + HostCallCodec.SYNTH_ACT_RESULT_TTL_TICKS + 1L);
        check(erc == 28 && (takeOut[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_INVALID, "i4013: expired ticket -> INVALID");

        long ep0 = q.epoch();
        q.clear();
        check(q.epoch() == ep0 + 1L && q.pendingSize() == 0 && q.completedSize() == 0, "i4013: clear bumps epoch");
    }

    private static boolean canThrow(Instruction insn) {
        if (insn instanceof InvokeInstruction
            || insn instanceof InvokeDynamicInstruction
            || insn instanceof ThrowInstruction
            || insn instanceof NewObjectInstruction
            || insn instanceof NewReferenceArrayInstruction
            || insn instanceof NewPrimitiveArrayInstruction
            || insn instanceof ArrayLoadInstruction
            || insn instanceof ArrayStoreInstruction
            || insn instanceof MonitorInstruction) {
            return true;
        }
        if (insn instanceof TypeCheckInstruction tci) {
            return tci.opcode() == Opcode.CHECKCAST;
        }
        if (insn instanceof FieldInstruction fi) {
            return fi.opcode() == Opcode.GETFIELD || fi.opcode() == Opcode.PUTFIELD;
        }
        if (insn instanceof OperatorInstruction oi) {
            Opcode op = oi.opcode();
            return op == Opcode.IDIV || op == Opcode.IREM || op == Opcode.LDIV || op == Opcode.LREM;
        }
        return false;
    }

    private static void enqueueState(int[] seen, ArrayDeque<Integer> work, int pc, int state) {
        int bit = 1 << state;
        if ((seen[pc] & bit) == 0) {
            seen[pc] |= bit;
            work.addLast((pc << 3) | state);
        }
    }

    /**
     * Exact bytecode CFG dataflow check over {@code Mc264FakePlayer.hcSyntheticPlayerAct}
     * (runs on the compile-only 18-JAR {@code MARROW_MC264_CP}). Verifies that once
     * {@code IN_SYNTH.set(Boolean.TRUE)} executes, every reachable return path (including all
     * early {@code writeSynthReply} returns and the {@code default} branch) calls
     * {@code clearSynthInventory} and {@code IN_SYNTH.remove()}, and every throwing instruction
     * (including {@code Error}s and {@code clearSynthInventory} itself) is covered by a catch-all
     * handler that executes {@code IN_SYNTH.remove()} before exiting.
     */
    private static void testIssue859SynthGuardBytecode() throws IOException {
        byte[] fpBytes;
        try (InputStream in = Mc264PillarOPr2Test.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264FakePlayer.class")) {
            check(in != null, "i859: Mc264FakePlayer.class present");
            fpBytes = in.readAllBytes();
        }
        ClassModel fp = ClassFile.of().parse(fpBytes);

        Set<String> tlNames = new HashSet<>();
        for (FieldModel fm : fp.fields()) {
            if ("Ljava/lang/ThreadLocal;".equals(fm.fieldType().stringValue())) {
                String name = fm.fieldName().stringValue();
                check("IN_SYNTH".equals(name) || "SUPPRESSED_DMG_EX_DROPS".equals(name),
                    "i859: unexpected ThreadLocal field " + name);
                tlNames.add(name);
            }
        }
        check(tlNames.equals(Set.of("IN_SYNTH", "SUPPRESSED_DMG_EX_DROPS")),
            "i859: expected exact ThreadLocal fields IN_SYNTH and SUPPRESSED_DMG_EX_DROPS, got " + tlNames);

        MethodModel target = null;
        for (MethodModel mm : fp.methods()) {
            if ("hcSyntheticPlayerAct".equals(mm.methodName().stringValue())) {
                target = mm;
                break;
            }
        }
        check(target != null && target.code().isPresent(), "i859: hcSyntheticPlayerAct present");
        CodeModel code = target.code().get();

        List<Instruction> insns = new ArrayList<>();
        Map<Label, Integer> labelIdx = new HashMap<>();
        for (CodeElement ce : code) {
            if (ce instanceof LabelTarget lt) {
                labelIdx.put(lt.label(), insns.size());
            } else if (ce instanceof Instruction insn) {
                insns.add(insn);
            }
        }
        List<ExceptionCatch> handlers = code.exceptionHandlers();

        int setCalls = 0;
        int removeCalls = 0;
        boolean sawBooleanFalse = false;
        for (int i = 0; i < insns.size(); i++) {
            Instruction insn = insns.get(i);
            if (insn instanceof FieldInstruction fi
                && "SUPPRESSED_DMG_EX_DROPS".equals(fi.name().stringValue())) {
                check(false, "i859: hcSyntheticPlayerAct must not touch SUPPRESSED_DMG_EX_DROPS");
            }
            if (insn instanceof FieldInstruction fi
                && "java/lang/Boolean".equals(fi.owner().asInternalName())
                && "FALSE".equals(fi.name().stringValue())) {
                sawBooleanFalse = true;
            }
            if (insn instanceof InvokeInstruction ii
                && "java/lang/ThreadLocal".equals(ii.owner().asInternalName())) {
                String name = ii.name().stringValue();
                if ("set".equals(name)) {
                    setCalls++;
                    check(i >= 2
                        && insns.get(i - 2) instanceof FieldInstruction f0
                        && "IN_SYNTH".equals(f0.name().stringValue())
                        && insns.get(i - 1) instanceof FieldInstruction f1
                        && "java/lang/Boolean".equals(f1.owner().asInternalName())
                        && "TRUE".equals(f1.name().stringValue()),
                        "i859: ThreadLocal.set at pc " + i + " must be IN_SYNTH.set(Boolean.TRUE)");
                } else if ("remove".equals(name)) {
                    removeCalls++;
                    check(i >= 1
                        && insns.get(i - 1) instanceof FieldInstruction f0
                        && "IN_SYNTH".equals(f0.name().stringValue()),
                        "i859: ThreadLocal.remove at pc " + i + " must target IN_SYNTH");
                }
            }
        }
        check(setCalls == 1, "i859: exactly one IN_SYNTH.set(Boolean.TRUE), got " + setCalls);
        check(removeCalls >= 1, "i859: IN_SYNTH.remove() called, got " + removeCalls);
        check(!sawBooleanFalse, "i859: uses IN_SYNTH.remove() instead of Boolean.FALSE");

        // Abstract state bits: bit 0 = inSynth, bit 1 = invDirty, bit 2 = enteredSynth.
        final int IN_SYNTH_BIT = 1;
        final int INV_DIRTY_BIT = 2;
        final int ENTERED_BIT = 4;
        int n = insns.size();
        int[] seen = new int[n];
        ArrayDeque<Integer> work = new ArrayDeque<>();
        enqueueState(seen, work, 0, 0);

        Set<Integer> leakingReturns = new HashSet<>();
        Set<Integer> dirtyReturns = new HashSet<>();
        Set<Integer> uncoveredThrows = new HashSet<>();
        Set<Integer> postSetReturns = new HashSet<>();
        Set<Integer> guardedReplies = new HashSet<>();
        boolean reachedSet = false;
        boolean doubleAcquire = false;

        while (!work.isEmpty()) {
            int item = work.removeFirst();
            int pc = item >>> 3;
            int st = item & 7;
            boolean inSynth = (st & IN_SYNTH_BIT) != 0;
            boolean invDirty = (st & INV_DIRTY_BIT) != 0;
            boolean entered = (st & ENTERED_BIT) != 0;
            Instruction insn = insns.get(pc);

            boolean isTlSet = false;
            boolean isTlRemove = false;
            int nextSt = st;
            if (insn instanceof InvokeInstruction ii) {
                String owner = ii.owner().asInternalName();
                String name = ii.name().stringValue();
                if ("java/lang/ThreadLocal".equals(owner) && "set".equals(name)) {
                    isTlSet = true;
                    reachedSet = true;
                    if (inSynth) doubleAcquire = true;
                    nextSt = IN_SYNTH_BIT | INV_DIRTY_BIT | ENTERED_BIT;
                } else if ("java/lang/ThreadLocal".equals(owner) && "remove".equals(name)) {
                    isTlRemove = true;
                    nextSt = st & ~IN_SYNTH_BIT;
                } else if ("com/marrow/mc264/Mc264FakePlayer".equals(owner)
                    && "clearSynthInventory".equals(name)) {
                    nextSt = st & ~INV_DIRTY_BIT;
                } else if ("net/minecraft/world/entity/player/Inventory".equals(owner)
                    && "setItem".equals(name) && inSynth) {
                    nextSt = st | INV_DIRTY_BIT;
                } else if ("com/marrow/mc264/Mc264FakePlayer".equals(owner)
                    && "writeSynthReply".equals(name) && inSynth) {
                    guardedReplies.add(pc);
                }
            }

            if (!isTlRemove && canThrow(insn)) {
                boolean hasCatchAll = false;
                for (ExceptionCatch ec : handlers) {
                    int start = labelIdx.get(ec.tryStart());
                    int end = labelIdx.get(ec.tryEnd());
                    if (pc >= start && pc < end) {
                        int hpc = labelIdx.get(ec.handler());
                        enqueueState(seen, work, hpc, st);
                        if (isTlSet) {
                            enqueueState(seen, work, hpc, nextSt);
                        }
                        if (ec.catchType().isEmpty()) {
                            hasCatchAll = true;
                            break;
                        }
                    }
                }
                if (!hasCatchAll && (inSynth || isTlSet)) {
                    uncoveredThrows.add(pc);
                }
            }

            if (insn instanceof ReturnInstruction) {
                if (entered) postSetReturns.add(pc);
                if (inSynth) leakingReturns.add(pc);
                if (invDirty) dirtyReturns.add(pc);
            } else if (insn instanceof ThrowInstruction) {
                // Exception edges handled above.
            } else if (insn instanceof BranchInstruction bi) {
                enqueueState(seen, work, labelIdx.get(bi.target()), nextSt);
                if (bi.opcode() != Opcode.GOTO && bi.opcode() != Opcode.GOTO_W) {
                    enqueueState(seen, work, pc + 1, nextSt);
                }
            } else if (insn instanceof LookupSwitchInstruction lsi) {
                enqueueState(seen, work, labelIdx.get(lsi.defaultTarget()), nextSt);
                for (SwitchCase sc : lsi.cases()) {
                    enqueueState(seen, work, labelIdx.get(sc.target()), nextSt);
                }
            } else if (insn instanceof TableSwitchInstruction tsi) {
                enqueueState(seen, work, labelIdx.get(tsi.defaultTarget()), nextSt);
                for (SwitchCase sc : tsi.cases()) {
                    enqueueState(seen, work, labelIdx.get(sc.target()), nextSt);
                }
            } else if (pc + 1 < n) {
                enqueueState(seen, work, pc + 1, nextSt);
            }
        }

        check(reachedSet, "i859: IN_SYNTH.set(Boolean.TRUE) is reachable");
        check(!doubleAcquire, "i859: IN_SYNTH is never acquired while already true");
        check(guardedReplies.size() == 11,
            "i859: expected 11 writeSynthReply exits inside IN_SYNTH scope (10 switch + THREW), got "
                + guardedReplies.size());
        check(postSetReturns.size() >= 12,
            "i859: expected >= 12 post-IN_SYNTH return exits, got " + postSetReturns.size());
        check(leakingReturns.isEmpty(),
            "i859: return instructions leaking IN_SYNTH=true: " + leakingReturns);
        check(dirtyReturns.isEmpty(),
            "i859: return instructions skipping clearSynthInventory: " + dirtyReturns);
        check(uncoveredThrows.isEmpty(),
            "i859: throwing instructions uncovered by catch-all while IN_SYNTH=true: " + uncoveredThrows);

        // Also confirm reset() invokes IN_SYNTH.remove().
        List<String> resetCalls = invokedNames(fp, "reset");
        check(resetCalls.contains("remove"), "i859: reset() calls IN_SYNTH.remove(): " + resetCalls);
    }

    /**
     * Isolated so compile-only {@code MARROW_MC264_CP} never loads {@code Bootstrap},
     * {@code ServerLevel}, or {@code ServerPlayer} when runtime libraries are absent.
     */
    private static final class Issue859RuntimeChecks {
        private Issue859RuntimeChecks() {}

        private static final class StubServer extends net.minecraft.server.dedicated.DedicatedServer {
            Set<net.minecraft.core.BlockPos> spawnProtected;

            StubServer() {
                super(null, null, null, null, null, null, null, null, null, null);
            }

            @Override
            public boolean isUnderSpawnProtection(
                net.minecraft.server.level.ServerLevel level,
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.entity.player.Player player
            ) {
                return spawnProtected.contains(pos);
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            net.minecraft.world.level.border.WorldBorder border;
            Set<Long> loadedChunks;
            Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> blocks;
            Map<Integer, net.minecraft.world.entity.Entity> entities;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public net.minecraft.server.MinecraftServer getServer() {
                return srv;
            }

            @Override
            public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() {
                return dimKey;
            }

            @Override
            public boolean isClientSide() {
                return false;
            }

            @Override
            public boolean isInValidBounds(net.minecraft.core.BlockPos pos) {
                return pos.getY() >= -64 && pos.getY() < 320
                    && pos.getX() >= -30_000_000 && pos.getX() < 30_000_000
                    && pos.getZ() >= -30_000_000 && pos.getZ() < 30_000_000;
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean hasChunk(int cx, int cz) {
                return loadedChunks.contains(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
                return border;
            }

            @Override
            public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                net.minecraft.world.level.block.state.BlockState st = blocks.get(pos);
                return st != null ? st : net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos pos) {
                return null;
            }

            @Override
            public net.minecraft.world.entity.Entity getEntity(int id) {
                return entities.get(id);
            }

            @Override
            public boolean mayInteract(net.minecraft.world.entity.Entity entity, net.minecraft.core.BlockPos pos) {
                return true;
            }

            int nextEntityId;

            @Override
            public int getNextEntityId() {
                return 1000 + (++nextEntityId);
            }

            @Override
            public net.minecraft.world.level.BlockGetter getChunkForCollisions(int cx, int cz) {
                return null;
            }

            List<net.minecraft.world.entity.Entity> spawned;
            boolean rejectSpawn;

            @Override
            public boolean addFreshEntity(net.minecraft.world.entity.Entity entity) {
                if (rejectSpawn) return false;
                if (spawned != null) spawned.add(entity);
                return true;
            }
        }

        private static final class StubGameMode extends net.minecraft.server.level.ServerPlayerGameMode {
            Runnable onUseItemOn;
            net.minecraft.world.InteractionResult nextResult;

            StubGameMode(net.minecraft.server.level.ServerPlayer player) {
                super(player);
            }

            @Override
            public net.minecraft.world.InteractionResult useItemOn(
                net.minecraft.server.level.ServerPlayer player,
                net.minecraft.world.level.Level level,
                net.minecraft.world.item.ItemStack stack,
                net.minecraft.world.InteractionHand hand,
                net.minecraft.world.phys.BlockHitResult hit
            ) {
                if (onUseItemOn != null) {
                    onUseItemOn.run();
                }
                return nextResult;
            }
        }

        private static final class StubInventory extends net.minecraft.world.entity.player.Inventory {
            int throwOnClearCall;
            int clearCalls;

            StubInventory(
                net.minecraft.world.entity.player.Player player,
                net.minecraft.world.entity.EntityEquipment equipment
            ) {
                super(player, equipment);
            }

            @Override
            public void clearContent() {
                clearCalls++;
                if (throwOnClearCall > 0 && clearCalls == throwOnClearCall) {
                    throw new IllegalStateException("simulated clearSynthInventory failure");
                }
                super.clearContent();
            }
        }

        private static final class StubDamageSources extends net.minecraft.world.damagesource.DamageSources {
            StubDamageSources() {
                super(null);
            }

            @Override
            public net.minecraft.world.damagesource.DamageSource generic() {
                return new net.minecraft.world.damagesource.DamageSource(
                    net.minecraft.core.Holder.direct(new net.minecraft.world.damagesource.DamageType("generic", 0.0f)));
            }

            @Override
            public net.minecraft.world.damagesource.DamageSource playerAttack(net.minecraft.world.entity.player.Player player) {
                return new net.minecraft.world.damagesource.DamageSource(
                    net.minecraft.core.Holder.direct(new net.minecraft.world.damagesource.DamageType("player", 0.1f)),
                    player);
            }
        }

        private static final class StubLiving extends net.minecraft.world.entity.LivingEntity {
            int hurtCalls;
            net.minecraft.world.entity.player.Player lastPlayer;
            Runnable onHurt;

            StubLiving() {
                super(null, null);
            }

            @Override
            public net.minecraft.world.entity.HumanoidArm getMainArm() {
                return net.minecraft.world.entity.HumanoidArm.RIGHT;
            }

            @Override
            public void setLastHurtByPlayer(net.minecraft.world.entity.player.Player player, int ticks) {
                this.lastPlayer = player;
            }

            net.minecraft.world.damagesource.DamageSource lastSource;

            @Override
            public boolean hurtServer(
                net.minecraft.server.level.ServerLevel level,
                net.minecraft.world.damagesource.DamageSource source,
                float amount
            ) {
                hurtCalls++;
                lastSource = source;
                if (onHurt != null) {
                    onHurt.run();
                }
                return true;
            }
        }

        private static StubLiving makeLiving(
            Method alloc, Object unsafe, StubLevel level, int id, net.minecraft.core.BlockPos pos
        ) throws Exception {
            StubLiving le = (StubLiving) alloc.invoke(unsafe, StubLiving.class);
            setField(le, net.minecraft.world.entity.Entity.class, "id", id);
            setField(le, net.minecraft.world.entity.Entity.class, "level", level);
            setField(le, net.minecraft.world.entity.Entity.class, "position",
                new net.minecraft.world.phys.Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5));
            setField(le, net.minecraft.world.entity.Entity.class, "blockPosition", pos);
            setField(le, net.minecraft.world.entity.Entity.class, "removalReason", null);
            return le;
        }

        private static byte[] dmgExReq(long targetBits, float amount, int flags, int looting) {
            byte[] req = new byte[36];
            HostCallCodec.putLe64(req, 0, targetBits);
            HostCallCodec.putLe64(req, 8, 0L);
            HostCallCodec.putLe64(req, 16, 0L);
            HostCallCodec.putLe32(req, 24, Float.floatToRawIntBits(amount));
            HostCallCodec.putLe32(req, 28, flags);
            req[32] = (byte) looting;
            return req;
        }

        private static final class StubTarget extends net.minecraft.world.entity.Marker {
            boolean attackable;
            boolean spectator;
            net.minecraft.core.BlockPos posOverride;

            StubTarget(net.minecraft.world.level.Level level) {
                super(net.minecraft.world.entity.EntityTypes.MARKER, level);
            }

            @Override
            public boolean isAttackable() {
                return attackable;
            }

            @Override
            public boolean isSpectator() {
                return spectator;
            }

            @Override
            public net.minecraft.core.BlockPos blockPosition() {
                return posOverride;
            }
        }

        private static void setField(Object obj, Class<?> cls, String name, Object val) throws Exception {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            f.set(obj, val);
        }

        private static StubTarget makeTarget(
            Method alloc, Object unsafe, StubLevel level, int id,
            net.minecraft.core.BlockPos pos, boolean removed, boolean attackable, boolean spectator
        ) throws Exception {
            StubTarget t = (StubTarget) alloc.invoke(unsafe, StubTarget.class);
            setField(t, net.minecraft.world.entity.Entity.class, "id", id);
            setField(t, net.minecraft.world.entity.Entity.class, "level", level);
            setField(t, net.minecraft.world.entity.Entity.class, "position",
                new net.minecraft.world.phys.Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5));
            setField(t, net.minecraft.world.entity.Entity.class, "blockPosition", pos);
            setField(t, net.minecraft.world.entity.Entity.class, "removalReason",
                removed ? net.minecraft.world.entity.Entity.RemovalReason.DISCARDED : null);
            t.attackable = attackable;
            t.spectator = spectator;
            t.posOverride = pos;
            return t;
        }

        private static void assertFollowUpSucceeds(
            Mc264Adapter adapter,
            net.minecraft.server.level.ServerPlayer synth,
            long stickHash,
            String afterLabel
        ) {
            byte[] out = new byte[64];
            byte[] okReq = synthReq(
                HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                2, 64, 2, 2.5, 64.0, 2.5, 0.0f, 0.0f, 2.5, 65.0, 2.5,
                stickHash, 1, ComponentInternBridge.META_ID_EMPTY, 0L, 0L);
            int rc = Mc264FakePlayer.handleHostCall(
                adapter, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, okReq, 128, out, out.length);
            check(rc == 28 && (out[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_CONSUMED,
                "i859: follow-up valid call after [" + afterLabel + "] expected CONSUMED, got rc="
                    + rc + " status=" + (out[0] & 0xFF));
            check(!Mc264FakePlayer.isInSyntheticAction(),
                "i859: IN_SYNTH cleared after follow-up [" + afterLabel + "]");
            check(synth.getInventory().isEmpty(),
                "i859: synth inventory empty after follow-up [" + afterLabel + "]");
        }

        private static void assertEarlyReturnClean(
            Mc264Adapter adapter,
            net.minecraft.server.level.ServerPlayer synth,
            byte[] req,
            int expectedStatus,
            long expectedHeldHash,
            int expectedHeldCount,
            long stickHash,
            String label
        ) {
            byte[] out = new byte[64];
            int rc = Mc264FakePlayer.handleHostCall(
                adapter, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, req, 128, out, out.length);
            check(rc == 28 && (out[0] & 0xFF) == expectedStatus,
                "i859: [" + label + "] expected status=" + expectedStatus
                    + ", got rc=" + rc + " status=" + (out[0] & 0xFF));
            check(HostCallCodec.getLe64(out, 12) == expectedHeldHash
                && HostCallCodec.getLe32(out, 20) == expectedHeldCount,
                "i859: [" + label + "] echoes original held stack");
            check(!Mc264FakePlayer.isInSyntheticAction(),
                "i859: [" + label + "] cleared IN_SYNTH");
            check(synth.getInventory().isEmpty(),
                "i859: [" + label + "] cleared synth inventory (slot 0="
                    + synth.getInventory().getItem(0) + ")");
            assertFollowUpSucceeds(adapter, synth, stickHash, label);
        }

        private static byte[] pitReq(int pid, int slot, long itemHash, int metaId, long delta, int keep, boolean sim) {
            byte[] req = new byte[HostCallCodec.PLAYER_INV_TRANSFER_REQ_WIRE_BYTES];
            HostCallCodec.putLe32(req, 0, pid);
            HostCallCodec.putLe16(req, 4, slot);
            HostCallCodec.putLe16(req, 6, keep);
            HostCallCodec.putLe64(req, 8, itemHash);
            HostCallCodec.putLe32(req, 16, metaId);
            req[20] = (byte) (sim ? 1 : 0);
            HostCallCodec.putLe64(req, 24, delta);
            return req;
        }

        private static byte[] pgReq(int pid, long itemHash, int metaId, int count) {
            byte[] req = new byte[HostCallCodec.PLAYER_GIVE_REQ_WIRE_BYTES];
            HostCallCodec.putLe32(req, 0, pid);
            HostCallCodec.putLe32(req, 4, count);
            HostCallCodec.putLe64(req, 8, itemHash);
            HostCallCodec.putLe32(req, 16, metaId);
            return req;
        }

        private static void runIssue1239Checks(
            Method alloc,
            Object unsafe,
            Mc264Adapter adapter,
            StubServer server,
            StubLevel overworld
        ) throws Exception {
            // Confirm no vanilla 26.4.1 item hash collides with ClientRenderStack render-key tag.
            for (net.minecraft.world.item.Item it : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
                net.minecraft.resources.Identifier id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(it);
                if (id != null) {
                    check(!HostCallCodec.isClientRenderStackKey(com.marrow.hostcore.Xxh64.hash(id.toString())),
                        "i1239: no render-key collision for " + id);
                }
            }

            // Build a live ServerPlayer with its own SynchedEntityData, Inventory, and counting menus.
            net.minecraft.world.entity.monster.zombie.Zombie hpSrc =
                new net.minecraft.world.entity.monster.zombie.Zombie(
                    net.minecraft.world.entity.EntityTypes.ZOMBIE, overworld);
            net.minecraft.server.level.ServerPlayer sp =
                (net.minecraft.server.level.ServerPlayer) alloc.invoke(
                    unsafe, net.minecraft.server.level.ServerPlayer.class);
            java.util.UUID spUuid = java.util.UUID.fromString("12391239-0000-4000-8000-000000000001");
            setField(sp, net.minecraft.world.entity.Entity.class, "id", 77);
            setField(sp, net.minecraft.world.entity.Entity.class, "uuid", spUuid);
            setField(sp, net.minecraft.world.entity.Entity.class, "type", net.minecraft.world.entity.EntityTypes.PLAYER);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", overworld);
            setField(sp, net.minecraft.world.entity.Entity.class, "position", new net.minecraft.world.phys.Vec3(2.5, 64.0, -1.5));
            setField(sp, net.minecraft.world.entity.Entity.class, "blockPosition", new net.minecraft.core.BlockPos(2, 64, -2));
            setField(sp, net.minecraft.world.entity.Entity.class, "dimensions",
                net.minecraft.world.entity.EntityDimensions.fixed(0.6f, 1.8f));
            setField(sp, net.minecraft.world.entity.Entity.class, "eyeHeight", 1.62f);
            setField(sp, net.minecraft.world.entity.Entity.class, "random", net.minecraft.util.RandomSource.create(1239L));
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);
            setField(sp, net.minecraft.world.entity.Entity.class, "entityData", hpSrc.getEntityData());
            net.minecraft.world.entity.player.PlayerEquipment eq =
                new net.minecraft.world.entity.player.PlayerEquipment(sp);
            net.minecraft.world.entity.player.Inventory inv =
                new net.minecraft.world.entity.player.Inventory(sp, eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "useItem", net.minecraft.world.item.ItemStack.EMPTY);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "attributes",
                new net.minecraft.world.entity.ai.attributes.AttributeMap(
                    net.minecraft.world.entity.player.Player.createAttributes().build()));
            net.minecraft.world.entity.player.Abilities abilities = new net.minecraft.world.entity.player.Abilities();
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventory", inv);
            setField(sp, net.minecraft.world.entity.player.Player.class, "abilities", abilities);
            final int[] invBroadcasts = { 0 };
            final int[] activeBroadcasts = { 0 };
            net.minecraft.world.inventory.InventoryMenu invMenu =
                new net.minecraft.world.inventory.InventoryMenu(inv, false, sp) {
                    @Override
                    public void broadcastChanges() {
                        invBroadcasts[0]++;
                    }
                };
            net.minecraft.world.inventory.AbstractContainerMenu otherMenu =
                new net.minecraft.world.inventory.AbstractContainerMenu(null, 55) {
                    @Override
                    public void broadcastChanges() {
                        activeBroadcasts[0]++;
                    }

                    @Override
                    public net.minecraft.world.item.ItemStack quickMoveStack(
                        net.minecraft.world.entity.player.Player p, int idx) {
                        return net.minecraft.world.item.ItemStack.EMPTY;
                    }

                    @Override
                    public boolean stillValid(net.minecraft.world.entity.player.Player p) {
                        return true;
                    }
                };
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventoryMenu", invMenu);
            sp.containerMenu = otherMenu;
            net.minecraft.server.level.ServerPlayerGameMode gm =
                new net.minecraft.server.level.ServerPlayerGameMode(sp);
            setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                net.minecraft.world.level.GameType.SURVIVAL);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);

            // Wire PlayerList containing sp (plus a synthetic player to verify rejection).
            net.minecraft.server.dedicated.DedicatedPlayerList pl =
                (net.minecraft.server.dedicated.DedicatedPlayerList) alloc.invoke(
                    unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
            List<net.minecraft.server.level.ServerPlayer> players = new ArrayList<>();
            players.add(sp);
            setField(pl, net.minecraft.server.players.PlayerList.class, "players", players);
            setField(server, net.minecraft.server.MinecraftServer.class, "playerList", pl);
            setField(server, net.minecraft.server.MinecraftServer.class, "registries",
                net.minecraft.server.RegistryLayer.createRegistryAccess());

            long pearlH = com.marrow.hostcore.Xxh64.hash("minecraft:ender_pearl");
            long stewH = com.marrow.hostcore.Xxh64.hash("minecraft:mushroom_stew");
            long airH = com.marrow.hostcore.Xxh64.hash("minecraft:air");
            long unknownH = com.marrow.hostcore.Xxh64.hash("marrow:does_not_exist_1239");
            long renderKey = HostCallCodec.CLIENT_RENDER_STACK_KEY_TAG | (2L << 20) | 9L;
            byte[] out = new byte[16];

            // 1. Vanilla insert order: selected (3) -> offhand (40) -> 0..35 -> empty 0..35;
            //    component mismatch skipped; simulate triggers zero setChanged and zero broadcastChanges.
            inv.setSelectedSlot(3);
            inv.setItem(1, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENDER_PEARL, 10));
            net.minecraft.world.item.ItemStack namedPearl =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENDER_PEARL, 5);
            namedPearl.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("Special"));
            inv.setItem(2, namedPearl);
            inv.setItem(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENDER_PEARL, 12));
            inv.setItem(40, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENDER_PEARL, 14));
            int tc0 = inv.getTimesChanged();
            int rc = Mc264BlockOps.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, HostCallCodec.STORAGE_SLOT_ANY, pearlH, 0, 5L, 0, true), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 5L, "i1239: sim insert 5");
            check(inv.getTimesChanged() == tc0 && invBroadcasts[0] == 0 && activeBroadcasts[0] == 0,
                "i1239: sim zero setChanged/broadcast");
            check(inv.getItem(3).getCount() == 12 && inv.getItem(40).getCount() == 14, "i1239: sim zero mutation");

            rc = Mc264BlockOps.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, HostCallCodec.STORAGE_SLOT_ANY, pearlH, 0, 5L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 5L, "i1239: commit insert 5");
            check(inv.getItem(3).getCount() == 16 && inv.getItem(40).getCount() == 15
                && inv.getItem(1).getCount() == 10 && inv.getItem(2).getCount() == 5,
                "i1239: selected -> offhand order and component separation");
            check(inv.getTimesChanged() == tc0 + 1 && invBroadcasts[0] == 1 && activeBroadcasts[0] == 1,
                "i1239: commit calls setChanged + both menus broadcastChanges");

            // Insert 10 more: offhand 40 (+1 -> 16), slot 1 (+6 -> 16), empty slot 0 (+3).
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, HostCallCodec.STORAGE_SLOT_ANY, pearlH, 0, 10L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 10L, "i1239: commit insert 10");
            check(inv.getItem(40).getCount() == 16 && inv.getItem(1).getCount() == 16
                && inv.getItem(0).getCount() == 3 && inv.getItem(2).getCount() == 5,
                "i1239: offhand -> main -> empty slot 0");

            // 1b. #1979: slot 41 is the carried cursor stack on the open menu.
            int tcCarried = inv.getTimesChanged();
            int abCarried = activeBroadcasts[0];
            otherMenu.setCarried(net.minecraft.world.item.ItemStack.EMPTY);
            check(Mc264FakePlayer.applyCarriedDelta(null, inv,
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENDER_PEARL, 1), 1L, 0, false) == 0L,
                "i1979: null menu returns 0");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 42, pearlH, 0, 1L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 0L, "i1979: slot 42 rejected");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 41, pearlH, 0, 20L, 0, true), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 16L && otherMenu.getCarried().isEmpty()
                && activeBroadcasts[0] == abCarried, "i1979: sim insert mutates nothing");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 41, pearlH, 0, 10L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 10L && otherMenu.getCarried().getCount() == 10
                && activeBroadcasts[0] == abCarried + 1, "i1979: insert on empty carried broadcasts");
            // STORAGE_SLOT_ANY extract/insert must leave the carried stack untouched.
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, HostCallCodec.STORAGE_SLOT_ANY, stewH, 0, -5L, 0, true), 32, out, 8);
            check(otherMenu.getCarried().getCount() == 10, "i1979: ANY skips carried");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 41, pearlH, 0, 10L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 6L && otherMenu.getCarried().getCount() == 16,
                "i1979: merge up to max stack");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 41, stewH, 0, 1L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 0L && otherMenu.getCarried().getCount() == 16
                && otherMenu.getCarried().is(net.minecraft.world.item.Items.ENDER_PEARL),
                "i1979: never replaces different item");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 41, pearlH, 0, Long.MIN_VALUE, 4, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == -12L && otherMenu.getCarried().getCount() == 4,
                "i1979: extract honors keep_per_slot and Long.MIN_VALUE");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 41, pearlH, 0, -9L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == -4L && otherMenu.getCarried().isEmpty(),
                "i1979: extract clears to EMPTY");
            otherMenu.setCarried(namedPearl.copy());
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 41, pearlH, 0, -1L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 0L && otherMenu.getCarried().getCount() == 5,
                "i1979: different components rejected");
            otherMenu.setCarried(net.minecraft.world.item.ItemStack.EMPTY);
            check(inv.getTimesChanged() == tcCarried, "i1979: inventory untouched");

            // 2. MAX_STACK_SIZE override (99) via applyPlayerInventoryDelta.
            net.minecraft.world.item.ItemStack bigPearl =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENDER_PEARL, 1);
            bigPearl.set(net.minecraft.core.component.DataComponents.MAX_STACK_SIZE, 99);
            check(Mc264FakePlayer.applyPlayerInventoryDelta(inv, 4, bigPearl, 120L, 0, true) == 99L,
                "i1239: MAX_STACK_SIZE=99 sim");
            check(Mc264FakePlayer.applyPlayerInventoryDelta(inv, 4, bigPearl, 120L, 0, false) == 99L
                && inv.getItem(4).getCount() == 99, "i1239: MAX_STACK_SIZE=99 commit");

            // 3. Extract with Long.MIN_VALUE and keep_per_slot=2; never strips armor 36..39 or mismatched components.
            inv.setItem(36, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENDER_PEARL, 1));
            int tcBeforeExt = inv.getTimesChanged();
            int ibBeforeExt = invBroadcasts[0];
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, HostCallCodec.STORAGE_SLOT_ANY, pearlH, 0, Long.MIN_VALUE, 2, true), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == -43L
                && inv.getTimesChanged() == tcBeforeExt && invBroadcasts[0] == ibBeforeExt,
                "i1239: sim extract Long.MIN_VALUE keep=2");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, HostCallCodec.STORAGE_SLOT_ANY, pearlH, 0, Long.MIN_VALUE, 2, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == -43L, "i1239: commit extract Long.MIN_VALUE keep=2");
            check(inv.getItem(0).getCount() == 2 && inv.getItem(1).getCount() == 2
                && inv.getItem(3).getCount() == 2 && inv.getItem(40).getCount() == 2
                && inv.getItem(36).getCount() == 1 && inv.getItem(2).getCount() == 5,
                "i1239: keep_per_slot respected and armor 36 untouched");

            // Explicit offhand extract to canonical EMPTY, explicit insert into empty offhand, armor rejected.
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 40, pearlH, 0, -2L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == -2L && inv.getItem(40) == net.minecraft.world.item.ItemStack.EMPTY,
                "i1239: explicit offhand extract clears to EMPTY");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 36, pearlH, 0, -1L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 0L && inv.getItem(36).getCount() == 1,
                "i1239: explicit armor 36 rejected");
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 40, stewH, 0, 5L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 1L && inv.getItem(40).getCount() == 1,
                "i1239: explicit empty offhand insert honors maxStack=1");
            inv.setItem(40, net.minecraft.world.item.ItemStack.EMPTY);
            inv.setItem(36, net.minecraft.world.item.ItemStack.EMPTY);

            // 4. Full inventory in CREATIVE mode: never voids overflow, never fills empty armor or empty offhand,
            //    and simulate never double-counts selected slot 3.
            for (int s = 0; s < 36; s++) {
                inv.setItem(s, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIRT, 64));
            }
            inv.setItem(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENDER_PEARL, 12));
            abilities.instabuild = true;
            setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                net.minecraft.world.level.GameType.CREATIVE);
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, HostCallCodec.STORAGE_SLOT_ANY, pearlH, 0, 20L, 0, true), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 4L, "i1239: sim full inv no double-count selected");

            // 5. player_give rejections (zero mutation, zero spawned entities).
            overworld.spawned = new ArrayList<>();
            int tcGive0 = inv.getTimesChanged();
            int[][] badCounts = { { 0 }, { 1601 }, { -1 }, { Integer.MIN_VALUE } };
            for (int[] bc : badCounts) {
                rc = Mc264BlockOps.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                    pgReq(77, pearlH, 0, bc[0]), 20, out, 1);
                check(rc == 1 && out[0] == 0, "i1239: pg rejects count=" + bc[0]);
            }
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, stewH, 0, 101), 20, out, 1) == 1 && out[0] == 0, "i1239: pg rejects 101 unstackable");
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(0, pearlH, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i1239: pg rejects player_id=0");
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(0, HostCallCodec.STORAGE_SLOT_ANY, pearlH, 0, 1L, 0, false), 32, out, 8) == 8
                && HostCallCodec.getLe64(out, 0) == 0L, "i1239: pit rejects player_id=0");
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, airH, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i1239: pg rejects air");
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, unknownH, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i1239: pg rejects unknown item");
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, renderKey, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i1239: pg rejects render key");
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, HostCallCodec.CLIENT_RENDER_STACK_KEY_TAG, 0, 1), 20, out, 1) == 1 && out[0] == 0,
                "i1239: pg rejects bare render key tag");
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, pearlH, com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID, 1), 20, out, 1) == 1
                && out[0] == 0, "i1239: pg rejects META_ID_INVALID");
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, pearlH, 0x123456, 1), 20, out, 1) == 1 && out[0] == 0, "i1239: pg rejects unknown meta_id");
            check(inv.getTimesChanged() == tcGive0 && overworld.spawned.isEmpty(),
                "i1239: rejected pg calls had zero mutation");

            // 6. player_give 39 pearls (even in creative): 4 fill slot 3 (->16), 35 drop as 16 + 16 + 3
            //    with no pickup delay and target == sp.getUUID().
            rc = Mc264BlockOps.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, pearlH, 0, 39), 20, out, 1);
            check(rc == 1 && out[0] == 1, "i1239: pg 39 pearls ok");
            check(inv.getItem(3).getCount() == 16 && inv.getItem(40).isEmpty() && inv.getItem(36).isEmpty(),
                "i1239: pg filled slot 3 without touching empty offhand/armor");
            check(overworld.spawned.size() == 3, "i1239: pg spawned 3 overflow drops (got " + overworld.spawned.size() + ")");
            Field targetField = net.minecraft.world.entity.item.ItemEntity.class.getDeclaredField("target");
            targetField.setAccessible(true);
            int[] expectedCounts = { 16, 16, 3 };
            for (int i = 0; i < 3; i++) {
                net.minecraft.world.entity.item.ItemEntity ie =
                    (net.minecraft.world.entity.item.ItemEntity) overworld.spawned.get(i);
                check(ie.getItem().getItem() == net.minecraft.world.item.Items.ENDER_PEARL
                    && ie.getItem().getCount() == expectedCounts[i], "i1239: drop " + i + " count");
                check(!ie.hasPickUpDelay(), "i1239: drop " + i + " no pickup delay");
                check(spUuid.equals(targetField.get(ie)), "i1239: drop " + i + " targeted to player UUID");
            }
            // Full inventory transfer of 10 returns 0 in creative (no voiding, no broadcast).
            int ibFull = invBroadcasts[0];
            rc = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, HostCallCodec.STORAGE_SLOT_ANY, pearlH, 0, 10L, 0, false), 32, out, 8);
            check(rc == 8 && HostCallCodec.getLe64(out, 0) == 0L && invBroadcasts[0] == ibFull,
                "i1239: creative full inv returns 0 with no broadcast");

            // 6b. #4120: player_toss single, full stack, component round-trip, thrower, 40-tick delay,
            //     zero inventory mutation, and fail-closed rejections.
            overworld.spawned.clear();
            int tcToss0 = inv.getTimesChanged();
            int ibToss0 = invBroadcasts[0];
            for (int bc : new int[] { 0, 17, 100, -1, Integer.MIN_VALUE }) {
                check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(77, pearlH, 0, bc), 20, out, 1) == 1
                    && out[0] == 0, "i4120: rejects count=" + bc);
            }
            check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(77, stewH, 0, 2), 20, out, 1) == 1
                && out[0] == 0, "i4120: rejects 2 unstackable");
            check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(0, pearlH, 0, 1), 20, out, 1) == 1
                && out[0] == 0, "i4120: rejects player_id=0");
            check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(999, pearlH, 0, 1), 20, out, 1) == 1
                && out[0] == 0, "i4120: rejects missing player");
            check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(77, airH, 0, 1), 20, out, 1) == 1
                && out[0] == 0, "i4120: rejects air");
            check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(77, unknownH, 0, 1), 20, out, 1) == 1
                && out[0] == 0, "i4120: rejects unknown item");
            check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(77, renderKey, 0, 1), 20, out, 1) == 1
                && out[0] == 0, "i4120: rejects render key");
            check(Mc264FakePlayer.hcPlayerToss(adapter,
                pgReq(77, pearlH, com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID, 1), 20, out, 1) == 1
                && out[0] == 0, "i4120: rejects META_ID_INVALID");
            check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(77, pearlH, 0x123456, 1), 20, out, 1) == 1
                && out[0] == 0, "i4120: rejects unknown meta_id");
            check(overworld.spawned.isEmpty(), "i4120: rejected tosses spawned nothing");

            // Component-preserving single-item toss (direct template) + full-stack wire toss + rejected-spawn check.
            check(Mc264FakePlayer.tossFromPlayer(sp, namedPearl, 1), "i4120: toss 1 named pearl ok");
            check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(77, pearlH, 0, 16), 20, out, 1) == 1
                && out[0] == 1, "i4120: toss full stack 16 pearls ok");
            overworld.rejectSpawn = true;
            check(Mc264FakePlayer.hcPlayerToss(adapter, pgReq(77, pearlH, 0, 1), 20, out, 1) == 1
                && out[0] == 0, "i4120: addFreshEntity=false returns false");
            overworld.rejectSpawn = false;
            check(inv.getTimesChanged() == tcToss0 && invBroadcasts[0] == ibToss0,
                "i4120: zero inventory mutation or broadcast");
            check(overworld.spawned.size() == 2, "i4120: spawned 2 tossed entities");
            Field delayField = net.minecraft.world.entity.item.ItemEntity.class.getDeclaredField("pickupDelay");
            delayField.setAccessible(true);
            Field throwerField = net.minecraft.world.entity.item.ItemEntity.class.getDeclaredField("thrower");
            throwerField.setAccessible(true);
            net.minecraft.world.entity.item.ItemEntity toss0 =
                (net.minecraft.world.entity.item.ItemEntity) overworld.spawned.get(0);
            net.minecraft.world.entity.item.ItemEntity toss1 =
                (net.minecraft.world.entity.item.ItemEntity) overworld.spawned.get(1);
            check(toss0.getItem().getCount() == 1
                && "Special".equals(toss0.getItem().getHoverName().getString()),
                "i4120: toss 0 preserves count and CUSTOM_NAME component");
            check(toss1.getItem().getCount() == 16, "i4120: toss 1 full stack count 16");
            check(delayField.getInt(toss0) == 40 && delayField.getInt(toss1) == 40,
                "i4120: vanilla 40-tick pickup delay");
            check(targetField.get(toss0) == null && targetField.get(toss1) == null,
                "i4120: toss leaves target unset");
            Object th0 = throwerField.get(toss0);
            check(th0 instanceof net.minecraft.world.entity.EntityReference<?> ref
                && spUuid.equals(ref.getUUID()), "i4120: toss 0 thrower UUID matches player");

            // 7. Off-thread, spectator, disconnected, removed, and dead player all fail closed.
            overworld.spawned.clear();
            final boolean[] offThreadOk = { false };
            Thread t = new Thread(() -> {
                byte[] to = new byte[8];
                int r1 = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                    pgReq(77, pearlH, 0, 1), 20, to, 1);
                int r2 = Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                    pitReq(77, 3, pearlH, 0, -1L, 0, false), 32, to, 8);
                byte[] tt = new byte[1];
                int r3 = Mc264FakePlayer.hcPlayerToss(adapter, pgReq(77, pearlH, 0, 1), 20, tt, 1);
                offThreadOk[0] = r1 == 1 && to[0] == 0 && r2 == 8 && HostCallCodec.getLe64(to, 0) == 0L
                    && r3 == 1 && tt[0] == 0;
            }, "i1239-off-thread");
            t.start();
            t.join();
            check(offThreadOk[0] && overworld.spawned.isEmpty(), "i1239: off-thread rejected");

            setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                net.minecraft.world.level.GameType.SPECTATOR);
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, pearlH, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i1239: spectator rejected");
            check(Mc264FakePlayer.hcPlayerToss(adapter,
                pgReq(77, pearlH, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i4120: spectator rejected");
            setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                net.minecraft.world.level.GameType.SURVIVAL);

            setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", true);
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, pearlH, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i1239: disconnected rejected");
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);

            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason",
                net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, pearlH, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i1239: removed rejected");
            setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);

            hpSrc.setHealth(0.0f);
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_GIVE,
                pgReq(77, pearlH, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i1239: dead rejected");
            check(Mc264FakePlayer.hcPlayerToss(adapter,
                pgReq(77, pearlH, 0, 1), 20, out, 1) == 1 && out[0] == 0, "i4120: dead rejected");
            check(Mc264FakePlayer.handleHostCall(adapter, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER,
                pitReq(77, 3, pearlH, 0, -1L, 0, false), 32, out, 8) == 8
                && HostCallCodec.getLe64(out, 0) == 0L, "i1239: pit dead rejected");
            check(overworld.spawned.isEmpty(), "i1239: ineligible states spawned zero drops");
            overworld.spawned = null;
        }

        static void run() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }

            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            Path tmp = Files.createTempDirectory("marrow-i859-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Mc264FakePlayer.reset();
            try {
                StubServer server = (StubServer) alloc.invoke(unsafe, StubServer.class);
                server.spawnProtected = new HashSet<>();
                setField(server, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());

                net.minecraft.world.level.border.WorldBorder border = new net.minecraft.world.level.border.WorldBorder();
                border.setCenter(0.0, 0.0);
                border.setSize(64.0); // [-32, +32)

                StubLevel overworld = (StubLevel) alloc.invoke(unsafe, StubLevel.class);
                overworld.srv = server;
                overworld.border = border;
                overworld.loadedChunks = new HashSet<>();
                overworld.loadedChunks.add(net.minecraft.world.level.ChunkPos.pack(0, 0));
                overworld.loadedChunks.add(net.minecraft.world.level.ChunkPos.pack(10, 0)); // loaded, outside border
                overworld.blocks = new HashMap<>();
                overworld.entities = new HashMap<>();
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
                setField(overworld, net.minecraft.world.level.Level.class, "isClientSide", false);
                setField(overworld, net.minecraft.world.level.Level.class, "random",
                    net.minecraft.util.RandomSource.create(1L));
                setField(overworld, net.minecraft.world.level.Level.class, "dimension",
                    net.minecraft.world.level.Level.OVERWORLD);
                setField(overworld, net.minecraft.server.level.ServerLevel.class, "waypointManager",
                    new net.minecraft.server.waypoints.ServerWaypointManager());

                StubLevel nether = (StubLevel) alloc.invoke(unsafe, StubLevel.class);
                nether.srv = server;
                nether.border = border;
                nether.loadedChunks = new HashSet<>();
                nether.blocks = new HashMap<>();
                nether.entities = new HashMap<>();
                nether.dimKey = net.minecraft.world.level.Level.NETHER;
                setField(nether, net.minecraft.world.level.Level.class, "isClientSide", false);
                setField(nether, net.minecraft.world.level.Level.class, "random",
                    net.minecraft.util.RandomSource.create(2L));
                setField(nether, net.minecraft.world.level.Level.class, "dimension",
                    net.minecraft.world.level.Level.NETHER);

                Map<Object, Object> levelMap = new LinkedHashMap<>();
                levelMap.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                levelMap.put(net.minecraft.world.level.Level.NETHER, nether);
                setField(server, net.minecraft.server.MinecraftServer.class, "levels", levelMap);
                setField(adapter, Mc264Adapter.class, "server", server);

                // Borrow initialized LivingEntity SynchedEntityData (for shared + living entity flags).
                net.minecraft.world.entity.monster.zombie.Zombie dataSource =
                    new net.minecraft.world.entity.monster.zombie.Zombie(
                        net.minecraft.world.entity.EntityTypes.ZOMBIE, overworld);

                net.minecraft.server.level.ServerPlayer synth =
                    (net.minecraft.server.level.ServerPlayer) alloc.invoke(
                        unsafe, net.minecraft.server.level.ServerPlayer.class);
                setField(synth, net.minecraft.world.entity.Entity.class, "id", 900);
                setField(synth, net.minecraft.world.entity.Entity.class, "type",
                    net.minecraft.world.entity.EntityTypes.PLAYER);
                setField(synth, net.minecraft.world.entity.Entity.class, "level", overworld);
                setField(synth, net.minecraft.world.entity.Entity.class, "position",
                    net.minecraft.world.phys.Vec3.ZERO);
                setField(synth, net.minecraft.world.entity.Entity.class, "blockPosition",
                    net.minecraft.core.BlockPos.ZERO);
                setField(synth, net.minecraft.world.entity.Entity.class, "chunkPosition",
                    net.minecraft.world.level.ChunkPos.ZERO);
                setField(synth, net.minecraft.world.entity.Entity.class, "dimensions",
                    net.minecraft.world.entity.EntityDimensions.fixed(0.6f, 1.8f));
                setField(synth, net.minecraft.world.entity.Entity.class, "bb",
                    new net.minecraft.world.phys.AABB(0, 0, 0, 0.6, 1.8, 0.6));
                setField(synth, net.minecraft.world.entity.Entity.class, "firstTick", true);
                setField(synth, net.minecraft.world.entity.Entity.class, "mainSupportingBlockPos",
                    java.util.Optional.empty());
                setField(synth, net.minecraft.world.entity.Entity.class, "passengers",
                    com.google.common.collect.ImmutableList.of());
                setField(synth, net.minecraft.world.entity.Entity.class, "levelCallback",
                    net.minecraft.world.level.entity.EntityInLevelCallback.NULL);
                setField(synth, net.minecraft.world.entity.Entity.class, "entityData",
                    dataSource.getEntityData());
                setField(synth, net.minecraft.world.entity.LivingEntity.class, "useItem",
                    net.minecraft.world.item.ItemStack.EMPTY);
                setField(synth, net.minecraft.world.entity.LivingEntity.class, "attributes",
                    new net.minecraft.world.entity.ai.attributes.AttributeMap(
                        net.minecraft.world.entity.player.Player.createAttributes().build()));
                setField(synth, net.minecraft.world.entity.player.Player.class, "abilities",
                    new net.minecraft.world.entity.player.Abilities());
                net.minecraft.world.entity.player.PlayerEquipment eq =
                    new net.minecraft.world.entity.player.PlayerEquipment(synth);
                StubInventory inv = new StubInventory(synth, eq);
                setField(synth, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
                setField(synth, net.minecraft.world.entity.player.Player.class, "inventory", inv);
                StubGameMode gm = new StubGameMode(synth);
                gm.nextResult = net.minecraft.world.InteractionResult.SUCCESS_SERVER;
                setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", net.minecraft.world.level.GameType.SURVIVAL);
                setField(synth, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);

                Field byLevelField = Mc264FakePlayer.class.getDeclaredField("BY_LEVEL");
                byLevelField.setAccessible(true);
                @SuppressWarnings("unchecked")
                IdentityHashMap<net.minecraft.server.level.ServerLevel, net.minecraft.server.level.ServerPlayer>
                    byLevel = (IdentityHashMap<net.minecraft.server.level.ServerLevel,
                        net.minecraft.server.level.ServerPlayer>) byLevelField.get(null);
                synchronized (byLevel) {
                    byLevel.put(overworld, synth);
                }

                // World blocks.
                net.minecraft.core.BlockPos okPos = new net.minecraft.core.BlockPos(2, 64, 2);
                net.minecraft.core.BlockPos deniedPos = new net.minecraft.core.BlockPos(3, 64, 2);
                net.minecraft.core.BlockPos cmdPos = new net.minecraft.core.BlockPos(4, 64, 2);
                net.minecraft.core.BlockPos adjBasePos = new net.minecraft.core.BlockPos(5, 64, 2);
                net.minecraft.core.BlockPos adjDeniedPos = new net.minecraft.core.BlockPos(5, 65, 2);
                overworld.blocks.put(okPos, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
                overworld.blocks.put(deniedPos, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
                overworld.blocks.put(cmdPos, net.minecraft.world.level.block.Blocks.COMMAND_BLOCK.defaultBlockState());
                overworld.blocks.put(adjBasePos, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
                server.spawnProtected.add(deniedPos);
                server.spawnProtected.add(adjDeniedPos);

                // Entities.
                overworld.entities.put(900, synth);
                overworld.entities.put(101, makeTarget(alloc, unsafe, overworld, 101, okPos, true, true, false));
                nether.entities.put(102, makeTarget(alloc, unsafe, nether, 102, okPos, false, true, false));
                overworld.entities.put(103, makeTarget(alloc, unsafe, overworld, 103, deniedPos, false, true, false));
                overworld.entities.put(104, makeTarget(alloc, unsafe, overworld, 104, okPos, false, false, false));
                overworld.entities.put(105, makeTarget(alloc, unsafe, overworld, 105, okPos, false, true, true));
                overworld.entities.put(106, makeTarget(alloc, unsafe, overworld, 106,
                    new net.minecraft.core.BlockPos(160, 64, 0), false, true, false)); // outside border
                overworld.entities.put(107, makeTarget(alloc, unsafe, overworld, 107,
                    new net.minecraft.core.BlockPos(20, 64, 0), false, true, false)); // inside border, unloaded chunk (1,0)

                long stoneHash = Xxh64.hash("minecraft:stone");
                long stickHash = Xxh64.hash("minecraft:stick");
                long cmdItemHash = Xxh64.hash("minecraft:command_block");
                int emptyMeta = ComponentInternBridge.META_ID_EMPTY;

                // Pre-IN_SYNTH early returns with a live adapter/server.
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 99,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 65.0, 2.5, stoneHash, 3, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_INVALID, stoneHash, 3, stickHash, "pre: unknown dim");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                        2, 64, 2, 20.5, 64.0, 0.5, 0, 0, 2.5, 65.0, 2.5, stoneHash, 3, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "pre: actor unloaded chunk");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                        2, 64, 2, 160.5, 64.0, 0.5, 0, 0, 2.5, 65.0, 2.5, stoneHash, 3, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "pre: actor outside border");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 65.0, 2.5, 0xDEAD_BEEFL, 1, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_INVALID, 0xDEAD_BEEFL, 1, stickHash, "pre: unknown held item");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 65.0, 2.5, cmdItemHash, 1, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, cmdItemHash, 1, stickHash, "pre: operator-only held item");

                // Every early return inside the IN_SYNTH scope (with held minecraft:stone x 3 in slot 0).
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                        3, 64, 2, 2.5, 64.0, 2.5, 0, 0, 3.5, 65.0, 2.5, stoneHash, 3, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "USE_ON_BLOCK !mayActAt(hitBp) spawn");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                        20, 64, 0, 2.5, 64.0, 2.5, 0, 0, 20.5, 65.0, 0.5, stoneHash, 3, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "USE_ON_BLOCK !mayActAt(hitBp) unloaded");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                        4, 64, 2, 2.5, 64.0, 2.5, 0, 0, 4.5, 65.0, 2.5, stoneHash, 3, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "USE_ON_BLOCK isOperatorOnlyBlock");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, HostCallCodec.SYNTH_FLAG_BLOCK_ITEM_ONLY, 0,
                        5, 64, 2, 2.5, 64.0, 2.5, 0, 0, 5.5, 65.0, 2.5, stoneHash, 3, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "USE_ON_BLOCK BLOCK_ITEM_ONLY !mayActAt(placePos)");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                        5, 64, 2, 2.5, 64.0, 2.5, 0, 0, 5.5, 65.0, 2.5, stoneHash, 3, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "USE_ON_BLOCK !mayActAt(adj)");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_USE_ITEM, 1, 0, 0, 0,
                        3, 64, 2, 3.5, 64.0, 2.5, 0, 0, 3.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 0L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "USE_ITEM !mayActAt(actorBp)");

                // INTERACT_ENTITY early returns.
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_INTERACT_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 999L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "INTERACT_ENTITY missing target");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_INTERACT_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 101L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "INTERACT_ENTITY removed target");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_INTERACT_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 900L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "INTERACT_ENTITY self target");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_INTERACT_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 102L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "INTERACT_ENTITY wrong-level target");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_INTERACT_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 103L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "INTERACT_ENTITY !mayActAt(tbp)");

                // ATTACK_ENTITY early returns.
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_ATTACK_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 999L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "ATTACK_ENTITY missing target");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_ATTACK_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 101L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "ATTACK_ENTITY removed target");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_ATTACK_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 900L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "ATTACK_ENTITY self target");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_ATTACK_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 102L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "ATTACK_ENTITY wrong-level target");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_ATTACK_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 104L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "ATTACK_ENTITY !isAttackable");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_ATTACK_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 105L, 0L),
                    HostCallCodec.SYNTH_STATUS_PASS, stoneHash, 3, stickHash, "ATTACK_ENTITY isSpectator");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_ATTACK_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 106L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "ATTACK_ENTITY outside border");
                assertEarlyReturnClean(adapter, synth,
                    synthReq(HostCallCodec.SYNTH_ACT_ATTACK_ENTITY, 1, 0, 0, 0,
                        2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 64.5, 2.5, stoneHash, 3, emptyMeta, 107L, 0L),
                    HostCallCodec.SYNTH_STATUS_DENIED, stoneHash, 3, stickHash, "ATTACK_ENTITY unloaded chunk");

                // RuntimeException -> SYNTH_STATUS_THREW, cleared IN_SYNTH + inventory.
                gm.onUseItemOn = () -> { throw new IllegalStateException("boom"); };
                byte[] out = new byte[64];
                byte[] okStoneReq = synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                    2, 64, 2, 2.5, 64.0, 2.5, 0, 0, 2.5, 65.0, 2.5, stoneHash, 3, emptyMeta, 0L, 0L);
                int threwRc = Mc264FakePlayer.handleHostCall(
                    adapter, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, okStoneReq, 128, out, out.length);
                gm.onUseItemOn = null;
                check(threwRc == 28 && (out[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_THREW,
                    "i859: RuntimeException returns SYNTH_STATUS_THREW");
                check(!Mc264FakePlayer.isInSyntheticAction(), "i859: RuntimeException clears IN_SYNTH");
                check(synth.getInventory().isEmpty(), "i859: RuntimeException clears synth inventory");
                assertFollowUpSucceeds(adapter, synth, stickHash, "RuntimeException");

                // Error (not caught by catch (RuntimeException)) propagates, still clears IN_SYNTH + inventory.
                AssertionError sentinel = new AssertionError("simulated Error");
                gm.onUseItemOn = () -> { throw sentinel; };
                boolean caughtError = false;
                try {
                    Mc264FakePlayer.handleHostCall(
                        adapter, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, okStoneReq, 128, out, out.length);
                } catch (AssertionError err) {
                    if (err != sentinel) throw err;
                    caughtError = true;
                } finally {
                    gm.onUseItemOn = null;
                }
                check(caughtError, "i859: Error propagates");
                check(!Mc264FakePlayer.isInSyntheticAction(), "i859: Error clears IN_SYNTH");
                check(synth.getInventory().isEmpty(), "i859: Error clears synth inventory");
                assertFollowUpSucceeds(adapter, synth, stickHash, "Error");

                // clearSynthInventory throwing in finally still clears IN_SYNTH.
                inv.clearCalls = 0;
                inv.throwOnClearCall = 2; // 1st is setup clear, 2nd is outer finally clear.
                boolean caughtCleanup = false;
                try {
                    Mc264FakePlayer.handleHostCall(
                        adapter, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT,
                        synthReq(HostCallCodec.SYNTH_ACT_USE_ON_BLOCK, 1, 0, 0, 0,
                            4, 64, 2, 2.5, 64.0, 2.5, 0, 0, 4.5, 65.0, 2.5, stoneHash, 3, emptyMeta, 0L, 0L),
                        128, out, out.length);
                } catch (IllegalStateException ex) {
                    caughtCleanup = true;
                } finally {
                    inv.throwOnClearCall = 0;
                }
                check(caughtCleanup, "i859: cleanup throw propagates");
                check(!Mc264FakePlayer.isInSyntheticAction(), "i859: cleanup throw still clears IN_SYNTH");
                assertFollowUpSucceeds(adapter, synth, stickHash, "clearSynthInventory throw");

                // Re-entrant call during an active action is rejected without clearing outer IN_SYNTH.
                boolean[] reentrantRan = { false };
                gm.onUseItemOn = () -> {
                    reentrantRan[0] = true;
                    check(Mc264FakePlayer.isInSyntheticAction(), "i859: IN_SYNTH true inside outer action");
                    byte[] innerOut = new byte[64];
                    int innerRc = Mc264FakePlayer.handleHostCall(
                        adapter, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, okStoneReq, 128, innerOut, innerOut.length);
                    check(innerRc == 28 && (innerOut[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_INVALID,
                        "i859: re-entrant call rejected with SYNTH_STATUS_INVALID");
                    check(Mc264FakePlayer.isInSyntheticAction(),
                        "i859: rejected re-entrant call preserves outer IN_SYNTH=true");
                };
                int outerRc = Mc264FakePlayer.handleHostCall(
                    adapter, HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, okStoneReq, 128, out, out.length);
                gm.onUseItemOn = null;
                check(reentrantRan[0], "i859: re-entrant probe ran");
                check(outerRc == 28 && (out[0] & 0xFF) == HostCallCodec.SYNTH_STATUS_CONSUMED,
                    "i859: outer call completes with CONSUMED");
                check(!Mc264FakePlayer.isInSyntheticAction(), "i859: outer call clears IN_SYNTH");
                check(synth.getInventory().isEmpty(), "i859: outer call clears synth inventory");

                // --- Issue #927: DMG_EX_SUPPRESS_DROPS on HC_APPLY_DAMAGE_EX ---
                StubDamageSources stubDs = (StubDamageSources) alloc.invoke(unsafe, StubDamageSources.class);
                setField(overworld, net.minecraft.world.level.Level.class, "damageSources", stubDs);
                StubLiving mobA = makeLiving(alloc, unsafe, overworld, 201, okPos);
                StubLiving mobB = makeLiving(alloc, unsafe, overworld, 202, okPos);
                overworld.entities.put(201, mobA);
                overworld.entities.put(202, mobB);

                // Players are never suppressed by DMG_EX_SUPPRESS_DROPS.
                check(!Mc264FakePlayer.pushSuppressDeathLoot(synth), "i927: push rejects ServerPlayer");
                check(!Mc264FakePlayer.isDeathLootSuppressed(synth), "i927: ServerPlayer not suppressed");
                check(!Mc264Adapter.shouldSuppressDeathLoot(synth), "i927: shouldSuppressDeathLoot(ServerPlayer) false");

                // Without DMG_EX_SUPPRESS_DROPS, drops stay enabled.
                byte[] dmgOut = new byte[8];
                mobA.onHurt = () -> {
                    check(!Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: flags=0 does not suppress mobA");
                    check(!Mc264Adapter.shouldSuppressDeathLoot(mobB), "i927: flags=0 does not suppress mobB");
                };
                int dRc = Mc264FakePlayer.handleHostCall(
                    adapter, HostCallCodec.HC_APPLY_DAMAGE_EX, dmgExReq(201L, 5.0f, 0, 0), 36, dmgOut, dmgOut.length);
                check(dRc == 1 && dmgOut[0] == 1 && mobA.hurtCalls == 1, "i927: flags=0 hurt ok");

                // With DMG_EX_SUPPRESS_DROPS, only mobA is suppressed during hurtServer, including nested calls.
                mobA.onHurt = () -> {
                    check(Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: mobA suppressed inside hurtServer");
                    check(!Mc264Adapter.shouldSuppressDeathLoot(mobB), "i927: bystander mobB not suppressed");

                    // Nested hit on mobB without flag does not suppress mobB and keeps mobA suppressed.
                    mobB.onHurt = () -> {
                        check(Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: mobA stays suppressed in nested mobB hit");
                        check(!Mc264Adapter.shouldSuppressDeathLoot(mobB), "i927: nested mobB flags=0 not suppressed");
                    };
                    byte[] innerOut = new byte[8];
                    int bRc = Mc264FakePlayer.handleHostCall(
                        adapter, HostCallCodec.HC_APPLY_DAMAGE_EX, dmgExReq(202L, 2.0f, 0, 0), 36, innerOut, innerOut.length);
                    check(bRc == 1 && innerOut[0] == 1, "i927: nested mobB hurt ok");
                    mobB.onHurt = null;

                    // Nested hit on mobA with flag keeps outer suppression active after inner pops.
                    mobA.onHurt = () -> check(Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: nested mobA suppressed");
                    int aRc = Mc264FakePlayer.handleHostCall(
                        adapter, HostCallCodec.HC_APPLY_DAMAGE_EX,
                        dmgExReq(201L, 2.0f, HostCallCodec.DMG_EX_SUPPRESS_DROPS, 0), 36, innerOut, innerOut.length);
                    check(aRc == 1 && innerOut[0] == 1, "i927: nested mobA hurt ok");
                    check(Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: outer mobA still suppressed after inner pop");
                };
                dRc = Mc264FakePlayer.handleHostCall(
                    adapter, HostCallCodec.HC_APPLY_DAMAGE_EX,
                    dmgExReq(201L, 20.0f, HostCallCodec.DMG_EX_SUPPRESS_DROPS, 0), 36, dmgOut, dmgOut.length);
                check(dRc == 1 && dmgOut[0] == 1 && mobA.hurtCalls == 3 && mobB.hurtCalls == 1,
                    "i927: suppress_drops hurt + nested ok");
                check(!Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: mobA cleared after outer return");

                // Combined DMG_EX_AS_PLAYER | DMG_EX_SUPPRESS_DROPS attributes to synth and suppresses drops.
                mobA.lastPlayer = null;
                mobA.onHurt = () -> check(Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: combined suppresses mobA");
                dRc = Mc264FakePlayer.handleHostCall(
                    adapter, HostCallCodec.HC_APPLY_DAMAGE_EX,
                    dmgExReq(201L, 10.0f, HostCallCodec.DMG_EX_AS_PLAYER | HostCallCodec.DMG_EX_SUPPRESS_DROPS, 0),
                    36, dmgOut, dmgOut.length);
                check(dRc == 1 && dmgOut[0] == 1 && mobA.lastPlayer == synth, "i927: combined sets lastPlayer=synth");
                check(!Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: combined clears suppression");
                check(synth.getInventory().isEmpty(), "i927: combined keeps synth inventory empty");

                // Exception thrown inside hurtServer still clears suppression in finally.
                mobA.onHurt = () -> {
                    check(Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: suppressed before throw");
                    throw new IllegalStateException("simulated hurtServer failure");
                };
                boolean caughtHurt = false;
                try {
                    Mc264FakePlayer.handleHostCall(
                        adapter, HostCallCodec.HC_APPLY_DAMAGE_EX,
                        dmgExReq(201L, 10.0f, HostCallCodec.DMG_EX_SUPPRESS_DROPS, 0), 36, dmgOut, dmgOut.length);
                } catch (IllegalStateException expected) {
                    caughtHurt = true;
                }
                mobA.onHurt = null;
                check(caughtHurt, "i927: hurtServer throw propagates");
                check(!Mc264Adapter.shouldSuppressDeathLoot(mobA), "i927: hurtServer throw clears suppression");

                // #1808: DMG_EX_INDIRECT sets directEntity=null, causingEntity=attacker; no-op without attacker.
                dRc = Mc264FakePlayer.handleHostCall(
                    adapter, HostCallCodec.HC_APPLY_DAMAGE_EX, dmgExReq(201L, 5.0f, HostCallCodec.DMG_EX_AS_PLAYER, 0), 36, dmgOut, dmgOut.length);
                check(dRc == 1 && dmgOut[0] == 1 && mobA.lastSource != null
                    && mobA.lastSource.getDirectEntity() != null
                    && mobA.lastSource.getEntity() == mobA.lastSource.getDirectEntity()
                    && mobA.lastSource.isDirect(), "i1808: direct AS_PLAYER sets directEntity == causingEntity");
                dRc = Mc264FakePlayer.handleHostCall(
                    adapter, HostCallCodec.HC_APPLY_DAMAGE_EX,
                    dmgExReq(201L, 5.0f, HostCallCodec.DMG_EX_AS_PLAYER | HostCallCodec.DMG_EX_INDIRECT, 0), 36, dmgOut, dmgOut.length);
                check(dRc == 1 && dmgOut[0] == 1 && mobA.lastSource != null
                    && mobA.lastSource.getDirectEntity() == null
                    && mobA.lastSource.getEntity() != null
                    && !mobA.lastSource.isDirect()
                    && mobA.lastSource.getSourcePosition() == null, "i1808: AS_PLAYER|INDIRECT has null directEntity and non-null causingEntity");
                var dtHolder = mobA.lastSource.typeHolder();
                var dsInd = Mc264FakePlayer.makeDamageSource(dtHolder, mobB, true);
                check(dsInd.getDirectEntity() == null && dsInd.getEntity() == mobB && !dsInd.isDirect()
                    && dsInd.getSourcePosition() == null, "i1808: makeDamageSource indirect");
                var dsDir = Mc264FakePlayer.makeDamageSource(dtHolder, mobB, false);
                check(dsDir.getDirectEntity() == mobB && dsDir.getEntity() == mobB && dsDir.isDirect(),
                    "i1808: makeDamageSource direct");
                var dsNone = Mc264FakePlayer.makeDamageSource(dtHolder, null, true);
                check(dsNone.getDirectEntity() == null && dsNone.getEntity() == null,
                    "i1808: makeDamageSource indirect without attacker is no-op");
                dRc = Mc264FakePlayer.handleHostCall(
                    adapter, HostCallCodec.HC_APPLY_DAMAGE_EX, dmgExReq(201L, 5.0f, HostCallCodec.DMG_EX_INDIRECT, 0), 36, dmgOut, dmgOut.length);
                check(dRc == 1 && dmgOut[0] == 1 && mobA.lastSource != null
                    && mobA.lastSource.getDirectEntity() == null && mobA.lastSource.getEntity() == null,
                    "i1808: INDIRECT without attacker is no-op");

                // Unknown flag bit fails closed without calling hurtServer.
                int beforeBad = mobA.hurtCalls;
                dRc = Mc264FakePlayer.handleHostCall(
                    adapter, HostCallCodec.HC_APPLY_DAMAGE_EX, dmgExReq(201L, 5.0f, 1 << 3, 0), 36, dmgOut, dmgOut.length);
                check(dRc == 1 && dmgOut[0] == 0 && mobA.hurtCalls == beforeBad, "i1808: unknown flag bit 3 rejected");

                // reset() clears any latched suppression entry.
                check(Mc264FakePlayer.pushSuppressDeathLoot(mobA), "i927: push mobA before reset");
                check(Mc264FakePlayer.isDeathLootSuppressed(mobA), "i927: mobA latched before reset");
                Mc264FakePlayer.reset();
                check(!Mc264FakePlayer.isDeathLootSuppressed(mobA), "i927: reset clears latched suppression");

                runIssue1239Checks(alloc, unsafe, adapter, server, overworld);
            } finally {
                Mc264FakePlayer.reset();
                rt.shutdown();
                try (Stream<Path> walk = Files.walk(tmp)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // Best-effort temp cleanup on Windows.
                        }
                    });
                }
            }
        }
    }

    private static void testIssue1239PreChecksAndBytecode() throws IOException {
        byte[] out = new byte[64];
        byte[] pit = new byte[32];
        byte[] pg = new byte[20];
        // Null-adapter, bad-arg, reserved-byte, and too-small checks (routed through Mc264BlockOps and Mc264FakePlayer).
        check(Mc264BlockOps.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, pit, 32, out, 64)
            == HostCallCodec.HC_ERR_UNBOUND, "i1239: pit null adapter via Mc264BlockOps");
        check(Mc264BlockOps.handleHostCall(null, HostCallCodec.HC_PLAYER_GIVE, pg, 20, out, 64)
            == HostCallCodec.HC_ERR_UNBOUND, "i1239: pg null adapter via Mc264BlockOps");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, pit, 32, out, 64) == 8
            && HostCallCodec.getLe64(out, 0) == 0L, "i1239: pit null adapter");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_GIVE, pg, 20, out, 64) == 1
            && out[0] == 0, "i1239: pg null adapter");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, null, 32, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "i1239: pit null in");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, pit, 31, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "i1239: pit short inLen");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, new byte[16], 32, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "i1239: pit short backing array");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, pit, 32, out, 7)
            == HostCallCodec.HC_ERR_TOO_SMALL, "i1239: pit small outCap");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, pit, 32, null, 8)
            == HostCallCodec.HC_ERR_TOO_SMALL, "i1239: pit null out");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, pit, 32, new byte[4], 8)
            == HostCallCodec.HC_ERR_TOO_SMALL, "i1239: pit short out backing");
        pit[20] = 2;
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, pit, 32, out, 8)
            == HostCallCodec.HC_ERR_BAD_ARG, "i1239: pit simulate=2 rejected");
        pit[20] = 0;
        pit[23] = 1;
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER, pit, 32, out, 8)
            == HostCallCodec.HC_ERR_BAD_ARG, "i1239: pit non-zero pad rejected");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_GIVE, null, 20, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "i1239: pg null in");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_GIVE, pg, 19, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "i1239: pg short inLen");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_GIVE, pg, 21, out, 64)
            == HostCallCodec.HC_ERR_BAD_ARG, "i1239: pg long inLen");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_GIVE, pg, 20, out, 0)
            == HostCallCodec.HC_ERR_TOO_SMALL, "i1239: pg small outCap");
        check(Mc264FakePlayer.handleHostCall(null, HostCallCodec.HC_PLAYER_GIVE, pg, 20, null, 1)
            == HostCallCodec.HC_ERR_TOO_SMALL, "i1239: pg null out");
        // #4120: SYNC_OP_PLAYER_TOSS slim-CP wire validation.
        check(Mc264FakePlayer.hcPlayerToss(null, pg, 20, out, 64) == 1 && out[0] == 0, "i4120: null adapter");
        check(Mc264FakePlayer.hcPlayerToss(null, null, 20, out, 64) == HostCallCodec.HC_ERR_BAD_ARG, "i4120: null in");
        check(Mc264FakePlayer.hcPlayerToss(null, pg, 19, out, 64) == HostCallCodec.HC_ERR_BAD_ARG, "i4120: short in");
        check(Mc264FakePlayer.hcPlayerToss(null, pg, 21, out, 64) == HostCallCodec.HC_ERR_BAD_ARG, "i4120: long in");
        check(Mc264FakePlayer.hcPlayerToss(null, pg, 20, out, 0) == HostCallCodec.HC_ERR_TOO_SMALL, "i4120: small out");
        check(Mc264FakePlayer.hcPlayerToss(null, pg, 20, null, 1) == HostCallCodec.HC_ERR_TOO_SMALL, "i4120: null out");

        // Bytecode check: new methods never call Inventory.add (creative voiding), reflection, or client classes.
        try (var in = Mc264PillarOPr2Test.class.getResourceAsStream("Mc264FakePlayer.class")) {
            check(in != null, "i1239: readable Mc264FakePlayer.class");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            Set<String> targetMethods = Set.of(
                "isEligibleInventoryPlayer", "effectiveMaxStack", "mergeIntoPlayerSlot",
                "fillEmptyPlayerSlot", "extractFromPlayerSlot", "applyPlayerInventoryDelta", "applyCarriedDelta",
                "broadcastPlayerInventory", "giveToPlayer", "hcPlayerInventoryTransfer", "hcPlayerGive");
            int seen = 0;
            for (MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!targetMethods.contains(mn) || mm.code().isEmpty()) continue;
                seen++;
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/") && !owner.startsWith("java/lang/invoke/"),
                            "i1239: " + mn + " has no reflection: " + owner + "." + name);
                        check(!owner.startsWith("net/minecraft/client/"),
                            "i1239: " + mn + " has no client ref: " + owner + "." + name);
                        check(!(owner.equals("net/minecraft/world/entity/player/Inventory") && name.equals("add")),
                            "i1239: " + mn + " avoids Inventory.add creative voiding");
                        check(!name.equals("resolveItemStackForUiIcon"),
                            "i1239: " + mn + " never resolves UI render keys");
                    }
                }
            }
            check(seen == targetMethods.size(), "i1239: inspected all " + targetMethods.size() + " methods (got " + seen + ")");
        }
    }

    private static List<String> invokedNames(ClassModel cm, String methodName) {
        List<String> out = new ArrayList<>();
        for (MethodModel mm : cm.methods()) {
            if (!methodName.equals(mm.methodName().stringValue()) || mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : mm.code().get()) {
                if (ce instanceof InvokeInstruction ii) {
                    out.add(ii.name().stringValue());
                }
            }
        }
        return out;
    }

    private static void testIssue927SuppressDropsBytecode() throws Exception {
        ClassLoader cl = Mc264PillarOPr2Test.class.getClassLoader();
        ClassModel fp;
        try (InputStream in = cl.getResourceAsStream("com/marrow/mc264/Mc264FakePlayer.class")) {
            check(in != null, "i927: Mc264FakePlayer.class present");
            fp = ClassFile.of().parse(in.readAllBytes());
        }
        List<String> hcCalls = invokedNames(fp, "hcApplyDamageEx");
        int pushIdx = hcCalls.indexOf("pushSuppressDeathLoot");
        int hurtIdx = hcCalls.indexOf("hurtServer");
        int popIdx = hcCalls.indexOf("popSuppressDeathLoot");
        int clearIdx = hcCalls.indexOf("clearSynthInventory");
        check(pushIdx >= 0 && hurtIdx > pushIdx && popIdx > hurtIdx,
            "i927: hcApplyDamageEx wraps hurtServer with push/popSuppressDeathLoot: " + hcCalls);
        check(clearIdx < 0 || popIdx < clearIdx,
            "i927: hcApplyDamageEx pops suppression before clearSynthInventory: " + hcCalls);
        long popCount = hcCalls.stream().filter("popSuppressDeathLoot"::equals).count();
        check(popCount >= 2, "i927: hcApplyDamageEx pops suppression on both normal and exceptional exits: " + hcCalls);
        check(invokedNames(fp, "popSuppressDeathLoot").contains("remove"),
            "i927: popSuppressDeathLoot removes empty ThreadLocal");
        long resetRemoves = invokedNames(fp, "reset").stream().filter("remove"::equals).count();
        check(resetRemoves >= 2, "i927: reset removes both IN_SYNTH and SUPPRESSED_DMG_EX_DROPS ThreadLocals");

        ClassModel ad;
        try (InputStream in = cl.getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
            check(in != null, "i927: Mc264Adapter.class present");
            ad = ClassFile.of().parse(in.readAllBytes());
        }
        List<String> supCalls = invokedNames(ad, "shouldSuppressDeathLoot");
        check(supCalls.contains("isDeathLootSuppressed"),
            "i927: Mc264Adapter.shouldSuppressDeathLoot delegates non-players to isDeathLootSuppressed");
    }

    private static void testIssue2009LocalC2sDrainBytecode() throws Exception {
        // Bytecode contract on Mc264Adapter (runs on compile-only 18-JAR MARROW_MC264_CP and full runtime CP).
        ClassLoader cl = Mc264PillarOPr2Test.class.getClassLoader();
        ClassModel adapter;
        try (InputStream in = cl.getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
            check(in != null, "i2009: Mc264Adapter.class present");
            adapter = ClassFile.of().parse(in.readAllBytes());
        }
        List<String> schedCalls = invokedNames(adapter, "scheduleC2sDrain");
        check(schedCalls.contains("isServerStoppingOrStopped")
                && schedCalls.contains("isRunning")
                && schedCalls.contains("isStopped")
                && schedCalls.contains("scheduleNetC2sDrain"),
            "i2009: scheduleC2sDrain checks stopping/running/stopped and calls scheduleNetC2sDrain: " + schedCalls);
        check(!invokedNames(adapter, "onClientTick").contains("isPaused"),
            "i2009: onClientTick is not gated on isPaused");
        check(!invokedNames(adapter, "onFrameBegin").contains("isPaused"),
            "i2009: onFrameBegin is not gated on isPaused");

        // Locate defaultNetC2sSender's anonymous class implementing HostCoreRuntime$NetC2sSender.
        ClassModel c2sSender = null;
        for (int i = 1; i <= 64; i++) {
            try (InputStream in = cl.getResourceAsStream("com/marrow/mc264/Mc264Adapter$" + i + ".class")) {
                if (in == null) {
                    continue;
                }
                ClassModel cand = ClassFile.of().parse(in.readAllBytes());
                boolean isC2s = cand.interfaces().stream().anyMatch(
                    itf -> "com/marrow/hostcore/HostCoreRuntime$NetC2sSender".equals(itf.asInternalName()));
                if (isC2s) {
                    c2sSender = cand;
                    break;
                }
            }
        }
        check(c2sSender != null, "i2009: Mc264Adapter NetC2sSender inner class found");
        List<String> notifyCalls = invokedNames(c2sSender, "notifyLocalC2sPending");
        check(notifyCalls.contains("scheduleC2sDrain"),
            "i2009: defaultNetC2sSender.notifyLocalC2sPending calls scheduleC2sDrain: " + notifyCalls);
    }

    private static void testIssue855RefreshActingPlayerGuards() throws Exception {
        // Bytecode contract on Mc264Adapter (runs on compile-only 18-JAR MARROW_MC264_CP).
        byte[] adapterBytes;
        try (InputStream in = Mc264PillarOPr2Test.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
            check(in != null, "i855: Mc264Adapter.class present");
            adapterBytes = in.readAllBytes();
        }
        ClassModel adapter = ClassFile.of().parse(adapterBytes);

        List<String> refreshCalls = invokedNames(adapter, "refreshActingPlayer");
        int rSynth = refreshCalls.indexOf("isSyntheticPlayer");
        int rGate = refreshCalls.indexOf("shouldRefreshActingPlayer");
        int rStream = refreshCalls.indexOf("streamJoinedPlayer");
        check(rSynth >= 0 && rGate > rSynth && rStream > rGate,
            "i855: refreshActingPlayer checks isSyntheticPlayer and shouldRefreshActingPlayer before streamJoinedPlayer: "
                + refreshCalls);

        List<String> useOnCalls = invokedNames(adapter, "onBeforeUseItemOn");
        check(useOnCalls.contains("onBeforeUseItemOnInternal") && !useOnCalls.contains("streamJoinedPlayer"),
            "i855: onBeforeUseItemOn delegates to onBeforeUseItemOnInternal");
        List<String> useOnItemOnlyCalls = invokedNames(adapter, "onBeforeUseItemOnForItemOnly");
        check(useOnItemOnlyCalls.contains("onBeforeUseItemOnInternal") && !useOnItemOnlyCalls.contains("streamJoinedPlayer"),
            "i855: onBeforeUseItemOnForItemOnly delegates to onBeforeUseItemOnInternal");
        List<String> useOnInternalCalls = invokedNames(adapter, "onBeforeUseItemOnInternal");
        check(useOnInternalCalls.contains("refreshActingPlayer") && !useOnInternalCalls.contains("streamJoinedPlayer"),
            "i855: onBeforeUseItemOnInternal routes through refreshActingPlayer");

        // Issue #1400: server-side player-triggered hooks refresh the acting player before dispatch.
        List<String> installCalls = invokedNames(adapter, "install");
        List<String> uninstallCalls = invokedNames(adapter, "uninstall");
        check(installCalls.contains("setNetC2sSenderRefresher"), "i1400: install registers NetC2sSenderRefresher");
        check(uninstallCalls.contains("setNetC2sSenderRefresher"), "i1400: uninstall clears NetC2sSenderRefresher");
        List<String> c2sRefCalls = invokedNames(adapter, "refreshPendingC2sSenders");
        check(c2sRefCalls.contains("isSameThread") && c2sRefCalls.contains("shouldRefreshActingPlayer")
                && c2sRefCalls.contains("refreshActingPlayer"),
            "i1400: refreshPendingC2sSenders checks thread and guard before refreshActingPlayer");
        for (String[] pair : new String[][] {
            { "vetoesCommand", "dispatchCommandExec" },
            { "onEntityInteract", "dispatchEntityInteract" },
            { "onLivingHurt", "dispatchCombatDamageAmount" },
            { "onBeforeDestroyBlock", "onBlockEvent" },
            { "onPlayerDeath", "dispatchPlayerDeath" },
            { "onPlayerRespawn", "dispatchPlayerRespawn" },
            { "onPlayerLeave", "dispatchIfActive" },
        }) {
            List<String> calls = invokedNames(adapter, pair[0]);
            int ri = calls.indexOf("refreshActingPlayer");
            int di = calls.indexOf(pair[1]);
            check(ri >= 0 && di > ri,
                "i1400: Mc264Adapter." + pair[0] + " calls refreshActingPlayer before " + pair[1] + ": " + calls);
        }
        check(!invokedNames(adapter, "onPlayerDeath").contains("streamJoinedPlayer"),
            "i1400: onPlayerDeath routes through refreshActingPlayer");
        check(!invokedNames(adapter, "onPlayerRespawn").contains("streamJoinedPlayer"),
            "i1400: onPlayerRespawn routes through refreshActingPlayer");

        ClassLoader cl1400 = Mc264PillarOPr2Test.class.getClassLoader();
        for (String[] spec : new String[][] {
            { "com/marrow/mc264/Mc264EntityInspect.class", "dispatchDeathEvent", "dispatchServerEvent" },
            { "com/marrow/mc264/Mc264EntityInspect.class", "dispatchEntityInteract", "dispatchServerEvent" },
            { "com/marrow/mc264/Mc264BlockLifecycle.class", "handleAfterStartSleepInBed", "dispatchPlayerSleep" },
            { "com/marrow/mc264/Mc264BlockOps.class", "tryDispatchItemUseFirst", "dispatchItemAction" },
            { "com/marrow/mc264/Mc264BlockOps.class", "onBeforeBlockBreakAction", "onBlockEvent" },
            { "com/marrow/mc264/Mc264ItemComponents.class", "onFinishUsingItem", "dispatchItemUseLifecycle" },
            { "com/marrow/mc264/Mc264ItemComponents.class", "dispatchUseLifecycle", "dispatchItemUseLifecycle" },
            { "com/marrow/mc264/Mc264XpOrbBridge.class", "onPlayerTouch", "dispatchPinned" },
            { "com/marrow/mc264/Mc264EntityTraits.class", "onLivingActuallyHurt", "dispatchLivingDamaged" },
        }) {
            byte[] cb;
            try (InputStream in = cl1400.getResourceAsStream(spec[0])) {
                check(in != null, "i1400: " + spec[0] + " present");
                cb = in.readAllBytes();
            }
            List<String> calls = invokedNames(ClassFile.of().parse(cb), spec[1]);
            int ri = calls.indexOf("refreshActingPlayer");
            int di = calls.indexOf(spec[2]);
            check(ri >= 0 && di > ri,
                "i1400: " + spec[0] + "." + spec[1] + " calls refreshActingPlayer before " + spec[2] + ": " + calls);
        }

        // #1853: onTryMergeToExisting fires XP_ORB_EV_SPAWN (dispatchSpawn) once before scanning nearby orbs.
        {
            byte[] xpBytes;
            try (InputStream in = cl1400.getResourceAsStream("com/marrow/mc264/Mc264XpOrbBridge.class")) {
                check(in != null, "i1853: Mc264XpOrbBridge.class present");
                xpBytes = in.readAllBytes();
            }
            var xpCf = ClassFile.of().parse(xpBytes);
            List<String> tmCalls = invokedNames(xpCf, "onTryMergeToExisting");
            int si = tmCalls.indexOf("dispatchSpawn");
            int gi = tmCalls.indexOf("getEntities");
            int pi = tmCalls.indexOf("dispatchPinned");
            check(si >= 0 && gi > si && pi > gi,
                "i1853: onTryMergeToExisting calls dispatchSpawn before getEntities and dispatchPinned: " + tmCalls);
            List<String> dsCalls = invokedNames(xpCf, "dispatchSpawn");
            check(dsCalls.contains("dispatchPinned"), "i1853: dispatchSpawn delegates to dispatchPinned");
            check(!Mc264XpOrbBridge.onTryMergeToExisting(null, null, 5), "i1853: null level/pos returns false");
            check(!Mc264XpOrbBridge.onTryMergeToExisting(null, null, 0), "i1853: zero value returns false");
        }

        List<String> streamCalls = invokedNames(adapter, "streamJoinedPlayer");
        int sSynth = streamCalls.indexOf("isSyntheticPlayer");
        int sPub = streamCalls.indexOf("publishEntityMirror");
        int sRepub = streamCalls.indexOf("forceRepublishServerPlayerInventory");
        check(sSynth >= 0 && sPub > sSynth && sRepub > sSynth,
            "i855: streamJoinedPlayer guards isSyntheticPlayer before mirroring");

        List<String> repubCalls = invokedNames(adapter, "forceRepublishServerPlayerInventory");
        int fSynth = repubCalls.indexOf("isSyntheticPlayer");
        int fSync = repubCalls.indexOf("syncSinglePlayer");
        int fInv = repubCalls.indexOf("publishPlayerInventory");
        int fFlush = repubCalls.indexOf("flushServerPlayerInvBatch");
        check(fSynth >= 0 && fSync > fSynth && fInv > fSynth && fFlush > fSynth,
            "i855: forceRepublishServerPlayerInventory guards isSyntheticPlayer before publishing");
        check(fSync > fInv && fSync > fFlush,
            "i2215: forceRepublishServerPlayerInventory publishes inventory before MID1 syncSinglePlayer");

        // Runtime gate behavior against a real HostCoreRuntime (dedicated-server mode).
        check(!Mc264Adapter.shouldRefreshActingPlayer(null, false), "i855: null runtime rejected");
        check(!Mc264Adapter.shouldRefreshActingPlayer(null, true), "i855: null runtime + synth rejected");
        Mc264Adapter.refreshActingPlayer(null);

        Path tmp = Files.createTempDirectory("marrow-i855-");
        StubBackend be = new StubBackend(NativeBackend.create());
        HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
        try {
            check(rt.init(0L), "i855: runtime init");
            check(!Mc264Adapter.shouldRefreshActingPlayer(rt, false), "i855: inactive mirror rejected");

            OffHeapRegion fr = rt.hostFrame();
            fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_COMMAND_EXEC | HostAbi.HOOK_ITEM_ACTION);
            fr.putInt(0x1FCL, (int) HostAbi.CAP_WORLD_READ); // HostCoreRuntime.HF_ACTIVE_CAPS_MASK
            rt.syncHooksMask();
            check(rt.isEntityMirrorActive(), "i855: entity mirror active");
            check(Mc264Adapter.shouldRefreshActingPlayer(rt, false), "i855: real player allowed outside dispatch");
            check(!Mc264Adapter.shouldRefreshActingPlayer(rt, true), "i855: synthetic player skipped outside dispatch");

            boolean[] sawDispatch = { false };
            boolean[] sawHostCall = { false };
            rt.setHostSyncCallHandler((op, in, inLen, out, outCap) -> {
                sawHostCall[0] = true;
                check(rt.isInHostCall(), "i855: inside host call");
                check(!Mc264Adapter.shouldRefreshActingPlayer(rt, false), "i855: real player skipped in host call");
                check(!Mc264Adapter.shouldRefreshActingPlayer(rt, true), "i855: synthetic player skipped in host call");
                return 0;
            });
            check(be.boundSyncHandler != null, "i855: host sync handler bound");

            // Standalone host call (no native dispatch).
            check(be.boundSyncHandler.onHostSyncCall(
                HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, new byte[0], 0, new byte[32], 32) == 0,
                "i855: standalone host call rc");
            check(sawHostCall[0], "i855: standalone host call ran");
            check(Mc264Adapter.shouldRefreshActingPlayer(rt, false), "i855: real player restored after host call");

            // Native dispatch + nested host call.
            sawHostCall[0] = false;
            be.onDispatch = hookBit -> {
                sawDispatch[0] = true;
                check(rt.isInNativeDispatch(), "i855: inside native dispatch");
                check(!Mc264Adapter.shouldRefreshActingPlayer(rt, false), "i855: real player skipped in dispatch");
                check(!Mc264Adapter.shouldRefreshActingPlayer(rt, true), "i855: synthetic player skipped in dispatch");
                return be.boundSyncHandler.onHostSyncCall(
                    HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, new byte[0], 0, new byte[32], 32);
            };
            rt.dispatchCommandExec(1L, 4, "probe");
            check(sawDispatch[0] && sawHostCall[0], "i855: nested dispatch and host call ran");
            check(Mc264Adapter.shouldRefreshActingPlayer(rt, false), "i855: real player restored after dispatch");
            check(!Mc264Adapter.shouldRefreshActingPlayer(rt, true), "i855: synthetic player still skipped after dispatch");
        } finally {
            rt.shutdown();
            try (Stream<Path> walk = Files.walk(tmp)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // Best-effort temp cleanup on Windows.
                    }
                });
            }
        }
    }

    private static final class StubBackend implements NativeBackend {
        private final NativeBackend delegate;
        LongToIntFunction onDispatch = hookBit -> 0;
        HostSyncCallHandler boundSyncHandler;

        StubBackend(NativeBackend delegate) {
            this.delegate = delegate;
        }

        @Override public String backendName() { return delegate.backendName(); }
        @Override public long hostCapBit() { return delegate.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public OffHeapRegion allocAligned(long bytes, long align) {
            return delegate.allocAligned(bytes, align);
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public long bindHostSyncCall(HostSyncCallHandler handler) {
            this.boundSyncHandler = handler;
            return handler != null ? 0x51C0_0000L : 0L;
        }
        @Override public int dispatch(long frameAddr, long hookBit) {
            return onDispatch.applyAsInt(hookBit);
        }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 0L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) { return 0; }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
                return 8L;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() { delegate.releaseFence(); }
        @Override public void acquireFence() { delegate.acquireFence(); }
        @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
        @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
    }

    private static void verifyCarrierClass(String resource, boolean forbidClient) {
        try (var in = Mc264PillarOPr2Test.class.getClassLoader().getResourceAsStream(resource)) {
            check(in != null, "found " + resource);
            ClassModel model = ClassFile.of().parse(in.readAllBytes());
            for (var entry : model.constantPool()) {
                if (entry instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                    String name = ce.asInternalName();
                    check(!name.startsWith("java/lang/reflect/") && !name.equals("java/lang/invoke/VarHandle"),
                        resource + " has no reflection: " + name);
                    if (forbidClient) {
                        check(!name.startsWith("net/minecraft/client/")
                            && !name.equals("com/marrow/mc264/Mc264EntityCarrierClient"),
                            resource + " has no client ref: " + name);
                    }
                } else if (entry instanceof java.lang.classfile.constantpool.MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    check(!owner.equals("java/lang/invoke/MethodHandles")
                        && !(owner.equals("java/lang/Class") && mr.name().stringValue().startsWith("getDeclared")),
                        resource + " has no reflective lookup: " + owner + "." + mr.name().stringValue());
                }
            }
        } catch (java.io.IOException ex) {
            throw new AssertionError("[Mc264PillarOPr2Test] read " + resource, ex);
        }
    }

    private static void testEntityTeleportVelAndMirrorUpsert() {
        check(HostCallCodec.ENTITY_TP_REQ_BYTES == 48, "ENTITY_TP_REQ_BYTES == 48");
        check(HostCallCodec.ENTITY_TP_VEL_REQ_BYTES == 72, "ENTITY_TP_VEL_REQ_BYTES == 72");
        check(HostCallCodec.ENTITY_TP_MAX_VEL == 16.0, "ENTITY_TP_MAX_VEL == 16.0");

        // Verify resolveTeleportVelocity for both 48-byte legacy and 72-byte explicit velocity paths.
        net.minecraft.world.phys.Vec3 cur = new net.minecraft.world.phys.Vec3(0.5, -0.25, 1.25);
        net.minecraft.world.phys.Vec3 z = Mc264FakePlayer.resolveTeleportVelocity(false, 0, cur, 0.0, 0.0, 0.0);
        check(z != null && z.x == 0.0 && z.y == 0.0 && z.z == 0.0, "legacy flags=0 zeros velocity");
        net.minecraft.world.phys.Vec3 kept = Mc264FakePlayer.resolveTeleportVelocity(
            false, HostCallCodec.ENTITY_TP_KEEP_VELOCITY, cur, 0.0, 0.0, 0.0);
        check(kept != null && kept.x == 0.5 && kept.y == -0.25 && kept.z == 1.25, "legacy KEEP_VELOCITY preserves velocity");
        net.minecraft.world.phys.Vec3 keptNull = Mc264FakePlayer.resolveTeleportVelocity(
            false, HostCallCodec.ENTITY_TP_KEEP_VELOCITY, null, 0.0, 0.0, 0.0);
        check(keptNull != null && keptNull.x == 0.0 && keptNull.y == 0.0 && keptNull.z == 0.0, "legacy null currentVel falls back to ZERO");
        check(Mc264FakePlayer.resolveTeleportVelocity(false, 1 << 1, cur, 0.0, 0.0, 0.0) == null,
            "legacy unknown flag rejected");

        net.minecraft.world.phys.Vec3 explicit = Mc264FakePlayer.resolveTeleportVelocity(true, 0, cur, 2.5, -1.0, 3.25);
        check(explicit != null && explicit.x == 2.5 && explicit.y == -1.0 && explicit.z == 3.25,
            "explicit finite velocity preserved");
        net.minecraft.world.phys.Vec3 clamped = Mc264FakePlayer.resolveTeleportVelocity(true, 0, cur, 40.0, -25.0, 16.0);
        check(clamped != null && clamped.x == 16.0 && clamped.y == -16.0 && clamped.z == 16.0,
            "explicit velocity clamped to [-16, 16]");
        check(Mc264FakePlayer.resolveTeleportVelocity(true, HostCallCodec.ENTITY_TP_KEEP_VELOCITY, cur, 1.0, 0.0, 0.0) == null,
            "explicit velocity rejects non-zero flags");
        check(Mc264FakePlayer.resolveTeleportVelocity(true, 0, cur, Double.NaN, 0.0, 0.0) == null,
            "explicit velocity rejects NaN X");
        check(Mc264FakePlayer.resolveTeleportVelocity(true, 0, cur, 0.0, Double.POSITIVE_INFINITY, 0.0) == null,
            "explicit velocity rejects +Inf Y");
        check(Mc264FakePlayer.resolveTeleportVelocity(true, 0, cur, 0.0, 0.0, Double.NEGATIVE_INFINITY) == null,
            "explicit velocity rejects -Inf Z");

        // Bytecode check: hcEntityTeleport calls finishEntityTeleport, and finishEntityTeleport calls
        // Mc264Adapter.streamSingleEntity when isEntityMirrorActive() is true (no client class refs).
        try (var in = Mc264PillarOPr2Test.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264FakePlayer.class")) {
            check(in != null, "found Mc264FakePlayer.class");
            ClassModel model = ClassFile.of().parse(in.readAllBytes());
            boolean hcCallsFinish = false;
            boolean finishCallsMirrorActive = false;
            boolean finishCallsStreamSingle = false;
            for (MethodModel mm : model.methods()) {
                String mn = mm.methodName().stringValue();
                if ("hcEntityTeleport".equals(mn)) {
                    var codeOpt = mm.code();
                    if (codeOpt.isPresent()) {
                        for (CodeElement ce : codeOpt.get()) {
                            if (ce instanceof InvokeInstruction inv
                                && "finishEntityTeleport".equals(inv.name().stringValue())) {
                                hcCallsFinish = true;
                            }
                        }
                    }
                } else if ("finishEntityTeleport".equals(mn)) {
                    var codeOpt = mm.code();
                    if (codeOpt.isPresent()) {
                        for (CodeElement ce : codeOpt.get()) {
                            if (ce instanceof InvokeInstruction inv) {
                                String target = inv.name().stringValue();
                                if ("isEntityMirrorActive".equals(target)) finishCallsMirrorActive = true;
                                if ("streamSingleEntity".equals(target)) finishCallsStreamSingle = true;
                            }
                        }
                    }
                }
            }
            check(hcCallsFinish, "hcEntityTeleport invokes finishEntityTeleport");
            check(finishCallsMirrorActive, "finishEntityTeleport checks isEntityMirrorActive");
            check(finishCallsStreamSingle, "finishEntityTeleport invokes streamSingleEntity");
        } catch (java.io.IOException ex) {
            throw new AssertionError("[Mc264PillarOPr2Test] inspect Mc264FakePlayer.class", ex);
        }
    }
}
