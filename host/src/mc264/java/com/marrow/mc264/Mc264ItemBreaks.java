package com.marrow.mc264;

import com.marrow.hostcore.McntExtDir;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/**
 * Dedicated-server-safe runtime registry for declarative {@code marrow.blood}
 * {@code item_breaks} ({@code MEXT}/{@code MIBK} v1).
 *
 * <p>Uses zero reflection and zero client imports. When no {@code MIBK} selectors are active (or
 * when suppressed on an unmodded remote server), {@link Mc264WorldOps#onItemBroken} skips
 * vanilla/external item dispatch through a single {@code volatile boolean} check with zero
 * allocation. Active selectors compile into an immutable {@link ReferenceOpenHashSet} snapshot
 * refreshed on tag reload ({@link #onTagsUpdated()}), pack swap, and {@code BuiltInRegistries.ITEM}
 * growth. Self-dispatching Marrow item classes ({@link Mc264StackClicks#isSelfDispatchingMarrowItem})
 * are excluded so a mod's own item never double-dispatches.
 */
public final class Mc264ItemBreaks {
    private static final McntExtDir.ItemBreakDef[] EMPTY_DEFS = new McntExtDir.ItemBreakDef[0];

    private record Snapshot(ReferenceOpenHashSet<Item> items, int registrySize, boolean tagsUnbound) {
        static final Snapshot EMPTY = new Snapshot(new ReferenceOpenHashSet<>(0), -1, false);
    }

    private static volatile boolean hasAny;
    private static volatile boolean snapshotDirty;
    private static volatile boolean suppressedForRemoteVanilla;
    private static volatile McntExtDir.ItemBreakDef[] activeDefs = EMPTY_DEFS;
    private static volatile Snapshot snapshot = Snapshot.EMPTY;

    private Mc264ItemBreaks() {}

    /** Returns {@code true} when at least one {@code MIBK} selector is currently active. */
    public static boolean isActive() {
        return hasAny;
    }

    /** Returns {@code true} when local {@code MIBK} entries are suppressed for a remote vanilla server. */
    public static boolean isSuppressedForRemoteVanilla() {
        return suppressedForRemoteVanilla;
    }

    /** Sets the remote-vanilla suppression flag without immediately re-applying definitions. */
    public static void setSuppressedForRemoteVanilla(boolean suppressed) {
        suppressedForRemoteVanilla = suppressed;
    }

    /** Suppresses active {@code MIBK} entries while connected to a remote vanilla server. */
    public static synchronized void suppressForRemoteVanilla() {
        suppressedForRemoteVanilla = true;
        hasAny = false;
        snapshot = Snapshot.EMPTY;
        snapshotDirty = false;
    }

    /** Clears remote-vanilla suppression and re-applies {@code defs}. */
    public static synchronized void clearRemoteVanillaSuppression(McntExtDir.ItemBreakDef[] defs) {
        suppressedForRemoteVanilla = false;
        apply(defs);
    }

    /**
     * Installs {@code defs} and marks the {@link Item} lookup snapshot dirty for lazy compilation
     * on first use so startup registration ({@code onBeforeRegistryFreeze}) never touches unbound
     * registry tags.
     */
    public static synchronized void apply(McntExtDir.ItemBreakDef[] defs) {
        if (suppressedForRemoteVanilla || defs == null || defs.length == 0) {
            activeDefs = EMPTY_DEFS;
            snapshot = Snapshot.EMPTY;
            snapshotDirty = false;
            hasAny = false;
            return;
        }
        activeDefs = defs.clone();
        snapshot = Snapshot.EMPTY;
        snapshotDirty = true;
        hasAny = true;
    }

    /** Clears active {@code MIBK} entries during registry swap rollback (keeps suppression flag). */
    public static synchronized void revertToVanilla() {
        activeDefs = EMPTY_DEFS;
        snapshot = Snapshot.EMPTY;
        snapshotDirty = false;
        hasAny = false;
    }

    /** Clears all {@code MIBK} state on disconnect/shutdown/uninstall. */
    public static synchronized void reset() {
        suppressedForRemoteVanilla = false;
        revertToVanilla();
    }

    /** Marks the compiled {@link Item} snapshot dirty after a server or client tag reload. */
    public static void onTagsUpdated() {
        if (hasAny) {
            snapshotDirty = true;
        }
    }

    static boolean isSelfDispatchingBrokenItem(Item item) {
        return Mc264WorldOps.marrowItemHash(item) != 0L || Mc264StackClicks.isSelfDispatchingMarrowItem(item);
    }

    static boolean isSnapshotDirty() {
        return snapshotDirty;
    }

    private static Snapshot compileSnapshot(McntExtDir.ItemBreakDef[] defs) {
        int regSize = BuiltInRegistries.ITEM.size();
        ReferenceOpenHashSet<Item> set = new ReferenceOpenHashSet<>();
        boolean registryUnbound = false;
        boolean anyUnbound = false;
        for (McntExtDir.ItemBreakDef d : defs) {
            if (d == null || d.entry() == null || !McntExtDir.isValidStackClickEntry(d.entry())) {
                continue;
            }
            if (d.isTag()) {
                if (registryUnbound) continue;
                Identifier id = Identifier.tryParse(d.entry().substring(1));
                if (id == null) continue;
                Optional<HolderSet.Named<Item>> opt;
                try {
                    opt = BuiltInRegistries.ITEM.get(TagKey.create(Registries.ITEM, id));
                } catch (IllegalStateException unbound) {
                    // MappedRegistry$TagSet throws before tags are bound; keep snapshotDirty to retry.
                    registryUnbound = true;
                    anyUnbound = true;
                    continue;
                }
                if (opt.isEmpty()) continue;
                if (!opt.get().isBound()) {
                    anyUnbound = true;
                    continue;
                }
                for (Holder<Item> h : opt.get()) {
                    Item it = h != null ? h.value() : null;
                    if (it != null && it != Items.AIR && !isSelfDispatchingBrokenItem(it)) {
                        set.add(it);
                    }
                }
            } else {
                Identifier id = Identifier.tryParse(d.entry());
                if (id == null) continue;
                Optional<Item> opt = BuiltInRegistries.ITEM.getOptional(id);
                if (opt.isPresent()) {
                    Item it = opt.get();
                    if (it != Items.AIR && !isSelfDispatchingBrokenItem(it)) {
                        set.add(it);
                    }
                }
            }
        }
        return new Snapshot(set, regSize, anyUnbound);
    }

    private static synchronized Snapshot refreshSnapshotIfNeeded(Snapshot seen) {
        if (!hasAny || suppressedForRemoteVanilla) {
            return Snapshot.EMPTY;
        }
        Snapshot cur = snapshot;
        int regSize = BuiltInRegistries.ITEM.size();
        if (!snapshotDirty && cur.registrySize() == regSize && cur != Snapshot.EMPTY) {
            return cur;
        }
        if (cur != seen && !snapshotDirty && cur.registrySize() == regSize) {
            return cur;
        }
        Snapshot next = compileSnapshot(activeDefs);
        snapshot = next;
        snapshotDirty = next.tagsUnbound();
        return next;
    }

    /** Returns {@code true} when {@code item} matches the active {@code MIBK} snapshot. */
    static boolean matches(Item item) {
        if (!hasAny || item == null || item == Items.AIR || isSelfDispatchingBrokenItem(item)) {
            return false;
        }
        Snapshot snap = snapshot;
        if (snapshotDirty || snap.registrySize() != BuiltInRegistries.ITEM.size()) {
            snap = refreshSnapshotIfNeeded(snap);
        }
        return snap.items().contains(item);
    }
}
