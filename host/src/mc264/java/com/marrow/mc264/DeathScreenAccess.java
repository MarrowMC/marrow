package com.marrow.mc264;

import net.minecraft.network.chat.Component;

/**
 * Zero-reflection read-only field-accessor interface woven onto
 * {@code net.minecraft.client.gui.screens.DeathScreen} by {@code Mc264Hooks}.
 *
 * <p>Client-only; listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public interface DeathScreenAccess {
    /** Reads private {@code DeathScreen.delayTicker} (elapsed ticks since {@code init()}). */
    int marrow$getDelayTicker();

    /** Reads private {@code DeathScreen.causeOfDeath} (may be {@code null}). */
    Component marrow$getCauseOfDeath();

    /** Reads private {@code DeathScreen.deathScore}. */
    Component marrow$getDeathScore();
}