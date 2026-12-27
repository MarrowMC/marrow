/* D3D12MrhiReplayer: Standalone Direct3D 12 MRHI v1 replayer for Windows GDK Bedrock Client
 * and offline CI verification on D3D12 WARP.
 *
 * Implements all Pass-2-proven D3D12 MRHI invariants:
 * - Fail-closed D3D11 vs D3D12 swapchain detection (never crashes on D3D11 fallback)
 * - Exact ui48 48-byte instanced 2D UI pipeline (ndc.y = -ndc.y, split SRV + Sampler tables,
 *   dynamic swapchain RTV format PSOs for RGBA8/BGRA8/HDR)
 * - 3D world & post-pass pipelines (PIPE_V32, PIPE_VFX, PIPE_VFX_DASH with forward-Z CompareOp
 *   inversion, fullscreen.vert UNFLIPPED + 1-draw vertical-flip & 1.0-d depth copy pass into
 *   SCENE_COLOR_COPY / HANDLE_MAIN_DEPTH, dual FrameUbo.viewProj for post_pass)
 * - Built-in MRHI resources: uFont / uKit / uItem (4096x4096) / uSprite, HANDLE_BONES_UBO
 *   (256 identity mat3x4), HANDLE_LIGHTS_UBO, HANDLE_DYN_IBO, HANDLE_TEX_WHITE, 3-frame
 *   RingedUbo, separate 3D/UI dynVboRing, and lock-free triple-buffered tick->render mailbox
 * - Host RES_BAKE_ITEM_ICON (sub-op 13) with PNG + uncompressed/RLE TGA decoder & top-down UVs
 * - Top-down RES_CAPTURE_SCREENSHOT (256 B row-pitch alignment + BGRA->RGBA + valid PNG encoder)
 */

#ifndef MARROW_BEDROCK_D3D12_MRHI_REPLAYER_HPP
#define MARROW_BEDROCK_D3D12_MRHI_REPLAYER_HPP

#include "marrow/bedrock/image_codec.hpp"
#include "marrow/bedrock/spirv_to_hlsl.hpp"
#include "marrow_host_core.h"

#ifdef _WIN32
#include <d3d12.h>
#include <d3dcommon.h>
#include <dxgi1_4.h>
#include <wrl/client.h>
#endif

#include <array>
#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

/* Canonical MRHI built-in handle & pipeline IDs matching packages/engine/rhi/cmd_buf.blood. */
inline constexpr uint64_t MRHI_HANDLE_MAIN_COLOR        = 1ULL;
inline constexpr uint64_t MRHI_HANDLE_MAIN_DEPTH        = 2ULL;
inline constexpr uint64_t MRHI_HANDLE_FRAME_UBO         = 3ULL;
inline constexpr uint64_t MRHI_HANDLE_SAMPLER_NEAREST   = 4ULL;
inline constexpr uint64_t MRHI_HANDLE_SAMPLER_LINEAR    = 5ULL;
inline constexpr uint64_t MRHI_PIPE_VFX_ALPHA           = 6ULL;
inline constexpr uint64_t MRHI_PIPE_VFX_ADDITIVE        = 7ULL;
inline constexpr uint64_t MRHI_PIPE_V32_OPAQUE          = 8ULL;
inline constexpr uint64_t MRHI_PIPE_DECAL_ALPHA         = 9ULL;
inline constexpr uint64_t MRHI_HANDLE_TEX_WHITE         = 10ULL;
inline constexpr uint64_t MRHI_HANDLE_DYN_VBO           = 11ULL;
inline constexpr uint64_t MRHI_HANDLE_DYN_IBO           = 12ULL;
inline constexpr uint64_t MRHI_HANDLE_LIGHTS_UBO        = 13ULL;
inline constexpr uint64_t MRHI_HANDLE_BONES_UBO         = 14ULL;
inline constexpr uint64_t MRHI_HANDLE_SCENE_COLOR       = 15ULL;

