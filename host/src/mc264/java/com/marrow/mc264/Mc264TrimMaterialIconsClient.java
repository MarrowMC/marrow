package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntExtDir;
import com.mojang.math.Transformation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.item.ClientItem;
import net.minecraft.client.renderer.item.CompositeModel;
import net.minecraft.client.renderer.item.ConditionalItemModel;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.SelectItemModel;
import net.minecraft.client.renderer.item.properties.select.SelectItemModelProperty;
import net.minecraft.client.renderer.item.properties.select.TrimMaterialProperty;
import net.minecraft.client.resources.model.ClientItemInfoLoader;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.equipment.trim.TrimMaterial;
import org.joml.Matrix4f;

/**
 * Client-only injector for declarative {@code MEXT}/{@code MTMI} v1 armor trim material icons
 * ({@code ContentPackBuilder.add_trim_material_icon}).
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; never loaded on dedicated
 * servers. Hooks {@link ClientItemInfoLoader#scheduleLoad} (before
 * {@code ModelManager.discoverModelDependencies}) so injected overlay models
 * ({@code marrow:item/trim_overlay/<slot>_<suffix>}, synthesized by {@code VirtualPackV2}) are
 * discovered and baked normally. Uses a single {@code volatile boolean} fast path
 * ({@link HostCoreRuntime#hasTrimMaterialIcons()}) when no {@code MTMI} entries are mounted.
 *
 * <p>Each injected case wraps {@code [fallback, overlay]} in a {@link CompositeModel.Unbaked}:
 * {@code fallback} retains its own tints (such as leather armor dye) while {@code overlay} has no
 * tints and scales Z by {@code 1.008f} around the item center (expanding {@code 7.5..8.5} to
 * {@code 7.496..8.504}, matching {@code 4 * ItemModelGenerator.LAYER_OFFSET = 0.004f}) so it sits
 * cleanly outside {@code layer0..layer3} on both faces without z-fighting in GUI, hand, item
 * frames, or on the ground. Existing cases for a material are always preserved.
 */
public final class Mc264TrimMaterialIconsClient {
    private static final String[] SLOTS = { "helmet", "chestplate", "leggings", "boots" };

    /** Slight Z-only expansion around the item center ({@code 4 * ItemModelGenerator.LAYER_OFFSET}). */
    static final Transformation OVERLAY_TRANSFORM = new Transformation(new Matrix4f().translate(0.0f, 0.0f, 0.5f).scale(1.0f, 1.0f, 1.008f).translate(0.0f, 0.0f, -0.5f));

    private Mc264TrimMaterialIconsClient() {}

