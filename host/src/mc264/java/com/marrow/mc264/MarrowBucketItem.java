package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDisplay;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.DispensibleContainerItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.ItemUtils;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * {@link MarrowItem} subclass implementing vanilla {@link DispensibleContainerItem} for an
 * {@code ITEM_BUCKET} unambiguously linked by a single registered custom fluid's
 * {@code MFLX.bucket_hash} (with a bound {@code LiquidBlock}) (#2220).
 *
 * <p>Extends {@link MarrowItem} (matching {@link MarrowProjectileItem}) so every {@code MarrowItem}
 * feature, {@code instanceof MarrowItem} check, {@code useOn}/{@code HOOK_ITEM_ACTION} gate, and
 * {@code MITX}/{@code MIT2} property stays intact.
 */
public final class MarrowBucketItem extends MarrowItem implements DispensibleContainerItem {
    /** Temperature threshold (milli-Kelvin, 1000 K) at or above which pouring uses lava's empty sound. */
    static final int HOT_FLUID_TEMP_MK = 1_000_000;

    private final Mc264Fluids.MarrowFlowingFluid fluid;

    public MarrowBucketItem(
        int defId,
        int itemFlags,
        Item.Properties properties,
        HostCoreRuntime runtime,
        boolean canNestInContainers,
        int continuousUseTicks,
        ItemUseAnimation useAnimOverride,
        ItemDisplay.BarDef barDef,
        Mc264Fluids.MarrowFlowingFluid fluid
    ) {
        super(defId, itemFlags, properties, runtime, canNestInContainers, continuousUseTicks, useAnimOverride, barDef);
        this.fluid = fluid;
    }

    /** Returns the uniquely linked custom {@link Mc264Fluids.MarrowFlowingFluid} poured by this bucket. */
    public Mc264Fluids.MarrowFlowingFluid getContent() {
        return fluid;
    }

    /** Returns the empty-bucket sound for {@code fluid} (lava sound for fluids at or above 1000 K). */
    static SoundEvent emptySoundFor(Mc264Fluids.MarrowFlowingFluid fluid) {
        return fluid != null && fluid.def().tempMk() >= HOT_FLUID_TEMP_MK
            ? SoundEvents.BUCKET_EMPTY_LAVA
            : SoundEvents.BUCKET_EMPTY;
    }

    @Override
    protected InteractionResult fallbackUse(Level level, Player player, InteractionHand hand) {
        InteractionResult base = super.fallbackUse(level, player, hand);
        if (base != InteractionResult.PASS) {
            return base;
        }
        if (level == null || player == null || fluid == null || !fluid.hasLiquidBlock()) {
            return InteractionResult.PASS;
        }
        ItemStack stack = player.getItemInHand(hand);
        BlockHitResult hit = getPlayerPOVHitResult(level, player, ClipContext.Fluid.NONE);
        if (hit == null || hit.getType() != HitResult.Type.BLOCK) {
            return InteractionResult.PASS;
        }
        return pourAtHit(level, player, stack, hit);
    }

    /**
     * Applies vanilla {@link BucketItem#use} permission checks, placement, triggers, stats, and
     * Survival/Creative held-stack exchange for a resolved {@link BlockHitResult}.
     */
    InteractionResult pourAtHit(Level level, Player player, ItemStack stack, BlockHitResult hit) {
        BlockPos clicked = hit.getBlockPos();
        Direction dir = hit.getDirection();
        BlockPos target = clicked.relative(dir);
        if (!level.mayInteract(player, clicked) || !player.mayUseItemAt(target, dir, stack)) {
            return InteractionResult.FAIL;
        }
        if (!emptyContents(player, level, target, hit)) {
            return InteractionResult.FAIL;
        }
        checkExtraContent(player, level, stack, target);
        if (player instanceof ServerPlayer sp) {
            CriteriaTriggers.PLACED_BLOCK.trigger(sp, target, stack);
        }
        player.awardStat(Stats.ITEM_USED.get(this));
        ItemStack result = ItemUtils.createFilledResult(
            stack, player, BucketItem.getEmptySuccessItem(stack, player));
        return InteractionResult.SUCCESS.heldItemTransformedTo(result);
    }

    @Override
    public boolean emptyContents(LivingEntity user, Level level, BlockPos pos, BlockHitResult hit) {
        if (level == null || pos == null || fluid == null || !fluid.hasLiquidBlock()) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        Block block = state.getBlock();
        boolean replaceable = state.canBeReplaced(fluid);
        boolean sneaking = user != null && user.isShiftKeyDown();
        boolean canContainer = !replaceable
            && block instanceof LiquidBlockContainer lbc
            && lbc.canPlaceLiquid(user, level, pos, state, fluid.defaultFluidState());
        boolean canPlace = replaceable || canContainer;
        boolean placeHere = state.isAir() || (canPlace && (!sneaking || hit == null));
        if (!placeHere) {
            return hit != null && emptyContents(user, level, hit.getBlockPos().relative(hit.getDirection()), null);
        }
        if (canContainer && block instanceof LiquidBlockContainer lbc) {
            if (!lbc.placeLiquid(level, pos, state, fluid.getSource())) {
                return false;
            }
            playEmptySound(user, level, pos);
            return true;
        }
        BlockState legacy = fluid.defaultFluidState().createLegacyBlock();
        if (legacy.isAir()) {
            return false;
        }
        if (!level.isClientSide() && replaceable && !isLiquid(state)) {
            level.destroyBlock(pos, true);
        }
        if (level.setBlock(pos, legacy, 11) || state.getFluidState().isSource()) {
            playEmptySound(user, level, pos);
            return true;
        }
        return false;
    }

    @SuppressWarnings("deprecation") // Matches vanilla BucketItem.emptyContents (distinguishes LiquidBlock from waterlogged plants).
    private static boolean isLiquid(BlockState state) {
        return state.liquid();
    }

    private void playEmptySound(LivingEntity user, LevelAccessor level, BlockPos pos) {
        level.playSound(user, pos, emptySoundFor(fluid), SoundSource.BLOCKS, 1.0f, 1.0f);
        level.gameEvent(user, GameEvent.FLUID_PLACE, pos);
    }
}
