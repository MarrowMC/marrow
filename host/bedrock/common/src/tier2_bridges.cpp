#include "marrow/bedrock/tier2_bridges.hpp"
#include "marrow/bedrock/image_codec.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>

namespace marrow::bedrock {

namespace fs = std::filesystem;

std::string json_escape_str(const std::string &s) {
    std::string out;
    out.reserve(s.size() + 2);
    out.push_back('"');
    for (unsigned char c : s) {
        if (c == '"') out += "\\\"";
        else if (c == '\\') out += "\\\\";
        else if (c == '\n') out += "\\n";
        else if (c == '\r') out += "\\r";
        else if (c == '\t') out += "\\t";
        else if (c < 0x20u) {
            char buf[8]{};
            std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned>(c));
            out += buf;
        } else {
            out.push_back(static_cast<char>(c));
        }
    }
    out.push_back('"');
    return out;
}

namespace {

inline uint64_t hash_key_2(uint64_t a, uint64_t b, uint64_t seed) noexcept {
    uint64_t buf[2] = {a, b};
    return marrow_xxh64(buf, sizeof(buf), seed);
}

inline uint64_t hash_key_4i32(int32_t a, int32_t b, int32_t c, int32_t d, uint64_t seed) noexcept {
    int32_t buf[4] = {a, b, c, d};
    return marrow_xxh64(buf, sizeof(buf), seed);
}

inline void store_f32(uint8_t *dst, float v) noexcept {
    uint32_t bits = 0;
    std::memcpy(&bits, &v, 4);
    marrow_store_u32_le(dst, bits);
}

inline void store_f64(uint8_t *dst, double v) noexcept {
    uint64_t bits = 0;
    std::memcpy(&bits, &v, 8);
    marrow_store_u64_le(dst, bits);
}

inline double load_f64(const uint8_t *src) noexcept {
    uint64_t bits = marrow_load_u64_le(src);
    double v = 0.0;
    std::memcpy(&v, &bits, 8);
    return v;
}

bool read_file_bytes(const fs::path &p, std::vector<uint8_t> &out) {
    std::ifstream ifs(p, std::ios::binary);
    if (!ifs) return false;
    out.assign((std::istreambuf_iterator<char>(ifs)), std::istreambuf_iterator<char>());
    return true;
}

} /* namespace */

/* ===========================================================================
 * 1. BedrockPublishedSlotTable
 * =========================================================================== */

uint32_t BedrockPublishedSlotTable::pending_deltas_for_slot_locked(
    uint64_t owner, const PublishedPosKey &pk, uint16_t slot
) const {
    auto it = deltas_by_owner_.find(owner);
    if (it == deltas_by_owner_.end()) return 0u;
    uint32_t cnt = 0u;
    for (const auto &d : it->second) {
        if (d.dim == pk.dim && d.x == pk.x && d.y == pk.y && d.z == pk.z && d.slot == slot) {
            ++cnt;
        }
    }
    return cnt;
}

void BedrockPublishedSlotTable::encode_publish_result(
    uint8_t *out40, uint8_t status, uint64_t seq, uint64_t epoch,
    uint64_t item_hash, uint32_t meta_id, uint32_t count, uint32_t pending
) {
    std::memset(out40, 0, 40u);
    marrow_store_u64_le(out40 + 0u, seq);
    marrow_store_u64_le(out40 + 8u, epoch);
    marrow_store_u64_le(out40 + 16u, item_hash);
    marrow_store_u32_le(out40 + 24u, meta_id);
    marrow_store_u32_le(out40 + 28u, count);
    out40[32u] = status;
    marrow_store_u32_le(out40 + 36u, pending);
}

int32_t BedrockPublishedSlotTable::handle_publish_slot(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    if (in_p == nullptr || in_len < 72u || out_p == nullptr || out_cap < 40u) return -2;

    const uint64_t owner = marrow_load_u64_le(in_p + 0u);
    PublishedPosKey pk{
        marrow_load_i32_le(in_p + 8u),
        marrow_load_i32_le(in_p + 12u),
        marrow_load_i32_le(in_p + 16u),
        marrow_load_i32_le(in_p + 20u)
    };
    const uint8_t *sp = in_p + 24u;
    if (sp[46u] != 0u || sp[47u] != 0u) {
        encode_publish_result(out_p, STATUS_INVALID, 0, 0, 0, 0, 0, 0);
        return 40;
    }

    const uint64_t item_hash        = marrow_load_u64_le(sp + 0u);
    const uint64_t filter_item_hash = marrow_load_u64_le(sp + 8u);
    const uint64_t expected_seq     = marrow_load_u64_le(sp + 16u);
    const uint32_t meta_id          = marrow_load_u32_le(sp + 24u);
    const uint32_t filter_meta_id   = marrow_load_u32_le(sp + 28u);
    const uint32_t count            = marrow_load_u32_le(sp + 32u);
    const uint32_t limit            = marrow_load_u32_le(sp + 36u);
    const uint16_t slot             = marrow_load_u16_le(sp + 40u);
    const uint16_t flags            = marrow_load_u16_le(sp + 42u);
    const uint8_t  insert_mask      = sp[44u];
    const uint8_t  extract_mask     = sp[45u];

    if (owner == 0ULL || slot >= 128u || limit == 0u || limit > 99u || count > limit ||
        (count > 0u && item_hash == 0ULL) || (flags & ~0x7u) != 0u) {
        encode_publish_result(out_p, STATUS_INVALID, 0, 0, 0, 0, 0, 0);
        return 40;
    }

    std::lock_guard<std::mutex> lk(mu_);
    auto &pos_entry = positions_[pk];
    if (pos_entry.owner_key != 0ULL && pos_entry.owner_key != owner) {
        encode_publish_result(out_p, STATUS_NOT_OWNER, 0, 0, 0, 0, 0, 0);
        return 40;
    }

    const uint32_t pending = pending_deltas_for_slot_locked(owner, pk, slot);
    auto sit = pos_entry.slots.find(slot);
    if (pending > 0u) {
        if (sit != pos_entry.slots.end()) {
            encode_publish_result(out_p, STATUS_PENDING_DELTAS, sit->second.seq, sit->second.epoch,
                                  sit->second.item_hash, sit->second.meta_id, sit->second.count, pending);
        } else {
            encode_publish_result(out_p, STATUS_PENDING_DELTAS, 0, 0, 0, 0, 0, pending);
        }
        return 40;
    }

    if (sit != pos_entry.slots.end()) {
        if (sit->second.seq != expected_seq) {
            encode_publish_result(out_p, STATUS_STALE_SEQ, sit->second.seq, sit->second.epoch,
                                  sit->second.item_hash, sit->second.meta_id, sit->second.count, 0u);
            return 40;
        }
        sit->second.seq += 1u;
        sit->second.item_hash = (count == 0u) ? 0ULL : item_hash;
        sit->second.meta_id = (count == 0u) ? 0u : meta_id;
        sit->second.count = count;
        sit->second.limit = limit;
        sit->second.insert_mask = static_cast<uint8_t>(insert_mask & 0x3Fu);
        sit->second.extract_mask = static_cast<uint8_t>(extract_mask & 0x3Fu);
        sit->second.flags = flags;
        sit->second.filter_item_hash = filter_item_hash;
        sit->second.filter_meta_id = filter_meta_id;
        encode_publish_result(out_p, STATUS_OK, sit->second.seq, sit->second.epoch,
                              sit->second.item_hash, sit->second.meta_id, sit->second.count, 0u);
        return 40;
    }

    if (expected_seq != 0ULL) {
        encode_publish_result(out_p, STATUS_STALE_SEQ, 0, 0, 0, 0, 0, 0);
        return 40;
    }

    pos_entry.owner_key = owner;
    PublishedSlotState st{};
    st.owner_key = owner;
    st.slot = slot;
    st.seq = 1u;
    st.epoch = next_epoch_++;
    st.item_hash = (count == 0u) ? 0ULL : item_hash;
    st.meta_id = (count == 0u) ? 0u : meta_id;
    st.count = count;
    st.limit = limit;
    st.insert_mask = static_cast<uint8_t>(insert_mask & 0x3Fu);
    st.extract_mask = static_cast<uint8_t>(extract_mask & 0x3Fu);
    st.flags = flags;
    st.filter_item_hash = filter_item_hash;
    st.filter_meta_id = filter_meta_id;
    pos_entry.slots[slot] = st;

    encode_publish_result(out_p, STATUS_OK, st.seq, st.epoch, st.item_hash, st.meta_id, st.count, 0u);
    return 40;
}

int32_t BedrockPublishedSlotTable::handle_unpublish(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    if (in_p == nullptr || in_len < 28u || out_p == nullptr || out_cap < 1u) return -2;
    const uint64_t owner = marrow_load_u64_le(in_p + 0u);
    PublishedPosKey pk{
        marrow_load_i32_le(in_p + 8u),
        marrow_load_i32_le(in_p + 12u),
        marrow_load_i32_le(in_p + 16u),
        marrow_load_i32_le(in_p + 20u)
    };
    const uint16_t slot = marrow_load_u16_le(in_p + 24u);

    std::lock_guard<std::mutex> lk(mu_);
    auto pit = positions_.find(pk);
    if (pit == positions_.end() || pit->second.owner_key != owner) {
        out_p[0] = 0u;
        return 1;
    }
    bool removed = false;
    if (slot == SLOT_ALL) {
        removed = !pit->second.slots.empty();
        positions_.erase(pit);
    } else {
        removed = (pit->second.slots.erase(slot) > 0u);
        if (pit->second.slots.empty()) positions_.erase(pit);
    }
    out_p[0] = removed ? 1u : 0u;
    return 1;
}

int32_t BedrockPublishedSlotTable::handle_drain_deltas(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    if (in_p == nullptr || in_len < 12u || out_p == nullptr || out_cap < 8u) return -2;
    const uint64_t owner = marrow_load_u64_le(in_p + 0u);
    const uint32_t want = std::min<uint32_t>(marrow_load_u32_le(in_p + 8u), 64u);
    const uint32_t cap_slots = (out_cap - 8u) / 56u;
    const uint32_t max_n = std::min(want, cap_slots);

    std::lock_guard<std::mutex> lk(mu_);
    auto it = deltas_by_owner_.find(owner);
    uint32_t written = 0u;
    uint32_t rem = 0u;
    if (it != deltas_by_owner_.end()) {
        auto &q = it->second;
        while (written < max_n && !q.empty()) {
            const auto &d = q.front();
            uint8_t *dst = out_p + 8u + static_cast<size_t>(written) * 56u;
            marrow_store_u64_le(dst + 0u, d.seq);
            marrow_store_u64_le(dst + 8u, d.epoch);
            marrow_store_u64_le(dst + 16u, d.item_hash);
            marrow_store_i32_le(dst + 24u, d.dim);
            marrow_store_i32_le(dst + 28u, d.x);
            marrow_store_i32_le(dst + 32u, d.y);
            marrow_store_i32_le(dst + 36u, d.z);
            marrow_store_u32_le(dst + 40u, d.meta_id);
            marrow_store_i32_le(dst + 44u, d.delta);
            marrow_store_u32_le(dst + 48u, d.new_count);
            marrow_store_u16_le(dst + 52u, d.slot);
            dst[54u] = d.kind;
            dst[55u] = d.flags;
            q.pop_front();
            ++written;
        }
        rem = static_cast<uint32_t>(q.size());
        if (q.empty()) deltas_by_owner_.erase(it);
    }
    marrow_store_u32_le(out_p + 0u, written);
    marrow_store_u32_le(out_p + 4u, rem);
    return static_cast<int32_t>(8u + written * 56u);
}

int32_t BedrockPublishedSlotTable::handle_unload_owner(
    const uint8_t *in_p, uint32_t in_len, uint8_t * /*out_p*/, uint32_t /*out_cap*/
) {
    if (in_p == nullptr || in_len < 8u) return -2;
    const uint64_t owner = marrow_load_u64_le(in_p + 0u);
    std::lock_guard<std::mutex> lk(mu_);
    for (auto it = positions_.begin(); it != positions_.end(); ) {
        if (it->second.owner_key == owner) it = positions_.erase(it);
        else ++it;
    }
    return 0;
}

int32_t BedrockPublishedSlotTable::handle_unload_all(uint8_t * /*out_p*/, uint32_t /*out_cap*/) {
    std::lock_guard<std::mutex> lk(mu_);
    positions_.clear(); /* Retain undrained deltas across reload */
    return 0;
}

