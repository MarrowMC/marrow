package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.McntDefs;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.ContainerUser;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoubleBlockCombiner;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.ContainerOpenersCounter;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe block entities, container menu, and S2C open-frame codec for sized
 * {@code BLOCK_BASE_CHEST} and {@code BLOCK_BASE_BARREL} blocks ({@code 9..252} slots per block,
 * up to {@code 504} for a joined double chest).
 *
 * <p>Default {@code 27}-slot chests and barrels keep vanilla {@code ChestBlockEntity} and
 * {@code BarrelBlockEntity} for backwards compatibility. Non-{@code 27}-slot blocks use
 * {@code marrow:chest} ({@link MarrowChestBlockEntity}) and {@code marrow:barrel}
 * ({@link MarrowBarrelBlockEntity}), both built on {@link RandomizableContainerBlockEntity} so
 * saving, {@code /data}, drops, custom names, locks, loot tables, hoppers, comparators,
 * {@code DataComponents.CONTAINER}, and piglins stay vanilla.
 *
 * <p>Containers with {@code <= 54} total slots ({@code 1..6} rows) open vanilla {@link ChestMenu}
 * ({@code GENERIC_9x1..GENERIC_9x6}). Containers with {@code > 54} total slots ({@code 7..56}
 * rows) open {@link MarrowLargeContainerMenu} backed by {@code MenuType.GENERIC_9x6} preceded by
 * {@link HostCallCodec#MBS1_OPEN_LARGE_MENU} on {@link HostCallCodec#CHANNEL_BLOCK_SYNC} (or an
 * in-process handoff for the singleplayer owner), because Minecraft {@code 26.4.1} makes
 * {@code MenuType}'s constructor private and {@code ClientboundOpenScreenPacket} carries no extra
 * row count. Unconfirmed (vanilla) clients are refused cleanly with an overlay message before any
 * loot table is unpacked or screen packet is sent.
 *
 * <p>Imports zero {@code net.minecraft.client.*} classes, uses zero reflection, and triggers no
 * Minecraft {@code <clinit>} during class initialization.
 */
public final class Mc264LargeContainers {
    /** Registry ID string for {@link MarrowChestBlockEntity}. */
    public static final String CHEST_TYPE_ID_STR = "marrow:chest";
    /** Registry ID string for {@link MarrowBarrelBlockEntity}. */
    public static final String BARREL_TYPE_ID_STR = "marrow:barrel";
    /** Registry ID string for {@link MarrowShulkerBoxBlockEntity}. */
    public static final String SHULKER_BOX_TYPE_ID_STR = "marrow:shulker_box";

    /** Columns in every chest/barrel menu ({@code 9}). */
    public static final int COLS = McntDefs.BLOCK_BASE_CONTAINER_COLS;
    /** Visible rows in {@link MarrowLargeContainerScreen} and max vanilla {@link ChestMenu} rows ({@code 6}). */
    public static final int VISIBLE_ROWS = 6;
    /** Maximum slots served by vanilla {@link ChestMenu} ({@code 54}). */
    public static final int VANILLA_MAX_SLOTS = VISIBLE_ROWS * COLS;
    /** Smallest row count routed to {@link MarrowLargeContainerMenu} ({@code 7}, {@code 63} slots). */
    public static final int MIN_LARGE_ROWS = VISIBLE_ROWS + 1;
    /** Largest row count routed to {@link MarrowLargeContainerMenu} ({@code 56}, {@code 504} slots). */
    public static final int MAX_LARGE_ROWS = McntDefs.BLOCK_BASE_CONTAINER_MAX_ROWS * 2;
    /** Maximum vanilla {@code ServerPlayer.containerCounter} value ({@code 1..100}). */
    public static final int MAX_CONTAINER_ID = 100;

    private static volatile BlockEntityType<MarrowChestBlockEntity> chestType;
    private static volatile BlockEntityType<MarrowBarrelBlockEntity> barrelType;
    private static volatile BlockEntityType<MarrowShulkerBoxBlockEntity> shulkerBoxType;

    // Bounded by containerId in 1..100 (at most 100 entries).
    private static final ConcurrentHashMap<Integer, Integer> PENDING_OPENS = new ConcurrentHashMap<>();

    private Mc264LargeContainers() {}

    /** Returns the {@code marrow:chest} {@link Identifier}. */
    public static Identifier chestTypeId() {
        return Identifier.fromNamespaceAndPath("marrow", "chest");
    }

    /** Returns the {@code marrow:barrel} {@link Identifier}. */
    public static Identifier barrelTypeId() {
        return Identifier.fromNamespaceAndPath("marrow", "barrel");
    }

    /** Returns the {@code marrow:shulker_box} {@link Identifier}. */
    public static Identifier shulkerBoxTypeId() {
        return Identifier.fromNamespaceAndPath("marrow", "shulker_box");
    }

