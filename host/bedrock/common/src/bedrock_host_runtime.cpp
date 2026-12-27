#include "marrow/bedrock/bedrock_host_runtime.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>

namespace marrow::bedrock {

namespace fs = std::filesystem;

namespace {

/* Thread-local reentrancy guard: true while executing a synchronous host upcall. */
thread_local bool g_in_marrow_host_op = false;

/* Ensures every OS thread entering marrow.dll (BDS Server Thread, GDK Render/Tick threads,
 * bootstrap thread) calls blood_thread_enter() once and blood_thread_leave() on thread exit.
 * Stores the function pointer by value (never a pointer to a destroyable MarrowRuntimeLib
 * member) because marrow.dll is never unloaded (BLD-001). */
struct BloodThreadAttachment {
    blood_thread_leave_fn leave_fn = nullptr;
    ~BloodThreadAttachment() noexcept {
        if (leave_fn != nullptr) {
            leave_fn();
            leave_fn = nullptr;
        }
    }
};
thread_local BloodThreadAttachment g_blood_thread_att{};

void ensure_blood_thread_attached(const MarrowRuntimeLib &lib) noexcept {
    if (!lib.loaded || !lib.has_blood_thread_hooks || lib.blood_thread_leave == nullptr) return;
    if (g_blood_thread_att.leave_fn == lib.blood_thread_leave) return;
    if (g_blood_thread_att.leave_fn != nullptr) {
        g_blood_thread_att.leave_fn();
        g_blood_thread_att.leave_fn = nullptr;
    }
    marrow_lib_thread_enter(&lib);
    g_blood_thread_att.leave_fn = lib.blood_thread_leave;
}

struct ScopedHostUpcallGuard {
    bool prev = false;
    ScopedHostUpcallGuard() noexcept : prev(g_in_marrow_host_op) {
        g_in_marrow_host_op = true;
    }
    ~ScopedHostUpcallGuard() noexcept {
        g_in_marrow_host_op = prev;
    }
};

/* Wire constants matching ServerEventCodec / WorldMetaCodec / PlayerInvSync / PlayerOpsCodec. */
constexpr uint32_t MSE1_MAGIC              = 0x3145534Du;
constexpr uint32_t MBC1_MAGIC              = 0x3143424Du;
constexpr uint32_t MBC1_OP_CLEAR           = 0u;
constexpr uint32_t MBC1_OP_CHANGE          = 1u;
constexpr uint32_t MSE1_KIND_XP_ORB        = 1u;
constexpr uint32_t MSE1_KIND_ENTITY_SPAWN  = 4u;
constexpr size_t   MSE1_MAILBOX_BYTES      = 256u;
constexpr uint32_t MSE1_XP_ORB_BYTES       = 88u;
constexpr uint32_t MSE1_ENTITY_SPAWN_BYTES = 48u;

constexpr uint32_t MWM1_MAGIC              = 0x314D574Du;
constexpr uint32_t MWM1_OP_WORLD_INFO_SET  = 1u;
constexpr uint32_t MWM1_OP_WORLD_ID_SET    = 8u;
constexpr uint32_t MWM1_OP_DIM_NAME_SET    = 9u;
constexpr uint32_t MWM1_OP_DIM_BOUNDS_SET  = 13u;

constexpr uint32_t MRG1_MAGIC              = 0x3147524Du;

constexpr uint32_t MEM1_MAGIC              = 0x314D454Du;
constexpr uint16_t MEM1_FLAG_BEGIN_CLEAR   = 1u << 0u;
constexpr uint16_t MEM1_FLAG_COMMIT_PLAYER = 1u << 1u;
constexpr uint16_t MEM1_FLAG_HAS_XP        = 1u << 3u;
constexpr uint16_t MEM1_FLAG_HAS_INV       = 1u << 4u;
constexpr uint16_t MEM1_FLAG_HAS_NAMES     = 1u << 5u;
constexpr uint16_t MEM1_FLAG_HAS_VITALS    = 1u << 6u;
constexpr uint16_t MEM1_FLAG_HAS_EXT       = 1u << 10u;

constexpr uint16_t PLAYER_OP_ADD_EXHAUSTION  = 1u;
constexpr uint16_t PLAYER_OP_SWING           = 7u;
constexpr uint16_t PLAYER_OP_AWARD_STAT      = 8u;
constexpr uint16_t PLAYER_OP_MESSAGE         = 9u;
constexpr uint16_t PLAYER_OP_TAKE_ENTITY     = 11u;
constexpr uint16_t PLAYER_OP_SET_XP_DELAY    = 12u;
constexpr uint16_t PLAYER_OP_ABSORB_XP_BATCH = 13u;
constexpr uint16_t PLAYER_OP_SPAWN_XP_ORB    = 14u;
constexpr uint16_t PLAYER_OP_SCREEN          = 30u;

constexpr uint32_t SYNC_OP_PLAYER_OPEN_MENU  = 31u;
constexpr uint16_t RT_OPEN_MENU_FLAG_SCREENS = 4u;

constexpr uint32_t MSN1_MAGIC                = 0x314E534Du;
constexpr uint16_t MSN1_VERSION              = 1u;
constexpr uint16_t MSN1_SERVER_SCREEN        = 2u;

constexpr uint32_t PLAYER_XP_MODE_POINTS = 0u;
constexpr uint32_t PLAYER_XP_MODE_LEVELS = 1u;

/* Canonical Marrow ai.EntityId packs (gen:u32 << 32 | idx:u32) and treats gen == 0 as ENTITY_NULL. */
inline uint64_t to_live_entity_id(uint64_t raw) noexcept {
    if (raw == 0ULL) return 0ULL;
    return ((raw >> 32u) == 0ULL) ? ((1ULL << 32u) | raw) : raw;
}

uint64_t monotonic_ns() noexcept {
    auto now = std::chrono::steady_clock::now().time_since_epoch();
    return static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(now).count());
}

void store_f32_le(uint8_t *p, float v) noexcept {
    uint32_t bits = 0;
    std::memcpy(&bits, &v, 4);
    marrow_store_u32_le(p, bits);
}

void store_f64_le(uint8_t *p, double v) noexcept {
    uint64_t bits = 0;
    std::memcpy(&bits, &v, 8);
    marrow_store_u64_le(p, bits);
}

double load_f64_le(const uint8_t *p) noexcept {
    uint64_t bits = marrow_load_u64_le(p);
    double v = 0.0;
    std::memcpy(&v, &bits, 8);
    return v;
}

float load_f32_le(const uint8_t *p) noexcept {
    uint32_t bits = marrow_load_u32_le(p);
    float v = 0.0f;
    std::memcpy(&v, &bits, 4);
    return v;
}

uint64_t pack_marrow_pos64(int32_t x, int32_t y, int32_t z) noexcept {
    return ((static_cast<uint64_t>(x) & 0x03FFFFFFULL) << 38u)
         | ((static_cast<uint64_t>(z) & 0x03FFFFFFULL) << 12u)
         | (static_cast<uint64_t>(y) & 0x0FFFULL);
}

void unpack_marrow_pos64(uint64_t pos64, int32_t &x, int32_t &y, int32_t &z) noexcept {
    uint32_t ux = static_cast<uint32_t>((pos64 >> 38u) & 0x03FFFFFFULL);
    uint32_t uz = static_cast<uint32_t>((pos64 >> 12u) & 0x03FFFFFFULL);
    uint32_t uy = static_cast<uint32_t>(pos64 & 0x0FFFULL);
    x = (ux >= 0x02000000u) ? (static_cast<int32_t>(ux) - 0x04000000) : static_cast<int32_t>(ux);
    z = (uz >= 0x02000000u) ? (static_cast<int32_t>(uz) - 0x04000000) : static_cast<int32_t>(uz);
    y = (uy >= 0x0800u) ? (static_cast<int32_t>(uy) - 0x1000) : static_cast<int32_t>(uy);
}

constexpr uint16_t RT_SYNC_PLAYER_LOCOMOTION = 0x4000u;

void derive_world_id_16(const std::string &world_dir, uint64_t seed, uint8_t out_16[16]) noexcept {
    uint64_t h1 = marrow_xxh64(world_dir.data(), world_dir.size(), seed ^ 0x4D5257424544524BULL);
    uint64_t h2 = marrow_xxh64(world_dir.data(), world_dir.size(), ~seed ^ 0x574F524C44494431ULL);
    marrow_store_u64_le(out_16 + 0u, h1);
    marrow_store_u64_le(out_16 + 8u, h2);
}

/* <game dir>/.marrow/worlds/<readable part>-<hash of the whole ID>. The ID comes from a server, so nothing but
 * letters, digits, '-' and '_' of it may reach the file system. */
std::string client_world_dir(const std::string &game_dir, const std::string &world_id) {
    if (game_dir.empty() || world_id.empty()) return {};
    std::string label;
    for (char c : world_id) {
        if (label.size() >= 48u) break;
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
        const bool ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || (c == '-' && !label.empty());
        if (ok) label.push_back(c);
        else if (!label.empty() && label.back() != '_') label.push_back('_');
    }
    while (!label.empty() && (label.back() == '_' || label.back() == '-')) label.pop_back();
    char hash[24];
    std::snprintf(hash, sizeof(hash), "-%016llx",
                  static_cast<unsigned long long>(marrow_xxh64(world_id.data(), world_id.size())));
    const fs::path dir = fs::path(game_dir) / ".marrow" / "worlds" / ((label.empty() ? "world" : label) + hash);
    return dir.string();
}

void init_legacy_ring_header(uint8_t *buf, uint32_t cap) noexcept {
    std::memset(buf, 0, MARROW_RING_DATA_OFF);
    marrow_store_u32_le(buf + MARROW_RING_LIMIT_OFF, cap);
}

} /* namespace */

BedrockHostRuntime::BedrockHostRuntime(BedrockPlatformSpi &spi) : spi_(spi) {}

BedrockHostRuntime::~BedrockHostRuntime() {
    stop();
}

bool BedrockHostRuntime::is_in_host_upcall_on_this_thread() noexcept {
    return g_in_marrow_host_op;
}

bool BedrockHostRuntime::reentrancy_check_cb(void * /*user*/) {
    return g_in_marrow_host_op;
}

int64_t BedrockHostRuntime::hq_entity_type_categories_cb(
    void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    return marrow::host::guarded_hq_call([&]() -> int64_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr || in_p == nullptr || in_len < 4 || out_p == nullptr || out_cap < 4) {
            return -1;
        }
        uint32_t want = marrow_load_u32_le(in_p);
        auto cats = self->spi_.entity_type_categories();
        uint32_t total = static_cast<uint32_t>(cats.size());
        marrow_store_u32_le(out_p, total);
        uint32_t max_copy = static_cast<uint32_t>(out_cap - 4);
        uint32_t n = std::min({total, want, max_copy});
        for (uint32_t i = 0; i < n; ++i) {
            out_p[4u + i] = cats[i].second;
        }
        return static_cast<int64_t>(4u + n);
    });
}

int64_t BedrockHostRuntime::hq_component_read_cb(
    void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    return marrow::host::guarded_hq_call([&]() -> int64_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr || in_p == nullptr || in_len < 24 || out_p == nullptr || out_cap < 20) {
            return -1;
        }
        uint32_t meta_id = marrow_load_u32_le(in_p + 0u);
        uint32_t offset  = marrow_load_u32_le(in_p + 16u);
        auto it = self->interned_mcp1_.find(meta_id);
        if (it == self->interned_mcp1_.end()) {
            return -1;
        }
        const auto &blob = it->second;
        uint32_t total = static_cast<uint32_t>(blob.size());
        uint32_t avail = (offset < total) ? (total - offset) : 0u;
        uint32_t copied = std::min(avail, static_cast<uint32_t>(out_cap - 20));
        std::memset(out_p, 0, 20u);
        marrow_store_u32_le(out_p + 0u, total);
        marrow_store_u32_le(out_p + 4u, copied);
        marrow_store_u32_le(out_p + 8u, offset);
        if (copied > 0u) {
            std::memcpy(out_p + 20u, blob.data() + offset, copied);
        }
        return static_cast<int64_t>(20u + copied);
    });
}

int32_t BedrockHostRuntime::sync_damage_player_item_cb(
    void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr || in_p == nullptr || in_len < 12u || out_p == nullptr || out_cap < 36u) {
            return -1;
        }
        uint32_t mc_id  = marrow_load_u32_le(in_p + 0u);
        uint16_t slot   = marrow_load_u16_le(in_p + 4u);
        uint32_t amount = marrow_load_u32_le(in_p + 8u);
        bool broke = false;
        uint32_t remaining = 0u;
        uint32_t max_dmg = 0u;
        bool applied = self->spi_.damage_player_item(mc_id, slot, amount, broke, remaining, max_dmg);
        std::memset(out_p, 0, 36u);
        out_p[0] = applied ? 1u : 0u;
        out_p[1] = broke ? 1u : 0u;
        uint16_t resolved_slot = slot;
        auto pl = self->spi_.get_player(mc_id);
        if (pl.has_value()) {
            if (slot == 0xFFFEu || slot > 40u) {
                resolved_slot = static_cast<uint16_t>(std::clamp(pl->selected_slot, 0, 8));
            }
            const auto &st = pl->slots[resolved_slot < 42u ? resolved_slot : 0u];
            marrow_store_u64_le(out_p + 12u, broke ? 0ULL : st.item_hash);
            marrow_store_i32_le(out_p + 20u, broke ? 0 : st.count);
            marrow_store_i32_le(out_p + 24u, st.max_stack > 0 ? st.max_stack : 64);
            marrow_store_u32_le(out_p + 28u, broke ? 0u : st.meta_id);
        }
        marrow_store_u16_le(out_p + 2u, resolved_slot);
        marrow_store_u32_le(out_p + 4u, remaining);
        marrow_store_u32_le(out_p + 8u, max_dmg);
        return 36;
    });
}

int32_t BedrockHostRuntime::sync_xp_orb_get_cb(
    void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr || in_p == nullptr || in_len < 8u || out_p == nullptr || out_cap < 17u) {
            return -1;
        }
        uint64_t orb_id = marrow_load_u64_le(in_p);
        auto orb = self->spi_.get_xp_orb(orb_id);
        if (!orb.has_value() || orb->removed) {
            out_p[0] = 0u;
            std::memset(out_p + 1u, 0, 16u);
            return 17;
        }
        out_p[0] = 1u;
        marrow_store_i32_le(out_p + 1u, orb->value);
        marrow_store_i32_le(out_p + 5u, orb->count);
        marrow_store_i32_le(out_p + 9u, orb->age);
        marrow_store_i32_le(out_p + 13u, orb->health);
        return 17;
    });
}

int32_t BedrockHostRuntime::sync_xp_orb_set_cb(
    void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr || in_p == nullptr || in_len < 24u || out_p == nullptr || out_cap < 1u) {
            return -1;
        }
        uint64_t orb_id = marrow_load_u64_le(in_p + 0u);
        int32_t  value  = marrow_load_i32_le(in_p + 8u);
        int32_t  count  = marrow_load_i32_le(in_p + 12u);
        int32_t  age    = marrow_load_i32_le(in_p + 16u);
        uint32_t mask   = marrow_load_u32_le(in_p + 20u);
        bool ok = self->spi_.set_xp_orb(orb_id, mask, value, count, age);
        out_p[0] = ok ? 1u : 0u;
        return 1;
    });
}

int32_t BedrockHostRuntime::sync_entity_data_get_cb(
    void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr || in_p == nullptr || in_len < 12u || out_p == nullptr || out_cap < 12u) {
            return -1;
        }
        uint64_t entity_id = marrow_load_u64_le(in_p + 0u);
        uint16_t mod_len   = marrow_load_u16_le(in_p + 8u);
        if (mod_len == 0u || mod_len > 128u || 12u + mod_len > in_len) {
            return -2;
        }
        std::string mod_id(reinterpret_cast<const char *>(in_p + 12u), mod_len);
        auto blob = self->spi_.get_entity_custom_data(entity_id, mod_id);
        if (!blob.has_value()) {
            marrow_store_u64_le(out_p + 0u, static_cast<uint64_t>(int64_t{-1}));
            marrow_store_u32_le(out_p + 8u, 0u);
            return 12;
        }
        uint64_t total = static_cast<uint64_t>(blob->size());
        uint32_t copied = static_cast<uint32_t>(std::min<uint64_t>(total, out_cap - 12u));
        marrow_store_u64_le(out_p + 0u, total);
        marrow_store_u32_le(out_p + 8u, copied);
        if (copied > 0u) {
            std::memcpy(out_p + 12u, blob->data(), copied);
        }
        return static_cast<int32_t>(12u + copied);
    });
}

int32_t BedrockHostRuntime::sync_entity_data_set_cb(
    void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr || in_p == nullptr || in_len < 16u || out_p == nullptr || out_cap < 1u) {
            return -1;
        }
        uint64_t entity_id = marrow_load_u64_le(in_p + 0u);
        uint16_t mod_len   = marrow_load_u16_le(in_p + 8u);
        uint32_t data_len  = marrow_load_u32_le(in_p + 12u);
        if (mod_len == 0u || mod_len > 128u || data_len > 61440u || 16u + mod_len + data_len > in_len) {
            return -2;
        }
        std::string mod_id(reinterpret_cast<const char *>(in_p + 16u), mod_len);
        const uint8_t *data_ptr = (data_len > 0u) ? (in_p + 16u + mod_len) : nullptr;
        bool ok = self->spi_.set_entity_custom_data(entity_id, mod_id, data_ptr, data_len);
        out_p[0] = ok ? 1u : 0u;
        return 1;
    });
}

int32_t BedrockHostRuntime::sync_hc_redstone_signal_cb(
    void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr || in_p == nullptr || in_len < 17u || out_p == nullptr || out_cap < 2u) {
            return -1;
        }
        int32_t dim = marrow_load_i32_le(in_p + 0u);
        int32_t x   = marrow_load_i32_le(in_p + 4u);
        int32_t y   = marrow_load_i32_le(in_p + 8u);
        int32_t z   = marrow_load_i32_le(in_p + 12u);
        uint8_t pwr = self->spi_.get_redstone_power(dim, x, y, z);
        auto sided = self->port_craft_.get_sided_redstone(dim, x, y, z, in_p[16u]);
        uint8_t weak = std::max(pwr, sided.first);
        uint8_t strong = std::max(pwr, sided.second);
        if (weak > 15u) weak = 15u;
        if (strong > 15u) strong = 15u;
        out_p[0] = weak;
        out_p[1] = strong;
        return 2;
    });
}

