package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.MethodSpec;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Set;

/**
 * Optional, default-off JDK 25 {@link ClassFile} patch set for Minecraft {@code 26.4.1}
 * worldgen biome-snapshot, palette-packing, and climate R-tree acceleration.
 *
 * <p>Kept separate from {@link Mc264Hooks} and references zero Minecraft or LWJGL types so
 * {@link HostCoreAgent} can initialize it safely before registering its transformer. Targets both
 * client (integrated server) and dedicated server sides with disjoint method ownership on classes
 * shared with {@link Mc264Hooks} ({@code ChunkGenerator} and {@code PalettedContainer}).
 * Runtime hooks are inactive on bare Marrow until {@code WorldgenAccelState.worldgenAccel} is
 * enabled ({@code -Dmarrow.accel.worldgen=true} or {@code -Dmarrow.accel.force=true}).
 */
public final class Mc264WorldgenAccelHooks {

    public static final String STATE = "com/marrow/mc264/WorldgenAccelState";
    public static final String RUNTIME = "com/marrow/mc264/WorldgenAccelRuntime";

    public static final String CLS_CHUNK_GENERATOR =
        "net/minecraft/world/level/chunk/ChunkGenerator";
    public static final String CLS_PALETTED_CONTAINER =
        "net/minecraft/world/level/chunk/PalettedContainer";
    public static final String CLS_CLIMATE_RTREE =
        "net/minecraft/world/level/biome/Climate$RTree";

    public static final String PACK_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264WorldgenAccelHooks$PackBridge";

    static final String METHOD_CREATE_BIOMES_LAMBDA = "lambda$createBiomes$0";
    static final String DESC_CREATE_BIOMES_LAMBDA =
        "(Lnet/minecraft/world/level/chunk/ChunkAccess;"
            + "Lnet/minecraft/world/level/biome/NoiseBiomeResolver;"
            + "Lnet/minecraft/world/level/levelgen/RandomState;)"
            + "Lnet/minecraft/world/level/chunk/ChunkAccess;";

    static final String METHOD_PACK = "pack";
    static final String DESC_PACK =
        "(Lnet/minecraft/world/level/chunk/Strategy;)"
            + "Lnet/minecraft/world/level/chunk/PalettedContainerRO$PackedData;";

    static final String METHOD_RTREE_SEARCH = "search";
    static final String DESC_RTREE_SEARCH =
        "(Lnet/minecraft/world/level/biome/Climate$TargetPoint;"
            + "Lnet/minecraft/world/level/biome/Climate$DistanceMetric;)"
            + "Ljava/lang/Object;";

    private static final int ACC_PUBLIC_SYNTHETIC =
        ClassFile.ACC_PUBLIC | ClassFile.ACC_SYNTHETIC;

    private static final ClassDesc CD_STATE = ClassDesc.ofInternalName(STATE);
    private static final ClassDesc CD_RUNTIME = ClassDesc.ofInternalName(RUNTIME);
    private static final ClassDesc CD_PALETTED_CONTAINER =
        ClassDesc.ofInternalName(CLS_PALETTED_CONTAINER);
    private static final ClassDesc CD_PALETTED_DATA =
        ClassDesc.ofInternalName("net/minecraft/world/level/chunk/PalettedContainer$Data");
    private static final ClassDesc CD_STRATEGY =
        ClassDesc.ofInternalName("net/minecraft/world/level/chunk/Strategy");
    private static final ClassDesc CD_CONFIGURATION =
        ClassDesc.ofInternalName("net/minecraft/world/level/chunk/Configuration");
    private static final ClassDesc CD_RTREE =
        ClassDesc.ofInternalName(CLS_CLIMATE_RTREE);
    private static final ClassDesc CD_THREAD_LOCAL =
        ClassDesc.ofInternalName("java/lang/ThreadLocal");

