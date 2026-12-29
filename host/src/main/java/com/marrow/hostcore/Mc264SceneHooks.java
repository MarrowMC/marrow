package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Arg;
import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.InvokeMatch;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Interfaces;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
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
 * Client-only bytecode hooks for Minecraft {@code 26.4.1} scene culling, zero-allocation model
 * compilation, visible-only/sorted animated sprites, cached {@code animateTick}, and HUD mesh
 * caching.
 *
 * <p>Does not reference any {@code net.minecraft.*} class directly so {@link HostCoreAgent} can
 * initialize it before registering the {@code ClassFileTransformer}. All runtime bridges default
 * to {@code false} (no-op) on bare Marrow.
 */
public final class Mc264SceneHooks {
    /**
     * Zero-reflection accessor interface injected onto {@code GuiRenderState} so
     * {@code GuiRenderStateSpatialAccel} attaches per-instance spatial state and accesses
     * {@code current} without reflection or {@code VarHandle}.
     */
    public interface GuiRenderStateAccess {
        /** Returns the attached per-instance spatial index, or {@code null}. */
        Object marrow$getSpatialIndex();

        /** Stores the attached per-instance spatial index. */
        void marrow$setSpatialIndex(Object index);

        /** Returns {@code GuiRenderState.current}. */
        Object marrow$getCurrentNode();

        /** Updates {@code GuiRenderState.current}. */
        void marrow$setCurrentNode(Object node);

        /** Returns {@code GuiRenderState.strata}. */
        Object marrow$getStrata();
    }

    /**
     * Zero-reflection accessor interface injected onto {@code GuiRenderState$Node} so
     * {@code GuiRenderStateSpatialAccel} tags active-stratum nodes with a primitive epoch/layer
     * pair, reads {@code parent}/{@code up} directly, and resets pooled root nodes on frame reset.
     */
    public interface GuiNodeAccess {
        /** Returns packed {@code (epoch << 24) | layerIndex}, or {@code 0L} when untagged. */
        long marrow$getSpatialTag();

        /** Stores packed {@code (epoch << 24) | layerIndex}. */
        void marrow$setSpatialTag(long tag);

        /** Returns {@code GuiRenderState$Node.parent}. */
        Object marrow$parent();

        /** Returns {@code GuiRenderState$Node.up}. */
        Object marrow$up();

        /** Clears child links and draw-state references, caching a bounded empty element list. */
        void marrow$resetForReuse(int maxRetainedElements);
    }

    public static final String BRIDGE_ENTITY_CULL = "com/marrow/mc264/EntityCullBridge";
    public static final String BRIDGE_ANIM_SPRITE = "com/marrow/mc264/AnimatedSpriteAccel";
    public static final String BRIDGE_HUD_CACHE = "com/marrow/mc264/HudCacheBridge";
    public static final String BRIDGE_GUI_SPATIAL = "com/marrow/mc264/GuiRenderStateSpatialAccel";

    public static final String CLS_LEVEL_EXTRACTOR = "net/minecraft/client/renderer/extract/LevelExtractor";
    public static final String CLS_RENDER_SECTION =
        "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection";
    public static final String CLS_ENTITY_RENDERER = "net/minecraft/client/renderer/entity/EntityRenderer";
    public static final String CLS_MODEL_PART = "net/minecraft/client/model/geom/ModelPart";
    public static final String CLS_MODEL_PART_CUBE = "net/minecraft/client/model/geom/ModelPart$Cube";
    public static final String CLS_VERTEX_CONSUMER = "com/mojang/blaze3d/vertex/VertexConsumer";
    public static final String CLS_TEXTURE_ATLAS = "net/minecraft/client/renderer/texture/TextureAtlas";
    public static final String CLS_SINGLE_QUAD_PARTICLE = "net/minecraft/client/particle/SingleQuadParticle";
    public static final String CLS_FLAME_FEATURE = "net/minecraft/client/renderer/feature/FlameFeatureRenderer";
    public static final String CLS_SCREEN_EFFECT = "net/minecraft/client/renderer/ScreenEffectRenderer";
    public static final String CLS_CLIENT_LEVEL = "net/minecraft/client/multiplayer/ClientLevel";
    public static final String CLS_GUI_RENDERER = "net/minecraft/client/gui/render/GuiRenderer";
    public static final String CLS_GUI_RENDER_STATE = "net/minecraft/client/renderer/state/gui/GuiRenderState";
    public static final String CLS_GUI_RENDER_STATE_NODE =
        "net/minecraft/client/renderer/state/gui/GuiRenderState$Node";
    public static final String CLS_HUD = "net/minecraft/client/gui/Hud";

    private static final String IFACE_GUI_RENDER_STATE_ACCESS =
        "com/marrow/hostcore/Mc264SceneHooks$GuiRenderStateAccess";
    private static final String IFACE_GUI_NODE_ACCESS =
        "com/marrow/hostcore/Mc264SceneHooks$GuiNodeAccess";
    private static final String FIELD_SPATIAL_INDEX = "marrow$spatialIndex";
    private static final String FIELD_SPATIAL_TAG = "marrow$spatialTag";
    private static final String FIELD_CACHED_ELEMENTS = "marrow$cachedElements";