int32_t BedrockHostRuntime::sync_player_open_menu_cb(
    void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr || in_p == nullptr || in_len < 4u || out_p == nullptr || out_cap < 28u) {
            return -1;
        }
        uint32_t mc_id = marrow_load_u32_le(in_p + 0u);
        if (mc_id == 0u) return 0;
        auto players = self->spi_.list_players();
        for (const auto &p : players) {
            if (static_cast<uint32_t>(p.entity_id & 0xFFFFFFFFULL) == mc_id) {
                std::memset(out_p, 0, 28u);
                uint16_t flags = self->spi_.peer_supports_marrow_proto(p.entity_id)
                    ? RT_OPEN_MENU_FLAG_SCREENS : 0u;
                marrow_store_u16_le(out_p + 0u, flags);
                marrow_store_i32_le(out_p + 12u, p.dim);
                return 28;
            }
        }
        return 0;
    });
}

int64_t BedrockHostRuntime::hq_data_list_cb(
    void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    return marrow::host::guarded_hq_call([&]() -> int64_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        return self ? self->assets_.handle_list_resources(in_p, in_len, out_p, out_cap) : -1;
    });
}

int64_t BedrockHostRuntime::hq_data_read_cb(
    void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    return marrow::host::guarded_hq_call([&]() -> int64_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        return self ? self->assets_.handle_read_resource(in_p, in_len, out_p, out_cap) : -1;
    });
}

int64_t BedrockHostRuntime::hq_tooltip_dispatch_cb(
    uint32_t op, void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap
) {
    return marrow::host::guarded_hq_call([&]() -> int64_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr) return -1;
        switch (op) {
            case MARROW_HQ_TOOLTIP_CONTEXT:       return self->tooltips_.handle_tooltip_context(out_p, out_cap);
            case MARROW_HQ_TOOLTIP_SUPPRESS:      return self->tooltips_.handle_tooltip_suppress(in_p, in_len, out_p, out_cap);
            case MARROW_HQ_TOOLTIP_ADD_LINE:      return self->tooltips_.handle_tooltip_add_line(in_p, in_len, out_p, out_cap);
            case MARROW_HQ_TOOLTIP_ADD_COMPONENT: return self->tooltips_.handle_tooltip_add_component(in_p, in_len, out_p, out_cap);
            case MARROW_HQ_TOOLTIP_SET_NAME:      return self->tooltips_.handle_tooltip_set_name(in_p, in_len, out_p, out_cap);
            case MARROW_HQ_TOOLTIP_PLACED_RECT:   return self->tooltips_.handle_tooltip_placed_rect(in_p, in_len, out_p, out_cap);
            case MARROW_HQ_TOOLTIP_LOCK_SLOT:     return self->tooltips_.handle_tooltip_lock_slot(in_p, in_len, out_p, out_cap);
            case MARROW_HQ_ITEM_TOOLTIP_LINES:    return self->tooltips_.handle_item_tooltip_lines(in_p, in_len, out_p, out_cap);
            case MARROW_HQ_TOOLTIP_SHOW_ITEM:     return self->tooltips_.handle_tooltip_show_item(in_p, in_len, out_p, out_cap);
            default: return -1;
        }
    });
}

int32_t BedrockHostRuntime::sync_published_dispatch_cb(
    uint32_t op, void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr) return -1;
        switch (op) {
            case MARROW_SYNC_PUBLISH_SLOT: return self->published_slots_.handle_publish_slot(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_UNPUBLISH:    return self->published_slots_.handle_unpublish(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_DRAIN_DELTAS: return self->published_slots_.handle_drain_deltas(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_UNLOAD_OWNER: return self->published_slots_.handle_unload_owner(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_UNLOAD_ALL:   return self->published_slots_.handle_unload_all(out_p, out_cap);
            default: return -3;
        }
    });
}

int32_t BedrockHostRuntime::sync_port_craft_dispatch_cb(
    uint32_t op, void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr) return -1;
        switch (op) {
            case MARROW_SYNC_HC_PORT_INFO:           return self->port_craft_.handle_port_info(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_HC_CONTAINER_INFO:      return self->port_craft_.handle_container_info(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_HC_CONTAINER_SLOT_GET:  return self->port_craft_.handle_container_slot_get(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_HC_CONTAINER_SLOT_NAME: return self->port_craft_.handle_container_slot_name(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_HC_BEACON_LEVEL:        return self->port_craft_.handle_beacon_level(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_HC_STORAGE_TRANSFER_EX: return self->port_craft_.handle_storage_transfer_ex(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_HC_REDSTONE_SET_SIDED:  return self->port_craft_.handle_redstone_set_sided(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_HC_MOD_ITEM_PORT_MARK:  return self->port_craft_.handle_mod_item_port_mark(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_HC_MATCH_CRAFTING:      return self->port_craft_.handle_match_crafting(in_p, in_len, out_p, out_cap);
            default: return -3;
        }
    });
}

int32_t BedrockHostRuntime::sync_client_vfx_dispatch_cb(
    uint32_t op, void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap
) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        ScopedHostUpcallGuard guard;
        auto *self = static_cast<BedrockHostRuntime *>(user);
        if (self == nullptr) return -1;
        switch (op) {
            case MARROW_SYNC_SPAWN_CLIENT_PARTICLE:      return self->client_vfx_.handle_spawn_client_particle(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_SET_PARTICLE_FILTER:        return self->client_vfx_.handle_set_particle_filter(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_POLL_INTERCEPTED_PARTICLES: return self->client_vfx_.handle_poll_intercepted_particles(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_PARTICLE_FILTER_CLEAR_SLOT: return self->client_vfx_.handle_clear_filter_slot(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_BLOCK_TINT_AT:              return self->client_vfx_.handle_block_tint_at(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_CLIENT_DAMAGE_EVENTS:       return self->client_vfx_.handle_client_damage_events(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_CLIENT_BLOCK_EVENTS:        return self->client_vfx_.handle_client_block_events(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_HEIGHTMAP_Y:                return self->client_vfx_.handle_heightmap_y(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_BIOME_CLIMATE_AT:           return self->client_vfx_.handle_biome_climate_at(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_ENTITY_VISUAL_META:         return self->client_vfx_.handle_entity_visual_meta(in_p, in_len, out_p, out_cap);
            case MARROW_SYNC_ITEM_ATTRIBUTE_MODIFIER:    return self->client_vfx_.handle_item_attribute_modifier(in_p, in_len, out_p, out_cap);
            default: return -3;
        }
    });
}

void BedrockHostRuntime::register_all_sync_handlers() {
    marrow_sync_router_init(&sync_router_, this, &BedrockHostRuntime::reentrancy_check_cb);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_COMPONENT_READ, &BedrockHostRuntime::hq_component_read_cb, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_ENTITY_TYPE_CATEGORIES, &BedrockHostRuntime::hq_entity_type_categories_cb, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_DATA_LIST_RESOURCES, &BedrockHostRuntime::hq_data_list_cb, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_DATA_READ_RESOURCE, &BedrockHostRuntime::hq_data_read_cb, this);

    /* Tooltip HostQuery opcodes (HQ 14..22) */
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_TOOLTIP_CONTEXT,
        [](void *u, const uint8_t *i, int32_t il, uint8_t *o, int32_t oc) { return hq_tooltip_dispatch_cb(MARROW_HQ_TOOLTIP_CONTEXT, u, i, il, o, oc); }, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_TOOLTIP_SUPPRESS,
        [](void *u, const uint8_t *i, int32_t il, uint8_t *o, int32_t oc) { return hq_tooltip_dispatch_cb(MARROW_HQ_TOOLTIP_SUPPRESS, u, i, il, o, oc); }, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_TOOLTIP_ADD_LINE,
        [](void *u, const uint8_t *i, int32_t il, uint8_t *o, int32_t oc) { return hq_tooltip_dispatch_cb(MARROW_HQ_TOOLTIP_ADD_LINE, u, i, il, o, oc); }, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_TOOLTIP_ADD_COMPONENT,
        [](void *u, const uint8_t *i, int32_t il, uint8_t *o, int32_t oc) { return hq_tooltip_dispatch_cb(MARROW_HQ_TOOLTIP_ADD_COMPONENT, u, i, il, o, oc); }, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_TOOLTIP_SET_NAME,
        [](void *u, const uint8_t *i, int32_t il, uint8_t *o, int32_t oc) { return hq_tooltip_dispatch_cb(MARROW_HQ_TOOLTIP_SET_NAME, u, i, il, o, oc); }, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_TOOLTIP_PLACED_RECT,
        [](void *u, const uint8_t *i, int32_t il, uint8_t *o, int32_t oc) { return hq_tooltip_dispatch_cb(MARROW_HQ_TOOLTIP_PLACED_RECT, u, i, il, o, oc); }, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_TOOLTIP_LOCK_SLOT,
        [](void *u, const uint8_t *i, int32_t il, uint8_t *o, int32_t oc) { return hq_tooltip_dispatch_cb(MARROW_HQ_TOOLTIP_LOCK_SLOT, u, i, il, o, oc); }, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_ITEM_TOOLTIP_LINES,
        [](void *u, const uint8_t *i, int32_t il, uint8_t *o, int32_t oc) { return hq_tooltip_dispatch_cb(MARROW_HQ_ITEM_TOOLTIP_LINES, u, i, il, o, oc); }, this);
    marrow_sync_router_set_hq(&sync_router_, MARROW_HQ_TOOLTIP_SHOW_ITEM,
        [](void *u, const uint8_t *i, int32_t il, uint8_t *o, int32_t oc) { return hq_tooltip_dispatch_cb(MARROW_HQ_TOOLTIP_SHOW_ITEM, u, i, il, o, oc); }, this);

    /* sync ops */
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_DAMAGE_PLAYER_ITEM, &BedrockHostRuntime::sync_damage_player_item_cb, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_XP_ORB_GET, &BedrockHostRuntime::sync_xp_orb_get_cb, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_XP_ORB_SET, &BedrockHostRuntime::sync_xp_orb_set_cb, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_ENTITY_DATA_GET, &BedrockHostRuntime::sync_entity_data_get_cb, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_ENTITY_DATA_SET, &BedrockHostRuntime::sync_entity_data_set_cb, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_REDSTONE_SIGNAL, &BedrockHostRuntime::sync_hc_redstone_signal_cb, this);
    marrow_sync_router_set_sync(&sync_router_, SYNC_OP_PLAYER_OPEN_MENU, &BedrockHostRuntime::sync_player_open_menu_cb, this);

    /* PublishedSlotTable sync ops (50..54) */
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_PUBLISH_SLOT,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_published_dispatch_cb(MARROW_SYNC_PUBLISH_SLOT, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_UNPUBLISH,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_published_dispatch_cb(MARROW_SYNC_UNPUBLISH, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_DRAIN_DELTAS,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_published_dispatch_cb(MARROW_SYNC_DRAIN_DELTAS, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_UNLOAD_OWNER,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_published_dispatch_cb(MARROW_SYNC_UNLOAD_OWNER, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_UNLOAD_ALL,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_published_dispatch_cb(MARROW_SYNC_UNLOAD_ALL, u, i, il, o, oc); }, this);

    /* PortBus/Container/Crafting sync ops (104..114) */
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_PORT_INFO,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_port_craft_dispatch_cb(MARROW_SYNC_HC_PORT_INFO, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_CONTAINER_INFO,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_port_craft_dispatch_cb(MARROW_SYNC_HC_CONTAINER_INFO, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_CONTAINER_SLOT_GET,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_port_craft_dispatch_cb(MARROW_SYNC_HC_CONTAINER_SLOT_GET, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_CONTAINER_SLOT_NAME,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_port_craft_dispatch_cb(MARROW_SYNC_HC_CONTAINER_SLOT_NAME, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_BEACON_LEVEL,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_port_craft_dispatch_cb(MARROW_SYNC_HC_BEACON_LEVEL, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_STORAGE_TRANSFER_EX,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_port_craft_dispatch_cb(MARROW_SYNC_HC_STORAGE_TRANSFER_EX, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_REDSTONE_SET_SIDED,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_port_craft_dispatch_cb(MARROW_SYNC_HC_REDSTONE_SET_SIDED, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_MOD_ITEM_PORT_MARK,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_port_craft_dispatch_cb(MARROW_SYNC_HC_MOD_ITEM_PORT_MARK, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HC_MATCH_CRAFTING,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_port_craft_dispatch_cb(MARROW_SYNC_HC_MATCH_CRAFTING, u, i, il, o, oc); }, this);

    /* ClientVfxCodec sync ops (400..406, 410..413) */
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_SPAWN_CLIENT_PARTICLE,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_SPAWN_CLIENT_PARTICLE, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_SET_PARTICLE_FILTER,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_SET_PARTICLE_FILTER, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_POLL_INTERCEPTED_PARTICLES,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_POLL_INTERCEPTED_PARTICLES, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_PARTICLE_FILTER_CLEAR_SLOT,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_PARTICLE_FILTER_CLEAR_SLOT, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_BLOCK_TINT_AT,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_BLOCK_TINT_AT, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_CLIENT_DAMAGE_EVENTS,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_CLIENT_DAMAGE_EVENTS, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_CLIENT_BLOCK_EVENTS,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_CLIENT_BLOCK_EVENTS, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_HEIGHTMAP_Y,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_HEIGHTMAP_Y, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_BIOME_CLIMATE_AT,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_BIOME_CLIMATE_AT, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_ENTITY_VISUAL_META,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_ENTITY_VISUAL_META, u, i, il, o, oc); }, this);
    marrow_sync_router_set_sync(&sync_router_, MARROW_SYNC_ITEM_ATTRIBUTE_MODIFIER,
        [](void *u, const uint8_t *i, uint32_t il, uint8_t *o, uint32_t oc) { return sync_client_vfx_dispatch_cb(MARROW_SYNC_ITEM_ATTRIBUTE_MODIFIER, u, i, il, o, oc); }, this);

    marrow_sync_router_bind_global(&sync_router_);
}

bool BedrockHostRuntime::publish_host_locale_mlc2(
    const std::string &locale_tag,
    const std::map<std::string, std::string> &translations
) {
    auto encoded = BedrockAssetTranslator::encode_mlc2_single_locale(locale_tag, translations);
    if (encoded.empty()) return false;
    host_locale_mlc2_ = std::move(encoded);
    if (lib_.loaded) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_HOST_LOCALE_REGION,
                                      host_locale_mlc2_.data(), host_locale_mlc2_.size());
    }
    return true;
}

bool BedrockHostRuntime::publish_client_recipes_mrb1(const std::vector<Mrb1RecipeEntry> &recipes) {
    auto encoded = BedrockAssetTranslator::encode_mrb1_recipes(recipes);
    if (encoded.empty()) return false;
    client_recipes_mrb1_ = std::move(encoded);
    if (lib_.loaded) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_CLIENT_RECIPES_REGION,
                                      client_recipes_mrb1_.data(), client_recipes_mrb1_.size());
    }
    return true;
}

void BedrockHostRuntime::register_all_rings_with_runtime() {
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_CHUNK_INGEST_RING_PTR,
                                  chunk_ingest_ring_.base,
                                  MARROW_RING_HEADER_BYTES + chunk_ingest_ring_.capacity);
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_WORLD_META_RING,
                                  world_meta_ring_.base,
                                  MARROW_RING_HEADER_BYTES + world_meta_ring_.capacity);
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_BLOCK_CHANGE_RING,
                                  block_change_ring_.base,
                                  MARROW_RING_HEADER_BYTES + block_change_ring_.capacity);
    if (gpu_meta_ring_.base != nullptr) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_GPU_META_RING,
                                      gpu_meta_ring_.base,
                                      MARROW_RING_HEADER_BYTES + gpu_meta_ring_.capacity);
    }
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_ENTITY_MIRROR_RING,
                                  entity_mirror_ring_.base,
                                  MARROW_RING_HEADER_BYTES + entity_mirror_ring_.capacity);
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_LOSSY_NET_RX_RING,
                                  lossy_net_rx_ring_.base,
                                  MARROW_RING_HEADER_BYTES + lossy_net_rx_ring_.capacity);
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_LOSSY_NET_TX_RING,
                                  lossy_net_tx_ring_.base,
                                  MARROW_RING_HEADER_BYTES + lossy_net_tx_ring_.capacity);
    if (screen_notify_ring_.base != nullptr && screen_notify_ring_.capacity > 0u) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_SCREEN_NOTIFY_RING,
                                      screen_notify_ring_.base,
                                      MARROW_RING_HEADER_BYTES + screen_notify_ring_.capacity);
    }
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_SERVER_EVENT_REGION,
                                  server_event_box_, MSE1_MAILBOX_BYTES);
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_PORT_IO_REGION,
                                  port_io_box_, 4096u);
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_CRAFT_EVAL_REGION,
                                  craft_eval_box_, 512u);
    marrow_lib_register_ring_desc(&lib_, MARROW_CFG_BLOCK_EVENT_REGION,
                                  block_event_box_, 256u);
    if (!host_locale_mlc2_.empty()) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_HOST_LOCALE_REGION,
                                      host_locale_mlc2_.data(), host_locale_mlc2_.size());
    }
    if (!client_recipes_mrb1_.empty()) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_CLIENT_RECIPES_REGION,
                                      client_recipes_mrb1_.data(), client_recipes_mrb1_.size());
    }
    if (!block_facts_mbf1_.empty()) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_BLOCK_FACTS_REGION,
                                      block_facts_mbf1_.data(), block_facts_mbf1_.size());
    }
    if (!block_extra_mbx1_.empty()) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_BLOCK_EXTRA_REGION,
                                      block_extra_mbx1_.data(), block_extra_mbx1_.size());
    }
    if (!block_appearance_mba1_.empty()) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_BLOCK_APPEARANCE_REGION,
                                      block_appearance_mba1_.data(), block_appearance_mba1_.size());
    }
    if (!registry_ids_mrg1_.empty()) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_REGISTRY_IDS_STATIC_REGION,
                                      registry_ids_mrg1_.data(), registry_ids_mrg1_.size());
    }
    if (mrhi_arena_.base != nullptr && mrhi_arena_.total_bytes > 0u) {
        marrow_lib_register_ring_desc(&lib_, MARROW_CFG_MRHI_ARENA_REGION,
                                      mrhi_arena_.base, mrhi_arena_.total_bytes);
    }

    marrow_lib_register_host_query(&lib_, &marrow_sync_router_global_hq_trampoline);
    marrow_lib_register_host_sync_call(&lib_, &marrow_sync_router_global_sync_trampoline);
}

