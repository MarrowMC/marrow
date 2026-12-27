/* Standalone Bedrock Dedicated Server (Windows & Linux) BedrockPlatformSpi implementations:
 * - StandaloneBdsPlatformSpi: live BDS symbol/sigscan hook installer + world pack staging +
 *   vanilla-safe JWT peer tracking + atomic entity CUSTOM_DATA persistence.
 * - InMemoryBdsPlatformSpi: deterministic in-memory world/entity/player/pack SPI for CI and
 *   live `marrow.dll` end-to-end verification without requiring a proprietary BDS binary.
 */

#ifndef MARROW_BEDROCK_BDS_PLATFORM_SPI_HPP
#define MARROW_BEDROCK_BDS_PLATFORM_SPI_HPP

#include "marrow/bedrock/bedrock_spi.hpp"
#include "marrow/bedrock/hook_engine.hpp"
#include "marrow/bedrock/sig_scanner.hpp"

#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

struct BdsSpiConfig {
    PlatformTarget target = PlatformTarget::WindowsBds;
    uint32_t       mc_version_code = BEDROCK_HOST_MC_CODE;
    std::string    version_key = BEDROCK_HOST_SIGS_VERSION;
    std::string    server_dir;
    std::string    world_dir;
    std::string    sigs_toml_path;
    uint64_t       world_seed = 0;
    bool           require_all_hooks = false;
};

struct RecordedS2cPacket {
    uint64_t player_id = 0;
    uint64_t channel_hash = 0;
    std::vector<uint8_t> payload;
};

struct RecordedLootDrop {
    int32_t  dim = 0;
    int32_t  x = 0;
    int32_t  y = 0;
    int32_t  z = 0;
    uint32_t state_id = 0;
    std::string item_id;
    int32_t  count = 0;
};

/* Shared authoritative state and persistence layer used by both live BDS hooks and
 * deterministic in-memory BDS test harnesses. */
class BdsStateStore {
public:
    void set_world_dir(const std::string &dir) { world_dir_ = dir; }
    const std::string &world_dir() const noexcept { return world_dir_; }

    uint32_t get_block(int32_t dim, int32_t x, int32_t y, int32_t z) const;
    bool     set_block(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t dense_state);
    uint8_t  get_redstone(int32_t dim, int32_t x, int32_t y, int32_t z) const;
    void     set_redstone(int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t power);
    BedrockLightSample get_light(int32_t dim, int32_t x, int32_t y, int32_t z) const;
    void     set_light(int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t block_l, uint8_t sky_l);
    BedrockRaycastHit raycast(int32_t dim, double ox, double oy, double oz,
                              double dx, double dy, double dz, double max_dist) const;

    void upsert_player(const BedrockPlayerState &player);
    void remove_player(uint64_t player_id);
    void clear_players();
    std::optional<BedrockPlayerState> get_player(uint64_t player_id) const;
    std::vector<BedrockPlayerState>   list_players() const;

    bool set_player_slot(uint64_t player_id, int32_t slot, const BedrockItemStack &stack);
    bool set_player_motion(uint64_t player_id, double vx, double vy, double vz);
    bool add_player_xp(uint64_t player_id, int32_t amount, bool is_levels);
    bool set_player_xp_delay(uint64_t player_id, int32_t ticks);
    bool absorb_xp_batch(uint64_t player_id, const std::vector<std::pair<int32_t, int32_t>> &buckets);
    bool record_take_entity(uint64_t player_id, uint64_t entity_id, int32_t count);
    bool record_open_screen(uint64_t player_id, uint32_t screen_id, const std::string &title);

    void upsert_xp_orb(const BedrockXpOrb &orb);
    std::optional<BedrockXpOrb> get_xp_orb(uint64_t orb_id) const;
    bool set_xp_orb(uint64_t orb_id, uint32_t mask, int32_t value, int32_t count, int32_t age);
    uint64_t spawn_xp_orb(int32_t dim, double x, double y, double z, int32_t value);

    void upsert_entity(const BedrockEntityInfo &info);
    std::vector<BedrockEntityInfo> list_entities() const;
    std::vector<BedrockEntityInfo> query_entities_box(
        int32_t dim, double min_x, double min_y, double min_z,
        double max_x, double max_y, double max_z, uint64_t type_filter_hash) const;
    bool despawn_entity(uint64_t entity_id);

