/* Portable C11 Marrow Host Core (zero third-party dependencies).
 * Shared by standalone native hosts (Bedrock server, Bedrock GDK client, tools, tests).
 * Compatible with C11 and C++20 (Clang, MSVC, GCC).
 */

#ifndef MARROW_HOST_CORE_H
#define MARROW_HOST_CORE_H

#include "marrow_abi.h"

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* ---------------------------------------------------------------------------
 * Aligned off-heap allocation & little-endian wire helpers
 * --------------------------------------------------------------------------- */

#define MARROW_HOST_ALIGNMENT 128u

void *marrow_alloc_aligned(size_t size, size_t alignment);
void  marrow_free_aligned(void *ptr);

static inline uint16_t marrow_load_u16_le(const uint8_t *p) {
    return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8u));
}

static inline uint32_t marrow_load_u32_le(const uint8_t *p) {
    return (uint32_t)p[0]
        | ((uint32_t)p[1] << 8u)
        | ((uint32_t)p[2] << 16u)
        | ((uint32_t)p[3] << 24u);
}

static inline int32_t marrow_load_i32_le(const uint8_t *p) {
    return (int32_t)marrow_load_u32_le(p);
}

static inline uint64_t marrow_load_u64_le(const uint8_t *p) {
    return (uint64_t)marrow_load_u32_le(p)
        | ((uint64_t)marrow_load_u32_le(p + 4u) << 32u);
}

static inline void marrow_store_u16_le(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFFu);
    p[1] = (uint8_t)((v >> 8u) & 0xFFu);
}

static inline void marrow_store_u32_le(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFFu);
    p[1] = (uint8_t)((v >> 8u) & 0xFFu);
    p[2] = (uint8_t)((v >> 16u) & 0xFFu);
    p[3] = (uint8_t)((v >> 24u) & 0xFFu);
}

static inline void marrow_store_i32_le(uint8_t *p, int32_t v) {
    marrow_store_u32_le(p, (uint32_t)v);
}

static inline void marrow_store_u64_le(uint8_t *p, uint64_t v) {
    marrow_store_u32_le(p, (uint32_t)(v & 0xFFFFFFFFu));
    marrow_store_u32_le(p + 4u, (uint32_t)((v >> 32u) & 0xFFFFFFFFu));
}

/* ---------------------------------------------------------------------------
 * Dynamic marrow.dll / libmarrow.so loader (BLD-001: NEVER unloads)
 * --------------------------------------------------------------------------- */

typedef struct MarrowRuntimeLib {
    void *os_handle;
    int32_t abi_version;
    bool loaded;
    bool has_move_exports;
    bool has_blood_thread_hooks;

    /* 10 required C ABI exports */
    marrow_abi_version_fn abi_version_fn;
    marrow_init_fn        init_fn;
    marrow_shutdown_fn    shutdown_fn;
    marrow_dispatch_fn    dispatch_fn;
    marrow_on_resize_fn   on_resize_fn;
    marrow_poll_control_fn poll_control_fn;
    marrow_reload_mod_fn  reload_mod_fn;
    marrow_mmap_clot_fn   mmap_clot_fn;
    marrow_query_fn       query_fn;
    marrow_set_config_fn  set_config_fn;

    /* 7 optional collision movement exports */
    marrow_move_new_fn     move_new_fn;
    marrow_move_free_fn    move_free_fn;
    marrow_move_shape_fn   move_shape_fn;
    marrow_move_section_fn move_section_fn;
    marrow_move_block_fn   move_block_fn;
    marrow_move_drop_fn    move_drop_fn;
    marrow_move_fn         move_fn;

    /* 3 Blood cdylib runtime hooks */
    blood_thread_enter_fn    blood_thread_enter;
    blood_thread_leave_fn    blood_thread_leave;
    blood_cdylib_last_trap_fn blood_cdylib_last_trap;
} MarrowRuntimeLib;

/* Loads marrow runtime shared library (UTF-8 path). Never unloads (BLD-001).
 * Returns 0 on success, negative error code on failure (writes diagnostic to err_buf if non-null). */