    // Initialize ConstantDescs before MethodTypeDesc.ofDescriptor to avoid JDK 25's
    // PrimitiveClassDescImpl <-> ConstantDescs static-initializer ordering cycle.
    private static final ClassDesc CD_INT = ConstantDescs.CD_int;
    private static final ClassDesc CD_ENTITY_CULL = ClassDesc.ofInternalName(BRIDGE_ENTITY_CULL);
    private static final ClassDesc CD_ANIM_SPRITE = ClassDesc.ofInternalName(BRIDGE_ANIM_SPRITE);
    private static final ClassDesc CD_HUD_CACHE = ClassDesc.ofInternalName(BRIDGE_HUD_CACHE);
    private static final ClassDesc CD_GUI_SPATIAL = ClassDesc.ofInternalName(BRIDGE_GUI_SPATIAL);
    private static final ClassDesc CD_GUI_RENDER_STATE_ACCESS =
        ClassDesc.ofInternalName(IFACE_GUI_RENDER_STATE_ACCESS);
    private static final ClassDesc CD_GUI_NODE_ACCESS =
        ClassDesc.ofInternalName(IFACE_GUI_NODE_ACCESS);

    private static final ClassDesc CD_LEVEL_EXTRACTOR = ClassDesc.ofInternalName(CLS_LEVEL_EXTRACTOR);
    private static final ClassDesc CD_MINECRAFT = ClassDesc.ofInternalName("net/minecraft/client/Minecraft");
    private static final ClassDesc CD_CLIENT_LEVEL = ClassDesc.ofInternalName(CLS_CLIENT_LEVEL);
    private static final ClassDesc CD_LEVEL_RENDERER =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/LevelRenderer");
    private static final ClassDesc CD_TEXTURE_ATLAS = ClassDesc.ofInternalName(CLS_TEXTURE_ATLAS);
    private static final ClassDesc CD_ATLAS_SPRITE =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/texture/TextureAtlasSprite");
    private static final ClassDesc CD_SINGLE_QUAD_PARTICLE = ClassDesc.ofInternalName(CLS_SINGLE_QUAD_PARTICLE);
    private static final ClassDesc CD_GPU_TEX_VIEW_ARR =
        ClassDesc.ofDescriptor("[Lcom/mojang/renderpearl/api/textures/GpuTextureView;");
    private static final ClassDesc CD_GUI_RENDERER = ClassDesc.ofInternalName(CLS_GUI_RENDERER);
    private static final ClassDesc CD_GUI_RENDER_STATE =
        ClassDesc.ofInternalName(CLS_GUI_RENDER_STATE);
    private static final ClassDesc CD_GUI_RENDER_STATE_NODE =
        ClassDesc.ofInternalName(CLS_GUI_RENDER_STATE_NODE);
    private static final ClassDesc CD_STAGED_VB =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/StagedVertexBuffer");
    private static final ClassDesc CD_PROJECTION =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/Projection");
    private static final ClassDesc CD_PROJ_BUF =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/ProjectionMatrixBuffer");
    private static final ClassDesc CD_GUI_ITEM_ATLAS =
        ClassDesc.ofInternalName("net/minecraft/client/gui/render/GuiItemAtlas");
    private static final ClassDesc CD_LIST = ClassDesc.ofInternalName("java/util/List");

    private static final String DESC_APPLY_FRUSTUM = "(Lnet/minecraft/client/renderer/culling/Frustum;)V";
    private static final String DESC_EXTRACT_ENTITIES =
        "(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;"
            + "Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V";
    private static final String DESC_IS_ENTITY_VISIBLE =
        "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDFJ)Z";
    private static final String DESC_EXTRACT_BES =
        "(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V";
    private static final String DESC_SHOULD_RENDER =
        "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z";
    private static final String DESC_PARTICLE_EXTRACT =
        "(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;Lnet/minecraft/client/Camera;F)V";

