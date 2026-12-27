#include "marrow/bedrock/jwt_proto.hpp"
#include "marrow_host_core.h"

#include <cctype>
#include <cstring>

namespace marrow::bedrock {

namespace {

constexpr char B64URL_ALPHABET[] =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

int b64url_val(char c) noexcept {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return 26 + (c - 'a');
    if (c >= '0' && c <= '9') return 52 + (c - '0');
    if (c == '-' || c == '+') return 62;
    if (c == '_' || c == '/') return 63;
    return -1;
}

inline uint64_t rotl64(uint64_t x, int r) noexcept {
    return (x << r) | (x >> (64 - r));
}

inline uint64_t xxh64_round(uint64_t acc, uint64_t input) noexcept {
    constexpr uint64_t P1 = 11400714785074694791ULL;
    constexpr uint64_t P2 = 14029467366897019727ULL;
    acc += input * P2;
    acc = rotl64(acc, 31);
    acc *= P1;
    return acc;
}

inline uint64_t xxh64_merge_round(uint64_t acc, uint64_t val) noexcept {
    constexpr uint64_t P1 = 11400714785074694791ULL;
    constexpr uint64_t P4 = 9650029242287828579ULL;
    val = xxh64_round(0, val);
    acc ^= val;
    acc = acc * P1 + P4;
    return acc;
}

} /* namespace */

std::string base64url_encode(const uint8_t *data, size_t len) {
    if (data == nullptr || len == 0u) return {};
    std::string out;
    out.reserve(((len + 2u) / 3u) * 4u);
    size_t i = 0;
    while (i + 3u <= len) {
        uint32_t v = (static_cast<uint32_t>(data[i]) << 16u)
                   | (static_cast<uint32_t>(data[i + 1u]) << 8u)
                   | static_cast<uint32_t>(data[i + 2u]);
        out.push_back(B64URL_ALPHABET[(v >> 18u) & 0x3Fu]);
        out.push_back(B64URL_ALPHABET[(v >> 12u) & 0x3Fu]);
        out.push_back(B64URL_ALPHABET[(v >> 6u) & 0x3Fu]);
        out.push_back(B64URL_ALPHABET[v & 0x3Fu]);
        i += 3u;
    }
    size_t rem = len - i;
    if (rem == 1u) {
        uint32_t v = static_cast<uint32_t>(data[i]) << 16u;
        out.push_back(B64URL_ALPHABET[(v >> 18u) & 0x3Fu]);
        out.push_back(B64URL_ALPHABET[(v >> 12u) & 0x3Fu]);
    } else if (rem == 2u) {
        uint32_t v = (static_cast<uint32_t>(data[i]) << 16u)
                   | (static_cast<uint32_t>(data[i + 1u]) << 8u);
        out.push_back(B64URL_ALPHABET[(v >> 18u) & 0x3Fu]);
        out.push_back(B64URL_ALPHABET[(v >> 12u) & 0x3Fu]);
        out.push_back(B64URL_ALPHABET[(v >> 6u) & 0x3Fu]);
    }
    return out;
}

std::optional<std::vector<uint8_t>> base64url_decode(const std::string &encoded) {
    std::vector<uint8_t> out;
    out.reserve((encoded.size() * 3u) / 4u + 1u);
    uint32_t buf = 0;
    int bits = 0;
    for (char c : encoded) {
        if (c == '=' || std::isspace(static_cast<unsigned char>(c))) continue;
        int v = b64url_val(c);
        if (v < 0) return std::nullopt;
        buf = (buf << 6u) | static_cast<uint32_t>(v);
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            out.push_back(static_cast<uint8_t>((buf >> bits) & 0xFFu));
        }
    }
    return out;
}

std::optional<std::string> jwt_extract_payload_json(const std::string &jwt) {
    size_t dot1 = jwt.find('.');
    if (dot1 == std::string::npos) return std::nullopt;
    size_t dot2 = jwt.find('.', dot1 + 1u);
    if (dot2 == std::string::npos) return std::nullopt;
    auto decoded = base64url_decode(jwt.substr(dot1 + 1u, dot2 - (dot1 + 1u)));
    if (!decoded.has_value()) return std::nullopt;
    return std::string(decoded->begin(), decoded->end());
}

uint32_t parse_marrow_proto_from_client_jwt(const std::string &jwt_or_json) {
    std::string json;
    if (!jwt_or_json.empty() && jwt_or_json.front() == '{') {
        json = jwt_or_json;
    } else {
        auto extracted = jwt_extract_payload_json(jwt_or_json);
        if (!extracted.has_value()) return 0u;
        json = std::move(*extracted);
    }

    const std::string needle = "\"MarrowProto\"";
    size_t pos = json.find(needle);
    while (pos != std::string::npos) {
        size_t i = pos + needle.size();
        while (i < json.size() && std::isspace(static_cast<unsigned char>(json[i]))) ++i;
        if (i < json.size() && json[i] == ':') {
            ++i;
            while (i < json.size() && std::isspace(static_cast<unsigned char>(json[i]))) ++i;
            if (i < json.size() && std::isdigit(static_cast<unsigned char>(json[i]))) {
                uint32_t val = 0;
                while (i < json.size() && std::isdigit(static_cast<unsigned char>(json[i]))) {
                    val = val * 10u + static_cast<uint32_t>(json[i] - '0');
                    ++i;
                }
                return val;
            }
        }
        pos = json.find(needle, pos + needle.size());
    }
    return 0u;
}

