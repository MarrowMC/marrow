package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Host-side gate translating {@code vessel.*} and per-module {@code *.enabled} config overrides
 * into the subset of performance-accelerator hook bits ({@code 40..44}) that Vessel modules should
 * not activate on the {@code 26.4.1} host.
 *
 * <p>Vessel's Blood modules declare their hook bits statically in {@code SECT_MOD_TABLE}, so
 * disabling Vessel via {@code -Dmarrow.vessel.enabled=false},
 * {@code -Dmarrow.vessel.profile=vanilla_parity}, or a per-module toggle silences the Blood hooks
 * while leaving the raw {@code activeHooksMask} bits set. This helper suppresses only the disabled
 * Vessel bits while preserving any hook bit also declared by a non-Vessel mod in a mounted
 * {@code .clot}. {@code -Dmarrow.accel.force=true} and {@code -Dmarrow.accel.disable=...} remain
 * independent and take precedence in each accelerator.
 *
 * <p>Idle fast path: when no override disables any subsystem, {@link #disabledVesselHooksMask()}
 * is a single {@code volatile long} read returning {@code 0L}.
 */
public final class PerfAccelConfig {

    /** Union of the five {@code 26.4.1} host performance-accelerator hook bits ({@code 40..44}). */
    public static final long PERF_HOOKS_MASK =
        HostAbi.HOOK_TERRAIN_REBUILD
            | HostAbi.HOOK_TERRAIN_DRAW
            | HostAbi.HOOK_ENTITY_CULL
            | HostAbi.HOOK_HUD_CACHE
            | HostAbi.HOOK_STATE_DEDUP;

    /**
     * Host-only (non-ABI) accelerator bit for {@code 26.4.1} {@code LightAccel}. Does not consume
     * a primary {@link HostAbi} hook bit; activated when a locally installed Vessel {@code .clot}
     * contains {@code vessel} or {@code perf-sim}.
     */
    public static final int HOST_ACCEL_LIGHT = 1 << 0;

    /**
     * Host-only (non-ABI) accelerator bit for {@code 26.4.1} {@code WorldgenAccel}. Does not
     * consume a primary {@link HostAbi} hook bit; activated when a locally installed Vessel
     * {@code .clot} contains {@code vessel} or {@code c2me}.
     */
    public static final int HOST_ACCEL_WORLDGEN = 1 << 1;

    /** Union of all host-only (non-ABI) Vessel-activated accelerator bits. */
    public static final int HOST_ACCELS_MASK = HOST_ACCEL_LIGHT | HOST_ACCEL_WORLDGEN;

    private static final int CLOT_HEADER_BYTES = 64;
    private static final int CLOT_HEADER_AND_DIR_BYTES = 320;
    private static final int CLOT_MOD_ENTRY_BYTES = 32;
    private static final int CLOT_MAX_MODS_SCAN = 4096;
    private static final int CLOT_MAX_MOD_ID_BYTES = 64;
    private static final int CLOT_MOD_ID_WINDOW_BYTES = 64 * 1024;
    private static final int SECT_DATA_ARENA = 9;
    private static final byte[] CLOT_MAGIC = { 'C', 'L', 'O', 'T', 'I', 'M', 'G', '1' };
    private static final byte[] ID_VESSEL = "vessel".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ID_PERF_SIM = "perf-sim".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ID_C2ME = "c2me".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ID_PERF_TERRAIN = "perf-terrain".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ID_ENTITYCULL = "entitycull".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ID_HUDCACHE = "hudcache".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ID_PERF_BATCH = "perf-batch".getBytes(StandardCharsets.US_ASCII);

    private static final String[] TRACKED_KEYS = {
        "vessel.enabled",
        "vessel.profile",
        "perf_terrain.enabled",
        "vessel.terrain_region_arena",
        "vessel.mdi_terrain",
        "vessel.terrain_mdi",
        "entitycull.enabled",
        "vessel.entity_cull_bfs",
        "vessel.entity_cull",
        "vessel.bfs_entity_cull",
        "perf_batch.enabled",
        "vessel.perf_batch",
        "vessel.immediate_batch",
        "vessel.multi_bucket_batch",
        "hudcache.enabled",
        "vessel.hud_cache",
        "vessel.hud_fbo_cache",
        "vessel.light_accel",
        "light_accel.enabled",
        "vessel.worldgen_accel",
        "worldgen_accel.enabled",
    };

    private static final ConcurrentHashMap<String, String> VALUES = new ConcurrentHashMap<>();
    private static volatile long disabledVesselMask;
    private static volatile boolean vesselMasterOrParityDisabled;
    private static volatile int disabledVesselHostAccelsMask;

    static {
        resetFromSystemProperties();
    }

    private PerfAccelConfig() {}

    /** Returns the cached bitmask of {@link #PERF_HOOKS_MASK} bits disabled by Vessel config. */
    public static long disabledVesselHooksMask() {
        return disabledVesselMask;
    }

    /**
     * Returns {@code true} when {@code vessel.enabled=false} or {@code vessel.profile} is
     * {@code off} or {@code vanilla_parity}.
     */
    public static boolean isVesselMasterOrParityDisabled() {
        return vesselMasterOrParityDisabled;
    }

    /**
     * Returns the cached bitmask of {@link #HOST_ACCELS_MASK} bits disabled by Vessel config
     * ({@code vessel.enabled=false}, {@code vessel.profile=off|vanilla_parity}, or per-module
     * {@code vessel.light_accel}/{@code light_accel.enabled} and
     * {@code vessel.worldgen_accel}/{@code worldgen_accel.enabled}).
     */
    public static int disabledVesselHostAccelsMask() {
        return disabledVesselHostAccelsMask;
    }

    /** Returns {@code true} when Vessel config bypasses {@code LightAccel}. */
    public static boolean isVesselLightAccelDisabled() {
        return (disabledVesselHostAccelsMask & HOST_ACCEL_LIGHT) != 0;
    }

    /** Returns {@code true} when Vessel config bypasses {@code WorldgenAccel}. */
    public static boolean isVesselWorldgenAccelDisabled() {
        return (disabledVesselHostAccelsMask & HOST_ACCEL_WORLDGEN) != 0;
    }

    /**
     * Returns {@code true} when {@code raw} explicitly parses as a false boolean scalar
     * ({@code false}, {@code 0}, {@code off}, or {@code no}, case-insensitive and trimmed).
     */
    public static boolean isExplicitlyFalse(String raw) {
        return Boolean.FALSE.equals(parseOptBool(raw));
    }

    /**
     * Resolves a host-only accelerator's dynamic gate from its raw JVM property value, global
     * {@code -Dmarrow.accel.force=true}, and whether a locally installed Vessel pack requests it.
     * An explicit false property (e.g. {@code -Dmarrow.accel.light=false}) always wins.
     */
    public static boolean resolveHostAccelGate(String propValue, boolean forceAll, boolean vesselRequested) {
        if (isExplicitlyFalse(propValue)) {
            return false;
        }
        return Boolean.TRUE.equals(parseOptBool(propValue)) || forceAll || vesselRequested;
    }

    private static void recompute() {
        disabledVesselMask = computeDisabledMask(VALUES);
        vesselMasterOrParityDisabled = computeMasterOrParityDisabled(VALUES);
        disabledVesselHostAccelsMask = computeDisabledHostAccelsMask(VALUES);
    }

    /**
     * Computes disabled {@link #HOST_ACCELS_MASK} bits from {@code cfg}. Exact-parity host
     * accelerators stay enabled in {@code safe}/{@code safe_mode}, {@code balanced},
     * {@code low_memory}, {@code full}, and {@code max}, and turn off in {@code off},
     * {@code vanilla_parity}, {@code vessel.enabled=false}, or explicit per-module opt-out.
     */
    static int computeDisabledHostAccelsMask(java.util.Map<String, String> cfg) {
        if (cfg == null || cfg.isEmpty()) {
            return 0;
        }
        if (computeMasterOrParityDisabled(cfg)) {
            return HOST_ACCELS_MASK;
        }
        int disabled = 0;
        if (!firstBool(cfg, true, "vessel.light_accel", "light_accel.enabled")) {
            disabled |= HOST_ACCEL_LIGHT;
        }
        if (!firstBool(cfg, true, "vessel.worldgen_accel", "worldgen_accel.enabled")) {
            disabled |= HOST_ACCEL_WORLDGEN;
        }
        return disabled;
    }

    static boolean computeMasterOrParityDisabled(java.util.Map<String, String> cfg) {
        if (cfg == null || cfg.isEmpty()) {
            return false;
        }
        Boolean master = parseOptBool(cfg.get("vessel.enabled"));
        if (Boolean.FALSE.equals(master)) {
            return true;
        }
        String rawProfile = cfg.get("vessel.profile");
        String profile = rawProfile == null ? "" : rawProfile.trim().toLowerCase(Locale.ROOT);
        return "off".equals(profile) || "vanilla_parity".equals(profile);
    }

    /** Clears tracked overrides and reloads {@code marrow.*} entries from {@link System#getProperties()}. */
    public static void resetFromSystemProperties() {
        VALUES.clear();
        applyProperties(System.getProperties());
        recompute();
    }

    /** Seeds tracked overrides from {@code marrow.<key>} entries in {@code props}. */
    public static void applyProperties(Properties props) {
        if (props == null) {
            return;
        }
        boolean changed = false;
        for (String key : TRACKED_KEYS) {
            String val = props.getProperty("marrow." + key);
            if (val != null) {
                putOrRemove(key, val);
                changed = true;
            }
        }
        if (changed) {
            recompute();
        }
    }

    /** Updates one runtime config key (without the {@code marrow.} prefix) if it gates Vessel accelerators. */
    public static boolean applyConfig(String key, String value) {
        if (!isTrackedKey(key)) {
            return false;
        }
        putOrRemove(key, value);
        recompute();
        return true;
    }

    private static boolean isTrackedKey(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        for (String k : TRACKED_KEYS) {
            if (k.equals(key)) {
                return true;
            }
        }
        return false;
    }

    private static void putOrRemove(String key, String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            VALUES.remove(key);
        } else {
            VALUES.put(key, trimmed);
        }
    }

    /**
     * Computes the disabled {@link #PERF_HOOKS_MASK} bits from {@code cfg}, matching the
     * precedence in Vessel's {@code config_io.blood} and module {@code hooks_v2.blood} gates.
     */
    static long computeDisabledMask(java.util.Map<String, String> cfg) {
        if (cfg == null || cfg.isEmpty()) {
            return 0L;
        }
        Boolean master = parseOptBool(cfg.get("vessel.enabled"));
        if (Boolean.FALSE.equals(master)) {
            return PERF_HOOKS_MASK;
        }
        String rawProfile = cfg.get("vessel.profile");
        String profile = rawProfile == null ? "" : rawProfile.trim().toLowerCase(Locale.ROOT);
        boolean profileOff = "off".equals(profile) || "vanilla_parity".equals(profile);
        if (master == null && profileOff) {
            return PERF_HOOKS_MASK;
        }
        boolean safeOff = "safe".equals(profile) || "safe_mode".equals(profile);
        boolean lowMem = "low_memory".equals(profile);
        boolean presetOn = !profileOff && !safeOff;

        boolean terrainOn = firstBool(cfg, presetOn,
            "perf_terrain.enabled", "vessel.terrain_region_arena", "vessel.mdi_terrain", "vessel.terrain_mdi");
        boolean entityOn = firstBool(cfg, presetOn,
            "entitycull.enabled", "vessel.entity_cull_bfs", "vessel.entity_cull", "vessel.bfs_entity_cull");
        boolean batchOn = firstBool(cfg, presetOn,
            "perf_batch.enabled", "vessel.perf_batch", "vessel.immediate_batch", "vessel.multi_bucket_batch");
        boolean hudOn = firstBool(cfg, presetOn && !lowMem,
            "hudcache.enabled", "vessel.hud_cache", "vessel.hud_fbo_cache");

        long disabled = 0L;
        if (!terrainOn) {
            disabled |= HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_TERRAIN_DRAW;
        }
        if (!entityOn) {
            disabled |= HostAbi.HOOK_ENTITY_CULL;
        }
        if (!hudOn) {
            disabled |= HostAbi.HOOK_HUD_CACHE;
        }
        if (!batchOn) {
            disabled |= HostAbi.HOOK_STATE_DEDUP;
        }
        return disabled;
    }

    private static boolean firstBool(java.util.Map<String, String> cfg, boolean fallback, String... keys) {
        for (String k : keys) {
            Boolean v = parseOptBool(cfg.get(k));
            if (v != null) {
                return v.booleanValue();
            }
        }
        return fallback;
    }

    private static Boolean parseOptBool(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "1", "true", "on", "yes" -> Boolean.TRUE;
            case "0", "false", "off", "no" -> Boolean.FALSE;
            default -> null;
        };
    }

    /**
     * Clears {@code disabledVessel} bits from {@code rawMask}, except bits also present in
     * {@code nonVesselPerfMask} (declared by a non-Vessel mod).
     */
    public static long filterHooksMask(long rawMask, long disabledVessel, long nonVesselPerfMask) {
        long suppress = (disabledVessel & PERF_HOOKS_MASK) & ~nonVesselPerfMask;
        return rawMask & ~suppress;
    }

    /** Filters {@code rawMask} before a {@link HostCoreRuntime} is active, scanning {@code clotProps} only when needed. */
    public static long filterEarlyHooksMask(long rawMask, String clotPropA, String clotPropB) {
        long disabled = disabledVesselMask;
        if (disabled == 0L || (rawMask & disabled) == 0L) {
            return rawMask;
        }
        long nonVessel = scanNonVesselPerfHooksProp(clotPropA) | scanNonVesselPerfHooksProp(clotPropB);
        return filterHooksMask(rawMask, disabled, nonVessel);
    }

    /**
     * Returns the host-only {@link #HOST_ACCELS_MASK} bits activated by a locally installed
     * Vessel module {@code modId}, or {@code 0} for unrelated mods.
     */
    public static int vesselOwnedHostAccels(String modId) {
        if (modId == null) {
            return 0;
        }
        return switch (modId) {
            case "vessel" -> HOST_ACCEL_LIGHT | HOST_ACCEL_WORLDGEN;
            case "perf-sim" -> HOST_ACCEL_LIGHT;
            case "c2me" -> HOST_ACCEL_WORLDGEN;
            default -> 0;
        };
    }

    /**
     * Scans {@code path}'s {@code SECT_MOD_TABLE} and returns the union of
     * {@link #HOST_ACCELS_MASK} bits owned by Vessel modules present in that {@code .clot}.
     * Callers must pass only locally installed (never server-pushed) {@code .clot} paths.
     */
    public static int scanVesselHostAccels(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return 0;
        }
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            if (fileSize < CLOT_HEADER_AND_DIR_BYTES) {
                return 0;
            }
            ByteBuffer hdr = ByteBuffer.allocate(CLOT_HEADER_AND_DIR_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            if (!readFully(ch, 0L, hdr)) {
                return 0;
            }
            hdr.flip();
            long limit = validateHeader(hdr, fileSize);
            if (limit < 0L) {
                return 0;
            }
            ByteBuffer mods = readModTable(ch, hdr, limit);
            if (mods == null) {
                return 0;
            }
            ArenaWindow arena = openArenaWindow(ch, hdr, limit);
            if (arena == null) {
                return 0;
            }
            int count = mods.remaining() / CLOT_MOD_ENTRY_BYTES;
            long minOff = Long.MAX_VALUE;
            long maxEnd = 0L;
            for (int i = 0; i < count; i++) {
                int base = i * CLOT_MOD_ENTRY_BYTES;
                int idLen = mods.getShort(base + 4) & 0xFFFF;
                if (idLen != 4 && idLen != 6 && idLen != 8) {
                    continue;
                }
                long idOff = Integer.toUnsignedLong(mods.getInt(base));
                if (idOff > arena.arenaLen || idLen > arena.arenaLen - idOff) {
                    continue;
                }
                if (idOff < minOff) {
                    minOff = idOff;
                }
                long end = idOff + idLen;
                if (end > maxEnd) {
                    maxEnd = end;
                }
            }
            if (maxEnd == 0L) {
                return 0;
            }
            arena.setCandidateSpan(minOff, maxEnd);
            int out = 0;
            for (int i = 0; i < count; i++) {
                int base = i * CLOT_MOD_ENTRY_BYTES;
                int idLen = mods.getShort(base + 4) & 0xFFFF;
                if (idLen == 4) {
                    if ((out & HOST_ACCEL_WORLDGEN) != 0) {
                        continue;
                    }
                } else if (idLen == 8) {
                    if ((out & HOST_ACCEL_LIGHT) != 0) {
                        continue;
                    }
                } else if (idLen != 6) {
                    continue;
                }
                long idOff = Integer.toUnsignedLong(mods.getInt(base));
                int pos = arena.ensure(idOff, idLen);
                if (pos < 0) {
                    continue;
                }
                out |= vesselOwnedHostAccels(arena.buf, pos, idLen);
                if (out == HOST_ACCELS_MASK) {
                    break;
                }
            }
            return out;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** Returns the Vessel perf-hook bits owned by {@code modId}, or {@code 0L} for non-Vessel mods. */
    public static long vesselOwnedPerfHooks(String modId) {
        if (modId == null) {
            return 0L;
        }
        return switch (modId) {
            case "perf-terrain" -> HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_TERRAIN_DRAW;
            case "entitycull" -> HostAbi.HOOK_ENTITY_CULL;
            case "hudcache" -> HostAbi.HOOK_HUD_CACHE;
            case "perf-batch" -> HostAbi.HOOK_STATE_DEDUP;
            default -> 0L;
        };
    }

    /**
     * Returns {@code true} when any mod entry in {@code path}'s {@code SECT_MOD_TABLE} declares
     * {@code hookBit} after suppressing {@code disabledVessel} bits on matching Vessel modules.
     * Pass {@code disabledVessel = 0L} for a raw header check.
     */
    public static boolean clotDeclaresEffectiveHook(Path path, long hookBit, long disabledVessel) {
        if (path == null || hookBit == 0L || !Files.isRegularFile(path)) {
            return false;
        }
        long effectiveDisabled = disabledVessel & PERF_HOOKS_MASK & hookBit;
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            if (fileSize < CLOT_HEADER_AND_DIR_BYTES) {
                return false;
            }
            ByteBuffer hdr = ByteBuffer.allocate(CLOT_HEADER_AND_DIR_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            if (!readFully(ch, 0L, hdr)) {
                return false;
            }
            hdr.flip();
            long limit = validateHeader(hdr, fileSize);
            if (limit < 0L) {
                return false;
            }
            ByteBuffer mods = readModTable(ch, hdr, limit);
            if (mods == null) {
                return false;
            }
            ArenaWindow arena = effectiveDisabled != 0L ? openArenaWindow(ch, hdr, limit) : null;
            int count = mods.remaining() / CLOT_MOD_ENTRY_BYTES;
            for (int i = 0; i < count; i++) {
                int base = i * CLOT_MOD_ENTRY_BYTES;
                long hooks = mods.getLong(base + 24) & hookBit;
                if (hooks == 0L) {
                    continue;
                }
                if (effectiveDisabled != 0L && arena != null) {
                    long owned = readVesselOwnedPerfHooks(arena, mods, base);
                    hooks &= ~(owned & effectiveDisabled);
                }
                if (hooks != 0L) {
                    return true;
                }
            }
            return false;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Returns the union of {@link #PERF_HOOKS_MASK} bits declared in {@code path} by non-Vessel
     * mods (or entries whose mod ID cannot be read from {@code SECT_DATA_ARENA}, failing safe).
     */
    public static long scanNonVesselPerfHooks(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return 0L;
        }
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            if (fileSize < CLOT_HEADER_AND_DIR_BYTES) {
                return 0L;
            }
            ByteBuffer hdr = ByteBuffer.allocate(CLOT_HEADER_AND_DIR_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            if (!readFully(ch, 0L, hdr)) {
                return 0L;
            }
            hdr.flip();
            long limit = validateHeader(hdr, fileSize);
            if (limit < 0L) {
                return 0L;
            }
            ByteBuffer mods = readModTable(ch, hdr, limit);
            if (mods == null) {
                return 0L;
            }
            ArenaWindow arena = openArenaWindow(ch, hdr, limit);
            long out = 0L;
            int count = mods.remaining() / CLOT_MOD_ENTRY_BYTES;
            for (int i = 0; i < count; i++) {
                int base = i * CLOT_MOD_ENTRY_BYTES;
                long hooks = mods.getLong(base + 24) & PERF_HOOKS_MASK;
                if ((hooks & ~out) == 0L) {
                    continue;
                }
                long owned = arena != null ? readVesselOwnedPerfHooks(arena, mods, base) : 0L;
                out |= hooks & ~owned;
                if (out == PERF_HOOKS_MASK) {
                    break;
                }
            }
            return out;
        } catch (IOException | RuntimeException e) {
            return 0L;
        }
    }

    private static long scanNonVesselPerfHooksProp(String prop) {
        if (prop == null || prop.isBlank()) {
            return 0L;
        }
        long out = 0L;
        String sep = File.pathSeparator;
        int len = prop.length();
        for (int i = 0, j; i <= len; i = j + sep.length()) {
            j = prop.indexOf(sep, i);
            if (j < 0) {
                j = len;
            }
            String seg = prop.substring(i, j).trim();
            if (!seg.isEmpty()) {
                out |= scanNonVesselPerfHooks(Path.of(seg));
            }
        }
        return out;
    }

    private static long validateHeader(ByteBuffer hdr, long fileSize) {
        for (int i = 0; i < CLOT_MAGIC.length; i++) {
            if (hdr.get(i) != CLOT_MAGIC[i]) {
                return -1L;
            }
        }
        if (hdr.getInt(8) != 1) {
            return -1L;
        }
        long total = hdr.getLong(16);
        int sectCount = hdr.getInt(28);
        if (sectCount < 10 || sectCount > 16 || total < CLOT_HEADER_AND_DIR_BYTES || (total & 63L) != 0L) {
            return -1L;
        }
        return Math.min(total, fileSize);
    }

    private static ByteBuffer readModTable(FileChannel ch, ByteBuffer hdr, long limit) throws IOException {
        long offGranules = Integer.toUnsignedLong(hdr.getInt(CLOT_HEADER_BYTES));
        long elemCount = Integer.toUnsignedLong(hdr.getInt(CLOT_HEADER_BYTES + 4));
        long byteLen = hdr.getLong(CLOT_HEADER_BYTES + 8);
        if (elemCount == 0L || elemCount > CLOT_MAX_MODS_SCAN || byteLen != elemCount * CLOT_MOD_ENTRY_BYTES) {
            return null;
        }
        long off = offGranules << 6;
        if (off < CLOT_HEADER_AND_DIR_BYTES || off > limit || byteLen > limit - off) {
            return null;
        }
        ByteBuffer mods = ByteBuffer.allocate((int) byteLen).order(ByteOrder.LITTLE_ENDIAN);
        if (!readFully(ch, off, mods)) {
            return null;
        }
        mods.flip();
        return mods;
    }

    private static int vesselOwnedHostAccels(byte[] buf, int off, int len) {
        if (len == 6 && matchesAscii(buf, off, ID_VESSEL)) {
            return HOST_ACCEL_LIGHT | HOST_ACCEL_WORLDGEN;
        }
        if (len == 8 && matchesAscii(buf, off, ID_PERF_SIM)) {
            return HOST_ACCEL_LIGHT;
        }
        if (len == 4 && matchesAscii(buf, off, ID_C2ME)) {
            return HOST_ACCEL_WORLDGEN;
        }
        return 0;
    }

    private static long readVesselOwnedPerfHooks(ArenaWindow arena, ByteBuffer mods, int base) throws IOException {
        int idLen = mods.getShort(base + 4) & 0xFFFF;
        if (idLen != 8 && idLen != 10 && idLen != 12) {
            return 0L;
        }
        long idOff = Integer.toUnsignedLong(mods.getInt(base));
        int pos = arena.ensure(idOff, idLen);
        if (pos < 0) {
            return 0L;
        }
        if (idLen == 12 && matchesAscii(arena.buf, pos, ID_PERF_TERRAIN)) {
            return HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_TERRAIN_DRAW;
        }
        if (idLen == 10) {
            if (matchesAscii(arena.buf, pos, ID_ENTITYCULL)) {
                return HostAbi.HOOK_ENTITY_CULL;
            }
            if (matchesAscii(arena.buf, pos, ID_PERF_BATCH)) {
                return HostAbi.HOOK_STATE_DEDUP;
            }
        }
        if (idLen == 8 && matchesAscii(arena.buf, pos, ID_HUDCACHE)) {
            return HostAbi.HOOK_HUD_CACHE;
        }
        return 0L;
    }

    private static boolean matchesAscii(byte[] buf, int off, byte[] expected) {
        for (int i = 0; i < expected.length; i++) {
            if (buf[off + i] != expected[i]) {
                return false;
            }
        }
        return true;
    }

    private static ArenaWindow openArenaWindow(FileChannel ch, ByteBuffer hdr, long limit) {
        int arenaDir = CLOT_HEADER_BYTES + SECT_DATA_ARENA * 16;
        long arenaOff = Integer.toUnsignedLong(hdr.getInt(arenaDir)) << 6;
        long arenaLen = hdr.getLong(arenaDir + 8);
        if (arenaLen <= 0L || arenaOff < CLOT_HEADER_AND_DIR_BYTES || arenaOff > limit || arenaLen > limit - arenaOff) {
            return null;
        }
        return new ArenaWindow(ch, arenaOff, arenaLen);
    }

    /** Bounded, reusable read window over {@code SECT_DATA_ARENA} that coalesces nearby mod-ID reads. */
    private static final class ArenaWindow {
        final FileChannel ch;
        final long arenaOff;
        final long arenaLen;
        byte[] buf;
        private ByteBuffer bb;
        private long winStart = -1L;
        private int winLen;
        private long spanStart;
        private long spanEnd;

        ArenaWindow(FileChannel ch, long arenaOff, long arenaLen) {
            this.ch = ch;
            this.arenaOff = arenaOff;
            this.arenaLen = arenaLen;
            this.spanStart = 0L;
            this.spanEnd = arenaLen;
        }

        void setCandidateSpan(long minOff, long maxEnd) {
            this.spanStart = minOff;
            this.spanEnd = maxEnd;
        }

        int ensure(long idOff, int idLen) throws IOException {
            if (idLen <= 0 || idLen > CLOT_MAX_MOD_ID_BYTES || idOff < 0L || idOff > arenaLen || idLen > arenaLen - idOff) {
                return -1;
            }
            long idEnd = idOff + idLen;
            if (winStart >= 0L && idOff >= winStart && idEnd <= winStart + winLen) {
                return (int) (idOff - winStart);
            }
            long start;
            int readLen;
            long fullSpan = spanEnd - spanStart;
            if (fullSpan > 0L && fullSpan <= CLOT_MOD_ID_WINDOW_BYTES && idOff >= spanStart && idEnd <= spanEnd) {
                start = spanStart;
                readLen = (int) fullSpan;
            } else {
                start = idOff;
                long avail = Math.min(spanEnd, arenaLen) - start;
                if (avail < idLen) {
                    avail = arenaLen - start;
                }
                readLen = (int) Math.min(avail, CLOT_MOD_ID_WINDOW_BYTES);
            }
            if (buf == null || buf.length < readLen) {
                buf = new byte[readLen];
                bb = ByteBuffer.wrap(buf);
            }
            bb.clear().limit(readLen);
            if (!readFully(ch, arenaOff + start, bb)) {
                winStart = -1L;
                winLen = 0;
                return -1;
            }
            winStart = start;
            winLen = readLen;
            return (int) (idOff - start);
        }
    }

    private static boolean readFully(FileChannel ch, long pos, ByteBuffer dst) throws IOException {
        long cur = pos;
        while (dst.hasRemaining()) {
            int n = ch.read(dst, cur);
            if (n < 0) {
                return false;
            }
            cur += n;
        }
        return true;
    }
}
