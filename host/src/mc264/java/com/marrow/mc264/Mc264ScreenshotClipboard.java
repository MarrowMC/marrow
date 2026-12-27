package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudPhaseCodec;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import net.minecraft.client.Minecraft;

/**
 * Client-only session screenshot ring and off-render-thread OS image clipboard bridge for
 * {@code .ScreenshotSaved} ({@link HostCoreRuntime#EXT_HOOK_ID_SCREENSHOT_SAVED}) and
 * {@code Ui.clipboard_set_screenshot} ({@link DebugScreenCodec#SYNC_OP_CLIPBOARD_SET_SCREENSHOT}).
 *
 * <p>Security and privacy invariants:
 * <ul>
 *   <li>Mods never receive raw pixels or PNG bytes and cannot place arbitrary images on the clipboard;
 *       only a host-assigned session {@code id} from the last {@value #MAX_ENTRIES} saved screenshots
 *       (bounded to {@value #MAX_TOTAL_BYTES} bytes total) can be copied.</li>
 *   <li>Zero RAM is retained when no local mod subscribes to {@code .ScreenshotSaved}.</li>
 *   <li>Events carry the sanitized file basename only (never a directory path).</li>
 *   <li>Headless runs ({@code -Dmarrow.headless=true} or {@code HostCoreRuntime.isHeadless()}) always
 *       return {@code false} without touching the OS clipboard.</li>
 *   <li>Zero {@code java.awt.Toolkit} (avoids macOS AppKit/SDL deadlocks), zero shell invocation,
 *       zero reflection, and zero OpenGL.</li>
 * </ul>
 */
public final class Mc264ScreenshotClipboard {
    /** Maximum number of recent saved screenshots retained per session. */
    static final int MAX_ENTRIES = 2;
    /** Maximum combined retained PNG bytes across the ring ({@code 64 MiB}). */
    static final int MAX_TOTAL_BYTES = 64 * 1024 * 1024;
    /** Maximum decoded raw BGRA pixel bytes for Windows {@code CF_DIBV5} ({@code 128 MiB}, covers 8K). */
    static final long MAX_DIB_PIXEL_BYTES = 128L * 1024L * 1024L;
    /** Maximum accepted {@code Ui.clipboard_set_screenshot} requests per sliding 1-second window. */
    static final int RATE_LIMIT_MAX = 4;
    /** Sliding rate-limit window in nanoseconds (1 second). */
    static final long RATE_LIMIT_WINDOW_NS = 1_000_000_000L;
    /** Bounded queue depth for the single background clipboard worker thread. */
    static final int QUEUE_CAP = 4;
    /** Subprocess timeout for macOS {@code osascript} and Linux {@code wl-copy}/{@code xclip}. */
    static final long SUBPROCESS_TIMEOUT_MS = 10_000L;

    /** Exact byte size of a Win32 {@code BITMAPV5HEADER}. */
    static final int BITMAPV5HEADER_BYTES = 124;
    /** Win32 {@code CF_DIBV5} clipboard format ID. */
    static final int CF_DIBV5 = 17;
    /** Win32 {@code BI_BITFIELDS} compression constant. */
    static final int BI_BITFIELDS = 3;
    /** Win32 {@code LCS_sRGB} logical color space ({@code 'sRGB'}). */
    static final int LCS_SRGB = 0x7352_4742;
    /** Win32 {@code LCS_GM_IMAGES} perceptual gamut-mapping intent. */
    static final int LCS_GM_IMAGES = 4;
    /** Win32 {@code GMEM_MOVEABLE} flag for {@code GlobalAlloc}. */
    private static final int GMEM_MOVEABLE = 0x0002;
    private static final int OPEN_CLIPBOARD_RETRIES = 10;
    private static final long OPEN_CLIPBOARD_RETRY_MS = 15L;
    private static final int DEFAULT_PELS_PER_METER = 2835;

