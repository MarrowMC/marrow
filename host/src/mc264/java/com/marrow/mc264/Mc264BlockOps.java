package com.marrow.mc264;

import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.MarrowComponentBindTracked;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCallCodec.LootContextHeader;
import com.marrow.hostcore.HostCallCodec.LootEditEntry;
import com.marrow.hostcore.HostCallCodec.LootStackEntry;
import com.marrow.hostcore.HostCallCodec.MbxBlockEntry;
import com.marrow.hostcore.HostCallCodec.MbxFluidEntry;
import com.marrow.hostcore.HostCallCodec.MbxItemMapEntry;
import com.marrow.hostcore.HostCallCodec.MbxPlantEntry;
import com.marrow.hostcore.HostCallCodec.MbxStateEntry;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.WorldEventGate;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.InfestedBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.PitcherCropBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.pattern.BlockInWorld;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.DecoratedPotBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotPattern;
import net.minecraft.world.level.block.entity.PotDecorations;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Server-safe Minecraft {@code 26.4.1} block, loot, tag, and placement helpers.
 * Never imports {@code net.minecraft.client.*}; client-only hooks live in
 * {@code Mc264BlockOpsClient}.
 */
public final class Mc264BlockOps {
    private static final ThreadLocal<Boolean> IN_LOOT_MODIFY = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** Returns {@code true} while the calling thread is inside {@code HOOK_LOOT_MODIFY}. */
    static boolean isInLootModify() {
        return Boolean.TRUE.equals(IN_LOOT_MODIFY.get());
    }
    private static volatile LootTableIndex cachedLootIndex;
    private static volatile ClientLookup clientLookup;

    /** Server-safe callback returning the active client {@link Level} and {@link Player} on client threads. */
    interface ClientLookup {
        Level levelForDim(int dim);
        Player localPlayer();
        boolean isClientThread();
        default GameType localPlayerGameMode() {
            return null;
        }
        default Level clientLevel() {
            return null;
        }
        default Entity cameraEntity() {
            return null;
        }
        default HitResult clientHitResult() {
            return null;
        }
        default float clientPartialTick() {
            return Float.NaN;
        }
        default void scheduleLightCheck(int dim, long posLong, boolean afterQueuedLight) {}
        /** Returns {@code ClientPacketListener.registryAccess()} when on the client thread with an active world and connection. */
        default RegistryAccess connectionRegistryAccess() {
            return null;
        }
    }

    private record LootTableIndex(
        Object holderRef,
        IdentityHashMap<LootTable, Long> hashByTable,
        HashMap<Long, LootTable> tableByHash
    ) {}

    private Mc264BlockOps() {}

    static void setClientLookup(ClientLookup lookup) {
        clientLookup = lookup;
    }

    static ClientLookup clientLookup() {
        return clientLookup;
    }

    static void clearCaches() {
        cachedLootIndex = null;
        CLIENT_RENDER_STACKS.clear();
    }

    // -----------------------------------------------------------------------
    // EventHit staging
    // -----------------------------------------------------------------------

    static HostCoreRuntime.EventHitSnapshot stageHit(HostCoreRuntime runtime, BlockPos pos, BlockHitResult hit) {
        if (runtime == null || pos == null || hit == null) {
            return null;
        }
        return stageHit(runtime, pos, hit.getLocation(), hit.isInside());
    }