uint32_t BedrockPublishedSlotTable::hopper_insert(
    int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t face,
    uint64_t item_hash, uint32_t meta_id, uint32_t amount
) {
    if (face >= 6u || item_hash == 0ULL || amount == 0u) return 0u;
    const uint8_t fbit = static_cast<uint8_t>(1u << face);
    PublishedPosKey pk{dim, x, y, z};
    std::lock_guard<std::mutex> lk(mu_);
    auto pit = positions_.find(pk);
    if (pit == positions_.end()) return 0u;
    uint32_t moved_total = 0u;
    for (auto &kv : pit->second.slots) {
        if (moved_total >= amount) break;
        auto &st = kv.second;
        if ((st.insert_mask & fbit) == 0u) continue;
        if ((st.flags & 1u) != 0u && st.filter_item_hash != item_hash) continue;
        if ((st.flags & 4u) != 0u && st.filter_meta_id != meta_id) continue;
        if (meta_id != 0u && (st.flags & 2u) == 0u) continue;
        if (st.count > 0u && (st.item_hash != item_hash || st.meta_id != meta_id)) continue;
        uint32_t space = (st.count < st.limit) ? (st.limit - st.count) : 0u;
        if (space == 0u) continue;
        uint32_t take = std::min(amount - moved_total, space);
        st.item_hash = item_hash;
        st.meta_id = meta_id;
        st.count += take;
        st.seq += 1u;
        PublishedDeltaRecord rec{};
        rec.seq = st.seq;
        rec.epoch = st.epoch;
        rec.item_hash = item_hash;
        rec.dim = dim; rec.x = x; rec.y = y; rec.z = z;
        rec.meta_id = meta_id;
        rec.delta = static_cast<int32_t>(take);
        rec.new_count = st.count;
        rec.slot = st.slot;
        rec.kind = DELTA_INSERT;
        deltas_by_owner_[st.owner_key].push_back(rec);
        moved_total += take;
    }
    return moved_total;
}

uint32_t BedrockPublishedSlotTable::hopper_extract(
    int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t face,
    uint32_t max_amount, uint64_t *out_item_hash, uint32_t *out_meta_id
) {
    if (face >= 6u || max_amount == 0u) return 0u;
    const uint8_t fbit = static_cast<uint8_t>(1u << face);
    PublishedPosKey pk{dim, x, y, z};
    std::lock_guard<std::mutex> lk(mu_);
    auto pit = positions_.find(pk);
    if (pit == positions_.end()) return 0u;
    for (auto &kv : pit->second.slots) {
        auto &st = kv.second;
        if ((st.extract_mask & fbit) == 0u || st.count == 0u) continue;
        uint32_t take = std::min(max_amount, st.count);
        uint64_t ih = st.item_hash;
        uint32_t mi = st.meta_id;
        st.count -= take;
        if (st.count == 0u) {
            st.item_hash = 0ULL;
            st.meta_id = 0u;
        }
        st.seq += 1u;
        PublishedDeltaRecord rec{};
        rec.seq = st.seq;
        rec.epoch = st.epoch;
        rec.item_hash = ih;
        rec.dim = dim; rec.x = x; rec.y = y; rec.z = z;
        rec.meta_id = mi;
        rec.delta = -static_cast<int32_t>(take);
        rec.new_count = st.count;
        rec.slot = st.slot;
        rec.kind = DELTA_EXTRACT;
        deltas_by_owner_[st.owner_key].push_back(rec);
        if (out_item_hash != nullptr) *out_item_hash = ih;
        if (out_meta_id != nullptr) *out_meta_id = mi;
        return take;
    }
    return 0u;
}

uint8_t BedrockPublishedSlotTable::comparator_level(int32_t dim, int32_t x, int32_t y, int32_t z) const {
    PublishedPosKey pk{dim, x, y, z};
    std::lock_guard<std::mutex> lk(mu_);
    auto pit = positions_.find(pk);
    if (pit == positions_.end() || pit->second.slots.empty()) return 0u;
    double sum_ratio = 0.0;
    size_t non_empty = 0;
    for (const auto &kv : pit->second.slots) {
        if (kv.second.count > 0u && kv.second.limit > 0u) {
            sum_ratio += static_cast<double>(kv.second.count) / static_cast<double>(kv.second.limit);
            ++non_empty;
        }
    }
    if (non_empty == 0) return 0u;
    double avg = sum_ratio / static_cast<double>(pit->second.slots.size());
    int lvl = static_cast<int>(std::floor(avg * 14.0)) + 1;
    return static_cast<uint8_t>(std::clamp(lvl, 0, 15));
}

void BedrockPublishedSlotTable::clear_all() {
    std::lock_guard<std::mutex> lk(mu_);
    positions_.clear();
    deltas_by_owner_.clear();
}

/* ===========================================================================
 * 2. BedrockPortAndCraftBridge
 * =========================================================================== */

void BedrockPortAndCraftBridge::set_vanilla_container(
    int32_t dim, int32_t x, int32_t y, int32_t z, VanillaContainerMirror cont
) {
    std::lock_guard<std::mutex> lk(mu_);
    containers_[PublishedPosKey{dim, x, y, z}] = std::move(cont);
    ++transfer_gen_;
}

void BedrockPortAndCraftBridge::remove_vanilla_container(int32_t dim, int32_t x, int32_t y, int32_t z) {
    std::lock_guard<std::mutex> lk(mu_);
    containers_.erase(PublishedPosKey{dim, x, y, z});
    ++transfer_gen_;
}

void BedrockPortAndCraftBridge::register_recipe(BedrockRecipeRule rule) {
    std::lock_guard<std::mutex> lk(mu_);
    recipes_.push_back(std::move(rule));
}

void BedrockPortAndCraftBridge::set_beacon_level(int32_t dim, int32_t x, int32_t y, int32_t z, int32_t level) {
    std::lock_guard<std::mutex> lk(mu_);
    beacon_levels_[PublishedPosKey{dim, x, y, z}] = std::clamp(level, 0, 4);
}

std::pair<uint8_t, uint8_t> BedrockPortAndCraftBridge::get_sided_redstone(
    int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t face
) const {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = redstone_out_.find(PublishedPosKey{dim, x, y, z});
    if (it == redstone_out_.end()) return {uint8_t{0}, uint8_t{0}};
    if (face < 6u) {
        return {it->second.weak[face], it->second.strong[face]};
    }
    uint8_t w = 0u, s = 0u;
    for (int f = 0; f < 6; ++f) {
        w = std::max(w, it->second.weak[f]);
        s = std::max(s, it->second.strong[f]);
    }
    return {w, s};
}

bool BedrockPortAndCraftBridge::is_mod_item_port(
    int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t face
) const {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = mod_port_faces_.find(PublishedPosKey{dim, x, y, z});
    if (it == mod_port_faces_.end()) return false;
    if (face == 255u) return it->second != 0u;
    return face < 6u && (it->second & (1u << face)) != 0u;
}

int32_t BedrockPortAndCraftBridge::handle_port_info(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 17u || out_p == nullptr || out_cap < 24u) return -2;
    PublishedPosKey pk{
        marrow_load_i32_le(in_p + 0u), marrow_load_i32_le(in_p + 4u),
        marrow_load_i32_le(in_p + 8u), marrow_load_i32_le(in_p + 12u)
    };
    std::lock_guard<std::mutex> lk(mu_);
    std::memset(out_p, 0, 24u);
    auto cit = containers_.find(pk);
    if (cit == containers_.end()) {
        return 0;
    }
    /* Encode PortInfo reply (24 B): kind_mask=ITEM(1), slot_count, access=BOTH(3), generation */
    marrow_store_u32_le(out_p + 0u, 1u);
    marrow_store_u32_le(out_p + 4u, static_cast<uint32_t>(cit->second.slots.size()));
    out_p[8u] = 3u;
    marrow_store_u64_le(out_p + 16u, transfer_gen_);
    return 24;
}

int32_t BedrockPortAndCraftBridge::handle_container_info(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 20u || out_p == nullptr || out_cap < 16u) return -2;
    PublishedPosKey pk{
        marrow_load_i32_le(in_p + 0u), marrow_load_i32_le(in_p + 4u),
        marrow_load_i32_le(in_p + 8u), marrow_load_i32_le(in_p + 12u)
    };
    std::lock_guard<std::mutex> lk(mu_);
    std::memset(out_p, 0, 16u);
    auto it = containers_.find(pk);
    if (it == containers_.end()) return 16;

    out_p[0] = 1u;
    marrow_store_u32_le(out_p + 4u, static_cast<uint32_t>(it->second.slots.size()));
    marrow_store_u32_le(out_p + 8u, it->second.flags);
    uint32_t l_len = static_cast<uint32_t>(it->second.loot_table.size());
    marrow_store_u32_le(out_p + 12u, l_len);
    uint32_t copy_n = std::min(l_len, out_cap - 16u);
    if (copy_n > 0u) {
        std::memcpy(out_p + 16u, it->second.loot_table.data(), copy_n);
    }
    return static_cast<int32_t>(16u + copy_n);
}

int32_t BedrockPortAndCraftBridge::handle_container_slot_get(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 18u || out_p == nullptr || out_cap < 24u) return -2;
    PublishedPosKey pk{
        marrow_load_i32_le(in_p + 0u), marrow_load_i32_le(in_p + 4u),
        marrow_load_i32_le(in_p + 8u), marrow_load_i32_le(in_p + 12u)
    };
    uint16_t slot = marrow_load_u16_le(in_p + 16u);
    std::lock_guard<std::mutex> lk(mu_);
    std::memset(out_p, 0, 24u);
    auto it = containers_.find(pk);
    if (it == containers_.end() || slot >= it->second.slots.size()) return 24;
    const auto &s = it->second.slots[slot];
    marrow_store_u64_le(out_p + 0u, s.item_hash);
    marrow_store_u64_le(out_p + 8u, static_cast<uint64_t>(static_cast<int64_t>(s.count)));
    marrow_store_u64_le(out_p + 16u, static_cast<uint64_t>(s.meta_id));
    return 24;
}

int32_t BedrockPortAndCraftBridge::handle_container_slot_name(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 18u || out_p == nullptr || out_cap < 4u) return -2;
    PublishedPosKey pk{
        marrow_load_i32_le(in_p + 0u), marrow_load_i32_le(in_p + 4u),
        marrow_load_i32_le(in_p + 8u), marrow_load_i32_le(in_p + 12u)
    };
    uint16_t slot = marrow_load_u16_le(in_p + 16u);
    std::lock_guard<std::mutex> lk(mu_);
    auto it = containers_.find(pk);
    if (it == containers_.end() || slot >= it->second.slot_names.size()) {
        marrow_store_i32_le(out_p, -1);
        return 4;
    }
    const auto &nm = it->second.slot_names[slot];
    marrow_store_i32_le(out_p, static_cast<int32_t>(nm.size()));
    uint32_t copy_n = std::min<uint32_t>(static_cast<uint32_t>(nm.size()), out_cap - 4u);
    if (copy_n > 0u) std::memcpy(out_p + 4u, nm.data(), copy_n);
    return static_cast<int32_t>(4u + copy_n);
}

int32_t BedrockPortAndCraftBridge::handle_beacon_level(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 16u || out_p == nullptr || out_cap < 4u) return -2;
    PublishedPosKey pk{
        marrow_load_i32_le(in_p + 0u), marrow_load_i32_le(in_p + 4u),
        marrow_load_i32_le(in_p + 8u), marrow_load_i32_le(in_p + 12u)
    };
    std::lock_guard<std::mutex> lk(mu_);
    auto it = beacon_levels_.find(pk);
    marrow_store_i32_le(out_p, (it == beacon_levels_.end()) ? -1 : it->second);
    return 4;
}

