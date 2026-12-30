package com.marrow.hostcore;

/**
 * Shared opcode and wire-limit constants for the synchronous, bounded host-query FFM upcall
 * registered via host-only {@value #CTL_HOST_QUERY_FN}.
 *
 * <p>Signature: {@code long query(int op, long inPtr, int inLen, long outPtr, int outCap)}.
 * Handlers run on the calling JVM thread inside a non-critical {@code marrow_dispatch} downcall,
 * must never throw past the FFM boundary, and must never re-enter {@code marrow_dispatch} or
 * {@code marrow_set_config}.
 */
public final class HostQueryCodec {
    /** Host-only {@code marrow_set_config} control key carrying the 8-byte LE upcall stub address (empty clears). */
    public static final String CTL_HOST_QUERY_FN = "marrow.ctl.host_query_fn";
    /** Host-only {@code marrow_set_config} control key clearing the native {@code MCP1} delta cache (8-byte LE epoch or empty). */
    public static final String CTL_COMPONENT_RESET = "marrow.ctl.component_reset";
    /** Host-only {@code marrow_set_config} control key publishing the monotonic datapack revision (8-byte LE). */
    public static final String CTL_DATA_REVISION = "marrow.ctl.data_revision";

    /** Hard upper bound on any single upcall input or output buffer ({@code 16 MiB}). */
    public static final int MAX_BUFFER_BYTES = 16 * 1024 * 1024;
    /** Maximum canonical {@code MCP1} byte length accepted by {@link #OP_COMPONENT_INTERN_CLIENT} ({@code 256 KiB}). */
    public static final int CLIENT_INTERN_MAX_BYTES = 262_144;
    /** Maximum canonical {@code MCP1} byte length accepted by {@link #OP_COMPONENT_PREVIEW_CLIENT} ({@code 1 MiB}). */
    public static final int CLIENT_PREVIEW_MAX_BYTES = ComponentInternBridge.MAX_PATCH_BYTES;
    /** Maximum live entries in the ephemeral client-only preview LRU cache. */
    public static final int CLIENT_PREVIEW_MAX_ENTRIES = 16;
    /** Maximum total canonical {@code MCP1} bytes in the ephemeral client-only preview cache ({@code 8 MiB}). */
    public static final int CLIENT_PREVIEW_MAX_TOTAL_BYTES = 8 * 1024 * 1024;
    /** Maximum live preview entries per owning mod slot. */
    public static final int CLIENT_PREVIEW_MAX_ENTRIES_PER_SLOT = 8;
    /** Maximum total preview bytes per owning mod slot ({@code 4 MiB}). */
    public static final int CLIENT_PREVIEW_MAX_BYTES_PER_SLOT = 4 * 1024 * 1024;
    /** Maximum newly allocated (non-deduplicated) client preview entries per client frame. */
    public static final int CLIENT_PREVIEW_MAX_NEW_PER_FRAME = 16;
    /** Maximum container/bundle nesting depth accepted for export, client intern, merge, and child-slot interning. */
    public static final int MAX_CONTAINER_DEPTH = 8;
    /** Maximum total nested item stacks visited during container-depth validation. */
    public static final int MAX_CONTAINER_TOTAL_ITEMS = 1024;
    /** Maximum non-empty container/bundle slots returned by {@link #OP_ITEM_CONTAINER_SLOTS}. */
    public static final int MAX_CONTAINER_SLOTS = 256;
    /** Maximum UTF-8 bytes returned by {@link #OP_ITEM_CONTAINER_LOOT_TABLE}. */
    public static final int MAX_LOOT_TABLE_BYTES = 256;
    /** Maximum {@code ItemConsumeEffect} entries returned by {@link #OP_ITEM_CONSUME_EFFECTS}. */
    public static final int MAX_CONSUME_EFFECTS = 32;
    /** Sentinel slot passed to {@link #OP_MENU_ITEM_META} for the cursor-carried stack. */
    public static final int MENU_SLOT_CARRIED = 0xFFFF_FFFE;

    /** {@link #OP_COMPONENT_READ} flag bit 0: strip {@code SeededContainerLoot.seed} recursively and enforce depth cap. */
    public static final int COMPONENT_READ_FLAG_REDACT_LOOT_SEED = 1 << 0;
    /** Return/status code: absent, unknown, invalid, or denied. */
    public static final long ERR_NOT_FOUND = -1L;
    /** Return/status code: exceeds size or container-nesting-depth limit. */
    public static final long ERR_OVERSIZED = -2L;

