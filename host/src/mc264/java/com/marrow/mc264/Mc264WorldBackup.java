package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ServerPolicyCodec;
import com.marrow.hostcore.Xxh64;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Dedicated-server-safe, bounded background world backup coordinator for
 * {@code Admin.world_backup_start} ({@link ServerPolicyCodec#SYNC_OP_WORLD_BACKUP_START}) and
 * {@code Admin.world_backup_status} ({@link ServerPolicyCodec#SYNC_OP_WORLD_BACKUP_STATUS}).
 *
 * <p>Always writes strictly under {@code <gameDir>/backups} (never
 * {@code LevelStorageSource.getBackupPath()}, which resolves to {@code ../backups} outside the
 * server root on a dedicated server). Never returns host filesystem paths to mods, never follows
 * symlinks, skips {@code session.lock} and {@code *.tmp}, enforces free-space headroom,
 * single-in-flight, a 60-second cooldown, a 10-minute hard wall-clock timeout, per-label
 * {@code keep} pruning restricted strictly to Marrow-owned filenames, and a per-world total cap of
 * {@link ServerPolicyCodec#WORLD_BACKUP_MAX_PER_WORLD}.
 */
public final class Mc264WorldBackup {
    /** Minimum required free disk space headroom (512 MiB). */
    static final long MIN_FREE_BYTES = 512L * 1024L * 1024L;
    /** Cooldown after a completed/failed/cancelled backup before another may start (60 s). */
    static final long COOLDOWN_NS = 60_000_000_000L;
    /** Hard wall-clock timeout for a single running backup (10 min). */
    static final long TIMEOUT_NS = 600_000_000_000L;
    /** Periodic free-space re-check interval while streaming (16 MiB). */
    private static final long SPACE_RECHECK_BYTES = 16L * 1024L * 1024L;
    /** Bounded join wait when cancelling an active backup during server shutdown (ms). */
    private static final long STOP_JOIN_MS = 5_000L;
    private static final int IO_BUF_BYTES = 64 * 1024;
    private static final int MAX_SLUG_LEN = 32;

    private static final DateTimeFormatter TS_FMT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final Pattern SUFFIX_RE =
        Pattern.compile("\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}-\\d{4,}\\.zip");
    private static final AtomicInteger SEQ = new AtomicInteger(0);

    private record QueuedReq(String label, int keep) {}

    /** Immutable progress snapshot (never contains host filesystem paths). */
    record Status(
        int state,
        int error,
        long filesDone,
        long filesTotal,
        long bytesDone,
        long bytesTotal,
        long zipBytes
    ) {}

    /** Outcome of {@link #runBackupSync}. */
    record RunResult(int state, int error, long filesDone, long filesTotal, long bytesDone, long bytesTotal, long zipBytes) {}

    private static final Object LOCK = new Object();
    private static QueuedReq queued;
    private static Thread worker;
    private static AtomicBoolean activeCancel;
    private static long activeStartedNs;
    private static long lastFinishedNs;
    private static boolean hasFinishedOnce;
    private static boolean restorePending;
    private static Map<ResourceKey<Level>, Boolean> savedNoSave = Map.of();
    private static volatile boolean savePaused;

    private static volatile int stState = ServerPolicyCodec.BACKUP_STATE_IDLE;
    private static volatile int stError = ServerPolicyCodec.BACKUP_ERR_NONE;
    private static volatile long stFilesDone;
    private static volatile long stFilesTotal;
    private static volatile long stBytesDone;
    private static volatile long stBytesTotal;
    private static volatile long stZipBytes;

    private Mc264WorldBackup() {}

    /** Returns {@code true} while a backup holds {@code ServerLevel.noSave} and {@code wsave_async} paused. */
    public static boolean isSavePaused() {
        return savePaused;
    }

    /** Pure validation for {@code label}: strict ASCII {@code [a-z0-9_-]{1,32}}. */
    static boolean isValidLabel(byte[] buf, int off, int len) {
        if (buf == null || len < 1 || len > ServerPolicyCodec.WORLD_BACKUP_LABEL_MAX_BYTES || off < 0 || off + len > buf.length) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            int c = buf[off + i] & 0xFF;
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    /** Pure validation for {@code keep}: {@code 1..=WORLD_BACKUP_MAX_KEEP}. */
    static boolean isValidKeep(int keep) {
        return keep >= 1 && keep <= ServerPolicyCodec.WORLD_BACKUP_MAX_KEEP;
    }

    /** Computes saturating {@code max(512 MiB, ceil(totalBytes * 1.1))}. */
    static long requiredFreeBytes(long totalBytes) {
        if (totalBytes <= 0L) return MIN_FREE_BYTES;
        long extra = totalBytes / 10L + 1L;
        if (totalBytes > Long.MAX_VALUE - extra) return Long.MAX_VALUE;
        long scaled = totalBytes + extra;
        return Math.max(MIN_FREE_BYTES, scaled);
    }

    /** Sanitizes a world directory name into a safe lowercase slug ({@code 1..=32} chars). */
    static String sanitizeWorldSlug(Path realWorldDir) {
        Path fn = realWorldDir != null ? realWorldDir.getFileName() : null;
        String raw = fn != null ? fn.toString().toLowerCase(Locale.ROOT) : "world";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_SLUG_LEN));
        for (int i = 0; i < raw.length() && sb.length() < MAX_SLUG_LEN; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.isEmpty() ? "world" : sb.toString();
    }

    /** Returns the 8-hex-char canonical-path discriminator for {@code realWorldDir}. */
    static String worldHash8(Path realWorldDir) {
        long h = Xxh64.hash(realWorldDir.toString());
        return String.format(Locale.ROOT, "%08x", (int) (h >>> 32));
    }

    /** Returns the world-scoped Marrow backup filename prefix ({@code marrow-<slug>-<hash8>-}). */
    static String worldPrefix(Path realWorldDir) {
        return "marrow-" + sanitizeWorldSlug(realWorldDir) + "-" + worldHash8(realWorldDir) + "-";
    }

    /** Returns {@code true} when {@code name} is a Marrow-owned backup zip for {@code prefix} (exact label). */
    static boolean matchesLabelBackupName(String name, String labelPrefix) {
        if (name == null || !name.startsWith(labelPrefix)) return false;
        return SUFFIX_RE.matcher(name.substring(labelPrefix.length())).matches();
    }

    /** Returns {@code true} when {@code name} is a Marrow-owned backup zip for {@code worldPrefix} (any valid label). */
    static boolean matchesAnyWorldBackupName(String name, String wPrefix) {
        if (name == null || !name.startsWith(wPrefix) || !name.endsWith(".zip")) return false;
        String rest = name.substring(wPrefix.length());
        // Tail is "-yyyy-MM-dd_HH-mm-ss-NNNN.zip" (at least 29 chars including leading '-').
        int sep = findTimestampSeparator(rest);
        if (sep <= 0 || sep > ServerPolicyCodec.WORLD_BACKUP_LABEL_MAX_BYTES) return false;
        byte[] lbl = rest.substring(0, sep).getBytes(StandardCharsets.US_ASCII);
        return isValidLabel(lbl, 0, lbl.length) && SUFFIX_RE.matcher(rest.substring(sep + 1)).matches();
    }

    private static int findTimestampSeparator(String rest) {
        // Scan backwards from the end of `rest` for "-yyyy-MM-dd_HH-mm-ss-<seq>.zip".
        int dot = rest.length() - 4;
        if (dot <= 24) return -1;
        int seqDash = rest.lastIndexOf('-', dot - 1);
        if (seqDash < 20) return -1;
        int tsStart = seqDash - 19; // "yyyy-MM-dd_HH-mm-ss".length() == 19
        if (tsStart < 2 || rest.charAt(tsStart - 1) != '-') return -1;
        return tsStart - 1;
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_WORLD_BACKUP_START}. */
    static int hcWorldBackupStart(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.WORLD_BACKUP_START_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int keep = HostCallCodec.getLe32(in, 0);
        int labelLen = HostCallCodec.getLe32(in, 4);
        if (labelLen < 0 || labelLen > ServerPolicyCodec.WORLD_BACKUP_LABEL_MAX_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        for (int i = labelLen; i < ServerPolicyCodec.WORLD_BACKUP_LABEL_MAX_BYTES; i++) {
            if (in[8 + i] != 0) {
                return HostCallCodec.HC_ERR_BAD_ARG;
            }
        }
        out[0] = 0;
        if (!isValidKeep(keep) || !isValidLabel(in, 8, labelLen)) {
            return 1;
        }
        if (ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        if (ad.timelineSidecar.isJobActive() || ad.timelineSidecar.isFlushPending()) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped() || srv.isCurrentlySaving()) {
            return 1;
        }
        String label = new String(in, 8, labelLen, StandardCharsets.US_ASCII);
        long now = System.nanoTime();
        synchronized (LOCK) {
            if (queued != null || worker != null || savePaused || restorePending) {
                return 1;
            }
            if (hasFinishedOnce && (now - lastFinishedNs) < COOLDOWN_NS) {
                return 1;
            }
            queued = new QueuedReq(label, keep);
            stState = ServerPolicyCodec.BACKUP_STATE_QUEUED;
            stError = ServerPolicyCodec.BACKUP_ERR_NONE;
            stFilesDone = 0L;
            stFilesTotal = 0L;
            stBytesDone = 0L;
            stBytesTotal = 0L;
            stZipBytes = 0L;
        }
        out[0] = 1;
        return 1;
    }

    /** Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_WORLD_BACKUP_STATUS}. */
    static int hcWorldBackupStatus(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 0 || (in == null && inLen > 0)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.WORLD_BACKUP_STATUS_RESP_BYTES
            || out.length < ServerPolicyCodec.WORLD_BACKUP_STATUS_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.server() == null || !ad.server().isSameThread()) {
            return encodeStatus(out, new Status(ServerPolicyCodec.BACKUP_STATE_IDLE, ServerPolicyCodec.BACKUP_ERR_NONE, 0L, 0L, 0L, 0L, 0L));
        }
        return encodeStatus(out, currentStatus());
    }

    /** Pure encoder for {@link ServerPolicyCodec#SYNC_OP_WORLD_BACKUP_STATUS} (48 B, zero MC {@code <clinit>}). */
    static int encodeStatus(byte[] out, Status s) {
        out[0] = (byte) s.state();
        out[1] = (byte) s.error();
        out[2] = 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, 0);
        HostCallCodec.putLe64(out, 8, s.filesDone());
        HostCallCodec.putLe64(out, 16, s.filesTotal());
        HostCallCodec.putLe64(out, 24, s.bytesDone());
        HostCallCodec.putLe64(out, 32, s.bytesTotal());
        HostCallCodec.putLe64(out, 40, s.zipBytes());
        return ServerPolicyCodec.WORLD_BACKUP_STATUS_RESP_BYTES;
    }

    static Status currentStatus() {
        return new Status(stState, stError, stFilesDone, stFilesTotal, stBytesDone, stBytesTotal, stZipBytes);
    }

    /**
     * Called on the server thread at the end of {@code Mc264Adapter.onServerTick}, outside native
     * dispatch. Drains pending save-resume, enforces the 10-minute timeout, and starts a queued job.
     */
    static void onServerTickAfter(Mc264Adapter ad, MinecraftServer srv) {
        if (ad == null || srv == null || !srv.isSameThread()) return;
        finishRestoreOnServerThread(ad, srv);
        QueuedReq req;
        synchronized (LOCK) {
            if (worker != null) {
                if ((System.nanoTime() - activeStartedNs) >= TIMEOUT_NS && activeCancel != null) {
                    activeCancel.set(true);
                    worker.interrupt();
                }
                return;
            }
            if (queued == null || savePaused || restorePending) {
                return;
            }
            if (ad.isServerStoppingOrStopped() || !srv.isRunning() || srv.isStopped()) {
                queued = null;
                markFinishedLocked(ServerPolicyCodec.BACKUP_STATE_CANCELLED, ServerPolicyCodec.BACKUP_ERR_CANCELLED);
                return;
            }
            if (srv.isCurrentlySaving() || ad.timelineSidecar.isJobActive() || ad.timelineSidecar.isFlushPending()) {
                return;
            }
            HostCoreRuntime rt = ad.runtime();
            if (rt == null || rt.isInNativeDispatch() || rt.isInHostCall()) {
                return;
            }
            req = queued;
            queued = null;
        }
        startQueuedOnServerThread(ad, srv, req);
    }

    private static void startQueuedOnServerThread(Mc264Adapter ad, MinecraftServer srv, QueuedReq req) {
        HostCoreRuntime rt = ad.runtime();
        Path gameDir = rt.gameDir() != null ? rt.gameDir() : srv.getServerDirectory();
        Path worldDir = srv.getWorldPath(LevelResource.ROOT);
        if (gameDir == null || worldDir == null) {
            synchronized (LOCK) {
                markFinishedLocked(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH);
            }
            return;
        }
        // Flush vanilla players, chunks, and HOOK_WORLD_SAVE (.msav) BEFORE pausing saves.
        try {
            srv.saveEverything(true, true, true);
        } catch (RuntimeException e) {
            rt.diagnostics().warn("WORLD_BACKUP_SAVE_FAIL", "Pre-backup saveEverything failed: " + e.getMessage());
            synchronized (LOCK) {
                markFinishedLocked(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_SAVE_FAILED);
            }
            return;
        }
        // Snapshot prior per-level noSave so an admin's prior /save-off stays off on restore.
        HashMap<ResourceKey<Level>, Boolean> prior = new HashMap<>();
        for (ServerLevel lvl : srv.getAllLevels()) {
            if (lvl != null) {
                prior.put(lvl.dimension(), lvl.noSave);
                lvl.noSave = true;
            }
        }
        boolean pausedNative = rt.setSaveAutosavePaused(true);
        if (!pausedNative) {
            restoreLevels(srv, prior);
            synchronized (LOCK) {
                markFinishedLocked(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_SAVE_FAILED);
            }
            return;
        }
        AtomicBoolean cancel = new AtomicBoolean(false);
        long startNs = System.nanoTime();
        Thread t = new Thread(() -> {
            RunResult res;
            try {
                res = runBackupSync(
                    gameDir,
                    worldDir,
                    req.label(),
                    req.keep(),
                    cancel,
                    System::nanoTime,
                    startNs + TIMEOUT_NS,
                    null,
                    Instant.now()
                );
            } catch (Throwable th) {
                res = new RunResult(
                    ServerPolicyCodec.BACKUP_STATE_FAILED,
                    ServerPolicyCodec.BACKUP_ERR_IO,
                    stFilesDone, stFilesTotal, stBytesDone, stBytesTotal, 0L
                );
            } finally {
                synchronized (LOCK) {
                    worker = null;
                    activeCancel = null;
                    restorePending = true;
                }
                try {
                    srv.execute(() -> finishRestoreOnServerThread(ad, srv));
                } catch (RuntimeException ignored) {
                    // onServerTickAfter / onBeforeServerStop will drain restorePending.
                }
            }
            synchronized (LOCK) {
                stFilesDone = res.filesDone();
                stFilesTotal = res.filesTotal();
                stBytesDone = res.bytesDone();
                stBytesTotal = res.bytesTotal();
                stZipBytes = res.zipBytes();
                markFinishedLocked(res.state(), res.error());
            }
        }, "marrow-world-backup");
        t.setDaemon(true);
        synchronized (LOCK) {
            savedNoSave = prior;
            savePaused = true;
            restorePending = false;
            activeCancel = cancel;
            activeStartedNs = startNs;
            worker = t;
            stState = ServerPolicyCodec.BACKUP_STATE_RUNNING;
            stError = ServerPolicyCodec.BACKUP_ERR_NONE;
        }
        try {
            t.start();
        } catch (Throwable th) {
            synchronized (LOCK) {
                worker = null;
                activeCancel = null;
                restorePending = true;
                markFinishedLocked(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_IO);
            }
            finishRestoreOnServerThread(ad, srv);
        }
    }

    /** Idempotently restores prior per-level {@code noSave} and resumes {@code wsave_async} on the server thread. */
    static void finishRestoreOnServerThread(Mc264Adapter ad, MinecraftServer srv) {
        if (srv == null || !srv.isSameThread()) return;
        Map<ResourceKey<Level>, Boolean> prior;
        synchronized (LOCK) {
            if (!restorePending || worker != null) return;
            prior = savedNoSave;
            savedNoSave = Map.of();
            restorePending = false;
            savePaused = false;
        }
        try {
            restoreLevels(srv, prior);
        } finally {
            if (ad != null && ad.runtime() != null) {
                ad.runtime().setSaveAutosavePaused(false);
            }
        }
    }

    private static void restoreLevels(MinecraftServer srv, Map<ResourceKey<Level>, Boolean> prior) {
        if (srv == null || prior.isEmpty()) return;
        for (ServerLevel lvl : srv.getAllLevels()) {
            if (lvl != null) {
                Boolean was = prior.get(lvl.dimension());
                if (was != null) {
                    lvl.noSave = was;
                }
            }
        }
    }

    /** Cancels any queued or running backup, waits briefly for cleanup, and restores saving before shutdown save. */
    static void onBeforeServerStop(Mc264Adapter ad, MinecraftServer srv) {
        Thread toJoin;
        synchronized (LOCK) {
            if (queued != null) {
                queued = null;
                markFinishedLocked(ServerPolicyCodec.BACKUP_STATE_CANCELLED, ServerPolicyCodec.BACKUP_ERR_CANCELLED);
            }
            toJoin = worker;
            if (activeCancel != null) {
                activeCancel.set(true);
            }
            if (toJoin != null) {
                toJoin.interrupt();
            }
        }
        if (toJoin != null) {
            try {
                toJoin.join(STOP_JOIN_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        Map<ResourceKey<Level>, Boolean> prior;
        boolean hadPaused;
        synchronized (LOCK) {
            prior = savedNoSave;
            savedNoSave = Map.of();
            hadPaused = savePaused || restorePending;
            restorePending = false;
            savePaused = false;
            if (worker == null && stState == ServerPolicyCodec.BACKUP_STATE_RUNNING) {
                markFinishedLocked(ServerPolicyCodec.BACKUP_STATE_CANCELLED, ServerPolicyCodec.BACKUP_ERR_CANCELLED);
            }
        }
        if (hadPaused) {
            try {
                restoreLevels(srv, prior);
            } finally {
                if (ad != null && ad.runtime() != null) {
                    ad.runtime().setSaveAutosavePaused(false);
                }
            }
        }
    }

    /** Resets status and cooldown state (for unit tests). */
    static void resetForTest() {
        synchronized (LOCK) {
            queued = null;
            worker = null;
            activeCancel = null;
            activeStartedNs = 0L;
            lastFinishedNs = 0L;
            hasFinishedOnce = false;
            restorePending = false;
            savedNoSave = Map.of();
            savePaused = false;
            stState = ServerPolicyCodec.BACKUP_STATE_IDLE;
            stError = ServerPolicyCodec.BACKUP_ERR_NONE;
            stFilesDone = 0L;
            stFilesTotal = 0L;
            stBytesDone = 0L;
            stBytesTotal = 0L;
            stZipBytes = 0L;
        }
    }

    private static void markFinishedLocked(int state, int error) {
        stState = state;
        stError = error;
        lastFinishedNs = System.nanoTime();
        hasFinishedOnce = true;
    }

    /**
     * Executes one backup synchronously (called on the background worker thread, or directly by
     * unit tests with injectable clock and usable-space supplier). Zero Minecraft {@code <clinit>}.
     */
    static RunResult runBackupSync(
        Path gameDir,
        Path worldDir,
        String label,
        int keep,
        AtomicBoolean cancel,
        LongSupplier clockNs,
        long deadlineNs,
        LongSupplier usableSpaceOverride,
        Instant nowUtc
    ) {
        if (gameDir == null || worldDir == null || label == null || !isValidKeep(keep)) {
            return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH, 0L, 0L, 0L, 0L, 0L);
        }
        byte[] lblBytes = label.getBytes(StandardCharsets.US_ASCII);
        if (!isValidLabel(lblBytes, 0, lblBytes.length)) {
            return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH, 0L, 0L, 0L, 0L, 0L);
        }
        final Path realGameDir;
        final Path realWorldDir;
        final Path realBackupDir;
        try {
            if (!Files.isDirectory(gameDir) || !Files.isDirectory(worldDir)) {
                return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH, 0L, 0L, 0L, 0L, 0L);
            }
            realGameDir = gameDir.toRealPath();
            realWorldDir = worldDir.toRealPath();
            Path rawBackup = realGameDir.resolve("backups");
            if (Files.isSymbolicLink(rawBackup)) {
                return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH, 0L, 0L, 0L, 0L, 0L);
            }
            if (rawBackup.startsWith(realWorldDir) || realWorldDir.startsWith(rawBackup)) {
                return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH, 0L, 0L, 0L, 0L, 0L);
            }
            Files.createDirectories(rawBackup);
            if (Files.isSymbolicLink(rawBackup)) {
                return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH, 0L, 0L, 0L, 0L, 0L);
            }
            realBackupDir = rawBackup.toRealPath();
            if (!realBackupDir.equals(realGameDir.resolve("backups"))
                || realBackupDir.startsWith(realWorldDir)
                || realWorldDir.startsWith(realBackupDir)) {
                return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH, 0L, 0L, 0L, 0L, 0L);
            }
        } catch (IOException e) {
            return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_UNSAFE_PATH, 0L, 0L, 0L, 0L, 0L);
        }

        String wPrefix = worldPrefix(realWorldDir);
        String lPrefix = wPrefix + label + "-";

        // Enforce per-world total Marrow backup cap (accounting for same-label keep pruning).
        try {
            int worldCount = 0;
            int labelCount = 0;
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(realBackupDir)) {
                for (Path p : ds) {
                    if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(p)) continue;
                    String fn = p.getFileName().toString();
                    if (matchesLabelBackupName(fn, lPrefix)) {
                        labelCount++;
                        worldCount++;
                    } else if (matchesAnyWorldBackupName(fn, wPrefix)) {
                        worldCount++;
                    }
                }
            }
            int willPrune = Math.max(0, (labelCount + 1) - keep);
            if (worldCount + 1 - willPrune > ServerPolicyCodec.WORLD_BACKUP_MAX_PER_WORLD) {
                return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_CAP_REACHED, 0L, 0L, 0L, 0L, 0L);
            }
        } catch (IOException e) {
            return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_IO, 0L, 0L, 0L, 0L, 0L);
        }

        // Pre-scan regular, non-symlink files inside realWorldDir.
        ArrayList<Path> files = new ArrayList<>();
        long[] totalBytesBox = new long[1];
        try {
            Files.walkFileTree(realWorldDir, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (isStopped(cancel, clockNs, deadlineNs) != 0) return FileVisitResult.TERMINATE;
                        if (attrs.isSymbolicLink() || Files.isSymbolicLink(dir)) return FileVisitResult.SKIP_SUBTREE;
                        try {
                            Path rd = dir.toRealPath();
                            if (!rd.startsWith(realWorldDir) || rd.equals(realBackupDir)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        } catch (IOException e) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (isStopped(cancel, clockNs, deadlineNs) != 0) return FileVisitResult.TERMINATE;
                        if (attrs.isSymbolicLink() || !attrs.isRegularFile() || Files.isSymbolicLink(file)) {
                            return FileVisitResult.CONTINUE;
                        }
                        String name = file.getFileName().toString();
                        if ("session.lock".equals(name) || name.endsWith(".tmp")) {
                            return FileVisitResult.CONTINUE;
                        }
                        try {
                            Path rf = file.toRealPath();
                            if (!rf.startsWith(realWorldDir)) {
                                return FileVisitResult.CONTINUE;
                            }
                        } catch (IOException e) {
                            return FileVisitResult.CONTINUE;
                        }
                        files.add(file);
                        long sz = Math.max(0L, attrs.size());
                        totalBytesBox[0] = (totalBytesBox[0] > Long.MAX_VALUE - sz) ? Long.MAX_VALUE : totalBytesBox[0] + sz;
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        if (exc instanceof NoSuchFileException) return FileVisitResult.CONTINUE;
                        return FileVisitResult.CONTINUE;
                    }
                });
        } catch (IOException e) {
            return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_IO, 0L, 0L, 0L, 0L, 0L);
        }

        int stop0 = isStopped(cancel, clockNs, deadlineNs);
        if (stop0 != 0) {
            return stoppedResult(stop0, 0L, files.size(), 0L, totalBytesBox[0]);
        }

        long filesTotal = files.size();
        long bytesTotal = totalBytesBox[0];
        stFilesTotal = filesTotal;
        stBytesTotal = bytesTotal;

        long usable = queryUsableSpace(realBackupDir, usableSpaceOverride);
        if (usable < requiredFreeBytes(bytesTotal)) {
            return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_NO_SPACE, 0L, filesTotal, 0L, bytesTotal, 0L);
        }

        int seq = SEQ.updateAndGet(v -> v >= 999_999 ? 1 : v + 1);
        String finalName = lPrefix + TS_FMT.format(nowUtc) + "-" + String.format(Locale.ROOT, "%04d", seq) + ".zip";
        Path dst = realBackupDir.resolve(finalName);
        Path tmp = realBackupDir.resolve(finalName + ".tmp");
        String rootEntry = sanitizeWorldSlug(realWorldDir);

        long filesDone = 0L;
        long bytesDone = 0L;
        long sinceCheck = 0L;
        boolean committed = false;
        byte[] buf = new byte[IO_BUF_BYTES];

        try {
            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(
                Files.newOutputStream(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), IO_BUF_BYTES))) {
                for (Path file : files) {
                    int stop = isStopped(cancel, clockNs, deadlineNs);
                    if (stop != 0) {
                        return stoppedResult(stop, filesDone, filesTotal, bytesDone, bytesTotal);
                    }
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file)) {
                        continue;
                    }
                    String rel = realWorldDir.relativize(file).toString().replace('\\', '/');
                    if (rel.isEmpty() || rel.startsWith("../") || rel.contains("/../")) {
                        continue;
                    }
                    try (InputStream in = Files.newInputStream(file, StandardOpenOption.READ)) {
                        ZipEntry ze = new ZipEntry(rootEntry + "/" + rel);
                        zos.putNextEntry(ze);
                        int n;
                        while ((n = in.read(buf)) >= 0) {
                            if (n == 0) continue;
                            int stopMid = isStopped(cancel, clockNs, deadlineNs);
                            if (stopMid != 0) {
                                return stoppedResult(stopMid, filesDone, filesTotal, bytesDone, bytesTotal);
                            }
                            zos.write(buf, 0, n);
                            bytesDone += n;
                            sinceCheck += n;
                            stBytesDone = bytesDone;
                            if (sinceCheck >= SPACE_RECHECK_BYTES) {
                                sinceCheck = 0L;
                                long rem = Math.max(0L, bytesTotal - bytesDone);
                                if (queryUsableSpace(realBackupDir, usableSpaceOverride) < requiredFreeBytes(rem)) {
                                    return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_NO_SPACE,
                                        filesDone, filesTotal, bytesDone, bytesTotal, 0L);
                                }
                            }
                        }
                        zos.closeEntry();
                        filesDone++;
                        stFilesDone = filesDone;
                    } catch (NoSuchFileException vanished) {
                        // Tolerate atomic-rename disappearance of transient files (e.g. playerdata swap).
                    }
                }
            }
            int stopEnd = isStopped(cancel, clockNs, deadlineNs);
            if (stopEnd != 0) {
                return stoppedResult(stopEnd, filesDone, filesTotal, bytesDone, bytesTotal);
            }
            if (queryUsableSpace(realBackupDir, usableSpaceOverride) < MIN_FREE_BYTES) {
                return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_NO_SPACE,
                    filesDone, filesTotal, bytesDone, bytesTotal, 0L);
            }
            try {
                Files.move(tmp, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException amnse) {
                Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
            }
            committed = true;
            long zipBytes = Files.size(dst);
            pruneOldLabelBackups(realBackupDir, lPrefix, keep);
            return new RunResult(ServerPolicyCodec.BACKUP_STATE_OK, ServerPolicyCodec.BACKUP_ERR_NONE,
                filesDone, filesTotal, bytesDone, bytesTotal, zipBytes);
        } catch (IOException e) {
            int stopErr = isStopped(cancel, clockNs, deadlineNs);
            if (stopErr != 0) {
                return stoppedResult(stopErr, filesDone, filesTotal, bytesDone, bytesTotal);
            }
            return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_IO,
                filesDone, filesTotal, bytesDone, bytesTotal, 0L);
        } finally {
            if (!committed) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            }
        }
    }

    private static void pruneOldLabelBackups(Path realBackupDir, String lPrefix, int keep) {
        ArrayList<String> names = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(realBackupDir)) {
            for (Path p : ds) {
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(p)) continue;
                String fn = p.getFileName().toString();
                if (matchesLabelBackupName(fn, lPrefix)) {
                    names.add(fn);
                }
            }
        } catch (IOException ignored) {
            return;
        }
        if (names.size() <= keep) return;
        Collections.sort(names);
        int removeCount = names.size() - keep;
        for (int i = 0; i < removeCount; i++) {
            Path victim = realBackupDir.resolve(names.get(i));
            try {
                if (Files.isRegularFile(victim, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(victim)) {
                    Files.deleteIfExists(victim);
                }
            } catch (IOException ignored) {
                // Keep pruning remaining entries.
            }
        }
    }

    private static long queryUsableSpace(Path dir, LongSupplier override) {
        if (override != null) return override.getAsLong();
        try {
            return Files.getFileStore(dir).getUsableSpace();
        } catch (IOException e) {
            return 0L;
        }
    }

    /** Returns {@code 0} while running, {@code 1} on timeout, {@code 2} on cancel. */
    private static int isStopped(AtomicBoolean cancel, LongSupplier clockNs, long deadlineNs) {
        if (clockNs != null && (clockNs.getAsLong() - deadlineNs) >= 0L) return 1;
        if (cancel != null && cancel.get()) return 2;
        if (Thread.currentThread().isInterrupted()) return 2;
        return 0;
    }

    private static RunResult stoppedResult(int code, long fd, long ft, long bd, long bt) {
        if (code == 1) {
            return new RunResult(ServerPolicyCodec.BACKUP_STATE_FAILED, ServerPolicyCodec.BACKUP_ERR_TIMEOUT, fd, ft, bd, bt, 0L);
        }
        return new RunResult(ServerPolicyCodec.BACKUP_STATE_CANCELLED, ServerPolicyCodec.BACKUP_ERR_CANCELLED, fd, ft, bd, bt, 0L);
    }
}
