package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure {@code java.base} wire codec, constants, and fair-play redaction helpers for F3 debug
 * screen sync upcalls ({@code SYNC_OP_DEBUG_*}), {@code MDK1} ({@link HostAbi#HOOK_DEBUG_KEY}),
 * {@code DebugOverlayState}, {@code MDE1} ({@code DEBUG_SCREEN_ENTRY} snapshots), {@code MDT1}
 * (lazy telemetry), and {@code MDG1} (targeted block/fluid/entity pick).
 *
 * <p>All multi-byte fields are little-endian. Mirrors {@code packages/sdk/debug_screen.blood}
 * and {@code packages/runtime/debug_screen_bridge.blood}.
 */
public final class DebugScreenCodec {
    private DebugScreenCodec() {}

    // ---- MDK1 (HOOK_DEBUG_KEY mailbox) ----

    /** Little-endian magic {@code "MDK1"} ({@code 0x314B444D}). */
    public static final int MDK1_MAGIC = 0x314B_444D;
    /** Exact byte size of {@code marrow.debug_key_region}. */
    public static final int DEBUG_KEY_MAILBOX_BYTES = 24;

    // ---- CFG_HOST_SYNC_CALL opcodes (reserved 200..299; canonical table in HostCallCodec) ----
    public static final int DEBUG_SYNC_OP_BASE = 200;
    public static final int DEBUG_SYNC_OP_END = 299;

    public static final int SYNC_OP_DEBUG_OVERLAY_STATE = 200;
    public static final int SYNC_OP_DEBUG_OVERLAY_CONTROL = 201;
    public static final int SYNC_OP_DEBUG_REGISTER_ENTRY = 202;
    public static final int SYNC_OP_DEBUG_SET_FACT = 203;
    public static final int SYNC_OP_DEBUG_CLEAR_ENTRY = 204;
    public static final int SYNC_OP_DEBUG_CLEAR_SLOT = 205;
    public static final int SYNC_OP_DEBUG_ENTRIES_SNAPSHOT = 206;
    public static final int SYNC_OP_DEBUG_TELEMETRY = 207;
    public static final int SYNC_OP_DEBUG_TARGET = 208;
    public static final int SYNC_OP_CLIENT_OPTION_INT_GET = 209;
    public static final int SYNC_OP_CLIENT_OPTION_INT_SET = 210;
    public static final int SYNC_OP_CLIPBOARD_GET = 211;
    public static final int SYNC_OP_CLIPBOARD_SET = 212;
    public static final int SYNC_OP_CHAT_INPUT_GET = 213;
    public static final int SYNC_OP_CHAT_INPUT_SET = 214;
    /** Client-only: replace or clear one mod slot's hidden vanilla F3 line prefixes (8 + len B -> 1 B bool). */
    public static final int SYNC_OP_DEBUG_HIDE_LINES = 215;
    /** Client-only: open vanilla {@code ChatScreen} (or update an open one) with pre-filled UTF-8 draft (0..768 B -> 1 B bool). */
    public static final int SYNC_OP_OPEN_CHAT = 216;
    /** Client-only: set or clear one mod slot's open-screen GUI-pixel offset (12 B -> 1 B bool). */
    public static final int SYNC_OP_SET_SCREEN_OFFSET = 217;

    /** Fixed request byte length for {@link #SYNC_OP_SET_SCREEN_OFFSET} ({@code owner_slot:u32, dx:f32, dy:f32}). */
    public static final int SCREEN_OFFSET_SYNC_BYTES = 12;
    /** Maximum valid mod slot count (exclusive) for {@link #SYNC_OP_SET_SCREEN_OFFSET}. */
    public static final int SCREEN_OFFSET_MAX_MOD_SLOTS = 1024;
    /** Maximum absolute per-slot and summed {@code Ui.set_screen_offset} delta in scaled GUI pixels. */
    public static final float SCREEN_OFFSET_MAX_PX = 4096.0f;
    /** Client-only: queue copying a retained session screenshot (by host-assigned {@code id: u32}) to the OS clipboard (4 B -> 1 B bool). */
    public static final int SYNC_OP_CLIPBOARD_SET_SCREENSHOT = 218;
    /** Exact request byte length for {@link #SYNC_OP_CLIPBOARD_SET_SCREENSHOT} ({@code id: u32}). */
    public static final int CLIPBOARD_SET_SCREENSHOT_REQ_BYTES = 4;
    /** Exact response byte length for {@link #SYNC_OP_CLIPBOARD_SET_SCREENSHOT} ({@code ok: u8}). */
    public static final int CLIPBOARD_SET_SCREENSHOT_RESP_BYTES = 1;
    /** Client-only read-only: read one line from {@code ChatComponent.getRecentChat()} (4 B -> 4 + len B). */
    public static final int SYNC_OP_CHAT_HISTORY_GET = 219;
    /** Client-only: append one line via {@code ChatComponent.addRecentChat} without sending (0..256 B -> 1 B bool). */
    public static final int SYNC_OP_CHAT_HISTORY_ADD = 220;
    /** Fixed request byte length for {@link #SYNC_OP_CHAT_HISTORY_GET} ({@code index:u32}). */
    public static final int CHAT_HISTORY_REQ_BYTES = 4;
    /** Fixed reply header byte length for {@link #SYNC_OP_CHAT_HISTORY_GET} ({@code total_len:i32}). */
    public static final int CHAT_HISTORY_REPLY_HDR_BYTES = 4;
    /** Maximum UTF-8 byte length returned by {@link #SYNC_OP_CHAT_HISTORY_GET}. */
    public static final int CHAT_HISTORY_MAX_BYTES = 768;
    /** Maximum entries retained by vanilla {@code ChatComponent.getRecentChat()}. */
    public static final int CHAT_HISTORY_MAX_ENTRIES = 100;
    /** Maximum UTF-8 byte length accepted by {@link #SYNC_OP_CHAT_HISTORY_ADD} (matches {@code CHAT_MAX_BYTES}). */
    public static final int CHAT_HISTORY_ADD_MAX_BYTES = 256;
    /** Client-only: insert UTF-8 text at the active chat/sign/book/anvil editor caret (1..256 B -> 1 B bool). */
    public static final int SYNC_OP_EDITOR_INSERT = 221;
    /** Maximum UTF-8 byte length accepted by {@link #SYNC_OP_EDITOR_INSERT}. */
    public static final int EDITOR_INSERT_MAX_BYTES = 256;
    /** Client-only: set or clear one mod slot's {@code ChatComponent} history line limit (8 B -> 1 B bool). */
    public static final int SYNC_OP_SET_CHAT_HISTORY_LIMIT = 222;
    /** Fixed request byte length for {@link #SYNC_OP_SET_CHAT_HISTORY_LIMIT} ({@code owner_slot:u32, lines:u32}). */
    public static final int CHAT_HISTORY_LIMIT_SYNC_BYTES = 8;
    /** Default vanilla {@code ChatComponent} history line limit. */
    public static final int CHAT_HISTORY_LIMIT_DEFAULT = 100;
    /** Minimum non-zero {@code Ui.set_chat_history_limit} value. */
    public static final int CHAT_HISTORY_LIMIT_MIN = 100;
    /** Maximum {@code Ui.set_chat_history_limit} value. */
    public static final int CHAT_HISTORY_LIMIT_MAX = 16_384;
    /** Maximum valid mod slot count (exclusive) for client chat policy sync ops. */
    public static final int CHAT_POLICY_MAX_MOD_SLOTS = 1024;
    /** Client-only: set or clear one mod slot's disconnect chat-keep flags (8 B -> 1 B bool). */
    public static final int SYNC_OP_SET_CHAT_KEEP = 223;
    /** Fixed request byte length for {@link #SYNC_OP_SET_CHAT_KEEP} ({@code owner_slot:u32, flags:u8, pad:u8[3]}). */
    public static final int CHAT_KEEP_SYNC_BYTES = 8;
    /** {@code Ui.set_chat_keep} flag: keep received/displayed messages on disconnect. */
    public static final int CHAT_KEEP_MESSAGES = 1;
    /** {@code Ui.set_chat_keep} flag: keep sent chat/command history ({@code recentChat}) on disconnect. */
    public static final int CHAT_KEEP_SENT = 1 << 1;
    /** Bitmask of all valid {@code Ui.set_chat_keep} flags ({@code 0x03}). */
    public static final int CHAT_KEEP_MASK = CHAT_KEEP_MESSAGES | CHAT_KEEP_SENT;
    /** Client-only: set or clear one mod slot's vanilla HUD heart-blink suppression (5 B -> 1 B bool). */
    public static final int SYNC_OP_SET_HEART_BLINK = 224;
    /** Fixed request byte length for {@link #SYNC_OP_SET_HEART_BLINK} ({@code owner_slot:u32, enabled:u8}). */
    public static final int HEART_BLINK_SYNC_BYTES = 5;
    /** Client-only: set or clear one mod slot's {@code ChatComponent} line fade-in and indicator flags (12 B -> 1 B bool). */
    public static final int SYNC_OP_SET_CHAT_LINE_STYLE = 225;
    /** Client-only read-only: query which contextual bar is shown above the hotbar (0 B -> 1 B {@code HUD_BAR_*}). */
    public static final int SYNC_OP_CONTEXTUAL_BAR = 226;
    /** Client-only: set or clear one mod slot's {@code before}/{@code after} decoration on a chat line (16..272 B -> 1 B bool). */
    public static final int SYNC_OP_CHAT_LINE_DECORATE = 227;
    /** Client-only: hide or unhide a {@code ChatComponent} line for one mod slot (13 B -> 1 B bool). */
    public static final int SYNC_OP_CHAT_LINE_HIDE = 228;
    /** Client-only: set or clear one mod slot's vanilla toast suppression mask (8 B -> 1 B bool). */
    public static final int SYNC_OP_SET_TOAST_SUPPRESS = 229;
    /** Client-only: hide a visible button on the open {@code TitleScreen} or {@code PauseScreen} (12 B -> 1 B bool). */
    public static final int SYNC_OP_SCREEN_BUTTON_HIDE = 230;
    /** Client-only: apply a canonical signed decimal seed to an empty retained {@code CreateWorldScreen} field (8 B -> 4 B u32). */
    public static final int SYNC_OP_SET_CREATE_WORLD_SEED = 231;
    /** Client-only read-only: sample one normalized SDL3 gamepad slot (4 B {@code slot:u32} -> 32 B snapshot). */
    public static final int SYNC_OP_GAMEPAD_STATE_GET = 232;
    /** Maximum supported gamepad slot count (exclusive, {@code 0..3}). */
    public static final int GAMEPAD_MAX_SLOTS = 4;
    /** Fixed request byte length for {@link #SYNC_OP_GAMEPAD_STATE_GET} ({@code slot:u32}). */
    public static final int GAMEPAD_STATE_REQ_BYTES = 4;
    /**
     * Fixed response byte length for {@link #SYNC_OP_GAMEPAD_STATE_GET} and
     * {@code OP_INPUT_GAMEPAD_STATE}: {@code connected:u8, pad:u8[3], buttons:u32,
     * left_x:f32, left_y:f32, right_x:f32, right_y:f32, left_trigger:f32, right_trigger:f32}.
     */
    public static final int GAMEPAD_STATE_WIRE_BYTES = 32;
    /** Number of SDL3 standard gamepad buttons mapped into {@code buttons} bits {@code 0..25}. */
    public static final int GAMEPAD_BUTTON_COUNT = 26;
    /** Bitmask of all valid {@code buttons} bits ({@code 0x03FF_FFFF}). */
    public static final int GAMEPAD_BUTTON_MASK = (1 << GAMEPAD_BUTTON_COUNT) - 1;
    /** Fixed request byte length for {@link #SYNC_OP_SET_CREATE_WORLD_SEED} ({@code seed:i64}). */
    public static final int SET_CREATE_WORLD_SEED_SYNC_BYTES = 8;
    /** {@code Ui.set_create_world_seed}: denied, unbound, off-thread, or seed field not initialized. */
    public static final int CREATE_WORLD_SEED_UNAVAILABLE = 0;
    /** {@code Ui.set_create_world_seed}: empty seed field populated via its normal responder. */
    public static final int CREATE_WORLD_SEED_APPLIED = 1;
    /** {@code Ui.set_create_world_seed}: seed field or {@code WorldCreationUiState} is already non-blank. */
    public static final int CREATE_WORLD_SEED_ALREADY_SET = 2;
    /** {@code Ui.set_create_world_seed}: active screen is not an owned direct-child screen over {@code CreateWorldScreen}. */
    public static final int CREATE_WORLD_SEED_WRONG_PARENT = 3;
    /** Fixed request byte length for {@link #SYNC_OP_SCREEN_BUTTON_HIDE} ({@code label_key_hash:u64, flags:u32}). */
    public static final int SCREEN_BUTTON_HIDE_SYNC_BYTES = 12;
    /** {@code Ui.screen_button_hide} flag: widen a surviving row sibling, re-center an icon row, or shift lower rows up. */
    public static final int SCREEN_BUTTON_CLOSE_GAP = 1 << 0;
    /** Bitmask of all valid {@code Ui.screen_button_hide} flags ({@code 0x01}). */
    public static final int SCREEN_BUTTON_FLAGS_MASK = SCREEN_BUTTON_CLOSE_GAP;
    /** Fixed request byte length for {@link #SYNC_OP_SET_TOAST_SUPPRESS} ({@code owner_slot:u32, mask:u32}). */
    public static final int TOAST_SUPPRESS_SYNC_BYTES = 8;
    /** {@code Ui.set_toast_suppress} bit: suppress {@code AdvancementToast}. */
    public static final int TOAST_ADVANCEMENT = 1 << 0;
    /** {@code Ui.set_toast_suppress} bit: suppress {@code RecipeToast}. */
    public static final int TOAST_RECIPE = 1 << 1;
    /** {@code Ui.set_toast_suppress} bit: suppress {@code TutorialToast}. */
    public static final int TOAST_TUTORIAL = 1 << 2;
    /** {@code Ui.set_toast_suppress} bit: suppress {@code NowPlayingToast}. */
    public static final int TOAST_NOW_PLAYING = 1 << 3;
    /** {@code Ui.set_toast_suppress} bit: suppress {@code FriendToast} and {@code SystemToastId.FRIEND_SYSTEM_NOTIFICATION}. */
    public static final int TOAST_FRIEND = 1 << 4;
    /** {@code Ui.set_toast_suppress} bit: suppress {@code SystemToastId.UNSECURE_SERVER_WARNING}. */
    public static final int TOAST_UNSECURE_SERVER = 1 << 5;
    /** Bitmask of all valid {@code Ui.set_toast_suppress} bits ({@code 0x3F}). */
    public static final int TOAST_SUPPRESS_VALID_MASK =
        TOAST_ADVANCEMENT | TOAST_RECIPE | TOAST_TUTORIAL | TOAST_NOW_PLAYING | TOAST_FRIEND | TOAST_UNSECURE_SERVER;
    /** Maximum UTF-8 byte length of each {@code before} or {@code after} affix in {@code Ui.chat_line_decorate}. */
    public static final int CHAT_LINE_DECOR_MAX_BYTES = 128;
    /** Maximum active {@code Ui.chat_line_decorate} (and separately {@code Ui.chat_line_hide}) entries per mod slot. */
    public static final int CHAT_LINE_EDIT_MAX_PER_SLOT = 1_024;
    /** Maximum active {@code Ui.chat_line_decorate} (and separately {@code Ui.chat_line_hide}) entries across all slots. */
    public static final int CHAT_LINE_EDIT_MAX_GLOBAL = 4_096;
    /** Fixed request header byte length for {@link #SYNC_OP_CHAT_LINE_DECORATE} ({@code slot:u32, seq:u64, before_len:u16, after_len:u16}). */
    public static final int CHAT_LINE_DECOR_SYNC_HDR_BYTES = 16;
    /** Maximum request byte length for {@link #SYNC_OP_CHAT_LINE_DECORATE}. */
    public static final int CHAT_LINE_DECOR_SYNC_MAX_BYTES = CHAT_LINE_DECOR_SYNC_HDR_BYTES + 2 * CHAT_LINE_DECOR_MAX_BYTES;
    /** Fixed request byte length for {@link #SYNC_OP_CHAT_LINE_HIDE} ({@code slot:u32, seq:u64, hidden:u8}). */
    public static final int CHAT_LINE_HIDE_SYNC_BYTES = 13;
    /** Fixed request byte length for {@link #SYNC_OP_SET_CHAT_LINE_STYLE} ({@code owner_slot:u32, fade_in_ms:u32, flags:u32}). */
    public static final int CHAT_LINE_STYLE_SYNC_BYTES = 12;
    /** Maximum fade-in duration in milliseconds accepted by {@code Ui.set_chat_line_style}. */
    public static final int CHAT_LINE_FADE_IN_MAX_MS = 2_000;
    /** {@code Ui.set_chat_line_style} flag: hide the {@code GuiMessageTag} colored indicator bar and icon. */
    public static final int CHAT_LINE_HIDE_INDICATOR = 1;
    /** Bitmask of all valid {@code Ui.set_chat_line_style} flags ({@code 0x01}). */
    public static final int CHAT_LINE_FLAGS_MASK = CHAT_LINE_HIDE_INDICATOR;

    /** Maximum non-empty prefixes one mod slot may register via {@code Ui.debug_hide_lines}. */
    public static final int DEBUG_HIDE_LINES_MAX_PER_SLOT = 128;
    /** Maximum UTF-8 byte length of one prefix line in {@code Ui.debug_hide_lines}. */
    public static final int DEBUG_HIDE_LINE_MAX_BYTES = 128;
    /** Maximum total UTF-8 byte length of a {@code Ui.debug_hide_lines} payload. */
    public static final int DEBUG_HIDE_LINES_MAX_TOTAL_BYTES = 4096;
    /** Maximum total active hidden-line prefixes across all mod slots concurrently. */
    public static final int DEBUG_HIDE_LINES_MAX_GLOBAL = 1024;
    /** Fixed request header byte length for {@link #SYNC_OP_DEBUG_HIDE_LINES} ({@code owner_slot:u32, len:u32}). */
    public static final int DEBUG_HIDE_LINES_SYNC_HDR_BYTES = 8;
    /** Maximum total request byte length for {@link #SYNC_OP_DEBUG_HIDE_LINES}. */
    public static final int DEBUG_HIDE_LINES_MAX_SYNC_REQ_BYTES =
        DEBUG_HIDE_LINES_SYNC_HDR_BYTES + DEBUG_HIDE_LINES_MAX_TOTAL_BYTES;

    private static final String[] EMPTY_PREFIXES = new String[0];

    /** Maximum UTF-8 byte length for {@code Ui.get_clipboard} and {@code Ui.set_clipboard_large} (2 MiB). */
    public static final int CLIPBOARD_LARGE_MAX_BYTES = 2_097_152;

    /** Returns {@code true} when {@code op} belongs to the client-only debug-screen/clipboard/chat-input sync range. */
    public static boolean isDebugSyncOp(int op) {
        return op >= SYNC_OP_DEBUG_OVERLAY_STATE && op <= SYNC_OP_GAMEPAD_STATE_GET;
    }

    /** Normalizes a signed 16-bit SDL3 gamepad stick axis ({@code -32768..32767}) into {@code [-1.0, 1.0]}. */
    public static float normalizeGamepadStick(short raw) {
        if (raw == 0) {
            return 0.0f;
        }
        return raw < 0 ? Math.max(-1.0f, raw / 32768.0f) : Math.min(1.0f, raw / 32767.0f);
    }

    /** Normalizes a signed 16-bit SDL3 gamepad trigger axis ({@code 0..32767}) into {@code [0.0, 1.0]}. */
    public static float normalizeGamepadTrigger(short raw) {
        if (raw <= 0) {
            return 0.0f;
        }
        return Math.min(1.0f, raw / 32767.0f);
    }

    /** Encodes a neutral disconnected 32-byte gamepad snapshot (all zero bytes), or {@code -1} if short. */
    public static int encodeGamepadDisconnected(byte[] out, int outCap) {
        if (out == null || outCap < GAMEPAD_STATE_WIRE_BYTES || out.length < GAMEPAD_STATE_WIRE_BYTES) {
            return -1;
        }
        java.util.Arrays.fill(out, 0, GAMEPAD_STATE_WIRE_BYTES, (byte) 0);
        return GAMEPAD_STATE_WIRE_BYTES;
    }

    /**
     * Encodes a normalized 32-byte gamepad snapshot in little-endian order, clamping non-finite
     * floats to {@code 0.0f}, sticks to {@code [-1.0, 1.0]}, triggers to {@code [0.0, 1.0]},
     * and masking {@code buttons} to {@link #GAMEPAD_BUTTON_MASK}. Disconnected snapshots emit
     * 32 zero bytes.
     */
    public static int encodeGamepadState(
        byte[] out,
        int outCap,
        boolean connected,
        int buttons,
        float leftX,
        float leftY,
        float rightX,
        float rightY,
        float leftTrigger,
        float rightTrigger
    ) {
        if (!connected) {
            return encodeGamepadDisconnected(out, outCap);
        }
        if (out == null || outCap < GAMEPAD_STATE_WIRE_BYTES || out.length < GAMEPAD_STATE_WIRE_BYTES) {
            return -1;
        }
        out[0] = 1;
        out[1] = 0;
        out[2] = 0;
        out[3] = 0;
        putLe32(out, 4, buttons & GAMEPAD_BUTTON_MASK);
        putLe32(out, 8, Float.floatToRawIntBits(clampGamepadAxis(leftX, -1.0f, 1.0f)));
        putLe32(out, 12, Float.floatToRawIntBits(clampGamepadAxis(leftY, -1.0f, 1.0f)));
        putLe32(out, 16, Float.floatToRawIntBits(clampGamepadAxis(rightX, -1.0f, 1.0f)));
        putLe32(out, 20, Float.floatToRawIntBits(clampGamepadAxis(rightY, -1.0f, 1.0f)));
        putLe32(out, 24, Float.floatToRawIntBits(clampGamepadAxis(leftTrigger, 0.0f, 1.0f)));
        putLe32(out, 28, Float.floatToRawIntBits(clampGamepadAxis(rightTrigger, 0.0f, 1.0f)));
        return GAMEPAD_STATE_WIRE_BYTES;
    }

    private static float clampGamepadAxis(float v, float lo, float hi) {
        if (!Float.isFinite(v) || v == 0.0f) {
            return 0.0f;
        }
        if (v < lo) {
            return lo;
        }
        if (v > hi) {
            return hi;
        }
        return v;
    }

    /**
     * Pure empty-only guard for {@link #SYNC_OP_SET_CREATE_WORLD_SEED} (#2212). Matches vanilla
     * {@code WorldOptions.parseSeed} ({@code String.trim().isEmpty()}): if either the live
     * {@code EditBox} text or {@code WorldCreationUiState.getSeed()} is non-blank, leaves it
     * untouched and returns {@link #CREATE_WORLD_SEED_ALREADY_SET}; otherwise invokes
     * {@code setter} with {@link Long#toString(long)} and returns {@link #CREATE_WORLD_SEED_APPLIED}.
     */
    public static int applyCreateWorldSeedIfEmpty(
        String boxValue,
        String stateSeed,
        long seed,
        java.util.function.Consumer<String> setter
    ) {
        if (setter == null) {
            return CREATE_WORLD_SEED_UNAVAILABLE;
        }
        if ((boxValue != null && !boxValue.trim().isEmpty())
            || (stateSeed != null && !stateSeed.trim().isEmpty())) {
            return CREATE_WORLD_SEED_ALREADY_SET;
        }
        setter.accept(Long.toString(seed));
        return CREATE_WORLD_SEED_APPLIED;
    }

    /**
     * Strictly decodes one {@code Ui.chat_line_decorate} affix ({@code 0..=128} valid UTF-8 bytes,
     * rejecting NUL, C0 controls including newlines, DEL, C1 controls {@code U+0080..=U+009F}, and
     * legacy section sign {@code U+00A7}). Returns {@code null} when invalid.
     */
    public static String decodeChatLineDecorAffix(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || len > CHAT_LINE_DECOR_MAX_BYTES || off + len > buf.length) {
            return null;
        }
        if (len == 0) {
            return "";
        }
        final String s;
        try {
            s = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(buf, off, len))
                .toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return null;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F || (c >= 0x80 && c <= 0x9F) || c == 0x00A7) {
                return null;
            }
        }
        return s;
    }

    /** Returns {@code true} when {@code flags} contains only bits inside {@link #SCREEN_BUTTON_FLAGS_MASK}. */
    public static boolean isValidScreenButtonFlags(int flags) {
        return (flags & ~SCREEN_BUTTON_FLAGS_MASK) == 0;
    }

    /**
     * Returns {@code true} when {@code key} is a protected {@code TitleScreen}/{@code PauseScreen}
     * translation key that {@code Ui.screen_button_hide} always refuses so no mod can lock a player
     * in or out of settings/mods.
     */
    public static boolean isProtectedScreenButtonKey(String key) {
        if (key == null || key.isEmpty() || key.startsWith("marrow.")) {
            return true;
        }
        return switch (key) {
            case "menu.quit",
                 "menu.returnToGame",
                 "menu.returnToMenu",
                 "menu.disconnect",
                 "menu.savingLevel",
                 "menu.options",
                 "menu.mods",
                 "title.credits" -> true;
            default -> false;
        };
    }

    /**
     * Pure geometry step for {@code SCREEN_BUTTON_CLOSE_GAP} (testable on the 18-JAR compile-only CP).
     * <ul>
     *   <li>If the hidden button is non-icon ({@code w > 24}) in the main column ({@code center +/- 110})
     *       and shares {@code (y, h)} with one or more non-icon siblings in the main column, widens the
     *       single (or nearest adjacent) sibling to span the combined range.</li>
     *   <li>If the hidden button is icon-only ({@code <= 24x24}) in the main column and shares {@code (y, h)}
     *       only with other icon-only siblings in the main column, re-centers the surviving icons with a
     *       {@code 4} px gap around the original row center.</li>
     *   <li>Otherwise, if no visible sibling remains at {@code (y, h)} in the main column, shifts every
     *       non-pinned widget strictly below {@code ty} upward by {@code th + 4}.</li>
     * </ul>
     */
    public static void applyScreenButtonCloseGap(
        int[] xs, int[] ys, int[] ws, int[] hs, boolean[] pinned,
        int tx, int ty, int tw, int th, int screenWidth
    ) {
        int colL = screenWidth / 2 - 110;
        int colR = screenWidth / 2 + 110;
        boolean tgtIcon = tw <= 24 && th <= 24;
        boolean tgtInCol = tx >= colL && tx + tw <= colR;
        int n = xs.length;
        int nonIconCnt = 0;
        int nearestNonIcon = -1;
        int nearestDist = Integer.MAX_VALUE;
        int iconCnt = 0;
        for (int i = 0; i < n; i++) {
            if (pinned[i] || ys[i] != ty || hs[i] != th || xs[i] < colL || xs[i] + ws[i] > colR) {
                continue;
            }
            if (ws[i] <= 24 && hs[i] <= 24) {
                iconCnt++;
            } else {
                nonIconCnt++;
                int dist = xs[i] >= tx + tw ? xs[i] - (tx + tw) : (tx >= xs[i] + ws[i] ? tx - (xs[i] + ws[i]) : 0);
                if (dist < nearestDist) {
                    nearestDist = dist;
                    nearestNonIcon = i;
                }
            }
        }
        if (!tgtIcon && tgtInCol && nonIconCnt >= 1 && nearestNonIcon >= 0) {
            int minX = Math.min(tx, xs[nearestNonIcon]);
            int maxR = Math.max(tx + tw, xs[nearestNonIcon] + ws[nearestNonIcon]);
            xs[nearestNonIcon] = minX;
            ws[nearestNonIcon] = maxR - minX;
            return;
        }
        if (tgtIcon && tgtInCol && nonIconCnt == 0 && iconCnt >= 1) {
            int[] row = new int[iconCnt];
            int k = 0;
            int minX = tx;
            int maxR = tx + tw;
            int totalW = 0;
            for (int i = 0; i < n; i++) {
                if (!pinned[i] && ys[i] == ty && hs[i] == th && xs[i] >= colL && xs[i] + ws[i] <= colR
                    && ws[i] <= 24 && hs[i] <= 24) {
                    row[k++] = i;
                    minX = Math.min(minX, xs[i]);
                    maxR = Math.max(maxR, xs[i] + ws[i]);
                    totalW += ws[i];
                }
            }
            // Insertion sort by x.
            for (int a = 1; a < k; a++) {
                int cur = row[a];
                int b = a - 1;
                while (b >= 0 && xs[row[b]] > xs[cur]) {
                    row[b + 1] = row[b];
                    b--;
                }
                row[b + 1] = cur;
            }
            int span = totalW + (k - 1) * 4;
            int center = (minX + maxR) / 2;
            int curX = center - span / 2;
            for (int a = 0; a < k; a++) {
                xs[row[a]] = curX;
                curX += ws[row[a]] + 4;
            }
            return;
        }
        if (nonIconCnt == 0 && iconCnt == 0) {
            int shift = th + 4;
            for (int i = 0; i < n; i++) {
                if (!pinned[i] && ys[i] > ty) {
                    ys[i] -= shift;
                }
            }
        }
    }

    /** Returns {@code true} when {@code mask} contains only bits inside {@link #TOAST_SUPPRESS_VALID_MASK}. */
    public static boolean isValidToastSuppressMask(int mask) {
        return (mask & ~TOAST_SUPPRESS_VALID_MASK) == 0;
    }

    /** Returns {@code true} when {@code fadeInMs} is in {@code 0..=2000} and {@code flags} has only bits in {@link #CHAT_LINE_FLAGS_MASK}. */
    public static boolean isValidChatLineStyle(int fadeInMs, int flags) {
        return fadeInMs >= 0 && fadeInMs <= CHAT_LINE_FADE_IN_MAX_MS && (flags & ~CHAT_LINE_FLAGS_MASK) == 0;
    }

    /** Returns {@code true} when {@code flags} has only bits inside {@link #CHAT_KEEP_MASK}. */
    public static boolean isValidChatKeepFlags(int flags) {
        return (flags & ~CHAT_KEEP_MASK) == 0;
    }

    /** Returns {@code true} when {@code lines} is {@code 0} (clear) or in {@code [100, 16384]}. */
    public static boolean isValidChatHistoryLimit(int lines) {
        return lines == 0 || (lines >= CHAT_HISTORY_LIMIT_MIN && lines <= CHAT_HISTORY_LIMIT_MAX);
    }

    /**
     * Encodes one {@link #SYNC_OP_CHAT_HISTORY_GET} reply ({@code total_len:i32} LE + UTF-8 bytes)
     * from an oldest-first {@code ChatComponent.getRecentChat()} list, where {@code index == 0} is
     * the newest entry. Writes {@code -1} (4 B) when absent or out of range; never splits a UTF-8
     * code point and clamps {@code total_len} to {@link #CHAT_HISTORY_MAX_BYTES}.
     */
    public static int encodeChatHistoryReply(java.util.List<String> recent, long index, byte[] out, int outCap) {
        if (out == null || outCap < CHAT_HISTORY_REPLY_HDR_BYTES || out.length < CHAT_HISTORY_REPLY_HDR_BYTES) {
            return -1;
        }
        int cap = Math.min(outCap, out.length);
        if (recent == null || index < 0L || index >= recent.size()) {
            PlayerOpsCodec.putLe32(out, 0, -1);
            return CHAT_HISTORY_REPLY_HDR_BYTES;
        }
        String line = recent.get(recent.size() - 1 - (int) index);
        if (line == null) {
            PlayerOpsCodec.putLe32(out, 0, -1);
            return CHAT_HISTORY_REPLY_HDR_BYTES;
        }
        byte[] raw = line.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int total = raw.length <= CHAT_HISTORY_MAX_BYTES
            ? raw.length
            : HudBridgeCodec.utf8TruncateLen(raw, CHAT_HISTORY_MAX_BYTES);
        int fit = Math.min(total, cap - CHAT_HISTORY_REPLY_HDR_BYTES);
        int copied = fit == raw.length ? fit : HudBridgeCodec.utf8TruncateLen(raw, fit);
        PlayerOpsCodec.putLe32(out, 0, total);
        if (copied > 0) {
            System.arraycopy(raw, 0, out, CHAT_HISTORY_REPLY_HDR_BYTES, copied);
        }
        return CHAT_HISTORY_REPLY_HDR_BYTES + copied;
    }

    /**
     * Strictly decodes and validates a {@link #SYNC_OP_CHAT_HISTORY_ADD} UTF-8 line using the exact
     * same rules as {@code marrow.chat_sendable} ({@code 1..=256} valid UTF-8 bytes, not only
     * spaces, not a bare {@code /}, no ASCII control byte, DEL, or section sign {@code U+00A7}).
     */
    public static String decodeChatHistoryAddLine(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len <= 0 || len > CHAT_HISTORY_ADD_MAX_BYTES || off > buf.length - len) {
            return null;
        }
        int words = 0;
        int slashes = 0;
        for (int i = 0; i < len; i++) {
            int c = buf[off + i] & 0xFF;
            if (c < 0x20 || c == 0x7F || (c == 0xC2 && i + 1 < len && (buf[off + i + 1] & 0xFF) == 0xA7)) {
                return null;
            }
            if (c != ' ') {
                if (words == 0 && c == '/') {
                    slashes = 1;
                }
                words++;
            }
        }
        if (words <= slashes) {
            return null;
        }
        return HudBridgeCodec.decodeChatInputText(buf, off, len);
    }

    /**
     * Strictly decodes and validates a {@link #SYNC_OP_EDITOR_INSERT} UTF-8 payload
     * ({@code 1..=256} valid UTF-8 bytes, no NUL, no ASCII control bytes except {@code '\n'} when
     * {@code allowNewline} is {@code true} up to {@link HudBridgeCodec#BOOK_PAGE_MAX_LINES} lines,
     * no DEL, no section sign {@code U+00A7}, and no unpaired surrogates).
     */
    public static String decodeEditorInsertText(byte[] buf, int off, int len, boolean allowNewline) {
        if (buf == null || off < 0 || len <= 0 || len > EDITOR_INSERT_MAX_BYTES || off > buf.length - len) {
            return null;
        }
        int lines = 1;
        for (int i = 0; i < len; i++) {
            int c = buf[off + i] & 0xFF;
            if (c == 0x0A) {
                if (!allowNewline || ++lines > HudBridgeCodec.BOOK_PAGE_MAX_LINES) {
                    return null;
                }
            } else if (c < 0x20 || c == 0x7F
                || (c == 0xC2 && i + 1 < len && (buf[off + i + 1] & 0xFF) == 0xA7)) {
                return null;
            }
        }
        final String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buf, off, len))
                .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
        if (decoded.isEmpty() || HudBridgeCodec.hasUnpairedSurrogate(decoded)) {
            return null;
        }
        return decoded;
    }

    /** Clamps a finite {@code Ui.set_screen_offset} component to {@code [-4096, 4096]} and folds {@code -0.0f} to {@code +0.0f}. */
    public static float clampScreenOffset(float px) {
        if (!Float.isFinite(px) || px == 0.0f) {
            return 0.0f;
        }
        if (px <= -SCREEN_OFFSET_MAX_PX) {
            return -SCREEN_OFFSET_MAX_PX;
        }
        if (px >= SCREEN_OFFSET_MAX_PX) {
            return SCREEN_OFFSET_MAX_PX;
        }
        return px;
    }

    /** Clamps a summed {@code double} screen-offset component to {@code [-4096, 4096]} and folds {@code -0.0f} to {@code +0.0f}. */
    public static float clampScreenOffsetSum(double px) {
        if (!Double.isFinite(px) || px == 0.0) {
            return 0.0f;
        }
        if (px <= -SCREEN_OFFSET_MAX_PX) {
            return -SCREEN_OFFSET_MAX_PX;
        }
        if (px >= SCREEN_OFFSET_MAX_PX) {
            return SCREEN_OFFSET_MAX_PX;
        }
        float f = (float) px;
        return f == 0.0f ? 0.0f : f;
    }

    /**
     * Strictly parses a {@code Ui.debug_hide_lines} UTF-8 byte slice into deduplicated non-empty
     * prefixes, returning {@code null} when over-cap, invalid UTF-8, or containing NUL/ISO control
     * characters. An empty slice (or only blank lines) returns an empty array.
     */
    public static String[] parseHideLinePrefixes(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || len > DEBUG_HIDE_LINES_MAX_TOTAL_BYTES || off > buf.length - len) {
            return null;
        }
        if (len == 0) {
            return EMPTY_PREFIXES;
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buf, off, len));
        } catch (CharacterCodingException e) {
            return null;
        }
        ArrayList<String> out = new ArrayList<>();
        int nonEmpty = 0;
        int limit = off + len;
        int start = off;
        for (int i = off; i <= limit; i++) {
            if (i == limit || buf[i] == (byte) '\n') {
                int end = (i > start && buf[i - 1] == (byte) '\r') ? i - 1 : i;
                int lineLen = end - start;
                if (lineLen > 0) {
                    if (lineLen > DEBUG_HIDE_LINE_MAX_BYTES) {
                        return null;
                    }
                    int pipe = -1;
                    for (int j = start; j < end; j++) {
                        int b = buf[j] & 0xFF;
                        if (b < 0x20 || b == 0x7F) {
                            return null;
                        }
                        if (b == 0xC2 && j + 1 < end) {
                            int b2 = buf[j + 1] & 0xFF;
                            if (b2 >= 0x80 && b2 <= 0x9F) {
                                return null;
                            }
                        }
                        if (b == '|' && pipe < 0) {
                            pipe = j;
                        }
                    }
                    if (pipe >= 0 && !isValidEntryId(buf, start, pipe - start)) {
                        return null;
                    }
                    nonEmpty++;
                    if (nonEmpty > DEBUG_HIDE_LINES_MAX_PER_SLOT) {
                        return null;
                    }
                    String s = new String(buf, start, lineLen, StandardCharsets.UTF_8);
                    if (!out.contains(s)) {
                        out.add(s);
                    }
                }
                start = i + 1;
            }
        }
        return out.isEmpty() ? EMPTY_PREFIXES : out.toArray(EMPTY_PREFIXES);
    }

    /**
     * Returns {@code true} when {@code buf[off..off+len)} is a strict lowercase Minecraft
     * {@code ns:path} identifier ({@code ns} in {@code [a-z0-9._-]+}, {@code path} in
     * {@code [a-z0-9._/-]+}, exactly one {@code :}).
     */
    public static boolean isValidEntryId(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 3 || off > buf.length - len) {
            return false;
        }
        int colon = -1;
        int end = off + len;
        for (int i = off; i < end; i++) {
            int b = buf[i] & 0xFF;
            if (b == ':') {
                if (colon >= 0) {
                    return false;
                }
                colon = i;
            } else {
                boolean isNs = (b >= 'a' && b <= 'z')
                    || (b >= '0' && b <= '9')
                    || b == '_' || b == '-' || b == '.';
                boolean ok = colon >= 0 ? (isNs || b == '/') : isNs;
                if (!ok) {
                    return false;
                }
            }
        }
        return colon > off && colon + 1 < end;
    }

    // ---- DebugOverlayState (32 B) & control bits ----

    public static final int OVERLAY_STATE_BYTES = 32;
    public static final int STATE_OVERLAY_VISIBLE = 1;
    public static final int STATE_SHOW_DEBUG_SCREEN = 1 << 1;
    public static final int STATE_REDUCED_DEBUG_INFO = 1 << 2;
    public static final int STATE_PROFILER_CHART = 1 << 3;
    public static final int STATE_FPS_CHARTS = 1 << 4;
    public static final int STATE_NETWORK_CHARTS = 1 << 5;
    public static final int STATE_LIGHTMAP_TEXTURE = 1 << 6;
    public static final int STATE_HUD_HIDDEN = 1 << 7;
    public static final int STATE_CHAT_OPEN = 1 << 8;
    public static final int STATE_OVERLAY_OPEN = 1 << 9;
    public static final int STATE_IN_LEVEL = 1 << 10;
    public static final int STATE_LOCAL_SERVER = 1 << 11;
    public static final int STATE_GAME_LOAD_FINISHED = 1 << 12;

    public static final int CTRL_OVERLAY_VISIBLE = 1;
    public static final int CTRL_PROFILER_CHART = 1 << 1;
    public static final int CTRL_FPS_CHARTS = 1 << 2;
    public static final int CTRL_NETWORK_CHARTS = 1 << 3;
    public static final int CTRL_MASK = 0x0F;

    // ---- DEBUG_SCREEN_ENTRY registration & MDE1 ----

    public static final int ENTRY_FLAG_DEFAULT_IN_OVERLAY = 1;
    public static final int ENTRY_FLAG_ALLOW_REDUCED = 1 << 1;
    public static final int ENTRY_FLAG_PREFER_LEFT = 1 << 2;
    public static final int ENTRY_FLAG_PREFER_RIGHT = 1 << 3;
    public static final int ENTRY_FLAG_MASK = 0x0F;

    public static final int ENTRY_MAX_ID_BYTES = 128;
    public static final int ENTRY_MAX_TITLE_BYTES = 128;
    public static final int FACT_MAX_LABEL_BYTES = 128;
    public static final int FACT_MAX_VALUE_BYTES = 256;
    public static final int ENTRY_MAX_FACTS = 16;
    public static final int ENTRY_MAX_COUNT = 64;

    public static final int MDE1_MAGIC = 0x3145_444D;
    public static final int MDE1_VERSION = 1;
    public static final int MDE1_MAX_BYTES = 16_384;
    public static final int MDE1_HDR_REDUCED_DEBUG = 1;
    public static final int MDE1_HDR_TRUNCATED = 1 << 1;

    public static final int SIDE_LEFT = 0;
    public static final int SIDE_RIGHT = 1;
    public static final int SIDE_AUTO = 2;

    public static final int REC_ALLOWED_IN_REDUCED = 1;
    public static final int REC_IS_VANILLA = 1 << 1;
    public static final int REC_PRIORITY = 1 << 2;

    // ---- MDT1 telemetry ----

    public static final int MDT1_MAGIC = 0x3154_444D;
    public static final int MDT1_VERSION = 1;
    public static final int MDT1_FIXED_BYTES = 376;
    public static final int MDT1_STRING_COUNT = 15;
    public static final int MDT1_MAX_BYTES = 16_384;
    public static final int MDT1_MAX_STR_BYTES = 1024;

    public static final int MDT1_REDUCED_DEBUG = 1;
    public static final int MDT1_IN_LEVEL = 1 << 1;
    public static final int MDT1_HAS_CAMERA = 1 << 2;
    public static final int MDT1_HAS_VEHICLE = 1 << 3;
    public static final int MDT1_HAS_INTEGRATED_SERVER = 1 << 4;
    public static final int MDT1_HAS_CONNECTION = 1 << 5;
    public static final int MDT1_VSYNC = 1 << 6;
    public static final int MDT1_SMART_CULL = 1 << 7;
    public static final int MDT1_TICK_FROZEN = 1 << 8;
    public static final int MDT1_TICK_STEPPING = 1 << 9;
    public static final int MDT1_TICK_SPRINTING = 1 << 10;
    public static final int MDT1_CHUNK_EMPTY = 1 << 11;
    public static final int MDT1_HAS_SERVER_CHUNK = 1 << 12;
    public static final int MDT1_HAS_LOCAL_DIFFICULTY = 1 << 13;
    public static final int MDT1_HAS_SPAWN_STATE = 1 << 14;
    public static final int MDT1_HAS_SOUND_CHANNELS = 1 << 15;
    public static final int MDT1_WORLD_REDACTED = 1 << 16;
    public static final int MDT1_INSIDE_BUILD_HEIGHT = 1 << 17;

    public static final int SLIME_UNKNOWN = 0;
    public static final int SLIME_NO = 1;
    public static final int SLIME_YES = 2;

    // ---- MDG1 target pick ----

    public static final int MDG1_MAGIC = 0x3147_444D;
    public static final int MDG1_VERSION = 1;
    public static final int MDG1_MAX_BYTES = 8_192;
    public static final float TARGET_MAX_DIST = 64.0f;
    public static final int MDG1_HAS_BLOCK = 1;
    public static final int MDG1_HAS_FLUID = 1 << 1;
    public static final int MDG1_HAS_ENTITY = 1 << 2;
    public static final int MDG1_TRUNCATED = 1 << 3;

    public static final int PROP_OTHER = 0;
    public static final int PROP_FALSE = 1;
    public static final int PROP_TRUE = 2;

    // ---- Bounded client integer options ----

    public static final int OPT_RENDER_DISTANCE = 1;
    public static final int OPT_SIMULATION_DISTANCE = 2;
    public static final int OPT_PARTICLES = 3;
    public static final int OPT_BIOME_BLEND_RADIUS = 4;
    /** Read-only {@code Options.hideLightningFlash()} ({@code 0} = off, {@code 1} = on). */
    public static final int OPT_HIDE_LIGHTNING_FLASHES = 5;
    /** Read-only {@code Options.weatherRadius()} ({@code 3..=10}, default {@code 10}). */
    public static final int OPT_WEATHER_RADIUS = 6;

    /** Returns {@code true} when {@code optId} is a supported {@code OPT_*} client integer option. */
    public static boolean isKnownClientOption(int optId) {
        return optId >= OPT_RENDER_DISTANCE && optId <= OPT_WEATHER_RADIUS;
    }

    /**
     * Returns {@code true} when {@code optId} may be modified via
     * {@link #SYNC_OP_CLIENT_OPTION_INT_SET}. Read-only accessibility options such as
     * {@link #OPT_HIDE_LIGHTNING_FLASHES} always return {@code false}.
     */
    public static boolean isWritableClientOption(int optId) {
        return optId == OPT_RENDER_DISTANCE
            || optId == OPT_SIMULATION_DISTANCE
            || optId == OPT_PARTICLES
            || optId == OPT_BIOME_BLEND_RADIUS;
    }

    /** Returns {@code true} when {@code flags} is a valid {@code ENTRY_FLAG_*} combination. */
    public static boolean isValidEntryFlags(int flags) {
        if ((flags & ~ENTRY_FLAG_MASK) != 0) {
            return false;
        }
        int both = ENTRY_FLAG_PREFER_LEFT | ENTRY_FLAG_PREFER_RIGHT;
        return (flags & both) != both;
    }

    /** Encodes a 24-byte {@code MDK1} mailbox record into {@code dst}. */
    public static boolean encodeDebugKeyMailbox(byte[] dst, int key, int scancode, int mods) {
        if (dst == null || dst.length < DEBUG_KEY_MAILBOX_BYTES || key < 0) {
            return false;
        }
        Arrays.fill(dst, 0, DEBUG_KEY_MAILBOX_BYTES, (byte) 0);
        putLe32(dst, 0, MDK1_MAGIC);
        putLe32(dst, 4, 0);
        putLe32(dst, 8, key);
        putLe32(dst, 12, scancode);
        dst[16] = (byte) (mods & 0xFF);
        dst[17] = 0;
        return true;
    }

    /** Encodes a 32-byte {@code DebugOverlayState} into {@code out[0..32)}. */
    public static int encodeOverlayState(
        byte[] out,
        int outCap,
        int flags,
        int guiScale,
        int debugGuiScale,
        int debugWidth,
        int debugHeight,
        int windowW,
        int windowH,
        int resetSeq
    ) {
        if (out == null || outCap < OVERLAY_STATE_BYTES || out.length < OVERLAY_STATE_BYTES) {
            return -1;
        }
        putLe32(out, 0, flags);
        putLe32(out, 4, Math.max(1, guiScale));
        putLe32(out, 8, Math.max(1, debugGuiScale));
        putLe32(out, 12, Math.max(0, debugWidth));
        putLe32(out, 16, Math.max(0, debugHeight));
        putLe32(out, 20, Math.max(0, windowW));
        putLe32(out, 24, Math.max(0, windowH));
        putLe32(out, 28, resetSeq);
        return OVERLAY_STATE_BYTES;
    }

    /**
     * Parses Minecraft {@code 26.4.1}'s {@code Library.getChannelDebugString} text
     * ({@code "<u1>/<m1> static + <u2>/<m2> streaming"}) into {@code out4 = [u1, m1, u2, m2]}.
     */
    public static boolean parseSoundChannels(String text, int[] out4) {
        if (text == null || out4 == null || out4.length < 4) {
            return false;
        }
        int s1 = text.indexOf('/');
        if (s1 <= 0) return false;
        int stIdx = text.indexOf("static", s1 + 1);
        if (stIdx < 0) return false;
        int plus = text.indexOf('+', stIdx);
        if (plus < 0) return false;
        int s2 = text.indexOf('/', plus + 1);
        if (s2 < 0) return false;
        int srIdx = text.indexOf("streaming", s2 + 1);
        if (srIdx < 0) return false;
        try {
            int u1 = Integer.parseInt(text.substring(0, s1).trim());
            int m1 = Integer.parseInt(text.substring(s1 + 1, stIdx).trim());
            int u2 = Integer.parseInt(text.substring(plus + 1, s2).trim());
            int m2 = Integer.parseInt(text.substring(s2 + 1, srIdx).trim());
            if (u1 < 0 || m1 < 0 || u2 < 0 || m2 < 0) return false;
            out4[0] = u1;
            out4[1] = m1;
            out4[2] = u2;
            out4[3] = m2;
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /** Mutable telemetry record serialized into {@code MDT1}. */
    public static final class Telemetry {
        public int flags;
        public int fps;
        public int fpsLimit;
        public int unlimitedFpsCutoff = 260;
        public int biomeBlendRadius;
        public int cloudStatus;
        public int graphicsPresetOrd;
        public int slimeChunk;
        public double lastViewDistance;
        public float avgSentPackets;
        public float avgRecvPackets;
        public float serverTickMs;
        public float tickRate = 20.0f;
        public double camX;
        public double camY;
        public double camZ;
        public double vehX;
        public double vehY;
        public double vehZ;
        public float camYaw;
        public float camPitch;
        public int chunkRelX;
        public int chunkRelY;
        public int chunkRelZ;
        public int viewAreaSize;
        public int renderedSections;
        public int compileQueueSize;
        public int freeBufferCount;
        public int clientChunksMax;
        public int clientChunksLoaded;
        public int serverChunksLoaded;
        public int forceloadedChunks;
        public int spawnableChunks;
        public int rawBrightness;
        public int clientSkyLight;
        public int clientBlockLight;
        public int serverSkyLight;
        public int serverBlockLight;
        public int clientHeightmapMask;
        public int serverHeightmapMask;
        public final int[] clientHeightmaps = new int[6];
        public final int[] serverHeightmaps = new int[6];
        public float localDifficulty;
        public float clampedDifficulty;
        public long overworldClockTime;
        public int renderedEntities;
        public int totalEntities;
        public final int[] mobCounts = new int[8];
        public int soundStaticUsed;
        public int soundStaticMax;
        public int soundStreamUsed;
        public int soundStreamMax;
        public float mood;
        public long memMax;
        public long memTotal;
        public long memFree;
        public long gcCount;
        public long allocRateBps;
        public int windowW;
        public int windowH;
        public double gpuUtilPct;
        public int clockYear;
        public int clockMonth;
        public int clockDay;
        public int clockHour;
        public int clockMinute;
        public int clockSecond;
        public int clockDayOfWeek;
        public int clockMillis;
        public String mcVersion = "";
        public String launchedVersion = "";
        public String clientBrand = "";
        public String graphicsPreset = "";
        public String postEffects = "";
        public String serverBrand = "";
        public String dimensionId = "";
        public String biomeId = "";
        public String particles = "";
        public String javaVersion = "";
        public String cpuInfo = "";
        public String gpuVendor = "";
        public String gpuName = "";
        public String graphicsApi = "";
        public String gpuDriver = "";

        /**
         * Enforces strict fair-play {@code reducedDebugInfo} redaction in place, preserving only
         * {@code chunkRelX/Y/Z} ({@code bx & 15, by & 15, bz & 15}) and non-sensitive stats.
         */
        public void redactForReducedInfo() {
            flags |= MDT1_REDUCED_DEBUG;
            flags &= ~(MDT1_HAS_VEHICLE | MDT1_SMART_CULL | MDT1_CHUNK_EMPTY
                | MDT1_HAS_SERVER_CHUNK | MDT1_HAS_LOCAL_DIFFICULTY
                | MDT1_HAS_SPAWN_STATE | MDT1_HAS_SOUND_CHANNELS | MDT1_INSIDE_BUILD_HEIGHT);
            camX = 0.0d;
            camY = 0.0d;
            camZ = 0.0d;
            vehX = 0.0d;
            vehY = 0.0d;
            vehZ = 0.0d;
            camYaw = 0.0f;
            camPitch = 0.0f;
            chunkRelX &= 15;
            chunkRelY &= 15;
            chunkRelZ &= 15;
            cloudStatus = 0;
            graphicsPresetOrd = 0;
            slimeChunk = SLIME_UNKNOWN;
            clientChunksMax = 0;
            clientChunksLoaded = 0;
            serverChunksLoaded = 0;
            forceloadedChunks = 0;
            spawnableChunks = 0;
            rawBrightness = 0;
            clientSkyLight = 0;
            clientBlockLight = 0;
            serverSkyLight = 0;
            serverBlockLight = 0;
            clientHeightmapMask = 0;
            serverHeightmapMask = 0;
            Arrays.fill(clientHeightmaps, 0);
            Arrays.fill(serverHeightmaps, 0);
            localDifficulty = 0.0f;
            clampedDifficulty = 0.0f;
            overworldClockTime = 0L;
            Arrays.fill(mobCounts, 0);
            soundStaticUsed = 0;
            soundStaticMax = 0;
            soundStreamUsed = 0;
            soundStreamMax = 0;
            mood = 0.0f;
            graphicsPreset = "";
            postEffects = "";
            dimensionId = "";
            biomeId = "";
        }

        /**
         * Redacts world/camera/location/entity fields when the caller holds {@code CAP_HUD}
         * without {@code CAP_WORLD_READ}.
         */
        public void redactWithoutWorldRead() {
            flags |= MDT1_WORLD_REDACTED;
            flags &= ~(MDT1_HAS_CAMERA | MDT1_HAS_VEHICLE | MDT1_CHUNK_EMPTY
                | MDT1_HAS_SERVER_CHUNK | MDT1_HAS_LOCAL_DIFFICULTY
                | MDT1_HAS_SPAWN_STATE | MDT1_INSIDE_BUILD_HEIGHT);
            camX = 0.0d;
            camY = 0.0d;
            camZ = 0.0d;
            vehX = 0.0d;
            vehY = 0.0d;
            vehZ = 0.0d;
            camYaw = 0.0f;
            camPitch = 0.0f;
            chunkRelX = 0;
            chunkRelY = 0;
            chunkRelZ = 0;
            slimeChunk = SLIME_UNKNOWN;
            clientChunksMax = 0;
            clientChunksLoaded = 0;
            serverChunksLoaded = 0;
            forceloadedChunks = 0;
            spawnableChunks = 0;
            rawBrightness = 0;
            clientSkyLight = 0;
            clientBlockLight = 0;
            serverSkyLight = 0;
            serverBlockLight = 0;
            clientHeightmapMask = 0;
            serverHeightmapMask = 0;
            Arrays.fill(clientHeightmaps, 0);
            Arrays.fill(serverHeightmaps, 0);
            localDifficulty = 0.0f;
            clampedDifficulty = 0.0f;
            overworldClockTime = 0L;
            renderedEntities = 0;
            totalEntities = 0;
            Arrays.fill(mobCounts, 0);
            mood = 0.0f;
            dimensionId = "";
            biomeId = "";
        }
    }

    /** Encodes {@code t} into {@code out[0..outCap)}, applying redaction when requested. */
    public static int encodeTelemetry(Telemetry t, boolean reducedDebug, boolean hasWorldRead, byte[] out, int outCap) {
        if (t == null || out == null || outCap < MDT1_FIXED_BYTES + MDT1_STRING_COUNT * 2) {
            return -1;
        }
        int cap = Math.min(Math.min(outCap, out.length), MDT1_MAX_BYTES);
        if (reducedDebug) {
            t.redactForReducedInfo();
        }
        if (!hasWorldRead) {
            t.redactWithoutWorldRead();
        }
        Arrays.fill(out, 0, MDT1_FIXED_BYTES, (byte) 0);
        putLe32(out, 0, MDT1_MAGIC);
        putLe16(out, 4, MDT1_VERSION);
        putLe16(out, 6, MDT1_FIXED_BYTES);
        putLe32(out, 8, t.flags);
        putLe32(out, 12, t.fps);
        putLe32(out, 16, t.fpsLimit);
        putLe32(out, 20, t.unlimitedFpsCutoff);
        putLe32(out, 24, t.biomeBlendRadius);
        out[28] = (byte) (t.cloudStatus & 0xFF);
        out[29] = (byte) (t.graphicsPresetOrd & 0xFF);
        out[30] = (byte) (t.slimeChunk & 0xFF);
        out[31] = (byte) MDT1_STRING_COUNT;
        putF64(out, 32, t.lastViewDistance);
        putF32(out, 40, t.avgSentPackets);
        putF32(out, 44, t.avgRecvPackets);
        putF32(out, 48, t.serverTickMs);
        putF32(out, 52, t.tickRate);
        putF64(out, 56, t.camX);
        putF64(out, 64, t.camY);
        putF64(out, 72, t.camZ);
        putF64(out, 80, t.vehX);
        putF64(out, 88, t.vehY);
        putF64(out, 96, t.vehZ);
        putF32(out, 104, t.camYaw);
        putF32(out, 108, t.camPitch);
        out[112] = (byte) (t.chunkRelX & 15);
        out[113] = (byte) (t.chunkRelY & 15);
        out[114] = (byte) (t.chunkRelZ & 15);
        putLe32(out, 116, t.viewAreaSize);
        putLe32(out, 120, t.renderedSections);
        putLe32(out, 124, t.compileQueueSize);
        putLe32(out, 128, t.freeBufferCount);
        putLe32(out, 132, t.clientChunksMax);
        putLe32(out, 136, t.clientChunksLoaded);
        putLe32(out, 140, t.serverChunksLoaded);
        putLe32(out, 144, t.forceloadedChunks);
        putLe32(out, 148, t.spawnableChunks);
        putLe32(out, 152, t.rawBrightness);
        putLe32(out, 156, t.clientSkyLight);
        putLe32(out, 160, t.clientBlockLight);
        putLe32(out, 164, t.serverSkyLight);
        putLe32(out, 168, t.serverBlockLight);
        out[172] = (byte) (t.clientHeightmapMask & 0x3F);
        out[173] = (byte) (t.serverHeightmapMask & 0x3F);
        for (int i = 0; i < 6; i++) {
            putLe32(out, 176 + i * 4, t.clientHeightmaps[i]);
            putLe32(out, 200 + i * 4, t.serverHeightmaps[i]);
        }
        putF32(out, 224, t.localDifficulty);
        putF32(out, 228, t.clampedDifficulty);
        putLe64(out, 232, t.overworldClockTime);
        putLe32(out, 240, t.renderedEntities);
        putLe32(out, 244, t.totalEntities);
        for (int i = 0; i < 8; i++) {
            putLe32(out, 248 + i * 4, t.mobCounts[i]);
        }
        putLe32(out, 280, t.soundStaticUsed);
        putLe32(out, 284, t.soundStaticMax);
        putLe32(out, 288, t.soundStreamUsed);
        putLe32(out, 292, t.soundStreamMax);
        putF32(out, 296, t.mood);
        putLe64(out, 304, Math.max(0L, t.memMax));
        putLe64(out, 312, Math.max(0L, t.memTotal));
        putLe64(out, 320, Math.max(0L, t.memFree));
        putLe64(out, 328, Math.max(0L, t.gcCount));
        putLe64(out, 336, Math.max(0L, t.allocRateBps));
        putLe32(out, 344, t.windowW);
        putLe32(out, 348, t.windowH);
        putF64(out, 352, t.gpuUtilPct);
        putLe32(out, 360, t.clockYear);
        out[364] = (byte) t.clockMonth;
        out[365] = (byte) t.clockDay;
        out[366] = (byte) t.clockHour;
        out[367] = (byte) t.clockMinute;
        out[368] = (byte) t.clockSecond;
        out[369] = (byte) t.clockDayOfWeek;
        putLe16(out, 370, t.clockMillis);

        String[] strs = new String[] {
            t.mcVersion, t.launchedVersion, t.clientBrand, t.graphicsPreset, t.postEffects,
            t.serverBrand, t.dimensionId, t.biomeId, t.particles, t.javaVersion,
            t.cpuInfo, t.gpuVendor, t.gpuName, t.graphicsApi, t.gpuDriver
        };
        int pos = MDT1_FIXED_BYTES;
        for (int i = 0; i < strs.length; i++) {
            int reserve = (strs.length - 1 - i) * 2;
            int budget = Math.min(MDT1_MAX_STR_BYTES, Math.max(0, cap - pos - 2 - reserve));
            byte[] raw = strs[i] == null || strs[i].isEmpty()
                ? new byte[0]
                : strs[i].getBytes(StandardCharsets.UTF_8);
            int len = raw.length <= budget ? raw.length : HudBridgeCodec.utf8TruncateLen(raw, budget);
            if (pos + 2 + len > cap) {
                return -1;
            }
            putLe16(out, pos, len);
            if (len > 0) {
                System.arraycopy(raw, 0, out, pos + 2, len);
            }
            pos += 2 + len;
        }
        return pos;
    }

    /** One {@code MDE1} fact pair. */
    public record Fact(String label, String value) {}

    /** One {@code MDE1} captured group record. */
    public record EntryGroup(
        int side,
        int flags,
        String entryId,
        String groupTitle,
        List<String> lines,
        List<Fact> facts
    ) {}

    /** Encodes captured {@code DEBUG_SCREEN_ENTRY} groups into {@code MDE1} (bounded by {@code 64} groups and {@code 16 KiB}). */
    public static int encodeEntriesSnapshot(List<EntryGroup> groups, boolean reducedDebug, byte[] out, int outCap) {
        if (out == null || outCap < 12) {
            return -1;
        }
        int cap = Math.min(Math.min(outCap, out.length), MDE1_MAX_BYTES);
        int hdrFlags = reducedDebug ? MDE1_HDR_REDUCED_DEBUG : 0;
        int pos = 12;
        int written = 0;
        ByteArrayOutputStream rec = new ByteArrayOutputStream(256);
        if (groups != null) {
            for (EntryGroup g : groups) {
                if (written >= ENTRY_MAX_COUNT) {
                    hdrFlags |= MDE1_HDR_TRUNCATED;
                    break;
                }
                if (reducedDebug && (g.flags() & REC_ALLOWED_IN_REDUCED) == 0) {
                    continue;
                }
                rec.reset();
                List<String> lines = g.lines() != null ? g.lines() : List.of();
                List<Fact> facts = g.facts() != null ? g.facts() : List.of();
                int lc = Math.min(lines.size(), 64);
                int fc = Math.min(facts.size(), 64);
                rec.write(g.side() >= 0 && g.side() <= SIDE_AUTO ? g.side() : SIDE_AUTO);
                rec.write(g.flags() & 0xFF);
                writeLe16(rec, lc);
                writeLe16(rec, fc);
                writeStr(rec, g.entryId(), ENTRY_MAX_ID_BYTES);
                writeStr(rec, g.groupTitle(), ENTRY_MAX_TITLE_BYTES);
                for (int i = 0; i < lc; i++) {
                    writeStr(rec, lines.get(i), 512);
                }
                for (int i = 0; i < fc; i++) {
                    Fact f = facts.get(i);
                    writeStr(rec, f.label(), FACT_MAX_LABEL_BYTES);
                    writeStr(rec, f.value(), FACT_MAX_VALUE_BYTES);
                }
                byte[] rb = rec.toByteArray();
                if (pos + rb.length > cap) {
                    hdrFlags |= MDE1_HDR_TRUNCATED;
                    break;
                }
                System.arraycopy(rb, 0, out, pos, rb.length);
                pos += rb.length;
                written++;
            }
        }
        putLe32(out, 0, MDE1_MAGIC);
        putLe16(out, 4, MDE1_VERSION);
        putLe16(out, 6, hdrFlags);
        putLe32(out, 8, written);
        return pos;
    }

    /** One {@code MDG1} state property. */
    public record StateProp(String name, String value, int boolKind) {}

    /** One {@code MDG1} targeted block or fluid state. */
    public record TargetState(int x, int y, int z, String id, List<StateProp> props, List<String> tags) {}

    /** One {@code MDG1} targeted entity. */
    public record TargetEntity(String id, List<String> tags) {}

    /**
     * Encodes an {@code MDG1} target snapshot into {@code out[0..outCap)}.
     * Returns {@code 0} immediately when {@code reducedDebug} is {@code true} or all targets are {@code null}.
     */
    public static int encodeTarget(
        boolean reducedDebug,
        TargetState block,
        TargetState fluid,
        TargetEntity entity,
        byte[] out,
        int outCap
    ) {
        if (reducedDebug || (block == null && fluid == null && entity == null)) {
            return 0;
        }
        if (out == null || outCap < 8) {
            return -1;
        }
        int cap = Math.min(Math.min(outCap, out.length), MDG1_MAX_BYTES);
        int flags = 0;
        boolean[] trunc = new boolean[1];
        int pos = 8;
        if (block != null) {
            int next = writeTargetState(out, pos, cap, block, trunc);
            if (next > pos) {
                flags |= MDG1_HAS_BLOCK;
                pos = next;
            } else {
                trunc[0] = true;
            }
        }
        if (fluid != null) {
            int next = writeTargetState(out, pos, cap, fluid, trunc);
            if (next > pos) {
                flags |= MDG1_HAS_FLUID;
                pos = next;
            } else {
                trunc[0] = true;
            }
        }
        if (entity != null) {
            int next = writeTargetEntity(out, pos, cap, entity, trunc);
            if (next > pos) {
                flags |= MDG1_HAS_ENTITY;
                pos = next;
            } else {
                trunc[0] = true;
            }
        }
        if ((flags & (MDG1_HAS_BLOCK | MDG1_HAS_FLUID | MDG1_HAS_ENTITY)) == 0) {
            return 0;
        }
        if (trunc[0]) {
            flags |= MDG1_TRUNCATED;
        }
        putLe32(out, 0, MDG1_MAGIC);
        putLe16(out, 4, MDG1_VERSION);
        putLe16(out, 6, flags);
        return pos;
    }

    private static int writeTargetState(byte[] out, int start, int cap, TargetState s, boolean[] trunc) {
        byte[] idB = truncUtf8(s.id(), 256);
        if (start + 12 + 2 + idB.length + 4 > cap) {
            return start;
        }
        int pos = start;
        putLe32(out, pos, s.x());
        putLe32(out, pos + 4, s.y());
        putLe32(out, pos + 8, s.z());
        pos += 12;
        pos = putBytes16(out, pos, idB);
        int pcOff = pos;
        pos += 2;
        int pc = 0;
        if (s.props() != null) {
            for (StateProp p : s.props()) {
                byte[] nb = truncUtf8(p.name(), 128);
                byte[] vb = truncUtf8(p.value(), 128);
                if (pos + 2 + nb.length + 2 + vb.length + 1 + 2 > cap || pc >= 256) {
                    trunc[0] = true;
                    break;
                }
                pos = putBytes16(out, pos, nb);
                pos = putBytes16(out, pos, vb);
                out[pos++] = (byte) (p.boolKind() >= 0 && p.boolKind() <= PROP_TRUE ? p.boolKind() : PROP_OTHER);
                pc++;
            }
        }
        putLe16(out, pcOff, pc);
        int tcOff = pos;
        pos += 2;
        int tc = 0;
        if (s.tags() != null) {
            for (String tag : s.tags()) {
                byte[] tb = truncUtf8(tag, 256);
                if (pos + 2 + tb.length > cap || tc >= 512) {
                    trunc[0] = true;
                    break;
                }
                pos = putBytes16(out, pos, tb);
                tc++;
            }
        }
        putLe16(out, tcOff, tc);
        return pos;
    }

    private static int writeTargetEntity(byte[] out, int start, int cap, TargetEntity e, boolean[] trunc) {
        byte[] idB = truncUtf8(e.id(), 256);
        if (start + 2 + idB.length + 2 > cap) {
            return start;
        }
        int pos = putBytes16(out, start, idB);
        int tcOff = pos;
        pos += 2;
        int tc = 0;
        if (e.tags() != null) {
            for (String tag : e.tags()) {
                byte[] tb = truncUtf8(tag, 256);
                if (pos + 2 + tb.length > cap || tc >= 512) {
                    trunc[0] = true;
                    break;
                }
                pos = putBytes16(out, pos, tb);
                tc++;
            }
        }
        putLe16(out, tcOff, tc);
        return pos;
    }

    private static byte[] truncUtf8(String s, int maxBytes) {
        if (s == null || s.isEmpty()) {
            return new byte[0];
        }
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        if (raw.length <= maxBytes) {
            return raw;
        }
        int n = HudBridgeCodec.utf8TruncateLen(raw, maxBytes);
        return Arrays.copyOf(raw, n);
    }

    private static void writeStr(ByteArrayOutputStream baos, String s, int maxBytes) {
        byte[] b = truncUtf8(s, maxBytes);
        writeLe16(baos, b.length);
        baos.write(b, 0, b.length);
    }

    private static void writeLe16(ByteArrayOutputStream baos, int v) {
        baos.write(v & 0xFF);
        baos.write((v >>> 8) & 0xFF);
    }

    private static int putBytes16(byte[] dst, int off, byte[] b) {
        putLe16(dst, off, b.length);
        if (b.length > 0) {
            System.arraycopy(b, 0, dst, off + 2, b.length);
        }
        return off + 2 + b.length;
    }

    private static void putLe16(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
    }

    private static void putLe32(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
        dst[off + 2] = (byte) (v >>> 16);
        dst[off + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] dst, int off, long v) {
        putLe32(dst, off, (int) v);
        putLe32(dst, off + 4, (int) (v >>> 32));
    }

    private static void putF32(byte[] dst, int off, float v) {
        putLe32(dst, off, Float.floatToRawIntBits(Float.isFinite(v) ? v : 0.0f));
    }

    private static void putF64(byte[] dst, int off, double v) {
        putLe64(dst, off, Double.doubleToRawLongBits(Double.isFinite(v) ? v : 0.0d));
    }
}
