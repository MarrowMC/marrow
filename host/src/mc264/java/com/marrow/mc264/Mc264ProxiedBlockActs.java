package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ServerPolicyCodec;
import com.marrow.hostcore.WorldEventGate;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ArmorStandItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BoatItem;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.DoubleHighBlockItem;
import net.minecraft.world.item.EndCrystalItem;
import net.minecraft.world.item.EnderEyeItem;
import net.minecraft.world.item.FireChargeItem;
import net.minecraft.world.item.FireworkRocketItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.HangingEntityItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.LeadItem;
import net.minecraft.world.item.MinecartItem;
import net.minecraft.world.item.ScaffoldingBlockItem;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Deferred real-player proxied block actions against registered {@link Mc264PosedSpaceRegistry}
 * regions ({@link ServerPolicyCodec#SYNC_OP_PLAYER_ACT_BLOCK_PROXIED} and
 * {@link ServerPolicyCodec#SYNC_OP_PLAYER_ACT_BLOCK_PROXIED_TAKE}).
 *
 * <p>Actions are queued inside native dispatch and drained strictly outside
 * {@code nativeDispatchDepth > 0} on the server thread under a scoped {@code ProxiedActorScope}
 * without ever moving the real {@link ServerPlayer} out of {@code world_dim}. Drops and XP orbs
 * spawned into {@code targetLevel} during a proxied break are redirected to {@code T(dropPos)} in
 * {@code world_dim} with velocity rotated by {@code R(q)}.
 *
 * <p>Queue and validator helpers avoid touching Minecraft {@code <clinit>} so unit tests run
 * cleanly on compile-only classpaths.
 */
public final class Mc264ProxiedBlockActs {
    /** Subclass binding {@link UseOnContext#getLevel()} to {@code targetLevel} without reflection. */
    private static final class ProxiedUseOnContext extends UseOnContext {
        ProxiedUseOnContext(
            Level targetLevel,
            Player player,
            InteractionHand hand,
            ItemStack stack,
            BlockHitResult hit
        ) {
            super(targetLevel, player, hand, stack, hit);
        }
    }

    /** Active server-thread scope while draining one proxied block action. */
    private static final class ActiveProxiedScope {
        final Mc264PosedSpaceRegistry.PosedSpace space;
        final ServerLevel worldLevel;
        final ServerLevel targetLevel;
        final int playerId;
        boolean redirectDrops;
        final boolean suppressDrops;

        ActiveProxiedScope(
            Mc264PosedSpaceRegistry.PosedSpace space,
            ServerLevel worldLevel,
            ServerLevel targetLevel,
            int playerId,
            boolean redirectDrops,
            boolean suppressDrops
        ) {
            this.space = space;
            this.worldLevel = worldLevel;
            this.targetLevel = targetLevel;
            this.playerId = playerId;
            this.redirectDrops = redirectDrops;
            this.suppressDrops = suppressDrops;
        }
    }

    private static final ThreadLocal<ActiveProxiedScope> ACTIVE_SCOPE = new ThreadLocal<>();
    private static volatile boolean dropRedirectActive;
    private static volatile boolean crossDimTriggerSuppressActive;
    private static final double DROP_SCOPE_MARGIN = 1.5d;

    /** One queued deferred proxied block action entry. */
    record DeferredProxiedEntry(
        int ticket,
        int ownerSlot,
        UUID playerUuid,
        int spaceId,
        int playerId,
        int x,
        int y,
        int z,
        int kind,
        int face,
        int itemSlot,
        int flags,
        float u,
        float v,
        float w,
        float localYaw,
        float localPitch,
        int depth
    ) {}

    private record CompletedProxiedEntry(int ownerSlot, byte[] result20, long completedTick) {}

    /**
     * Bounded, pure-Java FIFO queue and once-only result store for deferred proxied block actions.
     * Triggers zero Minecraft class initializers.
     */
    static final class DeferredProxiedActQueue {
        private final ArrayDeque<DeferredProxiedEntry> pending = new ArrayDeque<>();
        private final LinkedHashMap<Integer, CompletedProxiedEntry> completed = new LinkedHashMap<>();
        private volatile boolean hasPending;
        private int inFlightTicket;
        private int inFlightOwnerSlot = -1;
        private int clearedInFlightTicket;
        private int nextTicket = 1;
        private long epoch = 1L;
        private boolean draining;

        boolean hasPendingFast() {
            return hasPending;
        }

        synchronized long epoch() {
            return epoch;
        }

        synchronized boolean isDraining() {
            return draining;
        }

        synchronized void setDraining(boolean v) {
            draining = v;
        }

        synchronized boolean isEmpty() {
            return pending.isEmpty();
        }

        synchronized int pendingSize() {
            return pending.size();
        }

        synchronized int completedSize() {
            return completed.size();
        }

        /**
         * Enqueues a validated proxied block action request. Returns a positive ticket ID on
         * success, or {@code -PROXIED_STATUS_DENIED} / {@code -PROXIED_STATUS_QUEUE_FULL} /
         * {@code -PROXIED_STATUS_INVALID}.
         */
        synchronized int enqueue(
            int ownerSlot,
            UUID playerUuid,
            int spaceId,
            int playerId,
            int x,
            int y,
            int z,
            int kind,
            int face,
            int itemSlot,
            int flags,
            float u,
            float v,
            float w,
            float localYaw,
            float localPitch,
            int parentDepth,
            long nowTick
        ) {
            pruneExpiredLocked(nowTick);
            if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
                || playerUuid == null || spaceId == 0 || playerId == 0 || parentDepth < 0) {
                return -ServerPolicyCodec.PROXIED_STATUS_INVALID;
            }
            if (parentDepth >= ServerPolicyCodec.PROXIED_ACT_MAX_DEPTH) {
                return -ServerPolicyCodec.PROXIED_STATUS_DENIED;
            }
            if (pending.size() >= ServerPolicyCodec.PROXIED_ACT_MAX_PENDING) {
                return -ServerPolicyCodec.PROXIED_STATUS_QUEUE_FULL;
            }
            int slotPending = 0;
            for (DeferredProxiedEntry e : pending) {
                if (e.ownerSlot == ownerSlot) {
                    slotPending++;
                }
            }
            if (slotPending >= ServerPolicyCodec.PROXIED_ACT_MAX_PENDING_PER_SLOT) {
                return -ServerPolicyCodec.PROXIED_STATUS_QUEUE_FULL;
            }
            int ticket = nextTicket;
            nextTicket = (ticket == Integer.MAX_VALUE) ? 1 : (ticket + 1);
            pending.addLast(new DeferredProxiedEntry(
                ticket, ownerSlot, playerUuid, spaceId, playerId,
                x, y, z, kind, face, itemSlot, flags, u, v, w, localYaw, localPitch,
                parentDepth + 1
            ));
            hasPending = true;
            return ticket;
        }

        synchronized DeferredProxiedEntry poll() {
            DeferredProxiedEntry e = pending.pollFirst();
            hasPending = !pending.isEmpty();
            clearedInFlightTicket = 0;
            if (e != null) {
                inFlightTicket = e.ticket;
                inFlightOwnerSlot = e.ownerSlot;
            } else {
                inFlightTicket = 0;
                inFlightOwnerSlot = -1;
            }
            return e;
        }

        synchronized void clearInFlight(int ticket) {
            if (inFlightTicket == ticket) {
                inFlightTicket = 0;
                inFlightOwnerSlot = -1;
            }
            if (clearedInFlightTicket == ticket) {
                clearedInFlightTicket = 0;
            }
        }

        synchronized void complete(
            int ticket,
            int ownerSlot,
            int status,
            boolean consumed,
            int resultStateId,
            int rx,
            int ry,
            int rz,
            long nowTick
        ) {
            complete(epoch, ticket, ownerSlot, status, consumed, resultStateId, rx, ry, rz, nowTick);
        }

        synchronized void complete(
            long expectedEpoch,
            int ticket,
            int ownerSlot,
            int status,
            boolean consumed,
            int resultStateId,
            int rx,
            int ry,
            int rz,
            long nowTick
        ) {
            if (inFlightTicket == ticket) {
                inFlightTicket = 0;
                inFlightOwnerSlot = -1;
            }
            if (clearedInFlightTicket == ticket) {
                clearedInFlightTicket = 0;
                return;
            }
            if (expectedEpoch != epoch) {
                return;
            }
            pruneExpiredLocked(nowTick);
            if (ticket <= 0 || completed.containsKey(Integer.valueOf(ticket))) {
                return;
            }
            byte[] res = new byte[ServerPolicyCodec.PROXIED_ACT_RESULT_BYTES];
            writeResult(res, status, consumed, resultStateId, rx, ry, rz);
            int slotCompleted = 0;
            for (CompletedProxiedEntry ce : completed.values()) {
                if (ce.ownerSlot == ownerSlot) {
                    slotCompleted++;
                }
            }
            // Enforce per-slot completed cap by evicting only this slot's oldest entry so one
            // noisy mod slot can never evict another slot's unread results.
            while (slotCompleted >= ServerPolicyCodec.PROXIED_ACT_MAX_COMPLETED_PER_SLOT) {
                Iterator<Map.Entry<Integer, CompletedProxiedEntry>> it = completed.entrySet().iterator();
                boolean evicted = false;
                while (it.hasNext()) {
                    if (it.next().getValue().ownerSlot == ownerSlot) {
                        it.remove();
                        slotCompleted--;
                        evicted = true;
                        break;
                    }
                }
                if (!evicted) {
                    break;
                }
            }
            if (completed.size() >= ServerPolicyCodec.PROXIED_ACT_MAX_COMPLETED) {
                // Global cap reached despite per-slot bounds: drop oldest from this slot if any,
                // else oldest overall.
                Iterator<Map.Entry<Integer, CompletedProxiedEntry>> it = completed.entrySet().iterator();
                boolean evictedSame = false;
                while (it.hasNext()) {
                    if (it.next().getValue().ownerSlot == ownerSlot) {
                        it.remove();
                        evictedSame = true;
                        break;
                    }
                }
                if (!evictedSame && !completed.isEmpty()) {
                    Iterator<Integer> git = completed.keySet().iterator();
                    if (git.hasNext()) {
                        git.next();
                        git.remove();
                    }
                }
            }
            completed.put(Integer.valueOf(ticket), new CompletedProxiedEntry(ownerSlot, res, nowTick));
        }

        synchronized int take(int ownerSlot, int ticket, byte[] out, int outCap, long nowTick) {
            if (out == null || outCap < ServerPolicyCodec.PROXIED_ACT_RESULT_BYTES || out.length < outCap) {
                return HostCallCodec.HC_ERR_TOO_SMALL;
            }
            pruneExpiredLocked(nowTick);
            if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || ticket <= 0) {
                return writeResult(out, ServerPolicyCodec.PROXIED_STATUS_INVALID, false, 0, 0, 0, 0);
            }
            if (inFlightTicket == ticket) {
                if (inFlightOwnerSlot != ownerSlot) {
                    return writeResult(out, ServerPolicyCodec.PROXIED_STATUS_INVALID, false, 0, 0, 0, 0);
                }
                return writeResult(out, ServerPolicyCodec.PROXIED_STATUS_PENDING, false, 0, 0, 0, 0);
            }
            for (DeferredProxiedEntry e : pending) {
                if (e.ticket == ticket) {
                    if (e.ownerSlot != ownerSlot) {
                        return writeResult(out, ServerPolicyCodec.PROXIED_STATUS_INVALID, false, 0, 0, 0, 0);
                    }
                    return writeResult(out, ServerPolicyCodec.PROXIED_STATUS_PENDING, false, 0, 0, 0, 0);
                }
            }
            CompletedProxiedEntry peek = completed.get(Integer.valueOf(ticket));
            if (peek == null || peek.ownerSlot != ownerSlot) {
                return writeResult(out, ServerPolicyCodec.PROXIED_STATUS_INVALID, false, 0, 0, 0, 0);
            }
            completed.remove(Integer.valueOf(ticket));
            System.arraycopy(peek.result20, 0, out, 0, ServerPolicyCodec.PROXIED_ACT_RESULT_BYTES);
            return ServerPolicyCodec.PROXIED_ACT_RESULT_BYTES;
        }

        synchronized int removeForPlayer(UUID playerUuid, long nowTick) {
            if (playerUuid == null || pending.isEmpty()) {
                return 0;
            }
            int removed = 0;
            Iterator<DeferredProxiedEntry> it = pending.iterator();
            while (it.hasNext()) {
                DeferredProxiedEntry e = it.next();
                if (playerUuid.equals(e.playerUuid)) {
                    it.remove();
                    complete(epoch, e.ticket, e.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
                    removed++;
                }
            }
            hasPending = !pending.isEmpty();
            return removed;
        }

        synchronized int clearSlot(int ownerSlot) {
            if (ownerSlot < 0) {
                return 0;
            }
            int removed = 0;
            if (inFlightTicket != 0 && inFlightOwnerSlot == ownerSlot) {
                clearedInFlightTicket = inFlightTicket;
                inFlightTicket = 0;
                inFlightOwnerSlot = -1;
                removed++;
            }
            Iterator<DeferredProxiedEntry> pit = pending.iterator();
            while (pit.hasNext()) {
                if (pit.next().ownerSlot == ownerSlot) {
                    pit.remove();
                    removed++;
                }
            }
            hasPending = !pending.isEmpty();
            Iterator<Map.Entry<Integer, CompletedProxiedEntry>> cit = completed.entrySet().iterator();
            while (cit.hasNext()) {
                if (cit.next().getValue().ownerSlot == ownerSlot) {
                    cit.remove();
                    removed++;
                }
            }
            return removed;
        }

        synchronized void clear() {
            pending.clear();
            hasPending = false;
            inFlightTicket = 0;
            inFlightOwnerSlot = -1;
            clearedInFlightTicket = 0;
            completed.clear();
            draining = false;
            epoch++;
        }

        private void pruneExpiredLocked(long nowTick) {
            if (completed.isEmpty()) {
                return;
            }
            Iterator<Map.Entry<Integer, CompletedProxiedEntry>> it = completed.entrySet().iterator();
            while (it.hasNext()) {
                CompletedProxiedEntry e = it.next().getValue();
                if (nowTick - e.completedTick > ServerPolicyCodec.PROXIED_ACT_RESULT_TTL_TICKS) {
                    it.remove();
                } else {
                    break;
                }
            }
        }
    }

    private static final DeferredProxiedActQueue QUEUE = new DeferredProxiedActQueue();
    private static volatile boolean drainScheduled;

    private Mc264ProxiedBlockActs() {}

    /** Pure validation of a 52-byte {@link ServerPolicyCodec#SYNC_OP_PLAYER_ACT_BLOCK_PROXIED} request. */
    static boolean isValidReqBytes(byte[] in, int inLen) {
        if (in == null || inLen != ServerPolicyCodec.PROXIED_ACT_HC_REQ_BYTES || in.length < inLen) {
            return false;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int spaceId = HostCallCodec.getLe32(in, 4);
        int playerId = HostCallCodec.getLe32(in, 8);
        int kind = in[24] & 0xFF;
        int face = in[25] & 0xFF;
        int itemSlot = HostCallCodec.getLe16(in, 26);
        int flags = HostCallCodec.getLe32(in, 28);
        float u = Float.intBitsToFloat(HostCallCodec.getLe32(in, 32));
        float v = Float.intBitsToFloat(HostCallCodec.getLe32(in, 36));
        float w = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float localYaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        float localPitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 48));
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || spaceId == 0 || playerId == 0) {
            return false;
        }
        if (kind < ServerPolicyCodec.PROXIED_ACT_USE_BLOCK || kind > ServerPolicyCodec.PROXIED_ACT_ATTACK_BLOCK) {
            return false;
        }
        if (face < 0 || face > 5) {
            return false;
        }
        if (!ServerPolicyCodec.isValidProxiedItemSlot(itemSlot)) {
            return false;
        }
        if ((flags & ~ServerPolicyCodec.PROXIED_FLAGS_MASK) != 0) {
            return false;
        }
        if (!Float.isFinite(u) || u < 0.0f || u > 1.0f
            || !Float.isFinite(v) || v < 0.0f || v > 1.0f
            || !Float.isFinite(w) || w < 0.0f || w > 1.0f) {
            return false;
        }
        boolean yawNaN = Float.isNaN(localYaw);
        boolean pitchNaN = Float.isNaN(localPitch);
        if (yawNaN != pitchNaN) {
            return false;
        }
        if (!yawNaN && (!Float.isFinite(localYaw) || !Float.isFinite(localPitch)
            || localPitch < -90.0f || localPitch > 90.0f)) {
            return false;
        }
        return true;
    }

    static int writeSubmit(byte[] out, int ticket, int status) {
        HostCallCodec.putLe32(out, 0, ticket);
        out[4] = (byte) status;
        out[5] = 0;
        out[6] = 0;
        out[7] = 0;
        return ServerPolicyCodec.PROXIED_ACT_SUBMIT_BYTES;
    }

    static int writeResult(byte[] out, int status, boolean consumed, int stateId, int rx, int ry, int rz) {
        out[0] = (byte) status;
        out[1] = (byte) (consumed ? 1 : 0);
        out[2] = 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, stateId);
        HostCallCodec.putLe32(out, 8, rx);
        HostCallCodec.putLe32(out, 12, ry);
        HostCallCodec.putLe32(out, 16, rz);
        return ServerPolicyCodec.PROXIED_ACT_RESULT_BYTES;
    }

    /** Clears all queued and completed proxied block actions owned by {@code ownerSlot}. */
    static void clearSlot(int ownerSlot) {
        QUEUE.clearSlot(ownerSlot);
    }

    /** Drops any pending proxied actions targeting {@code playerUuid} when that player disconnects. */
    static void removeForPlayer(UUID playerUuid, long nowTick) {
        QUEUE.removeForPlayer(playerUuid, nowTick);
    }

    /** Returns {@code true} when proxied action {@code kind} should redirect spawned drops/XP into {@code world_dim}. */
    static boolean shouldRedirectDrops(int kind) {
        return kind == ServerPolicyCodec.PROXIED_ACT_BREAK_BLOCK
            || kind == ServerPolicyCodec.PROXIED_ACT_USE_BLOCK
            || kind == ServerPolicyCodec.PROXIED_ACT_PLACE_BLOCK;
    }

    /** Pure bounds check used by both {@code runPlaceBlock} and {@code runUseBlock} before placing a {@code BlockItem}. */
    static boolean isPlacementWithinSpace(Mc264PosedSpaceRegistry.PosedSpace space, int x, int y, int z) {
        return space != null && space.containsBlock(space.srcDim, x, y, z);
    }

    /** Clears all queued and completed proxied block actions on world unload or server stop. */
    static void clearAll() {
        QUEUE.clear();
        drainScheduled = false;
        ACTIVE_SCOPE.remove();
        dropRedirectActive = false;
        crossDimTriggerSuppressActive = false;
    }

    /**
     * Zero-tax HEAD veto hook for {@code ItemUsedOnLocationTrigger.trigger} preventing vanilla
     * {@code BlockItem.place} / {@code FlintAndSteelItem} / {@code HoneycombItem} / {@code ShearsItem} /
     * {@code BucketItem} from evaluating advancements or synchronously loading chunks in
     * {@code worldLevel} at {@code srcPos} during cross-dimension proxied actions.
     */
    public static boolean shouldSuppressCrossDimLocationTrigger(ServerPlayer sp) {
        if (!crossDimTriggerSuppressActive || sp == null) {
            return false;
        }
        ActiveProxiedScope scope = ACTIVE_SCOPE.get();
        return scope != null
            && scope.worldLevel != scope.targetLevel
            && sp.getId() == scope.playerId
            && sp.level() == scope.worldLevel;
    }

    /**
     * Redirects {@link ItemEntity} and {@link ExperienceOrb} spawns added to {@code targetLevel}
     * within {@code scope.space} bounds while a proxied block break or use is running into
     * {@code worldLevel} at {@code T(dropPos)} with velocity rotated by {@code R(q)}. Returns
     * {@code true} only when suppressed or successfully added to {@code worldLevel} (vetoing the
     * original {@code targetLevel} spawn without silent loss).
     */
    static boolean maybeRedirectProxiedDrop(Entity entity) {
        if (!dropRedirectActive || entity == null) {
            return false;
        }
        ActiveProxiedScope scope = ACTIVE_SCOPE.get();
        if (scope == null || !scope.redirectDrops || entity.level() != scope.targetLevel) {
            return false;
        }
        if (!(entity instanceof ItemEntity) && !(entity instanceof ExperienceOrb)) {
            return false;
        }
        Mc264PosedSpaceRegistry.PosedSpace space = scope.space;
        double ex = entity.getX();
        double ey = entity.getY();
        double ez = entity.getZ();
        if (!Double.isFinite(ex) || !Double.isFinite(ey) || !Double.isFinite(ez)) {
            return false;
        }
        // Only intercept drops spawned inside/immediately adjacent to the active posed space so
        // unrelated drops in same-dimension spaces (e.g. sp.drop(), death loot) are never warped or deleted.
        if (ex < space.minX - DROP_SCOPE_MARGIN || ex > space.maxX + 1.0d + DROP_SCOPE_MARGIN
            || ey < space.minY - DROP_SCOPE_MARGIN || ey > space.maxY + 1.0d + DROP_SCOPE_MARGIN
            || ez < space.minZ - DROP_SCOPE_MARGIN || ez > space.maxZ + 1.0d + DROP_SCOPE_MARGIN) {
            return false;
        }
        if (scope.suppressDrops) {
            return true;
        }
        double wx = space.srcToWorldX(ex, ey, ez);
        double wy = space.srcToWorldY(ex, ey, ez);
        double wz = space.srcToWorldZ(ex, ey, ez);
        Vec3 vel = entity.getDeltaMovement();
        double vx = space.rotateVecToWorldX(vel.x, vel.y, vel.z);
        double vy = space.rotateVecToWorldY(vel.x, vel.y, vel.z);
        double vz = space.rotateVecToWorldZ(vel.x, vel.y, vel.z);
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)
            || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
            return false;
        }
        BlockPos worldPos = BlockPos.containing(wx, wy, wz);
        if (!scope.worldLevel.isInWorldBounds(worldPos)
            || !scope.worldLevel.getWorldBorder().isWithinBounds(wx, wz)
            || scope.worldLevel.getChunkSource().getChunkNow(Mth.floor(wx) >> 4, Mth.floor(wz) >> 4) == null) {
            return false;
        }
        scope.redirectDrops = false;
        try {
            if (entity instanceof ItemEntity ie) {
                ItemStack stack = ie.getItem();
                if (stack == null || stack.isEmpty()) {
                    return false;
                }
                ItemEntity worldDrop = new ItemEntity(scope.worldLevel, wx, wy, wz, stack.copy(), vx, vy, vz);
                worldDrop.restoreFrom(ie);
                worldDrop.setUUID(UUID.randomUUID());
                worldDrop.setPos(wx, wy, wz);
                worldDrop.setOldPosAndRot();
                worldDrop.setDeltaMovement(vx, vy, vz);
                worldDrop.setItem(stack.copy());
                return scope.worldLevel.addFreshEntity(worldDrop);
            } else if (entity instanceof ExperienceOrb orb) {
                int value = orb.getValue();
                if (value <= 0) {
                    return false;
                }
                ExperienceOrb worldOrb = new ExperienceOrb(
                    scope.worldLevel,
                    new Vec3(wx, wy, wz),
                    new Vec3(vx, vy, vz),
                    value
                );
                return scope.worldLevel.addFreshEntity(worldOrb);
            }
            return false;
        } finally {
            scope.redirectDrops = true;
        }
    }

    // -----------------------------------------------------------------------
    // ServerPolicyCodec sync-call handlers (995..996)
    // -----------------------------------------------------------------------

    static int hcActBlockProxied(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < ServerPolicyCodec.PROXIED_ACT_SUBMIT_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (!isValidReqBytes(in, inLen)) {
            return writeSubmit(out, 0, ServerPolicyCodec.PROXIED_STATUS_INVALID);
        }
        if (ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return writeSubmit(out, 0, ServerPolicyCodec.PROXIED_STATUS_INVALID);
        }
        MinecraftServer srv = ad.server();
        HostCoreRuntime rt = ad.runtime();
        if (srv == null || !srv.isSameThread() || rt == null || rt.isShutdown()) {
            return writeSubmit(out, 0, ServerPolicyCodec.PROXIED_STATUS_INVALID);
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int spaceId = HostCallCodec.getLe32(in, 4);
        int playerId = HostCallCodec.getLe32(in, 8);
        int x = HostCallCodec.getLe32(in, 12);
        int y = HostCallCodec.getLe32(in, 16);
        int z = HostCallCodec.getLe32(in, 20);
        int kind = in[24] & 0xFF;
        int face = in[25] & 0xFF;
        int itemSlot = HostCallCodec.getLe16(in, 26);
        int flags = HostCallCodec.getLe32(in, 28);
        float u = Float.intBitsToFloat(HostCallCodec.getLe32(in, 32));
        float v = Float.intBitsToFloat(HostCallCodec.getLe32(in, 36));
        float w = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float localYaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        float localPitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 48));

        Mc264PosedSpaceRegistry.PosedSpace space = Mc264PosedSpaceRegistry.SERVER.findById(spaceId);
        if (space == null) {
            return writeSubmit(out, 0, ServerPolicyCodec.PROXIED_STATUS_DENIED);
        }
        if (space.ownerSlot != ownerSlot && !space.allowsExternalProxiedActs()) {
            return writeSubmit(out, 0, ServerPolicyCodec.PROXIED_STATUS_DENIED);
        }
        if (!space.containsBlock(space.srcDim, x, y, z)) {
            return writeSubmit(out, 0, ServerPolicyCodec.PROXIED_STATUS_DENIED);
        }
        ServerPlayer sp = ad.findServerPlayerOnThread(playerId);
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.hasDisconnected()
            || sp.connection == null || sp.gameMode == null || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return writeSubmit(out, 0, ServerPolicyCodec.PROXIED_STATUS_DENIED);
        }
        if (Mc264Adapter.dimensionId(sp.level()) != space.worldDim) {
            return writeSubmit(out, 0, ServerPolicyCodec.PROXIED_STATUS_DENIED);
        }
        int parentDepth = rt.proxiedActionDepth();
        long nowTick = Integer.toUnsignedLong(srv.getTickCount());
        int ticket = QUEUE.enqueue(
            ownerSlot, sp.getUUID(), spaceId, playerId,
            x, y, z, kind, face, itemSlot, flags, u, v, w, localYaw, localPitch,
            parentDepth, nowTick
        );
        if (ticket <= 0) {
            return writeSubmit(out, 0, -ticket);
        }
        if (!drainScheduled) {
            drainScheduled = true;
            final long scheduledEpoch = QUEUE.epoch();
            rt.deferPostDispatch(() -> {
                if (QUEUE.epoch() == scheduledEpoch) {
                    drainDeferredProxiedActs(srv, ad);
                }
            });
        }
        return writeSubmit(out, ticket, ServerPolicyCodec.PROXIED_STATUS_PENDING);
    }

    static int hcActBlockProxiedTake(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < ServerPolicyCodec.PROXIED_ACT_RESULT_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != ServerPolicyCodec.PROXIED_ACT_TAKE_HC_REQ_BYTES || in.length < inLen) {
            return writeResult(out, ServerPolicyCodec.PROXIED_STATUS_INVALID, false, 0, 0, 0, 0);
        }
        if (ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return writeResult(out, ServerPolicyCodec.PROXIED_STATUS_INVALID, false, 0, 0, 0, 0);
        }
        MinecraftServer srv = ad.server();
        HostCoreRuntime rt = ad.runtime();
        if (srv == null || !srv.isSameThread() || rt == null || rt.isShutdown()) {
            return writeResult(out, ServerPolicyCodec.PROXIED_STATUS_INVALID, false, 0, 0, 0, 0);
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int ticket = HostCallCodec.getLe32(in, 4);
        long nowTick = Integer.toUnsignedLong(srv.getTickCount());
        return QUEUE.take(ownerSlot, ticket, out, outCap, nowTick);
    }

    // -----------------------------------------------------------------------
    // Post-dispatch / tick drain (strictly outside nativeDispatchDepth > 0)
    // -----------------------------------------------------------------------

    static int drainDeferredProxiedActs(MinecraftServer srv, Mc264Adapter ad) {
        if (!QUEUE.hasPendingFast()) {
            drainScheduled = false;
            return 0;
        }
        if (ad != null && ad.isServerStoppingOrStopped()) {
            clearAll();
            return 0;
        }
        if (srv == null || !srv.isSameThread() || ad == null || Mc264StagedChunkGen.isInChunkGen(ad)) {
            drainScheduled = false;
            return 0;
        }
        MinecraftServer boundSrv = ad.server();
        if (boundSrv != null && boundSrv != srv) {
            drainScheduled = false;
            return 0;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isShutdown()) {
            clearAll();
            return 0;
        }
        if (rt.isInHostCall() || rt.isInNativeDispatch()) {
            drainScheduled = false;
            return 0;
        }
        if (QUEUE.isDraining()) {
            drainScheduled = false;
            return 0;
        }
        drainScheduled = false;
        if (QUEUE.isEmpty()) {
            return 0;
        }
        long startEpoch = QUEUE.epoch();
        long nowTick = Integer.toUnsignedLong(srv.getTickCount());
        QUEUE.setDraining(true);
        int processed = 0;
        try {
            while (processed < ServerPolicyCodec.PROXIED_ACT_MAX_PER_DRAIN) {
                if (ad.isServerStoppingOrStopped() || rt.isShutdown() || QUEUE.epoch() != startEpoch) {
                    break;
                }
                DeferredProxiedEntry entry = QUEUE.poll();
                if (entry == null) {
                    break;
                }
                processed++;
                try {
                    executeEntry(srv, ad, rt, entry, startEpoch, nowTick);
                } finally {
                    QUEUE.clearInFlight(entry.ticket);
                }
            }
        } finally {
            QUEUE.setDraining(false);
        }
        // Remaining queued entries (beyond PROXIED_ACT_MAX_PER_DRAIN) wait for the next tick's
        // Mc264Adapter.onServerTickAfter drain instead of re-entering deferPostDispatch in the same tick.
        return processed;
    }

    private static boolean isWorldTransformPosAllowed(
        MinecraftServer srv,
        Mc264PosedSpaceRegistry.PosedSpace space,
        ServerLevel worldLevel,
        ServerPlayer sp,
        BlockPos srcPos
    ) {
        double wx = space.srcToWorldX(srcPos.getX() + 0.5d, srcPos.getY() + 0.5d, srcPos.getZ() + 0.5d);
        double wy = space.srcToWorldY(srcPos.getX() + 0.5d, srcPos.getY() + 0.5d, srcPos.getZ() + 0.5d);
        double wz = space.srcToWorldZ(srcPos.getX() + 0.5d, srcPos.getY() + 0.5d, srcPos.getZ() + 0.5d);
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)) {
            return false;
        }
        BlockPos worldPos = BlockPos.containing(wx, wy, wz);
        return worldLevel.getWorldBorder().isWithinBounds(wx, wz)
            && !srv.isUnderSpawnProtection(worldLevel, worldPos, sp);
    }

    private static boolean isPlayerStillValidForProxiedAct(
        ServerPlayer sp,
        ServerLevel worldLevel,
        int expectedPlayerId,
        GameType expectedGt
    ) {
        return sp != null
            && !sp.isRemoved()
            && sp.isAlive()
            && !sp.hasDisconnected()
            && sp.connection != null
            && sp.gameMode != null
            && sp.getId() == expectedPlayerId
            && sp.level() == worldLevel
            && sp.gameMode.getGameModeForPlayer() == expectedGt;
    }

    private static void executeEntry(
        MinecraftServer srv,
        Mc264Adapter ad,
        HostCoreRuntime rt,
        DeferredProxiedEntry entry,
        long startEpoch,
        long nowTick
    ) {
        Mc264PosedSpaceRegistry.PosedSpace space = Mc264PosedSpaceRegistry.SERVER.findById(entry.spaceId);
        if (space == null) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        if (space.ownerSlot != entry.ownerSlot && !space.allowsExternalProxiedActs()) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        if (!space.containsBlock(space.srcDim, entry.x, entry.y, entry.z)) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        PlayerList pl = srv.getPlayerList();
        ServerPlayer sp = pl != null ? pl.getPlayer(entry.playerUuid) : null;
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.hasDisconnected()
            || sp.connection == null || sp.gameMode == null
            || sp.getId() != entry.playerId || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        ServerLevel worldLevel = sp.level();
        if (worldLevel == null || Mc264Adapter.dimensionId(worldLevel) != space.worldDim) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        ServerLevel targetLevel = ad.levelForDim(space.srcDim);
        if (targetLevel == null) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        if (entry.kind != ServerPolicyCodec.PROXIED_ACT_USE_BLOCK && sp.isSpectator()) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        BlockPos pos = new BlockPos(entry.x, entry.y, entry.z);
        if (!targetLevel.isInWorldBounds(pos) || !targetLevel.getWorldBorder().isWithinBounds(pos)) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        if (targetLevel.getChunkSource().getChunkNow(entry.x >> 4, entry.z >> 4) == null) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        if (!targetLevel.mayInteract(sp, pos) || srv.isUnderSpawnProtection(targetLevel, pos, sp)
            || !isWorldTransformPosAllowed(srv, space, worldLevel, sp, pos)) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        BlockState state = targetLevel.getBlockState(pos);
        if (Mc264FakePlayer.isOperatorOnlyBlock(targetLevel, pos, state)) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        Vec3 eye = sp.getEyePosition();
        boolean inReach = entry.kind == ServerPolicyCodec.PROXIED_ACT_BREAK_BLOCK
            ? space.isWithinProxiedBlockReach(eye.x, eye.y, eye.z, entry.x, entry.y, entry.z, sp.blockInteractionRange())
            : space.isWithinProxiedReach(
                eye.x, eye.y, eye.z,
                entry.x, entry.y, entry.z,
                entry.u, entry.v, entry.w,
                sp.blockInteractionRange()
            );
        if (!inReach) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }

        // Resolve hand and optional explicit inventory slot swap.
        Inventory inv = sp.getInventory();
        int selectedSlot = inv.getSelectedSlot();
        InteractionHand hand;
        int swappedSlot = -1;
        ItemStack activeStack;
        if (entry.itemSlot == ServerPolicyCodec.PROXIED_SLOT_HAND) {
            hand = (entry.flags & ServerPolicyCodec.PROXIED_FLAG_OFFHAND) != 0
                ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            activeStack = sp.getItemInHand(hand);
        } else if (entry.itemSlot == 40) {
            hand = InteractionHand.OFF_HAND;
            activeStack = sp.getOffhandItem();
        } else {
            hand = InteractionHand.MAIN_HAND;
            activeStack = inv.getItem(entry.itemSlot);
            if (entry.itemSlot != selectedSlot) {
                swappedSlot = entry.itemSlot;
            }
        }
        boolean isBreakOrAttack = entry.kind == ServerPolicyCodec.PROXIED_ACT_BREAK_BLOCK
            || entry.kind == ServerPolicyCodec.PROXIED_ACT_ATTACK_BLOCK;
        if (isBreakOrAttack && hand == InteractionHand.OFF_HAND) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        if (activeStack != null && !activeStack.isEmpty()
            && Mc264FakePlayer.isOperatorOnlyItem(activeStack.getItem())) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
            return;
        }
        if (isBreakOrAttack) {
            ItemStack mainHand = swappedSlot >= 0 ? activeStack : sp.getMainHandItem();
            if (mainHand != null && !mainHand.isEmpty()
                && Mc264FakePlayer.isOperatorOnlyItem(mainHand.getItem())) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, 0, 0, 0, nowTick);
                return;
            }
        }

        double prevPosX = sp.getX();
        double prevPosY = sp.getY();
        double prevPosZ = sp.getZ();
        float prevYRot = sp.getYRot();
        float prevXRot = sp.getXRot();
        float prevYHeadRot = sp.getYHeadRot();
        float prevYRotO = sp.yRotO;
        float prevXRotO = sp.xRotO;
        boolean prevShift = sp.isShiftKeyDown();

        float localYaw;
        float localPitch;
        if (Float.isNaN(entry.localYaw)) {
            float[] derived = space.worldLookToSrc(prevYRot, prevXRot);
            localYaw = derived[0];
            localPitch = Math.clamp(derived[1], -90.0f, 90.0f);
        } else {
            localYaw = entry.localYaw;
            localPitch = Math.clamp(entry.localPitch, -90.0f, 90.0f);
        }
        boolean effSneak = (entry.flags & ServerPolicyCodec.PROXIED_FLAG_USE_LIVE_SNEAK) != 0
            ? prevShift
            : ((entry.flags & ServerPolicyCodec.PROXIED_FLAG_SNEAKING) != 0);

        boolean suppressDrops = entry.kind == ServerPolicyCodec.PROXIED_ACT_BREAK_BLOCK
            && (entry.flags & ServerPolicyCodec.PROXIED_FLAG_SUPPRESS_DROPS) != 0;
        boolean redirectDrops = shouldRedirectDrops(entry.kind);
        boolean suppressCrossDimTriggers = worldLevel != targetLevel;
        ActiveProxiedScope prevScope = ACTIVE_SCOPE.get();
        boolean prevDropRedirect = dropRedirectActive;
        boolean prevCrossDimSuppress = crossDimTriggerSuppressActive;
        ActiveProxiedScope scope = new ActiveProxiedScope(space, worldLevel, targetLevel, sp.getId(), redirectDrops, suppressDrops);

        boolean swapped = false;
        HostCoreRuntime.ProxiedActorSnapshot prevActor = null;
        boolean actorPushed = false;
        try {
            if (swappedSlot >= 0) {
                ItemStack sel = inv.getItem(selectedSlot);
                ItemStack target = inv.getItem(swappedSlot);
                inv.setItem(selectedSlot, target);
                inv.setItem(swappedSlot, sel);
                swapped = true;
            }
            sp.setYRot(localYaw);
            sp.setYHeadRot(localYaw);
            sp.setXRot(localPitch);
            sp.yRotO = localYaw;
            sp.xRotO = localPitch;
            sp.setShiftKeyDown(effSneak);

            ACTIVE_SCOPE.set(scope);
            if (redirectDrops) {
                dropRedirectActive = true;
            }
            if (suppressCrossDimTriggers) {
                crossDimTriggerSuppressActive = true;
            }
            prevActor = rt.pushProxiedActor(
                sp.getId(), space.spaceId, space.srcDim, localYaw, localPitch, true
            );
            actorPushed = true;
            rt.runAtProxiedActionDepth(entry.depth, () -> {
                try {
                    runKind(srv, ad, rt, space, sp, worldLevel, targetLevel, pos, entry, hand, startEpoch, nowTick);
                } catch (RuntimeException ex) {
                    rt.diagnostics().warn(
                        "PROXIED_ACT_THREW",
                        "player_act_block_proxied kind=" + entry.kind + " threw "
                            + ex.getClass().getSimpleName() + ": " + ex.getMessage()
                    );
                    QUEUE.complete(
                        startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED,
                        false, 0, entry.x, entry.y, entry.z, nowTick
                    );
                }
                return null;
            });
        } finally {
            if (actorPushed) {
                try {
                    rt.popProxiedActor(prevActor);
                } catch (RuntimeException ignored) {
                }
            }
            if (prevScope == null) {
                ACTIVE_SCOPE.remove();
            } else {
                ACTIVE_SCOPE.set(prevScope);
            }
            dropRedirectActive = prevDropRedirect;
            crossDimTriggerSuppressActive = prevCrossDimSuppress;

            try {
                // Only restore look/sneak if hooks did not teleport or change sp's dimension.
                boolean sameLocation = sp.level() == worldLevel
                    && sp.getId() == entry.playerId
                    && Math.abs(sp.getX() - prevPosX) < 1.0e-6d
                    && Math.abs(sp.getY() - prevPosY) < 1.0e-6d
                    && Math.abs(sp.getZ() - prevPosZ) < 1.0e-6d;
                if (sameLocation) {
                    sp.setYRot(prevYRot);
                    sp.setYHeadRot(prevYHeadRot);
                    sp.setXRot(prevXRot);
                    sp.yRotO = prevYRotO;
                    sp.xRotO = prevXRotO;
                }
                sp.setShiftKeyDown(prevShift);
            } catch (RuntimeException ignored) {
            }

            if (swapped) {
                try {
                    ItemStack afterHand = inv.getItem(selectedSlot);
                    ItemStack savedSel = inv.getItem(swappedSlot);
                    inv.setItem(selectedSlot, savedSel);
                    inv.setItem(swappedSlot, afterHand);
                } catch (RuntimeException ignored) {
                }
            }
            try {
                syncPlayerInventory(sp);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static void runKind(
        MinecraftServer srv,
        Mc264Adapter ad,
        HostCoreRuntime rt,
        Mc264PosedSpaceRegistry.PosedSpace space,
        ServerPlayer sp,
        ServerLevel worldLevel,
        ServerLevel targetLevel,
        BlockPos pos,
        DeferredProxiedEntry entry,
        InteractionHand hand,
        long startEpoch,
        long nowTick
    ) {
        Direction dir = Direction.from3DDataValue(entry.face);
        double cu = Math.clamp(entry.u, 0.0f, 1.0f);
        double cv = Math.clamp(entry.v, 0.0f, 1.0f);
        double cw = Math.clamp(entry.w, 0.0f, 1.0f);
        Vec3 hitLoc = new Vec3(pos.getX() + cu, pos.getY() + cv, pos.getZ() + cw);
        boolean inside = (entry.flags & ServerPolicyCodec.PROXIED_FLAG_INSIDE) != 0;
        BlockHitResult hit = new BlockHitResult(hitLoc, dir, pos, inside);
        GameType gt = sp.gameMode.getGameModeForPlayer();

        switch (entry.kind) {
            case ServerPolicyCodec.PROXIED_ACT_USE_BLOCK ->
                runUseBlock(srv, ad, rt, space, sp, worldLevel, targetLevel, pos, hit, hand, gt, entry, startEpoch, nowTick);
            case ServerPolicyCodec.PROXIED_ACT_PLACE_BLOCK ->
                runPlaceBlock(srv, ad, rt, space, sp, worldLevel, targetLevel, pos, dir, hit, hand, gt, entry, startEpoch, nowTick);
            case ServerPolicyCodec.PROXIED_ACT_BREAK_BLOCK ->
                runBreakBlock(ad, rt, sp, worldLevel, targetLevel, pos, gt, entry, startEpoch, nowTick);
            case ServerPolicyCodec.PROXIED_ACT_ATTACK_BLOCK ->
                runAttackBlock(ad, rt, sp, worldLevel, targetLevel, pos, dir, hitLoc, inside, gt, entry, startEpoch, nowTick);
            default ->
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_INVALID, false, 0, 0, 0, 0, nowTick);
        }
    }

    private static boolean isPlacementTargetAllowed(
        MinecraftServer srv,
        Mc264PosedSpaceRegistry.PosedSpace space,
        ServerLevel worldLevel,
        ServerLevel targetLevel,
        ServerPlayer sp,
        BlockPos placePos
    ) {
        if (!isPlacementWithinSpace(space, placePos.getX(), placePos.getY(), placePos.getZ())
            || !targetLevel.isInWorldBounds(placePos)
            || !targetLevel.getWorldBorder().isWithinBounds(placePos)
            || targetLevel.getChunkSource().getChunkNow(placePos.getX() >> 4, placePos.getZ() >> 4) == null
            || !targetLevel.mayInteract(sp, placePos)
            || srv.isUnderSpawnProtection(targetLevel, placePos, sp)
            || !isWorldTransformPosAllowed(srv, space, worldLevel, sp, placePos)) {
            return false;
        }
        return !Mc264FakePlayer.isOperatorOnlyBlock(targetLevel, placePos, targetLevel.getBlockState(placePos));
    }

    private static boolean isBoxWithinSpaceAndLoaded(
        MinecraftServer srv,
        Mc264PosedSpaceRegistry.PosedSpace space,
        ServerLevel worldLevel,
        ServerLevel targetLevel,
        ServerPlayer sp,
        int minX, int minY, int minZ,
        int maxX, int maxY, int maxZ
    ) {
        if (!isPlacementWithinSpace(space, minX, minY, minZ)
            || !isPlacementWithinSpace(space, maxX, maxY, maxZ)) {
            return false;
        }
        BlockPos minCorner = new BlockPos(minX, minY, minZ);
        BlockPos maxCorner = new BlockPos(maxX, maxY, maxZ);
        if (!targetLevel.isInWorldBounds(minCorner) || !targetLevel.isInWorldBounds(maxCorner)) {
            return false;
        }
        if (!targetLevel.getWorldBorder().isWithinBounds(minCorner)
            || !targetLevel.getWorldBorder().isWithinBounds(maxCorner)
            || !targetLevel.getWorldBorder().isWithinBounds(new BlockPos(minX, minY, maxZ))
            || !targetLevel.getWorldBorder().isWithinBounds(new BlockPos(maxX, minY, minZ))) {
            return false;
        }
        int midX = minX + ((maxX - minX) >> 1);
        int midY = minY + ((maxY - minY) >> 1);
        int midZ = minZ + ((maxZ - minZ) >> 1);
        if (srv.isUnderSpawnProtection(targetLevel, minCorner, sp)
            || srv.isUnderSpawnProtection(targetLevel, maxCorner, sp)
            || srv.isUnderSpawnProtection(targetLevel, new BlockPos(minX, minY, maxZ), sp)
            || srv.isUnderSpawnProtection(targetLevel, new BlockPos(maxX, minY, minZ), sp)
            || srv.isUnderSpawnProtection(targetLevel, new BlockPos(midX, midY, midZ), sp)) {
            return false;
        }
        int[] xs = { minX, maxX };
        int[] ys = { minY, maxY };
        int[] zs = { minZ, maxZ };
        for (int ix = 0; ix < 2; ix++) {
            for (int iy = 0; iy < 2; iy++) {
                for (int iz = 0; iz < 2; iz++) {
                    if (!isWorldTransformPosAllowed(srv, space, worldLevel, sp, new BlockPos(xs[ix], ys[iy], zs[iz]))) {
                        return false;
                    }
                }
            }
        }
        for (int cx = minX >> 4; cx <= (maxX >> 4); cx++) {
            for (int cz = minZ >> 4; cz <= (maxZ >> 4); cz++) {
                if (targetLevel.getChunkSource().getChunkNow(cx, cz) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Returns {@code true} if placing fire at {@code adj} could ignite a Nether portal frame
     * (whose {@code PortalShape} scans downward up to 21 blocks for {@code Blocks.OBSIDIAN}).
     */
    private static boolean mayIgniteNetherPortalOutsideSpace(
        Mc264PosedSpaceRegistry.PosedSpace space,
        ServerLevel targetLevel,
        BlockPos clickedPos,
        BlockPos adj
    ) {
        if (targetLevel.getBlockState(clickedPos).is(Blocks.OBSIDIAN)) {
            return true;
        }
        // Check all 6 immediate neighbors of adj for obsidian (catches wall/floor clicks adjacent to a frame).
        for (Direction d : Direction.values()) {
            BlockPos nb = adj.relative(d);
            if (!isPlacementWithinSpace(space, nb.getX(), nb.getY(), nb.getZ())
                || targetLevel.getChunkSource().getChunkNow(nb.getX() >> 4, nb.getZ() >> 4) == null) {
                return true;
            }
            if (targetLevel.getBlockState(nb).is(Blocks.OBSIDIAN)) {
                return true;
            }
        }
        // PortalShape scans straight down up to 21 blocks through empty/fire space looking for an obsidian floor.
        for (int dy = 1; dy <= 21; dy++) {
            BlockPos p = adj.below(dy);
            if (!isPlacementWithinSpace(space, p.getX(), p.getY(), p.getZ())
                || !targetLevel.isInWorldBounds(p)
                || targetLevel.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) == null) {
                return true;
            }
            BlockState st = targetLevel.getBlockState(p);
            if (st.is(Blocks.OBSIDIAN)) {
                return true;
            }
            if (!st.isAir() && !st.is(Blocks.FIRE)) {
                return false;
            }
        }
        return false;
    }

    /**
     * Validates that an item {@code useOn} (including {@code ScaffoldingBlockItem}, any
     * {@code BlockItem#updatePlacementContext} override, two-block {@code BlockItem}s, and
     * non-{@code BlockItem} block-mutating/entity-spawning items) stays strictly within
     * {@code space}'s {@code [min_pos, max_pos]} and loaded, interactable bounds.
     * Returns the resolved target {@link BlockPos} on success, or {@code null} when disallowed.
     */
    private static BlockPos validateProxiedItemUseTarget(
        MinecraftServer srv,
        Mc264PosedSpaceRegistry.PosedSpace space,
        ServerLevel worldLevel,
        ServerLevel targetLevel,
        ServerPlayer sp,
        InteractionHand hand,
        ItemStack cur,
        BlockHitResult hit
    ) {
        Item item = cur.getItem();
        if (item instanceof BlockItem blockItem) {
            BlockPlaceContext bpc = new BlockPlaceContext(new ProxiedUseOnContext(targetLevel, sp, hand, cur, hit));
            BlockPos placePos = bpc.getClickedPos();
            if (!isPlacementTargetAllowed(srv, space, worldLevel, targetLevel, sp, placePos)) {
                return null;
            }
            if (blockItem instanceof ScaffoldingBlockItem) {
                BlockState atPlace = targetLevel.getBlockState(placePos);
                if (atPlace.is(blockItem.getBlock())) {
                    Direction stepDir;
                    if (bpc.isSecondaryUseActive()) {
                        stepDir = bpc.isInside() ? bpc.getClickedFace().getOpposite() : bpc.getClickedFace();
                    } else {
                        stepDir = bpc.getClickedFace() == Direction.UP ? bpc.getHorizontalDirection() : Direction.UP;
                    }
                    if (stepDir.getAxis().isHorizontal()) {
                        BlockPos far = placePos.relative(stepDir, 7);
                        if (targetLevel.getChunkSource().getChunkNow(far.getX() >> 4, far.getZ() >> 4) == null) {
                            return null;
                        }
                    }
                }
            }
            BlockPlaceContext updated = blockItem.updatePlacementContext(bpc);
            if (updated == null) {
                return null;
            }
            placePos = updated.getClickedPos();
            if (!isPlacementTargetAllowed(srv, space, worldLevel, targetLevel, sp, placePos)) {
                return null;
            }
            if (blockItem.getBlock() instanceof AbstractBedBlock) {
                BlockPos headPos = placePos.relative(updated.getHorizontalDirection());
                if (!isPlacementTargetAllowed(srv, space, worldLevel, targetLevel, sp, headPos)) {
                    return null;
                }
            } else if (blockItem instanceof DoubleHighBlockItem
                || blockItem instanceof Mc264ItemProps.DoubleHighMarrowBlockItem) {
                BlockPos abovePos = placePos.above();
                if (!isPlacementTargetAllowed(srv, space, worldLevel, targetLevel, sp, abovePos)) {
                    return null;
                }
            }
            return placePos;
        }
        // Reject EnderEyeItem and EndCrystalItem unconditionally (both same- and cross-dim)
        // because they can trigger End portal frames, structure scans, or End Dragon resurrections
        // outside space bounds.
        if (item instanceof EnderEyeItem || item instanceof EndCrystalItem) {
            return null;
        }
        // Reject cross-dimension entity-spawning / world-level-probing useOn items.
        if (sp.level() != targetLevel
            && (item instanceof SpawnEggItem
                || item instanceof ArmorStandItem
                || item instanceof HangingEntityItem
                || item instanceof MinecartItem
                || item instanceof FireworkRocketItem
                || item instanceof LeadItem
                || item instanceof BoatItem)) {
            return null;
        }
        // Non-BlockItem useOn items (FlintAndSteelItem, FireChargeItem, BoneMealItem, etc.) can
        // mutate pos.relative(face) or surrounding blocks; require affected bounds inside space.
        BlockPos pos = hit.getBlockPos();
        Direction face = hit.getDirection();
        if (face != null) {
            BlockPos adj = pos.relative(face);
            if (!isPlacementTargetAllowed(srv, space, worldLevel, targetLevel, sp, adj)) {
                return null;
            }
            if (item instanceof FlintAndSteelItem || item instanceof FireChargeItem) {
                if (mayIgniteNetherPortalOutsideSpace(space, targetLevel, pos, adj)) {
                    return null;
                }
            }
        }
        if (item instanceof BoneMealItem) {
            // BoneMealItem can grow grass/flowers (+-7 XZ), 2x2 trees, and huge fungi beyond pos;
            // require a bounded, loaded, border/spawn-safe margin inside the posed space.
            if (!isBoxWithinSpaceAndLoaded(
                srv, space, worldLevel, targetLevel, sp,
                pos.getX() - 7, pos.getY() - 2, pos.getZ() - 7,
                pos.getX() + 7, pos.getY() + 16, pos.getZ() + 7
            )) {
                return null;
            }
        }
        return pos;
    }

    private static void triggerItemUsedOnBlockIfSameLevel(
        ServerPlayer sp, ServerLevel targetLevel, BlockPos pos, ItemStack beforeCopy
    ) {
        if (sp.level() == targetLevel && targetLevel.isLoaded(pos)) {
            CriteriaTriggers.ITEM_USED_ON_BLOCK.trigger(sp, pos, beforeCopy);
        }
    }

    private static void triggerDefaultBlockUseIfSameLevel(
        ServerPlayer sp, ServerLevel targetLevel, BlockPos pos
    ) {
        if (sp.level() == targetLevel && targetLevel.isLoaded(pos)) {
            CriteriaTriggers.DEFAULT_BLOCK_USE.trigger(sp, pos);
        }
    }

    private static void runUseBlock(
        MinecraftServer srv,
        Mc264Adapter ad,
        HostCoreRuntime rt,
        Mc264PosedSpaceRegistry.PosedSpace space,
        ServerPlayer sp,
        ServerLevel worldLevel,
        ServerLevel targetLevel,
        BlockPos pos,
        BlockHitResult hit,
        InteractionHand hand,
        GameType gt,
        DeferredProxiedEntry entry,
        long startEpoch,
        long nowTick
    ) {
        BlockState state = targetLevel.getBlockState(pos);
        if (!state.getBlock().isEnabled(targetLevel.enabledFeatures())) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
            return;
        }
        ItemStack stack = sp.getItemInHand(hand);
        if (stack == null) {
            stack = ItemStack.EMPTY;
        }
        Mc264Adapter.refreshActingPlayer(sp);
        HostCoreRuntime.EventHitSnapshot prevHit = Mc264BlockOps.stageHit(rt, pos, hit);
        boolean calledBefore = false;
        try {
            if (gt == GameType.SPECTATOR) {
                MenuProvider provider = state.getMenuProvider(targetLevel, pos);
                if (provider != null) {
                    ad.playerOps().beginUseItemOn(sp.getId(), space.srcDim, pos.getX(), pos.getY(), pos.getZ());
                    try {
                        sp.openMenu(provider);
                    } finally {
                        ad.playerOps().endUseItemOn();
                    }
                    QUEUE.complete(
                        startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_CONSUMED,
                        true, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
                    );
                } else {
                    QUEUE.complete(
                        startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS,
                        false, Block.getId(state), entry.x, entry.y, entry.z, nowTick
                    );
                }
                return;
            }

            InteractionResult pre = Mc264Adapter.onBeforeUseItemOn(sp, targetLevel, stack, hand, hit, gt);
            if (pre != null) {
                boolean useFirstConsumed = Mc264Adapter.consumeLastUseFirstConsumed();
                boolean consumes = pre.consumesAction();
                int st = useFirstConsumed
                    ? ServerPolicyCodec.PROXIED_STATUS_CONSUMED
                    : ((consumes || pre instanceof InteractionResult.Fail)
                        ? ServerPolicyCodec.PROXIED_STATUS_CANCELLED
                        : ServerPolicyCodec.PROXIED_STATUS_PASS);
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot,
                    st,
                    consumes || useFirstConsumed, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
                );
                return;
            }
            calledBefore = true;

            if (!isPlayerStillValidForProxiedAct(sp, worldLevel, entry.playerId, gt)) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
                return;
            }
            state = targetLevel.getBlockState(pos);
            if (!state.getBlock().isEnabled(targetLevel.enabledFeatures())
                || Mc264FakePlayer.isOperatorOnlyBlock(targetLevel, pos, state)) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
                return;
            }

            boolean hasAnyHandItem = !sp.getMainHandItem().isEmpty() || !sp.getOffhandItem().isEmpty();
            boolean suppressBlockUse = sp.isSecondaryUseActive() && hasAnyHandItem;
            ItemStack curStack = sp.getItemInHand(hand);
            ItemStack beforeCopy = curStack != null ? curStack.copy() : ItemStack.EMPTY;

            if (!suppressBlockUse) {
                InteractionResult blockRes = Mc264Adapter.onBlockStateUseItemOn(
                    state, curStack != null ? curStack : ItemStack.EMPTY, targetLevel, sp, hand, hit
                );
                boolean blockCancelled = Mc264Adapter.consumeLastBlockInteractCancelled();
                if (blockRes != null && blockRes.consumesAction()) {
                    if (!blockCancelled) {
                        triggerItemUsedOnBlockIfSameLevel(sp, targetLevel, pos, beforeCopy);
                    }
                    QUEUE.complete(
                        startEpoch, entry.ticket, entry.ownerSlot,
                        blockCancelled ? ServerPolicyCodec.PROXIED_STATUS_CANCELLED : ServerPolicyCodec.PROXIED_STATUS_CONSUMED,
                        true, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
                    );
                    return;
                }
                if (blockRes instanceof InteractionResult.TryEmptyHandInteraction && hand == InteractionHand.MAIN_HAND) {
                    if (!isPlayerStillValidForProxiedAct(sp, worldLevel, entry.playerId, gt)) {
                        QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
                        return;
                    }
                    state = targetLevel.getBlockState(pos);
                    if (!state.getBlock().isEnabled(targetLevel.enabledFeatures())
                        || Mc264FakePlayer.isOperatorOnlyBlock(targetLevel, pos, state)) {
                        QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
                        return;
                    }
                    InteractionResult emptyRes = Mc264Adapter.onBlockStateUseWithoutItem(
                        state, targetLevel, sp, hit, beforeCopy
                    );
                    boolean emptyCancelled = Mc264Adapter.consumeLastBlockInteractCancelled();
                    if (emptyRes != null && emptyRes.consumesAction()) {
                        if (!emptyCancelled) {
                            triggerDefaultBlockUseIfSameLevel(sp, targetLevel, pos);
                        }
                        QUEUE.complete(
                            startEpoch, entry.ticket, entry.ownerSlot,
                            emptyCancelled ? ServerPolicyCodec.PROXIED_STATUS_CANCELLED : ServerPolicyCodec.PROXIED_STATUS_CONSUMED,
                            true, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
                        );
                        return;
                    }
                }
            }

            if ((entry.flags & ServerPolicyCodec.PROXIED_FLAG_SKIP_ITEM_USE) != 0) {
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS,
                    false, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
                );
                return;
            }
            if (!isPlayerStillValidForProxiedAct(sp, worldLevel, entry.playerId, gt)) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
                return;
            }

            ItemStack cur = sp.getItemInHand(hand);
            if (cur == null || cur.isEmpty()
                || (sp.getCooldowns() != null && sp.getCooldowns().isOnCooldown(cur))) {
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS,
                    false, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
                );
                return;
            }
            if (Mc264FakePlayer.isOperatorOnlyItem(cur.getItem())) {
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED,
                    false, 0, entry.x, entry.y, entry.z, nowTick
                );
                return;
            }
            BlockPos outPos = validateProxiedItemUseTarget(srv, space, worldLevel, targetLevel, sp, hand, cur, hit);
            if (outPos == null) {
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED,
                    false, 0, entry.x, entry.y, entry.z, nowTick
                );
                return;
            }
            ProxiedUseOnContext ctx = new ProxiedUseOnContext(targetLevel, sp, hand, cur, hit);
            InteractionResult itemRes = applyUseOn(sp, hand, cur, ctx);
            if (itemRes != null && itemRes.consumesAction()) {
                triggerItemUsedOnBlockIfSameLevel(sp, targetLevel, pos, beforeCopy);
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_CONSUMED,
                    true, Block.getId(targetLevel.getBlockState(outPos)),
                    outPos.getX(), outPos.getY(), outPos.getZ(), nowTick
                );
                return;
            }
            QUEUE.complete(
                startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS,
                false, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
            );
        } finally {
            try {
                if (calledBefore) {
                    Mc264Adapter.onAfterUseItemOn();
                }
            } finally {
                rt.popEventHit(prevHit);
            }
        }
    }

    private static void runPlaceBlock(
        MinecraftServer srv,
        Mc264Adapter ad,
        HostCoreRuntime rt,
        Mc264PosedSpaceRegistry.PosedSpace space,
        ServerPlayer sp,
        ServerLevel worldLevel,
        ServerLevel targetLevel,
        BlockPos pos,
        Direction dir,
        BlockHitResult hit,
        InteractionHand hand,
        GameType gt,
        DeferredProxiedEntry entry,
        long startEpoch,
        long nowTick
    ) {
        BlockState state = targetLevel.getBlockState(pos);
        if (!state.getBlock().isEnabled(targetLevel.enabledFeatures())) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
            return;
        }
        ItemStack initial = sp.getItemInHand(hand);
        if (initial == null || initial.isEmpty()
            || (sp.getCooldowns() != null && sp.getCooldowns().isOnCooldown(initial))) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS, false, Block.getId(state), entry.x, entry.y, entry.z, nowTick);
            return;
        }
        BlockPos placePos = validateProxiedItemUseTarget(srv, space, worldLevel, targetLevel, sp, hand, initial, hit);
        if (placePos == null) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
            return;
        }

        Mc264Adapter.refreshActingPlayer(sp);
        HostCoreRuntime.EventHitSnapshot prevHit = Mc264BlockOps.stageHit(rt, pos, hit);
        boolean calledBefore = false;
        try {
            InteractionResult pre = Mc264Adapter.onBeforeUseItemOnForItemOnly(sp, targetLevel, initial, hand, hit, gt);
            if (pre != null) {
                boolean useFirstConsumed = Mc264Adapter.consumeLastUseFirstConsumed();
                boolean consumes = pre.consumesAction();
                int st = useFirstConsumed
                    ? ServerPolicyCodec.PROXIED_STATUS_CONSUMED
                    : ((consumes || pre instanceof InteractionResult.Fail)
                        ? ServerPolicyCodec.PROXIED_STATUS_CANCELLED
                        : ServerPolicyCodec.PROXIED_STATUS_PASS);
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot,
                    st,
                    consumes || useFirstConsumed, Block.getId(targetLevel.getBlockState(placePos)),
                    placePos.getX(), placePos.getY(), placePos.getZ(), nowTick
                );
                return;
            }
            calledBefore = true;

            if (!isPlayerStillValidForProxiedAct(sp, worldLevel, entry.playerId, gt)) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
                return;
            }
            ItemStack cur = sp.getItemInHand(hand);
            if (cur == null || cur.isEmpty()
                || (sp.getCooldowns() != null && sp.getCooldowns().isOnCooldown(cur))) {
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS,
                    false, Block.getId(targetLevel.getBlockState(placePos)),
                    placePos.getX(), placePos.getY(), placePos.getZ(), nowTick
                );
                return;
            }
            if (Mc264FakePlayer.isOperatorOnlyItem(cur.getItem())) {
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED,
                    false, 0, placePos.getX(), placePos.getY(), placePos.getZ(), nowTick
                );
                return;
            }
            BlockPos curPlacePos = validateProxiedItemUseTarget(srv, space, worldLevel, targetLevel, sp, hand, cur, hit);
            if (curPlacePos == null) {
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED,
                    false, 0, entry.x, entry.y, entry.z, nowTick
                );
                return;
            }
            placePos = curPlacePos;
            ItemStack beforeCopy = cur.copy();
            ProxiedUseOnContext ctx = new ProxiedUseOnContext(targetLevel, sp, hand, cur, hit);
            InteractionResult res = applyUseOn(sp, hand, cur, ctx);
            if (res != null && res.consumesAction()) {
                triggerItemUsedOnBlockIfSameLevel(sp, targetLevel, pos, beforeCopy);
                QUEUE.complete(
                    startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_CONSUMED,
                    true, Block.getId(targetLevel.getBlockState(placePos)),
                    placePos.getX(), placePos.getY(), placePos.getZ(), nowTick
                );
                return;
            }
            QUEUE.complete(
                startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS,
                false, Block.getId(targetLevel.getBlockState(placePos)),
                placePos.getX(), placePos.getY(), placePos.getZ(), nowTick
            );
        } finally {
            try {
                if (calledBefore) {
                    Mc264Adapter.onAfterUseItemOn();
                }
            } finally {
                rt.popEventHit(prevHit);
            }
        }
    }

    private static InteractionResult applyUseOn(
        ServerPlayer sp,
        InteractionHand hand,
        ItemStack cur,
        ProxiedUseOnContext ctx
    ) {
        if (sp.hasInfiniteMaterials()) {
            int prevCount = cur.getCount();
            InteractionResult res = cur.useOn(ctx);
            cur.setCount(prevCount);
            return res;
        }
        InteractionResult res = cur.useOn(ctx);
        if (res instanceof InteractionResult.Success success) {
            ItemStack transformed = success.heldItemTransformedTo();
            if (transformed == null) {
                transformed = sp.getItemInHand(hand);
            }
            if (transformed != cur) {
                sp.setItemInHand(hand, transformed);
            }
        }
        return res;
    }

    private static void runBreakBlock(
        Mc264Adapter ad,
        HostCoreRuntime rt,
        ServerPlayer sp,
        ServerLevel worldLevel,
        ServerLevel targetLevel,
        BlockPos pos,
        GameType gt,
        DeferredProxiedEntry entry,
        long startEpoch,
        long nowTick
    ) {
        BlockState state = targetLevel.getBlockState(pos);
        if (state.isAir() || !state.getBlock().isEnabled(targetLevel.enabledFeatures())) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS, false, Block.getId(state), entry.x, entry.y, entry.z, nowTick);
            return;
        }
        if (!sp.hasInfiniteMaterials() && state.getDestroySpeed(targetLevel, pos) < 0.0f) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, Block.getId(state), entry.x, entry.y, entry.z, nowTick);
            return;
        }
        ItemStack held = sp.getMainHandItem();
        if (held != null && !held.isEmpty() && Mc264FakePlayer.isOperatorOnlyItem(held.getItem())) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, Block.getId(state), entry.x, entry.y, entry.z, nowTick);
            return;
        }
        Block block = state.getBlock();
        if ((held != null && !held.canDestroyBlock(state, targetLevel, pos, sp))
            || (block instanceof GameMasterBlock && !sp.canUseGameMasterBlocks())
            || (gt != null && sp.blockActionRestricted(targetLevel, pos, gt))) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, Block.getId(state), entry.x, entry.y, entry.z, nowTick);
            return;
        }

        rt.releaseBlockBreakDedup(sp.getId(), Mc264Adapter.dimensionId(targetLevel),
            WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ()));
        if (Mc264Adapter.onBeforeDestroyBlock(targetLevel, sp, pos, gt)) {
            QUEUE.complete(
                startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_CANCELLED,
                false, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
            );
            return;
        }
        boolean removed = false;
        int status = ServerPolicyCodec.PROXIED_STATUS_PASS;
        try {
            // Re-validate player and re-fetch live BlockState after pre-break hooks ran.
            if (!isPlayerStillValidForProxiedAct(sp, worldLevel, entry.playerId, gt)) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
                return;
            }
            BlockState liveState = targetLevel.getBlockState(pos);
            Block liveBlock = liveState.getBlock();
            if (liveState.isAir() || !liveBlock.isEnabled(targetLevel.enabledFeatures())) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS, false, Block.getId(liveState), entry.x, entry.y, entry.z, nowTick);
                return;
            }
            ItemStack liveHeld = sp.getMainHandItem();
            if (Mc264FakePlayer.isOperatorOnlyBlock(targetLevel, pos, liveState)
                || (liveHeld != null && !liveHeld.isEmpty() && Mc264FakePlayer.isOperatorOnlyItem(liveHeld.getItem()))
                || (!sp.hasInfiniteMaterials() && liveState.getDestroySpeed(targetLevel, pos) < 0.0f)
                || (liveHeld != null && !liveHeld.canDestroyBlock(liveState, targetLevel, pos, sp))
                || (liveBlock instanceof GameMasterBlock && !sp.canUseGameMasterBlocks())
                || (gt != null && sp.blockActionRestricted(targetLevel, pos, gt))) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, Block.getId(liveState), entry.x, entry.y, entry.z, nowTick);
                return;
            }
            BlockEntity be = targetLevel.getBlockEntity(pos);
            BlockState removedState = liveBlock.playerWillDestroy(targetLevel, pos, liveState, sp);
            removed = Mc264Adapter.onDestroyBlockRemove(targetLevel, pos, false);
            if (removed) {
                liveBlock.destroy(targetLevel, pos, removedState);
                status = ServerPolicyCodec.PROXIED_STATUS_CONSUMED;
            }
            if (!sp.preventsBlockDrops()) {
                ItemStack tool = sp.getMainHandItem();
                ItemStack toolCopy = tool.copy();
                boolean canHarvest = sp.hasCorrectToolForDrops(removedState);
                tool.mineBlock(targetLevel, removedState, pos, sp);
                if (removed && canHarvest) {
                    liveBlock.playerDestroy(targetLevel, sp, pos, removedState, be, toolCopy);
                }
            }
        } finally {
            Mc264Adapter.onAfterDestroyBlock();
        }
        QUEUE.complete(
            startEpoch, entry.ticket, entry.ownerSlot,
            status,
            removed, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
        );
    }

    private static void runAttackBlock(
        Mc264Adapter ad,
        HostCoreRuntime rt,
        ServerPlayer sp,
        ServerLevel worldLevel,
        ServerLevel targetLevel,
        BlockPos pos,
        Direction dir,
        Vec3 hitLoc,
        boolean inside,
        GameType gt,
        DeferredProxiedEntry entry,
        long startEpoch,
        long nowTick
    ) {
        BlockState state = targetLevel.getBlockState(pos);
        if (state.isAir() || !state.getBlock().isEnabled(targetLevel.enabledFeatures())) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS, false, Block.getId(state), entry.x, entry.y, entry.z, nowTick);
            return;
        }
        if (gt != null && sp.blockActionRestricted(targetLevel, pos, gt)) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, Block.getId(state), entry.x, entry.y, entry.z, nowTick);
            return;
        }
        ItemStack initialHeld = sp.getMainHandItem();
        if (initialHeld != null && !initialHeld.isEmpty() && Mc264FakePlayer.isOperatorOnlyItem(initialHeld.getItem())) {
            QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, Block.getId(state), entry.x, entry.y, entry.z, nowTick);
            return;
        }
        Mc264Adapter.refreshActingPlayer(sp);
        HostCoreRuntime.EventHitSnapshot prevHit = Mc264BlockOps.stageHit(rt, pos, hitLoc, inside);
        try {
            if ((rt.activeHooksMask() & HostAbi.HOOK_BLOCK_ATTACK) != 0L) {
                Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
                int flags = sp.isCreative() ? WorldEventGate.EV_FLAG_CREATIVE : 0;
                boolean sneaking = sp.isCrouching() || sp.isShiftKeyDown();
                ItemStack held = sp.getMainHandItem();
                int rc = rt.onBlockEvent(
                    false,
                    false,
                    HostAbi.EV_BLOCK_ATTACK,
                    sp.getId(),
                    Mc264Adapter.dimensionId(targetLevel),
                    pos.getX(), pos.getY(), pos.getZ(),
                    dir.get3DDataValue(),
                    state,
                    0,
                    sneaking,
                    held != null ? held : ItemStack.EMPTY,
                    flags,
                    blockHash
                );
                if ((rc & (HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_CANCEL_INTERACT)) != 0) {
                    QUEUE.complete(
                        startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_CANCELLED,
                        true, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
                    );
                    return;
                }
            }
            // Re-validate player and re-fetch live BlockState after HOOK_BLOCK_ATTACK ran.
            if (!isPlayerStillValidForProxiedAct(sp, worldLevel, entry.playerId, gt)) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, 0, entry.x, entry.y, entry.z, nowTick);
                return;
            }
            BlockState liveState = targetLevel.getBlockState(pos);
            if (liveState.isAir() || !liveState.getBlock().isEnabled(targetLevel.enabledFeatures())) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_PASS, false, Block.getId(liveState), entry.x, entry.y, entry.z, nowTick);
                return;
            }
            ItemStack liveHeld = sp.getMainHandItem();
            if (Mc264FakePlayer.isOperatorOnlyBlock(targetLevel, pos, liveState)
                || (liveHeld != null && !liveHeld.isEmpty() && Mc264FakePlayer.isOperatorOnlyItem(liveHeld.getItem()))
                || (gt != null && sp.blockActionRestricted(targetLevel, pos, gt))) {
                QUEUE.complete(startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_DENIED, false, Block.getId(liveState), entry.x, entry.y, entry.z, nowTick);
                return;
            }
            liveState.attack(targetLevel, pos, sp);
            QUEUE.complete(
                startEpoch, entry.ticket, entry.ownerSlot, ServerPolicyCodec.PROXIED_STATUS_CONSUMED,
                true, Block.getId(targetLevel.getBlockState(pos)), entry.x, entry.y, entry.z, nowTick
            );
        } finally {
            rt.popEventHit(prevHit);
        }
    }

    private static void syncPlayerInventory(ServerPlayer sp) {
        if (sp == null) {
            return;
        }
        if (sp.getInventory() != null) {
            sp.getInventory().setChanged();
        }
        if (sp.inventoryMenu != null) {
            sp.inventoryMenu.broadcastChanges();
        }
        if (sp.containerMenu != null && sp.containerMenu != sp.inventoryMenu) {
            sp.containerMenu.broadcastChanges();
        }
    }
}
