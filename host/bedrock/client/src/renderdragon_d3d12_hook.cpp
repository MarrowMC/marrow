#include "marrow/bedrock/renderdragon_d3d12_hook.hpp"

#ifdef _WIN32

#include <algorithm>
#include <array>
#include <cstdio>
#include <cstring>

namespace marrow::bedrock {

namespace {

std::atomic<RenderDragonD3D12Hook *> g_rd_hook{nullptr};

using PresentFn             = HRESULT(STDMETHODCALLTYPE *)(IDXGISwapChain *, UINT, UINT);
using Present1Fn            = HRESULT(STDMETHODCALLTYPE *)(IDXGISwapChain1 *, UINT, UINT, const DXGI_PRESENT_PARAMETERS *);
using ResizeBuffersFn       = HRESULT(STDMETHODCALLTYPE *)(IDXGISwapChain *, UINT, UINT, UINT, DXGI_FORMAT, UINT);
using ExecuteCommandListsFn = void(STDMETHODCALLTYPE *)(ID3D12CommandQueue *, UINT, ID3D12CommandList *const *);
using CreateDsvFn           = void(STDMETHODCALLTYPE *)(ID3D12Device *, ID3D12Resource *, const D3D12_DEPTH_STENCIL_VIEW_DESC *, D3D12_CPU_DESCRIPTOR_HANDLE);
using CreateRtvFn           = void(STDMETHODCALLTYPE *)(ID3D12Device *, ID3D12Resource *, const D3D12_RENDER_TARGET_VIEW_DESC *, D3D12_CPU_DESCRIPTOR_HANDLE);
using OmSetRenderTargetsFn  = void(STDMETHODCALLTYPE *)(ID3D12GraphicsCommandList *, UINT, const D3D12_CPU_DESCRIPTOR_HANDLE *, BOOL, const D3D12_CPU_DESCRIPTOR_HANDLE *);
using ClearDsvFn            = void(STDMETHODCALLTYPE *)(ID3D12GraphicsCommandList *, D3D12_CPU_DESCRIPTOR_HANDLE, D3D12_CLEAR_FLAGS, FLOAT, UINT8, UINT, const D3D12_RECT *);
using ResourceBarrierFn     = void(STDMETHODCALLTYPE *)(ID3D12GraphicsCommandList *, UINT, const D3D12_RESOURCE_BARRIER *);
using SetCursorPosFn        = BOOL(WINAPI *)(int, int);
using ClipCursorFn          = BOOL(WINAPI *)(const RECT *);
using ShowCursorFn          = int(WINAPI *)(BOOL);
using SetCaptureFn          = HWND(WINAPI *)(HWND);
using SetCursorFn           = HCURSOR(WINAPI *)(HCURSOR);
using GetCursorPosFn        = BOOL(WINAPI *)(LPPOINT);
using GetRawInputDataFn     = UINT(WINAPI *)(HRAWINPUT, UINT, LPVOID, PUINT, UINT);
using SetFocusFn            = HWND(WINAPI *)(HWND);

PresentFn             g_orig_present = nullptr;
Present1Fn            g_orig_present1 = nullptr;
ResizeBuffersFn       g_orig_resize_buffers = nullptr;
ExecuteCommandListsFn g_orig_exec_cmd_lists = nullptr;
CreateDsvFn           g_orig_create_dsv = nullptr;
CreateRtvFn           g_orig_create_rtv = nullptr;
OmSetRenderTargetsFn  g_orig_om_set_rt = nullptr;
ClearDsvFn            g_orig_clear_dsv = nullptr;
ResourceBarrierFn     g_orig_res_barrier = nullptr;
SetCursorPosFn        g_orig_set_cursor_pos = nullptr;
ClipCursorFn          g_orig_clip_cursor = nullptr;
ShowCursorFn          g_orig_show_cursor = nullptr;
SetCaptureFn          g_orig_set_capture = nullptr;
SetCursorFn           g_orig_set_cursor = nullptr;
GetCursorPosFn        g_orig_get_cursor_pos = nullptr;
GetRawInputDataFn     g_orig_get_raw_input_data = nullptr;
SetFocusFn            g_orig_set_focus = nullptr;
thread_local bool     g_in_present_hook = false;

constexpr UINT kWmMarrowControl = WM_APP + 0x4D52u;
constexpr WPARAM kMarrowCtlSetHidden = 1u;
constexpr WPARAM kMarrowCtlSetCursorFree = 2u;

HRESULT STDMETHODCALLTYPE detour_present(IDXGISwapChain *sc, UINT sync_interval, UINT flags) {
    auto *h = g_rd_hook.load(std::memory_order_acquire);
    if (h != nullptr) {
        return h->handle_present(sc, sync_interval, flags);
    }
    return g_orig_present ? g_orig_present(sc, sync_interval, flags) : S_OK;
}

HRESULT STDMETHODCALLTYPE detour_present1(
    IDXGISwapChain1 *sc, UINT sync_interval, UINT flags, const DXGI_PRESENT_PARAMETERS *params
) {
    auto *h = g_rd_hook.load(std::memory_order_acquire);
    if (h != nullptr) {
        return h->handle_present1(sc, sync_interval, flags, params);
    }
    return g_orig_present1 ? g_orig_present1(sc, sync_interval, flags, params) : S_OK;
}

HRESULT STDMETHODCALLTYPE detour_resize_buffers(
    IDXGISwapChain *sc, UINT buf_count, UINT w, UINT h_px, DXGI_FORMAT fmt, UINT flags
) {
    auto *h = g_rd_hook.load(std::memory_order_acquire);
    if (h != nullptr) {
        return h->handle_resize_buffers(sc, buf_count, w, h_px, fmt, flags);
    }
    return g_orig_resize_buffers ? g_orig_resize_buffers(sc, buf_count, w, h_px, fmt, flags) : S_OK;
}

void STDMETHODCALLTYPE detour_exec_cmd_lists(
    ID3D12CommandQueue *queue, UINT num, ID3D12CommandList *const *lists
) {
    auto *h = g_rd_hook.load(std::memory_order_acquire);
    if (h != nullptr && !marrow_recording_flag() && h->handle_execute_command_lists(queue, num, lists)) return;
    if (g_orig_exec_cmd_lists != nullptr) {
        g_orig_exec_cmd_lists(queue, num, lists);
    }
}

/* The direct queue this thread submitted to last. */
thread_local ID3D12CommandQueue *t_last_queue = nullptr;

/* The hook, for calls the engine makes; null for Marrow's own. */
RenderDragonD3D12Hook *engine_call_hook() noexcept {
    return marrow_recording_flag() ? nullptr : g_rd_hook.load(std::memory_order_acquire);
}

void STDMETHODCALLTYPE detour_create_dsv(
    ID3D12Device *dev, ID3D12Resource *res,
    const D3D12_DEPTH_STENCIL_VIEW_DESC *desc,
    D3D12_CPU_DESCRIPTOR_HANDLE dest
) {
    g_orig_create_dsv(dev, res, desc, dest);
    if (auto *h = engine_call_hook()) h->tap().note_dsv(res, desc, dest);
}

void STDMETHODCALLTYPE detour_create_rtv(
    ID3D12Device *dev, ID3D12Resource *res,
    const D3D12_RENDER_TARGET_VIEW_DESC *desc,
    D3D12_CPU_DESCRIPTOR_HANDLE dest
) {
    g_orig_create_rtv(dev, res, desc, dest);
    if (auto *h = engine_call_hook()) h->tap().note_rtv(res, desc, dest);
}

void STDMETHODCALLTYPE detour_om_set_rt(
    ID3D12GraphicsCommandList *cl, UINT num_rtv,
    const D3D12_CPU_DESCRIPTOR_HANDLE *rtvs,
    BOOL single_handle,
    const D3D12_CPU_DESCRIPTOR_HANDLE *dsv
) {
    if (auto *h = engine_call_hook()) h->handle_om_set_render_targets(cl, num_rtv, rtvs, dsv);
    g_orig_om_set_rt(cl, num_rtv, rtvs, single_handle, dsv);
}

void STDMETHODCALLTYPE detour_clear_dsv(
    ID3D12GraphicsCommandList *cl, D3D12_CPU_DESCRIPTOR_HANDLE dsv,
    D3D12_CLEAR_FLAGS flags, FLOAT depth, UINT8 stencil, UINT num_rects, const D3D12_RECT *rects
) {
    if ((flags & D3D12_CLEAR_FLAG_DEPTH) != 0) {
        if (auto *h = engine_call_hook()) h->tap().note_clear_depth(cl, dsv, depth);
    }
    g_orig_clear_dsv(cl, dsv, flags, depth, stencil, num_rects, rects);
}

void STDMETHODCALLTYPE detour_res_barrier(
    ID3D12GraphicsCommandList *cl, UINT num, const D3D12_RESOURCE_BARRIER *barriers
) {
    if (num > 0u && barriers != nullptr) {
        if (auto *h = engine_call_hook()) h->tap().note_barriers(cl, num, barriers);
    }
    g_orig_res_barrier(cl, num, barriers);
}

/* The cursor is not the game's to move, hide or lock up: nobody sees the window, or a Marrow screen needs it. */
RenderDragonD3D12Hook *cursor_taken_from_game() noexcept {
    auto *h = g_rd_hook.load(std::memory_order_acquire);
    return h != nullptr && (h->is_window_hidden() || h->is_cursor_free()) ? h : nullptr;
}

BOOL WINAPI detour_set_cursor_pos(int x, int y) {
    if (cursor_taken_from_game() != nullptr) {
        return TRUE;
    }
    return g_orig_set_cursor_pos ? g_orig_set_cursor_pos(x, y) : FALSE;
}

BOOL WINAPI detour_clip_cursor(const RECT *lp_rect) {
    if (lp_rect != nullptr && cursor_taken_from_game() != nullptr) {
        return TRUE;
    }
    return g_orig_clip_cursor ? g_orig_clip_cursor(lp_rect) : FALSE;
}

int WINAPI detour_show_cursor(BOOL b_show) {
    if (cursor_taken_from_game() != nullptr) {
        /* Return -1 on hide and 0 on show so while(ShowCursor(FALSE)>=0) / while(ShowCursor(TRUE)<0)
         * loops terminate in one call without touching the real desktop cursor visibility. */
        return b_show ? 0 : -1;
    }
    return g_orig_show_cursor ? g_orig_show_cursor(b_show) : (b_show ? 0 : -1);
}

HWND WINAPI detour_set_capture(HWND hwnd) {
    if (auto *h = g_rd_hook.load(std::memory_order_acquire); h != nullptr && h->is_window_hidden()) {
        return nullptr;
    }
    return g_orig_set_capture ? g_orig_set_capture(hwnd) : nullptr;
}

HCURSOR WINAPI detour_set_cursor(HCURSOR hcur) {
    if (cursor_taken_from_game() != nullptr) {
        return hcur;
    }
    return g_orig_set_cursor ? g_orig_set_cursor(hcur) : nullptr;
}

BOOL WINAPI detour_get_cursor_pos(LPPOINT lp_point) {
    if (lp_point != nullptr) {
        if (auto *h = g_rd_hook.load(std::memory_order_acquire); h != nullptr && h->is_window_hidden()) {
            return h->get_synthetic_cursor_screen_pos(*lp_point) ? TRUE : FALSE;
        }
    }
    return g_orig_get_cursor_pos ? g_orig_get_cursor_pos(lp_point) : FALSE;
}

UINT WINAPI detour_get_raw_input_data(
    HRAWINPUT h_raw_input, UINT ui_command, LPVOID p_data, PUINT pcb_size, UINT cb_size_header
) {
    if (auto *h = g_rd_hook.load(std::memory_order_acquire); h != nullptr && h->is_window_hidden()) {
        return static_cast<UINT>(-1);
    }
    return g_orig_get_raw_input_data
        ? g_orig_get_raw_input_data(h_raw_input, ui_command, p_data, pcb_size, cb_size_header)
        : static_cast<UINT>(-1);
}

HWND WINAPI detour_set_focus(HWND hwnd) {
    if (auto *h = g_rd_hook.load(std::memory_order_acquire); h != nullptr && h->is_window_hidden()) {
        return hwnd;
    }
    return g_orig_set_focus ? g_orig_set_focus(hwnd) : nullptr;
}

DXGI_FORMAT resolve_depth_srv_format(DXGI_FORMAT res_fmt, DXGI_FORMAT dsv_fmt) noexcept {
    switch (res_fmt) {
        case DXGI_FORMAT_R32_TYPELESS:
        case DXGI_FORMAT_D32_FLOAT:
            return DXGI_FORMAT_R32_FLOAT;
        case DXGI_FORMAT_R24G8_TYPELESS:
        case DXGI_FORMAT_D24_UNORM_S8_UINT:
            return DXGI_FORMAT_R24_UNORM_X8_TYPELESS;
        case DXGI_FORMAT_R32G8X24_TYPELESS:
        case DXGI_FORMAT_D32_FLOAT_S8X24_UINT:
            return DXGI_FORMAT_R32_FLOAT_X8X24_TYPELESS;
        case DXGI_FORMAT_R16_TYPELESS:
        case DXGI_FORMAT_D16_UNORM:
            return DXGI_FORMAT_R16_UNORM;
        default:
            break;
    }
    switch (dsv_fmt) {
        case DXGI_FORMAT_D32_FLOAT:            return DXGI_FORMAT_R32_FLOAT;
        case DXGI_FORMAT_D24_UNORM_S8_UINT:    return DXGI_FORMAT_R24_UNORM_X8_TYPELESS;
        case DXGI_FORMAT_D32_FLOAT_S8X24_UINT: return DXGI_FORMAT_R32_FLOAT_X8X24_TYPELESS;
        case DXGI_FORMAT_D16_UNORM:            return DXGI_FORMAT_R16_UNORM;
        default:                               return DXGI_FORMAT_UNKNOWN;
    }
}

DXGI_FORMAT resolve_depth_typeless_format(DXGI_FORMAT res_fmt, DXGI_FORMAT dsv_fmt) noexcept {
    switch (res_fmt) {
        case DXGI_FORMAT_R32_TYPELESS:
        case DXGI_FORMAT_D32_FLOAT:            return DXGI_FORMAT_R32_TYPELESS;
        case DXGI_FORMAT_R24G8_TYPELESS:
        case DXGI_FORMAT_D24_UNORM_S8_UINT:    return DXGI_FORMAT_R24G8_TYPELESS;
        case DXGI_FORMAT_R32G8X24_TYPELESS:
        case DXGI_FORMAT_D32_FLOAT_S8X24_UINT: return DXGI_FORMAT_R32G8X24_TYPELESS;
        case DXGI_FORMAT_R16_TYPELESS:
        case DXGI_FORMAT_D16_UNORM:            return DXGI_FORMAT_R16_TYPELESS;
        default: break;
    }
    switch (dsv_fmt) {
        case DXGI_FORMAT_D32_FLOAT:            return DXGI_FORMAT_R32_TYPELESS;
        case DXGI_FORMAT_D24_UNORM_S8_UINT:    return DXGI_FORMAT_R24G8_TYPELESS;
        case DXGI_FORMAT_D32_FLOAT_S8X24_UINT: return DXGI_FORMAT_R32G8X24_TYPELESS;
        case DXGI_FORMAT_D16_UNORM:            return DXGI_FORMAT_R16_TYPELESS;
        default:                               return res_fmt;
    }
}

LRESULT CALLBACK detour_game_wndproc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    auto *h = g_rd_hook.load(std::memory_order_acquire);
    if (h != nullptr) {
        return h->handle_wndproc(hwnd, msg, wp, lp);
    }
    return DefWindowProcW(hwnd, msg, wp, lp);
}

inline uint32_t align_up_u32(uint32_t v, uint32_t a) noexcept {
    return (v + a - 1u) & ~(a - 1u);
}

/* Discovers live process-wide VMT addresses of Present(8), Present1(22), ResizeBuffers(13),
 * ExecuteCommandLists(10), Device::CreateDepthStencilView(21), CmdList::ResourceBarrier(26),
 * CmdList::OMSetRenderTargets(46), and CmdList::ClearDepthStencilView(47). */
bool discover_d3d12_dxgi_vmt_addrs(
    uintptr_t &out_present,
    uintptr_t &out_present1,
    uintptr_t &out_resize,
    uintptr_t &out_exec_lists,
    uintptr_t &out_create_dsv,
    uintptr_t &out_create_rtv,
    uintptr_t &out_res_barrier,
    uintptr_t &out_om_set_rt,
    uintptr_t &out_clear_dsv,
    std::string &err_out
) {
    out_present = 0;
    out_present1 = 0;
    out_resize = 0;
    out_exec_lists = 0;
    out_create_dsv = 0;
    out_create_rtv = 0;
    out_res_barrier = 0;
    out_om_set_rt = 0;
    out_clear_dsv = 0;

    HWND dummy_hwnd = CreateWindowExW(
        0, L"STATIC", L"MarrowDummyDxgi", WS_OVERLAPPEDWINDOW,
        0, 0, 100, 100, nullptr, nullptr, GetModuleHandleW(nullptr), nullptr
    );
    if (dummy_hwnd == nullptr) {
        err_out = "CreateWindowExW failed for dummy DXGI window";
        return false;
    }

    Microsoft::WRL::ComPtr<IDXGIFactory4> factory;
    if (FAILED(CreateDXGIFactory1(IID_PPV_ARGS(&factory)))) {
        DestroyWindow(dummy_hwnd);
        err_out = "CreateDXGIFactory1 failed";
        return false;
    }

    Microsoft::WRL::ComPtr<ID3D12Device> dev;
    if (FAILED(D3D12CreateDevice(nullptr, D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(&dev)))) {
        Microsoft::WRL::ComPtr<IDXGIAdapter> warp;
        if (FAILED(factory->EnumWarpAdapter(IID_PPV_ARGS(&warp))) ||
            FAILED(D3D12CreateDevice(warp.Get(), D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(&dev)))) {
            DestroyWindow(dummy_hwnd);
            err_out = "D3D12CreateDevice failed (hardware + WARP)";
            return false;
        }
    }

    D3D12_COMMAND_QUEUE_DESC qd{};
    qd.Type = D3D12_COMMAND_LIST_TYPE_DIRECT;
    Microsoft::WRL::ComPtr<ID3D12CommandQueue> queue;
    if (FAILED(dev->CreateCommandQueue(&qd, IID_PPV_ARGS(&queue)))) {
        DestroyWindow(dummy_hwnd);
        err_out = "CreateCommandQueue failed for dummy D3D12 queue";
        return false;
    }

    DXGI_SWAP_CHAIN_DESC1 scd{};
    scd.Width = 64;
    scd.Height = 64;
    scd.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    scd.SampleDesc.Count = 1;
    scd.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
    scd.BufferCount = 2;
    scd.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;

    Microsoft::WRL::ComPtr<IDXGISwapChain1> sc1;
    if (FAILED(factory->CreateSwapChainForHwnd(queue.Get(), dummy_hwnd, &scd, nullptr, nullptr, &sc1))) {
        DestroyWindow(dummy_hwnd);
        err_out = "CreateSwapChainForHwnd failed for dummy swapchain";
        return false;
    }

    void **sc_vt  = *reinterpret_cast<void ***>(sc1.Get());
    void **q_vt   = *reinterpret_cast<void ***>(queue.Get());
    void **dev_vt = *reinterpret_cast<void ***>(dev.Get());
    out_present    = reinterpret_cast<uintptr_t>(sc_vt[8]);
    out_present1   = reinterpret_cast<uintptr_t>(sc_vt[22]);
    out_resize     = reinterpret_cast<uintptr_t>(sc_vt[13]);
    out_exec_lists = reinterpret_cast<uintptr_t>(q_vt[10]);
    out_create_dsv = reinterpret_cast<uintptr_t>(dev_vt[21]);
    out_create_rtv = reinterpret_cast<uintptr_t>(dev_vt[20]);

    Microsoft::WRL::ComPtr<ID3D12CommandAllocator> dummy_alloc;
    Microsoft::WRL::ComPtr<ID3D12GraphicsCommandList> dummy_cl;
    if (SUCCEEDED(dev->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&dummy_alloc))) &&
        SUCCEEDED(dev->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT, dummy_alloc.Get(), nullptr, IID_PPV_ARGS(&dummy_cl)))) {
        void **cl_vt = *reinterpret_cast<void ***>(dummy_cl.Get());
        out_res_barrier = reinterpret_cast<uintptr_t>(cl_vt[26]);
        out_om_set_rt   = reinterpret_cast<uintptr_t>(cl_vt[46]);
        out_clear_dsv   = reinterpret_cast<uintptr_t>(cl_vt[47]);
        dummy_cl->Close();
    }

    dummy_cl.Reset();
    dummy_alloc.Reset();
    sc1.Reset();
    queue.Reset();
    dev.Reset();
    factory.Reset();
    DestroyWindow(dummy_hwnd);
    return (out_present != 0 && out_present1 != 0 && out_resize != 0 && out_exec_lists != 0);
}

} /* namespace */

