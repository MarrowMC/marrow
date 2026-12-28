package com.marrow.mc264;

import com.marrow.hostcore.DetachedContainerCodec;
import com.marrow.hostcore.HostCallCodec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.entity.DropperBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;

/**
 * Dedicated-server-safe handler for {@link DetachedContainerCodec} ({@code 55..58}): opens
 * vanilla server-authoritative menus over unplaced single containers, tracks shared live
 * inventories keyed by {@code (ownerSlot, id)}, enforces 8-block reach and lock/loot-table guards,
 * and computes comparator signals from binary NBT without rolling loot.
 *
 * <p>Uses zero reflection, imports zero {@code net.minecraft.client.*} classes, and triggers zero
 * Minecraft {@code <clinit>} in {@link #reset()}.
 */
public final class Mc264DetachedContainers {
    /** Supported vanilla single-container kinds. */
    enum Kind {
        CHEST(27),
        TRAPPED_CHEST(27),
        BARREL(27),
        SHULKER_BOX(27),
        HOPPER(5),
        DISPENSER(9),
        DROPPER(9);

        final int slots;

        Kind(int slots) {
            this.slots = slots;
        }
    }

    /** Per-mod-slot detached container key; any {@code u64} {@code id} (including {@code 0}) is valid. */
    record EntryKey(int ownerSlot, long id) {}

    private static final class BoundedByteArrayOutputStream extends ByteArrayOutputStream {
        private final int maxBytes;
        private boolean overflow;
        private long totalWritten;

        BoundedByteArrayOutputStream(int maxBytes) {
            super(256);
            this.maxBytes = maxBytes;
        }

        boolean overflowed() {
            return overflow;
        }

        int totalWrittenClamped() {
            return totalWritten > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) totalWritten;
        }