inline constexpr uint64_t MRHI_PIPE_UI48                = 0x40000001ULL;
inline constexpr uint64_t MRHI_HANDLE_UI_FONT           = 0x40000002ULL;
inline constexpr uint64_t MRHI_HANDLE_UI_KIT            = 0x40000003ULL;
inline constexpr uint64_t MRHI_HANDLE_UI_ITEM           = 0x40000004ULL;
inline constexpr uint64_t MRHI_PIPE_LOOK_GRADE          = 0x40000005ULL;
inline constexpr uint64_t MRHI_HANDLE_UI_SPRITE         = 0x40000006ULL;
inline constexpr uint64_t MRHI_HANDLE_SAMPLER_NEAREST_REPEAT = 0x40000007ULL;
inline constexpr uint64_t MRHI_HANDLE_SAMPLER_LINEAR_REPEAT  = 0x40000008ULL;
inline constexpr uint64_t MRHI_PIPE_V32_CUTOUT          = 0x40000009ULL;
inline constexpr uint64_t MRHI_PIPE_V32_TRANSLUCENT     = 0x4000000AULL;
inline constexpr uint64_t MRHI_PIPE_VFX_XRAY            = 0x4000000BULL;
inline constexpr uint64_t MRHI_PIPE_VFX_DASH_ALPHA      = 0x4000000CULL;
inline constexpr uint64_t MRHI_PIPE_VFX_DASH_ADDITIVE   = 0x4000000DULL;
inline constexpr uint64_t MRHI_HANDLE_DYN_INST_VBO      = 0x4000000EULL;
inline constexpr uint64_t MRHI_HANDLE_OPAQUE_DEPTH_COPY = 0x4000000FULL;
inline constexpr uint64_t MRHI_HANDLE_FOG_UBO           = 0x40000010ULL;

inline constexpr uint32_t MRHI_NS_MESH_VBO              = 0x10000000u;
inline constexpr uint32_t MRHI_NS_MESH_IBO              = 0x20000000u;
inline constexpr uint32_t MRHI_NS_TEXTURE               = 0x30000000u;
inline constexpr uint32_t MRHI_NS_UBO                   = 0x50000000u;

/* Canonical CMD_MRHI_RESOURCE sub-opcodes (1..15, 22..28). */
inline constexpr uint32_t MRHI_RES_CREATE_MATERIAL_VFX  = 1u;
inline constexpr uint32_t MRHI_RES_CREATE_POST_PASS     = 2u;
inline constexpr uint32_t MRHI_RES_DESTROY_PIPELINE     = 3u;
inline constexpr uint32_t MRHI_RES_CREATE_BUFFER        = 4u;
inline constexpr uint32_t MRHI_RES_WRITE_BUFFER         = 5u;
inline constexpr uint32_t MRHI_RES_DESTROY_BUFFER       = 6u;
inline constexpr uint32_t MRHI_RES_CREATE_TEXTURE_RGBA8 = 7u;
inline constexpr uint32_t MRHI_RES_WRITE_TEXTURE_ROWS   = 8u;
inline constexpr uint32_t MRHI_RES_DESTROY_TEXTURE      = 9u;
inline constexpr uint32_t MRHI_RES_CAMERA_OFFSET        = 10u;
inline constexpr uint32_t MRHI_RES_CAPTURE_SCREENSHOT   = 11u;
inline constexpr uint32_t MRHI_RES_WRITE_TEXTURE_SUBRECT = 12u;
inline constexpr uint32_t MRHI_RES_BAKE_ITEM_ICON       = 13u;
inline constexpr uint32_t MRHI_RES_REQUEST_OPAQUE_DEPTH = 15u;
inline constexpr uint32_t MRHI_RES_FAR_PLANE            = 22u;
inline constexpr uint32_t MRHI_RES_FOG_OVERRIDE         = 23u;
inline constexpr uint32_t MRHI_RES_CLOUD_RANGE          = 24u;
inline constexpr uint32_t MRHI_RES_CAMERA_CTRL          = 25u;
inline constexpr uint32_t MRHI_RES_WORLD_ITEMS          = 26u;
inline constexpr uint32_t MRHI_RES_WORLD_TEXT           = 27u;
inline constexpr uint32_t MRHI_RES_UI_ENTITY            = 28u;

/* Exact 24-byte 3D VFX/beam/particle vertex matching mrhi_emit.blood:826. */
struct alignas(4) VfxVert24 {
    float    pos[3];
    float    uv[2];
    uint8_t  color[4];
};
static_assert(sizeof(VfxVert24) == 24u, "VfxVert24 must be exactly 24 bytes");

/* Exact 32-byte 3D world mesh vertex matching Vertex32 / v32.vert. */
struct alignas(4) Vertex32 {
    float    pos[3];
    uint32_t normal_packed;
    float    uv[2];
    uint8_t  color[4];
    uint32_t bone_light;
};
static_assert(sizeof(Vertex32) == 32u, "Vertex32 must be exactly 32 bytes");

/* Exact 32-byte fullscreen look-grade / volumetric fog post-pass push constants. */
struct alignas(4) LookGradePush32 {
    float exposure;
    float saturation;
    float contrast;
    float fog_strength;
    float fog_r;
    float fog_g;
    float fog_b;
    float vignette;
};
static_assert(sizeof(LookGradePush32) == 32u, "LookGradePush32 must be exactly 32 bytes");

