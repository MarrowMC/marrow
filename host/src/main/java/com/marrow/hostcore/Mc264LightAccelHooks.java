package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Arg;
import com.marrow.hostcore.ClassFileHooker.Hook;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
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
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Optional, default-off JDK 25 {@link ClassFileHooker} patch set for Minecraft {@code 26.4.1}
 * lighting tick acceleration.
 *
 * <p>Kept separate from {@link Mc264Hooks} and references zero Minecraft or LWJGL types so
 * {@link HostCoreAgent} can eagerly initialize it before registering its transformer. Targets both
 * client (integrated server) and dedicated server sides. BlockLightEngine also receives the
 * block extras redirects from {@link Mc264Hooks}.
 * Runtime hooks are inactive on bare Marrow until {@code LightAccelState.lightAccel} is enabled
 * ({@code -Dmarrow.accel.light=true} or {@code -Dmarrow.accel.force=true}).
 */
public final class Mc264LightAccelHooks {

    public static final String STATE = "com/marrow/mc264/LightAccelState";
    public static final String RUNTIME = "com/marrow/mc264/LightAccelRuntime";

    public static final String CLS_CHUNK_SKY_LIGHT_SOURCES =
        "net/minecraft/world/level/lighting/ChunkSkyLightSources";
    public static final String CLS_THREADED_LIGHT_ENGINE =
        "net/minecraft/server/level/ThreadedLevelLightEngine";
    public static final String CLS_DATA_LAYER_STORAGE_MAP =
        "net/minecraft/world/level/lighting/DataLayerStorageMap";
    public static final String CLS_BLOCK_STORAGE_MAP =
        "net/minecraft/world/level/lighting/BlockLightSectionStorage$BlockDataLayerStorageMap";
    public static final String CLS_BLOCK_LIGHT_ENGINE =
        "net/minecraft/world/level/lighting/BlockLightEngine";
    public static final String CLS_SKY_LIGHT_ENGINE =
        "net/minecraft/world/level/lighting/SkyLightEngine";
    public static final String CLS_SKY_STORAGE_MAP =
        "net/minecraft/world/level/lighting/SkyLightSectionStorage$SkyDataLayerStorageMap";
    public static final String CLS_SKY_SECTION_STORAGE =
        "net/minecraft/world/level/lighting/SkyLightSectionStorage";
    public static final String CLS_LAYER_SECTION_STORAGE =
        "net/minecraft/world/level/lighting/LayerLightSectionStorage";
    public static final String CLS_LIGHT_ENGINE =
        "net/minecraft/world/level/lighting/LightEngine";

    public static final String STATE_HOLDER_INTERNAL =
        "com/marrow/hostcore/Mc264LightAccelHooks$LightStateHolder";
    public static final String COW_HOLDER_INTERNAL =
        "com/marrow/hostcore/Mc264LightAccelHooks$CowStateHolder";
    public static final String BLOCK_MAP_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264LightAccelHooks$BlockStorageMapBridge";
    public static final String SKY_MAP_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264LightAccelHooks$SkyStorageMapBridge";
    public static final String STORAGE_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264LightAccelHooks$LightStorageBridge";
    public static final String ENGINE_BRIDGE_INTERNAL =
        "com/marrow/hostcore/Mc264LightAccelHooks$LightEngineBridge";

    /**
     * Synthetic bridge and per-instance state slot injected onto {@code ThreadedLevelLightEngine}
     * so {@code LightAccelRuntime} operates with zero global maps (no {@code ServerLevel} leaks)
     * and zero reflection, {@code MethodHandle}, or {@code VarHandle} lookups.
     */
    public interface LightStateHolder {
        Object marrow$getLightState();

        void marrow$setLightState(Object state);

        Object marrow$lightTasks();

        void marrow$addPreUpdateTask(int cx, int cz, Runnable task);

        default void marrow$addPostUpdateTask(int cx, int cz, Runnable task) {
            throw new IllegalStateException("Light residency hooks are disabled");
        }

        int marrow$superRunLightUpdates();

        void marrow$superCheckBlock(Object blockPos);
    }

    /** Dedicated single-implementor COW state slot injected onto {@code DataLayerStorageMap}. */
    public interface CowStateHolder {
        Object marrow$getCowState();

        void marrow$setCowState(Object state);
    }

    /** Synthetic copy-constructor bridge injected onto {@code BlockDataLayerStorageMap}. */
    public interface BlockStorageMapBridge {
        Object marrow$newBlockCowCopy(Object emptyMap);
    }

    /** Synthetic field and copy-constructor bridge injected onto {@code SkyDataLayerStorageMap}. */
    public interface SkyStorageMapBridge {
        Object marrow$topSections();

        int marrow$currentLowestY();

        Object marrow$newSkyCowCopy(Object emptyMap, Object topSections, int lowestY);
    }

    /** Synthetic field and method bridge injected onto {@code LayerLightSectionStorage}. */
    public interface LightStorageBridge {
        Object marrow$updatingSectionData();

        Object marrow$changedSections();

        Object marrow$affectedSections();

        Object marrow$columnsWithSources();

        void marrow$markNewInconsistencies(Object engine);

        void marrow$swapSectionMap();

        default void marrow$publishVisibleSnapshot() {
            throw new IllegalStateException("Light residency hooks are disabled");
        }
    }

    /** Synthetic scratch slot and field/method bridge injected onto {@code LightEngine}. */
    public interface LightEngineBridge {
        Object marrow$getEngineScratch();

        void marrow$setEngineScratch(Object scratch);

        Object marrow$chunkSource();

        Object marrow$storage();

        Object marrow$blockNodesToCheck();

        Object marrow$decreaseQueue();

        Object marrow$increaseQueue();

        void marrow$clearChunkCache();
    }

    private static final String FIELD_LIGHT_STATE = "marrow$lightState";
    private static final String FIELD_COW_STATE = "marrow$cowState";
    private static final String FIELD_ENGINE_SCRATCH = "marrow$engineScratch";