    /**
     * Registers {@code marrow:chest} and {@code marrow:barrel} in
     * {@link BuiltInRegistries#BLOCK_ENTITY_TYPE} before registry freeze. Idempotent across the
     * second (client) {@code BuiltinRegistryBuilder.bootStrap()} invocation.
     */
    @SuppressWarnings("unchecked")
    public static void registerTypes() {
        Identifier cid = chestTypeId();
        if (!BuiltInRegistries.BLOCK_ENTITY_TYPE.containsKey(cid)) {
            BlockEntityType<MarrowChestBlockEntity> created =
                new BlockEntityType<>(MarrowChestBlockEntity::new, Set.of()) {
                    @Override
                    public boolean isValid(BlockState state) {
                        return isSizedChestState(state);
                    }
                };
            ResourceKey<BlockEntityType<?>> key = ResourceKey.create(Registries.BLOCK_ENTITY_TYPE, cid);
            chestType = Registry.register(
                BuiltInRegistries.BLOCK_ENTITY_TYPE, key, created);
        } else if (chestType == null) {
            chestType = (BlockEntityType<MarrowChestBlockEntity>) BuiltInRegistries.BLOCK_ENTITY_TYPE.getValue(cid);
        }

        Identifier bid = barrelTypeId();
        if (!BuiltInRegistries.BLOCK_ENTITY_TYPE.containsKey(bid)) {
            BlockEntityType<MarrowBarrelBlockEntity> created =
                new BlockEntityType<>(MarrowBarrelBlockEntity::new, Set.of()) {
                    @Override
                    public boolean isValid(BlockState state) {
                        return isSizedBarrelState(state);
                    }
                };
            ResourceKey<BlockEntityType<?>> key = ResourceKey.create(Registries.BLOCK_ENTITY_TYPE, bid);
            barrelType = Registry.register(
                BuiltInRegistries.BLOCK_ENTITY_TYPE, key, created);
        } else if (barrelType == null) {
            barrelType = (BlockEntityType<MarrowBarrelBlockEntity>) BuiltInRegistries.BLOCK_ENTITY_TYPE.getValue(bid);
        }

        Identifier sid = shulkerBoxTypeId();
        if (!BuiltInRegistries.BLOCK_ENTITY_TYPE.containsKey(sid)) {
            BlockEntityType<MarrowShulkerBoxBlockEntity> created =
                new BlockEntityType<>(MarrowShulkerBoxBlockEntity::new, Set.of()) {
                    @Override
                    public boolean isValid(BlockState state) {
                        return isSizedShulkerBoxState(state);
                    }
                };
            ResourceKey<BlockEntityType<?>> key = ResourceKey.create(Registries.BLOCK_ENTITY_TYPE, sid);
            shulkerBoxType = Registry.register(
                BuiltInRegistries.BLOCK_ENTITY_TYPE, key, created);
        } else if (shulkerBoxType == null) {
            shulkerBoxType = (BlockEntityType<MarrowShulkerBoxBlockEntity>) BuiltInRegistries.BLOCK_ENTITY_TYPE.getValue(sid);
        }
    }

    /** Returns the registered {@code marrow:chest} type, or {@code null} if not yet registered. */
    static BlockEntityType<MarrowChestBlockEntity> chestTypeOrNull() {
        return chestType;
    }

    /** Returns the registered {@code marrow:barrel} type, or {@code null} if not yet registered. */
    static BlockEntityType<MarrowBarrelBlockEntity> barrelTypeOrNull() {
        return barrelType;
    }

    /** Returns the registered {@code marrow:shulker_box} type, or {@code null} if not yet registered. */
    static BlockEntityType<MarrowShulkerBoxBlockEntity> shulkerBoxTypeOrNull() {
        return shulkerBoxType;
    }

    /** Returns the registered {@code marrow:shulker_box} type, failing closed if unregistered. */
    public static BlockEntityType<MarrowShulkerBoxBlockEntity> shulkerBoxType() {
        BlockEntityType<MarrowShulkerBoxBlockEntity> t = shulkerBoxType;
        if (t == null) {
            throw new IllegalStateException("marrow:shulker_box BlockEntityType is not registered");
        }
        return t;
    }

    /** Returns the registered {@code marrow:chest} type, failing closed if unregistered. */
    public static BlockEntityType<MarrowChestBlockEntity> chestType() {
        BlockEntityType<MarrowChestBlockEntity> t = chestType;
        if (t == null) {
            throw new IllegalStateException("marrow:chest BlockEntityType is not registered");
        }
        return t;
    }

    /** Returns the registered {@code marrow:barrel} type, failing closed if unregistered. */
    public static BlockEntityType<MarrowBarrelBlockEntity> barrelType() {
        BlockEntityType<MarrowBarrelBlockEntity> t = barrelType;
        if (t == null) {
            throw new IllegalStateException("marrow:barrel BlockEntityType is not registered");
        }
        return t;
    }

    static boolean isSizedChestState(BlockState state) {
        return state != null
            && state.getBlock() instanceof MarrowBlockBases.MarrowChestRef ref
            && ref.containerSlots() != McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS;
    }