int32_t marrow_lib_load(MarrowRuntimeLib *lib, const char *utf8_path, char *err_buf, size_t err_cap);

int32_t marrow_lib_thread_enter(const MarrowRuntimeLib *lib);
void    marrow_lib_thread_leave(const MarrowRuntimeLib *lib);
int32_t marrow_lib_last_trap(const MarrowRuntimeLib *lib);

int32_t  marrow_lib_init(const MarrowRuntimeLib *lib, void *frame_ptr, uint64_t gl_loader);
void     marrow_lib_shutdown(const MarrowRuntimeLib *lib);
uint32_t marrow_lib_dispatch(const MarrowRuntimeLib *lib, void *frame_ptr, uint64_t hook_bit);
void     marrow_lib_on_resize(const MarrowRuntimeLib *lib, void *frame_ptr, int32_t width, int32_t height);
int32_t  marrow_lib_poll_control(const MarrowRuntimeLib *lib, void *frame_ptr);
int64_t  marrow_lib_mmap_clot(const MarrowRuntimeLib *lib, uint64_t slot, const char *utf8_path);
int64_t  marrow_lib_query(const MarrowRuntimeLib *lib, uint64_t kind, uint64_t arg, void *out_buf, size_t out_len);

/* Host config registration helpers (always pass flags=1 for host-only keys when host_only=true). */
int32_t marrow_lib_set_config_bytes(
    const MarrowRuntimeLib *lib,
    bool host_only,
    const char *key,
    const uint8_t *val,
    size_t val_len
);
int32_t marrow_lib_set_config_str(
    const MarrowRuntimeLib *lib,
    bool host_only,
    const char *key,
    const char *val
);
int32_t marrow_lib_set_config_u64_le(
    const MarrowRuntimeLib *lib,
    bool host_only,
    const char *key,
    uint64_t value
);
int32_t marrow_lib_set_config_u64_dec(
    const MarrowRuntimeLib *lib,
    bool host_only,
    const char *key,
    uint64_t value
);
int32_t marrow_lib_register_ring_desc(
    const MarrowRuntimeLib *lib,
    const char *key,
    const void *region_ptr,
    size_t region_bytes
);
int32_t marrow_lib_register_host_query(
    const MarrowRuntimeLib *lib,
    marrow_host_query_upcall_fn fn
);
int32_t marrow_lib_register_host_sync_call(
    const MarrowRuntimeLib *lib,
    marrow_host_sync_call_upcall_fn fn
);

/* ---------------------------------------------------------------------------
 * Lock-free acquire/release SPSC rings (DualRingHeader + legacy rings)
 * --------------------------------------------------------------------------- */

#define MARROW_DUAL_RING_MIN_CAP 8ULL
#define MARROW_DUAL_RING_MAX_CAP (1ULL << 30u)
#define MARROW_DUAL_RING_PREFIX_BYTES 4u

typedef struct MarrowDualRing {
    uint8_t *base;
    uint64_t capacity;
    uint64_t mask;
    bool     owned;
} MarrowDualRing;

bool     marrow_dual_ring_valid_cap(uint64_t capacity);
bool     marrow_dual_ring_alloc(MarrowDualRing *ring, uint64_t capacity);
bool     marrow_dual_ring_init(MarrowDualRing *ring, void *mem, size_t total_bytes, uint64_t capacity);
bool     marrow_dual_ring_attach(MarrowDualRing *ring, void *mem, size_t total_bytes);
void     marrow_dual_ring_free(MarrowDualRing *ring);
void     marrow_dual_ring_reset(MarrowDualRing *ring);
uint64_t marrow_dual_ring_head(const MarrowDualRing *ring);
uint64_t marrow_dual_ring_tail(const MarrowDualRing *ring);
uint64_t marrow_dual_ring_dropped(const MarrowDualRing *ring);
uint64_t marrow_dual_ring_used(const MarrowDualRing *ring);
uint64_t marrow_dual_ring_free_bytes(const MarrowDualRing *ring);
bool     marrow_dual_ring_try_push(MarrowDualRing *ring, const uint8_t *src, uint32_t len);
int32_t  marrow_dual_ring_peek_len(const MarrowDualRing *ring);
/* Returns original record length (>= 0) on success, -1 if empty, -2 on corrupt cursors. */
int32_t  marrow_dual_ring_try_pop(MarrowDualRing *ring, uint8_t *dst, uint32_t max_len);

