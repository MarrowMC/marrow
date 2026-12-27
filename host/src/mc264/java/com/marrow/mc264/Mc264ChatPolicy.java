package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import java.util.Collection;
import java.util.Deque;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.CommandHistory;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.multiplayer.chat.GuiMessageTag;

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
    private static final HashMap<Integer, Long> STYLE_BY_SLOT = new HashMap<>();
    private static final int MAX_TRACKED_ARRIVALS = 256;
    private static final long MAX_FADE_IN_NS = DebugScreenCodec.CHAT_LINE_FADE_IN_MAX_MS * 1_000_000L;
    /** Identity-keyed arrival monotonic timestamps ({@code GuiMessage -> nanoTime}); java.base only. */
    private static final IdentityHashMap<Object, Long> ARRIVAL_NS = new IdentityHashMap<>();

    private static volatile int historyLimit = DebugScreenCodec.CHAT_HISTORY_LIMIT_DEFAULT;
    private static volatile int keepFlags;
    private static volatile boolean lineStyleActive;
    private static volatile int fadeInMs;
    private static volatile long fadeInNs;
    private static volatile int lineFlags;
    private static volatile boolean hideIndicator;

    /** One slot's {@code Ui.chat_line_decorate} plain literal prefix/suffix. */
    record Decoration(String before, String after) {}
    /** Identity-keyed live {@code GuiMessage -> seq} map (bounded to {@link #historyLimit}). */
    private static final IdentityHashMap<Object, Long> SEQ_BY_MSG = new IdentityHashMap<>();
    /** Reverse live {@code seq -> GuiMessage} map for rejecting unknown/evicted sequence numbers. */
    private static final HashMap<Long, Object> MSG_BY_SEQ = new HashMap<>();
    /** Oldest-first FIFO of tracked {@code GuiMessage} instances for eviction pruning. */
    private static final ArrayDeque<Object> MSG_ORDER = new ArrayDeque<>();
    /** {@code seq -> (ascending slot -> Decoration)}. */
    private static final HashMap<Long, TreeMap<Integer, Decoration>> DECOR_BY_SEQ = new HashMap<>();
    private static final HashMap<Integer, Integer> DECOR_COUNT_BY_SLOT = new HashMap<>();
    private static int decorTotal;
    /** {@code seq -> set of hiding slots}. */
    private static final HashMap<Long, HashSet<Integer>> HIDE_BY_SEQ = new HashMap<>();
    private static final HashMap<Integer, Integer> HIDE_COUNT_BY_SLOT = new HashMap<>();
    private static int hideTotal;
    private static volatile boolean lineEditsActive;
    private static volatile boolean displayDirty;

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

    /** Returns {@code true} when any {@code Ui.set_chat_line_style} fade-in or flag is active. */
    public static boolean isLineStyleActive() {
        return lineStyleActive;
    }

    /** Returns the effective max {@code fade_in_ms} across active slots ({@code 0..=2000}). */
    public static int fadeInMs() {
        return fadeInMs;
    }

    /** Returns the effective OR'd {@code Ui.set_chat_line_style} flags across active slots. */
    public static int lineFlags() {
        return lineFlags;
    }

    /**
     * Handles {@link DebugScreenCodec#SYNC_OP_SET_CHAT_LINE_STYLE}
     * ({@code owner_slot:u32, fade_in_ms:u32, flags:u32} = 12 B -> 1 B bool).
     */
    static int handleSetChatLineStyle(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DebugScreenCodec.CHAT_LINE_STYLE_SYNC_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int ms = PlayerOpsCodec.le32(in, 4);
        int flags = PlayerOpsCodec.le32(in, 8);
        out[0] = (byte) (setChatLineStyle(slot, ms, flags) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears {@code slot}'s {@code Ui.set_chat_line_style} entry. {@code (0, 0)} clears the
     * slot; invalid values return {@code false} without wiping the slot's prior entry. Across
     * active slots, {@code fade_in_ms} takes the maximum and {@code flags} takes the bitwise OR.
     */
    static boolean setChatLineStyle(int slot, int ms, int flags) {
        if (slot < 0 || slot >= DebugScreenCodec.CHAT_POLICY_MAX_MOD_SLOTS
            || !DebugScreenCodec.isValidChatLineStyle(ms, flags)) {
            return false;
        }
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (ms == 0 && flags == 0) {
                if (STYLE_BY_SLOT.remove(key) != null) {
                    recomputeStyleLocked();
                }
            } else {
                long packed = (Integer.toUnsignedLong(ms) << 32) | Integer.toUnsignedLong(flags);
                STYLE_BY_SLOT.put(key, Long.valueOf(packed));
                recomputeStyleLocked();
            }
            return true;
        }
    }

    /**
     * Records the monotonic arrival time of a newly added {@code GuiMessage} (called from
     * {@code ChatComponent.logChatMessage}, never from {@code refreshTrimmedMessages}/{@code rescaleChat}).
     */
    static void onChatMessageAdded(Object message) {
        if (!lineStyleActive || fadeInMs == 0 || message == null) {
            return;
        }
        recordArrivalAt(message, System.nanoTime());
    }

    static void recordArrivalAt(Object message, long nowNs) {
        if (message == null) {
            return;
        }
        synchronized (LOCK) {
            if (fadeInMs == 0) {
                return;
            }
            if (!ARRIVAL_NS.isEmpty()) {
                Iterator<Map.Entry<Object, Long>> it = ARRIVAL_NS.entrySet().iterator();
                while (it.hasNext()) {
                    if (nowNs - it.next().getValue().longValue() >= MAX_FADE_IN_NS) {
                        it.remove();
                    }
                }
                if (ARRIVAL_NS.size() >= MAX_TRACKED_ARRIVALS) {
                    ARRIVAL_NS.clear();
                }
            }
            ARRIVAL_NS.put(message, Long.valueOf(nowNs));
        }
    }

    /** Clears tracked message arrival timestamps on {@code ChatComponent.clearMessages}. */
    static void onChatMessagesCleared() {
        synchronized (LOCK) {
            ARRIVAL_NS.clear();
            SEQ_BY_MSG.clear();
            MSG_BY_SEQ.clear();
            MSG_ORDER.clear();
            clearLineEditsLocked(false);
        }
    }

    static float computeFadeAlpha(float alpha, Object parentMessage, long nowNs) {
        long durNs = fadeInNs;
        if (durNs <= 0L || alpha <= 0.0f || parentMessage == null) {
            return alpha;
        }
        final Long added;
        synchronized (LOCK) {
            added = ARRIVAL_NS.get(parentMessage);
            if (added == null) {
                return alpha;
            }
            long elapsed = nowNs - added.longValue();
            if (elapsed >= durNs) {
                ARRIVAL_NS.remove(parentMessage);
                return alpha;
            }
            if (elapsed <= 0L) {
                return 0.0f;
            }
            return alpha * (float) ((double) elapsed / (double) durNs);
        }
    }

    /**
     * Hook target in {@code ChatComponent.forEachLine} multiplying vanilla's line alpha by the
     * active fade-in factor for newly added messages. Single {@code volatile boolean} fast path.
     */
    public static float filterLineAlpha(float alpha, GuiMessage.Line line) {
        if (!lineStyleActive) {
            return alpha;
        }
        if (fadeInNs <= 0L || alpha <= 0.0f || line == null) {
            return alpha;
        }
        return computeFadeAlpha(alpha, line.parent(), System.nanoTime());
    }

    /**
     * Redirect target for {@code GuiMessage$Line.tag()} inside {@code ChatComponent$1.accept}.
     * Returns {@code null} when {@link DebugScreenCodec#CHAT_LINE_HIDE_INDICATOR} is active so both
     * the colored bar and its icon are skipped while text, hover, and clicks stay intact.
     */
    public static GuiMessageTag filterLineTag(GuiMessage.Line line) {
        if (lineStyleActive && hideIndicator) {
            return null;
        }
        return line.tag();
    }

    private static void recomputeStyleLocked() {
        int maxMs = 0;
        int accFlags = 0;
        for (Long v : STYLE_BY_SLOT.values()) {
            long p = v.longValue();
            int ms = (int) (p >>> 32);
            int fl = (int) p;
            if (ms > maxMs) {
                maxMs = ms;
            }
            accFlags |= fl;
        }
        fadeInMs = maxMs;
        fadeInNs = maxMs * 1_000_000L;
        lineFlags = accFlags;
        hideIndicator = (accFlags & DebugScreenCodec.CHAT_LINE_HIDE_INDICATOR) != 0;
        lineStyleActive = maxMs > 0 || accFlags != 0;
        if (maxMs == 0) {
            ARRIVAL_NS.clear();
        }
    }

    /** Returns {@code true} when any {@code Ui.chat_line_decorate} or {@code Ui.chat_line_hide} entry is active. */
    public static boolean isLineEditsActive() {
        return lineEditsActive;
    }

    /** Returns {@code true} when a coalesced {@code refreshTrimmedMessages()} rebuild is pending. */
    static boolean isDisplayDirty() {
        return displayDirty;
    }

    /**
     * Records the identity mapping between a newly displayed {@code GuiMessage} and its monotonic
     * {@code ClientMessage.seq}, pruning messages evicted past {@link #historyLimit}.
     */
    static void onChatMessageRecorded(long seq, Object message) {
        if (seq == 0L || message == null) {
            return;
        }
        Long seqKey = Long.valueOf(seq);
        synchronized (LOCK) {
            if (SEQ_BY_MSG.put(message, seqKey) == null) {
                MSG_ORDER.addLast(message);
            }
            MSG_BY_SEQ.put(seqKey, message);
            pruneTrackedMessagesLocked(Math.max(historyLimit, DebugScreenCodec.CHAT_HISTORY_LIMIT_DEFAULT));
        }
    }

    private static void pruneTrackedMessagesLocked(int maxKeep) {
        while (MSG_ORDER.size() > maxKeep) {
            Object old = MSG_ORDER.removeFirst();
            Long oldSeq = SEQ_BY_MSG.remove(old);
            if (oldSeq != null) {
                MSG_BY_SEQ.remove(oldSeq);
                removeSeqEditsLocked(oldSeq);
            }
        }
    }

    private static void removeSeqEditsLocked(Long seqKey) {
        TreeMap<Integer, Decoration> dm = DECOR_BY_SEQ.remove(seqKey);
        if (dm != null) {
            for (Integer slot : dm.keySet()) {
                decSlotCount(DECOR_COUNT_BY_SLOT, slot);
                decorTotal--;
            }
        }
        HashSet<Integer> hs = HIDE_BY_SEQ.remove(seqKey);
        if (hs != null) {
            for (Integer slot : hs) {
                decSlotCount(HIDE_COUNT_BY_SLOT, slot);
                hideTotal--;
            }
        }
        lineEditsActive = decorTotal > 0 || hideTotal > 0;
    }

    private static void decSlotCount(HashMap<Integer, Integer> map, Integer slot) {
        Integer cur = map.get(slot);
        if (cur == null || cur.intValue() <= 1) {
            map.remove(slot);
        } else {
            map.put(slot, Integer.valueOf(cur.intValue() - 1));
        }
    }

    /**
     * Handles {@link DebugScreenCodec#SYNC_OP_CHAT_LINE_DECORATE}
     * ({@code slot:u32, seq:u64, before_len:u16, after_len:u16, before, after} -> 1 B bool).
     */
    static int handleChatLineDecorate(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < DebugScreenCodec.CHAT_LINE_DECOR_SYNC_HDR_BYTES
            || inLen > DebugScreenCodec.CHAT_LINE_DECOR_SYNC_MAX_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        long seq = PlayerOpsCodec.le64(in, 4);
        int blen = (in[12] & 0xFF) | ((in[13] & 0xFF) << 8);
        int alen = (in[14] & 0xFF) | ((in[15] & 0xFF) << 8);
        if (DebugScreenCodec.CHAT_LINE_DECOR_SYNC_HDR_BYTES + blen + alen != inLen) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        String before = DebugScreenCodec.decodeChatLineDecorAffix(in, 16, blen);
        String after = DebugScreenCodec.decodeChatLineDecorAffix(in, 16 + blen, alen);
        if (before == null || after == null) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (setChatLineDecoration(slot, seq, before, after) ? 1 : 0);
        return 1;
    }

    /**
     * Handles {@link DebugScreenCodec#SYNC_OP_CHAT_LINE_HIDE}
     * ({@code slot:u32, seq:u64, hidden:u8} = 13 B -> 1 B bool).
     */
    static int handleChatLineHide(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DebugScreenCodec.CHAT_LINE_HIDE_SYNC_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int hbyte = in[12] & 0xFF;
        if (hbyte > 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        long seq = PlayerOpsCodec.le64(in, 4);
        out[0] = (byte) (setChatLineHidden(slot, seq, hbyte == 1) ? 1 : 0);
        return 1;
    }

    static boolean setChatLineDecoration(int slot, long seq, String before, String after) {
        if (slot < 0 || slot >= DebugScreenCodec.CHAT_POLICY_MAX_MOD_SLOTS
            || seq == 0L || before == null || after == null) {
            return false;
        }
        boolean clear = before.isEmpty() && after.isEmpty();
        Integer slotKey = Integer.valueOf(slot);
        Long seqKey = Long.valueOf(seq);
        synchronized (LOCK) {
            TreeMap<Integer, Decoration> dm = DECOR_BY_SEQ.get(seqKey);
            if (clear) {
                if (dm != null && dm.remove(slotKey) != null) {
                    if (dm.isEmpty()) {
                        DECOR_BY_SEQ.remove(seqKey);
                    }
                    decSlotCount(DECOR_COUNT_BY_SLOT, slotKey);
                    decorTotal--;
                    lineEditsActive = decorTotal > 0 || hideTotal > 0;
                    displayDirty = true;
                }
                return true;
            }
            if (!MSG_BY_SEQ.containsKey(seqKey)) {
                return false;
            }
            Decoration next = new Decoration(before, after);
            if (dm != null && dm.containsKey(slotKey)) {
                Decoration prev = dm.put(slotKey, next);
                if (!next.equals(prev)) {
                    displayDirty = true;
                }
                return true;
            }
            int slotCnt = DECOR_COUNT_BY_SLOT.getOrDefault(slotKey, Integer.valueOf(0)).intValue();
            if (slotCnt >= DebugScreenCodec.CHAT_LINE_EDIT_MAX_PER_SLOT
                || decorTotal >= DebugScreenCodec.CHAT_LINE_EDIT_MAX_GLOBAL) {
                return false;
            }
            if (dm == null) {
                dm = new TreeMap<>();
                DECOR_BY_SEQ.put(seqKey, dm);
            }
            dm.put(slotKey, next);
            DECOR_COUNT_BY_SLOT.put(slotKey, Integer.valueOf(slotCnt + 1));
            decorTotal++;
            lineEditsActive = true;
            displayDirty = true;
            return true;
        }
    }

    static boolean setChatLineHidden(int slot, long seq, boolean hidden) {
        if (slot < 0 || slot >= DebugScreenCodec.CHAT_POLICY_MAX_MOD_SLOTS || seq == 0L) {
            return false;
        }
        Integer slotKey = Integer.valueOf(slot);
        Long seqKey = Long.valueOf(seq);
        synchronized (LOCK) {
            HashSet<Integer> hs = HIDE_BY_SEQ.get(seqKey);
            if (!hidden) {
                if (hs != null && hs.remove(slotKey)) {
                    if (hs.isEmpty()) {
                        HIDE_BY_SEQ.remove(seqKey);
                        displayDirty = true;
                    }
                    decSlotCount(HIDE_COUNT_BY_SLOT, slotKey);
                    hideTotal--;
                    lineEditsActive = decorTotal > 0 || hideTotal > 0;
                }
                return true;
            }
            if (!MSG_BY_SEQ.containsKey(seqKey)) {
                return false;
            }
            if (hs != null && hs.contains(slotKey)) {
                return true;
            }
            int slotCnt = HIDE_COUNT_BY_SLOT.getOrDefault(slotKey, Integer.valueOf(0)).intValue();
            if (slotCnt >= DebugScreenCodec.CHAT_LINE_EDIT_MAX_PER_SLOT
                || hideTotal >= DebugScreenCodec.CHAT_LINE_EDIT_MAX_GLOBAL) {
                return false;
            }
            boolean wasVisible = hs == null || hs.isEmpty();
            if (hs == null) {
                hs = new HashSet<>();
                HIDE_BY_SEQ.put(seqKey, hs);
            }
            hs.add(slotKey);
            HIDE_COUNT_BY_SLOT.put(slotKey, Integer.valueOf(slotCnt + 1));
            hideTotal++;
            lineEditsActive = true;
            if (wasVisible) {
                displayDirty = true;
            }
            return true;
        }
    }

    /** Pure helper returning {@code true} when {@code message} is currently hidden by any slot. */
    static boolean isMessageHidden(Object message) {
        if (!lineEditsActive || message == null) {
            return false;
        }
        synchronized (LOCK) {
            Long seqKey = SEQ_BY_MSG.get(message);
            if (seqKey == null) {
                return false;
            }
            HashSet<Integer> hs = HIDE_BY_SEQ.get(seqKey);
            return hs != null && !hs.isEmpty();
        }
    }

    /** Pure helper returning combined {@code (before, after)} in ascending slot order, or {@code null}. */
    static Decoration combinedDecoration(Object message) {
        if (!lineEditsActive || message == null) {
            return null;
        }
        synchronized (LOCK) {
            Long seqKey = SEQ_BY_MSG.get(message);
            if (seqKey == null) {
                return null;
            }
            TreeMap<Integer, Decoration> dm = DECOR_BY_SEQ.get(seqKey);
            if (dm == null || dm.isEmpty()) {
                return null;
            }
            if (dm.size() == 1) {
                return dm.firstEntry().getValue();
            }
            StringBuilder sbBefore = new StringBuilder();
            StringBuilder sbAfter = new StringBuilder();
            for (Decoration d : dm.values()) {
                sbBefore.append(d.before);
                sbAfter.append(d.after);
            }
            return new Decoration(sbBefore.toString(), sbAfter.toString());
        }
    }

    /**
     * Redirect target for {@code GuiMessage.splitLines(Font, int)} inside
     * {@code ChatComponent.addMessageToDisplayQueue}. Single {@code volatile boolean} zero-alloc
     * fast path when no line edits are active. Leaves the original {@code GuiMessage} (hover,
     * clicks, signature, {@code allMessages}, and {@code #1678} fade-in identity) untouched.
     */
    public static List<FormattedCharSequence> splitDisplayLines(GuiMessage message, Font font, int maxWidth) {
        if (!lineEditsActive || message == null) {
            return message.splitLines(font, maxWidth);
        }
        if (isMessageHidden(message)) {
            return List.of();
        }
        Decoration dec = combinedDecoration(message);
        if (dec == null) {
            return message.splitLines(font, maxWidth);
        }
        MutableComponent wrapped = Component.empty();
        if (!dec.before.isEmpty()) {
            wrapped.append(Component.literal(dec.before));
        }
        wrapped.append(message.content());
        if (!dec.after.isEmpty()) {
            wrapped.append(Component.literal(dec.after));
        }
        GuiMessage displayOnly = new GuiMessage(
            message.addedTime(), wrapped, null, message.source(), message.tag());
        return displayOnly.splitLines(font, maxWidth);
    }

    /**
     * Head hook on {@code ChatComponent.extractRenderState}: coalesces pending display rebuilds to
     * at most once per frame via zero-reflection {@link ChatComponentAccess#marrow$refreshTrimmedMessages()}.
     * Temporarily zeroes {@code chatScrollbarPos} so focused scrolled-up chat does not drift on rebuild.
     */
    public static void flushDisplayIfDirty(ChatComponent chat) {
        if (!displayDirty || chat == null) {
            return;
        }
        displayDirty = false;
        if (chat instanceof ChatComponentAccess acc) {
            int prevScroll = acc.marrow$getChatScrollbarPos();
            if (prevScroll > 0) {
                acc.marrow$setChatScrollbarPos(0);
            }
            try {
                acc.marrow$refreshTrimmedMessages();
            } finally {
                if (prevScroll > 0) {
                    chat.scrollChat(prevScroll);
                }
            }
        }
    }

    private static void clearLineEditsSlotLocked(Integer slotKey) {
        boolean changed = false;
        if (DECOR_COUNT_BY_SLOT.remove(slotKey) != null) {
            Iterator<Map.Entry<Long, TreeMap<Integer, Decoration>>> it = DECOR_BY_SEQ.entrySet().iterator();
            while (it.hasNext()) {
                TreeMap<Integer, Decoration> dm = it.next().getValue();
                if (dm.remove(slotKey) != null) {
                    decorTotal--;
                    changed = true;
                    if (dm.isEmpty()) {
                        it.remove();
                    }
                }
            }
        }
        if (HIDE_COUNT_BY_SLOT.remove(slotKey) != null) {
            Iterator<Map.Entry<Long, HashSet<Integer>>> it = HIDE_BY_SEQ.entrySet().iterator();
            while (it.hasNext()) {
                HashSet<Integer> hs = it.next().getValue();
                if (hs.remove(slotKey)) {
                    hideTotal--;
                    if (hs.isEmpty()) {
                        it.remove();
                        changed = true;
                    }
                }
            }
        }
        lineEditsActive = decorTotal > 0 || hideTotal > 0;
        if (changed) {
            displayDirty = true;
        }
    }

    private static void clearLineEditsLocked(boolean markDirtyIfHadEdits) {
        boolean had = decorTotal > 0 || hideTotal > 0;
        DECOR_BY_SEQ.clear();
        DECOR_COUNT_BY_SLOT.clear();
        decorTotal = 0;
        HIDE_BY_SEQ.clear();
        HIDE_COUNT_BY_SLOT.clear();
        hideTotal = 0;
        lineEditsActive = false;
        displayDirty = markDirtyIfHadEdits && had;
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
            if (STYLE_BY_SLOT.remove(key) != null) {
                recomputeStyleLocked();
            }
            clearLineEditsSlotLocked(key);
        }
    }

    /** Thread-safely clears all chat policy requests (pack swap, client close, or uninstall). */
    static void reset() {
        synchronized (LOCK) {
            LIMIT_BY_SLOT.clear();
            KEEP_BY_SLOT.clear();
            STYLE_BY_SLOT.clear();
            ARRIVAL_NS.clear();
            historyLimit = DebugScreenCodec.CHAT_HISTORY_LIMIT_DEFAULT;
            keepFlags = 0;
            fadeInMs = 0;
            fadeInNs = 0L;
            lineFlags = 0;
            hideIndicator = false;
            lineStyleActive = false;
            SEQ_BY_MSG.clear();
            MSG_BY_SEQ.clear();
            MSG_ORDER.clear();
            clearLineEditsLocked(true);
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
