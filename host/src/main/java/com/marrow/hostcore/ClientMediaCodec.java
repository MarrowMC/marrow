package com.marrow.hostcore;

/**
 * Pure {@code java.base} constants and wire-layout helpers for client-side creative-tab variant
 * stacks, per-mod-slot stoppable/looping {@code SoundEvent} voices, and client-predicted
 * {@code LocalPlayer} velocity.
 *
 * <p>Owns the canonical {@code CFG_HOST_SYNC_CALL} reserved range {@code 600..699}
 * (verified across Java and Blood by {@code SyncOpRegistryTest}).
 */
public final class ClientMediaCodec {
    private ClientMediaCodec() {}

    /** Inclusive start of the {@link ClientMediaCodec} {@code CFG_HOST_SYNC_CALL} range. */
    public static final int CLIENT_MEDIA_SYNC_OP_BASE = 600;
    /** Inclusive end of the {@link ClientMediaCodec} {@code CFG_HOST_SYNC_CALL} range. */
    public static final int CLIENT_MEDIA_SYNC_OP_END = 699;

    // ---- Client-only sync ops (600..603; 604..649 reserved for client media/capture/canvas) ----

    /** Replace, append, or clear component-bearing variant stacks and optional icon on an owned mod tab. */
    public static final int SYNC_OP_CREATIVE_TAB_SET_STACKS = 600;
    /** Start, modulate, or stop a per-mod-slot client {@code SoundEvent} voice handle. */
    public static final int SYNC_OP_CLIENT_SOUND_VOICE = 601;
    /** Apply bounded client-side {@code LocalPlayer} velocity prediction (server stays authoritative). */
    public static final int SYNC_OP_LOCAL_PLAYER_SET_VELOCITY = 602;
    /** Thread-safely clear one mod slot's creative-tab overrides, client voices, captures, and look sensitivity. */
    public static final int SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT = 603;
    /** Enqueue an async, fence-polled, pre-HUD world framebuffer RGBA8 readback request. */
    public static final int SYNC_OP_CAPTURE_WORLD_REQUEST = 604;
    /** Poll or read a chunk of a completed pre-HUD world framebuffer RGBA8 readback. */
    public static final int SYNC_OP_CAPTURE_WORLD_POLL = 605;
    /** Set or clear one mod slot's look-sensitivity multiplier ({@code [0.01, 4.0]}). */
    public static final int SYNC_OP_SET_LOOK_SENSITIVITY = 606;
    /** Set or clear one mod slot's first-person map-style held dynamic {@code Gpu} canvas. */
    public static final int SYNC_OP_SET_HELD_CANVAS = 607;
    /** Set or clear one mod slot's vanilla {@code ItemFrame} dynamic {@code Gpu} canvas binding. */
    public static final int SYNC_OP_SET_ITEM_FRAME_CANVAS = 608;
    /** Set or clear one mod slot's base {@code PotionContents} ARGB color override. */
    public static final int SYNC_OP_SET_POTION_COLOR_OVERRIDE = 609;
    /** Speak a bounded, rate-limited plain-text string through vanilla {@code GameNarrator}. */
    public static final int SYNC_OP_NARRATE = 610;
    /** Drop one item or the entire selected hotbar stack via {@code MultiPlayerGameMode.dropItem}. */
    public static final int SYNC_OP_LOCAL_PLAYER_DROP_HELD = 611;
    /** Fixed byte length of {@link #SYNC_OP_LOCAL_PLAYER_DROP_HELD} ({@code entire: u8}, {@code 0} or {@code 1}). */
    public static final int DROP_HELD_REQ_BYTES = 1;
    /** Set or clear one mod slot's local-player {@code KeyboardInput} movement-hold mask. */
    public static final int SYNC_OP_LOCAL_PLAYER_MOVEMENT_SET_HELD = 612;
    /** Fixed byte length of {@link #SYNC_OP_LOCAL_PLAYER_MOVEMENT_SET_HELD} ({@code mod_slot: u32 LE, mask: u32 LE}). */
    public static final int MOVEMENT_SET_HELD_REQ_BYTES = 8;
    /** Register a {@code ResourceManager} PNG texture for {@code Ui.sprite}/{@code Ui.sprite_ex}/{@code Gpu.texture_from_sprite}. */
    public static final int SYNC_OP_SPRITE_REQUIRE = 613;
    /** Fixed header byte length of {@link #SYNC_OP_SPRITE_REQUIRE} ({@code owner_slot: u32, flags: u8, pad: u8, path_len: u16}). */
    public static final int SPRITE_REQUIRE_REQ_HDR_BYTES = 8;
    /** Fixed reply byte length of {@link #SYNC_OP_SPRITE_REQUIRE}. */
    public static final int SPRITE_REQUIRE_RESP_BYTES = 48;
    /** {@link #SYNC_OP_SPRITE_REQUIRE} flag bit 0: caller is a remote server-pushed mod (cleared on disconnect). */
    public static final int SPRITE_REQUIRE_FLAG_REMOTE = 1;
    /** Queue a deferred, reach-checked local-player block use click via {@code MultiPlayerGameMode.useItemOn}. */
    public static final int SYNC_OP_LOCAL_PLAYER_USE_BLOCK = 614;
    /**
     * Fixed byte length of {@link #SYNC_OP_LOCAL_PLAYER_USE_BLOCK}
     * ({@code mod_slot: u32 LE, x: i32 LE, y: i32 LE, z: i32 LE, face: u8, hand: u8}).
     */
    public static final int USE_BLOCK_REQ_BYTES = 18;
    /** Maximum valid {@code face} ordinal for {@link #SYNC_OP_LOCAL_PLAYER_USE_BLOCK} ({@code 0..5}). */
    public static final int USE_BLOCK_MAX_FACE = 5;
    /** Maximum valid {@code hand} ordinal for {@link #SYNC_OP_LOCAL_PLAYER_USE_BLOCK} ({@code 0} main, {@code 1} offhand). */
    public static final int USE_BLOCK_MAX_HAND = 1;
    /** Replace or clear one mod slot's declarative {@code Ui.set_item_marks} rule list. */
    public static final int SYNC_OP_SET_ITEM_MARKS = 615;
    /** Fixed header byte length of {@link #SYNC_OP_SET_ITEM_MARKS} ({@code owner_slot: u32, flags: u8, pad: u8, count: u16}). */
    public static final int ITEM_MARKS_REQ_HDR_BYTES = 8;
    /** Fixed little-endian byte length of one {@code ItemMark} wire record. */
    public static final int ITEM_MARK_WIRE_BYTES = 40;
    /** Maximum {@code ItemMark} rules per mod slot. */
    public static final int ITEM_MARKS_MAX_PER_SLOT = 128;
    /** Maximum {@code ItemMark} rules across all mod slots combined. */
    public static final int ITEM_MARKS_MAX_TOTAL = 512;
    /** Maximum byte length of a {@link #SYNC_OP_SET_ITEM_MARKS} request ({@code 8 + 128 * 40}). */
    public static final int ITEM_MARKS_MAX_REQ_BYTES =
        ITEM_MARKS_REQ_HDR_BYTES + ITEM_MARKS_MAX_PER_SLOT * ITEM_MARK_WIRE_BYTES;
    /** {@link #SYNC_OP_SET_ITEM_MARKS} request flag bit 0: caller is a remote server-pushed mod (cleared on disconnect). */
    public static final int ITEM_MARKS_REQ_FLAG_REMOTE = 1;
    /** Minimum inclusive {@code ItemMark} X/Y offset in GUI pixels. */
    public static final int ITEM_MARK_OFFSET_MIN = -16;
    /** Maximum inclusive {@code ItemMark} X/Y offset in GUI pixels. */
    public static final int ITEM_MARK_OFFSET_MAX = 32;
    /** Minimum inclusive {@code ItemMark} width/height in GUI pixels. */
    public static final int ITEM_MARK_SIZE_MIN = 1;
    /** Maximum inclusive {@code ItemMark} width/height in GUI pixels. */
    public static final int ITEM_MARK_SIZE_MAX = 32;
    /** No special {@code ItemMark} flags. */
    public static final int ITEM_MARK_FLAG_NONE = 0;
    /** {@code ItemMark} flag bit 0: {@code target_hash} is an item tag ID (requires non-zero {@code target_hash}). */
    public static final int ITEM_MARK_FLAG_TARGET_TAG = 1 << 0;
    /** {@code ItemMark} flag bit 1: require {@code stack.has(type) && stack.hasNonDefault(type)} (requires non-zero {@code component_hash}). */
    public static final int ITEM_MARK_FLAG_COMPONENT_NON_DEFAULT = 1 << 1;
    /**
     * {@code ItemMark} flag bit 2: draw vanilla's {@code 13x2} item bar at {@code (x + 2, y + 13)}
     * for {@code minecraft:container} fullness instead of a sprite. {@code sprite_hash} carries
     * {@code capacity_slots} in {@code [1, 256]}.
     */
    public static final int ITEM_MARK_FLAG_BAR_CONTAINER = 1 << 2;
    /** Minimum inclusive {@code capacity_slots} for {@link #ITEM_MARK_FLAG_BAR_CONTAINER}. */
    public static final int ITEM_MARK_BAR_CAPACITY_MIN = 1;
    /** Maximum inclusive {@code capacity_slots} for {@link #ITEM_MARK_FLAG_BAR_CONTAINER}. */
    public static final int ITEM_MARK_BAR_CAPACITY_MAX = 256;
    /** Bitmask of all valid {@code ItemMark} flag bits ({@code 0x7}). */
    public static final int ITEM_MARK_FLAGS_MASK =
        ITEM_MARK_FLAG_TARGET_TAG | ITEM_MARK_FLAG_COMPONENT_NON_DEFAULT | ITEM_MARK_FLAG_BAR_CONTAINER;
    /** Show or update a per-mod-slot vanilla {@code SystemToast} ({@code Ui.show_toast}). */
    public static final int SYNC_OP_SHOW_TOAST = 616;
    /** Fixed header byte length of {@link #SYNC_OP_SHOW_TOAST} ({@code owner_slot: u32, id: u64, flags: u32, title_len: u16, body_len: u16}). */
    public static final int SHOW_TOAST_REQ_HDR_BYTES = 20;
    /** {@link #SYNC_OP_SHOW_TOAST} flag: plain UTF-8 literal text. */
    public static final int TOAST_FLAG_NONE = 0;
    /** {@link #SYNC_OP_SHOW_TOAST} flag bit 0: strict sanitized JSON text components. */
    public static final int TOAST_FLAG_JSON = 1 << 0;
    /** Bitmask of all valid {@link #SYNC_OP_SHOW_TOAST} flag bits ({@code 0x1}). */
    public static final int TOAST_FLAGS_MASK = 0x1;
    /** Maximum UTF-8 bytes for a plain-text {@link #SYNC_OP_SHOW_TOAST} title. */
    public static final int TOAST_TITLE_MAX_BYTES = 256;
    /** Maximum UTF-8 bytes for a JSON {@link #SYNC_OP_SHOW_TOAST} title. */
    public static final int TOAST_TITLE_JSON_MAX_BYTES = 1024;
    /** Maximum UTF-8 bytes for a plain-text {@link #SYNC_OP_SHOW_TOAST} body. */
    public static final int TOAST_BODY_MAX_BYTES = 512;
    /** Maximum UTF-8 bytes for a JSON {@link #SYNC_OP_SHOW_TOAST} body. */
    public static final int TOAST_BODY_JSON_MAX_BYTES = 2048;
    /** Maximum retained {@code (ownerSlot, id)} {@code SystemToastId} entries in the bounded LRU. */
    public static final int TOAST_MAX_IDS = 64;
    /** Maximum simultaneously visible or queued mod toasts (updates to an active token bypass this cap). */
    public static final int TOAST_MAX_QUEUED = 16;
    /** Maximum new mod toast additions per rolling {@link #TOAST_RATE_WINDOW_NS} window. */
    public static final int TOAST_MAX_PER_SECOND = 8;
    /** Rolling rate-limit window for new mod toast additions (1 second). */
    public static final long TOAST_RATE_WINDOW_NS = 1_000_000_000L;
    /** Replace or clear one mod slot's watched sound-ID hash set for {@code .ClientSound}. */
    public static final int SYNC_OP_SOUND_WATCH = 617;
    /** Fixed header byte length of {@link #SYNC_OP_SOUND_WATCH} ({@code owner_slot: u32, flags: u8, pad: u8, count: u16}). */
    public static final int SOUND_WATCH_REQ_HDR_BYTES = 8;
    /** {@link #SYNC_OP_SOUND_WATCH} flag bit 0: caller is a remote server-pushed mod (cleared on disconnect). */
    public static final int SOUND_WATCH_FLAG_REMOTE = 1;
    /** Maximum sound-ID hashes accepted in one {@link #SYNC_OP_SOUND_WATCH} call (per mod slot). */
    public static final int SOUND_WATCH_MAX_PER_SLOT = 256;
    /** Maximum distinct watched sound-ID hashes across all active mod slots combined. */
    public static final int SOUND_WATCH_MAX_TOTAL = 2048;
    /** Set or remove one mod slot's {@code MusicManager} delay range rule ({@code Audio.set_music_delay}). */
    public static final int SYNC_OP_SET_MUSIC_DELAY = 618;
    /**
     * Fixed byte length of {@link #SYNC_OP_SET_MUSIC_DELAY}
     * ({@code mod_slot: u32 LE, music_hash: u64 LE, min_ticks: i32 LE, max_ticks: i32 LE}).
     */
    public static final int SET_MUSIC_DELAY_REQ_BYTES = 20;
    /** Maximum non-negative tick delay accepted by {@link #SYNC_OP_SET_MUSIC_DELAY} (1,000 hours at 20 TPS). */
    public static final int MUSIC_DELAY_MAX_TICKS = 72_000_000;
    /** Maximum total active {@code Audio.set_music_delay} rules across all mod slots. */
    public static final int MUSIC_DELAY_MAX_RULES = 128;
    /** Read current client {@code MusicManager} playback state ({@code Audio.music_state}, read-only). */
    public static final int SYNC_OP_MUSIC_STATE = 619;
    /** Set or clear one local mod slot's {@code InputWrite.keep_break_progress} flag (5 B -> 1 B bool). */
    public static final int SYNC_OP_KEEP_BREAK_PROGRESS = 620;
    /** Make retained {@code Mc264BlockScene}s solid for the local player ({@code InputWrite.block_scene_collide}). */
    public static final int SYNC_OP_BLOCK_SCENE_COLLIDE = 621;
    /** Fixed header byte length of {@link #SYNC_OP_BLOCK_SCENE_COLLIDE}. */
    public static final int BLOCK_SCENE_COLLIDE_HDR_BYTES = 8;
    /** Maximum {@code BlockScenePose} records carried in one {@link #SYNC_OP_BLOCK_SCENE_COLLIDE} chunk. */
    public static final int BLOCK_SCENE_COLLIDE_CHUNK = 1024;
    /** Fixed reply byte length of {@link #SYNC_OP_BLOCK_SCENE_COLLIDE}. */
    public static final int BLOCK_SCENE_COLLIDE_RESP_BYTES = 4;
    /** Fixed byte length of {@link #SYNC_OP_KEEP_BREAK_PROGRESS} ({@code mod_slot: u32 LE, enabled: u8}). */
    public static final int KEEP_BREAK_PROGRESS_SYNC_BYTES = 5;
    /** Set or clear one local mod slot's {@code Audio.music_hold} flag (5 B -> 1 B bool). */
    public static final int SYNC_OP_MUSIC_HOLD = 622;
    /** Fixed byte length of {@link #SYNC_OP_MUSIC_HOLD} ({@code mod_slot: u32 LE, on: u8}). */
    public static final int MUSIC_HOLD_SYNC_BYTES = 5;
    /** Maximum valid mod slot count (exclusive) for {@link #SYNC_OP_MUSIC_HOLD}. */
    public static final int MUSIC_HOLD_MAX_MOD_SLOTS = 1024;
    /** Read whether a jukebox music disc is actively playing within audible range (0 B -> 1 B bool, read-only). */
    public static final int SYNC_OP_MUSIC_DISC_PLAYING = 623;
    /** Set or clear one local mod slot's {@code Ui.set_death_screen} style (36..292 B -> 1 B bool, mutating). */
    public static final int SYNC_OP_SET_DEATH_SCREEN = 624;
    /** Read one mod slot's {@code Ui.play_client_sound_voice} playback state (12 B -> 1 B {@code VOICE_*}, read-only). */
    public static final int SYNC_OP_CLIENT_VOICE_STATE = 625;
    /** Fixed request byte length of {@link #SYNC_OP_CLIENT_VOICE_STATE} ({@code mod_slot: u32 LE, voice_id: u64 LE}). */
    public static final int CLIENT_VOICE_STATE_REQ_BYTES = 12;
    /** Retire held and item-frame canvas bindings referencing a destroyed {@code tex_id} (4 B -> 1 B bool, mutating). */
    public static final int SYNC_OP_CANVAS_TEX_DESTROYED = 626;
    /** Fixed request byte length of {@link #SYNC_OP_CANVAS_TEX_DESTROYED} ({@code tex_id: u32 LE}). */
    public static final int CANVAS_TEX_DESTROYED_REQ_BYTES = 4;
    /** Submit one reach-checked local-player dig action with a vanilla prediction sequence ({@code InputWrite.dig_block}). */
    public static final int SYNC_OP_LOCAL_PLAYER_DIG_BLOCK = 627;
    /**
     * Fixed request byte length of {@link #SYNC_OP_LOCAL_PLAYER_DIG_BLOCK}
     * ({@code mod_slot: u32 LE, x: i32 LE, y: i32 LE, z: i32 LE, face: u8, action: u8}).
     */
    public static final int DIG_BLOCK_REQ_BYTES = 18;
    /** Fixed reply byte length of {@link #SYNC_OP_LOCAL_PLAYER_DIG_BLOCK} ({@code sequence: u32 LE}, {@code 0} when nothing was sent). */
    public static final int DIG_BLOCK_RESP_BYTES = 4;
    /** Maximum valid {@code face} ordinal for {@link #SYNC_OP_LOCAL_PLAYER_DIG_BLOCK} ({@code 0..5}). */
    public static final int DIG_BLOCK_MAX_FACE = 5;
    /** {@link #SYNC_OP_LOCAL_PLAYER_DIG_BLOCK} action: start digging. */
    public static final int DIG_START = 0;
    /** {@link #SYNC_OP_LOCAL_PLAYER_DIG_BLOCK} action: finish digging. */
    public static final int DIG_STOP = 1;
    /** {@link #SYNC_OP_LOCAL_PLAYER_DIG_BLOCK} action: cancel digging. */
    public static final int DIG_ABORT = 2;
    /** {@code Ui.client_voice_state}: never started, unknown, ended, stopped, off-thread, or unloaded engine. */
    public static final int VOICE_NONE = 0;
    /** {@code Ui.client_voice_state}: queued or asynchronously loading before the channel begins playing. */
    public static final int VOICE_STARTING = 1;
    /** {@code Ui.client_voice_state}: actively playing. */
    public static final int VOICE_PLAYING = 2;
    /** {@code Ui.client_voice_state}: paused by the owning mod via {@link #SOUND_PAUSE}. */
    public static final int VOICE_PAUSED = 3;
    /** Highest valid {@code VOICE_*} discriminant. */
    public static final int VOICE_STATE_MAX = VOICE_PAUSED;
    /** Additive {@code Ui.play_client_sound_voice} flag bit 6: pause an active or starting voice (matches {@code wire.SOUND_PAUSE}). */
    public static final int SOUND_PAUSE = 1 << 6;
    /** Additive {@code Ui.play_client_sound_voice} flag bit 7: resume a mod-paused voice (matches {@code wire.SOUND_RESUME}). */
    public static final int SOUND_RESUME = 1 << 7;
    /** {@code DeathScreenStyle.flags} bit 0: hide the vanilla score line. */
    public static final int DEATH_SCREEN_HIDE_SCORE = 1 << 0;
    /** {@code DeathScreenStyle.flags} bit 1: hide the vanilla cause-of-death line. */
    public static final int DEATH_SCREEN_HIDE_CAUSE = 1 << 1;
    /** {@code DeathScreenStyle.flags} bit 2: treat non-empty {@code title} as a translation key. */
    public static final int DEATH_SCREEN_TITLE_KEY = 1 << 2;
    /** {@code DeathScreenStyle.flags} bit 3: apply {@code background_top}/{@code background_bottom} (including {@code 0x00000000}). */
    public static final int DEATH_SCREEN_CUSTOM_BG = 1 << 3;
    /** Bitmask of all valid {@code DeathScreenStyle.flags} bits ({@code 0x0F}). */
    public static final int DEATH_SCREEN_FLAGS_MASK =
        DEATH_SCREEN_HIDE_SCORE | DEATH_SCREEN_HIDE_CAUSE | DEATH_SCREEN_TITLE_KEY | DEATH_SCREEN_CUSTOM_BG;
    /** Maximum UTF-8 byte length of {@code DeathScreenStyle.title} and {@code extra}. */
    public static final int DEATH_SCREEN_TEXT_MAX_BYTES = 128;
    /** Maximum {@code DeathScreenStyle.fade_ticks}. */
    public static final int DEATH_SCREEN_FADE_MAX_TICKS = 100;
    /** Minimum custom {@code DeathScreenStyle.title_scale}. */
    public static final float DEATH_SCREEN_TITLE_SCALE_MIN = 0.5f;
    /** Maximum custom {@code DeathScreenStyle.title_scale}. */
    public static final float DEATH_SCREEN_TITLE_SCALE_MAX = 4.0f;
    /** Vanilla {@code DeathScreen} title scale. */
    public static final float DEATH_SCREEN_TITLE_SCALE_DEFAULT = 2.0f;
    /** SDK vtable header byte length for {@code OP_UI_SET_DEATH_SCREEN}. */
    public static final int DEATH_SCREEN_SDK_HDR_BYTES = 32;
    /** Host sync header byte length for {@link #SYNC_OP_SET_DEATH_SCREEN} ({@code owner_slot:u32} + 32 B SDK header). */
    public static final int DEATH_SCREEN_SYNC_HDR_BYTES = 36;
    /** Maximum host sync request byte length for {@link #SYNC_OP_SET_DEATH_SCREEN}. */
    public static final int DEATH_SCREEN_SYNC_MAX_BYTES =
        DEATH_SCREEN_SYNC_HDR_BYTES + 2 * DEATH_SCREEN_TEXT_MAX_BYTES;

