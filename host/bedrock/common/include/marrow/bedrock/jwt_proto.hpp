/* Bedrock LoginPacket clientData JWT ("MarrowProto": 1) negotiation & vanilla-safe
 * custom packet framing (MIT, zero third-party deps).
 *
 * Strictly enforces the vanilla-safety invariant:
 * - Vanilla Bedrock clients do NOT include "MarrowProto": 1 in LoginPacket clientData JWT.
 * - Custom binary packets (packet ID 0x2FF) are ONLY sent to peers that explicitly
 *   advertised MarrowProto >= 1; vanilla peers receive ZERO custom packets.
 */

#ifndef MARROW_BEDROCK_JWT_PROTO_HPP
#define MARROW_BEDROCK_JWT_PROTO_HPP

#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace marrow::bedrock {

/* Unused 10-bit Bedrock MinecraftPacketIds slot reserved for Marrow custom framing. */
inline constexpr uint16_t BEDROCK_MARROW_CUSTOM_PACKET_ID = 0x2FFu;
inline constexpr uint32_t MARROW_BEDROCK_PROTO_VERSION    = 1u;

/* Binary custom packet envelope carried inside packet ID 0x2FF (LE):
 *   magic: u32 ("MRWP" = 0x5057524D)
 *   version: u16 (1)
 *   flags: u16
 *   channel_hash: u64 (xxh64 of "ns:path")
 *   payload_len: u32
 *   payload[payload_len]
 */
inline constexpr uint32_t MRWP_MAGIC        = 0x5057524Du;
inline constexpr size_t   MRWP_HEADER_BYTES = 20u;
inline constexpr size_t   MRWP_MAX_PAYLOAD  = 1024u * 1024u;

struct CustomPacketFrame {
    uint16_t version = MARROW_BEDROCK_PROTO_VERSION;
    uint16_t flags = 0;
    uint64_t channel_hash = 0;
    std::vector<uint8_t> payload;
};

/* RFC 4648 Base64URL encode/decode without padding (used by Bedrock JWTs). */
std::string base64url_encode(const uint8_t *data, size_t len);
std::optional<std::vector<uint8_t>> base64url_decode(const std::string &encoded);

/* Extracts the decoded JSON payload string from a 3-segment JWT ("hdr.payload.sig"). */
std::optional<std::string> jwt_extract_payload_json(const std::string &jwt);

/* Inspects a Bedrock LoginPacket clientData JWT (or raw payload JSON) and returns the
 * advertised MarrowProto integer version (0 if absent, invalid, or vanilla client). */
uint32_t parse_marrow_proto_from_client_jwt(const std::string &jwt_or_json);

/* Injects `"MarrowProto": <version>` into a clientData JSON object string (used by GDK client).
 * Returns empty string if input is not a valid JSON object. */
std::string inject_marrow_proto_into_client_json(const std::string &client_json,
                                                 uint32_t proto_version = MARROW_BEDROCK_PROTO_VERSION);

/* Builds an unsigned/placeholder-signed 3-segment JWT carrying `payload_json` (for client/tests). */
std::string build_client_jwt(const std::string &header_json,
                             const std::string &payload_json,
                             const std::string &sig_b64url = "bWFycm93");

/* Encodes/decodes a Marrow custom binary packet frame for packet ID 0x2FF. */
std::vector<uint8_t> encode_custom_packet_frame(uint64_t channel_hash,
                                                const uint8_t *payload,
                                                size_t len,
                                                uint16_t flags = 0);
std::optional<CustomPacketFrame> decode_custom_packet_frame(const uint8_t *data, size_t len);

/* Canonical xxh64(str, 0) matching Marrow wire / HostCore Xxh64. */
uint64_t marrow_xxh64(const void *data, size_t len, uint64_t seed = 0) noexcept;
uint64_t marrow_id_hash(const std::string &id) noexcept;

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_JWT_PROTO_HPP */