        @Override
        public synchronized void write(int b) {
            if (totalWritten < Long.MAX_VALUE) {
                totalWritten++;
            }
            if (overflow || count >= maxBytes) {
                overflow = true;
                return;
            }
            super.write(b);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            if (len > 0) {
                totalWritten = (Long.MAX_VALUE - totalWritten < len) ? Long.MAX_VALUE : totalWritten + len;
            }
            if (overflow || len > maxBytes - count) {
                overflow = true;
                return;
            }
            super.write(b, off, len);
        }
    }

    private static final class NbtLimitExceededException extends IOException {
        private static final long serialVersionUID = 1L;
        static final NbtLimitExceededException INSTANCE = new NbtLimitExceededException();

        private NbtLimitExceededException() {
            super("NBT exceeds MAX_NBT_BYTES");
        }

        @Override
        public Throwable fillInStackTrace() {
            return this;
        }
    }

    /** Zero-buffer counting stream that aborts immediately at {@code maxBytes + 1}. */
    private static final class CountingBoundedOutputStream extends java.io.OutputStream {
        private final int maxBytes;
        private int written;

        CountingBoundedOutputStream(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        int written() {
            return written;
        }

        @Override
        public void write(int b) throws IOException {
            if (written >= maxBytes) {
                throw NbtLimitExceededException.INSTANCE;
            }
            written++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (len <= 0) {
                return;
            }
            if (len > maxBytes - written) {
                throw NbtLimitExceededException.INSTANCE;
            }
            written += len;
        }
    }

    /**
     * Conservative headroom reserved for up to 27 plain (empty {@code DataComponentPatch}) stacks
     * when skipping exact NBT re-encoding on unpatched-only clicks.
     */
    private static final int PLAIN_ITEMS_HEADROOM_BYTES = 65_536;

    /**
     * Returns the exact encoded {@code saveWithoutMetadata} byte length when {@code <= maxBytes},
     * or {@code -1} on error or as soon as output reaches {@code maxBytes + 1}.
     */
    static int measureEncodedWithinLimit(
        RandomizableContainerBlockEntity be,
        HolderGetter.Provider registries,
        int maxBytes
    ) {
        if (be == null || registries == null || maxBytes < 0) {
            return -1;
        }
        CompoundTag tag;
        try {
            tag = be.saveWithoutMetadata(registries);
        } catch (RuntimeException e) {
            return -1;
        }
        CountingBoundedOutputStream out = new CountingBoundedOutputStream(maxBytes);
        try (DataOutputStream dos = new DataOutputStream(out)) {
            NbtIo.write(tag, dos);
        } catch (IOException | RuntimeException e) {
            return -1;
        }
        return out.written();
    }

    static final class DetachedBacking extends SimpleContainer {
        private final Kind kind;
        private Entry owner;
        private boolean suppressDirty;

        DetachedBacking(Kind kind) {
            super(kind.slots);
            this.kind = kind;
        }

        void bind(Entry entry) {
            this.owner = entry;
        }

        void loadFrom(RandomizableContainerBlockEntity be) {
            suppressDirty = true;
            try {
                for (int i = 0; i < kind.slots; i++) {
                    setItem(i, be.getItem(i).copy());
                }
            } finally {
                suppressDirty = false;
            }
        }

        private void markDirty() {
            if (!suppressDirty && owner != null) {
                owner.markDirty();
            }
        }

        @Override
        public void setChanged() {
            super.setChanged();
            markDirty();
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack removed = super.removeItemNoUpdate(slot);
            if (!removed.isEmpty()) {
                markDirty();
            }
            return removed;
        }

        @Override
        public void clearContent() {
            boolean hadItems = !isEmpty();
            super.clearContent();
            if (hadItems) {
                markDirty();
            }
        }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            if (kind == Kind.SHULKER_BOX) {
                return stack.getItem().canFitInsideContainerItems();
            }
            return true;
        }

        @Override
        public boolean stillValid(Player player) {
            Entry e = this.owner;
            return e != null && e.isViewerValid(player);
        }
    }

    static final class Entry {
        final EntryKey key;
        final Kind kind;
        final RandomizableContainerBlockEntity templateBe;
        final DetachedBacking backing;
        final IdentityHashMap<ServerPlayer, AbstractContainerMenu> viewers = new IdentityHashMap<>();
        int dim;
        ServerLevel level;
        double x;
        double y;
        double z;
        boolean dirty;
        long dirtyRev;
        byte[] cachedEncoded;
        long cachedRev = -1L;
        HolderGetter.Provider registries;
        boolean baseMetadataSmall;
        volatile boolean closed;
        volatile boolean removed;

        Entry(
            EntryKey key,
            Kind kind,
            RandomizableContainerBlockEntity templateBe,
            DetachedBacking backing,
            int dim,
            ServerLevel level,
            double x,
            double y,
            double z
        ) {
            this.key = key;
            this.kind = kind;
            this.templateBe = templateBe;
            this.backing = backing;
            this.dim = dim;
            this.level = level;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        void markDirty() {
            this.dirty = true;
            this.dirtyRev++;
            this.cachedEncoded = null;
        }

        void onMenuRemoved(Player player, AbstractContainerMenu menu) {
            if (player instanceof ServerPlayer sp) {
                viewers.remove(sp, menu);
            }
        }

        boolean isViewerValid(Player player) {
            if (closed || removed || !(player instanceof ServerPlayer sp)) {
                return false;
            }
            if (!isEligiblePlayer(sp)) {
                return false;
            }
            if (level == null || sp.level() != level) {
                return false;
            }
            return sp.distanceToSqr(x, y, z) <= DetachedContainerCodec.MAX_REACH_SQ;
        }

        private HolderGetter.Provider resolveRegistries(Player player) {
            if (this.registries != null) {
                return this.registries;
            }
            if (this.level != null) {
                return this.level.registryAccess();
            }
            if (player != null && player.level() != null) {
                return player.level().registryAccess();
            }
            return null;
        }

        /** Measures {@code backing} (with optional single-slot override) against {@code MAX_NBT_BYTES}. */
        private int measureBackingWithinLimit(HolderGetter.Provider regs, int overrideSlot, ItemStack overrideStack) {
            for (int i = 0; i < kind.slots; i++) {
                ItemStack st = (i == overrideSlot) ? overrideStack : backing.getItem(i);
                templateBe.setItem(i, st.isEmpty() ? ItemStack.EMPTY : st.copy());
            }
            return measureEncodedWithinLimit(templateBe, regs, DetachedContainerCodec.MAX_NBT_BYTES);
        }

        private void restoreBackingAndTemplate(ItemStack[] prevBacking) {
            backing.suppressDirty = true;
            try {
                for (int i = 0; i < kind.slots; i++) {
                    ItemStack st = prevBacking[i];
                    backing.setItem(i, st);
                    templateBe.setItem(i, st.isEmpty() ? ItemStack.EMPTY : st.copy());
                }
            } finally {
                backing.suppressDirty = false;
            }
        }

        /**
         * Runs a menu click and atomically rolls back container, player inventory, and carried
         * stack if the click would push the encoded container NBT past
         * {@link DetachedContainerCodec#MAX_NBT_BYTES}. Pure extractions and shrinks are always
         * allowed without re-encoding.
         */
        void guardedClick(
            AbstractContainerMenu menu,
            int slotIndex,
            int button,
            net.minecraft.world.inventory.ContainerInput input,
            Player player,
            Runnable superClick
        ) {
            // Actions that can only remove/clone items or drop outside the window never grow the container.
            if (input == net.minecraft.world.inventory.ContainerInput.THROW
                || input == net.minecraft.world.inventory.ContainerInput.CLONE
                || input == net.minecraft.world.inventory.ContainerInput.PICKUP_ALL
                || (input == net.minecraft.world.inventory.ContainerInput.PICKUP
                    && slotIndex == AbstractContainerMenu.SLOT_CLICKED_OUTSIDE)
                || (input == net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT
                    && AbstractContainerMenu.getQuickcraftHeader(button) != 2)) {
                superClick.run();
                return;
            }
            HolderGetter.Provider regs = resolveRegistries(player);
            if (regs == null || player == null) {
                superClick.run();
                return;
            }
            Inventory pInv = player.getInventory();
            // Pre-check the single SWAP branch in 26.4.1 AbstractContainerMenu.doClick that can call
            // Player.drop() when an overstacked hotbar item is split into a smaller-cap slot.
            if (input == net.minecraft.world.inventory.ContainerInput.SWAP
                && slotIndex >= 0 && slotIndex < kind.slots
                && button >= 0 && button < pInv.getContainerSize()) {
                ItemStack incoming = pInv.getItem(button);
                int slotMax = menu.getSlot(slotIndex).getMaxStackSize(incoming);
                if (!incoming.isEmpty() && incoming.getCount() > slotMax) {
                    ItemStack splitPreview = incoming.copyWithCount(Math.max(0, slotMax));
                    int measured = measureBackingWithinLimit(regs, slotIndex, splitPreview);
                    templateBe.setItem(slotIndex, backing.getItem(slotIndex).copy());
                    if (measured < 0) {
                        menu.broadcastFullState();
                        return;
                    }
                }
            }

            ItemStack[] prevBacking = new ItemStack[kind.slots];
            for (int i = 0; i < kind.slots; i++) {
                prevBacking[i] = backing.getItem(i).copy();
            }
            int invSize = pInv.getContainerSize();
            ItemStack[] prevInv = new ItemStack[invSize];
            for (int i = 0; i < invSize; i++) {
                prevInv[i] = pInv.getItem(i).copy();
            }
            ItemStack prevCarried = menu.getCarried().copy();
            boolean prevDirty = this.dirty;
            long prevDirtyRev = this.dirtyRev;
            byte[] prevCached = this.cachedEncoded;
            long prevCachedRev = this.cachedRev;

            superClick.run();

            boolean anyCouldGrow = false;
            boolean anyPatchedNow = false;
            for (int i = 0; i < kind.slots; i++) {
                ItemStack before = prevBacking[i];
                ItemStack after = backing.getItem(i);
                if (!after.isEmpty() && !after.getComponentsPatch().isEmpty()) {
                    anyPatchedNow = true;
                }
                if (after.isEmpty()) {
                    continue;
                }
                if (!before.isEmpty() && ItemStack.isSameItemSameComponents(before, after)) {
                    if (after.getCount() > before.getCount()) {
                        anyCouldGrow = true;
                    }
                } else {
                    anyCouldGrow = true;
                }
            }
            if (!anyCouldGrow) {
                return;
            }
            // Fast path: when no slot carries a component patch and the container's base metadata
            // is well below MAX_NBT_BYTES, up to 27 plain stacks cannot overflow 2 MiB.
            if (!anyPatchedNow && this.baseMetadataSmall) {
                return;
            }
            int measured = measureBackingWithinLimit(regs, -1, ItemStack.EMPTY);
            if (measured >= 0) {
                return;
            }
            // Overflow (or encode failure): atomically roll back with exact item conservation.
            restoreBackingAndTemplate(prevBacking);
            for (int i = 0; i < invSize; i++) {
                pInv.setItem(i, prevInv[i]);
            }
            pInv.setChanged();
            menu.setCarried(prevCarried);
            this.dirty = prevDirty;
            this.dirtyRev = prevDirtyRev;
            this.cachedEncoded = prevCached;
            this.cachedRev = prevCachedRev;
            menu.broadcastFullState();
        }

        AbstractContainerMenu createMenu(int syncId, Inventory inv) {
            return switch (kind) {
                case CHEST, TRAPPED_CHEST, BARREL ->
                    new ChestMenu(MenuType.GENERIC_9x3, syncId, inv, backing, 3) {
                        @Override
                        public void clicked(int slotIndex, int button, net.minecraft.world.inventory.ContainerInput input, Player p) {
                            guardedClick(this, slotIndex, button, input, p, () -> super.clicked(slotIndex, button, input, p));
                        }
                        @Override
                        public void removed(Player p) {
                            try { super.removed(p); } finally { onMenuRemoved(p, this); }
                        }
                    };
                case SHULKER_BOX ->
                    new ShulkerBoxMenu(syncId, inv, backing) {
                        @Override
                        public void clicked(int slotIndex, int button, net.minecraft.world.inventory.ContainerInput input, Player p) {
                            guardedClick(this, slotIndex, button, input, p, () -> super.clicked(slotIndex, button, input, p));
                        }
                        @Override
                        public void removed(Player p) {
                            try { super.removed(p); } finally { onMenuRemoved(p, this); }
                        }
                    };
                case HOPPER ->
                    new HopperMenu(syncId, inv, backing) {
                        @Override
                        public void clicked(int slotIndex, int button, net.minecraft.world.inventory.ContainerInput input, Player p) {
                            guardedClick(this, slotIndex, button, input, p, () -> super.clicked(slotIndex, button, input, p));
                        }
                        @Override
                        public void removed(Player p) {
                            try { super.removed(p); } finally { onMenuRemoved(p, this); }
                        }
                    };
                case DISPENSER, DROPPER ->
                    new DispenserMenu(syncId, inv, backing) {
                        @Override
                        public void clicked(int slotIndex, int button, net.minecraft.world.inventory.ContainerInput input, Player p) {
                            guardedClick(this, slotIndex, button, input, p, () -> super.clicked(slotIndex, button, input, p));
                        }
                        @Override
                        public void removed(Player p) {
                            try { super.removed(p); } finally { onMenuRemoved(p, this); }
                        }
                    };
            };
        }
    }

    private record PollSnapshot(EntryKey key, long gen, byte[] encoded, boolean open, long dirtyRev) {}

    /** Guards {@link #ENTRIES}, {@link #SLOT_COUNTS}, and {@link #PENDING_CLEAR_SLOTS} for off-thread slot clears. */
    private static final Object LOCK = new Object();
    private static final HashMap<EntryKey, Entry> ENTRIES = new HashMap<>();
    private static final HashMap<Integer, Integer> SLOT_COUNTS = new HashMap<>();
    private static final BitSet PENDING_CLEAR_SLOTS = new BitSet();
    private static volatile boolean hasPendingClears;
    private static volatile boolean hasAnyEntries;

    // Server-thread-only chunked open accumulator.
    private static byte[] openBuf;
    private static int openOff;
    private static int openTotal;
    private static int openSlot;
    private static int openPlayerId;
    private static long openId;
    private static int openDim;
    private static int openStateId;
    private static long openXBits;
    private static long openYBits;
    private static long openZBits;

    // Server-thread-only chunked container_signal_of accumulator.
    private static byte[] sigBuf;
    private static int sigOff;
    private static int sigTotal;
    private static int sigStateId;

    // Server-thread-only chunked poll snapshot.
    private static long pollSnapSeq;
    private static PollSnapshot pollSnap;

    private Mc264DetachedContainers() {}

    /** Dispatches {@link DetachedContainerCodec} ({@code 55..58}) synchronous host calls. */
    static int handleSyncCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case DetachedContainerCodec.SYNC_OP_DETACHED_CONTAINER_OPEN ->
                hcOpen(ad, in, inLen, out, outCap);
            case DetachedContainerCodec.SYNC_OP_DETACHED_CONTAINER_POLL ->
                hcPoll(ad, in, inLen, out, outCap);
            case DetachedContainerCodec.SYNC_OP_DETACHED_CONTAINER_CLOSE ->
                hcClose(ad, in, inLen, out, outCap);
            case DetachedContainerCodec.SYNC_OP_CONTAINER_SIGNAL_OF ->
                hcSignalOf(ad, in, inLen, out, outCap);
            default -> HostCallCodec.HC_ERR_BAD_ARG;
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean val) {
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = (byte) (val ? 1 : 0);
        return 1;
    }

    private static int replyPollHdr(byte[] out, int status, boolean open, int nbtLen, long gen) {
        out[0] = (byte) status;
        out[1] = (byte) (open ? 1 : 0);
        out[2] = 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, nbtLen);
        HostCallCodec.putLe64(out, 8, gen);
        return DetachedContainerCodec.POLL_RESP_HDR_BYTES;
    }

    private static int replySignal(byte[] out, int status, int signal) {
        out[0] = (byte) status;
        out[1] = (byte) signal;
        return DetachedContainerCodec.SIGNAL_RESP_BYTES;
    }

    private static void clearOpenBuf() {
        openBuf = null;
        openOff = 0;
        openTotal = 0;
    }

    private static void clearSigBuf() {
        sigBuf = null;
        sigOff = 0;
        sigTotal = 0;
    }

    /** Returns {@code true} when {@code sp} is an online, living, non-spectator, non-synthetic player. */
    static boolean isEligiblePlayer(ServerPlayer sp) {
        return sp != null
            && !sp.isRemoved()
            && !sp.hasDisconnected()
            && sp.isAlive()
            && !sp.isSpectator()
            && sp.connection != null
            && !Mc264FakePlayer.isSyntheticPlayer(sp);
    }

    /** Resolves {@code stateId} strictly without falling back to air on out-of-range IDs. */
    static BlockState resolveStateByIdStrict(int stateId) {
        if (stateId < 0 || stateId >= Block.BLOCK_STATE_REGISTRY.size()) {
            return null;
        }
        return Block.BLOCK_STATE_REGISTRY.byId(stateId);
    }

    /**
     * Maps {@code state} to an allowlisted vanilla single-container {@link Kind}, or {@code null}
     * for every other block (including furnaces, brewing stands, command blocks, air, and custom subclasses).
     */
    static Kind resolveKind(BlockState state) {
        if (state == null) {
            return null;
        }
        Block b = state.getBlock();
        if (b == Blocks.CHEST) {
            return Kind.CHEST;
        }
        if (b == Blocks.TRAPPED_CHEST) {
            return Kind.TRAPPED_CHEST;
        }
        if (b == Blocks.BARREL) {
            return Kind.BARREL;
        }
        if (b instanceof ShulkerBoxBlock && b.getClass() == ShulkerBoxBlock.class) {
            return Kind.SHULKER_BOX;
        }
        if (b == Blocks.HOPPER) {
            return Kind.HOPPER;
        }
        if (b == Blocks.DISPENSER) {
            return Kind.DISPENSER;
        }
        if (b == Blocks.DROPPER) {
            return Kind.DROPPER;
        }
        return null;
    }

    /** Creates an unplaced ({@code level == null}) container block entity for {@code (kind, state)}. */
    static RandomizableContainerBlockEntity createUnplaced(Kind kind, BlockState state) {
        return switch (kind) {
            case CHEST -> new ChestBlockEntity(BlockPos.ZERO, state);
            case TRAPPED_CHEST -> new TrappedChestBlockEntity(BlockPos.ZERO, state);
            case BARREL -> new BarrelBlockEntity(BlockPos.ZERO, state);
            case SHULKER_BOX -> {
                ShulkerBoxBlock sbb = (ShulkerBoxBlock) state.getBlock();
                yield new ShulkerBoxBlockEntity(sbb.getColor(), BlockPos.ZERO, state);
            }
            case HOPPER -> new HopperBlockEntity(BlockPos.ZERO, state);
            case DISPENSER -> new DispenserBlockEntity(BlockPos.ZERO, state);
            case DROPPER -> new DropperBlockEntity(BlockPos.ZERO, state);
        };
    }

    /**
     * Strictly parses uncompressed binary NBT (matching {@code WorldRead.block_entity_nbt} with
     * {@code BE_NBT_INCLUDE_COMPONENTS}) and loads it into a fresh unplaced block entity.
     * Rejects empty, oversized, truncated, trailing-byte, mismatched-{@code id}, or malformed NBT.
     */
    static RandomizableContainerBlockEntity loadUnplaced(
        Kind kind,
        BlockState state,
        byte[] payload,
        HolderGetter.Provider registries
    ) {
        if (kind == null || state == null || payload == null || registries == null
            || payload.length == 0 || payload.length > DetachedContainerCodec.MAX_NBT_BYTES) {
            return null;
        }
        CompoundTag tag;
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(payload))) {
            tag = NbtIo.read(
                dis,
                new NbtAccounter(DetachedContainerCodec.MAX_NBT_BYTES, DetachedContainerCodec.NBT_MAX_DEPTH)
            );
            if (tag == null || dis.read() != -1) {
                return null;
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        RandomizableContainerBlockEntity be;
        try {
            be = createUnplaced(kind, state);
        } catch (RuntimeException e) {
            return null;
        }
        net.minecraft.nbt.Tag rawIdTag = tag.get("id");
        if (rawIdTag != null && !(rawIdTag instanceof net.minecraft.nbt.StringTag)) {
            return null;
        }
        Optional<String> idOpt = tag.getString("id");
        if (idOpt.isPresent() && !idOpt.get().isEmpty()) {
            Identifier expected = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
            Identifier parsed = Identifier.tryParse(idOpt.get());
            if (expected == null || parsed == null || !expected.equals(parsed)) {
                return null;
            }
        }
        int expectedItems = validateItemsTagStructure(tag.get("Items"), kind.slots);
        if (expectedItems < 0) {
            return null;
        }
        tag.remove("id");
        tag.remove("x");
        tag.remove("y");
        tag.remove("z");
        try {
            ProblemReporter.Collector problems = new ProblemReporter.Collector();
            ValueInput vi = TagValueInput.create(problems, registries, tag);
            be.loadWithComponents(vi);
            if (problems.hasAnyProblems()) {
                return null;
            }
            if (be.getLootTable() == null && expectedItems > 0) {
                int loadedItems = 0;
                for (int i = 0; i < kind.slots; i++) {
                    if (!be.getItem(i).isEmpty()) {
                        loadedItems++;
                    }
                }
                if (loadedItems != expectedItems) {
                    return null;
                }
            }
            return be;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Validates the shape and slot indices of an optional {@code Items} NBT tag before
     * {@code ContainerHelper.loadAllItems} runs (which otherwise silently skips out-of-range
     * slots and overwrites duplicates). Returns the entry count ({@code >= 0}), or {@code -1}
     * when invalid.
     */
    private static int validateItemsTagStructure(net.minecraft.nbt.Tag itemsTag, int slotCount) {
        if (itemsTag == null) {
            return 0;
        }
        if (!(itemsTag instanceof net.minecraft.nbt.ListTag list)) {
            return -1;
        }
        int n = list.size();
        if (n > slotCount) {
            return -1;
        }
        boolean[] seen = new boolean[slotCount];
        for (int i = 0; i < n; i++) {
            net.minecraft.nbt.Tag elem = list.get(i);
            if (!(elem instanceof CompoundTag entry)) {
                return -1;
            }
            net.minecraft.nbt.Tag slotTag = entry.get("Slot");
            int slot;
            if (slotTag instanceof net.minecraft.nbt.ByteTag bt) {
                slot = Byte.toUnsignedInt(bt.byteValue());
            } else if (slotTag instanceof net.minecraft.nbt.ShortTag st) {
                slot = st.shortValue();
            } else if (slotTag instanceof net.minecraft.nbt.IntTag it) {
                slot = it.intValue();
            } else {
                return -1;
            }
            if (slot < 0 || slot >= slotCount || seen[slot]) {
                return -1;
            }
            seen[slot] = true;
        }
        return n;
    }

    /**
     * Serializes {@code be} using {@code saveWithoutMetadata} (matching {@code BE_NBT_INCLUDE_COMPONENTS}).
     * Returns the encoded bytes, or {@code null} on error or overflow (writing the clamped total byte
     * count into {@code overflowLenOut[0]} when overflowed).
     */
    static byte[] encodeWithoutMetadata(
        RandomizableContainerBlockEntity be,
        HolderGetter.Provider registries,
        int[] overflowLenOut
    ) {
        if (overflowLenOut != null && overflowLenOut.length > 0) {
            overflowLenOut[0] = 0;
        }
        CompoundTag tag;
        try {
            tag = be.saveWithoutMetadata(registries);
        } catch (RuntimeException e) {
            return null;
        }
        BoundedByteArrayOutputStream baos = new BoundedByteArrayOutputStream(DetachedContainerCodec.MAX_NBT_BYTES);
        try (DataOutputStream dos = new DataOutputStream(baos)) {
            NbtIo.write(tag, dos);
        } catch (IOException | RuntimeException e) {
            return null;
        }
        if (baos.overflowed()) {
            if (overflowLenOut != null && overflowLenOut.length > 0) {
                overflowLenOut[0] = Math.max(DetachedContainerCodec.MAX_NBT_BYTES + 1, baos.totalWrittenClamped());
            }
            return null;
        }
        return baos.toByteArray();
    }

    /**
     * Computes the vanilla comparator output signal ({@code 0..=15}) for {@code (state, payload)},
     * or {@code -1} for unsupported blocks or invalid NBT. Returns {@code 0} without rolling when
     * an unrolled {@code LootTable} is present.
     */
    static int computeSignal(BlockState state, byte[] payload, HolderGetter.Provider registries) {
        Kind kind = resolveKind(state);
        if (kind == null) {
            return -1;
        }
        RandomizableContainerBlockEntity be = loadUnplaced(kind, state, payload, registries);
        if (be == null) {
            return -1;
        }
        if (be.getLootTable() != null) {
            return 0;
        }
        int sig = AbstractContainerMenu.getRedstoneSignalFromContainer(be);
        if (sig < 0) {
            return 0;
        }
        return Math.min(sig, 15);
    }

    private static int hcOpen(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < DetachedContainerCodec.OPEN_REQ_HDR_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < DetachedContainerCodec.OPEN_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        long id = HostCallCodec.getLe64(in, 8);
        int dim = HostCallCodec.getLe32(in, 16);
        int stateId = HostCallCodec.getLe32(in, 20);
        long xBits = HostCallCodec.getLe64(in, 24);
        long yBits = HostCallCodec.getLe64(in, 32);
        long zBits = HostCallCodec.getLe64(in, 40);
        int offset = HostCallCodec.getLe32(in, 48);
        int total = HostCallCodec.getLe32(in, 52);
        int chunk = inLen - DetachedContainerCodec.OPEN_REQ_HDR_BYTES;
        if (ownerSlot < 0 || ownerSlot >= DetachedContainerCodec.MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (total < 0 || total > DetachedContainerCodec.MAX_NBT_BYTES
            || offset < 0 || chunk < 0 || chunk > DetachedContainerCodec.SYNC_CHUNK_MAX
            || offset > total - chunk
            || (total > 0 && chunk == 0)) {
            if (ad != null && ad.server() != null && ad.server().isSameThread()) {
                clearOpenBuf();
            }
            return replyBool(out, outCap, false);
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return replyBool(out, outCap, false);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return replyBool(out, outCap, false);
        }
        drainPendingClearsOnServerThread(srv);

        double x = Double.longBitsToDouble(xBits);
        double y = Double.longBitsToDouble(yBits);
        double z = Double.longBitsToDouble(zBits);
        if (playerId == 0 || !DetachedContainerCodec.isValidPos(x, y, z)) {
            clearOpenBuf();
            return replyBool(out, outCap, false);
        }

        byte[] payload;
        if (offset == 0 && chunk == total) {
            clearOpenBuf();
            payload = total == 0
                ? new byte[0]
                : Arrays.copyOfRange(in, DetachedContainerCodec.OPEN_REQ_HDR_BYTES, inLen);
        } else {
            if (offset == 0) {
                openBuf = new byte[total];
                openOff = 0;
                openTotal = total;
                openSlot = ownerSlot;
                openPlayerId = playerId;
                openId = id;
                openDim = dim;
                openStateId = stateId;
                openXBits = xBits;
                openYBits = yBits;
                openZBits = zBits;
            } else if (openBuf == null || offset != openOff || total != openTotal
                || ownerSlot != openSlot || playerId != openPlayerId || id != openId
                || dim != openDim || stateId != openStateId
                || xBits != openXBits || yBits != openYBits || zBits != openZBits) {
                clearOpenBuf();
                return replyBool(out, outCap, false);
            }
            System.arraycopy(in, DetachedContainerCodec.OPEN_REQ_HDR_BYTES, openBuf, offset, chunk);
            openOff = offset + chunk;
            if (openOff < total) {
                return replyBool(out, outCap, true);
            }
            payload = openBuf;
            clearOpenBuf();
        }

        BlockState state = resolveStateByIdStrict(stateId);
        Kind kind = resolveKind(state);
        if (kind == null) {
            return replyBool(out, outCap, false);
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return replyBool(out, outCap, false);
        }
        BlockPos bp = BlockPos.containing(x, y, z);
        if (!lvl.isInValidBounds(bp)) {
            return replyBool(out, outCap, false);
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligiblePlayer(sp) || sp.level() != lvl) {
            return replyBool(out, outCap, false);
        }
        if (sp.distanceToSqr(x, y, z) > DetachedContainerCodec.MAX_REACH_SQ) {
            return replyBool(out, outCap, false);
        }
        if (!lvl.mayInteract(sp, bp)) {
            return replyBool(out, outCap, false);
        }

        EntryKey key = new EntryKey(ownerSlot, id);
        Entry existing;
        synchronized (LOCK) {
            existing = ENTRIES.get(key);
        }
        if (existing != null) {
            if (existing.removed || existing.kind != kind) {
                return replyBool(out, outCap, false);
            }
            if (!existing.templateBe.canOpen(sp)) {
                return replyBool(out, outCap, false);
            }
            existing.dim = dim;
            existing.level = lvl;
            existing.x = x;
            existing.y = y;
            existing.z = z;
            boolean wasClosed = existing.closed;
            existing.closed = false;
            boolean opened = openMenuForPlayer(sp, existing);
            if (!opened) {
                existing.closed = wasClosed;
            }
            return replyBool(out, outCap, opened);
        }

        if (!hasCapacity(ownerSlot)) {
            return replyBool(out, outCap, false);
        }
        HolderGetter.Provider regs = srv.registryAccess();
        RandomizableContainerBlockEntity be = loadUnplaced(kind, state, payload, regs);
        if (be == null || be.getLootTable() != null || !be.canOpen(sp)) {
            return replyBool(out, outCap, false);
        }
        int initialLen = measureEncodedWithinLimit(be, regs, DetachedContainerCodec.MAX_NBT_BYTES);
        if (initialLen < 0) {
            return replyBool(out, outCap, false);
        }
        DetachedBacking backing = new DetachedBacking(kind);
        backing.loadFrom(be);
        Entry created = new Entry(key, kind, be, backing, dim, lvl, x, y, z);
        created.registries = regs;
        created.baseMetadataSmall = initialLen <= DetachedContainerCodec.MAX_NBT_BYTES - PLAIN_ITEMS_HEADROOM_BYTES;
        backing.bind(created);
        if (!openMenuForPlayer(sp, created)) {
            return replyBool(out, outCap, false);
        }
        if (!putEntry(created)) {
            created.closed = true;
            created.removed = true;
            closeAllViewers(created);
            return replyBool(out, outCap, false);
        }
        return replyBool(out, outCap, true);
    }

    private static boolean openMenuForPlayer(ServerPlayer sp, Entry entry) {
        Component title = entry.templateBe.getDisplayName();
        AbstractContainerMenu[] holder = new AbstractContainerMenu[1];
        OptionalInt cid = sp.openMenu(new SimpleMenuProvider(
            (syncId, inv, p) -> {
                if (p != sp || entry.removed) {
                    return null;
                }
                AbstractContainerMenu menu = entry.createMenu(syncId, inv);
                holder[0] = menu;
                return menu;
            },
            title
        ));
        if (cid.isEmpty() || holder[0] == null || sp.containerMenu != holder[0]) {
            return false;
        }
        entry.viewers.put(sp, holder[0]);
        return true;
    }

    private static int hcPoll(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DetachedContainerCodec.POLL_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < DetachedContainerCodec.POLL_RESP_HDR_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        long id = HostCallCodec.getLe64(in, 8);
        double x = Double.longBitsToDouble(HostCallCodec.getLe64(in, 16));
        double y = Double.longBitsToDouble(HostCallCodec.getLe64(in, 24));
        double z = Double.longBitsToDouble(HostCallCodec.getLe64(in, 32));
        int callerCap = HostCallCodec.getLe32(in, 40);
        int offset = HostCallCodec.getLe32(in, 44);
        long reqGen = HostCallCodec.getLe64(in, 48);
        if (ownerSlot < 0 || ownerSlot >= DetachedContainerCodec.MAX_MOD_SLOTS
            || callerCap < 0 || offset < 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        // Allowed while serverStopping is true so mods can perform one final poll inside on_save
        // after onBeforeServerStop closes viewers; rejected once serverStopped is true.
        if (ad == null || ad.isServerStopped()) {
            return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_NONE, false, 0, 0L);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_NONE, false, 0, 0L);
        }
        drainPendingClearsOnServerThread(srv);
        ServerLevel lvl = ad.levelForDim(dim);
        return pollEntry(
            new EntryKey(ownerSlot, id),
            dim,
            lvl,
            x,
            y,
            z,
            callerCap,
            offset,
            reqGen,
            srv.registryAccess(),
            out,
            outCap
        );
    }

    /** Core server-thread poll state machine (package-private for bootstrapped tests). */
    static int pollEntry(
        EntryKey key,
        int dim,
        ServerLevel lvl,
        double x,
        double y,
        double z,
        int callerCap,
        int offset,
        long reqGen,
        HolderGetter.Provider registries,
        byte[] out,
        int outCap
    ) {
        int maxCopy = Math.min(DetachedContainerCodec.SYNC_CHUNK_MAX, outCap - DetachedContainerCodec.POLL_RESP_HDR_BYTES);
        if (offset > 0) {
            PollSnapshot snap = pollSnap;
            if (snap == null || reqGen != snap.gen() || !snap.key().equals(key) || offset >= snap.encoded().length) {
                pollSnap = null;
                return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_CHANGED, false, 0, 0L);
            }
            if (maxCopy <= 0) {
                return HostCallCodec.HC_ERR_TOO_SMALL;
            }
            int n = Math.min(maxCopy, snap.encoded().length - offset);
            System.arraycopy(snap.encoded(), offset, out, DetachedContainerCodec.POLL_RESP_HDR_BYTES, n);
            if (offset + n >= snap.encoded().length) {
                pollSnap = null;
                Entry cur;
                synchronized (LOCK) {
                    cur = ENTRIES.get(key);
                }
                if (cur != null && cur.dirtyRev == snap.dirtyRev()) {
                    cur.dirty = false;
                    cur.cachedEncoded = null;
                    if (cur.viewers.isEmpty()) {
                        removeEntry(key, cur);
                    }
                }
            }
            replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_OK, snap.open(), snap.encoded().length, snap.gen());
            return DetachedContainerCodec.POLL_RESP_HDR_BYTES + n;
        }

        pollSnap = null;
        if (!DetachedContainerCodec.isValidPos(x, y, z)) {
            return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_NONE, false, 0, 0L);
        }
        Entry entry;
        synchronized (LOCK) {
            entry = ENTRIES.get(key);
        }
        if (entry == null || entry.removed) {
            return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_NONE, false, 0, 0L);
        }
        entry.dim = dim;
        entry.level = lvl;
        entry.x = x;
        entry.y = y;
        entry.z = z;
        pruneInvalidViewers(entry);
        boolean open = !entry.viewers.isEmpty();

        if (!entry.dirty) {
            if (!open) {
                removeEntry(key, entry);
            }
            return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_OK, open, 0, 0L);
        }

        byte[] encoded = (entry.cachedEncoded != null && entry.cachedRev == entry.dirtyRev)
            ? entry.cachedEncoded
            : null;
        if (encoded == null) {
            for (int i = 0; i < entry.kind.slots; i++) {
                entry.templateBe.setItem(i, entry.backing.getItem(i).copy());
            }
            int[] overflowLen = new int[1];
            encoded = encodeWithoutMetadata(entry.templateBe, registries, overflowLen);
            if (encoded == null) {
                if (overflowLen[0] > 0) {
                    return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_TOO_SMALL, open, overflowLen[0], 0L);
                }
                return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_NONE, open, 0, 0L);
            }
            entry.cachedEncoded = encoded;
            entry.cachedRev = entry.dirtyRev;
        }

        int cappedCaller = Math.min(callerCap, DetachedContainerCodec.MAX_NBT_BYTES);
        if (encoded.length > cappedCaller) {
            // Copy nothing, keep dirty flag and closed entry alive so the caller can retry with a larger buffer.
            return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_TOO_SMALL, open, encoded.length, 0L);
        }
        if (encoded.length > 0 && maxCopy <= 0) {
            return replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_TOO_SMALL, open, encoded.length, 0L);
        }

        long gen = ++pollSnapSeq;
        if (gen == 0L) {
            gen = ++pollSnapSeq;
        }
        int n = Math.min(maxCopy, encoded.length);
        if (n > 0) {
            System.arraycopy(encoded, 0, out, DetachedContainerCodec.POLL_RESP_HDR_BYTES, n);
        }
        if (n == encoded.length) {
            entry.dirty = false;
            entry.cachedEncoded = null;
            if (!open) {
                removeEntry(key, entry);
            }
        } else {
            pollSnap = new PollSnapshot(key, gen, encoded, open, entry.dirtyRev);
        }
        replyPollHdr(out, DetachedContainerCodec.POLL_STATUS_OK, open, encoded.length, gen);
        return DetachedContainerCodec.POLL_RESP_HDR_BYTES + n;
    }

    private static int hcClose(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != DetachedContainerCodec.CLOSE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < DetachedContainerCodec.CLOSE_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int pad = HostCallCodec.getLe32(in, 4);
        long id = HostCallCodec.getLe64(in, 8);
        if (ownerSlot < 0 || ownerSlot >= DetachedContainerCodec.MAX_MOD_SLOTS || pad != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad == null || ad.isServerStopped()) {
            return replyBool(out, outCap, false);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return replyBool(out, outCap, false);
        }
        drainPendingClearsOnServerThread(srv);
        return replyBool(out, outCap, closeEntry(new EntryKey(ownerSlot, id)));
    }

    /** Closes all viewers of {@code key}; keeps the entry for one final poll if dirty. */
    static boolean closeEntry(EntryKey key) {
        Entry entry;
        synchronized (LOCK) {
            entry = ENTRIES.get(key);
        }
        if (entry == null || entry.removed) {
            return false;
        }
        entry.closed = true;
        closeAllViewers(entry);
        if (pollSnap != null && pollSnap.key().equals(key)) {
            pollSnap = null;
        }
        if (!entry.dirty) {
            removeEntry(key, entry);
        }
        return true;
    }

    private static int hcSignalOf(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < DetachedContainerCodec.SIGNAL_REQ_HDR_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < DetachedContainerCodec.SIGNAL_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int stateId = HostCallCodec.getLe32(in, 0);
        int offset = HostCallCodec.getLe32(in, 4);
        int total = HostCallCodec.getLe32(in, 8);
        int chunk = inLen - DetachedContainerCodec.SIGNAL_REQ_HDR_BYTES;
        if (total <= 0 || total > DetachedContainerCodec.MAX_NBT_BYTES
            || offset < 0 || chunk <= 0 || chunk > DetachedContainerCodec.SYNC_CHUNK_MAX
            || offset > total - chunk) {
            if (ad != null && ad.server() != null && ad.server().isSameThread()) {
                clearSigBuf();
            }
            return replySignal(out, DetachedContainerCodec.SIGNAL_STATUS_NONE, 0);
        }
        if (ad == null || ad.isServerStopped()) {
            return replySignal(out, DetachedContainerCodec.SIGNAL_STATUS_NONE, 0);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return replySignal(out, DetachedContainerCodec.SIGNAL_STATUS_NONE, 0);
        }
        byte[] payload;
        if (offset == 0 && chunk == total) {
            clearSigBuf();
            payload = Arrays.copyOfRange(in, DetachedContainerCodec.SIGNAL_REQ_HDR_BYTES, inLen);
        } else {
            if (offset == 0) {
                sigBuf = new byte[total];
                sigOff = 0;
                sigTotal = total;
                sigStateId = stateId;
            } else if (sigBuf == null || offset != sigOff || total != sigTotal || stateId != sigStateId) {
                clearSigBuf();
                return replySignal(out, DetachedContainerCodec.SIGNAL_STATUS_NONE, 0);
            }
            System.arraycopy(in, DetachedContainerCodec.SIGNAL_REQ_HDR_BYTES, sigBuf, offset, chunk);
            sigOff = offset + chunk;
            if (sigOff < total) {
                return replySignal(out, DetachedContainerCodec.SIGNAL_STATUS_CONTINUE, 0);
            }
            payload = sigBuf;
            clearSigBuf();
        }
        BlockState state = resolveStateByIdStrict(stateId);
        int sig = computeSignal(state, payload, srv.registryAccess());
        if (sig < 0) {
            return replySignal(out, DetachedContainerCodec.SIGNAL_STATUS_NONE, 0);
        }
        return replySignal(out, DetachedContainerCodec.SIGNAL_STATUS_SOME, sig);
    }

    static boolean hasCapacity(int ownerSlot) {
        synchronized (LOCK) {
            if (ENTRIES.size() >= DetachedContainerCodec.MAX_GLOBAL) {
                return false;
            }
            Integer cnt = SLOT_COUNTS.get(Integer.valueOf(ownerSlot));
            return cnt == null || cnt.intValue() < DetachedContainerCodec.MAX_PER_SLOT;
        }
    }

    static boolean putEntry(Entry entry) {
        synchronized (LOCK) {
            if (ENTRIES.containsKey(entry.key)) {
                return false;
            }
            if (ENTRIES.size() >= DetachedContainerCodec.MAX_GLOBAL) {
                return false;
            }
            Integer slotObj = Integer.valueOf(entry.key.ownerSlot());
            int cur = SLOT_COUNTS.getOrDefault(slotObj, Integer.valueOf(0)).intValue();
            if (cur >= DetachedContainerCodec.MAX_PER_SLOT) {
                return false;
            }
            ENTRIES.put(entry.key, entry);
            SLOT_COUNTS.put(slotObj, Integer.valueOf(cur + 1));
            hasAnyEntries = true;
            return true;
        }
    }

    private static void removeEntry(EntryKey key, Entry expected) {
        synchronized (LOCK) {
            Entry cur = ENTRIES.get(key);
            if (cur != expected) {
                return;
            }
            ENTRIES.remove(key);
            expected.removed = true;
            decrementSlotCountLocked(key.ownerSlot());
            hasAnyEntries = !ENTRIES.isEmpty();
        }
    }

    private static void decrementSlotCountLocked(int ownerSlot) {
        Integer slotObj = Integer.valueOf(ownerSlot);
        Integer cur = SLOT_COUNTS.get(slotObj);
        if (cur == null) {
            return;
        }
        if (cur.intValue() <= 1) {
            SLOT_COUNTS.remove(slotObj);
        } else {
            SLOT_COUNTS.put(slotObj, Integer.valueOf(cur.intValue() - 1));
        }
    }

    private static void closePlayerMenu(ServerPlayer sp, AbstractContainerMenu expectedMenu) {
        if (sp == null || sp.containerMenu != expectedMenu) {
            return;
        }
        if (sp.connection != null && !sp.hasDisconnected()) {
            sp.closeContainer();
        } else {
            sp.doCloseContainer();
        }
    }

    private static void pruneInvalidViewers(Entry entry) {
        if (entry.viewers.isEmpty()) {
            return;
        }
        List<Map.Entry<ServerPlayer, AbstractContainerMenu>> toClose = null;
        Iterator<Map.Entry<ServerPlayer, AbstractContainerMenu>> it = entry.viewers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<ServerPlayer, AbstractContainerMenu> ve = it.next();
            ServerPlayer sp = ve.getKey();
            AbstractContainerMenu menu = ve.getValue();
            if (sp == null || sp.containerMenu != menu) {
                it.remove();
                continue;
            }
            if (!entry.isViewerValid(sp)) {
                if (toClose == null) {
                    toClose = new ArrayList<>();
                }
                toClose.add(Map.entry(sp, menu));
            }
        }
        if (toClose != null) {
            for (Map.Entry<ServerPlayer, AbstractContainerMenu> ve : toClose) {
                closePlayerMenu(ve.getKey(), ve.getValue());
                entry.viewers.remove(ve.getKey(), ve.getValue());
            }
        }
    }

    private static void closeAllViewers(Entry entry) {
        if (entry.viewers.isEmpty()) {
            return;
        }
        List<Map.Entry<ServerPlayer, AbstractContainerMenu>> snap = new ArrayList<>(entry.viewers.size());
        for (Map.Entry<ServerPlayer, AbstractContainerMenu> ve : entry.viewers.entrySet()) {
            if (ve.getKey() != null && ve.getValue() != null) {
                snap.add(Map.entry(ve.getKey(), ve.getValue()));
            }
        }
        for (Map.Entry<ServerPlayer, AbstractContainerMenu> ve : snap) {
            closePlayerMenu(ve.getKey(), ve.getValue());
            entry.viewers.remove(ve.getKey(), ve.getValue());
        }
    }

    /**
     * Closes all open detached-container menus before {@code on_save} runs during server shutdown,
     * returning carried cursor items via {@link AbstractContainerMenu#removed}. Keeps entries alive
     * so mods can perform one final {@code detached_container_poll} inside {@code on_save};
     * {@link #reset()} clears everything afterward in {@code onServerStop}.
     */
    static void onBeforeServerStop(Mc264Adapter ad, MinecraftServer srv) {
        if (srv != null && srv.isSameThread()) {
            drainPendingClearsOnServerThread(srv);
            clearOpenBuf();
            clearSigBuf();
            pollSnap = null;
        }
        if (!hasAnyEntries) {
            return;
        }
        List<Entry> all;
        synchronized (LOCK) {
            all = new ArrayList<>(ENTRIES.values());
            for (Entry e : all) {
                e.closed = true;
            }
        }
        if (srv != null && srv.isSameThread()) {
            for (Entry e : all) {
                closeAllViewers(e);
            }
        }
    }

    /** Detaches a leaving player from any detached container menu they are currently viewing. */
    static void onPlayerLeave(ServerPlayer player) {
        if (player == null || !hasAnyEntries) {
            return;
        }
        List<Entry> all;
        synchronized (LOCK) {
            all = new ArrayList<>(ENTRIES.values());
        }
        for (Entry e : all) {
            AbstractContainerMenu menu = e.viewers.get(player);
            if (menu != null) {
                closePlayerMenu(player, menu);
                e.viewers.remove(player, menu);
            }
        }
    }

    /**
     * Closes and removes all detached containers owned by {@code slot} (called on mod disable,
     * quarantine, trap, or unload via {@link Mc264CollisionPolicy#clearSlot}). Thread-safe:
     * defers menu closing onto the server thread when called off-thread.
     */
    public static void clearSlot(Mc264Adapter ad, int slot) {
        if (slot < 0 || slot >= DetachedContainerCodec.MAX_MOD_SLOTS) {
            return;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv != null && srv.isSameThread()) {
            clearSlotOnServerThread(slot);
            return;
        }
        if (srv == null) {
            removeSlotEntriesOnly(slot);
            return;
        }
        synchronized (LOCK) {
            for (Entry e : ENTRIES.values()) {
                if (e.key.ownerSlot() == slot) {
                    e.closed = true;
                    e.removed = true;
                }
            }
            PENDING_CLEAR_SLOTS.set(slot);
            hasPendingClears = true;
        }
        srv.execute(() -> drainPendingClearsOnServerThread(srv));
    }

    private static List<Entry> removeSlotEntriesOnly(int slot) {
        List<Entry> removed = null;
        synchronized (LOCK) {
            Iterator<Map.Entry<EntryKey, Entry>> it = ENTRIES.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<EntryKey, Entry> me = it.next();
                if (me.getKey().ownerSlot() == slot) {
                    Entry e = me.getValue();
                    e.closed = true;
                    e.removed = true;
                    it.remove();
                    if (removed == null) {
                        removed = new ArrayList<>();
                    }
                    removed.add(e);
                }
            }
            SLOT_COUNTS.remove(Integer.valueOf(slot));
            hasAnyEntries = !ENTRIES.isEmpty();
        }
        return removed;
    }

    private static void clearSlotOnServerThread(int slot) {
        if (openBuf != null && openSlot == slot) {
            clearOpenBuf();
        }
        if (pollSnap != null && pollSnap.key().ownerSlot() == slot) {
            pollSnap = null;
        }
        List<Entry> removed = removeSlotEntriesOnly(slot);
        if (removed != null) {
            for (Entry e : removed) {
                closeAllViewers(e);
            }
        }
    }

    private static void drainPendingClearsOnServerThread(MinecraftServer srv) {
        if (!hasPendingClears || srv == null || !srv.isSameThread()) {
            return;
        }
        int[] slots;
        synchronized (LOCK) {
            if (PENDING_CLEAR_SLOTS.isEmpty()) {
                hasPendingClears = false;
                return;
            }
            slots = PENDING_CLEAR_SLOTS.stream().toArray();
            PENDING_CLEAR_SLOTS.clear();
            hasPendingClears = false;
        }
        for (int slot : slots) {
            clearSlotOnServerThread(slot);
        }
    }

    /** Returns the current number of tracked entries (package-private for tests). */
    static int entryCountForTest() {
        synchronized (LOCK) {
            return ENTRIES.size();
        }
    }

    /** Returns the tracked entry for {@code key}, or {@code null} (package-private for tests). */
    static Entry getEntryForTest(EntryKey key) {
        synchronized (LOCK) {
            return ENTRIES.get(key);
        }
    }

    /**
     * Drops all detached-container state and chunk accumulators (called on server stop, world load,
     * and {@link Mc264Adapter#uninstall()}). Triggers zero Minecraft {@code <clinit>}.
     */
    public static void reset() {
        synchronized (LOCK) {
            for (Entry e : ENTRIES.values()) {
                e.closed = true;
                e.removed = true;
            }
            ENTRIES.clear();
            SLOT_COUNTS.clear();
            PENDING_CLEAR_SLOTS.clear();
            hasPendingClears = false;
            hasAnyEntries = false;
        }
        clearOpenBuf();
        clearSigBuf();
        pollSnap = null;
    }
}
