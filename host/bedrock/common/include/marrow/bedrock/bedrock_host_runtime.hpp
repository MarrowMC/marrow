/* BedrockHostRuntime: Standalone native C++20 Marrow host orchestrating `marrow.dll` /
 * `libmarrow.so` over `BedrockPlatformSpi`.
 *
 * Owns:
 * - 128-byte-aligned 4096 B HostFrame (Bedrock version code, HCAP_*)
 * - All disjoint DualSpscRings (client/server event+cmd, diag, chunk_ingest, world_meta,
 *   entity_mirror, lossy_net_rx/tx) + 256 B MSE1 server_event_region mailbox
 * - Synchronous HostQuery (1..37) & HostSyncCall (1..413) router with C++ noexcept boundary
 *   and thread-local reentrancy guard
 * - DenseBlockRemapper (0..N u32 + MBF1 + XZY->YZX subchunk ingestion)
 * - MBPK / MBCT `.clot` loading + virtual BP/RP pack mount before world load
 * - World identity (`MWM1`), `marrow.Save` (`world_dir`), 42-slot `MEM1` player/entity mirror,
 *   XP orb bridge, `HOOK_ENTITY_SPAWN`, `CUSTOM_DATA`, vanilla-safe JWT networking,
 *   UDP sideband, and loopback Agent HTTP server.
 */

#ifndef MARROW_BEDROCK_HOST_RUNTIME_HPP
#define MARROW_BEDROCK_HOST_RUNTIME_HPP

#include "marrow/bedrock/agent_http_server.hpp"
#include "marrow/bedrock/bedrock_spi.hpp"
#include "marrow/bedrock/block_remapper.hpp"
#include "marrow/bedrock/client_atmosphere.hpp"
#include "marrow/bedrock/jwt_proto.hpp"
#include "marrow/bedrock/mbpk_loader.hpp"
#include "marrow/bedrock/nbt_codec.hpp"
#include "marrow/bedrock/tier2_bridges.hpp"
#include "marrow/bedrock/udp_sideband.hpp"
#include "marrow_cpp_trampoline.hpp"
#include "marrow_host_core.h"

#include <array>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

/* One line from the runtime or a mod (`marrow.Log`, load errors, dropped commands). */
struct HostLogLine {
    uint64_t    seq = 0;
    uint8_t     level = 0;  /* 0 info, 1 warning, 2 error */
    std::string source;     /* Mod id, or "runtime" */
    std::string message;
};

/* `<level> <source>: <message>` for log files and consoles. */
std::string format_log_line(const HostLogLine &line);

struct BedrockHostConfig {
    std::string marrow_lib_path;   /* Path to marrow.dll / libmarrow.so */
    std::string game_dir;          /* Server/client root directory (configs, .marrow/) */
    std::string world_dir;         /* Active world save directory for marrow.Save */
    std::vector<std::string> clot_paths; /* `.clot` bundles to mmap & mount */
    bool        is_server = true;
    bool        headless = true;
    bool        enable_agent_http = true;
    uint16_t    agent_http_port = 0; /* 0 = ephemeral loopback port */
    bool        enable_udp_sideband = false;
    uint16_t    udp_port = 0;
    uint32_t    mc_version_code = BEDROCK_HOST_MC_CODE;
    std::string vanilla_rp_dir;      /* Optional Bedrock vanilla RP dir for Data.read_data_resource + MLC2 */
    std::string vanilla_bp_dir;      /* Optional Bedrock vanilla BP dir for Data.read_data_resource */
    /* Optional client/agent hooks supplied by GdkClientHost. */
    std::function<void(uint64_t tick, float partial_tick)>              on_client_tick_cb;
    std::function<void(uint16_t flags, const uint8_t *buf, size_t len)> on_mrhi_submit;
    std::function<void(const MarrowMrhiResourceRecord &rec)>            on_mrhi_resource;
    std::function<void(uint32_t screen_id, bool open, const std::string &title)> on_open_screen;
    std::function<std::vector<uint8_t>()>                               screenshot_provider;
    std::function<std::string()>                                        tree_provider;
    std::function<std::string()>                                        bench_provider;
    std::function<AgentHttpResponse(const std::string &)>               act_handler;
    std::function<AgentHttpResponse(const std::string &)>               wait_handler;
    std::function<std::string()>                                        extra_state_json;
    /* Receives every runtime and mod log line on the dispatching thread. Unset = stderr. */
    std::function<void(const HostLogLine &line)>                        on_log;
};