bool BedrockHostRuntime::publish_entity_registry_mrg1() {
    auto entries = spi_.entity_type_registry();
    if (entries.empty()) return false;
    std::string lines;
    lines.reserve(entries.size() * 24u);
    for (const auto &kv : entries) {
        if (kv.first.empty()) continue;
        lines.append(kv.first);
        lines.push_back('\n');
    }
    if (lines.empty()) return false;

    const uint64_t reg_hash = marrow_id_hash("minecraft:entity_type");
    const size_t total = 16u + 16u + lines.size();
    std::vector<uint8_t> buf(total, 0u);
    marrow_store_u32_le(buf.data() + 0u, MRG1_MAGIC);
    marrow_store_u32_le(buf.data() + 4u, 1u);
    marrow_store_u32_le(buf.data() + 8u, 1u); /* registry_count = 1 */
    marrow_store_u32_le(buf.data() + 12u, 0u);
    marrow_store_u64_le(buf.data() + 16u, reg_hash);
    marrow_store_u32_le(buf.data() + 24u, 0u);
    marrow_store_u32_le(buf.data() + 28u, static_cast<uint32_t>(lines.size()));
    std::memcpy(buf.data() + 32u, lines.data(), lines.size());

    registry_ids_mrg1_ = std::move(buf);
    if (lib_.loaded) {
        return marrow_lib_register_ring_desc(&lib_, MARROW_CFG_REGISTRY_IDS_STATIC_REGION,
                                             registry_ids_mrg1_.data(), registry_ids_mrg1_.size()) == 0;
    }
    return true;
}

bool BedrockHostRuntime::publish_block_facts_mbf1(bool force) {
    uint32_t cnt = block_remapper_.count();
    if (!force && cnt == block_facts_published_count_ && !block_facts_mbf1_.empty() &&
        !block_extra_mbx1_.empty() && !block_appearance_mba1_.empty()) {
        return true;
    }
    auto tbl = block_remapper_.build_world_mirror_mbf1_table();
    auto mbx = block_remapper_.build_world_mirror_mbx1_table();
    auto mba = block_remapper_.build_world_mirror_mba1_table(++block_appearance_epoch_);
    if (tbl.size() < 48u || mbx.size() < 40u || mba.size() < 32u) return false;
    block_facts_mbf1_ = std::move(tbl);
    block_extra_mbx1_ = std::move(mbx);
    block_appearance_mba1_ = std::move(mba);
    block_facts_published_count_ = cnt;
    if (lib_.loaded) {
        bool ok1 = marrow_lib_register_ring_desc(&lib_, MARROW_CFG_BLOCK_FACTS_REGION,
                                                 block_facts_mbf1_.data(), block_facts_mbf1_.size()) == 0;
        bool ok2 = marrow_lib_register_ring_desc(&lib_, MARROW_CFG_BLOCK_EXTRA_REGION,
                                                 block_extra_mbx1_.data(), block_extra_mbx1_.size()) == 0;
        bool ok3 = marrow_lib_register_ring_desc(&lib_, MARROW_CFG_BLOCK_APPEARANCE_REGION,
                                                 block_appearance_mba1_.data(), block_appearance_mba1_.size()) == 0;
        return ok1 && ok2 && ok3;
    }
    return true;
}

bool BedrockHostRuntime::start(const BedrockHostConfig &cfg, std::string &err_out) {
    if (started_) return true;
    cfg_ = cfg;
    stats_ = BedrockRuntimeStats{};

    /* 1. Load marrow.dll / libmarrow.so (BLD-001: never unloaded). */
    char lib_err[256]{};
    if (marrow_lib_load(&lib_, cfg_.marrow_lib_path.c_str(), lib_err, sizeof(lib_err)) != 0) {
        err_out = std::string("Failed to load Marrow runtime: ") + lib_err;
        return false;
    }

    /* 2. Allocate 128-byte-aligned 4096 B HostFrame and all SPSC rings + off-heap mailboxes. */
    if (!marrow_frame_alloc(&frame_)) {
        err_out = "Failed to allocate aligned HostFrame";
        return false;
    }

    legacy_event_ring_ = static_cast<uint8_t *>(marrow_alloc_aligned(MARROW_EVENT_RING_BYTES, MARROW_HOST_ALIGNMENT));
    legacy_cmd_ring_   = static_cast<uint8_t *>(marrow_alloc_aligned(MARROW_CMD_RING_BYTES, MARROW_HOST_ALIGNMENT));
    packet_arena_      = static_cast<uint8_t *>(marrow_alloc_aligned(MARROW_PACKET_ARENA_BYTES, MARROW_HOST_ALIGNMENT));
    server_event_box_  = static_cast<uint8_t *>(marrow_alloc_aligned(MSE1_MAILBOX_BYTES, MARROW_HOST_ALIGNMENT));
    port_io_box_       = static_cast<uint8_t *>(marrow_alloc_aligned(4096u, MARROW_HOST_ALIGNMENT));
    craft_eval_box_    = static_cast<uint8_t *>(marrow_alloc_aligned(512u, MARROW_HOST_ALIGNMENT));
    block_event_box_   = static_cast<uint8_t *>(marrow_alloc_aligned(256u, MARROW_HOST_ALIGNMENT));

    if (!legacy_event_ring_ || !legacy_cmd_ring_ || !packet_arena_ || !server_event_box_ ||
        !port_io_box_ || !craft_eval_box_ || !block_event_box_) {
        err_out = "Failed to allocate off-heap Marrow buffers";
        stop();
        return false;
    }

    init_legacy_ring_header(legacy_event_ring_, static_cast<uint32_t>(MARROW_EVENT_RING_CAP));
    init_legacy_ring_header(legacy_cmd_ring_, static_cast<uint32_t>(MARROW_CMD_RING_DATA_BYTES));
    init_legacy_ring_header(packet_arena_ + MARROW_PACKET_C2S_OFF, static_cast<uint32_t>(MARROW_PACKET_RING_DATA_BYTES));
    init_legacy_ring_header(packet_arena_ + MARROW_PACKET_S2C_OFF, static_cast<uint32_t>(MARROW_PACKET_RING_DATA_BYTES));
    std::memset(server_event_box_, 0, MSE1_MAILBOX_BYTES);
    std::memset(port_io_box_, 0, 4096u);
    std::memset(craft_eval_box_, 0, 512u);
    std::memset(block_event_box_, 0, 256u);

    if (!cfg_.is_server) {
        constexpr size_t kMrhiArenaBytes = 12u * 1024u * 1024u + MARROW_MRHI_ARENA_HEADER_BYTES;
        mrhi_arena_mem_ = static_cast<uint8_t *>(marrow_alloc_aligned(kMrhiArenaBytes, MARROW_HOST_ALIGNMENT));
        if (mrhi_arena_mem_ == nullptr || !marrow_mrhi_arena_init(&mrhi_arena_, mrhi_arena_mem_, kMrhiArenaBytes)) {
            err_out = "Failed to allocate 3-slab client MRHI arena";
            stop();
            return false;
        }
        mrhi_slab_drained_[0] = mrhi_slab_drained_[1] = mrhi_slab_drained_[2] = 0u;
    }

    if (!cfg_.vanilla_rp_dir.empty()) assets_.set_vanilla_rp_dir(cfg_.vanilla_rp_dir);
    if (!cfg_.vanilla_bp_dir.empty()) assets_.set_vanilla_bp_dir(cfg_.vanilla_bp_dir);

    bool rings_ok =
        marrow_dual_ring_alloc(&client_event_ring_, 65536ULL) &&
        marrow_dual_ring_alloc(&server_event_ring_, 65536ULL) &&
        marrow_dual_ring_alloc(&client_cmd_ring_,   65536ULL) &&
        marrow_dual_ring_alloc(&server_cmd_ring_,   65536ULL) &&
        marrow_dual_ring_alloc(&diag_ring_,         65536ULL) &&
        marrow_dual_ring_alloc(&chunk_ingest_ring_, 4ULL * 1024ULL * 1024ULL) &&
        marrow_dual_ring_alloc(&block_change_ring_, 65536ULL) &&
        marrow_dual_ring_alloc(&world_meta_ring_,   256ULL * 1024ULL) &&
        marrow_dual_ring_alloc(&entity_mirror_ring_, 2ULL * 1024ULL * 1024ULL) &&
        marrow_dual_ring_alloc(&lossy_net_rx_ring_, 128ULL * 1024ULL) &&
        marrow_dual_ring_alloc(&lossy_net_tx_ring_, 128ULL * 1024ULL) &&
        marrow_dual_ring_alloc(&screen_notify_ring_, 16ULL * 1024ULL) &&
        (cfg_.is_server || marrow_dual_ring_alloc(&gpu_meta_ring_, 65536ULL));
    if (!rings_ok) {
        err_out = "Failed to allocate DualSpscRings";
        stop();
        return false;
    }

    /* 3. Initialize HostFrame header, flags, capabilities, and ring addresses. */
    uint32_t host_flags = 0u;
    if (cfg_.is_server) host_flags |= MARROW_HOST_FLAG_SERVER;
    if (cfg_.headless)  host_flags |= MARROW_HOST_FLAG_HEADLESS;

    const uint64_t host_caps = MARROW_HCAP_PLAYER_INV | MARROW_HCAP_MULTIPLAYER;

    uint32_t mc_code = cfg_.mc_version_code != 0u ? cfg_.mc_version_code : spi_.mc_version_code();
    marrow_frame_init(&frame_, mc_code, host_flags, host_caps);

    marrow_frame_set_u64(&frame_, MARROW_HF_EVENT_RING_ADDR,        reinterpret_cast<uintptr_t>(legacy_event_ring_));
    marrow_frame_set_u64(&frame_, MARROW_HF_CMD_RING_ADDR,          reinterpret_cast<uintptr_t>(legacy_cmd_ring_));
    marrow_frame_set_u64(&frame_, MARROW_HF_PACKET_ARENA_ADDR,      reinterpret_cast<uintptr_t>(packet_arena_));
    marrow_frame_set_u64(&frame_, MARROW_HF_MAIN_CHUNK_BUF_ADDR,    reinterpret_cast<uintptr_t>(chunk_ingest_ring_.base));
    marrow_frame_set_u64(&frame_, MARROW_HF_CLIENT_EVENT_RING_ADDR, reinterpret_cast<uintptr_t>(client_event_ring_.base));
    marrow_frame_set_u64(&frame_, MARROW_HF_SERVER_EVENT_RING_ADDR, reinterpret_cast<uintptr_t>(server_event_ring_.base));
    marrow_frame_set_u64(&frame_, MARROW_HF_CLIENT_CMD_RING_ADDR,   reinterpret_cast<uintptr_t>(client_cmd_ring_.base));
    marrow_frame_set_u64(&frame_, MARROW_HF_SERVER_CMD_RING_ADDR,   reinterpret_cast<uintptr_t>(server_cmd_ring_.base));
    marrow_frame_set_u64(&frame_, MARROW_HF_DIAG_RING_ADDR,         reinterpret_cast<uintptr_t>(diag_ring_.base));
    marrow_frame_set_u64(&frame_, MARROW_HF_WALL_TIME_NS,           monotonic_ns());

    /* 4. Register synchronous upcalls, config paths, rings, and .clot packs BEFORE marrow_init. */
    register_all_sync_handlers();

    std::string world_dir = !cfg_.world_dir.empty() ? cfg_.world_dir : spi_.world_save_dir();
    if (!cfg_.game_dir.empty()) {
        marrow_lib_set_config_str(&lib_, true, "game_dir", cfg_.game_dir.c_str());
    }
    if (!world_dir.empty()) {
        marrow_lib_set_config_str(&lib_, true, "world_dir", world_dir.c_str());
    }
    marrow_lib_set_config_u64_dec(&lib_, true, MARROW_CFG_WORLD_SEED, spi_.world_seed());
    marrow_lib_set_config_str(&lib_, true, "marrow.headless", cfg_.headless ? "1" : "0");

    /* Extract MBPK + MBCT from each Bedrock .clot and mount virtual BP/RP packs via SPI BEFORE world load. */
    mounted_packs_.clear();
    for (size_t i = 0; i < cfg_.clot_paths.size(); ++i) {
        MarrowMmetMeta mmet{};
        VirtualPackMount mbpk{};
        MbctLookup clot_mbct{};
        std::string clot_err;
        if (load_bedrock_tables_from_clot_file(cfg_.clot_paths[i], &mmet, &mbpk, &clot_mbct, clot_err)) {
            if (!marrow_mc_code_is_bedrock(mmet.mc_code)) {
                char ver_buf[32] = {};
                marrow_format_mc_code(mmet.mc_code, ver_buf, sizeof(ver_buf));
                err_out = "This pack was fused for Minecraft Java " + std::string(ver_buf) +
                          ". Fuse it with --mc bedrock:<version>: " + cfg_.clot_paths[i];
                stop();
                return false;
            }
            if (!mbpk.bp_uuid.empty() || !mbpk.rp_uuid.empty()) {
                assets_.register_virtual_pack_icons(mbpk);
                std::string mnt_err;
                if (!spi_.mount_virtual_packs(mbpk, mnt_err)) {
                    err_out = "SPI mount_virtual_packs failed: " + mnt_err;
                    stop();
                    return false;
                }
                mounted_packs_.push_back(std::move(mbpk));
            }
            if (!clot_mbct.entries.empty()) {
                mbct_ = std::move(clot_mbct);
            }
        }
        std::string key = (i == 0u) ? "clot_path" : ("clot_path." + std::to_string(i));
        marrow_lib_set_config_str(&lib_, true, key.c_str(), cfg_.clot_paths[i].c_str());
    }

    register_all_rings_with_runtime();
    load_mod_config_files();

    /* 5. Call marrow_init and fire lifecycle hooks (HOOK_INIT -> HOOK_REGISTER_CONTENT -> HOOK_WORLD_LOAD). */
    ensure_blood_thread_attached(lib_);
    int32_t init_rc = marrow_lib_init(&lib_, frame_.bytes, 0ULL);
    if (init_rc != 0) {
        err_out = "marrow_init failed with rc=" + std::to_string(init_rc);
        stop();
        return false;
    }

    /* Re-register sideband rings post-init (runtime attaches pointers after HostBridge creation). */
    register_all_rings_with_runtime();
    publish_block_facts_mbf1(true);
    publish_entity_registry_mrg1();
    spi_.bind_block_remapper(&block_remapper_);

    /* 6. Start optional loopback Agent HTTP server & UDP sideband transport. */
    if (cfg_.enable_agent_http) {
        AgentHttpCallbacks http_cb{};
        http_cb.get_state_json = [this]() { return build_agent_state_json(); };
        http_cb.get_tree_json = [this]() -> std::string {
            if (cfg_.tree_provider) {
                return cfg_.tree_provider();
            }
            return query_ui_tree_json();
        };
        http_cb.get_bench_json = [this]() -> std::string {
            if (cfg_.bench_provider) {
                return cfg_.bench_provider();
            }
            return build_agent_bench_json();
        };
        http_cb.get_logs_json = [this](const std::string &query) { return build_agent_logs_json(query); };
        http_cb.post_act = [this](const std::string &body) -> AgentHttpResponse {
            if (cfg_.act_handler) {
                return cfg_.act_handler(body);
            }
            auto extract_str = [&](const char *key, std::string &out) -> bool {
                std::string pat = std::string("\"") + key + "\"";
                size_t p = body.find(pat);
                if (p == std::string::npos) return false;
                size_t c = body.find(':', p + pat.size());
                if (c == std::string::npos) return false;
                size_t q1 = body.find('"', c + 1u);
                if (q1 == std::string::npos) return false;
                size_t q2 = body.find('"', q1 + 1u);
                if (q2 == std::string::npos) return false;
                out = body.substr(q1 + 1u, q2 - q1 - 1u);
                return true;
            };
            auto extract_i32 = [&](const char *key, int32_t &out) -> bool {
                std::string pat = std::string("\"") + key + "\"";
                size_t p = body.find(pat);
                if (p == std::string::npos) return false;
                size_t c = body.find(':', p + pat.size());
                if (c == std::string::npos) return false;
                size_t s = c + 1u;
                while (s < body.size() && (body[s] == ' ' || body[s] == '\t')) ++s;
                if (s >= body.size()) return false;
                char *ep = nullptr;
                long v = std::strtol(body.c_str() + s, &ep, 10);
                if (ep == body.c_str() + s) return false;
                out = static_cast<int32_t>(v);
                return true;
            };
            std::string type;
            extract_str("type", type);
            if (type == "mod_reload") {
                int32_t slot_i = -1;
                std::string rel_path;
                bool has_slot = extract_i32("slot", slot_i);
                bool has_path = extract_str("path", rel_path);
                if (!has_slot || slot_i < 0 || slot_i >= 256 || !has_path || !is_safe_dev_rel_path(rel_path)) {
                    std::string bad = "{\"ok\":false,\"error\":\"invalid slot or unsafe mod_reload path\"}";
                    AgentHttpResponse r{400, "application/json", {}};
                    r.body.assign(bad.begin(), bad.end());
                    return r;
                }
                auto res = std::make_shared<PendingReloadResult>();
                {
                    PendingServerAct act{};
                    act.type = "mod_reload";
                    act.slot = static_cast<uint32_t>(slot_i);
                    act.rel_path = rel_path;
                    act.reload_res = res;
                    std::lock_guard<std::mutex> lk(pending_acts_mu_);
                    pending_acts_.push_back(std::move(act));
                }
                std::unique_lock<std::mutex> rlk(res->mu);
                bool finished = res->cv.wait_for(rlk, std::chrono::milliseconds(3000),
                                                 [&]() { return res->done; });
                if (!finished) {
                    std::string err = "{\"ok\":false,\"error\":\"mod_reload timed out waiting for server tick\"}";
                    AgentHttpResponse r{500, "application/json", {}};
                    r.body.assign(err.begin(), err.end());
                    return r;
                }
                if (!res->ok) {
                    std::string err = "{\"ok\":false,\"error\":\"" + res->error + "\"}";
                    AgentHttpResponse r{400, "application/json", {}};
                    r.body.assign(err.begin(), err.end());
                    return r;
                }
                std::string ok = "{\"ok\":true,\"slot\":" + std::to_string(slot_i) + ",\"message\":\"reloaded\"}";
                AgentHttpResponse r{200, "application/json", {}};
                r.body.assign(ok.begin(), ok.end());
                return r;
            }
            if (type == "set_config") {
                std::string key, value;
                extract_str("key", key);
                extract_str("value", value);
                queue_config(std::move(key), std::move(value));
                std::string ok = "{\"ok\":true,\"queued\":\"set_config\"}";
                AgentHttpResponse r{200, "application/json", {}};
                r.body.assign(ok.begin(), ok.end());
                return r;
            }
            if (type == "interact" || type == "item_use") {
                PendingServerAct act{};
                act.type = type;
                extract_i32("dim", act.dim);
                extract_i32("x", act.x);
                extract_i32("y", act.y);
                extract_i32("z", act.z);
                int32_t f = 1;
                if (extract_i32("face", f)) act.face = static_cast<uint8_t>(std::clamp(f, 0, 5));
                extract_str("block_id", act.block_id);
                extract_str("item_id", act.item_id);
                {
                    std::lock_guard<std::mutex> lk(pending_acts_mu_);
                    pending_acts_.push_back(std::move(act));
                }
                std::string ok = "{\"ok\":true,\"queued\":\"" + type + "\"}";
                AgentHttpResponse r{200, "application/json", {}};
                r.body.assign(ok.begin(), ok.end());
                return r;
            }
            std::string ok = "{\"ok\":true,\"echo_bytes\":" + std::to_string(body.size()) + "}";
            AgentHttpResponse r{200, "application/json", {}};
            r.body.assign(ok.begin(), ok.end());
            return r;
        };
        http_cb.post_wait = [this](const std::string &body) -> AgentHttpResponse {
            if (cfg_.wait_handler) {
                return cfg_.wait_handler(body);
            }
            std::string ok = "{\"ok\":true,\"server_ticks\":" + std::to_string(stats_.server_ticks) + "}";
            AgentHttpResponse r{200, "application/json", {}};
            r.body.assign(ok.begin(), ok.end());
            return r;
        };
        if (cfg_.screenshot_provider) {
            http_cb.get_screenshot_png = cfg_.screenshot_provider;
        }
        std::string http_err;
        if (!agent_http_.start(cfg_.game_dir, cfg_.agent_http_port, std::move(http_cb), http_err)) {
            err_out = http_err;
            stop();
            return false;
        }
        marrow_frame_set_u32(&frame_, MARROW_HF_CONTROL_PORT, agent_http_.port());
    }

    if (cfg_.enable_udp_sideband) {
        std::string udp_err;
        if (!udp_sideband_.open("127.0.0.1", cfg_.udp_port, udp_err)) {
            err_out = udp_err;
            stop();
            return false;
        }
    }

    /* 7. Derive deterministic world identity and publish MWM1 world metadata. */
    derive_world_id_16(world_dir, spi_.world_seed(), world_id_bytes_);
    publish_world_metadata(0, 0ULL, 0ULL);

    started_ = true;

    dispatch_hook(MARROW_HOOK_INIT);
    dispatch_hook(MARROW_HOOK_REGISTER_CONTENT);
    dispatch_hook(MARROW_HOOK_WORLD_LOAD);
    drain_commands();

    /* 8. Install Bedrock engine hooks via SPI. */
    BedrockHostCallbacks spi_cb{};
    spi_cb.on_server_tick = [this](uint64_t tick, int32_t dim) { on_server_tick(tick, dim); };
    if (cfg_.on_client_tick_cb) {
        spi_cb.on_client_tick = cfg_.on_client_tick_cb;
    }
    spi_cb.on_chunk_load = [this](int32_t dim, int32_t cx, int32_t cz) {
        MarrowEventRecord ev{static_cast<uint16_t>(MARROW_EV_CHUNK_LOAD), 0u, cx, cz, static_cast<uint32_t>(dim)};
        push_server_event(ev);
        dispatch_hook(MARROW_HOOK_CHUNK_LOAD);
        drain_commands();
    };
    spi_cb.on_chunk_unload = [this](int32_t dim, int32_t cx, int32_t cz) {
        on_chunk_unloaded(dim, cx, cz, 0u);
    };
    spi_cb.on_player_join = [this](const BedrockPlayerState &p) { on_player_join(p); };
    spi_cb.on_player_leave = [this](uint64_t pid) { on_player_leave(pid); };
    spi_cb.on_xp_orb_event = [this](uint8_t k, int32_t dim, uint64_t pid,
                                    const BedrockXpOrb &prim, const BedrockXpOrb *oth) {
        return on_xp_orb_event(k, dim, pid, prim, oth);
    };
    spi_cb.on_entity_spawn_check = [this](uint8_t sk, uint8_t r, uint8_t cat, uint8_t fl,
                                          int32_t dim, uint32_t pid, uint64_t th,
                                          double x, double y, double z) {
        return on_entity_spawn_check(sk, r, cat, fl, dim, pid, th, x, y, z);
    };
    spi_cb.on_item_action = [this](uint64_t pid, int32_t dim, uint64_t ih, uint8_t hand,
                                   uint32_t fl, int32_t bx, int32_t by, int32_t bz,
                                   int32_t face, uint64_t bh, uint32_t bsid) {
        return on_item_action(pid, dim, ih, hand, fl, bx, by, bz, face, bh, bsid);
    };
    spi_cb.on_block_interact = [this](uint64_t pid, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                                      uint8_t face, uint8_t hand, uint32_t fl, uint64_t ih,
                                      uint64_t bh, uint32_t bsid) {
        return on_block_interact(pid, dim, bx, by, bz, face, hand, fl, ih, bh, bsid);
    };
    spi_cb.on_block_place = [this](uint64_t pid, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                                   uint8_t face, uint8_t hand, uint32_t fl, uint64_t ih,
                                   uint64_t bh, uint32_t bsid) {
        return on_block_place(pid, dim, bx, by, bz, face, hand, fl, ih, bh, bsid);
    };
    spi_cb.on_block_break = [this](uint64_t pid, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                                   uint8_t face, uint8_t hand, uint32_t fl, uint64_t ih,
                                   uint64_t bh, uint32_t bsid) {
        return on_block_break(pid, dim, bx, by, bz, face, hand, fl, ih, bh, bsid);
    };
    spi_cb.on_dense_subchunk_ready = [this](int32_t dim, int32_t sx, int32_t sy, int32_t sz,
                                            uint32_t gen, const uint32_t states_yzx[4096],
                                            const uint8_t *sky_light_2048,
                                            const uint8_t *block_light_2048) {
        on_dense_subchunk_ready(dim, sx, sy, sz, gen, states_yzx, sky_light_2048, block_light_2048);
    };
    spi_cb.on_client_section = [this](const ClientSection &s) { return on_client_section(s); };
    spi_cb.on_block_changed = [this](int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t state) {
        on_block_changed(dim, x, y, z, state);
    };
    spi_cb.on_custom_c2s_packet = [this](uint64_t pid, uint64_t ch, const uint8_t *p, size_t l) {
        on_custom_c2s_packet(pid, ch, p, l);
    };
    spi_cb.on_custom_s2c_packet = [this](uint64_t ch, const uint8_t *p, size_t l) {
        on_custom_s2c_packet(ch, p, l);
    };
    spi_cb.on_world_save = [this]() { on_world_save(); };
    spi_cb.on_shutdown = [this]() { stop(); };

    std::string hook_err;
    if (!spi_.install_hooks(spi_cb, hook_err)) {
        err_out = "SPI install_hooks failed: " + hook_err;
        stop();
        return false;
    }

    return true;
}