RenderDragonD3D12Hook::~RenderDragonD3D12Hook() {
    uninstall();
}

void RenderDragonD3D12Hook::log_msg(const std::string &s) const {
    if (cb_.on_log) {
        cb_.on_log(s);
    } else {
        std::fprintf(stderr, "[marrow-rd-d3d12] %s\n", s.c_str());
    }
}

bool RenderDragonD3D12Hook::install(RenderDragonHookCallbacks callbacks, std::string &err_out) {
    if (installed_.load(std::memory_order_acquire)) return true;
    cb_ = std::move(callbacks);

    uintptr_t present_addr = 0;
    uintptr_t present1_addr = 0;
    uintptr_t resize_addr = 0;
    uintptr_t exec_addr = 0;
    uintptr_t create_dsv_addr = 0;
    uintptr_t create_rtv_addr = 0;
    uintptr_t res_barrier_addr = 0;
    uintptr_t om_set_rt_addr = 0;
    uintptr_t clear_dsv_addr = 0;
    if (!discover_d3d12_dxgi_vmt_addrs(present_addr, present1_addr, resize_addr, exec_addr,
                                       create_dsv_addr, create_rtv_addr, res_barrier_addr, om_set_rt_addr, clear_dsv_addr, err_out)) {
        return false;
    }

    g_rd_hook.store(this, std::memory_order_release);

    std::string herr;
    if (!hooks_.install_inline(exec_addr, reinterpret_cast<uintptr_t>(&detour_exec_cmd_lists),
                               reinterpret_cast<uintptr_t *>(&g_orig_exec_cmd_lists), herr)) {
        err_out = "Failed to hook ID3D12CommandQueue::ExecuteCommandLists: " + herr;
        g_rd_hook.store(nullptr, std::memory_order_release);
        return false;
    }
    if (!hooks_.install_inline(present_addr, reinterpret_cast<uintptr_t>(&detour_present),
                               reinterpret_cast<uintptr_t *>(&g_orig_present), herr)) {
        err_out = "Failed to hook IDXGISwapChain::Present: " + herr;
        hooks_.uninstall_all();
        g_rd_hook.store(nullptr, std::memory_order_release);
        return false;
    }
    if (present1_addr != present_addr) {
        if (!hooks_.install_inline(present1_addr, reinterpret_cast<uintptr_t>(&detour_present1),
                                   reinterpret_cast<uintptr_t *>(&g_orig_present1), herr)) {
            log_msg("Warning: IDXGISwapChain1::Present1 hook skipped: " + herr);
        }
    }
    if (!hooks_.install_inline(resize_addr, reinterpret_cast<uintptr_t>(&detour_resize_buffers),
                               reinterpret_cast<uintptr_t *>(&g_orig_resize_buffers), herr)) {
        err_out = "Failed to hook IDXGISwapChain::ResizeBuffers: " + herr;
        hooks_.uninstall_all();
        g_rd_hook.store(nullptr, std::memory_order_release);
        return false;
    }
    /* Optional live depth-buffer capture hooks (gracefully degrade if prologue unsupported). */
    bool depth_hooks_ok = true;
    if (create_dsv_addr != 0u &&
        !hooks_.install_inline(create_dsv_addr, reinterpret_cast<uintptr_t>(&detour_create_dsv),
                               reinterpret_cast<uintptr_t *>(&g_orig_create_dsv), herr)) {
        log_msg("Warning: CreateDepthStencilView hook skipped: " + herr);
        depth_hooks_ok = false;
    }
    if (create_rtv_addr != 0u &&
        !hooks_.install_inline(create_rtv_addr, reinterpret_cast<uintptr_t>(&detour_create_rtv),
                               reinterpret_cast<uintptr_t *>(&g_orig_create_rtv), herr)) {
        log_msg("Warning: CreateRenderTargetView hook skipped: " + herr);
        depth_hooks_ok = false;
    }
    if (depth_hooks_ok && om_set_rt_addr != 0u &&
        !hooks_.install_inline(om_set_rt_addr, reinterpret_cast<uintptr_t>(&detour_om_set_rt),
                               reinterpret_cast<uintptr_t *>(&g_orig_om_set_rt), herr)) {
        log_msg("Warning: OMSetRenderTargets hook skipped: " + herr);
        depth_hooks_ok = false;
    }
    if (depth_hooks_ok && clear_dsv_addr != 0u &&
        !hooks_.install_inline(clear_dsv_addr, reinterpret_cast<uintptr_t>(&detour_clear_dsv),
                               reinterpret_cast<uintptr_t *>(&g_orig_clear_dsv), herr)) {
        log_msg("Warning: ClearDepthStencilView hook skipped: " + herr);
    }
    if (depth_hooks_ok && res_barrier_addr != 0u &&
        !hooks_.install_inline(res_barrier_addr, reinterpret_cast<uintptr_t>(&detour_res_barrier),
                               reinterpret_cast<uintptr_t *>(&g_orig_res_barrier), herr)) {
        log_msg("Warning: ResourceBarrier hook skipped: " + herr);
    }

    /* Hidden-window desktop cursor & focus isolation hooks (pass straight through when visible). */
    int u32_hooked = 0;
    if (HMODULE u32 = GetModuleHandleW(L"user32.dll")) {
        auto try_u32 = [&](const char *name, uintptr_t detour, void *orig_ptr_out) {
            if (FARPROC fp = GetProcAddress(u32, name)) {
                std::string uerr;
                if (hooks_.install_inline(reinterpret_cast<uintptr_t>(fp), detour,
                                          reinterpret_cast<uintptr_t *>(orig_ptr_out), uerr)) {
                    ++u32_hooked;
                } else {
                    log_msg(std::string("Warning: user32!") + name + " hook skipped: " + uerr);
                }
            }
        };
        try_u32("SetCursorPos",    reinterpret_cast<uintptr_t>(&detour_set_cursor_pos),    &g_orig_set_cursor_pos);
        try_u32("ClipCursor",      reinterpret_cast<uintptr_t>(&detour_clip_cursor),       &g_orig_clip_cursor);
        try_u32("ShowCursor",      reinterpret_cast<uintptr_t>(&detour_show_cursor),       &g_orig_show_cursor);
        try_u32("SetCapture",      reinterpret_cast<uintptr_t>(&detour_set_capture),       &g_orig_set_capture);
        try_u32("SetCursor",       reinterpret_cast<uintptr_t>(&detour_set_cursor),        &g_orig_set_cursor);
        try_u32("GetCursorPos",    reinterpret_cast<uintptr_t>(&detour_get_cursor_pos),    &g_orig_get_cursor_pos);
        try_u32("GetRawInputData", reinterpret_cast<uintptr_t>(&detour_get_raw_input_data), &g_orig_get_raw_input_data);
        try_u32("SetFocus",        reinterpret_cast<uintptr_t>(&detour_set_focus),         &g_orig_set_focus);
    }

    installed_.store(true, std::memory_order_release);
    log_msg("Installed DXGI Present + Present1 + ResizeBuffers + D3D12 ExecuteCommandLists + Depth + User32 cursor isolation hooks (" +
            std::to_string(u32_hooked) + "/8)");
    return true;
}

