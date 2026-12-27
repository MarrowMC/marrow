#include "marrow/bedrock/game_input_gate.hpp"

#ifdef _WIN32

namespace marrow::bedrock {

namespace {

/* IGameInput of GameInput v2, the version Bedrock asks for. */
const IID kIidGameInputV2 = {0xBBAA66D2, 0x837A, 0x40F7, {0xA3, 0x03, 0x91, 0x7D, 0x50, 0x09, 0x55, 0xF4}};
constexpr uint32_t kKindMouse = 0x20u;
constexpr HRESULT  kReadingNotFound = static_cast<HRESULT>(0x838A0003L);

/* IGameInput and IGameInputReading vtable slots. */
constexpr size_t kVtGetCurrentReading = 4;
constexpr size_t kVtGetNextReading = 5;
constexpr size_t kVtGetMouseState = 14;

using CurrentReadingFn = HRESULT(STDMETHODCALLTYPE *)(void *, uint32_t, void *, IUnknown **);
using NextReadingFn    = HRESULT(STDMETHODCALLTYPE *)(void *, void *, uint32_t, void *, IUnknown **);
using MouseStateFn     = bool(STDMETHODCALLTYPE *)(void *, GameInputMouse *);

std::atomic<GameInputGate *> g_gate{nullptr};
CurrentReadingFn          o_current = nullptr;
NextReadingFn             o_next = nullptr;
std::atomic<MouseStateFn> o_mouse{nullptr};
thread_local const void  *t_device = nullptr; /* whose reading this thread fetched last */

HRESULT STDMETHODCALLTYPE d_current(void *self, uint32_t kinds, void *device, IUnknown **out) {
    if (GameInputGate *g = g_gate.load(std::memory_order_acquire)) {
        if (!g->lets_through(kinds)) {
            if (out != nullptr) *out = nullptr;
            return kReadingNotFound;
        }
        t_device = device;
        const HRESULT hr = o_current(self, kinds, device, out);
        if (SUCCEEDED(hr) && kinds == kKindMouse && out != nullptr && *out != nullptr) g->hook_reading(*out);
        return hr;
    }
    return o_current(self, kinds, device, out);
}

HRESULT STDMETHODCALLTYPE d_next(void *self, void *after, uint32_t kinds, void *device, IUnknown **out) {
    if (GameInputGate *g = g_gate.load(std::memory_order_acquire)) {
        if (!g->lets_through(kinds)) {
            if (out != nullptr) *out = nullptr;
            return kReadingNotFound;
        }
        t_device = device;
    }
    return o_next(self, after, kinds, device, out);
}

bool STDMETHODCALLTYPE d_mouse(void *reading, GameInputMouse *state) {
    const MouseStateFn original = o_mouse.load(std::memory_order_acquire);
    const bool ok = original != nullptr && original(reading, state);
    if (GameInputGate *g = g_gate.load(std::memory_order_acquire); ok && g != nullptr && state != nullptr) {
        g->filter_mouse(t_device, *state);
    }
    return ok;
}

} /* namespace */

bool GameInputGate::install(std::string &err_out) {
    if (installed()) return true;
    HMODULE dll = GetModuleHandleW(L"GameInputRedist.dll");
    if (dll == nullptr) dll = GetModuleHandleW(L"GameInput.dll");
    if (dll == nullptr) return false;
    using CreateFn = HRESULT(WINAPI *)(IUnknown **);
    const auto create = reinterpret_cast<CreateFn>(GetProcAddress(dll, "GameInputCreate"));
    IUnknown *first = nullptr;
    IUnknown *input = nullptr;
    if (create == nullptr || FAILED(create(&first)) || first == nullptr) {
        err_out = "GameInputCreate failed";
        return false;
    }
    const HRESULT hr = first->QueryInterface(kIidGameInputV2, reinterpret_cast<void **>(&input));
    first->Release();
    if (FAILED(hr) || input == nullptr) {
        err_out = "GameInput v2 is not available";
        return false;
    }
    void **vt = *reinterpret_cast<void ***>(input);
    o_current = reinterpret_cast<CurrentReadingFn>(vt[kVtGetCurrentReading]);
    o_next = reinterpret_cast<NextReadingFn>(vt[kVtGetNextReading]);
    g_gate.store(this, std::memory_order_release);
    void *orig = nullptr;
    std::unique_lock<std::mutex> lk(mu_);
    const bool ok =
        hooks_.install_vtable(&vt[kVtGetCurrentReading], reinterpret_cast<void *>(&d_current), &orig, err_out) &&
        hooks_.install_vtable(&vt[kVtGetNextReading], reinterpret_cast<void *>(&d_next), &orig, err_out);
    lk.unlock();
    input->Release();
    if (!ok) {
        hooks_.uninstall_all();
        g_gate.store(nullptr, std::memory_order_release);
        return false;
    }
    installed_.store(true, std::memory_order_release);
    return true;
}

void GameInputGate::hook_reading(IUnknown *reading) {
    if (o_mouse.load(std::memory_order_acquire) != nullptr) return;
    std::lock_guard<std::mutex> lk(mu_);
    if (o_mouse.load(std::memory_order_acquire) != nullptr) return;
    void **vt = *reinterpret_cast<void ***>(reading);
    o_mouse.store(reinterpret_cast<MouseStateFn>(vt[kVtGetMouseState]), std::memory_order_release);
    void *orig = nullptr;
    std::string err;
    mouse_hooked_.store(hooks_.install_vtable(&vt[kVtGetMouseState], reinterpret_cast<void *>(&d_mouse), &orig, err),
                        std::memory_order_release);
}

void GameInputGate::uninstall() noexcept {
    if (!installed_.exchange(false, std::memory_order_acq_rel)) return;
    g_gate.store(nullptr, std::memory_order_release);
    std::lock_guard<std::mutex> lk(mu_);
    hooks_.uninstall_all(); /* the originals stay valid for a thread that is still inside a detour */
    mouse_hooked_.store(false, std::memory_order_release);
    o_mouse.store(nullptr, std::memory_order_release);
}

void GameInputGate::move_mouse(int dx, int dy) noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    pending_dx_ += dx;
    pending_dy_ += dy;
}

