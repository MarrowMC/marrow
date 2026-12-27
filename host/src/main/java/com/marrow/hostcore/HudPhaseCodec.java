package com.marrow.hostcore;

/**
 * Pure {@code java.base} wire codec and layout constants for the reusable off-heap
 * {@code MHB1}/{@code MHC1} HUD state region ({@link HostCoreRuntime#CFG_HUD_STATE_REGION})
 * and {@code MHP1} {@link HostAbi#HOOK_HUD_PHASE} draw-command region
 * ({@link HostCoreRuntime#CFG_HUD_PHASE_REGION}).
 *
 * <p>All multi-byte fields are little-endian. Mirrors {@code packages/sdk/hud_phase.blood}
 * and {@code packages/runtime/hud_phase_bridge.blood}.
 */
public final class HudPhaseCodec {
    private HudPhaseCodec() {}

    // ---- HUD state region (MHB1 host->native + MHC1 native->host) ----

    /** Exact byte size of {@code marrow.hud_state_region}. */
    public static final int HUD_STATE_REGION_BYTES = 256;
    /** Little-endian magic {@code "MHB1"} ({@code 0x3142484D}). */
    public static final int MHB1_MAGIC = 0x3142_484D;
    /** Byte offset of {@code MHB1} inside {@code marrow.hud_state_region}. */
    public static final int MHB1_OFF = 0;
    /** Byte offset of the {@code MHB1} seqlock sequence word (even = stable, odd = writing). */
    public static final int MHB1_SEQ_OFF = 4;
    /** Byte offset of the 104-byte {@code HudBarsInfo} payload. */
    public static final int MHB1_PAYLOAD_OFF = 8;
    /** Exact byte size of the encoded {@code HudBarsInfo} payload. */
    public static final int HUD_BARS_INFO_BYTES = 104;
    /** Byte offset of the host-incremented disconnect/reset sequence counter. */
    public static final int MHB1_RESET_SEQ_OFF = 112;

    /** Little-endian magic {@code "MHC1"} ({@code 0x3143484D}). */
    public static final int MHC1_MAGIC = 0x3143_484D;
    /** Byte offset of {@code MHC1} inside {@code marrow.hud_state_region}. */
    public static final int MHC1_OFF = 128;
    /** Byte offset of {@code MHC1} sequence counter. */
    public static final int MHC1_SEQ_OFF = 132;
    /** Byte offset of {@code MHC1} combined {@code suppress_mask}. */
    public static final int MHC1_SUPPRESS_OFF = 136;
    /** Byte offset of {@code MHC1} combined {@code inset_bossbar_top}. */
    public static final int MHC1_INSET_BOSSBAR_OFF = 140;
    /** Byte offset of {@code MHC1} combined {@code inset_effects_top}. */
    public static final int MHC1_INSET_EFFECTS_OFF = 144;
    /** Byte offset of {@code MHC1} combined {@code inset_subtitles_bottom}. */
    public static final int MHC1_INSET_SUBTITLES_OFF = 148;
    /** Byte offset of {@code MHC1} combined {@code crosshair_dx} ({@code f32} LE). */
    public static final int MHC1_CROSSHAIR_DX_OFF = 152;
    /** Byte offset of {@code MHC1} combined {@code crosshair_dy} ({@code f32} LE). */
    public static final int MHC1_CROSSHAIR_DY_OFF = 156;
    /** Byte offset of {@code MHC1} combined {@code inset_health_height} ({@code i32} LE). */
    public static final int MHC1_INSET_HEALTH_HEIGHT_OFF = 160;
    /** Byte offset of {@code MHC1} combined signed {@code inset_chat} ({@code i32} LE). */
    public static final int MHC1_INSET_CHAT_OFF = 164;
    /** Byte offset of {@code MHC1} per-frame HUD flags ({@code u32} LE, see {@link #MHC1_FLAG_CAPTURE_MOUSE}). */
    public static final int MHC1_FLAGS_OFF = 168;
    /** {@link #MHC1_FLAGS_OFF} bit 0: a local client mod or built-in UI captured the mouse for the current frame. */
    public static final int MHC1_FLAG_CAPTURE_MOUSE = 1 << 0;
    /** Active byte size of {@code MHC1}. */
    public static final int MHC1_BYTES = 44;

    // ---- HUD phase region (MHP1) ----

