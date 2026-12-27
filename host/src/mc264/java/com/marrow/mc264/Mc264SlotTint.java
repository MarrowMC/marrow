package com.marrow.mc264;

import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.SlotWrapperAccess;
import com.marrow.hostcore.WearablesCodec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicIntegerArray;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * Client-only, per-mod-slot multiplicative item-icon tint table for {@code Gpu.slot_tint_set}
 * ({@link WearablesCodec#SYNC_OP_SLOT_TINT_SET}) on Minecraft {@code 26.4.1}.
 *
 * <p>Covers the local player's 41 inventory slots ({@code 0..=8} hotbar, {@code 9..=35} main
 * inventory, {@code 36..=39} armor, {@code 40} offhand) in both {@code Hud.extractSlot} and
 * {@code SlotWidget.extractWidgetRenderState} (unwrapping
 * {@code CreativeModeInventoryScreen$SlotWrapper} via {@link SlotWrapperAccess} with zero
 * reflection). Tints are applied strictly at item-atlas and oversized-item PiP blit time through
 * {@link Mc264HudPhases}, preserving the exact item silhouette without tinting slot backgrounds,
 * stack counts, durability bars, or cooldown overlays, and without polluting shared item-atlas
 * entries for untinted copies of the same item.
 *
 * <p>When no slot tint is active, every render hook reduces to a single {@code volatile long}
 * bitmask load ({@link #activeMask}) with zero allocation.
 */
public final class Mc264SlotTint {
    /** Sentinel returned when a slot has no active tint override. */
    static final int NO_TINT_ARGB = -1;

    private static final int SLOT_COUNT = WearablesCodec.SLOT_TINT_SLOT_COUNT;

    private static final class SlotOwners {
        final LinkedHashMap<Integer, Integer> byMod = new LinkedHashMap<>();
    }

    private static final Object LOCK = new Object();
    private static final SlotOwners[] BY_SLOT = new SlotOwners[SLOT_COUNT];
    private static final HashMap<Integer, Integer> COUNT_BY_MOD = new HashMap<>();
    private static int totalEntries;

    private static final AtomicIntegerArray EFFECTIVE_PREMUL = new AtomicIntegerArray(SLOT_COUNT);
    /** Bit {@code s} ({@code 0..=40}) is set iff local-player inventory slot {@code s} is tinted. */
    private static volatile long activeMask;

    static {
        for (int i = 0; i < SLOT_COUNT; i++) {
            EFFECTIVE_PREMUL.set(i, NO_TINT_ARGB);
        }
    }

    private Mc264SlotTint() {}

    /** Returns {@code true} when at least one local-player slot tint override is active. */
    static boolean hasAny() {
        return activeMask != 0L;
    }

    /** Returns the 41-bit mask of currently tinted local-player inventory slots ({@code 0..=40}). */
    static long activeMask() {
        return activeMask;
    }

    /** Returns the total number of retained {@code (modSlot, slot)} entries across all mod slots. */
    static int totalEntryCount() {
        synchronized (LOCK) {
            return totalEntries;
        }
    }

    /**
     * Lock-free, zero-allocation lookup returning the effective premultiplied {@code 0xAARRGGBB}
     * tint for local-player inventory {@code slot}, or {@code -1} when untinted.
     */
    static int lookupPremulArgb(int slot) {
        long mask = activeMask;
        if (mask == 0L || !WearablesCodec.isSlotTintSlotValid(slot) || (mask & (1L << slot)) == 0L) {
            return NO_TINT_ARGB;
        }
        return EFFECTIVE_PREMUL.get(slot);
    }

    /**
     * Maps {@code Hud.extractItemHotbar}'s 1-based {@code seed} argument passed to
     * {@code Hud.extractSlot} to a local-player inventory slot index: {@code 1..=9} maps to hotbar
     * {@code 0..=8}, and {@code 10} maps to offhand {@code 40}. Returns {@code -1} otherwise.
     */
    static int hudSeedToSlot(int seed) {
        if (seed >= 1 && seed <= 9) {
            return seed - 1;
        }
        if (seed == 10) {
            return WearablesCodec.SLOT_TINT_OFFHAND;
        }
        return -1;
    }

    /**
     * Resolves {@code slot} to a local-player inventory index ({@code 0..=40}) when backed by
     * {@code localInventory}, unwrapping {@code CreativeModeInventoryScreen$SlotWrapper} through
     * {@link SlotWrapperAccess}. Returns {@code -1} for non-player containers, crafting slots, or
     * indices outside {@code 0..=40}.
     */
    static int resolveLocalPlayerSlot(Slot slot, Container localInventory) {
        if (slot == null || localInventory == null) {
            return -1;
        }
        Slot unwrapped = slot;
        if (slot instanceof SlotWrapperAccess swa && swa.marrow$targetSlot() instanceof Slot target) {
            unwrapped = target;
        }
        if (unwrapped.container != localInventory) {
            return -1;
        }
        int idx = unwrapped.getContainerSlot();
        return WearablesCodec.isSlotTintSlotValid(idx) ? idx : -1;
    }

    /** Handles {@link WearablesCodec#SYNC_OP_SLOT_TINT_SET} (12-byte LE request, 1-byte bool reply). */
    static int handleSyncSet(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WearablesCodec.SLOT_TINT_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        if (adapter != null) {
            Minecraft mc = adapter.clientInstance();
            if (mc != null && !mc.isSameThread()) {
                out[0] = 0;
                return 1;
            }
        }
        int modSlot = WearablesCodec.le32(in, 0);
        int slot = WearablesCodec.le16u(in, 4);
        if (in[6] != 0 || in[7] != 0) {
            out[0] = 0;
            return 1;
        }
        int rgba = WearablesCodec.le32(in, 8);
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || !WearablesCodec.isSlotTintSlotValid(slot)) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (setTint(modSlot, slot, rgba) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears one mod slot's {@code 0xRRGGBBAA} tint for local-player inventory {@code slot}
     * ({@code 0..=40}). Passing {@code 0} or {@code 0xFFFFFFFF} clears the calling mod slot's
     * entry, restoring any remaining mod's most recent tint on that slot.
     */
    static boolean setTint(int modSlot, int slot, int rgba) {
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || !WearablesCodec.isSlotTintSlotValid(slot)) {
            return false;
        }
        if (WearablesCodec.isSlotTintClear(rgba)) {
            if ((activeMask & (1L << slot)) == 0L) {
                return true;
            }
            Integer modObj = Integer.valueOf(modSlot);
            synchronized (LOCK) {
                SlotOwners owners = BY_SLOT[slot];
                if (owners != null && owners.byMod.remove(modObj) != null) {
                    decrementModLocked(modObj);
                    updateEffectiveLocked(slot);
                }
            }
            return true;
        }
        int premul = HudPhaseCodec.rgbaToPremultipliedArgb(rgba);
        Integer modObj = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            SlotOwners owners = BY_SLOT[slot];
            if (owners != null && owners.byMod.containsKey(modObj)) {
                Map.Entry<Integer, Integer> last = owners.byMod.lastEntry();
                if (last != null && last.getKey().intValue() == modSlot && last.getValue().intValue() == premul) {
                    return true;
                }
                owners.byMod.remove(modObj);
                owners.byMod.put(modObj, Integer.valueOf(premul));
                updateEffectiveLocked(slot);
                return true;
            }
            if (totalEntries >= WearablesCodec.SLOT_TINT_MAX_GLOBAL) {
                return false;
            }
            if (owners == null) {
                owners = new SlotOwners();
                BY_SLOT[slot] = owners;
            }
            owners.byMod.put(modObj, Integer.valueOf(premul));
            Integer curCount = COUNT_BY_MOD.get(modObj);
            COUNT_BY_MOD.put(modObj, Integer.valueOf(curCount != null ? curCount.intValue() + 1 : 1));
            totalEntries++;
            updateEffectiveLocked(slot);
            return true;
        }
    }

    /** Thread-safely clears every slot tint owned by {@code modSlot}. */
    static void clearSlot(int modSlot) {
        if (activeMask == 0L) {
            return;
        }
        Integer modObj = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            if (COUNT_BY_MOD.remove(modObj) == null) {
                return;
            }
            for (int slot = 0; slot < SLOT_COUNT; slot++) {
                SlotOwners owners = BY_SLOT[slot];
                if (owners != null && owners.byMod.remove(modObj) != null) {
                    totalEntries--;
                    updateEffectiveLocked(slot);
                }
            }
        }
    }

    /** Clears all slot tints (disconnect, level drop/change, pack swap, client close, uninstall). */
    static void reset() {
        synchronized (LOCK) {
            if (activeMask != 0L || totalEntries != 0 || !COUNT_BY_MOD.isEmpty()) {
                Arrays.fill(BY_SLOT, null);
                COUNT_BY_MOD.clear();
                totalEntries = 0;
                for (int i = 0; i < SLOT_COUNT; i++) {
                    EFFECTIVE_PREMUL.set(i, NO_TINT_ARGB);
                }
                activeMask = 0L;
            }
        }
    }

    /** Clears retained slot tints if the client level was dropped without a disconnect callback. */
    static void onClientTick(Minecraft mc) {
        if (activeMask != 0L && mc != null && mc.level == null) {
            reset();
        }
    }

    /**
     * Redirects {@code GuiGraphicsExtractor.item(LivingEntity, ItemStack, int, int, int)} inside
     * {@code Hud.extractSlot} so the local player's hotbar ({@code 0..=8}) and offhand ({@code 40})
     * icons pick up their active slot tint without tinting slot backgrounds or decorations.
     */
    public static void drawHudSlotItem(
        GuiGraphicsExtractor g,
        LivingEntity entity,
        ItemStack stack,
        int x,
        int y,
        int seed
    ) {
        if (g == null) {
            return;
        }
        long mask = activeMask;
        if (mask != 0L && entity != null) {
            int slot = hudSeedToSlot(seed);
            if (slot >= 0 && (mask & (1L << slot)) != 0L) {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && entity == mc.player) {
                    int premul = EFFECTIVE_PREMUL.get(slot);
                    if (premul != NO_TINT_ARGB) {
                        int prev = Mc264HudPhases.swapPendingItemTintPremulArgb(premul);
                        try {
                            g.item(entity, stack, x, y, seed);
                        } finally {
                            Mc264HudPhases.swapPendingItemTintPremulArgb(prev);
                        }
                        return;
                    }
                }
            }
        }
        g.item(entity, stack, x, y, seed);
    }

    /**
     * Redirects {@code GuiGraphicsExtractor.item(ItemStack, int, int, int)} inside
     * {@code SlotWidget.extractWidgetRenderState} so local-player inventory slots ({@code 0..=40})
     * drawn in inventory and container screens (including {@code CreativeModeInventoryScreen}'s
     * wrapped survival-inventory tab) pick up their active slot tint.
     */
    public static void drawSlotWidgetItem(
        GuiGraphicsExtractor g,
        ItemStack stack,
        int x,
        int y,
        int seed,
        SlotWidget widget
    ) {
        if (g == null) {
            return;
        }
        long mask = activeMask;
        if (mask != 0L && widget != null) {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer player = mc != null ? mc.player : null;
            if (player != null) {
                int slot = resolveLocalPlayerSlot(widget.slot(), player.getInventory());
                if (slot >= 0 && (mask & (1L << slot)) != 0L) {
                    int premul = EFFECTIVE_PREMUL.get(slot);
                    if (premul != NO_TINT_ARGB) {
                        int prev = Mc264HudPhases.swapPendingItemTintPremulArgb(premul);
                        try {
                            g.item(stack, x, y, seed);
                        } finally {
                            Mc264HudPhases.swapPendingItemTintPremulArgb(prev);
                        }
                        return;
                    }
                }
            }
        }
        g.item(stack, x, y, seed);
    }

    private static void decrementModLocked(Integer modObj) {
        totalEntries--;
        Integer cur = COUNT_BY_MOD.get(modObj);
        if (cur == null || cur.intValue() <= 1) {
            COUNT_BY_MOD.remove(modObj);
        } else {
            COUNT_BY_MOD.put(modObj, Integer.valueOf(cur.intValue() - 1));
        }
    }

    private static void updateEffectiveLocked(int slot) {
        SlotOwners owners = BY_SLOT[slot];
        if (owners == null || owners.byMod.isEmpty()) {
            BY_SLOT[slot] = null;
            EFFECTIVE_PREMUL.set(slot, NO_TINT_ARGB);
            activeMask &= ~(1L << slot);
        } else {
            int premul = owners.byMod.lastEntry().getValue().intValue();
            EFFECTIVE_PREMUL.set(slot, premul);
            activeMask |= (1L << slot);
        }
    }
}
