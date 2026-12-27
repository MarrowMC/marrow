#include "marrow/bedrock/nbt_codec.hpp"
#include "marrow_host_core.h"

#include <cstring>

namespace marrow::bedrock {

NbtValue NbtValue::make_byte(int8_t v) { return {NbtTagKind::Byte, v}; }
NbtValue NbtValue::make_short(int16_t v) { return {NbtTagKind::Short, v}; }
NbtValue NbtValue::make_int(int32_t v) { return {NbtTagKind::Int, v}; }
NbtValue NbtValue::make_long(int64_t v) { return {NbtTagKind::Long, v}; }
NbtValue NbtValue::make_float(float v) { return {NbtTagKind::Float, v}; }
NbtValue NbtValue::make_double(double v) { return {NbtTagKind::Double, v}; }
NbtValue NbtValue::make_byte_array(std::vector<uint8_t> v) { return {NbtTagKind::ByteArray, std::move(v)}; }
NbtValue NbtValue::make_string(std::string v) { return {NbtTagKind::String, std::move(v)}; }
NbtValue NbtValue::make_list(NbtTagKind elem_kind, std::vector<NbtValue> items) {
    return {NbtTagKind::List, NbtList{elem_kind, std::move(items)}};
}
NbtValue NbtValue::make_compound(NbtCompound fields) { return {NbtTagKind::Compound, std::move(fields)}; }
NbtValue NbtValue::make_int_array(std::vector<int32_t> v) { return {NbtTagKind::IntArray, std::move(v)}; }
NbtValue NbtValue::make_long_array(std::vector<int64_t> v) { return {NbtTagKind::LongArray, std::move(v)}; }

namespace {

void push_u16_le(std::vector<uint8_t> &out, uint16_t v) {
    out.push_back(static_cast<uint8_t>(v & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 8u) & 0xFFu));
}

void push_u32_le(std::vector<uint8_t> &out, uint32_t v) {
    out.push_back(static_cast<uint8_t>(v & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 8u) & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 16u) & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 24u) & 0xFFu));
}

void push_u64_le(std::vector<uint8_t> &out, uint64_t v) {
    push_u32_le(out, static_cast<uint32_t>(v & 0xFFFFFFFFULL));
    push_u32_le(out, static_cast<uint32_t>((v >> 32u) & 0xFFFFFFFFULL));
}

void push_var_u32(std::vector<uint8_t> &out, uint32_t v) {
    while ((v & ~0x7Fu) != 0u) {
        out.push_back(static_cast<uint8_t>((v & 0x7Fu) | 0x80u));
        v >>= 7u;
    }
    out.push_back(static_cast<uint8_t>(v));
}

void push_var_u64(std::vector<uint8_t> &out, uint64_t v) {
    while ((v & ~0x7FULL) != 0ULL) {
        out.push_back(static_cast<uint8_t>((v & 0x7FULL) | 0x80ULL));
        v >>= 7u;
    }
    out.push_back(static_cast<uint8_t>(v));
}

void push_zigzag_i32(std::vector<uint8_t> &out, int32_t v) {
    uint32_t u = (static_cast<uint32_t>(v) << 1u) ^ static_cast<uint32_t>(v >> 31);
    push_var_u32(out, u);
}

void push_zigzag_i64(std::vector<uint8_t> &out, int64_t v) {
    uint64_t u = (static_cast<uint64_t>(v) << 1u) ^ static_cast<uint64_t>(v >> 63);
    push_var_u64(out, u);
}

void push_nbt_str(std::vector<uint8_t> &out, const std::string &s, bool network_mode) {
    if (network_mode) {
        push_var_u32(out, static_cast<uint32_t>(s.size()));
    } else {
        push_u16_le(out, static_cast<uint16_t>(s.size()));
    }
    out.insert(out.end(), s.begin(), s.end());
}