struct BedrockRuntimeStats {
    uint64_t client_ticks = 0;
    uint64_t server_ticks = 0;
    uint64_t chunks_ingested = 0;
    uint64_t cmds_drained = 0;
    uint64_t mrhi_submits = 0;
    uint64_t mrhi_resources = 0;
    uint64_t xp_orb_events = 0;
    uint64_t entity_spawn_checks = 0;
    uint64_t item_actions = 0;
    uint64_t block_interacts = 0;
    uint64_t block_places = 0;
    uint64_t block_breaks = 0;
    uint64_t loot_drops = 0;
    uint64_t custom_packets_sent = 0;
    uint64_t custom_packets_received = 0;
    uint64_t custom_packets_blocked_vanilla = 0;
    uint32_t last_trap_count = 0;
};

class BedrockHostRuntime {
public:
    explicit BedrockHostRuntime(BedrockPlatformSpi &spi);
    ~BedrockHostRuntime();

    BedrockHostRuntime(const BedrockHostRuntime &) = delete;
    BedrockHostRuntime &operator=(const BedrockHostRuntime &) = delete;

    /* Loads marrow.dll, initializes HostFrame + rings + sync router, mounts .clot MBPK/MBCT
     * packs via SPI, calls marrow_init + HOOK_INIT + HOOK_REGISTER_CONTENT + HOOK_WORLD_LOAD,
     * and installs platform hooks. */
    bool start(const BedrockHostConfig &cfg, std::string &err_out);

    /* Triggers HOOK_WORLD_SAVE + HOOK_SHUTDOWN + marrow_shutdown cleanly (BLD-001: never
     * unloads marrow.dll). */
    void stop() noexcept;

    bool is_started() const noexcept { return started_; }

    /* Engine event drivers (invoked by SPI hooks or directly by tests). */
    void on_server_tick(uint64_t tick, int32_t dim);
    void on_chunk_subchunk_loaded(int32_t dim, int32_t sx, int32_t sy, int32_t sz,
                                  uint32_t generation,
                                  const uint32_t layer0_xzy[4096],
                                  const uint32_t *layer1_xzy_opt,
                                  uint32_t water_runtime_id,
                                  const uint8_t *sky_light_2048 = nullptr,
                                  const uint8_t *block_light_2048 = nullptr,
                                  const uint32_t *biomes_64 = nullptr);
    void on_chunk_unloaded(int32_t dim, int32_t cx, int32_t cz, uint32_t generation);
    void on_player_join(const BedrockPlayerState &player);
    void on_player_leave(uint64_t player_entity_id);

    /* Fires HOOK_XP_ORB via MSE1 mailbox; returns true if mods cancelled vanilla behavior. */
    bool on_xp_orb_event(uint8_t ev_kind, int32_t dim, uint64_t player_id,
                         const BedrockXpOrb &primary, const BedrockXpOrb *other = nullptr,
                         uint8_t removal_reason = 255u, uint32_t flags = 0u,
                         int32_t player_xp_delay = 0);

    /* Fires HOOK_ENTITY_SPAWN via MSE1 mailbox; returns true if mods cancelled the spawn. */
    bool on_entity_spawn_check(uint8_t spawn_kind, uint8_t reason, uint8_t mob_cat,
                               uint8_t flags, int32_t dim, uint32_t player_id,
                               uint64_t entity_type_hash, double x, double y, double z);

    /* Fires HOOK_ITEM_ACTION via HostFrame interaction mailbox; returns true if cancelled. */
    bool on_item_action(uint64_t player_entity_id, int32_t dim, uint64_t item_hash,
                        uint8_t hand, uint32_t flags, int32_t bx, int32_t by, int32_t bz,
                        int32_t face, uint64_t block_hash = 0ULL, uint32_t block_state_id = 0u);

    /* Fires HOOK_BLOCK_INTERACT via EV_BLOCK_INTERACT + HostFrame; returns true if cancelled. */
    bool on_block_interact(uint64_t player_entity_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                           uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
                           uint64_t block_hash = 0ULL, uint32_t block_state_id = 0u);

    /* Fires HOOK_BLOCK_PLACE via EV_BLOCK_PLACE + HostFrame; returns true if cancelled. */
    bool on_block_place(uint64_t player_entity_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                        uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
                        uint64_t block_hash = 0ULL, uint32_t block_state_id = 0u);