    /** Read canonical {@code MCP1} or single component payload (chunked, 20-byte response header). */
    public static final int OP_COMPONENT_READ = 1;
    /** Read 24-byte {@code ItemContainerInfo} for {@code meta_id}. */
    public static final int OP_ITEM_CONTAINER_INFO = 2;
    /** Read paginated 32-byte {@code ContainerSlot} entries for {@code meta_id} (8-byte header). */
    public static final int OP_ITEM_CONTAINER_SLOTS = 3;
    /** Read UTF-8 {@code SeededContainerLoot.lootTable().identifier()} for {@code meta_id} (never seed). */
    public static final int OP_ITEM_CONTAINER_LOOT_TABLE = 4;
    /** Read 32-byte {@code ItemFoodInfo} for {@code (item_hash, meta_id)}. */
    public static final int OP_ITEM_FOOD = 5;
    /** Read 24-byte {@code ItemConsumeEffect} entries for {@code (item_hash, meta_id)} (4-byte count header). */
    public static final int OP_ITEM_CONSUME_EFFECTS = 6;
    /** Read 36-byte {@code ItemDetails} summary for {@code (item_hash, meta_id)}. */
    public static final int OP_ITEM_DETAILS_FOR = 7;
    /** Read 12-byte {@code ItemEnchantment} entries for {@code (item_hash, meta_id)} (4-byte count header). */
    public static final int OP_ITEM_ENCHANTMENTS_FOR = 8;
    /** Read UTF-8 {@code ITEM_TEXT_*} field for {@code (item_hash, meta_id)} (8-byte header). */
    public static final int OP_ITEM_TEXT_FOR = 9;
    /** Lazily intern and return {@code meta_id} for an open client menu slot (or {@link #MENU_SLOT_CARRIED}). */
    public static final int OP_MENU_ITEM_META = 10;
    /** Validate, redact loot seeds, and intern a client-side canonical {@code MCP1} patch. */
    public static final int OP_COMPONENT_INTERN_CLIENT = 11;
    /** Merge canonical {@code overlay_mcp1} onto {@code base_meta_id}, validate, and intern synchronously. */
    public static final int OP_COMPONENT_MERGE = 12;
    /** Atomically extract matching items from a {@code count == 1} container/bundle in a player inventory slot. */
    public static final int OP_PLAYER_SLOT_CONTAINER_EXTRACT = 13;
    /** Read active 56-byte {@code TooltipContext} during {@code HOOK_ITEM_TOOLTIP}. */
    public static final int OP_TOOLTIP_CONTEXT = 14;
    /** OR {@code TT_SUPPRESS_*} bits into the active {@code HOOK_ITEM_TOOLTIP} session. */
    public static final int OP_TOOLTIP_SUPPRESS = 15;
    /** Append a styled line to the active {@code HOOK_ITEM_TOOLTIP} session. */
    public static final int OP_TOOLTIP_ADD_LINE = 16;
    /** Add an embedded {@code ClientTooltipComponent} (or {@code (0, 0)} tracker) to the active tooltip. */
    public static final int OP_TOOLTIP_ADD_COMPONENT = 17;
    /** Set the dynamic display name override for the active {@code HOOK_ITEM_TOOLTIP} session. */
    public static final int OP_TOOLTIP_SET_NAME = 18;
    /** Read 32-byte same-frame {@code TooltipPlacement} for {@code slot_tag}. */
    public static final int OP_TOOLTIP_PLACED_RECT = 19;
    /** Lock or unlock a container slot's vanilla tooltip. */
    public static final int OP_TOOLTIP_LOCK_SLOT = 20;
    /** Query encoded vanilla tooltip lines for {@code (item_hash, meta_id)} with hook suppressed. */
    public static final int OP_ITEM_TOOLTIP_LINES = 21;
    /** Queue a one-shot vanilla item tooltip for {@code (item_hash, meta_id, count, x, y)}. */
    public static final int OP_TOOLTIP_SHOW_ITEM = 22;
    /** Read active 48-byte {@code ItemStackClickContext} during slot-stacking {@code HOOK_ITEM_ACTION}. */
    public static final int OP_ITEM_STACK_CLICK_CONTEXT = 23;
    /** Stage (32 bytes) or clear (0 bytes) {@code ItemStackClickResult} for active slot stacking. */
    public static final int OP_ITEM_STACK_CLICK_SET_RESULT = 24;
    /** List stacked {@code ResourceManager} resources matching {@code (domain, dir_prefix, suffix)} (chunked, 20-byte header). */
    public static final int OP_DATA_LIST_RESOURCES = 25;
    /** Read one stacked {@code ResourceManager} resource layer {@code (domain, id, stack_index)} (chunked, 20-byte header). */
    public static final int OP_DATA_READ_RESOURCE = 26;
    /** Read packed {@code MobCategory} + flags bytes for {@code BuiltInRegistries.ENTITY_TYPE} (4-byte total header). */
    public static final int OP_ENTITY_TYPE_CATEGORIES = 27;
    /** Maximum entries returned by {@link #OP_ENTITY_TYPE_CATEGORIES}. */
    public static final int MAX_ENTITY_TYPE_CATEGORIES = 65_536;
    /** Client: read extended 16-byte {@code MenuSlotMetaEx} entries for the open container screen (4-byte total header). */
    public static final int OP_MENU_SLOT_META_EX = 28;
    /** Client: check {@code dst.mayPlace(src.getItem())} on the open container screen (8-byte req, 1-byte bool resp). */
    public static final int OP_MENU_SLOT_MAY_PLACE = 29;
    /** Client: read open container screen/menu/container text by {@code MENU_SCREEN_TEXT_*} kind (4-byte total header). */
    public static final int OP_MENU_SCREEN_TEXT = 30;
    /** Client: read cached creative search-tab sort-order index per open menu slot (4-byte total header). */
    public static final int OP_MENU_ITEM_CREATIVE_ORDER = 31;
    /** Server: read 24-byte {@code ServerMenuInfo} for a player's open/inventory menu (0 bytes if absent). */
    public static final int OP_PLAYER_MENU_INFO = 32;
    /** Server: read player menu/container class text by {@code SERVER_MENU_TEXT_*} kind (4-byte total header). */
    public static final int OP_PLAYER_MENU_TEXT = 33;
    /** Server: read 32-byte {@code ServerMenuSlot} entries for a player's menu (4-byte total header). */
    public static final int OP_PLAYER_MENU_SLOTS = 34;
    /** Server: atomically permute slots within one container of a player's menu (4-byte i32 result). */
    public static final int OP_PLAYER_MENU_PERMUTE = 35;
    /** Server: collect/stack-fill/transfer slots in a player's menu via {@code Slot.safeInsert} (4-byte i32 result). */
    public static final int OP_PLAYER_MENU_MOVE = 36;
    /** Client: apply snapshot-copied {@code CreativeSlotOp} entries while {@code CreativeModeInventoryScreen} is open. */
    public static final int OP_MENU_CREATIVE_APPLY = 37;
    /** Server: synchronously insert a Blood-range {@code (meta_id, MCP1)} entry into {@link ComponentInternBridge} (1-byte bool result). */
    public static final int OP_COMPONENT_INTERN_BLOOD = 38;
    /** Common: atomically write a sandboxed export file under {@code <gameDir>/exports/<mod_id>/} ({@code .png} client-only; 4-byte i32 result). */
    public static final int OP_FILES_WRITE_EXPORT = 39;
    /** Client: read ordered 20-byte {@code CreativeTabEntry} records for a tab ({@code 0} = search tab; 4-byte i32 total header). */
    public static final int OP_CREATIVE_TAB_STACKS = 40;
    /** Client: parse, validate, and intern an SNBT {@code custom_data} or {@code DataComponentPatch} (4-byte meta_id result). */
    public static final int OP_COMPONENT_INTERN_SNBT_CLIENT = 41;
    /** Client: read ordered 16-byte {@code SelectableRecipeEntry} records for an open {@code StonecutterMenu} (4-byte u32 total header). */
    public static final int OP_MENU_SELECTABLE_RECIPES = 42;
    /** Common: atomically write a sandboxed UTF-8 {@code .json} file ({@code <= 1 MiB}) under {@code <gameDir>/config/<mod_id>/} (4-byte i32 result). */
    public static final int OP_FILES_WRITE_CONFIG = 43;
    /** Client: read styled text runs (or signed-in account name/UUID) for {@code Ui.client_text} (4-byte u32 total header). */
    public static final int OP_CLIENT_TEXT = 44;
    /** Client: hide one displayed chat or system message by its {@code MHD1} sequence number (8-byte u64 req, 1-byte bool resp). */
    public static final int OP_HIDE_CLIENT_MESSAGE = 45;
    /** Client: read the objective name and every score of one display slot (4-byte u32 total header). */
    public static final int OP_SCOREBOARD = 46;
    /** Client: read and optionally set one allowlisted vanilla client option by its {@code options.txt} key. */
    public static final int OP_CLIENT_OPTION = 47;
    /** Client: read the 64x64 RGBA8 skin of one listed or signed-in player (model byte + pixels). */
    public static final int OP_PLAYER_SKIN = 48;
    /** Client: omit one Unicode scalar-value range from the vanilla sidebar next frame (12-byte req, 1-byte bool resp). */
    public static final int OP_HIDE_SIDEBAR_CHARS = 49;
    /** Client: read the active GUI/HUD frame {@code DeltaTracker} snapshot (0-byte req, 16-byte 4x f32 LE resp). */
    public static final int OP_DELTA_TRACKER = 50;
    /** Client: read the selected trade offer index on the open {@code MerchantScreen} (0-byte req, 4-byte u32 LE resp or {@link #ERR_NOT_FOUND}). */
    public static final int OP_MENU_SELECTED_OFFER = 51;
    /** Common: query whether an {@code EntityType} (by {@code xxh64("ns:path", 0)}) is living (8-byte u64 LE req, 1-byte bool resp). */
    public static final int OP_ENTITY_TYPE_IS_LIVING = 52;
    /** Client: hide one registered item data component's vanilla tooltip lines during {@code HOOK_ITEM_TOOLTIP} (8-byte u64 LE req, 1-byte bool resp). */
    public static final int OP_TOOLTIP_HIDE_COMPONENT = 53;
    /** Client: read the active vanilla {@code Hud} title timing (0-byte req, 16-byte 4x u32 LE resp or {@link #ERR_NOT_FOUND}). */
    public static final int OP_TITLE_STATE = 54;
    /** Client: read the root {@code TranslatableContents} key of a retained displayed message (8-byte u64 seq req, 4-byte u32 total header + UTF-8 bytes or {@link #ERR_NOT_FOUND}). */
    public static final int OP_CLIENT_MESSAGE_KEY = 55;

