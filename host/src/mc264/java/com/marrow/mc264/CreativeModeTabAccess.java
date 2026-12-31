package com.marrow.mc264;

import java.util.Collection;
import java.util.Set;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

/**
 * Zero-reflection field-accessor interface woven onto
 * {@code net.minecraft.world.item.CreativeModeTab} by {@code Mc264Hooks}.
 */
public interface CreativeModeTabAccess {
    /** Reads private {@code CreativeModeTab.displayItemsGenerator}. */
    CreativeModeTab.DisplayItemsGenerator marrow$getDisplayItemsGenerator();

    /** Writes private {@code CreativeModeTab.displayItems}. */
    void marrow$setDisplayItems(Collection<ItemStack> items);

    /** Writes private {@code CreativeModeTab.displayItemsSearchTab}. */
    void marrow$setDisplayItemsSearchTab(Set<ItemStack> items);
}
