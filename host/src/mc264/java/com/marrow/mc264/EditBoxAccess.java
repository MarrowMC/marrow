package com.marrow.mc264;

/**
 * Zero-reflection field-accessor interface woven onto
 * {@code net.minecraft.client.gui.components.EditBox} by {@code Mc264Hooks}.
 * Client-only; listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public interface EditBoxAccess {
    /** Reads private {@code EditBox.maxLength}. */
    int marrow$getMaxLength();

    /** Reads private {@code EditBox.highlightPos}. */
    int marrow$getHighlightPos();

    /** Reads private {@code EditBox.isEditable}. */
    boolean marrow$isEditable();
}