    static boolean isSizedBarrelState(BlockState state) {
        return state != null
            && state.getBlock() instanceof MarrowBlockBases.MarrowBarrelRef ref
            && ref.containerSlots() != McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS;
    }

    static boolean isSizedShulkerBoxState(BlockState state) {
        return state != null
            && state.getBlock() instanceof MarrowBlockBases.MarrowShulkerBoxRef ref
            && ref.containerSlots() != McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS;
    }

    /** Returns {@code true} when {@code stack} is allowed inside a shulker box (anti-nesting guard). */
    public static boolean canFitInShulkerBox(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        if (!stack.getItem().canFitInsideContainerItems()) {
            return false;
        }
        if (net.minecraft.world.level.block.Block.byItem(stack.getItem())
            instanceof net.minecraft.world.level.block.ShulkerBoxBlock) {
            return false;
        }
        return !Mc264ItemComponents.isBlockedFromContainer(stack);
    }

    static int slotsFromState(BlockState state) {
        if (state != null) {
            if (state.getBlock() instanceof MarrowBlockBases.MarrowChestRef cr
                && McntDefs.isValidContainerSlots(cr.containerSlots())) {
                return cr.containerSlots();
            }
            if (state.getBlock() instanceof MarrowBlockBases.MarrowBarrelRef br
                && McntDefs.isValidContainerSlots(br.containerSlots())) {
                return br.containerSlots();
            }
            if (state.getBlock() instanceof MarrowBlockBases.MarrowShulkerBoxRef sr
                && McntDefs.isValidShulkerBoxSlots(sr.containerSlots())) {
                return sr.containerSlots();
            }
        }
        return McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS;
    }

    /** Encodes a 12-byte {@link HostCallCodec#MBS1_OPEN_LARGE_MENU} S2C frame. */
    public static byte[] encodeOpenFrame(int containerId, int rows) {
        if (containerId < 1 || containerId > MAX_CONTAINER_ID) {
            throw new IllegalArgumentException("containerId out of 1..100: " + containerId);
        }
        if (rows < MIN_LARGE_ROWS || rows > MAX_LARGE_ROWS) {
            throw new IllegalArgumentException("rows out of 7..56: " + rows);
        }
        byte[] b = new byte[HostCallCodec.MBS1_OPEN_LARGE_MENU_BYTES];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        b[4] = (byte) HostCallCodec.MBS1_VERSION;
        b[5] = (byte) (HostCallCodec.MBS1_VERSION >>> 8);
        b[6] = (byte) HostCallCodec.MBS1_OPEN_LARGE_MENU;
        b[7] = (byte) (HostCallCodec.MBS1_OPEN_LARGE_MENU >>> 8);
        b[8] = (byte) containerId;
        b[9] = (byte) (containerId >>> 8);
        b[10] = (byte) rows;
        b[11] = (byte) (rows >>> 8);
        return b;
    }