    /** Returns {@code true} when {@code titleScale}, {@code fadeTicks}, and {@code flags} are valid for {@code Ui.set_death_screen}. */
    public static boolean isValidDeathScreenParams(float titleScale, int fadeTicks, int flags) {
        if ((flags & ~DEATH_SCREEN_FLAGS_MASK) != 0) {
            return false;
        }
        if (fadeTicks < 0 || fadeTicks > DEATH_SCREEN_FADE_MAX_TICKS) {
            return false;
        }
        if (!Float.isFinite(titleScale)) {
            return false;
        }
        return titleScale == 0.0f
            || titleScale == -1.0f
            || (titleScale >= DEATH_SCREEN_TITLE_SCALE_MIN && titleScale <= DEATH_SCREEN_TITLE_SCALE_MAX);
    }

    /** Returns {@code true} when a validated {@code DeathScreenStyle} represents the all-default clear value. */
    public static boolean isDefaultDeathScreen(
        boolean titleEmpty, boolean extraEmpty, int titleColorRgba,
        float titleScale, int fadeTicks, int flags, int extraColorRgba
    ) {
        return titleEmpty && extraEmpty && titleColorRgba == 0
            && (titleScale == 0.0f || titleScale == -1.0f)
            && fadeTicks == 0 && flags == 0 && extraColorRgba == 0;
    }

