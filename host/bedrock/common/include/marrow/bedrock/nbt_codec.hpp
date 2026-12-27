/* Fast C++20 Bedrock Edition NBT codec (LE disk NBT, 8-byte level.dat header,
 * and VarInt/ZigZag network NBT) plus MCP1 <-> Bedrock ItemStack::mUserData bridge.
 * Matches packages/core/nbt/bedrock_codec.blood and bedrock_compat/lib.blood.
 */

#ifndef MARROW_BEDROCK_NBT_CODEC_HPP
#define MARROW_BEDROCK_NBT_CODEC_HPP

#include <cstddef>
#include <cstdint>
#include <map>
#include <optional>
#include <string>
#include <variant>
#include <vector>

namespace marrow::bedrock {

enum class NbtTagKind : uint8_t {
    End       = 0,
    Byte      = 1,
    Short     = 2,
    Int       = 3,
    Long      = 4,
    Float     = 5,
    Double    = 6,
    ByteArray = 7,
    String    = 8,
    List      = 9,
    Compound  = 10,
    IntArray  = 11,
    LongArray = 12,
};

struct NbtValue;
using NbtCompound = std::map<std::string, NbtValue>;
struct NbtList {
    NbtTagKind elem_kind = NbtTagKind::End;
    std::vector<NbtValue> items;
};

struct NbtValue {
    NbtTagKind kind = NbtTagKind::End;
    std::variant<
        std::monostate,
        int8_t,
        int16_t,
        int32_t,
        int64_t,
        float,
        double,
        std::vector<uint8_t>,
        std::string,
        NbtList,
        NbtCompound,
        std::vector<int32_t>,
        std::vector<int64_t>
    > data;

    static NbtValue make_byte(int8_t v);
    static NbtValue make_short(int16_t v);
    static NbtValue make_int(int32_t v);
    static NbtValue make_long(int64_t v);
    static NbtValue make_float(float v);
    static NbtValue make_double(double v);
    static NbtValue make_byte_array(std::vector<uint8_t> v);
    static NbtValue make_string(std::string v);
    static NbtValue make_list(NbtTagKind elem_kind, std::vector<NbtValue> items);
    static NbtValue make_compound(NbtCompound fields = {});
    static NbtValue make_int_array(std::vector<int32_t> v);
    static NbtValue make_long_array(std::vector<int64_t> v);
};

/* Bedrock LE disk NBT encode/decode (used by mUserData, LevelDB, and level.dat payload). */
std::vector<uint8_t> encode_bedrock_disk_nbt(const NbtCompound &root, const std::string &root_name = "");
std::optional<NbtCompound> decode_bedrock_disk_nbt(const uint8_t *data, size_t len, uint32_t max_depth = 32);

/* Bedrock level.dat (8-byte header: u32 storage_version + u32 payload_len + LE disk NBT). */
std::vector<uint8_t> encode_bedrock_level_dat(uint32_t storage_version, const NbtCompound &root);
bool decode_bedrock_level_dat(const uint8_t *data, size_t len, uint32_t &out_storage_version, NbtCompound &out_root);

/* Bedrock network VarInt / ZigZag NBT encode/decode. */
std::vector<uint8_t> encode_bedrock_network_nbt(const NbtCompound &root, const std::string &root_name = "");
std::optional<NbtCompound> decode_bedrock_network_nbt(const uint8_t *data, size_t len, uint32_t max_depth = 32);

/* MCP1 <-> Bedrock ItemStack::mUserData ("marrow_mcp1" ByteArray tag). */
inline constexpr const char *BEDROCK_USERDATA_MCP1_KEY = "marrow_mcp1";

std::vector<uint8_t> wrap_mcp1_in_bedrock_userdata(const uint8_t *mcp1, size_t len,
                                                   const NbtCompound *existing_userdata = nullptr);
std::optional<std::vector<uint8_t>> extract_mcp1_from_bedrock_userdata(const uint8_t *userdata_nbt, size_t len);

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_NBT_CODEC_HPP */