    /** Validates and records an inbound {@link HostCallCodec#MBS1_OPEN_LARGE_MENU} frame on the client. */
    public static boolean onClientOpenFrame(byte[] data) {
        if (data == null || data.length != HostCallCodec.MBS1_OPEN_LARGE_MENU_BYTES) {
            return false;
        }
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != HostCallCodec.MBS1_OPEN_LARGE_MENU) {
            return false;
        }
        int containerId = HostCallCodec.getLe16(data, 8);
        int rows = HostCallCodec.getLe16(data, 10);
        return recordPendingOpen(containerId, rows);
    }

    /** Records a pending scrollable-menu row count for {@code containerId} ({@code 1..100}, {@code 7..56} rows). */
    public static boolean recordPendingOpen(int containerId, int rows) {
        if (containerId < 1 || containerId > MAX_CONTAINER_ID
            || rows < MIN_LARGE_ROWS || rows > MAX_LARGE_ROWS) {
            return false;
        }
        PENDING_OPENS.put(Integer.valueOf(containerId), Integer.valueOf(rows));
        return true;
    }

    /** Consumes and returns the pending row count for {@code containerId}, or {@code 0} if none. */
    public static int consumePendingOpen(int containerId) {
        Integer rows = PENDING_OPENS.remove(Integer.valueOf(containerId));
        return rows != null ? rows.intValue() : 0;
    }

    /** Clears all pending scrollable-menu opens on disconnect or world reset. */
    public static void clearPendingOpens() {
        PENDING_OPENS.clear();
    }

    /** Returns {@code true} when {@code player} is allowed to open a {@code > 54}-slot container. */
    static boolean canClientOpenLargeMenu(Player player) {
        if (!(player instanceof ServerPlayer sp)) {
            return true;
        }
        MinecraftServer srv = sp.level() != null ? sp.level().getServer() : null;
        if (srv != null && !srv.isDedicatedServer() && srv.isSingleplayerOwner(sp.nameAndId())) {
            return true;
        }
        return Mc264Adapter.isConfirmedMarrowScreenClient(sp);
    }

    /**
     * Checks whether {@code player} can open a container of {@code slots} total slots. For
     * {@code > 54} slots, unconfirmed (vanilla) clients receive a red overlay message and
     * {@code false} is returned so no mismatched menu packet is sent.
     */
    static boolean checkClientCanOpen(Player player, int slots) {
        if (slots <= VANILLA_MAX_SLOTS || canClientOpenLargeMenu(player)) {
            return true;
        }
        if (player instanceof ServerPlayer sp && sp.connection != null && !sp.isSpectator()) {
            sp.sendOverlayMessage(
                Component.literal("This container has " + slots + " slots and requires the Marrow client to open.")
                    .withStyle(ChatFormatting.RED));
        }
        return false;
    }

    private static void notifyClientOpen(ServerPlayer sp, int containerId, int rows) {
        if (containerId < 1 || containerId > MAX_CONTAINER_ID) {
            return;
        }
        MinecraftServer srv = sp.level() != null ? sp.level().getServer() : null;
        if (srv != null && !srv.isDedicatedServer() && srv.isSingleplayerOwner(sp.nameAndId())) {
            recordPendingOpen(containerId, rows);
            return;
        }
        if (sp.connection != null) {
            Mc264CollisionPolicy.sendOne(sp, encodeOpenFrame(containerId, rows));
        }
    }

    /** Returns vanilla's {@code GENERIC_9x1..GENERIC_9x6} for {@code rows} in {@code 1..6}, or {@code null}. */
    static MenuType<ChestMenu> vanillaMenuTypeForRows(int rows) {
        return switch (rows) {
            case 1 -> MenuType.GENERIC_9x1;
            case 2 -> MenuType.GENERIC_9x2;
            case 3 -> MenuType.GENERIC_9x3;
            case 4 -> MenuType.GENERIC_9x4;
            case 5 -> MenuType.GENERIC_9x5;
            case 6 -> MenuType.GENERIC_9x6;
            default -> null;
        };
    }

    /**
     * Creates a vanilla {@link ChestMenu} for {@code 9..54} slots or a
     * {@link MarrowLargeContainerMenu} for {@code 63..504} slots (multiples of {@code 9}).
     */
    static AbstractContainerMenu createContainerMenu(int containerId, Inventory playerInv, Container container) {
        int slots = container.getContainerSize();
        if (slots < COLS || (slots % COLS) != 0) {
            return null;
        }
        int rows = slots / COLS;
        MenuType<ChestMenu> vanilla = vanillaMenuTypeForRows(rows);
        if (vanilla != null) {
            return new ChestMenu(vanilla, containerId, playerInv, container, rows);
        }
        if (rows < MIN_LARGE_ROWS || rows > MAX_LARGE_ROWS) {
            return null;
        }
        if (playerInv.player instanceof ServerPlayer sp) {
            if (!checkClientCanOpen(sp, slots)) {
                return null;
            }
            notifyClientOpen(sp, containerId, rows);
        }
        return new MarrowLargeContainerMenu(containerId, playerInv, container, rows);
    }

    /** Returns {@code true} when {@code player}'s open menu wraps {@code self} (directly or in a {@link CompoundContainer}). */
    static boolean isMenuViewingContainer(Player player, Container self) {
        if (player == null || self == null) {
            return false;
        }
        Container open;
        if (player.containerMenu instanceof ChestMenu cm) {
            open = cm.getContainer();
        } else if (player.containerMenu instanceof MarrowLargeContainerMenu lm) {
            open = lm.getContainer();
        } else {
            return false;
        }
        return open == self || (open instanceof CompoundContainer cc && cc.contains(self));
    }

    /** Returns the double-chest {@link MenuProvider} combiner for non-{@code 27}-slot {@code MarrowChestBlock}s. */
    static DoubleBlockCombiner.Combiner<ChestBlockEntity, Optional<MenuProvider>> chestMenuProviderCombiner() {
        return CombinerHolder.INSTANCE;
    }

    // Lazy holder so Mc264LargeContainers.<clinit> never touches Minecraft classes on compile-only CPs.
    private static final class CombinerHolder {
        static final DoubleBlockCombiner.Combiner<ChestBlockEntity, Optional<MenuProvider>> INSTANCE =
            new DoubleBlockCombiner.Combiner<>() {
                @Override
                public Optional<MenuProvider> acceptDouble(ChestBlockEntity first, ChestBlockEntity second) {
                    final Container combined = new CompoundContainer(first, second);
                    return Optional.of(new MenuProvider() {
                        @Override
                        public AbstractContainerMenu createMenu(int syncId, Inventory inv, Player player) {
                            if (first.canOpen(player) && second.canOpen(player)) {
                                if (!checkClientCanOpen(player, combined.getContainerSize())) {
                                    return null;
                                }
                                first.unpackLootTable(inv.player);
                                second.unpackLootTable(inv.player);
                                return createContainerMenu(syncId, inv, combined);
                            }
                            if (!player.isSpectator()) {
                                Direction dir = ChestBlock.getConnectedDirection(first.getBlockState());
                                Vec3 mid = Vec3.atCenterOf(first.getBlockPos())
                                    .add(dir.getStepX() / 2.0, 0.0, dir.getStepZ() / 2.0);
                                BaseContainerBlockEntity.sendChestLockedNotifications(mid, player, getDisplayName());
                            }
                            return null;
                        }

                        @Override
                        public Component getDisplayName() {
                            if (first.hasCustomName()) {
                                return first.getDisplayName();
                            }
                            if (second.hasCustomName()) {
                                return second.getDisplayName();
                            }
                            return Component.translatable("container.chestDouble");
                        }
                    });
                }

                @Override
                public Optional<MenuProvider> acceptSingle(ChestBlockEntity single) {
                    return Optional.of(single);
                }

                @Override
                public Optional<MenuProvider> acceptNone() {
                    return Optional.empty();
                }
            };
    }

    private static void playChestSound(Level level, BlockPos pos, BlockState state, SoundEvent sound) {
        if (level == null || !state.hasProperty(ChestBlock.TYPE)) {
            return;
        }
        ChestType type = state.getValue(ChestBlock.TYPE);
        if (type == ChestType.LEFT) {
            return;
        }
        double x = pos.getX() + 0.5;
        double y = pos.getY() + 0.5;
        double z = pos.getZ() + 0.5;
        if (type == ChestType.RIGHT) {
            Direction dir = ChestBlock.getConnectedDirection(state);
            x += dir.getStepX() * 0.5;
            z += dir.getStepZ() * 0.5;
        }
        level.playSound(null, x, y, z, sound, SoundSource.BLOCKS, 0.5f, level.getRandom().nextFloat() * 0.1f + 0.9f);
    }

    /**
     * Sized {@link net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity} backing
     * {@code BLOCK_BASE_SHULKER_BOX} blocks with {@code 1, 2, 4, 5,} or {@code 6} rows
     * ({@code 9..54} slots). Default 3-row ({@code 27}-slot) boxes keep vanilla's
     * {@code ShulkerBoxBlockEntity} and {@code ShulkerBoxMenu}.
     */
    public static final class MarrowShulkerBoxBlockEntity
        extends net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity {
        private final int rows;
        private final int slotCount;
        private final int[] allSlots;

        public MarrowShulkerBoxBlockEntity(BlockPos pos, BlockState state) {
            super(null, pos, state);
            int slots = slotsFromState(state);
            if (!McntDefs.isValidShulkerBoxSlots(slots)) {
                slots = McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS;
            }
            this.slotCount = slots;
            this.rows = slots / COLS;
            this.allSlots = new int[slots];
            for (int i = 0; i < slots; i++) {
                this.allSlots[i] = i;
            }
            super.setItems(NonNullList.withSize(slots, ItemStack.EMPTY));
        }

        @Override
        public boolean isValidBlockState(BlockState state) {
            return isSizedShulkerBoxState(state);
        }

        @Override
        public BlockEntityType<?> getType() {
            BlockEntityType<?> t = shulkerBoxType;
            return t != null ? t : super.getType();
        }

        @Override
        @SuppressWarnings("deprecation")
        public net.minecraft.core.Holder<BlockEntityType<?>> typeHolder() {
            return getType().builtInRegistryHolder();
        }

        @Override
        public int getContainerSize() {
            return slotCount > 0 ? slotCount : super.getContainerSize();
        }

        @Override
        protected void setItems(NonNullList<ItemStack> items) {
            if (slotCount <= 0 || items.size() == slotCount) {
                super.setItems(items);
                return;
            }
            NonNullList<ItemStack> resized = NonNullList.withSize(slotCount, ItemStack.EMPTY);
            int n = Math.min(items.size(), slotCount);
            for (int i = 0; i < n; i++) {
                resized.set(i, items.get(i));
            }
            super.setItems(resized);
        }

        @Override
        public int[] getSlotsForFace(Direction side) {
            return allSlots;
        }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return canFitInShulkerBox(stack);
        }

        @Override
        public boolean canPlaceItemThroughFace(int slot, ItemStack stack, Direction dir) {
            return canFitInShulkerBox(stack);
        }

        @Override
        protected AbstractContainerMenu createMenu(int syncId, Inventory playerInv) {
            if (rows == McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_ROWS) {
                return super.createMenu(syncId, playerInv);
            }
            return new MarrowShulkerBoxMenu(syncId, playerInv, this, rows);
        }
    }

    /**
     * Vanilla-client-compatible {@code GENERIC_9x1..GENERIC_9x6} menu backed by
     * {@link net.minecraft.world.inventory.ShulkerBoxSlot} so shulker boxes and other
     * non-nestable items can never be placed, shift-clicked, or hotbar-swapped inside.
     */
    public static final class MarrowShulkerBoxMenu extends AbstractContainerMenu {
        private final Container container;
        private final int containerSlots;

        public MarrowShulkerBoxMenu(int syncId, Inventory playerInv, Container container, int rows) {
            super(requireVanillaMenuType(rows), syncId);
            this.containerSlots = rows * COLS;
            checkContainerSize(container, this.containerSlots);
            this.container = container;
            container.startOpen(playerInv.player);
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < COLS; c++) {
                    this.addSlot(new net.minecraft.world.inventory.ShulkerBoxSlot(
                        container, c + r * COLS, 8 + c * 18, 18 + r * 18) {
                        @Override
                        public boolean mayPlace(ItemStack stack) {
                            return super.mayPlace(stack) && canFitInShulkerBox(stack);
                        }
                    });
                }
            }
            this.addStandardInventorySlots(playerInv, 8, 18 + rows * 18 + 13);
        }

        private static MenuType<ChestMenu> requireVanillaMenuType(int rows) {
            MenuType<ChestMenu> t = vanillaMenuTypeForRows(rows);
            if (t == null) {
                throw new IllegalArgumentException("shulker box rows out of 1..6: " + rows);
            }
            return t;
        }

        @Override
        public boolean stillValid(Player player) {
            return this.container.stillValid(player);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int slotIdx) {
            ItemStack copy = ItemStack.EMPTY;
            Slot slot = this.slots.get(slotIdx);
            if (slot != null && slot.hasItem()) {
                ItemStack raw = slot.getItem();
                copy = raw.copy();
                if (slotIdx < this.containerSlots) {
                    if (!this.moveItemStackTo(raw, this.containerSlots, this.slots.size(), true)) {
                        return ItemStack.EMPTY;
                    }
                } else {
                    if (!canFitInShulkerBox(raw)
                        || !this.moveItemStackTo(raw, 0, this.containerSlots, false)) {
                        return ItemStack.EMPTY;
                    }
                }
                if (raw.isEmpty()) {
                    slot.setByPlayer(ItemStack.EMPTY);
                } else {
                    slot.setChanged();
                }
            }
            return copy;
        }

        @Override
        public void removed(Player player) {
            super.removed(player);
            this.container.stopOpen(player);
        }
    }

    /**
     * {@link ChestBlockEntity} subclass for {@code BLOCK_BASE_CHEST} with {@code slots != 27}
     * ({@code 9..252}, multiple of {@code 9}). Reuses vanilla's {@code ChestRenderer},
     * {@code ChestLidController}, {@code DoubleBlockCombiner}, and {@code loadAdditional}/
     * {@code saveAdditional} (which read {@link #getContainerSize()}).
     */
    public static final class MarrowChestBlockEntity extends ChestBlockEntity {
        private final int slotCount;
        private final ContainerOpenersCounter marrowOpeners = new ContainerOpenersCounter() {
            @Override
            protected void onOpen(Level level, BlockPos pos, BlockState state) {
                if (state.getBlock() instanceof ChestBlock cb) {
                    playChestSound(level, pos, state, cb.getOpenChestSound());
                }
            }

            @Override
            protected void onClose(Level level, BlockPos pos, BlockState state) {
                if (state.getBlock() instanceof ChestBlock cb) {
                    playChestSound(level, pos, state, cb.getCloseChestSound());
                }
            }

            @Override
            protected void openerCountChanged(Level level, BlockPos pos, BlockState state, int prev, int next) {
                MarrowChestBlockEntity.this.signalOpenCount(level, pos, state, prev, next);
            }

            @Override
            public boolean isOwnContainer(Player player) {
                return isMenuViewingContainer(player, MarrowChestBlockEntity.this);
            }
        };

        /** Creates a sized chest block entity whose capacity comes from {@code state}'s block. */
        public MarrowChestBlockEntity(BlockPos pos, BlockState state) {
            super(chestType(), pos, state);
            this.slotCount = slotsFromState(state);
            setItems(NonNullList.withSize(this.slotCount, ItemStack.EMPTY));
        }

        @Override
        public int getContainerSize() {
            return slotCount;
        }

        @Override
        public void startOpen(ContainerUser user) {
            Level lvl = getLevel();
            if (!this.remove && lvl != null && user != null && user.getLivingEntity() != null
                && !user.getLivingEntity().isSpectator()) {
                marrowOpeners.incrementOpeners(
                    user.getLivingEntity(), lvl, getBlockPos(), getBlockState(), user.getContainerInteractionRange());
            }
        }

        @Override
        public void stopOpen(ContainerUser user) {
            Level lvl = getLevel();
            if (!this.remove && lvl != null && user != null && user.getLivingEntity() != null
                && !user.getLivingEntity().isSpectator()) {
                marrowOpeners.decrementOpeners(user.getLivingEntity(), lvl, getBlockPos(), getBlockState());
            }
        }

        @Override
        public List<ContainerUser> getEntitiesWithContainerOpen() {
            Level lvl = getLevel();
            return lvl != null ? marrowOpeners.getEntitiesWithContainerOpen(lvl, getBlockPos()) : List.of();
        }

        @Override
        public void recheckOpen() {
            Level lvl = getLevel();
            if (!this.remove && lvl != null) {
                marrowOpeners.recheckOpeners(lvl, getBlockPos(), getBlockState());
            }
        }

        @Override
        public AbstractContainerMenu createMenu(int syncId, Inventory inv, Player player) {
            if (canOpen(player)) {
                if (!checkClientCanOpen(player, slotCount)) {
                    return null;
                }
                unpackLootTable(inv.player);
                return createMenu(syncId, inv);
            }
            if (!player.isSpectator()) {
                sendChestLockedNotifications(Vec3.atCenterOf(getBlockPos()), player, getDisplayName());
            }
            return null;
        }

        @Override
        protected AbstractContainerMenu createMenu(int syncId, Inventory inv) {
            return createContainerMenu(syncId, inv, this);
        }
    }

    /**
     * {@link RandomizableContainerBlockEntity} subclass for {@code BLOCK_BASE_BARREL} with
     * {@code slots != 27} ({@code 9..252}, multiple of {@code 9}). Extends
     * {@code RandomizableContainerBlockEntity} directly because vanilla {@code BarrelBlockEntity}
     * exposes no {@code BlockEntityType} constructor in Minecraft {@code 26.4.1}.
     */
    public static final class MarrowBarrelBlockEntity extends RandomizableContainerBlockEntity {
        private final int slotCount;
        private NonNullList<ItemStack> items;
        private final ContainerOpenersCounter openersCounter = new ContainerOpenersCounter() {
            @Override
            protected void onOpen(Level level, BlockPos pos, BlockState state) {
                playBarrelSound(level, pos, state, SoundEvents.BARREL_OPEN);
                updateOpenState(level, pos, state, true);
            }

            @Override
            protected void onClose(Level level, BlockPos pos, BlockState state) {
                playBarrelSound(level, pos, state, SoundEvents.BARREL_CLOSE);
                updateOpenState(level, pos, state, false);
            }

            @Override
            protected void openerCountChanged(Level level, BlockPos pos, BlockState state, int prev, int next) {}

            @Override
            public boolean isOwnContainer(Player player) {
                return isMenuViewingContainer(player, MarrowBarrelBlockEntity.this);
            }
        };

        /** Creates a sized barrel block entity whose capacity comes from {@code state}'s block. */
        public MarrowBarrelBlockEntity(BlockPos pos, BlockState state) {
            super(barrelType(), pos, state);
            this.slotCount = slotsFromState(state);
            this.items = NonNullList.withSize(this.slotCount, ItemStack.EMPTY);
        }

        @Override
        protected void saveAdditional(ValueOutput out) {
            super.saveAdditional(out);
            if (!trySaveLootTable(out)) {
                ContainerHelper.saveAllItems(out, this.items);
            }
        }

        @Override
        protected void loadAdditional(ValueInput in) {
            super.loadAdditional(in);
            this.items = NonNullList.withSize(getContainerSize(), ItemStack.EMPTY);
            if (!tryLoadLootTable(in)) {
                ContainerHelper.loadAllItems(in, this.items);
            }
        }

        @Override
        public int getContainerSize() {
            return slotCount;
        }

        @Override
        protected NonNullList<ItemStack> getItems() {
            return items;
        }

        @Override
        protected void setItems(NonNullList<ItemStack> items) {
            this.items = items;
        }

        @Override
        protected Component getDefaultName() {
            return Component.translatable("container.barrel");
        }

        @Override
        public AbstractContainerMenu createMenu(int syncId, Inventory inv, Player player) {
            if (canOpen(player)) {
                if (!checkClientCanOpen(player, slotCount)) {
                    return null;
                }
                unpackLootTable(inv.player);
                return createMenu(syncId, inv);
            }
            if (!player.isSpectator()) {
                sendChestLockedNotifications(Vec3.atCenterOf(getBlockPos()), player, getDisplayName());
            }
            return null;
        }

        @Override
        protected AbstractContainerMenu createMenu(int syncId, Inventory inv) {
            return createContainerMenu(syncId, inv, this);
        }

        @Override
        public void startOpen(ContainerUser user) {
            Level lvl = getLevel();
            if (!this.remove && lvl != null && user != null && user.getLivingEntity() != null
                && !user.getLivingEntity().isSpectator()) {
                openersCounter.incrementOpeners(
                    user.getLivingEntity(), lvl, getBlockPos(), getBlockState(), user.getContainerInteractionRange());
            }
        }

        @Override
        public void stopOpen(ContainerUser user) {
            Level lvl = getLevel();
            if (!this.remove && lvl != null && user != null && user.getLivingEntity() != null
                && !user.getLivingEntity().isSpectator()) {
                openersCounter.decrementOpeners(user.getLivingEntity(), lvl, getBlockPos(), getBlockState());
            }
        }

        @Override
        public List<ContainerUser> getEntitiesWithContainerOpen() {
            Level lvl = getLevel();
            return lvl != null ? openersCounter.getEntitiesWithContainerOpen(lvl, getBlockPos()) : List.of();
        }

        /** Rechecks active viewers and closes the barrel {@code open} state when none remain. */
        public void recheckOpen() {
            Level lvl = getLevel();
            if (!this.remove && lvl != null) {
                openersCounter.recheckOpeners(lvl, getBlockPos(), getBlockState());
            }
        }

        private static void updateOpenState(Level level, BlockPos pos, BlockState state, boolean open) {
            if (level != null && state.hasProperty(BarrelBlock.OPEN)) {
                level.setBlockAndUpdate(pos, state.setValue(BarrelBlock.OPEN, Boolean.valueOf(open)));
            }
        }

        private static void playBarrelSound(Level level, BlockPos pos, BlockState state, SoundEvent sound) {
            if (level == null || !state.hasProperty(BarrelBlock.FACING)) {
                return;
            }
            Vec3i unit = state.getValue(BarrelBlock.FACING).getUnitVec3i();
            double x = pos.getX() + 0.5 + unit.getX() / 2.0;
            double y = pos.getY() + 0.5 + unit.getY() / 2.0;
            double z = pos.getZ() + 0.5 + unit.getZ() / 2.0;
            level.playSound(null, x, y, z, sound, SoundSource.BLOCKS, 0.5f, level.getRandom().nextFloat() * 0.1f + 0.9f);
        }
    }

    /**
     * Full-slot 9-column container menu for {@code 7..56} rows ({@code 63..504} slots). Every slot
     * keeps its permanent index so scrolling stays strictly client-side with zero click-while-scroll
     * race, spectator scrolling works, and vanilla shift-click, drag-split, hotbar swap, and
     * {@code HashedStack} verification run unmodified.
     */
    public static final class MarrowLargeContainerMenu extends AbstractContainerMenu {
        /** Left X (in logical GUI pixels) of the first container slot item. */
        public static final int GRID_X = 8;
        /** Top Y (in logical GUI pixels) of the first visible container slot item. */
        public static final int GRID_Y = 18;
        /** Top Y (in logical GUI pixels) of the player's 3x9 inventory slot items (matches 6-row {@link ChestMenu}). */
        public static final int PLAYER_INV_Y = GRID_Y + VISIBLE_ROWS * 18 + 13;

        private final Container container;
        private final int rows;
        private final int containerSlotCount;

        /** Constructs a scrollable 9-column container menu with {@code rows} in {@code 7..56}. */
        public MarrowLargeContainerMenu(int containerId, Inventory playerInv, Container container, int rows) {
            super(MenuType.GENERIC_9x6, containerId);
            if (rows < MIN_LARGE_ROWS || rows > MAX_LARGE_ROWS) {
                throw new IllegalArgumentException("rows out of 7..56: " + rows);
            }
            int count = rows * COLS;
            checkContainerSize(container, count);
            this.container = container;
            this.rows = rows;
            this.containerSlotCount = count;
            if (playerInv.player != null) {
                container.startOpen(playerInv.player);
            }
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < COLS; c++) {
                    addSlot(new Slot(container, c + r * COLS, GRID_X + c * 18, GRID_Y + r * 18, Slot.Section.CONTAINER));
                }
            }
            addStandardInventorySlots(playerInv, GRID_X, PLAYER_INV_Y);
        }

        /** Returns the backing container (single BE or {@link CompoundContainer}). */
        public Container getContainer() {
            return container;
        }

        /** Returns the total number of 9-slot container rows ({@code 7..56}). */
        public int getRowCount() {
            return rows;
        }

        /** Returns the total number of container slots ({@code rows * 9}). */
        public int getContainerSlotCount() {
            return containerSlotCount;
        }

        /** Returns the highest valid top scroll row ({@code rows - 6}). */
        public int getMaxScrollRow() {
            return rows - VISIBLE_ROWS;
        }

        @Override
        public boolean stillValid(Player player) {
            return container.stillValid(player);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int index) {
            if (index < 0 || index >= this.slots.size()) {
                return ItemStack.EMPTY;
            }
            Slot slot = this.slots.get(index);
            if (slot == null || !slot.hasItem()) {
                return ItemStack.EMPTY;
            }
            ItemStack stack = slot.getItem();
            ItemStack copy = stack.copy();
            if (index < containerSlotCount) {
                if (!moveItemStackTo(stack, containerSlotCount, this.slots.size(), true)) {
                    return ItemStack.EMPTY;
                }
            } else if (!moveItemStackTo(stack, 0, containerSlotCount, false)) {
                return ItemStack.EMPTY;
            }
            if (stack.isEmpty()) {
                slot.setByPlayer(ItemStack.EMPTY);
            } else {
                slot.setChanged();
            }
            return copy;
        }

        @Override
        public void removed(Player player) {
            super.removed(player);
            if (player != null) {
                container.stopOpen(player);
            }
        }
    }
}
