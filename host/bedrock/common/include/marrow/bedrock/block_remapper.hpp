/* Dense sequential 0..N u32 Bedrock RuntimeBlockId <-> Marrow canonical block-state remapper,
 * XZY -> YZX 16x16x16 subchunk transcoder, 2-layer Bedrock waterlogging flattener,
 * ChunkIngestRing u32 encoder (op_modes 4..6), and MBF1/MBX1 trait table builder.
 */

#ifndef MARROW_BEDROCK_BLOCK_REMAPPER_HPP
#define MARROW_BEDROCK_BLOCK_REMAPPER_HPP

#include "marrow/bedrock/engine_block.hpp"
#include "marrow_host_core.h"

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

/* MBF1 block flags matching packages/game/bedrock_compat/lib.blood. */
constexpr uint32_t FOURCC_MBF1 = 0x3146424Du;
constexpr uint32_t FOURCC_MBX1 = 0x3158424Du;
constexpr uint32_t FOURCC_MBA1 = 0x3141424Du;

constexpr uint32_t MBF1_AIR                = 1u << 0u;
constexpr uint32_t MBF1_SOLID              = 1u << 1u;
constexpr uint32_t MBF1_OPAQUE             = 1u << 2u;
constexpr uint32_t MBF1_LIQUID             = 1u << 3u;
constexpr uint32_t MBF1_WATERLOGGED        = 1u << 4u;
constexpr uint32_t MBF1_REPLACEABLE        = 1u << 5u;
constexpr uint32_t MBF1_REDSTONE_SOURCE    = 1u << 6u;
constexpr uint32_t MBF1_REDSTONE_CONDUCTOR = 1u << 7u;
constexpr uint32_t MBF1_CLIMBABLE          = 1u << 8u;

/* MBX1 semantic trait bits matching packages/game/bedrock_compat/lib.blood. */
constexpr uint32_t MBX1_TRAIT_BLOCK_ENTITY  = 1u << 0u;
constexpr uint32_t MBX1_TRAIT_CONTAINER     = 1u << 1u;
constexpr uint32_t MBX1_TRAIT_CROP          = 1u << 2u;
constexpr uint32_t MBX1_TRAIT_DOOR          = 1u << 3u;
constexpr uint32_t MBX1_TRAIT_SIGN          = 1u << 4u;
constexpr uint32_t MBX1_TRAIT_BED           = 1u << 5u;
constexpr uint32_t MBX1_TRAIT_PORTAL        = 1u << 6u;
constexpr uint32_t MBX1_TRAIT_CUSTOM_MARROW = 1u << 7u;

/* MBX1 world_mirror plant discriminants matching packages/engine/world_mirror/block_extra.blood. */
constexpr uint8_t MBX1_PLANT_KIND_NONE       = 0u;
constexpr uint8_t MBX1_PLANT_KIND_CROP       = 1u;
constexpr uint8_t MBX1_PLANT_KIND_COCOA      = 2u;
constexpr uint8_t MBX1_PLANT_KIND_NETHER_WART = 3u;
constexpr uint8_t MBX1_PLANT_KIND_SUGAR_CANE = 4u;
constexpr uint8_t MBX1_PLANT_KIND_CACTUS     = 5u;

constexpr uint8_t MBX1_PLANT_FLAG_MATURE       = 1u;
constexpr uint8_t MBX1_PLANT_FLAG_BONEMEALABLE = 2u;

struct DenseBlockEntry {
    uint32_t dense_id = 0;          /* Sequential 0..N u32 (0 = minecraft:air) */
    uint32_t bedrock_runtime_id = 0;/* Raw Bedrock FNV/hash/network runtime ID (often > 65535) */
    std::string canonical_id;       /* Canonical Marrow blockstate ID (e.g. minecraft:wheat[age=7]) */
    std::string base_block_id;      /* Base ns:path block ID (e.g. minecraft:wheat) */
    std::string block_item_id;      /* Block.asItem() ID (e.g. minecraft:wheat_seeds) */
    std::string clone_item_id;      /* Pick-block/seed clone item ID */
    uint32_t mbf1_flags = 0;
    uint32_t mbx1_traits = 0;
    uint8_t  light_emission = 0;    /* 0..15 */
    uint8_t  plant_kind = 0;        /* MBX1_PLANT_KIND_* */
    uint8_t  plant_flags = 0;       /* MBX1_PLANT_FLAG_* */
    uint16_t plant_age = 0;
    uint16_t plant_max_age = 0;
    uint32_t plant_replant_dense_id = 0;
    bool     waterlogged = false;
    bool     from_engine = false;   /* the four values below are the game's own; else guessed from the name */
    uint8_t  light_filter = 0;      /* 0..15 */
    uint16_t state_bits = 0;
    float    hardness = 0.0f;
    std::vector<BlockBox> boxes;    /* also for blocks one walks through */
};

/* Maps arbitrary Bedrock RuntimeBlockIds (32-bit FNV hashes or sequential server IDs,
 * plus 2-layer waterlogging pairs) into dense sequential 0..N u32 Marrow state IDs. */
class DenseBlockRemapper {
public:
    DenseBlockRemapper();

