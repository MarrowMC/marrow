#include "marrow/bedrock/bds_platform_spi.hpp"
#include "marrow/bedrock/bedrock_host_runtime.hpp"
#include "marrow/bedrock/block_remapper.hpp"
#include "marrow/bedrock/jwt_proto.hpp"
#include "marrow/bedrock/mbpk_loader.hpp"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>

#ifdef _WIN32
#include <windows.h>
#endif
#ifdef _MSC_VER
#include <intrin.h>
#endif

namespace marrow::bedrock {

namespace fs = std::filesystem;

namespace {

constexpr uint32_t MCD1_MAGIC = 0x3144434Du; /* "MCD1" entity CUSTOM_DATA store */
constexpr uint32_t MCD1_VER   = 1u;

/* Active live BDS hook instance and original trampolines for C ABI detours. */
std::atomic<BedrockHostCallbacks *>     g_active_bds_cb{nullptr};
std::atomic<StandaloneBdsPlatformSpi *> g_active_bds_spi{nullptr};
std::atomic<uint64_t>                   g_bds_tick_counter{0};
std::atomic<uint64_t>                   g_gdk_tick_counter{0};
std::atomic<bool>                       g_bds_stopping{false};

using LevelTickFn            = void (*)(void *level_this);
using MinecraftGameOnTickFn  = void (*)(void *game_this);
using DedicatedServerStopFn  = bool (*)(void *server_this);
using PackRepoInitFn         = void (*)(void *repo_this);
using PlayerJoinFn           = void (*)(void *snh_this, const void *net_id, const void *cert);
using PlayerLeaveFn          = void (*)(void *snh_this, void *server_player, bool skip_msg);
using ServerPlayerTickWorldFn     = void (*)(void *server_player, const void *tick_ptr);
using ItemUseTxHandleFn           = int32_t (*)(void *tx_this, void *player, bool is_sender_authority);
using ActorMarkVelDirtyFn         = void (*)(void *entity_context_ptr);
using XpOrbPlayerTouchFn          = void (*)(void *orb, void *player);
using XpOrbSpawnOrbsFn            = void (*)(void *bs, const float *pos, int32_t xp_val, int32_t drop_type, void *player);
using XpOrbTryMergeFn             = bool (*)(void *bs, const float *pos, int32_t xp_val);
using SpawnerSpawnMobFn           = void *(*)(void *spawner, void *bs, const void *actor_def_id, void *spawner_actor,
                                              const float *pos, bool natural_spawn, bool surface, bool from_spawner);
using SpawnerSpawnItemFn          = void *(*)(void *spawner, void *bs, const void *item_stack, void *spawner_actor,
                                              const float *pos, int32_t throw_time);
using BlockLegacyGetStateLegacyFn = const void *(*)(const void *legacy, uint16_t data);
struct BdsStringView {
    const char *data;
    size_t      size;
};
using ItemStackCtorStrFn          = void *(*)(void *stack_mem, const BdsStringView *name_sv,
                                              int32_t count, int32_t aux, const void *compound_tag);
using ItemStackDtorFn             = void (*)(void *stack_mem);
struct BdsBlockPos;
using BlockSourceSetBlockFn       = bool (*)(void *bs, const BdsBlockPos *pos, const void *blk,
                                             int32_t update_flags, const void *sync_msg, const void *update_ctx);
using LoginPacketHandleFn         = void (*)(void *snh, const void *net_id, const void *login_pkt_sp,
                                             const void *auth_info, const void *mess_token);
using ScriptMsgPktCtorFn          = void *(*)(void *pkt_mem, void *payload_pair_mem);
using ScriptMsgPktDtorFn          = void *(*)(void *pkt_mem, uint32_t flags);
using ScriptMsgPktReadFn          = void *(*)(void *pkt_this, void *result_out, void *stream);
using McGameUpdateGraphicsFn      = void (*)(void *game_this, const void *not_null_ci_ptr, const void *timer);
using WebTokenCreateFromDataFn    = void *(*)(void *out_opt_token, const void *json_val, const void *priv_key);
using JsonValCtorI64Fn            = void *(*)(void *json_val, int64_t v);
using JsonValIndexCstrFn          = void *(*)(void *json_val, const char *key);
using JsonValAssignFn             = void *(*)(void *dst_val, const void *src_val);
using JsonValDtorFn               = void (*)(void *json_val);
using CiIsScreenNameFn            = bool (*)(const void *ci, const BdsStringView *name_sv);

LevelTickFn                 g_orig_level_tick = nullptr;
MinecraftGameOnTickFn       g_orig_mc_game_ontick = nullptr;
McGameUpdateGraphicsFn      g_orig_mc_game_update_graphics = nullptr;
DedicatedServerStopFn       g_orig_dedicated_stop = nullptr;
PackRepoInitFn              g_orig_pack_repo_init = nullptr;
PlayerJoinFn                g_orig_player_join = nullptr;
PlayerLeaveFn               g_orig_player_leave = nullptr;
LoginPacketHandleFn         g_orig_login_packet_handle = nullptr;
ServerPlayerTickWorldFn     g_orig_sp_tick_world = nullptr;
ItemUseTxHandleFn           g_orig_item_use_tx = nullptr;
ActorMarkVelDirtyFn         g_actor_mark_vel_dirty = nullptr;
const void                 *g_block_type_registry_global = nullptr;
XpOrbPlayerTouchFn          g_orig_xp_orb_player_touch = nullptr;
XpOrbSpawnOrbsFn            g_xp_orb_spawn_orbs = nullptr;
XpOrbTryMergeFn             g_orig_xp_orb_try_merge = nullptr;
SpawnerSpawnMobFn           g_orig_spawner_spawn_mob = nullptr;
SpawnerSpawnItemFn          g_spawner_spawn_item = nullptr;
BlockLegacyGetStateLegacyFn g_block_legacy_get_state_legacy_data = nullptr;
ItemStackCtorStrFn          g_item_stack_ctor_str = nullptr;
ItemStackDtorFn             g_item_stack_dtor = nullptr;
BlockSourceSetBlockFn       g_orig_bs_set_block = nullptr;
ScriptMsgPktCtorFn          g_script_msg_pkt_ctor = nullptr;
ScriptMsgPktDtorFn          g_script_msg_pkt_dtor = nullptr;
ScriptMsgPktReadFn          g_orig_script_msg_pkt_read = nullptr;
uintptr_t                   g_conn_req_create_addr = 0u;
WebTokenCreateFromDataFn    g_orig_webtoken_create_from_data = nullptr;
JsonValCtorI64Fn            g_json_val_ctor_i64 = nullptr;
JsonValIndexCstrFn          g_json_val_index_cstr = nullptr;
JsonValAssignFn             g_json_val_assign = nullptr;
JsonValDtorFn               g_json_val_dtor = nullptr;
CiIsScreenNameFn            g_ci_is_screen_name = nullptr;
std::atomic<uint64_t>       g_synthetic_player_seq{1000};
thread_local bool           g_in_marrow_set_block = false;

/* ---------------------------------------------------------------------------
 * SEH-guarded plain-C BDS 1.26.71.1 binary layout helpers (100% compiler-verified)
 * --------------------------------------------------------------------------- */

struct BdsBlockPos {
    int32_t x;
    int32_t y;
    int32_t z;
};

struct BdsPlayerRawSnap {
    uint64_t entity_id;
    int32_t  marrow_dim;
    void    *block_source;
    float    x, y, z;
    float    vx, vy, vz;
    float    yaw, pitch;
    int32_t  selected_slot;
    bool     alive;
};

struct BdsItemUseRaw {
    int32_t action_type; /* 0 = UseOnBlock, 1 = UseInAir, 2 = Destroy */
    int32_t bx, by, bz;
    uint8_t face;
    uint8_t hand;
    uint32_t slot;
};

inline int32_t bds_dim_to_marrow_dim(int32_t bds_dim) noexcept {
    if (bds_dim == 1) return -1; /* Nether */
    if (bds_dim == 2) return 1;  /* The End */
    return bds_dim;              /* 0 = Overworld */
}

inline uint64_t pack_subchunk_key(int32_t dim, int32_t sx, int32_t sy, int32_t sz) noexcept {
    int32_t coords[4] = {dim, sx, sy, sz};
    return marrow_xxh64(coords, sizeof(coords), 0x5355424348554E4BULL);
}

#ifdef _MSC_VER
#define BDS_SEH_TRY __try {
#define BDS_SEH_CATCH_FALSE } __except (EXCEPTION_EXECUTE_HANDLER) { return false; }
#else
#define BDS_SEH_TRY {
#define BDS_SEH_CATCH_FALSE }
#endif

bool bds_read_hashed_string_raw(const void *hs_ptr, char *out_buf, size_t out_cap, size_t *out_len) noexcept {
    if (!hs_ptr || !out_buf || out_cap == 0u || !out_len) return false;
    *out_len = 0u;
    BDS_SEH_TRY
        const auto *p = static_cast<const uint8_t *>(hs_ptr);
        uint8_t mode = p[0x28];
        const char *src = nullptr;
        uint64_t len = 0u;
        if (mode == 0u) {
            len = *reinterpret_cast<const uint64_t *>(p + 0x18);
            uint64_t cap = *reinterpret_cast<const uint64_t *>(p + 0x20);
            if (len > 256u) return false;
            src = (cap >= 16u) ? *reinterpret_cast<const char *const *>(p + 0x08)
                               : reinterpret_cast<const char *>(p + 0x08);
        } else if (mode == 1u) {
            src = *reinterpret_cast<const char *const *>(p + 0x08);
            len = *reinterpret_cast<const uint64_t *>(p + 0x10);
            if (len > 256u) return false;
        } else {
            return false;
        }
        if (!src || len == 0u) return false;
        size_t copy = (len < out_cap - 1u) ? static_cast<size_t>(len) : (out_cap - 1u);
        std::memcpy(out_buf, src, copy);
        out_buf[copy] = '\0';
        *out_len = copy;
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_item_stack_raw(const void *stack_ptr, char *out_name, size_t cap, size_t *out_len, int32_t *out_cnt) noexcept {
    if (!stack_ptr || !out_name || !out_len || !out_cnt) return false;
    *out_len = 0u;
    *out_cnt = 0;
    BDS_SEH_TRY
        const auto *s = static_cast<const uint8_t *>(stack_ptr);
        uint8_t valid = s[0x23];
        uint8_t count = s[0x22];
        if (valid != 1u || count == 0u) return false;
        const void *weak = *reinterpret_cast<const void *const *>(s + 0x08);
        if (!weak) return false;
        const void *item = *reinterpret_cast<const void *const *>(weak);
        if (!item) return false;
        if (!bds_read_hashed_string_raw(static_cast<const uint8_t *>(item) + 0x128, out_name, cap, out_len)) {
            return false;
        }
        *out_cnt = static_cast<int32_t>(count);
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_player_snap_raw(void *player, BdsPlayerRawSnap *out) noexcept {
    if (!player || !out) return false;
    std::memset(out, 0, sizeof(*out));
    BDS_SEH_TRY
        auto *p = static_cast<uint8_t *>(player);
        uint32_t entt_id = *reinterpret_cast<const uint32_t *>(p + 0x18);
        out->entity_id = (entt_id != 0u) ? static_cast<uint64_t>(entt_id)
                                         : (static_cast<uint64_t>(reinterpret_cast<uintptr_t>(player)) & 0x7FFFFFFFULL);

        void *dim = *reinterpret_cast<void **>(p + 0x1f0);
        if (dim) {
            void **dvt = *reinterpret_cast<void ***>(dim);
            using DimGetIdFn = void (*)(void *, int32_t *);
            using DimGetBsFn = void *(*)(void *);
            int32_t bds_dim = 0;
            auto get_id = reinterpret_cast<DimGetIdFn>(dvt[0x18 / 8]);
            auto get_bs = reinterpret_cast<DimGetBsFn>(dvt[0x68 / 8]);
            if (get_id) get_id(dim, &bds_dim);
            out->marrow_dim = bds_dim_to_marrow_dim(bds_dim);
            if (get_bs) out->block_source = get_bs(dim);
        }

        const float *svc = *reinterpret_cast<const float *const *>(p + 0x248);
        if (!svc) return false;
        out->x = svc[0]; out->y = svc[1]; out->z = svc[2];
        out->vx = svc[6]; out->vy = svc[7]; out->vz = svc[8];

        const float *rot = *reinterpret_cast<const float *const *>(p + 0x258);
        if (rot) {
            out->pitch = rot[0];
            out->yaw = rot[1];
        }

        void **pvt = *reinterpret_cast<void ***>(player);
        using IsAliveFn = bool (*)(void *);
        auto is_alive = reinterpret_cast<IsAliveFn>(pvt[0x170 / 8]);
        out->alive = is_alive ? is_alive(player) : true;

        void *supplies = *reinterpret_cast<void **>(p + 0x5f8);
        if (supplies) {
            out->selected_slot = *reinterpret_cast<const int32_t *>(static_cast<const uint8_t *>(supplies) + 0x10);
        }
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_player_selected_item_raw(void *player, char *out_name, size_t cap, size_t *out_len, int32_t *out_cnt) noexcept {
    if (!player) return false;
    BDS_SEH_TRY
        void **pvt = *reinterpret_cast<void ***>(player);
        using GetSelItemFn = const void *(*)(void *);
        auto fn = reinterpret_cast<GetSelItemFn>(pvt[0x268 / 8]);
        if (!fn) return false;
        const void *st = fn(player);
        return bds_read_item_stack_raw(st, out_name, cap, out_len, out_cnt);
    BDS_SEH_CATCH_FALSE
}

bool bds_read_player_inv_slot_raw(void *player, int32_t slot, char *out_name, size_t cap, size_t *out_len, int32_t *out_cnt) noexcept {
    if (!player || slot < 0 || slot >= 36) return false;
    BDS_SEH_TRY
        auto *p = static_cast<uint8_t *>(player);
        void *supplies = *reinterpret_cast<void **>(p + 0x5f8);
        if (!supplies) return false;
        void *inv = *reinterpret_cast<void **>(static_cast<uint8_t *>(supplies) + 0xb8);
        if (!inv) return false;
        void **ivt = *reinterpret_cast<void ***>(inv);
        using GetItemFn = const void *(*)(void *, int32_t);
        auto fn = reinterpret_cast<GetItemFn>(ivt[0x38 / 8]);
        if (!fn) return false;
        const void *st = fn(inv, slot);
        return bds_read_item_stack_raw(st, out_name, cap, out_len, out_cnt);
    BDS_SEH_CATCH_FALSE
}

bool bds_read_item_use_tx_raw(void *tx, BdsItemUseRaw *out) noexcept {
    if (!tx || !out) return false;
    BDS_SEH_TRY
        const auto *t = static_cast<const uint8_t *>(tx);
        out->action_type = *reinterpret_cast<const int32_t *>(t + 0x68);
        out->bx = *reinterpret_cast<const int32_t *>(t + 0x70);
        out->by = *reinterpret_cast<const int32_t *>(t + 0x74);
        out->bz = *reinterpret_cast<const int32_t *>(t + 0x78);
        out->face = t[0x80];
        out->slot = *reinterpret_cast<const uint32_t *>(t + 0x84);
        out->hand = t[0x88];
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_get_block_raw(void *bs, int32_t x, int32_t y, int32_t z, const void **out_blk) noexcept {
    if (!bs || !out_blk) return false;
    *out_blk = nullptr;
    BDS_SEH_TRY
        void **vt = *reinterpret_cast<void ***>(bs);
        using GetBlockFn = const void *(*)(void *, const BdsBlockPos *);
        auto fn = reinterpret_cast<GetBlockFn>(vt[0x10 / 8]);
        if (!fn) return false;
        BdsBlockPos pos{x, y, z};
        *out_blk = fn(bs, &pos);
        return *out_blk != nullptr;
    BDS_SEH_CATCH_FALSE
}

/* BlockSource::getChunk(x, z): null unless the chunk has arrived. */
const void *bs_loaded_chunk_raw(void *bs, int32_t cx, int32_t cz) noexcept {
    if (!bs) return nullptr;
#ifdef _WIN32
    __try {
#endif
        void **vt = *reinterpret_cast<void ***>(bs);
        using GetChunkFn = const void *(*)(void *, int32_t, int32_t);
        return reinterpret_cast<GetChunkFn>(vt[0x158 / 8])(bs, cx, cz);
#ifdef _WIN32
    } __except (EXCEPTION_EXECUTE_HANDLER) { return nullptr; }
#endif
}

/* Lowest block of the dimension. */
bool bs_min_y_raw(const void *bs, int16_t *out_min_y) noexcept {
    if (!bs || !out_min_y) return false;
    BDS_SEH_TRY
        *out_min_y = *reinterpret_cast<const int16_t *>(static_cast<const uint8_t *>(bs) + 0x3a);
        return *out_min_y <= 0 && *out_min_y >= -512 && (*out_min_y & 15) == 0;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_block_name_raw(const void *blk, char *out_name, size_t cap, size_t *out_len) noexcept {
    if (!blk || !out_name || !out_len) return false;
    BDS_SEH_TRY
        const void *legacy = *reinterpret_cast<const void *const *>(static_cast<const uint8_t *>(blk) + 0x68);
        if (!legacy) return false;
        return bds_read_hashed_string_raw(static_cast<const uint8_t *>(legacy) + 0xe8, out_name, cap, out_len);
    BDS_SEH_CATCH_FALSE
}

bool bds_write_player_velocity_raw(void *player, float vx, float vy, float vz, ActorMarkVelDirtyFn mark_fn) noexcept {
    if (!player) return false;
    BDS_SEH_TRY
        auto *p = static_cast<uint8_t *>(player);
        float *svc = *reinterpret_cast<float **>(p + 0x248);
        if (!svc) return false;
        svc[6] = vx;
        svc[7] = vy;
        svc[8] = vz;
        if (mark_fn != nullptr) {
            mark_fn(p + 8); /* EntityContext at actor + 8 */
        }
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_add_player_xp_raw(void *player, int32_t amount, bool is_levels) noexcept {
    if (!player) return false;
    BDS_SEH_TRY
        void **pvt = *reinterpret_cast<void ***>(player);
        using XpFn = void (*)(void *, int32_t);
        auto fn = reinterpret_cast<XpFn>(pvt[(is_levels ? 0x6c0 : 0x6b8) / 8]);
        if (!fn) return false;
        fn(player, amount);
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_set_block_seh_inner(void *bs, int32_t x, int32_t y, int32_t z, const void *bds_block) noexcept {
    BDS_SEH_TRY
        BlockSourceSetBlockFn fn = g_orig_bs_set_block;
        if (!fn) {
            void **vt = *reinterpret_cast<void ***>(bs);
            fn = reinterpret_cast<BlockSourceSetBlockFn>(vt[0x108 / 8]);
        }
        if (!fn) return false;
        BdsBlockPos pos{x, y, z};
        alignas(8) uint8_t update_ctx[64]{};
        update_ctx[0x00] = 2u;
        update_ctx[0x10] = 3u;
        update_ctx[0x1c] = 1u;
        return fn(bs, &pos, bds_block, 3 /*UPDATE_ALL*/, nullptr, update_ctx);
    BDS_SEH_CATCH_FALSE
}

bool bds_set_block_raw(void *bs, int32_t x, int32_t y, int32_t z, const void *bds_block) noexcept {
    if (!bs || !bds_block) return false;
    bool prev = g_in_marrow_set_block;
    g_in_marrow_set_block = true;
    bool ok = bds_set_block_seh_inner(bs, x, y, z, bds_block);
    g_in_marrow_set_block = prev;
    return ok;
}

bool bds_read_std_string_raw(const void *str_ptr, char *out_buf, size_t out_cap, size_t *out_len) noexcept {
    if (!str_ptr || !out_buf || out_cap == 0u || !out_len) return false;
    *out_len = 0u;
    BDS_SEH_TRY
        const auto *p = static_cast<const uint8_t *>(str_ptr);
        uint64_t len = *reinterpret_cast<const uint64_t *>(p + 0x10);
        uint64_t cap = *reinterpret_cast<const uint64_t *>(p + 0x18);
        if (len > 256u || cap < 15u || cap > 65536u || len > cap) return false;
        const char *src = (cap >= 16u) ? *reinterpret_cast<const char *const *>(p + 0x00)
                                       : reinterpret_cast<const char *>(p + 0x00);
        if (!src) return false;
        size_t copy = (len < out_cap - 1u) ? static_cast<size_t>(len) : (out_cap - 1u);
        std::memcpy(out_buf, src, copy);
        out_buf[copy] = '\0';
        *out_len = copy;
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_actor_def_id_raw(const void *def_id, char *out_buf, size_t out_cap, size_t *out_len) noexcept {
    if (!def_id || !out_buf || out_cap < 4u || !out_len) return false;
    *out_len = 0u;
    char ns[64]{};
    char id[128]{};
    size_t ns_len = 0u, id_len = 0u;
    if (!bds_read_std_string_raw(static_cast<const uint8_t *>(def_id) + 0x00, ns, sizeof(ns), &ns_len)) {
        ns_len = 0u;
    }
    if (!bds_read_std_string_raw(static_cast<const uint8_t *>(def_id) + 0x20, id, sizeof(id), &id_len) || id_len == 0u) {
        return false;
    }
    const char *use_ns = (ns_len > 0u) ? ns : "minecraft";
    size_t use_ns_len = (ns_len > 0u) ? ns_len : 9u;
    if (use_ns_len + 1u + id_len >= out_cap) return false;
    std::memcpy(out_buf, use_ns, use_ns_len);
    out_buf[use_ns_len] = ':';
    std::memcpy(out_buf + use_ns_len + 1u, id, id_len);
    out_buf[use_ns_len + 1u + id_len] = '\0';
    *out_len = use_ns_len + 1u + id_len;
    return true;
}

/* Canonical Marrow ai.EntityId packs (gen:u32 << 32 | idx:u32) and treats gen == 0 as ENTITY_NULL.
 * Match Java HostCoreRuntime.liveEntityId by assigning gen = 1 when upper 32 bits are 0. */
inline uint64_t bds_canonical_entity_id(uint64_t raw) noexcept {
    if (raw == 0ULL) return 0ULL;
    return ((raw >> 32u) == 0ULL) ? ((1ULL << 32u) | raw) : raw;
}

bool bds_read_xp_orb_raw(void *orb, int32_t dim, BedrockXpOrb *out) noexcept {
    if (!orb || !out) return false;
    *out = BedrockXpOrb{};
    BDS_SEH_TRY
        auto *p = static_cast<const uint8_t *>(orb);
        uint32_t entt_id = *reinterpret_cast<const uint32_t *>(p + 0x18);
        uint64_t raw_id = (entt_id != 0u) ? static_cast<uint64_t>(entt_id)
                                          : (static_cast<uint64_t>(reinterpret_cast<uintptr_t>(orb)) & 0x7FFFFFFFULL);
        out->orb_id = bds_canonical_entity_id(raw_id);
        out->dim = dim;
        const float *svc = *reinterpret_cast<const float *const *>(p + 0x248);
        if (!svc) return false;
        out->x = static_cast<double>(svc[0]);
        out->y = static_cast<double>(svc[1]);
        out->z = static_cast<double>(svc[2]);
        int32_t age = *reinterpret_cast<const int32_t *>(p + 0x3f4);
        int32_t health = *reinterpret_cast<const int32_t *>(p + 0x3f8);
        out->age = (age >= 0 && age <= 32767) ? age : 0;
        out->health = (health > 0 && health <= 100) ? health : 5;
        out->count = 1;
        out->value = 1;

        /* SynchedActorData slot 15 holds ExperienceOrb value (int32 at item15 + 0x0c). */
        const void *synched = *reinterpret_cast<const void *const *>(p + 0x150);
        if (synched) {
            const void *const *items = *reinterpret_cast<const void *const *const *>(synched);
            const void *items_end = *reinterpret_cast<const void *const *>(static_cast<const uint8_t *>(synched) + 0x08);
            if (items && items_end &&
                reinterpret_cast<uintptr_t>(items_end) >= reinterpret_cast<uintptr_t>(items) + 16u * sizeof(void *)) {
                const void *item15 = items[15];
                if (item15) {
                    int32_t val = *reinterpret_cast<const int32_t *>(static_cast<const uint8_t *>(item15) + 0x0c);
                    if (val > 0 && val <= 1000000) {
                        out->value = val;
                    }
                }
            }
        }
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_write_xp_orb_raw(void *orb, uint32_t mask, int32_t value, int32_t age) noexcept {
    if (!orb) return false;
    BDS_SEH_TRY
        auto *p = static_cast<uint8_t *>(orb);
        if ((mask & 1u) != 0u) {
            void *synched = *reinterpret_cast<void **>(p + 0x150);
            if (synched) {
                void **items = *reinterpret_cast<void ***>(synched);
                const void *items_end = *reinterpret_cast<const void *const *>(static_cast<const uint8_t *>(synched) + 0x08);
                if (items && items_end &&
                    reinterpret_cast<uintptr_t>(items_end) >= reinterpret_cast<uintptr_t>(items) + 16u * sizeof(void *)) {
                    void *item15 = items[15];
                    if (item15) {
                        *reinterpret_cast<int32_t *>(static_cast<uint8_t *>(item15) + 0x0c) = value;
                        *reinterpret_cast<uint64_t *>(static_cast<uint8_t *>(synched) + 0x18) |= (1ULL << 15u);
                    }
                }
            }
        }
        if ((mask & 4u) != 0u) {
            *reinterpret_cast<int32_t *>(p + 0x3f4) = age;
        }
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_actor_remove_raw(void *actor) noexcept {
    if (!actor) return false;
    BDS_SEH_TRY
        void **vt = *reinterpret_cast<void ***>(actor);
        using RemoveFn = void (*)(void *);
        auto fn = reinterpret_cast<RemoveFn>(vt[0x58 / 8]);
        if (!fn) return false;
        fn(actor);
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_fetch_entities_raw(
    void *bs, int32_t actor_type,
    float min_x, float min_y, float min_z,
    float max_x, float max_y, float max_z,
    void **out_ptrs, size_t cap, size_t *out_cnt
) noexcept {
    if (!bs || !out_ptrs || cap == 0u || !out_cnt) return false;
    *out_cnt = 0u;
    BDS_SEH_TRY
        struct BdsActorSpan { void **data; size_t count; };
        struct BdsAabb { float min_x, min_y, min_z, max_x, max_y, max_z; };
        void **vt = *reinterpret_cast<void ***>(bs);
        using FetchEntitiesFn = BdsActorSpan *(*)(void *, BdsActorSpan *, int32_t, const BdsAabb *, const void *, const void *);
        auto fn = reinterpret_cast<FetchEntitiesFn>(vt[0xf8 / 8]);
        if (!fn) return false;
        BdsAabb bb{min_x, min_y, min_z, max_x, max_y, max_z};
        alignas(16) uint8_t empty_selector[64]{};
        BdsActorSpan span{};
        fn(bs, &span, actor_type, &bb, nullptr, empty_selector);
        if (!span.data || span.count == 0u) return true;
        size_t n = (span.count < cap) ? span.count : cap;
        for (size_t i = 0; i < n; ++i) {
            out_ptrs[i] = span.data[i];
        }
        *out_cnt = n;
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_spawn_xp_orbs_raw(void *bs, float x, float y, float z, int32_t xp_val, XpOrbSpawnOrbsFn fn) noexcept {
    if (!bs || !fn || xp_val <= 0) return false;
    BDS_SEH_TRY
        float pos[3] = {x, y, z};
        fn(bs, pos, xp_val, 0 /*DropType::Default*/, nullptr);
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_spawn_item_raw(
    void *bs, const char *item_name, size_t len, int32_t count,
    float x, float y, float z,
    ItemStackCtorStrFn ctor_fn, ItemStackDtorFn dtor_fn, SpawnerSpawnItemFn spawn_fn
) noexcept {
    if (!bs || !item_name || len == 0u || count <= 0 || !ctor_fn || !dtor_fn || !spawn_fn) return false;
    BDS_SEH_TRY
        alignas(16) uint8_t stack_buf[256]{};
        BdsStringView sv{item_name, len};
        ctor_fn(stack_buf, &sv, count, 0, nullptr);
        float pos[3] = {x, y, z};
        void *actor = spawn_fn(nullptr, bs, stack_buf, nullptr, pos, 0);
        dtor_fn(stack_buf);
        return actor != nullptr;
    BDS_SEH_CATCH_FALSE
}

bool bds_get_state_legacy_data_raw(
    const void *legacy, uint16_t data, BlockLegacyGetStateLegacyFn fn, const void **out_blk
) noexcept {
    if (!legacy || !fn || !out_blk) return false;
    *out_blk = nullptr;
    BDS_SEH_TRY
        *out_blk = fn(legacy, data);
        return *out_blk != nullptr;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_vtable_slot_raw(const void *obj, size_t byte_off, uintptr_t *out_addr) noexcept {
    if (!obj || !out_addr) return false;
    *out_addr = 0u;
    BDS_SEH_TRY
        void *const *vt = *reinterpret_cast<void *const *const *>(obj);
        if (!vt) return false;
        *out_addr = reinterpret_cast<uintptr_t>(vt[byte_off / sizeof(void *)]);
        return *out_addr != 0u;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_std_string_large_raw(const void *str_ptr, char *out_buf, size_t out_cap, size_t *out_len) noexcept {
    if (!str_ptr || !out_buf || out_cap == 0u || !out_len) return false;
    *out_len = 0u;
    BDS_SEH_TRY
        const auto *p = static_cast<const uint8_t *>(str_ptr);
        uint64_t len = *reinterpret_cast<const uint64_t *>(p + 0x10);
        uint64_t cap = *reinterpret_cast<const uint64_t *>(p + 0x18);
        if (len > 1048576u || cap < 15u || cap > 2097152u || len > cap) return false;
        const char *src = (cap >= 16u) ? *reinterpret_cast<const char *const *>(p + 0x00)
                                       : reinterpret_cast<const char *>(p + 0x00);
        if (!src) return false;
        size_t copy = (len < out_cap - 1u) ? static_cast<size_t>(len) : (out_cap - 1u);
        if (copy > 0u) std::memcpy(out_buf, src, copy);
        out_buf[copy] = '\0';
        *out_len = copy;
        return true;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_login_pkt_jwt_data_raw(const void *login_pkt_sp, char *out_b64, size_t cap, size_t *out_len) noexcept {
    if (!login_pkt_sp || !out_b64 || !out_len) return false;
    *out_len = 0u;
    BDS_SEH_TRY
        const uint8_t *lp = *reinterpret_cast<const uint8_t *const *>(login_pkt_sp);
        if (!lp) return false;
        const uint8_t *cr = *reinterpret_cast<const uint8_t *const *>(lp + 0x38);
        if (!cr || cr[0x88] != 1u) return false; /* std::optional<WebToken> mRawToken has_value @ +0x88 */
        /* WebToken starts at cr + 0x08; mData (Base64URL JWT payload std::string) is at cr + 0x38. */
        return bds_read_std_string_large_raw(cr + 0x38, out_b64, cap, out_len);
    BDS_SEH_CATCH_FALSE
}

bool bds_snh_get_server_player_raw(void *snh, const void *net_id_176, void **out_player) noexcept {
    if (!snh || !net_id_176 || !out_player) return false;
    *out_player = nullptr;
    BDS_SEH_TRY
        void **vt = *reinterpret_cast<void ***>(snh);
        using GetSpFn = void *(*)(void *, const void *, uint8_t);
        auto fn = reinterpret_cast<GetSpFn>(vt[0x28 / 8]);
        if (!fn) return false;
        *out_player = fn(snh, net_id_176, 0u);
        return *out_player != nullptr;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_script_msg_pkt_raw(
    void *pkt, char *out_id, size_t id_cap, size_t *out_id_len,
    char *out_val, size_t val_cap, size_t *out_val_len
) noexcept {
    if (!pkt || !out_id || !out_id_len || !out_val || !out_val_len) return false;
    auto *p = static_cast<uint8_t *>(pkt);
    if (!bds_read_std_string_raw(p + 0x30, out_id, id_cap, out_id_len)) return false;
    if (!bds_read_std_string_large_raw(p + 0x50, out_val, val_cap, out_val_len)) return false;
    return true;
}

bool bds_clear_script_msg_id_sso_raw(void *pkt) noexcept {
    if (!pkt) return false;
    BDS_SEH_TRY
        auto *p = static_cast<uint8_t *>(pkt);
        uint64_t cap = *reinterpret_cast<const uint64_t *>(p + 0x48);
        if (cap < 16u) {
            p[0x30] = 0u;
            *reinterpret_cast<uint64_t *>(p + 0x40) = 0ULL;
            return true;
        }
        return false;
    BDS_SEH_CATCH_FALSE
}

/* Zero-cross-CRT-free ScriptMessagePacket construction & transmission:
 * Constructs with empty SSO strings via Bedrock's ctor, borrows our string memory only during
 * the synchronous write()/send call, then restores empty SSO headers before invoking Bedrock's dtor. */
bool bds_send_script_msg_to_player_raw(
    void *server_player, const char *msg_id, size_t id_len,
    const char *msg_val, size_t val_len,
    ScriptMsgPktCtorFn ctor_fn, ScriptMsgPktDtorFn dtor_fn
) noexcept {
    if (!server_player || !msg_id || id_len == 0u || id_len >= 16u || !msg_val || !ctor_fn || !dtor_fn) {
        return false;
    }
    BDS_SEH_TRY
        alignas(16) uint8_t empty_pair[64]{};
        *reinterpret_cast<uint64_t *>(empty_pair + 0x18) = 15ULL;
        *reinterpret_cast<uint64_t *>(empty_pair + 0x38) = 15ULL;

        alignas(16) uint8_t pkt[0x80]{};
        ctor_fn(pkt, empty_pair);

        /* Write SSO messageId ("marrow:net") at pkt + 0x30 */
        std::memcpy(pkt + 0x30, msg_id, id_len);
        pkt[0x30 + id_len] = '\0';
        *reinterpret_cast<uint64_t *>(pkt + 0x40) = id_len;
        *reinterpret_cast<uint64_t *>(pkt + 0x48) = 15ULL;

        /* Borrow messageValue at pkt + 0x50 (SSO if < 16, else borrowed pointer) */
        if (val_len < 16u) {
            if (val_len > 0u) std::memcpy(pkt + 0x50, msg_val, val_len);
            pkt[0x50 + val_len] = '\0';
            *reinterpret_cast<uint64_t *>(pkt + 0x60) = val_len;
            *reinterpret_cast<uint64_t *>(pkt + 0x68) = 15ULL;
        } else {
            *reinterpret_cast<const char **>(pkt + 0x50) = msg_val;
            *reinterpret_cast<uint64_t *>(pkt + 0x60) = val_len;
            *reinterpret_cast<uint64_t *>(pkt + 0x68) = val_len;
        }

        void **pvt = *reinterpret_cast<void ***>(server_player);
        using SendNetPktFn = void (*)(void *, void *);
        auto send_fn = reinterpret_cast<SendNetPktFn>(pvt[0x720 / 8]);
        if (send_fn != nullptr) {
            send_fn(server_player, pkt);
        }

        /* Restore empty SSO before Bedrock dtor so Bedrock never frees our memory! */
        std::memset(pkt + 0x30, 0, 0x40);
        *reinterpret_cast<uint64_t *>(pkt + 0x48) = 15ULL;
        *reinterpret_cast<uint64_t *>(pkt + 0x68) = 15ULL;
        dtor_fn(pkt, 0u);
        return send_fn != nullptr;
    BDS_SEH_CATCH_FALSE
}

bool gdk_extract_ci_from_not_null_raw(const void *not_null_ci_ptr, void **out_ci) noexcept {
    if (!not_null_ci_ptr || !out_ci) return false;
    *out_ci = nullptr;
    BDS_SEH_TRY
        const auto *p = static_cast<const uint8_t *>(not_null_ci_ptr);
        const uint8_t *ctrl = *reinterpret_cast<const uint8_t *const *>(p + 0x00);
        if (!ctrl || *ctrl == 0u) return false;
        *out_ci = *reinterpret_cast<void *const *>(p + 0x10);
        return *out_ci != nullptr;
    BDS_SEH_CATCH_FALSE
}

static bool gdk_has_game_vtable_raw(const void *obj, size_t slot) noexcept;

bool gdk_ci_get_local_player_raw(void *ci, void **out_lp) noexcept {
    if (!ci || !out_lp) return false;
    *out_lp = nullptr;
    BDS_SEH_TRY
        if (!gdk_has_game_vtable_raw(ci, 0x470 / 8)) return false;
        void **vt = *reinterpret_cast<void ***>(ci);
        using GetLpFn = void *(*)(void *);
        auto fn = reinterpret_cast<GetLpFn>(vt[0x470 / 8]);
        if (!fn) return false;
        *out_lp = fn(ci);
        return true;
    BDS_SEH_CATCH_FALSE
}

bool gdk_ci_is_screen_name_raw(void *ci, const char *name, size_t len, CiIsScreenNameFn fn, bool *out_match) noexcept {
    if (!ci || !name || !fn || !out_match) return false;
    *out_match = false;
    BDS_SEH_TRY
        BdsStringView sv{name, len};
        *out_match = fn(ci, &sv);
        return true;
    BDS_SEH_CATCH_FALSE
}

/* Reads live RenderDragon 3D camera pose + exact ViewMatrix (LRP+0xf98) + ProjMatrix (LRP+0xfdc)
 * from ClientInstance -> LevelRenderer (+0x1f0) -> LevelRendererPlayer (+0x488) on GDK 1.26.7101.0. */
bool gdk_read_lrp_camera_raw(void *ci, GdkClientLiveState *out) noexcept {
    if (!ci || !out) return false;
    BDS_SEH_TRY
        const auto *cip = static_cast<const uint8_t *>(ci);
        const uint8_t *lr = *reinterpret_cast<const uint8_t *const *>(cip + 0x1f0);
        if (!lr) return false;
        const uint8_t *lrp = *reinterpret_cast<const uint8_t *const *>(lr + 0x488);
        if (!lrp) return false;

        const float *cam_pos  = reinterpret_cast<const float *>(lrp + 0x11b8);
        const float *cam_look = reinterpret_cast<const float *>(lrp + 0x11d0);
        /* World projection, then view. (+0xfdc is the narrower projection of the first-person hand.)
         * Both follow the OpenGL depth range [-1,1]; the renderer itself uses [0,1]. */
        const float *proj_gl  = reinterpret_cast<const float *>(lrp + 0xf58);
        const float *view_m   = reinterpret_cast<const float *>(lrp + 0xf98);
        float proj_m[16];
        std::memcpy(proj_m, proj_gl, sizeof(proj_m));
        for (int c = 0; c < 4; ++c) proj_m[c * 4 + 2] = 0.5f * (proj_gl[c * 4 + 2] + proj_gl[c * 4 + 3]);

        if (!std::isfinite(cam_pos[0]) || !std::isfinite(cam_pos[1]) || !std::isfinite(cam_pos[2])) {
            return false;
        }
        out->cam_x = static_cast<double>(cam_pos[0]);
        out->cam_y = static_cast<double>(cam_pos[1]);
        out->cam_z = static_cast<double>(cam_pos[2]);
        out->x = out->cam_x;
        out->y = out->cam_y - 1.62;
        out->z = out->cam_z;

        const float fx = cam_look[0];
        const float fy = cam_look[1];
        const float fz = cam_look[2];
        if (std::isfinite(fx) && std::isfinite(fy) && std::isfinite(fz) &&
            (fx * fx + fy * fy + fz * fz) > 0.25f) {
            constexpr float kRadToDeg = 57.29577951308232f;
            float clamped_y = std::clamp(-fy, -1.0f, 1.0f);
            out->pitch = std::asin(clamped_y) * kRadToDeg;
            out->yaw   = std::atan2(-fx, fz) * kRadToDeg;
        }

        bool mats_ok = true;
        for (int i = 0; i < 16; ++i) {
            if (!std::isfinite(view_m[i]) || !std::isfinite(proj_m[i])) {
                mats_ok = false;
                break;
            }
        }
        if (mats_ok && std::abs(proj_m[0]) > 0.05f && std::abs(proj_m[5]) > 0.05f && std::abs(proj_m[5]) < 20.0f) {
            std::memcpy(out->view_cm, view_m, 16u * sizeof(float));
            std::memcpy(out->proj_cm, proj_m, 16u * sizeof(float));
            constexpr float kRadToDeg = 57.29577951308232f;
            float fov = 2.0f * std::atan(1.0f / std::abs(proj_m[5])) * kRadToDeg;
            out->fov_deg = std::clamp(fov, 15.0f, 160.0f);
            out->has_camera_matrices = true;
        }

        const float *fog = reinterpret_cast<const float *>(lrp + 0x42c); /* RGBA, start, end */
        const float distance = *reinterpret_cast<const float *>(lrp + 0x414);
        bool fog_ok = distance >= 16.0f && distance <= 4096.0f && fog[4] >= -4096.0f && fog[5] > fog[4] && fog[5] <= 8192.0f;
        for (int i = 0; i < 4; ++i) fog_ok = fog_ok && fog[i] >= 0.0f && fog[i] <= 4.0f;
        if (fog_ok) {
            std::memcpy(out->fog_color, fog, sizeof(out->fog_color));
            out->fog_start = fog[4];
            out->fog_end = fog[5];
            out->render_distance = distance;
            out->has_fog = true;
        }
        return true;
    BDS_SEH_CATCH_FALSE
}

bool gdk_read_lp_fallback_pos_raw(void *lp, double &ox, double &oy, double &oz) noexcept {
    if (!lp) return false;
    BDS_SEH_TRY
        const auto *p = static_cast<const uint8_t *>(lp);
        const float *sv = *reinterpret_cast<const float *const *>(p + 0x1e8);
        if (!sv) return false;
        if (!std::isfinite(sv[0]) || !std::isfinite(sv[1]) || !std::isfinite(sv[2])) return false;
        ox = static_cast<double>(sv[0]);
        oy = static_cast<double>(sv[1]) - 1.62;
        oz = static_cast<double>(sv[2]);
        return true;
    BDS_SEH_CATCH_FALSE
}

#ifdef _WIN32
/* Base address and size of the running game executable. */
static const std::pair<uintptr_t, uintptr_t> &game_image_range() noexcept {
    static const std::pair<uintptr_t, uintptr_t> range = [] {
        const uintptr_t base = reinterpret_cast<uintptr_t>(GetModuleHandleW(nullptr));
        const auto *dos = reinterpret_cast<const IMAGE_DOS_HEADER *>(base);
        const auto *nt = reinterpret_cast<const IMAGE_NT_HEADERS *>(base + static_cast<uintptr_t>(dos->e_lfanew));
        return std::make_pair(base, static_cast<uintptr_t>(nt->OptionalHeader.SizeOfImage));
    }();
    return range;
}
#endif

/* True when `obj` starts with a vtable of the game executable whose `slot` also points into it. A freed or
 * half-built object fails here. Calling through one trips Control Flow Guard, which ends the process at once
 * and cannot be caught with SEH. */
static bool gdk_has_game_vtable_raw(const void *obj, size_t slot) noexcept {
#ifdef _WIN32
    if (obj == nullptr) return false;
    const uintptr_t base = game_image_range().first;
    const uintptr_t size = game_image_range().second;
    BDS_SEH_TRY
        const uintptr_t vt = *static_cast<const uintptr_t *>(obj);
        if (vt - base >= size || (vt & 7u) != 0u) return false;
        const uintptr_t fn = *reinterpret_cast<const uintptr_t *>(vt + slot * sizeof(void *));
        return fn - base < size;
    BDS_SEH_CATCH_FALSE
#else
    (void)slot;
    return obj != nullptr;
#endif
}

/* The block's BlockType is a live object of the game with the function that tells its shape. */
static bool gdk_has_game_block_type_raw(const void *block) noexcept {
    if (block == nullptr) return false;
    BDS_SEH_TRY
        return gdk_has_game_vtable_raw(*reinterpret_cast<const void *const *>(static_cast<const uint8_t *>(block) + 0x68), 10u);
    BDS_SEH_CATCH_FALSE
}

static bool gdk_is_dimension_vtable_raw(void *cand_dim) noexcept {
    if (!cand_dim) return false;
    BDS_SEH_TRY
        void **dvt = *reinterpret_cast<void ***>(cand_dim);
        if (!dvt) return false;
        const uint8_t *fn68 = static_cast<const uint8_t *>(dvt[0x68 / 8]);
        if (!fn68) return false;
        /* Dimension::getBlockSourceFromMainChunkSource: `mov rax, [rcx+0xf0]; ret` */
        return fn68[0] == 0x48u && fn68[1] == 0x8Bu && fn68[2] == 0x81u &&
               fn68[3] == 0xF0u && fn68[4] == 0x00u && fn68[5] == 0x00u &&
               fn68[6] == 0x00u && fn68[7] == 0xC3u;
    BDS_SEH_CATCH_FALSE
}

struct GdkWeakRef16 {
    void *ptr;
    void *ctrl;
};

/* The Dimension the renderer draws: LevelRendererPlayer (+0x980) -> its BlockSource (+0x30) -> Dimension.
 * Only for comparing: it can be gone a moment later. */
static const void *gdk_drawn_dimension_raw(const void *ci) noexcept {
    if (!ci) return nullptr;
#ifdef _MSC_VER
    __try {
#endif
        const auto *lr = *reinterpret_cast<const uint8_t *const *>(static_cast<const uint8_t *>(ci) + 0x1f0);
        const auto *lrp = lr ? *reinterpret_cast<const uint8_t *const *>(lr + 0x488) : nullptr;
        const auto *region = lrp ? *reinterpret_cast<const uint8_t *const *>(lrp + 0x980) : nullptr;
        if (!gdk_has_game_vtable_raw(region, 0x10 / 8)) return nullptr;
        return *reinterpret_cast<const void *const *>(region + 0x30);
#ifdef _MSC_VER
    } __except (EXCEPTION_EXECUTE_HANDLER) {
        return nullptr;
    }
#endif
}

/* The dimension the player was in when it was last known for sure (Bedrock's numbering). */
static std::atomic<int32_t> g_gdk_last_dimension{0};

/* Reads the player's active client Dimension* & BlockSource* directly from Level*
 * (returned by ClientInstance::vt[+0x470] and GameSession+0xd8 on GDK 1.26.7101.0)
 * via Level::getDimension (lvt[+0x030], verified @ 0x142af7c60) ->
 * Dimension::getBlockSourceFromMainChunkSource (dvt[+0x68], verified @ 0x006795e0). */
/* The client keeps the Overworld around while the player is somewhere else, so several dimensions can exist. */
bool gdk_read_level_dim_and_bs_raw(const void *ci, void *level, int32_t *out_marrow_dim, void **out_bs,
                                   GdkClientLiveState *weather) noexcept {
    if (!level || !out_marrow_dim || !out_bs) return false;
    *out_marrow_dim = 0;
    *out_bs = nullptr;
    BDS_SEH_TRY
        if (!gdk_has_game_vtable_raw(level, 0x30 / 8)) return false;
        void **lvt = *reinterpret_cast<void ***>(level);
        using LevelGetDimFn = GdkWeakRef16 *(*)(void *, GdkWeakRef16 *, int32_t);
        auto get_dim = reinterpret_cast<LevelGetDimFn>(lvt[0x30 / 8]);
        if (!get_dim) return false;

        const void *drawn = gdk_drawn_dimension_raw(ci);
        const int32_t last_dim = g_gdk_last_dimension.load(std::memory_order_relaxed);
        int best = 0;
        for (int32_t bds_dim = 0; bds_dim <= 2; ++bds_dim) {
            GdkWeakRef16 wref{nullptr, nullptr};
            get_dim(level, &wref, bds_dim);
            void *dim = wref.ptr;
            void *ctrl = wref.ctrl;
            const int rank = (dim == drawn) ? 3 : (bds_dim == last_dim) ? 2 : 1;
            if (dim != nullptr && rank > best && gdk_is_dimension_vtable_raw(dim)) {
                void **dvt = *reinterpret_cast<void ***>(dim);
                using DimGetBsFn = void *(*)(void *);
                auto get_bs = reinterpret_cast<DimGetBsFn>(dvt[0x68 / 8]);
                void *bs = get_bs ? get_bs(dim) : nullptr;
                if (gdk_has_game_vtable_raw(bs, 0x10 / 8)) {
                    *out_marrow_dim = bds_dim_to_marrow_dim(bds_dim);
                    *out_bs = bs;
                    best = rank;
                    if (rank == 3) g_gdk_last_dimension.store(bds_dim, std::memory_order_relaxed);
                    /* Dimension -> Weather: both levels ease between 0 and 1 while the weather turns. */
                    const auto *sky = *reinterpret_cast<const uint8_t *const *>(static_cast<const uint8_t *>(dim) + 0x1e8);
                    if (weather != nullptr) weather->rain_level = weather->thunder_level = 0.0f;
                    if (weather != nullptr && sky != nullptr) {
                        const float rain = *reinterpret_cast<const float *>(sky + 0x38);
                        const float lightning = *reinterpret_cast<const float *>(sky + 0x44);
                        if (rain >= 0.0f && rain <= 1.0f) weather->rain_level = rain;
                        if (lightning >= 0.0f && lightning <= 1.0f) weather->thunder_level = lightning;
                    }
                }
            }
            /* Release the weak reference incremented by Level::getDimension (`lock inc [ctrl+0xc]`). */
            if (ctrl != nullptr) {
                auto *weak_cnt = reinterpret_cast<volatile long *>(static_cast<uint8_t *>(ctrl) + 0x0c);
#ifdef _WIN32
                if (InterlockedDecrement(weak_cnt) == 0) {
                    void **cvt = *reinterpret_cast<void ***>(ctrl);
                    using DeleteThisFn = void (*)(void *);
                    if (cvt && cvt[1]) reinterpret_cast<DeleteThisFn>(cvt[1])(ctrl);
                }
#else
                if (__sync_sub_and_fetch(weak_cnt, 1) == 0) {
                    void **cvt = *reinterpret_cast<void ***>(ctrl);
                    using DeleteThisFn = void (*)(void *);
                    if (cvt && cvt[1]) reinterpret_cast<DeleteThisFn>(cvt[1])(ctrl);
                }
#endif
            }
        }
        return best != 0;
    BDS_SEH_CATCH_FALSE
}

/* Fallback LocalPlayer -> Dimension* -> BlockSource* probe for ServerPlayer/Actor pointers. */
bool gdk_read_lp_dim_and_bs_raw(void *lp, int32_t *out_marrow_dim, void **out_bs) noexcept {
    if (!lp || !out_marrow_dim || !out_bs) return false;
    *out_marrow_dim = 0;
    *out_bs = nullptr;
    BDS_SEH_TRY
        const auto *p = static_cast<const uint8_t *>(lp);
        void *dim = *reinterpret_cast<void *const *>(p + 0x1f0);
        if (!gdk_is_dimension_vtable_raw(dim)) return false;
        void **dvt = *reinterpret_cast<void ***>(dim);
        using DimGetIdFn = void (*)(void *, int32_t *);
        using DimGetBsFn = void *(*)(void *);
        int32_t bds_dim = 0;
        auto get_id = reinterpret_cast<DimGetIdFn>(dvt[0x18 / 8]);
        auto get_bs = reinterpret_cast<DimGetBsFn>(dvt[0x68 / 8]);
        if (get_id) get_id(dim, &bds_dim);
        *out_marrow_dim = bds_dim_to_marrow_dim(bds_dim);
        if (get_bs) *out_bs = get_bs(dim);
        if (!gdk_has_game_vtable_raw(*out_bs, 0x10 / 8)) *out_bs = nullptr;
        return *out_bs != nullptr;
    BDS_SEH_CATCH_FALSE
}

/* Level::getHitResult() on GDK 1.26.7101.0: slot 335 (+0xa78), `mov rax, [rcx+0x1e8]; ret`.
 * HitResult layout (0x88 B): +0x18 mType (0=TILE, 1=ENTITY, 2=ENTITY_OUT_OF_RANGE, 3=NO_HIT),
 * +0x1c mFacing (0..5), +0x20 mBlock (3x i32), +0x2c mPos (3x f32). */
bool gdk_read_hit_result_raw(void *level, GdkClientLiveState *out) noexcept {
    if (!level || !out) return false;
    out->target_kind = 0u;
    out->target_face = 255u;
    out->target_bx = out->target_by = out->target_bz = 0;
    out->target_x = out->target_y = out->target_z = 0.0;
    out->target_entity = 0ULL;
    out->target_block_state_id = 0u;
    BDS_SEH_TRY
        if (!gdk_has_game_vtable_raw(level, 0xa78 / 8)) return false;
        void **lvt = *reinterpret_cast<void ***>(level);
        const auto *fn = static_cast<const uint8_t *>(lvt[0xa78 / 8]);
        if (!fn) return false;
        /* Verify Level::getHitResult: `mov rax, [rcx+0x1e8]; ret` */
        if (fn[0] != 0x48u || fn[1] != 0x8Bu || fn[2] != 0x81u ||
            fn[3] != 0xE8u || fn[4] != 0x01u || fn[5] != 0x00u ||
            fn[6] != 0x00u || fn[7] != 0xC3u) {
            return false;
        }
        const auto *hr = *reinterpret_cast<const uint8_t *const *>(static_cast<const uint8_t *>(level) + 0x1e8);
        if (!hr) return false;
        const int32_t mtype = *reinterpret_cast<const int32_t *>(hr + 0x18);
        const uint8_t mface = hr[0x1c];
        const float hx = *reinterpret_cast<const float *>(hr + 0x2c);
        const float hy = *reinterpret_cast<const float *>(hr + 0x30);
        const float hz = *reinterpret_cast<const float *>(hr + 0x34);
        if (mtype == 0) {
            /* HitResultType::TILE -> TARGET_BLOCK */
            out->target_kind = 1u;
            out->target_face = (mface < 6u) ? mface : 255u;
            out->target_bx = *reinterpret_cast<const int32_t *>(hr + 0x20);
            out->target_by = *reinterpret_cast<const int32_t *>(hr + 0x24);
            out->target_bz = *reinterpret_cast<const int32_t *>(hr + 0x28);
            if (std::isfinite(hx) && std::isfinite(hy) && std::isfinite(hz)) {
                out->target_x = static_cast<double>(hx);
                out->target_y = static_cast<double>(hy);
                out->target_z = static_cast<double>(hz);
            }
            return true;
        }
        if (mtype == 1) {
            /* HitResultType::ENTITY -> TARGET_ENTITY */
            out->target_kind = 2u;
            out->target_face = 255u;
            if (std::isfinite(hx) && std::isfinite(hy) && std::isfinite(hz)) {
                out->target_x = static_cast<double>(hx);
                out->target_y = static_cast<double>(hy);
                out->target_z = static_cast<double>(hz);
            }
            return true;
        }
        return true;
    BDS_SEH_CATCH_FALSE
}

/* Level +0x258 on GDK 1.26.7101.0: the level ID, a std::string. A server sends the name of its world folder. */
bool gdk_read_level_id_raw(const void *level, char (&out)[96]) noexcept {
    out[0] = '\0';
    if (!level) return false;
    BDS_SEH_TRY
        const auto *s = static_cast<const uint8_t *>(level) + 0x258;
        const uint64_t len = *reinterpret_cast<const uint64_t *>(s + 0x10);
        const uint64_t cap = *reinterpret_cast<const uint64_t *>(s + 0x18);
        if (len == 0u || len > cap || cap < 15u || cap > 4096u) return false;
        const char *text = cap > 15u ? *reinterpret_cast<const char *const *>(s) : reinterpret_cast<const char *>(s);
        const size_t n = static_cast<size_t>(std::min<uint64_t>(len, sizeof(out) - 1u));
        std::memcpy(out, text, n);
        out[n] = '\0';
        return true;
    BDS_SEH_CATCH_FALSE
}

/* Reads the time of day from the world's clock. Each dimension can have its own named clock, and `time set` and the
 * daylight cycle move that one; Level::getTime only returns an old field that stays behind. Path on GDK 1.26.7101.0:
 * Level (+0x80 "ready" flag, +0x90) -> LevelData (+0x360) -> clocks, a vector of {owner, clock} pairs at +0x20.
 * A clock starts with its name (HashedString, text at +0x08, length at +0x18) and has the time in ticks at +0x38. */
bool gdk_read_day_time_raw(void *level, uint64_t *out_day_time) noexcept {
    if (!level || !out_day_time) return false;
    static constexpr char kName[] = "minecraft:overworld";
    BDS_SEH_TRY
        const auto *lp = static_cast<const uint8_t *>(level);
        const uint8_t *ready = *reinterpret_cast<const uint8_t *const *>(lp + 0x80);
        if (!ready || *ready == 0u) return false;
        const uint8_t *data = *reinterpret_cast<const uint8_t *const *>(lp + 0x90);
        if (!data) return false;
        const uint8_t *clocks = *reinterpret_cast<const uint8_t *const *>(data + 0x360);
        if (!gdk_has_game_vtable_raw(clocks, 0)) return false;
        const auto *it = *reinterpret_cast<const uint8_t *const *const *>(clocks + 0x20);
        const auto *end = *reinterpret_cast<const uint8_t *const *const *>(clocks + 0x28);
        for (int i = 0; i < 16 && it && it + 2 <= end; ++i, it += 2) {
            const uint8_t *clock = it[1];
            if (!clock || *reinterpret_cast<const uint64_t *>(clock + 0x18) != sizeof(kName) - 1u) continue;
            const bool on_heap = *reinterpret_cast<const uint64_t *>(clock + 0x20) > 15u;
            const char *name = on_heap ? *reinterpret_cast<const char *const *>(clock + 0x08)
                                       : reinterpret_cast<const char *>(clock + 0x08);
            if (!name || std::memcmp(name, kName, sizeof(kName) - 1u) != 0) continue;
            *out_day_time = static_cast<uint64_t>(std::max(*reinterpret_cast<const int32_t *>(clock + 0x38), 0));
            return true;
        }
        return false;
    BDS_SEH_CATCH_FALSE
}

bool gdk_send_script_msg_to_server_raw(
    void *ci, const char *msg_id, size_t id_len,
    const char *msg_val, size_t val_len,
    ScriptMsgPktCtorFn ctor_fn, ScriptMsgPktDtorFn dtor_fn
) noexcept {
    if (!ci || !msg_id || id_len == 0u || id_len >= 16u || !msg_val || !ctor_fn || !dtor_fn) {
        return false;
    }
    BDS_SEH_TRY
        /* ClientInstance + 0x1e0 is GameSession/Minecraft; +0xd8 is Level* (verified in CI slot[37]). */
        const auto *cip = static_cast<const uint8_t *>(ci);
        const uint8_t *game_sess = *reinterpret_cast<const uint8_t *const *>(cip + 0x1e0);
        if (!game_sess) return false;
        void *level = *reinterpret_cast<void *const *>(game_sess + 0xd8);
        if (!level) return false;
        void **lvt = *reinterpret_cast<void ***>(level);
        using GetSenderFn = void *(*)(void *);
        auto get_sender = reinterpret_cast<GetSenderFn>(lvt[0xa40 / 8]);
        if (!get_sender) return false;
        void *sender = get_sender(level);
        if (!sender) return false;
        void **svt = *reinterpret_cast<void ***>(sender);
        using SendToSrvFn = void (*)(void *, void *);
        auto send_fn = reinterpret_cast<SendToSrvFn>(svt[0x10 / 8]);
        if (!send_fn) return false;

        alignas(16) uint8_t empty_pair[64]{};
        *reinterpret_cast<uint64_t *>(empty_pair + 0x18) = 15ULL;
        *reinterpret_cast<uint64_t *>(empty_pair + 0x38) = 15ULL;

        alignas(16) uint8_t pkt[0x80]{};
        ctor_fn(pkt, empty_pair);

        std::memcpy(pkt + 0x30, msg_id, id_len);
        pkt[0x30 + id_len] = '\0';
        *reinterpret_cast<uint64_t *>(pkt + 0x40) = id_len;
        *reinterpret_cast<uint64_t *>(pkt + 0x48) = 15ULL;

        if (val_len < 16u) {
            if (val_len > 0u) std::memcpy(pkt + 0x50, msg_val, val_len);
            pkt[0x50 + val_len] = '\0';
            *reinterpret_cast<uint64_t *>(pkt + 0x60) = val_len;
            *reinterpret_cast<uint64_t *>(pkt + 0x68) = 15ULL;
        } else {
            *reinterpret_cast<const char **>(pkt + 0x50) = msg_val;
            *reinterpret_cast<uint64_t *>(pkt + 0x60) = val_len;
            *reinterpret_cast<uint64_t *>(pkt + 0x68) = val_len;
        }

        send_fn(sender, pkt);

        std::memset(pkt + 0x30, 0, 0x40);
        *reinterpret_cast<uint64_t *>(pkt + 0x48) = 15ULL;
        *reinterpret_cast<uint64_t *>(pkt + 0x68) = 15ULL;
        dtor_fn(pkt, 0u);
        return true;
    BDS_SEH_CATCH_FALSE
}

bool gdk_inject_json_marrow_proto_raw(
    void *json_val, JsonValCtorI64Fn ctor_fn, JsonValIndexCstrFn idx_fn,
    JsonValAssignFn assign_fn, JsonValDtorFn dtor_fn
) noexcept {
    if (!json_val || !ctor_fn || !idx_fn || !assign_fn || !dtor_fn) return false;
    BDS_SEH_TRY
        /* Verify Json::Value is an objectValue (type == 7 at +0x08) before mutating. */
        if (static_cast<const uint8_t *>(json_val)[8] != 7u) return false;
        alignas(16) uint8_t one_val[32]{};
        ctor_fn(one_val, static_cast<int64_t>(MARROW_BEDROCK_PROTO_VERSION));
        void *slot = idx_fn(json_val, "MarrowProto");
        if (slot != nullptr) {
            assign_fn(slot, one_val);
        }
        dtor_fn(one_val);
        return slot != nullptr;
    BDS_SEH_CATCH_FALSE
}

std::string normalize_bedrock_entity_id(const std::string &raw) {
    if (raw == "minecraft:xp_orb") return "minecraft:experience_orb";
    if (raw == "minecraft:zombie_pigman") return "minecraft:zombified_piglin";
    return raw;
}

std::string normalize_bedrock_block_id(const std::string &raw) {
    if (raw == "minecraft:beetroot") return "minecraft:beetroots";
    if (raw == "minecraft:reeds") return "minecraft:sugar_cane";
    if (raw == "minecraft:grass") return "minecraft:grass_block";
    if (raw == "minecraft:tallgrass") return "minecraft:short_grass";
    if (raw == "minecraft:double_plant") return "minecraft:tall_grass";
    if (raw == "minecraft:yellow_flower") return "minecraft:dandelion";
    if (raw == "minecraft:red_flower") return "minecraft:poppy";
    if (raw == "minecraft:snow_layer") return "minecraft:snow";
    if (raw == "minecraft:leaves") return "minecraft:oak_leaves";
    if (raw == "minecraft:leaves2") return "minecraft:acacia_leaves";
    if (raw == "minecraft:flowing_water") return "minecraft:water";
    if (raw == "minecraft:flowing_lava") return "minecraft:lava";
    if (raw == "minecraft:waterlily") return "minecraft:lily_pad";
    return raw;
}

std::string strip_state_props(const std::string &canonical_state) {
    size_t br = canonical_state.find('[');
    return (br == std::string::npos) ? canonical_state : canonical_state.substr(0, br);
}

/* Looks up packed ENT_CAT_* byte for an entity ID from default_vanilla_entity_registry(). */
uint8_t lookup_entity_packed_category(const std::string &canonical_entity_id) {
    static const auto kReg = BdsStateStore::default_vanilla_entity_registry();
    for (const auto &kv : kReg) {
        if (kv.first == canonical_entity_id) return kv.second;
    }
    /* Conservative fallback: unknown hostile-like mob -> MONSTER (0x40), else MISC. */
    return 0x40u;
}

struct BdsTreeNodeView {
    const void *left;
    const void *right;
    uint8_t     is_nil;
    const void *legacy;
    const void *default_block;
    char        name[128];
    size_t      name_len;
};

bool bds_read_registry_root_raw(const void *reg_map, const void **out_root) noexcept {
    if (!reg_map || !out_root) return false;
    *out_root = nullptr;
    BDS_SEH_TRY
        const void *head = *reinterpret_cast<const void *const *>(reg_map);
        if (!head) return false;
        *out_root = *reinterpret_cast<const void *const *>(static_cast<const uint8_t *>(head) + 0x08);
        return *out_root != nullptr;
    BDS_SEH_CATCH_FALSE
}

bool bds_read_registry_node_raw(const void *node, BdsTreeNodeView *out) noexcept {
    if (!node || !out) return false;
    std::memset(out, 0, sizeof(*out));
    BDS_SEH_TRY
        const auto *n = static_cast<const uint8_t *>(node);
        out->is_nil = n[0x19];
        if (out->is_nil != 0u) return true;
        out->left  = *reinterpret_cast<const void *const *>(n + 0x00);
        out->right = *reinterpret_cast<const void *const *>(n + 0x10);
        out->legacy = *reinterpret_cast<const void *const *>(n + 0x58);
        if (out->legacy) {
            out->default_block = *reinterpret_cast<const void *const *>(static_cast<const uint8_t *>(out->legacy) + 0x240);
        }
        bds_read_hashed_string_raw(n + 0x20, out->name, sizeof(out->name), &out->name_len);
        return true;
    BDS_SEH_CATCH_FALSE
}

void detour_mc_game_ontick(void *game_this) {
    if (g_orig_mc_game_ontick != nullptr) {
        g_orig_mc_game_ontick(game_this);
    }
    if (g_bds_stopping.load(std::memory_order_acquire) ||
        BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        return;
    }
    auto *cb = g_active_bds_cb.load(std::memory_order_acquire);
    if (cb != nullptr && cb->on_client_tick) {
        try {
            uint64_t t = g_gdk_tick_counter.fetch_add(1u, std::memory_order_relaxed) + 1u;
            cb->on_client_tick(t, 0.0f);
        } catch (...) {
            /* Never allow C++ exceptions to unwind into Minecraft.Windows.exe frames. */
        }
    }
}

void detour_level_tick(void *level_this) {
    if (g_orig_level_tick != nullptr) {
        g_orig_level_tick(level_this);
    }
    if (g_bds_stopping.load(std::memory_order_acquire) ||
        BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        return;
    }
    auto *cb = g_active_bds_cb.load(std::memory_order_acquire);
    if (cb != nullptr && cb->on_server_tick) {
        try {
            uint64_t t = g_bds_tick_counter.fetch_add(1u, std::memory_order_relaxed) + 1u;
            cb->on_server_tick(t, 0);
        } catch (...) {
            /* Never allow C++ exceptions to unwind into BDS engine frames. */
        }
    }
}

bool detour_dedicated_stop(void *server_this) {
    g_bds_stopping.store(true, std::memory_order_release);
    auto *cb = g_active_bds_cb.load(std::memory_order_acquire);
    if (cb != nullptr && cb->on_world_save) {
        try {
            cb->on_world_save();
        } catch (...) {
        }
    }
    if (g_orig_dedicated_stop != nullptr) {
        return g_orig_dedicated_stop(server_this);
    }
    return true;
}

void detour_pack_repo_init(void *repo_this) {
    if (g_orig_pack_repo_init != nullptr) {
        g_orig_pack_repo_init(repo_this);
    }
}

void detour_player_join(void *snh_this, const void *net_id, const void *cert) {
    if (g_orig_player_join != nullptr) {
        g_orig_player_join(snh_this, net_id, cert);
    }
    if (g_bds_stopping.load(std::memory_order_acquire) ||
        BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        return;
    }
    auto *cb = g_active_bds_cb.load(std::memory_order_acquire);
    if (cb != nullptr && cb->on_player_join) {
        try {
            BedrockPlayerState p{};
            p.entity_id = g_synthetic_player_seq.fetch_add(1u, std::memory_order_relaxed);
            p.uuid_hi = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(net_id));
            p.uuid_lo = p.entity_id;
            p.name = "BedrockPlayer#" + std::to_string(p.entity_id);
            cb->on_player_join(p);
        } catch (...) {
        }
    }
}

void detour_player_leave(void *snh_this, void *server_player, bool skip_msg) {
    if (!g_bds_stopping.load(std::memory_order_acquire) &&
        !BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                spi->handle_live_player_leave_ptr(server_player);
            } catch (...) {
            }
        }
    }
    if (g_orig_player_leave != nullptr) {
        g_orig_player_leave(snh_this, server_player, skip_msg);
    }
}

void detour_server_player_tick_world(void *server_player, const void *tick_ptr) {
    if (g_orig_sp_tick_world != nullptr) {
        g_orig_sp_tick_world(server_player, tick_ptr);
    }
    if (g_bds_stopping.load(std::memory_order_acquire) ||
        BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        return;
    }
    if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
        try {
            spi->handle_live_player_tick(server_player);
        } catch (...) {
        }
    }
}

int32_t detour_item_use_tx_handle(void *tx_this, void *player, bool is_sender_authority) {
    if (!g_bds_stopping.load(std::memory_order_acquire) &&
        !BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                bool cancel = false;
                int32_t rc = spi->handle_live_item_use_tx(tx_this, player, is_sender_authority, cancel);
                if (cancel) {
                    return rc;
                }
            } catch (...) {
            }
        }
    }
    if (g_orig_item_use_tx != nullptr) {
        return g_orig_item_use_tx(tx_this, player, is_sender_authority);
    }
    return 0;
}

void detour_xp_orb_player_touch(void *orb, void *player) {
    if (!g_bds_stopping.load(std::memory_order_acquire) &&
        !BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                if (spi->handle_live_xp_orb_player_touch(orb, player)) {
                    return; /* Cancelled by Clumps: vanilla pickup suppressed */
                }
            } catch (...) {
            }
        }
    }
    if (g_orig_xp_orb_player_touch != nullptr) {
        g_orig_xp_orb_player_touch(orb, player);
    }
}

bool detour_xp_orb_try_merge(void *bs, const float *pos, int32_t xp_val) {
    if (!g_bds_stopping.load(std::memory_order_acquire) &&
        !BedrockHostRuntime::is_in_host_upcall_on_this_thread() && pos != nullptr) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                if (spi->handle_live_xp_orb_try_merge(bs, pos, xp_val)) {
                    return true; /* Claimed/merged by Clumps: skip spawning duplicate orb */
                }
            } catch (...) {
            }
        }
    }
    if (g_orig_xp_orb_try_merge != nullptr) {
        return g_orig_xp_orb_try_merge(bs, pos, xp_val);
    }
    return false;
}

void *detour_spawner_spawn_mob(
    void *spawner, void *bs, const void *actor_def_id, void *spawner_actor,
    const float *pos, bool natural_spawn, bool surface, bool from_spawner
) {
    if (!g_bds_stopping.load(std::memory_order_acquire) &&
        !BedrockHostRuntime::is_in_host_upcall_on_this_thread() && pos != nullptr) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                if (spi->handle_live_spawner_spawn_mob(bs, actor_def_id, pos, natural_spawn, from_spawner)) {
                    return nullptr; /* Vetoed by Torchmaster/mod HOOK_ENTITY_SPAWN */
                }
            } catch (...) {
            }
        }
    }
    if (g_orig_spawner_spawn_mob != nullptr) {
        return g_orig_spawner_spawn_mob(spawner, bs, actor_def_id, spawner_actor, pos, natural_spawn, surface, from_spawner);
    }
    return nullptr;
}

bool detour_bs_set_block(
    void *bs, const BdsBlockPos *pos, const void *blk,
    int32_t update_flags, const void *sync_msg, const void *update_ctx
) {
    int32_t dim = 0;
    uint32_t old_dense = 0u;
    uint32_t new_dense = 0u;
    bool dispatched = false;
    if (!g_in_marrow_set_block &&
        !g_bds_stopping.load(std::memory_order_acquire) &&
        !BedrockHostRuntime::is_in_host_upcall_on_this_thread() &&
        bs != nullptr && pos != nullptr) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                if (spi->handle_live_bs_set_block_pre(bs, pos->x, pos->y, pos->z, blk, update_flags,
                                                      dim, old_dense, new_dense)) {
                    return false; /* Cancelled by mod HOOK_BLOCK_PLACE / HOOK_BLOCK_BREAK */
                }
                dispatched = (old_dense != new_dense);
            } catch (...) {
            }
        }
    }
    bool ok = false;
    if (g_orig_bs_set_block != nullptr) {
        ok = g_orig_bs_set_block(bs, pos, blk, update_flags, sync_msg, update_ctx);
    }
    if (ok && dispatched && pos != nullptr) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                spi->handle_live_bs_set_block_post(dim, pos->x, pos->y, pos->z, new_dense);
            } catch (...) {
            }
        }
    }
    return ok;
}