    /* Fires HOOK_BLOCK_BREAK via EV_BLOCK_BREAK + HostFrame; returns true if cancelled. */
    bool on_block_break(uint64_t player_entity_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                        uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
                        uint64_t block_hash = 0ULL, uint32_t block_state_id = 0u);

    /* Pushes an already-remapped YZX dense u32 subchunk into ChunkIngestRing and refreshes MBF1/MBX1. */
    void on_dense_subchunk_ready(int32_t dim, int32_t sx, int32_t sy, int32_t sz,
                                 uint32_t generation, const uint32_t states_yzx[4096],
                                 const uint8_t *sky_light_2048 = nullptr,
                                 const uint8_t *block_light_2048 = nullptr);

    /* A section of the client's world, new or changed. False when the ring has no room for it. */
    bool on_client_section(const ClientSection &section);
    /* One block changed in the world of this side (`WorldRead.block_changes`). */
    void on_block_changed(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t state);

    /* Publishes DenseBlockRemapper's MBF1 v1 & MBX1 v1 snapshots if changed. */
    bool publish_block_facts_mbf1(bool force = false);

    /* Publishes static MRG1 minecraft:entity_type registry snapshot aligned 1:1 with categories. */
    bool publish_entity_registry_mrg1();

    /* Delivers an inbound C2S custom packet (from a MarrowProto peer) into PacketArena C2S. */
    bool on_custom_c2s_packet(uint64_t player_entity_id, uint64_t channel_hash,
                              const uint8_t *payload, size_t len);

    /* Delivers an inbound S2C custom packet (from a Marrow BDS server) into PacketArena S2C. */
    bool on_custom_s2c_packet(uint64_t channel_hash, const uint8_t *payload, size_t len);

    /* Safely dispatches any queued C2S/S2C net hooks on the owning tick/render thread. */
    void flush_pending_net_hooks();

    /* Queries QUERY_UI_TREE_JSON safely from the caller's thread (must hold runtime lock). */
    std::string query_ui_tree_json();

    /* Queries QUERY_MOD_LIST_JSON safely from the caller's thread (must hold runtime lock). */
    std::string query_mod_list_json();

    /* Formats a `GET /bench` JSON payload including loaded mod slots for `marrow dev`. */
    std::string build_agent_bench_json();

    /* Validates `rel_path` strictly under `<game_dir>/.marrow/dev/` and invokes `marrow_reload_mod`. */
    bool reload_mod_slot(uint32_t slot, const std::string &rel_path, std::string &err_out);

    /* Validates that `rel_path` is confined under `.marrow/dev/` with a shared library suffix. */
    static bool is_safe_dev_rel_path(const std::string &rel_path) noexcept;

    /* Drains server/client CmdRings + S2C PacketArena and applies commands via SPI. */
    size_t drain_commands();

    /* Sets a mod's config value at the next tick and tells the mods (HOOK_CONFIG_RELOAD). Any thread. */
    void queue_config(std::string key, std::string value);
    /* Applies the queued ones. Dispatching thread only. */
    void apply_queued_config();

    /* Empties the runtime's DiagRing into the kept lines (`GET /logs`) and `BedrockHostConfig::on_log`. */
    void drain_logs();

    /* Kept log lines in the runtime agent's `GET /logs` format; `query` is the part after `?`. */
    std::string build_agent_logs_json(const std::string &query) const;

    /* A client joined another world: forgets the last one's blocks and entities, starts a new world epoch and
     * fires HOOK_WORLD_LOAD, so mods drop what they remembered. */
    /* `world_id` picks the folder that this world's marrow.Save data lives in (client_world_dir). */
    void on_client_world_joined(int32_t dim, const std::string &world_id = {});
    /* Saves what the mods stored for the world and closes its folder. */
    void on_client_world_left();

    /* The local player changed dimension within the same world. */
    void on_client_dimension_changed(int32_t dim);

    /* Triggers HOOK_WORLD_SAVE (flushes marrow.Save blobs + SPI custom data). */
    void on_world_save();

    /* Publishes WorldIdentity + WorldInfo + dimension names into MWM1 world_meta_ring. */
    void publish_world_metadata(int32_t dim, uint64_t game_time, uint64_t day_time,
                                float rain_level = 0.0f, float thunder_level = 0.0f);

