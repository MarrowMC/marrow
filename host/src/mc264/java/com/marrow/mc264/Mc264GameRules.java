package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ServerPolicyCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.DataResult;
import java.io.PrintStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleMap;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.SavedDataStorage;

/**
 * Dedicated-server-safe, zero-reflection host support for
 * {@code WorldWrite.set_game_rule(rule_hash, value)}
 * ({@link ServerPolicyCodec#SYNC_OP_SET_GAME_RULE}) and
 * {@code WorldWrite.set_game_rule_default(rule_hash, value)}
 * ({@link ServerPolicyCodec#SYNC_OP_SET_GAME_RULE_DEFAULT}).
 *
 * <p>In Minecraft {@code 26.4.1}, {@link GameRules} is server-wide
 * ({@code ServerLevel.getGameRules()} delegates to {@code MinecraftServer.getGameRules()}) and is
 * persisted via {@link GameRuleMap#TYPE} in {@link SavedDataStorage}.
 *
 * <ul>
 *   <li>{@link #hcSetGameRule} parses {@code value} with {@link GameRule#deserialize(String)}
 *       (enforcing the rule's own Brigadier parser, bounds, and no trailing input) and calls
 *       {@link GameRules#set(GameRule, Object, MinecraftServer)} on the server thread, matching
 *       {@code /gamerule} so {@code MinecraftServer.onGameRuleChanged} notifies clients and levels.</li>
 *   <li>{@link #hcSetGameRuleDefault} maintains per-mod-slot defaults (highest {@code owner_slot}
 *       wins ties) with a single {@code volatile boolean} zero-allocation fast path when empty.
 *       Defaults are applied only to <b>new</b> worlds:
 *       <ul>
 *         <li>Singleplayer {@code CreateWorldScreen}: {@link #applyDefaultsThenSetAll} runs inside
 *             {@code WorldCreationUiState.<init>} before {@code gameRuleOverwrites} are applied, so
 *             the player sees the defaults in the UI and can still change them.</li>
 *         <li>Dedicated server (and any fresh world with empty {@code initialGameRules}):
 *             {@link #computeSavedDataWithDefaults} runs inside {@code MinecraftServer.<init>} and
 *             applies defaults only when {@code storage.get(GameRuleMap.TYPE) == null} (never
 *             overwriting an existing saved world).</li>
 *       </ul>
 *   </li>
 * </ul>
 *
 * <p>Contains zero {@code net.minecraft.client.*} references. Defaults persist across singleplayer
 * world loads when set in {@code on_init} and are cleared on slot disable/quarantine/unload
 * ({@link #clearSlot(int)}), full pack swap, and {@link Mc264Adapter#uninstall()} ({@link #reset()}).
 */
public final class Mc264GameRules {
    /** Maximum valid mod slot index (exclusive), matching runtime {@code MAX_MOD_SLOTS}. */
    static final int MAX_MOD_SLOTS = ServerPolicyCodec.MAX_MOD_SLOTS;
    /** Diagnostic warning code emitted once per invalid or unknown default game-rule hash. */
    public static final String WARN_CODE_INVALID_DEFAULT = "GAME_RULE_DEFAULT_INVALID";
    private static final int MAX_WARNED_HASHES = 512;

