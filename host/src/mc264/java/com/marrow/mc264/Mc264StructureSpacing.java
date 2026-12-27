package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.WorldGenCodec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import java.io.PrintStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;

/**
 * Dedicated-server-safe, lock-free-on-read, per-mod-slot-owned structure-set overrides for
 * {@code WorldWrite.set_structure_spacing(set_hash, factor)}
 * ({@link WorldGenCodec#SYNC_OP_SET_STRUCTURE_SPACING}),
 * {@code WorldWrite.set_structure_enabled(set_hash, enabled)}
 * ({@link WorldGenCodec#SYNC_OP_SET_STRUCTURE_ENABLED}), and
 * {@code WorldWrite.set_structure_salt(set_hash, salt)}
 * ({@link WorldGenCodec#SYNC_OP_SET_STRUCTURE_SALT}).
 *
 * <p>In Minecraft {@code 26.4.1}, {@link Registries#STRUCTURE_SET} belongs to
 * {@code RegistryDataLoader.WORLD_REGISTRIES} and is decoded concurrently on
 * {@code Worker-Main-*} threads via {@code ResourceManagerRegistryLoadTask} and
 * {@code ParallelMapTransform.schedule} (already redirected to
 * {@link MarrowRecipeConditions#loadRegistryResource}) before {@code MinecraftServer} exists,
 * after {@code on_init} has run on both dedicated servers and singleplayer clients.
 *
 * <p>Overrides operate on a shallow copy of the parsed {@link JsonObject} right before
 * {@code StructureSet.DIRECT_CODEC} decodes it, avoiding reflection on
 * {@code AbstractSpreadingStructurePlacement}'s {@code protected} getters while preserving all
 * other placement fields. Disabling a set replaces {@code "structures"} with {@code []}, which
 * {@code StructureSet.DIRECT_CODEC} accepts and {@code ChunkGeneratorStructureState} excludes via
 * {@code hasBiomesForStructureSet} (so {@code /locate} immediately reports none and
 * {@code ConcentricRingsStructurePlacement} skips ring generation while keeping
 * {@code Registries.STRUCTURE_SET} holders bound for {@code exclusion_zone} references).
 *
 * <p>Reads check a single {@code volatile boolean} fast path and an immutable {@code volatile}
 * {@link Snapshot}, so background workers never acquire locks or call into Blood. Rules are
 * preserved across singleplayer world loads when registered in {@code on_init} and cleared on slot
 * disable/quarantine/unload ({@link #clearSlot(int)}), full pack swap, and
 * {@link Mc264Adapter#uninstall()} ({@link #reset()}).
 */
public final class Mc264StructureSpacing {
    /** Maximum valid mod slot index (exclusive), matching runtime {@code MAX_MOD_SLOTS}. */
    static final int MAX_MOD_SLOTS = 1024;
    /** Diagnostic warning code emitted once per structure set ID when an override fails closed. */
    public static final String WARN_CODE_INVALID = "STRUCTURE_SPACING_INVALID";
    /** Minimum {@code RandomSpreadStructurePlacement.spacing} preserving {@code spacing > separation >= 0}. */
    public static final int RANDOM_SPREAD_MIN_SPACING = 1;
    /** Maximum {@code RandomSpreadStructurePlacement.spacing} ({@code Codec.intRange(0, 4096)}). */
    public static final int RANDOM_SPREAD_MAX_SPACING = 4096;
    /** Maximum {@code ConcentricRingsStructurePlacement.distance} ({@code Codec.intRange(0, 1023)}). */
    public static final int CONCENTRIC_RINGS_MAX_DISTANCE = 1023;
    private static final int MAX_WARNED_IDS = 1024;

    /** Immutable-after-publish merged override snapshot (highest {@code owner_slot} wins per key). */
    record Snapshot(
        Map<Long, Float> specific,
        boolean hasDefault,
        float defaultFactor,
        int totalRules,
        Map<Long, Boolean> enabledSpecific,
        boolean defaultDisabled,
        boolean hasAnyDisable,
        int totalEnabledRules,
        Map<Long, Integer> salts,
        int totalSaltRules
    ) {
        static final Snapshot EMPTY = new Snapshot(
            Map.of(), false, 1.0f, 0,
            Map.of(), false, false, 0,
            Map.of(), 0
        );

        boolean isEmpty() {
            return !hasDefault && specific.isEmpty() && !hasAnyDisable && salts.isEmpty();
        }
    }

