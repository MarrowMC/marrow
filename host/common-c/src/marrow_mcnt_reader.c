/* Marrow C11 .clot reader, MMET decoder, MHS1 handshake codec,
 * VersionPolicy edition-safe checker, and MCNT v1 BlockDef/ItemDef88 reader.
 */

#include "marrow_host_core.h"

#include <stdio.h>
#include <string.h>

static inline float mcnt_bits_f32(uint32_t bits) {
    float v = 0.0f;
    memcpy(&v, &bits, sizeof(v));
    return v;
}

bool marrow_clot_verify_header(const uint8_t *raw, size_t len) {
    if (raw == NULL || len < MARROW_CLOT_HEADER_AND_DIR_BYTES) {
        return false;
    }
    if (memcmp(raw, "CLOTIMG1", 8u) != 0) {
        return false;
    }
    uint32_t ver = marrow_load_u32_le(raw + 8u);
    uint32_t flags = marrow_load_u32_le(raw + 12u);
    uint64_t total = marrow_load_u64_le(raw + 16u);
    uint32_t sect_count = marrow_load_u32_le(raw + 28u);
    if (ver != 1u || flags != 1u) {
        return false;
    }
    if (total < MARROW_CLOT_HEADER_AND_DIR_BYTES || (total & 63ULL) != 0ULL || total > (uint64_t)len) {
        return false;
    }
    if (sect_count < 10u || sect_count > 16u) {
        return false;
    }
    for (uint32_t i = 0u; i < 16u; ++i) {
        size_t base = 64u + (size_t)i * 16u;
        uint32_t off_g = marrow_load_u32_le(raw + base + 0u);
        uint32_t elem_count = marrow_load_u32_le(raw + base + 4u);
        uint64_t byte_len = marrow_load_u64_le(raw + base + 8u);
        if (i >= sect_count) {
            if (off_g != 0u || elem_count != 0u || byte_len != 0ULL) {
                return false;
            }
        } else if (byte_len > 0ULL) {
            uint64_t off = ((uint64_t)off_g) << 6u;
            if (off < MARROW_CLOT_HEADER_AND_DIR_BYTES || off > total || byte_len > total - off) {
                return false;
            }
        }
    }
    return true;
}

bool marrow_clot_section_span(const uint8_t *raw, size_t len, uint32_t sect_idx, MarrowClotSectionSpan *out) {
    if (out == NULL || sect_idx >= 16u || !marrow_clot_verify_header(raw, len)) {
        return false;
    }
    uint32_t sect_count = marrow_load_u32_le(raw + 28u);
    if (sect_idx >= sect_count) {
        return false;
    }
    size_t base = 64u + (size_t)sect_idx * 16u;
    uint64_t off = ((uint64_t)marrow_load_u32_le(raw + base + 0u)) << 6u;
    uint32_t elem = marrow_load_u32_le(raw + base + 4u);
    uint64_t blen = marrow_load_u64_le(raw + base + 8u);
    if (blen == 0ULL) {
        return false;
    }
    out->offset = off;
    out->elem_count = elem;
    out->byte_len = blen;
    return true;
}

bool marrow_clot_find_bin_subtable(
    const uint8_t *raw,
    size_t len,
    uint32_t fourcc,
    const uint8_t **out_ptr,
    size_t *out_len
) {
    if (out_ptr == NULL || out_len == NULL) {
        return false;
    }
    MarrowClotSectionSpan span;
    if (!marrow_clot_section_span(raw, len, MARROW_CLOT_SECT_BIN_TABLES, &span)) {
        return false;
    }
    if (span.byte_len < 16ULL) {
        return false;
    }
    const uint8_t *sec = raw + span.offset;
    uint32_t count = marrow_load_u32_le(sec + 0u);
    uint32_t r1 = marrow_load_u32_le(sec + 4u);
    uint32_t r2 = marrow_load_u32_le(sec + 8u);
    uint32_t r3 = marrow_load_u32_le(sec + 12u);
    if (r1 != 0u || r2 != 0u || r3 != 0u || count == 0u || count > 1024u) {
        return false;
    }
    uint64_t dir_end = 16ULL + (uint64_t)count * 16ULL;
    if (dir_end > span.byte_len) {
        return false;
    }
    for (uint32_t i = 0u; i < count; ++i) {
        const uint8_t *e = sec + 16u + (size_t)i * 16u;
        uint32_t tag = marrow_load_u32_le(e + 0u);
        uint64_t off = (uint64_t)marrow_load_u32_le(e + 4u);
        uint64_t slen = (uint64_t)marrow_load_u32_le(e + 8u);
        uint32_t rsv = marrow_load_u32_le(e + 12u);
        if (rsv != 0u || off < dir_end || off > span.byte_len || slen > span.byte_len - off) {
            return false;
        }
        if (tag == fourcc) {
            *out_ptr = sec + off;
            *out_len = (size_t)slen;
            return true;
        }
    }
    return false;
}

