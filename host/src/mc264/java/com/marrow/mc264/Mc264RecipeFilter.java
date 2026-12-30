package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostDiagRing;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeMap;

/**
 * Dedicated-server-safe, per-mod-slot recipe removal filter for {@code WorldWrite.recipe_filter}
 * ({@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_RECIPE_FILTER}).
 *
 * <p>Filters recipes when {@code RecipeManager.<init>} calls {@link RecipeMap#create(HolderLookup)}
 * on server start and every {@code /reload}, leaving {@code Registries.RECIPE} itself bound so
 * {@code minecraft:recipe_unlocked} advancements and saved recipe-book keys never fail registry
 * freeze. Removing entries from {@link RecipeMap} excludes them from crafting tables, furnaces,
 * blast furnaces, smokers, campfires, stonecutters, smithing, brewing, {@code CrafterBlock}
 * (whose {@code RecipeCache} resets on every new {@code RecipeManager}), the recipe book, S2C
 * recipe sync, {@link Mc264VanillaCatalog#buildMrc2}, and {@code WorldRead.match_crafting} /
 * {@code match_cooking}.
 *
 * <p>Thread-safe and callable during {@code on_init} (before {@code MinecraftServer} exists) and
 * {@code on_config_reload}. Rules persist across singleplayer world loads and are cleared only on
 * per-slot disable/quarantine/unload ({@link #clearSlot(int)}), pack swap, or adapter
 * {@link #reset()} on {@code uninstall()}. Uses a single {@code volatile boolean} zero-allocation
 * fast path when no filter is active, zero reflection, and zero {@code net.minecraft.client.*}
 * references.
 */
public final class Mc264RecipeFilter {
    /** Maximum valid mod slot index (exclusive), matching runtime {@code MAX_MOD_SLOTS}. */
    static final int MAX_MOD_SLOTS = 1024;
    /** Diagnostic warning code emitted once per unmatched exact {@code ns:path} per load. */
    public static final String WARN_CODE_UNMATCHED = "RECIPE_FILTER_UNMATCHED";

    /** Immutable-after-publish merged filter snapshot. */
    record Snapshot(Set<String> exactIds, Set<String> wildcardNamespaces, int totalSlotRules) {
        static final Snapshot EMPTY = new Snapshot(Set.of(), Set.of(), 0);

        boolean isEmpty() {
            return exactIds.isEmpty() && wildcardNamespaces.isEmpty();
        }
    }

    private static final Object LOCK = new Object();
    private static final HashMap<Integer, List<String>> BY_SLOT = new HashMap<>();
    private static int totalSlotRules;

    private static volatile Snapshot snapshot = Snapshot.EMPTY;
    private static volatile boolean hasAnyFilter;
    private static volatile HostDiagRing testDiag;

    private Mc264RecipeFilter() {}

    /** Installs or clears a test-only {@link HostDiagRing} for warning assertions. */
    static void setDiagForTest(HostDiagRing diag) {
        testDiag = diag;
    }

    /** Returns {@code true} when at least one mod slot currently holds a recipe filter pattern. */
    public static boolean hasAny() {
        return hasAnyFilter;
    }

    /** Returns the current total number of deduplicated {@code (slot, pattern)} rules across slots. */
    public static int totalRuleCount() {
        return snapshot.totalSlotRules();
    }

    /** Returns {@code true} when {@code id} matches any active exact ID or {@code ns:*} wildcard. */
    public static boolean matches(Identifier id) {
        if (!hasAnyFilter || id == null) {
            return false;
        }
        Snapshot s = snapshot;
        return s.wildcardNamespaces().contains(id.getNamespace())
            || s.exactIds().contains(id.toString());
    }

    /** Returns an unmodifiable copy of {@code slot}'s current deduplicated patterns. */
    static List<String> getSlotForTest(int slot) {
        synchronized (LOCK) {
            List<String> cur = BY_SLOT.get(Integer.valueOf(slot));
            return cur != null ? cur : List.of();
        }
    }

