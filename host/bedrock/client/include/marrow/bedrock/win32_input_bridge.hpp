/* Win32InputBridge: translates Win32 WndProc keyboard, char, mouse, and scroll messages
 * into Marrow's canonical GLFW key codes, HostFrame 64-byte key bitmap, and EV_* records,
 * plus DPI-normalized logical GUI coordinates and cursor grab state.
 *
 * Messages arrive on the window thread, while the runtime reads its event ring on the thread that
 * dispatches the hooks. Records therefore wait in a queue here until that thread calls flush_events().
 */

#ifndef MARROW_BEDROCK_WIN32_INPUT_BRIDGE_HPP
#define MARROW_BEDROCK_WIN32_INPUT_BRIDGE_HPP

#include "marrow_host_core.h"

#include <array>
#include <atomic>
#include <bitset>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

namespace marrow::bedrock {

/* Canonical GLFW key code constants matching packages/engine/input/lib.blood. */
inline constexpr int32_t GLFW_KEY_UNKNOWN    = -1;
inline constexpr int32_t GLFW_KEY_SPACE      = 32;
inline constexpr int32_t GLFW_KEY_ESCAPE     = 256;
inline constexpr int32_t GLFW_KEY_ENTER      = 257;
inline constexpr int32_t GLFW_KEY_TAB        = 258;
inline constexpr int32_t GLFW_KEY_BACKSPACE  = 259;
inline constexpr int32_t GLFW_KEY_INSERT     = 260;
inline constexpr int32_t GLFW_KEY_DELETE     = 261;
inline constexpr int32_t GLFW_KEY_RIGHT      = 262;
inline constexpr int32_t GLFW_KEY_LEFT       = 263;
inline constexpr int32_t GLFW_KEY_DOWN       = 264;
inline constexpr int32_t GLFW_KEY_UP         = 265;
inline constexpr int32_t GLFW_KEY_PAGE_UP    = 266;
inline constexpr int32_t GLFW_KEY_PAGE_DOWN  = 267;
inline constexpr int32_t GLFW_KEY_HOME       = 268;
inline constexpr int32_t GLFW_KEY_END        = 269;
inline constexpr int32_t GLFW_KEY_CAPS_LOCK  = 280;
inline constexpr int32_t GLFW_KEY_F1         = 290;
inline constexpr int32_t GLFW_KEY_KP_0       = 320;
inline constexpr int32_t GLFW_KEY_KP_ENTER   = 335;
inline constexpr int32_t GLFW_KEY_LEFT_SHIFT = 340;
inline constexpr int32_t GLFW_KEY_LEFT_CTRL  = 341;
inline constexpr int32_t GLFW_KEY_LEFT_ALT   = 342;
inline constexpr int32_t GLFW_KEY_RIGHT_SHIFT = 344;
inline constexpr int32_t GLFW_KEY_RIGHT_CTRL = 345;
inline constexpr int32_t GLFW_KEY_RIGHT_ALT  = 346;

/* Translates a Win32 VK_* virtual key code (+ lParam extended bit) to canonical GLFW KEY_*. */
int32_t win32_vk_to_glfw_key(uint32_t vk, uint64_t lparam = 0) noexcept;

/* What the player's keys and mouse buttons do, read from the game's own options.txt.
 * Starts out with Bedrock's default controls. */
class ActionBindings {
public:
    static constexpr uint32_t kActionCount = 21; /* marrow.ACTION_COUNT */

    ActionBindings();
    /* Takes over the keyboard and mouse lines of an options.txt; actions without a line keep their keys. */
    void apply_options(const std::string &options_text);

    uint32_t mask_for_key(int32_t glfw_key) const noexcept;
    uint32_t mask_for_button(int32_t button) const noexcept;
    /* Every action that is held down right now. */
    uint32_t held(const MarrowHostFrame *frame) const noexcept;

private:
    void bind(uint32_t action, const std::string &codes);

    /* GLFW key codes; mouse button n is -(n + 1). */
    std::array<std::vector<int32_t>, kActionCount> codes_;
};

class Win32InputBridge {
public:
    Win32InputBridge() = default;

    void set_viewport(int32_t fb_w, int32_t fb_h, float gui_scale) noexcept;
    void set_cursor_grabbed(bool grabbed) noexcept { cursor_grabbed_ = grabbed; }
    bool is_cursor_grabbed() const noexcept { return cursor_grabbed_; }
    void set_window_focused(bool focused) noexcept { window_focused_ = focused; }
    bool is_window_focused() const noexcept { return window_focused_; }
    bool wants_text_input() const noexcept { return wants_text_input_.load(std::memory_order_acquire); }
    bool wants_input_capture() const noexcept { return wants_text_input() || last_consumed_input_.load(std::memory_order_acquire); }