void BedrockHostRuntime::stop() noexcept {
    if (started_) {
        spi_.remove_hooks();
        on_world_save();
        dispatch_hook(MARROW_HOOK_SHUTDOWN);
        marrow_lib_shutdown(&lib_);
        started_ = false;
    }
    drain_logs(); /* also after a failed start: the reason is in there */
    agent_http_.stop();
    udp_sideband_.close();
    marrow_sync_router_bind_global(nullptr);

    marrow_dual_ring_free(&client_event_ring_);
    marrow_dual_ring_free(&server_event_ring_);
    marrow_dual_ring_free(&client_cmd_ring_);
    marrow_dual_ring_free(&server_cmd_ring_);
    marrow_dual_ring_free(&diag_ring_);
    marrow_dual_ring_free(&chunk_ingest_ring_);
    marrow_dual_ring_free(&world_meta_ring_);
    marrow_dual_ring_free(&block_change_ring_);
    marrow_dual_ring_free(&gpu_meta_ring_);
    sent_atmosphere_ = {};
    sent_camera_state_ = {};
    sent_camera_matrices_ = {};
    marrow_dual_ring_free(&entity_mirror_ring_);
    marrow_dual_ring_free(&lossy_net_rx_ring_);
    marrow_dual_ring_free(&lossy_net_tx_ring_);
    marrow_dual_ring_free(&screen_notify_ring_);
    pending_s2c_dispatch_.store(false, std::memory_order_relaxed);
    pending_c2s_dispatch_.store(false, std::memory_order_relaxed);

    marrow_free_aligned(legacy_event_ring_); legacy_event_ring_ = nullptr;
    marrow_free_aligned(legacy_cmd_ring_);   legacy_cmd_ring_ = nullptr;
    marrow_free_aligned(packet_arena_);      packet_arena_ = nullptr;
    marrow_free_aligned(server_event_box_);  server_event_box_ = nullptr;
    marrow_free_aligned(port_io_box_);       port_io_box_ = nullptr;
    marrow_free_aligned(craft_eval_box_);    craft_eval_box_ = nullptr;
    marrow_free_aligned(block_event_box_);   block_event_box_ = nullptr;
    marrow_free_aligned(mrhi_arena_mem_);    mrhi_arena_mem_ = nullptr;
    mrhi_arena_ = MarrowMrhiArena{};
    marrow_frame_free(&frame_);
}

void BedrockHostRuntime::push_server_event(const MarrowEventRecord &ev) {
    uint8_t rec[16];
    marrow_store_u16_le(rec + 0u, ev.kind);
    marrow_store_u16_le(rec + 2u, ev.mods);
    marrow_store_i32_le(rec + 4u, ev.a);
    marrow_store_i32_le(rec + 8u, ev.b);
    marrow_store_u32_le(rec + 12u, ev.c);
    marrow_dual_ring_try_push(&server_event_ring_, rec, 16u);
}

uint32_t BedrockHostRuntime::dispatch_hook(uint64_t hook_bit) {
    if (!started_ || g_in_marrow_host_op) {
        return 0u;
    }
    ensure_blood_thread_attached(lib_);
    marrow_frame_set_u32(&frame_, MARROW_HF_OUT_FLAGS, 0u);
    marrow_frame_set_u64(&frame_, MARROW_HF_WALL_TIME_NS, monotonic_ns());
    if (hook_bit == MARROW_HOOK_CLIENT_TICK) ++stats_.client_ticks;
    uint32_t out = marrow_lib_dispatch(&lib_, frame_.bytes, hook_bit);
    stats_.last_trap_count = marrow_frame_get_u32(&frame_, MARROW_HF_TRAP_COUNT);
    return out;
}

void BedrockHostRuntime::publish_client_view(const GdkClientLiveState &cs) {
    if (!started_ || gpu_meta_ring_.base == nullptr) return;
    auto send = [this](const auto &record, auto &sent) {
        if (record == sent) return;
        if (marrow_dual_ring_try_push(&gpu_meta_ring_, record.data(), static_cast<uint32_t>(record.size()))) sent = record;
    };
    std::array<uint8_t, MGM1_CAMERA_STATE_BYTES> state;
    encode_mgm1_camera_state(cs, state.data());
    send(state, sent_camera_state_);
    std::array<uint8_t, MGM1_CAMERA_MATRICES_BYTES> matrices;
    encode_mgm1_camera_matrices(cs, matrices.data());
    send(matrices, sent_camera_matrices_);
    if (!cs.in_world) return;

    const ClientAtmosphere air = compute_client_atmosphere(cs);
    std::array<uint8_t, MGM1_ATMOSPHERE_INFO_BYTES> atmosphere;
    encode_mgm1_atmosphere(air, atmosphere.data());
    send(atmosphere, sent_atmosphere_);
    marrow_frame_set_u64(&frame_, MARROW_HF_WORLD_TIME_TICKS, cs.world_day_time);
    marrow_frame_set_f32(&frame_, MARROW_HF_SUN_ANGLE_RAD, air.sun_angle);
    marrow_frame_set_f32(&frame_, MARROW_HF_RAIN_STRENGTH, air.rain);
    marrow_frame_set_f32(&frame_, MARROW_HF_THUNDER_STRENGTH, std::clamp(cs.thunder_level, 0.0f, 1.0f));
    marrow_frame_set_u32(&frame_, MARROW_HF_EYE_IN_WATER, cs.camera_fog_type);
    marrow_frame_set_f32(&frame_, MARROW_HF_DEPTH_FAR, air.depth_far);
    marrow_frame_set_f32(&frame_, MARROW_HF_RENDER_DISTANCE, air.render_distance);
}

void BedrockHostRuntime::publish_world_metadata(
    int32_t dim, uint64_t game_time, uint64_t day_time,
    float rain_level, float thunder_level
) {
    /* 1. OP_WORLD_IDENTITY_SET (64 B) */
    uint8_t id_rec[64]{};
    const char *dim_name = (dim == -1) ? "minecraft:the_nether"
                         : (dim == 1)  ? "minecraft:the_end"
                                       : "minecraft:overworld";
    uint64_t dim_hash = marrow_id_hash(dim_name);
    marrow_store_u32_le(id_rec + 0u, MWM1_MAGIC);
    marrow_store_u32_le(id_rec + 4u, MWM1_OP_WORLD_ID_SET);
    std::memcpy(id_rec + 8u, world_id_bytes_, 16u);
    marrow_store_u64_le(id_rec + 24u, dim_hash);
    marrow_store_u64_le(id_rec + 32u, dim_hash);
    marrow_store_u64_le(id_rec + 40u, world_epoch_);
    marrow_store_u64_le(id_rec + 48u, dim_epoch_);
    marrow_store_i32_le(id_rec + 56u, dim);
    id_rec[60] = 1u; /* source = local world */
    id_rec[61] = 2u; /* confidence = authoritative */
    marrow_store_u16_le(id_rec + 62u, 0u);
    marrow_dual_ring_try_push(&world_meta_ring_, id_rec, sizeof(id_rec));

    /* 2. OP_WORLD_INFO_SET (48 B) with Bedrock dimension-aware Y-bounds. */
    int32_t min_y = (dim == 0) ? -64 : 0;
    int32_t height = (dim == 0) ? 384 : (dim == -1 ? 128 : 256);
    uint8_t wi_rec[48]{};
    marrow_store_u32_le(wi_rec + 0u, MWM1_MAGIC);
    marrow_store_u32_le(wi_rec + 4u, MWM1_OP_WORLD_INFO_SET);
    marrow_store_i32_le(wi_rec + 8u, dim);
    marrow_store_u64_le(wi_rec + 12u, game_time);
    marrow_store_u64_le(wi_rec + 20u, day_time);
    store_f32_le(wi_rec + 28u, std::clamp(rain_level, 0.0f, 1.0f));
    store_f32_le(wi_rec + 32u, std::clamp(thunder_level, 0.0f, 1.0f));
    marrow_store_i32_le(wi_rec + 36u, min_y);
    marrow_store_i32_le(wi_rec + 40u, height);
    wi_rec[44] = 2u; /* normal difficulty */
    wi_rec[45] = 0u; /* hardcore = false */
    marrow_dual_ring_try_push(&world_meta_ring_, wi_rec, sizeof(wi_rec));

    /* 3. OP_DIM_NAME_SET (16 + len B) */
    size_t nlen = std::strlen(dim_name);
    std::vector<uint8_t> dn_rec(16u + nlen, 0u);
    marrow_store_u32_le(dn_rec.data() + 0u, MWM1_MAGIC);
    marrow_store_u32_le(dn_rec.data() + 4u, MWM1_OP_DIM_NAME_SET);
    marrow_store_i32_le(dn_rec.data() + 8u, dim);
    marrow_store_u32_le(dn_rec.data() + 12u, static_cast<uint32_t>(nlen));
    std::memcpy(dn_rec.data() + 16u, dim_name, nlen);
    marrow_dual_ring_try_push(&world_meta_ring_, dn_rec.data(), static_cast<uint32_t>(dn_rec.size()));

    /* 4. OP_DIM_BOUNDS_SET (72 B) so WorldRead.player_may_interact validates build height & border. */
    uint8_t db_rec[72]{};
    marrow_store_u32_le(db_rec + 0u, MWM1_MAGIC);
    marrow_store_u32_le(db_rec + 4u, MWM1_OP_DIM_BOUNDS_SET);
    marrow_store_i32_le(db_rec + 8u, dim);
    marrow_store_u32_le(db_rec + 12u, 0u); /* spawn protection disabled */
    store_f64_le(db_rec + 16u, -30000000.0);
    store_f64_le(db_rec + 24u, -30000000.0);
    store_f64_le(db_rec + 32u,  30000000.0);
    store_f64_le(db_rec + 40u,  30000000.0);
    marrow_store_i32_le(db_rec + 48u, min_y);
    marrow_store_i32_le(db_rec + 52u, height);
    marrow_store_i32_le(db_rec + 56u, 0);
    marrow_store_i32_le(db_rec + 60u, 0);
    marrow_store_i32_le(db_rec + 64u, 0);
    marrow_store_u32_le(db_rec + 68u, 0u);
    marrow_dual_ring_try_push(&world_meta_ring_, db_rec, sizeof(db_rec));
}