void RenderDragonD3D12Hook::uninstall() noexcept {
    if (!installed_.exchange(false, std::memory_order_acq_rel)) {
        return;
    }
    window_hidden_desired_.store(false, std::memory_order_release);
    g_rd_hook.store(nullptr, std::memory_order_release);
    tap_.detach();
    input_gate_.uninstall();
    hooks_.uninstall_all();
    g_orig_present = nullptr;
    g_orig_present1 = nullptr;
    g_orig_resize_buffers = nullptr;
    g_orig_exec_cmd_lists = nullptr;
    g_orig_set_cursor_pos = nullptr;
    g_orig_clip_cursor = nullptr;
    g_orig_show_cursor = nullptr;
    g_orig_set_capture = nullptr;
    g_orig_set_cursor = nullptr;
    g_orig_get_cursor_pos = nullptr;
    g_orig_get_raw_input_data = nullptr;
    g_orig_set_focus = nullptr;

    std::lock_guard<std::mutex> lk(mu_);
    if (game_hwnd_ != nullptr && orig_wndproc_ != nullptr) {
        if (window_hidden_applied_.load(std::memory_order_acquire) && saved_window_style_) {
            SetLayeredWindowAttributes(game_hwnd_, 0, 255, LWA_ALPHA);
            SetWindowLongPtrW(game_hwnd_, GWL_EXSTYLE, saved_ex_style_);
            SetWindowPos(game_hwnd_, HWND_TOP, 0, 0, 0, 0,
                         SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_FRAMECHANGED);
            window_hidden_applied_.store(false, std::memory_order_release);
        }
        SetWindowLongPtrW(game_hwnd_, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(orig_wndproc_));
        orig_wndproc_ = nullptr;
        game_hwnd_ = nullptr;
        game_hwnd_atomic_.store(nullptr, std::memory_order_release);
    }
    wait_for_gpu_locked();
    release_backbuffer_resources();
    cmd_list_.Reset();
    scene_list_.Reset();
    scene_alloc_.Reset();
    scene_rtv_heap_.Reset();
    scene_dsv_heap_.Reset();
    fence_.Reset();
    if (fence_event_ != nullptr) {
        CloseHandle(fence_event_);
        fence_event_ = nullptr;
    }
    live_device_ = nullptr;
    live_queue_.store(nullptr, std::memory_order_release);
    live_swapchain_ = nullptr;
    attached_.store(false, std::memory_order_release);
}

std::vector<uint8_t> RenderDragonD3D12Hook::latest_screenshot_png() const {
    std::lock_guard<std::mutex> lk(shot_mu_);
    return last_screenshot_png_;
}

HWND RenderDragonD3D12Hook::game_hwnd() const noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    return game_hwnd_;
}

void RenderDragonD3D12Hook::set_window_hidden(bool hidden) noexcept {
    window_hidden_desired_.store(hidden, std::memory_order_release);
    input_gate_.set_hidden(hidden);
    HWND hwnd = game_hwnd();
    if (hwnd != nullptr && IsWindow(hwnd)) {
        PostMessageW(hwnd, kWmMarrowControl, kMarrowCtlSetHidden, hidden ? 1 : 0);
    }
}

