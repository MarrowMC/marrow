package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.entity.projectile.FishingHook} at class-load time by
 * {@code ClassFileHooker}.
 */
public interface MarrowFishingHookAccess {
    /** Reads {@code FishingHook.nibble} (positive while a fish is currently biting). */
    int marrow$getNibble();

    /** Reads {@code FishingHook.timeUntilLured}. */
    int marrow$getTimeUntilLured();

    /** Writes {@code FishingHook.timeUntilLured}. */
    void marrow$setTimeUntilLured(int ticks);

    /** Reads {@code FishingHook.timeUntilHooked}. */
    int marrow$getTimeUntilHooked();

    /** Writes {@code FishingHook.timeUntilHooked}. */
    void marrow$setTimeUntilHooked(int ticks);
}