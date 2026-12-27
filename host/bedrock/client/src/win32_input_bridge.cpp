#include "marrow/bedrock/win32_input_bridge.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <sstream>

#ifdef _WIN32
#include <windows.h>
#endif

namespace marrow::bedrock {

namespace {

constexpr int32_t kActionRelease = 0;
constexpr int32_t kActionPress = 1;
constexpr int32_t kActionRepeat = 2;
constexpr float   kWheelNotch = 120.0f; /* WHEEL_DELTA */
constexpr size_t  kMaxQueued = 4096;    /* only reached while nobody dispatches hooks */
constexpr uint32_t KMOD_SHIFT = 1u << 0u;
constexpr uint32_t KMOD_CTRL  = 1u << 1u;
constexpr uint32_t KMOD_ALT   = 1u << 2u;

inline int16_t lo_s16(int64_t lp) noexcept {
    return static_cast<int16_t>(static_cast<uint16_t>(lp & 0xFFFF));
}

inline int16_t hi_s16(int64_t lp) noexcept {
    return static_cast<int16_t>(static_cast<uint16_t>((lp >> 16) & 0xFFFF));
}

int32_t f32_bits(float v) noexcept {
    int32_t out;
    std::memcpy(&out, &v, sizeof(out));
    return out;
}

/* ACTION_* order of the SDK: the name in options.txt and Bedrock's default. Keys are Win32 virtual keys,
 * mouse buttons are -99 (left), -98 (right) and -97 (middle). */
struct ActionDefault {
    const char *name;
    const char *codes;
};
constexpr ActionDefault kActions[ActionBindings::kActionCount] = {
    {"forward", "87"},  {"back", "83"},     {"left", "65"},     {"right", "68"},       {"jump", "32"},
    {"sneak", "16"},    {"sprint", "17"},   {"attack", "-99"},  {"use", "-98"},        {"hotbar.1", "49"},
    {"hotbar.2", "50"}, {"hotbar.3", "51"}, {"hotbar.4", "52"}, {"hotbar.5", "53"},    {"hotbar.6", "54"},
    {"hotbar.7", "55"}, {"hotbar.8", "56"}, {"hotbar.9", "57"}, {"drop", "81"},        {"swapOffhand", "70"},
    {"inventory", "69"},
};

} /* namespace */

int32_t win32_vk_to_glfw_key(uint32_t vk, uint64_t lparam) noexcept {
    if (vk >= '0' && vk <= '9') return static_cast<int32_t>(vk);
    if (vk >= 'A' && vk <= 'Z') return static_cast<int32_t>(vk);
    if (vk >= 0x70u && vk <= 0x87u) {
        return GLFW_KEY_F1 + static_cast<int32_t>(vk - 0x70u);
    }
    if (vk >= 0x60u && vk <= 0x69u) {
        return GLFW_KEY_KP_0 + static_cast<int32_t>(vk - 0x60u);
    }
    const bool extended = ((lparam >> 24u) & 1ULL) != 0ULL;
    const bool right_shift = ((lparam >> 16u) & 0xFFULL) == 0x36ULL; /* not an extended key */
    switch (vk) {
        case 0x20u: return GLFW_KEY_SPACE;
        case 0x1Bu: return GLFW_KEY_ESCAPE;
        case 0x0Du: return extended ? GLFW_KEY_KP_ENTER : GLFW_KEY_ENTER;
        case 0x09u: return GLFW_KEY_TAB;
        case 0x08u: return GLFW_KEY_BACKSPACE;
        case 0x2Du: return GLFW_KEY_INSERT;
        case 0x2Eu: return GLFW_KEY_DELETE;
        case 0x27u: return GLFW_KEY_RIGHT;
        case 0x25u: return GLFW_KEY_LEFT;
        case 0x28u: return GLFW_KEY_DOWN;
        case 0x26u: return GLFW_KEY_UP;
        case 0x21u: return GLFW_KEY_PAGE_UP;
        case 0x22u: return GLFW_KEY_PAGE_DOWN;
        case 0x24u: return GLFW_KEY_HOME;
        case 0x23u: return GLFW_KEY_END;
        case 0x10u: return right_shift ? GLFW_KEY_RIGHT_SHIFT : GLFW_KEY_LEFT_SHIFT;
        case 0xA0u: return GLFW_KEY_LEFT_SHIFT;
        case 0xA1u: return GLFW_KEY_RIGHT_SHIFT;
        case 0x11u: return extended ? GLFW_KEY_RIGHT_CTRL : GLFW_KEY_LEFT_CTRL;
        case 0xA2u: return GLFW_KEY_LEFT_CTRL;
        case 0xA3u: return GLFW_KEY_RIGHT_CTRL;
        case 0x12u: return extended ? GLFW_KEY_RIGHT_ALT : GLFW_KEY_LEFT_ALT;
        case 0xA4u: return GLFW_KEY_LEFT_ALT;
        case 0xA5u: return GLFW_KEY_RIGHT_ALT;
        case 0x14u: return GLFW_KEY_CAPS_LOCK;
        case 0x6Eu: return GLFW_KEY_KP_0 + 10; /* decimal */
        case 0x6Fu: return GLFW_KEY_KP_0 + 11; /* divide */
        case 0x6Au: return GLFW_KEY_KP_0 + 12; /* multiply */
        case 0x6Du: return GLFW_KEY_KP_0 + 13; /* subtract */
        case 0x6Bu: return GLFW_KEY_KP_0 + 14; /* add */
        case 0xBAu: return ';';
        case 0xBBu: return '=';
        case 0xBCu: return ',';
        case 0xBDu: return '-';
        case 0xBEu: return '.';
        case 0xBFu: return '/';
        case 0xC0u: return '`';
        case 0xDBu: return '[';
        case 0xDCu: return '\\';
        case 0xDDu: return ']';
        case 0xDEu: return '\'';
        default:    return GLFW_KEY_UNKNOWN;
    }
}

ActionBindings::ActionBindings() {
    for (uint32_t i = 0; i < kActionCount; ++i) bind(i, kActions[i].codes);
}

void ActionBindings::bind(uint32_t action, const std::string &codes) {
    std::vector<int32_t> &out = codes_[action];
    out.clear();
    std::istringstream list(codes);
    for (std::string one; std::getline(list, one, ',');) {
        const int code = std::atoi(one.c_str());
        if (code >= -99 && code <= -97) {
            out.push_back(-(code + 99) - 1);
        } else if (code == 0x10 || code == 0x11 || code == 0x12) { /* shift, control, alt: either side */
            const int32_t left = win32_vk_to_glfw_key(static_cast<uint32_t>(code));
            out.push_back(left);
            out.push_back(left + 4);
        } else if (code > 0) {
            const int32_t key = win32_vk_to_glfw_key(static_cast<uint32_t>(code));
            if (key >= 0) out.push_back(key);
        }
    }
}

void ActionBindings::apply_options(const std::string &options_text) {
    /* Two sets of controls exist; the second one is "full keyboard gameplay". */
    const bool full_keyboard = options_text.find("ctrl_fullkeyboardgameplay:1") != std::string::npos;
    const std::string prefix = full_keyboard ? "keyboard_type_1_key." : "keyboard_type_0_key.";
    std::istringstream lines(options_text);
    for (std::string line; std::getline(lines, line);) {
        if (line.compare(0, prefix.size(), prefix) != 0) continue;
        const size_t colon = line.find(':', prefix.size());
        if (colon == std::string::npos) continue;
        const std::string name = line.substr(prefix.size(), colon - prefix.size());
        for (uint32_t i = 0; i < kActionCount; ++i) {
            if (name == kActions[i].name) bind(i, line.substr(colon + 1));
        }
    }
}

uint32_t ActionBindings::mask_for_key(int32_t glfw_key) const noexcept {
    uint32_t mask = 0;
    for (uint32_t i = 0; glfw_key >= 0 && i < kActionCount; ++i) {
        for (const int32_t code : codes_[i]) {
            if (code == glfw_key) mask |= 1u << i;
        }
    }
    return mask;
}

uint32_t ActionBindings::mask_for_button(int32_t button) const noexcept {
    uint32_t mask = 0;
    for (uint32_t i = 0; button >= 0 && i < kActionCount; ++i) {
        for (const int32_t code : codes_[i]) {
            if (code == -(button + 1)) mask |= 1u << i;
        }
    }
    return mask;
}

uint32_t ActionBindings::held(const MarrowHostFrame *frame) const noexcept {
    if (frame == nullptr) return 0u;
    const uint32_t buttons = marrow_frame_get_u32(frame, MARROW_HF_MOUSE_BUTTONS);
    uint32_t mask = 0;
    for (uint32_t i = 0; i < kActionCount; ++i) {
        for (const int32_t code : codes_[i]) {
            const bool down = code >= 0 ? marrow_frame_get_key_bit(frame, static_cast<uint32_t>(code))
                                        : ((buttons >> static_cast<uint32_t>(-code - 1)) & 1u) != 0u;
            if (down) mask |= 1u << i;
        }
    }
    return mask;
}

void Win32InputBridge::queue(uint32_t kind, int32_t a, int32_t b, uint32_t c) noexcept {
    if (queue_.size() >= kMaxQueued) return;
    queue_.push_back(MarrowEventRecord{static_cast<uint16_t>(kind), static_cast<uint16_t>(mods_mask_), a, b, c});
}

void Win32InputBridge::queue_action_state(const MarrowHostFrame *frame) noexcept {
    const uint32_t actions = in_control_ ? bindings_.held(frame) : 0u;
    if (sent_state_ && actions == sent_actions_ && yaw_ == sent_yaw_ && pitch_ == sent_pitch_) return;
    sent_state_ = true;
    sent_actions_ = actions;
    sent_yaw_ = yaw_;
    sent_pitch_ = pitch_;
    queue(MARROW_EV_ACTION_STATE, static_cast<int32_t>(actions), f32_bits(yaw_),
          static_cast<uint32_t>(f32_bits(pitch_)));
}

void Win32InputBridge::set_bindings(ActionBindings bindings) noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    bindings_ = std::move(bindings);
}