    /** Request byte size for {@link #OP_CLIENT_MESSAGE_KEY}: one little-endian {@code u64} message {@code seq}. */
    public static final int CLIENT_MESSAGE_KEY_REQ_BYTES = 8;
    /** Reply header byte size for {@link #OP_CLIENT_MESSAGE_KEY}: one little-endian {@code u32} full retained UTF-8 byte length. */
    public static final int CLIENT_MESSAGE_KEY_REPLY_HDR_BYTES = 4;
    /** Maximum retained UTF-8 byte length of a root translation key for {@link #OP_CLIENT_MESSAGE_KEY}. */
    public static final int CLIENT_MESSAGE_KEY_MAX_BYTES = 256;

    /** Client: set or clear one per-slot player-list ping text override (28..60-byte req, 1-byte bool resp). */
    public static final int OP_SET_TAB_PING_TEXT = 56;
    /** Common: read an {@code EntityType}'s default base attribute value (16-byte {@code type_hash, attr_hash} req, 9-byte {@code present:u8, value_bits:u64} resp). */
    public static final int OP_ENTITY_ATTR_DEFAULT = 57;

    /** Request byte size for {@link #OP_ENTITY_ATTR_DEFAULT}: {@code type_hash: u64 LE, attr_hash: u64 LE}. */
    public static final int ENTITY_ATTR_DEFAULT_REQ_BYTES = 16;
    /** Reply byte size for {@link #OP_ENTITY_ATTR_DEFAULT}: {@code present: u8} ({@code 0}/{@code 1}) + {@code value_bits: u64 LE}. */
    public static final int ENTITY_ATTR_DEFAULT_REPLY_BYTES = 9;
    /** Read static {@code MobEffect} registry metadata ({@code Data.effect_info}, both-side, read-only). */
    public static final int OP_EFFECT_INFO = 58;
    /** Request byte size for {@link #OP_EFFECT_INFO}: {@code effect_hash: u64 LE}. */
    public static final int EFFECT_INFO_REQ_BYTES = 8;
    /** Reply byte size for {@link #OP_EFFECT_INFO}: {@code present: u8, category: u8, instant: u8, reserved: u8, color_rgba: u32 LE}. */
    public static final int EFFECT_INFO_REPLY_BYTES = 8;
    /** Client: read one full-row page of a display slot's sorted scoreboard ({@code Ui.scoreboard_page}). */
    public static final int OP_SCOREBOARD_PAGE = 59;
    /** Request byte size for {@link #OP_SCOREBOARD_PAGE}: {@code slot: u8, zero: [u8; 3], want: u32, first_entry: u32, zero2: u32}. */
    public static final int SCOREBOARD_PAGE_REQ_BYTES = 16;
    /** Reply header byte size for {@link #OP_SCOREBOARD_PAGE}: {@code status: u32, written: u32, next_entry: u32}. */
    public static final int SCOREBOARD_PAGE_REPLY_HDR_BYTES = 12;
    /** Maximum payload bytes returned by one {@link #OP_SCOREBOARD_PAGE} call ({@code 64 KiB - 12}). */
    public static final int SCOREBOARD_PAGE_MAX_BYTES = 65524;
    /** {@link #OP_SCOREBOARD_PAGE} status: no objective displayed in the slot. */
    public static final int SCOREBOARD_PAGE_STATUS_ABSENT = 0;
    /** {@link #OP_SCOREBOARD_PAGE} status: page copied. */
    public static final int SCOREBOARD_PAGE_STATUS_OK = 1;
    /** {@link #OP_SCOREBOARD_PAGE} status: buffer cannot hold header (plus one remaining entry). */
    public static final int SCOREBOARD_PAGE_STATUS_TOO_SMALL = 2;
    /** {@link #OP_SCOREBOARD_PAGE} status: {@code first_entry} exceeds total entry count. */
    public static final int SCOREBOARD_PAGE_STATUS_OUT_OF_RANGE = 3;
    /** Internal: lazily allocate a sideband ring (or pair) on first use without re-entrant {@code setConfig}. */
    public static final int OP_ENSURE_SIDEBAND_RING = 60;
    /** Request byte size for {@link #OP_ENSURE_SIDEBAND_RING}: {@code kind: u32}. */
    public static final int ENSURE_SIDEBAND_REQ_BYTES = 4;
    /** Reply byte size for {@link #OP_ENSURE_SIDEBAND_RING}: {@code addr0, len0, addr1, len1} (all {@code u64} LE). */
    public static final int ENSURE_SIDEBAND_REPLY_BYTES = 32;
    /** {@link #OP_ENSURE_SIDEBAND_RING} kind: {@code MWQ1} async world-query req/resp rings. */
    public static final int SIDEBAND_KIND_WORLD_QUERY = 1;
    /** {@link #OP_ENSURE_SIDEBAND_RING} kind: {@code MBN1} bulk-net tx/rx rings. */
    public static final int SIDEBAND_KIND_BULK_NET = 2;
    /** {@link #OP_ENSURE_SIDEBAND_RING} kind: {@code MLN1} lossy-net tx/rx rings. */
    public static final int SIDEBAND_KIND_LOSSY_NET = 3;
    /** {@link #OP_ENSURE_SIDEBAND_RING} kind: client-only {@code MLD1} LOD command ring. */
    public static final int SIDEBAND_KIND_LOD_CMD = 4;
    /** {@link #OP_ENSURE_SIDEBAND_RING} kind: client-only 3-frame shared {@code MRHI} staging arena. */
    public static final int SIDEBAND_KIND_MRHI_ARENA = 5;
    /** {@link #OP_ENSURE_SIDEBAND_RING} kind: {@code MRS1} redstone action ring (watches and writes). */
    public static final int SIDEBAND_KIND_REDSTONE_ACTION = 6;
    /** Client: lazily look up one non-ASCII glyph in vanilla {@code font/include/unifont.json} {@code unihex} zips. */
    public static final int OP_UNIHEX_GLYPH = 61;
    /** Request byte size for {@link #OP_UNIHEX_GLYPH}: {@code codepoint: u32} LE. */
    public static final int UNIHEX_GLYPH_REQ_BYTES = 4;
    /** Reply header byte size for {@link #OP_UNIHEX_GLYPH}: {@code flags: u8, ov_left: u8, ov_right: u8, line_len: u8}. */
    public static final int UNIHEX_GLYPH_REPLY_HDR_BYTES = 4;
    /** Maximum ASCII {@code .hex} line length returned by {@link #OP_UNIHEX_GLYPH} ({@code 6 + 1 + 128}). */
    public static final int UNIHEX_GLYPH_MAX_LINE_BYTES = 135;
    /** Maximum reply byte size for {@link #OP_UNIHEX_GLYPH} ({@code 4 + 135}). */
    public static final int UNIHEX_GLYPH_MAX_REPLY_BYTES = UNIHEX_GLYPH_REPLY_HDR_BYTES + UNIHEX_GLYPH_MAX_LINE_BYTES;
    /** {@link #OP_UNIHEX_GLYPH} reply flag bit 0: {@code ov_left..=ov_right} carries a matching {@code size_overrides} entry. */
    public static final int UNIHEX_FLAG_HAS_OVERRIDE = 1;
    /** Client: read effective JVM {@code Locale.Category.FORMAT} {@code DecimalFormatSymbols} (no locale ID exposed). */
    public static final int OP_NUMBER_FORMAT_SYMBOLS = 62;
    /** Reply byte size for {@link #OP_NUMBER_FORMAT_SYMBOLS}: {@code decimal, grouping, minus, zero_digit} ({@code 4 x u32} LE). */
    public static final int NUMBER_FORMAT_SYMBOLS_REPLY_BYTES = 16;
    /** Client: read active block-breaking overlays from {@code ClientLevel.destructionProgress()}. */
    public static final int OP_BREAKING_OVERLAYS = 63;
    /** Ephemeral client-only {@code MCP1} preview intern ({@code slot:u32} + canonical {@code MCP1} up to 1 MiB -> {@code meta_id:u32}). */
    public static final int OP_COMPONENT_PREVIEW_CLIENT = 64;
    /** Request byte size for {@link #OP_BREAKING_OVERLAYS}: {@code max_entries: u32} LE. */
    public static final int BREAKING_OVERLAYS_REQ_BYTES = 4;
    /** Reply header byte size for {@link #OP_BREAKING_OVERLAYS}: {@code total: u32, written: u32} LE. */
    public static final int BREAKING_OVERLAYS_RESP_HDR_BYTES = 8;
    /** Entry byte size for {@link #OP_BREAKING_OVERLAYS}: {@code breaker_id:i32, x:i32, y:i32, z:i32, stage:u8, pad:[u8;3]}. */
    public static final int BREAKING_OVERLAY_ENTRY_BYTES = 20;
    /** Maximum entries returned per {@link #OP_BREAKING_OVERLAYS} call. */
    public static final int BREAKING_OVERLAYS_MAX = 256;

