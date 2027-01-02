package com.marrow.hostcore;

import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Interfaces;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * JDK 25 {@link ClassFile} bytecode hooks for Minecraft {@code 26.4.1}'s Renderpearl terrain
 * pipeline, 7-bucket per-face-direction culling, terrain shaders, and fast section compilation.
 *
 * <p>Kept strictly free of static references to {@code net.minecraft.*} or {@code com.mojang.*}
 * so {@link HostCoreAgent} can eagerly initialize this class before registering its transformer.
 * All runtime behavior is delegated to {@code com.marrow.mc264.RenderpearlTerrainAccel} and
 * {@code com.marrow.mc264.TerrainShaderAccel}, which are disabled by default on bare Marrow.
 */
public final class Mc264TerrainHooks {
    /**
     * Single-slot metadata attachment interface injected onto selected Minecraft terrain classes
     * so {@code RenderpearlTerrainAccel} avoids reflection and per-frame hash-map lookups.
     */
    public interface MetaHolder {
        /** Returns the attached metadata object, or {@code null}. */
        Object marrow$getMeta();

        /** Stores the attached metadata object. */
        void marrow$setMeta(Object meta);
    }

    /**
     * Dirty-flag and layer-tag interface injected onto {@code UberGpuBuffer} for O(1)
     * empty-upload skipping and O(1) allocation-free invalidation.
     */
    public interface UberTagHolder {
        /** Returns {@code true} when staged uploads, removals, or empty heaps may need work. */
        boolean marrow$isDirty();

        /** Updates the pending-work flag. */
        void marrow$setDirty(boolean dirty);

        /** Returns the packed {@code (layerOrdinal, isIndex)} tag, or {@code 0} if untagged. */
        int marrow$getTag();

        /** Stores the packed {@code (layerOrdinal, isIndex)} tag. */
        void marrow$setTag(int tag);
    }

    /**
     * Quota accessor interface injected onto {@code SectionTaskDynamicQueue} so
     * {@code ClientArrivalAccel} preserves exact vanilla {@code recompileQuota} semantics
     * without reflection.
     */
    public interface TaskQueueAccess {
        /** Returns the current {@code recompileQuota} value. */
        int marrow$getRecompileQuota();

        /** Updates {@code recompileQuota}. */
        void marrow$setRecompileQuota(int quota);
    }

    /**
     * Cancellation-flag accessor interface injected onto
     * {@code SectionRenderDispatcher$RenderSection$SectionTask} so {@code ClientArrivalAccel}
     * skips cancelled tasks without reflection.
     */
    public interface TaskStateAccess {
        /** Returns {@code true} when {@code isCancelled} is set. */
        boolean marrow$isCancelled();
    }

    /**
     * Zero-reflection accessor interface injected onto {@code RotatingSectionStorage} so
     * {@code ClientArrivalAccel.tryRepositionCenter} updates only changed X/Z strips (#4204).
     */
    public interface RotatingStorageAccess {
        /** Returns {@code nodes[index].value}. */
        Object marrow$getValueAt(int index);

        /** Updates {@code centerSectionPos}. */
        void marrow$setCenterSectionPos(Object pos);
    }

    /**
     * Zero-reflection accessor interface injected onto {@code RenderSectionRegion} so fast
     * section compilation and region block caching read section coordinates, {@code sections[]},
     * and the active compile-local cache slot directly.
     */
    public interface RegionAccess {
        /** Returns {@code RenderSectionRegion.minSectionX}. */
        int marrow$minSectionX();

        /** Returns {@code RenderSectionRegion.minSectionY}. */
        int marrow$minSectionY();

        /** Returns {@code RenderSectionRegion.minSectionZ}. */
        int marrow$minSectionZ();

        /** Returns {@code RenderSectionRegion.sections}. */
        Object[] marrow$sections();

        /** Returns the currently attached compile-local region cache, or {@code null}. */
        Object marrow$getRegionCache();

        /** Attaches or clears the compile-local region cache. */
        void marrow$setRegionCache(Object cache);
    }

    /**
     * Zero-reflection accessor interface injected onto {@code SectionCopy} so fast section
     * compilation reads the copied {@code PalettedContainer} and block-entity map directly.
     */
    public interface SectionCopyAccess {
        /** Returns {@code SectionCopy.section} ({@code PalettedContainer<BlockState>}), or {@code null}. */
        Object marrow$section();

        /** Returns {@code SectionCopy.blockEntities}. */
        Object marrow$blockEntities();
    }

    /**
     * Zero-reflection accessor interface injected onto {@code WeightedVariants} so model-cull
     * validation inspects all variant entries without reflection.
     */
    public interface WeightedVariantsAccess {
        /** Returns {@code WeightedVariants.list}. */
        Object marrow$weightedList();
    }

    /** Limits the upload to the compacted face records and trailing baked quads. */
    public interface MeshDataCompactAccess {
        void marrow$setCompactVertexBytes(int bytes);
        int marrow$compactVertexBytes();
    }

    /**
     * Backing-array accessor interface injected onto {@code CompactVectorArray} so
     * {@code TranslucentSortAccel} reads and writes quad centroids without reflection or
     * per-element {@code Vector3f} copies.
     */
    public interface CompactVectorAccess {
        /** Returns the packed {@code [x0, y0, z0, ...]} backing float array. */
        float[] marrow$contents();
    }

    /**
     * Zero-reflection accessor interface injected onto {@code ModelBlockRenderer} so
     * {@code BlockModelAccel} reads renderer state and scratch fields directly.
     */
    public interface ModelRendererAccess {
        /** Returns {@code ModelBlockRenderer.lighter}. */
        Object marrow$lighter();

        /** Returns {@code ModelBlockRenderer.ambientOcclusion}. */
        boolean marrow$ambientOcclusion();

        /** Returns {@code ModelBlockRenderer.cull}. */
        boolean marrow$cull();

        /** Returns {@code ModelBlockRenderer.blockColors}. */
        Object marrow$blockColors();

        /** Returns {@code ModelBlockRenderer.quadInstance}. */
        Object marrow$quadInstance();

        /** Returns {@code ModelBlockRenderer.scratchPos}. */
        Object marrow$scratchPos();
    }

    /** Internal name of the runtime terrain accelerator. */
    public static final String ACCEL = "com/marrow/mc264/RenderpearlTerrainAccel";
    /** Internal name of the runtime SingleVariant traversal and fast face-cull accelerator. */
    public static final String BLOCK_MODEL_ACCEL = "com/marrow/mc264/BlockModelAccel";
    /** Internal name of the runtime client arrival-latency accelerator. */
    public static final String ARRIVAL_ACCEL = "com/marrow/mc264/ClientArrivalAccel";
    /** Internal name of the runtime translucent quad sorting accelerator. */
    public static final String TRANSLUCENT_SORT = "com/marrow/mc264/TranslucentSortAccel";
    /** Internal name of the runtime terrain shader accelerator. */
    public static final String SHADER_ACCEL = "com/marrow/mc264/TerrainShaderAccel";
    /** Internal name of the composable terrain shader hook planner/composer. */
    public static final String SHADER_HOOKS = "com/marrow/mc264/TerrainShaderHooks";
    /** Internal name of the posed block-scene terrain renderer. */
    public static final String POSED_SCENES = "com/marrow/mc264/Mc264PosedBlockScene";

    /** Target class: {@code LevelRenderer}. */
    public static final String CLS_LEVEL_RENDERER = "net/minecraft/client/renderer/LevelRenderer";
    /** Target class: {@code SectionOcclusionGraph}. */
    public static final String CLS_OCCLUSION_GRAPH = "net/minecraft/client/renderer/SectionOcclusionGraph";
    /** Target class: {@code CompiledSectionMesh}. */
    public static final String CLS_COMPILED_MESH = "net/minecraft/client/renderer/chunk/CompiledSectionMesh";
    /** Target class: {@code SectionRenderDispatcher}. */
    public static final String CLS_DISPATCHER = "net/minecraft/client/renderer/chunk/SectionRenderDispatcher";
    /** Target class: {@code SectionRenderDispatcher$RenderSection}. */
    public static final String CLS_RENDER_SECTION =
        "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection";
    /** Target class: {@code UberGpuBuffer}. */
    public static final String CLS_UBER_BUFFER = "com/mojang/blaze3d/vertex/UberGpuBuffer";
    /** Target class: {@code SectionBufferBuilder}. */
    public static final String CLS_SECTION_BUILDER = "com/mojang/blaze3d/vertex/SectionBufferBuilder";
    /** Target class: {@code MeshData}. */
    public static final String CLS_MESH_DATA = "com/mojang/blaze3d/vertex/MeshData";
    /** Target class: {@code MeshData$SortState}. */
    public static final String CLS_MESH_DATA_SORT_STATE = "com/mojang/blaze3d/vertex/MeshData$SortState";
    /** Target class: {@code VertexSorting}. */
    public static final String CLS_VERTEX_SORTING = "com/mojang/blaze3d/vertex/VertexSorting";
    /** Target class: {@code CompactVectorArray}. */
    public static final String CLS_COMPACT_VECTOR_ARRAY = "com/mojang/blaze3d/vertex/CompactVectorArray";
    /** Target class: {@code SectionCompiler}. */
    public static final String CLS_SECTION_COMPILER = "net/minecraft/client/renderer/chunk/SectionCompiler";
    /** Target class: {@code RenderSectionRegion}. */
    public static final String CLS_RENDER_SECTION_REGION = "net/minecraft/client/renderer/chunk/RenderSectionRegion";
    /** Target class: {@code SectionCopy}. */
    public static final String CLS_SECTION_COPY = "net/minecraft/client/renderer/chunk/SectionCopy";
    /** Target class: {@code BlockModelLighter}. */
    public static final String CLS_BLOCK_MODEL_LIGHTER = "net/minecraft/client/renderer/block/BlockModelLighter";
    /** Target class: {@code BlockModelLighter$Cache}. */
    public static final String CLS_LIGHT_CACHE = "net/minecraft/client/renderer/block/BlockModelLighter$Cache";
    /** Target class: {@code ModelBlockRenderer}. */
    public static final String CLS_MODEL_BLOCK_RENDERER = "net/minecraft/client/renderer/block/ModelBlockRenderer";
    /** Target class: {@code WeightedVariants}. */
    public static final String CLS_WEIGHTED_VARIANTS = "net/minecraft/client/renderer/block/dispatch/WeightedVariants";
    /** Target class: {@code SectionUpdateTracker}. */
    public static final String CLS_UPDATE_TRACKER = "net/minecraft/client/SectionUpdateTracker";
    /** Target class: {@code SectionUpdateTracker$SectionDirtyState}. */
    public static final String CLS_DIRTY_STATE = "net/minecraft/client/SectionUpdateTracker$SectionDirtyState";
    /** Target class: {@code LevelExtractor}. */
    public static final String CLS_LEVEL_EXTRACTOR = "net/minecraft/client/renderer/extract/LevelExtractor";
    /** Target class: {@code ShaderManager}. */
    public static final String CLS_SHADER_MANAGER = "net/minecraft/client/renderer/ShaderManager";
    /** Target class: {@code GlslCompiler}. */
    public static final String CLS_GLSL_COMPILER = "com/mojang/blaze3d/pipeline/GlslCompiler";
    /** Target class: {@code PipelineBuilder}. */
    public static final String CLS_PIPELINE_BUILDER = "com/mojang/blaze3d/pipeline/PipelineBuilder";
    /** Target class: {@code ChunkSectionsToRender}. */
    public static final String CLS_CHUNK_SECTIONS_TO_RENDER =
        "net/minecraft/client/renderer/chunk/ChunkSectionsToRender";
    /** Target class: {@code ClientLevel}. */
    public static final String CLS_CLIENT_LEVEL = "net/minecraft/client/multiplayer/ClientLevel";
    /** Target class: {@code SectionTaskDynamicQueue}. */
    public static final String CLS_TASK_QUEUE = "net/minecraft/client/renderer/chunk/SectionTaskDynamicQueue";
    /** Target class: {@code RotatingSectionStorage}. */
    public static final String CLS_ROTATING_SECTION_STORAGE = "net/minecraft/client/RotatingSectionStorage";
    /** Target class: {@code SectionRenderDispatcher$RenderSection$SectionTask}. */
    public static final String CLS_SECTION_TASK =
        "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection$SectionTask";

    private static final String FIELD_META = "marrow$meta";
    private static final String FIELD_DIRTY = "marrow$dirty";
    private static final String FIELD_TAG = "marrow$tag";
    private static final String FIELD_REGION_CACHE = "marrow$regionCache";