void Win32InputBridge::note_player(float yaw, float pitch, bool in_control, const MarrowHostFrame *frame) noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    if (std::isfinite(yaw) && std::isfinite(pitch)) {
        yaw_ = yaw;
        pitch_ = pitch;
    }
    in_control_ = in_control;
    queue_action_state(frame);
}

bool Win32InputBridge::flush_events(MarrowDualRing *ring) noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    bool input = false;
    size_t sent = 0;
    for (; ring != nullptr && sent < queue_.size(); ++sent) {
        const MarrowEventRecord &ev = queue_[sent];
        uint8_t rec[MARROW_EVENT_RECORD_BYTES];
        marrow_store_u16_le(rec + 0u, ev.kind);
        marrow_store_u16_le(rec + 2u, ev.mods);
        marrow_store_i32_le(rec + 4u, ev.a);
        marrow_store_i32_le(rec + 8u, ev.b);
        marrow_store_u32_le(rec + 12u, ev.c);
        if (!marrow_dual_ring_try_push(ring, rec, sizeof(rec))) break; /* full: the rest goes next time */
        input = input || ev.kind != MARROW_EV_ACTION_STATE;
    }
    queue_.erase(queue_.begin(), queue_.begin() + static_cast<ptrdiff_t>(sent));
    return input;
}