    /**
     * Encodes {@code DecimalFormatSymbols.getInstance(locale)} (decimal, grouping, minus, zero digit)
     * as four little-endian {@code u32} Unicode scalar values into {@code out[0..16)}.
     * Returns {@link #NUMBER_FORMAT_SYMBOLS_REPLY_BYTES} or {@link #ERR_NOT_FOUND} on invalid input/surrogates.
     */
    public static long encodeNumberFormatSymbols(java.util.Locale locale, byte[] out) {
        if (locale == null || out == null || out.length < NUMBER_FORMAT_SYMBOLS_REPLY_BYTES) {
            return ERR_NOT_FOUND;
        }
        java.text.DecimalFormatSymbols dfs = java.text.DecimalFormatSymbols.getInstance(locale);
        char dec = dfs.getDecimalSeparator();
        char grp = dfs.getGroupingSeparator();
        char min = dfs.getMinusSign();
        char zero = dfs.getZeroDigit();
        if (Character.isSurrogate(dec) || Character.isSurrogate(grp)
            || Character.isSurrogate(min) || Character.isSurrogate(zero)) {
            return ERR_NOT_FOUND;
        }
        HostCallCodec.putLe32(out, 0, dec);
        HostCallCodec.putLe32(out, 4, grp);
        HostCallCodec.putLe32(out, 8, min);
        HostCallCodec.putLe32(out, 12, zero);
        return NUMBER_FORMAT_SYMBOLS_REPLY_BYTES;
    }

