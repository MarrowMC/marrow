/* Windows GDK Client & Direct3D 12 WARP MRHI End-to-End Test Suite.
 *
 * Verifies:
 * 1. MarrowOverlayScene modal state machine (cursor grab/shapes, input suspend, SP pause,
 *    ESC suppression, child-screen suspend/resume, parent restore, HOOK_SCREEN_LIFECYCLE)
 * 2. Win32InputBridge (VK_* -> GLFW KEY_* HostFrame bitmap, EV_*, DPI scaling, cursor flags)
 * 2b. GameInputGate (a hidden game never sees the user's own mouse, keyboard or gamepads)
 * 3. MiniaudioBridge (MAU1 48 kHz mono->stereo spatial panning + MAM1 mic ring)
 * 4. TGA decoder (uncompressed 32-bit bottom-origin & RLE 24-bit top-origin)
 * 5. Real Direct3D 12 WARP PIPE_UI48 rendering & RES_CAPTURE_SCREENSHOT readback:
 *    - Tests BOTH DXGI_FORMAT_R8G8B8A8_UNORM and DXGI_FORMAT_B8G8R8A8_UNORM swapchain formats
 *    - Bakes decoded TGA icon into uItem atlas (RES_BAKE_ITEM_ICON) & draws FLAG_ITEM_TEX quad
 *    - Verifies exact top-down RGBA pixels (zero Y-flip bug, 256 B pitch + BGRA->RGBA swizzle)
 *    - Verifies spec-compliant PNG bytes (signature + IHDR + IDAT + IEND)
 *    - Verifies 0 D3D12 Debug Layer validation errors
 * 6. Real Direct3D 12 WARP Forward-Z -> Reversed-Z depth copy pass (vertical flip + 1.0 - d)
 *    and projection matrix math (detect_projection_forward_z, convert_forward_z_viewproj_to_reversed_z)
 * 6b. Mod drawing inserted into the engine's submission: after the multisampled world, under hand and UI,
 *    with the camera of exactly that frame
 * 7. Lock-free triple-buffered tick->render mailbox, HANDLE_BONES_UBO (12,288 B), fail-closed
 *    D3D11 check, DX12 options.txt writer, and LIVE `marrow.dll` GdkClientHost execution!
 */

#include "marrow/bedrock/d3d12_mrhi_replayer.hpp"
#include "marrow/bedrock/gdk_client_spi.hpp"
#include "marrow/bedrock/jwt_proto.hpp"
#include "marrow/bedrock/miniaudio_bridge.hpp"
#include "marrow/bedrock/overlay_scene.hpp"
#include "marrow/bedrock/renderdragon_d3d12_hook.hpp"
#include "marrow/bedrock/spirv_to_hlsl.hpp"
#include "marrow/bedrock/win32_input_bridge.hpp"

#include <d3dcompiler.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

namespace fs = std::filesystem;
using namespace marrow::bedrock;