void RenderDragonD3D12Hook::apply_window_hidden_ui_thread(HWND hwnd, bool hide) noexcept {
    if (hwnd == nullptr || !IsWindow(hwnd)) return;
    if (hide) {
        if (!saved_window_style_) {
            saved_ex_style_ = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            saved_window_style_ = true;
        }
        const LONG_PTR hidden_ex =
            (saved_ex_style_ & ~static_cast<LONG_PTR>(WS_EX_APPWINDOW))
            | static_cast<LONG_PTR>(WS_EX_LAYERED | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_TRANSPARENT);
        SetWindowLongPtrW(hwnd, GWL_EXSTYLE, hidden_ex);
        SetLayeredWindowAttributes(hwnd, 0, 0, LWA_ALPHA);
        if (IsIconic(hwnd)) {
            ShowWindow(hwnd, SW_SHOWNOACTIVATE);
        }
        SetWindowPos(hwnd, HWND_BOTTOM, 0, 0, 0, 0,
                     SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_FRAMECHANGED);
        /* Immediately release any desktop cursor clip or mouse capture already held by Bedrock. */
        if (g_orig_clip_cursor != nullptr) {
            g_orig_clip_cursor(nullptr);
        } else {
            ClipCursor(nullptr);
        }
        ReleaseCapture();
        window_hidden_applied_.store(true, std::memory_order_release);
        /* Keep Bedrock believing it is active/focused so it does not auto-pause in-world. */
        if (orig_wndproc_ != nullptr) {
            CallWindowProcW(orig_wndproc_, hwnd, WM_ACTIVATEAPP, TRUE, 0);
            CallWindowProcW(orig_wndproc_, hwnd, WM_ACTIVATE, WA_ACTIVE, 0);
            CallWindowProcW(orig_wndproc_, hwnd, WM_SETFOCUS, 0, 0);
        }
        log_msg("Window hidden (WS_EX_LAYERED alpha=0 + WS_EX_TOOLWINDOW + cursor-grab isolated + focus-loss suppressed)");
    } else {
        if (saved_window_style_) {
            SetLayeredWindowAttributes(hwnd, 0, 255, LWA_ALPHA);
            SetWindowLongPtrW(hwnd, GWL_EXSTYLE, saved_ex_style_);
            SetWindowPos(hwnd, HWND_TOP, 0, 0, 0, 0,
                         SWP_NOMOVE | SWP_NOSIZE | SWP_FRAMECHANGED | SWP_SHOWWINDOW);
        }
        window_hidden_applied_.store(false, std::memory_order_release);
        log_msg("Window restored to visible");
    }
}

void RenderDragonD3D12Hook::set_cursor_free(bool free) noexcept {
    if (cursor_free_.exchange(free, std::memory_order_acq_rel) == free) return;
    input_gate_.set_captured(free);
    HWND hwnd = game_hwnd_atomic_.load(std::memory_order_acquire);
    if (hwnd != nullptr && IsWindow(hwnd)) PostMessageW(hwnd, kWmMarrowControl, kMarrowCtlSetCursorFree, free ? 1 : 0);
}

void RenderDragonD3D12Hook::apply_cursor_free_ui_thread(HWND hwnd, bool free) noexcept {
    /* Windows counts ShowCursor calls per thread. Undo exactly what was done, so the game finds its own count again. */
    const auto show = g_orig_show_cursor != nullptr ? g_orig_show_cursor : &ShowCursor;
    if (free && !is_window_hidden()) {
        if (g_orig_clip_cursor != nullptr) g_orig_clip_cursor(nullptr);
        else ClipCursor(nullptr);
        ReleaseCapture();
        while (cursor_shows_ < 32) {
            ++cursor_shows_;
            if (show(TRUE) >= 0) break;
        }
        const HCURSOR arrow = LoadCursorW(nullptr, reinterpret_cast<LPCWSTR>(IDC_ARROW));
        if (g_orig_set_cursor != nullptr) g_orig_set_cursor(arrow);
        else SetCursor(arrow);
    } else {
        for (; cursor_shows_ > 0; --cursor_shows_) show(FALSE);
        /* The game locks the cursor in again when it is told that it has the focus. */
        if (!free && !is_window_hidden() && GetForegroundWindow() == hwnd && orig_wndproc_ != nullptr) {
            CallWindowProcW(orig_wndproc_, hwnd, WM_SETFOCUS, 0, 0);
        }
    }
}

bool RenderDragonD3D12Hook::post_synthetic_key(uint32_t vk, int action) noexcept {
    HWND hwnd = game_hwnd();
    if (hwnd == nullptr || !IsWindow(hwnd) || vk == 0u) return false;
    UINT sc = MapVirtualKeyW(vk, MAPVK_VK_TO_VSC);
    bool ext = (vk == VK_LEFT || vk == VK_RIGHT || vk == VK_UP || vk == VK_DOWN ||
                vk == VK_INSERT || vk == VK_DELETE || vk == VK_HOME || vk == VK_END ||
                vk == VK_PRIOR || vk == VK_NEXT || vk == VK_RCONTROL || vk == VK_RMENU);
    LPARAM lp_down = static_cast<LPARAM>(1u | ((sc & 0xFFu) << 16u) | (ext ? (1u << 24u) : 0u));
    LPARAM lp_up   = static_cast<LPARAM>(1u | ((sc & 0xFFu) << 16u) | (ext ? (1u << 24u) : 0u) | (1u << 30u) | (1u << 31u));
    if (action == 1) {
        return PostMessageW(hwnd, WM_KEYDOWN, static_cast<WPARAM>(vk), lp_down) != FALSE;
    }
    if (action == 2) {
        return PostMessageW(hwnd, WM_KEYUP, static_cast<WPARAM>(vk), lp_up) != FALSE;
    }
    bool ok1 = PostMessageW(hwnd, WM_KEYDOWN, static_cast<WPARAM>(vk), lp_down) != FALSE;
    bool ok2 = PostMessageW(hwnd, WM_KEYUP, static_cast<WPARAM>(vk), lp_up) != FALSE;
    return ok1 && ok2;
}

bool RenderDragonD3D12Hook::post_synthetic_char(uint32_t codepoint) noexcept {
    HWND hwnd = game_hwnd();
    if (hwnd == nullptr || !IsWindow(hwnd) || codepoint == 0u || codepoint > 0x10FFFFu) return false;
    if (codepoint > 0xFFFFu) { /* two halves, as Windows sends it */
        const uint32_t v = codepoint - 0x10000u;
        return PostMessageW(hwnd, WM_CHAR, 0xD800u + (v >> 10u), 1) != FALSE &&
               PostMessageW(hwnd, WM_CHAR, 0xDC00u + (v & 0x3FFu), 1) != FALSE;
    }
    return PostMessageW(hwnd, WM_CHAR, static_cast<WPARAM>(codepoint), 1) != FALSE;
}

bool RenderDragonD3D12Hook::post_synthetic_scroll(int32_t px, int32_t py, float notches) noexcept {
    HWND hwnd = game_hwnd();
    if (hwnd == nullptr || !IsWindow(hwnd)) return false;
    POINT at{px, py};
    ClientToScreen(hwnd, &at); /* unlike the other mouse messages, this one has screen coordinates */
    const int delta = static_cast<int>(std::lround(std::clamp(notches, -100.0f, 100.0f) * WHEEL_DELTA));
    return PostMessageW(hwnd, WM_MOUSEWHEEL, MAKEWPARAM(0, static_cast<WORD>(static_cast<SHORT>(delta))),
                        MAKELPARAM(at.x, at.y)) != FALSE;
}

bool RenderDragonD3D12Hook::post_synthetic_mouse_move(int32_t px, int32_t py) noexcept {
    synthetic_cursor_x_.store(px, std::memory_order_relaxed);
    synthetic_cursor_y_.store(py, std::memory_order_relaxed);
    HWND hwnd = game_hwnd();
    if (hwnd == nullptr || !IsWindow(hwnd)) return false;
    if (POINT at{}; get_synthetic_cursor_screen_pos(at)) input_gate_.set_cursor(at.x, at.y);
    LPARAM lp = MAKELPARAM(px, py);
    return PostMessageW(hwnd, WM_MOUSEMOVE, 0, lp) != FALSE;
}

bool RenderDragonD3D12Hook::post_synthetic_look(int dx, int dy) noexcept {
    if (!is_window_hidden() || !input_gate_.installed()) return false;
    input_gate_.move_mouse(dx, dy);
    return true;
}

bool RenderDragonD3D12Hook::post_synthetic_click(
    int32_t px, int32_t py, int button, int action, bool move_first, bool feed_game_input
) noexcept {
    if (move_first) {
        synthetic_cursor_x_.store(px, std::memory_order_relaxed);
        synthetic_cursor_y_.store(py, std::memory_order_relaxed);
    }
    HWND hwnd = game_hwnd();
    if (hwnd == nullptr || !IsWindow(hwnd)) return false;
    LPARAM lp = MAKELPARAM(px, py);
    UINT down_msg = (button == 1) ? WM_RBUTTONDOWN : (button == 2 ? WM_MBUTTONDOWN : WM_LBUTTONDOWN);
    UINT up_msg   = (button == 1) ? WM_RBUTTONUP   : (button == 2 ? WM_MBUTTONUP   : WM_LBUTTONUP);
    WPARAM wp_btn = (button == 1) ? MK_RBUTTON     : (button == 2 ? MK_MBUTTON     : MK_LBUTTON);
    if (move_first) {
        if (POINT at{}; get_synthetic_cursor_screen_pos(at)) input_gate_.set_cursor(at.x, at.y);
        PostMessageW(hwnd, WM_MOUSEMOVE, 0, lp);
    }
    /* The game reads the buttons from GameInput; the messages are for Marrow's own screens. */
    if (feed_game_input) {
        const uint32_t mask = (button == 1) ? 2u : (button == 2 ? 4u : 1u);
        if (action != 2) input_gate_.press_button(mask, true);
        if (action != 1) input_gate_.press_button(mask, false);
    }
    if (action == 1) {
        return PostMessageW(hwnd, down_msg, wp_btn, lp) != FALSE;
    }
    if (action == 2) {
        return PostMessageW(hwnd, up_msg, 0, lp) != FALSE;
    }
    bool ok1 = PostMessageW(hwnd, down_msg, wp_btn, lp) != FALSE;
    bool ok2 = PostMessageW(hwnd, up_msg, 0, lp) != FALSE;
    return ok1 && ok2;
}

bool RenderDragonD3D12Hook::post_close_window() noexcept {
    HWND hwnd = game_hwnd();
    if (hwnd == nullptr || !IsWindow(hwnd)) return false;
    return PostMessageW(hwnd, WM_CLOSE, 0, 0) != FALSE;
}

