package com.marrow.bridge;

/**
 * Injected onto {@code net.minecraft.world.item.crafting.CraftingInput} so
 * {@code marrow:crafting_shaped_exact} can read the untrimmed grid dimensions and {@code (left, top)}
 * offset recorded by {@code CraftingInput.ofPositioned} with zero allocation and zero reflection.
 */
public interface MarrowCraftingInputAccess {
    int marrow$getGridPos();

    void marrow$setGridPos(int packed);
}