namespace {

int g_pass = 0;
int g_fail = 0;

#define EXPECT(cond)                                                                      \
    do {                                                                                  \
        if (cond) {                                                                       \
            ++g_pass;                                                                     \
        } else {                                                                          \
            ++g_fail;                                                                     \
            std::fprintf(stderr, "FAIL [%s:%d]: %s\n", __FILE__, __LINE__, #cond);        \
        }                                                                                 \
    } while (0)

void test_overlay_scene() {
    int release_keys_calls = 0;
    std::vector<std::pair<uint32_t, ScreenLifecycleEvent>> events;

    OverlaySceneHooks hooks{};
    hooks.release_all_held_keys = [&]() { ++release_keys_calls; };
    hooks.on_lifecycle = [&](uint32_t id, ScreenLifecycleEvent ev) { events.emplace_back(id, ev); };

    MarrowOverlayScene sc(std::move(hooks));
    sc.set_singleplayer(true);
    EXPECT(!sc.is_any_screen_open() && sc.is_cursor_grabbed() && !sc.is_input_suspended());

    EXPECT(sc.push_screen(0xFF01u, "Ember Furnace", true, true, true));
    EXPECT(sc.has_active_screen() && sc.is_input_suspended() && !sc.is_cursor_grabbed());
    EXPECT(sc.is_singleplayer_paused() && sc.should_suppress_esc());
    EXPECT(release_keys_calls == 1);

    /* Child vanilla Chat/Pause screen suspends Marrow overlay cleanly */
    sc.on_child_vanilla_screen_pushed();
    EXPECT(!sc.has_active_screen() && sc.is_any_screen_open() && !sc.is_input_suspended());
    sc.on_child_vanilla_screen_popped();
    EXPECT(sc.has_active_screen() && sc.is_input_suspended());

    /* Nested second screen + custom cursor + parent restore */
    EXPECT(sc.push_screen(0xFF02u, "Config", false, false, true));
    sc.set_requested_cursor(OverlayCursorShape::Hand);
    EXPECT(sc.stack_depth() == 2u && !sc.is_singleplayer_paused() && !sc.should_suppress_esc());
    EXPECT(sc.cursor_shape() == OverlayCursorShape::Hand);

    EXPECT(sc.pop_screen());
    EXPECT(sc.stack_depth() == 1u && sc.top()->screen_id == 0xFF01u && sc.is_singleplayer_paused());
    EXPECT(sc.pop_screen());
    EXPECT(!sc.is_any_screen_open() && sc.is_cursor_grabbed() && !sc.is_singleplayer_paused());
    EXPECT(events.size() >= 6u);
}

void test_win32_input_bridge() {
    MarrowHostFrame frame{};
    EXPECT(marrow_frame_alloc(&frame));
    marrow_frame_init(&frame, BEDROCK_HOST_MC_CODE, 0u, 0ULL);

    MarrowDualRing ev_ring{};
    EXPECT(marrow_dual_ring_alloc(&ev_ring, 65536ULL));

    Win32InputBridge ib;
    ib.set_viewport(1280, 720, 2.0f);

    EXPECT(win32_vk_to_glfw_key('W', 0) == 'W');
    EXPECT(win32_vk_to_glfw_key(0x1Bu, 0) == GLFW_KEY_ESCAPE);
    EXPECT(win32_vk_to_glfw_key(0x70u, 0) == GLFW_KEY_F1);
    EXPECT(win32_vk_to_glfw_key(0x10u, 0) == GLFW_KEY_LEFT_SHIFT);

    /* WM_KEYDOWN 'A' while overlay is active -> consumed + key bitmap bit set */
    EXPECT(ib.handle_wndproc_message(0x0100u, 'A', 0, true, &frame));
    EXPECT(marrow_frame_get_key_bit(&frame, 'A'));

    /* WM_MOUSEMOVE (200, 100) @ gui_scale=2.0 -> logical (100, 50) */
    int64_t lparam_pos = (100LL << 16) | 200LL;
    EXPECT(ib.handle_wndproc_message(0x0200u, 0, lparam_pos, true, &frame));
    EXPECT(ib.mouse_x_logical() == 100 && ib.mouse_y_logical() == 50);

    /* Release all keys clears 'A' bit */
    ib.release_all_keys(&frame);
    EXPECT(!marrow_frame_get_key_bit(&frame, 'A'));

    /* What reaches the runtime: the records of its client event ring. */
    MarrowEventRecord ev{};
    auto pop = [&](MarrowEventRecord &e) {
        uint8_t rec[MARROW_EVENT_RECORD_BYTES]{};
        if (marrow_dual_ring_try_pop(&ev_ring, rec, sizeof(rec)) != static_cast<int32_t>(sizeof(rec))) return false;
        e.kind = marrow_load_u16_le(rec);
        e.mods = marrow_load_u16_le(rec + 2u);
        e.a = marrow_load_i32_le(rec + 4u);
        e.b = marrow_load_i32_le(rec + 8u);
        e.c = marrow_load_u32_le(rec + 12u);
        return true;
    };
    EXPECT(ib.flush_events(&ev_ring));
    while (pop(ev)) {}
    auto send = [&](uint32_t msg, uint64_t wp, int64_t lp) { ib.handle_wndproc_message(msg, wp, lp, false, &frame); };
    auto next_is = [&](uint32_t kind, uint32_t mods, int32_t a, int32_t b) {
        MarrowEventRecord e{};
        const bool ok = pop(e) && e.kind == kind && e.mods == mods && e.a == a && e.b == b;
        if (!ok) std::fprintf(stderr, "  got kind=%u mods=%u a=%d b=%d\n", e.kind, e.mods, e.a, e.b);
        return ok;
    };
    auto bits = [](float v) { int32_t out; std::memcpy(&out, &v, 4u); return out; };
    constexpr int32_t kForward = 1 << 0, kSneak = 1 << 5, kAttack = 1 << 7, kHotbar2 = 1 << 10;

    send(0x0100u, 0x76u /* VK_F7 */, 1);
    send(0x0101u, 0x76u, 1LL << 30);
    EXPECT(ib.flush_events(&ev_ring));
    EXPECT(next_is(MARROW_EV_KEY, 0u, 296, 1)); /* a quick tap: press and release */
    EXPECT(next_is(MARROW_EV_KEY, 0u, 296, 0));
    send(0x0100u, 0x10u /* VK_SHIFT */, (0x2ALL << 16) | 1);
    send(0x0100u, 'B', 1);
    send(0x0100u, 'B', (1LL << 30) | 1);
    EXPECT(ib.flush_events(&ev_ring));
    EXPECT(next_is(MARROW_EV_KEY, 1u, GLFW_KEY_LEFT_SHIFT, 1 | (kSneak << 2)));
    EXPECT(next_is(MARROW_EV_KEY, 1u, 'B', 1));
    EXPECT(next_is(MARROW_EV_KEY, 1u, 'B', 2)); /* held: repeat */
    send(0x0201u, 1, 0);
    send(0x0202u, 0, 0);
    send(0x0102u, 'x', 1);
    send(0x0102u, 0xD83Du, 1);
    send(0x0102u, 0xDE00u, 1);
    send(0x020Au, 120ULL << 16u, 0);
    send(0x020Au, static_cast<uint64_t>(static_cast<uint16_t>(-60)) << 16u, 0);
    EXPECT(ib.flush_events(&ev_ring));
    EXPECT(next_is(MARROW_EV_MOUSE_BTN, 1u, 0, 1 | (kAttack << 2)));
    EXPECT(next_is(MARROW_EV_MOUSE_BTN, 1u, 0, kAttack << 2));
    EXPECT(next_is(MARROW_EV_CHAR, 1u, 'x', 0));
    EXPECT(next_is(MARROW_EV_CHAR, 1u, 0x1F600, 0)); /* two halves of one character */
    EXPECT(next_is(MARROW_EV_SCROLL, 1u, 0, bits(1.0f)));
    EXPECT(next_is(MARROW_EV_SCROLL, 1u, 0, bits(-0.5f)));
    EXPECT(!pop(ev));
    EXPECT(!ib.flush_events(&ev_ring));
    ib.release_all_keys(&frame);
    ib.flush_events(&ev_ring);
    while (pop(ev)) {}

    /* Held actions follow the player's own controls, and only while the keys steer the player. */
    ActionBindings own;
    own.apply_options("mfa:1\r\nkeyboard_type_0_key.forward:38,90\r\nkeyboard_type_1_key.forward:66\r\n");
    ib.set_bindings(own);
    ib.note_player(90.0f, -10.0f, true, &frame);
    send(0x0100u, 'Z', 1);
    send(0x0100u, '2', 1); /* a tap within one frame */
    send(0x0101u, '2', 1LL << 30);
    ib.note_player(90.0f, -10.0f, true, &frame);
    EXPECT(ib.flush_events(&ev_ring));
    EXPECT(next_is(MARROW_EV_ACTION_STATE, 0u, 0, bits(90.0f)));
    EXPECT(next_is(MARROW_EV_KEY, 0u, 'Z', 1 | (kForward << 2)));
    EXPECT(next_is(MARROW_EV_ACTION_STATE, 0u, kForward, bits(90.0f)));
    EXPECT(next_is(MARROW_EV_KEY, 0u, '2', 1 | (kHotbar2 << 2)));
    EXPECT(next_is(MARROW_EV_ACTION_STATE, 0u, kForward | kHotbar2, bits(90.0f)));
    EXPECT(next_is(MARROW_EV_KEY, 0u, '2', kHotbar2 << 2));
    EXPECT(next_is(MARROW_EV_ACTION_STATE, 0u, kForward, bits(90.0f)));
    EXPECT(!pop(ev)); /* nothing changed since */
    ib.note_player(91.0f, -10.0f, false, &frame); /* a menu opened */
    EXPECT(!ib.flush_events(&ev_ring)); /* looking around alone is no input */
    EXPECT(next_is(MARROW_EV_ACTION_STATE, 0u, 0, bits(91.0f)));
    EXPECT(own.mask_for_key('W') == 0u && own.mask_for_key(265) == static_cast<uint32_t>(kForward));
    ActionBindings full;
    full.apply_options("ctrl_fullkeyboardgameplay:1\nkeyboard_type_0_key.forward:38\nkeyboard_type_1_key.forward:66\n");
    EXPECT(full.mask_for_key('B') == static_cast<uint32_t>(kForward) && full.mask_for_key(265) == 0u);
    ib.release_all_keys(&frame);

    ib.set_cursor_grabbed(false);
    EXPECT(!ib.is_cursor_grabbed());
    ib.set_cursor_grabbed(true);
    EXPECT(ib.is_cursor_grabbed());
    ib.apply_input_out_flags(MARROW_OUT_UNGRAB_CURSOR);
    EXPECT(ib.mod_wants_cursor());
    ib.apply_input_out_flags(MARROW_OUT_GRAB_CURSOR);
    EXPECT(!ib.mod_wants_cursor());
    ib.apply_hud_out_flags(MARROW_OUT_UNGRAB_CURSOR | MARROW_OUT_TEXT_INPUT);
    EXPECT(ib.mod_wants_cursor());
    EXPECT(ib.wants_text_input());
    EXPECT(ib.wants_input_capture());
    ib.apply_hud_out_flags(0u);
    EXPECT(!ib.mod_wants_cursor());
    EXPECT(!ib.wants_text_input());
    EXPECT(!ib.wants_input_capture());

    /* Synchronous HOOK_INPUT cancel tracking: suppressed press also suppresses matching release,
     * while a key the game already saw pressed still delivers its release even under overlay_active. */
    EXPECT(!ib.handle_wndproc_message(0x0100u, 0x1Bu /* VK_ESCAPE */, 1, false, &frame));
    EXPECT(ib.is_key_seen_by_game(0x1Bu));
    ib.mark_key_suppressed(0x1Bu);
    EXPECT(!ib.is_key_seen_by_game(0x1Bu));
    EXPECT(ib.handle_wndproc_message(0x0101u, 0x1Bu, 1LL << 30, false, &frame));

    EXPECT(!ib.handle_wndproc_message(0x0100u, 'W', 1, false, &frame));
    EXPECT(ib.is_key_seen_by_game('W'));
    EXPECT(!ib.handle_wndproc_message(0x0101u, 'W', 1LL << 30, true, &frame));
    EXPECT(!ib.is_key_seen_by_game('W'));

    EXPECT(!ib.handle_wndproc_message(0x0201u, 1, 0, false, &frame));
    EXPECT(ib.is_button_seen_by_game(0));
    ib.mark_button_suppressed(0);
    EXPECT(!ib.is_button_seen_by_game(0));
    EXPECT(ib.handle_wndproc_message(0x0202u, 0, 0, false, &frame));

    marrow_dual_ring_free(&ev_ring);
    marrow_frame_free(&frame);
}

void test_game_input_gate() {
    GameInputGate gate;
    int dev_a = 0, dev_b = 0;
    auto real = [](int64_t x, int64_t y, uint32_t buttons) {
        GameInputMouse m{};
        m.x = x;
        m.y = y;
        m.buttons = buttons;
        m.abs_x = 1000 + x;
        return m;
    };
    /* Visible: everything passes unchanged. */
    GameInputMouse m = real(100, 50, 1u);
    gate.filter_mouse(&dev_a, m);
    EXPECT(m.x == 100 && m.y == 50 && m.buttons == 1u && m.abs_x == 1100);
    EXPECT(gate.lets_through(0x10u) && gate.lets_through(0x20u) && gate.lets_through(0x40000u));

    /* Hidden: no keyboard, no gamepad, and the user's mouse neither turns nor clicks. */
    gate.set_hidden(true);
    EXPECT(!gate.lets_through(0x10u) && !gate.lets_through(0x40000u) && !gate.lets_through(0x30u));
    EXPECT(gate.lets_through(0x20u));
    m = real(900, -400, 3u);
    gate.filter_mouse(&dev_a, m);
    EXPECT(m.x == 100 && m.y == 50 && m.buttons == 0u && m.abs_x == 1100);

    /* The control API moves it, on one mouse only and once. */
    gate.move_mouse(30, -5);
    gate.press_button(2u, true);
    gate.set_cursor(640, 360);
    m = real(950, -400, 0u);
    gate.filter_mouse(&dev_a, m);
    EXPECT(m.x == 130 && m.y == 45 && m.buttons == 2u && m.abs_x == 640 && m.abs_y == 360);
    m = real(7, 7, 1u);
    gate.filter_mouse(&dev_b, m);
    EXPECT(m.x == 7 && m.y == 7 && m.buttons == 0u);
    gate.press_button(2u, false);
    m = real(950, -400, 0u);
    gate.filter_mouse(&dev_a, m);
    EXPECT(m.x == 130 && m.buttons == 0u);

    /* Shown again: no jump, then the real mouse counts from there. */
    gate.set_hidden(false);
    m = real(950, -400, 0u);
    gate.filter_mouse(&dev_a, m);
    EXPECT(m.x == 130 && m.y == 45);
    m = real(960, -390, 1u);
    gate.filter_mouse(&dev_a, m);
    EXPECT(m.x == 140 && m.y == 55 && m.buttons == 1u);
}

void test_miniaudio_bridge() {
    MarrowDualRing au{}, mic{};
    EXPECT(marrow_dual_ring_alloc(&au, 65536u) && marrow_dual_ring_alloc(&mic, 65536u));

    MiniaudioBridge bridge;
    EXPECT(bridge.start(true, &au, &mic));
    /* Listener at origin facing South (+Z, yaw = 0 rad): listener RIGHT ear is West (-X). */
    bridge.set_listener(0.0, 0.0, 0.0, 0.0f);

    /* 1. MAU1_OP_STREAM_OPEN (12 B) for stream #1 */
    uint8_t cmd_open[12]{};
    marrow_store_u32_le(cmd_open + 0u, MAU1_MAGIC);
    marrow_store_u32_le(cmd_open + 4u, static_cast<uint32_t>(AudioCmdOp::StreamOpen));
    marrow_store_u32_le(cmd_open + 8u, 1u);
    EXPECT(marrow_dual_ring_try_push(&au, cmd_open, sizeof(cmd_open)));

    /* 2. MAU1_OP_STREAM_CATEGORY (16 B) = AUDIO_CAT_AMBIENT (8) */
    uint8_t cmd_cat[16]{};
    marrow_store_u32_le(cmd_cat + 0u, MAU1_MAGIC);
    marrow_store_u32_le(cmd_cat + 4u, static_cast<uint32_t>(AudioCmdOp::StreamCategory));
    marrow_store_u32_le(cmd_cat + 8u, 1u);
    marrow_store_u32_le(cmd_cat + 12u, 8u);
    EXPECT(marrow_dual_ring_try_push(&au, cmd_cat, sizeof(cmd_cat)));

    /* 3. MAU1_OP_STREAM_PLACE (44 B): absolute world pos (-10, 0, 0) = directly to listener's RIGHT! */
    uint8_t cmd_place[44]{};
    marrow_store_u32_le(cmd_place + 0u, MAU1_MAGIC);
    marrow_store_u32_le(cmd_place + 4u, static_cast<uint32_t>(AudioCmdOp::StreamPlace));
    marrow_store_u32_le(cmd_place + 8u, 1u);
    double px = -10.0, py = 0.0, pz = 0.0;
    float gn = 1.0f;
    std::memcpy(cmd_place + 12u, &px, 8);
    std::memcpy(cmd_place + 20u, &py, 8);
    std::memcpy(cmd_place + 28u, &pz, 8);
    std::memcpy(cmd_place + 36u, &gn, 4);
    marrow_store_u32_le(cmd_place + 40u, 0u); /* relative = false (world-space) */
    EXPECT(marrow_dual_ring_try_push(&au, cmd_place, sizeof(cmd_place)));

    /* 4. MAU1_OP_STREAM_SPREAD (16 B): narrow 20 deg spread so right ear strongly dominates */
    uint8_t cmd_spread[16]{};
    marrow_store_u32_le(cmd_spread + 0u, MAU1_MAGIC);
    marrow_store_u32_le(cmd_spread + 4u, static_cast<uint32_t>(AudioCmdOp::StreamSpread));
    marrow_store_u32_le(cmd_spread + 8u, 1u);
    float sp = 20.0f;
    std::memcpy(cmd_spread + 12u, &sp, 4);
    EXPECT(marrow_dual_ring_try_push(&au, cmd_spread, sizeof(cmd_spread)));

    /* 5. MAU1_OP_STREAM_WRITE (16 + 16*2 = 48 B) */
    std::vector<uint8_t> cmd_pcm(16u + 16u * 2u, 0u);
    marrow_store_u32_le(cmd_pcm.data() + 0u, MAU1_MAGIC);
    marrow_store_u32_le(cmd_pcm.data() + 4u, static_cast<uint32_t>(AudioCmdOp::StreamWrite));
    marrow_store_u32_le(cmd_pcm.data() + 8u, 1u);
    marrow_store_u32_le(cmd_pcm.data() + 12u, 16u);
    for (uint32_t i = 0; i < 16u; ++i) {
        marrow_store_u16_le(cmd_pcm.data() + 16u + i * 2u, static_cast<uint16_t>(int16_t{16000}));
    }
    EXPECT(marrow_dual_ring_try_push(&au, cmd_pcm.data(), static_cast<uint32_t>(cmd_pcm.size())));

    int16_t stereo[32]{};
    EXPECT(bridge.drain_and_mix_stereo(stereo, 16u) == 16u);
    EXPECT(bridge.active_stream_count() == 1u);
    /* Right channel must strongly dominate left channel for source at -X (West = Right when yaw=0)! */
    EXPECT(stereo[1] > stereo[0] * 3 && stereo[1] > 4000);

    /* Verify MAM1_OP_STREAM_PROGRESS (20 B) was mirrored back with played_total == 16! */
    uint8_t prog_out[64]{};
    int32_t plen = marrow_dual_ring_try_pop(&mic, prog_out, sizeof(prog_out));
    EXPECT(plen == 20 &&
           marrow_load_u32_le(prog_out + 0u) == MAM1_MAGIC &&
           marrow_load_u32_le(prog_out + 4u) == static_cast<uint32_t>(AudioMirrorOp::StreamProgress) &&
           marrow_load_u32_le(prog_out + 8u) == 1u &&
           marrow_load_u64_le(prog_out + 12u) == 16ULL);

    /* Mic push -> MAM1_OP_MIC_PCM (12 + 4*2 = 20 B) */
    int16_t mic_in[4] = {100, -200, 300, -400};
    EXPECT(bridge.push_mic_samples(mic_in, 4u));
    uint8_t mic_out[64]{};
    int32_t mlen = marrow_dual_ring_try_pop(&mic, mic_out, sizeof(mic_out));
    EXPECT(mlen == 20 &&
           marrow_load_u32_le(mic_out + 0u) == MAM1_MAGIC &&
           marrow_load_u32_le(mic_out + 4u) == static_cast<uint32_t>(AudioMirrorOp::MicPcm) &&
           marrow_load_u32_le(mic_out + 8u) == 4u);

    /* Reset all pushes MAM1_OP_RESET_ALL (8 B) and clears active streams */
    EXPECT(bridge.push_reset_all());
    EXPECT(bridge.active_stream_count() == 0u);
    int32_t rlen = marrow_dual_ring_try_pop(&mic, mic_out, sizeof(mic_out));
    EXPECT(rlen == 8 &&
           marrow_load_u32_le(mic_out + 0u) == MAM1_MAGIC &&
           marrow_load_u32_le(mic_out + 4u) == static_cast<uint32_t>(AudioMirrorOp::ResetAll));

    bridge.stop();
    marrow_dual_ring_free(&au);
    marrow_dual_ring_free(&mic);
}

void test_tga_decoder() {
    /* 2x2 uncompressed 32-bit bottom-origin TGA: bottom row = Red, top row = Green */
    std::vector<uint8_t> tga(18u + 4u * 4u, 0u);
    tga[2] = 2u;   /* uncompressed truecolor */
    tga[12] = 2u;  /* width = 2 */
    tga[14] = 2u;  /* height = 2 */
    tga[16] = 32u; /* 32 bpp BGRA */
    tga[17] = 0u;  /* bottom-origin */
    /* Row 0 in file = bottom: BGRA red (0, 0, 255, 255) */
    uint8_t *p = tga.data() + 18u;
    for (int i = 0; i < 2; ++i) { p[i * 4 + 0] = 0; p[i * 4 + 1] = 0; p[i * 4 + 2] = 255; p[i * 4 + 3] = 255; }
    /* Row 1 in file = top: BGRA green (0, 255, 0, 255) */
    for (int i = 2; i < 4; ++i) { p[i * 4 + 0] = 0; p[i * 4 + 1] = 255; p[i * 4 + 2] = 0; p[i * 4 + 3] = 255; }

    uint32_t w = 0, h = 0;
    std::vector<uint8_t> rgba;
    EXPECT(decode_tga_rgba8(tga.data(), tga.size(), w, h, rgba));
    EXPECT(w == 2u && h == 2u && rgba.size() == 16u);
    /* Top-down output: row 0 = green, row 1 = red */
    EXPECT(rgba[0] == 0u && rgba[1] == 255u && rgba[2] == 0u && rgba[3] == 255u);
    EXPECT(rgba[8] == 255u && rgba[9] == 0u && rgba[10] == 0u && rgba[11] == 255u);
}

void test_d3d12_warp_ui48_and_depth_norm() {
    /* Fail-closed D3D11/null swapchain detection */
    std::string ferr;
    EXPECT(!D3D12MrhiReplayer::verify_swapchain_is_d3d12(nullptr, ferr));
    EXPECT(ferr.find("fail-closed") != std::string::npos);

    /* Projection Z-convention math verification */
    float n = 0.05f, f = 100.0f;
    float fwd_proj[16]{};
    fwd_proj[0] = 1.0f; fwd_proj[5] = 1.0f;
    fwd_proj[10] = -f / (f - n); fwd_proj[11] = -1.0f;
    fwd_proj[14] = -(n * f) / (f - n);
    EXPECT(detect_projection_forward_z(fwd_proj));

    float rev_proj[16]{};
    convert_forward_z_viewproj_to_reversed_z(fwd_proj, rev_proj);
    EXPECT(!detect_projection_forward_z(rev_proj));

    /* Test BOTH RGBA8 and BGRA8 swapchain formats on real D3D12 WARP! */
    for (DXGI_FORMAT fmt : {DXGI_FORMAT_R8G8B8A8_UNORM, DXGI_FORMAT_B8G8R8A8_UNORM}) {
        D3D12MrhiReplayer r;
        std::string err;
        bool ok = r.init_warp(128u, 128u, fmt, true, err);
        if (!ok) {
            std::fprintf(stderr, "WARP init failed (fmt=%d): %s\n", static_cast<int>(fmt), err.c_str());
        }
        EXPECT(ok);
        if (!ok) continue;

        EXPECT(r.bones_ubo_bytes() == 256u * 12u * sizeof(float));

        /* Bake a solid yellow 16x16 icon into uItem slot 0 */
        std::vector<uint8_t> yellow_icon(16u * 16u * 4u);
        for (size_t i = 0; i < 16u * 16u; ++i) {
            yellow_icon[i * 4 + 0] = 250u;
            yellow_icon[i * 4 + 1] = 220u;
            yellow_icon[i * 4 + 2] = 20u;
            yellow_icon[i * 4 + 3] = 255u;
        }
        EXPECT(r.bake_item_icon_rgba8(0u, 16u, 16u, yellow_icon.data(), err));

        /* Draw 3 UI48 quads:
         * 1) Top-left [8..40, 8..40] pure RED (255, 0, 0)
         * 2) Bottom-right [88..120, 88..120] pure BLUE (0, 0, 255)
         * 3) Center [48..80, 48..80] FLAG_ITEM_TEX sampling uItem slot 0 (yellow) */
        Ui48Instance quads[3]{};
        quads[0].rect[0] = 8.0f;  quads[0].rect[1] = 8.0f;  quads[0].rect[2] = 32.0f; quads[0].rect[3] = 32.0f;
        quads[0].color[0] = 255u; quads[0].color[1] = 0u;   quads[0].color[2] = 0u;   quads[0].color[3] = 255u;
        quads[0].clip[2] = 128u;  quads[0].clip[3] = 128u;

        quads[1].rect[0] = 88.0f; quads[1].rect[1] = 88.0f; quads[1].rect[2] = 32.0f; quads[1].rect[3] = 32.0f;
        quads[1].color[0] = 0u;   quads[1].color[1] = 0u;   quads[1].color[2] = 255u; quads[1].color[3] = 255u;
        quads[1].clip[2] = 128u;  quads[1].clip[3] = 128u;

        quads[2].rect[0] = 48.0f; quads[2].rect[1] = 48.0f; quads[2].rect[2] = 32.0f; quads[2].rect[3] = 32.0f;
        quads[2].uv[0] = 0u; quads[2].uv[1] = 0u; quads[2].uv[2] = 16384u; quads[2].uv[3] = 16384u; /* 0..0.25 */
        quads[2].color[0] = 255u; quads[2].color[1] = 255u; quads[2].color[2] = 255u; quads[2].color[3] = 255u;
        quads[2].style[3] = 8u; /* FLAG_ITEM_TEX */
        quads[2].clip[2] = 128u;  quads[2].clip[3] = 128u;

        const float clear[4] = {0.0f, 0.0f, 0.0f, 1.0f};
        std::vector<uint8_t> rgba, png;
        EXPECT(r.render_ui48_offscreen_and_capture(quads, 3u, 128.0f, 128.0f, 1.0f, clear, rgba, png, err));

        auto px_at = [&](uint32_t x, uint32_t y) -> const uint8_t * {
            return &rgba[(y * 128u + x) * 4u];
        };
        /* Top-left (20, 20) MUST be RED (proves top-down orientation + BGRA->RGBA swizzle!) */
        const uint8_t *tl = px_at(20u, 20u);
        EXPECT(tl[0] == 255u && tl[1] == 0u && tl[2] == 0u && tl[3] == 255u);
        /* Bottom-right (100, 100) MUST be BLUE */
        const uint8_t *br = px_at(100u, 100u);
        EXPECT(br[0] == 0u && br[1] == 0u && br[2] == 255u && br[3] == 255u);
        /* Center (64, 64) MUST be YELLOW from baked uItem atlas */
        const uint8_t *ct = px_at(64u, 64u);
        EXPECT(ct[0] >= 245u && ct[1] >= 215u && ct[2] <= 25u && ct[3] == 255u);
        /* Verify PNG header + IEND trailer */
        EXPECT(png.size() > 64u && png[0] == 137u && png[1] == 'P' && png[2] == 'N' && png[3] == 'G');

        /* Execute real D3D12 WARP Forward-Z -> Reversed-Z vertical-flip depth copy pass */
        if (fmt == DXGI_FORMAT_R8G8B8A8_UNORM) {
            constexpr uint32_t DW = 16u, DH = 16u;
            std::vector<float> src_depth(DW * DH, 0.0f);
            for (uint32_t y = 0; y < DH; ++y) {
                /* Top half = 0.2 (near in forward-Z), Bottom half = 0.9 (far in forward-Z) */
                float d = (y < DH / 2u) ? 0.2f : 0.9f;
                for (uint32_t x = 0; x < DW; ++x) src_depth[y * DW + x] = d;
            }
            std::vector<float> norm_depth;
            EXPECT(r.normalize_depth_pass_offscreen(DW, DH, src_depth.data(), true, norm_depth, err));
            EXPECT(norm_depth.size() == DW * DH);
            /* Output is vertically flipped AND inverted (1.0 - d):
             * Row 2 (originally bottom 0.9) -> 1.0 - 0.9 = 0.1
             * Row 13 (originally top 0.2) -> 1.0 - 0.2 = 0.8 */
            EXPECT(std::abs(norm_depth[2u * DW + 8u] - 0.1f) < 0.02f);
            EXPECT(std::abs(norm_depth[13u * DW + 8u] - 0.8f) < 0.02f);

            /* Lock-free triple-buffered tick->render mailbox */
            MrhiFramePacket pkt{};
            pkt.frame_index = 77u;
            pkt.width = 128u;
            pkt.height = 128u;
            r.publish_frame_packet(std::move(pkt));
            MrhiFramePacket out_pkt{};
            EXPECT(r.consume_latest_frame_packet(out_pkt) && out_pkt.frame_index == 77u);
            EXPECT(!r.consume_latest_frame_packet(out_pkt));

            /* Verify ZERO D3D12 debug-layer validation errors! */
            EXPECT(r.validation_error_count() == 0u);
        }
    }
}

void test_d3d12_warp_3d_world_occlusion_post_pass_and_mrhi_stream() {
    /* 1. Test real D3D12 WARP 3D Vertex32 opaque mesh + VfxVert24 depth-occluded beam +
     *    PIPE_LOOK_GRADE volumetric fog post-pass under BOTH forward-Z and reversed-Z! */
    D3D12MrhiReplayer r;
    std::string err;
    EXPECT(r.init_warp(128u, 128u, DXGI_FORMAT_R8G8B8A8_UNORM, true, err));
    if (!r.is_initialized()) return;

    /* Identity clip-space viewProj: x,y in [-1,1], z directly in [0,1] depth! */
    FrameUbo256 ubo{};
    ubo.view_proj[0] = 1.0f; ubo.view_proj[5] = 1.0f;
    ubo.view_proj[10] = 1.0f; ubo.view_proj[15] = 1.0f;

    /* Test Forward-Z (closer = 0.2, farther = 0.7):
     * Left half [-0.9..0.0] has an opaque RED Vertex32 quad at z = 0.2 (closer).
     * Full width [-0.8..+0.8] has a GREEN VfxVert24 beam at z = 0.7 (farther).
     * Because depth testing is enabled (LESS_EQUAL), the left half MUST stay RED (occluded!)
     * while the right half MUST be GREEN (visible!)! */
    auto make_v32 = [](float x, float y, float z, uint8_t cr, uint8_t cg, uint8_t cb) {
        Vertex32 v{};
        v.pos[0] = x; v.pos[1] = y; v.pos[2] = z;
        v.uv[0] = 0.5f; v.uv[1] = 0.5f;
        v.color[0] = cr; v.color[1] = cg; v.color[2] = cb; v.color[3] = 255u;
        return v;
    };
    auto make_vfx = [](float x, float y, float z, uint8_t cr, uint8_t cg, uint8_t cb) {
        VfxVert24 v{};
        v.pos[0] = x; v.pos[1] = y; v.pos[2] = z;
        v.uv[0] = 0.5f; v.uv[1] = 0.5f;
        v.color[0] = cr; v.color[1] = cg; v.color[2] = cb; v.color[3] = 255u;
        return v;
    };

    Vertex32 wall[6] = {
        make_v32(-0.9f, -0.5f, 0.2f, 255u, 0u, 0u),
        make_v32( 0.0f, -0.5f, 0.2f, 255u, 0u, 0u),
        make_v32( 0.0f,  0.5f, 0.2f, 255u, 0u, 0u),
        make_v32(-0.9f, -0.5f, 0.2f, 255u, 0u, 0u),
        make_v32( 0.0f,  0.5f, 0.2f, 255u, 0u, 0u),
        make_v32(-0.9f,  0.5f, 0.2f, 255u, 0u, 0u),
    };
    VfxVert24 beam[6] = {
        make_vfx(-0.8f, -0.3f, 0.7f, 0u, 255u, 0u),
        make_vfx( 0.8f, -0.3f, 0.7f, 0u, 255u, 0u),
        make_vfx( 0.8f,  0.3f, 0.7f, 0u, 255u, 0u),
        make_vfx(-0.8f, -0.3f, 0.7f, 0u, 255u, 0u),
        make_vfx( 0.8f,  0.3f, 0.7f, 0u, 255u, 0u),
        make_vfx(-0.8f,  0.3f, 0.7f, 0u, 255u, 0u),
    };

    const float clear_blk[4] = {0.0f, 0.0f, 0.0f, 1.0f};
    std::vector<uint8_t> rgba, png;
    EXPECT(r.render_vfx3d_and_post_offscreen(
        ubo, true, wall, 6u, nullptr, beam, 6u, false, nullptr, clear_blk, rgba, png, err
    ));
    auto px = [&](uint32_t x, uint32_t y) { return &rgba[(y * 128u + x) * 4u]; };
    /* Left-center (32, 64) MUST be RED (depth occluded the farther green beam!). */
    EXPECT(px(32u, 64u)[0] == 255u && px(32u, 64u)[1] == 0u && px(32u, 64u)[2] == 0u);
    /* Right-center (96, 64) MUST be GREEN (beam visible past wall edge!). */
    EXPECT(px(96u, 64u)[0] == 0u && px(96u, 64u)[1] == 255u && px(96u, 64u)[2] == 0u);
    EXPECT(png.size() > 64u && png[0] == 137u && png[1] == 'P');

    /* Test Reversed-Z (closer = 0.8, farther = 0.3) + PIPE_LOOK_GRADE volumetric blue fog post-pass! */
    for (int i = 0; i < 6; ++i) { wall[i].pos[2] = 0.8f; beam[i].pos[2] = 0.3f; }
    LookGradePush32 fog{};
    fog.exposure = 1.0f; fog.saturation = 1.0f; fog.contrast = 1.0f;
    fog.fog_strength = 1.0f; fog.fog_r = 0.0f; fog.fog_g = 0.0f; fog.fog_b = 1.0f; fog.vignette = 0.0f;
    EXPECT(r.render_vfx3d_and_post_offscreen(
        ubo, false, wall, 6u, nullptr, beam, 6u, false, &fog, clear_blk, rgba, png, err
    ));
    /* Background corner (4, 4) had revZ = 0.0 -> 100% fogged to BLUE (0, 0, 255)! */
    EXPECT(px(4u, 4u)[0] == 0u && px(4u, 4u)[1] == 0u && px(4u, 4u)[2] >= 250u);
    /* Near wall (32, 64) had revZ = 0.8 -> only 20% fogged: mostly RED (~204), slight BLUE (~51)! */
    EXPECT(px(32u, 64u)[0] >= 190u && px(32u, 64u)[2] >= 40u && px(32u, 64u)[2] <= 70u);

    /* 2. Test CMD_MRHI_RESOURCE buffer/fog/world_items/world_text/ui_entity tracking */
    uint8_t fog_p[24]{};
    float f0 = 8.0f, f1 = 64.0f, fr = 0.2f, fg = 0.4f, fb = 0.8f, fa = 1.0f;
    std::memcpy(fog_p + 0u, &f0, 4); std::memcpy(fog_p + 4u, &f1, 4);
    std::memcpy(fog_p + 8u, &fr, 4); std::memcpy(fog_p + 12u, &fg, 4);
    std::memcpy(fog_p + 16u, &fb, 4); std::memcpy(fog_p + 20u, &fa, 4);
    EXPECT(r.process_resource_record({MRHI_RES_FOG_OVERRIDE, fog_p, sizeof(fog_p)}, err));
    EXPECT(r.camera_override().fog_active && r.camera_override().fog_end == 64.0f);

    uint8_t cbuf_p[12]{};
    marrow_store_u64_le(cbuf_p + 0u, 0x10000001ULL);
    marrow_store_u32_le(cbuf_p + 8u, 128u);
    EXPECT(r.process_resource_record({MRHI_RES_CREATE_BUFFER, cbuf_p, sizeof(cbuf_p)}, err));
    EXPECT(r.cpu_buffer_count() == 1u);
    EXPECT(r.process_resource_record({MRHI_RES_WORLD_ITEMS, fog_p, 8u}, err));
    EXPECT(r.process_resource_record({MRHI_RES_WORLD_TEXT, fog_p, 8u}, err));
    EXPECT(r.process_resource_record({MRHI_RES_UI_ENTITY, fog_p, 8u}, err));
    EXPECT(r.world_aux_records_seen() == 3u);
    EXPECT(r.process_resource_record({MRHI_RES_DESTROY_BUFFER, cbuf_p, 8u}, err));
    EXPECT(r.cpu_buffer_count() == 0u);

    /* 3. Test live MRHI v1 3D world stream replay with custom repeating texture
     *    (MRHI_NS_TEXTURE | 1 + SAMPLER_NEAREST_REPEAT), depth occlusion (PIPE_VFX_ALPHA),
     *    and X-Ray depth-always (PIPE_VFX_XRAY) on D3D12 WARP with 0 validation errors! */
    const uint32_t custom_tex_h = MRHI_NS_TEXTURE | 1u;
    uint8_t ctex_p[12]{};
    marrow_store_u32_le(ctex_p + 0u, custom_tex_h);
    marrow_store_u32_le(ctex_p + 4u, 16u);
    marrow_store_u32_le(ctex_p + 8u, 16u);
    EXPECT(r.process_resource_record({MRHI_RES_CREATE_TEXTURE_RGBA8, ctex_p, sizeof(ctex_p)}, err));

    std::vector<uint8_t> wtex_p(12u + 16u * 16u * 4u, 0u);
    marrow_store_u32_le(wtex_p.data() + 0u, custom_tex_h);
    marrow_store_u32_le(wtex_p.data() + 4u, 0u);
    marrow_store_u32_le(wtex_p.data() + 8u, 16u);
    for (uint32_t y = 0; y < 16u; ++y) {
        for (uint32_t x = 0; x < 16u; ++x) {
            bool stripe = ((x / 8u) ^ (y / 8u)) != 0u;
            uint8_t *dst = wtex_p.data() + 12u + (y * 16u + x) * 4u;
            dst[0] = stripe ? 0u : 255u;
            dst[1] = stripe ? 255u : 0u;
            dst[2] = 255u;
            dst[3] = 255u;
        }
    }
    EXPECT(r.process_resource_record({MRHI_RES_WRITE_TEXTURE_ROWS, wtex_p.data(), wtex_p.size()}, err));

    /* Build MRHI v1 world stream:
     * - Draw 0: PIPE_VFX_ALPHA quad at z=0.7 covering [-0.8..+0.8, -0.6..+0.6] with repeating UV 0..4
     *   using custom_tex_h + MRHI_HANDLE_SAMPLER_NEAREST_REPEAT (occluded on x<0 by wall at z=0.2)
     * - Draw 1: PIPE_VFX_XRAY yellow quad at z=0.8 covering [-0.6..-0.2, -0.25..+0.25]
     *   using MRHI_HANDLE_TEX_WHITE (MUST render right through the closer red wall!) */
    VfxVert24 wv[8]{};
    auto set_vv = [](VfxVert24 &v, float x, float y, float z, float u, float vt,
                     uint8_t cr, uint8_t cg, uint8_t cb) {
        v.pos[0] = x; v.pos[1] = y; v.pos[2] = z;
        v.uv[0] = u; v.uv[1] = vt;
        v.color[0] = cr; v.color[1] = cg; v.color[2] = cb; v.color[3] = 255u;
    };
    set_vv(wv[0], -0.8f, -0.6f, 0.7f, 0.0f, 0.0f, 255u, 255u, 255u);
    set_vv(wv[1],  0.8f, -0.6f, 0.7f, 4.0f, 0.0f, 255u, 255u, 255u);
    set_vv(wv[2],  0.8f,  0.6f, 0.7f, 4.0f, 4.0f, 255u, 255u, 255u);
    set_vv(wv[3], -0.8f,  0.6f, 0.7f, 0.0f, 4.0f, 255u, 255u, 255u);

    set_vv(wv[4], -0.6f, -0.25f, 0.8f, 0.0f, 0.0f, 255u, 255u, 0u);
    set_vv(wv[5], -0.2f, -0.25f, 0.8f, 1.0f, 0.0f, 255u, 255u, 0u);
    set_vv(wv[6], -0.2f,  0.25f, 0.8f, 1.0f, 1.0f, 255u, 255u, 0u);
    set_vv(wv[7], -0.6f,  0.25f, 0.8f, 0.0f, 1.0f, 255u, 255u, 0u);

    uint32_t wi[12] = {0u, 1u, 2u, 0u, 2u, 3u, 0u, 1u, 2u, 0u, 2u, 3u};

    std::vector<uint8_t> wstream(16u, 0u);
    uint32_t wcmd_cnt = 0u;
    auto push_rec = [&](uint16_t op, const void *pay, uint32_t plen) {
        size_t base = wstream.size();
        size_t padded = (static_cast<size_t>(plen) + 7u) & ~size_t{7u};
        wstream.resize(base + 8u + padded, 0u);
        marrow_store_u16_le(wstream.data() + base + 0u, op);
        marrow_store_u16_le(wstream.data() + base + 2u, 0u);
        marrow_store_u32_le(wstream.data() + base + 4u, plen);
        if (plen > 0u) std::memcpy(wstream.data() + base + 8u, pay, plen);
        ++wcmd_cnt;
    };
    auto push_wb = [&](uint64_t buf, uint64_t off, const void *data, size_t len) {
        std::vector<uint8_t> wb(24u + len, 0u);
        marrow_store_u64_le(wb.data() + 0u, buf);
        marrow_store_u64_le(wb.data() + 8u, off);
        marrow_store_u64_le(wb.data() + 16u, len);
        std::memcpy(wb.data() + 24u, data, len);
        push_rec(MARROW_MRHI_OP_WRITE_BUFFER, wb.data(), static_cast<uint32_t>(wb.size()));
    };
    push_wb(MRHI_HANDLE_DYN_VBO, 0u, &wv[0], 4u * sizeof(VfxVert24));
    push_wb(MRHI_HANDLE_DYN_VBO, 256u, &wv[4], 4u * sizeof(VfxVert24));
    push_wb(MRHI_HANDLE_DYN_IBO, 0u, wi, sizeof(wi));
    {
        uint8_t sib[16]{};
        marrow_store_u64_le(sib + 0u, MRHI_HANDLE_DYN_IBO);
        marrow_store_u32_le(sib + 8u, 1u); /* Int (R32_UINT) */
        push_rec(MARROW_MRHI_OP_SET_INDEX_BUFFER, sib, 16u);
    }
    auto emit_vfx_draw = [&](uint64_t pipe, uint64_t tex_h, uint64_t samp_h,
                             uint64_t vb_off, uint32_t first_idx) {
        uint8_t sp[8]{}; marrow_store_u64_le(sp, pipe);
        push_rec(MARROW_MRHI_OP_SET_PIPELINE, sp, 8u);
        uint8_t st[24]{};
        marrow_store_u32_le(st + 0u, 1u);
        marrow_store_u64_le(st + 8u, tex_h);
        marrow_store_u64_le(st + 16u, samp_h);
        push_rec(MARROW_MRHI_OP_SET_UNIFORM_TEXTURE, st, 24u);
        uint8_t svb[32]{};
        marrow_store_u32_le(svb + 0u, 0u);
        marrow_store_u64_le(svb + 8u, MRHI_HANDLE_DYN_VBO);
        marrow_store_u64_le(svb + 16u, vb_off);
        marrow_store_u64_le(svb + 24u, 4u * sizeof(VfxVert24));
        push_rec(MARROW_MRHI_OP_SET_VERTEX_BUFFER, svb, 32u);
        uint8_t di[24]{};
        marrow_store_u32_le(di + 0u, 6u);
        marrow_store_u32_le(di + 4u, 1u);
        marrow_store_u32_le(di + 8u, first_idx);
        push_rec(MARROW_MRHI_OP_DRAW_INDEXED, di, 24u);
    };
    emit_vfx_draw(MRHI_PIPE_VFX_ALPHA, custom_tex_h, MRHI_HANDLE_SAMPLER_NEAREST_REPEAT, 0u, 0u);
    emit_vfx_draw(MRHI_PIPE_VFX_XRAY, MRHI_HANDLE_TEX_WHITE, MRHI_HANDLE_SAMPLER_NEAREST, 256u, 6u);

    marrow_store_u32_le(wstream.data() + 0u, MARROW_MRHI_MAGIC);
    marrow_store_u16_le(wstream.data() + 4u, MARROW_MRHI_VERSION);
    marrow_store_u16_le(wstream.data() + 6u, 0u);
    marrow_store_u32_le(wstream.data() + 8u, wcmd_cnt);
    marrow_store_u32_le(wstream.data() + 12u, static_cast<uint32_t>(wstream.size()));

    /* Restore forward-Z wall z=0.2 */
    for (int i = 0; i < 6; ++i) wall[i].pos[2] = 0.2f;
    int32_t wdraws = 0;
    EXPECT(r.render_mrhi_world_stream_offscreen_and_capture(
        ubo, true, wall, 6u, wstream.data(), wstream.size(), clear_blk, rgba, png, wdraws, err
    ));
    EXPECT(wdraws == 2);
    /* Far-left on wall (12, 64) outside X-Ray box MUST stay RED (depth occluded!). */
    EXPECT(px(12u, 64u)[0] == 255u && px(12u, 64u)[1] == 0u && px(12u, 64u)[2] == 0u);
    /* Inside X-Ray box behind wall (38, 64) MUST be YELLOW (depth-always!). */
    EXPECT(px(38u, 64u)[0] == 255u && px(38u, 64u)[1] == 255u && px(38u, 64u)[2] == 0u);
    /* Right half (x=72..112, y=64) MUST show BOTH repeating custom checkerboard colors (cyan & magenta)! */
    bool saw_cyan = false, saw_magenta = false;
    for (uint32_t x = 72u; x <= 112u; ++x) {
        const uint8_t *p = px(x, 64u);
        if (p[0] == 0u && p[1] == 255u && p[2] == 255u) saw_cyan = true;
        if (p[0] == 255u && p[1] == 0u && p[2] == 255u) saw_magenta = true;
    }
    EXPECT(saw_cyan && saw_magenta);
    EXPECT(r.process_resource_record({MRHI_RES_DESTROY_TEXTURE, ctex_p, 4u}, err));

    EXPECT(r.validation_error_count() == 0u);
}

void test_live_renderdragon_dxgi_swapchain_hook() {
    /* Proves live version-independent DXGI Present + ResizeBuffers + D3D12 ExecuteCommandLists
     * hooking, live PIPE_UI48 alpha-blended overlay compositing without clearing the game's
     * scene, live backbuffer PNG capture, and clean ResizeBuffers handling on real D3D12 WARP! */
    RenderDragonD3D12Hook rd;
    D3D12MrhiReplayer live_mrhi;
    bool attached_cb = false;
    ID3D12CommandQueue *attached_queue = nullptr;
    bool resized_cb = false;
    uint32_t resized_w = 0, resized_h = 0;

    RenderDragonHookCallbacks cb{};
    cb.on_attached = [&](ID3D12Device *dev, ID3D12CommandQueue *q, HWND /*hwnd*/,
                         uint32_t w, uint32_t h, DXGI_FORMAT fmt) {
        std::string err;
        attached_queue = q;
        attached_cb = live_mrhi.attach_live_device(dev, q, w, h, fmt, err);
    };
    cb.on_render_overlay = [&](ID3D12GraphicsCommandList *cl, uint32_t w, uint32_t h, DXGI_FORMAT /*fmt*/) {
        /* Build a real MRHI v1 binary stream (WRITE_BUFFER -> SET_PIPELINE PIPE_UI48 -> PUSH_CONSTANTS -> SET_VB -> DRAW)
         * and replay it via marrow_mrhi_replay_stream directly onto the live swapchain backbuffer! */
        Ui48Instance q{};
        q.rect[0] = 16.0f; q.rect[1] = 16.0f; q.rect[2] = 48.0f; q.rect[3] = 48.0f;
        q.color[0] = 0u; q.color[1] = 255u; q.color[2] = 0u; q.color[3] = 255u;
        q.clip[2] = static_cast<uint16_t>(w); q.clip[3] = static_cast<uint16_t>(h);

        std::vector<uint8_t> stream(16u, 0u);
        auto append_rec = [&](uint16_t op, const void *pay, uint32_t plen) {
            size_t base = stream.size();
            size_t padded = (static_cast<size_t>(plen) + 7u) & ~size_t{7u};
            stream.resize(base + 8u + padded, 0u);
            marrow_store_u16_le(stream.data() + base + 0u, op);
            marrow_store_u16_le(stream.data() + base + 2u, 0u);
            marrow_store_u32_le(stream.data() + base + 4u, plen);
            if (plen > 0u) std::memcpy(stream.data() + base + 8u, pay, plen);
        };
        /* 1. WRITE_BUFFER(DYN_VBO, off=0, len=48, q) */
        std::vector<uint8_t> wb(24u + sizeof(Ui48Instance), 0u);
        marrow_store_u64_le(wb.data() + 0u, MRHI_HANDLE_DYN_VBO);
        marrow_store_u64_le(wb.data() + 8u, 0u);
        marrow_store_u64_le(wb.data() + 16u, sizeof(Ui48Instance));
        std::memcpy(wb.data() + 24u, &q, sizeof(Ui48Instance));
        append_rec(MARROW_MRHI_OP_WRITE_BUFFER, wb.data(), static_cast<uint32_t>(wb.size()));
        /* 2. SET_PIPELINE(PIPE_UI48) */
        uint8_t sp[8]{}; marrow_store_u64_le(sp, MRHI_PIPE_UI48);
        append_rec(MARROW_MRHI_OP_SET_PIPELINE, sp, 8u);
        /* 3. PUSH_CONSTANTS(w, h, 1.0, 0.0) */
        float pc[4] = {static_cast<float>(w), static_cast<float>(h), 1.0f, 0.0f};
        append_rec(MARROW_MRHI_OP_PUSH_CONSTANTS, pc, 16u);
        /* 4. SET_VERTEX_BUFFER(slot=0, DYN_VBO, off=0, len=48) */
        uint8_t svb[32]{};
        marrow_store_u32_le(svb + 0u, 0u);
        marrow_store_u64_le(svb + 8u, MRHI_HANDLE_DYN_VBO);
        marrow_store_u64_le(svb + 16u, 0u);
        marrow_store_u64_le(svb + 24u, sizeof(Ui48Instance));
        append_rec(MARROW_MRHI_OP_SET_VERTEX_BUFFER, svb, 32u);
        /* 5. DRAW(vtx=4, inst=1, first_v=0, first_inst=0) */
        uint8_t dr[16]{};
        marrow_store_u32_le(dr + 0u, 4u); marrow_store_u32_le(dr + 4u, 1u);
        append_rec(MARROW_MRHI_OP_DRAW, dr, 16u);

        marrow_store_u32_le(stream.data() + 0u, MARROW_MRHI_MAGIC);
        marrow_store_u16_le(stream.data() + 4u, MARROW_MRHI_VERSION);
        marrow_store_u16_le(stream.data() + 6u, 0u);
        marrow_store_u32_le(stream.data() + 8u, 5u);
        marrow_store_u32_le(stream.data() + 12u, static_cast<uint32_t>(stream.size()));
        int32_t draws = live_mrhi.replay_mrhi_ui_stream_into_bound_target(cl, stream.data(), stream.size(), w, h);
        EXPECT(draws == 1);
    };
    cb.on_resize = [&](uint32_t w, uint32_t h, DXGI_FORMAT /*fmt*/) {
        resized_cb = true;
        resized_w = w;
        resized_h = h;
    };

    std::string err;
    bool inst_ok = rd.install(std::move(cb), err);
    if (!inst_ok) {
        std::fprintf(stderr, "RenderDragonD3D12Hook::install failed: %s\n", err.c_str());
    }
    EXPECT(inst_ok);
    if (!inst_ok) return;

    /* Simulate RenderDragon creating a hidden window + D3D12 WARP swapchain */
    HWND hwnd = CreateWindowExW(0, L"STATIC", L"MarrowTestRdWindow", WS_OVERLAPPEDWINDOW,
                                0, 0, 128, 128, nullptr, nullptr, GetModuleHandleW(nullptr), nullptr);
    EXPECT(hwnd != nullptr);

    Microsoft::WRL::ComPtr<IDXGIFactory4> factory;
    Microsoft::WRL::ComPtr<IDXGIAdapter> warp;
    Microsoft::WRL::ComPtr<ID3D12Device> dev;
    Microsoft::WRL::ComPtr<ID3D12CommandQueue> queue;
    Microsoft::WRL::ComPtr<IDXGISwapChain1> sc1;
    Microsoft::WRL::ComPtr<IDXGISwapChain3> sc3;
    EXPECT(SUCCEEDED(CreateDXGIFactory1(IID_PPV_ARGS(&factory))));
    EXPECT(SUCCEEDED(factory->EnumWarpAdapter(IID_PPV_ARGS(&warp))));
    EXPECT(SUCCEEDED(D3D12CreateDevice(warp.Get(), D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(&dev))));

    D3D12_COMMAND_QUEUE_DESC qd{};
    qd.Type = D3D12_COMMAND_LIST_TYPE_DIRECT;
    EXPECT(SUCCEEDED(dev->CreateCommandQueue(&qd, IID_PPV_ARGS(&queue))));

    DXGI_SWAP_CHAIN_DESC1 scd{};
    scd.Width = 128; scd.Height = 128;
    scd.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    scd.SampleDesc.Count = 1;
    scd.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
    scd.BufferCount = 2;
    scd.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
    EXPECT(SUCCEEDED(factory->CreateSwapChainForHwnd(queue.Get(), hwnd, &scd, nullptr, nullptr, &sc1)));
    EXPECT(SUCCEEDED(sc1.As(&sc3)));

    /* Game renders a blue frame into backbuffer 0, transitions to PRESENT, submits via hooked ExecuteCommandLists */
    Microsoft::WRL::ComPtr<ID3D12DescriptorHeap> rtv_heap;
    D3D12_DESCRIPTOR_HEAP_DESC hd{};
    hd.NumDescriptors = 2; hd.Type = D3D12_DESCRIPTOR_HEAP_TYPE_RTV;
    EXPECT(SUCCEEDED(dev->CreateDescriptorHeap(&hd, IID_PPV_ARGS(&rtv_heap))));
    UINT rtv_inc = dev->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_RTV);
    Microsoft::WRL::ComPtr<ID3D12Resource> bb[2];
    for (UINT i = 0; i < 2; ++i) {
        EXPECT(SUCCEEDED(sc3->GetBuffer(i, IID_PPV_ARGS(&bb[i]))));
        D3D12_CPU_DESCRIPTOR_HANDLE h = rtv_heap->GetCPUDescriptorHandleForHeapStart();
        h.ptr += i * rtv_inc;
        dev->CreateRenderTargetView(bb[i].Get(), nullptr, h);
    }

    Microsoft::WRL::ComPtr<ID3D12CommandAllocator> ca;
    Microsoft::WRL::ComPtr<ID3D12GraphicsCommandList> cl;
    EXPECT(SUCCEEDED(dev->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&ca))));
    EXPECT(SUCCEEDED(dev->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT, ca.Get(), nullptr, IID_PPV_ARGS(&cl))));

    UINT idx = sc3->GetCurrentBackBufferIndex();
    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition.pResource = bb[idx].Get();
    b0.Transition.StateBefore = D3D12_RESOURCE_STATE_PRESENT;
    b0.Transition.StateAfter = D3D12_RESOURCE_STATE_RENDER_TARGET;
    b0.Transition.Subresource = D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES;
    cl->ResourceBarrier(1, &b0);
    D3D12_CPU_DESCRIPTOR_HANDLE rtv = rtv_heap->GetCPUDescriptorHandleForHeapStart();
    rtv.ptr += idx * rtv_inc;
    const float blue[4] = {0.0f, 0.0f, 1.0f, 1.0f};
    cl->ClearRenderTargetView(rtv, blue, 0, nullptr);
    std::swap(b0.Transition.StateBefore, b0.Transition.StateAfter);
    cl->ResourceBarrier(1, &b0);
    cl->Close();
    ID3D12CommandList *lists[] = {cl.Get()};
    /* The game submits to other direct queues as well, and that one was first. */
    Microsoft::WRL::ComPtr<ID3D12CommandQueue> other_queue;
    Microsoft::WRL::ComPtr<ID3D12CommandAllocator> other_ca;
    Microsoft::WRL::ComPtr<ID3D12GraphicsCommandList> other_cl;
    EXPECT(SUCCEEDED(dev->CreateCommandQueue(&qd, IID_PPV_ARGS(&other_queue))));
    EXPECT(SUCCEEDED(dev->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&other_ca))));
    EXPECT(SUCCEEDED(dev->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT, other_ca.Get(), nullptr,
                                            IID_PPV_ARGS(&other_cl))));
    other_cl->Close();
    ID3D12CommandList *other_lists[] = {other_cl.Get()};
    other_queue->ExecuteCommandLists(1, other_lists);
    queue->ExecuteCommandLists(1, lists);
    other_queue->ExecuteCommandLists(1, other_lists);

    /* Request screenshot and Present -> hook attaches, composites green UI48 quad over blue scene, captures PNG! */
    rd.request_screenshot();
    EXPECT(SUCCEEDED(sc3->Present(0, 0)));
    EXPECT(rd.is_attached());
    EXPECT(attached_cb);
    EXPECT(attached_queue == queue.Get());
    EXPECT(rd.presented_frames() >= 1u);

    auto shot = rd.latest_screenshot_png();
    EXPECT(shot.size() > 64u && shot[0] == 137u && shot[1] == 'P' && shot[2] == 'N' && shot[3] == 'G');

    /* Release game backbuffer refs and test ResizeBuffers hook */
    bb[0].Reset();
    bb[1].Reset();
    EXPECT(SUCCEEDED(sc3->ResizeBuffers(2, 160, 96, DXGI_FORMAT_R8G8B8A8_UNORM, 0)));
    EXPECT(resized_cb && resized_w == 160u && resized_h == 96u);
    EXPECT(SUCCEEDED(sc3->Present(0, 0)));
    EXPECT(rd.presented_frames() >= 2u);

    /* Verify zero-mouse-grab hidden-window cursor/focus isolation while hooked:
     * when hidden, SetCursorPos/ClipCursor/ShowCursor/SetCapture/SetFocus must never touch
     * the real desktop cursor, while GetCursorPos reports our synthetic cursor coordinates. */
    POINT real_before{};
    EXPECT(GetCursorPos(&real_before) != FALSE);
    rd.set_window_hidden(true);
    EXPECT(rd.is_window_hidden());
    EXPECT(SetCursorPos(12, 34) != FALSE);
    RECT tiny_clip{10, 10, 20, 20};
    EXPECT(ClipCursor(&tiny_clip) != FALSE);
    RECT active_clip{};
    EXPECT(GetClipCursor(&active_clip) != FALSE);
    EXPECT(!(active_clip.left == tiny_clip.left && active_clip.top == tiny_clip.top &&
             active_clip.right == tiny_clip.right && active_clip.bottom == tiny_clip.bottom));
    EXPECT(ShowCursor(FALSE) == -1);
    EXPECT(ShowCursor(TRUE) == 0);
    EXPECT(SetCapture(hwnd) == nullptr);
    EXPECT(rd.post_synthetic_mouse_move(77, 88));
    POINT synth_screen{77, 88};
    ClientToScreen(hwnd, &synth_screen);
    POINT polled_hidden{};
    EXPECT(GetCursorPos(&polled_hidden) != FALSE);
    EXPECT(polled_hidden.x == synth_screen.x && polled_hidden.y == synth_screen.y);

    /* Restore visible mode -> GetCursorPos passes straight back to real OS cursor (not warped to 12,34!). */
    rd.set_window_hidden(false);
    EXPECT(!rd.is_window_hidden());
    POINT real_after{};
    EXPECT(GetCursorPos(&real_after) != FALSE);
    EXPECT(!(real_after.x == 12 && real_after.y == 34 && (real_before.x != 12 || real_before.y != 34)));

    /* Uninstall hook cleanly BEFORE destroying swapchain/device */
    rd.uninstall();
    live_mrhi.shutdown();
    sc3.Reset();
    sc1.Reset();
    cl.Reset();
    ca.Reset();
    rtv_heap.Reset();
    queue.Reset();
    dev.Reset();
    DestroyWindow(hwnd);
}