void encode_payload(std::vector<uint8_t> &out, const NbtValue &val, bool net) {
    switch (val.kind) {
        case NbtTagKind::End:
            break;
        case NbtTagKind::Byte:
            out.push_back(static_cast<uint8_t>(std::get<int8_t>(val.data)));
            break;
        case NbtTagKind::Short:
            push_u16_le(out, static_cast<uint16_t>(std::get<int16_t>(val.data)));
            break;
        case NbtTagKind::Int:
            if (net) push_zigzag_i32(out, std::get<int32_t>(val.data));
            else push_u32_le(out, static_cast<uint32_t>(std::get<int32_t>(val.data)));
            break;
        case NbtTagKind::Long:
            if (net) push_zigzag_i64(out, std::get<int64_t>(val.data));
            else push_u64_le(out, static_cast<uint64_t>(std::get<int64_t>(val.data)));
            break;
        case NbtTagKind::Float: {
            uint32_t bits = 0;
            float f = std::get<float>(val.data);
            std::memcpy(&bits, &f, 4);
            push_u32_le(out, bits);
            break;
        }
        case NbtTagKind::Double: {
            uint64_t bits = 0;
            double d = std::get<double>(val.data);
            std::memcpy(&bits, &d, 8);
            push_u64_le(out, bits);
            break;
        }
        case NbtTagKind::ByteArray: {
            const auto &ba = std::get<std::vector<uint8_t>>(val.data);
            if (net) push_zigzag_i32(out, static_cast<int32_t>(ba.size()));
            else push_u32_le(out, static_cast<uint32_t>(ba.size()));
            out.insert(out.end(), ba.begin(), ba.end());
            break;
        }
        case NbtTagKind::String:
            push_nbt_str(out, std::get<std::string>(val.data), net);
            break;
        case NbtTagKind::List: {
            const auto &lst = std::get<NbtList>(val.data);
            out.push_back(static_cast<uint8_t>(lst.elem_kind));
            if (net) push_zigzag_i32(out, static_cast<int32_t>(lst.items.size()));
            else push_u32_le(out, static_cast<uint32_t>(lst.items.size()));
            for (const auto &it : lst.items) {
                encode_payload(out, it, net);
            }
            break;
        }
        case NbtTagKind::Compound: {
            const auto &cmp = std::get<NbtCompound>(val.data);
            for (const auto &[k, v] : cmp) {
                out.push_back(static_cast<uint8_t>(v.kind));
                push_nbt_str(out, k, net);
                encode_payload(out, v, net);
            }
            out.push_back(static_cast<uint8_t>(NbtTagKind::End));
            break;
        }
        case NbtTagKind::IntArray: {
            const auto &ia = std::get<std::vector<int32_t>>(val.data);
            if (net) push_zigzag_i32(out, static_cast<int32_t>(ia.size()));
            else push_u32_le(out, static_cast<uint32_t>(ia.size()));
            for (int32_t x : ia) {
                if (net) push_zigzag_i32(out, x);
                else push_u32_le(out, static_cast<uint32_t>(x));
            }
            break;
        }
        case NbtTagKind::LongArray: {
            const auto &la = std::get<std::vector<int64_t>>(val.data);
            if (net) push_zigzag_i32(out, static_cast<int32_t>(la.size()));
            else push_u32_le(out, static_cast<uint32_t>(la.size()));
            for (int64_t x : la) {
                if (net) push_zigzag_i64(out, x);
                else push_u64_le(out, static_cast<uint64_t>(x));
            }
            break;
        }
    }
}

struct NbtReader {
    const uint8_t *data = nullptr;
    size_t len = 0;
    size_t pos = 0;
    bool net = false;

    bool read_u8(uint8_t &out) {
        if (pos >= len) return false;
        out = data[pos++];
        return true;
    }

    bool read_u16_le(uint16_t &out) {
        if (len - pos < 2u) return false;
        out = marrow_load_u16_le(data + pos);
        pos += 2u;
        return true;
    }

    bool read_u32_le(uint32_t &out) {
        if (len - pos < 4u) return false;
        out = marrow_load_u32_le(data + pos);
        pos += 4u;
        return true;
    }

    bool read_u64_le(uint64_t &out) {
        if (len - pos < 8u) return false;
        out = marrow_load_u64_le(data + pos);
        pos += 8u;
        return true;
    }

    bool read_var_u32(uint32_t &out) {
        out = 0;
        uint32_t shift = 0;
        for (int i = 0; i < 5; ++i) {
            uint8_t b = 0;
            if (!read_u8(b)) return false;
            out |= static_cast<uint32_t>(b & 0x7Fu) << shift;
            if ((b & 0x80u) == 0u) return true;
            shift += 7u;
        }
        return false;
    }

    bool read_var_u64(uint64_t &out) {
        out = 0;
        uint32_t shift = 0;
        for (int i = 0; i < 10; ++i) {
            uint8_t b = 0;
            if (!read_u8(b)) return false;
            out |= static_cast<uint64_t>(b & 0x7Fu) << shift;
            if ((b & 0x80u) == 0u) return true;
            shift += 7u;
        }
        return false;
    }

    bool read_zigzag_i32(int32_t &out) {
        uint32_t u = 0;
        if (!read_var_u32(u)) return false;
        out = static_cast<int32_t>((u >> 1u) ^ (~(u & 1u) + 1u));
        return true;
    }

    bool read_zigzag_i64(int64_t &out) {
        uint64_t u = 0;
        if (!read_var_u64(u)) return false;
        out = static_cast<int64_t>((u >> 1u) ^ (~(u & 1ULL) + 1ULL));
        return true;
    }

