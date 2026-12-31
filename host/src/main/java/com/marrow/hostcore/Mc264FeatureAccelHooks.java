package com.marrow.hostcore;

import static java.lang.classfile.ClassFile.ACC_PRIVATE;
import static java.lang.classfile.ClassFile.ACC_PUBLIC;
import static java.lang.classfile.ClassFile.ACC_SYNTHETIC;
import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_int;

import static java.lang.classfile.ClassFile.ACC_SYNCHRONIZED;
import static java.lang.classfile.ClassFile.ACC_VOLATILE;
import java.lang.classfile.AccessFlags;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassFile.ClassHierarchyResolverOption;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Interfaces;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Optional, default-off offline bytecode transforms for Minecraft {@code 26.4.1}
 * {@code ChunkStatus.FEATURES} placement ({@code -Dmarrow.accel.features=true}).
 *
 * <p>All Minecraft types are referenced strictly symbolically (zero compile-time Minecraft or
 * reflection dependencies). Composes cleanly with {@link Mc264Hooks},
 * {@link Mc264WorldgenAccelHooks}, {@link Mc264StorageAccelHooks}, and {@link Mc264LightAccelHooks}.
 */
public final class Mc264FeatureAccelHooks {
    private Mc264FeatureAccelHooks() {}

    /** Zero-reflection bridge injected onto {@code WorldGenRegion} for its region-owned read cache. */
    public interface RegionCacheBridge {
        Object marrow$getRegionCache();

        void marrow$setRegionCache(Object value);

        int marrow$writeRadius();
    }

    /** Zero-reflection bridge injected onto {@code PalettedContainer} to read its {@code data} field. */
    public interface FeaturePaletteBridge {
        Object marrow$featureData();
    }

    /** Zero-reflection bridge injected onto {@code PalettedContainer$Data} to read storage and palette. */
    public interface FeaturePaletteDataBridge {
        Object marrow$featureStorage();

        Object marrow$featurePalette();
    }

    private static final String LEVEL = "net/minecraft/world/level/";
    private static final String CHUNK = LEVEL + "chunk/";
    private static final String SERVER = "net/minecraft/server/level/";
    private static final String GEN = LEVEL + "levelgen/";

    public static final String CLS_WORLD_GEN_REGION = SERVER + "WorldGenRegion";
    public static final String CLS_LEVEL_READER = LEVEL + "LevelReader";
    public static final String CLS_ORE_FEATURE = GEN + "feature/OreFeature";
    public static final String CLS_PALETTED_CONTAINER = CHUNK + "PalettedContainer";
    public static final String CLS_PALETTED_CONTAINER_DATA = CHUNK + "PalettedContainer$Data";
    public static final String CLS_CHUNK_GENERATOR = CHUNK + "ChunkGenerator";
    public static final String CLS_FEATURE_PLACER = GEN + "placement/FeaturePlacer";

    private static final String BRIDGE_PREFIX = "com/marrow/hostcore/Mc264FeatureAccelHooks$";
    private static final ClassDesc CD_RUNTIME = cd("com/marrow/mc264/FeatureAccelRuntime");
    private static final ClassDesc CD_ORE = cd("com/marrow/mc264/FeatureAccelRuntime$Ore");
    private static final ClassDesc CD_STATE = cd("com/marrow/mc264/FeatureAccelState");
    private static final ClassDesc CD_ANCHOR_CTX = cd(GEN + "VerticalAnchor$Context");
    private static final ClassDesc CD_PLACEMENT_CTX = cd(GEN + "placement/PlacementContext");
    private static final ClassDesc CD_WORLD_GEN_LEVEL = cd(LEVEL + "WorldGenLevel");
    private static final ClassDesc CD_CHUNK_GENERATOR = cd(CLS_CHUNK_GENERATOR);

