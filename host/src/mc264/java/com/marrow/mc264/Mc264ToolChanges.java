package com.marrow.mc264;

import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import com.mojang.serialization.MapCodec;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.BlockTransformer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.component.BlockTransformers;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;

/**
 * Dedicated-server-safe runtime registry for {@code MEXT}/{@code MBTC} v1 declarative axe, shovel,
 * and hoe block transformations ({@code ContentPackBuilder.set_tool_change}).
 *
 * <p>In Minecraft {@code 26.4.1}, {@code AxeItem}, {@code ShovelItem}, and {@code HoeItem} were
 * replaced by {@code DataComponents.BLOCK_TRANSFORMER} ({@link BlockTransformers#AXE},
 * {@link BlockTransformers#SHOVEL}, {@link BlockTransformers#HOE}) executed via
 * {@link BlockTransformer#transformBlock(UseOnContext)} from {@code Item.useOn} and
 * {@code TransformBlockDispenseBehavior.execute}. This class uses zero reflection: when vanilla's
 * {@code transformBlock} returns {@link InteractionResult#PASS}, it checks an immutable
 * {@link Snapshot} in {@code O(1)} and delegates to a vanilla {@link BlockTransformer} configured
 * with the matching sound, {@code Direction.DOWN} exclusion, air-above check (for shovel and hoe),
 * and {@link Block#withPropertiesOf(BlockState)} property preservation.
 *
 * <p>When no {@code MBTC} entries are active (or when suppressed on an unmodded remote server),
 * {@link #transformBlock} exits through a single {@code volatile boolean} check with zero
 * allocation.
 */
public final class Mc264ToolChanges {
    private static final int TOOL_COUNT = McntExtDir.TOOL_CHANGE_MAX + 1;

    private record MapStateProvider(Map<Block, Block> map, boolean requireAirAbove)
        implements BlockStateProvider {
        @Override
        public MapCodec<? extends BlockStateProvider> codec() {
            throw new UnsupportedOperationException("runtime-only MBTC BlockStateProvider");
        }

        @Override
        public BlockState getState(LevelAccessor level, RandomSource random, BlockPos pos) {
            BlockState next = getOptionalState(level, random, pos);
            return next != null ? next : level.getBlockState(pos);
        }

        @Override
        public BlockState getOptionalState(LevelAccessor level, RandomSource random, BlockPos pos) {
            BlockState src = level.getBlockState(pos);
            Block target = map.get(src.getBlock());
            if (target == null) {
                return null;
            }
            if (requireAirAbove) {
                BlockState above = level.getBlockState(pos.above());
                if (!above.isAir() && !above.is(BlockTags.AIR)) {
                    return null;
                }
            }
            return target.withPropertiesOf(src);
        }
    }

    private record Snapshot(
        Map<Block, Block> axeMap,
        Map<Block, Block> shovelMap,
        Map<Block, Block> hoeMap,
        BlockTransformer axeTransformer,
        BlockTransformer shovelTransformer,
        BlockTransformer hoeTransformer,
        int totalCount
    ) {
        static final Snapshot EMPTY = new Snapshot(
            Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
            null, null, null, 0
        );

        Map<Block, Block> mapFor(int tool) {
            return switch (tool) {
                case McntExtDir.TOOL_CHANGE_AXE -> axeMap;
                case McntExtDir.TOOL_CHANGE_SHOVEL -> shovelMap;
                case McntExtDir.TOOL_CHANGE_HOE -> hoeMap;
                default -> Collections.emptyMap();
            };
        }

        BlockTransformer transformerFor(int tool) {
            return switch (tool) {
                case McntExtDir.TOOL_CHANGE_AXE -> axeTransformer;
                case McntExtDir.TOOL_CHANGE_SHOVEL -> shovelTransformer;
                case McntExtDir.TOOL_CHANGE_HOE -> hoeTransformer;
                default -> null;
            };
        }
    }

    private static volatile boolean hasAny;
    private static volatile boolean suppressedForRemoteVanilla;
    private static volatile Snapshot snapshot = Snapshot.EMPTY;
    private static final Set<String> WARNED_MISSING = ConcurrentHashMap.newKeySet();

