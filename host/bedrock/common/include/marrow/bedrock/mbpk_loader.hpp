/* Loader for FOURCC_MBPK (virtual Bedrock BP/RP archive) and FOURCC_MBCT (canonical <->
 * Bedrock ID table) embedded inside `.clot` SECT_BIN_TABLES by `marrow fuse --edition bedrock`.
 */

#ifndef MARROW_BEDROCK_MBPK_LOADER_HPP
#define MARROW_BEDROCK_MBPK_LOADER_HPP

#include "marrow/bedrock/bedrock_spi.hpp"
#include "marrow_host_core.h"

#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

inline constexpr uint32_t FOURCC_MBPK       = 0x4B50424Du;
inline constexpr uint32_t MBPK_VERSION      = 1u;
inline constexpr size_t   MBPK_HEADER_BYTES = 32u;
inline constexpr size_t   MBPK_ENTRY_BYTES  = 24u;
inline constexpr uint32_t MBPK_KIND_BP      = 0u;
inline constexpr uint32_t MBPK_KIND_RP      = 1u;

inline constexpr uint32_t FOURCC_MBCT       = 0x5443424Du;
inline constexpr uint32_t MBCT_VERSION      = 1u;
inline constexpr size_t   MBCT_HEADER_BYTES = 16u;
inline constexpr size_t   MBCT_RECORD_BYTES = 32u;

enum class MbctKind : uint8_t {
    Block  = 0,
    Item   = 1,
    Entity = 2,
    Biome  = 3,
    Sound  = 4,
};

struct MbctEntry {
    MbctKind kind = MbctKind::Block;
    uint64_t canonical_hash = 0;
    uint64_t bedrock_hash = 0;
    std::string canonical_id;
    std::string bedrock_id;
};

struct MbctLookup {
    std::vector<MbctEntry> entries;
    /* Key: (uint8_t(kind) << 56) ^ hash -> index into entries */
    std::unordered_map<uint64_t, size_t> canonical_to_idx;
    std::unordered_map<uint64_t, size_t> bedrock_to_idx;

    std::string to_bedrock(MbctKind kind, const std::string &canonical_id) const;
    std::string to_canonical(MbctKind kind, const std::string &bedrock_id) const;
};

/* Decodes a standalone MBPK v1 byte buffer into a VirtualPackMount. */
bool decode_mbpk_v1(const uint8_t *raw, size_t len, VirtualPackMount &out, std::string &err_out);

/* Decodes a standalone MBCT v1 byte buffer into an MbctLookup table. */
bool decode_mbct_v1(const uint8_t *raw, size_t len, MbctLookup &out, std::string &err_out);

/* Extracts MBPK and/or MBCT subtables directly from a loaded `.clot` byte image. */
bool extract_bedrock_tables_from_clot(
    const uint8_t *clot_bytes,
    size_t clot_len,
    MarrowMmetMeta *out_mmet,
    VirtualPackMount *out_mbpk,
    MbctLookup *out_mbct,
    std::string &err_out
);

/* Reads a `.clot` file from disk and extracts MMET, MBPK, and MBCT. */
bool load_bedrock_tables_from_clot_file(
    const std::string &clot_path,
    MarrowMmetMeta *out_mmet,
    VirtualPackMount *out_mbpk,
    MbctLookup *out_mbct,
    std::string &err_out
);

/* Stages a VirtualPackMount's BP and RP files into `<staging_root>/behavior_packs/<bp_uuid>`
 * and `<staging_root>/resource_packs/<rp_uuid>` cleanly (creating directories as needed). */
bool materialize_virtual_packs_to_dir(
    const VirtualPackMount &mount,
    const std::string &staging_root,
    std::string &out_bp_dir,
    std::string &out_rp_dir,
    std::string &err_out
);

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_MBPK_LOADER_HPP */
