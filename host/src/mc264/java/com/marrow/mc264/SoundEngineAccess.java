package com.marrow.mc264;

import java.util.Map;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.ChannelAccess;

/**
 * Zero-reflection read-only field-accessor interface woven onto
 * {@code net.minecraft.client.sounds.SoundEngine} by {@code Mc264Hooks}.
 *
 * <p>Client-only; listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public interface SoundEngineAccess {
    /** Reads private {@code SoundEngine.loaded}. */
    boolean marrow$isLoaded();

    /** Reads private {@code SoundEngine.instanceToChannel}. */
    Map<SoundInstance, ChannelAccess.ChannelHandle> marrow$getInstanceToChannel();

    /** Reads private {@code SoundEngine.queuedSounds}. */
    Map<SoundInstance, Integer> marrow$getQueuedSounds();
}