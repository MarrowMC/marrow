/* BedrockPlatformSpi: strict platform abstraction boundary separating Marrow's
 * Bedrock host logic from low-level BDS / GDK process hooks, symbol lookup, and
 * version-specific memory layouts.
 *
 * Permissive standalone design (MIT). Zero LeviLamina dependencies.
 */

#ifndef MARROW_BEDROCK_SPI_HPP
#define MARROW_BEDROCK_SPI_HPP

#include "marrow/bedrock/engine_chunk_stream.hpp"

#include <cstddef>
#include <cstdint>
#include <functional>
#include <optional>
#include <string>
#include <vector>

namespace marrow::bedrock {

/* The one Bedrock version this host knows: bedrock:26.71.1. The patterns in bedrock_sigs.toml and the
 * object layouts read by the host were made for these binaries. */
inline constexpr uint32_t BEDROCK_HOST_MC_CODE = 0x10688E01u;
inline constexpr const char *BEDROCK_HOST_SIGS_VERSION = "26_71";

class DenseBlockRemapper;

/* Target Bedrock runtime host mode. */
enum class PlatformTarget : uint8_t {
    WindowsBds = 1,
    LinuxBds   = 2,
    WindowsGdk = 3,
    InMemoryTest = 4,
};

/* Dense 42-slot inventory stack mirroring Java PlayerInvSync (slots 0..40 + 41 cursor). */
struct BedrockItemStack {
    uint64_t item_hash = 0;
    int32_t  count = 0;
    int32_t  max_stack = 64;
    uint32_t meta_id = 0;
    std::vector<uint8_t> mcp1_bytes;
};

/* Authoritative player snapshot pushed into HostFrame + PlayerInvSync. */
struct BedrockPlayerState {
    uint64_t entity_id = 0;
    uint64_t uuid_hi = 0;
    uint64_t uuid_lo = 0;
    std::string name;
    int32_t  dim = 0;
    double   x = 0.0;
    double   y = 64.0;
    double   z = 0.0;
    double   vx = 0.0;
    double   vy = 0.0;
    double   vz = 0.0;
    float    yaw = 0.0f;
    float    pitch = 0.0f;
    float    health = 20.0f;
    float    max_health = 20.0f;
    int32_t  food = 20;
    float    saturation = 5.0f;
    float    exhaustion = 0.0f;
    int32_t  xp_level = 0;
    int32_t  xp_total = 0;
    int32_t  take_xp_delay = 0;
    int32_t  selected_slot = 0;
    uint8_t  game_mode = 0;
    uint8_t  perm_level = 0;
    uint32_t flags = 0;
    uint8_t  target_kind = 0u;   /* 0=NONE, 1=BLOCK, 2=ENTITY */
    uint8_t  target_face = 255u; /* 0..5 or 255=FACE_NONE */
    int32_t  target_bx = 0;
    int32_t  target_by = 0;
    int32_t  target_bz = 0;
    double   target_x = 0.0;
    double   target_y = 0.0;
    double   target_z = 0.0;
    uint64_t target_entity = 0ULL;
    bool     marrow_proto_enabled = false;
    BedrockItemStack slots[42];
};

/* Authoritative XP orb snapshot matching ServerEventCodec / Mc264XpOrbBridge. */
struct BedrockXpOrb {
    uint64_t orb_id = 0;
    int32_t  dim = 0;
    double   x = 0.0;
    double   y = 0.0;
    double   z = 0.0;
    int32_t  value = 0;
    int32_t  count = 1;
    int32_t  age = 0;
    int32_t  health = 5;
    bool     removed = false;
};

/* Generic entity summary for entity_query_box, despawn, and spawn hooks. */
struct BedrockEntityInfo {
    uint64_t entity_id = 0;
    uint64_t type_hash = 0;
    std::string type_id;
    int32_t  dim = 0;
    double   x = 0.0;
    double   y = 0.0;
    double   z = 0.0;
    uint8_t  mob_category = 0; /* 0..7 matching ServerEventCodec */
    bool     alive = true;
};

/* Result of a voxel/shape raycast query (WorldRead.raycast_shapes). */
struct BedrockRaycastHit {
    bool     hit = false;
    int32_t  bx = 0;
    int32_t  by = 0;
    int32_t  bz = 0;
    uint8_t  face = 0;
    double   hit_x = 0.0;
    double   hit_y = 0.0;
    double   hit_z = 0.0;
    uint32_t block_state_id = 0;
};

/* Light levels at a block position (WorldRead.light_at). */
struct BedrockLightSample {
    uint8_t block_light = 0;
    uint8_t sky_light = 15;
};

/* Virtual Bedrock Behavior Pack / Resource Pack file entry mounted before world load. */
struct VirtualPackEntry {
    std::string rel_path;
    std::vector<uint8_t> bytes;
};

/* Virtual BP/RP bundle extracted from .clot FOURCC_MBPK. */
struct VirtualPackMount {
    std::string bp_uuid;
    std::string rp_uuid;
    std::vector<VirtualPackEntry> bp_files;
    std::vector<VirtualPackEntry> rp_files;
};

/* Callback sink that the platform SPI invokes whenever Bedrock engine events fire. */
struct BedrockHostCallbacks {
    std::function<void(uint64_t tick, int32_t dim)> on_server_tick;
    std::function<void(uint64_t tick, float partial_tick)> on_client_tick;
    std::function<void(int32_t dim, int32_t cx, int32_t cz)> on_chunk_load;
    std::function<void(int32_t dim, int32_t cx, int32_t cz)> on_chunk_unload;
    std::function<void(const BedrockPlayerState &player)> on_player_join;
    std::function<void(uint64_t player_entity_id)> on_player_leave;
    std::function<bool(uint8_t ev_kind, int32_t dim, uint64_t player_id,
                       const BedrockXpOrb &primary, const BedrockXpOrb *other)> on_xp_orb_event;
    std::function<bool(uint8_t spawn_kind, uint8_t reason, uint8_t mob_cat, uint8_t flags,
                       int32_t dim, uint32_t player_id, uint64_t entity_type_hash,
                       double x, double y, double z)> on_entity_spawn_check;
    std::function<bool(uint64_t player_entity_id, int32_t dim, uint64_t item_hash, uint8_t hand,
                       uint32_t flags, int32_t bx, int32_t by, int32_t bz, int32_t face,
                       uint64_t block_hash, uint32_t block_state_id)> on_item_action;
    std::function<bool(uint64_t player_entity_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                       uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
                       uint64_t block_hash, uint32_t block_state_id)> on_block_interact;
    std::function<bool(uint64_t player_entity_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                       uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
                       uint64_t block_hash, uint32_t block_state_id)> on_block_place;
    std::function<bool(uint64_t player_entity_id, int32_t dim, int32_t bx, int32_t by, int32_t bz,
                       uint8_t face, uint8_t hand, uint32_t flags, uint64_t item_hash,
                       uint64_t block_hash, uint32_t block_state_id)> on_block_break;
    std::function<void(int32_t dim, int32_t sx, int32_t sy, int32_t sz, uint32_t generation,
                       const uint32_t states_yzx[4096],
                       const uint8_t *sky_light_2048,
                       const uint8_t *block_light_2048)> on_dense_subchunk_ready;
    /* A section of the client's own world, new or changed. False = no room, offer it again. */
    std::function<bool(const ClientSection &section)> on_client_section;
    /* One block changed in the world of this side. */
    std::function<void(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t state)> on_block_changed;
    std::function<void(uint64_t player_entity_id, uint64_t channel_hash,
                       const uint8_t *payload, size_t len)> on_custom_c2s_packet;
    std::function<void(uint64_t channel_hash, const uint8_t *payload, size_t len)> on_custom_s2c_packet;
    std::function<void()> on_world_save;
    std::function<void()> on_shutdown;
};

/* Live GDK client local-player and screen state sampled from ClientInstance. */
struct GdkClientLiveState {
    bool     valid = false;
    bool     in_world = false;
    bool     vanilla_menu_open = true;
    char     world_id[96]{}; /* the world's own ID (its folder name where it is stored), empty if unknown */
    uint64_t player_entity_id = 0;
    int32_t  dim = 0;
    double   x = 0.0;
    double   y = 0.0;
    double   z = 0.0;
    float    yaw = 0.0f;
    float    pitch = 0.0f;
    bool     has_camera_matrices = false;
    double   cam_x = 0.0;
    double   cam_y = 0.0;
    double   cam_z = 0.0;
    float    fov_deg = 70.0f;
    uint64_t world_game_time = 0;
    uint64_t world_day_time = 6000;
    float    rain_level = 0.0f;
    float    thunder_level = 0.0f;
    uint32_t camera_fog_type = 0u; /* FOG_TYPE_*: 0=air, 1=water, 2=lava, 3=powder_snow */
    bool     has_fog = false;      /* the four values below come from the game's renderer */
    float    fog_color[4]{0.0f, 0.0f, 0.0f, 1.0f};
    float    fog_start = 0.0f;       /* blocks */
    float    fog_end = 0.0f;         /* blocks */
    float    render_distance = 0.0f; /* blocks */
    uint8_t  target_kind = 0u;       /* 0=NONE, 1=BLOCK, 2=ENTITY */
    uint8_t  target_face = 255u;     /* 0..5 or 255=FACE_NONE */
    int32_t  target_bx = 0;
    int32_t  target_by = 0;
    int32_t  target_bz = 0;
    double   target_x = 0.0;
    double   target_y = 0.0;
    double   target_z = 0.0;
    uint64_t target_entity = 0ULL;
    uint32_t target_block_state_id = 0u;
    float    view_cm[16]{
        1, 0, 0, 0,
        0, 1, 0, 0,
        0, 0, 1, 0,
        0, 0, 0, 1
    };
    float    proj_cm[16]{
        1, 0, 0, 0,
        0, 1, 0, 0,
        0, 0, 1, 0,
        0, 0, 0, 1
    };
};

/* The camera the game used for one rendered frame, taken on the game's main thread right after it
 * finished building that frame. The render thread is about one frame behind, so it needs the history. */
struct GdkCameraSample {
    uint64_t seq = 0;       /* 1-based frame number; 0 = empty */
    bool     valid = false; /* false for frames without a world camera (menus, loading) */
    double   cam[3]{};
    float    yaw = 0.0f;
    float    pitch = 0.0f;
    float    fov_deg = 70.0f;
    float    view_cm[16]{};
    float    proj_cm[16]{};
};

/* Platform Service Provider Interface implemented by BDS (Windows/Linux), GDK Client,
 * and deterministic InMemory test harnesses. */
class BedrockPlatformSpi {
public:
    virtual ~BedrockPlatformSpi() = default;

