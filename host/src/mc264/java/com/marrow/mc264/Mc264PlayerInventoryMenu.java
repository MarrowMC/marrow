package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import java.util.OptionalInt;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ArmorSlot;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

/**
 * Dedicated-server-safe, vanilla-client-compatible 5-row ({@link MenuType#GENERIC_9x5}) menu
 * backed directly by another player's live {@link Inventory} (no copied snapshot, zero reflection).
 *
 * <p>Slot layout (81 slots total):
 * <ul>
 *   <li>{@code 0..26} (rows 0..2): target main inventory ({@code Inventory} slots {@code 9..35})</li>
 *   <li>{@code 27..35} (row 3): target hotbar ({@code Inventory} slots {@code 0..8})</li>
 *   <li>{@code 36..39} (row 4): target armor (boots, leggings, chestplate, helmet; {@code 36..39})</li>
 *   <li>{@code 40} (row 4): target offhand ({@code Inventory} slot {@code 40})</li>
 *   <li>{@code 41..44} (row 4): permanently blocked empty padding slots (never mapped to
 *       {@code Inventory} slots {@code 41..42}, which are {@code BODY}/{@code SADDLE})</li>
 *   <li>{@code 45..80}: viewer standard inventory (27 main + 9 hotbar)</li>
 * </ul>
 */
final class Mc264PlayerInventoryMenu extends AbstractContainerMenu {
    static final int MAIN_START = 0;
    static final int HOTBAR_START = 27;
    static final int ARMOR_START = 36;
    static final int OFFHAND_SLOT = 40;
    static final int PADDING_START = 41;
    static final int TOP_SLOT_COUNT = 45;
    static final int TOTAL_SLOT_COUNT = 81;

    private static final EquipmentSlot[] ARMOR_SLOTS = {
        EquipmentSlot.FEET,
        EquipmentSlot.LEGS,
        EquipmentSlot.CHEST,
        EquipmentSlot.HEAD
    };

    private final ServerPlayer viewer;
    private final ServerPlayer target;
    private final Inventory targetInv;
    private final ServerLevel initialViewerLevel;
    private final ServerLevel initialTargetLevel;
    private final boolean readOnly;
    private final Consumer<ServerPlayer> onInventoryChanged;
    private boolean inClick;
    private boolean targetDirty;
    private boolean syncing;