/* Legacy 256-byte-header rings matching wire.event_push / cmd_push / packet_push */
bool marrow_event_ring_push(uint8_t *ring, size_t ring_bytes, MarrowEventRecord ev);
bool marrow_event_ring_pop(uint8_t *ring, size_t ring_bytes, MarrowEventRecord *out_ev);
bool marrow_cmd_ring_push(uint8_t *ring, size_t ring_bytes, uint16_t opcode, uint16_t flags, const uint8_t *payload, uint32_t len);
/* Returns true if a command was popped; out_len receives full payload len (copied up to max_len). */
bool marrow_cmd_ring_pop(uint8_t *ring, size_t ring_bytes, MarrowCmdHeader *out_hdr, uint8_t *dst, uint32_t max_len);
bool marrow_packet_ring_push(uint8_t *half_ring, size_t half_bytes, uint64_t channel_hash, uint32_t sender_id, const uint8_t *payload, uint32_t len);
bool marrow_packet_ring_pop(uint8_t *half_ring, size_t half_bytes, MarrowPacketHeader *out_hdr, uint8_t *dst, uint32_t max_len);

/* ---------------------------------------------------------------------------
 * 128-byte-aligned 4096 B HostFrame management
 * --------------------------------------------------------------------------- */

typedef struct MarrowHostFrame {
    uint8_t *bytes;
    bool     owned;
} MarrowHostFrame;

bool     marrow_frame_alloc(MarrowHostFrame *frame);
bool     marrow_frame_wrap(MarrowHostFrame *frame, void *aligned_4096);
void     marrow_frame_free(MarrowHostFrame *frame);
void     marrow_frame_init(
    MarrowHostFrame *frame,
    uint32_t mc_version_id,
    uint32_t host_flags,
    uint64_t host_caps_mask
);
bool     marrow_frame_verify_magic(const MarrowHostFrame *frame);
uint32_t marrow_frame_get_u32(const MarrowHostFrame *frame, size_t off);
void     marrow_frame_set_u32(MarrowHostFrame *frame, size_t off, uint32_t v);
int32_t  marrow_frame_get_i32(const MarrowHostFrame *frame, size_t off);
void     marrow_frame_set_i32(MarrowHostFrame *frame, size_t off, int32_t v);
uint64_t marrow_frame_get_u64(const MarrowHostFrame *frame, size_t off);
void     marrow_frame_set_u64(MarrowHostFrame *frame, size_t off, uint64_t v);
float    marrow_frame_get_f32(const MarrowHostFrame *frame, size_t off);
void     marrow_frame_set_f32(MarrowHostFrame *frame, size_t off, float v);
double   marrow_frame_get_f64(const MarrowHostFrame *frame, size_t off);
void     marrow_frame_set_f64(MarrowHostFrame *frame, size_t off, double v);
void     marrow_frame_set_key_bit(MarrowHostFrame *frame, uint32_t key_index, bool down);
bool     marrow_frame_get_key_bit(const MarrowHostFrame *frame, uint32_t key_index);

/* ---------------------------------------------------------------------------
 * ChunkIngestRing (32 B record header, 8-byte aligned, u16 0..3 + u32 4..5 + DIRECT_GLOBAL bpe=9..32)
 * --------------------------------------------------------------------------- */

