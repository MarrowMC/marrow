package com.marrow.bridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * Bootstrap-classloader bridge between patched Minecraft 26.4.1 / LWJGL SDL3 classes and the
 * Marrow host runtime.
 *
 * <p>Compiled with {@code --release 25} against {@code java.base} only so transformed classes can
 * invoke it across classloader and module boundaries without reflection.
 */
public final class MarrowBridge {
    private static final long MAX_LOGGED_ERRORS = 16L;
    private static final int RIGHT_EXCLUSION_MARGIN = 6;
    private static final int TOOLTIP_MIN_REMAINING_WIDTH = 5;
    private static final int TOAST_MIN_REMAINING_WIDTH = 164;

    /** Immutable snapshot of the active runtime's off-heap shared-memory addresses. */
    public record SharedAddresses(
        long frame,
        long clientEventRing,
        long serverEventRing,
        long clientCmdRing,
        long serverCmdRing,
        long diagRing,
        long packetArena
    ) {
        /** Zeroed address snapshot published when no runtime is attached. */
        public static final SharedAddresses EMPTY = new SharedAddresses(0L, 0L, 0L, 0L, 0L, 0L, 0L);
    }

    /** Optional observer notified when a bridge callback throws. */
    @FunctionalInterface
    public interface ErrorSink {
        void onHookError(String hook, Throwable error);
    }

    /** Active hook bitmask mirrored from off-heap {@code HostFrame} for fast render-path checks. */
    public static volatile long activeHooksMask;

    private static volatile SharedAddresses addresses = SharedAddresses.EMPTY;
    private static volatile UnaryOperator<Object[]> packSourceWrapper;
    private static volatile ErrorSink errorSink;
    private static volatile int rightExclusionX;
    private static volatile Throwable lastError;

    private static final AtomicLong ERROR_COUNT = new AtomicLong();
    private static final AtomicLong HOLDER_COMPONENTS_GENERATION = new AtomicLong();
    private static final AtomicReference<String> HEADLESS_CLIPBOARD = new AtomicReference<>("");

    private MarrowBridge() {}

    /** Returns the latest published off-heap address snapshot (never {@code null}). */
    public static SharedAddresses addresses() {
        return addresses;
    }

    /** Publishes an atomic snapshot of off-heap addresses (or {@link SharedAddresses#EMPTY} if {@code null}). */
    public static void publishAddresses(SharedAddresses snapshot) {
        addresses = Objects.requireNonNullElse(snapshot, SharedAddresses.EMPTY);
    }

    /** Resets published off-heap addresses to {@link SharedAddresses#EMPTY}. */
    public static void clearAddresses() {
        addresses = SharedAddresses.EMPTY;
    }

    /** Installs or clears the {@code PackRepository} source wrapper invoked by {@link #wrapPackSources}. */
    public static void setPackSourceWrapper(UnaryOperator<Object[]> wrapper) {
        packSourceWrapper = wrapper;
    }

    /** Clears the {@code PackRepository} source wrapper only if {@code expected} is still installed. */
    public static void clearPackSourceWrapperIf(UnaryOperator<Object[]> expected) {
        if (expected != null && packSourceWrapper == expected) {
            packSourceWrapper = null;
        }
    }

    /** Returns the currently installed {@code PackRepository} source wrapper, or {@code null}. */
    public static UnaryOperator<Object[]> packSourceWrapper() {
        return packSourceWrapper;
    }

    /**
     * Invoked from patched {@code PackRepository.<init>} to inject Marrow's virtual pack source.
     * Returns {@code sources} unchanged when no wrapper is installed or if the wrapper throws.
     */
    public static Object[] wrapPackSources(Object[] sources, int tag) {
        UnaryOperator<Object[]> wrapper = packSourceWrapper;
        if (wrapper == null) {
            return sources;
        }
        try {
            Object[] wrapped = wrapper.apply(sources);
            return wrapped != null ? wrapped : sources;
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("wrapPackSources", t);
            return sources;
        }
    }

    /** Installs or clears the hook-error observer. */
    public static void setErrorSink(ErrorSink sink) {
        errorSink = sink;
    }

    /** Clears the hook-error observer only if {@code expected} is still installed. */
    public static void clearErrorSinkIf(ErrorSink expected) {
        if (expected != null && errorSink == expected) {
            errorSink = null;
        }
    }

    /** Returns the currently installed hook-error observer, or {@code null}. */
    public static ErrorSink errorSink() {
        return errorSink;
    }

    /** Returns the cumulative number of bridge callback errors observed since startup or reset. */
    public static long errorCount() {
        return ERROR_COUNT.get();
    }

    /** Returns the most recent bridge callback error, or {@code null}. */
    public static Throwable lastError() {
        return lastError;
    }

    /** Clears recorded error count and last error for unit tests. */
    public static void resetErrorsForTest() {
        ERROR_COUNT.set(0L);
        lastError = null;
    }

    /** Advances the monotonic generation counter after any {@code Holder$Reference.bindComponents} call. */
    public static void onHolderComponentsBound() {
        HOLDER_COMPONENTS_GENERATION.incrementAndGet();
    }

    /** Returns the monotonic generation counter bumped by {@link #onHolderComponentsBound()}. */
    public static long holderComponentsGeneration() {
        return HOLDER_COMPONENTS_GENERATION.get();
    }

