package com.marrow.mc264;

import net.minecraft.util.FormattedCharSequence;

/**
 * Zero-reflection accessor interface woven onto Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.gui.screens.inventory.tooltip.ClientTextTooltip} by
 * {@code Mc264Hooks} to read its private {@code text} field when wrapping long tooltip lines for
 * {@code Ui.tooltip_set_max_width}.
 *
 * <p>Client-only: listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public interface ClientTextTooltipAccess {
    /** Reads private {@code ClientTextTooltip.text}. */
    FormattedCharSequence marrow$getText();
}