void detour_login_packet_handle(
    void *snh, const void *net_id, const void *login_pkt_sp,
    const void *auth_info, const void *mess_token
) {
    if (!g_bds_stopping.load(std::memory_order_acquire) &&
        !BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                spi->handle_live_login_packet(snh, net_id, login_pkt_sp);
            } catch (...) {
            }
        }
    }
    if (g_orig_login_packet_handle != nullptr) {
        g_orig_login_packet_handle(snh, net_id, login_pkt_sp, auth_info, mess_token);
    }
}

void *detour_script_msg_pkt_read(void *pkt_this, void *result_out, void *stream) {
    void *ret = g_orig_script_msg_pkt_read ? g_orig_script_msg_pkt_read(pkt_this, result_out, stream) : result_out;
    if (!g_bds_stopping.load(std::memory_order_acquire) &&
        !BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                spi->handle_live_script_message_read(pkt_this);
            } catch (...) {
            }
        }
    }
    return ret;
}

void detour_mc_game_update_graphics(void *game_this, const void *not_null_ci_ptr, const void *timer) {
    if (!g_bds_stopping.load(std::memory_order_acquire) &&
        !BedrockHostRuntime::is_in_host_upcall_on_this_thread()) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            try {
                spi->handle_live_gdk_update_graphics(not_null_ci_ptr);
            } catch (...) {
            }
        }
    }
    if (g_orig_mc_game_update_graphics != nullptr) {
        g_orig_mc_game_update_graphics(game_this, not_null_ci_ptr, timer);
    }
    if (!g_bds_stopping.load(std::memory_order_acquire)) {
        if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
            spi->record_live_gdk_frame_camera(not_null_ci_ptr);
        }
    }
}