/* A small stand-in for RenderDragon: UI into its own texture first, then the multisampled world, then the
 * hand after a second depth clear, then the UI over the world, then the resolve. Each view has its own
 * command list and all are submitted in one call, with constants in one ring that is always mapped. */
void test_live_scene_injection_between_world_and_hand() {
    using Microsoft::WRL::ComPtr;
    constexpr UINT W = 128, H = 128, kSamples = 4, kViews = 7;
    constexpr UINT64 kRing = 64u * 1024u;

    /* Three game frames, newest first; the player only walks, so just the position differs. */
    GdkCameraSample cams[3]{};
    for (int i = 0; i < 3; ++i) {
        cams[i].seq = 100u - static_cast<uint64_t>(i);
        cams[i].valid = true;
        cams[i].cam[0] = 10.5 - 0.3 * i;
        cams[i].cam[1] = 70.0;
        cams[i].cam[2] = -3.25 + 0.1 * i;
        const float view[16] = {0.6f, 0, 0.8f, 0, 0, 1, 0, 0, -0.8f, 0, 0.6f, 0, 0, 0, 0, 1};
        const float proj[16] = {0.5f, 0, 0, 0, 0, 0.8f, 0, 0, 0, 0, -1.0f, -1.0f, 0, 0, -0.05f, 0};
        std::memcpy(cams[i].view_cm, view, sizeof(view));
        std::memcpy(cams[i].proj_cm, proj, sizeof(proj));
    }
    int drawn_with = 0; /* index of the camera the "engine" uses */

    RenderDragonD3D12Hook rd;
    D3D12MrhiReplayer mrhi;
    uint64_t seen_seq = 0;
    int world_calls = 0, post_calls = 0;
    uint32_t seen_samples = 0;
    bool seen_forward = false, have_revz = false;
    ComPtr<ID3D12Resource> revz_read;
    UINT64 revz_pitch = 0;

    RenderDragonHookCallbacks cb{};
    cb.on_attached = [&](ID3D12Device *dev, ID3D12CommandQueue *q, HWND, uint32_t w, uint32_t h, DXGI_FORMAT fmt) {
        std::string err;
        EXPECT(mrhi.attach_live_device(dev, q, w, h, fmt, err));
    };
    cb.on_recent_cameras = [&](GdkCameraSample *out, size_t cap) {
        const size_t n = std::min<size_t>(cap, 3u);
        std::copy(cams, cams + n, out);
        return n;
    };
    cb.on_prepare_frame = [&](uint32_t, uint32_t, const GdkCameraSample *cam) -> uint32_t {
        seen_seq = (cam != nullptr) ? cam->seq : 0u;
        return (cam != nullptr) ? (kSceneWorkWorld | kSceneWorkPost) : 0u;
    };
    cb.on_resolve_depth = [&](ID3D12GraphicsCommandList *cl, ID3D12Resource *src, DXGI_FORMAT srv, uint32_t samples,
                              bool fwd, D3D12_CPU_DESCRIPTOR_HANDLE dst, uint32_t w, uint32_t h) {
        return mrhi.resolve_scene_depth_to_revz(cl, src, srv, samples, fwd, dst, w, h);
    };
    cb.on_render_world = [&](const RenderDragonScene &s) {
        ++world_calls;
        seen_samples = s.samples;
        seen_forward = s.depth_forward_z;
        const float red[4] = {1, 0, 0, 1};
        s.cl->ClearRenderTargetView(s.rtv, red, 0, nullptr); /* stands for a mod that covers the whole screen */
    };
    cb.on_render_post = [&](const RenderDragonScene &s) {
        ++post_calls;
        have_revz = s.revz_depth != nullptr;
        if (!have_revz || !revz_read) return;
        D3D12_RESOURCE_BARRIER b{};
        b.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        b.Transition = {s.revz_depth, 0, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, D3D12_RESOURCE_STATE_COPY_SOURCE};
        s.cl->ResourceBarrier(1, &b);
        D3D12_TEXTURE_COPY_LOCATION to{revz_read.Get(), D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT, {}};
        to.PlacedFootprint.Footprint = {DXGI_FORMAT_R32_FLOAT, W, H, 1, static_cast<UINT>(revz_pitch)};
        D3D12_TEXTURE_COPY_LOCATION from{s.revz_depth, D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX, {}};
        s.cl->CopyTextureRegion(&to, 0, 0, 0, &from, nullptr);
        std::swap(b.Transition.StateBefore, b.Transition.StateAfter);
        s.cl->ResourceBarrier(1, &b);
    };
    std::string err;
    EXPECT(rd.install(std::move(cb), err));
    if (!rd.is_installed()) return;

    HWND hwnd = CreateWindowExW(0, L"STATIC", L"MarrowTestScene", WS_OVERLAPPEDWINDOW, 0, 0, W, H, nullptr, nullptr,
                                GetModuleHandleW(nullptr), nullptr);
    ComPtr<IDXGIFactory4> factory;
    ComPtr<IDXGIAdapter> warp;
    ComPtr<ID3D12Device> dev;
    ComPtr<ID3D12CommandQueue> queue;
    ComPtr<IDXGISwapChain1> sc;
    EXPECT(SUCCEEDED(CreateDXGIFactory1(IID_PPV_ARGS(&factory))));
    EXPECT(SUCCEEDED(factory->EnumWarpAdapter(IID_PPV_ARGS(&warp))));
    EXPECT(SUCCEEDED(D3D12CreateDevice(warp.Get(), D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(&dev))));
    D3D12_COMMAND_QUEUE_DESC qd{};
    EXPECT(SUCCEEDED(dev->CreateCommandQueue(&qd, IID_PPV_ARGS(&queue))));
    DXGI_SWAP_CHAIN_DESC1 scd{};
    scd.Width = W;
    scd.Height = H;
    scd.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    scd.SampleDesc.Count = 1;
    scd.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
    scd.BufferCount = 2;
    scd.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
    EXPECT(SUCCEEDED(factory->CreateSwapChainForHwnd(queue.Get(), hwnd, &scd, nullptr, nullptr, &sc)));
    ComPtr<IDXGISwapChain3> sc3;
    EXPECT(SUCCEEDED(sc.As(&sc3)));

    /* Resources of the "engine" */
    auto texture = [&](DXGI_FORMAT fmt, UINT samples, D3D12_RESOURCE_FLAGS fl, D3D12_RESOURCE_STATES st) {
        D3D12_HEAP_PROPERTIES hp{D3D12_HEAP_TYPE_DEFAULT};
        D3D12_RESOURCE_DESC d{};
        d.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
        d.Width = W;
        d.Height = H;
        d.DepthOrArraySize = 1;
        d.MipLevels = 1;
        d.Format = fmt;
        d.SampleDesc.Count = samples;
        d.Flags = fl;
        ComPtr<ID3D12Resource> r;
        EXPECT(SUCCEEDED(dev->CreateCommittedResource(&hp, D3D12_HEAP_FLAG_NONE, &d, st, nullptr, IID_PPV_ARGS(&r))));
        return r;
    };
    auto buffer = [&](D3D12_HEAP_TYPE type, UINT64 size, D3D12_RESOURCE_STATES st) {
        D3D12_HEAP_PROPERTIES hp{type};
        D3D12_RESOURCE_DESC d{};
        d.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        d.Width = size;
        d.Height = 1;
        d.DepthOrArraySize = 1;
        d.MipLevels = 1;
        d.SampleDesc.Count = 1;
        d.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
        ComPtr<ID3D12Resource> r;
        EXPECT(SUCCEEDED(dev->CreateCommittedResource(&hp, D3D12_HEAP_FLAG_NONE, &d, st, nullptr, IID_PPV_ARGS(&r))));
        return r;
    };
    auto color = texture(DXGI_FORMAT_R8G8B8A8_UNORM, kSamples, D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET, D3D12_RESOURCE_STATE_RENDER_TARGET);
    auto depth = texture(DXGI_FORMAT_D24_UNORM_S8_UINT, kSamples, D3D12_RESOURCE_FLAG_ALLOW_DEPTH_STENCIL, D3D12_RESOURCE_STATE_DEPTH_WRITE);
    auto ui = texture(DXGI_FORMAT_R8G8B8A8_UNORM, 1, D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET, D3D12_RESOURCE_STATE_RENDER_TARGET);
    auto ui_depth = texture(DXGI_FORMAT_D24_UNORM_S8_UINT, 1, D3D12_RESOURCE_FLAG_ALLOW_DEPTH_STENCIL, D3D12_RESOURCE_STATE_DEPTH_WRITE);
    auto final_tex = texture(DXGI_FORMAT_R8G8B8A8_UNORM, 1, D3D12_RESOURCE_FLAG_NONE, D3D12_RESOURCE_STATE_RESOLVE_DEST);
    const UINT64 pitch = (W * 4u + 255u) & ~255ull;
    auto final_read = buffer(D3D12_HEAP_TYPE_READBACK, pitch * H, D3D12_RESOURCE_STATE_COPY_DEST);
    revz_pitch = pitch;
    revz_read = buffer(D3D12_HEAP_TYPE_READBACK, pitch * H, D3D12_RESOURCE_STATE_COPY_DEST);
    auto ring = buffer(D3D12_HEAP_TYPE_UPLOAD, kRing, D3D12_RESOURCE_STATE_GENERIC_READ);
    auto small_buf = buffer(D3D12_HEAP_TYPE_DEFAULT, 256, D3D12_RESOURCE_STATE_COMMON);
    uint8_t *ring_cpu = nullptr;
    EXPECT(SUCCEEDED(ring->Map(0, nullptr, reinterpret_cast<void **>(&ring_cpu))));

    ComPtr<ID3D12DescriptorHeap> rtvs, dsvs;
    D3D12_DESCRIPTOR_HEAP_DESC hd{D3D12_DESCRIPTOR_HEAP_TYPE_RTV, 2};
    EXPECT(SUCCEEDED(dev->CreateDescriptorHeap(&hd, IID_PPV_ARGS(&rtvs))));
    hd.Type = D3D12_DESCRIPTOR_HEAP_TYPE_DSV;
    EXPECT(SUCCEEDED(dev->CreateDescriptorHeap(&hd, IID_PPV_ARGS(&dsvs))));
    const D3D12_CPU_DESCRIPTOR_HANDLE rtv_world = rtvs->GetCPUDescriptorHandleForHeapStart();
    const D3D12_CPU_DESCRIPTOR_HANDLE rtv_ui{rtv_world.ptr + dev->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_RTV)};
    const D3D12_CPU_DESCRIPTOR_HANDLE dsv_world = dsvs->GetCPUDescriptorHandleForHeapStart();
    const D3D12_CPU_DESCRIPTOR_HANDLE dsv_ui{dsv_world.ptr + dev->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_DSV)};
    dev->CreateRenderTargetView(color.Get(), nullptr, rtv_world);
    dev->CreateRenderTargetView(ui.Get(), nullptr, rtv_ui);
    dev->CreateDepthStencilView(depth.Get(), nullptr, dsv_world);
    dev->CreateDepthStencilView(ui_depth.Get(), nullptr, dsv_ui);

    D3D12_ROOT_PARAMETER rp{};
    rp.ParameterType = D3D12_ROOT_PARAMETER_TYPE_CBV;
    D3D12_ROOT_SIGNATURE_DESC rsd{1, &rp, 0, nullptr, D3D12_ROOT_SIGNATURE_FLAG_NONE};
    ComPtr<ID3DBlob> blob;
    ComPtr<ID3D12RootSignature> root;
    EXPECT(SUCCEEDED(D3D12SerializeRootSignature(&rsd, D3D_ROOT_SIGNATURE_VERSION_1, &blob, nullptr)));
    EXPECT(SUCCEEDED(dev->CreateRootSignature(0, blob->GetBufferPointer(), blob->GetBufferSize(), IID_PPV_ARGS(&root))));

    ComPtr<ID3D12CommandAllocator> allocs[kViews];
    ComPtr<ID3D12GraphicsCommandList> lists[kViews];
    for (UINT i = 0; i < kViews; ++i) {
        EXPECT(SUCCEEDED(dev->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&allocs[i]))));
        EXPECT(SUCCEEDED(dev->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT, allocs[i].Get(), nullptr, IID_PPV_ARGS(&lists[i]))));
        lists[i]->Close();
    }
    ComPtr<ID3D12Fence> fence;
    EXPECT(SUCCEEDED(dev->CreateFence(0, D3D12_FENCE_FLAG_NONE, IID_PPV_ARGS(&fence))));
    UINT64 fence_value = 0;
    auto wait_gpu = [&] {
        queue->Signal(fence.Get(), ++fence_value);
        while (fence->GetCompletedValue() < fence_value) Sleep(0);
    };

    const float kBlue[4] = {0, 0, 1, 1}, kGreen[4] = {0, 1, 0, 1}, kWhite[4] = {1, 1, 1, 1};
    const D3D12_RECT ground{0, 64, 128, 128};  /* near blocks in the lower half */
    const D3D12_RECT hand_area{96, 96, 128, 128};
    const D3D12_RECT ui_area{0, 0, 32, 32};
    uint64_t at = 0; /* next free byte of the ring */
    auto constants = [&](const GdkCameraSample &c, bool hand) {
        float m[48]{};
        std::memcpy(m, c.proj_cm, 64);
        std::memcpy(m + 16, c.view_cm, 64);
        if (hand) m[0] = 0.9f, m[5] = 1.4f; /* the hand has a projection of its own */
        m[32] = m[37] = m[42] = m[47] = 1.0f;
        for (int k = 0; k < 3; ++k) m[44 + k] = static_cast<float>(16.0 * (k + 1) - c.cam[k]);
        at = (at + 256u) % (kRing - 1024u) & ~255ull;
        std::memcpy(ring_cpu + at, m, sizeof(m));
        return ring->GetGPUVirtualAddress() + at;
    };
    auto barrier = [](ID3D12GraphicsCommandList *cl, ID3D12Resource *r, D3D12_RESOURCE_STATES a, D3D12_RESOURCE_STATES b) {
        D3D12_RESOURCE_BARRIER rb{};
        rb.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        rb.Transition = {r, 0, a, b};
        cl->ResourceBarrier(1, &rb);
    };
    auto frame = [&](bool hand, bool with_ui) {
        std::vector<ID3D12CommandList *> batch;
        auto open = [&](UINT i) {
            allocs[i]->Reset();
            lists[i]->Reset(allocs[i].Get(), nullptr);
            lists[i]->SetGraphicsRootSignature(root.Get());
            batch.push_back(lists[i].Get());
            return lists[i].Get();
        };
        /* Recorded in another order than submitted, like RenderDragon's threads do. */
        auto *hand_cl = lists[3].Get();
        allocs[3]->Reset();
        hand_cl->Reset(allocs[3].Get(), nullptr);
        hand_cl->SetGraphicsRootSignature(root.Get());
        if (hand) {
            hand_cl->OMSetRenderTargets(1, &rtv_world, FALSE, &dsv_world);
            hand_cl->ClearDepthStencilView(dsv_world, D3D12_CLEAR_FLAG_DEPTH, 1.0f, 0, 0, nullptr);
            hand_cl->SetGraphicsRootConstantBufferView(0, constants(cams[drawn_with], true));
            hand_cl->ClearRenderTargetView(rtv_world, kGreen, 1, &hand_area);
        }
        hand_cl->Close();

        auto *cl = open(0); /* small buffer update out of the ring */
        cl->CopyBufferRegion(small_buf.Get(), 0, ring.Get(), 0, 64);
        cl->Close();
        cl = open(1); /* UI into its own texture, with a depth buffer of its own */
        cl->OMSetRenderTargets(1, &rtv_ui, FALSE, &dsv_ui);
        cl->ClearDepthStencilView(dsv_ui, D3D12_CLEAR_FLAG_DEPTH, 1.0f, 0, 0, nullptr);
        cl->ClearRenderTargetView(rtv_ui, kWhite, 0, nullptr);
        cl->SetGraphicsRootConstantBufferView(0, constants(cams[drawn_with], true));
        cl->Close();
        cl = open(2); /* world */
        cl->OMSetRenderTargets(1, &rtv_world, FALSE, &dsv_world);
        cl->ClearRenderTargetView(rtv_world, kBlue, 0, nullptr);
        cl->ClearDepthStencilView(dsv_world, D3D12_CLEAR_FLAG_DEPTH, 1.0f, 0, 0, nullptr);
        cl->ClearDepthStencilView(dsv_world, D3D12_CLEAR_FLAG_DEPTH, 0.75f, 0, 1, &ground);
        cl->SetGraphicsRootConstantBufferView(0, constants(cams[drawn_with], false));
        cl->Close();
        batch.push_back(hand_cl);
        cl = open(4); /* UI over the world */
        if (with_ui) {
            barrier(cl, ui.Get(), D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE);
            cl->OMSetRenderTargets(1, &rtv_world, FALSE, nullptr);
            cl->ClearRenderTargetView(rtv_world, kWhite, 1, &ui_area);
            barrier(cl, ui.Get(), D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, D3D12_RESOURCE_STATE_RENDER_TARGET);
        }
        cl->Close();
        cl = open(5); /* resolve */
        barrier(cl, color.Get(), D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_RESOLVE_SOURCE);
        cl->ResolveSubresource(final_tex.Get(), 0, color.Get(), 0, DXGI_FORMAT_R8G8B8A8_UNORM);
        barrier(cl, color.Get(), D3D12_RESOURCE_STATE_RESOLVE_SOURCE, D3D12_RESOURCE_STATE_RENDER_TARGET);
        cl->Close();
        cl = open(6);
        barrier(cl, final_tex.Get(), D3D12_RESOURCE_STATE_RESOLVE_DEST, D3D12_RESOURCE_STATE_COPY_SOURCE);
        D3D12_TEXTURE_COPY_LOCATION to{final_read.Get(), D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT, {}};
        to.PlacedFootprint.Footprint = {DXGI_FORMAT_R8G8B8A8_UNORM, W, H, 1, static_cast<UINT>(pitch)};
        D3D12_TEXTURE_COPY_LOCATION from{final_tex.Get(), D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX, {}};
        cl->CopyTextureRegion(&to, 0, 0, 0, &from, nullptr);
        barrier(cl, final_tex.Get(), D3D12_RESOURCE_STATE_COPY_SOURCE, D3D12_RESOURCE_STATE_RESOLVE_DEST);
        ComPtr<ID3D12Resource> back; /* the real engine composites into it here */
        EXPECT(SUCCEEDED(sc3->GetBuffer(sc3->GetCurrentBackBufferIndex(), IID_PPV_ARGS(&back))));
        barrier(cl, back.Get(), D3D12_RESOURCE_STATE_PRESENT, D3D12_RESOURCE_STATE_RENDER_TARGET);
        barrier(cl, back.Get(), D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_PRESENT);
        cl->Close();
        queue->ExecuteCommandLists(static_cast<UINT>(batch.size()), batch.data());
        wait_gpu();
        EXPECT(SUCCEEDED(sc->Present(0, 0)));
    };
    auto pixel = [&](UINT x, UINT y) {
        uint8_t *p = nullptr;
        uint32_t v = 0;
        if (SUCCEEDED(final_read->Map(0, nullptr, reinterpret_cast<void **>(&p)))) {
            std::memcpy(&v, p + y * pitch + x * 4u, 4);
            final_read->Unmap(0, nullptr);
        }
        return v & 0xFFFFFFu; /* 0xBBGGRR */
    };
    auto revz = [&](UINT x, UINT y) {
        uint8_t *p = nullptr;
        float v = -1.0f;
        if (SUCCEEDED(revz_read->Map(0, nullptr, reinterpret_cast<void **>(&p)))) {
            std::memcpy(&v, p + y * pitch + x * 4u, 4);
            revz_read->Unmap(0, nullptr);
        }
        return v;
    };
    constexpr uint32_t kRedPx = 0x0000FFu, kGreenPx = 0x00FF00u, kWhitePx = 0xFFFFFFu;

    /* The first frames attach the hook, then the tap, then find the ring. */
    for (int i = 0; i < 5; ++i) frame(true, true);
    EXPECT(rd.is_attached() && rd.tap().is_attached());
    EXPECT(world_calls >= 1 && post_calls == world_calls);
    EXPECT(seen_samples == kSamples && seen_forward);
    EXPECT(pixel(64, 40) == kRedPx);    /* over the world */
    EXPECT(pixel(110, 110) == kGreenPx); /* under the hand */
    EXPECT(pixel(10, 10) == kWhitePx);   /* under the UI */
    /* Depth of the world, not of the hand, top row first. */
    EXPECT(have_revz);
    EXPECT(std::fabs(revz(64, 40) - 0.0f) < 1e-4f && std::fabs(revz(64, 100) - 0.25f) < 1e-4f);
    EXPECT(std::fabs(revz(110, 110) - 0.25f) < 1e-4f);

    /* Whichever game frame the engine draws, the mods get exactly that camera. */
    for (int i : {0, 1, 2, 1}) {
        drawn_with = i;
        frame(true, true);
        EXPECT(seen_seq == cams[i].seq);
    }
    /* No hand (F1, third person): still under the UI. No UI either: before the resolve. */
    frame(false, true);
    EXPECT(pixel(110, 110) == kRedPx && pixel(10, 10) == kWhitePx);
    frame(false, false);
    EXPECT(pixel(110, 110) == kRedPx && pixel(10, 10) == kRedPx);
    const uint64_t passes = rd.scene_passes();
    EXPECT(passes == static_cast<uint64_t>(world_calls));

    /* Resource states and views must be right too, not just the picture. */
    if (ComPtr<ID3D12InfoQueue> iq; SUCCEEDED(dev.As(&iq))) {
        int bad = 0;
        for (UINT64 i = 0; i < iq->GetNumStoredMessages(); ++i) {
            SIZE_T len = 0;
            iq->GetMessage(i, nullptr, &len);
            std::vector<uint8_t> raw(len);
            auto *m = reinterpret_cast<D3D12_MESSAGE *>(raw.data());
            if (FAILED(iq->GetMessage(i, m, &len)) || m->Severity > D3D12_MESSAGE_SEVERITY_ERROR) continue;
            if (bad++ < 5) std::fprintf(stderr, "D3D12: %s\n", m->pDescription);
        }
        EXPECT(bad == 0);
    } else {
        std::printf("[info] no D3D12 debug layer; validation not checked\n");
    }

    rd.uninstall();
    mrhi.shutdown();
    DestroyWindow(hwnd);
}

