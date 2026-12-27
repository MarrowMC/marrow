package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import net.minecraft.client.CommandHistory;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;

/**
 * Client-only per-mod-slot chat retention policy for {@code Ui.set_chat_history_limit}
 * ({@link DebugScreenCodec#SYNC_OP_SET_CHAT_HISTORY_LIMIT}).
 *
 * <p>Class initialization touches only {@code java.base} types so {@link #reset()} and
 * {@link #clearSlot(int)} are safe on compile-only 18-JAR classpaths and never load Minecraft
 * client classes on a dedicated server. {@link #historyLimit()} is a single {@code volatile int}
 * read (default {@code 100}).
 *
 * <p>State is retained across world changes and disconnects for local mods, and cleared on slot
 * clear ({@code 205}/{@code 603}), pack swap, client close, and adapter {@code uninstall()}.
 */
public final class Mc264ChatPolicy {
    private static final Object LOCK = new Object();
    static final int ACTION_CLEAR_ALL = 0;
    static final int ACTION_CLEAR_MESSAGES_ONLY = 1;
    static final int ACTION_CLEAR_SENT_ONLY = 2;
    static final int ACTION_KEEP_ALL = 3;

    private static final HashMap<Integer, Integer> LIMIT_BY_SLOT = new HashMap<>();
    private static final HashMap<Integer, Integer> KEEP_BY_SLOT = new HashMap<>();

    private static volatile int historyLimit = DebugScreenCodec.CHAT_HISTORY_LIMIT_DEFAULT;
    private static volatile int keepFlags;

    private Mc264ChatPolicy() {}

    /**
     * Hook target replacing the hardcoded {@code 100} ({@code MAX_CHAT_HISTORY}) in
     * {@code ChatComponent.addMessageToDisplayQueue}, {@code addMessageToQueue}, and
     * {@code addRecentChat}.
     */
    public static int historyLimit() {
        return historyLimit;
    }

    static int activeLimitSlotCount() {
        synchronized (LOCK) {
            return LIMIT_BY_SLOT.size();
        }
    }

