/* Standalone MIT Bedrock Edition Signature-Drift Auditor (`marrow_sig_audit`).
 *
 * Scans a Windows PE64 (`bedrock_server.exe`, `Minecraft.Windows.exe`) or Linux ELF64
 * (`bedrock_server`) binary against `bedrock_sigs.toml` for a given `<platform>` and
 * `<version>` key and reports exact match uniqueness (`unique=1`, `missing`, `ambiguous`),
 * RVA, and file offset. Exits 0 iff every matching pattern has hits == 1, else exits 1.
 *
 * Usage:
 *   marrow_sig_audit --sigs <bedrock_sigs.toml> --binary <path> --platform <win_bds|win_gdk|linux_bds> --version <26_71> [--json]
 */

#include "marrow/bedrock/sig_scanner.hpp"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

namespace {

struct ExecRegion {
    uint64_t file_offset = 0;
    uint64_t size = 0;
    uint64_t rva_or_vaddr = 0;
};

inline uint16_t rd_u16(const uint8_t *p) noexcept {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8u);
}

inline uint32_t rd_u32(const uint8_t *p) noexcept {
    return static_cast<uint32_t>(p[0])
         | (static_cast<uint32_t>(p[1]) << 8u)
         | (static_cast<uint32_t>(p[2]) << 16u)
         | (static_cast<uint32_t>(p[3]) << 24u);
}

inline uint64_t rd_u64(const uint8_t *p) noexcept {
    return static_cast<uint64_t>(rd_u32(p)) | (static_cast<uint64_t>(rd_u32(p + 4u)) << 32u);
}

bool extract_exec_regions(const std::vector<uint8_t> &raw, std::vector<ExecRegion> &out, std::string &fmt_out) {
    out.clear();
    if (raw.size() < 64u) return false;

    /* Windows PE64 ("MZ" -> "PE\0\0") */
    if (raw[0] == 'M' && raw[1] == 'Z') {
        uint32_t pe_off = rd_u32(raw.data() + 0x3Cu);
        if (pe_off + 24u <= raw.size() &&
            raw[pe_off] == 'P' && raw[pe_off + 1u] == 'E' &&
            raw[pe_off + 2u] == 0 && raw[pe_off + 3u] == 0) {
            uint16_t num_secs = rd_u16(raw.data() + pe_off + 6u);
            uint16_t opt_size = rd_u16(raw.data() + pe_off + 20u);
            size_t sec_tbl = static_cast<size_t>(pe_off) + 24u + opt_size;
            for (uint16_t i = 0; i < num_secs; ++i) {
                size_t at = sec_tbl + static_cast<size_t>(i) * 40u;
                if (at + 40u > raw.size()) break;
                uint32_t va = rd_u32(raw.data() + at + 12u);
                uint32_t raw_sz = rd_u32(raw.data() + at + 16u);
                uint32_t raw_off = rd_u32(raw.data() + at + 20u);
                uint32_t chars = rd_u32(raw.data() + at + 36u);
                constexpr uint32_t IMAGE_SCN_MEM_EXECUTE = 0x20000000u;
                if ((chars & IMAGE_SCN_MEM_EXECUTE) != 0u && raw_sz > 0u &&
                    static_cast<size_t>(raw_off) + raw_sz <= raw.size()) {
                    out.push_back(ExecRegion{raw_off, raw_sz, va});
                }
            }
            fmt_out = "PE64";
            return !out.empty();
        }
    }

    /* Linux ELF64 ("\x7FELF", class=2, little-endian=1) */
    if (raw[0] == 0x7Fu && raw[1] == 'E' && raw[2] == 'L' && raw[3] == 'F' &&
        raw[4] == 2u && raw[5] == 1u) {
        uint64_t phoff = rd_u64(raw.data() + 32u);
        uint16_t phentsz = rd_u16(raw.data() + 54u);
        uint16_t phnum = rd_u16(raw.data() + 56u);
        for (uint16_t i = 0; i < phnum; ++i) {
            uint64_t at = phoff + static_cast<uint64_t>(i) * phentsz;
            if (at + 56u > raw.size()) break;
            uint32_t p_type = rd_u32(raw.data() + at + 0u);
            uint32_t p_flags = rd_u32(raw.data() + at + 4u);
            uint64_t p_offset = rd_u64(raw.data() + at + 8u);
            uint64_t p_vaddr = rd_u64(raw.data() + at + 16u);
            uint64_t p_filesz = rd_u64(raw.data() + at + 32u);
            if (p_type == 1u /* PT_LOAD */ && (p_flags & 1u /* PF_X */) != 0u &&
                p_filesz > 0u && p_offset + p_filesz <= raw.size()) {
                out.push_back(ExecRegion{p_offset, p_filesz, p_vaddr});
            }
        }
        fmt_out = "ELF64";
        return !out.empty();
    }

    /* Raw binary fallback */
    out.push_back(ExecRegion{0u, raw.size(), 0u});
    fmt_out = "RAW";
    return true;
}

std::string json_escape(const std::string &s) {
    std::string o;
    o.reserve(s.size() + 4u);
    for (char c : s) {
        if (c == '\\') o += "\\\\";
        else if (c == '"') o += "\\\"";
        else o.push_back(c);
    }
    return o;
}

} /* namespace */

