/* Marrow C11 ChunkIngestRing SPSC encoder and round-trip decoder.
 * Matches ChunkIngestBridge.java and packages/engine/chunk/ingest.blood byte-for-byte,
 * supporting both legacy u16 op_modes (0..3) and u32 op_modes (4..6, up to 24 KiB).
 */

#include "marrow_host_core.h"

#include <stdatomic.h>
#include <string.h>

static inline _Atomic uint64_t *ci_u64_ptr(uint8_t *base, size_t off) {
    return (_Atomic uint64_t *)(void *)(base + off);
}

static inline const _Atomic uint64_t *ci_u64_cptr(const uint8_t *base, size_t off) {
    return (const _Atomic uint64_t *)(const void *)(base + off);
}

static inline uint32_t ci_align8(uint32_t n) {
    return (n + 7u) & (~7u);
}

static bool ci_expected_long_count(uint8_t bpe, uint16_t long_count) {
    if (bpe == 0u || bpe > 32u) {
        return false;
    }
    uint32_t vals_per_long = 64u / (uint32_t)bpe;
    if (vals_per_long == 0u) {
        return false;
    }
    uint32_t expected = (MARROW_INGEST_SECTION_VOLUME + vals_per_long - 1u) / vals_per_long;
    return (uint32_t)long_count == expected && expected <= MARROW_INGEST_MAX_LONG_COUNT;
}

uint32_t marrow_chunk_ingest_calc_record_bytes(const MarrowChunkIngestSection *sec) {
    if (sec == NULL) {
        return 0u;
    }
    uint32_t body = 0u;
    if (sec->op_mode == MARROW_INGEST_OP_UNLOAD_COLUMN || sec->op_mode == MARROW_INGEST_OP_UNLOAD_SECTION) {
        return MARROW_INGEST_HEADER_BYTES;
    } else if (sec->op_mode == MARROW_INGEST_OP_UNIFORM) {
        if (sec->palette_len != 1u || sec->long_count != 0u || sec->bpe != 0u) {
            return 0u;
        }
        body = ci_align8(2u);
    } else if (sec->op_mode == MARROW_INGEST_OP_UNIFORM_U32) {
        if (sec->palette_len != 1u || sec->long_count != 0u || sec->bpe != 0u) {
            return 0u;
        }
        body = ci_align8(4u);
    } else if (sec->op_mode == MARROW_INGEST_OP_INDIRECT_PALETTED) {
        if (sec->palette_len == 0u || sec->palette_len > 256u || sec->bpe == 0u || sec->bpe > 8u) {
            return 0u;
        }
        if (!ci_expected_long_count(sec->bpe, sec->long_count)) {
            return 0u;
        }
        body = ci_align8((uint32_t)sec->palette_len * 2u) + (uint32_t)sec->long_count * 8u;
    } else if (sec->op_mode == MARROW_INGEST_OP_INDIRECT_U32) {
        if (sec->palette_len == 0u || sec->palette_len > 256u || sec->bpe == 0u || sec->bpe > 8u) {
            return 0u;
        }
        if (!ci_expected_long_count(sec->bpe, sec->long_count)) {
            return 0u;
        }
        body = ci_align8((uint32_t)sec->palette_len * 4u) + (uint32_t)sec->long_count * 8u;
    } else if (sec->op_mode == MARROW_INGEST_OP_DIRECT_GLOBAL) {
        if (sec->palette_len != 0u || sec->bpe < 9u || sec->bpe > 32u) {
            return 0u;
        }
        if (!ci_expected_long_count(sec->bpe, sec->long_count)) {
            return 0u;
        }
        body = (uint32_t)sec->long_count * 8u;
    } else {
        return 0u;
    }

    uint32_t extra = 0u;
    if ((sec->flags & MARROW_INGEST_FLAG_HAS_SKY_ARRAY) != 0u) {
        extra += MARROW_INGEST_LIGHT_BYTES;
    }
    if ((sec->flags & MARROW_INGEST_FLAG_HAS_BLOCK_ARRAY) != 0u) {
        extra += MARROW_INGEST_LIGHT_BYTES;
    }
    if ((sec->flags & MARROW_INGEST_FLAG_HAS_BIOMES_64) != 0u) {
        extra += MARROW_INGEST_BIOME_BYTES;
    }
    uint32_t total = MARROW_INGEST_HEADER_BYTES + body + extra;
    if ((total & 7u) != 0u || total > MARROW_INGEST_MAX_REC_BYTES) {
        return 0u;
    }
    return total;
}