    /** Exact byte size of {@code marrow.hud_phase_region} (128 KiB). */
    public static final int HUD_PHASE_REGION_BYTES = 131_072;
    /** Little-endian magic {@code "MHP1"} ({@code 0x3150484D}). */
    public static final int MHP1_MAGIC = 0x3150_484D;
    /** {@code MHP1} format version. */
    public static final int MHP1_VERSION = 1;
    /** Byte offset of the 56-byte {@code HudPhaseContext} payload. */
    public static final int MHP1_CTX_OFF = 8;
    /** Exact byte size of the encoded {@code HudPhaseContext} payload. */
    public static final int HUD_PHASE_CONTEXT_BYTES = 56;
    /** Byte offset of the 16-byte native-to-host draw stream header. */
    public static final int MHP1_STREAM_HDR_OFF = 64;
    /** Byte offset where packed {@code MHP_CMD_*} records begin. */
    public static final int MHP1_STREAM_DATA_OFF = 80;
    /** Maximum byte capacity of packed {@code MHP_CMD_*} records. */
    public static final int MHP1_STREAM_CAP = HUD_PHASE_REGION_BYTES - MHP1_STREAM_DATA_OFF;
    /** Little-endian magic {@code "MHT1"} ({@code 0x3154484D}) staging {@code TabHeartsContext} at {@link #MHP1_STREAM_DATA_OFF} before {@link #PHASE_TABLIST_HEARTS}. */
    public static final int MHT1_MAGIC = 0x3154_484D;
    /** Exact byte size of the encoded {@code TabHeartsContext} payload. */
    public static final int TAB_HEARTS_CONTEXT_BYTES = 40;
    /** Total byte size of the staged {@code MHT1} magic word and {@code TabHeartsContext} payload. */
    public static final int MHT1_WIRE_BYTES = 4 + TAB_HEARTS_CONTEXT_BYTES;
    /** Common header size of every {@code MHP_CMD_*} record. */
    public static final int MHP_CMD_HDR_BYTES = 8;
    /** Maximum UTF-8 byte length of a single {@code MHP_CMD_TEXT} payload. */
    public static final int MHP_MAX_TEXT_BYTES = 4096;
    /** Maximum UTF-8 byte length of a single {@code MHP_CMD_ITEM} fallback registry ID. */
    public static final int MHP_MAX_ITEM_ID_BYTES = 256;

    // ---- HUD phase discriminants ----

    public static final int PHASE_PRE_HUD = 0;
    public static final int PHASE_PRE_HOTBAR = 1;
    public static final int PHASE_POST_HOTBAR = 2;
    public static final int PHASE_PRE_ARMOR = 3;
    public static final int PHASE_POST_ARMOR = 4;
    public static final int PHASE_PRE_HEALTH = 5;
    public static final int PHASE_POST_HEALTH = 6;
    public static final int PHASE_PRE_FOOD = 7;
    public static final int PHASE_POST_FOOD = 8;
    public static final int PHASE_PRE_AIR = 9;
    public static final int PHASE_POST_AIR = 10;
    public static final int PHASE_POST_HOTBAR_DECORATIONS = 11;
    public static final int PHASE_POST_HUD = 12;
    public static final int PHASE_PRE_DEBUG = 13;
    public static final int PHASE_POST_DEBUG = 14;
    public static final int PHASE_CONTAINER_WIDGETS = 15;
    public static final int PHASE_TABLIST_HEARTS = 16;
    public static final int PHASE_COUNT = 17;

    public static final int PHASE_FLAG_BLINKING = 1;
    public static final int PHASE_FLAG_HARDCORE = 1 << 1;
    public static final int PHASE_FLAG_MASK = PHASE_FLAG_BLINKING | PHASE_FLAG_HARDCORE;

    // ---- HudBarsInfo flags and enums ----

    public static final int BAR_FLAG_HEALTH_VISIBLE = 1;
    public static final int BAR_FLAG_FOOD_VISIBLE = 1 << 1;
    public static final int BAR_FLAG_HEALTH_BLINKING = 1 << 2;
    public static final int BAR_FLAG_HUD_HIDDEN = 1 << 3;
    public static final int BAR_FLAG_DEBUG_OPEN = 1 << 4;
    public static final int BAR_FLAG_OVERLAY_OPEN = 1 << 5;
    public static final int BAR_FLAG_CHAT_OPEN = 1 << 6;
    public static final int BAR_FLAG_HARDCORE = 1 << 7;
    public static final int BAR_FLAG_CAMERA_IS_PLAYER = 1 << 8;
    public static final int BAR_FLAG_ARMOR_VISIBLE = 1 << 9;
    public static final int BAR_FLAG_SCREEN_OPEN = 1 << 10;
    public static final int BAR_FLAG_SPECTATOR = 1 << 11;
    public static final int BAR_FLAG_REDUCED_DEBUG = 1 << 12;
    public static final int BAR_FLAG_PAUSED = 1 << 13;
    public static final int BAR_FLAG_BELOW_NAME = 1 << 14;
    public static final int BAR_FLAG_MASK = (1 << 15) - 1;

