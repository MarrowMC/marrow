package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.HolderLookup;
import net.minecraft.util.Util;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackLinkedSet;

/**
 * Builds the creative tab contents and loads the creative screen's classes on a background worker,
 * so the first creative inventory open does not do both in one frame.
 *
 * <p>The worker never writes to the live tabs. They change only inside vanilla's own
 * {@code buildContents} call, and only when the contents were built for the same parameters. The
 * search tab also needs the other tabs to hold exactly the stacks its contents were built from.
 */
public final class Mc264CreativePrewarm {
    private record Contents(Collection<ItemStack> display, Set<ItemStack> search) {}

    private record Prepared(
        CreativeModeTab.ItemDisplayParameters params,
        long resetEpoch,
        Map<CreativeModeTab, Contents> contents,
        List<ItemStack> searchSources
    ) {
        boolean matches(FeatureFlagSet features, boolean hasPermissions, HolderLookup.Provider holders) {
            return resetEpoch == MarrowCreativeReset.tabsResetEpoch()
                && !params.needsUpdate(features, hasPermissions, holders);
        }
    }

    /** Classes under {@code net.minecraft.client} that vanilla first loads while the creative screen opens. */
    private static final List<String> SCREEN_CLASSES = List.of(
        "gui.BundleMouseActions",
        "gui.components.ItemTabButton",
        "gui.components.ItemTabButton$Builder",
        "gui.components.inventory.SlotGroup",
        "gui.components.tabs.TabManager",
        "gui.components.tabs.TabNavigationBar",
        "gui.components.tabs.TabNavigationBar$Builder",
        "gui.components.tabs.TabNavigationBar$TabGroup",
        "gui.layouts.FrameLayout",
        "gui.layouts.GridLayout",
        "gui.layouts.LinearLayout",
        "gui.narration.GroupNarration$AsGrid",
        "gui.narration.GroupNarration$AsList",
        "gui.render.DynamicAtlasAllocator$Slot",
        "gui.render.GuiItemAtlas",
        "gui.render.GuiItemAtlas$SlotView",
        "gui.screens.inventory.CreativeInventoryListener",
        "gui.screens.inventory.CreativeModeInventoryScreen$CreativeItemSlotWidget",
        "gui.screens.inventory.CreativeModeInventoryScreen$CreativeModeTabAdapter",
        "gui.screens.inventory.CreativeModeInventoryScreen$CustomCreativeSlot",
        "gui.screens.inventory.CreativeModeInventoryScreen$ItemPickerMenu",
        "gui.screens.inventory.EffectsInInventory",
        "gui.screens.inventory.tooltip.ClientTextTooltip",
        "gui.screens.inventory.tooltip.DefaultTooltipPositioner",
        "gui.screens.inventory.tooltip.TooltipRenderUtil",
        "renderer.SpriteCoordinateExpander",
        "renderer.feature.ItemFeatureRenderer$Submit",
        "renderer.state.gui.GuiItemRenderState");

    private static volatile Prepared prepared;
    private static volatile boolean screenClassesLoaded;

    private Mc264CreativePrewarm() {}

    /** Starts building for these parameters unless that has already been done. Client thread only. */
    static void prepare(FeatureFlagSet features, boolean hasPermissions, HolderLookup.Provider holders) {
        if (features == null || holders == null) {
            return;
        }
        Prepared current = prepared;
        if (current != null && current.matches(features, hasPermissions, holders)) {
            return;
        }
        // Snapshot the tab list and search tab on the client thread so the worker never iterates
        // BuiltInRegistries.CREATIVE_MODE_TAB concurrently with a registry swap.
        List<CreativeModeTab> tabs = List.copyOf(CreativeModeTabs.allTabs());
        CreativeModeTab searchTab = CreativeModeTabs.searchTab();
        Prepared next = new Prepared(
            new CreativeModeTab.ItemDisplayParameters(features, hasPermissions, holders),
            MarrowCreativeReset.tabsResetEpoch(),
            new ConcurrentHashMap<>(),
            new ArrayList<>());
        prepared = next;
        Util.backgroundExecutor().execute(() -> {
            buildTabs(next, tabs, searchTab);
            if (!screenClassesLoaded && isCurrent(next)) {
                loadScreenClasses();
            }
        });
    }