#define MARROW_INGEST_HEADER_BYTES 32u
#define MARROW_INGEST_ALIGN_BYTES 8u
#define MARROW_INGEST_WRAP_MARKER 0xFFFFFFFFu
#define MARROW_INGEST_SECTION_VOLUME 4096u
#define MARROW_INGEST_LIGHT_BYTES 2048u
#define MARROW_INGEST_BIOME_COUNT 64u
#define MARROW_INGEST_BIOME_BYTES 256u
#define MARROW_INGEST_MAX_LONG_COUNT 2048u
#define MARROW_INGEST_MAX_REC_BYTES 20768u

#define MARROW_INGEST_OP_UNIFORM 0u
#define MARROW_INGEST_OP_INDIRECT_PALETTED 1u
#define MARROW_INGEST_OP_DIRECT_GLOBAL 2u
#define MARROW_INGEST_OP_LEGACY_1710_SPLIT 3u
#define MARROW_INGEST_OP_UNIFORM_U32 4u
#define MARROW_INGEST_OP_INDIRECT_U32 5u
#define MARROW_INGEST_OP_UNLOAD_COLUMN 0xFEu
#define MARROW_INGEST_OP_UNLOAD_SECTION 0xFFu

#define MARROW_INGEST_FLAG_PLAYER_EDIT (1u << 0u)
#define MARROW_INGEST_FLAG_HAS_SKY_ARRAY (1u << 1u)
#define MARROW_INGEST_FLAG_HAS_BLOCK_ARRAY (1u << 2u)
#define MARROW_INGEST_FLAG_LEGACY_HAS_MSB (1u << 3u)
#define MARROW_INGEST_FLAG_SKY_FILL_SHIFT 4u
#define MARROW_INGEST_FLAG_BLOCK_FILL_SHIFT 8u
#define MARROW_INGEST_FLAG_HAS_BIOMES_64 (1u << 12u)
#define MARROW_INGEST_FLAG_REASON_LIGHT_ONLY (1u << 13u)
#define MARROW_INGEST_FLAG_REASON_BIOME_ONLY (1u << 14u)
#define MARROW_INGEST_FLAG_COLUMN_END (1u << 15u)

typedef struct MarrowChunkIngestSection {
    uint8_t  op_mode;
    uint8_t  bpe;
    uint16_t flags;
    int32_t  dim;
    int32_t  sx;
    int32_t  sy;
    int32_t  sz;
    uint16_t palette_len;
    uint16_t long_count;
    uint32_t generation;

    /* For u16 modes (0..2), palette_u16 is used; for u32 modes (4..6), palette_u32 is used. */
    const uint16_t *palette_u16;
    const uint32_t *palette_u32;
    const uint64_t *longs;
    const uint8_t  *sky_light;   /* 2048 B when FLAG_HAS_SKY_ARRAY set */
    const uint8_t  *block_light; /* 2048 B when FLAG_HAS_BLOCK_ARRAY set */
    const uint32_t *biomes;      /* 64 u32 when FLAG_HAS_BIOMES_64 set */
} MarrowChunkIngestSection;

typedef struct MarrowChunkIngestDecoded {
    uint32_t total_bytes;
    uint8_t  op_mode;
    uint8_t  bpe;
    uint16_t flags;
    int32_t  dim;
    int32_t  sx;
    int32_t  sy;
    int32_t  sz;
    uint16_t palette_len;
    uint16_t long_count;
    uint32_t generation;

    uint32_t palette[256];
    uint64_t longs[MARROW_INGEST_MAX_LONG_COUNT];
    uint8_t  sky_light[MARROW_INGEST_LIGHT_BYTES];
    uint8_t  block_light[MARROW_INGEST_LIGHT_BYTES];
    uint32_t biomes[MARROW_INGEST_BIOME_COUNT];
} MarrowChunkIngestDecoded;

uint32_t marrow_chunk_ingest_calc_record_bytes(const MarrowChunkIngestSection *sec);
bool     marrow_chunk_ingest_push(MarrowDualRing *ring, const MarrowChunkIngestSection *sec);
bool     marrow_chunk_ingest_push_unload(MarrowDualRing *ring, bool whole_column, int32_t dim, int32_t sx, int32_t sy, int32_t sz, uint32_t generation);
/* Returns 1 if a record was popped, 0 if ring empty, -1 if record is malformed. */
int32_t  marrow_chunk_ingest_pop(MarrowDualRing *ring, MarrowChunkIngestDecoded *out);