int32_t BedrockPortAndCraftBridge::handle_storage_transfer_ex(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    /* Request (56 B): src(dim,x,y,z), dst(dim,x,y,z), sface(u8), dface(u8), sslot(u16), dslot(u16),
     * simulate(u8), pad(u8), item_hash(u64), meta_id(u32), amount(u32). */
    if (in_p == nullptr || in_len < 56u || out_p == nullptr || out_cap < 8u) return -2;
    PublishedPosKey src_pk{
        marrow_load_i32_le(in_p + 0u), marrow_load_i32_le(in_p + 4u),
        marrow_load_i32_le(in_p + 8u), marrow_load_i32_le(in_p + 12u)
    };
    PublishedPosKey dst_pk{
        marrow_load_i32_le(in_p + 16u), marrow_load_i32_le(in_p + 20u),
        marrow_load_i32_le(in_p + 24u), marrow_load_i32_le(in_p + 28u)
    };
    uint16_t sslot = marrow_load_u16_le(in_p + 34u);
    uint16_t dslot = marrow_load_u16_le(in_p + 36u);
    bool simulate  = (in_p[38u] != 0u);
    uint64_t item_filter = marrow_load_u64_le(in_p + 40u);
    uint32_t meta_filter = marrow_load_u32_le(in_p + 48u);
    int32_t  amount      = static_cast<int32_t>(marrow_load_u32_le(in_p + 52u));

    std::lock_guard<std::mutex> lk(mu_);
    auto sit = containers_.find(src_pk);
    auto dit = containers_.find(dst_pk);
    if (sit == containers_.end() || dit == containers_.end() || amount <= 0) {
        marrow_store_u64_le(out_p, 0ULL);
        return 8;
    }

    int32_t moved = 0;
    for (size_t si = 0; si < sit->second.slots.size() && moved < amount; ++si) {
        if (sslot != 0xFFFFu && si != sslot) continue;
        auto &s = sit->second.slots[si];
        if (s.count <= 0 || s.item_hash == 0ULL) continue;
        if (item_filter != 0ULL && (s.item_hash != item_filter || s.meta_id != meta_filter)) continue;

        for (size_t di = 0; di < dit->second.slots.size() && moved < amount && s.count > 0; ++di) {
            if (dslot != 0xFFFFu && di != dslot) continue;
            auto &d = dit->second.slots[di];
            if (d.count > 0 && (d.item_hash != s.item_hash || d.meta_id != s.meta_id)) continue;
            int32_t cap = (d.max_stack > 0) ? d.max_stack : 64;
            int32_t space = cap - d.count;
            if (space <= 0) continue;
            int32_t take = std::min({amount - moved, s.count, space});
            if (!simulate) {
                d.item_hash = s.item_hash;
                d.meta_id = s.meta_id;
                d.count += take;
                s.count -= take;
                if (s.count == 0) { s.item_hash = 0ULL; s.meta_id = 0u; }
                ++transfer_gen_;
            }
            moved += take;
            if (simulate) break;
        }
    }
    marrow_store_u64_le(out_p, static_cast<uint64_t>(static_cast<int64_t>(moved)));
    return 8;
}

int32_t BedrockPortAndCraftBridge::handle_redstone_set_sided(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    if (in_p == nullptr || in_len < 19u || out_p == nullptr || out_cap < 1u) return -2;
    PublishedPosKey pk{
        marrow_load_i32_le(in_p + 0u), marrow_load_i32_le(in_p + 4u),
        marrow_load_i32_le(in_p + 8u), marrow_load_i32_le(in_p + 12u)
    };
    uint8_t face   = in_p[16u];
    uint8_t weak   = std::min<uint8_t>(in_p[17u], 15u);
    uint8_t strong = std::min<uint8_t>(in_p[18u], 15u);

    std::lock_guard<std::mutex> lk(mu_);
    auto &sr = redstone_out_[pk];
    if (face < 6u) {
        sr.weak[face] = weak;
        sr.strong[face] = strong;
    } else if (face == 255u) {
        for (int f = 0; f < 6; ++f) {
            sr.weak[f] = weak;
            sr.strong[f] = strong;
        }
    } else {
        out_p[0] = 0u;
        return 1;
    }
    out_p[0] = 1u;
    return 1;
}

int32_t BedrockPortAndCraftBridge::handle_mod_item_port_mark(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    if (in_p == nullptr || in_len < 18u || out_p == nullptr || out_cap < 1u) return -2;
    PublishedPosKey pk{
        marrow_load_i32_le(in_p + 0u), marrow_load_i32_le(in_p + 4u),
        marrow_load_i32_le(in_p + 8u), marrow_load_i32_le(in_p + 12u)
    };
    uint8_t face = in_p[16u];
    uint8_t op   = in_p[17u]; /* 1=add, 0=remove */
    uint8_t mask = (face == 255u) ? 0x3Fu : (face < 6u ? static_cast<uint8_t>(1u << face) : 0u);

    std::lock_guard<std::mutex> lk(mu_);
    if (op != 0u) {
        mod_port_faces_[pk] = static_cast<uint8_t>(mod_port_faces_[pk] | mask);
    } else {
        auto it = mod_port_faces_.find(pk);
        if (it != mod_port_faces_.end()) {
            it->second = static_cast<uint8_t>(it->second & ~mask);
            if (it->second == 0u) mod_port_faces_.erase(it);
        }
    }
    out_p[0] = 1u;
    return 1;
}

int32_t BedrockPortAndCraftBridge::handle_match_crafting(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 152u || out_p == nullptr || out_cap < 168u) return -2;
    uint8_t w = in_p[4u];
    uint8_t h = in_p[5u];
    if (w == 0u || h == 0u || w > 3u || h > 3u) return -2;
    size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
    CraftStack grid[9]{};
    for (size_t i = 0; i < n; ++i) {
        const uint8_t *sp = in_p + 8u + i * 16u;
        grid[i].item_hash = marrow_load_u64_le(sp + 0u);
        grid[i].count     = marrow_load_i32_le(sp + 8u);
        grid[i].meta_id   = marrow_load_u32_le(sp + 12u);
    }

    std::memset(out_p, 0, 168u);
    std::lock_guard<std::mutex> lk(mu_);
    for (const auto &r : recipes_) {
        if (r.kind == BedrockRecipeRule::Kind::Transmute) {
            /* Match exact 2 non-empty slots: primary input (meta preserved) + material. */
            int in_idx = -1, mat_idx = -1, non_empty = 0;
            for (size_t i = 0; i < n; ++i) {
                if (grid[i].item_hash == 0ULL || grid[i].count <= 0) continue;
                ++non_empty;
                if (in_idx < 0 && grid[i].item_hash == r.transmute_input_hash) in_idx = static_cast<int>(i);
                else if (mat_idx < 0 && grid[i].item_hash == r.transmute_material_hash) mat_idx = static_cast<int>(i);
            }
            if (non_empty == 2 && in_idx >= 0 && mat_idx >= 0) {
                out_p[0] = 1u;
                marrow_store_u64_le(out_p + 8u, r.result_hash);
                marrow_store_i32_le(out_p + 16u, r.result_count);
                marrow_store_u32_le(out_p + 20u, grid[in_idx].meta_id); /* Transmute copies meta_id! */
                return 168;
            }
        } else if (r.kind == BedrockRecipeRule::Kind::Shapeless) {
            std::vector<uint64_t> present;
            for (size_t i = 0; i < n; ++i) {
                if (grid[i].item_hash != 0ULL && grid[i].count > 0) present.push_back(grid[i].item_hash);
            }
            std::vector<uint64_t> want = r.pattern_hashes;
            std::sort(present.begin(), present.end());
            std::sort(want.begin(), want.end());
            if (!want.empty() && present == want) {
                out_p[0] = 1u;
                marrow_store_u64_le(out_p + 8u, r.result_hash);
                marrow_store_i32_le(out_p + 16u, r.result_count);
                marrow_store_u32_le(out_p + 20u, 0u);
                return 168;
            }
        } else if (r.kind == BedrockRecipeRule::Kind::Shaped) {
            if (r.width == 0u || r.height == 0u || r.width > w || r.height > h) continue;
            if (r.pattern_hashes.size() != static_cast<size_t>(r.width) * r.height) continue;
            for (uint8_t oy = 0; oy <= h - r.height; ++oy) {
                for (uint8_t ox = 0; ox <= w - r.width; ++ox) {
                    bool ok = true;
                    for (uint8_t gy = 0; gy < h && ok; ++gy) {
                        for (uint8_t gx = 0; gx < w && ok; ++gx) {
                            uint64_t got = (grid[gy * w + gx].count > 0) ? grid[gy * w + gx].item_hash : 0ULL;
                            uint64_t exp = 0ULL;
                            if (gx >= ox && gx < ox + r.width && gy >= oy && gy < oy + r.height) {
                                exp = r.pattern_hashes[(gy - oy) * r.width + (gx - ox)];
                            }
                            if (got != exp) ok = false;
                        }
                    }
                    if (ok) {
                        out_p[0] = 1u;
                        marrow_store_u64_le(out_p + 8u, r.result_hash);
                        marrow_store_i32_le(out_p + 16u, r.result_count);
                        marrow_store_u32_le(out_p + 20u, 0u);
                        return 168;
                    }
                }
            }
        }
    }
    return 168;
}

void BedrockPortAndCraftBridge::write_crf1_input(
    uint8_t *crf1_512, uint8_t w, uint8_t h, uint64_t recipe_hash,
    const CraftStack *slots, size_t slot_count
) {
    if (crf1_512 == nullptr) return;
    std::memset(crf1_512, 0, 512u);
    marrow_store_u32_le(crf1_512 + 0u, 0x31465243u); /* "CRF1" */
    marrow_store_u32_le(crf1_512 + 4u, 1u);
    crf1_512[8u] = w;
    crf1_512[9u] = h;
    marrow_store_u64_le(crf1_512 + 16u, recipe_hash);
    size_t n = std::min<size_t>(slot_count, 9u);
    for (size_t i = 0; i < n; ++i) {
        uint8_t *dst = crf1_512 + 24u + i * 16u;
        marrow_store_u64_le(dst + 0u, slots[i].item_hash);
        marrow_store_i32_le(dst + 8u, slots[i].count);
        marrow_store_u32_le(dst + 12u, slots[i].meta_id);
    }
}

bool BedrockPortAndCraftBridge::read_crf1_result(
    const uint8_t *crf1_512, CraftStack &out_result, std::vector<CraftStack> &out_remainders
) {
    out_result = CraftStack{};
    out_remainders.clear();
    if (crf1_512 == nullptr || crf1_512[10u] != 1u) return false;
    out_result.item_hash = marrow_load_u64_le(crf1_512 + 168u);
    out_result.count     = marrow_load_i32_le(crf1_512 + 176u);
    out_result.meta_id   = marrow_load_u32_le(crf1_512 + 180u);
    if (crf1_512[11u] != 0u) {
        size_t n = static_cast<size_t>(crf1_512[8u]) * static_cast<size_t>(crf1_512[9u]);
        n = std::min<size_t>(n, 9u);
        out_remainders.resize(n);
        for (size_t i = 0; i < n; ++i) {
            const uint8_t *sp = crf1_512 + 184u + i * 16u;
            out_remainders[i].item_hash = marrow_load_u64_le(sp + 0u);
            out_remainders[i].count     = marrow_load_i32_le(sp + 8u);
            out_remainders[i].meta_id   = marrow_load_u32_le(sp + 12u);
        }
    }
    return out_result.item_hash != 0ULL && out_result.count > 0;
}

/* ===========================================================================
 * 3. BedrockClientVfxBridge
 * =========================================================================== */

void BedrockClientVfxBridge::reset_tick_budget() noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    tick_spawned_ = 0u;
}

bool BedrockClientVfxBridge::on_vanilla_particle(
    uint64_t particle_hash, uint64_t source_entity, uint64_t source_type_hash,
    int32_t source_size, uint32_t block_state_id, uint32_t tint_rgba,
    uint8_t source_kind, double x, double y, double z, double vx, double vy, double vz
) {
    std::lock_guard<std::mutex> lk(mu_);
    bool suppressed = false;
    for (auto &kv : filters_) {
        auto &f = kv.second;
        if (f.mode == 0u || f.hashes.empty()) continue;
        if (f.scope != 0u) {
            if (source_kind == 1u && (f.scope & 1u) == 0u) continue;
            if (source_kind == 2u && (f.scope & 2u) == 0u) continue;
        }
        if (f.src_type_hash != 0ULL && f.src_type_hash != source_type_hash) continue;
        if (std::find(f.hashes.begin(), f.hashes.end(), particle_hash) == f.hashes.end()) continue;
        suppressed = true;
        if (f.mode == 2u) { /* INTERCEPT */
            std::array<uint8_t, 96> rec{};
            uint64_t seq = ++intercept_seq_;
            marrow_store_u64_le(rec.data() + 0u, seq);
            marrow_store_u64_le(rec.data() + 8u, particle_hash);
            marrow_store_u64_le(rec.data() + 16u, source_entity);
            marrow_store_u64_le(rec.data() + 24u, source_type_hash);
            marrow_store_i32_le(rec.data() + 32u, source_size);
            marrow_store_u32_le(rec.data() + 36u, block_state_id);
            marrow_store_u32_le(rec.data() + 40u, tint_rgba);
            rec[44u] = source_kind;
            store_f64(rec.data() + 48u, x);
            store_f64(rec.data() + 56u, y);
            store_f64(rec.data() + 64u, z);
            store_f64(rec.data() + 72u, vx);
            store_f64(rec.data() + 80u, vy);
            store_f64(rec.data() + 88u, vz);
            if (f.intercepted.size() >= INTERCEPT_RING_CAP) f.intercepted.pop_front();
            f.intercepted.push_back(rec);
        }
    }
    return suppressed;
}