/* Exact 48-byte UI quad instance matching ui48.vert (RGBA32F + RGBA16UN + RGBA8UN + ...). */
struct alignas(4) Ui48Instance {
    float    rect[4];      /* @0:  x, y, w, h logical px, top-left origin */
    uint16_t uv[4];        /* @16: u0, v0, u1, v1 UNORM16 */
    uint8_t  color[4];     /* @24: primary RGBA8 */
    uint8_t  style[4];     /* @28: radius_px, border_px, tex_layer, flags */
    uint8_t  color1[4];    /* @32: secondary RGBA8 */
    uint8_t  aux[4];       /* @36: aux0..3 */
    uint16_t clip[4];      /* @40: x0, y0, x1, y1 scissor */
};
static_assert(sizeof(Ui48Instance) == 48u, "Ui48Instance must be exactly 48 bytes");

/* Exact 256-byte FrameUbo matching RenderpearlWorldBridge.java / nebbia_volumetric.frag. */
struct FrameUbo256 {
    float    view_proj[16];      /* @0..63:   column-major viewProj */
    float    cam_pos_fov[4];     /* @64..79:  camX, camY, camZ, effectiveFovDeg */
    float    viewport_time[4];   /* @80..95:  width, height, elapsedSec, partialTick */
    float    cam_rot_rd[4];      /* @96..111: yawDeg, pitchDeg, renderDistanceBlocks, 0 */
    float    light_env[4];       /* @112..127: skyDarken, ambientFloor, nightVision, brightness */
    float    fog_color[4];       /* @128..143: fogR, fogG, fogB, fogA */
    float    sky_color_sun[4];   /* @144..159: skyR, skyG, skyB, sunAngleRad */
    float    sunrise_color[4];   /* @160..175: srR, srG, srB, srA */
    float    fog_ranges[4];      /* @176..191: envStart, envEnd, rdStart, rdEnd */
    float    sky_cloud_rain[4];  /* @192..207: skyEnd, cloudEnd, cloudHeight, rainBrightness */
    float    depth_far_time[4];  /* @208..223: vanillaFar, activeFar, dayTime01, starBrightness */
    float    sun_dir_moon[4];    /* @224..239: -sin(sunAngle), cos(sunAngle), 0, moonAngleRad */
    uint32_t atmo_meta[4];       /* @240..255: cloudColorArgb, rd|(cloudRange<<16), fogType, atmoFlags */
};
static_assert(sizeof(FrameUbo256) == 256u, "FrameUbo256 must be exactly 256 bytes");

struct MrhiCameraOverride {
    float yaw_deg = 0.0f;
    float pitch_deg = 0.0f;
    float roll_deg = 0.0f;
    float fov_mul = 1.0f;
    float far_plane = 0.0f;
    float fog_start = 0.0f;
    float fog_end = 0.0f;
    float fog_rgba[4]{0.0f, 0.0f, 0.0f, 0.0f};
    float cloud_range = 0.0f;
    bool  fog_active = false;
    bool  active = false;
};

/* Lock-free triple-buffered tick->render frame mailbox (never blocks Present on domain lock). */
struct MrhiFramePacket {
    uint64_t frame_index = 0;
    uint32_t width = 0;
    uint32_t height = 0;
    float    gui_scale = 1.0f;
    bool     forward_z = false;
    FrameUbo256 frame_ubo{};
    std::vector<uint8_t> ui_stream;
    std::vector<std::vector<uint8_t>> ui_streams;
    std::vector<uint8_t> world_stream;
    std::vector<uint8_t> post_stream;
};

/* Computes reversed-Z projection matrix (`z' = 1 - z`) from a D3D forward-Z [0,1] column-major
 * projection/viewProj matrix so mod post_pass SPIR-V shaders always observe reversed-Z depth. */
void convert_forward_z_viewproj_to_reversed_z(const float in_col_major[16], float out_col_major[16]) noexcept;

/* Detects whether a D3D projection matrix maps near->0, far->1 (forward-Z) vs near->1, far->0 (reversed-Z). */
bool detect_projection_forward_z(const float proj_col_major[16]) noexcept;

class D3D12MrhiReplayer {
public:
    D3D12MrhiReplayer() = default;
    ~D3D12MrhiReplayer();

    D3D12MrhiReplayer(const D3D12MrhiReplayer &) = delete;
    D3D12MrhiReplayer &operator=(const D3D12MrhiReplayer &) = delete;

#ifdef _WIN32
    /* Fail-closed runtime API check: returns true only if `swapchain` is backed by ID3D12Device.
     * If Bedrock fell back to D3D11, sets an explicit diagnostic in `err_out` and returns false. */
    static bool verify_swapchain_is_d3d12(IDXGISwapChain *swapchain, std::string &err_out);