    public static final int MAIN_ARM_LEFT = 0;
    public static final int MAIN_ARM_RIGHT = 1;

    public static final int ATTACK_INDICATOR_OFF = 0;
    public static final int ATTACK_INDICATOR_CROSSHAIR = 1;
    public static final int ATTACK_INDICATOR_HOTBAR = 2;

    // ---- Contextual bar above the hotbar (Ui.contextual_bar) ----

    /** No contextual bar is shown above the hotbar (or outside a world / hidden HUD). */
    public static final int HUD_BAR_NONE = 0;
    /** Vanilla experience bar ({@code Hud$ContextualInfo.EXPERIENCE}). */
    public static final int HUD_BAR_EXPERIENCE = 1;
    /** Vanilla waypoint locator bar ({@code Hud$ContextualInfo.LOCATOR}). */
    public static final int HUD_BAR_LOCATOR = 2;
    /** Vanilla jumpable-mount jump bar ({@code Hud$ContextualInfo.JUMPABLE_VEHICLE}). */
    public static final int HUD_BAR_JUMP = 3;
    /** Highest valid {@code HUD_BAR_*} discriminant. */
    public static final int HUD_BAR_MAX = HUD_BAR_JUMP;

    /** Returns {@code true} when {@code bar} is a valid {@code HUD_BAR_*} discriminant ({@code 0..3}). */
    public static boolean isValidContextualBar(int bar) {
        return bar >= HUD_BAR_NONE && bar <= HUD_BAR_MAX;
    }

    // ---- HUD suppress & inset constants ----

    public static final int SUPPRESS_DEBUG_TEXT = 1;
    public static final int SUPPRESS_DEBUG_CROSSHAIR = 1 << 1;
    public static final int SUPPRESS_BOSSBAR = 1 << 2;
    public static final int SUPPRESS_SIDEBAR = 1 << 3;
    public static final int SUPPRESS_TEXTURE_OVERLAY = 1 << 4;
    public static final int SUPPRESS_CROSSHAIR = 1 << 5;
    public static final int SUPPRESS_HOTBAR = 1 << 6;
    public static final int SUPPRESS_ALL_VANILLA = 1 << 7;
    public static final int SUPPRESS_INVENTORY_EFFECTS = 1 << 8;
    public static final int SUPPRESS_HEALTH = 1 << 9;
    public static final int SUPPRESS_ARMOR = 1 << 10;
    public static final int SUPPRESS_FOOD = 1 << 11;
    public static final int SUPPRESS_AIR = 1 << 12;
    public static final int SUPPRESS_VEHICLE_HEALTH = 1 << 13;
    public static final int SUPPRESS_XP = 1 << 14;
    public static final int SUPPRESS_ATTACK_INDICATOR = 1 << 15;
    public static final int SUPPRESS_TITLES = 1 << 16;
    public static final int SUPPRESS_SCREEN = 1 << 17;
    public static final int SUPPRESS_HOTBAR_SLOTS = 1 << 18;
    public static final int SUPPRESS_HELD_ITEM_NAME = 1 << 19;
    public static final int SUPPRESS_OVERLAY_MESSAGE = 1 << 20;
    public static final int SUPPRESS_CHAT = 1 << 21;
    public static final int SUPPRESS_EFFECTS = 1 << 22;
    public static final int SUPPRESS_VALID_MASK =
        SUPPRESS_DEBUG_TEXT | SUPPRESS_DEBUG_CROSSHAIR | SUPPRESS_BOSSBAR | SUPPRESS_SIDEBAR
            | SUPPRESS_TEXTURE_OVERLAY | SUPPRESS_CROSSHAIR | SUPPRESS_HOTBAR | SUPPRESS_ALL_VANILLA
            | SUPPRESS_INVENTORY_EFFECTS | SUPPRESS_HEALTH | SUPPRESS_ARMOR | SUPPRESS_FOOD
            | SUPPRESS_AIR | SUPPRESS_VEHICLE_HEALTH | SUPPRESS_XP | SUPPRESS_ATTACK_INDICATOR
            | SUPPRESS_TITLES | SUPPRESS_SCREEN | SUPPRESS_HOTBAR_SLOTS
            | SUPPRESS_HELD_ITEM_NAME | SUPPRESS_OVERLAY_MESSAGE | SUPPRESS_CHAT
            | SUPPRESS_EFFECTS;