void BedrockClientVfxBridge::push_client_damage_event(
    uint8_t kind, uint32_t flags, uint64_t target_id,
    uint64_t target_type_hash, uint64_t target_variant_hash,
    double tx, double ty, double tz, float bb_height,
    float weapon_dmg, uint64_t attacker_id, uint64_t direct_id,
    uint64_t damage_type_hash, uint64_t weapon_hash
) {
    std::lock_guard<std::mutex> lk(mu_);
    uint64_t seq = ++dmg_seq_;
    std::array<uint8_t, 104> rec{};
    marrow_store_u64_le(rec.data() + 0u, seq);
    rec[8u] = kind;
    marrow_store_u32_le(rec.data() + 12u, flags);
    marrow_store_u64_le(rec.data() + 16u, target_id);
    marrow_store_u64_le(rec.data() + 24u, target_type_hash);
    marrow_store_u64_le(rec.data() + 32u, target_variant_hash);
    store_f64(rec.data() + 40u, tx);
    store_f64(rec.data() + 48u, ty);
    store_f64(rec.data() + 56u, tz);
    store_f32(rec.data() + 64u, bb_height);
    store_f32(rec.data() + 68u, weapon_dmg);
    marrow_store_u64_le(rec.data() + 72u, attacker_id);
    marrow_store_u64_le(rec.data() + 80u, direct_id);
    marrow_store_u64_le(rec.data() + 88u, damage_type_hash);
    marrow_store_u64_le(rec.data() + 96u, weapon_hash);
    if (dmg_ring_.size() >= DAMAGE_RING_CAP) dmg_ring_.pop_front();
    dmg_ring_.emplace_back(seq, rec);
}

void BedrockClientVfxBridge::push_client_block_event(
    int32_t dim, int32_t x, int32_t y, int32_t z,
    uint32_t state_id, uint8_t kind, uint8_t face, uint16_t flags
) {
    std::lock_guard<std::mutex> lk(mu_);
    uint64_t seq = ++blk_seq_;
    std::array<uint8_t, 32> rec{};
    marrow_store_u64_le(rec.data() + 0u, seq);
    marrow_store_i32_le(rec.data() + 8u, dim);
    marrow_store_i32_le(rec.data() + 12u, x);
    marrow_store_i32_le(rec.data() + 16u, y);
    marrow_store_i32_le(rec.data() + 20u, z);
    marrow_store_u32_le(rec.data() + 24u, state_id);
    rec[28u] = kind;
    rec[29u] = face;
    marrow_store_u16_le(rec.data() + 30u, flags);
    if (blk_ring_.size() >= BLOCK_EV_RING_CAP) blk_ring_.pop_front();
    blk_ring_.emplace_back(seq, rec);
}

void BedrockClientVfxBridge::set_heightmap(int32_t dim, int32_t x, int32_t z, uint8_t kind, int32_t y) {
    std::lock_guard<std::mutex> lk(mu_);
    heightmaps_[hash_key_4i32(dim, x, z, static_cast<int32_t>(kind), 0x484D415030303031ULL)] = y;
}

void BedrockClientVfxBridge::set_biome_climate(int32_t dim, int32_t cx, int32_t cz, const BedrockBiomeClimate &c) {
    std::lock_guard<std::mutex> lk(mu_);
    biomes_[hash_key_4i32(dim, cx, cz, 0, 0x42494F4D434C494DULL)] = c;
}

void BedrockClientVfxBridge::set_entity_visual_meta(uint64_t entity_id, uint64_t variant_hash, int32_t size, uint32_t flags) {
    std::lock_guard<std::mutex> lk(mu_);
    entity_vis_[entity_id] = EntityVisual{variant_hash, size, flags};
}

void BedrockClientVfxBridge::set_item_attribute_modifier(uint64_t item_hash, uint64_t attr_hash, uint8_t slot, double value) {
    std::lock_guard<std::mutex> lk(mu_);
    uint64_t k = hash_key_2(item_hash, attr_hash ^ (static_cast<uint64_t>(slot) << 56u), 0x4941545452303031ULL);
    item_attrs_[k] = value;
}

int32_t BedrockClientVfxBridge::handle_spawn_client_particle(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    if (in_p == nullptr || in_len != 72u || out_p == nullptr || out_cap < 1u) return -2;
    uint32_t flags = marrow_load_u32_le(in_p + 64u);
    if ((flags & ~0x1Fu) != 0u) { out_p[0] = 0u; return 1; }
    uint32_t kind_bits = flags & (1u | 4u | 8u);
    if ((kind_bits & (kind_bits - 1u)) != 0u) { out_p[0] = 0u; return 1; }

    SpawnedClientParticle p{};
    p.particle_hash = marrow_load_u64_le(in_p + 0u);
    p.x  = load_f64(in_p + 8u);  p.y  = load_f64(in_p + 16u); p.z  = load_f64(in_p + 24u);
    p.vx = load_f64(in_p + 32u); p.vy = load_f64(in_p + 40u); p.vz = load_f64(in_p + 48u);
    p.extra = marrow_load_u64_le(in_p + 56u);
    p.flags = flags;
    if (!std::isfinite(p.x) || !std::isfinite(p.y) || !std::isfinite(p.z) ||
        !std::isfinite(p.vx) || !std::isfinite(p.vy) || !std::isfinite(p.vz)) {
        out_p[0] = 0u;
        return 1;
    }

    std::lock_guard<std::mutex> lk(mu_);
    if (tick_spawned_ >= MAX_PARTICLES_PER_TICK) {
        out_p[0] = 0u;
        return 1;
    }
    ++tick_spawned_;
    spawned_.push_back(p);
    out_p[0] = 1u;
    return 1;
}

int32_t BedrockClientVfxBridge::handle_set_particle_filter(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    if (in_p == nullptr || in_len < 20u || out_p == nullptr || out_cap < 1u) return -2;
    uint32_t mod_slot = marrow_load_u32_le(in_p + 0u);
    uint8_t  mode     = in_p[4u];
    uint8_t  scope    = in_p[5u];
    uint16_t cnt      = marrow_load_u16_le(in_p + 6u);
    uint64_t src_type = marrow_load_u64_le(in_p + 12u);
    if (mode > 2u || (scope & ~0x3u) != 0u || cnt > 128u || 20u + cnt * 8u != in_len) {
        out_p[0] = 0u;
        return 1;
    }
    std::lock_guard<std::mutex> lk(mu_);
    if (mode == 0u || cnt == 0u) {
        filters_.erase(mod_slot);
    } else {
        auto &f = filters_[mod_slot];
        f.mode = mode;
        f.scope = scope;
        f.src_type_hash = src_type;
        f.hashes.resize(cnt);
        for (uint16_t i = 0; i < cnt; ++i) {
            f.hashes[i] = marrow_load_u64_le(in_p + 20u + static_cast<size_t>(i) * 8u);
        }
    }
    out_p[0] = 1u;
    return 1;
}

int32_t BedrockClientVfxBridge::handle_poll_intercepted_particles(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    if (in_p == nullptr || in_len < 8u || out_p == nullptr || out_cap < 4u) return -2;
    uint32_t mod_slot = marrow_load_u32_le(in_p + 0u);
    uint32_t want     = std::min<uint32_t>(marrow_load_u32_le(in_p + 4u), (out_cap - 4u) / 96u);
    want = std::min<uint32_t>(want, 64u);

    std::lock_guard<std::mutex> lk(mu_);
    uint32_t n = 0u;
    auto it = filters_.find(mod_slot);
    if (it != filters_.end()) {
        auto &q = it->second.intercepted;
        while (n < want && !q.empty()) {
            std::memcpy(out_p + 4u + static_cast<size_t>(n) * 96u, q.front().data(), 96u);
            q.pop_front();
            ++n;
        }
    }
    marrow_store_u32_le(out_p, n);
    return static_cast<int32_t>(4u + n * 96u);
}

int32_t BedrockClientVfxBridge::handle_clear_filter_slot(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    if (in_p == nullptr || in_len < 4u || out_p == nullptr || out_cap < 1u) return -2;
    uint32_t mod_slot = marrow_load_u32_le(in_p + 0u);
    std::lock_guard<std::mutex> lk(mu_);
    filters_.erase(mod_slot);
    out_p[0] = 1u;
    return 1;
}

int32_t BedrockClientVfxBridge::handle_block_tint_at(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 24u || out_p == nullptr || out_cap < 5u) return -2;
    int32_t dim = marrow_load_i32_le(in_p + 0u);
    int32_t x   = marrow_load_i32_le(in_p + 8u);
    int32_t z   = marrow_load_i32_le(in_p + 16u);
    uint8_t tint_idx = in_p[20u];
    std::lock_guard<std::mutex> lk(mu_);
    auto it = biomes_.find(hash_key_4i32(dim, x >> 4, z >> 4, 0, 0x42494F4D434C494DULL));
    uint32_t rgb = (it != biomes_.end())
        ? ((tint_idx == 1u) ? it->second.foliage_rgb : it->second.grass_rgb)
        : 0x91BD59u;
    out_p[0] = 1u;
    marrow_store_u32_le(out_p + 1u, rgb & 0x00FFFFFFu);
    return 5;
}

int32_t BedrockClientVfxBridge::handle_client_damage_events(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 12u || out_p == nullptr || out_cap < 4u) return -2;
    uint64_t after_seq = marrow_load_u64_le(in_p + 0u);
    uint32_t want = std::min<uint32_t>(marrow_load_u32_le(in_p + 8u), (out_cap - 4u) / 104u);
    std::lock_guard<std::mutex> lk(mu_);
    uint32_t n = 0u;
    for (const auto &entry : dmg_ring_) {
        if (entry.first <= after_seq) continue;
        if (n >= want) break;
        std::memcpy(out_p + 4u + static_cast<size_t>(n) * 104u, entry.second.data(), 104u);
        ++n;
    }
    marrow_store_u32_le(out_p, n);
    return static_cast<int32_t>(4u + n * 104u);
}

int32_t BedrockClientVfxBridge::handle_client_block_events(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 12u || out_p == nullptr || out_cap < 4u) return -2;
    uint64_t after_seq = marrow_load_u64_le(in_p + 0u);
    uint32_t want = std::min<uint32_t>(marrow_load_u32_le(in_p + 8u), (out_cap - 4u) / 32u);
    std::lock_guard<std::mutex> lk(mu_);
    uint32_t n = 0u;
    for (const auto &entry : blk_ring_) {
        if (entry.first <= after_seq) continue;
        if (n >= want) break;
        std::memcpy(out_p + 4u + static_cast<size_t>(n) * 32u, entry.second.data(), 32u);
        ++n;
    }
    marrow_store_u32_le(out_p, n);
    return static_cast<int32_t>(4u + n * 32u);
}

int32_t BedrockClientVfxBridge::handle_heightmap_y(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 16u || out_p == nullptr || out_cap < 5u) return -2;
    int32_t dim  = marrow_load_i32_le(in_p + 0u);
    int32_t x    = marrow_load_i32_le(in_p + 4u);
    int32_t z    = marrow_load_i32_le(in_p + 8u);
    uint8_t kind = in_p[12u];
    std::lock_guard<std::mutex> lk(mu_);
    auto it = heightmaps_.find(hash_key_4i32(dim, x, z, static_cast<int32_t>(kind), 0x484D415030303031ULL));
    if (it == heightmaps_.end()) {
        out_p[0] = 0u;
        return 5;
    }
    out_p[0] = 1u;
    marrow_store_i32_le(out_p + 1u, it->second);
    return 5;
}