void Win32InputBridge::set_viewport(int32_t fb_w, int32_t fb_h, float gui_scale) noexcept {
    fb_w_ = std::max(1, fb_w);
    fb_h_ = std::max(1, fb_h);
    gui_scale_ = (gui_scale > 0.25f) ? gui_scale : 1.0f;
}

bool Win32InputBridge::handle_wndproc_message(
    uint32_t msg,
    uint64_t wparam,
    int64_t  lparam,
    bool     overlay_active,
    MarrowHostFrame *frame
) noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    const uint64_t lp = static_cast<uint64_t>(lparam);
    const uint32_t scancode = static_cast<uint32_t>((lp >> 16u) & 0x1FFu); /* with the extended-key bit */
    /* A press and its release can both arrive before the next frame, so the held actions go along with each. */
    auto push_press = [&](uint32_t kind, int32_t code, int32_t action, uint32_t actions, uint32_t c) {
        queue(kind, code, action | static_cast<int32_t>(actions << 2u), c);
        queue_action_state(frame);
    };
    auto note_mods = [&](int32_t key, bool down) {
        uint32_t bit = 0u;
        if (key == GLFW_KEY_LEFT_SHIFT || key == GLFW_KEY_RIGHT_SHIFT) bit = KMOD_SHIFT;
        if (key == GLFW_KEY_LEFT_CTRL  || key == GLFW_KEY_RIGHT_CTRL)  bit = KMOD_CTRL;
        if (key == GLFW_KEY_LEFT_ALT   || key == GLFW_KEY_RIGHT_ALT)   bit = KMOD_ALT;
        mods_mask_ = down ? (mods_mask_ | bit) : (mods_mask_ & ~bit);
        if (bit != 0u && frame != nullptr && frame->bytes != nullptr) {
            frame->bytes[MARROW_HF_KEY_MODS_MASK] = static_cast<uint8_t>(mods_mask_);
        }
    };

    switch (msg) {
        case 0x0007u: /* WM_SETFOCUS */ {
            window_focused_ = true;
            if (frame != nullptr) {
                marrow_frame_set_u32(frame, MARROW_HF_CURSOR_GRABBED, cursor_grab_word());
            }
            return false;
        }
        case 0x0008u: /* WM_KILLFOCUS */ {
            window_focused_ = false;
            if (frame != nullptr) release_all_keys_locked(frame);
            if (frame != nullptr) {
                marrow_frame_set_u32(frame, MARROW_HF_CURSOR_GRABBED, cursor_grab_word());
            }
            return false;
        }
        case 0x0100u: /* WM_KEYDOWN */
        case 0x0104u: /* WM_SYSKEYDOWN */
        case 0x0101u: /* WM_KEYUP */
        case 0x0105u: /* WM_SYSKEYUP */ {
            const bool down = (msg == 0x0100u || msg == 0x0104u);
            const bool repeat = down && ((lp >> 30u) & 1u) != 0u;
            const int32_t gk = win32_vk_to_glfw_key(static_cast<uint32_t>(wparam), lp);
            note_mods(gk, down);
            if (gk >= 0 && gk < 512 && frame != nullptr) {
                marrow_frame_set_key_bit(frame, static_cast<uint32_t>(gk), down);
            }
            /* A key without a code of its own still counts, as -1. */
            push_press(MARROW_EV_KEY, gk, !down ? kActionRelease : (repeat ? kActionRepeat : kActionPress),
                       bindings_.mask_for_key(gk), scancode);
            /* The game gets the release of every key it saw go down, or the player would keep walking;
             * and any key whose press was kept from the game has its matching release kept back too. */
            const size_t vk = static_cast<size_t>(wparam & 0xFFu);
            const bool seen_by_game = game_keys_.test(vk);
            const bool keep_from_game = overlay_active || wants_text_input_.load(std::memory_order_acquire);
            if (down) {
                if (keep_from_game && !seen_by_game) {
                    suppressed_keys_.set(vk, true);
                    return true;
                }
                suppressed_keys_.set(vk, false);
                game_keys_.set(vk, true);
                return false;
            }
            if (suppressed_keys_.test(vk)) {
                suppressed_keys_.set(vk, false);
                return true;
            }
            game_keys_.set(vk, false);
            return keep_from_game && !seen_by_game;
        }
        case 0x0102u: /* WM_CHAR */ {
            uint32_t cp = static_cast<uint32_t>(wparam);
            if (cp >= 0xD800u && cp < 0xDC00u) { /* first half of a character beyond the basic plane */
                high_surrogate_ = cp;
                return overlay_active || wants_text_input_;
            }
            if (cp >= 0xDC00u && cp < 0xE000u) {
                cp = high_surrogate_ != 0u ? 0x10000u + ((high_surrogate_ - 0xD800u) << 10u) + (cp - 0xDC00u) : 0u;
            }
            high_surrogate_ = 0u;
            if (cp >= 32u && cp != 127u) {
                queue(MARROW_EV_CHAR, static_cast<int32_t>(cp), 0);
            }
            return overlay_active || wants_text_input_;
        }
        case 0x0200u: /* WM_MOUSEMOVE */ {
            int32_t px = static_cast<int32_t>(lo_s16(lparam));
            int32_t py = static_cast<int32_t>(hi_s16(lparam));
            mouse_x_logical_ = static_cast<int32_t>(std::floor(static_cast<float>(px) / gui_scale_));
            mouse_y_logical_ = static_cast<int32_t>(std::floor(static_cast<float>(py) / gui_scale_));
            if (frame != nullptr) {
                /* Runtime divides HF_MOUSE_X/Y by gui_scale in rt_dispatch_hud_pre. */
                marrow_frame_set_f32(frame, MARROW_HF_MOUSE_X, static_cast<float>(px));
                marrow_frame_set_f32(frame, MARROW_HF_MOUSE_Y, static_cast<float>(py));
            }
            return overlay_active;
        }
        case 0x0201u: /* WM_LBUTTONDOWN */
        case 0x0202u: /* WM_LBUTTONUP */
        case 0x0204u: /* WM_RBUTTONDOWN */
        case 0x0205u: /* WM_RBUTTONUP */
        case 0x0207u: /* WM_MBUTTONDOWN */
        case 0x0208u: /* WM_MBUTTONUP */ {
            int32_t btn = (msg == 0x0201u || msg == 0x0202u) ? 0
                        : (msg == 0x0204u || msg == 0x0205u) ? 1 : 2;
            bool down = (msg == 0x0201u || msg == 0x0204u || msg == 0x0207u);
            if (frame != nullptr) {
                uint32_t cur = marrow_frame_get_u32(frame, MARROW_HF_MOUSE_BUTTONS);
                if (down) cur |= (1u << static_cast<uint32_t>(btn));
                else cur &= ~(1u << static_cast<uint32_t>(btn));
                marrow_frame_set_u32(frame, MARROW_HF_MOUSE_BUTTONS, cur);
            }
            push_press(MARROW_EV_MOUSE_BTN, btn, down ? kActionPress : kActionRelease,
                       bindings_.mask_for_button(btn), 0u);
            const uint8_t bit = static_cast<uint8_t>(1u << static_cast<uint32_t>(btn));
            const bool seen_by_game = (game_buttons_ & bit) != 0u;
            if (down) {
                if (overlay_active && !seen_by_game) {
                    suppressed_buttons_ |= bit;
                    return true;
                }
                suppressed_buttons_ &= static_cast<uint8_t>(~bit);
                game_buttons_ |= bit;
                return false;
            }
            if ((suppressed_buttons_ & bit) != 0u) {
                suppressed_buttons_ &= static_cast<uint8_t>(~bit);
                return true;
            }
            game_buttons_ &= static_cast<uint8_t>(~bit);
            return overlay_active && !seen_by_game;
        }
        case 0x020Au: /* WM_MOUSEWHEEL */ {
            int16_t wheel = static_cast<int16_t>((wparam >> 16u) & 0xFFFFu);
            /* Fine wheels send parts of a notch. */
            queue(MARROW_EV_SCROLL, f32_bits(0.0f), f32_bits(static_cast<float>(wheel) / kWheelNotch));
            return overlay_active;
        }
        default:
            return false;
    }
}

