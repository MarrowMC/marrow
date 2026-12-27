/* RenderDragonD3D12Hook: Version-independent live DXGI/D3D12 & Win32 WndProc hook for
 * Minecraft: Bedrock Edition (Windows GDK Client).
 *
 * Uses dummy-swapchain VMT discovery (zero Bedrock binary signatures required for D3D12):
 * - IDXGISwapChain::Present (vtable slot 8)
 * - IDXGISwapChain::ResizeBuffers (vtable slot 13)
 * - ID3D12CommandQueue::ExecuteCommandLists (vtable slot 10)
 * - SetWindowLongPtrW(OutputWindow, GWLP_WNDPROC) for live keyboard/mouse capture
 *
 * Fail-closed when Bedrock falls back to D3D11 (never crashes on null ID3D12Device).
 */

#ifndef MARROW_BEDROCK_RENDERDRAGON_D3D12_HOOK_HPP
#define MARROW_BEDROCK_RENDERDRAGON_D3D12_HOOK_HPP

#include "marrow/bedrock/d3d12_mrhi_replayer.hpp"
#include "marrow/bedrock/command_list_tap.hpp"
#include "marrow/bedrock/game_input_gate.hpp"
#include "marrow/bedrock/hook_engine.hpp"

#ifdef _WIN32
#include <d3d12.h>
#include <dxgi1_4.h>
#include <windows.h>
#include <wrl/client.h>
#endif

#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

#ifdef _WIN32

/* What Marrow draws into in the middle of the engine's frame: after the world, before the first-person
 * hand and the UI. `color` is in RENDER_TARGET state and `depth` in DEPTH_WRITE. */
struct RenderDragonScene {
    ID3D12GraphicsCommandList  *cl = nullptr;
    ID3D12Resource             *color = nullptr;
    D3D12_CPU_DESCRIPTOR_HANDLE rtv{};
    D3D12_CPU_DESCRIPTOR_HANDLE dsv{};
    ID3D12Resource             *revz_depth = nullptr; /* 1x R32_FLOAT Reverse-Z, PIXEL_SHADER_RESOURCE; may be null */
    DXGI_FORMAT                 color_format = DXGI_FORMAT_UNKNOWN;
    DXGI_FORMAT                 dsv_format = DXGI_FORMAT_UNKNOWN;
    uint32_t                    samples = 1;
    uint32_t                    width = 0;
    uint32_t                    height = 0;
    bool                        depth_forward_z = true;
};

/* Bits returned by on_prepare_frame. */
inline constexpr uint32_t kSceneWorkWorld = 1u;
inline constexpr uint32_t kSceneWorkPost = 2u;

struct RenderDragonHookCallbacks {
    /* Called once when RenderDragon's live ID3D12Device + Direct CommandQueue + SwapChain attach. */
    std::function<void(ID3D12Device *device, ID3D12CommandQueue *queue,
                       HWND hwnd, uint32_t w, uint32_t h, DXGI_FORMAT fmt)> on_attached;
    /* Copies the cameras of the newest game frames, newest first, and returns how many. */
    std::function<size_t(GdkCameraSample *out, size_t cap)> on_recent_cameras;
    /* Called once per frame on the render thread; steps the mods. `cam` is the camera this very frame
     * was drawn with, or null when the frame has no world. Returns kSceneWork* bits. */
    std::function<uint32_t(uint32_t w, uint32_t h, const GdkCameraSample *cam)> on_prepare_frame;
    /* Copies the scene depth (1x or multisampled) into a 1x R32_FLOAT Reverse-Z render target. */
    std::function<bool(ID3D12GraphicsCommandList *cl, ID3D12Resource *src_depth, DXGI_FORMAT srv_fmt,
                       uint32_t samples, bool forward_z, D3D12_CPU_DESCRIPTOR_HANDLE dst_revz_rtv,
                       uint32_t w, uint32_t h)> on_resolve_depth;
    /* 3D world draws (colour and depth bound), then fullscreen post passes. */
    std::function<void(const RenderDragonScene &scene)> on_render_world;
    std::function<void(const RenderDragonScene &scene)> on_render_post;
    /* Called on the render thread inside Present before submitting to DXGI.
     * `backbuffer` is already in D3D12_RESOURCE_STATE_RENDER_TARGET and `rtv` is bound (no DSV). */
    std::function<void(ID3D12GraphicsCommandList *cmd_list, uint32_t w, uint32_t h, DXGI_FORMAT fmt)> on_render_overlay;
    /* Called whenever ResizeBuffers changes swapchain dimensions or format. */
    std::function<void(uint32_t w, uint32_t h, DXGI_FORMAT fmt)> on_resize;
    /* Called on Win32 WndProc; return true to consume the message (MarrowOverlayScene active). */
    std::function<bool(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp)> on_wndproc;
    /* Optional diagnostic log sink. */
    std::function<void(const std::string &msg)> on_log;
};