    private static final ClassDesc CD_ACCEL = ClassDesc.ofInternalName(ACCEL);
    private static final ClassDesc CD_BLOCK_MODEL_ACCEL = ClassDesc.ofInternalName(BLOCK_MODEL_ACCEL);
    private static final ClassDesc CD_ARRIVAL_ACCEL = ClassDesc.ofInternalName(ARRIVAL_ACCEL);
    private static final ClassDesc CD_TRANSLUCENT_SORT = ClassDesc.ofInternalName(TRANSLUCENT_SORT);
    private static final ClassDesc CD_SHADER_ACCEL = ClassDesc.ofInternalName(SHADER_ACCEL);
    private static final ClassDesc CD_SHADER_HOOKS = ClassDesc.ofInternalName(SHADER_HOOKS);
    private static final ClassDesc CD_POSED_SCENES = ClassDesc.ofInternalName(POSED_SCENES);
    private static final ClassDesc CD_META_HOLDER =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
    private static final ClassDesc CD_UBER_TAG_HOLDER =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$UberTagHolder");
    private static final ClassDesc CD_TASK_QUEUE_ACCESS =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$TaskQueueAccess");
    private static final ClassDesc CD_TASK_STATE_ACCESS =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$TaskStateAccess");
    private static final ClassDesc CD_REGION_ACCESS =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$RegionAccess");
    private static final ClassDesc CD_SECTION_COPY_ACCESS =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$SectionCopyAccess");
    private static final ClassDesc CD_WEIGHTED_VARIANTS_ACCESS =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$WeightedVariantsAccess");
    private static final ClassDesc CD_COMPACT_VECTOR_ACCESS =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$CompactVectorAccess");
    private static final ClassDesc CD_MODEL_RENDERER_ACCESS =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$ModelRendererAccess");
    private static final ClassDesc CD_ROTATING_STORAGE_ACCESS =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$RotatingStorageAccess");

    private static final Set<String> CLIENT_TARGETS = Set.of(
        CLS_LEVEL_RENDERER,
        CLS_OCCLUSION_GRAPH,
        CLS_COMPILED_MESH,
        CLS_DISPATCHER,
        CLS_RENDER_SECTION,
        CLS_UBER_BUFFER,
        CLS_SECTION_BUILDER,
        CLS_MESH_DATA,
        CLS_MESH_DATA_SORT_STATE,
        CLS_VERTEX_SORTING,
        CLS_COMPACT_VECTOR_ARRAY,
        CLS_SECTION_COMPILER,
        CLS_RENDER_SECTION_REGION,
        CLS_SECTION_COPY,
        CLS_BLOCK_MODEL_LIGHTER,
        CLS_LIGHT_CACHE,
        CLS_MODEL_BLOCK_RENDERER,
        CLS_WEIGHTED_VARIANTS,
        CLS_UPDATE_TRACKER,
        CLS_DIRTY_STATE,
        CLS_LEVEL_EXTRACTOR,
        CLS_SHADER_MANAGER,
        CLS_GLSL_COMPILER,
        CLS_PIPELINE_BUILDER,
        CLS_CHUNK_SECTIONS_TO_RENDER,
        CLS_CLIENT_LEVEL,
        CLS_TASK_QUEUE,
        CLS_SECTION_TASK,
        CLS_ROTATING_SECTION_STORAGE
    );

    private Mc264TerrainHooks() {}

