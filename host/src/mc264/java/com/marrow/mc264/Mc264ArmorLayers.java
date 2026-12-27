package com.marrow.mc264;

import com.marrow.hostcore.LayeredModelCodec;
import com.marrow.hostcore.LayeredModelCodec.ArmorLayerSpec;
import com.mojang.blaze3d.vertex.PoseStack;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.object.equipment.ElytraModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.DyedItemColor;

/**
 * Per-stack multi-layer 3D worn armor renderer for {@value LayeredModelCodec#KEY_ARMOR_LAYERS}
 * on standalone Minecraft {@code 26.4.1} (hooked into {@code EquipmentLayerRenderer.renderLayers}).
 *
 * <p>Allows modular armor (plating + maille + embellishment + dyed/emissive/translucent overlays
 * and wings) to render arbitrary per-stack layer combinations from a single
 * {@code DataComponents.EQUIPPABLE} {@code asset_id} while preserving vanilla
 * {@code DataComponents.TRIM} and enchantment glint on top.
 */
public final class Mc264ArmorLayers {
    private static final int PARSED_CACHE_SLOTS = 512;
    private static final int PARSED_CACHE_MASK = PARSED_CACHE_SLOTS - 1;
    private static final int MAX_TEXTURE_CACHE = 2048;
    private static final String ELYTRA_LEFT_WING = "left_wing";
    private static final String ELYTRA_RIGHT_WING = "right_wing";
    private static final Object WING_MODEL_LOCK = new Object();
    // Dedicated per-(baby, side) ElytraModel instances: [0]=adult left, [1]=adult right,
    // [2]=baby left, [3]=baby right. In 26.4.1, SubmitNodeCollector.submitModel is deferred to
    // ModelFeatureRenderer.prepareModel (which calls setupAnim(state) then renderToBuffer), so
    // toggling ModelPart.visible on WingsLayer's shared ElytraModel and restoring it in finally
    // would lose the toggle before flush.
    private static final ElytraModel[] SINGLE_WING_MODELS = new ElytraModel[4];

    private static final Map<String, EquipmentClientInfo.LayerType> LAYER_TYPE_BY_NAME;

    static {
        java.util.HashMap<String, EquipmentClientInfo.LayerType> map = new java.util.HashMap<>();
        for (EquipmentClientInfo.LayerType lt : EquipmentClientInfo.LayerType.values()) {
            map.put(lt.getSerializedName(), lt);
        }
        LAYER_TYPE_BY_NAME = Collections.unmodifiableMap(map);
    }

    private record ParsedSlot(WeakReference<CustomData> ref, ParsedArmor parsed) {}

    private record ResolvedGroup(
        List<ArmorLayerSpec> visible,
        boolean hasAny,
        boolean keepBase
    ) {
        static final ResolvedGroup NONE = new ResolvedGroup(List.of(), false, true);
    }

    private record ParsedArmor(EnumMap<EquipmentClientInfo.LayerType, ResolvedGroup> byType) {
        static final ParsedArmor EMPTY = new ParsedArmor(null);

        ResolvedGroup get(EquipmentClientInfo.LayerType type) {
            if (byType == null || type == null) return ResolvedGroup.NONE;
            ResolvedGroup g = byType.get(type);
            return g != null ? g : ResolvedGroup.NONE;
        }
    }

    private record TexKey(EquipmentClientInfo.LayerType type, String raw) {}

    private static final AtomicReferenceArray<ParsedSlot> PARSED_CACHE =
        new AtomicReferenceArray<>(PARSED_CACHE_SLOTS);

