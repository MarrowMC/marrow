package com.marrow.mc264;

import com.marrow.bridge.MarrowBlockStateLightAccess;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PackSyncCodec;
import com.marrow.hostcore.VirtualPackV2;
import java.lang.invoke.VarHandle;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Dedicated-server-safe, zero-reflection manager for declarative {@code MEXT}/{@code MVBL} v1/v2
 * vanilla block light-emission overrides on Minecraft {@code 26.4.1}.
 *
 * <p>Mutates {@code BlockBehaviour$BlockStateBase.lightEmission} directly through the
 * {@link MarrowBlockStateLightAccess} interface injected by {@code Mc264Hooks}, adding zero
 * per-call overhead on the lighting hot path. Every modified {@link BlockState} has its original
 * {@code int} light level snapshotted once before mutation and restored cleanly on pack swap,
 * rollback, remote-vanilla suppression, disconnect, and unload.
 *
 * <p>For {@code MVBL} v2 entries, multiple records per block are evaluated in registration order
 * (later matching entry wins; unmatched states keep their vanilla light). Entries with a scoped
 * {@code cfg_key} ({@code <mod_id>.<subkey>}) read an integer clamped to {@code 0..=15} from
 * {@code <configRoot>/config/<mod_id>.bcfg} in local/server mode, or strictly from the active
 * remote server's {@code marrow:cfg_sync} ({@code MCS1}) overlay while connected to a remote
 * Marrow server (never leaking the client's local {@code .bcfg} onto a remote server).
 */
public final class Mc264VanillaBlockLight {
    private static final int MAX_WARNED_KEYS = 1024;
    private static final Object LOCK = new Object();
    private static final IdentityHashMap<BlockState, Integer> ORIGINAL_BY_STATE = new IdentityHashMap<>();
    private static final TreeMap<String, Integer> ACTIVE_BY_ID = new TreeMap<>();
    private static final HashMap<String, String> REMOTE_CONFIG_OVERLAY = new HashMap<>();
    private static final HashSet<String> WARNED_FILTERS = new HashSet<>();
    private static final HashSet<String> WARNED_CFG = new HashSet<>();
    private static volatile boolean suppressedForRemoteVanilla;
    private static volatile boolean remoteConfigActive;

    private record PropMatch<T extends Comparable<T>>(Property<T> prop, T value) {
        boolean matches(BlockState state) {
            return state.getValue(prop).equals(value);
        }
    }

    private Mc264VanillaBlockLight() {}

    /** Returns {@code true} when {@code BlockStateBase} carries {@link MarrowBlockStateLightAccess}. */
    public static boolean isInstrumented() {
        return Blocks.AIR.defaultBlockState() instanceof MarrowBlockStateLightAccess;
    }

    /** Returns {@code true} when at least one entry in {@code defs} carries a non-empty {@code cfgKey}. */
    public static boolean hasConfigKeys(McntExtDir.VanillaBlockLightDef[] defs) {
        if (defs == null || defs.length == 0) {
            return false;
        }
        for (McntExtDir.VanillaBlockLightDef d : defs) {
            if (d != null && !d.cfgKey().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** Returns {@code true} while local overrides are suppressed for a remote non-Marrow server. */
    public static boolean isSuppressedForRemoteVanilla() {
        return suppressedForRemoteVanilla;
    }

    /** Returns {@code true} while resolving {@code MVBL} {@code cfg_key}s from a remote {@code MCS1} overlay. */
    public static boolean isRemoteConfigActive() {
        return remoteConfigActive;
    }

    /**
     * Switches {@code MVBL} {@code cfg_key} resolution to an initially empty remote-server
     * {@code MCS1} overlay so local client {@code .bcfg} values are never used on a remote server.
     */
    public static void beginRemoteConfigSession() {
        synchronized (LOCK) {
            remoteConfigActive = true;
            REMOTE_CONFIG_OVERLAY.clear();
        }
    }

    /**
     * Clears the remote-server {@code MCS1} overlay so subsequent applies read local
     * {@code config/<mod_id>.bcfg} again.
     *
     * @return {@code true} if a remote config session was active.
     */
    public static boolean clearRemoteConfigSession() {
        synchronized (LOCK) {
            boolean was = remoteConfigActive || !REMOTE_CONFIG_OVERLAY.isEmpty();
            remoteConfigActive = false;
            REMOTE_CONFIG_OVERLAY.clear();
            return was;
        }
    }

    /**
     * Applies an already-accepted S2C {@code MCS1} {@code SNAPSHOT} or {@code DELTA} frame to the
     * remote {@code MVBL} config overlay and re-applies {@code defs} when {@code frame} is a
     * {@code SNAPSHOT} or carries {@link PackSyncCodec#MCS1_CFG_FLAG_FIRE_RELOAD} and {@code defs}
     * contains at least one {@code cfg_key}.
     *
     * @return {@code true} if {@code defs} were re-applied.
     */
    public static boolean applyRemoteConfigFrame(
        PackSyncCodec.Mcs1Frame frame,
        McntExtDir.VanillaBlockLightDef[] defs,
        HostDiagRing diag
    ) {
        if (frame == null) {
            return false;
        }
        synchronized (LOCK) {
            remoteConfigActive = true;
            if (frame.msgType() == PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT) {
                REMOTE_CONFIG_OVERLAY.clear();
            }
            for (String key : frame.unsets()) {
                if (key != null) {
                    REMOTE_CONFIG_OVERLAY.remove(key);
                }
            }
            for (PackSyncCodec.Mcs1Entry entry : frame.sets()) {
                if (entry == null) {
                    continue;
                }
                String key = entry.key();
                if (!McntExtDir.isValidVanillaBlockLightCfgKey(key)) {
                    continue;
                }
                if (REMOTE_CONFIG_OVERLAY.containsKey(key)
                    || REMOTE_CONFIG_OVERLAY.size() < PackSyncCodec.MCS1_CFG_MAX_KEYS) {
                    REMOTE_CONFIG_OVERLAY.put(key, entry.value());
                }
            }
            boolean shouldApply = frame.msgType() == PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT
                || (frame.flags() & PackSyncCodec.MCS1_CFG_FLAG_FIRE_RELOAD) != 0;
            if (shouldApply && !suppressedForRemoteVanilla && hasConfigKeys(defs)) {
                applyLocked(defs, null, diag);
                return true;
            }
            return false;
        }
    }

    /** Updates the remote-vanilla suppression flag without immediately applying overrides. */
    public static void setSuppressedForRemoteVanilla(boolean suppressed) {
        synchronized (LOCK) {
            suppressedForRemoteVanilla = suppressed;
            if (suppressed) {
                remoteConfigActive = false;
                REMOTE_CONFIG_OVERLAY.clear();
                revertLocked();
            }
        }
    }

    /**
     * Suppresses local overrides and restores original vanilla light values for a remote server
     * that did not negotiate Marrow pack sync.
     *
     * @return {@code true} if any {@link BlockState} was restored or the flag changed.
     */
    public static boolean suppressForRemoteVanilla() {
        synchronized (LOCK) {
            boolean changed = !suppressedForRemoteVanilla || remoteConfigActive;
            suppressedForRemoteVanilla = true;
            remoteConfigActive = false;
            REMOTE_CONFIG_OVERLAY.clear();
            if (revertLocked() > 0) {
                changed = true;
            }
            return changed;
        }
    }

    /**
     * Clears remote-vanilla suppression and applies {@code defs} without reading a local config dir
     * (still honoring an active remote {@code MCS1} overlay if set).
     *
     * @return number of distinct vanilla blocks with an active override after applying.
     */
    public static int clearRemoteVanillaSuppression(
        McntExtDir.VanillaBlockLightDef[] defs,
        HostDiagRing diag
    ) {
        return clearRemoteVanillaSuppression(defs, null, diag);
    }

    /**
     * Clears remote-vanilla suppression and applies {@code defs}, reading {@code config/<mod_id>.bcfg}
     * from {@code configRoot} when no remote {@code MCS1} session is active.
     *
     * @return number of distinct vanilla blocks with an active override after applying.
     */
    public static int clearRemoteVanillaSuppression(
        McntExtDir.VanillaBlockLightDef[] defs,
        Path configRoot,
        HostDiagRing diag
    ) {
        synchronized (LOCK) {
            suppressedForRemoteVanilla = false;
            return applyLocked(defs, configRoot, diag);
        }
    }

    /**
     * Clears any remote-vanilla suppression and remote {@code MCS1} overlay, then applies
     * {@code defs} using {@code <configRoot>/config/<mod_id>.bcfg} (for local/integrated/dedicated
     * server world load and {@code /marrow config reload}).
     *
     * @return number of distinct vanilla blocks with an active override.
     */
    public static int applyForLocalConfig(
        McntExtDir.VanillaBlockLightDef[] defs,
        Path configRoot,
        HostDiagRing diag
    ) {
        synchronized (LOCK) {
            suppressedForRemoteVanilla = false;
            remoteConfigActive = false;
            REMOTE_CONFIG_OVERLAY.clear();
            return applyLocked(defs, configRoot, diag);
        }
    }

    /**
     * Reverts any previously applied overrides to their original per-state values and applies
     * {@code defs} (later matching entry wins per state). Leaves vanilla values intact and returns
     * {@code 0} while {@link #isSuppressedForRemoteVanilla()} is {@code true}.
     *
     * @return number of distinct vanilla blocks with an active override.
     */
    public static int apply(McntExtDir.VanillaBlockLightDef[] defs, HostDiagRing diag) {
        return apply(defs, null, diag);
    }

    /**
     * Reverts any previously applied overrides to their original per-state values and applies
     * {@code defs}, resolving {@code cfg_key}s from the active remote {@code MCS1} overlay when
     * {@link #isRemoteConfigActive()} is {@code true}, or from {@code <configRoot>/config/<mod_id>.bcfg}
     * otherwise. Leaves vanilla values intact and returns {@code 0} while
     * {@link #isSuppressedForRemoteVanilla()} is {@code true}.
     *
     * @return number of distinct vanilla blocks with an active override.
     */
    public static int apply(
        McntExtDir.VanillaBlockLightDef[] defs,
        Path configRoot,
        HostDiagRing diag
    ) {
        synchronized (LOCK) {
            return applyLocked(defs, configRoot, diag);
        }
    }

    /**
     * Restores every modified {@link BlockState} to its snapshotted original light level.
     *
     * @return number of {@link BlockState} instances restored.
     */
    public static int revertToVanilla() {
        synchronized (LOCK) {
            return revertLocked();
        }
    }

    /** Clears remote-vanilla suppression, remote config overlay, warning dedup sets, and restores every modified {@link BlockState}. */
    public static void reset() {
        synchronized (LOCK) {
            suppressedForRemoteVanilla = false;
            remoteConfigActive = false;
            REMOTE_CONFIG_OVERLAY.clear();
            WARNED_FILTERS.clear();
            WARNED_CFG.clear();
            revertLocked();
        }
    }

    /**
     * Returns an immutable snapshot of currently active {@code blockId -> light} overrides
     * (for blocks with multiple per-state levels, stores the highest active overridden level).
     */
    public static Map<String, Integer> activeOverrides() {
        synchronized (LOCK) {
            return ACTIVE_BY_ID.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new TreeMap<>(ACTIVE_BY_ID));
        }
    }

    /** Returns the number of {@link BlockState} instances currently holding a non-vanilla value. */
    public static int modifiedStateCount() {
        synchronized (LOCK) {
            return ORIGINAL_BY_STATE.size();
        }
    }

    /**
     * Parses a signed base-10 integer light level from {@code raw} and clamps it to {@code 0..=15}.
     * Returns {@code defaultLight} silently when {@code raw == null} (missing key), or after warning
     * once when {@code raw} is not a valid integer.
     */
    static int parseLightConfigValue(String raw, int defaultLight, String scopedKey, HostDiagRing diag) {
        if (raw == null) {
            return defaultLight;
        }
        String s = raw.trim();
        int n = s.length();
        if (n == 0) {
            warnCfgOnce(scopedKey, "MVBL_CFG_INVALID",
                "Ignoring empty config value for MVBL key '" + scopedKey + "'; using default " + defaultLight, diag);
            return defaultLight;
        }
        int i = 0;
        boolean neg = false;
        char first = s.charAt(0);
        if (first == '-' || first == '+') {
            neg = first == '-';
            i = 1;
        }
        if (i >= n) {
            warnCfgOnce(scopedKey, "MVBL_CFG_INVALID",
                "Ignoring non-integer config value for MVBL key '" + scopedKey + "'; using default " + defaultLight, diag);
            return defaultLight;
        }
        int acc = 0;
        for (; i < n; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                warnCfgOnce(scopedKey, "MVBL_CFG_INVALID",
                    "Ignoring non-integer config value for MVBL key '" + scopedKey + "'; using default " + defaultLight, diag);
                return defaultLight;
            }
            if (acc <= McntExtDir.VANILLA_BLOCK_LIGHT_MAX) {
                acc = acc * 10 + (c - '0');
            }
        }
        if (neg) {
            return 0;
        }
        return Math.min(acc, McntExtDir.VANILLA_BLOCK_LIGHT_MAX);
    }

    private static void warnCfgOnce(String key, String code, String msg, HostDiagRing diag) {
        if (diag == null) {
            return;
        }
        synchronized (LOCK) {
            String dedup = code + "|" + key;
            if (WARNED_CFG.contains(dedup)) {
                return;
            }
            if (WARNED_CFG.size() < MAX_WARNED_KEYS) {
                WARNED_CFG.add(dedup);
            }
        }
        diag.warn(code, msg);
    }

    private static void warnFilterOnce(String blockId, String filter, String reason, HostDiagRing diag) {
        if (diag == null) {
            return;
        }
        String dedup = blockId + "|" + filter;
        if (WARNED_FILTERS.contains(dedup)) {
            return;
        }
        if (WARNED_FILTERS.size() < MAX_WARNED_KEYS) {
            WARNED_FILTERS.add(dedup);
        }
        diag.warn("MVBL_BAD_FILTER",
            "Ignoring MVBL state filter '" + filter + "' on " + blockId + ": " + reason + " (matches 0 states)");
    }

    private static int resolveEntryLightLocked(
        McntExtDir.VanillaBlockLightDef d,
        Path configRoot,
        Map<String, Map<String, String>> bcfgCache,
        HostDiagRing diag
    ) {
        int fallback = d.light();
        String scopedKey = d.cfgKey();
        if (scopedKey.isEmpty()) {
            return fallback;
        }
        if (!McntExtDir.isValidVanillaBlockLightCfgKey(scopedKey)) {
            warnCfgOnce(scopedKey, "MVBL_CFG_REFUSED",
                "Refusing invalid, secret-like, or host-only MVBL config key '" + scopedKey + "'; using default " + fallback, diag);
            return fallback;
        }
        int dot = scopedKey.indexOf('.');
        String modId = scopedKey.substring(0, dot);
        String subkey = scopedKey.substring(dot + 1);
        if (MarrowServerConfigSync.isDeniedOverlayModId(modId) || MarrowServerConfigSync.isSecretSubkey(subkey)) {
            warnCfgOnce(scopedKey, "MVBL_CFG_REFUSED",
                "Refusing restricted MVBL config key '" + scopedKey + "'; using default " + fallback, diag);
            return fallback;
        }
        String raw;
        if (remoteConfigActive) {
            raw = REMOTE_CONFIG_OVERLAY.get(scopedKey);
        } else if (configRoot != null) {
            Map<String, String> modCfg = bcfgCache.get(modId);
            if (modCfg == null) {
                modCfg = readModConfigFile(configRoot, modId, diag);
                bcfgCache.put(modId, modCfg);
            }
            raw = modCfg.get(subkey);
        } else {
            raw = null;
        }
        return parseLightConfigValue(raw, fallback, scopedKey, diag);
    }

    private static Map<String, String> readModConfigFile(Path configRoot, String modId, HostDiagRing diag) {
        if (configRoot == null || !VirtualPackV2.isValidConditionModId(modId)) {
            return Map.of();
        }
        Path cfgDir = configRoot.toAbsolutePath().normalize().resolve("config");
        if (!Files.exists(cfgDir, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(cfgDir, LinkOption.NOFOLLOW_LINKS)) {
            return Map.of();
        }
        Path modFile = cfgDir.resolve(modId + ".bcfg").normalize();
        if (!modFile.startsWith(cfgDir) || !Files.exists(modFile, LinkOption.NOFOLLOW_LINKS)) {
            return Map.of();
        }
        String raw = MarrowServerConfigSync.readRegularUtf8Bounded(
            modFile, MarrowServerConfigSync.MAX_BCFG_FILE_BYTES
        );
        if (raw == null) {
            warnCfgOnce(modId, "MVBL_CFG_READ_FAIL",
                "Skipping unreadable, symlinked, or oversized config/" + modId + ".bcfg for MVBL overrides", diag);
            return Map.of();
        }
        return MarrowServerConfigSync.parseBcfg(raw, MarrowServerConfigSync.MAX_ENTRIES_PER_MOD);
    }

    private static <T extends Comparable<T>> PropMatch<T> bindProp(Property<T> prop, String valStr) {
        Optional<T> parsed = prop.getValue(valStr);
        return parsed.isPresent() ? new PropMatch<>(prop, parsed.get()) : null;
    }

    private static List<PropMatch<?>> compileFilterLocked(
        String blockId,
        Block block,
        String filter,
        HostDiagRing diag
    ) {
        if (!McntExtDir.isValidVanillaBlockLightFilter(filter)) {
            warnFilterOnce(blockId, filter, "malformed filter syntax", diag);
            return null;
        }
        StateDefinition<Block, BlockState> stateDef = block.getStateDefinition();
        ArrayList<PropMatch<?>> out = new ArrayList<>(4);
        int n = filter.length();
        int cur = 0;
        while (cur < n) {
            int eq = filter.indexOf('=', cur);
            int comma = filter.indexOf(',', eq + 1);
            int end = comma < 0 ? n : comma;
            String key = filter.substring(cur, eq);
            String val = filter.substring(eq + 1, end);
            Property<?> prop = stateDef.getProperty(key);
            if (prop == null) {
                warnFilterOnce(blockId, filter, "unknown property '" + key + "'", diag);
                return null;
            }
            PropMatch<?> match = bindProp(prop, val);
            if (match == null) {
                warnFilterOnce(blockId, filter, "invalid value '" + val + "' for property '" + key + "'", diag);
                return null;
            }
            out.add(match);
            cur = end + 1;
        }
        return out;
    }

    private static boolean matchesAll(BlockState state, List<PropMatch<?>> matchers) {
        for (int i = 0, n = matchers.size(); i < n; i++) {
            if (!matchers.get(i).matches(state)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Resolves a non-empty {@code key=value,...} block-state filter (shared {@code MVBL} v2 /
     * {@code MBAP} v4 syntax) against {@code block}'s possible states into an identity-based
     * {@link it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet} for zero-allocation lookups.
     * Malformed syntax or unknown properties/values warn once (via {@code warned}) and return an
     * empty set (matches 0 states).
     */
    static it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet<BlockState> resolveStateFilterSet(
        Block block,
        String blockId,
        String filter,
        String diagCode,
        String label,
        java.util.Set<String> warned,
        HostDiagRing diag
    ) {
        var empty = new it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet<BlockState>(0);
        if (block == null || filter == null || filter.isEmpty()) {
            return empty;
        }
        if (!McntExtDir.isValidVanillaBlockLightFilter(filter)) {
            warnSharedFilterOnce(blockId, filter, "malformed filter syntax", diagCode, label, warned, diag);
            return empty;
        }
        StateDefinition<Block, BlockState> stateDef = block.getStateDefinition();
        ArrayList<PropMatch<?>> matchers = new ArrayList<>(4);
        int n = filter.length();
        int cur = 0;
        while (cur < n) {
            int eq = filter.indexOf('=', cur);
            int comma = filter.indexOf(',', eq + 1);
            int end = comma < 0 ? n : comma;
            String key = filter.substring(cur, eq);
            String val = filter.substring(eq + 1, end);
            Property<?> prop = stateDef.getProperty(key);
            if (prop == null) {
                warnSharedFilterOnce(blockId, filter, "unknown property '" + key + "'", diagCode, label, warned, diag);
                return empty;
            }
            PropMatch<?> match = bindProp(prop, val);
            if (match == null) {
                warnSharedFilterOnce(blockId, filter, "invalid value '" + val + "' for property '" + key + "'",
                    diagCode, label, warned, diag);
                return empty;
            }
            matchers.add(match);
            cur = end + 1;
        }
        List<BlockState> possible = stateDef.getPossibleStates();
        var matched = new it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet<BlockState>(possible.size());
        for (int i = 0, pn = possible.size(); i < pn; i++) {
            BlockState st = possible.get(i);
            if (matchesAll(st, matchers)) {
                matched.add(st);
            }
        }
        return matched;
    }

    private static void warnSharedFilterOnce(
        String blockId,
        String filter,
        String reason,
        String diagCode,
        String label,
        java.util.Set<String> warned,
        HostDiagRing diag
    ) {
        if (diag == null) {
            return;
        }
        if (warned != null) {
            String dedup = blockId + "|" + filter;
            if (warned.contains(dedup)) {
                return;
            }
            if (warned.size() < MAX_WARNED_KEYS) {
                warned.add(dedup);
            }
        }
        diag.warn(diagCode,
            "Ignoring " + label + " state filter '" + filter + "' on " + blockId + ": " + reason + " (matches 0 states)");
    }

    private static int applyLocked(
        McntExtDir.VanillaBlockLightDef[] defs,
        Path configRoot,
        HostDiagRing diag
    ) {
        int reverted = revertLocked();
        if (suppressedForRemoteVanilla || defs == null || defs.length == 0) {
            return 0;
        }
        TreeMap<String, ArrayList<McntExtDir.VanillaBlockLightDef>> byId = new TreeMap<>();
        for (McntExtDir.VanillaBlockLightDef d : defs) {
            if (d == null) {
                continue;
            }
            String idStr = d.blockId();
            int light = d.light();
            if (!McntExtDir.isValidVanillaBlockId(idStr)
                || light < 0
                || light > McntExtDir.VANILLA_BLOCK_LIGHT_MAX) {
                if (diag != null) {
                    diag.warn("MVBL_INVALID", "Skipping invalid vanilla block light override: " + idStr + "=" + light);
                }
                continue;
            }
            byId.computeIfAbsent(idStr, k -> new ArrayList<>(2)).add(d);
        }
        if (byId.isEmpty()) {
            return 0;
        }
        HashMap<String, Map<String, String>> bcfgCache = new HashMap<>();
        boolean warnedUninstrumented = false;
        int mutatedStates = 0;
        int appliedBlocks = 0;
        for (Map.Entry<String, ArrayList<McntExtDir.VanillaBlockLightDef>> entry : byId.entrySet()) {
            String idStr = entry.getKey();
            ArrayList<McntExtDir.VanillaBlockLightDef> rules = entry.getValue();
            Identifier id = Identifier.tryParse(idStr);
            // BuiltInRegistries.BLOCK is a DefaultedRegistry (returns AIR for missing keys);
            // always check containsKey so an unknown ID never mutates minecraft:air.
            if (id == null || !"minecraft".equals(id.getNamespace()) || !BuiltInRegistries.BLOCK.containsKey(id)) {
                if (diag != null) {
                    diag.warn("MVBL_UNKNOWN_BLOCK", "Skipping unknown vanilla block for light override: " + idStr);
                }
                continue;
            }
            Block block = BuiltInRegistries.BLOCK.getValue(id);
            List<BlockState> possible = block.getStateDefinition().getPossibleStates();
            IdentityHashMap<BlockState, Integer> targets = new IdentityHashMap<>(possible.size());
            for (int ri = 0, rn = rules.size(); ri < rn; ri++) {
                McntExtDir.VanillaBlockLightDef rule = rules.get(ri);
                String filter = rule.stateFilter();
                List<PropMatch<?>> matchers = null;
                if (!filter.isEmpty()) {
                    matchers = compileFilterLocked(idStr, block, filter, diag);
                    if (matchers == null) {
                        continue;
                    }
                }
                Integer lightObj = Integer.valueOf(resolveEntryLightLocked(rule, configRoot, bcfgCache, diag));
                for (int si = 0, sn = possible.size(); si < sn; si++) {
                    BlockState state = possible.get(si);
                    if (matchers == null || matchesAll(state, matchers)) {
                        targets.put(state, lightObj);
                    }
                }
            }
            if (targets.isEmpty()) {
                continue;
            }
            boolean blockApplied = false;
            int maxLight = 0;
            for (int si = 0, sn = possible.size(); si < sn; si++) {
                BlockState state = possible.get(si);
                Integer targetObj = targets.get(state);
                if (targetObj == null) {
                    continue;
                }
                if (!(state instanceof MarrowBlockStateLightAccess acc)) {
                    if (!warnedUninstrumented) {
                        warnedUninstrumented = true;
                        if (diag != null) {
                            diag.warn("MVBL_UNINSTRUMENTED",
                                "BlockStateBase lacks MarrowBlockStateLightAccess; skipping vanilla block light overrides");
                        }
                    }
                    continue;
                }
                int light = targetObj.intValue();
                blockApplied = true;
                if (light > maxLight) {
                    maxLight = light;
                }
                int orig = state.getLightEmission();
                if (orig != light) {
                    ORIGINAL_BY_STATE.putIfAbsent(state, Integer.valueOf(orig));
                    acc.marrow$setLightEmission(light);
                    mutatedStates++;
                }
            }
            if (blockApplied) {
                ACTIVE_BY_ID.put(idStr, Integer.valueOf(maxLight));
                appliedBlocks++;
            }
        }
        if (mutatedStates > 0 || reverted > 0) {
            VarHandle.fullFence();
        }
        return appliedBlocks;
    }

    private static int revertLocked() {
        ACTIVE_BY_ID.clear();
        if (ORIGINAL_BY_STATE.isEmpty()) {
            return 0;
        }
        int restored = 0;
        for (Map.Entry<BlockState, Integer> entry : ORIGINAL_BY_STATE.entrySet()) {
            BlockState state = entry.getKey();
            if (state instanceof MarrowBlockStateLightAccess acc) {
                acc.marrow$setLightEmission(entry.getValue().intValue());
                restored++;
            }
        }
        ORIGINAL_BY_STATE.clear();
        if (restored > 0) {
            VarHandle.fullFence();
        }
        return restored;
    }
}
