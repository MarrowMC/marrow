/* Marrow C11 runtime library loader & C-ABI config helpers.
 * Enforces BLD-001: never calls FreeLibrary / dlclose on a loaded Blood cdylib.
 */

#include "marrow_host_core.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if defined(_WIN32)
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <malloc.h>
#else
#include <dlfcn.h>
#endif

void *marrow_alloc_aligned(size_t size, size_t alignment) {
    if (size == 0u) {
        size = 1u;
    }
    if (alignment < sizeof(void *)) {
        alignment = sizeof(void *);
    }
    /* Ensure alignment is power of two. */
    if ((alignment & (alignment - 1u)) != 0u) {
        return NULL;
    }
#if defined(_WIN32)
    void *p = _aligned_malloc(size, alignment);
    if (p != NULL) {
        memset(p, 0, size);
    }
    return p;
#else
    void *p = NULL;
    if (posix_memalign(&p, alignment, size) != 0) {
        return NULL;
    }
    if (p != NULL) {
        memset(p, 0, size);
    }
    return p;
#endif
}

void marrow_free_aligned(void *ptr) {
    if (ptr == NULL) {
        return;
    }
#if defined(_WIN32)
    _aligned_free(ptr);
#else
    free(ptr);
#endif
}

static void marrow_set_err(char *buf, size_t cap, const char *msg) {
    if (buf == NULL || cap == 0u) {
        return;
    }
    size_t n = strlen(msg);
    if (n >= cap) {
        n = cap - 1u;
    }
    memcpy(buf, msg, n);
    buf[n] = '\0';
}

static void *marrow_os_sym(void *handle, const char *name) {
    if (handle == NULL || name == NULL) {
        return NULL;
    }
#if defined(_WIN32)
    return (void *)GetProcAddress((HMODULE)handle, name);
#else
    return dlsym(handle, name);
#endif
}

int32_t marrow_lib_load(MarrowRuntimeLib *lib, const char *utf8_path, char *err_buf, size_t err_cap) {
    if (lib == NULL || utf8_path == NULL || utf8_path[0] == '\0') {
        marrow_set_err(err_buf, err_cap, "invalid arguments to marrow_lib_load");
        return -1;
    }
    memset(lib, 0, sizeof(*lib));

#if defined(_WIN32)
    int wlen = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, utf8_path, -1, NULL, 0);
    if (wlen <= 0) {
        marrow_set_err(err_buf, err_cap, "invalid UTF-8 library path");
        return -2;
    }
    wchar_t *wpath = (wchar_t *)malloc((size_t)wlen * sizeof(wchar_t));
    if (wpath == NULL) {
        marrow_set_err(err_buf, err_cap, "out of memory converting library path");
        return -3;
    }
    MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, utf8_path, -1, wpath, wlen);
    HMODULE mod = LoadLibraryW(wpath);
    free(wpath);
    if (mod == NULL) {
        marrow_set_err(err_buf, err_cap, "LoadLibraryW failed for marrow runtime");
        return -4;
    }
    void *handle = (void *)mod;
#else
    void *handle = dlopen(utf8_path, RTLD_NOW | RTLD_LOCAL);
    if (handle == NULL) {
        const char *dl = dlerror();
        marrow_set_err(err_buf, err_cap, dl != NULL ? dl : "dlopen failed for marrow runtime");
        return -4;
    }