void *detour_webtoken_create_from_data(void *out_opt_token, const void *json_val, const void *priv_key) {
#ifdef _MSC_VER
    const uintptr_t ret_addr = reinterpret_cast<uintptr_t>(_ReturnAddress());
#elif defined(__GNUC__) || defined(__clang__)
    const uintptr_t ret_addr = reinterpret_cast<uintptr_t>(__builtin_return_address(0));
#else
    const uintptr_t ret_addr = 0u;
#endif
    const bool from_conn_req = (g_conn_req_create_addr != 0u &&
                                ret_addr >= g_conn_req_create_addr &&
                                ret_addr < g_conn_req_create_addr + 0x2000u);
    if (from_conn_req && json_val != nullptr &&
        !g_bds_stopping.load(std::memory_order_acquire)) {
        if (gdk_inject_json_marrow_proto_raw(const_cast<void *>(json_val),
                                             g_json_val_ctor_i64, g_json_val_index_cstr,
                                             g_json_val_assign, g_json_val_dtor)) {
            if (auto *spi = g_active_bds_spi.load(std::memory_order_acquire)) {
                spi->record_gdk_jwt_injection();
            }
            std::fprintf(stderr, "[marrow-gdk] injected MarrowProto=%u into live LoginPacket clientData JWT\n",
                         static_cast<unsigned>(MARROW_BEDROCK_PROTO_VERSION));
        }
    }
    return g_orig_webtoken_create_from_data
        ? g_orig_webtoken_create_from_data(out_opt_token, json_val, priv_key)
        : out_opt_token;
}

/* Mixes (dim, x, y, z) into a deterministic 64-bit coordinate key. */
uint64_t hash_block_pos(int32_t dim, int32_t x, int32_t y, int32_t z) noexcept {
    int32_t coords[4] = {dim, x, y, z};
    return marrow_xxh64(coords, sizeof(coords), 0x424C4B504F533031ULL);
}

std::string extract_manifest_version_json(const std::vector<VirtualPackEntry> &files) {
    for (const auto &f : files) {
        if (f.rel_path != "manifest.json" || f.bytes.empty()) continue;
        std::string s(reinterpret_cast<const char *>(f.bytes.data()), f.bytes.size());
        size_t pos = s.find("\"version\"");
        if (pos == std::string::npos) break;
        size_t lb = s.find('[', pos);
        size_t rb = (lb != std::string::npos) ? s.find(']', lb) : std::string::npos;
        if (lb != std::string::npos && rb != std::string::npos && rb > lb + 1u && (rb - lb) < 32u) {
            return s.substr(lb, rb - lb + 1u);
        }
        break;
    }
    return "[1,0,0]";
}