    void record_loot_drop(int32_t dim, int32_t x, int32_t y, int32_t z,
                          uint32_t state_id, const std::string &item_id, int32_t count);
    std::vector<RecordedLootDrop> drain_recorded_loot_drops();
    void record_exhaustion(uint64_t player_id, float amount);
    uint64_t swing_calls() const noexcept { return swing_calls_; }
    void record_swing() noexcept { ++swing_calls_; }
    uint64_t sound_calls() const noexcept { return sound_calls_; }
    void record_sound() noexcept { ++sound_calls_; }
    std::vector<std::string> drain_recorded_messages();
    void record_message(const std::string &msg);

    static std::vector<std::pair<std::string, uint8_t>> default_vanilla_entity_registry();

    std::optional<std::vector<uint8_t>> get_custom_data(uint64_t entity_id, const std::string &mod_id) const;
    bool set_custom_data(uint64_t entity_id, const std::string &mod_id, const uint8_t *data, size_t len);
    bool save_custom_data_to_disk() const;
    bool load_custom_data_from_disk();

    /* Negotiates peer MarrowProto version from LoginPacket clientData JWT. */
    uint32_t register_peer_login_jwt(uint64_t player_id, const std::string &jwt_or_json);
    void     set_peer_marrow_proto(uint64_t player_id, uint32_t proto_ver);
    bool     peer_supports_marrow_proto(uint64_t player_id) const;

    void record_s2c_packet(uint64_t player_id, uint64_t channel_hash, const uint8_t *payload, size_t len);
    std::vector<RecordedS2cPacket> drain_recorded_s2c();

    uint64_t take_entity_calls() const noexcept { return take_entity_calls_; }
    uint32_t last_opened_screen_id() const noexcept { return last_opened_screen_id_; }
    std::string last_opened_screen_title() const;

    static std::vector<std::pair<uint64_t, uint8_t>> default_vanilla_entity_categories();

private:
    static uint64_t pack_block_key(int32_t dim, int32_t x, int32_t y, int32_t z) noexcept;

    mutable std::mutex mu_;
    std::string world_dir_;
    std::unordered_map<uint64_t, uint32_t> blocks_;
    std::unordered_map<uint64_t, uint8_t>  redstone_;
    std::unordered_map<uint64_t, BedrockLightSample> light_;
    std::unordered_map<uint64_t, BedrockPlayerState> players_;
    std::unordered_map<uint64_t, BedrockXpOrb>       xp_orbs_;
    std::unordered_map<uint64_t, BedrockEntityInfo>  entities_;
    std::unordered_map<uint64_t, uint32_t>           peer_proto_;
    /* Outer key: entity_id -> (mod_id -> bytes) */
    std::unordered_map<uint64_t, std::unordered_map<std::string, std::vector<uint8_t>>> custom_data_;
    std::vector<RecordedS2cPacket> s2c_packets_;
    std::vector<RecordedLootDrop>  loot_drops_;
    std::vector<std::string>       player_messages_;
    uint64_t next_orb_id_ = 100000ULL;
    uint64_t take_entity_calls_ = 0;
    uint64_t swing_calls_ = 0;
    uint64_t sound_calls_ = 0;
    uint32_t last_opened_screen_id_ = 0;
    std::string last_opened_screen_title_;
};

/* Writes/updates Bedrock `world_behavior_packs.json` and `world_resource_packs.json`
 * inside `world_dir` referencing the staged BP/RP UUIDs and versions. */
bool write_world_pack_activation_json(const std::string &world_dir,
                                      const std::string &bp_uuid,
                                      const std::string &rp_uuid,
                                      std::string &err_out,
                                      const std::string &bp_ver_json = "[1,0,0]",
                                      const std::string &rp_ver_json = "[1,0,0]");

/* Live standalone BDS BedrockPlatformSpi using sig_scanner + HookManager (MIT). */
class StandaloneBdsPlatformSpi : public BedrockPlatformSpi {
public:
    explicit StandaloneBdsPlatformSpi(BdsSpiConfig cfg);
    ~StandaloneBdsPlatformSpi() override;