class RenderDragonD3D12Hook {
public:
    RenderDragonD3D12Hook() = default;
    ~RenderDragonD3D12Hook();

    RenderDragonD3D12Hook(const RenderDragonD3D12Hook &) = delete;
    RenderDragonD3D12Hook &operator=(const RenderDragonD3D12Hook &) = delete;

    /* Discovers DXGI/D3D12 VMT entrypoints via a temporary dummy swapchain and installs hooks. */
    bool install(RenderDragonHookCallbacks callbacks, std::string &err_out);

    /* Restores WndProc, waits for GPU fence, releases all backbuffer refs, and unhooks DXGI/D3D12. */
    void uninstall() noexcept;

    bool is_installed() const noexcept { return installed_.load(std::memory_order_acquire); }
    bool is_attached() const noexcept { return attached_.load(std::memory_order_acquire); }
    bool failed_closed_d3d11() const noexcept { return d3d11_fallback_detected_.load(std::memory_order_acquire); }
    uint64_t presented_frames() const noexcept { return presented_frames_.load(std::memory_order_relaxed); }
    /* Frames in which Marrow drew between the world and the hand. */
    uint64_t scene_passes() const noexcept { return scene_passes_.load(std::memory_order_relaxed); }

    /* Hidden-window headless-like rendering (WS_EX_LAYERED alpha=0 + WS_EX_TOOLWINDOW +
     * WS_EX_TRANSPARENT + focus-loss suppression so D3D12 Present keeps rendering at full FPS
     * with zero visible window, taskbar icon, or focus steal). */
    void set_window_hidden(bool hidden) noexcept;
    bool is_window_hidden() const noexcept { return window_hidden_desired_.load(std::memory_order_acquire); }
    HWND game_hwnd() const noexcept;

    /* Takes the mouse away from the game while a Marrow screen or a mod needs a free cursor, and gives it back. */
    void set_cursor_free(bool free) noexcept;
    bool is_cursor_free() const noexcept { return cursor_free_.load(std::memory_order_acquire); }

    /* Synthetic Win32 input injection directly into game_hwnd (works while hidden & unfocused). */
    bool post_synthetic_key(uint32_t vk, int action) noexcept; /* action: 0=tap, 1=down, 2=up */
    bool post_synthetic_char(uint32_t codepoint) noexcept;
    /* One wheel notch is 1.0; positive is away from the user. */
    bool post_synthetic_scroll(int32_t px, int32_t py, float notches) noexcept;
    bool post_synthetic_mouse_move(int32_t px, int32_t py) noexcept;
    /* Turns the camera as if a mouse had moved; only while hidden. */
    bool post_synthetic_look(int dx, int dy) noexcept;
    bool post_synthetic_click(int32_t px, int32_t py, int button, int action,
                              bool move_first = true, bool feed_game_input = true) noexcept; /* button: 0=L,1=R,2=M; action: 0=click,1=down,2=up */
    bool post_close_window() noexcept;
    bool get_synthetic_cursor_screen_pos(POINT &out_pt) const noexcept;