    /**
     * Handles {@link DebugScreenCodec#SYNC_OP_SET_CHAT_HISTORY_LIMIT}
     * ({@code owner_slot:u32, lines:u32} = 8 B -> 1 B bool).
     */
    static int handleSetHistoryLimit(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DebugScreenCodec.CHAT_HISTORY_LIMIT_SYNC_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int lines = PlayerOpsCodec.le32(in, 4);
        int prev = historyLimit;
        boolean ok = setHistoryLimit(slot, lines);
        if (ok && historyLimit < prev && mc != null && mc.gui != null && mc.gui.hud != null) {
            ChatComponent chat = mc.gui.hud.getChat();
            if (chat != null) {
                trimRecent(chat.getRecentChat(), historyLimit);
            }
        }
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears {@code slot}'s requested chat history limit. {@code 0} clears the slot;
     * non-zero must lie in {@code [100, 16384]}. Invalid values return {@code false} without
     * modifying {@code slot}'s prior request. Highest value across active slots wins (default
     * {@code 100}).
     */
    static boolean setHistoryLimit(int slot, int lines) {
        if (slot < 0 || slot >= DebugScreenCodec.CHAT_POLICY_MAX_MOD_SLOTS) {
            return false;
        }
        if (!DebugScreenCodec.isValidChatHistoryLimit(lines)) {
            return false;
        }
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (lines == 0) {
                if (LIMIT_BY_SLOT.remove(key) != null) {
                    recomputeLimitLocked();
                }
            } else {
                LIMIT_BY_SLOT.put(key, Integer.valueOf(lines));
                recomputeLimitLocked();
            }
            return true;
        }
    }

    static void trimRecent(Deque<String> recent, int limit) {
        if (recent == null || limit < 0) {
            return;
        }
        while (recent.size() > limit) {
            recent.removeFirst();
        }
    }

    /** Returns the effective OR'd {@code Ui.set_chat_keep} bitmask (single {@code volatile int} read). */
    public static int keepFlags() {
        return keepFlags;
    }

    /**
     * Handles {@link DebugScreenCodec#SYNC_OP_SET_CHAT_KEEP}
     * ({@code owner_slot:u32, flags:u8, pad:u8[3]} = 8 B -> 1 B bool).
     */
    static int handleSetChatKeep(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DebugScreenCodec.CHAT_KEEP_SYNC_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        if (in[5] != 0 || in[6] != 0 || in[7] != 0) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int flags = in[4] & 0xFF;
        out[0] = (byte) (setChatKeep(slot, flags) ? 1 : 0);
        return 1;
    }

    /** Sets or clears {@code slot}'s {@code Ui.set_chat_keep} flags (OR across active slots). */
    static boolean setChatKeep(int slot, int flags) {
        if (slot < 0 || slot >= DebugScreenCodec.CHAT_POLICY_MAX_MOD_SLOTS) {
            return false;
        }
        if (!DebugScreenCodec.isValidChatKeepFlags(flags)) {
            return false;
        }
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (flags == 0) {
                if (KEEP_BY_SLOT.remove(key) != null) {
                    recomputeKeepLocked();
                }
            } else {
                KEEP_BY_SLOT.put(key, Integer.valueOf(flags));
                recomputeKeepLocked();
            }
            return true;
        }
    }

    static int disconnectClearAction(int flags, boolean clearSent) {
        boolean keepMsg = (flags & DebugScreenCodec.CHAT_KEEP_MESSAGES) != 0;
        boolean keepSent = (flags & DebugScreenCodec.CHAT_KEEP_SENT) != 0;
        if (!keepMsg) {
            return (clearSent && !keepSent) ? ACTION_CLEAR_ALL : ACTION_CLEAR_MESSAGES_ONLY;
        }
        return (clearSent && !keepSent) ? ACTION_CLEAR_SENT_ONLY : ACTION_KEEP_ALL;
    }

    static void clearSentDeque(Deque<String> recent, Collection<String> persistedCommands) {
        if (recent == null) {
            return;
        }
        recent.clear();
        if (persistedCommands != null) {
            recent.addAll(persistedCommands);
        }
    }

    /**
     * Redirect target for {@code ChatComponent.clearMessages(boolean)} inside
     * {@code Hud.onDisconnected()}. {@code F3+D} ({@code KeyboardHandler.handleDebugKeys}) is not
     * redirected and continues clearing messages as in vanilla.
     */
    public static void onDisconnectClearMessages(ChatComponent chat, boolean clearSent) {
        int flags = keepFlags;
        if (flags == 0) {
            chat.clearMessages(clearSent);
            return;
        }
        switch (disconnectClearAction(flags, clearSent)) {
            case ACTION_CLEAR_ALL -> chat.clearMessages(true);
            case ACTION_CLEAR_MESSAGES_ONLY -> chat.clearMessages(false);
            case ACTION_CLEAR_SENT_ONLY -> {
                Collection<String> persisted = null;
                if (chat instanceof ChatComponentAccess acc) {
                    CommandHistory ch = acc.marrow$getCommandHistory();
                    if (ch != null) {
                        persisted = ch.history();
                    }
                }
                clearSentDeque(chat.getRecentChat(), persisted);
            }
            default -> { /* ACTION_KEEP_ALL */ }
        }
    }

    /** Thread-safely removes {@code slot}'s chat policy requests (disable, quarantine, reload, unload). */
    static void clearSlot(int slot) {
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (LIMIT_BY_SLOT.remove(key) != null) {
                recomputeLimitLocked();
            }
            if (KEEP_BY_SLOT.remove(key) != null) {
                recomputeKeepLocked();
            }
        }
    }

    /** Thread-safely clears all chat policy requests (pack swap, client close, or uninstall). */
    static void reset() {
        synchronized (LOCK) {
            LIMIT_BY_SLOT.clear();
            KEEP_BY_SLOT.clear();
            historyLimit = DebugScreenCodec.CHAT_HISTORY_LIMIT_DEFAULT;
            keepFlags = 0;
        }
    }

    private static void recomputeKeepLocked() {
        int acc = 0;
        for (Integer v : KEEP_BY_SLOT.values()) {
            acc |= v.intValue();
        }
        keepFlags = acc;
    }

    private static void recomputeLimitLocked() {
        int max = DebugScreenCodec.CHAT_HISTORY_LIMIT_DEFAULT;
        for (Integer v : LIMIT_BY_SLOT.values()) {
            int n = v.intValue();
            if (n > max) {
                max = n;
            }
        }
        historyLimit = max;
    }
}