    private Mc264ToolChanges() {}

    /** Returns {@code true} when at least one {@code MBTC} tool change is currently active. */
    public static boolean isActive() {
        return hasAny;
    }

    /** Returns {@code true} when local {@code MBTC} entries are suppressed for a remote vanilla server. */
    public static boolean isSuppressedForRemoteVanilla() {
        return suppressedForRemoteVanilla;
    }

    /** Sets the remote-vanilla suppression flag without immediately re-applying definitions. */
    public static void setSuppressedForRemoteVanilla(boolean suppressed) {
        suppressedForRemoteVanilla = suppressed;
    }

    /** Suppresses local {@code MBTC} entries while connected to a remote server without a Marrow pack. */
    public static synchronized boolean suppressForRemoteVanilla() {
        suppressedForRemoteVanilla = true;
        return revertToVanilla() > 0;
    }

    /** Clears remote-vanilla suppression and re-applies {@code defs}. */
    public static synchronized int clearRemoteVanillaSuppression(
        McntExtDir.ToolChangeDef[] defs, HostDiagRing diag
    ) {
        suppressedForRemoteVanilla = false;
        return apply(defs, diag);
    }

    /**
     * Resolves {@code defs} against {@link BuiltInRegistries#BLOCK} and publishes a fresh immutable
     * snapshot. Unresolved source or target block IDs are warned once ({@code MBTC_BLOCK}) and
     * skipped without throwing.
     *
     * @return number of tool-change mappings activated
     */
    public static synchronized int apply(McntExtDir.ToolChangeDef[] defs, HostDiagRing diag) {
        if (suppressedForRemoteVanilla || defs == null || defs.length == 0) {
            revertToVanilla();
            return 0;
        }
        IdentityHashMap<Block, Block> axe = new IdentityHashMap<>();
        IdentityHashMap<Block, Block> shovel = new IdentityHashMap<>();
        IdentityHashMap<Block, Block> hoe = new IdentityHashMap<>();
        int total = 0;
        for (int i = 0; i < defs.length; i++) {
            McntExtDir.ToolChangeDef d = defs[i];
            if (d == null || d.tool() < 0 || d.tool() >= TOOL_COUNT
                || d.fromId().isEmpty() || d.targetId().isEmpty()
                || d.fromId().equals(d.targetId())) {
                continue;
            }
            if (total >= McntExtDir.TOOL_CHANGES_MAX_COUNT) {
                break;
            }
            Block from = resolveBlock(d.fromId(), diag);
            Block target = resolveBlock(d.targetId(), diag);
            if (from == null || target == null || from == target) {
                continue;
            }
            IdentityHashMap<Block, Block> dst = switch (d.tool()) {
                case McntExtDir.TOOL_CHANGE_AXE -> axe;
                case McntExtDir.TOOL_CHANGE_SHOVEL -> shovel;
                case McntExtDir.TOOL_CHANGE_HOE -> hoe;
                default -> null;
            };
            if (dst != null && dst.putIfAbsent(from, target) == null) {
                total++;
            }
        }
        if (total == 0) {
            revertToVanilla();
            return 0;
        }
        Map<Block, Block> fAxe = axe.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(axe);
        Map<Block, Block> fShovel = shovel.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(shovel);
        Map<Block, Block> fHoe = hoe.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(hoe);
        snapshot = new Snapshot(
            fAxe, fShovel, fHoe,
            buildTransformer(fAxe, false, SoundEvents.AXE_STRIP, List.of()),
            buildTransformer(fShovel, true, SoundEvents.SHOVEL_FLATTEN, List.of(Direction.DOWN)),
            buildTransformer(fHoe, true, SoundEvents.HOE_TILL, List.of(Direction.DOWN)),
            total
        );
        hasAny = true;
        return total;
    }

