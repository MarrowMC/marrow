package com.marrow.mc264;

import com.marrow.hostcore.McntExtDir;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Dedicated-server-safe runtime registry for declarative additive plant-support rules
 * ({@code MEXT}/{@code MPLS} v1, {@code ContentPackBuilder.add_plant_support}).
 *
 * <p>Uses zero reflection and zero client imports. When no {@code MPLS} rules are active (or when
 * suppressed on an unmodded remote server), {@link #filterVegetationCanSurvive} exits through a
 * single {@code volatile boolean} check with zero allocation. Active rules compile lazily into an
 * immutable {@link Reference2ObjectOpenHashMap} of {@code plant -> allowed soil set} on first check
 * (never during registration, so unbound {@code MappedRegistry$TagSet} is never touched eagerly),
 * and refresh on tag reload ({@link #onTagsUpdated()}), pack swap, and
 * {@code BuiltInRegistries.BLOCK} growth.
 *
 * <p>Rules are strictly additive ({@code false -> true} only) and apply only when the
 * {@link LevelReader} is a real {@link Level} ({@code ServerLevel} or {@code ClientLevel}), so
 * {@code WorldGenRegion} and {@code EmptyBlockGetter} stay unchanged.
 */
public final class Mc264PlantSupport {
    private static final McntExtDir.PlantSupportDef[] EMPTY_DEFS = new McntExtDir.PlantSupportDef[0];

    private record Snapshot(
        Reference2ObjectOpenHashMap<Block, ReferenceOpenHashSet<Block>> byPlant,
        int registrySize,
        boolean tagsUnbound
    ) {
        static final Snapshot EMPTY = new Snapshot(new Reference2ObjectOpenHashMap<>(0), -1, false);
    }

    private static volatile boolean hasAny;
    private static volatile boolean snapshotDirty;
    private static volatile boolean suppressedForRemoteVanilla;
    private static volatile McntExtDir.PlantSupportDef[] activeDefs = EMPTY_DEFS;
    private static volatile Snapshot snapshot = Snapshot.EMPTY;

    private Mc264PlantSupport() {}

    /** Returns {@code true} when at least one {@code MPLS} rule is currently active. */
    public static boolean isActive() {
        return hasAny;
    }

    /** Returns {@code true} when local {@code MPLS} rules are suppressed for a remote vanilla server. */
    public static boolean isSuppressedForRemoteVanilla() {
        return suppressedForRemoteVanilla;
    }

    /** Sets the remote-vanilla suppression flag without immediately re-applying definitions. */
    public static void setSuppressedForRemoteVanilla(boolean suppressed) {
        suppressedForRemoteVanilla = suppressed;
    }

    /** Suppresses active {@code MPLS} rules while connected to a remote vanilla server. */
    public static synchronized void suppressForRemoteVanilla() {
        suppressedForRemoteVanilla = true;
        hasAny = false;
        snapshot = Snapshot.EMPTY;
        snapshotDirty = false;
    }

    /** Clears remote-vanilla suppression and re-applies {@code defs}. */
    public static synchronized void clearRemoteVanillaSuppression(McntExtDir.PlantSupportDef[] defs) {
        suppressedForRemoteVanilla = false;
        apply(defs);
    }

    /**
     * Installs {@code defs} and marks the {@link Block} lookup snapshot dirty for lazy compilation
     * on first use so startup registration never touches unbound registry tags.
     */
    public static synchronized void apply(McntExtDir.PlantSupportDef[] defs) {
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

    /** Clears active {@code MPLS} rules during registry swap rollback (keeps suppression flag). */
    public static synchronized void revertToVanilla() {
        activeDefs = EMPTY_DEFS;
        snapshot = Snapshot.EMPTY;
        snapshotDirty = false;
        hasAny = false;
    }

    /** Clears all {@code MPLS} state on disconnect/shutdown/uninstall. */
    public static synchronized void reset() {
        suppressedForRemoteVanilla = false;
        revertToVanilla();
    }

    /** Marks the compiled {@link Block} snapshot dirty after a server or client tag reload. */
    public static void onTagsUpdated() {
        if (hasAny) {
            snapshotDirty = true;
        }
    }

    static boolean isSnapshotDirty() {
        return snapshotDirty;
    }

    private static boolean isAirBlock(Block b) {
        return b == null || b == Blocks.AIR || b == Blocks.CAVE_AIR || b == Blocks.VOID_AIR;
    }

    private static List<Block> resolveSelector(
        String selector,
        boolean isTag,
        HashMap<String, List<Block>> cache,
        boolean[] unboundState
    ) {
        List<Block> cached = cache.get(selector);
        if (cached != null) {
            return cached;
        }
        List<Block> out;
        if (isTag) {
            if (unboundState[0]) {
                return List.of();
            }
            Identifier id = Identifier.tryParse(selector.substring(1));
            if (id == null) {
                out = List.of();
            } else {
                Optional<HolderSet.Named<Block>> opt;
                try {
                    opt = BuiltInRegistries.BLOCK.get(TagKey.create(Registries.BLOCK, id));
                } catch (IllegalStateException unbound) {
                    // MappedRegistry$TagSet.unbound() throws before tags are bound; retry on next check.
                    unboundState[0] = true;
                    unboundState[1] = true;
                    return List.of();
                }
                if (opt.isEmpty()) {
                    out = List.of();
                } else if (!opt.get().isBound()) {
                    unboundState[1] = true;
                    return List.of();
                } else {
                    ArrayList<Block> list = new ArrayList<>(opt.get().size());
                    for (Holder<Block> h : opt.get()) {
                        Block b = h != null ? h.value() : null;
                        if (!isAirBlock(b)) {
                            list.add(b);
                        }
                    }
                    out = list;
                }
            }
        } else {
            Identifier id = Identifier.tryParse(selector);
            if (id == null) {
                out = List.of();
            } else {
                Optional<Block> opt = BuiltInRegistries.BLOCK.getOptional(id);
                if (opt.isPresent() && !isAirBlock(opt.get())) {
                    out = List.of(opt.get());
                } else {
                    out = List.of();
                }
            }
        }
        cache.put(selector, out);
        return out;
    }

    private static Snapshot compileSnapshot(McntExtDir.PlantSupportDef[] defs) {
        int regSize = BuiltInRegistries.BLOCK.size();
        Reference2ObjectOpenHashMap<Block, ReferenceOpenHashSet<Block>> byPlant =
            new Reference2ObjectOpenHashMap<>();
        ReferenceOpenHashSet<ReferenceOpenHashSet<Block>> sharedSoilSets = new ReferenceOpenHashSet<>();
        HashMap<String, List<Block>> resolved = new HashMap<>();
        HashMap<String, ReferenceOpenHashSet<Block>> soilSetsBySelector = new HashMap<>();
        // [0] = registry-wide TagSet.unbound(), [1] = any tag unbound
        boolean[] unboundState = new boolean[2];

        for (McntExtDir.PlantSupportDef d : defs) {
            if (d == null
                || !McntExtDir.isValidPlantSupportEntry(d.plant())
                || !McntExtDir.isValidPlantSupportEntry(d.soil())) {
                continue;
            }
            boolean plantTag = d.plant().charAt(0) == '#';
            boolean soilTag = d.soil().charAt(0) == '#';
            List<Block> plants = resolveSelector(d.plant(), plantTag, resolved, unboundState);
            List<Block> soils = resolveSelector(d.soil(), soilTag, resolved, unboundState);
            if (plants.isEmpty() || soils.isEmpty()) {
                continue;
            }
            ReferenceOpenHashSet<Block> ruleSoils = soilSetsBySelector.get(d.soil());
            if (ruleSoils == null) {
                ruleSoils = new ReferenceOpenHashSet<>(soils);
                soilSetsBySelector.put(d.soil(), ruleSoils);
                sharedSoilSets.add(ruleSoils);
            }
            for (int i = 0, n = plants.size(); i < n; i++) {
                Block plant = plants.get(i);
                ReferenceOpenHashSet<Block> existing = byPlant.get(plant);
                if (existing == null) {
                    byPlant.put(plant, ruleSoils);
                } else if (existing != ruleSoils) {
                    if (sharedSoilSets.contains(existing)) {
                        ReferenceOpenHashSet<Block> copy = new ReferenceOpenHashSet<>(existing);
                        copy.addAll(ruleSoils);
                        byPlant.put(plant, copy);
                    } else {
                        existing.addAll(ruleSoils);
                    }
                }
            }
        }
        return new Snapshot(byPlant, regSize, unboundState[1]);
    }

    private static synchronized Snapshot refreshSnapshotIfNeeded(Snapshot seen) {
        if (!hasAny || suppressedForRemoteVanilla) {
            return Snapshot.EMPTY;
        }
        Snapshot cur = snapshot;
        int regSize = BuiltInRegistries.BLOCK.size();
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

    /** Returns {@code true} when active {@code MPLS} rules allow {@code plant} to stand on {@code soil}. */
    static boolean allows(Block plant, Block soil) {
        if (!hasAny || isAirBlock(plant) || isAirBlock(soil)) {
            return false;
        }
        Snapshot snap = snapshot;
        if (snapshotDirty || snap.registrySize() != BuiltInRegistries.BLOCK.size()) {
            snap = refreshSnapshotIfNeeded(snap);
        }
        ReferenceOpenHashSet<Block> soils = snap.byPlant().get(plant);
        return soils != null && soils.contains(soil);
    }

    /**
     * {@code tailFilterReturn} on {@code VegetationBlock.canSurvive(BlockState, LevelReader, BlockPos)}.
     * Only ever turns {@code false -> true}, and only inside a real {@link Level}.
     */
    public static boolean filterVegetationCanSurvive(
        boolean orig,
        BlockState state,
        LevelReader level,
        BlockPos pos
    ) {
        if (orig || !hasAny || state == null || pos == null || !(level instanceof Level)) {
            return orig;
        }
        Block plant = state.getBlock();
        if (isAirBlock(plant)) {
            return false;
        }
        Snapshot snap = snapshot;
        if (snapshotDirty || snap.registrySize() != BuiltInRegistries.BLOCK.size()) {
            snap = refreshSnapshotIfNeeded(snap);
        }
        ReferenceOpenHashSet<Block> soils = snap.byPlant().get(plant);
        if (soils == null || soils.isEmpty()) {
            return false;
        }
        BlockState below = level.getBlockState(pos.below());
        return below != null && soils.contains(below.getBlock());
    }
}