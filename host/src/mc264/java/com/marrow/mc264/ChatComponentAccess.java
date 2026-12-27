package com.marrow.mc264;

import net.minecraft.client.CommandHistory;

/**
 * Zero-reflection read-only field-accessor interface woven onto
 * {@code net.minecraft.client.gui.components.ChatComponent} by {@code Mc264Hooks}. Client-only.
 */
public interface ChatComponentAccess {
    /** Reads private {@code ChatComponent.commandHistory}. */
    CommandHistory marrow$getCommandHistory();

    /** Reads private {@code ChatComponent.chatScrollbarPos} (lines scrolled up; {@code 0} at bottom). */
    int marrow$getChatScrollbarPos();

    /** Writes private {@code ChatComponent.chatScrollbarPos} around coalesced display rebuilds. */
    void marrow$setChatScrollbarPos(int pos);

    /** Invokes private {@code ChatComponent.refreshTrimmedMessages()} with zero reflection. */
    void marrow$refreshTrimmedMessages();
}