int32_t BedrockClientVfxBridge::handle_biome_climate_at(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 16u || out_p == nullptr || out_cap < 41u) return -2;
    int32_t dim = marrow_load_i32_le(in_p + 0u);
    int32_t x   = marrow_load_i32_le(in_p + 4u);
    int32_t z   = marrow_load_i32_le(in_p + 12u);
    std::lock_guard<std::mutex> lk(mu_);
    BedrockBiomeClimate c{};
    c.biome_hash = marrow_id_hash("minecraft:plains");
    auto it = biomes_.find(hash_key_4i32(dim, x >> 4, z >> 4, 0, 0x42494F4D434C494DULL));
    if (it != biomes_.end()) c = it->second;

    std::memset(out_p, 0, 41u);
    out_p[0] = 1u;
    uint8_t *dst = out_p + 1u;
    dst[0] = c.precip;
    dst[1] = c.flags;
    store_f32(dst + 4u, c.base_temp);
    marrow_store_i32_le(dst + 8u, c.sea_level);
    marrow_store_u32_le(dst + 12u, c.water_rgb & 0x00FFFFFFu);
    marrow_store_u32_le(dst + 16u, c.foliage_rgb & 0x00FFFFFFu);
    marrow_store_u32_le(dst + 20u, c.grass_rgb & 0x00FFFFFFu);
    marrow_store_u32_le(dst + 24u, c.dry_foliage_rgb & 0x00FFFFFFu);
    marrow_store_u64_le(dst + 32u, c.biome_hash);
    return 41;
}

int32_t BedrockClientVfxBridge::handle_entity_visual_meta(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 8u || out_p == nullptr || out_cap < 17u) return -2;
    uint64_t eid = marrow_load_u64_le(in_p);
    std::lock_guard<std::mutex> lk(mu_);
    auto it = entity_vis_.find(eid);
    if (it == entity_vis_.end()) {
        out_p[0] = 0u;
        return 17;
    }
    out_p[0] = 1u;
    marrow_store_u64_le(out_p + 1u, it->second.variant_hash);
    marrow_store_i32_le(out_p + 9u, it->second.size);
    marrow_store_u32_le(out_p + 13u, it->second.flags);
    return 17;
}

int32_t BedrockClientVfxBridge::handle_item_attribute_modifier(
    const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) const {
    if (in_p == nullptr || in_len < 24u || out_p == nullptr || out_cap < 9u) return -2;
    uint64_t item_hash = marrow_load_u64_le(in_p + 0u);
    uint8_t  slot      = in_p[12u];
    uint64_t attr_hash = marrow_load_u64_le(in_p + 16u);
    std::lock_guard<std::mutex> lk(mu_);
    auto find_val = [&](uint8_t sl) -> std::optional<double> {
        uint64_t k = hash_key_2(item_hash, attr_hash ^ (static_cast<uint64_t>(sl) << 56u), 0x4941545452303031ULL);
        auto it = item_attrs_.find(k);
        if (it == item_attrs_.end()) return std::nullopt;
        return it->second;
    };
    auto val = find_val(slot);
    if (!val.has_value() && slot != 255u) val = find_val(255u);
    if (!val.has_value()) {
        out_p[0] = 0u;
        return 9;
    }
    out_p[0] = 1u;
    store_f64(out_p + 1u, *val);
    return 9;
}

std::vector<SpawnedClientParticle> BedrockClientVfxBridge::drain_spawned_particles() {
    std::lock_guard<std::mutex> lk(mu_);
    std::vector<SpawnedClientParticle> out;
    out.swap(spawned_);
    return out;
}

/* ===========================================================================
 * 4. BedrockTooltipBridge (HQ 14..22)
 * =========================================================================== */

void BedrockTooltipBridge::begin_session(
    uint64_t item_hash, uint32_t meta_id, uint32_t count,
    uint32_t flags, int32_t container_id, int32_t slot_index,
    int32_t mouse_x, int32_t mouse_y, uint8_t kind
) {
    std::lock_guard<std::mutex> lk(mu_);
    cur_ = TooltipSession{};
    cur_.active = true;
    marrow_store_u64_le(cur_.context56 + 0u, item_hash);
    marrow_store_u32_le(cur_.context56 + 8u, meta_id);
    marrow_store_u32_le(cur_.context56 + 12u, count);
    marrow_store_u32_le(cur_.context56 + 16u, flags);
    marrow_store_i32_le(cur_.context56 + 20u, container_id);
    marrow_store_i32_le(cur_.context56 + 24u, slot_index);
    marrow_store_i32_le(cur_.context56 + 28u, mouse_x);
    marrow_store_i32_le(cur_.context56 + 32u, mouse_y);
    cur_.context56[36u] = kind;
}

TooltipSession BedrockTooltipBridge::end_session() {
    std::lock_guard<std::mutex> lk(mu_);
    TooltipSession out = std::move(cur_);
    cur_ = TooltipSession{};
    return out;
}

void BedrockTooltipBridge::register_vanilla_tooltip(
    uint64_t item_hash, const std::vector<TooltipStyledLine> &lines
) {
    std::lock_guard<std::mutex> lk(mu_);
    vanilla_lines_[item_hash] = lines;
}

void BedrockTooltipBridge::record_placement(
    uint32_t slot_tag, int32_t x, int32_t y, int32_t w, int32_t h, int32_t screen_w, int32_t screen_h
) {
    std::lock_guard<std::mutex> lk(mu_);
    std::array<uint8_t, 32> p{};
    marrow_store_i32_le(p.data() + 0u, x);
    marrow_store_i32_le(p.data() + 4u, y);
    marrow_store_i32_le(p.data() + 8u, w);
    marrow_store_i32_le(p.data() + 12u, h);
    marrow_store_i32_le(p.data() + 16u, screen_w);
    marrow_store_i32_le(p.data() + 20u, screen_h);
    marrow_store_u32_le(p.data() + 24u, slot_tag);
    placements_[slot_tag] = p;
}

int64_t BedrockTooltipBridge::handle_tooltip_context(uint8_t *out_p, int32_t out_cap) const {
    if (out_p == nullptr || out_cap < 56) return -1;
    std::lock_guard<std::mutex> lk(mu_);
    if (!cur_.active) return -1;
    std::memcpy(out_p, cur_.context56, 56u);
    return 56;
}

int64_t BedrockTooltipBridge::handle_tooltip_suppress(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    if (in_p == nullptr || in_len < 4 || out_p == nullptr || out_cap < 1) return -1;
    std::lock_guard<std::mutex> lk(mu_);
    if (!cur_.active) { out_p[0] = 0u; return 1; }
    cur_.suppress_mask |= (marrow_load_u32_le(in_p) & 0x1Fu);
    out_p[0] = 1u;
    return 1;
}

int64_t BedrockTooltipBridge::handle_tooltip_add_line(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    if (in_p == nullptr || in_len < 8 || out_p == nullptr || out_cap < 1) return -1;
    uint32_t argb  = marrow_load_u32_le(in_p + 0u);
    uint8_t  flags = in_p[4u];
    uint16_t tlen  = marrow_load_u16_le(in_p + 6u);
    if (8 + tlen != in_len || tlen > 512u) { out_p[0] = 0u; return 1; }
    std::lock_guard<std::mutex> lk(mu_);
    if (!cur_.active || cur_.lines.size() >= 64u) { out_p[0] = 0u; return 1; }
    TooltipStyledLine l{argb, flags, std::string(reinterpret_cast<const char *>(in_p + 8u), tlen)};
    if ((flags & 0x40u) != 0u && !cur_.lines.empty()) {
        cur_.lines.insert(cur_.lines.begin() + 1, std::move(l));
    } else {
        cur_.lines.push_back(std::move(l));
    }
    out_p[0] = 1u;
    return 1;
}

int64_t BedrockTooltipBridge::handle_tooltip_add_component(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    if (in_p == nullptr || in_len < 8 || out_p == nullptr || out_cap < 4) return -1;
    uint32_t clen = marrow_load_u32_le(in_p + 4u);
    if (8u + clen != static_cast<uint32_t>(in_len) || clen > 16384u) {
        marrow_store_u32_le(out_p, 0u);
        return 4;
    }
    std::lock_guard<std::mutex> lk(mu_);
    if (!cur_.active || cur_.components.size() >= 16u) {
        marrow_store_u32_le(out_p, 0u);
        return 4;
    }
    cur_.components.emplace_back(in_p, in_p + in_len);
    uint32_t tag = cur_.next_slot_tag++;
    marrow_store_u32_le(out_p, tag);
    return 4;
}

int64_t BedrockTooltipBridge::handle_tooltip_set_name(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    if (in_p == nullptr || in_len < 8 || out_p == nullptr || out_cap < 1) return -1;
    uint32_t argb  = marrow_load_u32_le(in_p + 0u);
    uint8_t  flags = in_p[4u];
    uint16_t tlen  = marrow_load_u16_le(in_p + 6u);
    if (tlen == 0u || 8 + tlen != in_len || tlen > 256u) { out_p[0] = 0u; return 1; }
    std::lock_guard<std::mutex> lk(mu_);
    if (!cur_.active) { out_p[0] = 0u; return 1; }
    cur_.name_argb = argb;
    cur_.name_flags = flags;
    cur_.name_override.assign(reinterpret_cast<const char *>(in_p + 8u), tlen);
    out_p[0] = 1u;
    return 1;
}

int64_t BedrockTooltipBridge::handle_tooltip_placed_rect(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) const {
    if (in_p == nullptr || in_len < 4 || out_p == nullptr || out_cap < 32) return -1;
    uint32_t tag = marrow_load_u32_le(in_p);
    std::lock_guard<std::mutex> lk(mu_);
    auto it = placements_.find(tag);
    if (it == placements_.end()) return -1;
    std::memcpy(out_p, it->second.data(), 32u);
    return 32;
}

int64_t BedrockTooltipBridge::handle_tooltip_lock_slot(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    if (in_p == nullptr || in_len < 20 || out_p == nullptr || out_cap < 1) return -1;
    std::lock_guard<std::mutex> lk(mu_);
    locked_ = (in_p[0] != 0u);
    locked_container_ = marrow_load_i32_le(in_p + 4u);
    locked_slot_ = marrow_load_i32_le(in_p + 8u);
    out_p[0] = 1u;
    return 1;
}

int64_t BedrockTooltipBridge::handle_item_tooltip_lines(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) const {
    if (in_p == nullptr || in_len < 16 || out_p == nullptr || out_cap < 8) return -1;
    uint64_t item_hash = marrow_load_u64_le(in_p + 0u);
    std::lock_guard<std::mutex> lk(mu_);
    auto it = vanilla_lines_.find(item_hash);
    if (it == vanilla_lines_.end()) return -1;

    /* Encode: total_bytes(u32) + stream[count(u16), flags(u16), lines...] */
    std::vector<uint8_t> stream;
    stream.resize(4u, 0u);
    uint16_t cnt = 0u;
    uint16_t hdr_flags = 0u;
    for (const auto &l : it->second) {
        if (cnt >= 64u || stream.size() + 8u + l.text.size() > static_cast<size_t>(out_cap - 4)) {
            hdr_flags |= 1u; /* TRUNCATED */
            break;
        }
        size_t pos = stream.size();
        stream.resize(pos + 8u + l.text.size());
        marrow_store_u32_le(stream.data() + pos + 0u, l.argb);
        stream[pos + 4u] = l.flags;
        stream[pos + 5u] = 0u;
        marrow_store_u16_le(stream.data() + pos + 6u, static_cast<uint16_t>(l.text.size()));
        if (!l.text.empty()) std::memcpy(stream.data() + pos + 8u, l.text.data(), l.text.size());
        ++cnt;
    }
    marrow_store_u16_le(stream.data() + 0u, cnt);
    marrow_store_u16_le(stream.data() + 2u, hdr_flags);

    marrow_store_u32_le(out_p + 0u, static_cast<uint32_t>(stream.size()));
    std::memcpy(out_p + 4u, stream.data(), stream.size());
    return static_cast<int64_t>(4u + stream.size());
}

int64_t BedrockTooltipBridge::handle_tooltip_show_item(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    if (in_p == nullptr || in_len < 24 || out_p == nullptr || out_cap < 1) return -1;
    std::lock_guard<std::mutex> lk(mu_);
    show_item_hash_  = marrow_load_u64_le(in_p + 0u);
    show_item_meta_  = marrow_load_u32_le(in_p + 8u);
    show_item_count_ = marrow_load_u32_le(in_p + 12u);
    show_item_x_     = marrow_load_i32_le(in_p + 16u);
    show_item_y_     = marrow_load_i32_le(in_p + 20u);
    show_item_pending_ = (show_item_hash_ != 0ULL && show_item_count_ > 0u);
    out_p[0] = show_item_pending_ ? 1u : 0u;
    return 1;
}

bool BedrockTooltipBridge::has_locked_slot() const noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    return locked_;
}

bool BedrockTooltipBridge::has_pending_show_item() const noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    return show_item_pending_;
}

