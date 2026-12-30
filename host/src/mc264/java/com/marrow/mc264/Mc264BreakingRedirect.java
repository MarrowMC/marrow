package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.SortedSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Client-local, per-mod-slot mining-crack retargeting for
 * {@link ClientVfxCodec#SYNC_OP_RETARGET_BREAKING_OVERLAY} ({@code Gpu.retarget_breaking_overlay}).
 *
 * <p>Moves an existing, unexpired {@link BlockDestructionProgress} entry inside
 * {@link ClientLevel} from a mod-owned child block to a mod-owned controller block while preserving
 * breaker ID, stage, and {@code updatedRenderTick} expiry. Sends zero packets and never loads
 * chunks. Fast path when unused is a single {@code volatile boolean} read ({@link #hasAny}).
 */
final class Mc264BreakingRedirect {
    /** Vanilla {@code ClientLevel} expiry window in game ticks. */
    static final long EXPIRY_TICKS = 400L;
    /** Maximum active redirects owned by one mod slot. */
    static final int MAX_PER_SLOT = ClientVfxCodec.RETARGET_BREAKING_OVERLAY_MAX_PER_SLOT;
    /** Maximum active redirects across all mod slots. */
    static final int MAX_TOTAL = ClientVfxCodec.RETARGET_BREAKING_OVERLAY_MAX_TOTAL;
    /** Exclusive upper bound on valid mod slot IDs. */
    static final int MAX_SLOTS = ClientVfxCodec.BLOCKS_HIDDEN_MAX_MOD_SLOTS;

    record Redirect(int slot, int breakerId, long srcLong, long dstLong, long modIdHash) {}

    private static final Object LOCK = new Object();
    private static final Int2ObjectOpenHashMap<Redirect> BY_BREAKER = new Int2ObjectOpenHashMap<>();
    private static volatile boolean hasAny;
    private static boolean reentering;
    private static WeakReference<ClientLevel> activeLevelRef;
    private static Thread activeThread;

    private Mc264BreakingRedirect() {}

    static boolean hasAny() {
        return hasAny;
    }

    static int activeCount() {
        synchronized (LOCK) {
            return BY_BREAKER.size();
        }
    }

    static Redirect getRedirect(int breakerId) {
        synchronized (LOCK) {
            return BY_BREAKER.get(breakerId);
        }
    }

    /** Returns {@code true} when {@code namespace} is a non-vanilla namespace matching {@code modIdHash}. */
    static boolean isNamespaceOwned(String namespace, long modIdHash) {
        if (modIdHash == 0L || namespace == null || namespace.isEmpty() || "minecraft".equals(namespace)) {
            return false;
        }
        return Xxh64.hash(namespace) == modIdHash;
    }

    /** Returns {@code true} when {@code pos} is in-bounds, already loaded, and holds a Marrow block owned by {@code modIdHash}. */
    static boolean isLoadedOwnedBlock(ClientLevel level, BlockPos pos, long modIdHash) {
        if (level == null || pos == null || modIdHash == 0L) {
            return false;
        }
        if (level.isOutsideBuildHeight(pos.getY())) {
            return false;
        }
        if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
            return false;
        }
        BlockState st = level.getBlockState(pos);
        if (st == null || st.isAir()) {
            return false;
        }
        Block block = st.getBlock();
        if (!(block instanceof MarrowBlockBases.MarrowBlockRef)) {
            return false;
        }
        Identifier id = BuiltInRegistries.BLOCK.getKey(block);
        return id != null && isNamespaceOwned(id.getNamespace(), modIdHash);
    }

    /** Finds {@code breakerId}'s entry in {@code map} at {@code posLong}, or {@code null}. */
    static BlockDestructionProgress findAt(
        Long2ObjectMap<SortedSet<BlockDestructionProgress>> map, long posLong, int breakerId
    ) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        SortedSet<BlockDestructionProgress> set = map.get(posLong);
        if (set == null || set.isEmpty()) {
            return null;
        }
        for (BlockDestructionProgress p : set) {
            if (p != null && p.getId() == breakerId) {
                return p;
            }
        }
        return null;
    }

    static boolean isExpired(BlockDestructionProgress p, long gameTime) {
        if (p == null) {
            return true;
        }
        int stage = p.getProgress();
        if (stage < 0 || stage >= 10) {
            return true;
        }
        return (gameTime - p.getUpdatedRenderTick()) > EXPIRY_TICKS;
    }

    /** Removes redirects whose entry is no longer present or has expired at {@code dstLong}. */
    static void pruneStale(Long2ObjectMap<SortedSet<BlockDestructionProgress>> map, long gameTime) {
        if (!hasAny) {
            return;
        }
        synchronized (LOCK) {
            Iterator<Redirect> it = BY_BREAKER.values().iterator();
            while (it.hasNext()) {
                Redirect r = it.next();
                BlockDestructionProgress cur = findAt(map, r.dstLong(), r.breakerId());
                if (isExpired(cur, gameTime)) {
                    it.remove();
                }
            }
            hasAny = !BY_BREAKER.isEmpty();
        }
    }

    /**
     * Pure decision/table step shared by {@link #syncRetarget} and unit tests.
     *
     * @return the existing {@link BlockDestructionProgress} to move to {@code dstLong} (or back to
     *         {@code srcLong} when {@code srcLong == dstLong}), or {@code null} if rejected.
     */
    static BlockDestructionProgress planRetarget(
        Long2ObjectMap<SortedSet<BlockDestructionProgress>> map,
        long gameTime,
        int slot,
        long modIdHash,
        int breakerId,
        long srcLong,
        long dstLong
    ) {
        if (map == null || slot < 0 || slot >= MAX_SLOTS || modIdHash == 0L) {
            return null;
        }
        pruneStale(map, gameTime);
        synchronized (LOCK) {
            Redirect existing = BY_BREAKER.get(breakerId);
            if (srcLong == dstLong) {
                if (existing == null || existing.slot() != slot || existing.srcLong() != srcLong) {
                    return null;
                }
                BY_BREAKER.remove(breakerId);
                hasAny = !BY_BREAKER.isEmpty();
                BlockDestructionProgress cur = findAt(map, existing.dstLong(), breakerId);
                return isExpired(cur, gameTime) ? null : cur;
            }
            if (existing != null && existing.slot() != slot) {
                return null;
            }
            BlockDestructionProgress cur;
            if (existing != null && existing.srcLong() == srcLong) {
                cur = findAt(map, existing.dstLong(), breakerId);
                if (cur == null) {
                    cur = findAt(map, srcLong, breakerId);
                }
            } else {
                cur = findAt(map, srcLong, breakerId);
            }
            if (isExpired(cur, gameTime)) {
                if (existing != null && existing.srcLong() == srcLong) {
                    BY_BREAKER.remove(breakerId);
                    hasAny = !BY_BREAKER.isEmpty();
                }
                return null;
            }
            if (existing == null) {
                if (BY_BREAKER.size() >= MAX_TOTAL) {
                    return null;
                }
                int slotCount = 0;
                for (Redirect r : BY_BREAKER.values()) {
                    if (r.slot() == slot && ++slotCount >= MAX_PER_SLOT) {
                        return null;
                    }
                }
            }
            BY_BREAKER.put(breakerId, new Redirect(slot, breakerId, srcLong, dstLong, modIdHash));
            hasAny = true;
            return cur;
        }
    }

    /**
     * Pure incoming-update check shared by {@link #onDestroyBlockProgress} and unit tests.
     *
     * @return the active {@link Redirect} to apply, or {@code null} to let vanilla proceed (after
     *         clearing any cancelled, completed, retargeted, or expired redirect for {@code breakerId}).
     */
    static Redirect matchIncoming(
        Long2ObjectMap<SortedSet<BlockDestructionProgress>> map,
        long gameTime,
        int breakerId,
        long posLong,
        int stage
    ) {
        if (!hasAny) {
            return null;
        }
        synchronized (LOCK) {
            Redirect r = BY_BREAKER.get(breakerId);
            if (r == null) {
                return null;
            }
            if (stage < 0 || stage >= 10 || posLong != r.srcLong()) {
                BY_BREAKER.remove(breakerId);
                hasAny = !BY_BREAKER.isEmpty();
                return null;
            }
            BlockDestructionProgress cur = findAt(map, r.dstLong(), breakerId);
            if (isExpired(cur, gameTime)) {
                BY_BREAKER.remove(breakerId);
                hasAny = !BY_BREAKER.isEmpty();
                return null;
            }
            return r;
        }
    }

    private static void removeIfSame(Redirect expected) {
        synchronized (LOCK) {
            if (BY_BREAKER.get(expected.breakerId()) == expected) {
                BY_BREAKER.remove(expected.breakerId());
                hasAny = !BY_BREAKER.isEmpty();
            }
        }
    }

    private static void movePreservingTick(
        ClientLevel level, int breakerId, BlockPos target, int stage, long origTick
    ) {
        reentering = true;
        try {
            level.destroyBlockProgress(breakerId, target, stage);
        } finally {
            reentering = false;
        }
        BlockDestructionProgress moved = findAt(level.destructionProgress(), target.asLong(), breakerId);
        if (moved != null) {
            moved.updateTick(origTick);
        }
    }

    /**
     * Handles {@link ClientVfxCodec#SYNC_OP_RETARGET_BREAKING_OVERLAY}.
     * Wire layout (40 B LE): {@code slot: u32, mod_id_hash: u64, breaker_id: i32,
     * src_x/y/z: i32[3], dst_x/y/z: i32[3]}. Response: {@code ok: u8} (1 B).
     */
    static int syncRetarget(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.RETARGET_BREAKING_OVERLAY_SYNC_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        long modIdHash = HostCallCodec.getLe64(in, 4);
        if (slot < 0 || slot >= MAX_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (modIdHash == 0L || mc == null || !mc.isSameThread() || mc.level == null) {
            return 1;
        }
        ClientLevel level = mc.level;
        int breakerId = HostCallCodec.getLe32(in, 12);
        BlockPos src = new BlockPos(
            HostCallCodec.getLe32(in, 16),
            HostCallCodec.getLe32(in, 20),
            HostCallCodec.getLe32(in, 24));
        BlockPos dst = new BlockPos(
            HostCallCodec.getLe32(in, 28),
            HostCallCodec.getLe32(in, 32),
            HostCallCodec.getLe32(in, 36));
        long srcLong = src.asLong();
        long dstLong = dst.asLong();
        if (srcLong != dstLong) {
            if (!isLoadedOwnedBlock(level, src, modIdHash) || !isLoadedOwnedBlock(level, dst, modIdHash)) {
                return 1;
            }
        }
        long gameTime = level.getGameTime();
        BlockDestructionProgress cur = planRetarget(
            level.destructionProgress(), gameTime, slot, modIdHash, breakerId, srcLong, dstLong);
        if (cur == null) {
            return 1;
        }
        int stage = cur.getProgress();
        long origTick = cur.getUpdatedRenderTick();
        if (cur.getPos().asLong() != dstLong) {
            movePreservingTick(level, breakerId, dst, stage, origTick);
        }
        if (hasAny) {
            activeLevelRef = new WeakReference<>(level);
            activeThread = Thread.currentThread();
        }
        out[0] = 1;
        return 1;
    }

    /**
     * Head-veto callback for {@code ClientLevel.destroyBlockProgress(int, BlockPos, int)}.
     * Returns {@code true} when the update was forwarded to the redirected controller position.
     */
    static boolean onDestroyBlockProgress(ClientLevel level, int breakerId, BlockPos pos, int stage) {
        if (!hasAny || reentering || level == null || pos == null) {
            return false;
        }
        Redirect r = matchIncoming(level.destructionProgress(), level.getGameTime(), breakerId, pos.asLong(), stage);
        if (r == null) {
            return false;
        }
        BlockPos dst = BlockPos.of(r.dstLong());
        if (!isLoadedOwnedBlock(level, pos, r.modIdHash()) || !isLoadedOwnedBlock(level, dst, r.modIdHash())) {
            removeIfSame(r);
            return false;
        }
        reentering = true;
        try {
            level.destroyBlockProgress(breakerId, dst, stage);
        } finally {
            reentering = false;
        }
        return true;
    }

    /** Removes all redirects owned by {@code slot}, restoring active overlays when on the client thread. */
    static void clearSlot(int slot) {
        if (!hasAny) {
            return;
        }
        List<Redirect> removed = null;
        synchronized (LOCK) {
            Iterator<Redirect> it = BY_BREAKER.values().iterator();
            while (it.hasNext()) {
                Redirect r = it.next();
                if (r.slot() == slot) {
                    if (removed == null) {
                        removed = new ArrayList<>();
                    }
                    removed.add(r);
                    it.remove();
                }
            }
            hasAny = !BY_BREAKER.isEmpty();
        }
        if (removed == null) {
            return;
        }
        WeakReference<ClientLevel> ref = activeLevelRef;
        ClientLevel level = ref != null ? ref.get() : null;
        if (level == null || Thread.currentThread() != activeThread) {
            return;
        }
        long gameTime = level.getGameTime();
        Long2ObjectMap<SortedSet<BlockDestructionProgress>> map = level.destructionProgress();
        for (Redirect r : removed) {
            BlockDestructionProgress cur = findAt(map, r.dstLong(), r.breakerId());
            if (!isExpired(cur, gameTime)) {
                movePreservingTick(level, r.breakerId(), BlockPos.of(r.srcLong()),
                    cur.getProgress(), cur.getUpdatedRenderTick());
            }
        }
    }

    /** Clears all redirects on world/dimension swap (no restore needed; the old level is discarded). */
    static void onWorldSwap() {
        reset();
    }

    /** Clears all redirects on disconnect, shutdown, or test teardown. */
    static void reset() {
        synchronized (LOCK) {
            BY_BREAKER.clear();
            hasAny = false;
        }
        activeLevelRef = null;
        activeThread = null;
    }
}
