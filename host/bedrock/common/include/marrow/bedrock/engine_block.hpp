#ifndef MARROW_BEDROCK_ENGINE_BLOCK_HPP
#define MARROW_BEDROCK_ENGINE_BLOCK_HPP

/* What the game itself knows about one block state: light, hardness, shape and state properties.
 *
 * Layout of 26.71 (the same offsets the engine's own functions use):
 *   Block      +0x68 BlockType, +0xa3 opaque cube, +0xa5 light given off, +0xa6 light swallowed, +0xb4 hardness,
 *              +0x128 state bits
 *   BlockType  +0x1d8 std::map of the state properties; a value takes the bits (last + 1 - count) .. last of the
 *              state bits. Vtable slot 10 = getVisualShape(block, scratch box) -> box */

#include <array>
#include <cstdint>
#include <string>
#include <vector>

namespace marrow::bedrock {

using BlockBox = std::array<float, 6>; /* min x, y, z, max x, y, z */

struct EngineBlockFacts {
    bool        opaque_cube = false;
    uint8_t     light_emission = 0;  /* 0..15 */
    uint8_t     light_filter = 0;    /* 0..15 */
    float       hardness = 0.0f;
    uint16_t    state_bits = 0;      /* 0 is the first state of a block, normally its default */
    std::string props;               /* "axis=y,..." sorted by name; Java's names and values where they exist */
    std::vector<BlockBox> boxes;     /* what the block looks like it fills, also for blocks one walks through */
};

/* A property as the engine stores it. */
struct EngineBlockProp {
    std::string name;
    uint32_t    value = 0;
};

/* Reads the facts of an engine Block. `call_shape` = false leaves out the one engine call (the box is then a full
 * cube). Returns false when the memory does not look like a Block. */
bool read_engine_block(const void *block, const std::string &block_id, bool call_shape, EngineBlockFacts &out);

/* Canonical Java block identity for Bedrock's split lit/unlit block names
 * (e.g. minecraft:lit_redstone_lamp -> minecraft:redstone_lamp + implicit lit=true). */
struct BedrockBlockIdentity {
    std::string java_id;
    int8_t      implicit_lit = -1; /* -1 = none, 0 = lit=false, 1 = lit=true */
};
BedrockBlockIdentity java_block_identity(const std::string &bedrock_id);

/* "facing=north,half=top" from Bedrock's own property names and numbers. */
std::string java_block_props(const std::string &block_id, const std::vector<EngineBlockProp> &props);

/* Boxes of blocks whose engine shape is only a bounding cube (stairs, fences, walls, panes); empty for others. */
std::vector<BlockBox> special_block_boxes(const std::string &block_id, const std::vector<EngineBlockProp> &props);

/* False when `facts` contradict a block everybody knows (stone, glass, glowstone...): the layout has moved. */
bool engine_block_plausible(const std::string &block_id, const EngineBlockFacts &facts) noexcept;

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_ENGINE_BLOCK_HPP */
