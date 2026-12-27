package com.marrow.mc264;

import net.minecraft.client.sounds.SoundEngine;

/**
 * Zero-reflection read-only field-accessor interface woven onto
 * {@code net.minecraft.client.sounds.SoundManager} by {@code Mc264Hooks}.
 *
 * <p>Client-only; listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public interface SoundManagerAccess {
    /** Reads private {@code SoundManager.soundEngine}. */
    SoundEngine marrow$getSoundEngine();
}