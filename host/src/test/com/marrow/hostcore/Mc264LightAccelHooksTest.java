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
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Verifies {@link Mc264LightAccelHooks} against real Minecraft {@code 26.4.1} bytecode
 * (both client and dedicated server sides), checks idempotency, volatile state-field flags,
 * exported helper signatures, zero client-only and zero reflection/MethodHandle references,
 * and {@code LightAccelState} default-off behavior.
 */
public final class Mc264LightAccelHooksTest {
    private static int checks;

    private Mc264LightAccelHooksTest() {}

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
        Path cached = Path.of("host", "build", "mc-cache", "26.4.1", "client.jar");
        return Files.isRegularFile(cached) ? cached : null;
    }

    private static List<JarFile> openClasspathJars(Path primaryJar) throws IOException {
        List<JarFile> jars = new ArrayList<>();
        jars.add(new JarFile(primaryJar.toFile()));
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null && !cp.isBlank()) {
            for (String part : cp.split(Pattern.quote(File.pathSeparator))) {
                if (part.isBlank()) continue;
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
        return ClassFileHooker.offlineResolver(fromJars.orElse(ClassHierarchyResolver.defaultResolver()));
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

    private static boolean hasVolatileField(ClassModel model, String fieldName) {
        for (FieldModel fm : model.fields()) {
            if (fieldName.equals(fm.fieldName().stringValue())) {
                return fm.flags().has(AccessFlag.VOLATILE);
            }
        }
        return false;
    }

    private static boolean sourceInvokes(ClassModel model, String owner, String name) {
        return model.methods().stream().filter(m -> m.methodName().equalsString("propagateLightSources"))
            .flatMap(m -> m.code().orElseThrow().elementStream())
            .anyMatch(e -> e instanceof java.lang.classfile.instruction.InvokeInstruction i
                && i.owner().asInternalName().equals(owner) && i.name().equalsString(name));
    }

    private static void testTargetOwnership() {
        Set<String> clientTargets = Mc264LightAccelHooks.targetClasses(false);
        Set<String> serverTargets = Mc264LightAccelHooks.targetClasses(true);
        check(clientTargets.equals(serverTargets), "client and dedicated server share the same light targets");
        check(clientTargets.size() == 10, "exactly 10 light accel targets");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_DATA_LAYER_STORAGE_MAP), "targets DataLayerStorageMap");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_BLOCK_STORAGE_MAP), "targets BlockDataLayerStorageMap");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_BLOCK_LIGHT_ENGINE), "targets BlockLightEngine");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_SKY_LIGHT_ENGINE), "targets SkyLightEngine");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_SKY_STORAGE_MAP), "targets SkyDataLayerStorageMap");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_SKY_SECTION_STORAGE), "targets SkyLightSectionStorage");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_LAYER_SECTION_STORAGE), "targets LayerLightSectionStorage");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_LIGHT_ENGINE), "targets LightEngine");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_CHUNK_SKY_LIGHT_SOURCES),
            "targets ChunkSkyLightSources");
        check(clientTargets.contains(Mc264LightAccelHooks.CLS_THREADED_LIGHT_ENGINE),
            "targets ThreadedLevelLightEngine");

        for (String cls : clientTargets) {
            check(Mc264LightAccelHooks.isTargetClass(cls, false), "isTargetClass client: " + cls);
            check(Mc264LightAccelHooks.isTargetClass(cls, true), "isTargetClass server: " + cls);
            check(Mc264LightAccelHooks.patchClass(cls, null, false, null) == null, "null bytes -> null: " + cls);
            check(Mc264Hooks.isTargetClass(cls, false) == cls.equals(Mc264LightAccelHooks.CLS_BLOCK_LIGHT_ENGINE), "expected overlap with Mc264Hooks (client): " + cls);
            check(Mc264Hooks.isTargetClass(cls, true) == cls.equals(Mc264LightAccelHooks.CLS_BLOCK_LIGHT_ENGINE), "expected overlap with Mc264Hooks (server): " + cls);
            check(!Mc264RenderAccelHooks.isTargetClass(cls, false), "disjoint from Mc264RenderAccelHooks: " + cls);
            check(!Mc264TerrainHooks.isTargetClass(cls, false), "disjoint from Mc264TerrainHooks: " + cls);
            check(!Mc264SceneHooks.isTargetClass(cls, false), "disjoint from Mc264SceneHooks: " + cls);
        }

        check(!Mc264LightAccelHooks.isTargetClass(null, false), "null name -> false");
        check(!Mc264LightAccelHooks.isTargetClass("java/lang/String", false), "non-target -> false");
        check(Mc264LightAccelHooks.patchClass("java/lang/String", new byte[4], false, null) == null,
            "non-target patchClass -> null");
    }

    private static void testExportedSignaturesAndServerSafety() throws Exception {
        Path base = Path.of("host", "build", "core-classes-agent");
        Path stateCls = base.resolve("com/marrow/mc264/LightAccelState.class");
        Path rtCls = base.resolve("com/marrow/mc264/LightAccelRuntime.class");
        if (!Files.isRegularFile(stateCls) || !Files.isRegularFile(rtCls)) {
            return;
        }
        Set<String> rtExports = publicStaticMethods(rtCls);
        for (String target : Mc264LightAccelHooks.targetClasses(false)) {
            for (ClassFileHooker.Hook h : Mc264LightAccelHooks.hooksFor(target, false)) {
                check(Mc264LightAccelHooks.RUNTIME.equals(h.targetOwner()),
                    "hook owner is LightAccelRuntime: " + h.targetOwner());
                String sig = h.targetName() + h.targetDesc();
                check(rtExports.contains(sig), "LightAccelRuntime exports public static " + sig);
            }
        }
        for (String sig : List.of(
            "propagateBlockLightSources(Lnet/minecraft/world/level/lighting/BlockLightEngine;Lnet/minecraft/world/level/ChunkPos;)Z",
            "propagateSkyLightSources(Lnet/minecraft/world/level/lighting/SkyLightEngine;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/lighting/ChunkSkyLightSources;)Z",
            "fillSkyLightSources(ILnet/minecraft/util/BitStorage;Lnet/minecraft/world/level/chunk/ChunkAccess;)Z",
            "findLowestSourceBelow(ILnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)I",
            "onDataLayerMapInit(Lnet/minecraft/world/level/lighting/DataLayerStorageMap;Lit/unimi/dsi/fastutil/longs/Long2ObjectOpenHashMap;)V",
            "markSkyTopSectionsDirty(Lnet/minecraft/world/level/lighting/SkyLightSectionStorage;)V",
            "cowMapGet(Lit/unimi/dsi/fastutil/longs/Long2ObjectOpenHashMap;JLjava/lang/Object;)Ljava/lang/Object;",
            "cowHasLayer(Ljava/lang/Object;J)Z",
            "cowSetLayer(Ljava/lang/Object;JLnet/minecraft/world/level/chunk/DataLayer;)V",
            "cowRemoveLayer(Ljava/lang/Object;J)Lnet/minecraft/world/level/chunk/DataLayer;",
            "cowCopyDataLayer(Ljava/lang/Object;J)Lnet/minecraft/world/level/chunk/DataLayer;",
            "cowCopyBlockMap(Lnet/minecraft/world/level/lighting/DataLayerStorageMap;Ljava/lang/Object;)Ljava/lang/Object;",
            "cowCopySkyMap(Lnet/minecraft/world/level/lighting/DataLayerStorageMap;Ljava/lang/Object;)Ljava/lang/Object;",
            "runLightUpdates(Lnet/minecraft/world/level/lighting/LightEngine;)I"
        )) {
            check(rtExports.contains(sig), "LightAccelRuntime exports " + sig);
        }

        // Zero client-only, reflection, or VarHandle/MethodHandle references in all production classes.
        List<Path> prodClasses = new ArrayList<>();
        prodClasses.add(stateCls);
        prodClasses.add(rtCls);
        try (Stream<Path> walk = Files.list(base.resolve("com/marrow/mc264"))) {
            walk.filter(p -> {
                String fn = p.getFileName().toString();
                return fn.startsWith("LightAccelRuntime$") && fn.endsWith(".class");
            }).forEach(prodClasses::add);
        }
        check(prodClasses.size() >= 7, "discovered nested LightAccelRuntime production classes: " + prodClasses.size());
        for (Path clsPath : prodClasses) {
            String ascii = new String(Files.readAllBytes(clsPath), StandardCharsets.ISO_8859_1);
            for (String forbidden : List.of(
                "net/minecraft/client/",
                "com/mojang/blaze3d/",
                "com/mojang/renderpearl/",
                "org/lwjgl/",
                "java/lang/reflect/",
                "java/lang/invoke/VarHandle",
                "privateLookupIn",
                "findVirtual",
                "findGetter",
                "findSetter",
                "findVarHandle",
                "sun/misc/Unsafe"
            )) {
                check(!ascii.contains(forbidden), clsPath.getFileName() + " must not reference " + forbidden);
            }
        }

        Class<?> las = Class.forName("com.marrow.mc264.LightAccelState");
        Field lightAccel = las.getField("lightAccel");
        Field force = las.getField("FORCE");
        if (!force.getBoolean(null)) {
            check(!lightAccel.getBoolean(null), "lightAccel defaults to false on bare Marrow");
        }
        Method summary = las.getMethod("statsSummary");
        String s = (String) summary.invoke(null);
        check(s != null && s.contains("lightAccel=") && s.contains("cow(") && s.contains("bfs("), "statsSummary formats state");
    }

    private static int testRealMc264Jar() throws Exception {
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
                for (String internal : Mc264LightAccelHooks.targetClasses(dedicatedServer)) {
                    JarEntry entry = primary.getJarEntry(internal + ".class");
                    check(entry != null, "26.4.1 jar contains " + internal);
                    byte[] raw;
                    try (InputStream in = primary.getInputStream(entry)) {
                        raw = in.readAllBytes();
                    }
                    byte[] patched = Mc264LightAccelHooks.patchClass(internal, raw, dedicatedServer, resolver);
                    check(patched != null && patched.length > 0, "patched " + internal);
                    check(Mc264LightAccelHooks.patchClass(internal, patched, dedicatedServer, resolver) == null,
                        "idempotent patchClass for " + internal);

                    List<VerifyError> errs = verifier.verify(patched);
                    check(errs.isEmpty(), "bytecode verification passed for " + internal + ": " + errs);

                    ClassModel pm = verifier.parse(patched);
                    switch (internal) {
                        case Mc264LightAccelHooks.CLS_BLOCK_LIGHT_ENGINE -> {
                            check(sourceInvokes(pm, Mc264LightAccelHooks.RUNTIME, "propagateBlockLightSources"),
                                "block source hook installed");
                            byte[] base = Mc264Hooks.patchClass(internal, raw, dedicatedServer, resolver);
                            byte[] both = Mc264LightAccelHooks.patchClass(internal, base, dedicatedServer, resolver);
                            check(verifier.verify(both).isEmpty(), "composed block light bytecode verifies");
                            ClassModel composed = verifier.parse(both);
                            check(sourceInvokes(composed, Mc264Hooks.BLOCK_EXTRAS, "findBlockLightSources"),
                                "preserves block extras redirect");
                            check(sourceInvokes(composed, Mc264LightAccelHooks.RUNTIME, "propagateBlockLightSources"),
                                "composed block source hook installed");
                        }
                        case Mc264LightAccelHooks.CLS_CHUNK_SKY_LIGHT_SOURCES ->
                            check(pm.methods().stream().filter(m -> m.methodName().equalsString("fillFrom"))
                                .flatMap(m -> m.code().orElseThrow().elementStream())
                                .anyMatch(e -> e instanceof java.lang.classfile.instruction.InvokeInstruction i
                                    && i.owner().asInternalName().equals(Mc264LightAccelHooks.RUNTIME)
                                    && i.name().equalsString("fillSkyLightSources")), "fillFrom invokes sky fill hook");
                        case Mc264LightAccelHooks.CLS_THREADED_LIGHT_ENGINE -> {
                            check(hasInterface(pm, Mc264LightAccelHooks.STATE_HOLDER_INTERNAL), "TLLE implements LightStateHolder");
                            check(hasVolatileField(pm, "marrow$lightState"), "marrow$lightState is volatile");
                        }
                        case Mc264LightAccelHooks.CLS_DATA_LAYER_STORAGE_MAP -> {
                            check(hasInterface(pm, Mc264LightAccelHooks.COW_HOLDER_INTERNAL), "DLSM implements CowStateHolder");
                            check(hasVolatileField(pm, "marrow$cowState"), "marrow$cowState is volatile");
                        }
                        case Mc264LightAccelHooks.CLS_BLOCK_STORAGE_MAP ->
                            check(hasInterface(pm, Mc264LightAccelHooks.BLOCK_MAP_BRIDGE_INTERNAL), "BlockMap implements bridge");
                        case Mc264LightAccelHooks.CLS_SKY_STORAGE_MAP ->
                            check(hasInterface(pm, Mc264LightAccelHooks.SKY_MAP_BRIDGE_INTERNAL), "SkyMap implements bridge");
                        case Mc264LightAccelHooks.CLS_SKY_SECTION_STORAGE -> {
                            // #3044: markSkyTopSectionsDirty runs only after actual topSections mutations
                            // (defaultReturnValue/put in onNodeAdded, put/remove in onNodeRemoved), never at entry.
                            for (String mn : List.of("onNodeAdded", "onNodeRemoved")) {
                                List<java.lang.classfile.instruction.InvokeInstruction> invs = pm.methods().stream()
                                    .filter(m -> m.methodName().equalsString(mn) && m.methodType().equalsString("(J)V"))
                                    .flatMap(m -> m.code().orElseThrow().elementStream())
                                    .filter(e -> e instanceof java.lang.classfile.instruction.InvokeInstruction)
                                    .map(e -> (java.lang.classfile.instruction.InvokeInstruction) e)
                                    .toList();
                                check(!invs.isEmpty() && !invs.get(0).name().equalsString("markSkyTopSectionsDirty"),
                                    mn + " does not mark topSections dirty unconditionally at entry");
                                int dirtyCalls = 0;
                                for (int ii = 0; ii < invs.size(); ii++) {
                                    var inv = invs.get(ii);
                                    if (inv.owner().asInternalName().equals(Mc264LightAccelHooks.RUNTIME)
                                        && inv.name().equalsString("markSkyTopSectionsDirty")) {
                                        dirtyCalls++;
                                        var prev = invs.get(ii - 1);
                                        String pn = prev.name().stringValue();
                                        check(prev.owner().asInternalName().equals("it/unimi/dsi/fastutil/longs/Long2IntOpenHashMap")
                                            && ("put".equals(pn) || "remove".equals(pn) || "defaultReturnValue".equals(pn)),
                                            mn + " dirty hook immediately follows topSections mutation, got " + pn);
                                    }
                                }
                                check(dirtyCalls == 2, mn + " hooks both topSections mutation sites (got " + dirtyCalls + ")");
                            }
                        }
                        case Mc264LightAccelHooks.CLS_LAYER_SECTION_STORAGE ->
                            check(hasInterface(pm, Mc264LightAccelHooks.STORAGE_BRIDGE_INTERNAL), "LLSS implements bridge");
                        case Mc264LightAccelHooks.CLS_LIGHT_ENGINE -> {
                            check(hasInterface(pm, Mc264LightAccelHooks.ENGINE_BRIDGE_INTERNAL), "LightEngine implements bridge");
                            check(hasVolatileField(pm, "marrow$engineScratch"), "marrow$engineScratch is volatile");
                        }
                        default -> {}
                    }
                    if (!dedicatedServer) {
                        verified++;
                    }
                }
            }

            HostDiagRing diag = new HostDiagRing();
            HostCoreAgent.Mc264ClassTransformer tx =
                new HostCoreAgent.Mc264ClassTransformer(true, false, true, true, diag);
            check(!tx.hasPatchSetFailure(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_LIGHT_ACCEL),
                "dedicated server transformer has zero initial light accel failures");
        } finally {
            for (JarFile jf : jars) {
                jf.close();
            }
        }
        return verified;
    }

    public static void main(String[] args) throws Exception {
        testTargetOwnership();
        testExportedSignaturesAndServerSafety();
        int realVerified = testRealMc264Jar();
        System.out.println("[Mc264LightAccelHooksTest] PASS (" + checks
            + " checks, real264ClassesVerified=" + realVerified + ")");
    }
}