bool append_uuid_to_pack_json(const fs::path &json_path, const std::string &uuid,
                              const std::string &ver_json, std::string &err_out) {
    if (uuid.empty()) return true;
    const std::string use_ver = ver_json.empty() ? "[1,0,0]" : ver_json;
    std::vector<std::pair<std::string, std::string>> entries;
    if (fs::exists(json_path)) {
        std::ifstream ifs(json_path, std::ios::binary);
        std::ostringstream oss;
        oss << ifs.rdbuf();
        std::string existing = oss.str();
        size_t scan = 0;
        while (scan < existing.size()) {
            size_t pid_k = existing.find("\"pack_id\"", scan);
            if (pid_k == std::string::npos) break;
            size_t q1 = existing.find('"', existing.find(':', pid_k) + 1u);
            if (q1 == std::string::npos) break;
            size_t q2 = existing.find('"', q1 + 1u);
            if (q2 == std::string::npos) break;
            std::string id = existing.substr(q1 + 1u, q2 - q1 - 1u);
            std::string ver = "[1,0,0]";
            size_t obj_end = existing.find('}', q2);
            size_t ver_k = existing.find("\"version\"", q2);
            if (ver_k != std::string::npos && (obj_end == std::string::npos || ver_k < obj_end)) {
                size_t lb = existing.find('[', ver_k);
                size_t rb = (lb != std::string::npos) ? existing.find(']', lb) : std::string::npos;
                if (lb != std::string::npos && rb != std::string::npos && rb > lb + 1u && (rb - lb) < 32u) {
                    ver = existing.substr(lb, rb - lb + 1u);
                }
            }
            if (!id.empty()) {
                bool dup = false;
                for (auto &kv : entries) {
                    if (kv.first == id) { kv.second = ver; dup = true; break; }
                }
                if (!dup) entries.emplace_back(std::move(id), std::move(ver));
            }
            scan = (obj_end != std::string::npos) ? (obj_end + 1u) : (q2 + 1u);
        }
    }

    bool updated = false;
    for (auto &kv : entries) {
        if (kv.first == uuid) {
            if (kv.second == use_ver) return true; /* Already up to date */
            kv.second = use_ver;
            updated = true;
            break;
        }
    }
    if (!updated) {
        entries.emplace_back(uuid, use_ver);
    }

    std::string out_json = "[\n";
    for (size_t i = 0; i < entries.size(); ++i) {
        out_json += "  {\"pack_id\":\"" + entries[i].first + "\",\"version\":" + entries[i].second + "}";
        if (i + 1u < entries.size()) out_json += ",";
        out_json += "\n";
    }
    out_json += "]\n";

    std::error_code ec;
    fs::create_directories(json_path.parent_path(), ec);
    fs::path tmp = json_path;
    tmp += ".tmp";
    {
        std::ofstream ofs(tmp, std::ios::binary | std::ios::trunc);
        if (!ofs) {
            err_out = "Failed to open pack activation JSON: " + tmp.string();
            return false;
        }
        ofs.write(out_json.data(), static_cast<std::streamsize>(out_json.size()));
        if (!ofs) {
            err_out = "Failed to write pack activation JSON: " + tmp.string();
            return false;
        }
    }
    fs::rename(tmp, json_path, ec);
    if (ec) {
        fs::remove(json_path, ec);
        ec.clear();
        fs::rename(tmp, json_path, ec);
        if (ec) {
            err_out = "Failed to rename pack activation JSON: " + ec.message();
            return false;
        }
    }
    return true;
}

bool ensure_bds_server_properties_require_packs(const std::string &server_dir) {
    if (server_dir.empty()) return true;
    fs::path props = fs::path(server_dir) / "server.properties";
    std::error_code ec;
    if (!fs::exists(props, ec)) return true;

    std::vector<std::string> lines;
    bool changed = false;
    bool saw_tex_req = false;
    {
        std::ifstream ifs(props, std::ios::binary);
        if (!ifs) return false;
        std::string line;
        while (std::getline(ifs, line)) {
            if (!line.empty() && line.back() == '\r') line.pop_back();
            if (line.rfind("texturepack-required=", 0) == 0) {
                saw_tex_req = true;
                if (line != "texturepack-required=true") {
                    line = "texturepack-required=true";
                    changed = true;
                }
            }
            lines.push_back(std::move(line));
        }
    }
    if (!saw_tex_req) {
        lines.push_back("texturepack-required=true");
        changed = true;
    }
    if (!changed) return true;

    fs::path tmp = props;
    tmp += ".tmp";
    {
        std::ofstream ofs(tmp, std::ios::binary | std::ios::trunc);
        if (!ofs) return false;
        for (const auto &l : lines) {
            ofs << l << "\n";
        }
        if (!ofs) return false;
    }
    fs::rename(tmp, props, ec);
    if (ec) {
        fs::remove(props, ec);
        ec.clear();
        fs::rename(tmp, props, ec);
    }
    return !ec;
}

} /* namespace */

/* ---------------------------------------------------------------------------
 * BdsStateStore
 * --------------------------------------------------------------------------- */

uint64_t BdsStateStore::pack_block_key(int32_t dim, int32_t x, int32_t y, int32_t z) noexcept {
    return hash_block_pos(dim, x, y, z);
}

uint32_t BdsStateStore::get_block(int32_t dim, int32_t x, int32_t y, int32_t z) const {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = blocks_.find(pack_block_key(dim, x, y, z));
    return (it == blocks_.end()) ? 0u : it->second;
}

bool BdsStateStore::set_block(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t dense_state) {
    std::lock_guard<std::mutex> lk(mu_);
    uint64_t k = pack_block_key(dim, x, y, z);
    if (dense_state == 0u) {
        blocks_.erase(k);
    } else {
        blocks_[k] = dense_state;
    }
    return true;
}

uint8_t BdsStateStore::get_redstone(int32_t dim, int32_t x, int32_t y, int32_t z) const {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = redstone_.find(pack_block_key(dim, x, y, z));
    return (it == redstone_.end()) ? 0u : it->second;
}

void BdsStateStore::set_redstone(int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t power) {
    std::lock_guard<std::mutex> lk(mu_);
    uint64_t k = pack_block_key(dim, x, y, z);
    if (power == 0u) redstone_.erase(k);
    else redstone_[k] = std::min<uint8_t>(power, 15u);
}

BedrockLightSample BdsStateStore::get_light(int32_t dim, int32_t x, int32_t y, int32_t z) const {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = light_.find(pack_block_key(dim, x, y, z));
    return (it == light_.end()) ? BedrockLightSample{0u, 15u} : it->second;
}

void BdsStateStore::set_light(int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t block_l, uint8_t sky_l) {
    std::lock_guard<std::mutex> lk(mu_);
    light_[pack_block_key(dim, x, y, z)] = BedrockLightSample{
        static_cast<uint8_t>(std::min<uint8_t>(block_l, 15u)),
        static_cast<uint8_t>(std::min<uint8_t>(sky_l, 15u))
    };
}

BedrockRaycastHit BdsStateStore::raycast(
    int32_t dim, double ox, double oy, double oz,
    double dx, double dy, double dz, double max_dist
) const {
    BedrockRaycastHit res{};
    double len = std::sqrt(dx * dx + dy * dy + dz * dz);
    if (len < 1e-9 || max_dist <= 0.0) return res;
    dx /= len;
    dy /= len;
    dz /= len;

    /* 3D Amanatides-Woo voxel DDA over non-air placed blocks. */
    int32_t x = static_cast<int32_t>(std::floor(ox));
    int32_t y = static_cast<int32_t>(std::floor(oy));
    int32_t z = static_cast<int32_t>(std::floor(oz));

    int32_t step_x = (dx >= 0.0) ? 1 : -1;
    int32_t step_y = (dy >= 0.0) ? 1 : -1;
    int32_t step_z = (dz >= 0.0) ? 1 : -1;

    constexpr double INF = 1e30;
    double t_delta_x = (std::abs(dx) > 1e-12) ? std::abs(1.0 / dx) : INF;
    double t_delta_y = (std::abs(dy) > 1e-12) ? std::abs(1.0 / dy) : INF;
    double t_delta_z = (std::abs(dz) > 1e-12) ? std::abs(1.0 / dz) : INF;

    double next_x = (step_x > 0) ? (static_cast<double>(x + 1) - ox) : (ox - static_cast<double>(x));
    double next_y = (step_y > 0) ? (static_cast<double>(y + 1) - oy) : (oy - static_cast<double>(y));
    double next_z = (step_z > 0) ? (static_cast<double>(z + 1) - oz) : (oz - static_cast<double>(z));

    double t_max_x = (t_delta_x < INF) ? (next_x * t_delta_x) : INF;
    double t_max_y = (t_delta_y < INF) ? (next_y * t_delta_y) : INF;
    double t_max_z = (t_delta_z < INF) ? (next_z * t_delta_z) : INF;

    std::lock_guard<std::mutex> lk(mu_);
    double t = 0.0;
    uint8_t face = 1u; /* UP default */
    for (int iter = 0; iter < 1024 && t <= max_dist; ++iter) {
        auto it = blocks_.find(pack_block_key(dim, x, y, z));
        if (it != blocks_.end() && it->second != 0u) {
            res.hit = true;
            res.bx = x;
            res.by = y;
            res.bz = z;
            res.face = face;
            res.hit_x = ox + dx * t;
            res.hit_y = oy + dy * t;
            res.hit_z = oz + dz * t;
            res.block_state_id = it->second;
            return res;
        }
        if (t_max_x < t_max_y && t_max_x < t_max_z) {
            t = t_max_x;
            t_max_x += t_delta_x;
            x += step_x;
            face = (step_x > 0) ? 4u : 5u; /* WEST / EAST */
        } else if (t_max_y < t_max_z) {
            t = t_max_y;
            t_max_y += t_delta_y;
            y += step_y;
            face = (step_y > 0) ? 0u : 1u; /* DOWN / UP */
        } else {
            t = t_max_z;
            t_max_z += t_delta_z;
            z += step_z;
            face = (step_z > 0) ? 2u : 3u; /* NORTH / SOUTH */
        }
    }
    return res;
}

void BdsStateStore::upsert_player(const BedrockPlayerState &player) {
    std::lock_guard<std::mutex> lk(mu_);
    players_[player.entity_id] = player;
    if (player.marrow_proto_enabled) {
        peer_proto_[player.entity_id] = MARROW_BEDROCK_PROTO_VERSION;
    }
}

void BdsStateStore::remove_player(uint64_t player_id) {
    std::lock_guard<std::mutex> lk(mu_);
    players_.erase(player_id);
    peer_proto_.erase(player_id);
}

void BdsStateStore::clear_players() {
    std::lock_guard<std::mutex> lk(mu_);
    players_.clear();
    peer_proto_.clear();
}

std::optional<BedrockPlayerState> BdsStateStore::get_player(uint64_t player_id) const {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = players_.find(player_id);
    if (it == players_.end()) return std::nullopt;
    return it->second;
}

std::vector<BedrockPlayerState> BdsStateStore::list_players() const {
    std::lock_guard<std::mutex> lk(mu_);
    std::vector<BedrockPlayerState> out;
    out.reserve(players_.size());
    for (const auto &kv : players_) {
        out.push_back(kv.second);
    }
    std::sort(out.begin(), out.end(), [](const BedrockPlayerState &a, const BedrockPlayerState &b) {
        return a.entity_id < b.entity_id;
    });
    return out;
}

bool BdsStateStore::set_player_slot(uint64_t player_id, int32_t slot, const BedrockItemStack &stack) {
    if (slot < 0 || slot >= 42) return false;
    std::lock_guard<std::mutex> lk(mu_);
    auto it = players_.find(player_id);
    if (it == players_.end()) return false;
    it->second.slots[slot] = stack;
    return true;
}

bool BdsStateStore::set_player_motion(uint64_t player_id, double vx, double vy, double vz) {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = players_.find(player_id);
    if (it == players_.end()) return false;
    it->second.vx = vx;
    it->second.vy = vy;
    it->second.vz = vz;
    return true;
}

bool BdsStateStore::add_player_xp(uint64_t player_id, int32_t amount, bool is_levels) {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = players_.find(player_id);
    if (it == players_.end()) return false;
    if (is_levels) {
        it->second.xp_level = std::max(0, it->second.xp_level + amount);
    } else {
        it->second.xp_total = std::max(0, it->second.xp_total + amount);
    }
    return true;
}

bool BdsStateStore::set_player_xp_delay(uint64_t player_id, int32_t ticks) {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = players_.find(player_id);
    if (it == players_.end()) return false;
    it->second.take_xp_delay = std::max(0, ticks);
    return true;
}

bool BdsStateStore::absorb_xp_batch(uint64_t player_id, const std::vector<std::pair<int32_t, int32_t>> &buckets) {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = players_.find(player_id);
    if (it == players_.end()) return false;
    int64_t total = it->second.xp_total;
    for (const auto &b : buckets) {
        total += static_cast<int64_t>(b.first) * static_cast<int64_t>(b.second);
    }
    if (total < 0) total = 0;
    if (total > 0x7FFFFFFFLL) total = 0x7FFFFFFFLL;
    it->second.xp_total = static_cast<int32_t>(total);
    return true;
}

bool BdsStateStore::record_take_entity(uint64_t player_id, uint64_t /*entity_id*/, int32_t /*count*/) {
    std::lock_guard<std::mutex> lk(mu_);
    if (players_.find(player_id) == players_.end()) return false;
    ++take_entity_calls_;
    return true;
}

bool BdsStateStore::record_open_screen(uint64_t /*player_id*/, uint32_t screen_id, const std::string &title) {
    std::lock_guard<std::mutex> lk(mu_);
    last_opened_screen_id_ = screen_id;
    last_opened_screen_title_ = title;
    return true;
}

std::string BdsStateStore::last_opened_screen_title() const {
    std::lock_guard<std::mutex> lk(mu_);
    return last_opened_screen_title_;
}

void BdsStateStore::upsert_xp_orb(const BedrockXpOrb &orb) {
    std::lock_guard<std::mutex> lk(mu_);
    BedrockXpOrb norm = orb;
    norm.orb_id = bds_canonical_entity_id(orb.orb_id);
    if (norm.orb_id == 0ULL) return;
    xp_orbs_[norm.orb_id] = norm;
}

std::optional<BedrockXpOrb> BdsStateStore::get_xp_orb(uint64_t orb_id) const {
    std::lock_guard<std::mutex> lk(mu_);
    uint64_t key = bds_canonical_entity_id(orb_id);
    auto it = xp_orbs_.find(key);
    if (it == xp_orbs_.end()) return std::nullopt;
    return it->second;
}

bool BdsStateStore::set_xp_orb(uint64_t orb_id, uint32_t mask, int32_t value, int32_t count, int32_t age) {
    std::lock_guard<std::mutex> lk(mu_);
    uint64_t key = bds_canonical_entity_id(orb_id);
    auto it = xp_orbs_.find(key);
    if (it == xp_orbs_.end() || it->second.removed) return false;
    if ((mask & 1u) != 0u) it->second.value = value;
    if ((mask & 2u) != 0u) it->second.count = count;
    if ((mask & 4u) != 0u) it->second.age = age;
    return true;
}

uint64_t BdsStateStore::spawn_xp_orb(int32_t dim, double x, double y, double z, int32_t value) {
    std::lock_guard<std::mutex> lk(mu_);
    BedrockXpOrb orb{};
    orb.orb_id = bds_canonical_entity_id(next_orb_id_++);
    orb.dim = dim;
    orb.x = x;
    orb.y = y;
    orb.z = z;
    orb.value = value;
    orb.count = 1;
    xp_orbs_[orb.orb_id] = orb;
    return orb.orb_id;
}

void BdsStateStore::upsert_entity(const BedrockEntityInfo &info) {
    std::lock_guard<std::mutex> lk(mu_);
    BedrockEntityInfo norm = info;
    norm.entity_id = bds_canonical_entity_id(info.entity_id);
    if (norm.entity_id == 0ULL) return;
    entities_[norm.entity_id] = norm;
}

std::vector<BedrockEntityInfo> BdsStateStore::list_entities() const {
    std::lock_guard<std::mutex> lk(mu_);
    const uint64_t xp_hash = marrow_id_hash("minecraft:experience_orb");
    std::vector<BedrockEntityInfo> out;
    out.reserve(entities_.size() + xp_orbs_.size());
    for (const auto &kv : xp_orbs_) {
        const auto &o = kv.second;
        if (o.removed) continue;
        BedrockEntityInfo e{};
        e.entity_id = o.orb_id;
        e.type_hash = xp_hash;
        e.type_id = "minecraft:experience_orb";
        e.dim = o.dim;
        e.x = o.x;
        e.y = o.y;
        e.z = o.z;
        e.mob_category = 7u;
        e.alive = true;
        out.push_back(std::move(e));
    }
    for (const auto &kv : entities_) {
        const auto &e = kv.second;
        if (!e.alive) continue;
        if (xp_orbs_.find(e.entity_id) != xp_orbs_.end()) continue;
        out.push_back(e);
    }
    return out;
}

std::vector<BedrockEntityInfo> BdsStateStore::query_entities_box(
    int32_t dim, double min_x, double min_y, double min_z,
    double max_x, double max_y, double max_z, uint64_t type_filter_hash
) const {
    std::lock_guard<std::mutex> lk(mu_);
    const uint64_t xp_hash = marrow_id_hash("minecraft:experience_orb");
    const uint64_t xp_bedrock_hash = marrow_id_hash("minecraft:xp_orb");
    std::vector<BedrockEntityInfo> out;
    if (type_filter_hash == 0ULL || type_filter_hash == xp_hash || type_filter_hash == xp_bedrock_hash) {
        for (const auto &kv : xp_orbs_) {
            const auto &o = kv.second;
            if (o.removed || o.dim != dim) continue;
            if (o.x >= min_x && o.x <= max_x && o.y >= min_y && o.y <= max_y && o.z >= min_z && o.z <= max_z) {
                BedrockEntityInfo e{};
                e.entity_id = o.orb_id;
                e.type_hash = xp_hash;
                e.type_id = "minecraft:experience_orb";
                e.dim = o.dim;
                e.x = o.x;
                e.y = o.y;
                e.z = o.z;
                e.mob_category = 7u;
                e.alive = true;
                out.push_back(std::move(e));
            }
        }
    }
    for (const auto &kv : entities_) {
        const auto &e = kv.second;
        if (!e.alive || e.dim != dim) continue;
        if (xp_orbs_.find(e.entity_id) != xp_orbs_.end()) continue;
        if (type_filter_hash != 0ULL && e.type_hash != type_filter_hash) continue;
        if (e.x >= min_x && e.x <= max_x && e.y >= min_y && e.y <= max_y && e.z >= min_z && e.z <= max_z) {
            out.push_back(e);
        }
    }
    return out;
}

bool BdsStateStore::despawn_entity(uint64_t entity_id) {
    std::lock_guard<std::mutex> lk(mu_);
    uint64_t key = bds_canonical_entity_id(entity_id);
    bool found = false;
    auto oit = xp_orbs_.find(key);
    if (oit != xp_orbs_.end()) {
        oit->second.removed = true;
        found = true;
    }
    auto eit = entities_.find(key);
    if (eit != entities_.end()) {
        eit->second.alive = false;
        found = true;
    }
    return found;
}

void BdsStateStore::record_loot_drop(
    int32_t dim, int32_t x, int32_t y, int32_t z,
    uint32_t state_id, const std::string &item_id, int32_t count
) {
    std::lock_guard<std::mutex> lk(mu_);
    loot_drops_.push_back(RecordedLootDrop{dim, x, y, z, state_id, item_id, count});
}

std::vector<RecordedLootDrop> BdsStateStore::drain_recorded_loot_drops() {
    std::lock_guard<std::mutex> lk(mu_);
    std::vector<RecordedLootDrop> out;
    out.swap(loot_drops_);
    return out;
}

void BdsStateStore::record_exhaustion(uint64_t player_id, float amount) {
    if (amount <= 0.0f) return;
    std::lock_guard<std::mutex> lk(mu_);
    auto it = players_.find(player_id);
    if (it != players_.end()) {
        it->second.exhaustion += amount;
        while (it->second.exhaustion >= 4.0f) {
            it->second.exhaustion -= 4.0f;
            if (it->second.saturation > 0.0f) {
                it->second.saturation = std::max(0.0f, it->second.saturation - 1.0f);
            } else if (it->second.food > 0) {
                --it->second.food;
            }
        }
    }
}

void BdsStateStore::record_message(const std::string &msg) {
    std::lock_guard<std::mutex> lk(mu_);
    player_messages_.push_back(msg);
}

std::vector<std::string> BdsStateStore::drain_recorded_messages() {
    std::lock_guard<std::mutex> lk(mu_);
    std::vector<std::string> out;
    out.swap(player_messages_);
    return out;
}

std::optional<std::vector<uint8_t>> BdsStateStore::get_custom_data(uint64_t entity_id, const std::string &mod_id) const {
    std::lock_guard<std::mutex> lk(mu_);
    uint64_t key = bds_canonical_entity_id(entity_id);
    auto oit = custom_data_.find(key);
    if (oit == custom_data_.end()) return std::nullopt;
    auto iit = oit->second.find(mod_id);
    if (iit == oit->second.end()) return std::nullopt;
    return iit->second;
}

bool BdsStateStore::set_custom_data(uint64_t entity_id, const std::string &mod_id, const uint8_t *data, size_t len) {
    if (mod_id.empty() || mod_id.size() > 128u || len > 61440u) return false;
    uint64_t key = bds_canonical_entity_id(entity_id);
    std::lock_guard<std::mutex> lk(mu_);
    if (len == 0u || data == nullptr) {
        auto oit = custom_data_.find(key);
        if (oit != custom_data_.end()) {
            oit->second.erase(mod_id);
            if (oit->second.empty()) custom_data_.erase(oit);
        }
        return true;
    }
    custom_data_[key][mod_id].assign(data, data + len);
    return true;
}

bool BdsStateStore::save_custom_data_to_disk() const {
    if (world_dir_.empty()) return true;
    std::vector<uint8_t> buf;
    {
        std::lock_guard<std::mutex> lk(mu_);
        uint32_t rec_count = 0;
        for (const auto &ekv : custom_data_) {
            rec_count += static_cast<uint32_t>(ekv.second.size());
        }
        buf.resize(12u, 0u);
        marrow_store_u32_le(buf.data() + 0u, MCD1_MAGIC);
        marrow_store_u32_le(buf.data() + 4u, MCD1_VER);
        marrow_store_u32_le(buf.data() + 8u, rec_count);
        for (const auto &ekv : custom_data_) {
            for (const auto &mkv : ekv.second) {
                uint8_t hdr[14]{};
                marrow_store_u64_le(hdr + 0u, ekv.first);
                marrow_store_u16_le(hdr + 8u, static_cast<uint16_t>(mkv.first.size()));
                marrow_store_u32_le(hdr + 10u, static_cast<uint32_t>(mkv.second.size()));
                buf.insert(buf.end(), hdr, hdr + sizeof(hdr));
                buf.insert(buf.end(), mkv.first.begin(), mkv.first.end());
                buf.insert(buf.end(), mkv.second.begin(), mkv.second.end());
            }
        }
    }

    std::error_code ec;
    fs::path dir = fs::path(world_dir_) / ".marrow";
    fs::create_directories(dir, ec);
    fs::path dst = dir / "entity_custom_data.bin";
    fs::path tmp = dir / "entity_custom_data.bin.tmp";
    {
        std::ofstream ofs(tmp, std::ios::binary | std::ios::trunc);
        if (!ofs) return false;
        ofs.write(reinterpret_cast<const char *>(buf.data()), static_cast<std::streamsize>(buf.size()));
        if (!ofs) return false;
    }
    fs::rename(tmp, dst, ec);
    if (ec) {
        fs::remove(dst, ec);
        ec.clear();
        fs::rename(tmp, dst, ec);
        return !ec;
    }
    return true;
}

bool BdsStateStore::load_custom_data_from_disk() {
    if (world_dir_.empty()) return true;
    fs::path src = fs::path(world_dir_) / ".marrow" / "entity_custom_data.bin";
    if (!fs::exists(src)) return true;

    std::ifstream ifs(src, std::ios::binary);
    if (!ifs) return false;
    std::vector<uint8_t> buf((std::istreambuf_iterator<char>(ifs)), std::istreambuf_iterator<char>());
    if (buf.size() < 12u) return false;
    if (marrow_load_u32_le(buf.data() + 0u) != MCD1_MAGIC) return false;
    if (marrow_load_u32_le(buf.data() + 4u) != MCD1_VER) return false;
    uint32_t count = marrow_load_u32_le(buf.data() + 8u);

    std::lock_guard<std::mutex> lk(mu_);
    custom_data_.clear();
    size_t pos = 12u;
    for (uint32_t i = 0; i < count; ++i) {
        if (pos + 14u > buf.size()) return false;
        uint64_t eid  = marrow_load_u64_le(buf.data() + pos + 0u);
        uint16_t mlen = marrow_load_u16_le(buf.data() + pos + 8u);
        uint32_t dlen = marrow_load_u32_le(buf.data() + pos + 10u);
        pos += 14u;
        if (mlen == 0u || mlen > 128u || dlen > 61440u || pos + mlen + dlen > buf.size()) {
            return false;
        }
        std::string mod_id(reinterpret_cast<const char *>(buf.data() + pos), mlen);
        pos += mlen;
        custom_data_[eid][mod_id].assign(buf.data() + pos, buf.data() + pos + dlen);
        pos += dlen;
    }
    return true;
}

uint32_t BdsStateStore::register_peer_login_jwt(uint64_t player_id, const std::string &jwt_or_json) {
    uint32_t ver = parse_marrow_proto_from_client_jwt(jwt_or_json);
    set_peer_marrow_proto(player_id, ver);
    return ver;
}

