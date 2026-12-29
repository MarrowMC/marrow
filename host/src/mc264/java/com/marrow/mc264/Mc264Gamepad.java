package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import java.nio.IntBuffer;
import net.minecraft.client.Minecraft;
import org.lwjgl.sdl.SDLGamepad;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLStdinc;

/**
 * Client-only SDL3 gamepad reader backing {@code Input.gamepad_state}
 * ({@link DebugScreenCodec#SYNC_OP_GAMEPAD_STATE_GET}).
 *
 * <p>Uses direct LWJGL {@code 3.4.3-mojang} {@code SDLInit}/{@code SDLGamepad}/{@code SDLStdinc}
 * bindings with zero reflection. Never loaded on a dedicated server; listed in
 * {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
final class Mc264Gamepad {
    private static final int MAX_SLOTS = DebugScreenCodec.GAMEPAD_MAX_SLOTS;
    private static final int[] OPEN_IDS = new int[MAX_SLOTS];
    private static final long[] OPEN_HANDLES = new long[MAX_SLOTS];
    private static boolean initAttempted;
    private static boolean initReady;

    private Mc264Gamepad() {}

    /**
     * Handles {@link DebugScreenCodec#SYNC_OP_GAMEPAD_STATE_GET} ({@code slot:u32 -> 32 B}).
     * Returns a neutral disconnected snapshot on disconnect, focus loss, headless runs,
     * dedicated servers, or off-client-thread calls, and {@code -1} on malformed framing.
     */
    static int handleSyncGet(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DebugScreenCodec.GAMEPAD_STATE_REQ_BYTES || in.length < inLen) {
            return -1;
        }
        if (out == null || outCap < DebugScreenCodec.GAMEPAD_STATE_WIRE_BYTES
                || out.length < DebugScreenCodec.GAMEPAD_STATE_WIRE_BYTES) {
            return -1;
        }
        int slot = (in[0] & 0xFF)
            | ((in[1] & 0xFF) << 8)
            | ((in[2] & 0xFF) << 16)
            | ((in[3] & 0xFF) << 24);
        if (slot < 0 || slot >= MAX_SLOTS) {
            return -1;
        }
        if (ad == null || ad.hostRuntime() == null
                || ad.hostRuntime().isDedicatedServer()
                || ad.hostRuntime().isHeadless()
                || mc == null || !mc.isSameThread()) {
            return DebugScreenCodec.encodeGamepadDisconnected(out, outCap);
        }
        if (!ad.sampleWindowFocused(mc)) {
            return DebugScreenCodec.encodeGamepadDisconnected(out, outCap);
        }
        if (!ensureInit()) {
            return DebugScreenCodec.encodeGamepadDisconnected(out, outCap);
        }
        try {
            SDLGamepad.SDL_UpdateGamepads();
            if (!SDLGamepad.SDL_HasGamepad()) {
                closeAll();
                return DebugScreenCodec.encodeGamepadDisconnected(out, outCap);
            }
            int instanceId;
            IntBuffer ids = SDLGamepad.SDL_GetGamepads();
            try {
                if (ids == null || slot >= ids.remaining()) {
                    closeSlot(slot);
                    return DebugScreenCodec.encodeGamepadDisconnected(out, outCap);
                }
                instanceId = ids.get(ids.position() + slot);
            } finally {
                if (ids != null) {
                    SDLStdinc.SDL_free(ids);
                }
            }
            if (instanceId == 0) {
                closeSlot(slot);
                return DebugScreenCodec.encodeGamepadDisconnected(out, outCap);
            }
            long handle = OPEN_HANDLES[slot];
            if (handle == 0L || OPEN_IDS[slot] != instanceId || !SDLGamepad.SDL_GamepadConnected(handle)) {
                closeSlot(slot);
                handle = SDLGamepad.SDL_OpenGamepad(instanceId);
                if (handle == 0L || !SDLGamepad.SDL_GamepadConnected(handle)) {
                    if (handle != 0L) {
                        SDLGamepad.SDL_CloseGamepad(handle);
                    }
                    return DebugScreenCodec.encodeGamepadDisconnected(out, outCap);
                }
                OPEN_IDS[slot] = instanceId;
                OPEN_HANDLES[slot] = handle;
            }
            float lx = DebugScreenCodec.normalizeGamepadStick(
                SDLGamepad.SDL_GetGamepadAxis(handle, SDLGamepad.SDL_GAMEPAD_AXIS_LEFTX));
            float ly = DebugScreenCodec.normalizeGamepadStick(
                SDLGamepad.SDL_GetGamepadAxis(handle, SDLGamepad.SDL_GAMEPAD_AXIS_LEFTY));
            float rx = DebugScreenCodec.normalizeGamepadStick(
                SDLGamepad.SDL_GetGamepadAxis(handle, SDLGamepad.SDL_GAMEPAD_AXIS_RIGHTX));
            float ry = DebugScreenCodec.normalizeGamepadStick(
                SDLGamepad.SDL_GetGamepadAxis(handle, SDLGamepad.SDL_GAMEPAD_AXIS_RIGHTY));
            float lt = DebugScreenCodec.normalizeGamepadTrigger(
                SDLGamepad.SDL_GetGamepadAxis(handle, SDLGamepad.SDL_GAMEPAD_AXIS_LEFT_TRIGGER));
            float rt = DebugScreenCodec.normalizeGamepadTrigger(
                SDLGamepad.SDL_GetGamepadAxis(handle, SDLGamepad.SDL_GAMEPAD_AXIS_RIGHT_TRIGGER));
            int buttons = 0;
            for (int b = 0; b < DebugScreenCodec.GAMEPAD_BUTTON_COUNT; b++) {
                if (SDLGamepad.SDL_GetGamepadButton(handle, b)) {
                    buttons |= (1 << b);
                }
            }
            return DebugScreenCodec.encodeGamepadState(out, outCap, true, buttons, lx, ly, rx, ry, lt, rt);
        } catch (Throwable t) {
            closeSlot(slot);
            return DebugScreenCodec.encodeGamepadDisconnected(out, outCap);
        }
    }

    /** Closes any cached SDL3 gamepad handles (called on client adapter uninstall). */
    static void reset() {
        closeAll();
        initAttempted = false;
        initReady = false;
    }

    private static boolean ensureInit() {
        if (initAttempted) {
            return initReady;
        }
        initAttempted = true;
        try {
            if ((SDLInit.SDL_WasInit(SDLInit.SDL_INIT_GAMEPAD) & SDLInit.SDL_INIT_GAMEPAD) != 0) {
                initReady = true;
            } else {
                initReady = SDLInit.SDL_InitSubSystem(SDLInit.SDL_INIT_GAMEPAD);
            }
        } catch (Throwable t) {
            initReady = false;
        }
        return initReady;
    }

    private static void closeSlot(int slot) {
        long handle = OPEN_HANDLES[slot];
        OPEN_HANDLES[slot] = 0L;
        OPEN_IDS[slot] = 0;
        if (handle != 0L) {
            try {
                SDLGamepad.SDL_CloseGamepad(handle);
            } catch (Throwable ignored) {
                // Best-effort close during disconnect or shutdown.
            }
        }
    }

    private static void closeAll() {
        for (int i = 0; i < MAX_SLOTS; i++) {
            closeSlot(i);
        }
    }
}