    /* Tells client mods about sun, fog, weather and camera (MGM1 gpu_meta_ring) and fills the matching
     * HostFrame fields. Cheap to call every frame: only changes are sent. */
    void publish_client_view(const GdkClientLiveState &cs);

    /* Publishes active players + entities into MEM1 entity_mirror_ring. */
    void publish_entity_and_player_mirror(uint32_t tick);

    /* Accessors for diagnostics, remapper, frame, and tests. */
    DenseBlockRemapper       &block_remapper() noexcept { return block_remapper_; }
    const DenseBlockRemapper &block_remapper() const noexcept { return block_remapper_; }
    const MarrowRuntimeLib   &runtime_lib() const noexcept { return lib_; }
    MarrowHostFrame          &host_frame() noexcept { return frame_; }
    const MarrowHostFrame    &host_frame() const noexcept { return frame_; }
    MarrowDualRing           *client_event_ring() noexcept { return &client_event_ring_; }
    const BedrockRuntimeStats &stats() const noexcept { return stats_; }
    const MbctLookup         &mbct() const noexcept { return mbct_; }
    const std::vector<VirtualPackMount> &mounted_packs() const noexcept { return mounted_packs_; }
    uint16_t agent_http_port() const noexcept { return agent_http_.port(); }
    const std::string &agent_http_token() const noexcept { return agent_http_.token(); }
    const std::string &agent_control_json_path() const noexcept { return agent_http_.control_json_path(); }

    /* Tier 2 subsystem bridges & off-heap region publishers */
    BedrockPublishedSlotTable &published_slots() noexcept { return published_slots_; }
    BedrockPortAndCraftBridge &port_craft() noexcept { return port_craft_; }
    BedrockClientVfxBridge    &client_vfx() noexcept { return client_vfx_; }
    BedrockTooltipBridge      &tooltips() noexcept { return tooltips_; }
    BedrockAssetTranslator    &assets() noexcept { return assets_; }
    bool publish_host_locale_mlc2(const std::string &locale_tag,
                                  const std::map<std::string, std::string> &translations);
    bool publish_client_recipes_mrb1(const std::vector<Mrb1RecipeEntry> &recipes);

    /* Public dispatch wrapper setting the thread-local reentrancy guard. */
    uint32_t dispatch_hook(uint64_t hook_bit);

    /* Public helper for verifying reentrancy guard state on current thread. */
    static bool is_in_host_upcall_on_this_thread() noexcept;

private:
    void register_all_sync_handlers();
    void register_all_rings_with_runtime();
    void load_mod_config_files();
    void drain_pending_server_acts(int32_t dim);
    void push_server_event(const MarrowEventRecord &ev);
    bool apply_single_command(uint16_t opcode, uint16_t flags, const uint8_t *payload, uint32_t len);
    bool apply_player_op(const uint8_t *payload, uint32_t len);
    void drain_s2c_packet_arena();
    void drain_c2s_packet_arena();
    std::string build_agent_state_json() const;