    private static BlockTransformer buildTransformer(
        Map<Block, Block> map,
        boolean requireAirAbove,
        Holder<SoundEvent> sound,
        List<Direction> disallowedFaces
    ) {
        if (map.isEmpty()) {
            return null;
        }
        BlockTransformer.BlockTransformData data = BlockTransformer.BlockTransformData
            .builder(new MapStateProvider(map, requireAirAbove))
            .sound(sound)
            .disallowedFaces(disallowedFaces)
            .build();
        return new BlockTransformer(List.of(data));
    }

    private static Block resolveBlock(String rawId, HostDiagRing diag) {
        Identifier id = Identifier.tryParse(rawId);
        if (id == null) {
            warnMissingOnce(rawId, diag);
            return null;
        }
        Optional<Block> opt = BuiltInRegistries.BLOCK.getOptional(id);
        if (opt.isEmpty()) {
            warnMissingOnce(rawId, diag);
            return null;
        }
        return opt.get();
    }

    private static void warnMissingOnce(String blockId, HostDiagRing diag) {
        if (WARNED_MISSING.add(blockId) && diag != null) {
            diag.warn("MBTC_BLOCK", "Skipping tool change referencing unresolved block '" + blockId + "'");
        }
    }

    /** Clears all active {@code MBTC} mappings, restoring exact vanilla tool behavior. */
    public static synchronized int revertToVanilla() {
        int prev = snapshot.totalCount();
        hasAny = false;
        snapshot = Snapshot.EMPTY;
        return prev;
    }

    /** Full teardown: clears active mappings, remote-vanilla suppression, and warn-once history. */
    public static synchronized void reset() {
        suppressedForRemoteVanilla = false;
        hasAny = false;
        snapshot = Snapshot.EMPTY;
        WARNED_MISSING.clear();
    }

    /** Maps a {@code Holder<BlockTransformer>} to {@code TOOL_CHANGE_*}, or {@code -1} if unrelated. */
    static int toolKindFor(Holder<?> holder) {
        if (holder == null) {
            return -1;
        }
        if (holder.is(BlockTransformers.AXE.identifier())) {
            return McntExtDir.TOOL_CHANGE_AXE;
        }
        if (holder.is(BlockTransformers.SHOVEL.identifier())) {
            return McntExtDir.TOOL_CHANGE_SHOVEL;
        }
        if (holder.is(BlockTransformers.HOE.identifier())) {
            return McntExtDir.TOOL_CHANGE_HOE;
        }
        return -1;
    }

    /**
     * Resolves the transformed {@link BlockState} for {@code (tool, sourceState)} (preserving all
     * shared properties via {@link Block#withPropertiesOf(BlockState)}), or {@code null} when no
     * active {@code MBTC} entry matches.
     */
    static BlockState resolveTargetState(int tool, BlockState sourceState) {
        if (!hasAny || sourceState == null) {
            return null;
        }
        Block target = snapshot.mapFor(tool).get(sourceState.getBlock());
        return target != null ? target.withPropertiesOf(sourceState) : null;
    }

    /** Returns the active extra {@link BlockTransformer} for {@code tool}, or {@code null}. */
    static BlockTransformer extraTransformerFor(int tool) {
        return hasAny ? snapshot.transformerFor(tool) : null;
    }

    /**
     * Redirect hook for {@link BlockTransformer#transformBlock(UseOnContext)} in {@code Item.useOn}
     * and {@code TransformBlockDispenseBehavior.execute}.
     */
    public static InteractionResult transformBlock(
        BlockTransformer vanilla, UseOnContext ctx, Holder<?> holder
    ) {
        InteractionResult res = vanilla.transformBlock(ctx);
        if (!hasAny || res != InteractionResult.PASS || ctx == null || holder == null) {
            return res;
        }
        int tool = toolKindFor(holder);
        if (tool < 0) {
            return res;
        }
        Snapshot snap = snapshot;
        BlockTransformer extra = snap.transformerFor(tool);
        if (extra == null) {
            return res;
        }
        Block clicked = ctx.getLevel().getBlockState(ctx.getClickedPos()).getBlock();
        if (!snap.mapFor(tool).containsKey(clicked)) {
            return res;
        }
        return extra.transformBlock(ctx);
    }
}