    public static final int INSET_BOSSBAR_TOP = 0;
    public static final int INSET_EFFECTS_TOP = 1;
    public static final int INSET_SUBTITLES_BOTTOM = 2;
    public static final int INSET_HEALTH_HEIGHT = 3;
    public static final int INSET_CHAT = 4;
    public static final int INSET_COUNT = 5;
    public static final int INSET_MAX_PX = 2048;
    /** Maximum absolute crosshair sprite offset per axis in GUI pixels (matches {@link #INSET_MAX_PX}). */
    public static final float CROSSHAIR_OFFSET_MAX_PX = 2048.0f;

    // ---- MHP1 draw commands ----

    public static final int CMD_FILL = 1;
    public static final int CMD_SPRITE = 2;
    public static final int CMD_TEXT = 3;
    public static final int CMD_ITEM = 4;
    public static final int CMD_PUSH_CLIP = 5;
    public static final int CMD_POP_CLIP = 6;
    public static final int CMD_PLAYER_HEAD = 7;
    public static final int CMD_PUSH_POSE = 8;
    public static final int CMD_POP_POSE = 9;
    public static final int CMD_ITEM_EX = 10;
    public static final int CMD_GPU_TEX = 11;

    public static final int CMD_FILL_BYTES = 36;
    public static final int CMD_SPRITE_BYTES = 52;
    public static final int CMD_TEXT_HDR_BYTES = 28;
    public static final int CMD_ITEM_HDR_BYTES = 56;
    public static final int CMD_PUSH_CLIP_BYTES = 24;
    public static final int CMD_POP_CLIP_BYTES = 8;
    public static final int CMD_PLAYER_HEAD_BYTES = 44;
    public static final int CMD_PUSH_POSE_BYTES = 28;
    public static final int CMD_POP_POSE_BYTES = 8;
    public static final int CMD_ITEM_EX_HDR_BYTES = 60;
    public static final int CMD_GPU_TEX_BYTES = 48;
    public static final int GPU_TEX_FLAG_LINEAR = 1;
    public static final int GPU_TEX_FLAG_MASK = GPU_TEX_FLAG_LINEAR;
    /** Maximum nested {@link #CMD_PUSH_POSE} depth per mod slot. */
    public static final int MHP_MAX_POSE_DEPTH = 16;

    public static final int SURF_FLAG_BORDER = 1 << 3;
    public static final int SURF_FLAG_GRAD_H = 1 << 5;

    public static final int GLYPH_FLAG_SHADOW = 1;
    public static final int GLYPH_FLAG_ITALIC = 1 << 1;
    public static final int GLYPH_FLAG_BOLD = 1 << 2;
    public static final int GLYPH_FLAG_RICH = 1 << 3;

    public static final int ITEM_FLAG_GLINT = 1;
    public static final int ITEM_FLAG_FLUID = 1 << 1;
    public static final int ITEM_FLAG_EXACT_SIZE = 1 << 2;
    public static final int ITEM_FLAG_NO_DECORATIONS = 1 << 3;
    public static final int ITEM_FLAG_NO_POP = 1 << 4;
    public static final int ITEM_EX_FLAG_MASK =
        ITEM_FLAG_GLINT | ITEM_FLAG_FLUID | ITEM_FLAG_EXACT_SIZE | ITEM_FLAG_NO_DECORATIONS | ITEM_FLAG_NO_POP;

    public static final int PLAYER_HEAD_FLAG_HAT = 1;
    public static final int PLAYER_HEAD_FLAG_UPSIDE_DOWN = 1 << 1;
    public static final int PLAYER_HEAD_FLAG_DEFAULT_FALLBACK = 1 << 2;
    public static final int PLAYER_HEAD_FLAG_MASK =
        PLAYER_HEAD_FLAG_HAT | PLAYER_HEAD_FLAG_UPSIDE_DOWN | PLAYER_HEAD_FLAG_DEFAULT_FALLBACK;

    public static final int SPRITE_ROT_MASK = 0x03;
    public static final int SPRITE_FLIP_X = 1 << 2;
    public static final int SPRITE_FLIP_Y = 1 << 3;
    /** {@code Ui.sprite_ex} flag bit 4: invert-blend via {@code GuiPipeline.CROSSHAIR} ({@code HOOK_HUD_PHASE} only; ignores tint). */
    public static final int SPRITE_BLEND_INVERT = 1 << 4;
    public static final int SPRITE_TRANSFORM_MASK = 0x1F;

    // ---- Client-side sound source & local message constants ----

