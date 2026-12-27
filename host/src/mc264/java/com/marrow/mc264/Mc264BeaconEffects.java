package com.marrow.mc264;

import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;

/**
 * Dedicated-server-safe runtime registry for {@code MEXT}/{@code MBEF} v1 extra beacon-menu effects
 * ({@code ContentPackBuilder.add_beacon_effect}).
 *
 * <p>Uses zero reflection: {@code Mc264Hooks} redirects {@code BeaconBlockEntity.filterEffect},
 * {@code loadEffect}, {@code getRequiredLevelsFor}, and client-only {@code BeaconScreen.init}'s
 * {@code List.get} lookup against an immutable copy-on-write {@link Snapshot}. When no {@code MBEF}
 * entries are active (or when suppressed on an unmodded remote server), every hook exits through a
 * single {@code volatile boolean} check with zero allocation and exact vanilla behavior.
 */
public final class Mc264BeaconEffects {
    private static final int TIER_COUNT = 4;

    private record Snapshot(
        List<List<Holder<MobEffect>>> tiers,
        int[] tierSizes,
        Set<Holder<MobEffect>> extraValid,
        Map<Holder<MobEffect>, Integer> extraLevels
    ) {
        static final Snapshot EMPTY = new Snapshot(
            List.of(), new int[0], Collections.emptySet(), Collections.emptyMap()
        );
    }

    private static volatile boolean hasAny;
    private static volatile boolean suppressedForRemoteVanilla;
    private static volatile Snapshot snapshot = Snapshot.EMPTY;
    private static final Set<String> WARNED_MISSING = ConcurrentHashMap.newKeySet();

    private Mc264BeaconEffects() {}

    /** Returns {@code true} when at least one extra {@code MBEF} beacon effect is currently active. */
    public static boolean isActive() {
        return hasAny;
    }

    /** Returns {@code true} when local {@code MBEF} entries are suppressed for a remote vanilla server. */
    public static boolean isSuppressedForRemoteVanilla() {
        return suppressedForRemoteVanilla;
    }

    /** Sets the remote-vanilla suppression flag without immediately re-applying definitions. */
    public static void setSuppressedForRemoteVanilla(boolean suppressed) {
        suppressedForRemoteVanilla = suppressed;
    }

    /** Suppresses local {@code MBEF} entries while connected to a remote server without a Marrow pack. */
    public static synchronized boolean suppressForRemoteVanilla() {
        suppressedForRemoteVanilla = true;
        return revertToVanilla() > 0;
    }

    /** Clears remote-vanilla suppression and re-applies {@code defs}. */
    public static synchronized int clearRemoteVanillaSuppression(
        McntExtDir.BeaconEffectDef[] defs, HostDiagRing diag
    ) {
        suppressedForRemoteVanilla = false;
        return apply(defs, diag);
    }

    /**
     * Resolves {@code defs} against {@link BuiltInRegistries#MOB_EFFECT} and publishes a fresh
     * immutable snapshot (vanilla effects first, then added effects sorted by {@code effectId}).
     * Unresolved IDs are warned once ({@code MBEF_EFFECT}) and skipped without throwing.
     *
     * @return number of extra beacon effects activated
     */
    public static synchronized int apply(McntExtDir.BeaconEffectDef[] defs, HostDiagRing diag) {
        if (suppressedForRemoteVanilla || defs == null || defs.length == 0) {
            revertToVanilla();
            return 0;
        }
        List<List<Holder<MobEffect>>> vanilla = BeaconBlockEntity.BEACON_EFFECTS;
        if (vanilla == null || vanilla.size() < TIER_COUNT) {
            revertToVanilla();
            return 0;
        }
        HashSet<Holder<MobEffect>> vanillaSet = new HashSet<>();
        ArrayList<ArrayList<Holder<MobEffect>>> merged = new ArrayList<>(TIER_COUNT);
        for (int t = 0; t < TIER_COUNT; t++) {
            List<Holder<MobEffect>> vt = vanilla.get(t);
            ArrayList<Holder<MobEffect>> list = new ArrayList<>(vt);
            vanillaSet.addAll(vt);
            merged.add(list);
        }

        McntExtDir.BeaconEffectDef[] sorted = Arrays.copyOf(defs, defs.length);
        Arrays.sort(sorted, Comparator.comparing(
            d -> d == null ? "" : d.effectId()
        ));

        HashSet<Holder<MobEffect>> extraValid = new HashSet<>();
        HashMap<Holder<MobEffect>, Integer> extraLevels = new HashMap<>();
        for (int i = 0; i < sorted.length; i++) {
            McntExtDir.BeaconEffectDef d = sorted[i];
            if (d == null
                || d.level() < McntExtDir.BEACON_EFFECT_MIN_LEVEL
                || d.level() > McntExtDir.BEACON_EFFECT_MAX_LEVEL
                || !McntExtDir.isValidBeaconEffectId(d.effectId())) {
                continue;
            }
            if (extraValid.size() >= McntExtDir.BEACON_EFFECTS_MAX_COUNT) {
                break;
            }
            Identifier id = Identifier.tryParse(d.effectId());
            if (id == null) {
                warnMissingOnce(d.effectId(), diag);
                continue;
            }
            Optional<Holder.Reference<MobEffect>> ref = BuiltInRegistries.MOB_EFFECT.get(
                ResourceKey.create(Registries.MOB_EFFECT, id)
            );
            if (ref.isEmpty()) {
                warnMissingOnce(d.effectId(), diag);
                continue;
            }
            Holder<MobEffect> holder = ref.get();
            if (vanillaSet.contains(holder) || extraValid.contains(holder)) {
                continue;
            }
            extraValid.add(holder);
            extraLevels.put(holder, Integer.valueOf(d.level()));
            merged.get(d.level() - 1).add(holder);
        }

        if (extraValid.isEmpty()) {
            revertToVanilla();
            return 0;
        }
        ArrayList<List<Holder<MobEffect>>> frozenTiers = new ArrayList<>(TIER_COUNT);
        int[] sizes = new int[TIER_COUNT];
        for (int t = 0; t < TIER_COUNT; t++) {
            List<Holder<MobEffect>> ft = List.copyOf(merged.get(t));
            frozenTiers.add(ft);
            sizes[t] = ft.size();
        }
        snapshot = new Snapshot(
            List.copyOf(frozenTiers),
            sizes,
            Collections.unmodifiableSet(extraValid),
            Collections.unmodifiableMap(extraLevels)
        );
        hasAny = true;
        return extraValid.size();
    }