bool marrow_chunk_ingest_push(MarrowDualRing *ring, const MarrowChunkIngestSection *sec) {
    if (ring == NULL || ring->base == NULL || sec == NULL) {
        return false;
    }
    uint32_t total = marrow_chunk_ingest_calc_record_bytes(sec);
    if (total == 0u || (uint64_t)total > ring->capacity) {
        return false;
    }
    bool is_u16_pal = (sec->op_mode == MARROW_INGEST_OP_UNIFORM || sec->op_mode == MARROW_INGEST_OP_INDIRECT_PALETTED);
    bool is_u32_pal = (sec->op_mode == MARROW_INGEST_OP_UNIFORM_U32 || sec->op_mode == MARROW_INGEST_OP_INDIRECT_U32);
    if (is_u16_pal && sec->palette_u16 == NULL) {
        return false;
    }
    if (is_u32_pal && sec->palette_u32 == NULL) {
        return false;
    }
    if (sec->long_count > 0u && sec->longs == NULL) {
        return false;
    }
    if ((sec->flags & MARROW_INGEST_FLAG_HAS_SKY_ARRAY) != 0u && sec->sky_light == NULL) {
        return false;
    }
    if ((sec->flags & MARROW_INGEST_FLAG_HAS_BLOCK_ARRAY) != 0u && sec->block_light == NULL) {
        return false;
    }
    if ((sec->flags & MARROW_INGEST_FLAG_HAS_BIOMES_64) != 0u && sec->biomes == NULL) {
        return false;
    }

    uint64_t head = atomic_load_explicit(ci_u64_cptr(ring->base, (size_t)MARROW_RING_OFF_HEAD), memory_order_relaxed);
    uint64_t tail = atomic_load_explicit(ci_u64_cptr(ring->base, (size_t)MARROW_RING_OFF_TAIL), memory_order_acquire);
    uint64_t used = head - tail;
    if (used > ring->capacity || (head & 7ULL) != 0ULL) {
        return false;
    }
    uint64_t free_bytes = ring->capacity - used;
    uint64_t pos = head & ring->mask;
    uint64_t tail_rem = ring->capacity - pos;
    bool wrap = ((uint64_t)total > tail_rem);
    uint64_t advance = wrap ? (tail_rem + (uint64_t)total) : (uint64_t)total;
    if (advance > free_bytes) {
        uint64_t d = atomic_load_explicit(ci_u64_cptr(ring->base, (size_t)MARROW_RING_OFF_DROPPED), memory_order_relaxed);
        atomic_store_explicit(ci_u64_ptr(ring->base, (size_t)MARROW_RING_OFF_DROPPED), d + 1ULL, memory_order_release);
        return false;
    }

    uint8_t *data = ring->base + MARROW_RING_HEADER_BYTES;
    if (wrap) {
        marrow_store_u32_le(data + pos, MARROW_INGEST_WRAP_MARKER);
        pos = 0ULL;
    }

    uint8_t *rec = data + pos;
    marrow_store_u32_le(rec + 0x00u, total);
    rec[0x04u] = sec->op_mode;
    rec[0x05u] = sec->bpe;
    marrow_store_u16_le(rec + 0x06u, sec->flags);
    marrow_store_i32_le(rec + 0x08u, sec->dim);
    marrow_store_i32_le(rec + 0x0Cu, sec->sx);
    marrow_store_i32_le(rec + 0x10u, sec->sy);
    marrow_store_i32_le(rec + 0x14u, sec->sz);
    marrow_store_u16_le(rec + 0x18u, sec->palette_len);
    marrow_store_u16_le(rec + 0x1Au, sec->long_count);
    marrow_store_u32_le(rec + 0x1Cu, sec->generation);

    size_t cur = MARROW_INGEST_HEADER_BYTES;
    if (is_u16_pal) {
        uint32_t raw_pal = (uint32_t)sec->palette_len * 2u;
        uint32_t pad_pal = ci_align8(raw_pal);
        for (uint16_t i = 0u; i < sec->palette_len; ++i) {
            marrow_store_u16_le(rec + cur + (size_t)i * 2u, sec->palette_u16[i]);
        }
        if (pad_pal > raw_pal) {
            memset(rec + cur + raw_pal, 0, (size_t)(pad_pal - raw_pal));
        }
        cur += pad_pal;
    } else if (is_u32_pal) {
        uint32_t raw_pal = (uint32_t)sec->palette_len * 4u;
        uint32_t pad_pal = ci_align8(raw_pal);
        for (uint16_t i = 0u; i < sec->palette_len; ++i) {
            marrow_store_u32_le(rec + cur + (size_t)i * 4u, sec->palette_u32[i]);
        }
        if (pad_pal > raw_pal) {
            memset(rec + cur + raw_pal, 0, (size_t)(pad_pal - raw_pal));
        }
        cur += pad_pal;
    }

    for (uint16_t i = 0u; i < sec->long_count; ++i) {
        marrow_store_u64_le(rec + cur + (size_t)i * 8u, sec->longs[i]);
    }
    cur += (size_t)sec->long_count * 8u;

    if ((sec->flags & MARROW_INGEST_FLAG_HAS_SKY_ARRAY) != 0u) {
        memcpy(rec + cur, sec->sky_light, MARROW_INGEST_LIGHT_BYTES);
        cur += MARROW_INGEST_LIGHT_BYTES;
    }
    if ((sec->flags & MARROW_INGEST_FLAG_HAS_BLOCK_ARRAY) != 0u) {
        memcpy(rec + cur, sec->block_light, MARROW_INGEST_LIGHT_BYTES);
        cur += MARROW_INGEST_LIGHT_BYTES;
    }
    if ((sec->flags & MARROW_INGEST_FLAG_HAS_BIOMES_64) != 0u) {
        for (uint32_t i = 0u; i < MARROW_INGEST_BIOME_COUNT; ++i) {
            marrow_store_u32_le(rec + cur + (size_t)i * 4u, sec->biomes[i]);
        }
        cur += MARROW_INGEST_BIOME_BYTES;
    }
    if (cur != (size_t)total) {
        return false;
    }

    atomic_store_explicit(ci_u64_ptr(ring->base, (size_t)MARROW_RING_OFF_HEAD), head + advance, memory_order_release);
    return true;
}

