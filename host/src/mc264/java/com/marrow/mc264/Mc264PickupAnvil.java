package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.stats.Stats;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.WeakHashMap;
import net.minecraft.core.Holder;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe Minecraft {@code 26.4.1} hooks and sync-op handlers for
 * {@code .ItemPickup} ({@code MIP1}), {@code .AnvilEval} ({@code MAV1}),
 * {@code WorldRead.potion_list}, and {@code WorldRead.potion_id}.
 */
public final class Mc264PickupAnvil {
    private static final int DEFAULT_WATER_COLOR_RGB = 0x0038_5DC6;
    /** Tracks server-side {@code AnvilMenu.cost} slots whose active {@code .AnvilEval} result set {@code xp_cost == 0}. */
    private static final java.util.Set<DataSlot> ZERO_COST_ANVILS =
        java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));
    /** Per-thread {@code WorldWrite.anvil_adjust} armed for the currently executing {@code AnvilMenu.createResult()}. */
    private static final ThreadLocal<HostCoreRuntime.AnvilAdjust> PENDING_ANVIL_ADJUST = new ThreadLocal<>();
    /** Per-thread {@code WorldWrite.anvil_adjust_wear} armed for the currently executing {@code AnvilMenu.createResult()}. */
    private static final ThreadLocal<HostCoreRuntime.AnvilAdjustWear> PENDING_ANVIL_WEAR = new ThreadLocal<>();
    /** Per-menu staged {@code break_chance} ({@code 0.0..=1.0}) from the latest {@code AnvilMenu.createResult()}. */
    private static final java.util.Map<net.minecraft.world.inventory.AnvilMenu, Float> ANVIL_BREAK_CHANCE =
        new java.util.WeakHashMap<>();
    private static volatile boolean hasAnyAnvilBreakChance;
    /** Popped {@code break_chance} active during the currently executing {@code AnvilMenu.onTake}. */
    private static final ThreadLocal<Float> ACTIVE_TAKE_BREAK_CHANCE = new ThreadLocal<>();
    /** Per-thread {@code WorldWrite.anvil_set_consume} staged for the currently executing {@code AnvilMenu.createResult()}. */
    private static final ThreadLocal<HostCoreRuntime.AnvilConsume> PENDING_ANVIL_CONSUME = new ThreadLocal<>();
    /** Per-menu staged {@code (left, right)} consume override from the latest custom {@code anvil_set_result}. */
    private static final java.util.Map<net.minecraft.world.inventory.AnvilMenu, HostCoreRuntime.AnvilConsume> ANVIL_CONSUME =
        new java.util.WeakHashMap<>();
    private static volatile boolean hasAnyAnvilConsume;
    /** Popped {@code AnvilConsume} active during the currently executing {@code AnvilMenu.onTake}. */
    private static final ThreadLocal<HostCoreRuntime.AnvilConsume> ACTIVE_TAKE_CONSUME = new ThreadLocal<>();
    private static volatile boolean hasAnyActiveTakeConsume;

    /**
     * Tail filter on {@code AnvilMenu.mayPickup(Player, boolean)} allowing pickup when a custom
     * {@code .AnvilEval} result explicitly set {@code xp_cost == 0}.
     */
    public static boolean filterAnvilMayPickup(boolean orig, DataSlot cost, boolean hasStack, Player player) {
        if (orig) return true;
        if (!hasStack || cost == null || cost.get() != 0 || player == null) return false;
        if (player instanceof ServerPlayer) {
            return ZERO_COST_ANVILS.contains(cost);
        }
        return player.level().isClientSide();
    }
    private static volatile int cachedPotionSize = -1;
    private static volatile Map<Long, byte[]> cachedPotionIds = Collections.emptyMap();
    /**
     * Per-thread nesting depth suppressing {@code .InventoryAdd} while inside
     * {@code ItemEntity.playerTouch}, {@code AbstractArrow.playerTouch}, {@code .ItemPickup},
     * or an active {@code .InventoryAdd} dispatch.
     */
    private static final ThreadLocal<int[]> SUPPRESS_INVENTORY_ADD_DEPTH =
        ThreadLocal.withInitial(() -> new int[1]);

    private Mc264PickupAnvil() {}

    /** {@code HEAD} hook on {@code AbstractArrow.playerTouch(Player)} suppressing {@code .InventoryAdd}. */
    public static void enterArrowPlayerTouch() {
        SUPPRESS_INVENTORY_ADD_DEPTH.get()[0]++;
    }

    /** {@code FINALLY} hook on {@code AbstractArrow.playerTouch(Player)} restoring {@code .InventoryAdd}. */
    public static void exitArrowPlayerTouch() {
        int[] depth = SUPPRESS_INVENTORY_ADD_DEPTH.get();
        if (depth[0] > 0) {
            depth[0]--;
        }
    }

    static int inventoryAddSuppressDepthForTest() {
        return SUPPRESS_INVENTORY_ADD_DEPTH.get()[0];
    }

    /**
     * Redirects {@code Inventory.add(ItemStack)} inside {@code ItemEntity.playerTouch(Player)}
     * (after vanilla pickup-delay and owner-UUID checks).
     */
    public static boolean onItemEntityInventoryAdd(
        Inventory inv, ItemStack stack, ItemEntity self, Player player
    ) {
        return handleItemEntityInventoryAdd(Mc264Adapter.activeAdapter(), inv, stack, self, player);
    }

    static boolean handleItemEntityInventoryAdd(
        Mc264Adapter ad, Inventory inv, ItemStack stack, ItemEntity self, Player player
    ) {
        if (inv == null) return false;
        int[] depth = SUPPRESS_INVENTORY_ADD_DEPTH.get();
        depth[0]++;
        try {
            if (!(player instanceof ServerPlayer sp) || self == null || self.isRemoved()
                || stack == null || stack.isEmpty()) {
                return inv.add(stack);
            }
            if (ad == null) return inv.add(stack);
            HostCoreRuntime rt = ad.runtime();
            if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
                return inv.add(stack);
            }
            boolean hasPickup = rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP);
            boolean hasTaken = rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN);
            if (!hasPickup && !hasTaken) {
                return inv.add(stack);
            }
            Item item = stack.getItem();
            int origCount = stack.getCount();
            long ih = Mc264PortBeOps.itemHashOf(item);
            int meta = stack.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : ad.internItemStackMeta(stack);
            if (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID) {
                return inv.add(stack);
            }
            int playerId = sp.getId();
            long playerActorId = Mc264Adapter.liveEntityId(playerId);
            int dim = Mc264Adapter.dimensionId(sp.level());
            long itemEntityId = Mc264Adapter.liveEntityId(self.getId());
            int consumed = 0;
            boolean cancelled = false;
            if (hasPickup) {
                Mc264Adapter.refreshActingPlayer(sp);
                long pickupRes = rt.dispatchItemPickup(
                    CombatEntityCodec.PICKUP_KIND_ITEM_ENTITY,
                    playerId,
                    playerActorId,
                    dim,
                    itemEntityId,
                    ih, meta, origCount,
                    self.getX(), self.getY(), self.getZ()
                );
                consumed = HostCoreRuntime.itemPickupConsumed(pickupRes);
                cancelled = HostCoreRuntime.itemPickupCancelled(pickupRes);
                hasTaken = rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN);
            }
            if (consumed <= 0) {
                if (cancelled) {
                    return false;
                }
                int before = (hasTaken && !stack.isEmpty()) ? stack.getCount() : 0;
                int creativeCap = (before > 0 && sp.hasInfiniteMaterials())
                    ? (int) Mc264FakePlayer.applyPlayerInventoryDelta(
                        inv, HostCallCodec.STORAGE_SLOT_ANY, stack, before, 0, true)
                    : before;
                boolean added = inv.add(stack);
                if (hasTaken) {
                    int after = stack.isEmpty() ? 0 : stack.getCount();
                    int taken = Math.min(Math.max(0, before - after), creativeCap);
                    if (taken > 0 && rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN)) {
                        Mc264Adapter.refreshActingPlayer(sp);
                        rt.dispatchItemPickupTaken(playerId, playerActorId, dim, itemEntityId, ih, meta, taken, after);
                    }
                }
                return added;
            }
            ItemStack takenStack = stack.copyWithCount(Math.min(consumed, stack.getCount()));
            if (consumed >= origCount) {
                // Returning true with an empty stack lets ItemEntity.playerTouch run take/discard/stat/onItemPickup.
                stack.setCount(0);
                triggerInventoryChangedForConsumed(sp, takenStack);
                return true;
            }
            stack.shrink(consumed);
            int before = (!cancelled && hasTaken && !stack.isEmpty()) ? stack.getCount() : 0;
            int creativeCap = (before > 0 && sp.hasInfiniteMaterials())
                ? (int) Mc264FakePlayer.applyPlayerInventoryDelta(
                    inv, HostCallCodec.STORAGE_SLOT_ANY, stack, before, 0, true)
                : before;
            boolean added = !cancelled && inv.add(stack);
            int after = stack.isEmpty() ? 0 : stack.getCount();
            int taken = (!cancelled && hasTaken) ? Math.min(Math.max(0, before - after), creativeCap) : 0;
            if (!stack.isEmpty()) {
                self.setItem(stack.copy());
            }
            if (!added) {
                sp.take(self, consumed);
                sp.awardStat(Stats.ITEM_PICKED_UP.get(item), consumed);
                sp.onItemPickup(self);
            }
            triggerInventoryChangedForConsumed(sp, takenStack);
            if (taken > 0 && rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP_TAKEN)) {
                Mc264Adapter.refreshActingPlayer(sp);
                rt.dispatchItemPickupTaken(playerId, playerActorId, dim, itemEntityId, ih, meta, taken, after);
            }
            return added;
        } finally {
            depth[0]--;
        }
    }

    /**
     * Redirects {@code Inventory.add(ItemStack)} inside {@code AbstractArrow.tryPickup(Player)}
     * (the {@code Pickup.ALLOWED} branch, reached only after {@code AbstractArrow.playerTouch}
     * verifies server-side, in-ground/no-physics, and {@code shakeTime <= 0}). Returns {@code true}
     * without calling {@code inv.add} when a mod consumes the arrow, {@code false} without calling
     * {@code inv.add} when a mod cancels with nothing consumed (leaving the arrow untouched), and
     * delegates to {@code inv.add(stack)} otherwise.
     */
    public static boolean onArrowPickup(Inventory inv, ItemStack stack, AbstractArrow self, Player player) {
        if (inv == null) return false;
        if (!(player instanceof ServerPlayer sp) || self == null || self.isRemoved()
            || self.pickup != AbstractArrow.Pickup.ALLOWED) {
            return inv.add(stack);
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return inv.add(stack);
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP)
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return inv.add(stack);
        }
        ItemStack origin = self.getPickupItemStackOrigin();
        if (origin == null || origin.isEmpty()) return inv.add(stack);
        long ih = Mc264PortBeOps.itemHashOf(origin.getItem());
        int meta = origin.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(origin);
        if (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID) return inv.add(stack);
        int[] depth = SUPPRESS_INVENTORY_ADD_DEPTH.get();
        depth[0]++;
        try {
            Mc264Adapter.refreshActingPlayer(sp);
            long pickupRes = rt.dispatchItemPickup(
                CombatEntityCodec.PICKUP_KIND_ARROW,
                sp.getId(),
                Mc264Adapter.liveEntityId(sp.getId()),
                Mc264Adapter.dimensionId(sp.level()),
                Mc264Adapter.liveEntityId(self.getId()),
                ih, meta, 1,
                self.getX(), self.getY(), self.getZ()
            );
            if (HostCoreRuntime.itemPickupConsumed(pickupRes) >= 1) {
                triggerInventoryChangedForConsumed(sp, origin.copyWithCount(1));
                return true;
            }
            if (HostCoreRuntime.itemPickupCancelled(pickupRes)) {
                return false;
            }
            return inv.add(stack);
        } finally {
            depth[0]--;
        }
    }

    /**
     * {@code HEAD_VETO} (returning {@code true} on veto) on {@code Inventory.add(int, ItemStack)}.
     * Dispatches the opt-in server-only {@code .InventoryAdd} hook ({@code PICKUP_KIND_ADDED}) for
     * non-pickup inserts into a non-synthetic, non-removed {@link ServerPlayer} inventory on the
     * server thread. Returns {@code true} only when mods consume the entire stack (leaving
     * {@code stack} empty); otherwise returns {@code false} so vanilla inserts the remainder.
     */
    public static boolean onInventoryAdd(Inventory inv, ItemStack stack) {
        if (inv == null || stack == null || stack.isEmpty()) {
            return false;
        }
        if (!(inv.player instanceof ServerPlayer sp) || sp.isRemoved()) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_INVENTORY_ADD)
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return false;
        }
        if (Mc264FakePlayer.isSyntheticPlayer(sp) || !Mc264Adapter.isOnServerThread(sp.level())) {
            return false;
        }
        int[] depth = SUPPRESS_INVENTORY_ADD_DEPTH.get();
        if (depth[0] > 0) {
            return false;
        }
        int origCount = stack.getCount();
        long ih = Mc264PortBeOps.itemHashOf(stack.getItem());
        int meta = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(stack);
        if (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID) {
            return false;
        }
        depth[0]++;
        try {
            Mc264Adapter.refreshActingPlayer(sp);
            int consumed = rt.dispatchInventoryAdd(
                sp.getId(),
                Mc264Adapter.liveEntityId(sp.getId()),
                Mc264Adapter.dimensionId(sp.level()),
                ih, meta, origCount,
                sp.getX(), sp.getY(), sp.getZ()
            );
            if (consumed <= 0 || stack.isEmpty()) {
                return false;
            }
            int take = Math.min(consumed, stack.getCount());
            ItemStack takenStack = stack.copyWithCount(take);
            stack.shrink(take);
            triggerInventoryChangedForConsumed(sp, inv, takenStack);
            return stack.isEmpty();
        } finally {
            depth[0]--;
        }
    }

    /**
     * Fires {@code minecraft:inventory_changed} once for items absorbed directly by a mod via
     * {@code item_pickup_set_consumed}, so advancements and recipe unlocks still trigger.
     */
    static void triggerInventoryChangedForConsumed(ServerPlayer sp, ItemStack takenStack) {
        triggerInventoryChangedForConsumed(sp, sp != null ? sp.getInventory() : null, takenStack);
    }

    static void triggerInventoryChangedForConsumed(ServerPlayer sp, Inventory inv, ItemStack takenStack) {
        if (sp == null || inv == null || sp.isRemoved() || Mc264FakePlayer.isSyntheticPlayer(sp)
            || takenStack == null || takenStack.isEmpty()) {
            return;
        }
        if (sp.getAdvancements() == null || !sp.isAlive()) {
            return;
        }
        CriteriaTriggers.INVENTORY_CHANGED.trigger(sp, inv, takenStack);
    }

    /**
     * Dispatches {@code .AnvilEval} at the head of {@code AnvilMenu.createResult()} (after
     * {@code Mc264ItemDisplay.shouldVetoAnvil}). Returns {@code -1} to pass to vanilla, {@code 0}
     * after clearing {@code resultSlots[0]} and {@code cost} when vetoed, or a non-negative
     * {@code repairItemCountCost} after populating {@code resultSlots} and {@code cost}.
     */
    public static int onAnvilCreateResult(
        Player player, Container inputSlots, ResultContainer resultSlots, DataSlot cost, String itemName
    ) {
        PENDING_ANVIL_ADJUST.remove();
        PENDING_ANVIL_WEAR.remove();
        PENDING_ANVIL_CONSUME.remove();
        if (cost != null) {
            ZERO_COST_ANVILS.remove(cost);
        }
        if (!(player instanceof ServerPlayer sp) || inputSlots == null || resultSlots == null || cost == null) {
            return -1;
        }
        ItemStack left = inputSlots.getItem(0);
        if (left == null || left.isEmpty()) return -1;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return -1;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ANVIL_EVAL)
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return -1;
        }
        long lh = Mc264PortBeOps.itemHashOf(left.getItem());
        int lm = left.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(left);
        if (lh == 0L || lm == ComponentInternBridge.META_ID_INVALID) return -1;
        ItemStack right = inputSlots.getContainerSize() > 1 ? inputSlots.getItem(1) : ItemStack.EMPTY;
        long rh = 0L;
        int rm = 0;
        int rc = 0;
        if (right != null && !right.isEmpty()) {
            rh = Mc264PortBeOps.itemHashOf(right.getItem());
            rm = right.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : ad.internItemStackMeta(right);
            if (rh == 0L || rm == ComponentInternBridge.META_ID_INVALID) return -1;
            rc = right.getCount();
        }
        Mc264Adapter.refreshActingPlayer(sp);
        HostCoreRuntime.AnvilEvalOutcome outcome = rt.dispatchAnvilEvalOutcome(
            sp.getId(), Mc264Adapter.liveEntityId(sp.getId()),
            Mc264Adapter.dimensionId(sp.level()),
            lh, lm, left.getCount(),
            rh, rm, rc,
            itemName
        );
        if (outcome == null) {
            return -1;
        }
        if (outcome.result() != null) {
            int applied = applyAnvilEvalResult(ad, outcome.result(), resultSlots, cost);
            if (applied >= 0 && !outcome.result().isVeto() && outcome.consume() != null) {
                PENDING_ANVIL_CONSUME.set(outcome.consume());
            }
            return applied;
        }
        if (outcome.adjust() != null) {
            PENDING_ANVIL_ADJUST.set(outcome.adjust());
        }
        if (outcome.wear() != null) {
            PENDING_ANVIL_WEAR.set(outcome.wear());
        }
        return -1;
    }

    /**
     * Applies a {@link HostCoreRuntime.AnvilEvalResult} to {@code resultSlots} and {@code cost}.
     * Returns {@code -1} to pass to vanilla, {@code 0} after clearing the output on veto, or a
     * non-negative {@code repairItemCountCost} for a custom output.
     */
    static int applyAnvilEvalResult(
        Mc264Adapter ad, HostCoreRuntime.AnvilEvalResult res, ResultContainer resultSlots, DataSlot cost
    ) {
        if (cost != null) {
            ZERO_COST_ANVILS.remove(cost);
        }
        if (res == null || resultSlots == null || cost == null) {
            return -1;
        }
        if (res.isVeto()) {
            resultSlots.setItem(0, ItemStack.EMPTY);
            cost.set(0);
            return 0;
        }
        if (ad == null || res.itemHash() == 0L || res.count() <= 0) {
            return -1;
        }
        ItemStack built = MarrowCustomRecipe.buildCraftStack(
            ad, new HostCallCodec.CraftStack(res.itemHash(), res.count(), res.metaId()), "ANVIL_EVAL_OUT_META");
        if (built == null || built.isEmpty()) {
            return -1;
        }
        resultSlots.setItem(0, built);
        int effCost = Math.max(0, res.xpCost());
        cost.set(effCost);
        if (effCost == 0) {
            ZERO_COST_ANVILS.add(cost);
        }
        return Math.max(0, res.materialCost());
    }

    static boolean isZeroCostAnvil(DataSlot cost) {
        return cost != null && ZERO_COST_ANVILS.contains(cost);
    }

    /**
     * Hook invoked immediately after {@code this.onlyRenaming = true} in
     * {@code AnvilMenu.createResult()}. Applies an active {@code WorldWrite.anvil_adjust}
     * pure-rename cost override (including {@code 0}, enabling pickup via
     * {@link #filterAnvilMayPickup}).
     */
    public static void applyAnvilRenameCost(DataSlot cost) {
        HostCoreRuntime.AnvilAdjust adj = PENDING_ANVIL_ADJUST.get();
        if (adj == null || cost == null || adj.renameCost() < 0) {
            return;
        }
        int rc = adj.renameCost();
        cost.set(rc);
        if (rc == 0) {
            ZERO_COST_ANVILS.add(cost);
        } else {
            ZERO_COST_ANVILS.remove(cost);
        }
    }

    /**
     * Hook replacing the {@code 40} constant in {@code AnvilMenu.createResult()}'s
     * {@code cost.get() >= 40 && !player.hasInfiniteMaterials()} check.
     */
    public static int activeAnvilLimit() {
        HostCoreRuntime.AnvilAdjust adj = PENDING_ANVIL_ADJUST.get();
        return adj != null ? adj.effectiveLimit() : CombatEntityCodec.ANVIL_ADJUST_VANILLA_LIMIT;
    }

    /** Clears any armed {@code WorldWrite.anvil_adjust} on every exit of {@code AnvilMenu.createResult()}. */
    public static void clearActiveAnvilAdjust() {
        PENDING_ANVIL_ADJUST.remove();
        PENDING_ANVIL_WEAR.remove();
    }

    /** Clears any staged {@code break_chance} or {@code anvil_set_consume} override for {@code menu}. */
    public static void clearAnvilBreakChance(net.minecraft.world.inventory.AnvilMenu menu) {
        if (menu == null) {
            return;
        }
        if (hasAnyAnvilBreakChance) {
            synchronized (ANVIL_BREAK_CHANCE) {
                if (ANVIL_BREAK_CHANCE.remove(menu) != null) {
                    hasAnyAnvilBreakChance = !ANVIL_BREAK_CHANCE.isEmpty();
                }
            }
        }
        if (hasAnyAnvilConsume) {
            synchronized (ANVIL_CONSUME) {
                if (ANVIL_CONSUME.remove(menu) != null) {
                    hasAnyAnvilConsume = !ANVIL_CONSUME.isEmpty();
                }
            }
        }
    }

    /** Commits any {@code PENDING_ANVIL_CONSUME} produced by {@link #onAnvilCreateResult} onto {@code menu}. */
    public static void commitAnvilConsume(net.minecraft.world.inventory.AnvilMenu menu) {
        HostCoreRuntime.AnvilConsume c = PENDING_ANVIL_CONSUME.get();
        if (c == null) {
            return;
        }
        PENDING_ANVIL_CONSUME.remove();
        if (menu == null) {
            return;
        }
        synchronized (ANVIL_CONSUME) {
            ANVIL_CONSUME.put(menu, c);
            hasAnyAnvilConsume = true;
        }
    }

    /** Clears any staged {@code break_chance} or {@code anvil_set_consume} override when a {@link ServerPlayer} closes an {@code AnvilMenu}. */
    public static void onServerPlayerBeforeCloseContainer(ServerPlayer sp) {
        if ((!hasAnyAnvilBreakChance && !hasAnyAnvilConsume) || sp == null) {
            return;
        }
        if (sp.containerMenu instanceof net.minecraft.world.inventory.AnvilMenu am) {
            clearAnvilBreakChance(am);
        }
    }

    static void setAnvilBreakChance(net.minecraft.world.inventory.AnvilMenu menu, float chance) {
        if (menu == null || !Float.isFinite(chance) || chance < 0.0f || chance > 1.0f) {
            return;
        }
        float norm = chance == 0.0f ? 0.0f : chance;
        synchronized (ANVIL_BREAK_CHANCE) {
            ANVIL_BREAK_CHANCE.put(menu, Float.valueOf(norm));
            hasAnyAnvilBreakChance = true;
        }
    }

    static Float getAnvilBreakChanceForTest(net.minecraft.world.inventory.AnvilMenu menu) {
        if (!hasAnyAnvilBreakChance || menu == null) {
            return null;
        }
        synchronized (ANVIL_BREAK_CHANCE) {
            return ANVIL_BREAK_CHANCE.get(menu);
        }
    }

    static void setPendingAnvilWearForTest(HostCoreRuntime.AnvilAdjustWear wear) {
        if (wear == null) {
            PENDING_ANVIL_WEAR.remove();
        } else {
            PENDING_ANVIL_WEAR.set(wear);
        }
    }

    static void setActiveTakeBreakChanceForTest(Float chance) {
        if (chance == null) {
            ACTIVE_TAKE_BREAK_CHANCE.remove();
        } else {
            ACTIVE_TAKE_BREAK_CHANCE.set(chance);
        }
    }

    /**
     * Hook invoked immediately before {@code broadcastChanges()} at the end of
     * {@code AnvilMenu.createResult()}. Writes any armed {@code prior_work} to
     * {@code DataComponents.REPAIR_COST} on a non-empty result and stages any armed
     * {@code break_chance} for {@code menu}.
     */
    public static void applyAnvilWearBeforeBroadcast(
        net.minecraft.world.inventory.AnvilMenu menu, ResultContainer resultSlots
    ) {
        HostCoreRuntime.AnvilAdjustWear wear = PENDING_ANVIL_WEAR.get();
        if (wear == null) {
            return;
        }
        ItemStack out = resultSlots != null ? resultSlots.getItem(0) : ItemStack.EMPTY;
        if (out == null || out.isEmpty()) {
            clearAnvilBreakChance(menu);
            return;
        }
        if (wear.priorWork() >= 0) {
            out.set(net.minecraft.core.component.DataComponents.REPAIR_COST, Integer.valueOf(wear.priorWork()));
        }
        if (wear.breakChance() >= 0.0f && menu != null) {
            setAnvilBreakChance(menu, wear.breakChance());
        }
    }

    /**
     * Hook at the head of {@code AnvilMenu.onTake(Player, ItemStack)}. Pops any staged
     * {@code break_chance} for {@code menu} before {@code inputSlots.setItem} re-runs
     * {@code createResult()} and clears the menu's entry.
     */
    public static void onAnvilTakeStart(net.minecraft.world.inventory.AnvilMenu menu) {
        ACTIVE_TAKE_BREAK_CHANCE.remove();
        ACTIVE_TAKE_CONSUME.remove();
        hasAnyActiveTakeConsume = false;
        if (menu == null) {
            return;
        }
        if (hasAnyAnvilBreakChance) {
            Float ch;
            synchronized (ANVIL_BREAK_CHANCE) {
                ch = ANVIL_BREAK_CHANCE.remove(menu);
                if (ch != null) {
                    hasAnyAnvilBreakChance = !ANVIL_BREAK_CHANCE.isEmpty();
                }
            }
            if (ch != null) {
                ACTIVE_TAKE_BREAK_CHANCE.set(ch);
            }
        }
        if (hasAnyAnvilConsume) {
            HostCoreRuntime.AnvilConsume c;
            synchronized (ANVIL_CONSUME) {
                c = ANVIL_CONSUME.remove(menu);
                if (c != null) {
                    hasAnyAnvilConsume = !ANVIL_CONSUME.isEmpty();
                }
            }
            if (c != null) {
                ACTIVE_TAKE_CONSUME.set(c);
                hasAnyActiveTakeConsume = true;
            }
        }
    }

    /**
     * Redirects {@code ItemStack.shrink(int)} on slot 1 inside {@code AnvilMenu.onTake}. Skips
     * vanilla's in-place shrink when an explicit {@code right >= 0} consume override is active
     * (handled in {@link #onAnvilTakeSetItem}).
     */
    public static void onAnvilTakeShrinkRight(ItemStack stack, int amount) {
        if (hasAnyActiveTakeConsume) {
            HostCoreRuntime.AnvilConsume c = ACTIVE_TAKE_CONSUME.get();
            if (c != null && c.right() >= 0) {
                return;
            }
        }
        stack.shrink(amount);
    }

    /**
     * Redirects {@code Container.setItem(int, ItemStack)} inside {@code AnvilMenu.onTake}. Applies
     * the popped {@code WorldWrite.anvil_set_consume} count for slot {@code 0} (left) or {@code 1}
     * (right). When {@code slot == 0} and {@code left == 0}, re-sets the existing stack so
     * {@code slotsChanged} -> {@code createResult()} runs after vanilla's {@code cost.set(0)}.
     */
    public static void onAnvilTakeSetItem(Container inputSlots, int slot, ItemStack vanillaReplacement) {
        if (!hasAnyActiveTakeConsume) {
            inputSlots.setItem(slot, vanillaReplacement);
            return;
        }
        HostCoreRuntime.AnvilConsume c = ACTIVE_TAKE_CONSUME.get();
        int want = c == null ? -1 : (slot == 0 ? c.left() : (slot == 1 ? c.right() : -1));
        if (want < 0) {
            inputSlots.setItem(slot, vanillaReplacement);
            return;
        }
        if (want == 0) {
            if (slot == 0) {
                inputSlots.setItem(0, inputSlots.getItem(0));
            }
            return;
        }
        ItemStack cur = inputSlots.getItem(slot);
        if (cur == null || cur.isEmpty()) {
            inputSlots.setItem(slot, ItemStack.EMPTY);
            return;
        }
        int rem = cur.getCount() - Math.min(want, cur.getCount());
        if (rem <= 0) {
            inputSlots.setItem(slot, ItemStack.EMPTY);
        } else {
            ItemStack next = cur.copy();
            next.setCount(rem);
            inputSlots.setItem(slot, next);
        }
    }

    static void setActiveTakeConsumeForTest(HostCoreRuntime.AnvilConsume c) {
        if (c == null) {
            ACTIVE_TAKE_CONSUME.remove();
            hasAnyActiveTakeConsume = false;
        } else {
            ACTIVE_TAKE_CONSUME.set(c);
            hasAnyActiveTakeConsume = true;
        }
    }

    /** Hook before every return of {@code AnvilMenu.onTake(Player, ItemStack)}. */
    public static void onAnvilTakeEnd() {
        ACTIVE_TAKE_BREAK_CHANCE.remove();
        ACTIVE_TAKE_CONSUME.remove();
        hasAnyActiveTakeConsume = false;
    }

    /**
     * Redirects {@code RandomSource.nextFloat()} inside {@code AnvilMenu.lambda$onTake$0} (compared
     * against {@code < 0.12f} after {@code Player.hasInfiniteMaterials()} and {@code BlockTags.ANVIL}).
     * Returns {@code 1.0f} to skip damage, {@code 0.0f} to force damage, or {@code rng.nextFloat()}
     * when no {@code anvil_adjust_wear} break chance is active.
     */
    public static float rollAnvilBreak(net.minecraft.util.RandomSource rng) {
        Float ch = ACTIVE_TAKE_BREAK_CHANCE.get();
        if (ch == null) {
            return rng.nextFloat();
        }
        float c = ch.floatValue();
        if (c <= 0.0f) {
            return 1.0f;
        }
        if (c >= 1.0f) {
            return 0.0f;
        }
        return rng.nextFloat() < c ? 0.0f : 1.0f;
    }

    /** Handles {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_ANVIL_ADJUST_WEAR} (8 B -> 1 B bool). */
    static int syncAnvilAdjustWear(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != com.marrow.hostcore.ServerPolicyCodec.ANVIL_ADJUST_WEAR_REQ_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        float breakChance = Float.intBitsToFloat(HostCallCodec.getLe32(in, 0));
        int priorWork = HostCallCodec.getLe32(in, 4);
        if (!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilAdjustWear(breakChance, priorWork)) {
            out[0] = 0;
            return 1;
        }
        out[0] = HostCoreRuntime.setActiveAnvilAdjustWear(breakChance, priorWork) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Handles {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_ANVIL_SET_CONSUME} (8 B -> 1 B bool). */
    static int syncAnvilSetConsume(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != com.marrow.hostcore.ServerPolicyCodec.ANVIL_SET_CONSUME_REQ_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int left = HostCallCodec.getLe32(in, 0);
        int right = HostCallCodec.getLe32(in, 4);
        if (!com.marrow.hostcore.ServerPolicyCodec.isValidAnvilConsume(left, right)) {
            out[0] = 0;
            return 1;
        }
        out[0] = HostCoreRuntime.setActiveAnvilConsume(left, right) ? (byte) 1 : (byte) 0;
        return 1;
    }

    static void setPendingAnvilAdjustForTest(HostCoreRuntime.AnvilAdjust adj) {
        if (adj == null) {
            PENDING_ANVIL_ADJUST.remove();
        } else {
            PENDING_ANVIL_ADJUST.set(adj);
        }
    }

    /**
     * Client-hooked (dedicated-server-safe signature) predicate injected into
     * {@code AnvilScreen.extractLabels} right after {@code LocalPlayer.hasInfiniteMaterials()}.
     * Shows the actual {@code container.repair.cost} when {@code cost >= 40} and the result slot
     * (index {@code 2}) holds an item, keeping vanilla "Too Expensive!" when slot 2 is empty.
     */
    public static boolean shouldShowAnvilCost(boolean hasInfiniteMaterials, AbstractContainerMenu menu) {
        if (hasInfiniteMaterials) {
            return true;
        }
        return menu != null && menu.slots.size() > 2 && menu.getSlot(2).hasItem();
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_ANVIL_ADJUST} (8 B -> 1 B bool). */
    static int syncAnvilAdjust(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != CombatEntityCodec.ANVIL_ADJUST_REQ_BYTES
            || in.length < CombatEntityCodec.ANVIL_ADJUST_REQ_BYTES || outCap < 1 || out.length < 1) {
            return -1;
        }
        int limit = le32(in, 0);
        int renameCost = le32(in, 4);
        if (!CombatEntityCodec.isValidAnvilAdjust(limit, renameCost)) {
            out[0] = 0;
            return 1;
        }
        out[0] = HostCoreRuntime.setActiveAnvilAdjust(limit, renameCost) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_ANVIL_SET_RESULT} (24 B -> 1 B bool). */
    static int syncAnvilSetResult(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != CombatEntityCodec.ANVIL_SET_RESULT_REQ_BYTES
            || in.length < CombatEntityCodec.ANVIL_SET_RESULT_REQ_BYTES || outCap < 1 || out.length < 1) {
            return -1;
        }
        long ih = le64(in, 0);
        int meta = le32(in, 8);
        int count = le32(in, 12);
        int xpCost = le32(in, 16);
        int matCost = le32(in, 20);
        boolean isVeto = ih == 0L && meta == ComponentInternBridge.META_ID_EMPTY
            && count == 0 && xpCost == 0 && matCost == 0;
        if (!isVeto && (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID
            || count <= 0 || count > 99 || xpCost < 0 || matCost < 0)) {
            out[0] = 0;
            return 1;
        }
        boolean ok = HostCoreRuntime.setActiveAnvilResult(
            isVeto
                ? HostCoreRuntime.AnvilEvalResult.VETO
                : new HostCoreRuntime.AnvilEvalResult(ih, meta, count, xpCost, matCost));
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Staged server-side {@code .GrindstoneEval} override consumed once in {@link #onGrindstoneTake}. */
    record GrindstoneOverride(int xp, ItemStack remTop, ItemStack remBottom) {}

    private static final WeakHashMap<GrindstoneMenu, GrindstoneOverride> GRINDSTONE_OVERRIDES = new WeakHashMap<>();
    private static volatile boolean hasGrindstoneOverrides;
    private static final ThreadLocal<GrindstoneMenu> SUPPRESS_GRINDSTONE_EVAL = new ThreadLocal<>();

    /** Clears all staged server-side {@code .GrindstoneEval} overrides (world load, server stop, pack swap, uninstall). */
    public static void reset() {
        PENDING_ANVIL_ADJUST.remove();
        PENDING_ANVIL_WEAR.remove();
        PENDING_ANVIL_CONSUME.remove();
        ACTIVE_TAKE_BREAK_CHANCE.remove();
        ACTIVE_TAKE_CONSUME.remove();
        hasAnyActiveTakeConsume = false;
        if (hasAnyAnvilConsume) {
            synchronized (ANVIL_CONSUME) {
                ANVIL_CONSUME.clear();
                hasAnyAnvilConsume = false;
            }
        }
        if (hasAnyAnvilBreakChance) {
            synchronized (ANVIL_BREAK_CHANCE) {
                ANVIL_BREAK_CHANCE.clear();
                hasAnyAnvilBreakChance = false;
            }
        }
        if (!hasGrindstoneOverrides) {
            return;
        }
        synchronized (GRINDSTONE_OVERRIDES) {
            GRINDSTONE_OVERRIDES.clear();
            hasGrindstoneOverrides = false;
        }
    }

    private static void putGrindstoneOverride(GrindstoneMenu menu, GrindstoneOverride ov) {
        if (menu == null || ov == null) return;
        synchronized (GRINDSTONE_OVERRIDES) {
            GRINDSTONE_OVERRIDES.put(menu, ov);
            hasGrindstoneOverrides = true;
        }
    }

    private static GrindstoneOverride removeGrindstoneOverride(GrindstoneMenu menu) {
        if (!hasGrindstoneOverrides || menu == null) return null;
        synchronized (GRINDSTONE_OVERRIDES) {
            GrindstoneOverride prev = GRINDSTONE_OVERRIDES.remove(menu);
            if (GRINDSTONE_OVERRIDES.isEmpty()) {
                hasGrindstoneOverrides = false;
            }
            return prev;
        }
    }

    static boolean hasGrindstoneOverrideForTest(GrindstoneMenu menu) {
        if (!hasGrindstoneOverrides || menu == null) return false;
        synchronized (GRINDSTONE_OVERRIDES) {
            return GRINDSTONE_OVERRIDES.containsKey(menu);
        }
    }

    static void putGrindstoneOverrideForTest(GrindstoneMenu menu, GrindstoneOverride ov) {
        putGrindstoneOverride(menu, ov);
    }

    /** {@code HEAD} hook on {@code GrindstoneMenu.removed(Player)} clearing any staged override. */
    public static void onGrindstoneRemoved(GrindstoneMenu menu) {
        removeGrindstoneOverride(menu);
    }

    private static ServerPlayer resolveGrindstoneServerPlayer(GrindstoneMenu menu) {
        if (menu == null || menu.slots.size() <= 3) return null;
        Container c = menu.slots.get(3).container;
        if (c instanceof Inventory inv && inv.player instanceof ServerPlayer sp) {
            return sp;
        }
        return null;
    }

    private static int vanillaGrindstoneXpFromItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        int sum = 0;
        ItemEnchantments enchants = EnchantmentHelper.getEnchantmentsForCrafting(stack);
        for (Object2IntMap.Entry<Holder<Enchantment>> e : enchants.entrySet()) {
            Holder<Enchantment> holder = e.getKey();
            if (!holder.is(EnchantmentTags.CURSE)) {
                sum += holder.value().getMinCost(e.getIntValue());
            }
        }
        return sum;
    }

    /**
     * Returns vanilla's deterministic minimum grindstone XP ({@code ceil(sum / 2.0)}, or {@code 0}
     * when no non-curse enchantments are present). On take, vanilla awards
     * {@code min + random.nextInt(min)} when {@code min > 0}.
     */
    static int computeVanillaGrindstoneXpMin(ItemStack top, ItemStack bottom) {
        int sum = vanillaGrindstoneXpFromItem(top) + vanillaGrindstoneXpFromItem(bottom);
        return sum > 0 ? (int) Math.ceil(sum / 2.0d) : 0;
    }

    /**
     * Dispatches {@code .GrindstoneEval} at the end of {@code GrindstoneMenu.createResult()}
     * (right before {@code broadcastChanges()}) on the server whenever at least one input slot is
     * non-empty.
     */
    public static void onGrindstoneCreateResult(
        GrindstoneMenu menu, Container repairSlots, Container resultSlots
    ) {
        if (menu == null || repairSlots == null || resultSlots == null) {
            return;
        }
        removeGrindstoneOverride(menu);
        if (SUPPRESS_GRINDSTONE_EVAL.get() == menu) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_GRINDSTONE_EVAL)
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return;
        }
        ServerPlayer sp = resolveGrindstoneServerPlayer(menu);
        if (sp == null) return;
        ItemStack top = repairSlots.getContainerSize() > 0 ? repairSlots.getItem(0) : ItemStack.EMPTY;
        ItemStack bottom = repairSlots.getContainerSize() > 1 ? repairSlots.getItem(1) : ItemStack.EMPTY;
        boolean topEmpty = top == null || top.isEmpty();
        boolean bottomEmpty = bottom == null || bottom.isEmpty();
        if (topEmpty && bottomEmpty) {
            return;
        }
        long th = 0L; int tm = 0; int tc = 0;
        if (!topEmpty) {
            th = Mc264PortBeOps.itemHashOf(top.getItem());
            tm = top.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : ad.internItemStackMeta(top);
            if (th == 0L || tm == ComponentInternBridge.META_ID_INVALID) return;
            tc = top.getCount();
        }
        long bh = 0L; int bm = 0; int bc = 0;
        if (!bottomEmpty) {
            bh = Mc264PortBeOps.itemHashOf(bottom.getItem());
            bm = bottom.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : ad.internItemStackMeta(bottom);
            if (bh == 0L || bm == ComponentInternBridge.META_ID_INVALID) return;
            bc = bottom.getCount();
        }
        ItemStack vanillaRes = resultSlots.getContainerSize() > 0 ? resultSlots.getItem(0) : ItemStack.EMPTY;
        long rh = 0L; int rm = 0; int rc = 0;
        if (vanillaRes != null && !vanillaRes.isEmpty()) {
            rh = Mc264PortBeOps.itemHashOf(vanillaRes.getItem());
            rm = vanillaRes.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : ad.internItemStackMeta(vanillaRes);
            if (rh == 0L || rm == ComponentInternBridge.META_ID_INVALID) return;
            rc = vanillaRes.getCount();
        }
        int minXp = computeVanillaGrindstoneXpMin(top, bottom);
        HostCoreRuntime.GrindstoneEvalResult res = rt.dispatchGrindstoneEval(
            sp.getId(), Mc264Adapter.liveEntityId(sp.getId()),
            Mc264Adapter.dimensionId(sp.level()),
            th, tm, tc,
            bh, bm, bc,
            rh, rm, rc,
            minXp
        );
        if (res != null) {
            applyGrindstoneEvalResult(ad, menu, res, resultSlots);
        }
    }

    /**
     * Applies a {@link HostCoreRuntime.GrindstoneEvalResult} to {@code resultSlots} and stages any
     * non-veto override for {@code menu}. Builds all non-empty stacks before mutating
     * {@code resultSlots} so unresolvable metadata fails closed without losing remainders.
     */
    static boolean applyGrindstoneEvalResult(
        Mc264Adapter ad, GrindstoneMenu menu, HostCoreRuntime.GrindstoneEvalResult res, Container resultSlots
    ) {
        removeGrindstoneOverride(menu);
        if (res == null || resultSlots == null) {
            return false;
        }
        if (res.isVeto()) {
            resultSlots.setItem(0, ItemStack.EMPTY);
            return true;
        }
        if (ad == null || res.itemHash() == 0L || res.count() <= 0 || res.count() > 99
            || res.xp() < CombatEntityCodec.GRINDSTONE_XP_KEEP || res.xp() > CombatEntityCodec.GRINDSTONE_XP_MAX) {
            return false;
        }
        ItemStack built = MarrowCustomRecipe.buildCraftStack(
            ad, new HostCallCodec.CraftStack(res.itemHash(), res.count(), res.metaId()), "GRINDSTONE_EVAL_OUT_META");
        if (built == null || built.isEmpty()) {
            return false;
        }
        ItemStack remTop = ItemStack.EMPTY;
        if (res.remTopHash() != 0L || res.remTopCount() != 0 || res.remTopMeta() != 0) {
            if (res.remTopHash() == 0L || res.remTopCount() <= 0 || res.remTopCount() > 99) return false;
            remTop = MarrowCustomRecipe.buildCraftStack(
                ad, new HostCallCodec.CraftStack(res.remTopHash(), res.remTopCount(), res.remTopMeta()),
                "GRINDSTONE_EVAL_REM_TOP_META");
            if (remTop == null || remTop.isEmpty()) return false;
        }
        ItemStack remBottom = ItemStack.EMPTY;
        if (res.remBottomHash() != 0L || res.remBottomCount() != 0 || res.remBottomMeta() != 0) {
            if (res.remBottomHash() == 0L || res.remBottomCount() <= 0 || res.remBottomCount() > 99) return false;
            remBottom = MarrowCustomRecipe.buildCraftStack(
                ad, new HostCallCodec.CraftStack(res.remBottomHash(), res.remBottomCount(), res.remBottomMeta()),
                "GRINDSTONE_EVAL_REM_BOTTOM_META");
            if (remBottom == null || remBottom.isEmpty()) return false;
        }
        resultSlots.setItem(0, built);
        if (menu != null) {
            putGrindstoneOverride(menu, new GrindstoneOverride(res.xp(), remTop, remBottom));
        }
        return true;
    }

    /**
     * {@code HEAD} hook on {@code GrindstoneMenu$4.onTake(Player, ItemStack)}. Returns {@code true}
     * when a staged {@code .GrindstoneEval} override handled XP, level event {@code 1042}, and
     * input-slot remainders (replacing vanilla's {@code onTake}).
     */
    public static boolean onGrindstoneTake(
        GrindstoneMenu menu, ContainerLevelAccess access, Container repairSlots, Player player, ItemStack taken
    ) {
        if (!hasGrindstoneOverrides || !(player instanceof ServerPlayer) || menu == null || repairSlots == null) {
            return false;
        }
        GrindstoneOverride ov = removeGrindstoneOverride(menu);
        if (ov == null) {
            return false;
        }
        applyGrindstoneTake(menu, access, repairSlots, ov);
        return true;
    }

    static void applyGrindstoneTake(
        GrindstoneMenu menu, ContainerLevelAccess access, Container repairSlots, GrindstoneOverride ov
    ) {
        final int vanillaMin = ov.xp() == CombatEntityCodec.GRINDSTONE_XP_KEEP
            ? computeVanillaGrindstoneXpMin(
                repairSlots.getContainerSize() > 0 ? repairSlots.getItem(0) : ItemStack.EMPTY,
                repairSlots.getContainerSize() > 1 ? repairSlots.getItem(1) : ItemStack.EMPTY)
            : 0;
        if (access != null) {
            access.execute((level, pos) -> {
                if (level instanceof ServerLevel sl) {
                    int xp = ov.xp() >= 0
                        ? ov.xp()
                        : (vanillaMin > 0 ? vanillaMin + sl.getRandom().nextInt(vanillaMin) : 0);
                    if (xp > 0) {
                        ExperienceOrb.award(sl, Vec3.atCenterOf(pos), xp);
                    }
                }
                level.levelEvent(1042, pos, 0);
            });
        }
        ItemStack rt = ov.remTop() == null || ov.remTop().isEmpty() ? ItemStack.EMPTY : ov.remTop().copy();
        ItemStack rb = ov.remBottom() == null || ov.remBottom().isEmpty() ? ItemStack.EMPTY : ov.remBottom().copy();
        // Suppress the intermediate createResult() triggered by setItem(0, rt) while slot 1 still
        // holds the previous input; setItem(1, rb) then triggers a single clean re-evaluation.
        GrindstoneMenu prevSuppressed = SUPPRESS_GRINDSTONE_EVAL.get();
        SUPPRESS_GRINDSTONE_EVAL.set(menu);
        try {
            repairSlots.setItem(0, rt);
        } finally {
            if (prevSuppressed != null) SUPPRESS_GRINDSTONE_EVAL.set(prevSuppressed);
            else SUPPRESS_GRINDSTONE_EVAL.remove();
        }
        repairSlots.setItem(1, rb);
    }

    private static boolean isValidGrindstoneStack(long hash, int meta, int count, boolean allowEmpty) {
        if (hash == 0L && meta == ComponentInternBridge.META_ID_EMPTY && count == 0) {
            return allowEmpty;
        }
        return hash != 0L && meta != ComponentInternBridge.META_ID_INVALID && count > 0 && count <= 99;
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_GRINDSTONE_SET_RESULT} (52 B set or 1 B commit/rollback -> 1 B bool). */
    static int syncGrindstoneSetResult(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (inLen == 1) {
            if (in.length < 1) return -1;
            byte cmd = in[0];
            if (cmd == CombatEntityCodec.GRINDSTONE_SET_COMMIT) {
                out[0] = HostCoreRuntime.commitActiveGrindstoneResult() ? (byte) 1 : (byte) 0;
                return 1;
            }
            if (cmd == CombatEntityCodec.GRINDSTONE_SET_ROLLBACK) {
                out[0] = HostCoreRuntime.rollbackActiveGrindstoneResult() ? (byte) 1 : (byte) 0;
                return 1;
            }
            return -1;
        }
        if (inLen != CombatEntityCodec.GRINDSTONE_SET_RESULT_REQ_BYTES
            || in.length < CombatEntityCodec.GRINDSTONE_SET_RESULT_REQ_BYTES) {
            return -1;
        }
        long rh = le64(in, 0);
        int rm = le32(in, 8);
        int rc = le32(in, 12);
        int xp = le32(in, 16);
        long th = le64(in, 20);
        int tm = le32(in, 28);
        int tc = le32(in, 32);
        long bh = le64(in, 36);
        int bm = le32(in, 44);
        int bc = le32(in, 48);
        boolean isVeto = rh == 0L && rm == ComponentInternBridge.META_ID_EMPTY && rc == 0 && xp == 0
            && th == 0L && tm == ComponentInternBridge.META_ID_EMPTY && tc == 0
            && bh == 0L && bm == ComponentInternBridge.META_ID_EMPTY && bc == 0;
        if (!isVeto && (!isValidGrindstoneStack(rh, rm, rc, false)
            || xp < CombatEntityCodec.GRINDSTONE_XP_KEEP || xp > CombatEntityCodec.GRINDSTONE_XP_MAX
            || !isValidGrindstoneStack(th, tm, tc, true)
            || !isValidGrindstoneStack(bh, bm, bc, true))) {
            out[0] = 0;
            return 1;
        }
        boolean ok = HostCoreRuntime.setActiveGrindstoneResult(
            isVeto
                ? HostCoreRuntime.GrindstoneEvalResult.VETO
                : new HostCoreRuntime.GrindstoneEvalResult(rh, rm, rc, xp, th, tm, tc, bh, bm, bc));
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_POTION_LIST} (8 B -> 4 + 32*N B, common). */
    static int syncPotionList(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 8 || in.length < 8 || outCap < 4 || out.length < 4) {
            return -1;
        }
        long offset = Integer.toUnsignedLong(le32(in, 0));
        int want = le32(in, 4);
        if (want <= 0 || want > CombatEntityCodec.POTION_LIST_MAX_BATCH) {
            return -1;
        }
        int need = 4 + want * CombatEntityCodec.POTION_INFO_BYTES;
        if (outCap < need || out.length < need) {
            return -1;
        }
        int total = BuiltInRegistries.POTION.size();
        int written = 0;
        for (long idx = offset; idx < total && written < want; idx++) {
            Potion potion = BuiltInRegistries.POTION.byId((int) idx);
            if (potion == null) continue;
            Identifier id = BuiltInRegistries.POTION.getKey(potion);
            if (id == null) continue;
            long idHash = Xxh64.hash(id.toString());
            List<MobEffectInstance> effects = potion.getEffects();
            int flags = 0;
            long primaryHash = 0L;
            int primaryDur = 0;
            int primaryAmp = 0;
            int effCount = effects != null ? effects.size() : 0;
            if (effCount > 0) {
                flags |= CombatEntityCodec.POTION_FLAG_HAS_EFFECTS;
                for (int i = 0; i < effCount; i++) {
                    MobEffectInstance inst = effects.get(i);
                    MobEffect eff = inst.getEffect().value();
                    MobEffectCategory cat = eff.getCategory();
                    if (cat == MobEffectCategory.HARMFUL) flags |= CombatEntityCodec.POTION_FLAG_HARMFUL;
                    else if (cat == MobEffectCategory.BENEFICIAL) flags |= CombatEntityCodec.POTION_FLAG_BENEFICIAL;
                    if (i == 0) {
                        Identifier eid = BuiltInRegistries.MOB_EFFECT.getKey(eff);
                        if (eid != null) primaryHash = Xxh64.hash(eid.toString());
                        primaryDur = inst.getDuration();
                        primaryAmp = Math.clamp(inst.getAmplifier(), 0, 0xFFFF);
                    }
                }
            }
            if (potion.hasInstantEffects()) {
                flags |= CombatEntityCodec.POTION_FLAG_INSTANT;
            }
            int color = (effCount > 0
                ? PotionContents.getColorOptional(effects).orElse(DEFAULT_WATER_COLOR_RGB)
                : DEFAULT_WATER_COLOR_RGB) & 0x00FF_FFFF;
            int at = 4 + written * CombatEntityCodec.POTION_INFO_BYTES;
            putLe64(out, at, idHash);
            putLe64(out, at + 8, primaryHash);
            putLe32(out, at + 16, color);
            putLe32(out, at + 20, flags);
            putLe32(out, at + 24, primaryDur);
            putLe16(out, at + 28, primaryAmp);
            putLe16(out, at + 30, Math.min(effCount, 0xFFFF));
            written++;
        }
        putLe32(out, 0, written);
        return 4 + written * CombatEntityCodec.POTION_INFO_BYTES;
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_POTION_ID} (8 B -> 4 + len B, common). */
    static int syncPotionId(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 8 || in.length < 8 || outCap < 4 || out.length < 4) {
            return -1;
        }
        long hash = le64(in, 0);
        if (hash == 0L) {
            putLe32(out, 0, 0);
            return 4;
        }
        int sz = BuiltInRegistries.POTION.size();
        Map<Long, byte[]> map = cachedPotionIds;
        if (cachedPotionSize != sz) {
            HashMap<Long, byte[]> next = new HashMap<>(Math.max(16, sz * 2));
            for (Identifier id : BuiltInRegistries.POTION.keySet()) {
                String s = id.toString();
                byte[] b = s.getBytes(StandardCharsets.UTF_8);
                if (b.length <= CombatEntityCodec.POTION_ID_MAX_BYTES) {
                    next.putIfAbsent(Long.valueOf(Xxh64.hash(s)), b);
                }
            }
            map = Collections.unmodifiableMap(next);
            cachedPotionIds = map;
            cachedPotionSize = sz;
        }
        byte[] hit = map.get(Long.valueOf(hash));
        if (hit == null) {
            putLe32(out, 0, 0);
            return 4;
        }
        if (4 + hit.length > outCap || 4 + hit.length > out.length) {
            return -1;
        }
        putLe32(out, 0, hit.length);
        System.arraycopy(hit, 0, out, 4, hit.length);
        return 4 + hit.length;
    }

    private static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    static void putLe64(byte[] b, int off, long v) {
        putLe32(b, off, (int) v);
        putLe32(b, off + 4, (int) (v >>> 32));
    }

    static long le64(byte[] b, int off) {
        return Integer.toUnsignedLong(le32(b, off))
            | (Integer.toUnsignedLong(le32(b, off + 4)) << 32);
    }

    // -----------------------------------------------------------------------
    // .ItemLost (EXT_HOOK_ID_ITEM_LOST, MIL1, 80 B)
    // -----------------------------------------------------------------------

    private record PendingItemLoss(
        ItemEntity entity,
        long entityBits,
        int dim,
        double x,
        double y,
        double z,
        int reason,
        long throwerHi,
        long throwerLo,
        long itemHash,
        int count,
        int metaId
    ) {}

    private static final AtomicInteger ACTIVE_DAMAGE_LOSSES = new AtomicInteger();
    private static final ThreadLocal<java.util.ArrayDeque<PendingItemLoss>> PENDING_DAMAGE_LOSS =
        ThreadLocal.withInitial(java.util.ArrayDeque::new);

    private static PendingItemLoss captureItemLoss(
        Mc264Adapter ad, ItemEntity self, ServerLevel level, ItemStack stack, int reason
    ) {
        if (ad == null || self == null || level == null || self.isRemoved()) {
            return null;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ITEM_LOST)
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return null;
        }
        MinecraftServer srv = level.getServer();
        if (srv == null || !srv.isSameThread()) {
            return null;
        }
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        int count = stack.getCount();
        if (count <= 0) {
            return null;
        }
        double x = self.getX();
        double y = self.getY();
        double z = self.getZ();
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return null;
        }
        long itemHash = Mc264PortBeOps.itemHashOf(stack.getItem());
        if (itemHash == 0L) {
            return null;
        }
        int metaId = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(stack);
        if (metaId == ComponentInternBridge.META_ID_INVALID) {
            metaId = ComponentInternBridge.META_ID_EMPTY;
        }
        long throwerHi = 0L;
        long throwerLo = 0L;
        if (self instanceof ItemEntityAccess acc) {
            EntityReference<Entity> ref = acc.marrow$getThrower();
            if (ref != null) {
                UUID u = ref.getUUID();
                if (u != null) {
                    throwerHi = u.getMostSignificantBits();
                    throwerLo = u.getLeastSignificantBits();
                }
            }
        }
        return new PendingItemLoss(
            self,
            Mc264Adapter.liveEntityId(self.getId()),
            Mc264Adapter.dimensionId(level),
            x, y, z,
            reason,
            throwerHi, throwerLo,
            itemHash, count, metaId
        );
    }

    private static void emitItemLoss(Mc264Adapter ad, PendingItemLoss loss) {
        if (ad == null || loss == null || !loss.entity().isRemoved()) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null) {
            return;
        }
        rt.dispatchItemLost(
            loss.entityBits(), loss.dim(), loss.x(), loss.y(), loss.z(),
            loss.reason(), loss.throwerHi(), loss.throwerLo(),
            loss.itemHash(), loss.count(), loss.metaId()
        );
    }

    /**
     * Redirects the end-of-lifetime ({@code age >= 6000}, ordinal 1) {@code ItemEntity.discard()}
     * inside {@code ItemEntity.tick()}. Does not hook the ordinal-0 {@code getItem().isEmpty()} discard.
     */
    public static void onItemEntityAgeDiscard(ItemEntity self) {
        if (self == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        PendingItemLoss loss = (ad != null && self.level() instanceof ServerLevel sl)
            ? captureItemLoss(ad, self, sl, self.getItem(), HostCoreRuntime.ITEM_LOST_AGE)
            : null;
        self.discard();
        if (loss != null) {
            emitItemLoss(ad, loss);
        }
    }

    /**
     * Redirects {@code ItemStack.onDestroyed(ItemEntity)} inside {@code ItemEntity.hurtServer}
     * (reached only when {@code health <= 0}) to snapshot the stack and components before
     * {@code onDestroyed} can mutate or clear them. Skips {@link DamageTypes#GENERIC_KILL}.
     */
    public static void onItemEntityBeforeDamageDestroy(
        ItemStack stack, ItemEntity self, ServerLevel level, DamageSource source
    ) {
        PendingItemLoss loss = null;
        if (source == null || !source.is(DamageTypes.GENERIC_KILL)) {
            Mc264Adapter ad = Mc264Adapter.activeAdapter();
            if (ad != null) {
                loss = captureItemLoss(ad, self, level, stack, HostCoreRuntime.ITEM_LOST_DAMAGE);
            }
        }
        if (loss != null) {
            PENDING_DAMAGE_LOSS.get().addLast(loss);
            ACTIVE_DAMAGE_LOSSES.incrementAndGet();
        }
        try {
            if (stack != null) {
                stack.onDestroyed(self);
            }
        } catch (Throwable t) {
            if (loss != null) {
                popPendingDamageLoss(self);
            }
            throw t;
        }
    }

    /**
     * Redirects {@code ItemEntity.discard()} inside {@code ItemEntity.hurtServer} right after
     * {@code ItemStack.onDestroyed(ItemEntity)}, dispatching {@code ITEM_LOST_DAMAGE} once after
     * the entity is actually removed.
     */
    public static void onItemEntityDamageDiscard(ItemEntity self) {
        if (self == null) {
            return;
        }
        PendingItemLoss loss = ACTIVE_DAMAGE_LOSSES.get() > 0 ? popPendingDamageLoss(self) : null;
        self.discard();
        if (loss != null) {
            emitItemLoss(Mc264Adapter.activeAdapter(), loss);
        }
    }

    private static PendingItemLoss popPendingDamageLoss(ItemEntity self) {
        java.util.ArrayDeque<PendingItemLoss> q = PENDING_DAMAGE_LOSS.get();
        PendingItemLoss top = q.peekLast();
        if (top != null && top.entity() == self) {
            q.removeLast();
            ACTIVE_DAMAGE_LOSSES.decrementAndGet();
            return top;
        }
        return null;
    }

    /**
     * Redirects {@code Entity.discard()} inside {@code Entity.onBelowWorld()}. Emits
     * {@code ITEM_LOST_VOID} once for server-side non-empty {@link ItemEntity} instances that were
     * not already removed before {@code discard()}.
     */
    public static void onEntityBelowWorldDiscard(Entity self) {
        if (self == null) {
            return;
        }
        if (!(self instanceof ItemEntity ie)) {
            self.discard();
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        PendingItemLoss loss = (ad != null && ie.level() instanceof ServerLevel sl)
            ? captureItemLoss(ad, ie, sl, ie.getItem(), HostCoreRuntime.ITEM_LOST_VOID)
            : null;
        ie.discard();
        if (loss != null) {
            emitItemLoss(ad, loss);
        }
    }
}