    bool read_str(std::string &out) {
        uint32_t slen = 0;
        if (net) {
            if (!read_var_u32(slen)) return false;
        } else {
            uint16_t s16 = 0;
            if (!read_u16_le(s16)) return false;
            slen = s16;
        }
        if (slen > len - pos) return false;
        out.assign(reinterpret_cast<const char *>(data + pos), slen);
        pos += slen;
        return true;
    }

    bool read_i32(int32_t &out) {
        if (net) return read_zigzag_i32(out);
        uint32_t u = 0;
        if (!read_u32_le(u)) return false;
        out = static_cast<int32_t>(u);
        return true;
    }

    bool read_i64(int64_t &out) {
        if (net) return read_zigzag_i64(out);
        uint64_t u = 0;
        if (!read_u64_le(u)) return false;
        out = static_cast<int64_t>(u);
        return true;
    }

    bool read_payload(NbtTagKind kind, NbtValue &out, uint32_t depth, uint32_t max_depth) {
        if (depth > max_depth) return false;
        switch (kind) {
            case NbtTagKind::End:
                out = {};
                return true;
            case NbtTagKind::Byte: {
                uint8_t b = 0;
                if (!read_u8(b)) return false;
                out = NbtValue::make_byte(static_cast<int8_t>(b));
                return true;
            }
            case NbtTagKind::Short: {
                uint16_t s = 0;
                if (!read_u16_le(s)) return false;
                out = NbtValue::make_short(static_cast<int16_t>(s));
                return true;
            }
            case NbtTagKind::Int: {
                int32_t v = 0;
                if (!read_i32(v)) return false;
                out = NbtValue::make_int(v);
                return true;
            }
            case NbtTagKind::Long: {
                int64_t v = 0;
                if (!read_i64(v)) return false;
                out = NbtValue::make_long(v);
                return true;
            }
            case NbtTagKind::Float: {
                uint32_t bits = 0;
                if (!read_u32_le(bits)) return false;
                float f = 0.0f;
                std::memcpy(&f, &bits, 4);
                out = NbtValue::make_float(f);
                return true;
            }
            case NbtTagKind::Double: {
                uint64_t bits = 0;
                if (!read_u64_le(bits)) return false;
                double d = 0.0;
                std::memcpy(&d, &bits, 8);
                out = NbtValue::make_double(d);
                return true;
            }
            case NbtTagKind::ByteArray: {
                int32_t cnt = 0;
                if (!read_i32(cnt) || cnt < 0 || static_cast<size_t>(cnt) > len - pos) return false;
                std::vector<uint8_t> ba(data + pos, data + pos + cnt);
                pos += static_cast<size_t>(cnt);
                out = NbtValue::make_byte_array(std::move(ba));
                return true;
            }
            case NbtTagKind::String: {
                std::string s;
                if (!read_str(s)) return false;
                out = NbtValue::make_string(std::move(s));
                return true;
            }
            case NbtTagKind::List: {
                uint8_t ek = 0;
                int32_t cnt = 0;
                if (!read_u8(ek) || ek > 12u || !read_i32(cnt) || cnt < 0 || cnt > 65536) return false;
                std::vector<NbtValue> items;
                items.reserve(static_cast<size_t>(cnt));
                for (int32_t i = 0; i < cnt; ++i) {
                    NbtValue elem;
                    if (!read_payload(static_cast<NbtTagKind>(ek), elem, depth + 1u, max_depth)) return false;
                    items.push_back(std::move(elem));
                }
                out = NbtValue::make_list(static_cast<NbtTagKind>(ek), std::move(items));
                return true;
            }
            case NbtTagKind::Compound: {
                NbtCompound cmp;
                while (true) {
                    uint8_t tk = 0;
                    if (!read_u8(tk)) return false;
                    if (tk == 0u) break;
                    if (tk > 12u) return false;
                    std::string name;
                    if (!read_str(name)) return false;
                    NbtValue child;
                    if (!read_payload(static_cast<NbtTagKind>(tk), child, depth + 1u, max_depth)) return false;
                    cmp[std::move(name)] = std::move(child);
                }
                out = NbtValue::make_compound(std::move(cmp));
                return true;
            }
            case NbtTagKind::IntArray: {
                int32_t cnt = 0;
                if (!read_i32(cnt) || cnt < 0 || cnt > 65536) return false;
                std::vector<int32_t> ia;
                ia.reserve(static_cast<size_t>(cnt));
                for (int32_t i = 0; i < cnt; ++i) {
                    int32_t x = 0;
                    if (!read_i32(x)) return false;
                    ia.push_back(x);
                }
                out = NbtValue::make_int_array(std::move(ia));
                return true;
            }
            case NbtTagKind::LongArray: {
                int32_t cnt = 0;
                if (!read_i32(cnt) || cnt < 0 || cnt > 65536) return false;
                std::vector<int64_t> la;
                la.reserve(static_cast<size_t>(cnt));
                for (int32_t i = 0; i < cnt; ++i) {
                    int64_t x = 0;
                    if (!read_i64(x)) return false;
                    la.push_back(x);
                }
                out = NbtValue::make_long_array(std::move(la));
                return true;
            }
        }
        return false;
    }
};