    private static final Map<TexKey, Identifier> RESOLVED_TEX_CACHE =
        Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<TexKey, Identifier> eldest) {
                return size() > MAX_TEXTURE_CACHE;
            }
        });

    private static final Map<Identifier, Boolean> EXISTS_CACHE =
        Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<Identifier, Boolean> eldest) {
                return size() > MAX_TEXTURE_CACHE;
            }
        });

    private Mc264ArmorLayers() {}

    /** Clears parsed-stack, resolved-texture, and texture-existence caches on {@code F3+T} or reset. */
    public static void onModelsReloaded() {
        RESOLVED_TEX_CACHE.clear();
        EXISTS_CACHE.clear();
        for (int i = 0; i < PARSED_CACHE_SLOTS; i++) {
            PARSED_CACHE.set(i, null);
        }
        synchronized (WING_MODEL_LOCK) {
            java.util.Arrays.fill(SINGLE_WING_MODELS, null);
        }
    }

    /** Returns the number of cached texture-existence lookups (for tests and diagnostics). */
    public static int resolvedTextureCacheSize() {
        return RESOLVED_TEX_CACHE.size();
    }

    /**
     * Resolves an armor layer texture token into a full {@code textures/...png} {@link Identifier}.
     * Short IDs (such as {@code ns:plate_bronze}) expand to
     * {@code ns:textures/entity/equipment/<layer_type>/plate_bronze.png}, matching vanilla
     * {@link EquipmentClientInfo.Layer#getTextureLocation}. Explicit {@code .png} paths are kept
     * (prepending {@code textures/} when omitted).
     */
    public static Identifier resolveTextureLocation(EquipmentClientInfo.LayerType layerType, String raw) {
        if (layerType == null || raw == null || raw.isEmpty() || LayeredModelCodec.ARMOR_TEXTURE_NONE.equals(raw)) {
            return null;
        }
        TexKey key = new TexKey(layerType, raw);
        Identifier cached = RESOLVED_TEX_CACHE.get(key);
        if (cached != null) return cached;
        Identifier id = Identifier.tryParse(raw);
        if (id == null) return null;
        String path = id.getPath();
        Identifier resolved;
        if (path.endsWith(".png")) {
            resolved = path.startsWith("textures/")
                ? id
                : Identifier.fromNamespaceAndPath(id.getNamespace(), "textures/" + path);
        } else {
            resolved = Identifier.fromNamespaceAndPath(
                id.getNamespace(),
                "textures/entity/equipment/" + layerType.getSerializedName() + "/" + path + ".png"
            );
        }
        RESOLVED_TEX_CACHE.put(key, resolved);
        return resolved;
    }

    /** Applies a layer's {@code 0..15} luminosity boost to packed {@code (block, sky)} light coordinates. */
    public static int applyLuminosity(int packedLight, int luminosity, boolean emissive) {
        if (emissive) return LightCoordsUtil.FULL_BRIGHT;
        int lum = LayeredModelCodec.clampLuminosity(luminosity);
        if (lum <= 0) return packedLight;
        int bl = Math.max(LightCoordsUtil.block(packedLight), lum);
        int sl = LightCoordsUtil.sky(packedLight);
        return LightCoordsUtil.pack(bl, sl);
    }

    /**
     * Hook right after {@code EquipmentClientInfo.getLayers(layerType)} in
     * {@code EquipmentLayerRenderer.renderLayers}. Drops static base layers when {@code stack}
     * declares replacing {@code marrow:armor_layers} entries for {@code layerType}.
     */
    public static List<EquipmentClientInfo.Layer> filterBaseLayers(
        List<EquipmentClientInfo.Layer> baseLayers,
        EquipmentClientInfo.LayerType layerType,
        ItemStack stack
    ) {
        ResolvedGroup group = lookup(stack).get(layerType);
        if (!group.hasAny() || group.keepBase()) {
            return baseLayers;
        }
        return List.of();
    }

    /**
     * Hook right after {@code layers.isEmpty()} in {@code EquipmentLayerRenderer.renderLayers}.
     * Keeps execution alive when custom layers exist for {@code layerType} (even if the static
     * equipment asset defines none, or {@link #filterBaseLayers} cleared them for replacement).
     */
    public static boolean isEmptyAfterCustom(
        boolean baseEmpty,
        EquipmentClientInfo.LayerType layerType,
        ItemStack stack
    ) {
        if (!baseEmpty) return false;
        ResolvedGroup group = lookup(stack).get(layerType);
        return group.visible().isEmpty();
    }

    /**
     * Hook right after the base-layer loop (and before vanilla {@code DataComponents.TRIM} and
     * {@code trimmedArmorGlint}) in {@code EquipmentLayerRenderer.renderLayers}.
     *
     * @return updated submission {@code order}.
     */
    @SuppressWarnings("unchecked")
    public static int renderCustomLayers(
        EquipmentClientInfo.LayerType layerType,
        Model<?> model,
        Object state,
        ItemStack stack,
        PoseStack poseStack,
        SubmitNodeCollector nodeCollector,
        int packedLight,
        Identifier playerOverrideTexture,
        int outlineColor,
        int order
    ) {
        ResolvedGroup group = lookup(stack).get(layerType);
        if (group.visible().isEmpty() || model == null || poseStack == null || nodeCollector == null) {
            return order;
        }
        boolean hasTrim = stack.get(DataComponents.TRIM) != null
            && layerType != EquipmentClientInfo.LayerType.HUMANOID_BABY;
        boolean applyFoil = stack.hasFoil() && !hasTrim;
        int dyeColor = 0;
        boolean dyeLoaded = false;
        int nextOrder = order;

        List<ArmorLayerSpec> list = group.visible();
        for (int i = 0; i < list.size(); i++) {
            ArmorLayerSpec spec = list.get(i);
            int color = spec.argbTint();
            if ((spec.flags() & LayeredModelCodec.ARMOR_FLAG_DYEABLE) != 0) {
                if (!dyeLoaded) {
                    dyeColor = DyedItemColor.getOrDefault(stack, -1);
                    dyeLoaded = true;
                }
                color = LayeredModelCodec.multiplyArgb(color, dyeColor);
            }
            if (color == 0) continue;

            Identifier tex;
            if ((spec.flags() & LayeredModelCodec.ARMOR_FLAG_USE_PLAYER_TEXTURE) != 0
                && playerOverrideTexture != null) {
                tex = playerOverrideTexture;
            } else {
                tex = resolveTextureLocation(layerType, spec.texture());
                if (tex == null) continue;
                if ((spec.flags() & LayeredModelCodec.ARMOR_FLAG_SKIP_MISSING) != 0 && !textureExists(tex)) {
                    continue;
                }
            }

            boolean emissive = (spec.flags() & LayeredModelCodec.ARMOR_FLAG_EMISSIVE) != 0;
            boolean translucent = (spec.flags() & LayeredModelCodec.ARMOR_FLAG_TRANSLUCENT) != 0
                || ((color >>> 24) & 0xFF) < 255;
            boolean layerFoil = applyFoil && (spec.flags() & LayeredModelCodec.ARMOR_FLAG_NO_FOIL) == 0;
            // All armor layers must share LayeringTransform.VIEW_OFFSET_Z_LAYERING so overlays do
            // not lose the depth test against earlier armorCutoutNoCull layers on the same mesh.
            // RenderTypes.wolfArmorCracks is vanilla's translucent, no-cull, lightmapped armor
            // overlay pass (VIEW_OFFSET_Z_LAYERING + withForcedSolidModelPhase).
            RenderType rt;
            if (translucent) {
                rt = RenderTypes.wolfArmorCracks(tex);
            } else if (layerFoil) {
                rt = RenderTypes.armorCutoutNoCullGlint(tex);
            } else {
                rt = RenderTypes.armorCutoutNoCull(tex);
            }
            int light = applyLuminosity(packedLight, spec.luminosity(), emissive);
            Model<Object> layerModel = (Model<Object>) selectLayerModel(layerType, model, state, spec.flags());
            nodeCollector.order(nextOrder++).submitModel(
                layerModel, state, poseStack, rt, light,
                OverlayTexture.NO_OVERLAY, color, null, outlineColor
            );
        }
        return nextOrder;
    }

    private static boolean textureExists(Identifier tex) {
        Boolean cached = EXISTS_CACHE.get(tex);
        if (cached != null) return cached.booleanValue();
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return false;
        ResourceManager rm = mc.getResourceManager();
        if (rm == null) return false;
        boolean exists = rm.getResource(tex).isPresent();
        EXISTS_CACHE.put(tex, Boolean.valueOf(exists));
        return exists;
    }

    /**
     * Selects the model to submit for one {@code marrow:armor_layers} entry. For
     * {@link EquipmentClientInfo.LayerType#WINGS} with an {@link ElytraModel} and
     * {@link HumanoidRenderState}, setting only {@link LayeredModelCodec#ARMOR_FLAG_LEFT_WING} or
     * only {@link LayeredModelCodec#ARMOR_FLAG_RIGHT_WING} returns a dedicated cached single-wing
     * {@link ElytraModel} (adult or baby) so deferred {@code ModelFeatureRenderer} rendering keeps
     * the other wing hidden without mutating vanilla's shared model. Neither or both flags set
     * returns {@code model} (both wings); non-{@code wings} layer types are a no-op.
     */
    static Model<?> selectLayerModel(
        EquipmentClientInfo.LayerType layerType,
        Model<?> model,
        Object state,
        int flags
    ) {
        if (layerType != EquipmentClientInfo.LayerType.WINGS
            || !(model instanceof ElytraModel)
            || !(state instanceof HumanoidRenderState hrs)) {
            return model;
        }
        boolean left = (flags & LayeredModelCodec.ARMOR_FLAG_LEFT_WING) != 0;
        boolean right = (flags & LayeredModelCodec.ARMOR_FLAG_RIGHT_WING) != 0;
        if (left == right) {
            return model;
        }
        return singleWingElytraModel(hrs.isBaby, left);
    }

    private static ElytraModel singleWingElytraModel(boolean baby, boolean leftOnly) {
        int idx = (baby ? 2 : 0) | (leftOnly ? 0 : 1);
        synchronized (WING_MODEL_LOCK) {
            ElytraModel cached = SINGLE_WING_MODELS[idx];
            if (cached != null) {
                return cached;
            }
            LayerDefinition def = ElytraModel.createLayer();
            if (baby) {
                def = def.apply(ElytraModel.BABY_TRANSFORMER);
            }
            ModelPart root = def.bakeRoot();
            root.getChild(ELYTRA_LEFT_WING).visible = leftOnly;
            root.getChild(ELYTRA_RIGHT_WING).visible = !leftOnly;
            ElytraModel created = new ElytraModel(root);
            SINGLE_WING_MODELS[idx] = created;
            return created;
        }
    }

    static int singleWingModelCacheCountForTest() {
        int count = 0;
        synchronized (WING_MODEL_LOCK) {
            for (ElytraModel m : SINGLE_WING_MODELS) {
                if (m != null) count++;
            }
        }
        return count;
    }

    static ParsedArmor parseForTest(String raw) {
        return buildParsed(LayeredModelCodec.parseArmorLayers(raw));
    }

    static boolean keepsBaseForTest(String raw, EquipmentClientInfo.LayerType type) {
        return parseForTest(raw).get(type).keepBase();
    }

    static int visibleCountForTest(String raw, EquipmentClientInfo.LayerType type) {
        return parseForTest(raw).get(type).visible().size();
    }

    private static ParsedArmor lookup(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return ParsedArmor.EMPTY;
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null || cd.isEmpty()) return ParsedArmor.EMPTY;
        int idx = System.identityHashCode(cd) & PARSED_CACHE_MASK;
        ParsedSlot slot = PARSED_CACHE.get(idx);
        if (slot != null && slot.ref().get() == cd) {
            return slot.parsed();
        }
        CompoundTag tag = cd.copyTag();
        String raw = Mc264LayeredItemModel.readCustomDataString(
            tag, LayeredModelCodec.KEY_ARMOR_LAYERS, LayeredModelCodec.HASH_ARMOR_LAYERS);
        ParsedArmor parsed = (raw == null || raw.isBlank())
            ? ParsedArmor.EMPTY
            : buildParsed(LayeredModelCodec.parseArmorLayers(raw));
        PARSED_CACHE.set(idx, new ParsedSlot(new WeakReference<>(cd), parsed));
        return parsed;
    }

    private static ParsedArmor buildParsed(List<ArmorLayerSpec> specs) {
        if (specs.isEmpty()) return ParsedArmor.EMPTY;
        EnumMap<EquipmentClientInfo.LayerType, java.util.ArrayList<ArmorLayerSpec>> buckets =
            new EnumMap<>(EquipmentClientInfo.LayerType.class);
        EnumMap<EquipmentClientInfo.LayerType, Boolean> anyReplace =
            new EnumMap<>(EquipmentClientInfo.LayerType.class);
        for (int i = 0; i < specs.size(); i++) {
            ArmorLayerSpec s = specs.get(i);
            EquipmentClientInfo.LayerType lt = LAYER_TYPE_BY_NAME.get(s.layerType());
            if (lt == null) continue;
            java.util.ArrayList<ArmorLayerSpec> list =
                buckets.computeIfAbsent(lt, k -> new java.util.ArrayList<>(2));
            if (!s.isOverlay() || s.isHideMarker()) {
                anyReplace.put(lt, Boolean.TRUE);
            }
            if (!s.isHideMarker()) {
                list.add(s);
            }
        }
        if (buckets.isEmpty()) return ParsedArmor.EMPTY;
        EnumMap<EquipmentClientInfo.LayerType, ResolvedGroup> out =
            new EnumMap<>(EquipmentClientInfo.LayerType.class);
        for (Map.Entry<EquipmentClientInfo.LayerType, java.util.ArrayList<ArmorLayerSpec>> e : buckets.entrySet()) {
            boolean keepBase = !Boolean.TRUE.equals(anyReplace.get(e.getKey()));
            List<ArmorLayerSpec> vis = e.getValue().isEmpty()
                ? List.of() : Collections.unmodifiableList(e.getValue());
            out.put(e.getKey(), new ResolvedGroup(vis, true, keepBase));
        }
        return new ParsedArmor(out);
    }
}