    Mc264PlayerInventoryMenu(
        int containerId,
        Inventory viewerInv,
        ServerPlayer viewer,
        ServerPlayer target,
        Inventory targetInv,
        boolean readOnly,
        Consumer<ServerPlayer> onInventoryChanged
    ) {
        super(MenuType.GENERIC_9x5, containerId);
        this.viewer = viewer;
        this.target = target;
        this.targetInv = targetInv;
        this.initialViewerLevel = viewer != null ? viewer.level() : null;
        this.initialTargetLevel = target != null ? target.level() : null;
        this.readOnly = readOnly;
        this.onInventoryChanged = onInventoryChanged;

        // Rows 0..2 (0..26): target main inventory 9..35.
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                int invIdx = 9 + row * 9 + col;
                addSlot(new TargetSlot(targetInv, invIdx, 8 + col * 18, 18 + row * 18));
            }
        }
        // Row 3 (27..35): target hotbar 0..8.
        for (int col = 0; col < 9; col++) {
            addSlot(new TargetSlot(targetInv, col, 8 + col * 18, 18 + 3 * 18));
        }
        // Row 4 (36..39): target armor (FEET, LEGS, CHEST, HEAD).
        int row4Y = 18 + 4 * 18;
        for (int i = 0; i < ARMOR_SLOTS.length; i++) {
            addSlot(new TargetArmorSlot(targetInv, target, ARMOR_SLOTS[i], 36 + i, 8 + i * 18, row4Y));
        }
        // Row 4 (40): target offhand.
        addSlot(new TargetSlot(targetInv, 40, 8 + 4 * 18, row4Y));
        // Row 4 (41..44): permanently blocked empty padding slots.
        SimpleContainer padding = new SimpleContainer(TOP_SLOT_COUNT - PADDING_START);
        for (int i = 0; i < TOP_SLOT_COUNT - PADDING_START; i++) {
            addSlot(new PaddingSlot(padding, i, 8 + (5 + i) * 18, row4Y));
        }
        // Bottom (45..80): viewer's own standard inventory (matches 5-row ChestMenu).
        addStandardInventorySlots(viewerInv, 8, 18 + 5 * 18 + 13);
    }

    private final class TargetSlot extends Slot {
        TargetSlot(Inventory inv, int index, int x, int y) {
            super(inv, index, x, y, Slot.Section.CONTAINER);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return !readOnly && stack != null;
        }

        @Override
        public boolean mayPickup(Player player) {
            return !readOnly && player != null;
        }

        @Override
        public void setChanged() {
            super.setChanged();
            onTargetSlotChanged();
        }
    }

    private final class TargetArmorSlot extends ArmorSlot {
        TargetArmorSlot(Inventory inv, ServerPlayer owner, EquipmentSlot eqSlot, int index, int x, int y) {
            super(inv, owner, eqSlot, index, x, y, null);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return !readOnly && stack != null && super.mayPlace(stack);
        }

        @Override
        public boolean mayPickup(Player player) {
            if (readOnly || player == null) {
                return false;
            }
            ItemStack stack = getItem();
            if (!stack.isEmpty()
                && !player.hasInfiniteMaterials()
                && EnchantmentHelper.has(stack, EnchantmentEffectComponents.PREVENT_ARMOR_CHANGE)) {
                return false;
            }
            return true;
        }

        @Override
        public void setChanged() {
            super.setChanged();
            onTargetSlotChanged();
        }
    }

    private static final class PaddingSlot extends Slot {
        PaddingSlot(SimpleContainer container, int index, int x, int y) {
            super(container, index, x, y, Slot.Section.CONTAINER);
        }

        @Override public boolean mayPlace(ItemStack stack) { return false; }
        @Override public boolean mayPickup(Player player) { return false; }
        @Override public int getMaxStackSize() { return 0; }
        @Override public ItemStack getItem() { return ItemStack.EMPTY; }
        @Override public void set(ItemStack stack) {}
        @Override public ItemStack remove(int amount) { return ItemStack.EMPTY; }
        @Override public boolean isHighlightable() { return false; }
    }

    private void onTargetSlotChanged() {
        targetDirty = true;
        if (!inClick) {
            flushSync();
        }
    }

    private void flushSync() {
        if (syncing) {
            return;
        }
        syncing = true;
        targetDirty = false;
        try {
            if (targetInv != null) {
                targetInv.setChanged();
            }
            if (target != null) {
                if (target.inventoryMenu != null) {
                    target.inventoryMenu.broadcastChanges();
                }
                if (target.containerMenu != null
                    && target.containerMenu != target.inventoryMenu
                    && target.containerMenu != this) {
                    target.containerMenu.broadcastChanges();
                }
            }
            if (onInventoryChanged != null) {
                if (target != null) {
                    onInventoryChanged.accept(target);
                }
                if (viewer != null) {
                    onInventoryChanged.accept(viewer);
                }
            }
        } finally {
            syncing = false;
        }
    }

    @Override
    public boolean canDragTo(Slot slot) {
        if (slot == null) {
            return false;
        }
        if (slot.index >= PADDING_START && slot.index < TOP_SLOT_COUNT) {
            return false;
        }
        if (readOnly && slot.index < TOP_SLOT_COUNT) {
            return false;
        }
        return super.canDragTo(slot);
    }

    @Override
    public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
        if (slot == null) {
            return false;
        }
        if (slot.index >= PADDING_START && slot.index < TOP_SLOT_COUNT) {
            return false;
        }
        if (readOnly && slot.index < TOP_SLOT_COUNT) {
            return false;
        }
        return super.canTakeItemForPickAll(stack, slot);
    }

    @Override
    public void clicked(int slotIndex, int buttonNum, ContainerInput input, Player player) {
        if (player == null || player != viewer || input == null || !stillValid(player)) {
            return;
        }
        if (slotIndex >= PADDING_START && slotIndex < TOP_SLOT_COUNT) {
            return;
        }
        if (slotIndex == SLOT_CLICKED_OUTSIDE
            && (input == ContainerInput.SWAP || (input == ContainerInput.QUICK_CRAFT && (buttonNum & 3) == 1))) {
            return;
        }
        if (readOnly && ((slotIndex >= 0 && slotIndex < TOP_SLOT_COUNT) || input == ContainerInput.QUICK_MOVE)) {
            return;
        }
        boolean prev = inClick;
        inClick = true;
        try {
            super.clicked(slotIndex, buttonNum, input, player);
        } finally {
            inClick = prev;
            if (!prev && targetDirty) {
                flushSync();
            }
        }
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        if (readOnly || player == null || player != viewer || !stillValid(player)) {
            return ItemStack.EMPTY;
        }
        if (index < 0 || index >= this.slots.size()
            || (index >= PADDING_START && index < TOP_SLOT_COUNT)) {
            return ItemStack.EMPTY;
        }
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem() || !slot.mayPickup(player)) {
            return ItemStack.EMPTY;
        }
        ItemStack raw = slot.getItem();
        ItemStack copy = raw.copy();
        if (index < PADDING_START) {
            if (!this.moveItemStackTo(raw, TOP_SLOT_COUNT, this.slots.size(), true)) {
                return ItemStack.EMPTY;
            }
        } else {
            // Move into target's main + hotbar (0..35); never into padding (41..44), and never
            // implicitly equip armor or fill offhand via shift-click.
            if (!this.moveItemStackTo(raw, MAIN_START, ARMOR_START, false)) {
                return ItemStack.EMPTY;
            }
        }
        if (raw.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY, copy);
        } else {
            slot.setChanged();
        }
        if (raw.getCount() == copy.getCount()) {
            return ItemStack.EMPTY;
        }
        slot.onTake(player, raw);
        return copy;
    }

    @Override
    public boolean stillValid(Player player) {
        return player == viewer
            && viewer != null
            && target != null
            && viewer != target
            && isMenuSessionValid(
                isLiveParticipant(viewer, readOnly),
                isLiveParticipant(target, true),
                initialViewerLevel != null && viewer.level() == initialViewerLevel,
                initialTargetLevel != null && target.level() == initialTargetLevel
            );
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        if (targetDirty) {
            flushSync();
        } else if (onInventoryChanged != null && viewer != null && !viewer.isRemoved()) {
            onInventoryChanged.accept(viewer);
        }
    }

    /** Returns {@code true} when {@code sp} is alive, connected, non-removed, and non-synthetic. */
    static boolean isLiveParticipant(ServerPlayer sp, boolean allowSpectator) {
        return sp != null
            && !sp.isRemoved()
            && sp.isAlive()
            && !sp.isDeadOrDying()
            && sp.connection != null
            && !sp.hasDisconnected()
            && !Mc264FakePlayer.isSyntheticPlayer(sp)
            && (allowSpectator || !sp.isSpectator());
    }

    /** Pure validity predicate shared by {@link #stillValid(Player)} and unit tests. */
    static boolean isMenuSessionValid(
        boolean viewerLive,
        boolean targetLive,
        boolean viewerSameLevel,
        boolean targetSameLevel
    ) {
        return viewerLive && targetLive && viewerSameLevel && targetSameLevel;
    }

    /** Pure open-gate predicate for {@link CombatEntityCodec#SYNC_OP_OPEN_PLAYER_INVENTORY}. */
    static boolean canOpenPlayerInventory(
        boolean hasServer,
        boolean onServerThread,
        boolean serverStopping,
        boolean serverRunning,
        int viewerId,
        int targetId,
        boolean viewerEligible,
        boolean targetEligible,
        boolean distinctInventories,
        boolean bothHaveLevels
    ) {
        return hasServer
            && onServerThread
            && !serverStopping
            && serverRunning
            && viewerId != 0
            && targetId != 0
            && viewerId != targetId
            && viewerEligible
            && targetEligible
            && distinctInventories
            && bothHaveLevels;
    }

    /**
     * Synchronous server-thread handler for {@link CombatEntityCodec#SYNC_OP_OPEN_PLAYER_INVENTORY}
     * ({@code WorldWrite.open_player_inventory}).
     */
    static int syncOpenPlayerInventory(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.OPEN_PLAYER_INV_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int flags = PlayerOpsCodec.le32(in, 8);
        if ((flags & ~CombatEntityCodec.PLAYER_INV_FLAGS_MASK) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < CombatEntityCodec.OPEN_PLAYER_INV_RESP_BYTES
            || out.length < CombatEntityCodec.OPEN_PLAYER_INV_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        int viewerId = PlayerOpsCodec.le32(in, 0);
        int targetId = PlayerOpsCodec.le32(in, 4);
        boolean readOnly = (flags & CombatEntityCodec.PLAYER_INV_READ_ONLY) != 0;
        boolean onThread = srv != null && srv.isSameThread();
        boolean stopping = adapter == null || adapter.isServerStoppingOrStopped() || (srv != null && srv.isStopped());
        boolean running = srv != null && srv.isRunning();
        if (!canOpenPlayerInventory(srv != null, onThread, stopping, running, viewerId, targetId, true, true, true, true)) {
            return CombatEntityCodec.OPEN_PLAYER_INV_RESP_BYTES;
        }
        ServerPlayer viewer = adapter.findServerPlayerOnThread(viewerId);
        ServerPlayer target = adapter.findServerPlayerOnThread(targetId);
        boolean vOk = isLiveParticipant(viewer, readOnly);
        boolean tOk = isLiveParticipant(target, true);
        boolean distinct = viewer != null && target != null && viewer != target
            && viewer.getInventory() != target.getInventory();
        boolean levelsOk = viewer != null && target != null
            && viewer.level() != null && target.level() != null;
        if (!canOpenPlayerInventory(true, true, false, true, viewerId, targetId, vOk, tOk, distinct, levelsOk)) {
            return CombatEntityCodec.OPEN_PLAYER_INV_RESP_BYTES;
        }
        Consumer<ServerPlayer> republish = sp ->
            adapter.forceRepublishServerPlayerInventory(sp, Mc264Adapter.liveEntityId(sp.getId()));
        OptionalInt opened = viewer.openMenu(new SimpleMenuProvider(
            (syncId, viewerInv, p) -> {
                if (p != viewer || viewer == target
                    || !isLiveParticipant(viewer, readOnly)
                    || !isLiveParticipant(target, true)
                    || viewer.getInventory() == target.getInventory()
                    || viewer.level() == null || target.level() == null) {
                    return null;
                }
                return new Mc264PlayerInventoryMenu(
                    syncId, viewerInv, viewer, target, target.getInventory(), readOnly, republish);
            },
            target.getDisplayName()
        ));
        out[0] = (byte) (opened.isPresent() ? 1 : 0);
        return CombatEntityCodec.OPEN_PLAYER_INV_RESP_BYTES;
    }
}