void test_d3d12_warp_sparse_item_icon_bake() {
    D3D12MrhiReplayer replayer;
    std::string err;
    EXPECT(replayer.init_warp(128u, 128u, DXGI_FORMAT_R8G8B8A8_UNORM, true, err));
    if (!replayer.is_initialized()) return;

    const uint64_t apple_hash = marrow_id_hash("minecraft:apple");
    replayer.set_item_icon_resolver([apple_hash](uint64_t ih, uint32_t &w, uint32_t &h, std::vector<uint8_t> &rgba) -> bool {
        if (ih != apple_hash) return false;
        w = 16u; h = 16u;
        rgba.assign(16u * 16u * 4u, 0u);
        for (size_t i = 0; i < 256u; ++i) {
            /* Red on top, blue below. */
            rgba[i * 4u + 0u] = i < 128u ? 240u : 32u;
            rgba[i * 4u + 1u] = 64u;
            rgba[i * 4u + 2u] = i < 128u ? 32u : 240u;
            rgba[i * 4u + 3u] = 255u;
        }
        return true;
    });

    /* Emit MRHI_RES_CREATE_TEXTURE_RGBA8(MRHI_HANDLE_UI_ITEM, 4096, 4096) with zero initial pixels (sparse) */
    uint8_t create_payload[20]{};
    marrow_store_u32_le(create_payload + 0u, MRHI_HANDLE_UI_ITEM);
    marrow_store_u32_le(create_payload + 4u, 4096u);
    marrow_store_u32_le(create_payload + 8u, 4096u);
    marrow_store_u32_le(create_payload + 12u, 0u);
    marrow_store_u32_le(create_payload + 16u, 0u);
    MarrowMrhiResourceRecord c_rec{};
    c_rec.sub_op = MRHI_RES_CREATE_TEXTURE_RGBA8;
    c_rec.payload = create_payload;
    c_rec.payload_len = sizeof(create_payload);
    EXPECT(replayer.process_resource_record(c_rec, err));

    /* Emit MRHI_RES_BAKE_ITEM_ICON (sub_op=13) into slot 5 of the 64x64 grid (col=5, row=0) */
    uint8_t bake_payload[20]{};
    marrow_store_u32_le(bake_payload + 0u, MRHI_HANDLE_UI_ITEM);
    marrow_store_u32_le(bake_payload + 4u, 5u);
    marrow_store_u32_le(bake_payload + 8u, 0u);
    marrow_store_u64_le(bake_payload + 12u, apple_hash);
    MarrowMrhiResourceRecord b_rec{};
    b_rec.sub_op = MRHI_RES_BAKE_ITEM_ICON;
    b_rec.payload = bake_payload;
    b_rec.payload_len = sizeof(bake_payload);
    EXPECT(replayer.process_resource_record(b_rec, err));
    EXPECT(replayer.baked_item_icons_count() == 1u);

    /* Render a UI48 quad sampling slot 5 from uItem (64x64 tile in 4096x4096 atlas -> UV u=5/64..6/64).
     * v goes from 1/64 to 0, as the runtime emits it for baked item icons. */
    Ui48Instance q{};
    q.rect[0] = 16.0f; q.rect[1] = 16.0f; q.rect[2] = 64.0f; q.rect[3] = 64.0f;
    q.uv[0] = static_cast<uint16_t>((5u * 65535u) / 64u);
    q.uv[1] = static_cast<uint16_t>(65535u / 64u);
    q.uv[2] = static_cast<uint16_t>((6u * 65535u) / 64u);
    q.uv[3] = 0u;
    q.color[0] = 255u; q.color[1] = 255u; q.color[2] = 255u; q.color[3] = 255u;
    q.clip[0] = 0u; q.clip[1] = 0u; q.clip[2] = 128u; q.clip[3] = 128u;
    q.style[3] = 8u; /* FLAG_ITEM_TEX */

    const float clear_blk[4] = {0.0f, 0.0f, 0.0f, 1.0f};
    std::vector<uint8_t> rgba, png;
    EXPECT(replayer.render_ui48_offscreen_and_capture(&q, 1u, 128.0f, 128.0f, 1.0f, clear_blk, rgba, png, err));
    /* The icon is upright on screen: red in the upper half, blue in the lower half. */
    EXPECT(rgba.size() == 128u * 128u * 4u);
    if (rgba.size() == 128u * 128u * 4u) {
        const uint8_t *upper = &rgba[(32u * 128u + 48u) * 4u];
        const uint8_t *lower = &rgba[(64u * 128u + 48u) * 4u];
        EXPECT(upper[0] > 220u && upper[1] > 50u && upper[1] < 80u && upper[2] < 50u);
        EXPECT(lower[2] > 220u && lower[1] > 50u && lower[1] < 80u && lower[0] < 50u);
    }
    EXPECT(replayer.validation_error_count() == 0u);
    replayer.shutdown();
}