    /* Returns packed HF_CURSOR_GRABBED word: bit 0 = cursor grabbed, bit 1 = window focused. */
    uint32_t cursor_grab_word() const noexcept {
        return (cursor_grabbed_ ? 1u : 0u) | (window_focused_ ? 2u : 0u);
    }

    /* Feeds a Win32 window message into HostFrame and the event queue.
     * Returns true if the message was consumed (e.g. while MarrowOverlayScene is active). */
    bool handle_wndproc_message(
        uint32_t msg,
        uint64_t wparam,
        int64_t  lparam,
        bool     overlay_active,
        MarrowHostFrame *frame
    ) noexcept;

    /* Releases all currently held keys in HostFrame bitmap and queues KEY_UP events. */
    void release_all_keys(MarrowHostFrame *frame) noexcept;

    void set_bindings(ActionBindings bindings) noexcept;

    /* Where the player looks, and whether their keys steer the player at all (in a world, no screen open).
     * Queues an EV_ACTION_STATE whenever that or a held action has changed. */
    void note_player(float yaw, float pitch, bool in_control, const MarrowHostFrame *frame) noexcept;

    /* Moves the queued records into the runtime's client event ring. Dispatching thread only.
     * Returns true if a key, character, button or wheel step was among them (HOOK_INPUT is due). */
    bool flush_events(MarrowDualRing *ring) noexcept;

    /* What the mods asked for in HOOK_HUD_2D. They ask again every frame: a frame without the wish ends it. */
    void apply_hud_out_flags(uint32_t out_flags) noexcept;
    /* HOOK_INPUT may free or take back the cursor before the next HUD frame, and says whether a mod used the input. */
    void apply_input_out_flags(uint32_t out_flags) noexcept;
    /* A mod wants a free mouse cursor (it draws a screen of its own over the running game). */
    bool mod_wants_cursor() const noexcept { return mod_wants_cursor_.load(std::memory_order_acquire); }

    /* Matched down/up tracking so a synchronous HOOK_INPUT cancel suppresses both press and release
     * without ever swallowing the release of a key or button the game already saw go down. */
    bool is_key_seen_by_game(uint32_t vk) const noexcept;
    bool is_button_seen_by_game(int btn) const noexcept;
    void mark_key_suppressed(uint32_t vk) noexcept;
    void mark_button_suppressed(int btn) noexcept;

    int32_t mouse_x_logical() const noexcept { return mouse_x_logical_; }
    int32_t mouse_y_logical() const noexcept { return mouse_y_logical_; }
    uint32_t modifiers_mask() const noexcept { return mods_mask_; }

private:
    void queue(uint32_t kind, int32_t a, int32_t b, uint32_t c = 0u) noexcept;
    void queue_action_state(const MarrowHostFrame *frame) noexcept;
    void release_all_keys_locked(MarrowHostFrame *frame) noexcept;

    std::mutex mu_; /* guards everything down to in_control_ */
    std::vector<MarrowEventRecord> queue_;
    ActionBindings bindings_;
    uint32_t sent_actions_ = 0;
    float    sent_yaw_ = 0.0f;
    float    sent_pitch_ = 0.0f;
    float    yaw_ = 0.0f;
    float    pitch_ = 0.0f;
    bool     sent_state_ = false;
    bool     in_control_ = false;

    int32_t fb_w_ = 1280;
    int32_t fb_h_ = 720;
    float   gui_scale_ = 2.0f;
    int32_t mouse_x_logical_ = 0;
    int32_t mouse_y_logical_ = 0;
    uint32_t mods_mask_ = 0;
    uint32_t high_surrogate_ = 0;
    bool    cursor_grabbed_ = true;
    bool    window_focused_ = true;
    std::bitset<256> game_keys_; /* virtual keys the game has seen go down and not yet up */
    std::bitset<256> suppressed_keys_; /* virtual keys whose down was held back from the game */
    uint8_t game_buttons_ = 0u; /* mouse buttons 0..2 the game has seen go down and not yet up */
    uint8_t suppressed_buttons_ = 0u; /* mouse buttons 0..2 whose down was held back from the game */
    std::atomic<bool> wants_text_input_{false};
    std::atomic<bool> mod_wants_cursor_{false};
    std::atomic<bool> last_consumed_input_{false};
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_WIN32_INPUT_BRIDGE_HPP */
