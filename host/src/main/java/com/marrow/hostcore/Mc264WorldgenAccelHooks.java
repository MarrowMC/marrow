package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.MethodSpec;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.ConstantValueEntry;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    public static final String COLD_STORE = "com/marrow/mc264/ColdChunkStore";

    public static final String CLS_CHUNK_GENERATOR =
        "net/minecraft/world/level/chunk/ChunkGenerator";
    public static final String CLS_PALETTED_CONTAINER =
        "net/minecraft/world/level/chunk/PalettedContainer";
    public static final String CLS_CHUNK_ACCESS =
        "net/minecraft/world/level/chunk/ChunkAccess";
    public static final String CLS_LEVEL_CHUNK =
        "net/minecraft/world/level/chunk/LevelChunk";
    public static final String CLS_LEVEL_CHUNK_SECTION =
        "net/minecraft/world/level/chunk/LevelChunkSection";
    public static final String CLS_SERIALIZABLE_CHUNK_DATA =
        "net/minecraft/world/level/chunk/storage/SerializableChunkData";
    public static final String CLS_HEIGHTMAP =
        "net/minecraft/world/level/levelgen/Heightmap";
    public static final String CLS_CLIMATE_RTREE =
        "net/minecraft/world/level/biome/Climate$RTree";

    public static final String PACK_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264WorldgenAccelHooks$PackBridge";
    public static final String COLD_CHUNK_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264WorldgenAccelHooks$ColdChunkBridge";
    public static final String SECTION_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264WorldgenAccelHooks$SectionBridge";
    public static final String HEIGHTMAP_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264WorldgenAccelHooks$HeightmapBridge";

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

    static final String METHOD_PRIME_HEIGHTMAPS = "primeHeightmaps";
    static final String DESC_PRIME_HEIGHTMAPS =
        "(Lnet/minecraft/world/level/chunk/ChunkAccess;Ljava/util/Set;)V";

    private static final String CLIMATE = "net/minecraft/world/level/biome/Climate$";
    public static final String CLS_CLIMATE_PARAMETER_LIST = CLIMATE + "ParameterList";
    public static final String CLS_CLIMATE_RTREE_NODE = CLS_CLIMATE_RTREE + "$Node";
    public static final String CLS_CLIMATE_RTREE_SUBTREE = CLS_CLIMATE_RTREE + "$SubTree";
    public static final String CLS_CLIMATE_RTREE_LEAF = CLS_CLIMATE_RTREE + "$Leaf";
    private static final String FIND = "findValueIndex";
    private static final String FIND_DESC = "(L" + CLIMATE + "TargetPoint;)Ljava/lang/Object;";

    public interface RTreeBridge {
        Object marrow$root();
        ThreadLocal<Object> marrow$lastResult();
        Object marrow$getFlat();
        void marrow$setFlat(Object flat);
    }

    public interface RTreeNodeBridge {
        Object[] marrow$parameterSpace();
    }

    public interface RTreeSubTreeBridge extends RTreeNodeBridge {
        Object[] marrow$children();
    }

    public interface RTreeLeafBridge extends RTreeNodeBridge {
        Object marrow$value();
        int marrow$getLeafIdx();
        void marrow$setLeafIdx(int index);
    }

    private static final int ACC_PUBLIC_SYNTHETIC =
        ClassFile.ACC_PUBLIC | ClassFile.ACC_SYNTHETIC;

    private static final ClassDesc CD_STATE = ClassDesc.ofInternalName(STATE);
    private static final ClassDesc CD_RUNTIME = ClassDesc.ofInternalName(RUNTIME);
    private static final ClassDesc CD_COLD_STORE = ClassDesc.ofInternalName(COLD_STORE);
    private static final ClassDesc CD_PALETTED_CONTAINER =
        ClassDesc.ofInternalName(CLS_PALETTED_CONTAINER);
    private static final ClassDesc CD_CHUNK_ACCESS =
        ClassDesc.ofInternalName(CLS_CHUNK_ACCESS);
    private static final ClassDesc CD_LEVEL_CHUNK =
        ClassDesc.ofInternalName(CLS_LEVEL_CHUNK);
    private static final ClassDesc CD_LEVEL_CHUNK_SECTION =
        ClassDesc.ofInternalName(CLS_LEVEL_CHUNK_SECTION);
    private static final ClassDesc CD_LEVEL_CHUNK_SECTION_ARR =
        CD_LEVEL_CHUNK_SECTION.arrayType();
    private static final ClassDesc CD_PALETTED_CONTAINER_RO =
        ClassDesc.ofInternalName("net/minecraft/world/level/chunk/PalettedContainerRO");
    private static final ClassDesc CD_HEIGHTMAP =
        ClassDesc.ofInternalName(CLS_HEIGHTMAP);
    private static final ClassDesc CD_PREDICATE =
        ClassDesc.ofInternalName("java/util/function/Predicate");
    private static final ClassDesc CD_PALETTED_DATA =
        ClassDesc.ofInternalName("net/minecraft/world/level/chunk/PalettedContainer$Data");
    private static final ClassDesc CD_PALETTE =
        ClassDesc.ofInternalName("net/minecraft/world/level/chunk/Palette");
    private static final ClassDesc CD_STRATEGY =
        ClassDesc.ofInternalName("net/minecraft/world/level/chunk/Strategy");
    private static final ClassDesc CD_CONFIGURATION =
        ClassDesc.ofInternalName("net/minecraft/world/level/chunk/Configuration");
    private static final ClassDesc CD_BIT_STORAGE =
        ClassDesc.ofInternalName("net/minecraft/util/BitStorage");
    private static final ClassDesc CD_RTREE =
        ClassDesc.ofInternalName(CLS_CLIMATE_RTREE);
    private static final MethodTypeDesc MTD_TRY_FILL_BIOMES = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/ChunkAccess;"
            + "Lnet/minecraft/world/level/biome/NoiseBiomeResolver;"
            + "Lnet/minecraft/world/level/levelgen/RandomState;)Z");
    private static final MethodTypeDesc MTD_TRY_PACK = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/PalettedContainer;"
            + "Lnet/minecraft/world/level/chunk/Strategy;)"
            + "Lnet/minecraft/world/level/chunk/PalettedContainerRO$PackedData;");
    private static final MethodTypeDesc MTD_TRY_PRIME_HEIGHTMAPS = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/ChunkAccess;Ljava/util/Set;)Z");
    private static final MethodTypeDesc MTD_SET_HEIGHT = MethodTypeDesc.ofDescriptor("(III)V");
    private static final MethodTypeDesc MTD_GET_CONFIG_FOR_SIZE = MethodTypeDesc.ofDescriptor(
        "(I)Lnet/minecraft/world/level/chunk/Configuration;");
    private static final MethodTypeDesc MTD_GET_CONFIG_FOR_BITS = MethodTypeDesc.ofDescriptor(
        "(I)Lnet/minecraft/world/level/chunk/Configuration;");
    private static final MethodTypeDesc MTD_CONTAINER_INIT4 = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/Strategy;"
            + "Lnet/minecraft/world/level/chunk/Configuration;"
            + "Lnet/minecraft/util/BitStorage;"
            + "Lnet/minecraft/world/level/chunk/Palette;)V");
    private static final MethodTypeDesc MTD_SECTION_INIT_RAW = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/PalettedContainer;"
            + "Lnet/minecraft/world/level/chunk/PalettedContainerRO;SSSS)V");
    private static final MethodTypeDesc MTD_GET_SECTIONS = MethodTypeDesc.ofDescriptor(
        "()[Lnet/minecraft/world/level/chunk/LevelChunkSection;");
    private static final MethodTypeDesc MTD_FAULT_IN = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/ChunkAccess;)[Lnet/minecraft/world/level/chunk/LevelChunkSection;");
    private static final MethodTypeDesc MTD_HIGHEST_FILLED = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/ChunkAccess;)I");
    private static final MethodTypeDesc MTD_IS_Y_EMPTY = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/ChunkAccess;II)Z");
    private static final MethodTypeDesc MTD_GET_BLOCK_STATE_COLD = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)"
            + "Lnet/minecraft/world/level/block/state/BlockState;");
    private static final MethodTypeDesc MTD_GET_FLUID_STATE_COLD = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/LevelChunk;III)"
            + "Lnet/minecraft/world/level/material/FluidState;");
    private static final MethodTypeDesc MTD_BITS_IN_STORAGE = MethodTypeDesc.ofDescriptor("()I");
    private static final MethodTypeDesc MTD_DATA_PALETTE = MethodTypeDesc.ofDescriptor(
        "()Lnet/minecraft/world/level/chunk/Palette;");
    private static final MethodTypeDesc MTD_DATA_STORAGE = MethodTypeDesc.ofDescriptor(
        "()Lnet/minecraft/util/BitStorage;");
    private static final MethodTypeDesc MTD_DATA_CONFIG = MethodTypeDesc.ofDescriptor(
        "()Lnet/minecraft/world/level/chunk/Configuration;");
    private static final MethodTypeDesc MTD_DATA_INIT = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/world/level/chunk/Configuration;"
            + "Lnet/minecraft/util/BitStorage;"
            + "Lnet/minecraft/world/level/chunk/Palette;)V");
    private static final String CLS_THREADING_DETECTOR = "net/minecraft/util/ThreadingDetector";
    private static final String CLS_ZERO_BIT_STORAGE = "net/minecraft/util/ZeroBitStorage";
    private static final MethodTypeDesc MTD_PALETTED_THREADING_DETECTOR =
        MethodTypeDesc.ofDescriptor("()Lnet/minecraft/util/ThreadingDetector;");
    private static final MethodTypeDesc MTD_ZERO_BIT_STORAGE =
        MethodTypeDesc.ofDescriptor("(I)Lnet/minecraft/util/ZeroBitStorage;");
    private static final MethodTypeDesc MTD_FIND = MethodTypeDesc.ofDescriptor(
        "(Ljava/lang/Object;" + FIND_DESC.substring(1));

    private static final Set<String> ALL_TARGETS = Set.of(
        CLS_CHUNK_GENERATOR, CLS_CHUNK_ACCESS,
        CLS_PALETTED_CONTAINER,
        CLS_HEIGHTMAP,
        CLS_CLIMATE_PARAMETER_LIST, CLS_CLIMATE_RTREE, CLS_CLIMATE_RTREE_NODE,
        CLS_CLIMATE_RTREE_SUBTREE, CLS_CLIMATE_RTREE_LEAF
    );

    private static final Set<String> COLD_TARGETS = coldTargets(true);

    static Set<String> coldTargets(boolean server) {
        var targets = new java.util.HashSet<>(ALL_TARGETS);
        targets.addAll(List.of(Mc264Hooks.CLS_SERVER_LEVEL, CLS_LEVEL_CHUNK, CLS_LEVEL_CHUNK_SECTION,
            CLS_SERIALIZABLE_CHUNK_DATA));
        if (!server) targets.add(Mc264ColdClientHooks.storageClass());
        return Set.copyOf(targets);
    }

    /** Zero-reflection bridge injected onto {@code ChunkAccess} for Ring 2 cold section spill. */
    public interface ColdChunkBridge {
        Object marrow$getSectionsRaw();
        void marrow$setSectionsRaw(Object sections);
        Object marrow$getColdSpill();
        void marrow$setColdSpill(Object handle);
    }

    /** Only a patched LevelChunk can safely tolerate a null section array. */
    public interface ColdLevelBridge {}

    /** Zero-reflection bridge injected onto {@code LevelChunkSection} for fast count-preserving codec. */
    public interface SectionBridge {
        void marrow$readCounts(short[] out);
        Object marrow$createSection(
            Object states, Object biomes, short nonEmpty, short fluid, short ticking, short tickingFluid
        );
    }

    /** Zero-reflection bridge injected onto {@code Heightmap} for section-outer heightmap priming. */
    public interface HeightmapBridge {
        /** Returns {@code this.isOpaque} ({@code Predicate<BlockState>}). */
        Object marrow$isOpaque();

        /** Calls {@code this.setHeight(x, z, y)}. */
        void marrow$setHeight(int x, int z, int y);
    }

    /**
     * Zero-reflection package-access bridge injected onto {@code PalettedContainer} so
     * {@code WorldgenAccelRuntime} can read a matched {@code (palette, storage)} pair and query
     * {@code Strategy.getConfigurationForPaletteSize(int).bitsInStorage()} directly.
     */
    public interface PackBridge {
        /** Reads {@code this.data} once and writes {@code palette} to {@code out[0]} and {@code storage} to {@code out[1]}. */
        void marrow$readPackData(Object[] out);

        /** Constructs zero-bit Data using this container's strategy. */
        default Object marrow$createUniformData(Object storage, Object palette) {
            throw new UnsupportedOperationException();
        }

        /** Calls {@code ((Strategy<?>) strategy).getConfigurationForPaletteSize(paletteSize).bitsInStorage()}. */
        int marrow$bitsInStorage(Object strategy, int paletteSize);

        /**
         * Replaces {@code this.data} with a new {@code PalettedContainer$Data} carrying
         * {@code newStorage} when {@code this.data != null && this.data.storage() == expectedStorage}.
         *
         * <p>Caller MUST hold {@code PalettedContainer.acquire()} on the owning thread (server
         * thread for {@code ServerLevel}, render thread for {@code ClientLevel}) across reading
         * {@code expectedStorage} and calling this method.
         */
        default boolean marrow$replaceStorage(Object expectedStorage, Object newStorage) {
            return false;
        }
    }

    /** Only installed when the cold spill flag is set. */
    public interface ColdContainerBridge {
        /** Writes {@code [strategy, configuration, palette, storage]} into {@code out[0..3]}. */
        void marrow$readFullData(Object[] out);

        /** Calls {@code ((Strategy<?>) strategy).getConfigurationForBitCount(bits)}. */
        Object marrow$configForBits(Object strategy, int bits);

        /** Constructs a {@code PalettedContainer(strategy, config, storage, palette)}. */
        Object marrow$createContainer(Object strategy, Object config, Object storage, Object palette);
    }

    private Mc264WorldgenAccelHooks() {}

    private static boolean coldRequested() {
        if (!PerfAccelConfig.resolveWorldgenColdSpill()
                || PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.worldgen"))) return false;
        String disabled = System.getProperty("marrow.accel.disable", "");
        if (disabled.isEmpty()) return true;
        for (String entry : disabled.split(",")) {
            String token = entry.trim();
            if (token.equalsIgnoreCase("all") || token.equalsIgnoreCase("worldgen")
                    || token.equalsIgnoreCase("worldgen_cold_spill")) return false;
        }
        return true;
    }

    /** Returns the internal names of all classes targeted on the given side. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        // Leave vanilla section fields and hot reads untouched unless explicitly requested.
        if (!coldRequested()) return ALL_TARGETS;
        return dedicatedServer ? COLD_TARGETS : Mc264ColdClientHooks.TARGETS;
    }

    /** Returns {@code true} when {@code internalName} is patched by this hook set. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return internalName != null && targetClasses(dedicatedServer).contains(internalName);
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
        if (internalName == null || classBytes == null || !isTargetClass(internalName, dedicatedServer)) {
            return null;
        }
        ClassHierarchyResolver eff = resolver != null
            ? resolver
            : ClassFileHooker.offlineResolver(null);
        return switch (internalName) {
            case CLS_CHUNK_GENERATOR -> patchChunkGenerator(classBytes, eff);
            case CLS_PALETTED_CONTAINER -> patchPalettedContainer(classBytes, eff);
            case CLS_CHUNK_ACCESS -> patchChunkAccess(classBytes, eff);
            case CLS_LEVEL_CHUNK -> patchLevelChunk(classBytes, eff);
            case Mc264Hooks.CLS_SERVER_LEVEL -> patchServerUnload(classBytes, eff);
            case CLS_LEVEL_CHUNK_SECTION -> patchLevelChunkSection(classBytes, eff);
            case CLS_SERIALIZABLE_CHUNK_DATA -> patchSerializableChunkData(classBytes, eff);
            case CLS_HEIGHTMAP -> patchHeightmap(classBytes, eff);
            case CLS_CLIMATE_PARAMETER_LIST -> patchParameterList(classBytes, eff);
            case CLS_CLIMATE_RTREE, CLS_CLIMATE_RTREE_NODE, CLS_CLIMATE_RTREE_SUBTREE,
                CLS_CLIMATE_RTREE_LEAF -> patchTreeBridge(internalName, classBytes, eff);
            default -> dedicatedServer ? null : Mc264ColdClientHooks.patchStorage(classBytes, eff);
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

    private static byte[] patchChunkAccess(byte[] bytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(bytes);
        String collect = "collectBiomesInPalette";
        String desc = "(Ljava/util/Set;)Ljava/util/Set;";
        if (methodInvokes(model, collect, desc, RUNTIME, "collectImposterBiome")) return null;
        boolean cold = coldRequested();
        ClassDesc chunk = CD_CHUNK_ACCESS;
        ClassDesc section = CD_LEVEL_CHUNK_SECTION;
        int[] anchors = new int[3];
        byte[] patched = cf.transformClass(model, (cb, elem) -> {
            if (elem instanceof MethodModel mm && mm.methodName().equalsString("<init>")) {
                cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                    if (el instanceof NewReferenceArrayInstruction array
                        && section.equals(array.componentType().asSymbol())) {
                        anchors[0]++;
                        code.aload(0).invokestatic(CD_RUNTIME, "allocateSections",
                            MethodTypeDesc.of(section.arrayType(), ConstantDescs.CD_int, chunk));
                    } else if (el instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESTATIC
                        && call.name().equalsString("replaceMissingSections") && chunk.equals(call.owner().asSymbol())) {
                        anchors[1]++;
                        Label fill = code.newLabel();
                        Label done = code.newLabel();
                        code.dup().arraylength().ifne(fill).pop2().goto_(done);
                        code.labelBinding(fill).with(el).labelBinding(done);
                    } else {
                        code.with(el);
                    }
                }));
            } else if (elem instanceof MethodModel mm && mm.methodName().equalsString(collect)
                    && mm.methodType().equalsString(desc)) {
                cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                    code.with(el);
                    if (el instanceof FieldInstruction field && field.opcode() == Opcode.GETFIELD
                            && field.name().equalsString("sections")) {
                        anchors[2]++;
                        Label skip = code.newLabel();
                        code.dup().arraylength().ifne(skip).aload(0).aload(1)
                            .invokestatic(CD_RUNTIME, "collectImposterBiome",
                                MethodTypeDesc.of(ConstantDescs.CD_void, chunk, ClassDesc.of("java.util.Set")))
                            .labelBinding(skip);
                    }
                }));
            } else {
                cb.with(elem);
            }
        });
        require(anchors[0] == 1 && anchors[1] == 1 && anchors[2] == 1, CLS_CHUNK_ACCESS,
            "section allocation, fill and biome scan");
        return cold ? patchColdChunkAccess(patched, resolver) : patched;
    }

    private static final String UNIFORM_CTOR = "(Ljava/lang/Object;Lnet/minecraft/world/level/chunk/Strategy;I)V";
    private static final String READ_BUFFER = "(Lnet/minecraft/network/FriendlyByteBuf;)V";

    private static void emitUniformData(CodeBuilder code, boolean read, Label done) {
        Label skip = code.newLabel();
        code.iload(read ? 2 : 3).ifne(skip);
        if (!read) code.aload(1).ifnull(skip);
        code.invokestatic(CD_STATE, "isInternUniformEnabled", MethodTypeDesc.of(ConstantDescs.CD_boolean))
            .ifeq(skip);
        code.aload(0).aload(0).aload(0).getfield(CD_PALETTED_CONTAINER, "strategy", CD_STRATEGY)
            .aload(1).invokestatic(CD_RUNTIME, read ? "readUniform" : "uniformData",
                MethodTypeDesc.of(ConstantDescs.CD_Object, ClassDesc.ofInternalName(PACK_BRIDGE_INTERNAL),
                    CD_STRATEGY, read ? ClassDesc.of("net.minecraft.network.FriendlyByteBuf") : ConstantDescs.CD_Object))
            .checkcast(CD_PALETTED_DATA).putfield(CD_PALETTED_CONTAINER, "data", CD_PALETTED_DATA);
        if (read) code.goto_(done);
        else code.return_();
        code.labelBinding(skip);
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
            }),
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$createUniformData",
                "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", cb -> {
                    cb.new_(CD_PALETTED_DATA).dup();
                    cb.aload(0).getfield(CD_PALETTED_CONTAINER, "strategy", CD_STRATEGY).iconst_0()
                        .invokevirtual(CD_STRATEGY, "getConfigurationForBitCount", MTD_GET_CONFIG_FOR_SIZE);
                    cb.aload(1).checkcast(CD_BIT_STORAGE).aload(2).checkcast(CD_PALETTE)
                        .invokespecial(CD_PALETTED_DATA, ConstantDescs.INIT_NAME, MTD_DATA_INIT).areturn();
                }),
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$replaceStorage", "(Ljava/lang/Object;Ljava/lang/Object;)Z", cb -> {
                Label fail = cb.newLabel();
                cb.aload(0);
                cb.getfield(CD_PALETTED_CONTAINER, "data", CD_PALETTED_DATA);
                cb.astore(3);
                cb.aload(3);
                cb.ifnull(fail);
                cb.aload(3);
                cb.invokevirtual(CD_PALETTED_DATA, "storage", MTD_DATA_STORAGE);
                cb.aload(1);
                cb.if_acmpne(fail);
                cb.aload(0);
                cb.new_(CD_PALETTED_DATA);
                cb.dup();
                cb.aload(3);
                cb.invokevirtual(CD_PALETTED_DATA, "configuration", MTD_DATA_CONFIG);
                cb.aload(2);
                cb.checkcast(CD_BIT_STORAGE);
                cb.aload(3);
                cb.invokevirtual(CD_PALETTED_DATA, "palette", MTD_DATA_PALETTE);
                cb.invokespecial(CD_PALETTED_DATA, ConstantDescs.INIT_NAME, MTD_DATA_INIT);
                cb.putfield(CD_PALETTED_CONTAINER, "data", CD_PALETTED_DATA);
                cb.iconst_1();
                cb.ireturn();
                cb.labelBinding(fail);
                cb.iconst_0();
                cb.ireturn();
            })
        );
        List<String> interfaces = List.of(PACK_BRIDGE_INTERNAL);
        if (coldRequested()) {
            interfaces = List.of(PACK_BRIDGE_INTERNAL, ColdContainerBridge.class.getName().replace('.', '/'));
            bridgeMethods = new ArrayList<>(bridgeMethods);
            bridgeMethods.addAll(coldContainerMethods());
        }
        byte[] withBridge = ClassFileHooker.apply(
            classBytes, List.of(), List.of(), interfaces, bridgeMethods, ClassFileHooker.offlineResolver(resolver));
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
        Map<MethodModel, Integer> detectorStarts = new HashMap<>();
        Map<MethodModel, int[]> zeroBitSpans = new HashMap<>();
        for (MethodModel mm : bridged.methods()) {
            if ("<init>".equals(mm.methodName().stringValue())) {
                int idx = findPalettedDetectorNew(mm);
                if (idx >= 0) detectorStarts.put(mm, idx);
            } else {
                int[] span = findZeroBitStorageNew(mm);
                if (span != null) zeroBitSpans.put(mm, span);
            }
        }
        require(detectorStarts.size() == 4, CLS_PALETTED_CONTAINER,
            "expected 4 ThreadingDetector constructor allocations, found " + detectorStarts.size());
        require(zeroBitSpans.size() == 2, CLS_PALETTED_CONTAINER,
            "expected 2 ZeroBitStorage allocations, found " + zeroBitSpans.size());

        int[] uniformAnchors = new int[4];
        byte[] patched = cf.transformClass(bridged, (cb, elem) -> {
            if (elem instanceof MethodModel mm) {
                if (METHOD_PACK.equals(mm.methodName().stringValue())
                    && DESC_PACK.equals(mm.methodType().stringValue())) {
                    cb.transformMethod(mm, MethodTransform.transformingCode(head));
                    return;
                }
                Integer detIdx = detectorStarts.get(mm);
                if (detIdx != null) {
                    int start = detIdx;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        private int idx;

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            if (el instanceof Instruction) {
                                int cur = idx++;
                                if (cur >= start && cur <= start + 2) return;
                                if (cur == start + 3) {
                                    code.invokestatic(CD_RUNTIME, "palettedThreadingDetector",
                                        MTD_PALETTED_THREADING_DETECTOR);
                                    return;
                                }
                            }
                            code.with(el);
                            if (mm.methodType().equalsString(UNIFORM_CTOR) && el instanceof FieldInstruction field
                                && field.opcode() == Opcode.PUTFIELD && field.name().equalsString("strategy")) {
                                uniformAnchors[0]++;
                                emitUniformData(code, false, null);
                            }
                        }
                    }));
                    return;
                }
                if (mm.methodName().equalsString("read") && mm.methodType().equalsString(READ_BUFFER)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        private Label done;

                        @Override public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                            if (el instanceof StoreInstruction store && store.slot() == 2
                                    && store.typeKind() == java.lang.classfile.TypeKind.INT) {
                                uniformAnchors[1]++;
                                done = code.newLabel();
                                emitUniformData(code, true, done);
                            } else if (el instanceof FieldInstruction field && field.opcode() == Opcode.PUTFIELD
                                    && field.name().equalsString("data")) {
                                // Rejoin the original try/finally so release runs exactly once.
                                uniformAnchors[2]++;
                                code.labelBinding(done);
                            }
                        }
                    }));
                    return;
                }
                int[] zb = zeroBitSpans.get(mm);
                if (zb != null) {
                    int newIdx = zb[0], initIdx = zb[1];
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        private int idx;

                        @Override public void atStart(CodeBuilder code) {
                            if (!mm.methodName().equalsString("createOrReuseData")) return;
                            uniformAnchors[3]++;
                            // Existing shared palettes survive a live switch back to vanilla.
                            Label skip = code.newLabel();
                            code.aload(1).ifnull(skip).aload(1)
                                .invokevirtual(CD_PALETTED_DATA, "palette", MTD_DATA_PALETTE)
                                .instanceOf(ClassDesc.ofInternalName(RUNTIME + "$UniformPalette"))
                                .ifeq(skip).aconst_null().astore(1).labelBinding(skip);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            if (el instanceof Instruction) {
                                int cur = idx++;
                                if (cur == newIdx || cur == newIdx + 1) return;
                                if (cur == initIdx) {
                                    code.invokestatic(CD_RUNTIME, "zeroBitStorage", MTD_ZERO_BIT_STORAGE);
                                    return;
                                }
                            }
                            code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(elem);
        });
        for (int count : uniformAnchors) {
            require(count == 1, CLS_PALETTED_CONTAINER, "uniform constructor, read and reuse");
        }
        return patched;
    }

    private static List<MethodSpec> coldContainerMethods() {
        return List.of(
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$readFullData", "([Ljava/lang/Object;)V", cb -> {
                cb.aload(0);
                cb.getfield(CD_PALETTED_CONTAINER, "data", CD_PALETTED_DATA);
                cb.astore(2);
                cb.aload(1);
                cb.iconst_0();
                cb.aload(0);
                cb.getfield(CD_PALETTED_CONTAINER, "strategy", CD_STRATEGY);
                cb.aastore();
                cb.aload(1);
                cb.iconst_1();
                cb.aload(2);
                cb.invokevirtual(CD_PALETTED_DATA, "configuration", MTD_DATA_CONFIG);
                cb.aastore();
                cb.aload(1);
                cb.iconst_2();
                cb.aload(2);
                cb.invokevirtual(CD_PALETTED_DATA, "palette", MTD_DATA_PALETTE);
                cb.aastore();
                cb.aload(1);
                cb.iconst_3();
                cb.aload(2);
                cb.invokevirtual(CD_PALETTED_DATA, "storage", MTD_DATA_STORAGE);
                cb.aastore();
                cb.return_();
            }),
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$configForBits", "(Ljava/lang/Object;I)Ljava/lang/Object;", cb -> {
                cb.aload(1);
                cb.checkcast(CD_STRATEGY);
                cb.iload(2);
                cb.invokevirtual(CD_STRATEGY, "getConfigurationForBitCount", MTD_GET_CONFIG_FOR_BITS);
                cb.areturn();
            }),
            new MethodSpec(
                ACC_PUBLIC_SYNTHETIC,
                "marrow$createContainer",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                cb -> {
                    cb.new_(CD_PALETTED_CONTAINER);
                    cb.dup();
                    cb.aload(1);
                    cb.checkcast(CD_STRATEGY);
                    cb.aload(2);
                    cb.checkcast(CD_CONFIGURATION);
                    cb.aload(3);
                    cb.checkcast(CD_BIT_STORAGE);
                    cb.aload(4);
                    cb.checkcast(CD_PALETTE);
                    cb.invokespecial(CD_PALETTED_CONTAINER, ConstantDescs.INIT_NAME, MTD_CONTAINER_INIT4);
                    cb.areturn();
                }
            )
        );
    }

    private static int findPalettedDetectorNew(MethodModel mm) {
        CodeModel code = mm.code().orElse(null);
        if (code == null) return -1;
        List<Instruction> insns = new ArrayList<>();
        for (CodeElement el : code) {
            if (el instanceof Instruction insn) insns.add(insn);
        }
        int found = -1;
        for (int i = 0; i + 3 < insns.size(); i++) {
            if (insns.get(i) instanceof NewObjectInstruction nw
                && CLS_THREADING_DETECTOR.equals(nw.className().asInternalName())
                && insns.get(i + 1).opcode() == Opcode.DUP
                && insns.get(i + 2) instanceof ConstantInstruction.LoadConstantInstruction ldc
                && ldc.constantEntry() instanceof ConstantValueEntry cve
                && "PalettedContainer".equals(cve.constantValue())
                && insns.get(i + 3) instanceof InvokeInstruction inv
                && inv.opcode() == Opcode.INVOKESPECIAL
                && CLS_THREADING_DETECTOR.equals(inv.owner().asInternalName())
                && "<init>".equals(inv.name().stringValue())
                && "(Ljava/lang/String;)V".equals(inv.type().stringValue())) {
                if (found >= 0) return -1;
                found = i;
            }
        }
        return found;
    }

    private static int[] findZeroBitStorageNew(MethodModel mm) {
        CodeModel code = mm.code().orElse(null);
        if (code == null) return null;
        int idx = 0;
        int pendingNew = -1;
        boolean sawDup = false;
        int[] found = null;
        for (CodeElement el : code) {
            if (el instanceof LabelTarget) {
                if (pendingNew >= 0) return null;
                continue;
            }
            if (!(el instanceof Instruction insn)) continue;
            int cur = idx++;
            if (pendingNew >= 0) {
                if (!sawDup) {
                    if (insn.opcode() != Opcode.DUP) return null;
                    sawDup = true;
                    continue;
                }
                if (insn instanceof BranchInstruction) return null;
                if (insn instanceof NewObjectInstruction nw
                    && CLS_ZERO_BIT_STORAGE.equals(nw.className().asInternalName())) {
                    return null;
                }
                if (insn instanceof InvokeInstruction inv
                    && inv.opcode() == Opcode.INVOKESPECIAL
                    && CLS_ZERO_BIT_STORAGE.equals(inv.owner().asInternalName())
                    && "<init>".equals(inv.name().stringValue())
                    && "(I)V".equals(inv.type().stringValue())) {
                    if (found != null) return null;
                    found = new int[] { pendingNew, cur };
                    pendingNew = -1;
                    sawDup = false;
                }
            } else if (insn instanceof NewObjectInstruction nw
                && CLS_ZERO_BIT_STORAGE.equals(nw.className().asInternalName())) {
                pendingNew = cur;
                sawDup = false;
            }
        }
        return pendingNew >= 0 ? null : found;
    }

    private static byte[] patchColdChunkAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, COLD_CHUNK_BRIDGE_INTERNAL)) {
            return null;
        }
        require(
            hasInstanceField(model, "sections", CD_LEVEL_CHUNK_SECTION_ARR.descriptorString()),
            CLS_CHUNK_ACCESS,
            "instance field sections");
        require(
            hasMethod(model, "getSections", MTD_GET_SECTIONS.descriptorString(), false),
            CLS_CHUNK_ACCESS,
            "getSections");
        require(
            hasMethod(model, "getHighestFilledSectionIndex", "()I", false),
            CLS_CHUNK_ACCESS,
            "getHighestFilledSectionIndex");
        require(
            hasMethod(model, "isYSpaceEmpty", "(II)Z", false),
            CLS_CHUNK_ACCESS,
            "isYSpaceEmpty");

        List<ClassFileHooker.FieldSpec> fields = List.of(
            new ClassFileHooker.FieldSpec(
                ClassFile.ACC_PRIVATE | ClassFile.ACC_SYNTHETIC | ClassFile.ACC_VOLATILE,
                "marrow$coldSpill",
                ConstantDescs.CD_Object.descriptorString()
            )
        );
        List<MethodSpec> bridgeMethods = List.of(
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$getSectionsRaw", "()Ljava/lang/Object;", cb -> {
                cb.aload(0);
                cb.getfield(CD_CHUNK_ACCESS, "sections", CD_LEVEL_CHUNK_SECTION_ARR);
                cb.areturn();
            }),
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$setSectionsRaw", "(Ljava/lang/Object;)V", cb -> {
                cb.aload(0);
                cb.aload(1);
                cb.checkcast(CD_LEVEL_CHUNK_SECTION_ARR);
                cb.putfield(CD_CHUNK_ACCESS, "sections", CD_LEVEL_CHUNK_SECTION_ARR);
                cb.return_();
            }),
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$getColdSpill", "()Ljava/lang/Object;", cb -> {
                cb.aload(0);
                cb.getfield(CD_CHUNK_ACCESS, "marrow$coldSpill", ConstantDescs.CD_Object);
                cb.areturn();
            }),
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$setColdSpill", "(Ljava/lang/Object;)V", cb -> {
                cb.aload(0);
                cb.aload(1);
                cb.putfield(CD_CHUNK_ACCESS, "marrow$coldSpill", ConstantDescs.CD_Object);
                cb.return_();
            })
        );
        byte[] withBridge = ClassFileHooker.apply(
            classBytes,
            List.of(),
            fields,
            List.of(COLD_CHUNK_BRIDGE_INTERNAL),
            bridgeMethods,
            ClassFileHooker.offlineResolver(resolver));
        ClassModel bridged = cf.parse(withBridge != null ? withBridge : classBytes);

        return cf.transformClass(bridged, (cb, elem) -> {
            if (elem instanceof FieldModel fm && "sections".equals(fm.fieldName().stringValue())) {
                int newFlags = (fm.flags().flagsMask() & ~ClassFile.ACC_FINAL) | ClassFile.ACC_VOLATILE;
                cb.withField(fm.fieldName(), fm.fieldType(), fb -> {
                    fb.withFlags(newFlags);
                    for (var fe : fm) {
                        if (!(fe instanceof java.lang.classfile.AccessFlags)) {
                            fb.with(fe);
                        }
                    }
                });
                return;
            }
            if (elem instanceof MethodModel mm) {
                String mname = mm.methodName().stringValue();
                String mdesc = mm.methodType().stringValue();
                if ("getSections".equals(mname) && MTD_GET_SECTIONS.descriptorString().equals(mdesc)) {
                    cb.withMethodBody(mname, mm.methodTypeSymbol(), mm.flags().flagsMask(), code -> {
                        Label ok = code.newLabel();
                        code.aload(0);
                        code.getfield(CD_CHUNK_ACCESS, "sections", CD_LEVEL_CHUNK_SECTION_ARR);
                        code.dup();
                        code.ifnonnull(ok);
                        code.pop();
                        code.aload(0);
                        code.invokestatic(CD_COLD_STORE, "faultIn", MTD_FAULT_IN);
                        code.labelBinding(ok);
                        code.areturn();
                    });
                    return;
                }
                if ("getHighestFilledSectionIndex".equals(mname) && "()I".equals(mdesc)) {
                    cb.transformMethod(mm, coldRead("highestFilledSectionIndex", MTD_HIGHEST_FILLED));
                    return;
                }
                if ("isYSpaceEmpty".equals(mname) && "(II)Z".equals(mdesc)) {
                    cb.transformMethod(mm, coldRead("isYSpaceEmpty", MTD_IS_Y_EMPTY));
                    return;
                }
                if (rewriteSectionReads(mname)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode(
                        rewriteGetSectionsField("collectBiomesInPalette".equals(mname))));
                    return;
                }
            }
            cb.with(elem);
        });
    }

    // ChunkMap calls setLoaded(false), save, then ServerLevel.unload. Release only at the last step.
    private static byte[] patchServerUnload(byte[] bytes, ClassHierarchyResolver resolver) {
        String desc = "(Lnet/minecraft/world/level/chunk/LevelChunk;)V";
        ClassModel model = ClassFile.of().parse(bytes);
        if (methodInvokes(model, "unload", desc, COLD_STORE, "onUnload")) return null;
        require(hasMethod(model, "unload", desc, false), Mc264Hooks.CLS_SERVER_LEVEL, "unload");
        return ClassFileHooker.apply(bytes, List.of(Hook.tail("unload", desc, COLD_STORE, "onUnload", desc,
            ClassFileHooker.Arg.aload(1))), List.of(), ClassFileHooker.offlineResolver(resolver));
    }

    private static byte[] patchLevelChunk(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        String getBlockDesc =
            "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;";
        String getFluidDesc = "(III)Lnet/minecraft/world/level/material/FluidState;";
        if (methodInvokes(model, "getBlockState", getBlockDesc, COLD_STORE, "getBlockState")) {
            return null;
        }
        require(hasMethod(model, "getBlockState", getBlockDesc, false), CLS_LEVEL_CHUNK, "getBlockState");
        require(hasMethod(model, "getFluidState", getFluidDesc, false), CLS_LEVEL_CHUNK, "getFluidState");

        byte[] marked = ClassFileHooker.apply(classBytes, List.of(), List.of(),
            List.of(ColdLevelBridge.class.getName().replace('.', '/')), List.of(),
            ClassFileHooker.offlineResolver(resolver));
        return cf.transformClass(cf.parse(marked != null ? marked : classBytes), (cb, elem) -> {
            if (elem instanceof MethodModel mm) {
                String mname = mm.methodName().stringValue();
                String mdesc = mm.methodType().stringValue();
                if ("getBlockState".equals(mname) && getBlockDesc.equals(mdesc)) {
                    cb.transformMethod(mm, coldRead(mname, MTD_GET_BLOCK_STATE_COLD));
                    return;
                }
                if ("getFluidState".equals(mname) && getFluidDesc.equals(mdesc)) {
                    cb.transformMethod(mm, coldRead(mname, MTD_GET_FLUID_STATE_COLD));
                    return;
                }
                if (rewriteSectionReads(mname)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode(rewriteGetSectionsField(false)));
                    return;
                }
            }
            cb.with(elem);
        });
    }

    private static boolean rewriteSectionReads(String name) {
        return !name.startsWith("marrow$") && !name.equals("<init>") && !name.equals("getSections");
    }

    private static MethodTransform coldRead(String name, MethodTypeDesc type) {
        return MethodTransform.transformingCode(new CodeTransform() {
            private final CodeTransform reads = rewriteGetSectionsField(false);

            @Override
            public void atStart(CodeBuilder code) {
                Label warm = code.newLabel();
                code.aload(0);
                code.invokevirtual(CD_CHUNK_ACCESS, "marrow$getSectionsRaw", MethodTypeDesc.of(ConstantDescs.CD_Object));
                code.ifnonnull(warm);
                for (int i = 0; i < type.parameterCount(); i++) {
                    if (type.parameterType(i).isPrimitive()) code.iload(i);
                    else code.aload(i);
                }
                code.invokestatic(CD_COLD_STORE, name, type);
                if (type.returnType().isPrimitive()) code.ireturn();
                else code.areturn();
                code.labelBinding(warm);
            }

            @Override
            public void accept(CodeBuilder code, CodeElement element) {
                // A spill can start between the warm check and the original field read.
                reads.accept(code, element);
            }
        });
    }

    private static CodeTransform rewriteGetSectionsField(boolean biomeScan) {
        return (code, el) -> {
            if (el instanceof FieldInstruction fi
                    && fi.opcode() == Opcode.GETFIELD
                    && "sections".equals(fi.name().stringValue())
                    && CD_LEVEL_CHUNK_SECTION_ARR.descriptorString().equals(fi.type().stringValue())) {
                if (biomeScan) {
                    // An imposter owns an empty array. Only null should dispatch to getSections.
                    Label present = code.newLabel();
                    code.invokevirtual(CD_CHUNK_ACCESS, "marrow$getSectionsRaw", MethodTypeDesc.of(ConstantDescs.CD_Object))
                        .checkcast(CD_LEVEL_CHUNK_SECTION_ARR).dup().ifnonnull(present).pop().aload(0)
                        .invokevirtual(CD_CHUNK_ACCESS, "getSections", MTD_GET_SECTIONS).labelBinding(present);
                } else {
                    code.invokevirtual(CD_CHUNK_ACCESS, "getSections", MTD_GET_SECTIONS);
                }
                return;
            }
            code.with(el);
        };
    }

    private static byte[] patchLevelChunkSection(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, SECTION_BRIDGE_INTERNAL)) {
            return null;
        }
        require(model.fields().stream().filter(f -> (f.flags().flagsMask() & ClassFile.ACC_STATIC) == 0).count() == 6,
            CLS_LEVEL_CHUNK_SECTION, "six section fields");
        require(hasInstanceField(model, "states", CD_PALETTED_CONTAINER.descriptorString()),
            CLS_LEVEL_CHUNK_SECTION, "states");
        require(hasInstanceField(model, "biomes", CD_PALETTED_CONTAINER_RO.descriptorString()),
            CLS_LEVEL_CHUNK_SECTION, "biomes");
        require(hasInstanceField(model, "nonEmptyBlockCount", "S"), CLS_LEVEL_CHUNK_SECTION, "nonEmptyBlockCount");
        require(hasInstanceField(model, "fluidCount", "S"), CLS_LEVEL_CHUNK_SECTION, "fluidCount");
        require(hasInstanceField(model, "tickingBlockCount", "S"), CLS_LEVEL_CHUNK_SECTION, "tickingBlockCount");
        require(hasInstanceField(model, "tickingFluidCount", "S"), CLS_LEVEL_CHUNK_SECTION, "tickingFluidCount");

        List<MethodSpec> bridgeMethods = List.of(
            new MethodSpec(
                ClassFile.ACC_PRIVATE | ClassFile.ACC_SYNTHETIC,
                ConstantDescs.INIT_NAME,
                MTD_SECTION_INIT_RAW.descriptorString(),
                cb -> {
                    cb.aload(0);
                    cb.invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void);
                    cb.aload(0);
                    cb.aload(1);
                    cb.putfield(CD_LEVEL_CHUNK_SECTION, "states", CD_PALETTED_CONTAINER);
                    cb.aload(0);
                    cb.aload(2);
                    cb.putfield(CD_LEVEL_CHUNK_SECTION, "biomes", CD_PALETTED_CONTAINER_RO);
                    cb.aload(0);
                    cb.iload(3);
                    cb.putfield(CD_LEVEL_CHUNK_SECTION, "nonEmptyBlockCount", ConstantDescs.CD_short);
                    cb.aload(0);
                    cb.iload(4);
                    cb.putfield(CD_LEVEL_CHUNK_SECTION, "fluidCount", ConstantDescs.CD_short);
                    cb.aload(0);
                    cb.iload(5);
                    cb.putfield(CD_LEVEL_CHUNK_SECTION, "tickingBlockCount", ConstantDescs.CD_short);
                    cb.aload(0);
                    cb.iload(6);
                    cb.putfield(CD_LEVEL_CHUNK_SECTION, "tickingFluidCount", ConstantDescs.CD_short);
                    cb.return_();
                }
            ),
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$readCounts", "([S)V", cb -> {
                cb.aload(1);
                cb.iconst_0();
                cb.aload(0);
                cb.getfield(CD_LEVEL_CHUNK_SECTION, "nonEmptyBlockCount", ConstantDescs.CD_short);
                cb.sastore();
                cb.aload(1);
                cb.iconst_1();
                cb.aload(0);
                cb.getfield(CD_LEVEL_CHUNK_SECTION, "fluidCount", ConstantDescs.CD_short);
                cb.sastore();
                cb.aload(1);
                cb.iconst_2();
                cb.aload(0);
                cb.getfield(CD_LEVEL_CHUNK_SECTION, "tickingBlockCount", ConstantDescs.CD_short);
                cb.sastore();
                cb.aload(1);
                cb.iconst_3();
                cb.aload(0);
                cb.getfield(CD_LEVEL_CHUNK_SECTION, "tickingFluidCount", ConstantDescs.CD_short);
                cb.sastore();
                cb.return_();
            }),
            new MethodSpec(
                ACC_PUBLIC_SYNTHETIC,
                "marrow$createSection",
                "(Ljava/lang/Object;Ljava/lang/Object;SSSS)Ljava/lang/Object;",
                cb -> {
                    cb.new_(CD_LEVEL_CHUNK_SECTION);
                    cb.dup();
                    cb.aload(1);
                    cb.checkcast(CD_PALETTED_CONTAINER);
                    cb.aload(2);
                    cb.checkcast(CD_PALETTED_CONTAINER_RO);
                    cb.iload(3);
                    cb.iload(4);
                    cb.iload(5);
                    cb.iload(6);
                    cb.invokespecial(CD_LEVEL_CHUNK_SECTION, ConstantDescs.INIT_NAME, MTD_SECTION_INIT_RAW);
                    cb.areturn();
                }
            )
        );
        return ClassFileHooker.apply(
            classBytes,
            List.of(),
            List.of(),
            List.of(SECTION_BRIDGE_INTERNAL),
            bridgeMethods,
            ClassFileHooker.offlineResolver(resolver));
    }

    private static byte[] patchSerializableChunkData(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        String copyOfDesc =
            "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;)"
                + "Lnet/minecraft/world/level/chunk/storage/SerializableChunkData;";
        if (methodInvokes(model, "copyOf", copyOfDesc, COLD_STORE, "sectionsSnapshotForSave")) {
            return null;
        }
        require(hasMethod(model, "copyOf", copyOfDesc, true), CLS_SERIALIZABLE_CHUNK_DATA, "static copyOf");
        require(methodInvokes(model, "copyOf", copyOfDesc, CLS_CHUNK_ACCESS, "getSections"),
            CLS_SERIALIZABLE_CHUNK_DATA, "copyOf section snapshot");
        return cf.transformClass(model, ClassTransform.transformingMethods(
            mm -> "copyOf".equals(mm.methodName().stringValue())
                && copyOfDesc.equals(mm.methodType().stringValue()),
            MethodTransform.transformingCode((code, el) -> {
                if (el instanceof InvokeInstruction inv
                        && inv.opcode() == Opcode.INVOKEVIRTUAL
                        && CLS_CHUNK_ACCESS.equals(inv.owner().asInternalName())
                        && "getSections".equals(inv.name().stringValue())
                        && MTD_GET_SECTIONS.descriptorString().equals(inv.type().stringValue())) {
                    code.invokestatic(CD_COLD_STORE, "sectionsSnapshotForSave", MTD_FAULT_IN);
                    return;
                }
                code.with(el);
            })
        ));
    }

    private static byte[] patchHeightmap(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, HEIGHTMAP_BRIDGE_INTERNAL)) {
            return null;
        }
        require(
            hasInstanceField(model, "isOpaque", "Ljava/util/function/Predicate;"),
            CLS_HEIGHTMAP,
            "instance field isOpaque");
        require(
            hasMethod(model, "setHeight", "(III)V", false),
            CLS_HEIGHTMAP,
            "setHeight(III)V");
        require(
            hasMethod(model, METHOD_PRIME_HEIGHTMAPS, DESC_PRIME_HEIGHTMAPS, true),
            CLS_HEIGHTMAP,
            "static " + METHOD_PRIME_HEIGHTMAPS + DESC_PRIME_HEIGHTMAPS);

        List<MethodSpec> bridgeMethods = List.of(
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$isOpaque", "()Ljava/lang/Object;", cb -> {
                cb.aload(0);
                cb.getfield(CD_HEIGHTMAP, "isOpaque", CD_PREDICATE);
                cb.areturn();
            }),
            new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$setHeight", "(III)V", cb -> {
                cb.aload(0);
                cb.iload(1);
                cb.iload(2);
                cb.iload(3);
                cb.invokevirtual(CD_HEIGHTMAP, "setHeight", MTD_SET_HEIGHT);
                cb.return_();
            })
        );
        byte[] withBridge = ClassFileHooker.apply(
            classBytes,
            List.of(),
            List.of(),
            List.of(HEIGHTMAP_BRIDGE_INTERNAL),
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
                cb.invokestatic(CD_RUNTIME, "tryPrimeHeightmaps", MTD_TRY_PRIME_HEIGHTMAPS);
                cb.ifeq(skip);
                cb.return_();
                cb.labelBinding(skip);
            }

            @Override
            public void accept(CodeBuilder cb, CodeElement el) {
                cb.with(el);
            }
        };
        return cf.transformClass(bridged, ClassTransform.transformingMethods(
            mm -> METHOD_PRIME_HEIGHTMAPS.equals(mm.methodName().stringValue())
                && DESC_PRIME_HEIGHTMAPS.equals(mm.methodType().stringValue()),
            MethodTransform.transformingCode(head)));
    }

    private static byte[] patchParameterList(byte[] bytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(bytes);
        if (methodInvokes(model, FIND, FIND_DESC, RUNTIME, "tryFindClimate")) {
            return null;
        }
        require(hasInstanceField(model, "index", CD_RTREE.descriptorString()), CLS_CLIMATE_PARAMETER_LIST, "index");
        require(hasMethod(model, FIND, FIND_DESC, false), CLS_CLIMATE_PARAMETER_LIST, FIND + FIND_DESC);
        CodeTransform head = new CodeTransform() {
            @Override
            public void atStart(CodeBuilder cb) {
                Label skip = cb.newLabel();
                Label miss = cb.newLabel();
                cb.getstatic(CD_STATE, "worldgenAccel", ConstantDescs.CD_boolean).ifeq(skip);
                cb.aload(0).getfield(ClassDesc.ofInternalName(CLS_CLIMATE_PARAMETER_LIST), "index", CD_RTREE);
                cb.aload(1).invokestatic(CD_RUNTIME, "tryFindClimate", MTD_FIND);
                cb.dup().getstatic(CD_RUNTIME, "CLIMATE_MISS", ConstantDescs.CD_Object);
                cb.if_acmpeq(miss).areturn();
                cb.labelBinding(miss).pop().labelBinding(skip);
            }

            @Override
            public void accept(CodeBuilder cb, CodeElement el) {
                cb.with(el);
            }
        };
        return cf.transformClass(model, ClassTransform.transformingMethods(
            mm -> FIND.equals(mm.methodName().stringValue()) && FIND_DESC.equals(mm.methodType().stringValue()),
            MethodTransform.transformingCode(head)));
    }

    private static MethodSpec getter(ClassModel model, String field, ClassDesc type, ClassDesc result) {
        String name = model.thisClass().asInternalName();
        require(hasInstanceField(model, field, type.descriptorString()), name, field);
        return new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$" + field, "()" + result.descriptorString(),
            cb -> cb.aload(0).getfield(ClassDesc.ofInternalName(name), field, type).areturn());
    }

    private static byte[] patchTreeBridge(String name, byte[] bytes, ClassHierarchyResolver resolver) {
        ClassModel model = ClassFile.of().parse(bytes);
        String bridge = "com/marrow/hostcore/Mc264WorldgenAccelHooks$" + switch (name) {
            case CLS_CLIMATE_RTREE -> "RTreeBridge";
            case CLS_CLIMATE_RTREE_NODE -> "RTreeNodeBridge";
            case CLS_CLIMATE_RTREE_SUBTREE -> "RTreeSubTreeBridge";
            default -> "RTreeLeafBridge";
        };
        if (hasInterface(model, bridge)) {
            return null;
        }
        ClassDesc node = ClassDesc.ofInternalName(CLS_CLIMATE_RTREE_NODE);
        ClassDesc object = ConstantDescs.CD_Object;
        ClassDesc local = ClassDesc.ofInternalName("java/lang/ThreadLocal");
        ClassDesc leaf = ClassDesc.ofInternalName(CLS_CLIMATE_RTREE_LEAF);
        int flags = ClassFile.ACC_PRIVATE | ClassFile.ACC_SYNTHETIC;
        List<ClassFileHooker.FieldSpec> fields = List.of();
        List<MethodSpec> methods;
        switch (name) {
            case CLS_CLIMATE_RTREE -> {
                fields = List.of(new ClassFileHooker.FieldSpec(flags | ClassFile.ACC_VOLATILE,
                    "marrow$flat", object.descriptorString()));
                methods = List.of(
                    getter(model, "root", node, object),
                    getter(model, "lastResult", local, local),
                    new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$getFlat", "()Ljava/lang/Object;",
                        cb -> cb.aload(0).getfield(CD_RTREE, "marrow$flat", object).areturn()),
                    new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$setFlat", "(Ljava/lang/Object;)V",
                        cb -> cb.aload(0).aload(1).putfield(CD_RTREE, "marrow$flat", object).return_()));
            }
            case CLS_CLIMATE_RTREE_NODE -> methods = List.of(getter(model, "parameterSpace",
                ClassDesc.ofInternalName(CLIMATE + "Parameter").arrayType(), object.arrayType()));
            case CLS_CLIMATE_RTREE_SUBTREE -> methods = List.of(
                getter(model, "children", node.arrayType(), object.arrayType()));
            default -> {
                // Store index + 1 so the JVM default zero decodes to an unassigned index.
                fields = List.of(new ClassFileHooker.FieldSpec(flags, "marrow$leafIdx", "I"));
                methods = List.of(
                    getter(model, "value", object, object),
                    new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$getLeafIdx", "()I",
                        cb -> cb.aload(0).getfield(leaf, "marrow$leafIdx", ConstantDescs.CD_int)
                            .iconst_1().isub().ireturn()),
                    new MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$setLeafIdx", "(I)V",
                        cb -> cb.aload(0).iload(1).iconst_1().iadd()
                            .putfield(leaf, "marrow$leafIdx", ConstantDescs.CD_int).return_()));
            }
        }
        return ClassFileHooker.apply(bytes, List.of(), fields, List.of(bridge), methods,
            ClassFileHooker.offlineResolver(resolver));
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