#endif

    lib->os_handle = handle;

    /* Resolve all 10 required exports. Never unload on partial failure (BLD-001). */
    lib->abi_version_fn  = (marrow_abi_version_fn)marrow_os_sym(handle, "marrow_abi_version");
    lib->init_fn         = (marrow_init_fn)marrow_os_sym(handle, "marrow_init");
    lib->shutdown_fn     = (marrow_shutdown_fn)marrow_os_sym(handle, "marrow_shutdown");
    lib->dispatch_fn     = (marrow_dispatch_fn)marrow_os_sym(handle, "marrow_dispatch");
    lib->on_resize_fn    = (marrow_on_resize_fn)marrow_os_sym(handle, "marrow_on_resize");
    lib->poll_control_fn = (marrow_poll_control_fn)marrow_os_sym(handle, "marrow_poll_control");
    lib->reload_mod_fn   = (marrow_reload_mod_fn)marrow_os_sym(handle, "marrow_reload_mod");
    lib->mmap_clot_fn    = (marrow_mmap_clot_fn)marrow_os_sym(handle, "marrow_mmap_clot");
    lib->query_fn        = (marrow_query_fn)marrow_os_sym(handle, "marrow_query");
    lib->set_config_fn   = (marrow_set_config_fn)marrow_os_sym(handle, "marrow_set_config");

    if (lib->abi_version_fn == NULL
        || lib->init_fn == NULL
        || lib->shutdown_fn == NULL
        || lib->dispatch_fn == NULL
        || lib->on_resize_fn == NULL
        || lib->poll_control_fn == NULL
        || lib->reload_mod_fn == NULL
        || lib->mmap_clot_fn == NULL
        || lib->query_fn == NULL
        || lib->set_config_fn == NULL)
    {
        marrow_set_err(err_buf, err_cap, "marrow runtime missing one or more required C ABI exports");
        return -5;
    }

    /* Resolve 7 optional collision movement exports. */
    lib->move_new_fn     = (marrow_move_new_fn)marrow_os_sym(handle, "marrow_move_new");
    lib->move_free_fn    = (marrow_move_free_fn)marrow_os_sym(handle, "marrow_move_free");
    lib->move_shape_fn   = (marrow_move_shape_fn)marrow_os_sym(handle, "marrow_move_shape");
    lib->move_section_fn = (marrow_move_section_fn)marrow_os_sym(handle, "marrow_move_section");
    lib->move_block_fn   = (marrow_move_block_fn)marrow_os_sym(handle, "marrow_move_block");
    lib->move_drop_fn    = (marrow_move_drop_fn)marrow_os_sym(handle, "marrow_move_drop");
    lib->move_fn         = (marrow_move_fn)marrow_os_sym(handle, "marrow_move");
    lib->has_move_exports =
        lib->move_new_fn != NULL
        && lib->move_free_fn != NULL
        && lib->move_shape_fn != NULL
        && lib->move_section_fn != NULL
        && lib->move_block_fn != NULL
        && lib->move_drop_fn != NULL
        && lib->move_fn != NULL;

    /* Resolve 3 Blood cdylib thread & trap hooks. */
    lib->blood_thread_enter     = (blood_thread_enter_fn)marrow_os_sym(handle, "blood_thread_enter");
    lib->blood_thread_leave     = (blood_thread_leave_fn)marrow_os_sym(handle, "blood_thread_leave");
    lib->blood_cdylib_last_trap = (blood_cdylib_last_trap_fn)marrow_os_sym(handle, "blood_cdylib_last_trap");
    lib->has_blood_thread_hooks = (lib->blood_thread_enter != NULL && lib->blood_thread_leave != NULL);

    int32_t ver = lib->abi_version_fn();
    lib->abi_version = ver;
    if ((uint32_t)ver != MARROW_ABI_VERSION) {
        marrow_set_err(err_buf, err_cap, "marrow_abi_version mismatch");
        return -6;
    }

    lib->loaded = true;
    return 0;
}

int32_t marrow_lib_thread_enter(const MarrowRuntimeLib *lib) {
    if (lib == NULL || !lib->loaded) {
        return -1;
    }
    if (lib->blood_thread_enter != NULL) {
        return lib->blood_thread_enter();
    }
    return 0;
}

void marrow_lib_thread_leave(const MarrowRuntimeLib *lib) {
    if (lib == NULL || !lib->loaded) {
        return;
    }
    if (lib->blood_thread_leave != NULL) {
        lib->blood_thread_leave();
    }
}

int32_t marrow_lib_last_trap(const MarrowRuntimeLib *lib) {
    if (lib == NULL || !lib->loaded || lib->blood_cdylib_last_trap == NULL) {
        return 0;
    }
    return lib->blood_cdylib_last_trap();
}

int32_t marrow_lib_init(const MarrowRuntimeLib *lib, void *frame_ptr, uint64_t gl_loader) {
    if (lib == NULL || !lib->loaded || frame_ptr == NULL) {
        return -1;
    }
    return lib->init_fn((uint64_t)(uintptr_t)frame_ptr, gl_loader);
}

void marrow_lib_shutdown(const MarrowRuntimeLib *lib) {
    if (lib == NULL || !lib->loaded) {
        return;
    }
    lib->shutdown_fn();
}

uint32_t marrow_lib_dispatch(const MarrowRuntimeLib *lib, void *frame_ptr, uint64_t hook_bit) {
    if (lib == NULL || !lib->loaded || frame_ptr == NULL) {
        return 0u;
    }
    return lib->dispatch_fn((uint64_t)(uintptr_t)frame_ptr, hook_bit);
}

void marrow_lib_on_resize(const MarrowRuntimeLib *lib, void *frame_ptr, int32_t width, int32_t height) {
    if (lib == NULL || !lib->loaded || frame_ptr == NULL) {
        return;
    }
    lib->on_resize_fn((uint64_t)(uintptr_t)frame_ptr, width, height);
}

