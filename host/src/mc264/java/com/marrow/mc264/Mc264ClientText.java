package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.ChatAbilities;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.StringDecomposer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.Scoreboard;

/**
 * Client-only {@link HostQueryCodec.Handler} for {@link HostQueryCodec#OP_CLIENT_TEXT} (op 44),
 * returning styled client text as packed little-endian {@code TextRunSpan} records and signed-in
 * account name/UUID (never tokens or session credentials), and
 * {@link HostQueryCodec#OP_HIDE_CLIENT_MESSAGE} (op 45) for selective chat-box hiding, and
 * {@link HostQueryCodec#OP_SCOREBOARD} (op 46) for the scores of one display slot, and
 * {@link HostQueryCodec#OP_CLIENT_OPTION} (op 47) for allowlisted vanilla options (see {@link Mc264ClientOptions}),
 * {@link HostQueryCodec#OP_PLAYER_SKIN} (op 48) for player skin pixels (see {@link Mc264PlayerSkins}),
 * {@link HostQueryCodec#OP_HIDE_SIDEBAR_CHARS} (op 49) for per-frame, per-slot sidebar character filtering,
 * {@link HostQueryCodec#OP_DELTA_TRACKER} (op 50) for the active GUI/HUD frame {@code DeltaTracker} snapshot,
 * {@link HostQueryCodec#OP_TITLE_STATE} (op 54) for the active vanilla {@code Hud} title timing,
 * {@link HostQueryCodec#OP_CLIENT_MESSAGE_KEY} (op 55) for a retained message's root translation key, and
 * {@link HostQueryCodec#OP_SET_TAB_PING_TEXT} (op 56) for per-slot player-list ping text overrides.
 */
final class Mc264ClientText implements HostQueryCodec.Handler {
    /** Source IDs matching {@code packages/sdk/client_text.blood}. */
    static final int SOURCE_MESSAGE = 0;
    static final int SOURCE_SIDEBAR = 1;
    static final int SOURCE_TAB_ENTRY = 2;
    static final int SOURCE_TAB_TEXT = 3;
    static final int SOURCE_SCREEN_TITLE = 4;
    static final int SOURCE_MENU_SLOT = 5;
    static final int SOURCE_INVENTORY_SLOT = 6;
    static final int SOURCE_ENTITY = 7;
    static final int SOURCE_ACCOUNT = 8;
    static final int SOURCE_COUNT = 9;
    /** Vanilla display slots; a constant so request checks do not initialize {@code DisplaySlot}. */
    static final int SCOREBOARD_SLOT_COUNT = 19;
    private final byte[][] frameScoreCache = new byte[SCOREBOARD_SLOT_COUNT][];
    private boolean hasFrameScoreCache;

    static final int REQ_BYTES = HostQueryCodec.CLIENT_TEXT_REQ_BYTES;
    static final int MAX_BYTES = HostQueryCodec.CLIENT_TEXT_MAX_BYTES;
    static final int TEXT_RUN_HDR_BYTES = 12;
    static final int MAX_FONT_BYTES = 0xFFFF;
    /** Hard cap on visited code points per call so oversized components cannot stall the render thread. */
    static final int MAX_VISITED_CODEPOINTS = 262_144;
    /** Matches {@code CLIENT_MESSAGE_RING_CAP} in {@code packages/sdk/services_v2.blood}. */
    static final int MESSAGE_CAP = 256;
    /** Matches {@code ChatComponent.MAX_CHAT_HISTORY} in Minecraft 26.4.1. */
    static final int CHAT_CAP = 100;
    /** Matches {@code SIDEBAR_HIDDEN_RANGES_MAX} in {@code packages/sdk/client_text.blood}. */
    static final int SIDEBAR_HIDDEN_RANGES_MAX = 64;
    /** Matches {@code TAB_PING_TEXT_MAX_BYTES} in {@code packages/sdk/client_text.blood}. */
    static final int TAB_PING_TEXT_MAX_BYTES = HostQueryCodec.TAB_PING_TEXT_MAX_BYTES;
    /** Matches {@code TAB_PING_TEXT_MAX_ENTRIES} in {@code packages/sdk/client_text.blood}. */
    static final int TAB_PING_TEXT_MAX_ENTRIES = HostQueryCodec.TAB_PING_TEXT_MAX_ENTRIES;

    /** Immutable player-list ping text override with a lazily cached literal {@link FormattedCharSequence}. */
    static final class TabPingEntry {
        private final int ownerSlot;
        private final long uuidHi;
        private final long uuidLo;
        private final String text;
        private final int rgba;
        private final int flags;
        private volatile FormattedCharSequence cachedSeq;

        TabPingEntry(int ownerSlot, long uuidHi, long uuidLo, String text, int rgba, int flags) {
            this.ownerSlot = ownerSlot;
            this.uuidHi = uuidHi;
            this.uuidLo = uuidLo;
            this.text = text;
            this.rgba = rgba;
            this.flags = flags;
        }

        int ownerSlot() { return ownerSlot; }
        long uuidHi() { return uuidHi; }
        long uuidLo() { return uuidLo; }
        String text() { return text; }
        int rgba() { return rgba; }
        int flags() { return flags; }

        FormattedCharSequence literalSequence() {
            FormattedCharSequence seq = cachedSeq;
            if (seq == null) {
                seq = FormattedCharSequence.forward(text, Style.EMPTY);
                cachedSeq = seq;
            }
            return seq;
        }
    }

    private static final TabPingEntry[] EMPTY_TAB_PING = new TabPingEntry[0];
    private static final int[] EMPTY_INTS = new int[0];
    private static final byte[] EMPTY_BYTES = new byte[0];
    private static final byte[] NEW_LINE_BYTES = new byte[] { '\n' };
    static final EncodedRuns EMPTY_ENCODED = new EncodedRuns(0, EMPTY_BYTES);

    /**
     * Encoded run payload capped to complete, valid-UTF-8 records within {@link #MAX_BYTES}, plus
     * the full untruncated encoded byte length (up to {@link #MAX_VISITED_CODEPOINTS}).
     */
    record EncodedRuns(int totalBytes, byte[] bytes) {}

    private record Message(long seq, Component text, byte[] keyUtf8, GuiMessage chat, long order) {}

    private final Mc264Adapter adapter;
    private final Mc264PlayerTab playerTab;
    private final ArrayDeque<Message> messages = new ArrayDeque<>();
    private final ArrayDeque<Message> hidden = new ArrayDeque<>();
    private long chatCount;
    private long clearedThroughOrder;
    private Predicate<GuiMessage> baseFilter;
    private List<Component> sidebar = List.of();
    private final Mc264PlayerSkins skins;
    private final Mc264UnihexFont unihex = new Mc264UnihexFont();
    /** Per-slot inclusive scalar-value ranges as {@code (ownerSlot, first, last)} triples. */
    private int[] sidebarHidden = new int[SIDEBAR_HIDDEN_RANGES_MAX * 3];
    private int[] sidebarHiddenNext = new int[SIDEBAR_HIDDEN_RANGES_MAX * 3];
    private int sidebarHiddenCount;
    private int sidebarHiddenNextCount;
    /** Immutable {@code (first, last)} snapshot for the active frame (empty when inactive). */
    private volatile int[] activeSidebarSnapshot = EMPTY_INTS;
    /** Per-slot player-list ping text overrides (guarded by {@code this}, capped at {@link #TAB_PING_TEXT_MAX_ENTRIES}). */
    private final ArrayList<TabPingEntry> tabPingEntries = new ArrayList<>();
    /** Immutable per-UUID winning (highest {@code ownerSlot}) snapshot for lock-free, zero-alloc render reads. */
    private volatile TabPingEntry[] tabPingSnapshot = EMPTY_TAB_PING;

