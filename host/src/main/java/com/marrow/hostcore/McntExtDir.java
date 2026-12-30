package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Pure {@code java.base} parser for the optional trailing {@code MEXT} v1 chained extension
 * directory inside {@code MCNT} v1 (pointed to by {@code TBL_KEYBIND} directory entry {@code +12},
 * byte offset {@code 0x11C}, when {@link #MCNT_FLAG_EXT_DIR} is set).
 *
 * <p>Currently decodes {@code MGEV} v1 (custom {@code GameEvent}s) and {@code MSEG} v1
 * ({@code SpawnEggItem} bindings keyed by {@code item_hash}). Unknown sub-table tags without
 * {@link #ENTRY_FLAG_REQUIRED} are skipped for forward compatibility.
 */
public final class McntExtDir {
    private McntExtDir() {}

    /** {@code MCNT} header flag indicating a trailing {@code MEXT} chained extension directory. */
    public static final int MCNT_FLAG_EXT_DIR = 1 << 16;
    /** Byte offset of the {@code MEXT} offset field inside {@code MCNT} ({@code 0x11C}). */
    public static final int MCNT_MEXT_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_KEYBIND * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;

    /** Little-endian {@code "MEXT"} magic word ({@code 0x5458454D}). */
    public static final int MEXT_MAGIC = 0x5458_454D;
    public static final int MEXT_VERSION = 1;
    public static final int MEXT_HEADER_BYTES = 16;
    public static final int MEXT_ENTRY_BYTES = 16;
    public static final int MEXT_MAX_ENTRIES = 256;
    public static final int MEXT_MAX_CHAIN = 8;
    public static final int ENTRY_FLAG_REQUIRED = 1 << 0;
    public static final int ENTRY_FLAGS_MASK = 1;

    /** Little-endian {@code "MGEV"} magic word ({@code 0x5645474D}). */
    public static final int MGEV_MAGIC = 0x5645_474D;
    public static final int MGEV_VERSION = 1;
    public static final int STRIDE_GAME_EVENT = 24;
    public static final int GAME_EVENT_MAX_COUNT = 4096;
    public static final int GAME_EVENT_MAX_RADIUS = 256;
    public static final int GAME_EVENT_MAX_FREQ = 15;

    /** Little-endian {@code "MSEG"} magic word ({@code 0x4745534D}). */
    public static final int MSEG_MAGIC = 0x4745_534D;
    public static final int MSEG_VERSION = 1;
    public static final int STRIDE_SPAWN_EGG = 24;
    public static final int SPAWN_EGG_MAX_COUNT = 4096;

    /** Little-endian {@code "MPRJ"} magic word ({@code 0x4A52504D}). */
    public static final int MPRJ_MAGIC = 0x4A52_504D;
    public static final int MPRJ_VERSION = 1;
    public static final int STRIDE_PROJ_EXTRA = 40;
    public static final int PROJ_EXTRA_MAX_COUNT = 4096;
    public static final int PROJ_RENDER_ORIENTED = 0;
    public static final int PROJ_RENDER_SPIN_PITCH = 1;
    public static final int PROJ_RENDER_SPIN_YAW_FLAT = 2;
    public static final int PROJ_RENDER_MAX = 2;

    /** Little-endian {@code "MIT2"} magic word ({@code 0x3254494D}). */
    public static final int MIT2_MAGIC = 0x3254_494D;
    public static final int MIT2_VERSION = 1;
    public static final int MIT2_VERSION_V2 = 2;
    public static final int STRIDE_ITEM_EXT2 = 64;
    public static final int STRIDE_ITEM_EXT2_V2 = 72;
    public static final int ITEM_EXT2_MAX_COUNT = 8192;
    /** Minimum non-zero {@code MIT2} {@code max_anvil_name_len} (vanilla {@code AnvilMenu.MAX_NAME_LENGTH}). */
    public static final int MIT2_MIN_ANVIL_NAME_LEN = 50;
    /** Maximum {@code MIT2} {@code max_anvil_name_len}. */
    public static final int MIT2_MAX_ANVIL_NAME_LEN = 200;
    public static final int ITEM_BASE_DEFAULT = 0;
    public static final int ITEM_BASE_ARROW = 1;
    public static final int ITEM_BASE_BOW = 2;
    public static final int ITEM_BASE_CROSSBOW = 3;
    public static final int ITEM_BASE_SMITHING_TEMPLATE = 4;
    public static final int ITEM_BASE_FISHING_ROD = 5;
    public static final int ITEM_BASE_SHEARS = 6;
    public static final int ITEM_BASE_MAX = 6;
    public static final int MIT2_FLAG_BLOCKS_ATTACKS = 1 << 0;
    public static final int MIT2_FLAG_ALLOW_FIREWORKS = 1 << 1;
    public static final int MIT2_FLAG_EXTRA_ENCHANTS_PRIMARY = 1 << 2;
    public static final int MIT2_FLAGS_MASK = 7;

    /** Little-endian {@code "MIAM"} magic word ({@code 0x4D41494D}). */
    public static final int MIAM_MAGIC = 0x4D41_494D;
    public static final int MIAM_VERSION = 1;
    public static final int STRIDE_ITEM_ATTR_MOD = 48;
    public static final int ITEM_ATTR_MOD_MAX_COUNT = 16384;
    public static final int ITEM_ATTR_OP_MAX = 2;
    public static final int SLOT_GROUP_MAX = 10;

    /** Little-endian {@code "MSKL"} magic word ({@code 0x4C4B534D}). */
    public static final int MSKL_MAGIC = 0x4C4B_534D;
    public static final int MSKL_VERSION = 1;
    public static final int STRIDE_SKULL_DEF = 40;
    public static final int SKULL_DEF_MAX_COUNT = 4096;
    public static final int SKULL_PRESET_HUMANOID = 0;
    public static final int SKULL_PRESET_MOB = 1;
    public static final int SKULL_PRESET_PIGLIN = 2;
    public static final int SKULL_PRESET_ILLAGER = 3;
    public static final int SKULL_PRESET_WITCH = 4;
    public static final int SKULL_PRESET_ENDERMAN = 5;
    public static final int SKULL_PRESET_SPIDER = 6;
    public static final int SKULL_PRESET_MAX = 6;
    public static final int SKULL_FLAG_OVERLAY_EMISSIVE = 1 << 0;
    public static final int SKULL_FLAG_NO_HAT = 1 << 1;
    public static final int SKULL_FLAGS_MASK = 3;

    /** Little-endian {@code "MSMT"} magic word ({@code 0x544D534D}). */
    public static final int MSMT_MAGIC = 0x544D_534D;
    public static final int MSMT_VERSION = 1;
    public static final int STRIDE_SMITHING_TMPL = 56;
    public static final int SMITHING_TMPL_MAX_COUNT = 4096;

    /** Little-endian {@code "MBTN"} magic word ({@code 0x4E54424D}) for static block-tint bindings. */
    public static final int MBTN_MAGIC = 0x4E54_424D;
    public static final int MBTN_VERSION = 1;

    public static final int STICKY_NONE = 0;
    public static final int STICKY_ALL = 1;
    public static final int STICKY_SELF_ONLY = 2;
    public static final int STICKY_NOT_SELF = 3;
    public static final int STICKY_GROUP_A = 4;
    public static final int STICKY_GROUP_B = 5;
    public static final int STICKY_GROUP_C = 6;
    public static final int STICKY_GROUP_D = 7;
    public static final int STICKY_MODE_MAX = 7;

    /** Little-endian {@code "MPOT"} magic word ({@code 0x544F504D}) for custom {@code Potion} entries. */
    public static final int MPOT_MAGIC = 0x544F_504D;
    public static final int MPOT_VERSION = 1;
    public static final int STRIDE_POTION_DEF = 32;
    public static final int STRIDE_POTION_EFF = 16;
    public static final int POTION_DEF_MAX_COUNT = 4096;
    public static final int POTION_MAX_EFFECTS = 16;
    public static final int POTION_EFF_AMBIENT = 1 << 0;
    public static final int POTION_EFF_HIDE_PARTICLES = 1 << 1;
    public static final int POTION_EFF_HIDE_ICON = 1 << 2;
    public static final int POTION_EFF_FLAGS_MASK = 7;

    /** Little-endian {@code "MENX"} magic word ({@code 0x584E454D}) for extended entity-base descriptors. */
    public static final int MENX_MAGIC = 0x584E_454D;
    public static final int MENX_VERSION = 1;
    public static final int STRIDE_ENTITY_EXT = 40;
    public static final int ENTITY_EXT_MAX_COUNT = 4096;
    public static final int MENX_MAX_CUBE_SIZE = 127;
    public static final int MENX_FLAG_NO_OUTER_LAYER = 1 << 0;
    public static final int MENX_FLAG_SMALL = 1 << 1;
    public static final int MENX_FLAG_SHOW_ARMS = 1 << 2;
    public static final int MENX_FLAG_NO_BASE_PLATE = 1 << 3;
    public static final int MENX_FLAG_HIDE_WHEN_OCCUPIED = 1 << 4;
    public static final int MENX_FLAG_FULL_BRIGHT = 1 << 5;
    public static final int MENX_FLAG_ROTATIONS_16 = 1 << 6;
    public static final int MENX_FLAG_REVERSE_ROTATION = 1 << 7;
    public static final int MENX_FLAG_NO_SPLIT = 1 << 8;
    public static final int MENX_FLAG_PASSIVE = 1 << 9;
    public static final int MENX_FLAG_EXPLOSION_IMMUNE = 1 << 10;
    public static final int MENX_FLAG_SHOW_NAME_ALWAYS = 1 << 11;
    public static final int MENX_FLAGS_MASK = (1 << 12) - 1;

    /** Little-endian {@code "MVBL"} magic word ({@code 0x4C42564D}) for vanilla block light overrides. */
    public static final int MVBL_MAGIC = 0x4C42_564D;
    public static final int MVBL_VERSION = 1;
    public static final int MVBL_VERSION_V2 = 2;
    public static final int STRIDE_VANILLA_BLOCK_LIGHT = 24;
    public static final int STRIDE_VANILLA_BLOCK_LIGHT_V2 = 40;
    public static final int VANILLA_BLOCK_LIGHT_MAX_COUNT = 1024;
    public static final int VANILLA_BLOCK_LIGHT_MAX_COUNT_V2 = 8192;
    public static final int VANILLA_BLOCK_LIGHT_MAX_PER_BLOCK = 64;
    public static final int VANILLA_BLOCK_LIGHT_MAX = 15;
    public static final int VANILLA_BLOCK_LIGHT_MIN_ID_BYTES = 11;
    public static final int VANILLA_BLOCK_LIGHT_MAX_ID_BYTES = 256;
    public static final int VANILLA_BLOCK_LIGHT_MAX_FILTER_BYTES = 256;
    public static final int VANILLA_BLOCK_LIGHT_MAX_FILTER_PROPS = 32;
    public static final int VANILLA_BLOCK_LIGHT_MAX_CFG_KEY_BYTES = 256;

    /** Little-endian {@code "MBSO"} magic word ({@code 0x4F53424D}) for block open/close sound overrides. */
    public static final int MBSO_MAGIC = 0x4F53_424D;
    public static final int MBSO_VERSION = 1;
    public static final int STRIDE_BLOCK_OPEN_SOUNDS = 24;
    public static final int BLOCK_OPEN_SOUNDS_MAX_COUNT = 8192;
    public static final int BLOCK_OPEN_SOUNDS_MAX_NS_BYTES = 64;
    public static final int BLOCK_OPEN_SOUNDS_MAX_PATH_BYTES = 191;
    public static final int BLOCK_OPEN_SOUNDS_MAX_ID_BYTES = 256;

    /** Little-endian {@code "MBCI"} magic word ({@code 0x4943424D}) for per-state pick-block clone-item overrides. */
    public static final int MBCI_MAGIC = 0x4943_424D;
    public static final int MBCI_VERSION = 1;
    public static final int STRIDE_BLOCK_CLONE_ITEM = 32;
    public static final int BLOCK_CLONE_ITEMS_MAX_COUNT = 8192;
    public static final int BLOCK_CLONE_ITEMS_MAX_PER_BLOCK = 256;
    public static final int BLOCK_CLONE_ITEMS_MAX_PROP_BYTES = 64;
    public static final int BLOCK_CLONE_ITEMS_MAX_ID_BYTES = 256;

    /** Little-endian {@code "MBEF"} magic word ({@code 0x4645424D}) for extra beacon-menu effects. */
    public static final int MBEF_MAGIC = 0x4645_424D;
    public static final int MBEF_VERSION = 1;
    public static final int STRIDE_BEACON_EFFECT = 24;
    public static final int BEACON_EFFECTS_MAX_COUNT = 64;
    public static final int BEACON_EFFECTS_MAX_ID_BYTES = 256;
    public static final int BEACON_EFFECT_MIN_LEVEL = 1;
    public static final int BEACON_EFFECT_MAX_LEVEL = 4;

    /** Little-endian {@code "MSCK"} magic word ({@code 0x4B43534D}) for declarative {@code stack_clicks}. */
    public static final int MSCK_MAGIC = 0x4B43_534D;
    public static final int MSCK_VERSION = 1;
    public static final int STRIDE_STACK_CLICK = 24;
    public static final int STACK_CLICKS_MAX_COUNT = 4_096;
    public static final int STACK_CLICKS_MAX_ENTRY_BYTES = 257;
    public static final int STACK_CLICK_FLAG_TAG = 1;

    /** One parsed {@code MEXT}/{@code MSCK} v1 {@code stack_clicks} selector ({@code ns:path} or {@code #ns:path}). */
    public record StackClickDef(long entryHash, String entry, boolean isTag) {}

    /** Little-endian {@code "MIUS"} magic word ({@code 0x5355494D}) for declarative {@code item_uses}. */
    public static final int MIUS_MAGIC = 0x5355_494D;
    public static final int MIUS_VERSION = 1;
    public static final int STRIDE_ITEM_USE = 24;
    public static final int ITEM_USES_MAX_COUNT = 4_096;
    public static final int ITEM_USES_MAX_ENTRY_BYTES = 257;
    public static final int ITEM_USE_FLAG_TAG = 1;

    /** One parsed {@code MEXT}/{@code MIUS} v1 {@code item_uses} selector ({@code ns:path} or {@code #ns:path}). */
    public record ItemUseDef(long entryHash, String entry, boolean isTag) {}

    /** Little-endian {@code "MIBK"} magic word ({@code 0x4B42494D}) for declarative {@code item_breaks}. */
    public static final int MIBK_MAGIC = 0x4B42_494D;
    public static final int MIBK_VERSION = 1;
    public static final int STRIDE_ITEM_BREAK = 24;
    public static final int ITEM_BREAKS_MAX_COUNT = 4_096;
    public static final int ITEM_BREAKS_MAX_ENTRY_BYTES = 257;
    public static final int ITEM_BREAK_FLAG_TAG = 1;

    /** One parsed {@code MEXT}/{@code MIBK} v1 {@code item_breaks} selector ({@code ns:path} or {@code #ns:path}). */
    public record ItemBreakDef(long entryHash, String entry, boolean isTag) {}

    /** Little-endian {@code "MBMD"} magic word ({@code 0x444D424D}) for declarative block-model templates. */
    public static final int MBMD_MAGIC = 0x444D_424D;
    public static final int MBMD_VERSION = 1;
    public static final int STRIDE_BLOCK_MODEL = 24;
    public static final int BLOCK_MODELS_MAX_COUNT = 32_768;
    public static final int BLOCK_MODELS_MAX_TEXTURES = 16;

    /** Little-endian {@code "MIMD"} magic word ({@code 0x444D494D}) for declarative item-model templates. */
    public static final int MIMD_MAGIC = 0x444D_494D;
    public static final int MIMD_VERSION = 1;
    public static final int STRIDE_ITEM_MODEL = 64;
    public static final int ITEM_MODELS_MAX_COUNT = 32_768;
    public static final int ITEM_MODELS_MAX_TINTS = 8;

    /** Little-endian {@code "MBCP"} magic word ({@code 0x5043424D}) for state-property comparator tables. */
    public static final int MBCP_MAGIC = 0x5043_424D;
    public static final int MBCP_VERSION = 1;
    public static final int STRIDE_BLOCK_COMPARATOR_PROP = 24;
    public static final int BLOCK_COMPARATOR_PROPS_MAX_COUNT = 8_192;
    public static final int BLOCK_COMPARATOR_PROPS_MAX_PROP_BYTES = 64;
    public static final int BLOCK_COMPARATOR_PROPS_MAX_LEVELS = 256;
    public static final int BLOCK_COMPARATOR_MAX_LEVEL = 15;

    /** Little-endian {@code "MBSP"} magic word ({@code 0x5053424D}) for state-property redstone signal tables. */
    public static final int MBSP_MAGIC = 0x5053_424D;
    public static final int MBSP_VERSION = 1;
    public static final int STRIDE_BLOCK_SIGNAL_PROP = 32;
    public static final int BLOCK_SIGNAL_PROPS_MAX_COUNT = 8_192;
    public static final int BLOCK_SIGNAL_PROPS_MAX_PROP_BYTES = 64;
    public static final int BLOCK_SIGNAL_PROPS_MAX_VALUES = 256;
    public static final int BLOCK_SIGNAL_PROPS_MAX_HEX_BYTES = 1_536;
    public static final int BLOCK_SIGNAL_MAX_LEVEL = 15;

    /** Little-endian {@code "MESD"} magic word ({@code 0x4453454D}) for per-entity-type hurt/death sounds. */
    public static final int MESD_MAGIC = 0x4453_454D;
    public static final int MESD_VERSION = 1;
    public static final int STRIDE_ENTITY_SOUND = 32;
    public static final int ENTITY_SOUNDS_MAX_COUNT = 4_096;

    /** Little-endian {@code "MEAD"} magic word ({@code 0x4441454D}) for declarative {@code entity_adds} selectors. */
    public static final int MEAD_MAGIC = 0x4441_454D;
    public static final int MEAD_VERSION = 1;
    public static final int STRIDE_ENTITY_ADD = 24;
    public static final int ENTITY_ADDS_MAX_COUNT = 4_096;
    public static final int ENTITY_ADDS_MAX_ENTRY_BYTES = 257;
    public static final int ENTITY_ADD_FLAG_TAG = 1;

    /** Little-endian {@code "MTMI"} magic word ({@code 0x494D544D}) for armor trim material icons. */
    public static final int MTMI_MAGIC = 0x494D_544D;
    public static final int MTMI_VERSION = 1;
    public static final int STRIDE_TRIM_MATERIAL_ICON = 24;
    public static final int TRIM_MATERIAL_ICONS_MAX_COUNT = 1_024;
    public static final int TRIM_MATERIAL_ICONS_MAX_ID_BYTES = 256;
    public static final int TRIM_MATERIAL_ICONS_MAX_SUFFIX_BYTES = 64;

    /** Little-endian {@code "MPLS"} magic word ({@code 0x534C504D}) for additive plant-support rules. */
    public static final int MPLS_MAGIC = 0x534C_504D;
    public static final int MPLS_VERSION = 1;
    public static final int STRIDE_PLANT_SUPPORT = 32;
    public static final int PLANT_SUPPORTS_MAX_PER_MOD = 512;
    public static final int PLANT_SUPPORTS_MAX_COUNT = 4_096;
    public static final int PLANT_SUPPORTS_MAX_ENTRY_BYTES = 257;
    public static final int PLANT_SUPPORT_FLAG_PLANT_TAG = 1;
    public static final int PLANT_SUPPORT_FLAG_SOIL_TAG = 2;
    public static final int PLANT_SUPPORT_FLAGS_MASK = 3;

    /** Little-endian {@code "MDCI"} magic word ({@code 0x4943444D}) for declarative {@code i32} data components. */
    public static final int MDCI_MAGIC = 0x4943_444D;
    public static final int MDCI_VERSION = 1;
    public static final int STRIDE_INT_COMPONENT = 32;
    public static final int INT_COMPONENT_MAX_PER_MOD = 256;
    public static final int INT_COMPONENT_MAX_COUNT = 4_096;
    public static final int INT_COMPONENT_MAX_ID_BYTES = 256;

    /** Little-endian {@code "MIDC"} magic word ({@code 0x4344494D}) for per-item default {@code i32} component values. */
    public static final int MIDC_MAGIC = 0x4344_494D;
    public static final int MIDC_VERSION = 1;
    public static final int STRIDE_ITEM_INT_COMP_DEFAULT = 24;
    public static final int ITEM_INT_COMP_DEFAULT_MAX_PER_MOD = 256;
    public static final int ITEM_INT_COMP_DEFAULT_MAX_COUNT = 4_096;

    /** Little-endian {@code "MBSA"} magic word ({@code 0x4153424D}) for one-step shared {@code MSH2} block-shape aliases. */
    public static final int MBSA_MAGIC = 0x4153_424D;
    public static final int MBSA_VERSION = 1;
    public static final int STRIDE_BLOCK_SHAPE_ALIAS = 24;
    public static final int BLOCK_SHAPE_ALIAS_MAX_PER_MOD = 16_384;
    public static final int BLOCK_SHAPE_ALIAS_MAX_COUNT = 65_536;

    /** Little-endian {@code "MBHO"} magic word ({@code 0x4F48424D}) for per-block held-item outline overrides. */
    public static final int MBHO_MAGIC = 0x4F48_424D;
    public static final int MBHO_VERSION = 1;
    public static final int STRIDE_BLOCK_HELD_OUTLINE = 24;
    public static final int BLOCK_HELD_OUTLINE_BOX_BYTES = 12;
    public static final int BLOCK_HELD_OUTLINE_MAX_BOXES = 64;
    public static final int BLOCK_HELD_OUTLINE_MAX_BOXES_TOTAL = 65_536;
    public static final int BLOCK_HELD_OUTLINE_MAX_PER_MOD = 16_384;
    public static final int BLOCK_HELD_OUTLINE_MAX_COUNT = 65_536;
    public static final short BLOCK_HELD_OUTLINE_MIN_COORD = -32;
    public static final short BLOCK_HELD_OUTLINE_MAX_COORD = 96;
    public static final int BLOCK_MODELS_MAX_KEY_BYTES = 64;
    public static final int BLOCK_MODELS_MAX_ID_BYTES = 256;
    public static final int BLOCK_MODELS_MAX_TEXTURES_BYTES = 5_152;

    /** Little-endian {@code "MBTC"} magic word ({@code 0x4354424D}) for declarative axe/shovel/hoe block transformations. */
    public static final int MBTC_MAGIC = 0x4354_424D;
    public static final int MBTC_VERSION = 1;
    public static final int STRIDE_TOOL_CHANGE = 32;
    public static final int TOOL_CHANGES_MAX_COUNT = 4_096;
    public static final int TOOL_CHANGES_MAX_ID_BYTES = 256;
    public static final int TOOL_CHANGE_AXE = 0;
    public static final int TOOL_CHANGE_SHOVEL = 1;

    /** Little-endian {@code "MRAD"} magic word ({@code 0x4441524D}) for declarative raid-wave entity participation. */
    public static final int MRAD_MAGIC = 0x4441_524D;
    public static final int MRAD_VERSION = 1;
    public static final int STRIDE_RAIDER = 16;
    public static final int RAIDERS_MAX_COUNT = 1_024;
    public static final int RAIDER_WAVE_COUNT = 8;
    public static final int RAIDER_MAX_PER_WAVE = 64;

    /** Little-endian {@code "MVTH"} magic word ({@code 0x4854564D}) for declarative villager-threat entity distances. */
    public static final int MVTH_MAGIC = 0x4854_564D;
    public static final int MVTH_VERSION = 1;
    public static final int STRIDE_VILLAGER_THREAT = 16;
    public static final int VILLAGER_THREATS_MAX_COUNT = 1_024;
    public static final float VILLAGER_THREAT_MAX_DISTANCE = 64.0f;
    public static final int TOOL_CHANGE_HOE = 2;
    public static final int TOOL_CHANGE_MAX = 2;
    public static final int STRIDE_BLOCK_TINT = 16;
    public static final int BLOCK_TINT_MAX_COUNT = 8192;
    public static final int BLOCK_TINT_NONE = 0;
    public static final int BLOCK_TINT_GRASS = 1;
    public static final int BLOCK_TINT_FOLIAGE = 2;
    public static final int BLOCK_TINT_DRY_FOLIAGE = 3;
    public static final int BLOCK_TINT_WATER = 4;
    public static final int BLOCK_TINT_CONSTANT = 5;
    /** Highest valid static {@code BLOCK_TINT_*} kind in {@code MBTN} v1 ({@code 1..=5}). */
    public static final int BLOCK_TINT_STATIC_MAX = 5;
    /** Procedural position-based linear HSB tint stored in {@code MBTP} v1. */
    public static final int BLOCK_TINT_HSB_LINEAR = 6;
    /** Procedural position-based sine-wave HSB tint stored in {@code MBTP} v1. */
    public static final int BLOCK_TINT_HSB_SINE = 7;
    /** Static {@code MBTN} v1 tint: vanilla {@code BlockTintSources.grassBlock()} (biome grass, untinted terrain particles). */
    public static final int BLOCK_TINT_GRASS_BLOCK = 8;
    /** Highest valid {@code BLOCK_TINT_*} kind across {@code MBTN} and {@code MBTP}. */
    public static final int BLOCK_TINT_MAX = 8;

    /** Returns {@code true} when {@code kind} is a valid static {@code MBTN} v1 tint kind. */
    public static boolean isStaticBlockTintKind(int kind) {
        return (kind >= BLOCK_TINT_GRASS && kind <= BLOCK_TINT_STATIC_MAX) || kind == BLOCK_TINT_GRASS_BLOCK;
    }
    public static final int BLOCK_TINT_MAX_INDEX = 7;

    /** Little-endian {@code "MBAP"} magic word ({@code 0x5041424D}) for declarative {@code animateTick} particles. */
    public static final int MBAP_MAGIC = 0x5041_424D;
    public static final int MBAP_VERSION = 1;
    public static final int MBAP_VERSION_V2 = 2;
    public static final int MBAP_VERSION_V3 = 3;
    public static final int MBAP_VERSION_V4 = 4;
    public static final int MBAP_VERSION_V5 = 5;
    public static final int STRIDE_BLOCK_ANIM_PARTICLE = 24;
    public static final int STRIDE_BLOCK_ANIM_PARTICLE_V2 = 32;
    public static final int STRIDE_BLOCK_ANIM_PARTICLE_V3 = 56;
    public static final int STRIDE_BLOCK_ANIM_PARTICLE_V4 = 64;
    public static final int STRIDE_BLOCK_ANIM_PARTICLE_V5 = 72;
    public static final int BLOCK_ANIM_PARTICLE_DEFAULT_COLOR_RGBA = 0xFFFF_FFFF;
    public static final float BLOCK_ANIM_PARTICLE_DEFAULT_SCALE = 1.0f;
    public static final float BLOCK_ANIM_PARTICLE_SCALE_MIN = 0.01f;
    public static final float BLOCK_ANIM_PARTICLE_SCALE_MAX = 4.0f;
    public static final int BLOCK_ANIM_PARTICLE_MAX_COUNT = 8192;
    public static final int BLOCK_ANIM_PARTICLE_MAX_PER_BLOCK = 16;
    public static final float BLOCK_ANIM_PARTICLE_BOX_MIN = -16.0f;
    public static final float BLOCK_ANIM_PARTICLE_BOX_MAX = 32.0f;
    public static final int BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES = 256;
    public static final int BLOCK_ANIM_PARTICLE_MAX_FILTER_BYTES = 256;
    private static final int BLOCK_ANIM_PARTICLE_MAX_MOD_ID_BYTES = 64;
    private static final int BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_DEPTH = 64;
    public static final int BLOCK_ANIM_PARTICLE_TINT_LEAF = 1 << 0;
    public static final int BLOCK_ANIM_PARTICLE_BELOW = 1 << 1;
    public static final int BLOCK_ANIM_PARTICLE_RAIN_DRIP = 1 << 2;
    public static final int BLOCK_ANIM_PARTICLE_HAS_TINT = 1 << 3;
    public static final int BLOCK_ANIM_PARTICLE_FLAGS_MASK =
        BLOCK_ANIM_PARTICLE_TINT_LEAF | BLOCK_ANIM_PARTICLE_BELOW | BLOCK_ANIM_PARTICLE_RAIN_DRIP
            | BLOCK_ANIM_PARTICLE_HAS_TINT;

    /** Little-endian {@code "MBTP"} magic word ({@code 0x5054424D}) for procedural HSB block-tint bindings. */
    public static final int MBTP_MAGIC = 0x5054_424D;
    public static final int MBTP_VERSION = 1;
    public static final int STRIDE_BLOCK_TINT_PROC = 48;
    public static final int BLOCK_TINT_PROC_MAX_COUNT = 8192;

    /** Little-endian {@code "MSPN"} magic word ({@code 0x4E50534D}) for declarative {@code SpawnPlacements}. */
    public static final int MSPN_MAGIC = 0x4E50_534D;
    public static final int MSPN_VERSION = 1;
    public static final int STRIDE_SPAWN_PLACEMENT = 16;
    public static final int SPAWN_PLACEMENT_MAX_COUNT = 4096;
    public static final int SPAWN_PLACE_ON_GROUND = 0;
    public static final int SPAWN_PLACE_IN_WATER = 1;
    public static final int SPAWN_PLACE_IN_LAVA = 2;
    public static final int SPAWN_PLACE_NO_RESTRICTIONS = 3;
    public static final int SPAWN_PLACE_MAX = 3;
    public static final int SPAWN_HM_MOTION_BLOCKING_NO_LEAVES = 0;
    public static final int SPAWN_HM_MOTION_BLOCKING = 1;
    public static final int SPAWN_HM_WORLD_SURFACE_WG = 2;
    public static final int SPAWN_HM_WORLD_SURFACE = 3;
    public static final int SPAWN_HM_OCEAN_FLOOR_WG = 4;
    public static final int SPAWN_HM_OCEAN_FLOOR = 5;
    public static final int SPAWN_HM_MAX = 5;
    public static final int SPAWN_PRED_MOB = 0;
    public static final int SPAWN_PRED_MONSTER = 1;
    public static final int SPAWN_PRED_ANIMAL = 2;
    public static final int SPAWN_PRED_WATER_CREATURE = 3;
    public static final int SPAWN_PRED_ANY_LIGHT_MONSTER = 4;
    public static final int SPAWN_PRED_SURFACE_MONSTER = 5;
    public static final int SPAWN_PRED_MAX = 5;

    /** Little-endian {@code "MZMB"} magic word ({@code 0x424D5A4D}) for {@code ENT_BASE_ZOMBIE} extras. */
    public static final int MZMB_MAGIC = 0x424D_5A4D;
    public static final int MZMB_VERSION = 1;
    public static final int STRIDE_ZOMBIE_DEF = 32;
    public static final int ZOMBIE_DEF_MAX_COUNT = 4096;
    public static final int ZOMBIE_FLAG_NO_SUN_BURN = 1 << 0;
    public static final int ZOMBIE_FLAG_NO_BABY = 1 << 1;
    public static final int ZOMBIE_FLAG_NO_WATER_CONVERT = 1 << 2;
    public static final int ZOMBIE_FLAGS_MASK = 7;
    public static final int ZOMBIE_SOUND_ZOMBIE = 0;
    public static final int ZOMBIE_SOUND_HUSK = 1;
    public static final int ZOMBIE_SOUND_DROWNED = 2;
    public static final int ZOMBIE_SOUND_ZOMBIFIED_PIGLIN = 3;
    public static final int ZOMBIE_SOUND_MAX = 3;

    /** Little-endian {@code "MBX2"} magic word ({@code 0x3258424D}) for block extras v2. */
    public static final int MBX2_MAGIC = 0x3258_424D;
    public static final int MBX2_VERSION = 1;
    public static final int STRIDE_BLOCK_EXT2 = 48;
    public static final int BLOCK_EXT2_MAX_COUNT = 8192;
    public static final int MBX2_BEACON_BEAM_RAINBOW = 1 << 0;
    public static final int MBX2_BEACON_BEAM_COLOR = 1 << 1;
    /** {@code MBX2} flag bit 2: always return {@code 15} from {@code getLightDampening} and {@code false} from {@code propagatesSkylightDown}. */
    public static final int MBX2_LIGHT_DAMPEN_FULL = 1 << 2;
    /** {@code MBX2} bit shift for the 3-bit piston stickiness mode ({@code STICKY_*}, bits {@code 3..5}). */
    public static final int MBX2_STICKY_SHIFT = 3;
    /** {@code MBX2} bitmask for the 3-bit piston stickiness mode ({@code STICKY_*}, bits {@code 3..5}). */
    public static final int MBX2_STICKY_MASK = 7 << MBX2_STICKY_SHIFT;
    /** {@code MBX2} flag bit 6: apply {@code BlockBehaviour.Properties.friction} from {@code f32} at offset {@code +36}. */
    public static final int MBX2_HAS_FRICTION = 1 << 6;
    public static final int MBX2_FLAGS_MASK =
        MBX2_BEACON_BEAM_RAINBOW | MBX2_BEACON_BEAM_COLOR | MBX2_LIGHT_DAMPEN_FULL | MBX2_STICKY_MASK | MBX2_HAS_FRICTION;

    /** Little-endian {@code "MPOI"} magic word ({@code 0x494F504D}) for declarative {@code PoiType} registration. */
    public static final int MPOI_MAGIC = 0x494F_504D;
    public static final int MPOI_VERSION = 1;
    public static final int STRIDE_POI_TYPE = 32;
    public static final int POI_TYPE_MAX_COUNT = 2048;
    public static final int POI_MAX_TICKETS = 1024;
    public static final int POI_MAX_RANGE = 128;

    /** Little-endian {@code "MVPR"} magic word ({@code 0x5250564D}) for declarative {@code VillagerProfession} registration. */
    public static final int MVPR_MAGIC = 0x5250_564D;
    public static final int MVPR_VERSION = 1;
    public static final int MVPR_VERSION_V2 = 2;
    public static final int STRIDE_VILLAGER_PROF = 48;
    public static final int STRIDE_VILLAGER_PROF_V2 = 56;
    public static final int VILLAGER_PROF_MAX_COUNT = 2048;

    /** One validated {@code MEXT} directory entry. */
    public record DirEntry(int tagMagic, int offset, int length, int version, int flags) {}

    /** Decoded 24-byte {@code MGEV} custom {@code GameEvent} definition. */
    public record GameEventDef(String id, long idHash, int radius, int vibrationFreq) {}

    /** Decoded 24-byte {@code MSEG} {@code SpawnEggItem} binding keyed by {@code itemHash}. */
    public record SpawnEggDef(long itemHash, String entityId, long entityHash) {}

    /** Decoded 40-byte {@code MPRJ} projectile extras keyed by {@code entityHash}. */
    public record ProjectileExtraDef(
        long entityHash,
        String texture,
        int renderMode,
        int fuseTicks,
        float waterInertia,
        float restitution,
        float spinDegPerTick,
        long damageTypeHash
    ) {
        public static final ProjectileExtraDef DEFAULT =
            new ProjectileExtraDef(0L, "", PROJ_RENDER_ORIENTED, 0, 0.0f, 0.0f, 0.0f, 0L);
    }

    /** Decoded 64-byte (v1) or 72-byte (v2) {@code MIT2} item base and combat component extras keyed by {@code itemHash}. */
    public record ItemExt2Def(
        long itemHash,
        int itemBase,
        int flags,
        int projRange,
        int drawTicks,
        float disableBlockingSecs,
        float blockDelaySecs,
        float blockDamageFactor,
        float blockAngleDeg,
        String refId,
        String blockTransformerId,
        String extraEnchants,
        float armorPiercePct,
        float velocityMult,
        int maxAnvilNameLen,
        int craftDamage,
        float drawSpeedMult,
        float bonusDamage
    ) {
        public boolean blocksAttacks() { return (flags & MIT2_FLAG_BLOCKS_ATTACKS) != 0; }
        public boolean allowFireworks() { return (flags & MIT2_FLAG_ALLOW_FIREWORKS) != 0; }
        public boolean extraEnchantsPrimary() { return (flags & MIT2_FLAG_EXTRA_ENCHANTS_PRIMARY) != 0; }
    }

    /** Decoded 48-byte {@code MIAM} declarative {@code ItemAttributeModifiers} entry. */
    public record ItemAttrModDef(
        long itemHash,
        long modIdHash,
        String attrId,
        String modifierId,
        double amount,
        int operation,
        int slotGroup
    ) {}

    /** Decoded 40-byte {@code MSKL} custom skull descriptor keyed by standing {@code blockHash}. */
    public record SkullDef(
        long blockHash,
        String texture,
        String overlayTexture,
        int preset,
        int flags,
        int texW,
        int texH,
        String noteBlockSound
    ) {
        public boolean overlayEmissive() { return (flags & SKULL_FLAG_OVERLAY_EMISSIVE) != 0; }
        public boolean noHat() { return (flags & SKULL_FLAG_NO_HAT) != 0; }
    }

    /** Decoded 56-byte {@code MSMT} {@code SmithingTemplateItem} descriptor keyed by {@code itemHash}. */
    public record SmithingTemplateDef(
        long itemHash,
        String appliesToKey,
        String ingredientsKey,
        String baseSlotDescKey,
        String additionSlotDescKey,
        String baseSlotIconsCsv,
        String additionSlotIconsCsv
    ) {}

    /** Decoded 16-byte {@code MBTN} declarative static {@code BlockTintSource} binding. */
    public record BlockTintDef(long blockHash, int tintIndex, int tintKind, int tintArgb) {}

    /**
     * Decoded {@code MBAP} v1 (24-byte), v2 (32-byte), v3 (56-byte), or v4 (64-byte) declarative
     * {@code MarrowBlock.animateTick} particle binding. Spawn box coordinates are
     * {@code NORTH}-canonical in {@code 1/16}-block units ({@code 0..16} for v1/v2).
     * {@code stateFilter} is {@code ""} to match all states (always {@code ""} for v1/v2/v3).
     */
    public record BlockAnimParticleDef(
        long blockHash,
        long particleHash,
        float chance,
        int flags,
        String cfgKey,
        float minX,
        float minY,
        float minZ,
        float maxX,
        float maxY,
        float maxZ,
        String stateFilter,
        int colorRgba,
        float scale
    ) {
        public BlockAnimParticleDef {
            cfgKey = cfgKey == null ? "" : cfgKey;
            stateFilter = stateFilter == null ? "" : stateFilter;
            if (minX == 0.0f) minX = 0.0f;
            if (minY == 0.0f) minY = 0.0f;
            if (minZ == 0.0f) minZ = 0.0f;
            if (maxX == 0.0f) maxX = 0.0f;
            if (maxY == 0.0f) maxY = 0.0f;
            if (maxZ == 0.0f) maxZ = 0.0f;
        }

        public BlockAnimParticleDef(
            long blockHash, long particleHash, float chance, int flags, String cfgKey,
            float minX, float minY, float minZ, float maxX, float maxY, float maxZ,
            String stateFilter
        ) {
            this(blockHash, particleHash, chance, flags, cfgKey, minX, minY, minZ, maxX, maxY, maxZ,
                stateFilter, BLOCK_ANIM_PARTICLE_DEFAULT_COLOR_RGBA, BLOCK_ANIM_PARTICLE_DEFAULT_SCALE);
        }

        public BlockAnimParticleDef(
            long blockHash, long particleHash, float chance, int flags, String cfgKey,
            float minX, float minY, float minZ, float maxX, float maxY, float maxZ
        ) {
            this(blockHash, particleHash, chance, flags, cfgKey, minX, minY, minZ, maxX, maxY, maxZ,
                "", BLOCK_ANIM_PARTICLE_DEFAULT_COLOR_RGBA, BLOCK_ANIM_PARTICLE_DEFAULT_SCALE);
        }

        public BlockAnimParticleDef(long blockHash, long particleHash, float chance, int flags, String cfgKey) {
            this(blockHash, particleHash, chance, flags, cfgKey, 0.0f, 0.0f, 0.0f, 16.0f, 16.0f, 16.0f, "");
        }

        public BlockAnimParticleDef(long blockHash, long particleHash, float chance, int flags) {
            this(blockHash, particleHash, chance, flags, "", 0.0f, 0.0f, 0.0f, 16.0f, 16.0f, 16.0f, "");
        }

        /** Returns {@code true} when this binding uses the default full-block spawn box {@code [0,0,0]..[16,16,16]}. */
        public boolean isFullBox() {
            return minX == 0.0f && minY == 0.0f && minZ == 0.0f
                && maxX == 16.0f && maxY == 16.0f && maxZ == 16.0f;
        }
    }

    /** Returns {@code true} when {@code scale} is finite in {@code [0.01, 4.0]} (matching {@code ScalableParticleOptionsBase}). */
    public static boolean isValidBlockAnimParticleScale(float scale) {
        return Float.isFinite(scale)
            && scale >= BLOCK_ANIM_PARTICLE_SCALE_MIN
            && scale <= BLOCK_ANIM_PARTICLE_SCALE_MAX;
    }

    /**
     * Returns {@code true} when {@code (minX, minY, minZ)..(maxX, maxY, maxZ)} is a valid
     * {@code MBAP} v3 spawn box in {@code 1/16}-block units (all finite, within {@code [-16, 32]},
     * and {@code min <= max} on every axis).
     */
    public static boolean isValidBlockAnimParticleBox(
        float minX, float minY, float minZ, float maxX, float maxY, float maxZ
    ) {
        return Float.isFinite(minX) && Float.isFinite(minY) && Float.isFinite(minZ)
            && Float.isFinite(maxX) && Float.isFinite(maxY) && Float.isFinite(maxZ)
            && minX >= BLOCK_ANIM_PARTICLE_BOX_MIN && minY >= BLOCK_ANIM_PARTICLE_BOX_MIN && minZ >= BLOCK_ANIM_PARTICLE_BOX_MIN
            && maxX <= BLOCK_ANIM_PARTICLE_BOX_MAX && maxY <= BLOCK_ANIM_PARTICLE_BOX_MAX && maxZ <= BLOCK_ANIM_PARTICLE_BOX_MAX
            && minX <= maxX && minY <= maxY && minZ <= maxZ;
    }

    /**
     * Decoded 48-byte {@code MBTP} declarative procedural position-based HSB {@code BlockTintSource}
     * binding ({@link #BLOCK_TINT_HSB_LINEAR} or {@link #BLOCK_TINT_HSB_SINE}).
     *
     * <p>For {@code BLOCK_TINT_HSB_LINEAR}: {@code (p0, p1, p2, p3) = (wx, wy, wz, period)} with
     * {@code period != 0}, {@code hue = (wx*x + wy*y + wz*z) / period + hueOffset}.
     * For {@code BLOCK_TINT_HSB_SINE}: {@code (p0, p1, p2, p3) = (sx, sz, ampIn, ampOut)} with
     * {@code sx != 0 && sz != 0}, {@code hue = sin(x/sx + sin((x+z)/sz)*ampIn)*ampOut + hueOffset}.
     */
    public record BlockTintProcDef(
        long blockHash,
        int tintIndex,
        int tintKind,
        int defaultArgb,
        float p0,
        float p1,
        float p2,
        float p3,
        float hueOffset,
        float saturation,
        float brightness
    ) {}

    /** Decoded 16-byte {@code MSPN} declarative {@code SpawnPlacements} entry keyed by {@code entityHash}. */
    public record SpawnPlacementDef(long entityHash, int placementType, int heightmap, int predicate) {}

    /** Decoded 32-byte {@code MZMB} custom {@code Zombie} descriptor keyed by {@code entityHash}. */
    public record ZombieDef(long entityHash, String texture, String eyesTexture, int flags, int soundPreset) {}

    /** Decoded 48-byte {@code MBX2} block extras v2 entry keyed by {@code blockHash}. */
    public record BlockExt2Def(
        long blockHash,
        int flags,
        int beaconBeamArgb,
        float speedFactor,
        float stuckSpeedXz,
        float stuckSpeedY,
        String soundSetId,
        long grazeRevertHash,
        float friction
    ) {
        public boolean beaconBeamRainbow() { return (flags & MBX2_BEACON_BEAM_RAINBOW) != 0; }
        public boolean isBeaconBeam() { return (flags & (MBX2_BEACON_BEAM_RAINBOW | MBX2_BEACON_BEAM_COLOR)) != 0; }
        public boolean lightDampenFull() { return (flags & MBX2_LIGHT_DAMPEN_FULL) != 0; }
        public int stickyMode() { return (flags & MBX2_STICKY_MASK) >>> MBX2_STICKY_SHIFT; }
        public boolean hasFriction() { return (flags & MBX2_HAS_FRICTION) != 0; }
    }

    /** Decoded 16-byte {@code MPOT} effect entry. */
    public record PotionEffectDef(String effectId, int durationTicks, int amplifier, int flags) {
        public boolean ambient() { return (flags & POTION_EFF_AMBIENT) != 0; }
        public boolean visible() { return (flags & POTION_EFF_HIDE_PARTICLES) == 0; }
        public boolean showIcon() { return (flags & POTION_EFF_HIDE_ICON) == 0; }
    }

    /** Decoded 32-byte {@code MPOT} custom {@code Potion} definition. */
    public record PotionDef(String id, long idHash, String baseName, PotionEffectDef[] effects) {}

    /** Decoded 40-byte {@code MENX} entity-base extras descriptor keyed by {@code entityHash}. */
    public record EntityExtDef(
        long entityHash, String texture, String auxId, int extraFlags,
        int tintArgb, int defaultSize, int minSize, int maxSize, float modelScale
    ) {
        public boolean noOuterLayer() { return (extraFlags & MENX_FLAG_NO_OUTER_LAYER) != 0; }
        public boolean small() { return (extraFlags & MENX_FLAG_SMALL) != 0; }
        public boolean showArms() { return (extraFlags & MENX_FLAG_SHOW_ARMS) != 0; }
        public boolean noBasePlate() { return (extraFlags & MENX_FLAG_NO_BASE_PLATE) != 0; }
        public boolean hideWhenOccupied() { return (extraFlags & MENX_FLAG_HIDE_WHEN_OCCUPIED) != 0; }
        public boolean fullBright() { return (extraFlags & MENX_FLAG_FULL_BRIGHT) != 0; }
        public boolean rotations16() { return (extraFlags & MENX_FLAG_ROTATIONS_16) != 0; }
        public boolean reverseRotation() { return (extraFlags & MENX_FLAG_REVERSE_ROTATION) != 0; }
        public boolean noSplit() { return (extraFlags & MENX_FLAG_NO_SPLIT) != 0; }
        public boolean passive() { return (extraFlags & MENX_FLAG_PASSIVE) != 0; }
        public boolean explosionImmune() { return (extraFlags & MENX_FLAG_EXPLOSION_IMMUNE) != 0; }
        public boolean showNameAlways() { return (extraFlags & MENX_FLAG_SHOW_NAME_ALWAYS) != 0; }
    }

    /** Decoded 32-byte {@code MPOI} declarative {@code PoiType} record. */
    public record PoiTypeDef(long idHash, String id, String blocksCsv, int maxTickets, int validRange) {}

    /** Decoded 48-byte {@code MVPR} v1 or 56-byte v2 declarative {@code VillagerProfession} record. */
    public record VillagerProfDef(
        long idHash, String id, String poiId, String workSoundId, String nameKey, String tradeSetsCsv,
        String heroGiftLootTable
    ) {
        public VillagerProfDef(
            long idHash, String id, String poiId, String workSoundId, String nameKey, String tradeSetsCsv
        ) {
            this(idHash, id, poiId, workSoundId, nameKey, tradeSetsCsv, "");
        }
        public VillagerProfDef {
            heroGiftLootTable = heroGiftLootTable == null ? "" : heroGiftLootTable;
        }
    }

    /**
     * Decoded {@code MVBL} v1 (24-byte) or v2 (40-byte) vanilla block light-emission override
     * ({@code 0..=15}), with optional {@code key=value,...} {@code stateFilter} and scoped
     * {@code <mod_id>.<subkey>} integer {@code cfgKey}.
     */
    public record VanillaBlockLightDef(
        long blockHash,
        String blockId,
        int light,
        String stateFilter,
        String cfgKey
    ) {
        public VanillaBlockLightDef {
            stateFilter = stateFilter == null ? "" : stateFilter;
            cfgKey = cfgKey == null ? "" : cfgKey;
        }

        public VanillaBlockLightDef(long blockHash, String blockId, int light) {
            this(blockHash, blockId, light, "", "");
        }

        /** Returns {@code true} when this entry has neither a state filter nor a config key (v1-equivalent). */
        public boolean isPlain() {
            return stateFilter.isEmpty() && cfgKey.isEmpty();
        }
    }

    /** Decoded 24-byte {@code MBSO} per-block open/close (or click on/off) sound override. */
    public record BlockOpenSoundsDef(long blockHash, String openSound, String closeSound) {
        public BlockOpenSoundsDef {
            openSound = openSound == null ? "" : openSound;
            closeSound = closeSound == null ? "" : closeSound;
        }
    }

    /** Decoded 32-byte {@code MBCI} sparse per-state pick-block ({@code getCloneItemStack}) item mapping. */
    public record BlockCloneItemDef(long blockHash, String propName, int valueIndex, String itemId) {
        public BlockCloneItemDef {
            propName = propName == null ? "" : propName;
            itemId = itemId == null ? "" : itemId;
        }
    }

    /** Decoded 24-byte {@code MBEF} extra beacon-menu effect entry ({@code level} in {@code 1..=4}). */
    public record BeaconEffectDef(long effectHash, String effectId, int level) {
        public BeaconEffectDef {
            effectId = effectId == null ? "" : effectId;
        }
    }

    /** One {@code (key, value)} texture-slot binding in a {@link BlockModelDef}. */
    public record BlockModelTexture(String key, String value) {
        public BlockModelTexture {
            key = key == null ? "" : key;
            value = value == null ? "" : value;
        }
    }

    /** Decoded 64-byte {@code MIMD} declarative item-model template entry (with optional constant tints). */
    public record ItemModelDef(long itemHash, String parent, java.util.List<BlockModelTexture> textures, int[] tints) {
        public ItemModelDef {
            parent = parent == null ? "" : parent;
            textures = textures == null ? java.util.List.of() : java.util.List.copyOf(textures);
            tints = tints == null ? new int[0] : tints.clone();
        }
        @Override
        public int[] tints() {
            return tints.clone();
        }
    }

    /** Decoded 24-byte {@code MBCP} declarative state-property comparator signal table. */
    public record BlockComparatorPropDef(long blockHash, String propName, byte[] levels) {
        public BlockComparatorPropDef {
            propName = propName == null ? "" : propName;
            levels = levels == null ? new byte[0] : levels.clone();
        }
        @Override
        public byte[] levels() {
            return levels.clone();
        }
    }

    /**
     * Decoded 32-byte {@code MBSP} declarative state-property sided weak/strong redstone signal table.
     * {@code weak} has length {@code 6 * valueCount} (north-oriented, {@code 0..15}); {@code strong}
     * is either empty (all-zero) or length {@code 6 * valueCount}.
     */
    public record BlockSignalPropDef(long blockHash, String propName, byte[] weak, byte[] strong) {
        public BlockSignalPropDef {
            propName = propName == null ? "" : propName;
            weak = weak == null ? new byte[0] : weak.clone();
            strong = strong == null ? new byte[0] : strong.clone();
        }
        @Override
        public byte[] weak() {
            return weak.clone();
        }
        @Override
        public byte[] strong() {
            return strong.clone();
        }
    }

    /** Decoded 32-byte {@code MESD} per-entity-type hurt/death sound hash entry ({@code 0} = default/silent). */
    public record EntitySoundDef(long entityHash, long hurtHash, long deathHash) {}

    /** Decoded 24-byte {@code MEAD} declarative {@code entity_adds} selector. */
    public record EntityAddDef(long entryHash, String entry, boolean isTag) {
        public EntityAddDef {
            entry = entry == null ? "" : entry;
        }
    }

    /** Returns {@code true} when {@code s} is a valid {@code entity_adds} selector (excludes {@code minecraft:player} and {@code minecraft:air}). */
    public static boolean isValidEntityAddEntry(String s) {
        return isValidStackClickEntry(s) && !"minecraft:player".equals(s);
    }

    /** Decoded 32-byte {@code MPLS} declarative additive plant-support rule. */
    public record PlantSupportDef(
        long plantHash,
        long soilHash,
        String plant,
        String soil,
        boolean plantIsTag,
        boolean soilIsTag
    ) {
        public PlantSupportDef {
            plant = plant == null ? "" : plant;
            soil = soil == null ? "" : soil;
        }
    }

    /** Returns {@code true} when {@code s} is a valid {@code MPLS} block selector ({@code ns:path} or {@code #ns:path}, not {@code minecraft:air}). */
    public static boolean isValidPlantSupportEntry(String s) {
        return isValidStackClickEntry(s);
    }

    /** Compares two {@code MPLS} sort keys by unsigned {@code (plantHash, soilHash)}. */
    public static int comparePlantSupportKey(long plantA, long soilA, long plantB, long soilB) {
        int c = Long.compareUnsigned(plantA, plantB);
        return c != 0 ? c : Long.compareUnsigned(soilA, soilB);
    }

    /** Decoded 24-byte {@code MTMI} declarative armor trim material icon entry. */
    public record TrimMaterialIconDef(long materialHash, String material, String suffix) {
        public TrimMaterialIconDef {
            material = material == null ? "" : material;
            suffix = suffix == null ? "" : suffix;
        }
    }

    /** Returns {@code true} when {@code s} matches {@code [a-z0-9_.-]{1,64}}, is not {@code "."}, and has no {@code ".."}. */
    public static boolean isValidTrimMaterialSuffix(String s) {
        if (s == null || s.isEmpty() || s.length() > TRIM_MATERIAL_ICONS_MAX_SUFFIX_BYTES || ".".equals(s)) {
            return false;
        }
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-';
            if (!ok) return false;
            if (c == '.' && i > 0 && s.charAt(i - 1) == '.') return false;
        }
        return true;
    }

    /** Decoded 24-byte {@code MBMD} declarative block-model template entry. */
    public record BlockModelDef(long blockHash, String parent, java.util.List<BlockModelTexture> textures) {
        public BlockModelDef {
            parent = parent == null ? "" : parent;
            textures = textures == null ? java.util.List.of() : java.util.List.copyOf(textures);
        }
    }

    /** Decoded 32-byte {@code MBTC} declarative axe/shovel/hoe block transformation entry. */
    public record ToolChangeDef(long fromHash, String fromId, int tool, String targetId) {
        public ToolChangeDef {
            fromId = fromId == null ? "" : fromId;
            targetId = targetId == null ? "" : targetId;
        }
    }

    /** Decoded {@code MEXT}/{@code MDCI} v1 declarative {@code i32} {@code DataComponentType} definition. */
    public record IntComponentDef(String id, long idHash, int minVal, int maxVal) {}

    /** Decoded {@code MEXT}/{@code MIDC} v1 per-item default {@code i32} component binding. */
    public record ItemIntCompDefaultDef(long itemHash, long compHash, int defaultVal) {}

    /** Parsed {@code MEXT} payload bundle (empty when {@link #MCNT_FLAG_EXT_DIR} is clear). */
    public record Parsed(
        Map<Integer, DirEntry> entries,
        GameEventDef[] gameEvents,
        SpawnEggDef[] spawnEggs,
        ProjectileExtraDef[] projExtras,
        ItemExt2Def[] itemExt2,
        ItemAttrModDef[] itemAttrMods,
        SkullDef[] skulls,
        SmithingTemplateDef[] smithingTemplates,
        BlockTintDef[] blockTints,
        BlockAnimParticleDef[] blockAnimParticles,
        BlockTintProcDef[] blockTintProcs,
        SpawnPlacementDef[] spawnPlacements,
        ZombieDef[] zombies,
        BlockExt2Def[] blockExt2,
        PoiTypeDef[] poiTypes,
        VillagerProfDef[] villagerProfs,
        PotionDef[] potions,
        EntityExtDef[] entityExts,
        VanillaBlockLightDef[] vanillaBlockLights,
        BlockOpenSoundsDef[] blockOpenSounds,
        BlockCloneItemDef[] blockCloneItems,
        BeaconEffectDef[] beaconEffects,
        BlockModelDef[] blockModels,
        StackClickDef[] stackClicks,
        ToolChangeDef[] toolChanges,
        RaiderDef[] raiders,
        VillagerThreatDef[] villagerThreats,
        ItemUseDef[] itemUses,
        ItemBreakDef[] itemBreaks,
        ItemModelDef[] itemModels,
        BlockComparatorPropDef[] blockComparatorProps,
        EntitySoundDef[] entitySounds,
        EntityAddDef[] entityAdds,
        TrimMaterialIconDef[] trimMaterialIcons,
        BlockSignalPropDef[] blockSignalProps,
        PlantSupportDef[] plantSupports,
        IntComponentDef[] intComponents,
        ItemIntCompDefaultDef[] itemIntCompDefaults,
        BlockShapeAliasDef[] blockShapeAliases,
        BlockHeldOutlineDef[] blockHeldOutlines
    ) {
        public static final Parsed EMPTY = new Parsed(
            Map.of(), new GameEventDef[0], new SpawnEggDef[0],
            new ProjectileExtraDef[0], new ItemExt2Def[0], new ItemAttrModDef[0],
            new SkullDef[0], new SmithingTemplateDef[0], new BlockTintDef[0],
            new BlockAnimParticleDef[0], new BlockTintProcDef[0],
            new SpawnPlacementDef[0], new ZombieDef[0], new BlockExt2Def[0],
            new PoiTypeDef[0], new VillagerProfDef[0],
            new PotionDef[0], new EntityExtDef[0], new VanillaBlockLightDef[0],
            new BlockOpenSoundsDef[0], new BlockCloneItemDef[0], new BeaconEffectDef[0], new BlockModelDef[0], new StackClickDef[0], new ToolChangeDef[0], new RaiderDef[0], new VillagerThreatDef[0], new ItemUseDef[0], new ItemBreakDef[0], new ItemModelDef[0], new BlockComparatorPropDef[0], new EntitySoundDef[0], new EntityAddDef[0], new TrimMaterialIconDef[0], new BlockSignalPropDef[0], new PlantSupportDef[0], new IntComponentDef[0], new ItemIntCompDefaultDef[0], new BlockShapeAliasDef[0], new BlockHeldOutlineDef[0]);
    }

    /** Decoded {@code MEXT}/{@code MRAD} v1 raid-wave descriptor for one custom hostile entity. */
    public record RaiderDef(long entityHash, byte[] raidWaves) {
        public RaiderDef {
            if (raidWaves == null || raidWaves.length != RAIDER_WAVE_COUNT) {
                throw new IllegalArgumentException("MRAD raidWaves must have length " + RAIDER_WAVE_COUNT);
            }
            raidWaves = raidWaves.clone();
        }

        @Override
        public byte[] raidWaves() {
            return raidWaves.clone();
        }

        /**
         * Returns the spawn count for {@code wave} (1-based), matching vanilla
         * {@code Raid.getDefaultNumSpawns}: {@code raidWaves[isBonus ? numGroups : wave]}.
         */
        public int countForWave(int wave, boolean isBonus, int numGroups) {
            int idx = isBonus ? numGroups : wave;
            if (idx < 0 || idx >= RAIDER_WAVE_COUNT) {
                return 0;
            }
            return raidWaves[idx] & 0xFF;
        }
    }

    /** Decoded {@code MEXT}/{@code MVTH} v1 villager flee distance for one custom living entity. */
    public record VillagerThreatDef(long entityHash, float distance) {}

    /** Decoded {@code MEXT}/{@code MBSA} v1 one-step shared {@code MSH2} block-shape alias. */
    public record BlockShapeAliasDef(long blockHash, long sourceHash) {}

    /** Decoded {@code MEXT}/{@code MBHO} v1 per-block held-item outline override. */
    public record BlockHeldOutlineDef(long blockHash, String itemTag, Msh2ShapeReader.QuarterBox[] boxes) {
        public BlockHeldOutlineDef {
            if (boxes == null || boxes.length > BLOCK_HELD_OUTLINE_MAX_BOXES) {
                throw new IllegalArgumentException("MBHO boxes length out of bounds");
            }
            boxes = boxes.clone();
        }

        @Override
        public Msh2ShapeReader.QuarterBox[] boxes() {
            return boxes.clone();
        }
    }

    private record Range(long start, long end) {}

    /** Parses and validates the {@code MEXT} chain and known sub-tables from an {@code MCNT} v1 image. */
    public static Parsed parse(byte[] mcnt) {
        if (mcnt == null || mcnt.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("MCNT truncated for MEXT");
        }
        if (Xxh64.le32(mcnt, 0) != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("bad MCNT magic");
        }
        if ((Xxh64.le32(mcnt, 8) & MCNT_FLAG_EXT_DIR) == 0) {
            return Parsed.EMPTY;
        }
        long total = le64(mcnt, 16);
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > mcnt.length) {
            throw new IllegalArgumentException("MCNT total_bytes out of bounds");
        }
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, 28));
        boolean poolOk = poolLen == 0L
            ? (poolOff == 0L || (poolOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && poolOff <= total))
            : (poolOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && poolOff <= total && poolLen <= total - poolOff);
        if (!poolOk) {
            throw new IllegalArgumentException("MCNT string pool out of bounds");
        }
        long maxEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        if (poolLen > 0L && poolOff + poolLen > maxEnd) {
            maxEnd = poolOff + poolLen;
        }
        for (int t = 0; t < ItemDef88.MCNT_TABLE_COUNT; t++) {
            int db = ItemDef88.MCNT_HEADER_BYTES + t * ItemDef88.MCNT_DIR_ENTRY_BYTES;
            long tOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, db));
            long tCnt = Integer.toUnsignedLong(Xxh64.le32(mcnt, db + 4));
            long tStr = Integer.toUnsignedLong(Xxh64.le32(mcnt, db + 8));
            if (tCnt > 0L && tStr > 0L && tOff <= total && tCnt <= (total - tOff) / tStr) {
                long end = tOff + tCnt * tStr;
                if (end > maxEnd) {
                    maxEnd = end;
                }
            }
        }

        long curOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MEXT_DIR_EXT_OFF));
        long minNext = maxEnd;
        int depth = 0;
        ArrayList<Range> ranges = new ArrayList<>();
        HashSet<Integer> seenTags = new HashSet<>();
        HashMap<Integer, DirEntry> entries = new HashMap<>();
        while (true) {
            if (depth >= MEXT_MAX_CHAIN) {
                throw new IllegalArgumentException("MEXT chain exceeds max depth " + MEXT_MAX_CHAIN);
            }
            if (curOff < minNext || (curOff & 7L) != 0L || curOff > total || MEXT_HEADER_BYTES > total - curOff) {
                throw new IllegalArgumentException("MEXT block offset out of bounds or unaligned: " + curOff);
            }
            int bo = (int) curOff;
            if (Xxh64.le32(mcnt, bo) != MEXT_MAGIC) {
                throw new IllegalArgumentException("bad MEXT magic at " + curOff);
            }
            int ver = le16u(mcnt, bo + 4);
            int cnt = le16u(mcnt, bo + 6);
            long nextOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, bo + 8));
            int reserved = Xxh64.le32(mcnt, bo + 12);
            if (ver != MEXT_VERSION) {
                throw new IllegalArgumentException("unsupported MEXT version: " + ver);
            }
            if (reserved != 0) {
                throw new IllegalArgumentException("MEXT non-zero reserved header field");
            }
            long rem = total - curOff - MEXT_HEADER_BYTES;
            if (cnt > MEXT_MAX_ENTRIES || cnt > rem / MEXT_ENTRY_BYTES) {
                throw new IllegalArgumentException("MEXT entry count out of bounds: " + cnt);
            }
            long blockEnd = curOff + MEXT_HEADER_BYTES + (long) cnt * MEXT_ENTRY_BYTES;
            addDisjoint(ranges, curOff, blockEnd, "MEXT block");

            int prevTag = 0;
            for (int i = 0; i < cnt; i++) {
                int at = bo + MEXT_HEADER_BYTES + i * MEXT_ENTRY_BYTES;
                int tag = Xxh64.le32(mcnt, at);
                long eOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, at + 4));
                long eLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, at + 8));
                int eVer = le16u(mcnt, at + 12);
                int eFlags = le16u(mcnt, at + 14);
                if (tag == 0 || (i > 0 && Integer.compareUnsigned(tag, prevTag) <= 0)) {
                    throw new IllegalArgumentException("MEXT tag unsorted or zero at index " + i);
                }
                if ((eFlags & ~ENTRY_FLAGS_MASK) != 0) {
                    throw new IllegalArgumentException("MEXT unknown entry flags: " + eFlags);
                }
                if (!seenTags.add(Integer.valueOf(tag))) {
                    throw new IllegalArgumentException("MEXT duplicate tag across chain: 0x" + Integer.toHexString(tag));
                }
                if (eOff < maxEnd || (eOff & 7L) != 0L || eOff > total || eLen > total - eOff) {
                    throw new IllegalArgumentException("MEXT entry out of bounds or unaligned for tag 0x" + Integer.toHexString(tag));
                }
                if (eLen > 0L) {
                    addDisjoint(ranges, eOff, eOff + eLen, "MEXT entry");
                }
                if (!isKnownTag(tag) && (eFlags & ENTRY_FLAG_REQUIRED) != 0) {
                    throw new IllegalArgumentException("MEXT unsupported required tag: 0x" + Integer.toHexString(tag));
                }
                entries.put(Integer.valueOf(tag), new DirEntry(tag, (int) eOff, (int) eLen, eVer, eFlags));
                prevTag = tag;
            }
            if (nextOff == 0L) {
                break;
            }
            minNext = blockEnd;
            curOff = nextOff;
            depth++;
        }

        DirEntry mgev = entries.get(Integer.valueOf(MGEV_MAGIC));
        GameEventDef[] gameEvents = mgev != null
            ? parseGameEvents(mcnt, mgev, (int) poolOff, (int) poolLen)
            : new GameEventDef[0];
        DirEntry mseg = entries.get(Integer.valueOf(MSEG_MAGIC));
        SpawnEggDef[] spawnEggs = mseg != null
            ? parseSpawnEggs(mcnt, mseg, (int) poolOff, (int) poolLen)
            : new SpawnEggDef[0];
        DirEntry mprj = entries.get(Integer.valueOf(MPRJ_MAGIC));
        ProjectileExtraDef[] projExtras = mprj != null
            ? parseProjExtras(mcnt, mprj, (int) poolOff, (int) poolLen)
            : new ProjectileExtraDef[0];
        DirEntry mit2 = entries.get(Integer.valueOf(MIT2_MAGIC));
        ItemExt2Def[] itemExt2 = mit2 != null
            ? parseItemExt2(mcnt, mit2, (int) poolOff, (int) poolLen)
            : new ItemExt2Def[0];
        DirEntry miam = entries.get(Integer.valueOf(MIAM_MAGIC));
        ItemAttrModDef[] itemAttrMods = miam != null
            ? parseItemAttrMods(mcnt, miam, (int) poolOff, (int) poolLen)
            : new ItemAttrModDef[0];
        DirEntry mskl = entries.get(Integer.valueOf(MSKL_MAGIC));
        SkullDef[] skulls = mskl != null
            ? parseSkulls(mcnt, mskl, (int) poolOff, (int) poolLen)
            : new SkullDef[0];
        DirEntry msmt = entries.get(Integer.valueOf(MSMT_MAGIC));
        SmithingTemplateDef[] smithingTemplates = msmt != null
            ? parseSmithingTemplates(mcnt, msmt, (int) poolOff, (int) poolLen)
            : new SmithingTemplateDef[0];
        DirEntry mbtn = entries.get(Integer.valueOf(MBTN_MAGIC));
        BlockTintDef[] blockTints = mbtn != null ? parseBlockTints(mcnt, mbtn) : new BlockTintDef[0];
        DirEntry mbap = entries.get(Integer.valueOf(MBAP_MAGIC));
        BlockAnimParticleDef[] blockAnimParticles = mbap != null
            ? parseBlockAnimParticles(mcnt, mbap, (int) poolOff, (int) poolLen)
            : new BlockAnimParticleDef[0];
        DirEntry mbtp = entries.get(Integer.valueOf(MBTP_MAGIC));
        BlockTintProcDef[] blockTintProcs = mbtp != null ? parseBlockTintProcs(mcnt, mbtp) : new BlockTintProcDef[0];
        DirEntry mspn = entries.get(Integer.valueOf(MSPN_MAGIC));
        SpawnPlacementDef[] spawnPlacements = mspn != null ? parseSpawnPlacements(mcnt, mspn) : new SpawnPlacementDef[0];
        DirEntry mzmb = entries.get(Integer.valueOf(MZMB_MAGIC));
        ZombieDef[] zombies = mzmb != null ? parseZombies(mcnt, mzmb, (int) poolOff, (int) poolLen) : new ZombieDef[0];
        DirEntry mbx2 = entries.get(Integer.valueOf(MBX2_MAGIC));
        BlockExt2Def[] blockExt2 = mbx2 != null ? parseBlockExt2(mcnt, mbx2, (int) poolOff, (int) poolLen) : new BlockExt2Def[0];
        DirEntry mpoi = entries.get(Integer.valueOf(MPOI_MAGIC));
        PoiTypeDef[] poiTypes = mpoi != null ? parsePoiTypes(mcnt, mpoi, (int) poolOff, (int) poolLen) : new PoiTypeDef[0];
        DirEntry mvpr = entries.get(Integer.valueOf(MVPR_MAGIC));
        VillagerProfDef[] villagerProfs = mvpr != null ? parseVillagerProfs(mcnt, mvpr, (int) poolOff, (int) poolLen) : new VillagerProfDef[0];
        DirEntry mpot = entries.get(Integer.valueOf(MPOT_MAGIC));
        PotionDef[] potions = mpot != null
            ? parsePotions(mcnt, mpot, (int) poolOff, (int) poolLen)
            : new PotionDef[0];
        DirEntry menx = entries.get(Integer.valueOf(MENX_MAGIC));
        EntityExtDef[] entityExts = menx != null
            ? parseEntityExts(mcnt, menx, (int) poolOff, (int) poolLen)
            : new EntityExtDef[0];
        DirEntry mvbl = entries.get(Integer.valueOf(MVBL_MAGIC));
        VanillaBlockLightDef[] vanillaBlockLights = mvbl != null
            ? parseVanillaBlockLights(mcnt, mvbl, (int) poolOff, (int) poolLen)
            : new VanillaBlockLightDef[0];
        DirEntry mbso = entries.get(Integer.valueOf(MBSO_MAGIC));
        BlockOpenSoundsDef[] blockOpenSounds = mbso != null
            ? parseBlockOpenSounds(mcnt, mbso, (int) poolOff, (int) poolLen)
            : new BlockOpenSoundsDef[0];
        DirEntry mbci = entries.get(Integer.valueOf(MBCI_MAGIC));
        BlockCloneItemDef[] blockCloneItems = mbci != null
            ? parseBlockCloneItems(mcnt, mbci, (int) poolOff, (int) poolLen)
            : new BlockCloneItemDef[0];
        DirEntry mbef = entries.get(Integer.valueOf(MBEF_MAGIC));
        BeaconEffectDef[] beaconEffects = mbef != null
            ? parseBeaconEffects(mcnt, mbef, (int) poolOff, (int) poolLen)
            : new BeaconEffectDef[0];
        DirEntry mbmd = entries.get(Integer.valueOf(MBMD_MAGIC));
        BlockModelDef[] blockModels = mbmd != null
            ? parseBlockModels(mcnt, mbmd, (int) poolOff, (int) poolLen)
            : new BlockModelDef[0];
        DirEntry msck = entries.get(Integer.valueOf(MSCK_MAGIC));
        StackClickDef[] stackClicks = msck != null
            ? parseStackClicks(mcnt, msck, (int) poolOff, (int) poolLen)
            : new StackClickDef[0];
        DirEntry mbtc = entries.get(Integer.valueOf(MBTC_MAGIC));
        ToolChangeDef[] toolChanges = mbtc != null
            ? parseToolChanges(mcnt, mbtc, (int) poolOff, (int) poolLen)
            : new ToolChangeDef[0];
        DirEntry mrad = entries.get(Integer.valueOf(MRAD_MAGIC));
        RaiderDef[] raiders = mrad != null ? parseRaiders(mcnt, mrad) : new RaiderDef[0];
        DirEntry mvth = entries.get(Integer.valueOf(MVTH_MAGIC));
        VillagerThreatDef[] villagerThreats = mvth != null ? parseVillagerThreats(mcnt, mvth) : new VillagerThreatDef[0];
        DirEntry mius = entries.get(Integer.valueOf(MIUS_MAGIC));
        ItemUseDef[] itemUses = mius != null ? parseItemUses(mcnt, mius, (int) poolOff, (int) poolLen) : new ItemUseDef[0];
        DirEntry mibk = entries.get(Integer.valueOf(MIBK_MAGIC));
        ItemBreakDef[] itemBreaks = mibk != null ? parseItemBreaks(mcnt, mibk, (int) poolOff, (int) poolLen) : new ItemBreakDef[0];
        DirEntry mimd = entries.get(Integer.valueOf(MIMD_MAGIC));
        ItemModelDef[] itemModels = mimd != null ? parseItemModels(mcnt, mimd, (int) poolOff, (int) poolLen) : new ItemModelDef[0];
        DirEntry mbcp = entries.get(Integer.valueOf(MBCP_MAGIC));
        BlockComparatorPropDef[] blockComparatorProps = mbcp != null
            ? parseBlockComparatorProps(mcnt, mbcp, (int) poolOff, (int) poolLen)
            : new BlockComparatorPropDef[0];
        DirEntry mesd = entries.get(Integer.valueOf(MESD_MAGIC));
        EntitySoundDef[] entitySounds = mesd != null ? parseEntitySounds(mcnt, mesd) : new EntitySoundDef[0];
        DirEntry mead = entries.get(Integer.valueOf(MEAD_MAGIC));
        EntityAddDef[] entityAdds = mead != null ? parseEntityAdds(mcnt, mead, (int) poolOff, (int) poolLen) : new EntityAddDef[0];
        DirEntry mtmi = entries.get(Integer.valueOf(MTMI_MAGIC));
        TrimMaterialIconDef[] trimMaterialIcons = mtmi != null ? parseTrimMaterialIcons(mcnt, mtmi, (int) poolOff, (int) poolLen) : new TrimMaterialIconDef[0];
        DirEntry mbsp = entries.get(Integer.valueOf(MBSP_MAGIC));
        BlockSignalPropDef[] blockSignalProps = mbsp != null
            ? parseBlockSignalProps(mcnt, mbsp, (int) poolOff, (int) poolLen)
            : new BlockSignalPropDef[0];
        DirEntry mpls = entries.get(Integer.valueOf(MPLS_MAGIC));
        PlantSupportDef[] plantSupports = mpls != null
            ? parsePlantSupports(mcnt, mpls, (int) poolOff, (int) poolLen)
            : new PlantSupportDef[0];
        DirEntry mdci = entries.get(Integer.valueOf(MDCI_MAGIC));
        IntComponentDef[] intComponents = mdci != null
            ? parseIntComponents(mcnt, mdci, (int) poolOff, (int) poolLen)
            : new IntComponentDef[0];
        DirEntry midc = entries.get(Integer.valueOf(MIDC_MAGIC));
        ItemIntCompDefaultDef[] itemIntCompDefaults = midc != null
            ? parseItemIntCompDefaults(mcnt, midc, intComponents)
            : new ItemIntCompDefaultDef[0];
        DirEntry mbsa = entries.get(Integer.valueOf(MBSA_MAGIC));
        BlockShapeAliasDef[] blockShapeAliases = mbsa != null
            ? parseBlockShapeAliases(mcnt, mbsa)
            : new BlockShapeAliasDef[0];
        DirEntry mbho = entries.get(Integer.valueOf(MBHO_MAGIC));
        BlockHeldOutlineDef[] blockHeldOutlines = mbho != null
            ? parseBlockHeldOutlines(mcnt, mbho, (int) poolOff, (int) poolLen)
            : new BlockHeldOutlineDef[0];
        return new Parsed(Collections.unmodifiableMap(entries), gameEvents, spawnEggs,
            projExtras, itemExt2, itemAttrMods, skulls, smithingTemplates, blockTints, blockAnimParticles, blockTintProcs,
            spawnPlacements, zombies, blockExt2, poiTypes, villagerProfs, potions, entityExts, vanillaBlockLights,
            blockOpenSounds, blockCloneItems, beaconEffects, blockModels, stackClicks, toolChanges, raiders, villagerThreats, itemUses, itemBreaks, itemModels, blockComparatorProps, entitySounds, entityAdds, trimMaterialIcons, blockSignalProps, plantSupports, intComponents, itemIntCompDefaults, blockShapeAliases, blockHeldOutlines);
    }

    private static boolean isKnownTag(int tag) {
        return tag == MGEV_MAGIC || tag == MSEG_MAGIC || tag == MPRJ_MAGIC
            || tag == MIT2_MAGIC || tag == MIAM_MAGIC || tag == MSKL_MAGIC || tag == MSMT_MAGIC
            || tag == MBTN_MAGIC || tag == MBAP_MAGIC || tag == MBTP_MAGIC
            || tag == MSPN_MAGIC || tag == MZMB_MAGIC || tag == MBX2_MAGIC
            || tag == MPOI_MAGIC || tag == MVPR_MAGIC
            || tag == MPOT_MAGIC || tag == MENX_MAGIC || tag == MVBL_MAGIC || tag == MBSO_MAGIC || tag == MBCI_MAGIC || tag == MBEF_MAGIC || tag == MBMD_MAGIC || tag == MSCK_MAGIC || tag == MBTC_MAGIC || tag == MRAD_MAGIC || tag == MVTH_MAGIC || tag == MIUS_MAGIC || tag == MIBK_MAGIC || tag == MIMD_MAGIC || tag == MBCP_MAGIC || tag == MESD_MAGIC || tag == MEAD_MAGIC || tag == MTMI_MAGIC || tag == MBSP_MAGIC || tag == MPLS_MAGIC || tag == MDCI_MAGIC || tag == MIDC_MAGIC || tag == MBSA_MAGIC || tag == MBHO_MAGIC;
    }

    /**
     * Returns {@code true} when {@code id} is a strict lowercase {@code "ns:path"} ({@code 3..=256}
     * ASCII bytes) whose namespace is not reserved ({@code minecraft}, {@code marrow}, {@code c}).
     */
    public static boolean isValidIntComponentId(String id) {
        if (id == null || id.length() < 3 || id.length() > INT_COMPONENT_MAX_ID_BYTES) {
            return false;
        }
        int colon = id.indexOf(':');
        if (colon <= 0 || colon >= id.length() - 1 || id.indexOf(':', colon + 1) >= 0) {
            return false;
        }
        String ns = id.substring(0, colon);
        if (ns.length() > 64 || "minecraft".equals(ns) || "marrow".equals(ns) || "c".equals(ns)) {
            return false;
        }
        if (ns.charAt(0) == '.' || ns.charAt(ns.length() - 1) == '.' || ns.contains("..")) {
            return false;
        }
        for (int i = 0; i < ns.length(); i++) {
            char c = ns.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        String path = id.substring(colon + 1);
        if (path.charAt(0) == '/' || path.charAt(path.length() - 1) == '/' || path.contains("//")) {
            return false;
        }
        int segStart = 0;
        for (int i = 0; i <= path.length(); i++) {
            if (i == path.length() || path.charAt(i) == '/') {
                int segLen = i - segStart;
                if (segLen == 0) return false;
                if (segLen == 1 && path.charAt(segStart) == '.') return false;
                if (segLen == 2 && path.charAt(segStart) == '.' && path.charAt(segStart + 1) == '.') return false;
                segStart = i + 1;
            } else {
                char c = path.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Unsigned lexicographic comparison of {@code (itemHash, compHash)} keys for {@code MIDC}. */
    public static int compareItemIntCompKey(long i1, long c1, long i2, long c2) {
        int ci = Long.compareUnsigned(i1, i2);
        return ci != 0 ? ci : Long.compareUnsigned(c1, c2);
    }

    private static IntComponentDef findIntComponent(IntComponentDef[] sorted, long targetHash) {
        int lo = 0;
        int hi = sorted.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            int cmp = Long.compareUnsigned(sorted[mid].idHash(), targetHash);
            if (cmp < 0) lo = mid + 1;
            else if (cmp > 0) hi = mid;
            else return sorted[mid];
        }
        return null;
    }

    private static IntComponentDef[] parseIntComponents(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MDCI_VERSION) {
            throw new IllegalArgumentException("unsupported MDCI version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MDCI_MAGIC, STRIDE_INT_COMPONENT, MDCI_VERSION, INT_COMPONENT_MAX_COUNT, "MDCI");
        IntComponentDef[] out = new IntComponentDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_INT_COMPONENT;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prevHash) <= 0)) {
                throw new IllegalArgumentException("MDCI id_hash zero, unsorted, or duplicate at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int minVal = Xxh64.le32(mcnt, at + 16);
            int maxVal = Xxh64.le32(mcnt, at + 20);
            int flags = Xxh64.le32(mcnt, at + 24);
            int rsv = Xxh64.le32(mcnt, at + 28);
            if (nLen < 3 || nLen > INT_COMPONENT_MAX_ID_BYTES || minVal > maxVal || flags != 0 || rsv != 0) {
                throw new IllegalArgumentException("MDCI invalid record at " + i);
            }
            String id = readUtf8(mcnt, poolOff, poolLen, nOff, nLen);
            if (!isValidIntComponentId(id) || Xxh64.hash(id) != h) {
                throw new IllegalArgumentException("MDCI invalid id or hash mismatch at " + i + ": " + id);
            }
            out[i] = new IntComponentDef(id, h, minVal, maxVal);
            prevHash = h;
        }
        return out;
    }

    private static ItemIntCompDefaultDef[] parseItemIntCompDefaults(byte[] mcnt, DirEntry e, IntComponentDef[] comps) {
        if (e.version() != MIDC_VERSION) {
            throw new IllegalArgumentException("unsupported MIDC version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MIDC_MAGIC, STRIDE_ITEM_INT_COMP_DEFAULT, MIDC_VERSION, ITEM_INT_COMP_DEFAULT_MAX_COUNT, "MIDC");
        ItemIntCompDefaultDef[] out = new ItemIntCompDefaultDef[cnt];
        long prevItem = 0L;
        long prevComp = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ITEM_INT_COMP_DEFAULT;
            long itemHash = le64(mcnt, at);
            long compHash = le64(mcnt, at + 8);
            int defaultVal = Xxh64.le32(mcnt, at + 16);
            int flags = Xxh64.le32(mcnt, at + 20);
            if (itemHash == 0L || compHash == 0L || flags != 0) {
                throw new IllegalArgumentException("MIDC invalid record at " + i);
            }
            if (i > 0 && compareItemIntCompKey(prevItem, prevComp, itemHash, compHash) >= 0) {
                throw new IllegalArgumentException("MIDC key unsorted or duplicate at " + i);
            }
            IntComponentDef cd = findIntComponent(comps, compHash);
            if (cd == null) {
                throw new IllegalArgumentException("MIDC references undeclared MDCI component at " + i);
            }
            if (defaultVal < cd.minVal() || defaultVal > cd.maxVal()) {
                throw new IllegalArgumentException("MIDC default_val out of bounds at " + i);
            }
            out[i] = new ItemIntCompDefaultDef(itemHash, compHash, defaultVal);
            prevItem = itemHash;
            prevComp = compHash;
        }
        return out;
    }
    private static BlockShapeAliasDef[] parseBlockShapeAliases(byte[] mcnt, DirEntry e) {
        if (e.version() != MBSA_VERSION) {
            throw new IllegalArgumentException("unsupported MBSA version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MBSA_MAGIC, STRIDE_BLOCK_SHAPE_ALIAS, MBSA_VERSION, BLOCK_SHAPE_ALIAS_MAX_COUNT, "MBSA");
        BlockShapeAliasDef[] out = new BlockShapeAliasDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_SHAPE_ALIAS;
            long blockHash = le64(mcnt, at);
            long sourceHash = le64(mcnt, at + 8);
            long reserved = le64(mcnt, at + 16);
            if (blockHash == 0L || sourceHash == 0L || blockHash == sourceHash || reserved != 0L) {
                throw new IllegalArgumentException("MBSA invalid record at " + i);
            }
            if (i > 0 && Long.compareUnsigned(prev, blockHash) >= 0) {
                throw new IllegalArgumentException("MBSA block_hash unsorted or duplicate at " + i);
            }
            out[i] = new BlockShapeAliasDef(blockHash, sourceHash);
            prev = blockHash;
        }
        for (int i = 0; i < cnt; i++) {
            long src = out[i].sourceHash();
            int lo = 0;
            int hi = cnt;
            while (lo < hi) {
                int mid = lo + ((hi - lo) >>> 1);
                int cmp = Long.compareUnsigned(out[mid].blockHash(), src);
                if (cmp == 0) {
                    throw new IllegalArgumentException("MBSA chained alias at " + i);
                }
                if (cmp < 0) lo = mid + 1; else hi = mid;
            }
        }
        return out;
    }

    private static BlockHeldOutlineDef[] parseBlockHeldOutlines(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBHO_VERSION) {
            throw new IllegalArgumentException("unsupported MBHO version: " + e.version());
        }
        int off = e.offset();
        int len = e.length();
        if (len < 16 || off < 0 || len > mcnt.length - off) {
            throw new IllegalArgumentException("MBHO header out of bounds");
        }
        if (Xxh64.le32(mcnt, off) != MBHO_MAGIC) {
            throw new IllegalArgumentException("bad MBHO magic");
        }
        long cntL = Integer.toUnsignedLong(Xxh64.le32(mcnt, off + 4));
        int stride = Xxh64.le32(mcnt, off + 8);
        int ver = Xxh64.le32(mcnt, off + 12);
        if (ver != MBHO_VERSION || stride != STRIDE_BLOCK_HELD_OUTLINE) {
            throw new IllegalArgumentException("bad MBHO version/stride");
        }
        int rem = len - 16;
        if (cntL > BLOCK_HELD_OUTLINE_MAX_COUNT || cntL > rem / STRIDE_BLOCK_HELD_OUTLINE) {
            throw new IllegalArgumentException("MBHO count out of bounds: " + cntL);
        }
        int cnt = (int) cntL;
        int hdrBytes = cnt * STRIDE_BLOCK_HELD_OUTLINE;
        int boxBytes = rem - hdrBytes;
        if ((boxBytes % BLOCK_HELD_OUTLINE_BOX_BYTES) != 0) {
            throw new IllegalArgumentException("MBHO trailing box bytes unaligned");
        }
        int boxTotal = boxBytes / BLOCK_HELD_OUTLINE_BOX_BYTES;
        if (boxTotal > BLOCK_HELD_OUTLINE_MAX_BOXES_TOTAL || boxTotal > cntL * BLOCK_HELD_OUTLINE_MAX_BOXES) {
            throw new IllegalArgumentException("MBHO box count exceeds cap: " + boxTotal);
        }
        int boxBase = off + 16 + hdrBytes;
        Msh2ShapeReader.QuarterBox[] pool = new Msh2ShapeReader.QuarterBox[boxTotal];
        for (int bi = 0; bi < boxTotal; bi++) {
            int at = boxBase + bi * BLOCK_HELD_OUTLINE_BOX_BYTES;
            short minX = (short) le16u(mcnt, at);
            short minY = (short) le16u(mcnt, at + 2);
            short minZ = (short) le16u(mcnt, at + 4);
            short maxX = (short) le16u(mcnt, at + 6);
            short maxY = (short) le16u(mcnt, at + 8);
            short maxZ = (short) le16u(mcnt, at + 10);
            if (minX > maxX || minY > maxY || minZ > maxZ
                || minX < BLOCK_HELD_OUTLINE_MIN_COORD || maxX > BLOCK_HELD_OUTLINE_MAX_COORD
                || minY < BLOCK_HELD_OUTLINE_MIN_COORD || maxY > BLOCK_HELD_OUTLINE_MAX_COORD
                || minZ < BLOCK_HELD_OUTLINE_MIN_COORD || maxZ > BLOCK_HELD_OUTLINE_MAX_COORD) {
                throw new IllegalArgumentException("MBHO invalid QuarterBox at pool index " + bi);
            }
            pool[bi] = new Msh2ShapeReader.QuarterBox(minX, minY, minZ, maxX, maxY, maxZ);
        }
        BlockHeldOutlineDef[] out = new BlockHeldOutlineDef[cnt];
        long prev = 0L;
        int base = off + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_HELD_OUTLINE;
            long blockHash = le64(mcnt, at);
            int tOff = Xxh64.le32(mcnt, at + 8);
            int tLen = Xxh64.le32(mcnt, at + 12);
            long firstBox = Integer.toUnsignedLong(Xxh64.le32(mcnt, at + 16));
            int boxCnt = le16u(mcnt, at + 20);
            int flags = le16u(mcnt, at + 22);
            if (blockHash == 0L || flags != 0 || boxCnt > BLOCK_HELD_OUTLINE_MAX_BOXES) {
                throw new IllegalArgumentException("MBHO invalid record at " + i);
            }
            if (i > 0 && Long.compareUnsigned(prev, blockHash) >= 0) {
                throw new IllegalArgumentException("MBHO block_hash unsorted or duplicate at " + i);
            }
            String tag = readUtf8(mcnt, poolOff, poolLen, tOff, tLen);
            if (!isValidBlockOpenSoundId(tag)) {
                throw new IllegalArgumentException("MBHO invalid item_tag at " + i + ": " + tag);
            }
            if (boxCnt == 0) {
                if (firstBox != 0L) {
                    throw new IllegalArgumentException("MBHO non-zero first_box for empty span at " + i);
                }
                out[i] = new BlockHeldOutlineDef(blockHash, tag, new Msh2ShapeReader.QuarterBox[0]);
            } else {
                if (firstBox > boxTotal || boxCnt > boxTotal - firstBox) {
                    throw new IllegalArgumentException("MBHO box span out of bounds at " + i);
                }
                Msh2ShapeReader.QuarterBox[] slice = java.util.Arrays.copyOfRange(pool, (int) firstBox, (int) firstBox + boxCnt);
                out[i] = new BlockHeldOutlineDef(blockHash, tag, slice);
            }
            prev = blockHash;
        }
        return out;
    }

    private static SpawnPlacementDef[] parseSpawnPlacements(byte[] mcnt, DirEntry e) {
        if (e.version() != MSPN_VERSION) {
            throw new IllegalArgumentException("unsupported MSPN version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MSPN_MAGIC, STRIDE_SPAWN_PLACEMENT, MSPN_VERSION, SPAWN_PLACEMENT_MAX_COUNT, "MSPN");
        SpawnPlacementDef[] out = new SpawnPlacementDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_SPAWN_PLACEMENT;
            long eh = le64(mcnt, at);
            int pt = mcnt[at + 8] & 0xFF;
            int hm = mcnt[at + 9] & 0xFF;
            int pred = mcnt[at + 10] & 0xFF;
            int rsv1 = mcnt[at + 11] & 0xFF;
            int rsv2 = Xxh64.le32(mcnt, at + 12);
            if (eh == 0L || pt > SPAWN_PLACE_MAX || hm > SPAWN_HM_MAX || pred > SPAWN_PRED_MAX || rsv1 != 0 || rsv2 != 0) {
                throw new IllegalArgumentException("MSPN invalid record at " + i);
            }
            if (i > 0 && Long.compareUnsigned(eh, prev) <= 0) {
                throw new IllegalArgumentException("MSPN entity_hash unsorted or duplicate at " + i);
            }
            out[i] = new SpawnPlacementDef(eh, pt, hm, pred);
            prev = eh;
        }
        return out;
    }

    private static PoiTypeDef[] parsePoiTypes(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MPOI_VERSION) throw new IllegalArgumentException("unsupported MPOI version: " + e.version());
        int cnt = validateFixedHeader(mcnt, e, MPOI_MAGIC, STRIDE_POI_TYPE, MPOI_VERSION, POI_TYPE_MAX_COUNT, "MPOI");
        PoiTypeDef[] out = new PoiTypeDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_POI_TYPE;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prev) <= 0)) {
                throw new IllegalArgumentException("MPOI id_hash invalid or unsorted at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int bOff = Xxh64.le32(mcnt, at + 16);
            int bLen = Xxh64.le32(mcnt, at + 20);
            int tickets = le16u(mcnt, at + 24);
            int range = le16u(mcnt, at + 26);
            int rsv = Xxh64.le32(mcnt, at + 28);
            if (nLen <= 0 || bLen <= 0 || tickets < 1 || tickets > POI_MAX_TICKETS
                || range < 1 || range > POI_MAX_RANGE || rsv != 0) {
                throw new IllegalArgumentException("MPOI invalid record at " + i);
            }
            out[i] = new PoiTypeDef(h, readUtf8(mcnt, poolOff, poolLen, nOff, nLen),
                readUtf8(mcnt, poolOff, poolLen, bOff, bLen), tickets, range);
            prev = h;
        }
        return out;
    }

    private static VillagerThreatDef[] parseVillagerThreats(byte[] mcnt, DirEntry e) {
        if (e.version() != MVTH_VERSION) {
            throw new IllegalArgumentException("unsupported MVTH version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MVTH_MAGIC, STRIDE_VILLAGER_THREAT, MVTH_VERSION, VILLAGER_THREATS_MAX_COUNT, "MVTH");
        VillagerThreatDef[] out = new VillagerThreatDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_VILLAGER_THREAT;
            long eh = le64(mcnt, at);
            float dist = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 8));
            int rsv = Xxh64.le32(mcnt, at + 12);
            if (eh == 0L) {
                throw new IllegalArgumentException("MVTH zero entity_hash at " + i);
            }
            if (i > 0 && Long.compareUnsigned(eh, prev) <= 0) {
                throw new IllegalArgumentException("MVTH entity_hash unsorted or duplicate at " + i);
            }
            if (!Float.isFinite(dist) || dist <= 0.0f || dist > VILLAGER_THREAT_MAX_DISTANCE || rsv != 0) {
                throw new IllegalArgumentException("MVTH invalid distance/reserved at " + i);
            }
            out[i] = new VillagerThreatDef(eh, dist);
            prev = eh;
        }
        return out;
    }

    private static RaiderDef[] parseRaiders(byte[] mcnt, DirEntry e) {
        if (e.version() != MRAD_VERSION) {
            throw new IllegalArgumentException("unsupported MRAD version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MRAD_MAGIC, STRIDE_RAIDER, MRAD_VERSION, RAIDERS_MAX_COUNT, "MRAD");
        RaiderDef[] out = new RaiderDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_RAIDER;
            long eh = le64(mcnt, at);
            if (eh == 0L) {
                throw new IllegalArgumentException("MRAD zero entity_hash at " + i);
            }
            if (i > 0 && Long.compareUnsigned(eh, prev) <= 0) {
                throw new IllegalArgumentException("MRAD entity_hash unsorted or duplicate at " + i);
            }
            byte[] waves = new byte[RAIDER_WAVE_COUNT];
            boolean any = false;
            for (int w = 0; w < RAIDER_WAVE_COUNT; w++) {
                int c = mcnt[at + 8 + w] & 0xFF;
                if (c > RAIDER_MAX_PER_WAVE) {
                    throw new IllegalArgumentException("MRAD wave count " + c + " exceeds " + RAIDER_MAX_PER_WAVE + " at " + i);
                }
                if (c > 0) any = true;
                waves[w] = (byte) c;
            }
            if (!any) {
                throw new IllegalArgumentException("MRAD all-zero raid_waves at " + i);
            }
            out[i] = new RaiderDef(eh, waves);
            prev = eh;
        }
        return out;
    }

    private static ZombieDef[] parseZombies(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MZMB_VERSION) {
            throw new IllegalArgumentException("unsupported MZMB version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MZMB_MAGIC, STRIDE_ZOMBIE_DEF, MZMB_VERSION, ZOMBIE_DEF_MAX_COUNT, "MZMB");
        ZombieDef[] out = new ZombieDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ZOMBIE_DEF;
            long eh = le64(mcnt, at);
            int tOff = Xxh64.le32(mcnt, at + 8);
            int tLen = Xxh64.le32(mcnt, at + 12);
            int eOff = Xxh64.le32(mcnt, at + 16);
            int eLen = Xxh64.le32(mcnt, at + 20);
            int flags = mcnt[at + 24] & 0xFF;
            int sound = mcnt[at + 25] & 0xFF;
            int rsv1 = le16u(mcnt, at + 26);
            int rsv2 = Xxh64.le32(mcnt, at + 28);
            if (eh == 0L || (flags & ~ZOMBIE_FLAGS_MASK) != 0 || sound > ZOMBIE_SOUND_MAX || rsv1 != 0 || rsv2 != 0) {
                throw new IllegalArgumentException("MZMB invalid record at " + i);
            }
            if (i > 0 && Long.compareUnsigned(eh, prev) <= 0) {
                throw new IllegalArgumentException("MZMB entity_hash unsorted or duplicate at " + i);
            }
            String tex = tLen > 0 ? readUtf8(mcnt, poolOff, poolLen, tOff, tLen) : "";
            String eyes = eLen > 0 ? readUtf8(mcnt, poolOff, poolLen, eOff, eLen) : "";
            out[i] = new ZombieDef(eh, tex, eyes, flags, sound);
            prev = eh;
        }
        return out;
    }

    private static BlockExt2Def[] parseBlockExt2(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBX2_VERSION) {
            throw new IllegalArgumentException("unsupported MBX2 version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MBX2_MAGIC, STRIDE_BLOCK_EXT2, MBX2_VERSION, BLOCK_EXT2_MAX_COUNT, "MBX2");
        BlockExt2Def[] out = new BlockExt2Def[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_EXT2;
            long bh = le64(mcnt, at);
            int flags = Xxh64.le32(mcnt, at + 8);
            int beamArgb = Xxh64.le32(mcnt, at + 12);
            float speed = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 16));
            float stuckXz = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 20));
            float stuckY = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 24));
            int sOff = Xxh64.le32(mcnt, at + 28);
            int sLen = Xxh64.le32(mcnt, at + 32);
            int rawFriction = Xxh64.le32(mcnt, at + 36);
            boolean hasFriction = (flags & MBX2_HAS_FRICTION) != 0;
            float friction = hasFriction ? Float.intBitsToFloat(rawFriction) : 0.0f;
            boolean frictionOk = hasFriction
                ? (Float.isFinite(friction) && friction > 0.0f && friction <= 1.0f)
                : (rawFriction == 0);
            long grazeHash = le64(mcnt, at + 40);
            boolean floatsOk = Float.isFinite(speed) && speed >= 0.0f && speed <= 16.0f
                && Float.isFinite(stuckXz) && stuckXz >= 0.0f && stuckXz <= 1.0f
                && Float.isFinite(stuckY) && stuckY >= 0.0f && stuckY <= 1.0f
                && frictionOk;
            if (bh == 0L || (flags & ~MBX2_FLAGS_MASK) != 0 || !floatsOk) {
                throw new IllegalArgumentException("MBX2 invalid record at " + i);
            }
            if (i > 0 && Long.compareUnsigned(bh, prev) <= 0) {
                throw new IllegalArgumentException("MBX2 block_hash unsorted or duplicate at " + i);
            }
            String soundSet = sLen > 0 ? readUtf8(mcnt, poolOff, poolLen, sOff, sLen) : "";
            out[i] = new BlockExt2Def(bh, flags, beamArgb, speed, stuckXz, stuckY, soundSet, grazeHash, friction);
            prev = bh;
        }
        return out;
    }

    private static VillagerProfDef[] parseVillagerProfs(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        int ver = e.version();
        if (ver != MVPR_VERSION && ver != MVPR_VERSION_V2) {
            throw new IllegalArgumentException("unsupported MVPR version: " + ver);
        }
        boolean hasV2 = ver == MVPR_VERSION_V2;
        int stride = hasV2 ? STRIDE_VILLAGER_PROF_V2 : STRIDE_VILLAGER_PROF;
        int cnt = validateFixedHeader(mcnt, e, MVPR_MAGIC, stride, ver, VILLAGER_PROF_MAX_COUNT, "MVPR");
        VillagerProfDef[] out = new VillagerProfDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * stride;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prev) <= 0)) {
                throw new IllegalArgumentException("MVPR id_hash invalid or unsorted at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int pOff = Xxh64.le32(mcnt, at + 16);
            int pLen = Xxh64.le32(mcnt, at + 20);
            int sOff = Xxh64.le32(mcnt, at + 24);
            int sLen = Xxh64.le32(mcnt, at + 28);
            int kOff = Xxh64.le32(mcnt, at + 32);
            int kLen = Xxh64.le32(mcnt, at + 36);
            int tOff = Xxh64.le32(mcnt, at + 40);
            int tLen = Xxh64.le32(mcnt, at + 44);
            if (nLen <= 0 || pLen <= 0 || sLen < 0 || kLen < 0 || tLen < 0) {
                throw new IllegalArgumentException("MVPR invalid record at " + i);
            }
            String heroGift = "";
            if (hasV2) {
                int gOff = Xxh64.le32(mcnt, at + 48);
                int gLen = Xxh64.le32(mcnt, at + 52);
                if (gLen < 0 || (gLen == 0 && gOff != 0)) {
                    throw new IllegalArgumentException("MVPR invalid hero_gift span at " + i);
                }
                if (gLen > 0) {
                    heroGift = readUtf8(mcnt, poolOff, poolLen, gOff, gLen);
                    if (!ItemExtras.isValidNsId(heroGift)) {
                        throw new IllegalArgumentException("MVPR invalid hero_gift identifier at " + i);
                    }
                }
            }
            out[i] = new VillagerProfDef(
                h,
                readUtf8(mcnt, poolOff, poolLen, nOff, nLen),
                readUtf8(mcnt, poolOff, poolLen, pOff, pLen),
                sLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, sOff, sLen),
                kLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, kOff, kLen),
                tLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, tOff, tLen),
                heroGift);
            prev = h;
        }
        return out;
    }

    /**
     * Returns {@code true} when {@code key} is a valid canonical {@code MBAP} v2/v3 scoped config key
     * ({@code "<mod_id>.<subkey>"}), matching {@code content.is_valid_block_anim_particle_cfg_key}.
     */
    public static boolean isValidBlockAnimParticleCfgKey(String key) {
        if (key == null || key.length() < 3 || key.length() > BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES) {
            return false;
        }
        if (isDeniedBlockAnimParticleCfgKey(key)) {
            return false;
        }
        int utf8Len = 0;
        int len = key.length();
        for (int i = 0; i < len; i++) {
            char c = key.charAt(i);
            if (c < 0x80) {
                utf8Len += 1;
            } else if (c < 0x800) {
                utf8Len += 2;
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 >= len || !Character.isLowSurrogate(key.charAt(i + 1))) {
                    return false;
                }
                utf8Len += 4;
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return false;
            } else {
                utf8Len += 3;
            }
            if (utf8Len > BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES) {
                return false;
            }
        }
        int dot = key.indexOf('.');
        if (dot <= 0 || dot > BLOCK_ANIM_PARTICLE_MAX_MOD_ID_BYTES || dot + 1 >= len) {
            return false;
        }
        String modId = key.substring(0, dot);
        if ("marrow".equals(modId)
            || "marrow-server-sync".equals(modId)
            || "game_dir".equals(modId)
            || "world_dir".equals(modId)
            || modId.startsWith("clot_path")
            || isWindowsReservedModId(modId)) {
            return false;
        }
        for (int i = 0; i < dot; i++) {
            char c = key.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        int subStart = dot + 1;
        if (key.charAt(subStart) == '.' || key.charAt(len - 1) == '.') {
            return false;
        }
        if (len - subStart >= 2 && key.charAt(subStart) == '_' && key.charAt(subStart + 1) == '_') {
            return false;
        }
        boolean prevDot = false;
        int depth = 1;
        for (int i = subStart; i < len; i++) {
            char c = key.charAt(i);
            if (c <= 0x20 || (c >= 0x7F && c <= 0x9F) || c == 0xFEFF) {
                return false;
            }
            if (c == '=' || c == ':' || c == '"' || c == '[' || c == ']' || c == '\\' || c == '#' || c == ';') {
                return false;
            }
            if (c == '/' && i + 1 < len && key.charAt(i + 1) == '/') {
                return false;
            }
            if (c == '.') {
                if (prevDot) {
                    return false;
                }
                depth++;
                if (depth > BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_DEPTH) {
                    return false;
                }
                prevDot = true;
            } else {
                prevDot = false;
            }
        }
        return true;
    }

    private static boolean isDeniedBlockAnimParticleCfgKey(String key) {
        return key.startsWith("ui.vanilla_")
            || key.startsWith("clot_path")
            || "jei.open_category".equals(key)
            || "jei.show_recipes".equals(key)
            || "jei.show_uses".equals(key)
            || "jei.search".equals(key);
    }

    private static boolean isWindowsReservedModId(String id) {
        return switch (id) {
            case "con", "prn", "aux", "nul",
                "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
                "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9" -> true;
            default -> false;
        };
    }

    private static BlockAnimParticleDef[] parseBlockAnimParticles(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        int ver = e.version();
        int stride;
        if (ver == MBAP_VERSION) {
            stride = STRIDE_BLOCK_ANIM_PARTICLE;
        } else if (ver == MBAP_VERSION_V2) {
            stride = STRIDE_BLOCK_ANIM_PARTICLE_V2;
        } else if (ver == MBAP_VERSION_V3) {
            stride = STRIDE_BLOCK_ANIM_PARTICLE_V3;
        } else if (ver == MBAP_VERSION_V4) {
            stride = STRIDE_BLOCK_ANIM_PARTICLE_V4;
        } else if (ver == MBAP_VERSION_V5) {
            stride = STRIDE_BLOCK_ANIM_PARTICLE_V5;
        } else {
            throw new IllegalArgumentException("unsupported MBAP version: " + ver);
        }
        boolean hasV5 = ver == MBAP_VERSION_V5;
        boolean hasV4 = hasV5 || ver == MBAP_VERSION_V4;
        boolean hasV3 = hasV4 || ver == MBAP_VERSION_V3;
        boolean hasV2 = hasV3 || ver == MBAP_VERSION_V2;
        int cnt = validateFixedHeader(mcnt, e, MBAP_MAGIC, stride, ver, BLOCK_ANIM_PARTICLE_MAX_COUNT, "MBAP");
        BlockAnimParticleDef[] out = new BlockAnimParticleDef[cnt];
        long prevHash = 0L;
        int run = 0;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * stride;
            long bh = le64(mcnt, at);
            long ph = le64(mcnt, at + 8);
            float chance = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 16));
            int flags = Xxh64.le32(mcnt, at + 20);
            if (bh == 0L || ph == 0L || !Float.isFinite(chance) || chance <= 0.0f || chance > 1.0f
                || (flags & ~BLOCK_ANIM_PARTICLE_FLAGS_MASK) != 0
                || (!hasV5 && (flags & BLOCK_ANIM_PARTICLE_HAS_TINT) != 0)) {
                throw new IllegalArgumentException("MBAP invalid record at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(bh, prevHash);
                if (cmp < 0) {
                    throw new IllegalArgumentException("MBAP block_hash unsorted at " + i);
                }
                if (cmp == 0) {
                    if (!hasV3) {
                        throw new IllegalArgumentException("MBAP block_hash unsorted or duplicate at " + i);
                    }
                    run++;
                    if (run > BLOCK_ANIM_PARTICLE_MAX_PER_BLOCK) {
                        throw new IllegalArgumentException(
                            "MBAP exceeds max " + BLOCK_ANIM_PARTICLE_MAX_PER_BLOCK + " bindings per block at " + i);
                    }
                } else {
                    run = 1;
                }
            } else {
                run = 1;
            }
            String cfgKey = "";
            if (hasV2) {
                int kOff = Xxh64.le32(mcnt, at + 24);
                int kLen = Xxh64.le32(mcnt, at + 28);
                if (kLen < 0 || kLen > BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES || (kLen == 0 && kOff != 0)) {
                    throw new IllegalArgumentException("MBAP invalid cfg_key span at " + i);
                }
                if (kLen > 0) {
                    cfgKey = readUtf8(mcnt, poolOff, poolLen, kOff, kLen);
                    if (!isValidBlockAnimParticleCfgKey(cfgKey)) {
                        throw new IllegalArgumentException("MBAP invalid cfg_key at " + i);
                    }
                }
            }
            float minX = 0.0f;
            float minY = 0.0f;
            float minZ = 0.0f;
            float maxX = 16.0f;
            float maxY = 16.0f;
            float maxZ = 16.0f;
            if (hasV3) {
                minX = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 32));
                minY = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 36));
                minZ = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 40));
                maxX = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 44));
                maxY = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 48));
                maxZ = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 52));
                if (!isValidBlockAnimParticleBox(minX, minY, minZ, maxX, maxY, maxZ)) {
                    throw new IllegalArgumentException("MBAP invalid spawn box at " + i);
                }
            }
            String stateFilter = "";
            if (hasV4) {
                int fOff = Xxh64.le32(mcnt, at + 56);
                int fLen = Xxh64.le32(mcnt, at + 60);
                if (fLen < 0 || fLen > BLOCK_ANIM_PARTICLE_MAX_FILTER_BYTES || (fLen == 0 && fOff != 0)) {
                    throw new IllegalArgumentException("MBAP invalid state_filter span at " + i);
                }
                if (fLen > 0) {
                    stateFilter = readUtf8(mcnt, poolOff, poolLen, fOff, fLen);
                    if (!isValidVanillaBlockLightFilter(stateFilter)) {
                        throw new IllegalArgumentException("MBAP invalid state_filter at " + i);
                    }
                }
            }
            int colorRgba = BLOCK_ANIM_PARTICLE_DEFAULT_COLOR_RGBA;
            float scale = BLOCK_ANIM_PARTICLE_DEFAULT_SCALE;
            if (hasV5) {
                colorRgba = Xxh64.le32(mcnt, at + 64);
                scale = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 68));
                if (!isValidBlockAnimParticleScale(scale)) {
                    throw new IllegalArgumentException("MBAP invalid scale at " + i);
                }
            }
            out[i] = new BlockAnimParticleDef(bh, ph, chance, flags, cfgKey, minX, minY, minZ, maxX, maxY, maxZ,
                stateFilter, colorRgba, scale);
            prevHash = bh;
        }
        return out;
    }

    private static PotionDef[] parsePotions(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MPOT_VERSION) {
            throw new IllegalArgumentException("unsupported MPOT version: " + e.version());
        }
        int off = e.offset();
        int len = e.length();
        if (len < 16 || off < 0 || len > mcnt.length - off) {
            throw new IllegalArgumentException("MPOT header out of bounds");
        }
        if (Xxh64.le32(mcnt, off) != MPOT_MAGIC) {
            throw new IllegalArgumentException("bad MPOT magic");
        }
        long cntL = Integer.toUnsignedLong(Xxh64.le32(mcnt, off + 4));
        int stride = Xxh64.le32(mcnt, off + 8);
        int ver = Xxh64.le32(mcnt, off + 12);
        if (ver != MPOT_VERSION || stride != STRIDE_POTION_DEF) {
            throw new IllegalArgumentException("bad MPOT version/stride");
        }
        int rem = len - 16;
        if (cntL > POTION_DEF_MAX_COUNT || cntL > rem / STRIDE_POTION_DEF) {
            throw new IllegalArgumentException("MPOT count out of bounds: " + cntL);
        }
        int cnt = (int) cntL;
        int hdrBytes = cnt * STRIDE_POTION_DEF;
        int effBytes = rem - hdrBytes;
        if ((effBytes % STRIDE_POTION_EFF) != 0) {
            throw new IllegalArgumentException("MPOT trailing effect bytes unaligned");
        }
        int effTotal = effBytes / STRIDE_POTION_EFF;
        if (effTotal > cnt * POTION_MAX_EFFECTS) {
            throw new IllegalArgumentException("MPOT effect count exceeds cap");
        }
        int hdrBase = off + 16;
        int effBase = hdrBase + hdrBytes;
        PotionDef[] out = new PotionDef[cnt];
        long prevHash = 0L;
        int expectedStart = 0;
        for (int i = 0; i < cnt; i++) {
            int at = hdrBase + i * STRIDE_POTION_DEF;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prevHash) <= 0)) {
                throw new IllegalArgumentException("MPOT id_hash unsorted or duplicate at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int bOff = Xxh64.le32(mcnt, at + 16);
            int bLen = Xxh64.le32(mcnt, at + 20);
            int eStart = Xxh64.le32(mcnt, at + 24);
            int eCount = le16u(mcnt, at + 28);
            int flags = le16u(mcnt, at + 30);
            if (nLen <= 0 || flags != 0 || eCount > POTION_MAX_EFFECTS
                || eStart != expectedStart || eCount > effTotal - eStart) {
                throw new IllegalArgumentException("MPOT invalid record at " + i);
            }
            String id = readUtf8(mcnt, poolOff, poolLen, nOff, nLen);
            String baseName = bLen > 0 ? readUtf8(mcnt, poolOff, poolLen, bOff, bLen) : "";
            PotionEffectDef[] effs = new PotionEffectDef[eCount];
            for (int k = 0; k < eCount; k++) {
                int ea = effBase + (eStart + k) * STRIDE_POTION_EFF;
                int efOff = Xxh64.le32(mcnt, ea);
                int efLen = Xxh64.le32(mcnt, ea + 4);
                int dur = Xxh64.le32(mcnt, ea + 8);
                int amp = mcnt[ea + 12] & 0xFF;
                int efl = mcnt[ea + 13] & 0xFF;
                int rsv = le16u(mcnt, ea + 14);
                if (efLen <= 0 || dur < -1 || (efl & ~POTION_EFF_FLAGS_MASK) != 0 || rsv != 0) {
                    throw new IllegalArgumentException("MPOT invalid effect at " + i + ":" + k);
                }
                effs[k] = new PotionEffectDef(readUtf8(mcnt, poolOff, poolLen, efOff, efLen), dur, amp, efl);
            }
            out[i] = new PotionDef(id, h, baseName, effs);
            expectedStart = eStart + eCount;
            prevHash = h;
        }
        if (expectedStart != effTotal) {
            throw new IllegalArgumentException("MPOT trailing orphan effects");
        }
        return out;
    }

    private static EntityExtDef[] parseEntityExts(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MENX_VERSION) {
            throw new IllegalArgumentException("unsupported MENX version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MENX_MAGIC, STRIDE_ENTITY_EXT, MENX_VERSION, ENTITY_EXT_MAX_COUNT, "MENX");
        EntityExtDef[] out = new EntityExtDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ENTITY_EXT;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prevHash) <= 0)) {
                throw new IllegalArgumentException("MENX entity_hash unsorted or duplicate at " + i);
            }
            int tOff = Xxh64.le32(mcnt, at + 8);
            int tLen = Xxh64.le32(mcnt, at + 12);
            int aOff = Xxh64.le32(mcnt, at + 16);
            int aLen = Xxh64.le32(mcnt, at + 20);
            int fl = Xxh64.le32(mcnt, at + 24);
            int tint = Xxh64.le32(mcnt, at + 28);
            int ds = mcnt[at + 32] & 0xFF;
            int mn = mcnt[at + 33] & 0xFF;
            int mx = mcnt[at + 34] & 0xFF;
            int rsv = mcnt[at + 35] & 0xFF;
            float sc = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 36));
            if (rsv != 0 || (fl & ~MENX_FLAGS_MASK) != 0
                || ds > MENX_MAX_CUBE_SIZE || mn > MENX_MAX_CUBE_SIZE || mx > MENX_MAX_CUBE_SIZE
                || (mn > 0 && mx > 0 && mn > mx)
                || !Float.isFinite(sc) || sc < 0.0f || sc > 16.0f) {
                throw new IllegalArgumentException("MENX invalid record at " + i);
            }
            String tex = tLen > 0 ? readUtf8(mcnt, poolOff, poolLen, tOff, tLen) : "";
            String aux = aLen > 0 ? readUtf8(mcnt, poolOff, poolLen, aOff, aLen) : "";
            out[i] = new EntityExtDef(h, tex, aux, fl, tint, ds, mn, mx, sc);
            prevHash = h;
        }
        return out;
    }

    /** Returns {@code true} when {@code s} is a valid lowercase {@code minecraft:<path>} block ID (11..=256 bytes). */
    public static boolean isValidVanillaBlockId(String s) {
        return s != null
            && s.length() >= VANILLA_BLOCK_LIGHT_MIN_ID_BYTES
            && s.length() <= VANILLA_BLOCK_LIGHT_MAX_ID_BYTES
            && s.startsWith("minecraft:")
            && ItemExtras.isValidNsId(s);
    }

    private static boolean isVanillaBlockLightPropChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
    }

    /**
     * Returns {@code true} when {@code s} is a valid non-empty {@code MVBL} v2 state filter:
     * {@code 1..=32} comma-separated lowercase ASCII {@code key=value} pairs ({@code [a-z0-9_]+},
     * no brackets, whitespace, trailing/double commas, or duplicate keys, {@code 3..=256} bytes).
     */
    public static boolean isValidVanillaBlockLightFilter(String s) {
        if (s == null) {
            return false;
        }
        int n = s.length();
        if (n < 3 || n > VANILLA_BLOCK_LIGHT_MAX_FILTER_BYTES) {
            return false;
        }
        int[] keyStarts = new int[VANILLA_BLOCK_LIGHT_MAX_FILTER_PROPS];
        int[] keyLens = new int[VANILLA_BLOCK_LIGHT_MAX_FILTER_PROPS];
        int count = 0;
        int cur = 0;
        while (cur < n) {
            if (count >= VANILLA_BLOCK_LIGHT_MAX_FILTER_PROPS) {
                return false;
            }
            int kStart = cur;
            while (cur < n && s.charAt(cur) != '=' && s.charAt(cur) != ',') {
                if (!isVanillaBlockLightPropChar(s.charAt(cur))) {
                    return false;
                }
                cur++;
            }
            int kLen = cur - kStart;
            if (kLen == 0 || cur >= n || s.charAt(cur) != '=') {
                return false;
            }
            cur++;
            int vStart = cur;
            while (cur < n && s.charAt(cur) != ',') {
                if (!isVanillaBlockLightPropChar(s.charAt(cur))) {
                    return false;
                }
                cur++;
            }
            if (cur == vStart) {
                return false;
            }
            for (int p = 0; p < count; p++) {
                if (keyLens[p] == kLen && s.regionMatches(keyStarts[p], s, kStart, kLen)) {
                    return false;
                }
            }
            keyStarts[count] = kStart;
            keyLens[count] = kLen;
            count++;
            if (cur < n) {
                if (cur + 1 >= n) {
                    return false;
                }
                cur++;
            }
        }
        return count > 0;
    }

    /**
     * Returns {@code true} when {@code key} is a valid scoped {@code MVBL} v2 config key
     * ({@code "<mod_id>.<subkey>"}), matching {@code content.is_valid_vanilla_block_light_scoped_cfg_key}.
     * Rejects bare unscoped keys, reserved/host-only/denied {@code mod_id} prefixes,
     * {@code ui.vanilla_*}, {@code clot_path*}, shared ephemeral {@code jei.*} keys, {@code __*}
     * subkeys, and secret-like subkeys.
     */
    public static boolean isValidVanillaBlockLightCfgKey(String key) {
        if (!isValidBlockAnimParticleCfgKey(key)) {
            return false;
        }
        int dot = key.indexOf('.');
        if (dot <= 0 || dot + 1 >= key.length()) {
            return false;
        }
        String modId = key.substring(0, dot);
        String subkey = key.substring(dot + 1);
        return VirtualPackV2.isValidConditionModId(modId)
            && !VirtualPackV2.isSecretConfigSubkey(subkey);
    }

    private static VanillaBlockLightDef[] parseVanillaBlockLights(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        int ver = e.version();
        int stride;
        int maxCount;
        if (ver == MVBL_VERSION) {
            stride = STRIDE_VANILLA_BLOCK_LIGHT;
            maxCount = VANILLA_BLOCK_LIGHT_MAX_COUNT;
        } else if (ver == MVBL_VERSION_V2) {
            stride = STRIDE_VANILLA_BLOCK_LIGHT_V2;
            maxCount = VANILLA_BLOCK_LIGHT_MAX_COUNT_V2;
        } else {
            throw new IllegalArgumentException("unsupported MVBL version: " + ver);
        }
        boolean isV2 = ver == MVBL_VERSION_V2;
        int cnt = validateFixedHeader(mcnt, e, MVBL_MAGIC, stride, ver, maxCount, "MVBL");
        VanillaBlockLightDef[] out = new VanillaBlockLightDef[cnt];
        long prevHash = 0L;
        int run = 0;
        int distinct = 0;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * stride;
            long h = le64(mcnt, at);
            if (h == 0L) {
                throw new IllegalArgumentException("MVBL block_hash unsorted or duplicate at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(h, prevHash);
                if (cmp < 0) {
                    throw new IllegalArgumentException("MVBL block_hash unsorted or duplicate at " + i);
                }
                if (cmp == 0) {
                    if (!isV2) {
                        throw new IllegalArgumentException("MVBL block_hash unsorted or duplicate at " + i);
                    }
                    run++;
                    if (run > VANILLA_BLOCK_LIGHT_MAX_PER_BLOCK) {
                        throw new IllegalArgumentException(
                            "MVBL exceeds max " + VANILLA_BLOCK_LIGHT_MAX_PER_BLOCK + " entries per block at " + i);
                    }
                } else {
                    run = 1;
                    distinct++;
                    if (distinct > VANILLA_BLOCK_LIGHT_MAX_COUNT) {
                        throw new IllegalArgumentException(
                            "MVBL exceeds max " + VANILLA_BLOCK_LIGHT_MAX_COUNT + " distinct blocks at " + i);
                    }
                }
            } else {
                run = 1;
                distinct = 1;
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int light = mcnt[at + 16] & 0xFF;
            int flags = mcnt[at + 17] & 0xFF;
            int rsv0 = le16u(mcnt, at + 18);
            int rsv1 = Xxh64.le32(mcnt, at + 20);
            if (nLen < VANILLA_BLOCK_LIGHT_MIN_ID_BYTES || nLen > VANILLA_BLOCK_LIGHT_MAX_ID_BYTES
                || light > VANILLA_BLOCK_LIGHT_MAX || flags != 0 || rsv0 != 0 || rsv1 != 0) {
                throw new IllegalArgumentException("MVBL invalid record at " + i);
            }
            String id = readUtf8(mcnt, poolOff, poolLen, nOff, nLen);
            if (!isValidVanillaBlockId(id)) {
                throw new IllegalArgumentException("MVBL invalid vanilla block identifier at " + i);
            }
            if (Xxh64.hash(id) != h) {
                throw new IllegalArgumentException("MVBL block_hash mismatch at " + i);
            }
            String filter = "";
            String cfgKey = "";
            if (isV2) {
                int fOff = Xxh64.le32(mcnt, at + 24);
                int fLen = Xxh64.le32(mcnt, at + 28);
                if (fLen < 0 || fLen > VANILLA_BLOCK_LIGHT_MAX_FILTER_BYTES || (fLen == 0 && fOff != 0)) {
                    throw new IllegalArgumentException("MVBL invalid state_filter span at " + i);
                }
                if (fLen > 0) {
                    filter = readUtf8(mcnt, poolOff, poolLen, fOff, fLen);
                    if (!isValidVanillaBlockLightFilter(filter)) {
                        throw new IllegalArgumentException("MVBL invalid state_filter at " + i);
                    }
                }
                int kOff = Xxh64.le32(mcnt, at + 32);
                int kLen = Xxh64.le32(mcnt, at + 36);
                if (kLen < 0 || kLen > VANILLA_BLOCK_LIGHT_MAX_CFG_KEY_BYTES || (kLen == 0 && kOff != 0)) {
                    throw new IllegalArgumentException("MVBL invalid cfg_key span at " + i);
                }
                if (kLen > 0) {
                    cfgKey = readUtf8(mcnt, poolOff, poolLen, kOff, kLen);
                    if (!isValidVanillaBlockLightCfgKey(cfgKey)) {
                        throw new IllegalArgumentException("MVBL invalid cfg_key at " + i);
                    }
                }
            }
            out[i] = new VanillaBlockLightDef(h, id, light, filter, cfgKey);
            prevHash = h;
        }
        return out;
    }

    /**
     * Returns {@code true} when {@code s} is a strict lowercase {@code ns:path} sound event ID
     * matching Blood's {@code content.is_strict_resource_id} ({@code 3..=256} ASCII bytes,
     * namespace {@code 1..=64} {@code [a-z0-9_.-]} without leading/trailing {@code .} or {@code ..},
     * path {@code 1..=191} {@code [a-z0-9_./-]} without leading/trailing {@code /}, empty or
     * {@code .} segments, or {@code ..}).
     */
    public static boolean isValidBlockOpenSoundId(String s) {
        if (s == null) {
            return false;
        }
        int n = s.length();
        if (n < 3 || n > BLOCK_OPEN_SOUNDS_MAX_ID_BYTES) {
            return false;
        }
        int colon = s.indexOf(':');
        if (colon < 1 || colon > BLOCK_OPEN_SOUNDS_MAX_NS_BYTES) {
            return false;
        }
        int pathStart = colon + 1;
        int pathLen = n - pathStart;
        if (pathLen < 1 || pathLen > BLOCK_OPEN_SOUNDS_MAX_PATH_BYTES) {
            return false;
        }
        if (s.charAt(0) == '.' || s.charAt(colon - 1) == '.') {
            return false;
        }
        for (int i = 0; i < colon; i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!ok || (c == '.' && i > 0 && s.charAt(i - 1) == '.')) {
                return false;
            }
        }
        if (s.charAt(pathStart) == '/' || s.charAt(n - 1) == '/') {
            return false;
        }
        int segStart = pathStart;
        for (int i = pathStart; i < n; i++) {
            char c = s.charAt(i);
            if (c == '/') {
                int segLen = i - segStart;
                if (segLen == 0 || (segLen == 1 && s.charAt(segStart) == '.')) {
                    return false;
                }
                segStart = i + 1;
            } else {
                boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
                if (!ok || (c == '.' && i > pathStart && s.charAt(i - 1) == '.')) {
                    return false;
                }
            }
        }
        int tailLen = n - segStart;
        return !(tailLen == 0 || (tailLen == 1 && s.charAt(segStart) == '.'));
    }

    private static BlockOpenSoundsDef[] parseBlockOpenSounds(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBSO_VERSION) {
            throw new IllegalArgumentException("unsupported MBSO version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MBSO_MAGIC, STRIDE_BLOCK_OPEN_SOUNDS, MBSO_VERSION, BLOCK_OPEN_SOUNDS_MAX_COUNT, "MBSO");
        BlockOpenSoundsDef[] out = new BlockOpenSoundsDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_OPEN_SOUNDS;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prevHash) <= 0)) {
                throw new IllegalArgumentException("MBSO block_hash unsorted or duplicate at " + i);
            }
            int oOff = Xxh64.le32(mcnt, at + 8);
            int oLen = Xxh64.le32(mcnt, at + 12);
            int cOff = Xxh64.le32(mcnt, at + 16);
            int cLen = Xxh64.le32(mcnt, at + 20);
            if (oLen < 0 || oLen > BLOCK_OPEN_SOUNDS_MAX_ID_BYTES
                || cLen < 0 || cLen > BLOCK_OPEN_SOUNDS_MAX_ID_BYTES
                || (oLen == 0 && cLen == 0)
                || (oLen == 0 && oOff != 0)
                || (cLen == 0 && cOff != 0)) {
                throw new IllegalArgumentException("MBSO invalid record at " + i);
            }
            String open = "";
            if (oLen > 0) {
                open = readUtf8(mcnt, poolOff, poolLen, oOff, oLen);
                if (!isValidBlockOpenSoundId(open)) {
                    throw new IllegalArgumentException("MBSO invalid open sound identifier at " + i);
                }
            }
            String close = "";
            if (cLen > 0) {
                close = readUtf8(mcnt, poolOff, poolLen, cOff, cLen);
                if (!isValidBlockOpenSoundId(close)) {
                    throw new IllegalArgumentException("MBSO invalid close sound identifier at " + i);
                }
            }
            out[i] = new BlockOpenSoundsDef(h, open, close);
            prevHash = h;
        }
        return out;
    }

    /** Returns {@code true} when {@code s} is a valid {@code MBMD} texture-slot key ({@code [a-z0-9_.-]{1,64}}). */
    public static boolean isValidBlockModelTextureKey(String s) {
        if (s == null || s.isEmpty() || s.length() > BLOCK_MODELS_MAX_KEY_BYTES) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                || c == '_' || c == '.' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns {@code true} when {@code s} is a valid {@code MBMD} texture value: a strict lowercase
     * {@code ns:path} identifier ({@code 3..=256} bytes) or a {@code #ref} variable reference
     * ({@code #} followed by {@code [a-z0-9_.-]{1,64}}).
     */
    public static boolean isValidBlockModelTextureValue(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        if (s.charAt(0) == '#') {
            return isValidBlockModelTextureKey(s.substring(1));
        }
        return isValidBlockOpenSoundId(s);
    }

    /** Parses and validates a comma-separated {@code key=value} {@code MBMD} texture spec. */
    public static java.util.List<BlockModelTexture> parseBlockModelTextures(String spec) {
        if (spec == null || spec.isEmpty()) {
            return java.util.List.of();
        }
        if (spec.length() > BLOCK_MODELS_MAX_TEXTURES_BYTES) {
            throw new IllegalArgumentException("MBMD textures spec exceeds " + BLOCK_MODELS_MAX_TEXTURES_BYTES + " bytes");
        }
        java.util.ArrayList<BlockModelTexture> out = new java.util.ArrayList<>();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        int n = spec.length();
        int pos = 0;
        while (pos <= n) {
            if (out.size() >= BLOCK_MODELS_MAX_TEXTURES) {
                throw new IllegalArgumentException("MBMD textures exceeds " + BLOCK_MODELS_MAX_TEXTURES + " pairs");
            }
            int comma = spec.indexOf(',', pos);
            int end = comma < 0 ? n : comma;
            if (end == pos) {
                throw new IllegalArgumentException("MBMD empty texture entry");
            }
            int eq = spec.indexOf('=', pos);
            if (eq <= pos || eq + 1 >= end) {
                throw new IllegalArgumentException("MBMD malformed texture key=value entry");
            }
            String k = spec.substring(pos, eq);
            String v = spec.substring(eq + 1, end);
            if (!isValidBlockModelTextureKey(k)) {
                throw new IllegalArgumentException("MBMD invalid texture key: " + k);
            }
            if (!isValidBlockModelTextureValue(v)) {
                throw new IllegalArgumentException("MBMD invalid texture value for '" + k + "': " + v);
            }
            if (!seen.add(k)) {
                throw new IllegalArgumentException("MBMD duplicate texture key: " + k);
            }
            out.add(new BlockModelTexture(k, v));
            if (comma < 0) {
                break;
            }
            pos = end + 1;
        }
        return java.util.List.copyOf(out);
    }

    private static ItemModelDef[] parseItemModels(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MIMD_VERSION) {
            throw new IllegalArgumentException("unsupported MIMD version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MIMD_MAGIC, STRIDE_ITEM_MODEL, MIMD_VERSION, ITEM_MODELS_MAX_COUNT, "MIMD");
        ItemModelDef[] out = new ItemModelDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        java.util.HashMap<Long, java.util.List<BlockModelTexture>> texCache =
            cnt >= 64 ? new java.util.HashMap<>() : null;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ITEM_MODEL;
            long h = le64(mcnt, at);
            if (h == 0L) throw new IllegalArgumentException("MIMD zero item_hash at " + i);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MIMD item_hash unsorted or duplicate at " + i);
            }
            int pOff = Xxh64.le32(mcnt, at + 8);
            int pLen = Xxh64.le32(mcnt, at + 12);
            int tOff = Xxh64.le32(mcnt, at + 16);
            int tLen = Xxh64.le32(mcnt, at + 20);
            int tintCount = mcnt[at + 24] & 0xFF;
            int rsv0 = mcnt[at + 25] & 0xFF;
            int rsv1 = le16u(mcnt, at + 26);
            int rsv2 = Xxh64.le32(mcnt, at + 28);
            if (tintCount > ITEM_MODELS_MAX_TINTS || rsv0 != 0 || rsv1 != 0 || rsv2 != 0) {
                throw new IllegalArgumentException("MIMD invalid tint_count/reserved at " + i);
            }
            int[] tints = tintCount == 0 ? new int[0] : new int[tintCount];
            for (int ti = 0; ti < ITEM_MODELS_MAX_TINTS; ti++) {
                int v = Xxh64.le32(mcnt, at + 32 + ti * 4);
                if (ti < tintCount) {
                    tints[ti] = v;
                } else if (v != 0) {
                    throw new IllegalArgumentException("MIMD non-zero trailing tint at " + i + "[" + ti + "]");
                }
            }
            if (pLen < 3 || pLen > BLOCK_MODELS_MAX_ID_BYTES) {
                throw new IllegalArgumentException("MIMD invalid parent length at " + i + ": " + pLen);
            }
            String parent = readUtf8(mcnt, poolOff, poolLen, pOff, pLen);
            if (!isValidBlockOpenSoundId(parent)) {
                throw new IllegalArgumentException("MIMD invalid parent identifier at " + i + ": " + parent);
            }
            java.util.List<BlockModelTexture> textures;
            if (tLen == 0) {
                if (tOff != 0) throw new IllegalArgumentException("MIMD non-zero offset for empty textures at " + i);
                textures = java.util.List.of();
            } else {
                if (tLen < 0 || tLen > BLOCK_MODELS_MAX_TEXTURES_BYTES) {
                    throw new IllegalArgumentException("MIMD invalid textures length at " + i + ": " + tLen);
                }
                Long spanKey = texCache != null ? Long.valueOf((((long) tOff) << 32) | (tLen & 0xFFFF_FFFFL)) : null;
                textures = spanKey != null ? texCache.get(spanKey) : null;
                if (textures == null) {
                    textures = parseBlockModelTextures(readUtf8(mcnt, poolOff, poolLen, tOff, tLen));
                    if (texCache != null) texCache.put(spanKey, textures);
                }
            }
            out[i] = new ItemModelDef(h, parent, textures, tints);
            prevHash = h;
        }
        return out;
    }

    private static BlockComparatorPropDef[] parseBlockComparatorProps(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBCP_VERSION) {
            throw new IllegalArgumentException("unsupported MBCP version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MBCP_MAGIC, STRIDE_BLOCK_COMPARATOR_PROP, MBCP_VERSION, BLOCK_COMPARATOR_PROPS_MAX_COUNT, "MBCP");
        BlockComparatorPropDef[] out = new BlockComparatorPropDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_COMPARATOR_PROP;
            long h = le64(mcnt, at);
            if (h == 0L) throw new IllegalArgumentException("MBCP zero block_hash at " + i);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MBCP block_hash unsorted or duplicate at " + i);
            }
            int pOff = Xxh64.le32(mcnt, at + 8);
            int pLen = Xxh64.le32(mcnt, at + 12);
            int lOff = Xxh64.le32(mcnt, at + 16);
            int lLen = le16u(mcnt, at + 20);
            int flags = le16u(mcnt, at + 22);
            if (pLen < 1 || pLen > BLOCK_COMPARATOR_PROPS_MAX_PROP_BYTES
                || lLen < 1 || lLen > BLOCK_COMPARATOR_PROPS_MAX_LEVELS
                || flags != 0) {
                throw new IllegalArgumentException("MBCP invalid record at " + i);
            }
            String prop = readUtf8(mcnt, poolOff, poolLen, pOff, pLen);
            if (!isValidBlockClonePropName(prop)) {
                throw new IllegalArgumentException("MBCP invalid property name at " + i);
            }
            String hex = readUtf8(mcnt, poolOff, poolLen, lOff, lLen);
            if (hex.length() != lLen) {
                throw new IllegalArgumentException("MBCP non-ASCII levels at " + i);
            }
            byte[] levels = new byte[lLen];
            for (int li = 0; li < lLen; li++) {
                char c = hex.charAt(li);
                int lv;
                if (c >= '0' && c <= '9') {
                    lv = c - '0';
                } else if (c >= 'a' && c <= 'f') {
                    lv = 10 + (c - 'a');
                } else {
                    throw new IllegalArgumentException("MBCP invalid level hex digit at " + i + "[" + li + "]");
                }
                levels[li] = (byte) lv;
            }
            out[i] = new BlockComparatorPropDef(h, prop, levels);
            prevHash = h;
        }
        return out;
    }

    private static byte[] decodeMbspHex(String hex, int expectedLen, int recIdx, String field) {
        if (hex.length() != expectedLen) {
            throw new IllegalArgumentException("MBSP non-ASCII " + field + " at " + recIdx);
        }
        byte[] out = new byte[expectedLen];
        for (int li = 0; li < expectedLen; li++) {
            char c = hex.charAt(li);
            int lv;
            if (c >= '0' && c <= '9') {
                lv = c - '0';
            } else if (c >= 'a' && c <= 'f') {
                lv = 10 + (c - 'a');
            } else {
                throw new IllegalArgumentException("MBSP invalid " + field + " hex digit at " + recIdx + "[" + li + "]");
            }
            out[li] = (byte) lv;
        }
        return out;
    }

    private static BlockSignalPropDef[] parseBlockSignalProps(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBSP_VERSION) {
            throw new IllegalArgumentException("unsupported MBSP version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MBSP_MAGIC, STRIDE_BLOCK_SIGNAL_PROP, MBSP_VERSION, BLOCK_SIGNAL_PROPS_MAX_COUNT, "MBSP");
        BlockSignalPropDef[] out = new BlockSignalPropDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_SIGNAL_PROP;
            long h = le64(mcnt, at);
            if (h == 0L) throw new IllegalArgumentException("MBSP zero block_hash at " + i);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MBSP block_hash unsorted or duplicate at " + i);
            }
            int pOff = Xxh64.le32(mcnt, at + 8);
            int pLen = Xxh64.le32(mcnt, at + 12);
            int wOff = Xxh64.le32(mcnt, at + 16);
            int wLen = le16u(mcnt, at + 20);
            int sLen = le16u(mcnt, at + 22);
            int sOff = Xxh64.le32(mcnt, at + 24);
            int flags = Xxh64.le32(mcnt, at + 28);
            if (pLen < 1 || pLen > BLOCK_SIGNAL_PROPS_MAX_PROP_BYTES
                || wLen < 6 || (wLen % 6) != 0 || wLen > BLOCK_SIGNAL_PROPS_MAX_HEX_BYTES
                || (sLen != 0 && sLen != wLen)
                || (sLen == 0 && sOff != 0)
                || flags != 0) {
                throw new IllegalArgumentException("MBSP invalid record at " + i);
            }
            String prop = readUtf8(mcnt, poolOff, poolLen, pOff, pLen);
            if (!isValidBlockClonePropName(prop)) {
                throw new IllegalArgumentException("MBSP invalid property name at " + i);
            }
            byte[] weak = decodeMbspHex(readUtf8(mcnt, poolOff, poolLen, wOff, wLen), wLen, i, "weak");
            byte[] strong = sLen == 0
                ? new byte[0]
                : decodeMbspHex(readUtf8(mcnt, poolOff, poolLen, sOff, sLen), sLen, i, "strong");
            out[i] = new BlockSignalPropDef(h, prop, weak, strong);
            prevHash = h;
        }
        return out;
    }

    private static EntitySoundDef[] parseEntitySounds(byte[] mcnt, DirEntry e) {
        if (e.version() != MESD_VERSION) {
            throw new IllegalArgumentException("unsupported MESD version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MESD_MAGIC, STRIDE_ENTITY_SOUND, MESD_VERSION, ENTITY_SOUNDS_MAX_COUNT, "MESD");
        EntitySoundDef[] out = new EntitySoundDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ENTITY_SOUND;
            long h = le64(mcnt, at);
            if (h == 0L) throw new IllegalArgumentException("MESD zero entity_hash at " + i);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MESD entity_hash unsorted or duplicate at " + i);
            }
            long hurt = le64(mcnt, at + 8);
            long death = le64(mcnt, at + 16);
            long rsv = le64(mcnt, at + 24);
            if (rsv != 0L || (hurt == 0L && death == 0L)) {
                throw new IllegalArgumentException("MESD invalid record at " + i);
            }
            out[i] = new EntitySoundDef(h, hurt, death);
            prevHash = h;
        }
        return out;
    }

    private static BlockModelDef[] parseBlockModels(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBMD_VERSION) {
            throw new IllegalArgumentException("unsupported MBMD version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MBMD_MAGIC, STRIDE_BLOCK_MODEL, MBMD_VERSION, BLOCK_MODELS_MAX_COUNT, "MBMD");
        BlockModelDef[] out = new BlockModelDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        // Cache decoded texture lists keyed by (off, len) so shared specs (e.g. tiered blocks) are parsed once.
        java.util.HashMap<Long, java.util.List<BlockModelTexture>> texCache =
            cnt >= 64 ? new java.util.HashMap<>() : null;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_MODEL;
            long h = le64(mcnt, at);
            if (h == 0L) {
                throw new IllegalArgumentException("MBMD zero block_hash at " + i);
            }
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MBMD block_hash unsorted or duplicate at " + i);
            }
            int pOff = Xxh64.le32(mcnt, at + 8);
            int pLen = Xxh64.le32(mcnt, at + 12);
            int tOff = Xxh64.le32(mcnt, at + 16);
            int tLen = Xxh64.le32(mcnt, at + 20);
            if (pLen < 3 || pLen > BLOCK_MODELS_MAX_ID_BYTES) {
                throw new IllegalArgumentException("MBMD invalid parent length at " + i + ": " + pLen);
            }
            String parent = readUtf8(mcnt, poolOff, poolLen, pOff, pLen);
            if (!isValidBlockOpenSoundId(parent)) {
                throw new IllegalArgumentException("MBMD invalid parent identifier at " + i + ": " + parent);
            }
            java.util.List<BlockModelTexture> textures;
            if (tLen == 0) {
                if (tOff != 0) {
                    throw new IllegalArgumentException("MBMD non-zero offset for empty textures at " + i);
                }
                textures = java.util.List.of();
            } else {
                if (tLen < 0 || tLen > BLOCK_MODELS_MAX_TEXTURES_BYTES) {
                    throw new IllegalArgumentException("MBMD invalid textures length at " + i + ": " + tLen);
                }
                Long spanKey = texCache != null ? Long.valueOf((((long) tOff) << 32) | (tLen & 0xFFFF_FFFFL)) : null;
                textures = spanKey != null ? texCache.get(spanKey) : null;
                if (textures == null) {
                    String spec = readUtf8(mcnt, poolOff, poolLen, tOff, tLen);
                    textures = parseBlockModelTextures(spec);
                    if (texCache != null) {
                        texCache.put(spanKey, textures);
                    }
                }
            }
            out[i] = new BlockModelDef(h, parent, textures);
            prevHash = h;
        }
        return out;
    }

    private static ToolChangeDef[] parseToolChanges(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBTC_VERSION) {
            throw new IllegalArgumentException("unsupported MBTC version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MBTC_MAGIC, STRIDE_TOOL_CHANGE, MBTC_VERSION, TOOL_CHANGES_MAX_COUNT, "MBTC");
        ToolChangeDef[] out = new ToolChangeDef[cnt];
        long prevHash = 0L;
        int prevTool = -1;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_TOOL_CHANGE;
            long fh = le64(mcnt, at);
            int fOff = Xxh64.le32(mcnt, at + 8);
            int fLen = Xxh64.le32(mcnt, at + 12);
            int tOff = Xxh64.le32(mcnt, at + 16);
            int tLen = Xxh64.le32(mcnt, at + 20);
            int tool = mcnt[at + 24] & 0xFF;
            int flags = mcnt[at + 25] & 0xFF;
            int rsv0 = (mcnt[at + 26] & 0xFF) | ((mcnt[at + 27] & 0xFF) << 8);
            int rsv1 = Xxh64.le32(mcnt, at + 28);
            if (fh == 0L) {
                throw new IllegalArgumentException("MBTC zero from_hash at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(fh, prevHash);
                if (cmp < 0 || (cmp == 0 && tool <= prevTool)) {
                    throw new IllegalArgumentException("MBTC (from_hash, tool) unsorted or duplicate at " + i);
                }
            }
            if (fLen < 3 || fLen > TOOL_CHANGES_MAX_ID_BYTES
                || tLen < 3 || tLen > TOOL_CHANGES_MAX_ID_BYTES
                || tool > TOOL_CHANGE_MAX || flags != 0 || rsv0 != 0 || rsv1 != 0) {
                throw new IllegalArgumentException("MBTC invalid record at " + i);
            }
            String fromId = readUtf8(mcnt, poolOff, poolLen, fOff, fLen);
            String targetId = readUtf8(mcnt, poolOff, poolLen, tOff, tLen);
            if (!isValidBlockOpenSoundId(fromId) || !isValidBlockOpenSoundId(targetId)) {
                throw new IllegalArgumentException("MBTC invalid block identifier at " + i);
            }
            if (fromId.equals(targetId)) {
                throw new IllegalArgumentException("MBTC self-loop rejected at " + i + ": " + fromId);
            }
            if (Xxh64.hash(fromId) != fh) {
                throw new IllegalArgumentException("MBTC from_hash mismatch at " + i + " for " + fromId);
            }
            out[i] = new ToolChangeDef(fh, fromId, tool, targetId);
            prevHash = fh;
            prevTool = tool;
        }
        return out;
    }

    /** Returns {@code true} when {@code s} is one of vanilla Minecraft {@code 26.4.1}'s 6 built-in beacon effects. */
    public static boolean isVanillaBeaconEffectId(String s) {
        if (s == null) {
            return false;
        }
        return switch (s) {
            case "minecraft:speed",
                 "minecraft:haste",
                 "minecraft:resistance",
                 "minecraft:jump_boost",
                 "minecraft:strength",
                 "minecraft:regeneration" -> true;
            default -> false;
        };
    }

    /** Returns {@code true} when {@code s} is a valid {@code MBEF} strict lowercase {@code ns:path} effect ID (not already in vanilla {@code BEACON_EFFECTS}). */
    public static boolean isValidBeaconEffectId(String s) {
        return isValidBlockOpenSoundId(s) && !isVanillaBeaconEffectId(s);
    }

    /**
     * Returns {@code true} when {@code s} is a valid {@code MSCK} {@code stack_clicks} selector
     * (strict lowercase {@code ns:path} item ID other than {@code minecraft:air}, or {@code #ns:path}
     * item tag ID, with {@code ns:path} in {@code 3..=256} bytes and no whitespace, {@code ..},
     * leading/trailing {@code .} in {@code ns}, or leading/trailing {@code /} or {@code //} in {@code path}).
     */
    public static boolean isValidStackClickEntry(String s) {
        if (s == null || s.length() < 3 || s.length() > STACK_CLICKS_MAX_ENTRY_BYTES) {
            return false;
        }
        boolean isTag = s.charAt(0) == '#';
        int start = isTag ? 1 : 0;
        int bodyLen = s.length() - start;
        if (bodyLen < 3 || bodyLen > 256) {
            return false;
        }
        int colon = -1;
        for (int i = start; i < s.length(); i++) {
            if (s.charAt(i) == ':') {
                if (colon >= 0) return false;
                colon = i;
            }
        }
        if (colon <= start || colon + 1 >= s.length()) {
            return false;
        }
        if (s.charAt(start) == '.' || s.charAt(colon - 1) == '.') {
            return false;
        }
        for (int i = start; i < colon; i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!ok || (c == '.' && i > start && s.charAt(i - 1) == '.')) {
                return false;
            }
        }
        int p0 = colon + 1;
        if (s.charAt(p0) == '/' || s.charAt(s.length() - 1) == '/') {
            return false;
        }
        for (int i = p0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '/';
            if (!ok) return false;
            if (c == '/' && i > p0 && s.charAt(i - 1) == '/') return false;
            if (c == '.' && i > p0 && s.charAt(i - 1) == '.') return false;
        }
        return isTag || !"minecraft:air".equals(s);
    }

    private static PlantSupportDef[] parsePlantSupports(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MPLS_VERSION) {
            throw new IllegalArgumentException("unsupported MPLS version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MPLS_MAGIC, STRIDE_PLANT_SUPPORT, MPLS_VERSION, PLANT_SUPPORTS_MAX_COUNT, "MPLS");
        PlantSupportDef[] out = new PlantSupportDef[cnt];
        long prevPlant = 0L;
        long prevSoil = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_PLANT_SUPPORT;
            long ph = le64(mcnt, at);
            long sh = le64(mcnt, at + 8);
            if (ph == 0L || sh == 0L) {
                throw new IllegalArgumentException("MPLS zero selector hash at " + i);
            }
            if (i > 0 && comparePlantSupportKey(prevPlant, prevSoil, ph, sh) >= 0) {
                throw new IllegalArgumentException("MPLS (plant_hash, soil_hash) unsorted or duplicate at " + i);
            }
            int pOff = Xxh64.le32(mcnt, at + 16);
            int pLen = le16u(mcnt, at + 20);
            int sLen = le16u(mcnt, at + 22);
            int sOff = Xxh64.le32(mcnt, at + 24);
            int flags = mcnt[at + 28] & 0xFF;
            int res0 = mcnt[at + 29] & 0xFF;
            int res1 = le16u(mcnt, at + 30);
            if (pLen < 3 || pLen > PLANT_SUPPORTS_MAX_ENTRY_BYTES
                || sLen < 3 || sLen > PLANT_SUPPORTS_MAX_ENTRY_BYTES
                || (flags & ~PLANT_SUPPORT_FLAGS_MASK) != 0 || res0 != 0 || res1 != 0) {
                throw new IllegalArgumentException("MPLS invalid record at " + i);
            }
            String plant = readUtf8(mcnt, poolOff, poolLen, pOff, pLen);
            String soil = readUtf8(mcnt, poolOff, poolLen, sOff, sLen);
            if (!isValidPlantSupportEntry(plant) || Xxh64.hash(plant) != ph) {
                throw new IllegalArgumentException("MPLS invalid plant selector or hash at " + i + ": " + plant);
            }
            if (!isValidPlantSupportEntry(soil) || Xxh64.hash(soil) != sh) {
                throw new IllegalArgumentException("MPLS invalid soil selector or hash at " + i + ": " + soil);
            }
            boolean pTag = plant.charAt(0) == '#';
            boolean sTag = soil.charAt(0) == '#';
            int expectedFlags = (pTag ? PLANT_SUPPORT_FLAG_PLANT_TAG : 0) | (sTag ? PLANT_SUPPORT_FLAG_SOIL_TAG : 0);
            if (flags != expectedFlags) {
                throw new IllegalArgumentException("MPLS tag flags mismatch at " + i);
            }
            out[i] = new PlantSupportDef(ph, sh, plant, soil, pTag, sTag);
            prevPlant = ph;
            prevSoil = sh;
        }
        return out;
    }

    private static TrimMaterialIconDef[] parseTrimMaterialIcons(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MTMI_VERSION) {
            throw new IllegalArgumentException("unsupported MTMI version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MTMI_MAGIC, STRIDE_TRIM_MATERIAL_ICON, MTMI_VERSION, TRIM_MATERIAL_ICONS_MAX_COUNT, "MTMI");
        TrimMaterialIconDef[] out = new TrimMaterialIconDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_TRIM_MATERIAL_ICON;
            long h = le64(mcnt, at);
            if (h == 0L) throw new IllegalArgumentException("MTMI zero material_hash at " + i);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MTMI material_hash unsorted or duplicate at " + i);
            }
            int mOff = Xxh64.le32(mcnt, at + 8);
            int mLen = Xxh64.le32(mcnt, at + 12);
            int sOff = Xxh64.le32(mcnt, at + 16);
            int sLen = le16u(mcnt, at + 20);
            int flags = le16u(mcnt, at + 22);
            if (mLen < 3 || mLen > TRIM_MATERIAL_ICONS_MAX_ID_BYTES
                || sLen < 1 || sLen > TRIM_MATERIAL_ICONS_MAX_SUFFIX_BYTES
                || flags != 0) {
                throw new IllegalArgumentException("MTMI invalid record at " + i);
            }
            String mat = readUtf8(mcnt, poolOff, poolLen, mOff, mLen);
            if (!isValidBlockOpenSoundId(mat)) {
                throw new IllegalArgumentException("MTMI invalid material at " + i + ": " + mat);
            }
            if (Xxh64.hash(mat) != h) {
                throw new IllegalArgumentException("MTMI material_hash mismatch at " + i + " for " + mat);
            }
            String suffix = readUtf8(mcnt, poolOff, poolLen, sOff, sLen);
            if (!isValidTrimMaterialSuffix(suffix)) {
                throw new IllegalArgumentException("MTMI invalid suffix at " + i + ": " + suffix);
            }
            out[i] = new TrimMaterialIconDef(h, mat, suffix);
            prevHash = h;
        }
        return out;
    }

    private static EntityAddDef[] parseEntityAdds(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MEAD_VERSION) {
            throw new IllegalArgumentException("unsupported MEAD version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MEAD_MAGIC, STRIDE_ENTITY_ADD, MEAD_VERSION, ENTITY_ADDS_MAX_COUNT, "MEAD");
        EntityAddDef[] out = new EntityAddDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ENTITY_ADD;
            long h = le64(mcnt, at);
            if (h == 0L) throw new IllegalArgumentException("MEAD zero entry_hash at " + i);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MEAD entry_hash unsorted or duplicate at " + i);
            }
            int eOff = Xxh64.le32(mcnt, at + 8);
            int eLen = Xxh64.le32(mcnt, at + 12);
            int flags = mcnt[at + 16] & 0xFF;
            int rsv0 = mcnt[at + 17] & 0xFF;
            int rsv1 = le16u(mcnt, at + 18);
            int rsv2 = Xxh64.le32(mcnt, at + 20);
            if (eLen < 3 || eLen > ENTITY_ADDS_MAX_ENTRY_BYTES
                || (flags & ~ENTITY_ADD_FLAG_TAG) != 0
                || rsv0 != 0 || rsv1 != 0 || rsv2 != 0) {
                throw new IllegalArgumentException("MEAD invalid record at " + i);
            }
            String entry = readUtf8(mcnt, poolOff, poolLen, eOff, eLen);
            if (!isValidEntityAddEntry(entry)) {
                throw new IllegalArgumentException("MEAD invalid selector at " + i + ": " + entry);
            }
            boolean isTag = entry.charAt(0) == '#';
            if ((isTag ? ENTITY_ADD_FLAG_TAG : 0) != flags) {
                throw new IllegalArgumentException("MEAD tag flag mismatch at " + i + " for " + entry);
            }
            if (Xxh64.hash(entry) != h) {
                throw new IllegalArgumentException("MEAD entry_hash mismatch at " + i + " for " + entry);
            }
            out[i] = new EntityAddDef(h, entry, isTag);
            prevHash = h;
        }
        return out;
    }

    private static ItemBreakDef[] parseItemBreaks(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MIBK_VERSION) {
            throw new IllegalArgumentException("unsupported MIBK version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MIBK_MAGIC, STRIDE_ITEM_BREAK, MIBK_VERSION, ITEM_BREAKS_MAX_COUNT, "MIBK");
        ItemBreakDef[] out = new ItemBreakDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ITEM_BREAK;
            long h = le64(mcnt, at);
            if (h == 0L) throw new IllegalArgumentException("MIBK zero entry_hash at " + i);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MIBK entry_hash unsorted or duplicate at " + i);
            }
            int eOff = Xxh64.le32(mcnt, at + 8);
            int eLen = Xxh64.le32(mcnt, at + 12);
            int flags = mcnt[at + 16] & 0xFF;
            int rsv0 = mcnt[at + 17] & 0xFF;
            int rsv1 = (mcnt[at + 18] & 0xFF) | ((mcnt[at + 19] & 0xFF) << 8);
            int rsv2 = Xxh64.le32(mcnt, at + 20);
            if (eLen < 3 || eLen > ITEM_BREAKS_MAX_ENTRY_BYTES
                || (flags & ~ITEM_BREAK_FLAG_TAG) != 0
                || rsv0 != 0 || rsv1 != 0 || rsv2 != 0) {
                throw new IllegalArgumentException("MIBK invalid record at " + i);
            }
            String entry = readUtf8(mcnt, poolOff, poolLen, eOff, eLen);
            if (!isValidStackClickEntry(entry)) {
                throw new IllegalArgumentException("MIBK invalid selector at " + i + ": " + entry);
            }
            boolean isTag = entry.charAt(0) == '#';
            if ((isTag ? ITEM_BREAK_FLAG_TAG : 0) != flags) {
                throw new IllegalArgumentException("MIBK tag flag mismatch at " + i + " for " + entry);
            }
            if (Xxh64.hash(entry) != h) {
                throw new IllegalArgumentException("MIBK entry_hash mismatch at " + i + " for " + entry);
            }
            out[i] = new ItemBreakDef(h, entry, isTag);
            prevHash = h;
        }
        return out;
    }

    private static ItemUseDef[] parseItemUses(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MIUS_VERSION) {
            throw new IllegalArgumentException("unsupported MIUS version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MIUS_MAGIC, STRIDE_ITEM_USE, MIUS_VERSION, ITEM_USES_MAX_COUNT, "MIUS");
        ItemUseDef[] out = new ItemUseDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ITEM_USE;
            long h = le64(mcnt, at);
            if (h == 0L) {
                throw new IllegalArgumentException("MIUS zero entry_hash at " + i);
            }
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MIUS entry_hash unsorted or duplicate at " + i);
            }
            int eOff = Xxh64.le32(mcnt, at + 8);
            int eLen = Xxh64.le32(mcnt, at + 12);
            int flags = mcnt[at + 16] & 0xFF;
            int rsv0 = mcnt[at + 17] & 0xFF;
            int rsv1 = (mcnt[at + 18] & 0xFF) | ((mcnt[at + 19] & 0xFF) << 8);
            int rsv2 = Xxh64.le32(mcnt, at + 20);
            if (eLen < 3 || eLen > ITEM_USES_MAX_ENTRY_BYTES
                || (flags & ~ITEM_USE_FLAG_TAG) != 0
                || rsv0 != 0 || rsv1 != 0 || rsv2 != 0) {
                throw new IllegalArgumentException("MIUS invalid record at " + i);
            }
            String entry = readUtf8(mcnt, poolOff, poolLen, eOff, eLen);
            if (!isValidStackClickEntry(entry)) {
                throw new IllegalArgumentException("MIUS invalid selector at " + i + ": " + entry);
            }
            boolean isTag = entry.charAt(0) == '#';
            if ((isTag ? ITEM_USE_FLAG_TAG : 0) != flags) {
                throw new IllegalArgumentException("MIUS tag flag mismatch at " + i + " for " + entry);
            }
            if (Xxh64.hash(entry) != h) {
                throw new IllegalArgumentException("MIUS entry_hash mismatch at " + i + " for " + entry);
            }
            out[i] = new ItemUseDef(h, entry, isTag);
            prevHash = h;
        }
        return out;
    }

    private static StackClickDef[] parseStackClicks(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MSCK_VERSION) {
            throw new IllegalArgumentException("unsupported MSCK version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MSCK_MAGIC, STRIDE_STACK_CLICK, MSCK_VERSION, STACK_CLICKS_MAX_COUNT, "MSCK");
        StackClickDef[] out = new StackClickDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_STACK_CLICK;
            long h = le64(mcnt, at);
            if (h == 0L) {
                throw new IllegalArgumentException("MSCK zero entry_hash at " + i);
            }
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MSCK entry_hash unsorted or duplicate at " + i);
            }
            int eOff = Xxh64.le32(mcnt, at + 8);
            int eLen = Xxh64.le32(mcnt, at + 12);
            int flags = mcnt[at + 16] & 0xFF;
            int rsv0 = mcnt[at + 17] & 0xFF;
            int rsv1 = (mcnt[at + 18] & 0xFF) | ((mcnt[at + 19] & 0xFF) << 8);
            int rsv2 = Xxh64.le32(mcnt, at + 20);
            if (eLen < 3 || eLen > STACK_CLICKS_MAX_ENTRY_BYTES
                || (flags & ~STACK_CLICK_FLAG_TAG) != 0
                || rsv0 != 0 || rsv1 != 0 || rsv2 != 0) {
                throw new IllegalArgumentException("MSCK invalid record at " + i);
            }
            String entry = readUtf8(mcnt, poolOff, poolLen, eOff, eLen);
            if (!isValidStackClickEntry(entry)) {
                throw new IllegalArgumentException("MSCK invalid selector at " + i + ": " + entry);
            }
            boolean isTag = entry.charAt(0) == '#';
            if ((isTag ? STACK_CLICK_FLAG_TAG : 0) != flags) {
                throw new IllegalArgumentException("MSCK tag flag mismatch at " + i + " for " + entry);
            }
            if (Xxh64.hash(entry) != h) {
                throw new IllegalArgumentException("MSCK entry_hash mismatch at " + i + " for " + entry);
            }
            out[i] = new StackClickDef(h, entry, isTag);
            prevHash = h;
        }
        return out;
    }

    private static BeaconEffectDef[] parseBeaconEffects(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBEF_VERSION) {
            throw new IllegalArgumentException("unsupported MBEF version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MBEF_MAGIC, STRIDE_BEACON_EFFECT, MBEF_VERSION, BEACON_EFFECTS_MAX_COUNT, "MBEF");
        BeaconEffectDef[] out = new BeaconEffectDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BEACON_EFFECT;
            long h = le64(mcnt, at);
            if (h == 0L) {
                throw new IllegalArgumentException("MBEF zero effect_hash at " + i);
            }
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MBEF effect_hash unsorted or duplicate at " + i);
            }
            int eOff = Xxh64.le32(mcnt, at + 8);
            int eLen = Xxh64.le32(mcnt, at + 12);
            int level = mcnt[at + 16] & 0xFF;
            int flags = mcnt[at + 17] & 0xFF;
            int rsv0 = (mcnt[at + 18] & 0xFF) | ((mcnt[at + 19] & 0xFF) << 8);
            int rsv1 = Xxh64.le32(mcnt, at + 20);
            if (eLen < 3 || eLen > BEACON_EFFECTS_MAX_ID_BYTES
                || level < BEACON_EFFECT_MIN_LEVEL || level > BEACON_EFFECT_MAX_LEVEL
                || flags != 0 || rsv0 != 0 || rsv1 != 0) {
                throw new IllegalArgumentException("MBEF invalid record at " + i);
            }
            String id = readUtf8(mcnt, poolOff, poolLen, eOff, eLen);
            if (!isValidBeaconEffectId(id)) {
                throw new IllegalArgumentException("MBEF invalid or vanilla-duplicate effect identifier at " + i + ": " + id);
            }
            if (Xxh64.hash(id) != h) {
                throw new IllegalArgumentException("MBEF effect_hash mismatch at " + i + " for " + id);
            }
            out[i] = new BeaconEffectDef(h, id, level);
            prevHash = h;
        }
        return out;
    }

    /** Returns {@code true} when {@code s} is a valid {@code MBCI} block-state property name ({@code 1..=64} bytes of {@code [a-z0-9_]+}). */
    public static boolean isValidBlockClonePropName(String s) {
        return s != null && s.length() <= BLOCK_CLONE_ITEMS_MAX_PROP_BYTES && McntDefs.isValidPropertyToken(s);
    }

    /** Returns {@code true} when {@code s} is a valid {@code MBCI} strict lowercase {@code ns:path} item ID (not {@code minecraft:air}). */
    public static boolean isValidBlockCloneItemId(String s) {
        return isValidBlockOpenSoundId(s) && !"minecraft:air".equals(s);
    }

    private static BlockCloneItemDef[] parseBlockCloneItems(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBCI_VERSION) {
            throw new IllegalArgumentException("unsupported MBCI version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MBCI_MAGIC, STRIDE_BLOCK_CLONE_ITEM, MBCI_VERSION, BLOCK_CLONE_ITEMS_MAX_COUNT, "MBCI");
        BlockCloneItemDef[] out = new BlockCloneItemDef[cnt];
        long prevHash = 0L;
        int prevIdx = -1;
        String prevProp = "";
        int run = 0;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_CLONE_ITEM;
            long h = le64(mcnt, at);
            if (h == 0L) {
                throw new IllegalArgumentException("MBCI zero block_hash at " + i);
            }
            int pOff = Xxh64.le32(mcnt, at + 8);
            int pLen = Xxh64.le32(mcnt, at + 12);
            int iOff = Xxh64.le32(mcnt, at + 16);
            int iLen = Xxh64.le32(mcnt, at + 20);
            int valIdx = (mcnt[at + 24] & 0xFF) | ((mcnt[at + 25] & 0xFF) << 8);
            int flags = (mcnt[at + 26] & 0xFF) | ((mcnt[at + 27] & 0xFF) << 8);
            int rsv = Xxh64.le32(mcnt, at + 28);
            if (pLen < 1 || pLen > BLOCK_CLONE_ITEMS_MAX_PROP_BYTES
                || iLen < 3 || iLen > BLOCK_CLONE_ITEMS_MAX_ID_BYTES
                || valIdx >= BLOCK_CLONE_ITEMS_MAX_PER_BLOCK
                || flags != 0 || rsv != 0) {
                throw new IllegalArgumentException("MBCI invalid record at " + i);
            }
            String prop = readUtf8(mcnt, poolOff, poolLen, pOff, pLen);
            if (!isValidBlockClonePropName(prop)) {
                throw new IllegalArgumentException("MBCI invalid property name at " + i);
            }
            String item = readUtf8(mcnt, poolOff, poolLen, iOff, iLen);
            if (!isValidBlockCloneItemId(item)) {
                throw new IllegalArgumentException("MBCI invalid item identifier at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(h, prevHash);
                if (cmp < 0) {
                    throw new IllegalArgumentException("MBCI block_hash unsorted at " + i);
                }
                if (cmp == 0) {
                    if (valIdx <= prevIdx) {
                        throw new IllegalArgumentException("MBCI value_index unsorted or duplicate at " + i);
                    }
                    if (!prop.equals(prevProp)) {
                        throw new IllegalArgumentException("MBCI conflicting property name for block at " + i);
                    }
                    run++;
                    if (run > BLOCK_CLONE_ITEMS_MAX_PER_BLOCK) {
                        throw new IllegalArgumentException("MBCI exceeds per-block cap at " + i);
                    }
                } else {
                    run = 1;
                }
            } else {
                run = 1;
            }
            out[i] = new BlockCloneItemDef(h, prop, valIdx, item);
            prevHash = h;
            prevIdx = valIdx;
            prevProp = prop;
        }
        return out;
    }

    private static BlockTintDef[] parseBlockTints(byte[] mcnt, DirEntry e) {
        if (e.version() != MBTN_VERSION) {
            throw new IllegalArgumentException("unsupported MBTN version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MBTN_MAGIC, STRIDE_BLOCK_TINT, MBTN_VERSION, BLOCK_TINT_MAX_COUNT, "MBTN");
        BlockTintDef[] out = new BlockTintDef[cnt];
        long prevHash = 0L;
        int prevIdx = -1;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_TINT;
            long h = le64(mcnt, at);
            int idx = mcnt[at + 8] & 0xFF;
            int kind = mcnt[at + 9] & 0xFF;
            int rsv = le16u(mcnt, at + 10);
            int argb = Xxh64.le32(mcnt, at + 12);
            if (h == 0L || idx > BLOCK_TINT_MAX_INDEX || !isStaticBlockTintKind(kind)
                || rsv != 0 || (kind != BLOCK_TINT_CONSTANT && argb != 0)) {
                throw new IllegalArgumentException("MBTN invalid record at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(h, prevHash);
                if (cmp < 0 || (cmp == 0 && idx <= prevIdx)) {
                    throw new IllegalArgumentException("MBTN (block_hash, tint_index) unsorted or duplicate at " + i);
                }
            }
            out[i] = new BlockTintDef(h, idx, kind, argb);
            prevHash = h;
            prevIdx = idx;
        }
        return out;
    }

    private static BlockTintProcDef[] parseBlockTintProcs(byte[] mcnt, DirEntry e) {
        if (e.version() != MBTP_VERSION) {
            throw new IllegalArgumentException("unsupported MBTP version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MBTP_MAGIC, STRIDE_BLOCK_TINT_PROC, MBTP_VERSION, BLOCK_TINT_PROC_MAX_COUNT, "MBTP");
        BlockTintProcDef[] out = new BlockTintProcDef[cnt];
        long prevHash = 0L;
        int prevIdx = -1;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_TINT_PROC;
            long h = le64(mcnt, at);
            int idx = mcnt[at + 8] & 0xFF;
            int kind = mcnt[at + 9] & 0xFF;
            int flags = le16u(mcnt, at + 10);
            int defArgb = Xxh64.le32(mcnt, at + 12);
            float p0 = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 16));
            float p1 = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 20));
            float p2 = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 24));
            float p3 = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 28));
            float hueOff = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 32));
            float sat = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 36));
            float bri = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 40));
            int rsv = Xxh64.le32(mcnt, at + 44);
            boolean kindOk = kind == BLOCK_TINT_HSB_LINEAR || kind == BLOCK_TINT_HSB_SINE;
            boolean finiteOk = Float.isFinite(p0) && Float.isFinite(p1) && Float.isFinite(p2)
                && Float.isFinite(p3) && Float.isFinite(hueOff)
                && Float.isFinite(sat) && sat >= 0.0f && sat <= 1.0f
                && Float.isFinite(bri) && bri >= 0.0f && bri <= 1.0f;
            boolean divOk = (kind == BLOCK_TINT_HSB_LINEAR && p3 != 0.0f)
                || (kind == BLOCK_TINT_HSB_SINE && p0 != 0.0f && p1 != 0.0f);
            if (h == 0L || idx > BLOCK_TINT_MAX_INDEX || !kindOk || flags != 0 || rsv != 0
                || !finiteOk || !divOk) {
                throw new IllegalArgumentException("MBTP invalid record at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(h, prevHash);
                if (cmp < 0 || (cmp == 0 && idx <= prevIdx)) {
                    throw new IllegalArgumentException("MBTP (block_hash, tint_index) unsorted or duplicate at " + i);
                }
            }
            out[i] = new BlockTintProcDef(h, idx, kind, defArgb, p0, p1, p2, p3, hueOff, sat, bri);
            prevHash = h;
            prevIdx = idx;
        }
        return out;
    }

    private static GameEventDef[] parseGameEvents(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MGEV_VERSION) {
            throw new IllegalArgumentException("unsupported MGEV version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MGEV_MAGIC, STRIDE_GAME_EVENT, MGEV_VERSION, GAME_EVENT_MAX_COUNT, "MGEV");
        GameEventDef[] out = new GameEventDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_GAME_EVENT;
            long h = le64(mcnt, at);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MGEV id_hash unsorted or duplicate at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int radius = le16u(mcnt, at + 16);
            int freq = mcnt[at + 18] & 0xFF;
            int flags = mcnt[at + 19] & 0xFF;
            int rsv = Xxh64.le32(mcnt, at + 20);
            if (nLen <= 0 || radius <= 0 || radius > GAME_EVENT_MAX_RADIUS || freq > GAME_EVENT_MAX_FREQ || flags != 0 || rsv != 0) {
                throw new IllegalArgumentException("MGEV invalid record at " + i);
            }
            String id = readUtf8(mcnt, poolOff, poolLen, nOff, nLen);
            out[i] = new GameEventDef(id, h, radius, freq);
            prevHash = h;
        }
        return out;
    }

    private static SpawnEggDef[] parseSpawnEggs(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MSEG_VERSION) {
            throw new IllegalArgumentException("unsupported MSEG version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MSEG_MAGIC, STRIDE_SPAWN_EGG, MSEG_VERSION, SPAWN_EGG_MAX_COUNT, "MSEG");
        SpawnEggDef[] out = new SpawnEggDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_SPAWN_EGG;
            long itemHash = le64(mcnt, at);
            if (itemHash == 0L || (i > 0 && Long.compareUnsigned(itemHash, prevHash) <= 0)) {
                throw new IllegalArgumentException("MSEG item_hash invalid or unsorted at " + i);
            }
            int eOff = Xxh64.le32(mcnt, at + 8);
            int eLen = Xxh64.le32(mcnt, at + 12);
            long entityHash = le64(mcnt, at + 16);
            if (eLen <= 0) {
                throw new IllegalArgumentException("MSEG empty entity_id at " + i);
            }
            String entityId = readUtf8(mcnt, poolOff, poolLen, eOff, eLen);
            out[i] = new SpawnEggDef(itemHash, entityId, entityHash);
            prevHash = itemHash;
        }
        return out;
    }

    private static ProjectileExtraDef[] parseProjExtras(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MPRJ_VERSION) {
            throw new IllegalArgumentException("unsupported MPRJ version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MPRJ_MAGIC, STRIDE_PROJ_EXTRA, MPRJ_VERSION, PROJ_EXTRA_MAX_COUNT, "MPRJ");
        ProjectileExtraDef[] out = new ProjectileExtraDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_PROJ_EXTRA;
            long eh = le64(mcnt, at);
            if (eh == 0L || (i > 0 && Long.compareUnsigned(eh, prev) <= 0)) {
                throw new IllegalArgumentException("MPRJ entity_hash invalid or unsorted at " + i);
            }
            int tOff = Xxh64.le32(mcnt, at + 8);
            int tLen = Xxh64.le32(mcnt, at + 12);
            int mode = mcnt[at + 16] & 0xFF;
            int flags = mcnt[at + 17] & 0xFF;
            int fuse = le16u(mcnt, at + 18);
            float wi = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 20));
            float rest = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 24));
            float spin = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 28));
            long dt = le64(mcnt, at + 32);
            if (tLen < 0 || mode > PROJ_RENDER_MAX || flags != 0
                || !Float.isFinite(wi) || wi < 0.0f || wi > 1.0f
                || !Float.isFinite(rest) || rest < 0.0f || rest > 1.0f
                || !Float.isFinite(spin) || spin < 0.0f || spin > 360.0f) {
                throw new IllegalArgumentException("MPRJ invalid record at " + i);
            }
            String tex = tLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, tOff, tLen);
            out[i] = new ProjectileExtraDef(eh, tex, mode, fuse, wi, rest, spin, dt);
            prev = eh;
        }
        return out;
    }

    private static ItemExt2Def[] parseItemExt2(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        int ver = e.version();
        if (ver != MIT2_VERSION && ver != MIT2_VERSION_V2) {
            throw new IllegalArgumentException("unsupported MIT2 version: " + ver);
        }
        int stride = ver == MIT2_VERSION_V2 ? STRIDE_ITEM_EXT2_V2 : STRIDE_ITEM_EXT2;
        int cnt = validateFixedHeader(mcnt, e, MIT2_MAGIC, stride, ver, ITEM_EXT2_MAX_COUNT, "MIT2");
        ItemExt2Def[] out = new ItemExt2Def[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * stride;
            long ih = le64(mcnt, at);
            if (ih == 0L || (i > 0 && Long.compareUnsigned(ih, prev) <= 0)) {
                throw new IllegalArgumentException("MIT2 item_hash invalid or unsorted at " + i);
            }
            int ib = mcnt[at + 8] & 0xFF;
            int flags = mcnt[at + 9] & 0xFF;
            int range = le16u(mcnt, at + 10);
            int draw = le16u(mcnt, at + 12);
            int maxAnvilLen = mcnt[at + 14] & 0xFF;
            int craftDamage = mcnt[at + 15] & 0xFF;
            float dis = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 16));
            float bdel = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 20));
            float bfac = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 24));
            float bang = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 28));
            int rOff = Xxh64.le32(mcnt, at + 32);
            int rLen = Xxh64.le32(mcnt, at + 36);
            int tOff = Xxh64.le32(mcnt, at + 40);
            int tLen = Xxh64.le32(mcnt, at + 44);
            int eOff = Xxh64.le32(mcnt, at + 48);
            int eLen = Xxh64.le32(mcnt, at + 52);
            float ap = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 56));
            float vm = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 60));
            float dsm = ver == MIT2_VERSION_V2 ? Float.intBitsToFloat(Xxh64.le32(mcnt, at + 64)) : 0.0f;
            float bdmg = ver == MIT2_VERSION_V2 ? Float.intBitsToFloat(Xxh64.le32(mcnt, at + 68)) : 0.0f;
            if ((maxAnvilLen != 0 && (maxAnvilLen < MIT2_MIN_ANVIL_NAME_LEN || maxAnvilLen > MIT2_MAX_ANVIL_NAME_LEN))
                || ib > ITEM_BASE_MAX || (flags & ~MIT2_FLAGS_MASK) != 0
                || rLen < 0 || tLen < 0 || eLen < 0 || (ib == ITEM_BASE_ARROW && rLen == 0)
                || !Float.isFinite(dis) || dis < 0.0f || dis > 3600.0f
                || !Float.isFinite(bdel) || bdel < 0.0f || bdel > 60.0f
                || !Float.isFinite(bfac) || bfac < 0.0f || bfac > 1.0f
                || !Float.isFinite(bang) || bang < 0.0f || bang > 360.0f
                || !Float.isFinite(ap) || ap < 0.0f || ap > 1.0f
                || !Float.isFinite(vm) || vm < 0.0f || vm > 16.0f
                || !Float.isFinite(dsm) || dsm < 0.0f || dsm > 16.0f
                || !Float.isFinite(bdmg) || bdmg < 0.0f || bdmg > 1024.0f) {
                throw new IllegalArgumentException("MIT2 invalid record at " + i);
            }
            String ref = rLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, rOff, rLen);
            String tr = tLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, tOff, tLen);
            String en = eLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, eOff, eLen);
            out[i] = new ItemExt2Def(ih, ib, flags, range, draw, dis, bdel, bfac, bang, ref, tr, en, ap, vm, maxAnvilLen, craftDamage, dsm, bdmg);
            prev = ih;
        }
        return out;
    }

    private static ItemAttrModDef[] parseItemAttrMods(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MIAM_VERSION) {
            throw new IllegalArgumentException("unsupported MIAM version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MIAM_MAGIC, STRIDE_ITEM_ATTR_MOD, MIAM_VERSION, ITEM_ATTR_MOD_MAX_COUNT, "MIAM");
        ItemAttrModDef[] out = new ItemAttrModDef[cnt];
        long prevIh = 0L;
        long prevMh = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ITEM_ATTR_MOD;
            long ih = le64(mcnt, at);
            long mh = le64(mcnt, at + 8);
            int aOff = Xxh64.le32(mcnt, at + 16);
            int aLen = Xxh64.le32(mcnt, at + 20);
            int mOff = Xxh64.le32(mcnt, at + 24);
            int mLen = Xxh64.le32(mcnt, at + 28);
            double amt = Double.longBitsToDouble(le64(mcnt, at + 32));
            int op = mcnt[at + 40] & 0xFF;
            int sg = mcnt[at + 41] & 0xFF;
            if (ih == 0L || aLen <= 0 || mLen <= 0 || !Double.isFinite(amt)
                || op > ITEM_ATTR_OP_MAX || sg > SLOT_GROUP_MAX
                || le16u(mcnt, at + 42) != 0 || Xxh64.le32(mcnt, at + 44) != 0) {
                throw new IllegalArgumentException("MIAM invalid record at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(ih, prevIh);
                if (cmp < 0 || (cmp == 0 && Long.compareUnsigned(mh, prevMh) <= 0)) {
                    throw new IllegalArgumentException("MIAM unsorted or duplicate key at " + i);
                }
            }
            String attr = readUtf8(mcnt, poolOff, poolLen, aOff, aLen);
            String modId = readUtf8(mcnt, poolOff, poolLen, mOff, mLen);
            out[i] = new ItemAttrModDef(ih, mh, attr, modId, amt, op, sg);
            prevIh = ih;
            prevMh = mh;
        }
        return out;
    }

    private static SkullDef[] parseSkulls(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MSKL_VERSION) {
            throw new IllegalArgumentException("unsupported MSKL version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MSKL_MAGIC, STRIDE_SKULL_DEF, MSKL_VERSION, SKULL_DEF_MAX_COUNT, "MSKL");
        SkullDef[] out = new SkullDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_SKULL_DEF;
            long bh = le64(mcnt, at);
            if (bh == 0L || (i > 0 && Long.compareUnsigned(bh, prev) <= 0)) {
                throw new IllegalArgumentException("MSKL block_hash unsorted, zero, or duplicate at " + i);
            }
            int tOff = Xxh64.le32(mcnt, at + 8);
            int tLen = Xxh64.le32(mcnt, at + 12);
            int oOff = Xxh64.le32(mcnt, at + 16);
            int oLen = Xxh64.le32(mcnt, at + 20);
            int preset = mcnt[at + 24] & 0xFF;
            int flags = mcnt[at + 25] & 0xFF;
            int tw = le16u(mcnt, at + 26);
            int th = le16u(mcnt, at + 28);
            int rsv = le16u(mcnt, at + 30);
            int nOff = Xxh64.le32(mcnt, at + 32);
            int nLen = Xxh64.le32(mcnt, at + 36);
            if (tLen <= 0 || preset > SKULL_PRESET_MAX || (flags & ~SKULL_FLAGS_MASK) != 0 || rsv != 0) {
                throw new IllegalArgumentException("MSKL invalid record at " + i);
            }
            String tex = readUtf8(mcnt, poolOff, poolLen, tOff, tLen);
            String ov = oLen > 0 ? readUtf8(mcnt, poolOff, poolLen, oOff, oLen) : "";
            String ns = nLen > 0 ? readUtf8(mcnt, poolOff, poolLen, nOff, nLen) : "";
            out[i] = new SkullDef(bh, tex, ov, preset, flags, tw, th, ns);
            prev = bh;
        }
        return out;
    }

    private static SmithingTemplateDef[] parseSmithingTemplates(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MSMT_VERSION) {
            throw new IllegalArgumentException("unsupported MSMT version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MSMT_MAGIC, STRIDE_SMITHING_TMPL, MSMT_VERSION, SMITHING_TMPL_MAX_COUNT, "MSMT");
        SmithingTemplateDef[] out = new SmithingTemplateDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_SMITHING_TMPL;
            long ih = le64(mcnt, at);
            if (ih == 0L || (i > 0 && Long.compareUnsigned(ih, prev) <= 0)) {
                throw new IllegalArgumentException("MSMT item_hash unsorted, zero, or duplicate at " + i);
            }
            int l0 = Xxh64.le32(mcnt, at + 12);
            int l1 = Xxh64.le32(mcnt, at + 20);
            int l2 = Xxh64.le32(mcnt, at + 28);
            int l3 = Xxh64.le32(mcnt, at + 36);
            int l4 = Xxh64.le32(mcnt, at + 44);
            int l5 = Xxh64.le32(mcnt, at + 52);
            if (l0 <= 0 || l1 <= 0 || l2 <= 0 || l3 <= 0) {
                throw new IllegalArgumentException("MSMT missing required translation key at " + i);
            }
            String s0 = readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 8), l0);
            String s1 = readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 16), l1);
            String s2 = readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 24), l2);
            String s3 = readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 32), l3);
            String s4 = l4 > 0 ? readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 40), l4) : "";
            String s5 = l5 > 0 ? readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 48), l5) : "";
            out[i] = new SmithingTemplateDef(ih, s0, s1, s2, s3, s4, s5);
            prev = ih;
        }
        return out;
    }

    private static int validateFixedHeader(
        byte[] mcnt, DirEntry e, int wantMagic, int wantStride, int wantVer, int maxCount, String label
    ) {
        if (e.length() < 16) {
            throw new IllegalArgumentException(label + " truncated header");
        }
        int off = e.offset();
        if (Xxh64.le32(mcnt, off) != wantMagic) {
            throw new IllegalArgumentException("bad " + label + " magic");
        }
        long cnt = Integer.toUnsignedLong(Xxh64.le32(mcnt, off + 4));
        int stride = Xxh64.le32(mcnt, off + 8);
        int ver = Xxh64.le32(mcnt, off + 12);
        if (stride != wantStride) {
            throw new IllegalArgumentException("bad " + label + " stride: " + stride);
        }
        if (ver != wantVer) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + ver);
        }
        long rem = e.length() - 16L;
        if (cnt > maxCount || cnt > rem / wantStride || cnt * wantStride != rem) {
            throw new IllegalArgumentException(label + " count/length mismatch: " + cnt);
        }
        return (int) cnt;
    }

    private static void addDisjoint(List<Range> ranges, long start, long end, String label) {
        for (int i = 0; i < ranges.size(); i++) {
            Range r = ranges.get(i);
            if (start < r.end() && r.start() < end) {
                throw new IllegalArgumentException(label + " overlaps prior MEXT region");
            }
        }
        ranges.add(new Range(start, end));
    }

    private static String readUtf8(byte[] mcnt, int poolOff, int poolLen, int relOff, int len) {
        if (relOff < 0 || len < 0 || relOff > poolLen || len > poolLen - relOff) {
            throw new IllegalArgumentException("MEXT string span out of pool bounds");
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(mcnt, poolOff + relOff, len))
                .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("MEXT invalid UTF-8 string", ex);
        }
    }

    private static int le16u(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long le64(byte[] b, int off) {
        return Integer.toUnsignedLong(Xxh64.le32(b, off))
            | (Integer.toUnsignedLong(Xxh64.le32(b, off + 4)) << 32);
    }
}