    /** Clears all active extra beacon effects, restoring exact vanilla beacon behavior. */
    public static synchronized int revertToVanilla() {
        int prev = snapshot.extraValid().size();
        hasAny = false;
        snapshot = Snapshot.EMPTY;
        return prev;
    }

    /** Full teardown: clears active effects, remote-vanilla suppression, and warn-once history. */
    public static synchronized void reset() {
        suppressedForRemoteVanilla = false;
        hasAny = false;
        snapshot = Snapshot.EMPTY;
        WARNED_MISSING.clear();
    }

    private static void warnMissingOnce(String effectId, HostDiagRing diag) {
        if (WARNED_MISSING.add(effectId) && diag != null) {
            diag.warn("MBEF_EFFECT", "Skipping unresolved beacon effect '" + effectId + "'");
        }
    }

    /** Returns a copy of the 4 effective tier sizes when active, or {@code null} when inactive. */
    static int[] effectiveTierSizes() {
        if (!hasAny) {
            return null;
        }
        Snapshot snap = snapshot;
        return snap.tierSizes().length == TIER_COUNT ? snap.tierSizes().clone() : null;
    }

    /** Hook for {@code BeaconBlockEntity.filterEffect}: replaces {@code VALID_EFFECTS.contains(effect)}. */
    public static boolean isValidEffect(Set<?> vanillaValid, Object candidate) {
        if (vanillaValid != null && vanillaValid.contains(candidate)) {
            return true;
        }
        return hasAny && candidate != null && snapshot.extraValid().contains(candidate);
    }

    /** Hook for {@code BeaconBlockEntity.loadEffect}: replaces {@code Optional.filter(VALID_EFFECTS::contains)}. */
    public static Optional<Holder<MobEffect>> filterLoadedEffect(
        Optional<Holder<MobEffect>> opt,
        Predicate<? super Holder<MobEffect>> vanillaPred
    ) {
        if (!hasAny) {
            return opt.filter(vanillaPred);
        }
        Snapshot snap = snapshot;
        return opt.filter(h -> vanillaPred.test(h) || snap.extraValid().contains(h));
    }

    /** Hook for {@code BeaconBlockEntity.getRequiredLevelsFor}: filters the returned pyramid level. */
    public static int filterRequiredLevels(int vanillaLevel, Holder<MobEffect> effect) {
        if (!hasAny || vanillaLevel != Integer.MAX_VALUE || effect == null) {
            return vanillaLevel;
        }
        Integer lvl = snapshot.extraLevels().get(effect);
        return lvl != null ? lvl.intValue() : vanillaLevel;
    }

    /**
     * Hook for {@code BeaconScreen.init}: redirects {@code List.get(int)} only when the receiver is
     * {@link BeaconBlockEntity#BEACON_EFFECTS} and {@code MBEF} entries are active.
     */
    public static Object redirectBeaconListGet(List<?> list, int index) {
        if (hasAny && list == BeaconBlockEntity.BEACON_EFFECTS) {
            Snapshot snap = snapshot;
            if (index >= 0 && index < snap.tiers().size()) {
                return snap.tiers().get(index);
            }
        }
        return list.get(index);
    }
}
