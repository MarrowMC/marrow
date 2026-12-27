/* Marrow C11 lock-free acquire/release SPSC rings (DualRingHeader + legacy rings).
 * Byte-for-byte compatible with packages/core/wire/lib.blood and DualSpscRing.java.
 */

#include "marrow_host_core.h"

#include <stdatomic.h>
#include <string.h>

static inline _Atomic uint64_t *ring_u64_ptr(uint8_t *base, size_t off) {
    return (_Atomic uint64_t *)(void *)(base + off);
}

static inline const _Atomic uint64_t *ring_u64_cptr(const uint8_t *base, size_t off) {
    return (const _Atomic uint64_t *)(const void *)(base + off);
}

static inline uint64_t ring_load_acq(const uint8_t *base, size_t off) {
    return atomic_load_explicit(ring_u64_cptr(base, off), memory_order_acquire);
}

static inline uint64_t ring_load_relaxed(const uint8_t *base, size_t off) {
    return atomic_load_explicit(ring_u64_cptr(base, off), memory_order_relaxed);
}

static inline void ring_store_rel(uint8_t *base, size_t off, uint64_t val) {
    atomic_store_explicit(ring_u64_ptr(base, off), val, memory_order_release);
}

static inline uint64_t align8_u64(uint64_t n) {
    return (n + 7ULL) & (~7ULL);
}

bool marrow_dual_ring_valid_cap(uint64_t capacity) {
    return capacity >= MARROW_DUAL_RING_MIN_CAP
        && capacity <= MARROW_DUAL_RING_MAX_CAP
        && (capacity & (capacity - 1ULL)) == 0ULL;
}

bool marrow_dual_ring_init(MarrowDualRing *ring, void *mem, size_t total_bytes, uint64_t capacity) {
    if (ring == NULL || mem == NULL) {
        return false;
    }
    if (((uintptr_t)mem & 7u) != 0u || !marrow_dual_ring_valid_cap(capacity)) {
        return false;
    }
    if (total_bytes < (size_t)(MARROW_RING_HEADER_BYTES + capacity)) {
        return false;
    }
    uint8_t *base = (uint8_t *)mem;
    memset(base, 0, (size_t)MARROW_RING_HEADER_BYTES);
    ring_store_rel(base, (size_t)MARROW_RING_OFF_DROPPED, 0ULL);
    ring_store_rel(base, (size_t)MARROW_RING_OFF_TAIL, 0ULL);
    ring_store_rel(base, (size_t)MARROW_RING_OFF_HEAD, 0ULL);
    ring_store_rel(base, (size_t)MARROW_RING_OFF_CAP, capacity);

    ring->base = base;
    ring->capacity = capacity;
    ring->mask = capacity - 1ULL;
    ring->owned = false;
    return true;
}

bool marrow_dual_ring_alloc(MarrowDualRing *ring, uint64_t capacity) {
    if (ring == NULL || !marrow_dual_ring_valid_cap(capacity)) {
        return false;
    }
    size_t total = (size_t)(MARROW_RING_HEADER_BYTES + capacity);
    void *mem = marrow_alloc_aligned(total, MARROW_HOST_ALIGNMENT);
    if (mem == NULL) {
        return false;
    }
    if (!marrow_dual_ring_init(ring, mem, total, capacity)) {
        marrow_free_aligned(mem);
        return false;
    }
    ring->owned = true;
    return true;
}

bool marrow_dual_ring_attach(MarrowDualRing *ring, void *mem, size_t total_bytes) {
    if (ring == NULL || mem == NULL || total_bytes < (size_t)(MARROW_RING_HEADER_BYTES + MARROW_DUAL_RING_MIN_CAP)) {
        return false;
    }
    if (((uintptr_t)mem & 7u) != 0u) {
        return false;
    }
    uint8_t *base = (uint8_t *)mem;
    uint64_t cap = ring_load_acq(base, (size_t)MARROW_RING_OFF_CAP);
    if (!marrow_dual_ring_valid_cap(cap) || total_bytes < (size_t)(MARROW_RING_HEADER_BYTES + cap)) {
        return false;
    }
    ring->base = base;
    ring->capacity = cap;
    ring->mask = cap - 1ULL;
    ring->owned = false;
    return true;
}