    public static final int SOUND_SOURCE_COUNT = 11;
    /** Convenience {@code CMD_SOUND} / {@code CMD_SERVER_SOUND} flag routing through {@code SoundSource.RECORDS} (ordinal {@code 2}). */
    public static final int SOUND_SRC_RECORDS = HostAbi.SOUND_HAS_SOURCE | (2 << HostAbi.SOUND_SOURCE_SHIFT);

    public static final int CLIENT_MSG_SYSTEM = 0;
    public static final int CLIENT_MSG_DEBUG = 1;
    public static final int CLIENT_MSG_ACTIONBAR = 2;
    public static final int CLIENT_MSG_KIND_COUNT = 3;
    public static final int CLIENT_MSG_MAX_BYTES = 1024;
    /** Maximum UTF-8 byte length for a local JSON client message (matches {@link PlayerOpsCodec#MSG_MAX_BYTES}). */
    public static final int CLIENT_MSG_JSON_MAX_BYTES = PlayerOpsCodec.MSG_MAX_BYTES;
    /** {@code CMD_CHAT} client-ring flag bit (paired with {@link HostAbi#CHAT_FLAG_LOCAL}) marking a JSON text component payload ({@code MSG_FLAG_JSON}). */
    public static final int CHAT_FLAG_LOCAL_JSON = 1 << 6;

    /** Returns {@code true} when {@code phase} is a valid {@code PHASE_*} discriminant. */
    public static boolean isValidPhase(int phase) {
        return phase >= 0 && phase < PHASE_COUNT;
    }

    /**
     * Returns the {@code MHC1} byte offset for {@code target} ({@code INSET_*}), or {@code -1} when
     * out of range. Note {@link #INSET_HEALTH_HEIGHT} sits at {@link #MHC1_INSET_HEALTH_HEIGHT_OFF}
     * (after the crosshair offset pair at {@code 152..159}).
     */
    public static int mhc1InsetOffset(int target) {
        return switch (target) {
            case INSET_BOSSBAR_TOP -> MHC1_INSET_BOSSBAR_OFF;
            case INSET_EFFECTS_TOP -> MHC1_INSET_EFFECTS_OFF;
            case INSET_SUBTITLES_BOTTOM -> MHC1_INSET_SUBTITLES_OFF;
            case INSET_HEALTH_HEIGHT -> MHC1_INSET_HEALTH_HEIGHT_OFF;
            case INSET_CHAT -> MHC1_INSET_CHAT_OFF;
            default -> -1;
        };
    }

    /** Clamps a HUD inset offset into {@code 0..=INSET_MAX_PX}. */
    public static int clampInset(int px) {
        if (px <= 0) {
            return 0;
        }
        return Math.min(px, INSET_MAX_PX);
    }

    /** Clamps a signed HUD inset offset (such as {@link #INSET_CHAT}) into {@code -INSET_MAX_PX..=INSET_MAX_PX}. */
    public static int clampSignedInset(int px) {
        if (px <= -INSET_MAX_PX) {
            return -INSET_MAX_PX;
        }
        return Math.min(px, INSET_MAX_PX);
    }

    /** Clamps {@code px} for {@code target} (signed for {@link #INSET_CHAT}, non-negative otherwise). */
    public static int clampInsetForTarget(int target, int px) {
        return target == INSET_CHAT ? clampSignedInset(px) : clampInset(px);
    }

    /**
     * Sanitizes a {@code MHC1} crosshair offset component in GUI pixels: non-finite values and
     * {@code -0.0f} fold to {@code +0.0f}, and finite values clamp to
     * {@code [-CROSSHAIR_OFFSET_MAX_PX, +CROSSHAIR_OFFSET_MAX_PX]}.
     */
    public static float sanitizeCrosshairOffset(float px) {
        if (!Float.isFinite(px) || px == 0.0f) {
            return 0.0f;
        }
        if (px <= -CROSSHAIR_OFFSET_MAX_PX) {
            return -CROSSHAIR_OFFSET_MAX_PX;
        }
        if (px >= CROSSHAIR_OFFSET_MAX_PX) {
            return CROSSHAIR_OFFSET_MAX_PX;
        }
        return px;
    }

    /**
     * Sanitizes and packs {@code (dx, dy)} into a single {@code long} ({@code dx} in low 32 bits,
     * {@code dy} in high 32 bits). Returns {@code 0L} if and only if both components are {@code +0.0f}.
     */
    public static long packCrosshairOffset(float dx, float dy) {
        int bx = Float.floatToRawIntBits(sanitizeCrosshairOffset(dx));
        int by = Float.floatToRawIntBits(sanitizeCrosshairOffset(dy));
        return (bx & 0xFFFF_FFFFL) | ((long) by << 32);
    }