    /* Initializes standalone D3D12 on Windows WARP software adapter (for offline CI & golden PNG tests). */
    bool init_warp(uint32_t width, uint32_t height, DXGI_FORMAT rtv_format,
                   bool enable_debug_layer, std::string &err_out);

    /* Attaches to RenderDragon's live ID3D12Device + ID3D12CommandQueue (Windows GDK Client). */
    bool attach_live_device(ID3D12Device *device, ID3D12CommandQueue *queue,
                            uint32_t width, uint32_t height, DXGI_FORMAT rtv_format,
                            std::string &err_out);

    void shutdown(bool preserve_staged_cpu = false) noexcept;

    bool is_initialized() const noexcept { return initialized_; }
    bool debug_layer_active() const noexcept { return debug_layer_active_; }
    uint32_t width() const noexcept { return width_; }
    uint32_t height() const noexcept { return height_; }
    DXGI_FORMAT rtv_format() const noexcept { return rtv_format_; }

    /* Handles a CMD_MRHI_RESOURCE sub-op (1..13, 22..25). */
    bool process_resource_record(const MarrowMrhiResourceRecord &rec, std::string &err_out);

    /* Lock-free triple-buffered tick->render handoff. */
    void publish_frame_packet(MrhiFramePacket pkt);
    bool consume_latest_frame_packet(MrhiFramePacket &out);

    /* Uploads a 2D RGBA8 texture into a tracked handle (or subrect of uItem/uFont/uSprite). */
    bool upload_texture_rgba8(uint64_t handle, uint32_t w, uint32_t h, const uint8_t *rgba, std::string &err_out);

    /* Bakes an item/block icon (RGBA8 or TGA source) into slot `slot_idx` of the 4096x4096 uItem atlas
     * (64x64 grid of 64x64 tiles, top-down UV layout matching D3D12). */
    bool bake_item_icon_rgba8(uint32_t slot_idx, uint32_t src_w, uint32_t src_h, const uint8_t *src_rgba,
                              std::string &err_out);

    /* Sets resolver callback for live `MRHI_RES_BAKE_ITEM_ICON` (sub-op 13) icon baking from
     * mounted `.clot` packs and vanilla Bedrock `__brarchive` textures into `MRHI_HANDLE_UI_ITEM`. */
    using ItemIconResolverFn = std::function<bool(uint64_t item_hash, uint32_t &out_w, uint32_t &out_h,
                                                  std::vector<uint8_t> &out_rgba)>;
    void set_item_icon_resolver(ItemIconResolverFn resolver) { icon_resolver_ = std::move(resolver); }
    uint64_t baked_item_icons_count() const noexcept { return baked_item_icons_count_.load(std::memory_order_relaxed); }

    /* Advances the 3-frame live UI upload slab cursor & releases 3-frames-old texture upload
     * staging buffers. Call once per RenderDragon Present BEFORE replaying UI batches. */
    void begin_live_ui_frame() noexcept;

    /* Uploads any dirty CPU-staged MRHI RGBA8 textures (`uFont`/`uKit`/`uItem`/`uSprite`) onto
     * `cmd_list` without stalling the GPU queue (staging buffers stay alive for 3 frames). */
    void sync_dirty_textures_to_cmd_list(ID3D12GraphicsCommandList *cmd_list);

    /* Records PIPE_UI48 draws onto an already-bound RenderDragon backbuffer RTV (alpha-blended
     * on top of Minecraft Bedrock's live scene without clearing!). Uses a persistent 3-frame
     * upload vertex ring so live Present performs zero GPU resource allocations per frame. */
    bool render_ui48_into_bound_target(
        ID3D12GraphicsCommandList *cmd_list,
        const Ui48Instance *instances,
        size_t instance_count,
        uint32_t fb_w,
        uint32_t fb_h,
        float logical_w,
        float logical_h,
        float gui_scale,
        float font_tiled_flag = 0.0f
    );

    /* Executes a full D3D12 WARP/offscreen MRHI UI stream frame (including any dirty staged
     * uFont/uKit/uItem/uSprite textures) and returns top-down RGBA8 + PNG bytes. */
    bool render_mrhi_ui_streams_offscreen_and_capture(
        const std::vector<std::vector<uint8_t>> &streams,
        const float clear_rgba[4],
        std::vector<uint8_t> &out_rgba,
        std::vector<uint8_t> &out_png,
        int32_t &out_draw_calls,
        std::string &err_out
    );

