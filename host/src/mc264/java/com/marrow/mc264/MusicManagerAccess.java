package com.marrow.mc264;

import net.minecraft.client.resources.sounds.SoundInstance;

/**
 * Zero-reflection field-accessor interface woven onto
 * {@code net.minecraft.client.sounds.MusicManager} by {@code Mc264Hooks}.
 * Client-only.
 */
public interface MusicManagerAccess {
    /** Reads private {@code MusicManager.currentMusic}. */
    SoundInstance marrow$getCurrentMusic();

    /** Reads private {@code MusicManager.nextSongDelay}. */
    int marrow$getNextSongDelay();
}