    private static final String TASKS = CHUNK + "status/ChunkStatusTasks";
    private static final String PIECE = GEN + "structure/StructurePiece";
    private static final String START = GEN + "structure/StructureStart";
    private static final String PROVIDER = GEN + "feature/stateproviders/RandomizedIntStateProvider";
    private static final String BOX = "L" + GEN + "structure/BoundingBox;";
    private static final String WORLD = "(L" + LEVEL + "WorldGenLevel;";
    private static final String RANDOM = "Lnet/minecraft/util/RandomSource;";
    private static final Map<String, String> DESCRIPTORS = Map.of(
            TASKS, "(L" + CHUNK + "status/WorldGenContext;L" + CHUNK
                    + "status/ChunkStep;Lnet/minecraft/util/StaticCache2D;L" + CHUNK
                    + "ChunkAccess;)Ljava/util/concurrent/CompletableFuture;",
            PIECE, WORLD + BOX + "IIIIIIZ" + RANDOM + "L" + PIECE + "$BlockSelector;)V",
            START, WORLD + "L" + LEVEL + "StructureManager;L" + CHUNK + "ChunkGenerator;"
                    + RANDOM + BOX + "L" + LEVEL + "ChunkPos;)V",
            PROVIDER, "(L" + LEVEL + "LevelAccessor;" + RANDOM
                    + "Lnet/minecraft/core/BlockPos;)L" + LEVEL + "block/state/BlockState;");

    private static final Map<String, Set<String>> PARALLEL_METHODS = Map.of(
        TASKS, Set.of("generateFeatures"), PIECE, Set.of("generateBox"),
        START, Set.of("placeInChunk"), PROVIDER, Set.of("getState")
    );

    private static final Map<String, Set<String>> TARGET_METHODS = Map.of(
        CLS_WORLD_GEN_REGION, Set.of("getBlockState", "getFluidState"),
        CLS_LEVEL_READER, Set.of("getBiome"),
        CLS_ORE_FEATURE, Set.of("doPlace"),
        CLS_PALETTED_CONTAINER, Set.of(),
        CLS_PALETTED_CONTAINER_DATA, Set.of(),
        CLS_CHUNK_GENERATOR, Set.of("applyBiomeDecoration"),
        CLS_FEATURE_PLACER, Set.of("<init>", "place")
    );

