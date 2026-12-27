#include "marrow/bedrock/engine_block.hpp"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstring>

namespace marrow::bedrock {

namespace {

#ifdef _MSC_VER
#define ENGINE_BLOCK_TRY __try {
#define ENGINE_BLOCK_CATCH_FALSE } __except (1 /* EXCEPTION_EXECUTE_HANDLER */) { return false; }
#else
#define ENGINE_BLOCK_TRY {
#define ENGINE_BLOCK_CATCH_FALSE }
#endif

struct RawProp {
    char     name[64];
    uint32_t value;
};

struct RawBlock {
    uint8_t  opaque;
    uint8_t  emission;
    uint8_t  filter;
    float    hardness;
    uint16_t bits;
    float    box[6];
    uint32_t prop_count;
    RawProp  props[12];
};

template <typename T>
T at(const void *p, size_t off) noexcept {
    T v;
    std::memcpy(&v, static_cast<const uint8_t *>(p) + off, sizeof(T));
    return v;
}

bool copy_name(const void *state, char out[64]) noexcept {
    /* HashedString at +0x18: hash, std::string */
    const uint64_t len = at<uint64_t>(state, 0x30), cap = at<uint64_t>(state, 0x38);
    if (len == 0u || len >= 64u || cap < len) return false;
    const char *text = cap >= 16u ? at<const char *>(state, 0x20) : static_cast<const char *>(state) + 0x20;
    std::memcpy(out, text, static_cast<size_t>(len));
    out[len] = '\0';
    return true;
}

bool read_raw(const void *block, bool call_shape, RawBlock *out) noexcept {
    ENGINE_BLOCK_TRY
        const void *type = at<const void *>(block, 0x68);
        if (type == nullptr) return false;
        out->opaque = at<uint8_t>(block, 0xa3);
        out->emission = at<uint8_t>(block, 0xa5);
        out->filter = at<uint8_t>(block, 0xa6);
        out->hardness = at<float>(block, 0xb4);
        out->bits = at<uint16_t>(block, 0x128);
        if (out->opaque > 1u || out->emission > 15u || out->filter > 15u || !std::isfinite(out->hardness)) return false;

        /* In-order walk of the property map; its head node is marked "nil". */
        const void *head = at<const void *>(type, 0x1d8);
        if (head == nullptr) return false;
        const void *stack[32];
        size_t depth = 0u;
        const void *node = at<const void *>(head, 0x08);
        for (uint32_t steps = 0u; steps < 256u && (depth != 0u || at<uint8_t>(node, 0x19) == 0u); ++steps) {
            if (at<uint8_t>(node, 0x19) == 0u) {
                if (depth == 32u) return false;
                stack[depth++] = node;
                node = at<const void *>(node, 0x00);
                continue;
            }
            node = stack[--depth];
            const uint32_t count = at<uint32_t>(node, 0x2c), last = at<uint32_t>(node, 0x30);
            const void *state = at<const void *>(node, 0x38);
            if (count == 0u || count > 16u || last > 15u || last + 1u < count || state == nullptr) return false;
            if (out->prop_count < 12u) {
                RawProp &p = out->props[out->prop_count];
                if (!copy_name(state, p.name)) return false;
                p.value = (static_cast<uint32_t>(out->bits) >> (last + 1u - count)) & ((1u << count) - 1u);
                ++out->prop_count;
            }
            node = at<const void *>(node, 0x10);
        }

        if (call_shape) {
            using GetVisualShape = const float *(*)(const void *, const void *, float *);
            const auto *vtable = at<const void *const *>(type, 0u);
            float scratch[6] = {0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f};
            const float *box = reinterpret_cast<GetVisualShape>(reinterpret_cast<uintptr_t>(vtable[10]))(type, block, scratch);
            if (box != nullptr) std::memcpy(out->box, box, sizeof(out->box));
        }
        return true;
    ENGINE_BLOCK_CATCH_FALSE
}

bool ends_with(const std::string &s, const char *tail) noexcept {
    const size_t n = std::strlen(tail);
    return s.size() >= n && s.compare(s.size() - n, n, tail) == 0;
}

uint32_t prop(const std::vector<EngineBlockProp> &props, const char *name) noexcept {
    for (const auto &p : props) {
        if (p.name == name) return p.value;
    }
    return 0u;
}

/* The part of the unit cube on one side of its middle. Sides: 0 east, 1 west, 2 south, 3 north. */
BlockBox clip_to_side(BlockBox b, uint32_t side) noexcept {
    if (side == 0u) b[0] = 0.5f;
    if (side == 1u) b[3] = 0.5f;
    if (side == 2u) b[2] = 0.5f;
    if (side == 3u) b[5] = 0.5f;
    return b;
}

} /* namespace */

BedrockBlockIdentity java_block_identity(const std::string &bedrock_id) {
    static const struct { const char *bedrock; const char *java; int8_t lit; } kLitSplits[] = {
        {"minecraft:redstone_lamp",            "minecraft:redstone_lamp",            0},
        {"minecraft:lit_redstone_lamp",        "minecraft:redstone_lamp",            1},
        {"minecraft:furnace",                  "minecraft:furnace",                  0},
        {"minecraft:lit_furnace",              "minecraft:furnace",                  1},
        {"minecraft:blast_furnace",            "minecraft:blast_furnace",            0},
        {"minecraft:lit_blast_furnace",        "minecraft:blast_furnace",            1},
        {"minecraft:smoker",                   "minecraft:smoker",                   0},
        {"minecraft:lit_smoker",               "minecraft:smoker",                   1},
        {"minecraft:redstone_ore",             "minecraft:redstone_ore",             0},
        {"minecraft:lit_redstone_ore",         "minecraft:redstone_ore",             1},
        {"minecraft:deepslate_redstone_ore",   "minecraft:deepslate_redstone_ore",   0},
        {"minecraft:lit_deepslate_redstone_ore","minecraft:deepslate_redstone_ore",  1},
        {"minecraft:unlit_redstone_torch",     "minecraft:redstone_torch",           0},
        {"minecraft:redstone_torch",           "minecraft:redstone_torch",           1},
    };
    for (const auto &entry : kLitSplits) {
        if (bedrock_id == entry.bedrock) {
            return {entry.java, entry.lit};
        }
    }
    return {bedrock_id, -1};
}

std::string java_block_props(const std::string &block_id, const std::vector<EngineBlockProp> &props) {
    static const char *const kAxis[] = {"y", "x", "z"};
    static const char *const kStairs[] = {"east", "west", "south", "north"};
    static const char *const kCorner[] = {"straight", "inner_left", "inner_right", "outer_left", "outer_right"};
    static const char *const kCardinal[] = {"south", "west", "north", "east"};
    static const char *const kFace[] = {"down", "up", "north", "south", "west", "east"};
    static const char *const kBottomTop[] = {"bottom", "top"};
    static const char *const kLowerUpper[] = {"lower", "upper"};
    static const char *const kLeftRight[] = {"left", "right"};
    static const char *const kBool[] = {"false", "true"};
    struct Rule {
        const char        *from;
        const char        *to;
        const char *const *values; /* null = a number */
        uint32_t           count;
        uint32_t           add;    /* to a number */
    };
    static const Rule kRules[] = {
        {"pillar_axis", "axis", kAxis, 3u, 0u},
        {"weirdo_direction", "facing", kStairs, 4u, 0u},
        {"upside_down_bit", "half", kBottomTop, 2u, 0u},
        {"minecraft:corner", "shape", kCorner, 5u, 0u},
        {"minecraft:vertical_half", "type", kBottomTop, 2u, 0u},
        {"minecraft:cardinal_direction", "facing", kCardinal, 4u, 0u},
        {"facing_direction", "facing", kFace, 6u, 0u},
        {"minecraft:facing_direction", "facing", kFace, 6u, 0u},
        {"minecraft:block_face", "facing", kFace, 6u, 0u},
        {"open_bit", "open", kBool, 2u, 0u},
        {"upper_block_bit", "half", kLowerUpper, 2u, 0u},
        {"door_hinge_bit", "hinge", kLeftRight, 2u, 0u},
        {"powered_bit", "powered", kBool, 2u, 0u},
        {"persistent_bit", "persistent", kBool, 2u, 0u},
        {"hanging", "hanging", kBool, 2u, 0u},
        {"lit", "lit", kBool, 2u, 0u},
        {"growth", "age", nullptr, 0u, 0u},
        {"age", "age", nullptr, 0u, 0u},
        {"liquid_depth", "level", nullptr, 0u, 0u},
        {"height", "layers", nullptr, 0u, 1u},
        {"candles", "candles", nullptr, 0u, 1u},
        {"redstone_signal", "power", nullptr, 0u, 0u},
    };
    std::vector<std::pair<std::string, std::string>> out;
    for (const auto &p : props) {
        std::string key = p.name.substr(p.name.find(':') == std::string::npos ? 0u : p.name.find(':') + 1u);
        std::string value = std::to_string(p.value);
        if (p.name == "extinguished" && ends_with(block_id, "campfire")) {
            key = "lit";
            value = p.value != 0u ? "false" : "true";
        }
        for (const auto &r : kRules) {
            if (p.name != r.from) continue;
            if (r.values != nullptr && p.value >= r.count) break;
            key = r.to;
            value = r.values != nullptr ? r.values[p.value] : std::to_string(p.value + r.add);
            break;
        }
        const bool taken = std::any_of(out.begin(), out.end(), [&](const auto &kv) { return kv.first == key; });
        if (!taken) out.emplace_back(std::move(key), std::move(value));
    }
    const BedrockBlockIdentity ident = java_block_identity(block_id);
    if (ident.implicit_lit >= 0) {
        const bool has_lit = std::any_of(out.begin(), out.end(), [](const auto &kv) { return kv.first == "lit"; });
        if (!has_lit) out.emplace_back("lit", ident.implicit_lit != 0 ? "true" : "false");
    }
    std::sort(out.begin(), out.end());
    std::string text;
    for (const auto &kv : out) {
        if (!text.empty()) text.push_back(',');
        text += kv.first + "=" + kv.second;
    }
    return text;
}

std::vector<BlockBox> special_block_boxes(const std::string &block_id, const std::vector<EngineBlockProp> &props) {
    std::vector<BlockBox> out;
    if (ends_with(block_id, "_stairs")) {
        static const uint32_t kLeftOf[] = {3u, 2u, 0u, 1u}; /* standing on the stairs, looking up them */
        const bool top = prop(props, "upside_down_bit") != 0u;
        const uint32_t back = prop(props, "weirdo_direction") & 3u;
        const uint32_t corner = prop(props, "minecraft:corner"); /* 1, 2 inner left, right; 3, 4 outer left, right */
        const uint32_t left = kLeftOf[back], side = (corner == 1u || corner == 3u) ? left : left ^ 1u;
        const BlockBox low{0.0f, 0.0f, 0.0f, 1.0f, 0.5f, 1.0f}, high{0.0f, 0.5f, 0.0f, 1.0f, 1.0f, 1.0f};
        const BlockBox step = clip_to_side(top ? low : high, back);
        out.push_back(top ? high : low);
        out.push_back(corner >= 3u ? clip_to_side(step, side) : step);
        if (corner == 1u || corner == 2u) out.push_back(clip_to_side(clip_to_side(top ? low : high, back ^ 1u), side));
    } else if (ends_with(block_id, "_wall")) {
        static const struct { const char *name; BlockBox box; } kArms[] = {
            {"wall_connection_type_north", {0.3125f, 0.0f, 0.0f, 0.6875f, 0.875f, 0.5f}},
            {"wall_connection_type_east", {0.5f, 0.0f, 0.3125f, 1.0f, 0.875f, 0.6875f}},
            {"wall_connection_type_south", {0.3125f, 0.0f, 0.5f, 0.6875f, 0.875f, 1.0f}},
            {"wall_connection_type_west", {0.0f, 0.0f, 0.3125f, 0.5f, 0.875f, 0.6875f}},
        };
        for (const auto &arm : kArms) {
            const uint32_t kind = prop(props, arm.name); /* none, short, tall */
            if (kind == 0u) continue;
            out.push_back(arm.box);
            if (kind == 2u) out.back()[4] = 1.0f;
        }
        if (out.empty() || prop(props, "wall_post_bit") != 0u) out.insert(out.begin(), {0.25f, 0.0f, 0.25f, 0.75f, 1.0f, 0.75f});
    } else if (ends_with(block_id, "_fence")) { /* what it joins up with is not part of the state */
        out.push_back({0.375f, 0.0f, 0.375f, 0.625f, 1.0f, 0.625f});
    } else if (ends_with(block_id, "glass_pane") || ends_with(block_id, "_bars")) {
        out.push_back({0.4375f, 0.0f, 0.4375f, 0.5625f, 1.0f, 0.5625f});
    }
    return out;
}

bool read_engine_block(const void *block, const std::string &block_id, bool call_shape, EngineBlockFacts &out) {
    if (block == nullptr) return false;
    RawBlock raw{};
    raw.box[3] = raw.box[4] = raw.box[5] = 1.0f;
    if (!read_raw(block, call_shape, &raw)) return false;
    out = EngineBlockFacts{};
    out.opaque_cube = raw.opaque != 0u;
    out.light_emission = raw.emission;
    out.light_filter = raw.filter;
    out.hardness = raw.hardness;
    out.state_bits = raw.bits;
    std::vector<EngineBlockProp> props;
    for (uint32_t i = 0u; i < raw.prop_count; ++i) props.push_back({raw.props[i].name, raw.props[i].value});
    out.props = java_block_props(block_id, props);
    out.boxes = special_block_boxes(block_id, props);
    if (out.boxes.empty()) {
        BlockBox b;
        bool sane = true;
        for (size_t i = 0u; i < 6u; ++i) {
            b[i] = raw.box[i];
            sane = sane && std::isfinite(b[i]) && b[i] >= -1.0f && b[i] <= 2.0f;
        }
        if (!sane) b = {0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f};
        if (b[3] > b[0] && b[4] > b[1] && b[5] > b[2]) out.boxes.push_back(b);
    }
    return true;
}

bool engine_block_plausible(const std::string &block_id, const EngineBlockFacts &facts) noexcept {
    static const struct { const char *id; bool opaque; uint8_t light; } kKnown[] = {
        {"minecraft:stone", true, 0u},      {"minecraft:dirt", true, 0u},   {"minecraft:grass_block", true, 0u},
        {"minecraft:deepslate", true, 0u},  {"minecraft:sand", true, 0u},   {"minecraft:netherrack", true, 0u},
        {"minecraft:end_stone", true, 0u},  {"minecraft:bedrock", true, 0u}, {"minecraft:glowstone", true, 15u},
        {"minecraft:glass", false, 0u},     {"minecraft:torch", false, 14u}, {"minecraft:water", false, 0u},
        {"minecraft:lava", false, 15u},     {"minecraft:lantern", false, 15u},
    };
    for (const auto &k : kKnown) {
        if (block_id == k.id) return facts.opaque_cube == k.opaque && facts.light_emission == k.light;
    }
    return true;
}

} /* namespace marrow::bedrock */
