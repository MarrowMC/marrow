package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HudBridgeCodec;
import com.marrow.hostcore.HudBridgeCodec.ScreenTextAction;
import com.marrow.hostcore.PlayerOpsCodec;
import com.mojang.blaze3d.platform.InputConstants;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.WeakHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.MultilineTextField;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.chat.ChatAbilities;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.gui.screens.inventory.BookEditScreen;
import net.minecraft.client.gui.screens.inventory.BookSignScreen;
import net.minecraft.client.gui.screens.inventory.PageButton;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.StringUtil;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;

/**
 * Client-only vanilla text-entry screen mirror and action driver for {@code AnvilScreen},
 * {@code AbstractSignEditScreen} (standing, wall, and hanging signs), {@code BookEditScreen},
 * and {@code ChatScreen} (including {@code InBedChatScreen}).
 *
 * <p>Uses {@code Mc264Hooks.CLIENT_HOOKS} and public widget APIs with zero reflection. Listed in
 * {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} so the JVM never loads client GUI
 * subclasses while verifying {@link Mc264Adapter} on a dedicated server.
 */
public final class Mc264ScreenText {
    private record SignMeta(SignBlockEntity sign, boolean front) {}

    private static final Object LOCK = new Object();
    private static final WeakHashMap<AbstractSignEditScreen, SignMeta> SIGN_SCREENS = new WeakHashMap<>();
    private static final WeakHashMap<BookEditScreen, Integer> BOOK_PAGES = new WeakHashMap<>();
    private static final ArrayDeque<ScreenTextAction> PENDING = new ArrayDeque<>();
    private static final byte[] ENCODE_BUF = new byte[HudBridgeCodec.MHD1_SCREEN_EDITOR_BYTES];

    private static WeakReference<Screen> activeEditorRef = new WeakReference<>(null);
    private static int activeKind = HudBridgeCodec.SCREEN_EDITOR_NONE;
    private static long activeGen;
    private static int activeX;
    private static int activeY;
    private static int activeZ;
    private static boolean activeFront;
    // Monotonic across reset() so stale in-flight actions from before disconnect never match a new screen.
    private static long nextGen;

    private static int lastPublishedKind = HudBridgeCodec.SCREEN_EDITOR_NONE;
    private static long lastPublishedGen;
    private static int lastPublishedX;
    private static int lastPublishedY;
    private static int lastPublishedZ;
    private static boolean lastPublishedFront;

    private Mc264ScreenText() {}

    /** Tail hook on {@code AbstractSignEditScreen.init()}; records the edited sign and face. */
    public static void onSignEditInit(AbstractSignEditScreen screen, SignBlockEntity sign, SignTextSlot slot) {
        if (screen == null || sign == null || slot == null) {
            return;
        }
        synchronized (LOCK) {
            SIGN_SCREENS.put(screen, new SignMeta(sign, slot == SignTextSlot.FRONT));
        }
    }

    /** Tail hook on {@code AbstractSignEditScreen.removed()}; drops the tracked sign reference. */
    public static void onSignEditRemoved(AbstractSignEditScreen screen) {
        if (screen == null) {
            return;
        }
        synchronized (LOCK) {
            SIGN_SCREENS.remove(screen);
            if (activeEditorRef.get() == screen) {
                clearActiveLocked();
            }
        }
    }

    /** Tail hook on {@code BookEditScreen.updatePageContent()}; tracks {@code currentPage}. */
    public static void onBookPageUpdated(BookEditScreen screen, int currentPage) {
        if (screen == null || currentPage < 0) {
            return;
        }
        synchronized (LOCK) {
            BOOK_PAGES.put(screen, Integer.valueOf(currentPage));
        }
    }

    /** Clears tracked screens, queued actions, and cached published state (disconnect/close/uninstall). */
    static void reset() {
        synchronized (LOCK) {
            SIGN_SCREENS.clear();
            BOOK_PAGES.clear();
            clearActiveLocked();
            resetPublishedLocked();
        }
    }

    /** Resets cached published state after {@link HostCoreRuntime#clearHudMirror()} clears the ring. */
    static void resetPublished() {
        synchronized (LOCK) {
            resetPublishedLocked();
        }
    }