    /** Fixed request header byte size for {@link #OP_SET_TAB_PING_TEXT}: {@code owner_slot: u32, uuid_hi: u64, uuid_lo: u64, rgba: u32, flags: u32}. */
    public static final int SET_TAB_PING_TEXT_REQ_HDR_BYTES = 28;
    /** Reply byte size for {@link #OP_SET_TAB_PING_TEXT}: one boolean byte ({@code 0} or {@code 1}). */
    public static final int SET_TAB_PING_TEXT_REPLY_BYTES = 1;
    /** Maximum UTF-8 byte length of a {@link #OP_SET_TAB_PING_TEXT} label. */
    public static final int TAB_PING_TEXT_MAX_BYTES = 32;
    /** Maximum active {@link #OP_SET_TAB_PING_TEXT} overrides kept across all mod slots. */
    public static final int TAB_PING_TEXT_MAX_ENTRIES = 256;
    /** {@link #OP_SET_TAB_PING_TEXT} flag: replace vanilla's ping bars with the custom text. */
    public static final int TAB_PING_FLAG_NONE = 0;
    /** {@link #OP_SET_TAB_PING_TEXT} flag bit 0: keep vanilla's 10x8 ping bars and draw the text to their left. */
    public static final int TAB_PING_FLAG_KEEP_BARS = 1 << 0;
    /** Bitmask of all valid {@link #OP_SET_TAB_PING_TEXT} flag bits. */
    public static final int TAB_PING_FLAGS_MASK = TAB_PING_FLAG_KEEP_BARS;

    /** Request byte size for {@link #OP_TITLE_STATE} (empty). */
    public static final int TITLE_STATE_REQ_BYTES = 0;
    /** Reply byte size for {@link #OP_TITLE_STATE}: 4 little-endian {@code u32} values ({@code ticks_left, fade_in, stay, fade_out}). */
    public static final int TITLE_STATE_REPLY_BYTES = 16;

    /** Request byte size for {@link #OP_TOOLTIP_HIDE_COMPONENT}: one little-endian {@code u64} {@code component_hash}. */
    public static final int TOOLTIP_HIDE_COMPONENT_REQ_BYTES = 8;
    /** Reply byte size for {@link #OP_TOOLTIP_HIDE_COMPONENT}: one boolean byte ({@code 0} or {@code 1}). */
    public static final int TOOLTIP_HIDE_COMPONENT_REPLY_BYTES = 1;