    private static boolean isCurrent(Prepared target) {
        return prepared == target && target.resetEpoch == MarrowCreativeReset.tabsResetEpoch();
    }

    private static void buildTabs(Prepared target, List<CreativeModeTab> tabs, CreativeModeTab searchTab) {
        for (CreativeModeTab tab : tabs) {
            if (!isCurrent(target)) {
                return;
            }
            if (tab == null || tab.getType() != CreativeModeTab.Type.CATEGORY
                || !((Object) tab instanceof CreativeModeTabAccess access)) {
                continue;
            }
            CreativeModeTab.DisplayItemsGenerator gen = access.marrow$getDisplayItemsGenerator();
            if (gen == null) {
                continue;
            }
            CreativeModeTab copy = CreativeModeTab.builder(tab.row(), tab.column())
                .title(tab.getDisplayName())
                .displayItems(gen)
                .build();
            try {
                copy.buildContents(target.params);
            } catch (RuntimeException ex) {
                // Vanilla builds this tab itself on open and reports the failure there.
                continue;
            }
            if (!isCurrent(target)) {
                return;
            }
            Set<ItemStack> search = (Set<ItemStack>) copy.getSearchTabDisplayItems();
            target.searchSources.addAll(search);
            target.contents.put(tab, new Contents(copy.getDisplayItems(), search));
        }
        if (searchTab != null && isCurrent(target)) {
            target.contents.put(
                searchTab,
                new Contents(union(target.searchSources), union(target.searchSources)));
        }
    }

    private static Set<ItemStack> union(List<ItemStack> stacks) {
        Set<ItemStack> union = ItemStackLinkedSet.createTypeAndComponentsSet();
        union.addAll(stacks);
        return union;
    }

    static int expectedScreenClassCount() {
        return SCREEN_CLASSES.size();
    }

    static int loadScreenClasses() {
        ClassLoader cl = Mc264CreativePrewarm.class.getClassLoader();
        int loaded = 0;
        for (String name : SCREEN_CLASSES) {
            try {
                Class.forName("net.minecraft.client." + name, false, cl);
                loaded++;
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Best-effort preload; vanilla will load or report on the render thread when opened.
            }
        }
        screenClassesLoaded = true;
        return loaded;
    }

    private static boolean searchSourcesAreLive(List<ItemStack> sources) {
        int i = 0;
        for (CreativeModeTab tab : CreativeModeTabs.allTabs()) {
            if (tab.getType() == CreativeModeTab.Type.SEARCH) {
                continue;
            }
            for (ItemStack stack : tab.getSearchTabDisplayItems()) {
                if (i == sources.size() || sources.get(i++) != stack) {
                    return false;
                }
            }
        }
        return i == sources.size();
    }

    /** Drops contents prepared for a world the client has left. */
    static void clear() {
        prepared = null;
    }

    /**
     * {@code HEAD_VETO} hook on {@link CreativeModeTab#buildContents}. Returns {@code true} when
     * prepared contents were installed and the generator must not run.
     */
    public static boolean install(CreativeModeTab tab, CreativeModeTab.ItemDisplayParameters params) {
        if (tab == null || params == null || !((Object) tab instanceof CreativeModeTabAccess access)) {
            return false;
        }
        Prepared p = prepared;
        if (p == null || !p.matches(params.enabledFeatures(), params.hasPermissions(), params.holders())) {
            return false;
        }
        Contents contents = p.contents.remove(tab);
        if (contents == null) {
            return false;
        }
        if (tab.getType() == CreativeModeTab.Type.SEARCH) {
            boolean live = searchSourcesAreLive(p.searchSources);
            p.searchSources.clear();
            if (!live) {
                return false;
            }
        }
        access.marrow$setDisplayItems(contents.display);
        access.marrow$setDisplayItemsSearchTab(contents.search);
        Mc264Adapter.onBuildCreativeTabContents(tab, params);
        return true;
    }
}