/* ---------------------------------------------------------------------------
 * .clot reader, MMET, MHS1 handshake, VersionPolicy, MCNT v1 reader
 * --------------------------------------------------------------------------- */

#define MARROW_CLOT_HEADER_AND_DIR_BYTES 320u
#define MARROW_CLOT_SECT_MOD_TABLE 0u
#define MARROW_CLOT_SECT_ASSET_VFS 4u
#define MARROW_CLOT_SECT_BIN_TABLES 5u
#define MARROW_CLOT_SECT_CONTENT_DEFS 10u
#define MARROW_CLOT_SECT_RECIPE_GRAPH 11u
#define MARROW_CLOT_SECT_MODELS_PACK 12u
#define MARROW_CLOT_SECT_LOCALIZATION 13u

#define MARROW_MHS1_MAGIC 0x3153484Du
#define MARROW_MHS1_BYTES 24u

#define MARROW_MCNT_MAGIC 0x4D434E54u
#define MARROW_MCNT_VERSION 1u
#define MARROW_MCNT_HEADER_BYTES 64u
#define MARROW_MCNT_DIR_ENTRY_BYTES 16u
#define MARROW_MCNT_TABLE_COUNT 16u
#define MARROW_MCNT_HEADER_AND_DIR_BYTES 320u
#define MARROW_MCNT_TBL_BLOCK 0u
#define MARROW_MCNT_TBL_ITEM 1u
#define MARROW_MCNT_STRIDE_BLOCK 48u
#define MARROW_MCNT_STRIDE_ITEM 88u

typedef struct MarrowClotSectionSpan {
    uint64_t offset;
    uint32_t elem_count;
    uint64_t byte_len;
} MarrowClotSectionSpan;

typedef struct MarrowMmetMeta {
    uint32_t format_version;
    uint32_t mc_code;
    uint32_t bmod_abi;
    uint32_t sdk_version;
    uint32_t net_abi;
    uint64_t sdk_schema_hash;
    uint64_t required_pack_hash;
    uint32_t world_data_version;
    char     marrow_version[MARROW_MMET_MAX_VER_BYTES + 1u];
} MarrowMmetMeta;

typedef struct MarrowMhs1Handshake {
    uint32_t net_abi;
    uint32_t mc_code;
    uint32_t bmod_abi;
    uint64_t required_pack_hash;
} MarrowMhs1Handshake;

typedef struct MarrowMcntView {
    const uint8_t *data;
    size_t         len;
    uint32_t       flags;
    uint32_t       string_pool_off;
    uint32_t       string_pool_len;
    uint32_t       table_off[MARROW_MCNT_TABLE_COUNT];
    uint32_t       table_count[MARROW_MCNT_TABLE_COUNT];
    uint32_t       table_stride[MARROW_MCNT_TABLE_COUNT];
    uint32_t       table_ext[MARROW_MCNT_TABLE_COUNT];
} MarrowMcntView;

typedef struct MarrowMcntBlockDef {
    uint64_t id_hash;
    const char *id_ptr;
    uint32_t    id_len;
    float    hardness;
    float    blast_res;
    uint8_t  light_level;
    uint8_t  min_tool_tier;
    uint8_t  render_layer;
    uint16_t tool_kind_mask;
    uint16_t state_bits;
    uint32_t flags;
    uint32_t model_id;
    uint32_t loot_table_id;
    uint32_t map_color;
} MarrowMcntBlockDef;

