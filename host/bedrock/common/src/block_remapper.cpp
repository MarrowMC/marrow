#include "marrow/bedrock/block_remapper.hpp"
#include "marrow/bedrock/jwt_proto.hpp"

#include <algorithm>
#include <cstring>
#include <initializer_list>
#include <map>

namespace marrow::bedrock {

namespace {

inline uint64_t make_remap_key(uint32_t bedrock_runtime_id, bool waterlogged) noexcept {
    return (static_cast<uint64_t>(bedrock_runtime_id) << 1u) | (waterlogged ? 1ULL : 0ULL);
}

uint8_t bits_needed_for_palette(size_t palette_len) noexcept {
    if (palette_len <= 1u) return 0u;
    uint8_t b = 1u;
    while ((size_t{1} << b) < palette_len && b < 8u) {
        ++b;
    }
    return (b < 4u) ? 4u : b; /* ChunkIngestRing indirect uses bpe in 4..8 */
}

struct NameClass {
    uint32_t flags;
    uint32_t traits;
};

/* What a block is to somebody walking around: a wall, something to pass through, a liquid. No single value in the
 * engine tells, so this goes by name. */
NameClass classify_by_name(const std::string &id) {
    const auto has = [&id](const char *part) { return id.find(part) != std::string::npos; };
    const auto any = [&has](std::initializer_list<const char *> parts) {
        return std::any_of(parts.begin(), parts.end(), has);
    };
    const auto is = [&id](std::initializer_list<const char *> names) {
        return std::any_of(names.begin(), names.end(), [&id](const char *n) { return id == n; });
    };
    if (is({"minecraft:water", "minecraft:flowing_water", "minecraft:lava", "minecraft:flowing_lava"})) {
        return {MBF1_LIQUID | MBF1_REPLACEABLE, 0u};
    }
    if (is({"minecraft:wheat", "minecraft:carrots", "minecraft:potatoes", "minecraft:beetroot", "minecraft:beetroots",
            "minecraft:nether_wart", "minecraft:pitcher_crop", "minecraft:torchflower_crop", "minecraft:melon_stem",
            "minecraft:pumpkin_stem", "minecraft:cocoa"})) {
        return {id == "minecraft:cocoa" ? MBF1_SOLID : 0u, MBX1_TRAIT_CROP};
    }
    if (is({"minecraft:snow", "minecraft:snow_layer", "minecraft:powder_snow", "minecraft:fire", "minecraft:soul_fire",
            "minecraft:short_grass", "minecraft:tall_grass", "minecraft:tallgrass", "minecraft:fern",
            "minecraft:large_fern", "minecraft:short_dry_grass", "minecraft:tall_dry_grass", "minecraft:deadbush",
            "minecraft:bush", "minecraft:seagrass", "minecraft:vine", "minecraft:glow_lichen", "minecraft:leaf_litter",
            "minecraft:nether_sprouts", "minecraft:crimson_roots", "minecraft:warped_roots", "minecraft:hanging_roots",
            "minecraft:light_block", "minecraft:structure_void", "minecraft:bubble_column"}) || has("light_block_")) {
        return {MBF1_REPLACEABLE, 0u};
    }
    if (has("leaves")) return {MBF1_SOLID, 0u}; /* a canopy for wind and flecks that lets light through */
    const bool solid_after_all = any({"_block", "_pot", "chorus_flower", "azalea", "mangrove_roots", "end_portal_frame",
                                      "campfire", "megatorch", "dreadlamp", "feral_flare_lantern", "crimson_stem",
                                      "warped_stem", "mushroom_stem", "big_dripleaf"});
    if (!solid_after_all &&
        any({"flower", "tulip", "poppy", "dandelion", "orchid", "allium", "daisy", "bluet", "lily_of_the_valley", "lilac",
             "peony", "rose", "petals", "bush", "torch", "sapling", "vine", "_rail", ":rail", "redstone_wire", "_button",
             "pressure_plate", "_sign", "banner", "_coral", "coral_fan", "kelp", "web", "trip_wire", "tripwire", "lever",
             "mushroom", "fungus", "spore_blossom", "sculk_vein", ":portal", "end_portal", "end_gateway", "propagule",
             "hanging_moss", "resin_clump", "eyeblossom", "small_dripleaf", "frame", "_roots", "sugar_cane", "reeds",
             "repeater_wire"})) {
        return {0u, has("_sign") ? MBX1_TRAIT_SIGN | MBX1_TRAIT_BLOCK_ENTITY : 0u};
    }
    uint32_t traits = 0u;
    if (any({"chest", "barrel", "hopper", "furnace", "smoker", "shulker_box", "dispenser", "dropper", "brewing_stand"})) {
        traits = MBX1_TRAIT_BLOCK_ENTITY | MBX1_TRAIT_CONTAINER;
    } else if (has("door")) {
        traits = MBX1_TRAIT_DOOR;
    } else if (is({"minecraft:bed"})) {
        traits = MBX1_TRAIT_BED | MBX1_TRAIT_BLOCK_ENTITY;
    }
    const bool clear = has("glass") || is({"minecraft:ice", "minecraft:frosted_ice", "minecraft:barrier"});
    return {clear ? MBF1_SOLID : MBF1_SOLID | MBF1_OPAQUE, traits};
}

/* Color of a dyed block ("minecraft:light_blue_wool"), 0xRRGGBBAA, or 0. */
uint32_t dye_color(const std::string &id) noexcept {
    static const struct { const char *name; uint32_t rgba; } kDyes[] = {
        {"minecraft:light_blue_", 0x3AAFD9FFu}, {"minecraft:light_gray_", 0x8E8E86FFu}, {"minecraft:white_", 0xE9ECECFFu},
        {"minecraft:orange_", 0xF07613FFu},     {"minecraft:magenta_", 0xBD44B3FFu},    {"minecraft:yellow_", 0xF8C527FFu},
        {"minecraft:lime_", 0x70B919FFu},       {"minecraft:pink_", 0xED8DACFFu},       {"minecraft:gray_", 0x3E4447FFu},
        {"minecraft:cyan_", 0x158991FFu},       {"minecraft:purple_", 0x792AACFFu},     {"minecraft:blue_", 0x35399DFFu},
        {"minecraft:brown_", 0x724728FFu},      {"minecraft:green_", 0x546D1BFFu},      {"minecraft:red_", 0xA12722FFu},
        {"minecraft:black_", 0x141519FFu},
    };
    static const char *const kDyed[] = {"wool", "carpet", "concrete", "concrete_powder", "terracotta", "stained_glass",
                                        "stained_glass_pane", "shulker_box", "candle", "bed"};
    for (const auto &dye : kDyes) {
        const size_t n = std::strlen(dye.name);
        if (id.compare(0u, n, dye.name) != 0) continue;
        for (const char *kind : kDyed) {
            if (id.compare(n, std::string::npos, kind) == 0) return dye.rgba;
        }
    }
    return 0u;
}

/* Whether the boxes together hide one whole face of the unit cube. Faces: down, up, north, south, west, east. */
bool covers_face(const std::vector<BlockBox> &boxes, uint32_t face) noexcept {
    static const struct { size_t axis; bool high; } kFaces[6] = {{1u, false}, {1u, true}, {2u, false},
                                                                  {2u, true}, {0u, false}, {0u, true}};
    const size_t axis = kFaces[face].axis;
    for (const auto &b : boxes) {
        bool whole = kFaces[face].high ? b[axis + 3u] >= 1.0f : b[axis] <= 0.0f;
        for (size_t other = 0u; other < 3u; ++other) {
            if (other != axis) whole = whole && b[other] <= 0.0f && b[other + 3u] >= 1.0f;
        }
        if (whole) return true;
    }
    return false;
}

const std::vector<BlockBox> &unit_cube() {
    static const std::vector<BlockBox> kCube{{0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f}};
    return kCube;
}

/* What stops somebody walking into the block; empty for what one passes through. */
const std::vector<BlockBox> &collision_boxes(const DenseBlockEntry &e) {
    static const std::vector<BlockBox> kNone;
    const bool thin_snow = e.base_block_id == "minecraft:snow";
    if ((e.mbf1_flags & MBF1_SOLID) == 0u && !(thin_snow && e.from_engine)) return kNone;
    return (e.from_engine && !e.boxes.empty()) ? e.boxes : unit_cube();
}

} /* namespace */

DenseBlockRemapper::DenseBlockRemapper() {
    /* State 0 is permanently reserved for minecraft:air. */
    DenseBlockEntry air{};
    air.dense_id = 0u;
    air.bedrock_runtime_id = 0u;
    air.canonical_id = "minecraft:air";
    air.mbf1_flags = MBF1_AIR | MBF1_REPLACEABLE;
    air.mbx1_traits = 0u;
    air.waterlogged = false;
    entries_.push_back(air);
    key_to_dense_[make_remap_key(0u, false)] = 0u;
    name_to_dense_["minecraft:air"] = 0u;
}

uint32_t DenseBlockRemapper::register_state(uint32_t bedrock_runtime_id,
                                            const std::string &canonical_id,
                                            uint32_t mbf1_flags,
                                            uint32_t mbx1_traits,
                                            bool waterlogged) {
    uint64_t key = make_remap_key(bedrock_runtime_id, waterlogged);
    auto it = key_to_dense_.find(key);
    if (it != key_to_dense_.end()) {
        DenseBlockEntry &e = entries_[it->second];
        if (!canonical_id.empty()) {
            e.canonical_id = canonical_id;
            name_to_dense_[canonical_id] = it->second;
            size_t br = canonical_id.find('[');
            e.base_block_id = (br != std::string::npos) ? canonical_id.substr(0, br) : canonical_id;
        }
        e.mbf1_flags = mbf1_flags | (waterlogged ? MBF1_WATERLOGGED : 0u);
        e.mbx1_traits = mbx1_traits;
        return it->second;
    }
    if (canonical_id == "minecraft:air" && !waterlogged) {
        key_to_dense_[key] = 0u;
        return 0u;
    }
    uint32_t id = static_cast<uint32_t>(entries_.size());
    DenseBlockEntry e{};
    e.dense_id = id;
    e.bedrock_runtime_id = bedrock_runtime_id;
    e.canonical_id = canonical_id;
    size_t br = canonical_id.find('[');
    e.base_block_id = (br != std::string::npos) ? canonical_id.substr(0, br) : canonical_id;
    e.block_item_id = e.base_block_id;
    e.clone_item_id = e.base_block_id;
    e.mbf1_flags = mbf1_flags | (waterlogged ? MBF1_WATERLOGGED : 0u);
    e.mbx1_traits = mbx1_traits;
    e.waterlogged = waterlogged;
    if (e.base_block_id == "torchmaster:megatorch" || e.base_block_id == "torchmaster:dreadlamp" ||
        e.base_block_id == "torchmaster:feral_flare_lantern" || e.base_block_id == "torchmaster:invisible_light") {
        e.light_emission = 15u;
        e.mbx1_traits |= MBX1_TRAIT_CUSTOM_MARROW;
    }
    entries_.push_back(e);
    key_to_dense_[key] = id;
    if (!canonical_id.empty()) {
        name_to_dense_[canonical_id] = id;
        if (name_to_dense_.find(e.base_block_id) == name_to_dense_.end()) {
            name_to_dense_[e.base_block_id] = id;
        }
    }
    return id;
}

uint32_t DenseBlockRemapper::register_plant_state(uint32_t bedrock_runtime_id,
                                                  const std::string &canonical_state_id,
                                                  const std::string &base_block_id,
                                                  const std::string &block_item_id,
                                                  const std::string &clone_item_id,
                                                  uint8_t plant_kind,
                                                  uint16_t age,
                                                  uint16_t max_age,
                                                  uint32_t replant_dense_id,
                                                  bool bonemealable,
                                                  bool solid_block) {
    uint32_t flags = solid_block ? (MBF1_SOLID | MBF1_OPAQUE) : MBF1_REPLACEABLE;
    uint32_t id = register_state(bedrock_runtime_id, canonical_state_id, flags, MBX1_TRAIT_CROP, false);
    if (id < entries_.size()) {
        DenseBlockEntry &e = entries_[id];
        e.base_block_id = base_block_id;
        e.block_item_id = block_item_id;
        e.clone_item_id = clone_item_id;
        e.plant_kind = plant_kind;
        e.plant_age = age;
        e.plant_max_age = max_age;
        e.plant_replant_dense_id = replant_dense_id;
        e.plant_flags = 0u;
        if (plant_kind == MBX1_PLANT_KIND_SUGAR_CANE || plant_kind == MBX1_PLANT_KIND_CACTUS || age >= max_age) {
            e.plant_flags |= MBX1_PLANT_FLAG_MATURE;
        }
        if (bonemealable) {
            e.plant_flags |= MBX1_PLANT_FLAG_BONEMEALABLE;
        }
    }
    return id;
}

uint32_t DenseBlockRemapper::find_dense_by_canonical_name(const std::string &canonical_id) const noexcept {
    auto it = name_to_dense_.find(canonical_id);
    return (it != name_to_dense_.end()) ? it->second : 0u;
}

uint32_t DenseBlockRemapper::register_canonical_block(uint32_t bedrock_runtime_id,
                                                      const std::string &canonical_id,
                                                      bool waterlogged) {
    if (canonical_id.empty() || canonical_id == "minecraft:air" ||
        canonical_id == "minecraft:cave_air" || canonical_id == "minecraft:void_air") {
        return register_state(bedrock_runtime_id, "minecraft:air", MBF1_AIR | MBF1_REPLACEABLE, 0u, false);
    }
    if (canonical_id == "minecraft:sugar_cane" || canonical_id == "minecraft:reeds") {
        return register_plant_state(bedrock_runtime_id, "minecraft:sugar_cane", "minecraft:sugar_cane",
                                    "minecraft:sugar_cane", "minecraft:sugar_cane",
                                    MBX1_PLANT_KIND_SUGAR_CANE, 0u, 15u, 0u, false, false);
    }
    if (canonical_id == "minecraft:cactus") {
        return register_plant_state(bedrock_runtime_id, "minecraft:cactus", "minecraft:cactus",
                                    "minecraft:cactus", "minecraft:cactus",
                                    MBX1_PLANT_KIND_CACTUS, 0u, 15u, 0u, false, true);
    }
    if (canonical_id == "torchmaster:invisible_light") {
        return register_state(bedrock_runtime_id, canonical_id, MBF1_REPLACEABLE, MBX1_TRAIT_CUSTOM_MARROW, false);
    }
    const NameClass c = classify_by_name(canonical_id);
    return register_state(bedrock_runtime_id, canonical_id, c.flags, c.traits, waterlogged);
}

uint32_t DenseBlockRemapper::register_engine_block(const std::string &block_id, const EngineBlockFacts &facts) {
    if (block_id.empty() || block_id == "minecraft:air") return 0u;
    const std::string name = facts.props.empty() ? block_id : block_id + "[" + facts.props + "]";
    const uint64_t h = marrow_xxh64(name.data(), name.size(), 0x424453424C4B4944ULL);
    const uint32_t rid = static_cast<uint32_t>((h & 0x7FFFFFFFULL) | 1ULL);
    const uint32_t known = to_dense(rid);
    if (known != 0u) return known;

    NameClass c = classify_by_name(block_id);
    if ((c.flags & (MBF1_LIQUID | MBF1_AIR)) == 0u) {
        const bool passable = (c.flags & MBF1_SOLID) == 0u;
        if (facts.opaque_cube) {
            c.flags = MBF1_SOLID | MBF1_OPAQUE;
        } else if (!passable) {
            c.flags = MBF1_SOLID;
        }
    }
    uint32_t id = 0u;
    if (block_id == "minecraft:sugar_cane" || block_id == "minecraft:cactus") {
        const bool cactus = block_id == "minecraft:cactus";
        id = register_plant_state(rid, name, block_id, block_id, block_id,
                                  cactus ? MBX1_PLANT_KIND_CACTUS : MBX1_PLANT_KIND_SUGAR_CANE, 0u, 15u, 0u, false, false);
        entries_[id].mbf1_flags = c.flags;
    } else {
        id = register_state(rid, name, c.flags, c.traits, false);
    }
    DenseBlockEntry &e = entries_[id];
    e.from_engine = true;
    e.light_emission = facts.light_emission;
    e.light_filter = facts.light_filter;
    e.state_bits = facts.state_bits;
    e.hardness = facts.hardness;
    e.boxes = facts.boxes;
    return id;
}

uint32_t DenseBlockRemapper::to_dense(uint32_t bedrock_runtime_id, bool waterlogged) const noexcept {
    auto it = key_to_dense_.find(make_remap_key(bedrock_runtime_id, waterlogged));
    if (it != key_to_dense_.end()) return it->second;
    if (waterlogged) {
        auto it0 = key_to_dense_.find(make_remap_key(bedrock_runtime_id, false));
        if (it0 != key_to_dense_.end()) return it0->second;
    }
    return 0u;
}

bool DenseBlockRemapper::from_dense(uint32_t dense_id,
                                    uint32_t &out_runtime_id,
                                    bool &out_waterlogged) const noexcept {
    if (dense_id >= entries_.size()) return false;
    out_runtime_id = entries_[dense_id].bedrock_runtime_id;
    out_waterlogged = entries_[dense_id].waterlogged;
    return true;
}

const DenseBlockEntry *DenseBlockRemapper::entry(uint32_t dense_id) const noexcept {
    return (dense_id < entries_.size()) ? &entries_[dense_id] : nullptr;
}

std::vector<uint8_t> DenseBlockRemapper::build_mbf1_table() const {
    const uint32_t cnt = static_cast<uint32_t>(entries_.size());
    std::vector<uint8_t> out(12u + static_cast<size_t>(cnt) * 4u, 0u);
    marrow_store_u32_le(out.data() + 0u, FOURCC_MBF1);
    marrow_store_u32_le(out.data() + 4u, 1u);
    marrow_store_u32_le(out.data() + 8u, cnt);
    for (uint32_t i = 0; i < cnt; ++i) {
        marrow_store_u32_le(out.data() + 12u + static_cast<size_t>(i) * 4u, entries_[i].mbf1_flags);
    }
    return out;
}

std::vector<uint8_t> DenseBlockRemapper::build_world_mirror_mbf1_table() const {
    /* Exact layout validated by packages/engine/world_mirror/block_facts.blood (MBF1 v1):
     *   0..48:   Header (magic="MBF1", ver=1, total_bytes, state_cnt, block_cnt, box_cnt=1,
     *            default_cnt, mod_map_cnt=0, name_bytes_len, index_cap, flags=0, reserved=0)
     *   facts:   state_cnt * 16 B (flags:u32, hardness:f32, first_box:u32, box_count:u32)
     *   blk_ids: state_cnt * 4 B (the block's first state)
     *   boxes:   box_cnt * 24 B, every distinct list of collision boxes once
     *   spans:   state_cnt * 8 B (name_off:u32, name_len:u32)
     *   defaults: default_cnt * 12 B (name_off, name_len, state) for "ns:path" of blocks with properties
     *   index:   index_cap * 4 B, open addressing over both kinds of names
     *   names:   UTF-8 canonical block names */
    constexpr uint32_t WM_BLOCK_KNOWN        = 1u << 0u;
    constexpr uint32_t WM_BLOCK_FLUID_WATER  = 1u << 1u;
    constexpr uint32_t WM_BLOCK_FLUID_LAVA   = 1u << 2u;
    constexpr uint32_t WM_BLOCK_FLUID_SOURCE = 1u << 3u;
    constexpr uint32_t WM_BLOCK_REPLACEABLE  = 1u << 4u;
    constexpr uint32_t WM_BLOCK_ENTITY       = 1u << 6u;
    constexpr uint32_t WM_BLOCK_FLUID_ANY    = 1u << 9u;
    constexpr uint32_t WM_BLOCK_CROP         = 1u << 11u;
    constexpr uint32_t WM_BLOCK_OCCLUDES     = 1u << 13u;
    constexpr uint32_t WM_BLOCK_FULL_CUBE    = 1u << 14u;
    constexpr uint32_t WM_BLOCK_SOLID_RENDER = 1u << 24u;
    constexpr uint32_t WM_BLOCK_AIR          = 1u << 25u;

    constexpr uint32_t WM_BLOCK_STURDY_DOWN   = 1u << 15u; /* then up, north, south, west, east */
    constexpr uint32_t WM_BLOCK_CENTER_DOWN   = 1u << 21u;
    constexpr uint32_t WM_BLOCK_CENTER_UP     = 1u << 22u;
    constexpr uint32_t WM_BLOCK_OPENS_BY_HAND = 1u << 28u;

    const uint32_t sc = static_cast<uint32_t>(entries_.size());
    std::string names_pool;
    struct Name {
        uint32_t off;
        uint32_t len;
        uint32_t slot;  /* what the index points at: a state, or a default (bit 31) */
        uint32_t state;
    };
    const auto add_name = [&names_pool](const std::string &text, uint32_t slot, uint32_t state) {
        const Name n{static_cast<uint32_t>(names_pool.size()), static_cast<uint32_t>(text.size()), slot, state};
        names_pool.append(text);
        return n;
    };
    static const std::string kUnnamed = "minecraft:stone";
    std::vector<Name> names;
    names.reserve(sc);
    for (uint32_t i = 0; i < sc; ++i) {
        names.push_back(add_name(entries_[i].canonical_id.empty() ? kUnnamed : entries_[i].canonical_id, i, i));
    }
    /* The plain name of a block stands for its default state, the one with the lowest state bits seen so far. */
    std::map<std::string, uint32_t> defaults;
    for (uint32_t i = 0; i < sc; ++i) {
        const auto &e = entries_[i];
        const auto [it, fresh] = defaults.try_emplace(e.base_block_id, i);
        if (!fresh && e.state_bits < entries_[it->second].state_bits) it->second = i;
    }
    std::vector<uint32_t> block_ids(sc, 0u); /* the first state seen: it never changes later on */
    std::unordered_map<std::string, uint32_t> first_state;
    for (uint32_t i = 0; i < sc; ++i) block_ids[i] = first_state.try_emplace(entries_[i].base_block_id, i).first->second;
    uint32_t dc = 0u;
    for (const auto &kv : defaults) {
        if (kv.first.empty() || kv.first == entries_[kv.second].canonical_id) continue;
        names.push_back(add_name(kv.first, 0x80000000u | dc++, kv.second));
    }

    /* Open-addressed power-of-two name index (xxh64(name, 0) & (cap - 1), linear probe,
     * 0xFFFFFFFF empty sentinel) so WorldRead.block_state_id(name) resolves in O(1). */
    uint32_t index_cap = 64u;
    while (index_cap < names.size() * 2u + 8u && index_cap < 1048576u) {
        index_cap <<= 1u;
    }
    std::vector<uint32_t> name_index(index_cap, 0xFFFFFFFFu);
    std::vector<uint32_t> index_name(index_cap, 0u);
    const uint32_t idx_mask = index_cap - 1u;
    for (uint32_t i = 0; i < names.size(); ++i) {
        const Name &n = names[i];
        uint32_t slot = static_cast<uint32_t>(marrow_xxh64(names_pool.data() + n.off, n.len, 0ULL)) & idx_mask;
        for (uint32_t p = 0; p < index_cap; ++p) {
            if (name_index[slot] == 0xFFFFFFFFu) {
                name_index[slot] = n.slot;
                index_name[slot] = i;
                break;
            }
            /* Skip duplicate canonical name if already indexed. */
            const Name &prev = names[index_name[slot]];
            if (prev.len == n.len &&
                std::memcmp(names_pool.data() + prev.off, names_pool.data() + n.off, n.len) == 0) {
                break;
            }
            slot = (slot + 1u) & idx_mask;
        }
    }

    std::vector<std::pair<uint32_t, uint32_t>> box_spans(sc, {0u, 0u});
    std::vector<BlockBox> boxes = unit_cube();
    std::map<std::vector<BlockBox>, uint32_t> box_lists{{unit_cube(), 0u}};
    for (uint32_t i = 0; i < sc; ++i) {
        const auto &list = collision_boxes(entries_[i]);
        if (list.empty()) continue;
        const auto [it, fresh] = box_lists.try_emplace(list, static_cast<uint32_t>(boxes.size()));
        if (fresh) boxes.insert(boxes.end(), list.begin(), list.end());
        box_spans[i] = {it->second, static_cast<uint32_t>(list.size())};
    }

    const size_t facts_off    = 48u;
    const size_t blkids_off   = facts_off + static_cast<size_t>(sc) * 16u;
    const size_t boxes_off    = blkids_off + static_cast<size_t>(sc) * 4u;
    const size_t spans_off    = boxes_off + boxes.size() * 24u;
    const size_t defaults_off = spans_off + static_cast<size_t>(sc) * 8u;
    const size_t index_off    = defaults_off + static_cast<size_t>(dc) * 12u;
    const size_t names_off    = index_off + static_cast<size_t>(index_cap) * 4u;
    const size_t total_bytes  = names_off + names_pool.size();

    std::vector<uint8_t> out(total_bytes, 0u);
    marrow_store_u32_le(out.data() + 0u,  FOURCC_MBF1);
    marrow_store_u32_le(out.data() + 4u,  1u);
    marrow_store_u32_le(out.data() + 8u,  static_cast<uint32_t>(total_bytes));
    marrow_store_u32_le(out.data() + 12u, sc);
    marrow_store_u32_le(out.data() + 16u, sc);
    marrow_store_u32_le(out.data() + 20u, static_cast<uint32_t>(boxes.size()));
    marrow_store_u32_le(out.data() + 24u, dc);
    marrow_store_u32_le(out.data() + 28u, 0u); /* mod_map_count = 0 */
    marrow_store_u32_le(out.data() + 32u, static_cast<uint32_t>(names_pool.size()));
    marrow_store_u32_le(out.data() + 36u, index_cap);
    marrow_store_u32_le(out.data() + 40u, 0u); /* flags = 0 */
    marrow_store_u32_le(out.data() + 44u, 0u); /* reserved = 0 */

    for (uint32_t i = 0; i < sc; ++i) {
        const auto &e = entries_[i];
        uint32_t wm_flags = WM_BLOCK_KNOWN;
        float hardness = 1.5f;
        if ((e.mbf1_flags & MBF1_AIR) != 0u || i == 0u) {
            wm_flags |= WM_BLOCK_AIR | WM_BLOCK_REPLACEABLE;
            hardness = 0.0f;
        } else if ((e.mbf1_flags & MBF1_LIQUID) != 0u) {
            bool is_lava = (e.canonical_id.find("lava") != std::string::npos);
            wm_flags |= WM_BLOCK_REPLACEABLE | WM_BLOCK_FLUID_ANY
                      | (is_lava ? WM_BLOCK_FLUID_LAVA : WM_BLOCK_FLUID_WATER);
            if (e.state_bits == 0u) wm_flags |= WM_BLOCK_FLUID_SOURCE;
            hardness = 100.0f;
        } else {
            const auto &list = collision_boxes(e);
            if ((e.mbf1_flags & MBF1_REPLACEABLE) != 0u) wm_flags |= WM_BLOCK_REPLACEABLE;
            if ((e.mbf1_flags & MBF1_SOLID) == 0u) hardness = 0.2f;
            if (list == unit_cube()) {
                wm_flags |= WM_BLOCK_FULL_CUBE;
                /* Without the game's word, a full block counts as one that hides what is behind it. */
                if ((e.mbf1_flags & MBF1_OPAQUE) != 0u) wm_flags |= WM_BLOCK_OCCLUDES;
                if ((e.mbf1_flags & MBF1_OPAQUE) != 0u || !e.from_engine) wm_flags |= WM_BLOCK_SOLID_RENDER;
            }
            for (uint32_t face = 0u; face < 6u; ++face) {
                if (covers_face(list, face)) wm_flags |= WM_BLOCK_STURDY_DOWN << face;
            }
            if ((wm_flags & WM_BLOCK_STURDY_DOWN) != 0u) wm_flags |= WM_BLOCK_CENTER_DOWN;
            if ((wm_flags & (WM_BLOCK_STURDY_DOWN << 1u)) != 0u) wm_flags |= WM_BLOCK_CENTER_UP;
        }
        if (e.from_engine) hardness = e.hardness;
        if ((e.mbf1_flags & MBF1_WATERLOGGED) != 0u) {
            wm_flags |= WM_BLOCK_FLUID_WATER | WM_BLOCK_FLUID_ANY;
        }
        if ((e.mbx1_traits & MBX1_TRAIT_BLOCK_ENTITY) != 0u) wm_flags |= WM_BLOCK_ENTITY;
        if ((e.mbx1_traits & MBX1_TRAIT_CROP) != 0u) wm_flags |= WM_BLOCK_CROP;
        if ((e.mbx1_traits & MBX1_TRAIT_DOOR) != 0u && e.canonical_id.find("iron_") == std::string::npos) {
            wm_flags |= WM_BLOCK_OPENS_BY_HAND;
        }

        uint8_t *fp = out.data() + facts_off + static_cast<size_t>(i) * 16u;
        marrow_store_u32_le(fp + 0u, wm_flags);
        uint32_t hbits = 0u;
        std::memcpy(&hbits, &hardness, 4u);
        marrow_store_u32_le(fp + 4u, hbits);
        marrow_store_u32_le(fp + 8u, box_spans[i].first);
        marrow_store_u32_le(fp + 12u, box_spans[i].second);

        marrow_store_u32_le(out.data() + blkids_off + static_cast<size_t>(i) * 4u, block_ids[i]);
        marrow_store_u32_le(out.data() + spans_off + static_cast<size_t>(i) * 8u + 0u, names[i].off);
        marrow_store_u32_le(out.data() + spans_off + static_cast<size_t>(i) * 8u + 4u, names[i].len);
    }
    for (uint32_t k = 0; k < dc; ++k) {
        const Name &n = names[sc + k];
        uint8_t *dp = out.data() + defaults_off + static_cast<size_t>(k) * 12u;
        marrow_store_u32_le(dp + 0u, n.off);
        marrow_store_u32_le(dp + 4u, n.len);
        marrow_store_u32_le(dp + 8u, n.state);
    }
    for (size_t k = 0; k < boxes.size() * 6u; ++k) {
        uint32_t bits = 0u;
        std::memcpy(&bits, &boxes[k / 6u][k % 6u], 4u);
        marrow_store_u32_le(out.data() + boxes_off + k * 4u, bits);
    }

    for (uint32_t k = 0; k < index_cap; ++k) {
        marrow_store_u32_le(out.data() + index_off + static_cast<size_t>(k) * 4u, name_index[k]);
    }

    if (!names_pool.empty()) {
        std::memcpy(out.data() + names_off, names_pool.data(), names_pool.size());
    }
    return out;
}

std::vector<uint8_t> DenseBlockRemapper::build_world_mirror_mbx1_table() const {
    /* Exact layout validated by packages/engine/world_mirror/block_extra.blood (MBX1 v1):
     *   0..40:   Header (magic="MBX1", ver=1, state_count, block_count, fluid_count=0,
     *            plant_count, item_map_count, class_pool_bytes, flags=0, reserved=0)
     *   blocks:  block_count * 40 B (block_hash:u64, block_item_hash:u64, clone_item_hash:u64,
     *            host_state_id:u32, class_off:u32, class_len:u32, meta_word:u32)
     *   states:  state_count * 8 B (block_id:u32, light:u8, state_flags:u8, fluid_idx:u16)
     *   plants:  plant_count * 16 B sorted ascending by state_id (state_id:u32, replant_id:u32,
     *            age:u16, max_age:u16, kind:u8, flags:u8, pad:u16)
     *   items:   item_map_count * 16 B sorted ascending by non-zero item_hash (item_hash:u64,
     *            default_state_id:u32, pad:u32)
     *   classes: UTF-8 Java-equivalent simple class names */
    constexpr uint32_t MBX1_HOST_SELF = 0xFFFFFFFFu;
    constexpr uint8_t  MBX1_STATE_KNOWN = 1u;
    constexpr uint32_t BLOCK_META_PLANT = 2u;
    constexpr uint32_t BLOCK_META_BONEMEALABLE = 4u;

    const uint32_t sc = static_cast<uint32_t>(entries_.size());
    const uint32_t bc = sc;

    std::string class_pool;
    std::unordered_map<std::string, std::pair<uint32_t, uint32_t>> class_spans;
    auto intern_class = [&](const char *cname) -> std::pair<uint32_t, uint32_t> {
        std::string s(cname ? cname : "Block");
        size_t dot = s.rfind('.');
        if (dot != std::string::npos) s = s.substr(dot + 1u);
        auto it = class_spans.find(s);
        if (it != class_spans.end()) return it->second;
        uint32_t off = static_cast<uint32_t>(class_pool.size());
        uint32_t len = static_cast<uint32_t>(s.size());
        class_pool.append(s);
        class_spans[s] = {off, len};
        return {off, len};
    };

    std::vector<uint32_t> plant_indices;
    std::unordered_map<uint64_t, uint32_t> item_to_state;
    for (uint32_t i = 0; i < sc; ++i) {
        const auto &e = entries_[i];
        if (e.plant_kind >= MBX1_PLANT_KIND_CROP && e.plant_kind <= MBX1_PLANT_KIND_CACTUS) {
            plant_indices.push_back(i);
        }
        if (i > 0u && !e.block_item_id.empty() && e.block_item_id != "minecraft:air") {
            uint64_t ih = marrow_xxh64(e.block_item_id.data(), e.block_item_id.size(), 0ULL);
            if (ih != 0ULL && item_to_state.find(ih) == item_to_state.end()) {
                item_to_state[ih] = i;
            }
        }
    }

    std::vector<std::pair<uint64_t, uint32_t>> sorted_items(item_to_state.begin(), item_to_state.end());
    std::sort(sorted_items.begin(), sorted_items.end(),
              [](const auto &a, const auto &b) { return a.first < b.first; });

    std::vector<std::pair<uint32_t, uint32_t>> blk_class_spans(bc);
    for (uint32_t i = 0; i < bc; ++i) {
        blk_class_spans[i] = intern_class(mbx1_class_name(entries_[i].mbx1_traits));
    }

    const uint32_t pc = static_cast<uint32_t>(plant_indices.size());
    const uint32_t ic = static_cast<uint32_t>(sorted_items.size());
    const uint32_t cp = static_cast<uint32_t>(class_pool.size());

    const size_t blocks_off = 40u;
    const size_t states_off = blocks_off + static_cast<size_t>(bc) * 40u;
    const size_t plants_off = states_off + static_cast<size_t>(sc) * 8u;
    const size_t items_off  = plants_off + static_cast<size_t>(pc) * 16u;
    const size_t class_off  = items_off  + static_cast<size_t>(ic) * 16u;
    const size_t total_bytes = class_off + cp;

    std::vector<uint8_t> out(total_bytes, 0u);
    marrow_store_u32_le(out.data() + 0u,  FOURCC_MBX1);
    marrow_store_u32_le(out.data() + 4u,  1u);
    marrow_store_u32_le(out.data() + 8u,  sc);
    marrow_store_u32_le(out.data() + 12u, bc);
    marrow_store_u32_le(out.data() + 16u, 0u); /* fluid_count = 0 */
    marrow_store_u32_le(out.data() + 20u, pc);
    marrow_store_u32_le(out.data() + 24u, ic);
    marrow_store_u32_le(out.data() + 28u, cp);
    marrow_store_u32_le(out.data() + 32u, 0u);
    marrow_store_u32_le(out.data() + 36u, 0u);

    for (uint32_t i = 0; i < bc; ++i) {
        const auto &e = entries_[i];
        const std::string &base = e.base_block_id.empty() ? e.canonical_id : e.base_block_id;
        uint64_t bh = !base.empty() ? marrow_xxh64(base.data(), base.size(), 0ULL) : 0ULL;
        uint64_t bih = (!e.block_item_id.empty() && e.block_item_id != "minecraft:air")
                     ? marrow_xxh64(e.block_item_id.data(), e.block_item_id.size(), 0ULL) : 0ULL;
        uint64_t cih = (!e.clone_item_id.empty() && e.clone_item_id != "minecraft:air")
                     ? marrow_xxh64(e.clone_item_id.data(), e.clone_item_id.size(), 0ULL) : 0ULL;
        uint32_t meta_word = 0u;
        if (e.plant_kind >= MBX1_PLANT_KIND_CROP && e.plant_kind <= MBX1_PLANT_KIND_CACTUS) {
            meta_word |= BLOCK_META_PLANT;
            if ((e.plant_flags & MBX1_PLANT_FLAG_BONEMEALABLE) != 0u) {
                meta_word |= BLOCK_META_BONEMEALABLE;
            }
        }
        uint8_t *bp = out.data() + blocks_off + static_cast<size_t>(i) * 40u;
        marrow_store_u64_le(bp + 0u,  bh);
        marrow_store_u64_le(bp + 8u,  bih);
        marrow_store_u64_le(bp + 16u, cih);
        marrow_store_u32_le(bp + 24u, MBX1_HOST_SELF);
        marrow_store_u32_le(bp + 28u, blk_class_spans[i].first);
        marrow_store_u32_le(bp + 32u, blk_class_spans[i].second);
        marrow_store_u32_le(bp + 36u, meta_word);

        uint8_t *sp = out.data() + states_off + static_cast<size_t>(i) * 8u;
        marrow_store_u32_le(sp + 0u, i);
        sp[4] = (e.light_emission <= 15u) ? e.light_emission : 15u;
        sp[5] = MBX1_STATE_KNOWN;
        marrow_store_u16_le(sp + 6u, 0u);
    }

    for (uint32_t k = 0; k < pc; ++k) {
        const auto &e = entries_[plant_indices[k]];
        uint32_t rsid = (e.plant_replant_dense_id < sc) ? e.plant_replant_dense_id : 0u;
        uint8_t *pp = out.data() + plants_off + static_cast<size_t>(k) * 16u;
        marrow_store_u32_le(pp + 0u,  e.dense_id);
        marrow_store_u32_le(pp + 4u,  rsid);
        marrow_store_u16_le(pp + 8u,  e.plant_age);
        marrow_store_u16_le(pp + 10u, e.plant_max_age);
        pp[12] = e.plant_kind;
        pp[13] = e.plant_flags;
        marrow_store_u16_le(pp + 14u, 0u);
    }

    for (uint32_t k = 0; k < ic; ++k) {
        uint8_t *ip = out.data() + items_off + static_cast<size_t>(k) * 16u;
        marrow_store_u64_le(ip + 0u, sorted_items[k].first);
        marrow_store_u32_le(ip + 8u, sorted_items[k].second);
        marrow_store_u32_le(ip + 12u, 0u);
    }

    if (cp > 0u) {
        std::memcpy(out.data() + class_off, class_pool.data(), cp);
    }
    return out;
}

const char *DenseBlockRemapper::mbx1_class_name(uint32_t traits) noexcept {
    if ((traits & MBX1_TRAIT_CUSTOM_MARROW) != 0u) return "com.marrow.hostcore.MarrowBlock";
    if ((traits & MBX1_TRAIT_CONTAINER) != 0u) return "net.minecraft.world.level.block.ChestBlock";
    if ((traits & MBX1_TRAIT_CROP) != 0u) return "net.minecraft.world.level.block.CropBlock";
    if ((traits & MBX1_TRAIT_DOOR) != 0u) return "net.minecraft.world.level.block.DoorBlock";
    if ((traits & MBX1_TRAIT_SIGN) != 0u) return "net.minecraft.world.level.block.StandingSignBlock";
    if ((traits & MBX1_TRAIT_BED) != 0u) return "net.minecraft.world.level.block.BedBlock";
    if ((traits & MBX1_TRAIT_PORTAL) != 0u) return "net.minecraft.world.level.block.NetherPortalBlock";
    if ((traits & MBX1_TRAIT_BLOCK_ENTITY) != 0u) return "net.minecraft.world.level.block.BaseEntityBlock";
    return "net.minecraft.world.level.block.Block";
}

void transcode_bedrock_subchunk_xzy_to_yzx(
    const DenseBlockRemapper &remapper,
    const uint32_t layer0_xzy[4096],
    const uint32_t *layer1_xzy_opt,
    uint32_t water_runtime_id,
    uint32_t out_yzx[4096]
) {
    for (uint32_t x = 0; x < 16u; ++x) {
        for (uint32_t z = 0; z < 16u; ++z) {
            for (uint32_t y = 0; y < 16u; ++y) {
                const uint32_t xzy_idx = (x << 8u) | (z << 4u) | y;
                const uint32_t yzx_idx = (y << 8u) | (z << 4u) | x;
                const uint32_t raw0 = layer0_xzy[xzy_idx];
                const bool waterlogged = (layer1_xzy_opt != nullptr)
                    && (water_runtime_id != 0u)
                    && (layer1_xzy_opt[xzy_idx] == water_runtime_id);
                out_yzx[yzx_idx] = remapper.to_dense(raw0, waterlogged);
            }
        }
    }
}

bool push_yzx_u32_section_to_ingest_ring(
    MarrowDualRing *ring,
    int32_t dim,
    int32_t sx,
    int32_t sy,
    int32_t sz,
    uint32_t generation,
    uint16_t extra_flags,
    const uint32_t states_yzx[4096],
    const uint8_t *sky_light_2048,
    const uint8_t *block_light_2048,
    const uint32_t *biomes_64
) {
    if (ring == nullptr || states_yzx == nullptr) return false;

    uint16_t flags = extra_flags;
    if (sky_light_2048 != nullptr) flags |= MARROW_INGEST_FLAG_HAS_SKY_ARRAY;
    if (block_light_2048 != nullptr) flags |= MARROW_INGEST_FLAG_HAS_BLOCK_ARRAY;
    if (biomes_64 != nullptr) flags |= MARROW_INGEST_FLAG_HAS_BIOMES_64;

    /* Collect distinct states up to 257 to choose UNIFORM_U32 (4), INDIRECT_U32 (5), or DIRECT_GLOBAL (2, bpe=32). */
    std::vector<uint32_t> palette;
    palette.reserve(64);
    std::unordered_map<uint32_t, uint16_t> state_to_pal;
    state_to_pal.reserve(64);
    bool exceeded_256 = false;

    for (uint32_t i = 0; i < MARROW_INGEST_SECTION_VOLUME; ++i) {
        uint32_t s = states_yzx[i];
        if (state_to_pal.find(s) == state_to_pal.end()) {
            if (palette.size() >= 256u) {
                exceeded_256 = true;
                break;
            }
            uint16_t idx = static_cast<uint16_t>(palette.size());
            palette.push_back(s);
            state_to_pal[s] = idx;
        }
    }

    MarrowChunkIngestSection sec{};
    sec.flags = flags;
    sec.dim = dim;
    sec.sx = sx;
    sec.sy = sy;
    sec.sz = sz;
    sec.generation = generation;
    sec.sky_light = sky_light_2048;
    sec.block_light = block_light_2048;
    sec.biomes = biomes_64;

    if (!exceeded_256 && palette.size() == 1u) {
        /* Mode 4: UNIFORM_U32 (1 u32 palette entry, 0 longs). */
        sec.op_mode = MARROW_INGEST_OP_UNIFORM_U32;
        sec.bpe = 0u;
        sec.palette_len = 1u;
        sec.long_count = 0u;
        sec.palette_u32 = palette.data();
        return marrow_chunk_ingest_push(ring, &sec);
    }

    if (!exceeded_256 && palette.size() <= 256u) {
        /* Mode 5: INDIRECT_U32 (palette_len u32 entries, non-spanning packed u64 longs). */
        const uint8_t bpe = bits_needed_for_palette(palette.size());
        const uint32_t per_long = 64u / bpe;
        const uint32_t long_cnt = (MARROW_INGEST_SECTION_VOLUME + per_long - 1u) / per_long;
        std::vector<uint64_t> longs(long_cnt, 0ULL);
        for (uint32_t i = 0; i < MARROW_INGEST_SECTION_VOLUME; ++i) {
            uint64_t p_idx = state_to_pal[states_yzx[i]];
            uint32_t li = i / per_long;
            uint32_t bit = (i % per_long) * bpe;
            longs[li] |= (p_idx << bit);
        }
        sec.op_mode = MARROW_INGEST_OP_INDIRECT_U32;
        sec.bpe = bpe;
        sec.palette_len = static_cast<uint16_t>(palette.size());
        sec.long_count = static_cast<uint16_t>(long_cnt);
        sec.palette_u32 = palette.data();
        sec.longs = longs.data();
        return marrow_chunk_ingest_push(ring, &sec);
    }

    /* Mode 2: DIRECT_GLOBAL (bpe = 32, 2 u32 entries per u64 = 2048 longs = 16,384 B). */
    std::vector<uint64_t> longs(MARROW_INGEST_MAX_LONG_COUNT, 0ULL);
    for (uint32_t i = 0; i < MARROW_INGEST_MAX_LONG_COUNT; ++i) {
        uint64_t lo = static_cast<uint64_t>(states_yzx[i * 2u]);
        uint64_t hi = static_cast<uint64_t>(states_yzx[i * 2u + 1u]);
        longs[i] = lo | (hi << 32u);
    }
    sec.op_mode = MARROW_INGEST_OP_DIRECT_GLOBAL;
    sec.bpe = 32u;
    sec.palette_len = 0u;
    sec.long_count = static_cast<uint16_t>(MARROW_INGEST_MAX_LONG_COUNT);
    sec.longs = longs.data();
    return marrow_chunk_ingest_push(ring, &sec);
}

std::vector<uint8_t> DenseBlockRemapper::build_world_mirror_mba1_table(uint64_t epoch) const {
    const uint32_t cnt = static_cast<uint32_t>(entries_.size());
    const uint64_t ep = (epoch == 0ULL) ? 1ULL : epoch;
    const size_t total = 32u + static_cast<size_t>(cnt) * 64u;
    std::vector<uint8_t> out(total, 0u);
    marrow_store_u32_le(out.data() + 0u,  FOURCC_MBA1);
    marrow_store_u32_le(out.data() + 4u,  1u);
    marrow_store_u32_le(out.data() + 8u,  static_cast<uint32_t>(total));
    marrow_store_u32_le(out.data() + 12u, cnt);
    marrow_store_u32_le(out.data() + 16u, 0u);
    marrow_store_u32_le(out.data() + 20u, 0u);
    marrow_store_u64_le(out.data() + 24u, ep);

    for (uint32_t i = 0; i < cnt; ++i) {
        const auto &e = entries_[i];
        const std::string &id = e.base_block_id;
        uint8_t *rec = out.data() + 32u + static_cast<size_t>(i) * 64u;

        if (i == 0u || (e.mbf1_flags & MBF1_AIR) != 0u || id == "torchmaster:invisible_light") {
            /* Invisible air / light volume: all zeros. */
            continue;
        }

        uint32_t base_col[6] = {0x828282FFu, 0x828282FFu, 0x828282FFu, 0x828282FFu, 0x828282FFu, 0x828282FFu};
        uint32_t tint_col[6] = {0u, 0u, 0u, 0u, 0u, 0u};
        uint8_t  tint_kind[6] = {0u, 0u, 0u, 0u, 0u, 0u};
        uint8_t  render_kind = 1u; /* RENDER_SOLID */
        uint8_t  shape_kind  = 1u; /* SHAPE_FULL_CUBE */
        uint8_t  light_emit  = std::min<uint8_t>(e.light_emission, 15u);
        uint8_t  light_blk   = ((e.mbf1_flags & MBF1_OPAQUE) != 0u) ? 15u : 0u;
        uint8_t  opacity     = ((e.mbf1_flags & MBF1_OPAQUE) != 0u) ? 255u : 180u;
        uint8_t  y_min       = 0u;
        uint8_t  y_max       = 16u;
        uint16_t aflags      = 0x007Fu; /* APPEAR_FULL_FACE_MASK | APPEAR_OCCLUDES */

        const auto set_all_base = [&](uint32_t rgba) {
            for (int f = 0; f < 6; ++f) base_col[f] = rgba;
        };
        const auto set_all_tint = [&](uint32_t rgba, uint8_t kind) {
            for (int f = 0; f < 6; ++f) {
                tint_col[f] = rgba;
                tint_kind[f] = kind;
            }
        };

        if (id.find("water") != std::string::npos) {
            set_all_base(0x3F76E4C0u);
            set_all_tint(0xFFFFFFFFu, 4u /* TINT_WATER */);
            render_kind = 4u; /* RENDER_FLUID */
            shape_kind  = 7u; /* SHAPE_FLUID */
            light_blk   = 1u;
            opacity     = 160u;
            aflags      = 0u;
        } else if (id.find("lava") != std::string::npos) {
            set_all_base(0xE05A18FFu);
            render_kind = 4u;
            shape_kind  = 7u;
            light_emit  = 15u;
            light_blk   = 0u;
            opacity     = 255u;
            aflags      = 0x0800u; /* APPEAR_EMISSIVE */
        } else if (id.find("leaves") != std::string::npos) {
            render_kind = 2u; /* RENDER_CUTOUT */
            shape_kind  = 1u;
            light_blk   = 1u;
            opacity     = 200u;
            aflags      = 0x0080u; /* APPEAR_FOLIAGE */
            if (id.find("cherry") != std::string::npos) {
                set_all_base(0xF2A8C6FFu);
            } else {
                set_all_base(0x8A8A8AFFu);
                set_all_tint(0xC8C8C8FFu, 2u /* TINT_FOLIAGE */);
            }
        } else if (id.find("grass_block") != std::string::npos) {
            set_all_base(0x866043FFu);
            base_col[1]  = 0x8E8E8EFFu;
            tint_col[1]  = 0xB8B8B8FFu;
            tint_kind[1] = 1u; /* TINT_GRASS */
        } else if (id.find("short_grass") != std::string::npos || id.find("tall_grass") != std::string::npos ||
                   id.find("fern") != std::string::npos || id.find("vine") != std::string::npos ||
                   id.find("bush") != std::string::npos) {
            set_all_base(0x8C9A82FFu);
            set_all_tint(0xB8B8B8FFu, 1u /* TINT_GRASS */);
            render_kind = 2u;
            shape_kind  = 6u; /* SHAPE_CROSS_PLANT */
            light_blk   = 0u;
            opacity     = 140u;
            y_max       = 12u;
            aflags      = (id.find("vine") != std::string::npos) ? 0x0080u : 0x0100u; /* APPEAR_SMALL_PLANT */
        } else if (id.find("dandelion") != std::string::npos || id.find("sunflower") != std::string::npos) {
            set_all_base(0xF2D43BFFu);
            render_kind = 2u;
            shape_kind  = 6u;
            light_blk   = 0u;
            y_max       = 10u;
            aflags      = 0x0100u;
        } else if (id.find("poppy") != std::string::npos || id.find("rose") != std::string::npos ||
                   id.find("red_tulip") != std::string::npos) {
            set_all_base(0xD83834FFu);
            render_kind = 2u;
            shape_kind  = 6u;
            light_blk   = 0u;
            y_max       = 10u;
            aflags      = 0x0100u;
        } else if (id.find("petals") != std::string::npos || id.find("peony") != std::string::npos ||
                   id.find("lilac") != std::string::npos || id.find("pink_tulip") != std::string::npos ||
                   id.find("allium") != std::string::npos) {
            set_all_base(0xF298BCFFu);
            render_kind = 2u;
            shape_kind  = 6u;
            light_blk   = 0u;
            y_max       = 10u;
            aflags      = 0x0100u;
        } else if (id.find("orchid") != std::string::npos || id.find("cornflower") != std::string::npos) {
            set_all_base(0x58B2E8FFu);
            render_kind = 2u;
            shape_kind  = 6u;
            light_blk   = 0u;
            y_max       = 10u;
            aflags      = 0x0100u;
        } else if (id.find("flower") != std::string::npos || id.find("tulip") != std::string::npos ||
                   id.find("daisy") != std::string::npos || id.find("lily") != std::string::npos) {
            set_all_base(0xEDEFE8FFu);
            render_kind = 2u;
            shape_kind  = 6u;
            light_blk   = 0u;
            y_max       = 10u;
            aflags      = 0x0100u;
        } else if (id.find("wheat") != std::string::npos || id.find("hay") != std::string::npos) {
            set_all_base(0xC8B048FFu);
            if (id.find("wheat") != std::string::npos) {
                render_kind = 2u;
                shape_kind  = 6u;
                light_blk   = 0u;
                aflags      = 0x0100u;
            }
        } else if (id.find("snow") != std::string::npos) {
            set_all_base(0xF4F9FFFFu);
            if (id == "minecraft:snow" || id == "minecraft:snow_layer") {
                shape_kind = 5u; /* SHAPE_THIN */
                light_blk  = 0u;
                y_max      = 2u;
                aflags     = 0x0001u;
            }
        } else if (id.find("red_sand") != std::string::npos) {
            set_all_base(0xBF6721FFu);
        } else if (id.find("sand") != std::string::npos) {
            set_all_base(0xDBD3A0FFu);
        } else if (id.find("dirt") != std::string::npos || id.find("farmland") != std::string::npos ||
                   id.find("podzol") != std::string::npos || id.find("mud") != std::string::npos) {
            set_all_base(0x866043FFu);
        } else if (id.find("gravel") != std::string::npos) {
            set_all_base(0x85807EFFu);
        } else if (id.find("deepslate") != std::string::npos || id.find("blackstone") != std::string::npos) {
            set_all_base(0x4C4C52FFu);
        } else if (id.find("log") != std::string::npos || id.find("planks") != std::string::npos ||
                   id.find("wood") != std::string::npos) {
            if (id.find("birch") != std::string::npos) set_all_base(0xD5C98CFFu);
            else if (id.find("spruce") != std::string::npos) set_all_base(0x6C5030FFu);
            else set_all_base(0x8F7248FFu);
        } else if (id.find("fire") != std::string::npos || id.find("campfire") != std::string::npos ||
                   id.find("torch") != std::string::npos) {
            set_all_base(0xF08828FFu);
            render_kind = 2u;
            shape_kind  = 8u; /* SHAPE_PARTIAL */
            light_emit  = 15u;
            light_blk   = 0u;
            aflags      = 0x0800u;
        } else if (const uint32_t dye = dye_color(id); dye != 0u) {
            set_all_base(dye);
        }

        if (e.from_engine) {
            light_emit = e.light_emission;
            light_blk = e.light_filter;
            const bool fluid = shape_kind == 7u, plant = shape_kind == 6u;
            if (!fluid && !e.boxes.empty()) {
                float low = 1.0f, high = 0.0f;
                for (const auto &b : e.boxes) {
                    low = std::min(low, b[1]);
                    high = std::max(high, b[4]);
                }
                y_min = static_cast<uint8_t>(std::clamp(low * 16.0f + 0.5f, 0.0f, 15.0f));
                y_max = static_cast<uint8_t>(std::clamp(high * 16.0f + 0.5f, 1.0f, 16.0f));
            }
            if (!fluid && !plant) {
                const bool walk_through = collision_boxes(e).empty();
                const bool cube = e.boxes == unit_cube() && !walk_through;
                const bool glass = id.find("glass") != std::string::npos;
                const bool seen_through = id.find("stained_glass") != std::string::npos || id == "minecraft:ice" ||
                                          id == "minecraft:frosted_ice" || id == "minecraft:slime" ||
                                          id == "minecraft:honey_block" || id == "minecraft:tinted_glass";
                aflags &= static_cast<uint16_t>(~0x007Fu);
                for (uint32_t face = 0u; face < 6u; ++face) {
                    if (!walk_through && covers_face(e.boxes, face)) aflags |= static_cast<uint16_t>(1u << face);
                }
                if ((e.mbf1_flags & MBF1_OPAQUE) != 0u) aflags |= 0x0040u; /* APPEAR_OCCLUDES */
                if (cube) {
                    shape_kind = 1u;
                } else if (e.boxes.size() > 1u && id.find("_stairs") != std::string::npos) {
                    shape_kind = 4u; /* SHAPE_STAIRS */
                } else if (!walk_through && (aflags & 1u) != 0u && y_max <= 3u) {
                    shape_kind = 5u; /* SHAPE_THIN */
                } else if (!walk_through && (aflags & 1u) != 0u && y_max == 8u) {
                    shape_kind = 2u; /* SHAPE_SLAB_BOT */
                } else if (!walk_through && (aflags & 2u) != 0u && y_min == 8u) {
                    shape_kind = 3u; /* SHAPE_SLAB_TOP */
                } else {
                    shape_kind = 8u; /* SHAPE_PARTIAL */
                }
                if (seen_through) {
                    render_kind = 3u; /* RENDER_TRANSLUCENT */
                    opacity     = 120u;
                } else if (glass) {
                    render_kind = 2u;
                    opacity     = 40u;
                } else if (cube && (e.mbf1_flags & MBF1_OPAQUE) == 0u && render_kind == 1u) {
                    render_kind = 2u; /* a cube with holes in it, such as a spawner */
                    opacity     = 140u;
                }
            }
        }

        if (e.waterlogged) {
            aflags |= 0x0200u; /* APPEAR_WATERLOGGED */
        }
        if (light_emit > 0u) {
            aflags |= 0x0800u; /* APPEAR_EMISSIVE */
        }

        for (int f = 0; f < 6; ++f) {
            marrow_store_u32_le(rec + static_cast<size_t>(f) * 4u, base_col[f]);
            marrow_store_u32_le(rec + 24u + static_cast<size_t>(f) * 4u, tint_col[f]);
            rec[48u + static_cast<size_t>(f)] = tint_kind[f];
        }
        rec[54u] = render_kind;
        rec[55u] = shape_kind;
        rec[56u] = light_emit;
        rec[57u] = light_blk;
        rec[58u] = opacity;
        rec[59u] = y_min;
        rec[60u] = y_max;
        rec[61u] = 0u;
        marrow_store_u16_le(rec + 62u, aflags & 0x1FFFu);
    }
    return out;
}

} /* namespace marrow::bedrock */
