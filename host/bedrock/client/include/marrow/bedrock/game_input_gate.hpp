/* GameInputGate: keeps the user's own mouse, keyboard and gamepads out of a hidden game (Windows GDK only, MIT).
 *
 * Bedrock reads its devices through Microsoft's GameInput and asks for background input, so a window that is
 * hidden and has no focus would still turn, click and type along with whatever the user does elsewhere.
 * While hidden, the game sees only the mouse input that the control API makes up. Keys and text of the
 * control API reach the game as window messages and do not pass through here.
 *
 * While one of Marrow's own screens or a mod has the cursor, the game's mouse stands still and its buttons are up.
 * The game would otherwise turn the player and break blocks behind that screen.
 */

#ifndef MARROW_BEDROCK_GAME_INPUT_GATE_HPP
#define MARROW_BEDROCK_GAME_INPUT_GATE_HPP

#ifdef _WIN32

#include "marrow/bedrock/hook_engine.hpp"

#include <windows.h>
#include <unknwn.h>

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <unordered_map>

namespace marrow::bedrock {

/* GameInputMouseState of GameInput v1 and later. */
struct GameInputMouse {
    uint32_t buttons = 0; /* 1 left, 2 right, 4 middle */
    uint32_t positions = 0;
    int64_t  x = 0;
    int64_t  y = 0;
    int64_t  abs_x = 0;
    int64_t  abs_y = 0;
    int64_t  wheel_x = 0;
    int64_t  wheel_y = 0;
};

class GameInputGate {
public:
    GameInputGate() = default;
    ~GameInputGate() { uninstall(); }
    GameInputGate(const GameInputGate &) = delete;
    GameInputGate &operator=(const GameInputGate &) = delete;

    /* Hooks the GameInput library the game has loaded. False while it is not loaded yet (try again later). */
    bool install(std::string &err_out);
    void uninstall() noexcept;
    bool installed() const noexcept { return installed_.load(std::memory_order_acquire); }
    /* True once the game itself has read a device through the gate. */
    bool in_use() const noexcept { return reads_.load(std::memory_order_relaxed) > 0u; }

    void set_hidden(bool hidden) noexcept { hidden_.store(hidden, std::memory_order_release); }
    void set_captured(bool captured) noexcept { captured_.store(captured, std::memory_order_release); }
    /* Relative motion turns the camera in a world; the cursor (screen pixels) is what menus follow. */
    void move_mouse(int dx, int dy) noexcept;
    void set_cursor(int screen_x, int screen_y) noexcept;
    void press_button(uint32_t mask, bool down) noexcept;

    /* Called by the detours. */
    bool lets_through(uint32_t kinds) noexcept;
    void filter_mouse(const void *device, GameInputMouse &state);
    void hook_reading(IUnknown *reading);

private:
    struct Mouse {
        GameInputMouse last;      /* what the game saw last */
        int64_t        off_x = 0; /* added to the real position, so that showing the window does not jump */
        int64_t        off_y = 0;
        int64_t        off_wx = 0;
        int64_t        off_wy = 0;
        bool           held_back = false; /* the last reading was made up, not the real one */
        bool           seen = false;
    };

    HookManager           hooks_;
    std::atomic<bool>     installed_{false};
    std::atomic<bool>     hidden_{false};
    std::atomic<bool>     captured_{false};
    std::atomic<bool>     mouse_hooked_{false};
    std::atomic<uint64_t> reads_{0};
    std::mutex            mu_;
    std::unordered_map<const void *, Mouse> mice_;
    const void           *main_mouse_ = nullptr; /* the control API acts through this one */
    int64_t               pending_dx_ = 0;
    int64_t               pending_dy_ = 0;
    uint32_t              buttons_ = 0;
    bool                  has_cursor_ = false;
    int                   cursor_x_ = 0;
    int                   cursor_y_ = 0;
};

} /* namespace marrow::bedrock */

#endif /* _WIN32 */
#endif /* MARROW_BEDROCK_GAME_INPUT_GATE_HPP */