void BdsStateStore::set_peer_marrow_proto(uint64_t player_id, uint32_t proto_ver) {
    std::lock_guard<std::mutex> lk(mu_);
    peer_proto_[player_id] = proto_ver;
    auto it = players_.find(player_id);
    if (it != players_.end()) {
        it->second.marrow_proto_enabled = (proto_ver >= MARROW_BEDROCK_PROTO_VERSION);
    }
}

bool BdsStateStore::peer_supports_marrow_proto(uint64_t player_id) const {
    std::lock_guard<std::mutex> lk(mu_);
    auto it = peer_proto_.find(player_id);
    return (it != peer_proto_.end() && it->second >= MARROW_BEDROCK_PROTO_VERSION);
}

void BdsStateStore::record_s2c_packet(uint64_t player_id, uint64_t channel_hash, const uint8_t *payload, size_t len) {
    std::lock_guard<std::mutex> lk(mu_);
    RecordedS2cPacket rec{};
    rec.player_id = player_id;
    rec.channel_hash = channel_hash;
    if (payload != nullptr && len > 0u) {
        rec.payload.assign(payload, payload + len);
    }
    s2c_packets_.push_back(std::move(rec));
}

std::vector<RecordedS2cPacket> BdsStateStore::drain_recorded_s2c() {
    std::lock_guard<std::mutex> lk(mu_);
    std::vector<RecordedS2cPacket> out;
    out.swap(s2c_packets_);
    return out;
}

std::vector<std::pair<std::string, uint8_t>> BdsStateStore::default_vanilla_entity_registry() {
    /* Packed MobCategory + flags byte matching packages/sdk/entity_spawn.blood:
     *   low nibble: 0=MONSTER, 1=CREATURE, 2=AMBIENT, 3=AXOLOTLS,
     *               4=UNDERGROUND_WATER_CREATURE, 5=WATER_CREATURE, 6=WATER_AMBIENT, 7=MISC
     *   bit 4 (0x10): ENT_CAT_FLAG_FRIENDLY
     *   bit 5 (0x20): ENT_CAT_FLAG_PERSISTENT
     *   bit 6 (0x40): ENT_CAT_FLAG_CAN_SUMMON
     *   bit 7 (0x80): ENT_CAT_FLAG_FIRE_IMMUNE */
    constexpr uint8_t MONSTER      = 0u | 0x40u;
    constexpr uint8_t MONSTER_FIRE = 0u | 0x40u | 0x80u;
    constexpr uint8_t CREATURE     = 1u | 0x10u | 0x20u | 0x40u;
    constexpr uint8_t AMBIENT      = 2u | 0x10u | 0x40u;
    constexpr uint8_t AXOLOTLS     = 3u | 0x10u | 0x40u;
    constexpr uint8_t UGWATER      = 4u | 0x10u | 0x40u;
    constexpr uint8_t WATER_CREA   = 5u | 0x10u | 0x40u;
    constexpr uint8_t WATER_AMB    = 6u | 0x10u | 0x40u;
    constexpr uint8_t MISC_SUMMON  = 7u | 0x10u | 0x20u | 0x40u;
    constexpr uint8_t MISC_PLAIN   = 7u | 0x10u | 0x20u;

    std::vector<std::pair<std::string, uint8_t>> out = {
        {"minecraft:axolotl", AXOLOTLS},
        {"minecraft:bat", AMBIENT},
        {"minecraft:bee", CREATURE},
        {"minecraft:blaze", MONSTER_FIRE},
        {"minecraft:bogged", MONSTER},
        {"minecraft:breeze", MONSTER},
        {"minecraft:cat", CREATURE},
        {"minecraft:cave_spider", MONSTER},
        {"minecraft:chicken", CREATURE},
        {"minecraft:cod", WATER_AMB},
        {"minecraft:cow", CREATURE},
        {"minecraft:creeper", MONSTER},
        {"minecraft:dolphin", WATER_CREA},
        {"minecraft:drowned", MONSTER},
        {"minecraft:enderman", MONSTER},
        {"minecraft:endermite", MONSTER},
        {"minecraft:evoker", MONSTER},
        {"minecraft:experience_orb", MISC_SUMMON},
        {"minecraft:fox", CREATURE},
        {"minecraft:ghast", MONSTER_FIRE},
        {"minecraft:glow_squid", UGWATER},
        {"minecraft:goat", CREATURE},
        {"minecraft:guardian", MONSTER},
        {"minecraft:hoglin", MONSTER},
        {"minecraft:horse", CREATURE},
        {"minecraft:husk", MONSTER},
        {"minecraft:iron_golem", MISC_SUMMON},
        {"minecraft:item", MISC_PLAIN},
        {"minecraft:llama", CREATURE},
        {"minecraft:magma_cube", MONSTER_FIRE},
        {"minecraft:mooshroom", CREATURE},
        {"minecraft:ocelot", CREATURE},
        {"minecraft:panda", CREATURE},
        {"minecraft:parrot", CREATURE},
        {"minecraft:phantom", MONSTER},
        {"minecraft:pig", CREATURE},
        {"minecraft:piglin", MONSTER},
        {"minecraft:piglin_brute", MONSTER},
        {"minecraft:pillager", MONSTER},
        {"minecraft:polar_bear", CREATURE},
        {"minecraft:pufferfish", WATER_AMB},
        {"minecraft:rabbit", CREATURE},
        {"minecraft:ravager", MONSTER},
        {"minecraft:salmon", WATER_AMB},
        {"minecraft:sheep", CREATURE},
        {"minecraft:shulker", MONSTER},
        {"minecraft:silverfish", MONSTER},
        {"minecraft:skeleton", MONSTER},
        {"minecraft:slime", MONSTER},
        {"minecraft:spider", MONSTER},
        {"minecraft:squid", WATER_CREA},
        {"minecraft:stray", MONSTER},
        {"minecraft:strider", static_cast<uint8_t>(CREATURE | 0x80u)},
        {"minecraft:tropical_fish", WATER_AMB},
        {"minecraft:turtle", CREATURE},
        {"minecraft:vex", MONSTER_FIRE},
        {"minecraft:villager", MISC_SUMMON},
        {"minecraft:vindicator", MONSTER},
        {"minecraft:warden", MONSTER},
        {"minecraft:witch", MONSTER},
        {"minecraft:wither_skeleton", MONSTER_FIRE},
        {"minecraft:wolf", CREATURE},
        {"minecraft:zoglin", MONSTER_FIRE},
        {"minecraft:zombie", MONSTER},
        {"minecraft:zombie_villager", MONSTER},
        {"minecraft:zombified_piglin", MONSTER_FIRE},
    };
    return out;
}

std::vector<std::pair<uint64_t, uint8_t>> BdsStateStore::default_vanilla_entity_categories() {
    auto reg = default_vanilla_entity_registry();
    std::vector<std::pair<uint64_t, uint8_t>> out;
    out.reserve(reg.size());
    for (const auto &kv : reg) {
        out.emplace_back(marrow_id_hash(kv.first.c_str()), kv.second);
    }
    return out;
}

/* ---------------------------------------------------------------------------
 * Virtual pack world activation helper
 * --------------------------------------------------------------------------- */

bool write_world_pack_activation_json(
    const std::string &world_dir,
    const std::string &bp_uuid,
    const std::string &rp_uuid,
    std::string &err_out,
    const std::string &bp_ver_json,
    const std::string &rp_ver_json
) {
    if (world_dir.empty()) return true;
    fs::path wdir(world_dir);
    if (!append_uuid_to_pack_json(wdir / "world_behavior_packs.json", bp_uuid, bp_ver_json, err_out)) {
        return false;
    }
    if (!append_uuid_to_pack_json(wdir / "world_resource_packs.json", rp_uuid, rp_ver_json, err_out)) {
        return false;
    }
    return true;
}

/* ---------------------------------------------------------------------------
 * StandaloneBdsPlatformSpi
 * --------------------------------------------------------------------------- */

StandaloneBdsPlatformSpi::StandaloneBdsPlatformSpi(BdsSpiConfig cfg)
    : cfg_(std::move(cfg)) {
    state_.set_world_dir(cfg_.world_dir);
    state_.load_custom_data_from_disk();
}

StandaloneBdsPlatformSpi::~StandaloneBdsPlatformSpi() {
    remove_hooks();
    state_.save_custom_data_to_disk();
}

bool StandaloneBdsPlatformSpi::install_hooks(const BedrockHostCallbacks &callbacks, std::string &err_out) {
    callbacks_ = callbacks;
    resolved_hooks_.clear();
    unresolved_hooks_.clear();

    g_bds_stopping.store(false, std::memory_order_release);
    g_active_bds_cb.store(&callbacks_, std::memory_order_release);
    g_active_bds_spi.store(this, std::memory_order_release);

    if (cfg_.sigs_toml_path.empty()) {
        return true;
    }

    if (!load_sigs_toml_file(cfg_.sigs_toml_path, sigs_, err_out)) {
        return false;
    }

    const std::string plat = (cfg_.target == PlatformTarget::LinuxBds) ? "linux_bds"
                           : (cfg_.target == PlatformTarget::WindowsGdk) ? "win_gdk"
                                                                         : "win_bds";

    auto resolve_entry = [&](const char *id) -> uintptr_t {
        const SigEntry *entry = sigs_.find(plat, cfg_.version_key, id);
        return entry == nullptr ? 0u : resolve_sig_in_current_module(*entry, nullptr);
    };

    /* Resolve non-hooked BDS engine helpers (velocity sync, BlockTypeRegistry global,
     * XP orb spawning, BlockLegacy state lookup, and ItemStack / Spawner::spawnItem). */
    if (cfg_.target == PlatformTarget::WindowsBds) {
        uintptr_t vel_fn = resolve_entry("actor_mark_velocity_dirty");
        if (vel_fn != 0u) {
            g_actor_mark_vel_dirty = reinterpret_cast<ActorMarkVelDirtyFn>(vel_fn);
            resolved_hooks_.push_back("actor_mark_velocity_dirty");
        }
        uintptr_t btr_addr = resolve_entry("block_type_registry_global_ref");
        if (btr_addr != 0u) {
            g_block_type_registry_global = reinterpret_cast<const void *>(btr_addr);
            resolved_hooks_.push_back("block_type_registry_global_ref");
        }
        uintptr_t xp_spawn_fn = resolve_entry("xp_orb_spawn_orbs");
        if (xp_spawn_fn != 0u) {
            g_xp_orb_spawn_orbs = reinterpret_cast<XpOrbSpawnOrbsFn>(xp_spawn_fn);
            resolved_hooks_.push_back("xp_orb_spawn_orbs");
        }
        uintptr_t item_spawn_fn = resolve_entry("spawner_spawn_item");
        if (item_spawn_fn != 0u) {
            g_spawner_spawn_item = reinterpret_cast<SpawnerSpawnItemFn>(item_spawn_fn);
            resolved_hooks_.push_back("spawner_spawn_item");
        }
        uintptr_t legacy_data_fn = resolve_entry("block_legacy_get_state_legacy_data");
        if (legacy_data_fn != 0u) {
            g_block_legacy_get_state_legacy_data = reinterpret_cast<BlockLegacyGetStateLegacyFn>(legacy_data_fn);
            resolved_hooks_.push_back("block_legacy_get_state_legacy_data");
        }
        uintptr_t is_ctor = resolve_entry("item_stack_ctor_str");
        if (is_ctor != 0u) {
            g_item_stack_ctor_str = reinterpret_cast<ItemStackCtorStrFn>(is_ctor);
            resolved_hooks_.push_back("item_stack_ctor_str");
        }
        uintptr_t is_dtor = resolve_entry("item_stack_dtor");
        if (is_dtor != 0u) {
            g_item_stack_dtor = reinterpret_cast<ItemStackDtorFn>(is_dtor);
            resolved_hooks_.push_back("item_stack_dtor");
        }
        uintptr_t cr_create = resolve_entry("connection_request_create");
        if (cr_create != 0u) {
            g_conn_req_create_addr = cr_create;
            resolved_hooks_.push_back("connection_request_create");
        }
        uintptr_t sm_ctor = resolve_entry("script_msg_pkt_ctor");
        if (sm_ctor != 0u) {
            g_script_msg_pkt_ctor = reinterpret_cast<ScriptMsgPktCtorFn>(sm_ctor);
            resolved_hooks_.push_back("script_msg_pkt_ctor");
        }
        uintptr_t sm_dtor = resolve_entry("script_msg_pkt_dtor");
        if (sm_dtor != 0u) {
            g_script_msg_pkt_dtor = reinterpret_cast<ScriptMsgPktDtorFn>(sm_dtor);
            resolved_hooks_.push_back("script_msg_pkt_dtor");
        }
    } else if (cfg_.target == PlatformTarget::WindowsGdk) {
        uintptr_t j_ctor = resolve_entry("json_value_ctor_i64");
        if (j_ctor != 0u) {
            g_json_val_ctor_i64 = reinterpret_cast<JsonValCtorI64Fn>(j_ctor);
            resolved_hooks_.push_back("json_value_ctor_i64");
        }
        uintptr_t j_idx = resolve_entry("json_value_index_cstr");
        if (j_idx != 0u) {
            g_json_val_index_cstr = reinterpret_cast<JsonValIndexCstrFn>(j_idx);
            resolved_hooks_.push_back("json_value_index_cstr");
        }
        uintptr_t j_asg = resolve_entry("json_value_assign");
        if (j_asg != 0u) {
            g_json_val_assign = reinterpret_cast<JsonValAssignFn>(j_asg);
            resolved_hooks_.push_back("json_value_assign");
        }
        uintptr_t j_dtor = resolve_entry("json_value_dtor");
        if (j_dtor != 0u) {
            g_json_val_dtor = reinterpret_cast<JsonValDtorFn>(j_dtor);
            resolved_hooks_.push_back("json_value_dtor");
        }
        uintptr_t is_scr = resolve_entry("ci_is_screen_name");
        if (is_scr != 0u) {
            g_ci_is_screen_name = reinterpret_cast<CiIsScreenNameFn>(is_scr);
            resolved_hooks_.push_back("ci_is_screen_name");
        }
        uintptr_t cr_create = resolve_entry("connection_request_create");
        if (cr_create != 0u) {
            g_conn_req_create_addr = cr_create;
            resolved_hooks_.push_back("connection_request_create");
        }
        uintptr_t sm_ctor = resolve_entry("script_msg_pkt_ctor");
        if (sm_ctor != 0u) {
            g_script_msg_pkt_ctor = reinterpret_cast<ScriptMsgPktCtorFn>(sm_ctor);
            resolved_hooks_.push_back("script_msg_pkt_ctor");
        }
        uintptr_t sm_dtor = resolve_entry("script_msg_pkt_dtor");
        if (sm_dtor != 0u) {
            g_script_msg_pkt_dtor = reinterpret_cast<ScriptMsgPktDtorFn>(sm_dtor);
            resolved_hooks_.push_back("script_msg_pkt_dtor");
        }
        uintptr_t btr_addr = resolve_entry("block_type_registry_global_ref");
        if (btr_addr != 0u) {
            g_block_type_registry_global = reinterpret_cast<const void *>(btr_addr);
            resolved_hooks_.push_back("block_type_registry_global_ref");
        }
    }

    struct HookSpec {
        const char *id;
        uintptr_t   detour;
        uintptr_t  *orig_out;
    };
    std::vector<HookSpec> specs;
    if (cfg_.target == PlatformTarget::WindowsGdk) {
        specs.push_back({"minecraft_game_ontick", reinterpret_cast<uintptr_t>(&detour_mc_game_ontick),
                         reinterpret_cast<uintptr_t *>(&g_orig_mc_game_ontick)});
        specs.push_back({"minecraft_game_update_graphics", reinterpret_cast<uintptr_t>(&detour_mc_game_update_graphics),
                         reinterpret_cast<uintptr_t *>(&g_orig_mc_game_update_graphics)});
        if (g_conn_req_create_addr != 0u &&
            g_json_val_ctor_i64 != nullptr && g_json_val_index_cstr != nullptr &&
            g_json_val_assign != nullptr && g_json_val_dtor != nullptr) {
            specs.push_back({"webtoken_create_from_data", reinterpret_cast<uintptr_t>(&detour_webtoken_create_from_data),
                             reinterpret_cast<uintptr_t *>(&g_orig_webtoken_create_from_data)});
        }
        specs.push_back({"script_msg_pkt_read", reinterpret_cast<uintptr_t>(&detour_script_msg_pkt_read),
                         reinterpret_cast<uintptr_t *>(&g_orig_script_msg_pkt_read)});
    }
    if (cfg_.target != PlatformTarget::WindowsGdk) {
        specs.push_back({"level_tick", reinterpret_cast<uintptr_t>(&detour_level_tick),
                         reinterpret_cast<uintptr_t *>(&g_orig_level_tick)});
        specs.push_back({"dedicated_server_stop", reinterpret_cast<uintptr_t>(&detour_dedicated_stop),
                         reinterpret_cast<uintptr_t *>(&g_orig_dedicated_stop)});
        specs.push_back({"login_packet_handle", reinterpret_cast<uintptr_t>(&detour_login_packet_handle),
                         reinterpret_cast<uintptr_t *>(&g_orig_login_packet_handle)});
        specs.push_back({"script_msg_pkt_read", reinterpret_cast<uintptr_t>(&detour_script_msg_pkt_read),
                         reinterpret_cast<uintptr_t *>(&g_orig_script_msg_pkt_read)});
        specs.push_back({"server_player_tick_world", reinterpret_cast<uintptr_t>(&detour_server_player_tick_world),
                         reinterpret_cast<uintptr_t *>(&g_orig_sp_tick_world)});
        specs.push_back({"item_use_tx_handle", reinterpret_cast<uintptr_t>(&detour_item_use_tx_handle),
                         reinterpret_cast<uintptr_t *>(&g_orig_item_use_tx)});
        specs.push_back({"xp_orb_player_touch", reinterpret_cast<uintptr_t>(&detour_xp_orb_player_touch),
                         reinterpret_cast<uintptr_t *>(&g_orig_xp_orb_player_touch)});
        specs.push_back({"xp_orb_try_merge", reinterpret_cast<uintptr_t>(&detour_xp_orb_try_merge),
                         reinterpret_cast<uintptr_t *>(&g_orig_xp_orb_try_merge)});
        specs.push_back({"spawner_spawn_mob", reinterpret_cast<uintptr_t>(&detour_spawner_spawn_mob),
                         reinterpret_cast<uintptr_t *>(&g_orig_spawner_spawn_mob)});
        specs.push_back({"player_join", reinterpret_cast<uintptr_t>(&detour_player_join),
                         reinterpret_cast<uintptr_t *>(&g_orig_player_join)});
        specs.push_back({"player_leave", reinterpret_cast<uintptr_t>(&detour_player_leave),
                         reinterpret_cast<uintptr_t *>(&g_orig_player_leave)});
        specs.push_back({"resource_pack_repo_init", reinterpret_cast<uintptr_t>(&detour_pack_repo_init),
                         reinterpret_cast<uintptr_t *>(&g_orig_pack_repo_init)});
    }

    for (const auto &sp : specs) {
        uintptr_t addr = resolve_entry(sp.id);
        if (addr == 0u) {
            unresolved_hooks_.push_back(sp.id);
            continue;
        }
        std::string herr;
        if (hooks_.install_inline(addr, sp.detour, sp.orig_out, herr)) {
            resolved_hooks_.push_back(sp.id);
            std::fprintf(stderr, "[marrow-bds] hooked %s @ 0x%llX\n",
                         sp.id, static_cast<unsigned long long>(addr));
        } else {
            unresolved_hooks_.push_back(std::string(sp.id) + ":" + herr);
            std::fprintf(stderr, "[marrow-bds] failed hook %s @ 0x%llX: %s\n",
                         sp.id, static_cast<unsigned long long>(addr), herr.c_str());
        }
    }

    if (cfg_.require_all_hooks && !unresolved_hooks_.empty()) {
        err_out = "Unresolved BDS hooks: " + unresolved_hooks_.front();
        remove_hooks();
        return false;
    }
    return true;
}

void StandaloneBdsPlatformSpi::remove_hooks() noexcept {
    g_bds_stopping.store(true, std::memory_order_release);
    g_active_bds_spi.store(nullptr, std::memory_order_release);
    g_active_bds_cb.store(nullptr, std::memory_order_release);
    hooks_.uninstall_all();
    g_orig_level_tick = nullptr;
    g_orig_mc_game_ontick = nullptr;
    g_orig_mc_game_update_graphics = nullptr;
    g_orig_dedicated_stop = nullptr;
    g_orig_pack_repo_init = nullptr;
    g_orig_player_join = nullptr;
    g_orig_player_leave = nullptr;
    g_orig_login_packet_handle = nullptr;
    g_orig_sp_tick_world = nullptr;
    g_orig_item_use_tx = nullptr;
    g_actor_mark_vel_dirty = nullptr;
    g_block_type_registry_global = nullptr;
    g_orig_xp_orb_player_touch = nullptr;
    g_xp_orb_spawn_orbs = nullptr;
    g_orig_xp_orb_try_merge = nullptr;
    g_orig_spawner_spawn_mob = nullptr;
    g_spawner_spawn_item = nullptr;
    g_block_legacy_get_state_legacy_data = nullptr;
    g_item_stack_ctor_str = nullptr;
    g_item_stack_dtor = nullptr;
    g_orig_bs_set_block = nullptr;
    g_script_msg_pkt_ctor = nullptr;
    g_script_msg_pkt_dtor = nullptr;
    g_orig_script_msg_pkt_read = nullptr;
    g_conn_req_create_addr = 0u;
    g_orig_webtoken_create_from_data = nullptr;
    g_json_val_ctor_i64 = nullptr;
    g_json_val_index_cstr = nullptr;
    g_json_val_assign = nullptr;
    g_json_val_dtor = nullptr;
    g_ci_is_screen_name = nullptr;
    bs_set_block_hooked_ = false;
}

void StandaloneBdsPlatformSpi::ensure_block_registry_indexed() {
    std::lock_guard<std::mutex> lk(live_mu_);
    if (block_registry_indexed_ || g_block_type_registry_global == nullptr) return;
    block_registry_indexed_ = true;

    const void *root = nullptr;
    if (!bds_read_registry_root_raw(g_block_type_registry_global, &root) || !root) return;

    struct CropSpec {
        const char *bedrock_id;
        const char *canonical_base;
        const char *block_item;
        const char *clone_item;
        uint8_t     plant_kind;
        uint16_t    max_age;
        bool        bonemealable;
    };
    static const CropSpec kCrops[] = {
        {"minecraft:wheat",       "minecraft:wheat",       "minecraft:wheat_seeds",    "minecraft:wheat_seeds",    MBX1_PLANT_KIND_CROP,        7u, true},
        {"minecraft:carrots",     "minecraft:carrots",     "minecraft:carrot",         "minecraft:carrot",         MBX1_PLANT_KIND_CROP,        7u, true},
        {"minecraft:potatoes",    "minecraft:potatoes",    "minecraft:potato",         "minecraft:potato",         MBX1_PLANT_KIND_CROP,        7u, true},
        {"minecraft:beetroot",    "minecraft:beetroots",   "minecraft:beetroot_seeds", "minecraft:beetroot_seeds", MBX1_PLANT_KIND_CROP,        3u, true},
        {"minecraft:nether_wart", "minecraft:nether_wart", "minecraft:nether_wart",    "minecraft:nether_wart",    MBX1_PLANT_KIND_NETHER_WART, 3u, false},
    };

    auto register_perm = [&](const void *blk, const std::string &state_name, uint32_t dense) {
        if (!blk || dense == 0u) return;
        bds_block_to_dense_[blk] = dense;
        dense_to_bds_block_[dense] = blk;
        name_to_bds_block_[state_name] = blk;
    };

    std::vector<const void *> stack;
    stack.reserve(256);
    stack.push_back(root);
    size_t visited = 0;
    size_t crop_states_registered = 0;
    size_t custom_blocks_registered = 0;

    while (!stack.empty() && visited < 16384u) {
        const void *cur = stack.back();
        stack.pop_back();
        if (!cur) continue;
        BdsTreeNodeView nv{};
        if (!bds_read_registry_node_raw(cur, &nv) || nv.is_nil != 0u) continue;
        ++visited;
        if (nv.name_len > 0u && nv.default_block != nullptr) {
            std::string raw_name(nv.name, nv.name_len);
            std::string canon_name = normalize_bedrock_block_id(raw_name);
            name_to_bds_block_[raw_name] = nv.default_block;
            if (canon_name != raw_name) {
                name_to_bds_block_[canon_name] = nv.default_block;
            }

            if (remapper_ != nullptr) {
                /* 1. Register every growth stage of vanilla aged crops for RightClickHarvest MBX1. */
                bool handled_plant = false;
                if (nv.legacy != nullptr && g_block_legacy_get_state_legacy_data != nullptr) {
                    for (const auto &cs : kCrops) {
                        if (raw_name == cs.bedrock_id) {
                            handled_plant = true;
                            uint32_t replant_dense = 0u;
                            for (uint16_t age = 0u; age <= cs.max_age; ++age) {
                                const void *blk = nullptr;
                                if (!bds_get_state_legacy_data_raw(nv.legacy, age, g_block_legacy_get_state_legacy_data, &blk) || !blk) {
                                    continue;
                                }
                                std::string st_name = std::string(cs.canonical_base) + "[age=" + std::to_string(age) + "]";
                                uint64_t h = marrow_xxh64(st_name.data(), st_name.size(), 0x42445343524F5031ULL);
                                uint32_t rid = static_cast<uint32_t>((h & 0x7FFFFFFFULL) | 1ULL);
                                uint32_t d = remapper_->register_plant_state(
                                    rid, st_name, cs.canonical_base, cs.block_item, cs.clone_item,
                                    cs.plant_kind, age, cs.max_age, (age == 0u ? 0u : replant_dense),
                                    cs.bonemealable, false);
                                if (age == 0u) {
                                    replant_dense = d;
                                }
                                register_perm(blk, st_name, d);
                                ++crop_states_registered;
                            }
                            break;
                        }
                    }
                    if (!handled_plant && raw_name == "minecraft:cocoa") {
                        handled_plant = true;
                        static const char *kDirs[4] = {"south", "west", "north", "east"};
                        for (uint16_t dir = 0u; dir < 4u; ++dir) {
                            uint32_t replant_dense = 0u;
                            for (uint16_t age = 0u; age <= 2u; ++age) {
                                uint16_t data = static_cast<uint16_t>((age << 2u) | dir);
                                const void *blk = nullptr;
                                if (!bds_get_state_legacy_data_raw(nv.legacy, data, g_block_legacy_get_state_legacy_data, &blk) || !blk) {
                                    continue;
                                }
                                std::string st_name = std::string("minecraft:cocoa[age=") + std::to_string(age)
                                                    + ",facing=" + kDirs[dir] + "]";
                                uint64_t h = marrow_xxh64(st_name.data(), st_name.size(), 0x42445343524F5032ULL);
                                uint32_t rid = static_cast<uint32_t>((h & 0x7FFFFFFFULL) | 1ULL);
                                uint32_t d = remapper_->register_plant_state(
                                    rid, st_name, "minecraft:cocoa", "minecraft:cocoa_beans", "minecraft:cocoa_beans",
                                    MBX1_PLANT_KIND_COCOA, age, 2u, (age == 0u ? 0u : replant_dense),
                                    true, false);
                                if (age == 0u) replant_dense = d;
                                register_perm(blk, st_name, d);
                                ++crop_states_registered;
                            }
                        }
                    }
                }
                /* 2. Tall plants (sugar cane & cactus). */
                if (!handled_plant && (raw_name == "minecraft:reeds" || raw_name == "minecraft:sugar_cane")) {
                    uint64_t h = marrow_xxh64("minecraft:sugar_cane", 20u, 0x42445343524F5033ULL);
                    uint32_t rid = static_cast<uint32_t>((h & 0x7FFFFFFFULL) | 1ULL);
                    uint32_t d = remapper_->register_plant_state(
                        rid, "minecraft:sugar_cane", "minecraft:sugar_cane",
                        "minecraft:sugar_cane", "minecraft:sugar_cane",
                        MBX1_PLANT_KIND_SUGAR_CANE, 0u, 15u, 0u, false, false);
                    register_perm(nv.default_block, "minecraft:sugar_cane", d);
                    ++crop_states_registered;
                } else if (!handled_plant && raw_name == "minecraft:cactus") {
                    uint64_t h = marrow_xxh64("minecraft:cactus", 16u, 0x42445343524F5033ULL);
                    uint32_t rid = static_cast<uint32_t>((h & 0x7FFFFFFFULL) | 1ULL);
                    uint32_t d = remapper_->register_plant_state(
                        rid, "minecraft:cactus", "minecraft:cactus",
                        "minecraft:cactus", "minecraft:cactus",
                        MBX1_PLANT_KIND_CACTUS, 0u, 15u, 0u, false, true);
                    register_perm(nv.default_block, "minecraft:cactus", d);
                    ++crop_states_registered;
                } else if (!handled_plant && raw_name.find("minecraft:") != 0u) {
                    /* 3. Pre-register custom Marrow mod blocks (e.g. torchmaster:*) so
                     * WorldRead.block_state_id(...) finds them immediately at startup! */
                    uint32_t d = register_bds_block(nv.default_block, raw_name);
                    register_perm(nv.default_block, raw_name, d);
                    ++custom_blocks_registered;
                }
            }
        }
        if (nv.left) stack.push_back(nv.left);
        if (nv.right) stack.push_back(nv.right);
    }
    std::fprintf(stderr,
                 "[marrow-bds] indexed %zu Bedrock blocks (%zu crop states, %zu custom blocks)\n",
                 name_to_bds_block_.size(), crop_states_registered, custom_blocks_registered);
}

