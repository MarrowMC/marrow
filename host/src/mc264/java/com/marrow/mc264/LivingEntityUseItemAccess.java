package com.marrow.mc264;

import net.minecraft.world.item.ItemStack;

/**
 * Zero-reflection accessor interface woven onto {@code net.minecraft.world.entity.LivingEntity}
 * on the client by {@code Mc264Hooks} to write protected {@code useItem} and
 * {@code useItemRemaining} without touching {@code SynchedEntityData}.
 */
public interface LivingEntityUseItemAccess {
    /** Writes {@code LivingEntity.useItem} directly. */
    void marrow$setUseItem(ItemStack stack);

    /** Writes {@code LivingEntity.useItemRemaining} directly. */
    void marrow$setUseItemRemaining(int ticks);
}
