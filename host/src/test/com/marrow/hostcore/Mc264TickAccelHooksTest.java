package com.marrow.hostcore;

import com.marrow.hostcore.HostCoreAgent.Mc264ClassTransformer;
import com.marrow.hostcore.Mc264TickAccelHooks.Code;
import java.io.File;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.reflect.AccessFlag;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

import static java.lang.classfile.Opcode.*;

/** Host-only linkage, configuration and real 26.4.1 transform contracts. */
public final class Mc264TickAccelHooksTest {
    private static final String SERVER = "net/minecraft/server/level/ServerLevel";
    private static final String DISTANCE = "net/minecraft/server/level/DistanceManager";
    private static final String SPAWNER = "net/minecraft/world/level/NaturalSpawner";
    private static final String LEVEL = "net/minecraft/world/ticks/LevelTicks";
    private static final String CHUNK = "net/minecraft/world/ticks/LevelChunkTicks";
    private static final String STATE = SPAWNER + "$SpawnState";
    private static final Map<String, String> ANCHORS = Map.of(
        SERVER, "getBlockRandomPos", DISTANCE, "isBlockTicking", LEVEL, "setValue",
        CHUNK, "UNIQUE_TICK_HASH", SPAWNER, "afterSpawn", STATE, "canSpawnForCategoryLocal");
    private static int checks;

    private Mc264TickAccelHooksTest() {}

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    private static void ownership(boolean server) {
        check(Mc264TickAccelHooks.targetClasses(server).equals(ANCHORS.keySet()), "exact tick targets");
        for (String name : ANCHORS.keySet()) {
            check(Mc264TickAccelHooks.isTargetClass(name, server), name);
            check(Mc264TickAccelHooks.patchClass(name, null, server, null) == null, "null bytes " + name);
            check(Mc264Hooks.isTargetClass(name, server) == Set.of(SERVER, SPAWNER).contains(name),
                "core overlap " + name);
            check(!Mc264RenderAccelHooks.isTargetClass(name, server)
                && !Mc264TerrainHooks.isTargetClass(name, server)
                && !Mc264SceneHooks.isTargetClass(name, server)
                && !Mc264LightAccelHooks.isTargetClass(name, server)
                && !Mc264StorageAccelHooks.isTargetClass(name, server)
                && ((SERVER.equals(name) && Boolean.getBoolean("marrow.accel.worldgen.cold_spill"))
                    || !Mc264WorldgenAccelHooks.isTargetClass(name, server))
                && !Mc264FeatureAccelHooks.targetClasses(server).contains(name)
                && !Mc264NetSyncAccelHooks.isTargetClass(name, server)
                && !Mc264SimBlockAccelHooks.isTargetClass(name, server), "unexpected overlap " + name);
        }
        for (String name : new String[] {null, "java/lang/String", STATE + "$Other"}) {
            check(!Mc264TickAccelHooks.isTargetClass(name, server), "non-target " + name);
            check(Mc264TickAccelHooks.patchClass(name, new byte[4], server, null) == null, "patch " + name);
        }
    }

    private static void reference(String source, String ref) {
        for (String prefix : List.of("net/minecraft/", "com/mojang/", "com/marrow/bridge/",
                "org/lwjgl/", "java/lang/reflect/", "java/lang/invoke/MethodHandle;", "java/lang/invoke/VarHandle;")) {
            check(!ref.contains(prefix), source + " links to " + ref);
        }
    }