void StandaloneBdsPlatformSpi::ensure_block_source_set_block_hooked(void *bs) {
    if (!bs || cfg_.target != PlatformTarget::WindowsBds) return;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        if (bs_set_block_hooked_) return;
        bs_set_block_hooked_ = true;
    }
    uintptr_t fn_addr = 0u;
    if (!bds_read_vtable_slot_raw(bs, 0x108u, &fn_addr) || fn_addr == 0u) return;
    std::string herr;
    if (hooks_.install_inline(fn_addr, reinterpret_cast<uintptr_t>(&detour_bs_set_block),
                              reinterpret_cast<uintptr_t *>(&g_orig_bs_set_block), herr)) {
        resolved_hooks_.push_back("block_source_set_block_vtable");
        std::fprintf(stderr, "[marrow-bds] dynamically hooked BlockSource::setBlock @ 0x%llX\n",
                     static_cast<unsigned long long>(fn_addr));
    } else {
        std::fprintf(stderr, "[marrow-bds] failed dynamic BlockSource::setBlock hook @ 0x%llX: %s\n",
                     static_cast<unsigned long long>(fn_addr), herr.c_str());
    }
}

int32_t StandaloneBdsPlatformSpi::resolve_dim_for_block_source(void *bs) const {
    if (!bs) return 0;
    std::lock_guard<std::mutex> lk(live_mu_);
    auto it = bs_to_dim_.find(bs);
    return (it != bs_to_dim_.end()) ? it->second : 0;
}

uint32_t StandaloneBdsPlatformSpi::register_bds_block(const void *bds_block, const std::string &block_id) {
    if (remapper_ == nullptr) return 0u;
    const BedrockBlockIdentity ident = java_block_identity(block_id);
    EngineBlockFacts facts;
    if (engine_blocks_ != EngineBlocks::Differ && gdk_has_game_block_type_raw(bds_block) &&
        read_engine_block(bds_block, block_id, true, facts)) {
        if (engine_block_plausible(ident.java_id, facts)) {
            engine_blocks_ = EngineBlocks::Work;
            return remapper_->register_engine_block(ident.java_id, facts);
        }
        engine_blocks_ = EngineBlocks::Differ;
        std::fprintf(stderr, "[marrow-bedrock] block properties do not look right (%s: opaque %d, light %d); "
                             "going by block names instead\n",
                     block_id.c_str(), facts.opaque_cube ? 1 : 0, static_cast<int>(facts.light_emission));
    }
    const std::string fallback_name = (ident.implicit_lit >= 0)
        ? (ident.java_id + (ident.implicit_lit != 0 ? "[lit=true]" : "[lit=false]"))
        : ident.java_id;
    const uint64_t h = marrow_xxh64(fallback_name.data(), fallback_name.size(), 0x424453424C4B4944ULL);
    return remapper_->register_canonical_block(static_cast<uint32_t>((h & 0x7FFFFFFFULL) | 1ULL), fallback_name, false);
}

uint32_t StandaloneBdsPlatformSpi::resolve_bds_block_to_dense(const void *bds_block, std::string *out_name) {
    if (!bds_block) {
        if (out_name) *out_name = "minecraft:air";
        return 0u;
    }
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto it = bds_block_to_dense_.find(bds_block);
        if (it != bds_block_to_dense_.end()) {
            if (out_name && remapper_) {
                if (const auto *e = remapper_->entry(it->second)) *out_name = e->canonical_id;
            }
            return it->second;
        }
    }
    char name_buf[128]{};
    size_t nlen = 0u;
    std::string cname = "minecraft:stone";
    if (bds_read_block_name_raw(bds_block, name_buf, sizeof(name_buf), &nlen) && nlen > 0u) {
        cname = normalize_bedrock_block_id(std::string(name_buf, nlen));
    }

    const uint32_t dense = register_bds_block(bds_block, cname);
    if (out_name) {
        if (remapper_) {
            if (const auto *e = remapper_->entry(dense)) *out_name = e->canonical_id;
            else *out_name = cname;
        } else {
            *out_name = cname;
        }
    }
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        bds_block_to_dense_[bds_block] = dense;
        dense_to_bds_block_[dense] = bds_block;
        if (name_to_bds_block_.find(cname) == name_to_bds_block_.end()) {
            name_to_bds_block_[cname] = bds_block;
        }
    }
    return dense;
}

uint64_t StandaloneBdsPlatformSpi::sync_live_player_snapshot(
    void *server_player, int32_t &out_dim, void *&out_bs,
    int32_t &out_bx, int32_t &out_by, int32_t &out_bz
) {
    out_dim = 0;
    out_bs = nullptr;
    out_bx = out_by = out_bz = 0;
    BdsPlayerRawSnap snap{};
    if (!bds_read_player_snap_raw(server_player, &snap)) return 0ULL;

    out_dim = snap.marrow_dim;
    out_bs = snap.block_source;
    out_bx = static_cast<int32_t>(std::floor(snap.x));
    out_by = static_cast<int32_t>(std::floor(snap.y));
    out_bz = static_cast<int32_t>(std::floor(snap.z));

    bool is_new = false;
    uint32_t matched_proto = 0u;
    bool resolved_proto = false;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        is_new = (live_players_.find(snap.entity_id) == live_players_.end());
        live_players_[snap.entity_id] = server_player;
        live_player_ids_[server_player] = snap.entity_id;
        if (snap.block_source != nullptr) {
            live_block_sources_[snap.marrow_dim] = snap.block_source;
            bs_to_dim_[snap.block_source] = snap.marrow_dim;
        }
        /* Match any pending LoginPacket NetworkIdentifier -> ServerPlayer* via snh->vt[+0x28]. */
        if (live_snh_ != nullptr && !pending_login_peers_.empty()) {
            const uint64_t now_t = g_bds_tick_counter.load(std::memory_order_relaxed);
            for (auto it = pending_login_peers_.begin(); it != pending_login_peers_.end(); ) {
                void *found_sp = nullptr;
                if (bds_snh_get_server_player_raw(live_snh_, it->net_id_176, &found_sp) && found_sp == server_player) {
                    matched_proto = it->proto_ver;
                    resolved_proto = true;
                    it = pending_login_peers_.erase(it);
                    break;
                } else if (now_t > it->tick_seen + 600ULL) {
                    it = pending_login_peers_.erase(it);
                } else {
                    ++it;
                }
            }
        }
    }

    if (resolved_proto) {
        state_.set_peer_marrow_proto(snap.entity_id, matched_proto);
        std::fprintf(stderr, "[marrow-bds] bound peer entity=%llu MarrowProto=%u\n",
                     static_cast<unsigned long long>(snap.entity_id), static_cast<unsigned>(matched_proto));
    }

    auto existing = state_.get_player(snap.entity_id);
    BedrockPlayerState ps = existing.has_value() ? *existing : BedrockPlayerState{};
    ps.entity_id = snap.entity_id;
    ps.marrow_proto_enabled = state_.peer_supports_marrow_proto(snap.entity_id);
    if (ps.name.empty()) {
        ps.name = "BedrockPlayer#" + std::to_string(snap.entity_id);
    }
    ps.dim = snap.marrow_dim;
    ps.x = static_cast<double>(snap.x);
    ps.y = static_cast<double>(snap.y);
    ps.z = static_cast<double>(snap.z);
    ps.vx = static_cast<double>(snap.vx);
    ps.vy = static_cast<double>(snap.vy);
    ps.vz = static_cast<double>(snap.vz);
    ps.yaw = snap.yaw;
    ps.pitch = snap.pitch;
    ps.selected_slot = std::clamp(snap.selected_slot, 0, 8);
    ps.flags = snap.alive ? 0u : (1u << 2u); /* PLAYER_FLAG_DEAD when !alive */

    /* Mirror active hotbar/main inventory (slots 0..35). */
    char iname[128]{};
    size_t ilen = 0u;
    int32_t icnt = 0;
    for (int32_t slot = 0; slot < 36; ++slot) {
        if (bds_read_player_inv_slot_raw(server_player, slot, iname, sizeof(iname), &ilen, &icnt) && ilen > 0u) {
            ps.slots[slot].item_hash = marrow_xxh64(iname, ilen, 0ULL);
            ps.slots[slot].count = icnt;
            ps.slots[slot].max_stack = 64;
        } else {
            ps.slots[slot].item_hash = 0ULL;
            ps.slots[slot].count = 0;
        }
    }

    state_.upsert_player(ps);
    if (is_new && callbacks_.on_player_join) {
        callbacks_.on_player_join(ps);
    }
    return snap.entity_id;
}

void StandaloneBdsPlatformSpi::stream_subchunks_near_player(
    int32_t dim, void *bs, int32_t px, int32_t py, int32_t pz,
    uint64_t now_tick, int32_t radius, int32_t dy_lo, int32_t dy_hi, int max_per_tick
) {
    if (!bs || !callbacks_.on_dense_subchunk_ready) return;
    const int32_t psx = px >> 4;
    const int32_t psy = py >> 4;
    const int32_t psz = pz >> 4;
    const uint64_t refresh_ticks = (cfg_.target == PlatformTarget::WindowsGdk) ? 600ULL : 120ULL;

    int streamed_this_tick = 0;
    uint32_t yzx[4096];
    uint8_t sky_nibbles[2048];
    uint8_t blk_nibbles[2048];

    auto is_opaque_dense = [&](uint32_t d) -> bool {
        if (d == 0u || remapper_ == nullptr) return false;
        const auto *e = remapper_->entry(d);
        return e != nullptr && (e->mbf1_flags & MBF1_OPAQUE) != 0u;
    };
    auto is_leaf_dense = [&](uint32_t d) -> bool {
        if (d == 0u || remapper_ == nullptr) return false;
        const auto *e = remapper_->entry(d);
        return e != nullptr && (e->mbf1_flags & MBF1_SOLID) != 0u && (e->mbf1_flags & MBF1_OPAQUE) == 0u;
    };
    auto emission_dense = [&](uint32_t d) -> uint8_t {
        if (d == 0u || remapper_ == nullptr) return 0u;
        const auto *e = remapper_->entry(d);
        return (e != nullptr) ? e->light_emission : 0u;
    };

    for (int32_t r = 0; r <= radius && streamed_this_tick < max_per_tick; ++r) {
        for (int32_t dx = -r; dx <= r && streamed_this_tick < max_per_tick; ++dx) {
            for (int32_t dz = -r; dz <= r && streamed_this_tick < max_per_tick; ++dz) {
                if (std::max(std::abs(dx), std::abs(dz)) != r) continue;
                for (int32_t dy = dy_lo; dy <= dy_hi && streamed_this_tick < max_per_tick; ++dy) {
                    int32_t sx = psx + dx;
                    int32_t sy = psy + dy;
                    int32_t sz = psz + dz;
                    if (sy < -4 || sy > 19) continue;
                    uint64_t key = pack_subchunk_key(dim, sx, sy, sz);
                    {
                        std::lock_guard<std::mutex> lk(live_mu_);
                        auto it = streamed_subchunks_.find(key);
                        if (it != streamed_subchunks_.end() && now_tick < it->second + refresh_ticks) {
                            continue;
                        }
                        streamed_subchunks_[key] = now_tick;
                    }

                    const int32_t bx0 = sx << 4;
                    const int32_t by0 = sy << 4;
                    const int32_t bz0 = sz << 4;
                    std::memset(sky_nibbles, 0, sizeof(sky_nibbles));
                    std::memset(blk_nibbles, 0, sizeof(blk_nibbles));

                    for (int32_t lz = 0; lz < 16; ++lz) {
                        for (int32_t lx = 0; lx < 16; ++lx) {
                            /* Probe above this subchunk up to +48 blocks (step 2) to detect solid roof/canopy. */
                            uint8_t col_sky = (dim == 0) ? 15u : 0u;
                            if (dim == 0) {
                                for (int32_t probe_y = by0 + 16; probe_y <= std::min(by0 + 64, 319); probe_y += 2) {
                                    const void *pblk = nullptr;
                                    if (bds_get_block_raw(bs, bx0 + lx, probe_y, bz0 + lz, &pblk) && pblk) {
                                        uint32_t pd = resolve_bds_block_to_dense(pblk, nullptr);
                                        if (is_opaque_dense(pd)) {
                                            col_sky = 0u;
                                            break;
                                        }
                                        if (is_leaf_dense(pd) && col_sky > 12u) {
                                            col_sky = 12u;
                                        }
                                    }
                                }
                            }
                            /* Scan subchunk column top-down to propagate sky light accurately. */
                            for (int32_t ly = 15; ly >= 0; --ly) {
                                const void *blk = nullptr;
                                uint32_t dense = 0u;
                                if (bds_get_block_raw(bs, bx0 + lx, by0 + ly, bz0 + lz, &blk) && blk) {
                                    dense = resolve_bds_block_to_dense(blk, nullptr);
                                }
                                const int32_t idx = (ly << 8) | (lz << 4) | lx;
                                yzx[idx] = dense;
                                if (is_opaque_dense(dense)) {
                                    col_sky = 0u;
                                } else if (is_leaf_dense(dense) && col_sky > 2u) {
                                    col_sky = static_cast<uint8_t>(col_sky - 2u);
                                }
                                const uint8_t bl = emission_dense(dense);
                                const size_t nidx = static_cast<size_t>(idx) >> 1u;
                                if ((idx & 1) == 0) {
                                    sky_nibbles[nidx] = static_cast<uint8_t>((sky_nibbles[nidx] & 0xF0u) | (col_sky & 0x0Fu));
                                    blk_nibbles[nidx] = static_cast<uint8_t>((blk_nibbles[nidx] & 0xF0u) | (bl & 0x0Fu));
                                } else {
                                    sky_nibbles[nidx] = static_cast<uint8_t>((sky_nibbles[nidx] & 0x0Fu) | ((col_sky & 0x0Fu) << 4u));
                                    blk_nibbles[nidx] = static_cast<uint8_t>((blk_nibbles[nidx] & 0x0Fu) | ((bl & 0x0Fu) << 4u));
                                }
                            }
                        }
                    }
                    uint32_t gen = ++subchunk_gen_seq_;
                    callbacks_.on_dense_subchunk_ready(dim, sx, sy, sz, gen, yzx, sky_nibbles, blk_nibbles);
                    ++streamed_this_tick;
                }
            }
        }
    }
}

void StandaloneBdsPlatformSpi::poll_nearby_xp_orbs(
    int32_t dim, void *bs, double px, double py, double pz
) {
    if (!bs) return;
    const uint64_t now_tick = g_bds_tick_counter.load(std::memory_order_relaxed);
    if ((now_tick & 3ULL) != 0ULL) return; /* Throttle to 5 Hz */

    void *orb_ptrs[64]{};
    size_t cnt = 0u;
    if (!bds_fetch_entities_raw(bs, 0x45 /*ExperienceOrb*/,
                                static_cast<float>(px - 24.0), static_cast<float>(py - 12.0), static_cast<float>(pz - 24.0),
                                static_cast<float>(px + 24.0), static_cast<float>(py + 12.0), static_cast<float>(pz + 24.0),
                                orb_ptrs, 64u, &cnt)) {
        return;
    }
    for (size_t i = 0; i < cnt; ++i) {
        BedrockXpOrb orb{};
        if (!bds_read_xp_orb_raw(orb_ptrs[i], dim, &orb) || orb.orb_id == 0ULL) continue;
        {
            std::lock_guard<std::mutex> lk(live_mu_);
            live_xp_orbs_[orb.orb_id] = orb_ptrs[i];
            live_entities_[orb.orb_id] = orb_ptrs[i];
        }
        auto prev = state_.get_xp_orb(orb.orb_id);
        if (prev.has_value() && prev->removed) continue;
        state_.upsert_xp_orb(orb);
    }
}

void StandaloneBdsPlatformSpi::handle_live_player_tick(void *server_player) {
    if (!server_player) return;
    ensure_block_registry_indexed();
    int32_t dim = 0, bx = 0, by = 0, bz = 0;
    void *bs = nullptr;
    uint64_t eid = sync_live_player_snapshot(server_player, dim, bs, bx, by, bz);
    if (eid != 0ULL && bs != nullptr) {
        ensure_block_source_set_block_hooked(bs);
        stream_subchunks_near_player(dim, bs, bx, by, bz, g_bds_tick_counter.load(std::memory_order_relaxed));
        auto ps = state_.get_player(eid);
        if (ps.has_value()) {
            poll_nearby_xp_orbs(dim, bs, ps->x, ps->y, ps->z);
        }
    }
}

bool StandaloneBdsPlatformSpi::handle_live_xp_orb_player_touch(void *orb_ptr, void *player_ptr) {
    if (!orb_ptr || !player_ptr || !callbacks_.on_xp_orb_event) return false;
    int32_t dim = 0, bx = 0, by = 0, bz = 0;
    void *bs = nullptr;
    uint64_t pid = sync_live_player_snapshot(player_ptr, dim, bs, bx, by, bz);
    if (pid == 0ULL) return false;

    BedrockXpOrb orb{};
    if (!bds_read_xp_orb_raw(orb_ptr, dim, &orb) || orb.orb_id == 0ULL) return false;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        live_xp_orbs_[orb.orb_id] = orb_ptr;
        live_entities_[orb.orb_id] = orb_ptr;
    }
    /* Preserve previously tracked count if Clumps updated it in state_. */
    if (auto prev = state_.get_xp_orb(orb.orb_id); prev.has_value() && !prev->removed && prev->count > 1) {
        orb.count = prev->count;
    }
    state_.upsert_xp_orb(orb);
    /* XP_ORB_EV_PICKUP = 3 */
    return callbacks_.on_xp_orb_event(3u, dim, pid, orb, nullptr);
}

bool StandaloneBdsPlatformSpi::handle_live_xp_orb_try_merge(void *bs_ptr, const float pos[3], int32_t xp_value) {
    if (!bs_ptr || !pos || xp_value <= 0 || !callbacks_.on_xp_orb_event) return false;
    int32_t dim = resolve_dim_for_block_source(bs_ptr);
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        if (live_block_sources_.find(dim) == live_block_sources_.end()) {
            live_block_sources_[dim] = bs_ptr;
            bs_to_dim_[bs_ptr] = dim;
        }
    }
    /* Populate state_ with nearby live XP orbs in +/-2.5 blocks and select the closest alive
     * target orb as `primary` (matching XP_ORB_EV_TRY_MERGE_SPAWN's contract: primary = target
     * orb to absorb into, other = incoming XP value/count). */
    void *orb_ptrs[64]{};
    size_t cnt = 0u;
    BedrockXpOrb best_target{};
    bool has_target = false;
    double best_dist2 = 1e30;
    if (bds_fetch_entities_raw(bs_ptr, 0x45 /*ExperienceOrb*/,
                               pos[0] - 2.5f, pos[1] - 2.5f, pos[2] - 2.5f,
                               pos[0] + 2.5f, pos[1] + 2.5f, pos[2] + 2.5f,
                               orb_ptrs, 64u, &cnt)) {
        for (size_t i = 0; i < cnt; ++i) {
            BedrockXpOrb near_orb{};
            if (!bds_read_xp_orb_raw(orb_ptrs[i], dim, &near_orb) || near_orb.orb_id == 0ULL) continue;
            {
                std::lock_guard<std::mutex> lk(live_mu_);
                live_xp_orbs_[near_orb.orb_id] = orb_ptrs[i];
                live_entities_[near_orb.orb_id] = orb_ptrs[i];
            }
            if (auto prev = state_.get_xp_orb(near_orb.orb_id); prev.has_value() && !prev->removed && prev->count > 1) {
                near_orb.count = prev->count;
            }
            state_.upsert_xp_orb(near_orb);
            double dx = near_orb.x - static_cast<double>(pos[0]);
            double dy = near_orb.y - static_cast<double>(pos[1]);
            double dz = near_orb.z - static_cast<double>(pos[2]);
            double d2 = dx * dx + dy * dy + dz * dz;
            if (!has_target || d2 < best_dist2) {
                best_target = near_orb;
                best_dist2 = d2;
                has_target = true;
            }
        }
    }
    if (!has_target) {
        return false; /* No existing orb nearby; let vanilla spawn a fresh orb */
    }
    BedrockXpOrb incoming{};
    incoming.orb_id = 0ULL;
    incoming.dim = dim;
    incoming.x = static_cast<double>(pos[0]);
    incoming.y = static_cast<double>(pos[1]);
    incoming.z = static_cast<double>(pos[2]);
    incoming.value = xp_value;
    incoming.count = 1;
    incoming.age = 0;
    incoming.health = 5;
    /* XP_ORB_EV_TRY_MERGE_SPAWN = 1 */
    return callbacks_.on_xp_orb_event(1u, dim, 0ULL, best_target, &incoming);
}

bool StandaloneBdsPlatformSpi::handle_live_spawner_spawn_mob(
    void *bs_ptr, const void *actor_def_id, const float pos[3],
    bool natural_spawn, bool from_spawner
) {
    if (!bs_ptr || !actor_def_id || !pos || !callbacks_.on_entity_spawn_check) return false;
    char raw_id[192]{};
    size_t rlen = 0u;
    if (!bds_read_actor_def_id_raw(actor_def_id, raw_id, sizeof(raw_id), &rlen) || rlen == 0u) {
        return false;
    }
    std::string canon = normalize_bedrock_entity_id(std::string(raw_id, rlen));
    uint64_t type_hash = marrow_id_hash(canon.c_str());
    uint8_t packed_cat = lookup_entity_packed_category(canon);
    uint8_t mob_cat = packed_cat & 0x0Fu;
    uint8_t flags = 0u;
    if ((packed_cat & 0x10u) != 0u) flags |= (1u << 3u); /* SPAWN_FLAG_FRIENDLY */
    if ((packed_cat & 0x20u) != 0u) flags |= (1u << 4u); /* SPAWN_FLAG_PERSISTENT */
    /* SPAWN_REASON_NATURAL = 0, SPAWN_REASON_SPAWNER = 2, SPAWN_REASON_CHUNK_GENERATION = 1 */
    uint8_t reason = from_spawner ? 2u : (natural_spawn ? 0u : 1u);
    int32_t dim = resolve_dim_for_block_source(bs_ptr);
    return callbacks_.on_entity_spawn_check(
        0u /*SPAWN_KIND_CHECK*/, reason, mob_cat, flags, dim, 0u, type_hash,
        static_cast<double>(pos[0]), static_cast<double>(pos[1]), static_cast<double>(pos[2]));
}

