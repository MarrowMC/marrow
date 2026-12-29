package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.OffHeapRegion;
import java.util.Objects;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.phys.Vec3;

/**
 * Opt-in, bounded, frame-indexed client loading and camera transition trace for the authenticated
 * local agent driver ({@code /trace/client*}).
 *
 * <p>Disabled by default with a single {@code volatile boolean} fast path. Samples are taken at
 * {@code Mc264Adapter.onFrameEnd()} after post-GUI rendering and only append to the fixed ring when
 * the observed UI/loading/readiness/camera-override state tuple changes (plus the initial baseline
 * frame). JSON is never built per steady frame; snapshots are encoded only on transitions, control
 * changes, or at client-tick cadence when observed frame counters advance.
 */
final class Mc264ClientTrace {

    /** Maximum transition entries retained in the bounded ring (keeps JSON well under 64 KiB). */
    static final int MAX_TRANSITIONS = 128;
    /** Maximum length of a recorded screen or overlay class name. */
    static final int MAX_CLASS_LEN = 160;

    static final String LOADING_NONE = "none";
    static final String LOADING_DRAWN = "drawn";
    static final String LOADING_SUPPRESSED = "suppressed";

    private static volatile boolean armed;

    private static long gen;
    private static boolean hasObserved;
    private static long firstFrame;
    private static long lastFrame;
    private static long framesObserved;
    private static long lostIntervals;
    private static long lostFrames;
    private static long nextSeq = 1L;
    private static long lastEvictedSeq;

    private static String prevScreen;
    private static String prevOverlay;
    private static String prevLoadingLayer = LOADING_NONE;
    private static boolean prevScreenSuppressed;
    private static boolean prevReady;
    private static boolean prevClientLoaded;
    private static boolean prevCameraOverride;

    private static Transition[] ring;
    private static int head;
    private static int count;

    private static boolean dirty;
    private static boolean countersDirty;

    private Mc264ClientTrace() {}

    record Transition(
        long seq,
        long frame,
        long tick,
        String screenClass,
        String overlayClass,
        String loadingLayer,
        boolean screenSuppressed,
        boolean ready,
        boolean clientLoaded,
        boolean cameraOverrideActive,
        double camX,
        double camY,
        double camZ,
        float camYaw,
        float camPitch
    ) {}

    /** Fast-path guard for hot render hooks (single volatile read). */
    static boolean isArmed() {
        return armed;
    }

    static synchronized int transitionCount() {
        return count;
    }

    /** Applies one control command claimed from {@link HostCoreRuntime#QUERY_AGENT_CLIENT_TRACE}. */
    static void applyControl(HostCoreRuntime.ClientTraceControl ctl) {
        if (ctl == null) {
            return;
        }
        switch (ctl.op()) {
            case HostCoreRuntime.CLIENT_TRACE_OP_ARM -> arm(ctl.gen());
            case HostCoreRuntime.CLIENT_TRACE_OP_STOP -> stop(ctl.gen());
            case HostCoreRuntime.CLIENT_TRACE_OP_CLEAR -> clear(ctl.gen());
            default -> { }
        }
    }

    /** Arms (or rearms) the client transition trace, clearing prior entries. */
    static synchronized void arm(long newGen) {
        if (ring == null) {
            ring = new Transition[MAX_TRANSITIONS];
        } else {
            java.util.Arrays.fill(ring, null);
        }
        gen = newGen;
        head = 0;
        count = 0;
        hasObserved = false;
        firstFrame = 0L;
        lastFrame = 0L;
        framesObserved = 0L;
        lostIntervals = 0L;
        lostFrames = 0L;
        nextSeq = 1L;
        lastEvictedSeq = 0L;
        prevScreen = null;
        prevOverlay = null;
        prevLoadingLayer = LOADING_NONE;
        prevScreenSuppressed = false;
        prevReady = false;
        prevClientLoaded = false;
        prevCameraOverride = false;
        armed = true;
        dirty = true;
        countersDirty = false;
    }

