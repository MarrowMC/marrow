#include "marrow/bedrock/hook_engine.hpp"

#include <cstring>

#ifdef _WIN32
#include <windows.h>
#else
#include <sys/mman.h>
#include <unistd.h>
#endif

namespace marrow::bedrock {

namespace {

constexpr size_t X64_NEAR_JMP_BYTES = 5u;  /* E9 <rel32> */
constexpr size_t X64_ABS_JMP_BYTES  = 14u; /* FF 25 00 00 00 00 <u64 target> */
constexpr size_t TRAMPOLINE_RELAY_OFF = 64u;
constexpr size_t TRAMPOLINE_ALLOC_BYTES = 128u;

/* Writes a 5-byte x86_64 near relative jump: `jmp rel32`. */
void write_near_jmp(uint8_t *dst, int32_t rel32) noexcept {
    dst[0] = 0xE9u;
    std::memcpy(dst + 1, &rel32, sizeof(rel32));
}

/* Writes a 14-byte x86_64 absolute indirect jump: `jmp qword ptr [rip+0]; dq target`. */
void write_abs_jmp(uint8_t *dst, uintptr_t target) noexcept {
    dst[0] = 0xFFu;
    dst[1] = 0x25u;
    dst[2] = 0x00u;
    dst[3] = 0x00u;
    dst[4] = 0x00u;
    dst[5] = 0x00u;
    uint64_t addr64 = static_cast<uint64_t>(target);
    std::memcpy(dst + 6, &addr64, sizeof(addr64));
}

bool make_rwx(uintptr_t addr, size_t len, uint32_t *saved_prot) noexcept {
#ifdef _WIN32
    DWORD old_p = 0;
    if (!VirtualProtect(reinterpret_cast<void *>(addr), len, PAGE_EXECUTE_READWRITE, &old_p)) {
        return false;
    }
    if (saved_prot != nullptr) *saved_prot = static_cast<uint32_t>(old_p);
    return true;
#else
    long ps = sysconf(_SC_PAGESIZE);
    if (ps <= 0) ps = 4096;
    uintptr_t page_start = addr & ~(static_cast<uintptr_t>(ps) - 1u);
    size_t page_len = static_cast<size_t>((addr + len) - page_start);
    if (mprotect(reinterpret_cast<void *>(page_start), page_len, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        return false;
    }
    if (saved_prot != nullptr) *saved_prot = PROT_READ | PROT_EXEC;
    return true;
#endif
}

void restore_prot(uintptr_t addr, size_t len, uint32_t prot) noexcept {
#ifdef _WIN32
    DWORD dummy = 0;
    VirtualProtect(reinterpret_cast<void *>(addr), len, static_cast<DWORD>(prot), &dummy);
    FlushInstructionCache(GetCurrentProcess(), reinterpret_cast<const void *>(addr), len);
#else
    long ps = sysconf(_SC_PAGESIZE);
    if (ps <= 0) ps = 4096;
    uintptr_t page_start = addr & ~(static_cast<uintptr_t>(ps) - 1u);
    size_t page_len = static_cast<size_t>((addr + len) - page_start);
    mprotect(reinterpret_cast<void *>(page_start), page_len, static_cast<int>(prot));
    __builtin___clear_cache(reinterpret_cast<char *>(addr), reinterpret_cast<char *>(addr + len));
#endif
}

void *alloc_exec_trampoline(uintptr_t near_addr) noexcept {
#ifdef _WIN32
    /* Try allocating within +-1.5 GiB of target so relocated RIP-relative instructions stay in int32 range. */
    if (near_addr != 0) {
        SYSTEM_INFO si{};
        GetSystemInfo(&si);
        const uintptr_t gran = si.dwAllocationGranularity ? si.dwAllocationGranularity : 65536u;
        const uintptr_t lo = (near_addr > 0x60000000ULL) ? (near_addr - 0x60000000ULL) : gran;
        const uintptr_t hi = near_addr + 0x60000000ULL;
        uintptr_t probe = (near_addr + gran) & ~(gran - 1u);
        for (int i = 0; i < 4096 && probe < hi; ++i) {
            MEMORY_BASIC_INFORMATION mbi{};
            if (VirtualQuery(reinterpret_cast<void *>(probe), &mbi, sizeof(mbi)) == 0) break;
            if (mbi.State == MEM_FREE) {
                uintptr_t cand = (reinterpret_cast<uintptr_t>(mbi.BaseAddress) + gran - 1u) & ~(gran - 1u);
                void *p = VirtualAlloc(reinterpret_cast<void *>(cand), TRAMPOLINE_ALLOC_BYTES,
                                       MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE);
                if (p != nullptr) return p;
            }
            probe = reinterpret_cast<uintptr_t>(mbi.BaseAddress) + mbi.RegionSize;
        }
        probe = (near_addr > gran) ? ((near_addr - gran) & ~(gran - 1u)) : 0u;
        for (int i = 0; i < 4096 && probe > lo; ++i) {
            MEMORY_BASIC_INFORMATION mbi{};
            if (VirtualQuery(reinterpret_cast<void *>(probe), &mbi, sizeof(mbi)) == 0) break;
            if (mbi.State == MEM_FREE && mbi.RegionSize >= gran) {
                uintptr_t cand = (reinterpret_cast<uintptr_t>(mbi.BaseAddress)) & ~(gran - 1u);
                if (cand >= lo) {
                    void *p = VirtualAlloc(reinterpret_cast<void *>(cand), TRAMPOLINE_ALLOC_BYTES,
                                           MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE);
                    if (p != nullptr) return p;
                }
            }
            uintptr_t base = reinterpret_cast<uintptr_t>(mbi.BaseAddress);
            if (base <= gran) break;
            probe = base - gran;
        }
    }
    return VirtualAlloc(nullptr, TRAMPOLINE_ALLOC_BYTES, MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE);
#else
    (void)near_addr;
    void *p = mmap(nullptr, TRAMPOLINE_ALLOC_BYTES, PROT_READ | PROT_WRITE | PROT_EXEC,
                   MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    return (p == MAP_FAILED) ? nullptr : p;
#endif
}

void free_exec_trampoline(void *p) noexcept {
    if (p == nullptr) return;
#ifdef _WIN32
    VirtualFree(p, 0, MEM_RELEASE);
#else
    munmap(p, TRAMPOLINE_ALLOC_BYTES);
#endif
}

struct DecodedInsn {
    size_t len = 0;
    size_t rip_disp_off = 0; /* Byte offset of rel32 displacement inside instruction, or 0 if none */
    bool   has_rip_rel = false;
    bool   unsupported_rip = false; /* e.g. rel8 EB jump */
};

/* Minimal x86_64 prologue instruction-length & RIP-displacement decoder covering standard
 * MSVC/Clang/GCC/Windows-DLL function prologues so we never split an instruction mid-encoding
 * and cleanly relocate any 32-bit RIP-relative instruction into our near-target trampoline. */
DecodedInsn decode_x64_insn(const uint8_t *p) noexcept {
    DecodedInsn d{};
    size_t i = 0;
    /* CET endbr64: F3 0F 1E FA */
    if (p[0] == 0xF3u && p[1] == 0x0Fu && p[2] == 0x1Eu && p[3] == 0xFAu) {
        d.len = 4u;
        return d;
    }
    /* Optional operand-size / repeat / segment prefixes */
    while (p[i] == 0x66u || p[i] == 0x67u || p[i] == 0xF2u || p[i] == 0xF3u ||
           p[i] == 0x2Eu || p[i] == 0x3Eu || p[i] == 0x64u || p[i] == 0x65u) {
        ++i;
        if (i >= 4u) break;
    }
    /* Optional REX prefix (0x40..0x4F) */
    bool has_rex_w = false;
    if ((p[i] & 0xF0u) == 0x40u) {
        has_rex_w = ((p[i] & 0x08u) != 0u);
        ++i;
    }
    uint8_t op = p[i++];
    /* Single-byte push/pop/nop/ret/int3 */
    if ((op >= 0x50u && op <= 0x5Fu) || op == 0x90u || op == 0xC3u || op == 0xCCu) {
        d.len = i;
        return d;
    }
    /* mov r64, imm64 (B8..BF with REX.W) or mov r32, imm32 */
    if (op >= 0xB8u && op <= 0xBFu) {
        d.len = i + (has_rex_w ? 8u : 4u);
        return d;
    }
    /* Helper to advance ModRM + SIB + displacement */
    auto adv_modrm = [&](size_t pos) -> size_t {
        uint8_t modrm = p[pos++];
        uint8_t mod = (modrm >> 6u) & 0x3u;
        uint8_t rm  = modrm & 0x7u;
        if (mod != 3u && rm == 4u) {
            uint8_t sib = p[pos++];
            if (mod == 0u && (sib & 0x7u) == 5u) {
                pos += 4u;
                return pos;
            }
        }
        if (mod == 0u && rm == 5u) {
            d.has_rip_rel = true;
            d.rip_disp_off = pos;
            pos += 4u;
        }
        else if (mod == 1u) pos += 1u;
        else if (mod == 2u) pos += 4u;
        return pos;
    };
    /* Two-byte opcode 0F xx (multi-byte NOP, movzx/movsx, SSE mov, cmovcc, setcc, Jcc rel32, imul) */
    if (op == 0x0Fu) {
        uint8_t op2 = p[i++];
        if (op2 >= 0x80u && op2 <= 0x8Fu) {
            d.has_rip_rel = true;
            d.rip_disp_off = i;
            d.len = i + 4u;
            return d;
        }
        if (op2 == 0x1Fu || op2 == 0xB6u || op2 == 0xB7u || op2 == 0xBEu || op2 == 0xBFu ||
            op2 == 0x28u || op2 == 0x29u || op2 == 0x10u || op2 == 0x11u || op2 == 0xAFu ||
            op2 == 0xA3u || (op2 >= 0x40u && op2 <= 0x4Fu) || (op2 >= 0x90u && op2 <= 0x9Fu)) {
            d.len = adv_modrm(i);
            return d;
        }
        if (op2 == 0xBAu) {
            d.len = adv_modrm(i) + 1u;
            return d;
        }
        d.len = i + 1u;
        return d;
    }
    /* ALU / MOV / LEA / TEST / XOR / CMP / FF / shift by 1/cl with ModRM */
    if (op == 0x88u || op == 0x89u || op == 0x8Au || op == 0x8Bu || op == 0x8Du || op == 0xFFu ||
        op == 0x31u || op == 0x33u || op == 0x39u || op == 0x3Bu ||
        op == 0x84u || op == 0x85u || op == 0x01u || op == 0x03u || op == 0x29u || op == 0x2Bu ||
        op == 0x09u || op == 0x0Bu || op == 0x21u || op == 0x23u || op == 0xD1u || op == 0xD3u) {
        d.len = adv_modrm(i);
        return d;
    }
    /* Group 1/2/imul with imm8: 80/83/C0/C1/C6/6B */
    if (op == 0x80u || op == 0x83u || op == 0xC0u || op == 0xC1u || op == 0xC6u || op == 0x6Bu) {
        d.len = adv_modrm(i) + 1u;
        return d;
    }
    /* Group 1/C7/69 with imm32 */
    if (op == 0x81u || op == 0xC7u || op == 0x69u) {
        d.len = adv_modrm(i) + 4u;
        return d;
    }
    /* Group 3: F6 (/0,/1 imm8; /2..7 none) and F7 (/0,/1 imm32; /2..7 none) */
    if (op == 0xF6u || op == 0xF7u) {
        uint8_t reg = (p[i] >> 3u) & 0x7u;
        size_t end = adv_modrm(i);
        if (reg == 0u || reg == 1u) {
            end += (op == 0xF6u) ? 1u : 4u;
        }
        d.len = end;
        return d;
    }
    /* Accumulator imm8 / push imm8 */
    if (op == 0x04u || op == 0x0Cu || op == 0x14u || op == 0x1Cu || op == 0x24u ||
        op == 0x2Cu || op == 0x34u || op == 0x3Cu || op == 0xA8u || op == 0x6Au) {
        d.len = i + 1u;
        return d;
    }
    /* Accumulator imm32 / push imm32 */
    if (op == 0x05u || op == 0x0Du || op == 0x15u || op == 0x1Du || op == 0x25u ||
        op == 0x2Du || op == 0x35u || op == 0x3Du || op == 0xA9u || op == 0x68u) {
        d.len = i + 4u;
        return d;
    }
    /* ret imm16 */
    if (op == 0xC2u) {
        d.len = i + 2u;
        return d;
    }
    /* E8 rel32 (call), E9 rel32 (jmp) */
    if (op == 0xE8u || op == 0xE9u) {
        d.has_rip_rel = true;
        d.rip_disp_off = i;
        d.len = i + 4u;
        return d;
    }
    /* Short conditional/unconditional jumps (70..7F, E0..E3, EB) */
    if ((op >= 0x70u && op <= 0x7Fu) || (op >= 0xE0u && op <= 0xE3u) || op == 0xEBu) {
        d.has_rip_rel = true;
        d.unsupported_rip = true;
        d.len = i + 1u;
        return d;
    }
    /* Fallback: 1 byte */
    d.len = i;
    return d;
}

} /* namespace */

HookManager::~HookManager() {
    uninstall_all();
}

bool HookManager::install_inline(uintptr_t target_addr,
                                 uintptr_t detour_addr,
                                 uintptr_t *out_trampoline,
                                 std::string &err_out,
                                 size_t min_stolen_bytes) {
    if (target_addr == 0 || detour_addr == 0) {
        err_out = "install_inline: null target or detour address";
        return false;
    }

    void *tramp = alloc_exec_trampoline(target_addr);
    if (tramp == nullptr) {
        err_out = "install_inline: failed to allocate executable trampoline page";
        return false;
    }
    const uintptr_t tramp_base = reinterpret_cast<uintptr_t>(tramp);
    const uintptr_t relay_addr = tramp_base + TRAMPOLINE_RELAY_OFF;
    const intptr_t  near_rel   = static_cast<intptr_t>(relay_addr) - static_cast<intptr_t>(target_addr + X64_NEAR_JMP_BYTES);
    const bool      can_near   = (min_stolen_bytes <= X64_NEAR_JMP_BYTES) &&
                                 (near_rel >= INT32_MIN && near_rel <= INT32_MAX);
    const size_t    patch_len  = can_near ? X64_NEAR_JMP_BYTES : X64_ABS_JMP_BYTES;
    const size_t    need_bytes = (min_stolen_bytes > patch_len) ? min_stolen_bytes : patch_len;

    /* Compute whole-instruction boundary >= need_bytes and record any RIP-relative fixups. */
    const auto *src = reinterpret_cast<const uint8_t *>(target_addr);
    struct RipFixup {
        size_t insn_off;
        size_t insn_len;
        size_t disp_off;
    };
    RipFixup fixups[8]{};
    size_t fixup_count = 0;
    size_t stolen = 0;
    while (stolen < need_bytes) {
        DecodedInsn di = decode_x64_insn(src + stolen);
        if (di.len == 0 || stolen + di.len > 32u) {
            free_exec_trampoline(tramp);
            err_out = "install_inline: prologue instruction boundary exceeds 32 bytes";
            return false;
        }
        if (di.unsupported_rip) {
            free_exec_trampoline(tramp);
            err_out = "install_inline: refusing unsupported short RIP-relative jump in prologue";
            return false;
        }
        if (di.has_rip_rel) {
            if (fixup_count >= 8u) {
                free_exec_trampoline(tramp);
                err_out = "install_inline: too many RIP-relative prologue instructions";
                return false;
            }
            fixups[fixup_count++] = RipFixup{stolen, di.len, stolen + di.rip_disp_off};
        }
        stolen += di.len;
    }

    auto *tp = static_cast<uint8_t *>(tramp);
    std::memcpy(tp, src, stolen);

    /* Relocate any 32-bit RIP-relative displacements inside stolen bytes to match trampoline VA. */
    for (size_t fi = 0; fi < fixup_count; ++fi) {
        const auto &fx = fixups[fi];
        int32_t old_disp = 0;
        std::memcpy(&old_disp, src + fx.disp_off, sizeof(old_disp));
        const intptr_t orig_next_ip = static_cast<intptr_t>(target_addr + fx.insn_off + fx.insn_len);
        const intptr_t abs_target   = orig_next_ip + static_cast<intptr_t>(old_disp);
        const intptr_t new_next_ip  = static_cast<intptr_t>(tramp_base + fx.insn_off + fx.insn_len);
        const intptr_t new_disp     = abs_target - new_next_ip;
        if (new_disp < INT32_MIN || new_disp > INT32_MAX) {
            free_exec_trampoline(tramp);
            err_out = "install_inline: RIP-relative displacement out of int32 range for trampoline";
            return false;
        }
        int32_t disp32 = static_cast<int32_t>(new_disp);
        std::memcpy(tp + fx.disp_off, &disp32, sizeof(disp32));
    }

    write_abs_jmp(tp + stolen, target_addr + stolen);
    if (can_near) {
        write_abs_jmp(tp + TRAMPOLINE_RELAY_OFF, detour_addr);
    }

    HookHandle h{};
    h.target_addr = target_addr;
    h.detour_addr = detour_addr;
    h.trampoline_addr = tramp_base;
    h.stolen_len = stolen;
    h.is_vtable = false;
    std::memcpy(h.saved_bytes, src, stolen);

    uint32_t old_prot = 0;
    if (!make_rwx(target_addr, stolen, &old_prot)) {
        free_exec_trampoline(tramp);
        err_out = "install_inline: failed to mark target RWX";
        return false;
    }

    auto *dst = reinterpret_cast<uint8_t *>(target_addr);
    if (can_near) {
        write_near_jmp(dst, static_cast<int32_t>(near_rel));
    } else {
        write_abs_jmp(dst, detour_addr);
    }
    for (size_t i = patch_len; i < stolen; ++i) {
        dst[i] = 0x90u; /* NOP sled for trailing stolen bytes */
    }
    restore_prot(target_addr, stolen, old_prot);

    h.active = true;
    hooks_.push_back(h);
    if (out_trampoline != nullptr) {
        *out_trampoline = h.trampoline_addr;
    }
    return true;
}

bool HookManager::install_vtable(void **vtable_slot,
                                 void *detour_addr,
                                 void **out_original,
                                 std::string &err_out) {
    if (vtable_slot == nullptr || detour_addr == nullptr) {
        err_out = "install_vtable: null vtable_slot or detour_addr";
        return false;
    }
    uintptr_t slot_addr = reinterpret_cast<uintptr_t>(vtable_slot);
    uint32_t old_prot = 0;
    if (!make_rwx(slot_addr, sizeof(void *), &old_prot)) {
        err_out = "install_vtable: failed to make vtable slot writable";
        return false;
    }

    void *orig = *vtable_slot;
    HookHandle h{};
    h.target_addr = slot_addr;
    h.detour_addr = reinterpret_cast<uintptr_t>(detour_addr);
    h.trampoline_addr = reinterpret_cast<uintptr_t>(orig);
    h.stolen_len = sizeof(void *);
    h.is_vtable = true;
    std::memcpy(h.saved_bytes, &orig, sizeof(void *));

    *vtable_slot = detour_addr;
    restore_prot(slot_addr, sizeof(void *), old_prot);

    h.active = true;
    hooks_.push_back(h);
    if (out_original != nullptr) {
        *out_original = orig;
    }
    return true;
}

void HookManager::uninstall_all() noexcept {
    while (!hooks_.empty()) {
        HookHandle h = hooks_.back();
        hooks_.pop_back();
        if (!h.active) continue;

        uint32_t old_prot = 0;
        if (make_rwx(h.target_addr, h.stolen_len, &old_prot)) {
            std::memcpy(reinterpret_cast<void *>(h.target_addr), h.saved_bytes, h.stolen_len);
            restore_prot(h.target_addr, h.stolen_len, old_prot);
        }
        if (!h.is_vtable && h.trampoline_addr != 0) {
            free_exec_trampoline(reinterpret_cast<void *>(h.trampoline_addr));
        }
    }
}

size_t HookManager::active_count() const noexcept {
    size_t cnt = 0;
    for (const auto &h : hooks_) {
        if (h.active) ++cnt;
    }
    return cnt;
}

} /* namespace marrow::bedrock */