    /** Request byte size for {@link #OP_ENTITY_TYPE_IS_LIVING}: one little-endian {@code u64} entity type hash. */
    public static final int ENTITY_TYPE_IS_LIVING_REQ_BYTES = 8;
    /** Reply byte size for {@link #OP_ENTITY_TYPE_IS_LIVING}: {@code 1} when living, {@code 0} otherwise. */
    public static final int ENTITY_TYPE_IS_LIVING_REPLY_BYTES = 1;

    /** Request byte size for {@link #OP_MENU_SELECTED_OFFER} (empty). */
    public static final int MENU_SELECTED_OFFER_REQ_BYTES = 0;
    /** Reply byte size for {@link #OP_MENU_SELECTED_OFFER}: one little-endian {@code u32} offer index. */
    public static final int MENU_SELECTED_OFFER_REPLY_BYTES = 4;

    /** Request byte size for {@link #OP_DELTA_TRACKER} (empty). */
    public static final int DELTA_TRACKER_REQ_BYTES = 0;
    /** Reply byte size for {@link #OP_DELTA_TRACKER}: 4 little-endian {@code f32} values. */
    public static final int DELTA_TRACKER_REPLY_BYTES = 16;

    /** Request byte size for {@link #OP_HIDE_SIDEBAR_CHARS}: {@code owner_slot: u32, first: u32, last: u32}. */
    public static final int HIDE_SIDEBAR_CHARS_REQ_BYTES = 12;

    /** Request byte size for {@link #OP_PLAYER_SKIN}: {@code uuid_hi: u64, uuid_lo: u64}. */
    public static final int PLAYER_SKIN_REQ_BYTES = 16;
    /** Reply byte size for {@link #OP_PLAYER_SKIN}: {@code model: u8} + {@code 64 * 64 * 4} RGBA8 bytes. */
    public static final int PLAYER_SKIN_REPLY_BYTES = 1 + 64 * 64 * 4;

    /** Request byte size for {@link #OP_CLIENT_TEXT}: {@code source: u8, zero: [u8; 3], want: u32, index: u64}. */
    public static final int CLIENT_TEXT_REQ_BYTES = 16;
    /** Maximum encoded run bytes copied by a single {@link #OP_CLIENT_TEXT} reply ({@code 64 KiB - 4}). */
    public static final int CLIENT_TEXT_MAX_BYTES = 65_532;

    /** Byte stride of one {@code (item_hash: u64, meta_id: u32, tab_hash: u64)} record in {@link #OP_CREATIVE_TAB_STACKS}. */
    public static final int CREATIVE_TAB_ENTRY_BYTES = 20;
    /** Maximum {@code CreativeTabEntry} records returned in a single {@link #OP_CREATIVE_TAB_STACKS} page. */
    public static final int CREATIVE_TAB_STACKS_MAX_PAGE = 4096;
    /** Byte stride of one {@code (result_hash: u64, result_count: u32, flags: u32)} record in {@link #OP_MENU_SELECTABLE_RECIPES}. */
    public static final int SELECTABLE_RECIPE_BYTES = 16;
    /** Maximum {@code SelectableRecipeEntry} records returned by {@link #OP_MENU_SELECTABLE_RECIPES}. */
    public static final int SELECTABLE_RECIPES_MAX = 4096;
    /** {@link #OP_MENU_SELECTABLE_RECIPES} flag bit 0: entry matches {@code StonecutterMenu.getSelectedRecipeIndex()}. */
    public static final int SELECTABLE_RECIPE_FLAG_SELECTED = 1 << 0;

    /** Extended menu and server-menu wire sizes, flags, and error codes matching {@code packages/sdk/menu_ex.blood}. */
    public static final int MENU_SLOT_META_EX_BYTES = 16;
    public static final int SERVER_MENU_INFO_BYTES = 24;
    public static final int SERVER_MENU_SLOT_BYTES = 32;
    public static final int CREATIVE_SLOT_OP_BYTES = 6;
    public static final int CREATIVE_SLOT_OP_MAX = 64;
    public static final int MENU_TEXT_MAX_BYTES = 2048;
    public static final int CREATIVE_ORDER_ABSENT = 0x7FFF_FFFF;

    public static final int MENU_SLOT_EX_SINGLE_ITEM = 1 << 0;
    public static final int MENU_SLOT_EX_MAY_PLACE_GENERIC = 1 << 1;
    public static final int MENU_SLOT_EX_WRAPPED = 1 << 2;
    public static final int MENU_SLOT_EX_DYEABLE = 1 << 3;
    public static final int MENU_SLOT_EX_HAS_DYE = 1 << 4;
    public static final int MENU_SLOT_EX_FLAGS_MASK = 0x1F;

    public static final int MENU_SCREEN_TEXT_PLAYER_INV_TITLE = 0;
    public static final int MENU_SCREEN_TEXT_SCREEN_CLASS = 1;
    public static final int MENU_SCREEN_TEXT_MENU_CLASS = 2;
    public static final int MENU_SCREEN_TEXT_CONTAINER_CLASS = 3;
    public static final int MENU_SCREEN_TEXT_CONTAINER_SUPERS = 4;
    public static final int MENU_SCREEN_TEXT_KIND_COUNT = 5;

    public static final int SERVER_MENU_TEXT_MENU_CLASS = 0;
    public static final int SERVER_MENU_TEXT_CONTAINER_CLASS = 1;
    public static final int SERVER_MENU_TEXT_CONTAINER_SUPERS = 2;
    public static final int SERVER_MENU_TEXT_KIND_COUNT = 3;