    /** Stops recording while preserving the retained transition window and flushing final counts. */
    static synchronized void stop(long newGen) {
        gen = newGen;
        armed = false;
        dirty = true;
        countersDirty = false;
    }

    /** Disarms and clears all retained transitions and counters. */
    static synchronized void clear(long newGen) {
        gen = newGen;
        armed = false;
        if (ring != null) {
            java.util.Arrays.fill(ring, null);
        }
        head = 0;
        count = 0;
        hasObserved = false;
        firstFrame = 0L;
        lastFrame = 0L;
        framesObserved = 0L;
        lostIntervals = 0L;
        lostFrames = 0L;
        nextSeq = 1L;
        lastEvictedSeq = 0L;
        prevScreen = null;
        prevOverlay = null;
        prevLoadingLayer = LOADING_NONE;
        prevScreenSuppressed = false;
        prevReady = false;
        prevClientLoaded = false;
        prevCameraOverride = false;
        dirty = true;
        countersDirty = false;
    }

    /** Resets all state without marking dirty (used on adapter teardown and tests). */
    static synchronized void reset() {
        clear(0L);
        dirty = false;
    }

    /** Computes the loading-layer draw disposition from overlay/screen presence and suppression flags. */
    static String classifyLoadingLayer(
        boolean hasLoadingOverlay,
        boolean overlaySuppressed,
        boolean hasLoadingScreen,
        boolean screenSuppressed
    ) {
        if (hasLoadingOverlay) {
            return overlaySuppressed ? LOADING_SUPPRESSED : LOADING_DRAWN;
        }
        if (hasLoadingScreen) {
            return screenSuppressed ? LOADING_SUPPRESSED : LOADING_DRAWN;
        }
        return LOADING_NONE;
    }

    private static String clampClassName(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return name.length() <= MAX_CLASS_LEN ? name : name.substring(0, MAX_CLASS_LEN);
    }

    /**
     * Records one frame-end observation while armed. Returns {@code true} when a new transition
     * entry (including the initial baseline) was appended.
     */
    static synchronized boolean recordFrameSample(
        long frame,
        long tick,
        String screenClass,
        String overlayClass,
        String loadingLayer,
        boolean screenSuppressed,
        boolean ready,
        boolean clientLoaded,
        boolean cameraOverrideActive,
        double camX,
        double camY,
        double camZ,
        float camYaw,
        float camPitch
    ) {
        if (!armed || ring == null) {
            return false;
        }
        String sc = clampClassName(screenClass);
        String oc = clampClassName(overlayClass);
        String ll = (LOADING_DRAWN.equals(loadingLayer) || LOADING_SUPPRESSED.equals(loadingLayer))
            ? loadingLayer : LOADING_NONE;

        boolean isFirst = !hasObserved;
        if (isFirst) {
            hasObserved = true;
            firstFrame = frame;
            lastFrame = frame;
            framesObserved = 1L;
        } else {
            if (Long.compareUnsigned(frame, lastFrame) <= 0) {
                return false;
            }
            long delta = frame - lastFrame;
            if (delta > 1L) {
                lostIntervals++;
                lostFrames += (delta - 1L);
            }
            lastFrame = frame;
            framesObserved++;
        }

        boolean changed = isFirst
            || !Objects.equals(sc, prevScreen)
            || !Objects.equals(oc, prevOverlay)
            || !ll.equals(prevLoadingLayer)
            || screenSuppressed != prevScreenSuppressed
            || ready != prevReady
            || clientLoaded != prevClientLoaded
            || cameraOverrideActive != prevCameraOverride;
        if (!changed) {
            countersDirty = true;
            return false;
        }

        prevScreen = sc;
        prevOverlay = oc;
        prevLoadingLayer = ll;
        prevScreenSuppressed = screenSuppressed;
        prevReady = ready;
        prevClientLoaded = clientLoaded;
        prevCameraOverride = cameraOverrideActive;

        Transition entry = new Transition(
            nextSeq++,
            frame,
            tick,
            sc,
            oc,
            ll,
            screenSuppressed,
            ready,
            clientLoaded,
            cameraOverrideActive,
            Double.isFinite(camX) ? camX : 0.0,
            Double.isFinite(camY) ? camY : 0.0,
            Double.isFinite(camZ) ? camZ : 0.0,
            Float.isFinite(camYaw) ? camYaw : 0.0f,
            Float.isFinite(camPitch) ? camPitch : 0.0f
        );
        if (count < MAX_TRANSITIONS) {
            ring[(head + count) % MAX_TRANSITIONS] = entry;
            count++;
        } else {
            Transition evicted = ring[head];
            if (evicted != null) {
                lastEvictedSeq = evicted.seq();
            }
            ring[head] = entry;
            head = (head + 1) % MAX_TRANSITIONS;
        }
        dirty = true;
        countersDirty = false;
        return true;
    }