void marrow_dual_ring_free(MarrowDualRing *ring) {
    if (ring == NULL) {
        return;
    }
    if (ring->owned && ring->base != NULL) {
        marrow_free_aligned(ring->base);
    }
    memset(ring, 0, sizeof(*ring));
}

void marrow_dual_ring_reset(MarrowDualRing *ring) {
    if (ring == NULL || ring->base == NULL) {
        return;
    }
    ring_store_rel(ring->base, (size_t)MARROW_RING_OFF_DROPPED, 0ULL);
    ring_store_rel(ring->base, (size_t)MARROW_RING_OFF_TAIL, 0ULL);
    ring_store_rel(ring->base, (size_t)MARROW_RING_OFF_HEAD, 0ULL);
}

uint64_t marrow_dual_ring_head(const MarrowDualRing *ring) {
    return (ring != NULL && ring->base != NULL) ? ring_load_acq(ring->base, (size_t)MARROW_RING_OFF_HEAD) : 0ULL;
}

uint64_t marrow_dual_ring_tail(const MarrowDualRing *ring) {
    return (ring != NULL && ring->base != NULL) ? ring_load_acq(ring->base, (size_t)MARROW_RING_OFF_TAIL) : 0ULL;
}

uint64_t marrow_dual_ring_dropped(const MarrowDualRing *ring) {
    return (ring != NULL && ring->base != NULL) ? ring_load_acq(ring->base, (size_t)MARROW_RING_OFF_DROPPED) : 0ULL;
}

uint64_t marrow_dual_ring_used(const MarrowDualRing *ring) {
    if (ring == NULL || ring->base == NULL) {
        return 0ULL;
    }
    uint64_t h = ring_load_acq(ring->base, (size_t)MARROW_RING_OFF_HEAD);
    uint64_t t = ring_load_acq(ring->base, (size_t)MARROW_RING_OFF_TAIL);
    return h - t;
}

uint64_t marrow_dual_ring_free_bytes(const MarrowDualRing *ring) {
    if (ring == NULL || ring->base == NULL) {
        return 0ULL;
    }
    uint64_t used = marrow_dual_ring_used(ring);
    return used >= ring->capacity ? 0ULL : (ring->capacity - used);
}

static void dual_ring_write_wrap(MarrowDualRing *ring, uint64_t pos, const uint8_t *src, size_t len) {
    uint8_t *data = ring->base + MARROW_RING_HEADER_BYTES;
    size_t first = (size_t)(ring->capacity - pos);
    if (first >= len) {
        memcpy(data + pos, src, len);
    } else {
        memcpy(data + pos, src, first);
        memcpy(data, src + first, len - first);
    }
}

static void dual_ring_read_wrap(const MarrowDualRing *ring, uint64_t pos, uint8_t *dst, size_t len) {
    const uint8_t *data = ring->base + MARROW_RING_HEADER_BYTES;
    size_t first = (size_t)(ring->capacity - pos);
    if (first >= len) {
        memcpy(dst, data + pos, len);
    } else {
        memcpy(dst, data + pos, first);
        memcpy(dst + first, data, len - first);
    }
}

static void dual_ring_inc_dropped(MarrowDualRing *ring) {
    uint64_t d = ring_load_relaxed(ring->base, (size_t)MARROW_RING_OFF_DROPPED);
    ring_store_rel(ring->base, (size_t)MARROW_RING_OFF_DROPPED, d + 1ULL);
}

bool marrow_dual_ring_try_push(MarrowDualRing *ring, const uint8_t *src, uint32_t len) {
    if (ring == NULL || ring->base == NULL || (len > 0u && src == NULL)) {
        return false;
    }
    if (len > 0x7FFFFFFFu) {
        dual_ring_inc_dropped(ring);
        return false;
    }
    uint64_t total = (uint64_t)MARROW_DUAL_RING_PREFIX_BYTES + (uint64_t)len;
    if (total > ring->capacity) {
        dual_ring_inc_dropped(ring);
        return false;
    }
    uint64_t head = ring_load_relaxed(ring->base, (size_t)MARROW_RING_OFF_HEAD);
    uint64_t tail = ring_load_acq(ring->base, (size_t)MARROW_RING_OFF_TAIL);
    uint64_t used = head - tail;
    if (used > ring->capacity || (ring->capacity - used) < total) {
        dual_ring_inc_dropped(ring);
        return false;
    }
    uint64_t pos = head & ring->mask;
    uint8_t prefix[4];
    marrow_store_u32_le(prefix, len);
    dual_ring_write_wrap(ring, pos, prefix, 4u);
    if (len > 0u) {
        dual_ring_write_wrap(ring, (pos + 4ULL) & ring->mask, src, (size_t)len);
    }
    ring_store_rel(ring->base, (size_t)MARROW_RING_OFF_HEAD, head + total);
    return true;
}