    /** Returns {@code true} when parallel {@code ChunkStatus.FEATURES} patching is requested at premain. */
    static boolean parallelRequested() {
        if (!PerfAccelConfig.resolveFeaturesParallel()) {
            return false;
        }
        String rawDisable = System.getProperty("marrow.accel.disable", "");
        if (rawDisable != null && !rawDisable.isBlank()) {
            for (String part : rawDisable.split(",")) {
                String tok = part.trim().toLowerCase(java.util.Locale.ROOT);
                if ("all".equals(tok) || "features".equals(tok) || "feature_parallel".equals(tok)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Returns the internal class names patched by this optional accelerator (identical on client and server). */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return targets(parallelRequested());
    }

    static Set<String> targets(boolean includeParallel) {
        if (!includeParallel) return TARGET_METHODS.keySet();
        var names = new java.util.HashSet<>(TARGET_METHODS.keySet());
        names.addAll(PARALLEL_METHODS.keySet());
        return Set.copyOf(names);
    }

    private static ClassDesc cd(String internalName) {
        return ClassDesc.ofInternalName(internalName);
    }

    private static MethodTypeDesc mtd(String descriptor) {
        return MethodTypeDesc.ofDescriptor(descriptor);
    }

    private static void addObjectGetter(
        ClassBuilder b, ClassDesc owner, String field, ClassDesc fieldType, String methodName
    ) {
        b.withMethodBody(
            methodName,
            MethodTypeDesc.of(CD_Object),
            ACC_PUBLIC | ACC_SYNTHETIC,
            cb -> cb.aload(0).getfield(owner, field, fieldType).areturn()
        );
    }

    /**
     * Patches one target class, returning {@code null} when {@code internalName} is not targeted or
     * has already been patched by this patch set (idempotent).
     */
    public static byte[] patchClass(
        String internalName, byte[] bytes, boolean dedicatedServer, ClassHierarchyResolver resolver
    ) {
        return patchClass(internalName, bytes, dedicatedServer, parallelRequested(), resolver);
    }

    static byte[] patchClass(String internalName, byte[] bytes, boolean dedicatedServer,
                             boolean includeParallel, ClassHierarchyResolver resolver) {
        if (internalName == null || bytes == null) {
            return null;
        }
        Set<String> methods = TARGET_METHODS.getOrDefault(internalName, includeParallel ? PARALLEL_METHODS.get(internalName) : null);
        if (methods == null) {
            return null;
        }
        ClassHierarchyResolver eff = resolver != null ? resolver : ClassFileHooker.offlineResolver(null);
        ClassFile cf = ClassFile.of(ClassHierarchyResolverOption.of(eff));
        ClassModel model = cf.parse(bytes);
        ClassDesc owner = cd(internalName);

        String descriptor = DESCRIPTORS.get(internalName);
        if (descriptor != null) {
            MethodModel method = model.methods().stream()
                .filter(m -> methods.contains(m.methodName().stringValue()) && m.methodType().equalsString(descriptor))
                .findFirst().orElseThrow();
            if (internalName.equals(START)) {
                FieldModel cachedBox = model.fields().stream()
                    .filter(f -> f.fieldName().equalsString("cachedBoundingBox") && f.fieldType().equalsString(BOX))
                    .findFirst().orElseThrow();
                if ((method.flags().flagsMask() & ACC_SYNCHRONIZED) != 0
                    && (cachedBox.flags().flagsMask() & ACC_VOLATILE) != 0) {
                    return null;
                }
                ClassTransform syncPlace = ClassTransform.transformingMethods(m -> m == method, (b, e) -> {
                    if (e instanceof AccessFlags flags) b.withFlags(flags.flagsMask() | ACC_SYNCHRONIZED);
                    else b.with(e);
                });
                ClassTransform volatileBox = (cb, ce) -> {
                    if (ce instanceof FieldModel f && f == cachedBox) {
                        cb.transformField(f, (fb, fe) -> {
                            if (fe instanceof AccessFlags flags) fb.withFlags(flags.flagsMask() | ACC_VOLATILE);
                            else fb.with(fe);
                        });
                    } else {
                        cb.with(ce);
                    }
                };
                return cf.transformClass(model, syncPlace.andThen(volatileBox));
            }
            if (internalName.equals(PROVIDER)) {
                if ((method.flags().flagsMask() & ACC_SYNCHRONIZED) != 0) return null;
                return cf.transformClass(model, ClassTransform.transformingMethods(m -> m == method, (b, e) -> {
                    if (e instanceof AccessFlags flags) b.withFlags(flags.flagsMask() | ACC_SYNCHRONIZED);
                    else b.with(e);
                }));
            }
            if (internalName.equals(PIECE)) {
                for (var e : method.code().orElseThrow()) {
                    if (e instanceof Instruction i && i.opcode() == Opcode.MONITORENTER) return null;
                }
            }
        }

        String bridge = switch (internalName) {
            case CLS_WORLD_GEN_REGION -> BRIDGE_PREFIX + "RegionCacheBridge";
            case CLS_PALETTED_CONTAINER -> BRIDGE_PREFIX + "FeaturePaletteBridge";
            case CLS_PALETTED_CONTAINER_DATA -> BRIDGE_PREFIX + "FeaturePaletteDataBridge";
            default -> null;
        };
        if (isAlreadyPatched(model, bridge)) {
            return null;
        }

        int[] hits = { 0 };
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder b, ClassElement e) {
                if (e instanceof Interfaces && bridge != null) {
                    List<ClassDesc> ifaces = new ArrayList<>();
                    model.interfaces().forEach(i -> ifaces.add(i.asSymbol()));
                    ifaces.add(cd(bridge));
                    b.withInterfaceSymbols(ifaces);
                    return;
                }
                if (e instanceof MethodModel m && methods.contains(m.methodName().stringValue())
                    && (descriptor == null || m.methodType().equalsString(descriptor))) {
                    b.transformMethod(m, MethodTransform.transformingCode(new FeatureCode(owner, m, hits)));
                    return;
                }
                b.with(e);
            }

            @Override
            public void atEnd(ClassBuilder b) {
                addBridgeMembers(b, internalName, owner);
            }
        });

        int expected = switch (internalName) {
            case CLS_PALETTED_CONTAINER, CLS_PALETTED_CONTAINER_DATA -> 0;
            case CLS_WORLD_GEN_REGION, CLS_CHUNK_GENERATOR, CLS_FEATURE_PLACER -> 2;
            default -> 1;
        };
        if (hits[0] != expected) {
            throw new IllegalStateException(
                "Unexpected feature-accel anchors in " + internalName + ": expected " + expected + ", got " + hits[0]);
        }
        return out;
    }