int32_t marrow_lib_poll_control(const MarrowRuntimeLib *lib, void *frame_ptr) {
    if (lib == NULL || !lib->loaded || frame_ptr == NULL) {
        return -1;
    }
    return lib->poll_control_fn((uint64_t)(uintptr_t)frame_ptr);
}

int64_t marrow_lib_mmap_clot(const MarrowRuntimeLib *lib, uint64_t slot, const char *utf8_path) {
    if (lib == NULL || !lib->loaded || utf8_path == NULL) {
        return -1;
    }
    size_t len = strlen(utf8_path);
    return lib->mmap_clot_fn(slot, (uint64_t)(uintptr_t)utf8_path, (uint64_t)len);
}

int64_t marrow_lib_query(const MarrowRuntimeLib *lib, uint64_t kind, uint64_t arg, void *out_buf, size_t out_len) {
    if (lib == NULL || !lib->loaded) {
        return -1;
    }
    return lib->query_fn(kind, arg, (uint64_t)(uintptr_t)out_buf, (uint64_t)out_len);
}

int32_t marrow_lib_set_config_bytes(
    const MarrowRuntimeLib *lib,
    bool host_only,
    const char *key,
    const uint8_t *val,
    size_t val_len
) {
    if (lib == NULL || !lib->loaded || key == NULL) {
        return -1;
    }
    uint64_t flags = host_only ? 1ULL : 0ULL;
    size_t key_len = strlen(key);
    return lib->set_config_fn(
        flags,
        (uint64_t)(uintptr_t)key,
        (uint64_t)key_len,
        (uint64_t)(uintptr_t)val,
        (uint64_t)val_len
    );
}

int32_t marrow_lib_set_config_str(
    const MarrowRuntimeLib *lib,
    bool host_only,
    const char *key,
    const char *val
) {
    const uint8_t *vp = (const uint8_t *)(val != NULL ? val : "");
    size_t vlen = val != NULL ? strlen(val) : 0u;
    return marrow_lib_set_config_bytes(lib, host_only, key, vp, vlen);
}

int32_t marrow_lib_set_config_u64_le(
    const MarrowRuntimeLib *lib,
    bool host_only,
    const char *key,
    uint64_t value
) {
    uint8_t buf[8];
    marrow_store_u64_le(buf, value);
    return marrow_lib_set_config_bytes(lib, host_only, key, buf, sizeof(buf));
}

int32_t marrow_lib_set_config_u64_dec(
    const MarrowRuntimeLib *lib,
    bool host_only,
    const char *key,
    uint64_t value
) {
    char dec[32];
    int n = snprintf(dec, sizeof(dec), "%llu", (unsigned long long)value);
    if (n <= 0 || (size_t)n >= sizeof(dec)) {
        return -1;
    }
    return marrow_lib_set_config_bytes(lib, host_only, key, (const uint8_t *)dec, (size_t)n);
}

int32_t marrow_lib_register_ring_desc(
    const MarrowRuntimeLib *lib,
    const char *key,
    const void *region_ptr,
    size_t region_bytes
) {
    if (region_ptr == NULL || region_bytes == 0u) {
        return marrow_lib_set_config_str(lib, true, key, "");
    }
    char desc[64];
    int n = snprintf(
        desc,
        sizeof(desc),
        "%llu:%llu",
        (unsigned long long)(uintptr_t)region_ptr,
        (unsigned long long)region_bytes
    );
    if (n <= 0 || (size_t)n >= sizeof(desc)) {
        return -1;
    }
    return marrow_lib_set_config_bytes(lib, true, key, (const uint8_t *)desc, (size_t)n);
}

int32_t marrow_lib_register_host_query(
    const MarrowRuntimeLib *lib,
    marrow_host_query_upcall_fn fn
) {
    if (fn == NULL) {
        return marrow_lib_set_config_str(lib, true, MARROW_CTL_HOST_QUERY_FN, "");
    }
    /* HostQueryCodec expects an 8-byte LE function address under marrow.ctl.host_query_fn. */
    return marrow_lib_set_config_u64_le(lib, true, MARROW_CTL_HOST_QUERY_FN, (uint64_t)(uintptr_t)fn);
}

int32_t marrow_lib_register_host_sync_call(
    const MarrowRuntimeLib *lib,
    marrow_host_sync_call_upcall_fn fn
) {
    if (fn == NULL) {
        return marrow_lib_set_config_str(lib, true, MARROW_CFG_HOST_SYNC_CALL, "");
    }
    /* HostSyncCall expects an ASCII decimal pointer value under marrow.host_sync_call. */
    return marrow_lib_set_config_u64_dec(lib, true, MARROW_CFG_HOST_SYNC_CALL, (uint64_t)(uintptr_t)fn);
}
