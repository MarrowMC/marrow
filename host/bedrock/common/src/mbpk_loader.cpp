#include "marrow/bedrock/mbpk_loader.hpp"
#include "marrow/bedrock/jwt_proto.hpp"

#include <cstring>
#include <filesystem>
#include <fstream>

namespace marrow::bedrock {

namespace {

inline uint64_t make_mbct_key(MbctKind kind, uint64_t hash) noexcept {
    return (static_cast<uint64_t>(static_cast<uint8_t>(kind)) << 56u) ^ (hash & 0x00FFFFFFFFFFFFFFULL);
}

bool is_safe_rel_path(const std::string &rel) noexcept {
    if (rel.empty()) return false;
    if (rel.front() == '/' || rel.front() == '\\') return false;
    if (rel.find(':') != std::string::npos) return false;
    size_t i = 0;
    while (i < rel.size()) {
        size_t slash = rel.find_first_of("/\\", i);
        size_t end = (slash == std::string::npos) ? rel.size() : slash;
        size_t seg_len = end - i;
        if (seg_len == 2u && rel[i] == '.' && rel[i + 1u] == '.') {
            return false;
        }
        if (slash == std::string::npos) break;
        i = slash + 1u;
    }
    return true;
}

} /* namespace */

std::string MbctLookup::to_bedrock(MbctKind kind, const std::string &canonical_id) const {
    uint64_t key = make_mbct_key(kind, marrow_id_hash(canonical_id));
    auto it = canonical_to_idx.find(key);
    if (it != canonical_to_idx.end() && entries[it->second].canonical_id == canonical_id) {
        return entries[it->second].bedrock_id;
    }
    for (const auto &e : entries) {
        if (e.kind == kind && e.canonical_id == canonical_id) return e.bedrock_id;
    }
    return canonical_id;
}

std::string MbctLookup::to_canonical(MbctKind kind, const std::string &bedrock_id) const {
    uint64_t key = make_mbct_key(kind, marrow_id_hash(bedrock_id));
    auto it = bedrock_to_idx.find(key);
    if (it != bedrock_to_idx.end() && entries[it->second].bedrock_id == bedrock_id) {
        return entries[it->second].canonical_id;
    }
    for (const auto &e : entries) {
        if (e.kind == kind && e.bedrock_id == bedrock_id) return e.canonical_id;
    }
    return bedrock_id;
}

bool decode_mbpk_v1(const uint8_t *raw, size_t len, VirtualPackMount &out, std::string &err_out) {
    out = VirtualPackMount{};
    if (raw == nullptr || len < MBPK_HEADER_BYTES) {
        err_out = "MBPK buffer truncated (< 32 bytes)";
        return false;
    }
    uint32_t magic = marrow_load_u32_le(raw + 0u);
    uint32_t ver   = marrow_load_u32_le(raw + 4u);
    if (magic != FOURCC_MBPK || ver != MBPK_VERSION) {
        err_out = "Invalid MBPK magic or version";
        return false;
    }
    uint64_t bp_cnt      = marrow_load_u32_le(raw + 8u);
    uint64_t rp_cnt      = marrow_load_u32_le(raw + 12u);
    uint64_t bp_uuid_off = marrow_load_u32_le(raw + 16u);
    uint64_t rp_uuid_off = marrow_load_u32_le(raw + 20u);
    uint64_t total_decl  = marrow_load_u32_le(raw + 24u);

    if (total_decl > len || total_decl < MBPK_HEADER_BYTES) {
        err_out = "MBPK declared total_bytes out of bounds";
        return false;
    }
    uint64_t total_files = bp_cnt + rp_cnt;
    uint64_t pool_off = MBPK_HEADER_BYTES + total_files * MBPK_ENTRY_BYTES;
    if (pool_off > total_decl) {
        err_out = "MBPK directory exceeds total_bytes";
        return false;
    }
    uint64_t pool_len = total_decl - pool_off;
    if (bp_uuid_off + 36u > pool_len || rp_uuid_off + 36u > pool_len) {
        err_out = "MBPK UUID offsets out of bounds";
        return false;
    }
    out.bp_uuid.assign(reinterpret_cast<const char *>(raw + pool_off + bp_uuid_off), 36u);
    out.rp_uuid.assign(reinterpret_cast<const char *>(raw + pool_off + rp_uuid_off), 36u);
    out.bp_files.reserve(static_cast<size_t>(bp_cnt));
    out.rp_files.reserve(static_cast<size_t>(rp_cnt));

    for (uint64_t i = 0; i < total_files; ++i) {
        size_t at = static_cast<size_t>(MBPK_HEADER_BYTES + i * MBPK_ENTRY_BYTES);
        uint32_t kind  = marrow_load_u32_le(raw + at + 0u);
        uint64_t p_off = marrow_load_u32_le(raw + at + 4u);
        uint64_t p_len = marrow_load_u32_le(raw + at + 8u);
        uint64_t d_off = marrow_load_u32_le(raw + at + 12u);
        uint64_t d_len = marrow_load_u32_le(raw + at + 16u);
        if (p_off > pool_len || p_len > pool_len - p_off ||
            d_off > pool_len || d_len > pool_len - d_off) {
            err_out = "MBPK entry path/data out of pool bounds";
            return false;
        }
        std::string rel(reinterpret_cast<const char *>(raw + pool_off + p_off), static_cast<size_t>(p_len));
        if (!is_safe_rel_path(rel)) {
            err_out = "MBPK entry contains unsafe relative path: " + rel;
            return false;
        }
        VirtualPackEntry entry{};
        entry.rel_path = std::move(rel);
        entry.bytes.assign(raw + pool_off + d_off, raw + pool_off + d_off + d_len);
        if (kind == MBPK_KIND_BP) {
            out.bp_files.push_back(std::move(entry));
        } else if (kind == MBPK_KIND_RP) {
            out.rp_files.push_back(std::move(entry));
        } else {
            err_out = "Unknown MBPK entry kind";
            return false;
        }
    }
    return true;
}

bool decode_mbct_v1(const uint8_t *raw, size_t len, MbctLookup &out, std::string &err_out) {
    out = MbctLookup{};
    if (raw == nullptr || len < MBCT_HEADER_BYTES) {
        err_out = "MBCT buffer truncated (< 16 bytes)";
        return false;
    }
    uint32_t magic = marrow_load_u32_le(raw + 0u);
    uint32_t ver   = marrow_load_u32_le(raw + 4u);
    if (magic != FOURCC_MBCT || ver != MBCT_VERSION) {
        err_out = "Invalid MBCT magic or version";
        return false;
    }
    uint64_t count    = marrow_load_u32_le(raw + 8u);
    uint64_t pool_len = marrow_load_u32_le(raw + 12u);
    uint64_t pool_off = MBCT_HEADER_BYTES + count * MBCT_RECORD_BYTES;
    if (pool_off > len || pool_len > len - pool_off) {
        err_out = "MBCT table out of bounds";
        return false;
    }

    out.entries.reserve(static_cast<size_t>(count));
    for (uint64_t i = 0; i < count; ++i) {
        size_t at = static_cast<size_t>(MBCT_HEADER_BYTES + i * MBCT_RECORD_BYTES);
        uint64_t can_hash = marrow_load_u64_le(raw + at + 0u);
        uint64_t bed_hash = marrow_load_u64_le(raw + at + 8u);
        uint64_t can_off  = marrow_load_u32_le(raw + at + 16u);
        uint64_t can_len  = marrow_load_u16_le(raw + at + 20u);
        uint64_t bed_len  = marrow_load_u16_le(raw + at + 22u);
        uint64_t bed_off  = marrow_load_u32_le(raw + at + 24u);
        uint8_t  kind_tag = raw[at + 28u];
        if (kind_tag > 4u) {
            err_out = "Invalid MBCT IdKind tag";
            return false;
        }
        if (can_off > pool_len || can_len > pool_len - can_off ||
            bed_off > pool_len || bed_len > pool_len - bed_off) {
            err_out = "MBCT string slice out of pool bounds";
            return false;
        }
        MbctEntry e{};
        e.kind = static_cast<MbctKind>(kind_tag);
        e.canonical_hash = can_hash;
        e.bedrock_hash = bed_hash;
        e.canonical_id.assign(reinterpret_cast<const char *>(raw + pool_off + can_off), static_cast<size_t>(can_len));
        e.bedrock_id.assign(reinterpret_cast<const char *>(raw + pool_off + bed_off), static_cast<size_t>(bed_len));
        size_t idx = out.entries.size();
        out.canonical_to_idx[make_mbct_key(e.kind, can_hash)] = idx;
        out.bedrock_to_idx[make_mbct_key(e.kind, bed_hash)] = idx;
        out.entries.push_back(std::move(e));
    }
    return true;
}

bool extract_bedrock_tables_from_clot(
    const uint8_t *clot_bytes,
    size_t clot_len,
    MarrowMmetMeta *out_mmet,
    VirtualPackMount *out_mbpk,
    MbctLookup *out_mbct,
    std::string &err_out
) {
    if (clot_bytes == nullptr || !marrow_clot_verify_header(clot_bytes, clot_len)) {
        err_out = "Invalid .clot header";
        return false;
    }

    if (out_mmet != nullptr) {
        const uint8_t *mmet_ptr = nullptr;
        size_t mmet_len = 0;
        if (!marrow_clot_find_bin_subtable(clot_bytes, clot_len, MARROW_FOURCC_MMET, &mmet_ptr, &mmet_len) ||
            !marrow_mmet_decode(mmet_ptr, mmet_len, out_mmet)) {
            err_out = "Failed to decode MMET subtable from .clot";
            return false;
        }
    }

    if (out_mbpk != nullptr) {
        const uint8_t *mbpk_ptr = nullptr;
        size_t mbpk_len = 0;
        if (marrow_clot_find_bin_subtable(clot_bytes, clot_len, FOURCC_MBPK, &mbpk_ptr, &mbpk_len)) {
            if (!decode_mbpk_v1(mbpk_ptr, mbpk_len, *out_mbpk, err_out)) {
                return false;
            }
        } else {
            *out_mbpk = VirtualPackMount{};
        }
    }

    if (out_mbct != nullptr) {
        const uint8_t *mbct_ptr = nullptr;
        size_t mbct_len = 0;
        if (marrow_clot_find_bin_subtable(clot_bytes, clot_len, FOURCC_MBCT, &mbct_ptr, &mbct_len)) {
            if (!decode_mbct_v1(mbct_ptr, mbct_len, *out_mbct, err_out)) {
                return false;
            }
        } else {
            *out_mbct = MbctLookup{};
        }
    }

    return true;
}

bool load_bedrock_tables_from_clot_file(
    const std::string &clot_path,
    MarrowMmetMeta *out_mmet,
    VirtualPackMount *out_mbpk,
    MbctLookup *out_mbct,
    std::string &err_out
) {
    std::ifstream ifs(clot_path, std::ios::binary | std::ios::ate);
    if (!ifs) {
        err_out = "Failed to open .clot file: " + clot_path;
        return false;
    }
    std::streamsize sz = ifs.tellg();
    if (sz <= 0) {
        err_out = ".clot file is empty: " + clot_path;
        return false;
    }
    ifs.seekg(0, std::ios::beg);
    std::vector<uint8_t> raw(static_cast<size_t>(sz));
    if (!ifs.read(reinterpret_cast<char *>(raw.data()), sz)) {
        err_out = "Failed to read .clot file: " + clot_path;
        return false;
    }
    return extract_bedrock_tables_from_clot(raw.data(), raw.size(), out_mmet, out_mbpk, out_mbct, err_out);
}

bool materialize_virtual_packs_to_dir(
    const VirtualPackMount &mount,
    const std::string &staging_root,
    std::string &out_bp_dir,
    std::string &out_rp_dir,
    std::string &err_out
) {
    namespace fs = std::filesystem;
    if (mount.bp_uuid.empty() || mount.rp_uuid.empty()) {
        err_out = "VirtualPackMount missing bp_uuid or rp_uuid";
        return false;
    }
    if (!is_safe_rel_path(mount.bp_uuid) || !is_safe_rel_path(mount.rp_uuid)) {
        err_out = "VirtualPackMount UUID contains invalid path characters";
        return false;
    }

    std::error_code ec;
    fs::path root(staging_root);
    fs::path bp_root = root / "behavior_packs" / ("marrow_" + mount.bp_uuid);
    fs::path rp_root = root / "resource_packs" / ("marrow_" + mount.rp_uuid);

    auto write_tree = [&](const fs::path &dir, const std::vector<VirtualPackEntry> &files) -> bool {
        fs::remove_all(dir, ec);
        ec.clear();
        fs::create_directories(dir, ec);
        if (ec) {
            err_out = "Failed to create pack directory: " + dir.string() + " (" + ec.message() + ")";
            return false;
        }
        for (const auto &f : files) {
            if (!is_safe_rel_path(f.rel_path)) {
                err_out = "Refusing unsafe virtual pack file path: " + f.rel_path;
                return false;
            }
            fs::path target = dir / fs::path(f.rel_path);
            fs::create_directories(target.parent_path(), ec);
            if (ec) {
                err_out = "Failed to create parent dir for " + target.string();
                return false;
            }
            std::ofstream ofs(target, std::ios::binary | std::ios::trunc);
            if (!ofs) {
                err_out = "Failed to open virtual pack output file: " + target.string();
                return false;
            }
            if (!f.bytes.empty()) {
                ofs.write(reinterpret_cast<const char *>(f.bytes.data()),
                          static_cast<std::streamsize>(f.bytes.size()));
            }
            if (!ofs.good()) {
                err_out = "Failed writing virtual pack file: " + target.string();
                return false;
            }
        }
        return true;
    };

    if (!write_tree(bp_root, mount.bp_files)) return false;
    if (!write_tree(rp_root, mount.rp_files)) return false;

    out_bp_dir = bp_root.string();
    out_rp_dir = rp_root.string();
    return true;
}

} /* namespace marrow::bedrock */