std::string inject_marrow_proto_into_client_json(const std::string &client_json,
                                                 uint32_t proto_version) {
    size_t end = client_json.rfind('}');
    size_t start = client_json.find('{');
    if (start == std::string::npos || end == std::string::npos || end <= start) {
        return {};
    }
    /* Check if object already has at least one field. */
    bool has_fields = false;
    for (size_t i = start + 1u; i < end; ++i) {
        if (!std::isspace(static_cast<unsigned char>(client_json[i]))) {
            has_fields = true;
            break;
        }
    }
    std::string out = client_json.substr(0, end);
    if (has_fields) out += ",";
    out += "\"MarrowProto\":" + std::to_string(proto_version);
    out += client_json.substr(end);
    return out;
}

std::string build_client_jwt(const std::string &header_json,
                             const std::string &payload_json,
                             const std::string &sig_b64url) {
    std::string h = base64url_encode(reinterpret_cast<const uint8_t *>(header_json.data()), header_json.size());
    std::string p = base64url_encode(reinterpret_cast<const uint8_t *>(payload_json.data()), payload_json.size());
    return h + "." + p + "." + sig_b64url;
}

std::vector<uint8_t> encode_custom_packet_frame(uint64_t channel_hash,
                                                const uint8_t *payload,
                                                size_t len,
                                                uint16_t flags) {
    if (len > MRWP_MAX_PAYLOAD) return {};
    std::vector<uint8_t> out(MRWP_HEADER_BYTES + len, 0u);
    marrow_store_u32_le(out.data() + 0u, MRWP_MAGIC);
    marrow_store_u16_le(out.data() + 4u, static_cast<uint16_t>(MARROW_BEDROCK_PROTO_VERSION));
    marrow_store_u16_le(out.data() + 6u, flags);
    marrow_store_u64_le(out.data() + 8u, channel_hash);
    marrow_store_u32_le(out.data() + 16u, static_cast<uint32_t>(len));
    if (payload != nullptr && len > 0u) {
        std::memcpy(out.data() + MRWP_HEADER_BYTES, payload, len);
    }
    return out;
}

std::optional<CustomPacketFrame> decode_custom_packet_frame(const uint8_t *data, size_t len) {
    if (data == nullptr || len < MRWP_HEADER_BYTES) return std::nullopt;
    if (marrow_load_u32_le(data + 0u) != MRWP_MAGIC) return std::nullopt;
    uint16_t ver = marrow_load_u16_le(data + 4u);
    if (ver != MARROW_BEDROCK_PROTO_VERSION) return std::nullopt;
    uint16_t flags = marrow_load_u16_le(data + 6u);
    uint64_t ch = marrow_load_u64_le(data + 8u);
    uint32_t plen = marrow_load_u32_le(data + 16u);
    if (plen > MRWP_MAX_PAYLOAD || MRWP_HEADER_BYTES + plen > len) return std::nullopt;

    CustomPacketFrame f{};
    f.version = ver;
    f.flags = flags;
    f.channel_hash = ch;
    f.payload.assign(data + MRWP_HEADER_BYTES, data + MRWP_HEADER_BYTES + plen);
    return f;
}

uint64_t marrow_xxh64(const void *data, size_t len, uint64_t seed) noexcept {
    constexpr uint64_t P1 = 11400714785074694791ULL;
    constexpr uint64_t P2 = 14029467366897019727ULL;
    constexpr uint64_t P3 = 1609587929392839161ULL;
    constexpr uint64_t P4 = 9650029242287828579ULL;
    constexpr uint64_t P5 = 2870177450012600261ULL;

    const auto *p = static_cast<const uint8_t *>(data);
    const uint8_t *end = p + len;
    uint64_t h64 = 0;

    if (len >= 32u) {
        const uint8_t *limit = end - 32u;
        uint64_t v1 = seed + P1 + P2;
        uint64_t v2 = seed + P2;
        uint64_t v3 = seed + 0ULL;
        uint64_t v4 = seed - P1;
        do {
            v1 = xxh64_round(v1, marrow_load_u64_le(p));      p += 8u;
            v2 = xxh64_round(v2, marrow_load_u64_le(p));      p += 8u;
            v3 = xxh64_round(v3, marrow_load_u64_le(p));      p += 8u;
            v4 = xxh64_round(v4, marrow_load_u64_le(p));      p += 8u;
        } while (p <= limit);
        h64 = rotl64(v1, 1) + rotl64(v2, 7) + rotl64(v3, 12) + rotl64(v4, 18);
        h64 = xxh64_merge_round(h64, v1);
        h64 = xxh64_merge_round(h64, v2);
        h64 = xxh64_merge_round(h64, v3);
        h64 = xxh64_merge_round(h64, v4);
    } else {
        h64 = seed + P5;
    }

    h64 += static_cast<uint64_t>(len);

    while (p + 8u <= end) {
        uint64_t k1 = xxh64_round(0, marrow_load_u64_le(p));
        h64 ^= k1;
        h64 = rotl64(h64, 27) * P1 + P4;
        p += 8u;
    }
    if (p + 4u <= end) {
        h64 ^= static_cast<uint64_t>(marrow_load_u32_le(p)) * P1;
        h64 = rotl64(h64, 23) * P2 + P3;
        p += 4u;
    }
    while (p < end) {
        h64 ^= static_cast<uint64_t>(*p++) * P5;
        h64 = rotl64(h64, 11) * P1;
    }

    h64 ^= h64 >> 33u;
    h64 *= P2;
    h64 ^= h64 >> 29u;
    h64 *= P3;
    h64 ^= h64 >> 32u;
    return h64;
}

uint64_t marrow_id_hash(const std::string &id) noexcept {
    return marrow_xxh64(id.data(), id.size(), 0ULL);
}

} /* namespace marrow::bedrock */