std::vector<uint8_t> encode_root_impl(const NbtCompound &root, const std::string &root_name, bool net) {
    std::vector<uint8_t> out;
    out.push_back(static_cast<uint8_t>(NbtTagKind::Compound));
    push_nbt_str(out, root_name, net);
    NbtValue rv = NbtValue::make_compound(root);
    encode_payload(out, rv, net);
    return out;
}

std::optional<NbtCompound> decode_root_impl(const uint8_t *data, size_t len, uint32_t max_depth, bool net) {
    if (data == nullptr || len < 2u) return std::nullopt;
    NbtReader r{data, len, 0, net};
    uint8_t root_tag = 0;
    if (!r.read_u8(root_tag) || root_tag != static_cast<uint8_t>(NbtTagKind::Compound)) {
        return std::nullopt;
    }
    std::string root_name;
    if (!r.read_str(root_name)) return std::nullopt;
    NbtValue val;
    if (!r.read_payload(NbtTagKind::Compound, val, 0u, max_depth)) return std::nullopt;
    return std::move(std::get<NbtCompound>(val.data));
}

} /* namespace */

std::vector<uint8_t> encode_bedrock_disk_nbt(const NbtCompound &root, const std::string &root_name) {
    return encode_root_impl(root, root_name, false);
}

std::optional<NbtCompound> decode_bedrock_disk_nbt(const uint8_t *data, size_t len, uint32_t max_depth) {
    return decode_root_impl(data, len, max_depth, false);
}

std::vector<uint8_t> encode_bedrock_level_dat(uint32_t storage_version, const NbtCompound &root) {
    std::vector<uint8_t> payload = encode_bedrock_disk_nbt(root, "");
    std::vector<uint8_t> out;
    out.reserve(8u + payload.size());
    push_u32_le(out, storage_version);
    push_u32_le(out, static_cast<uint32_t>(payload.size()));
    out.insert(out.end(), payload.begin(), payload.end());
    return out;
}

bool decode_bedrock_level_dat(const uint8_t *data, size_t len, uint32_t &out_storage_version, NbtCompound &out_root) {
    if (data == nullptr || len < 8u) return false;
    out_storage_version = marrow_load_u32_le(data + 0u);
    uint32_t plen = marrow_load_u32_le(data + 4u);
    if (static_cast<size_t>(plen) > len - 8u) return false;
    auto decoded = decode_bedrock_disk_nbt(data + 8u, plen, 32u);
    if (!decoded.has_value()) return false;
    out_root = std::move(*decoded);
    return true;
}

std::vector<uint8_t> encode_bedrock_network_nbt(const NbtCompound &root, const std::string &root_name) {
    return encode_root_impl(root, root_name, true);
}

std::optional<NbtCompound> decode_bedrock_network_nbt(const uint8_t *data, size_t len, uint32_t max_depth) {
    return decode_root_impl(data, len, max_depth, true);
}

std::vector<uint8_t> wrap_mcp1_in_bedrock_userdata(const uint8_t *mcp1, size_t len,
                                                   const NbtCompound *existing_userdata) {
    NbtCompound cmp = (existing_userdata != nullptr) ? *existing_userdata : NbtCompound{};
    std::vector<uint8_t> blob;
    if (mcp1 != nullptr && len > 0u) {
        blob.assign(mcp1, mcp1 + len);
    }
    cmp[BEDROCK_USERDATA_MCP1_KEY] = NbtValue::make_byte_array(std::move(blob));
    return encode_bedrock_disk_nbt(cmp, "");
}

std::optional<std::vector<uint8_t>> extract_mcp1_from_bedrock_userdata(const uint8_t *userdata_nbt, size_t len) {
    auto cmp = decode_bedrock_disk_nbt(userdata_nbt, len, 32u);
    if (!cmp.has_value()) return std::nullopt;
    auto it = cmp->find(BEDROCK_USERDATA_MCP1_KEY);
    if (it == cmp->end() || it->second.kind != NbtTagKind::ByteArray) return std::nullopt;
    return std::get<std::vector<uint8_t>>(it->second.data);
}

} /* namespace marrow::bedrock */