    /**
     * {@code tailFilterReturn} on {@link ClientItemInfoLoader#scheduleLoad}. Returns {@code future}
     * untouched (zero allocation) when no {@code MTMI} entries are active.
     */
    public static CompletableFuture<ClientItemInfoLoader.LoadedClientInfos> filterScheduledLoad(
        CompletableFuture<ClientItemInfoLoader.LoadedClientInfos> future
    ) {
        if (future == null) {
            return null;
        }
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || !rt.hasTrimMaterialIcons()) {
            return future;
        }
        McntExtDir.TrimMaterialIconDef[] defs = rt.trimMaterialIconDefs();
        if (defs.length == 0) {
            return future;
        }
        return future.thenApply(infos -> inject(infos, defs));
    }

    /** Injects missing {@code MTMI} cases into all {@code minecraft:trim_material} selects in {@code infos}. */
    static ClientItemInfoLoader.LoadedClientInfos inject(
        ClientItemInfoLoader.LoadedClientInfos infos,
        McntExtDir.TrimMaterialIconDef[] defs
    ) {
        if (infos == null || defs == null || defs.length == 0 || infos.contents().isEmpty()) {
            return infos;
        }
        Map<Identifier, ClientItem> src = infos.contents();
        HashMap<Identifier, ClientItem> updated = null;
        for (Map.Entry<Identifier, ClientItem> e : src.entrySet()) {
            Identifier itemId = e.getKey();
            ClientItem ci = e.getValue();
            if (itemId == null || ci == null || ci.model() == null) continue;
            ItemModel.Unbaked nextModel = transformModel(itemId, ci.model(), defs);
            if (nextModel != ci.model()) {
                if (updated == null) {
                    updated = new HashMap<>(src);
                }
                updated.put(itemId, new ClientItem(nextModel, ci.properties(), ci.registrySwapper()));
            }
        }
        return updated != null ? new ClientItemInfoLoader.LoadedClientInfos(updated) : infos;
    }

    /** Recursively injects missing {@code MTMI} cases into {@code model}, returning {@code model} if unchanged. */
    static ItemModel.Unbaked transformModel(
        Identifier itemId,
        ItemModel.Unbaked model,
        McntExtDir.TrimMaterialIconDef[] defs
    ) {
        if (model == null || defs == null || defs.length == 0) {
            return model;
        }
        if (model instanceof SelectItemModel.Unbaked sel) {
            if (sel.unbakedSwitch().property() instanceof TrimMaterialProperty) {
                return injectTrimSelect(itemId, sel, defs);
            }
            return transformOtherSelect(itemId, sel, defs);
        }
        if (model instanceof ConditionalItemModel.Unbaked cond) {
            ItemModel.Unbaked t = transformModel(itemId, cond.onTrue(), defs);
            ItemModel.Unbaked f = transformModel(itemId, cond.onFalse(), defs);
            if (t == cond.onTrue() && f == cond.onFalse()) return model;
            return new ConditionalItemModel.Unbaked(cond.transformation(), cond.property(), t, f);
        }
        if (model instanceof CompositeModel.Unbaked comp) {
            List<ItemModel.Unbaked> orig = comp.models();
            ArrayList<ItemModel.Unbaked> next = null;
            for (int i = 0; i < orig.size(); i++) {
                ItemModel.Unbaked child = orig.get(i);
                ItemModel.Unbaked tc = transformModel(itemId, child, defs);
                if (tc != child) {
                    if (next == null) next = new ArrayList<>(orig);
                    next.set(i, tc);
                }
            }
            return next != null ? new CompositeModel.Unbaked(List.copyOf(next), comp.transformation()) : model;
        }
        return model;
    }

    private static <P extends SelectItemModelProperty<T>, T> SelectItemModel.UnbakedSwitch<P, T> transformSwitch(
        Identifier itemId,
        SelectItemModel.UnbakedSwitch<P, T> sw,
        McntExtDir.TrimMaterialIconDef[] defs
    ) {
        List<SelectItemModel.SwitchCase<T>> orig = sw.cases();
        ArrayList<SelectItemModel.SwitchCase<T>> next = null;
        for (int i = 0; i < orig.size(); i++) {
            SelectItemModel.SwitchCase<T> sc = orig.get(i);
            ItemModel.Unbaked tm = transformModel(itemId, sc.model(), defs);
            if (tm != sc.model()) {
                if (next == null) next = new ArrayList<>(orig);
                next.set(i, new SelectItemModel.SwitchCase<>(sc.values(), tm));
            }
        }
        return next != null ? new SelectItemModel.UnbakedSwitch<>(sw.property(), List.copyOf(next)) : sw;
    }

    private static ItemModel.Unbaked transformOtherSelect(
        Identifier itemId,
        SelectItemModel.Unbaked sel,
        McntExtDir.TrimMaterialIconDef[] defs
    ) {
        SelectItemModel.UnbakedSwitch<?, ?> sw = sel.unbakedSwitch();
        SelectItemModel.UnbakedSwitch<?, ?> nextSw = transformSwitch(itemId, sw, defs);
        Optional<ItemModel.Unbaked> fb = sel.fallback();
        Optional<ItemModel.Unbaked> nextFb = fb;
        if (fb.isPresent()) {
            ItemModel.Unbaked tf = transformModel(itemId, fb.get(), defs);
            if (tf != fb.get()) nextFb = Optional.of(tf);
        }
        if (nextSw == sw && nextFb == fb) return sel;
        return new SelectItemModel.Unbaked(sel.transformation(), nextSw, nextFb);
    }

    @SuppressWarnings("unchecked")
    private static ItemModel.Unbaked injectTrimSelect(
        Identifier itemId,
        SelectItemModel.Unbaked sel,
        McntExtDir.TrimMaterialIconDef[] defs
    ) {
        if (sel.fallback().isEmpty()) {
            return sel;
        }
        ItemModel.Unbaked fallback = sel.fallback().get();
        SelectItemModel.UnbakedSwitch<TrimMaterialProperty, ResourceKey<TrimMaterial>> sw =
            (SelectItemModel.UnbakedSwitch<TrimMaterialProperty, ResourceKey<TrimMaterial>>) sel.unbakedSwitch();
        String slot = inferSlot(itemId, sw.cases(), fallback);
        if (slot == null) {
            return sel;
        }
        HashSet<Identifier> existing = new HashSet<>();
        for (SelectItemModel.SwitchCase<ResourceKey<TrimMaterial>> sc : sw.cases()) {
            for (ResourceKey<TrimMaterial> rk : sc.values()) {
                if (rk != null) existing.add(rk.identifier());
            }
        }
        ArrayList<SelectItemModel.SwitchCase<ResourceKey<TrimMaterial>>> out = null;
        for (McntExtDir.TrimMaterialIconDef d : defs) {
            if (d == null || !McntExtDir.isValidTrimMaterialSuffix(d.suffix())) continue;
            Identifier matId = Identifier.tryParse(d.material());
            if (matId == null || !existing.add(matId)) continue;
            Identifier overlayId = Identifier.fromNamespaceAndPath(
                "marrow", "item/trim_overlay/" + slot + "_" + d.suffix());
            ItemModel.Unbaked overlay = new CuboidItemModelWrapper.Unbaked(
                overlayId, Optional.of(OVERLAY_TRANSFORM), List.of());
            ItemModel.Unbaked combined = new CompositeModel.Unbaked(
                List.of(fallback, overlay), Optional.empty());
            if (out == null) {
                out = new ArrayList<>(sw.cases().size() + defs.length);
                out.addAll(sw.cases());
            }
            out.add(new SelectItemModel.SwitchCase<>(
                List.of(ResourceKey.create(Registries.TRIM_MATERIAL, matId)), combined));
        }
        if (out == null) {
            return sel;
        }
        return new SelectItemModel.Unbaked(
            sel.transformation(),
            new SelectItemModel.UnbakedSwitch<>(sw.property(), List.copyOf(out)),
            sel.fallback());
    }

    static String inferSlot(
        Identifier itemId,
        List<SelectItemModel.SwitchCase<ResourceKey<TrimMaterial>>> cases,
        ItemModel.Unbaked fallback
    ) {
        if (itemId != null) {
            String s = matchSlotSuffix(itemId.getPath());
            if (s != null) return s;
        }
        if (cases != null) {
            for (SelectItemModel.SwitchCase<ResourceKey<TrimMaterial>> sc : cases) {
                if (sc.model() instanceof CuboidItemModelWrapper.Unbaked cw) {
                    String s = matchSlotToken(cw.model().getPath());
                    if (s != null) return s;
                }
            }
        }
        if (fallback instanceof CuboidItemModelWrapper.Unbaked cw) {
            return matchSlotToken(cw.model().getPath());
        }
        return null;
    }

    private static String matchSlotSuffix(String path) {
        if (path == null) return null;
        for (String slot : SLOTS) {
            if (path.equals(slot) || path.endsWith("_" + slot) || path.endsWith("/" + slot)) {
                return slot;
            }
        }
        return null;
    }

    private static String matchSlotToken(String path) {
        String s = matchSlotSuffix(path);
        if (s != null || path == null) return s;
        for (String slot : SLOTS) {
            if (path.contains("_" + slot + "_") || path.contains("/" + slot + "_") || path.startsWith(slot + "_")) {
                return slot;
            }
        }
        return null;
    }
}