    /* Executes a full D3D12 WARP/offscreen UI48 frame from `instances` onto the offscreen RTV,
     * runs GPU readback with 256-byte row-pitch alignment + BGRA->RGBA swizzle, and returns
     * both top-down RGBA8 pixels and a valid PNG byte buffer. */
    bool render_ui48_offscreen_and_capture(
        const Ui48Instance *instances,
        size_t instance_count,
        float logical_w,
        float logical_h,
        float gui_scale,
        const float clear_rgba[4],
        std::vector<uint8_t> &out_rgba,
        std::vector<uint8_t> &out_png,
        std::string &err_out
    );

    /* Runs the Pass-2-proven depth normalization pass on GPU (WARP or live D3D12): takes a
     * forward-Z [0,1] source depth texture, executes the 1-draw vertical-flip + (1.0 - d)
     * shader pass into HANDLE_MAIN_DEPTH (R32_FLOAT), and reads back the normalized floats. */
    bool normalize_depth_pass_offscreen(
        uint32_t w,
        uint32_t h,
        const float *src_depth_top_down,
        bool src_is_forward_z,
        std::vector<float> &out_normalized_depth,
        std::string &err_out
    );

    /* Copies a scene depth texture (1x or multisampled, sample 0) into a top-down 1x R32_FLOAT
     * Reverse-Z render target, the form mod post passes read. */
    bool resolve_scene_depth_to_revz(
        ID3D12GraphicsCommandList *cmd_list,
        ID3D12Resource *src_depth_srv,
        DXGI_FORMAT src_srv_fmt,
        uint32_t src_samples,
        bool forward_z,
        D3D12_CPU_DESCRIPTOR_HANDLE dst_revz_rtv,
        uint32_t w,
        uint32_t h
    );

    /* Selects the colour target that the next world and post streams draw into. The engine's scene
     * colour is usually multisampled, the back buffer never is. */
    void set_scene_target(DXGI_FORMAT fmt, uint32_t samples) noexcept {
        target_fmt_ = fmt;
        target_samples_ = (samples > 0u) ? samples : 1u;
    }

    /* Replays a live fullscreen MRHI v1 post-pass stream (`nebbia_volumetric`, `vento_air`,
     * custom mod SPIR-V post passes) onto an already-bound RenderDragon backbuffer RTV using
     * SpirvToHlsl-compiled `ps_5_0` PSOs, lazy SCENE_COLOR_COPY, R32_FLOAT Reverse-Z depth, and
     * 3-frame ringed custom mod UBOs (`MRHI_NS_UBO`). */
    int32_t replay_mrhi_post_stream_into_bound_target(
        ID3D12GraphicsCommandList *cmd_list,
        ID3D12Resource *backbuffer_res,
        D3D12_CPU_DESCRIPTOR_HANDLE backbuffer_rtv,
        ID3D12Resource *revz_depth_res_opt,
        const FrameUbo256 &frame_ubo_revz,
        const uint8_t *stream,
        size_t stream_len,
        uint32_t fb_w,
        uint32_t fb_h
    );

    /* offscreen WARP test helper: clears offscreen color, optionally populates a top-down
     * Reverse-Z depth texture, replays a real MRHI post-pass stream, and captures top-down RGBA8 + PNG. */
    bool render_mrhi_post_stream_offscreen_and_capture(
        const FrameUbo256 &frame_ubo_revz,
        const float *revz_depth_top_down_opt,
        const uint8_t *post_stream,
        size_t post_stream_len,
        const float clear_rgba[4],
        std::vector<uint8_t> &out_rgba,
        std::vector<uint8_t> &out_png,
        int32_t &out_draw_calls,
        std::string &err_out
    );

    /* Replays a live MRHI v1 command stream (`CMD_MRHI_SUBMIT`) for PIPE_UI48 onto an
     * already-bound RenderDragon backbuffer RTV using `marrow_mrhi_replay_stream`. */
    int32_t replay_mrhi_ui_stream_into_bound_target(
        ID3D12GraphicsCommandList *cmd_list,
        const uint8_t *stream,
        size_t stream_len,
        uint32_t fb_w,
        uint32_t fb_h
    );