    private static final Object LOCK = new Object();
    private static final TreeMap<Integer, HashMap<Long, Float>> BY_SLOT = new TreeMap<>();
    private static final TreeMap<Integer, HashMap<Long, Boolean>> ENABLED_BY_SLOT = new TreeMap<>();
    private static final TreeMap<Integer, HashMap<Long, Integer>> SALT_BY_SLOT = new TreeMap<>();
    private static int totalRules;
    private static int totalEnabledRules;
    private static int totalSaltRules;

    private static volatile Snapshot snapshot = Snapshot.EMPTY;
    private static volatile boolean hasAnyRule;
    private static volatile HostDiagRing testDiag;
    private static final Set<String> WARNED_IDS = ConcurrentHashMap.newKeySet();

    private Mc264StructureSpacing() {}

    /** Installs or clears a test-only {@link HostDiagRing} for warning assertions. */
    static void setDiagForTest(HostDiagRing diag) {
        testDiag = diag;
    }

    /** Zero-allocation fast-path check; {@code true} when at least one override is active. */
    public static boolean hasAny() {
        return hasAnyRule;
    }

    /** Returns {@code true} when {@code key} targets {@link Registries#STRUCTURE_SET}. */
    public static boolean isStructureSetKey(ResourceKey<?> key) {
        return key != null && Registries.STRUCTURE_SET.identifier().equals(key.registry());
    }

    /** Returns the current total number of active {@code (slot, set_hash)} spacing rules. */
    static int totalRuleCount() {
        return snapshot.totalRules();
    }

    /** Returns the current total number of active {@code (slot, set_hash)} enabled rules. */
    static int totalEnabledRuleCount() {
        return snapshot.totalEnabledRules();
    }

    /** Returns the current total number of active {@code (slot, set_hash)} salt rules. */
    static int totalSaltRuleCount() {
        return snapshot.totalSaltRules();
    }

    /** Returns the current immutable {@link Snapshot} for tests. */
    static Snapshot snapshot() {
        return snapshot;
    }

    /**
     * Resolves the winning positive scale factor for {@code setHash} ({@code xxh64("ns:path", 0)}),
     * or {@link Float#NaN} when no rule applies. Specific {@code setHash} rules win over {@code 0}
     * (all sets); ties within a tier choose the highest {@code owner_slot}.
     */
    public static float resolveFactor(long setHash) {
        if (!hasAnyRule) {
            return Float.NaN;
        }
        Snapshot s = snapshot;
        if (setHash != 0L) {
            Float sp = s.specific().get(setHash);
            if (sp != null) {
                return sp;
            }
        }
        return s.hasDefault() ? s.defaultFactor() : Float.NaN;
    }

    /**
     * Returns {@code true} when {@code setHash} is currently disabled by an active
     * {@code WorldWrite.set_structure_enabled} rule. Specific {@code setHash} rules win over
     * {@code 0} (all sets); ties within a tier choose the highest {@code owner_slot}.
     */
    public static boolean isDisabled(long setHash) {
        if (!hasAnyRule) {
            return false;
        }
        Snapshot s = snapshot;
        if (!s.hasAnyDisable()) {
            return false;
        }
        if (setHash != 0L) {
            Boolean sp = s.enabledSpecific().get(setHash);
            if (sp != null) {
                return !sp.booleanValue();
            }
        }
        return s.defaultDisabled();
    }

    /**
     * Resolves the winning non-negative salt override for {@code setHash}, or {@code -1} when no
     * salt rule applies. Ties choose the highest {@code owner_slot}.
     */
    public static int resolveSalt(long setHash) {
        if (!hasAnyRule || setHash == 0L) {
            return -1;
        }
        Integer v = snapshot.salts().get(setHash);
        return v != null ? v.intValue() : -1;
    }