    PlatformTarget target() const noexcept override { return cfg_.target; }
    uint32_t       mc_version_code() const noexcept override { return cfg_.mc_version_code; }
    std::string    world_save_dir() const override { return cfg_.world_dir; }
    uint64_t       world_seed() const noexcept override { return cfg_.world_seed; }
    void           bind_block_remapper(DenseBlockRemapper *remapper) override { remapper_ = remapper; }

    bool install_hooks(const BedrockHostCallbacks &callbacks, std::string &err_out) override;
    void remove_hooks() noexcept override;
    bool mount_virtual_packs(const VirtualPackMount &packs, std::string &err_out) override;

    uint32_t get_block_state(int32_t dim, int32_t x, int32_t y, int32_t z) const override;
    bool     set_block_state(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t dense_state_id) override;
    uint8_t  get_redstone_power(int32_t dim, int32_t x, int32_t y, int32_t z) const override;
    BedrockLightSample get_light_at(int32_t dim, int32_t x, int32_t y, int32_t z) const override;
    BedrockRaycastHit  raycast_shapes(int32_t dim, double ox, double oy, double oz,
                                      double dx, double dy, double dz, double max_dist) const override;

    std::optional<BedrockPlayerState> get_player(uint64_t entity_id) const override;
    std::vector<BedrockPlayerState>   list_players() const override;
    bool set_player_slot(uint64_t player_id, int32_t slot, const BedrockItemStack &stack) override;
    bool set_player_motion(uint64_t player_id, double vx, double vy, double vz) override;
    bool add_player_xp(uint64_t player_id, int32_t amount, bool is_levels) override;
    bool set_player_xp_delay(uint64_t player_id, int32_t ticks) override;
    bool player_absorb_xp_batch(uint64_t player_id, const std::vector<std::pair<int32_t, int32_t>> &buckets) override;
    bool player_take_entity(uint64_t player_id, uint64_t entity_id, int32_t count) override;
    bool open_screen_for_player(uint64_t player_id, uint32_t screen_id, const std::string &title) override;

    std::optional<BedrockXpOrb> get_xp_orb(uint64_t orb_id) const override;
    bool set_xp_orb(uint64_t orb_id, uint32_t mask, int32_t value, int32_t count, int32_t age) override;
    uint64_t spawn_xp_orb(int32_t dim, double x, double y, double z, int32_t value) override;
    std::vector<BedrockEntityInfo> query_entities_box(
        int32_t dim, double min_x, double min_y, double min_z,
        double max_x, double max_y, double max_z, uint64_t type_filter_hash) const override;
    bool despawn_entity(uint64_t entity_id) override;

    std::optional<std::vector<uint8_t>> get_entity_custom_data(uint64_t entity_id, const std::string &mod_id) const override;
    bool set_entity_custom_data(uint64_t entity_id, const std::string &mod_id, const uint8_t *data, size_t len) override;
    std::vector<std::pair<uint64_t, uint8_t>> entity_type_categories() const override;
    std::vector<std::pair<std::string, uint8_t>> entity_type_registry() const override;

    bool drop_block_loot(int32_t dim, int32_t x, int32_t y, int32_t z,
                         uint32_t dense_state_id, uint64_t player_id,
                         uint16_t tool_slot, uint64_t subtract_item_hash,
                         uint32_t subtract_count, uint32_t flags) override;
    bool spawn_item_entity(int32_t dim, double x, double y, double z,
                           const std::string &item_id, int32_t count) override;
    bool damage_player_item(uint64_t player_id, uint16_t slot, uint32_t amount,
                            bool &out_broke, uint32_t &out_remaining, uint32_t &out_max_damage) override;
    bool player_add_exhaustion(uint64_t player_id, float amount) override;
    bool player_swing(uint64_t player_id, uint8_t hand) override;
    bool send_player_message(uint64_t player_id, uint8_t kind, const std::string &msg) override;
    bool play_sound(uint64_t sound_hash, int32_t dim, double x, double y, double z,
                    float volume, float pitch) override;
    std::vector<BedrockEntityInfo> list_mirrored_entities() const override;

    bool peer_supports_marrow_proto(uint64_t player_id) const override;
    bool send_custom_s2c_packet(uint64_t player_id, uint64_t channel_hash,
                                const uint8_t *payload, size_t len) override;
    bool send_custom_c2s_packet(uint64_t channel_hash, const uint8_t *payload, size_t len) override;
    bool get_live_client_state(GdkClientLiveState &out) const override;
    size_t recent_client_cameras(GdkCameraSample *out, size_t cap) const override;
    void pump_client_world_ingest(uint64_t tick) override;
    void on_client_world_joined() override;
    std::string client_chunk_status() const override;