    public static final int SERVER_MENU_FLAG_STILL_VALID = 1 << 0;
    public static final int SERVER_MENU_FLAG_IS_INV_MENU = 1 << 1;
    public static final int SERVER_MENU_FLAG_IS_DEDICATED = 1 << 2;

    public static final int MENU_MOVE_COLLECT_SAME = 1 << 0;
    public static final int MENU_MOVE_ALLOW_EMPTY = 1 << 1;
    public static final int MENU_MOVE_REVERSE_SRC = 1 << 2;
    public static final int MENU_MOVE_VALIDATE_TYPE = 1 << 3;
    public static final int MENU_MOVE_VALIDATE_SIZE = 1 << 4;
    public static final int MENU_MOVE_ABORT_ON_MISMATCH = 1 << 5;
    public static final int MENU_MOVE_FLAGS_MASK = 0x3F;

    public static final int MENU_OP_ERR_NO_PLAYER = -1;
    public static final int MENU_OP_ERR_NO_MENU = -2;
    public static final int MENU_OP_ERR_INVALID_STATE = -3;
    public static final int MENU_OP_ERR_BAD_ARGS = -4;
    public static final int MENU_OP_ERR_FORBIDDEN_SLOT = -5;
    public static final int MENU_OP_ERR_MISMATCH = -6;

    /** Tooltip & slot-stacking wire sizes and limits matching {@code packages/sdk/tooltip.blood}. */
    public static final int TOOLTIP_CONTEXT_BYTES = 56;
    public static final int TOOLTIP_PLACEMENT_BYTES = 32;
    public static final int TOOLTIP_LOCK_REQ_BYTES = 20;
    public static final int TOOLTIP_SHOW_REQ_BYTES = 24;
    public static final int STACK_CLICK_CTX_BYTES = 48;
    public static final int STACK_CLICK_RESULT_BYTES = 32;
    public static final int TOOLTIP_MAX_LINES = 64;
    public static final int TOOLTIP_MAX_LINE_BYTES = 512;
    public static final int TOOLTIP_MAX_TOTAL_LINE_BYTES = 16_384;
    public static final int TOOLTIP_MAX_NAME_BYTES = 256;
    public static final int TOOLTIP_MAX_COMPONENTS = 16;
    /** Maximum distinct item data components hidden via {@link #OP_TOOLTIP_HIDE_COMPONENT} per tooltip. */
    public static final int TOOLTIP_HIDDEN_COMPONENTS_MAX = 64;
    public static final int TOOLTIP_MAX_COMP_DIM = 1024;
    public static final int TOOLTIP_MAX_COMP_CMDS = 256;
    public static final int TOOLTIP_MAX_COMP_BYTES = 16_384;
    public static final int TOOLTIP_MAX_TOTAL_COMP_BYTES = 65_536;
    public static final int TOOLTIP_MAX_ID_BYTES = 256;
    public static final int TOOLTIP_MAX_ITEM_LABEL_BYTES = 64;
    public static final int TOOLTIP_MAX_QUERY_LINES = 64;
    public static final int TOOLTIP_MAX_QUERY_BYTES = 16_384;
    public static final float TOOLTIP_TEXT_SCALE_MIN = 0.25f;
    public static final float TOOLTIP_TEXT_SCALE_MAX = 4.0f;

    public static final byte TT_KIND_LINES = 0;
    public static final byte TT_KIND_NAME = 1;
    public static final int TT_FLAG_SHIFT = 1 << 0;
    public static final int TT_FLAG_CTRL = 1 << 1;
    public static final int TT_FLAG_ALT = 1 << 2;
    public static final int TT_FLAG_ADVANCED = 1 << 3;
    public static final int TT_FLAG_CREATIVE = 1 << 4;
    public static final int TT_FLAG_HIDE_TOOLTIP = 1 << 5;
    public static final int TT_FLAG_FROM_SLOT_WIDGET = 1 << 6;
    public static final int TT_FLAG_KEYBOARD_FOCUS = 1 << 7;
    public static final int TT_FLAG_LOCKED = 1 << 8;
    public static final int TT_FLAG_SHOW_ITEM = 1 << 9;
    public static final int TT_FLAG_MASK = 0x03FF;

    public static final int TT_SUPPRESS_CONTAINER = 1 << 0;
    public static final int TT_SUPPRESS_LORE = 1 << 1;
    public static final int TT_SUPPRESS_IMAGE = 1 << 2;
    public static final int TT_SUPPRESS_ALL = 1 << 3;
    public static final int TT_SUPPRESS_CONTAINER_LOOT = 1 << 4;
    public static final int TT_SUPPRESS_MASK = 0x001F;

    public static final int TT_STYLE_BOLD = 1 << 0;
    public static final int TT_STYLE_ITALIC = 1 << 1;
    public static final int TT_STYLE_UNDERLINE = 1 << 2;
    public static final int TT_STYLE_STRIKETHROUGH = 1 << 3;
    public static final int TT_STYLE_OBFUSCATED = 1 << 4;
    public static final int TT_LINE_TRANSLATABLE = 1 << 5;
    public static final int TT_LINE_AFTER_TITLE = 1 << 6;
    public static final int TT_STYLE_MASK = 0x1F;
    public static final int TT_LINE_FLAG_MASK = 0x7F;
    public static final int TT_NAME_FLAG_MASK = 0x3F;
    public static final int TT_LINES_TRUNCATED = 1 << 0;