    /** Called at {@code Mc264Adapter.onFrameEnd()} after post-GUI rendering (agent-enabled clients only). */
    static void onFrameEnd(Minecraft mc, HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isAgentEnabled() || !runtime.isInitialized()) {
            return;
        }
        HostCoreRuntime.ClientTraceControl ctl = runtime.pollAgentClientTrace();
        if (ctl != null) {
            applyControl(ctl);
        }
        if (armed && mc != null) {
            OffHeapRegion hf = runtime.hostFrame();
            long frame = (hf != null && hf.address() != 0L) ? hf.getLong(HostAbi.HF_FRAME_INDEX) : 0L;
            long tick = mc.level != null ? mc.level.getGameTime() : 0L;
            Screen screen = mc.gui != null ? mc.gui.screen() : null;
            Overlay overlay = mc.gui != null ? mc.gui.overlay() : null;
            boolean hasLoadingOverlay = overlay instanceof LoadingOverlay;
            boolean overlaySuppressed = hasLoadingOverlay && Mc264HudPhases.shouldSuppressOverlay();
            boolean hasLoadingScreen = screen instanceof LevelLoadingScreen;
            boolean screenOnlySuppressed = screen != null && Mc264HudPhases.shouldSuppressScreen(screen);
            boolean suppressed = overlay != null ? overlaySuppressed : screenOnlySuppressed;
            String loadingLayer = classifyLoadingLayer(hasLoadingOverlay, overlaySuppressed, hasLoadingScreen, screenOnlySuppressed);
            ClientPacketListener conn = mc.getConnection();
            boolean clientLoaded = conn != null && conn.hasClientLoaded();
            boolean hasSp = mc.hasSingleplayerServer();
            boolean serverReady = !hasSp || Mc264ServerState.isPrimaryPlayerReadyForInput();
            boolean ready = Mc264AgentDriver.isClientWorldReady(
                mc.level != null,
                mc.player != null,
                mc.gui != null,
                overlay != null,
                mc.isGameLoadFinished(),
                clientLoaded,
                hasSp,
                serverReady
            );
            boolean camOverride = Mc264DetachedCamera.isActive();
            double cx = 0.0;
            double cy = 0.0;
            double cz = 0.0;
            float yaw = 0.0f;
            float pitch = 0.0f;
            if (mc.gameRenderer != null) {
                Camera cam = mc.gameRenderer.mainCamera();
                if (cam != null && cam.isInitialized()) {
                    Vec3 pos = cam.position();
                    cx = pos.x;
                    cy = pos.y;
                    cz = pos.z;
                    yaw = cam.yRot();
                    pitch = cam.xRot();
                }
            }
            recordFrameSample(
                frame, tick,
                screen != null ? screen.getClass().getName() : null,
                overlay != null ? overlay.getClass().getName() : null,
                loadingLayer, suppressed, ready, clientLoaded, camOverride,
                cx, cy, cz, yaw, pitch
            );
        }
        flushIfNeeded(runtime, false);
    }

    /** Called at client-tick cadence to flush updated frame-count metadata without per-frame JSON work. */
    static void onClientTick(HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isAgentEnabled() || !runtime.isInitialized()) {
            return;
        }
        HostCoreRuntime.ClientTraceControl ctl = runtime.pollAgentClientTrace();
        if (ctl != null) {
            applyControl(ctl);
        }
        flushIfNeeded(runtime, true);
    }

    private static void flushIfNeeded(HostCoreRuntime runtime, boolean includeCounters) {
        String json;
        synchronized (Mc264ClientTrace.class) {
            if (!dirty && !(includeCounters && countersDirty)) {
                return;
            }
            json = encodeSnapshotJson();
        }
        if (runtime.publishClientTraceJson(json)) {
            synchronized (Mc264ClientTrace.class) {
                dirty = false;
                countersDirty = false;
            }
        }
    }

    /** Encodes the current snapshot as JSON for {@link HostCoreRuntime#CFG_AGENT_CLIENT_TRACE_JSON}. */
    static synchronized String encodeSnapshotJson() {
        StringBuilder sb = new StringBuilder(256 + count * 220);
        sb.append("{\"gen\":").append(Long.toUnsignedString(gen));
        sb.append(",\"armed\":").append(armed);
        sb.append(",\"first_frame\":");
        if (hasObserved) {
            sb.append(Long.toUnsignedString(firstFrame));
        } else {
            sb.append("null");
        }
        sb.append(",\"last_frame\":");
        if (hasObserved) {
            sb.append(Long.toUnsignedString(lastFrame));
        } else {
            sb.append("null");
        }
        sb.append(",\"frames_observed\":").append(Long.toUnsignedString(framesObserved));
        sb.append(",\"lost_intervals\":").append(Long.toUnsignedString(lostIntervals));
        sb.append(",\"lost_frames\":").append(Long.toUnsignedString(lostFrames));
        sb.append(",\"next_seq\":").append(Long.toUnsignedString(nextSeq));
        sb.append(",\"last_evicted_seq\":").append(Long.toUnsignedString(lastEvictedSeq));
        sb.append(",\"transitions\":[");
        for (int i = 0; i < count; i++) {
            Transition t = ring[(head + i) % MAX_TRANSITIONS];
            if (t == null) {
                continue;
            }
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"seq\":").append(Long.toUnsignedString(t.seq()));
            sb.append(",\"frame\":").append(Long.toUnsignedString(t.frame()));
            sb.append(",\"tick\":").append(t.tick());
            sb.append(",\"screen_class\":");
            if (t.screenClass() != null) {
                HostCoreRuntime.appendJsonString(sb, t.screenClass());
            } else {
                sb.append("null");
            }
            sb.append(",\"overlay_class\":");
            if (t.overlayClass() != null) {
                HostCoreRuntime.appendJsonString(sb, t.overlayClass());
            } else {
                sb.append("null");
            }
            sb.append(",\"loading_layer\":\"").append(t.loadingLayer()).append('"');
            sb.append(",\"screen_suppressed\":").append(t.screenSuppressed());
            sb.append(",\"ready\":").append(t.ready());
            sb.append(",\"client_loaded\":").append(t.clientLoaded());
            sb.append(",\"camera_override_active\":").append(t.cameraOverrideActive());
            sb.append(",\"camera_pos\":[");
            Mc264ServerState.appendFinite(sb, t.camX());
            sb.append(',');
            Mc264ServerState.appendFinite(sb, t.camY());
            sb.append(',');
            Mc264ServerState.appendFinite(sb, t.camZ());
            sb.append("],\"camera_angles\":[");
            Mc264ServerState.appendFinite(sb, t.camYaw());
            sb.append(',');
            Mc264ServerState.appendFinite(sb, t.camPitch());
            sb.append("]}");
        }
        sb.append("]}");
        return sb.toString();
    }
}