typedef struct MarrowMcntItemDef {
    uint64_t id_hash;
    const char *id_ptr;
    uint32_t    id_len;
    uint16_t max_stack;
    uint16_t enchantability;
    uint32_t durability;
    uint8_t  rarity;
    uint8_t  category;
    uint8_t  harvest_tier;
    uint8_t  armor_slot;
    float    attack_damage;
    float    attack_speed;
    float    mining_speed;
    float    armor_defense;
    float    armor_toughness;
    float    knockback_res;
    uint16_t nutrition;
    float    saturation;
    uint32_t flags;
    uint64_t energy_cap;
    uint32_t block_id;
    uint32_t model_id;
    uint32_t tab_id;
} MarrowMcntItemDef;

bool     marrow_clot_verify_header(const uint8_t *raw, size_t len);
bool     marrow_clot_section_span(const uint8_t *raw, size_t len, uint32_t sect_idx, MarrowClotSectionSpan *out);
bool     marrow_clot_find_bin_subtable(const uint8_t *raw, size_t len, uint32_t fourcc, const uint8_t **out_ptr, size_t *out_len);
bool     marrow_mmet_decode(const uint8_t *raw, size_t len, MarrowMmetMeta *out);
bool     marrow_mhs1_encode(const MarrowMhs1Handshake *hs, uint8_t out_24[MARROW_MHS1_BYTES]);
bool     marrow_mhs1_decode(const uint8_t *raw, size_t len, MarrowMhs1Handshake *out);
bool     marrow_mc_code_is_bedrock(uint32_t mc_code);
uint32_t marrow_pack_bedrock_mc_code(uint32_t major, uint32_t minor, uint32_t patch);
size_t   marrow_format_mc_code(uint32_t mc_code, char *out_buf, size_t out_cap);
/* Returns 0 if compatible, negative code on edition/version mismatch. */
int32_t  marrow_check_world_edition_compat(uint32_t host_mc_code, uint32_t world_mc_code);
bool     marrow_mcnt_parse(const uint8_t *raw, size_t len, MarrowMcntView *out);
bool     marrow_mcnt_read_block(const MarrowMcntView *view, uint32_t idx, MarrowMcntBlockDef *out);
bool     marrow_mcnt_read_item(const MarrowMcntView *view, uint32_t idx, MarrowMcntItemDef *out);

/* ---------------------------------------------------------------------------
 * MRHI v1 stream & CMD_MRHI_RESOURCE parser
 * --------------------------------------------------------------------------- */

#define MARROW_MRHI_MAGIC 0x4948524Du
#define MARROW_MRHI_VERSION 1u
#define MARROW_MRHI_HEADER_BYTES 16u
#define MARROW_MRHI_RECORD_HEADER_BYTES 8u
#define MARROW_MRHI_ARENA_SLABS 3u
#define MARROW_MRHI_ARENA_HEADER_BYTES 64u
#define MARROW_MRHI_ARENA_DESC_BYTES 16u
#define MARROW_MRHI_SUBMIT_FLAG_COPY_SCENE_COLOR 1u
#define MARROW_MRHI_SUBMIT_FLAG_POST_GUI 2u
#define MARROW_MRHI_SUBMIT_FLAG_ARENA 4u

#define MARROW_MRHI_OP_WRITE_BUFFER 1u
#define MARROW_MRHI_OP_COPY_BUFFER 2u
#define MARROW_MRHI_OP_BEGIN_PASS 3u
#define MARROW_MRHI_OP_NEXT_SUBPASS 4u
#define MARROW_MRHI_OP_END_PASS 5u
#define MARROW_MRHI_OP_SET_PIPELINE 6u
#define MARROW_MRHI_OP_SET_UNIFORM_BUFFER 7u
#define MARROW_MRHI_OP_SET_UNIFORM_TEXTURE 8u
#define MARROW_MRHI_OP_PUSH_CONSTANTS 9u
#define MARROW_MRHI_OP_SET_VIEWPORT 10u
#define MARROW_MRHI_OP_ENABLE_SCISSOR 11u
#define MARROW_MRHI_OP_DISABLE_SCISSOR 12u
#define MARROW_MRHI_OP_SET_VERTEX_BUFFER 13u
#define MARROW_MRHI_OP_SET_INDEX_BUFFER 14u
#define MARROW_MRHI_OP_DRAW 15u
#define MARROW_MRHI_OP_DRAW_INDEXED 16u
#define MARROW_MRHI_OP_DRAW_INDIRECT 17u
#define MARROW_MRHI_OP_DRAW_INDEXED_INDIRECT 18u
#define MARROW_MRHI_OP_SUBMIT 19u