    /* Requests an async PNG capture of the next live RenderDragon backbuffer (for GET /screenshot). */
    void request_screenshot() noexcept { screenshot_requested_.store(true, std::memory_order_release); }
    std::vector<uint8_t> latest_screenshot_png() const;

    /* Writes the layout of the next submitted frame to `path` (developer aid). */
    void request_frame_trace(std::string path);
    CommandListTap &tap() noexcept { return tap_; }
    /* True when the user's own devices cannot reach the hidden game. */
    bool input_isolated() const noexcept { return input_gate_.installed() && input_gate_.in_use(); }

    /* Internal trampoline entrypoints (invoked by static C detours). */
    HRESULT handle_present(IDXGISwapChain *sc, UINT sync_interval, UINT flags);
    HRESULT handle_present1(IDXGISwapChain1 *sc, UINT sync_interval, UINT flags,
                            const DXGI_PRESENT_PARAMETERS *params);
    HRESULT handle_resize_buffers(IDXGISwapChain *sc, UINT buf_count, UINT w, UINT h,
                                  DXGI_FORMAT fmt, UINT flags);
    /* Returns true when it submitted the lists itself (with Marrow's own list among them). */
    bool    handle_execute_command_lists(ID3D12CommandQueue *queue, UINT num,
                                         ID3D12CommandList *const *lists);
    void    handle_om_set_render_targets(ID3D12GraphicsCommandList *cl, UINT num_rtv,
                                         const D3D12_CPU_DESCRIPTOR_HANDLE *rtvs,
                                         const D3D12_CPU_DESCRIPTOR_HANDLE *dsv);
    LRESULT handle_wndproc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);