    BdsStateStore &state() noexcept { return state_; }
    const BdsStateStore &state() const noexcept { return state_; }
    size_t installed_hook_count() const noexcept { return hooks_.active_count(); }
    const std::vector<std::string> &resolved_hook_ids() const noexcept { return resolved_hooks_; }
    const std::vector<std::string> &unresolved_hook_ids() const noexcept { return unresolved_hooks_; }

    /* Optional outbound packet transport hook (wired to BDS NetworkSystem::send in live process). */
    using RawPacketSenderFn = std::function<bool(uint64_t player_id, uint16_t packet_id, const uint8_t *raw, size_t len)>;
    void set_raw_packet_sender(RawPacketSenderFn fn) { raw_sender_ = std::move(fn); }

    /* Live BDS & GDK 26.71 engine bridge callbacks (invoked from C ABI detours). */
    void handle_live_player_tick(void *server_player);
    int32_t handle_live_item_use_tx(void *tx, void *player, bool is_sender_authority, bool &out_handled_cancel);
    void handle_live_player_leave_ptr(void *server_player);
    bool handle_live_xp_orb_player_touch(void *orb_ptr, void *player_ptr);
    bool handle_live_xp_orb_try_merge(void *bs_ptr, const float pos[3], int32_t xp_value);
    bool handle_live_spawner_spawn_mob(void *bs_ptr, const void *actor_def_id, const float pos[3],
                                       bool natural_spawn, bool from_spawner);
    bool handle_live_bs_set_block_pre(void *bs_ptr, int32_t x, int32_t y, int32_t z,
                                      const void *new_blk, int32_t update_flags,
                                      int32_t &out_dim, uint32_t &out_old_dense, uint32_t &out_new_dense);
    void handle_live_bs_set_block_post(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t new_dense);
    void handle_live_login_packet(void *snh, const void *net_id, const void *login_pkt_sp);
    void handle_live_script_message_read(void *pkt_ptr);
    void handle_live_gdk_update_graphics(const void *not_null_ci_ptr);
    /* Called right after the game finished building a frame: records the camera that frame used. */
    void record_live_gdk_frame_camera(const void *not_null_ci_ptr);
    void record_gdk_jwt_injection() noexcept { gdk_jwt_injections_.fetch_add(1u, std::memory_order_relaxed); }
    uint64_t gdk_jwt_injections() const noexcept { return gdk_jwt_injections_.load(std::memory_order_relaxed); }

private:
    struct PendingLoginPeer {
        uint8_t  net_id_176[176]{};
        uint32_t proto_ver = 0;
        uint64_t tick_seen = 0;
    };
    uint64_t sync_live_player_snapshot(void *server_player, int32_t &out_dim, void *&out_bs,
                                       int32_t &out_bx, int32_t &out_by, int32_t &out_bz);
    void ensure_block_registry_indexed();
    void ensure_block_source_set_block_hooked(void *bs);
    int32_t resolve_dim_for_block_source(void *bs) const;
    uint32_t resolve_bds_block_to_dense(const void *bds_block, std::string *out_name = nullptr);
    /* Gives one engine block state its dense ID, described by the game itself where its layout checks out. */
    uint32_t register_bds_block(const void *bds_block, const std::string &block_id);
    void stream_subchunks_near_player(int32_t dim, void *bs, int32_t px, int32_t py, int32_t pz,
                                      uint64_t now_tick, int32_t radius = 2, int32_t dy_lo = -1,
                                      int32_t dy_hi = 2, int max_per_tick = 2);
    void poll_nearby_xp_orbs(int32_t dim, void *bs, double px, double py, double pz);

    BdsSpiConfig         cfg_;
    SigTable             sigs_;
    HookManager          hooks_;
    BedrockHostCallbacks callbacks_;
    BdsStateStore        state_;
    DenseBlockRemapper  *remapper_ = nullptr;
    RawPacketSenderFn    raw_sender_;
    std::vector<std::string> resolved_hooks_;
    std::vector<std::string> unresolved_hooks_;

