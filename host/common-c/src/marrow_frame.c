/* Marrow C11 128-byte-aligned 4096 B HostFrame helpers. */

#include "marrow_host_core.h"

#include <string.h>

bool marrow_frame_alloc(MarrowHostFrame *frame) {
    if (frame == NULL) {
        return false;
    }
    void *mem = marrow_alloc_aligned((size_t)MARROW_HOST_FRAME_BYTES, MARROW_HOST_ALIGNMENT);
    if (mem == NULL) {
        return false;
    }
    frame->bytes = (uint8_t *)mem;
    frame->owned = true;
    return true;
}

bool marrow_frame_wrap(MarrowHostFrame *frame, void *aligned_4096) {
    if (frame == NULL || aligned_4096 == NULL || (((uintptr_t)aligned_4096 & (MARROW_HOST_ALIGNMENT - 1u)) != 0u)) {
        return false;
    }
    frame->bytes = (uint8_t *)aligned_4096;
    frame->owned = false;
    return true;
}

void marrow_frame_free(MarrowHostFrame *frame) {
    if (frame == NULL) {
        return;
    }
    if (frame->owned && frame->bytes != NULL) {
        marrow_free_aligned(frame->bytes);
    }
    frame->bytes = NULL;
    frame->owned = false;
}

void marrow_frame_init(
    MarrowHostFrame *frame,
    uint32_t mc_version_id,
    uint32_t host_flags,
    uint64_t host_caps_mask
) {
    if (frame == NULL || frame->bytes == NULL) {
        return;
    }
    memset(frame->bytes, 0, (size_t)MARROW_HOST_FRAME_BYTES);
    marrow_store_u32_le(frame->bytes + MARROW_HF_MAGIC, MARROW_FRAME_MAGIC);
    marrow_store_u32_le(frame->bytes + MARROW_HF_ABI_VERSION, MARROW_ABI_VERSION);
    marrow_store_u32_le(frame->bytes + MARROW_HF_MC_VERSION_ID, mc_version_id);
    marrow_store_u32_le(frame->bytes + MARROW_HF_HOST_FLAGS, host_flags);
    marrow_store_u64_le(frame->bytes + MARROW_HF_HOST_CAPS_MASK, host_caps_mask);
}

bool marrow_frame_verify_magic(const MarrowHostFrame *frame) {
    if (frame == NULL || frame->bytes == NULL) {
        return false;
    }
    return marrow_load_u32_le(frame->bytes + MARROW_HF_MAGIC) == MARROW_FRAME_MAGIC
        && marrow_load_u32_le(frame->bytes + MARROW_HF_ABI_VERSION) == MARROW_ABI_VERSION;
}

uint32_t marrow_frame_get_u32(const MarrowHostFrame *frame, size_t off) {
    if (frame == NULL || frame->bytes == NULL || off + 4u > (size_t)MARROW_HOST_FRAME_BYTES) {
        return 0u;
    }
    return marrow_load_u32_le(frame->bytes + off);
}

void marrow_frame_set_u32(MarrowHostFrame *frame, size_t off, uint32_t v) {
    if (frame == NULL || frame->bytes == NULL || off + 4u > (size_t)MARROW_HOST_FRAME_BYTES) {
        return;
    }
    marrow_store_u32_le(frame->bytes + off, v);
}

int32_t marrow_frame_get_i32(const MarrowHostFrame *frame, size_t off) {
    return (int32_t)marrow_frame_get_u32(frame, off);
}

void marrow_frame_set_i32(MarrowHostFrame *frame, size_t off, int32_t v) {
    marrow_frame_set_u32(frame, off, (uint32_t)v);
}

uint64_t marrow_frame_get_u64(const MarrowHostFrame *frame, size_t off) {
    if (frame == NULL || frame->bytes == NULL || off + 8u > (size_t)MARROW_HOST_FRAME_BYTES) {
        return 0ULL;
    }
    return marrow_load_u64_le(frame->bytes + off);
}

void marrow_frame_set_u64(MarrowHostFrame *frame, size_t off, uint64_t v) {
    if (frame == NULL || frame->bytes == NULL || off + 8u > (size_t)MARROW_HOST_FRAME_BYTES) {
        return;
    }
    marrow_store_u64_le(frame->bytes + off, v);
}

float marrow_frame_get_f32(const MarrowHostFrame *frame, size_t off) {
    uint32_t bits = marrow_frame_get_u32(frame, off);
    float out = 0.0f;
    memcpy(&out, &bits, sizeof(out));
    return out;
}

void marrow_frame_set_f32(MarrowHostFrame *frame, size_t off, float v) {
    uint32_t bits = 0u;
    memcpy(&bits, &v, sizeof(bits));
    marrow_frame_set_u32(frame, off, bits);
}

double marrow_frame_get_f64(const MarrowHostFrame *frame, size_t off) {
    uint64_t bits = marrow_frame_get_u64(frame, off);
    double out = 0.0;
    memcpy(&out, &bits, sizeof(out));
    return out;
}

void marrow_frame_set_f64(MarrowHostFrame *frame, size_t off, double v) {
    uint64_t bits = 0ULL;
    memcpy(&bits, &v, sizeof(bits));
    marrow_frame_set_u64(frame, off, bits);
}

void marrow_frame_set_key_bit(MarrowHostFrame *frame, uint32_t key_index, bool down) {
    if (frame == NULL || frame->bytes == NULL || key_index >= 512u) {
        return;
    }
    size_t word_off = (size_t)MARROW_HF_KEY_BITMAP + ((size_t)(key_index >> 6u) * 8u);
    uint64_t word = marrow_load_u64_le(frame->bytes + word_off);
    uint64_t mask = 1ULL << (key_index & 63u);
    if (down) {
        word |= mask;
    } else {
        word &= ~mask;
    }
    marrow_store_u64_le(frame->bytes + word_off, word);
}

bool marrow_frame_get_key_bit(const MarrowHostFrame *frame, uint32_t key_index) {
    if (frame == NULL || frame->bytes == NULL || key_index >= 512u) {
        return false;
    }
    size_t word_off = (size_t)MARROW_HF_KEY_BITMAP + ((size_t)(key_index >> 6u) * 8u);
    uint64_t word = marrow_load_u64_le(frame->bytes + word_off);
    return (word & (1ULL << (key_index & 63u))) != 0ULL;
}