    private static void isolation() throws Exception {
        Path origin = Path.of(Mc264TickAccelHooks.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String prefix = "com/marrow/hostcore/Mc264TickAccelHooks";
        List<String> files;
        if (Files.isDirectory(origin)) {
            try (var paths = Files.list(origin.resolve(prefix).getParent())) {
                files = paths.map(p -> "com/marrow/hostcore/" + p.getFileName()).toList();
            }
        } else {
            try (JarFile jar = new JarFile(origin.toFile())) {
                files = jar.stream().map(e -> e.getName()).toList();
            }
        }
        int count = 0;
        for (String name : files) {
            if (!(name.equals(prefix + ".class") || name.startsWith(prefix + "$") && name.endsWith(".class"))) continue;
            count++;
            ClassModel model;
            try (var in = Mc264TickAccelHooks.class.getClassLoader().getResourceAsStream(name)) {
                model = ClassFile.of().parse(in.readAllBytes());
            }
            // String entries describe the target program. Inspect actual linkage and declarations.
            for (var entry : model.constantPool()) {
                if (entry instanceof ClassEntry c) reference(name, c.asInternalName() + ";");
                if (entry instanceof MethodTypeEntry t) reference(name, t.descriptor().stringValue());
                if (entry instanceof MemberRefEntry m
                    && !m.owner().asInternalName().equals("java/lang/invoke/LambdaMetafactory")) {
                    reference(name, m.type().stringValue());
                }
            }
            model.fields().forEach(f -> reference(name, f.fieldType().stringValue()));
            model.methods().forEach(m -> reference(name, m.methodType().stringValue()));
        }
        check(count >= 2, "hook and nested classes scanned");
    }

    private static Class<?> freshState(byte[] bytes) {
        class StateLoader extends ClassLoader {
            Class<?> define() { return defineClass(null, bytes, 0, bytes.length); }
        }
        return new StateLoader().define();
    }

    private static boolean flag(Class<?> state, String name) throws Exception {
        return state.getField(name).getBoolean(null);
    }

    private static void gates() throws Exception {
        byte[] bytes;
        try (var in = Mc264TickAccelHooks.class.getResourceAsStream("/com/marrow/mc264/TickAccelState.class")) {
            if (in == null) return;
            bytes = in.readAllBytes();
        }
        Properties original = System.getProperties();
        try {
            System.setProperties((Properties) original.clone());
            for (String suffix : List.of("accel.force", "accel.ticks", "accel.disable", "accel.stats",
                                         "vessel.enabled", "vessel.profile")) {
                System.clearProperty("marrow." + suffix);
            }
            PerfAccelConfig.resetFromSystemProperties();
            Class<?> state = freshState(bytes);
            check(!flag(state, "tickAccel") && !flag(state, "FORCE") && !flag(state, "EXPLICIT_OFF"), "default off");
            var parse = state.getDeclaredMethod("parseDisableSet", String.class);
            parse.setAccessible(true);
            var tokens = List.of("all", "ticks", "ticks_pos", "ticks_future", "ticks_probe",
                "ticks_spawn", "ticks_pack", "ticks_sim");
            check(parse.invoke(null, String.join(", ", tokens) + ", TICKS_POS , ,").equals(Set.copyOf(tokens)),
                "trim, normalize and deduplicate tokens");
            check(parse.invoke(null, (Object) null).equals(Set.of()) && parse.invoke(null, " ").equals(Set.of()),
                "empty tokens");
            for (String value : List.of("1", " ON ", "yes", "true", "0", "off", "no", "false", "unknown")) {
                System.setProperty("marrow.accel.ticks", value);
                check(flag(freshState(bytes), "FORCE") == PerfAccelConfig.resolveHostAccelGate(value, false, false),
                    "tick property " + value);
            }
            System.setProperty("marrow.accel.force", "true");
            System.setProperty("marrow.accel.ticks", "false");
            Class<?> off = freshState(bytes);
            check(flag(off, "EXPLICIT_OFF") && !flag(off, "FORCE") && !flag(off, "tickAccel"), "opt-out wins");
            off.getField("tickAccel").setBoolean(null, true);
            check(!(boolean) off.getMethod("isActive").invoke(null), "opt-out survives runtime enable");
            System.clearProperty("marrow.accel.ticks");
            for (String token : tokens) {
                System.setProperty("marrow.accel.disable", token);
                Class<?> configured = freshState(bytes);
                for (String feature : List.of("Pos", "Future", "Probe", "Spawn", "Pack", "Sim")) {
                    boolean enabled = !token.equals("all") && !token.equals("ticks")
                        && !token.equalsIgnoreCase("ticks_" + feature);
                    check((boolean) configured.getMethod("is" + feature + "Enabled").invoke(null) == enabled,
                        token + " -> " + feature);
                }
            }
            state.getField("tickAccel").setBoolean(null, true);
            var active = state.getMethod("isActive");
            for (var entry : Map.of("marrow.vessel.enabled", "false", "marrow.vessel.profile", "vanilla_parity").entrySet()) {
                check((boolean) active.invoke(null), "active before " + entry.getKey());
                System.setProperty(entry.getKey(), entry.getValue());
                PerfAccelConfig.resetFromSystemProperties();
                check(PerfAccelConfig.isVesselMasterOrParityDisabled() && !(boolean) active.invoke(null), entry.getKey());
                System.clearProperty(entry.getKey());
                PerfAccelConfig.resetFromSystemProperties();
            }
            var summary = state.getMethod("statsSummary");
            String zero = (String) summary.invoke(null);
            check(zero.equals("tickAccel=true posSamples=0 posMaterialized=0 futureSkips=0 probes=0 smallPacks=0 spawnHits=0 simScans=0"),
                "zero counters");
            int value = 0;
            for (String counter : List.of("posSamples", "posMaterialized", "futureSkips", "probes", "smallPacks", "spawnHits", "simScans")) {
                ((LongAdder) state.getField(counter).get(null)).add(++value);
                check(summary.invoke(null).toString().contains(counter + "=" + value), counter);
            }
            state.getMethod("resetStats").invoke(null);
            check(summary.invoke(null).equals(zero), "reset every counter");
        } finally {
            System.setProperties(original);
            PerfAccelConfig.resetFromSystemProperties();
        }
    }

    private static boolean calls(ClassModel model, String owner, String method) {
        return model.methods().stream().flatMap(m -> m.code().stream()).flatMap(c -> c.elementStream())
            .anyMatch(e -> e instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner)
                && i.name().equalsString(method));
    }