    Mc264ClientText(Mc264Adapter adapter, Mc264PlayerTab playerTab) {
        this.adapter = adapter;
        this.playerTab = playerTab;
        this.skins = new Mc264PlayerSkins(adapter);
    }

    /** Retains the unflattened {@link Component} of the displayed message published as {@code seq}. */
    synchronized void retainMessage(long seq, Component text, GuiMessage chat) {
        if (seq == 0L || text == null) {
            return;
        }
        if (messages.size() >= MESSAGE_CAP) {
            messages.removeFirst();
        }
        long order = 0L;
        if (chat != null) {
            chatCount++;
            order = chatCount;
            if (!hidden.isEmpty()) {
                hidden.removeIf(h -> !isInChatBox(h));
            }
        }
        messages.addLast(new Message(seq, text, extractRootTranslationKey(text), chat, order));
    }

    /** Maximum empty-literal wrapper levels descended when extracting a root translation key. */
    static final int ROOT_KEY_MAX_UNWRAP_DEPTH = 4;
    /** Maximum siblings scanned per empty-literal wrapper level (keeps lookup O(1)). */
    static final int ROOT_KEY_MAX_SIBLINGS = 8;
    /** Maximum total component nodes visited while unwrapping empty-literal wrappers. */
    static final int ROOT_KEY_MAX_VISITS = 16;

    /**
     * Extracts the root {@link TranslatableContents#getKey()} as UTF-8 bytes clamped on a UTF-8
     * code-point boundary to {@link HostQueryCodec#CLIENT_MESSAGE_KEY_MAX_BYTES}, or
     * {@link #EMPTY_BYTES} when {@code text} is null or its root is not translatable.
     *
     * <p>When a node's contents are an empty {@link PlainTextContents} (for example
     * {@code CommandSourceStack.sendFailure}'s
     * {@code Component.empty().append(message).withStyle(RED)}), descends into the first
     * non-empty sibling up to {@link #ROOT_KEY_MAX_UNWRAP_DEPTH} levels (bounded to
     * {@link #ROOT_KEY_MAX_SIBLINGS} siblings per level and {@link #ROOT_KEY_MAX_VISITS} total
     * visits). Stops immediately and returns {@link #EMPTY_BYTES} on any non-empty
     * non-translatable content or when a bound is reached.
     */
    static byte[] extractRootTranslationKey(Component text) {
        if (text == null) {
            return EMPTY_BYTES;
        }
        TranslatableContents tc;
        var rootContents = text.getContents();
        if (rootContents instanceof TranslatableContents rtc) {
            tc = rtc;
        } else if (rootContents instanceof PlainTextContents pt && pt.text().isEmpty()) {
            Object found = findFirstNonEmptyTranslatable(text, 0, new int[1]);
            if (!(found instanceof TranslatableContents ftc)) {
                return EMPTY_BYTES;
            }
            tc = ftc;
        } else {
            return EMPTY_BYTES;
        }
        String key = tc.getKey();
        if (key == null || key.isEmpty()) {
            return EMPTY_BYTES;
        }
        byte[] raw = key.getBytes(StandardCharsets.UTF_8);
        if (raw.length <= HostQueryCodec.CLIENT_MESSAGE_KEY_MAX_BYTES) {
            return raw;
        }
        int cut = utf8FloorBoundary(raw, HostQueryCodec.CLIENT_MESSAGE_KEY_MAX_BYTES);
        return cut == 0 ? EMPTY_BYTES : Arrays.copyOf(raw, cut);
    }

    /**
     * Returns a {@link TranslatableContents} if the first non-empty node is translatable,
     * {@code null} if the subtree is completely empty, or {@link Boolean#FALSE} to stop (non-empty
     * non-translatable content or a depth/sibling/visit bound was hit).
     */
    private static Object findFirstNonEmptyTranslatable(Component node, int depth, int[] visits) {
        if (node == null) {
            return null;
        }
        if (++visits[0] > ROOT_KEY_MAX_VISITS) {
            return Boolean.FALSE;
        }
        var contents = node.getContents();
        if (contents instanceof TranslatableContents tc) {
            return tc;
        }
        if (!(contents instanceof PlainTextContents pt) || !pt.text().isEmpty()) {
            return Boolean.FALSE;
        }
        List<Component> sibs = node.getSiblings();
        if (sibs == null || sibs.isEmpty()) {
            return null;
        }
        if (depth >= ROOT_KEY_MAX_UNWRAP_DEPTH) {
            return Boolean.FALSE;
        }
        int lim = Math.min(sibs.size(), ROOT_KEY_MAX_SIBLINGS);
        for (int i = 0; i < lim; i++) {
            Object res = findFirstNonEmptyTranslatable(sibs.get(i), depth + 1, visits);
            if (res != null) {
                return res;
            }
        }
        return sibs.size() > lim ? Boolean.FALSE : null;
    }

    /** Retains the unflattened title and entry components matching the published sidebar snapshot. */
    synchronized void retainSidebar(List<Component> lines) {
        sidebar = lines != null ? lines : List.of();
    }

    /** Drops all retained messages, sidebar components, and cached skin pixels (for example on disconnect or uninstall). */
    synchronized void clearMessages() {
        messages.clear();
        sidebar = List.of();
        skins.clear();
        clearScoreCache();
    }

    /** Drops cached skin pixels and lazy {@code unihex} font tables after a resource reload. */
    void onResourcesReloaded() {
        skins.clear();
        unihex.invalidate();
    }

    /** Releases cached skin state and any live GPU readback targets when on the render thread. */
    void closeSkins(boolean onRenderThread) {
        skins.close(onRenderThread);
    }

    /** Returns {@code true} when {@code first..=last} is an ordered range of Unicode scalar values (no surrogates). */
    static boolean isValidSidebarCharRange(int first, int last) {
        if (first < 0 || first > last || last > Character.MAX_CODE_POINT) {
            return false;
        }
        return first > Character.MAX_SURROGATE || last < Character.MIN_SURROGATE;
    }