    /** Returns the immutable set of internal class names targeted for the given side. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return dedicatedServer ? Set.of() : CLIENT_TARGETS;
    }

    /** Returns {@code true} when {@code internalName} is patched by this hook set. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return !dedicatedServer && internalName != null && CLIENT_TARGETS.contains(internalName);
    }

    /**
     * Patches a single Minecraft {@code 26.4.1} classfile for Renderpearl terrain acceleration.
     *
     * @return patched classfile bytes, or {@code null} when {@code internalName} is not targeted
     *         or {@code classBytes} is {@code null}
     * @throws IllegalStateException if a required target method or bytecode anchor is missing
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        ClassHierarchyResolver resolver
    ) {
        if (dedicatedServer || internalName == null || classBytes == null || !CLIENT_TARGETS.contains(internalName)) {
            return null;
        }
        ClassHierarchyResolver eff = resolver != null ? resolver : ClassFileHooker.offlineResolver(null);
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(eff));
        ClassModel model = cf.parse(classBytes);
        return switch (internalName) {
            case CLS_LEVEL_RENDERER -> patchLevelRenderer(cf, model);
            case CLS_OCCLUSION_GRAPH -> patchOcclusionGraph(cf, model);
            case CLS_COMPILED_MESH -> patchCompiledSectionMesh(cf, model);
            case CLS_DISPATCHER -> patchDispatcher(cf, model);
            case CLS_RENDER_SECTION -> patchRenderSection(cf, model);
            case CLS_UBER_BUFFER -> patchUberBuffer(cf, model);
            case CLS_SECTION_BUILDER -> patchSectionBufferBuilder(cf, model);
            case CLS_MESH_DATA -> patchMeshData(cf, model);
            case CLS_MESH_DATA_SORT_STATE -> patchMeshDataSortState(cf, model);
            case CLS_VERTEX_SORTING -> patchVertexSorting(cf, model);
            case CLS_COMPACT_VECTOR_ARRAY -> patchCompactVectorArray(cf, model);
            case CLS_SECTION_COMPILER -> patchSectionCompiler(cf, model);
            case CLS_RENDER_SECTION_REGION -> patchRenderSectionRegion(cf, model);
            case CLS_SECTION_COPY -> patchSectionCopy(cf, model);
            case CLS_BLOCK_MODEL_LIGHTER -> patchBlockModelLighter(cf, model);
            case CLS_LIGHT_CACHE -> patchLightCache(cf, model);
            case CLS_MODEL_BLOCK_RENDERER -> patchModelBlockRenderer(cf, model);
            case CLS_WEIGHTED_VARIANTS -> patchWeightedVariants(cf, model);
            case CLS_UPDATE_TRACKER -> patchUpdateTracker(cf, model);
            case CLS_DIRTY_STATE -> patchDirtyState(cf, model);
            case CLS_LEVEL_EXTRACTOR -> patchLevelExtractor(cf, model);
            case CLS_SHADER_MANAGER -> patchShaderManager(cf, model);
            case CLS_GLSL_COMPILER -> patchGlslCompiler(cf, model);
            case CLS_PIPELINE_BUILDER -> patchPipelineBuilder(cf, model);
            case CLS_CHUNK_SECTIONS_TO_RENDER -> patchChunkSectionsToRender(cf, model);
            case CLS_CLIENT_LEVEL -> patchClientLevel(cf, model);
            case CLS_TASK_QUEUE -> patchTaskQueue(cf, model);
            case CLS_SECTION_TASK -> patchSectionTask(cf, model);
            case CLS_ROTATING_SECTION_STORAGE -> patchRotatingSectionStorage(cf, model);
            default -> null;
        };
    }

    private static void require(boolean cond, String cls, String detail) {
        if (!cond) {
            throw new IllegalStateException("Mc264TerrainHooks: missing anchor in " + cls + ": " + detail);
        }
    }

    private static boolean hasInterface(ClassModel model, String internalName) {
        for (ClassEntry ce : model.interfaces()) {
            if (internalName.equals(ce.asInternalName())) {
                return true;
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

    private static void emitMetaHolderMembers(ClassBuilder cb, ClassDesc owner, boolean isVolatile) {
        int flags = ClassFile.ACC_PUBLIC | (isVolatile ? ClassFile.ACC_VOLATILE : 0);
        cb.withField(FIELD_META, ConstantDescs.CD_Object, flags);
        cb.withMethodBody(
            "marrow$getMeta",
            MethodTypeDesc.of(ConstantDescs.CD_Object),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.getfield(owner, FIELD_META, ConstantDescs.CD_Object);
                code.areturn();
            }
        );
        cb.withMethodBody(
            "marrow$setMeta",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.aload(1);
                code.putfield(owner, FIELD_META, ConstantDescs.CD_Object);
                code.return_();
            }
        );
    }

    private static void emitUberTagHolderMembers(ClassBuilder cb, ClassDesc owner) {
        cb.withField(FIELD_DIRTY, ConstantDescs.CD_boolean, ClassFile.ACC_PUBLIC | ClassFile.ACC_VOLATILE);
        cb.withField(FIELD_TAG, ConstantDescs.CD_int, ClassFile.ACC_PUBLIC | ClassFile.ACC_VOLATILE);
        cb.withMethodBody(
            "marrow$isDirty",
            MethodTypeDesc.of(ConstantDescs.CD_boolean),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.getfield(owner, FIELD_DIRTY, ConstantDescs.CD_boolean);
                code.ireturn();
            }
        );
        cb.withMethodBody(
            "marrow$setDirty",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_boolean),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.iload(1);
                code.putfield(owner, FIELD_DIRTY, ConstantDescs.CD_boolean);
                code.return_();
            }
        );
        cb.withMethodBody(
            "marrow$getTag",
            MethodTypeDesc.of(ConstantDescs.CD_int),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.getfield(owner, FIELD_TAG, ConstantDescs.CD_int);
                code.ireturn();
            }
        );
        cb.withMethodBody(
            "marrow$setTag",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.iload(1);
                code.putfield(owner, FIELD_TAG, ConstantDescs.CD_int);
                code.return_();
            }
        );
    }

    private static MethodTransform prependVoidStatic(ClassDesc target, String method) {
        MethodTypeDesc mtd = MethodTypeDesc.of(ConstantDescs.CD_void);
        return MethodTransform.transformingCode(new CodeTransform() {
            @Override
            public void atStart(CodeBuilder cb) {
                cb.invokestatic(target, method, mtd);
            }

            @Override
            public void accept(CodeBuilder cb, CodeElement el) {
                cb.with(el);
            }
        });
    }

    private static MethodTransform appendVoidStatic(ClassDesc target, String method) {
        MethodTypeDesc mtd = MethodTypeDesc.of(ConstantDescs.CD_void);
        return MethodTransform.transformingCode((cb, el) -> {
            if (el instanceof ReturnInstruction) {
                cb.invokestatic(target, method, mtd);
            }
            cb.with(el);
        });
    }

    private static boolean isInvoke(CodeElement el, String owner, String name, String desc) {
        return el instanceof InvokeInstruction inv
            && owner.equals(inv.owner().asInternalName())
            && name.equals(inv.name().stringValue())
            && desc.equals(inv.type().stringValue());
    }

    private static byte[] patchLevelRenderer(ClassFile cf, ClassModel model) {
        ClassDesc cdLr = ClassDesc.ofInternalName(CLS_LEVEL_RENDERER);
        ClassDesc cdTexMgr = ClassDesc.ofInternalName("net/minecraft/client/renderer/texture/TextureManager");
        ClassDesc cdLrs = ClassDesc.ofInternalName("net/minecraft/client/renderer/state/level/LevelRenderState");
        ClassDesc cdOrs = ClassDesc.ofInternalName("net/minecraft/client/renderer/state/OptionsRenderState");
        ClassDesc cdGr = ClassDesc.ofInternalName("net/minecraft/client/renderer/GameRenderer");
        String prepDesc = "(Lorg/joml/Matrix4fc;Z)Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;";
        MethodTypeDesc prepHookDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/LevelRenderer;"
                + "Lorg/joml/Matrix4fc;Z"
                + "Lnet/minecraft/client/renderer/texture/TextureManager;"
                + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;"
                + "Lnet/minecraft/client/renderer/state/OptionsRenderState;)"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;"
        );
        MethodTypeDesc resortHookDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/LevelRenderer;"
                + "Lnet/minecraft/client/renderer/GameRenderer;"
                + "Lnet/minecraft/world/phys/Vec3;)Z"
        );
        String invDesc = "(Lnet/minecraft/client/multiplayer/ClientLevel;"
            + "Lnet/minecraft/client/Options;"
            + "Lnet/minecraft/client/Camera;"
            + "Lnet/minecraft/client/color/block/BlockColors;)V";

        String dynGpu = "net/minecraft/client/renderer/DynamicGpuData";
        String writeTtDesc = "(Lorg/joml/Matrix4fc;II)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;";
        MethodTypeDesc writeTtHookDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/DynamicGpuData;Lorg/joml/Matrix4fc;II"
                + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;"
                + "Lnet/minecraft/client/renderer/state/OptionsRenderState;)"
                + "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"
        );
        String reposDesc = "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V";
        String extractDesc = "(ZLjava/util/List;Ljava/util/Map;)I";
        if (hasMethodInvoke(model, "extractSectionDrawGroups", extractDesc, ACCEL, "skipVanillaTerrainDraws")) {
            return null;
        }
        boolean[] matched = new boolean[10];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("extractSectionDrawGroups".equals(name) && extractDesc.equals(desc)) {
                    matched[9] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label proceed = code.newLabel();
                            code.invokestatic(CD_ACCEL, "skipVanillaTerrainDraws", MethodTypeDesc.of(ConstantDescs.CD_boolean));
                            code.ifeq(proceed);
                            code.iconst_0();
                            code.ireturn();
                            code.labelBinding(proceed);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("prepareChunkRendersIndirect".equals(name) && prepDesc.equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.getfield(cdLr, "levelRenderState", cdLrs);
                            code.invokestatic(CD_POSED_SCENES, "prepareFrame",
                                MethodTypeDesc.ofDescriptor("(Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V"));
                            Label fallback = code.newLabel();
                            code.aload(0);
                            code.aload(1);
                            code.iload(2);
                            code.aload(0);
                            code.getfield(cdLr, "textureManager", cdTexMgr);
                            code.aload(0);
                            code.getfield(cdLr, "levelRenderState", cdLrs);
                            code.aload(0);
                            code.getfield(cdLr, "optionsRenderState", cdOrs);
                            code.invokestatic(CD_ACCEL, "prepareChunkRendersIndirect", prepHookDesc);
                            code.dup();
                            code.ifnull(fallback);
                            code.areturn();
                            code.labelBinding(fallback);
                            code.pop();
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            if (isInvoke(el, dynGpu, "writeTerrainTransform", writeTtDesc)) {
                                matched[6] = true;
                                code.aload(0);
                                code.getfield(cdLr, "levelRenderState", cdLrs);
                                code.aload(0);
                                code.getfield(cdLr, "optionsRenderState", cdOrs);
                                code.invokestatic(CD_ACCEL, "writeTerrainTransform", writeTtHookDesc);
                                return;
                            }
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("prepareChunkRenders".equals(name) && prepDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.getfield(cdLr, "levelRenderState", cdLrs);
                            code.invokestatic(CD_POSED_SCENES, "prepareFrame",
                                MethodTypeDesc.ofDescriptor("(Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V"));
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            if (isInvoke(el, dynGpu, "writeTerrainTransform", writeTtDesc)) {
                                matched[7] = true;
                                code.aload(0);
                                code.getfield(cdLr, "levelRenderState", cdLrs);
                                code.aload(0);
                                code.getfield(cdLr, "optionsRenderState", cdOrs);
                                code.invokestatic(CD_ACCEL, "writeTerrainTransform", writeTtHookDesc);
                                return;
                            }
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("scheduleTranslucentSectionResort".equals(name)
                    && "(Lnet/minecraft/world/phys/Vec3;)V".equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label cont = code.newLabel();
                            code.aload(0);
                            code.aload(0);
                            code.getfield(cdLr, "gameRenderer", cdGr);
                            code.aload(1);
                            code.invokestatic(CD_ACCEL, "shouldSkipTranslucentResort", resortHookDesc);
                            code.ifeq(cont);
                            code.return_();
                            code.labelBinding(cont);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("clearVisibleSections".equals(name) && "()V".equals(desc)) {
                    matched[2] = true;
                    cb.transformMethod(mm, appendVoidStatic(CD_ACCEL, "bumpVisibleSectionsEpoch"));
                    return;
                }
                if ("resetLevelRenderData".equals(name) && "()V".equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, prependVoidStatic(CD_ACCEL, "onLevelReset"));
                    return;
                }
                if ("invalidateCompiledGeometry".equals(name) && invDesc.equals(desc)) {
                    matched[4] = true;
                    cb.transformMethod(mm, prependVoidStatic(CD_ACCEL, "onLevelReset"));
                    return;
                }
                if ("close".equals(name) && "()V".equals(desc)) {
                    matched[5] = true;
                    cb.transformMethod(mm, prependVoidStatic(CD_ACCEL, "onLevelRendererClose"));
                    return;
                }
                if ("repositionCamera".equals(name) && reposDesc.equals(desc)) {
                    matched[8] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(1);
                            code.invokestatic(
                                CD_ARRIVAL_ACCEL,
                                "updateCameraPriorityState",
                                MethodTypeDesc.ofDescriptor(reposDesc)
                            );
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_LEVEL_RENDERER, "prepareChunkRendersIndirect");
        require(matched[1], CLS_LEVEL_RENDERER, "scheduleTranslucentSectionResort");
        require(matched[2], CLS_LEVEL_RENDERER, "clearVisibleSections");
        require(matched[3], CLS_LEVEL_RENDERER, "resetLevelRenderData");
        require(matched[4], CLS_LEVEL_RENDERER, "invalidateCompiledGeometry");
        require(matched[5], CLS_LEVEL_RENDERER, "close");
        require(matched[6], CLS_LEVEL_RENDERER, "prepareChunkRendersIndirect.writeTerrainTransform");
        require(matched[7], CLS_LEVEL_RENDERER, "prepareChunkRenders.writeTerrainTransform");
        require(matched[8], CLS_LEVEL_RENDERER, "repositionCamera");
        require(matched[9], CLS_LEVEL_RENDERER, "extractSectionDrawGroups");
        return out;
    }

    private static byte[] patchOcclusionGraph(ClassFile cf, ClassModel model) {
        String addDesc = "(Lnet/minecraft/client/renderer/culling/Frustum;Ljava/util/List;Ljava/util/List;)V";
        String runUpdatesDesc = "(Lnet/minecraft/client/renderer/SectionOcclusionGraph$GraphStorage;"
            + "Lnet/minecraft/world/phys/Vec3;"
            + "Ljava/util/Queue;ZLjava/util/function/Consumer;"
            + "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;"
            + "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;)V";
        String invDesc = "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V";
        String viewAreaDesc = "Lnet/minecraft/client/renderer/ViewArea;";
        require(hasInstanceField(model, "viewArea", viewAreaDesc), CLS_OCCLUSION_GRAPH, "field viewArea");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_OCCLUSION_GRAPH);
        ClassDesc cdViewArea = ClassDesc.ofDescriptor(viewAreaDesc);
        MethodTypeDesc stepDesc = MethodTypeDesc.ofDescriptor("(" + viewAreaDesc + ")D");
        String getMeshDesc = "()Lnet/minecraft/client/renderer/chunk/SectionMesh;";
        MethodTypeDesc resolveMeshDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;"
                + "Lnet/minecraft/client/renderer/chunk/SectionMesh;)"
                + "Lnet/minecraft/client/renderer/chunk/SectionMesh;"
        );
        boolean[] matched = { false, false };
        int[] stepSites = { 0 };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("addSectionsInFrustum".equals(name) && addDesc.equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, appendVoidStatic(CD_ACCEL, "bumpVisibleSectionsEpoch"));
                    return;
                }
                if ("invalidateIfNeeded".equals(name) && invDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (el instanceof ConstantInstruction ci
                            && ci.constantValue() instanceof Double d
                            && d.doubleValue() == 8.0d) {
                            stepSites[0]++;
                            code.aload(0);
                            code.getfield(cdSelf, "viewArea", cdViewArea);
                            code.invokestatic(CD_ARRIVAL_ACCEL, "occlusionInvalidateStep", stepDesc);
                            return;
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("runUpdates".equals(name) && runUpdatesDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (isInvoke(el, CLS_RENDER_SECTION, "getSectionMesh", getMeshDesc)) {
                            matched[1] = true;
                            code.dup();
                            code.with(el);
                            code.invokestatic(CD_ARRIVAL_ACCEL, "resolveOcclusionMesh", resolveMeshDesc);
                            return;
                        }
                        code.with(el);
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_OCCLUSION_GRAPH, "addSectionsInFrustum");
        require(matched[1], CLS_OCCLUSION_GRAPH, "runUpdates.getSectionMesh");
        require(stepSites[0] == 3, CLS_OCCLUSION_GRAPH, "invalidateIfNeeded 8.0d x3 (got " + stepSites[0] + ")");
        return out;
    }

    private static byte[] patchCompiledSectionMesh(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_COMPILED_MESH);
        String initDesc = "(Lnet/minecraft/client/renderer/chunk/TranslucencyPointOfView;"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;J)V";
        MethodTypeDesc onInitDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;"
                + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;)V"
        );
        MethodTypeDesc onCloseDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;)V"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_META_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("<init>".equals(name) && initDesc.equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.aload(2);
                                code.invokestatic(CD_ACCEL, "onCompiledSectionMeshInit", onInitDesc);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("close".equals(name) && "()V".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onCompiledSectionMeshClose", onCloseDesc);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_META_HOLDER);
                }
                if (!already) {
                    emitMetaHolderMembers(cb, cdSelf, true);
                }
            }
        });
        require(matched[0], CLS_COMPILED_MESH, "<init>");
        require(matched[1], CLS_COMPILED_MESH, "close");
        return out;
    }

    private static byte[] patchDispatcher(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_DISPATCHER);
        String initDesc = "(Lnet/minecraft/TracingExecutor;"
            + "Lnet/minecraft/client/renderer/RenderBuffers;"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler;"
            + "Ljava/util/function/Consumer;)V";
        String stagingCreateDesc = "(Ljava/lang/String;Lcom/mojang/renderpearl/api/device/GpuDevice;I)"
            + "Lcom/mojang/blaze3d/vertex/StagingBuffer;";
        String lambdaDesc = "(IILnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$SectionUberBuffers;";
        MethodTypeDesc adjHeapDesc = MethodTypeDesc.ofDescriptor(
            "(ILnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)I"
        );
        MethodTypeDesc regDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
                + "Lcom/mojang/blaze3d/vertex/UberGpuBuffer;"
                + "Lcom/mojang/blaze3d/vertex/UberGpuBuffer;)V"
        );
        MethodTypeDesc skipUploadDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;)Z"
        );
        MethodTypeDesc disposeDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;)V"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[5];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_META_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("<init>".equals(name) && initDesc.equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (isInvoke(el, "com/mojang/blaze3d/vertex/StagingBuffer", "create", stagingCreateDesc)) {
                                matched[0] = true;
                                code.invokestatic(
                                    CD_ACCEL, "createStagingBuffer", MethodTypeDesc.ofDescriptor(stagingCreateDesc)
                                );
                                return;
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("lambda$new$0".equals(name) && lambdaDesc.equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.iload(2);
                                code.aload(3);
                                code.invokestatic(CD_ACCEL, "adjustVertexHeapSize", adjHeapDesc);
                                code.istore(2);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                if (el instanceof ConstantInstruction ci
                                    && ci.constantValue() instanceof Integer iv
                                    && iv.intValue() == 33_554_432) {
                                    matched[2] = true;
                                    code.with(el);
                                    code.aload(3);
                                    code.invokestatic(CD_ACCEL, "adjustIndexHeapSize", adjHeapDesc);
                                    return;
                                }
                                if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                                    code.aload(0);
                                    code.aload(3);
                                    code.aload(4);
                                    code.aload(5);
                                    code.invokestatic(CD_ACCEL, "registerUberBuffers", regDesc);
                                }
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("uploadTerrainBuffersToGpu".equals(name) && "()V".equals(desc)) {
                        matched[3] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label cont = code.newLabel();
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "shouldSkipUpload", skipUploadDesc);
                                code.ifeq(cont);
                                code.return_();
                                code.labelBinding(cont);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("dispose".equals(name) && "()V".equals(desc)) {
                        matched[4] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onDispatcherDispose", disposeDesc);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_META_HOLDER);
                }
                if (!already) {
                    emitMetaHolderMembers(cb, cdSelf, true);
                }
            }
        });
        require(matched[0], CLS_DISPATCHER, "<init> StagingBuffer.create");
        require(matched[1], CLS_DISPATCHER, "lambda$new$0");
        require(matched[2], CLS_DISPATCHER, "lambda$new$0 index heap size constant");
        require(matched[3], CLS_DISPATCHER, "uploadTerrainBuffersToGpu");
        require(matched[4], CLS_DISPATCHER, "dispose");
        return out;
    }

    private static byte[] patchRenderSection(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_RENDER_SECTION);
        ClassDesc cdAabb = ClassDesc.ofInternalName("net/minecraft/world/phys/AABB");
        MethodTypeDesc lazy = MethodTypeDesc.of(ConstantDescs.CD_boolean);
        ClassDesc cdDisp = ClassDesc.ofInternalName(CLS_DISPATCHER);
        String setMeshDesc = "(Lnet/minecraft/client/renderer/chunk/SectionMesh;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionMesh;";
        String vbCbDesc = "(Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;"
            + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)V";
        String ibCbDesc = "(Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;"
            + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;Z)V";
        MethodTypeDesc onUploadDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;"
                + "Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;Z)V"
        );
        if (hasMethodInvoke(model, "setSectionNode", "(J)V", ACCEL, "useLazySectionBb")) {
            return null;
        }
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[6];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_META_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("setSectionNode".equals(name) && "(J)V".equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof NewObjectInstruction ni && ni.className().asSymbol().equals(cdAabb)) {
                                // Vanilla has reset the section, set its node and updated renderOrigin.
                                // The receiver for the final putfield bb is already on the stack.
                                matched[4] = true;
                                Label eager = code.newLabel();
                                code.invokestatic(CD_ACCEL, "useLazySectionBb", lazy);
                                code.ifeq(eager);
                                code.aconst_null();
                                code.putfield(cdSelf, "bb", cdAabb);
                                code.return_();
                                code.labelBinding(eager);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("getBoundingBox".equals(name) && "()Lnet/minecraft/world/phys/AABB;".equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                                matched[5] = true;
                                Label haveBox = code.newLabel();
                                code.dup();
                                code.aload(0);
                                code.getfield(cdSelf, "sectionNode", ConstantDescs.CD_long);
                                code.invokestatic(CD_ACCEL, "isSectionBbCurrent",
                                    MethodTypeDesc.of(ConstantDescs.CD_boolean, cdAabb, ConstantDescs.CD_long));
                                code.ifne(haveBox);
                                code.pop();
                                code.aload(0);
                                code.getfield(cdSelf, "sectionNode", ConstantDescs.CD_long);
                                code.invokestatic(CD_ACCEL, "materializeSectionBb",
                                    MethodTypeDesc.of(cdAabb, ConstantDescs.CD_long));
                                code.dup();
                                code.aload(0);
                                code.swap();
                                code.putfield(cdSelf, "bb", cdAabb);
                                code.labelBinding(haveBox);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("setSectionMesh".equals(name) && setMeshDesc.equals(desc)) {
                        matched[0] = true;
                        MethodTypeDesc repDesc = MethodTypeDesc.ofDescriptor(
                            "(Lnet/minecraft/client/renderer/chunk/SectionMesh;"
                            + "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;)V");
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                                code.dup();
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onSectionMeshReplaced", repDesc);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("reset".equals(name) && "()V".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.aconst_null();
                                code.putfield(cdSelf, FIELD_META, ConstantDescs.CD_Object);
                                Label keepBb = code.newLabel();
                                code.invokestatic(CD_ACCEL, "useLazySectionBb", lazy);
                                code.ifeq(keepBb);
                                code.aload(0);
                                code.aconst_null();
                                code.putfield(cdSelf, "bb", cdAabb);
                                code.labelBinding(keepBb);
                                code.invokestatic(
                                    CD_ACCEL, "bumpMeshAndOccEpoch", MethodTypeDesc.of(ConstantDescs.CD_void)
                                );
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("vertexBufferUploadCallback".equals(name) && vbCbDesc.equals(desc)) {
                        matched[2] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.getfield(cdSelf, "this$0", cdDisp);
                                code.aload(1);
                                code.aload(2);
                                code.iconst_0();
                                code.invokestatic(CD_ACCEL, "onLayerBufferUploaded", onUploadDesc);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("indexBufferUploadCallback".equals(name) && ibCbDesc.equals(desc)) {
                        matched[3] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.getfield(cdSelf, "this$0", cdDisp);
                                code.aload(1);
                                code.aload(2);
                                code.iconst_1();
                                code.invokestatic(CD_ACCEL, "onLayerBufferUploaded", onUploadDesc);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_META_HOLDER);
                }
                if (!already) {
                    emitMetaHolderMembers(cb, cdSelf, true);
                }
            }
        });
        require(matched[0], CLS_RENDER_SECTION, "setSectionMesh");
        require(matched[1], CLS_RENDER_SECTION, "reset");
        require(matched[2], CLS_RENDER_SECTION, "vertexBufferUploadCallback");
        require(matched[3], CLS_RENDER_SECTION, "indexBufferUploadCallback");
        require(matched[4], CLS_RENDER_SECTION, "setSectionNode new AABB");
        require(matched[5], CLS_RENDER_SECTION, "getBoundingBox");
        return out;
    }

    private static byte[] patchUberBuffer(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_UBER_BUFFER);
        String addDesc = "(Ljava/lang/Object;Lcom/mojang/blaze3d/vertex/UberGpuBuffer$UploadCallback;"
            + "Ljava/nio/ByteBuffer;)Z";
        String uploadDesc = "(Lcom/mojang/renderpearl/api/device/GpuDevice;"
            + "Lcom/mojang/blaze3d/vertex/StagingBuffer$Uploader;)Z";
        MethodTypeDesc onFreeDesc = MethodTypeDesc.ofDescriptor("(ILjava/lang/Object;)V");
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$UberTagHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[5];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_UBER_TAG_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("addAllocation".equals(name) && addDesc.equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.iconst_1();
                                code.putfield(cdSelf, FIELD_DIRTY, ConstantDescs.CD_boolean);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("removeAllocation".equals(name) && "(Ljava/lang/Object;)V".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.iconst_1();
                                code.putfield(cdSelf, FIELD_DIRTY, ConstantDescs.CD_boolean);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("freeAllocation".equals(name) && "(Ljava/lang/Object;)V".equals(desc)) {
                        matched[2] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.getfield(cdSelf, FIELD_TAG, ConstantDescs.CD_int);
                                code.aload(1);
                                code.invokestatic(CD_ACCEL, "onUberFree", onFreeDesc);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("uploadStagedAllocations".equals(name) && uploadDesc.equals(desc)) {
                        matched[3] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.IRETURN) {
                                // Keep dirty=true when a heap was created or reclaimed so a second
                                // completely-free heap is still checked next frame.
                                code.dup();
                                code.aload(0);
                                code.swap();
                                code.putfield(cdSelf, FIELD_DIRTY, ConstantDescs.CD_boolean);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("close".equals(name) && "()V".equals(desc)) {
                        matched[4] = true;
                        cb.transformMethod(mm, prependVoidStatic(CD_ACCEL, "bumpMeshAndOccEpoch"));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_UBER_TAG_HOLDER);
                }
                if (!already) {
                    emitUberTagHolderMembers(cb, cdSelf);
                }
            }
        });
        require(matched[0], CLS_UBER_BUFFER, "addAllocation");
        require(matched[1], CLS_UBER_BUFFER, "removeAllocation");
        require(matched[2], CLS_UBER_BUFFER, "freeAllocation");
        require(matched[3], CLS_UBER_BUFFER, "uploadStagedAllocations");
        require(matched[4], CLS_UBER_BUFFER, "close");
        return out;
    }

    private static byte[] patchSectionBufferBuilder(ClassFile cf, ClassModel model) {
        String regDesc = "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)I";
        String writeDesc = "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)V";
        if (hasMethodInvoke(model, "getOrRegisterBakedQuad", regDesc, ACCEL, "tryGetOrRegisterBakedQuad")) {
            return null;
        }
        require(hasInstanceField(model, "bakedQuads", "Ljava/util/ArrayList;"),
            CLS_SECTION_BUILDER, "field bakedQuads");
        require(hasInstanceField(model, "bakedQuadCache", "Lit/unimi/dsi/fastutil/objects/Object2IntMap;"),
            CLS_SECTION_BUILDER, "field bakedQuadCache");
        require(hasInstanceField(model, "layer", "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"),
            CLS_SECTION_BUILDER, "field layer");
        require(hasInstanceField(model, "buffer", "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;"),
            CLS_SECTION_BUILDER, "field buffer");
        require(hasInstanceField(model, "primitiveTopology", "Lcom/mojang/renderpearl/api/pipeline/PrimitiveTopology;"),
            CLS_SECTION_BUILDER, "field primitiveTopology");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_SECTION_BUILDER);
        ClassDesc cdBuf = ClassDesc.ofInternalName("com/mojang/blaze3d/vertex/ByteBufferBuilder");
        ClassDesc cdLayer = ClassDesc.ofInternalName("net/minecraft/client/renderer/chunk/ChunkSectionLayer");
        ClassDesc cdTopo = ClassDesc.ofInternalName("com/mojang/renderpearl/api/pipeline/PrimitiveTopology");
        ClassDesc cdList = ClassDesc.ofInternalName("java/util/ArrayList");
        ClassDesc cdObj2IntMap = ClassDesc.ofInternalName("it/unimi/dsi/fastutil/objects/Object2IntMap");
        MethodTypeDesc tryRegDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;"
                + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                + "Ljava/util/ArrayList;"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
                + "Lit/unimi/dsi/fastutil/objects/Object2IntMap;)I"
        );
        MethodTypeDesc buildStartDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;)V"
        );
        MethodTypeDesc buildEndDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/MeshData;"
                + "Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
                + "Lcom/mojang/renderpearl/api/pipeline/PrimitiveTopology;"
                + "Ljava/util/ArrayList;)V"
        );
        MethodTypeDesc tryWriteDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;"
                + "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;"
                + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;)Z"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[3];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_META_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("getOrRegisterBakedQuad".equals(name) && regDesc.equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                code.aload(0);
                                code.aload(1);
                                code.aload(0);
                                code.getfield(cdSelf, "bakedQuads", cdList);
                                code.aload(0);
                                code.getfield(cdSelf, "layer", cdLayer);
                                code.aload(0);
                                code.getfield(cdSelf, "bakedQuadCache", cdObj2IntMap);
                                code.invokestatic(CD_ACCEL, "tryGetOrRegisterBakedQuad", tryRegDesc);
                                code.dup();
                                code.iflt(fallback);
                                code.ireturn();
                                code.labelBinding(fallback);
                                code.pop();
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("build".equals(name) && "()Lcom/mojang/blaze3d/vertex/MeshData;".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onSectionBufferBuildStart", buildStartDesc);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                                    code.dup();
                                    code.aload(0);
                                    code.aload(0);
                                    code.getfield(cdSelf, "layer", cdLayer);
                                    code.aload(0);
                                    code.getfield(cdSelf, "primitiveTopology", cdTopo);
                                    code.aload(0);
                                    code.getfield(cdSelf, "bakedQuads", cdList);
                                    code.invokestatic(CD_ACCEL, "onSectionBufferBuilt", buildEndDesc);
                                }
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("writeBakedQuad".equals(name) && writeDesc.equals(desc)) {
                        matched[2] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                code.aload(0);
                                code.aload(0);
                                code.getfield(cdSelf, "buffer", cdBuf);
                                code.aload(1);
                                code.invokestatic(CD_ACCEL, "tryWriteCompactBakedQuad", tryWriteDesc);
                                code.ifeq(fallback);
                                code.return_();
                                code.labelBinding(fallback);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_META_HOLDER);
                }
                if (!already) {
                    emitMetaHolderMembers(cb, cdSelf, false);
                }
            }
        });
        require(matched[0], CLS_SECTION_BUILDER, "getOrRegisterBakedQuad");
        require(matched[1], CLS_SECTION_BUILDER, "build");
        require(matched[2], CLS_SECTION_BUILDER, "writeBakedQuad");
        return out;
    }

    private static byte[] patchMeshData(ClassFile cf, ClassModel model) {
        String decodePerFaceDesc = "(Ljava/nio/ByteBuffer;ILnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
            + "Lcom/mojang/blaze3d/vertex/CompactVectorArray;I)V";
        MethodTypeDesc perFaceHookDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/nio/ByteBuffer;ILnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
                + "Lcom/mojang/blaze3d/vertex/CompactVectorArray;I)Z"
        );
        String decodeCentroidsDesc = "(Ljava/nio/ByteBuffer;ILcom/mojang/blaze3d/vertex/VertexFormat;"
            + "Lcom/mojang/blaze3d/vertex/CompactVectorArray;I)V";
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_MESH_DATA);
        ClassDesc cdBuffer = ClassDesc.of("java.nio.ByteBuffer");
        String access = "com/marrow/hostcore/Mc264TerrainHooks$MeshDataCompactAccess";
        if (hasInterface(model, access)) {
            return null;
        }
        MethodTypeDesc centroidsHookDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/nio/ByteBuffer;ILcom/mojang/blaze3d/vertex/VertexFormat;"
                + "Lcom/mojang/blaze3d/vertex/CompactVectorArray;I)Z"
        );
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof Interfaces inf) {
                matched[2] = true;
                emitInterfacesWith(cb, inf, ClassDesc.ofInternalName(access));
                cb.withField("marrow$compactBytes", ConstantDescs.CD_int, ClassFile.ACC_PRIVATE);
                cb.withMethodBody("marrow$compactVertexBytes", MethodTypeDesc.of(ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC, code -> code.aload(0)
                        .getfield(cdSelf, "marrow$compactBytes", ConstantDescs.CD_int).ireturn());
                cb.withMethodBody("marrow$setCompactVertexBytes",
                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int), ClassFile.ACC_PUBLIC,
                    code -> code.aload(0).iload(1).putfield(cdSelf, "marrow$compactBytes", ConstantDescs.CD_int).return_());
                return;
            }
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("vertexBuffer".equals(name) && "()Ljava/nio/ByteBuffer;".equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                            matched[3] = true;
                            Label skip = code.newLabel();
                            code.dup();
                            code.ifnull(skip);
                            code.aload(0);
                            code.getfield(cdSelf, "marrow$compactBytes", ConstantDescs.CD_int);
                            code.ifle(skip);
                            code.aload(0);
                            code.getfield(cdSelf, "marrow$compactBytes", ConstantDescs.CD_int);
                            code.invokevirtual(cdBuffer, "limit", MethodTypeDesc.of(cdBuffer, ConstantDescs.CD_int));
                            code.labelBinding(skip);
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("decodeQuadCentroidsFromPerFaceData".equals(name) && decodePerFaceDesc.equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            code.aload(0);
                            code.iload(1);
                            code.aload(2);
                            code.aload(3);
                            code.iload(4);
                            code.invokestatic(CD_ACCEL, "tryDecodeCompactQuadCentroids", perFaceHookDesc);
                            code.ifeq(fallback);
                            code.return_();
                            code.labelBinding(fallback);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("decodeQuadCentroids".equals(name) && decodeCentroidsDesc.equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            code.aload(0);
                            code.iload(1);
                            code.aload(2);
                            code.aload(3);
                            code.iload(4);
                            code.invokestatic(CD_TRANSLUCENT_SORT, "tryDecodeQuadCentroids", centroidsHookDesc);
                            code.ifeq(fallback);
                            code.return_();
                            code.labelBinding(fallback);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_MESH_DATA, "decodeQuadCentroidsFromPerFaceData");
        require(matched[1], CLS_MESH_DATA, "decodeQuadCentroids");
        require(matched[2], CLS_MESH_DATA, "interfaces");
        require(matched[3], CLS_MESH_DATA, "vertexBuffer");
        return out;
    }

    private static boolean hasMethodInvoke(
        ClassModel model,
        String methodName,
        String methodDesc,
        String ownerInternal,
        String targetName
    ) {
        for (MethodModel mm : model.methods()) {
            if (mm.code().isEmpty()
                || !methodName.equals(mm.methodName().stringValue())
                || !methodDesc.equals(mm.methodType().stringValue())) {
                continue;
            }
            for (CodeElement el : mm.code().orElseThrow()) {
                if (el instanceof InvokeInstruction inv
                    && ownerInternal.equals(inv.owner().asInternalName())
                    && targetName.equals(inv.name().stringValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static byte[] patchMeshDataSortState(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_MESH_DATA_SORT_STATE);
        ClassDesc cdCentroids = ClassDesc.ofInternalName(CLS_COMPACT_VECTOR_ARRAY);
        ClassDesc cdIndexType = ClassDesc.ofInternalName("com/mojang/renderpearl/api/pipeline/IndexType");
        require(hasInstanceField(model, "centroids", "Lcom/mojang/blaze3d/vertex/CompactVectorArray;"),
            CLS_MESH_DATA_SORT_STATE, "field centroids");
        require(hasInstanceField(model, "indexType", "Lcom/mojang/renderpearl/api/pipeline/IndexType;"),
            CLS_MESH_DATA_SORT_STATE, "field indexType");

        ClassDesc cdResult = ClassDesc.ofInternalName("com/mojang/blaze3d/vertex/ByteBufferBuilder$Result");
        String buildDesc = "(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;"
            + "Lcom/mojang/blaze3d/vertex/VertexSorting;)"
            + "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder$Result;";
        if (hasMethodInvoke(model, "buildSortedIndexBuffer", buildDesc, TRANSLUCENT_SORT, "tryBuildSortedIndexBuffer")) {
            return null;
        }
        MethodTypeDesc buildHookDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/CompactVectorArray;"
                + "Lcom/mojang/renderpearl/api/pipeline/IndexType;"
                + "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;"
                + "Lcom/mojang/blaze3d/vertex/VertexSorting;)"
                + "Ljava/lang/Object;"
        );
        String writeDesc = "(Ljava/nio/ByteBuffer;Lcom/mojang/blaze3d/vertex/VertexSorting;)V";
        MethodTypeDesc writeHookDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/CompactVectorArray;"
                + "Lcom/mojang/renderpearl/api/pipeline/IndexType;"
                + "Ljava/nio/ByteBuffer;"
                + "Lcom/mojang/blaze3d/vertex/VertexSorting;)Z"
        );
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("buildSortedIndexBuffer".equals(name) && buildDesc.equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            code.aload(0);
                            code.getfield(cdSelf, "centroids", cdCentroids);
                            code.aload(0);
                            code.getfield(cdSelf, "indexType", cdIndexType);
                            code.aload(1);
                            code.aload(2);
                            code.invokestatic(CD_TRANSLUCENT_SORT, "tryBuildSortedIndexBuffer", buildHookDesc);
                            code.dup();
                            code.getstatic(CD_TRANSLUCENT_SORT, "UNHANDLED", ConstantDescs.CD_Object);
                            code.if_acmpeq(fallback);
                            code.checkcast(cdResult);
                            code.areturn();
                            code.labelBinding(fallback);
                            code.pop();
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("writeSortedIndexBuffer".equals(name) && writeDesc.equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            code.aload(0);
                            code.getfield(cdSelf, "centroids", cdCentroids);
                            code.aload(0);
                            code.getfield(cdSelf, "indexType", cdIndexType);
                            code.aload(1);
                            code.aload(2);
                            code.invokestatic(CD_TRANSLUCENT_SORT, "tryWriteSortedIndexBuffer", writeHookDesc);
                            code.ifeq(fallback);
                            code.return_();
                            code.labelBinding(fallback);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_MESH_DATA_SORT_STATE, "buildSortedIndexBuffer");
        require(matched[1], CLS_MESH_DATA_SORT_STATE, "writeSortedIndexBuffer");
        return out;
    }

    private static byte[] patchVertexSorting(ClassFile cf, ClassModel model) {
        String fffDesc = "(FFF)Lcom/mojang/blaze3d/vertex/VertexSorting;";
        if (hasMethodInvoke(model, "byDistance", fffDesc, TRANSLUCENT_SORT, "tryCreateByDistance")) {
            return null;
        }
        String vecDesc = "(Lorg/joml/Vector3fc;)Lcom/mojang/blaze3d/vertex/VertexSorting;";
        String fnDesc = "(Lcom/mojang/blaze3d/vertex/VertexSorting$DistanceFunction;)"
            + "Lcom/mojang/blaze3d/vertex/VertexSorting;";
        MethodTypeDesc fffHookDesc = MethodTypeDesc.ofDescriptor(fffDesc);
        MethodTypeDesc vecHookDesc = MethodTypeDesc.ofDescriptor(vecDesc);
        MethodTypeDesc fnHookDesc = MethodTypeDesc.ofDescriptor(fnDesc);
        boolean[] matched = new boolean[3];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "byDistance".equals(mm.methodName().stringValue())) {
                String desc = mm.methodType().stringValue();
                if (fffDesc.equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            code.fload(0);
                            code.fload(1);
                            code.fload(2);
                            code.invokestatic(CD_TRANSLUCENT_SORT, "tryCreateByDistance", fffHookDesc);
                            code.dup();
                            code.ifnull(fallback);
                            code.areturn();
                            code.labelBinding(fallback);
                            code.pop();
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if (vecDesc.equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            code.aload(0);
                            code.invokestatic(CD_TRANSLUCENT_SORT, "tryCreateByDistance", vecHookDesc);
                            code.dup();
                            code.ifnull(fallback);
                            code.areturn();
                            code.labelBinding(fallback);
                            code.pop();
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if (fnDesc.equals(desc)) {
                    matched[2] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            code.aload(0);
                            code.invokestatic(CD_TRANSLUCENT_SORT, "tryCreateByFunction", fnHookDesc);
                            code.dup();
                            code.ifnull(fallback);
                            code.areturn();
                            code.labelBinding(fallback);
                            code.pop();
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_VERTEX_SORTING, "byDistance(FFF)");
        require(matched[1], CLS_VERTEX_SORTING, "byDistance(Vector3fc)");
        require(matched[2], CLS_VERTEX_SORTING, "byDistance(DistanceFunction)");
        return out;
    }

    private static byte[] patchCompactVectorArray(ClassFile cf, ClassModel model) {
        require(hasInstanceField(model, "contents", "[F"),
            CLS_COMPACT_VECTOR_ARRAY, "field contents");
        if (hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$CompactVectorAccess")) {
            return null;
        }
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_COMPACT_VECTOR_ARRAY);
        ClassDesc cdFloatArr = ClassDesc.ofDescriptor("[F");
        boolean[] sawIfaces = { false };
        return cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_COMPACT_VECTOR_ACCESS);
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_COMPACT_VECTOR_ACCESS);
                }
                cb.withMethodBody(
                    "marrow$contents",
                    MethodTypeDesc.of(cdFloatArr),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.getfield(cdSelf, "contents", cdFloatArr);
                        code.areturn();
                    }
                );
            }
        });
    }

    private static byte[] patchSectionCompiler(ClassFile cf, ClassModel model) {
        String compileDesc = "(Lnet/minecraft/core/SectionPos;"
            + "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;"
            + "Lcom/mojang/blaze3d/vertex/VertexSorting;"
            + "Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;";
        if (hasMethodInvoke(model, "compile", compileDesc, ACCEL, "tryCompileSectionFast")) {
            return null;
        }
        require(hasInstanceField(model, "ambientOcclusion", "Z"),
            CLS_SECTION_COMPILER, "field ambientOcclusion");
        require(hasInstanceField(model, "cutoutLeaves", "Z"),
            CLS_SECTION_COMPILER, "field cutoutLeaves");
        require(hasInstanceField(model, "blockModelSet", "Lnet/minecraft/client/renderer/block/BlockStateModelSet;"),
            CLS_SECTION_COMPILER, "field blockModelSet");
        require(hasInstanceField(model, "fluidModelSet", "Lnet/minecraft/client/renderer/block/FluidStateModelSet;"),
            CLS_SECTION_COMPILER, "field fluidModelSet");
        require(hasInstanceField(model, "blockColors", "Lnet/minecraft/client/color/block/BlockColors;"),
            CLS_SECTION_COMPILER, "field blockColors");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_SECTION_COMPILER);
        ClassDesc cdBlockModelSet = ClassDesc.ofInternalName("net/minecraft/client/renderer/block/BlockStateModelSet");
        ClassDesc cdFluidSet = ClassDesc.ofInternalName("net/minecraft/client/renderer/block/FluidStateModelSet");
        ClassDesc cdBlockColors = ClassDesc.ofInternalName("net/minecraft/client/color/block/BlockColors");
        String resultsInternal = "net/minecraft/client/renderer/chunk/SectionCompiler$Results";
        String fluidTessDesc = "(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
            + "Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/client/renderer/block/FluidRenderer$Output;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/world/level/material/FluidState;)V";
        String fluidTessRedirectDesc = "(Lnet/minecraft/client/renderer/block/FluidRenderer;"
            + fluidTessDesc.substring(1);
        MethodTypeDesc fastCompileDesc = MethodTypeDesc.ofDescriptor(
            "(ZZLnet/minecraft/client/renderer/block/BlockStateModelSet;"
                + "Lnet/minecraft/client/renderer/block/FluidStateModelSet;"
                + "Lnet/minecraft/client/color/block/BlockColors;"
                + "Lnet/minecraft/core/SectionPos;"
                + "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;"
                + "Lcom/mojang/blaze3d/vertex/VertexSorting;"
                + "Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)"
                + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;"
        );
        MethodTypeDesc startDesc = MethodTypeDesc.ofDescriptor("(Lnet/minecraft/core/SectionPos;)[B");
        MethodTypeDesc opaqueDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/core/BlockPos;[BLnet/minecraft/world/level/block/state/BlockState;)V"
        );
        MethodTypeDesc fluidDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/block/FluidStateModelSet;"
                + "Lnet/minecraft/world/level/material/FluidState;)V"
        );
        MethodTypeDesc endDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;)V"
        );
        boolean[] matched = new boolean[5];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "compile".equals(mm.methodName().stringValue())
                && compileDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    private int occSlot = -1;
                    private int stateSlot = -1;
                    private boolean injectedFast;

                    @Override
                    public void atStart(CodeBuilder code) {
                        occSlot = code.allocateLocal(TypeKind.REFERENCE);
                        stateSlot = code.allocateLocal(TypeKind.REFERENCE);
                        code.aconst_null();
                        code.astore(occSlot);
                        code.aconst_null();
                        code.astore(stateSlot);
                    }

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        if (!injectedFast && el instanceof NewObjectInstruction noi
                            && resultsInternal.equals(noi.className().asInternalName())) {
                            injectedFast = true;
                            matched[4] = true;
                            Label fallback = code.newLabel();
                            code.aload(0);
                            code.getfield(cdSelf, "ambientOcclusion", ConstantDescs.CD_boolean);
                            code.aload(0);
                            code.getfield(cdSelf, "cutoutLeaves", ConstantDescs.CD_boolean);
                            code.aload(0);
                            code.getfield(cdSelf, "blockModelSet", cdBlockModelSet);
                            code.aload(0);
                            code.getfield(cdSelf, "fluidModelSet", cdFluidSet);
                            code.aload(0);
                            code.getfield(cdSelf, "blockColors", cdBlockColors);
                            code.aload(1);
                            code.aload(2);
                            code.aload(3);
                            code.aload(4);
                            code.invokestatic(CD_ACCEL, "tryCompileSectionFast", fastCompileDesc);
                            code.dup();
                            code.ifnull(fallback);
                            code.areturn();
                            code.labelBinding(fallback);
                            code.pop();
                            code.aload(1);
                            code.invokestatic(CD_ACCEL, "onSectionCompileStart", startDesc);
                            code.astore(occSlot);
                        }
                        if (isInvoke(el, "net/minecraft/world/level/block/state/BlockState", "isSolidRender", "()Z")) {
                            matched[2] = true;
                            code.dup();
                            code.astore(stateSlot);
                        } else if (isInvoke(el, "net/minecraft/client/renderer/chunk/VisGraph", "setOpaque", "(Lnet/minecraft/core/BlockPos;)V")) {
                            matched[3] = true;
                            Label skipOcc = code.newLabel();
                            code.aload(occSlot);
                            code.ifnull(skipOcc);
                            code.dup();
                            code.aload(occSlot);
                            code.aload(stateSlot);
                            code.invokestatic(CD_ACCEL, "onSectionOpaqueBlock", opaqueDesc);
                            code.labelBinding(skipOcc);
                        } else if (isInvoke(el, "net/minecraft/client/renderer/block/FluidRenderer", "tesselate", fluidTessDesc)
                            || isInvoke(el, Mc264Hooks.FLUIDS_CLIENT, "onTesselateFluid", fluidTessRedirectDesc)) {
                            matched[1] = true;
                            // Top of stack is FluidState; peek it without touching local slots.
                            code.dup();
                            code.aload(0);
                            code.getfield(cdSelf, "fluidModelSet", cdFluidSet);
                            code.swap();
                            code.invokestatic(CD_ACCEL, "onSectionFluid", fluidDesc);
                        } else if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                            code.dup();
                            code.invokestatic(CD_ACCEL, "onSectionCompileEnd", endDesc);
                        }
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_SECTION_COMPILER, "compile");
        require(matched[1], CLS_SECTION_COMPILER, "FluidRenderer.tesselate");
        require(matched[2], CLS_SECTION_COMPILER, "BlockState.isSolidRender");
        require(matched[3], CLS_SECTION_COMPILER, "VisGraph.setOpaque");
        require(matched[4], CLS_SECTION_COMPILER, "new SectionCompiler$Results");
        return out;
    }

    private static byte[] patchRenderSectionRegion(ClassFile cf, ClassModel model) {
        if (hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$RegionAccess")) {
            return null;
        }
        require(hasInstanceField(model, "minSectionX", "I"),
            CLS_RENDER_SECTION_REGION, "field minSectionX");
        require(hasInstanceField(model, "minSectionY", "I"),
            CLS_RENDER_SECTION_REGION, "field minSectionY");
        require(hasInstanceField(model, "minSectionZ", "I"),
            CLS_RENDER_SECTION_REGION, "field minSectionZ");
        require(hasInstanceField(model, "sections", "[Lnet/minecraft/client/renderer/chunk/SectionCopy;"),
            CLS_RENDER_SECTION_REGION, "field sections");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_RENDER_SECTION_REGION);
        ClassDesc cdSections = ClassDesc.ofDescriptor("[Lnet/minecraft/client/renderer/chunk/SectionCopy;");
        String getStateDesc = "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;";
        String getFluidDesc = "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;";
        MethodTypeDesc tryGetStateDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/Object;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"
        );
        MethodTypeDesc tryGetFluidDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/Object;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;"
        );
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_REGION_ACCESS);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("getBlockState".equals(name) && getStateDesc.equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                Label popFallback = code.newLabel();
                                code.aload(0);
                                code.getfield(cdSelf, FIELD_REGION_CACHE, ConstantDescs.CD_Object);
                                code.dup();
                                code.ifnull(popFallback);
                                code.aload(1);
                                code.invokestatic(CD_ACCEL, "tryGetRegionBlockState", tryGetStateDesc);
                                code.dup();
                                code.ifnull(popFallback);
                                code.areturn();
                                code.labelBinding(popFallback);
                                code.pop();
                                code.labelBinding(fallback);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("getFluidState".equals(name) && getFluidDesc.equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                Label popFallback = code.newLabel();
                                code.aload(0);
                                code.getfield(cdSelf, FIELD_REGION_CACHE, ConstantDescs.CD_Object);
                                code.dup();
                                code.ifnull(popFallback);
                                code.aload(1);
                                code.invokestatic(CD_ACCEL, "tryGetRegionFluidState", tryGetFluidDesc);
                                code.dup();
                                code.ifnull(popFallback);
                                code.areturn();
                                code.labelBinding(popFallback);
                                code.pop();
                                code.labelBinding(fallback);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_REGION_ACCESS);
                }
                cb.withField(FIELD_REGION_CACHE, ConstantDescs.CD_Object, ClassFile.ACC_PUBLIC);
                cb.withMethodBody("marrow$minSectionX", MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "minSectionX", ConstantDescs.CD_int);
                    code.ireturn();
                });
                cb.withMethodBody("marrow$minSectionY", MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "minSectionY", ConstantDescs.CD_int);
                    code.ireturn();
                });
                cb.withMethodBody("marrow$minSectionZ", MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "minSectionZ", ConstantDescs.CD_int);
                    code.ireturn();
                });
                cb.withMethodBody("marrow$sections", MethodTypeDesc.ofDescriptor("()[Ljava/lang/Object;"), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "sections", cdSections);
                    code.areturn();
                });
                cb.withMethodBody("marrow$getRegionCache", MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, FIELD_REGION_CACHE, ConstantDescs.CD_Object);
                    code.areturn();
                });
                cb.withMethodBody(
                    "marrow$setRegionCache",
                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.aload(1);
                        code.putfield(cdSelf, FIELD_REGION_CACHE, ConstantDescs.CD_Object);
                        code.return_();
                    }
                );
            }
        });
        require(matched[0], CLS_RENDER_SECTION_REGION, "getBlockState");
        require(matched[1], CLS_RENDER_SECTION_REGION, "getFluidState");
        return out;
    }

    private static byte[] patchSectionCopy(ClassFile cf, ClassModel model) {
        if (hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$SectionCopyAccess")) {
            return null;
        }
        require(hasInstanceField(model, "section", "Lnet/minecraft/world/level/chunk/PalettedContainer;"),
            CLS_SECTION_COPY, "field section");
        require(hasInstanceField(model, "blockEntities", "Ljava/util/Map;"),
            CLS_SECTION_COPY, "field blockEntities");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_SECTION_COPY);
        ClassDesc cdPalette = ClassDesc.ofInternalName("net/minecraft/world/level/chunk/PalettedContainer");
        ClassDesc cdMap = ClassDesc.ofInternalName("java/util/Map");
        String copyDesc = "(Ljava/util/Map;)Lcom/google/common/collect/ImmutableMap;";
        boolean[] sawIfaces = { false };
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_SECTION_COPY_ACCESS);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()
                    && "<init>".equals(mm.methodName().stringValue())
                    && "(Lnet/minecraft/world/level/chunk/LevelChunk;I)V".equals(mm.methodType().stringValue())) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (isInvoke(el, "com/google/common/collect/ImmutableMap", "copyOf", copyDesc)) {
                            matched[0] = true;
                            code.invokestatic(CD_ACCEL, "copyBlockEntities", MethodTypeDesc.ofDescriptor(copyDesc));
                            return;
                        }
                        code.with(el);
                    }));
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_SECTION_COPY_ACCESS);
                }
                cb.withMethodBody("marrow$section", MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "section", cdPalette);
                    code.areturn();
                });
                cb.withMethodBody("marrow$blockEntities", MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "blockEntities", cdMap);
                    code.areturn();
                });
            }
        });
        require(matched[0], CLS_SECTION_COPY, "ImmutableMap.copyOf");
        return out;
    }

    private static byte[] patchBlockModelLighter(ClassFile cf, ClassModel model) {
        String prepAoDesc = "(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
            + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V";
        if (hasMethodInvoke(model, "prepareQuadAmbientOcclusion", prepAoDesc, ACCEL, "tryPrepareQuadAoFast")) {
            return null;
        }
        require(hasInstanceField(model, "cache", "Lnet/minecraft/client/renderer/block/BlockModelLighter$Cache;"),
            CLS_BLOCK_MODEL_LIGHTER, "field cache");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_BLOCK_MODEL_LIGHTER);
        ClassDesc cdCache = ClassDesc.ofInternalName(CLS_LIGHT_CACHE);
        MethodTypeDesc tryAoDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/Object;"
                + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                + "Lnet/minecraft/world/level/block/state/BlockState;"
                + "Lnet/minecraft/core/BlockPos;"
                + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                + "Lcom/mojang/blaze3d/vertex/QuadInstance;)Z"
        );
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "prepareQuadAmbientOcclusion".equals(mm.methodName().stringValue())
                && prepAoDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        Label fallback = code.newLabel();
                        code.aload(0);
                        code.getfield(cdSelf, "cache", cdCache);
                        code.aload(1);
                        code.aload(2);
                        code.aload(3);
                        code.aload(4);
                        code.aload(5);
                        code.invokestatic(CD_ACCEL, "tryPrepareQuadAoFast", tryAoDesc);
                        code.ifeq(fallback);
                        code.return_();
                        code.labelBinding(fallback);
                    }

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_BLOCK_MODEL_LIGHTER, "prepareQuadAmbientOcclusion");
        return out;
    }

    private static byte[] patchModelBlockRenderer(ClassFile cf, ClassModel model) {
        if (hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$ModelRendererAccess")) {
            return null;
        }
        require(hasInstanceField(model, "lighter", "Lnet/minecraft/client/renderer/block/BlockModelLighter;"),
            CLS_MODEL_BLOCK_RENDERER, "field lighter");
        require(hasInstanceField(model, "ambientOcclusion", "Z"),
            CLS_MODEL_BLOCK_RENDERER, "field ambientOcclusion");
        require(hasInstanceField(model, "cull", "Z"),
            CLS_MODEL_BLOCK_RENDERER, "field cull");
        require(hasInstanceField(model, "blockColors", "Lnet/minecraft/client/color/block/BlockColors;"),
            CLS_MODEL_BLOCK_RENDERER, "field blockColors");
        require(hasInstanceField(model, "quadInstance", "Lcom/mojang/blaze3d/vertex/QuadInstance;"),
            CLS_MODEL_BLOCK_RENDERER, "field quadInstance");
        require(hasInstanceField(model, "scratchPos", "Lnet/minecraft/core/BlockPos$MutableBlockPos;"),
            CLS_MODEL_BLOCK_RENDERER, "field scratchPos");

        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_MODEL_BLOCK_RENDERER);
        ClassDesc cdLighter = ClassDesc.ofInternalName("net/minecraft/client/renderer/block/BlockModelLighter");
        ClassDesc cdColors = ClassDesc.ofInternalName("net/minecraft/client/color/block/BlockColors");
        ClassDesc cdQi = ClassDesc.ofInternalName("com/mojang/blaze3d/vertex/QuadInstance");
        ClassDesc cdMutPos = ClassDesc.ofInternalName("net/minecraft/core/BlockPos$MutableBlockPos");

        String tessDesc = "(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
            + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
            + "Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V";
        MethodTypeDesc tryTessDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/block/ModelBlockRenderer;"
                + "Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
                + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                + "Lnet/minecraft/core/BlockPos;"
                + "Lnet/minecraft/world/level/block/state/BlockState;"
                + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)Z"
        );
        String faceDesc = "(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/core/Direction;"
            + "Lnet/minecraft/core/BlockPos;)Z";
        MethodTypeDesc tryFaceDesc = MethodTypeDesc.ofDescriptor(
            "(ZLnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                + "Lnet/minecraft/world/level/block/state/BlockState;"
                + "Lnet/minecraft/core/Direction;"
                + "Lnet/minecraft/core/BlockPos;)I"
        );

        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_MODEL_RENDERER_ACCESS);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("tesselateBlock".equals(name) && tessDesc.equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                code.aload(0);
                                code.aload(1);
                                code.fload(2);
                                code.fload(3);
                                code.fload(4);
                                code.aload(5);
                                code.aload(6);
                                code.aload(7);
                                code.aload(8);
                                code.lload(9);
                                code.invokestatic(CD_BLOCK_MODEL_ACCEL, "tryTesselateBlockFast", tryTessDesc);
                                code.ifeq(fallback);
                                code.return_();
                                code.labelBinding(fallback);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("shouldRenderFace".equals(name) && faceDesc.equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                code.aload(0);
                                code.getfield(cdSelf, "cull", ConstantDescs.CD_boolean);
                                code.aload(1);
                                code.aload(2);
                                code.aload(3);
                                code.aload(4);
                                code.invokestatic(CD_BLOCK_MODEL_ACCEL, "tryShouldRenderFaceFast", tryFaceDesc);
                                code.dup();
                                code.iflt(fallback);
                                code.ireturn();
                                code.labelBinding(fallback);
                                code.pop();
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_MODEL_RENDERER_ACCESS);
                }
                cb.withMethodBody("marrow$lighter", MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "lighter", cdLighter);
                    code.areturn();
                });
                cb.withMethodBody("marrow$ambientOcclusion", MethodTypeDesc.of(ConstantDescs.CD_boolean), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "ambientOcclusion", ConstantDescs.CD_boolean);
                    code.ireturn();
                });
                cb.withMethodBody("marrow$cull", MethodTypeDesc.of(ConstantDescs.CD_boolean), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "cull", ConstantDescs.CD_boolean);
                    code.ireturn();
                });
                cb.withMethodBody("marrow$blockColors", MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "blockColors", cdColors);
                    code.areturn();
                });
                cb.withMethodBody("marrow$quadInstance", MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "quadInstance", cdQi);
                    code.areturn();
                });
                cb.withMethodBody("marrow$scratchPos", MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "scratchPos", cdMutPos);
                    code.areturn();
                });
            }
        });
        require(matched[0], CLS_MODEL_BLOCK_RENDERER, "tesselateBlock");
        require(matched[1], CLS_MODEL_BLOCK_RENDERER, "shouldRenderFace");
        return out;
    }

    private static byte[] patchWeightedVariants(ClassFile cf, ClassModel model) {
        if (hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$WeightedVariantsAccess")) {
            return null;
        }
        require(hasInstanceField(model, "list", "Lnet/minecraft/util/random/WeightedList;"),
            CLS_WEIGHTED_VARIANTS, "field list");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_WEIGHTED_VARIANTS);
        ClassDesc cdWeightedList = ClassDesc.ofInternalName("net/minecraft/util/random/WeightedList");
        boolean[] sawIfaces = { false };
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_WEIGHTED_VARIANTS_ACCESS);
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_WEIGHTED_VARIANTS_ACCESS);
                }
                cb.withMethodBody("marrow$weightedList", MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdSelf, "list", cdWeightedList);
                    code.areturn();
                });
            }
        });
        return out;
    }

    private static byte[] patchLightCache(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_LIGHT_CACHE);
        String shadeDesc = "(Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
            + "Lnet/minecraft/core/BlockPos;)F";
        String packedDesc = "(Lnet/minecraft/world/level/BlockAndLightGetter;Lnet/minecraft/core/BlockPos;)I";
        MethodTypeDesc selfVoid = MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V");
        MethodTypeDesc tryShadeDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/Object;Lnet/minecraft/world/level/block/state/BlockState;"
                + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                + "Lnet/minecraft/core/BlockPos;)F"
        );
        MethodTypeDesc tryPackedDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/Object;Lnet/minecraft/world/level/BlockAndLightGetter;"
                + "Lnet/minecraft/core/BlockPos;)I"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_META_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("enable".equals(name) && "()V".equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onLightCacheEnable", selfVoid);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("disable".equals(name) && "()V".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onLightCacheDisable", selfVoid);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("getShadeBrightness".equals(name) && shadeDesc.equals(desc)) {
                        matched[2] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                Label popFallback = code.newLabel();
                                code.aload(0);
                                code.getfield(cdSelf, "enabled", ConstantDescs.CD_boolean);
                                code.ifeq(fallback);
                                code.aload(0);
                                code.aload(1);
                                code.aload(2);
                                code.aload(3);
                                code.invokestatic(CD_ACCEL, "tryGetShadeBrightness", tryShadeDesc);
                                code.dup();
                                code.invokestatic(
                                    ConstantDescs.CD_Float, "isNaN", MethodTypeDesc.ofDescriptor("(F)Z")
                                );
                                code.ifne(popFallback);
                                code.freturn();
                                code.labelBinding(popFallback);
                                code.pop();
                                code.labelBinding(fallback);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("lambda$new$2".equals(name) && packedDesc.equals(desc)) {
                        matched[3] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                code.aload(0);
                                code.aload(1);
                                code.aload(2);
                                code.invokestatic(CD_ACCEL, "tryGetPackedBrightness", tryPackedDesc);
                                code.dup();
                                code.loadConstant(Integer.MAX_VALUE);
                                code.if_icmpeq(fallback);
                                code.ireturn();
                                code.labelBinding(fallback);
                                code.pop();
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_META_HOLDER);
                }
                if (!already) {
                    emitMetaHolderMembers(cb, cdSelf, false);
                }
            }
        });
        require(matched[0], CLS_LIGHT_CACHE, "enable");
        require(matched[1], CLS_LIGHT_CACHE, "disable");
        require(matched[2], CLS_LIGHT_CACHE, "getShadeBrightness");
        require(matched[3], CLS_LIGHT_CACHE, "lambda$new$2");
        return out;
    }

    private static byte[] patchUpdateTracker(ClassFile cf, ClassModel model) {
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "<init>".equals(mm.methodName().stringValue())
                && "(Lnet/minecraft/world/level/LevelHeightAccessor;I)V".equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, appendVoidStatic(CD_ACCEL, "bumpDirtyMutationEpoch"));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_UPDATE_TRACKER, "<init>");
        return out;
    }

    private static byte[] patchDirtyState(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_DIRTY_STATE);
        MethodTypeDesc voidMtd = MethodTypeDesc.of(ConstantDescs.CD_void);
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("setDirty".equals(name) && "(Z)V".equals(desc)) {
                    matched[0] = true;
                    MethodTypeDesc nodeMtd = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_long);
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (el instanceof ReturnInstruction) {
                            // Publish after isDirty/isDirtyFromPlayer are written so readers seeing
                            // the bumped epoch observe the updated dirty state.
                            code.aload(0);
                            code.getfield(cdSelf, "sectionNode", ConstantDescs.CD_long);
                            code.invokestatic(CD_ACCEL, "onSectionMarkedDirty", nodeMtd);
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("setSectionNode".equals(name) && "(J)V".equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label same = code.newLabel();
                            code.aload(0);
                            code.getfield(cdSelf, "sectionNode", ConstantDescs.CD_long);
                            code.lload(1);
                            code.lcmp();
                            code.ifeq(same);
                            code.invokestatic(CD_ACCEL, "bumpDirtyMutationEpoch", voidMtd);
                            code.labelBinding(same);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_DIRTY_STATE, "setDirty");
        require(matched[1], CLS_DIRTY_STATE, "setSectionNode");
        return out;
    }

    private static byte[] patchLevelExtractor(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_LEVEL_EXTRACTOR);
        ClassDesc cdTracker = ClassDesc.ofInternalName(CLS_UPDATE_TRACKER);
        ClassDesc cdLevel = ClassDesc.ofInternalName("net/minecraft/client/multiplayer/ClientLevel");
        ClassDesc cdLr = ClassDesc.ofInternalName(CLS_LEVEL_RENDERER);
        ClassDesc cdLrs = ClassDesc.ofInternalName("net/minecraft/client/renderer/state/level/LevelRenderState");
        String extractDesc = "(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V";
        String rrcInternal = "net/minecraft/client/renderer/chunk/RenderRegionCache";
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/SectionUpdateTracker;"
                + "Lnet/minecraft/client/multiplayer/ClientLevel;"
                + "Lnet/minecraft/client/renderer/LevelRenderer;"
                + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;)Z"
        );
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "extract".equals(mm.methodName().stringValue())
                && extractDesc.equals(mm.methodType().stringValue())) {
                CodeModel cm = mm.code().orElseThrow();
                // Locate the exit label of the visibleSections dirty-scan loop immediately
                // following `new RenderRegionCache`.
                Label exitLabel = findDirtyScanExitLabel(cm, rrcInternal);
                require(exitLabel != null, CLS_LEVEL_EXTRACTOR, "extract dirty-scan loop exit label");
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    private boolean injected;

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        if (!injected && el instanceof NewObjectInstruction noi
                            && rrcInternal.equals(noi.className().asInternalName())) {
                            injected = true;
                            matched[0] = true;
                            code.aload(0);
                            code.getfield(cdSelf, "sectionUpdateTracker", cdTracker);
                            code.aload(0);
                            code.getfield(cdSelf, "level", cdLevel);
                            code.aload(0);
                            code.getfield(cdSelf, "levelRenderer", cdLr);
                            code.aload(0);
                            code.getfield(cdSelf, "levelRenderState", cdLrs);
                            code.invokestatic(CD_ACCEL, "tryExtractDirtySections", hookDesc);
                            code.ifne(exitLabel);
                        }
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_LEVEL_EXTRACTOR, "extract new RenderRegionCache");
        return out;
    }

    private static Label findDirtyScanExitLabel(CodeModel cm, String rrcInternal) {
        boolean sawNew = false;
        boolean sawHasNext = false;
        for (CodeElement el : cm) {
            if (!sawNew) {
                if (el instanceof NewObjectInstruction noi
                    && rrcInternal.equals(noi.className().asInternalName())) {
                    sawNew = true;
                }
            } else if (!sawHasNext) {
                if (isInvoke(el, "java/util/Iterator", "hasNext", "()Z")) {
                    sawHasNext = true;
                }
            } else if (el instanceof BranchInstruction bi && bi.opcode() == Opcode.IFEQ) {
                return bi.target();
            }
        }
        return null;
    }

    private static byte[] patchShaderManager(ClassFile cf, ClassModel model) {
        String loadShaderDesc = "(Lnet/minecraft/resources/Identifier;"
            + "Lnet/minecraft/server/packs/resources/Resource;"
            + "Lcom/mojang/renderpearl/api/pipeline/ShaderType;"
            + "Lcom/google/common/collect/ImmutableMap$Builder;)V";
        String loadIncludeDesc = "(Lnet/minecraft/resources/Identifier;"
            + "Lnet/minecraft/server/packs/resources/Resource;"
            + "Lcom/google/common/collect/ImmutableMap$Builder;)V";
        String createIncDesc = "(Lnet/minecraft/resources/Identifier;Ljava/lang/String;)"
            + "Lcom/mojang/blaze3d/pipeline/ShaderSource$CachedIncludeSource;";
        String applyDesc = "(Lcom/mojang/blaze3d/pipeline/PipelineBuilder;"
            + "Lnet/minecraft/client/renderer/ShaderManager$PendingResults;)V";
        String setCacheDesc = "(Lcom/mojang/blaze3d/pipeline/PipelineCache;)"
            + "Lcom/mojang/blaze3d/pipeline/PipelineCache;";
        MethodTypeDesc txShaderDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/String;Lnet/minecraft/resources/Identifier;"
                + "Lcom/mojang/renderpearl/api/pipeline/ShaderType;)Ljava/lang/String;"
        );
        MethodTypeDesc onApplyDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/pipeline/ShaderSource;)V"
        );
        ClassDesc cdPending = ClassDesc.ofInternalName("net/minecraft/client/renderer/ShaderManager$PendingResults");
        ClassDesc cdConfigs = ClassDesc.ofInternalName("net/minecraft/client/renderer/ShaderManager$Configs");

        String loadConfigsDesc = "(Lnet/minecraft/server/packs/resources/ResourceManager;)"
            + "Lnet/minecraft/client/renderer/ShaderManager$Configs;";
        MethodTypeDesc beginReloadDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/server/packs/resources/ResourceManager;)V"
        );
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("loadConfigs".equals(name) && loadConfigsDesc.equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.invokestatic(CD_SHADER_HOOKS, "beginReload", beginReloadDesc);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("loadShader".equals(name) && loadShaderDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        code.with(el);
                        if (isInvoke(el, "net/minecraft/server/packs/resources/Resource",
                            "readAllAsString", "()Ljava/lang/String;")) {
                            matched[0] = true;
                            code.aload(0);
                            code.aload(2);
                            code.invokestatic(CD_SHADER_ACCEL, "transformShaderSource", txShaderDesc);
                        }
                    }));
                    return;
                }
                if ("loadInclude".equals(name) && loadIncludeDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (isInvoke(el, "com/mojang/blaze3d/pipeline/ShaderSource$CachedIncludeSource",
                            "create", createIncDesc)) {
                            matched[1] = true;
                            code.invokestatic(
                                CD_SHADER_ACCEL, "createIncludeSource", MethodTypeDesc.ofDescriptor(createIncDesc)
                            );
                            return;
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("apply".equals(name) && applyDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        code.with(el);
                        if (isInvoke(el, "com/mojang/blaze3d/systems/RenderSystem",
                            "setCurrentPipelineCache", setCacheDesc)) {
                            matched[2] = true;
                            code.aload(2);
                            code.getfield(cdPending, "configs", cdConfigs);
                            code.invokestatic(CD_SHADER_ACCEL, "onShaderConfigsApplied", onApplyDesc);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_SHADER_MANAGER, "loadShader readAllAsString");
        require(matched[1], CLS_SHADER_MANAGER, "loadInclude CachedIncludeSource.create");
        require(matched[2], CLS_SHADER_MANAGER, "apply setCurrentPipelineCache");
        require(matched[3], CLS_SHADER_MANAGER, "loadConfigs");
        return out;
    }

    private static byte[] patchGlslCompiler(ClassFile cf, ClassModel model) {
        String compileDesc = "(Ljava/lang/String;Ljava/lang/String;"
            + "Lcom/mojang/renderpearl/api/pipeline/ShaderType;"
            + "Lnet/minecraft/client/renderer/ShaderDefines;"
            + "Lcom/mojang/blaze3d/pipeline/ShaderSource;"
            + "Lcom/mojang/renderpearl/api/device/DeviceInfo;)Ljava/nio/ByteBuffer;";
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/String;Lcom/mojang/renderpearl/api/pipeline/ShaderType;"
                + "Lnet/minecraft/client/renderer/ShaderDefines;"
                + "Lcom/mojang/renderpearl/api/device/DeviceInfo;)Ljava/lang/String;"
        );
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "compileToSpv".equals(mm.methodName().stringValue())
                && compileDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        code.aload(2);
                        code.aload(3);
                        code.aload(4);
                        code.aload(6);
                        code.invokestatic(CD_SHADER_ACCEL, "transformBeforeCompile", hookDesc);
                        code.astore(2);
                    }

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_GLSL_COMPILER, "compileToSpv");
        return out;
    }

    private static byte[] patchPipelineBuilder(ClassFile cf, ClassModel model) {
        String genDesc = "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
            + "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;"
            + "Lcom/mojang/blaze3d/pipeline/ShaderSource;)"
            + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$CreateInfo;";
        String compileDesc = "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
            + "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;"
            + "Lcom/mojang/blaze3d/pipeline/ShaderSource;)"
            + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$Pending;";
        MethodTypeDesc extendDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/util/List;Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
                + "Lcom/mojang/blaze3d/pipeline/ShaderSource;)Ljava/util/List;"
        );
        MethodTypeDesc retryDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$Pending;"
                + "Lcom/mojang/blaze3d/pipeline/PipelineBuilder;"
                + "Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
                + "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;"
                + "Lcom/mojang/blaze3d/pipeline/ShaderSource;)"
                + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$Pending;"
        );
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("generateBackendCreateInfo".equals(name) && genDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        code.with(el);
                        if (isInvoke(el, "com/mojang/blaze3d/pipeline/RenderPipeline",
                            "getBindGroupLayouts", "()Ljava/util/List;")) {
                            matched[0] = true;
                            code.aload(1);
                            code.aload(3);
                            code.invokestatic(CD_SHADER_HOOKS, "extendBindGroupLayouts", extendDesc);
                        }
                    }));
                    return;
                }
                if ("compilePipeline".equals(name) && compileDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (el instanceof ReturnInstruction ri && ri.typeKind() == TypeKind.REFERENCE) {
                            matched[1] = true;
                            code.aload(0);
                            code.aload(1);
                            code.aload(2);
                            code.aload(3);
                            code.invokestatic(CD_SHADER_HOOKS, "retryIfFailed", retryDesc);
                        }
                        code.with(el);
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_PIPELINE_BUILDER, "generateBackendCreateInfo getBindGroupLayouts");
        require(matched[1], CLS_PIPELINE_BUILDER, "compilePipeline areturn");
        return out;
    }

    private static byte[] patchChunkSectionsToRender(ClassFile cf, ClassModel model) {
        String renderLayersDesc = "([Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
            + "Lcom/mojang/renderpearl/api/textures/GpuSampler;"
            + "Lcom/mojang/renderpearl/api/commands/RenderPass;"
            + "Lcom/mojang/renderpearl/api/textures/GpuTextureView;"
            + "Lcom/mojang/renderpearl/api/textures/GpuTextureView;"
            + "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;"
            + "ZLnet/minecraft/client/renderer/oit/OitStage;Z)V";
        String renderDesc = "(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
            + "Lcom/mojang/renderpearl/api/commands/RenderPass;"
            + "Lcom/mojang/renderpearl/api/buffers/GpuBuffer;"
            + "Lcom/mojang/renderpearl/api/pipeline/IndexType;"
            + "ZZZLnet/minecraft/client/renderer/oit/OitStage;Z)V";
        MethodTypeDesc bindDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"
        );
        MethodTypeDesc posedDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
                + "Lcom/mojang/renderpearl/api/commands/RenderPass;"
                + "ZZZLnet/minecraft/client/renderer/oit/OitStage;Z)V"
        );
        boolean[] matched = { false, false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "renderLayers".equals(mm.methodName().stringValue())
                && renderLayersDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        code.aload(3);
                        code.invokestatic(CD_SHADER_HOOKS, "bindForVanillaPass", bindDesc);
                    }

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        if (isInvoke(el, CLS_CHUNK_SECTIONS_TO_RENDER, "render", renderDesc)) {
                            matched[1] = true;
                            int lWire = code.allocateLocal(TypeKind.INT);
                            int lOit = code.allocateLocal(TypeKind.REFERENCE);
                            int lWater = code.allocateLocal(TypeKind.INT);
                            int lClouds = code.allocateLocal(TypeKind.INT);
                            int lFog = code.allocateLocal(TypeKind.INT);
                            int lIdxType = code.allocateLocal(TypeKind.REFERENCE);
                            int lIdxBuf = code.allocateLocal(TypeKind.REFERENCE);
                            int lPass = code.allocateLocal(TypeKind.REFERENCE);
                            int lLayer = code.allocateLocal(TypeKind.REFERENCE);
                            code.istore(lWire);
                            code.astore(lOit);
                            code.istore(lWater);
                            code.istore(lClouds);
                            code.istore(lFog);
                            code.astore(lIdxType);
                            code.astore(lIdxBuf);
                            code.astore(lPass);
                            code.astore(lLayer);
                            code.aload(lLayer);
                            code.aload(lPass);
                            code.aload(lIdxBuf);
                            code.aload(lIdxType);
                            code.iload(lFog);
                            code.iload(lClouds);
                            code.iload(lWater);
                            code.aload(lOit);
                            code.iload(lWire);
                            code.with(el);
                            code.aload(lLayer);
                            code.aload(lPass);
                            code.iload(lFog);
                            code.iload(lClouds);
                            code.iload(lWater);
                            code.aload(lOit);
                            code.iload(lWire);
                            code.invokestatic(CD_POSED_SCENES, "renderLayerAfterVanilla", posedDesc);
                            return;
                        }
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_CHUNK_SECTIONS_TO_RENDER, "renderLayers");
        require(matched[1], CLS_CHUNK_SECTIONS_TO_RENDER, "renderLayers.render");
        return out;
    }

    private static boolean hasInstanceField(ClassModel model, String name, String descriptor) {
        for (FieldModel fm : model.fields()) {
            if ((fm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0
                && name.equals(fm.fieldName().stringValue())
                && descriptor.equals(fm.fieldType().stringValue())) {
                return true;
            }
        }
        return false;
    }

    private static byte[] patchClientLevel(ClassFile cf, ClassModel model) {
        require(hasInstanceField(model, "lightUpdateQueue", "Ljava/util/Deque;"),
            CLS_CLIENT_LEVEL, "field lightUpdateQueue");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_CLIENT_LEVEL);
        ClassDesc cdDeque = ClassDesc.ofInternalName("java/util/Deque");
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor("(Ljava/util/Deque;)Z");
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "pollLightUpdates".equals(mm.methodName().stringValue())
                && "()V".equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        Label fallback = code.newLabel();
                        code.aload(0);
                        code.getfield(cdSelf, "lightUpdateQueue", cdDeque);
                        code.invokestatic(CD_ARRIVAL_ACCEL, "tryPollLightUpdates", hookDesc);
                        code.ifeq(fallback);
                        code.return_();
                        code.labelBinding(fallback);
                    }

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_CLIENT_LEVEL, "pollLightUpdates");
        return out;
    }

    private static byte[] patchRotatingSectionStorage(ClassFile cf, ClassModel model) {
        String nodeArrDesc = "[Lnet/minecraft/client/RotatingSectionStorage$Node;";
        String secPosDesc = "Lnet/minecraft/core/SectionPos;";
        require(hasInstanceField(model, "nodes", nodeArrDesc),
            CLS_ROTATING_SECTION_STORAGE, "field nodes");
        require(hasInstanceField(model, "centerSectionPos", secPosDesc),
            CLS_ROTATING_SECTION_STORAGE, "field centerSectionPos");
        require(hasInstanceField(model, "radius", "I"),
            CLS_ROTATING_SECTION_STORAGE, "field radius");
        require(hasInstanceField(model, "minY", "I"),
            CLS_ROTATING_SECTION_STORAGE, "field minY");
        require(hasInstanceField(model, "sectionGridSizeY", "I"),
            CLS_ROTATING_SECTION_STORAGE, "field sectionGridSizeY");
        require(hasInstanceField(model, "sectionGridSizeXZ", "I"),
            CLS_ROTATING_SECTION_STORAGE, "field sectionGridSizeXZ");

        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_ROTATING_SECTION_STORAGE);
        ClassDesc cdNode = ClassDesc.ofInternalName("net/minecraft/client/RotatingSectionStorage$Node");
        ClassDesc cdNodeArr = ClassDesc.ofDescriptor(nodeArrDesc);
        ClassDesc cdSecPos = ClassDesc.ofDescriptor(secPosDesc);
        String repoDesc = "(Lnet/minecraft/core/SectionPos;)Z";
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/marrow/hostcore/Mc264TerrainHooks$RotatingStorageAccess;"
                + "Lnet/minecraft/core/SectionPos;Lnet/minecraft/core/SectionPos;IIII)I"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$RotatingStorageAccess");
        boolean[] sawIfaces = { false };
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_ROTATING_STORAGE_ACCESS);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()
                    && "repositionCenter".equals(mm.methodName().stringValue())
                    && repoDesc.equals(mm.methodType().stringValue())) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            Label retTrue = code.newLabel();
                            code.aload(0);
                            code.aload(1);
                            code.aload(0);
                            code.getfield(cdSelf, "centerSectionPos", cdSecPos);
                            code.aload(0);
                            code.getfield(cdSelf, "radius", ConstantDescs.CD_int);
                            code.aload(0);
                            code.getfield(cdSelf, "minY", ConstantDescs.CD_int);
                            code.aload(0);
                            code.getfield(cdSelf, "sectionGridSizeY", ConstantDescs.CD_int);
                            code.aload(0);
                            code.getfield(cdSelf, "sectionGridSizeXZ", ConstantDescs.CD_int);
                            code.invokestatic(CD_ARRIVAL_ACCEL, "tryRepositionCenter", hookDesc);
                            code.dup();
                            code.iflt(fallback);
                            code.ifne(retTrue);
                            code.iconst_0();
                            code.ireturn();
                            code.labelBinding(retTrue);
                            code.iconst_1();
                            code.ireturn();
                            code.labelBinding(fallback);
                            code.pop();
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_ROTATING_STORAGE_ACCESS);
                }
                if (!already) {
                    int flags = ClassFile.ACC_PUBLIC | ClassFile.ACC_SYNTHETIC;
                    cb.withMethodBody(
                        "marrow$getValueAt",
                        MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_int),
                        flags,
                        code -> {
                            code.aload(0);
                            code.getfield(cdSelf, "nodes", cdNodeArr);
                            code.iload(1);
                            code.aaload();
                            code.getfield(cdNode, "value", ConstantDescs.CD_Object);
                            code.areturn();
                        }
                    );
                    cb.withMethodBody(
                        "marrow$setCenterSectionPos",
                        MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object),
                        flags,
                        code -> {
                            code.aload(0);
                            code.aload(1);
                            code.checkcast(cdSecPos);
                            code.putfield(cdSelf, "centerSectionPos", cdSecPos);
                            code.return_();
                        }
                    );
                }
            }
        });
        require(matched[0], CLS_ROTATING_SECTION_STORAGE, "repositionCenter");
        return out;
    }

    private static byte[] patchTaskQueue(ClassFile cf, ClassModel model) {
        require(hasInstanceField(model, "tasks", "Ljava/util/List;"),
            CLS_TASK_QUEUE, "field tasks");
        require(hasInstanceField(model, "recompileQuota", "I"),
            CLS_TASK_QUEUE, "field recompileQuota");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_TASK_QUEUE);
        ClassDesc cdList = ClassDesc.ofInternalName("java/util/List");
        String pollDesc = "(Lnet/minecraft/world/phys/Vec3;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection$SectionTask;";
        MethodTypeDesc activeDesc = MethodTypeDesc.of(ConstantDescs.CD_boolean);
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/marrow/hostcore/Mc264TerrainHooks$TaskQueueAccess;"
                + "Ljava/util/List;Lnet/minecraft/world/phys/Vec3;)"
                + "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection$SectionTask;"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$TaskQueueAccess");
        boolean[] sawIfaces = { false };
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_TASK_QUEUE_ACCESS);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()
                    && "poll".equals(mm.methodName().stringValue())
                    && pollDesc.equals(mm.methodType().stringValue())) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            code.invokestatic(CD_ARRIVAL_ACCEL, "isTaskQueuePriorityActive", activeDesc);
                            code.ifeq(fallback);
                            code.aload(0);
                            code.aload(0);
                            code.getfield(cdSelf, "tasks", cdList);
                            code.aload(1);
                            code.invokestatic(CD_ARRIVAL_ACCEL, "pollPrioritized", hookDesc);
                            code.areturn();
                            code.labelBinding(fallback);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_TASK_QUEUE_ACCESS);
                }
                if (!already) {
                    cb.withMethodBody(
                        "marrow$getRecompileQuota",
                        MethodTypeDesc.of(ConstantDescs.CD_int),
                        ClassFile.ACC_PUBLIC,
                        code -> {
                            code.aload(0);
                            code.getfield(cdSelf, "recompileQuota", ConstantDescs.CD_int);
                            code.ireturn();
                        }
                    );
                    cb.withMethodBody(
                        "marrow$setRecompileQuota",
                        MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int),
                        ClassFile.ACC_PUBLIC,
                        code -> {
                            code.aload(0);
                            code.iload(1);
                            code.putfield(cdSelf, "recompileQuota", ConstantDescs.CD_int);
                            code.return_();
                        }
                    );
                }
            }
        });
        require(matched[0], CLS_TASK_QUEUE, "poll");
        return out;
    }

    private static byte[] patchSectionTask(ClassFile cf, ClassModel model) {
        require(hasInstanceField(model, "isCancelled", "Z"),
            CLS_SECTION_TASK, "field isCancelled");
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_SECTION_TASK);
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$TaskStateAccess");
        boolean[] sawIfaces = { false };
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_TASK_STATE_ACCESS);
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_TASK_STATE_ACCESS);
                }
                if (!already) {
                    cb.withMethodBody(
                        "marrow$isCancelled",
                        MethodTypeDesc.of(ConstantDescs.CD_boolean),
                        ClassFile.ACC_PUBLIC,
                        code -> {
                            code.aload(0);
                            code.getfield(cdSelf, "isCancelled", ConstantDescs.CD_boolean);
                            code.ireturn();
                        }
                    );
                }
            }
        });
        return out;
    }
}