    /* Registers or returns the dense sequential u32 ID for (bedrock_runtime_id, waterlogged).
     * State 0 is permanently reserved for minecraft:air. */
    uint32_t register_state(uint32_t bedrock_runtime_id,
                            const std::string &canonical_id,
                            uint32_t mbf1_flags,
                            uint32_t mbx1_traits = 0,
                            bool waterlogged = false);

    /* Registers a crop/plant block state with explicit MBX1 plant metadata (kind, age, max_age,
     * replant state ID, clone/block item IDs) for RightClickHarvest & world_mirror. */
    uint32_t register_plant_state(uint32_t bedrock_runtime_id,
                                  const std::string &canonical_state_id,
                                  const std::string &base_block_id,
                                  const std::string &block_item_id,
                                  const std::string &clone_item_id,
                                  uint8_t plant_kind,
                                  uint16_t age,
                                  uint16_t max_age,
                                  uint32_t replant_dense_id,
                                  bool bonemealable = true,
                                  bool solid_block = false);

    /* Auto-classifies a canonical Bedrock block ID (air, liquid, crop, replaceable, solid)
     * and registers or returns its dense sequential u32 state ID. */
    uint32_t register_canonical_block(uint32_t bedrock_runtime_id,
                                      const std::string &canonical_id,
                                      bool waterlogged = false);

    /* The same for one state of a block the game described itself: every state gets its own ID and the name
     * "block_id[properties]". */
    uint32_t register_engine_block(const std::string &block_id, const EngineBlockFacts &facts);

    /* Looks up dense u32 ID by exact canonical state string (e.g. "minecraft:wheat[age=7]"),
     * returning 0 if not found. */
    uint32_t find_dense_by_canonical_name(const std::string &canonical_id) const noexcept;

    /* Looks up dense u32 ID for a raw Bedrock runtime ID + layer-1 water flag (0 if unknown). */
    uint32_t to_dense(uint32_t bedrock_runtime_id, bool waterlogged = false) const noexcept;

    /* Looks up the raw Bedrock runtime ID + waterlogged flag from a dense u32 ID. */
    bool from_dense(uint32_t dense_id, uint32_t &out_runtime_id, bool &out_waterlogged) const noexcept;

    const DenseBlockEntry *entry(uint32_t dense_id) const noexcept;
    uint32_t count() const noexcept { return static_cast<uint32_t>(entries_.size()); }

    /* Builds compact Bedrock MBF1 flag table (`magic=MBF1, ver=1, count, u32[count]`). */
    std::vector<uint8_t> build_mbf1_table() const;

    /* Builds full spec-compliant `world_mirror` MBF1 v1 snapshot (48 B header + per-state
     * 16 B facts + block_ids + deduplicated 24 B collision AABB pool + UTF-8 name spans)
     * accepted by `marrow.block_facts_region` and `WorldRead.raycast_shapes`. */
    std::vector<uint8_t> build_world_mirror_mbf1_table() const;

    /* Builds full spec-compliant `world_mirror` MBX1 v1 extended block metadata snapshot
     * (40 B header + blocks + states + fluids + sorted plants + sorted item_to_block + class pool)
     * accepted by `marrow.block_extra_region` (`WorldRead.block_plant_info`, `block_meta`, etc.). */
    std::vector<uint8_t> build_world_mirror_mbx1_table() const;

    /* Builds full spec-compliant `world_mirror` MBA1 v1 client block-appearance snapshot
     * (32 B header + 64 B per-state color/tint/render/shape/flags records) accepted by
     * `marrow.block_appearance_region` (`WorldRead.block_appearance`). */
    std::vector<uint8_t> build_world_mirror_mba1_table(uint64_t epoch) const;

    /* Maps MBX1 traits to canonical Java-equivalent class-name hint. */
    static const char *mbx1_class_name(uint32_t traits) noexcept;

private:
    std::vector<DenseBlockEntry> entries_;
    std::unordered_map<uint64_t, uint32_t> key_to_dense_;
    std::unordered_map<std::string, uint32_t> name_to_dense_;
};

/* Converts a Bedrock XZY-ordered 4,096-voxel subchunk (layer0 = main blocks, optional
 * layer1 = liquid/waterlogging layer; index = (x << 8) | (z << 4) | y) into Marrow's
 * YZX-ordered dense u32 voxel array (index = (y << 8) | (z << 4) | x). */
void transcode_bedrock_subchunk_xzy_to_yzx(
    const DenseBlockRemapper &remapper,
    const uint32_t layer0_xzy[4096],
    const uint32_t *layer1_xzy_opt, /* nullptr if single-layer */
    uint32_t water_runtime_id,
    uint32_t out_yzx[4096]
);

/* Encodes a YZX-ordered 4,096-voxel dense u32 section directly into `ring` using the most
 * compact ChunkIngestRing op_mode (UNIFORM_U32=4, INDIRECT_U32=5, or DIRECT_GLOBAL=2 bpe=32 for >256
 * distinct states or arbitrary u32 IDs > 65535). */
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
);

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_BLOCK_REMAPPER_HPP */