void Win32InputBridge::release_all_keys(MarrowHostFrame *frame) noexcept {
    if (frame == nullptr) return;
    std::lock_guard<std::mutex> lk(mu_);
    release_all_keys_locked(frame);
}

void Win32InputBridge::release_all_keys_locked(MarrowHostFrame *frame) noexcept {
    mods_mask_ = 0u;
    if (frame->bytes != nullptr) frame->bytes[MARROW_HF_KEY_MODS_MASK] = 0u;
    for (uint32_t k = 0; k < 512u; ++k) {
        if (marrow_frame_get_key_bit(frame, k)) {
            marrow_frame_set_key_bit(frame, k, false);
            queue(MARROW_EV_KEY, static_cast<int32_t>(k),
                  kActionRelease | static_cast<int32_t>(bindings_.mask_for_key(static_cast<int32_t>(k)) << 2u));
        }
    }
    marrow_frame_set_u32(frame, MARROW_HF_MOUSE_BUTTONS, 0u);
    queue_action_state(frame);
}

void Win32InputBridge::apply_hud_out_flags(uint32_t out_flags) noexcept {
    if (static_cast<int32_t>(out_flags) < 0) return; /* the runtime was busy: this frame says nothing */
    wants_text_input_.store((out_flags & MARROW_OUT_TEXT_INPUT) != 0u, std::memory_order_release);
    mod_wants_cursor_.store((out_flags & MARROW_OUT_UNGRAB_CURSOR) != 0u && (out_flags & MARROW_OUT_GRAB_CURSOR) == 0u,
                            std::memory_order_release);
}

