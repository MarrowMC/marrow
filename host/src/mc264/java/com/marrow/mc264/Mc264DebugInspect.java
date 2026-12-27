package com.marrow.mc264;

import com.marrow.hostcore.EntityAliasCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.ContainerEntity;
import net.minecraft.world.level.BaseCommandBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe, strictly read-only, permission-gated target inspection handlers for
 * {@code WorldRead.player_debug_permissions}, {@code block_loot_table}, {@code entity_loot_table},
 * and {@code command_block_preview}. Never uses reflection, loads chunks, generates/unpacks loot,
 * combines double-chest halves, executes/mutates command blocks, reads command output history,
 * serializes NBT, or imports {@code net.minecraft.client.*}.
 */
final class Mc264DebugInspect {
    private static final double MAX_REACH_SQR =
        HostCallCodec.DEBUG_INSPECT_MAX_REACH * HostCallCodec.DEBUG_INSPECT_MAX_REACH;

    private Mc264DebugInspect() {}

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_PLAYER_DEBUG_PERMISSIONS -> hcPlayerDebugPermissions(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_LOOT_TABLE -> hcBlockLootTable(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_LOOT_TABLE -> hcEntityLootTable(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_COMMAND_BLOCK_PREVIEW -> hcCommandBlockPreview(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_HAS_PENDING_LOOT -> hcEntityHasPendingLoot(ad, in, inLen, out, outCap);
            default -> HostCallCodec.HC_ERR_UNKNOWN_OP;
        };
    }

    /** Evaluates {@code player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)} live. */
    static boolean hasCommandsGamemaster(Player player) {
        if (player == null || player.isRemoved()) {
            return false;
        }
        PermissionSet perms = player.permissions();
        return perms != null && perms.hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    /** Evaluates {@code player.canUseGameMasterBlocks()} live (null-safe on abilities/permissions). */
    static boolean canUseGameMasterBlocks(Player player) {
        if (player == null || player.isRemoved()
            || player.getAbilities() == null || player.permissions() == null) {
            return false;
        }
        return player.canUseGameMasterBlocks();
    }

    /**
     * Resolves an exact, live, non-removed, connected {@link ServerPlayer} on the server thread.
     * Never wildcards {@code playerId == 0}.
     */
    static ServerPlayer resolveLiveServerPlayer(MinecraftServer srv, int playerId) {
        if (srv == null || playerId == 0 || !srv.isSameThread()) {
            return null;
        }
        PlayerList list = srv.getPlayerList();
        if (list == null) {
            return null;
        }
        for (ServerPlayer sp : list.getPlayers()) {
            if (sp != null && sp.getId() == playerId) {
                return (!sp.isRemoved() && !sp.hasDisconnected()) ? sp : null;
            }
        }
        return null;
    }

    /**
     * Returns {@code true} when {@code box} is strictly within
     * {@link HostCallCodec#DEBUG_INSPECT_MAX_REACH} blocks of {@code player}'s eye position,
     * rejecting null or non-finite coordinates.
     */
    static boolean isWithinDebugReach(Player player, AABB box) {
        if (player == null || box == null || player.position() == null) {
            return false;
        }
        Vec3 eye = player.getEyePosition();
        if (eye == null || !Double.isFinite(eye.x) || !Double.isFinite(eye.y) || !Double.isFinite(eye.z)) {
            return false;
        }
        double distSqr = box.distanceToSqr(eye);
        return Double.isFinite(distSqr) && distSqr < MAX_REACH_SQR;
    }

    static boolean isWithinDebugBlockReach(Player player, BlockPos pos) {
        return pos != null && isWithinDebugReach(player, new AABB(pos));
    }

    static boolean isWithinDebugEntityReach(Player player, Entity target) {
        return target != null && !target.isRemoved() && isWithinDebugReach(player, target.getBoundingBox());
    }

    private static BlockEntity resolveLoadedSingleBlockEntity(ServerLevel sl, BlockPos pos) {
        if (sl == null || pos == null || !sl.isInWorldBounds(pos)) {
            return null;
        }
        LevelChunk chunk = sl.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return null;
        }
        BlockState state = chunk.getBlockState(pos);
        if (state == null || state.isAir() || !state.hasBlockEntity()) {
            return null;
        }
        if (state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
            return null;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (be == null || be.isRemoved()) {
            return null;
        }
        return be;
    }

    // in: player_id:u32 (4 B)
    // out: 0:u8 (1 B, absent) | 1:u8, flags:u8 (2 B)
    private static int hcPlayerDebugPermissions(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.PLAYER_DEBUG_PERMISSIONS_REQ_WIRE_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null) {
            out[0] = 0;
            return 1;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        MinecraftServer srv = ad.server();
        Player player;
        if (srv != null && srv.isSameThread()) {
            if (ad.isServerStoppingOrStopped()) {
                out[0] = 0;
                return 1;
            }
            player = resolveLiveServerPlayer(srv, playerId);
        } else {
            HostCoreRuntime rt = ad.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            Mc264BlockOps.ClientLookup cl = Mc264BlockOps.clientLookup();
            if (cl == null || !cl.isClientThread()) {
                out[0] = 0;
                return 1;
            }
            Player lp = cl.localPlayer();
            if (lp == null || lp.isRemoved() || (playerId != 0 && lp.getId() != playerId)) {
                out[0] = 0;
                return 1;
            }
            player = lp;
        }
        if (player == null) {
            out[0] = 0;
            return 1;
        }
        return HostCallCodec.encodeDebugPermissions(
            out, outCap, hasCommandsGamemaster(player), canUseGameMasterBlocks(player));
    }

    // in: player_id:u32, dim:i32, x:i32, y:i32, z:i32 (20 B)
    // out: 0:u8 (1 B, absent/denied) | 1:u8, seed:i64, id_len:u32, id_utf8[id_len] (13 + len B)
    private static int hcBlockLootTable(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.BLOCK_LOOT_TABLE_REQ_WIRE_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        MinecraftServer srv = ad.server();
        int playerId = HostCallCodec.getLe32(in, 0);
        ServerPlayer sp = resolveLiveServerPlayer(srv, playerId);
        if (!hasCommandsGamemaster(sp)) {
            out[0] = 0;
            return 1;
        }
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        ServerLevel sl = ad.levelForDim(dim);
        return encodeBlockLootTableFor(sp, sl, new BlockPos(x, y, z), out, outCap);
    }

    /**
     * Evaluates and encodes a single-block {@link RandomizableContainer} loot table and signed seed
     * for {@code sp}, re-checking permission, dimension, bounds, reach, and loaded chunk.
     */
    static int encodeBlockLootTableFor(ServerPlayer sp, ServerLevel sl, BlockPos pos, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (sp == null || sp.isRemoved() || sp.hasDisconnected() || !hasCommandsGamemaster(sp)
            || sl == null || pos == null || sp.level() != sl
            || !sl.isInWorldBounds(pos) || !isWithinDebugBlockReach(sp, pos)) {
            out[0] = 0;
            return 1;
        }
        BlockEntity be = resolveLoadedSingleBlockEntity(sl, pos);
        if (!(be instanceof RandomizableContainer rc)) {
            out[0] = 0;
            return 1;
        }
        ResourceKey<LootTable> key = rc.getLootTable();
        if (key == null || key.identifier() == null) {
            out[0] = 0;
            return 1;
        }
        long seed = rc.getLootTableSeed();
        return HostCallCodec.encodeBlockLootTable(out, outCap, key.identifier().toString(), seed);
    }

    // in: player_id:u32, entity:u64 (12 B)
    // out: 0:u8 (1 B, absent/denied) | 1:u8, id_len:u32, id_utf8[id_len] (5 + len B)
    private static int hcEntityLootTable(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.ENTITY_LOOT_TABLE_REQ_WIRE_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        long rawId = HostCallCodec.getLe64(in, 4);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || lowId == 0 || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
            out[0] = 0;
            return 1;
        }
        MinecraftServer srv = ad.server();
        ServerPlayer sp = resolveLiveServerPlayer(srv, playerId);
        if (!hasCommandsGamemaster(sp)) {
            out[0] = 0;
            return 1;
        }
        ServerLevel sl = sp.level();
        if (sl == null) {
            out[0] = 0;
            return 1;
        }
        Entity target;
        if (gen == 1L) {
            target = sl.getEntity(lowId);
        } else {
            Entity resolved = ad.resolveTargetEntity(srv, rawId, lowId);
            target = (resolved != null && sl.getEntity(resolved.getId()) == resolved) ? resolved : null;
        }
        return encodeEntityLootTableFor(sp, sl, target, out, outCap);
    }

    /**
     * Evaluates and encodes {@link Entity#getLootTable()} for a loaded, visible {@code target} in
     * {@code sp}'s {@link ServerLevel}, re-checking permission, level, loaded chunk, visibility,
     * and reach.
     */
    static int encodeEntityLootTableFor(ServerPlayer sp, ServerLevel sl, Entity target, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (sp == null || sp.isRemoved() || sp.hasDisconnected() || !hasCommandsGamemaster(sp)
            || sl == null || sp.level() != sl
            || target == null || target.isRemoved() || target.level() != sl) {
            out[0] = 0;
            return 1;
        }
        if (!isWithinDebugEntityReach(sp, target) || target.isInvisibleTo(sp)) {
            out[0] = 0;
            return 1;
        }
        BlockPos bp = target.blockPosition();
        if (bp == null) {
            out[0] = 0;
            return 1;
        }
        LevelChunk chunk = sl.getChunkSource().getChunkNow(bp.getX() >> 4, bp.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        Optional<ResourceKey<LootTable>> opt = target.getLootTable();
        if (opt == null || opt.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        ResourceKey<LootTable> key = opt.get();
        if (key == null || key.identifier() == null) {
            out[0] = 0;
            return 1;
        }
        return HostCallCodec.encodeEntityLootTable(out, outCap, key.identifier().toString());
    }

    // in: player_id:u32, dim:i32, x:i32, y:i32, z:i32 (20 B)
    // out: 0:u8 (1 B, absent/denied) | 1:u8, len:u32, utf8[len] (5 + len B, len <= 120)
    private static int hcCommandBlockPreview(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.COMMAND_BLOCK_PREVIEW_REQ_WIRE_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        MinecraftServer srv = ad.server();
        int playerId = HostCallCodec.getLe32(in, 0);
        ServerPlayer sp = resolveLiveServerPlayer(srv, playerId);
        if (!canUseGameMasterBlocks(sp)) {
            out[0] = 0;
            return 1;
        }
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        ServerLevel sl = ad.levelForDim(dim);
        return encodeCommandBlockPreviewFor(sp, sl, new BlockPos(x, y, z), out, outCap);
    }

    /**
     * Evaluates and encodes a bounded plain preview of a loaded {@link CommandBlockEntity}'s
     * command string for {@code sp}, re-checking {@link Player#canUseGameMasterBlocks()},
     * dimension, bounds, reach, and loaded chunk.
     */
    static int encodeCommandBlockPreviewFor(ServerPlayer sp, ServerLevel sl, BlockPos pos, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (sp == null || sp.isRemoved() || sp.hasDisconnected() || !canUseGameMasterBlocks(sp)
            || sl == null || pos == null || sp.level() != sl
            || !sl.isInWorldBounds(pos) || !isWithinDebugBlockReach(sp, pos)) {
            out[0] = 0;
            return 1;
        }
        BlockEntity be = resolveLoadedSingleBlockEntity(sl, pos);
        if (!(be instanceof CommandBlockEntity cbe)) {
            out[0] = 0;
            return 1;
        }
        BaseCommandBlock cb = cbe.getCommandBlock();
        if (cb == null) {
            out[0] = 0;
            return 1;
        }
        return HostCallCodec.encodeCommandBlockPreview(out, outCap, cb.getCommand());
    }

    // in: entity:u64 (8 B)
    // out: 0:u8 (1 B, absent) | 1:u8, pending:u8 (2 B, 0 | 1)
    private static int hcEntityHasPendingLoot(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.ENTITY_HAS_PENDING_LOOT_REQ_WIRE_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        long rawId = HostCallCodec.getLe64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || lowId == 0 || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
            out[0] = 0;
            return 1;
        }
        Entity target = ad.resolveTargetEntity(srv, rawId, lowId);
        if (target == null || !(target.level() instanceof ServerLevel sl)
            || sl.getEntity(target.getId()) != target) {
            out[0] = 0;
            return 1;
        }
        return encodeEntityHasPendingLootFor(target, out, outCap);
    }

    /**
     * Evaluates and encodes {@code ContainerEntity.getContainerLootTable() != null} for a loaded,
     * non-removed server-side {@link ContainerEntity} without exposing the loot table ID or seed,
     * unpacking loot, or accessing backing item slots. Not gated on {@code COMMANDS_GAMEMASTER}.
     */
    static int encodeEntityHasPendingLootFor(Entity target, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (target == null || target.isRemoved()
            || !(target.level() instanceof ServerLevel sl)
            || !(target instanceof ContainerEntity ce)) {
            out[0] = 0;
            return 1;
        }
        BlockPos bp = target.blockPosition();
        if (bp == null) {
            out[0] = 0;
            return 1;
        }
        LevelChunk chunk = sl.getChunkSource().getChunkNow(bp.getX() >> 4, bp.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        return HostCallCodec.encodeEntityHasPendingLoot(out, outCap, ce.getContainerLootTable() != null);
    }
}
