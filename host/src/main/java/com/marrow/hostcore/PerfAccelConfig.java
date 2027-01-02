package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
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

    /** Single-threaded feature acceleration for local vessel or c2me packs. */
    public static final int HOST_ACCEL_FEATURES = 1 << 2;

    /** Server synchronization acceleration for local vessel or perf-sim packs. */
    public static final int HOST_ACCEL_NET_SYNC = 1 << 3;

    /** Anvil region-file storage acceleration for local vessel or c2me packs. */
    public static final int HOST_ACCEL_STORAGE = 1 << 4;

    /** Union of all host-only (non-ABI) Vessel-activated accelerator bits. */
    public static final int HOST_ACCELS_MASK = HOST_ACCEL_LIGHT | HOST_ACCEL_WORLDGEN
        | HOST_ACCEL_FEATURES | HOST_ACCEL_NET_SYNC | HOST_ACCEL_STORAGE;

    private static final int CLOT_HEADER_BYTES = 64;
    private static final int CLOT_HEADER_AND_DIR_BYTES = 320;
    private static final int CLOT_MOD_ENTRY_BYTES = 32;
    private static final int CLOT_MAX_MODS_SCAN = 4096;
    private static final int CLOT_MAX_MOD_ID_BYTES = 64;
    private static final int CLOT_MOD_ID_WINDOW_BYTES = 64 * 1024;
    private static final int VESSEL_BCFG_MAX_BYTES = 64 * 1024;
    private static final int VESSEL_BCFG_MAX_ENTRIES = 256;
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
        "vessel.feature_accel",
        "feature_accel.enabled",
        "vessel.features_parallel",
        "vessel.net_sync_accel",
        "net_sync_accel.enabled",
        "vessel.storage_accel",
        "storage_accel.enabled",
        "vessel.storage_compression",
        "vessel.max_render_distance",
        "vessel.compress_dormant",
        "vessel.cold_spill",
        "vessel.cold_spill_unload",
        "vessel.light_residency",
        "vessel.local_max_chunks_per_tick",
        "vessel.forward_presend",
        "vessel.forward_presend_lead",
    };

    private static final ConcurrentHashMap<String, String> PREMAIN_BCFG_VALUES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> PREMAIN_JVM_VALUES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> VALUES = new ConcurrentHashMap<>();
    private static volatile long disabledVesselMask;
    private static volatile boolean vesselMasterOrParityDisabled;
    private static volatile int disabledVesselHostAccelsMask;
    private static volatile String frozenVesselMaxRenderDistance;
    private static volatile boolean frozenVesselCompressDormant;
    private static volatile boolean frozenVesselColdSpill;
    private static volatile boolean frozenVesselColdSpillUnload;
    private static volatile boolean frozenVesselFeaturesParallel;
    private static volatile String frozenVesselStorageCompression = "auto";
    private static volatile String frozenVesselLightResidency = "off";
    private static volatile int frozenVesselLocalMaxChunksPerTick = 64;
    private static volatile boolean frozenVesselForwardPresend;
    private static volatile int frozenVesselForwardPresendLead = 2;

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
     * light, worldgen, feature, or network synchronization opt-outs).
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

    /** Returns {@code true} when Vessel config bypasses {@code FeatureAccel}. */
    public static boolean isVesselFeatureAccelDisabled() {
        return (disabledVesselHostAccelsMask & HOST_ACCEL_FEATURES) != 0;
    }

    /** Returns {@code true} when Vessel config bypasses {@code NetSyncAccel}. */
    public static boolean isVesselNetSyncAccelDisabled() {
        return (disabledVesselHostAccelsMask & HOST_ACCEL_NET_SYNC) != 0;
    }

    /** Returns {@code true} when Vessel config bypasses {@code StorageAccel}. */
    public static boolean isVesselStorageAccelDisabled() {
        return (disabledVesselHostAccelsMask & HOST_ACCEL_STORAGE) != 0;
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
        Map<String, String> effective;
        if (PREMAIN_BCFG_VALUES.isEmpty()) {
            effective = VALUES;
        } else if (VALUES.isEmpty()) {
            effective = PREMAIN_BCFG_VALUES;
        } else {
            HashMap<String, String> merged = new HashMap<>(PREMAIN_BCFG_VALUES);
            merged.putAll(VALUES);
            effective = merged;
        }
        disabledVesselMask = computeDisabledMask(effective);
        vesselMasterOrParityDisabled = computeMasterOrParityDisabled(effective);
        disabledVesselHostAccelsMask = computeDisabledHostAccelsMask(effective);
    }

    private static void snapshotPremainStartupKnobs() {
        Map<String, String> startup;
        if (PREMAIN_BCFG_VALUES.isEmpty()) {
            startup = PREMAIN_JVM_VALUES;
        } else if (PREMAIN_JVM_VALUES.isEmpty()) {
            startup = PREMAIN_BCFG_VALUES;
        } else {
            HashMap<String, String> merged = new HashMap<>(PREMAIN_BCFG_VALUES);
            merged.putAll(PREMAIN_JVM_VALUES);
            startup = merged;
        }
        boolean masterOff = computeMasterOrParityDisabled(startup);
        int disabledAccels = computeDisabledHostAccelsMask(startup);

        frozenVesselMaxRenderDistance = masterOff ? null : startup.get("vessel.max_render_distance");
        boolean wgDisabled = (disabledAccels & HOST_ACCEL_WORLDGEN) != 0;
        frozenVesselCompressDormant = !wgDisabled
            && Boolean.TRUE.equals(parseOptBool(startup.get("vessel.compress_dormant")));
        frozenVesselColdSpill = !wgDisabled
            && Boolean.TRUE.equals(parseOptBool(startup.get("vessel.cold_spill")));
        frozenVesselColdSpillUnload = !wgDisabled
            && Boolean.TRUE.equals(parseOptBool(startup.get("vessel.cold_spill_unload")));
        boolean featuresDisabled = (disabledAccels & HOST_ACCEL_FEATURES) != 0;
        frozenVesselFeaturesParallel = !featuresDisabled
            && Boolean.TRUE.equals(parseOptBool(startup.get("vessel.features_parallel")));
        boolean storageDisabled = (disabledAccels & HOST_ACCEL_STORAGE) != 0;
        frozenVesselStorageCompression = storageDisabled
            ? "auto"
            : canonicalStorageCompression(startup.get("vessel.storage_compression"));
        boolean lightDisabled = (disabledAccels & HOST_ACCEL_LIGHT) != 0;
        frozenVesselLightResidency = lightDisabled
            ? "off"
            : canonicalLightResidency(startup.get("vessel.light_residency"));
        boolean netSyncDisabled = (disabledAccels & HOST_ACCEL_NET_SYNC) != 0;
        frozenVesselLocalMaxChunksPerTick = netSyncDisabled
            ? 64
            : parseLocalMaxChunksPerTick(startup.get("vessel.local_max_chunks_per_tick"));
        frozenVesselForwardPresend = !netSyncDisabled
            && Boolean.TRUE.equals(parseOptBool(startup.get("vessel.forward_presend")));
        frozenVesselForwardPresendLead = netSyncDisabled
            ? 2
            : parseForwardPresendLead(startup.get("vessel.forward_presend_lead"));
    }

    /**
     * Reads {@code <gameDir>/config/vessel.bcfg} once during agent premain (only when a locally
     * installed {@code vessel} {@code .clot} is present), seeds tracked keys underneath explicit
     * {@code -Dmarrow.*} JVM properties, and freezes the five restart-only startup knobs so
     * subsequent runtime {@link #applyConfig} updates cannot split-brain lazy class patching.
     * Missing, symlinked, malformed UTF-8, or oversized ({@code > 64 KiB}) files fail silently
     * without blocking startup.
     *
     * @return number of tracked Vessel config entries loaded from {@code vessel.bcfg}
     */
    public static int loadVesselPremainConfig(Path gameDir) {
        PREMAIN_BCFG_VALUES.clear();
        if (gameDir == null) {
            recompute();
            snapshotPremainStartupKnobs();
            return 0;
        }
        Path configDir = gameDir.resolve("config").normalize();
        if (!Files.isDirectory(configDir, LinkOption.NOFOLLOW_LINKS)) {
            recompute();
            snapshotPremainStartupKnobs();
            return 0;
        }
        Path file = configDir.resolve("vessel.bcfg").normalize();
        if (file.getParent() == null || !file.getParent().equals(configDir)
            || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            recompute();
            snapshotPremainStartupKnobs();
            return 0;
        }
        int loaded = 0;
        try (InputStream in = Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(VESSEL_BCFG_MAX_BYTES + 1);
            if (bytes.length > 0 && bytes.length <= VESSEL_BCFG_MAX_BYTES) {
                String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
                Map<String, String> parsed = parseVesselBcfg(text);
                for (Map.Entry<String, String> entry : parsed.entrySet()) {
                    String val = entry.getValue();
                    if (val != null && !val.isEmpty()) {
                        PREMAIN_BCFG_VALUES.put(entry.getKey(), val);
                        loaded++;
                    }
                }
            }
        } catch (IOException | SecurityException ignored) {
            PREMAIN_BCFG_VALUES.clear();
            loaded = 0;
        }
        recompute();
        snapshotPremainStartupKnobs();
        return loaded;
    }

    /**
     * Parses tracked Vessel entries from {@code .bcfg} text, accepting both bare subkeys
     * (for example {@code max_render_distance = 64}) and {@code vessel.}-prefixed keys.
     */
    static Map<String, String> parseVesselBcfg(String src) {
        if (src == null || src.isEmpty()) {
            return Map.of();
        }
        int start = src.charAt(0) == '\uFEFF' ? 1 : 0;
        HashMap<String, String> out = new HashMap<>();
        String section = "";
        int len = src.length();
        int pos = start;
        int seenEntries = 0;
        while (pos < len) {
            int nl = src.indexOf('\n', pos);
            int end = nl >= 0 ? nl : len;
            String line = src.substring(pos, end).trim();
            pos = nl >= 0 ? nl + 1 : len;
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line.startsWith(";")) {
                continue;
            }
            if (line.charAt(0) == '[' && line.charAt(line.length() - 1) == ']') {
                section = line.substring(1, line.length() - 1).trim();
                continue;
            }
            int eq = line.indexOf('=');
            int colon = line.indexOf(':');
            int sep = (eq >= 0 && colon >= 0) ? Math.min(eq, colon) : Math.max(eq, colon);
            if (sep <= 0) {
                continue;
            }
            String k = line.substring(0, sep).trim();
            if (k.isEmpty()) {
                continue;
            }
            String fullKey = section.isEmpty() ? k : section + "." + k;
            String normalizedKey = normalizeVesselBcfgKey(fullKey);
            if (normalizedKey == null) {
                continue;
            }
            if (!out.containsKey(normalizedKey) && seenEntries >= VESSEL_BCFG_MAX_ENTRIES) {
                continue;
            }
            String val = decodeBcfgValue(line.substring(sep + 1).trim()).trim();
            if (!out.containsKey(normalizedKey)) {
                seenEntries++;
            }
            if (val.isEmpty()) {
                out.remove(normalizedKey);
            } else {
                out.put(normalizedKey, val);
            }
        }
        return out.isEmpty() ? Map.of() : out;
    }

    private static String normalizeVesselBcfgKey(String rawKey) {
        if (rawKey == null || rawKey.isEmpty()) {
            return null;
        }
        if (isTrackedKey(rawKey)) {
            return rawKey;
        }
        if (!rawKey.startsWith("vessel.")) {
            String prefixed = "vessel." + rawKey;
            if (isTrackedKey(prefixed)) {
                return prefixed;
            }
        }
        return null;
    }

    private static String decodeBcfgValue(String raw) {
        if (raw.length() >= 2 && raw.charAt(0) == '"') {
            StringBuilder sb = new StringBuilder(raw.length());
            boolean escaped = false;
            for (int i = 1; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (escaped) {
                    switch (c) {
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        default -> sb.append(c);
                    }
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    return sb.toString();
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        return raw;
    }

    /**
     * Returns the premain-frozen Vessel-configured {@code max_render_distance} value when Vessel
     * was not disabled at startup by {@code vessel.enabled=false} or
     * {@code vessel.profile=off|vanilla_parity}, or {@code null} when unset or bypassed.
     */
    public static String vesselMaxRenderDistanceRaw() {
        return frozenVesselMaxRenderDistance;
    }

    /**
     * Resolves dormant chunk compression opt-in with precedence
     * {@code -Dmarrow.accel.worldgen.compress_dormant > premain vessel.bcfg > false}.
     */
    public static boolean resolveWorldgenCompressDormant() {
        String raw = System.getProperty("marrow.accel.worldgen.compress_dormant");
        if (raw != null && !raw.trim().isEmpty()) {
            return Boolean.parseBoolean(raw.trim());
        }
        return frozenVesselCompressDormant;
    }

    /**
     * Resolves Ring 2 cold-chunk NVMe spill opt-in with precedence
     * {@code -Dmarrow.accel.worldgen.cold_spill > premain vessel.bcfg > false}.
     */
    public static boolean resolveWorldgenColdSpill() {
        String raw = System.getProperty("marrow.accel.worldgen.cold_spill");
        if (raw != null && !raw.trim().isEmpty()) {
            return Boolean.parseBoolean(raw.trim());
        }
        return frozenVesselColdSpill;
    }

    /**
     * Resolves Ring 2 sealed cold-slab {@code madvise(MADV_DONTNEED)} unload opt-in with
     * precedence {@code -Dmarrow.accel.worldgen.cold_spill.unload > premain vessel.bcfg > false}.
     */
    public static boolean resolveWorldgenColdSpillUnload() {
        String raw = System.getProperty("marrow.accel.worldgen.cold_spill.unload");
        if (raw != null && !raw.trim().isEmpty()) {
            return Boolean.parseBoolean(raw.trim());
        }
        return frozenVesselColdSpillUnload;
    }

    /**
     * Resolves opt-in parallel {@code ChunkStatus.FEATURES} dispatch with precedence
     * {@code -Dmarrow.accel.features.parallel > premain vessel.bcfg > false}, honoring an
     * explicit {@code -Dmarrow.accel.features=false} kill-switch.
     */
    public static boolean resolveFeaturesParallel() {
        if (isExplicitlyFalse(System.getProperty("marrow.accel.features"))) {
            return false;
        }
        String raw = System.getProperty("marrow.accel.features.parallel");
        if (raw != null && !raw.trim().isEmpty()) {
            return Boolean.parseBoolean(raw.trim());
        }
        return frozenVesselFeaturesParallel;
    }

    /**
     * Resolves Anvil region-file storage compression mode ({@code auto}, {@code deflate1..deflate9},
     * {@code lz4}, or {@code vanilla}) with precedence
     * {@code -Dmarrow.storage.compression > premain vessel.bcfg > auto}.
     */
    public static String resolveStorageCompression() {
        String raw = System.getProperty("marrow.storage.compression");
        if (raw != null && !raw.trim().isEmpty()) {
            return canonicalStorageCompression(raw);
        }
        return frozenVesselStorageCompression;
    }

    private static String canonicalStorageCompression(String raw) {
        if (raw == null) {
            return "auto";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "auto" -> "auto";
            case "deflate1", "zlib1", "1" -> "deflate1";
            case "deflate2", "zlib2", "2" -> "deflate2";
            case "deflate3", "zlib3", "3" -> "deflate3";
            case "deflate4", "zlib4", "4" -> "deflate4";
            case "deflate5", "zlib5", "5" -> "deflate5";
            case "deflate6", "zlib6", "6" -> "deflate6";
            case "deflate7", "zlib7", "7" -> "deflate7";
            case "deflate8", "zlib8", "8" -> "deflate8";
            case "deflate9", "zlib9", "9" -> "deflate9";
            case "lz4" -> "lz4";
            case "vanilla", "default", "off" -> "vanilla";
            default -> "auto";
        };
    }

    /**
     * Resolves light residency mode ({@code off}, {@code uniform}, {@code ram}, {@code mmap}, or
     * {@code mmap_col}) with precedence {@code -Dmarrow.accel.light.residency > premain vessel.bcfg > off}.
     */
    public static String resolveLightResidency() {
        String raw = System.getProperty("marrow.accel.light.residency");
        if (raw != null && !raw.trim().isEmpty()) {
            return canonicalLightResidency(raw);
        }
        return frozenVesselLightResidency;
    }

    private static String canonicalLightResidency(String raw) {
        if (raw == null) {
            return "off";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "uniform" -> "uniform";
            case "ram" -> "ram";
            case "mmap" -> "mmap";
            case "mmap_col" -> "mmap_col";
            default -> "off";
        };
    }

    /**
     * Resolves integrated-server local chunk-send burst cap ({@code 64..512}) with precedence
     * {@code -Dmarrow.accel.net_sync.local_max_chunks_per_tick > premain vessel.bcfg > 64}.
     */
    public static int resolveNetSyncLocalMaxChunksPerTick() {
        String raw = System.getProperty("marrow.accel.net_sync.local_max_chunks_per_tick");
        if (raw != null && !raw.trim().isEmpty()) {
            return parseLocalMaxChunksPerTick(raw);
        }
        return frozenVesselLocalMaxChunksPerTick;
    }

    /**
     * Resolves forward chunk-presend opt-in with precedence
     * {@code -Dmarrow.accel.net_sync.forward_presend > premain vessel.bcfg > false}.
     */
    public static boolean resolveNetSyncForwardPresend() {
        String raw = System.getProperty("marrow.accel.net_sync.forward_presend");
        if (raw != null && !raw.trim().isEmpty()) {
            return Boolean.parseBoolean(raw.trim());
        }
        return frozenVesselForwardPresend;
    }

    /**
     * Resolves forward chunk-presend lead ({@code 1..2}, bounded by vanilla 26.4.1
     * {@code ClientChunkCache.calculateStorageRange(rd) = max(2, rd) + 3}) with precedence
     * {@code -Dmarrow.accel.net_sync.forward_presend_lead > premain vessel.bcfg > 2}.
     */
    public static int resolveNetSyncForwardPresendLead() {
        String raw = System.getProperty("marrow.accel.net_sync.forward_presend_lead");
        if (raw != null && !raw.trim().isEmpty()) {
            return parseForwardPresendLead(raw);
        }
        return frozenVesselForwardPresendLead;
    }

    private static int parseForwardPresendLead(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return 2;
        }
        try {
            return Math.clamp(Integer.parseInt(raw.trim()), 1, 2);
        } catch (NumberFormatException ignored) {
            return 2;
        }
    }

    private static int parseLocalMaxChunksPerTick(String raw) {
        if (raw == null) {
            return 64;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return 64;
        }
        try {
            return Math.clamp(Integer.parseInt(trimmed), 64, 512);
        } catch (NumberFormatException ignored) {
            return 64;
        }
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
        if (!firstBool(cfg, true, "vessel.feature_accel", "feature_accel.enabled")) {
            disabled |= HOST_ACCEL_FEATURES;
        }
        if (!firstBool(cfg, true, "vessel.net_sync_accel", "net_sync_accel.enabled")) {
            disabled |= HOST_ACCEL_NET_SYNC;
        }
        if (!firstBool(cfg, true, "vessel.storage_accel", "storage_accel.enabled")) {
            disabled |= HOST_ACCEL_STORAGE;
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
        PREMAIN_BCFG_VALUES.clear();
        PREMAIN_JVM_VALUES.clear();
        VALUES.clear();
        Properties sys = System.getProperties();
        for (String key : TRACKED_KEYS) {
            String val = sys.getProperty("marrow." + key);
            if (val != null) {
                String trimmed = val.trim();
                if (!trimmed.isEmpty()) {
                    PREMAIN_JVM_VALUES.put(key, trimmed);
                    VALUES.put(key, trimmed);
                }
            }
        }
        recompute();
        snapshotPremainStartupKnobs();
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
            case "vessel" -> HOST_ACCELS_MASK;
            case "perf-sim" -> HOST_ACCEL_LIGHT | HOST_ACCEL_NET_SYNC;
            case "c2me" -> HOST_ACCEL_WORLDGEN | HOST_ACCEL_FEATURES | HOST_ACCEL_STORAGE;
            default -> 0;
        };
    }

    /**
     * Returns {@code true} when {@code path}'s {@code SECT_MOD_TABLE} contains the umbrella
     * {@code "vessel"} mod ID (excluding standalone {@code c2me} or {@code perf-sim} packs).
     * Callers must pass only locally installed (never server-pushed) {@code .clot} paths.
     */
    public static boolean scanHasVesselUmbrella(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return false;
        }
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
            ArenaWindow arena = openArenaWindow(ch, hdr, limit);
            if (arena == null) {
                return false;
            }
            int count = mods.remaining() / CLOT_MOD_ENTRY_BYTES;
            for (int i = 0; i < count; i++) {
                int base = i * CLOT_MOD_ENTRY_BYTES;
                int idLen = mods.getShort(base + 4) & 0xFFFF;
                if (idLen != ID_VESSEL.length) {
                    continue;
                }
                long idOff = Integer.toUnsignedLong(mods.getInt(base));
                int pos = arena.ensure(idOff, idLen);
                if (pos >= 0 && matchesAscii(arena.buf, pos, ID_VESSEL)) {
                    return true;
                }
            }
            return false;
        } catch (IOException | RuntimeException e) {
            return false;
        }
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
                    if ((out & (HOST_ACCEL_WORLDGEN | HOST_ACCEL_FEATURES | HOST_ACCEL_STORAGE))
                        == (HOST_ACCEL_WORLDGEN | HOST_ACCEL_FEATURES | HOST_ACCEL_STORAGE)) {
                        continue;
                    }
                } else if (idLen == 8) {
                    if ((out & (HOST_ACCEL_LIGHT | HOST_ACCEL_NET_SYNC))
                        == (HOST_ACCEL_LIGHT | HOST_ACCEL_NET_SYNC)) {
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
            return HOST_ACCELS_MASK;
        }
        if (len == 8 && matchesAscii(buf, off, ID_PERF_SIM)) {
            return HOST_ACCEL_LIGHT | HOST_ACCEL_NET_SYNC;
        }
        if (len == 4 && matchesAscii(buf, off, ID_C2ME)) {
            return HOST_ACCEL_WORLDGEN | HOST_ACCEL_FEATURES | HOST_ACCEL_STORAGE;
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
