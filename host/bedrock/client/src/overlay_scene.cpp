#include "marrow/bedrock/overlay_scene.hpp"

namespace marrow::bedrock {

MarrowOverlayScene::MarrowOverlayScene(OverlaySceneHooks hooks)
    : hooks_(std::move(hooks)) {}

bool MarrowOverlayScene::push_screen(
    uint32_t screen_id,
    const std::string &title,
    bool pause_singleplayer,
    bool suppress_esc,
    bool draw_backdrop
) {
    if (screen_id == 0u) return false;
    if (!stack_.empty() && !stack_.back().suspended_by_child) {
        if (hooks_.on_lifecycle) {
            hooks_.on_lifecycle(stack_.back().screen_id, ScreenLifecycleEvent::Suspended);
        }
    }
    bool first_open = stack_.empty();
    OverlayScreenFrame f{};
    f.screen_id = screen_id;
    f.title = title;
    f.pauses_singleplayer = pause_singleplayer;
    f.suppresses_esc = suppress_esc;
    f.draws_menu_backdrop = draw_backdrop;
    f.suspended_by_child = false;
    stack_.push_back(std::move(f));

    if (first_open && hooks_.release_all_held_keys) {
        hooks_.release_all_held_keys();
    }
    reconcile_platform_state();
    if (hooks_.on_lifecycle) {
        hooks_.on_lifecycle(screen_id, ScreenLifecycleEvent::Opened);
    }
    return true;
}

bool MarrowOverlayScene::pop_screen() {
    if (stack_.empty()) return false;
    uint32_t closed_id = stack_.back().screen_id;
    stack_.pop_back();
    if (hooks_.on_lifecycle) {
        hooks_.on_lifecycle(closed_id, ScreenLifecycleEvent::Closed);
    }
    if (!stack_.empty() && !stack_.back().suspended_by_child) {
        if (hooks_.on_lifecycle) {
            hooks_.on_lifecycle(stack_.back().screen_id, ScreenLifecycleEvent::Resumed);
        }
    }
    reconcile_platform_state();
    return true;
}

void MarrowOverlayScene::close_all() {
    while (!stack_.empty()) {
        uint32_t closed_id = stack_.back().screen_id;
        stack_.pop_back();
        if (hooks_.on_lifecycle) {
            hooks_.on_lifecycle(closed_id, ScreenLifecycleEvent::Closed);
        }
    }
    reconcile_platform_state();
}

void MarrowOverlayScene::on_child_vanilla_screen_pushed() {
    if (stack_.empty()) return;
    auto &top_f = stack_.back();
    if (top_f.suspended_by_child) return;
    top_f.suspended_by_child = true;
    if (hooks_.on_lifecycle) {
        hooks_.on_lifecycle(top_f.screen_id, ScreenLifecycleEvent::Suspended);
    }
    reconcile_platform_state();
}

void MarrowOverlayScene::on_child_vanilla_screen_popped() {
    if (stack_.empty()) return;
    auto &top_f = stack_.back();
    if (!top_f.suspended_by_child) return;
    top_f.suspended_by_child = false;
    reconcile_platform_state();
    if (hooks_.on_lifecycle) {
        hooks_.on_lifecycle(top_f.screen_id, ScreenLifecycleEvent::Resumed);
    }
}

void MarrowOverlayScene::set_requested_cursor(OverlayCursorShape shape) {
    if (cursor_shape_ == shape) return;
    cursor_shape_ = shape;
    if (has_active_screen() && hooks_.set_cursor_shape) {
        hooks_.set_cursor_shape(cursor_shape_);
    }
}

bool MarrowOverlayScene::should_suppress_esc() const noexcept {
    return has_active_screen() && stack_.back().suppresses_esc;
}

void MarrowOverlayScene::reconcile_platform_state() {
    const bool active = has_active_screen();
    const bool want_suspend_input = active;
    const bool want_cursor_grab = !is_any_screen_open();
    const bool want_sp_pause = is_singleplayer_ && active && stack_.back().pauses_singleplayer;

    if (want_suspend_input != input_suspended_) {
        input_suspended_ = want_suspend_input;
        if (hooks_.set_game_input_suspended) {
            hooks_.set_game_input_suspended(input_suspended_);
        }
    }
    if (want_cursor_grab != cursor_grabbed_) {
        cursor_grabbed_ = want_cursor_grab;
        if (hooks_.set_cursor_grabbed) {
            hooks_.set_cursor_grabbed(cursor_grabbed_);
        }
    }
    if (want_sp_pause != sp_paused_) {
        sp_paused_ = want_sp_pause;
        if (hooks_.set_singleplayer_paused) {
            hooks_.set_singleplayer_paused(sp_paused_);
        }
    }
    if (active && hooks_.set_cursor_shape) {
        hooks_.set_cursor_shape(cursor_shape_);
    } else if (!is_any_screen_open()) {
        cursor_shape_ = OverlayCursorShape::Arrow;
        if (hooks_.set_cursor_shape) {
            hooks_.set_cursor_shape(cursor_shape_);
        }
    }
}

} /* namespace marrow::bedrock */