    private static final byte[] PNG_SIG = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private static final String MACOS_OSASCRIPT_PATH = "/usr/bin/osascript";
    private static final String[] MACOS_SCRIPT_LINES = {
        "use framework \"AppKit\"",
        "use framework \"Foundation\"",
        "on run argv",
        "  set p to item 1 of argv",
        "  set d to current application's NSData's dataWithContentsOfFile:p",
        "  if d is missing value then error number 1",
        "  set pb to current application's NSPasteboard's generalPasteboard()",
        "  pb's clearContents()",
        "  set ok to pb's setData:d forType:\"public.png\"",
        "  if not (ok as boolean) then error number 2",
        "end run"
    };

    /** Retained screenshot PNG entry (immutable; never exposed to mods). */
    record Entry(int id, int width, int height, String basename, byte[] png) {}

    /** Platform image clipboard backend (injectable in unit tests so the real OS clipboard is untouched). */
    interface ClipboardSink {
        boolean isAvailable();
        boolean write(Entry entry);
    }

    private record CopyJob(long gen, Entry entry, ClipboardSink sink, HostCoreRuntime runtime) {}

    private static final Object LOCK = new Object();
    private static final ArrayDeque<Entry> RING = new ArrayDeque<>(MAX_ENTRIES);
    private static final long[] RATE_TIMESTAMPS = new long[RATE_LIMIT_MAX];
    private static int rateCount;
    private static int rateHead;
    private static int nextId = 1;
    private static long totalBytes;
    private static long sessionGen;
    private static final ArrayBlockingQueue<CopyJob> QUEUE = new ArrayBlockingQueue<>(QUEUE_CAP);
    private static Thread worker;

    private static final ClipboardSink PLATFORM_SINK = new PlatformSink();

    private Mc264ScreenshotClipboard() {}

    /**
     * {@code REDIRECT_INVOKE} on {@code NativeImage.writeToFile(File)} inside
     * {@code Screenshot.lambda$grab$3} (runs on {@code Util.ioPool()}).
     * Always writes the file first and lets {@link IOException} propagate to vanilla's handler;
     * after a successful write, retains the PNG only when a local mod subscribes to
     * {@code .ScreenshotSaved} and hops back to the client render thread via {@code mc.execute}.
     */
    public static void onWriteScreenshot(NativeImage image, File file) throws IOException {
        image.writeToFile(file);
        try {
            afterWriteScreenshot(image, file);
        } catch (Throwable t) {
            warn("SCREENSHOT_HOOK_FAIL", "Failed recording saved screenshot: " + t.getClass().getSimpleName());
        }
    }

    private static void afterWriteScreenshot(NativeImage image, File file) {
        if (image == null || file == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.hostRuntime() : null;
        if (rt == null || rt.isDedicatedServer()
            || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_SCREENSHOT_SAVED)) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null) {
            return;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        String basename = HostCoreRuntime.sanitizeScreenshotBasename(file.getName());
        byte[] png = readBoundedPng(file.toPath(), MAX_TOTAL_BYTES);
        if (png == null) {
            rt.diagnostics().warn("SCREENSHOT_SKIPPED",
                "Skipped retaining screenshot for clipboard (missing, invalid PNG, or > 64 MiB)");
            return;
        }
        final Entry entry;
        final long gen;
        synchronized (LOCK) {
            entry = retainLocked(width, height, basename, png, MAX_TOTAL_BYTES);
            gen = sessionGen;
        }
        if (entry == null) {
            return;
        }
        mc.execute(() -> {
            if (Mc264Adapter.activeAdapter() != ad || currentGen() != gen) {
                return;
            }
            rt.dispatchScreenshotSaved(entry.id(), entry.width(), entry.height(), entry.basename());
        });
    }