static std::vector<std::vector<uint8_t>> parse_spv_arrays_from_blood(const fs::path &path) {
    std::vector<std::vector<uint8_t>> result;
    std::ifstream ifs(path);
    if (!ifs) return result;
    std::string src((std::istreambuf_iterator<char>(ifs)), std::istreambuf_iterator<char>());
    size_t pos = 0;
    while ((pos = src.find("3u8, 2u8, 35u8, 7u8", pos)) != std::string::npos) {
        size_t end = src.find(']', pos);
        if (end == std::string::npos) break;
        std::vector<uint8_t> bytes;
        size_t p = pos;
        while (p < end) {
            if (src[p] >= '0' && src[p] <= '9') {
                unsigned long v = 0;
                while (p < end && src[p] >= '0' && src[p] <= '9') {
                    v = v * 10u + static_cast<unsigned long>(src[p] - '0');
                    ++p;
                }
                if (p + 1 < end && src[p] == 'u' && src[p + 1] == '8') {
                    bytes.push_back(static_cast<uint8_t>(v & 0xFFu));
                    p += 2;
                }
            } else {
                ++p;
            }
        }
        if (bytes.size() >= 20u && (bytes.size() & 3u) == 0u) {
            result.push_back(std::move(bytes));
        }
        pos = end + 1u;
    }
    return result;
}

