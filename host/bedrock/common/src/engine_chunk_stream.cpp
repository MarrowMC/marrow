#include "marrow/bedrock/engine_chunk_stream.hpp"

#include "marrow/bedrock/jwt_proto.hpp" /* marrow_xxh64 */

#include "marrow_host_core.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#define ENGINE_READ_TRY __try {
#define ENGINE_READ_CATCH(value) } __except (EXCEPTION_EXECUTE_HANDLER) { return value; }
#else
#define ENGINE_READ_TRY {
#define ENGINE_READ_CATCH(value) }
#endif

namespace marrow::bedrock {

namespace {

constexpr size_t kChunkSections = 0x228u;
constexpr size_t kSectionBytes = 0x68u;
constexpr size_t kSectionSky = 0x08u;
constexpr size_t kSectionBlockLight = 0x10u;
constexpr size_t kSectionFullSky = 0x1cu;
constexpr size_t kSectionBlocks = 0x30u;
constexpr size_t kStorageBitsSlot = 7u;
constexpr size_t kStorageData = 0x08u;
constexpr size_t kLightBytes = 2048u;
constexpr size_t kVolume = 4096u;
constexpr size_t kMaxPalette = 4096u;

template <typename T>
T peek(const void *base, size_t off) noexcept {
    T v;
    std::memcpy(&v, static_cast<const uint8_t *>(base) + off, sizeof(v));
    return v;
}

inline uint32_t entry_at(const uint8_t *words, uint32_t bits, uint32_t per_word, uint32_t i) noexcept {
    uint32_t w;
    std::memcpy(&w, words + static_cast<size_t>(i / per_word) * 4u, 4u);
    return (w >> ((i % per_word) * bits)) & ((1u << bits) - 1u);
}

/* Fingerprints of the blocks and of the light. Zero is kept for "never sent". */
bool fingerprint(const EngineSectionView &v, uint64_t &blocks, uint64_t &light) noexcept {
    ENGINE_READ_TRY
        blocks = marrow_xxh64(v.palette, (v.bits == 0u ? 1u : v.palette_cap) * sizeof(void *), v.bits + 1u);
        if (v.bits != 0u) blocks = marrow_xxh64(v.words, v.word_bytes, blocks);
        light = 1u + v.sky_fill;
        if (v.sky != nullptr) light = marrow_xxh64(v.sky, kLightBytes, light);
        if (v.block != nullptr) light = marrow_xxh64(v.block, kLightBytes, light);
        blocks |= 1u;
        light |= 1u;
        return true;
    ENGINE_READ_CATCH(false)
}

/* Palette entries that blocks refer to, in `used`; unused slots of the engine's palette hold leftovers. */
bool copy_entries(const EngineSectionView &v, uint16_t entries[kVolume], const void *palette[kMaxPalette],
                  uint8_t used[kMaxPalette]) noexcept {
    ENGINE_READ_TRY
        const size_t cap = (v.bits == 0u) ? 1u : v.palette_cap;
        std::memcpy(palette, v.palette, cap * sizeof(void *));
        std::memset(used, 0, cap);
        if (v.bits == 0u) {
            std::memset(entries, 0, kVolume * sizeof(uint16_t));
            used[0] = 1u;
            return true;
        }
        const uint32_t per_word = 32u / v.bits;
        for (uint32_t i = 0u; i < kVolume; ++i) {
            const uint32_t e = entry_at(v.words, v.bits, per_word, i);
            if (e >= cap) return false;
            entries[i] = static_cast<uint16_t>(e);
            used[e] = 1u;
        }
        return true;
    ENGINE_READ_CATCH(false)
}

/* x, z, y order (y fastest) to y, z, x order (x fastest), four bits each, even entries in the low half. */
bool copy_light(const uint8_t *src, uint8_t dst[kLightBytes]) noexcept {
    ENGINE_READ_TRY
        std::memset(dst, 0, kLightBytes);
        for (uint32_t i = 0u; i < kVolume; ++i) {
            const uint8_t level = static_cast<uint8_t>((src[i >> 1u] >> ((i & 1u) * 4u)) & 0x0Fu);
            const uint32_t x = i >> 8u, z = (i >> 4u) & 15u, y = i & 15u;
            const uint32_t to = (y << 8u) | (z << 4u) | x;
            dst[to >> 1u] = static_cast<uint8_t>(dst[to >> 1u] | (level << ((to & 1u) * 4u)));
        }
        return true;
    ENGINE_READ_CATCH(false)
}

uint64_t now_us() noexcept {
    return static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count());
}

} /* namespace */