void BedrockHostRuntime::publish_entity_and_player_mirror(uint32_t tick) {
    auto players = spi_.list_players();
    if (players.size() > 32u) players.resize(32u); /* Keep single MEM1 batch <= 65,536 B */
    const uint16_t pcnt = static_cast<uint16_t>(players.size());

    auto entities = spi_.list_mirrored_entities();
    size_t names_bytes = 0;
    for (const auto &p : players) {
        size_t nl = std::min<size_t>(p.name.size(), 64u);
        names_bytes += 1u + nl;
    }

    const size_t player_bytes = 16u
        + static_cast<size_t>(pcnt) * 64u
        + static_cast<size_t>(pcnt) * 12u
        + (4u + static_cast<size_t>(pcnt) * 1024u)
        + names_bytes
        + (4u + static_cast<size_t>(pcnt) * 128u)
        + (4u + static_cast<size_t>(pcnt) * 24u);
    if (player_bytes > 65536u) return;

    const size_t max_ents = (65536u - player_bytes) / 136u;
    if (entities.size() > max_ents) entities.resize(max_ents);
    const uint32_t ecnt = static_cast<uint32_t>(entities.size());
    const size_t total = player_bytes + static_cast<size_t>(ecnt) * 136u;

    std::vector<uint8_t> buf(total, 0u);
    uint16_t flags = MEM1_FLAG_BEGIN_CLEAR | MEM1_FLAG_COMMIT_PLAYER
                   | MEM1_FLAG_HAS_XP | MEM1_FLAG_HAS_INV | MEM1_FLAG_HAS_NAMES
                   | MEM1_FLAG_HAS_VITALS | MEM1_FLAG_HAS_EXT;
    marrow_store_u32_le(buf.data() + 0u, MEM1_MAGIC);
    marrow_store_u16_le(buf.data() + 4u, flags);
    marrow_store_u16_le(buf.data() + 6u, pcnt);
    marrow_store_u32_le(buf.data() + 8u, ecnt);
    marrow_store_u32_le(buf.data() + 12u, tick);

    size_t off = 16u;
    for (const auto &p : players) {
        marrow_store_u64_le(buf.data() + off + 0u, p.entity_id);
        marrow_store_u64_le(buf.data() + off + 8u, p.uuid_hi);
        marrow_store_u64_le(buf.data() + off + 16u, p.uuid_lo);
        store_f64_le(buf.data() + off + 24u, p.x);
        store_f64_le(buf.data() + off + 32u, p.y);
        store_f64_le(buf.data() + off + 40u, p.z);
        store_f32_le(buf.data() + off + 48u, p.yaw);
        store_f32_le(buf.data() + off + 52u, p.pitch);
        marrow_store_i32_le(buf.data() + off + 56u, p.dim);
        buf[off + 60u] = static_cast<uint8_t>(std::clamp(p.selected_slot, 0, 8));
        buf[off + 61u] = p.game_mode;
        off += 64u;
    }

    /* Non-player mirrored entities (136 B each, including XP orbs & mobs). */
    for (const auto &e : entities) {
        marrow_store_u64_le(buf.data() + off + 0u, to_live_entity_id(e.entity_id));
        marrow_store_u64_le(buf.data() + off + 8u, e.type_hash);
        marrow_store_i32_le(buf.data() + off + 16u, e.dim);
        marrow_store_u32_le(buf.data() + off + 20u, 0u);
        store_f64_le(buf.data() + off + 24u, e.x);
        store_f64_le(buf.data() + off + 32u, e.y);
        store_f64_le(buf.data() + off + 40u, e.z);
        store_f64_le(buf.data() + off + 48u, 0.0);
        store_f64_le(buf.data() + off + 56u, 0.0);
        store_f64_le(buf.data() + off + 64u, 0.0);
        store_f64_le(buf.data() + off + 72u, e.x - 0.25);
        store_f64_le(buf.data() + off + 80u, e.y);
        store_f64_le(buf.data() + off + 88u, e.z - 0.25);
        store_f64_le(buf.data() + off + 96u, e.x + 0.25);
        store_f64_le(buf.data() + off + 104u, e.y + 0.5);
        store_f64_le(buf.data() + off + 112u, e.z + 0.25);
        store_f32_le(buf.data() + off + 120u, 0.0f);
        store_f32_le(buf.data() + off + 124u, 0.0f);
        store_f32_le(buf.data() + off + 128u, 20.0f);
        marrow_store_u32_le(buf.data() + off + 132u, 0u);
        off += 136u;
    }

    /* Player XP trailer (12 B each) */
    for (const auto &p : players) {
        marrow_store_i32_le(buf.data() + off + 0u, p.xp_level);
        store_f32_le(buf.data() + off + 4u, 0.0f);
        marrow_store_i32_le(buf.data() + off + 8u, p.xp_total);
        off += 12u;
    }

    /* Player 42-slot inventory trailer (4 B header + pcnt * 1024 B) */
    marrow_store_u16_le(buf.data() + off + 0u, pcnt);
    marrow_store_u16_le(buf.data() + off + 2u, 0u);
    off += 4u;
    uint32_t gen = ++inv_gen_counter_;
    for (const auto &p : players) {
        marrow_store_u64_le(buf.data() + off + 0u, p.entity_id);
        marrow_store_u32_le(buf.data() + off + 8u, gen);
        marrow_store_u32_le(buf.data() + off + 12u, 0u);
        off += 16u;
        for (int s = 0; s < 42; ++s) {
            const auto &st = p.slots[s];
            uint32_t meta_id = st.meta_id;
            if (meta_id == 0u && !st.mcp1_bytes.empty()) {
                meta_id = next_meta_id_++;
                interned_mcp1_[meta_id] = st.mcp1_bytes;
            }
            marrow_store_u64_le(buf.data() + off + 0u, st.item_hash);
            marrow_store_i32_le(buf.data() + off + 8u, st.count);
            marrow_store_i32_le(buf.data() + off + 12u, st.max_stack > 0 ? st.max_stack : 64);
            marrow_store_u32_le(buf.data() + off + 16u, meta_id);
            marrow_store_u32_le(buf.data() + off + 20u, 0u);
            off += 24u;
        }
    }

    /* Player profile names trailer */
    for (const auto &p : players) {
        uint8_t nl = static_cast<uint8_t>(std::min<size_t>(p.name.size(), 64u));
        buf[off++] = nl;
        if (nl > 0u) {
            std::memcpy(buf.data() + off, p.name.data(), nl);
            off += nl;
        }
    }

    /* Player vitals trailer (4 B header + pcnt * 128 B) */
    marrow_store_u16_le(buf.data() + off + 0u, pcnt);
    marrow_store_u16_le(buf.data() + off + 2u, 0u);
    off += 4u;
    for (const auto &p : players) {
        marrow_store_u64_le(buf.data() + off + 0u, p.entity_id);
        uint8_t *vp = buf.data() + off + 8u;
        store_f32_le(vp + 0u, p.health);
        store_f32_le(vp + 4u, p.max_health > 0.0f ? p.max_health : 20.0f);
        store_f32_le(vp + 8u, 0.0f);
        marrow_store_u32_le(vp + 12u, static_cast<uint32_t>(std::clamp(p.food, 0, 20)));
        store_f32_le(vp + 16u, p.saturation);
        marrow_store_i32_le(vp + 20u, 300);
        marrow_store_i32_le(vp + 24u, 300);
        marrow_store_u32_le(vp + 28u, 0u);
        store_f64_le(vp + 32u, p.vx);
        store_f64_le(vp + 40u, p.vy);
        store_f64_le(vp + 48u, p.vz);
        marrow_store_u32_le(vp + 56u, p.flags);
        vp[60] = p.game_mode;
        vp[61] = (p.target_kind <= 2u) ? p.target_kind : 0u;
        vp[62] = (p.target_face < 6u) ? p.target_face : 255u;
        vp[63] = 0u;
        marrow_store_u64_le(vp + 64u, 0ULL); /* vehicle */
        store_f64_le(vp + 72u, std::isfinite(p.target_x) ? p.target_x : 0.0);
        store_f64_le(vp + 80u, std::isfinite(p.target_y) ? p.target_y : 0.0);
        store_f64_le(vp + 88u, std::isfinite(p.target_z) ? p.target_z : 0.0);
        marrow_store_i32_le(vp + 96u, p.target_bx);
        marrow_store_i32_le(vp + 100u, p.target_by);
        marrow_store_i32_le(vp + 104u, p.target_bz);
        marrow_store_u32_le(vp + 108u, 0u);
        marrow_store_u64_le(vp + 112u, p.target_entity);
        off += 128u;
    }

    /* Player extended state trailer (4 B header + pcnt * 24 B) */
    marrow_store_u16_le(buf.data() + off + 0u, pcnt);
    marrow_store_u16_le(buf.data() + off + 2u, 0u);
    off += 4u;
    for (const auto &p : players) {
        marrow_store_u64_le(buf.data() + off + 0u, p.entity_id);
        store_f32_le(buf.data() + off + 8u, p.exhaustion >= 0.0f ? p.exhaustion : 0.0f);
        store_f32_le(buf.data() + off + 12u, 1.62f);
        buf[off + 16u] = p.perm_level <= 4u ? p.perm_level : 4u;
        buf[off + 17u] = static_cast<uint8_t>(2u | ((p.perm_level >= 2u) ? 1u : 0u));
        off += 24u;
    }

    marrow_dual_ring_try_push(&entity_mirror_ring_, buf.data(), static_cast<uint32_t>(off));
}

void BedrockHostRuntime::on_server_tick(uint64_t tick, int32_t dim) {
    if (!started_ || !cfg_.is_server) return;
    ++stats_.server_ticks;
    marrow_frame_set_u64(&frame_, MARROW_HF_SERVER_TICK, tick);
    marrow_frame_set_i32(&frame_, MARROW_HF_DIMENSION_ID, dim);
    marrow_frame_set_u64(&frame_, MARROW_HF_WORLD_TIME_TICKS, tick);

    if (udp_sideband_.is_open()) {
        udp_sideband_.poll(&lossy_net_rx_ring_, &lossy_net_tx_ring_, 1u);
    }

    publish_block_facts_mbf1(false);
    publish_world_metadata(dim, tick, tick % 24000ULL);
    publish_entity_and_player_mirror(static_cast<uint32_t>(tick));
    flush_pending_net_hooks();
    drain_pending_server_acts(dim);

    dispatch_hook(MARROW_HOOK_SERVER_TICK);
    marrow_lib_poll_control(&lib_, frame_.bytes);
    drain_commands();
}

void BedrockHostRuntime::load_mod_config_files() {
    if (cfg_.game_dir.empty()) return;
    std::error_code ec;
    fs::path cfg_dir = fs::path(cfg_.game_dir) / "config";
    if (!fs::exists(cfg_dir, ec) || !fs::is_directory(cfg_dir, ec)) return;

    auto trim = [](std::string s) -> std::string {
        size_t a = 0;
        while (a < s.size() && (s[a] == ' ' || s[a] == '\t' || s[a] == '\r' || s[a] == '\n')) ++a;
        size_t b = s.size();
        while (b > a && (s[b - 1u] == ' ' || s[b - 1u] == '\t' || s[b - 1u] == '\r' || s[b - 1u] == '\n')) --b;
        return s.substr(a, b - a);
    };

    for (const auto &ent : fs::directory_iterator(cfg_dir, ec)) {
        if (!ent.is_regular_file(ec)) continue;
        if (ent.path().extension() != ".toml") continue;
        const std::string mod_stem = ent.path().stem().string();
        std::ifstream ifs(ent.path());
        if (!ifs) continue;
        std::string section;
        std::string line;
        bool first_line = true;
        while (std::getline(ifs, line)) {
            if (first_line) {
                first_line = false;
                if (line.size() >= 3u &&
                    static_cast<unsigned char>(line[0]) == 0xEFu &&
                    static_cast<unsigned char>(line[1]) == 0xBBu &&
                    static_cast<unsigned char>(line[2]) == 0xBFu) {
                    line.erase(0u, 3u);
                }
            }
            size_t hash = line.find('#');
            if (hash != std::string::npos) line.resize(hash);
            line = trim(std::move(line));
            if (line.empty()) continue;
            if (line.front() == '[' && line.back() == ']') {
                section = trim(line.substr(1u, line.size() - 2u));
                continue;
            }
            size_t eq = line.find('=');
            if (eq == std::string::npos) continue;
            std::string k = trim(line.substr(0, eq));
            std::string v = trim(line.substr(eq + 1u));
            if (k.empty()) continue;
            if (v.size() >= 2u && ((v.front() == '"' && v.back() == '"') || (v.front() == '\'' && v.back() == '\''))) {
                v = v.substr(1u, v.size() - 2u);
            }
            std::string full_key;
            if (k.find('.') != std::string::npos) {
                full_key = k;
            } else if (!section.empty()) {
                full_key = mod_stem + "." + section + "." + k;
            } else {
                full_key = mod_stem + "." + k;
            }
            marrow_lib_set_config_str(&lib_, false, full_key.c_str(), v.c_str());
        }
    }
}

void BedrockHostRuntime::queue_config(std::string key, std::string value) {
    if (key.empty()) return;
    std::lock_guard<std::mutex> lk(pending_acts_mu_);
    pending_config_.emplace_back(std::move(key), std::move(value));
}

void BedrockHostRuntime::apply_queued_config() {
    std::vector<std::pair<std::string, std::string>> batch;
    {
        std::lock_guard<std::mutex> lk(pending_acts_mu_);
        batch.swap(pending_config_);
    }
    if (batch.empty() || !started_) return;
    for (const auto &[key, value] : batch) marrow_lib_set_config_str(&lib_, false, key.c_str(), value.c_str());
    dispatch_hook(MARROW_HOOK_CONFIG_RELOAD);
    drain_commands();
}

void BedrockHostRuntime::drain_pending_server_acts(int32_t default_dim) {
    apply_queued_config();
    std::vector<PendingServerAct> batch;
    {
        std::lock_guard<std::mutex> lk(pending_acts_mu_);
        if (pending_acts_.empty()) return;
        batch.swap(pending_acts_);
    }
    auto players = spi_.list_players();
    uint64_t pid = players.empty() ? 0ULL : players.front().entity_id;
    for (const auto &a : batch) {
        if (a.type == "interact" && pid != 0ULL) {
            int32_t dim = (a.dim != 0) ? a.dim : default_dim;
            uint32_t dense = spi_.get_block_state(dim, a.x, a.y, a.z);
            uint64_t bhash = 0ULL;
            if (!a.block_id.empty()) {
                bhash = marrow_id_hash(a.block_id.c_str());
            } else if (const auto *e = block_remapper_.entry(dense)) {
                size_t br = e->canonical_id.find('[');
                std::string base = (br == std::string::npos) ? e->canonical_id : e->canonical_id.substr(0, br);
                if (!base.empty()) bhash = marrow_id_hash(base.c_str());
            }
            uint64_t ihash = a.item_id.empty() ? 0ULL : marrow_id_hash(a.item_id.c_str());
            on_block_interact(pid, dim, a.x, a.y, a.z, a.face, 0u, 0u, ihash, bhash, dense);
        } else if (a.type == "item_use" && pid != 0ULL) {
            int32_t dim = (a.dim != 0) ? a.dim : default_dim;
            uint64_t ihash = a.item_id.empty() ? 0ULL : marrow_id_hash(a.item_id.c_str());
            on_item_action(pid, dim, ihash, 0u, 0u, a.x, a.y, a.z, -1, 0ULL, 0u);
        } else if (a.type == "mod_reload" && a.reload_res) {
            std::string rerr;
            bool rok = reload_mod_slot(a.slot, a.rel_path, rerr);
            {
                std::lock_guard<std::mutex> rlk(a.reload_res->mu);
                a.reload_res->ok = rok;
                a.reload_res->error = std::move(rerr);
                a.reload_res->done = true;
            }
            a.reload_res->cv.notify_all();
        }
    }
}

void BedrockHostRuntime::on_chunk_subchunk_loaded(
    int32_t dim, int32_t sx, int32_t sy, int32_t sz, uint32_t generation,
    const uint32_t layer0_xzy[4096], const uint32_t *layer1_xzy_opt,
    uint32_t water_runtime_id, const uint8_t *sky_light_2048,
    const uint8_t *block_light_2048, const uint32_t *biomes_64
) {
    if (!started_ || layer0_xzy == nullptr) return;
    publish_block_facts_mbf1(false);
    uint32_t yzx[4096];
    transcode_bedrock_subchunk_xzy_to_yzx(block_remapper_, layer0_xzy, layer1_xzy_opt, water_runtime_id, yzx);
    if (push_yzx_u32_section_to_ingest_ring(&chunk_ingest_ring_, dim, sx, sy, sz, generation, 0u,
                                            yzx, sky_light_2048, block_light_2048, biomes_64)) {
        ++stats_.chunks_ingested;
    }
    MarrowEventRecord ev{static_cast<uint16_t>(MARROW_EV_CHUNK_LOAD), 0u, sx, sz, static_cast<uint32_t>(dim)};
    push_server_event(ev);
    dispatch_hook(MARROW_HOOK_CHUNK_LOAD);
    drain_commands();
}

void BedrockHostRuntime::on_dense_subchunk_ready(
    int32_t dim, int32_t sx, int32_t sy, int32_t sz,
    uint32_t generation, const uint32_t states_yzx[4096],
    const uint8_t *sky_light_2048, const uint8_t *block_light_2048
) {
    if (!started_ || states_yzx == nullptr) return;
    publish_block_facts_mbf1(false);
    if (push_yzx_u32_section_to_ingest_ring(&chunk_ingest_ring_, dim, sx, sy, sz, generation, 0u,
                                            states_yzx, sky_light_2048, block_light_2048, nullptr)) {
        ++stats_.chunks_ingested;
    }
}

bool BedrockHostRuntime::on_client_section(const ClientSection &s) {
    if (!started_ || s.states_yzx == nullptr) return true;
    /* The largest section there is; asking first keeps "unload" and "load" of a replaced one together. */
    const uint64_t used = marrow_dual_ring_used(&chunk_ingest_ring_);
    if (chunk_ingest_ring_.capacity - used < 2u * MARROW_INGEST_MAX_REC_BYTES + MARROW_INGEST_HEADER_BYTES) return false;
    publish_block_facts_mbf1(false);
    const uint32_t gen = ++client_section_gen_;
    if (s.replace) marrow_chunk_ingest_push_unload(&chunk_ingest_ring_, false, s.dim, s.sx, s.sy, s.sz, gen);
    uint16_t flags = s.light_only ? static_cast<uint16_t>(MARROW_INGEST_FLAG_REASON_LIGHT_ONLY) : uint16_t{0u};
    if (s.sky_light == nullptr) flags |= static_cast<uint16_t>((s.sky_fill & 0x0Fu) << MARROW_INGEST_FLAG_SKY_FILL_SHIFT);
    if (s.block_light == nullptr) flags |= static_cast<uint16_t>((s.block_fill & 0x0Fu) << MARROW_INGEST_FLAG_BLOCK_FILL_SHIFT);
    if (!push_yzx_u32_section_to_ingest_ring(&chunk_ingest_ring_, s.dim, s.sx, s.sy, s.sz, gen, flags,
                                             s.states_yzx, s.sky_light, s.block_light, nullptr)) {
        return false;
    }
    ++stats_.chunks_ingested;
    return true;
}