    /**
     * Strictly validates and decodes {@code buf[off..off+len)} as UTF-8 for {@code Ui.set_tab_ping_text}.
     * Rejects {@code len > 32}, malformed/overlong/surrogate UTF-8, NUL, C0 controls ({@code 0x00..0x1F}),
     * DEL ({@code 0x7F}), and C1 controls ({@code U+0080..U+009F}). Returns {@code null} when invalid.
     */
    static String decodeValidTabPingText(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || len > TAB_PING_TEXT_MAX_BYTES || off > buf.length - len) {
            return null;
        }
        if (len == 0) {
            return "";
        }
        int end = off + len;
        int i = off;
        while (i < end) {
            int b0 = buf[i] & 0xFF;
            if (b0 < 0x80) {
                if (b0 < 0x20 || b0 == 0x7F) {
                    return null;
                }
                i++;
            } else if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (i + 1 >= end) {
                    return null;
                }
                int b1 = buf[i + 1] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b0 == 0xC2 && b1 <= 0x9F)) {
                    return null;
                }
                i += 2;
            } else if (b0 >= 0xE0 && b0 <= 0xEF) {
                if (i + 2 >= end) {
                    return null;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80) {
                    return null;
                }
                if ((b0 == 0xE0 && b1 < 0xA0) || (b0 == 0xED && b1 >= 0xA0)) {
                    return null;
                }
                i += 3;
            } else if (b0 >= 0xF0 && b0 <= 0xF4) {
                if (i + 3 >= end) {
                    return null;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                int b3 = buf[i + 3] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                    return null;
                }
                if ((b0 == 0xF0 && b1 < 0x90) || (b0 == 0xF4 && b1 > 0x8F)) {
                    return null;
                }
                i += 4;
            } else {
                return null;
            }
        }
        return new String(buf, off, len, StandardCharsets.UTF_8);
    }

    /** Returns {@code true} when {@code text} is valid for {@code Ui.set_tab_ping_text} (including empty to clear). */
    static boolean isValidTabPingText(String text) {
        if (text == null) {
            return false;
        }
        int utf8Bytes = 0;
        for (int i = 0, n = text.length(); i < n; ) {
            char ch = text.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 >= n || !Character.isLowSurrogate(text.charAt(i + 1))) {
                    return false;
                }
                utf8Bytes += 4;
                i += 2;
            } else if (Character.isLowSurrogate(ch)) {
                return false;
            } else {
                if (ch < 0x20 || ch == 0x7F || (ch >= 0x80 && ch <= 0x9F)) {
                    return false;
                }
                utf8Bytes += ch < 0x80 ? 1 : (ch < 0x800 ? 2 : 3);
                i++;
            }
            if (utf8Bytes > TAB_PING_TEXT_MAX_BYTES) {
                return false;
            }
        }
        return true;
    }

    /** Sets or clears ({@code text.isEmpty()}) {@code ownerSlot}'s ping text override for {@code (uuidHi, uuidLo)}. */
    synchronized boolean setTabPingText(int ownerSlot, long uuidHi, long uuidLo, String text, int rgba, int flags) {
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || (flags & ~HostQueryCodec.TAB_PING_FLAGS_MASK) != 0
            || !isValidTabPingText(text)) {
            return false;
        }
        boolean remove = text.isEmpty();
        for (int i = 0, n = tabPingEntries.size(); i < n; i++) {
            TabPingEntry cur = tabPingEntries.get(i);
            if (cur.ownerSlot == ownerSlot && cur.uuidHi == uuidHi && cur.uuidLo == uuidLo) {
                if (remove) {
                    int last = n - 1;
                    if (i != last) {
                        tabPingEntries.set(i, tabPingEntries.get(last));
                    }
                    tabPingEntries.remove(last);
                    publishTabPingSnapshotLocked();
                    return true;
                }
                if (cur.rgba == rgba && cur.flags == flags && cur.text.equals(text)) {
                    return true;
                }
                tabPingEntries.set(i, new TabPingEntry(ownerSlot, uuidHi, uuidLo, text, rgba, flags));
                publishTabPingSnapshotLocked();
                return true;
            }
        }
        if (remove) {
            return true;
        }
        if (tabPingEntries.size() >= TAB_PING_TEXT_MAX_ENTRIES) {
            return false;
        }
        tabPingEntries.add(new TabPingEntry(ownerSlot, uuidHi, uuidLo, text, rgba, flags));
        publishTabPingSnapshotLocked();
        return true;
    }

    /** Removes only {@code ownerSlot}'s player-list ping text overrides (on unload, disable, or quarantine). */
    synchronized void clearTabPingTextForSlot(int ownerSlot) {
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS || tabPingEntries.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (int i = tabPingEntries.size() - 1; i >= 0; i--) {
            if (tabPingEntries.get(i).ownerSlot == ownerSlot) {
                int last = tabPingEntries.size() - 1;
                if (i != last) {
                    tabPingEntries.set(i, tabPingEntries.get(last));
                }
                tabPingEntries.remove(last);
                changed = true;
            }
        }
        if (changed) {
            publishTabPingSnapshotLocked();
        }
    }

    /** Clears all player-list ping text overrides (on disconnect, level drop, close, or uninstall). */
    synchronized void clearTabPingText() {
        if (tabPingEntries.isEmpty() && tabPingSnapshot.length == 0) {
            syncTabPingFastFlag(false);
            return;
        }
        tabPingEntries.clear();
        tabPingSnapshot = EMPTY_TAB_PING;
        syncTabPingFastFlag(false);
    }

    /** Lock-free, zero-allocation check for whether any player-list ping text override is active. */
    boolean hasTabPingText() {
        return tabPingSnapshot.length > 0;
    }

    /** Returns the winning (highest {@code ownerSlot}) override for {@code (uuidHi, uuidLo)}, or {@code null}. */
    TabPingEntry lookupTabPingText(long uuidHi, long uuidLo) {
        TabPingEntry[] snap = tabPingSnapshot;
        for (int i = 0, n = snap.length; i < n; i++) {
            TabPingEntry e = snap[i];
            if (e.uuidHi == uuidHi && e.uuidLo == uuidLo) {
                return e;
            }
        }
        return null;
    }

    private void publishTabPingSnapshotLocked() {
        int n = tabPingEntries.size();
        if (n == 0) {
            tabPingSnapshot = EMPTY_TAB_PING;
            syncTabPingFastFlag(false);
            return;
        }
        TabPingEntry[] tmp = new TabPingEntry[n];
        int unique = 0;
        for (int i = 0; i < n; i++) {
            TabPingEntry cand = tabPingEntries.get(i);
            int match = -1;
            for (int j = 0; j < unique; j++) {
                if (tmp[j].uuidHi == cand.uuidHi && tmp[j].uuidLo == cand.uuidLo) {
                    match = j;
                    break;
                }
            }
            if (match < 0) {
                tmp[unique++] = cand;
            } else if (cand.ownerSlot >= tmp[match].ownerSlot) {
                tmp[match] = cand;
            }
        }
        tabPingSnapshot = unique == n ? tmp : java.util.Arrays.copyOf(tmp, unique);
        syncTabPingFastFlag(unique > 0);
    }

    private void syncTabPingFastFlag(boolean active) {
        if (adapter == null) {
            return;
        }
        Mc264Adapter cur = Mc264Adapter.activeAdapter();
        if (cur == adapter || (!active && cur == null)) {
            Mc264HudPhases.setTabPingActive(active);
        }
    }

    /** Clears active and queued per-frame sidebar character filter ranges (on disconnect, level drop, close, or uninstall). */
    synchronized void clearSidebarHidden() {
        sidebarHiddenCount = 0;
        sidebarHiddenNextCount = 0;
        activeSidebarSnapshot = EMPTY_INTS;
    }

    /** Removes only {@code ownerSlot}'s active and queued sidebar character ranges (on unload, disable, or quarantine). */
    synchronized void clearSidebarHiddenForSlot(int ownerSlot) {
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return;
        }
        int newActive = compactWithoutOwner(sidebarHidden, sidebarHiddenCount, ownerSlot);
        if (newActive != sidebarHiddenCount) {
            sidebarHiddenCount = newActive;
            activeSidebarSnapshot = buildRangeSnapshot(sidebarHidden, sidebarHiddenCount);
        }
        sidebarHiddenNextCount = compactWithoutOwner(sidebarHiddenNext, sidebarHiddenNextCount, ownerSlot);
    }

    /** Promotes sidebar character ranges queued during the previous frame to active for the frame starting now. */
    synchronized void beginFrame() {
        clearScoreCache();
        if (sidebarHiddenCount == 0 && sidebarHiddenNextCount == 0) {
            return;
        }
        int[] next = sidebarHiddenNext;
        sidebarHiddenNext = sidebarHidden;
        sidebarHidden = next;
        sidebarHiddenCount = sidebarHiddenNextCount;
        sidebarHiddenNextCount = 0;
        activeSidebarSnapshot = buildRangeSnapshot(sidebarHidden, sidebarHiddenCount);
    }

    synchronized boolean hideSidebarChars(int ownerSlot, int first, int last) {
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || !isValidSidebarCharRange(first, last)) {
            return false;
        }
        for (int i = 0, off = 0; i < sidebarHiddenNextCount; i++, off += 3) {
            if (sidebarHiddenNext[off] == ownerSlot
                && sidebarHiddenNext[off + 1] == first
                && sidebarHiddenNext[off + 2] == last) {
                return true;
            }
        }
        if (sidebarHiddenNextCount >= SIDEBAR_HIDDEN_RANGES_MAX) {
            return false;
        }
        int off = sidebarHiddenNextCount * 3;
        sidebarHiddenNext[off] = ownerSlot;
        sidebarHiddenNext[off + 1] = first;
        sidebarHiddenNext[off + 2] = last;
        sidebarHiddenNextCount++;
        return true;
    }

    /** Lock-free, zero-allocation fast-path check for whether any sidebar character range is active this frame. */
    boolean hidesSidebarChars() {
        return activeSidebarSnapshot.length > 0;
    }

    /** Returns {@code line} without the hidden sidebar characters of the active frame. */
    FormattedCharSequence filterSidebarLine(FormattedCharSequence line) {
        if (line == null) {
            return FormattedCharSequence.EMPTY;
        }
        // Immutable per-frame snapshot because GuiGraphicsExtractor draws after the next frame may swap ranges.
        final int[] ranges = activeSidebarSnapshot;
        if (ranges.length == 0) {
            return line;
        }
        return sink -> {
            final int[] outPos = { 0 };
            return line.accept((pos, style, codePoint) ->
                isInRanges(ranges, codePoint) || sink.accept(outPos[0]++, style, codePoint));
        };
    }

    private static int compactWithoutOwner(int[] triples, int count, int ownerSlot) {
        int dst = 0;
        for (int i = 0; i < count; i++) {
            int s = i * 3;
            if (triples[s] != ownerSlot) {
                if (dst != i) {
                    int d = dst * 3;
                    triples[d] = triples[s];
                    triples[d + 1] = triples[s + 1];
                    triples[d + 2] = triples[s + 2];
                }
                dst++;
            }
        }
        return dst;
    }

    private static int[] buildRangeSnapshot(int[] triples, int count) {
        if (count == 0) {
            return EMPTY_INTS;
        }
        int[] snap = new int[count * 2];
        for (int i = 0; i < count; i++) {
            snap[i * 2] = triples[i * 3 + 1];
            snap[i * 2 + 1] = triples[i * 3 + 2];
        }
        return snap;
    }

    private static boolean isInRanges(int[] ranges, int codePoint) {
        for (int i = 0; i < ranges.length; i += 2) {
            if (codePoint >= ranges[i] && codePoint <= ranges[i + 1]) {
                return true;
            }
        }
        return false;
    }

    Mc264PlayerSkins skins() {
        return skins;
    }

    synchronized Component message(long seq) {
        Message m = retainedMessage(seq);
        return m != null ? m.text : null;
    }

    /**
     * Writes {@code total: u32 LE} plus up to {@code out.length - 4} UTF-8-boundary-safe bytes of
     * the retained root translation key for {@code seq}, or returns {@link HostQueryCodec#ERR_NOT_FOUND}
     * when {@code seq == 0}, missing, or evicted.
     */
    synchronized long readMessageKey(long seq, byte[] out) {
        int hdr = HostQueryCodec.CLIENT_MESSAGE_KEY_REPLY_HDR_BYTES;
        if (seq == 0L || out == null || out.length < hdr) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Message m = retainedMessage(seq);
        if (m == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        byte[] key = m.keyUtf8;
        int maxCopy = Math.min(out.length - hdr, HostQueryCodec.CLIENT_MESSAGE_KEY_MAX_BYTES);
        int n = utf8FloorBoundary(key, maxCopy);
        PlayerOpsCodec.putLe32(out, 0, key.length);
        if (n > 0) {
            System.arraycopy(key, 0, out, hdr, n);
        }
        return (long) hdr + n;
    }

    private Message retainedMessage(long seq) {
        for (Message m : messages) {
            if (m.seq == seq) {
                return m;
            }
        }
        return null;
    }

    synchronized Component sidebarLine(long index) {
        return index >= 0L && index < sidebar.size() ? sidebar.get((int) index) : null;
    }

    /** Narrows vanilla's chat visibility filter without modifying {@code allMessages}, logs, or settings. */
    private boolean hide(Minecraft mc, long seq) {
        if (seq == 0L || mc.player == null || mc.gui == null || mc.gui.hud == null
            || mc.gui.hud.getChat() == null) {
            return false;
        }
        ChatAbilities abilities = mc.player.chatAbilities();
        if (abilities == null || abilities.visibleMessagesFilter() == null || !markHidden(seq)) {
            return false;
        }
        applyHidden(mc, mc.player);
        return true;
    }

    synchronized boolean markHidden(long seq) {
        if (seq == 0L) {
            return false;
        }
        Message m = retainedMessage(seq);
        if (m == null || !isInChatBox(m) || isHidden(m.chat)) {
            return false;
        }
        hidden.removeIf(h -> !isInChatBox(h));
        hidden.addLast(m);
        return true;
    }

    /** Vanilla keeps at most {@link #CHAT_CAP} messages in {@code ChatComponent.allMessages}. */
    private boolean isInChatBox(Message m) {
        return m.chat != null && m.order > clearedThroughOrder && chatCount - m.order < CHAT_CAP;
    }

    /**
     * Clears hidden chat entries (on {@code ChatComponent.clearMessages}, disconnect, close, or
     * uninstall) and restores vanilla's unwrapped visibility filter. Runs synchronously on the
     * client thread so {@code ReentrantBlockableEventLoop.execute} cannot defer past
     * {@code Minecraft.disconnect}'s {@code this.player = null}.
     */
    void clearHidden(Minecraft mc) {
        final Predicate<GuiMessage> saved;
        synchronized (this) {
            clearedThroughOrder = chatCount;
            if (hidden.isEmpty() && baseFilter == null) {
                return;
            }
            hidden.clear();
            saved = baseFilter;
            baseFilter = null;
        }
        if (mc == null) {
            return;
        }
        if (mc.isSameThread()) {
            restoreVanillaFilter(mc, saved);
        } else {
            mc.execute(() -> restoreVanillaFilter(mc, saved));
        }
    }

    private void restoreVanillaFilter(Minecraft mc, Predicate<GuiMessage> saved) {
        synchronized (this) {
            if (!hidden.isEmpty()) {
                return;
            }
        }
        if (mc.gui == null || mc.gui.hud == null) {
            return;
        }
        ChatComponent chat = mc.gui.hud.getChat();
        if (chat == null) {
            return;
        }
        Predicate<GuiMessage> active = null;
        if (mc.player != null) {
            ChatAbilities abilities = mc.player.chatAbilities();
            if (abilities != null) {
                active = abilities.visibleMessagesFilter();
            }
        }
        chat.setVisibleMessageFilter(selectRestoreFilter(active, saved));
    }

    static Predicate<GuiMessage> selectRestoreFilter(
        Predicate<GuiMessage> activePlayerFilter,
        Predicate<GuiMessage> savedBaseFilter
    ) {
        if (activePlayerFilter != null) {
            return activePlayerFilter;
        }
        return savedBaseFilter != null ? savedBaseFilter : msg -> true;
    }

    /** Reapplies the hidden-message filter after hiding a message or {@code LocalPlayer.refreshChatAbilities}. */
    void applyHidden(Minecraft mc, LocalPlayer player) {
        if (mc == null || !mc.isSameThread() || mc.gui == null || mc.gui.hud == null || player == null) {
            return;
        }
        ChatComponent chat = mc.gui.hud.getChat();
        ChatAbilities abilities = player.chatAbilities();
        if (chat == null || abilities == null) {
            return;
        }
        Predicate<GuiMessage> vanilla = abilities.visibleMessagesFilter();
        if (vanilla == null) {
            return;
        }
        synchronized (this) {
            if (hidden.isEmpty()) {
                baseFilter = null;
                return;
            }
            baseFilter = vanilla;
        }
        chat.setVisibleMessageFilter(vanilla.and(msg -> !isHidden(msg)));
    }

    synchronized boolean isHidden(GuiMessage chat) {
        if (chat == null) {
            return false;
        }
        for (Message h : hidden) {
            if (h.chat == chat) {
                return true;
            }
        }
        return false;
    }

    synchronized int hiddenCount() {
        return hidden.size();
    }

    @Override
    public long handle(int op, byte[] in, byte[] out) {
        if (op == HostQueryCodec.OP_HIDE_CLIENT_MESSAGE) {
            if (in == null || out == null || in.length != Long.BYTES || out.length < 1) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            long seq = Integer.toUnsignedLong(Mc264ServerMenu.le32(in, 0))
                | ((long) Mc264ServerMenu.le32(in, 4) << 32);
            out[0] = (byte) (hide(mc, seq) ? 1 : 0);
            return 1L;
        }
        if (op == HostQueryCodec.OP_SCOREBOARD) {
            return readScores(in, out);
        }
        if (op == HostQueryCodec.OP_SCOREBOARD_PAGE) {
            return readScoresPage(in, out);
        }
        if (op == HostQueryCodec.OP_CLIENT_OPTION) {
            if (!Mc264ClientOptions.isRequest(in) || out == null || out.length < Mc264ClientOptions.HDR_BYTES) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            boolean headless = Boolean.getBoolean("marrow.headless")
                || (adapter != null && adapter.hostRuntime().isHeadless());
            return Mc264ClientOptions.handle(mc, headless, in, out);
        }
        if (op == HostQueryCodec.OP_PLAYER_SKIN) {
            if (!Mc264PlayerSkins.isRequest(in, out)) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            return skins.handle(mc, in, out);
        }
        if (op == HostQueryCodec.OP_HIDE_SIDEBAR_CHARS) {
            if (in == null || out == null
                || in.length != HostQueryCodec.HIDE_SIDEBAR_CHARS_REQ_BYTES
                || out.length < 1
                || (adapter != null && adapter.hostRuntime().isDedicatedServer())) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            int ownerSlot = Mc264ServerMenu.le32(in, 0);
            int first = Mc264ServerMenu.le32(in, 4);
            int last = Mc264ServerMenu.le32(in, 8);
            out[0] = (byte) (hideSidebarChars(ownerSlot, first, last) ? 1 : 0);
            return 1L;
        }
        if (op == HostQueryCodec.OP_UNIHEX_GLYPH) {
            if (in == null || out == null
                || in.length != HostQueryCodec.UNIHEX_GLYPH_REQ_BYTES
                || out.length < HostQueryCodec.UNIHEX_GLYPH_MAX_REPLY_BYTES
                || (adapter != null && adapter.hostRuntime().isDedicatedServer())) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread() || mc.getResourceManager() == null) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            int cp = Mc264ServerMenu.le32(in, 0);
            boolean jp = mc.options != null && Boolean.TRUE.equals(mc.options.japaneseGlyphVariants().get());
            boolean uniform = mc.options != null && Boolean.TRUE.equals(mc.options.forceUnicodeFont().get());
            return unihex.lookup(mc.getResourceManager(), cp, jp, uniform, out);
        }
        if (op == HostQueryCodec.OP_NUMBER_FORMAT_SYMBOLS) {
            if (in == null || out == null
                || in.length != 0
                || out.length < HostQueryCodec.NUMBER_FORMAT_SYMBOLS_REPLY_BYTES
                || (adapter != null && adapter.hostRuntime().isDedicatedServer())) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            return HostQueryCodec.encodeNumberFormatSymbols(
                java.util.Locale.getDefault(java.util.Locale.Category.FORMAT), out);
        }
        if (op == HostQueryCodec.OP_BREAKING_OVERLAYS) {
            if (in == null || out == null
                || in.length != HostQueryCodec.BREAKING_OVERLAYS_REQ_BYTES
                || out.length < HostQueryCodec.BREAKING_OVERLAYS_RESP_HDR_BYTES
                || (adapter != null && adapter.hostRuntime().isDedicatedServer())) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread() || mc.level == null) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            int maxEntries = Mc264ServerMenu.le32(in, 0);
            return encodeBreakingOverlays(mc.level.destructionProgress(), maxEntries, out);
        }
        if (op == HostQueryCodec.OP_DELTA_TRACKER) {
            if (in == null || out == null
                || in.length != HostQueryCodec.DELTA_TRACKER_REQ_BYTES
                || out.length < HostQueryCodec.DELTA_TRACKER_REPLY_BYTES
                || (adapter != null && adapter.hostRuntime().isDedicatedServer())) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            return Mc264HudPhases.readDeltaTracker(out)
                ? HostQueryCodec.DELTA_TRACKER_REPLY_BYTES
                : HostQueryCodec.ERR_NOT_FOUND;
        }
        if (op == HostQueryCodec.OP_TITLE_STATE) {
            if (in == null || out == null
                || in.length != HostQueryCodec.TITLE_STATE_REQ_BYTES
                || out.length < HostQueryCodec.TITLE_STATE_REPLY_BYTES
                || (adapter != null && (adapter.hostRuntime().isDedicatedServer()
                    || Mc264Adapter.activeAdapter() != adapter))) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread() || mc.level == null || mc.gui == null || mc.gui.hud == null) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            return Mc264HudPhases.readTitleState(mc.gui.hud, out)
                ? HostQueryCodec.TITLE_STATE_REPLY_BYTES
                : HostQueryCodec.ERR_NOT_FOUND;
        }
        if (op == HostQueryCodec.OP_CLIENT_MESSAGE_KEY) {
            if (in == null || out == null
                || in.length != HostQueryCodec.CLIENT_MESSAGE_KEY_REQ_BYTES
                || out.length < HostQueryCodec.CLIENT_MESSAGE_KEY_REPLY_HDR_BYTES
                || (adapter != null && (adapter.hostRuntime().isDedicatedServer()
                    || Mc264Adapter.activeAdapter() != adapter))) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            long seq = Integer.toUnsignedLong(Mc264ServerMenu.le32(in, 0))
                | ((long) Mc264ServerMenu.le32(in, 4) << 32);
            if (seq == 0L) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            return readMessageKey(seq, out);
        }
        if (op == HostQueryCodec.OP_SET_TAB_PING_TEXT) {
            int hdr = HostQueryCodec.SET_TAB_PING_TEXT_REQ_HDR_BYTES;
            if (in == null || out == null
                || in.length < hdr
                || in.length > hdr + TAB_PING_TEXT_MAX_BYTES
                || out.length < HostQueryCodec.SET_TAB_PING_TEXT_REPLY_BYTES
                || (adapter != null && (adapter.hostRuntime().isDedicatedServer()
                    || Mc264Adapter.activeAdapter() != adapter))) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            int ownerSlot = Mc264ServerMenu.le32(in, 0);
            long uuidHi = (Mc264ServerMenu.le32(in, 4) & 0xFFFF_FFFFL)
                | ((long) Mc264ServerMenu.le32(in, 8) << 32);
            long uuidLo = (Mc264ServerMenu.le32(in, 12) & 0xFFFF_FFFFL)
                | ((long) Mc264ServerMenu.le32(in, 16) << 32);
            int rgba = Mc264ServerMenu.le32(in, 20);
            int flags = Mc264ServerMenu.le32(in, 24);
            if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS
                || (flags & ~HostQueryCodec.TAB_PING_FLAGS_MASK) != 0) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            String text = decodeValidTabPingText(in, hdr, in.length - hdr);
            if (text == null) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            if (mc.level == null && !text.isEmpty()) {
                out[0] = 0;
                return HostQueryCodec.SET_TAB_PING_TEXT_REPLY_BYTES;
            }
            out[0] = (byte) (setTabPingText(ownerSlot, uuidHi, uuidLo, text, rgba, flags) ? 1 : 0);
            return HostQueryCodec.SET_TAB_PING_TEXT_REPLY_BYTES;
        }
        if (op != HostQueryCodec.OP_CLIENT_TEXT
            || in == null || out == null
            || in.length != REQ_BYTES || out.length < 4
            || in[1] != 0 || in[2] != 0 || in[3] != 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int source = in[0] & 0xFF;
        if (source >= SOURCE_COUNT) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.isSameThread()) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        long wantRaw = Integer.toUnsignedLong(Mc264ServerMenu.le32(in, 4));
        int maxCopy = (int) Math.min(Math.min(wantRaw, (long) (out.length - 4)), (long) MAX_BYTES);
        long index = Integer.toUnsignedLong(Mc264ServerMenu.le32(in, 8))
            | ((long) Mc264ServerMenu.le32(in, 12) << 32);
        EncodedRuns encoded = source == SOURCE_ACCOUNT
            ? encodeAccount(mc.getUser(), index)
            : encodeRuns(lines(mc, source, index));
        int n = Math.min(encoded.bytes().length, maxCopy);
        PlayerOpsCodec.putLe32(out, 0, encoded.totalBytes());
        if (n > 0) {
            System.arraycopy(encoded.bytes(), 0, out, 4, n);
        }
        return 4L + n;
    }

    private static long readScores(byte[] in, byte[] out) {
        if (in == null || out == null || in.length != REQ_BYTES || out.length < 4
            || (in[0] & 0xFF) >= SCOREBOARD_SLOT_COUNT
            || in[1] != 0 || in[2] != 0 || in[3] != 0
            || Mc264ServerMenu.le32(in, 8) != 0 || Mc264ServerMenu.le32(in, 12) != 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.isSameThread()) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        byte[] records = mc.level != null && mc.player != null
            ? encodeScores(mc.level.getScoreboard(), DisplaySlot.BY_ID.apply(in[0]))
            : EMPTY_BYTES;
        long wantRaw = Integer.toUnsignedLong(Mc264ServerMenu.le32(in, 4));
        int n = (int) Math.min(Math.min(wantRaw, records.length), Math.min(out.length - 4, MAX_BYTES));
        PlayerOpsCodec.putLe32(out, 0, records.length);
        System.arraycopy(records, 0, out, 4, n);
        return 4L + n;
    }

    private long readScoresPage(byte[] in, byte[] out) {
        if (in == null || out == null || in.length != HostQueryCodec.SCOREBOARD_PAGE_REQ_BYTES
            || out.length < HostQueryCodec.SCOREBOARD_PAGE_REPLY_HDR_BYTES
            || (in[0] & 0xFF) >= SCOREBOARD_SLOT_COUNT
            || in[1] != 0 || in[2] != 0 || in[3] != 0
            || Mc264ServerMenu.le32(in, 12) != 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.isSameThread()) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int slot = in[0] & 0xFF;
        byte[] records;
        if (mc.level != null && mc.player != null) {
            records = cachedScoresForFrame(mc.level.getScoreboard(), slot);
        } else {
            clearScoreCache();
            records = EMPTY_BYTES;
        }
        long wantRaw = Integer.toUnsignedLong(Mc264ServerMenu.le32(in, 4));
        long firstEntry = Integer.toUnsignedLong(Mc264ServerMenu.le32(in, 8));
        int maxCopy = (int) Math.min(
            Math.min(wantRaw, (long) (out.length - HostQueryCodec.SCOREBOARD_PAGE_REPLY_HDR_BYTES)),
            (long) HostQueryCodec.SCOREBOARD_PAGE_MAX_BYTES);
        return writeScorePageReply(records, firstEntry, out, maxCopy);
    }

    synchronized byte[] cachedScoresForFrame(Scoreboard scoreboard, int slot) {
        byte[] cached = frameScoreCache[slot];
        if (cached != null) {
            return cached;
        }
        byte[] encoded = encodeScores(scoreboard, DisplaySlot.BY_ID.apply(slot));
        frameScoreCache[slot] = encoded;
        hasFrameScoreCache = true;
        return encoded;
    }

    private synchronized void clearScoreCache() {
        if (hasFrameScoreCache) {
            java.util.Arrays.fill(frameScoreCache, null);
            hasFrameScoreCache = false;
        }
    }

    /**
     * Encodes active {@link net.minecraft.server.level.BlockDestructionProgress} entries ({@code stage}
     * in {@code 0..=9}) sorted deterministically by {@code (breakerId, pos)} into {@code out}.
     */
    static long encodeBreakingOverlays(
        it.unimi.dsi.fastutil.longs.Long2ObjectMap<java.util.SortedSet<net.minecraft.server.level.BlockDestructionProgress>> map,
        int maxEntries,
        byte[] out
    ) {
        if (out == null || out.length < HostQueryCodec.BREAKING_OVERLAYS_RESP_HDR_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        if (map == null || map.isEmpty()) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            com.marrow.hostcore.HostCallCodec.putLe32(out, 4, 0);
            return HostQueryCodec.BREAKING_OVERLAYS_RESP_HDR_BYTES;
        }
        java.util.ArrayList<net.minecraft.server.level.BlockDestructionProgress> list = new java.util.ArrayList<>();
        for (java.util.SortedSet<net.minecraft.server.level.BlockDestructionProgress> set : map.values()) {
            if (set == null || set.isEmpty()) continue;
            for (net.minecraft.server.level.BlockDestructionProgress p : set) {
                if (p == null || p.getPos() == null) continue;
                int st = p.getProgress();
                if (st >= 0 && st <= 9) {
                    list.add(p);
                }
            }
        }
        if (list.size() > 1) {
            list.sort((a, b) -> {
                int c = Integer.compare(a.getId(), b.getId());
                return c != 0 ? c : Long.compare(a.getPos().asLong(), b.getPos().asLong());
            });
        }
        int total = list.size();
        int reqCap = maxEntries < 0
            ? HostQueryCodec.BREAKING_OVERLAYS_MAX
            : Math.min(maxEntries, HostQueryCodec.BREAKING_OVERLAYS_MAX);
        int bufCap = (out.length - HostQueryCodec.BREAKING_OVERLAYS_RESP_HDR_BYTES)
            / HostQueryCodec.BREAKING_OVERLAY_ENTRY_BYTES;
        int written = Math.min(total, Math.min(reqCap, bufCap));
        com.marrow.hostcore.HostCallCodec.putLe32(out, 0, total);
        com.marrow.hostcore.HostCallCodec.putLe32(out, 4, written);
        for (int i = 0; i < written; i++) {
            net.minecraft.server.level.BlockDestructionProgress p = list.get(i);
            net.minecraft.core.BlockPos pos = p.getPos();
            int o = HostQueryCodec.BREAKING_OVERLAYS_RESP_HDR_BYTES + i * HostQueryCodec.BREAKING_OVERLAY_ENTRY_BYTES;
            com.marrow.hostcore.HostCallCodec.putLe32(out, o, p.getId());
            com.marrow.hostcore.HostCallCodec.putLe32(out, o + 4, pos.getX());
            com.marrow.hostcore.HostCallCodec.putLe32(out, o + 8, pos.getY());
            com.marrow.hostcore.HostCallCodec.putLe32(out, o + 12, pos.getZ());
            out[o + 16] = (byte) p.getProgress();
            out[o + 17] = 0;
            out[o + 18] = 0;
            out[o + 19] = 0;
        }
        return HostQueryCodec.BREAKING_OVERLAYS_RESP_HDR_BYTES
            + (long) written * HostQueryCodec.BREAKING_OVERLAY_ENTRY_BYTES;
    }

    /**
     * Writes a 12-byte {@link HostQueryCodec#OP_SCOREBOARD_PAGE} header
     * ({@code status, written, next_entry}) plus up to {@code maxBytes} of complete score records
     * starting with the objective header and entry {@code firstEntry}.
     */
    static long writeScorePageReply(byte[] records, long firstEntry, byte[] out, int maxBytes) {
        int hdr = HostQueryCodec.SCOREBOARD_PAGE_REPLY_HDR_BYTES;
        int cap = Math.max(0, Math.min(maxBytes, Math.min(out.length - hdr, HostQueryCodec.SCOREBOARD_PAGE_MAX_BYTES)));
        if (records == null || records.length < 8) {
            return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_ABSENT, 0, 0);
        }
        int total = Mc264ServerMenu.le32(records, 0);
        int hdrNameLen = Mc264ServerMenu.le32(records, 4);
        if (total < 0 || hdrNameLen < 0 || hdrNameLen > records.length - 8) {
            return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_ABSENT, 0, 0);
        }
        int hdrEnd = 8 + hdrNameLen;
        if (firstEntry < 0L || firstEntry > total) {
            return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_OUT_OF_RANGE, 0, 0);
        }
        if (hdrEnd > cap) {
            return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_TOO_SMALL, 0, 0);
        }
        if (firstEntry == total) {
            System.arraycopy(records, 0, out, hdr, hdrEnd);
            return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_OK, hdrEnd, total);
        }
        int off = hdrEnd;
        int startIdx = (int) firstEntry;
        for (int i = 0; i < startIdx; i++) {
            if (records.length - off < 8) {
                return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_OUT_OF_RANGE, 0, 0);
            }
            int nl = Mc264ServerMenu.le32(records, off + 4);
            if (nl < 0 || nl > records.length - off - 8) {
                return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_OUT_OF_RANGE, 0, 0);
            }
            off += 8 + nl;
        }
        if (records.length - off < 8) {
            return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_OUT_OF_RANGE, 0, 0);
        }
        int firstNl = Mc264ServerMenu.le32(records, off + 4);
        if (firstNl < 0 || firstNl > records.length - off - 8) {
            return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_OUT_OF_RANGE, 0, 0);
        }
        if (cap - hdrEnd < 8 || firstNl > cap - hdrEnd - 8) {
            return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_TOO_SMALL, 0, 0);
        }
        System.arraycopy(records, 0, out, hdr, hdrEnd);
        int written = hdrEnd;
        int idx = startIdx;
        while (idx < total && records.length - off >= 8) {
            int nl = Mc264ServerMenu.le32(records, off + 4);
            if (nl < 0 || nl > records.length - off - 8) {
                break;
            }
            int rowLen = 8 + nl;
            if (rowLen > cap - written) {
                break;
            }
            System.arraycopy(records, off, out, hdr + written, rowLen);
            written += rowLen;
            off += rowLen;
            idx++;
        }
        return putScorePageHeader(out, HostQueryCodec.SCOREBOARD_PAGE_STATUS_OK, written, idx);
    }

    private static long putScorePageHeader(byte[] out, int status, int written, int nextEntry) {
        PlayerOpsCodec.putLe32(out, 0, status);
        PlayerOpsCodec.putLe32(out, 4, written);
        PlayerOpsCodec.putLe32(out, 8, nextEntry);
        return (long) HostQueryCodec.SCOREBOARD_PAGE_REPLY_HDR_BYTES + written;
    }

    /** Encodes the objective name with its entry count, then every owner with its score. */
    static byte[] encodeScores(Scoreboard scoreboard, DisplaySlot slot) {
        Objective objective = scoreboard != null && slot != null ? scoreboard.getDisplayObjective(slot) : null;
        if (objective == null) {
            return EMPTY_BYTES;
        }
        List<PlayerScoreEntry> entries = new ArrayList<>(scoreboard.listPlayerScores(objective));
        entries.sort(Mc264Adapter.SIDEBAR_SCORE_ORDER);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeScore(out, objective.getName(), entries.size());
        for (PlayerScoreEntry entry : entries) {
            writeScore(out, entry.owner(), entry.value());
        }
        return out.toByteArray();
    }

    private static void writeScore(ByteArrayOutputStream out, String name, int score) {
        byte[] body = name.getBytes(StandardCharsets.UTF_8);
        byte[] hdr = new byte[8];
        PlayerOpsCodec.putLe32(hdr, 0, score);
        PlayerOpsCodec.putLe32(hdr, 4, body.length);
        out.writeBytes(hdr);
        out.writeBytes(body);
    }

    private List<Component> lines(Minecraft mc, int source, long index) {
        return switch (source) {
            case SOURCE_MESSAGE -> one(message(index));
            case SOURCE_SIDEBAR -> one(sidebarLine(index));
            case SOURCE_TAB_ENTRY -> one(playerTab != null ? playerTab.entryName(index) : null);
            case SOURCE_TAB_TEXT -> one(playerTab != null ? playerTab.text(index) : null);
            case SOURCE_SCREEN_TITLE ->
                one(index == 0L && mc.gui != null && mc.gui.screen() != null ? mc.gui.screen().getTitle() : null);
            case SOURCE_MENU_SLOT -> stackLines(Mc264Adapter.openClientMenu(mc), index);
            case SOURCE_INVENTORY_SLOT ->
                stackLines(mc.player != null ? mc.player.inventoryMenu : null, index);
            case SOURCE_ENTITY ->
                one(adapter != null ? entityText(adapter.resolveClientEntityForGlow(index)) : null);
            default -> List.of();
        };
    }

    /**
     * Encodes strictly the signed-in account name ({@code index == 0}) or dashed profile UUID
     * ({@code index == 1}) as a single literal unstyled run. Never accesses tokens, xuid,
     * clientId, or sessionId.
     */
    static EncodedRuns encodeAccount(User user, long index) {
        if (user == null) {
            return EMPTY_ENCODED;
        }
        if (index == 0L) {
            return encodeLiteral(user.getName());
        }
        if (index == 1L) {
            UUID id = user.getProfileId();
            return id != null ? encodeLiteral(id.toString()) : EMPTY_ENCODED;
        }
        return EMPTY_ENCODED;
    }

    /** Encodes {@code raw} as one literal unstyled run without interpreting legacy section codes. */
    static EncodedRuns encodeLiteral(String raw) {
        if (raw == null || raw.isEmpty()) {
            return EMPTY_ENCODED;
        }
        RunWriter w = new RunWriter(MAX_BYTES);
        w.writeRun(0, false, 0, EMPTY_BYTES, raw.getBytes(StandardCharsets.UTF_8));
        return w.finish();
    }

    static Component entityText(Entity entity) {
        if (entity == null || entity.isRemoved()) {
            return null;
        }
        if (entity instanceof Display.TextDisplay) {
            return entity instanceof TextDisplayAccess acc ? acc.marrow$getText() : null;
        }
        return entity.getCustomName();
    }

    static List<Component> stackLines(AbstractContainerMenu menu, long index) {
        if (menu == null) {
            return List.of();
        }
        if (index == Integer.toUnsignedLong(HostQueryCodec.MENU_SLOT_CARRIED)) {
            return stackLines(menu.getCarried());
        }
        if (index < 0L || index >= menu.slots.size()) {
            return List.of();
        }
        Slot slot = menu.slots.get((int) index);
        return slot != null ? stackLines(slot.getItem()) : List.of();
    }

    /** Returns the tooltip-styled hover name and lore lines of {@code stack} with tooltip hooks suppressed. */
    static List<Component> stackLines(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return List.of();
        }
        List<Component> lines = new ArrayList<>();
        lines.add(Mc264TooltipBridge.styledHoverNameSuppressed(stack));
        ItemLore lore = stack.get(DataComponents.LORE);
        if (lore != null) {
            lines.addAll(lore.styledLines());
        }
        return lines;
    }

    private static List<Component> one(Component text) {
        return text != null ? List.of(text) : List.of();
    }

    /** Encodes {@code lines} as {@code TextRunSpan} records separated by unstyled {@code \n} runs. */
    static EncodedRuns encodeRuns(List<Component> lines) {
        return encodeRuns(lines, MAX_BYTES);
    }

    static EncodedRuns encodeRuns(List<Component> lines, int maxBytes) {
        if (lines == null || lines.isEmpty()) {
            return EMPTY_ENCODED;
        }
        RunWriter w = new RunWriter(maxBytes);
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                w.writeRun(0, false, 0, EMPTY_BYTES, NEW_LINE_BYTES);
            }
            w.append(lines.get(i));
            if (w.visited >= MAX_VISITED_CODEPOINTS) {
                break;
            }
        }
        return w.finish();
    }

    /** Returns the largest index {@code <= limit} that does not split a valid UTF-8 code point. */
    static int utf8FloorBoundary(byte[] utf8, int limit) {
        if (limit <= 0) {
            return 0;
        }
        if (limit >= utf8.length) {
            return utf8.length;
        }
        int i = limit;
        while (i > 0 && (utf8[i] & 0xC0) == 0x80) {
            i--;
        }
        return i;
    }

    static final class RunWriter {
        private final int maxBytes;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final StringBuilder text = new StringBuilder();
        private final byte[] hdr = new byte[TEXT_RUN_HDR_BYTES];
        private Style style;
        private int totalBytes;
        private boolean bufFull;
        int visited;

        RunWriter(int maxBytes) {
            this.maxBytes = Math.max(0, maxBytes);
        }

        void append(Component line) {
            if (line == null || visited >= MAX_VISITED_CODEPOINTS) {
                return;
            }
            style = Style.EMPTY;
            StringDecomposer.iterateFormatted(line, Style.EMPTY, (pos, next, codePoint) -> {
                if (visited >= MAX_VISITED_CODEPOINTS) {
                    return false;
                }
                visited++;
                if (!sameLook(style, next)) {
                    flush();
                    style = next;
                }
                text.appendCodePoint(codePoint);
                return true;
            });
            flush();
        }

        private static boolean sameLook(Style a, Style b) {
            return Objects.equals(a.getColor(), b.getColor())
                && flags(a) == flags(b)
                && a.getFont().equals(b.getFont());
        }

        private static int flags(Style s) {
            return (s.isBold() ? HostQueryCodec.TT_STYLE_BOLD : 0)
                | (s.isItalic() ? HostQueryCodec.TT_STYLE_ITALIC : 0)
                | (s.isUnderlined() ? HostQueryCodec.TT_STYLE_UNDERLINE : 0)
                | (s.isStrikethrough() ? HostQueryCodec.TT_STYLE_STRIKETHROUGH : 0)
                | (s.isObfuscated() ? HostQueryCodec.TT_STYLE_OBFUSCATED : 0);
        }

        private void flush() {
            if (text.isEmpty()) {
                return;
            }
            TextColor color = style.getColor();
            FontDescription desc = style.getFont();
            byte[] font = desc instanceof FontDescription.Resource res && !FontDescription.DEFAULT.equals(desc)
                ? res.id().toString().getBytes(StandardCharsets.UTF_8)
                : EMPTY_BYTES;
            byte[] body = text.toString().getBytes(StandardCharsets.UTF_8);
            text.setLength(0);
            writeRun(color != null ? color.getValue() : 0, color != null, flags(style), font, body);
        }

        void writeRun(int rgb, boolean hasColor, int styleFlags, byte[] fontRaw, byte[] body) {
            if (body == null || body.length == 0) {
                return;
            }
            byte[] font = (fontRaw != null && fontRaw.length <= MAX_FONT_BYTES) ? fontRaw : EMPTY_BYTES;
            long recLen = (long) TEXT_RUN_HDR_BYTES + font.length + body.length;
            totalBytes = (int) Math.min((long) Integer.MAX_VALUE, (long) totalBytes + recLen);
            if (bufFull) {
                return;
            }
            int rem = maxBytes - out.size();
            if (recLen <= rem) {
                emitRecord(rgb, hasColor, styleFlags, font, body, body.length);
                return;
            }
            int bodyBudget = rem - TEXT_RUN_HDR_BYTES - font.length;
            if (bodyBudget > 0) {
                int cut = utf8FloorBoundary(body, bodyBudget);
                if (cut > 0) {
                    emitRecord(rgb, hasColor, styleFlags, font, body, cut);
                }
            }
            bufFull = true;
        }

        private void emitRecord(int rgb, boolean hasColor, int styleFlags, byte[] font, byte[] body, int bodyLen) {
            PlayerOpsCodec.putLe32(hdr, 0, hasColor ? (rgb & 0x00FF_FFFF) : 0);
            hdr[4] = (byte) (styleFlags & HostQueryCodec.TT_STYLE_MASK);
            hdr[5] = (byte) (hasColor ? 1 : 0);
            Mc264ServerMenu.putLe16(hdr, 6, font.length);
            PlayerOpsCodec.putLe32(hdr, 8, bodyLen);
            out.writeBytes(hdr);
            if (font.length > 0) {
                out.writeBytes(font);
            }
            out.write(body, 0, bodyLen);
        }

        EncodedRuns finish() {
            return totalBytes == 0 ? EMPTY_ENCODED : new EncodedRuns(totalBytes, out.toByteArray());
        }
    }
}