bool StandaloneBdsPlatformSpi::handle_live_bs_set_block_pre(
    void *bs_ptr, int32_t x, int32_t y, int32_t z,
    const void *new_blk, int32_t update_flags,
    int32_t &out_dim, uint32_t &out_old_dense, uint32_t &out_new_dense
) {
    out_dim = 0;
    out_old_dense = 0u;
    out_new_dense = 0u;
    if (!bs_ptr) return false;
    /* Only intercept known live world BlockSources (ignore background chunkgen/temp sources). */
    bool known_bs = false;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto it = bs_to_dim_.find(bs_ptr);
        if (it != bs_to_dim_.end()) {
            known_bs = true;
            out_dim = it->second;
        }
    }
    if (!known_bs) return false;

    std::string new_name;
    out_new_dense = resolve_bds_block_to_dense(new_blk, &new_name);
    const void *old_blk = nullptr;
    std::string old_name;
    if (bds_get_block_raw(bs_ptr, x, y, z, &old_blk) && old_blk != nullptr) {
        out_old_dense = resolve_bds_block_to_dense(old_blk, &old_name);
    }
    if (out_old_dense == out_new_dense) return false;

    const bool new_is_custom = (!new_name.empty() && new_name != "minecraft:air" && new_name.find("minecraft:") != 0u);
    const bool old_is_custom = (!old_name.empty() && old_name != "minecraft:air" && old_name.find("minecraft:") != 0u);
    if (update_flags == 0 && !new_is_custom && !old_is_custom) {
        return false;
    }

    /* Locate nearest online player in this dim (within 24 blocks) as actor attribution. */
    uint64_t actor_pid = 0ULL;
    double best_d2 = 24.0 * 24.0;
    for (const auto &p : state_.list_players()) {
        if (p.dim != out_dim) continue;
        double dx = p.x - (static_cast<double>(x) + 0.5);
        double dy = p.y - (static_cast<double>(y) + 0.5);
        double dz = p.z - (static_cast<double>(z) + 0.5);
        double d2 = dx * dx + dy * dy + dz * dz;
        if (d2 < best_d2) {
            best_d2 = d2;
            actor_pid = p.entity_id;
        }
    }
    /* Skip distant vanilla noise unless it involves a custom mod block (e.g. torchmaster:*). */
    if (actor_pid == 0ULL && !new_is_custom && !old_is_custom) {
        return false;
    }

    const bool old_is_air = (out_old_dense == 0u || old_name == "minecraft:air");
    const bool new_is_air = (out_new_dense == 0u || new_name == "minecraft:air");

    if (!old_is_air && new_is_air && callbacks_.on_block_break) {
        std::string base = normalize_bedrock_block_id(strip_state_props(old_name));
        uint64_t bh = marrow_id_hash(base.c_str());
        if (callbacks_.on_block_break(actor_pid, out_dim, x, y, z, 0u, 0u, 0u, 0ULL, bh, out_old_dense)) {
            return true;
        }
    } else if (!new_is_air && callbacks_.on_block_place) {
        std::string base = normalize_bedrock_block_id(strip_state_props(new_name));
        uint64_t bh = marrow_id_hash(base.c_str());
        if (callbacks_.on_block_place(actor_pid, out_dim, x, y, z, 1u, 0u, 0u, bh, bh, out_new_dense)) {
            return true;
        }
    }
    return false;
}

void StandaloneBdsPlatformSpi::handle_live_bs_set_block_post(
    int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t new_dense
) {
    state_.set_block(dim, x, y, z, new_dense);
    if (callbacks_.on_block_changed) callbacks_.on_block_changed(dim, x, y, z, new_dense);
    void *bs = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        streamed_subchunks_.erase(pack_subchunk_key(dim, x >> 4, y >> 4, z >> 4));
        auto it = live_block_sources_.find(dim);
        if (it != live_block_sources_.end()) bs = it->second;
    }
    /* Immediately sync the subchunk when a custom Marrow block or plant changes so
     * stale-block cleanup & RightClickHarvest see authoritative state with 0-tick lag. */
    if (bs != nullptr && remapper_ != nullptr && callbacks_.on_dense_subchunk_ready) {
        const auto *e = remapper_->entry(new_dense);
        if (e != nullptr && (e->plant_kind != 0u || (e->mbx1_traits & MBX1_TRAIT_CUSTOM_MARROW) != 0u)) {
            const int32_t sx = x >> 4, sy = y >> 4, sz = z >> 4;
            uint32_t yzx[4096];
            for (int32_t ly = 0; ly < 16; ++ly) {
                for (int32_t lz = 0; lz < 16; ++lz) {
                    for (int32_t lx = 0; lx < 16; ++lx) {
                        const void *blk = nullptr;
                        uint32_t d = 0u;
                        if (bds_get_block_raw(bs, (sx << 4) + lx, (sy << 4) + ly, (sz << 4) + lz, &blk) && blk) {
                            d = resolve_bds_block_to_dense(blk, nullptr);
                        }
                        yzx[(ly << 8) | (lz << 4) | lx] = d;
                    }
                }
            }
            uint32_t gen = ++subchunk_gen_seq_;
            callbacks_.on_dense_subchunk_ready(dim, sx, sy, sz, gen, yzx, nullptr, nullptr);
        }
    }
}

void StandaloneBdsPlatformSpi::handle_live_player_leave_ptr(void *server_player) {
    uint64_t pid = 0ULL;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto it = live_player_ids_.find(server_player);
        if (it != live_player_ids_.end()) {
            pid = it->second;
            live_players_.erase(pid);
            live_player_ids_.erase(it);
        }
    }
    if (pid == 0ULL) {
        pid = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(server_player));
    }
    state_.remove_player(pid);
    if (callbacks_.on_player_leave) {
        callbacks_.on_player_leave(pid);
    }
}

int32_t StandaloneBdsPlatformSpi::handle_live_item_use_tx(
    void *tx, void *player, bool /*is_sender_authority*/, bool &out_handled_cancel
) {
    out_handled_cancel = false;
    if (!tx || !player) return 0;

    BdsItemUseRaw iu{};
    if (!bds_read_item_use_tx_raw(tx, &iu)) return 0;
    if (iu.action_type != 0 && iu.action_type != 1) return 0; /* Only UseOnBlock (0) & UseInAir (1) */

    int32_t dim = 0, px = 0, py = 0, pz = 0;
    void *bs = nullptr;
    uint64_t pid = sync_live_player_snapshot(player, dim, bs, px, py, pz);
    if (pid == 0ULL) return 0;

    char iname[128]{};
    size_t ilen = 0u;
    int32_t icnt = 0;
    uint64_t item_hash = 0ULL;
    if (bds_read_player_selected_item_raw(player, iname, sizeof(iname), &ilen, &icnt) && ilen > 0u) {
        item_hash = marrow_xxh64(iname, ilen, 0ULL);
    }

    uint64_t block_hash = 0ULL;
    uint32_t block_dense = 0u;
    int32_t face = (iu.action_type == 0) ? static_cast<int32_t>(iu.face) : -1;
    int32_t bx = (iu.action_type == 0) ? iu.bx : px;
    int32_t by = (iu.action_type == 0) ? iu.by : py;
    int32_t bz = (iu.action_type == 0) ? iu.bz : pz;
    if (iu.action_type == 0 && bs != nullptr) {
        const void *blk = nullptr;
        if (bds_get_block_raw(bs, iu.bx, iu.by, iu.bz, &blk) && blk != nullptr) {
            std::string bname;
            block_dense = resolve_bds_block_to_dense(blk, &bname);
            if (!bname.empty()) {
                std::string base = normalize_bedrock_block_id(strip_state_props(bname));
                block_hash = marrow_xxh64(base.data(), base.size(), 0ULL);
            }
            /* Refresh the interacted subchunk right before firing on_block_interact when
             * clicking a plant or custom block so WorldRead.get_block sees exact current age! */
            if (remapper_ != nullptr && callbacks_.on_dense_subchunk_ready) {
                const auto *e = remapper_->entry(block_dense);
                if (e != nullptr && (e->plant_kind != 0u || (e->mbx1_traits & MBX1_TRAIT_CUSTOM_MARROW) != 0u)) {
                    const int32_t sx = iu.bx >> 4, sy = iu.by >> 4, sz = iu.bz >> 4;
                    uint32_t yzx[4096];
                    for (int32_t ly = 0; ly < 16; ++ly) {
                        for (int32_t lz = 0; lz < 16; ++lz) {
                            for (int32_t lx = 0; lx < 16; ++lx) {
                                const void *sb = nullptr;
                                uint32_t d = 0u;
                                if (bds_get_block_raw(bs, (sx << 4) + lx, (sy << 4) + ly, (sz << 4) + lz, &sb) && sb) {
                                    d = resolve_bds_block_to_dense(sb, nullptr);
                                }
                                yzx[(ly << 8) | (lz << 4) | lx] = d;
                            }
                        }
                    }
                    uint32_t gen = ++subchunk_gen_seq_;
                    callbacks_.on_dense_subchunk_ready(dim, sx, sy, sz, gen, yzx, nullptr, nullptr);
                }
            }
        }
    }

    if (callbacks_.on_item_action) {
        if (callbacks_.on_item_action(pid, dim, item_hash, iu.hand, 0u, bx, by, bz, face, block_hash, block_dense)) {
            out_handled_cancel = true;
            return 0; /* InventoryTransactionError::NoError */
        }
    }
    if (iu.action_type == 0 && callbacks_.on_block_interact) {
        if (callbacks_.on_block_interact(pid, dim, bx, by, bz, iu.face, iu.hand, 0u, item_hash, block_hash, block_dense)) {
            out_handled_cancel = true;
            return 0;
        }
    }
    return 0;
}

bool StandaloneBdsPlatformSpi::mount_virtual_packs(const VirtualPackMount &packs, std::string &err_out) {
    std::string stage_root = !cfg_.server_dir.empty() ? cfg_.server_dir : cfg_.world_dir;
    if (stage_root.empty()) return true;

    std::string bp_dir;
    std::string rp_dir;
    if (!materialize_virtual_packs_to_dir(packs, stage_root, bp_dir, rp_dir, err_out)) {
        return false;
    }
    if (!cfg_.world_dir.empty()) {
        std::string bp_ver = extract_manifest_version_json(packs.bp_files);
        std::string rp_ver = extract_manifest_version_json(packs.rp_files);
        if (!write_world_pack_activation_json(cfg_.world_dir, packs.bp_uuid, packs.rp_uuid, err_out, bp_ver, rp_ver)) {
            return false;
        }
    }
    if (cfg_.target == PlatformTarget::WindowsBds || cfg_.target == PlatformTarget::LinuxBds) {
        if (!packs.rp_uuid.empty() && !cfg_.server_dir.empty()) {
            ensure_bds_server_properties_require_packs(cfg_.server_dir);
        }
    }
    return true;
}

uint32_t StandaloneBdsPlatformSpi::get_block_state(int32_t dim, int32_t x, int32_t y, int32_t z) const {
    void *bs = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto bsit = live_block_sources_.find(dim);
        if (bsit != live_block_sources_.end()) bs = bsit->second;
    }
    if (bs != nullptr) {
        const void *blk = nullptr;
        if (bds_get_block_raw(bs, x, y, z, &blk) && blk != nullptr) {
            return const_cast<StandaloneBdsPlatformSpi *>(this)->resolve_bds_block_to_dense(blk, nullptr);
        }
    }
    return state_.get_block(dim, x, y, z);
}

bool StandaloneBdsPlatformSpi::set_block_state(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t dense_state_id) {
    bool ok = state_.set_block(dim, x, y, z, dense_state_id);
    void *bs = nullptr;
    const void *bds_blk = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto bsit = live_block_sources_.find(dim);
        if (bsit != live_block_sources_.end()) bs = bsit->second;
        auto bit = dense_to_bds_block_.find(dense_state_id);
        if (bit != dense_to_bds_block_.end()) {
            bds_blk = bit->second;
        } else if (remapper_ != nullptr) {
            if (const auto *e = remapper_->entry(dense_state_id)) {
                auto nit = name_to_bds_block_.find(e->canonical_id);
                if (nit != name_to_bds_block_.end()) bds_blk = nit->second;
            }
        }
        if (bs != nullptr && bds_blk != nullptr) {
            streamed_subchunks_.erase(pack_subchunk_key(dim, x >> 4, y >> 4, z >> 4));
        }
    }
    if (bs != nullptr && bds_blk != nullptr) {
        return bds_set_block_raw(bs, x, y, z, bds_blk);
    }
    return ok;
}

uint8_t StandaloneBdsPlatformSpi::get_redstone_power(int32_t dim, int32_t x, int32_t y, int32_t z) const {
    return state_.get_redstone(dim, x, y, z);
}

BedrockLightSample StandaloneBdsPlatformSpi::get_light_at(int32_t dim, int32_t x, int32_t y, int32_t z) const {
    return state_.get_light(dim, x, y, z);
}

BedrockRaycastHit StandaloneBdsPlatformSpi::raycast_shapes(
    int32_t dim, double ox, double oy, double oz,
    double dx, double dy, double dz, double max_dist
) const {
    return state_.raycast(dim, ox, oy, oz, dx, dy, dz, max_dist);
}

std::optional<BedrockPlayerState> StandaloneBdsPlatformSpi::get_player(uint64_t entity_id) const {
    return state_.get_player(entity_id);
}

std::vector<BedrockPlayerState> StandaloneBdsPlatformSpi::list_players() const {
    return state_.list_players();
}

bool StandaloneBdsPlatformSpi::set_player_slot(uint64_t player_id, int32_t slot, const BedrockItemStack &stack) {
    return state_.set_player_slot(player_id, slot, stack);
}

bool StandaloneBdsPlatformSpi::set_player_motion(uint64_t player_id, double vx, double vy, double vz) {
    bool ok = state_.set_player_motion(player_id, vx, vy, vz);
    void *player_ptr = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto it = live_players_.find(player_id);
        if (it != live_players_.end()) player_ptr = it->second;
    }
    if (player_ptr != nullptr) {
        return bds_write_player_velocity_raw(player_ptr,
                                             static_cast<float>(vx),
                                             static_cast<float>(vy),
                                             static_cast<float>(vz),
                                             g_actor_mark_vel_dirty);
    }
    return ok;
}

bool StandaloneBdsPlatformSpi::add_player_xp(uint64_t player_id, int32_t amount, bool is_levels) {
    bool ok = state_.add_player_xp(player_id, amount, is_levels);
    void *player_ptr = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto it = live_players_.find(player_id);
        if (it != live_players_.end()) player_ptr = it->second;
    }
    if (player_ptr != nullptr) {
        return bds_add_player_xp_raw(player_ptr, amount, is_levels);
    }
    return ok;
}

bool StandaloneBdsPlatformSpi::set_player_xp_delay(uint64_t player_id, int32_t ticks) {
    return state_.set_player_xp_delay(player_id, ticks);
}

bool StandaloneBdsPlatformSpi::player_absorb_xp_batch(
    uint64_t player_id, const std::vector<std::pair<int32_t, int32_t>> &buckets
) {
    bool ok = state_.absorb_xp_batch(player_id, buckets);
    int64_t total = 0;
    for (const auto &b : buckets) {
        total += static_cast<int64_t>(b.first) * static_cast<int64_t>(b.second);
    }
    if (total > 0) {
        if (total > 0x7FFFFFFFLL) total = 0x7FFFFFFFLL;
        void *player_ptr = nullptr;
        {
            std::lock_guard<std::mutex> lk(live_mu_);
            auto it = live_players_.find(player_id);
            if (it != live_players_.end()) player_ptr = it->second;
        }
        if (player_ptr != nullptr) {
            bds_add_player_xp_raw(player_ptr, static_cast<int32_t>(total), false);
        }
    }
    return ok;
}

bool StandaloneBdsPlatformSpi::player_take_entity(uint64_t player_id, uint64_t entity_id, int32_t count) {
    return state_.record_take_entity(player_id, entity_id, count);
}

bool StandaloneBdsPlatformSpi::open_screen_for_player(uint64_t player_id, uint32_t screen_id, const std::string &title) {
    return state_.record_open_screen(player_id, screen_id, title);
}

std::optional<BedrockXpOrb> StandaloneBdsPlatformSpi::get_xp_orb(uint64_t orb_id) const {
    return state_.get_xp_orb(orb_id);
}

bool StandaloneBdsPlatformSpi::set_xp_orb(uint64_t orb_id, uint32_t mask, int32_t value, int32_t count, int32_t age) {
    bool ok = state_.set_xp_orb(orb_id, mask, value, count, age);
    void *orb_ptr = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto it = live_xp_orbs_.find(orb_id);
        if (it != live_xp_orbs_.end()) orb_ptr = it->second;
    }
    if (orb_ptr != nullptr) {
        bds_write_xp_orb_raw(orb_ptr, mask, value, age);
    }
    return ok;
}

uint64_t StandaloneBdsPlatformSpi::spawn_xp_orb(int32_t dim, double x, double y, double z, int32_t value) {
    uint64_t id = state_.spawn_xp_orb(dim, x, y, z, value);
    void *bs = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto it = live_block_sources_.find(dim);
        if (it != live_block_sources_.end()) bs = it->second;
    }
    if (bs != nullptr && g_xp_orb_spawn_orbs != nullptr) {
        bds_spawn_xp_orbs_raw(bs, static_cast<float>(x), static_cast<float>(y), static_cast<float>(z),
                              value, g_xp_orb_spawn_orbs);
    }
    return id;
}

std::vector<BedrockEntityInfo> StandaloneBdsPlatformSpi::query_entities_box(
    int32_t dim, double min_x, double min_y, double min_z,
    double max_x, double max_y, double max_z, uint64_t type_filter_hash
) const {
    auto out = state_.query_entities_box(dim, min_x, min_y, min_z, max_x, max_y, max_z, type_filter_hash);
    const uint64_t xp_hash = marrow_id_hash("minecraft:experience_orb");
    const uint64_t xp_bedrock_hash = marrow_id_hash("minecraft:xp_orb");
    if (type_filter_hash == 0ULL || type_filter_hash == xp_hash || type_filter_hash == xp_bedrock_hash) {
        void *bs = nullptr;
        {
            std::lock_guard<std::mutex> lk(live_mu_);
            auto it = live_block_sources_.find(dim);
            if (it != live_block_sources_.end()) bs = it->second;
        }
        if (bs != nullptr) {
            void *orb_ptrs[64]{};
            size_t cnt = 0u;
            if (bds_fetch_entities_raw(bs, 0x45 /*ExperienceOrb*/,
                                       static_cast<float>(min_x), static_cast<float>(min_y), static_cast<float>(min_z),
                                       static_cast<float>(max_x), static_cast<float>(max_y), static_cast<float>(max_z),
                                       orb_ptrs, 64u, &cnt)) {
                for (size_t i = 0; i < cnt; ++i) {
                    BedrockXpOrb orb{};
                    if (!bds_read_xp_orb_raw(orb_ptrs[i], dim, &orb) || orb.orb_id == 0ULL) continue;
                    bool exists = false;
                    for (const auto &e : out) {
                        if (e.entity_id == orb.orb_id) { exists = true; break; }
                    }
                    if (!exists) {
                        BedrockEntityInfo info{};
                        info.entity_id = orb.orb_id;
                        info.type_hash = xp_hash;
                        info.type_id = "minecraft:experience_orb";
                        info.dim = dim;
                        info.x = orb.x;
                        info.y = orb.y;
                        info.z = orb.z;
                        info.mob_category = 7u;
                        info.alive = true;
                        out.push_back(std::move(info));
                    }
                }
            }
        }
    }
    return out;
}

bool StandaloneBdsPlatformSpi::despawn_entity(uint64_t entity_id) {
    bool ok = state_.despawn_entity(entity_id);
    void *ent_ptr = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto oit = live_xp_orbs_.find(entity_id);
        if (oit != live_xp_orbs_.end()) {
            ent_ptr = oit->second;
            live_xp_orbs_.erase(oit);
        }
        auto eit = live_entities_.find(entity_id);
        if (eit != live_entities_.end()) {
            if (!ent_ptr) ent_ptr = eit->second;
            live_entities_.erase(eit);
        }
    }
    if (ent_ptr != nullptr) {
        return bds_actor_remove_raw(ent_ptr);
    }
    return ok;
}

std::optional<std::vector<uint8_t>> StandaloneBdsPlatformSpi::get_entity_custom_data(
    uint64_t entity_id, const std::string &mod_id
) const {
    return state_.get_custom_data(entity_id, mod_id);
}

bool StandaloneBdsPlatformSpi::set_entity_custom_data(
    uint64_t entity_id, const std::string &mod_id, const uint8_t *data, size_t len
) {
    bool ok = state_.set_custom_data(entity_id, mod_id, data, len);
    if (ok) {
        state_.save_custom_data_to_disk();
    }
    return ok;
}

std::vector<std::pair<uint64_t, uint8_t>> StandaloneBdsPlatformSpi::entity_type_categories() const {
    return BdsStateStore::default_vanilla_entity_categories();
}

std::vector<std::pair<std::string, uint8_t>> StandaloneBdsPlatformSpi::entity_type_registry() const {
    return BdsStateStore::default_vanilla_entity_registry();
}

bool StandaloneBdsPlatformSpi::spawn_item_entity(
    int32_t dim, double x, double y, double z,
    const std::string &item_id, int32_t count
) {
    if (item_id.empty() || count <= 0) return false;
    void *bs = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto it = live_block_sources_.find(dim);
        if (it != live_block_sources_.end()) bs = it->second;
    }
    if (bs != nullptr && g_item_stack_ctor_str != nullptr && g_item_stack_dtor != nullptr && g_spawner_spawn_item != nullptr) {
        return bds_spawn_item_raw(bs, item_id.c_str(), item_id.size(), count,
                                  static_cast<float>(x), static_cast<float>(y), static_cast<float>(z),
                                  g_item_stack_ctor_str, g_item_stack_dtor, g_spawner_spawn_item);
    }
    return true;
}

bool StandaloneBdsPlatformSpi::drop_block_loot(
    int32_t dim, int32_t x, int32_t y, int32_t z,
    uint32_t dense_state_id, uint64_t /*player_id*/,
    uint16_t /*tool_slot*/, uint64_t subtract_item_hash,
    uint32_t subtract_count, uint32_t flags
) {
    std::string base_id;
    std::string fallback_item;
    if (remapper_ != nullptr) {
        if (const auto *e = remapper_->entry(dense_state_id)) {
            base_id = !e->base_block_id.empty() ? e->base_block_id : strip_state_props(e->canonical_id);
            fallback_item = !e->block_item_id.empty() ? e->block_item_id : base_id;
        }
    }
    if (base_id.empty()) return false;

    /* Deterministic coordinate-mixed roll for vanilla crop drops (matches vanilla loot tables). */
    int32_t seed_data[4] = {dim, x, y, z};
    uint64_t roll = marrow_xxh64(seed_data, sizeof(seed_data), g_bds_tick_counter.load(std::memory_order_relaxed) + 0x4C4F4F54ULL);
    int32_t bonus_0_2 = static_cast<int32_t>(roll % 3ULL); /* 0..2 extra */

    std::vector<std::pair<std::string, int32_t>> drops;
    if (base_id == "minecraft:wheat") {
        drops.emplace_back("minecraft:wheat", 1);
        drops.emplace_back("minecraft:wheat_seeds", 1 + bonus_0_2);
    } else if (base_id == "minecraft:carrots") {
        drops.emplace_back("minecraft:carrot", 2 + bonus_0_2);
    } else if (base_id == "minecraft:potatoes") {
        drops.emplace_back("minecraft:potato", 2 + bonus_0_2);
    } else if (base_id == "minecraft:beetroots" || base_id == "minecraft:beetroot") {
        drops.emplace_back("minecraft:beetroot", 1);
        drops.emplace_back("minecraft:beetroot_seeds", 1 + bonus_0_2);
    } else if (base_id == "minecraft:nether_wart") {
        drops.emplace_back("minecraft:nether_wart", 2 + bonus_0_2);
    } else if (base_id == "minecraft:cocoa") {
        drops.emplace_back("minecraft:cocoa_beans", 3);
    } else if (base_id == "minecraft:sugar_cane" || base_id == "minecraft:reeds") {
        drops.emplace_back("minecraft:sugar_cane", 1);
    } else if (base_id == "minecraft:cactus") {
        drops.emplace_back("minecraft:cactus", 1);
    } else if (!fallback_item.empty()) {
        drops.emplace_back(fallback_item, 1);
    }

    /* Apply RightClickHarvest replant-seed subtraction (`DROP_LOOT_SUBTRACT_CLONE` = bit 0). */
    const bool do_subtract = ((flags & 1u) != 0u || subtract_count > 0u) && subtract_item_hash != 0ULL;
    if (do_subtract && subtract_count > 0u) {
        int32_t rem = static_cast<int32_t>(subtract_count);
        for (auto &d : drops) {
            if (rem <= 0) break;
            if (marrow_id_hash(d.first.c_str()) == subtract_item_hash) {
                int32_t take = std::min(d.second, rem);
                d.second -= take;
                rem -= take;
            }
        }
    }

    for (const auto &d : drops) {
        if (d.second <= 0) continue;
        state_.record_loot_drop(dim, x, y, z, dense_state_id, d.first, d.second);
        spawn_item_entity(dim, static_cast<double>(x) + 0.5, static_cast<double>(y) + 0.5,
                          static_cast<double>(z) + 0.5, d.first, d.second);
    }
    return true;
}