bool RenderDragonD3D12Hook::get_synthetic_cursor_screen_pos(POINT &out_pt) const noexcept {
    int32_t sx = synthetic_cursor_x_.load(std::memory_order_relaxed);
    int32_t sy = synthetic_cursor_y_.load(std::memory_order_relaxed);
    HWND hwnd = game_hwnd_atomic_.load(std::memory_order_acquire);
    if (sx < 0 || sy < 0) {
        int32_t cw = client_w_atomic_.load(std::memory_order_relaxed);
        int32_t ch = client_h_atomic_.load(std::memory_order_relaxed);
        sx = (cw > 0) ? (cw / 2) : 640;
        sy = (ch > 0) ? (ch / 2) : 360;
    }
    POINT pt{static_cast<LONG>(sx), static_cast<LONG>(sy)};
    if (hwnd != nullptr && IsWindow(hwnd)) {
        ClientToScreen(hwnd, &pt);
    }
    out_pt = pt;
    return true;
}

void RenderDragonD3D12Hook::wait_for_gpu_locked() noexcept {
    ID3D12CommandQueue *q = live_queue_.load(std::memory_order_acquire);
    if (q == nullptr || !fence_ || fence_event_ == nullptr) return;
    const uint64_t v = ++fence_value_;
    if (SUCCEEDED(q->Signal(fence_.Get(), v))) {
        if (fence_->GetCompletedValue() < v) {
            if (SUCCEEDED(fence_->SetEventOnCompletion(v, fence_event_))) {
                WaitForSingleObject(fence_event_, 5000);
            }
        }
    }
}

void RenderDragonD3D12Hook::wait_for_last_frame_locked() noexcept {
    if (!fence_ || fence_event_ == nullptr || fence_->GetCompletedValue() >= frame_fence_value_) return;
    if (SUCCEEDED(fence_->SetEventOnCompletion(frame_fence_value_, fence_event_))) {
        WaitForSingleObject(fence_event_, 5000);
    }
}

void RenderDragonD3D12Hook::release_backbuffer_resources() noexcept {
    backbuffers_.clear();
    allocs_.clear();
    rtv_heap_.Reset();
    revz_depth_tex_.Reset();
    depth_copy_.Reset();
    logged_scene_ = false;
    buffer_count_ = 0;
}

bool RenderDragonD3D12Hook::rebuild_backbuffer_resources(IDXGISwapChain3 *sc3) {
    release_backbuffer_resources();
    if (live_device_ == nullptr || sc3 == nullptr) return false;

    DXGI_SWAP_CHAIN_DESC desc{};
    if (FAILED(sc3->GetDesc(&desc))) return false;
    width_ = desc.BufferDesc.Width;
    height_ = desc.BufferDesc.Height;
    format_ = desc.BufferDesc.Format;
    buffer_count_ = desc.BufferCount;
    client_w_atomic_.store(static_cast<int32_t>(width_), std::memory_order_relaxed);
    client_h_atomic_.store(static_cast<int32_t>(height_), std::memory_order_relaxed);
    if (buffer_count_ == 0u || width_ == 0u || height_ == 0u) return false;

    D3D12_DESCRIPTOR_HEAP_DESC hd{};
    hd.NumDescriptors = buffer_count_;
    hd.Type = D3D12_DESCRIPTOR_HEAP_TYPE_RTV;
    if (FAILED(live_device_->CreateDescriptorHeap(&hd, IID_PPV_ARGS(&rtv_heap_)))) {
        return false;
    }
    rtv_stride_ = live_device_->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_RTV);

    backbuffers_.resize(buffer_count_);
    allocs_.resize(buffer_count_);
    D3D12_CPU_DESCRIPTOR_HANDLE rtv = rtv_heap_->GetCPUDescriptorHandleForHeapStart();
    for (uint32_t i = 0; i < buffer_count_; ++i) {
        if (FAILED(sc3->GetBuffer(i, IID_PPV_ARGS(&backbuffers_[i])))) {
            release_backbuffer_resources();
            return false;
        }
        live_device_->CreateRenderTargetView(backbuffers_[i].Get(), nullptr, rtv);
        rtv.ptr += rtv_stride_;
        if (FAILED(live_device_->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&allocs_[i])))) {
            release_backbuffer_resources();
            return false;
        }
    }

    if (!cmd_list_) {
        if (FAILED(live_device_->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT,
                                                   allocs_[0].Get(), nullptr, IID_PPV_ARGS(&cmd_list_)))) {
            release_backbuffer_resources();
            return false;
        }
        cmd_list_->Close();
    }
    if (!fence_) {
        if (FAILED(live_device_->CreateFence(0, D3D12_FENCE_FLAG_NONE, IID_PPV_ARGS(&fence_)))) {
            release_backbuffer_resources();
            return false;
        }
        fence_event_ = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    }
    return true;
}

bool RenderDragonD3D12Hook::ensure_attached(IDXGISwapChain *sc) {
    if (d3d11_fallback_detected_.load(std::memory_order_acquire)) {
        return false;
    }
    std::lock_guard<std::mutex> lk(mu_);
    if (attached_.load(std::memory_order_acquire) && sc == live_swapchain_ && !backbuffers_.empty()) {
        return true;
    }
    std::string verr;
    if (!D3D12MrhiReplayer::verify_swapchain_is_d3d12(sc, verr)) {
        d3d11_fallback_detected_.store(true, std::memory_order_release);
        log_msg(verr);
        return false;
    }

    Microsoft::WRL::ComPtr<ID3D12Device> dev;
    if (FAILED(sc->GetDevice(IID_PPV_ARGS(&dev))) || !dev) return false;
    Microsoft::WRL::ComPtr<IDXGISwapChain3> sc3;
    if (FAILED(sc->QueryInterface(IID_PPV_ARGS(&sc3))) || !sc3) return false;

    ID3D12CommandQueue *q = live_queue_.load(std::memory_order_acquire);
    if (q == nullptr) q = find_queue_of_locked(sc3.Get());
    if (q == nullptr) return false; /* not known yet: the next frame tells */
    live_queue_.store(q, std::memory_order_release);

    live_device_ = dev.Get();
    live_swapchain_ = sc;

    if (!rebuild_backbuffer_resources(sc3.Get())) {
        return false;
    }

    DXGI_SWAP_CHAIN_DESC desc{};
    if (SUCCEEDED(sc->GetDesc(&desc)) && desc.OutputWindow != nullptr && game_hwnd_ == nullptr) {
        game_hwnd_ = desc.OutputWindow;
        game_hwnd_atomic_.store(game_hwnd_, std::memory_order_release);
        orig_wndproc_ = reinterpret_cast<WNDPROC>(
            SetWindowLongPtrW(game_hwnd_, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(&detour_game_wndproc))
        );
        if (window_hidden_desired_.load(std::memory_order_acquire)) {
            PostMessageW(game_hwnd_, kWmMarrowControl, kMarrowCtlSetHidden, 1);
        }
    }

    attached_.store(true, std::memory_order_release);
    char msg[160]{};
    std::snprintf(msg, sizeof(msg), "Attached to live RenderDragon D3D12 swapchain (%ux%u, fmt=%u, bufs=%u)",
                  width_, height_, static_cast<unsigned>(format_), buffer_count_);
    log_msg(msg);

    if (cb_.on_attached) {
        try {
            cb_.on_attached(live_device_, q, game_hwnd_, width_, height_, format_);
        } catch (...) {
        }
    }
    return true;
}

/* The game has several direct queues and DXGI does not tell which one a swap chain presents on. It is the
 * one whose lists hand the swap chain's buffers over for presenting. */
void RenderDragonD3D12Hook::note_queue(ID3D12CommandQueue *queue, UINT num, ID3D12CommandList *const *lists) {
    if (queue->GetDesc().Type != D3D12_COMMAND_LIST_TYPE_DIRECT) return;
    t_last_queue = queue;
    std::lock_guard<std::mutex> lk(mu_);
    for (UINT i = 0; i < num; ++i) {
        const TapListRecord *rec = tap_.find_record(lists[i]);
        if (rec == nullptr) continue;
        for (const TapTransition &t : rec->transitions) {
            if (t.after == D3D12_RESOURCE_STATE_PRESENT) queue_of_target_[t.resource] = queue;
        }
        tap_.note_reset(static_cast<ID3D12GraphicsCommandList *>(lists[i])); /* its own Reset is not hooked yet */
    }
}

ID3D12CommandQueue *RenderDragonD3D12Hook::find_queue_of_locked(IDXGISwapChain3 *sc3) {
    DXGI_SWAP_CHAIN_DESC desc{};
    if (FAILED(sc3->GetDesc(&desc))) return nullptr;
    ID3D12CommandQueue *found = nullptr;
    for (UINT i = 0; i < desc.BufferCount && found == nullptr; ++i) {
        Microsoft::WRL::ComPtr<ID3D12Resource> buffer;
        if (FAILED(sc3->GetBuffer(i, IID_PPV_ARGS(&buffer)))) continue;
        const auto it = queue_of_target_.find(buffer.Get());
        if (it != queue_of_target_.end()) found = it->second;
    }
    if (found == nullptr && ++presents_without_queue_ >= 300u && t_last_queue != nullptr) {
        log_msg("Warning: the presenting queue is not certain, using the last one of the presenting thread");
        found = t_last_queue;
    }
    if (found != nullptr) {
        presents_without_queue_ = 0u;
        queue_of_target_.clear();
    }
    return found;
}

bool RenderDragonD3D12Hook::handle_execute_command_lists(
    ID3D12CommandQueue *queue, UINT num, ID3D12CommandList *const *lists
) {
    if (queue == nullptr || lists == nullptr || num == 0u) return false;
    if (!attached_.load(std::memory_order_acquire)) {
        note_queue(queue, num, lists);
        return false;
    }
    if (!tap_.is_attached() || queue != live_queue_.load(std::memory_order_acquire)) return false;

    std::lock_guard<std::mutex> lk(mu_);
    if (frame_stepped_ || width_ == 0u || height_ == 0u || g_orig_exec_cmd_lists == nullptr) return false;
    std::vector<const TapListRecord *> recs(num, nullptr);
    for (UINT i = 0; i < num; ++i) recs[i] = tap_.find_record(lists[i]);

    const ScenePlan plan = plan_scene_locked(recs);
    bool drew = false;
    if (plan.insert_before < num && plan.has_camera) {
        MarrowRecordingScope own;
        drew = record_scene_locked(plan);
        if (drew) {
            std::vector<ID3D12CommandList *> all(lists, lists + num);
            all.insert(all.begin() + static_cast<ptrdiff_t>(plan.insert_before), scene_list_.Get());
            g_orig_exec_cmd_lists(queue, static_cast<UINT>(all.size()), all.data());
            scene_passes_.fetch_add(1u, std::memory_order_relaxed);
        }
    }
    if (num > 1u && trace_armed_.exchange(false, std::memory_order_acq_rel)) write_trace_locked(recs, plan, drew);
    return drew;
}

