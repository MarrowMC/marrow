package com.marrow.mc264;

import net.minecraft.network.chat.Component;

/**
 * Zero-reflection read-only field-accessor interface woven onto
 * {@code net.minecraft.client.gui.Hud} by {@code Mc264Hooks}. Client-only.
 */
public interface HudTitleAccess {
    /** Reads private {@code Hud.title}. */
    Component marrow$getTitle();

    /** Reads private {@code Hud.titleTime}. */
    int marrow$getTitleTime();

    /** Reads private {@code Hud.titleFadeInTime}. */
    int marrow$getTitleFadeInTime();

    /** Reads private {@code Hud.titleStayTime}. */
    int marrow$getTitleStayTime();

    /** Reads private {@code Hud.titleFadeOutTime}. */
    int marrow$getTitleFadeOutTime();
}