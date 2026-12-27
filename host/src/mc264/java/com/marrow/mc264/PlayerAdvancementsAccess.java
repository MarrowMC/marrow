package com.marrow.mc264;

import java.util.Map;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;

/**
 * Zero-reflection read-only field-accessor interface woven onto
 * {@code net.minecraft.server.PlayerAdvancements} by {@code Mc264Hooks} so
 * {@code WorldRead.player_has_advancement} never mutates {@code progress} via
 * {@code getOrStartProgress}. Dedicated-server safe (no client references).
 */
public interface PlayerAdvancementsAccess {
    /** Reads private {@code PlayerAdvancements.progress}. */
    Map<AdvancementHolder, AdvancementProgress> marrow$getProgress();
}