private:
    void render_overlay_for_swapchain(IDXGISwapChain *sc);
    bool ensure_attached(IDXGISwapChain *sc);
    void note_queue(ID3D12CommandQueue *queue, UINT num, ID3D12CommandList *const *lists);
    ID3D12CommandQueue *find_queue_of_locked(IDXGISwapChain3 *sc3);
    bool rebuild_backbuffer_resources(IDXGISwapChain3 *sc3);
    void release_backbuffer_resources() noexcept;
    void wait_for_gpu_locked() noexcept;
    void wait_for_last_frame_locked() noexcept;

    /* Where in one submission Marrow's list goes, and what it draws into. */
    struct ScenePlan {
        size_t                insert_before = SIZE_MAX;
        TapTargetInfo         color;
        TapTargetInfo         depth;
        D3D12_RESOURCE_STATES color_state = D3D12_RESOURCE_STATE_RENDER_TARGET;
        D3D12_RESOURCE_STATES depth_state = D3D12_RESOURCE_STATE_DEPTH_WRITE;
        bool                  forward_z = true;
        bool                  has_camera = false;
        GdkCameraSample       camera;
        int                   camera_age = -1; /* game frames behind the newest one; -1 = not found, newest used */
        const char           *anchor = "none";
    };
    ScenePlan plan_scene_locked(const std::vector<const TapListRecord *> &recs);
    /* Records Marrow's list for this frame; false when there is nothing to draw. */
    bool record_scene_locked(const ScenePlan &plan);
    ID3D12Resource *resolve_depth_locked(const ScenePlan &plan);
    void write_trace_locked(const std::vector<const TapListRecord *> &recs, const ScenePlan &plan, bool drew);
    void capture_backbuffer_locked(ID3D12Resource *backbuffer, uint32_t w, uint32_t h, DXGI_FORMAT fmt);
    void apply_window_hidden_ui_thread(HWND hwnd, bool hide) noexcept;
    void apply_cursor_free_ui_thread(HWND hwnd, bool free) noexcept;
    void keep_input_gate();
    void log_msg(const std::string &s) const;

    HookManager hooks_;
    CommandListTap tap_;
    GameInputGate input_gate_;
    bool logged_no_gate_ = false;
    RenderDragonHookCallbacks cb_;

    std::atomic<bool> installed_{false};
    std::atomic<bool> attached_{false};
    std::atomic<bool> d3d11_fallback_detected_{false};
    std::atomic<bool> screenshot_requested_{false};
    std::atomic<bool> window_hidden_desired_{false};
    std::atomic<bool> window_hidden_applied_{false};
    std::atomic<bool> cursor_free_{false};
    int               cursor_shows_ = 0; /* ShowCursor(TRUE) calls to take back; UI thread only */
    std::atomic<HWND> game_hwnd_atomic_{nullptr};
    std::atomic<int32_t> client_w_atomic_{0};
    std::atomic<int32_t> client_h_atomic_{0};
    std::atomic<int32_t> synthetic_cursor_x_{-1};
    std::atomic<int32_t> synthetic_cursor_y_{-1};
    std::atomic<uint64_t> presented_frames_{0};

    mutable std::mutex mu_;
    ID3D12Device                    *live_device_ = nullptr;
    std::atomic<ID3D12CommandQueue *> live_queue_{nullptr};
    std::unordered_map<const void *, ID3D12CommandQueue *> queue_of_target_; /* until attached */
    uint32_t                         presents_without_queue_ = 0;
    IDXGISwapChain                  *live_swapchain_ = nullptr;
    HWND                             game_hwnd_ = nullptr;
    WNDPROC                          orig_wndproc_ = nullptr;
    bool                             saved_window_style_ = false;
    LONG_PTR                         saved_ex_style_ = 0;

    uint32_t    width_ = 0;
    uint32_t    height_ = 0;
    DXGI_FORMAT format_ = DXGI_FORMAT_R8G8B8A8_UNORM;
    uint32_t    buffer_count_ = 0;

    Microsoft::WRL::ComPtr<ID3D12DescriptorHeap>      rtv_heap_;
    uint32_t                                          rtv_stride_ = 0;
    std::vector<Microsoft::WRL::ComPtr<ID3D12Resource>> backbuffers_;
    std::vector<Microsoft::WRL::ComPtr<ID3D12CommandAllocator>> allocs_;
    Microsoft::WRL::ComPtr<ID3D12GraphicsCommandList> cmd_list_;
    Microsoft::WRL::ComPtr<ID3D12Fence>               fence_;
    HANDLE                                            fence_event_ = nullptr;
    uint64_t                                          fence_value_ = 0;

    /* Marrow's own list in the middle of the engine's frame. */
    Microsoft::WRL::ComPtr<ID3D12CommandAllocator>    scene_alloc_;
    Microsoft::WRL::ComPtr<ID3D12GraphicsCommandList> scene_list_;
    Microsoft::WRL::ComPtr<ID3D12DescriptorHeap>      scene_rtv_heap_; /* 0 = scene colour, 1 = Reverse-Z depth */
    Microsoft::WRL::ComPtr<ID3D12DescriptorHeap>      scene_dsv_heap_;
    Microsoft::WRL::ComPtr<ID3D12Resource>            revz_depth_tex_;
    Microsoft::WRL::ComPtr<ID3D12Resource>            depth_copy_; /* readable copy, when the engine's depth is not */
    EngineCameraReader                                camera_reader_{tap_};
    bool                                              frame_stepped_ = false;
    bool                                              logged_scene_ = false;
    bool                                              logged_no_anchor_ = false;
    uint64_t                                          frame_fence_value_ = 0;
    std::atomic<uint64_t>                             scene_passes_{0};
    std::atomic<bool>                                 trace_armed_{false};
    std::string                                       trace_path_;

    mutable std::mutex shot_mu_;
    std::vector<uint8_t> last_screenshot_png_;
};

#endif /* _WIN32 */

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_RENDERDRAGON_D3D12_HOOK_HPP */
