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
 * {@code item_uses} ({@code MEXT}/{@code MIUS} v1).
 *
 * <p>Uses zero reflection and zero client imports. When no {@code MIUS} selectors are active (or
 * when suppressed on an unmodded remote server), {@link Mc264Adapter#onBeforeUseItem} skips
 * vanilla/external item dispatch through a single {@code volatile boolean} check with zero
 * allocation. Active selectors compile into an immutable {@link ReferenceOpenHashSet} snapshot
 * refreshed on tag reload ({@link #onTagsUpdated()}), pack swap, and {@code BuiltInRegistries.ITEM}
 * growth. Self-dispatching Marrow item classes ({@link Mc264StackClicks#isSelfDispatchingMarrowItem})
 * are excluded so a mod's own item never double-dispatches.
 */
public final class Mc264ItemUses {
    private static final McntExtDir.ItemUseDef[] EMPTY_DEFS = new McntExtDir.ItemUseDef[0];

    private record Snapshot(ReferenceOpenHashSet<Item> items, int registrySize) {
        static final Snapshot EMPTY = new Snapshot(new ReferenceOpenHashSet<>(0), -1);
    }

    private static volatile boolean hasAny;
    private static volatile boolean snapshotDirty;
    private static volatile boolean suppressedForRemoteVanilla;
    private static volatile McntExtDir.ItemUseDef[] activeDefs = EMPTY_DEFS;
    private static volatile Snapshot snapshot = Snapshot.EMPTY;

    private Mc264ItemUses() {}

    /** Returns {@code true} when at least one {@code MIUS} selector is currently active. */
    public static boolean isActive() {
        return hasAny;
    }

    /** Returns {@code true} when local {@code MIUS} entries are suppressed for a remote vanilla server. */
    public static boolean isSuppressedForRemoteVanilla() {
        return suppressedForRemoteVanilla;
    }

    /** Sets the remote-vanilla suppression flag without immediately re-applying definitions. */
    public static void setSuppressedForRemoteVanilla(boolean suppressed) {
        suppressedForRemoteVanilla = suppressed;
    }

    /** Suppresses active {@code MIUS} entries while connected to a remote vanilla server. */
    public static synchronized void suppressForRemoteVanilla() {
        suppressedForRemoteVanilla = true;
        hasAny = false;
        snapshot = Snapshot.EMPTY;
        snapshotDirty = false;
    }

    /** Clears remote-vanilla suppression and re-applies {@code defs}. */
    public static synchronized void clearRemoteVanillaSuppression(McntExtDir.ItemUseDef[] defs) {
        suppressedForRemoteVanilla = false;
        apply(defs);
    }

    /** Installs {@code defs} and eagerly compiles the immutable {@link Item} lookup snapshot. */
    public static synchronized void apply(McntExtDir.ItemUseDef[] defs) {
        if (suppressedForRemoteVanilla || defs == null || defs.length == 0) {
            activeDefs = EMPTY_DEFS;
            snapshot = Snapshot.EMPTY;
            snapshotDirty = false;
            hasAny = false;
            return;
        }
        activeDefs = defs.clone();
        snapshot = compileSnapshot(activeDefs);
        snapshotDirty = false;
        hasAny = true;
    }

    /** Clears active {@code MIUS} entries during registry swap rollback (keeps suppression flag). */
    public static synchronized void revertToVanilla() {
        activeDefs = EMPTY_DEFS;
        snapshot = Snapshot.EMPTY;
        snapshotDirty = false;
        hasAny = false;
    }

    /** Clears all {@code MIUS} state on disconnect/shutdown/uninstall. */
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

    private static Snapshot compileSnapshot(McntExtDir.ItemUseDef[] defs) {
        int regSize = BuiltInRegistries.ITEM.size();
        ReferenceOpenHashSet<Item> set = new ReferenceOpenHashSet<>();
        for (McntExtDir.ItemUseDef d : defs) {
            if (d == null || d.entry() == null || !McntExtDir.isValidStackClickEntry(d.entry())) {
                continue;
            }
            if (d.isTag()) {
                Identifier id = Identifier.tryParse(d.entry().substring(1));
                if (id == null) continue;
                Optional<HolderSet.Named<Item>> opt =
                    BuiltInRegistries.ITEM.get(TagKey.create(Registries.ITEM, id));
                if (opt.isEmpty() || !opt.get().isBound()) continue;
                for (Holder<Item> h : opt.get()) {
                    Item it = h != null ? h.value() : null;
                    if (it != null && it != Items.AIR && !Mc264StackClicks.isSelfDispatchingMarrowItem(it)) {
                        set.add(it);
                    }
                }
            } else {
                Identifier id = Identifier.tryParse(d.entry());
                if (id == null) continue;
                Optional<Item> opt = BuiltInRegistries.ITEM.getOptional(id);
                if (opt.isPresent()) {
                    Item it = opt.get();
                    if (it != Items.AIR && !Mc264StackClicks.isSelfDispatchingMarrowItem(it)) {
                        set.add(it);
                    }
                }
            }
        }
        return new Snapshot(set, regSize);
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
        snapshotDirty = false;
        return next;
    }

    /** Returns {@code true} when {@code item} matches the active {@code MIUS} snapshot. */
    static boolean matches(Item item) {
        if (!hasAny || item == null || item == Items.AIR || Mc264StackClicks.isSelfDispatchingMarrowItem(item)) {
            return false;
        }
        Snapshot snap = snapshot;
        if (snapshotDirty || snap.registrySize() != BuiltInRegistries.ITEM.size()) {
            snap = refreshSnapshotIfNeeded(snap);
        }
        return snap.items().contains(item);
    }
}