    /**
     * Atomically replaces {@code slot}'s recipe filter list ({@code []} clears it).
     *
     * <p>Fails closed and returns {@code false} without modifying {@code slot}'s prior valid rules
     * when {@code slot} is out of range, {@code patterns} exceeds
     * {@link HostCallCodec#RECIPE_FILTER_MAX_PER_SLOT}, any pattern is invalid, or the resulting
     * total across all slots would exceed {@link HostCallCodec#RECIPE_FILTER_MAX_TOTAL}.
     */
    public static boolean setSlot(int slot, List<String> patterns) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || patterns == null
            || patterns.size() > HostCallCodec.RECIPE_FILTER_MAX_PER_SLOT) {
            return false;
        }
        LinkedHashSet<String> dedup = patterns.isEmpty()
            ? null
            : new LinkedHashSet<>(Math.min(patterns.size() * 2, 2048));
        for (int i = 0; i < patterns.size(); i++) {
            String p = patterns.get(i);
            if (!HostCallCodec.isValidRecipeFilterPattern(p)) {
                return false;
            }
            dedup.add(p);
        }
        List<String> next = dedup == null ? List.of() : List.copyOf(dedup);
        synchronized (LOCK) {
            Integer key = Integer.valueOf(slot);
            List<String> prev = BY_SLOT.get(key);
            int prevLen = prev != null ? prev.size() : 0;
            int nextTotal = totalSlotRules - prevLen + next.size();
            if (nextTotal > HostCallCodec.RECIPE_FILTER_MAX_TOTAL) {
                return false;
            }
            if (next.isEmpty()) {
                if (prev == null) {
                    return true;
                }
                BY_SLOT.remove(key);
            } else {
                BY_SLOT.put(key, next);
            }
            totalSlotRules = nextTotal;
            rebuildSnapshotLocked();
            return true;
        }
    }

    /** Clears all recipe filter patterns owned by {@code slot}. Returns {@code true} if any existed. */
    public static boolean clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return false;
        }
        synchronized (LOCK) {
            List<String> prev = BY_SLOT.remove(Integer.valueOf(slot));
            if (prev == null) {
                return false;
            }
            totalSlotRules = Math.max(0, totalSlotRules - prev.size());
            rebuildSnapshotLocked();
            return true;
        }
    }

    /** Clears all mod slots' recipe filter patterns (called on adapter {@code uninstall()}). */
    public static void reset() {
        synchronized (LOCK) {
            BY_SLOT.clear();
            totalSlotRules = 0;
            snapshot = Snapshot.EMPTY;
            hasAnyFilter = false;
        }
    }

    private static void rebuildSnapshotLocked() {
        if (BY_SLOT.isEmpty()) {
            snapshot = Snapshot.EMPTY;
            hasAnyFilter = false;
            return;
        }
        TreeSet<String> exact = new TreeSet<>();
        HashSet<String> wild = new HashSet<>();
        for (List<String> list : BY_SLOT.values()) {
            for (int i = 0; i < list.size(); i++) {
                String p = list.get(i);
                if (p.endsWith(":*")) {
                    wild.add(p.substring(0, p.length() - 2));
                } else {
                    exact.add(p);
                }
            }
        }
        Set<String> exactView = exact.isEmpty() ? Set.of() : Collections.unmodifiableSet(exact);
        Set<String> wildView = wild.isEmpty() ? Set.of() : Set.copyOf(wild);
        snapshot = new Snapshot(exactView, wildView, totalSlotRules);
        hasAnyFilter = !exactView.isEmpty() || !wildView.isEmpty();
    }

    /**
     * Handles {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_RECIPE_FILTER}
     * ({@code slot: u32, count: u32, count * (len: u16, ascii[len]) -> ok: u8}).
     */
    static int hcRecipeFilter(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < HostCallCodec.RECIPE_FILTER_HC_HDR_BYTES
            || inLen > HostCallCodec.RECIPE_FILTER_MAX_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        List<String> patterns = HostCallCodec.decodeRecipeFilterPatterns(in, 4, inLen - 4);
        if (patterns == null) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad != null && ad.isRemoteServerSession()) {
            out[0] = 0;
            return 1;
        }
        boolean ok = setSlot(slot, patterns);
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /**
     * Redirect target for {@link RecipeMap#create(HolderLookup)} inside
     * {@code RecipeManager.<init>(HolderLookup.Provider)}.
     *
     * <p>Zero-allocation pass-through when no filter is active. Otherwise excludes every recipe
     * matching an active exact {@code ns:path} or {@code ns:*} wildcard and logs one warning per
     * unmatched exact {@code ns:path} ID (in deterministic sorted order) without crashing
     * {@code /reload}.
     */
    public static RecipeMap createFilteredRecipeMap(HolderLookup<Recipe<?>> lookup) {
        if (!hasAnyFilter || lookup == null) {
            RecipeMap map = RecipeMap.create(lookup);
            MarrowExactShapedRecipe.onRecipeMapBuilt(map);
            return map;
        }
        Snapshot s = snapshot;
        if (s.isEmpty()) {
            RecipeMap map = RecipeMap.create(lookup);
            MarrowExactShapedRecipe.onRecipeMapBuilt(map);
            return map;
        }
        Set<String> exactIds = s.exactIds();
        Set<String> wildNs = s.wildcardNamespaces();
        HashSet<String> matchedExact = exactIds.isEmpty() ? null : new HashSet<>(exactIds.size() * 2);
        ArrayList<Holder.Reference<Recipe<?>>> kept = new ArrayList<>();
        lookup.listElements().forEach(ref -> {
            if (ref == null || ref.key() == null) {
                return;
            }
            Identifier id = ref.key().identifier();
            if (id == null) {
                return;
            }
            String idStr = id.toString();
            boolean hitExact = matchedExact != null && exactIds.contains(idStr);
            if (hitExact) {
                matchedExact.add(idStr);
            }
            if (hitExact || wildNs.contains(id.getNamespace())) {
                return;
            }
            kept.add(ref);
        });
        if (matchedExact != null && matchedExact.size() < exactIds.size()) {
            for (String exact : exactIds) {
                if (!matchedExact.contains(exact)) {
                    warnUnmatched(exact);
                }
            }
        }
        RecipeMap map = RecipeMap.create(new FilteredHolderLookup(lookup, kept));
        MarrowExactShapedRecipe.onRecipeMapBuilt(map);
        return map;
    }

    private static void warnUnmatched(String exactId) {
        String msg = "WorldWrite.recipe_filter: no loaded recipe matched '" + exactId + "'";
        HostDiagRing diag = testDiag;
        if (diag == null) {
            Mc264Adapter ad = Mc264Adapter.active();
            if (ad != null && ad.runtime() != null) {
                diag = ad.runtime().diagnostics();
            }
        }
        if (diag != null) {
            diag.warn(WARN_CODE_UNMATCHED, msg);
        } else {
            PrintStream out = System.out;
            if (out != null) {
                out.println("[Marrow] [WARN] " + msg);
            }
        }
    }

    private static final class FilteredHolderLookup implements HolderLookup<Recipe<?>> {
        private final HolderLookup<Recipe<?>> delegate;
        private final List<Holder.Reference<Recipe<?>>> kept;

        FilteredHolderLookup(HolderLookup<Recipe<?>> delegate, List<Holder.Reference<Recipe<?>>> kept) {
            this.delegate = delegate;
            this.kept = kept;
        }

        @Override
        public Stream<Holder.Reference<Recipe<?>>> listElements() {
            return kept.stream();
        }

        @Override
        public Stream<HolderSet.Named<Recipe<?>>> listTags() {
            return delegate.listTags();
        }

        @Override
        public Optional<Holder.Reference<Recipe<?>>> get(ResourceKey<Recipe<?>> key) {
            return delegate.get(key);
        }

        @Override
        public Optional<HolderSet.Named<Recipe<?>>> get(TagKey<Recipe<?>> key) {
            return delegate.get(key);
        }
    }
}