void BedrockHostRuntime::on_block_changed(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t state) {
    if (!started_) return;
    uint8_t rec[36];
    marrow_store_u32_le(rec + 0u, MBC1_MAGIC);
    marrow_store_u32_le(rec + 4u, MBC1_OP_CHANGE);
    marrow_store_u64_le(rec + 8u, ++block_change_seq_); /* a lost record leaves a gap mods can see */
    marrow_store_i32_le(rec + 16u, dim);
    marrow_store_i32_le(rec + 20u, x);
    marrow_store_i32_le(rec + 24u, y);
    marrow_store_i32_le(rec + 28u, z);
    marrow_store_u32_le(rec + 32u, state);
    marrow_dual_ring_try_push(&block_change_ring_, rec, sizeof(rec));
}

bool BedrockHostRuntime::on_item_action(
    uint64_t player_entity_id, int32_t dim, uint64_t item_hash,
    uint8_t hand, uint32_t flags, int32_t bx, int32_t by, int32_t bz,
    int32_t face, uint64_t block_hash, uint32_t block_state_id
) {
    if (!started_) return false;
    ++stats_.item_actions;
    publish_block_facts_mbf1(false);
    publish_entity_and_player_mirror(static_cast<uint32_t>(stats_.server_ticks));

    uint32_t interact_flags = (flags & ~2u) | ((hand == 1u) ? 2u : 0u);
    uint64_t pos64 = (face >= 0 && face <= 5) ? pack_marrow_pos64(bx, by, bz) : 0ULL;

    marrow_frame_set_i32(&frame_, MARROW_HF_DIMENSION_ID, dim);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_ACTOR, player_entity_id);
    marrow_frame_set_u64(&frame_, MARROW_HF_HELD_ITEM_HASH, item_hash);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_HASH, item_hash);
    marrow_frame_set_u32(&frame_, MARROW_HF_INTERACT_FLAGS, interact_flags);
    marrow_frame_set_i32(&frame_, MARROW_HF_CLICKED_FACE, (face >= 0 && face <= 5) ? face : -1);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_TARGET, block_hash);
    marrow_frame_set_u32(&frame_, MARROW_HF_TARGET_BLOCK_ID, block_state_id);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_POS64, pos64);
    marrow_frame_set_i32(&frame_, MARROW_HF_PLAYER_BLOCK_POS + 0u, bx);
    marrow_frame_set_i32(&frame_, MARROW_HF_PLAYER_BLOCK_POS + 4u, by);
    marrow_frame_set_i32(&frame_, MARROW_HF_PLAYER_BLOCK_POS + 8u, bz);

    uint32_t out_flags = dispatch_hook(MARROW_HOOK_ITEM_ACTION);
    drain_commands();
    return (out_flags & (MARROW_OUT_CANCEL_EVENT | MARROW_OUT_CANCEL_INTERACT)) != 0u;
}

bool BedrockHostRuntime::on_block_interact(
    uint64_t player_entity_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
    uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
    uint64_t block_hash, uint32_t block_state_id
) {
    if (!started_) return false;
    ++stats_.block_interacts;
    publish_block_facts_mbf1(false);
    publish_entity_and_player_mirror(static_cast<uint32_t>(stats_.server_ticks));

    uint64_t pos64 = pack_marrow_pos64(bx, by, bz);
    uint16_t mods = static_cast<uint16_t>((face & 7u)
                  | ((hand & 1u) << 3u)
                  | (((flags & 1u) != 0u) ? 16u : 0u)
                  | (((flags & 4u) != 0u) ? 32u : 0u));
    int32_t a_lo = static_cast<int32_t>(pos64 & 0xFFFFFFFFULL);
    int32_t b_hi = static_cast<int32_t>((pos64 >> 32u) & 0xFFFFFFFFULL);

    marrow_frame_set_i32(&frame_, MARROW_HF_DIMENSION_ID, dim);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_ACTOR, player_entity_id);
    marrow_frame_set_u64(&frame_, MARROW_HF_HELD_ITEM_HASH, item_hash);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_TARGET, block_hash);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_POS64, pos64);
    marrow_frame_set_u32(&frame_, MARROW_HF_TARGET_BLOCK_ID, block_state_id);
    marrow_frame_set_u32(&frame_, MARROW_HF_COMBAT_LOOT_DROPS + 8u, block_state_id);

    /* EventRecord.c = 0 avoids colliding with 1-based MCNT TBL_BLOCK def_ids so runtime
     * reads the authoritative block_hash from HF_COMBAT_LOOT_TARGET. */
    MarrowEventRecord ev{
        static_cast<uint16_t>(MARROW_EV_BLOCK_INTERACT),
        mods,
        a_lo,
        b_hi,
        0u
    };
    push_server_event(ev);
    uint32_t out_flags = dispatch_hook(MARROW_HOOK_BLOCK_INTERACT);
    drain_commands();
    return (out_flags & (MARROW_OUT_CANCEL_EVENT | MARROW_OUT_CANCEL_INTERACT)) != 0u;
}

bool BedrockHostRuntime::on_block_place(
    uint64_t player_entity_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
    uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
    uint64_t block_hash, uint32_t block_state_id
) {
    if (!started_) return false;
    ++stats_.block_places;
    publish_block_facts_mbf1(false);

    uint64_t pos64 = pack_marrow_pos64(bx, by, bz);
    uint16_t mods = static_cast<uint16_t>((face & 7u)
                  | ((hand & 1u) << 3u)
                  | (((flags & 1u) != 0u) ? 16u : 0u));
    int32_t a_lo = static_cast<int32_t>(pos64 & 0xFFFFFFFFULL);
    int32_t b_hi = static_cast<int32_t>((pos64 >> 32u) & 0xFFFFFFFFULL);

    marrow_frame_set_i32(&frame_, MARROW_HF_DIMENSION_ID, dim);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_ACTOR, player_entity_id);
    marrow_frame_set_u64(&frame_, MARROW_HF_HELD_ITEM_HASH, item_hash);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_TARGET, block_hash);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_POS64, pos64);
    marrow_frame_set_u32(&frame_, MARROW_HF_TARGET_BLOCK_ID, block_state_id);
    marrow_frame_set_u32(&frame_, MARROW_HF_COMBAT_LOOT_DROPS + 8u, block_state_id);

    /* EventRecord.c = 0 forces runtime to read explicit block_hash + block_state_id from HostFrame. */
    MarrowEventRecord ev{
        static_cast<uint16_t>(MARROW_EV_BLOCK_PLACE),
        mods,
        a_lo,
        b_hi,
        0u
    };
    push_server_event(ev);
    uint32_t out_flags = dispatch_hook(MARROW_HOOK_BLOCK_PLACE);
    drain_commands();
    return (out_flags & MARROW_OUT_CANCEL_EVENT) != 0u;
}

bool BedrockHostRuntime::on_block_break(
    uint64_t player_entity_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
    uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
    uint64_t block_hash, uint32_t block_state_id
) {
    if (!started_) return false;
    ++stats_.block_breaks;
    publish_block_facts_mbf1(false);

    uint64_t pos64 = pack_marrow_pos64(bx, by, bz);
    uint16_t mods = static_cast<uint16_t>((face & 7u)
                  | ((hand & 1u) << 3u)
                  | (((flags & 1u) != 0u) ? 16u : 0u));
    int32_t a_lo = static_cast<int32_t>(pos64 & 0xFFFFFFFFULL);
    int32_t b_hi = static_cast<int32_t>((pos64 >> 32u) & 0xFFFFFFFFULL);

    marrow_frame_set_i32(&frame_, MARROW_HF_DIMENSION_ID, dim);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_ACTOR, player_entity_id);
    marrow_frame_set_u64(&frame_, MARROW_HF_HELD_ITEM_HASH, item_hash);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_TARGET, block_hash);
    marrow_frame_set_u64(&frame_, MARROW_HF_COMBAT_LOOT_POS64, pos64);
    marrow_frame_set_u32(&frame_, MARROW_HF_TARGET_BLOCK_ID, block_state_id);
    marrow_frame_set_u32(&frame_, MARROW_HF_COMBAT_LOOT_DROPS + 8u, block_state_id);

    MarrowEventRecord ev{
        static_cast<uint16_t>(MARROW_EV_BLOCK_BREAK),
        mods,
        a_lo,
        b_hi,
        0u
    };
    push_server_event(ev);
    uint32_t out_flags = dispatch_hook(MARROW_HOOK_BLOCK_BREAK);
    drain_commands();
    return (out_flags & MARROW_OUT_CANCEL_EVENT) != 0u;
}

void BedrockHostRuntime::on_chunk_unloaded(int32_t dim, int32_t cx, int32_t cz, uint32_t generation) {
    if (!started_) return;
    marrow_chunk_ingest_push_unload(&chunk_ingest_ring_, true, dim, cx, 0, cz, generation);
    MarrowEventRecord ev{static_cast<uint16_t>(MARROW_EV_CHUNK_UNLOAD), 0u, cx, cz, static_cast<uint32_t>(dim)};
    push_server_event(ev);
    dispatch_hook(MARROW_HOOK_CHUNK_UNLOAD);
    drain_commands();
}

void BedrockHostRuntime::on_player_join(const BedrockPlayerState &player) {
    if (!started_) return;
    marrow_frame_set_i32(&frame_, MARROW_HF_DIMENSION_ID, player.dim);
    publish_entity_and_player_mirror(static_cast<uint32_t>(stats_.server_ticks));
    MarrowEventRecord ev{
        static_cast<uint16_t>(MARROW_EV_PLAYER_JOIN),
        player.marrow_proto_enabled ? static_cast<uint16_t>(1u) : static_cast<uint16_t>(0u),
        static_cast<int32_t>(player.entity_id & 0xFFFFFFFFULL),
        static_cast<int32_t>((player.entity_id >> 32u) & 0xFFFFFFFFULL),
        static_cast<uint32_t>(player.dim)
    };
    push_server_event(ev);
    dispatch_hook(MARROW_HOOK_PLAYER_JOIN);
    drain_commands();
}

void BedrockHostRuntime::on_player_leave(uint64_t player_entity_id) {
    if (!started_) return;
    MarrowEventRecord ev{
        static_cast<uint16_t>(MARROW_EV_PLAYER_LEAVE),
        0u,
        static_cast<int32_t>(player_entity_id & 0xFFFFFFFFULL),
        static_cast<int32_t>((player_entity_id >> 32u) & 0xFFFFFFFFULL),
        0u
    };
    push_server_event(ev);
    dispatch_hook(MARROW_HOOK_PLAYER_LEAVE);
    drain_commands();
}

bool BedrockHostRuntime::on_xp_orb_event(
    uint8_t ev_kind, int32_t dim, uint64_t player_id,
    const BedrockXpOrb &primary, const BedrockXpOrb *other,
    uint8_t removal_reason, uint32_t flags, int32_t player_xp_delay
) {
    if (!started_ || server_event_box_ == nullptr) return false;
    ++stats_.xp_orb_events;

    /* Refresh the full entity & player mirror first so WorldRead.entity_query_box finds all
     * existing nearby XP orbs (essential for XP_ORB_EV_TRY_MERGE_SPAWN where primary.orb_id == 0),
     * then upsert primary/other if non-zero so freshly spawned orbs can be despawned on touch. */
    publish_entity_and_player_mirror(static_cast<uint32_t>(stats_.server_ticks));
    {
        uint32_t ecnt = 0u;
        if (primary.orb_id != 0ULL) ++ecnt;
        if (other != nullptr && other->orb_id != 0ULL) ++ecnt;
        if (ecnt > 0u) {
            uint8_t mbuf[16u + 2u * 136u]{};
            marrow_store_u32_le(mbuf + 0u, MEM1_MAGIC);
            marrow_store_u16_le(mbuf + 4u, 0u); /* additive upsert, no clear */
            marrow_store_u16_le(mbuf + 6u, 0u);
            marrow_store_u32_le(mbuf + 8u, ecnt);
            marrow_store_u32_le(mbuf + 12u, static_cast<uint32_t>(stats_.server_ticks));
            const uint64_t orb_type = marrow_id_hash("minecraft:experience_orb");
            auto write_orb = [&](size_t at, const BedrockXpOrb &o) {
                marrow_store_u64_le(mbuf + at + 0u, to_live_entity_id(o.orb_id));
                marrow_store_u64_le(mbuf + at + 8u, orb_type);
                marrow_store_i32_le(mbuf + at + 16u, o.dim);
                marrow_store_u32_le(mbuf + at + 20u, 0u);
                store_f64_le(mbuf + at + 24u, o.x);
                store_f64_le(mbuf + at + 32u, o.y);
                store_f64_le(mbuf + at + 40u, o.z);
                store_f64_le(mbuf + at + 72u, o.x - 0.25);
                store_f64_le(mbuf + at + 80u, o.y);
                store_f64_le(mbuf + at + 88u, o.z - 0.25);
                store_f64_le(mbuf + at + 96u, o.x + 0.25);
                store_f64_le(mbuf + at + 104u, o.y + 0.5);
                store_f64_le(mbuf + at + 112u, o.z + 0.25);
                store_f32_le(mbuf + at + 128u, static_cast<float>(o.health > 0 ? o.health : 5));
            };
            size_t pos = 16u;
            if (primary.orb_id != 0ULL) {
                write_orb(pos, primary);
                pos += 136u;
            }
            if (other != nullptr && other->orb_id != 0ULL) {
                write_orb(pos, *other);
            }
            marrow_dual_ring_try_push(&entity_mirror_ring_, mbuf, 16u + ecnt * 136u);
        }
    }

    const uint64_t primary_eid = to_live_entity_id(primary.orb_id);
    const uint64_t other_eid   = (other != nullptr) ? to_live_entity_id(other->orb_id) : 0ULL;

    uint32_t eff_flags = flags;
    /* XP_ORB_EV_PICKUP = 3u; XP_ORB_FLAG_PLAYER_ALIVE = 1u<<1 (2u); XP_ORB_FLAG_HAS_ENTITY_DATA = 1u<<3 (8u). */
    if (ev_kind == 3u && (eff_flags & (2u | 4u)) == 0u) {
        eff_flags |= 2u; /* Default touching player to alive when caller passed 0 */
    }
    if (primary_eid != 0ULL && spi_.get_entity_custom_data(primary_eid, "clumps").has_value()) {
        eff_flags |= 8u; /* XP_ORB_FLAG_HAS_ENTITY_DATA */
    }

    std::memset(server_event_box_, 0, MSE1_MAILBOX_BYTES);
    marrow_store_u32_le(server_event_box_ + 0u, MSE1_MAGIC);
    marrow_store_u32_le(server_event_box_ + 4u, MSE1_KIND_XP_ORB);
    marrow_store_u32_le(server_event_box_ + 8u, MSE1_XP_ORB_BYTES);
    marrow_store_u32_le(server_event_box_ + 12u, 0u);

    uint8_t *p = server_event_box_ + 16u;
    p[0] = ev_kind;
    p[1] = removal_reason;
    marrow_store_u16_le(p + 2u, 0u);
    marrow_store_u32_le(p + 4u, eff_flags & 0x0Fu);
    marrow_store_i32_le(p + 8u, dim);
    marrow_store_i32_le(p + 12u, static_cast<int32_t>(player_id & 0xFFFFFFFFULL));
    marrow_store_u64_le(p + 16u, primary_eid);
    marrow_store_u64_le(p + 24u, other_eid);
    store_f64_le(p + 32u, primary.x);
    store_f64_le(p + 40u, primary.y);
    store_f64_le(p + 48u, primary.z);
    marrow_store_i32_le(p + 56u, primary.value);
    marrow_store_i32_le(p + 60u, primary.count);
    marrow_store_i32_le(p + 64u, primary.age);
    marrow_store_i32_le(p + 68u, other != nullptr ? other->value : 0);
    marrow_store_i32_le(p + 72u, other != nullptr ? other->count : 0);
    marrow_store_i32_le(p + 76u, other != nullptr ? other->age : 0);
    marrow_store_i32_le(p + 80u, player_xp_delay);
    marrow_store_i32_le(p + 84u, primary.health);

    uint32_t out_flags = dispatch_hook(MARROW_HOOK_XP_ORB);
    drain_commands();
    return (out_flags & MARROW_OUT_CANCEL_EVENT) != 0u;
}

bool BedrockHostRuntime::on_entity_spawn_check(
    uint8_t spawn_kind, uint8_t reason, uint8_t mob_cat, uint8_t flags,
    int32_t dim, uint32_t player_id, uint64_t entity_type_hash,
    double x, double y, double z
) {
    if (!started_ || server_event_box_ == nullptr) return false;
    ++stats_.entity_spawn_checks;

    std::memset(server_event_box_, 0, MSE1_MAILBOX_BYTES);
    marrow_store_u32_le(server_event_box_ + 0u, MSE1_MAGIC);
    marrow_store_u32_le(server_event_box_ + 4u, MSE1_KIND_ENTITY_SPAWN);
    marrow_store_u32_le(server_event_box_ + 8u, MSE1_ENTITY_SPAWN_BYTES);
    marrow_store_u32_le(server_event_box_ + 12u, 0u);

    uint8_t *p = server_event_box_ + 16u;
    p[0] = spawn_kind;
    p[1] = reason;
    p[2] = mob_cat;
    p[3] = static_cast<uint8_t>(flags & 0x3Fu);
    marrow_store_i32_le(p + 4u, dim);
    marrow_store_i32_le(p + 8u, static_cast<int32_t>(player_id));
    marrow_store_u32_le(p + 12u, 0u);
    marrow_store_u64_le(p + 16u, entity_type_hash);
    store_f64_le(p + 24u, x);
    store_f64_le(p + 32u, y);
    store_f64_le(p + 40u, z);

    uint32_t out_flags = dispatch_hook(MARROW_HOOK_ENTITY_SPAWN);
    drain_commands();
    return (out_flags & MARROW_OUT_CANCEL_EVENT) != 0u;
}

