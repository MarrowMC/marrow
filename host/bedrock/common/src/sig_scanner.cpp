#include "marrow/bedrock/sig_scanner.hpp"

#include <cctype>
#include <cstring>
#include <fstream>
#include <sstream>

#ifdef _WIN32
#include <windows.h>
#include <dbghelp.h>
#else
#include <dlfcn.h>
#include <link.h>
#endif

namespace marrow::bedrock {

namespace {

int hex_val(char c) noexcept {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return 10 + (c - 'a');
    if (c >= 'A' && c <= 'F') return 10 + (c - 'A');
    return -1;
}

std::string trim_copy(const std::string &s) {
    size_t a = 0;
    while (a < s.size() && std::isspace(static_cast<unsigned char>(s[a]))) {
        ++a;
    }
    size_t b = s.size();
    while (b > a && std::isspace(static_cast<unsigned char>(s[b - 1]))) {
        --b;
    }
    return s.substr(a, b - a);
}

std::string unquote_toml_string(const std::string &v) {
    if (v.size() >= 2 && v.front() == '"' && v.back() == '"') {
        std::string out;
        out.reserve(v.size() - 2);
        for (size_t i = 1; i + 1 < v.size(); ++i) {
            if (v[i] == '\\' && i + 2 < v.size()) {
                char nxt = v[++i];
                if (nxt == 'n') out.push_back('\n');
                else if (nxt == 'r') out.push_back('\r');
                else if (nxt == 't') out.push_back('\t');
                else out.push_back(nxt);
            } else {
                out.push_back(v[i]);
            }
        }
        return out;
    }
    return v;
}

std::string strip_toml_comment(const std::string &line) {
    bool in_quote = false;
    bool escape = false;
    for (size_t i = 0; i < line.size(); ++i) {
        char c = line[i];
        if (in_quote) {
            if (escape) {
                escape = false;
            } else if (c == '\\') {
                escape = true;
            } else if (c == '"') {
                in_quote = false;
            }
            continue;
        }
        if (c == '"') {
            in_quote = true;
        } else if (c == '#') {
            return line.substr(0, i);
        }
    }
    return line;
}

} /* namespace */

const SigEntry *SigTable::find(const std::string &platform,
                               const std::string &version_key,
                               const std::string &hook_id) const noexcept {
    std::string key = platform + "." + version_key + "." + hook_id;
    auto it = entries.find(key);
    return (it == entries.end()) ? nullptr : &it->second;
}

std::optional<CompiledPattern> compile_ida_pattern(const std::string &pattern) {
    CompiledPattern out;
    size_t i = 0;
    const size_t n = pattern.size();
    while (i < n) {
        while (i < n && std::isspace(static_cast<unsigned char>(pattern[i]))) {
            ++i;
        }
        if (i >= n) break;
        size_t start = i;
        while (i < n && !std::isspace(static_cast<unsigned char>(pattern[i]))) {
            ++i;
        }
        size_t tok_len = i - start;
        if (tok_len == 1 && pattern[start] == '?') {
            out.bytes.push_back(0u);
            out.mask.push_back(0x00u);
        } else if (tok_len == 2 && pattern[start] == '?' && pattern[start + 1] == '?') {
            out.bytes.push_back(0u);
            out.mask.push_back(0x00u);
        } else if (tok_len == 2) {
            int hi = hex_val(pattern[start]);
            int lo = hex_val(pattern[start + 1]);
            if (hi < 0 || lo < 0) return std::nullopt;
            out.bytes.push_back(static_cast<uint8_t>((hi << 4) | lo));
            out.mask.push_back(0xFFu);
        } else {
            return std::nullopt;
        }
    }
    if (!out.valid()) return std::nullopt;
    return out;
}

const uint8_t *scan_bytes(const uint8_t *base, size_t size, const CompiledPattern &pat) noexcept {
    if (base == nullptr || !pat.valid() || size < pat.bytes.size()) {
        return nullptr;
    }
    const size_t plen = pat.bytes.size();
    const size_t limit = size - plen;
    const uint8_t *pb = pat.bytes.data();
    const uint8_t *pm = pat.mask.data();

    /* Find first non-wildcard anchor byte for fast pre-filtering. */
    size_t anchor = 0;
    while (anchor < plen && pm[anchor] == 0u) {
        ++anchor;
    }
    if (anchor == plen) {
        return base;
    }
    const uint8_t anchor_byte = pb[anchor];

    for (size_t i = 0; i <= limit; ++i) {
        if (base[i + anchor] != anchor_byte) {
            continue;
        }
        bool match = true;
        for (size_t j = 0; j < plen; ++j) {
            if (pm[j] != 0u && base[i + j] != pb[j]) {
                match = false;
                break;
            }
        }
        if (match) {
            return base + i;
        }
    }
    return nullptr;
}

std::vector<size_t> scan_bytes_all(const uint8_t *base, size_t size, const CompiledPattern &pat) {
    std::vector<size_t> hits;
    if (base == nullptr || !pat.valid() || size < pat.bytes.size()) {
        return hits;
    }
    size_t pos = 0;
    while (pos <= size - pat.bytes.size()) {
        const uint8_t *found = scan_bytes(base + pos, size - pos, pat);
        if (found == nullptr) break;
        size_t off = static_cast<size_t>(found - base);
        hits.push_back(off);
        pos = off + 1;
    }
    return hits;
}

uintptr_t resolve_rip_relative(uintptr_t disp_addr) noexcept {
    if (disp_addr == 0) return 0;
    int32_t disp = 0;
    std::memcpy(&disp, reinterpret_cast<const void *>(disp_addr), sizeof(disp));
    intptr_t next_ip = static_cast<intptr_t>(disp_addr + 4u);
    return static_cast<uintptr_t>(next_ip + static_cast<intptr_t>(disp));
}

bool parse_sigs_toml(const std::string &toml_text, SigTable &out, std::string &err_out) {
    out = SigTable{};
    std::istringstream iss(toml_text);
    std::string raw_line;
    std::string current_section;
    size_t line_no = 0;

    while (std::getline(iss, raw_line)) {
        ++line_no;
        std::string line = trim_copy(strip_toml_comment(raw_line));
        if (line.empty()) continue;

        if (line.front() == '[' && line.back() == ']') {
            current_section = trim_copy(line.substr(1, line.size() - 2));
            if (current_section.rfind("target.", 0) == 0) {
                std::string key = current_section.substr(7);
                auto &ent = out.entries[key];
                ent.id = key;
            }
            continue;
        }

        size_t eq = line.find('=');
        if (eq == std::string::npos) {
            err_out = "Malformed line " + std::to_string(line_no) + " in bedrock_sigs.toml";
            return false;
        }
        std::string k = trim_copy(line.substr(0, eq));
        std::string v = trim_copy(line.substr(eq + 1));

        if (current_section == "meta") {
            if (k == "schema_version") {
                try {
                    out.schema_version = static_cast<uint32_t>(std::stoul(v));
                } catch (...) {
                    err_out = "Invalid schema_version on line " + std::to_string(line_no);
                    return false;
                }
            } else if (k == "supported_versions") {
                if (v.size() >= 2 && v.front() == '[' && v.back() == ']') {
                    std::string inner = v.substr(1, v.size() - 2);
                    std::istringstream aiss(inner);
                    std::string item;
                    while (std::getline(aiss, item, ',')) {
                        std::string clean = unquote_toml_string(trim_copy(item));
                        if (!clean.empty()) out.supported_versions.push_back(clean);
                    }
                }
            }
        } else if (current_section.rfind("target.", 0) == 0) {
            std::string key = current_section.substr(7);
            auto &ent = out.entries[key];
            ent.id = key;
            if (k == "symbol") {
                ent.symbol = unquote_toml_string(v);
            } else if (k == "pattern") {
                ent.pattern = unquote_toml_string(v);
            } else if (k == "offset") {
                try {
                    ent.offset = static_cast<int32_t>(std::stol(v));
                } catch (...) {
                    err_out = "Invalid offset on line " + std::to_string(line_no);
                    return false;
                }
            } else if (k == "rip_rel") {
                ent.rip_rel = (v == "true" || v == "1");
            }
        }
    }
    return true;
}

bool load_sigs_toml_file(const std::string &path, SigTable &out, std::string &err_out) {
    std::ifstream ifs(path, std::ios::binary);
    if (!ifs) {
        err_out = "Failed to open bedrock_sigs.toml at: " + path;
        return false;
    }
    std::ostringstream oss;
    oss << ifs.rdbuf();
    return parse_sigs_toml(oss.str(), out, err_out);
}

uintptr_t resolve_sig_in_current_module(const SigEntry &entry, const char *module_name) noexcept {
#ifdef _WIN32
    HMODULE mod = (module_name != nullptr && module_name[0] != '\0')
        ? GetModuleHandleA(module_name)
        : GetModuleHandleA(nullptr);
    if (mod == nullptr) return 0;

    if (!entry.symbol.empty()) {
        FARPROC sym = GetProcAddress(mod, entry.symbol.c_str());
        if (sym != nullptr) {
            uintptr_t addr = reinterpret_cast<uintptr_t>(sym);
            addr = static_cast<uintptr_t>(static_cast<intptr_t>(addr) + entry.offset);
            return entry.rip_rel ? resolve_rip_relative(addr) : addr;
        }
    }

    if (!entry.pattern.empty()) {
        auto compiled = compile_ida_pattern(entry.pattern);
        if (!compiled.has_value()) return 0;
        const auto *dos = reinterpret_cast<const IMAGE_DOS_HEADER *>(mod);
        if (dos->e_magic != IMAGE_DOS_SIGNATURE) return 0;
        const auto *nt = reinterpret_cast<const IMAGE_NT_HEADERS *>(
            reinterpret_cast<const uint8_t *>(mod) + dos->e_lfanew);
        if (nt->Signature != IMAGE_NT_SIGNATURE) return 0;
        const IMAGE_SECTION_HEADER *sec = IMAGE_FIRST_SECTION(nt);
        for (WORD i = 0; i < nt->FileHeader.NumberOfSections; ++i) {
            if ((sec[i].Characteristics & IMAGE_SCN_MEM_EXECUTE) == 0u) continue;
            const uint8_t *sec_base = reinterpret_cast<const uint8_t *>(mod) + sec[i].VirtualAddress;
            size_t sec_size = sec[i].Misc.VirtualSize;
            const uint8_t *found = scan_bytes(sec_base, sec_size, *compiled);
            if (found != nullptr) {
                uintptr_t addr = reinterpret_cast<uintptr_t>(found);
                addr = static_cast<uintptr_t>(static_cast<intptr_t>(addr) + entry.offset);
                return entry.rip_rel ? resolve_rip_relative(addr) : addr;
            }
        }
    }
    return 0;
#else
    void *mod = (module_name != nullptr && module_name[0] != '\0')
        ? dlopen(module_name, RTLD_NOW | RTLD_NOLOAD)
        : dlopen(nullptr, RTLD_NOW);
    if (mod != nullptr && !entry.symbol.empty()) {
        void *sym = dlsym(mod, entry.symbol.c_str());
        if (sym != nullptr) {
            uintptr_t addr = reinterpret_cast<uintptr_t>(sym);
            addr = static_cast<uintptr_t>(static_cast<intptr_t>(addr) + entry.offset);
            return entry.rip_rel ? resolve_rip_relative(addr) : addr;
        }
    }
    if (!entry.pattern.empty()) {
        auto compiled = compile_ida_pattern(entry.pattern);
        if (!compiled.has_value()) return 0;
        struct ScanCtx {
            const char *target_name;
            const CompiledPattern *pat;
            uintptr_t found;
        } ctx{module_name, &(*compiled), 0};
        dl_iterate_phdr([](struct dl_phdr_info *info, size_t, void *data) -> int {
            auto *c = static_cast<ScanCtx *>(data);
            if (c->target_name != nullptr && c->target_name[0] != '\0') {
                if (info->dlpi_name == nullptr || std::strstr(info->dlpi_name, c->target_name) == nullptr) {
                    return 0;
                }
            } else if (info->dlpi_name != nullptr && info->dlpi_name[0] != '\0') {
                return 0; /* main executable only */
            }
            for (int i = 0; i < info->dlpi_phnum; ++i) {
                if (info->dlpi_phdr[i].p_type != PT_LOAD || (info->dlpi_phdr[i].p_flags & PF_X) == 0u) {
                    continue;
                }
                const uint8_t *base = reinterpret_cast<const uint8_t *>(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
                size_t sz = static_cast<size_t>(info->dlpi_phdr[i].p_memsz);
                const uint8_t *hit = scan_bytes(base, sz, *c->pat);
                if (hit != nullptr) {
                    c->found = reinterpret_cast<uintptr_t>(hit);
                    return 1;
                }
            }
            return 0;
        }, &ctx);
        if (ctx.found != 0) {
            uintptr_t addr = static_cast<uintptr_t>(static_cast<intptr_t>(ctx.found) + entry.offset);
            return entry.rip_rel ? resolve_rip_relative(addr) : addr;
        }
    }
    return 0;
#endif
}

} /* namespace marrow::bedrock */
