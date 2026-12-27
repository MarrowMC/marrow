/* Standalone MIT IDA-style byte-pattern scanner and bedrock_sigs.toml loader.
 * Supports '?' / '??' wildcards, section-bounded scanning, RIP-relative resolution,
 * and symbol-first + pattern-fallback lookup across Windows PE and Linux ELF modules.
 */

#ifndef MARROW_BEDROCK_SIG_SCANNER_HPP
#define MARROW_BEDROCK_SIG_SCANNER_HPP

#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

struct CompiledPattern {
    std::vector<uint8_t> bytes;
    std::vector<uint8_t> mask; /* 0xFF = exact byte, 0x00 = wildcard */
    bool valid() const noexcept { return !bytes.empty() && bytes.size() == mask.size(); }
};

struct SigEntry {
    std::string id;
    std::string symbol;
    std::string pattern;
    int32_t     offset = 0;
    bool        rip_rel = false;
};

struct SigTable {
    uint32_t schema_version = 0;
    std::vector<std::string> supported_versions;
    /* Key: "<platform>.<version>.<hook_id>", e.g. "win_bds.26_71.level_tick" */
    std::unordered_map<std::string, SigEntry> entries;

    const SigEntry *find(const std::string &platform,
                         const std::string &version_key,
                         const std::string &hook_id) const noexcept;
};

/* Compiles an IDA-style signature like "48 89 5C 24 ? 57 48 83 EC 20". */
std::optional<CompiledPattern> compile_ida_pattern(const std::string &pattern);

/* Scans [base, base + size) for the first match of `pat`. Returns pointer or nullptr. */
const uint8_t *scan_bytes(const uint8_t *base, size_t size, const CompiledPattern &pat) noexcept;

/* Scans [base, base + size) and returns all matching offsets (useful for uniqueness audits). */
std::vector<size_t> scan_bytes_all(const uint8_t *base, size_t size, const CompiledPattern &pat);

/* Resolves an x86_64 32-bit RIP-relative displacement stored at `disp_addr` (next_ip = disp_addr + 4). */
uintptr_t resolve_rip_relative(uintptr_t disp_addr) noexcept;

/* Parses a `bedrock_sigs.toml` file (string contents or filesystem path). */
bool parse_sigs_toml(const std::string &toml_text, SigTable &out, std::string &err_out);
bool load_sigs_toml_file(const std::string &path, SigTable &out, std::string &err_out);

/* Resolves a SigEntry inside the current process module (symbol first, then .text sigscan). */
uintptr_t resolve_sig_in_current_module(const SigEntry &entry, const char *module_name = nullptr) noexcept;

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_SIG_SCANNER_HPP */