    /** Scales {@code RandomSpreadStructurePlacement.spacing}, clamped to {@code 1..4096}. */
    public static int scaleSpacing(int spacing, float factor) {
        long scaled = Math.round((double) spacing * (double) factor);
        if (scaled < RANDOM_SPREAD_MIN_SPACING) {
            return RANDOM_SPREAD_MIN_SPACING;
        }
        if (scaled > RANDOM_SPREAD_MAX_SPACING) {
            return RANDOM_SPREAD_MAX_SPACING;
        }
        return (int) scaled;
    }

    /**
     * Scales {@code RandomSpreadStructurePlacement.separation}, clamped to
     * {@code 0..(newSpacing - 1)} so {@code spacing > separation >= 0} always holds.
     */
    public static int scaleSeparation(int separation, float factor, int newSpacing) {
        int maxSep = Math.max(0, newSpacing - 1);
        long scaled = Math.round((double) separation * (double) factor);
        if (scaled < 0L) {
            return 0;
        }
        if (scaled > maxSep) {
            return maxSep;
        }
        return (int) scaled;
    }

    /**
     * Scales {@code ConcentricRingsStructurePlacement.distance}, clamped to {@code 0..1023}
     * (preserving {@code 0} when originally {@code 0}, otherwise keeping at least {@code 1}).
     */
    public static int scaleConcentricDistance(int distance, float factor) {
        if (distance <= 0) {
            return 0;
        }
        long scaled = Math.round((double) distance * (double) factor);
        if (scaled < 1L) {
            return 1;
        }
        if (scaled > CONCENTRIC_RINGS_MAX_DISTANCE) {
            return CONCENTRIC_RINGS_MAX_DISTANCE;
        }
        return (int) scaled;
    }