    /* Optionally shares the runtime's DenseBlockRemapper so live BDS hooks register
     * newly observed Bedrock blocks into the same MBF1/ChunkIngestRing table. */
    virtual void bind_block_remapper(DenseBlockRemapper * /*remapper*/) {}

    virtual PlatformTarget target() const noexcept = 0;
    virtual uint32_t mc_version_code() const noexcept = 0;
    virtual std::string world_save_dir() const = 0;
    virtual uint64_t world_seed() const noexcept = 0;

    /* Installs low-level hooks / binds engine callbacks. Returns true on success. */
    virtual bool install_hooks(const BedrockHostCallbacks &callbacks, std::string &err_out) = 0;
    virtual void remove_hooks() noexcept = 0;

    /* Virtual BP/RP pack mount hook (called before Bedrock world/pack load). */
    virtual bool mount_virtual_packs(const VirtualPackMount &packs, std::string &err_out) = 0;

    /* World block read/write, light, redstone, and raycast. */
    virtual uint32_t get_block_state(int32_t dim, int32_t x, int32_t y, int32_t z) const = 0;
    virtual bool     set_block_state(int32_t dim, int32_t x, int32_t y, int32_t z, uint32_t dense_state_id) = 0;
    virtual uint8_t  get_redstone_power(int32_t dim, int32_t x, int32_t y, int32_t z) const = 0;
    virtual BedrockLightSample get_light_at(int32_t dim, int32_t x, int32_t y, int32_t z) const = 0;
    virtual BedrockRaycastHit  raycast_shapes(int32_t dim, double ox, double oy, double oz,
                                              double dx, double dy, double dz, double max_dist) const = 0;