bool marrow_mmet_decode(const uint8_t *raw, size_t len, MarrowMmetMeta *out) {
    if (raw == NULL || out == NULL || len < (size_t)MARROW_MMET_HEADER_BYTES) {
        return false;
    }
    if (marrow_load_u32_le(raw + 0u) != MARROW_FOURCC_MMET) {
        return false;
    }
    if (marrow_load_u32_le(raw + 4u) != MARROW_MMET_FORMAT_VERSION) {
        return false;
    }
    const size_t hdr_bytes = (size_t)MARROW_MMET_HEADER_BYTES;
    uint32_t ver_len = marrow_load_u32_le(raw + 44u);
    if (ver_len > MARROW_MMET_MAX_VER_BYTES || hdr_bytes + (size_t)ver_len > len) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    out->format_version = MARROW_MMET_FORMAT_VERSION;
    out->mc_code = marrow_load_u32_le(raw + 8u);
    out->bmod_abi = marrow_load_u32_le(raw + 12u);
    out->sdk_version = marrow_load_u32_le(raw + 16u);
    out->net_abi = marrow_load_u32_le(raw + 20u);
    out->sdk_schema_hash = marrow_load_u64_le(raw + 24u);
    out->required_pack_hash = marrow_load_u64_le(raw + 32u);
    out->world_data_version = marrow_load_u32_le(raw + 40u);
    if (ver_len > 0u) {
        memcpy(out->marrow_version, raw + hdr_bytes, (size_t)ver_len);
    }
    out->marrow_version[ver_len] = '\0';
    return true;
}

bool marrow_mhs1_encode(const MarrowMhs1Handshake *hs, uint8_t out_24[MARROW_MHS1_BYTES]) {
    if (hs == NULL || out_24 == NULL) {
        return false;
    }
    marrow_store_u32_le(out_24 + 0u, MARROW_MHS1_MAGIC);
    marrow_store_u32_le(out_24 + 4u, hs->net_abi);
    marrow_store_u32_le(out_24 + 8u, hs->mc_code);
    marrow_store_u32_le(out_24 + 12u, hs->bmod_abi);
    marrow_store_u64_le(out_24 + 16u, hs->required_pack_hash);
    return true;
}

bool marrow_mhs1_decode(const uint8_t *raw, size_t len, MarrowMhs1Handshake *out) {
    if (raw == NULL || out == NULL || len != MARROW_MHS1_BYTES) {
        return false;
    }
    if (marrow_load_u32_le(raw + 0u) != MARROW_MHS1_MAGIC) {
        return false;
    }
    out->net_abi = marrow_load_u32_le(raw + 4u);
    out->mc_code = marrow_load_u32_le(raw + 8u);
    out->bmod_abi = marrow_load_u32_le(raw + 12u);
    out->required_pack_hash = marrow_load_u64_le(raw + 16u);
    return true;
}

bool marrow_mc_code_is_bedrock(uint32_t mc_code) {
    return (mc_code & MARROW_MC_EDITION_MASK) == MARROW_MC_EDITION_BEDROCK;
}

uint32_t marrow_pack_bedrock_mc_code(uint32_t major, uint32_t minor, uint32_t patch) {
    if (major > 1023u || minor > 511u || patch > 511u) {
        return 0u;
    }
    return MARROW_MC_EDITION_BEDROCK | (major << 18u) | (minor << 9u) | patch;
}

