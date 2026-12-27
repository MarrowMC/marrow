package com.marrow.mc264;

import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.component.ItemAttributeModifiers;

/**
 * Unit tests for {@code HOOK_ENTITY_SPAWN} ({@link ServerEventCodec}, {@link Mc264SpawnHooks}),
 * {@code MENB} v1 ({@link EntityBase}), and {@code MITX} {@code ATTACK_KNOCKBACK}.
 */
public final class Mc264PillarGPr2Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static int checks;

    private Mc264PillarGPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(Object exp, Object act, String msg) {
        checks++;
        if (!Objects.equals(exp, act)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + exp + ", actual=" + act + ")");
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarGPr2Test.class.getClassLoader();
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) {
        testSpawnEventCodec();
        testMenbDecode();
        testEntityTypeIsLivingPure();
        testSpawnerTryAddPure();
        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            System.out.println("[Mc264PillarGPr2Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarGPr2Test] PASS (" + checks + " pure checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static void testEntityTypeIsLivingPure() {
        checkEq(52, com.marrow.hostcore.HostQueryCodec.OP_ENTITY_TYPE_IS_LIVING, "etil: OP == 52");
        checkEq(8, com.marrow.hostcore.HostQueryCodec.ENTITY_TYPE_IS_LIVING_REQ_BYTES, "etil: req == 8");
        checkEq(1, com.marrow.hostcore.HostQueryCodec.ENTITY_TYPE_IS_LIVING_REPLY_BYTES, "etil: reply == 1");
        long err = com.marrow.hostcore.HostQueryCodec.ERR_NOT_FOUND;
        byte[] req = new byte[8];
        byte[] out = new byte[] { (byte) 0x7F };
        checkEq(err, Mc264SpawnHooks.handleEntityTypeIsLivingQuery(null, out), "etil: null in");
        checkEq(err, Mc264SpawnHooks.handleEntityTypeIsLivingQuery(req, null), "etil: null out");
        checkEq(err, Mc264SpawnHooks.handleEntityTypeIsLivingQuery(new byte[7], out), "etil: short in");
        checkEq(err, Mc264SpawnHooks.handleEntityTypeIsLivingQuery(new byte[9], out), "etil: long in");
        checkEq(err, Mc264SpawnHooks.handleEntityTypeIsLivingQuery(req, new byte[0]), "etil: empty out");
        checkEq(1L, Mc264SpawnHooks.handleEntityTypeIsLivingQuery(req, out), "etil: zero hash rc == 1");

        // --- #1644: Data.entity_attr_default framing & zero-hash guards ---
        checkEq(57, com.marrow.hostcore.HostQueryCodec.OP_ENTITY_ATTR_DEFAULT, "ead: OP == 57");
        checkEq(16, com.marrow.hostcore.HostQueryCodec.ENTITY_ATTR_DEFAULT_REQ_BYTES, "ead: req == 16");
        checkEq(9, com.marrow.hostcore.HostQueryCodec.ENTITY_ATTR_DEFAULT_REPLY_BYTES, "ead: reply == 9");
        byte[] eadReq = new byte[16];
        byte[] eadOut = new byte[9];
        eadOut[0] = (byte) 0x55;
        checkEq(err, Mc264SpawnHooks.handleEntityAttrDefaultQuery(null, eadOut), "ead: null in");
        checkEq(err, Mc264SpawnHooks.handleEntityAttrDefaultQuery(eadReq, null), "ead: null out");
        checkEq(err, Mc264SpawnHooks.handleEntityAttrDefaultQuery(new byte[15], eadOut), "ead: short in");
        checkEq(err, Mc264SpawnHooks.handleEntityAttrDefaultQuery(new byte[17], eadOut), "ead: long in");
        checkEq(err, Mc264SpawnHooks.handleEntityAttrDefaultQuery(eadReq, new byte[8]), "ead: short out");
        checkEq(9L, Mc264SpawnHooks.handleEntityAttrDefaultQuery(eadReq, eadOut), "ead: zero hashes rc == 9");
        checkEq(0, (int) eadOut[0], "ead: zero hashes -> absent");

        // --- #1718: Data.effect_info framing, zero-hash guards, and RGBA encoding ---
        checkEq(58, com.marrow.hostcore.HostQueryCodec.OP_EFFECT_INFO, "ei: OP == 58");
        checkEq(8, com.marrow.hostcore.HostQueryCodec.EFFECT_INFO_REQ_BYTES, "ei: req == 8");
        checkEq(8, com.marrow.hostcore.HostQueryCodec.EFFECT_INFO_REPLY_BYTES, "ei: reply == 8");
        byte[] eiReq = new byte[8];
        byte[] eiOut = new byte[8];
        eiOut[0] = (byte) 0x55;
        checkEq(err, Mc264SpawnHooks.handleEffectInfoQuery(null, eiOut), "ei: null in");
        checkEq(err, Mc264SpawnHooks.handleEffectInfoQuery(eiReq, null), "ei: null out");
        checkEq(err, Mc264SpawnHooks.handleEffectInfoQuery(new byte[7], eiOut), "ei: short in");
        checkEq(err, Mc264SpawnHooks.handleEffectInfoQuery(new byte[9], eiOut), "ei: long in");
        checkEq(err, Mc264SpawnHooks.handleEffectInfoQuery(eiReq, new byte[7]), "ei: short out");
        checkEq(8L, Mc264SpawnHooks.handleEffectInfoQuery(eiReq, eiOut), "ei: zero hash rc == 8");
        checkEq(0, (int) eiOut[0], "ei: zero hash -> absent");
        checkEq(null, Mc264SpawnHooks.resolveMobEffectByHash(0L), "ei: resolve 0 -> null");
        checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_BENEFICIAL, Mc264SpawnHooks.mapEffectCategory(net.minecraft.world.effect.MobEffectCategory.BENEFICIAL), "ei: cat ben");
        checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_HARMFUL, Mc264SpawnHooks.mapEffectCategory(net.minecraft.world.effect.MobEffectCategory.HARMFUL), "ei: cat harm");
        checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_NEUTRAL, Mc264SpawnHooks.mapEffectCategory(net.minecraft.world.effect.MobEffectCategory.NEUTRAL), "ei: cat neut");
        checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_NEUTRAL, Mc264SpawnHooks.mapEffectCategory(null), "ei: cat null");
        checkEq(8L, Mc264SpawnHooks.encodeEffectInfoRaw(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_HARMFUL, 0xAA12_3456, true, eiOut), "ei: encode raw len");
        checkEq(1, eiOut[0] & 0xFF, "ei: present");
        checkEq(1, eiOut[1] & 0xFF, "ei: harmful");
        checkEq(1, eiOut[2] & 0xFF, "ei: instant");
        checkEq(0, eiOut[3] & 0xFF, "ei: reserved 0");
        int eiRgba = (eiOut[4] & 0xFF) | ((eiOut[5] & 0xFF) << 8) | ((eiOut[6] & 0xFF) << 16) | ((eiOut[7] & 0xFF) << 24);
        checkEq(0x1234_56FF, eiRgba, "ei: opaque 0xRRGGBBAA");
        checkEq((byte) 0, out[0], "etil: zero hash -> 0");
        checkEq(null, Mc264SpawnHooks.resolveEntityTypeByHash(0L), "etil: resolve 0 -> null");
        check(!Mc264SpawnHooks.isEntityTypeLiving(null), "etil: null type -> false");

        // Bytecode audit: Mc264SpawnHooks uses zero reflection and Mc264ItemComponents routes case 52 directly (common, not client-only).
        try (java.io.InputStream is = Mc264PillarGPr2Test.class.getResourceAsStream("Mc264SpawnHooks.class")) {
            check(is != null, "etil: readable Mc264SpawnHooks.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean callsDefaultAttrs = false;
            boolean callsMarrowAttrs = false;
            boolean callsReflect = false;
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                if (!mn.equals("handleEntityTypeIsLivingQuery")
                    && !mn.equals("resolveEntityTypeByHash")
                    && !mn.equals("buildTypeHashIndex")
                    && !mn.equals("isEntityTypeLiving")) {
                    continue;
                }
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (owner.equals("net/minecraft/world/entity/ai/attributes/DefaultAttributes")
                            && name.equals("hasSupplier")) {
                            callsDefaultAttrs = true;
                        }
                        if (owner.equals("com/marrow/mc264/Mc264Adapter")
                            && name.equals("hasMarrowEntityAttributes")) {
                            callsMarrowAttrs = true;
                        }
                        if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) {
                            callsReflect = true;
                        }
                    }
                }
            }
            check(callsDefaultAttrs, "etil: calls DefaultAttributes.hasSupplier");
            check(callsMarrowAttrs, "etil: calls Mc264Adapter.hasMarrowEntityAttributes");
            check(!callsReflect, "etil: zero reflection");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("etil: failed reading Mc264SpawnHooks.class", ioe);
        }

        try (java.io.InputStream is = Mc264PillarGPr2Test.class.getResourceAsStream("Mc264ItemComponents.class")) {
            check(is != null, "etil: readable Mc264ItemComponents.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean hasCase52 = false;
            boolean callsHandler = false;
            boolean hasCase58 = false;
            boolean callsEffectHandler = false;
            for (var mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("handle") || mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.TableSwitchInstruction ts) {
                        for (var c : ts.cases()) {
                            if (c.caseValue() == com.marrow.hostcore.HostQueryCodec.OP_ENTITY_TYPE_IS_LIVING) hasCase52 = true;
                            if (c.caseValue() == com.marrow.hostcore.HostQueryCodec.OP_EFFECT_INFO) hasCase58 = true;
                        }
                    } else if (ce instanceof java.lang.classfile.instruction.LookupSwitchInstruction ls) {
                        for (var c : ls.cases()) {
                            if (c.caseValue() == com.marrow.hostcore.HostQueryCodec.OP_ENTITY_TYPE_IS_LIVING) hasCase52 = true;
                            if (c.caseValue() == com.marrow.hostcore.HostQueryCodec.OP_EFFECT_INFO) hasCase58 = true;
                        }
                    } else if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264SpawnHooks")) {
                        if (inv.name().stringValue().equals("handleEntityTypeIsLivingQuery")) callsHandler = true;
                        if (inv.name().stringValue().equals("handleEffectInfoQuery")) callsEffectHandler = true;
                    }
                }
            }
            check(hasCase52 && callsHandler, "etil: Mc264ItemComponents.handle routes case 52 to Mc264SpawnHooks");
            check(hasCase58 && callsEffectHandler, "ei: Mc264ItemComponents.handle routes case 58 to Mc264SpawnHooks");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("etil: failed reading Mc264ItemComponents.class", ioe);
        }
    }

    private static void testSpawnerTryAddPure() {
        checkEq(4, ServerEventCodec.SPAWN_KIND_FINALIZE, "i1282: SPAWN_KIND_FINALIZE == 4");
        checkEq(5, ServerEventCodec.SPAWN_KIND_ADDED, "i1520: SPAWN_KIND_ADDED == 5");
        checkEq(5, ServerEventCodec.SPAWN_KIND_MAX, "i1520: SPAWN_KIND_MAX == 5");
        check(!Mc264SpawnHooks.shouldVetoAddFreshEntity(null, null), "i1520: add null -> false");
        check(!Mc264SpawnHooks.shouldVetoMobConvert(null, null, null), "i1520: convert null -> false");
        check(!Mc264SpawnHooks.onCheckedAddFreshEntity(null, null), "i1520: checked add null -> false");
        check(!Mc264SpawnHooks.onSummonCommandTryAddEntity(null, null), "i1520: summon null -> false");
        check(Mc264SpawnHooks.onEntityTypeCreateReason(null, null) == null, "i1520: createReason null -> null");
        byte[] addBuf = new byte[48];
        checkEq(48, ServerEventCodec.encodeEntitySpawnEvent(addBuf, 0, ServerEventCodec.SPAWN_KIND_ADDED, 13, 0, ServerEventCodec.SPAWN_FLAG_BABY, 0, 0, 0x1234, 99L, 1.0, 2.0, 3.0), "i1520: encode ADDED");
        checkEq((byte) 5, addBuf[0], "i1520: ADDED kind byte");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEvent(addBuf, 0, 6, 0, 0, 0, 0, 0, 0, 99L, 0.0, 0.0, 0.0), "i1520: reject kind 6");
        check(!Mc264SpawnHooks.onBaseSpawnerTryAddEntity(null, null, null, null), "i1282: base null -> false");
        // #1918: null-safe and zero-leak idle fast path (18-JAR safe).
        Mc264SpawnHooks.onBaseSpawnerServerTickHead(null);
        Mc264SpawnHooks.onBaseSpawnerServerTickBeginLoop(null);
        Mc264SpawnHooks.onBaseSpawnerDelay(null);
        Mc264SpawnHooks.onBaseSpawnerServerTickReturn(null, null, null);
        Mc264SpawnHooks.onBaseSpawnerServerTickExit(null);
        checkEq(0, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: idle count 0");
        check(!Mc264SpawnHooks.onTrialSpawnerTryAddEntity(null, null, null), "i1282: trial null -> false");

        // Bytecode audit: exact hook descriptors, zero reflection, zero client-only references, no legacy finalize hooks.
        try (java.io.InputStream is = Mc264PillarGPr2Test.class.getResourceAsStream("Mc264SpawnHooks.class")) {
            check(is != null, "i1282: readable Mc264SpawnHooks.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean hasBase = false;
            boolean hasTrial = false;
            boolean hasLegacy = false;
            boolean callsReflect = false;
            boolean refsClient = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce
                    && ce.asInternalName().startsWith("net/minecraft/client/")) {
                    refsClient = true;
                }
            }
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                String md = mm.methodType().stringValue();
                if (mn.equals("onBaseSpawnerTryAddEntity")
                    && md.equals(com.marrow.hostcore.Mc264Hooks.DESC_ON_BASE_SPAWNER_TRY_ADD_ENTITY)) {
                    hasBase = true;
                } else if (mn.equals("onTrialSpawnerTryAddEntity")
                    && md.equals(com.marrow.hostcore.Mc264Hooks.DESC_ON_TRIAL_SPAWNER_TRY_ADD_ENTITY)) {
                    hasTrial = true;
                } else if (mn.equals("onBaseSpawnerFinalizeSpawn") || mn.equals("onTrialSpawnerFinalizeSpawn")) {
                    hasLegacy = true;
                }
                if (mm.code().isEmpty()) continue;
                if (mn.equals("onBaseSpawnerTryAddEntity")
                    || mn.equals("onTrialSpawnerTryAddEntity")
                    || mn.equals("dispatchSpawnerEntityAdded")
                    || mn.equals("dispatchFinalizeSpawn")) {
                    for (var ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            String owner = inv.owner().asInternalName();
                            if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) {
                                callsReflect = true;
                            }
                        }
                    }
                }
            }
            check(hasBase, "i1282: onBaseSpawnerTryAddEntity matches descriptor");
            check(hasTrial, "i1282: onTrialSpawnerTryAddEntity matches descriptor");
            check(!hasLegacy, "i1282: legacy spawner finalizeSpawn hooks removed");
            check(!callsReflect, "i1282: zero reflection in spawner add hooks");
            check(!refsClient, "i1282: Mc264SpawnHooks is dedicated-server safe");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("i1282: failed reading Mc264SpawnHooks.class", ioe);
        }

        // Patch and verify real 26.4.1 BaseSpawner and TrialSpawner on both dedicated server and client.
        ClassLoader cl = Mc264PillarGPr2Test.class.getClassLoader();
        var resolver = java.lang.classfile.ClassHierarchyResolver.ofResourceParsing(cl)
            .orElse(java.lang.classfile.ClassHierarchyResolver.defaultResolver());
        for (boolean dedicated : new boolean[] { true, false }) {
            verifySpawnerPatch(
                cl, resolver, dedicated,
                com.marrow.hostcore.Mc264Hooks.CLS_BASE_SPAWNER,
                "serverTick", "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                "onBaseSpawnerTryAddEntity", com.marrow.hostcore.Mc264Hooks.DESC_ON_BASE_SPAWNER_TRY_ADD_ENTITY,
                "onBaseSpawnerCheckObstruction");
            verifySpawnerPatch(
                cl, resolver, dedicated,
                com.marrow.hostcore.Mc264Hooks.CLS_TRIAL_SPAWNER,
                "spawnMob", "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Ljava/util/Optional;",
                "onTrialSpawnerTryAddEntity", com.marrow.hostcore.Mc264Hooks.DESC_ON_TRIAL_SPAWNER_TRY_ADD_ENTITY,
                "onTrialSpawnerCheckRules");
        }
    }

    private static void verifySpawnerPatch(
        ClassLoader cl,
        java.lang.classfile.ClassHierarchyResolver resolver,
        boolean dedicated,
        String internalName,
        String methodName,
        String methodDesc,
        String expectedAddHook,
        String expectedAddDesc,
        String expectedCheckHook
    ) {
        String tag = "i1282[" + internalName + ",ded=" + dedicated + "]";
        try (java.io.InputStream is = cl.getResourceAsStream(internalName + ".class")) {
            check(is != null, tag + ": readable class");
            byte[] raw = is.readAllBytes();
            byte[] patched = com.marrow.hostcore.Mc264Hooks.patchClass(internalName, raw, dedicated, resolver);
            check(patched != null, tag + ": patched");
            var cf = java.lang.classfile.ClassFile.of(
                java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(resolver));
            var errs = cf.verify(patched);
            check(errs.isEmpty(), tag + ": verify errors=" + errs);
            int addHookCalls = 0;
            int rawAddCalls = 0;
            int checkHookCalls = 0;
            int vanillaFinalizeCalls = 0;
            int hookedFinalizeCalls = 0;
            for (var mm : cf.parse(patched).methods()) {
                if (!mm.methodName().stringValue().equals(methodName)
                    || !mm.methodType().stringValue().equals(methodDesc)
                    || mm.code().isEmpty()) {
                    continue;
                }
                for (var ce : mm.code().get()) {
                    if (!(ce instanceof java.lang.classfile.instruction.InvokeInstruction inv)) continue;
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    String desc = inv.type().stringValue();
                    if (owner.equals(com.marrow.hostcore.Mc264Hooks.SPAWN_HOOKS)
                        && name.equals(expectedAddHook) && desc.equals(expectedAddDesc)) {
                        addHookCalls++;
                    } else if (owner.equals(com.marrow.hostcore.Mc264Hooks.CLS_SERVER_LEVEL)
                        && name.equals("tryAddFreshEntityWithPassengers")) {
                        rawAddCalls++;
                    } else if (owner.equals(com.marrow.hostcore.Mc264Hooks.SPAWN_HOOKS)
                        && name.equals(expectedCheckHook)) {
                        checkHookCalls++;
                    } else if (owner.equals("net/minecraft/world/entity/Mob") && name.equals("finalizeSpawn")) {
                        vanillaFinalizeCalls++;
                    } else if (owner.equals(com.marrow.hostcore.Mc264Hooks.SPAWN_HOOKS)
                        && name.endsWith("FinalizeSpawn")) {
                        hookedFinalizeCalls++;
                    }
                }
            }
            checkEq(1, addHookCalls, tag + ": 1 add-hook call");
            checkEq(0, rawAddCalls, tag + ": 0 raw tryAddFreshEntityWithPassengers calls");
            checkEq(1, checkHookCalls, tag + ": 1 check-hook call");
            checkEq(1, vanillaFinalizeCalls, tag + ": 1 direct vanilla Mob.finalizeSpawn call");
            checkEq(0, hookedFinalizeCalls, tag + ": 0 hooked finalizeSpawn calls");
        } catch (java.io.IOException ioe) {
            throw new AssertionError(tag + ": IO error", ioe);
        }
    }

    private static void testSpawnEventCodec() {
        checkEq(1L << 54, HostAbi.HOOK_ENTITY_SPAWN, "HOOK_ENTITY_SPAWN bit 54");
        byte[] buf = new byte[48];
        long h = Xxh64.hash("minecraft:zombie");
        int n = ServerEventCodec.encodeEntitySpawnEvent(
            buf, 0, ServerEventCodec.SPAWN_KIND_VILLAGE_SIEGE, 7, 0,
            ServerEventCodec.SPAWN_FLAG_CHUNK_GEN | 0x100, -1, 12, h, 1.5, 64.0, -3.25);
        checkEq(48, n, "encoded 48 B");
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        checkEq((byte) 3, buf[0], "kind");
        checkEq((byte) 7, buf[1], "reason");
        checkEq((byte) 0, buf[2], "category");
        checkEq((byte) ServerEventCodec.SPAWN_FLAG_CHUNK_GEN, buf[3], "flags masked");
        checkEq(-1, bb.getInt(4), "dim");
        checkEq(12, bb.getInt(8), "playerId");
        checkEq(0, bb.getInt(12), "pad");
        checkEq(h, bb.getLong(16), "typeHash");
        checkEq(1.5, bb.getDouble(24), "x");
        checkEq(64.0, bb.getDouble(32), "y");
        checkEq(-3.25, bb.getDouble(40), "z");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEvent(buf, 0, 99, 0, 0, 0, 0, 0, h, 0, 0, 0), "reject bad kind");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEvent(buf, 0, 0, 19, 0, 0, 0, 0, h, 0, 0, 0), "reject bad reason");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEvent(buf, 0, 0, 0, 8, 0, 0, 0, h, 0, 0, 0), "reject bad cat");

        // #1054: 60-byte EntitySpawnEvent + trailing spawner BlockPos (48 B prefix unchanged).
        checkEq(12, ServerEventCodec.ENTITY_SPAWN_SOURCE_BYTES, "source 12 B");
        checkEq(60, ServerEventCodec.ENTITY_SPAWN_EVENT_WITH_SOURCE_BYTES, "event+source 60 B");
        byte[] buf64 = new byte[64];
        int padBits = Float.floatToRawIntBits(0.75f);
        int n60 = ServerEventCodec.encodeEntitySpawnEventWithSource(
            buf64, 4, ServerEventCodec.SPAWN_KIND_FINALIZE, 2, 0,
            ServerEventCodec.SPAWN_FLAG_HARD | ServerEventCodec.SPAWN_FLAG_BABY,
            0, 77, padBits, h, 10.5, 64.0, -2.5, Integer.MIN_VALUE, -64, Integer.MAX_VALUE);
        checkEq(60, n60, "encoded 60 B at offset 4");
        ByteBuffer bb64 = ByteBuffer.wrap(buf64).order(ByteOrder.LITTLE_ENDIAN);
        checkEq((byte) ServerEventCodec.SPAWN_KIND_FINALIZE, buf64[4], "src kind");
        checkEq((byte) 2, buf64[5], "src reason");
        checkEq(77, bb64.getInt(12), "src mob id");
        checkEq(padBits, bb64.getInt(16), "src finalize padWord");
        checkEq(Integer.MIN_VALUE, bb64.getInt(52), "src x");
        checkEq(-64, bb64.getInt(56), "src y");
        checkEq(Integer.MAX_VALUE, bb64.getInt(60), "src z");
        // Non-finalize zeroes padWord.
        checkEq(60, ServerEventCodec.encodeEntitySpawnEventWithSource(
            buf64, 0, ServerEventCodec.SPAWN_KIND_CHECK, 16, 0, 0, 1, 0, padBits, h, 0, 0, 0, 100, 20, -300),
            "encoded trial spawner check 60 B");
        checkEq(0, bb64.getInt(12), "check zeroes padWord");
        checkEq(100, bb64.getInt(48), "trial src x");
        checkEq(20, bb64.getInt(52), "trial src y");
        checkEq(-300, bb64.getInt(56), "trial src z");
        // Bounds and argument validation.
        checkEq(0, ServerEventCodec.encodeEntitySpawnEventWithSource(
            null, 0, 0, 2, 0, 0, 0, 0, 0, h, 0, 0, 0, 1, 2, 3), "reject null dst");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEventWithSource(
            buf64, -1, 0, 2, 0, 0, 0, 0, 0, h, 0, 0, 0, 1, 2, 3), "reject neg off");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEventWithSource(
            new byte[59], 0, 0, 2, 0, 0, 0, 0, 0, h, 0, 0, 0, 1, 2, 3), "reject 59 B dst");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEventWithSource(
            buf64, 5, 0, 2, 0, 0, 0, 0, 0, h, 0, 0, 0, 1, 2, 3), "reject overflow off");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEventWithSource(
            buf64, 0, 99, 2, 0, 0, 0, 0, 0, h, 0, 0, 0, 1, 2, 3), "reject bad kind with src");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEventWithSource(
            buf64, 0, 0, 19, 0, 0, 0, 0, 0, h, 0, 0, 0, 1, 2, 3), "reject bad reason with src");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEventWithSource(
            buf64, 0, 0, 2, 8, 0, 0, 0, 0, h, 0, 0, 0, 1, 2, 3), "reject bad cat with src");
    }

    private static byte[] buildMenbMcnt(int ver, int kind, int particles, long itemHash) {
        byte[] id = "fd:rotten_tomato".getBytes(StandardCharsets.UTF_8);
        int entOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = entOff + McntDefs.STRIDE_ENTITY;
        int menbOff = (poolOff + id.length + 7) & ~7;
        int total = menbOff + EntityBase.HEADER_BYTES + EntityBase.ENTRY_STRIDE;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, EntityBase.CONTENT_FLAG_ENTITY_BASES);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, id.length);
        int dir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_ENTITY * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(dir, entOff);
        bb.putInt(dir + 4, 1);
        bb.putInt(dir + 8, McntDefs.STRIDE_ENTITY);
        bb.putInt(EntityBase.MCNT_MENB_DIR_EXT_OFF, menbOff);

        bb.putLong(entOff, Xxh64.hash("fd:rotten_tomato"));
        bb.putInt(entOff + 8, 0);
        bb.putInt(entOff + 12, id.length);
        bb.putFloat(entOff + 16, 0.25f);
        bb.putFloat(entOff + 20, 0.25f);
        System.arraycopy(id, 0, raw, poolOff, id.length);

        bb.putInt(menbOff, EntityBase.MAGIC);
        bb.putShort(menbOff + 4, (short) ver);
        bb.putShort(menbOff + 6, (short) EntityBase.ENTRY_STRIDE);
        bb.putInt(menbOff + 8, 1);
        int rec = menbOff + EntityBase.HEADER_BYTES;
        bb.putInt(rec, 0);
        raw[rec + 4] = (byte) kind;
        raw[rec + 5] = (byte) particles;
        raw[rec + 6] = (byte) EntityBase.FLAG_FULL_BRIGHT;
        bb.putFloat(rec + 8, 0.0f);
        bb.putFloat(rec + 12, 0.03f);
        bb.putFloat(rec + 16, 1.25f);
        bb.putLong(rec + 24, itemHash);
        bb.putLong(rec + 32, Xxh64.hash("fd:hit"));
        return raw;
    }

    private static void testMenbDecode() {
        long ih = Xxh64.hash("fd:rotten_tomato");
        McntDefs.EntityDef[] defs = McntDefs.parseEntities(buildMenbMcnt(1, EntityBase.KIND_THROWN_ITEM, 12, ih));
        checkEq(1, defs.length, "1 entity");
        check(defs[0].base.isThrownItem(), "isThrownItem");
        checkEq(12, defs[0].base.breakParticleCount, "12 particles");
        check(defs[0].base.fullBright(), "fullBright");
        checkEq(1.25f, defs[0].base.effectiveRenderScale(), "scale");
        checkEq(ih, defs[0].base.defaultItemHash, "defaultItemHash");

        for (byte[] bad : List.of(
            buildMenbMcnt(2, 1, 12, ih),
            buildMenbMcnt(1, 0, 12, ih),
            buildMenbMcnt(1, 1, 65, ih),
            buildMenbMcnt(1, 1, 12, 0L)
        )) {
            boolean threw = false;
            try { McntDefs.parseEntities(bad); } catch (IllegalArgumentException ex) { threw = true; }
            check(threw, "MENB rejects malformed");
        }
    }

    private static final class BootstrapRunner {
        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            // Enum ordinal parity with packages/sdk/entity_spawn.blood.
            checkEq(19, EntitySpawnReason.values().length, "19 EntitySpawnReason values");
            checkEq(0, EntitySpawnReason.NATURAL.ordinal(), "NATURAL=0");
            checkEq(2, EntitySpawnReason.SPAWNER.ordinal(), "SPAWNER=2");
            checkEq(15, EntitySpawnReason.PATROL.ordinal(), "PATROL=15");
            checkEq(16, EntitySpawnReason.TRIAL_SPAWNER.ordinal(), "TRIAL_SPAWNER=16");
            checkEq(18, EntitySpawnReason.DIMENSION_TRAVEL.ordinal(), "DIMENSION_TRAVEL=18");
            checkEq(8, MobCategory.values().length, "8 MobCategory values");
            checkEq(0, MobCategory.MONSTER.ordinal(), "MONSTER=0");
            checkEq(7, MobCategory.MISC.ordinal(), "MISC=7");

            // Packed entity type categories.
            int z = Mc264SpawnHooks.packEntityTypeCategory(EntityTypes.ZOMBIE) & 0xFF;
            checkEq(MobCategory.MONSTER.ordinal(), z & 0x0F, "zombie MONSTER");
            check((z & Mc264SpawnHooks.ENT_CAT_FLAG_FRIENDLY) == 0, "zombie not friendly");
            check((z & Mc264SpawnHooks.ENT_CAT_FLAG_CAN_SUMMON) != 0, "zombie summonable");
            int c = Mc264SpawnHooks.packEntityTypeCategory(EntityTypes.COW) & 0xFF;
            checkEq(MobCategory.CREATURE.ordinal(), c & 0x0F, "cow CREATURE");
            check((c & Mc264SpawnHooks.ENT_CAT_FLAG_FRIENDLY) != 0, "cow friendly");
            check((c & Mc264SpawnHooks.ENT_CAT_FLAG_PERSISTENT) != 0, "cow persistent");
            int bl = Mc264SpawnHooks.packEntityTypeCategory(EntityTypes.BLAZE) & 0xFF;
            check((bl & Mc264SpawnHooks.ENT_CAT_FLAG_FIRE_IMMUNE) != 0, "blaze fireImmune");

            // Host query matches BuiltInRegistries.ENTITY_TYPE size (probe + full).
            byte[] probe = new byte[4];
            long prc = Mc264SpawnHooks.handleEntityTypeCategoriesQuery(new byte[4], probe);
            checkEq(4L, prc, "probe returns 4 header bytes");
            int total = ByteBuffer.wrap(probe).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
            checkEq(BuiltInRegistries.ENTITY_TYPE.size(), total, "probe total == registry size");
            byte[] full = new byte[4 + total];
            checkEq((long) (4 + total), Mc264SpawnHooks.handleEntityTypeCategoriesQuery(new byte[4], full), "full query");

            // MITX ATTACK_KNOCKBACK -100 milli -> -0.1 modifier on MAINHAND.
            ItemExtras knifeEx = new ItemExtras(
                ItemExtras.FLAG_HAS_ATTACK_KNOCKBACK, 0f, 0, 0, 0, 0, 0, 0, 0, -100,
                "", "", "", "", "", "", "", "", "", List.of(), List.of());
            ItemDef88 knife = new ItemDef88(
                0, "fd:iron_knife", Xxh64.hash("fd:iron_knife"), 0, 0, 1, 14, 250,
                0, ItemDef88.ITEM_WEAPON, 2, 0, 3.5f, -2.0f, 0f, 0f, 0f, 0f,
                0, 0, 0f, 0, 0L, 0, 0, McntDefs.CREATIVE_TAB_UNASSIGNED, 0).withExtras(knifeEx);
            RecProps rp = new RecProps();
            Mc264ItemProps.applyItemProperties(rp, knife, new HostDiagRing());
            ItemAttributeModifiers mods = rp.map.build().get(DataComponents.ATTRIBUTE_MODIFIERS);
            check(mods != null, "knife has ATTRIBUTE_MODIFIERS");
            boolean foundKb = mods.modifiers().stream().anyMatch(e ->
                e.attribute().equals(Attributes.ATTACK_KNOCKBACK)
                    && Math.abs(e.modifier().amount() - (-0.1d)) < 1e-9);
            check(foundKb, "knife has ATTACK_KNOCKBACK -0.1");

            // Runtime jigsaw_pool_add rejects null/invalid args cleanly.
            check(!Mc264WorldgenAdditions.addRuntimePoolAddition(null, "minecraft:a", "b:c", 1, 0, 0L, 0, 0, null),
                "jigsaw rejects null RegistryAccess");

            testSpawnerSourceScope();
            testSpawnerTryAddBootstrapped();
            testEntityTypeIsLivingBootstrapped();
            testEntityAttrDefaultBootstrapped();
        }

        private static Double queryAttrDefault(long typeHash, long attrHash) {
            byte[] req = new byte[16];
            ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).putLong(0, typeHash).putLong(8, attrHash);
            byte[] out = new byte[9];
            out[0] = (byte) 0x55;
            long rc = Mc264SpawnHooks.handleEntityAttrDefaultQuery(req, out);
            checkEq(9L, rc, "ead: query rc == 9");
            check(out[0] == 0 || out[0] == 1, "ead: present byte is 0 or 1");
            if (out[0] == 0) return null;
            return Double.valueOf(Double.longBitsToDouble(ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).getLong(1)));
        }

        private static void testEntityAttrDefaultBootstrapped() {
            Mc264SpawnHooks.resetCache();
            long maxHealth = Xxh64.hash("minecraft:max_health");
            long flyingSpeed = Xxh64.hash("minecraft:flying_speed");
            // #1718: real 26.4.1 BuiltInRegistries.MOB_EFFECT lookups + cache reset.
            Mc264SpawnHooks.resetCache();
            byte[] effReq = new byte[8];
            byte[] effOut = new byte[8];
            ByteBuffer.wrap(effReq).order(ByteOrder.LITTLE_ENDIAN).putLong(0, Xxh64.hash("minecraft:speed"));
            checkEq(8L, Mc264SpawnHooks.handleEffectInfoQuery(effReq, effOut), "ei live: speed rc");
            checkEq(1, effOut[0] & 0xFF, "ei live: speed present");
            checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_BENEFICIAL, effOut[1], "ei live: speed beneficial");
            checkEq(0, effOut[2] & 0xFF, "ei live: speed not instant");
            checkEq(0xFF, effOut[4] & 0xFF, "ei live: speed alpha 0xFF");
            ByteBuffer.wrap(effReq).order(ByteOrder.LITTLE_ENDIAN).putLong(0, Xxh64.hash("minecraft:wither"));
            checkEq(8L, Mc264SpawnHooks.handleEffectInfoQuery(effReq, effOut), "ei live: wither rc");
            checkEq(1, effOut[0] & 0xFF, "ei live: wither present");
            checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_HARMFUL, effOut[1], "ei live: wither harmful");
            checkEq(0, effOut[2] & 0xFF, "ei live: wither not instant");
            ByteBuffer.wrap(effReq).order(ByteOrder.LITTLE_ENDIAN).putLong(0, Xxh64.hash("minecraft:glowing"));
            checkEq(8L, Mc264SpawnHooks.handleEffectInfoQuery(effReq, effOut), "ei live: glowing rc");
            checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_NEUTRAL, effOut[1], "ei live: glowing neutral");
            ByteBuffer.wrap(effReq).order(ByteOrder.LITTLE_ENDIAN).putLong(0, Xxh64.hash("minecraft:instant_health"));
            checkEq(8L, Mc264SpawnHooks.handleEffectInfoQuery(effReq, effOut), "ei live: instant_health rc");
            checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_BENEFICIAL, effOut[1], "ei live: instant_health beneficial");
            checkEq(1, effOut[2] & 0xFF, "ei live: instant_health instant");
            ByteBuffer.wrap(effReq).order(ByteOrder.LITTLE_ENDIAN).putLong(0, Xxh64.hash("marrow_test:no_such_effect"));
            checkEq(8L, Mc264SpawnHooks.handleEffectInfoQuery(effReq, effOut), "ei live: unknown rc");
            checkEq(0, effOut[0] & 0xFF, "ei live: unknown absent");
            Mc264SpawnHooks.resetCache();
            Double zombieHp = queryAttrDefault(Xxh64.hash("minecraft:zombie"), maxHealth);
            check(zombieHp != null && zombieHp.doubleValue() == 20.0, "ead: zombie max_health == 20.0, got " + zombieHp);
            Double playerHp = queryAttrDefault(Xxh64.hash("minecraft:player"), maxHealth);
            check(playerHp != null && playerHp.doubleValue() == 20.0, "ead: player max_health == 20.0, got " + playerHp);
            Double golemHp = queryAttrDefault(Xxh64.hash("minecraft:iron_golem"), maxHealth);
            check(golemHp != null && golemHp.doubleValue() == 100.0, "ead: iron_golem max_health == 100.0, got " + golemHp);
            check(queryAttrDefault(Xxh64.hash("minecraft:oak_boat"), maxHealth) == null, "ead: oak_boat -> null");
            check(queryAttrDefault(Xxh64.hash("minecraft:does_not_exist"), maxHealth) == null, "ead: unknown type -> null");
            check(queryAttrDefault(Xxh64.hash("minecraft:zombie"), Xxh64.hash("minecraft:no_such_attr")) == null, "ead: unknown attr -> null");
            check(queryAttrDefault(Xxh64.hash("minecraft:zombie"), flyingSpeed) == null, "ead: zombie flying_speed -> null");
            check(queryAttrDefault(0L, maxHealth) == null, "ead: zero type -> null");
            check(queryAttrDefault(Xxh64.hash("minecraft:zombie"), 0L) == null, "ead: zero attr -> null");
        }

        private static boolean queryLiving(long typeHash) {
            byte[] req = new byte[8];
            ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).putLong(0, typeHash);
            byte[] out = new byte[] { (byte) 0x55 };
            long rc = Mc264SpawnHooks.handleEntityTypeIsLivingQuery(req, out);
            checkEq(1L, rc, "etil: query rc == 1 for " + Long.toHexString(typeHash));
            check(out[0] == 0 || out[0] == 1, "etil: reply byte is 0 or 1");
            return out[0] == 1;
        }

        @SuppressWarnings("unchecked")
        private static void testEntityTypeIsLivingBootstrapped() {
            Mc264SpawnHooks.resetCache();
            String[] livingIds = {
                "minecraft:villager",
                "minecraft:iron_golem",
                "minecraft:snow_golem",
                "minecraft:armor_stand",
                "minecraft:player",
                "minecraft:zombie",
                "minecraft:mannequin",
                "minecraft:ender_dragon",
                "minecraft:allay",
                "minecraft:copper_golem"
            };
            for (String id : livingIds) {
                check(queryLiving(Xxh64.hash(id)), "etil: living " + id);
            }
            String[] nonLivingIds = {
                "minecraft:oak_boat",
                "minecraft:minecart",
                "minecraft:item_frame",
                "minecraft:arrow",
                "minecraft:item",
                "minecraft:marker",
                "minecraft:lightning_bolt",
                "minecraft:does_not_exist",
                "demo:unknown_entity"
            };
            for (String id : nonLivingIds) {
                check(!queryLiving(Xxh64.hash(id)), "etil: non-living " + id);
            }
            check(!queryLiving(0L), "etil: 0 -> false");

            // Every registered vanilla EntityType resolves by xxh64 and matches DefaultAttributes.hasSupplier.
            int verified = 0;
            for (var it = BuiltInRegistries.ENTITY_TYPE.listElements().iterator(); it.hasNext(); ) {
                var ref = it.next();
                String id = ref.key().identifier().toString();
                long h = Xxh64.hash(id);
                checkEq(ref.value(), Mc264SpawnHooks.resolveEntityTypeByHash(h), "etil: resolve " + id);
                boolean expect = net.minecraft.world.entity.ai.attributes.DefaultAttributes.hasSupplier(ref.value());
                checkEq(expect, queryLiving(h), "etil: matches DefaultAttributes for " + id);
                verified++;
            }
            checkEq(BuiltInRegistries.ENTITY_TYPE.size(), verified, "etil: verified all registered EntityTypes");

            // Concurrent warmup/lookup after resetCache() (mirrors Worker-Main-* chunk-gen HOOK_ENTITY_SPAWN).
            Mc264SpawnHooks.resetCache();
            var failed = new java.util.concurrent.atomic.AtomicReference<Throwable>();
            Runnable worker = () -> {
                try {
                    long hv = Xxh64.hash("minecraft:villager");
                    long hb = Xxh64.hash("minecraft:oak_boat");
                    byte[] req = new byte[8];
                    byte[] out = new byte[1];
                    for (int i = 0; i < 64; i++) {
                        ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).putLong(0, (i & 1) == 0 ? hv : hb);
                        long rc = Mc264SpawnHooks.handleEntityTypeIsLivingQuery(req, out);
                        if (rc != 1L || out[0] != ((i & 1) == 0 ? 1 : 0)) {
                            throw new AssertionError("etil: concurrent mismatch at " + i + " rc=" + rc + " out=" + out[0]);
                        }
                    }
                } catch (Throwable t) {
                    failed.compareAndSet(null, t);
                }
            };
            Thread t1 = new Thread(worker, "etil-worker-1");
            Thread t2 = new Thread(worker, "etil-worker-2");
            t1.start();
            t2.start();
            try {
                t1.join(10_000L);
                t2.join(10_000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new AssertionError("etil: interrupted", ie);
            }
            check(!t1.isAlive() && !t2.isAlive(), "etil: worker threads finished");
            check(failed.get() == null, "etil: concurrent lookups ok: " + failed.get());

            // Custom Marrow living entity registries (MarrowSlimeEntity, MarrowArmorStandEntity,
            // MarrowZombieEntity, and MarrowEntity) return true; non-living custom types stay false.
            try {
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                java.lang.reflect.Method alloc = uc.getMethod("allocateInstance", Class.class);

                // Allocate without calling EntityType.<init> because BuiltInRegistries.ENTITY_TYPE
                // is frozen after Bootstrap.bootStrap() and rejects new intrusive holders.
                net.minecraft.world.entity.EntityType<?> customPlain =
                    (net.minecraft.world.entity.EntityType<?>) alloc.invoke(unsafe, net.minecraft.world.entity.EntityType.class);
                check(!Mc264SpawnHooks.isEntityTypeLiving(customPlain), "etil: unregistered custom plain -> false");

                long markerHash = Xxh64.hash("minecraft:marker");
                check(!queryLiving(markerHash), "etil: marker baseline false");

                // 1. Mc264EntityBases (KIND_SLIME and KIND_ARMOR_STAND).
                java.lang.reflect.Field attrKindsF = Mc264EntityBases.class.getDeclaredField("ATTR_KINDS");
                java.lang.reflect.Field hasAnyF = Mc264EntityBases.class.getDeclaredField("hasAny");
                attrKindsF.setAccessible(true);
                hasAnyF.setAccessible(true);
                var attrKinds = (java.util.Map<net.minecraft.world.entity.EntityType<?>, Integer>) attrKindsF.get(null);
                try {
                    attrKinds.put(EntityTypes.MARKER, Integer.valueOf(EntityBase.KIND_SLIME));
                    hasAnyF.setBoolean(null, true);
                    check(queryLiving(markerHash), "etil: custom KIND_SLIME -> true");
                    attrKinds.put(EntityTypes.MARKER, Integer.valueOf(EntityBase.KIND_ARMOR_STAND));
                    check(queryLiving(markerHash), "etil: custom KIND_ARMOR_STAND -> true");
                    check(!Mc264SpawnHooks.isEntityTypeLiving(customPlain), "etil: plain stays false with bases");
                } finally {
                    Mc264EntityBases.reset();
                }
                check(!queryLiving(markerHash), "etil: marker restored after EntityBases reset");

                // 2. Mc264Boats (KIND_ZOMBIE).
                McntDefs.EntityDef dummyDef = (McntDefs.EntityDef) alloc.invoke(unsafe, McntDefs.EntityDef.class);
                java.lang.reflect.Field zDefsF = Mc264Boats.class.getDeclaredField("ZOMBIE_DEFS");
                zDefsF.setAccessible(true);
                var zDefs = (java.util.Map<net.minecraft.world.entity.EntityType<?>, McntDefs.EntityDef>) zDefsF.get(null);
                try {
                    zDefs.put(EntityTypes.MARKER, dummyDef);
                    check(queryLiving(markerHash), "etil: custom KIND_ZOMBIE -> true");
                    check(!queryLiving(Xxh64.hash("minecraft:oak_boat")), "etil: boat stays false");
                } finally {
                    Mc264Boats.reset();
                }
                check(!queryLiving(markerHash), "etil: marker restored after Boats reset");

                // 3. Mc264Adapter.registeredEntityDefsByType (MarrowEntity).
                java.lang.reflect.Field activeF = Mc264Adapter.class.getDeclaredField("active");
                java.lang.reflect.Field regDefsF = Mc264Adapter.class.getDeclaredField("registeredEntityDefsByType");
                activeF.setAccessible(true);
                regDefsF.setAccessible(true);
                Object prevActive = activeF.get(null);
                try {
                    Mc264Adapter stubAd = (Mc264Adapter) alloc.invoke(unsafe, Mc264Adapter.class);
                    var map = new java.util.concurrent.ConcurrentHashMap<net.minecraft.world.entity.EntityType<?>, McntDefs.EntityDef>();
                    map.put(EntityTypes.MARKER, dummyDef);
                    regDefsF.set(stubAd, map);
                    activeF.set(null, stubAd);
                    check(queryLiving(markerHash), "etil: custom MarrowEntity -> true");
                    check(!Mc264SpawnHooks.isEntityTypeLiving(customPlain), "etil: plain stays false with adapter");
                } finally {
                    activeF.set(null, prevActive);
                }
                check(!queryLiving(markerHash), "etil: marker restored after adapter reset");
            } catch (ReflectiveOperationException roe) {
                throw new AssertionError("etil: custom Marrow entity check failed", roe);
            }
        }

        private static void testSpawnerSourceScope() {
            long zh = Xxh64.hash("minecraft:zombie");
            byte[] pbuf = new byte[ServerEventCodec.ENTITY_SPAWN_EVENT_WITH_SOURCE_BYTES];
            checkEq(48, Mc264SpawnHooks.encodeSpawnPayload(
                pbuf, ServerEventCodec.SPAWN_KIND_CHECK, 2, 0, 0, 0, 0, 0, zh, 1.5, 64.0, 2.5, null),
                "encodeSpawnPayload null -> 48 B");
            BlockPos trialPos = new BlockPos(-12, 18, 44);
            checkEq(60, Mc264SpawnHooks.encodeSpawnPayload(
                pbuf, ServerEventCodec.SPAWN_KIND_CHECK, 16, 0, 0, 0, 0, 0, zh, -10.5, 18.0, 45.5, trialPos),
                "encodeSpawnPayload non-null -> 60 B");
            ByteBuffer pbb = ByteBuffer.wrap(pbuf).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(-12, pbb.getInt(48), "payload src x");
            checkEq(18, pbb.getInt(52), "payload src y");
            checkEq(44, pbb.getInt(56), "payload src z");

            // Real SpawnerBlockEntity.getSpawner() is null outside SpawnerBlockEntity.serverTick.
            BlockPos posA = new BlockPos(10, 64, 20);
            BlockPos posB = new BlockPos(14, 64, 20);
            SpawnerBlockEntity realBe = new SpawnerBlockEntity(posA, Blocks.SPAWNER.defaultBlockState());
            checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(realBe.getSpawner(), posA),
                "outside scope returns null");
            checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(null, posA), "null spawner returns null");
            checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(realBe.getSpawner(), null), "null pos returns null");

            // Unscoped BaseSpawner (same contract as MinecartSpawner, which bypasses SpawnerBlockEntity.serverTick).
            StubSpawner minecartLike = new StubSpawner();
            checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(minecartLike, posA),
                "minecart-like spawner standalone returns null");

            // Unsubscribed onSpawnerBlockEntityServerTick still ticks without binding the ThreadLocal.
            StubSpawner unsub = new StubSpawner();
            final boolean[] unsubRan = {false};
            unsub.onTick = () -> {
                unsubRan[0] = true;
                checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(unsub, posA),
                    "unsubscribed tick stays zero-tax");
            };
            Mc264SpawnHooks.onSpawnerBlockEntityServerTick(unsub, null, posA);
            check(unsubRan[0], "unsubscribed tick invoked serverTick");
            Mc264SpawnHooks.onSpawnerBlockEntityServerTick(null, null, posA);

            // Nested block spawners, nested minecart-like spawner at identical pos, MutableBlockPos, and throw restore.
            StubSpawner spawnerA = new StubSpawner();
            StubSpawner spawnerB = new StubSpawner();
            StubSpawner throwing = new StubSpawner();
            StubSpawner nullPosSpawner = new StubSpawner();
            BlockPos.MutableBlockPos mutA = new BlockPos.MutableBlockPos(posA.getX(), posA.getY(), posA.getZ());
            spawnerB.onTick = () -> {
                checkEq(posB, Mc264SpawnHooks.resolveBaseSpawnerSource(spawnerB, posB), "inner B sees posB");
                checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(spawnerA, posA), "inner B shadows outer A");
                checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(minecartLike, posB), "minecart inside B is null");
            };
            throwing.onTick = () -> {
                checkEq(posB, Mc264SpawnHooks.resolveBaseSpawnerSource(throwing, posB), "throwing sees posB");
                throw new IllegalStateException("spawner-boom");
            };
            nullPosSpawner.onTick = () -> {
                checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(nullPosSpawner, posA), "null pos scope returns null");
            };
            spawnerA.onTick = () -> {
                mutA.set(999, 999, 999);
                checkEq(posA, Mc264SpawnHooks.resolveBaseSpawnerSource(spawnerA, mutA), "outer A keeps immutable posA");
                checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(minecartLike, posA),
                    "minecart at same pos inside A returns null");
                Mc264SpawnHooks.runWithBlockSpawner(spawnerB, null, posB);
                checkEq(posA, Mc264SpawnHooks.resolveBaseSpawnerSource(spawnerA, posA), "outer A restored after B");
                Mc264SpawnHooks.runWithBlockSpawner(nullPosSpawner, null, null);
                checkEq(posA, Mc264SpawnHooks.resolveBaseSpawnerSource(spawnerA, posA), "outer A restored after null pos");
                boolean caught = false;
                try {
                    Mc264SpawnHooks.runWithBlockSpawner(throwing, null, posB);
                } catch (IllegalStateException expected) {
                    caught = true;
                }
                check(caught, "inner exception propagated");
                checkEq(posA, Mc264SpawnHooks.resolveBaseSpawnerSource(spawnerA, posA), "outer A restored after throw");
            };
            Mc264SpawnHooks.runWithBlockSpawner(spawnerA, null, mutA);
            checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(spawnerA, posA), "cleared after A returns");
            checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(spawnerB, posB), "B stays cleared");

            // Top-level exception clears scope cleanly.
            boolean topCaught = false;
            try {
                Mc264SpawnHooks.runWithBlockSpawner(throwing, null, posB);
            } catch (IllegalStateException expected) {
                topCaught = true;
            }
            check(topCaught, "top-level exception propagated");
            checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(throwing, posB), "cleared after top-level throw");
        }

        private record CapturedSpawn(
            int len,
            int kind,
            int reason,
            int category,
            int flags,
            int dim,
            int playerId,
            int padBits,
            long typeHash,
            double x,
            double y,
            double z,
            int srcX,
            int srcY,
            int srcZ,
            int frameX,
            int frameY,
            int frameZ,
            net.minecraft.world.entity.Entity activeFinalizing
        ) {}

        private static void setDeclaredField(Object target, Class<?> owner, String name, Object val)
            throws ReflectiveOperationException {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, val);
        }

        private static net.minecraft.world.entity.Entity loadSpawnEntity(
            StubSpawnLevel level,
            net.minecraft.nbt.CompoundTag tag,
            EntitySpawnReason reason,
            double x,
            double y,
            double z
        ) {
            var input = net.minecraft.world.level.storage.TagValueInput.create(
                net.minecraft.util.ProblemReporter.DISCARDING, level.registryAccess(), tag);
            net.minecraft.world.entity.Entity e = net.minecraft.world.entity.EntityType.loadEntityRecursive(
                input, level, reason, ent -> {
                    ent.snapTo(x, y, z, ent.getYRot(), ent.getXRot());
                    return ent;
                });
            check(e != null, "i1282: loaded entity for " + tag);
            return e;
        }

        private static void testSpawnerTryAddBootstrapped() {
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> pending
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                pending.apply();
            }
            java.nio.file.Path tmp = null;
            com.marrow.hostcore.HostCoreRuntime rt = null;
            Object prevActive = null;
            java.lang.reflect.Field activeF = null;
            try {
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                java.lang.reflect.Method alloc = uc.getMethod("allocateInstance", Class.class);

                var stubSrv = (net.minecraft.server.dedicated.DedicatedServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                setDeclaredField(stubSrv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                check(stubSrv.isSameThread(), "i1282: stub server isSameThread");

                StubSpawnLevel level = (StubSpawnLevel) alloc.invoke(unsafe, StubSpawnLevel.class);
                level.serverRef = stubSrv;
                level.regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
                level.rng = net.minecraft.util.RandomSource.create(1282L);
                level.seenUuids = new java.util.HashSet<>();
                level.nextId = 100;
                level.allowAdd = true;
                level.unobstructed = true;
                level.difficulty = new net.minecraft.world.DifficultyInstance(
                    net.minecraft.world.Difficulty.HARD, 24000L * 60L, 24000L * 60L, 1.0f);
                setDeclaredField(level, Level.class, "isClientSide", false);
                setDeclaredField(level, Level.class, "dimension", Level.OVERWORLD);
                setDeclaredField(level, Level.class, "random", level.rng);
                setDeclaredField(level, Level.class, "registryAccess", level.regAccess);

                float expMult = level.difficulty.getSpecialMultiplier();
                int expMultBits = Float.floatToRawIntBits(expMult);
                check(expMult > 0.0f && expMult <= 1.0f, "i1282: non-zero hard specialMultiplier");

                tmp = java.nio.file.Files.createTempDirectory("marrow-i1282-");
                StubSpawnBackend be = new StubSpawnBackend(com.marrow.hostcore.NativeBackend.create());
                rt = new com.marrow.hostcore.HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
                check(rt.init(0L), "i1282: runtime init");

                java.lang.reflect.Method mbGetter =
                    com.marrow.hostcore.HostCoreRuntime.class.getDeclaredMethod("serverEventRegionForTest");
                mbGetter.setAccessible(true);
                final com.marrow.hostcore.HostCoreRuntime rtRef = rt;
                final com.marrow.hostcore.OffHeapRegion frame = rt.hostFrame();
                final java.util.ArrayList<CapturedSpawn> events = new java.util.ArrayList<>();
                final int[] checkReturn = { 0 };
                final int[] finalizeReturn = { 0 };
                final RuntimeException[] finalizeThrow = { null };
                be.onDispatch = hookBit -> {
                    if (hookBit != HostAbi.HOOK_ENTITY_SPAWN) {
                        return 0;
                    }
                    try {
                        var mb = (com.marrow.hostcore.OffHeapRegion) mbGetter.invoke(rtRef);
                        checkEq(ServerEventCodec.MSE1_MAGIC, mb.getInt(0L), "i1282: MSE1 magic");
                        checkEq(ServerEventCodec.KIND_ENTITY_SPAWN, mb.getInt(4L), "i1282: MSE1 kind");
                        int len = mb.getInt(8L);
                        byte[] raw = new byte[len];
                        mb.getBytes(ServerEventCodec.MSE1_HEADER_BYTES, raw, 0, len);
                        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
                        int kind = raw[0] & 0xFF;
                        int pid = bb.getInt(8);
                        int sx = len == 60 ? bb.getInt(48) : 0;
                        int sy = len == 60 ? bb.getInt(52) : 0;
                        int sz = len == 60 ? bb.getInt(56) : 0;
                        events.add(new CapturedSpawn(
                            len, kind, raw[1] & 0xFF, raw[2] & 0xFF, raw[3] & 0xFF,
                            bb.getInt(4), pid, bb.getInt(12), bb.getLong(16),
                            bb.getDouble(24), bb.getDouble(32), bb.getDouble(40),
                            sx, sy, sz,
                            frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS),
                            frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L),
                            frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L),
                            pid != 0 ? Mc264SpawnHooks.findActiveFinalizingMob(pid) : null));
                        if (kind == ServerEventCodec.SPAWN_KIND_CHECK || kind == ServerEventCodec.SPAWN_KIND_ADDED) {
                            return checkReturn[0];
                        }
                        if (kind == ServerEventCodec.SPAWN_KIND_FINALIZE) {
                            if (finalizeThrow[0] != null) {
                                throw finalizeThrow[0];
                            }
                            return finalizeReturn[0];
                        }
                        return 0;
                    } catch (ReflectiveOperationException roe) {
                        throw new AssertionError("i1282: mailbox read failed", roe);
                    }
                };

                activeF = Mc264Adapter.class.getDeclaredField("active");
                activeF.setAccessible(true);
                prevActive = activeF.get(null);
                Mc264Adapter stubAd = (Mc264Adapter) alloc.invoke(unsafe, Mc264Adapter.class);
                setDeclaredField(stubAd, Mc264Adapter.class, "runtime", rt);
                activeF.set(null, stubAd);

                BlockPos posA = new BlockPos(10, 64, -20);
                BlockPos trialPos = new BlockPos(-12, 18, 44);
                StubSpawner blockSpawner = new StubSpawner();
                StubSpawner minecartSpawner = new StubSpawner();
                int rSpawner = EntitySpawnReason.SPAWNER.ordinal();
                int rTrial = EntitySpawnReason.TRIAL_SPAWNER.ordinal();
                int cMonster = MobCategory.MONSTER.ordinal();
                int cMisc = MobCategory.MISC.ordinal();
                long hZombie = Xxh64.hash("minecraft:zombie");
                long hStand = Xxh64.hash("minecraft:armor_stand");
                long hCart = Xxh64.hash("minecraft:minecart");
                long hArrow = Xxh64.hash("minecraft:arrow");

                // Null entity with non-null level returns false without calling tryAddFreshEntityWithPassengers.
                check(!Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, null, blockSpawner, posA), "i1282: base null entity");
                check(!Mc264SpawnHooks.onTrialSpawnerTryAddEntity(level, null, trialPos), "i1282: trial null entity");
                checkEq(0, level.addCalls, "i1282: null entity skipped add");

                // 1. Unsubscribed: zero-tax passthrough (0 events, 0 getCurrentDifficultyAt calls).
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
                rt.syncHooksMask();
                var unsubTag = new net.minecraft.nbt.CompoundTag();
                unsubTag.putString("id", "minecraft:armor_stand");
                var unsubStand = loadSpawnEntity(level, unsubTag, EntitySpawnReason.SPAWNER, 11.5, 64.0, -19.5);
                check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, unsubStand, blockSpawner, posA), "i1282: unsub base add");
                check(!Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, unsubStand, blockSpawner, posA), "i1282: unsub base dup");
                var unsubArrowTag = new net.minecraft.nbt.CompoundTag();
                unsubArrowTag.putString("id", "minecraft:arrow");
                var unsubArrow = loadSpawnEntity(level, unsubArrowTag, EntitySpawnReason.TRIAL_SPAWNER, -11.5, 18.0, 44.5);
                check(Mc264SpawnHooks.onTrialSpawnerTryAddEntity(level, unsubArrow, trialPos), "i1282: unsub trial add");
                checkEq(0, events.size(), "i1282: unsub 0 events");
                checkEq(0, level.difficultyCalls, "i1282: unsub 0 difficulty calls");

                // Subscribe HOOK_ENTITY_SPAWN.
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ENTITY_SPAWN);
                rt.syncHooksMask();

                // 2. BaseSpawner (SpawnerBlockEntity scope): plain mob (no double-fire), extra-NBT mob,
                //    non-mobs (ArmorStand, small ArmorStand, Minecart, Arrow), passenger stack, vetoes,
                //    duplicate-UUID failures, non-cancellable FINALIZE, and nested MinecartSpawner.
                blockSpawner.onTick = () -> {
                    // 2a. Plain mob ({id:"minecraft:zombie"}): 1 CHECK + 1 FINALIZE (no double-fire).
                    events.clear();
                    var plainTag = new net.minecraft.nbt.CompoundTag();
                    plainTag.putString("id", "minecraft:zombie");
                    checkEq(1, plainTag.size(), "i1282: plain tag size 1");
                    var plainZombie = (net.minecraft.world.entity.Mob)
                        loadSpawnEntity(level, plainTag, EntitySpawnReason.SPAWNER, 11.5, 64.0, -19.25);
                    check(Mc264SpawnHooks.onBaseSpawnerCheckObstruction(plainZombie, level, blockSpawner, posA),
                        "i1282: plain zombie check");
                    // Vanilla Mob.finalizeSpawn runs unhooked in patched BaseSpawner.serverTick.
                    check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, plainZombie, blockSpawner, posA),
                        "i1282: plain zombie add");
                    checkEq(2, events.size(), "i1282: plain zombie 1 CHECK + 1 FINALIZE");
                    CapturedSpawn pc = events.get(0);
                    CapturedSpawn pf = events.get(1);
                    checkEq(ServerEventCodec.SPAWN_KIND_CHECK, pc.kind(), "i1282: plain ev0 CHECK");
                    checkEq(60, pc.len(), "i1282: plain CHECK 60 B");
                    checkEq(ServerEventCodec.SPAWN_KIND_FINALIZE, pf.kind(), "i1282: plain ev1 FINALIZE");
                    checkEq(60, pf.len(), "i1282: plain FINALIZE 60 B");
                    checkEq(rSpawner, pf.reason(), "i1282: plain reason SPAWNER");
                    checkEq(cMonster, pf.category(), "i1282: plain cat MONSTER");
                    checkEq(ServerEventCodec.SPAWN_FLAG_HARD, pf.flags(), "i1282: plain flags HARD (no CHUNK_GEN)");
                    checkEq(0, pf.dim(), "i1282: plain dim 0");
                    checkEq(plainZombie.getId(), pf.playerId(), "i1282: plain entity id");
                    checkEq(expMultBits, pf.padBits(), "i1282: plain specialMultiplier");
                    checkEq(hZombie, pf.typeHash(), "i1282: plain hash");
                    checkEq(11.5, pf.x(), "i1282: plain x");
                    checkEq(64.0, pf.y(), "i1282: plain y");
                    checkEq(-19.25, pf.z(), "i1282: plain z");
                    checkEq(11, pf.frameX(), "i1282: plain frameX");
                    checkEq(64, pf.frameY(), "i1282: plain frameY");
                    checkEq(-20, pf.frameZ(), "i1282: plain frameZ floored");
                    checkEq(posA.getX(), pf.srcX(), "i1282: plain srcX");
                    checkEq(posA.getY(), pf.srcY(), "i1282: plain srcY");
                    checkEq(posA.getZ(), pf.srcZ(), "i1282: plain srcZ");
                    check(pf.activeFinalizing() == plainZombie, "i1282: plain active during dispatch");
                    checkEq(null, Mc264SpawnHooks.findActiveFinalizingMob(plainZombie.getId()),
                        "i1282: plain active cleared after dispatch");

                    // 2b. Plain mob duplicate UUID -> tryAddFreshEntityWithPassengers returns false, 0 FINALIZE.
                    events.clear();
                    check(!Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, plainZombie, blockSpawner, posA),
                        "i1282: plain dup UUID returns false");
                    checkEq(0, events.size(), "i1282: plain dup UUID emits 0 events");

                    // 2c. Mob with extra NBT (CustomName:"Bob", IsBaby:1b): vanilla skips finalizeSpawn, still reports.
                    events.clear();
                    var bobTag = new net.minecraft.nbt.CompoundTag();
                    bobTag.putString("id", "minecraft:zombie");
                    bobTag.putString("CustomName", "Bob");
                    bobTag.putBoolean("IsBaby", true);
                    check(bobTag.size() > 1, "i1282: bob tag has extra NBT");
                    var bob = (net.minecraft.world.entity.Mob)
                        loadSpawnEntity(level, bobTag, EntitySpawnReason.SPAWNER, 12.5, 64.0, -18.5);
                    check(bob.hasCustomName() && "Bob".equals(bob.getCustomName().getString()),
                        "i1282: bob CustomName loaded");
                    check(bob.isBaby(), "i1282: bob IsBaby loaded");
                    check(Mc264SpawnHooks.onBaseSpawnerCheckObstruction(bob, level, blockSpawner, posA),
                        "i1282: bob check");
                    check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, bob, blockSpawner, posA),
                        "i1282: bob add");
                    checkEq(2, events.size(), "i1282: bob 1 CHECK + 1 FINALIZE");
                    CapturedSpawn bf = events.get(1);
                    checkEq(ServerEventCodec.SPAWN_KIND_FINALIZE, bf.kind(), "i1282: bob FINALIZE");
                    checkEq(rSpawner, bf.reason(), "i1282: bob reason SPAWNER");
                    checkEq(ServerEventCodec.SPAWN_FLAG_HARD | ServerEventCodec.SPAWN_FLAG_BABY, bf.flags(),
                        "i1282: bob HARD | BABY");
                    checkEq(bob.getId(), bf.playerId(), "i1282: bob id");
                    checkEq(hZombie, bf.typeHash(), "i1282: bob hash");
                    checkEq(60, bf.len(), "i1282: bob 60 B");
                    checkEq(posA.getX(), bf.srcX(), "i1282: bob srcX");
                    checkEq(posA.getY(), bf.srcY(), "i1282: bob srcY");
                    checkEq(posA.getZ(), bf.srcZ(), "i1282: bob srcZ");

                    // 2d. Extra-NBT mob duplicate UUID -> false, 0 FINALIZE.
                    events.clear();
                    check(!Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, bob, blockSpawner, posA),
                        "i1282: bob dup UUID returns false");
                    checkEq(0, events.size(), "i1282: bob dup UUID 0 FINALIZE");

                    // 2e. Extra-NBT mob cancelled at SPAWN_KIND_CHECK -> check returns false, 0 FINALIZE.
                    events.clear();
                    checkReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                    try {
                        check(!Mc264SpawnHooks.onBaseSpawnerCheckObstruction(bob, level, blockSpawner, posA),
                            "i1282: bob check vetoed");
                    } finally {
                        checkReturn[0] = 0;
                    }
                    checkEq(1, events.size(), "i1282: bob veto only CHECK");
                    checkEq(ServerEventCodec.SPAWN_KIND_CHECK, events.get(0).kind(), "i1282: bob veto kind");
                    checkEq(0, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: veto outside loop does not leak");

                    // 2e2. #1918: BaseSpawner calls delay() when >= 1 attempt is vetoed, 0 spawned, and vanilla didn't delay.
                    StubSpawner sp1918 = new StubSpawner();
                    // (a) Vetoed, 0 spawned, no vanilla delay -> delay called once.
                    Mc264SpawnHooks.onBaseSpawnerServerTickHead(sp1918);
                    Mc264SpawnHooks.onBaseSpawnerServerTickBeginLoop(sp1918);
                    checkEq(1, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: loop pushed");
                    checkReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                    try {
                        check(!Mc264SpawnHooks.onBaseSpawnerCheckObstruction(bob, level, sp1918, posA), "i1918: veto 1");
                        check(!Mc264SpawnHooks.onBaseSpawnerCheckObstruction(bob, level, sp1918, posA), "i1918: veto 2");
                    } finally {
                        checkReturn[0] = 0;
                    }
                    Mc264SpawnHooks.onBaseSpawnerServerTickReturn(sp1918, level, posA);
                    Mc264SpawnHooks.onBaseSpawnerServerTickExit(sp1918);
                    checkEq(1, sp1918.delayCalls, "i1918: all-vetoed calls delay once");
                    checkEq(0, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: popped after (a)");

                    // (b) Vetoed + vanilla already called delay -> no extra delay.
                    sp1918.delayCalls = 0;
                    Mc264SpawnHooks.onBaseSpawnerServerTickHead(sp1918);
                    Mc264SpawnHooks.onBaseSpawnerServerTickBeginLoop(sp1918);
                    checkReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                    try {
                        check(!Mc264SpawnHooks.onBaseSpawnerCheckObstruction(bob, level, sp1918, posA), "i1918: veto (b)");
                    } finally {
                        checkReturn[0] = 0;
                    }
                    Mc264SpawnHooks.onBaseSpawnerDelay(sp1918);
                    Mc264SpawnHooks.onBaseSpawnerServerTickReturn(sp1918, level, posA);
                    Mc264SpawnHooks.onBaseSpawnerServerTickExit(sp1918);
                    checkEq(0, sp1918.delayCalls, "i1918: vanilla delay suppresses extra delay");
                    checkEq(0, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: popped after (b)");

                    // (c) Vetoed + 1 spawn succeeded -> no extra delay (vanilla sets flag = true).
                    sp1918.delayCalls = 0;
                    Mc264SpawnHooks.onBaseSpawnerServerTickHead(sp1918);
                    Mc264SpawnHooks.onBaseSpawnerServerTickBeginLoop(sp1918);
                    checkReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                    try {
                        check(!Mc264SpawnHooks.onBaseSpawnerCheckObstruction(bob, level, sp1918, posA), "i1918: veto (c)");
                    } finally {
                        checkReturn[0] = 0;
                    }
                    var okTag = new net.minecraft.nbt.CompoundTag();
                    okTag.putString("id", "minecraft:armor_stand");
                    var okEnt = loadSpawnEntity(level, okTag, EntitySpawnReason.SPAWNER, 10.5, 65.0, -20.5);
                    check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, okEnt, sp1918, posA), "i1918: add (c)");
                    Mc264SpawnHooks.onBaseSpawnerServerTickReturn(sp1918, level, posA);
                    Mc264SpawnHooks.onBaseSpawnerServerTickExit(sp1918);
                    checkEq(0, sp1918.delayCalls, "i1918: partial spawn suppresses extra delay");
                    checkEq(0, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: popped after (c)");

                    // (d) 0 vetoed (no mod cancel), 0 spawned -> no delay.
                    sp1918.delayCalls = 0;
                    Mc264SpawnHooks.onBaseSpawnerServerTickHead(sp1918);
                    Mc264SpawnHooks.onBaseSpawnerServerTickBeginLoop(sp1918);
                    Mc264SpawnHooks.onBaseSpawnerServerTickReturn(sp1918, level, posA);
                    Mc264SpawnHooks.onBaseSpawnerServerTickExit(sp1918);
                    checkEq(0, sp1918.delayCalls, "i1918: 0 vetoed does not delay");
                    checkEq(0, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: popped after (d)");

                    // (e) Exception exit (no Return, only Exit) -> no delay and no leak.
                    sp1918.delayCalls = 0;
                    Mc264SpawnHooks.onBaseSpawnerServerTickHead(sp1918);
                    Mc264SpawnHooks.onBaseSpawnerServerTickBeginLoop(sp1918);
                    checkReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                    try {
                        check(!Mc264SpawnHooks.onBaseSpawnerCheckObstruction(bob, level, sp1918, posA), "i1918: veto (e)");
                    } finally {
                        checkReturn[0] = 0;
                    }
                    Mc264SpawnHooks.onBaseSpawnerServerTickExit(sp1918);
                    checkEq(0, sp1918.delayCalls, "i1918: throw exit skips delay");
                    checkEq(0, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: popped after (e)");

                    // (f) Same-instance re-entrant early return does not pop outer frame.
                    sp1918.delayCalls = 0;
                    Mc264SpawnHooks.onBaseSpawnerServerTickHead(sp1918);
                    Mc264SpawnHooks.onBaseSpawnerServerTickBeginLoop(sp1918);
                    checkReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                    try {
                        check(!Mc264SpawnHooks.onBaseSpawnerCheckObstruction(bob, level, sp1918, posA), "i1918: outer veto");
                    } finally {
                        checkReturn[0] = 0;
                    }
                    Mc264SpawnHooks.onBaseSpawnerServerTickHead(sp1918); // inner early return (no BeginLoop)
                    Mc264SpawnHooks.onBaseSpawnerServerTickReturn(sp1918, level, posA);
                    Mc264SpawnHooks.onBaseSpawnerServerTickExit(sp1918);
                    checkEq(0, sp1918.delayCalls, "i1918: inner early return does not delay outer");
                    checkEq(1, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: outer still active");
                    Mc264SpawnHooks.onBaseSpawnerServerTickReturn(sp1918, level, posA);
                    Mc264SpawnHooks.onBaseSpawnerServerTickExit(sp1918);
                    checkEq(1, sp1918.delayCalls, "i1918: outer delays once");
                    checkEq(0, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: popped after (f)");

                    // (g) Unsubscribed HOOK_ENTITY_SPAWN -> BeginLoop does not push.
                    frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
                    Mc264Adapter.activeRuntime().syncHooksMask();
                    try {
                        Mc264SpawnHooks.onBaseSpawnerServerTickBeginLoop(sp1918);
                        checkEq(0, Mc264SpawnHooks.activeSpawnerTickCount(), "i1918: unsub does not push");
                    } finally {
                        frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ENTITY_SPAWN);
                        Mc264Adapter.activeRuntime().syncHooksMask();
                    }

                    // 2f. Non-Mob ArmorStand (normal and Small:1b).
                    events.clear();
                    var standTag = new net.minecraft.nbt.CompoundTag();
                    standTag.putString("id", "minecraft:armor_stand");
                    var stand = loadSpawnEntity(level, standTag, EntitySpawnReason.SPAWNER, 10.5, 65.0, -20.5);
                    check(!(stand instanceof net.minecraft.world.entity.Mob), "i1282: ArmorStand not Mob");
                    check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, stand, blockSpawner, posA),
                        "i1282: stand add");
                    checkEq(2, events.size(), "i1282: stand 1 CHECK + 1 FINALIZE");
                    checkEq(ServerEventCodec.SPAWN_KIND_CHECK, events.get(0).kind(), "i1282: stand CHECK");
                    checkEq(0, events.get(0).playerId(), "i1282: stand CHECK playerId 0");
                    checkEq(60, events.get(0).len(), "i1282: stand CHECK 60 B");
                    CapturedSpawn sf = events.get(1);
                    checkEq(ServerEventCodec.SPAWN_KIND_FINALIZE, sf.kind(), "i1282: stand FINALIZE");
                    checkEq(cMisc, sf.category(), "i1282: stand cat MISC");
                    check((sf.flags() & ServerEventCodec.SPAWN_FLAG_BABY) == 0, "i1282: normal stand not BABY");
                    check((sf.flags() & ServerEventCodec.SPAWN_FLAG_HARD) != 0, "i1282: stand HARD");
                    check((sf.flags() & ServerEventCodec.SPAWN_FLAG_FRIENDLY) != 0, "i1282: stand FRIENDLY");
                    checkEq(stand.getId(), sf.playerId(), "i1282: stand id");
                    checkEq(hStand, sf.typeHash(), "i1282: stand hash");
                    checkEq(posA.getX(), sf.srcX(), "i1282: stand srcX");
                    checkEq(posA.getY(), sf.srcY(), "i1282: stand srcY");
                    checkEq(posA.getZ(), sf.srcZ(), "i1282: stand srcZ");
                    check(sf.activeFinalizing() == stand, "i1282: stand active during dispatch");
                    checkEq(null, Mc264SpawnHooks.findActiveFinalizingMob(stand.getId()), "i1282: stand active cleared");

                    events.clear();
                    var smallTag = new net.minecraft.nbt.CompoundTag();
                    smallTag.putString("id", "minecraft:armor_stand");
                    smallTag.putBoolean("Small", true);
                    var smallStand = loadSpawnEntity(level, smallTag, EntitySpawnReason.SPAWNER, 10.5, 65.0, -20.5);
                    check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, smallStand, blockSpawner, posA),
                        "i1282: small stand add");
                    checkEq(2, events.size(), "i1282: small stand 2 events");
                    check((events.get(1).flags() & ServerEventCodec.SPAWN_FLAG_BABY) != 0,
                        "i1282: small stand sets SPAWN_FLAG_BABY");

                    // 2g. Non-Mob Minecart (with ArmorStand passenger): 1 CHECK + 1 FINALIZE for root only.
                    events.clear();
                    var cartTag = new net.minecraft.nbt.CompoundTag();
                    cartTag.putString("id", "minecraft:minecart");
                    var passengers = new net.minecraft.nbt.ListTag();
                    var riderTag = new net.minecraft.nbt.CompoundTag();
                    riderTag.putString("id", "minecraft:armor_stand");
                    passengers.add(riderTag);
                    cartTag.put("Passengers", passengers);
                    var cart = loadSpawnEntity(level, cartTag, EntitySpawnReason.SPAWNER, 10.5, 64.0, -19.5);
                    checkEq(1, cart.getPassengers().size(), "i1282: cart has 1 passenger");
                    check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, cart, blockSpawner, posA),
                        "i1282: cart+passenger add");
                    checkEq(2, events.size(), "i1282: cart+passenger 1 CHECK + 1 FINALIZE (root only)");
                    checkEq(hCart, events.get(1).typeHash(), "i1282: cart hash");
                    checkEq(cart.getId(), events.get(1).playerId(), "i1282: cart id");
                    check((events.get(1).flags() & ServerEventCodec.SPAWN_FLAG_BABY) == 0, "i1282: cart not BABY");

                    // 2h. Non-Mob Minecart failed add (duplicate UUID): 1 CHECK, returns false, 0 FINALIZE.
                    events.clear();
                    int addsBefore = level.addCalls;
                    check(!Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, cart, blockSpawner, posA),
                        "i1282: cart dup UUID returns false");
                    checkEq(addsBefore + 1, level.addCalls, "i1282: cart dup UUID attempted add");
                    checkEq(1, events.size(), "i1282: cart dup UUID only CHECK");
                    checkEq(ServerEventCodec.SPAWN_KIND_CHECK, events.get(0).kind(), "i1282: cart dup UUID kind CHECK");

                    // 2i. Non-Mob Arrow: allowed, then vetoed on SPAWN_KIND_CHECK (skips add, returns false).
                    events.clear();
                    var arrowTag = new net.minecraft.nbt.CompoundTag();
                    arrowTag.putString("id", "minecraft:arrow");
                    var arrow = loadSpawnEntity(level, arrowTag, EntitySpawnReason.SPAWNER, 10.5, 64.5, -20.5);
                    check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, arrow, blockSpawner, posA),
                        "i1282: arrow add");
                    checkEq(2, events.size(), "i1282: arrow 1 CHECK + 1 FINALIZE");
                    checkEq(hArrow, events.get(1).typeHash(), "i1282: arrow hash");
                    checkEq(cMisc, events.get(1).category(), "i1282: arrow MISC");

                    events.clear();
                    var arrow2 = loadSpawnEntity(level, arrowTag, EntitySpawnReason.SPAWNER, 10.5, 64.5, -20.5);
                    addsBefore = level.addCalls;
                    checkReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                    try {
                        check(!Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, arrow2, blockSpawner, posA),
                            "i1282: arrow CHECK veto returns false");
                    } finally {
                        checkReturn[0] = 0;
                    }
                    checkEq(addsBefore, level.addCalls, "i1282: arrow CHECK veto skips tryAdd");
                    checkEq(1, events.size(), "i1282: arrow CHECK veto emits no FINALIZE");
                    checkEq(ServerEventCodec.SPAWN_KIND_CHECK, events.get(0).kind(), "i1282: arrow veto kind");

                    // 2j. SPAWN_KIND_FINALIZE is non-cancellable.
                    events.clear();
                    finalizeReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                    try {
                        check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, arrow2, blockSpawner, posA),
                            "i1282: FINALIZE cancel ignored");
                    } finally {
                        finalizeReturn[0] = 0;
                    }
                    checkEq(2, events.size(), "i1282: FINALIZE cancel still emitted");

                    // 2k. Nested MinecartSpawner at the same BlockPos emits 48 B (no source suffix).
                    events.clear();
                    var mcArrow = loadSpawnEntity(level, arrowTag, EntitySpawnReason.SPAWNER, 10.5, 64.5, -20.5);
                    check(Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, mcArrow, minecartSpawner, posA),
                        "i1282: nested minecart spawner add");
                    checkEq(2, events.size(), "i1282: nested minecart spawner 2 events");
                    checkEq(48, events.get(0).len(), "i1282: nested minecart CHECK 48 B");
                    checkEq(48, events.get(1).len(), "i1282: nested minecart FINALIZE 48 B");
                    checkEq(posA, Mc264SpawnHooks.resolveBaseSpawnerSource(blockSpawner, posA),
                        "i1282: outer block spawner scope intact");
                };
                Mc264SpawnHooks.onSpawnerBlockEntityServerTick(blockSpawner, level, posA);
                checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(blockSpawner, posA),
                    "i1282: block spawner scope cleared");

                // 3. Exception during FINALIZE clears ACTIVE_FINALIZING_MOB and ACTIVE_BLOCK_SPAWNER.
                var boomTag = new net.minecraft.nbt.CompoundTag();
                boomTag.putString("id", "minecraft:arrow");
                var boomArrow = loadSpawnEntity(level, boomTag, EntitySpawnReason.SPAWNER, 1.5, 64.0, 2.5);
                StubSpawner boomSpawner = new StubSpawner();
                boomSpawner.onTick = () -> Mc264SpawnHooks.onBaseSpawnerTryAddEntity(level, boomArrow, boomSpawner, posA);
                finalizeThrow[0] = new IllegalStateException("i1282-boom");
                boolean caughtBoom = false;
                try {
                    Mc264SpawnHooks.onSpawnerBlockEntityServerTick(boomSpawner, level, posA);
                } catch (IllegalStateException expected) {
                    caughtBoom = true;
                } finally {
                    finalizeThrow[0] = null;
                }
                check(caughtBoom, "i1282: finalize throw propagated");
                checkEq(null, Mc264SpawnHooks.findActiveFinalizingMob(boomArrow.getId()),
                    "i1282: ACTIVE_FINALIZING_MOB cleared on throw");
                checkEq(null, Mc264SpawnHooks.resolveBaseSpawnerSource(boomSpawner, posA),
                    "i1282: ACTIVE_BLOCK_SPAWNER cleared on throw");

                // 4. TrialSpawner (in Nether, dim == -1): plain mob, extra-NBT mob, non-mobs, failed add, null pos.
                setDeclaredField(level, Level.class, "dimension", Level.NETHER);
                var tPlainTag = new net.minecraft.nbt.CompoundTag();
                tPlainTag.putString("id", "minecraft:zombie");
                var tPlain = loadSpawnEntity(level, tPlainTag, EntitySpawnReason.TRIAL_SPAWNER, -11.5, 18.0, 44.5);
                events.clear();
                check(Mc264SpawnHooks.onTrialSpawnerTryAddEntity(level, tPlain, trialPos), "i1282: trial plain add");
                checkEq(1, events.size(), "i1282: trial plain emits only FINALIZE (no dup CHECK)");
                CapturedSpawn tpf = events.get(0);
                checkEq(ServerEventCodec.SPAWN_KIND_FINALIZE, tpf.kind(), "i1282: trial plain FINALIZE");
                checkEq(rTrial, tpf.reason(), "i1282: trial plain reason TRIAL_SPAWNER");
                checkEq(-1, tpf.dim(), "i1282: trial plain dim -1");
                checkEq(60, tpf.len(), "i1282: trial plain 60 B");
                checkEq(trialPos.getX(), tpf.srcX(), "i1282: trial srcX");
                checkEq(trialPos.getY(), tpf.srcY(), "i1282: trial srcY");
                checkEq(trialPos.getZ(), tpf.srcZ(), "i1282: trial srcZ");

                // TrialSpawner extra-NBT mob.
                var tBobTag = new net.minecraft.nbt.CompoundTag();
                tBobTag.putString("id", "minecraft:zombie");
                tBobTag.putString("CustomName", "TrialBob");
                tBobTag.putBoolean("IsBaby", true);
                var tBob = loadSpawnEntity(level, tBobTag, EntitySpawnReason.TRIAL_SPAWNER, -11.5, 18.0, 44.5);
                events.clear();
                check(Mc264SpawnHooks.onTrialSpawnerTryAddEntity(level, tBob, trialPos), "i1282: trial bob add");
                checkEq(1, events.size(), "i1282: trial bob 1 FINALIZE");
                checkEq(rTrial, events.get(0).reason(), "i1282: trial bob reason");
                check((events.get(0).flags() & ServerEventCodec.SPAWN_FLAG_BABY) != 0, "i1282: trial bob BABY");

                // TrialSpawner non-mobs (ArmorStand, Minecart, Arrow): 1 FINALIZE each, no duplicate CHECK.
                for (String id : new String[] { "minecraft:armor_stand", "minecraft:minecart", "minecraft:arrow" }) {
                    var nt = new net.minecraft.nbt.CompoundTag();
                    nt.putString("id", id);
                    var ne = loadSpawnEntity(level, nt, EntitySpawnReason.TRIAL_SPAWNER, -11.5, 18.0, 44.5);
                    events.clear();
                    check(Mc264SpawnHooks.onTrialSpawnerTryAddEntity(level, ne, trialPos), "i1282: trial add " + id);
                    checkEq(1, events.size(), "i1282: trial 1 FINALIZE for " + id);
                    checkEq(ServerEventCodec.SPAWN_KIND_FINALIZE, events.get(0).kind(), "i1282: trial kind " + id);
                    checkEq(rTrial, events.get(0).reason(), "i1282: trial reason " + id);
                    checkEq(cMisc, events.get(0).category(), "i1282: trial MISC " + id);
                    checkEq(Xxh64.hash(id), events.get(0).typeHash(), "i1282: trial hash " + id);
                    checkEq(60, events.get(0).len(), "i1282: trial 60 B " + id);
                    checkEq(trialPos.getX(), events.get(0).srcX(), "i1282: trial srcX " + id);
                    // Duplicate UUID fails and emits 0 events.
                    events.clear();
                    check(!Mc264SpawnHooks.onTrialSpawnerTryAddEntity(level, ne, trialPos), "i1282: trial dup " + id);
                    checkEq(0, events.size(), "i1282: trial dup 0 events " + id);
                }

                // TrialSpawner failed add via allowAdd=false and non-cancellable FINALIZE and null spawnerPos.
                var tStandTag = new net.minecraft.nbt.CompoundTag();
                tStandTag.putString("id", "minecraft:armor_stand");
                var tStand = loadSpawnEntity(level, tStandTag, EntitySpawnReason.TRIAL_SPAWNER, -11.5, 18.0, 44.5);
                level.allowAdd = false;
                events.clear();
                check(!Mc264SpawnHooks.onTrialSpawnerTryAddEntity(level, tStand, trialPos), "i1282: trial allowAdd=false");
                checkEq(0, events.size(), "i1282: trial allowAdd=false 0 events");
                level.allowAdd = true;
                finalizeReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                try {
                    check(Mc264SpawnHooks.onTrialSpawnerTryAddEntity(level, tStand, null), "i1282: trial null pos add");
                } finally {
                    finalizeReturn[0] = 0;
                }
                checkEq(1, events.size(), "i1282: trial null pos 1 FINALIZE");
                checkEq(48, events.get(0).len(), "i1282: trial null pos 48 B");

                // 5. Non-spawner onMobFinalizeSpawn still emits 48 B SPAWN_KIND_FINALIZE and clears ThreadLocal.
                var natZombie = new net.minecraft.world.entity.monster.zombie.Zombie(EntityTypes.ZOMBIE, level) {
                    @Override
                    public net.minecraft.world.entity.SpawnGroupData finalizeSpawn(
                        net.minecraft.world.level.ServerLevelAccessor lvl,
                        net.minecraft.world.DifficultyInstance diff,
                        EntitySpawnReason reason,
                        net.minecraft.world.entity.SpawnGroupData data
                    ) {
                        return data;
                    }
                };
                natZombie.snapTo(3.5, 70.0, 4.5, 0.0f, 0.0f);
                events.clear();
                Mc264SpawnHooks.onMobFinalizeSpawn(
                    natZombie, level, level.difficulty, EntitySpawnReason.NATURAL, null);
                checkEq(1, events.size(), "i1282: onMobFinalizeSpawn 1 event");
                checkEq(48, events.get(0).len(), "i1282: onMobFinalizeSpawn 48 B");
                checkEq(EntitySpawnReason.NATURAL.ordinal(), events.get(0).reason(), "i1282: onMobFinalizeSpawn NATURAL");
                check(events.get(0).activeFinalizing() == natZombie, "i1282: onMobFinalizeSpawn active bound");
                checkEq(null, Mc264SpawnHooks.findActiveFinalizingMob(natZombie.getId()),
                    "i1282: onMobFinalizeSpawn active cleared");

                // 6. #1520: SPAWN_KIND_ADDED for Mob only, accurate reasons, LOAD/DIMENSION_TRAVEL skipped,
                //    zero double-fire inside checked scopes, and Mob.convertTo veto before discard.
                events.clear();
                checkReturn[0] = 0;
                var itemEnt = new net.minecraft.world.entity.item.ItemEntity(EntityTypes.ITEM, level);
                check(!Mc264SpawnHooks.shouldVetoAddFreshEntity(level, itemEnt), "i1520: ItemEntity ignored");
                checkEq(0, events.size(), "i1520: ItemEntity emits 0 events");

                // Fallback reason when none recorded -> TRIGGERED.
                check(!Mc264SpawnHooks.shouldVetoAddFreshEntity(level, natZombie), "i1520: allow fallback");
                checkEq(1, events.size(), "i1520: 1 ADDED event");
                checkEq(ServerEventCodec.SPAWN_KIND_ADDED, events.get(0).kind(), "i1520: kind ADDED");
                checkEq(EntitySpawnReason.TRIGGERED.ordinal(), events.get(0).reason(), "i1520: fallback TRIGGERED");

                // Recorded reason via onEntityTypeCreateReason (STRUCTURE) + veto.
                events.clear();
                checkReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                Mc264SpawnHooks.onEntityTypeCreateReason(
                    natZombie, new net.minecraft.world.entity.EntitySpawnRequest(EntitySpawnReason.STRUCTURE, false));
                check(Mc264SpawnHooks.shouldVetoAddFreshEntity(level, natZombie), "i1520: veto STRUCTURE");
                checkEq(1, events.size(), "i1520: 1 STRUCTURE event");
                checkEq(EntitySpawnReason.STRUCTURE.ordinal(), events.get(0).reason(), "i1520: reason STRUCTURE");

                // LOAD and DIMENSION_TRAVEL are skipped (not new mobs).
                events.clear();
                Mc264SpawnHooks.onEntityTypeCreateReason(
                    natZombie, new net.minecraft.world.entity.EntitySpawnRequest(EntitySpawnReason.LOAD, false));
                check(!Mc264SpawnHooks.shouldVetoAddFreshEntity(level, natZombie), "i1520: LOAD skipped");
                Mc264SpawnHooks.onEntityTypeCreateReason(
                    natZombie, new net.minecraft.world.entity.EntitySpawnRequest(EntitySpawnReason.DIMENSION_TRAVEL, false));
                check(!Mc264SpawnHooks.shouldVetoAddFreshEntity(level, natZombie), "i1520: DIM_TRAVEL skipped");
                checkEq(0, events.size(), "i1520: 0 events for LOAD/DIM_TRAVEL");

                // Mob.convertTo head veto fires SPAWN_KIND_ADDED with CONVERSION and preserves old mob.
                events.clear();
                check(Mc264SpawnHooks.shouldVetoMobConvert(natZombie, EntityTypes.DROWNED, EntitySpawnReason.CONVERSION),
                    "i1520: convertTo vetoed");
                check(!natZombie.isRemoved(), "i1520: old mob stays alive");
                checkEq(1, events.size(), "i1520: 1 CONVERSION event");
                checkEq(ServerEventCodec.SPAWN_KIND_ADDED, events.get(0).kind(), "i1520: convert kind ADDED");
                checkEq(EntitySpawnReason.CONVERSION.ordinal(), events.get(0).reason(), "i1520: convert reason CONVERSION");
                checkEq(Mc264SpawnHooks.entityTypeHash(EntityTypes.DROWNED), events.get(0).typeHash(), "i1520: convert target type");

                // Scoped checked add suppresses SPAWN_KIND_ADDED and restores depth in finally.
                events.clear();
                check(!Mc264SpawnHooks.isCheckedSpawnActive(), "i1520: depth 0 before");
                var spyDesc = java.lang.constant.ClassDesc.of("com.marrow.mc264.I1520SpyServerLevel");
                var slDesc = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerLevel");
                var shDesc = java.lang.constant.ClassDesc.of("com.marrow.mc264.Mc264SpawnHooks");
                var mtdVeto = java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)Z");
                var mtdAdd = java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/entity/Entity;)Z");
                var mtdAddV = java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/entity/Entity;)V");
                byte[] spyBytes = java.lang.classfile.ClassFile.of().build(spyDesc, cb -> {
                    cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                    cb.withSuperclass(slDesc);
                    cb.withMethodBody("addFreshEntity", mtdAdd, java.lang.classfile.ClassFile.ACC_PUBLIC, c ->
                        c.aload(0).aload(1).invokestatic(shDesc, "shouldVetoAddFreshEntity", mtdVeto).iconst_1().ixor().ireturn());
                    cb.withMethodBody("tryAddFreshEntityWithPassengers", mtdAdd, java.lang.classfile.ClassFile.ACC_PUBLIC, c ->
                        c.aload(0).aload(1).invokevirtual(spyDesc, "addFreshEntity", mtdAdd).ireturn());
                    cb.withMethodBody("addFreshEntityWithPassengers", mtdAddV, java.lang.classfile.ClassFile.ACC_PUBLIC, c ->
                        c.aload(0).aload(1).invokevirtual(spyDesc, "addFreshEntity", mtdAdd).pop().return_());
                });
                Class<?> spyCls = java.lang.invoke.MethodHandles.lookup().defineClass(spyBytes);
                var spyLvl = (ServerLevel) alloc.invoke(unsafe, spyCls);
                var dimF = Level.class.getDeclaredField("dimension");
                dimF.setAccessible(true);
                dimF.set(spyLvl, Level.OVERWORLD);
                // Inside checked scopes: 0 ADDED events, even while checkReturn cancels!
                check(Mc264SpawnHooks.onCheckedAddFreshEntity(spyLvl, natZombie), "i1520: checked add allowed");
                Mc264SpawnHooks.onCheckedAddFreshEntityWithPassengers(spyLvl, natZombie);
                check(Mc264SpawnHooks.tryAddFreshEntityWithPassengersChecked(spyLvl, natZombie), "i1520: checked tryAdd allowed");
                checkEq(0, events.size(), "i1520: 0 double-fire events in checked scopes");
                check(!Mc264SpawnHooks.isCheckedSpawnActive(), "i1520: depth 0 after");
                // SummonCommand scope -> COMMAND + vetoed (returns false).
                check(!Mc264SpawnHooks.onSummonCommandTryAddEntity(spyLvl, natZombie), "i1520: summon vetoed");
                checkEq(1, events.size(), "i1520: 1 COMMAND event");
                checkEq(EntitySpawnReason.COMMAND.ordinal(), events.get(0).reason(), "i1520: reason COMMAND");
                // Breeding scope (via Mc264ExplosionAnimalOps.onAddBredChild) -> BREEDING.
                events.clear();
                Mc264ExplosionAnimalOps.onAddBredChild(spyLvl, natZombie);
                checkEq(1, events.size(), "i1520: 1 BREEDING event");
                checkEq(EntitySpawnReason.BREEDING.ordinal(), events.get(0).reason(), "i1520: reason BREEDING");
                checkReturn[0] = 0;
            } catch (ReflectiveOperationException | java.io.IOException ex) {
                throw new AssertionError("i1282: bootstrapped spawner test failed", ex);
            } finally {
                if (activeF != null) {
                    try {
                        activeF.set(null, prevActive);
                    } catch (IllegalAccessException ignored) {
                        // Best-effort restore.
                    }
                }
                if (rt != null) {
                    rt.shutdown();
                }
                if (tmp != null) {
                    try (var walk = java.nio.file.Files.walk(tmp)) {
                        walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                            try {
                                java.nio.file.Files.deleteIfExists(path);
                            } catch (java.io.IOException ignored) {
                                // Best-effort cleanup.
                            }
                        });
                    } catch (java.io.IOException ignored) {
                        // Best-effort cleanup.
                    }
                }
            }
        }

        private static final class StubSpawnLevel extends ServerLevel {
            net.minecraft.server.MinecraftServer serverRef;
            net.minecraft.core.RegistryAccess regAccess;
            net.minecraft.util.RandomSource rng;
            net.minecraft.world.DifficultyInstance difficulty;
            java.util.Set<java.util.UUID> seenUuids;
            int nextId;
            int addCalls;
            int difficultyCalls;
            boolean allowAdd;
            boolean unobstructed;

            StubSpawnLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public int getNextEntityId() {
                return nextId++;
            }

            @Override
            public net.minecraft.server.MinecraftServer getServer() {
                return serverRef;
            }

            @Override
            public net.minecraft.core.RegistryAccess registryAccess() {
                return regAccess;
            }

            @Override
            public net.minecraft.util.RandomSource getRandom() {
                return rng;
            }

            @Override
            public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
                return net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS;
            }

            @Override
            public net.minecraft.world.Difficulty getDifficulty() {
                return difficulty.getDifficulty();
            }

            @Override
            public net.minecraft.world.level.block.state.BlockState getBlockState(BlockPos pos) {
                return Blocks.AIR.defaultBlockState();
            }

            @Override
            public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) {
                return net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState();
            }

            @Override
            public net.minecraft.world.level.gamerules.GameRules getGameRules() {
                return new net.minecraft.world.level.gamerules.GameRules(
                    net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS);
            }

            @Override
            public void gameEvent(
                net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> event,
                net.minecraft.world.phys.Vec3 pos,
                net.minecraft.world.level.gameevent.GameEvent.Context ctx
            ) {}

            @Override
            public net.minecraft.world.DifficultyInstance getCurrentDifficultyAt(BlockPos pos) {
                difficultyCalls++;
                return difficulty;
            }

            @Override
            public boolean containsAnyLiquid(net.minecraft.world.phys.AABB box) {
                return false;
            }

            @Override
            public boolean isUnobstructed(net.minecraft.world.entity.Entity entity) {
                return unobstructed;
            }

            @Override
            public boolean tryAddFreshEntityWithPassengers(net.minecraft.world.entity.Entity entity) {
                addCalls++;
                if (!allowAdd) {
                    return false;
                }
                var all = entity.getSelfAndPassengers().toList();
                for (var e : all) {
                    if (seenUuids.contains(e.getUUID())) {
                        return false;
                    }
                }
                for (var e : all) {
                    seenUuids.add(e.getUUID());
                }
                return true;
            }
        }

        private static final class StubSpawnBackend implements com.marrow.hostcore.NativeBackend {
            private final com.marrow.hostcore.NativeBackend delegate;
            java.util.function.LongToIntFunction onDispatch = hookBit -> 0;

            StubSpawnBackend(com.marrow.hostcore.NativeBackend delegate) {
                this.delegate = delegate;
            }

            @Override public String backendName() { return delegate.backendName(); }
            @Override public long hostCapBit() { return delegate.hostCapBit(); }
            @Override public boolean bind(String absDllPath) { return true; }
            @Override public boolean isBound() { return true; }
            @Override public com.marrow.hostcore.OffHeapRegion allocAligned(long bytes, long align) {
                return delegate.allocAligned(bytes, align);
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
            @Override public void shutdown() {}
            @Override public int dispatch(long frameAddr, long hookBit) {
                return onDispatch.applyAsInt(hookBit);
            }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) { return 0; }
            @Override public long query(long kind, long arg, long outAddr, long outCap) {
                if (kind == com.marrow.hostcore.HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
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

        private static final class StubSpawner extends BaseSpawner implements BaseSpawnerAccess {
            Runnable onTick;
            int delayCalls;

            @Override
            public void serverTick(ServerLevel level, BlockPos pos) {
                if (onTick != null) {
                    onTick.run();
                }
            }

            @Override
            public void broadcastEvent(Level level, BlockPos pos, int id) {}

            @Override
            public void marrow$delay(Level level, BlockPos pos) {
                delayCalls++;
                Mc264SpawnHooks.onBaseSpawnerDelay(this);
            }
        }

        private static final class RecProps extends Item.Properties {
            final DataComponentMap.Builder map = DataComponentMap.builder();

            @Override
            public <T> Item.Properties component(DataComponentType<T> type, T value) {
                map.set(type, value);
                return super.component(type, value);
            }
        }
    }
}
