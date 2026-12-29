package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Verifies {@link Mc264StorageAccelHooks} against real Minecraft {@code 26.4.1} bytecode
 * (both client and dedicated server sides), checks disjoint target ownership, idempotency,
 * volatile injected field flags, exported helper signatures, zero client-only and zero
 * reflection/MethodHandle/VarHandle references, and {@code StorageAccelState} default-off behavior.
 */
public final class Mc264StorageAccelHooksTest {
    private static int checks;

    private Mc264StorageAccelHooksTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static Path findMc264Jar() {
        String env = System.getenv("MARROW_MC264_JAR");
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null && !cp.isBlank()) {
            for (String part : cp.split(Pattern.quote(File.pathSeparator))) {
                if (part.isBlank()) {
                    continue;
                }
                Path p = Path.of(part.trim());
                if (Files.isRegularFile(p) && p.getFileName().toString().contains("minecraft-26.4.1")) {
                    return p;
                }
            }
        }
        Path cached = Path.of("host", "build", "mc-cache", "26.4.1", "client.jar");
        return Files.isRegularFile(cached) ? cached : null;
    }

    private static List<JarFile> openClasspathJars(Path primaryJar) throws IOException {
        List<JarFile> jars = new ArrayList<>();
        jars.add(new JarFile(primaryJar.toFile()));
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null && !cp.isBlank()) {
            for (String part : cp.split(Pattern.quote(File.pathSeparator))) {
                if (part.isBlank()) {
                    continue;
                }
                Path p = Path.of(part.trim());
                if (Files.isRegularFile(p) && p.toString().endsWith(".jar") && !p.equals(primaryJar)) {
                    jars.add(new JarFile(p.toFile()));
                }
            }
        }
        return jars;
    }

    private static ClassHierarchyResolver resolverForJars(List<JarFile> jars) {
        ClassHierarchyResolver fromJars = ClassHierarchyResolver.ofResourceParsing((ClassDesc cd) -> {
            String desc = cd.descriptorString();
            if (!desc.startsWith("L") || !desc.endsWith(";")) {
                return null;
            }
            String entryName = desc.substring(1, desc.length() - 1) + ".class";
            for (JarFile jf : jars) {
                JarEntry e = jf.getJarEntry(entryName);
                if (e != null) {
                    try {
                        return jf.getInputStream(e);
                    } catch (IOException ex) {
                        return null;
                    }
                }
            }
            return null;
        });
        // lz4-java is omitted from the 18-JAR compile-only MARROW_MC264_CP; supply its two stream
        // superclasses so ClassFile.verify checks RegionFileVersion's untouched LZ4 lambdas offline.
        ClassHierarchyResolver lz4Fallback = ClassHierarchyResolver.of(
            List.of(),
            Map.of(
                ClassDesc.ofInternalName("net/jpountz/lz4/LZ4BlockOutputStream"),
                ClassDesc.ofInternalName("java/io/FilterOutputStream"),
                ClassDesc.ofInternalName("net/jpountz/lz4/LZ4BlockInputStream"),
                ClassDesc.ofInternalName("java/io/FilterInputStream")
            )
        );
        return ClassFileHooker.offlineResolver(
            fromJars.orElse(lz4Fallback).orElse(ClassHierarchyResolver.defaultResolver())
        );
    }

    private static Set<String> publicStaticMethods(Path classFile) throws IOException {
        ClassModel cm = ClassFile.of().parse(Files.readAllBytes(classFile));
        Set<String> out = new HashSet<>();
        for (MethodModel mm : cm.methods()) {
            if (mm.flags().has(AccessFlag.PUBLIC) && mm.flags().has(AccessFlag.STATIC)) {
                out.add(mm.methodName().stringValue() + mm.methodType().stringValue());
            }
        }
        return out;
    }

    private static boolean hasInterface(ClassModel model, String internalName) {
        for (ClassEntry ce : model.interfaces()) {
            if (internalName.equals(ce.asInternalName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean callsRuntime(ClassModel model, String method, String hook) {
        for (var mm : model.methods()) {
            if (!mm.methodName().equalsString(method) || mm.code().isEmpty()) continue;
            for (var el : mm.code().get()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction call
                        && call.owner().asInternalName().equals(Mc264WorldgenAccelHooks.RUNTIME)
                        && call.name().equalsString(hook)) return true;
            }
        }
        return false;
    }

    private static boolean hasVolatileField(ClassModel model, String fieldName) {
        for (FieldModel fm : model.fields()) {
            if (fieldName.equals(fm.fieldName().stringValue())) {
                return fm.flags().has(AccessFlag.VOLATILE);
            }
        }
        return false;
    }

    private static void testTargetsAndDisjointOwnership() {
        Set<String> clientTargets = Mc264StorageAccelHooks.targetClasses(false);
        Set<String> serverTargets = Mc264StorageAccelHooks.targetClasses(true);
        check(clientTargets.equals(serverTargets), "client and dedicated server share the same storage targets");
        check(clientTargets.size() == 4, "exactly 4 storage accel targets");
        check(clientTargets.contains(Mc264StorageAccelHooks.CLS_REGION_FILE_STORAGE), "targets RegionFileStorage");
        check(clientTargets.contains(Mc264StorageAccelHooks.CLS_REGION_FILE), "targets RegionFile");
        check(clientTargets.contains(Mc264StorageAccelHooks.CLS_REGION_FILE_VERSION), "targets RegionFileVersion");
        check(clientTargets.contains(Mc264StorageAccelHooks.CLS_IO_WORKER), "targets IOWorker");

        for (String cls : clientTargets) {
            check(Mc264StorageAccelHooks.isTargetClass(cls, false), "isTargetClass client: " + cls);
            check(Mc264StorageAccelHooks.isTargetClass(cls, true), "isTargetClass server: " + cls);
            check(Mc264StorageAccelHooks.patchClass(cls, null, false, null) == null, "null bytes -> null: " + cls);
            check(!Mc264Hooks.isTargetClass(cls, false), "disjoint from Mc264Hooks (client): " + cls);
            check(!Mc264Hooks.isTargetClass(cls, true), "disjoint from Mc264Hooks (server): " + cls);
            check(!Mc264RenderAccelHooks.isTargetClass(cls, false), "disjoint from Mc264RenderAccelHooks: " + cls);
            check(!Mc264TerrainHooks.isTargetClass(cls, false), "disjoint from Mc264TerrainHooks: " + cls);
            check(!Mc264SceneHooks.isTargetClass(cls, false), "disjoint from Mc264SceneHooks: " + cls);
            check(!Mc264LightAccelHooks.isTargetClass(cls, false), "disjoint from Mc264LightAccelHooks: " + cls);
        }

        check(!Mc264StorageAccelHooks.isTargetClass(null, false), "null name -> false");
        check(!Mc264StorageAccelHooks.isTargetClass("java/lang/String", false), "non-target -> false");
        check(Mc264StorageAccelHooks.patchClass("java/lang/String", new byte[4], false, null) == null,
            "non-target patchClass -> null");
    }

    private static void checkForbiddenRefs(List<Path> prodClasses) throws IOException {
        List<String> forbidden = List.of(
            "net/minecraft/client/",
            "com/mojang/blaze3d/",
            "com/mojang/renderpearl/",
            "org/lwjgl/",
            "java/lang/reflect/",
            "java/lang/invoke/VarHandle",
            "privateLookupIn",
            "findVirtual",
            "findStatic",
            "findSpecial",
            "findGetter",
            "findSetter",
            "findVarHandle",
            "unreflect",
            "sun/misc/Unsafe"
        );
        for (Path clsPath : prodClasses) {
            String ascii = new String(Files.readAllBytes(clsPath), StandardCharsets.ISO_8859_1);
            for (String tok : forbidden) {
                check(!ascii.contains(tok), clsPath.getFileName() + " must not reference " + tok);
            }
        }
    }

    private static void testExportedSignaturesAndServerSafety() throws Exception {
        Path base = Path.of("host", "build", "core-classes-agent");
        Path hooksDir = base.resolve("com/marrow/hostcore");
        if (Files.isDirectory(hooksDir)) {
            List<Path> hookClasses = new ArrayList<>();
            try (Stream<Path> walk = Files.list(hooksDir)) {
                walk.filter(p -> {
                    String fn = p.getFileName().toString();
                    return (fn.equals("Mc264StorageAccelHooks.class")
                        || fn.startsWith("Mc264StorageAccelHooks$"))
                        && fn.endsWith(".class");
                }).forEach(hookClasses::add);
            }
            check(hookClasses.size() >= 3, "discovered Mc264StorageAccelHooks classes: " + hookClasses.size());
            checkForbiddenRefs(hookClasses);
        }

        Path stateCls = base.resolve("com/marrow/mc264/StorageAccelState.class");
        Path rtCls = base.resolve("com/marrow/mc264/StorageAccelRuntime.class");
        if (!Files.isRegularFile(stateCls) || !Files.isRegularFile(rtCls)) {
            return;
        }
        Set<String> rtExports = publicStaticMethods(rtCls);
        for (String target : Mc264StorageAccelHooks.targetClasses(false)) {
            for (ClassFileHooker.Hook h : Mc264StorageAccelHooks.hooksFor(target, false)) {
                check(Mc264StorageAccelHooks.RUNTIME.equals(h.targetOwner()),
                    "hook owner is StorageAccelRuntime: " + h.targetOwner());
                String sig = h.targetName() + h.targetDesc();
                check(rtExports.contains(sig), "StorageAccelRuntime exports public static " + sig);
            }
        }
        for (String sig : List.of(
            "onRegionBeforeWrite(Lnet/minecraft/world/level/chunk/storage/RegionFile;Ljava/nio/ByteBuffer;)V",
            "onWriteHeaderInWrite(Lnet/minecraft/world/level/chunk/storage/RegionFile;Lnet/minecraft/world/level/ChunkPos;)V",
            "shouldDeferCommitOp(Lnet/minecraft/world/level/chunk/storage/RegionFile;Lnet/minecraft/world/level/ChunkPos;)Z",
            "onFreeSectorsInWrite(Lnet/minecraft/world/level/chunk/storage/RegionBitmap;IILnet/minecraft/world/level/chunk/storage/RegionFile;)V",
            "onRegionAfterWrite(Lnet/minecraft/world/level/chunk/storage/RegionFile;)V",
            "onIoWorkerAfterStoreFailure(Ljava/util/SequencedMap;Lnet/minecraft/world/level/chunk/storage/RegionFileStorage;)V"
        )) {
            check(rtExports.contains(sig), "StorageAccelRuntime exports " + sig);
        }

        List<Path> prodClasses = new ArrayList<>();
        prodClasses.add(stateCls);
        prodClasses.add(rtCls);
        try (Stream<Path> walk = Files.list(base.resolve("com/marrow/mc264"))) {
            walk.filter(p -> {
                String fn = p.getFileName().toString();
                return (fn.startsWith("StorageAccelRuntime$") || fn.startsWith("StorageAccelState$"))
                    && fn.endsWith(".class");
            }).forEach(prodClasses::add);
        }
        check(prodClasses.size() >= 5, "discovered nested StorageAccel production classes: " + prodClasses.size());
        checkForbiddenRefs(prodClasses);

        Class<?> sas = Class.forName("com.marrow.mc264.StorageAccelState");
        Field storageAccel = sas.getField("storageAccel");
        Field force = sas.getField("FORCE");
        if (!force.getBoolean(null)) {
            check(!storageAccel.getBoolean(null), "storageAccel defaults to false on bare Marrow");
        }
        Method summary = sas.getMethod("statsSummary");
        String s = (String) summary.invoke(null);
        check(s != null && s.contains("storageAccel=") && s.contains("header(") && s.contains("force("),
            "statsSummary formats state");

        // Also verify Mc264WorldgenAccelHooks + WorldgenAccelState/Runtime server safety and defaults.
        List<Path> wgHookClasses = new ArrayList<>();
        try (Stream<Path> walk = Files.list(base.resolve("com/marrow/hostcore"))) {
            walk.filter(p -> {
                String fn = p.getFileName().toString();
                return (fn.equals("Mc264WorldgenAccelHooks.class")
                    || fn.startsWith("Mc264WorldgenAccelHooks$"))
                    && fn.endsWith(".class");
            }).forEach(wgHookClasses::add);
        }
        check(wgHookClasses.size() >= 2, "discovered Mc264WorldgenAccelHooks classes: " + wgHookClasses.size());
        checkForbiddenRefs(wgHookClasses);

        Path wgStateCls = base.resolve("com/marrow/mc264/WorldgenAccelState.class");
        Path wgRtCls = base.resolve("com/marrow/mc264/WorldgenAccelRuntime.class");
        Path cbsCls = base.resolve("com/marrow/mc264/CompressedBitStorage.class");
        Path dormantCls = base.resolve("com/marrow/mc264/DormantChunkCompression.class");
        check(Files.isRegularFile(wgStateCls), "WorldgenAccelState.class present");
        check(Files.isRegularFile(wgRtCls), "WorldgenAccelRuntime.class present");
        check(Files.isRegularFile(cbsCls), "CompressedBitStorage.class present");
        check(Files.isRegularFile(dormantCls), "DormantChunkCompression.class present");
        List<Path> wgProdClasses = new ArrayList<>();
        wgProdClasses.add(wgStateCls);
        wgProdClasses.add(wgRtCls);
        wgProdClasses.add(cbsCls);
        wgProdClasses.add(dormantCls);
        try (Stream<Path> walk = Files.list(base.resolve("com/marrow/mc264"))) {
            walk.filter(p -> {
                String fn = p.getFileName().toString();
                return (fn.startsWith("WorldgenAccelRuntime$") || fn.startsWith("WorldgenAccelState$")
                        || fn.startsWith("ColdSectionCodec") || fn.startsWith("ColdChunkStore") || fn.startsWith("MmapColdArena")
                        || fn.startsWith("CompressedBitStorage$") || fn.startsWith("DormantChunkCompression$"))
                    && fn.endsWith(".class");
            }).forEach(wgProdClasses::add);
        }
        check(wgProdClasses.size() >= 5, "discovered nested WorldgenAccel production classes: " + wgProdClasses.size());
        checkForbiddenRefs(wgProdClasses);

        Class<?> was = Class.forName("com.marrow.mc264.WorldgenAccelState");
        if (!was.getField("FORCE").getBoolean(null)) {
            check(!was.getField("worldgenAccel").getBoolean(null), "worldgenAccel defaults to false on bare Marrow");
            check(!(boolean) was.getMethod("isImposterSectionElisionEnabled").invoke(null), "imposter default off");
            check(!(boolean) was.getMethod("isInternUniformEnabled").invoke(null), "uniform default off");
        }
        String ws = (String) was.getMethod("statsSummary").invoke(null);
        check(ws != null && ws.contains("worldgenAccel=") && ws.contains("biome(")
            && ws.contains("pack(") && ws.contains("climate("), "worldgen statsSummary formats state");

        // #4019 follow-up: Mc264Adapter.onClientChunkUnloaded must release ColdChunkStore only in a
        // FORCE_COLD_SPILL-gated finally block, never before flushAndUnloadColumn on the flush path.
        Path adCls = base.resolve("com/marrow/mc264/Mc264Adapter.class");
        if (Files.isRegularFile(adCls)) {
            ClassModel adModel = ClassFile.of().parse(adCls);
            var unloadCode = adModel.methods().stream()
                .filter(mm -> mm.methodName().equalsString("onClientChunkUnloaded"))
                .findFirst().orElseThrow().code().orElseThrow();
            List<java.lang.classfile.Instruction> insns = unloadCode.elementStream()
                .filter(java.lang.classfile.Instruction.class::isInstance)
                .map(java.lang.classfile.Instruction.class::cast).toList();
            int flushIdx = -1;
            int forceReads = 0;
            List<Integer> releaseIdxs = new ArrayList<>();
            for (int i = 0; i < insns.size(); i++) {
                var insn = insns.get(i);
                if (insn instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    if (inv.name().equalsString("flushAndUnloadColumn")) flushIdx = i;
                    if (inv.owner().asInternalName().equals(Mc264WorldgenAccelHooks.COLD_STORE)
                            && inv.name().equalsString("onUnload")) {
                        releaseIdxs.add(i);
                    }
                } else if (insn instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && fi.opcode() == java.lang.classfile.Opcode.GETSTATIC
                        && fi.owner().asInternalName().equals(Mc264WorldgenAccelHooks.STATE)
                        && fi.name().equalsString("FORCE_COLD_SPILL")) {
                    forceReads++;
                }
            }
            check(flushIdx > 0, "onClientChunkUnloaded calls flushAndUnloadColumn");
            check(forceReads >= 2 && forceReads == releaseIdxs.size(),
                "every ColdChunkStore.onUnload in onClientChunkUnloaded is gated on FORCE_COLD_SPILL");
            boolean hasAfterFlush = false;
            boolean earlyOnlyReturns = true;
            for (int idx : releaseIdxs) {
                if (idx > flushIdx) {
                    hasAfterFlush = true;
                } else if (idx + 1 >= insns.size()
                        || insns.get(idx + 1).opcode() != java.lang.classfile.Opcode.RETURN) {
                    earlyOnlyReturns = false;
                }
            }
            check(hasAfterFlush && earlyOnlyReturns,
                "ColdChunkStore.onUnload runs after flushAndUnloadColumn (or directly before early return)");
            check(unloadCode.exceptionHandlers().stream().anyMatch(eh -> eh.catchType().isEmpty()),
                "onClientChunkUnloaded has finally catch-all handler");
        }
    }

    private static int testRealMc264Jar(boolean cold) throws Exception {
        Path mcJar = findMc264Jar();
        if (mcJar == null) {
            return 0;
        }
        int verified = 0;
        List<JarFile> jars = openClasspathJars(mcJar);
        try {
            JarFile primary = jars.get(0);
            ClassHierarchyResolver resolver = resolverForJars(jars);
            ClassFile verifier = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));

            for (boolean dedicatedServer : new boolean[] { false, true }) {
                HostDiagRing diag = new HostDiagRing();
                HostCoreAgent.Mc264ClassTransformer tx =
                    new HostCoreAgent.Mc264ClassTransformer(dedicatedServer, false, true, true, diag);

                for (String internal : Mc264StorageAccelHooks.targetClasses(dedicatedServer)) {
                    JarEntry entry = primary.getJarEntry(internal + ".class");
                    check(entry != null, "26.4.1 jar contains " + internal);
                    byte[] raw;
                    try (InputStream in = primary.getInputStream(entry)) {
                        raw = in.readAllBytes();
                    }
                    byte[] patched = Mc264StorageAccelHooks.patchClass(internal, raw, dedicatedServer, resolver);
                    check(patched != null && patched.length > 0, "patched " + internal);
                    check(Mc264StorageAccelHooks.patchClass(internal, patched, dedicatedServer, resolver) == null,
                        "idempotent patchClass for " + internal);

                    List<VerifyError> errs = verifier.verify(patched);
                    check(errs.isEmpty(), "bytecode verification passed for " + internal + ": " + errs);

                    ClassModel pm = verifier.parse(patched);
                    switch (internal) {
                        case Mc264StorageAccelHooks.CLS_REGION_FILE_STORAGE ->
                            check(hasInterface(pm, Mc264StorageAccelHooks.STORAGE_BRIDGE_INTERNAL),
                                "RegionFileStorage implements RegionFileStorageBridge");
                        case Mc264StorageAccelHooks.CLS_REGION_FILE -> {
                            check(hasInterface(pm, Mc264StorageAccelHooks.REGION_FILE_BRIDGE_INTERNAL),
                                "RegionFile implements RegionFileBridge");
                            check(hasVolatileField(pm, "marrow$sync"), "marrow$sync is volatile");
                            check(hasVolatileField(pm, "marrow$dirtyForForce"), "marrow$dirtyForForce is volatile");
                            check(hasVolatileField(pm, "marrow$storageState"), "marrow$storageState is volatile");
                        }
                        default -> {}
                    }

                    byte[] viaTx = tx.transform(null, internal, null, null, raw);
                    check(viaTx != null && viaTx.length > 0,
                        "Mc264ClassTransformer patched " + internal + " (server=" + dedicatedServer + ")");
                    if (!dedicatedServer) {
                        verified++;
                    }
                }
                check(!tx.hasPatchSetFailure(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_STORAGE_ACCEL),
                    "transformer has zero storage accel failures (server=" + dedicatedServer + ")");

                Set<String> wgTargets = Mc264WorldgenAccelHooks.targetClasses(dedicatedServer);
                check(wgTargets.size() == (cold ? (dedicatedServer ? 13 : 14) : 9), "cold spill targets for this side");
                check(!Mc264WorldgenAccelHooks.isTargetClass(null, dedicatedServer), "wg null name -> false");
                check(!Mc264WorldgenAccelHooks.isTargetClass("java/lang/String", dedicatedServer), "wg non-target -> false");
                check(Mc264WorldgenAccelHooks.patchClass("java/lang/String", new byte[4], dedicatedServer, null) == null,
                    "wg non-target patch -> null");
                for (String internal : wgTargets) {
                    check(Mc264WorldgenAccelHooks.isTargetClass(internal, dedicatedServer),
                        "wg isTargetClass: " + internal);
                    check(Mc264WorldgenAccelHooks.patchClass(internal, null, dedicatedServer, null) == null,
                        "wg null bytes -> null: " + internal);
                    check(!Mc264StorageAccelHooks.isTargetClass(internal, dedicatedServer),
                        "wg disjoint from Mc264StorageAccelHooks: " + internal);
                    check(!Mc264LightAccelHooks.isTargetClass(internal, dedicatedServer),
                        "wg disjoint from Mc264LightAccelHooks: " + internal);
                    check(!Mc264RenderAccelHooks.isTargetClass(internal, false),
                        "wg disjoint from Mc264RenderAccelHooks: " + internal);
                    check(!Mc264TerrainHooks.isTargetClass(internal, false),
                        "wg disjoint from Mc264TerrainHooks: " + internal);
                    check(!Mc264SceneHooks.isTargetClass(internal, false),
                        "wg disjoint from Mc264SceneHooks: " + internal);

                    JarEntry entry = primary.getJarEntry(internal + ".class");
                    check(entry != null, "26.4.1 jar contains " + internal);
                    byte[] raw;
                    try (InputStream in = primary.getInputStream(entry)) {
                        raw = in.readAllBytes();
                    }
                    byte[] patched = Mc264WorldgenAccelHooks.patchClass(internal, raw, dedicatedServer, resolver);
                    check(patched != null && patched.length > 0, "wg patched " + internal);
                    check(Mc264WorldgenAccelHooks.patchClass(internal, patched, dedicatedServer, resolver) == null,
                        "wg idempotent patchClass for " + internal);
                    List<VerifyError> errs = verifier.verify(patched);
                    check(errs.isEmpty(), "wg bytecode verification passed for " + internal + ": " + errs);

                    if (Mc264Hooks.CLS_SERVER_LEVEL.equals(internal)) {
                        check(verifier.parse(patched).methods().stream().filter(mm -> mm.methodName().equalsString("unload"))
                            .anyMatch(mm -> mm.code().orElseThrow().elementStream().anyMatch(el ->
                                el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                    && inv.owner().asInternalName().equals(Mc264WorldgenAccelHooks.COLD_STORE)
                                    && inv.name().equalsString("onUnload"))), "server unload releases after save");
                    }
                    if (cold && (Mc264WorldgenAccelHooks.CLS_CHUNK_ACCESS.equals(internal)
                            || Mc264WorldgenAccelHooks.CLS_LEVEL_CHUNK.equals(internal))) {
                        for (var method : verifier.parse(patched).methods()) {
                            String name = method.methodName().stringValue();
                            if (name.equals("<init>") || name.equals("getSections") || name.startsWith("marrow$")
                                    || method.code().isEmpty()) continue;
                            check(method.code().get().elementStream().noneMatch(el ->
                                el instanceof java.lang.classfile.instruction.FieldInstruction field
                                    && field.opcode() == java.lang.classfile.Opcode.GETFIELD
                                    && field.name().equalsString("sections")), "raw sections read in " + name);
                        }
                    }
                    if (Mc264WorldgenAccelHooks.CLS_PALETTED_CONTAINER.equals(internal)) {
                        ClassModel pm = verifier.parse(patched);
                        check(hasInterface(pm, Mc264WorldgenAccelHooks.PACK_BRIDGE_INTERNAL),
                            "PalettedContainer implements PackBridge");
                        int detCalls = 0, zbCalls = 0, rawDetNews = 0, rawZbNews = 0;
                        boolean hasReplaceStorage = false;
                        for (var mm : pm.methods()) {
                            if ("marrow$replaceStorage".equals(mm.methodName().stringValue())
                                && "(Ljava/lang/Object;Ljava/lang/Object;)Z".equals(mm.methodType().stringValue())) {
                                hasReplaceStorage = true;
                            }
                            var cm = mm.code().orElse(null);
                            if (cm == null) continue;
                            for (var ce : cm) {
                                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                    && Mc264WorldgenAccelHooks.RUNTIME.equals(inv.owner().asInternalName())) {
                                    if ("palettedThreadingDetector".equals(inv.name().stringValue())) detCalls++;
                                    if ("zeroBitStorage".equals(inv.name().stringValue())) zbCalls++;
                                } else if (ce instanceof java.lang.classfile.instruction.NewObjectInstruction nw) {
                                    String cls = nw.className().asInternalName();
                                    if ("net/minecraft/util/ThreadingDetector".equals(cls)) rawDetNews++;
                                    if ("net/minecraft/util/ZeroBitStorage".equals(cls)) rawZbNews++;
                                }
                            }
                        }
                        check(hasReplaceStorage, "PalettedContainer defines PackBridge.marrow$replaceStorage");
                        check(detCalls == 4 && rawDetNews == 0,
                            "PalettedContainer rewrote all ThreadingDetector allocations: " + detCalls + "/" + rawDetNews);
                        check(zbCalls == 2 && rawZbNews == 0,
                            "PalettedContainer rewrote both ZeroBitStorage allocations: " + zbCalls + "/" + rawZbNews);
                    }
                    if (cold && Mc264WorldgenAccelHooks.CLS_CHUNK_ACCESS.equals(internal)) {
                        ClassModel pm = verifier.parse(patched);
                        check(hasVolatileField(pm, "sections") && hasVolatileField(pm, "marrow$coldSpill"),
                            "sections and spill handle safely published");
                        check(hasInterface(pm, Mc264WorldgenAccelHooks.COLD_CHUNK_BRIDGE_INTERNAL), "chunk bridge");
                    }
                    if (Mc264WorldgenAccelHooks.CLS_LEVEL_CHUNK.equals(internal)) {
                        ClassModel pm = verifier.parse(patched);
                        check(hasInterface(pm, Mc264WorldgenAccelHooks.ColdLevelBridge.class.getName().replace('.', '/')),
                            "only patched chunks can spill");
                        for (var method : pm.methods()) {
                            if (!method.methodName().equalsString("replaceWithPacketData")
                                    && !method.methodName().equalsString("replaceBiomes")) continue;
                            check(method.code().orElseThrow().elementStream().anyMatch(el ->
                                el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                    && inv.name().equalsString("getSections")), "packet updates fault in sections");
                        }
                    }
                    if (Mc264WorldgenAccelHooks.CLS_LEVEL_CHUNK_SECTION.equals(internal)) {
                        check(hasInterface(verifier.parse(patched), Mc264WorldgenAccelHooks.SECTION_BRIDGE_INTERNAL),
                            "section bridge");
                    }
                    if (Mc264WorldgenAccelHooks.CLS_HEIGHTMAP.equals(internal)) {
                        check(!Mc264Hooks.isTargetClass(internal, dedicatedServer), "disjoint heightmap target");
                        check(hasInterface(verifier.parse(patched), Mc264WorldgenAccelHooks.HEIGHTMAP_BRIDGE_INTERNAL),
                            "Heightmap implements HeightmapBridge");
                    }

                    if (internal.contains("Climate$")) {
                        check(!Mc264Hooks.isTargetClass(internal, dedicatedServer), "disjoint climate target " + internal);
                        String bridge = switch (internal) {
                            case Mc264WorldgenAccelHooks.CLS_CLIMATE_RTREE -> "RTreeBridge";
                            case Mc264WorldgenAccelHooks.CLS_CLIMATE_RTREE_NODE -> "RTreeNodeBridge";
                            case Mc264WorldgenAccelHooks.CLS_CLIMATE_RTREE_SUBTREE -> "RTreeSubTreeBridge";
                            case Mc264WorldgenAccelHooks.CLS_CLIMATE_RTREE_LEAF -> "RTreeLeafBridge";
                            default -> null;
                        };
                        if (bridge != null) {
                            check(hasInterface(verifier.parse(patched),
                                "com/marrow/hostcore/Mc264WorldgenAccelHooks$" + bridge), internal + " bridge");
                        }
                    }

                    // Verify composed transform (Mc264Hooks + Mc264WorldgenAccelHooks).
                    byte[] viaTx = tx.transform(null, internal, null, null, raw);
                    check(viaTx != null && viaTx.length > 0,
                        "Mc264ClassTransformer patched wg " + internal + " (server=" + dedicatedServer + ")");
                    List<VerifyError> txErrs = verifier.verify(viaTx);
                    check(txErrs.isEmpty(),
                        "wg composed bytecode verification passed for " + internal + ": " + txErrs);
                    if (Mc264WorldgenAccelHooks.CLS_PALETTED_CONTAINER.equals(internal)) {
                        ClassModel cpm = verifier.parse(viaTx);
                        check(callsRuntime(cpm, "<init>", "uniformData"), "uniform constructor hook");
                        check(callsRuntime(cpm, "read", "readUniform"), "uniform read hook");
                        check(hasInterface(cpm, Mc264WorldgenAccelHooks.PACK_BRIDGE_INTERNAL),
                            "composed PalettedContainer implements PackBridge");
                        check(hasInterface(cpm, "com/marrow/bridge/MarrowPalettedContainerAccess"),
                            "composed PalettedContainer keeps MarrowPalettedContainerAccess");
                    }
                    if (Mc264WorldgenAccelHooks.CLS_CHUNK_ACCESS.equals(internal)) {
                        ClassModel chunk = verifier.parse(viaTx);
                        check(callsRuntime(chunk, "<init>", "allocateSections"), "section allocation hook");
                        check(callsRuntime(chunk, "collectBiomesInPalette", "collectImposterBiome"), "biome scan hook");
                        check(chunk.fields().stream().anyMatch(f -> f.fieldName().equalsString("sections")
                            && f.flags().has(AccessFlag.FINAL) == !cold
                            && f.flags().has(AccessFlag.VOLATILE) == cold), "sections is final unless spilling");
                    }
                    if (!dedicatedServer) {
                        verified++;
                    }
                }
                check(!tx.hasPatchSetFailure(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_WORLDGEN_ACCEL),
                    "transformer has zero worldgen accel failures (server=" + dedicatedServer + ")");
                check(!tx.hasPatchSetFailure(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_CORE),
                    "transformer has zero core failures on shared wg targets (server=" + dedicatedServer + ")");
            }
        } finally {
            for (JarFile jf : jars) {
                jf.close();
            }
        }
        return verified;
    }

    public static void main(String[] args) throws Exception {
        testTargetsAndDisjointOwnership();
        testExportedSignaturesAndServerSafety();
        String key = "marrow.accel.worldgen.cold_spill";
        var saved = System.getProperties();
        System.setProperties((java.util.Properties) saved.clone());
        System.clearProperty(key);
        int verified;
        try {
            check(Mc264WorldgenAccelHooks.targetClasses(false).size() == 9, "cold hooks default off");
            verified = testRealMc264Jar(false);
            System.setProperty(key, "true");
            for (String disabled : List.of("all", "worldgen", "other, WORLDGEN_COLD_SPILL")) {
                System.setProperty("marrow.accel.disable", disabled);
                check(Mc264WorldgenAccelHooks.targetClasses(false).size() == 9, "disabled " + disabled);
            }
            System.clearProperty("marrow.accel.disable");
            System.setProperty("marrow.accel.worldgen", "false");
            check(Mc264WorldgenAccelHooks.targetClasses(true).size() == 9, "worldgen explicitly off");
            System.clearProperty("marrow.accel.worldgen");
            check(!Mc264WorldgenAccelHooks.isTargetClass(Mc264ColdClientHooks.storageClass(), true),
                "dedicated server excludes cache removal");
            verified += testRealMc264Jar(true);
        } finally {
            System.setProperties(saved);
        }
        System.out.println("[Mc264StorageAccelHooksTest] PASS (" + checks
            + " checks, verified264=" + verified + ")");
    }
}
