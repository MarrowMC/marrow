/* Marrow C11 MRHI v1 stream validator/replayer, 3-frame arena resolver,
 * and CMD_MRHI_RESOURCE parser matching packages/engine/rhi/cmd_buf.blood.
 */

#include "marrow_host_core.h"

#include <stdatomic.h>
#include <string.h>

static inline uint64_t mrhi_align8(uint64_t n) {
    return (n + 7ULL) & (~7ULL);
}

static inline float mrhi_bits_f32(uint32_t bits) {
    float v = 0.0f;
    memcpy(&v, &bits, sizeof(v));
    return v;
}

static inline double mrhi_bits_f64(uint64_t bits) {
    double v = 0.0;
    memcpy(&v, &bits, sizeof(v));
    return v;
}

bool marrow_mrhi_arena_init(MarrowMrhiArena *arena, void *mem, size_t total_bytes) {
    if (arena == NULL || mem == NULL) {
        return false;
    }
    if (((uintptr_t)mem & 7u) != 0u || total_bytes <= (size_t)MARROW_MRHI_ARENA_HEADER_BYTES) {
        return false;
    }
    size_t slab = ((total_bytes - (size_t)MARROW_MRHI_ARENA_HEADER_BYTES) / (size_t)MARROW_MRHI_ARENA_SLABS) & (~(size_t)7u);
    if (slab < 262144u) {
        return false;
    }
    memset(mem, 0, (size_t)MARROW_MRHI_ARENA_HEADER_BYTES);
    arena->base = (uint8_t *)mem;
    arena->total_bytes = total_bytes;
    arena->slab_bytes = slab;
    return true;
}

bool marrow_mrhi_arena_resolve(
    const MarrowMrhiArena *arena,
    const uint8_t desc_16[MARROW_MRHI_ARENA_DESC_BYTES],
    const uint8_t **out_ptr,
    size_t *out_len,
    uint32_t *out_slot
) {
    if (arena == NULL || arena->base == NULL || desc_16 == NULL || out_ptr == NULL || out_len == NULL) {
        return false;
    }
    uint32_t slot = marrow_load_u32_le(desc_16 + 0u);
    uint32_t off  = marrow_load_u32_le(desc_16 + 4u);
    uint32_t len  = marrow_load_u32_le(desc_16 + 8u);
    uint32_t rsv  = marrow_load_u32_le(desc_16 + 12u);
    if (slot >= MARROW_MRHI_ARENA_SLABS || rsv != 0u || len == 0u) {
        return false;
    }
    if ((size_t)off > arena->slab_bytes || (size_t)len > arena->slab_bytes - (size_t)off) {
        return false;
    }
    *out_ptr = arena->base + MARROW_MRHI_ARENA_HEADER_BYTES + (size_t)slot * arena->slab_bytes + (size_t)off;
    *out_len = (size_t)len;
    if (out_slot != NULL) {
        *out_slot = slot;
    }
    return true;
}

void marrow_mrhi_arena_mark_drained(MarrowMrhiArena *arena, uint32_t slot, uint64_t drained_count) {
    if (arena == NULL || arena->base == NULL || slot >= MARROW_MRHI_ARENA_SLABS) {
        return;
    }
    _Atomic uint64_t *p = (_Atomic uint64_t *)(void *)(arena->base + (size_t)slot * 8u);
    atomic_store_explicit(p, drained_count, memory_order_release);
}