bool marrow_chunk_ingest_push_unload(
    MarrowDualRing *ring,
    bool whole_column,
    int32_t dim,
    int32_t sx,
    int32_t sy,
    int32_t sz,
    uint32_t generation
) {
    MarrowChunkIngestSection sec;
    memset(&sec, 0, sizeof(sec));
    sec.op_mode = whole_column ? MARROW_INGEST_OP_UNLOAD_COLUMN : MARROW_INGEST_OP_UNLOAD_SECTION;
    sec.dim = dim;
    sec.sx = sx;
    sec.sy = sy;
    sec.sz = sz;
    sec.generation = generation;
    return marrow_chunk_ingest_push(ring, &sec);
}

int32_t marrow_chunk_ingest_pop(MarrowDualRing *ring, MarrowChunkIngestDecoded *out) {
    if (ring == NULL || ring->base == NULL || out == NULL) {
        return -1;
    }
    uint64_t tail = atomic_load_explicit(ci_u64_cptr(ring->base, (size_t)MARROW_RING_OFF_TAIL), memory_order_relaxed);
    uint64_t head = atomic_load_explicit(ci_u64_cptr(ring->base, (size_t)MARROW_RING_OFF_HEAD), memory_order_acquire);
    uint64_t avail = head - tail;
    if (avail == 0ULL) {
        return 0;
    }
    if (avail > ring->capacity || avail < 4ULL || (tail & 7ULL) != 0ULL) {
        return -1;
    }
    const uint8_t *data = ring->base + MARROW_RING_HEADER_BYTES;
    uint64_t pos = tail & ring->mask;
    uint64_t tail_rem = ring->capacity - pos;
    uint32_t first_word = marrow_load_u32_le(data + pos);
    if (first_word == MARROW_INGEST_WRAP_MARKER) {
        if (avail < tail_rem + (uint64_t)MARROW_INGEST_HEADER_BYTES) {
            return -1;
        }
        tail += tail_rem;
        avail -= tail_rem;
        pos = 0ULL;
        tail_rem = ring->capacity;
        first_word = marrow_load_u32_le(data + pos);
    }
    uint32_t total = first_word;
    if (total < MARROW_INGEST_HEADER_BYTES || total > MARROW_INGEST_MAX_REC_BYTES
        || (total & 7u) != 0u || (uint64_t)total > avail || (uint64_t)total > tail_rem)
    {
        return -1;
    }

    const uint8_t *rec = data + pos;
    memset(out, 0, sizeof(*out));
    out->total_bytes = total;
    out->op_mode = rec[0x04u];
    out->bpe = rec[0x05u];
    out->flags = marrow_load_u16_le(rec + 0x06u);
    out->dim = marrow_load_i32_le(rec + 0x08u);
    out->sx = marrow_load_i32_le(rec + 0x0Cu);
    out->sy = marrow_load_i32_le(rec + 0x10u);
    out->sz = marrow_load_i32_le(rec + 0x14u);
    out->palette_len = marrow_load_u16_le(rec + 0x18u);
    out->long_count = marrow_load_u16_le(rec + 0x1Au);
    out->generation = marrow_load_u32_le(rec + 0x1Cu);

    if (out->palette_len > 256u || out->long_count > MARROW_INGEST_MAX_LONG_COUNT) {
        return -1;
    }

    size_t cur = MARROW_INGEST_HEADER_BYTES;
    bool is_unload = (out->op_mode == MARROW_INGEST_OP_UNLOAD_COLUMN || out->op_mode == MARROW_INGEST_OP_UNLOAD_SECTION);
    if (!is_unload) {
        if (out->op_mode == MARROW_INGEST_OP_UNIFORM || out->op_mode == MARROW_INGEST_OP_INDIRECT_PALETTED) {
            uint32_t pad_pal = ci_align8((uint32_t)out->palette_len * 2u);
            if (cur + pad_pal > total) {
                return -1;
            }
            for (uint16_t i = 0u; i < out->palette_len; ++i) {
                out->palette[i] = (uint32_t)marrow_load_u16_le(rec + cur + (size_t)i * 2u);
            }
            cur += pad_pal;
        } else if (out->op_mode == MARROW_INGEST_OP_UNIFORM_U32 || out->op_mode == MARROW_INGEST_OP_INDIRECT_U32) {
            uint32_t pad_pal = ci_align8((uint32_t)out->palette_len * 4u);
            if (cur + pad_pal > total) {
                return -1;
            }
            for (uint16_t i = 0u; i < out->palette_len; ++i) {
                out->palette[i] = marrow_load_u32_le(rec + cur + (size_t)i * 4u);
            }
            cur += pad_pal;
        }
        size_t long_bytes = (size_t)out->long_count * 8u;
        if (cur + long_bytes > total) {
            return -1;
        }
        for (uint16_t i = 0u; i < out->long_count; ++i) {
            out->longs[i] = marrow_load_u64_le(rec + cur + (size_t)i * 8u);
        }
        cur += long_bytes;

        if ((out->flags & MARROW_INGEST_FLAG_HAS_SKY_ARRAY) != 0u) {
            if (cur + MARROW_INGEST_LIGHT_BYTES > total) {
                return -1;
            }
            memcpy(out->sky_light, rec + cur, MARROW_INGEST_LIGHT_BYTES);
            cur += MARROW_INGEST_LIGHT_BYTES;
        }
        if ((out->flags & MARROW_INGEST_FLAG_HAS_BLOCK_ARRAY) != 0u) {
            if (cur + MARROW_INGEST_LIGHT_BYTES > total) {
                return -1;
            }
            memcpy(out->block_light, rec + cur, MARROW_INGEST_LIGHT_BYTES);
            cur += MARROW_INGEST_LIGHT_BYTES;
        }
        if ((out->flags & MARROW_INGEST_FLAG_HAS_BIOMES_64) != 0u) {
            if (cur + MARROW_INGEST_BIOME_BYTES > total) {
                return -1;
            }
            for (uint32_t i = 0u; i < MARROW_INGEST_BIOME_COUNT; ++i) {
                out->biomes[i] = marrow_load_u32_le(rec + cur + (size_t)i * 4u);
            }
            cur += MARROW_INGEST_BIOME_BYTES;
        }
    }

    if (cur != (size_t)total) {
        return -1;
    }

    atomic_store_explicit(ci_u64_ptr(ring->base, (size_t)MARROW_RING_OFF_TAIL), tail + (uint64_t)total, memory_order_release);
    return 1;
}