size_t engine_chunk_section_count(const void *level_chunk) noexcept {
    if (level_chunk == nullptr) return 0u;
    ENGINE_READ_TRY
        const uintptr_t first = peek<uintptr_t>(level_chunk, kChunkSections);
        const uintptr_t last = peek<uintptr_t>(level_chunk, kChunkSections + 8u);
        if (first == 0u || last <= first || (last - first) % kSectionBytes != 0u) return 0u;
        const size_t n = (last - first) / kSectionBytes;
        return (n <= 32u) ? n : 0u;
    ENGINE_READ_CATCH(0u)
}

bool read_engine_section(const void *level_chunk, size_t index, EngineSectionView &out) noexcept {
    out = EngineSectionView{};
    if (index >= engine_chunk_section_count(level_chunk)) return false;
    ENGINE_READ_TRY
        const auto *sec = peek<const uint8_t *>(level_chunk, kChunkSections) + index * kSectionBytes;
        const auto *storage = peek<const uint8_t *>(sec, kSectionBlocks);
        if (storage == nullptr) return false;
        const auto *vt = peek<void *const *>(storage, 0u);
        const auto bits_of = reinterpret_cast<uint8_t (*)(const void *)>(vt[kStorageBitsSlot]);
        out.bits = bits_of(storage);
        if (out.bits > 16u) return false;
        if (out.bits == 0u) {
            out.palette = reinterpret_cast<const void *const *>(storage + kStorageData);
            out.palette_cap = 1u;
        } else {
            const size_t per_word = 32u / out.bits;
            out.words = storage + kStorageData;
            out.word_bytes = (kVolume + per_word - 1u) / per_word * 4u;
            out.palette = reinterpret_cast<const void *const *>(
                storage + ((kStorageData + out.word_bytes + 7u) & ~static_cast<size_t>(7u)));
            out.palette_cap = std::min<size_t>(static_cast<size_t>(1u) << out.bits, kMaxPalette);
        }
        out.sky = peek<const uint8_t *>(sec, kSectionSky);
        out.block = peek<const uint8_t *>(sec, kSectionBlockLight);
        out.sky_fill = (out.sky == nullptr && sec[kSectionFullSky] != 0u) ? 15u : 0u;
        return true;
    ENGINE_READ_CATCH(false)
}

const void *engine_section_block(const EngineSectionView &v, uint32_t x, uint32_t y, uint32_t z) noexcept {
    if (v.palette == nullptr) return nullptr;
    ENGINE_READ_TRY
        if (v.bits == 0u) return v.palette[0];
        const uint32_t e = entry_at(v.words, v.bits, 32u / v.bits, ((x & 15u) << 8u) | ((z & 15u) << 4u) | (y & 15u));
        return (e < v.palette_cap) ? v.palette[e] : nullptr;
    ENGINE_READ_CATCH(nullptr)
}

void ClientChunkStream::reset() {
    columns_.clear();
    next_check_ = 0u;
}

bool ClientChunkStream::sync_column(int32_t dim, Column &col, const void *chunk, bool close_by, const Engine &engine,
                                    const Sink &sink) {
    const size_t n = std::min(engine_chunk_section_count(chunk), kMaxSections);
    const int32_t base = engine.min_y >> 4;
    uint16_t entries[kVolume];
    static thread_local const void *palette[kMaxPalette];
    static thread_local uint8_t used[kMaxPalette];
    static thread_local uint32_t dense[kMaxPalette];
    static thread_local States now;
    uint8_t sky[kLightBytes], block[kLightBytes];

    for (size_t i = 0u; i < n; ++i) {
        if (!close_by) col.states[i].reset();
        EngineSectionView v;
        uint64_t blocks = 0u, light = 0u;
        if (!read_engine_section(chunk, i, v) || !fingerprint(v, blocks, light)) continue;
        const bool fresh = col.blocks[i] == 0u;
        const bool blocks_differ = blocks != col.blocks[i];
        const bool differs = blocks_differ || light != col.light[i];
        if (!differs && !(close_by && col.states[i] == nullptr)) continue;

        if (!copy_entries(v, entries, palette, used)) continue;
        const size_t cap = (v.bits == 0u) ? 1u : v.palette_cap;
        for (size_t p = 0u; p < cap; ++p) {
            if (used[p] != 0u) dense[p] = engine.dense(palette[p]);
        }
        for (uint32_t e = 0u; e < kVolume; ++e) {
            now[((e & 15u) << 8u) | (((e >> 4u) & 15u) << 4u) | (e >> 8u)] = dense[entries[e]];
        }

        if (!differs) { /* came near: remember the blocks, to tell single changes later */
            col.states[i] = std::make_unique<States>(now);
            continue;
        }

        ClientSection out;
        out.dim = dim;
        out.sx = col.cx;
        out.sy = base + static_cast<int32_t>(i);
        out.sz = col.cz;
        out.states_yzx = now.data();
        out.sky_fill = v.sky_fill;
        if (v.sky != nullptr && copy_light(v.sky, sky)) out.sky_light = sky;
        if (v.block != nullptr && copy_light(v.block, block)) out.block_light = block;

        /* A few blocks: report each. Many, or no idea what was there before: the section is as good as new. */
        constexpr size_t kMaxSingleChanges = 64u;
        uint16_t changed[kMaxSingleChanges];
        size_t changes = 0u;
        if (!fresh && blocks_differ) {
            const States *before = col.states[i].get();
            if (before == nullptr) {
                out.replace = true;
            } else {
                for (uint32_t c = 0u; c < kVolume; ++c) {
                    if ((*before)[c] == now[c]) continue;
                    if (changes < kMaxSingleChanges) changed[changes] = static_cast<uint16_t>(c);
                    ++changes;
                }
                out.replace = changes > kMaxSingleChanges;
            }
        }
        out.light_only = !fresh && !out.replace && changes == 0u;
        if (!sink.section(out)) return false;
        ++stats_.sections_sent;
        if (!out.replace) {
            for (size_t c = 0u; c < changes; ++c) {
                const int32_t at = changed[c];
                sink.block_changed(dim, col.cx * 16 + (at & 15), out.sy * 16 + (at >> 8), col.cz * 16 + ((at >> 4) & 15),
                                   now[static_cast<size_t>(at)]);
            }
            stats_.blocks_changed += changes;
        }

        col.blocks[i] = blocks;
        col.light[i] = light;
        if (close_by) {
            if (col.states[i] == nullptr) col.states[i] = std::make_unique<States>();
            *col.states[i] = now;
        }
    }
    return true;
}