size_t marrow_format_mc_code(uint32_t mc_code, char *out_buf, size_t out_cap) {
    if (out_buf == NULL || out_cap == 0u) {
        return 0u;
    }
    if (mc_code == 0u) {
        int n = snprintf(out_buf, out_cap, "unknown");
        return (n > 0 && (size_t)n < out_cap) ? (size_t)n : 0u;
    }
    uint32_t major = 0u, minor = 0u, patch = 0u;
    const char *prefix = "";
    if (marrow_mc_code_is_bedrock(mc_code)) {
        prefix = "bedrock:";
        major = (mc_code >> 18u) & 0x3FFu;
        minor = (mc_code >> 9u) & 0x1FFu;
        patch = mc_code & 0x1FFu;
    } else {
        major = mc_code / 10000u;
        minor = (mc_code / 100u) % 100u;
        patch = mc_code % 100u;
    }
    int n = (patch == 0u)
        ? snprintf(out_buf, out_cap, "%s%u.%u", prefix, major, minor)
        : snprintf(out_buf, out_cap, "%s%u.%u.%u", prefix, major, minor, patch);
    return (n > 0 && (size_t)n < out_cap) ? (size_t)n : 0u;
}

int32_t marrow_check_world_edition_compat(uint32_t host_mc_code, uint32_t world_mc_code) {
    if (host_mc_code == 0u || world_mc_code == 0u) {
        return 0;
    }
    if (marrow_mc_code_is_bedrock(host_mc_code) != marrow_mc_code_is_bedrock(world_mc_code)) {
        return -1; /* WORLD_EDITION_MISMATCH */
    }
    if (host_mc_code < world_mc_code) {
        return -2; /* WORLD_DOWNGRADE */
    }
    return 0;
}

bool marrow_mcnt_parse(const uint8_t *raw, size_t len, MarrowMcntView *out) {
    if (raw == NULL || out == NULL || len < MARROW_MCNT_HEADER_AND_DIR_BYTES) {
        return false;
    }
    if (marrow_load_u32_le(raw + 0u) != MARROW_MCNT_MAGIC) {
        return false;
    }
    if (marrow_load_u32_le(raw + 4u) != MARROW_MCNT_VERSION) {
        return false;
    }
    if (marrow_load_u32_le(raw + 12u) != MARROW_MCNT_TABLE_COUNT) {
        return false;
    }
    uint64_t total = marrow_load_u64_le(raw + 16u);
    if (total < MARROW_MCNT_HEADER_AND_DIR_BYTES || total > (uint64_t)len) {
        return false;
    }
    uint32_t pool_off = marrow_load_u32_le(raw + 24u);
    uint32_t pool_len = marrow_load_u32_le(raw + 28u);
    if (pool_len > 0u) {
        if (pool_off < MARROW_MCNT_HEADER_AND_DIR_BYTES || (uint64_t)pool_off > total || (uint64_t)pool_len > total - (uint64_t)pool_off) {
            return false;
        }
    }

    memset(out, 0, sizeof(*out));
    out->data = raw;
    out->len = (size_t)total;
    out->flags = marrow_load_u32_le(raw + 8u);
    out->string_pool_off = pool_off;
    out->string_pool_len = pool_len;

    for (uint32_t i = 0u; i < MARROW_MCNT_TABLE_COUNT; ++i) {
        size_t base = MARROW_MCNT_HEADER_BYTES + (size_t)i * MARROW_MCNT_DIR_ENTRY_BYTES;
        uint32_t off = marrow_load_u32_le(raw + base + 0u);
        uint32_t cnt = marrow_load_u32_le(raw + base + 4u);
        uint32_t strd = marrow_load_u32_le(raw + base + 8u);
        uint32_t ext = marrow_load_u32_le(raw + base + 12u);
        if (cnt > 0u) {
            uint64_t bytes = (uint64_t)cnt * (uint64_t)strd;
            if (off < MARROW_MCNT_HEADER_AND_DIR_BYTES || (uint64_t)off > total || bytes > total - (uint64_t)off) {
                return false;
            }
        }
        out->table_off[i] = off;
        out->table_count[i] = cnt;
        out->table_stride[i] = strd;
        out->table_ext[i] = ext;
    }
    return true;
}

