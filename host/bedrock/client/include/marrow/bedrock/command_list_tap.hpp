/* CommandListTap: remembers, per engine command list, the few facts Marrow needs to find its place
 * in RenderDragon's frame (Windows GDK only, MIT).
 *
 * RenderDragon records every view into its own command list, on several threads, and submits them all
 * in one ExecuteCommandLists call. The recording order says nothing; only the submission order does.
 * So each list gets a small record while it is being recorded, and the hook reads the records in
 * submission order to insert Marrow's own list between the world and the first-person hand.
 */

#ifndef MARROW_BEDROCK_COMMAND_LIST_TAP_HPP
#define MARROW_BEDROCK_COMMAND_LIST_TAP_HPP

#ifdef _WIN32

#include "marrow/bedrock/bedrock_spi.hpp"
#include "marrow/bedrock/hook_engine.hpp"

#include <d3d12.h>
#include <wrl/client.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

/* What a render-target or depth descriptor slot points at. The resource is NOT add-ref'd (a held back
 * buffer would make ResizeBuffers fail), so use it only for lists the engine is submitting right now. */
struct TapTargetInfo {
    ID3D12Resource *resource = nullptr;
    uint32_t        width = 0;
    uint32_t        height = 0;
    uint32_t        samples = 1;
    DXGI_FORMAT     view_format = DXGI_FORMAT_UNKNOWN;
    DXGI_FORMAT     res_format = DXGI_FORMAT_UNKNOWN;
    D3D12_RESOURCE_FLAGS flags = D3D12_RESOURCE_FLAG_NONE;
};

/* One OMSetRenderTargets block of a list. */
struct TapPass {
    static constexpr uint32_t kMaxCbvs = 6;
    TapTargetInfo color;
    TapTargetInfo depth;
    bool          clears_depth = false;
    bool          drew_before_clear = false; /* the list had already drawn when it cleared the depth */
    float         clear_depth = 1.0f;
    uint32_t      num_cbvs = 0;
    uint64_t      cbvs[kMaxCbvs]{};          /* first root constant buffers, GPU addresses */
};

struct TapTransition {
    ID3D12Resource       *resource = nullptr;
    D3D12_RESOURCE_STATES before = D3D12_RESOURCE_STATE_COMMON;
    D3D12_RESOURCE_STATES after = D3D12_RESOURCE_STATE_COMMON;
};

struct TapListRecord {
    std::vector<TapPass>       passes;
    std::vector<TapTransition> transitions;
    bool                       drew = false;

    void reset() noexcept {
        passes.clear();
        transitions.clear();
        drew = false;
    }
};

class CommandListTap {
public:
    CommandListTap();
    ~CommandListTap();

    /* Patches the vtable shared by the direct command lists of the live device. */
    bool attach(ID3D12GraphicsCommandList *live_cl, std::string &err_out);
    void detach() noexcept;
    bool is_attached() const noexcept { return attached_vtable_.load(std::memory_order_acquire) != nullptr; }

    /* Fed by the CreateRenderTargetView / CreateDepthStencilView hooks. */
    void note_rtv(ID3D12Resource *res, const D3D12_RENDER_TARGET_VIEW_DESC *desc, D3D12_CPU_DESCRIPTOR_HANDLE slot);
    void note_dsv(ID3D12Resource *res, const D3D12_DEPTH_STENCIL_VIEW_DESC *desc, D3D12_CPU_DESCRIPTOR_HANDLE slot);
    bool find_target(D3D12_CPU_DESCRIPTOR_HANDLE slot, TapTargetInfo &out) const;

    /* Fed by the command-list hooks. */
    void note_reset(ID3D12GraphicsCommandList *cl);
    void note_set_targets(ID3D12GraphicsCommandList *cl, UINT num, const D3D12_CPU_DESCRIPTOR_HANDLE *rtvs,
                          const D3D12_CPU_DESCRIPTOR_HANDLE *dsv);
    void note_clear_depth(ID3D12GraphicsCommandList *cl, D3D12_CPU_DESCRIPTOR_HANDLE dsv, FLOAT depth);
    void note_barriers(ID3D12GraphicsCommandList *cl, UINT num, const D3D12_RESOURCE_BARRIER *barriers);
    void note_root_cbv(ID3D12GraphicsCommandList *cl, D3D12_GPU_VIRTUAL_ADDRESS va);