void ClientChunkStream::pump(int32_t dim, double px, double pz, const Engine &engine, const Sink &sink,
                             uint32_t budget_us) {
    const uint64_t t0 = now_us();
    const int32_t pcx = static_cast<int32_t>(std::floor(px / 16.0));
    const int32_t pcz = static_cast<int32_t>(std::floor(pz / 16.0));
    ++pumps_;

    if (order_.empty()) {
        for (int32_t z = -kRadius; z <= kRadius; ++z) {
            for (int32_t x = -kRadius; x <= kRadius; ++x) order_.emplace_back(x, z);
        }
        std::stable_sort(order_.begin(), order_.end(), [](const auto &a, const auto &b) {
            return a.first * a.first + a.second * a.second < b.first * b.first + b.second * b.second;
        });
    }

    /* Let go of what is out of reach. One chunk of slack, so pacing on a border does not reload anything. */
    for (auto it = columns_.begin(); it != columns_.end();) {
        const Column &c = it->second;
        const int32_t away = std::max(std::abs(c.cx - pcx), std::abs(c.cz - pcz));
        if (dim != dim_ || away > kRadius + 1 || engine.chunk(c.cx, c.cz) == nullptr) {
            sink.unload(dim_, c.cx, c.cz);
            it = columns_.erase(it);
        } else {
            ++it;
        }
    }
    dim_ = dim;

    const auto is_near = [&](int32_t cx, int32_t cz) {
        return std::max(std::abs(cx - pcx), std::abs(cz - pcz)) <= kNearRadius;
    };

    /* Follow changes: the chunks right around the player every tick, the rest in turns. */
    const auto check = [&](int32_t cx, int32_t cz) {
        const auto it = columns_.find(key(cx, cz));
        if (it == columns_.end()) return;
        if (const void *chunk = engine.chunk(cx, cz)) {
            sync_column(dim, it->second, chunk, is_near(cx, cz), engine, sink);
        }
    };
    constexpr size_t kInner = 9u;       /* 3x3, the first ones in `order_` */
    constexpr size_t kChecks = 24u;
    for (size_t i = 0u; i < kInner; ++i) check(pcx + order_[i].first, pcz + order_[i].second);
    for (size_t i = 0u; i < kChecks && now_us() - t0 < budget_us; ++i) {
        if (next_check_ < kInner || next_check_ >= order_.size()) next_check_ = kInner;
        check(pcx + order_[next_check_].first, pcz + order_[next_check_].second);
        ++next_check_;
    }

    /* New chunks, whole and nearest first. */
    for (const auto &[dx, dz] : order_) {
        const int32_t cx = pcx + dx, cz = pcz + dz;
        if (columns_.find(key(cx, cz)) != columns_.end()) continue;
        const void *chunk = engine.chunk(cx, cz);
        if (chunk == nullptr || engine_chunk_section_count(chunk) == 0u) continue;
        if (now_us() - t0 >= budget_us) break;
        Column &col = columns_[key(cx, cz)];
        col.cx = cx;
        col.cz = cz;
        const bool room = sync_column(dim, col, chunk, is_near(cx, cz), engine, sink);
        ++stats_.columns_sent;
        if (!room) break;
    }

    stats_.loaded = columns_.size();
    stats_.last_us = now_us() - t0;
    stats_.worst_us = std::max(stats_.worst_us, stats_.last_us);
}

} /* namespace marrow::bedrock */
