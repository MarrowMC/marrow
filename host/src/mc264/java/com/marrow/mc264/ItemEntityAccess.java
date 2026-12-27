package com.marrow.mc264;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;

/**
 * Zero-reflection accessor interface woven onto
 * {@code net.minecraft.world.entity.item.ItemEntity} by {@code Mc264Hooks} to read its private
 * {@code thrower} reference directly, including when the throwing entity is offline. Common (safe
 * on dedicated servers; zero client imports).
 */
public interface ItemEntityAccess {
    /** Reads private {@code ItemEntity.thrower}. */
    EntityReference<Entity> marrow$getThrower();
}
