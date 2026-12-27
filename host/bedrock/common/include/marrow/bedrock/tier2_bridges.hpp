/* Tier 2 Standalone Bedrock Host Subsystem Bridges:
 *
 * 1. BedrockPublishedSlotTable  (PublishedSlotTable wire parity, SYNC_OP 50..54 + hopper I/O)
 * 2. BedrockPortAndCraftBridge  (PortBus/Container/Redstone/Crafting + crafting_transmute,
 *                                HC_104..114 + PIO1 4 KiB / CRF1 512 B / BEV1 256 B mailboxes)
 * 3. BedrockClientVfxBridge     (ClientVfxCodec SYNC_OP 400..406 & 410..413: particles,
 *                                filters, block tint, heightmap, biome climate, damage/block rings)
 * 4. BedrockTooltipBridge       (HostQueryCodec HQ 14..22 active HOOK_ITEM_TOOLTIP session)
 * 5. BedrockAssetTranslator     (HQ 25..26 Data.list/read_data_resource with Bedrock RP/BP path
 *                                mapping, on-the-fly TGA->PNG transcoding, texts/en_US.lang ->
 *                                MLC2 v2 localization encoder, MRB1 v1 recipe book encoder, and
 *                                semantic block_class_name trait shim for theoneprobe)
 *
 * 100% standalone MIT C++20, zero third-party deps.
 */

#ifndef MARROW_BEDROCK_TIER2_BRIDGES_HPP
#define MARROW_BEDROCK_TIER2_BRIDGES_HPP

#include "marrow/bedrock/bedrock_spi.hpp"
#include "marrow/bedrock/jwt_proto.hpp"
#include "marrow_host_core.h"

#include <array>
#include <cstdint>
#include <deque>
#include <map>
#include <mutex>
#include <optional>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace marrow::bedrock {

/* `s` as a JSON string, quotes included. */
std::string json_escape_str(const std::string &s);

/* ---------------------------------------------------------------------------
 * 1. PublishedSlotTable (SYNC_OP 50..54, byte-exact parity with Java & Blood)
 * --------------------------------------------------------------------------- */

struct PublishedPosKey {
    int32_t dim = 0;
    int32_t x = 0;
    int32_t y = 0;
    int32_t z = 0;
    bool operator==(const PublishedPosKey &o) const noexcept {
        return dim == o.dim && x == o.x && y == o.y && z == o.z;
    }
};

struct PublishedPosHash {
    size_t operator()(const PublishedPosKey &k) const noexcept {
        int32_t raw[4] = {k.dim, k.x, k.y, k.z};
        return static_cast<size_t>(marrow_xxh64(raw, sizeof(raw), 0x505542504F533031ULL));
    }
};

struct PublishedSlotState {
    uint64_t owner_key = 0;
    uint16_t slot = 0;
    uint64_t seq = 0;
    uint64_t epoch = 1;
    uint64_t item_hash = 0;
    uint32_t meta_id = 0;
    uint32_t count = 0;
    uint32_t limit = 64;
    uint8_t  insert_mask = 0x3Fu;
    uint8_t  extract_mask = 0x3Fu;
    uint16_t flags = 0;
    uint64_t filter_item_hash = 0;
    uint32_t filter_meta_id = 0;
};

struct PublishedDeltaRecord {
    uint64_t seq = 0;
    uint64_t epoch = 0;
    uint64_t item_hash = 0;
    int32_t  dim = 0;
    int32_t  x = 0;
    int32_t  y = 0;
    int32_t  z = 0;
    uint32_t meta_id = 0;
    int32_t  delta = 0;
    uint32_t new_count = 0;
    uint16_t slot = 0;
    uint8_t  kind = 0;
    uint8_t  flags = 0;
};

class BedrockPublishedSlotTable {
public:
    static constexpr uint8_t STATUS_OK             = 0u;
    static constexpr uint8_t STATUS_STALE_SEQ      = 1u;
    static constexpr uint8_t STATUS_PENDING_DELTAS = 2u;
    static constexpr uint8_t STATUS_NOT_OWNER      = 3u;
    static constexpr uint8_t STATUS_FULL           = 4u;
    static constexpr uint8_t STATUS_INVALID        = 5u;
    static constexpr uint8_t STATUS_UNAVAILABLE    = 6u;