/* ===========================================================================
 * 5. BedrockAssetTranslator (HQ 25..26 + MLC2 + MRB1 + block_class_name)
 * =========================================================================== */

void BedrockAssetTranslator::set_vanilla_rp_dir(std::string dir) {
    std::lock_guard<std::mutex> lk(mu_);
    vanilla_rp_dir_ = std::move(dir);
    vanilla_icon_index_built_ = false;
    vanilla_icon_relpaths_.clear();
    ++data_revision_;
}

void BedrockAssetTranslator::set_vanilla_bp_dir(std::string dir) {
    std::lock_guard<std::mutex> lk(mu_);
    vanilla_bp_dir_ = std::move(dir);
    ++data_revision_;
}

void BedrockAssetTranslator::add_overlay_resource(
    uint8_t domain, const std::string &canonical_id, std::vector<uint8_t> bytes
) {
    std::lock_guard<std::mutex> lk(mu_);
    auto &map_ref = (domain == 0u) ? server_layers_ : client_layers_;
    map_ref[canonical_id].push_back(std::move(bytes));
    ++data_revision_;
}

bool BedrockAssetTranslator::list_brarchive_entries(
    const std::string &archive_path, std::vector<std::string> &out_names
) {
    out_names.clear();
    std::ifstream ifs(archive_path, std::ios::binary | std::ios::ate);
    if (!ifs) return false;
    const std::streamoff fsize = ifs.tellg();
    if (fsize < 16) return false;
    ifs.seekg(0, std::ios::beg);

    uint8_t hdr[16]{};
    if (!ifs.read(reinterpret_cast<char *>(hdr), 16)) return false;
    const uint64_t magic = marrow_load_u64_le(hdr + 0u);
    const uint32_t count = marrow_load_u32_le(hdr + 8u);
    const uint32_t ver   = marrow_load_u32_le(hdr + 12u);
    if (magic != BRARCHIVE_MAGIC || ver != 1u || count > 65536u) return false;

    const uint64_t table_bytes = static_cast<uint64_t>(count) * 256u;
    if (16u + table_bytes > static_cast<uint64_t>(fsize)) return false;

    std::vector<uint8_t> tbl(static_cast<size_t>(table_bytes));
    if (table_bytes > 0u && !ifs.read(reinterpret_cast<char *>(tbl.data()), static_cast<std::streamsize>(table_bytes))) {
        return false;
    }
    out_names.reserve(count);
    for (uint32_t i = 0; i < count; ++i) {
        const uint8_t *ent = tbl.data() + static_cast<size_t>(i) * 256u;
        uint8_t nlen = ent[0];
        if (nlen == 0u || nlen > 247u) continue;
        out_names.emplace_back(reinterpret_cast<const char *>(ent + 1u), nlen);
    }
    return true;
}

bool BedrockAssetTranslator::read_brarchive_entry(
    const std::string &archive_path, const std::string &entry_name,
    std::vector<uint8_t> &out_bytes
) {
    out_bytes.clear();
    if (entry_name.empty() || entry_name.size() > 247u) return false;
    std::ifstream ifs(archive_path, std::ios::binary | std::ios::ate);
    if (!ifs) return false;
    const std::streamoff fsize = ifs.tellg();
    if (fsize < 16) return false;
    ifs.seekg(0, std::ios::beg);

    uint8_t hdr[16]{};
    if (!ifs.read(reinterpret_cast<char *>(hdr), 16)) return false;
    const uint64_t magic = marrow_load_u64_le(hdr + 0u);
    const uint32_t count = marrow_load_u32_le(hdr + 8u);
    const uint32_t ver   = marrow_load_u32_le(hdr + 12u);
    if (magic != BRARCHIVE_MAGIC || ver != 1u || count > 65536u) return false;

    const uint64_t data_base = 16u + static_cast<uint64_t>(count) * 256u;
    if (data_base > static_cast<uint64_t>(fsize)) return false;

    std::vector<uint8_t> tbl(static_cast<size_t>(count) * 256u);
    if (!tbl.empty() && !ifs.read(reinterpret_cast<char *>(tbl.data()), static_cast<std::streamsize>(tbl.size()))) {
        return false;
    }

    for (uint32_t i = 0; i < count; ++i) {
        const uint8_t *ent = tbl.data() + static_cast<size_t>(i) * 256u;
        uint8_t nlen = ent[0];
        if (nlen != entry_name.size()) continue;
        if (std::memcmp(ent + 1u, entry_name.data(), nlen) != 0) continue;
        const uint32_t rel_off = marrow_load_u32_le(ent + 248u);
        const uint32_t sz      = marrow_load_u32_le(ent + 252u);
        if (sz > 32u * 1024u * 1024u) return false;
        const uint64_t abs_off = data_base + static_cast<uint64_t>(rel_off);
        if (abs_off + sz > static_cast<uint64_t>(fsize)) return false;
        out_bytes.resize(sz);
        if (sz == 0u) return true;
        ifs.seekg(static_cast<std::streamoff>(abs_off), std::ios::beg);
        return static_cast<bool>(ifs.read(reinterpret_cast<char *>(out_bytes.data()), static_cast<std::streamsize>(sz)));
    }
    return false;
}

bool BedrockAssetTranslator::read_vanilla_rp_file_locked(
    const std::string &rel_path, std::vector<uint8_t> &out_bytes
) const {
    out_bytes.clear();
    if (vanilla_rp_dir_.empty() || rel_path.empty() || rel_path.find("..") != std::string::npos) {
        return false;
    }
    std::string norm = rel_path;
    for (char &c : norm) {
        if (c == '\\') c = '/';
    }
    while (!norm.empty() && norm.front() == '/') norm.erase(norm.begin());

    fs::path loose = fs::path(vanilla_rp_dir_) / fs::path(norm);
    std::error_code ec;
    if (fs::is_regular_file(loose, ec) && read_file_bytes(loose, out_bytes)) {
        return true;
    }

    /* Fallback to Bedrock 26.71 `<vanilla_rp>/__brarchive/<dir>.brarchive` entry `<filename>`. */
    size_t slash = norm.rfind('/');
    if (slash == std::string::npos || slash == 0u || slash + 1u >= norm.size()) {
        return false;
    }
    std::string dir_part = norm.substr(0, slash);
    std::string file_part = norm.substr(slash + 1u);
    fs::path arch = fs::path(vanilla_rp_dir_) / "__brarchive" / fs::path(dir_part + ".brarchive");
    if (fs::is_regular_file(arch, ec)) {
        return read_brarchive_entry(arch.string(), file_part, out_bytes);
    }
    return false;
}

bool BedrockAssetTranslator::read_vanilla_rp_file(
    const std::string &rel_path, std::vector<uint8_t> &out_bytes
) const {
    std::lock_guard<std::mutex> lk(mu_);
    return read_vanilla_rp_file_locked(rel_path, out_bytes);
}

void BedrockAssetTranslator::register_virtual_pack_icons(const VirtualPackMount &mount) {
    std::lock_guard<std::mutex> lk(mu_);
    auto extract_json_icon_map = [&](const std::vector<uint8_t> &json_bytes) {
        /* Lightweight scan of Bedrock `textures/item_texture.json` or `terrain_texture.json`
         * for `"ns:id"` or `"id"` -> `"textures": "textures/..."` entries. */
        std::string txt(reinterpret_cast<const char *>(json_bytes.data()), json_bytes.size());
        std::unordered_map<std::string, std::string> key_to_tex;
        size_t pos = 0;
        while ((pos = txt.find("\"textures\"", pos)) != std::string::npos) {
            size_t colon = txt.find(':', pos + 10u);
            if (colon == std::string::npos) break;
            size_t q1 = txt.find('"', colon + 1u);
            if (q1 == std::string::npos) break;
            size_t q2 = txt.find('"', q1 + 1u);
            if (q2 == std::string::npos) break;
            std::string tex_path = txt.substr(q1 + 1u, q2 - q1 - 1u);
            /* Walk backwards to enclosing object key `"<key>": {` */
            size_t brace = txt.rfind('{', pos);
            if (brace != std::string::npos && brace > 2u) {
                size_t kq2 = txt.rfind('"', brace);
                if (kq2 != std::string::npos && kq2 > 0u) {
                    size_t kq1 = txt.rfind('"', kq2 - 1u);
                    if (kq1 != std::string::npos) {
                        std::string k = txt.substr(kq1 + 1u, kq2 - kq1 - 1u);
                        if (!k.empty() && k != "texture_data" && !tex_path.empty()) {
                            key_to_tex[k] = tex_path;
                        }
                    }
                }
            }
            pos = q2 + 1u;
        }
        return key_to_tex;
    };

    std::unordered_map<std::string, const std::vector<uint8_t> *> rp_by_path;
    std::unordered_map<std::string, std::string> tex_aliases;
    for (const auto &f : mount.rp_files) {
        std::string p = f.rel_path;
        for (char &c : p) if (c == '\\') c = '/';
        rp_by_path[p] = &f.bytes;
        if (p == "textures/item_texture.json" || p == "textures/terrain_texture.json") {
            auto m = extract_json_icon_map(f.bytes);
            for (auto &kv : m) tex_aliases[kv.first] = kv.second;
        }
    }

    auto bind_icon = [&](const std::string &id, const std::vector<uint8_t> &blob) {
        if (id.empty() || blob.empty()) return;
        mod_icon_blobs_[marrow_id_hash(id)] = blob;
        if (id.find(':') == std::string::npos) {
            mod_icon_blobs_[marrow_id_hash("minecraft:" + id)] = blob;
        }
    };

    /* Register aliases from item_texture.json / terrain_texture.json (`ns_item` or `ns:item`). */
    for (const auto &kv : tex_aliases) {
        std::string tp = kv.second;
        const std::vector<uint8_t> *blob = nullptr;
        for (const char *ext : {"", ".png", ".tga"}) {
            auto it = rp_by_path.find(tp + ext);
            if (it != rp_by_path.end()) { blob = it->second; break; }
        }
        if (blob == nullptr) continue;
        bind_icon(kv.first, *blob);
        /* Bedrock `bedrock_pack` emits icon keys like `grapple_grappling_hook` or `torchmaster_megatorch`. */
        size_t us = kv.first.find('_');
        if (us != std::string::npos && kv.first.find(':') == std::string::npos) {
            std::string with_colon = kv.first.substr(0, us) + ":" + kv.first.substr(us + 1u);
            bind_icon(with_colon, *blob);
        }
    }

    /* Also directly index `textures/items/<ns>/<name>.{png,tga}` and `textures/blocks/<ns>/<name>.{png,tga}`. */
    for (const auto &kv : rp_by_path) {
        const std::string &p = kv.first;
        const auto &blob = *kv.second;
        auto try_pfx = [&](const char *pfx) {
            size_t plen = std::strlen(pfx);
            if (p.rfind(pfx, 0) != 0) return;
            std::string rest = p.substr(plen);
            size_t dot = rest.rfind('.');
            if (dot == std::string::npos) return;
            std::string ext = rest.substr(dot);
            if (ext != ".png" && ext != ".tga") return;
            std::string stem = rest.substr(0, dot);
            size_t sl = stem.find('/');
            if (sl != std::string::npos) {
                bind_icon(stem.substr(0, sl) + ":" + stem.substr(sl + 1u), blob);
            } else {
                size_t us = stem.find('_');
                if (us != std::string::npos) {
                    bind_icon(stem.substr(0, us) + ":" + stem.substr(us + 1u), blob);
                }
            }
        };
        try_pfx("textures/items/");
        try_pfx("textures/blocks/");
    }
}

