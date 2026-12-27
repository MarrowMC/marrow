package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import java.util.Deque;
import java.util.HashMap;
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
    private static final HashMap<Integer, Integer> LIMIT_BY_SLOT = new HashMap<>();

    private static volatile int historyLimit = DebugScreenCodec.CHAT_HISTORY_LIMIT_DEFAULT;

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

    /** Thread-safely removes {@code slot}'s chat policy requests (disable, quarantine, reload, unload). */
    static void clearSlot(int slot) {
        synchronized (LOCK) {
            if (LIMIT_BY_SLOT.remove(Integer.valueOf(slot)) != null) {
                recomputeLimitLocked();
            }
        }
    }

    /** Thread-safely clears all chat policy requests (pack swap, client close, or uninstall). */
    static void reset() {
        synchronized (LOCK) {
            LIMIT_BY_SLOT.clear();
            historyLimit = DebugScreenCodec.CHAT_HISTORY_LIMIT_DEFAULT;
        }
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