    public static final int TT_CMD_FILL = 1;
    public static final int TT_CMD_BLIT_TEX = 2;
    public static final int TT_CMD_BLIT_SPRITE = 3;
    public static final int TT_CMD_ITEM = 4;
    public static final int TT_CMD_TEXT = 5;
    /** Embedded tooltip command: blit a mod-owned/shared {@code Gpu} RGBA8 texture (34 bytes). */
    public static final int TT_CMD_BLIT_GPU_TEX = 6;
    /** Fixed byte length of {@link #TT_CMD_BLIT_GPU_TEX}. */
    public static final int TT_CMD_BLIT_GPU_TEX_BYTES = 34;
    /** {@link #TT_CMD_BLIT_GPU_TEX} flag bit 0: use linear sampling instead of nearest-neighbor. */
    public static final int TT_GPU_TEX_FLAG_LINEAR = 1 << 0;
    /** Bitmask of valid {@link #TT_CMD_BLIT_GPU_TEX} flags. */
    public static final int TT_GPU_TEX_FLAG_MASK = TT_GPU_TEX_FLAG_LINEAR;
    /** {@code MRHI} texture handle namespace matching {@code rhi.MRHI_NS_TEXTURE}. */
    public static final long MRHI_NS_TEXTURE = 0x3000_0000L;
    /** Maximum 1-based {@code Gpu} streaming texture handle matching {@code GPU_STREAM_MAX_HANDLE}. */
    public static final int GPU_STREAM_MAX_HANDLE = 0x0FFF_FFFF;
    public static final int TT_ITEM_DECORATIONS = 1 << 0;
    public static final int TT_ITEM_FLAG_MASK = 0x01;
    public static final int TT_TEXT_SHADOW = 1 << 0;
    public static final int TT_TEXT_CENTERED = 1 << 1;
    public static final int TT_TEXT_TRANSLATABLE = 1 << 2;
    public static final int TT_TEXT_FLAG_MASK = 0x07;

    public static final byte STACK_CLICK_ON_ME = 0;
    public static final byte STACK_CLICK_ON_OTHER = 1;
    public static final byte CLICK_ACTION_PRIMARY = 0;
    public static final byte CLICK_ACTION_SECONDARY = 1;
    public static final int STACK_CLICK_FLAG_ALLOW_MOD = 1 << 0;
    public static final int STACK_CLICK_FLAG_CREATIVE = 1 << 1;
    public static final int STACK_CLICK_FLAG_SELF_IN_SLOT = 1 << 2;
    public static final int STACK_CLICK_FLAG_MASK = 0x0007;

    /** Wire byte sizes matching {@code packages/sdk/item_components.blood}. */
    public static final int COMPONENT_READ_REQ_BYTES = 24;
    public static final int COMPONENT_READ_RESP_HDR_BYTES = 20;
    public static final int CONTAINER_INFO_BYTES = 24;
    public static final int CONTAINER_SLOT_BYTES = 32;
    public static final int FOOD_INFO_BYTES = 32;
    public static final int CONSUME_EFFECT_BYTES = 24;
    public static final int CONTAINER_EXTRACT_REQ_BYTES = 24;

    /** {@code ItemContainerInfo.flags} bits. */
    public static final int CI_HAS_CONTAINER = 1 << 0;
    public static final int CI_HAS_BUNDLE = 1 << 1;
    public static final int CI_HAS_LOOT_TABLE = 1 << 2;
    public static final int CI_HAS_BLOCK_ENTITY_DATA = 1 << 3;
    public static final int CI_HIDE_TOOLTIP = 1 << 4;
    public static final int CI_HAS_CUSTOM_DATA = 1 << 5;
    public static final int CI_HAS_BLOCK_ENTITY_BOOK = 1 << 6;
    public static final int CI_TRUNCATED = 1 << 7;

    /** {@code ContainerSlot.flags} bits. */
    public static final int CS_GLINT = 1 << 0;
    public static final int CS_UNBREAKABLE = 1 << 1;
    public static final int CS_HAS_CONTAINER = 1 << 2;
    public static final int CS_HAS_BUNDLE = 1 << 3;
    public static final int CS_HAS_LOOT_TABLE = 1 << 4;
    public static final int CS_HIDE_TOOLTIP = 1 << 5;
    public static final int CS_DEPTH_LIMITED = 1 << 6;

    /** {@code ItemFoodInfo.flags} bits. */
    public static final int FOOD_HAS_FOOD = 1 << 0;
    public static final int FOOD_HAS_CONSUMABLE = 1 << 1;
    public static final int FOOD_CAN_ALWAYS_EAT = 1 << 2;
    public static final int FOOD_HAS_HARMFUL_EFFECT = 1 << 3;
    public static final int FOOD_HIDE_TOOLTIP = 1 << 4;
    public static final int FOOD_EFFECTS_TRUNCATED = 1 << 5;
    public static final int FOOD_HAS_CONSUME_PARTICLES = 1 << 6;
    public static final int FOOD_HAS_OTHER_EFFECT = 1 << 7;

    /** {@code ItemConsumeEffect.category} values. */
    public static final byte EFFECT_CAT_BENEFICIAL = 0;
    public static final byte EFFECT_CAT_HARMFUL = 1;
    public static final byte EFFECT_CAT_NEUTRAL = 2;

    /** Callback implemented by the active host adapter (for example {@code Mc264ItemComponents}). */
    @FunctionalInterface
    public interface Handler {
        /**
         * Handles one synchronous host query.
         *
         * @return non-negative number of bytes written to {@code out[0..out.length)}, or a negative
         *         error code (such as {@link #ERR_NOT_FOUND} or {@link #ERR_OVERSIZED}).
         */
        long handle(int op, byte[] in, byte[] out);
    }

    private HostQueryCodec() {}
}