void RenderDragonD3D12Hook::handle_om_set_render_targets(
    ID3D12GraphicsCommandList *cl, UINT num_rtv,
    const D3D12_CPU_DESCRIPTOR_HANDLE *rtvs, const D3D12_CPU_DESCRIPTOR_HANDLE *dsv
) {
    if (!tap_.is_attached()) {
        if (!attached_.load(std::memory_order_acquire) || cl->GetType() != D3D12_COMMAND_LIST_TYPE_DIRECT) return;
        std::string err;
        if (!tap_.attach(cl, err)) {
            log_msg("Warning: command list tap unavailable, mods cannot draw into the world: " + err);
            return;
        }
    }
    tap_.note_set_targets(cl, num_rtv, rtvs, dsv);
}

RenderDragonD3D12Hook::ScenePlan RenderDragonD3D12Hook::plan_scene_locked(
    const std::vector<const TapListRecord *> &recs
) {
    ScenePlan plan{};
    auto full_size = [&](const TapPass &p) {
        return p.color.resource != nullptr && p.depth.resource != nullptr && p.color.width == width_ &&
               p.color.height == height_ && p.depth.width == width_ && p.depth.height == height_;
    };

    /* 1. Which camera was this frame drawn with? */
    std::array<GdkCameraSample, 16> cams{};
    const size_t num_cams = cb_.on_recent_cameras ? cb_.on_recent_cameras(cams.data(), cams.size()) : 0u;
    if (num_cams == 0u || !cams[0].valid) return plan;
    std::vector<uint64_t> vas;
    for (const TapListRecord *r : recs) {
        if (r == nullptr) continue;
        for (const TapPass &p : r->passes) {
            if (full_size(p)) vas.insert(vas.end(), p.cbvs, p.cbvs + p.num_cbvs);
        }
    }
    const int cam_idx = camera_reader_.match(vas, cams.data(), num_cams);
    plan.has_camera = true;
    plan.camera = cams[cam_idx >= 0 ? static_cast<size_t>(cam_idx) : 0u];
    plan.camera_age = cam_idx;

    /* 2. Which target holds the world? The one whose draws use the world camera, else the depth
     *    buffer with the most samples (the UI is drawn first, into a 1x target of its own). */
    const TapPass *world = nullptr;
    bool world_certain = false;
    for (const TapListRecord *r : recs) {
        if (r == nullptr) continue;
        for (const TapPass &p : r->passes) {
            if (!full_size(p) || world_certain) continue;
            if (camera_reader_.located() && std::any_of(p.cbvs, p.cbvs + p.num_cbvs, [&](uint64_t va) {
                    return camera_reader_.is_world_buffer(va, cams.data(), num_cams);
                })) {
                world = &p;
                world_certain = true;
            } else if (p.clears_depth && (world == nullptr || p.depth.samples >= world->depth.samples)) {
                world = &p;
            }
        }
    }
    if (world == nullptr) return plan;
    plan.color = world->color;
    plan.depth = world->depth;

    /* 3. The hand is drawn after the depth has been cleared a second time. Without a hand, stop before
     *    the UI texture is composited onto the world, else before the world is resolved. */
    size_t clears = 0u, ui_composite = SIZE_MAX, resolve = SIZE_MAX, hand = SIZE_MAX;
    bool hand_list_drew = false;
    for (size_t i = 0; i < recs.size(); ++i) {
        if (recs[i] == nullptr) continue;
        for (const TapPass &p : recs[i]->passes) {
            if (!p.clears_depth || p.depth.resource != plan.depth.resource) continue;
            if (clears++ == 0u) plan.forward_z = p.clear_depth >= 0.5f;
            else if (hand == SIZE_MAX) {
                hand = i;
                hand_list_drew = p.drew_before_clear;
            }
        }
        if (clears == 0u) continue;
        for (const TapTransition &t : recs[i]->transitions) {
            if (t.before != D3D12_RESOURCE_STATE_RENDER_TARGET) continue;
            if (t.resource == plan.color.resource) {
                if (resolve == SIZE_MAX) resolve = i;
            } else if (ui_composite == SIZE_MAX && (t.after & D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE) != 0) {
                ui_composite = i;
            }
        }
    }
    if (hand != SIZE_MAX && !hand_list_drew) {
        plan.insert_before = hand;
        plan.anchor = "hand";
    } else if (ui_composite != SIZE_MAX) {
        plan.insert_before = ui_composite;
        plan.anchor = "ui";
    } else if (resolve != SIZE_MAX) {
        plan.insert_before = resolve;
        plan.anchor = "resolve";
    } else if (clears > 0u && recs.size() > 1u && !logged_no_anchor_) {
        logged_no_anchor_ = true;
        log_msg("Warning: no place found in the frame for mod world drawing");
    }

    /* 4. Resource states where our list starts. */
    for (size_t i = 0; i < std::min(plan.insert_before, recs.size()); ++i) {
        if (recs[i] == nullptr) continue;
        for (const TapTransition &t : recs[i]->transitions) {
            if (t.resource == plan.color.resource) plan.color_state = t.after;
            if (t.resource == plan.depth.resource) plan.depth_state = t.after;
        }
    }
    return plan;
}

static D3D12_RESOURCE_BARRIER transition_barrier(ID3D12Resource *r, D3D12_RESOURCE_STATES a, D3D12_RESOURCE_STATES b) {
    D3D12_RESOURCE_BARRIER rb{};
    rb.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    rb.Transition = {r, D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES, a, b};
    return rb;
}

/* Makes a Reverse-Z copy of the scene depth that shaders can read. `plan.depth` is in DEPTH_WRITE here. */
ID3D12Resource *RenderDragonD3D12Hook::resolve_depth_locked(const ScenePlan &plan) {
    const DXGI_FORMAT srv_fmt = resolve_depth_srv_format(plan.depth.res_format, plan.depth.view_format);
    const DXGI_FORMAT typeless = resolve_depth_typeless_format(plan.depth.res_format, plan.depth.view_format);
    if (!cb_.on_resolve_depth || srv_fmt == DXGI_FORMAT_UNKNOWN) return nullptr;
    D3D12_HEAP_PROPERTIES hp{};
    hp.Type = D3D12_HEAP_TYPE_DEFAULT;
    if (!revz_depth_tex_) {
        D3D12_RESOURCE_DESC rd{};
        rd.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
        rd.Width = width_;
        rd.Height = height_;
        rd.DepthOrArraySize = 1;
        rd.MipLevels = 1;
        rd.Format = DXGI_FORMAT_R32_FLOAT;
        rd.SampleDesc.Count = 1;
        rd.Flags = D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET;
        D3D12_CLEAR_VALUE cv{};
        cv.Format = DXGI_FORMAT_R32_FLOAT;
        if (FAILED(live_device_->CreateCommittedResource(&hp, D3D12_HEAP_FLAG_NONE, &rd,
                                                         D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, &cv,
                                                         IID_PPV_ARGS(&revz_depth_tex_)))) {
            return nullptr;
        }
    }
    D3D12_CPU_DESCRIPTOR_HANDLE rtv = scene_rtv_heap_->GetCPUDescriptorHandleForHeapStart();
    rtv.ptr += rtv_stride_;
    live_device_->CreateRenderTargetView(revz_depth_tex_.Get(), nullptr, rtv);

    /* Only a typeless texture without the "no shader access" flag can be read directly. */
    ID3D12Resource *src = plan.depth.resource;
    const bool readable = plan.depth.res_format == typeless &&
                          (plan.depth.flags & D3D12_RESOURCE_FLAG_DENY_SHADER_RESOURCE) == 0;
    if (!readable) {
        D3D12_RESOURCE_DESC cd = src->GetDesc();
        cd.Format = typeless;
        cd.Flags = D3D12_RESOURCE_FLAG_ALLOW_DEPTH_STENCIL;
        if (depth_copy_) {
            const D3D12_RESOURCE_DESC have = depth_copy_->GetDesc();
            if (have.Format != cd.Format || have.SampleDesc.Count != cd.SampleDesc.Count) depth_copy_.Reset();
        }
        if (!depth_copy_) {
            D3D12_CLEAR_VALUE cv{};
            cv.Format = plan.depth.view_format;
            cv.DepthStencil.Depth = plan.forward_z ? 1.0f : 0.0f;
            if (FAILED(live_device_->CreateCommittedResource(&hp, D3D12_HEAP_FLAG_NONE, &cd,
                                                             D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, &cv,
                                                             IID_PPV_ARGS(&depth_copy_)))) {
                return nullptr;
            }
        }
        const D3D12_RESOURCE_BARRIER pre[] = {
            transition_barrier(src, D3D12_RESOURCE_STATE_DEPTH_WRITE, D3D12_RESOURCE_STATE_COPY_SOURCE),
            transition_barrier(depth_copy_.Get(), D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, D3D12_RESOURCE_STATE_COPY_DEST)};
        const D3D12_RESOURCE_BARRIER post[] = {
            transition_barrier(src, D3D12_RESOURCE_STATE_COPY_SOURCE, D3D12_RESOURCE_STATE_DEPTH_WRITE),
            transition_barrier(depth_copy_.Get(), D3D12_RESOURCE_STATE_COPY_DEST, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE)};
        scene_list_->ResourceBarrier(2, pre);
        scene_list_->CopyResource(depth_copy_.Get(), src);
        scene_list_->ResourceBarrier(2, post);
        src = depth_copy_.Get();
    }
    D3D12_RESOURCE_BARRIER pre[] = {
        transition_barrier(revz_depth_tex_.Get(), D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, D3D12_RESOURCE_STATE_RENDER_TARGET),
        transition_barrier(src, D3D12_RESOURCE_STATE_DEPTH_WRITE, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE)};
    scene_list_->ResourceBarrier(readable ? 2 : 1, pre);
    const bool ok = cb_.on_resolve_depth(scene_list_.Get(), src, srv_fmt, plan.depth.samples, plan.forward_z, rtv, width_, height_);
    for (auto &b : pre) std::swap(b.Transition.StateBefore, b.Transition.StateAfter);
    scene_list_->ResourceBarrier(readable ? 2 : 1, pre);
    return ok ? revz_depth_tex_.Get() : nullptr;
}