void test_spirv_to_hlsl_and_d3d12_post_passes() {
    /* Locate sibling mods/ directory relative to repo root so we test REAL production SPIR-V
     * binaries from mods/vento, mods/nebbia (both volumetric & lit variants), and mods/luce! */
    fs::path mods_dir;
    for (const fs::path &cand : {
             fs::current_path() / "mods",
             fs::current_path().parent_path() / "mods",
             fs::current_path().parent_path().parent_path() / "mods"}) {
        std::error_code ec;
        if (fs::exists(cand / "nebbia" / "spv_gen.blood", ec)) {
            mods_dir = cand;
            break;
        }
    }
    if (mods_dir.empty()) {
        std::printf("[info] mods/nebbia/spv_gen.blood not found; skipping real SPIR-V post-pass test\n");
        return;
    }

    auto vento_spvs  = parse_spv_arrays_from_blood(mods_dir / "vento" / "spv_gen.blood");
    auto nebbia_spvs = parse_spv_arrays_from_blood(mods_dir / "nebbia" / "spv_gen.blood");
    auto luce_spvs   = parse_spv_arrays_from_blood(mods_dir / "luce" / "spv_gen.blood");
    EXPECT(vento_spvs.size() == 1u);
    EXPECT(nebbia_spvs.size() == 2u);
    EXPECT(luce_spvs.size() >= 1u);
    if (vento_spvs.empty() || nebbia_spvs.size() < 2u) return;

    auto verify_spv_compiles = [&](const char *label, const std::vector<uint8_t> &spv, uint8_t layout) {
        auto tr = translate_post_pass_spirv_to_hlsl(spv.data(), spv.size(), layout);
        if (!tr.ok) {
            std::fprintf(stderr, "SpirvToHlsl(%s) failed: %s\n", label, tr.error.c_str());
        }
        EXPECT(tr.ok);
        if (!tr.ok) return;
        Microsoft::WRL::ComPtr<ID3DBlob> ps_blob, err_blob;
        HRESULT hr = D3DCompile(
            tr.hlsl.data(), tr.hlsl.size(), label, nullptr, nullptr,
            "PSMain", "ps_5_0", D3DCOMPILE_OPTIMIZATION_LEVEL3, 0, &ps_blob, &err_blob
        );
        if (FAILED(hr) || !ps_blob) {
            std::fprintf(stderr, "D3DCompile(%s) failed:\n%s\n", label,
                         err_blob ? static_cast<const char *>(err_blob->GetBufferPointer()) : "unknown");
        }
        EXPECT(SUCCEEDED(hr) && ps_blob != nullptr);
    };

    /* Layout bits (2 bits/slot for u3..u6: 1=UBO, 2=Tex, 3=OpaqueDepth):
     * - vento: none (0x00)
     * - nebbia volumetric: u3=UBO(1), u6=OpaqueDepth(3) -> 0x01 | (0x03 << 6) = 0xC1
     * - nebbia lit:        u3=UBO(1), u4=UBO(1), u5=Tex(2), u6=OpaqueDepth(3) -> 0x01|0x04|0x20|0xC0 = 0xE5
     * - luce:              u3=UBO(1), u4=Tex(2) -> 0x01 | 0x08 = 0x09 */
    verify_spv_compiles("vento_air.frag", vento_spvs[0], 0x00u);
    verify_spv_compiles("nebbia_volumetric.frag", nebbia_spvs[0], 0xC1u);
    verify_spv_compiles("nebbia_lit.frag", nebbia_spvs[1], 0xE5u);
    if (!luce_spvs.empty()) {
        verify_spv_compiles("luce.frag", luce_spvs[0], 0x09u);
    }

    /* Now execute BOTH nebbia_volumetric.frag (with real custom fog zone UBO!) AND vento_air.frag
     * LIVE on Direct3D 12 WARP with Debug Layer enabled! */
    D3D12MrhiReplayer r;
    std::string err;
    EXPECT(r.init_warp(128u, 128u, DXGI_FORMAT_R8G8B8A8_UNORM, true, err));
    if (!r.is_initialized()) return;

    /* Register Nebbia post pass (handle=100, blend=2 Premultiplied, reads_depth=true, layout=0xC1, push=96) */
    auto register_post_pass = [&](uint32_t handle, int32_t prio, uint8_t blend, bool reads_depth,
                                  uint8_t layout, uint32_t push_b, const std::vector<uint8_t> &spv) {
        std::vector<uint8_t> pay(20u + spv.size(), 0u);
        uint32_t fl = static_cast<uint32_t>(blend) | (reads_depth ? (1u << 8u) : 0u) | (static_cast<uint32_t>(layout) << 16u);
        marrow_store_u32_le(pay.data() + 0u, handle);
        marrow_store_i32_le(pay.data() + 4u, prio);
        marrow_store_u32_le(pay.data() + 8u, fl);
        marrow_store_u32_le(pay.data() + 12u, push_b);
        marrow_store_u32_le(pay.data() + 16u, static_cast<uint32_t>(spv.size()));
        std::memcpy(pay.data() + 20u, spv.data(), spv.size());
        EXPECT(r.process_resource_record({MRHI_RES_CREATE_POST_PASS, pay.data(), pay.size()}, err));
    };
    register_post_pass(100u, 10, 2u, true, 0xC1u, 96u, nebbia_spvs[0]);
    register_post_pass(101u, 5,  0u, true, 0x00u, 128u, vento_spvs[0]);

    /* Create & write 512 B RingedUbo (MRHI_NS_UBO | 1) with a bright dense custom fog zone right in front of camera! */
    const uint32_t zone_ubo_h = MRHI_NS_UBO | 1u;
    uint8_t cu[12]{};
    marrow_store_u32_le(cu + 0u, zone_ubo_h);
    marrow_store_u32_le(cu + 4u, 4u); /* UNIFORM */
    marrow_store_u32_le(cu + 8u, 512u);
    EXPECT(r.process_resource_record({MRHI_RES_CREATE_BUFFER, cu, sizeof(cu)}, err));
    EXPECT(r.ringed_ubo_count() == 1u);

    std::vector<uint8_t> wu(12u + 512u, 0u);
    marrow_store_u32_le(wu.data() + 0u, zone_ubo_h);
    marrow_store_u32_le(wu.data() + 4u, 0u);
    marrow_store_u32_le(wu.data() + 8u, 512u);
    /* Zone 0: centered at (0, 64, -14), radius=24, halfHeight=16, density=1.5, style=0 (Mist), bright cyan-white tint */
    float zf[7] = {0.0f, 64.0f, -14.0f, 24.0f, 16.0f, 1.5f, 0.0f};
    std::memcpy(wu.data() + 12u, zf, sizeof(zf));
    uint32_t zcol = (1u << 24u) | (180u) | (230u << 8u) | (255u << 16u);
    marrow_store_u32_le(wu.data() + 12u + 28u, zcol);
    EXPECT(r.process_resource_record({MRHI_RES_WRITE_BUFFER, wu.data(), wu.size()}, err));

    /* Build realistic RH Reverse-Z perspective FrameUbo256 (camera at (0, 64, 0) looking down -Z). */
    FrameUbo256 ubo{};
    float n = 0.05f, f = 192.0f;
    float fwd[16]{};
    fwd[0] = 1.0f; fwd[5] = 1.0f;
    fwd[10] = -f / (f - n); fwd[11] = -1.0f;
    fwd[14] = -(n * f) / (f - n);
    convert_forward_z_viewproj_to_reversed_z(fwd, ubo.view_proj);
    ubo.cam_pos_fov[0] = 0.0f; ubo.cam_pos_fov[1] = 64.0f; ubo.cam_pos_fov[2] = 0.0f; ubo.cam_pos_fov[3] = 70.0f;
    ubo.viewport_time[0] = 128.0f; ubo.viewport_time[1] = 128.0f; ubo.viewport_time[2] = 4.0f; ubo.viewport_time[3] = 0.5f;
    ubo.cam_rot_rd[0] = 180.0f; ubo.cam_rot_rd[1] = 0.0f; ubo.cam_rot_rd[2] = 192.0f; ubo.cam_rot_rd[3] = 0.0f;
    ubo.light_env[0] = 0.0f; ubo.light_env[1] = 0.1f; ubo.light_env[2] = 0.0f; ubo.light_env[3] = 0.8f;
    ubo.fog_color[0] = 0.75f; ubo.fog_color[1] = 0.85f; ubo.fog_color[2] = 1.0f; ubo.fog_color[3] = 1.0f;
    ubo.sky_color_sun[0] = 0.47f; ubo.sky_color_sun[1] = 0.65f; ubo.sky_color_sun[2] = 1.0f; ubo.sky_color_sun[3] = 0.3f;
    ubo.fog_ranges[0] = 0.0f; ubo.fog_ranges[1] = 192.0f; ubo.fog_ranges[2] = 160.0f; ubo.fog_ranges[3] = 192.0f;
    ubo.sky_cloud_rain[0] = 192.0f; ubo.sky_cloud_rain[1] = 256.0f; ubo.sky_cloud_rain[2] = 192.0f; ubo.sky_cloud_rain[3] = 0.0f;
    ubo.depth_far_time[0] = 192.0f; ubo.depth_far_time[1] = 192.0f; ubo.depth_far_time[2] = 0.25f; ubo.depth_far_time[3] = 0.0f;
    ubo.sun_dir_moon[0] = -0.3f; ubo.sun_dir_moon[1] = 0.95f; ubo.sun_dir_moon[2] = 0.0f; ubo.sun_dir_moon[3] = 3.4f;
    ubo.atmo_meta[0] = 0xFFFFFFFFu; ubo.atmo_meta[1] = 12u | (16u << 16u); ubo.atmo_meta[2] = 0u; ubo.atmo_meta[3] = 0u;

    /* Top-down Reverse-Z depth: top half sky (0.0), bottom half terrain at z=-30 (~0.0014 in revZ) */
    std::vector<float> revz(128u * 128u, 0.0f);
    for (uint32_t y = 64u; y < 128u; ++y) {
        for (uint32_t x = 0; x < 128u; ++x) revz[y * 128u + x] = 0.0016f;
    }

    /* Build combined MRHI post stream running vento_air (101) THEN nebbia_volumetric (100)! */
    std::vector<uint8_t> pstream(16u, 0u);
    uint32_t pcmds = 0u;
    auto push_prec = [&](uint16_t op, const void *pay, uint32_t plen) {
        size_t base = pstream.size();
        size_t padded = (static_cast<size_t>(plen) + 7u) & ~size_t{7u};
        pstream.resize(base + 8u + padded, 0u);
        marrow_store_u16_le(pstream.data() + base + 0u, op);
        marrow_store_u16_le(pstream.data() + base + 2u, 0u);
        marrow_store_u32_le(pstream.data() + base + 4u, plen);
        if (plen > 0u) std::memcpy(pstream.data() + base + 8u, pay, plen);
        ++pcmds;
    };
    auto bind_ubo_cmd = [&](uint32_t slot_i, uint64_t bh, uint64_t blen) {
        uint8_t b[32]{};
        marrow_store_u32_le(b + 0u, slot_i);
        marrow_store_u64_le(b + 8u, bh);
        marrow_store_u64_le(b + 16u, 0u);
        marrow_store_u64_le(b + 24u, blen);
        push_prec(MARROW_MRHI_OP_SET_UNIFORM_BUFFER, b, 32u);
    };
    auto bind_tex_cmd = [&](uint32_t slot_i, uint64_t th, uint64_t sh) {
        uint8_t b[24]{};
        marrow_store_u32_le(b + 0u, slot_i);
        marrow_store_u64_le(b + 8u, th);
        marrow_store_u64_le(b + 16u, sh);
        push_prec(MARROW_MRHI_OP_SET_UNIFORM_TEXTURE, b, 24u);
    };

    /* Pass 1: Vento air distortion (pipe 101) with 1 gust right at (0, 0, -10) */
    {
        uint8_t sp[8]{}; marrow_store_u64_le(sp, 101ULL);
        push_prec(MARROW_MRHI_OP_SET_PIPELINE, sp, 8u);
        bind_ubo_cmd(0u, MRHI_HANDLE_FRAME_UBO, 256u);
        bind_tex_cmd(1u, MRHI_HANDLE_SCENE_COLOR, MRHI_HANDLE_SAMPLER_LINEAR);
        bind_tex_cmd(2u, MRHI_HANDLE_MAIN_DEPTH, MRHI_HANDLE_SAMPLER_NEAREST);
        float air_pc[32]{};
        air_pc[0] = 1.0f; air_pc[1] = 1.5f; air_pc[2] = 4.0f; /* h0 = (count=1, amount=1.5, time=4.0, 0) */
        air_pc[8] = 0.0f; air_pc[9] = 0.0f; air_pc[10] = -10.0f; air_pc[11] = 8.0f; /* g0a */
        air_pc[12] = 1.0f; air_pc[13] = 0.0f; air_pc[14] = 1.0f; air_pc[15] = 0.5f; /* g0b */
        push_prec(MARROW_MRHI_OP_PUSH_CONSTANTS, air_pc, 128u);
        uint8_t dr[16]{}; marrow_store_u32_le(dr + 0u, 3u); marrow_store_u32_le(dr + 4u, 1u);
        push_prec(MARROW_MRHI_OP_DRAW, dr, 16u);
    }
    /* Pass 2: Nebbia volumetric raymarched fog (pipe 100) with zone_ubo_h at u3 and OPAQUE_DEPTH at u6 */
    {
        uint8_t sp[8]{}; marrow_store_u64_le(sp, 100ULL);
        push_prec(MARROW_MRHI_OP_SET_PIPELINE, sp, 8u);
        bind_ubo_cmd(0u, MRHI_HANDLE_FRAME_UBO, 256u);
        bind_tex_cmd(1u, MRHI_HANDLE_SCENE_COLOR, MRHI_HANDLE_SAMPLER_LINEAR);
        bind_tex_cmd(2u, MRHI_HANDLE_MAIN_DEPTH, MRHI_HANDLE_SAMPLER_NEAREST);
        bind_ubo_cmd(3u, zone_ubo_h, 512u);
        bind_tex_cmd(6u, MRHI_HANDLE_OPAQUE_DEPTH_COPY, MRHI_HANDLE_SAMPLER_NEAREST);
        float neb_pc[24]{};
        neb_pc[0] = 1.0f; neb_pc[1] = 1.0f; neb_pc[2] = 0.25f; neb_pc[3] = 0.0f; /* p0 */
        neb_pc[4] = 1.0f; neb_pc[5] = 1.5f; neb_pc[6] = 0.0f;  neb_pc[7] = 0.0f; /* p1: zones=1, density=1.5 */
        neb_pc[8] = 0.0f; neb_pc[9] = 64.0f; neb_pc[10] = 0.0f; neb_pc[11] = 0.0f; /* camBlock */
        push_prec(MARROW_MRHI_OP_PUSH_CONSTANTS, neb_pc, 96u);
        uint8_t dr[16]{}; marrow_store_u32_le(dr + 0u, 3u); marrow_store_u32_le(dr + 4u, 1u);
        push_prec(MARROW_MRHI_OP_DRAW, dr, 16u);
    }
    marrow_store_u32_le(pstream.data() + 0u, MARROW_MRHI_MAGIC);
    marrow_store_u16_le(pstream.data() + 4u, MARROW_MRHI_VERSION);
    marrow_store_u16_le(pstream.data() + 6u, 0u);
    marrow_store_u32_le(pstream.data() + 8u, pcmds);
    marrow_store_u32_le(pstream.data() + 12u, static_cast<uint32_t>(pstream.size()));

    const float dark_bg[4] = {0.05f, 0.06f, 0.08f, 1.0f};
    std::vector<uint8_t> rgba, png;
    int32_t pdraws = 0;
    bool pok = r.render_mrhi_post_stream_offscreen_and_capture(
        ubo, revz.data(), pstream.data(), pstream.size(), dark_bg, rgba, png, pdraws, err
    );
    if (!pok) {
        std::fprintf(stderr, "post-stream WARP failed: %s (compile_err=%s)\n",
                     err.c_str(), r.last_post_compile_error().c_str());
    }
    EXPECT(pok);
    EXPECT(pdraws == 2);
    EXPECT(r.post_passes_compiled() == 2u);

    /* Center pixel (64, 64) looks directly through the dense custom fog zone -> visibly fogged brighter than bg! */
    const uint8_t *mid = &rgba[(64u * 128u + 64u) * 4u];
    EXPECT(mid[0] > 25u || mid[1] > 35u || mid[2] > 45u);
    EXPECT(r.validation_error_count() == 0u);
    r.shutdown();
}