    void note_copy_source(ID3D12Resource *src);

    /* The record of a list since its last Reset; nullptr when it was never seen. */
    const TapListRecord *find_record(ID3D12CommandList *cl) const;

    /* CPU view of `n` floats of the engine's constants at `va`; nullptr when they are not in the known
     * upload buffer. Only for the thread that submits, and only for lists it is submitting right now. */
    const float *constants(uint64_t va, size_t n);
    /* Asks for the upload buffer around `va`: it is picked up the next time the engine copies from it. */
    void want_constants(uint64_t va) noexcept { wanted_va_.store(va, std::memory_order_relaxed); }

private:
    /* The engine keeps the constants of all draws in one big ring that it mapped before Marrow was loaded.
     * It also copies small buffer updates out of that ring, and such a copy names the resource. */
    struct UploadBuffer {
        Microsoft::WRL::ComPtr<ID3D12Resource> resource;
        const uint8_t *cpu = nullptr;
        uint64_t       gpu = 0;
        uint64_t       size = 0;
    };
    TapListRecord *record_of(ID3D12GraphicsCommandList *cl) noexcept;
    static void release(UploadBuffer &b) noexcept;

    HookManager          hooks_;
    std::atomic<void **> attached_vtable_{nullptr};
    std::mutex           attach_mu_;
    const uint64_t       id_;

    mutable std::mutex   targets_mu_;
    std::unordered_map<SIZE_T, TapTargetInfo> targets_;

    mutable std::mutex   records_mu_;
    std::unordered_map<const void *, std::unique_ptr<TapListRecord>> records_;

    std::atomic<uint64_t> wanted_va_{0};
    std::atomic<bool>     has_found_{false};
    std::mutex            upload_mu_;
    UploadBuffer          found_;  /* set by a recording thread, guarded by upload_mu_ */
    UploadBuffer          upload_; /* in use, owned by the submitting thread */
};

/* Finds out with which camera the engine drew a frame, by reading the matrices it uploaded for it.
 *
 * The game's main thread runs up to a few frames ahead of the render thread and may skip frames, so
 * neither "the newest camera" nor counting is right. */
class EngineCameraReader {
public:
    explicit EngineCameraReader(CommandListTap &tap) noexcept : tap_(tap) {}

    /* Returns the index into `cams` (newest first) used by the constants at `vas`, or -1. */
    int match(const std::vector<uint64_t> &vas, const GdkCameraSample *cams, size_t num_cams);
    /* True when `va` holds the world matrices of one of `cams`. */
    bool is_world_buffer(uint64_t va, const GdkCameraSample *cams, size_t num_cams) const;
    /* True when the constants of the last frame could be read. */
    bool located() const noexcept { return located_; }

    /* `m` starts with [proj][view] or with [proj*view] of `cam` (column-major). */
    static bool holds_camera(const float *m, const GdkCameraSample &cam) noexcept;
    /* Distance in blocks between `cam` and the chunk-relative model matrix behind [proj][view]; < 0 if none. */
    static float position_error(const float *m, const GdkCameraSample &cam) noexcept;

private:
    static constexpr size_t kNumFloats = 48;
    bool read(uint64_t va, float out[kNumFloats]) const;

    CommandListTap &tap_;
    bool            located_ = false;
    size_t          next_wanted_ = 0;
};

/* True while this thread records Marrow's own work, so the hooks leave it alone. */
bool &marrow_recording_flag() noexcept;

struct MarrowRecordingScope {
    MarrowRecordingScope() noexcept : prev_(marrow_recording_flag()) { marrow_recording_flag() = true; }
    ~MarrowRecordingScope() { marrow_recording_flag() = prev_; }
    MarrowRecordingScope(const MarrowRecordingScope &) = delete;
    MarrowRecordingScope &operator=(const MarrowRecordingScope &) = delete;
private:
    bool prev_;
};

} /* namespace marrow::bedrock */

#endif /* _WIN32 */
#endif /* MARROW_BEDROCK_COMMAND_LIST_TAP_HPP */