bool BedrockHostRuntime::on_custom_c2s_packet(
    uint64_t player_entity_id, uint64_t channel_hash, const uint8_t *payload, size_t len
) {
    if (!started_ || packet_arena_ == nullptr) return false;
    if (!spi_.peer_supports_marrow_proto(player_entity_id)) {
        return false;
    }
    bool pushed = marrow_packet_ring_push(
        packet_arena_ + MARROW_PACKET_C2S_OFF,
        MARROW_PACKET_HALF_BYTES,
        channel_hash,
        static_cast<uint32_t>(player_entity_id & 0xFFFFFFFFULL),
        payload,
        static_cast<uint32_t>(len)
    );
    if (pushed) {
        ++stats_.custom_packets_received;
        if (cfg_.headless) {
            dispatch_hook(MARROW_HOOK_NET_C2S);
            drain_commands();
        } else {
            pending_c2s_dispatch_.store(true, std::memory_order_release);
        }
    }
    return pushed;
}

bool BedrockHostRuntime::on_custom_s2c_packet(
    uint64_t channel_hash, const uint8_t *payload, size_t len
) {
    if (!started_ || packet_arena_ == nullptr) return false;
    static const uint64_t kSysOpenScreenCh = marrow_id_hash("marrow:sys_open_screen");
    if (channel_hash == kSysOpenScreenCh && payload != nullptr) {
        ++stats_.custom_packets_received;
        if (len >= 24u && screen_notify_ring_.base != nullptr) {
            uint8_t msn[32]{};
            marrow_store_u32_le(msn + 0u, MSN1_MAGIC);
            marrow_store_u16_le(msn + 4u, MSN1_VERSION);
            marrow_store_u16_le(msn + 6u, MSN1_SERVER_SCREEN);
            std::memcpy(msn + 8u, payload, 24u);
            marrow_dual_ring_try_push(&screen_notify_ring_, msn, sizeof(msn));
            return true;
        }
        if (len >= 8u) {
            uint32_t screen_id = marrow_load_u32_le(payload + 0u);
            uint32_t open_flag = marrow_load_u32_le(payload + 4u);
            if (cfg_.on_open_screen) {
                cfg_.on_open_screen(screen_id, open_flag != 0u && screen_id != 0u, "");
            }
            return true;
        }
        return false;
    }
    bool pushed = marrow_packet_ring_push(
        packet_arena_ + MARROW_PACKET_S2C_OFF,
        MARROW_PACKET_HALF_BYTES,
        channel_hash,
        0u,
        payload,
        static_cast<uint32_t>(len)
    );
    if (pushed) {
        ++stats_.custom_packets_received;
        if (cfg_.headless) {
            dispatch_hook(MARROW_HOOK_NET_S2C);
            drain_commands();
        } else {
            pending_s2c_dispatch_.store(true, std::memory_order_release);
        }
    }
    return pushed;
}

void BedrockHostRuntime::flush_pending_net_hooks() {
    if (!started_) return;
    if (cfg_.is_server) {
        if (pending_c2s_dispatch_.exchange(false, std::memory_order_acq_rel)) {
            dispatch_hook(MARROW_HOOK_NET_C2S);
            drain_commands();
        }
    } else {
        if (pending_s2c_dispatch_.exchange(false, std::memory_order_acq_rel)) {
            dispatch_hook(MARROW_HOOK_NET_S2C);
            drain_commands();
        }
    }
}

std::string BedrockHostRuntime::query_ui_tree_json() {
    if (!started_ || !lib_.loaded) return "{\"nodes\":[]}";
    ensure_blood_thread_attached(lib_);
    std::vector<char> buf(65536u, 0);
    int64_t n = marrow_lib_query(&lib_, MARROW_QUERY_UI_TREE_JSON, 0ULL, buf.data(), buf.size() - 1u);
    if (n > 0) return std::string(buf.data(), static_cast<size_t>(n));
    return "{\"nodes\":[]}";
}

std::string BedrockHostRuntime::query_mod_list_json() {
    if (!started_ || !lib_.loaded) return "[]";
    ensure_blood_thread_attached(lib_);
    std::vector<char> buf(65536u, 0);
    int64_t n = marrow_lib_query(&lib_, MARROW_QUERY_MOD_LIST_JSON, 0ULL, buf.data(), buf.size() - 1u);
    if (n > 0) return std::string(buf.data(), static_cast<size_t>(n));
    return "[]";
}

std::string BedrockHostRuntime::build_agent_bench_json() {
    std::string mods_arr = query_mod_list_json();
    std::ostringstream oss;
    oss << "{\"ok\":true,\"edition\":\"bedrock\",\"server_ticks\":" << stats_.server_ticks
        << ",\"trap_count\":" << stats_.last_trap_count
        << ",\"mods\":" << mods_arr << "}";
    return oss.str();
}

bool BedrockHostRuntime::is_safe_dev_rel_path(const std::string &rel_path) noexcept {
    if (rel_path.empty() || rel_path.size() > 240u) return false;
    if (rel_path[0] == '/' || rel_path[0] == '\\' || rel_path[0] == '-') return false;
    for (unsigned char c : rel_path) {
        if (c < 0x20u || c == 0x7Fu || c == ':' || c == '"' || c == '\'' || c == ';') return false;
    }
    if (rel_path.find("..") != std::string::npos) return false;
    auto has_suffix_ci = [&](const char *suf) -> bool {
        size_t sl = std::strlen(suf);
        if (rel_path.size() <= sl) return false;
        size_t off = rel_path.size() - sl;
        for (size_t i = 0; i < sl; ++i) {
            char a = rel_path[off + i];
            char b = suf[i];
            if (a >= 'A' && a <= 'Z') a = static_cast<char>(a - 'A' + 'a');
            if (a != b) return false;
        }
        return true;
    };
    return has_suffix_ci(".dll") || has_suffix_ci(".so") || has_suffix_ci(".dylib");
}

bool BedrockHostRuntime::reload_mod_slot(uint32_t slot, const std::string &rel_path, std::string &err_out) {
    if (!started_ || !lib_.loaded || lib_.reload_mod_fn == nullptr) {
        err_out = "runtime not started or reload_mod unavailable";
        return false;
    }
    if (slot >= 256u) {
        err_out = "slot out of range";
        return false;
    }
    if (!is_safe_dev_rel_path(rel_path)) {
        err_out = "unsafe mod_reload relative path";
        return false;
    }
    if (cfg_.game_dir.empty()) {
        err_out = "game_dir is unset";
        return false;
    }
    std::error_code ec;
    fs::path dev_dir = fs::path(cfg_.game_dir) / ".marrow" / "dev";
    fs::path dll_path = dev_dir / rel_path;
    if (!fs::is_regular_file(dll_path, ec)) {
        err_out = "mod library not found under .marrow/dev";
        return false;
    }
    std::string dll_str = dll_path.string();
    std::string dev_str = dev_dir.string();
    ensure_blood_thread_attached(lib_);
    int32_t rc = lib_.reload_mod_fn(
        static_cast<uint64_t>(slot),
        reinterpret_cast<uint64_t>(dll_str.data()),
        static_cast<uint64_t>(dll_str.size()),
        reinterpret_cast<uint64_t>(dev_str.data()),
        static_cast<uint64_t>(dev_str.size()));
    if (rc < 0) {
        err_out = "marrow_reload_mod returned " + std::to_string(rc);
        return false;
    }
    return true;
}

void BedrockHostRuntime::on_world_save() {
    if (!started_) return;
    dispatch_hook(MARROW_HOOK_WORLD_SAVE);
    drain_commands();
}

bool BedrockHostRuntime::apply_player_op(const uint8_t *payload, uint32_t len) {
    if (payload == nullptr || len < 8u) return false;
    uint16_t sub_op = marrow_load_u16_le(payload + 0u);
    uint32_t mc_id  = marrow_load_u32_le(payload + 4u);

    switch (sub_op) {
        case PLAYER_OP_ADD_EXHAUSTION: {
            if (len < 12u) return false;
            float amt = load_f32_le(payload + 8u);
            return spi_.player_add_exhaustion(mc_id, amt);
        }
        case PLAYER_OP_SWING: {
            uint8_t hand = (len >= 9u) ? payload[8] : 0u;
            return spi_.player_swing(mc_id, hand);
        }
        case PLAYER_OP_AWARD_STAT:
            return true;
        case PLAYER_OP_MESSAGE: {
            if (len < 12u) return false;
            uint8_t kind = payload[2];
            uint32_t mlen = marrow_load_u32_le(payload + 8u);
            if (12u + mlen > len) return false;
            std::string msg(reinterpret_cast<const char *>(payload + 12u), mlen);
            return spi_.send_player_message(mc_id, kind, msg);
        }
        case PLAYER_OP_TAKE_ENTITY: {
            if (len < 20u) return false;
            uint64_t ent_id = marrow_load_u64_le(payload + 8u);
            int32_t amount  = marrow_load_i32_le(payload + 16u);
            return spi_.player_take_entity(mc_id, ent_id, amount);
        }
        case PLAYER_OP_SET_XP_DELAY: {
            if (len < 12u) return false;
            int32_t ticks = marrow_load_i32_le(payload + 8u);
            return spi_.set_player_xp_delay(mc_id, ticks);
        }
        case PLAYER_OP_ABSORB_XP_BATCH: {
            if (len < 20u) return false;
            uint32_t cnt = marrow_load_u32_le(payload + 8u);
            uint64_t direct_xp = marrow_load_u64_le(payload + 12u);
            if (cnt > 4096u || 20u + cnt * 12u > len) return false;
            std::vector<std::pair<int32_t, int32_t>> buckets;
            buckets.reserve(cnt + (direct_xp > 0ULL ? 1u : 0u));
            for (uint32_t i = 0; i < cnt; ++i) {
                size_t at = 20u + static_cast<size_t>(i) * 12u;
                int32_t val = marrow_load_i32_le(payload + at);
                uint64_t bcnt = marrow_load_u64_le(payload + at + 4u);
                buckets.emplace_back(val, static_cast<int32_t>(std::min<uint64_t>(bcnt, 0x7FFFFFFFULL)));
            }
            if (direct_xp > 0ULL) {
                buckets.emplace_back(static_cast<int32_t>(std::min<uint64_t>(direct_xp, 0x7FFFFFFFULL)), 1);
            }
            return spi_.player_absorb_xp_batch(mc_id, buckets);
        }
        case PLAYER_OP_SPAWN_XP_ORB: {
            if (len < 40u) return false;
            int32_t dim = marrow_load_i32_le(payload + 8u);
            int32_t amt = marrow_load_i32_le(payload + 12u);
            double x = load_f64_le(payload + 16u);
            double y = load_f64_le(payload + 24u);
            double z = load_f64_le(payload + 32u);
            return spi_.spawn_xp_orb(dim, x, y, z, amt) != 0ULL;
        }
        case PLAYER_OP_SCREEN: {
            /* Exact 32 B layout (open_menu_bridge.blood): sub_op:u16@0, open:u16@2, mc_id:u32@4,
             * screen_id:u16@8, pad:u16@10, dim:i32@12, pos64:u64@16, owner_mod_hash:u64@24 */
            if (len < 32u) return false;
            uint16_t open_flag = marrow_load_u16_le(payload + 2u);
            uint16_t screen_id = marrow_load_u16_le(payload + 8u);
            uint16_t pad       = marrow_load_u16_le(payload + 10u);
            if (open_flag > 1u || pad != 0u) return false;
            uint64_t target_pid = 0ULL;
            auto players = spi_.list_players();
            for (const auto &p : players) {
                if (mc_id != 0u && static_cast<uint32_t>(p.entity_id & 0xFFFFFFFFULL) == mc_id) {
                    target_pid = p.entity_id;
                    break;
                }
            }
            if (target_pid == 0ULL) {
                for (const auto &p : players) {
                    if (spi_.peer_supports_marrow_proto(p.entity_id)) {
                        target_pid = p.entity_id;
                        break;
                    }
                }
            }
            if (target_pid == 0ULL || !spi_.peer_supports_marrow_proto(target_pid)) {
                return false;
            }
            static const uint64_t kSysOpenScreenCh = marrow_id_hash("marrow:sys_open_screen");
            uint8_t msg[24]{};
            marrow_store_u16_le(msg + 0u, open_flag);
            marrow_store_u16_le(msg + 2u, screen_id);
            std::memcpy(msg + 4u, payload + 12u, 20u); /* dim:i32, pos64:u64, owner_mod_hash:u64 */
            if (spi_.send_custom_s2c_packet(target_pid, kSysOpenScreenCh, msg, sizeof(msg))) {
                ++stats_.custom_packets_sent;
                return true;
            }
            return false;
        }
        default:
            return false;
    }
}

bool BedrockHostRuntime::apply_single_command(
    uint16_t opcode, uint16_t flags, const uint8_t *payload, uint32_t len
) {
    switch (opcode) {
        case MARROW_CMD_SET_BLOCK: {
            if (len == 20u) {
                int32_t dim = marrow_load_i32_le(payload + 0u);
                int32_t x   = marrow_load_i32_le(payload + 4u);
                int32_t y   = marrow_load_i32_le(payload + 8u);
                int32_t z   = marrow_load_i32_le(payload + 12u);
                uint32_t st = marrow_load_u32_le(payload + 16u);
                return spi_.set_block_state(dim, x, y, z, st);
            }
            if (len == 16u) {
                int32_t dim = marrow_frame_get_i32(&frame_, MARROW_HF_DIMENSION_ID);
                int32_t x   = marrow_load_i32_le(payload + 0u);
                int32_t y   = marrow_load_i32_le(payload + 4u);
                int32_t z   = marrow_load_i32_le(payload + 8u);
                uint32_t st = marrow_load_u32_le(payload + 12u);
                return spi_.set_block_state(dim, x, y, z, st);
            }
            return false;
        }
        case MARROW_CMD_BLOCK_BATCH: {
            if (len < 16u) return false;
            int32_t dim = marrow_load_i32_le(payload + 0u);
            uint32_t cnt = marrow_load_u32_le(payload + 4u);
            if (cnt > 4096u || 16u + static_cast<size_t>(cnt) * 16u > len) return false;
            bool any_ok = false;
            for (uint32_t i = 0; i < cnt; ++i) {
                const uint8_t *ep = payload + 16u + static_cast<size_t>(i) * 16u;
                uint64_t pos64 = marrow_load_u64_le(ep + 0u);
                uint32_t st = marrow_load_u32_le(ep + 8u);
                int32_t bx = 0, by = 0, bz = 0;
                unpack_marrow_pos64(pos64, bx, by, bz);
                if (spi_.set_block_state(dim, bx, by, bz, st)) any_ok = true;
            }
            return any_ok;
        }
        case MARROW_CMD_SET_PLAYER_SLOT: {
            if (len < 28u) return false;
            int32_t slot = marrow_load_i32_le(payload + 0u);
            int32_t amt  = marrow_load_i32_le(payload + 4u);
            uint64_t ih  = marrow_load_u64_le(payload + 8u);
            uint64_t pid = marrow_load_u64_le(payload + 16u);
            uint32_t mid = marrow_load_u32_le(payload + 24u);
            BedrockItemStack st{};
            st.item_hash = ih;
            st.count = amt;
            st.meta_id = mid;
            auto it = interned_mcp1_.find(mid);
            if (it != interned_mcp1_.end()) st.mcp1_bytes = it->second;
            return spi_.set_player_slot(pid, slot, st);
        }
        case MARROW_CMD_ENTITY_DESPAWN: {
            if (len < 8u) return false;
            uint64_t eid = marrow_load_u64_le(payload + 0u);
            return spi_.despawn_entity(eid);
        }
        case MARROW_CMD_ENTITY_SYNC: {
            if (len >= 34u) {
                uint32_t eid = marrow_load_u32_le(payload + 0u);
                uint16_t kind = marrow_load_u16_le(payload + 4u);
                if (kind == RT_SYNC_PLAYER_LOCOMOTION) {
                    /* Exact RT_SYNC_PLAYER_LOCOMOTION layout (packages/runtime/world.blood:4527):
                     * eid:u32@0, kind:u16@4, flags:u32@6, fly:f32@10, walk:f32@14, step:f32@18,
                     * vx:f32@22, vy:f32@26, vz:f32@30 */
                    double vx = static_cast<double>(load_f32_le(payload + 22u));
                    double vy = static_cast<double>(load_f32_le(payload + 26u));
                    double vz = static_cast<double>(load_f32_le(payload + 30u));
                    if (std::isfinite(vx) && std::isfinite(vy) && std::isfinite(vz)) {
                        return spi_.set_player_motion(eid, vx, vy, vz);
                    }
                    return false;
                }
                double vx = load_f64_le(payload + 10u);
                double vy = load_f64_le(payload + 18u);
                double vz = load_f64_le(payload + 26u);
                if (std::isfinite(vx) && std::isfinite(vy) && std::isfinite(vz)) {
                    return spi_.set_player_motion(eid, vx, vy, vz);
                }
            }
            return false;
        }
        case MARROW_CMD_PLAYER_XP: {
            if (len < 12u) return false;
            uint32_t mc_id = marrow_load_u32_le(payload + 0u);
            int32_t delta  = marrow_load_i32_le(payload + 4u);
            uint32_t mode  = marrow_load_u32_le(payload + 8u);
            return spi_.add_player_xp(mc_id, delta, mode == PLAYER_XP_MODE_LEVELS);
        }
        case MARROW_CMD_PLAYER_OP:
            return apply_player_op(payload, len);
        case MARROW_CMD_DROP_BLOCK_LOOT: {
            /* 48 B: dim@0, x@4, y@8, z@12, state_id@16, player_id@20, tool_slot@24,
             * reserved@26, subtract_count@28, subtract_item_hash@32, flags@40, reserved2@44 */
            if (len < 48u) return false;
            int32_t  dim = marrow_load_i32_le(payload + 0u);
            int32_t  bx  = marrow_load_i32_le(payload + 4u);
            int32_t  by  = marrow_load_i32_le(payload + 8u);
            int32_t  bz  = marrow_load_i32_le(payload + 12u);
            uint32_t sid = marrow_load_u32_le(payload + 16u);
            uint32_t pid = marrow_load_u32_le(payload + 20u);
            uint16_t tslot = marrow_load_u16_le(payload + 24u);
            uint32_t sub_cnt = marrow_load_u32_le(payload + 28u);
            uint64_t sub_ih  = marrow_load_u64_le(payload + 32u);
            uint32_t lflags  = marrow_load_u32_le(payload + 40u);
            bool ok = spi_.drop_block_loot(dim, bx, by, bz, sid, pid, tslot, sub_ih, sub_cnt, lflags);
            if (ok) ++stats_.loot_drops;
            return ok;
        }
        case MARROW_CMD_SERVER_SOUND: {
            /* 32 B: sound_hash@0, dim@8, reserved@12, pos:[f32;3]@16, vol_q8@28, pitch_q8@30 */
            if (len < 32u) return false;
            uint64_t sh = marrow_load_u64_le(payload + 0u);
            int32_t dim = marrow_load_i32_le(payload + 8u);
            double sx = static_cast<double>(load_f32_le(payload + 16u));
            double sy = static_cast<double>(load_f32_le(payload + 20u));
            double sz = static_cast<double>(load_f32_le(payload + 24u));
            float vol = static_cast<float>(marrow_load_u16_le(payload + 28u)) / 256.0f;
            float pit = static_cast<float>(marrow_load_u16_le(payload + 30u)) / 256.0f;
            return spi_.play_sound(sh, dim, sx, sy, sz, vol, pit);
        }
        case MARROW_CMD_OPEN_SCREEN: {
            if (len < 16u) return false;
            /* Wire layout (world.blood:5155): player_id:u16@0, screen_id:u16@2 */
            uint16_t player_lo = marrow_load_u16_le(payload + 0u);
            uint32_t screen_id = static_cast<uint32_t>(marrow_load_u16_le(payload + 2u));
            if (screen_id == 0u) {
                /* Fallback for legacy 4-byte screen_id callers */
                screen_id = marrow_load_u32_le(payload + 0u);
            }
            uint64_t pid = marrow_frame_get_u64(&frame_, MARROW_HF_LOCAL_PLAYER_ENTITY);
            std::string title;
            if (len > 16u) title.assign(reinterpret_cast<const char *>(payload + 16u), len - 16u);
            const bool open = ((flags & 1u) != 0u) && (screen_id != 0u);
            if (cfg_.is_server) {
                /* Forward server-initiated screen open/close to the MarrowProto GDK client. */
                static const uint64_t kSysOpenScreenCh = marrow_id_hash("marrow:sys_open_screen");
                uint8_t msg[8]{};
                marrow_store_u32_le(msg + 0u, screen_id);
                marrow_store_u32_le(msg + 4u, open ? 1u : 0u);
                uint64_t target_pid = 0ULL;
                auto players = spi_.list_players();
                for (const auto &p : players) {
                    if (player_lo != 0u && static_cast<uint16_t>(p.entity_id & 0xFFFFULL) == player_lo) {
                        target_pid = p.entity_id;
                        break;
                    }
                }
                if (target_pid == 0ULL) {
                    for (const auto &p : players) {
                        if (spi_.peer_supports_marrow_proto(p.entity_id)) {
                            target_pid = p.entity_id;
                            break;
                        }
                    }
                }
                if (target_pid != 0ULL && spi_.peer_supports_marrow_proto(target_pid)) {
                    spi_.send_custom_s2c_packet(target_pid, kSysOpenScreenCh, msg, sizeof(msg));
                }
            }
            if (cfg_.on_open_screen) {
                cfg_.on_open_screen(screen_id, open, title);
            }
            if (open) {
                return spi_.open_screen_for_player(pid, screen_id, title);
            }
            return true;
        }
        case MARROW_CMD_MRHI_SUBMIT: {
            const uint8_t *stream_ptr = payload;
            size_t stream_len = len;
            uint32_t arena_slot = 0u;
            bool used_arena = false;
            if ((flags & MARROW_MRHI_SUBMIT_FLAG_ARENA) != 0u && len >= MARROW_MRHI_ARENA_DESC_BYTES) {
                if (!marrow_mrhi_arena_resolve(&mrhi_arena_, payload, &stream_ptr, &stream_len, &arena_slot)) {
                    return false;
                }
                used_arena = true;
            }
            ++stats_.mrhi_submits;
            if (cfg_.on_mrhi_submit && stream_ptr != nullptr && stream_len > 0u) {
                cfg_.on_mrhi_submit(flags, stream_ptr, stream_len);
            }
            if (used_arena && arena_slot < 3u) {
                marrow_mrhi_arena_mark_drained(&mrhi_arena_, arena_slot, ++mrhi_slab_drained_[arena_slot]);
            }
            return true;
        }
        case MARROW_CMD_MRHI_RESOURCE: {
            const uint8_t *rec_ptr = payload;
            size_t rec_len = len;
            uint32_t arena_slot = 0u;
            bool used_arena = false;
            if ((flags & MARROW_MRHI_SUBMIT_FLAG_ARENA) != 0u && len >= MARROW_MRHI_ARENA_DESC_BYTES) {
                if (!marrow_mrhi_arena_resolve(&mrhi_arena_, payload, &rec_ptr, &rec_len, &arena_slot)) {
                    return false;
                }
                used_arena = true;
            }
            MarrowMrhiResourceRecord rec{};
            if (rec_ptr != nullptr && marrow_mrhi_parse_resource(rec_ptr, rec_len, &rec)) {
                ++stats_.mrhi_resources;
                if (cfg_.on_mrhi_resource) {
                    cfg_.on_mrhi_resource(rec);
                }
            }
            if (used_arena && arena_slot < 3u) {
                marrow_mrhi_arena_mark_drained(&mrhi_arena_, arena_slot, ++mrhi_slab_drained_[arena_slot]);
            }
            return true;
        }
        case MARROW_CMD_NET_SEND:
            if (cfg_.is_server) {
                drain_s2c_packet_arena();
            } else {
                drain_c2s_packet_arena();
            }
            return true;
        default:
            return false;
    }
}