    static HostCoreRuntime.EventHitSnapshot stageHit(HostCoreRuntime runtime, BlockPos pos, Vec3 loc, boolean inside) {
        if (runtime == null || pos == null || loc == null) {
            return null;
        }
        float hx = clamp01((float) (loc.x - pos.getX()));
        float hy = clamp01((float) (loc.y - pos.getY()));
        float hz = clamp01((float) (loc.z - pos.getZ()));
        return runtime.pushEventHit(hx, hy, hz, inside);
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.5f;
        }
        return Math.clamp(v, 0.0f, 1.0f);
    }

    private static Vec3 faceCenter(BlockPos pos, Direction dir) {
        double cx = pos.getX() + 0.5d;
        double cy = pos.getY() + 0.5d;
        double cz = pos.getZ() + 0.5d;
        if (dir != null) {
            cx += dir.getStepX() * 0.5d;
            cy += dir.getStepY() * 0.5d;
            cz += dir.getStepZ() * 0.5d;
        }
        return new Vec3(cx, cy, cz);
    }

    // -----------------------------------------------------------------------
    // ITEM_USE_FIRST (before block useItemOn / useWithoutItem)
    // -----------------------------------------------------------------------

    static InteractionResult tryDispatchItemUseFirst(
        Mc264Adapter ad,
        ServerPlayer player,
        ServerLevel sl,
        ItemStack stack,
        InteractionHand hand,
        BlockHitResult hit,
        BlockState state,
        long gameTime
    ) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        int itemFlags = 0;
        Item item = stack.getItem();
        if (item instanceof MarrowItem mi) {
            itemFlags = mi.itemFlags();
        } else if (item instanceof MarrowBlockItem mbi) {
            itemFlags = mbi.itemFlags();
        } else {
            return null;
        }
        if ((itemFlags & ItemDef88.ITEM_USE_FIRST) == 0) {
            return null;
        }
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return null;
        }
        BlockPos pos = hit.getBlockPos();
        Direction face = hit.getDirection();
        Identifier itemId = BuiltInRegistries.ITEM.getKey(item);
        long itemHash = itemId != null ? Xxh64.hash(itemId.toString()) : 0L;
        Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
        int handOrdinal = hand.ordinal();
        Mc264Adapter.refreshActingPlayer(player);
        HostCoreRuntime.EventHitSnapshot prevHit = stageHit(rt, pos, hit);
        boolean handled;
        try {
            handled = rt.dispatchItemAction(
                player.getId(),
                Mc264Adapter.dimensionId(sl),
                pos.getX(), pos.getY(), pos.getZ(),
                face != null ? face.get3DDataValue() : 0,
                Block.getId(state),
                handOrdinal,
                player.isCrouching() || player.isShiftKeyDown(),
                itemHash,
                stack.getCount(),
                stack,
                false,
                player.isCreative(),
                blockHash,
                WorldEventGate.EV_FLAG_USE_FIRST
            );
        } finally {
            rt.popEventHit(prevHit);
        }
        if (!handled) {
            return null;
        }
        rt.recordHandledItemUseOn(player.getId(), handOrdinal, gameTime);
        if (hand == InteractionHand.MAIN_HAND) {
            rt.recordSuppressedOffhandUse(player.getId(), gameTime);
        }
        Mc264Adapter.resendInteractState(player, sl, pos, face);
        return InteractionResult.SUCCESS_SERVER;
    }

    // -----------------------------------------------------------------------
    // HOOK_BLOCK_ATTACK (ServerPlayerGameMode.handleBlockBreakAction)
    // -----------------------------------------------------------------------

    /**
     * Head-veto hook on {@code ServerPlayerGameMode.handleBlockBreakAction}.
     * Fires cancellable {@link HostAbi#HOOK_BLOCK_ATTACK} on {@code START_DESTROY_BLOCK}
     * with exact server-clipped sub-block hit coordinates.
     */
    public static boolean onBeforeBlockBreakAction(
        ServerLevel level,
        ServerPlayer player,
        GameType gameType,
        BlockPos pos,
        ServerboundPlayerActionPacket.Action action,
        Direction dir,
        int maxBuildHeight,
        int sequence
    ) {
        if (action == ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK) {
            Mc264Adapter adStop = Mc264Adapter.activeAdapter();
            if (adStop != null && level != null && player != null && pos != null
                && player.getAbilities().instabuild && adStop.runtime().hasCreativeMiningOverrides()
                && level.isInWorldBounds(pos) && level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                BlockState st = level.getBlockState(pos);
                int mode = Mc264CraftBlockOps.creativeBreakMode(adStop.runtime(), st, dir);
                if (mode == HostCoreRuntime.CREATIVE_NO_BREAK) {
                    if (player.connection != null) {
                        player.connection.send(new ClientboundBlockUpdatePacket(pos, st));
                        player.connection.ackBlockChangesUpTo(sequence);
                    }
                    return true;
                }
                if (mode == HostCoreRuntime.CREATIVE_MINE) {
                    Mc264CraftBlockOps.setActiveMineFace(pos, dir);
                }
            }
            return false;
        }
        if (action != ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || level == null || player == null || pos == null) {
            return false;
        }
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_BLOCK_ATTACK) == 0L || rt.isInHostCall()) {
            return false;
        }
        if (gameType == GameType.SPECTATOR) {
            return false;
        }
        if (!player.isWithinBlockInteractionRange(pos, 1.0d) || pos.getY() > maxBuildHeight) {
            return false;
        }
        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)) {
            return false;
        }
        MinecraftServer srv = level.getServer();
        if (srv != null && srv.isUnderSpawnProtection(level, pos, player)) {
            return false;
        }
        if (gameType != null && player.blockActionRestricted(level, pos, gameType)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || !state.getBlock().isEnabled(level.enabledFeatures())) {
            return false;
        }
        // Clip the player's eye ray against the block's outline shape for exact sub-block hit UV.
        Vec3 eye = player.getEyePosition();
        double reach = player.blockInteractionRange() + 1.5d;
        Vec3 end = eye.add(player.getViewVector(1.0f).scale(reach));
        BlockHitResult clipped = null;
        try {
            VoxelShape shape = state.getShape(level, pos, CollisionContext.of(player));
            if (shape != null && !shape.isEmpty()) {
                clipped = shape.clip(eye, end, pos);
            }
        } catch (RuntimeException ignored) {
            clipped = null;
        }
        Vec3 hitLoc = clipped != null ? clipped.getLocation() : faceCenter(pos, dir);
        boolean inside = clipped != null && clipped.isInside();
        Direction effDir = dir != null ? dir : (clipped != null ? clipped.getDirection() : Direction.NORTH);

        Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
        int flags = player.isCreative() ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        boolean sneaking = player.isCrouching() || player.isShiftKeyDown();
        ItemStack held = player.getMainHandItem();
        Mc264Adapter.refreshActingPlayer(player);

        HostCoreRuntime.EventHitSnapshot prevHit = stageHit(rt, pos, hitLoc, inside);
        int rc;
        try {
            rc = rt.onBlockEvent(
                false,
                false,
                HostAbi.EV_BLOCK_ATTACK,
                player.getId(),
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                effDir.get3DDataValue(),
                state,
                0,
                sneaking,
                held != null ? held : ItemStack.EMPTY,
                flags,
                blockHash
            );
        } finally {
            rt.popEventHit(prevHit);
        }
        if ((rc & (HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_CANCEL_INTERACT)) != 0) {
            if (player.connection != null) {
                player.connection.send(new ClientboundBlockUpdatePacket(pos, level.getBlockState(pos)));
                player.connection.ackBlockChangesUpTo(sequence);
            }
            if (player.inventoryMenu != null) {
                player.inventoryMenu.sendAllDataToRemote();
            }
            return true;
        }
        return false;
    }

    /**
     * Head hook on {@code LevelChunk.removeBlockEntity(BlockPos)}: fires a committed passive
     * {@link HostAbi#EV_BLOCK_BREAK} for vanilla block entities removed outside a player destroy
     * (for example explosions, pistons, or {@code /setblock}) when {@link HostAbi#HOOK_BLOCK_BREAK}
     * is subscribed. Chunk unload calls {@code clearAllBlockEntities}, not {@code removeBlockEntity}.
     */
    public static void onBeforeRemoveBlockEntity(LevelChunk chunk, BlockPos pos) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || chunk == null || pos == null || chunk.isEmpty()) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        boolean wantBreak = (rt.activeHooksMask() & HostAbi.HOOK_BLOCK_BREAK) != 0L;
        boolean wantCommitted = rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_BLOCK_BREAK_COMMITTED);
        boolean wantDataCleanup = !Mc264BlockData.SERVER.isEmpty();
        if (!wantBreak && !wantCommitted && !wantDataCleanup) {
            return;
        }
        Level level = chunk.getLevel();
        if (!(level instanceof ServerLevel sl)) {
            return;
        }
        MinecraftServer srv = sl.getServer();
        if (srv != null && !srv.isSameThread()) {
            return;
        }
        if (rt.isInBlockPlaceRollback() || rt.isInBlockRelocating()) {
            return;
        }
        long pos64 = WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ());
        if (rt.isInPlayerDestroyScope(sl, pos64)) {
            if (wantCommitted || wantDataCleanup) {
                Mc264Adapter.markDestroyBlockRemoved(sl, pos);
            }
            return;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (be == null) {
            return;
        }
        BlockState state = be.getBlockState();
        if (state == null || state.isAir() || state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
            return;
        }
        Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
        // LevelChunk.setBlockState invokes removeBlockEntity before markUnsaved.
        Mc264Adapter.markServerSectionDirty(sl, pos);
        if (wantBreak) {
            rt.onBlockEvent(
                false,
                true,
                HostAbi.EV_BLOCK_BREAK,
                0L,
                Mc264Adapter.dimensionId(sl),
                pos.getX(), pos.getY(), pos.getZ(),
                0,
                state,
                0,
                false,
                ItemStack.EMPTY,
                WorldEventGate.EV_FLAG_COMMITTED,
                blockHash
            );
        }
        if (wantCommitted || wantDataCleanup) {
            Mc264Adapter.onPassiveBlockBreakCommitted(sl, pos, state);
        }
    }

    // -----------------------------------------------------------------------
    // CMD_DROP_BLOCK_LOOT
    // -----------------------------------------------------------------------

    static boolean handleDropBlockLoot(Mc264Adapter ad, byte[] payload, int offset, int length) {
        HostCoreRuntime rt = ad.runtime();
        if (payload == null || length != HostAbi.CMD_DROP_BLOCK_LOOT_BYTES
            || offset < 0 || offset > payload.length - length) {
            rt.diagnostics().warn("CMD_DROP_LOOT_BAD", "Dropped malformed CMD_DROP_BLOCK_LOOT len=" + length);
            return false;
        }
        int dim = HostCallCodec.getLe32(payload, offset);
        int x = HostCallCodec.getLe32(payload, offset + 4);
        int y = HostCallCodec.getLe32(payload, offset + 8);
        int z = HostCallCodec.getLe32(payload, offset + 12);
        int stateId = HostCallCodec.getLe32(payload, offset + 16);
        int playerId = HostCallCodec.getLe32(payload, offset + 20);
        int toolSlot = HostCallCodec.getLe16(payload, offset + 24);
        int reserved = HostCallCodec.getLe16(payload, offset + 26);
        int subtractCount = HostCallCodec.getLe32(payload, offset + 28);
        long subtractItemHash = HostCallCodec.getLe64(payload, offset + 32);
        int flags = HostCallCodec.getLe32(payload, offset + 40);
        int reserved2 = HostCallCodec.getLe32(payload, offset + 44);
        if (reserved != 0 || reserved2 != 0 || (flags & ~HostCallCodec.DROP_LOOT_FLAGS_MASK) != 0) {
            rt.diagnostics().warn("CMD_DROP_LOOT_BAD", "Dropped CMD_DROP_BLOCK_LOOT with invalid flags/reserved");
            return false;
        }
        if (toolSlot > 40 && toolSlot < HostCallCodec.TOOL_SLOT_OFFHAND) {
            rt.diagnostics().warn("CMD_DROP_LOOT_BAD", "Dropped CMD_DROP_BLOCK_LOOT with invalid toolSlot=" + toolSlot);
            return false;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            rt.diagnostics().warn("CMD_DROP_LOOT_NO_LEVEL", "CMD_DROP_BLOCK_LOOT unknown dim=" + dim);
            return false;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInWorldBounds(pos) || !lvl.isLoaded(pos)) {
            return false;
        }
        ServerPlayer player = playerId != 0 ? findServerPlayer(lvl.getServer(), playerId) : null;
        if ((flags & HostCallCodec.DROP_LOOT_CHECK_MAY_INTERACT) != 0 && playerId != 0) {
            if (player == null || !lvl.getWorldBorder().isWithinBounds(pos) || !player.mayInteract(lvl, pos)) {
                return false;
            }
        }
        BlockState state = stateId == 0 ? lvl.getBlockState(pos) : ad.resolveBlockState(stateId, "CMD_DROP_BLOCK_LOOT");
        if (state == null || state.isAir()) {
            return false;
        }
        ItemStack tool = resolveToolStack(rt, player, toolSlot);
        BlockEntity be = (flags & HostCallCodec.DROP_LOOT_INCLUDE_BE) != 0 ? lvl.getBlockEntity(pos) : null;
        List<ItemStack> drops = Block.getDrops(state, lvl, pos, be, player, tool);

        Item subtractItem = null;
        if (subtractCount > 0) {
            if ((flags & HostCallCodec.DROP_LOOT_SUBTRACT_CLONE) != 0) {
                try {
                    ItemStack clone = state.getCloneItemStack(lvl, pos, true);
                    if (clone != null && !clone.isEmpty()) {
                        subtractItem = clone.getItem();
                    }
                } catch (RuntimeException ignored) {
                    subtractItem = null;
                }
            } else if (subtractItemHash != 0L) {
                subtractItem = ad.resolveItemByHash(subtractItemHash);
            }
        }
        long remSub = (subtractItem != null && subtractItem != Items.AIR)
            ? Integer.toUnsignedLong(subtractCount)
            : 0L;
        boolean toInv = (flags & HostCallCodec.DROP_LOOT_TO_PLAYER_INV) != 0 && player != null;
        boolean allowDrops = Boolean.TRUE.equals(lvl.getGameRules().get(GameRules.BLOCK_DROPS));
        if (allowDrops && drops != null) {
            for (ItemStack raw : drops) {
                if (raw == null || raw.isEmpty()) {
                    continue;
                }
                ItemStack stack = raw.copy();
                if (remSub > 0L && stack.getItem() == subtractItem) {
                    int take = (int) Math.min(remSub, stack.getCount());
                    stack.shrink(take);
                    remSub -= take;
                    if (stack.isEmpty()) {
                        continue;
                    }
                }
                if (toInv) {
                    player.getInventory().add(stack);
                }
                if (!stack.isEmpty()) {
                    Block.popResource(lvl, pos, stack);
                }
            }
        }
        if ((flags & HostCallCodec.DROP_LOOT_SPAWN_AFTER_BREAK) != 0) {
            boolean dropXp = (flags & HostCallCodec.DROP_LOOT_DROP_XP) != 0;
            state.spawnAfterBreak(lvl, pos, tool, dropXp, player);
        }
        return true;
    }

    private static ItemStack resolveToolStack(HostCoreRuntime rt, Player player, int toolSlot) {
        if (player == null || toolSlot == HostCallCodec.TOOL_SLOT_NONE) {
            return ItemStack.EMPTY;
        }
        Inventory inv = player.getInventory();
        int resolvedSlot;
        if (toolSlot == HostCallCodec.TOOL_SLOT_MAINHAND) {
            resolvedSlot = inv.getSelectedSlot();
        } else if (toolSlot == HostCallCodec.TOOL_SLOT_OFFHAND) {
            resolvedSlot = Inventory.SLOT_OFFHAND;
        } else {
            resolvedSlot = toolSlot;
        }
        if (rt != null && resolvedSlot >= 0) {
            Object snap = rt.lookupPreDamageSlotSnapshot(player.getId(), resolvedSlot);
            if (snap instanceof ItemStack snapStack) {
                return snapStack;
            }
        }
        if (toolSlot == HostCallCodec.TOOL_SLOT_MAINHAND) {
            return player.getMainHandItem();
        }
        if (toolSlot == HostCallCodec.TOOL_SLOT_OFFHAND) {
            return player.getOffhandItem();
        }
        if (toolSlot >= 0 && toolSlot < inv.getContainerSize()) {
            return inv.getItem(toolSlot);
        }
        return ItemStack.EMPTY;
    }

    // -----------------------------------------------------------------------
    // HOOK_LOOT_MODIFY (LootTable.getRandomItemsRaw)
    // -----------------------------------------------------------------------

    /**
     * Head-veto hook on {@code LootTable.getRandomItemsRaw(LootContext, Consumer)}.
     * Zero-tax when {@link HostAbi#HOOK_LOOT_MODIFY} is unsubscribed or during nested rolls.
     */
    public static boolean onLootTableGetRandomItemsRaw(
        LootTable table,
        LootContext ctx,
        Consumer<ItemStack> consumer
    ) {
        if (Boolean.TRUE.equals(IN_LOOT_MODIFY.get())) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || table == null || ctx == null || consumer == null) {
            return false;
        }
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_LOOT_MODIFY) == 0L || rt.isInHostCall()) {
            return false;
        }
        ServerLevel level = ctx.getLevel();
        if (level == null) {
            return false;
        }
        MinecraftServer srv = level.getServer();
        if (srv != null && !srv.isSameThread()) {
            return false;
        }
        IN_LOOT_MODIFY.set(Boolean.TRUE);
        try {
            ArrayList<ItemStack> collected = new ArrayList<>();
            table.getRandomItemsRaw(ctx, collected::add);

            LootTableIndex index = getLootTableIndex(srv);
            long tableHash = 0L;
            if (index != null) {
                Long th = index.hashByTable().get(table);
                if (th != null) {
                    tableHash = th.longValue();
                }
            }
            int flags = 0;
            long entityTypeHash = 0L;
            Entity thisEnt = ctx.getOptional(LootContextParams.THIS_ENTITY);
            if (thisEnt != null) {
                flags |= HostCallCodec.LOOT_FLAG_HAS_ENTITY;
                if (thisEnt.isOnFire()) {
                    flags |= HostCallCodec.LOOT_FLAG_ENTITY_ON_FIRE;
                }
                Identifier ek = BuiltInRegistries.ENTITY_TYPE.getKey(thisEnt.getType());
                if (ek != null) {
                    entityTypeHash = Xxh64.hash(ek.toString());
                }
            }
            Player lastPlayer = ctx.getOptional(LootContextParams.LAST_DAMAGE_PLAYER);
            Entity attacker = ctx.getOptional(LootContextParams.ATTACKING_ENTITY);
            if (lastPlayer != null || attacker instanceof Player) {
                flags |= HostCallCodec.LOOT_FLAG_KILLER_IS_PLAYER;
            }
            long blockHash = 0L;
            int blockStateId = 0;
            BlockState bs = ctx.getOptional(LootContextParams.BLOCK_STATE);
            if (bs != null) {
                flags |= HostCallCodec.LOOT_FLAG_HAS_BLOCK;
                blockStateId = Block.getId(bs);
                Identifier bk = BuiltInRegistries.BLOCK.getKey(bs.getBlock());
                if (bk != null) {
                    blockHash = Xxh64.hash(bk.toString());
                }
            }
            ItemInstance toolInst = ctx.getOptional(LootContextParams.TOOL);
            if (toolInst == null && attacker instanceof LivingEntity le) {
                ItemStack mh = le.getMainHandItem();
                if (!mh.isEmpty()) {
                    toolInst = mh;
                }
            }
            long toolHash = 0L;
            int fortune = 0;
            int looting = 0;
            int silk = 0;
            if (toolInst != null) {
                Item toolItem = toolInst.typeHolder().value();
                if (toolItem != null && toolItem != Items.AIR) {
                    flags |= HostCallCodec.LOOT_FLAG_HAS_TOOL;
                    Identifier tk = BuiltInRegistries.ITEM.getKey(toolItem);
                    if (tk != null) {
                        toolHash = Xxh64.hash(tk.toString());
                    }
                    Optional<Registry<Enchantment>> enchReg = level.registryAccess().lookup(Registries.ENCHANTMENT);
                    if (enchReg.isPresent()) {
                        fortune = enchLevel(enchReg.get(), Enchantments.FORTUNE, toolInst);
                        looting = enchLevel(enchReg.get(), Enchantments.LOOTING, toolInst);
                        silk = enchLevel(enchReg.get(), Enchantments.SILK_TOUCH, toolInst);
                        if (silk > 0) {
                            flags |= HostCallCodec.LOOT_FLAG_SILK_TOUCH;
                        }
                    }
                }
            }
            double ox = 0.0d, oy = 0.0d, oz = 0.0d;
            Vec3 origin = ctx.getOptional(LootContextParams.ORIGIN);
            if (origin != null) {
                flags |= HostCallCodec.LOOT_FLAG_HAS_ORIGIN;
                ox = origin.x;
                oy = origin.y;
                oz = origin.z;
            }
            int snapN = Math.min(collected.size(), HostCallCodec.LOOT_MAX_STACKS);
            ArrayList<LootStackEntry> snap = new ArrayList<>(snapN);
            for (int i = 0; i < snapN; i++) {
                ItemStack s = collected.get(i);
                if (s == null || s.isEmpty()) {
                    continue;
                }
                Identifier ik = BuiltInRegistries.ITEM.getKey(s.getItem());
                long ih = ik != null ? Xxh64.hash(ik.toString()) : 0L;
                int metaId = s.getComponentsPatch().isEmpty()
                    ? ComponentInternBridge.META_ID_EMPTY
                    : ad.internItemStackMeta(s);
                snap.add(new LootStackEntry(ih, s.getCount(), metaId));
            }
            LootContextHeader hdr = new LootContextHeader(
                tableHash, entityTypeHash, toolHash, blockHash, blockStateId, flags,
                fortune, looting, silk, Mc264Adapter.dimensionId(level), ctx.getLuck(), ox, oy, oz
            );
            long thisEid = thisEnt != null ? Mc264Adapter.liveEntityId(thisEnt.getId()) : 0L;
            long rawAtkEid = attacker != null ? Mc264Adapter.liveEntityId(attacker.getId()) : 0L;
            long lastPlayerEid = lastPlayer != null ? Mc264Adapter.liveEntityId(lastPlayer.getId()) : 0L;
            long atkEid = rawAtkEid != 0L ? rawAtkEid : lastPlayerEid;
            List<LootEditEntry> edits = rt.dispatchLootModify(hdr, snap, thisEid, atkEid, rawAtkEid, lastPlayerEid);
            if (!edits.isEmpty()) {
                applyLootEdits(ad, ctx, index, collected, edits);
            }
            for (int i = 0; i < collected.size(); i++) {
                ItemStack s = collected.get(i);
                if (s != null && !s.isEmpty()) {
                    consumer.accept(s);
                }
            }
            return true;
        } finally {
            IN_LOOT_MODIFY.set(Boolean.FALSE);
        }
    }

    private static int enchLevel(Registry<Enchantment> reg, ResourceKey<Enchantment> key, ItemInstance tool) {
        return reg.get(key).map(h -> EnchantmentHelper.getItemEnchantmentLevel(h, tool)).orElse(0);
    }

    /** Resolves a reloadable server {@link LootTable} by {@code xxh64("ns:path", 0)}, or {@code null}. */
    static LootTable resolveLootTableByHash(MinecraftServer srv, long tableHash) {
        if (srv == null || tableHash == 0L) return null;
        LootTableIndex idx = getLootTableIndex(srv);
        return idx != null ? idx.tableByHash().get(Long.valueOf(tableHash)) : null;
    }

    private static LootTableIndex getLootTableIndex(MinecraftServer srv) {
        if (srv == null) {
            return null;
        }
        ReloadableServerRegistries.Holder holder = srv.reloadableRegistries();
        if (holder == null) {
            return null;
        }
        LootTableIndex cur = cachedLootIndex;
        if (cur != null && cur.holderRef() == holder) {
            return cur;
        }
        IdentityHashMap<LootTable, Long> byTable = new IdentityHashMap<>();
        HashMap<Long, LootTable> byHash = new HashMap<>();
        Optional<? extends HolderLookup.RegistryLookup<LootTable>> lookup = holder.lookup().lookup(Registries.LOOT_TABLE);
        lookup.ifPresent(reg -> reg.listElements().forEach(ref -> {
            if (ref.isBound()) {
                LootTable lt = ref.value();
                long h = Xxh64.hash(ref.key().identifier().toString());
                byTable.put(lt, Long.valueOf(h));
                byHash.put(Long.valueOf(h), lt);
            }
        }));
        LootTableIndex built = new LootTableIndex(holder, byTable, byHash);
        cachedLootIndex = built;
        return built;
    }

    private static void applyLootEdits(
        Mc264Adapter ad,
        LootContext ctx,
        LootTableIndex index,
        ArrayList<ItemStack> stacks,
        List<LootEditEntry> edits
    ) {
        for (LootEditEntry e : edits) {
            if (e.flags() != 0) {
                continue;
            }
            switch (e.op()) {
                case HostCallCodec.LOOT_EDIT_ADD -> {
                    if (e.count() <= 0 || e.count() > 4096 || e.aHash() == 0L) {
                        continue;
                    }
                    Item item = ad.resolveItemByHash(e.aHash());
                    appendBuiltStacks(ad, stacks, item, e.aHash(), e.count(), e.metaId());
                }
                case HostCallCodec.LOOT_EDIT_ADD_TABLE -> {
                    if (index == null || e.aHash() == 0L) {
                        continue;
                    }
                    LootTable sub = index.tableByHash().get(Long.valueOf(e.aHash()));
                    if (sub != null) {
                        sub.getRandomItemsRaw(ctx, stacks::add);
                    }
                }
                case HostCallCodec.LOOT_EDIT_REPLACE -> {
                    Item from = ad.resolveItemByHash(e.aHash());
                    if (from == null || from == Items.AIR) {
                        continue;
                    }
                    Item to = e.bHash() != 0L ? ad.resolveItemByHash(e.bHash()) : null;
                    ArrayList<ItemStack> next = new ArrayList<>(stacks.size());
                    for (ItemStack s : stacks) {
                        if (s != null && !s.isEmpty() && s.getItem() == from) {
                            if (to != null && to != Items.AIR) {
                                int cnt = e.count() == 0 ? s.getCount() : Math.min(e.count(), 4096);
                                appendBuiltStacks(ad, next, to, e.bHash(), cnt, e.metaId());
                            }
                        } else if (s != null && !s.isEmpty()) {
                            next.add(s);
                        }
                    }
                    stacks.clear();
                    stacks.addAll(next);
                }
                case HostCallCodec.LOOT_EDIT_REMOVE -> {
                    Item target = ad.resolveItemByHash(e.aHash());
                    if (target == null || target == Items.AIR) {
                        continue;
                    }
                    boolean all = e.count() == 0;
                    long rem = Integer.toUnsignedLong(e.count());
                    for (int i = 0; i < stacks.size(); i++) {
                        ItemStack s = stacks.get(i);
                        if (s != null && !s.isEmpty() && s.getItem() == target && (all || rem > 0L)) {
                            if (all) {
                                stacks.set(i, ItemStack.EMPTY);
                            } else {
                                int take = (int) Math.min(rem, s.getCount());
                                ItemStack copy = s.copy();
                                copy.shrink(take);
                                stacks.set(i, copy);
                                rem -= take;
                            }
                        }
                    }
                }
                case HostCallCodec.LOOT_EDIT_CLEAR -> stacks.clear();
                default -> {}
            }
        }
    }

    private static void appendBuiltStacks(
        Mc264Adapter ad,
        ArrayList<ItemStack> dst,
        Item item,
        long itemHash,
        int totalCount,
        int metaId
    ) {
        if (item == null || item == Items.AIR || totalCount <= 0) {
            return;
        }
        int rem = totalCount;
        while (rem > 0) {
            ItemStack sample = ad.buildItemStack(item, itemHash, 1, metaId, "LOOT_MODIFY_META");
            if (sample == null || sample.isEmpty()) {
                return;
            }
            int max = Math.max(1, sample.getMaxStackSize());
            int take = Math.min(rem, max);
            sample.setCount(take);
            dst.add(sample);
            rem -= take;
        }
    }

    // -----------------------------------------------------------------------
    // Named MTAG v1 collection
    // -----------------------------------------------------------------------

    /** Canonical registry ID for {@link Registries#ENCHANTMENT} in {@code MTAG_FLAG_CUSTOM}. */
    static final String MTAG_REG_ENCHANTMENT = "minecraft:enchantment";
    /** Canonical registry ID for {@link Registries#STRUCTURE} in {@code MTAG_FLAG_CUSTOM}. */
    static final String MTAG_REG_STRUCTURE = "minecraft:worldgen/structure";

    /**
     * Returns {@code true} when {@code reg} has bound tags and contains at least one tag.
     * Returns {@code false} when {@code reg} is {@code null}, empty, or still unbound before
     * {@code PendingTags.apply()} (where {@code MappedRegistry.getTags()} throws
     * {@link IllegalStateException}).
     */
    static boolean hasBoundTags(Registry<?> reg) {
        if (reg == null) {
            return false;
        }
        try (java.util.stream.Stream<? extends HolderSet.Named<?>> stream = reg.getTags()) {
            return stream.findAny().isPresent();
        } catch (IllegalStateException unbound) {
            return false;
        }
    }

    /**
     * Collects bound tags of {@code reg} as {@code tagHash -> memberHashes}, recording names under
     * bare {@code tagHash}. Returns {@code null} if {@code reg}'s tags are not yet bound.
     */
    static <T> Map<Long, long[]> collectRegistryTags(Registry<T> reg, Map<Long, String> namesOut) {
        return collectRegistryTags(reg, namesOut, 0L);
    }

    /**
     * Collects bound tags of {@code reg} as {@code tagHash -> memberHashes}. When
     * {@code namesOut} is non-null, records each {@code "ns:path"} tag name under {@code tagHash}
     * (when {@code customRegistryHash == 0L}) or
     * {@link HostCoreRuntime#mtagCustomTagKey(long, long)} (when {@code customRegistryHash != 0L}).
     *
     * <p>Returns an empty map when {@code reg} is {@code null} or bound with zero tags, and returns
     * {@code null} (without modifying {@code namesOut}) when {@code reg}'s tags are not yet bound
     * before {@code PendingTags.apply()} so callers can defer publishing and retry later.
     */
    static <T> Map<Long, long[]> collectRegistryTags(
        Registry<T> reg,
        Map<Long, String> namesOut,
        long customRegistryHash
    ) {
        Map<Long, long[]> out = new HashMap<>();
        if (reg == null) {
            return out;
        }
        Map<Long, String> stagedNames = namesOut != null ? new HashMap<>() : null;
        Reference2LongOpenHashMap<Holder<T>> memberHashes = null;
        try (java.util.stream.Stream<HolderSet.Named<T>> stream = reg.getTags()) {
            java.util.Iterator<HolderSet.Named<T>> it = stream.iterator();
            while (it.hasNext()) {
                HolderSet.Named<T> named = it.next();
                if (named == null || !named.isBound()) {
                    continue;
                }
                String tagStr = named.key().location().toString();
                long tagHash = Xxh64.hash(tagStr);
                if (tagHash == 0L) {
                    continue;
                }
                int sz = named.size();
                if (sz > 0 && memberHashes == null) {
                    int initCap = Math.min(Math.max(reg.size(), 4), 256);
                    if (sz > initCap) {
                        initCap = Math.min(sz, 4096);
                    }
                    memberHashes = new Reference2LongOpenHashMap<>(initCap);
                }
                long[] members = new long[sz];
                int n = 0;
                for (int i = 0; i < sz; i++) {
                    Holder<T> h = named.get(i);
                    long cached = memberHashes.getLong(h);
                    if (cached != 0L) {
                        members[n++] = cached;
                        continue;
                    }
                    Optional<ResourceKey<T>> rk = h.unwrapKey();
                    long hash;
                    if (rk.isPresent()) {
                        hash = Xxh64.hash(rk.get().identifier().toString());
                    } else if (h.isBound()) {
                        Identifier key = reg.getKey(h.value());
                        if (key == null) {
                            continue;
                        }
                        hash = Xxh64.hash(key.toString());
                    } else {
                        continue;
                    }
                    members[n++] = hash;
                    if (hash != 0L) {
                        memberHashes.put(h, hash);
                    }
                }
                if (n < members.length) {
                    members = java.util.Arrays.copyOf(members, n);
                }
                out.put(Long.valueOf(tagHash), members);
                if (stagedNames != null) {
                    long nameKey = customRegistryHash != 0L
                        ? HostCoreRuntime.mtagCustomTagKey(customRegistryHash, tagHash)
                        : tagHash;
                    stagedNames.putIfAbsent(Long.valueOf(nameKey), tagStr);
                }
            }
        } catch (IllegalStateException unbound) {
            // MappedRegistry throws "Tags not bound" before PendingTags.apply() / bindTags().
            return null;
        }
        if (namesOut != null && stagedNames != null) {
            for (Map.Entry<Long, String> e : stagedNames.entrySet()) {
                namesOut.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /**
     * Collects dynamic {@code MTAG_FLAG_CUSTOM} registries ({@link Registries#ENCHANTMENT} and
     * {@link Registries#STRUCTURE}) present in {@code access}. Absent registries (such as
     * {@code Registries.STRUCTURE} on a remote client, which is not in
     * {@code RegistryDataLoader.SYNCHRONIZED_REGISTRIES}) are skipped cleanly. Returns {@code null}
     * if a present registry has unbound tags so the caller defers publishing and retries.
     */
    static Map<Long, Map<Long, long[]>> collectCustomRegistryTags(
        RegistryAccess access,
        Map<Long, String> tagNames
    ) {
        Map<Long, Map<Long, long[]>> custom = new HashMap<>();
        if (access == null) {
            return custom;
        }
        Registry<?> enchReg = access.lookup(Registries.ENCHANTMENT).orElse(null);
        if (enchReg != null) {
            Map<Long, long[]> enchantments = collectRegistryTags(enchReg, null);
            if (enchantments == null) {
                return null;
            }
            if (!enchantments.isEmpty()) {
                custom.put(Long.valueOf(Xxh64.hash(MTAG_REG_ENCHANTMENT)), enchantments);
            }
        }
        Registry<?> structReg = access.lookup(Registries.STRUCTURE).orElse(null);
        if (structReg != null) {
            long structRegHash = Xxh64.hash(MTAG_REG_STRUCTURE);
            Map<Long, long[]> structures = collectRegistryTags(structReg, tagNames, structRegHash);
            if (structures == null) {
                return null;
            }
            if (!structures.isEmpty()) {
                custom.put(Long.valueOf(structRegHash), structures);
            }
        }
        return custom;
    }

    // -----------------------------------------------------------------------
    // MBX1 v1 snapshot builder (block meta, plant facts, BlockItem map)
    // -----------------------------------------------------------------------

    private record ItemComponentsSnapshot(Registry<Item> registry, long generation, int size, boolean bound) {}

    private static volatile ItemComponentsSnapshot itemComponentsSnapshot;
    private static final AtomicLong ITEM_COMPONENTS_SCAN_COUNT = new AtomicLong();

    /** Invalidates the cached {@link #areItemComponentsBound()} result across registry resets or swaps. */
    static void invalidateItemComponentsBoundCache() {
        MarrowBridge.onHolderComponentsBound();
        itemComponentsSnapshot = null;
    }

    /** Returns the number of registry scans performed by {@link #areItemComponentsBound()}. */
    static long itemComponentsScanCount() {
        return ITEM_COMPONENTS_SCAN_COUNT.get();
    }

    static boolean areItemComponentsBound() {
        return areItemComponentsBound(BuiltInRegistries.ITEM, false);
    }

    static boolean areItemComponentsBound(Registry<Item> reg, boolean forceTracked) {
        try {
            if (reg == null) {
                return false;
            }
            int size = reg.size();
            if (size <= 0) {
                return false;
            }
            ItemComponentsSnapshot snap = itemComponentsSnapshot;
            long gen = MarrowBridge.holderComponentsGeneration();
            if (snap != null && snap.registry() == reg && snap.generation() == gen && snap.size() == size) {
                return snap.bound();
            }
            return scanAndCacheItemComponentsBound(reg, size, gen, forceTracked);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean scanAndCacheItemComponentsBound(
        Registry<Item> reg,
        int size,
        long genBefore,
        boolean forceTracked
    ) {
        ITEM_COMPONENTS_SCAN_COUNT.incrementAndGet();
        boolean tracked = forceTracked;
        boolean checkedTracked = forceTracked;
        boolean bound = false;
        for (int i = 0; i < size; i++) {
            Item item = reg.byId(i);
            if (item == null) {
                continue;
            }
            Holder.Reference<Item> ref = item.builtInRegistryHolder();
            if (ref == null) {
                continue;
            }
            if (!checkedTracked) {
                tracked = ref instanceof MarrowComponentBindTracked;
                checkedTracked = true;
            }
            if (ref.isBound() && ref.areComponentsBound()) {
                bound = true;
                break;
            }
        }
        if (tracked && MarrowBridge.holderComponentsGeneration() == genBefore && reg.size() == size) {
            itemComponentsSnapshot = new ItemComponentsSnapshot(reg, genBefore, size, bound);
        }
        return bound;
    }

    /** Per-build direct-mapped cache size for reusing identical {@link MbxStateEntry} tuples. */
    static final int MBX1_STATE_CACHE_SLOTS = 128;

    /**
     * Returns a cached {@link MbxStateEntry} when all four tuple fields match, or allocates and
     * stores a new entry in the caller-owned per-build {@code cache}.
     */
    static MbxStateEntry reuseMbxStateEntry(
        MbxStateEntry[] cache,
        int blockId,
        int lightEmission,
        int stateFlags,
        int fluidIndex1Based
    ) {
        int slot = ((lightEmission & 0x0F) << 3) | (stateFlags & 0x07);
        MbxStateEntry cached = cache[slot];
        if (cached != null
            && cached.blockId() == blockId
            && cached.lightEmission() == lightEmission
            && cached.stateFlags() == stateFlags
            && cached.fluidIndex1Based() == fluidIndex1Based) {
            return cached;
        }
        MbxStateEntry created = new MbxStateEntry(blockId, lightEmission, stateFlags, fluidIndex1Based);
        cache[slot] = created;
        return created;
    }

    private static long resolveDefaultCloneItemHash(Block b, ProbeLevelReader probe, long fallbackHash) {
        try {
            BlockState defState = b.defaultBlockState();
            ItemStack clone = Mc264CraftBlockOps.resolveStateCloneItem(b, defState);
            if (clone == null || clone.isEmpty()) {
                clone = defState.getCloneItemStack(probe, BlockPos.ZERO, false);
            }
            if (clone != null && !clone.isEmpty()) {
                return itemHashOrZero(clone.getItem());
            }
        } catch (Throwable ignored) {
            // Some blocks query a live BlockEntity or chunk; keep block.asItem().
        }
        return fallbackHash;
    }

    /**
     * Refreshes only each block's 8-byte {@code cloneItemHash} field inside a caller-owned copy of
     * a previously published unbound {@code MBX1} v1 snapshot after item components bind.
     *
     * <p>Returns {@code snapshot} on success, or {@code null} when any prerequisite fails (active
     * per-state clone overrides, invalid header, mismatched counts or total length, non-zero flags
     * or clone override count, or a null-block mismatch) so the caller falls back to a full
     * {@link #buildMbx1(RegistryAccess, boolean)}.
     */
    static byte[] refreshMbx1CloneItemsInPlace(byte[] snapshot, RegistryAccess access) {
        if (Mc264CraftBlockOps.hasAnyStateCloneItems() || !HostCallCodec.hasValidMbx1Header(snapshot)) {
            return null;
        }
        int stateCount = Block.BLOCK_STATE_REGISTRY.size();
        int blockCount = BuiltInRegistries.BLOCK.size();
        if (stateCount <= 0 || blockCount <= 0) {
            return null;
        }
        int sc = HostCallCodec.getLe32(snapshot, 8);
        int bc = HostCallCodec.getLe32(snapshot, 12);
        int fc = HostCallCodec.getLe32(snapshot, 16);
        int pc = HostCallCodec.getLe32(snapshot, 20);
        int ic = HostCallCodec.getLe32(snapshot, 24);
        int poolLen = HostCallCodec.getLe32(snapshot, 28);
        int flags = HostCallCodec.getLe32(snapshot, 32);
        int cc = HostCallCodec.getLe32(snapshot, 36);
        if (sc != stateCount || bc != blockCount || flags != 0 || cc != 0
            || fc < 0 || fc > HostCallCodec.MBX1_MAX_FLUIDS || pc < 0 || ic < 0 || poolLen < 0) {
            return null;
        }
        long expectedLen = (long) HostCallCodec.MBX1_HEADER_BYTES
            + (long) bc * 40L
            + (long) sc * 8L
            + (long) fc * 16L
            + (long) pc * 16L
            + (long) ic * 16L
            + (long) poolLen;
        if (expectedLen != (long) snapshot.length) {
            return null;
        }
        RegistryAccess effAccess = access != null
            ? access
            : RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        ProbeLevelReader probe = new ProbeLevelReader(effAccess);
        for (int bid = 0; bid < blockCount; bid++) {
            int p = HostCallCodec.MBX1_HEADER_BYTES + bid * 40;
            Block b = BuiltInRegistries.BLOCK.byId(bid);
            if (b == null) {
                if (HostCallCodec.getLe64(snapshot, p) != 0L) {
                    return null;
                }
                continue;
            }
            long blockItemHash = HostCallCodec.getLe64(snapshot, p + 8);
            long cloneItemHash = resolveDefaultCloneItemHash(b, probe, blockItemHash);
            if (cloneItemHash != HostCallCodec.getLe64(snapshot, p + 16)) {
                HostCallCodec.putLe64(snapshot, p + 16, cloneItemHash);
            }
        }
        if (Mc264CraftBlockOps.hasAnyStateCloneItems()
            || Block.BLOCK_STATE_REGISTRY.size() != stateCount
            || BuiltInRegistries.BLOCK.size() != blockCount) {
            return null;
        }
        return snapshot;
    }

    static byte[] buildMbx1(RegistryAccess access, boolean componentsBound) {
        int stateCount = Block.BLOCK_STATE_REGISTRY.size();
        int blockCount = BuiltInRegistries.BLOCK.size();
        if (stateCount <= 0 || blockCount <= 0) {
            return null;
        }
        RegistryAccess effAccess = access != null
            ? access
            : RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        ProbeLevelReader probe = new ProbeLevelReader(effAccess);

        ArrayList<MbxBlockEntry> blocks = new ArrayList<>(blockCount);
        IdentityHashMap<Block, Integer> blockIdMap = new IdentityHashMap<>(blockCount * 2);
        IdentityHashMap<CropBlock, IntegerProperty> cropAgeProps = new IdentityHashMap<>();
        for (int bid = 0; bid < blockCount; bid++) {
            Block b = BuiltInRegistries.BLOCK.byId(bid);
            if (b == null) {
                blocks.add(new MbxBlockEntry(0L, 0L, 0L, HostCallCodec.MBX1_HOST_SELF, "", 0));
                continue;
            }
            blockIdMap.put(b, Integer.valueOf(bid));
            Identifier bk = BuiltInRegistries.BLOCK.getKey(b);
            long blockHash = bk != null ? Xxh64.hash(bk.toString()) : 0L;
            Item asItem = b.asItem();
            long blockItemHash = itemHashOrZero(asItem);
            long cloneItemHash = componentsBound
                ? resolveDefaultCloneItemHash(b, probe, blockItemHash)
                : blockItemHash;
            int hostSid = HostCallCodec.MBX1_HOST_SELF;
            int metaFlags = 0;
            if (b instanceof InfestedBlock inf) {
                metaFlags |= HostCallCodec.BLOCK_META_INFESTED;
                Block host = inf.getHostBlock();
                if (host != null) {
                    hostSid = Block.getId(host.defaultBlockState());
                }
            }
            if (classifyPlantKind(b) != HostCallCodec.PLANT_NONE) {
                metaFlags |= HostCallCodec.BLOCK_META_PLANT;
            }
            if (b instanceof BonemealableBlock) {
                metaFlags |= HostCallCodec.BLOCK_META_BONEMEALABLE;
            }
            String clsName = b.getClass().getSimpleName();
            if (clsName.isEmpty()) {
                clsName = b.getClass().getName();
            }
            net.minecraft.world.level.material.MapColor mc = b.defaultMapColor();
            int mapColorId = mc != null ? (mc.id & 0x3F) : 0;
            blocks.add(new MbxBlockEntry(blockHash, blockItemHash, cloneItemHash, hostSid, clsName, metaFlags, mapColorId));
        }

        IdentityHashMap<Fluid, Integer> fluidIdxMap = new IdentityHashMap<>();
        ArrayList<MbxFluidEntry> fluids = new ArrayList<>();
        ArrayList<MbxStateEntry> states = new ArrayList<>(stateCount);
        MbxStateEntry[] stateCache = new MbxStateEntry[MBX1_STATE_CACHE_SLOTS];
        ArrayList<MbxPlantEntry> plants = new ArrayList<>(256);
        ArrayList<HostCallCodec.MbxCloneOverride> cloneOverrides =
            (componentsBound && Mc264CraftBlockOps.hasAnyStateCloneItems()) ? new ArrayList<>() : null;

        for (int sid = 0; sid < stateCount; sid++) {
            BlockState st = Block.BLOCK_STATE_REGISTRY.byId(sid);
            if (st == null) {
                states.add(null);
                continue;
            }
            Block b = st.getBlock();
            Integer bidObj = blockIdMap.get(b);
            int bid = bidObj != null ? bidObj.intValue() : BuiltInRegistries.BLOCK.getId(b);
            if (bid < 0 || bid >= blockCount) {
                states.add(null);
                continue;
            }
            int sfl = HostCallCodec.MBX1_STATE_KNOWN;
            int fidx = 0;
            FluidState fs = st.getFluidState();
            if (fs != null && !fs.isEmpty()) {
                sfl |= HostCallCodec.MBX1_STATE_HAS_FLUID;
                if (fs.isSource()) {
                    sfl |= HostCallCodec.MBX1_STATE_FLUID_SOURCE;
                }
                Fluid fl = fs.getType();
                if (fl != null && fl != Fluids.EMPTY) {
                    Integer existing = fluidIdxMap.get(fl);
                    if (existing == null && fluids.size() < HostCallCodec.MBX1_MAX_FLUIDS) {
                        Identifier fk = BuiltInRegistries.FLUID.getKey(fl);
                        long fh = fk != null ? Xxh64.hash(fk.toString()) : 0L;
                        long bh = 0L;
                        try {
                            ResourceKey<Item> bucketKey = fl.getBucket();
                            if (bucketKey != null && !bucketKey.identifier().equals(Identifier.withDefaultNamespace("air"))) {
                                bh = Xxh64.hash(bucketKey.identifier().toString());
                            }
                        } catch (RuntimeException ignored) {
                            bh = 0L;
                        }
                        fluids.add(new MbxFluidEntry(fh, bh));
                        existing = Integer.valueOf(fluids.size());
                        fluidIdxMap.put(fl, existing);
                    }
                    if (existing != null) {
                        fidx = existing.intValue();
                    }
                }
            }
            int light = Math.clamp(st.getLightEmission(), 0, 15);
            states.add(reuseMbxStateEntry(stateCache, bid, light, sfl, fidx));

            MbxPlantEntry pe = buildPlantEntry(sid, st, b, cropAgeProps);
            if (pe != null) {
                plants.add(pe);
            }
            if (cloneOverrides != null && Mc264CraftBlockOps.hasStateCloneItems(b)) {
                MbxBlockEntry be = blocks.get(bid);
                long sh = be.blockItemHash();
                try {
                    ItemStack sc = Mc264CraftBlockOps.resolveStateCloneItem(b, st);
                    if (sc == null || sc.isEmpty()) {
                        sc = st.getCloneItemStack(probe, BlockPos.ZERO, false);
                    }
                    if (sc != null && !sc.isEmpty()) {
                        sh = itemHashOrZero(sc.getItem());
                    }
                } catch (Throwable ignored) {
                    // Some base blocks query a live BlockEntity or chunk; keep block.asItem().
                }
                if (sh != be.cloneItemHash()) {
                    cloneOverrides.add(new HostCallCodec.MbxCloneOverride(sid, sh));
                }
            }
        }

        ArrayList<MbxItemMapEntry> itemMap = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (item instanceof BlockItem bi) {
                Block b = bi.getBlock();
                if (b == null) {
                    continue;
                }
                long ih = itemHashOrZero(item);
                int dsid = Block.getId(b.defaultBlockState());
                if (ih != 0L && dsid >= 0 && dsid < stateCount) {
                    itemMap.add(new MbxItemMapEntry(ih, dsid));
                }
            }
        }
        return HostCallCodec.encodeMbx1(blocks, states, fluids, plants, itemMap,
            cloneOverrides != null ? cloneOverrides : List.of());
    }

    private static int classifyPlantKind(Block b) {
        if (b instanceof CropBlock || Mc264CraftBlockOps.isMarrowCrop(b)) return HostCallCodec.PLANT_CROP;
        if (b instanceof CocoaBlock) return HostCallCodec.PLANT_COCOA;
        if (b instanceof NetherWartBlock) return HostCallCodec.PLANT_NETHER_WART;
        if (b instanceof SugarCaneBlock) return HostCallCodec.PLANT_SUGAR_CANE;
        if (b instanceof CactusBlock) return HostCallCodec.PLANT_CACTUS;
        if (b instanceof SweetBerryBushBlock) return HostCallCodec.PLANT_BERRY_BUSH;
        if (b instanceof PitcherCropBlock || b instanceof StemBlock) return HostCallCodec.PLANT_OTHER_AGED;
        return HostCallCodec.PLANT_NONE;
    }

    private static MbxPlantEntry buildPlantEntry(
        int sid,
        BlockState st,
        Block b,
        IdentityHashMap<CropBlock, IntegerProperty> cropAgeProps
    ) {
        int kind = classifyPlantKind(b);
        if (kind == HostCallCodec.PLANT_NONE) {
            return null;
        }
        boolean bonemeal = b instanceof BonemealableBlock;
        int age = 0;
        int maxAge = 0;
        boolean mature = false;
        int replantSid = 0;
        try {
            if (b instanceof CropBlock crop) {
                age = crop.getAge(st);
                maxAge = crop.getMaxAge();
                mature = crop.isMaxAge(st);
                IntegerProperty ageProp = findCropAgeProperty(crop, st, cropAgeProps);
                if (ageProp != null && st.hasProperty(ageProp)) {
                    int minVal = ageProp.getPossibleValues().getFirst().intValue();
                    replantSid = Block.getId(st.setValue(ageProp, Integer.valueOf(minVal)));
                } else {
                    BlockState s0 = crop.getStateForAge(0);
                    if (s0 != null && s0.getBlock() == crop) {
                        replantSid = Block.getId(s0);
                    }
                }
            } else if (Mc264CraftBlockOps.isMarrowCrop(b)) {
                IntegerProperty ageProp = Mc264CraftBlockOps.findAgeProperty(st);
                if (ageProp != null) {
                    age = st.getValue(ageProp).intValue();
                    int minVal = ageProp.getPossibleValues().getFirst().intValue();
                    maxAge = ageProp.getPossibleValues().getLast().intValue();
                    mature = age >= maxAge;
                    replantSid = Block.getId(st.setValue(ageProp, Integer.valueOf(minVal)));
                } else {
                    age = 0;
                    maxAge = 0;
                    mature = true;
                    replantSid = sid;
                }
            } else if (b instanceof CocoaBlock) {
                age = st.getValue(CocoaBlock.AGE);
                maxAge = CocoaBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(CocoaBlock.AGE, 0));
            } else if (b instanceof NetherWartBlock) {
                age = st.getValue(NetherWartBlock.AGE);
                maxAge = NetherWartBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(NetherWartBlock.AGE, 0));
            } else if (b instanceof SugarCaneBlock) {
                age = st.getValue(SugarCaneBlock.AGE);
                maxAge = 15;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(SugarCaneBlock.AGE, 0));
            } else if (b instanceof CactusBlock) {
                age = st.getValue(CactusBlock.AGE);
                maxAge = CactusBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(CactusBlock.AGE, 0));
            } else if (b instanceof SweetBerryBushBlock) {
                age = st.getValue(SweetBerryBushBlock.AGE);
                maxAge = SweetBerryBushBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(SweetBerryBushBlock.AGE, 1));
            } else if (b instanceof PitcherCropBlock) {
                age = st.getValue(PitcherCropBlock.AGE);
                maxAge = PitcherCropBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(PitcherCropBlock.AGE, 0));
            } else if (b instanceof StemBlock) {
                age = st.getValue(StemBlock.AGE);
                maxAge = StemBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(StemBlock.AGE, 0));
            }
        } catch (RuntimeException ex) {
            return null;
        }
        int flags = (mature ? HostCallCodec.MBX1_PLANT_MATURE : 0)
            | (bonemeal ? HostCallCodec.MBX1_PLANT_BONEMEALABLE : 0);
        return new MbxPlantEntry(sid, replantSid, age, maxAge, kind, flags);
    }

    /** Zero-reflection detection of a {@link CropBlock}'s age property (including renamed properties). */
    private static IntegerProperty findCropAgeProperty(
        CropBlock crop,
        BlockState sample,
        IdentityHashMap<CropBlock, IntegerProperty> cache
    ) {
        if (cache.containsKey(crop)) {
            return cache.get(crop);
        }
        IntegerProperty found = null;
        try {
            BlockState s0 = crop.getStateForAge(0);
            BlockState s1 = crop.getStateForAge(1);
            if (s0 != null && s1 != null && s0.getBlock() == crop && s1.getBlock() == crop) {
                for (Property<?> p : s0.getProperties()) {
                    if (p instanceof IntegerProperty ip && !s0.getValue(ip).equals(s1.getValue(ip))) {
                        found = ip;
                        break;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            found = null;
        }
        if (found == null) {
            for (Property<?> p : sample.getProperties()) {
                if (p instanceof IntegerProperty ip && "age".equals(ip.getName())) {
                    found = ip;
                    break;
                }
            }
        }
        cache.put(crop, found);
        return found;
    }

    private static long itemHashOrZero(Item item) {
        if (item == null || item == Items.AIR) {
            return 0L;
        }
        Identifier k = BuiltInRegistries.ITEM.getKey(item);
        return k != null ? Xxh64.hash(k.toString()) : 0L;
    }

    // -----------------------------------------------------------------------
    // Synchronous FFM host_call dispatcher (Blood -> Java)
    // -----------------------------------------------------------------------

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (ad == null) {
            return HostCallCodec.HC_ERR_UNBOUND;
        }
        return switch (op) {
            case HostCallCodec.HC_BLOCK_PLACEMENT_STATE -> hcBlockPlacementState(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_PLACEMENT_STATE_EX -> hcBlockPlacementStateEx(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_PLACE_BLOCK_AS -> hcPlaceBlockAs(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_TOOL_CHECK -> hcBlockToolCheck(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_DESTROY_INFO -> hcBlockDestroyInfo(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_CLIENT_CLIP -> hcClientClip(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_PROPERTIES -> hcBlockProperties(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_CLIENT_PICK_INFO -> hcClientPickInfo(ad, inLen, out, outCap);
            case HostCallCodec.HC_CLIENT_BLOCK_RENDER_STACK -> hcClientBlockRenderStack(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_FEATURE_GET_BLOCK -> Mc264CustomFeatures.hcFeatureGetBlock(in, inLen, out, outCap);
            case HostCallCodec.HC_FEATURE_SET_BLOCK -> Mc264CustomFeatures.hcFeatureSetBlock(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_PLACE_FEATURE -> Mc264CustomFeatures.hcPlaceFeature(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_PLAYER_MENU_DATA -> Mc264ServerMenu.hcPlayerMenuData(ad, in, inLen, out, outCap);
            default -> Mc264PortBeOps.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private static int hcBlockPlacementState(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 48) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        int playerId = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        int face = in[20] & 0xFF;
        float hx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 24));
        float hy = Float.intBitsToFloat(HostCallCodec.getLe32(in, 28));
        float hz = Float.intBitsToFloat(HostCallCodec.getLe32(in, 32));
        long itemHash = HostCallCodec.getLe64(in, 40);
        HostCallCodec.putLe32(out, 0, 0);
        HostCallCodec.putLe32(out, 4, 0);
        if (face > 5 || itemHash == 0L || !Float.isFinite(hx) || !Float.isFinite(hy) || !Float.isFinite(hz)) {
            return 8;
        }
        Level level = resolveLevelForCurrentThread(ad, dim);
        if (level == null) {
            return 8;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)) {
            return 8;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (!(item instanceof BlockItem)) {
            return 8;
        }
        Player player = resolvePlayerForLevel(level, playerId);
        BlockState placed = evaluatePlacementState(
            level, player, item, pos, face, hx, hy, hz, HostCallCodec.PLACEMENT_FLAG_NONE);
        if (placed == null) {
            return 8;
        }
        HostCallCodec.putLe32(out, 0, 1);
        HostCallCodec.putLe32(out, 4, Block.getId(placed));
        return 8;
    }

    /**
     * Common (server and client), read-only handler for
     * {@link HostCallCodec#HC_BLOCK_PLACEMENT_STATE_EX} ({@code WorldRead.block_placement_state_ex}).
     * With {@code flags == 0}, behaves identically to {@link #hcBlockPlacementState}. With
     * {@link HostCallCodec#PLACEMENT_IGNORE_CELL}, evaluates {@code Block.getStateForPlacement} at
     * the exact target {@code (x, y, z)} without {@code canPlace}, {@code canBeReplaced}, outer
     * {@code canSurvive}, or {@code isUnobstructed}, and refuses unloaded neighbor chunks within
     * 2 blocks so no chunk is ever loaded. Zero reflection, zero world mutation, zero hooks fired.
     */
    static int hcBlockPlacementStateEx(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.BLOCK_PLACEMENT_EX_REQ_WIRE_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < HostCallCodec.BLOCK_PLACEMENT_EX_HC_RESP_BYTES
            || out.length < HostCallCodec.BLOCK_PLACEMENT_EX_HC_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if ((in[21] & ~1) != 0 || in[22] != 0 || in[23] != 0 || HostCallCodec.getLe32(in, 36) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int face = in[20] & 0xFF;
        float hx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 24));
        float hy = Float.intBitsToFloat(HostCallCodec.getLe32(in, 28));
        float hz = Float.intBitsToFloat(HostCallCodec.getLe32(in, 32));
        int flags = HostCallCodec.getLe32(in, 48);
        if (face > 5 || !Float.isFinite(hx) || !Float.isFinite(hy) || !Float.isFinite(hz)
            || (flags & ~HostCallCodec.PLACEMENT_FLAGS_MASK) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad == null) {
            return HostCallCodec.HC_ERR_UNBOUND;
        }
        HostCallCodec.putLe32(out, 0, 0);
        HostCallCodec.putLe32(out, 4, 0);
        long itemHash = HostCallCodec.getLe64(in, 40);
        if (itemHash == 0L) {
            return HostCallCodec.BLOCK_PLACEMENT_EX_HC_RESP_BYTES;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        Level level = resolveLevelForCurrentThread(ad, dim);
        if (level == null) {
            return HostCallCodec.BLOCK_PLACEMENT_EX_HC_RESP_BYTES;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)) {
            return HostCallCodec.BLOCK_PLACEMENT_EX_HC_RESP_BYTES;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (!(item instanceof BlockItem)) {
            return HostCallCodec.BLOCK_PLACEMENT_EX_HC_RESP_BYTES;
        }
        Player player = resolvePlayerForLevel(level, playerId);
        BlockState placed = evaluatePlacementState(level, player, item, pos, face, hx, hy, hz, flags);
        if (placed == null) {
            return HostCallCodec.BLOCK_PLACEMENT_EX_HC_RESP_BYTES;
        }
        HostCallCodec.putLe32(out, 0, 1);
        HostCallCodec.putLe32(out, 4, Block.getId(placed));
        return HostCallCodec.BLOCK_PLACEMENT_EX_HC_RESP_BYTES;
    }

    /**
     * Evaluates the {@link BlockState} produced by {@code item} at {@code pos} without placing
     * anything, firing hooks, or loading chunks. Returns {@code null} when rejected or unavailable.
     */
    static BlockState evaluatePlacementState(
        Level level,
        Player player,
        Item item,
        BlockPos pos,
        int face,
        float hx,
        float hy,
        float hz,
        int flags
    ) {
        if (level == null || pos == null || !(item instanceof BlockItem bi)) {
            return null;
        }
        if (face < 0 || face > 5 || !Float.isFinite(hx) || !Float.isFinite(hy) || !Float.isFinite(hz)
            || (flags & ~HostCallCodec.PLACEMENT_FLAGS_MASK) != 0) {
            return null;
        }
        if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)) {
            return null;
        }
        Direction dir = Direction.from3DDataValue(face);
        ItemStack stack = new ItemStack(item);
        Vec3 loc = new Vec3(pos.getX() + clamp01(hx), pos.getY() + clamp01(hy), pos.getZ() + clamp01(hz));
        BlockHitResult hit = new BlockHitResult(loc, dir, pos, false);
        if ((flags & HostCallCodec.PLACEMENT_IGNORE_CELL) != 0) {
            if (!arePlacementChunksLoaded(level, pos)) {
                return null;
            }
            BlockPlaceContext ctx = new IgnoreCellBlockPlaceContext(level, player, InteractionHand.MAIN_HAND, stack, hit);
            return computePlacementStateIgnoreCell(bi, ctx, level, pos, dir, loc);
        }
        BlockPlaceContext ctx = new TargetBlockPlaceContext(level, player, InteractionHand.MAIN_HAND, stack, hit);
        if (!ctx.canPlace()) {
            return null;
        }
        BlockState existing = level.getBlockState(pos);
        if (!existing.canBeReplaced(ctx)) {
            return null;
        }
        BlockState placed = computePlacementState(bi, ctx, level, pos);
        if (placed == null || !placed.canSurvive(level, pos)) {
            return null;
        }
        CollisionContext cc = player != null ? CollisionContext.of(player) : CollisionContext.empty();
        if (!level.isUnobstructed(placed, pos, cc)) {
            return null;
        }
        return placed;
    }

    /**
     * Checks that every chunk overlapping {@code [x-2..x+2] x [z-2..z+2]} is already loaded so
     * neighbor-inspecting {@code getStateForPlacement} overrides (stairs, fences, walls, doors,
     * beds, scaffolding, and 2-step {@code hasNeighborSignal} probes) cannot trigger chunk loads.
     */
    @SuppressWarnings("deprecation")
    private static boolean arePlacementChunksLoaded(Level level, BlockPos pos) {
        int minCx = (pos.getX() - 2) >> 4;
        int maxCx = (pos.getX() + 2) >> 4;
        int minCz = (pos.getZ() - 2) >> 4;
        int maxCz = (pos.getZ() + 2) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!level.hasChunk(cx, cz)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Block findWallBlock(BlockItem bi) {
        IdentityHashMap<Block, Item> map = new IdentityHashMap<>(2);
        bi.registerBlocks(map, bi);
        for (Block candidate : map.keySet()) {
            if (candidate != bi.getBlock()) {
                return candidate;
            }
        }
        return null;
    }

    private static BlockState computePlacementStateIgnoreCell(
        BlockItem bi,
        BlockPlaceContext ctx,
        Level level,
        BlockPos pos,
        Direction dir,
        Vec3 loc
    ) {
        Block block = bi.getBlock();
        if (block instanceof net.minecraft.world.level.block.SlabBlock && level.getBlockState(pos).is(block)) {
            // SlabBlock.getStateForPlacement assumes canBeReplaced already approved a merge and
            // unconditionally returns DOUBLE when the target cell holds the same slab. Ignore the
            // occupying slab and pick TOP/BOTTOM using vanilla's exact face and hit-Y rule.
            boolean waterlogged = level.getFluidState(pos)
                .isSourceOfType(net.minecraft.world.level.material.Fluids.WATER);
            net.minecraft.world.level.block.state.properties.SlabType type =
                (dir == Direction.DOWN || (dir != Direction.UP && loc.y - pos.getY() > 0.5))
                    ? net.minecraft.world.level.block.state.properties.SlabType.TOP
                    : net.minecraft.world.level.block.state.properties.SlabType.BOTTOM;
            return block.defaultBlockState()
                .setValue(net.minecraft.world.level.block.SlabBlock.TYPE, type)
                .setValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED, waterlogged);
        }
        if (bi instanceof StandingAndWallBlockItem) {
            Block wall = findWallBlock(bi);
            if (wall != null) {
                if (dir.getAxis().isHorizontal()) {
                    BlockState wallState = wall.getStateForPlacement(ctx);
                    return wallState != null ? wallState : block.getStateForPlacement(ctx);
                }
                BlockState standState = block.getStateForPlacement(ctx);
                return standState != null ? standState : wall.getStateForPlacement(ctx);
            }
        }
        return block.getStateForPlacement(ctx);
    }
    private static BlockState computePlacementState(BlockItem bi, BlockPlaceContext ctx, Level level, BlockPos pos) {
        BlockPlaceContext updated = bi.updatePlacementContext(ctx);
        if (updated == null) {
            return null;
        }
        if (bi instanceof StandingAndWallBlockItem) {
            IdentityHashMap<Block, Item> map = new IdentityHashMap<>(2);
            bi.registerBlocks(map, bi);
            Block wall = null;
            for (Block candidate : map.keySet()) {
                if (candidate != bi.getBlock()) {
                    wall = candidate;
                    break;
                }
            }
            if (wall != null) {
                BlockState wallState = wall.getStateForPlacement(updated);
                BlockState standState = bi.getBlock().getStateForPlacement(updated);
                for (Direction d : updated.getNearestLookingDirections()) {
                    if (d == Direction.UP) {
                        continue;
                    }
                    BlockState cand = d == Direction.DOWN ? standState : wallState;
                    if (cand != null && cand.canSurvive(level, pos)) {
                        return cand;
                    }
                }
                if (standState != null && standState.canSurvive(level, pos)) {
                    return standState;
                }
                return wallState;
            }
        }
        return bi.getBlock().getStateForPlacement(updated);
    }

    /**
     * Vanilla's Adventure mode rule from {@code ItemStack.useOn}: a player who may not build can still place an item whose
     * {@code minecraft:can_place_on} matches the block it goes against. The caller does not say which block that was, so any
     * of the six neighbors of {@code pos} counts.
     */
    static boolean mayPlaceInAdventure(LevelReader level, BlockPos pos, Item item, ItemStack... hands) {
        if (item == null || item == Items.AIR) {
            return false;
        }
        for (ItemStack held : hands) {
            if (!held.is(item)) {
                continue;
            }
            for (Direction dir : Direction.values()) {
                if (held.canPlaceOnBlockInAdventureMode(new BlockInWorld(level, pos.relative(dir), false))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int hcPlaceBlockAs(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 32) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        int stateId = HostCallCodec.getLe32(in, 20);
        long itemHash = HostCallCodec.getLe64(in, 24);
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null || stateId == 0) {
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos) || !sl.getWorldBorder().isWithinBounds(pos) || !sl.isLoaded(pos)) {
            return 1;
        }
        ServerPlayer sp = null;
        if (playerId != 0) {
            sp = findServerPlayer(srv, playerId);
            if (sp == null || !sp.mayInteract(sl, pos)) {
                return 1;
            }
        }
        Item item = itemHash != 0L ? ad.resolveItemByHash(itemHash) : null;
        if (sp != null && !sp.mayBuild()
            && (sp.isSpectator() || !mayPlaceInAdventure(sl, pos, item, sp.getMainHandItem(), sp.getOffhandItem()))) {
            return 1;
        }
        BlockState state = ad.resolveBlockState(stateId, "place_block_as");
        if (state == null || state.isAir() || !state.canSurvive(sl, pos)) {
            return 1;
        }
        if (!sl.setBlock(pos, state, Block.UPDATE_ALL)) {
            return 1;
        }
        ItemStack stack = (item != null && item != Items.AIR) ? new ItemStack(item) : ItemStack.EMPTY;
        state.getBlock().setPlacedBy(sl, pos, state, sp, stack);
        if (sp != null && item != null && item != Items.AIR) {
            sp.awardStat(Stats.ITEM_USED.get(item));
        }
        out[0] = 1;
        return 1;
    }

    private static int hcBlockToolCheck(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 12) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        int playerId = HostCallCodec.getLe32(in, 0);
        int slot = HostCallCodec.getLe32(in, 4);
        int stateId = HostCallCodec.getLe32(in, 8);
        HostCallCodec.putLe32(out, 0, 0);
        BlockState state = ad.resolveBlockState(stateId, "block_tool_check");
        if (state == null) {
            return 4;
        }
        Player player = null;
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            player = findServerPlayer(srv, playerId);
        } else {
            ClientLookup cl = clientLookup;
            if (cl != null && cl.isClientThread()) {
                Player lp = cl.localPlayer();
                if (lp != null && (playerId == 0 || lp.getId() == playerId)) {
                    player = lp;
                }
            }
        }
        if (player == null) {
            return 4;
        }
        ItemStack stack;
        if (slot == HostCallCodec.TOOL_SLOT_MAINHAND) {
            stack = player.getMainHandItem();
        } else if (slot >= 0 && slot < player.getInventory().getContainerSize()) {
            stack = player.getInventory().getItem(slot);
        } else {
            return 4;
        }
        HostCallCodec.putLe32(out, 0, computeToolCheckMask(stack, state));
        return 4;
    }

    /**
     * Read-only handler for {@link HostCallCodec#HC_BLOCK_DESTROY_INFO}
     * ({@code WorldRead.block_destroy_info}). Evaluates vanilla
     * {@code Player.blockActionRestricted(level, pos, gameType)} and
     * {@code BlockState.getDestroyProgress(player, level, pos)} for a loaded block in the
     * player's own level without loading chunks, exposing NBT, or mutating world state.
     *
     * <p>On the server thread, resolves an explicit non-zero {@link ServerPlayer} entity ID and
     * refuses stopping/stopped servers. On the client thread (non-dedicated hosts only), accepts
     * {@code 0} ({@code LOCAL_PLAYER_ID}) or the local player's entity ID and reads
     * {@code MultiPlayerGameMode.getPlayerMode()} through {@link ClientLookup}.
     */
    static int hcBlockDestroyInfo(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.BLOCK_DESTROY_INFO_REQ_WIRE_BYTES
            || in.length < HostCallCodec.BLOCK_DESTROY_INFO_REQ_WIRE_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null) {
            return HostCallCodec.HC_ERR_UNBOUND;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);

        MinecraftServer srv = ad.server();
        Player player;
        Level level;
        GameType gameType;
        if (srv != null && srv.isSameThread()) {
            if (ad.isServerStoppingOrStopped() || playerId == 0 || srv.getPlayerList() == null) {
                out[0] = 0;
                return 1;
            }
            ServerPlayer sp = findServerPlayer(srv, playerId);
            if (sp == null || sp.isRemoved()) {
                out[0] = 0;
                return 1;
            }
            level = ad.levelForDim(dim);
            gameType = sp.gameMode != null ? sp.gameMode.getGameModeForPlayer() : null;
            player = sp;
        } else {
            HostCoreRuntime rt = ad.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            ClientLookup cl = clientLookup;
            if (cl == null || !cl.isClientThread()) {
                out[0] = 0;
                return 1;
            }
            Player lp = cl.localPlayer();
            if (lp == null || lp.isRemoved() || (playerId != 0 && lp.getId() != playerId)) {
                out[0] = 0;
                return 1;
            }
            level = cl.levelForDim(dim);
            gameType = cl.localPlayerGameMode();
            player = lp;
        }
        return encodeBlockDestroyInfo(player, level, gameType, new BlockPos(x, y, z), out, outCap);
    }

    /**
     * Evaluates and encodes {@link HostCallCodec#HC_BLOCK_DESTROY_INFO} for an already-resolved
     * {@code player}, {@code level}, {@code gameType}, and {@code pos} without loading chunks.
     * Returns {@code 1} with {@code out[0] == 0} when any precondition fails (missing/removed
     * player, null level or game type, mismatched {@code player.level() != level}, out-of-bounds
     * position, or unloaded/empty chunk).
     */
    static int encodeBlockDestroyInfo(
        Player player, Level level, GameType gameType, BlockPos pos, byte[] out, int outCap
    ) {
        if (out == null || outCap < HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (player == null || player.isRemoved() || level == null || gameType == null || pos == null
            || player.level() != level || !level.isInWorldBounds(pos)) {
            out[0] = 0;
            return 1;
        }
        net.minecraft.world.level.chunk.ChunkSource cs = level.getChunkSource();
        if (cs == null) {
            out[0] = 0;
            return 1;
        }
        LevelChunk chunk = cs.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        BlockState state = chunk.getBlockState(pos);
        if (state == null) {
            out[0] = 0;
            return 1;
        }
        // Player.blockActionRestricted constructs BlockInWorld(level, pos, false) and only checks
        // the already-verified loaded chunk above; it never force-loads chunks.
        boolean restricted = player.blockActionRestricted(level, pos, gameType);
        float rawProgress = state.getDestroyProgress(player, level, pos);
        return HostCallCodec.encodeBlockDestroyInfo(out, 0, outCap, Block.getId(state), rawProgress, restricted);
    }

    /** Hard upper bound on DDA cells visited by {@link #encodeClientClip} (64 * sqrt(3) is ~111). */
    private static final int CLIENT_CLIP_MAX_STEPS = 256;

    /**
     * Client-only, read-only handler for {@link HostCallCodec#HC_CLIENT_CLIP}
     * ({@code WorldRead.client_clip}). Clips a ray against the active {@code ClientLevel} using
     * {@code CollisionContext.of(cameraEntity)} and actual {@code FluidState.getShape} geometry,
     * restricted to loaded client chunks with zero chunk loads, zero reflection, and zero server data.
     */
    static int hcClientClip(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.CLIENT_CLIP_REQ_WIRE_BYTES
            || in.length < HostCallCodec.CLIENT_CLIP_REQ_WIRE_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < HostCallCodec.CLIENT_CLIP_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int blockMode = in[52] & 0xFF;
        int fluidMode = in[53] & 0xFF;
        if (!HostCallCodec.isValidClientClipModes(blockMode, fluidMode)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (ad == null) {
            return HostCallCodec.HC_ERR_UNBOUND;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer()) {
            out[0] = 0;
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        ClientLookup cl = clientLookup;
        if (cl == null || !cl.isClientThread()) {
            out[0] = 0;
            return 1;
        }
        double ox = Double.longBitsToDouble(HostCallCodec.getLe64(in, 0));
        double oy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 8));
        double oz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 16));
        double dx = Double.longBitsToDouble(HostCallCodec.getLe64(in, 24));
        double dy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 32));
        double dz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 40));
        float maxDist = Float.intBitsToFloat(HostCallCodec.getLe32(in, 48));
        return encodeClientClip(
            cl.clientLevel(), cl.cameraEntity(),
            ox, oy, oz, dx, dy, dz, maxDist, blockMode, fluidMode,
            out, outCap
        );
    }

    /**
     * Evaluates and encodes {@link HostCallCodec#HC_CLIENT_CLIP} for an already-resolved client
     * {@code level} and {@code camera} entity without loading chunks.
     *
     * <p>Returns {@code 1} with {@code out[0] == 0} (unavailable) when {@code level} is null or
     * not client-side, {@code camera} is null, removed, or in another level, ray inputs are
     * non-finite/zero-direction/non-positive/outside world bounds, the start chunk is unloaded or
     * empty, or the ray enters an unloaded or empty chunk before hitting a shape. Returns a
     * 43-byte present response for both a hit and a clean miss.
     */
    static int encodeClientClip(
        Level level,
        Entity camera,
        double ox, double oy, double oz,
        double dx, double dy, double dz,
        float maxDist,
        int blockMode,
        int fluidMode,
        byte[] out,
        int outCap
    ) {
        if (out == null || outCap < HostCallCodec.CLIENT_CLIP_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (!HostCallCodec.isValidClientClipModes(blockMode, fluidMode)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (level == null || !level.isClientSide()
            || camera == null || camera.isRemoved() || camera.level() != level) {
            out[0] = 0;
            return 1;
        }
        if (!HostCallCodec.isValidClientClipRay(ox, oy, oz, dx, dy, dz, maxDist)) {
            out[0] = 0;
            return 1;
        }
        // Scale by the largest component so extreme finite vectors neither overflow nor underflow.
        double maxAbs = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
        if (!(maxAbs > 0.0d) || !Double.isFinite(maxAbs)) {
            out[0] = 0;
            return 1;
        }
        double sdx = dx / maxAbs;
        double sdy = dy / maxAbs;
        double sdz = dz / maxAbs;
        double len = Math.sqrt(sdx * sdx + sdy * sdy + sdz * sdz);
        double nx = sdx / len;
        double ny = sdy / len;
        double nz = sdz / len;
        double dist = Math.min((double) maxDist, (double) HostCallCodec.CLIENT_CLIP_MAX_DIST);
        double tx = ox + nx * dist;
        double ty = oy + ny * dist;
        double tz = oz + nz * dist;
        if (!Double.isFinite(tx) || !Double.isFinite(ty) || !Double.isFinite(tz)) {
            out[0] = 0;
            return 1;
        }
        net.minecraft.world.level.chunk.ChunkSource cs = level.getChunkSource();
        if (cs == null) {
            out[0] = 0;
            return 1;
        }
        int startCx = Mth.floor(ox) >> 4;
        int startCz = Mth.floor(oz) >> 4;
        LevelChunk startChunk = cs.getChunkNow(startCx, startCz);
        if (startChunk == null || startChunk.isEmpty()) {
            out[0] = 0;
            return 1;
        }

        ClipContext.Block bm = blockMode == HostCallCodec.CLIP_BLOCK_OUTLINE
            ? ClipContext.Block.OUTLINE
            : ClipContext.Block.COLLIDER;
        ClipContext.Fluid fm = switch (fluidMode) {
            case HostCallCodec.CLIP_FLUID_SOURCE_ONLY -> ClipContext.Fluid.SOURCE_ONLY;
            case HostCallCodec.CLIP_FLUID_ANY -> ClipContext.Fluid.ANY;
            default -> ClipContext.Fluid.NONE;
        };
        Vec3 from = new Vec3(ox, oy, oz);
        Vec3 to = new Vec3(tx, ty, tz);
        ClipContext ctx = new ClipContext(from, to, bm, fm, CollisionContext.of(camera));

        // state: [0]=steps, [1]=outcome (0=miss, 1=hit, 2=unloaded, 3=stop-miss),
        //        [2]=stateId, [3]=isFluid, [4]=enteredStartChunk
        final int[] state = new int[5];
        final int[] cachedChunk = { startCx, startCz };
        final LevelChunk[] cachedRef = { startChunk };
        final BlockHitResult[] hitRef = new BlockHitResult[1];

        BlockGetter.traverseBlocks(from, to, ctx, (c, pos) -> {
            int step = state[0]++;
            if (step >= CLIENT_CLIP_MAX_STEPS) {
                state[1] = 3;
                return Boolean.TRUE;
            }
            int px = pos.getX();
            int pz = pos.getZ();
            if (px < -Level.MAX_LEVEL_SIZE || px >= Level.MAX_LEVEL_SIZE
                || pz < -Level.MAX_LEVEL_SIZE || pz >= Level.MAX_LEVEL_SIZE) {
                // BlockGetter.traverseBlocks nudges `from` backward by -1e-7 * (to - from),
                // which can step into up to 3 neighbor cells before entering the start chunk.
                if (state[4] == 0 && step < 4) {
                    return null;
                }
                state[1] = 3;
                return Boolean.TRUE;
            }
            int cx = px >> 4;
            int cz = pz >> 4;
            LevelChunk chunk;
            if (cx == cachedChunk[0] && cz == cachedChunk[1]) {
                chunk = cachedRef[0];
            } else {
                chunk = cs.getChunkNow(cx, cz);
                if (chunk == null || chunk.isEmpty()) {
                    if (state[4] == 0 && step < 4) {
                        return null;
                    }
                    state[1] = 2;
                    return Boolean.TRUE;
                }
                cachedChunk[0] = cx;
                cachedChunk[1] = cz;
                cachedRef[0] = chunk;
            }
            if (cx == startCx && cz == startCz) {
                state[4] = 1;
            }
            if (level.isOutsideBuildHeight(pos)) {
                return null;
            }
            BlockState blockState = chunk.getBlockState(pos);
            if (blockState == null) {
                return null;
            }
            FluidState fluidState = chunk.getFluidState(pos);
            Vec3 cFrom = c.getFrom();
            Vec3 cTo = c.getTo();
            VoxelShape blockShape = c.getBlockShape(blockState, level, pos);
            BlockHitResult blockHit = level.clipWithInteractionOverride(cFrom, cTo, pos, blockShape, blockState);
            BlockHitResult fluidHit = null;
            if (fluidState != null && !fluidState.isEmpty()) {
                VoxelShape fluidShape = c.getFluidShape(fluidState, level, pos);
                fluidHit = fluidShape.clip(cFrom, cTo, pos);
            }
            double blockDist = blockHit == null ? Double.MAX_VALUE : cFrom.distanceToSqr(blockHit.getLocation());
            double fluidDist = fluidHit == null ? Double.MAX_VALUE : cFrom.distanceToSqr(fluidHit.getLocation());
            if (blockDist <= fluidDist) {
                if (blockHit == null) {
                    return null;
                }
                hitRef[0] = blockHit;
                state[1] = 1;
                state[2] = Block.getId(blockState);
                state[3] = 0;
                return Boolean.TRUE;
            }
            if (fluidHit == null) {
                return null;
            }
            hitRef[0] = fluidHit;
            state[1] = 1;
            state[2] = Block.getId(blockState);
            state[3] = 1;
            return Boolean.TRUE;
        }, c -> Boolean.FALSE);

        if (state[1] == 2) {
            out[0] = 0;
            return 1;
        }
        BlockHitResult hit = hitRef[0];
        boolean hasWorldHit = state[1] == 1 && hit != null && hit.getType() == HitResult.Type.BLOCK;
        double bestDist = dist;
        if (hasWorldHit) {
            Vec3 wLoc = hit.getLocation();
            if (wLoc != null && Double.isFinite(wLoc.x) && Double.isFinite(wLoc.y) && Double.isFinite(wLoc.z)) {
                double wx = wLoc.x - ox;
                double wy = wLoc.y - oy;
                double wz = wLoc.z - oz;
                bestDist = Math.min(dist, Math.sqrt(wx * wx + wy * wy + wz * wz));
            }
        }
        if (Mc264PosedSpaceRegistry.CLIENT.activeSpaceCount() > 0) {
            int clientDim = Mc264Adapter.dimensionId(level);
            Mc264PosedSpaceRegistry.PosedRaycastHit posedHit = clipClientPosedSpaces(
                level, camera, clientDim, ox, oy, oz, nx, ny, nz, bestDist, bm, fm
            );
            if (posedHit != null && (!hasWorldHit || posedHit.dist < bestDist)) {
                long nowTick = level.getGameTime();
                Mc264PosedSpaceRegistry.CLIENT.recordAlias(
                    nowTick, clientDim, posedHit.wx, posedHit.wy, posedHit.wz,
                    posedHit.spaceId, posedHit.srcDim, posedHit.srcX, posedHit.srcY, posedHit.srcZ
                );
                return HostCallCodec.encodeClientClipHit(
                    out, 0, outCap,
                    posedHit.isFluid, posedHit.inside, posedHit.worldFace,
                    posedHit.wx, posedHit.wy, posedHit.wz,
                    posedHit.stateId, posedHit.hitX, posedHit.hitY, posedHit.hitZ
                );
            }
        }
        if (!hasWorldHit) {
            return HostCallCodec.encodeClientClipMiss(out, 0, outCap);
        }
        Vec3 loc = hit.getLocation();
        BlockPos hp = hit.getBlockPos();
        if (loc == null || hp == null
            || !Double.isFinite(loc.x) || !Double.isFinite(loc.y) || !Double.isFinite(loc.z)) {
            out[0] = 0;
            return 1;
        }
        Direction dir = hit.getDirection();
        int face = dir != null ? dir.get3DDataValue() : HostCallCodec.CLIENT_CLIP_FACE_NONE;
        return HostCallCodec.encodeClientClipHit(
            out, 0, outCap,
            state[3] != 0, hit.isInside(), face,
            hp.getX(), hp.getY(), hp.getZ(),
            state[2], loc.x, loc.y, loc.z
        );
    }

    /**
     * Clips a world-space ray against all client-registered {@link Mc264PosedSpaceRegistry#CLIENT}
     * spaces targeting {@code clientDim} with {@code POSED_SPACE_FLAG_RAYCAST}, testing exact
     * {@link VoxelShape} geometry for blocks in linked client block scenes (or same-dim client chunks).
     */
    static Mc264PosedSpaceRegistry.PosedRaycastHit clipClientPosedSpaces(
        Level level,
        Entity camera,
        int clientDim,
        double ox, double oy, double oz,
        double ndx, double ndy, double ndz,
        double maxDist,
        ClipContext.Block bm,
        ClipContext.Fluid fm
    ) {
        if (level == null || Mc264PosedSpaceRegistry.CLIENT.activeSpaceCount() == 0 || !(maxDist > 0.0d)) {
            return null;
        }
        CollisionContext colCtx = camera != null ? CollisionContext.of(camera) : CollisionContext.empty();
        Mc264PosedSpaceRegistry.ClientSceneVoxelLookup sceneLookup = Mc264PosedSpaceRegistry.clientSceneVoxelLookup();
        net.minecraft.world.level.chunk.ChunkSource cs = level.getChunkSource();
        final int[] aggregateSteps = new int[] { 8192 };
        return Mc264PosedSpaceRegistry.raycastSpaces(
            Mc264PosedSpaceRegistry.CLIENT, clientDim, ox, oy, oz, ndx, ndy, ndz, maxDist,
            (sp, wox, woy, woz, wndx, wndy, wndz, bestWorldDist) -> {
                if (aggregateSteps[0] <= 0) {
                    return null;
                }
                Mc264PosedSpaceRegistry.IntBlockQuery sceneQ = (sp.sceneId != 0 && sceneLookup != null)
                    ? sceneLookup.createQuery(sp.ownerSlot, sp.sceneId, sp)
                    : null;
                boolean sameDimFallback = (sceneQ == null && sp.srcDim == clientDim && cs != null);
                if (sceneQ == null && !sameDimFallback) {
                    return null;
                }
                double sox = sp.worldToSrcX(wox, woy, woz);
                double soy = sp.worldToSrcY(wox, woy, woz);
                double soz = sp.worldToSrcZ(wox, woy, woz);
                double sdx = sp.rotateVecToSrcX(wndx, wndy, wndz);
                double sdy = sp.rotateVecToSrcY(wndx, wndy, wndz);
                double sdz = sp.rotateVecToSrcZ(wndx, wndy, wndz);
                if (!Double.isFinite(sox) || !Double.isFinite(soy) || !Double.isFinite(soz)
                    || !Double.isFinite(sdx) || !Double.isFinite(sdy) || !Double.isFinite(sdz)
                    || (sdx == 0.0d && sdy == 0.0d && sdz == 0.0d)) {
                    return null;
                }
                double maxSrc = bestWorldDist * sp.invScale;
                if (!(maxSrc > 0.0d) || !Double.isFinite(maxSrc)) {
                    return null;
                }
                double bMinX = sp.minX, bMaxX = sp.maxX + 1.0d;
                double bMinY = sp.minY, bMaxY = sp.maxY + 1.0d;
                double bMinZ = sp.minZ, bMaxZ = sp.maxZ + 1.0d;
                double tn = -1.0e300d, tf = 1.0e300d;
                if (sdx == 0.0d) {
                    if (sox < bMinX || sox > bMaxX) return null;
                } else {
                    double t0 = (bMinX - sox) / sdx, t1 = (bMaxX - sox) / sdx;
                    tn = Math.max(tn, Math.min(t0, t1));
                    tf = Math.min(tf, Math.max(t0, t1));
                }
                if (sdy == 0.0d) {
                    if (soy < bMinY || soy > bMaxY) return null;
                } else {
                    double t0 = (bMinY - soy) / sdy, t1 = (bMaxY - soy) / sdy;
                    tn = Math.max(tn, Math.min(t0, t1));
                    tf = Math.min(tf, Math.max(t0, t1));
                }
                if (sdz == 0.0d) {
                    if (soz < bMinZ || soz > bMaxZ) return null;
                } else {
                    double t0 = (bMinZ - soz) / sdz, t1 = (bMaxZ - soz) / sdz;
                    tn = Math.max(tn, Math.min(t0, t1));
                    tf = Math.min(tf, Math.max(t0, t1));
                }
                if (tn > tf || tf < 0.0d || tn > maxSrc) {
                    return null;
                }
                double tStart = Math.max(0.0d, tn);
                double tEnd = Math.min(maxSrc, tf);
                Vec3 localFrom = new Vec3(sox + sdx * tStart, soy + sdy * tStart, soz + sdz * tStart);
                Vec3 localTo = new Vec3(sox + sdx * tEnd, soy + sdy * tEnd, soz + sdz * tEnd);
                ClipContext localCtx = new ClipContext(localFrom, localTo, bm, fm, colCtx);
                final int[] steps = new int[1];
                final int stepCap = Math.min(
                    aggregateSteps[0],
                    (int) Math.min(2048.0d, Math.max((double) CLIENT_CLIP_MAX_STEPS, Math.ceil((tEnd - tStart) * 3.0d) + 8.0d))
                );
                final BlockGetter shapeGetter = sceneQ != null
                    ? new PosedSceneBlockGetter(sceneQ, sp, level)
                    : level;
                final Mc264PosedSpaceRegistry.PosedRaycastHit[] outHit = new Mc264PosedSpaceRegistry.PosedRaycastHit[1];
                BlockGetter.traverseBlocks(localFrom, localTo, localCtx, (c, pos) -> {
                    if (steps[0]++ >= stepCap || aggregateSteps[0] <= 0) {
                        return Boolean.TRUE;
                    }
                    aggregateSteps[0]--;
                    int sx = pos.getX(), sy = pos.getY(), sz = pos.getZ();
                    if (sx < sp.minX || sx > sp.maxX || sy < sp.minY || sy > sp.maxY || sz < sp.minZ || sz > sp.maxZ) {
                        return null;
                    }
                    final BlockState bs;
                    final int stateId;
                    if (sceneQ != null) {
                        stateId = sceneQ.getStateId(sx, sy, sz);
                        if (stateId == 0) {
                            return null;
                        }
                        bs = Block.stateById(stateId);
                        if (bs == null || bs.isAir()) {
                            return null;
                        }
                    } else {
                        LevelChunk ch = cs.getChunkNow(sx >> 4, sz >> 4);
                        if (ch == null || ch.isEmpty()) {
                            return null;
                        }
                        bs = ch.getBlockState(pos);
                        if (bs == null || bs.isAir()) {
                            return null;
                        }
                        stateId = Block.getId(bs);
                    }
                    VoxelShape blockShape = bm == ClipContext.Block.OUTLINE
                        ? bs.getShape(shapeGetter, pos, colCtx)
                        : bs.getCollisionShape(shapeGetter, pos, colCtx);
                    BlockHitResult bHit = blockShape.clip(localFrom, localTo, pos);
                    BlockHitResult fHit = null;
                    FluidState fs = bs.getFluidState();
                    if (fs != null && !fs.isEmpty() && fm.canPick(fs)) {
                        VoxelShape fShape = fs.getShape(shapeGetter, pos);
                        fHit = fShape.clip(localFrom, localTo, pos);
                    }
                    double bDistSq = bHit == null ? Double.MAX_VALUE : localFrom.distanceToSqr(bHit.getLocation());
                    double fDistSq = fHit == null ? Double.MAX_VALUE : localFrom.distanceToSqr(fHit.getLocation());
                    BlockHitResult chosen;
                    boolean isFluid;
                    if (bDistSq <= fDistSq) {
                        chosen = bHit;
                        isFluid = false;
                    } else {
                        chosen = fHit;
                        isFluid = true;
                    }
                    if (chosen == null || chosen.getLocation() == null) {
                        return null;
                    }
                    double localHitDist = Math.sqrt(Math.min(bDistSq, fDistSq));
                    double tWorld = (tStart + localHitDist) * sp.scale;
                    if (tWorld > bestWorldDist) {
                        return Boolean.TRUE;
                    }
                    Direction sDir = chosen.getDirection();
                    int srcFace = sDir != null ? sDir.get3DDataValue() : HostCallCodec.CLIENT_CLIP_FACE_NONE;
                    int worldFace = sp.faceToWorld(srcFace);
                    double hx = wox + wndx * tWorld;
                    double hy = woy + wndy * tWorld;
                    double hz = woz + wndz * tWorld;
                    int wx = Mc264PosedSpaceRegistry.snapWorldBlockX(hx, worldFace);
                    int wy = Mc264PosedSpaceRegistry.snapWorldBlockY(hy, worldFace);
                    int wz = Mc264PosedSpaceRegistry.snapWorldBlockZ(hz, worldFace);
                    outHit[0] = new Mc264PosedSpaceRegistry.PosedRaycastHit(
                        sp.spaceId, sp.srcDim, sx, sy, sz, srcFace,
                        clientDim, wx, wy, wz, worldFace,
                        stateId, isFluid, chosen.isInside(),
                        hx, hy, hz, tWorld
                    );
                    return Boolean.TRUE;
                }, c -> Boolean.FALSE);
                return outHit[0];
            }
        );
    }

    /**
     * Common (server and client), read-only handler for {@link HostCallCodec#HC_BLOCK_PROPERTIES}
     * ({@code WorldRead.block_properties}). Performs a pure {@link Block#BLOCK_STATE_REGISTRY}
     * lookup with zero chunk reads, zero reflection, zero world mutation, and no
     * {@code net.minecraft.client.*} dependency.
     */
    static int hcBlockProperties(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.BLOCK_PROPERTIES_REQ_WIRE_BYTES
            || in.length < HostCallCodec.BLOCK_PROPERTIES_REQ_WIRE_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < HostCallCodec.BLOCK_PROPERTIES_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null) {
            return HostCallCodec.HC_ERR_UNBOUND;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isShutdown()) {
            out[0] = 0;
            return 1;
        }
        int stateId = HostCallCodec.getLe32(in, 0);
        FireBlockAccess fire = Blocks.FIRE instanceof FireBlockAccess fa ? fa : null;
        return encodeBlockProperties(stateId, fire, out, outCap);
    }

    /**
     * Evaluates and encodes {@link HostCallCodec#HC_BLOCK_PROPERTIES} for {@code stateId} using
     * {@link Block#BLOCK_STATE_REGISTRY}{@code .byId(stateId)} (never {@code Block.stateById},
     * which silently falls back to {@code AIR}) and the woven {@link FireBlockAccess}. Returns
     * {@code 1} with {@code out[0] == 0} for negative/unknown state IDs, unpatched/null
     * {@code fire}, or non-finite property floats.
     */
    static int encodeBlockProperties(int stateId, FireBlockAccess fire, byte[] out, int outCap) {
        if (out == null || outCap < HostCallCodec.BLOCK_PROPERTIES_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (stateId < 0 || fire == null) {
            out[0] = 0;
            return 1;
        }
        BlockState state = Block.BLOCK_STATE_REGISTRY.byId(stateId);
        if (state == null) {
            out[0] = 0;
            return 1;
        }
        Block block = state.getBlock();
        if (block == null) {
            out[0] = 0;
            return 1;
        }
        float destroyTime = state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        float explosionResistance = block.getExplosionResistance();
        float jumpFactor = block.getJumpFactor();
        float speedFactor = block.getSpeedFactor();
        if (!Float.isFinite(destroyTime) || !Float.isFinite(explosionResistance)
            || !Float.isFinite(jumpFactor) || !Float.isFinite(speedFactor)) {
            out[0] = 0;
            return 1;
        }
        int igniteOdds = fire.marrow$getIgniteOdds(state);
        int burnOdds = fire.marrow$getBurnOdds(state);
        return HostCallCodec.encodeBlockProperties(
            out, 0, outCap,
            destroyTime, explosionResistance, jumpFactor, speedFactor,
            igniteOdds, burnOdds
        );
    }

    /**
     * Client-only, read-only handler for {@link HostCallCodec#HC_CLIENT_PICK_INFO}
     * ({@code WorldRead.client_pick_info}). Reads the active client's vanilla
     * {@code Minecraft.hitResult} (distinguishing missing/{@code null} and world-change-invalidated
     * results from {@code HitResult.Type.MISS}) together with the current camera entity's
     * interpolated eye position and view vector at {@code getGameTimeDeltaPartialTick(true)}, with
     * zero reflection, zero chunk loads, and zero server data.
     */
    static int hcClientPickInfo(Mc264Adapter ad, int inLen, byte[] out, int outCap) {
        if (out == null || inLen != HostCallCodec.CLIENT_PICK_INFO_REQ_WIRE_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < HostCallCodec.CLIENT_PICK_INFO_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null) {
            return HostCallCodec.HC_ERR_UNBOUND;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer() || rt.isShutdown()) {
            out[0] = 0;
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        ClientLookup cl = clientLookup;
        if (cl == null || !cl.isClientThread()) {
            out[0] = 0;
            return 1;
        }
        Level level = cl.clientLevel();
        Entity camera = cl.cameraEntity();
        float partialTick = cl.clientPartialTick();
        HitResult hit = cl.clientHitResult();
        return encodeClientPickInfo(level, camera, hit, partialTick, out, outCap);
    }

    /**
     * Evaluates and encodes {@link HostCallCodec#HC_CLIENT_PICK_INFO} for an already-resolved
     * client {@code level}, {@code camera} entity, {@code hit}, and {@code partialTick} without
     * loading chunks. Returns {@code 1} with {@code out[0] == 0} when {@code level} is null or not
     * client-side, {@code camera} is null, removed, or in another level, or {@code partialTick},
     * {@code eyePos}, or {@code viewDir} is null or non-finite.
     */
    static int encodeClientPickInfo(
        Level level,
        Entity camera,
        HitResult hit,
        float partialTick,
        byte[] out,
        int outCap
    ) {
        if (out == null || outCap < HostCallCodec.CLIENT_PICK_INFO_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (level == null || !level.isClientSide()
            || camera == null || camera.isRemoved() || camera.level() != level
            || !Float.isFinite(partialTick)) {
            out[0] = 0;
            return 1;
        }
        Vec3 eye = camera.getEyePosition(partialTick);
        Vec3 view = camera.getViewVector(partialTick);
        if (eye == null || view == null
            || !Double.isFinite(eye.x) || !Double.isFinite(eye.y) || !Double.isFinite(eye.z)
            || !Double.isFinite(view.x) || !Double.isFinite(view.y) || !Double.isFinite(view.z)) {
            out[0] = 0;
            return 1;
        }
        HitResult effectiveHit = hit;
        if (effectiveHit instanceof EntityHitResult ehr) {
            Entity hitEnt = ehr.getEntity();
            if (hitEnt != null && hitEnt.level() != level) {
                effectiveHit = null;
            }
        }
        int hitKind = HostCallCodec.CLIENT_PICK_NONE;
        if (effectiveHit != null) {
            HitResult.Type type = effectiveHit.getType();
            if (type != null) {
                hitKind = switch (type) {
                    case MISS -> HostCallCodec.CLIENT_PICK_MISS;
                    case BLOCK -> HostCallCodec.CLIENT_PICK_BLOCK;
                    case ENTITY -> HostCallCodec.CLIENT_PICK_ENTITY;
                };
            }
        }
        boolean hasHitPos = false;
        double hx = 0.0d;
        double hy = 0.0d;
        double hz = 0.0d;
        if (hitKind != HostCallCodec.CLIENT_PICK_NONE) {
            Vec3 loc = effectiveHit.getLocation();
            if (loc != null && Double.isFinite(loc.x) && Double.isFinite(loc.y) && Double.isFinite(loc.z)) {
                hasHitPos = true;
                hx = loc.x;
                hy = loc.y;
                hz = loc.z;
            }
        }
        return HostCallCodec.encodeClientPickInfo(
            out, 0, outCap,
            hitKind, hasHitPos, partialTick,
            hx, hy, hz,
            eye.x, eye.y, eye.z,
            view.x, view.y, view.z
        );
    }

    /**
     * Bounded, deduplicated, world-scoped LRU table mapping opaque 64-bit
     * {@code ClientRenderStack.render_key} handles (tag {@code 0xF04D52}, 20-bit generation,
     * 20-bit monotonic sequence) to minimal visual-only stacks.
     *
     * <p>Isolated from {@link ComponentInternBridge}, item-component reads, NBT, inventory, and
     * {@code WorldWrite}. Holds only a {@link WeakReference} to the owning client level so a
     * dropped {@code ClientLevel} can never be retained across world swaps.
     */
    static final class ClientRenderStackTable<V> {
        private record Entry<V>(Object visualKey, V value) {}

        private final int maxEntries;
        private final LinkedHashMap<Long, Entry<V>> byKey;
        private final HashMap<Object, Long> byVisual;
        private WeakReference<Object> ownerLevel;
        private int generation = 1;
        private int nextSeq = 1;

        ClientRenderStackTable(int maxEntries) {
            if (maxEntries <= 0) {
                throw new IllegalArgumentException("maxEntries must be positive");
            }
            this.maxEntries = maxEntries;
            this.byKey = new LinkedHashMap<>(Math.min(maxEntries, 64), 0.75f, true);
            this.byVisual = new HashMap<>(Math.min(maxEntries, 64));
        }

        /** Clears all entries, drops the owning level reference, and advances the 20-bit generation. */
        synchronized void clear() {
            byKey.clear();
            byVisual.clear();
            ownerLevel = null;
            nextSeq = 1;
            generation = generation >= HostCallCodec.CLIENT_RENDER_STACK_KEY_FIELD_MASK ? 1 : generation + 1;
        }

        synchronized int size() {
            return byKey.size();
        }

        synchronized int generation() {
            return generation;
        }

        /** Test hook for verifying 20-bit sequence exhaustion and generation wrap-around. */
        synchronized void setCountersForTest(int gen, int seq) {
            if (gen <= 0 || gen > HostCallCodec.CLIENT_RENDER_STACK_KEY_FIELD_MASK || seq <= 0) {
                throw new IllegalArgumentException("invalid test counters");
            }
            this.generation = gen;
            this.nextSeq = seq;
        }

        /**
         * Returns the existing or newly allocated opaque handle for {@code visualKey} within
         * {@code level}, or {@code 0L} when {@code level}, {@code visualKey}, or the supplied value
         * is {@code null} (or no non-reserved handle is available).
         */
        synchronized long intern(Object level, Object visualKey, Supplier<V> valueSupplier, LongPredicate reservedKey) {
            if (level == null) {
                if (ownerLevel != null || !byKey.isEmpty()) {
                    clear();
                }
                return 0L;
            }
            if (visualKey == null || valueSupplier == null) {
                return 0L;
            }
            Object curOwner = ownerLevel != null ? ownerLevel.get() : null;
            if (curOwner != level) {
                if (ownerLevel != null || !byKey.isEmpty()) {
                    clear();
                }
                ownerLevel = new WeakReference<>(level);
            }
            Long existing = byVisual.get(visualKey);
            if (existing != null && byKey.get(existing) != null) {
                return existing.longValue();
            }
            long key = allocateKey(level, reservedKey);
            if (key == 0L) {
                return 0L;
            }
            V value = valueSupplier.get();
            if (value == null) {
                return 0L;
            }
            while (byKey.size() >= maxEntries) {
                Iterator<Map.Entry<Long, Entry<V>>> it = byKey.entrySet().iterator();
                if (!it.hasNext()) {
                    break;
                }
                Map.Entry<Long, Entry<V>> eldest = it.next();
                it.remove();
                byVisual.remove(eldest.getValue().visualKey(), eldest.getKey());
            }
            Long boxed = Long.valueOf(key);
            byKey.put(boxed, new Entry<>(visualKey, value));
            byVisual.put(visualKey, boxed);
            return key;
        }

        private long allocateKey(Object level, LongPredicate reservedKey) {
            boolean rolled = false;
            for (int attempts = 0; attempts < 1024; attempts++) {
                if (nextSeq > HostCallCodec.CLIENT_RENDER_STACK_KEY_FIELD_MASK) {
                    if (rolled) {
                        return 0L;
                    }
                    rolled = true;
                    clear();
                    ownerLevel = new WeakReference<>(level);
                }
                long candidate = HostCallCodec.packClientRenderStackKey(generation, nextSeq++);
                if (candidate != 0L && (reservedKey == null || !reservedKey.test(candidate))) {
                    return candidate;
                }
            }
            return 0L;
        }

        /**
         * Resolves {@code renderKey} strictly within {@code level} and the current generation,
         * refreshing LRU recency on hit. Returns {@code null} for stale, evicted, unknown, or
         * cross-world handles (clearing the table if {@code level} changed or became {@code null}).
         */
        synchronized V resolve(Object level, long renderKey) {
            if (level == null) {
                if (ownerLevel != null || !byKey.isEmpty()) {
                    clear();
                }
                return null;
            }
            if (!HostCallCodec.isClientRenderStackKey(renderKey)) {
                return null;
            }
            Object curOwner = ownerLevel != null ? ownerLevel.get() : null;
            if (curOwner != level) {
                if (ownerLevel != null || !byKey.isEmpty()) {
                    clear();
                }
                return null;
            }
            int keyGen = (int) ((renderKey >>> HostCallCodec.CLIENT_RENDER_STACK_KEY_GEN_SHIFT)
                & HostCallCodec.CLIENT_RENDER_STACK_KEY_FIELD_MASK);
            if (keyGen != generation) {
                return null;
            }
            Entry<V> entry = byKey.get(Long.valueOf(renderKey));
            return entry != null ? entry.value() : null;
        }
    }

    private record PotVisualKey(
        Item item,
        Identifier back,
        Identifier left,
        Identifier right,
        Identifier front
    ) {}

    private record SkullVisualKey(Item item, ResolvableProfile.Static profile) {}

    private record SanitizedPotSide(ItemStackTemplate template, Identifier assetId) {}

    private static final ClientRenderStackTable<ItemStack> CLIENT_RENDER_STACKS =
        new ClientRenderStackTable<>(HostCallCodec.CLIENT_RENDER_STACK_MAX_ENTRIES);

    /**
     * Clears all opaque client render-stack handles and advances the world generation so handles
     * from a previous world, session, or adapter instance fail closed. Safe on dedicated servers.
     */
    static void clearClientRenderStacks() {
        CLIENT_RENDER_STACKS.clear();
    }

    /**
     * Resolves an opaque {@code ClientRenderStack.render_key} to a defensive copy of its minimal
     * visual-only {@link ItemStack} for {@code level}, or {@link ItemStack#EMPTY} when invalid,
     * stale, evicted, or not client-side.
     */
    static ItemStack resolveClientRenderStack(Level level, long renderKey) {
        if (level == null || !level.isClientSide()) {
            return ItemStack.EMPTY;
        }
        ItemStack found = CLIENT_RENDER_STACKS.resolve(level, renderKey);
        return found != null && !found.isEmpty() ? found.copy() : ItemStack.EMPTY;
    }

    /**
     * Client-only, read-only handler for {@link HostCallCodec#HC_CLIENT_BLOCK_RENDER_STACK}
     * ({@code WorldRead.client_block_render_stack}).
     */
    static int hcClientBlockRenderStack(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.CLIENT_RENDER_STACK_REQ_WIRE_BYTES
            || in.length < HostCallCodec.CLIENT_RENDER_STACK_REQ_WIRE_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < HostCallCodec.CLIENT_RENDER_STACK_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null) {
            return HostCallCodec.HC_ERR_UNBOUND;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer() || rt.isShutdown()) {
            out[0] = 0;
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        ClientLookup cl = clientLookup;
        if (cl == null || !cl.isClientThread()) {
            out[0] = 0;
            return 1;
        }
        int x = HostCallCodec.getLe32(in, 0);
        int y = HostCallCodec.getLe32(in, 4);
        int z = HostCallCodec.getLe32(in, 8);
        return encodeClientBlockRenderStack(
            cl.clientLevel(), x, y, z, k -> ad.resolveItemByHash(k) != null, out, outCap
        );
    }

    /**
     * Evaluates and encodes {@link HostCallCodec#HC_CLIENT_BLOCK_RENDER_STACK} for an
     * already-resolved client {@code level} without loading chunks, creating block entities,
     * querying the server, or triggering {@code ProfileResolver} network lookups.
     */
    static int encodeClientBlockRenderStack(
        Level level,
        int x, int y, int z,
        LongPredicate reservedKey,
        byte[] out,
        int outCap
    ) {
        if (out == null || outCap < HostCallCodec.CLIENT_RENDER_STACK_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (level == null || !level.isClientSide()
            || !HostCallCodec.isValidClientRenderStackPos(x, y, z)
            || level.isOutsideBuildHeight(y)) {
            out[0] = 0;
            return 1;
        }
        ChunkSource cs = level.getChunkSource();
        if (cs == null) {
            out[0] = 0;
            return 1;
        }
        LevelChunk chunk = cs.getChunkNow(x >> 4, z >> 4);
        if (chunk == null || chunk.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = chunk.getBlockState(pos);
        if (state == null || state.isAir() || !state.hasBlockEntity()) {
            out[0] = 0;
            return 1;
        }
        Block block = state.getBlock();
        boolean isPot = block instanceof DecoratedPotBlock;
        boolean isSkull = !isPot && block instanceof AbstractSkullBlock;
        if (!isPot && !isSkull) {
            out[0] = 0;
            return 1;
        }
        int stateId = Block.getId(state);
        if (stateId <= 0) {
            out[0] = 0;
            return 1;
        }
        Item item = block.asItem();
        if (item == null || item == Items.AIR) {
            out[0] = 0;
            return 1;
        }
        Holder<Item> itemHolder = BuiltInRegistries.ITEM.wrapAsHolder(item);
        if (!itemHolder.isBound() || !itemHolder.areComponentsBound()) {
            out[0] = 0;
            return 1;
        }
        Identifier itemId = BuiltInRegistries.ITEM.getKey(item);
        if (itemId == null) {
            out[0] = 0;
            return 1;
        }
        long itemHash = Xxh64.hash(itemId.toString());
        if (itemHash == 0L) {
            out[0] = 0;
            return 1;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (be == null || be.isRemoved() || be.getType() == null || !be.getType().isValid(state)) {
            out[0] = 0;
            return 1;
        }
        final int kind;
        final boolean hasAppearance;
        final long renderKey;
        if (isPot) {
            if (!(be instanceof DecoratedPotBlockEntity pot)) {
                out[0] = 0;
                return 1;
            }
            // Read only getDecorations(); never touch inventory, loot table, or NBT.
            PotDecorations raw = pot.getDecorations();
            SanitizedPotSide back = raw != null ? sanitizePotSide(raw.back()) : null;
            SanitizedPotSide left = raw != null ? sanitizePotSide(raw.left()) : null;
            SanitizedPotSide right = raw != null ? sanitizePotSide(raw.right()) : null;
            SanitizedPotSide front = raw != null ? sanitizePotSide(raw.front()) : null;
            hasAppearance = back != null || left != null || right != null || front != null;
            kind = HostCallCodec.CLIENT_RENDER_STACK_DECORATED_POT;
            PotVisualKey vkey = new PotVisualKey(
                item,
                back != null ? back.assetId() : null,
                left != null ? left.assetId() : null,
                right != null ? right.assetId() : null,
                front != null ? front.assetId() : null
            );
            renderKey = CLIENT_RENDER_STACKS.intern(level, vkey, () -> {
                ItemStack stack = new ItemStack(item);
                if (hasAppearance) {
                    stack.set(DataComponents.POT_DECORATIONS, new PotDecorations(
                        back != null ? Optional.of(back.template()) : Optional.empty(),
                        left != null ? Optional.of(left.template()) : Optional.empty(),
                        right != null ? Optional.of(right.template()) : Optional.empty(),
                        front != null ? Optional.of(front.template()) : Optional.empty()
                    ));
                }
                return stack;
            }, reservedKey);
        } else {
            if (!(be instanceof SkullBlockEntity skull)) {
                out[0] = 0;
                return 1;
            }
            AbstractSkullBlock skullBlock = (AbstractSkullBlock) block;
            ResolvableProfile.Static staticProfile = null;
            if (skullBlock.getType() == SkullBlock.Types.PLAYER) {
                // Read only getOwnerProfile(); exclude note_block_sound, custom_name, and NBT.
                // Reject ResolvableProfile.Dynamic so rendering never triggers ProfileResolver I/O.
                ResolvableProfile owner = skull.getOwnerProfile();
                if (owner != null) {
                    if (!(owner instanceof ResolvableProfile.Static sp)) {
                        out[0] = 0;
                        return 1;
                    }
                    if (!sp.equals(ResolvableProfile.Static.EMPTY)) {
                        staticProfile = sp;
                    }
                }
            }
            final ResolvableProfile.Static keptProfile = staticProfile;
            hasAppearance = keptProfile != null;
            kind = HostCallCodec.CLIENT_RENDER_STACK_SKULL;
            SkullVisualKey vkey = new SkullVisualKey(item, keptProfile);
            renderKey = CLIENT_RENDER_STACKS.intern(level, vkey, () -> {
                ItemStack stack = new ItemStack(item);
                if (keptProfile != null) {
                    stack.set(DataComponents.PROFILE, keptProfile);
                }
                return stack;
            }, reservedKey);
        }
        if (renderKey == 0L) {
            out[0] = 0;
            return 1;
        }
        return HostCallCodec.encodeClientRenderStack(
            out, 0, outCap, kind, hasAppearance, stateId, itemHash, renderKey
        );
    }

    /**
     * Strips every non-visual component from one {@link PotDecorations} side, retaining only the
     * {@link DataComponents#PROVIDES_POTTERY_PATTERN} read by {@code DecoratedPotRenderer}.
     * Returns {@code null} for blank sides (empty, brick, removed pattern, or unbound holder).
     */
    private static SanitizedPotSide sanitizePotSide(Optional<ItemStackTemplate> side) {
        if (side == null || side.isEmpty()) {
            return null;
        }
        ItemStackTemplate tpl = side.get();
        Holder<Item> sideHolder = tpl.item();
        if (sideHolder == null || !sideHolder.isBound() || !sideHolder.areComponentsBound()) {
            return null;
        }
        Item sideItem = sideHolder.value();
        if (sideItem == null || sideItem == Items.AIR) {
            return null;
        }
        Holder<DecoratedPotPattern> pattern = tpl.get(DataComponents.PROVIDES_POTTERY_PATTERN);
        if (pattern == null || !pattern.isBound()) {
            return null;
        }
        DecoratedPotPattern patVal = pattern.value();
        if (patVal == null || patVal.assetId() == null) {
            return null;
        }
        Holder<DecoratedPotPattern> proto = sideHolder.components().get(DataComponents.PROVIDES_POTTERY_PATTERN);
        if (Objects.equals(proto, pattern)) {
            return new SanitizedPotSide(
                new ItemStackTemplate(sideHolder, 1, DataComponentPatch.EMPTY),
                patVal.assetId()
            );
        }
        Holder<Item> brickHolder = BuiltInRegistries.ITEM.wrapAsHolder(Items.BRICK);
        if (!brickHolder.isBound() || !brickHolder.areComponentsBound()) {
            return null;
        }
        DataComponentPatch onlyPattern = DataComponentPatch.builder()
            .set(DataComponents.PROVIDES_POTTERY_PATTERN, pattern)
            .build();
        return new SanitizedPotSide(
            new ItemStackTemplate(brickHolder, 1, onlyPattern),
            patVal.assetId()
        );
    }

    /** Computes the {@code TOOL_CHECK_*} bitmask for an arbitrary {@code stack} and {@code state}. */
    static int computeToolCheckMask(ItemStack stack, BlockState state) {
        boolean needs = state.requiresCorrectToolForDrops();
        boolean correct = stack != null && !stack.isEmpty() && stack.isCorrectToolForDrops(state);
        float hardness = state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        boolean breakable = Float.isFinite(hardness) && hardness >= 0.0f;
        boolean canHarvest = breakable && (!needs || correct);
        boolean fast = stack != null && !stack.isEmpty() && stack.getDestroySpeed(state) > 1.0f;
        int dmgPerBlock = 0;
        if (stack != null && !stack.isEmpty()) {
            net.minecraft.world.item.component.Tool tool = stack.get(net.minecraft.core.component.DataComponents.TOOL);
            if (tool != null && tool.damagePerBlock() > 0) {
                dmgPerBlock = Math.min(255, tool.damagePerBlock());
            }
        }
        return HostCallCodec.TOOL_CHECK_KNOWN
            | (canHarvest ? HostCallCodec.TOOL_CHECK_CAN_HARVEST : 0)
            | (correct ? HostCallCodec.TOOL_CHECK_ITEM_CORRECT : 0)
            | (needs ? HostCallCodec.TOOL_CHECK_NEEDS_TOOL : 0)
            | (fast ? HostCallCodec.TOOL_CHECK_FAST_TOOL : 0)
            | (dmgPerBlock << HostCallCodec.TOOL_CHECK_DAMAGE_SHIFT);
    }

    /** Filters {@code Abilities.instabuild} in {@code ServerPlayerGameMode.handleBlockBreakAction}. */
    public static boolean filterCreativeInstabuild(boolean original, ServerLevel level, BlockPos pos, Direction dir) {
        if (!original || level == null || pos == null || dir == null) return original;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return true;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasCreativeMiningOverrides()) return true;
        BlockState state = level.getBlockState(pos);
        int mode = Mc264CraftBlockOps.creativeBreakMode(rt, state, dir);
        if (mode != HostCoreRuntime.CREATIVE_BREAK) {
            Mc264CraftBlockOps.setActiveMineFace(pos, dir);
            return false;
        }
        return true;
    }

    /** Returns the active client level's {@link RegistryAccess} when on a client, or {@code null}. */
    static RegistryAccess clientRegistryAccess() {
        ClientLookup cl = clientLookup;
        if (cl == null) return null;
        Player p = cl.localPlayer();
        return p != null ? p.registryAccess() : null;
    }

    /**
     * Returns the active {@code ClientPacketListener.registryAccess()} when called on the client
     * thread with an active client level and connection, or {@code null} otherwise.
     */
    static RegistryAccess clientConnectionRegistryAccess() {
        ClientLookup cl = clientLookup;
        if (cl == null || !cl.isClientThread()) {
            return null;
        }
        return cl.connectionRegistryAccess();
    }

    /** Returns {@code true} when a client lookup is installed and the caller is on the client thread. */
    static boolean isClientThread() {
        ClientLookup cl = clientLookup;
        return cl != null && cl.isClientThread();
    }

    /**
     * Returns the active client's local {@link Player} when called on the client thread and
     * {@code playerId} is {@code 0} ({@code LOCAL_PLAYER_ID}) or matches {@code lp.getId()},
     * or {@code null} otherwise.
     */
    static Player resolveClientLocalPlayer(int playerId) {
        ClientLookup cl = clientLookup;
        if (cl == null || !cl.isClientThread()) {
            return null;
        }
        Player lp = cl.localPlayer();
        if (lp != null && (playerId == 0 || lp.getId() == playerId)) {
            return lp;
        }
        return null;
    }

    static Level resolveLevelForCurrentThread(Mc264Adapter ad, int dim) {
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            return ad.levelForDim(dim);
        }
        ClientLookup cl = clientLookup;
        if (cl != null && cl.isClientThread()) {
            return cl.levelForDim(dim);
        }
        return null;
    }

    private static Player resolvePlayerForLevel(Level level, int playerId) {
        if (level instanceof ServerLevel sl) {
            return findServerPlayer(sl.getServer(), playerId);
        }
        ClientLookup cl = clientLookup;
        if (cl != null) {
            Player lp = cl.localPlayer();
            if (lp != null && (playerId == 0 || lp.getId() == playerId)) {
                return lp;
            }
        }
        return null;
    }

    static ServerPlayer findServerPlayer(MinecraftServer srv, int playerId) {
        if (srv == null) {
            return null;
        }
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (playerId == 0 || sp.getId() == playerId) {
                return sp;
            }
        }
        return null;
    }

    /** {@link BlockPlaceContext} exposing the protected constructor with {@code replaceClicked = true}. */
    private static final class TargetBlockPlaceContext extends BlockPlaceContext {
        TargetBlockPlaceContext(Level level, Player player, InteractionHand hand, ItemStack stack, BlockHitResult hit) {
            super(level, player, hand, stack, hit);
            this.replaceClicked = true;
        }
    }

    /**
     * {@link BlockPlaceContext} pinned to the exact target {@link BlockPos} even when occupied by a
     * non-replaceable block, with null-safe looking-direction fallbacks when {@code player == null}
     * (vanilla {@code Direction.orderedByNearest(null)} throws {@code NullPointerException}).
     */
    private static final class IgnoreCellBlockPlaceContext extends BlockPlaceContext {
        IgnoreCellBlockPlaceContext(Level level, Player player, InteractionHand hand, ItemStack stack, BlockHitResult hit) {
            super(level, player, hand, stack, hit);
            this.replaceClicked = true;
        }

        @Override
        public BlockPos getClickedPos() {
            // Read UseOnContext's already-initialized hitResult because BlockPlaceContext.<init>
            // invokes BlockState.canBeReplaced(this) before any subclass field is assigned.
            return getHitResult().getBlockPos();
        }

        @Override
        public boolean canPlace() {
            return true;
        }

        @Override
        public boolean replacingClickedOnBlock() {
            return true;
        }

        @Override
        public Direction getNearestLookingDirection() {
            if (getPlayer() != null) {
                return super.getNearestLookingDirection();
            }
            return getClickedFace().getOpposite();
        }

        @Override
        public Direction getNearestLookingVerticalDirection() {
            if (getPlayer() != null) {
                return super.getNearestLookingVerticalDirection();
            }
            return getClickedFace() == Direction.DOWN ? Direction.UP : Direction.DOWN;
        }

        @Override
        public Direction[] getNearestLookingDirections() {
            if (getPlayer() != null) {
                return super.getNearestLookingDirections();
            }
            Direction first = getClickedFace().getOpposite();
            Direction[] all = Direction.values();
            Direction[] out = new Direction[all.length];
            out[0] = first;
            int idx = 1;
            for (Direction d : all) {
                if (d != first) {
                    out[idx++] = d;
                }
            }
            return out;
        }
    }

    /** Minimal, non-loading {@link LevelReader} for static {@code getCloneItemStack} probing. */
    private static final class ProbeLevelReader implements LevelReader {
        private static final WorldBorder EMPTY_BORDER = new WorldBorder();
        private final RegistryAccess access;

        ProbeLevelReader(RegistryAccess access) {
            this.access = access;
        }

        @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) { return null; }
        @SuppressWarnings("deprecation")
        @Override public boolean hasChunk(int x, int z) { return false; }
        @Override public int getHeight(Heightmap.Types type, int x, int z) { return 0; }
        @Override public int getSkyDarken() { return 0; }
        @Override public Holder<Biome> getUncachedBiome(int x, int y, int z) { return null; }
        @Override public boolean isClientSide() { return false; }
        @Override public int getSeaLevel() { return 63; }
        @Override public DimensionType dimensionType() { return null; }
        @Override public RegistryAccess registryAccess() { return access; }
        @Override public FeatureFlagSet enabledFeatures() { return FeatureFlagSet.of(); }
        @Override public EnvironmentAttributeReader environmentAttributes() { return null; }
        @Override public LevelLightEngine getLightEngine() { return null; }
        @Override public WorldBorder getWorldBorder() { return EMPTY_BORDER; }
        @Override public BlockGetter getChunkForCollisions(int x, int z) { return EmptyBlockGetter.INSTANCE; }
        @Override public List<VoxelShape> getEntityCollisions(Entity e, AABB box) { return List.of(); }
        @Override public Holder<Biome> getBiome(int x, int y, int z) { return null; }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) { return EmptyBlockGetter.INSTANCE.getBlockState(pos); }
        @Override public FluidState getFluidState(BlockPos pos) { return EmptyBlockGetter.INSTANCE.getFluidState(pos); }
        @Override public int getHeight() { return EmptyBlockGetter.INSTANCE.getHeight(); }
        @Override public int getMinY() { return EmptyBlockGetter.INSTANCE.getMinY(); }
    }

    /**
     * Handles {@link com.marrow.hostcore.WorldGenCodec#SYNC_OP_BLOCK_OUTLINE_BOXES} (both-side,
     * side-local, read-only, never loads chunks, dedicated-server safe).
     * Request (24 B LE): {@code dim: i32, x: i32, y: i32, z: i32, max_boxes: u32, side: u8 (0=client, 1=server), pad: u8[3]}.
     * Reply ({@code 4 + written * 24} B LE): {@code total_boxes: u32} followed by {@code written * 6} LE {@code f32}s.
     */
    static int syncBlockOutlineBoxes(
        MinecraftServer srv,
        Mc264Adapter ad,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        int reqLen = com.marrow.hostcore.WorldGenCodec.BLOCK_OUTLINE_BOXES_HC_REQ_BYTES;
        if (in == null || inLen != reqLen || in.length < reqLen
            || out == null || outCap < 4 || out.length < 4) {
            return -1;
        }
        int side = in[20] & 0xFF;
        if (side > 1 || in[21] != 0 || in[22] != 0 || in[23] != 0) {
            return -1;
        }
        int dim = com.marrow.hostcore.PlayerOpsCodec.le32(in, 0);
        int x = com.marrow.hostcore.PlayerOpsCodec.le32(in, 4);
        int y = com.marrow.hostcore.PlayerOpsCodec.le32(in, 8);
        int z = com.marrow.hostcore.PlayerOpsCodec.le32(in, 12);
        int reqMax = com.marrow.hostcore.PlayerOpsCodec.le32(in, 16);
        int maxBoxes = com.marrow.hostcore.WorldGenCodec.BLOCK_OUTLINE_MAX_BOXES;
        int limit = reqMax < 0 ? maxBoxes : Math.min(reqMax, maxBoxes);
        int capBoxes = (Math.min(outCap, out.length) - 4) / 24;
        if (limit > capBoxes) {
            limit = capBoxes;
        }

        Level level;
        CollisionContext ctx;
        if (side == 1) {
            if (srv == null || !srv.isSameThread() || ad == null) {
                com.marrow.hostcore.PlayerOpsCodec.putLe32(out, 0, 0);
                return 4;
            }
            level = ad.levelForDim(dim);
            ctx = CollisionContext.empty();
        } else {
            ClientLookup cl = clientLookup;
            if (cl == null || !cl.isClientThread()) {
                com.marrow.hostcore.PlayerOpsCodec.putLe32(out, 0, 0);
                return 4;
            }
            level = cl.levelForDim(dim);
            Player lp = cl.localPlayer();
            ctx = lp != null ? CollisionContext.of(lp) : CollisionContext.empty();
        }
        if (level == null || level.isOutsideBuildHeight(y)) {
            com.marrow.hostcore.PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        ChunkSource cs = level.getChunkSource();
        if (cs == null) {
            com.marrow.hostcore.PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        LevelChunk chunk = cs.getChunkNow(x >> 4, z >> 4);
        if (chunk == null || chunk.isEmpty()) {
            com.marrow.hostcore.PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = chunk.getBlockState(pos);
        if (state == null || state.isAir()) {
            com.marrow.hostcore.PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        VoxelShape shape = state.getShape(level, pos, ctx);
        return encodeVoxelShapeBoxes(shape, limit, out);
    }

    /**
     * Encodes merged boxes from {@code shape} via {@link VoxelShape#forAllBoxes} (identical merged
     * boxes to {@link VoxelShape#toAabbs()} without allocating an {@code ArrayList} or {@code AABB}s).
     * Writes {@code total} at {@code out[0..4]} and up to {@code maxBoxes} 24-byte LE {@code f32[6]}
     * entries; returns {@code 4 + min(total, maxBoxes) * 24}.
     */
    static int encodeVoxelShapeBoxes(VoxelShape shape, int maxBoxes, byte[] out) {
        if (shape == null || shape.isEmpty()) {
            com.marrow.hostcore.PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        final int lim = Math.max(0, Math.min(maxBoxes, (out.length - 4) / 24));
        final int[] total = new int[1];
        shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
            int idx = total[0]++;
            if (idx < lim) {
                int off = 4 + idx * 24;
                com.marrow.hostcore.PlayerOpsCodec.putLe32(out, off, Float.floatToRawIntBits((float) x0));
                com.marrow.hostcore.PlayerOpsCodec.putLe32(out, off + 4, Float.floatToRawIntBits((float) y0));
                com.marrow.hostcore.PlayerOpsCodec.putLe32(out, off + 8, Float.floatToRawIntBits((float) z0));
                com.marrow.hostcore.PlayerOpsCodec.putLe32(out, off + 12, Float.floatToRawIntBits((float) x1));
                com.marrow.hostcore.PlayerOpsCodec.putLe32(out, off + 16, Float.floatToRawIntBits((float) y1));
                com.marrow.hostcore.PlayerOpsCodec.putLe32(out, off + 20, Float.floatToRawIntBits((float) z1));
            }
        });
        com.marrow.hostcore.PlayerOpsCodec.putLe32(out, 0, total[0]);
        return 4 + Math.min(total[0], lim) * 24;
    }

    /**
     * Lightweight {@link BlockGetter} backed by a posed block scene snapshot so contextual block
     * and fluid shapes inside {@code clipClientPosedSpaces} query source-space neighbors instead
     * of unrelated {@code worldDim} chunks.
     */
    private static final class PosedSceneBlockGetter implements BlockGetter {
        private final Mc264PosedSpaceRegistry.IntBlockQuery query;
        private final Mc264PosedSpaceRegistry.PosedSpace space;
        private final int minY;
        private final int height;

        PosedSceneBlockGetter(
            Mc264PosedSpaceRegistry.IntBlockQuery query,
            Mc264PosedSpaceRegistry.PosedSpace space,
            Level level
        ) {
            this.query = query;
            this.space = space;
            this.minY = level != null ? level.getMinY() : -64;
            this.height = level != null ? level.getHeight() : 384;
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            if (pos == null) {
                return Blocks.AIR.defaultBlockState();
            }
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            if (x < space.minX || x > space.maxX || y < space.minY || y > space.maxY
                || z < space.minZ || z > space.maxZ) {
                return Blocks.AIR.defaultBlockState();
            }
            int sid = query.getStateId(x, y, z);
            if (sid == 0) {
                return Blocks.AIR.defaultBlockState();
            }
            BlockState bs = Block.stateById(sid);
            return bs != null ? bs : Blocks.AIR.defaultBlockState();
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public int getHeight() {
            return height;
        }

        @Override
        public int getMinY() {
            return minY;
        }
    }
}