bool StandaloneBdsPlatformSpi::damage_player_item(
    uint64_t player_id, uint16_t slot, uint32_t amount,
    bool &out_broke, uint32_t &out_remaining, uint32_t &out_max_damage
) {
    out_broke = false;
    out_remaining = 0u;
    out_max_damage = 0u;
    auto ps = state_.get_player(player_id);
    if (!ps.has_value()) return false;
    int32_t s = (slot == 0xFFFFu || slot == 40u) ? ps->selected_slot : static_cast<int32_t>(slot);
    if (s < 0 || s >= 42) return false;
    if (ps->slots[s].count <= 0 || ps->slots[s].item_hash == 0ULL) return false;
    /* Standard tool durability tracking in state_ (250 iron-tier default). */
    out_max_damage = 250u;
    out_remaining = (amount < out_max_damage) ? (out_max_damage - amount) : 0u;
    out_broke = (out_remaining == 0u);
    return true;
}

bool StandaloneBdsPlatformSpi::player_add_exhaustion(uint64_t player_id, float amount) {
    state_.record_exhaustion(player_id, amount);
    return true;
}

bool StandaloneBdsPlatformSpi::player_swing(uint64_t /*player_id*/, uint8_t /*hand*/) {
    state_.record_swing();
    return true;
}

bool StandaloneBdsPlatformSpi::send_player_message(uint64_t /*player_id*/, uint8_t /*kind*/, const std::string &msg) {
    state_.record_message(msg);
    return true;
}

bool StandaloneBdsPlatformSpi::play_sound(
    uint64_t /*sound_hash*/, int32_t /*dim*/, double /*x*/, double /*y*/, double /*z*/,
    float /*volume*/, float /*pitch*/
) {
    state_.record_sound();
    return true;
}

std::vector<BedrockEntityInfo> StandaloneBdsPlatformSpi::list_mirrored_entities() const {
    return state_.list_entities();
}

bool StandaloneBdsPlatformSpi::peer_supports_marrow_proto(uint64_t player_id) const {
    return state_.peer_supports_marrow_proto(player_id);
}

bool StandaloneBdsPlatformSpi::send_custom_s2c_packet(
    uint64_t player_id, uint64_t channel_hash, const uint8_t *payload, size_t len
) {
    /* Hard vanilla-safety invariant: NEVER send custom packets to non-MarrowProto peers. */
    if (!state_.peer_supports_marrow_proto(player_id)) {
        return false;
    }
    auto framed = encode_custom_packet_frame(channel_hash, payload, len);
    if (framed.empty()) return false;
    state_.record_s2c_packet(player_id, channel_hash, payload, len);
    if (raw_sender_) {
        return raw_sender_(player_id, BEDROCK_MARROW_CUSTOM_PACKET_ID, framed.data(), framed.size());
    }
    void *sp = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        auto it = live_players_.find(player_id);
        if (it != live_players_.end()) sp = it->second;
    }
    if (sp != nullptr && g_script_msg_pkt_ctor != nullptr && g_script_msg_pkt_dtor != nullptr) {
        std::string b64 = base64url_encode(framed.data(), framed.size());
        return bds_send_script_msg_to_player_raw(
            sp, "marrow:net", 10u, b64.c_str(), b64.size(),
            g_script_msg_pkt_ctor, g_script_msg_pkt_dtor
        );
    }
    return true;
}

bool StandaloneBdsPlatformSpi::send_custom_c2s_packet(
    uint64_t channel_hash, const uint8_t *payload, size_t len
) {
    auto framed = encode_custom_packet_frame(channel_hash, payload, len);
    if (framed.empty()) return false;
    void *ci = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        ci = live_client_instance_;
    }
    if (ci != nullptr && g_script_msg_pkt_ctor != nullptr && g_script_msg_pkt_dtor != nullptr) {
        std::string b64 = base64url_encode(framed.data(), framed.size());
        return gdk_send_script_msg_to_server_raw(
            ci, "marrow:net", 10u, b64.c_str(), b64.size(),
            g_script_msg_pkt_ctor, g_script_msg_pkt_dtor
        );
    }
    return false;
}

bool StandaloneBdsPlatformSpi::get_live_client_state(GdkClientLiveState &out) const {
    std::lock_guard<std::mutex> lk(live_mu_);
    out = gdk_live_state_;
    return out.valid;
}

void StandaloneBdsPlatformSpi::handle_live_login_packet(
    void *snh, const void *net_id, const void *login_pkt_sp
) {
    if (!snh || !net_id || !login_pkt_sp) return;
    std::vector<char> b64_buf(65536u, '\0');
    size_t b64_len = 0u;
    uint32_t proto_ver = 0u;
    if (bds_read_login_pkt_jwt_data_raw(login_pkt_sp, b64_buf.data(), b64_buf.size(), &b64_len) && b64_len > 0u) {
        std::string b64(b64_buf.data(), b64_len);
        auto decoded = base64url_decode(b64);
        if (decoded.has_value() && !decoded->empty()) {
            std::string json(reinterpret_cast<const char *>(decoded->data()), decoded->size());
            proto_ver = parse_marrow_proto_from_client_jwt(json);
        }
    }
    PendingLoginPeer peer{};
    std::memcpy(peer.net_id_176, net_id, sizeof(peer.net_id_176));
    peer.proto_ver = proto_ver;
    peer.tick_seen = g_bds_tick_counter.load(std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        live_snh_ = snh;
        if (pending_login_peers_.size() >= 64u) {
            pending_login_peers_.erase(pending_login_peers_.begin());
        }
        pending_login_peers_.push_back(peer);
    }
    std::fprintf(stderr, "[marrow-bds] LoginPacket clientData inspected: MarrowProto=%u (%s)\n",
                 static_cast<unsigned>(proto_ver), proto_ver > 0u ? "marrow-capable" : "vanilla-isolated");
}

void StandaloneBdsPlatformSpi::handle_live_script_message_read(void *pkt_ptr) {
    if (!pkt_ptr) return;
    char id_buf[64]{};
    size_t id_len = 0u;
    std::vector<char> val_buf(65536u, '\0');
    size_t val_len = 0u;
    if (!bds_read_script_msg_pkt_raw(pkt_ptr, id_buf, sizeof(id_buf), &id_len,
                                     val_buf.data(), val_buf.size(), &val_len)) {
        return;
    }
    if (id_len != 10u || std::memcmp(id_buf, "marrow:net", 10u) != 0) {
        return;
    }
    /* Neutralize messageId in-place (SSO, zero leak) so Bedrock script engine ignores it. */
    bds_clear_script_msg_id_sso_raw(pkt_ptr);
    if (val_len == 0u) return;

    auto raw = base64url_decode(std::string(val_buf.data(), val_len));
    if (!raw.has_value() || raw->size() < MRWP_HEADER_BYTES) return;
    auto frame = decode_custom_packet_frame(raw->data(), raw->size());
    if (!frame.has_value()) return;

    if (cfg_.target == PlatformTarget::WindowsGdk) {
        if (callbacks_.on_custom_s2c_packet) {
            callbacks_.on_custom_s2c_packet(frame->channel_hash, frame->payload.data(), frame->payload.size());
        }
    } else {
        /* Attribute inbound C2S packet on BDS to an active MarrowProto peer. */
        uint64_t sender_pid = 0ULL;
        for (const auto &p : state_.list_players()) {
            if (state_.peer_supports_marrow_proto(p.entity_id)) {
                sender_pid = p.entity_id;
                break;
            }
        }
        if (sender_pid != 0ULL && callbacks_.on_custom_c2s_packet) {
            callbacks_.on_custom_c2s_packet(sender_pid, frame->channel_hash,
                                            frame->payload.data(), frame->payload.size());
        }
    }
}

void StandaloneBdsPlatformSpi::record_live_gdk_frame_camera(const void *not_null_ci_ptr) {
    void *ci = nullptr;
    GdkClientLiveState cs{};
    const bool ok = gdk_extract_ci_from_not_null_raw(not_null_ci_ptr, &ci) && ci != nullptr &&
                    gdk_read_lrp_camera_raw(ci, &cs) && cs.has_camera_matrices;
    std::lock_guard<std::mutex> lk(gdk_cam_mu_);
    GdkCameraSample &s = gdk_cam_ring_[gdk_cam_seq_ % gdk_cam_ring_.size()];
    s = GdkCameraSample{};
    s.seq = ++gdk_cam_seq_; /* menu frames count too, so the numbers stay in step with the render thread */
    s.valid = ok;
    if (!ok) return;
    s.cam[0] = cs.cam_x;
    s.cam[1] = cs.cam_y;
    s.cam[2] = cs.cam_z;
    s.yaw = cs.yaw;
    s.pitch = cs.pitch;
    s.fov_deg = cs.fov_deg;
    std::memcpy(s.view_cm, cs.view_cm, sizeof(s.view_cm));
    std::memcpy(s.proj_cm, cs.proj_cm, sizeof(s.proj_cm));
}

size_t StandaloneBdsPlatformSpi::recent_client_cameras(GdkCameraSample *out, size_t cap) const {
    std::lock_guard<std::mutex> lk(gdk_cam_mu_);
    const size_t n = std::min<size_t>({cap, gdk_cam_ring_.size(), static_cast<size_t>(gdk_cam_seq_)});
    for (size_t i = 0; i < n; ++i) out[i] = gdk_cam_ring_[(gdk_cam_seq_ - 1u - i) % gdk_cam_ring_.size()];
    return n;
}

void StandaloneBdsPlatformSpi::handle_live_gdk_update_graphics(const void *not_null_ci_ptr) {
    void *ci = nullptr;
    if (!gdk_extract_ci_from_not_null_raw(not_null_ci_ptr, &ci) || ci == nullptr) {
        return;
    }
    void *lp = nullptr;
    gdk_ci_get_local_player_raw(ci, &lp);

    bool is_hud = false;
    if (g_ci_is_screen_name != nullptr) {
        gdk_ci_is_screen_name_raw(ci, "hud_screen", 10u, g_ci_is_screen_name, &is_hud);
    }

    GdkClientLiveState ls{};
    ls.valid = true;
    ls.in_world = false;
    ls.vanilla_menu_open = (lp == nullptr) || !is_hud;

    void *lp_bs = nullptr;
    int32_t lp_dim = 0;
    if (lp != nullptr) {
        /* CI::vt[+0x470] returns Level* on GDK 1.26.7101.0; resolve active Dimension* & BlockSource* via Level::getDimension. */
        if (!gdk_read_level_dim_and_bs_raw(ci, lp, &lp_dim, &lp_bs, &ls)) {
            gdk_read_lp_dim_and_bs_raw(lp, &lp_dim, &lp_bs);
        }
        uint64_t day_t = 6000ULL;
        if (gdk_read_day_time_raw(lp, &day_t)) {
            ls.world_day_time = day_t;
        }
        ls.world_game_time = g_gdk_tick_counter.load(std::memory_order_relaxed);
        gdk_read_level_id_raw(lp, ls.world_id);
        const uint64_t ceid = bds_canonical_entity_id(
            static_cast<uint64_t>(reinterpret_cast<uintptr_t>(lp)) & 0x7FFFFFFFULL
        );
        if (gdk_read_lrp_camera_raw(ci, &ls)) {
            ls.in_world = true;
            ls.player_entity_id = ceid;
            ls.dim = lp_dim;
        } else {
            BdsPlayerRawSnap snap{};
            if (bds_read_player_snap_raw(lp, &snap) &&
                std::isfinite(snap.x) && std::isfinite(snap.y) && std::isfinite(snap.z)) {
                ls.in_world = true;
                ls.player_entity_id = bds_canonical_entity_id(snap.entity_id);
                ls.dim = snap.marrow_dim;
                ls.x = static_cast<double>(snap.x);
                ls.y = static_cast<double>(snap.y);
                ls.z = static_cast<double>(snap.z);
                ls.cam_x = ls.x;
                ls.cam_y = ls.y + 1.62;
                ls.cam_z = ls.z;
                ls.yaw = snap.yaw;
                ls.pitch = snap.pitch;
            } else if (gdk_read_lp_fallback_pos_raw(lp, ls.x, ls.y, ls.z)) {
                ls.in_world = true;
                ls.player_entity_id = ceid;
                ls.dim = lp_dim;
                ls.cam_x = ls.x;
                ls.cam_y = ls.y + 1.62;
                ls.cam_z = ls.z;
            }
        }

        /* Probe block at camera eye to determine submerged fogType (0=air, 1=water, 2=lava, 3=snow). */
        if (ls.in_world && lp_bs != nullptr) {
            const void *eye_blk = nullptr;
            if (bds_get_block_raw(lp_bs,
                                  static_cast<int32_t>(std::floor(ls.cam_x)),
                                  static_cast<int32_t>(std::floor(ls.cam_y)),
                                  static_cast<int32_t>(std::floor(ls.cam_z)), &eye_blk) && eye_blk != nullptr) {
                char ename[128]{};
                size_t elen = 0u;
                if (bds_read_block_name_raw(eye_blk, ename, sizeof(ename), &elen) && elen > 0u) {
                    std::string es(ename, elen);
                    if (es.find("lava") != std::string::npos) ls.camera_fog_type = 2u;
                    else if (es.find("water") != std::string::npos) ls.camera_fog_type = 1u;
                    else if (es.find("powder_snow") != std::string::npos) ls.camera_fog_type = 3u;
                }
            }
        }

        if (ls.in_world && gdk_read_hit_result_raw(lp, &ls) && ls.target_kind == 1u && lp_bs != nullptr) {
            const void *tgt_blk = nullptr;
            if (bds_get_block_raw(lp_bs, ls.target_bx, ls.target_by, ls.target_bz, &tgt_blk) && tgt_blk != nullptr) {
                ls.target_block_state_id = resolve_bds_block_to_dense(tgt_blk, nullptr);
            }
        }

        if (ls.in_world) {
            BedrockPlayerState ps{};
            ps.entity_id = ls.player_entity_id;
            ps.name = "LocalPlayer";
            ps.dim = ls.dim;
            ps.x = ls.x;
            ps.y = ls.y;
            ps.z = ls.z;
            ps.yaw = ls.yaw;
            ps.pitch = ls.pitch;
            ps.target_kind = ls.target_kind;
            ps.target_face = ls.target_face;
            ps.target_bx = ls.target_bx;
            ps.target_by = ls.target_by;
            ps.target_bz = ls.target_bz;
            ps.target_x = ls.target_x;
            ps.target_y = ls.target_y;
            ps.target_z = ls.target_z;
            ps.target_entity = ls.target_entity;
            state_.upsert_player(ps);
        }
    } else {
        state_.clear_players();
    }

    {
        std::lock_guard<std::mutex> lk(live_mu_);
        live_client_instance_ = ci;
        if (lp_bs != nullptr) {
            live_block_sources_[lp_dim] = lp_bs;
            bs_to_dim_[lp_bs] = lp_dim;
        }
        gdk_live_state_ = ls;
    }
}

void StandaloneBdsPlatformSpi::on_client_world_joined() {
    std::lock_guard<std::mutex> lk(live_mu_);
    streamed_subchunks_.clear();
    bds_block_to_dense_.clear();
    dense_to_bds_block_.clear();
    name_to_bds_block_.clear();
    block_registry_indexed_ = false;
    client_chunks_.reset();
}

StandaloneBdsPlatformSpi::SectionRead StandaloneBdsPlatformSpi::prove_section_read(void *bs, int32_t px, int32_t pz) {
    /* Trust the direct read only where it says the same as the game's own BlockSource::getBlock, on a chunk that has
     * something in it. */
    int16_t min_y = 0;
    const void *chunk = bs_loaded_chunk_raw(bs, px >> 4, pz >> 4);
    if (chunk == nullptr) return SectionRead::Unproven;
    const size_t n = engine_chunk_section_count(chunk);
    if (n == 0u || !bs_min_y_raw(bs, &min_y)) return SectionRead::Differs;
    size_t packed = 0u;
    for (size_t i = 0u; i < n; ++i) {
        EngineSectionView v;
        if (!read_engine_section(chunk, i, v)) continue;
        if (v.bits != 0u) ++packed;
        for (uint32_t k = 0u; k < 512u; ++k) {
            const uint32_t at = (k * 1237u) & 4095u; /* spread over the section */
            const int32_t x = static_cast<int32_t>(at >> 8u), z = static_cast<int32_t>((at >> 4u) & 15u),
                          y = static_cast<int32_t>(at & 15u);
            const void *blk = nullptr;
            if (!bds_get_block_raw(bs, ((px >> 4) << 4) + x, min_y + static_cast<int32_t>(i) * 16 + y,
                                   ((pz >> 4) << 4) + z, &blk) ||
                blk != engine_section_block(v, static_cast<uint32_t>(x), static_cast<uint32_t>(y),
                                            static_cast<uint32_t>(z))) {
                return SectionRead::Differs;
            }
        }
    }
    return (packed != 0u) ? SectionRead::Works : SectionRead::Unproven;
}

std::string StandaloneBdsPlatformSpi::client_chunk_status() const {
    const auto &s = client_chunks_.stats();
    std::ostringstream oss;
    oss << "{\"read\":\""
        << (section_read_ == SectionRead::Works ? "sections" : section_read_ == SectionRead::Differs ? "blocks" : "none")
        << "\",\"blocks\":\""
        << (engine_blocks_ == EngineBlocks::Work ? "game" : engine_blocks_ == EngineBlocks::Differ ? "names" : "none")
        << "\",\"states\":" << (remapper_ != nullptr ? remapper_->count() : 0u) << ",\"loaded\":" << s.loaded << ",\"columns_sent\":" << s.columns_sent << ",\"sections_sent\":"
        << s.sections_sent << ",\"blocks_changed\":" << s.blocks_changed << ",\"last_us\":" << s.last_us
        << ",\"worst_us\":" << s.worst_us << "}";
    return oss.str();
}

void StandaloneBdsPlatformSpi::pump_client_world_ingest(uint64_t tick) {
    if (cfg_.target != PlatformTarget::WindowsGdk) return;
    int32_t px = 0, py = 0, pz = 0;
    double cam_x = 0.0, cam_z = 0.0;
    bool in_world = false;
    void *ci = nullptr;
    {
        std::lock_guard<std::mutex> lk(live_mu_);
        ci = live_client_instance_;
        in_world = gdk_live_state_.in_world;
        if (in_world) {
            cam_x = gdk_live_state_.cam_x;
            cam_z = gdk_live_state_.cam_z;
            px = static_cast<int32_t>(std::floor(gdk_live_state_.cam_x));
            py = static_cast<int32_t>(std::floor(gdk_live_state_.cam_y));
            pz = static_cast<int32_t>(std::floor(gdk_live_state_.cam_z));
        }
    }
    if (!in_world) return;
    /* Look the BlockSource up again on every tick. The one the last rendered frame saw is freed while the
     * player leaves a world, and ticks go on during that time without a new frame. */
    void *level = nullptr;
    void *bs = nullptr;
    int32_t dim = 0;
    if (!gdk_ci_get_local_player_raw(ci, &level) || level == nullptr ||
        !gdk_read_level_dim_and_bs_raw(ci, level, &dim, &bs, nullptr) || bs == nullptr) {
        std::lock_guard<std::mutex> lk(live_mu_);
        gdk_live_state_.in_world = false;
        return;
    }
    ensure_block_registry_indexed();

    int16_t min_y = 0;
    if (section_read_ == SectionRead::Unproven) section_read_ = prove_section_read(bs, px, pz);
    if (section_read_ == SectionRead::Works && bs_min_y_raw(bs, &min_y)) {
        ClientChunkStream::Engine engine;
        engine.min_y = min_y;
        engine.chunk = [bs](int32_t cx, int32_t cz) -> const void * { return bs_loaded_chunk_raw(bs, cx, cz); };
        engine.dense = [this](const void *block) { return resolve_bds_block_to_dense(block, nullptr); };
        ClientChunkStream::Sink sink;
        sink.section = callbacks_.on_client_section;
        sink.unload = callbacks_.on_chunk_unload;
        sink.block_changed = callbacks_.on_block_changed;
        client_chunks_.pump(dim, cam_x, cam_z, engine, sink);
    } else if (section_read_ == SectionRead::Differs) {
        /* Block by block, slower and with light worked out from the blocks. */
        stream_subchunks_near_player(dim, bs, px, py, pz, tick, 3, -2, 1, 2);
    }
}

/* ---------------------------------------------------------------------------
 * InMemoryBdsPlatformSpi
 * --------------------------------------------------------------------------- */

InMemoryBdsPlatformSpi::InMemoryBdsPlatformSpi(const std::string &world_dir, uint64_t seed)
    : StandaloneBdsPlatformSpi(BdsSpiConfig{
          PlatformTarget::InMemoryTest,
          BEDROCK_HOST_MC_CODE,
          BEDROCK_HOST_SIGS_VERSION,
          world_dir,
          world_dir,
          "",
          seed,
          false
      }) {}

bool InMemoryBdsPlatformSpi::install_hooks(const BedrockHostCallbacks &callbacks, std::string & /*err_out*/) {
    test_cb_ = callbacks;
    in_mem_hooks_installed_ = true;
    return true;
}

void InMemoryBdsPlatformSpi::remove_hooks() noexcept {
    in_mem_hooks_installed_ = false;
    test_cb_ = BedrockHostCallbacks{};
    state().save_custom_data_to_disk();
}

void InMemoryBdsPlatformSpi::fire_tick(uint64_t tick, int32_t dim) {
    if (test_cb_.on_server_tick) test_cb_.on_server_tick(tick, dim);
}

void InMemoryBdsPlatformSpi::fire_chunk_load(int32_t dim, int32_t cx, int32_t cz) {
    if (test_cb_.on_chunk_load) test_cb_.on_chunk_load(dim, cx, cz);
}

void InMemoryBdsPlatformSpi::fire_chunk_unload(int32_t dim, int32_t cx, int32_t cz) {
    if (test_cb_.on_chunk_unload) test_cb_.on_chunk_unload(dim, cx, cz);
}

void InMemoryBdsPlatformSpi::fire_player_join(const BedrockPlayerState &player, const std::string &login_jwt) {
    BedrockPlayerState copy = player;
    uint32_t proto = state().register_peer_login_jwt(copy.entity_id, login_jwt);
    copy.marrow_proto_enabled = (proto >= MARROW_BEDROCK_PROTO_VERSION);
    state().upsert_player(copy);
    if (test_cb_.on_player_join) test_cb_.on_player_join(copy);
}

void InMemoryBdsPlatformSpi::fire_player_leave(uint64_t player_id) {
    state().remove_player(player_id);
    if (test_cb_.on_player_leave) test_cb_.on_player_leave(player_id);
}

bool InMemoryBdsPlatformSpi::fire_xp_orb(
    uint8_t ev_kind, int32_t dim, uint64_t player_id,
    const BedrockXpOrb &primary, const BedrockXpOrb *other
) {
    state().upsert_xp_orb(primary);
    if (other != nullptr) state().upsert_xp_orb(*other);
    if (test_cb_.on_xp_orb_event) {
        return test_cb_.on_xp_orb_event(ev_kind, dim, player_id, primary, other);
    }
    return false;
}

bool InMemoryBdsPlatformSpi::fire_entity_spawn(
    uint8_t spawn_kind, uint8_t reason, uint8_t mob_cat, uint8_t flags,
    int32_t dim, uint32_t player_id, uint64_t entity_type_hash,
    double x, double y, double z
) {
    if (test_cb_.on_entity_spawn_check) {
        return test_cb_.on_entity_spawn_check(spawn_kind, reason, mob_cat, flags,
                                              dim, player_id, entity_type_hash, x, y, z);
    }
    return false;
}

bool InMemoryBdsPlatformSpi::fire_item_action(
    uint64_t player_id, int32_t dim, uint64_t item_hash, uint8_t hand,
    uint32_t flags, int32_t bx, int32_t by, int32_t bz, int32_t face,
    uint64_t block_hash, uint32_t block_state_id
) {
    if (test_cb_.on_item_action) {
        return test_cb_.on_item_action(player_id, dim, item_hash, hand, flags, bx, by, bz, face, block_hash, block_state_id);
    }
    return false;
}

bool InMemoryBdsPlatformSpi::fire_block_interact(
    uint64_t player_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
    uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
    uint64_t block_hash, uint32_t block_state_id
) {
    if (test_cb_.on_block_interact) {
        return test_cb_.on_block_interact(player_id, dim, bx, by, bz, face, hand, flags, item_hash, block_hash, block_state_id);
    }
    return false;
}

bool InMemoryBdsPlatformSpi::fire_block_place(
    uint64_t player_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
    uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
    uint64_t block_hash, uint32_t block_state_id
) {
    if (test_cb_.on_block_place) {
        return test_cb_.on_block_place(player_id, dim, bx, by, bz, face, hand, flags, item_hash, block_hash, block_state_id);
    }
    return false;
}

bool InMemoryBdsPlatformSpi::fire_block_break(
    uint64_t player_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
    uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
    uint64_t block_hash, uint32_t block_state_id
) {
    if (test_cb_.on_block_break) {
        return test_cb_.on_block_break(player_id, dim, bx, by, bz, face, hand, flags, item_hash, block_hash, block_state_id);
    }
    return false;
}

void InMemoryBdsPlatformSpi::fire_c2s_packet(
    uint64_t player_id, uint64_t channel_hash, const uint8_t *payload, size_t len
) {
    if (test_cb_.on_custom_c2s_packet) {
        test_cb_.on_custom_c2s_packet(player_id, channel_hash, payload, len);
    }
}

void InMemoryBdsPlatformSpi::fire_world_save() {
    state().save_custom_data_to_disk();
    if (test_cb_.on_world_save) test_cb_.on_world_save();
}

} /* namespace marrow::bedrock */