int32_t marrow_dual_ring_peek_len(const MarrowDualRing *ring) {
    if (ring == NULL || ring->base == NULL) {
        return -2;
    }
    uint64_t tail = ring_load_relaxed(ring->base, (size_t)MARROW_RING_OFF_TAIL);
    uint64_t head = ring_load_acq(ring->base, (size_t)MARROW_RING_OFF_HEAD);
    uint64_t avail = head - tail;
    if (avail == 0ULL) {
        return -1;
    }
    if (avail > ring->capacity || avail < (uint64_t)MARROW_DUAL_RING_PREFIX_BYTES) {
        return -2;
    }
    uint8_t prefix[4];
    dual_ring_read_wrap(ring, tail & ring->mask, prefix, 4u);
    uint32_t len = marrow_load_u32_le(prefix);
    if (len > 0x7FFFFFFFu || (uint64_t)MARROW_DUAL_RING_PREFIX_BYTES + (uint64_t)len > avail) {
        return -2;
    }
    return (int32_t)len;
}

int32_t marrow_dual_ring_try_pop(MarrowDualRing *ring, uint8_t *dst, uint32_t max_len) {
    if (ring == NULL || ring->base == NULL || (max_len > 0u && dst == NULL)) {
        return -2;
    }
    uint64_t tail = ring_load_relaxed(ring->base, (size_t)MARROW_RING_OFF_TAIL);
    uint64_t head = ring_load_acq(ring->base, (size_t)MARROW_RING_OFF_HEAD);
    uint64_t avail = head - tail;
    if (avail == 0ULL) {
        return -1;
    }
    if (avail > ring->capacity || avail < (uint64_t)MARROW_DUAL_RING_PREFIX_BYTES) {
        return -2;
    }
    uint64_t pos = tail & ring->mask;
    uint8_t prefix[4];
    dual_ring_read_wrap(ring, pos, prefix, 4u);
    uint32_t len = marrow_load_u32_le(prefix);
    uint64_t total = (uint64_t)MARROW_DUAL_RING_PREFIX_BYTES + (uint64_t)len;
    if (len > 0x7FFFFFFFu || total > avail) {
        return -2;
    }
    uint32_t to_copy = len < max_len ? len : max_len;
    if (to_copy > 0u) {
        dual_ring_read_wrap(ring, (pos + 4ULL) & ring->mask, dst, (size_t)to_copy);
    }
    ring_store_rel(ring->base, (size_t)MARROW_RING_OFF_TAIL, tail + total);
    return (int32_t)len;
}

/* ---------------------------------------------------------------------------
 * Legacy 256-byte-header EventRing, CmdRing, and PacketArena codecs
 * --------------------------------------------------------------------------- */

bool marrow_event_ring_push(uint8_t *ring, size_t ring_bytes, MarrowEventRecord ev) {
    if (ring == NULL || ring_bytes < (size_t)MARROW_EVENT_RING_BYTES) {
        return false;
    }
    uint64_t w = ring_load_relaxed(ring, (size_t)MARROW_RING_WRITE_OFF);
    uint64_t r = ring_load_acq(ring, (size_t)MARROW_RING_READ_OFF);
    if (w < r || (w - r) >= MARROW_EVENT_RING_CAP || w == UINT64_MAX) {
        return false;
    }
    uint64_t slot = w % MARROW_EVENT_RING_CAP;
    uint8_t *p = ring + MARROW_RING_DATA_OFF + slot * MARROW_EVENT_RECORD_BYTES;
    marrow_store_u16_le(p + 0u, ev.kind);
    marrow_store_u16_le(p + 2u, ev.mods);
    marrow_store_i32_le(p + 4u, ev.a);
    marrow_store_i32_le(p + 8u, ev.b);
    marrow_store_u32_le(p + 12u, ev.c);
    ring_store_rel(ring, (size_t)MARROW_RING_WRITE_OFF, w + 1ULL);
    return true;
}