    /* Replays a live 3D World MRHI v1 command stream (`PIPE_VFX_ALPHA`, `PIPE_VFX_ADDITIVE`,
     * `PIPE_DECAL_ALPHA`, `PIPE_VFX_XRAY`, `PIPE_VFX_DASH_ALPHA`, `PIPE_VFX_DASH_ADDITIVE`) onto an
     * already-bound RenderDragon backbuffer RTV (+ optional read-only DSV) with zero per-frame GPU
     * allocations using the 3-frame persistent upload rings and custom MRHI_NS_TEXTURE SRV table. */
    int32_t replay_mrhi_world_stream_into_bound_target(
        ID3D12GraphicsCommandList *cmd_list,
        const FrameUbo256 &frame_ubo,
        bool depth_forward_z,
        DXGI_FORMAT dsv_format,
        const uint8_t *stream,
        size_t stream_len,
        uint32_t fb_w,
        uint32_t fb_h
    );

    /* offscreen WARP test helper: optionally writes an opaque Vertex32 depth occluder,
     * syncs dirty staged MRHI textures, replays a full 3D MRHI v1 world stream against the live
     * D32_FLOAT depth target, and captures top-down RGBA8 + PNG with 0 D3D12 validation errors. */
    bool render_mrhi_world_stream_offscreen_and_capture(
        const FrameUbo256 &frame_ubo,
        bool forward_z,
        const Vertex32 *occluder_verts,
        size_t occluder_vert_count,
        const uint8_t *world_stream,
        size_t world_stream_len,
        const float clear_rgba[4],
        std::vector<uint8_t> &out_rgba,
        std::vector<uint8_t> &out_png,
        int32_t &out_draw_calls,
        std::string &err_out
    );

    /* Executes a full D3D12 3D world + depth-occlusion + post-pass frame offscreen (WARP or live):
     * - Clears color + D32_FLOAT depth (1.0 for forward-Z, 0.0 for reversed-Z)
     * - Draws optional Vertex32 opaque meshes (`PIPE_V32_OPAQUE`) with 112 B push constants
     * - Draws optional VfxVert24 beams/particles (`PIPE_VFX_ALPHA` / `PIPE_VFX_ADDITIVE` / `PIPE_VFX_XRAY`)
     * - Copies scene color + runs optional `PIPE_LOOK_GRADE` fullscreen post-pass reading depth
     * - Reads back top-down RGBA8 + PNG with 0 D3D12 validation errors. */
    bool render_vfx3d_and_post_offscreen(
        const FrameUbo256 &frame_ubo,
        bool forward_z,
        const Vertex32 *mesh_verts,
        size_t mesh_vert_count,
        const float mesh_model_cm[16],
        const VfxVert24 *vfx_verts,
        size_t vfx_vert_count,
        bool vfx_additive,
        const LookGradePush32 *post_grade_opt,
        const float clear_rgba[4],
        std::vector<uint8_t> &out_rgba,
        std::vector<uint8_t> &out_png,
        std::string &err_out
    );

    /* Verifies zero D3D12 InfoQueue validation errors when debug layer is enabled. */
    uint64_t validation_error_count() const noexcept;

    const MrhiCameraOverride &camera_override() const noexcept { return cam_override_; }
    size_t bones_ubo_bytes() const noexcept { return bones_identity_.size() * sizeof(float); }
    uint32_t last_screenshot_seq() const noexcept { return last_screenshot_seq_; }
    const std::vector<uint8_t> &last_screenshot_png() const noexcept { return last_screenshot_png_; }
    size_t cpu_buffer_count() const noexcept { return cpu_buffers_.size(); }
    size_t staged_texture_count() const noexcept;
    size_t ringed_ubo_count() const noexcept;
    uint64_t post_passes_compiled() const noexcept { return post_passes_compiled_.load(std::memory_order_relaxed); }
    std::string last_post_compile_error() const;
    uint64_t world_aux_records_seen() const noexcept { return world_aux_records_seen_; }

private:
    struct RingedUbo {
        uint32_t aligned_size = 256u;
        std::vector<uint8_t> shadow;
        Microsoft::WRL::ComPtr<ID3D12Resource> ring[3];
        uint8_t *mapped[3]{};
        uint8_t dirty_mask = 0x7u;
    };

    struct StagedPostPass {
        uint64_t handle = 0;
        int32_t  priority = 0;
        uint8_t  blend = 0;
        bool     reads_depth = false;
        uint8_t  binding_layout = 0;
        uint32_t push_bytes = 0;
        std::vector<uint8_t> frag_spv;
        bool     compiled = false;
        bool     failed = false;
        bool     reads_scene_color = true;
        std::string error;
        Microsoft::WRL::ComPtr<ID3DBlob> ps_blob;
        std::unordered_map<uint64_t, Microsoft::WRL::ComPtr<ID3D12PipelineState>> psos; /* by target_key() */
    };
    struct PendingSubrect {
        uint32_t x = 0;
        uint32_t y = 0;
        uint32_t w = 0;
        uint32_t h = 0;
        std::vector<uint8_t> rgba;
    };