    private static boolean isAlreadyPatched(ClassModel model, String bridge) {
        if (bridge != null && model.interfaces().stream().anyMatch(i -> i.asInternalName().equals(bridge))) {
            return true;
        }
        if (model.fields().stream().anyMatch(f -> f.fieldName().equalsString("marrow$anchor"))) {
            return true;
        }
        for (MethodModel m : model.methods()) {
            if (m.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : m.code().get()) {
                if (ce instanceof InvokeInstruction inv) {
                    ClassDesc sym = inv.owner().asSymbol();
                    if (sym.equals(CD_RUNTIME) || sym.equals(CD_ORE)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void addBridgeMembers(ClassBuilder b, String internalName, ClassDesc owner) {
        switch (internalName) {
            case CLS_PALETTED_CONTAINER ->
                addObjectGetter(b, owner, "data", cd(CLS_PALETTED_CONTAINER_DATA), "marrow$featureData");
            case CLS_PALETTED_CONTAINER_DATA -> {
                addObjectGetter(b, owner, "palette", cd(CHUNK + "Palette"), "marrow$featurePalette");
                addObjectGetter(b, owner, "storage", cd("net/minecraft/util/BitStorage"), "marrow$featureStorage");
            }
            case CLS_WORLD_GEN_REGION -> {
                b.withField("marrow$regionCache", CD_Object, ACC_PRIVATE | ACC_SYNTHETIC);
                addObjectGetter(b, owner, "marrow$regionCache", CD_Object, "marrow$getRegionCache");
                b.withMethodBody(
                    "marrow$setRegionCache",
                    mtd("(Ljava/lang/Object;)V"),
                    ACC_PUBLIC | ACC_SYNTHETIC,
                    cb -> cb.aload(0).aload(1).putfield(owner, "marrow$regionCache", CD_Object).return_()
                );
                b.withMethodBody(
                    "marrow$writeRadius",
                    mtd("()I"),
                    ACC_PUBLIC | ACC_SYNTHETIC,
                    cb -> cb.aload(0).getfield(owner, "writeRadius", CD_int).ireturn()
                );
            }
            case CLS_FEATURE_PLACER ->
                b.withField("marrow$anchor", CD_ANCHOR_CTX, ACC_PRIVATE | ACC_SYNTHETIC);
            default -> {
                // No synthetic members needed.
            }
        }
    }

    private static final class FeatureCode implements CodeTransform {
        private final ClassDesc owner;
        private final MethodModel method;
        private final String name;
        private final int[] hits;
        private String pendingTerminal;
        private Label pendingDone;
        private Label selectorStart;

        FeatureCode(ClassDesc owner, MethodModel method, int[] hits) {
            this.owner = owner;
            this.method = method;
            this.name = method.methodName().stringValue();
            this.hits = hits;
        }

        @Override
        public void atStart(CodeBuilder cb) {
            if (name.equals("generateFeatures")) {
                hits[0]++;
                Label fallback = cb.newLabel();
                cb.aload(0).aload(1).aload(2).aload(3)
                    .invokestatic(CD_RUNTIME, "tryGenerateFeaturesParallel", method.methodTypeSymbol())
                    .dup().ifnull(fallback).areturn().labelBinding(fallback).pop();
            }
            if (name.equals("generateBox")) {
                selectorStart = cb.newLabel();
                cb.aload(11).ifnull(selectorStart).aload(11).monitorenter().labelBinding(selectorStart);
            }
            if (name.equals("doPlace")) {
                hits[0]++;
                Label vanilla = cb.newLabel();
                cb.invokestatic(CD_STATE, "isOreFastEnabled", mtd("()Z"))
                    .ifeq(vanilla)
                    .aload(0)
                    .aload(1)
                    .invokestatic(CD_ORE, "eligible", mtd("(Ljava/lang/Object;Ljava/lang/Object;)Z"))
                    .ifeq(vanilla)
                    .aload(0).aload(1).aload(2)
                    .dload(3).dload(5).dload(7).dload(9).dload(11).dload(13)
                    .iload(15).iload(16).iload(17)
                    .invokestatic(CD_ORE, "vein", method.methodTypeSymbol().insertParameterTypes(0, owner))
                    .ireturn()
                    .labelBinding(vanilla);
                return;
            }
            if (name.equals("getBlockState") || name.equals("getFluidState") || name.equals("getBiome")) {
                hits[0]++;
                Label vanilla = cb.newLabel();
                Label miss = cb.newLabel();
                cb.invokestatic(CD_STATE, "isRegionCacheEnabled", mtd("()Z"))
                    .ifeq(vanilla)
                    .aload(0);
                if (name.equals("getBiome")) {
                    cb.iload(1).iload(2).iload(3);
                } else {
                    cb.aload(1);
                }
                cb.invokestatic(CD_RUNTIME, name, method.methodTypeSymbol().insertParameterTypes(0, CD_Object))
                    .dup()
                    .ifnull(miss)
                    .areturn()
                    .labelBinding(miss)
                    .pop()
                    .labelBinding(vanilla);
            }
        }

        @Override
        public void accept(CodeBuilder cb, CodeElement e) {
            if (selectorStart != null && e instanceof ReturnInstruction) {
                hits[0]++;
                Label end = cb.newLabel();
                Label handler = cb.newLabel();
                Label done = cb.newLabel();
                Label rethrow = cb.newLabel();
                cb.labelBinding(end).aload(11).ifnull(done).aload(11).monitorexit().labelBinding(done).return_()
                    .labelBinding(handler).aload(11).ifnull(rethrow).aload(11).monitorexit().labelBinding(rethrow).athrow()
                    .exceptionCatchAll(selectorStart, end, handler);
                return;
            }
            if (name.equals("<init>") && e instanceof ReturnInstruction) {
                hits[0]++;
                Label skip = cb.newLabel();
                cb.invokestatic(CD_STATE, "isDecoCacheEnabled", mtd("()Z"))
                    .ifeq(skip)
                    .aload(0).getfield(owner, "generator", CD_CHUNK_GENERATOR)
                    .ifnull(skip)
                    .aload(0).getfield(owner, "level", CD_WORLD_GEN_LEVEL)
                    .ifnull(skip)
                    .aload(0)
                    .aload(0).getfield(owner, "generator", CD_CHUNK_GENERATOR)
                    .aload(0).getfield(owner, "level", CD_WORLD_GEN_LEVEL)
                    .invokestatic(
                        CD_ANCHOR_CTX,
                        "from",
                        mtd("(L" + CLS_CHUNK_GENERATOR + ";L" + LEVEL + "LevelHeightAccessor;)L"
                            + GEN + "VerticalAnchor$Context;"))
                    .putfield(owner, "marrow$anchor", CD_ANCHOR_CTX)
                    .labelBinding(skip);
                cb.with(e);
                return;
            }
            // In 26.4.1 ChunkGenerator.applyBiomeDecoration, locals 20 and 25 hold IntSet and StepFeatureData.
            if (name.equals("applyBiomeDecoration") && e instanceof InvokeInstruction inv) {
                if (pendingTerminal != null && inv.name().equalsString(pendingTerminal)) {
                    cb.with(e).labelBinding(pendingDone);
                    pendingTerminal = null;
                    pendingDone = null;
                    hits[0]++;
                    return;
                }
                String invOwner = inv.owner().asInternalName();
                if (inv.name().equalsString("stream")
                    && (invOwner.equals("net/minecraft/core/Registry")
                        || invOwner.equals("net/minecraft/core/HolderSet"))) {
                    Label vanilla = cb.newLabel();
                    pendingDone = cb.newLabel();
                    cb.invokestatic(CD_STATE, "isDecoCacheEnabled", mtd("()Z")).ifeq(vanilla);
                    if (invOwner.endsWith("/Registry")) {
                        cb.invokestatic(CD_RUNTIME, "structures", mtd("(Lnet/minecraft/core/Registry;)Ljava/util/Map;"));
                        pendingTerminal = "collect";
                    } else {
                        cb.aload(20)
                            .aload(25)
                            .aload(0)
                            .invokestatic(
                                CD_RUNTIME,
                                "merge",
                                mtd("(Lnet/minecraft/core/HolderSet;Lit/unimi/dsi/fastutil/ints/IntSet;L"
                                    + LEVEL + "biome/FeatureSorter$StepFeatureData;L"
                                    + CLS_CHUNK_GENERATOR + ";)V"));
                        pendingTerminal = "forEach";
                    }
                    cb.goto_(pendingDone).labelBinding(vanilla);
                }
            }
            // In 26.4.1 FeaturePlacer.place(PlacedFeature, RandomSource, BlockPos, boolean), local 5 is Optional.
            if (name.equals("place")) {
                if (e instanceof NewObjectInstruction nw && nw.className().asSymbol().equals(CD_PLACEMENT_CTX)) {
                    Label vanilla = cb.newLabel();
                    pendingDone = cb.newLabel();
                    cb.invokestatic(CD_STATE, "isDecoCacheEnabled", mtd("()Z"))
                        .ifeq(vanilla)
                        .aload(0).getfield(owner, "marrow$anchor", CD_ANCHOR_CTX)
                        .ifnull(vanilla)
                        .new_(CD_PLACEMENT_CTX)
                        .dup()
                        .aload(0).getfield(owner, "marrow$anchor", CD_ANCHOR_CTX)
                        .aload(0).getfield(owner, "level", CD_WORLD_GEN_LEVEL)
                        .aload(0).getfield(owner, "generator", CD_CHUNK_GENERATOR)
                        .aload(5)
                        .invokespecial(
                            CD_PLACEMENT_CTX,
                            "<init>",
                            mtd("(L" + GEN + "VerticalAnchor$Context;L" + LEVEL + "WorldGenLevel;L"
                                + CLS_CHUNK_GENERATOR + ";Ljava/util/Optional;)V"))
                        .goto_(pendingDone)
                        .labelBinding(vanilla);
                } else if (pendingDone != null
                    && e instanceof InvokeInstruction inv
                    && inv.owner().asSymbol().equals(CD_PLACEMENT_CTX)
                    && inv.name().equalsString("<init>")) {
                    cb.with(e).labelBinding(pendingDone);
                    pendingDone = null;
                    hits[0]++;
                    return;
                }
            }
            cb.with(e);
        }
    }
}