    /* Live BDS 26.71 pointer maps & subchunk stream cache (protected by live_mu_). */
    mutable std::mutex live_mu_;
    std::unordered_map<uint64_t, void *>        live_players_;
    std::unordered_map<void *, uint64_t>        live_player_ids_;
    std::unordered_map<uint64_t, void *>        live_entities_;
    std::unordered_map<uint64_t, void *>        live_xp_orbs_;
    std::unordered_map<int32_t, void *>         live_block_sources_;
    std::unordered_map<void *, int32_t>         bs_to_dim_;
    std::unordered_map<const void *, uint32_t>  bds_block_to_dense_;
    std::unordered_map<uint32_t, const void *>  dense_to_bds_block_;
    std::unordered_map<std::string, const void *> name_to_bds_block_;
    std::unordered_map<uint64_t, uint64_t>      streamed_subchunks_;

    /* The client's own chunks (client tick only). */
    enum class SectionRead : uint8_t { Unproven, Works, Differs };
    SectionRead prove_section_read(void *bs, int32_t px, int32_t pz);
    SectionRead       section_read_ = SectionRead::Unproven;
    enum class EngineBlocks : uint8_t { Unproven, Work, Differ };
    EngineBlocks      engine_blocks_ = EngineBlocks::Unproven;
    ClientChunkStream client_chunks_;
    bool     block_registry_indexed_ = false;
    bool     bs_set_block_hooked_ = false;
    uint32_t subchunk_gen_seq_ = 1u;
    void    *live_snh_ = nullptr;
    void    *live_client_instance_ = nullptr;
    std::vector<PendingLoginPeer> pending_login_peers_;
    GdkClientLiveState gdk_live_state_{};
    mutable std::mutex gdk_cam_mu_;
    std::array<GdkCameraSample, 16> gdk_cam_ring_{};
    uint64_t           gdk_cam_seq_ = 0;
    std::atomic<uint64_t> gdk_jwt_injections_{0};
};

/* Deterministic in-memory BDS SPI for unit/integration tests and live marrow.dll verification. */
class InMemoryBdsPlatformSpi : public StandaloneBdsPlatformSpi {
public:
    explicit InMemoryBdsPlatformSpi(const std::string &world_dir, uint64_t seed = 42ULL);

    bool install_hooks(const BedrockHostCallbacks &callbacks, std::string &err_out) override;
    void remove_hooks() noexcept override;

    /* Test-driver helpers that fire the installed host callbacks directly. */
    void fire_tick(uint64_t tick, int32_t dim = 0);
    void fire_chunk_load(int32_t dim, int32_t cx, int32_t cz);
    void fire_chunk_unload(int32_t dim, int32_t cx, int32_t cz);
    void fire_player_join(const BedrockPlayerState &player, const std::string &login_jwt);
    void fire_player_leave(uint64_t player_id);
    bool fire_xp_orb(uint8_t ev_kind, int32_t dim, uint64_t player_id,
                     const BedrockXpOrb &primary, const BedrockXpOrb *other = nullptr);
    bool fire_entity_spawn(uint8_t spawn_kind, uint8_t reason, uint8_t mob_cat, uint8_t flags,
                           int32_t dim, uint32_t player_id, uint64_t entity_type_hash,
                           double x, double y, double z);
    bool fire_item_action(uint64_t player_id, int32_t dim, uint64_t item_hash, uint8_t hand,
                          uint32_t flags, int32_t bx, int32_t by, int32_t bz, int32_t face,
                          uint64_t block_hash = 0ULL, uint32_t block_state_id = 0u);
    bool fire_block_interact(uint64_t player_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                             uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
                             uint64_t block_hash = 0ULL, uint32_t block_state_id = 0u);
    bool fire_block_place(uint64_t player_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                          uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
                          uint64_t block_hash = 0ULL, uint32_t block_state_id = 0u);
    bool fire_block_break(uint64_t player_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                          uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
                          uint64_t block_hash = 0ULL, uint32_t block_state_id = 0u);
    void fire_c2s_packet(uint64_t player_id, uint64_t channel_hash, const uint8_t *payload, size_t len);
    void fire_world_save();

    bool hooks_installed() const noexcept { return in_mem_hooks_installed_; }

private:
    BedrockHostCallbacks test_cb_;
    bool in_mem_hooks_installed_ = false;
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_BDS_PLATFORM_SPI_HPP */