    struct StagedTextureRgba8 {
        uint32_t width = 0;
        uint32_t height = 0;
        bool sparse_only = false;
        std::vector<uint8_t> rgba;
        std::vector<PendingSubrect> pending_subrects;
        std::vector<PendingSubrect> replay_subrects; /* retained across live device re-attach */
        bool dirty = false;
        Microsoft::WRL::ComPtr<ID3D12Resource> gpu_tex;
        uint32_t gpu_w = 0;
        uint32_t gpu_h = 0;
    };

    bool init_core_pipeline_objects(std::string &err_out);
    bool create_offscreen_targets(uint32_t w, uint32_t h, DXGI_FORMAT fmt, std::string &err_out);
    bool wait_for_gpu() noexcept;
    static int srv_slot_for_texture_handle(uint64_t handle) noexcept;
    static uint32_t sampler_slot_for_handle(uint64_t handle) noexcept;
    int allocate_or_get_srv_slot_locked(uint64_t handle);
    int find_srv_slot_for_texture_handle(uint64_t handle) const;
    ID3D12PipelineState *get_or_create_vfx24_pso(uint64_t pipe_id, DXGI_FORMAT dsv_fmt, bool forward_z);
    bool compile_post_ps(StagedPostPass &pp);
    ID3D12PipelineState *get_or_create_post_pso(StagedPostPass &pp);
    uint64_t target_key() const noexcept {
        return static_cast<uint64_t>(target_fmt_) | (static_cast<uint64_t>(target_samples_) << 16u);
    }
    D3D12_GPU_VIRTUAL_ADDRESS resolve_ringed_ubo_gpu_va(uint64_t handle, uint32_t slot);
    bool ensure_live_scene_copy_tex(uint32_t w, uint32_t h, DXGI_FORMAT fmt);

    bool initialized_ = false;
    bool owns_device_ = false;
    bool debug_layer_active_ = false;
    uint32_t width_ = 0;
    uint32_t height_ = 0;
    DXGI_FORMAT rtv_format_ = DXGI_FORMAT_R8G8B8A8_UNORM;
    DXGI_FORMAT target_fmt_ = DXGI_FORMAT_R8G8B8A8_UNORM;
    uint32_t    target_samples_ = 1u;

    Microsoft::WRL::ComPtr<ID3D12Device>              device_;
    Microsoft::WRL::ComPtr<ID3D12CommandQueue>        queue_;
    Microsoft::WRL::ComPtr<ID3D12CommandAllocator>    cmd_alloc_;
    Microsoft::WRL::ComPtr<ID3D12GraphicsCommandList> cmd_list_;
    Microsoft::WRL::ComPtr<ID3D12Fence>               fence_;
    HANDLE                                            fence_event_ = nullptr;
    uint64_t                                          fence_value_ = 0;

    Microsoft::WRL::ComPtr<ID3D12DescriptorHeap>      rtv_heap_;
    Microsoft::WRL::ComPtr<ID3D12DescriptorHeap>      dsv_heap_;
    Microsoft::WRL::ComPtr<ID3D12DescriptorHeap>      srv_heap_;
    Microsoft::WRL::ComPtr<ID3D12DescriptorHeap>      sampler_heap_;
    uint32_t                                          rtv_desc_size_ = 0;
    uint32_t                                          srv_desc_size_ = 0;
    uint32_t                                          sampler_desc_size_ = 0;

