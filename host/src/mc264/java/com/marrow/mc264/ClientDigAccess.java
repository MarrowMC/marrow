package com.marrow.mc264;

import net.minecraft.core.BlockPos;

/** Typed access to the local game mode, injected by Mc264Hooks on the client only. */
public interface ClientDigAccess {
    /** The active target, meaningful only while isDestroying() is true. */
    BlockPos marrow$getDestroyBlockPos();

    /** Cooldown consumed by continueDestroyBlock, never reset by the mod. */
    int marrow$getDestroyDelay();

    /** Sync a new hotbar selection before the first swing, as vanilla does for held attacks. */
    void marrow$ensureHasSentCarriedItem();
}
