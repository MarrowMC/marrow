/* Standalone cross-platform x86_64 inline detour & vtable hook manager (MIT).
 * Zero closed-source PreLoader or GPL/LGPL dependencies.
 * Provides clean RAII-managed install/uninstall + original-trampoline invocation.
 */

#ifndef MARROW_BEDROCK_HOOK_ENGINE_HPP
#define MARROW_BEDROCK_HOOK_ENGINE_HPP

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace marrow::bedrock {

struct HookHandle {
    uintptr_t target_addr = 0;
    uintptr_t detour_addr = 0;
    uintptr_t trampoline_addr = 0;
    size_t    stolen_len = 0;
    uint8_t   saved_bytes[32]{};
    bool      active = false;
    bool      is_vtable = false;
};

class HookManager {
public:
    HookManager() = default;
    ~HookManager();

    HookManager(const HookManager &) = delete;
    HookManager &operator=(const HookManager &) = delete;

    /* Installs an x86_64 inline hook at `target_addr`, building a runnable trampoline
     * containing the stolen prologue bytes + jump back to `target_addr + stolen_len`.
     * When `min_stolen_bytes == 0` (default), automatically uses a 5-byte near E9 relay
     * when a trampoline allocates within +-1.5 GiB of target (preventing prologue branch
     * collisions in system DLLs like dxgi.dll / d3d12core.dll), falling back to a 14-byte
     * FF 25 absolute indirect jump otherwise. */
    bool install_inline(uintptr_t target_addr,
                        uintptr_t detour_addr,
                        uintptr_t *out_trampoline,
                        std::string &err_out,
                        size_t min_stolen_bytes = 0);

    /* Replaces one pointer slot inside a C++ vtable with `detour_addr`, storing the original
     * function pointer in `*out_original`. */
    bool install_vtable(void **vtable_slot,
                        void *detour_addr,
                        void **out_original,
                        std::string &err_out);

    /* Restores all installed hooks in reverse order and frees executable trampolines. */
    void uninstall_all() noexcept;

    size_t active_count() const noexcept;

private:
    std::vector<HookHandle> hooks_;
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_HOOK_ENGINE_HPP */