    Microsoft::WRL::ComPtr<ID3D12Resource>            offscreen_rtv_tex_;
    Microsoft::WRL::ComPtr<ID3D12Resource>            offscreen_copy_tex_;
    Microsoft::WRL::ComPtr<ID3D12Resource>            offscreen_dsv_tex_;
    Microsoft::WRL::ComPtr<ID3D12Resource>            white_tex_;
    Microsoft::WRL::ComPtr<ID3D12Resource>            item_atlas_tex_;
    Microsoft::WRL::ComPtr<ID3D12Resource>            live_ui_vb_ring_[3];
    uint8_t                                          *live_ui_vb_mapped_[3]{};
    uint32_t                                          live_ui_vb_slot_ = 0;
    size_t                                            live_ui_vb_cursor_ = 0;
    Microsoft::WRL::ComPtr<ID3D12Resource>            live_frame_ubo_ring_[3];
    uint8_t                                          *live_frame_ubo_mapped_[3]{};
    Microsoft::WRL::ComPtr<ID3D12Resource>            live_post_frame_ubo_ring_[3];
    uint8_t                                          *live_post_frame_ubo_mapped_[3]{};
    Microsoft::WRL::ComPtr<ID3D12Resource>            live_post_pc_ring_[3];
    uint8_t                                          *live_post_pc_mapped_[3]{};
    size_t                                            live_post_pc_cursor_ = 0;
    Microsoft::WRL::ComPtr<ID3D12Resource>            dummy_ubo_;
    Microsoft::WRL::ComPtr<ID3D12Resource>            live_scene_copy_tex_;
    uint32_t                                          live_scene_copy_w_ = 0;
    uint32_t                                          live_scene_copy_h_ = 0;
    DXGI_FORMAT                                       live_scene_copy_fmt_ = DXGI_FORMAT_UNKNOWN;
    Microsoft::WRL::ComPtr<ID3D12Resource>            fallback_revz_depth_tex_;
    Microsoft::WRL::ComPtr<ID3D12Resource>            live_3d_vb_ring_[3];
    uint8_t                                          *live_3d_vb_mapped_[3]{};
    size_t                                            live_3d_vb_cursor_ = 0;
    Microsoft::WRL::ComPtr<ID3D12Resource>            live_3d_ib_ring_[3];
    uint8_t                                          *live_3d_ib_mapped_[3]{};
    size_t                                            live_3d_ib_cursor_ = 0;
    std::vector<Microsoft::WRL::ComPtr<ID3D12Resource>> pending_upload_bufs_[3];
    mutable std::mutex                                tex_mu_;
    std::unordered_map<uint64_t, StagedTextureRgba8>  staged_textures_;
    std::unordered_map<uint64_t, int>                 custom_tex_srv_slot_;
    std::array<bool, 128>                             srv_slot_used_{};

    Microsoft::WRL::ComPtr<ID3D12RootSignature>       ui48_root_sig_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       ui48_pso_;
    Microsoft::WRL::ComPtr<ID3D12RootSignature>       depth_norm_root_sig_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       depth_norm_pso_;
    Microsoft::WRL::ComPtr<ID3D12RootSignature>       depth_revz_root_sig_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       depth_revz_pso_[2]; /* 0 = 1x source, 1 = multisampled */
    Microsoft::WRL::ComPtr<ID3D12RootSignature>       post_pass_root_sig_;
    Microsoft::WRL::ComPtr<ID3DBlob>                  post_pass_vs_blob_;
    Microsoft::WRL::ComPtr<ID3D12RootSignature>       vfx24_root_sig_;
    Microsoft::WRL::ComPtr<ID3DBlob>                  vfx24_vs_blob_;
    Microsoft::WRL::ComPtr<ID3DBlob>                  vfx24_ps_blob_;
    Microsoft::WRL::ComPtr<ID3DBlob>                  vfx24_dash_ps_blob_;
    std::unordered_map<uint64_t, Microsoft::WRL::ComPtr<ID3D12PipelineState>> vfx24_pso_cache_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       vfx24_alpha_fwd_pso_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       vfx24_alpha_rev_pso_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       vfx24_add_fwd_pso_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       vfx24_add_rev_pso_;
    Microsoft::WRL::ComPtr<ID3D12RootSignature>       v32_root_sig_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       v32_opaque_fwd_pso_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       v32_opaque_rev_pso_;
    Microsoft::WRL::ComPtr<ID3D12RootSignature>       look_grade_root_sig_;
    Microsoft::WRL::ComPtr<ID3D12PipelineState>       look_grade_pso_;

    /* Built-in CPU-side mirrors & resources */
    std::vector<float> bones_identity_; /* 256 * 12 floats = 12,288 B */
    MrhiCameraOverride cam_override_{};
    uint32_t           last_screenshot_seq_ = 0;
    std::vector<uint8_t> last_screenshot_png_;
    std::unordered_map<uint64_t, std::vector<uint8_t>> cpu_buffers_;
    mutable std::mutex                                post_mu_;
    std::unordered_map<uint64_t, RingedUbo>           ringed_ubos_;
    std::unordered_map<uint64_t, StagedPostPass>      staged_post_passes_;
    std::atomic<uint64_t>                             post_passes_compiled_{0};
    std::string                                       last_post_compile_error_;
    uint64_t           world_aux_records_seen_ = 0;
    ItemIconResolverFn icon_resolver_;
    std::atomic<uint64_t> baked_item_icons_count_{0};

    /* Lock-free triple-buffered tick->render mailbox */
    std::array<MrhiFramePacket, 3> mailbox_slots_;
    std::atomic<uint32_t>          mailbox_published_{0};
    std::atomic<bool>              mailbox_has_new_{false};
    uint32_t                       mailbox_write_idx_ = 1;
#endif
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_D3D12_MRHI_REPLAYER_HPP */