    /** Decodes and queues one {@code CMD_OPEN_SCREEN} ({@code OPEN_SCREEN_FLAG_TEXT}) payload. */
    static void enqueue(byte[] payload, int offset, int length, HostDiagRing diag) {
        ScreenTextAction action = HudBridgeCodec.decodeScreenTextAction(payload, offset, length);
        if (action == null) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped malformed screen-text command len=" + length);
            }
            return;
        }
        synchronized (LOCK) {
            if (activeKind == HudBridgeCodec.SCREEN_EDITOR_NONE || action.screenGen() != activeGen) {
                return;
            }
            if (PENDING.size() >= HudBridgeCodec.SCREEN_TEXT_MAX_PENDING) {
                if (diag != null) {
                    diag.warn("SCREEN_TEXT_QUEUE_FULL", "Dropped screen-text action: host queue is full");
                }
                return;
            }
            PENDING.addLast(action);
        }
    }

    /**
     * Refreshes the active sign/book editor screen generation and publishes
     * {@link HudBridgeCodec#MHD1_OP_SCREEN_EDITOR} whenever the editor state changes.
     */
    static void syncMirror(Minecraft mc, HostCoreRuntime runtime, boolean marrowScreenOpen) {
        if (runtime == null) {
            return;
        }
        if (!runtime.isScreenEditorMirrorActive()) {
            boolean hadPublished;
            synchronized (LOCK) {
                PENDING.clear();
                hadPublished = lastPublishedKind != HudBridgeCodec.SCREEN_EDITOR_NONE;
                resetPublishedLocked();
            }
            if (hadPublished) {
                runtime.clearHudMirror();
            }
            return;
        }
        synchronized (LOCK) {
            refreshActiveLocked(mc, marrowScreenOpen);
            if (activeKind == lastPublishedKind
                && activeGen == lastPublishedGen
                && activeX == lastPublishedX
                && activeY == lastPublishedY
                && activeZ == lastPublishedZ
                && activeFront == lastPublishedFront) {
                return;
            }
            int len = HudBridgeCodec.encodeScreenEditor(
                ENCODE_BUF, 0, activeKind, activeGen, activeX, activeY, activeZ, activeFront);
            if (len > 0 && runtime.publishScreenEditorRecord(ENCODE_BUF, 0, len)) {
                lastPublishedKind = activeKind;
                lastPublishedGen = activeGen;
                lastPublishedX = activeX;
                lastPublishedY = activeY;
                lastPublishedZ = activeZ;
                lastPublishedFront = activeFront;
            }
        }
    }

    /**
     * Drains queued sign/book editor actions in strict FIFO order on the client thread.
     * Drops any queued action once the open editor screen changes or closes.
     * Returns the number of actions applied.
     */
    static int drain(Minecraft mc, HostCoreRuntime runtime, boolean marrowScreenOpen) {
        if (mc == null || runtime == null || !mc.isSameThread()) {
            return 0;
        }
        HostDiagRing diag = runtime.diagnostics();
        int applied = 0;
        for (int step = 0; step < HudBridgeCodec.SCREEN_TEXT_MAX_PENDING; step++) {
            ScreenTextAction action;
            Screen screen;
            int kind;
            long gen;
            SignMeta signMeta;
            synchronized (LOCK) {
                refreshActiveLocked(mc, marrowScreenOpen);
                action = PENDING.pollFirst();
                if (action == null) {
                    break;
                }
                kind = activeKind;
                gen = activeGen;
                screen = activeEditorRef.get();
                signMeta = (screen instanceof AbstractSignEditScreen s) ? SIGN_SCREENS.get(s) : null;
            }
            if (screen == null || kind == HudBridgeCodec.SCREEN_EDITOR_NONE || action.screenGen() != gen) {
                continue;
            }
            boolean ok = switch (action.op()) {
                case HudBridgeCodec.SCREEN_TEXT_OP_SIGN_SET_LINE ->
                    kind == HudBridgeCodec.SCREEN_EDITOR_SIGN
                        && screen instanceof AbstractSignEditScreen signScreen
                        && applySignSetLine(mc, signScreen, signMeta, action.index(), action.text(), diag);
                case HudBridgeCodec.SCREEN_TEXT_OP_SIGN_DONE ->
                    kind == HudBridgeCodec.SCREEN_EDITOR_SIGN
                        && screen instanceof AbstractSignEditScreen signScreen
                        && applySignDone(mc, signScreen, diag);
                case HudBridgeCodec.SCREEN_TEXT_OP_BOOK_SET_PAGE ->
                    kind == HudBridgeCodec.SCREEN_EDITOR_BOOK
                        && screen instanceof BookEditScreen bookScreen
                        && applyBookSetPage(mc, bookScreen, action.index(), action.text(), diag);
                case HudBridgeCodec.SCREEN_TEXT_OP_BOOK_DONE ->
                    kind == HudBridgeCodec.SCREEN_EDITOR_BOOK
                        && screen instanceof BookEditScreen bookScreen
                        && applyBookDone(mc, bookScreen, action.text(), diag);
                default -> false;
            };
            if (ok) {
                applied++;
            }
        }
        return applied;
    }

    /**
     * Handles client-only synchronous {@code Input.chat_input} ({@code 213}) and
     * {@code InputWrite.chat_input_set} ({@code 214}) upcalls on the client thread.
     * Never sends or submits the chat message.
     */
    static int handleChatInputSyncCall(
        Mc264Adapter ad,
        Minecraft mc,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        return switch (op) {
            case DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET -> handleChatInputGet(ad, mc, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET -> handleChatInputSet(ad, mc, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int handleChatInputGet(Mc264Adapter ad, Minecraft mc, int inLen, byte[] out, int outCap) {
        if (inLen != 0 || out == null || Math.min(outCap, out.length) < HudBridgeCodec.CHAT_INPUT_HDR_BYTES) {
            return -1;
        }
        if (ad == null || ad.isMarrowScreenOpen() || mc == null || !mc.isSameThread()
            || mc.gui == null || mc.player == null) {
            return HudBridgeCodec.encodeChatInput(out, outCap, false, null, 0);
        }
        Screen screen = mc.gui.screen();
        if (!(screen instanceof ChatScreen) || !(screen instanceof ChatScreenAccess acc)) {
            return HudBridgeCodec.encodeChatInput(out, outCap, false, null, 0);
        }
        return readChatInput(acc.marrow$getInput(), out, outCap);
    }

    /** Encodes the draft text and UTF-8 caret byte offset of {@code box} (or closed when {@code null}). */
    static int readChatInput(EditBox box, byte[] out, int outCap) {
        if (box == null) {
            return HudBridgeCodec.encodeChatInput(out, outCap, false, null, 0);
        }
        String value = box.getValue();
        if (value == null || value.length() > SharedConstants.MAX_CHAT_LENGTH) {
            return HudBridgeCodec.encodeChatInput(out, outCap, false, null, 0);
        }
        return HudBridgeCodec.encodeChatInput(out, outCap, true, value, box.getCursorPosition());
    }

    private static int handleChatInputSet(
        Mc264Adapter ad,
        Minecraft mc,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen < HudBridgeCodec.CHAT_INPUT_SET_HDR_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        long cursorU32 = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 0));
        long textLenU32 = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 4));
        if (textLenU32 != (long) (inLen - HudBridgeCodec.CHAT_INPUT_SET_HDR_BYTES)) {
            return -1;
        }
        int textLen = (int) textLenU32;
        if (ad == null || ad.isMarrowScreenOpen() || mc == null || !mc.isSameThread()
            || mc.gui == null || mc.player == null || mc.player.connection == null) {
            out[0] = 0;
            return 1;
        }
        Screen screen = mc.gui.screen();
        if (!(screen instanceof ChatScreen) || !(screen instanceof ChatScreenAccess acc)) {
            out[0] = 0;
            return 1;
        }
        EditBox box = acc.marrow$getInput();
        CommandSuggestions suggestions = acc.marrow$getCommandSuggestions();
        // ChatScreen.onEdited dereferences commandSuggestions unconditionally.
        if (box == null || suggestions == null) {
            out[0] = 0;
            return 1;
        }
        String text = HudBridgeCodec.decodeChatInputText(in, HudBridgeCodec.CHAT_INPUT_SET_HDR_BYTES, textLen);
        if (text == null || !isAllowedVanillaChatText(text)) {
            out[0] = 0;
            return 1;
        }
        int utf16Cursor = HudBridgeCodec.utf8ToUtf16Cursor(
            in, HudBridgeCodec.CHAT_INPUT_SET_HDR_BYTES, textLen, cursorU32);
        out[0] = applyChatInput(box, suggestions, text, utf16Cursor) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Handles client-only, write-only {@code InputWrite.editor_insert}
     * ({@link DebugScreenCodec#SYNC_OP_EDITOR_INSERT}, {@code 1..256 B} raw UTF-8 -> {@code 1 B}
     * bool). Inserts {@code text} at the caret (replacing any selection) of the open
     * {@link ChatScreen}, {@link AbstractSignEditScreen}, {@link BookEditScreen},
     * {@link BookSignScreen}, or {@link AnvilScreen} via vanilla's own {@code insertText} method.
     * Never silently truncates and never exposes existing editor text.
     */
    static int handleEditorInsert(
        Mc264Adapter ad,
        Minecraft mc,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (out == null || outCap < 1 || out.length < 1 || inLen < 0 || (inLen > 0 && (in == null || in.length < inLen))) {
            return -1;
        }
        out[0] = 0;
        if (inLen == 0 || inLen > DebugScreenCodec.EDITOR_INSERT_MAX_BYTES) {
            return 1;
        }
        if (ad == null || ad.isMarrowScreenOpen() || mc == null || !mc.isSameThread()
            || mc.gui == null || mc.player == null) {
            return 1;
        }
        Screen screen = mc.gui.screen();
        if (screen instanceof BookEditScreen bookScreen) {
            String text = DebugScreenCodec.decodeEditorInsertText(in, 0, inLen, true);
            if (text == null) {
                return 1;
            }
            MultiLineEditBox pageBox = findMultiLineEditBox(bookScreen);
            if (pageBox == null || !pageBox.isActive() || !(pageBox instanceof MultiLineEditBoxAccess acc)) {
                return 1;
            }
            out[0] = insertIntoMultilineTextField(acc.marrow$getTextField(), text) ? (byte) 1 : (byte) 0;
            return 1;
        }
        String text = DebugScreenCodec.decodeEditorInsertText(in, 0, inLen, false);
        if (text == null) {
            return 1;
        }
        boolean ok = false;
        if (screen instanceof ChatScreen && screen instanceof ChatScreenAccess acc) {
            if (mc.player.connection != null && acc.marrow$getCommandSuggestions() != null) {
                ok = insertIntoEditBox(acc.marrow$getInput(), text);
            }
        } else if (screen instanceof AbstractSignEditScreen signScreen) {
            SignMeta meta;
            synchronized (LOCK) {
                meta = SIGN_SCREENS.get(signScreen);
            }
            if ((meta == null || (meta.sign() != null && !meta.sign().isRemoved()))
                && signScreen.getFocused() instanceof EditBox lineBox) {
                ok = insertIntoEditBox(lineBox, text);
            }
        } else if (screen instanceof BookSignScreen bookSignScreen) {
            ok = insertIntoEditBox(findEditBox(bookSignScreen, 0), text);
        } else if (screen instanceof AnvilScreen anvilScreen && screen instanceof AnvilScreenAccess acc) {
            if (mc.player.connection != null
                && anvilScreen.getMenu().getSlot(AnvilMenu.INPUT_SLOT).hasItem()) {
                ok = insertIntoEditBox(acc.marrow$getNameBox(), text);
            }
        }
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Inserts {@code text} into {@code box} via {@link EditBox#insertText(String)} without silent
     * truncation. Returns {@code false} without mutating {@code box} when inactive, uneditable,
     * filtered, over {@code maxLength}, or rejected by {@code EditBox.canChangeValueTo} (width).
     */
    static boolean insertIntoEditBox(EditBox box, String text) {
        if (box == null || text == null || text.isEmpty() || !box.isActive() || !(box instanceof EditBoxAccess acc)) {
            return false;
        }
        if (!acc.marrow$isEditable()) {
            return false;
        }
        String filtered = StringUtil.filterText(text, false);
        if (filtered.isEmpty() || !filtered.equals(text)) {
            return false;
        }
        String before = box.getValue();
        if (before == null) {
            return false;
        }
        int cur = Math.clamp(box.getCursorPosition(), 0, before.length());
        int hi = Math.clamp(acc.marrow$getHighlightPos(), 0, before.length());
        int start = Math.min(cur, hi);
        int end = Math.max(cur, hi);
        int avail = acc.marrow$getMaxLength() - before.length() + (end - start);
        if (filtered.length() > avail) {
            return false;
        }
        String expected = new StringBuilder(before).replace(start, end, filtered).toString();
        int expectedCursor = start + filtered.length();
        box.insertText(filtered);
        return expected.equals(box.getValue())
            && box.getCursorPosition() == expectedCursor
            && acc.marrow$getHighlightPos() == expectedCursor;
    }

    /**
     * Inserts {@code text} (allowing {@code '\\n'}) into {@code field} via
     * {@link MultilineTextField#insertText(String)} without silent truncation. Returns
     * {@code false} without mutating {@code field} when filtered, over {@code characterLimit}, or
     * rejected by {@code MultilineTextField.overflowsLineLimit}.
     */
    static boolean insertIntoMultilineTextField(MultilineTextField field, String text) {
        if (field == null || text == null || text.isEmpty()) {
            return false;
        }
        String filtered = StringUtil.filterText(text, true);
        if (filtered.isEmpty() || !filtered.equals(text)) {
            return false;
        }
        String before = field.value();
        if (before == null) {
            return false;
        }
        // Vanilla MultilineTextField.truncateInsertionText checks characterLimit - value.length().
        if (field.hasCharacterLimit() && filtered.length() > field.characterLimit() - before.length()) {
            return false;
        }
        int selLen = field.hasSelection() ? field.getSelectedText().length() : 0;
        int expectedLen = before.length() - selLen + filtered.length();
        field.insertText(filtered);
        String after = field.value();
        // On line-limit overflow, MultilineTextField.insertText returns without reassigning value;
        // on success, StringBuilder.toString() produces a new non-empty String and clears selection.
        return after != before && after != null && after.length() == expectedLen && !field.hasSelection();
    }

    private static MultiLineEditBox findMultiLineEditBox(Screen screen) {
        for (GuiEventListener child : screen.children()) {
            if (child instanceof MultiLineEditBox box) {
                return box;
            }
        }
        return null;
    }

    /** Pure check for whether {@code text} is permitted by the player's {@link ChatAbilities}. */
    static boolean isChatTextAllowedByAbilities(String text, boolean canSendMessages, boolean canSendCommands) {
        if (text == null) {
            return false;
        }
        if (text.isEmpty()) {
            return canSendMessages || canSendCommands;
        }
        if (text.startsWith("/")) {
            return canSendCommands;
        }
        return canSendMessages;
    }

    /** Pure eligibility predicate for {@code Ui.open_chat} ({@link DebugScreenCodec#SYNC_OP_OPEN_CHAT}). */
    static boolean canOpenChatState(
        boolean sameThread,
        boolean headless,
        boolean dedicatedServer,
        boolean hasLevel,
        boolean hasPlayer,
        boolean hasConnection,
        boolean hasGui,
        boolean hasOverlay,
        boolean playerDeadOrDying,
        boolean playerRemoved,
        boolean isDeathScreen,
        boolean isChatScreen,
        boolean hasOtherScreen,
        boolean otherShouldCloseOnEsc,
        boolean otherAllowedToLeave,
        boolean chatAllowed
    ) {
        return sameThread
            && !headless
            && !dedicatedServer
            && hasLevel
            && hasPlayer
            && hasConnection
            && hasGui
            && !hasOverlay
            && !playerDeadOrDying
            && !playerRemoved
            && !isDeathScreen
            && chatAllowed
            && (isChatScreen || !hasOtherScreen || (otherShouldCloseOnEsc && otherAllowedToLeave));
    }

    private static boolean isOpenChatAllowedNow(Mc264Adapter ad, Minecraft mc, String text) {
        if (ad == null || mc == null || text == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isShutdown() || !mc.isSameThread()) {
            return false;
        }
        boolean headless = rt.isHeadless() || Boolean.getBoolean("marrow.headless");
        boolean hasLevel = mc.level != null;
        boolean hasPlayer = mc.player != null;
        boolean hasConnection = hasPlayer && mc.player.connection != null;
        boolean hasGui = mc.gui != null;
        boolean hasOverlay = hasGui && mc.gui.overlay() != null;
        boolean dead = hasPlayer && mc.player.isDeadOrDying();
        boolean removed = hasPlayer && mc.player.isRemoved();
        Screen screen = hasGui ? mc.gui.screen() : null;
        boolean isDeath = screen instanceof DeathScreen;
        boolean isChat = screen instanceof ChatScreen;
        boolean hasOther = screen != null && !isChat;
        boolean otherEsc = hasOther && screen.shouldCloseOnEsc();
        boolean otherAllowed = !hasOther
            || Mc264HudPhases.canSuppressOverlay(screen.getClass(), ad.isBuiltinMarrowScreenOpen());
        ChatAbilities abilities = hasPlayer ? mc.player.chatAbilities() : null;
        boolean chatAllowed = abilities != null
            && isChatTextAllowedByAbilities(text, abilities.canSendMessages(), abilities.canSendCommands());
        return canOpenChatState(
            true,
            headless,
            rt.isDedicatedServer(),
            hasLevel,
            hasPlayer,
            hasConnection,
            hasGui,
            hasOverlay,
            dead,
            removed,
            isDeath,
            isChat,
            hasOther,
            otherEsc,
            otherAllowed,
            chatAllowed
        );
    }

    private static boolean openChatNow(Mc264Adapter ad, Minecraft mc, String text) {
        if (!isOpenChatAllowedNow(ad, mc, text)) {
            return false;
        }
        Screen screen = mc.gui.screen();
        if (screen instanceof ChatScreen) {
            if (!(screen instanceof ChatScreenAccess acc)) {
                return false;
            }
            EditBox box = acc.marrow$getInput();
            CommandSuggestions suggestions = acc.marrow$getCommandSuggestions();
            return box != null && suggestions != null && applyChatInput(box, suggestions, text, text.length());
        }
        // ChatScreen.init() calls EditBox.setValue(initial), placing the caret at the end without sending.
        mc.gui.setScreen(new ChatScreen(text, false));
        ad.syncScreenOpenFlag(mc);
        return true;
    }

    /**
     * Handles client-only read-only {@code Ui.chat_history}
     * ({@link DebugScreenCodec#SYNC_OP_CHAT_HISTORY_GET}, {@code index:u32} = 4 B ->
     * {@code total_len:i32} + UTF-8 bytes). {@code 0} is the newest entry in
     * {@code ChatComponent.getRecentChat()} (which stores oldest first, newest last).
     */
    static int handleChatHistoryGet(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DebugScreenCodec.CHAT_HISTORY_REQ_BYTES || in.length < inLen
            || out == null || outCap < DebugScreenCodec.CHAT_HISTORY_REPLY_HDR_BYTES
            || out.length < DebugScreenCodec.CHAT_HISTORY_REPLY_HDR_BYTES) {
            return -1;
        }
        if (mc == null || !mc.isSameThread() || mc.gui == null || mc.gui.hud == null) {
            return DebugScreenCodec.encodeChatHistoryReply(null, 0L, out, outCap);
        }
        ChatComponent chat = mc.gui.hud.getChat();
        if (chat == null) {
            return DebugScreenCodec.encodeChatHistoryReply(null, 0L, out, outCap);
        }
        long index = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 0));
        return DebugScreenCodec.encodeChatHistoryReply(chat.getRecentChat(), index, out, outCap);
    }

    /**
     * Handles client-only {@code Ui.chat_history_add}
     * ({@link DebugScreenCodec#SYNC_OP_CHAT_HISTORY_ADD}, {@code 0..256 B} raw UTF-8 -> {@code 1 B}
     * bool). Validates with the same rules as {@code Ui.send_chat} and calls vanilla
     * {@link ChatComponent#addRecentChat(String)} without sending anything.
     */
    static int handleChatHistoryAdd(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 0 || (inLen > 0 && (in == null || in.length < inLen))
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        out[0] = 0;
        String line = DebugScreenCodec.decodeChatHistoryAddLine(in, 0, inLen);
        if (line == null || !isAllowedVanillaChatText(line)) {
            return 1;
        }
        if (mc == null || !mc.isSameThread() || mc.gui == null || mc.gui.hud == null) {
            return 1;
        }
        ChatComponent chat = mc.gui.hud.getChat();
        if (chat == null) {
            return 1;
        }
        chat.addRecentChat(line);
        out[0] = 1;
        return 1;
    }

    /**
     * Handles client-only {@code Ui.open_chat} ({@link DebugScreenCodec#SYNC_OP_OPEN_CHAT},
     * {@code 0..768 B} raw UTF-8 -> {@code 1 B} bool). Never submits the message. When a
     * {@link ChatScreen} (including {@code InBedChatScreen}) is already open, replaces its draft
     * in place with the caret at the end; otherwise opens {@code new ChatScreen(text, false)},
     * deferring via {@link Minecraft#schedule(Runnable)} while inside native dispatch so
     * {@code Gui.setScreen} / {@code HOOK_SCREEN_LIFECYCLE} never re-enters.
     */
    static int handleOpenChat(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 0 || (inLen > 0 && (in == null || in.length < inLen))
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        out[0] = 0;
        String text = inLen == 0 ? "" : HudBridgeCodec.decodeChatInputText(in, 0, inLen);
        if (text == null || !isAllowedVanillaChatText(text)) {
            return 1;
        }
        if (!isOpenChatAllowedNow(ad, mc, text)) {
            return 1;
        }
        if (mc.gui.screen() instanceof ChatScreen) {
            out[0] = openChatNow(ad, mc, text) ? (byte) 1 : (byte) 0;
            return 1;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt.isInNativeDispatch() || rt.isInHostCall()) {
            mc.schedule(() -> {
                Mc264Adapter cur = Mc264Adapter.activeAdapter();
                if (cur != null) {
                    openChatNow(cur, cur.clientInstance(), text);
                }
            });
            out[0] = 1;
            return 1;
        }
        out[0] = openChatNow(ad, mc, text) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Cross-checks {@code text} against vanilla {@link SharedConstants#MAX_CHAT_LENGTH} and {@link StringUtil#isAllowedChatCharacter(int)}. */
    static boolean isAllowedVanillaChatText(String text) {
        if (text == null || text.length() > SharedConstants.MAX_CHAT_LENGTH
            || HudBridgeCodec.hasUnpairedSurrogate(text)) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (!StringUtil.isAllowedChatCharacter(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Updates {@code box}'s draft text and UTF-16 caret position without submitting chat.
     * {@link EditBox#setValue(String)} fires {@code ChatScreen.onEdited} (clearing {@code isDraft}
     * and refreshing {@code CommandSuggestions}); when the requested caret is before the end of
     * {@code text}, moves the caret (clearing selection) and refreshes suggestions at that caret.
     */
    static boolean applyChatInput(EditBox box, CommandSuggestions suggestions, String text, int utf16Cursor) {
        if (box == null || !isAllowedVanillaChatText(text)) {
            return false;
        }
        int clamped = Math.clamp(utf16Cursor, 0, text.length());
        if (clamped > 0 && clamped < text.length()
            && Character.isHighSurrogate(text.charAt(clamped - 1))
            && Character.isLowSurrogate(text.charAt(clamped))) {
            clamped--;
        }
        box.setValue(text);
        if (clamped != box.getCursorPosition()) {
            box.moveCursorTo(clamped, false);
            if (suggestions != null) {
                suggestions.updateCommandInfo();
            }
        }
        return text.equals(box.getValue());
    }

    /**
     * Applies {@code MenuWrite.menu_rename} through {@link AnvilScreen}'s own {@link EditBox} so
     * the visible field updates, {@link AnvilMenu#setItemName(String)} runs, and
     * {@code ServerboundRenameItemPacket} is sent identically to player typing.
     */
    static boolean applyAnvilRename(Minecraft mc, AbstractContainerMenu menu, String name, HostDiagRing diag) {
        if (mc == null || !(menu instanceof AnvilMenu anvilMenu)) {
            if (diag != null) {
                diag.warn("MENU_ACTION_BAD", "Dropped menu_rename on non-anvil menu");
            }
            return false;
        }
        if (mc.gui == null || !(mc.gui.screen() instanceof AnvilScreen anvilScreen)
            || anvilScreen.getMenu() != anvilMenu) {
            return false;
        }
        if (mc.player == null || mc.player.connection == null) {
            if (diag != null) {
                diag.warn("MENU_ACTION_BAD", "Dropped menu_rename with no active connection");
            }
            return false;
        }
        if (!anvilMenu.getSlot(AnvilMenu.INPUT_SLOT).hasItem()) {
            return false;
        }
        if (!HudBridgeCodec.isValidAnvilName(name) || name.length() > AnvilMenu.MAX_NAME_LENGTH) {
            if (diag != null) {
                diag.warn("MENU_ACTION_BAD", "Dropped menu_rename with invalid item name");
            }
            return false;
        }
        EditBox nameBox = findEditBox(anvilScreen, 0);
        if (nameBox == null) {
            if (diag != null) {
                diag.warn("MENU_ACTION_BAD", "Dropped menu_rename: AnvilScreen name EditBox missing");
            }
            return false;
        }
        // EditBox.setValue updates the visible text and unconditionally invokes AnvilScreen.onNameChanged.
        nameBox.setValue(name);
        return true;
    }

    private static boolean applySignSetLine(
        Minecraft mc,
        AbstractSignEditScreen screen,
        SignMeta meta,
        int line,
        String text,
        HostDiagRing diag
    ) {
        if (meta == null || meta.sign() == null || meta.sign().isRemoved()) {
            return false;
        }
        if (line < 0 || line >= HudBridgeCodec.SIGN_LINES
            || !HudBridgeCodec.isAllowedScreenText(text, HudBridgeCodec.SIGN_LINE_MAX_CHARS, false, 1)) {
            return false;
        }
        Font font = mc.font;
        if (font == null) {
            return false;
        }
        int maxWidth = meta.sign().getMaxTextLineWidth();
        int width = font.width(text);
        if (width > maxWidth) {
            if (diag != null) {
                diag.warn(
                    "SCREEN_TEXT_TOO_WIDE",
                    "Dropped sign_set_line line=" + line + " width=" + width + " > max=" + maxWidth);
            }
            return false;
        }
        EditBox lineBox = findEditBox(screen, line);
        if (lineBox == null) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped sign_set_line: missing EditBox for line=" + line);
            }
            return false;
        }
        // SignLineEditBox extends EditBox; setValue updates the visible widget and triggers setMessage(line, text).
        lineBox.setValue(text);
        return true;
    }

    private static boolean applySignDone(Minecraft mc, AbstractSignEditScreen screen, HostDiagRing diag) {
        if (mc.getConnection() == null) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped sign_done with no active connection");
            }
            return false;
        }
        // Matches the Done button: onClose() -> onDone() -> gui.setScreen(null) -> removed() sends ServerboundSignUpdatePacket.
        screen.onClose();
        return true;
    }

    private static boolean applyBookSetPage(
        Minecraft mc,
        BookEditScreen screen,
        int page,
        String text,
        HostDiagRing diag
    ) {
        if (page < 0 || page >= WritableBookContent.MAX_PAGES
            || !HudBridgeCodec.isAllowedScreenText(
                text, WritableBookContent.PAGE_EDIT_LENGTH, true, HudBridgeCodec.BOOK_PAGE_MAX_LINES)) {
            return false;
        }
        Font font = mc.font;
        if (font == null) {
            return false;
        }
        // Check BookEditScreen's exact wrapped line limit before turning or appending blank pages.
        int maxLines = BookEditScreen.TEXT_HEIGHT / font.lineHeight;
        int wrappedLines = font.getSplitter().splitLines(text, BookEditScreen.TEXT_WIDTH, Style.EMPTY).size()
            + (StringUtil.endsWithNewLine(text) ? 1 : 0);
        if (wrappedLines > maxLines) {
            if (diag != null) {
                diag.warn(
                    "SCREEN_TEXT_TOO_TALL",
                    "Dropped book_set_page page=" + page + " lines=" + wrappedLines + " > max=" + maxLines);
            }
            return false;
        }
        MultiLineEditBox pageBox = null;
        PageButton backBtn = null;
        PageButton forwardBtn = null;
        for (GuiEventListener child : screen.children()) {
            if (child instanceof MultiLineEditBox box && pageBox == null) {
                pageBox = box;
            } else if (child instanceof PageButton btn) {
                if (backBtn == null) {
                    backBtn = btn;
                } else if (forwardBtn == null) {
                    forwardBtn = btn;
                }
            }
        }
        if (pageBox == null || backBtn == null || forwardBtn == null) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped book_set_page: BookEditScreen widgets missing");
            }
            return false;
        }
        int cur = currentBookPage(screen);
        if (cur < 0) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped book_set_page: BookEditScreen page index unknown");
            }
            return false;
        }
        KeyEvent navEvent = new KeyEvent(InputConstants.KEY_RETURN, 0, 0, false);
        for (int guard = 0; guard < WritableBookContent.MAX_PAGES && cur != page; guard++) {
            int prev = cur;
            // Call onPress directly (like BookEditScreen.keyPressed PageUp/PageDown) to avoid spamming turn sounds.
            if (cur < page) {
                forwardBtn.onPress(navEvent);
            } else {
                backBtn.onPress(navEvent);
            }
            cur = currentBookPage(screen);
            if (cur == prev || cur < 0) {
                break;
            }
        }
        if (cur != page) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped book_set_page: could not navigate to page=" + page);
            }
            return false;
        }
        // setValue(text, false) enforces MultilineTextField's character and line limits and fires pages.set(currentPage, text).
        pageBox.setValue(text, false);
        if (!text.equals(pageBox.getValue())) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_TOO_TALL", "Dropped book_set_page page=" + page + ": rejected by page widget");
            }
            return false;
        }
        return true;
    }

    private static boolean applyBookDone(Minecraft mc, BookEditScreen screen, String title, HostDiagRing diag) {
        if (mc.getConnection() == null || mc.gui == null) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped book_done with no active connection");
            }
            return false;
        }
        KeyEvent confirm = new KeyEvent(InputConstants.KEY_RETURN, 0, 0, false);
        if (title.isEmpty()) {
            Button doneBtn = findButton(screen, "gui.done");
            if (doneBtn == null || !doneBtn.isActive()) {
                if (diag != null) {
                    diag.warn("SCREEN_TEXT_BAD", "Dropped book_done: Done button missing or inactive");
                }
                return false;
            }
            doneBtn.onPress(confirm);
            return true;
        }
        if (!HudBridgeCodec.isValidBookTitle(title) || StringUtil.isBlank(title)) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped book_done with invalid title");
            }
            return false;
        }
        Button signBtn = findButton(screen, "book.signButton");
        if (signBtn == null || !signBtn.isActive()) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped book_done: Sign button missing or inactive");
            }
            return false;
        }
        signBtn.onPress(confirm);
        if (!(mc.gui.screen() instanceof BookSignScreen signScreen)) {
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped book_done: BookSignScreen did not open");
            }
            return false;
        }
        EditBox titleBox = findEditBox(signScreen, 0);
        Button finalizeBtn = findButton(signScreen, "book.finalizeButton");
        if (titleBox == null || finalizeBtn == null) {
            cancelBookSign(signScreen, confirm);
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped book_done: BookSignScreen widgets missing");
            }
            return false;
        }
        titleBox.setValue(title);
        if (!finalizeBtn.isActive()) {
            cancelBookSign(signScreen, confirm);
            if (diag != null) {
                diag.warn("SCREEN_TEXT_BAD", "Dropped book_done: Sign and Close button remained inactive");
            }
            return false;
        }
        finalizeBtn.onPress(confirm);
        return true;
    }

    private static void cancelBookSign(BookSignScreen signScreen, KeyEvent confirm) {
        Button cancelBtn = findButton(signScreen, "gui.cancel");
        if (cancelBtn != null && cancelBtn.isActive()) {
            cancelBtn.onPress(confirm);
        }
    }

    private static int currentBookPage(BookEditScreen screen) {
        synchronized (LOCK) {
            Integer v = BOOK_PAGES.get(screen);
            return v != null ? v.intValue() : -1;
        }
    }

    private static EditBox findEditBox(Screen screen, int index) {
        int seen = 0;
        for (GuiEventListener child : screen.children()) {
            if (child instanceof EditBox box) {
                if (seen == index) {
                    return box;
                }
                seen++;
            }
        }
        return null;
    }

    private static Button findButton(Screen screen, String translationKey) {
        for (GuiEventListener child : screen.children()) {
            if (child instanceof Button button
                && button.getMessage().getContents() instanceof TranslatableContents text
                && translationKey.equals(text.getKey())) {
                return button;
            }
        }
        return null;
    }

    private static void refreshActiveLocked(Minecraft mc, boolean marrowScreenOpen) {
        Screen screen = (!marrowScreenOpen && mc != null && mc.gui != null && mc.player != null)
            ? mc.gui.screen()
            : null;
        if (screen instanceof AbstractSignEditScreen signScreen) {
            SignMeta meta = SIGN_SCREENS.get(signScreen);
            if (meta == null || meta.sign() == null || meta.sign().isRemoved()) {
                clearActiveLocked();
                return;
            }
            if (activeEditorRef.get() != signScreen || activeKind != HudBridgeCodec.SCREEN_EDITOR_SIGN) {
                PENDING.clear();
                activeEditorRef = new WeakReference<>(signScreen);
                activeKind = HudBridgeCodec.SCREEN_EDITOR_SIGN;
                activeGen = ++nextGen;
                if (activeGen == 0L) {
                    activeGen = ++nextGen;
                }
            }
            BlockPos pos = meta.sign().getBlockPos();
            activeX = pos.getX();
            activeY = pos.getY();
            activeZ = pos.getZ();
            activeFront = meta.front();
            return;
        }
        if (screen instanceof BookEditScreen bookScreen) {
            if (activeEditorRef.get() != bookScreen || activeKind != HudBridgeCodec.SCREEN_EDITOR_BOOK) {
                PENDING.clear();
                activeEditorRef = new WeakReference<>(bookScreen);
                activeKind = HudBridgeCodec.SCREEN_EDITOR_BOOK;
                activeGen = ++nextGen;
                if (activeGen == 0L) {
                    activeGen = ++nextGen;
                }
                activeX = 0;
                activeY = 0;
                activeZ = 0;
                activeFront = false;
            }
            return;
        }
        if (activeKind != HudBridgeCodec.SCREEN_EDITOR_NONE || !PENDING.isEmpty()) {
            clearActiveLocked();
        }
    }

    private static void clearActiveLocked() {
        activeEditorRef = new WeakReference<>(null);
        activeKind = HudBridgeCodec.SCREEN_EDITOR_NONE;
        activeGen = 0L;
        activeX = 0;
        activeY = 0;
        activeZ = 0;
        activeFront = false;
        PENDING.clear();
    }

    private static void resetPublishedLocked() {
        lastPublishedKind = HudBridgeCodec.SCREEN_EDITOR_NONE;
        lastPublishedGen = 0L;
        lastPublishedX = 0;
        lastPublishedY = 0;
        lastPublishedZ = 0;
        lastPublishedFront = false;
    }
}