void BedrockAssetTranslator::ensure_vanilla_icon_index_locked() const {
    if (vanilla_icon_index_built_ || vanilla_rp_dir_.empty()) return;
    vanilla_icon_index_built_ = true;

    auto index_dir = [&](const std::string &dir_rel) {
        std::vector<std::string> names;
        std::error_code ec;
        fs::path arch = fs::path(vanilla_rp_dir_) / "__brarchive" / fs::path(dir_rel + ".brarchive");
        if (fs::is_regular_file(arch, ec)) {
            list_brarchive_entries(arch.string(), names);
        }
        fs::path loose_dir = fs::path(vanilla_rp_dir_) / fs::path(dir_rel);
        if (fs::is_directory(loose_dir, ec)) {
            for (const auto &de : fs::directory_iterator(loose_dir, ec)) {
                if (de.is_regular_file(ec)) {
                    names.push_back(de.path().filename().string());
                }
            }
        }
        for (const auto &fn : names) {
            size_t dot = fn.rfind('.');
            if (dot == std::string::npos) continue;
            std::string ext = fn.substr(dot);
            if (ext != ".png" && ext != ".tga") continue;
            std::string stem = fn.substr(0, dot);
            std::string full = dir_rel + "/" + fn;
            uint64_t h = marrow_id_hash("minecraft:" + stem);
            if (vanilla_icon_relpaths_.find(h) == vanilla_icon_relpaths_.end()) {
                vanilla_icon_relpaths_[h] = full;
            }
        }
    };

    /* Index items first so item icons take precedence over matching block textures. */
    index_dir("textures/items");
    index_dir("textures/blocks");

    /* Parse `textures/item_texture.json` from loose dir or `textures.brarchive` for aliases. */
    std::vector<uint8_t> itex_bytes;
    if (read_vanilla_rp_file_locked("textures/item_texture.json", itex_bytes) && !itex_bytes.empty()) {
        std::string txt(reinterpret_cast<const char *>(itex_bytes.data()), itex_bytes.size());
        size_t pos = 0;
        while ((pos = txt.find("\"textures\"", pos)) != std::string::npos) {
            size_t colon = txt.find(':', pos + 10u);
            if (colon == std::string::npos) break;
            size_t q1 = txt.find('"', colon + 1u);
            if (q1 == std::string::npos) break;
            size_t q2 = txt.find('"', q1 + 1u);
            if (q2 == std::string::npos) break;
            std::string tp = txt.substr(q1 + 1u, q2 - q1 - 1u);
            size_t brace = txt.rfind('{', pos);
            if (brace != std::string::npos && brace > 2u) {
                size_t kq2 = txt.rfind('"', brace);
                if (kq2 != std::string::npos && kq2 > 0u) {
                    size_t kq1 = txt.rfind('"', kq2 - 1u);
                    if (kq1 != std::string::npos) {
                        std::string k = txt.substr(kq1 + 1u, kq2 - kq1 - 1u);
                        if (!k.empty() && k != "texture_data" && tp.rfind("textures/", 0) == 0) {
                            std::string rel = (tp.size() > 4u && (tp.ends_with(".png") || tp.ends_with(".tga")))
                                            ? tp : (tp + ".png");
                            uint64_t h = marrow_id_hash("minecraft:" + k);
                            if (vanilla_icon_relpaths_.find(h) == vanilla_icon_relpaths_.end()) {
                                vanilla_icon_relpaths_[h] = rel;
                            }
                        }
                    }
                }
            }
            pos = q2 + 1u;
        }
    }

    /* High-frequency Java->Bedrock item/block icon filename differences. */
    static constexpr std::pair<const char *, const char *> kAliases[] = {
        {"minecraft:golden_apple",        "textures/items/apple_golden.png"},
        {"minecraft:enchanted_golden_apple", "textures/items/apple_golden.png"},
        {"minecraft:wheat_seeds",         "textures/items/seeds_wheat.png"},
        {"minecraft:pumpkin_seeds",       "textures/items/seeds_pumpkin.png"},
        {"minecraft:melon_seeds",         "textures/items/seeds_melon.png"},
        {"minecraft:beetroot_seeds",      "textures/items/seeds_beetroot.png"},
        {"minecraft:sugar_cane",          "textures/items/reeds.png"},
        {"minecraft:wooden_sword",        "textures/items/wood_sword.png"},
        {"minecraft:wooden_pickaxe",      "textures/items/wood_pickaxe.png"},
        {"minecraft:wooden_axe",          "textures/items/wood_axe.png"},
        {"minecraft:wooden_shovel",       "textures/items/wood_shovel.png"},
        {"minecraft:wooden_hoe",          "textures/items/wood_hoe.png"},
        {"minecraft:golden_sword",        "textures/items/gold_sword.png"},
        {"minecraft:golden_pickaxe",      "textures/items/gold_pickaxe.png"},
        {"minecraft:golden_axe",          "textures/items/gold_axe.png"},
        {"minecraft:golden_shovel",       "textures/items/gold_shovel.png"},
        {"minecraft:golden_hoe",          "textures/items/gold_hoe.png"},
        {"minecraft:redstone",            "textures/items/redstone_dust.png"},
        {"minecraft:gunpowder",           "textures/items/gunpowder.png"},
        {"minecraft:slime_ball",          "textures/items/slimeball.png"},
        {"minecraft:oak_planks",          "textures/blocks/planks_oak.png"},
        {"minecraft:torch",               "textures/blocks/torch_on.png"},
        {"minecraft:redstone_torch",      "textures/blocks/redstone_torch_on.png"},
        {"minecraft:grass_block",         "textures/blocks/grass_side_carried.png"},
        {"minecraft:crafting_table",      "textures/blocks/crafting_table_front.png"},
        {"minecraft:furnace",             "textures/blocks/furnace_front_off.png"},
        {"minecraft:chest",               "textures/blocks/chest_front.png"},
    };
    for (const auto &a : kAliases) {
        vanilla_icon_relpaths_[marrow_id_hash(a.first)] = a.second;
    }
}

bool BedrockAssetTranslator::resolve_item_icon_rgba8(
    uint64_t item_hash, uint32_t &out_w, uint32_t &out_h, std::vector<uint8_t> &out_rgba
) const {
    out_w = 0;
    out_h = 0;
    out_rgba.clear();
    if (item_hash == 0ULL) return false;

    std::vector<uint8_t> raw_img;
    {
        std::lock_guard<std::mutex> lk(mu_);
        auto mit = mod_icon_blobs_.find(item_hash);
        if (mit != mod_icon_blobs_.end()) {
            raw_img = mit->second;
        } else {
            ensure_vanilla_icon_index_locked();
            auto vit = vanilla_icon_relpaths_.find(item_hash);
            if (vit != vanilla_icon_relpaths_.end()) {
                if (!read_vanilla_rp_file_locked(vit->second, raw_img) && vit->second.ends_with(".png")) {
                    std::string tga = vit->second.substr(0, vit->second.size() - 4u) + ".tga";
                    read_vanilla_rp_file_locked(tga, raw_img);
                }
            }
        }
    }
    if (raw_img.empty()) return false;
    return decode_image_rgba8(raw_img.data(), raw_img.size(), out_w, out_h, out_rgba);
}