int32_t marrow_mrhi_replay_stream(const uint8_t *stream, size_t stream_len, const MarrowMrhiCallbacks *cb) {
    if (stream == NULL || stream_len < MARROW_MRHI_HEADER_BYTES) {
        return -1;
    }
    if (marrow_load_u32_le(stream + 0u) != MARROW_MRHI_MAGIC) {
        return -2;
    }
    if (marrow_load_u16_le(stream + 4u) != MARROW_MRHI_VERSION) {
        return -3;
    }
    if (marrow_load_u16_le(stream + 6u) != 0u) {
        return -4;
    }
    uint32_t want_count = marrow_load_u32_le(stream + 8u);
    uint32_t total = marrow_load_u32_le(stream + 12u);
    if (total < MARROW_MRHI_HEADER_BYTES || (size_t)total > stream_len || (total & 7u) != 0u) {
        return -5;
    }

    void *user = cb != NULL ? cb->user : NULL;
    size_t cur = MARROW_MRHI_HEADER_BYTES;
    uint32_t seen = 0u;

    while (cur < (size_t)total) {
        if ((size_t)total - cur < MARROW_MRHI_RECORD_HEADER_BYTES) {
            return -6;
        }
        uint16_t op = marrow_load_u16_le(stream + cur + 0u);
        uint16_t fl = marrow_load_u16_le(stream + cur + 2u);
        if (fl != 0u) {
            return -7;
        }
        uint32_t plen = marrow_load_u32_le(stream + cur + 4u);
        uint64_t padded = mrhi_align8((uint64_t)plen);
        size_t p = cur + MARROW_MRHI_RECORD_HEADER_BYTES;
        if (padded > (uint64_t)((size_t)total - p) || seen >= want_count) {
            return -8;
        }
        const uint8_t *pay = stream + p;
        int32_t rc = 0;

        switch (op) {
        case MARROW_MRHI_OP_WRITE_BUFFER:
            if (plen < 24u) return -9;
            if (cb != NULL && cb->write_buffer != NULL) {
                rc = cb->write_buffer(
                    user,
                    marrow_load_u64_le(pay + 0u),
                    marrow_load_u64_le(pay + 8u),
                    marrow_load_u64_le(pay + 16u),
                    pay + 24u,
                    (size_t)(plen - 24u)
                );
            }
            break;
        case MARROW_MRHI_OP_COPY_BUFFER:
            if (plen != 40u) return -9;
            if (cb != NULL && cb->copy_buffer != NULL) {
                rc = cb->copy_buffer(
                    user,
                    marrow_load_u64_le(pay + 0u),
                    marrow_load_u64_le(pay + 8u),
                    marrow_load_u64_le(pay + 16u),
                    marrow_load_u64_le(pay + 24u),
                    marrow_load_u64_le(pay + 32u)
                );
            }
            break;
        case MARROW_MRHI_OP_BEGIN_PASS: {
            if (plen < 40u) return -9;
            uint8_t cc = pay[27u];
            if (cc > 8u || plen != (uint32_t)(40u + (uint32_t)cc * 32u)) return -9;
            uint8_t dl = pay[24u];
            uint8_t ds = pay[25u];
            if (dl > 2u || ds > 1u) return -10;
            MarrowMrhiRenderPassDesc desc;
            memset(&desc, 0, sizeof(desc));
            desc.x = marrow_load_u32_le(pay + 0u);
            desc.y = marrow_load_u32_le(pay + 4u);
            desc.width = marrow_load_u32_le(pay + 8u);
            desc.height = marrow_load_u32_le(pay + 12u);
            desc.depth_view = marrow_load_u64_le(pay + 16u);
            desc.depth_load = dl;
            desc.depth_store = ds;
            desc.clear_stencil = pay[26u];
            desc.clear_depth = mrhi_bits_f64(marrow_load_u64_le(pay + 32u));
            desc.color_count = cc;
            for (uint8_t ci = 0u; ci < cc; ++ci) {
                const uint8_t *co = pay + 40u + (size_t)ci * 32u;
                uint8_t cl = co[8u];
                uint8_t cs = co[9u];
                if (cl > 2u || cs > 1u) return -10;
                desc.colors[ci].view = marrow_load_u64_le(co + 0u);
                desc.colors[ci].load_op = cl;
                desc.colors[ci].store_op = cs;
                desc.colors[ci].clear_rgba[0] = mrhi_bits_f32(marrow_load_u32_le(co + 16u));
                desc.colors[ci].clear_rgba[1] = mrhi_bits_f32(marrow_load_u32_le(co + 20u));
                desc.colors[ci].clear_rgba[2] = mrhi_bits_f32(marrow_load_u32_le(co + 24u));
                desc.colors[ci].clear_rgba[3] = mrhi_bits_f32(marrow_load_u32_le(co + 28u));
            }
            if (cb != NULL && cb->begin_pass != NULL) {
                rc = cb->begin_pass(user, &desc);
            }
            break;
        }
        case MARROW_MRHI_OP_NEXT_SUBPASS:
            if (plen != 0u) return -9;
            if (cb != NULL && cb->next_subpass != NULL) rc = cb->next_subpass(user);
            break;
        case MARROW_MRHI_OP_END_PASS:
            if (plen != 0u) return -9;
            if (cb != NULL && cb->end_pass != NULL) rc = cb->end_pass(user);
            break;
        case MARROW_MRHI_OP_SET_PIPELINE:
            if (plen != 8u) return -9;
            if (cb != NULL && cb->set_pipeline != NULL) rc = cb->set_pipeline(user, marrow_load_u64_le(pay));
            break;
        case MARROW_MRHI_OP_SET_UNIFORM_BUFFER:
            if (plen != 32u) return -9;
            if (cb != NULL && cb->set_uniform_buffer != NULL) {
                rc = cb->set_uniform_buffer(
                    user,
                    marrow_load_u32_le(pay + 0u),
                    marrow_load_u64_le(pay + 8u),
                    marrow_load_u64_le(pay + 16u),
                    marrow_load_u64_le(pay + 24u)
                );
            }
            break;
        case MARROW_MRHI_OP_SET_UNIFORM_TEXTURE:
            if (plen != 24u) return -9;
            if (cb != NULL && cb->set_uniform_texture != NULL) {
                rc = cb->set_uniform_texture(
                    user,
                    marrow_load_u32_le(pay + 0u),
                    marrow_load_u64_le(pay + 8u),
                    marrow_load_u64_le(pay + 16u)
                );
            }
            break;
        case MARROW_MRHI_OP_PUSH_CONSTANTS:
            if (plen > 128u || (plen & 3u) != 0u) return -9;
            if (cb != NULL && cb->push_constants != NULL) rc = cb->push_constants(user, pay, (size_t)plen);
            break;
        case MARROW_MRHI_OP_SET_VIEWPORT:
            if (plen != 16u) return -9;
            if (cb != NULL && cb->set_viewport != NULL) {
                rc = cb->set_viewport(
                    user,
                    marrow_load_i32_le(pay + 0u),
                    marrow_load_i32_le(pay + 4u),
                    marrow_load_u32_le(pay + 8u),
                    marrow_load_u32_le(pay + 12u)
                );
            }
            break;
        case MARROW_MRHI_OP_ENABLE_SCISSOR:
            if (plen != 16u) return -9;
            if (cb != NULL && cb->enable_scissor != NULL) {
                rc = cb->enable_scissor(
                    user,
                    marrow_load_i32_le(pay + 0u),
                    marrow_load_i32_le(pay + 4u),
                    marrow_load_u32_le(pay + 8u),
                    marrow_load_u32_le(pay + 12u)
                );
            }
            break;
        case MARROW_MRHI_OP_DISABLE_SCISSOR:
            if (plen != 0u) return -9;
            if (cb != NULL && cb->disable_scissor != NULL) rc = cb->disable_scissor(user);
            break;
        case MARROW_MRHI_OP_SET_VERTEX_BUFFER:
            if (plen != 32u) return -9;
            if (cb != NULL && cb->set_vertex_buffer != NULL) {
                rc = cb->set_vertex_buffer(
                    user,
                    marrow_load_u32_le(pay + 0u),
                    marrow_load_u64_le(pay + 8u),
                    marrow_load_u64_le(pay + 16u),
                    marrow_load_u64_le(pay + 24u)
                );
            }
            break;
        case MARROW_MRHI_OP_SET_INDEX_BUFFER: {
            if (plen != 16u) return -9;
            uint32_t ity = marrow_load_u32_le(pay + 8u);
            if (ity > 1u) return -10;
            if (cb != NULL && cb->set_index_buffer != NULL) {
                rc = cb->set_index_buffer(user, marrow_load_u64_le(pay + 0u), ity);
            }
            break;
        }
        case MARROW_MRHI_OP_DRAW:
            if (plen != 16u) return -9;
            if (cb != NULL && cb->draw != NULL) {
                rc = cb->draw(
                    user,
                    marrow_load_u32_le(pay + 0u),
                    marrow_load_u32_le(pay + 4u),
                    marrow_load_u32_le(pay + 8u),
                    marrow_load_u32_le(pay + 12u)
                );
            }
            break;
        case MARROW_MRHI_OP_DRAW_INDEXED:
            if (plen != 24u) return -9;
            if (cb != NULL && cb->draw_indexed != NULL) {
                rc = cb->draw_indexed(
                    user,
                    marrow_load_u32_le(pay + 0u),
                    marrow_load_u32_le(pay + 4u),
                    marrow_load_u32_le(pay + 8u),
                    marrow_load_i32_le(pay + 12u),
                    marrow_load_u32_le(pay + 16u)
                );
            }
            break;
        case MARROW_MRHI_OP_DRAW_INDIRECT:
            if (plen != 32u) return -9;
            if (cb != NULL && cb->draw_indirect != NULL) {
                rc = cb->draw_indirect(
                    user,
                    marrow_load_u64_le(pay + 0u),
                    marrow_load_u64_le(pay + 8u),
                    marrow_load_u64_le(pay + 16u),
                    marrow_load_u32_le(pay + 24u)
                );
            }
            break;
        case MARROW_MRHI_OP_DRAW_INDEXED_INDIRECT:
            if (plen != 32u) return -9;
            if (cb != NULL && cb->draw_indexed_indirect != NULL) {
                rc = cb->draw_indexed_indirect(
                    user,
                    marrow_load_u64_le(pay + 0u),
                    marrow_load_u64_le(pay + 8u),
                    marrow_load_u64_le(pay + 16u),
                    marrow_load_u32_le(pay + 24u)
                );
            }
            break;
        case MARROW_MRHI_OP_SUBMIT:
            if (plen != 0u) return -9;
            if (cb != NULL && cb->submit != NULL) rc = cb->submit(user);
            break;
        default:
            return -11;
        }

        if (rc != 0) {
            return rc < 0 ? rc : -12;
        }
        seen += 1u;
        cur = p + (size_t)padded;
    }

    if (seen != want_count) {
        return -13;
    }
    return (int32_t)seen;
}

bool marrow_mrhi_parse_resource(const uint8_t *rec, size_t rec_len, MarrowMrhiResourceRecord *out) {
    if (rec == NULL || out == NULL || rec_len < 4u) {
        return false;
    }
    out->sub_op = marrow_load_u32_le(rec + 0u);
    out->payload = rec + 4u;
    out->payload_len = rec_len - 4u;
    return out->sub_op > 0u;
}