    /** Handles {@link DebugScreenCodec#SYNC_OP_CLIPBOARD_SET_SCREENSHOT} ({@code 4 B id -> 1 B bool}). */
    static int handleSyncCall(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DebugScreenCodec.CLIPBOARD_SET_SCREENSHOT_REQ_BYTES
            || out == null || outCap < DebugScreenCodec.CLIPBOARD_SET_SCREENSHOT_RESP_BYTES) {
            return -1;
        }
        if (ad == null || ad.hostRuntime() == null || ad.hostRuntime().isDedicatedServer()
            || Mc264Adapter.activeAdapter() != ad || mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        int id = HostCallCodec.getLe32(in, 0);
        boolean ok = requestCopy(id, Mc264ScreenHooks.isHeadless(rt), System.nanoTime(), PLATFORM_SINK, rt, true);
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /** Clears all retained screenshots, pending copy jobs, and rate-limit state (client close / uninstall). */
    static void reset() {
        synchronized (LOCK) {
            sessionGen++;
            RING.clear();
            totalBytes = 0L;
            rateCount = 0;
            rateHead = 0;
            QUEUE.clear();
        }
    }

    /** Test-only helper: retains a PNG byte array with a configurable total-byte cap. */
    static Entry retainForTest(int width, int height, String rawName, byte[] png, int maxTotalBytes) {
        if (width <= 0 || height <= 0 || !hasPngSignature(png)) {
            return null;
        }
        String basename = HostCoreRuntime.sanitizeScreenshotBasename(rawName);
        synchronized (LOCK) {
            return retainLocked(width, height, basename, png, maxTotalBytes);
        }
    }

    /** Test-only helper: resets state including the session ID counter back to {@code 1}. */
    static void resetForTest() {
        synchronized (LOCK) {
            sessionGen++;
            RING.clear();
            totalBytes = 0L;
            rateCount = 0;
            rateHead = 0;
            nextId = 1;
            QUEUE.clear();
        }
    }

    static int retainedCount() {
        synchronized (LOCK) {
            return RING.size();
        }
    }

    static long retainedBytes() {
        synchronized (LOCK) {
            return totalBytes;
        }
    }

    static Entry lookup(int id) {
        if (id == 0) {
            return null;
        }
        synchronized (LOCK) {
            for (Entry e : RING) {
                if (e.id() == id) {
                    return e;
                }
            }
            return null;
        }
    }

    /**
     * Validates gates (headless, ID retention, backend availability, 4/sec rate limit) and either
     * queues the copy on the single bounded daemon worker ({@code async == true}) or runs
     * {@code sink.write} inline (for deterministic unit tests).
     */
    static boolean requestCopy(
        int id,
        boolean headless,
        long nowNs,
        ClipboardSink sink,
        HostCoreRuntime rt,
        boolean async
    ) {
        if (headless || id == 0 || sink == null) {
            return false;
        }
        final Entry entry;
        final long gen;
        synchronized (LOCK) {
            entry = lookupLocked(id);
            if (entry == null) {
                return false;
            }
            gen = sessionGen;
        }
        if (!sink.isAvailable()) {
            return false;
        }
        synchronized (LOCK) {
            if (sessionGen != gen || lookupLocked(id) == null) {
                return false;
            }
            if (!tryAcquireRateLocked(nowNs)) {
                return false;
            }
            if (async) {
                if (!QUEUE.offer(new CopyJob(gen, entry, sink, rt))) {
                    return false;
                }
                ensureWorkerLocked();
                return true;
            }
        }
        return sink.write(entry);
    }

    private static Entry retainLocked(int width, int height, String basename, byte[] png, int maxTotalBytes) {
        if (png == null || png.length == 0 || png.length > maxTotalBytes) {
            return null;
        }
        while (RING.size() >= MAX_ENTRIES || totalBytes + png.length > maxTotalBytes) {
            Entry evicted = RING.pollFirst();
            if (evicted == null) {
                break;
            }
            totalBytes -= evicted.png().length;
        }
        int id = nextId;
        if (id == 0) {
            id = 1;
        }
        nextId = (id == -1) ? 1 : (id + 1);
        Entry entry = new Entry(id, width, height, basename, png);
        RING.addLast(entry);
        totalBytes += png.length;
        return entry;
    }

    private static Entry lookupLocked(int id) {
        for (Entry e : RING) {
            if (e.id() == id) {
                return e;
            }
        }
        return null;
    }

    private static boolean tryAcquireRateLocked(long nowNs) {
        while (rateCount > 0) {
            long oldest = RATE_TIMESTAMPS[rateHead];
            if (nowNs - oldest >= RATE_LIMIT_WINDOW_NS) {
                rateHead = (rateHead + 1) % RATE_LIMIT_MAX;
                rateCount--;
            } else {
                break;
            }
        }
        if (rateCount >= RATE_LIMIT_MAX) {
            return false;
        }
        int tail = (rateHead + rateCount) % RATE_LIMIT_MAX;
        RATE_TIMESTAMPS[tail] = nowNs;
        rateCount++;
        return true;
    }

    private static long currentGen() {
        synchronized (LOCK) {
            return sessionGen;
        }
    }

    private static void ensureWorkerLocked() {
        if (worker != null && worker.isAlive()) {
            return;
        }
        Thread t = new Thread(Mc264ScreenshotClipboard::workerLoop, "marrow-screenshot-clipboard");
        t.setDaemon(true);
        t.start();
        worker = t;
    }

    private static void workerLoop() {
        while (true) {
            CopyJob job;
            try {
                job = QUEUE.poll(30L, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
            if (job == null) {
                synchronized (LOCK) {
                    if (QUEUE.isEmpty()) {
                        if (worker == Thread.currentThread()) {
                            worker = null;
                        }
                        return;
                    }
                }
                continue;
            }
            if (currentGen() != job.gen()) {
                continue;
            }
            try {
                boolean ok = job.sink().write(job.entry());
                if (!ok && job.runtime() != null) {
                    job.runtime().diagnostics().warn("SCREENSHOT_CLIPBOARD_FAIL",
                        "OS clipboard rejected screenshot id=" + Integer.toUnsignedString(job.entry().id()));
                }
            } catch (Throwable t) {
                if (job.runtime() != null) {
                    job.runtime().diagnostics().warn("SCREENSHOT_CLIPBOARD_FAIL",
                        "Failed copying screenshot to clipboard: " + t.getClass().getSimpleName());
                }
            }
        }
    }

    static boolean hasPngSignature(byte[] data) {
        if (data == null || data.length < PNG_SIG.length) {
            return false;
        }
        for (int i = 0; i < PNG_SIG.length; i++) {
            if (data[i] != PNG_SIG[i]) {
                return false;
            }
        }
        return true;
    }

    /** Reads {@code path} into a byte array, returning {@code null} if missing, not a PNG, or {@code > maxBytes}. */
    static byte[] readBoundedPng(Path path, int maxBytes) {
        if (path == null || maxBytes < PNG_SIG.length || !Files.isRegularFile(path)) {
            return null;
        }
        try {
            long size = Files.size(path);
            if (size < PNG_SIG.length || size > maxBytes) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) size);
            byte[] buf = new byte[65_536];
            try (InputStream in = Files.newInputStream(path)) {
                int total = 0;
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n == 0) {
                        continue;
                    }
                    if (total > maxBytes - n) {
                        return null;
                    }
                    out.write(buf, 0, n);
                    total += n;
                }
            }
            byte[] data = out.toByteArray();
            return hasPngSignature(data) ? data : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Encodes top-to-bottom row-major {@code 0xAARRGGBB} pixels as a bottom-up 32-bpp BGRA Win32
     * {@code CF_DIBV5} payload ({@code 124}-byte {@code BITMAPV5HEADER} + {@code width * height * 4}
     * bytes). Returns {@code null} on invalid dimensions, mismatched buffer, or {@code > 128 MiB}.
     */
    static byte[] encodeDibV5(int width, int height, int[] argbTopDown) {
        if (width <= 0 || height <= 0 || argbTopDown == null) {
            return null;
        }
        long pixels = (long) width * (long) height;
        long pixelBytes = pixels * 4L;
        if (pixelBytes > MAX_DIB_PIXEL_BYTES || pixelBytes > Integer.MAX_VALUE - BITMAPV5HEADER_BYTES
            || argbTopDown.length < pixels) {
            return null;
        }
        int imgBytes = (int) pixelBytes;
        byte[] out = new byte[BITMAPV5HEADER_BYTES + imgBytes];
        writeDibV5Header(out, width, height, imgBytes);
        int dst = BITMAPV5HEADER_BYTES;
        for (int y = height - 1; y >= 0; y--) {
            int rowOff = y * width;
            for (int x = 0; x < width; x++) {
                int argb = argbTopDown[rowOff + x];
                out[dst] = (byte) argb;
                out[dst + 1] = (byte) (argb >>> 8);
                out[dst + 2] = (byte) (argb >>> 16);
                out[dst + 3] = (byte) (argb >>> 24);
                dst += 4;
            }
        }
        return out;
    }

    private static byte[] decodePngToDibV5(byte[] png) {
        long dims = HudPhaseCodec.readPngDimensions(png, png.length);
        if (dims == 0L) {
            return null;
        }
        int pw = (int) (dims >>> 32);
        int ph = (int) dims;
        long pixelBytes = (long) pw * (long) ph * 4L;
        if (pw <= 0 || ph <= 0 || pixelBytes > MAX_DIB_PIXEL_BYTES
            || pixelBytes > Integer.MAX_VALUE - BITMAPV5HEADER_BYTES) {
            return null;
        }
        try (NativeImage img = NativeImage.read(png)) {
            int w = img.getWidth();
            int h = img.getHeight();
            long actualBytes = (long) w * (long) h * 4L;
            if (w <= 0 || h <= 0 || actualBytes > MAX_DIB_PIXEL_BYTES
                || actualBytes > Integer.MAX_VALUE - BITMAPV5HEADER_BYTES) {
                return null;
            }
            int imgBytes = (int) actualBytes;
            byte[] out = new byte[BITMAPV5HEADER_BYTES + imgBytes];
            writeDibV5Header(out, w, h, imgBytes);
            int dst = BITMAPV5HEADER_BYTES;
            for (int y = h - 1; y >= 0; y--) {
                for (int x = 0; x < w; x++) {
                    int argb = img.getPixel(x, y);
                    out[dst] = (byte) argb;
                    out[dst + 1] = (byte) (argb >>> 8);
                    out[dst + 2] = (byte) (argb >>> 16);
                    out[dst + 3] = (byte) (argb >>> 24);
                    dst += 4;
                }
            }
            return out;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void writeDibV5Header(byte[] out, int width, int height, int imgBytes) {
        HostCallCodec.putLe32(out, 0, BITMAPV5HEADER_BYTES);
        HostCallCodec.putLe32(out, 4, width);
        HostCallCodec.putLe32(out, 8, height); // positive = bottom-up for broad Win32 compatibility
        HostCallCodec.putLe16(out, 12, 1);     // bV5Planes
        HostCallCodec.putLe16(out, 14, 32);    // bV5BitCount
        HostCallCodec.putLe32(out, 16, BI_BITFIELDS);
        HostCallCodec.putLe32(out, 20, imgBytes);
        HostCallCodec.putLe32(out, 24, DEFAULT_PELS_PER_METER);
        HostCallCodec.putLe32(out, 28, DEFAULT_PELS_PER_METER);
        // bV5ClrUsed (32), bV5ClrImportant (36) stay 0.
        HostCallCodec.putLe32(out, 40, 0x00FF_0000); // bV5RedMask
        HostCallCodec.putLe32(out, 44, 0x0000_FF00); // bV5GreenMask
        HostCallCodec.putLe32(out, 48, 0x0000_00FF); // bV5BlueMask
        HostCallCodec.putLe32(out, 52, 0xFF00_0000); // bV5AlphaMask
        HostCallCodec.putLe32(out, 56, LCS_SRGB);
        // bV5Endpoints (60..96) and bV5Gamma* (96..108) stay 0 for LCS_sRGB.
        HostCallCodec.putLe32(out, 108, LCS_GM_IMAGES);
        // bV5ProfileData (112), bV5ProfileSize (116), bV5Reserved (120) stay 0.
    }

    /**
     * Resolves the explicit, shell-free Linux clipboard argv for {@code image/png}, or {@code null}
     * when no display or supported tool ({@code wl-copy} on Wayland, {@code xclip} on X11) exists.
     */
    static List<String> resolveLinuxCommand(Map<String, String> env, Function<String, Path> which) {
        if (env == null || which == null) {
            return null;
        }
        String wayland = env.get("WAYLAND_DISPLAY");
        if (wayland != null && !wayland.isBlank()) {
            Path wlCopy = which.apply("wl-copy");
            if (wlCopy != null) {
                return List.of(wlCopy.toString(), "--type", "image/png");
            }
        }
        String display = env.get("DISPLAY");
        if (display != null && !display.isBlank()) {
            Path xclip = which.apply("xclip");
            if (xclip != null) {
                return List.of(xclip.toString(), "-selection", "clipboard", "-t", "image/png", "-i");
            }
        }
        return null;
    }

    /** Builds the explicit, shell-free macOS {@code osascript} argv passing {@code pngFile} strictly after {@code --}. */
    static List<String> buildMacOsCommand(String osascriptExe, Path pngFile) {
        java.util.ArrayList<String> argv = new java.util.ArrayList<>(MACOS_SCRIPT_LINES.length * 2 + 3);
        argv.add(osascriptExe);
        for (String line : MACOS_SCRIPT_LINES) {
            argv.add("-e");
            argv.add(line);
        }
        argv.add("--");
        argv.add(pngFile.toAbsolutePath().toString());
        return List.copyOf(argv);
    }

    /** Searches {@code pathEnv} for an executable regular file named {@code name} without spawning a shell. */
    static Path findExecutableOnPath(String name, String pathEnv) {
        if (name == null || name.isEmpty() || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
            || pathEnv == null || pathEnv.isEmpty()) {
            return null;
        }
        int start = 0;
        int len = pathEnv.length();
        char sep = File.pathSeparatorChar;
        while (start <= len) {
            int end = pathEnv.indexOf(sep, start);
            if (end < 0) {
                end = len;
            }
            if (end > start) {
                String dir = pathEnv.substring(start, end).trim();
                if (!dir.isEmpty()) {
                    try {
                        Path cand = Path.of(dir, name);
                        if (Files.isRegularFile(cand) && Files.isExecutable(cand)) {
                            return cand;
                        }
                    } catch (RuntimeException ignored) {
                        // Skip malformed PATH entries.
                    }
                }
            }
            start = end + 1;
        }
        return null;
    }

    /** Returns {@code true} when Win32 FFM clipboard symbols bind cleanly (never opens the clipboard). */
    static boolean isWin32FfmAvailable() {
        return isWindows() && Win32Clipboard.AVAILABLE;
    }

    static boolean isWindows() {
        return osName().contains("win");
    }

    static boolean isMac() {
        return osName().contains("mac") || osName().contains("darwin");
    }

    static boolean isLinux() {
        String os = osName();
        return os.contains("linux") || os.contains("nux");
    }

    private static String osName() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    }

    private static void warn(String code, String msg) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.hostRuntime() : null;
        if (rt != null) {
            rt.diagnostics().warn(code, msg);
        }
    }

    private static final class PlatformSink implements ClipboardSink {
        @Override
        public boolean isAvailable() {
            if (isWindows()) {
                return Win32Clipboard.AVAILABLE;
            }
            if (isMac()) {
                return Files.isExecutable(Path.of(MACOS_OSASCRIPT_PATH));
            }
            if (isLinux()) {
                String pathEnv = System.getenv("PATH");
                return resolveLinuxCommand(System.getenv(), n -> findExecutableOnPath(n, pathEnv)) != null;
            }
            return false;
        }

        @Override
        public boolean write(Entry entry) {
            if (entry == null || !hasPngSignature(entry.png())) {
                return false;
            }
            if (isWindows()) {
                byte[] dib = decodePngToDibV5(entry.png());
                return Win32Clipboard.write(entry.png(), dib);
            }
            if (isMac()) {
                return writeMacOs(entry.png());
            }
            if (isLinux()) {
                String pathEnv = System.getenv("PATH");
                List<String> argv = resolveLinuxCommand(System.getenv(), n -> findExecutableOnPath(n, pathEnv));
                return argv != null && runWithStdin(argv, entry.png(), SUBPROCESS_TIMEOUT_MS);
            }
            return false;
        }
    }

    private static boolean writeMacOs(byte[] png) {
        Path exe = Path.of(MACOS_OSASCRIPT_PATH);
        if (!Files.isExecutable(exe)) {
            return false;
        }
        Path tmp = null;
        try {
            Set<PosixFilePermission> ownerOnly = EnumSet.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            tmp = Files.createTempFile("marrow-shot-", ".png",
                PosixFilePermissions.asFileAttribute(ownerOnly));
            Files.write(tmp, png);
            List<String> argv = buildMacOsCommand(MACOS_OSASCRIPT_PATH, tmp);
            return runWithStdin(argv, null, SUBPROCESS_TIMEOUT_MS);
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort cleanup of 0600 temp PNG.
                }
            }
        }
    }

    private static boolean runWithStdin(List<String> argv, byte[] stdinBytes, long timeoutMs) {
        ProcessBuilder pb = new ProcessBuilder(argv);
        pb.redirectInput(ProcessBuilder.Redirect.PIPE);
        // Discard stdout/stderr so forking selection owners (xclip, wl-copy) never hold pipes open.
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        final Process proc;
        try {
            proc = pb.start();
        } catch (IOException e) {
            return false;
        }
        // Watchdog guarantees a stalled child cannot block OutputStream.write indefinitely.
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(timeoutMs);
                if (proc.isAlive()) {
                    proc.destroyForcibly();
                }
            } catch (InterruptedException ignored) {
                // Normal completion interrupted the watchdog.
            }
        }, "marrow-clipboard-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        try {
            try (OutputStream os = proc.getOutputStream()) {
                if (stdinBytes != null && stdinBytes.length > 0) {
                    os.write(stdinBytes);
                    os.flush();
                }
            }
            if (!proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly();
                return false;
            }
            return proc.exitValue() == 0;
        } catch (IOException e) {
            proc.destroyForcibly();
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            proc.destroyForcibly();
            return false;
        } finally {
            watchdog.interrupt();
        }
    }

    /** Lazily initialized JDK 25 FFM bindings for Win32 {@code user32.dll} and {@code kernel32.dll}. */
    @SuppressWarnings("restricted")
    private static final class Win32Clipboard {
        private static final MethodHandle OPEN_CLIPBOARD;
        private static final MethodHandle CLOSE_CLIPBOARD;
        private static final MethodHandle EMPTY_CLIPBOARD;
        private static final MethodHandle SET_CLIPBOARD_DATA;
        private static final MethodHandle REGISTER_CLIPBOARD_FORMAT_W;
        private static final MethodHandle GLOBAL_ALLOC;
        private static final MethodHandle GLOBAL_LOCK;
        private static final MethodHandle GLOBAL_UNLOCK;
        private static final MethodHandle GLOBAL_FREE;
        static final boolean AVAILABLE;

        static {
            MethodHandle open = null;
            MethodHandle close = null;
            MethodHandle empty = null;
            MethodHandle set = null;
            MethodHandle reg = null;
            MethodHandle alloc = null;
            MethodHandle lock = null;
            MethodHandle unlock = null;
            MethodHandle free = null;
            boolean ok = false;
            try {
                Linker lk = Linker.nativeLinker();
                SymbolLookup user32 = SymbolLookup.libraryLookup("user32.dll", Arena.global());
                SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32.dll", Arena.global());
                open = lk.downcallHandle(user32.findOrThrow("OpenClipboard"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                close = lk.downcallHandle(user32.findOrThrow("CloseClipboard"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT));
                empty = lk.downcallHandle(user32.findOrThrow("EmptyClipboard"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT));
                set = lk.downcallHandle(user32.findOrThrow("SetClipboardData"),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                reg = lk.downcallHandle(user32.findOrThrow("RegisterClipboardFormatW"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                alloc = lk.downcallHandle(kernel32.findOrThrow("GlobalAlloc"),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG));
                lock = lk.downcallHandle(kernel32.findOrThrow("GlobalLock"),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
                unlock = lk.downcallHandle(kernel32.findOrThrow("GlobalUnlock"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                free = lk.downcallHandle(kernel32.findOrThrow("GlobalFree"),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
                ok = true;
            } catch (Throwable t) {
                ok = false;
            }
            OPEN_CLIPBOARD = open;
            CLOSE_CLIPBOARD = close;
            EMPTY_CLIPBOARD = empty;
            SET_CLIPBOARD_DATA = set;
            REGISTER_CLIPBOARD_FORMAT_W = reg;
            GLOBAL_ALLOC = alloc;
            GLOBAL_LOCK = lock;
            GLOBAL_UNLOCK = unlock;
            GLOBAL_FREE = free;
            AVAILABLE = ok;
        }

        static boolean write(byte[] png, byte[] dibV5) {
            if (!AVAILABLE || png == null || png.length == 0) {
                return false;
            }
            try {
                int cfPng;
                try (Arena arena = Arena.ofConfined()) {
                    byte[] u16 = "PNG\0".getBytes(StandardCharsets.UTF_16LE);
                    MemorySegment nameSeg = arena.allocate(u16.length, 2L);
                    MemorySegment.copy(u16, 0, nameSeg, ValueLayout.JAVA_BYTE, 0, u16.length);
                    cfPng = (int) REGISTER_CLIPBOARD_FORMAT_W.invokeExact(nameSeg);
                }
                if (!openWithRetry()) {
                    return false;
                }
                try {
                    if ((int) EMPTY_CLIPBOARD.invokeExact() == 0) {
                        return false;
                    }
                    boolean pngOk = cfPng != 0 && setGlobalData(cfPng, png);
                    boolean dibOk = dibV5 != null && dibV5.length > BITMAPV5HEADER_BYTES
                        && setGlobalData(CF_DIBV5, dibV5);
                    return pngOk || dibOk;
                } finally {
                    int _ = (int) CLOSE_CLIPBOARD.invokeExact();
                }
            } catch (Throwable t) {
                return false;
            }
        }

        private static boolean openWithRetry() throws Throwable {
            for (int i = 0; i < OPEN_CLIPBOARD_RETRIES; i++) {
                if ((int) OPEN_CLIPBOARD.invokeExact(MemorySegment.NULL) != 0) {
                    return true;
                }
                if (i + 1 < OPEN_CLIPBOARD_RETRIES) {
                    try {
                        Thread.sleep(OPEN_CLIPBOARD_RETRY_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
            return false;
        }

        private static boolean setGlobalData(int format, byte[] data) throws Throwable {
            MemorySegment hMem = (MemorySegment) GLOBAL_ALLOC.invokeExact(GMEM_MOVEABLE, (long) data.length);
            if (hMem.address() == 0L) {
                return false;
            }
            MemorySegment ptr = (MemorySegment) GLOBAL_LOCK.invokeExact(hMem);
            if (ptr.address() == 0L) {
                MemorySegment _ = (MemorySegment) GLOBAL_FREE.invokeExact(hMem);
                return false;
            }
            boolean copied = false;
            try {
                MemorySegment.copy(data, 0, ptr.reinterpret(data.length), ValueLayout.JAVA_BYTE, 0, data.length);
                copied = true;
            } finally {
                int _ = (int) GLOBAL_UNLOCK.invokeExact(hMem);
                if (!copied) {
                    MemorySegment _ = (MemorySegment) GLOBAL_FREE.invokeExact(hMem);
                }
            }
            MemorySegment res = (MemorySegment) SET_CLIPBOARD_DATA.invokeExact(format, hMem);
            if (res.address() == 0L) {
                // Only free when SetClipboardData fails; on success the OS owns hMem.
                MemorySegment _ = (MemorySegment) GLOBAL_FREE.invokeExact(hMem);
                return false;
            }
            return true;
        }
    }
}