    private static void verify(String name, byte[] out, boolean server, boolean composed, ClassHierarchyResolver resolver) {
        check(out != null, "missing patch " + name);
        var errors = ClassFileHooker.verify(out, resolver);
        check(errors.isEmpty(), name + " " + errors);
        check(Mc264TickAccelHooks.patchClass(name, out, server, resolver) == null, "retransform " + name);
        ClassModel model = ClassFile.of().parse(out);
        switch (name) {
            case SERVER -> {
                check(calls(model, Mc264TickAccelHooks.STATE, "isPosEnabled"), "sample gate");
                check(calls(model, Mc264TickAccelHooks.RUNTIME, "bindSimChunks"), "sim chunks bind");
                check(!composed || calls(model, Mc264Hooks.SERVER_POLICY, "onBlockRandomTick"), "policy preserved");
            }
            case DISTANCE -> check(model.interfaces().stream().anyMatch(i ->
                i.asInternalName().equals(Mc264TickAccelHooks.SIM_CHUNKS_BRIDGE_INTERNAL)), "sim chunks bridge");
            case SPAWNER -> {
                check(calls(model, Mc264TickAccelHooks.STATE, "isSpawnEnabled"), "spawn gate");
                check(!composed || calls(model, Mc264Hooks.SPAWN_HOOKS, "onMobCheckSpawnRules"), "spawn policy preserved");
            }
            case STATE -> check(model.interfaces().stream().anyMatch(i ->
                i.asInternalName().equals(Mc264TickAccelHooks.SPAWN_STATE_BRIDGE_INTERNAL)), "spawn bridge");
            case CHUNK -> check(calls(model, Mc264TickAccelHooks.RUNTIME, "tryPackSmall"), "small pack");
            case LEVEL -> {
                var fields = Map.of("marrow$minNextTick", "J", "marrow$minValid", "Z",
                    "marrow$scanDepth", "I", "marrow$scanDirty", "Z",
                    "marrow$simChunks", "Ljava/lang/Object;");
                for (var pair : fields.entrySet()) {
                    check(model.fields().stream().anyMatch(f -> f.fieldName().equalsString(pair.getKey())
                        && f.fieldType().equalsString(pair.getValue())
                        && f.flags().flags().equals(Set.of(AccessFlag.PRIVATE, AccessFlag.SYNTHETIC))), pair.getKey());
                }
                check(model.interfaces().stream().anyMatch(i ->
                    i.asInternalName().equals(Mc264TickAccelHooks.SIM_CHUNKS_TARGET_INTERNAL)), "sim chunks target");
                check(calls(model, Mc264TickAccelHooks.RUNTIME, "trySortFromSimChunks"), "sim scan call");
            }
            default -> throw new AssertionError(name);
        }
    }