std::map<std::string, std::string> BedrockAssetTranslator::parse_bedrock_lang_to_java_keys(
    const std::string &lang_text
) {
    std::map<std::string, std::string> out;
    std::istringstream iss(lang_text);
    std::string line;
    while (std::getline(iss, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        size_t hash_pos = line.find("##");
        if (hash_pos != std::string::npos) line.resize(hash_pos);
        while (!line.empty() && (line.back() == ' ' || line.back() == '\t')) line.pop_back();
        if (line.empty()) continue;
        size_t eq = line.find('=');
        if (eq == std::string::npos || eq == 0) continue;
        std::string key = line.substr(0, eq);
        std::string val = line.substr(eq + 1);
        out[key] = val;

        auto map_prefixed = [&](const char *pfx, const char *java_pfx) {
            size_t plen = std::strlen(pfx);
            if (key.rfind(pfx, 0) == 0 && key.size() > plen + 5 && key.compare(key.size() - 5, 5, ".name") == 0) {
                std::string mid = key.substr(plen, key.size() - plen - 5);
                size_t colon = mid.find(':');
                if (colon != std::string::npos) {
                    out[std::string(java_pfx) + mid.substr(0, colon) + "." + mid.substr(colon + 1)] = val;
                } else {
                    out[std::string(java_pfx) + "minecraft." + mid] = val;
                }
            }
        };
        map_prefixed("tile.", "block.");
        map_prefixed("item.", "item.");
        map_prefixed("entity.", "entity.");
    }
    return out;
}

std::vector<uint8_t> BedrockAssetTranslator::encode_mlc2_single_locale(
    const std::string &locale_tag,
    const std::map<std::string, std::string> &translations
) {
    std::string tag = locale_tag;
    for (char &c : tag) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    if (tag.empty() || tag.size() > 16u) return {};

    struct Entry { uint64_t hash; std::string key; std::string val; };
    std::vector<Entry> list;
    list.reserve(translations.size());
    for (const auto &kv : translations) {
        list.push_back(Entry{marrow_xxh64(kv.first.data(), kv.first.size(), 0ULL), kv.first, kv.second});
    }
    std::sort(list.begin(), list.end(), [](const Entry &a, const Entry &b) {
        return (a.hash != b.hash) ? (a.hash < b.hash) : (a.key < b.key);
    });

    std::vector<Entry> uniq;
    uniq.reserve(list.size());
    size_t pool_bytes = 0;
    for (auto &e : list) {
        if (!uniq.empty() && uniq.back().hash == e.hash) continue;
        pool_bytes += e.val.size();
        uniq.push_back(std::move(e));
    }

    const size_t hdr_bytes = 24u;
    const size_t dir_bytes = 24u;
    const size_t ent_bytes = uniq.size() * 16u;
    const size_t total = hdr_bytes + dir_bytes + ent_bytes + pool_bytes;
    if (total > 16u * 1024u * 1024u) return {};

    std::vector<uint8_t> out(total, 0u);
    marrow_store_u32_le(out.data() + 0u, 0x32434C4Du); /* "MLC2" */
    marrow_store_u32_le(out.data() + 4u, 2u);
    marrow_store_u32_le(out.data() + 8u, 1u);
    marrow_store_u32_le(out.data() + 12u, (tag == "en_us") ? 0u : 0xFFFFFFFFu);
    marrow_store_u32_le(out.data() + 16u, static_cast<uint32_t>(uniq.size()));
    marrow_store_u32_le(out.data() + 20u, static_cast<uint32_t>(pool_bytes));

    std::memcpy(out.data() + 24u, tag.data(), tag.size());
    marrow_store_u32_le(out.data() + 40u, 0u);
    marrow_store_u32_le(out.data() + 44u, static_cast<uint32_t>(uniq.size()));

    const size_t pool_off = hdr_bytes + dir_bytes + ent_bytes;
    size_t cursor = 0;
    for (size_t i = 0; i < uniq.size(); ++i) {
        uint8_t *ep = out.data() + hdr_bytes + dir_bytes + i * 16u;
        marrow_store_u64_le(ep + 0u, uniq[i].hash);
        marrow_store_u32_le(ep + 8u, static_cast<uint32_t>(cursor));
        marrow_store_u32_le(ep + 12u, static_cast<uint32_t>(uniq[i].val.size()));
        if (!uniq[i].val.empty()) {
            std::memcpy(out.data() + pool_off + cursor, uniq[i].val.data(), uniq[i].val.size());
            cursor += uniq[i].val.size();
        }
    }
    return out;
}

std::vector<uint8_t> BedrockAssetTranslator::encode_mrb1_recipes(const std::vector<Mrb1RecipeEntry> &entries) {
    std::vector<Mrb1RecipeEntry> sorted;
    for (const auto &e : entries) {
        if (e.kind < 5u) sorted.push_back(e);
    }
    std::sort(sorted.begin(), sorted.end(), [](const Mrb1RecipeEntry &a, const Mrb1RecipeEntry &b) {
        return a.id < b.id;
    });

    std::vector<Mrb1RecipeEntry> kept;
    std::vector<uint32_t> rec_ing_starts;
    std::vector<std::pair<uint32_t, uint32_t>> ing_spans;
    std::vector<uint64_t> item_pool;

    for (const auto &e : sorted) {
        if (!kept.empty() && kept.back().id == e.id) continue;
        if (e.kind == 0u && static_cast<size_t>(e.width) * e.height != e.ingredients.size()) continue;
        rec_ing_starts.push_back(static_cast<uint32_t>(ing_spans.size()));
        for (const auto &slot_items : e.ingredients) {
            uint32_t start = static_cast<uint32_t>(item_pool.size());
            for (uint64_t h : slot_items) {
                if (h != 0ULL) item_pool.push_back(h);
            }
            uint32_t len = static_cast<uint32_t>(item_pool.size()) - start;
            ing_spans.emplace_back(start, len);
        }
        kept.push_back(e);
    }

    const size_t rc = kept.size();
    const size_t ic = ing_spans.size();
    const size_t kc = item_pool.size();
    const size_t total = 24u + rc * 36u + ic * 8u + kc * 8u;
    std::vector<uint8_t> out(total, 0u);

    marrow_store_u32_le(out.data() + 0u, 0x3142524Du); /* "MRB1" */
    marrow_store_u32_le(out.data() + 4u, 1u);
    marrow_store_u32_le(out.data() + 8u, static_cast<uint32_t>(rc));
    marrow_store_u32_le(out.data() + 12u, static_cast<uint32_t>(ic));
    marrow_store_u32_le(out.data() + 16u, static_cast<uint32_t>(kc));

    size_t sec1 = 24u;
    size_t sec2 = sec1 + rc * 32u;
    size_t sec3 = sec2 + rc * 4u;
    size_t sec4 = sec3 + ic * 8u;

    for (size_t i = 0; i < rc; ++i) {
        uint8_t *rp = out.data() + sec1 + i * 32u;
        marrow_store_u32_le(rp + 0u, kept[i].id);
        rp[4u] = kept[i].kind;
        rp[5u] = (kept[i].kind == 0u) ? kept[i].width : 0u;
        rp[6u] = (kept[i].kind == 0u) ? kept[i].height : 0u;
        rp[7u] = static_cast<uint8_t>(kept[i].ingredients.size());
        marrow_store_u64_le(rp + 8u, kept[i].result_hash);
        marrow_store_i32_le(rp + 16u, std::max(0, kept[i].result_count));
        marrow_store_u64_le(rp + 24u, kept[i].station_hash);
        marrow_store_u32_le(out.data() + sec2 + i * 4u, rec_ing_starts[i]);
    }
    for (size_t i = 0; i < ic; ++i) {
        marrow_store_u32_le(out.data() + sec3 + i * 8u, ing_spans[i].first);
        marrow_store_u32_le(out.data() + sec3 + i * 8u + 4u, ing_spans[i].second);
    }
    for (size_t i = 0; i < kc; ++i) {
        marrow_store_u64_le(out.data() + sec4 + i * 8u, item_pool[i]);
    }
    return out;
}

std::string BedrockAssetTranslator::semantic_block_class_name(const std::string &canonical_block_id) {
    auto has_suffix = [&](const char *sfx) {
        size_t n = std::strlen(sfx);
        return canonical_block_id.size() >= n &&
               canonical_block_id.compare(canonical_block_id.size() - n, n, sfx) == 0;
    };
    if (canonical_block_id == "minecraft:chest" || canonical_block_id == "minecraft:trapped_chest") {
        return "net.minecraft.world.level.block.ChestBlock";
    }
    if (canonical_block_id == "minecraft:ender_chest") return "net.minecraft.world.level.block.EnderChestBlock";
    if (canonical_block_id == "minecraft:furnace") return "net.minecraft.world.level.block.FurnaceBlock";
    if (canonical_block_id == "minecraft:blast_furnace") return "net.minecraft.world.level.block.BlastFurnaceBlock";
    if (canonical_block_id == "minecraft:smoker") return "net.minecraft.world.level.block.SmokerBlock";
    if (canonical_block_id == "minecraft:hopper") return "net.minecraft.world.level.block.HopperBlock";
    if (canonical_block_id == "minecraft:barrel") return "net.minecraft.world.level.block.BarrelBlock";
    if (canonical_block_id == "minecraft:brewing_stand") return "net.minecraft.world.level.block.BrewingStandBlock";
    if (canonical_block_id == "minecraft:beacon") return "net.minecraft.world.level.block.BeaconBlock";
    if (canonical_block_id == "minecraft:spawner") return "net.minecraft.world.level.block.SpawnerBlock";
    if (canonical_block_id == "minecraft:redstone_wire") return "net.minecraft.world.level.block.RedStoneWireBlock";
    if (canonical_block_id == "minecraft:repeater") return "net.minecraft.world.level.block.RepeaterBlock";
    if (canonical_block_id == "minecraft:comparator") return "net.minecraft.world.level.block.ComparatorBlock";
    if (has_suffix("_stairs")) return "net.minecraft.world.level.block.StairBlock";
    if (has_suffix("_slab")) return "net.minecraft.world.level.block.SlabBlock";
    if (has_suffix("_door")) return "net.minecraft.world.level.block.DoorBlock";
    if (has_suffix("_trapdoor")) return "net.minecraft.world.level.block.TrapDoorBlock";
    if (has_suffix("_fence_gate")) return "net.minecraft.world.level.block.FenceGateBlock";
    if (has_suffix("_fence")) return "net.minecraft.world.level.block.FenceBlock";
    if (has_suffix("_wall")) return "net.minecraft.world.level.block.WallBlock";
    if (has_suffix("_leaves")) return "net.minecraft.world.level.block.LeavesBlock";
    if (has_suffix("_log") || has_suffix("_wood")) return "net.minecraft.world.level.block.RotatedPillarBlock";
    if (has_suffix("_button")) return "net.minecraft.world.level.block.ButtonBlock";
    if (has_suffix("_pressure_plate")) return "net.minecraft.world.level.block.PressurePlateBlock";
    if (has_suffix("_shulker_box") || canonical_block_id == "minecraft:shulker_box") {
        return "net.minecraft.world.level.block.ShulkerBoxBlock";
    }
    return "net.minecraft.world.level.block.Block";
}

bool BedrockAssetTranslator::resolve_bedrock_resource_bytes(
    uint8_t domain, const std::string &canonical_id, std::vector<uint8_t> &out_bytes
) const {
    out_bytes.clear();
    size_t colon = canonical_id.find(':');
    if (colon == std::string::npos || colon == 0 || colon + 1 >= canonical_id.size()) return false;
    std::string ns = canonical_id.substr(0, colon);
    std::string path = canonical_id.substr(colon + 1);
    if (path.find("..") != std::string::npos) return false;

    const std::string &root = (domain == 0u) ? vanilla_bp_dir_ : vanilla_rp_dir_;
    if (root.empty()) return false;

    /* 1. Direct path inside Bedrock RP/BP (loose file or __brarchive on client RP) */
    fs::path direct = fs::path(root) / path;
    if (fs::is_regular_file(direct) && read_file_bytes(direct, out_bytes)) return true;
    if (domain == 1u && read_vanilla_rp_file_locked(path, out_bytes)) return true;

    /* 2. Client texture translation: Java textures/block/<x>.png -> Bedrock textures/blocks/<x>.{png,tga}
     *    checking both loose files and Bedrock 26.71 `__brarchive/textures/{blocks,items}.brarchive`. */
    if (domain == 1u) {
        auto try_tex_dir = [&](const char *java_pfx, const char *bed_pfx) -> bool {
            size_t jlen = std::strlen(java_pfx);
            if (path.rfind(java_pfx, 0) != 0) return false;
            std::string stem_ext = path.substr(jlen);
            if (read_vanilla_rp_file_locked(std::string(bed_pfx) + "/" + stem_ext, out_bytes)) return true;
            if (stem_ext.size() > 4 && stem_ext.compare(stem_ext.size() - 4, 4, ".png") == 0) {
                std::string tga_name = stem_ext.substr(0, stem_ext.size() - 4) + ".tga";
                std::vector<uint8_t> tga_bytes;
                if (read_vanilla_rp_file_locked(std::string(bed_pfx) + "/" + tga_name, tga_bytes)) {
                    uint32_t tw = 0, th = 0;
                    std::vector<uint8_t> rgba;
                    if (decode_tga_rgba8(tga_bytes.data(), tga_bytes.size(), tw, th, rgba)) {
                        out_bytes = encode_png_rgba8(tw, th, rgba.data());
                        return !out_bytes.empty();
                    }
                }
            }
            return false;
        };
        if (try_tex_dir("textures/block/", "textures/blocks")) return true;
        if (try_tex_dir("textures/item/", "textures/items")) return true;

        /* 3. Client lang translation: minecraft:lang/en_us.json -> synthesized from texts/en_US.lang */
        if (ns == "minecraft" && path == "lang/en_us.json") {
            std::vector<uint8_t> raw;
            if (read_vanilla_rp_file_locked("texts/en_US.lang", raw) && !raw.empty()) {
                std::string txt(reinterpret_cast<const char *>(raw.data()), raw.size());
                auto kv = parse_bedrock_lang_to_java_keys(txt);
                std::ostringstream oss;
                oss << "{";
                bool first = true;
                for (const auto &e : kv) {
                    if (!first) oss << ",";
                    first = false;
                    oss << json_escape_str(e.first) << ":" << json_escape_str(e.second);
                }
                oss << "}";
                std::string js = oss.str();
                out_bytes.assign(js.begin(), js.end());
                return true;
            }
        }
    }
    return false;
}

int64_t BedrockAssetTranslator::handle_list_resources(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) const {
    if (in_p == nullptr || in_len < 16 || out_p == nullptr || out_cap < 20) return -1;
    uint8_t  domain = in_p[0];
    uint32_t offset = marrow_load_u32_le(in_p + 4u);
    uint32_t max_b  = marrow_load_u32_le(in_p + 8u);
    uint16_t plen   = marrow_load_u16_le(in_p + 12u);
    uint16_t slen   = marrow_load_u16_le(in_p + 14u);
    if (16 + plen + slen != in_len) return -1;

    std::string prefix(reinterpret_cast<const char *>(in_p + 16u), plen);
    std::string suffix(reinterpret_cast<const char *>(in_p + 16u + plen), slen);

    std::lock_guard<std::mutex> lk(mu_);
    const auto &map_ref = (domain == 0u) ? server_layers_ : client_layers_;
    std::vector<std::pair<std::string, uint32_t>> matches;
    for (const auto &kv : map_ref) {
        size_t colon = kv.first.find(':');
        if (colon == std::string::npos) continue;
        std::string p = kv.first.substr(colon + 1);
        if (p.rfind(prefix, 0) == 0 &&
            (suffix.empty() || (p.size() >= suffix.size() && p.compare(p.size() - suffix.size(), suffix.size(), suffix) == 0))) {
            matches.emplace_back(kv.first, static_cast<uint32_t>(kv.second.size()));
        }
    }
    std::sort(matches.begin(), matches.end());

    /* Encode newline-delimited "<id>\t<stack_depth>\n" listing */
    std::string listing;
    for (const auto &m : matches) {
        listing += m.first + "\t" + std::to_string(m.second) + "\n";
    }
    uint32_t total = static_cast<uint32_t>(listing.size());
    uint32_t avail = (offset < total) ? (total - offset) : 0u;
    uint32_t copy_n = std::min({avail, max_b, static_cast<uint32_t>(out_cap - 20)});
    marrow_store_u64_le(out_p + 0u, static_cast<uint64_t>(static_cast<int64_t>(total)));
    marrow_store_u64_le(out_p + 8u, data_revision_);
    marrow_store_u32_le(out_p + 16u, copy_n);
    if (copy_n > 0u) std::memcpy(out_p + 20u, listing.data() + offset, copy_n);
    return static_cast<int64_t>(20u + copy_n);
}

int64_t BedrockAssetTranslator::handle_read_resource(
    const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) const {
    if (in_p == nullptr || in_len < 16 || out_p == nullptr || out_cap < 20) return -1;
    uint8_t  domain    = in_p[0];
    uint16_t id_len    = marrow_load_u16_le(in_p + 2u);
    uint32_t stack_idx = marrow_load_u32_le(in_p + 4u);
    uint32_t offset    = marrow_load_u32_le(in_p + 8u);
    uint32_t max_b     = marrow_load_u32_le(in_p + 12u);
    if (16 + id_len != in_len) return -1;

    std::string id(reinterpret_cast<const char *>(in_p + 16u), id_len);

    std::lock_guard<std::mutex> lk(mu_);
    const auto &map_ref = (domain == 0u) ? server_layers_ : client_layers_;
    const std::vector<uint8_t> *blob = nullptr;
    std::vector<uint8_t> translated;

    auto it = map_ref.find(id);
    if (it != map_ref.end() && stack_idx < it->second.size()) {
        blob = &it->second[stack_idx];
    } else if (stack_idx == 0u && resolve_bedrock_resource_bytes(domain, id, translated)) {
        blob = &translated;
    }

    if (blob == nullptr) {
        return -1;
    }
    if (blob->size() > 1048576u) {
        return -2;
    }
    uint32_t total = static_cast<uint32_t>(blob->size());
    uint32_t avail = (offset < total) ? (total - offset) : 0u;
    uint32_t copy_n = std::min({avail, max_b, static_cast<uint32_t>(out_cap - 20)});
    marrow_store_u64_le(out_p + 0u, static_cast<uint64_t>(static_cast<int64_t>(total)));
    marrow_store_u64_le(out_p + 8u, data_revision_);
    marrow_store_u32_le(out_p + 16u, copy_n);
    if (copy_n > 0u) std::memcpy(out_p + 20u, blob->data() + offset, copy_n);
    return static_cast<int64_t>(20u + copy_n);
}

} /* namespace marrow::bedrock */
