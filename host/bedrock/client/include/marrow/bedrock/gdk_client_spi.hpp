/* GdkClientPlatformSpi: Windows GDK Minecraft: Bedrock Edition client host adapter.
 *
 * Ties together:
 * - Isolated `%APPDATA%\Minecraft Bedrock\` instance management + DX12 options.txt enforcement
 * - LoginPacket `clientData` JWT `"MarrowProto": 1` injection
 * - Bedrock `default8.png` -> `ui.mc_font_ascii_hex` font pushing
 * - MarrowOverlayScene modal screen stack + Win32InputBridge + MiniaudioBridge + D3D12MrhiReplayer
 * - Full BedrockPlatformSpi + BedrockHostRuntime client orchestration
 */

#ifndef MARROW_BEDROCK_GDK_CLIENT_SPI_HPP
#define MARROW_BEDROCK_GDK_CLIENT_SPI_HPP

#include "marrow/bedrock/bedrock_host_runtime.hpp"
#include "marrow/bedrock/bedrock_spi.hpp"
#include "marrow/bedrock/d3d12_mrhi_replayer.hpp"
#include "marrow/bedrock/hook_engine.hpp"
#include "marrow/bedrock/miniaudio_bridge.hpp"
#include "marrow/bedrock/overlay_scene.hpp"
#include "marrow/bedrock/renderdragon_d3d12_hook.hpp"
#include "marrow/bedrock/sig_scanner.hpp"
#include "marrow/bedrock/win32_input_bridge.hpp"

#include <array>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <filesystem>
#include <mutex>
#include <string>
#include <vector>

namespace marrow::bedrock {

struct GdkClientConfig {
    std::string marrow_lib_path;
    std::string instance_dir;
    std::string world_dir;
    std::string sigs_toml_path;
    std::string bedrock_vanilla_rp_dir;
    std::vector<std::string> clot_paths;
    bool        headless_warp = false;
    bool        start_hidden = false;
    bool        enable_renderdragon_hook = true;
    bool        enable_agent_http = true;
    uint16_t    agent_http_port = 0;
    uint32_t    viewport_w = 1280;
    uint32_t    viewport_h = 720;
    float       gui_scale = 2.0f;
};

/* Ensures `gfx_d3d12_enabled:1` (or DX12 preference) is written cleanly in an isolated
 * Bedrock instance's `options.txt` without corrupting unrelated settings. */
bool ensure_bedrock_options_dx12(const std::string &options_txt_path, std::string &err_out);

/* Encodes raw bytes (e.g. Bedrock `default8.png`) as lowercase hex for `ui.mc_font_ascii_hex`. */
std::string bytes_to_lower_hex(const uint8_t *data, size_t len);

/* Validates that critical child directories (`config`, `.marrow`) under `instance_dir` are
 * NOT Windows reparse points/junctions (avoiding MSYS_FILES_ERR_SYMLINK = -4). */
bool validate_gdk_instance_no_reparse_children(const std::string &instance_dir, std::string &err_out);

class GdkClientHost {
public:
    GdkClientHost() = default;
    ~GdkClientHost();

    GdkClientHost(const GdkClientHost &) = delete;
    GdkClientHost &operator=(const GdkClientHost &) = delete;

    bool start(const GdkClientConfig &cfg, std::string &err_out);
    void stop() noexcept;

    bool is_started() const noexcept { return started_; }

    /* Steps one client tick (publishes camera/input, dispatches HOOK_CLIENT_TICK, drains cmds). */
    void on_client_tick(uint64_t tick, float partial_tick);

    /* Prepares a LoginPacket clientData JWT with `"MarrowProto": 1` injected. */
    std::string decorate_login_client_jwt(const std::string &raw_client_json) const;

    /* Pushes Bedrock `default8.png` bytes via `ui.mc_font_ascii_hex`. */
    bool push_vanilla_ascii_font_png(const uint8_t *png_bytes, size_t len);

    /* Queues opening or closing Marrow's built-in Mod Workbench (SCREEN_WORKBENCH = 0xFF01). */
    void request_toggle_workbench();
    void request_close_builtin_screen();
    void toggle_hud_hidden();
    bool is_hud_hidden() const noexcept { return hud_hidden_.load(std::memory_order_relaxed); }
    void set_window_hidden(bool hidden) noexcept;
    bool is_window_hidden() const noexcept;

    MarrowOverlayScene &overlay_scene() noexcept { return overlay_; }
    Win32InputBridge   &input_bridge() noexcept { return input_; }
    D3D12MrhiReplayer  &mrhi() noexcept { return mrhi_; }
    MiniaudioBridge    &audio() noexcept { return audio_; }
    BedrockHostRuntime *runtime() noexcept { return runtime_.get(); }
#ifdef _WIN32
    RenderDragonD3D12Hook &renderdragon_hook() noexcept { return rd_hook_; }
#endif
    uint64_t client_ticks() const noexcept { return client_ticks_.load(std::memory_order_relaxed); }