    private static final MethodTypeDesc MTD_TRY_FILL_BIOMES = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/ChunkAccess;"
            + "Lnet/minecraft/world/level/biome/NoiseBiomeResolver;"
            + "Lnet/minecraft/world/level/levelgen/RandomState;)Z");
    private static final MethodTypeDesc MTD_TRY_PACK = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/PalettedContainer;"
            + "Lnet/minecraft/world/level/chunk/Strategy;)"
            + "Lnet/minecraft/world/level/chunk/PalettedContainerRO$PackedData;");
    private static final MethodTypeDesc MTD_GET_CONFIG_FOR_SIZE = MethodTypeDesc.ofDescriptor(
        "(I)Lnet/minecraft/world/level/chunk/Configuration;");
    private static final MethodTypeDesc MTD_BITS_IN_STORAGE = MethodTypeDesc.ofDescriptor("()I");
    private static final MethodTypeDesc MTD_DATA_PALETTE = MethodTypeDesc.ofDescriptor(
        "()Lnet/minecraft/world/level/chunk/Palette;");
    private static final MethodTypeDesc MTD_DATA_STORAGE = MethodTypeDesc.ofDescriptor(
        "()Lnet/minecraft/util/BitStorage;");
    private static final MethodTypeDesc MTD_TL_GET = MethodTypeDesc.ofDescriptor(
        "()Ljava/lang/Object;");
    private static final MethodTypeDesc MTD_LOOKUP_CLIMATE = MethodTypeDesc.ofDescriptor(
        "(Ljava/lang/Object;"
            + "Lnet/minecraft/world/level/biome/Climate$TargetPoint;"
            + "Ljava/lang/Object;"
            + "Ljava/lang/ThreadLocal;"
            + "Ljava/lang/Object;)Ljava/lang/Object;");
    private static final MethodTypeDesc MTD_RECORD_CLIMATE = MethodTypeDesc.ofDescriptor(
        "(Ljava/lang/Object;"
            + "Ljava/lang/Object;"
            + "Lnet/minecraft/world/level/biome/Climate$TargetPoint;"
            + "Ljava/lang/Object;"
            + "Ljava/lang/Object;"
            + "Ljava/lang/Object;)V");

    private static final Set<String> ALL_TARGETS = Set.of(
        CLS_CHUNK_GENERATOR,
        CLS_PALETTED_CONTAINER,
        CLS_CLIMATE_RTREE
    );

    /**
     * Zero-reflection package-access bridge injected onto {@code PalettedContainer} so
     * {@code WorldgenAccelRuntime} can read a matched {@code (palette, storage)} pair and query
     * {@code Strategy.getConfigurationForPaletteSize(int).bitsInStorage()} directly.
     */
    public interface PackBridge {
        /** Reads {@code this.data} once and writes {@code palette} to {@code out[0]} and {@code storage} to {@code out[1]}. */
        void marrow$readPackData(Object[] out);

        /** Calls {@code ((Strategy<?>) strategy).getConfigurationForPaletteSize(paletteSize).bitsInStorage()}. */
        int marrow$bitsInStorage(Object strategy, int paletteSize);
    }

    private Mc264WorldgenAccelHooks() {}

    /** Returns the internal names of all classes targeted on the given side. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return ALL_TARGETS;
    }

    /** Returns {@code true} when {@code internalName} is patched by this hook set. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return internalName != null && ALL_TARGETS.contains(internalName);
    }

    /** Returns declarative {@link Hook} entries (empty; transforms are flag-gated directly). */
    public static List<Hook> hooksFor(String internalName, boolean dedicatedServer) {
        return List.of();
    }

    /**
     * Idempotently patches a single Minecraft {@code 26.4.1} worldgen classfile.
     *
     * @return patched classfile bytes, or {@code null} when {@code internalName} is not targeted,
     *         {@code classBytes} is {@code null}, or the class is already patched
     * @throws IllegalStateException if a required target method or field anchor is missing
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        ClassHierarchyResolver resolver
    ) {
        if (internalName == null || classBytes == null || !ALL_TARGETS.contains(internalName)) {
            return null;
        }
        ClassHierarchyResolver eff = resolver != null
            ? resolver
            : ClassFileHooker.offlineResolver(null);
        return switch (internalName) {
            case CLS_CHUNK_GENERATOR -> patchChunkGenerator(classBytes, eff);
            case CLS_PALETTED_CONTAINER -> patchPalettedContainer(classBytes, eff);
            case CLS_CLIMATE_RTREE -> patchClimateRTree(classBytes, eff);
            default -> null;
        };
    }

    private static byte[] patchChunkGenerator(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (methodInvokes(
            model, METHOD_CREATE_BIOMES_LAMBDA, DESC_CREATE_BIOMES_LAMBDA,
            RUNTIME, "tryFillChunkBiomes")) {
            return null;
        }
        require(
            hasMethod(model, METHOD_CREATE_BIOMES_LAMBDA, DESC_CREATE_BIOMES_LAMBDA, true),
            CLS_CHUNK_GENERATOR,
            "static " + METHOD_CREATE_BIOMES_LAMBDA + DESC_CREATE_BIOMES_LAMBDA);

        CodeTransform head = new CodeTransform() {
            @Override
            public void atStart(CodeBuilder cb) {
                Label skip = cb.newLabel();
                cb.getstatic(CD_STATE, "worldgenAccel", ConstantDescs.CD_boolean);
                cb.ifeq(skip);
                cb.aload(0);
                cb.aload(1);
                cb.aload(2);
                cb.invokestatic(CD_RUNTIME, "tryFillChunkBiomes", MTD_TRY_FILL_BIOMES);
                cb.ifeq(skip);
                cb.aload(0);
                cb.areturn();
                cb.labelBinding(skip);
            }

            @Override
            public void accept(CodeBuilder cb, CodeElement el) {
                cb.with(el);
            }
        };
        return cf.transformClass(model, ClassTransform.transformingMethods(
            mm -> METHOD_CREATE_BIOMES_LAMBDA.equals(mm.methodName().stringValue())
                && DESC_CREATE_BIOMES_LAMBDA.equals(mm.methodType().stringValue()),
            MethodTransform.transformingCode(head)));
    }

    private static byte[] patchPalettedContainer(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, PACK_BRIDGE_INTERNAL)) {
            return null;
        }
        require(
            hasInstanceField(model, "data", "Lnet/minecraft/world/level/chunk/PalettedContainer$Data;"),
            CLS_PALETTED_CONTAINER,
            "instance field data");
        require(
            hasMethod(model, METHOD_PACK, DESC_PACK, false),
            CLS_PALETTED_CONTAINER,
            METHOD_PACK + DESC_PACK);

        List<MethodSpec> bridgeMethods = List.of(
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$readPackData", "([Ljava/lang/Object;)V", cb -> {
                cb.aload(0);
                cb.getfield(CD_PALETTED_CONTAINER, "data", CD_PALETTED_DATA);
                cb.astore(2);
                cb.aload(1);
                cb.iconst_0();
                cb.aload(2);
                cb.invokevirtual(CD_PALETTED_DATA, "palette", MTD_DATA_PALETTE);
                cb.aastore();
                cb.aload(1);
                cb.iconst_1();
                cb.aload(2);
                cb.invokevirtual(CD_PALETTED_DATA, "storage", MTD_DATA_STORAGE);
                cb.aastore();
                cb.return_();
            }),
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$bitsInStorage", "(Ljava/lang/Object;I)I", cb -> {
                cb.aload(1);
                cb.checkcast(CD_STRATEGY);
                cb.iload(2);
                cb.invokevirtual(CD_STRATEGY, "getConfigurationForPaletteSize", MTD_GET_CONFIG_FOR_SIZE);
                cb.invokeinterface(CD_CONFIGURATION, "bitsInStorage", MTD_BITS_IN_STORAGE);
                cb.ireturn();
            })
        );
        byte[] withBridge = ClassFileHooker.apply(
            classBytes,
            List.of(),
            List.of(),
            List.of(PACK_BRIDGE_INTERNAL),
            bridgeMethods,
            ClassFileHooker.offlineResolver(resolver));
        ClassModel bridged = cf.parse(withBridge != null ? withBridge : classBytes);

        CodeTransform head = new CodeTransform() {
            @Override
            public void atStart(CodeBuilder cb) {
                Label skip = cb.newLabel();
                cb.getstatic(CD_STATE, "worldgenAccel", ConstantDescs.CD_boolean);
                cb.ifeq(skip);
                cb.aload(0);
                cb.aload(1);
                cb.invokestatic(CD_RUNTIME, "tryPack", MTD_TRY_PACK);
                cb.dup();
                Label miss = cb.newLabel();
                cb.ifnull(miss);
                cb.areturn();
                cb.labelBinding(miss);
                cb.pop();
                cb.labelBinding(skip);
            }

            @Override
            public void accept(CodeBuilder cb, CodeElement el) {
                cb.with(el);
            }
        };
        return cf.transformClass(bridged, ClassTransform.transformingMethods(
            mm -> METHOD_PACK.equals(mm.methodName().stringValue())
                && DESC_PACK.equals(mm.methodType().stringValue()),
            MethodTransform.transformingCode(head)));
    }

    private static byte[] patchClimateRTree(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (methodInvokes(
            model, METHOD_RTREE_SEARCH, DESC_RTREE_SEARCH,
            RUNTIME, "lookupClimate")) {
            return null;
        }
        require(
            hasInstanceField(model, "lastResult", "Ljava/lang/ThreadLocal;"),
            CLS_CLIMATE_RTREE,
            "instance field lastResult");
        require(
            hasMethod(model, METHOD_RTREE_SEARCH, DESC_RTREE_SEARCH, false),
            CLS_CLIMATE_RTREE,
            METHOD_RTREE_SEARCH + DESC_RTREE_SEARCH);

        CodeTransform wrap = new CodeTransform() {
            private int capturedSlot = -1;
            private int prevSlot = -1;

            @Override
            public void atStart(CodeBuilder cb) {
                capturedSlot = cb.allocateLocal(TypeKind.INT);
                prevSlot = cb.allocateLocal(TypeKind.REFERENCE);
                cb.iconst_0();
                cb.istore(capturedSlot);
                cb.aconst_null();
                cb.astore(prevSlot);

                Label skip = cb.newLabel();
                cb.getstatic(CD_STATE, "worldgenAccel", ConstantDescs.CD_boolean);
                cb.ifeq(skip);

                cb.aload(0);
                cb.getfield(CD_RTREE, "lastResult", CD_THREAD_LOCAL);
                cb.invokevirtual(CD_THREAD_LOCAL, "get", MTD_TL_GET);
                cb.astore(prevSlot);

                cb.aload(0);
                cb.aload(1);
                cb.aload(2);
                cb.aload(0);
                cb.getfield(CD_RTREE, "lastResult", CD_THREAD_LOCAL);
                cb.aload(prevSlot);
                cb.invokestatic(CD_RUNTIME, "lookupClimate", MTD_LOOKUP_CLIMATE);
                cb.dup();
                cb.getstatic(CD_RUNTIME, "CLIMATE_MISS", ConstantDescs.CD_Object);
                Label miss = cb.newLabel();
                cb.if_acmpeq(miss);
                cb.areturn();

                cb.labelBinding(miss);
                cb.pop();
                cb.iconst_1();
                cb.istore(capturedSlot);
                cb.labelBinding(skip);
            }

            @Override
            public void accept(CodeBuilder cb, CodeElement el) {
                if (el instanceof ReturnInstruction ri && ri.typeKind() == TypeKind.REFERENCE) {
                    Label skipRec = cb.newLabel();
                    cb.iload(capturedSlot);
                    cb.ifeq(skipRec);
                    cb.dup();
                    cb.aload(0);
                    cb.aload(1);
                    cb.aload(2);
                    cb.aload(prevSlot);
                    cb.aload(0);
                    cb.getfield(CD_RTREE, "lastResult", CD_THREAD_LOCAL);
                    cb.invokevirtual(CD_THREAD_LOCAL, "get", MTD_TL_GET);
                    cb.invokestatic(CD_RUNTIME, "recordClimate", MTD_RECORD_CLIMATE);
                    cb.labelBinding(skipRec);
                }
                cb.with(el);
            }
        };
        return cf.transformClass(model, ClassTransform.transformingMethods(
            mm -> METHOD_RTREE_SEARCH.equals(mm.methodName().stringValue())
                && DESC_RTREE_SEARCH.equals(mm.methodType().stringValue()),
            MethodTransform.transformingCode(wrap)));
    }

    private static boolean hasInterface(ClassModel model, String internalName) {
        for (ClassEntry ce : model.interfaces()) {
            if (internalName.equals(ce.asInternalName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasInstanceField(ClassModel model, String name, String desc) {
        for (FieldModel fm : model.fields()) {
            if (name.equals(fm.fieldName().stringValue())
                && desc.equals(fm.fieldType().stringValue())
                && (fm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMethod(ClassModel model, String name, String desc, boolean isStatic) {
        for (MethodModel mm : model.methods()) {
            if (name.equals(mm.methodName().stringValue())
                && desc.equals(mm.methodType().stringValue())
                && ((mm.flags().flagsMask() & ClassFile.ACC_STATIC) != 0) == isStatic
                && mm.code().isPresent()) {
                return true;
            }
        }
        return false;
    }

    private static boolean methodInvokes(
        ClassModel model, String methodName, String methodDesc, String targetOwner, String targetName
    ) {
        for (MethodModel mm : model.methods()) {
            if (methodName.equals(mm.methodName().stringValue())
                && methodDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv
                        && targetOwner.equals(inv.owner().asInternalName())
                        && targetName.equals(inv.name().stringValue())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void require(boolean cond, String cls, String detail) {
        if (!cond) {
            throw new IllegalStateException(
                "Mc264WorldgenAccelHooks: missing anchor in " + cls + ": " + detail);
        }
    }
}