bool marrow_event_ring_pop(uint8_t *ring, size_t ring_bytes, MarrowEventRecord *out_ev) {
    if (ring == NULL || out_ev == NULL || ring_bytes < (size_t)MARROW_EVENT_RING_BYTES) {
        return false;
    }
    uint64_t r = ring_load_relaxed(ring, (size_t)MARROW_RING_READ_OFF);
    uint64_t w = ring_load_acq(ring, (size_t)MARROW_RING_WRITE_OFF);
    if (w <= r || (w - r) > MARROW_EVENT_RING_CAP) {
        return false;
    }
    uint64_t slot = r % MARROW_EVENT_RING_CAP;
    const uint8_t *p = ring + MARROW_RING_DATA_OFF + slot * MARROW_EVENT_RECORD_BYTES;
    out_ev->kind = marrow_load_u16_le(p + 0u);
    out_ev->mods = marrow_load_u16_le(p + 2u);
    out_ev->a = marrow_load_i32_le(p + 4u);
    out_ev->b = marrow_load_i32_le(p + 8u);
    out_ev->c = marrow_load_u32_le(p + 12u);
    ring_store_rel(ring, (size_t)MARROW_RING_READ_OFF, r + 1ULL);
    return true;
}

bool marrow_cmd_ring_push(
    uint8_t *ring,
    size_t ring_bytes,
    uint16_t opcode,
    uint16_t flags,
    const uint8_t *payload,
    uint32_t len
) {
    if (ring == NULL || ring_bytes < (size_t)MARROW_CMD_RING_BYTES || opcode == (uint16_t)MARROW_CMD_WRAP) {
        return false;
    }
    if ((len > 0u && payload == NULL) || (uint64_t)len > MARROW_CMD_MAX_PAYLOAD_BYTES) {
        return false;
    }
    uint64_t w = ring_load_relaxed(ring, (size_t)MARROW_RING_WRITE_OFF);
    uint64_t r = ring_load_acq(ring, (size_t)MARROW_RING_READ_OFF);
    if (w < r || (w & 7ULL) != 0ULL || (r & 7ULL) != 0ULL) {
        return false;
    }
    uint64_t used = w - r;
    if (used > MARROW_CMD_RING_DATA_BYTES) {
        return false;
    }
    uint64_t free_bytes = MARROW_CMD_RING_DATA_BYTES - used;
    uint64_t padded = align8_u64((uint64_t)len);
    uint64_t rec_bytes = MARROW_CMD_HEADER_BYTES + padded;
    uint64_t pos = w % MARROW_CMD_RING_DATA_BYTES;
    uint64_t tail = MARROW_CMD_RING_DATA_BYTES - pos;
    uint64_t need = rec_bytes;
    bool wrap = false;
    if (rec_bytes > tail) {
        wrap = true;
        need = tail + rec_bytes;
    }
    if (need > free_bytes || need > UINT64_MAX - w) {
        return false;
    }
    uint8_t *data = ring + MARROW_RING_DATA_OFF;
    if (wrap) {
        if (tail >= MARROW_CMD_HEADER_BYTES) {
            marrow_store_u16_le(data + pos + 0u, (uint16_t)MARROW_CMD_WRAP);
            marrow_store_u16_le(data + pos + 2u, 0u);
            marrow_store_u32_le(data + pos + 4u, 0u);
        }
        pos = 0ULL;
    }
    marrow_store_u16_le(data + pos + 0u, opcode);
    marrow_store_u16_le(data + pos + 2u, flags);
    marrow_store_u32_le(data + pos + 4u, len);
    if (len > 0u) {
        memcpy(data + pos + MARROW_CMD_HEADER_BYTES, payload, (size_t)len);
    }
    if (padded > (uint64_t)len) {
        memset(data + pos + MARROW_CMD_HEADER_BYTES + len, 0, (size_t)(padded - (uint64_t)len));
    }
    ring_store_rel(ring, (size_t)MARROW_RING_WRITE_OFF, w + need);
    return true;
}