void GameInputGate::set_cursor(int screen_x, int screen_y) noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    has_cursor_ = true;
    cursor_x_ = screen_x;
    cursor_y_ = screen_y;
}

void GameInputGate::press_button(uint32_t mask, bool down) noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    buttons_ = down ? (buttons_ | mask) : (buttons_ & ~mask);
}

bool GameInputGate::lets_through(uint32_t kinds) noexcept {
    reads_.fetch_add(1u, std::memory_order_relaxed);
    if (!hidden_.load(std::memory_order_acquire) && !captured_.load(std::memory_order_acquire)) return true;
    if (kinds != kKindMouse) return false;
    /* Mouse readings pass and get filtered. */
    return o_mouse.load(std::memory_order_acquire) == nullptr || mouse_hooked_.load(std::memory_order_acquire);
}

void GameInputGate::filter_mouse(const void *device, GameInputMouse &state) {
    std::lock_guard<std::mutex> lk(mu_);
    Mouse &m = mice_[device];
    const bool hidden = hidden_.load(std::memory_order_acquire);
    const bool captured = captured_.load(std::memory_order_acquire);
    if (hidden || captured) {
        if (main_mouse_ == nullptr) main_mouse_ = device;
        if (!m.seen) m.last = state;
        m.last.buttons = 0u;
        if (hidden && device == main_mouse_) {
            if (!captured) {
                m.last.x += pending_dx_;
                m.last.y += pending_dy_;
                m.last.buttons = buttons_;
            }
            if (has_cursor_) {
                m.last.abs_x = cursor_x_;
                m.last.abs_y = cursor_y_;
            }
            pending_dx_ = 0;
            pending_dy_ = 0;
        }
        m.held_back = true;
        state = m.last;
    } else {
        if (m.held_back) {
            m.held_back = false;
            m.off_x = m.last.x - state.x;
            m.off_y = m.last.y - state.y;
            m.off_wx = m.last.wheel_x - state.wheel_x;
            m.off_wy = m.last.wheel_y - state.wheel_y;
        }
        state.x += m.off_x;
        state.y += m.off_y;
        state.wheel_x += m.off_wx;
        state.wheel_y += m.off_wy;
        m.last = state;
    }
    m.seen = true;
}

} /* namespace marrow::bedrock */

#endif /* _WIN32 */
