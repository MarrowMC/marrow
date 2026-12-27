#include "marrow/bedrock/command_list_tap.hpp"

#ifdef _WIN32

#include <algorithm>
#include <cmath>
#include <cstring>

namespace marrow::bedrock {

namespace {

/* ID3D12GraphicsCommandList vtable slots. */
constexpr size_t kVtReset = 10;
constexpr size_t kVtCopyBufferRegion = 15;
constexpr size_t kVtSetGraphicsRootCbv = 38;

std::atomic<CommandListTap *> g_tap{nullptr};
std::atomic<uint64_t>         g_next_tap_id{1};

using Cl = ID3D12GraphicsCommandList;
HRESULT (STDMETHODCALLTYPE *o_reset)(Cl *, ID3D12CommandAllocator *, ID3D12PipelineState *) = nullptr;
void (STDMETHODCALLTYPE *o_copy)(Cl *, ID3D12Resource *, UINT64, ID3D12Resource *, UINT64, UINT64) = nullptr;
void (STDMETHODCALLTYPE *o_cbv)(Cl *, UINT, D3D12_GPU_VIRTUAL_ADDRESS) = nullptr;

HRESULT STDMETHODCALLTYPE d_reset(Cl *cl, ID3D12CommandAllocator *a, ID3D12PipelineState *p) {
    if (!marrow_recording_flag()) {
        if (CommandListTap *t = g_tap.load(std::memory_order_acquire)) t->note_reset(cl);
    }
    return o_reset(cl, a, p);
}

void STDMETHODCALLTYPE d_copy(Cl *cl, ID3D12Resource *dst, UINT64 dst_at, ID3D12Resource *src, UINT64 src_at, UINT64 n) {
    if (!marrow_recording_flag()) {
        if (CommandListTap *t = g_tap.load(std::memory_order_acquire)) t->note_copy_source(src);
    }
    o_copy(cl, dst, dst_at, src, src_at, n);
}

void STDMETHODCALLTYPE d_cbv(Cl *cl, UINT i, D3D12_GPU_VIRTUAL_ADDRESS va) {
    if (!marrow_recording_flag()) {
        if (CommandListTap *t = g_tap.load(std::memory_order_acquire)) t->note_root_cbv(cl, va);
    }
    o_cbv(cl, i, va);
}

bool near_all(const float *a, const float *b, size_t n, float eps) noexcept {
    for (size_t i = 0; i < n; ++i) {
        if (!(std::fabs(a[i] - b[i]) <= eps)) return false;
    }
    return true;
}

void view_proj(const GdkCameraSample &c, float out[16]) noexcept {
    for (int col = 0; col < 4; ++col) {
        for (int row = 0; row < 4; ++row) {
            float s = 0.0f;
            for (int k = 0; k < 4; ++k) s += c.proj_cm[k * 4 + row] * c.view_cm[col * 4 + k];
            out[col * 4 + row] = s;
        }
    }
}

} /* namespace */

bool &marrow_recording_flag() noexcept {
    thread_local bool f = false;
    return f;
}

/* ---- CommandListTap ---------------------------------------------------------------------------- */

CommandListTap::CommandListTap() : id_(g_next_tap_id.fetch_add(1u)) {}
CommandListTap::~CommandListTap() { detach(); }

bool CommandListTap::attach(ID3D12GraphicsCommandList *live_cl, std::string &err_out) {
    if (live_cl == nullptr) return false;
    if (is_attached()) return true;
    std::lock_guard<std::mutex> lk(attach_mu_);
    if (is_attached()) return true;
    void **vt = *reinterpret_cast<void ***>(live_cl);
    /* The originals must be readable before any other thread can enter a detour. */
    o_reset = reinterpret_cast<decltype(o_reset)>(vt[kVtReset]);
    o_copy = reinterpret_cast<decltype(o_copy)>(vt[kVtCopyBufferRegion]);
    o_cbv = reinterpret_cast<decltype(o_cbv)>(vt[kVtSetGraphicsRootCbv]);
    g_tap.store(this, std::memory_order_release);
    void *orig = nullptr;
    if (!hooks_.install_vtable(&vt[kVtReset], reinterpret_cast<void *>(&d_reset), &orig, err_out) ||
        !hooks_.install_vtable(&vt[kVtCopyBufferRegion], reinterpret_cast<void *>(&d_copy), &orig, err_out) ||
        !hooks_.install_vtable(&vt[kVtSetGraphicsRootCbv], reinterpret_cast<void *>(&d_cbv), &orig, err_out)) {
        hooks_.uninstall_all();
        g_tap.store(nullptr, std::memory_order_release);
        return false;
    }
    attached_vtable_.store(vt, std::memory_order_release);
    return true;
}

void CommandListTap::detach() noexcept {
    std::lock_guard<std::mutex> lk(attach_mu_);
    if (attached_vtable_.exchange(nullptr, std::memory_order_acq_rel) == nullptr) return;
    g_tap.store(nullptr, std::memory_order_release);
    hooks_.uninstall_all(); /* the originals stay valid for a thread that is still inside a detour */
    std::lock_guard<std::mutex> up(upload_mu_);
    release(found_);
    release(upload_);
}

static TapTargetInfo describe_target(ID3D12Resource *res, DXGI_FORMAT view_format) {
    const D3D12_RESOURCE_DESC d = res->GetDesc();
    TapTargetInfo ti{};
    ti.resource = res;
    ti.width = static_cast<uint32_t>(d.Width);
    ti.height = d.Height;
    ti.samples = d.SampleDesc.Count;
    ti.res_format = d.Format;
    ti.view_format = (view_format != DXGI_FORMAT_UNKNOWN) ? view_format : d.Format;
    ti.flags = d.Flags;
    return ti;
}

void CommandListTap::note_rtv(ID3D12Resource *res, const D3D12_RENDER_TARGET_VIEW_DESC *desc, D3D12_CPU_DESCRIPTOR_HANDLE slot) {
    TapTargetInfo ti{};
    if (res != nullptr) ti = describe_target(res, desc != nullptr ? desc->Format : DXGI_FORMAT_UNKNOWN);
    std::lock_guard<std::mutex> lk(targets_mu_);
    if (res != nullptr) targets_[slot.ptr] = ti;
    else targets_.erase(slot.ptr);
}

void CommandListTap::note_dsv(ID3D12Resource *res, const D3D12_DEPTH_STENCIL_VIEW_DESC *desc, D3D12_CPU_DESCRIPTOR_HANDLE slot) {
    TapTargetInfo ti{};
    if (res != nullptr) ti = describe_target(res, desc != nullptr ? desc->Format : DXGI_FORMAT_UNKNOWN);
    std::lock_guard<std::mutex> lk(targets_mu_);
    if (res != nullptr) targets_[slot.ptr] = ti;
    else targets_.erase(slot.ptr);
}

bool CommandListTap::find_target(D3D12_CPU_DESCRIPTOR_HANDLE slot, TapTargetInfo &out) const {
    std::lock_guard<std::mutex> lk(targets_mu_);
    auto it = targets_.find(slot.ptr);
    if (it == targets_.end()) return false;
    out = it->second;
    return true;
}

TapListRecord *CommandListTap::record_of(ID3D12GraphicsCommandList *cl) noexcept {
    /* A list is recorded by one thread at a time, so remembering the last one per thread is enough. */
    thread_local uint64_t cached_id = 0;
    thread_local const void *cached_cl = nullptr;
    thread_local TapListRecord *cached = nullptr;
    if (cached_id == id_ && cached_cl == cl) return cached;
    std::lock_guard<std::mutex> lk(records_mu_);
    auto &slot = records_[cl];
    if (!slot) slot = std::make_unique<TapListRecord>();
    cached_id = id_;
    cached_cl = cl;
    cached = slot.get();
    return cached;
}

const TapListRecord *CommandListTap::find_record(ID3D12CommandList *cl) const {
    std::lock_guard<std::mutex> lk(records_mu_);
    auto it = records_.find(cl);
    return (it != records_.end()) ? it->second.get() : nullptr;
}

void CommandListTap::note_reset(ID3D12GraphicsCommandList *cl) { record_of(cl)->reset(); }

void CommandListTap::note_set_targets(ID3D12GraphicsCommandList *cl, UINT num, const D3D12_CPU_DESCRIPTOR_HANDLE *rtvs,
                                      const D3D12_CPU_DESCRIPTOR_HANDLE *dsv) {
    TapPass p{};
    if (num > 0u && rtvs != nullptr) find_target(rtvs[0], p.color);
    if (dsv != nullptr) find_target(*dsv, p.depth);
    TapListRecord *r = record_of(cl);
    /* RenderDragon often binds the same pair several times in a row. */
    if (!r->passes.empty()) {
        const TapPass &last = r->passes.back();
        if (last.color.resource == p.color.resource && last.depth.resource == p.depth.resource) return;
    }
    r->passes.push_back(p);
}

void CommandListTap::note_clear_depth(ID3D12GraphicsCommandList *cl, D3D12_CPU_DESCRIPTOR_HANDLE dsv, FLOAT depth) {
    TapListRecord *r = record_of(cl);
    TapTargetInfo ti{};
    if (!find_target(dsv, ti)) return;
    if (r->passes.empty() || r->passes.back().depth.resource != ti.resource) {
        TapPass p{};
        p.depth = ti;
        r->passes.push_back(p);
    }
    TapPass &p = r->passes.back();
    p.clears_depth = true;
    p.clear_depth = depth;
    p.drew_before_clear = r->drew;
}

void CommandListTap::note_barriers(ID3D12GraphicsCommandList *cl, UINT num, const D3D12_RESOURCE_BARRIER *barriers) {
    TapListRecord *r = record_of(cl);
    for (UINT i = 0; i < num; ++i) {
        const D3D12_RESOURCE_BARRIER &b = barriers[i];
        if (b.Type != D3D12_RESOURCE_BARRIER_TYPE_TRANSITION || b.Flags == D3D12_RESOURCE_BARRIER_FLAG_BEGIN_ONLY) continue;
        r->transitions.push_back({b.Transition.pResource, b.Transition.StateBefore, b.Transition.StateAfter});
    }
}

void CommandListTap::note_root_cbv(ID3D12GraphicsCommandList *cl, D3D12_GPU_VIRTUAL_ADDRESS va) {
    TapListRecord *r = record_of(cl);
    r->drew = true; /* every engine draw sets its constants first */
    if (r->passes.empty() || va == 0u) return;
    TapPass &p = r->passes.back();
    if (p.num_cbvs < TapPass::kMaxCbvs) p.cbvs[p.num_cbvs++] = va;
}

void CommandListTap::release(UploadBuffer &b) noexcept {
    if (b.resource) b.resource->Unmap(0, nullptr);
    b = UploadBuffer{};
}

void CommandListTap::note_copy_source(ID3D12Resource *src) {
    const uint64_t want = wanted_va_.load(std::memory_order_relaxed);
    if (want == 0u || src == nullptr) return;
    UploadBuffer b{};
    b.gpu = src->GetGPUVirtualAddress();
    b.size = src->GetDesc().Width;
    if (b.gpu == 0u || want < b.gpu || want >= b.gpu + b.size) return;
    std::lock_guard<std::mutex> lk(upload_mu_);
    if (wanted_va_.exchange(0u, std::memory_order_relaxed) == 0u) return; /* another thread was faster */
    /* Mapping a mapped resource again gives the same address. It fails for memory the CPU cannot see. */
    const D3D12_RANGE nothing{0, 0};
    void *p = nullptr;
    if (FAILED(src->Map(0, &nothing, &p)) || p == nullptr) return;
    b.resource = src;
    b.cpu = static_cast<const uint8_t *>(p);
    release(found_);
    found_ = std::move(b);
    has_found_.store(true, std::memory_order_release);
}

const float *CommandListTap::constants(uint64_t va, size_t n) {
    if (has_found_.load(std::memory_order_acquire)) {
        std::lock_guard<std::mutex> lk(upload_mu_);
        release(upload_);
        upload_ = std::move(found_);
        found_ = UploadBuffer{};
        has_found_.store(false, std::memory_order_relaxed);
    }
    if (upload_.cpu == nullptr || va < upload_.gpu || va + n * sizeof(float) > upload_.gpu + upload_.size) return nullptr;
    return reinterpret_cast<const float *>(upload_.cpu + (va - upload_.gpu));
}

/* ---- EngineCameraReader ------------------------------------------------------------------------ */

bool EngineCameraReader::holds_camera(const float *m, const GdkCameraSample &cam) noexcept {
    if (!cam.valid) return false;
    if (near_all(m, cam.proj_cm, 16, 2e-5f) && near_all(m + 16, cam.view_cm, 16, 2e-5f)) return true;
    float vp[16];
    view_proj(cam, vp);
    return near_all(m, vp, 16, 1e-4f);
}

float EngineCameraReader::position_error(const float *m, const GdkCameraSample &cam) noexcept {
    static constexpr float kIdentity[12] = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
    if (!near_all(m, cam.proj_cm, 16, 2e-5f) || !near_all(m + 32, kIdentity, 12, 0.0f) || m[47] != 1.0f) return -1.0f;
    double worst = 0.0;
    for (int i = 0; i < 3; ++i) {
        const double chunks = (static_cast<double>(m[44 + i]) + cam.cam[i]) / 16.0;
        worst = std::max(worst, std::fabs(chunks - std::round(chunks)) * 16.0);
    }
    return static_cast<float>(worst);
}

bool EngineCameraReader::read(uint64_t va, float out[kNumFloats]) const {
    const float *p = tap_.constants(va, kNumFloats);
    if (p == nullptr) return false;
    std::memcpy(out, p, kNumFloats * sizeof(float)); /* write-combined memory: read it once, in order */
    return true;
}

bool EngineCameraReader::is_world_buffer(uint64_t va, const GdkCameraSample *cams, size_t num_cams) const {
    float m[48];
    if (!read(va, m)) return false;
    for (size_t i = 0; i < num_cams; ++i) {
        if (holds_camera(m, cams[i])) return true;
    }
    return false;
}

int EngineCameraReader::match(const std::vector<uint64_t> &vas, const GdkCameraSample *cams, size_t num_cams) {
    located_ = false;
    int by_rotation = -1;
    int by_position = -1;
    float best_err = 0.05f;
    for (uint64_t va : vas) {
        float m[kNumFloats];
        if (!read(va, m)) continue;
        located_ = true;
        for (size_t i = 0; i < num_cams; ++i) {
            if (!holds_camera(m, cams[i])) continue;
            if (by_rotation < 0) by_rotation = static_cast<int>(i);
            /* Rotation alone cannot tell two frames apart while the player only walks. */
            const float e = position_error(m, cams[i]);
            if (e >= 0.0f && e < best_err - 1e-5f) {
                best_err = e;
                by_position = static_cast<int>(i);
            }
        }
        if (by_position >= 0) break;
    }
    if (!located_ && !vas.empty()) tap_.want_constants(vas[next_wanted_++ % vas.size()]);
    return (by_position >= 0) ? by_position : by_rotation;
}

} /* namespace marrow::bedrock */

#endif /* _WIN32 */