bool marrow_cmd_ring_pop(
    uint8_t *ring,
    size_t ring_bytes,
    MarrowCmdHeader *out_hdr,
    uint8_t *dst,
    uint32_t max_len
) {
    if (ring == NULL || out_hdr == NULL || ring_bytes < (size_t)MARROW_CMD_RING_BYTES) {
        return false;
    }
    if (max_len > 0u && dst == NULL) {
        return false;
    }
    uint64_t r = ring_load_relaxed(ring, (size_t)MARROW_RING_READ_OFF);
    uint64_t w = ring_load_acq(ring, (size_t)MARROW_RING_WRITE_OFF);
    if (w <= r || (w & 7ULL) != 0ULL || (r & 7ULL) != 0ULL) {
        return false;
    }
    uint64_t avail = w - r;
    if (avail > MARROW_CMD_RING_DATA_BYTES || avail < MARROW_CMD_HEADER_BYTES) {
        return false;
    }
    const uint8_t *data = ring + MARROW_RING_DATA_OFF;
    uint64_t pos = r % MARROW_CMD_RING_DATA_BYTES;
    uint64_t tail = MARROW_CMD_RING_DATA_BYTES - pos;
    if (tail < MARROW_CMD_HEADER_BYTES) {
        if (avail < tail + MARROW_CMD_HEADER_BYTES) {
            return false;
        }
        r += tail;
        avail -= tail;
        pos = 0ULL;
        tail = MARROW_CMD_RING_DATA_BYTES;
    }
    uint16_t op = marrow_load_u16_le(data + pos + 0u);
    if (op == (uint16_t)MARROW_CMD_WRAP) {
        if (avail < tail + MARROW_CMD_HEADER_BYTES) {
            return false;
        }
        r += tail;
        avail -= tail;
        pos = 0ULL;
        tail = MARROW_CMD_RING_DATA_BYTES;
        op = marrow_load_u16_le(data + pos + 0u);
    }
    uint16_t flags = marrow_load_u16_le(data + pos + 2u);
    uint32_t len = marrow_load_u32_le(data + pos + 4u);
    uint64_t padded = align8_u64((uint64_t)len);
    uint64_t rec_bytes = MARROW_CMD_HEADER_BYTES + padded;
    if ((uint64_t)len > MARROW_CMD_MAX_PAYLOAD_BYTES || rec_bytes > avail || rec_bytes > tail) {
        return false;
    }
    uint32_t to_copy = len < max_len ? len : max_len;
    if (to_copy > 0u) {
        memcpy(dst, data + pos + MARROW_CMD_HEADER_BYTES, (size_t)to_copy);
    }
    out_hdr->opcode = op;
    out_hdr->flags = flags;
    out_hdr->len = len;
    ring_store_rel(ring, (size_t)MARROW_RING_READ_OFF, r + rec_bytes);
    return true;
}

bool marrow_packet_ring_push(
    uint8_t *half_ring,
    size_t half_bytes,
    uint64_t channel_hash,
    uint32_t sender_id,
    const uint8_t *payload,
    uint32_t len
) {
    if (half_ring == NULL || half_bytes < (size_t)MARROW_PACKET_HALF_BYTES) {
        return false;
    }
    if ((len > 0u && payload == NULL) || (uint64_t)len > MARROW_PACKET_MAX_PAYLOAD_BYTES) {
        return false;
    }
    uint64_t w = ring_load_relaxed(half_ring, (size_t)MARROW_RING_WRITE_OFF);
    uint64_t r = ring_load_acq(half_ring, (size_t)MARROW_RING_READ_OFF);
    if (w < r || (w & 7ULL) != 0ULL || (r & 7ULL) != 0ULL) {
        return false;
    }
    uint64_t used = w - r;
    if (used > MARROW_PACKET_RING_DATA_BYTES) {
        return false;
    }
    uint64_t free_bytes = MARROW_PACKET_RING_DATA_BYTES - used;
    uint64_t padded = align8_u64((uint64_t)len);
    uint64_t rec_bytes = MARROW_PACKET_HEADER_BYTES + padded;
    uint64_t pos = w % MARROW_PACKET_RING_DATA_BYTES;
    uint64_t tail = MARROW_PACKET_RING_DATA_BYTES - pos;
    uint64_t need = rec_bytes;
    bool wrap = false;
    if (rec_bytes > tail) {
        wrap = true;
        need = tail + rec_bytes;
    }
    if (need > free_bytes || need > UINT64_MAX - w) {
        return false;
    }
    uint8_t *data = half_ring + MARROW_RING_DATA_OFF;
    if (wrap) {
        if (tail >= MARROW_PACKET_HEADER_BYTES) {
            marrow_store_u64_le(data + pos + 0u, 0ULL);
            marrow_store_u32_le(data + pos + 8u, 0u);
            marrow_store_u32_le(data + pos + 12u, MARROW_PACKET_WRAP_LEN);
        }
        pos = 0ULL;
    }
    marrow_store_u64_le(data + pos + 0u, channel_hash);
    marrow_store_u32_le(data + pos + 8u, sender_id);
    marrow_store_u32_le(data + pos + 12u, len);
    if (len > 0u) {
        memcpy(data + pos + MARROW_PACKET_HEADER_BYTES, payload, (size_t)len);
    }
    if (padded > (uint64_t)len) {
        memset(data + pos + MARROW_PACKET_HEADER_BYTES + len, 0, (size_t)(padded - (uint64_t)len));
    }
    ring_store_rel(half_ring, (size_t)MARROW_RING_WRITE_OFF, w + need);
    return true;
}

