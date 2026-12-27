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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

/**
 * Dedicated-server-safe runtime registry for declarative {@code marrow.blood}
 * {@code entity_adds} ({@code MEXT}/{@code MEAD} v1).
 *
 * <p>Uses zero reflection and zero client imports. When no {@code MEAD} selectors are active (or
 * when suppressed on an unmodded remote server), {@link Mc264SpawnHooks#shouldVetoAddFreshEntity}
 * skips non-{@link Mob} entities through a single {@code volatile boolean} check with zero
 * allocation. Active selectors compile lazily into an immutable {@link ReferenceOpenHashSet}
 * snapshot (never inside {@link #apply} during {@code onBeforeRegistryFreeze}), guard against
 * unbound {@code MappedRegistry$TagSet} lookups by keeping {@code snapshotDirty = true}, and
 * refresh on tag reload ({@link #onTagsUpdated()}), pack swap, and
 * {@code BuiltInRegistries.ENTITY_TYPE} growth. {@link Mob} (which already fires
 * {@code SPAWN_KIND_ADDED}) and {@link Player} / {@link EntityTypes#PLAYER} (even if matched by a
 * tag) are always excluded.
 */
public final class Mc264EntityAdds {
    private static final McntExtDir.EntityAddDef[] EMPTY_DEFS = new McntExtDir.EntityAddDef[0];

    private record Snapshot(ReferenceOpenHashSet<EntityType<?>> types, int registrySize, boolean tagsUnbound) {
        static final Snapshot EMPTY = new Snapshot(new ReferenceOpenHashSet<>(0), -1, false);
    }

    private static volatile boolean hasAny;
    private static volatile boolean snapshotDirty;
    private static volatile boolean suppressedForRemoteVanilla;
    private static volatile McntExtDir.EntityAddDef[] activeDefs = EMPTY_DEFS;
    private static volatile Snapshot snapshot = Snapshot.EMPTY;

    private Mc264EntityAdds() {}

    /** Returns {@code true} when at least one {@code MEAD} selector is currently active. */
    public static boolean isActive() {
        return hasAny;
    }

    /** Returns {@code true} when local {@code MEAD} entries are suppressed for a remote vanilla server. */
    public static boolean isSuppressedForRemoteVanilla() {
        return suppressedForRemoteVanilla;
    }

    /** Sets the remote-vanilla suppression flag without immediately re-applying definitions. */
    public static void setSuppressedForRemoteVanilla(boolean suppressed) {
        suppressedForRemoteVanilla = suppressed;
    }

    /** Suppresses active {@code MEAD} entries while connected to a remote vanilla server. */
    public static synchronized void suppressForRemoteVanilla() {
        suppressedForRemoteVanilla = true;
        hasAny = false;
        snapshot = Snapshot.EMPTY;
        snapshotDirty = false;
    }

    /** Clears remote-vanilla suppression and re-applies {@code defs}. */
    public static synchronized void clearRemoteVanillaSuppression(McntExtDir.EntityAddDef[] defs) {
        suppressedForRemoteVanilla = false;
        apply(defs);
    }

    /**
     * Installs {@code defs} and marks the {@link EntityType} lookup snapshot dirty for lazy
     * compilation on first use so startup registration ({@code onBeforeRegistryFreeze}) never
     * touches unbound registry tags.
     */
    public static synchronized void apply(McntExtDir.EntityAddDef[] defs) {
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

    /** Clears active {@code MEAD} entries during registry swap rollback (keeps suppression flag). */
    public static synchronized void revertToVanilla() {
        activeDefs = EMPTY_DEFS;
        snapshot = Snapshot.EMPTY;
        snapshotDirty = false;
        hasAny = false;
    }

    /** Clears all {@code MEAD} state on disconnect/shutdown/uninstall. */
    public static synchronized void reset() {
        suppressedForRemoteVanilla = false;
        revertToVanilla();
    }

    /** Marks the compiled {@link EntityType} snapshot dirty after a server or client tag reload. */
    public static void onTagsUpdated() {
        if (hasAny) {
            snapshotDirty = true;
        }
    }

    static boolean isSnapshotDirty() {
        return snapshotDirty;
    }

    private static Snapshot compileSnapshot(McntExtDir.EntityAddDef[] defs) {
        int regSize = BuiltInRegistries.ENTITY_TYPE.size();
        ReferenceOpenHashSet<EntityType<?>> set = new ReferenceOpenHashSet<>();
        boolean registryUnbound = false;
        boolean anyUnbound = false;
        for (McntExtDir.EntityAddDef d : defs) {
            if (d == null || d.entry() == null || !McntExtDir.isValidEntityAddEntry(d.entry())) {
                continue;
            }
            if (d.isTag()) {
                if (registryUnbound) continue;
                Identifier id = Identifier.tryParse(d.entry().substring(1));
                if (id == null) continue;
                Optional<HolderSet.Named<EntityType<?>>> opt;
                try {
                    opt = BuiltInRegistries.ENTITY_TYPE.get(TagKey.create(Registries.ENTITY_TYPE, id));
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
                for (Holder<EntityType<?>> h : opt.get()) {
                    EntityType<?> et = h != null ? h.value() : null;
                    if (et != null && et != EntityTypes.PLAYER) {
                        set.add(et);
                    }
                }
            } else {
                Identifier id = Identifier.tryParse(d.entry());
                if (id == null) continue;
                Optional<EntityType<?>> opt = BuiltInRegistries.ENTITY_TYPE.getOptional(id);
                if (opt.isPresent()) {
                    EntityType<?> et = opt.get();
                    if (et != EntityTypes.PLAYER) {
                        set.add(et);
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
        int regSize = BuiltInRegistries.ENTITY_TYPE.size();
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

    /** Returns {@code true} when {@code type} matches the active {@code MEAD} snapshot (never {@code PLAYER}). */
    static boolean matches(EntityType<?> type) {
        if (!hasAny || type == null || type == EntityTypes.PLAYER) {
            return false;
        }
        Snapshot snap = snapshot;
        if (snapshotDirty || snap.registrySize() != BuiltInRegistries.ENTITY_TYPE.size()) {
            snap = refreshSnapshotIfNeeded(snap);
        }
        return snap.types().contains(type);
    }

    /** Returns {@code true} when {@code entity} is a non-{@link Mob}, non-{@link Player} matching {@code MEAD}. */
    static boolean matchesEntity(Entity entity) {
        if (!hasAny || entity == null || entity instanceof Mob || entity instanceof Player) {
            return false;
        }
        return matches(entity.getType());
    }
}
