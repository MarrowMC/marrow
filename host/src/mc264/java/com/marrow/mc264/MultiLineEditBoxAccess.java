package com.marrow.mc264;

import net.minecraft.client.gui.components.MultilineTextField;

/**
 * Zero-reflection field-accessor interface woven onto
 * {@code net.minecraft.client.gui.components.MultiLineEditBox} by {@code Mc264Hooks}.
 * Client-only; listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public interface MultiLineEditBoxAccess {
    /** Reads private {@code MultiLineEditBox.textField}. */
    MultilineTextField marrow$getTextField();
}