bool RenderDragonD3D12Hook::record_scene_locked(const ScenePlan &plan) {
    wait_for_last_frame_locked();
    uint32_t work = 0u;
    if (cb_.on_prepare_frame) {
        try {
            work = cb_.on_prepare_frame(width_, height_, &plan.camera);
        } catch (...) {
        }
    }
    frame_stepped_ = true;
    if (work == 0u) return false;

    if (!scene_list_) {
        D3D12_DESCRIPTOR_HEAP_DESC hd{};
        hd.Type = D3D12_DESCRIPTOR_HEAP_TYPE_RTV;
        hd.NumDescriptors = 2;
        D3D12_DESCRIPTOR_HEAP_DESC dd{};
        dd.Type = D3D12_DESCRIPTOR_HEAP_TYPE_DSV;
        dd.NumDescriptors = 1;
        if (FAILED(live_device_->CreateDescriptorHeap(&hd, IID_PPV_ARGS(&scene_rtv_heap_))) ||
            FAILED(live_device_->CreateDescriptorHeap(&dd, IID_PPV_ARGS(&scene_dsv_heap_))) ||
            FAILED(live_device_->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&scene_alloc_))) ||
            FAILED(live_device_->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT, scene_alloc_.Get(), nullptr,
                                                   IID_PPV_ARGS(&scene_list_)))) {
            scene_list_.Reset();
            return false;
        }
        scene_list_->Close();
    }
    if (FAILED(scene_alloc_->Reset()) || FAILED(scene_list_->Reset(scene_alloc_.Get(), nullptr))) return false;

    /* The views are rewritten every frame, so a recycled resource pointer can never be mistaken for the old one. */
    const bool ms = plan.color.samples > 1u;
    RenderDragonScene scene{};
    scene.cl = scene_list_.Get();
    scene.color = plan.color.resource;
    scene.rtv = scene_rtv_heap_->GetCPUDescriptorHandleForHeapStart();
    scene.dsv = scene_dsv_heap_->GetCPUDescriptorHandleForHeapStart();
    scene.color_format = plan.color.view_format;
    scene.dsv_format = plan.depth.view_format;
    scene.samples = plan.color.samples;
    scene.width = width_;
    scene.height = height_;
    scene.depth_forward_z = plan.forward_z;
    D3D12_RENDER_TARGET_VIEW_DESC rv{};
    rv.Format = plan.color.view_format;
    rv.ViewDimension = ms ? D3D12_RTV_DIMENSION_TEXTURE2DMS : D3D12_RTV_DIMENSION_TEXTURE2D;
    live_device_->CreateRenderTargetView(plan.color.resource, &rv, scene.rtv);
    D3D12_DEPTH_STENCIL_VIEW_DESC dv{};
    dv.Format = plan.depth.view_format;
    dv.ViewDimension = (plan.depth.samples > 1u) ? D3D12_DSV_DIMENSION_TEXTURE2DMS : D3D12_DSV_DIMENSION_TEXTURE2D;
    live_device_->CreateDepthStencilView(plan.depth.resource, &dv, scene.dsv);

    std::vector<D3D12_RESOURCE_BARRIER> enter;
    if (plan.color_state != D3D12_RESOURCE_STATE_RENDER_TARGET) {
        enter.push_back(transition_barrier(plan.color.resource, plan.color_state, D3D12_RESOURCE_STATE_RENDER_TARGET));
    }
    if (plan.depth_state != D3D12_RESOURCE_STATE_DEPTH_WRITE) {
        enter.push_back(transition_barrier(plan.depth.resource, plan.depth_state, D3D12_RESOURCE_STATE_DEPTH_WRITE));
    }
    if (!enter.empty()) scene_list_->ResourceBarrier(static_cast<UINT>(enter.size()), enter.data());
    try {
        if ((work & kSceneWorkPost) != 0u) scene.revz_depth = resolve_depth_locked(plan);
        if ((work & kSceneWorkWorld) != 0u && cb_.on_render_world) {
            scene_list_->OMSetRenderTargets(1, &scene.rtv, FALSE, &scene.dsv);
            cb_.on_render_world(scene);
        }
        if ((work & kSceneWorkPost) != 0u && cb_.on_render_post) {
            scene_list_->OMSetRenderTargets(1, &scene.rtv, FALSE, nullptr);
            cb_.on_render_post(scene);
        }
    } catch (...) {
    }
    for (auto &b : enter) std::swap(b.Transition.StateBefore, b.Transition.StateAfter);
    if (!enter.empty()) scene_list_->ResourceBarrier(static_cast<UINT>(enter.size()), enter.data());
    if (FAILED(scene_list_->Close())) return false;

    if (!logged_scene_) {
        logged_scene_ = true;
        char m[224]{};
        std::snprintf(m, sizeof(m), "Drawing mods into the world: %ux%u x%u colour fmt=%u depth fmt=%u/%u fwd_z=%d before=%s camera=%s",
                      width_, height_, plan.color.samples, static_cast<unsigned>(plan.color.view_format),
                      static_cast<unsigned>(plan.depth.res_format), static_cast<unsigned>(plan.depth.view_format),
                      plan.forward_z ? 1 : 0, plan.anchor, camera_reader_.located() ? "exact" : "newest");
        log_msg(m);
    }
    return true;
}

void RenderDragonD3D12Hook::request_frame_trace(std::string path) {
    std::lock_guard<std::mutex> lk(mu_);
    trace_path_ = std::move(path);
    trace_armed_.store(true, std::memory_order_release);
}

void RenderDragonD3D12Hook::write_trace_locked(
    const std::vector<const TapListRecord *> &recs, const ScenePlan &plan, bool drew
) {
    FILE *f = std::fopen(trace_path_.c_str(), "wb");
    if (f == nullptr) return;
    auto target = [&](const char *name, const TapTargetInfo &t) {
        std::fprintf(f, " %s=%p[%ux%u x%u fmt=%u/%u fl=%x]", name, static_cast<void *>(t.resource), t.width, t.height,
                     t.samples, static_cast<unsigned>(t.res_format), static_cast<unsigned>(t.view_format),
                     static_cast<unsigned>(t.flags));
    };
    std::fprintf(f, "size=%ux%u anchor=%s insert_before=%lld drew=%d camera_exact=%d camera_age=%d seq=%llu",
                 width_, height_, plan.anchor, static_cast<long long>(plan.insert_before), drew ? 1 : 0,
                 camera_reader_.located() ? 1 : 0, plan.camera_age, static_cast<unsigned long long>(plan.camera.seq));
    target("color", plan.color);
    target("depth", plan.depth);
    std::fprintf(f, "\ncam %.5f %.5f %.5f yaw %.3f pitch %.3f fov %.3f\n", plan.camera.cam[0], plan.camera.cam[1],
                 plan.camera.cam[2], plan.camera.yaw, plan.camera.pitch, plan.camera.fov_deg);
    for (size_t i = 0; i < recs.size(); ++i) {
        std::fprintf(f, "list %zu%s\n", i, recs[i] == nullptr ? " (unknown)" : (recs[i]->drew ? " draws" : ""));
        if (recs[i] == nullptr) continue;
        for (const TapPass &p : recs[i]->passes) {
            std::fprintf(f, "  pass");
            target("color", p.color);
            target("depth", p.depth);
            if (p.clears_depth) std::fprintf(f, " CLEAR %.1f%s", p.clear_depth, p.drew_before_clear ? " after draws" : "");
            bool world = false;
            for (uint32_t k = 0; k < p.num_cbvs; ++k) world = world || camera_reader_.is_world_buffer(p.cbvs[k], &plan.camera, 1);
            std::fprintf(f, " cbvs=%u%s", p.num_cbvs, world ? " WORLD" : "");
            for (uint32_t k = 0; k < p.num_cbvs; ++k) std::fprintf(f, " %llx", static_cast<unsigned long long>(p.cbvs[k]));
            std::fputc('\n', f);
        }
        for (const TapTransition &t : recs[i]->transitions) {
            std::fprintf(f, "  barrier %p 0x%x->0x%x\n", static_cast<void *>(t.resource), static_cast<unsigned>(t.before),
                         static_cast<unsigned>(t.after));
        }
    }
    std::fclose(f);
}