    /* Player & locomotion controls. */
    virtual std::optional<BedrockPlayerState> get_player(uint64_t entity_id) const = 0;
    virtual std::vector<BedrockPlayerState>   list_players() const = 0;
    virtual bool set_player_slot(uint64_t player_id, int32_t slot, const BedrockItemStack &stack) = 0;
    virtual bool set_player_motion(uint64_t player_id, double vx, double vy, double vz) = 0;
    virtual bool add_player_xp(uint64_t player_id, int32_t amount, bool is_levels) = 0;
    virtual bool set_player_xp_delay(uint64_t player_id, int32_t ticks) = 0;
    virtual bool player_absorb_xp_batch(uint64_t player_id, const std::vector<std::pair<int32_t, int32_t>> &buckets) = 0;
    virtual bool player_take_entity(uint64_t player_id, uint64_t entity_id, int32_t count) = 0;
    virtual bool open_screen_for_player(uint64_t player_id, uint32_t screen_id, const std::string &title) = 0;

    /* XP orbs & entity queries / CUSTOM_DATA persistence. */
    virtual std::optional<BedrockXpOrb> get_xp_orb(uint64_t orb_id) const = 0;
    virtual bool set_xp_orb(uint64_t orb_id, uint32_t mask, int32_t value, int32_t count, int32_t age) = 0;
    virtual uint64_t spawn_xp_orb(int32_t dim, double x, double y, double z, int32_t value) = 0;
    virtual std::vector<BedrockEntityInfo> query_entities_box(
        int32_t dim, double min_x, double min_y, double min_z,
        double max_x, double max_y, double max_z, uint64_t type_filter_hash) const = 0;
    virtual bool despawn_entity(uint64_t entity_id) = 0;