    private static ClassModel read(ClassLoader loader, String name) throws Exception {
        try (var in = loader.getResourceAsStream(name + ".class")) {
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    // Pin the vanilla operations duplicated by the sampler and the allocation-free set lookup.
    private static void dependencies(ClassLoader loader) throws Exception {
        String level = "net/minecraft/world/level/Level";
        String pos = "net/minecraft/core/BlockPos";
        Code sample = new Code(read(loader, level), "getBlockRandomPos", "(IIII)L" + pos + ";");
        sample.op(ALOAD_0).op(ALOAD_0).field(GETFIELD, level, "randValue", "I").constant(3).op(IMUL)
            .constant(1013904223).op(IADD).field(PUTFIELD, level, "randValue", "I")
            .op(ALOAD_0).field(GETFIELD, level, "randValue", "I").constant(2).op(ISHR).local(ISTORE, 5);
        check(sample.next() instanceof NewObjectInstruction n && n.className().asInternalName().equals(pos),
            "sampler creates BlockPos");
        sample.op(DUP).op(ILOAD_1).local(ILOAD, 5).constant(15).op(IAND).op(IADD)
            .op(ILOAD_2).local(ILOAD, 5).constant(16).op(ISHR).local(ILOAD, 4).op(IAND).op(IADD)
            .op(ILOAD_3).local(ILOAD, 5).constant(8).op(ISHR).constant(15).op(IAND).op(IADD)
            .call(INVOKESPECIAL, pos, "<init>", "(III)V").op(ARETURN).end();

        String vec = "net/minecraft/core/Vec3i";
        ClassModel coords = read(loader, vec);
        new Code(coords, "hashCode", "()I").op(ALOAD_0).call(INVOKEVIRTUAL, vec, "getY", "()I")
            .op(ALOAD_0).call(INVOKEVIRTUAL, vec, "getZ", "()I").constant(31).op(IMUL).op(IADD)
            .constant(31).op(IMUL).op(ALOAD_0).call(INVOKEVIRTUAL, vec, "getX", "()I").op(IADD).op(IRETURN).end();
        Code eq = new Code(coords, "equals", "(Ljava/lang/Object;)Z");
        int distinct = eq.op(ALOAD_0).op(ALOAD_1).branch(IF_ACMPNE);
        eq.constant(1).op(IRETURN);
        check(eq.index == distinct && eq.op(ALOAD_1).next() instanceof TypeCheckInstruction t
            && t.opcode() == INSTANCEOF && t.type().asInternalName().equals(vec), "Vec3i identity and type");
        int other = eq.branch(IFEQ);
        int compare = eq.op(ALOAD_1).cast(vec).op(ASTORE_2).branch(GOTO);
        check(eq.index == other, "reject other types");
        eq.constant(0).op(IRETURN);
        check(eq.index == compare, "compare Vec3i components");
        int mismatch = eq.insns.size() - 2;
        for (String method : List.of("getX", "getY", "getZ")) {
            eq.op(ALOAD_0).call(INVOKEVIRTUAL, vec, method, "()I").op(ALOAD_2).call(INVOKEVIRTUAL, vec, method, "()I");
            check(eq.branch(IF_ICMPNE) == mismatch, "Vec3i mismatch " + method);
        }
        booleanResult(eq);

        String tick = "net/minecraft/world/ticks/ScheduledTick";
        String arg = "L" + tick + ";";
        String type = "()Ljava/lang/Object;";
        String position = "()L" + pos + ";";
        Code init = new Code(read(loader, tick), "<clinit>", "()V", true);
        init.at(init.insns.size() - 5).op(NEW).op(DUP).call(INVOKESPECIAL, tick + "$1", "<init>", "()V")
            .field(PUTSTATIC, tick, "UNIQUE_TICK_HASH", "Lit/unimi/dsi/fastutil/Hash$Strategy;").op(RETURN).end();
        ClassModel strategy = read(loader, tick + "$1");
        new Code(strategy, "hashCode", "(" + arg + ")I").constant(31)
            .op(ALOAD_1).call(INVOKEVIRTUAL, tick, "pos", position).call(INVOKEVIRTUAL, pos, "hashCode", "()I")
            .op(IMUL).op(ALOAD_1).call(INVOKEVIRTUAL, tick, "type", type)
            .call(INVOKEVIRTUAL, "java/lang/Object", "hashCode", "()I").op(IADD).op(IRETURN).end();
        Code same = new Code(strategy, "equals", "(" + arg + arg + ")Z");
        int notIdentical = same.op(ALOAD_1).op(ALOAD_2).branch(IF_ACMPNE);
        same.constant(1).op(IRETURN);
        check(same.index == notIdentical, "tick identity");
        int missing = same.op(ALOAD_1).branch(IFNULL);
        int present = same.op(ALOAD_2).branch(IFNONNULL);
        check(same.index == missing, "null tick");
        same.constant(0).op(IRETURN);
        check(same.index == present, "non-null ticks");
        int unequal = same.insns.size() - 2;
        same.op(ALOAD_1).call(INVOKEVIRTUAL, tick, "type", type).op(ALOAD_2).call(INVOKEVIRTUAL, tick, "type", type);
        check(same.branch(IF_ACMPNE) == unequal, "tick type identity");
        same.op(ALOAD_1).call(INVOKEVIRTUAL, tick, "pos", position).op(ALOAD_2).call(INVOKEVIRTUAL, tick, "pos", position)
            .call(INVOKEVIRTUAL, pos, "equals", "(Ljava/lang/Object;)Z");
        check(same.branch(IFEQ) == unequal, "tick position equality");
        booleanResult(same);

        // Pin the SimulationChunkTracker / ChunkLevel / ServerChunkCache invariant behind ticks_sim.
        String chunkLevel = "net/minecraft/server/level/ChunkLevel";
        Code blockTick = new Code(read(loader, chunkLevel), "isBlockTicking", "(I)Z", true);
        int notBlock = blockTick.op(ILOAD_0).constant(32).branch(IF_ICMPGT);
        int btRet = blockTick.constant(1).branch(GOTO);
        check(blockTick.index == notBlock, "isBlockTicking false branch");
        blockTick.constant(0);
        check(blockTick.index == btRet, "isBlockTicking return");
        blockTick.op(IRETURN).end();

        String tracker = "net/minecraft/server/level/SimulationChunkTracker";
        String l2b = "it/unimi/dsi/fastutil/longs/Long2ByteMap";
        ClassModel trackerModel = read(loader, tracker);
        Code tGet = new Code(trackerModel, "getLevel", "(J)I");
        tGet.op(ALOAD_0).field(GETFIELD, tracker, "chunks", "L" + l2b + ";").op(LLOAD_1)
            .call(INVOKEINTERFACE, l2b, "get", "(J)B").op(IRETURN).end();
        Code tInit = new Code(trackerModel, "<init>", "(Lnet/minecraft/world/level/TicketStorage;)V");
        int defRet = tInit.unique(i -> i instanceof InvokeInstruction inv && inv.name().equalsString("defaultReturnValue"));
        tInit.at(defRet - 3).op(ALOAD_0).field(GETFIELD, tracker, "chunks", "L" + l2b + ";")
            .constant(33).call(INVOKEINTERFACE, l2b, "defaultReturnValue", "(B)V");
        Code tSet = new Code(trackerModel, "setLevel", "(JI)V");
        int putBranch = tSet.op(ILOAD_3).constant(33).branch(IF_ICMPLT);
        tSet.op(ALOAD_0).field(GETFIELD, tracker, "chunks", "L" + l2b + ";").op(LLOAD_1)
            .call(INVOKEINTERFACE, l2b, "remove", "(J)B").op(POP);
        int tEnd = tSet.branch(GOTO);
        check(tSet.index == putBranch, "setLevel put branch");
        tSet.op(ALOAD_0).field(GETFIELD, tracker, "chunks", "L" + l2b + ";").op(LLOAD_1).op(ILOAD_3).op(I2B)
            .call(INVOKEINTERFACE, l2b, "put", "(JB)B").op(POP);
        check(tSet.index == tEnd, "setLevel end");
        tSet.op(RETURN).end();

        String cache = "net/minecraft/server/level/ServerChunkCache";
        Code posTick = new Code(read(loader, cache), "isPositionTicking", "(J)Z");
        int cont = posTick.op(ALOAD_0).field(GETFIELD, cache, "level", "L" + SERVER + ";").op(LLOAD_1)
            .call(INVOKEVIRTUAL, SERVER, "shouldTickBlocksAt", "(J)Z").branch(IFNE);
        posTick.constant(0).op(IRETURN);
        check(posTick.index == cont, "isPositionTicking gates on shouldTickBlocksAt");

        ClassModel cmDm = read(loader, "net/minecraft/server/level/ChunkMap$DistanceManager");
        check(cmDm.methods().stream().noneMatch(m -> m.methodName().equalsString("inBlockTickingRange")),
            "ChunkMap$DistanceManager inherits inBlockTickingRange");
    }

    private static void booleanResult(Code code) {
        int result = code.constant(1).branch(GOTO);
        code.constant(0);
        check(code.index == result, "boolean result");
        code.op(IRETURN).end();
    }

    private static int realClasses() throws Exception {
        String jar = System.getenv("MARROW_MC264_JAR");
        Path primary = jar == null || jar.isBlank() ? Path.of("host/build/mc-cache/26.4.1/client.jar") : Path.of(jar);
        String cp = System.getenv().getOrDefault("MARROW_MC264_CP", "");
        boolean hasPrimary = Files.isRegularFile(primary);
        if (!hasPrimary && cp.isBlank()) return 0;
        var urls = new ArrayList<URL>();
        if (hasPrimary) urls.add(primary.toUri().toURL());
        // Verification of the untouched ServerLevel constructor needs fastutil's map hierarchy.
        // A jar-only invocation can use the adjacent CI cache or launcher library tree.
        if (cp.isBlank() && hasPrimary) {
            Path fastutil = primary.resolveSibling("fastutil.jar");
            Path dir = primary.toAbsolutePath().getParent();
            if (!Files.isRegularFile(fastutil) && dir.endsWith("com/mojang/minecraft/26.4.1")) {
                fastutil = dir.resolve("../../../../it/unimi/dsi/fastutil/8.5.19/fastutil-8.5.19.jar").normalize();
            }
            if (Files.isRegularFile(fastutil)) urls.add(fastutil.toUri().toURL());
        }
        for (String part : cp.split(Pattern.quote(File.pathSeparator))) {
            if (!part.isBlank()) {
                Path p = Path.of(part.trim());
                if (Files.isRegularFile(p)) urls.add(p.toUri().toURL());
            }
        }
        if (urls.isEmpty()) return 0;
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), Mc264TickAccelHooks.class.getClassLoader())) {
            if (loader.getResource(SERVER + ".class") == null) return 0;
            dependencies(loader);
            var resolver = ClassFileHooker.offlineResolver(ClassFileHooker.resolverFor(loader));
            for (boolean server : new boolean[] {false, true}) {
                var tx = new Mc264ClassTransformer(server, false, true, true, new HostDiagRing());
                for (String name : ANCHORS.keySet()) {
                    byte[] raw;
                    try (var in = loader.getResourceAsStream(name + ".class")) {
                        raw = in.readAllBytes();
                    }
                    byte[] core = Mc264Hooks.patchClass(name, raw, server, resolver);
                    check((core != null) == Set.of(SERVER, SPAWNER).contains(name), "core ownership " + name);
                    for (byte[] input : core == null ? new byte[][] {raw} : new byte[][] {raw, core}) {
                        verify(name, Mc264TickAccelHooks.patchClass(name, input, server, resolver), server, input == core, resolver);
                        byte[] drift = input.clone();
                        int index = new String(drift, StandardCharsets.ISO_8859_1).indexOf(ANCHORS.get(name));
                        check(index >= 0, "missing anchor " + name);
                        drift[index] = '!';
                        check(Mc264TickAccelHooks.patchClass(name, drift, server, resolver) == null, "accepted drift " + name);
                    }
                    verify(name, tx.transform(loader, name, null, null, raw), server, true, resolver);
                    if (DISTANCE.equals(name)) {
                        byte[] tickFirst = Mc264TickAccelHooks.patchClass(name, raw, server, resolver);
                        byte[] bothA = Mc264RenderDistanceHooks.patchClass(name, tickFirst, server, 64, resolver);
                        check(bothA != null && ClassFileHooker.verify(bothA, resolver).isEmpty(),
                            "DistanceManager tick->rd64");
                        byte[] rdFirst = Mc264RenderDistanceHooks.patchClass(name, raw, server, 64, resolver);
                        byte[] bothB = Mc264TickAccelHooks.patchClass(name, rdFirst, server, resolver);
                        verify(name, bothB, server, true, resolver);
                    }
                }
                check(!tx.hasPatchSetFailure(Mc264ClassTransformer.PATCH_SET_TICK_ACCEL), "tick patch failure");
                check(!tx.hasPatchSetFailure(Mc264ClassTransformer.PATCH_SET_CORE), "core patch failure");
            }
        }
        return ANCHORS.size();
    }

    public static void main(String[] args) throws Exception {
        ownership(false);
        ownership(true);
        isolation();
        gates();
        int verified = realClasses();
        System.out.println("[Mc264TickAccelHooksTest] PASS (" + checks + " checks, real264ClassesVerified=" + verified + ")");
    }
}