static void mcnt_resolve_string(const MarrowMcntView *view, uint32_t off, uint32_t len, const char **out_ptr, uint32_t *out_len) {
    if (len > 0u && (uint64_t)off <= (uint64_t)view->string_pool_len && (uint64_t)len <= (uint64_t)view->string_pool_len - (uint64_t)off) {
        *out_ptr = (const char *)(view->data + view->string_pool_off + off);
        *out_len = len;
    } else {
        *out_ptr = "";
        *out_len = 0u;
    }
}

bool marrow_mcnt_read_block(const MarrowMcntView *view, uint32_t idx, MarrowMcntBlockDef *out) {
    if (view == NULL || out == NULL || view->data == NULL) {
        return false;
    }
    if (idx >= view->table_count[MARROW_MCNT_TBL_BLOCK] || view->table_stride[MARROW_MCNT_TBL_BLOCK] != MARROW_MCNT_STRIDE_BLOCK) {
        return false;
    }
    const uint8_t *p = view->data + view->table_off[MARROW_MCNT_TBL_BLOCK] + (size_t)idx * MARROW_MCNT_STRIDE_BLOCK;
    memset(out, 0, sizeof(*out));
    out->id_hash = marrow_load_u64_le(p + 0u);
    mcnt_resolve_string(view, marrow_load_u32_le(p + 8u), marrow_load_u32_le(p + 12u), &out->id_ptr, &out->id_len);
    out->hardness = mcnt_bits_f32(marrow_load_u32_le(p + 16u));
    out->blast_res = mcnt_bits_f32(marrow_load_u32_le(p + 20u));
    out->light_level = p[24u];
    out->min_tool_tier = p[25u];
    out->render_layer = p[26u];
    out->tool_kind_mask = marrow_load_u16_le(p + 28u);
    out->state_bits = marrow_load_u16_le(p + 30u);
    out->flags = marrow_load_u32_le(p + 32u);
    out->model_id = marrow_load_u32_le(p + 36u);
    out->loot_table_id = marrow_load_u32_le(p + 40u);
    out->map_color = marrow_load_u32_le(p + 44u);
    return true;
}

bool marrow_mcnt_read_item(const MarrowMcntView *view, uint32_t idx, MarrowMcntItemDef *out) {
    if (view == NULL || out == NULL || view->data == NULL) {
        return false;
    }
    if (idx >= view->table_count[MARROW_MCNT_TBL_ITEM] || view->table_stride[MARROW_MCNT_TBL_ITEM] != MARROW_MCNT_STRIDE_ITEM) {
        return false;
    }
    const uint8_t *p = view->data + view->table_off[MARROW_MCNT_TBL_ITEM] + (size_t)idx * MARROW_MCNT_STRIDE_ITEM;
    memset(out, 0, sizeof(*out));
    out->id_hash = marrow_load_u64_le(p + 0u);
    mcnt_resolve_string(view, marrow_load_u32_le(p + 8u), marrow_load_u32_le(p + 12u), &out->id_ptr, &out->id_len);
    out->max_stack = marrow_load_u16_le(p + 16u);
    out->enchantability = marrow_load_u16_le(p + 18u);
    out->durability = marrow_load_u32_le(p + 20u);
    out->rarity = p[24u];
    out->category = p[25u];
    out->harvest_tier = p[26u];
    out->armor_slot = p[27u];
    out->attack_damage = mcnt_bits_f32(marrow_load_u32_le(p + 28u));
    out->attack_speed = mcnt_bits_f32(marrow_load_u32_le(p + 32u));
    out->mining_speed = mcnt_bits_f32(marrow_load_u32_le(p + 36u));
    out->armor_defense = mcnt_bits_f32(marrow_load_u32_le(p + 40u));
    out->armor_toughness = mcnt_bits_f32(marrow_load_u32_le(p + 44u));
    out->knockback_res = mcnt_bits_f32(marrow_load_u32_le(p + 48u));
    out->nutrition = marrow_load_u16_le(p + 52u);
    out->saturation = mcnt_bits_f32(marrow_load_u32_le(p + 56u));
    out->flags = marrow_load_u32_le(p + 60u);
    out->energy_cap = marrow_load_u64_le(p + 64u);
    out->block_id = marrow_load_u32_le(p + 72u);
    out->model_id = marrow_load_u32_le(p + 76u);
    out->tab_id = marrow_load_u32_le(p + 80u);
    return true;
}