    /* Mod-scoped persistent entity CUSTOM_DATA (persisted across BDS restarts). */
    virtual std::optional<std::vector<uint8_t>> get_entity_custom_data(uint64_t entity_id, const std::string &mod_id) const = 0;
    virtual bool set_entity_custom_data(uint64_t entity_id, const std::string &mod_id, const uint8_t *data, size_t len) = 0;

    /* Entity type -> MobCategory table (Data.entity_type_categories) and aligned canonical
     * names (Data.registry_ids("minecraft:entity_type") via MRG1). */
    virtual std::vector<std::pair<uint64_t, uint8_t>> entity_type_categories() const = 0;
    virtual std::vector<std::pair<std::string, uint8_t>> entity_type_registry() const { return {}; }

    /* Block loot drops, world item spawning, tool wear, exhaustion, swing, chat, sound. */
    virtual bool drop_block_loot(int32_t /*dim*/, int32_t /*x*/, int32_t /*y*/, int32_t /*z*/,
                                 uint32_t /*dense_state_id*/, uint64_t /*player_id*/,
                                 uint16_t /*tool_slot*/, uint64_t /*subtract_item_hash*/,
                                 uint32_t /*subtract_count*/, uint32_t /*flags*/) { return false; }
    virtual bool spawn_item_entity(int32_t /*dim*/, double /*x*/, double /*y*/, double /*z*/,
                                   const std::string & /*item_id*/, int32_t /*count*/) { return false; }
    virtual bool damage_player_item(uint64_t /*player_id*/, uint16_t /*slot*/, uint32_t /*amount*/,
                                    bool &out_broke, uint32_t &out_remaining, uint32_t &out_max_damage) {
        out_broke = false; out_remaining = 0u; out_max_damage = 0u;
        return false;
    }
    virtual bool player_add_exhaustion(uint64_t /*player_id*/, float /*amount*/) { return true; }
    virtual bool player_swing(uint64_t /*player_id*/, uint8_t /*hand*/) { return true; }
    virtual bool send_player_message(uint64_t /*player_id*/, uint8_t /*kind*/, const std::string & /*msg*/) { return true; }
    virtual bool play_sound(uint64_t /*sound_hash*/, int32_t /*dim*/, double /*x*/, double /*y*/, double /*z*/,
                            float /*volume*/, float /*pitch*/) { return true; }

    /* Lists active mirrored non-player entities (XP orbs, items, mobs) for MEM1 publishing. */
    virtual std::vector<BedrockEntityInfo> list_mirrored_entities() const { return {}; }

    /* Vanilla-safe custom networking: MUST return false and transmit ZERO packets if
     * the target peer did not advertise "MarrowProto": 1 in LoginPacket clientData JWT. */
    virtual bool peer_supports_marrow_proto(uint64_t player_id) const = 0;
    virtual bool send_custom_s2c_packet(uint64_t player_id, uint64_t channel_hash,
                                        const uint8_t *payload, size_t len) = 0;
    /* Client-to-server custom MarrowProto packet over ScriptMessagePacket (0xB1). */
    virtual bool send_custom_c2s_packet(uint64_t /*channel_hash*/, const uint8_t * /*payload*/, size_t /*len*/) {
        return false;
    }
    /* Returns live Windows GDK ClientInstance state (local player pose/dim + vanilla menu state). */
    virtual bool get_live_client_state(GdkClientLiveState &out) const {
        out = GdkClientLiveState{};
        return false;
    }

    /* Copies the newest frame cameras into `out`, newest first, and returns how many there are. */
    virtual size_t recent_client_cameras(GdkCameraSample * /*out*/, size_t /*cap*/) const { return 0u; }
    /* Streams nearby client subchunks from GDK BlockSource into ChunkIngestRing (called on client tick). */
    virtual void pump_client_world_ingest(uint64_t /*tick*/) {}
    /* The client joined another world: engine pointers and streamed chunks of the last one are worthless. */
    virtual void on_client_world_joined() {}
    /* How the client's chunks are read and how many mods have, as a JSON object. Client tick only. */
    virtual std::string client_chunk_status() const { return "{}"; }
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_SPI_HPP */