    private static final ClassDesc CD_RUNTIME = ClassDesc.ofInternalName(RUNTIME);
    private static final ClassDesc CD_STATE_HOLDER = ClassDesc.ofInternalName(STATE_HOLDER_INTERNAL);
    private static final ClassDesc CD_COW_HOLDER = ClassDesc.ofInternalName(COW_HOLDER_INTERNAL);
    private static final ClassDesc CD_BLOCK_MAP_BRIDGE = ClassDesc.ofInternalName(BLOCK_MAP_BRIDGE_INTERNAL);
    private static final ClassDesc CD_SKY_MAP_BRIDGE = ClassDesc.ofInternalName(SKY_MAP_BRIDGE_INTERNAL);
    private static final ClassDesc CD_STORAGE_BRIDGE = ClassDesc.ofInternalName(STORAGE_BRIDGE_INTERNAL);
    private static final ClassDesc CD_ENGINE_BRIDGE = ClassDesc.ofInternalName(ENGINE_BRIDGE_INTERNAL);
    private static final ClassDesc CD_OBJECT_LIST =
        ClassDesc.ofInternalName("it/unimi/dsi/fastutil/objects/ObjectList");
    private static final ClassDesc CD_LONG2OBJ =
        ClassDesc.ofInternalName("it/unimi/dsi/fastutil/longs/Long2ObjectOpenHashMap");
    private static final ClassDesc CD_LONG2INT =
        ClassDesc.ofInternalName("it/unimi/dsi/fastutil/longs/Long2IntOpenHashMap");
    private static final ClassDesc CD_LONG_SET =
        ClassDesc.ofInternalName("it/unimi/dsi/fastutil/longs/LongSet");
    private static final ClassDesc CD_LONG_HASH_SET =
        ClassDesc.ofInternalName("it/unimi/dsi/fastutil/longs/LongOpenHashSet");
    private static final ClassDesc CD_LONG_FIFO =
        ClassDesc.ofInternalName("it/unimi/dsi/fastutil/longs/LongArrayFIFOQueue");
    private static final ClassDesc CD_TASK_TYPE =
        ClassDesc.ofInternalName("net/minecraft/server/level/ThreadedLevelLightEngine$TaskType");
    private static final ClassDesc CD_LEVEL_LIGHT_ENGINE =
        ClassDesc.ofInternalName("net/minecraft/world/level/lighting/LevelLightEngine");
    private static final ClassDesc CD_LIGHT_CHUNK_GETTER =
        ClassDesc.ofInternalName("net/minecraft/world/level/chunk/LightChunkGetter");
    private static final ClassDesc CD_DLSM = ClassDesc.ofInternalName(CLS_DATA_LAYER_STORAGE_MAP);
    private static final ClassDesc CD_LLSS = ClassDesc.ofInternalName(CLS_LAYER_SECTION_STORAGE);
    private static final ClassDesc CD_LIGHT_ENGINE = ClassDesc.ofInternalName(CLS_LIGHT_ENGINE);
    private static final ClassDesc CD_BLOCK_POS = ClassDesc.ofInternalName("net/minecraft/core/BlockPos");
    private static final ClassDesc CD_RUNNABLE = ClassDesc.ofInternalName("java/lang/Runnable");

    private static final String D_BLOCK_GETTER = "Lnet/minecraft/world/level/BlockGetter;";
    private static final String D_BLOCK_POS = "Lnet/minecraft/core/BlockPos;";
    private static final String D_BLOCK_STATE = "Lnet/minecraft/world/level/block/state/BlockState;";
    private static final String D_CHUNK_POS = "Lnet/minecraft/world/level/ChunkPos;";
    private static final String D_SECTION_POS = "Lnet/minecraft/core/SectionPos;";
    private static final String D_CHUNK_ACCESS = "Lnet/minecraft/world/level/chunk/ChunkAccess;";
    private static final String D_LIGHT_LAYER = "Lnet/minecraft/world/level/LightLayer;";
    private static final String D_DATA_LAYER = "Lnet/minecraft/world/level/chunk/DataLayer;";
    private static final String D_LONG2OBJ = "Lit/unimi/dsi/fastutil/longs/Long2ObjectOpenHashMap;";
    private static final String D_TLLE = "L" + CLS_THREADED_LIGHT_ENGINE + ";";
    private static final String D_DLSM = "L" + CLS_DATA_LAYER_STORAGE_MAP + ";";
    private static final String D_SKY_STORAGE = "L" + CLS_SKY_SECTION_STORAGE + ";";
    private static final String D_LIGHT_ENGINE = "L" + CLS_LIGHT_ENGINE + ";";

    private static final String DESC_FIND_LOWEST_BELOW =
        "(" + D_BLOCK_GETTER + D_BLOCK_POS + D_BLOCK_STATE + ")I";
    private static final String D_TASK_TYPE = CD_TASK_TYPE.descriptorString();
    private static final String DESC_FLUSH = "(" + D_TLLE + ")V";