    static constexpr uint8_t  DELTA_INSERT = 1u;
    static constexpr uint8_t  DELTA_EXTRACT = 2u;
    static constexpr uint16_t SLOT_ALL = 0xFFFFu;

    /* Wire handlers matching SYNC_OP 50..54 exactly. */
    int32_t handle_publish_slot(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_unpublish(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_drain_deltas(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_unload_owner(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_unload_all(uint8_t *out_p, uint32_t out_cap);

    /* Vanilla hopper/dropper atomic insert/extract generating sequenced deltas. */
    uint32_t hopper_insert(int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t face,
                           uint64_t item_hash, uint32_t meta_id, uint32_t amount);
    uint32_t hopper_extract(int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t face,
                            uint32_t max_amount, uint64_t *out_item_hash = nullptr,
                            uint32_t *out_meta_id = nullptr);

    /* Comparator signal level 0..15 across all published slots at (dim, x, y, z). */
    uint8_t comparator_level(int32_t dim, int32_t x, int32_t y, int32_t z) const;

    void clear_all();

private:
    struct PosEntry {
        uint64_t owner_key = 0;
        std::map<uint16_t, PublishedSlotState> slots;
    };

    uint32_t pending_deltas_for_slot_locked(uint64_t owner, const PublishedPosKey &pk, uint16_t slot) const;
    static void encode_publish_result(uint8_t *out40, uint8_t status, uint64_t seq, uint64_t epoch,
                                      uint64_t item_hash, uint32_t meta_id, uint32_t count, uint32_t pending);

    mutable std::mutex mu_;
    std::unordered_map<PublishedPosKey, PosEntry, PublishedPosHash> positions_;
    std::unordered_map<uint64_t, std::deque<PublishedDeltaRecord>> deltas_by_owner_;
    uint64_t next_epoch_ = 1u;
};

/* ---------------------------------------------------------------------------
 * 2. BedrockPortAndCraftBridge (HC_104..114 + crafting_transmute)
 * --------------------------------------------------------------------------- */

struct CraftStack {
    uint64_t item_hash = 0;
    int32_t  count = 0;
    uint32_t meta_id = 0;
};

struct BedrockRecipeRule {
    enum class Kind : uint8_t { Shaped = 0, Shapeless = 1, Transmute = 2 };
    Kind kind = Kind::Shapeless;
    uint8_t width = 0;
    uint8_t height = 0;
    std::vector<uint64_t> pattern_hashes; /* row-major for Shaped; multiset for Shapeless */
    uint64_t transmute_input_hash = 0;    /* primary item whose meta_id copies onto output */
    uint64_t transmute_material_hash = 0; /* secondary material item */
    uint64_t result_hash = 0;
    int32_t  result_count = 1;
};

struct VanillaContainerMirror {
    uint32_t flags = 0x04u; /* CONTAINER_FLAG_CAN_OPEN */
    std::string loot_table;
    std::vector<BedrockItemStack> slots;
    std::vector<std::string> slot_names;
};

class BedrockPortAndCraftBridge {
public:
    void set_vanilla_container(int32_t dim, int32_t x, int32_t y, int32_t z, VanillaContainerMirror cont);
    void remove_vanilla_container(int32_t dim, int32_t x, int32_t y, int32_t z);
    void register_recipe(BedrockRecipeRule rule);
    void set_beacon_level(int32_t dim, int32_t x, int32_t y, int32_t z, int32_t level);

    /* Reads strongest sided redstone output configured via HC_REDSTONE_SET_SIDED. */
    std::pair<uint8_t, uint8_t> get_sided_redstone(int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t face) const;
    bool is_mod_item_port(int32_t dim, int32_t x, int32_t y, int32_t z, uint8_t face) const;

    /* Synchronous HostCallCodec upcall handlers (HC_104..114). */
    int32_t handle_port_info(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_container_info(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_container_slot_get(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_container_slot_name(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_beacon_level(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_storage_transfer_ex(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_redstone_set_sided(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_mod_item_port_mark(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_match_crafting(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;

    /* Encodes a 512 B CRF1 input buffer for EXT_HOOK_ID_CRAFT_EVAL dispatch. */
    static void write_crf1_input(uint8_t *crf1_512, uint8_t w, uint8_t h, uint64_t recipe_hash,
                                 const CraftStack *slots, size_t slot_count);
    static bool read_crf1_result(const uint8_t *crf1_512, CraftStack &out_result,
                                 std::vector<CraftStack> &out_remainders);

private:
    struct SidedRedstone {
        uint8_t weak[6]{};
        uint8_t strong[6]{};
    };

    mutable std::mutex mu_;
    std::unordered_map<PublishedPosKey, VanillaContainerMirror, PublishedPosHash> containers_;
    std::unordered_map<PublishedPosKey, SidedRedstone, PublishedPosHash> redstone_out_;
    std::unordered_map<PublishedPosKey, uint8_t, PublishedPosHash> mod_port_faces_;
    std::unordered_map<PublishedPosKey, int32_t, PublishedPosHash> beacon_levels_;
    std::vector<BedrockRecipeRule> recipes_;
    uint64_t transfer_gen_ = 1u;
};

/* ---------------------------------------------------------------------------
 * 3. BedrockClientVfxBridge (ClientVfxCodec SYNC_OP 400..406 & 410..413)
 * --------------------------------------------------------------------------- */

struct SpawnedClientParticle {
    uint64_t particle_hash = 0;
    double   x = 0.0, y = 0.0, z = 0.0;
    double   vx = 0.0, vy = 0.0, vz = 0.0;
    uint64_t extra = 0;
    uint32_t flags = 0;
};

struct BedrockBiomeClimate {
    uint8_t  precip = 1u; /* 0=none, 1=rain, 2=snow */
    uint8_t  flags = 0x13u; /* warm + has_precip + blended_tints */
    float    base_temp = 0.8f;
    int32_t  sea_level = 63;
    uint32_t water_rgb = 0x3F76E4u;
    uint32_t foliage_rgb = 0x77AB2Fu;
    uint32_t grass_rgb = 0x91BD59u;
    uint32_t dry_foliage_rgb = 0x9E814Du;
    uint64_t biome_hash = 0;
};

class BedrockClientVfxBridge {
public:
    static constexpr uint32_t MAX_PARTICLES_PER_TICK = 1024u;
    static constexpr size_t   INTERCEPT_RING_CAP = 256u;
    static constexpr size_t   DAMAGE_RING_CAP = 128u;
    static constexpr size_t   BLOCK_EV_RING_CAP = 256u;

    void reset_tick_budget() noexcept;

    /* Engine event injectors (called by Bedrock hooks or tests). Returns true if suppressed/intercepted. */
    bool on_vanilla_particle(uint64_t particle_hash, uint64_t source_entity, uint64_t source_type_hash,
                             int32_t source_size, uint32_t block_state_id, uint32_t tint_rgba,
                             uint8_t source_kind, double x, double y, double z,
                             double vx, double vy, double vz);
    void push_client_damage_event(uint8_t kind, uint32_t flags, uint64_t target_id,
                                  uint64_t target_type_hash, uint64_t target_variant_hash,
                                  double tx, double ty, double tz, float bb_height,
                                  float weapon_dmg, uint64_t attacker_id, uint64_t direct_id,
                                  uint64_t damage_type_hash, uint64_t weapon_hash);
    void push_client_block_event(int32_t dim, int32_t x, int32_t y, int32_t z,
                                 uint32_t state_id, uint8_t kind, uint8_t face, uint16_t flags);

    void set_heightmap(int32_t dim, int32_t x, int32_t z, uint8_t kind, int32_t y);
    void set_biome_climate(int32_t dim, int32_t cx, int32_t cz, const BedrockBiomeClimate &c);
    void set_entity_visual_meta(uint64_t entity_id, uint64_t variant_hash, int32_t size, uint32_t flags);
    void set_item_attribute_modifier(uint64_t item_hash, uint64_t attr_hash, uint8_t slot, double value);

    /* Sync upcall handlers (400..406, 410..413). */
    int32_t handle_spawn_client_particle(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_set_particle_filter(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_poll_intercepted_particles(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_clear_filter_slot(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap);
    int32_t handle_block_tint_at(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_client_damage_events(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_client_block_events(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_heightmap_y(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_biome_climate_at(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_entity_visual_meta(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;
    int32_t handle_item_attribute_modifier(const uint8_t *in_p, uint32_t in_len, uint8_t *out_p, uint32_t out_cap) const;

    std::vector<SpawnedClientParticle> drain_spawned_particles();

private:
    struct ParticleFilter {
        uint8_t  mode = 0;
        uint8_t  scope = 0;
        uint64_t src_type_hash = 0;
        std::vector<uint64_t> hashes;
        std::deque<std::array<uint8_t, 96>> intercepted;
    };
    struct EntityVisual {
        uint64_t variant_hash = 0;
        int32_t  size = 1;
        uint32_t flags = 0;
    };

    mutable std::mutex mu_;
    uint32_t tick_spawned_ = 0;
    uint64_t intercept_seq_ = 0;
    uint64_t dmg_seq_ = 0;
    uint64_t blk_seq_ = 0;
    std::vector<SpawnedClientParticle> spawned_;
    std::unordered_map<uint32_t, ParticleFilter> filters_;
    std::deque<std::pair<uint64_t, std::array<uint8_t, 104>>> dmg_ring_;
    std::deque<std::pair<uint64_t, std::array<uint8_t, 32>>> blk_ring_;
    std::unordered_map<uint64_t, int32_t> heightmaps_;
    std::unordered_map<uint64_t, BedrockBiomeClimate> biomes_;
    std::unordered_map<uint64_t, EntityVisual> entity_vis_;
    std::unordered_map<uint64_t, double> item_attrs_;
};

/* ---------------------------------------------------------------------------
 * 4. BedrockTooltipBridge (HostQueryCodec HQ 14..22)
 * --------------------------------------------------------------------------- */

struct TooltipStyledLine {
    uint32_t argb = 0xFFFFFFFFu;
    uint8_t  flags = 0;
    std::string text;
};

struct TooltipSession {
    bool     active = false;
    uint8_t  context56[56]{};
    uint32_t suppress_mask = 0;
    std::string name_override;
    uint32_t name_argb = 0xFFFFFFFFu;
    uint8_t  name_flags = 0;
    std::vector<TooltipStyledLine> lines;
    std::vector<std::vector<uint8_t>> components;
    uint32_t next_slot_tag = 1u;
};

class BedrockTooltipBridge {
public:
    void begin_session(uint64_t item_hash, uint32_t meta_id, uint32_t count,
                       uint32_t flags, int32_t container_id, int32_t slot_index,
                       int32_t mouse_x, int32_t mouse_y, uint8_t kind = 0u);
    TooltipSession end_session();
    void register_vanilla_tooltip(uint64_t item_hash, const std::vector<TooltipStyledLine> &lines);
    void record_placement(uint32_t slot_tag, int32_t x, int32_t y, int32_t w, int32_t h,
                          int32_t screen_w, int32_t screen_h);

    /* HostQueryCodec handlers (HQ 14..22). */
    int64_t handle_tooltip_context(uint8_t *out_p, int32_t out_cap) const;
    int64_t handle_tooltip_suppress(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    int64_t handle_tooltip_add_line(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    int64_t handle_tooltip_add_component(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    int64_t handle_tooltip_set_name(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    int64_t handle_tooltip_placed_rect(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap) const;
    int64_t handle_tooltip_lock_slot(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);
    int64_t handle_item_tooltip_lines(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap) const;
    int64_t handle_tooltip_show_item(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap);

    bool has_locked_slot() const noexcept;
    bool has_pending_show_item() const noexcept;

private:
    mutable std::mutex mu_;
    TooltipSession cur_{};
    std::unordered_map<uint32_t, std::array<uint8_t, 32>> placements_;
    std::unordered_map<uint64_t, std::vector<TooltipStyledLine>> vanilla_lines_;
    bool     locked_ = false;
    int32_t  locked_container_ = -1;
    int32_t  locked_slot_ = -1;
    bool     show_item_pending_ = false;
    uint64_t show_item_hash_ = 0;
    uint32_t show_item_meta_ = 0;
    uint32_t show_item_count_ = 0;
    int32_t  show_item_x_ = 0;
    int32_t  show_item_y_ = 0;
};

/* ---------------------------------------------------------------------------
 * 5. BedrockAssetTranslator (HQ 25..26 + MLC2 + MRB1 + block_class_name shim)
 * --------------------------------------------------------------------------- */

struct Mrb1RecipeEntry {
    uint32_t id = 0;
    uint8_t  kind = 0; /* 0=shaped, 1=shapeless, 2=furnace, 3=stonecutter, 4=smithing */
    uint8_t  width = 0;
    uint8_t  height = 0;
    uint64_t result_hash = 0;
    int32_t  result_count = 1;
    uint64_t station_hash = 0;
    std::vector<std::vector<uint64_t>> ingredients;
};

class BedrockAssetTranslator {
public:
    static constexpr uint64_t BRARCHIVE_MAGIC = 0x267052A0B125277DULL;

    void set_vanilla_rp_dir(std::string dir);
    void set_vanilla_bp_dir(std::string dir);
    void add_overlay_resource(uint8_t domain, const std::string &canonical_id, std::vector<uint8_t> bytes);

    /* Registers custom item/block icon textures from a mounted `.clot` VirtualPackMount RP
     * so `resolve_item_icon_rgba8` bakes real custom mod icons into `uItem`. */
    void register_virtual_pack_icons(const VirtualPackMount &mount);

    /* Reads a single entry or lists all entries from a Bedrock `26.71` `.brarchive` container
     * (16 B header + N * 256 B directory entries, zero compression). */
    static bool list_brarchive_entries(const std::string &archive_path, std::vector<std::string> &out_names);
    static bool read_brarchive_entry(const std::string &archive_path, const std::string &entry_name,
                                     std::vector<uint8_t> &out_bytes);

    /* Reads a relative path under `vanilla_rp_dir_` (checking loose files first, then falling
     * back transparently to `<vanilla_rp>/__brarchive/<dir>.brarchive`). */
    bool read_vanilla_rp_file(const std::string &rel_path, std::vector<uint8_t> &out_bytes) const;

    /* Resolves a canonical Marrow item/block ID hash (`marrow_id_hash("ns:id")`) to decoded
     * top-down RGBA8 icon pixels from mounted mod `.clot` packs or vanilla `__brarchive`. */
    bool resolve_item_icon_rgba8(uint64_t item_hash, uint32_t &out_w, uint32_t &out_h,
                                 std::vector<uint8_t> &out_rgba) const;

    /* Parses Bedrock `texts/en_US.lang` into canonical Java translation keys (`block.minecraft.*`,
     * `item.minecraft.*`, `entity.minecraft.*`) and returns a map suitable for MLC2 encoding or JSON. */
    static std::map<std::string, std::string> parse_bedrock_lang_to_java_keys(const std::string &lang_text);

    /* Encodes a sorted `MLC2` v2 off-heap localization table matching `HostAssetsCodec.java`. */
    static std::vector<uint8_t> encode_mlc2_single_locale(
        const std::string &locale_tag,
        const std::map<std::string, std::string> &translations
    );

    /* Encodes a sorted `MRB1` v1 off-heap client recipe book snapshot matching `RecipeBookCodec.java`. */
    static std::vector<uint8_t> encode_mrb1_recipes(const std::vector<Mrb1RecipeEntry> &entries);

    /* Semantic `block_class_name` trait shim for introspection mods (e.g. `theoneprobe`). */
    static std::string semantic_block_class_name(const std::string &canonical_block_id);

    /* HostQueryCodec handlers (HQ 25..26). */
    int64_t handle_list_resources(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap) const;
    int64_t handle_read_resource(const uint8_t *in_p, int32_t in_len, uint8_t *out_p, int32_t out_cap) const;

    uint64_t data_revision() const noexcept { return data_revision_; }

private:
    bool resolve_bedrock_resource_bytes(uint8_t domain, const std::string &canonical_id,
                                        std::vector<uint8_t> &out_bytes) const;
    bool read_vanilla_rp_file_locked(const std::string &rel_path, std::vector<uint8_t> &out_bytes) const;
    void ensure_vanilla_icon_index_locked() const;

    mutable std::mutex mu_;
    std::string vanilla_rp_dir_;
    std::string vanilla_bp_dir_;
    std::unordered_map<std::string, std::vector<std::vector<uint8_t>>> server_layers_;
    std::unordered_map<std::string, std::vector<std::vector<uint8_t>>> client_layers_;
    std::unordered_map<uint64_t, std::vector<uint8_t>> mod_icon_blobs_;
    mutable bool vanilla_icon_index_built_ = false;
    mutable std::unordered_map<uint64_t, std::string> vanilla_icon_relpaths_;
    uint64_t data_revision_ = 1u;
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_TIER2_BRIDGES_HPP */
