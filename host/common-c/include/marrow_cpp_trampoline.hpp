/* C++20 noexcept exception boundary trampoline for Marrow C-ABI synchronous upcalls.
 * Guarantees NO C++ exception ever unwinds across Blood's FFM/C-ABI boundary.
 */

#ifndef MARROW_CPP_TRAMPOLINE_HPP
#define MARROW_CPP_TRAMPOLINE_HPP

#include "marrow_host_core.h"

#include <cstdint>
#include <exception>

namespace marrow::host {

/* Wraps any C++ callable returning int64_t (HostQueryCodec convention).
 * Returns -1 on any C++ exception so unwinding never crosses into Blood. */
template <typename Fn>
inline int64_t guarded_hq_call(Fn &&fn) noexcept {
    try {
        return static_cast<int64_t>(fn());
    } catch (...) {
        return -1;
    }
}

/* Wraps any C++ callable returning int32_t (HostSyncCall convention).
 * Returns -1 on any C++ exception so unwinding never crosses into Blood. */
template <typename Fn>
inline int32_t guarded_sync_call(Fn &&fn) noexcept {
    try {
        return static_cast<int32_t>(fn());
    } catch (...) {
        return -1;
    }
}

/* RAII guard for Blood cdylib thread enter/leave + thread-local reentrancy flag. */
struct ScopedBloodThread {
    const MarrowRuntimeLib *lib = nullptr;
    bool entered = false;

    explicit ScopedBloodThread(const MarrowRuntimeLib *runtime_lib) noexcept : lib(runtime_lib) {
        if (lib != nullptr && lib->loaded) {
            entered = (marrow_lib_thread_enter(lib) == 0);
        }
    }

    ~ScopedBloodThread() noexcept {
        if (entered && lib != nullptr) {
            marrow_lib_thread_leave(lib);
        }
    }

    ScopedBloodThread(const ScopedBloodThread &) = delete;
    ScopedBloodThread &operator=(const ScopedBloodThread &) = delete;
};

} /* namespace marrow::host */

#endif /* MARROW_CPP_TRAMPOLINE_HPP */