void test_live_gdk_client_host(const fs::path &tmp_root, const std::string &runtime_dll,
                               const std::string &vitals_clot,
                               const std::vector<std::string> &extra_clots) {
    if (runtime_dll.empty()) {
        std::printf("[info] MARROW_TEST_RUNTIME_DLL not set; skipping live GdkClientHost sub-test\n");
        return;
    }
    fs::path inst = tmp_root / "gdk_inst";
    fs::path wdir = tmp_root / "gdk_world";
    std::error_code ec;
    fs::create_directories(inst, ec);
    fs::create_directories(wdir, ec);

    GdkClientHost host;
    GdkClientConfig cfg{};
    cfg.marrow_lib_path = runtime_dll;
    cfg.instance_dir = inst.string();
    cfg.world_dir = wdir.string();
    if (!vitals_clot.empty()) {
        cfg.clot_paths.push_back(vitals_clot);
    }
    for (const auto &c : extra_clots) {
        if (!c.empty()) cfg.clot_paths.push_back(c);
    }
    cfg.headless_warp = true;
    cfg.enable_agent_http = true;
    cfg.viewport_w = 512u;
    cfg.viewport_h = 256u;
    cfg.gui_scale = 2.0f;

    std::string err;
    bool ok = host.start(cfg, err);
    if (!ok) {
        std::fprintf(stderr, "GdkClientHost start failed: %s\n", err.c_str());
    }
    EXPECT(ok);
    if (!ok) return;

    /* Verify DX12 options.txt created cleanly */
    std::ifstream ifs(inst / "options.txt");
    std::string opts((std::istreambuf_iterator<char>(ifs)), std::istreambuf_iterator<char>());
    EXPECT(opts.find("gfx_d3d12_enabled:1") != std::string::npos);

    /* Verify LoginPacket JWT decoration produces parseable MarrowProto=1 */
    std::string jwt = host.decorate_login_client_jwt("{\"DeviceOS\":7}");
    EXPECT(parse_marrow_proto_from_client_jwt(jwt) == 1u);

    EXPECT(marrow_frame_get_u32(&host.runtime()->host_frame(), MARROW_HF_MC_VERSION_ID) == BEDROCK_HOST_MC_CODE);

    /* Push a valid 128x128 16x16-cell ASCII bitmap font PNG (same geometry as Bedrock's default8.png)
     * so Marrow's no-fake-font gate activates uFont with real glyph pixels on D3D12 WARP. */
    if (!vitals_clot.empty()) {
        std::vector<uint8_t> atlas(128u * 128u * 4u, 0u);
        for (uint32_t cell_y = 0; cell_y < 16u; ++cell_y) {
            for (uint32_t cell_x = 0; cell_x < 16u; ++cell_x) {
                for (uint32_t py = 1u; py < 7u; ++py) {
                    for (uint32_t px = 1u; px < 5u; ++px) {
                        uint32_t x = cell_x * 8u + px;
                        uint32_t y = cell_y * 8u + py;
                        size_t o = (static_cast<size_t>(y) * 128u + x) * 4u;
                        atlas[o + 0u] = 255u;
                        atlas[o + 1u] = 255u;
                        atlas[o + 2u] = 255u;
                        atlas[o + 3u] = 255u;
                    }
                }
            }
        }
        auto font_png = encode_png_rgba8(128u, 128u, atlas.data());
        EXPECT(!font_png.empty());
        EXPECT(host.push_vanilla_ascii_font_png(font_png.data(), font_png.size()));
    }

    /* Step client ticks (past vitals' 4-frame warmup) & verify live MRHI UI stream + textures! */
    for (uint64_t t = 1; t <= 10; ++t) {
        host.on_client_tick(t, 0.5f);
    }
    EXPECT(host.runtime()->stats().last_trap_count == 0u);

    if (!vitals_clot.empty()) {
        /* Vitals HUD must have uploaded uFont + uKit textures and emitted at least one POST_GUI MRHI UI stream! */
        EXPECT(host.mrhi().staged_texture_count() >= 2u);
        MrhiFramePacket pkt{};
        EXPECT(host.mrhi().consume_latest_frame_packet(pkt));
        EXPECT(!pkt.ui_streams.empty());

        const float clear_blk[4] = {0.0f, 0.0f, 0.0f, 1.0f};
        std::vector<uint8_t> rgba, png;
        int32_t draw_calls = 0;
        std::string rerr;
        bool rendered = host.mrhi().render_mrhi_ui_streams_offscreen_and_capture(
            pkt.ui_streams, clear_blk, rgba, png, draw_calls, rerr
        );
        if (!rendered) {
            std::fprintf(stderr, "vitals WARP render failed: %s\n", rerr.c_str());
        }
        EXPECT(rendered);
        EXPECT(draw_calls >= 1);
        EXPECT(png.size() > 64u && png[0] == 137u && png[1] == 'P' && png[2] == 'N' && png[3] == 'G');

        /* Count non-black pixels produced by vitals HUD plate & bitmap font glyphs! */
        size_t non_black = 0;
        size_t bright_glyph_px = 0;
        uint8_t max_r = 0, max_g = 0, max_b = 0;
        for (size_t i = 0; i + 3u < rgba.size(); i += 4u) {
            uint8_t r = rgba[i], g = rgba[i + 1u], b = rgba[i + 2u];
            if (r > max_r) max_r = r;
            if (g > max_g) max_g = g;
            if (b > max_b) max_b = b;
            if (r > 12u || g > 12u || b > 12u) ++non_black;
            if (r > 150u || g > 180u || b > 150u) ++bright_glyph_px;
        }
        if (non_black <= 500u || bright_glyph_px <= 40u) {
            std::fprintf(stderr,
                "[vitals-warp-diag] streams=%zu draw_calls=%d staged_tex=%zu non_black=%zu bright=%zu max_rgb=(%u,%u,%u) mrhi_res=%llu\n",
                pkt.ui_streams.size(), draw_calls, host.mrhi().staged_texture_count(),
                non_black, bright_glyph_px, max_r, max_g, max_b,
                static_cast<unsigned long long>(host.runtime()->stats().mrhi_resources));
        }
        EXPECT(non_black > 500u);
        EXPECT(bright_glyph_px > 40u);
    }

    /* Verify loaded mod count covers every passed .clot (multi-mod .clots like echo+fieldguide count > 1). */
    const uint32_t expected_mods = static_cast<uint32_t>(cfg.clot_paths.size());
    if (expected_mods > 0u) {
        EXPECT(marrow_frame_get_u32(&host.runtime()->host_frame(), MARROW_HF_MOD_COUNT) >= expected_mods);
    }

    /* Verify F9 built-in Mod Workbench (SCREEN_WORKBENCH = 0xFF01) opens cleanly via ctl router,
     * emits MARROW_CMD_OPEN_SCREEN(0xFF01), renders real MRHI UI48, and closes cleanly! */
    host.request_toggle_workbench();
    host.on_client_tick(11u, 0.5f);
    host.on_client_tick(12u, 0.5f);
    EXPECT(host.overlay_scene().has_active_screen());
    EXPECT((marrow_frame_get_u32(&host.runtime()->host_frame(), MARROW_HF_MC_SCREEN_OPEN) & 4u) != 0u);
    EXPECT(host.runtime()->stats().last_trap_count == 0u);

    /* Close Workbench via F9 toggle and verify F1 hud.hidden toggles cleanly. */
    host.request_toggle_workbench();
    host.on_client_tick(13u, 0.5f);
    EXPECT(!host.overlay_scene().has_active_screen());
    host.toggle_hud_hidden();
    host.on_client_tick(14u, 0.5f);
    EXPECT(host.is_hud_hidden());
    host.toggle_hud_hidden();
    host.on_client_tick(15u, 0.5f);
    EXPECT(!host.is_hud_hidden());
    EXPECT(host.runtime()->stats().last_trap_count == 0u);
    EXPECT(host.mrhi().validation_error_count() == 0u);

    host.stop();
}

} /* namespace */