typedef struct MarrowMrhiArena {
    uint8_t *base;
    size_t   total_bytes;
    size_t   slab_bytes;
} MarrowMrhiArena;

typedef struct MarrowMrhiColorAttachment {
    uint64_t view;
    uint8_t  load_op;
    uint8_t  store_op;
    float    clear_rgba[4];
} MarrowMrhiColorAttachment;

typedef struct MarrowMrhiRenderPassDesc {
    uint32_t x;
    uint32_t y;
    uint32_t width;
    uint32_t height;
    uint64_t depth_view;
    uint8_t  depth_load;
    uint8_t  depth_store;
    uint8_t  clear_stencil;
    double   clear_depth;
    uint8_t  color_count;
    MarrowMrhiColorAttachment colors[8];
} MarrowMrhiRenderPassDesc;

typedef struct MarrowMrhiCallbacks {
    void *user;
    int32_t (*write_buffer)(void *user, uint64_t buf, uint64_t off, uint64_t len, const uint8_t *data, size_t data_len);
    int32_t (*copy_buffer)(void *user, uint64_t src_buf, uint64_t src_off, uint64_t dst_buf, uint64_t dst_off, uint64_t len);
    int32_t (*begin_pass)(void *user, const MarrowMrhiRenderPassDesc *desc);
    int32_t (*next_subpass)(void *user);
    int32_t (*end_pass)(void *user);
    int32_t (*set_pipeline)(void *user, uint64_t pipeline);
    int32_t (*set_uniform_buffer)(void *user, uint32_t slot, uint64_t buf, uint64_t off, uint64_t len);
    int32_t (*set_uniform_texture)(void *user, uint32_t slot, uint64_t view_h, uint64_t sampler);
    int32_t (*push_constants)(void *user, const uint8_t *data, size_t len);
    int32_t (*set_viewport)(void *user, int32_t x, int32_t y, uint32_t w, uint32_t h);
    int32_t (*enable_scissor)(void *user, int32_t x, int32_t y, uint32_t w, uint32_t h);
    int32_t (*disable_scissor)(void *user);
    int32_t (*set_vertex_buffer)(void *user, uint32_t slot, uint64_t buf, uint64_t off, uint64_t len);
    int32_t (*set_index_buffer)(void *user, uint64_t buf, uint32_t index_type);
    int32_t (*draw)(void *user, uint32_t vertex_count, uint32_t instance_count, uint32_t first_vertex, uint32_t first_instance);
    int32_t (*draw_indexed)(void *user, uint32_t index_count, uint32_t instance_count, uint32_t first_index, int32_t vertex_offset, uint32_t first_instance);
    int32_t (*draw_indirect)(void *user, uint64_t buf, uint64_t off, uint64_t len, uint32_t draw_count);
    int32_t (*draw_indexed_indirect)(void *user, uint64_t buf, uint64_t off, uint64_t len, uint32_t draw_count);
    int32_t (*submit)(void *user);
} MarrowMrhiCallbacks;

typedef struct MarrowMrhiResourceRecord {
    uint32_t sub_op;
    const uint8_t *payload;
    size_t         payload_len;
} MarrowMrhiResourceRecord;

bool    marrow_mrhi_arena_init(MarrowMrhiArena *arena, void *mem, size_t total_bytes);
bool    marrow_mrhi_arena_resolve(
    const MarrowMrhiArena *arena,
    const uint8_t desc_16[MARROW_MRHI_ARENA_DESC_BYTES],
    const uint8_t **out_ptr,
    size_t *out_len,
    uint32_t *out_slot
);
void    marrow_mrhi_arena_mark_drained(MarrowMrhiArena *arena, uint32_t slot, uint64_t drained_count);
/* Returns >= 0 number of replayed commands on success, negative error code on failure. */
int32_t marrow_mrhi_replay_stream(const uint8_t *stream, size_t stream_len, const MarrowMrhiCallbacks *cb);
bool    marrow_mrhi_parse_resource(const uint8_t *rec, size_t rec_len, MarrowMrhiResourceRecord *out);