    /** Converts Marrow canonical {@code 0xRRGGBBAA} color to Minecraft {@code 0xAARRGGBB}. */
    public static int rgbaToArgb(int rgba) {
        return ((rgba & 0xFF) << 24) | (rgba >>> 8);
    }

    /**
     * Converts Marrow canonical straight-alpha {@code 0xRRGGBBAA} color to premultiplied
     * {@code 0xAARRGGBB} for {@code GuiPipeline.TEXTURED_PREMULTIPLIED_ALPHA}.
     */
    public static int rgbaToPremultipliedArgb(int rgba) {
        int a = rgba & 0xFF;
        if (a == 255) {
            return rgbaToArgb(rgba);
        }
        if (a == 0) {
            return 0;
        }
        int r = (((rgba >>> 24) & 0xFF) * a + 127) / 255;
        int g = (((rgba >>> 16) & 0xFF) * a + 127) / 255;
        int b = (((rgba >>> 8) & 0xFF) * a + 127) / 255;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * Decodes a {@code CMD_SOUND} {@code SoundSource} ordinal ({@code 0..=10}), or returns
     * {@code -1} when {@link HostAbi#SOUND_HAS_SOURCE} is set with an out-of-range ordinal.
     */
    public static int decodeSoundSourceOrdinal(int flags) {
        if ((flags & HostAbi.SOUND_HAS_SOURCE) != 0) {
            int ord = (flags & HostAbi.SOUND_SOURCE_MASK) >>> HostAbi.SOUND_SOURCE_SHIFT;
            return ord < SOUND_SOURCE_COUNT ? ord : -1;
        }
        if ((flags & HostAbi.SOUND_UI_2D) != 0) {
            return 10; // UI
        }
        if ((flags & HostAbi.SOUND_SRC_PLAYERS) != 0) {
            return 7; // PLAYERS
        }
        return 4; // BLOCKS
    }

    /** Returns {@code true} when {@code CMD_CHAT} {@code flags} marks a strictly local client message. */
    public static boolean isLocalChatCommand(int flags) {
        return (flags & HostAbi.CHAT_FLAG_LOCAL) != 0;
    }

    /**
     * Returns the {@code CLIENT_MSG_*} kind for a local {@code CMD_CHAT} flag word, or {@code -1}
     * if reserved bits are set or the kind is out of range.
     */
    public static int decodeLocalChatKind(int flags) {
        int allowed = HostAbi.CHAT_FLAG_LOCAL | HostAbi.CHAT_LOCAL_KIND_MASK | CHAT_FLAG_LOCAL_JSON;
        if ((flags & HostAbi.CHAT_FLAG_LOCAL) == 0 || (flags & ~allowed) != 0) {
            return -1;
        }
        int kind = flags & HostAbi.CHAT_LOCAL_KIND_MASK;
        return kind < CLIENT_MSG_KIND_COUNT ? kind : -1;
    }

    /** Returns {@code true} when {@code flags} is a valid local {@code CMD_CHAT} flag word carrying {@link #CHAT_FLAG_LOCAL_JSON}. */
    public static boolean isLocalChatJson(int flags) {
        return decodeLocalChatKind(flags) >= 0 && (flags & CHAT_FLAG_LOCAL_JSON) != 0;
    }

    /** Returns the maximum UTF-8 payload byte length for a local {@code CMD_CHAT} flag word. */
    public static int maxLocalChatBytes(int flags) {
        return isLocalChatJson(flags) ? CLIENT_MSG_JSON_MAX_BYTES : CLIENT_MSG_MAX_BYTES;
    }

    /** Encodes a 56-byte {@code HudPhaseContext} into {@code dst[off..off+56)}. */
    public static boolean encodePhaseContext(
        byte[] dst,
        int off,
        int phase,
        int flags,
        int guiWidth,
        int guiHeight,
        int guiTicks,
        int x,
        int y,
        int rowHeight,
        int regenHeartIndex,
        int health,
        int displayHealth,
        int absorption,
        int vehicleMaxHearts,
        float maxHealth,
        float partialTick
    ) {
        if (dst == null || off < 0 || off > dst.length - HUD_PHASE_CONTEXT_BYTES
            || !isValidPhase(phase) || (flags & ~PHASE_FLAG_MASK) != 0) {
            return false;
        }
        float mh = Float.isFinite(maxHealth) ? maxHealth : 0.0f;
        float pt = Float.isFinite(partialTick) ? partialTick : 0.0f;
        dst[off] = (byte) phase;
        dst[off + 1] = (byte) flags;
        putLe16(dst, off + 2, 0);
        putLe32(dst, off + 4, guiWidth);
        putLe32(dst, off + 8, guiHeight);
        putLe32(dst, off + 12, guiTicks);
        putLe32(dst, off + 16, x);
        putLe32(dst, off + 20, y);
        putLe32(dst, off + 24, rowHeight);
        putLe32(dst, off + 28, regenHeartIndex);
        putLe32(dst, off + 32, health);
        putLe32(dst, off + 36, displayHealth);
        putLe32(dst, off + 40, absorption);
        putLe32(dst, off + 44, vehicleMaxHearts);
        putLe32(dst, off + 48, Float.floatToRawIntBits(mh));
        putLe32(dst, off + 52, Float.floatToRawIntBits(pt));
        return true;
    }

    /** Encodes a 40-byte {@code TabHeartsContext} into {@code dst[off..off+40)}. */
    public static boolean encodeTabHeartsContext(
        byte[] dst,
        int off,
        long uuidHi,
        long uuidLo,
        int x,
        int y,
        int width,
        int score,
        int displayScore,
        int flags
    ) {
        if (dst == null || off < 0 || off > dst.length - TAB_HEARTS_CONTEXT_BYTES
            || width < 0 || (flags & ~PHASE_FLAG_MASK) != 0) {
            return false;
        }
        putLe64(dst, off, uuidHi);
        putLe64(dst, off + 8, uuidLo);
        putLe32(dst, off + 16, x);
        putLe32(dst, off + 20, y);
        putLe32(dst, off + 24, width);
        putLe32(dst, off + 28, score);
        putLe32(dst, off + 32, displayScore);
        putLe32(dst, off + 36, flags);
        return true;
    }

    /** Encodes a 104-byte {@code HudBarsInfo} into {@code dst[off..off+104)}. */
    public static boolean encodeHudBars(
        byte[] dst,
        int off,
        int flags,
        int guiTicks,
        int guiWidth,
        int guiHeight,
        int guiScale,
        int hotbarLeft,
        int hotbarTop,
        int healthLeft,
        int healthTop,
        int healthRowHeight,
        int regenHeartIndex,
        int health,
        int displayHealth,
        int absorption,
        float healthMax,
        int armorLeft,
        int armorTop,
        int armorValue,
        int foodRight,
        int foodTop,
        int airTop,
        int vehicleMaxHearts,
        float attackStrengthScale,
        int mainArm,
        int attackIndicator,
        long cameraEntityId
    ) {
        if (dst == null || off < 0 || off > dst.length - HUD_BARS_INFO_BYTES
            || (flags & ~BAR_FLAG_MASK) != 0
            || mainArm < 0 || mainArm > MAIN_ARM_RIGHT
            || attackIndicator < 0 || attackIndicator > ATTACK_INDICATOR_HOTBAR) {
            return false;
        }
        float hm = Float.isFinite(healthMax) && healthMax >= 0.0f ? healthMax : 0.0f;
        float atk = Float.isFinite(attackStrengthScale)
            ? Math.max(0.0f, Math.min(1.0f, attackStrengthScale))
            : 1.0f;
        putLe32(dst, off, flags);
        putLe32(dst, off + 4, guiTicks);
        putLe32(dst, off + 8, guiWidth);
        putLe32(dst, off + 12, guiHeight);
        putLe32(dst, off + 16, guiScale);
        putLe32(dst, off + 20, hotbarLeft);
        putLe32(dst, off + 24, hotbarTop);
        putLe32(dst, off + 28, healthLeft);
        putLe32(dst, off + 32, healthTop);
        putLe32(dst, off + 36, healthRowHeight);
        putLe32(dst, off + 40, regenHeartIndex);
        putLe32(dst, off + 44, health);
        putLe32(dst, off + 48, displayHealth);
        putLe32(dst, off + 52, absorption);
        putLe32(dst, off + 56, Float.floatToRawIntBits(hm));
        putLe32(dst, off + 60, armorLeft);
        putLe32(dst, off + 64, armorTop);
        putLe32(dst, off + 68, armorValue);
        putLe32(dst, off + 72, foodRight);
        putLe32(dst, off + 76, foodTop);
        putLe32(dst, off + 80, airTop);
        putLe32(dst, off + 84, vehicleMaxHearts);
        putLe32(dst, off + 88, Float.floatToRawIntBits(atk));
        dst[off + 92] = (byte) mainArm;
        dst[off + 93] = (byte) attackIndicator;
        putLe16(dst, off + 94, 0);
        putLe64(dst, off + 96, cameraEntityId);
        return true;
    }

    /**
     * Validates framing of a packed {@code MHP1} draw-command stream in {@code buf[0..cmdBytes)}.
     * Returns the validated command count, or {@code -1} on any truncated, unknown, or malformed record.
     */
    public static int validateStream(byte[] buf, int cmdBytes, int expectedCount) {
        if (buf == null || cmdBytes < 0 || cmdBytes > MHP1_STREAM_CAP || cmdBytes > buf.length
            || expectedCount < 0) {
            return -1;
        }
        int pos = 0;
        int count = 0;
        while (pos < cmdBytes) {
            if (cmdBytes - pos < MHP_CMD_HDR_BYTES) {
                return -1;
            }
            int kind = buf[pos] & 0xFF;
            int flags = buf[pos + 1] & 0xFF;
            int pad = (buf[pos + 2] & 0xFF) | ((buf[pos + 3] & 0xFF) << 8);
            int recLen = Xxh64.le32(buf, pos + 4);
            if (pad != 0 || recLen < MHP_CMD_HDR_BYTES || recLen > cmdBytes - pos) {
                return -1;
            }
            boolean ok = switch (kind) {
                case CMD_FILL -> recLen == CMD_FILL_BYTES;
                case CMD_SPRITE -> recLen == CMD_SPRITE_BYTES && (flags & ~SPRITE_TRANSFORM_MASK) == 0;
                case CMD_TEXT -> {
                    if (recLen < CMD_TEXT_HDR_BYTES) {
                        yield false;
                    }
                    int tlen = Xxh64.le32(buf, pos + 24);
                    yield tlen >= 0 && tlen <= MHP_MAX_TEXT_BYTES && CMD_TEXT_HDR_BYTES + tlen == recLen;
                }
                case CMD_ITEM -> {
                    if (recLen < CMD_ITEM_HDR_BYTES) {
                        yield false;
                    }
                    int ilen = Xxh64.le32(buf, pos + 52);
                    yield ilen >= 0 && ilen <= MHP_MAX_ITEM_ID_BYTES && CMD_ITEM_HDR_BYTES + ilen == recLen;
                }
                case CMD_PUSH_CLIP -> recLen == CMD_PUSH_CLIP_BYTES;
                case CMD_POP_CLIP -> recLen == CMD_POP_CLIP_BYTES;
                case CMD_PLAYER_HEAD -> recLen == CMD_PLAYER_HEAD_BYTES && (flags & ~PLAYER_HEAD_FLAG_MASK) == 0;
                case CMD_PUSH_POSE -> recLen == CMD_PUSH_POSE_BYTES && flags == 0;
                case CMD_POP_POSE -> recLen == CMD_POP_POSE_BYTES && flags == 0;
                case CMD_GPU_TEX -> recLen == CMD_GPU_TEX_BYTES && (flags & ~GPU_TEX_FLAG_MASK) == 0;
                case CMD_ITEM_EX -> {
                    if (recLen < CMD_ITEM_EX_HDR_BYTES || (flags & ~ITEM_EX_FLAG_MASK) != 0) {
                        yield false;
                    }
                    int ilen = Xxh64.le32(buf, pos + 52);
                    yield ilen >= 0 && ilen <= MHP_MAX_ITEM_ID_BYTES && CMD_ITEM_EX_HDR_BYTES + ilen == recLen;
                }
                default -> false;
            };
            if (!ok) {
                return -1;
            }
            pos += recLen;
            count++;
        }
        return count == expectedCount ? count : -1;
    }

    /**
     * Reads PNG {@code IHDR} width and height from the first 24 bytes of a PNG buffer.
     * Returns {@code ((long) width << 32) | (height & 0xFFFF_FFFFL)}, or {@code 0L} when invalid.
     */
    public static long readPngDimensions(byte[] png, int len) {
        if (png == null || len < 24 || png.length < 24) {
            return 0L;
        }
        if ((png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G'
            || png[4] != 0x0D || png[5] != 0x0A || png[6] != 0x1A || png[7] != 0x0A) {
            return 0L;
        }
        if (png[12] != 'I' || png[13] != 'H' || png[14] != 'D' || png[15] != 'R') {
            return 0L;
        }
        int w = ((png[16] & 0xFF) << 24) | ((png[17] & 0xFF) << 16) | ((png[18] & 0xFF) << 8) | (png[19] & 0xFF);
        int h = ((png[20] & 0xFF) << 24) | ((png[21] & 0xFF) << 16) | ((png[22] & 0xFF) << 8) | (png[23] & 0xFF);
        if (w <= 0 || h <= 0 || w > 16_384 || h > 16_384) {
            return 0L;
        }
        return (((long) w) << 32) | (h & 0xFFFF_FFFFL);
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
}