    /**
     * Strictly decodes a {@code DeathScreenStyle} text field (UTF-8, {@code <= 128} B, no NUL/C0/C1/DEL/newlines
     * or legacy section sign {@code U+00A7}). Returns {@code null} when invalid.
     */
    public static String decodeDeathScreenText(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || len > DEATH_SCREEN_TEXT_MAX_BYTES || off > buf.length - len) {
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
    /**
     * Fixed reply byte length of {@link #SYNC_OP_MUSIC_STATE} when present
     * ({@code event_hash: u64 LE, track_hash: u64 LE, next_song_delay: i32 LE, playing: u8}); {@code 0} when absent.
     */
    public static final int MUSIC_STATE_RESP_BYTES = 21;

    /**
     * Returns {@code true} when {@code (minTicks, maxTicks)} is either a removal (either value
     * negative) or a valid delay range ({@code 0 <= minTicks <= maxTicks <= MUSIC_DELAY_MAX_TICKS}).
     */
    public static boolean isValidMusicDelayRange(int minTicks, int maxTicks) {
        if (minTicks < 0 || maxTicks < 0) {
            return true;
        }
        return minTicks <= maxTicks && maxTicks <= MUSIC_DELAY_MAX_TICKS;
    }
    /** {@code InputWrite.movement_set_held} bit 0: move forward. */
    public static final int MOVE_HELD_FORWARD = 1 << 0;
    /** {@code InputWrite.movement_set_held} bit 1: move backward. */
    public static final int MOVE_HELD_BACK = 1 << 1;
    /** {@code InputWrite.movement_set_held} bit 2: strafe left. */
    public static final int MOVE_HELD_LEFT = 1 << 2;
    /** {@code InputWrite.movement_set_held} bit 3: strafe right. */
    public static final int MOVE_HELD_RIGHT = 1 << 3;
    /** {@code InputWrite.movement_set_held} bit 4: jump. */
    public static final int MOVE_HELD_JUMP = 1 << 4;
    /** {@code InputWrite.movement_set_held} bit 5: sneak / crouch. */
    public static final int MOVE_HELD_SNEAK = 1 << 5;
    /** {@code InputWrite.movement_set_held} bit 6: sprint. */
    public static final int MOVE_HELD_SPRINT = 1 << 6;
    /** Bitmask of all seven valid {@code InputWrite.movement_set_held} bits ({@code 0x7F}). */
    public static final int MOVE_HELD_MASK = 0x7F;
    /** Maximum UTF-8 bytes accepted by {@link #SYNC_OP_NARRATE}. */
    public static final int NARRATE_MAX_BYTES = 256;
    /** Minimum interval between accepted {@link #SYNC_OP_NARRATE} calls (1 second). */
    public static final long NARRATE_MIN_INTERVAL_NS = 1_000_000_000L;

    // ---- Common/server sync ops (650..651; 652..699 reserved) ----

    /** Server: read the book, {@code meta_id}, page, page count, and comparator signal of a vanilla lectern. */
    public static final int SYNC_OP_LECTERN_GET = 650;
    /** Server: set page, take book, place book from hand, or update book {@code meta_id} on a vanilla lectern. */
    public static final int SYNC_OP_LECTERN_SET = 651;

    /** Maximum mod slot index (exclusive), matching {@code runtime.MAX_MOD_SLOTS}. */
    public static final int MAX_MOD_SLOTS = 1024;

    // ---- Creative-tab variant stacks (SYNC_OP_CREATIVE_TAB_SET_STACKS) ----

    /** Fixed header byte length of {@link #SYNC_OP_CREATIVE_TAB_SET_STACKS}. */
    public static final int CREATIVE_TAB_SYNC_HDR_BYTES = 36;
    /** Byte stride of one {@code (item_hash:u64, meta_id:u32, flags:u32)} entry. */
    public static final int CREATIVE_TAB_STACK_BYTES = 16;
    /** Maximum variant stacks accepted per {@link #SYNC_OP_CREATIVE_TAB_SET_STACKS} call. */
    public static final int MAX_CREATIVE_TAB_STACKS = 2048;
    /** Maximum NUL-separated UTF-8 allowed-namespace bytes in {@link #SYNC_OP_CREATIVE_TAB_SET_STACKS}. */
    public static final int MAX_CREATIVE_TAB_NS_BYTES = 1024;

    /** Skip the tab's bare {@code MCNT} item list and display only the supplied stacks (in order). */
    public static final int CREATIVE_TAB_FLAG_REPLACE = 1 << 0;
    /** Clear the override for {@code tab_hash} (or all overrides owned by caller when {@code tab_hash == 0}). */
    public static final int CREATIVE_TAB_FLAG_CLEAR = 1 << 1;
    /** Bitmask of all valid {@code Ui.creative_tab_set_stacks} {@code flags}. */
    public static final int CREATIVE_TAB_FLAG_MASK = CREATIVE_TAB_FLAG_REPLACE | CREATIVE_TAB_FLAG_CLEAR;

    /** Show entry only in the parent tab (omit from the Creative search tab). */
    public static final int CREATIVE_TAB_STACK_PARENT_ONLY = 1 << 0;
    /** Show entry only in the Creative search tab (omit from the parent tab). */
    public static final int CREATIVE_TAB_STACK_SEARCH_ONLY = 1 << 1;
    /** Bitmask of all valid per-entry {@code CreativeTabStack.flags} (cannot set both bits at once). */
    public static final int CREATIVE_TAB_STACK_FLAG_MASK =
        CREATIVE_TAB_STACK_PARENT_ONLY | CREATIVE_TAB_STACK_SEARCH_ONLY;

    // ---- Client SoundEvent voices (SYNC_OP_CLIENT_SOUND_VOICE) ----

    /** Fixed byte length of {@link #SYNC_OP_CLIENT_SOUND_VOICE}. */
    public static final int CLIENT_VOICE_SYNC_REQ_BYTES = 56;
    /** Maximum concurrent active client voices owned by one mod slot. */
    public static final int CLIENT_VOICE_MAX_PER_SLOT = 32;
    /** Valid {@code flags} mask for {@code Ui.play_client_sound_voice}. */
    public static final int CLIENT_VOICE_FLAG_MASK =
        HostAbi.SOUND_LOOP | HostAbi.SOUND_UPDATE | HostAbi.SOUND_STOP | HostAbi.SOUND_UI_2D
            | SOUND_PAUSE | SOUND_RESUME;

    /** Returns {@code true} when {@code flags} has only valid {@code Ui.play_client_sound_voice} bits and no conflicting stop/pause/resume pair. */
    public static boolean isValidClientVoiceFlags(int flags) {
        if ((flags & ~CLIENT_VOICE_FLAG_MASK) != 0) {
            return false;
        }
        boolean stop = (flags & HostAbi.SOUND_STOP) != 0;
        boolean pause = (flags & SOUND_PAUSE) != 0;
        boolean resume = (flags & SOUND_RESUME) != 0;
        if (pause && resume) {
            return false;
        }
        return !(stop && (pause || resume));
    }

    /** Returns {@code true} when {@code state} is a valid {@code VOICE_*} discriminant ({@code 0..3}). */
    public static boolean isValidVoiceState(int state) {
        return state >= VOICE_NONE && state <= VOICE_STATE_MAX;
    }
    /** Maximum accepted volume multiplier for a client voice (clamped to {@code [0, 64]}). */
    public static final float CLIENT_VOICE_MAX_VOLUME = 64.0f;
    /** Maximum accepted pitch multiplier for a client voice (clamped to {@code [0, 8]}). */
    public static final float CLIENT_VOICE_MAX_PITCH = 8.0f;

    // ---- LocalPlayer velocity prediction (SYNC_OP_LOCAL_PLAYER_SET_VELOCITY) ----

    /** Fixed byte length of {@link #SYNC_OP_LOCAL_PLAYER_SET_VELOCITY}. */
    public static final int LOCAL_VEL_REQ_BYTES = 16;
    /** Replace {@code LocalPlayer} delta movement with clamped {@code (vx, vy, vz)}. */
    public static final int LOCAL_VEL_SET = 1 << 0;
    /** Add clamped {@code (vx, vy, vz)} to {@code LocalPlayer} delta movement and clamp the result. */
    public static final int LOCAL_VEL_ADD = 1 << 1;
    /** Call {@code LocalPlayer.stopFallFlying()} when currently fall-flying. */
    public static final int LOCAL_VEL_STOP_FALL_FLYING = 1 << 2;
    /** Call {@code LocalPlayer.resetFallDistance()} on the client player. */
    public static final int LOCAL_VEL_RESET_FALL_DISTANCE = 1 << 3;
    /** Bitmask of all valid {@code InputWrite.local_player_set_velocity} flags. */
    public static final int LOCAL_VEL_FLAG_MASK =
        LOCAL_VEL_SET | LOCAL_VEL_ADD | LOCAL_VEL_STOP_FALL_FLYING | LOCAL_VEL_RESET_FALL_DISTANCE;
    /** Per-axis velocity clamp matching vanilla packet bounds ({@code [-3.9, 3.9]} blocks/tick). */
    public static final double LOCAL_VEL_MAX_COMPONENT = 3.9d;

    // ---- Pre-HUD world framebuffer readback (SYNC_OP_CAPTURE_WORLD_REQUEST / POLL) ----

    /** Fixed byte length of {@link #SYNC_OP_CAPTURE_WORLD_REQUEST} (full / center-square). */
    public static final int CAPTURE_REQ_SYNC_BYTES = 24;
    /** Fixed byte length of {@link #SYNC_OP_CAPTURE_WORLD_REQUEST} with explicit crop rect ({@code x, y, w, h}). */
    public static final int CAPTURE_REQ_RECT_SYNC_BYTES = 40;
    /** Maximum crop-rect coordinate or extent accepted by {@code Gpu.capture_world_request_rect}. */
    public static final int CAPTURE_MAX_RECT_COORD = 16_384;
    /** Fixed byte length of {@link #SYNC_OP_CAPTURE_WORLD_POLL} request. */
    public static final int CAPTURE_POLL_SYNC_REQ_BYTES = 24;
    /** Fixed byte length of {@link #SYNC_OP_CAPTURE_WORLD_POLL} response header ({@code i64 + u32}). */
    public static final int CAPTURE_POLL_SYNC_RESP_HDR_BYTES = 12;
    /** Maximum payload bytes returned in one {@link #SYNC_OP_CAPTURE_WORLD_POLL} chunk (512 KiB). */
    public static final int CAPTURE_POLL_MAX_CHUNK_BYTES = 524_288;
    /** Poll flag bit 0: consume and free the completed capture once {@code offset + n >= total}. */
    public static final int CAPTURE_POLL_FLAG_CONSUME = 1 << 0;
    /** Output payload header byte length ({@code width:u32, height:u32} LE). */
    public static final int CAPTURE_HDR_BYTES = 8;
    /** Capture stage: after {@code renderLevel}, world items, and {@code post_pass}; strictly pre-hand and pre-HUD. */
    public static final int CAPTURE_STAGE_WORLD_POST = 0;
    /** Capture stage: after vanilla GUI, {@code MarrowScreen} UI, overlays, and deferred item tooltips. */
    public static final int CAPTURE_STAGE_POST_GUI = 1;
    /** Crop mode: full framebuffer (aspect-preserving downsample to {@code <= maxW x maxH}). */
    public static final int CAPTURE_CROP_FULL = 0;
    /** Crop mode: centered square of side {@code min(fbW, fbH)}. */
    public static final int CAPTURE_CROP_CENTER_SQUARE = 1;
    /** Crop mode: explicit top-left rectangle {@code (x, y, w, h)} ({@code 0,0,0,0} = full framebuffer). */
    public static final int CAPTURE_CROP_RECT = 2;
    /** Capture flag: also hide first-person hand on the capture frame. */
    public static final int CAPTURE_FLAG_HIDE_HAND = 1 << 0;
    /** Capture flag: hide the targeted block outline while the capture is queued. */
    public static final int CAPTURE_FLAG_HIDE_OUTLINE = 1 << 1;
    /** Capture flag: marks a single-frame pose capture (paired with {@code Gpu.set_detached_camera}). */
    public static final int CAPTURE_FLAG_SINGLE_FRAME_POSE = 1 << 2;
    /** Capture flag: interpret {@code capture_world_request_rect} coordinates in logical GUI pixels instead of framebuffer pixels. */
    public static final int CAPTURE_FLAG_RECT_GUI_SPACE = 1 << 3;
    /** Bitmask of all valid {@code Gpu.capture_world_request} / {@code capture_world_request_rect} flags. */
    public static final int CAPTURE_FLAG_MASK =
        CAPTURE_FLAG_HIDE_HAND | CAPTURE_FLAG_HIDE_OUTLINE | CAPTURE_FLAG_SINGLE_FRAME_POSE | CAPTURE_FLAG_RECT_GUI_SPACE;
    /** Maximum output width or height in pixels ({@code 1024 x 1024 x 4 = 4 MiB}). */
    public static final int CAPTURE_MAX_DIM = 1024;
    /** Maximum concurrent queued/in-flight/unconsumed captures per mod slot. */
    public static final int CAPTURE_MAX_IN_FLIGHT_PER_SLOT = 2;
    /** Maximum concurrent tracked captures across all mod slots. */
    public static final int CAPTURE_MAX_IN_FLIGHT_TOTAL = 8;
    /** Poll error: unknown, wrong-owner, already consumed, or cancelled request. */
    public static final long CAPTURE_ERR_NOT_FOUND = -1L;
    /** Poll error: GPU/format failure. */
    public static final long CAPTURE_ERR_FAILED = -2L;
    /** Poll error: request expired before completion or consumption. */
    public static final long CAPTURE_ERR_EXPIRED = -3L;
    /** Poll error: caller buffer is non-empty and smaller than required (not consumed). */
    public static final long CAPTURE_ERR_TOO_SMALL = -4L;

    // ---- Look sensitivity scale (SYNC_OP_SET_LOOK_SENSITIVITY) ----

    /** Fixed byte length of {@link #SYNC_OP_SET_LOOK_SENSITIVITY}. */
    public static final int LOOK_SENS_SYNC_REQ_BYTES = 8;
    /** Minimum accepted look-sensitivity multiplier. */
    public static final float LOOK_SENS_MIN = 0.01f;
    /** Maximum accepted look-sensitivity multiplier. */
    public static final float LOOK_SENS_MAX = 4.0f;

    // ---- Held canvas & ItemFrame canvas (SYNC_OP_SET_HELD_CANVAS / SET_ITEM_FRAME_CANVAS) ----

    /** Fixed byte length of {@link #SYNC_OP_SET_HELD_CANVAS}. */
    public static final int HELD_CANVAS_SYNC_REQ_BYTES = 20;
    /** Held canvas hand: main hand. */
    public static final int HELD_CANVAS_HAND_MAIN = 0;
    /** Held canvas hand: off hand. */
    public static final int HELD_CANVAS_HAND_OFF = 1;
    /** Held canvas mode: disabled (clears this mod slot's binding for {@code hand}). */
    public static final int HELD_CANVAS_MODE_OFF = 0;
    /** Held canvas mode: one-handed vanilla map pose. */
    public static final int HELD_CANVAS_MODE_ONE_HANDED = 1;
    /** Held canvas mode: two-handed vanilla map pose (main hand when offhand is empty; else one-handed). */
    public static final int HELD_CANVAS_MODE_TWO_HANDED = 2;
    /** Minimum accepted {@code Gpu.set_held_canvas} scale multiplier. */
    public static final float HELD_CANVAS_SCALE_MIN = 0.25f;
    /** Maximum accepted {@code Gpu.set_held_canvas} scale multiplier. */
    public static final float HELD_CANVAS_SCALE_MAX = 4.0f;
    /** Maximum peeking stacked-card count for {@code Gpu.set_held_canvas}. */
    public static final int HELD_CANVAS_MAX_STACK = 3;

    /** Fixed byte length of {@link #SYNC_OP_SET_ITEM_FRAME_CANVAS}. */
    public static final int ITEM_FRAME_CANVAS_SYNC_REQ_BYTES = 28;
    /** Maximum {@code (item_hash, meta_id)} item-frame bindings retained per mod slot. */
    public static final int ITEM_FRAME_CANVAS_MAX_PER_SLOT = 64;
    /** Item-frame canvas flag: render inset ({@code 10/16}) inside the regular wooden frame instead of full-block map style. */
    public static final int ITEM_FRAME_CANVAS_FLAG_INSET = 1 << 0;
    /** Item-frame canvas flag: sample with bilinear filtering instead of nearest-neighbor. */
    public static final int ITEM_FRAME_CANVAS_FLAG_LINEAR = 1 << 1;
    /** Bitmask of all valid {@code Gpu.set_item_frame_canvas} flags. */
    public static final int ITEM_FRAME_CANVAS_FLAG_MASK =
        ITEM_FRAME_CANVAS_FLAG_INSET | ITEM_FRAME_CANVAS_FLAG_LINEAR;

    // ---- Base PotionContents color override (SYNC_OP_SET_POTION_COLOR_OVERRIDE) ----

    /** Fixed byte length of {@link #SYNC_OP_SET_POTION_COLOR_OVERRIDE}. */
    public static final int POTION_COLOR_SYNC_REQ_BYTES = 16;
    /** Maximum base-potion color overrides retained per mod slot. */
    public static final int POTION_COLOR_MAX_PER_SLOT = 64;

    // ---- Vanilla Lectern custom book ops (SYNC_OP_LECTERN_GET / SET) ----

    /** Fixed byte length of {@link #SYNC_OP_LECTERN_GET} request ({@code dim, x, y, z}). */
    public static final int LECTERN_GET_SYNC_REQ_BYTES = 16;
    /** Fixed byte length of {@link #SYNC_OP_LECTERN_GET} response ({@code item_hash:u64, meta_id:u32, page:u32, page_count:u32, signal:u32}). */
    public static final int LECTERN_GET_SYNC_RESP_BYTES = 24;
    /** Fixed byte length of {@link #SYNC_OP_LECTERN_SET} request. */
    public static final int LECTERN_SET_SYNC_REQ_BYTES = 28;
    /** {@code WorldWrite.lectern_set} op: clamp and set current page, pulsing redstone on change. */
    public static final int LECTERN_OP_SET_PAGE = 0;
    /** {@code WorldWrite.lectern_set} op: remove the book, reset {@code has_book=false}, and give to {@code player_id} (or drop). */
    public static final int LECTERN_OP_TAKE_BOOK = 1;
    /** {@code WorldWrite.lectern_set} op: place a lectern book from {@code player_id}'s hand ({@code page}: 0 = main, 1 = off). */
    public static final int LECTERN_OP_PLACE_FROM_HAND = 2;
    /** {@code WorldWrite.lectern_set} op: replace the placed book's {@code MCP1} {@code meta_id} ({@code page} = new {@code meta_id}). */
    public static final int LECTERN_OP_SET_BOOK_META = 3;
    /** Minimum clamped {@code marrow:page_count} value. */
    public static final int LECTERN_PAGE_COUNT_MIN = 1;
    /** Maximum clamped {@code marrow:page_count} value. */
    public static final int LECTERN_PAGE_COUNT_MAX = 1024;

    /** Returns {@code true} when {@code op} is a client-only {@link ClientMediaCodec} sync op. */
    public static boolean isClientSyncOp(int op) {
        return op >= SYNC_OP_CREATIVE_TAB_SET_STACKS && op <= SYNC_OP_LOCAL_PLAYER_DIG_BLOCK;
    }

    /** Returns {@code true} when an {@code ItemMark} record satisfies all field, flag, and bound invariants. */
    public static boolean isValidItemMark(
        long targetHash,
        long componentHash,
        long spriteHash,
        int offsetX,
        int offsetY,
        int width,
        int height,
        int flags
    ) {
        if ((flags & ~ITEM_MARK_FLAGS_MASK) != 0 || spriteHash == 0L) {
            return false;
        }
        if ((flags & ITEM_MARK_FLAG_BAR_CONTAINER) != 0
            && (spriteHash < ITEM_MARK_BAR_CAPACITY_MIN || spriteHash > ITEM_MARK_BAR_CAPACITY_MAX)) {
            return false;
        }
        if (targetHash == 0L && componentHash == 0L) {
            return false;
        }
        if ((flags & ITEM_MARK_FLAG_TARGET_TAG) != 0 && targetHash == 0L) {
            return false;
        }
        if ((flags & ITEM_MARK_FLAG_COMPONENT_NON_DEFAULT) != 0 && componentHash == 0L) {
            return false;
        }
        return offsetX >= ITEM_MARK_OFFSET_MIN && offsetX <= ITEM_MARK_OFFSET_MAX
            && offsetY >= ITEM_MARK_OFFSET_MIN && offsetY <= ITEM_MARK_OFFSET_MAX
            && width >= ITEM_MARK_SIZE_MIN && width <= ITEM_MARK_SIZE_MAX
            && height >= ITEM_MARK_SIZE_MIN && height <= ITEM_MARK_SIZE_MAX;
    }

    /** Returns the maximum UTF-8 byte length for a {@link #SYNC_OP_SHOW_TOAST} title under {@code flags}. */
    public static int toastTitleMaxBytes(int flags) {
        return (flags & TOAST_FLAG_JSON) != 0 ? TOAST_TITLE_JSON_MAX_BYTES : TOAST_TITLE_MAX_BYTES;
    }

    /** Returns the maximum UTF-8 byte length for a {@link #SYNC_OP_SHOW_TOAST} body under {@code flags}. */
    public static int toastBodyMaxBytes(int flags) {
        return (flags & TOAST_FLAG_JSON) != 0 ? TOAST_BODY_JSON_MAX_BYTES : TOAST_BODY_MAX_BYTES;
    }

    /** Returns {@code true} when {@code op} is a common/server {@link ClientMediaCodec} sync op. */
    public static boolean isCommonSyncOp(int op) {
        return op >= SYNC_OP_LECTERN_GET && op <= SYNC_OP_LECTERN_SET;
    }

    /** Returns {@code true} when {@code stage} is a known capture stage. */
    public static boolean isValidCaptureStage(int stage) {
        return stage == CAPTURE_STAGE_WORLD_POST || stage == CAPTURE_STAGE_POST_GUI;
    }

    /** Returns {@code true} when capture request arguments are within bounds. */
    public static boolean isValidCaptureRequest(int stage, int cropMode, int maxW, int maxH, int flags) {
        return isValidCaptureStage(stage)
            && (cropMode == CAPTURE_CROP_FULL || cropMode == CAPTURE_CROP_CENTER_SQUARE)
            && maxW >= 1 && maxW <= CAPTURE_MAX_DIM
            && maxH >= 1 && maxH <= CAPTURE_MAX_DIM
            && (flags & ~CAPTURE_FLAG_MASK) == 0;
    }

    /** Returns {@code true} when explicit-rect capture request arguments are within bounds. */
    public static boolean isValidCaptureRectRequest(
        int stage, int x, int y, int w, int h, int maxW, int maxH, int flags
    ) {
        if (!isValidCaptureStage(stage)
            || maxW < 1 || maxW > CAPTURE_MAX_DIM
            || maxH < 1 || maxH > CAPTURE_MAX_DIM
            || (flags & ~CAPTURE_FLAG_MASK) != 0) {
            return false;
        }
        if (x == 0 && y == 0 && w == 0 && h == 0) {
            return true;
        }
        return x >= 0 && y >= 0 && w >= 1 && h >= 1
            && x <= CAPTURE_MAX_RECT_COORD && y <= CAPTURE_MAX_RECT_COORD
            && w <= CAPTURE_MAX_RECT_COORD && h <= CAPTURE_MAX_RECT_COORD;
    }

    /** Returns {@code true} when {@code Gpu.set_held_canvas} arguments are valid. */
    public static boolean isValidHeldCanvas(
        int hand, int texId, int frameTexId, int mode, float scale, int stackCount
    ) {
        if (hand != HELD_CANVAS_HAND_MAIN && hand != HELD_CANVAS_HAND_OFF) {
            return false;
        }
        if (mode == HELD_CANVAS_MODE_OFF) {
            return true;
        }
        if (mode != HELD_CANVAS_MODE_ONE_HANDED && mode != HELD_CANVAS_MODE_TWO_HANDED) {
            return false;
        }
        return texId > 0 && texId <= HostQueryCodec.GPU_STREAM_MAX_HANDLE
            && frameTexId >= 0 && frameTexId <= HostQueryCodec.GPU_STREAM_MAX_HANDLE
            && Float.isFinite(scale) && scale >= HELD_CANVAS_SCALE_MIN && scale <= HELD_CANVAS_SCALE_MAX
            && stackCount >= 1 && stackCount <= HELD_CANVAS_MAX_STACK;
    }

    /** Returns {@code true} when {@code Gpu.set_item_frame_canvas} arguments are valid. */
    public static boolean isValidItemFrameCanvas(
        long itemHash, int metaId, int texId, int frameTexId, int flags
    ) {
        if ((flags & ~ITEM_FRAME_CANVAS_FLAG_MASK) != 0) {
            return false;
        }
        if (texId == 0) {
            return frameTexId == 0;
        }
        return itemHash != 0L
            && metaId != ComponentInternBridge.META_ID_INVALID
            && texId > 0 && texId <= HostQueryCodec.GPU_STREAM_MAX_HANDLE
            && frameTexId >= 0 && frameTexId <= HostQueryCodec.GPU_STREAM_MAX_HANDLE;
    }

    /** Returns {@code true} when {@code op} is a valid {@code WorldWrite.lectern_set} sub-operation. */
    public static boolean isValidLecternOp(int op) {
        return op >= LECTERN_OP_SET_PAGE && op <= LECTERN_OP_SET_BOOK_META;
    }

    /** Returns {@code true} when {@code scale} is finite and in {@code [0.01, 4.0]}. */
    public static boolean isValidLookSensitivity(float scale) {
        return Float.isFinite(scale) && scale >= LOOK_SENS_MIN && scale <= LOOK_SENS_MAX;
    }

    /** Returns {@code true} when {@code flags} is a valid {@code CreativeTabStack.flags} value. */
    public static boolean isValidStackFlags(int flags) {
        return (flags & ~CREATIVE_TAB_STACK_FLAG_MASK) == 0
            && flags != CREATIVE_TAB_STACK_FLAG_MASK;
    }

    /** Returns {@code true} when {@code flags} is a valid {@code local_player_set_velocity} mask. */
    public static boolean isValidLocalVelFlags(int flags) {
        if (flags == 0 || (flags & ~LOCAL_VEL_FLAG_MASK) != 0) {
            return false;
        }
        return (flags & (LOCAL_VEL_SET | LOCAL_VEL_ADD)) != (LOCAL_VEL_SET | LOCAL_VEL_ADD);
    }

    /** Clamps a finite velocity component into {@code [-3.9, 3.9]}. */
    public static double clampVelocity(double v) {
        if (v > LOCAL_VEL_MAX_COMPONENT) {
            return LOCAL_VEL_MAX_COMPONENT;
        }
        if (v < -LOCAL_VEL_MAX_COMPONENT) {
            return -LOCAL_VEL_MAX_COMPONENT;
        }
        return v;
    }
}