int main(int argc, char **argv) {
    std::string sigs_path;
    std::string bin_path;
    std::string platform;
    std::string version;
    bool as_json = false;

    for (int i = 1; i < argc; ++i) {
        std::string a = argv[i];
        if (a == "--sigs" && i + 1 < argc) sigs_path = argv[++i];
        else if (a == "--binary" && i + 1 < argc) bin_path = argv[++i];
        else if (a == "--platform" && i + 1 < argc) platform = argv[++i];
        else if (a == "--version" && i + 1 < argc) version = argv[++i];
        else if (a == "--json") as_json = true;
        else if (a == "-h" || a == "--help") {
            std::printf("usage: marrow_sig_audit --sigs <toml> --binary <exe|elf> --platform <win_bds|win_gdk|linux_bds> --version <26_71> [--json]\n");
            return 0;
        }
    }

    if (sigs_path.empty() || bin_path.empty() || platform.empty() || version.empty()) {
        std::fprintf(stderr, "error: --sigs, --binary, --platform, and --version are all required\n");
        return 2;
    }

    marrow::bedrock::SigTable table;
    std::string err;
    if (!marrow::bedrock::load_sigs_toml_file(sigs_path, table, err)) {
        std::fprintf(stderr, "error: failed to load sigs: %s\n", err.c_str());
        return 2;
    }

    std::ifstream ifs(bin_path, std::ios::binary | std::ios::ate);
    if (!ifs) {
        std::fprintf(stderr, "error: cannot open binary: %s\n", bin_path.c_str());
        return 2;
    }
    std::streamsize sz = ifs.tellg();
    ifs.seekg(0, std::ios::beg);
    std::vector<uint8_t> raw(static_cast<size_t>(sz));
    if (sz > 0 && !ifs.read(reinterpret_cast<char *>(raw.data()), sz)) {
        std::fprintf(stderr, "error: failed reading binary: %s\n", bin_path.c_str());
        return 2;
    }

    std::vector<ExecRegion> regions;
    std::string bin_fmt;
    if (!extract_exec_regions(raw, regions, bin_fmt)) {
        std::fprintf(stderr, "error: no executable sections found in %s\n", bin_path.c_str());
        return 2;
    }

    const std::string prefix = platform + "." + version + ".";
    std::vector<std::string> keys;
    for (const auto &kv : table.entries) {
        if (kv.first.rfind(prefix, 0) == 0) {
            keys.push_back(kv.first);
        }
    }
    std::sort(keys.begin(), keys.end());
    if (keys.empty()) {
        std::fprintf(stderr, "error: no signature entries match prefix '%s'\n", prefix.c_str());
        return 2;
    }

    struct AuditRow {
        std::string hook_id;
        size_t      hits = 0;
        uint64_t    first_rva = 0;
        uint64_t    first_file_off = 0;
        bool        pattern_valid = false;
    };
    std::vector<AuditRow> rows;
    size_t unique_ok = 0;
    size_t missing = 0;
    size_t ambiguous = 0;

    for (const auto &k : keys) {
        const auto &entry = table.entries.at(k);
        AuditRow row{};
        row.hook_id = k.substr(prefix.size());
        auto pat = marrow::bedrock::compile_ida_pattern(entry.pattern);
        if (pat.has_value() && pat->valid()) {
            row.pattern_valid = true;
            for (const auto &reg : regions) {
                auto matches = marrow::bedrock::scan_bytes_all(
                    raw.data() + reg.file_offset, static_cast<size_t>(reg.size), *pat
                );
                for (size_t off : matches) {
                    if (row.hits == 0) {
                        row.first_file_off = reg.file_offset + off;
                        row.first_rva = reg.rva_or_vaddr + off;
                    }
                    ++row.hits;
                }
            }
        }
        if (row.hits == 1u) ++unique_ok;
        else if (row.hits == 0u) ++missing;
        else ++ambiguous;
        rows.push_back(std::move(row));
    }

    if (as_json) {
        std::cout << "{\"ok\":" << ((missing == 0u && ambiguous == 0u) ? "true" : "false")
                  << ",\"format\":\"" << bin_fmt << "\""
                  << ",\"platform\":\"" << json_escape(platform) << "\""
                  << ",\"version\":\"" << json_escape(version) << "\""
                  << ",\"total\":" << rows.size()
                  << ",\"unique\":" << unique_ok
                  << ",\"missing\":" << missing
                  << ",\"ambiguous\":" << ambiguous
                  << ",\"entries\":[";
        for (size_t i = 0; i < rows.size(); ++i) {
            if (i > 0u) std::cout << ",";
            const auto &r = rows[i];
            std::cout << "{\"id\":\"" << json_escape(r.hook_id) << "\""
                      << ",\"hits\":" << r.hits
                      << ",\"rva\":" << r.first_rva
                      << ",\"file_offset\":" << r.first_file_off
                      << ",\"status\":\"" << (r.hits == 1u ? "ok" : (r.hits == 0u ? "missing" : "ambiguous"))
                      << "\"}";
        }
        std::cout << "]}\n";
    } else {
        std::printf("marrow_sig_audit [%s %s.%s] binary=%s (%zu B, %zu exec sections)\n",
                    bin_fmt.c_str(), platform.c_str(), version.c_str(),
                    bin_path.c_str(), raw.size(), regions.size());
        for (const auto &r : rows) {
            const char *st = (r.hits == 1u) ? "OK       " : (r.hits == 0u ? "MISSING  " : "AMBIGUOUS");
            std::printf("  [%s] %-34s hits=%-3zu rva=0x%08llX file_off=0x%08llX\n",
                        st, r.hook_id.c_str(), r.hits,
                        static_cast<unsigned long long>(r.first_rva),
                        static_cast<unsigned long long>(r.first_file_off));
        }
        std::printf("summary: total=%zu unique=%zu missing=%zu ambiguous=%zu\n",
                    rows.size(), unique_ok, missing, ambiguous);
    }

    return (missing == 0u && ambiguous == 0u) ? 0 : 1;
}