/* ---------------------------------------------------------------------------
 * Synchronous HostQuery (1..37) & HostSyncCall (1..413) Router
 * --------------------------------------------------------------------------- */

#define MARROW_SYNC_MAX_BUFFER_BYTES (16u * 1024u * 1024u)
#define MARROW_HQ_MAX_OPCODE 64u
#define MARROW_SYNC_MAX_OPCODE 512u

typedef int64_t (*marrow_hq_handler_fn)(void *user, const uint8_t *in_ptr, int32_t in_len, uint8_t *out_ptr, int32_t out_cap);
typedef int32_t (*marrow_sync_handler_fn)(void *user, const uint8_t *in_ptr, uint32_t in_len, uint8_t *out_ptr, uint32_t out_cap);
typedef bool    (*marrow_reentrancy_check_fn)(void *user);

typedef struct MarrowSyncRouter {
    void *default_user;
    marrow_reentrancy_check_fn is_reentrant;
    marrow_hq_handler_fn       hq_handlers[MARROW_HQ_MAX_OPCODE];
    void                      *hq_users[MARROW_HQ_MAX_OPCODE];
    marrow_sync_handler_fn     sync_handlers[MARROW_SYNC_MAX_OPCODE];
    void                      *sync_users[MARROW_SYNC_MAX_OPCODE];
} MarrowSyncRouter;

void    marrow_sync_router_init(MarrowSyncRouter *router, void *default_user, marrow_reentrancy_check_fn is_reentrant);
bool    marrow_sync_router_set_hq(MarrowSyncRouter *router, int32_t op, marrow_hq_handler_fn fn, void *user);
bool    marrow_sync_router_set_sync(MarrowSyncRouter *router, uint32_t op, marrow_sync_handler_fn fn, void *user);
int64_t marrow_sync_router_dispatch_hq(const MarrowSyncRouter *router, int32_t op, uint64_t in_ptr, int32_t in_len, uint64_t out_ptr, int32_t out_cap);
int32_t marrow_sync_router_dispatch_sync(const MarrowSyncRouter *router, uint32_t op, uint64_t in_ptr, uint32_t in_len, uint64_t out_ptr, uint32_t out_cap);

/* Global active router binding for C-ABI upcall entrypoints */
void    marrow_sync_router_bind_global(const MarrowSyncRouter *router);
int64_t marrow_sync_router_global_hq_trampoline(int32_t op, uint64_t in_ptr, int32_t in_len, uint64_t out_ptr, int32_t out_cap);
int32_t marrow_sync_router_global_sync_trampoline(uint32_t op, uint64_t in_ptr, uint32_t in_len, uint64_t out_ptr, uint32_t out_cap);

/* ---------------------------------------------------------------------------
 * Loopback agent control.json discovery & state helper
 * --------------------------------------------------------------------------- */

typedef struct MarrowAgentControlInfo {
    uint32_t protocol_version;
    uint32_t port;
    uint64_t pid;
    char     host[64];
    char     token[128];
} MarrowAgentControlInfo;

bool   marrow_agent_is_loopback_host(const char *host);
bool   marrow_agent_parse_control_json(const char *json, size_t json_len, MarrowAgentControlInfo *out);
bool   marrow_agent_write_control_json(const char *path, const MarrowAgentControlInfo *info);
bool   marrow_agent_read_control_json(const char *path, MarrowAgentControlInfo *out);
size_t marrow_agent_build_auth_get_request(const MarrowAgentControlInfo *info, const char *target_path, char *out_buf, size_t out_cap);

#ifdef __cplusplus
} /* extern "C" */
#endif

#endif /* MARROW_HOST_CORE_H */