bool marrow_packet_ring_pop(
    uint8_t *half_ring,
    size_t half_bytes,
    MarrowPacketHeader *out_hdr,
    uint8_t *dst,
    uint32_t max_len
) {
    if (half_ring == NULL || out_hdr == NULL || half_bytes < (size_t)MARROW_PACKET_HALF_BYTES) {
        return false;
    }
    if (max_len > 0u && dst == NULL) {
        return false;
    }
    uint64_t r = ring_load_relaxed(half_ring, (size_t)MARROW_RING_READ_OFF);
    uint64_t w = ring_load_acq(half_ring, (size_t)MARROW_RING_WRITE_OFF);
    uint64_t lim_raw = ring_load_acq(half_ring, (size_t)MARROW_RING_LIMIT_OFF);
    uint64_t effective_w = w;
    if ((lim_raw & 1ULL) != 0ULL) {
        uint64_t lim = lim_raw & (~1ULL);
        if (lim < effective_w) {
            effective_w = lim;
        }
    }
    if (effective_w <= r || (w & 7ULL) != 0ULL || (r & 7ULL) != 0ULL) {
        return false;
    }
    uint64_t avail = effective_w - r;
    if (avail > MARROW_PACKET_RING_DATA_BYTES || avail < MARROW_PACKET_HEADER_BYTES) {
        return false;
    }
    const uint8_t *data = half_ring + MARROW_RING_DATA_OFF;
    uint64_t pos = r % MARROW_PACKET_RING_DATA_BYTES;
    uint64_t tail = MARROW_PACKET_RING_DATA_BYTES - pos;
    if (tail < MARROW_PACKET_HEADER_BYTES) {
        if (avail < tail + MARROW_PACKET_HEADER_BYTES) {
            return false;
        }
        r += tail;
        avail -= tail;
        pos = 0ULL;
        tail = MARROW_PACKET_RING_DATA_BYTES;
    }
    uint32_t len = marrow_load_u32_le(data + pos + 12u);
    if (len == MARROW_PACKET_WRAP_LEN) {
        if (avail < tail + MARROW_PACKET_HEADER_BYTES) {
            return false;
        }
        r += tail;
        avail -= tail;
        pos = 0ULL;
        tail = MARROW_PACKET_RING_DATA_BYTES;
        len = marrow_load_u32_le(data + pos + 12u);
    }
    uint64_t padded = align8_u64((uint64_t)len);
    uint64_t rec_bytes = MARROW_PACKET_HEADER_BYTES + padded;
    if ((uint64_t)len > MARROW_PACKET_MAX_PAYLOAD_BYTES || rec_bytes > avail || rec_bytes > tail) {
        return false;
    }
    uint32_t to_copy = len < max_len ? len : max_len;
    if (to_copy > 0u) {
        memcpy(dst, data + pos + MARROW_PACKET_HEADER_BYTES, (size_t)to_copy);
    }
    out_hdr->channel_hash = marrow_load_u64_le(data + pos + 0u);
    out_hdr->sender_id = marrow_load_u32_le(data + pos + 8u);
    out_hdr->len = len;
    ring_store_rel(half_ring, (size_t)MARROW_RING_READ_OFF, r + rec_bytes);
    return true;
}
