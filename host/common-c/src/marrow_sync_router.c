/* Marrow C11 synchronous HostQuery (37 ops) & HostSyncCall (90 ops) router.
 * Enforces buffer bounds (16 MiB), optional reentrancy check, and clean fail-closed returns.
 */

#include "marrow_host_core.h"

#include <stdatomic.h>
#include <string.h>

static _Atomic uintptr_t g_active_router = 0u;

void marrow_sync_router_init(
    MarrowSyncRouter *router,
    void *default_user,
    marrow_reentrancy_check_fn is_reentrant
) {
    if (router == NULL) {
        return;
    }
    memset(router, 0, sizeof(*router));
    router->default_user = default_user;
    router->is_reentrant = is_reentrant;
}

bool marrow_sync_router_set_hq(
    MarrowSyncRouter *router,
    int32_t op,
    marrow_hq_handler_fn fn,
    void *user
) {
    if (router == NULL || op <= 0 || (uint32_t)op >= MARROW_HQ_MAX_OPCODE) {
        return false;
    }
    router->hq_handlers[op] = fn;
    router->hq_users[op] = user;
    return true;
}

bool marrow_sync_router_set_sync(
    MarrowSyncRouter *router,
    uint32_t op,
    marrow_sync_handler_fn fn,
    void *user
) {
    if (router == NULL || op == 0u || op >= MARROW_SYNC_MAX_OPCODE) {
        return false;
    }
    router->sync_handlers[op] = fn;
    router->sync_users[op] = user;
    return true;
}

int64_t marrow_sync_router_dispatch_hq(
    const MarrowSyncRouter *router,
    int32_t op,
    uint64_t in_ptr,
    int32_t in_len,
    uint64_t out_ptr,
    int32_t out_cap
) {
    if (router == NULL || op <= 0 || (uint32_t)op >= MARROW_HQ_MAX_OPCODE) {
        return -1;
    }
    if (in_len < 0 || out_cap < 0) {
        return -1;
    }
    if ((uint32_t)in_len > MARROW_SYNC_MAX_BUFFER_BYTES || (uint32_t)out_cap > MARROW_SYNC_MAX_BUFFER_BYTES) {
        return -2;
    }
    if ((in_len > 0 && in_ptr == 0ULL) || (out_cap > 0 && out_ptr == 0ULL)) {
        return -1;
    }
    if (router->is_reentrant != NULL && router->is_reentrant(router->default_user)) {
        return -1;
    }
    marrow_hq_handler_fn fn = router->hq_handlers[op];
    if (fn == NULL) {
        return -1;
    }
    void *user = router->hq_users[op] != NULL ? router->hq_users[op] : router->default_user;
    return fn(
        user,
        (const uint8_t *)(uintptr_t)in_ptr,
        in_len,
        (uint8_t *)(uintptr_t)out_ptr,
        out_cap
    );
}

int32_t marrow_sync_router_dispatch_sync(
    const MarrowSyncRouter *router,
    uint32_t op,
    uint64_t in_ptr,
    uint32_t in_len,
    uint64_t out_ptr,
    uint32_t out_cap
) {
    if (router == NULL || op == 0u || op >= MARROW_SYNC_MAX_OPCODE) {
        return -1;
    }
    if (in_len > MARROW_SYNC_MAX_BUFFER_BYTES || out_cap > MARROW_SYNC_MAX_BUFFER_BYTES) {
        return -2;
    }
    if ((in_len > 0u && in_ptr == 0ULL) || (out_cap > 0u && out_ptr == 0ULL)) {
        return -1;
    }
    if (router->is_reentrant != NULL && router->is_reentrant(router->default_user)) {
        return -1;
    }
    marrow_sync_handler_fn fn = router->sync_handlers[op];
    if (fn == NULL) {
        return -1;
    }
    void *user = router->sync_users[op] != NULL ? router->sync_users[op] : router->default_user;
    return fn(
        user,
        (const uint8_t *)(uintptr_t)in_ptr,
        in_len,
        (uint8_t *)(uintptr_t)out_ptr,
        out_cap
    );
}

void marrow_sync_router_bind_global(const MarrowSyncRouter *router) {
    atomic_store_explicit(&g_active_router, (uintptr_t)router, memory_order_release);
}

int64_t marrow_sync_router_global_hq_trampoline(
    int32_t op,
    uint64_t in_ptr,
    int32_t in_len,
    uint64_t out_ptr,
    int32_t out_cap
) {
    const MarrowSyncRouter *r = (const MarrowSyncRouter *)atomic_load_explicit(&g_active_router, memory_order_acquire);
    return marrow_sync_router_dispatch_hq(r, op, in_ptr, in_len, out_ptr, out_cap);
}

int32_t marrow_sync_router_global_sync_trampoline(
    uint32_t op,
    uint64_t in_ptr,
    uint32_t in_len,
    uint64_t out_ptr,
    uint32_t out_cap
) {
    const MarrowSyncRouter *r = (const MarrowSyncRouter *)atomic_load_explicit(&g_active_router, memory_order_acquire);
    return marrow_sync_router_dispatch_sync(r, op, in_ptr, in_len, out_ptr, out_cap);
}