void RenderDragonD3D12Hook::capture_backbuffer_locked(
    ID3D12Resource *backbuffer, uint32_t w, uint32_t h, DXGI_FORMAT fmt
) {
    if (live_device_ == nullptr || backbuffer == nullptr || w == 0u || h == 0u) return;
    if (fmt != DXGI_FORMAT_R8G8B8A8_UNORM && fmt != DXGI_FORMAT_R8G8B8A8_UNORM_SRGB &&
        fmt != DXGI_FORMAT_B8G8R8A8_UNORM && fmt != DXGI_FORMAT_B8G8R8A8_UNORM_SRGB) {
        return;
    }
    const uint32_t row_pitch = align_up_u32(w * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
    const uint64_t rb_bytes = static_cast<uint64_t>(row_pitch) * h;

    D3D12_HEAP_PROPERTIES rb_heap{};
    rb_heap.Type = D3D12_HEAP_TYPE_READBACK;
    D3D12_RESOURCE_DESC rb_desc{};
    rb_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    rb_desc.Width = rb_bytes;
    rb_desc.Height = 1;
    rb_desc.DepthOrArraySize = 1;
    rb_desc.MipLevels = 1;
    rb_desc.SampleDesc.Count = 1;
    rb_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;

    Microsoft::WRL::ComPtr<ID3D12Resource> rb;
    if (FAILED(live_device_->CreateCommittedResource(&rb_heap, D3D12_HEAP_FLAG_NONE, &rb_desc,
                                                     D3D12_RESOURCE_STATE_COPY_DEST,
                                                     nullptr, IID_PPV_ARGS(&rb)))) {
        return;
    }

    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition.pResource = backbuffer;
    b0.Transition.StateBefore = D3D12_RESOURCE_STATE_RENDER_TARGET;
    b0.Transition.StateAfter = D3D12_RESOURCE_STATE_COPY_SOURCE;
    b0.Transition.Subresource = D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES;
    cmd_list_->ResourceBarrier(1, &b0);

    D3D12_TEXTURE_COPY_LOCATION src{};
    src.pResource = backbuffer;
    src.Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX;
    D3D12_TEXTURE_COPY_LOCATION dst{};
    dst.pResource = rb.Get();
    dst.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    dst.PlacedFootprint.Footprint.Format = fmt;
    dst.PlacedFootprint.Footprint.Width = w;
    dst.PlacedFootprint.Footprint.Height = h;
    dst.PlacedFootprint.Footprint.Depth = 1;
    dst.PlacedFootprint.Footprint.RowPitch = row_pitch;
    cmd_list_->CopyTextureRegion(&dst, 0, 0, 0, &src, nullptr);

    D3D12_RESOURCE_BARRIER b1 = b0;
    b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_SOURCE;
    b1.Transition.StateAfter = D3D12_RESOURCE_STATE_PRESENT;
    cmd_list_->ResourceBarrier(1, &b1);

    cmd_list_->Close();
    ID3D12CommandList *lists[] = {cmd_list_.Get()};
    ID3D12CommandQueue *q = live_queue_.load(std::memory_order_acquire);
    if (q != nullptr) {
        if (g_orig_exec_cmd_lists != nullptr) {
            g_orig_exec_cmd_lists(q, 1, lists);
        } else {
            q->ExecuteCommandLists(1, lists);
        }
    }
    wait_for_gpu_locked();

    const uint8_t *mapped = nullptr;
    D3D12_RANGE rr{0, static_cast<SIZE_T>(rb_bytes)};
    if (SUCCEEDED(rb->Map(0, &rr, reinterpret_cast<void **>(const_cast<uint8_t **>(&mapped))))) {
        const bool is_bgra = (fmt == DXGI_FORMAT_B8G8R8A8_UNORM || fmt == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB);
        std::vector<uint8_t> rgba(static_cast<size_t>(w) * h * 4u);
        for (uint32_t y = 0; y < h; ++y) {
            const uint8_t *srow = mapped + static_cast<size_t>(y) * row_pitch;
            uint8_t *drow = rgba.data() + static_cast<size_t>(y) * w * 4u;
            if (!is_bgra) {
                std::memcpy(drow, srow, static_cast<size_t>(w) * 4u);
            } else {
                for (uint32_t x = 0; x < w; ++x) {
                    drow[x * 4u + 0u] = srow[x * 4u + 2u];
                    drow[x * 4u + 1u] = srow[x * 4u + 1u];
                    drow[x * 4u + 2u] = srow[x * 4u + 0u];
                    drow[x * 4u + 3u] = srow[x * 4u + 3u];
                }
            }
        }
        D3D12_RANGE wn{0, 0};
        rb->Unmap(0, &wn);
        auto png = encode_png_rgba8(w, h, rgba.data());
        std::lock_guard<std::mutex> slk(shot_mu_);
        last_screenshot_png_ = std::move(png);
    }
}

void RenderDragonD3D12Hook::render_overlay_for_swapchain(IDXGISwapChain *sc) {
    if (g_in_present_hook) return;
    if (ensure_attached(sc)) {
        std::lock_guard<std::mutex> lk(mu_);
        Microsoft::WRL::ComPtr<IDXGISwapChain3> sc3;
        if (sc == live_swapchain_ && SUCCEEDED(sc->QueryInterface(IID_PPV_ARGS(&sc3))) && !backbuffers_.empty()) {
            uint32_t idx = sc3->GetCurrentBackBufferIndex();
            if (idx < backbuffers_.size()) {
                MarrowRecordingScope own;
                wait_for_last_frame_locked();
                /* Frames without a world (menus, loading) still step the mods, for their UI. */
                if (!frame_stepped_ && cb_.on_prepare_frame) {
                    try {
                        (void)cb_.on_prepare_frame(width_, height_, nullptr);
                    } catch (...) {
                    }
                }
                frame_stepped_ = false;
                allocs_[idx]->Reset();
                cmd_list_->Reset(allocs_[idx].Get(), nullptr);

                D3D12_RESOURCE_BARRIER to_rtv{};
                to_rtv.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
                to_rtv.Transition.pResource = backbuffers_[idx].Get();
                to_rtv.Transition.StateBefore = D3D12_RESOURCE_STATE_PRESENT;
                to_rtv.Transition.StateAfter = D3D12_RESOURCE_STATE_RENDER_TARGET;
                to_rtv.Transition.Subresource = D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES;
                cmd_list_->ResourceBarrier(1, &to_rtv);

                D3D12_CPU_DESCRIPTOR_HANDLE rtv = rtv_heap_->GetCPUDescriptorHandleForHeapStart();
                rtv.ptr += static_cast<SIZE_T>(idx) * rtv_stride_;

                /* The mods' 2D HUD goes over the finished frame. Everything in the world was drawn earlier,
                 * see handle_execute_command_lists. */
                cmd_list_->OMSetRenderTargets(1, &rtv, FALSE, nullptr);

                if (cb_.on_render_overlay) {
                    try {
                        cb_.on_render_overlay(cmd_list_.Get(), width_, height_, format_);
                    } catch (...) {
                    }
                }

                if (screenshot_requested_.exchange(false, std::memory_order_acq_rel)) {
                    capture_backbuffer_locked(backbuffers_[idx].Get(), width_, height_, format_);
                } else {
                    D3D12_RESOURCE_BARRIER to_pres = to_rtv;
                    to_pres.Transition.StateBefore = D3D12_RESOURCE_STATE_RENDER_TARGET;
                    to_pres.Transition.StateAfter = D3D12_RESOURCE_STATE_PRESENT;
                    cmd_list_->ResourceBarrier(1, &to_pres);
                    cmd_list_->Close();
                    ID3D12CommandList *lists[] = {cmd_list_.Get()};
                    ID3D12CommandQueue *q = live_queue_.load(std::memory_order_acquire);
                    if (q != nullptr) {
                        if (g_orig_exec_cmd_lists != nullptr) {
                            g_orig_exec_cmd_lists(q, 1, lists);
                        } else {
                            q->ExecuteCommandLists(1, lists);
                        }
                    }
                }
                if (ID3D12CommandQueue *fq = live_queue_.load(std::memory_order_acquire);
                    fq != nullptr && fence_ && SUCCEEDED(fq->Signal(fence_.Get(), fence_value_ + 1u))) {
                    frame_fence_value_ = ++fence_value_;
                }
                presented_frames_.fetch_add(1u, std::memory_order_relaxed);
            }
        }
    }
}

void RenderDragonD3D12Hook::keep_input_gate() {
    if (input_gate_.installed() || presented_frames_.load(std::memory_order_relaxed) % 30u != 0u) return;
    std::string err;
    if (input_gate_.install(err)) {
        log_msg("GameInput gate installed: a hidden game does not see the user's mouse, keyboard or gamepads");
    } else if (!err.empty() && !logged_no_gate_) {
        logged_no_gate_ = true;
        log_msg("Warning: no GameInput gate, the user's own input can reach the hidden game: " + err);
    }
}

HRESULT RenderDragonD3D12Hook::handle_present(IDXGISwapChain *sc, UINT sync_interval, UINT flags) {
    bool outer = !g_in_present_hook;
    if (outer) {
        keep_input_gate();
        render_overlay_for_swapchain(sc);
        g_in_present_hook = true;
    }
    HRESULT hr = g_orig_present ? g_orig_present(sc, sync_interval, flags) : S_OK;
    if (outer) g_in_present_hook = false;
    return hr;
}

HRESULT RenderDragonD3D12Hook::handle_present1(
    IDXGISwapChain1 *sc, UINT sync_interval, UINT flags, const DXGI_PRESENT_PARAMETERS *params
) {
    bool outer = !g_in_present_hook;
    if (outer) {
        keep_input_gate();
        render_overlay_for_swapchain(sc);
        g_in_present_hook = true;
    }
    HRESULT hr = g_orig_present1 ? g_orig_present1(sc, sync_interval, flags, params) : S_OK;
    if (outer) g_in_present_hook = false;
    return hr;
}

HRESULT RenderDragonD3D12Hook::handle_resize_buffers(
    IDXGISwapChain *sc, UINT buf_count, UINT w, UINT h_px, DXGI_FORMAT fmt, UINT flags
) {
    {
        std::lock_guard<std::mutex> lk(mu_);
        if (sc == live_swapchain_) {
            wait_for_gpu_locked();
            release_backbuffer_resources();
        }
    }
    HRESULT hr = g_orig_resize_buffers ? g_orig_resize_buffers(sc, buf_count, w, h_px, fmt, flags) : S_OK;
    if (SUCCEEDED(hr)) {
        std::lock_guard<std::mutex> lk(mu_);
        if (sc == live_swapchain_) {
            Microsoft::WRL::ComPtr<IDXGISwapChain3> sc3;
            if (SUCCEEDED(sc->QueryInterface(IID_PPV_ARGS(&sc3)))) {
                rebuild_backbuffer_resources(sc3.Get());
                if (cb_.on_resize) {
                    try {
                        cb_.on_resize(width_, height_, format_);
                    } catch (...) {
                    }
                }
            }
        }
    }
    return hr;
}

LRESULT RenderDragonD3D12Hook::handle_wndproc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    if (msg == kWmMarrowControl) {
        if (wp == kMarrowCtlSetHidden) {
            apply_window_hidden_ui_thread(hwnd, lp != 0);
        } else if (wp == kMarrowCtlSetCursorFree) {
            apply_cursor_free_ui_thread(hwnd, lp != 0);
        }
        return 0;
    }
    if (window_hidden_desired_.load(std::memory_order_acquire)) {
        /* The real pointer is never over a hidden window, so Windows reports at once that it has left.
         * The game ignores every button while the pointer is outside. */
        if (msg == WM_KILLFOCUS || msg == WM_INPUT || msg == WM_MOUSELEAVE) {
            return 0;
        }
        if (msg == WM_ACTIVATE && LOWORD(wp) == WA_INACTIVE) {
            return 0;
        }
        if (msg == WM_ACTIVATEAPP && wp == FALSE) {
            return 0;
        }
        if (msg == WM_NCACTIVATE && wp == FALSE) {
            return TRUE;
        }
        if (msg == WM_WINDOWPOSCHANGING && lp != 0) {
            auto *pos = reinterpret_cast<WINDOWPOS *>(lp);
            pos->flags |= SWP_NOACTIVATE | SWP_NOZORDER;
        }
    }
    if (cb_.on_wndproc) {
        try {
            if (cb_.on_wndproc(hwnd, msg, wp, lp)) {
                return (msg == WM_SETCURSOR) ? 1 : 0;
            }
        } catch (...) {
        }
    }
    return orig_wndproc_ ? CallWindowProcW(orig_wndproc_, hwnd, msg, wp, lp)
                         : DefWindowProcW(hwnd, msg, wp, lp);
}

} /* namespace marrow::bedrock */

#endif /* _WIN32 */