    /** Immutable-after-publish merged default map (highest {@code owner_slot} wins per rule). */
    record Snapshot(Map<Long, String> defaults, int totalRules) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), 0);

        boolean isEmpty() {
            return defaults.isEmpty();
        }
    }

    private record RuleIndex(int registrySize, Map<Long, GameRule<?>> byHash) {
        static final RuleIndex EMPTY = new RuleIndex(-1, Map.of());
    }

    private static final Object LOCK = new Object();
    private static final TreeMap<Integer, HashMap<Long, String>> BY_SLOT = new TreeMap<>();
    private static int totalRules;

    private static volatile Snapshot snapshot = Snapshot.EMPTY;
    private static volatile boolean hasAnyDefault;
    private static volatile RuleIndex ruleIndex = RuleIndex.EMPTY;
    private static volatile HostDiagRing testDiag;
    private static final Set<Long> WARNED_HASHES = ConcurrentHashMap.newKeySet();

    private Mc264GameRules() {}

    /** Installs or clears a test-only {@link HostDiagRing} for warning assertions. */
    static void setDiagForTest(HostDiagRing diag) {
        testDiag = diag;
    }

    /** Zero-allocation fast-path check; {@code true} when at least one default rule is active. */
    public static boolean hasAnyDefault() {
        return hasAnyDefault;
    }

    /** Returns the current total number of active {@code (slot, rule_hash)} default entries. */
    static int totalDefaultCount() {
        return snapshot.totalRules();
    }

    /** Returns the winning default string for {@code ruleHash}, or {@code null} when unset. */
    public static String resolveDefault(long ruleHash) {
        if (!hasAnyDefault || ruleHash == 0L) {
            return null;
        }
        return snapshot.defaults().get(ruleHash);
    }

    /** Resolves a registered {@link GameRule} by {@code xxh64("ns:path", 0)} (vanilla or mod). */
    public static GameRule<?> resolveRule(long ruleHash) {
        if (ruleHash == 0L) {
            return null;
        }
        int size = BuiltInRegistries.GAME_RULE.size();
        RuleIndex idx = ruleIndex;
        if (idx.registrySize() != size) {
            HashMap<Long, GameRule<?>> map = new HashMap<>(Math.max(16, size * 2));
            for (GameRule<?> rule : BuiltInRegistries.GAME_RULE) {
                if (rule == null) {
                    continue;
                }
                Identifier id = BuiltInRegistries.GAME_RULE.getKey(rule);
                if (id != null) {
                    map.put(Xxh64.hash(id.toString()), rule);
                }
            }
            idx = new RuleIndex(size, Map.copyOf(map));
            ruleIndex = idx;
        }
        return idx.byHash().get(ruleHash);
    }

    /**
     * Parses {@code rawValue} with {@link GameRule#deserialize(String)} and sets it on
     * {@code rules} (calling {@link GameRules#set(GameRule, Object, MinecraftServer)} when the
     * value changes so {@code onGameRuleChanged} fires). Returns {@code false} when {@code rule}
     * is not enabled in {@code rules} or when {@code rawValue} is rejected by the rule's parser.
     */
    public static <T> boolean applyRuleValue(
        GameRules rules, GameRule<T> rule, String rawValue, MinecraftServer srv
    ) {
        if (rules == null || rule == null || rawValue == null || rawValue.isEmpty()) {
            return false;
        }
        if (rules.availableRules().noneMatch(r -> r == rule)) {
            return false;
        }
        DataResult<T> parsed = rule.deserialize(rawValue);
        if (!parsed.isSuccess()) {
            return false;
        }
        T val = parsed.getOrThrow();
        if (!Objects.equals(rules.get(rule), val)) {
            rules.set(rule, val, srv);
        }
        return true;
    }

    /**
     * Sets (when {@code value} is non-empty) or clears (when {@code value} is empty) one mod
     * slot's new-world default for {@code ruleHash}. Fails closed without altering prior entries
     * on invalid inputs or when per-slot/global caps are reached.
     */
    public static boolean setDefault(int slot, long ruleHash, String value) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || ruleHash == 0L || value == null
            || value.indexOf('\0') >= 0) {
            return false;
        }
        byte[] utf8 = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (!ServerPolicyCodec.isValidGameRuleValueBytes(utf8, 0, utf8.length, true)) {
            return false;
        }
        synchronized (LOCK) {
            HashMap<Long, String> slotMap = BY_SLOT.get(slot);
            if (value.isEmpty()) {
                if (slotMap == null || slotMap.remove(ruleHash) == null) {
                    return true;
                }
                totalRules--;
                if (slotMap.isEmpty()) {
                    BY_SLOT.remove(slot);
                }
                publishLocked();
                return true;
            }
            if (slotMap != null && slotMap.containsKey(ruleHash)) {
                String prev = slotMap.put(ruleHash, value);
                if (!value.equals(prev)) {
                    WARNED_HASHES.remove(ruleHash);
                    publishLocked();
                }
                return true;
            }
            if ((slotMap != null && slotMap.size() >= ServerPolicyCodec.GAME_RULE_DEFAULT_MAX_PER_SLOT)
                || totalRules >= ServerPolicyCodec.GAME_RULE_DEFAULT_MAX_TOTAL) {
                return false;
            }
            if (slotMap == null) {
                slotMap = new HashMap<>();
                BY_SLOT.put(slot, slotMap);
            }
            slotMap.put(ruleHash, value);
            totalRules++;
            WARNED_HASHES.remove(ruleHash);
            publishLocked();
            return true;
        }
    }

    /** Clears all game-rule defaults owned by {@code slot}. */
    public static void clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return;
        }
        synchronized (LOCK) {
            HashMap<Long, String> removed = BY_SLOT.remove(slot);
            if (removed == null || removed.isEmpty()) {
                return;
            }
            totalRules -= removed.size();
            publishLocked();
        }
    }

    /** Clears all game-rule defaults and cached warnings (called on adapter uninstall). */
    public static void reset() {
        synchronized (LOCK) {
            BY_SLOT.clear();
            totalRules = 0;
            hasAnyDefault = false;
            snapshot = Snapshot.EMPTY;
        }
        WARNED_HASHES.clear();
    }

    private static void publishLocked() {
        if (totalRules <= 0 || BY_SLOT.isEmpty()) {
            totalRules = 0;
            hasAnyDefault = false;
            snapshot = Snapshot.EMPTY;
            return;
        }
        HashMap<Long, String> merged = new HashMap<>();
        // BY_SLOT is a TreeMap: ascending slot order so highest owner_slot wins ties.
        for (HashMap<Long, String> slotMap : BY_SLOT.values()) {
            merged.putAll(slotMap);
        }
        snapshot = new Snapshot(Map.copyOf(merged), totalRules);
        hasAnyDefault = true;
    }

    /**
     * Handles {@link ServerPolicyCodec#SYNC_OP_SET_GAME_RULE}
     * ({@code rule_hash:u64@0, val_len:u8@8, val_utf8[1..64]@9 -> ok:u8@0}).
     */
    static int hcSetGameRule(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ServerPolicyCodec.GAME_RULE_SDK_HDR_BYTES
            || inLen > ServerPolicyCodec.GAME_RULE_SDK_MAX_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.GAME_RULE_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        long ruleHash = HostCallCodec.getLe64(in, 0);
        int valLen = in[8] & 0xFF;
        if (ruleHash == 0L || ServerPolicyCodec.GAME_RULE_SDK_HDR_BYTES + valLen != inLen
            || !ServerPolicyCodec.isValidGameRuleValueBytes(in, ServerPolicyCodec.GAME_RULE_SDK_HDR_BYTES, valLen, false)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        String value = Mc264WorldOps.decodeStrictUtf8(in, ServerPolicyCodec.GAME_RULE_SDK_HDR_BYTES, valLen);
        if (value == null) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isRemoteServerSession() || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.GAME_RULE_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.GAME_RULE_RESP_BYTES;
        }
        GameRule<?> rule = resolveRule(ruleHash);
        if (rule == null) {
            return ServerPolicyCodec.GAME_RULE_RESP_BYTES;
        }
        out[0] = applyRuleValue(srv.getGameRules(), rule, value, srv) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.GAME_RULE_RESP_BYTES;
    }

    /**
     * Handles {@link ServerPolicyCodec#SYNC_OP_SET_GAME_RULE_DEFAULT}
     * ({@code owner_slot:u32@0, rule_hash:u64@4, val_len:u8@12, val_utf8[0..64]@13 -> ok:u8@0}).
     * Thread-safe and callable while {@code ad.server()} is {@code null} (during {@code on_init}
     * and {@code on_config_reload}); rejects remote server sessions.
     */
    static int hcSetGameRuleDefault(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ServerPolicyCodec.GAME_RULE_DEFAULT_HC_HDR_BYTES
            || inLen > ServerPolicyCodec.GAME_RULE_DEFAULT_HC_MAX_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.GAME_RULE_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        long ruleHash = HostCallCodec.getLe64(in, 4);
        int valLen = in[12] & 0xFF;
        if (slot < 0 || slot >= MAX_MOD_SLOTS || ruleHash == 0L
            || ServerPolicyCodec.GAME_RULE_DEFAULT_HC_HDR_BYTES + valLen != inLen
            || !ServerPolicyCodec.isValidGameRuleValueBytes(
                in, ServerPolicyCodec.GAME_RULE_DEFAULT_HC_HDR_BYTES, valLen, true)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        String value = Mc264WorldOps.decodeStrictUtf8(
            in, ServerPolicyCodec.GAME_RULE_DEFAULT_HC_HDR_BYTES, valLen);
        if (value == null) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad != null && ad.isRemoteServerSession()) {
            out[0] = 0;
            return ServerPolicyCodec.GAME_RULE_RESP_BYTES;
        }
        out[0] = setDefault(slot, ruleHash, value) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.GAME_RULE_RESP_BYTES;
    }

    /**
     * Redirect target for {@code GameRules.setAll(GameRuleMap, MinecraftServer)} inside
     * {@code WorldCreationUiState.<init>}. Applies mod-registered new-world defaults first so
     * explicit {@code gameRuleOverwrites} (such as test worlds or Re-Create) still win, and the
     * player sees and can freely edit the defaults in {@code CreateWorldScreen}.
     */
    public static void applyDefaultsThenSetAll(
        GameRules rules, GameRuleMap overwrites, MinecraftServer srv
    ) {
        if (hasAnyDefault && rules != null) {
            applyDefaultsToRules(rules);
        }
        if (rules != null) {
            rules.setAll(overwrites, srv);
        }
    }

    /**
     * Redirect target for {@link SavedDataStorage#computeIfAbsent(SavedDataType)} inside
     * {@code MinecraftServer.<init>}. Only intercepts {@link GameRuleMap#TYPE} when at least one
     * default is registered, and applies defaults only when no saved {@code game_rules} data exists
     * yet and {@code initialGameRules} is empty (preserving existing saved worlds and
     * {@code CreateWorldScreen} player choices).
     */
    @SuppressWarnings("unchecked")
    public static <T extends SavedData> T computeSavedDataWithDefaults(
        SavedDataStorage storage, SavedDataType<T> type, Optional<?> initialGameRules
    ) {
        if (!hasAnyDefault || type != GameRuleMap.TYPE) {
            return storage.computeIfAbsent(type);
        }
        GameRuleMap existing = storage.get(GameRuleMap.TYPE);
        if (existing != null) {
            return (T) existing;
        }
        GameRuleMap fresh = storage.computeIfAbsent(GameRuleMap.TYPE);
        if (initialGameRules == null || initialGameRules.isEmpty()) {
            applyDefaultsToMap(fresh);
        }
        return (T) fresh;
    }

    /** Applies all active defaults to a newly constructed {@link GameRules} instance (no server). */
    public static void applyDefaultsToRules(GameRules rules) {
        if (!hasAnyDefault || rules == null || isRemoteSession()) {
            return;
        }
        Snapshot s = snapshot;
        for (Map.Entry<Long, String> e : s.defaults().entrySet()) {
            long hash = e.getKey();
            String raw = e.getValue();
            GameRule<?> rule = resolveRule(hash);
            if (rule == null) {
                warnOnce(hash, "unknown game rule hash 0x" + Long.toHexString(hash) + ", skipping");
                continue;
            }
            if (rules.availableRules().noneMatch(r -> r == rule)) {
                // Disabled by the world's active FeatureFlagSet; skip silently.
                continue;
            }
            applyDefaultToRulesTyped(rules, rule, hash, raw);
        }
    }

    /** Applies all active defaults to a freshly created (unsaved) {@link GameRuleMap}. */
    public static void applyDefaultsToMap(GameRuleMap map) {
        if (!hasAnyDefault || map == null || isRemoteSession()) {
            return;
        }
        Snapshot s = snapshot;
        for (Map.Entry<Long, String> e : s.defaults().entrySet()) {
            long hash = e.getKey();
            String raw = e.getValue();
            GameRule<?> rule = resolveRule(hash);
            if (rule == null) {
                warnOnce(hash, "unknown game rule hash 0x" + Long.toHexString(hash) + ", skipping");
                continue;
            }
            applyDefaultToMapTyped(map, rule, hash, raw);
        }
    }

    private static <T> void applyDefaultToRulesTyped(
        GameRules rules, GameRule<T> rule, long hash, String raw
    ) {
        DataResult<T> parsed = rule.deserialize(raw);
        if (!parsed.isSuccess()) {
            warnOnce(hash, "invalid value '" + raw + "' for " + rule.getIdentifierWithFallback() + ", skipping");
            return;
        }
        rules.set(rule, parsed.getOrThrow(), null);
    }

    private static <T> void applyDefaultToMapTyped(
        GameRuleMap map, GameRule<T> rule, long hash, String raw
    ) {
        DataResult<T> parsed = rule.deserialize(raw);
        if (!parsed.isSuccess()) {
            warnOnce(hash, "invalid value '" + raw + "' for " + rule.getIdentifierWithFallback() + ", skipping");
            return;
        }
        map.set(rule, parsed.getOrThrow());
    }

    private static boolean isRemoteSession() {
        Mc264Adapter ad = Mc264Adapter.active();
        return ad != null && ad.isRemoteServerSession();
    }

    private static void warnOnce(long ruleHash, String reason) {
        if (WARNED_HASHES.size() >= MAX_WARNED_HASHES && !WARNED_HASHES.contains(ruleHash)) {
            return;
        }
        if (!WARNED_HASHES.add(ruleHash)) {
            return;
        }
        String msg = "WorldWrite.set_game_rule_default: " + reason;
        HostDiagRing diag = testDiag;
        if (diag == null) {
            Mc264Adapter ad = Mc264Adapter.active();
            if (ad != null && ad.runtime() != null) {
                diag = ad.runtime().diagnostics();
            }
        }
        if (diag != null) {
            diag.warn(WARN_CODE_INVALID_DEFAULT, msg);
        } else {
            PrintStream err = System.err;
            if (err != null) {
                err.println("[Marrow WARN] " + WARN_CODE_INVALID_DEFAULT + ": " + msg);
            }
        }
    }
}
