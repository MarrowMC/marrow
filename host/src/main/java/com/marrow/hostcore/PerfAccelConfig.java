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

    private static final int CLOT_HEADER_BYTES = 64;
    private static final int CLOT_HEADER_AND_DIR_BYTES = 320;
    private static final int CLOT_MOD_ENTRY_BYTES = 32;
    private static final int CLOT_MAX_MODS_SCAN = 4096;
    private static final int SECT_DATA_ARENA = 9;
    private static final byte[] CLOT_MAGIC = { 'C', 'L', 'O', 'T', 'I', 'M', 'G', '1' };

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
    };

    private static final ConcurrentHashMap<String, String> VALUES = new ConcurrentHashMap<>();
    private static volatile long disabledVesselMask;
    private static volatile boolean vesselMasterOrParityDisabled;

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

    private static void recompute() {
        disabledVesselMask = computeDisabledMask(VALUES);
        vesselMasterOrParityDisabled = computeMasterOrParityDisabled(VALUES);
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
            int count = mods.remaining() / CLOT_MOD_ENTRY_BYTES;
            for (int i = 0; i < count; i++) {
                int base = i * CLOT_MOD_ENTRY_BYTES;
                long hooks = mods.getLong(base + 24) & hookBit;
                if (hooks == 0L) {
                    continue;
                }
                if (effectiveDisabled != 0L) {
                    String modId = readModId(ch, hdr, limit, mods, base);
                    long owned = vesselOwnedPerfHooks(modId);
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
            long out = 0L;
            int count = mods.remaining() / CLOT_MOD_ENTRY_BYTES;
            for (int i = 0; i < count; i++) {
                int base = i * CLOT_MOD_ENTRY_BYTES;
                long hooks = mods.getLong(base + 24) & PERF_HOOKS_MASK;
                if (hooks == 0L) {
                    continue;
                }
                String modId = readModId(ch, hdr, limit, mods, base);
                out |= hooks & ~vesselOwnedPerfHooks(modId);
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

    private static String readModId(FileChannel ch, ByteBuffer hdr, long limit, ByteBuffer mods, int base)
        throws IOException {
        int arenaDir = CLOT_HEADER_BYTES + SECT_DATA_ARENA * 16;
        long arenaOff = Integer.toUnsignedLong(hdr.getInt(arenaDir)) << 6;
        long arenaLen = hdr.getLong(arenaDir + 8);
        if (arenaLen <= 0L || arenaOff < CLOT_HEADER_AND_DIR_BYTES || arenaOff > limit || arenaLen > limit - arenaOff) {
            return null;
        }
        long idOff = Integer.toUnsignedLong(mods.getInt(base));
        int idLen = mods.getShort(base + 4) & 0xFFFF;
        if (idLen == 0 || idLen > 64 || idOff > arenaLen || idLen > arenaLen - idOff) {
            return null;
        }
        ByteBuffer idBuf = ByteBuffer.allocate(idLen);
        if (!readFully(ch, arenaOff + idOff, idBuf)) {
            return null;
        }
        return new String(idBuf.array(), StandardCharsets.UTF_8);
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
