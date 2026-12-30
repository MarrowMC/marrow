package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.entity.player.Player} at class-load time by
 * {@code ClassFileHooker}.
 */
public interface MarrowPlayerSleepAccess {
    /** Reads {@code Player.sleepCounter}. */
    int marrow$getSleepCounter();

    /** Writes {@code Player.sleepCounter}. */
    void marrow$setSleepCounter(int ticks);
}