    /* Static C-ABI upcall trampolines forwarding to `this` via guarded_hq_call/guarded_sync_call. */
    static bool    reentrancy_check_cb(void *user);
    static int64_t hq_entity_type_categories_cb(void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    static int64_t hq_component_read_cb(void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    static int32_t sync_damage_player_item_cb(void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    static int32_t sync_xp_orb_get_cb(void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    static int32_t sync_xp_orb_set_cb(void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    static int32_t sync_entity_data_get_cb(void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    static int32_t sync_entity_data_set_cb(void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    static int32_t sync_hc_redstone_signal_cb(void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    static int32_t sync_player_open_menu_cb(void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    /* Tier 2 sync & HostQuery trampolines */
    static int64_t hq_tooltip_dispatch_cb(uint32_t op, void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    static int64_t hq_data_list_cb(void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    static int64_t hq_data_read_cb(void *user, const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    static int32_t sync_published_dispatch_cb(uint32_t op, void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    static int32_t sync_port_craft_dispatch_cb(uint32_t op, void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    static int32_t sync_client_vfx_dispatch_cb(uint32_t op, void *user, const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);

    struct PendingReloadResult {
        std::mutex              mu;
        std::condition_variable cv;
        bool                    done = false;
        bool                    ok = false;
        std::string             error;
    };
    struct PendingServerAct {
        std::string type;
        int32_t     dim = 0;
        int32_t     x = 0;
        int32_t     y = 0;
        int32_t     z = 0;
        uint8_t     face = 1;
        uint32_t    slot = 0;
        std::string block_id;
        std::string item_id;
        std::string rel_path;
        std::shared_ptr<PendingReloadResult> reload_res;
    };
    std::mutex                    pending_acts_mu_;
    std::vector<PendingServerAct> pending_acts_;
    std::vector<std::pair<std::string, std::string>> pending_config_; /* under pending_acts_mu_ */

    BedrockPlatformSpi &spi_;
    BedrockHostConfig   cfg_;
    bool                started_ = false;
    MarrowRuntimeLib    lib_{};
    MarrowHostFrame     frame_{};

    /* Legacy + Dual-domain rings & off-heap regions */
    uint8_t *legacy_event_ring_ = nullptr;
    uint8_t *legacy_cmd_ring_   = nullptr;
    uint8_t *packet_arena_      = nullptr;
    uint8_t *server_event_box_  = nullptr; /* 256 B MSE1 */
    uint8_t *port_io_box_       = nullptr; /* 4096 B PIO1 */
    uint8_t *craft_eval_box_    = nullptr; /* 512 B CRF1 */
    uint8_t *block_event_box_   = nullptr; /* 256 B BEV1 */
    uint8_t *mrhi_arena_mem_    = nullptr; /* 12 MiB 3-slab client MRHI arena */
    MarrowMrhiArena mrhi_arena_{};
    uint64_t        mrhi_slab_drained_[3]{0, 0, 0};
    std::vector<uint8_t> block_facts_mbf1_;
    std::vector<uint8_t> block_extra_mbx1_;
    std::vector<uint8_t> block_appearance_mba1_;
    uint64_t block_appearance_epoch_ = 0;
    std::vector<uint8_t> registry_ids_mrg1_;
    uint32_t             block_facts_published_count_ = 0u;
    std::vector<uint8_t> host_locale_mlc2_;
    std::vector<uint8_t> client_recipes_mrb1_;

    BedrockPublishedSlotTable published_slots_;
    BedrockPortAndCraftBridge port_craft_;
    BedrockClientVfxBridge    client_vfx_;
    BedrockTooltipBridge      tooltips_;
    BedrockAssetTranslator    assets_;

    MarrowDualRing client_event_ring_{};
    MarrowDualRing server_event_ring_{};
    MarrowDualRing client_cmd_ring_{};
    MarrowDualRing server_cmd_ring_{};
    MarrowDualRing diag_ring_{};
    MarrowDualRing chunk_ingest_ring_{};
    MarrowDualRing world_meta_ring_{};
    MarrowDualRing block_change_ring_{};
    MarrowDualRing gpu_meta_ring_{};
    MarrowDualRing entity_mirror_ring_{};
    MarrowDualRing lossy_net_rx_ring_{};
    MarrowDualRing lossy_net_tx_ring_{};
    MarrowDualRing screen_notify_ring_{};
    std::atomic<bool> pending_s2c_dispatch_{false};
    std::atomic<bool> pending_c2s_dispatch_{false};

    MarrowSyncRouter   sync_router_{};
    DenseBlockRemapper block_remapper_;
    MbctLookup         mbct_;
    std::vector<VirtualPackMount> mounted_packs_;
    std::unordered_map<uint32_t, std::vector<uint8_t>> interned_mcp1_;
    uint32_t           next_meta_id_ = 1u;

    mutable std::mutex      logs_mu_;
    std::deque<HostLogLine> logs_;
    uint64_t                next_log_seq_ = 1u;

    AgentHttpServer    agent_http_;
    UdpSideband        udp_sideband_;
    BedrockRuntimeStats stats_{};
    uint64_t           world_epoch_ = 1u;
    uint64_t           dim_epoch_ = 1u;
    uint64_t           block_change_seq_ = 0u;
    std::array<uint8_t, MGM1_ATMOSPHERE_INFO_BYTES>  sent_atmosphere_{};
    std::array<uint8_t, MGM1_CAMERA_STATE_BYTES>     sent_camera_state_{};
    std::array<uint8_t, MGM1_CAMERA_MATRICES_BYTES>  sent_camera_matrices_{};
    uint32_t           client_section_gen_ = 0u;
    uint32_t           inv_gen_counter_ = 1u;
    uint8_t            world_id_bytes_[16]{};
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_HOST_RUNTIME_HPP */