    private static final MethodTypeDesc MTD_ON_APPLY_FRUSTUM = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/renderer/LevelRenderer;"
            + "Lnet/minecraft/client/renderer/culling/Frustum;)V"
    );
    private static final MethodTypeDesc MTD_ON_BEGIN_ENTITIES = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/renderer/LevelRenderer;"
            + "Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;)V"
    );
    private static final MethodTypeDesc MTD_FILTER_ENTITY_VISIBLE = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/renderer/LevelRenderer;"
            + "Lnet/minecraft/world/entity/Entity;DDDF)Z"
    );
    private static final MethodTypeDesc MTD_EXTRACT_BES = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/multiplayer/ClientLevel;"
            + "Lnet/minecraft/client/renderer/LevelRenderer;Lnet/minecraft/client/Camera;F"
            + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;)Z"
    );
    private static final MethodTypeDesc MTD_TRY_SHOULD_RENDER = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/entity/EntityRenderer;Lnet/minecraft/world/entity/Entity;"
            + "Lnet/minecraft/client/renderer/culling/Frustum;DDDF)I"
    );
    private static final MethodTypeDesc MTD_UPLOAD_ANIM = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/texture/TextureAtlas;Ljava/util/List;"
            + "[Lcom/mojang/renderpearl/api/textures/GpuTextureView;I)Z"
    );
    private static final MethodTypeDesc MTD_ON_ATLAS_CLEAR = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/texture/TextureAtlas;)V"
    );
    private static final MethodTypeDesc MTD_MARK_ATLAS_SPRITE = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V"
    );
    private static final MethodTypeDesc MTD_HUD_RENDER_HEAD = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/gui/render/GuiRenderer;"
            + "Lnet/minecraft/client/renderer/state/gui/GuiRenderState;"
            + "Lnet/minecraft/client/renderer/StagedVertexBuffer;"
            + "Lnet/minecraft/client/renderer/Projection;"
            + "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;"
            + "Lnet/minecraft/client/gui/render/GuiItemAtlas;I)Z"
    );
    private static final MethodTypeDesc MTD_HUD_BEFORE_END_DRAW = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/gui/render/GuiRenderer;Ljava/util/List;"
            + "Lnet/minecraft/client/renderer/StagedVertexBuffer;I"
            + "Lnet/minecraft/client/gui/render/GuiItemAtlas;)V"
    );
    private static final MethodTypeDesc MTD_HUD_RENDERER_VOID = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/gui/render/GuiRenderer;)V"
    );
    private static final MethodTypeDesc MTD_GUI_TRY_NAVIGATE = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;"
            + "Lnet/minecraft/client/gui/navigation/ScreenRectangle;)Z"
    );
    private static final MethodTypeDesc MTD_GUI_STATE_RECT = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;"
            + "Lnet/minecraft/client/gui/navigation/ScreenRectangle;)V"
    );
    private static final MethodTypeDesc MTD_GUI_STATE_VOID = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;)V"
    );
    private static final MethodTypeDesc MTD_GUI_ADD_BLIT = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;"
            + "Lnet/minecraft/client/renderer/state/gui/BlitRenderState;)V"
    );
    private static final MethodTypeDesc MTD_GUI_ADD_ELEMENT = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;"
            + "Lnet/minecraft/client/renderer/state/gui/GuiElementRenderState;)V"
    );

    private static final Map<String, List<Hook>> SIMPLE_HOOKS = Map.ofEntries(
        Map.entry(CLS_MODEL_PART_CUBE, List.of(
            Hook.headVeto(
                "compile",
                "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
                BRIDGE_ENTITY_CULL,
                "compileCube",
                "(Lnet/minecraft/client/model/geom/ModelPart$Cube;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lcom/mojang/blaze3d/vertex/VertexConsumer;III)Z",
                new Arg.This(),
                new Arg.Local(TypeKind.REFERENCE, 1),
                new Arg.Local(TypeKind.REFERENCE, 2),
                new Arg.Local(TypeKind.INT, 3),
                new Arg.Local(TypeKind.INT, 4),
                new Arg.Local(TypeKind.INT, 5)
            )
        )),
        Map.entry(CLS_VERTEX_CONSUMER, List.of(
            Hook.head(
                "putBakedQuad",
                "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                    + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V",
                BRIDGE_ANIM_SPRITE,
                "markQuadVisible",
                "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)V",
                new Arg.Local(TypeKind.REFERENCE, 2)
            ),
            Hook.headVeto(
                "putBakedQuad",
                "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                    + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V",
                BRIDGE_ENTITY_CULL,
                "putBakedQuad",
                "(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                    + "Lcom/mojang/blaze3d/vertex/QuadInstance;)Z",
                new Arg.This(),
                new Arg.Local(TypeKind.REFERENCE, 1),
                new Arg.Local(TypeKind.REFERENCE, 2),
                new Arg.Local(TypeKind.REFERENCE, 3)
            ),
            Hook.head(
                "putBakedQuadWithGlint",
                "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                    + "Lcom/mojang/blaze3d/vertex/QuadInstance;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;)V",
                BRIDGE_ANIM_SPRITE,
                "markQuadVisible",
                "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)V",
                new Arg.Local(TypeKind.REFERENCE, 2)
            )
        )),
        Map.entry(CLS_FLAME_FEATURE, List.of(
            Hook.head(
                "prepare",
                "(Lnet/minecraft/client/renderer/feature/FlameFeatureRenderer$Submit;"
                    + "Lcom/mojang/blaze3d/vertex/VertexConsumer;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V",
                BRIDGE_ANIM_SPRITE,
                "markFlameSpritesVisible",
                "(Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V",
                new Arg.Local(TypeKind.REFERENCE, 3),
                new Arg.Local(TypeKind.REFERENCE, 4)
            )
        )),
        Map.entry(CLS_SCREEN_EFFECT, List.of(
            Hook.head(
                "buildSpriteQuad",
                "(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lorg/joml/Matrix4f;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;FFFFFI)V",
                BRIDGE_ANIM_SPRITE,
                "markAtlasSpriteVisible",
                "(Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V",
                new Arg.Local(TypeKind.REFERENCE, 2)
            )
        )),
        Map.entry(CLS_CLIENT_LEVEL, List.of(
            Hook.head(
                "animateTick",
                "(III)V",
                BRIDGE_ANIM_SPRITE,
                "beginAnimateTick",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;III)V",
                new Arg.This(),
                new Arg.Local(TypeKind.INT, 1),
                new Arg.Local(TypeKind.INT, 2),
                new Arg.Local(TypeKind.INT, 3)
            ),
            Hook.tail(
                "animateTick",
                "(III)V",
                BRIDGE_ANIM_SPRITE,
                "endAnimateTick",
                "()V"
            ),
            Hook.headVeto(
                "doAnimateTick",
                "(IIIILnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/block/Block;"
                    + "Lnet/minecraft/core/BlockPos$MutableBlockPos;)V",
                BRIDGE_ANIM_SPRITE,
                "doAnimateTick",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;IIIILnet/minecraft/util/RandomSource;"
                    + "Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/BlockPos$MutableBlockPos;)Z",
                new Arg.This(),
                new Arg.Local(TypeKind.INT, 1),
                new Arg.Local(TypeKind.INT, 2),
                new Arg.Local(TypeKind.INT, 3),
                new Arg.Local(TypeKind.INT, 4),
                new Arg.Local(TypeKind.REFERENCE, 5),
                new Arg.Local(TypeKind.REFERENCE, 6),
                new Arg.Local(TypeKind.REFERENCE, 7)
            ),
            Hook.head(
                "sendBlockUpdated",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;I)V",
                BRIDGE_ENTITY_CULL,
                "onBlockChanged",
                "()V"
            ),
            Hook.head(
                "setBlocksDirty",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;)V",
                BRIDGE_ENTITY_CULL,
                "onBlockChanged",
                "()V"
            )
        )),
        Map.entry(CLS_HUD, List.of(
            Hook.headVeto(
                "extractDebugOverlay",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                BRIDGE_HUD_CACHE,
                "shouldSkipDebugOverlay",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/components/DebugScreenOverlay;)Z",
                Arg.THIS,
                Arg.field(CLS_HUD, "debugOverlay", "Lnet/minecraft/client/gui/components/DebugScreenOverlay;")
            ),
            Hook.redirectInvoke(
                "extractVignette",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/Entity;)V",
                InvokeMatch.first(
                    "net/minecraft/client/gui/GuiGraphicsExtractor",
                    "blit",
                    "(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIII)V"
                ),
                BRIDGE_HUD_CACHE,
                "blitVignette",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/GuiPipeline;"
                    + "Lnet/minecraft/resources/Identifier;IIFFIIIII)V"
            ),
            Hook.redirectInvoke(
                "extractPortalOverlay",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;F)V",
                InvokeMatch.first(
                    "net/minecraft/client/gui/GuiGraphicsExtractor",
                    "blitSprite",
                    "(Lnet/minecraft/client/gui/GuiPipeline;"
                        + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;IIIII)V"
                ),
                BRIDGE_ANIM_SPRITE,
                "blitPortalSprite",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/GuiPipeline;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;IIIII)V"
            )
        ))
    );

    private static final Set<String> CLIENT_TARGETS = Set.of(
        CLS_LEVEL_EXTRACTOR,
        CLS_RENDER_SECTION,
        CLS_ENTITY_RENDERER,
        CLS_MODEL_PART,
        CLS_MODEL_PART_CUBE,
        CLS_VERTEX_CONSUMER,
        CLS_TEXTURE_ATLAS,
        CLS_SINGLE_QUAD_PARTICLE,
        CLS_FLAME_FEATURE,
        CLS_SCREEN_EFFECT,
        CLS_CLIENT_LEVEL,
        CLS_GUI_RENDERER,
        CLS_GUI_RENDER_STATE,
        CLS_GUI_RENDER_STATE_NODE,
        CLS_HUD
    );

    private Mc264SceneHooks() {}

    /** Returns the set of internal class names patched on the given side. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return dedicatedServer ? Set.of() : CLIENT_TARGETS;
    }

    /** Returns {@code true} if {@code internalName} is patched on the given side. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return !dedicatedServer && internalName != null && CLIENT_TARGETS.contains(internalName);
    }

    /**
     * Patches {@code classBytes} for {@code internalName}, or returns {@code null} when untouched.
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        ClassHierarchyResolver resolver
    ) {
        if (dedicatedServer || internalName == null || classBytes == null) {
            return null;
        }
        List<Hook> simple = SIMPLE_HOOKS.get(internalName);
        if (simple != null) {
            return ClassFileHooker.apply(classBytes, simple, List.of(), resolver);
        }
        ClassHierarchyResolver eff = resolver != null ? resolver : ClassFileHooker.resolverFor(null);
        return switch (internalName) {
            case CLS_RENDER_SECTION -> patchRenderSection(classBytes, eff);
            case CLS_MODEL_PART -> patchModelPart(classBytes, eff);
            case CLS_LEVEL_EXTRACTOR -> patchLevelExtractor(classBytes, eff);
            case CLS_ENTITY_RENDERER -> patchEntityRenderer(classBytes, eff);
            case CLS_TEXTURE_ATLAS -> patchTextureAtlas(classBytes, eff);
            case CLS_SINGLE_QUAD_PARTICLE -> patchSingleQuadParticle(classBytes, eff);
            case CLS_GUI_RENDERER -> patchGuiRenderer(classBytes, eff);
            case CLS_GUI_RENDER_STATE -> patchGuiRenderState(classBytes, eff);
            case CLS_GUI_RENDER_STATE_NODE -> patchGuiRenderStateNode(classBytes, eff);
            default -> null;
        };
    }

    private static byte[] patchRenderSection(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(
            ClassFile.StackMapsOption.GENERATE_STACK_MAPS,
            ClassFile.ClassHierarchyResolverOption.of(resolver)
        );
        ClassModel model = cf.parse(classBytes);
        String setMeshDesc =
            "(Lnet/minecraft/client/renderer/chunk/SectionMesh;)Lnet/minecraft/client/renderer/chunk/SectionMesh;";
        ClassDesc cdBridge = ClassDesc.ofInternalName(BRIDGE_ENTITY_CULL);
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionMesh;"
                + "Lnet/minecraft/client/renderer/chunk/SectionMesh;)V"
        );
        boolean[] matched = new boolean[1];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "setSectionMesh".equals(mm.methodName().stringValue())
                && setMeshDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                    if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                        // Top of stack is oldMesh returned by sectionMesh.getAndSet(newMesh).
                        code.dup();
                        code.aload(1);
                        code.invokestatic(cdBridge, "onSectionMeshChanged", hookDesc);
                    }
                    code.with(el);
                }));
                return;
            }
            cb.with(ce);
        });
        if (!matched[0]) {
            throw new IllegalStateException("Missing hook target " + CLS_RENDER_SECTION + ".setSectionMesh");
        }
        return out;
    }

    private static final List<Hook> MODEL_PART_HOOKS = List.of(
        Hook.headVeto(
            "translateAndRotate",
            "(Lcom/mojang/blaze3d/vertex/PoseStack;)V",
            BRIDGE_ENTITY_CULL,
            "translateAndRotate",
            "(Lnet/minecraft/client/model/geom/ModelPart;Lcom/mojang/blaze3d/vertex/PoseStack;)Z",
            new Arg.This(),
            new Arg.Local(TypeKind.REFERENCE, 1)
        ),
        Hook.headVeto(
            "compile",
            "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
            BRIDGE_ENTITY_CULL,
            "compilePart",
            "(Ljava/util/List;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                + "Lcom/mojang/blaze3d/vertex/VertexConsumer;III)Z",
            Arg.field(CLS_MODEL_PART, "cubes", "Ljava/util/List;"),
            new Arg.Local(TypeKind.REFERENCE, 1),
            new Arg.Local(TypeKind.REFERENCE, 2),
            new Arg.Local(TypeKind.INT, 3),
            new Arg.Local(TypeKind.INT, 4),
            new Arg.Local(TypeKind.INT, 5)
        )
    );

    private static boolean hasStaticCall(
        ClassModel model,
        String methodName,
        String methodDesc,
        String targetOwner,
        String targetName
    ) {
        for (MethodModel mm : model.methods()) {
            if (!methodName.equals(mm.methodName().stringValue())
                || !methodDesc.equals(mm.methodType().stringValue())
                || mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement el : mm.code().get()) {
                if (el instanceof InvokeInstruction ii
                    && ii.opcode() == Opcode.INVOKESTATIC
                    && targetOwner.equals(ii.owner().asInternalName())
                    && targetName.equals(ii.name().stringValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void requireInstanceField(ClassModel model, String owner, String name, String desc) {
        for (FieldModel fm : model.fields()) {
            if (name.equals(fm.fieldName().stringValue())
                && desc.equals(fm.fieldType().stringValue())
                && (fm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0) {
                return;
            }
        }
        throw new IllegalArgumentException(
            "Required instance field " + owner + "." + name + ":" + desc + " missing");
    }

    private static byte[] patchModelPart(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasStaticCall(
                model,
                "translateAndRotate",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;)V",
                BRIDGE_ENTITY_CULL,
                "translateAndRotate")
            || hasStaticCall(
                model,
                "compile",
                "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
                BRIDGE_ENTITY_CULL,
                "compilePart")) {
            return null;
        }
        requireInstanceField(model, CLS_MODEL_PART, "cubes", "Ljava/util/List;");
        return ClassFileHooker.apply(classBytes, MODEL_PART_HOOKS, List.of(), resolver);
    }

    private static byte[] patchLevelExtractor(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("applyFrustum".equals(name) && DESC_APPLY_FRUSTUM.equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode((CodeBuilder code, CodeElement el) -> {
                        if (el instanceof ReturnInstruction) {
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "level", CD_CLIENT_LEVEL);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "levelRenderer", CD_LEVEL_RENDERER);
                            code.aload(1);
                            code.invokestatic(CD_ENTITY_CULL, "onApplyFrustum", MTD_ON_APPLY_FRUSTUM);
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("extractVisibleEntities".equals(name) && DESC_EXTRACT_ENTITIES.equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "level", CD_CLIENT_LEVEL);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "levelRenderer", CD_LEVEL_RENDERER);
                            code.aload(1);
                            code.aload(2);
                            code.invokestatic(CD_ENTITY_CULL, "onBeginExtractEntities", MTD_ON_BEGIN_ENTITIES);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("isEntityVisible".equals(name) && DESC_IS_ENTITY_VISIBLE.equals(desc)) {
                    matched[2] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode((CodeBuilder code, CodeElement el) -> {
                        if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.IRETURN) {
                            Label skip = code.newLabel();
                            code.dup();
                            code.ifeq(skip);
                            code.pop();
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "level", CD_CLIENT_LEVEL);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "levelRenderer", CD_LEVEL_RENDERER);
                            code.aload(1);
                            code.dload(3);
                            code.dload(5);
                            code.dload(7);
                            code.fload(9);
                            code.invokestatic(CD_ENTITY_CULL, "filterEntityVisible", MTD_FILTER_ENTITY_VISIBLE);
                            code.labelBinding(skip);
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("extractVisibleBlockEntities".equals(name) && DESC_EXTRACT_BES.equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label cont = code.newLabel();
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "minecraft", CD_MINECRAFT);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "level", CD_CLIENT_LEVEL);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "levelRenderer", CD_LEVEL_RENDERER);
                            code.aload(1);
                            code.fload(2);
                            code.aload(3);
                            code.invokestatic(CD_ENTITY_CULL, "extractVisibleBlockEntities", MTD_EXTRACT_BES);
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
            }
            cb.with(ce);
        });
        requireAll(CLS_LEVEL_EXTRACTOR, matched,
            "applyFrustum", "extractVisibleEntities", "isEntityVisible", "extractVisibleBlockEntities");
        return out;
    }

    private static byte[] patchEntityRenderer(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[1];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "shouldRender".equals(mm.methodName().stringValue())
                && DESC_SHOULD_RENDER.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        Label runVanilla = code.newLabel();
                        code.aload(0);
                        code.aload(1);
                        code.aload(2);
                        code.dload(3);
                        code.dload(5);
                        code.dload(7);
                        code.fload(9);
                        code.invokestatic(CD_ENTITY_CULL, "tryShouldRenderEntity", MTD_TRY_SHOULD_RENDER);
                        code.dup();
                        code.iflt(runVanilla);
                        code.ireturn();
                        code.labelBinding(runVanilla);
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
        });
        requireAll(CLS_ENTITY_RENDERER, matched, "shouldRender");
        return out;
    }

    private static byte[] patchTextureAtlas(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("uploadAnimationFrames".equals(name) && "()V".equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label cont = code.newLabel();
                            code.aload(0);
                            code.aload(0);
                            code.getfield(CD_TEXTURE_ATLAS, "animatedTexturesStates", CD_LIST);
                            code.aload(0);
                            code.getfield(CD_TEXTURE_ATLAS, "mipViews", CD_GPU_TEX_VIEW_ARR);
                            code.aload(0);
                            code.getfield(CD_TEXTURE_ATLAS, "maxMipLevel", CD_INT);
                            code.invokestatic(CD_ANIM_SPRITE, "uploadAnimationFrames", MTD_UPLOAD_ANIM);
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
                if ("clearTextureData".equals(name) && "()V".equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.invokestatic(CD_ANIM_SPRITE, "onAtlasClear", MTD_ON_ATLAS_CLEAR);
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
        requireAll(CLS_TEXTURE_ATLAS, matched, "uploadAnimationFrames", "clearTextureData");
        return out;
    }

    private static byte[] patchSingleQuadParticle(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[1];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "extract".equals(mm.methodName().stringValue())
                && DESC_PARTICLE_EXTRACT.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        code.aload(0);
                        code.getfield(CD_SINGLE_QUAD_PARTICLE, "sprite", CD_ATLAS_SPRITE);
                        code.invokestatic(CD_ANIM_SPRITE, "markAtlasSpriteVisible", MTD_MARK_ATLAS_SPRITE);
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
        requireAll(CLS_SINGLE_QUAD_PARTICLE, matched, "extract");
        return out;
    }

    private static byte[] patchGuiRenderer(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("render".equals(name) && "()V".equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label cont = code.newLabel();
                            code.aload(0);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "renderState", CD_GUI_RENDER_STATE);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "vertexBuffer", CD_STAGED_VB);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "guiProjection", CD_PROJECTION);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "guiProjectionMatrixBuffer", CD_PROJ_BUF);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "itemAtlas", CD_GUI_ITEM_ATLAS);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "cachedGuiScale", CD_INT);
                            code.invokestatic(CD_HUD_CACHE, "onRenderHead", MTD_HUD_RENDER_HEAD);
                            code.ifeq(cont);
                            code.return_();
                            code.labelBinding(cont);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            if (el instanceof InvokeInstruction ii
                                && "net/minecraft/client/renderer/StagedVertexBuffer".equals(ii.owner().asInternalName())
                                && "endDraw".equals(ii.name().stringValue())
                                && "()V".equals(ii.type().stringValue())) {
                                matched[1] = true;
                                code.aload(0);
                                code.aload(0);
                                code.getfield(CD_GUI_RENDERER, "draws", CD_LIST);
                                code.aload(0);
                                code.getfield(CD_GUI_RENDERER, "vertexBuffer", CD_STAGED_VB);
                                code.aload(0);
                                code.getfield(CD_GUI_RENDERER, "firstDrawIndexAfterBlur", CD_INT);
                                code.aload(0);
                                code.getfield(CD_GUI_RENDERER, "itemAtlas", CD_GUI_ITEM_ATLAS);
                                code.invokestatic(CD_HUD_CACHE, "onBeforeEndDraw", MTD_HUD_BEFORE_END_DRAW);
                            }
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("invalidateItemAtlas".equals(name) && "()V".equals(desc)) {
                    matched[2] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.invokestatic(CD_HUD_CACHE, "onInvalidate", MTD_HUD_RENDERER_VOID);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("close".equals(name) && "()V".equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.invokestatic(CD_HUD_CACHE, "onClose", MTD_HUD_RENDERER_VOID);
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
        requireAll(CLS_GUI_RENDERER, matched, "render", "render->endDraw", "invalidateItemAtlas", "close");
        return out;
    }

    private static byte[] patchGuiRenderState(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, IFACE_GUI_RENDER_STATE_ACCESS)) {
            return null;
        }
        requireField(model, CLS_GUI_RENDER_STATE, "current",
            "Lnet/minecraft/client/renderer/state/gui/GuiRenderState$Node;");
        requireField(model, CLS_GUI_RENDER_STATE, "lastElementBounds",
            "Lnet/minecraft/client/gui/navigation/ScreenRectangle;");
        requireField(model, CLS_GUI_RENDER_STATE, "strata", "Ljava/util/List;");

        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[7];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_GUI_RENDER_STATE_ACCESS);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("findAppropriateNode".equals(name)
                        && "(Lnet/minecraft/client/renderer/state/gui/ScreenArea;)Z".equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            code.with(el);
                            if (el instanceof InvokeInstruction ii
                                && CLS_GUI_RENDER_STATE.equals(ii.owner().asInternalName())
                                && "up".equals(ii.name().stringValue())
                                && "()V".equals(ii.type().stringValue())) {
                                matched[0] = true;
                                code.aload(0);
                                code.aload(2);
                                code.invokestatic(CD_GUI_SPATIAL, "onEncompassesUp", MTD_GUI_STATE_RECT);
                            }
                        }));
                        return;
                    }
                    if ("navigateToAboveHighestElementWithIntersectingBounds".equals(name)
                        && "(Lnet/minecraft/client/gui/navigation/ScreenRectangle;)V".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label runVanilla = code.newLabel();
                                code.aload(0);
                                code.aload(1);
                                code.invokestatic(CD_GUI_SPATIAL, "tryNavigate", MTD_GUI_TRY_NAVIGATE);
                                code.ifeq(runVanilla);
                                code.return_();
                                code.labelBinding(runVanilla);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("nextStratum".equals(name) && "()V".equals(desc)) {
                        matched[2] = true;
                        MethodTypeDesc pollDesc = MethodTypeDesc.of(ConstantDescs.CD_Object, CD_GUI_RENDER_STATE);
                        MethodTypeDesc listAddDesc = MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object);
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                int slot = code.allocateLocal(TypeKind.REFERENCE);
                                code.aload(0);
                                code.invokestatic(CD_GUI_SPATIAL, "pollRootNode", pollDesc);
                                code.dup();
                                code.astore(slot);
                                code.ifnull(fallback);
                                code.aload(0);
                                code.aload(slot);
                                code.checkcast(CD_GUI_RENDER_STATE_NODE);
                                code.putfield(CD_GUI_RENDER_STATE, "current", CD_GUI_RENDER_STATE_NODE);
                                code.aload(0);
                                code.getfield(CD_GUI_RENDER_STATE, "strata", CD_LIST);
                                code.aload(slot);
                                code.invokeinterface(CD_LIST, "add", listAddDesc);
                                code.pop();
                                code.aload(0);
                                code.invokestatic(CD_GUI_SPATIAL, "onNextStratum", MTD_GUI_STATE_VOID);
                                code.return_();
                                code.labelBinding(fallback);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                if (el instanceof ReturnInstruction) {
                                    code.aload(0);
                                    code.invokestatic(CD_GUI_SPATIAL, "onNextStratum", MTD_GUI_STATE_VOID);
                                }
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("reset".equals(name) && "()V".equals(desc)) {
                        matched[3] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.invokestatic(CD_GUI_SPATIAL, "onBeforeReset", MTD_GUI_STATE_VOID);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                if (el instanceof ReturnInstruction) {
                                    code.aload(0);
                                    code.invokestatic(CD_GUI_SPATIAL, "onReset", MTD_GUI_STATE_VOID);
                                }
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("up".equals(name) && "()V".equals(desc)) {
                        matched[4] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.invokestatic(CD_GUI_SPATIAL, "onUp", MTD_GUI_STATE_VOID);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("addBlitToCurrentLayer".equals(name)
                        && "(Lnet/minecraft/client/renderer/state/gui/BlitRenderState;)V".equals(desc)) {
                        matched[5] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.aload(1);
                                code.invokestatic(CD_GUI_SPATIAL, "onAddBlitToCurrentLayer", MTD_GUI_ADD_BLIT);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("addDebugRectangleIfEnabled".equals(name)
                        && "(Lnet/minecraft/client/gui/navigation/ScreenRectangle;)V".equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof InvokeInstruction ii
                                && CLS_GUI_RENDER_STATE_NODE.equals(ii.owner().asInternalName())
                                && "addGuiElement".equals(ii.name().stringValue())
                                && "(Lnet/minecraft/client/renderer/state/gui/GuiElementRenderState;)V"
                                    .equals(ii.type().stringValue())) {
                                matched[6] = true;
                                code.dup();
                                code.aload(0);
                                code.swap();
                                code.invokestatic(CD_GUI_SPATIAL, "onAddElementToCurrent", MTD_GUI_ADD_ELEMENT);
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
                    cb.withInterfaceSymbols(CD_GUI_RENDER_STATE_ACCESS);
                }
                cb.withField(FIELD_SPATIAL_INDEX, ConstantDescs.CD_Object, ClassFile.ACC_PRIVATE);
                cb.withMethodBody(
                    "marrow$getSpatialIndex",
                    MethodTypeDesc.of(ConstantDescs.CD_Object),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.getfield(CD_GUI_RENDER_STATE, FIELD_SPATIAL_INDEX, ConstantDescs.CD_Object);
                        code.areturn();
                    }
                );
                cb.withMethodBody(
                    "marrow$setSpatialIndex",
                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.aload(1);
                        code.putfield(CD_GUI_RENDER_STATE, FIELD_SPATIAL_INDEX, ConstantDescs.CD_Object);
                        code.return_();
                    }
                );
                cb.withMethodBody(
                    "marrow$getCurrentNode",
                    MethodTypeDesc.of(ConstantDescs.CD_Object),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.getfield(CD_GUI_RENDER_STATE, "current", CD_GUI_RENDER_STATE_NODE);
                        code.areturn();
                    }
                );
                cb.withMethodBody(
                    "marrow$setCurrentNode",
                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.aload(1);
                        code.checkcast(CD_GUI_RENDER_STATE_NODE);
                        code.putfield(CD_GUI_RENDER_STATE, "current", CD_GUI_RENDER_STATE_NODE);
                        code.return_();
                    }
                );
                cb.withMethodBody(
                    "marrow$getStrata",
                    MethodTypeDesc.of(ConstantDescs.CD_Object),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.getfield(CD_GUI_RENDER_STATE, "strata", CD_LIST);
                        code.areturn();
                    }
                );
            }
        });
        requireAll(CLS_GUI_RENDER_STATE, matched,
            "findAppropriateNode->up", "navigateToAboveHighestElementWithIntersectingBounds",
            "nextStratum", "reset", "up",
            "addBlitToCurrentLayer", "addDebugRectangleIfEnabled->addGuiElement");
        return out;
    }

    private static byte[] patchGuiRenderStateNode(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, IFACE_GUI_NODE_ACCESS)) {
            return null;
        }
        requireField(model, CLS_GUI_RENDER_STATE_NODE, "parent",
            "Lnet/minecraft/client/renderer/state/gui/GuiRenderState$Node;");
        requireField(model, CLS_GUI_RENDER_STATE_NODE, "up",
            "Lnet/minecraft/client/renderer/state/gui/GuiRenderState$Node;");
        requireField(model, CLS_GUI_RENDER_STATE_NODE, "elementStates", "Ljava/util/List;");
        requireField(model, CLS_GUI_RENDER_STATE_NODE, "glyphStates", "Ljava/util/List;");
        requireField(model, CLS_GUI_RENDER_STATE_NODE, "itemStates", "Ljava/util/List;");
        requireField(model, CLS_GUI_RENDER_STATE_NODE, "textStates", "Ljava/util/List;");
        requireField(model, CLS_GUI_RENDER_STATE_NODE, "picturesInPictureStates", "Ljava/util/List;");

        boolean[] sawIfaces = { false };
        boolean[] sawAddElem = { false };
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_GUI_NODE_ACCESS);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()
                    && "addGuiElement".equals(mm.methodName().stringValue())
                    && "(Lnet/minecraft/client/renderer/state/gui/GuiElementRenderState;)V"
                        .equals(mm.methodType().stringValue())) {
                    sawAddElem[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label done = code.newLabel();
                            code.aload(0);
                            code.getfield(CD_GUI_RENDER_STATE_NODE, "elementStates", CD_LIST);
                            code.ifnonnull(done);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDER_STATE_NODE, FIELD_CACHED_ELEMENTS, CD_LIST);
                            code.ifnull(done);
                            code.aload(0);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDER_STATE_NODE, FIELD_CACHED_ELEMENTS, CD_LIST);
                            code.putfield(CD_GUI_RENDER_STATE_NODE, "elementStates", CD_LIST);
                            code.aload(0);
                            code.aconst_null();
                            code.putfield(CD_GUI_RENDER_STATE_NODE, FIELD_CACHED_ELEMENTS, CD_LIST);
                            code.labelBinding(done);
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
                    cb.withInterfaceSymbols(CD_GUI_NODE_ACCESS);
                }
                cb.withField(FIELD_SPATIAL_TAG, ConstantDescs.CD_long, ClassFile.ACC_PRIVATE);
                cb.withField(FIELD_CACHED_ELEMENTS, CD_LIST, ClassFile.ACC_PRIVATE);
                cb.withMethodBody(
                    "marrow$getSpatialTag",
                    MethodTypeDesc.of(ConstantDescs.CD_long),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.getfield(CD_GUI_RENDER_STATE_NODE, FIELD_SPATIAL_TAG, ConstantDescs.CD_long);
                        code.lreturn();
                    }
                );
                cb.withMethodBody(
                    "marrow$setSpatialTag",
                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_long),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.lload(1);
                        code.putfield(CD_GUI_RENDER_STATE_NODE, FIELD_SPATIAL_TAG, ConstantDescs.CD_long);
                        code.return_();
                    }
                );
                cb.withMethodBody(
                    "marrow$parent",
                    MethodTypeDesc.of(ConstantDescs.CD_Object),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.getfield(CD_GUI_RENDER_STATE_NODE, "parent", CD_GUI_RENDER_STATE_NODE);
                        code.areturn();
                    }
                );
                cb.withMethodBody(
                    "marrow$up",
                    MethodTypeDesc.of(ConstantDescs.CD_Object),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.getfield(CD_GUI_RENDER_STATE_NODE, "up", CD_GUI_RENDER_STATE_NODE);
                        code.areturn();
                    }
                );
                MethodTypeDesc recycleDesc = MethodTypeDesc.of(CD_LIST, CD_LIST, CD_LIST, ConstantDescs.CD_int);
                cb.withMethodBody(
                    "marrow$resetForReuse",
                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.aconst_null();
                        code.putfield(CD_GUI_RENDER_STATE_NODE, "up", CD_GUI_RENDER_STATE_NODE);
                        code.aload(0);
                        code.lconst_0();
                        code.putfield(CD_GUI_RENDER_STATE_NODE, FIELD_SPATIAL_TAG, ConstantDescs.CD_long);
                        code.aload(0);
                        code.aload(0);
                        code.getfield(CD_GUI_RENDER_STATE_NODE, "elementStates", CD_LIST);
                        code.aload(0);
                        code.getfield(CD_GUI_RENDER_STATE_NODE, FIELD_CACHED_ELEMENTS, CD_LIST);
                        code.iload(1);
                        code.invokestatic(CD_GUI_SPATIAL, "recycleElementList", recycleDesc);
                        code.putfield(CD_GUI_RENDER_STATE_NODE, FIELD_CACHED_ELEMENTS, CD_LIST);
                        for (String f : new String[] {
                            "elementStates", "glyphStates", "itemStates", "textStates", "picturesInPictureStates"
                        }) {
                            code.aload(0);
                            code.aconst_null();
                            code.putfield(CD_GUI_RENDER_STATE_NODE, f, CD_LIST);
                        }
                        code.return_();
                    }
                );
            }
        });
        requireAll(CLS_GUI_RENDER_STATE_NODE, sawAddElem, "addGuiElement");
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

    private static void requireField(ClassModel model, String owner, String name, String desc) {
        for (FieldModel fm : model.fields()) {
            if ((fm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0
                && name.equals(fm.fieldName().stringValue())
                && desc.equals(fm.fieldType().stringValue())) {
                return;
            }
        }
        throw new IllegalArgumentException(
            "Required scene hook field missing in " + owner + ": " + name + " " + desc);
    }

    private static void requireAll(String owner, boolean[] matched, String... labels) {
        for (int i = 0; i < matched.length; i++) {
            if (!matched[i]) {
                throw new IllegalArgumentException("Required scene hook did not match " + owner + "." + labels[i]);
            }
        }
    }
}