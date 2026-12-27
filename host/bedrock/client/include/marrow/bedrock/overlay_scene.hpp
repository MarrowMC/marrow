/* MarrowOverlayScene: Windows GDK Bedrock modal UI scene host mirroring Java MarrowScreen.java.
 *
 * Manages:
 * - Cursor release + custom cursor shapes (applyRequestedCursor)
 * - ClientInputHandler::setSuspendInput + held-key release on open
 * - Singleplayer ServerInstance pause gating
 * - ESC suppression (shouldCloseOnEsc == false; forwarded to mod via EV_KEY)
 * - Child-screen suspend/resume & parent-screen restoration via SceneStack
 * - HOOK_SCREEN_LIFECYCLE notifications (SCREEN_EVENT_OPEN / CLOSE / SUSPEND / RESUME)
 */

#ifndef MARROW_BEDROCK_OVERLAY_SCENE_HPP
#define MARROW_BEDROCK_OVERLAY_SCENE_HPP

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace marrow::bedrock {

enum class OverlayCursorShape : uint8_t {
    Arrow     = 0,
    IBeam     = 1,
    Hand      = 2,
    Crosshair = 3,
    HResize   = 4,
    VResize   = 5,
    NotAllowed = 6,
};

enum class ScreenLifecycleEvent : uint8_t {
    Opened    = 1,
    Closed    = 2,
    Suspended = 3,
    Resumed   = 4,
};

struct OverlayScreenFrame {
    uint32_t    screen_id = 0;
    std::string title;
    bool        pauses_singleplayer = true;
    bool        suppresses_esc = true;
    bool        draws_menu_backdrop = true;
    bool        suspended_by_child = false;
};

struct OverlaySceneHooks {
    std::function<void(bool suspended)> set_game_input_suspended;
    std::function<void(bool grabbed)>   set_cursor_grabbed;
    std::function<void(OverlayCursorShape shape)> set_cursor_shape;
    std::function<void(bool paused)>    set_singleplayer_paused;
    std::function<void()>               release_all_held_keys;
    std::function<void(uint32_t screen_id, ScreenLifecycleEvent ev)> on_lifecycle;
};

class MarrowOverlayScene {
public:
    explicit MarrowOverlayScene(OverlaySceneHooks hooks = {});

    void set_hooks(OverlaySceneHooks hooks) { hooks_ = std::move(hooks); }
    void set_singleplayer(bool is_sp) noexcept { is_singleplayer_ = is_sp; }

    /* Pushes a Marrow modal overlay screen onto the stack (suspends parent if any). */
    bool push_screen(uint32_t screen_id,
                     const std::string &title,
                     bool pause_singleplayer = true,
                     bool suppress_esc = true,
                     bool draw_backdrop = true);

    /* Pops the topmost Marrow modal screen (restores parent screen or returns to gameplay). */
    bool pop_screen();

    /* Closes all open Marrow overlay screens cleanly (e.g. on disconnect / world unload). */
    void close_all();

    /* Suspends the active Marrow screen when a vanilla Bedrock child screen (e.g. Chat/Pause)
     * opens on top, and resumes it when that child pops. */
    void on_child_vanilla_screen_pushed();
    void on_child_vanilla_screen_popped();

    /* Requests a custom cursor shape while an overlay screen is active. */
    void set_requested_cursor(OverlayCursorShape shape);

    /* Returns true if ESC should be consumed/forwarded to Marrow instead of closing the screen. */
    bool should_suppress_esc() const noexcept;

    bool has_active_screen() const noexcept { return !stack_.empty() && !stack_.back().suspended_by_child; }
    bool is_any_screen_open() const noexcept { return !stack_.empty(); }
    bool is_input_suspended() const noexcept { return input_suspended_; }
    bool is_cursor_grabbed() const noexcept { return cursor_grabbed_; }
    bool is_singleplayer_paused() const noexcept { return sp_paused_; }
    OverlayCursorShape cursor_shape() const noexcept { return cursor_shape_; }
    size_t stack_depth() const noexcept { return stack_.size(); }
    const OverlayScreenFrame *top() const noexcept { return stack_.empty() ? nullptr : &stack_.back(); }

private:
    void reconcile_platform_state();

    OverlaySceneHooks hooks_;
    std::vector<OverlayScreenFrame> stack_;
    bool is_singleplayer_ = false;
    bool input_suspended_ = false;
    bool cursor_grabbed_ = true;
    bool sp_paused_ = false;
    OverlayCursorShape cursor_shape_ = OverlayCursorShape::Arrow;
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_OVERLAY_SCENE_HPP */