    /** Returns the right-anchored HUD exclusion edge in logical GUI pixels ({@code <= 0} disables). */
    public static int rightExclusionX() {
        return rightExclusionX;
    }

    /** Sets the right-anchored HUD exclusion edge in logical GUI pixels ({@code <= 0} disables). */
    public static void setRightExclusionX(int x) {
        rightExclusionX = x;
    }

    /**
     * Clamps {@code screenWidth} inside {@code DefaultTooltipPositioner}/{@code MenuTooltipPositioner}
     * so vanilla tooltips flip left of right-anchored overlays.
     */
    public static int clampTooltipScreenWidth(int screenWidth) {
        return clampRightEdge(screenWidth, TOOLTIP_MIN_REMAINING_WIDTH);
    }

    /**
     * Clamps {@code screenWidth} inside {@code ToastManager.extractRenderState} so vanilla
     * right-anchored toasts (default width {@code 160}) stay left of right-anchored overlays
     * when at least {@code 164} logical pixels remain (preserving a {@code 4px} left margin).
     */
    public static int clampToastRightX(int screenWidth) {
        return clampRightEdge(screenWidth, TOAST_MIN_REMAINING_WIDTH);
    }

    private static int clampRightEdge(int screenWidth, int minRemainingWidth) {
        int excl = rightExclusionX;
        if (excl <= 0) {
            return screenWidth;
        }
        int lim = excl - RIGHT_EXCLUSION_MARGIN;
        return (lim >= minRemainingWidth && lim < screenWidth) ? lim : screenWidth;
    }

    /** Stores UTF-16 text in the in-memory clipboard used during headless SDL3 runs. */
    public static boolean setHeadlessClipboardText(CharSequence text) {
        HEADLESS_CLIPBOARD.set(text == null ? "" : text.toString());
        return true;
    }

    /**
     * Stores a NUL-terminated UTF-8 {@link ByteBuffer} in the in-memory clipboard used during
     * headless SDL3 runs without modifying the caller's buffer position or limit.
     */
    public static boolean setHeadlessClipboardText(ByteBuffer utf8) {
        HEADLESS_CLIPBOARD.set(decodeUtf8CString(utf8));
        return true;
    }

    /** Returns the current in-memory headless clipboard text (never {@code null}). */
    public static String getHeadlessClipboardText() {
        return HEADLESS_CLIPBOARD.get();
    }

    /** Returns {@code true} when the in-memory headless clipboard contains non-empty text. */
    public static boolean hasHeadlessClipboardText() {
        return !HEADLESS_CLIPBOARD.get().isEmpty();
    }

    /** Clears the in-memory headless clipboard. */
    public static boolean clearHeadlessClipboardData() {
        HEADLESS_CLIPBOARD.set("");
        return true;
    }

    /**
     * Logs a message box in place of showing it in headless mode. Returns {@code false}, telling
     * the caller that no user answered it.
     */
    public static boolean suppressHeadlessMessageBox(CharSequence title, CharSequence message) {
        System.err.println("[Marrow] Suppressed message box in headless mode: " + title + ": " + message);
        return false;
    }

    /** {@link #suppressHeadlessMessageBox(CharSequence, CharSequence)} for SDL's NUL-terminated UTF-8. */
    public static boolean suppressHeadlessMessageBox(ByteBuffer title, ByteBuffer message) {
        return suppressHeadlessMessageBox(decodeUtf8CString(title), decodeUtf8CString(message));
    }

    /** Suppresses {@code SDLMisc.SDL_OpenURL(CharSequence)} in headless mode and logs the target. */
    public static boolean suppressHeadlessOpenUrl(CharSequence url) {
        System.err.println("[Marrow] Suppressed SDL_OpenURL in headless mode: " + (url == null ? "<null>" : url));
        return true;
    }

    /** Suppresses {@code SDLMisc.SDL_OpenURL(ByteBuffer)} in headless mode and logs the target. */
    public static boolean suppressHeadlessOpenUrl(ByteBuffer utf8) {
        System.err.println("[Marrow] Suppressed SDL_OpenURL in headless mode: " + decodeUtf8CString(utf8));
        return true;
    }

    private static String decodeUtf8CString(ByteBuffer utf8) {
        if (utf8 == null) {
            return "";
        }
        ByteBuffer dup = utf8.duplicate();
        byte[] bytes = new byte[dup.remaining()];
        dup.get(bytes);
        int len = 0;
        while (len < bytes.length && bytes[len] != 0) {
            len++;
        }
        return new String(bytes, 0, len, StandardCharsets.UTF_8);
    }

    private static void reportErrorAndRethrowFatal(String hook, Throwable t) {
        lastError = t;
        long count = ERROR_COUNT.incrementAndGet();
        ErrorSink sink = errorSink;
        if (sink != null) {
            try {
                sink.onHookError(hook, t);
            } catch (Throwable sinkErr) {
                System.err.println("[Marrow] errorSink failed in " + hook + ": " + sinkErr);
            }
        }
        if (count <= MAX_LOGGED_ERRORS) {
            System.err.println("[Marrow] hook error in " + hook + " (#" + count + "): " + t);
        } else if (count == MAX_LOGGED_ERRORS + 1L) {
            System.err.println("[Marrow] further hook errors suppressed on stderr (see errorCount/errorSink)");
        }
        if (t instanceof VirtualMachineError err) {
            throw err;
        }
    }
}