    private static final Map<String, List<Hook>> HOOKS = Map.of(
        CLS_THREADED_LIGHT_ENGINE, List.of(
            Hook.headVeto("checkBlock", "(" + D_BLOCK_POS + ")V",
                RUNTIME, "onThreadedCheckBlock", "(" + D_TLLE + D_BLOCK_POS + ")Z",
                Arg.THIS, Arg.aload(1)),
            Hook.tail("lambda$addTask$0", "(" + D_TASK_TYPE + "Ljava/lang/Runnable;)V",
                RUNTIME, "onThreadedTaskQueued", "(" + D_TLLE + "Ljava/lang/Enum;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail("lambda$tryScheduleUpdate$0", "()V",
                RUNTIME, "onThreadedScheduledUpdateDone", DESC_FLUSH, Arg.THIS),
            Hook.head("tryScheduleUpdate", "()V",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.headVeto("runUpdate", "()V",
                RUNTIME, "onThreadedRunUpdate", "(" + D_TLLE + ")Z",
                Arg.THIS),
            Hook.head("updateChunkStatus", "(" + D_CHUNK_POS + ")V",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.head("updateSectionStatus", "(" + D_SECTION_POS + "Z)V",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.head("propagateLightSources", "(" + D_CHUNK_POS + ")V",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.head("setLightEnabled", "(" + D_CHUNK_POS + "Z)V",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.head("queueSectionData", "(" + D_LIGHT_LAYER + D_SECTION_POS + D_DATA_LAYER + ")V",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.head("retainData", "(" + D_CHUNK_POS + "Z)V",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.head("initializeLight", "(" + D_CHUNK_ACCESS + "Z)Ljava/util/concurrent/CompletableFuture;",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.head("lightChunk", "(" + D_CHUNK_ACCESS + "Z)Ljava/util/concurrent/CompletableFuture;",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.head("waitForPendingTasks", "(II)Ljava/util/concurrent/CompletableFuture;",
                RUNTIME, "onThreadedFlush", DESC_FLUSH,
                Arg.THIS),
            Hook.head("close", "()V",
                RUNTIME, "onThreadedClose", DESC_FLUSH,
                Arg.THIS)
        )
    );

    private static final Set<String> ALL_TARGETS = Set.of(
        CLS_CHUNK_SKY_LIGHT_SOURCES,
        CLS_THREADED_LIGHT_ENGINE,
        CLS_DATA_LAYER_STORAGE_MAP,
        CLS_BLOCK_STORAGE_MAP,
        CLS_SKY_LIGHT_ENGINE,
        CLS_BLOCK_LIGHT_ENGINE,
        CLS_SKY_STORAGE_MAP,
        CLS_SKY_SECTION_STORAGE,
        CLS_LAYER_SECTION_STORAGE,
        CLS_LIGHT_ENGINE
    );

    private Mc264LightAccelHooks() {}

    /** Returns the immutable set of internal class names targeted on both client and dedicated server. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return ALL_TARGETS;
    }

    /** Returns {@code true} when {@code internalName} is patched by this hook set. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return internalName != null && ALL_TARGETS.contains(internalName);
    }

    /** Returns the declarative {@link Hook} entries for {@code internalName}. */
    public static List<Hook> hooksFor(String internalName, boolean dedicatedServer) {
        if (internalName == null) {
            return List.of();
        }
        return HOOKS.getOrDefault(internalName, List.of());
    }

    /**
     * Idempotently patches a single Minecraft {@code 26.4.1} lighting classfile.
     *
     * @return patched classfile bytes, or {@code null} when {@code internalName} is not targeted,
     *         {@code classBytes} is {@code null}, or the class is already patched
     * @throws IllegalStateException if a required target method or bytecode anchor is missing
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
        ClassHierarchyResolver eff = resolver != null ? resolver : ClassFileHooker.offlineResolver(null);
        return switch (internalName) {
            case CLS_CHUNK_SKY_LIGHT_SOURCES -> patchChunkSkyLightSources(classBytes, eff);
            case CLS_THREADED_LIGHT_ENGINE -> patchThreadedLightEngine(classBytes, eff);
            case CLS_DATA_LAYER_STORAGE_MAP -> patchDataLayerStorageMap(classBytes, eff);
            case CLS_BLOCK_STORAGE_MAP -> patchBlockStorageMap(classBytes, eff);
            case CLS_BLOCK_LIGHT_ENGINE -> patchBlockLightEngine(classBytes, eff);
            case CLS_SKY_LIGHT_ENGINE -> patchSkyLightEngine(classBytes, eff);
            case CLS_SKY_STORAGE_MAP -> patchSkyStorageMap(classBytes, eff);
            case CLS_SKY_SECTION_STORAGE -> patchSkySectionStorage(classBytes, eff);
            case CLS_LAYER_SECTION_STORAGE -> patchLayerSectionStorage(classBytes, eff);
            case CLS_LIGHT_ENGINE -> patchLightEngine(classBytes, eff);
            default -> null;
        };
    }

    private static boolean hasInterface(ClassModel model, String internalName) {
        for (ClassEntry ce : model.interfaces()) {
            if (internalName.equals(ce.asInternalName())) {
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

    private static void emitInterfacesWith(ClassBuilder cb, Interfaces existing, ClassDesc extra) {
        List<ClassDesc> list = new ArrayList<>(existing.interfaces().size() + 1);
        for (ClassEntry ce : existing.interfaces()) {
            list.add(ce.asSymbol());
        }
        if (!list.contains(extra)) {
            list.add(extra);
        }
        cb.withInterfaceSymbols(list);
    }

    // This startup gate intentionally ignores the dynamic Vessel switch. Once installed,
    // write guards must keep working even when the runtime stops creating compact layers.
    static boolean residencyRequested() {
        if (PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.light"))) return false;
        for (String token : System.getProperty("marrow.accel.disable", "").split(",")) {
            switch (token.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "all", "light", "light_residency" -> { return false; }
                default -> { }
            }
        }
        return switch (PerfAccelConfig.resolveLightResidency()) {
            case "uniform", "ram", "mmap", "mmap_col" -> true;
            default -> false;
        };
    }

    private static void emitStateHolderMembers(ClassBuilder cb, ClassDesc self) {
        // Volatile so double-checked initialization in LightAccelRuntime is JMM-safe.
        cb.withField(FIELD_LIGHT_STATE, ConstantDescs.CD_Object,
            ClassFile.ACC_PRIVATE | ClassFile.ACC_VOLATILE);
        cb.withMethodBody(
            "marrow$getLightState",
            MethodTypeDesc.of(ConstantDescs.CD_Object),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.getfield(self, FIELD_LIGHT_STATE, ConstantDescs.CD_Object);
                code.areturn();
            }
        );
        cb.withMethodBody(
            "marrow$setLightState",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.aload(1);
                code.putfield(self, FIELD_LIGHT_STATE, ConstantDescs.CD_Object);
                code.return_();
            }
        );
        cb.withMethodBody(
            "marrow$lightTasks",
            MethodTypeDesc.of(ConstantDescs.CD_Object),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.getfield(self, "lightTasks", CD_OBJECT_LIST);
                code.areturn();
            }
        );
        emitUpdateTask(cb, self, "marrow$addPreUpdateTask", "PRE_UPDATE");
        if (residencyRequested()) emitUpdateTask(cb, self, "marrow$addPostUpdateTask", "POST_UPDATE");
        cb.withMethodBody(
            "marrow$superRunLightUpdates",
            MethodTypeDesc.of(ConstantDescs.CD_int),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.invokespecial(CD_LEVEL_LIGHT_ENGINE, "runLightUpdates",
                    MethodTypeDesc.of(ConstantDescs.CD_int));
                code.ireturn();
            }
        );
        cb.withMethodBody(
            "marrow$superCheckBlock",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.aload(1);
                code.checkcast(CD_BLOCK_POS);
                code.invokespecial(CD_LEVEL_LIGHT_ENGINE, "checkBlock",
                    MethodTypeDesc.of(ConstantDescs.CD_void, CD_BLOCK_POS));
                code.return_();
            }
        );
    }

    private static void emitUpdateTask(ClassBuilder cb, ClassDesc self, String name, String phase) {
        cb.withMethodBody(
            name,
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int, ConstantDescs.CD_int, CD_RUNNABLE),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.iload(1);
                code.iload(2);
                code.getstatic(CD_TASK_TYPE, phase, CD_TASK_TYPE);
                code.aload(3);
                code.invokevirtual(
                    self,
                    "addTask",
                    MethodTypeDesc.of(
                        ConstantDescs.CD_void,
                        ConstantDescs.CD_int,
                        ConstantDescs.CD_int,
                        CD_TASK_TYPE,
                        CD_RUNNABLE
                    )
                );
                code.return_();
            }
        );
    }

    private static byte[] patchBlockLightEngine(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        String name = "propagateLightSources";
        String desc = "(" + D_CHUNK_POS + ")V";
        String hook = "propagateBlockLightSources";
        if (methodInvokes(model, name, desc, RUNTIME, hook)) {
            return null;
        }
        ClassDesc self = ClassDesc.ofInternalName(CLS_BLOCK_LIGHT_ENGINE);
        MethodTypeDesc hookDesc = MethodTypeDesc.of(ConstantDescs.CD_boolean, self,
            ClassDesc.ofDescriptor(D_CHUNK_POS));
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethods(
            mm -> mm.methodName().equalsString(name) && mm.methodType().equalsString(desc),
            MethodTransform.transformingCode(new CodeTransform() {
                @Override
                public void atStart(CodeBuilder code) {
                    matched[0] = true;
                    Label vanilla = code.newLabel();
                    code.aload(0).aload(1);
                    code.invokestatic(CD_RUNTIME, hook, hookDesc);
                    code.ifeq(vanilla).return_().labelBinding(vanilla);
                }

                @Override
                public void accept(CodeBuilder code, CodeElement el) {
                    code.with(el);
                }
            })
        ));
        require(matched[0], CLS_BLOCK_LIGHT_ENGINE, name + desc);
        return out;
    }

    private static byte[] patchSkyLightEngine(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        String name = "propagateLightSources";
        String desc = "(" + D_CHUNK_POS + ")V";
        String hook = "propagateSkyLightSources";
        if (methodInvokes(model, name, desc, RUNTIME, hook)) {
            return null;
        }
        ClassDesc self = ClassDesc.ofInternalName(CLS_SKY_LIGHT_ENGINE);
        ClassDesc sources = ClassDesc.ofInternalName(CLS_CHUNK_SKY_LIGHT_SOURCES);
        require(model.fields().stream().anyMatch(f -> f.fieldName().equalsString("emptyChunkSources")
            && f.fieldTypeSymbol().equals(sources) && (f.flags().flagsMask() & ClassFile.ACC_STATIC) == 0),
            CLS_SKY_LIGHT_ENGINE, "emptyChunkSources");
        MethodTypeDesc hookDesc = MethodTypeDesc.of(ConstantDescs.CD_boolean, self,
            ClassDesc.ofDescriptor(D_CHUNK_POS), sources);
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethods(
            mm -> mm.methodName().equalsString(name) && mm.methodType().equalsString(desc),
            MethodTransform.transformingCode(new CodeTransform() {
                @Override
                public void atStart(CodeBuilder code) {
                    matched[0] = true;
                    Label vanilla = code.newLabel();
                    code.aload(0).aload(1).aload(0).getfield(self, "emptyChunkSources", sources);
                    code.invokestatic(CD_RUNTIME, hook, hookDesc);
                    code.ifeq(vanilla).return_().labelBinding(vanilla);
                }

                @Override
                public void accept(CodeBuilder code, CodeElement el) {
                    code.with(el);
                }
            })
        ));
        require(matched[0], CLS_SKY_LIGHT_ENGINE, name + desc);
        return out;
    }

    private static byte[] patchChunkSkyLightSources(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        String fillDesc = "(" + D_CHUNK_ACCESS + ")V";
        boolean below = methodInvokes(model, "findLowestSourceBelow", DESC_FIND_LOWEST_BELOW,
            RUNTIME, "findLowestSourceBelow");
        boolean fill = methodInvokes(model, "fillFrom", fillDesc, RUNTIME, "fillSkyLightSources");
        if (below && fill) return null;
        ClassDesc storage = ClassDesc.of("net.minecraft.util.BitStorage");
        require(model.fields().stream().anyMatch(f -> f.fieldName().equalsString("minY")
            && f.fieldTypeSymbol().equals(ConstantDescs.CD_int) && (f.flags().flagsMask() & ClassFile.ACC_STATIC) == 0),
            CLS_CHUNK_SKY_LIGHT_SOURCES, "minY");
        require(model.fields().stream().anyMatch(f -> f.fieldName().equalsString("heightmap")
            && f.fieldTypeSymbol().equals(storage) && (f.flags().flagsMask() & ClassFile.ACC_STATIC) == 0),
            CLS_CHUNK_SKY_LIGHT_SOURCES, "heightmap");
        ClassDesc self = ClassDesc.ofInternalName(CLS_CHUNK_SKY_LIGHT_SOURCES);
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor(
            "(I" + D_BLOCK_GETTER + D_BLOCK_POS + D_BLOCK_STATE + ")I"
        );
        boolean[] matched = { below, fill };
        MethodTransform belowTransform = MethodTransform.transformingCode(new CodeTransform() {
            @Override
            public void atStart(CodeBuilder code) {
                matched[0] = true;
                code.aload(0);
                code.getfield(self, "minY", ConstantDescs.CD_int);
                code.aload(1);
                code.aload(2);
                code.aload(3);
                code.invokestatic(CD_RUNTIME, "findLowestSourceBelow", hookDesc);
                code.dup();
                code.loadConstant(Integer.MIN_VALUE);
                Label fallthrough = code.newLabel();
                code.if_icmpeq(fallthrough);
                code.ireturn();
                code.labelBinding(fallthrough);
                code.pop();
            }

            @Override
            public void accept(CodeBuilder code, CodeElement el) {
                code.with(el);
            }
        });
        MethodTransform fillTransform = MethodTransform.transformingCode(new CodeTransform() {
            @Override
            public void atStart(CodeBuilder code) {
                matched[1] = true;
                Label vanilla = code.newLabel();
                code.aload(0).getfield(self, "minY", ConstantDescs.CD_int);
                code.aload(0).getfield(self, "heightmap", storage);
                code.aload(1).invokestatic(CD_RUNTIME, "fillSkyLightSources",
                    MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_int, storage,
                        ClassDesc.ofDescriptor(D_CHUNK_ACCESS)));
                code.ifeq(vanilla).return_().labelBinding(vanilla);
            }

            @Override
            public void accept(CodeBuilder code, CodeElement el) {
                code.with(el);
            }
        });
        byte[] out = cf.transformClass(model, (cb, element) -> {
            if (!below && element instanceof MethodModel mm && mm.methodName().equalsString("findLowestSourceBelow")
                && DESC_FIND_LOWEST_BELOW.equals(mm.methodType().stringValue())) {
                cb.transformMethod(mm, belowTransform);
            } else if (!fill && element instanceof MethodModel mm && mm.methodName().equalsString("fillFrom")
                && fillDesc.equals(mm.methodType().stringValue())) {
                cb.transformMethod(mm, fillTransform);
            } else {
                cb.with(element);
            }
        });
        require(matched[1], CLS_CHUNK_SKY_LIGHT_SOURCES, "fillFrom" + fillDesc);
        if (!matched[0]) {
            throw new IllegalStateException(
                "Mc264LightAccelHooks: missing anchor in " + CLS_CHUNK_SKY_LIGHT_SOURCES
                    + ": findLowestSourceBelow" + DESC_FIND_LOWEST_BELOW);
        }
        return out;
    }

    private static byte[] patchThreadedLightEngine(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        if (hasInterface(cf.parse(classBytes), STATE_HOLDER_INTERNAL)) {
            return null;
        }
        byte[] hooked = ClassFileHooker.apply(classBytes, HOOKS.get(CLS_THREADED_LIGHT_ENGINE), List.of(), resolver);
        ClassModel model = cf.parse(hooked);
        ClassDesc self = ClassDesc.ofInternalName(CLS_THREADED_LIGHT_ENGINE);
        boolean[] sawIfaces = { false };
        return cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_STATE_HOLDER);
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_STATE_HOLDER);
                }
                emitStateHolderMembers(cb, self);
            }
        });
    }

    private static void require(boolean cond, String cls, String detail) {
        if (!cond) {
            throw new IllegalStateException("Mc264LightAccelHooks: missing anchor in " + cls + ": " + detail);
        }
    }

    private static void emitFieldGetter(ClassBuilder cb, ClassDesc self, String methodName, String fieldName, ClassDesc fieldType) {
        cb.withMethodBody(methodName, MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
            code.aload(0);
            code.getfield(self, fieldName, fieldType);
            code.areturn();
        });
    }

    private static void emitCowHolderMembers(ClassBuilder cb, ClassDesc self) {
        cb.withField(FIELD_COW_STATE, ConstantDescs.CD_Object, ClassFile.ACC_PROTECTED | ClassFile.ACC_VOLATILE);
        emitFieldGetter(cb, self, "marrow$getCowState", FIELD_COW_STATE, ConstantDescs.CD_Object);
        cb.withMethodBody("marrow$setCowState",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.aload(1);
                code.putfield(self, FIELD_COW_STATE, ConstantDescs.CD_Object);
                code.return_();
            });
    }

    private static void emitStorageBridgeMembers(ClassBuilder cb, ClassDesc self) {
        emitFieldGetter(cb, self, "marrow$updatingSectionData", "updatingSectionData", CD_DLSM);
        emitFieldGetter(cb, self, "marrow$changedSections", "changedSections", CD_LONG_SET);
        emitFieldGetter(cb, self, "marrow$affectedSections", "sectionsAffectedByLightUpdates", CD_LONG_SET);
        emitFieldGetter(cb, self, "marrow$columnsWithSources", "columnsWithSources", CD_LONG_SET);
        cb.withMethodBody("marrow$markNewInconsistencies",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.aload(1);
                code.checkcast(CD_LIGHT_ENGINE);
                code.invokevirtual(self, "markNewInconsistencies",
                    MethodTypeDesc.of(ConstantDescs.CD_void, CD_LIGHT_ENGINE));
                code.return_();
            });
        cb.withMethodBody("marrow$swapSectionMap",
            MethodTypeDesc.of(ConstantDescs.CD_void), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.invokevirtual(self, "swapSectionMap", MethodTypeDesc.of(ConstantDescs.CD_void));
                code.return_();
            });
        if (!residencyRequested()) return;
        cb.withMethodBody("marrow$publishVisibleSnapshot",
            MethodTypeDesc.of(ConstantDescs.CD_void), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.getfield(self, "updatingSectionData", CD_DLSM);
                code.invokevirtual(CD_DLSM, "copy", MethodTypeDesc.of(CD_DLSM));
                code.astore(1);
                code.aload(1);
                code.invokevirtual(CD_DLSM, "disableCache", MethodTypeDesc.of(ConstantDescs.CD_void));
                code.aload(0);
                code.aload(1);
                code.putfield(self, "visibleSectionData", CD_DLSM);
                code.return_();
            });
    }

    private static void emitEngineBridgeMembers(ClassBuilder cb, ClassDesc self) {
        cb.withField(FIELD_ENGINE_SCRATCH, ConstantDescs.CD_Object, ClassFile.ACC_PRIVATE | ClassFile.ACC_VOLATILE);
        emitFieldGetter(cb, self, "marrow$getEngineScratch", FIELD_ENGINE_SCRATCH, ConstantDescs.CD_Object);
        cb.withMethodBody("marrow$setEngineScratch",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.aload(1);
                code.putfield(self, FIELD_ENGINE_SCRATCH, ConstantDescs.CD_Object);
                code.return_();
            });
        emitFieldGetter(cb, self, "marrow$chunkSource", "chunkSource", CD_LIGHT_CHUNK_GETTER);
        emitFieldGetter(cb, self, "marrow$storage", "storage", CD_LLSS);
        emitFieldGetter(cb, self, "marrow$blockNodesToCheck", "blockNodesToCheck", CD_LONG_HASH_SET);
        emitFieldGetter(cb, self, "marrow$decreaseQueue", "decreaseQueue", CD_LONG_FIFO);
        emitFieldGetter(cb, self, "marrow$increaseQueue", "increaseQueue", CD_LONG_FIFO);
        cb.withMethodBody("marrow$clearChunkCache",
            MethodTypeDesc.of(ConstantDescs.CD_void), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.invokevirtual(self, "clearChunkCache", MethodTypeDesc.of(ConstantDescs.CD_void));
                code.return_();
            });
    }

    private static byte[] patchDataLayerStorageMap(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, COW_HOLDER_INTERNAL)) {
            return null;
        }
        ClassDesc cdSelf = CD_DLSM;
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[6];
        MethodTypeDesc initDesc = MethodTypeDesc.ofDescriptor("(" + D_DLSM + D_LONG2OBJ + ")V");
        MethodTypeDesc getDesc = MethodTypeDesc.ofDescriptor("(" + D_LONG2OBJ + "JLjava/lang/Object;)Ljava/lang/Object;");
        MethodTypeDesc hasDesc = MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;J)Z");
        MethodTypeDesc setDesc = MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;J" + D_DATA_LAYER + ")V");
        MethodTypeDesc remDesc = MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;J)" + D_DATA_LAYER);

        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_COW_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("<init>".equals(name) && ("(" + D_LONG2OBJ + ")V").equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.aload(1);
                                code.invokestatic(CD_RUNTIME, "onDataLayerMapInit", initDesc);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("getLayer".equals(name) && ("(J)" + D_DATA_LAYER).equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof InvokeInstruction inv
                                && "it/unimi/dsi/fastutil/longs/Long2ObjectOpenHashMap".equals(inv.owner().asInternalName())
                                && "get".equals(inv.name().stringValue())
                                && "(J)Ljava/lang/Object;".equals(inv.type().stringValue())) {
                                matched[1] = true;
                                code.aload(0);
                                code.getfield(cdSelf, FIELD_COW_STATE, ConstantDescs.CD_Object);
                                code.invokestatic(CD_RUNTIME, "cowMapGet", getDesc);
                                return;
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("hasLayer".equals(name) && "(J)Z".equals(desc)) {
                        matched[2] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.getfield(cdSelf, FIELD_COW_STATE, ConstantDescs.CD_Object);
                                code.dup();
                                Label skip = code.newLabel();
                                code.ifnull(skip);
                                code.lload(1);
                                code.invokestatic(CD_RUNTIME, "cowHasLayer", hasDesc);
                                code.ireturn();
                                code.labelBinding(skip);
                                code.pop();
                            }
                            @Override public void accept(CodeBuilder code, CodeElement el) { code.with(el); }
                        }));
                        return;
                    }
                    if ("setLayer".equals(name) && ("(J" + D_DATA_LAYER + ")V").equals(desc)) {
                        matched[3] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.getfield(cdSelf, FIELD_COW_STATE, ConstantDescs.CD_Object);
                                code.dup();
                                Label skip = code.newLabel();
                                code.ifnull(skip);
                                code.lload(1);
                                code.aload(3);
                                code.invokestatic(CD_RUNTIME, "cowSetLayer", setDesc);
                                code.return_();
                                code.labelBinding(skip);
                                code.pop();
                            }
                            @Override public void accept(CodeBuilder code, CodeElement el) { code.with(el); }
                        }));
                        return;
                    }
                    if ("removeLayer".equals(name) && ("(J)" + D_DATA_LAYER).equals(desc)) {
                        matched[4] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.getfield(cdSelf, FIELD_COW_STATE, ConstantDescs.CD_Object);
                                code.dup();
                                Label skip = code.newLabel();
                                code.ifnull(skip);
                                code.lload(1);
                                code.invokestatic(CD_RUNTIME, "cowRemoveLayer", remDesc);
                                code.areturn();
                                code.labelBinding(skip);
                                code.pop();
                            }
                            @Override public void accept(CodeBuilder code, CodeElement el) { code.with(el); }
                        }));
                        return;
                    }
                    if ("copyDataLayer".equals(name) && ("(J)" + D_DATA_LAYER).equals(desc)) {
                        matched[5] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.getfield(cdSelf, FIELD_COW_STATE, ConstantDescs.CD_Object);
                                code.dup();
                                Label skip = code.newLabel();
                                code.ifnull(skip);
                                code.lload(1);
                                code.invokestatic(CD_RUNTIME, "cowCopyDataLayer", remDesc);
                                code.aload(0);
                                code.invokevirtual(cdSelf, "clearCache", MethodTypeDesc.of(ConstantDescs.CD_void));
                                code.areturn();
                                code.labelBinding(skip);
                                code.pop();
                            }
                            @Override public void accept(CodeBuilder code, CodeElement el) { code.with(el); }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_COW_HOLDER);
                }
                emitCowHolderMembers(cb, cdSelf);
            }
        });
        require(matched[0], CLS_DATA_LAYER_STORAGE_MAP, "<init>");
        require(matched[1], CLS_DATA_LAYER_STORAGE_MAP, "getLayer map.get");
        require(matched[2], CLS_DATA_LAYER_STORAGE_MAP, "hasLayer");
        require(matched[3], CLS_DATA_LAYER_STORAGE_MAP, "setLayer");
        require(matched[4], CLS_DATA_LAYER_STORAGE_MAP, "removeLayer");
        require(matched[5], CLS_DATA_LAYER_STORAGE_MAP, "copyDataLayer");
        return out;
    }

    private static byte[] patchBlockStorageMap(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, BLOCK_MAP_BRIDGE_INTERNAL)) {
            return null;
        }
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_BLOCK_STORAGE_MAP);
        String copyDesc = "()L" + CLS_BLOCK_STORAGE_MAP + ";";
        MethodTypeDesc rtDesc = MethodTypeDesc.ofDescriptor("(" + D_DLSM + "Ljava/lang/Object;)Ljava/lang/Object;");
        boolean[] sawIfaces = { false };
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_BLOCK_MAP_BRIDGE);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()
                    && "copy".equals(mm.methodName().stringValue())
                    && copyDesc.equals(mm.methodType().stringValue())) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.getfield(CD_DLSM, FIELD_COW_STATE, ConstantDescs.CD_Object);
                            code.dup();
                            Label skip = code.newLabel();
                            code.ifnull(skip);
                            code.aload(0);
                            code.swap();
                            code.invokestatic(CD_RUNTIME, "cowCopyBlockMap", rtDesc);
                            code.checkcast(cdSelf);
                            code.areturn();
                            code.labelBinding(skip);
                            code.pop();
                        }
                        @Override public void accept(CodeBuilder code, CodeElement el) { code.with(el); }
                    }));
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_BLOCK_MAP_BRIDGE);
                }
                cb.withMethodBody("marrow$newBlockCowCopy",
                    MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                        code.new_(cdSelf);
                        code.dup();
                        code.aload(1);
                        code.checkcast(CD_LONG2OBJ);
                        code.invokespecial(cdSelf, "<init>",
                            MethodTypeDesc.of(ConstantDescs.CD_void, CD_LONG2OBJ));
                        code.areturn();
                    });
            }
        });
        require(matched[0], CLS_BLOCK_STORAGE_MAP, "copy" + copyDesc);
        return out;
    }

    private static byte[] patchSkyStorageMap(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, SKY_MAP_BRIDGE_INTERNAL)) {
            return null;
        }
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_SKY_STORAGE_MAP);
        String copyDesc = "()L" + CLS_SKY_STORAGE_MAP + ";";
        MethodTypeDesc rtDesc = MethodTypeDesc.ofDescriptor("(" + D_DLSM + "Ljava/lang/Object;)Ljava/lang/Object;");
        boolean[] sawIfaces = { false };
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_SKY_MAP_BRIDGE);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()
                    && "copy".equals(mm.methodName().stringValue())
                    && copyDesc.equals(mm.methodType().stringValue())) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.getfield(CD_DLSM, FIELD_COW_STATE, ConstantDescs.CD_Object);
                            code.dup();
                            Label skip = code.newLabel();
                            code.ifnull(skip);
                            code.aload(0);
                            code.swap();
                            code.invokestatic(CD_RUNTIME, "cowCopySkyMap", rtDesc);
                            code.checkcast(cdSelf);
                            code.areturn();
                            code.labelBinding(skip);
                            code.pop();
                        }
                        @Override public void accept(CodeBuilder code, CodeElement el) { code.with(el); }
                    }));
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_SKY_MAP_BRIDGE);
                }
                emitFieldGetter(cb, cdSelf, "marrow$topSections", "topSections", CD_LONG2INT);
                cb.withMethodBody("marrow$currentLowestY",
                    MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC, code -> {
                        code.aload(0);
                        code.getfield(cdSelf, "currentLowestY", ConstantDescs.CD_int);
                        code.ireturn();
                    });
                cb.withMethodBody("marrow$newSkyCowCopy",
                    MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object, ConstantDescs.CD_Object, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC, code -> {
                        code.new_(cdSelf);
                        code.dup();
                        code.aload(1);
                        code.checkcast(CD_LONG2OBJ);
                        code.aload(2);
                        code.checkcast(CD_LONG2INT);
                        code.iload(3);
                        code.invokespecial(cdSelf, "<init>",
                            MethodTypeDesc.of(ConstantDescs.CD_void, CD_LONG2OBJ, CD_LONG2INT, ConstantDescs.CD_int));
                        code.areturn();
                    });
            }
        });
        require(matched[0], CLS_SKY_STORAGE_MAP, "copy" + copyDesc);
        return out;
    }

    private static byte[] patchSkySectionStorage(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (methodInvokes(model, "onNodeAdded", "(J)V", RUNTIME, "markSkyTopSectionsDirty")) {
            return null;
        }
        MethodTypeDesc dirtyDesc = MethodTypeDesc.ofDescriptor("(" + D_SKY_STORAGE + ")V");
        String long2IntInternal = "it/unimi/dsi/fastutil/longs/Long2IntOpenHashMap";
        int[] addMuts = { 0 };
        int[] remMuts = { 0 };
        boolean residency = residencyRequested();
        boolean[] repeat = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (residency && ce instanceof MethodModel mm && mm.methodName().equalsString("repeatFirstLayer")) {
                cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                    if (el instanceof InvokeInstruction inv && inv.owner().asInternalName().equals("net/minecraft/world/level/chunk/DataLayer")
                            && inv.name().equalsString("getData")
                            && inv.type().equalsString("()[B")) {
                        code.invokestatic(CD_RUNTIME, "readLightBytes", MethodTypeDesc.ofDescriptor("(" + D_DATA_LAYER + ")[B"));
                        repeat[0] = true;
                    } else {
                        code.with(el);
                    }
                }));
                return;
            }
            if (ce instanceof MethodModel mm && "(J)V".equals(mm.methodType().stringValue())) {
                String mn = mm.methodName().stringValue();
                boolean isAdd = "onNodeAdded".equals(mn);
                if (isAdd || "onNodeRemoved".equals(mn)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        code.with(el);
                        if (el instanceof InvokeInstruction inv
                            && long2IntInternal.equals(inv.owner().asInternalName())) {
                            String in = inv.name().stringValue();
                            if ("put".equals(in) || "remove".equals(in) || "defaultReturnValue".equals(in)) {
                                // Only dirty topSections when vanilla actually mutates it or its default return value.
                                code.aload(0);
                                code.invokestatic(CD_RUNTIME, "markSkyTopSectionsDirty", dirtyDesc);
                                if (isAdd) addMuts[0]++; else remMuts[0]++;
                            }
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        if (residency) require(repeat[0], CLS_SKY_SECTION_STORAGE, "repeatFirstLayer getData");
        require(addMuts[0] >= 2 && remMuts[0] >= 2, CLS_SKY_SECTION_STORAGE,
            "onNodeAdded/onNodeRemoved topSections mutations (add=" + addMuts[0] + ", rem=" + remMuts[0] + ")");
        return out;
    }

    private static byte[] patchLayerSectionStorage(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, STORAGE_BRIDGE_INTERNAL)) {
            return null;
        }
        ClassDesc cdSelf = CD_LLSS;
        boolean[] sawIfaces = { false };
        boolean residency = residencyRequested();
        boolean[] matched = new boolean[3];
        String queueDesc = "(J" + D_DATA_LAYER + ")V";
        String writeDesc = "(J)" + D_DATA_LAYER;
        MethodTypeDesc queueHookDesc = MethodTypeDesc.ofDescriptor("(" + D_DATA_LAYER + D_DLSM + ")" + D_DATA_LAYER);
        MethodTypeDesc mutableHookDesc = MethodTypeDesc.ofDescriptor(
            "(" + D_DATA_LAYER + "L" + CLS_LAYER_SECTION_STORAGE + ";J)" + D_DATA_LAYER
        );
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_STORAGE_BRIDGE);
                    return;
                }
                if (residency && ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String mn = mm.methodName().stringValue();
                    String md = mm.methodType().stringValue();
                    if ("queueSectionData".equals(mn) && queueDesc.equals(md)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override public void atStart(CodeBuilder code) {
                                code.aload(3);
                                code.aload(0);
                                code.getfield(cdSelf, "updatingSectionData", CD_DLSM);
                                code.invokestatic(CD_RUNTIME, "onQueueSectionData", queueHookDesc);
                                code.astore(3);
                            }
                            @Override public void accept(CodeBuilder code, CodeElement el) { code.with(el); }
                        }));
                        return;
                    }
                    // setStoredLevel bypasses getDataLayerToWrite for already-changed sections.
                    if ("setStoredLevel".equals(mn) && "(JI)V".equals(md)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            code.with(el);
                            if (el instanceof InvokeInstruction inv && inv.owner().asInternalName().equals(CLS_LAYER_SECTION_STORAGE)
                                    && inv.name().equalsString("getDataLayer")
                                    && inv.type().equalsString("(JZ)" + D_DATA_LAYER)) {
                                matched[2] = true;
                                code.aload(0);
                                code.lload(1);
                                code.invokestatic(ClassDesc.of("net.minecraft.core.SectionPos"), "blockToSection",
                                    MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long));
                                code.invokestatic(CD_RUNTIME, "ensureMutableDataLayer", mutableHookDesc);
                            }
                        }));
                        return;
                    }
                    if ("getDataLayerToWrite".equals(mn) && writeDesc.equals(md)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.lload(1);
                                code.invokestatic(CD_RUNTIME, "ensureMutableDataLayer", mutableHookDesc);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_STORAGE_BRIDGE);
                }
                emitStorageBridgeMembers(cb, cdSelf);
            }
        });
        if (!residency) return out;
        require(matched[0], CLS_LAYER_SECTION_STORAGE, "queueSectionData" + queueDesc);
        require(matched[1], CLS_LAYER_SECTION_STORAGE, "getDataLayerToWrite" + writeDesc);
        require(matched[2], CLS_LAYER_SECTION_STORAGE, "setStoredLevel getDataLayer");
        return out;
    }

    private static byte[] patchLightEngine(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, ENGINE_BRIDGE_INTERNAL)) {
            return null;
        }
        ClassDesc cdSelf = CD_LIGHT_ENGINE;
        boolean[] sawIfaces = { false };
        boolean[] matched = { false };
        MethodTypeDesc rtDesc = MethodTypeDesc.ofDescriptor("(" + D_LIGHT_ENGINE + ")I");
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_ENGINE_BRIDGE);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()
                    && "runLightUpdates".equals(mm.methodName().stringValue())
                    && "()I".equals(mm.methodType().stringValue())) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.invokestatic(CD_RUNTIME, "runLightUpdates", rtDesc);
                            code.dup();
                            Label skip = code.newLabel();
                            code.iflt(skip);
                            code.ireturn();
                            code.labelBinding(skip);
                            code.pop();
                        }
                        @Override public void accept(CodeBuilder code, CodeElement el) { code.with(el); }
                    }));
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_ENGINE_BRIDGE);
                }
                emitEngineBridgeMembers(cb, cdSelf);
            }
        });
        require(matched[0], CLS_LIGHT_ENGINE, "runLightUpdates()I");
        return out;
    }
}