void BedrockHostRuntime::drain_c2s_packet_arena() {
    if (packet_arena_ == nullptr || cfg_.is_server) return;
    std::vector<uint8_t> buf(65536u);
    MarrowPacketHeader hdr{};
    while (marrow_packet_ring_pop(packet_arena_ + MARROW_PACKET_C2S_OFF,
                                  MARROW_PACKET_HALF_BYTES, &hdr,
                                  buf.data(), static_cast<uint32_t>(buf.size()))) {
        size_t copy_len = std::min<size_t>(hdr.len, buf.size());
        if (spi_.send_custom_c2s_packet(hdr.channel_hash, buf.data(), copy_len)) {
            ++stats_.custom_packets_sent;
        }
    }
}

void BedrockHostRuntime::drain_s2c_packet_arena() {
    if (packet_arena_ == nullptr) return;
    std::vector<uint8_t> buf(65536u);
    MarrowPacketHeader hdr{};
    while (marrow_packet_ring_pop(packet_arena_ + MARROW_PACKET_S2C_OFF,
                                  MARROW_PACKET_HALF_BYTES, &hdr,
                                  buf.data(), static_cast<uint32_t>(buf.size()))) {
        size_t copy_len = std::min<size_t>(hdr.len, buf.size());
        if (hdr.sender_id == 0xFFFFFFFFu) {
            /* Broadcast strictly to MarrowProto-capable peers only; vanilla clients get ZERO packets. */
            auto players = spi_.list_players();
            for (const auto &p : players) {
                if (spi_.peer_supports_marrow_proto(p.entity_id)) {
                    if (spi_.send_custom_s2c_packet(p.entity_id, hdr.channel_hash, buf.data(), copy_len)) {
                        ++stats_.custom_packets_sent;
                    }
                } else {
                    ++stats_.custom_packets_blocked_vanilla;
                }
            }
        } else {
            if (spi_.peer_supports_marrow_proto(hdr.sender_id)) {
                if (spi_.send_custom_s2c_packet(hdr.sender_id, hdr.channel_hash, buf.data(), copy_len)) {
                    ++stats_.custom_packets_sent;
                }
            } else {
                ++stats_.custom_packets_blocked_vanilla;
            }
        }
    }
}

std::string format_log_line(const HostLogLine &line) {
    const char *level = (line.level == 0u) ? "info" : (line.level == 1u) ? "warn" : "error";
    return std::string(level) + " " + line.source + ": " + line.message;
}

void BedrockHostRuntime::drain_logs() {
    if (diag_ring_.base == nullptr) return;
    constexpr size_t kKeptLines = 512u; /* like the runtime agent */
    uint8_t rec[8u + 2u * 1024u];
    std::vector<HostLogLine> fresh;
    {
        std::lock_guard<std::mutex> lk(logs_mu_);
        for (int iter = 0; iter < 1024; ++iter) {
            const int32_t n = marrow_dual_ring_try_pop(&diag_ring_, rec, sizeof(rec));
            if (n < 0) break;
            const size_t got = std::min(static_cast<size_t>(n), sizeof(rec));
            if (got < 8u) continue;
            const size_t code_len = std::min<size_t>(marrow_load_u16_le(rec + 4u), got - 8u);
            const size_t msg_len = std::min<size_t>(marrow_load_u16_le(rec + 6u), got - 8u - code_len);
            const std::string code(reinterpret_cast<const char *>(rec) + 8u, code_len);
            std::string msg(reinterpret_cast<const char *>(rec) + 8u + code_len, msg_len);

            HostLogLine line;
            line.seq = next_log_seq_++;
            line.level = std::min<uint8_t>(rec[0], 2u);
            const size_t tab = msg.find('\t');
            if (code == "MOD_LOG" && tab != std::string::npos) { /* `<mod id>\t<message>` */
                line.source = msg.substr(0u, tab);
                line.message = msg.substr(tab + 1u);
            } else {
                line.source = "runtime";
                line.message = code + ": " + msg;
            }
            logs_.push_back(line);
            if (logs_.size() > kKeptLines) logs_.pop_front();
            fresh.push_back(std::move(line));
        }
    }
    for (const auto &line : fresh) {
        if (cfg_.on_log) {
            cfg_.on_log(line);
        } else {
            std::fprintf(stderr, "[marrow] %s\n", format_log_line(line).c_str());
        }
    }
}

std::string BedrockHostRuntime::build_agent_logs_json(const std::string &query) const {
    uint64_t since = 0u;
    std::string mod;
    bool hide_slow_frame = false;
    std::istringstream parts(query);
    for (std::string part; std::getline(parts, part, '&');) {
        const size_t eq = part.find('=');
        const std::string key = part.substr(0u, eq);
        const std::string val = (eq == std::string::npos) ? std::string{} : part.substr(eq + 1u);
        if (key == "since") {
            since = std::strtoull(val.c_str(), nullptr, 10);
        } else if (key == "mod") {
            for (size_t i = 0u; i < val.size(); ++i) { /* percent encoding */
                if (val[i] == '%' && i + 2u < val.size()) {
                    mod.push_back(static_cast<char>(std::strtoul(val.substr(i + 1u, 2u).c_str(), nullptr, 16)));
                    i += 2u;
                } else {
                    mod.push_back(val[i] == '+' ? ' ' : val[i]);
                }
            }
        } else if (key == "hide_slow_frame") {
            hide_slow_frame = (val == "1" || val == "true");
        }
    }

    std::lock_guard<std::mutex> lk(logs_mu_);
    std::string out = "{\"next_seq\":" + std::to_string(next_log_seq_) + ",\"entries\":[";
    bool first = true;
    for (const auto &line : logs_) {
        if (line.seq < since || (!mod.empty() && line.source != mod)) continue;
        if (hide_slow_frame && line.source == "runtime" && line.message.find("slow_frame") != std::string::npos) continue;
        if (!first) out.push_back(',');
        first = false;
        out += "{\"seq\":" + std::to_string(line.seq) + ",\"level\":" + std::to_string(line.level)
             + ",\"mod_id\":" + json_escape_str(line.source) + ",\"msg\":" + json_escape_str(line.message)
             + ",\"trap_msg\":\"\",\"quarantined\":false}";
    }
    out += "]}";
    return out;
}

void BedrockHostRuntime::on_client_world_left() {
    if (!started_) return;
    on_world_save();
    if (cfg_.world_dir.empty()) marrow_lib_set_config_str(&lib_, true, "world_dir", "");
}

void BedrockHostRuntime::on_client_world_joined(int32_t dim, const std::string &world_id) {
    if (!started_) return;
    if (cfg_.world_dir.empty()) { /* a fixed folder from the launcher stays as it is */
        const std::string dir = client_world_dir(cfg_.game_dir, world_id);
        std::error_code ec;
        if (!dir.empty()) fs::create_directories(dir, ec);
        marrow_lib_set_config_str(&lib_, true, "world_dir", ec ? "" : dir.c_str());
        derive_world_id_16(dir, spi_.world_seed(), world_id_bytes_);
    }
    ++world_epoch_;
    ++dim_epoch_;
    /* Blocks of the last world that no mod has seen yet must not end up in this one. */
    const auto scrap = std::make_unique<MarrowChunkIngestDecoded>();
    while (marrow_chunk_ingest_pop(&chunk_ingest_ring_, scrap.get()) > 0) {}
    uint8_t clear[8];
    while (marrow_dual_ring_try_pop(&block_change_ring_, clear, sizeof(clear)) >= 0) {}
    marrow_store_u32_le(clear + 0u, MBC1_MAGIC);
    marrow_store_u32_le(clear + 4u, MBC1_OP_CLEAR);
    marrow_dual_ring_try_push(&block_change_ring_, clear, sizeof(clear));
    marrow_frame_set_i32(&frame_, MARROW_HF_DIMENSION_ID, dim);
    publish_world_metadata(dim, 0ULL, 0ULL);
    dispatch_hook(MARROW_HOOK_WORLD_LOAD);
    drain_commands();
}

void BedrockHostRuntime::on_client_dimension_changed(int32_t dim) {
    if (!started_) return;
    ++dim_epoch_;
    marrow_frame_set_i32(&frame_, MARROW_HF_DIMENSION_ID, dim);
}

size_t BedrockHostRuntime::drain_commands() {
    size_t drained = 0;
    drain_logs();
    std::vector<uint8_t> buf(MARROW_CMD_MAX_PAYLOAD_BYTES);

    auto drain_dual_cmd_ring = [&](MarrowDualRing *ring) {
        if (ring == nullptr || ring->base == nullptr) return;
        for (int iter = 0; iter < 512; ++iter) {
            int32_t n = marrow_dual_ring_try_pop(ring, buf.data(), static_cast<uint32_t>(buf.size()));
            if (n <= 0) break;
            if (static_cast<size_t>(n) < MARROW_CMD_HEADER_BYTES) continue;
            uint16_t opcode = marrow_load_u16_le(buf.data() + 0u);
            uint16_t flags  = marrow_load_u16_le(buf.data() + 2u);
            uint32_t plen   = marrow_load_u32_le(buf.data() + 4u);
            if (MARROW_CMD_HEADER_BYTES + plen > static_cast<size_t>(n)) continue;
            apply_single_command(opcode, flags, buf.data() + MARROW_CMD_HEADER_BYTES, plen);
            ++drained;
            ++stats_.cmds_drained;
        }
    };

    drain_dual_cmd_ring(&server_cmd_ring_);
    drain_dual_cmd_ring(&client_cmd_ring_);

    if (legacy_cmd_ring_ != nullptr) {
        MarrowCmdHeader hdr{};
        for (int iter = 0; iter < 512; ++iter) {
            if (!marrow_cmd_ring_pop(legacy_cmd_ring_, MARROW_CMD_RING_BYTES,
                                     &hdr, buf.data(), static_cast<uint32_t>(buf.size()))) {
                break;
            }
            uint32_t copy_len = std::min<uint32_t>(hdr.len, static_cast<uint32_t>(buf.size()));
            apply_single_command(hdr.opcode, hdr.flags, buf.data(), copy_len);
            ++drained;
            ++stats_.cmds_drained;
        }
    }

    if (cfg_.is_server) {
        drain_s2c_packet_arena();
    } else {
        drain_c2s_packet_arena();
    }
    return drained;
}

std::string BedrockHostRuntime::build_agent_state_json() const {
    char ver_buf[64]{};
    uint32_t mc_code = marrow_frame_get_u32(&frame_, MARROW_HF_MC_VERSION_ID);
    marrow_format_mc_code(mc_code, ver_buf, sizeof(ver_buf));
    uint64_t caps = marrow_frame_get_u64(&frame_, MARROW_HF_HOST_CAPS_MASK);
    uint32_t mods = marrow_frame_get_u32(&frame_, MARROW_HF_MOD_COUNT);
    uint32_t traps = marrow_frame_get_u32(&frame_, MARROW_HF_TRAP_COUNT);
    uint64_t frame_idx = marrow_frame_get_u64(&frame_, MARROW_HF_FRAME_INDEX);

    std::ostringstream oss;
    oss << "{"
        << "\"edition\":\"bedrock\","
        << "\"mc_version\":\"" << ver_buf << "\","
        << "\"host_caps\":" << caps << ","
        << "\"mod_count\":" << mods << ","
        << "\"trap_count\":" << traps << ","
        << "\"frames\":" << frame_idx << ","
        << "\"client_ticks\":" << stats_.client_ticks << ","
        << "\"server_ticks\":" << stats_.server_ticks << ","
        << "\"chunks_ingested\":" << stats_.chunks_ingested << ","
        << "\"item_actions\":" << stats_.item_actions << ","
        << "\"block_interacts\":" << stats_.block_interacts << ","
        << "\"block_places\":" << stats_.block_places << ","
        << "\"block_breaks\":" << stats_.block_breaks << ","
        << "\"xp_orb_events\":" << stats_.xp_orb_events << ","
        << "\"entity_spawn_checks\":" << stats_.entity_spawn_checks << ","
        << "\"loot_drops\":" << stats_.loot_drops << ","
        << "\"cmds_drained\":" << stats_.cmds_drained << ","
        << "\"mrhi_submits\":" << stats_.mrhi_submits << ","
        << "\"mrhi_resources\":" << stats_.mrhi_resources << ","
        << "\"custom_packets_sent\":" << stats_.custom_packets_sent << ","
        << "\"custom_packets_received\":" << stats_.custom_packets_received << ","
        << "\"mounted_packs\":" << mounted_packs_.size();
    if (cfg_.extra_state_json) {
        std::string extra = cfg_.extra_state_json();
        if (!extra.empty()) {
            if (extra.front() != ',') oss << ",";
            oss << extra;
        }
    }
    oss << "}";
    return oss.str();
}

} /* namespace marrow::bedrock */