void Win32InputBridge::apply_input_out_flags(uint32_t out_flags) noexcept {
    if (static_cast<int32_t>(out_flags) < 0) return;
    if ((out_flags & (MARROW_OUT_UNGRAB_CURSOR | MARROW_OUT_GRAB_CURSOR)) != 0u) {
        mod_wants_cursor_.store((out_flags & MARROW_OUT_GRAB_CURSOR) == 0u, std::memory_order_release);
    }
    last_consumed_input_.store((out_flags & MARROW_OUT_CANCEL_EVENT) != 0u, std::memory_order_release);
}

bool Win32InputBridge::is_key_seen_by_game(uint32_t vk) const noexcept {
    return game_keys_.test(static_cast<size_t>(vk & 0xFFu));
}

bool Win32InputBridge::is_button_seen_by_game(int btn) const noexcept {
    if (btn < 0 || btn > 2) return false;
    return (game_buttons_ & static_cast<uint8_t>(1u << static_cast<uint32_t>(btn))) != 0u;
}

void Win32InputBridge::mark_key_suppressed(uint32_t vk) noexcept {
    std::lock_guard<std::mutex> lk(mu_);
    const size_t idx = static_cast<size_t>(vk & 0xFFu);
    game_keys_.set(idx, false);
    suppressed_keys_.set(idx, true);
}

void Win32InputBridge::mark_button_suppressed(int btn) noexcept {
    if (btn < 0 || btn > 2) return;
    std::lock_guard<std::mutex> lk(mu_);
    const uint8_t bit = static_cast<uint8_t>(1u << static_cast<uint32_t>(btn));
    game_buttons_ &= static_cast<uint8_t>(~bit);
    suppressed_buttons_ |= bit;
}

} /* namespace marrow::bedrock */