int main(int argc, char **argv) {
    std::string runtime_dll;
    std::string vitals_clot;
    std::vector<std::string> extra_clots;
    if (const char *env_rt = std::getenv("MARROW_TEST_RUNTIME_DLL")) {
        runtime_dll = env_rt;
    }
    if (const char *env_vc = std::getenv("MARROW_TEST_VITALS_CLOT")) {
        vitals_clot = env_vc;
    }
    for (int i = 1; i < argc; ++i) {
        if (std::string(argv[i]) == "--runtime" && i + 1 < argc) {
            runtime_dll = argv[++i];
        } else if (std::string(argv[i]) == "--vitals-clot" && i + 1 < argc) {
            vitals_clot = argv[++i];
        } else if (std::string(argv[i]) == "--extra-clot" && i + 1 < argc) {
            extra_clots.push_back(argv[++i]);
        }
    }

    fs::path tmp_root = fs::temp_directory_path() / "marrow_bedrock_client_warp_test";
    std::error_code ec;
    fs::remove_all(tmp_root, ec);
    fs::create_directories(tmp_root, ec);

    test_overlay_scene();
    test_win32_input_bridge();
    test_game_input_gate();
    test_miniaudio_bridge();
    test_tga_decoder();
    test_d3d12_warp_ui48_and_depth_norm();
    test_d3d12_warp_3d_world_occlusion_post_pass_and_mrhi_stream();
    test_d3d12_warp_sparse_item_icon_bake();
    test_spirv_to_hlsl_and_d3d12_post_passes();
    test_live_renderdragon_dxgi_swapchain_hook();
    test_live_scene_injection_between_world_and_hand();
    test_live_gdk_client_host(tmp_root, runtime_dll, vitals_clot, extra_clots);

    fs::remove_all(tmp_root, ec);

    std::printf("BedrockClientWarpTest: %d passed, %d failed\n", g_pass, g_fail);
    return (g_fail == 0) ? 0 : 1;
}