    /**
     * Sets (when {@code 0 < factor <= 4096}) or removes (when finite {@code factor <= 0}) one mod
     * slot's spacing rule for {@code setHash} ({@code 0} = all structure sets). Fails closed
     * without changing prior rules on invalid inputs or when per-slot/total caps are full.
     */
    public static boolean setRule(int slot, long setHash, float factor) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || !WorldGenCodec.isValidStructureSpacingFactor(factor)) {
            return false;
        }
        synchronized (LOCK) {
            HashMap<Long, Float> slotMap = BY_SLOT.get(slot);
            if (factor <= 0.0f) {
                if (slotMap == null || slotMap.remove(setHash) == null) {
                    return true;
                }
                totalRules--;
                if (slotMap.isEmpty()) {
                    BY_SLOT.remove(slot);
                }
                publishLocked();
                return true;
            }
            if (slotMap != null && slotMap.containsKey(setHash)) {
                Float prev = slotMap.put(setHash, factor);
                if (prev == null || Float.floatToRawIntBits(prev) != Float.floatToRawIntBits(factor)) {
                    publishLocked();
                }
                return true;
            }
            if ((slotMap != null && slotMap.size() >= WorldGenCodec.STRUCTURE_SPACING_MAX_PER_SLOT)
                || totalRules >= WorldGenCodec.STRUCTURE_SPACING_MAX_TOTAL) {
                return false;
            }
            if (slotMap == null) {
                slotMap = new HashMap<>();
                BY_SLOT.put(slot, slotMap);
            }
            slotMap.put(setHash, factor);
            totalRules++;
            publishLocked();
            return true;
        }
    }

    /**
     * Sets or clears one mod slot's enabled override for {@code setHash} ({@code 0} = all sets).
     * <ul>
     *   <li>{@code enabled == false}: disables {@code setHash} (or all sets when {@code 0}).</li>
     *   <li>{@code setHash == 0 && enabled == true}: removes this slot's wildcard disable rule (and
     *       prunes stored {@code true} exemptions when no wildcard disable rule remains).</li>
     *   <li>{@code setHash != 0 && enabled == true}: stores an explicit {@code true} exemption when
     *       any slot has an active {@code 0 -> false} wildcard; otherwise removes this slot's rule
     *       for {@code setHash}.</li>
     * </ul>
     */
    public static boolean setEnabled(int slot, long setHash, boolean enabled) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return false;
        }
        synchronized (LOCK) {
            HashMap<Long, Boolean> slotMap = ENABLED_BY_SLOT.get(slot);
            if (enabled && (setHash == 0L || !hasAnyWildcardDisableLocked())) {
                if (slotMap == null || slotMap.remove(setHash) == null) {
                    return true;
                }
                totalEnabledRules--;
                if (slotMap.isEmpty()) {
                    ENABLED_BY_SLOT.remove(slot);
                }
                if (setHash == 0L && !hasAnyWildcardDisableLocked()) {
                    pruneEnabledExemptionsLocked();
                }
                publishLocked();
                return true;
            }
            if (slotMap != null && slotMap.containsKey(setHash)) {
                Boolean prev = slotMap.put(setHash, Boolean.valueOf(enabled));
                if (prev == null || prev.booleanValue() != enabled) {
                    publishLocked();
                }
                return true;
            }
            if ((slotMap != null && slotMap.size() >= WorldGenCodec.STRUCTURE_SPACING_MAX_PER_SLOT)
                || totalEnabledRules >= WorldGenCodec.STRUCTURE_SPACING_MAX_TOTAL) {
                return false;
            }
            if (slotMap == null) {
                slotMap = new HashMap<>();
                ENABLED_BY_SLOT.put(slot, slotMap);
            }
            slotMap.put(setHash, Boolean.valueOf(enabled));
            totalEnabledRules++;
            publishLocked();
            return true;
        }
    }

    /**
     * Sets (when {@code salt >= 0}) or removes (when {@code salt < 0}) one mod slot's placement
     * salt override for a specific structure set ({@code setHash != 0}).
     */
    public static boolean setSalt(int slot, long setHash, int salt) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || setHash == 0L) {
            return false;
        }
        synchronized (LOCK) {
            HashMap<Long, Integer> slotMap = SALT_BY_SLOT.get(slot);
            if (salt < 0) {
                if (slotMap == null || slotMap.remove(setHash) == null) {
                    return true;
                }
                totalSaltRules--;
                if (slotMap.isEmpty()) {
                    SALT_BY_SLOT.remove(slot);
                }
                publishLocked();
                return true;
            }
            if (slotMap != null && slotMap.containsKey(setHash)) {
                Integer prev = slotMap.put(setHash, Integer.valueOf(salt));
                if (prev == null || prev.intValue() != salt) {
                    publishLocked();
                }
                return true;
            }
            if ((slotMap != null && slotMap.size() >= WorldGenCodec.STRUCTURE_SPACING_MAX_PER_SLOT)
                || totalSaltRules >= WorldGenCodec.STRUCTURE_SPACING_MAX_TOTAL) {
                return false;
            }
            if (slotMap == null) {
                slotMap = new HashMap<>();
                SALT_BY_SLOT.put(slot, slotMap);
            }
            slotMap.put(setHash, Integer.valueOf(salt));
            totalSaltRules++;
            publishLocked();
            return true;
        }
    }

    /** Clears all structure-set spacing, enabled, and salt rules owned by {@code slot}. */
    public static void clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return;
        }
        synchronized (LOCK) {
            boolean changed = false;
            HashMap<Long, Float> rSp = BY_SLOT.remove(slot);
            if (rSp != null && !rSp.isEmpty()) {
                totalRules -= rSp.size();
                changed = true;
            }
            HashMap<Long, Boolean> rEn = ENABLED_BY_SLOT.remove(slot);
            if (rEn != null && !rEn.isEmpty()) {
                totalEnabledRules -= rEn.size();
                if (!hasAnyWildcardDisableLocked()) {
                    pruneEnabledExemptionsLocked();
                }
                changed = true;
            }
            HashMap<Long, Integer> rSa = SALT_BY_SLOT.remove(slot);
            if (rSa != null && !rSa.isEmpty()) {
                totalSaltRules -= rSa.size();
                changed = true;
            }
            if (changed) {
                publishLocked();
            }
        }
    }

    /** Clears all structure-set rules and recorded warning IDs (called on adapter uninstall). */
    public static void reset() {
        synchronized (LOCK) {
            BY_SLOT.clear();
            ENABLED_BY_SLOT.clear();
            SALT_BY_SLOT.clear();
            totalRules = 0;
            totalEnabledRules = 0;
            totalSaltRules = 0;
            hasAnyRule = false;
            snapshot = Snapshot.EMPTY;
        }
        WARNED_IDS.clear();
    }

    private static boolean hasAnyWildcardDisableLocked() {
        for (HashMap<Long, Boolean> slotMap : ENABLED_BY_SLOT.values()) {
            if (Boolean.FALSE.equals(slotMap.get(0L))) {
                return true;
            }
        }
        return false;
    }

    private static void pruneEnabledExemptionsLocked() {
        Iterator<Map.Entry<Integer, HashMap<Long, Boolean>>> sit = ENABLED_BY_SLOT.entrySet().iterator();
        while (sit.hasNext()) {
            HashMap<Long, Boolean> slotMap = sit.next().getValue();
            Iterator<Map.Entry<Long, Boolean>> eit = slotMap.entrySet().iterator();
            while (eit.hasNext()) {
                if (Boolean.TRUE.equals(eit.next().getValue())) {
                    eit.remove();
                    totalEnabledRules--;
                }
            }
            if (slotMap.isEmpty()) {
                sit.remove();
            }
        }
    }

    private static void publishLocked() {
        if (BY_SLOT.isEmpty() && ENABLED_BY_SLOT.isEmpty() && SALT_BY_SLOT.isEmpty()) {
            totalRules = 0;
            totalEnabledRules = 0;
            totalSaltRules = 0;
            hasAnyRule = false;
            snapshot = Snapshot.EMPTY;
            return;
        }
        HashMap<Long, Float> merged = new HashMap<>();
        boolean hasDef = false;
        float defFactor = 1.0f;
        for (HashMap<Long, Float> slotMap : BY_SLOT.values()) {
            for (Map.Entry<Long, Float> e : slotMap.entrySet()) {
                long key = e.getKey();
                float val = e.getValue();
                if (key == 0L) {
                    hasDef = true;
                    defFactor = val;
                } else {
                    merged.put(key, val);
                }
            }
        }
        HashMap<Long, Boolean> mergedEn = new HashMap<>();
        boolean defDisabled = false;
        for (HashMap<Long, Boolean> slotMap : ENABLED_BY_SLOT.values()) {
            for (Map.Entry<Long, Boolean> e : slotMap.entrySet()) {
                long key = e.getKey();
                Boolean val = e.getValue();
                if (key == 0L) {
                    if (Boolean.FALSE.equals(val)) {
                        defDisabled = true;
                    }
                } else {
                    mergedEn.put(key, val);
                }
            }
        }
        boolean anyDisable = defDisabled || mergedEn.containsValue(Boolean.FALSE);
        HashMap<Long, Integer> mergedSalt = new HashMap<>();
        for (HashMap<Long, Integer> slotMap : SALT_BY_SLOT.values()) {
            mergedSalt.putAll(slotMap);
        }
        Snapshot next = new Snapshot(
            Map.copyOf(merged), hasDef, defFactor, totalRules,
            Map.copyOf(mergedEn), defDisabled, anyDisable, totalEnabledRules,
            Map.copyOf(mergedSalt), totalSaltRules
        );
        snapshot = next;
        hasAnyRule = !next.isEmpty();
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_SET_STRUCTURE_SPACING}
     * ({@code owner_slot:u32@0, set_hash:u64@4, factor_bits:u32@12 -> ok:u8@0}).
     */
    static int hcSetStructureSpacing(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WorldGenCodec.STRUCTURE_SPACING_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < WorldGenCodec.STRUCTURE_SPACING_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        long setHash = HostCallCodec.getLe64(in, 4);
        float factor = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        if (slot < 0 || slot >= MAX_MOD_SLOTS || !WorldGenCodec.isValidStructureSpacingFactor(factor)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad != null && ad.isRemoteServerSession()) {
            out[0] = 0;
            return WorldGenCodec.STRUCTURE_SPACING_RESP_BYTES;
        }
        out[0] = setRule(slot, setHash, factor) ? (byte) 1 : (byte) 0;
        return WorldGenCodec.STRUCTURE_SPACING_RESP_BYTES;
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_SET_STRUCTURE_ENABLED}
     * ({@code owner_slot:u32@0, set_hash:u64@4, enabled:u8@12 -> ok:u8@0}).
     */
    static int hcSetStructureEnabled(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WorldGenCodec.STRUCTURE_ENABLED_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < WorldGenCodec.STRUCTURE_SPACING_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        long setHash = HostCallCodec.getLe64(in, 4);
        int en = in[12] & 0xFF;
        if (slot < 0 || slot >= MAX_MOD_SLOTS || en > 1) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad != null && ad.isRemoteServerSession()) {
            out[0] = 0;
            return WorldGenCodec.STRUCTURE_SPACING_RESP_BYTES;
        }
        out[0] = setEnabled(slot, setHash, en == 1) ? (byte) 1 : (byte) 0;
        return WorldGenCodec.STRUCTURE_SPACING_RESP_BYTES;
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_SET_STRUCTURE_SALT}
     * ({@code owner_slot:u32@0, set_hash:u64@4, salt:i32@12 -> ok:u8@0}).
     */
    static int hcSetStructureSalt(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WorldGenCodec.STRUCTURE_SALT_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < WorldGenCodec.STRUCTURE_SPACING_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        long setHash = HostCallCodec.getLe64(in, 4);
        int salt = HostCallCodec.getLe32(in, 12);
        if (slot < 0 || slot >= MAX_MOD_SLOTS || setHash == 0L) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad != null && ad.isRemoteServerSession()) {
            out[0] = 0;
            return WorldGenCodec.STRUCTURE_SPACING_RESP_BYTES;
        }
        out[0] = setSalt(slot, setHash, salt) ? (byte) 1 : (byte) 0;
        return WorldGenCodec.STRUCTURE_SPACING_RESP_BYTES;
    }

    /**
     * Decodes a registry element JSON, applying any active structure-set override when {@code key}
     * is in {@link Registries#STRUCTURE_SET}. If the transformed JSON fails to decode, logs one
     * {@link #WARN_CODE_INVALID} warning for the set ID and decodes the original JSON instead.
     */
    public static <A> DataResult<A> parseStructureSet(
        Decoder<A> decoder,
        DynamicOps<JsonElement> ops,
        JsonElement original,
        ResourceKey<?> key
    ) {
        if (!hasAnyRule || !isStructureSetKey(key)) {
            return decoder.parse(ops, original);
        }
        Identifier id = key.identifier();
        JsonElement transformed = transformJson(id, original);
        if (transformed == original) {
            return decoder.parse(ops, original);
        }
        DataResult<A> res = decoder.parse(ops, transformed);
        if (res.isSuccess()) {
            return res;
        }
        String err = res.error().map(DataResult.Error::message).orElse("decode error");
        warnOnce(id.toString(), "transformed structure set failed to decode, keeping original: " + err);
        return decoder.parse(ops, original);
    }

    /**
     * Returns a shallow-copied {@link JsonObject} with active structure-set overrides applied to
     * {@code setId}, or {@code original} unchanged when no override modifies it.
     */
    public static JsonElement transformJson(Identifier setId, JsonElement original) {
        if (!hasAnyRule || setId == null || original == null) {
            return original;
        }
        return transformJsonForId(setId.toString(), original);
    }

    /** Package-private string-keyed entry point (avoids {@code Identifier.<clinit>} on compile-only CP tests). */
    static JsonElement transformJsonForId(String idStr, JsonElement original) {
        if (!hasAnyRule || idStr == null || original == null) {
            return original;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad != null && ad.isRemoteServerSession()) {
            return original;
        }
        long hash = ComponentInternBridge.xxh64(idStr);
        boolean disabled = isDisabled(hash);
        float factor = resolveFactor(hash);
        int salt = resolveSalt(hash);
        boolean wantScale = Float.isFinite(factor) && factor > 0.0f && factor != 1.0f;
        boolean wantSalt = salt >= 0;
        if (!disabled && !wantScale && !wantSalt) {
            return original;
        }
        if (!(original instanceof JsonObject root)) {
            warnOnce(idStr, "root JSON is not an object, keeping original");
            return original;
        }
        if (disabled) {
            JsonElement existing = root.get("structures");
            if (existing instanceof JsonArray arr && arr.isEmpty()) {
                return original;
            }
            JsonObject rCopy = shallowCopy(root);
            rCopy.add("structures", new JsonArray());
            return rCopy;
        }
        JsonElement pEl = root.get("placement");
        if (!(pEl instanceof JsonObject placement)) {
            warnOnce(idStr, "missing or non-object 'placement', keeping original");
            return original;
        }
        JsonElement tEl = placement.get("type");
        if (!(tEl instanceof JsonPrimitive tp) || !tp.isString()) {
            warnOnce(idStr, "missing or non-string 'placement.type', keeping original");
            return original;
        }
        String type = tp.getAsString();
        boolean isRandom = "minecraft:random_spread".equals(type) || "random_spread".equals(type);
        boolean isConcentric = "minecraft:concentric_rings".equals(type) || "concentric_rings".equals(type);
        if (!isRandom && !isConcentric) {
            return original;
        }
        JsonObject pCopy = null;
        if (wantScale && isRandom) {
            int spacing = readExactInt(placement.get("spacing"), 0, RANDOM_SPREAD_MAX_SPACING);
            int separation = readExactInt(placement.get("separation"), 0, RANDOM_SPREAD_MAX_SPACING);
            if (spacing < 0 || separation < 0 || spacing <= separation) {
                warnOnce(idStr, "invalid random_spread spacing/separation, keeping original");
                if (!wantSalt) {
                    return original;
                }
            } else {
                int newSpacing = scaleSpacing(spacing, factor);
                int newSeparation = scaleSeparation(separation, factor, newSpacing);
                if (newSpacing != spacing || newSeparation != separation) {
                    pCopy = shallowCopy(placement);
                    pCopy.addProperty("spacing", newSpacing);
                    pCopy.addProperty("separation", newSeparation);
                }
            }
        } else if (wantScale) {
            int distance = readExactInt(placement.get("distance"), 0, CONCENTRIC_RINGS_MAX_DISTANCE);
            if (distance < 0) {
                warnOnce(idStr, "invalid concentric_rings distance, keeping original");
                if (!wantSalt) {
                    return original;
                }
            } else {
                int newDistance = scaleConcentricDistance(distance, factor);
                if (newDistance != distance) {
                    pCopy = shallowCopy(placement);
                    pCopy.addProperty("distance", newDistance);
                }
            }
        }
        if (wantSalt) {
            int curSalt = readExactInt(placement.get("salt"), 0, Integer.MAX_VALUE);
            if (curSalt != salt) {
                if (pCopy == null) {
                    pCopy = shallowCopy(placement);
                }
                pCopy.addProperty("salt", salt);
            }
        }
        if (pCopy == null) {
            return original;
        }
        JsonObject rCopy = shallowCopy(root);
        rCopy.add("placement", pCopy);
        return rCopy;
    }

    private static int readExactInt(JsonElement el, int min, int max) {
        if (!(el instanceof JsonPrimitive p) || !p.isNumber()) {
            return -1;
        }
        try {
            double d = p.getAsDouble();
            if (!Double.isFinite(d) || d != Math.rint(d) || d < min || d > max) {
                return -1;
            }
            return (int) d;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static JsonObject shallowCopy(JsonObject src) {
        JsonObject dst = new JsonObject();
        for (Map.Entry<String, JsonElement> e : src.entrySet()) {
            dst.add(e.getKey(), e.getValue());
        }
        return dst;
    }

    private static void warnOnce(String setId, String reason) {
        if (WARNED_IDS.size() >= MAX_WARNED_IDS && !WARNED_IDS.contains(setId)) {
            return;
        }
        if (!WARNED_IDS.add(setId)) {
            return;
        }
        String msg = "WorldWrite.set_structure_spacing: " + setId + ": " + reason;
        HostDiagRing diag = testDiag;
        if (diag == null) {
            Mc264Adapter ad = Mc264Adapter.active();
            if (ad != null && ad.runtime() != null) {
                diag = ad.runtime().diagnostics();
            }
        }
        if (diag != null) {
            diag.warn(WARN_CODE_INVALID, msg);
        } else {
            PrintStream err = System.err;
            if (err != null) {
                err.println("[Marrow WARN] " + WARN_CODE_INVALID + ": " + msg);
            }
        }
    }
}