    /* Appends a diagnostic line to `<instance_dir>/.marrow/gdk_host.log` and stderr. */
    void log_diag(const std::string &msg) const;

private:
    void build_overlay_quads(uint32_t fb_w, uint32_t fb_h, float gui_scale,
                             bool draw_status_pill, bool draw_fallback_modal,
                             std::vector<Ui48Instance> &out_quads) const;
    void flush_pending_ui_actions_locked();
    void sync_live_client_state_locked(uint64_t tick, bool publish_rings);
    void load_key_bindings();
    void step_render_frame_locked(uint32_t cur_w, uint32_t cur_h, bool publish_mailbox);
#ifdef _WIN32
    /* Render thread only, once per frame each; see RenderDragonHookCallbacks. */
    uint32_t prepare_live_frame(uint32_t w, uint32_t h, const GdkCameraSample *cam);
    void begin_live_gpu_frame(ID3D12GraphicsCommandList *cl);
    void fill_live_frame_ubo(const RenderDragonScene &scene, bool reversed_z, FrameUbo256 &out);
    void render_live_world(const RenderDragonScene &scene);
    void render_live_post(const RenderDragonScene &scene);
#endif
    void toggle_demo_overlay();
    /* The widgets the mods drew last, as JSON. Waits for the next frame. */
    std::string current_ui_tree_json();
    std::vector<uint8_t> capture_screenshot_png();

    GdkClientConfig cfg_;
    std::atomic<bool> started_{false};
    mutable std::timed_mutex dispatch_mu_;
    mutable std::mutex overlay_mu_;
    mutable std::mutex log_mu_;
    mutable std::mutex tree_mu_;
    std::condition_variable tree_cv_;
    std::atomic<bool>  want_tree_json_{false};
    uint64_t           tree_seq_{0};
    std::string        cached_tree_json_{"{\"nodes\":[]}"};
    mutable std::mutex bench_mu_;
    std::condition_variable bench_cv_;
    std::atomic<bool>  want_bench_json_{false};
    uint64_t           bench_seq_{0};
    std::string        cached_bench_json_{"{\"ok\":true,\"mods\":[]}"};
    struct PendingClientReload {
        uint32_t    slot = 0;
        std::string rel_path;
        bool        done = false;
        bool        ok = false;
        std::string error;
    };
    std::mutex              reload_mu_;
    std::condition_variable reload_cv_;
    std::shared_ptr<PendingClientReload> pending_reload_;
    std::string log_file_path_;
    MarrowOverlayScene overlay_;
    Win32InputBridge   input_;
    D3D12MrhiReplayer  mrhi_;
    MiniaudioBridge    audio_;
#ifdef _WIN32
    RenderDragonD3D12Hook rd_hook_;
    ID3D12Device       *live_d3d12_device_ = nullptr;
    ID3D12CommandQueue *live_d3d12_queue_ = nullptr;
#endif
    std::atomic<uint64_t> client_ticks_{0};
    std::atomic<uint64_t> render_frames_{0};
    std::atomic<uint32_t> live_w_{1280};
    std::atomic<uint32_t> live_h_{720};
    std::atomic<bool>     status_pill_visible_{true};
    std::atomic<bool>     in_world_{false};
    std::atomic<bool>     vanilla_menu_open_{true};
    std::atomic<bool>     hud_hidden_{false};
    std::atomic<bool>     pending_hud_hidden_dirty_{false};
    std::atomic<uint32_t> pending_builtin_action_{0}; /* 0=none, 1=open 0xFF01, 2=close */
    std::atomic<bool>     pending_workbench_open_{false};
    uint64_t              last_frame_ns_ = 0;
    uint64_t              start_frame_ns_ = 0;
    uint64_t              sim_world_game_time_ = 0;
    bool                  last_audio_connected_ = false;
    bool                  was_in_control_ = false; /* in a world with no screen open */
    bool                  was_in_world_ = false;   /* at the last client tick */
    std::string           chunk_status_ = "{}";    /* for /state, under overlay_mu_ */
    int32_t               last_dim_ = 0;
    std::filesystem::path options_path_; /* the game's options.txt the key bindings came from */
    std::filesystem::file_time_type options_time_{};
    bool                  frame_gpu_begun_ = false;
    bool                  has_frame_cam_ = false;
    GdkCameraSample       frame_cam_{};   /* the camera the current frame is drawn with */
    GdkCameraSample       stream_cam_{};  /* the camera the last_live_* streams were built for */
    std::string           last_logged_post_error_;
    std::atomic<uint64_t> world_draws_replayed_{0};
    std::atomic<uint64_t> post_draws_replayed_{0};
    GdkClientLiveState    last_cam_state_{};
    std::vector<std::vector<uint8_t>> frame_ui_streams_;
    std::vector<std::vector<uint8_t>> frame_world_streams_;
    std::vector<std::vector<uint8_t>> frame_post_streams_;
    std::vector<std::vector<uint8_t>> last_live_ui_streams_;
    std::vector<std::vector<uint8_t>> last_live_world_streams_;
    std::vector<std::vector<uint8_t>> last_live_post_streams_;
    MarrowDualRing     audio_ring_{};
    MarrowDualRing     mic_ring_{};
    std::unique_ptr<BedrockPlatformSpi> spi_;
    std::unique_ptr<BedrockHostRuntime> runtime_;
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_GDK_CLIENT_SPI_HPP */
