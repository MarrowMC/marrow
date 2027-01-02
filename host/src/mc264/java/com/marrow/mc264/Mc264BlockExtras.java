package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Xxh64;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Dedicated-server-safe helpers and {@link com.marrow.hostcore.Mc264Hooks} callbacks for Pillar H
 * PR 3: {@code HC_SET_BLOCK_FLAGS}, {@code HC_LEVEL_EVENT}, {@code HC_SET_BLOCK_IMITATE},
 * {@link ItemEntity#hurtServer} forwarding to {@code HOOK_COMBAT_DAMAGE}, spurious
 * {@code build.tooHigh} suppression, {@code NodeEvaluator.isBurningBlock},
 * {@link AbstractThrownPotion} fire dousing, water-extinguish, burning-projectile relight, and
 * 4-way {@code north/east/south/west} rotation/mirroring.
 */
public final class Mc264BlockExtras {
    private static final int MAX_IMITATE_ENTRIES = 65_536;

    /** {@code WorldWrite.set_block_flags} bit marking a block relocation transfer ({@code 1024}). */
    public static final int SET_BLOCK_FLAG_RELOCATING = 1024;
    /** Allowlisted {@code WorldWrite.set_block_flags} bits: UPDATE_NEIGHBORS(1), UPDATE_CLIENTS(2), UPDATE_KNOWN_SHAPE(16), UPDATE_SUPPRESS_DROPS(32), SKIP_BE_SIDEEFFECTS(256), SKIP_ON_PLACE(512), RELOCATING(1024). */
    public static final int SET_BLOCK_FLAGS_MASK = 1 | 2 | 16 | 32 | 256 | 512 | SET_BLOCK_FLAG_RELOCATING;

    /** {@code WorldWrite.set_block_imitate} flag bits. */
    public static final int IMITATE_CLONE_ITEM = 1 << 0;
    public static final int IMITATE_DESTROY_PROGRESS = 1 << 1;
    public static final int IMITATE_SHAPE = 1 << 2;
    public static final int IMITATE_COLLISION_SHAPE = 1 << 3;
    public static final int IMITATE_EMPTY_OUTLINE = 1 << 4;
    public static final int IMITATE_EXPLOSION_RESISTANCE = 1 << 5;
    public static final int IMITATE_REDSTONE = 1 << 6;
    public static final int IMITATE_CLONE_GHOST_SUFFIX = 1 << 7;
    public static final int IMITATE_LIGHT = 1 << 8;
    public static final int IMITATE_FRICTION = 1 << 9;
    public static final int IMITATE_FLAGS_MASK =
        IMITATE_CLONE_ITEM | IMITATE_DESTROY_PROGRESS | IMITATE_SHAPE | IMITATE_COLLISION_SHAPE
            | IMITATE_EMPTY_OUTLINE | IMITATE_EXPLOSION_RESISTANCE | IMITATE_REDSTONE
            | IMITATE_CLONE_GHOST_SUFFIX | IMITATE_LIGHT | IMITATE_FRICTION;

    private static final float MAX_IMITATE_FRICTION = 1.0f;
    private static final float MAX_IMITATE_MOVEMENT_FACTOR = 16.0f;

    record DimPos(int dim, long posLong) {}
    record ImitateEntry(
        BlockState state,
        float maxDestroyProgress,
        int flags,
        int ownerSlot,
        boolean largeCollision,
        boolean hasLight,
        int lightEmission,
        boolean hasFriction
    ) {}
    record ImitateSnapshot(int dim, long posLong, BlockState state, float maxDestroyProgress, int flags, int ownerSlot) {}

    /**
     * Lock-free, zero-allocation-on-read striped table mapping {@code (dim, posLong)} to
     * {@link ImitateEntry}. Writers are serialized by the owning side's lock; each stripe stores
     * immutable parallel arrays swapped atomically via {@link AtomicReferenceArray}.
     */
    private static final class StripedImitateTable {
        private static final int STRIPES = 1024;
        private static final int MASK = STRIPES - 1;
        private volatile AtomicReferenceArray<Stripe> stripes;

        private record Stripe(int[] dims, long[] keys, ImitateEntry[] values) {}

        private static int stripeOf(int dim, long posLong) {
            long h = posLong ^ (dim * 0x9E3779B97F4A7C15L);
            h ^= (h >>> 30);
            h *= 0xBF58476D1CE4E5B9L;
            h ^= (h >>> 27);
            h *= 0x94D049BB133111EBL;
            h ^= (h >>> 31);
            return (int) h & MASK;
        }

        ImitateEntry get(int dim, long posLong) {
            AtomicReferenceArray<Stripe> arr = stripes;
            if (arr == null) return null;
            Stripe s = arr.get(stripeOf(dim, posLong));
            if (s == null) return null;
            long[] keys = s.keys;
            int[] dims = s.dims;
            for (int i = 0; i < keys.length; i++) {
                if (keys[i] == posLong && dims[i] == dim) {
                    return s.values[i];
                }
            }
            return null;
        }

        void put(int dim, long posLong, ImitateEntry entry) {
            AtomicReferenceArray<Stripe> arr = stripes;
            if (arr == null) {
                arr = new AtomicReferenceArray<>(STRIPES);
                stripes = arr;
            }
            int idx = stripeOf(dim, posLong);
            Stripe cur = arr.get(idx);
            if (cur == null) {
                arr.set(idx, new Stripe(new int[] { dim }, new long[] { posLong }, new ImitateEntry[] { entry }));
                return;
            }
            long[] keys = cur.keys;
            int[] dims = cur.dims;
            int len = keys.length;
            for (int i = 0; i < len; i++) {
                if (keys[i] == posLong && dims[i] == dim) {
                    ImitateEntry[] nv = cur.values.clone();
                    nv[i] = entry;
                    arr.set(idx, new Stripe(dims, keys, nv));
                    return;
                }
            }
            int[] nd = Arrays.copyOf(dims, len + 1);
            long[] nk = Arrays.copyOf(keys, len + 1);
            ImitateEntry[] nv = Arrays.copyOf(cur.values, len + 1);
            nd[len] = dim;
            nk[len] = posLong;
            nv[len] = entry;
            arr.set(idx, new Stripe(nd, nk, nv));
        }

        void remove(int dim, long posLong) {
            AtomicReferenceArray<Stripe> arr = stripes;
            if (arr == null) return;
            int idx = stripeOf(dim, posLong);
            Stripe cur = arr.get(idx);
            if (cur == null) return;
            long[] keys = cur.keys;
            int[] dims = cur.dims;
            int len = keys.length;
            int hit = -1;
            for (int i = 0; i < len; i++) {
                if (keys[i] == posLong && dims[i] == dim) {
                    hit = i;
                    break;
                }
            }
            if (hit < 0) return;
            if (len == 1) {
                arr.set(idx, null);
                return;
            }
            int[] nd = new int[len - 1];
            long[] nk = new long[len - 1];
            ImitateEntry[] nv = new ImitateEntry[len - 1];
            if (hit > 0) {
                System.arraycopy(dims, 0, nd, 0, hit);
                System.arraycopy(keys, 0, nk, 0, hit);
                System.arraycopy(cur.values, 0, nv, 0, hit);
            }
            int tail = len - hit - 1;
            if (tail > 0) {
                System.arraycopy(dims, hit + 1, nd, hit, tail);
                System.arraycopy(keys, hit + 1, nk, hit, tail);
                System.arraycopy(cur.values, hit + 1, nv, hit, tail);
            }
            arr.set(idx, new Stripe(nd, nk, nv));
        }

        void clear() {
            stripes = null;
        }
    }

    private static final Set<Block> BURNING_PATH_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Set<Block> WATER_EXTINGUISH_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final ConcurrentHashMap<DimPos, ImitateEntry> IMITATES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<DimPos, ImitateEntry> REMOTE_IMITATES = new ConcurrentHashMap<>();
    private static final StripedImitateTable LIGHT_TABLE = new StripedImitateTable();
    private static final StripedImitateTable REMOTE_LIGHT_TABLE = new StripedImitateTable();
    private static final StripedImitateTable FRICTION_TABLE = new StripedImitateTable();
    private static final StripedImitateTable REMOTE_FRICTION_TABLE = new StripedImitateTable();
    private static final ConcurrentHashMap<DimPos, Set<Long>> LIGHT_CHUNKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<DimPos, Set<Long>> REMOTE_LIGHT_CHUNKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ResourceKey<Level>, Integer> CUSTOM_DIM_IDS = new ConcurrentHashMap<>();
    private static final Object IMITATE_LOCK = new Object();
    private static final Object REMOTE_IMITATE_LOCK = new Object();
    private static final Object FLAG_LOCK = new Object();
    private static final ThreadLocal<Boolean> IN_IMITATE = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static volatile int burningCount;
    private static final java.util.concurrent.ConcurrentHashMap<Block, Integer> STICKY_BLOCKS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile int extinguishCount;
    private static volatile int stickyCount;
    private static volatile int imitateCount;
    private static volatile int remoteImitateCount;
    private static volatile int largeImitateCount;
    private static volatile int remoteLargeImitateCount;
    private static volatile int lightImitateCount;
    private static volatile int remoteLightImitateCount;
    private static volatile int frictionImitateCount;
    private static volatile int remoteFrictionImitateCount;
    private static volatile boolean hasAnyLightImitates;
    private static volatile boolean hasAnyFrictionImitates;
    private static volatile boolean hasPlainEntities;

    private Mc264BlockExtras() {}

    static void markPlainEntityRegistered() {
        hasPlainEntities = true;
    }

    static boolean hasPlainEntities() {
        return hasPlainEntities;
    }

    static boolean hasAnyImitates() {
        return imitateCount != 0 || remoteImitateCount != 0;
    }

    static boolean hasAnyLargeImitates() {
        return largeImitateCount != 0 || remoteLargeImitateCount != 0;
    }

    static boolean hasAnyLightImitates() {
        return hasAnyLightImitates;
    }

    static boolean hasAnyFrictionImitates() {
        return hasAnyFrictionImitates;
    }

    static int largeImitateCount() {
        return largeImitateCount;
    }

    static int lightImitateCount() {
        return lightImitateCount;
    }

    static int frictionImitateCount() {
        return frictionImitateCount;
    }

    static int remoteImitateCount() {
        return remoteImitateCount;
    }

    static int remoteLargeImitateCount() {
        return remoteLargeImitateCount;
    }

    static int remoteLightImitateCount() {
        return remoteLightImitateCount;
    }

    static int remoteFrictionImitateCount() {
        return remoteFrictionImitateCount;
    }

    private static boolean isLargeCollision(BlockState state, int flags) {
        return state != null && (flags & IMITATE_COLLISION_SHAPE) != 0 && state.hasLargeCollisionShape();
    }

    private static ImitateEntry makeEntry(BlockState state, float maxProg, int flags, int ownerSlot) {
        boolean hasLight = state != null && (flags & IMITATE_LIGHT) != 0;
        int emission = hasLight ? Math.clamp(state.getLightEmission(), 0, 15) : -1;
        boolean hasFriction = state != null && (flags & IMITATE_FRICTION) != 0;
        return new ImitateEntry(
            state, maxProg, flags, ownerSlot,
            isLargeCollision(state, flags), hasLight, emission, hasFriction);
    }

    private static boolean lightChanged(ImitateEntry prev, ImitateEntry next) {
        boolean prevL = prev != null && prev.hasLight();
        boolean nextL = next != null && next.hasLight();
        if (prevL != nextL) return true;
        if (!prevL) return false;
        return prev.lightEmission() != next.lightEmission()
            || prev.state().getBlock() != next.state().getBlock();
    }

    private static void refreshFastFlags() {
        synchronized (FLAG_LOCK) {
            hasAnyLightImitates = lightImitateCount != 0 || remoteLightImitateCount != 0;
            hasAnyFrictionImitates = frictionImitateCount != 0 || remoteFrictionImitateCount != 0;
        }
    }

    private static void addLightChunk(ConcurrentHashMap<DimPos, Set<Long>> map, int dim, long posLong) {
        DimPos ck = new DimPos(dim, ChunkPos.pack(BlockPos.getX(posLong) >> 4, BlockPos.getZ(posLong) >> 4));
        map.computeIfAbsent(ck, _ -> ConcurrentHashMap.newKeySet()).add(Long.valueOf(posLong));
    }

    private static void removeLightChunk(ConcurrentHashMap<DimPos, Set<Long>> map, int dim, long posLong) {
        DimPos ck = new DimPos(dim, ChunkPos.pack(BlockPos.getX(posLong) >> 4, BlockPos.getZ(posLong) >> 4));
        Set<Long> set = map.get(ck);
        if (set != null) {
            set.remove(Long.valueOf(posLong));
            if (set.isEmpty()) {
                map.remove(ck, set);
            }
        }
    }

    /** Updates secondary light/friction indices and counts; caller holds the matching side lock. */
    private static void applyIndexDelta(boolean remote, int dim, long posLong, ImitateEntry prev, ImitateEntry next) {
        StripedImitateTable lightTable = remote ? REMOTE_LIGHT_TABLE : LIGHT_TABLE;
        StripedImitateTable frictionTable = remote ? REMOTE_FRICTION_TABLE : FRICTION_TABLE;
        ConcurrentHashMap<DimPos, Set<Long>> lightChunks = remote ? REMOTE_LIGHT_CHUNKS : LIGHT_CHUNKS;

        boolean prevL = prev != null && prev.hasLight();
        boolean nextL = next != null && next.hasLight();
        if (nextL) {
            lightTable.put(dim, posLong, next);
            if (!prevL) addLightChunk(lightChunks, dim, posLong);
        } else if (prevL) {
            lightTable.remove(dim, posLong);
            removeLightChunk(lightChunks, dim, posLong);
        }

        boolean prevF = prev != null && prev.hasFriction();
        boolean nextF = next != null && next.hasFriction();
        if (nextF) {
            frictionTable.put(dim, posLong, next);
        } else if (prevF) {
            frictionTable.remove(dim, posLong);
        }

        int largeDelta = (next != null && next.largeCollision() ? 1 : 0)
            - (prev != null && prev.largeCollision() ? 1 : 0);
        int lightDelta = (nextL ? 1 : 0) - (prevL ? 1 : 0);
        int frictionDelta = (nextF ? 1 : 0) - (prevF ? 1 : 0);
        if (remote) {
            if (largeDelta != 0) remoteLargeImitateCount += largeDelta;
            if (lightDelta != 0) remoteLightImitateCount += lightDelta;
            if (frictionDelta != 0) remoteFrictionImitateCount += frictionDelta;
        } else {
            if (largeDelta != 0) largeImitateCount += largeDelta;
            if (lightDelta != 0) lightImitateCount += lightDelta;
            if (frictionDelta != 0) frictionImitateCount += frictionDelta;
        }
        if (lightDelta != 0 || frictionDelta != 0) {
            refreshFastFlags();
        }
    }

    private static int fastDimensionId(Level lvl) {
        ResourceKey<Level> key = lvl.dimension();
        if (key == null || Level.OVERWORLD.equals(key)) return 0;
        if (Level.NETHER.equals(key)) return -1;
        if (Level.END.equals(key)) return 1;
        Integer cached = CUSTOM_DIM_IDS.get(key);
        if (cached != null) return cached.intValue();
        int id = Mc264WorldIdentity.dimensionId(key);
        CUSTOM_DIM_IDS.putIfAbsent(key, Integer.valueOf(id));
        return id;
    }

    static void reset() {
        synchronized (IMITATE_LOCK) {
            IMITATES.clear();
            LIGHT_TABLE.clear();
            FRICTION_TABLE.clear();
            LIGHT_CHUNKS.clear();
            imitateCount = 0;
            largeImitateCount = 0;
            lightImitateCount = 0;
            frictionImitateCount = 0;
            refreshFastFlags();
        }
        CUSTOM_DIM_IDS.clear();
        Mc264CollisionPolicy.reset();
        Mc264FakePlayer.reset();
        Mc264VirtualRedstone.reset();
        Mc264BlockLifecycle.reset();
        Mc264CreakingHeart.reset();
    }

    static void resetRemoteClient() {
        synchronized (REMOTE_IMITATE_LOCK) {
            REMOTE_IMITATES.clear();
            REMOTE_LIGHT_TABLE.clear();
            REMOTE_FRICTION_TABLE.clear();
            REMOTE_LIGHT_CHUNKS.clear();
            remoteImitateCount = 0;
            remoteLargeImitateCount = 0;
            remoteLightImitateCount = 0;
            remoteFrictionImitateCount = 0;
            refreshFastFlags();
        }
    }

    static boolean clearImitatesBySlot(int slot) {
        return clearImitatesBySlot(Mc264Adapter.activeAdapter(), slot);
    }

    static boolean clearImitatesBySlot(Mc264Adapter ad, int slot) {
        if (imitateCount == 0 || slot < 0) return false;
        boolean removed = false;
        ArrayList<DimPos> lightRemoved = null;
        synchronized (IMITATE_LOCK) {
            var it = IMITATES.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<DimPos, ImitateEntry> me = it.next();
                ImitateEntry v = me.getValue();
                if (v.ownerSlot() == slot) {
                    DimPos k = me.getKey();
                    it.remove();
                    removed = true;
                    applyIndexDelta(false, k.dim(), k.posLong(), v, null);
                    if (v.hasLight()) {
                        if (lightRemoved == null) lightRemoved = new ArrayList<>();
                        lightRemoved.add(k);
                    }
                }
            }
            if (removed) {
                imitateCount = IMITATES.size();
            }
        }
        if (lightRemoved != null) {
            for (int i = 0; i < lightRemoved.size(); i++) {
                DimPos dp = lightRemoved.get(i);
                notifyImitateLight(ad, null, dp.dim(), dp.posLong());
            }
        }
        return removed;
    }

    static void clearRemoteImitatesBySlot(int slot) {
        if (remoteImitateCount == 0 || slot < 0) return;
        ArrayList<DimPos> lightRemoved = null;
        synchronized (REMOTE_IMITATE_LOCK) {
            boolean removed = false;
            var it = REMOTE_IMITATES.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<DimPos, ImitateEntry> me = it.next();
                ImitateEntry v = me.getValue();
                if (v.ownerSlot() == slot) {
                    DimPos k = me.getKey();
                    it.remove();
                    removed = true;
                    applyIndexDelta(true, k.dim(), k.posLong(), v, null);
                    if (v.hasLight()) {
                        if (lightRemoved == null) lightRemoved = new ArrayList<>();
                        lightRemoved.add(k);
                    }
                }
            }
            if (removed) {
                remoteImitateCount = REMOTE_IMITATES.size();
            }
        }
        if (lightRemoved != null) {
            for (int i = 0; i < lightRemoved.size(); i++) {
                DimPos dp = lightRemoved.get(i);
                notifyClientLightCheck(dp.dim(), dp.posLong(), false);
            }
        }
    }

    static List<ImitateSnapshot> snapshotImitates() {
        if (imitateCount == 0) return List.of();
        ArrayList<ImitateSnapshot> out = new ArrayList<>(IMITATES.size());
        for (Map.Entry<DimPos, ImitateEntry> e : IMITATES.entrySet()) {
            ImitateEntry v = e.getValue();
            out.add(new ImitateSnapshot(e.getKey().dim(), e.getKey().posLong(),
                v.state(), v.maxDestroyProgress(), v.flags(), v.ownerSlot()));
        }
        return out;
    }

    static void applyRemoteImitate(Mc264Adapter ad, int dim, long posLong, int stateId, float maxProg, int flags, int ownerSlot) {
        if (!Float.isFinite(maxProg) || maxProg < 0.0f || (flags & ~IMITATE_FLAGS_MASK) != 0) return;
        DimPos key = new DimPos(dim, posLong);
        if (flags == 0 || (stateId == 0 && flags != IMITATE_EMPTY_OUTLINE)) {
            ImitateEntry prev;
            synchronized (REMOTE_IMITATE_LOCK) {
                prev = REMOTE_IMITATES.remove(key);
                if (prev != null) {
                    remoteImitateCount = REMOTE_IMITATES.size();
                    applyIndexDelta(true, dim, posLong, prev, null);
                }
            }
            if (prev != null && prev.hasLight()) {
                notifyClientLightCheck(dim, posLong, false);
            }
            return;
        }
        BlockState target = null;
        if (stateId != 0) {
            target = ad != null ? ad.resolveBlockState(stateId, "remote_block_imitate") : null;
            if (target == null || target.isAir()) return;
        }
        ImitateEntry next = makeEntry(target, maxProg, flags, ownerSlot);
        ImitateEntry prev;
        synchronized (REMOTE_IMITATE_LOCK) {
            if (!REMOTE_IMITATES.containsKey(key) && REMOTE_IMITATES.size() >= MAX_IMITATE_ENTRIES) return;
            prev = REMOTE_IMITATES.put(key, next);
            remoteImitateCount = REMOTE_IMITATES.size();
            applyIndexDelta(true, dim, posLong, prev, next);
        }
        if (lightChanged(prev, next)) {
            notifyClientLightCheck(dim, posLong, false);
        }
    }

    private static ImitateEntry lookupImitate(Level lvl, int dim, long posLong) {
        DimPos key = new DimPos(dim, posLong);
        if (lvl.isClientSide() && remoteImitateCount > 0) {
            return REMOTE_IMITATES.get(key);
        }
        return imitateCount > 0 ? IMITATES.get(key) : null;
    }

    private static ImitateEntry lookupLightEntry(Level lvl, int dim, long posLong) {
        if (lvl.isClientSide() && remoteImitateCount > 0) {
            return remoteLightImitateCount > 0 ? REMOTE_LIGHT_TABLE.get(dim, posLong) : null;
        }
        return lightImitateCount > 0 ? LIGHT_TABLE.get(dim, posLong) : null;
    }

    private static Set<Long> lookupLightChunk(Level lvl, int dim, int chunkX, int chunkZ) {
        if (lvl.isClientSide() && remoteImitateCount > 0) {
            return remoteLightImitateCount > 0
                ? REMOTE_LIGHT_CHUNKS.get(new DimPos(dim, ChunkPos.pack(chunkX, chunkZ)))
                : null;
        }
        return lightImitateCount > 0
            ? LIGHT_CHUNKS.get(new DimPos(dim, ChunkPos.pack(chunkX, chunkZ)))
            : null;
    }

    private static ImitateEntry lookupFrictionEntry(Level lvl, int dim, long posLong) {
        if (lvl.isClientSide() && remoteImitateCount > 0) {
            return remoteFrictionImitateCount > 0 ? REMOTE_FRICTION_TABLE.get(dim, posLong) : null;
        }
        return frictionImitateCount > 0 ? FRICTION_TABLE.get(dim, posLong) : null;
    }

    static void registerBlockFlags(Block blk, McntDefs.BlockExtras ex) {
        if (blk == null || ex == null) return;
        if (ex.hasFlag(McntDefs.MBLX_BURNING_PATH)) {
            BURNING_PATH_BLOCKS.add(blk);
        } else {
            BURNING_PATH_BLOCKS.remove(blk);
        }
        if (ex.hasFlag(McntDefs.MBLX_WATER_EXTINGUISHES)) {
            WATER_EXTINGUISH_BLOCKS.add(blk);
        } else {
            WATER_EXTINGUISH_BLOCKS.remove(blk);
        }
        burningCount = BURNING_PATH_BLOCKS.size();
        extinguishCount = WATER_EXTINGUISH_BLOCKS.size();
        Mc264BlockLifecycle.registerBlockFlags(blk, ex);
        Mc264CreakingHeart.registerBlockFlags(blk, ex);
    }

    /** Registers or clears a block's {@code MEXT}/{@code MBX2} piston stickiness mode ({@code STICKY_*}). */
    static void registerBlockSticky(Block blk, int stickyMode) {
        if (blk == null) return;
        if (stickyMode > com.marrow.hostcore.McntExtDir.STICKY_NONE
            && stickyMode <= com.marrow.hostcore.McntExtDir.STICKY_MODE_MAX) {
            STICKY_BLOCKS.put(blk, Integer.valueOf(stickyMode));
        } else {
            STICKY_BLOCKS.remove(blk);
        }
        stickyCount = STICKY_BLOCKS.size();
    }

    /** {@code PistonStructureResolver.isSticky(BlockState)} tailFilterReturn for {@code MBX2 STICKY_*}. */
    public static boolean filterPistonIsSticky(boolean orig, BlockState state) {
        if (orig || state == null) return orig;
        if (stickyCount != 0 && STICKY_BLOCKS.containsKey(state.getBlock())) return true;
        return Mc264IndustryOps.filterPistonIsSticky(false, state);
    }

    /** {@code PistonStructureResolver.canStickToEachOther(BlockState, BlockState)} tailFilterReturn. */
    public static boolean filterPistonCanStick(boolean orig, BlockState a, BlockState b) {
        if (a == null || b == null) return orig;
        if (stickyCount == 0) return Mc264IndustryOps.filterPistonCanStick(orig, a, b);
        Block ba = a.getBlock();
        Block bb = b.getBlock();
        Integer maObj = STICKY_BLOCKS.get(ba);
        Integer mbObj = STICKY_BLOCKS.get(bb);
        if (maObj == null && mbObj == null) return Mc264IndustryOps.filterPistonCanStick(orig, a, b);
        int ma = maObj != null ? maObj.intValue() : com.marrow.hostcore.McntExtDir.STICKY_NONE;
        int mb = mbObj != null ? mbObj.intValue() : com.marrow.hostcore.McntExtDir.STICKY_NONE;
        return canStickModes(
            ma, mb, ba == bb,
            a.is(net.minecraft.world.level.block.Blocks.SLIME_BLOCK) || Mc264IndustryOps.isStickySlime(a),
            a.is(net.minecraft.world.level.block.Blocks.HONEY_BLOCK),
            b.is(net.minecraft.world.level.block.Blocks.SLIME_BLOCK) || Mc264IndustryOps.isStickySlime(b),
            b.is(net.minecraft.world.level.block.Blocks.HONEY_BLOCK)
        );
    }

    /** Symmetric pure-Java stickiness evaluation for {@code MBX2 STICKY_*} and vanilla slime/honey. */
    public static boolean canStickModes(
        int modeA, int modeB, boolean sameBlock,
        boolean aSlime, boolean aHoney, boolean bSlime, boolean bHoney
    ) {
        boolean aSticky = modeA != 0 || aSlime || aHoney;
        boolean bSticky = modeB != 0 || bSlime || bHoney;
        if (!aSticky && !bSticky) return false;
        return acceptsStick(modeA, aSlime, aHoney, modeB, bSticky, bSlime, bHoney, sameBlock)
            && acceptsStick(modeB, bSlime, bHoney, modeA, aSticky, aSlime, aHoney, sameBlock);
    }

    private static boolean acceptsStick(
        int selfMode, boolean selfSlime, boolean selfHoney,
        int otherMode, boolean otherSticky, boolean otherSlime, boolean otherHoney,
        boolean sameBlock
    ) {
        if (selfMode == com.marrow.hostcore.McntExtDir.STICKY_NONE) {
            if (selfSlime) return !otherHoney;
            if (selfHoney) return !otherSlime;
            return true;
        }
        return switch (selfMode) {
            case com.marrow.hostcore.McntExtDir.STICKY_ALL -> true;
            case com.marrow.hostcore.McntExtDir.STICKY_SELF_ONLY -> sameBlock;
            case com.marrow.hostcore.McntExtDir.STICKY_NOT_SELF -> !sameBlock;
            case com.marrow.hostcore.McntExtDir.STICKY_GROUP_A,
                 com.marrow.hostcore.McntExtDir.STICKY_GROUP_B,
                 com.marrow.hostcore.McntExtDir.STICKY_GROUP_C,
                 com.marrow.hostcore.McntExtDir.STICKY_GROUP_D ->
                !otherSticky || otherMode == selfMode || otherMode == com.marrow.hostcore.McntExtDir.STICKY_ALL;
            default -> false;
        };
    }

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_SET_BLOCK_FLAGS -> hcSetBlockFlags(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_LEVEL_EVENT -> hcLevelEvent(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_LID_SET -> hcBlockLidSet(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SET_BLOCK_IMITATE -> hcSetBlockImitate(ad, in, inLen, out, outCap);
            default -> Mc264RedstoneWire.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static int hcSetBlockFlags(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 24) return HostCallCodec.HC_ERR_BAD_ARG;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        int flags = HostCallCodec.getLe32(in, 20);
        if ((flags & ~SET_BLOCK_FLAGS_MASK) != 0) return replyBool(out, outCap, false);
        boolean relocating = (flags & SET_BLOCK_FLAG_RELOCATING) != 0;
        int mcFlags = flags & ~SET_BLOCK_FLAG_RELOCATING;
        if (Mc264CustomFeatures.hasActiveScope()) {
            return replyBool(out, outCap, Mc264CustomFeatures.setBlockInActiveScope(ad, dim, x, y, z, stateId, mcFlags));
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) return replyBool(out, outCap, false);
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos) || !lvl.hasChunk(x >> 4, z >> 4)) return replyBool(out, outCap, false);
        BlockState state = ad.resolveBlockState(stateId, "set_block_flags");
        if (state == null) return replyBool(out, outCap, false);
        if (relocating) {
            if (Mc264FakePlayer.isOperatorOnlyBlock(lvl, pos, lvl.getBlockState(pos))
                || Mc264FakePlayer.isOperatorOnlyBlockState(state)) {
                return replyBool(out, outCap, false);
            }
        }
        boolean ok;
        if (relocating) {
            HostCoreRuntime rt = ad.runtime();
            rt.enterBlockRelocating();
            try {
                ok = lvl.setBlock(pos, state, mcFlags, 512);
            } finally {
                rt.exitBlockRelocating();
            }
        } else {
            ok = lvl.setBlock(pos, state, mcFlags, 512);
        }
        return replyBool(out, outCap, ok);
    }

    /** Returns {@code true} when {@code eventId} is in the safe {@code WorldWrite.level_event} allowlist. */
    static boolean isAllowedLevelEvent(int eventId) {
        return (eventId >= 1000 && eventId <= 1004)
            || eventId == 1009
            || eventId == 1010
            || eventId == 1500
            || eventId == 1505
            || eventId == 2000
            || eventId == 2001
            || eventId == 2004
            || eventId == 2009
            || eventId == 2011
            || (eventId >= 3003 && eventId <= 3005);
    }

    private static int hcLevelEvent(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 24) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        int dim = HostCallCodec.getLe32(in, 0);
        int eventId = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        int data = HostCallCodec.getLe32(in, 20);
        if (!isAllowedLevelEvent(eventId)) return replyBool(out, outCap, false);
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) return replyBool(out, outCap, false);
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) return replyBool(out, outCap, false);
        int resolvedData = data;
        if (eventId == 2001) {
            BlockState bs = ad.resolveBlockState(data, "level_event_2001");
            if (bs == null || bs.isAir()) return replyBool(out, outCap, false);
            resolvedData = Block.getId(bs);
        }
        lvl.levelEvent(null, eventId, pos, resolvedData);
        return replyBool(out, outCap, true);
    }

    /**
     * Handles {@link HostCallCodec#HC_BLOCK_LID_SET} ({@code 17 B -> 1 B} bool):
     * {@code dim: i32, x: i32, y: i32, z: i32, open: u8 (0|1)}.
     */
    static int hcBlockLidSet(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.BLOCK_LID_SET_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int openByte = in[16] & 0xFF;
        if (openByte > 1) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null) {
            return replyBool(out, outCap, false);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return replyBool(out, outCap, false);
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        ServerLevel lvl = ad.levelForDim(dim);
        return replyBool(out, outCap, setBlockLid(lvl, new BlockPos(x, y, z), openByte == 1));
    }

    /** Returns {@code true} when {@code be} supports vanilla {@code EVENT_SET_OPEN_COUNT = 1} lid control. */
    static boolean supportsBlockLid(net.minecraft.world.level.block.entity.BlockEntity be) {
        return be instanceof net.minecraft.world.level.block.entity.ChestBlockEntity
            || be instanceof net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity
            || be instanceof net.minecraft.world.level.block.entity.EnderChestBlockEntity;
    }

    /**
     * Broadcasts vanilla lid-open block event {@code 1} ({@code open ? 1 : 0}) for a loaded chest,
     * shulker box, or ender chest at {@code pos}. For a joined double chest, also updates its
     * connected partner half when loaded and matching block, facing, and opposite {@code ChestType}.
     */
    static boolean setBlockLid(ServerLevel lvl, BlockPos pos, boolean open) {
        if (lvl == null || pos == null || !lvl.isInValidBounds(pos)
            || !lvl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        BlockState state = lvl.getBlockState(pos);
        net.minecraft.world.level.block.entity.BlockEntity be = lvl.getBlockEntity(pos);
        if (!supportsBlockLid(be)) {
            return false;
        }
        int param = open ? 1 : 0;
        Block block = state.getBlock();
        lvl.blockEvent(pos, block, net.minecraft.world.level.block.ChestBlock.EVENT_SET_OPEN_COUNT, param);
        if (block instanceof net.minecraft.world.level.block.ChestBlock
            && !(block instanceof MarrowBlockBases.MarrowChestRef mcr && !mcr.allowsDouble())
            && state.hasProperty(net.minecraft.world.level.block.ChestBlock.TYPE)
            && state.hasProperty(net.minecraft.world.level.block.ChestBlock.FACING)) {
            net.minecraft.world.level.block.state.properties.ChestType type =
                state.getValue(net.minecraft.world.level.block.ChestBlock.TYPE);
            if (type != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
                BlockPos partnerPos = net.minecraft.world.level.block.ChestBlock.getConnectedBlockPos(pos, state);
                if (lvl.isInValidBounds(partnerPos)
                    && lvl.hasChunk(partnerPos.getX() >> 4, partnerPos.getZ() >> 4)) {
                    BlockState partner = lvl.getBlockState(partnerPos);
                    if (partner.is(block)
                        && partner.getValue(net.minecraft.world.level.block.ChestBlock.TYPE) == type.getOpposite()
                        && partner.getValue(net.minecraft.world.level.block.ChestBlock.FACING)
                            == state.getValue(net.minecraft.world.level.block.ChestBlock.FACING)
                        && lvl.getBlockEntity(partnerPos) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity) {
                        lvl.blockEvent(partnerPos, block,
                            net.minecraft.world.level.block.ChestBlock.EVENT_SET_OPEN_COUNT, param);
                    }
                }
            }
        }
        return true;
    }

    private static int hcSetBlockImitate(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 28 && inLen != 32) return HostCallCodec.HC_ERR_BAD_ARG;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        float maxProg = Float.intBitsToFloat(HostCallCodec.getLe32(in, 20));
        int flags = HostCallCodec.getLe32(in, 24);
        int ownerSlot = inLen == 32 ? HostCallCodec.getLe32(in, 28) : -1;
        if (!Float.isFinite(maxProg) || maxProg < 0.0f || (flags & ~IMITATE_FLAGS_MASK) != 0) {
            return replyBool(out, outCap, false);
        }
        long posLong = BlockPos.asLong(x, y, z);
        DimPos key = new DimPos(dim, posLong);
        if (flags == 0 || (stateId == 0 && flags != IMITATE_EMPTY_OUTLINE)) {
            ImitateEntry prev;
            synchronized (IMITATE_LOCK) {
                prev = IMITATES.remove(key);
                if (prev != null) {
                    imitateCount = IMITATES.size();
                    applyIndexDelta(false, dim, posLong, prev, null);
                }
            }
            if (prev != null) {
                if ((prev.flags & IMITATE_REDSTONE) != 0) {
                    notifyImitateRedstone(ad, dim, x, y, z);
                }
                if (prev.hasLight()) {
                    notifyImitateLight(ad, null, dim, posLong);
                }
                Mc264CollisionPolicy.broadcastImitateDelta(ad, dim, posLong, 0, 0.0f, 0, ownerSlot);
            }
            return replyBool(out, outCap, true);
        }
        BlockState target = null;
        if (stateId != 0) {
            if (ad == null) return replyBool(out, outCap, false);
            target = ad.resolveBlockState(stateId, "set_block_imitate");
            if (target == null || target.isAir()) {
                return replyBool(out, outCap, false);
            }
        }
        ImitateEntry next = makeEntry(target, maxProg, flags, ownerSlot);
        ImitateEntry prev;
        synchronized (IMITATE_LOCK) {
            if (!IMITATES.containsKey(key) && IMITATES.size() >= MAX_IMITATE_ENTRIES) {
                return replyBool(out, outCap, false);
            }
            prev = IMITATES.put(key, next);
            imitateCount = IMITATES.size();
            applyIndexDelta(false, dim, posLong, prev, next);
        }
        if (((flags & IMITATE_REDSTONE) != 0) || (prev != null && (prev.flags & IMITATE_REDSTONE) != 0)) {
            notifyImitateRedstone(ad, dim, x, y, z);
        }
        if (lightChanged(prev, next)) {
            notifyImitateLight(ad, null, dim, posLong);
        }
        int wireSid = target != null ? Block.getId(target) : 0;
        Mc264CollisionPolicy.broadcastImitateDelta(ad, dim, posLong, wireSid, maxProg, flags, ownerSlot);
        return replyBool(out, outCap, true);
    }

    private static void notifyImitateRedstone(Mc264Adapter ad, int dim, int x, int y, int z) {
        if (ad == null) return;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return;
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null || !sl.hasChunk(x >> 4, z >> 4)) return;
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInValidBounds(pos)) return;
        Block blk = sl.getBlockState(pos).getBlock();
        sl.updateNeighborsAt(pos, blk, null);
    }

    static void checkLevelLightAt(Level lvl, long posLong) {
        if (lvl == null) return;
        int x = BlockPos.getX(posLong);
        int y = BlockPos.getY(posLong);
        int z = BlockPos.getZ(posLong);
        if (!lvl.hasChunk(x >> 4, z >> 4)) return;
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) return;
        ChunkSource cs = lvl.getChunkSource();
        if (cs == null) return;
        LevelLightEngine le = cs.getLightEngine();
        if (le != null && le != LevelLightEngine.EMPTY) {
            le.checkBlock(pos);
        }
    }

    private static void notifyClientLightCheck(int dim, long posLong, boolean afterQueuedLight) {
        Mc264BlockOps.ClientLookup cl = Mc264BlockOps.clientLookup();
        if (cl != null) {
            cl.scheduleLightCheck(dim, posLong, afterQueuedLight);
        }
    }

    private static void notifyImitateLight(Mc264Adapter ad, ServerLevel explicitLevel, int dim, long posLong) {
        MinecraftServer srv = explicitLevel != null
            ? explicitLevel.getServer()
            : (ad != null ? ad.server() : null);
        if (explicitLevel != null) {
            if (srv == null || srv.isSameThread()) {
                checkLevelLightAt(explicitLevel, posLong);
            } else {
                srv.execute(() -> checkLevelLightAt(explicitLevel, posLong));
            }
        } else if (ad != null && srv != null) {
            if (srv.isSameThread()) {
                checkLevelLightAt(ad.levelForDim(dim), posLong);
            } else {
                srv.execute(() -> checkLevelLightAt(ad.levelForDim(dim), posLong));
            }
        }
        if (ad == null || !ad.runtime().isDedicatedServer()) {
            notifyClientLightCheck(dim, posLong, false);
        }
    }

    /** Queues {@code checkBlock} for any active {@link #IMITATE_LIGHT} positions in a newly loaded chunk. */
    static void onChunkLoaded(LevelChunk chunk) {
        if (!hasAnyLightImitates || chunk == null) return;
        Level lvl = chunk.getLevel();
        ChunkPos cp = chunk.getPos();
        if (lvl == null || cp == null) return;
        int dim = fastDimensionId(lvl);
        Set<Long> positions = lookupLightChunk(lvl, dim, cp.x(), cp.z());
        if (positions == null || positions.isEmpty()) return;
        if (lvl.isClientSide()) {
            for (Long plObj : positions) {
                notifyClientLightCheck(dim, plObj.longValue(), true);
            }
            return;
        }
        ChunkSource cs = lvl.getChunkSource();
        LevelLightEngine le = cs != null ? cs.getLightEngine() : null;
        if (le == null || le == LevelLightEngine.EMPTY) return;
        for (Long plObj : positions) {
            long pl = plObj.longValue();
            BlockPos bp = new BlockPos(BlockPos.getX(pl), BlockPos.getY(pl), BlockPos.getZ(pl));
            if (lvl.isInValidBounds(bp)) {
                le.checkBlock(bp);
            }
        }
    }

    /**
     * Keeps {@link #IMITATE_LIGHT} lighting accurate when a block changes without triggering
     * {@code LightEngine.hasDifferentLightProperties} or {@code affectNeighborsAfterRemoval}
     * (for example, {@code set_block_flags} without {@code UPDATE_NEIGHBORS}, or placing a
     * {@link MarrowBlock} after {@code set_block_imitate}).
     */
    static void onBlockChanged(LevelChunk chunk, BlockPos pos) {
        if (!hasAnyLightImitates || chunk == null || pos == null) return;
        Level lvl = chunk.getLevel();
        if (lvl == null) return;
        int dim = fastDimensionId(lvl);
        long pl = pos.asLong();
        if (lookupLightEntry(lvl, dim, pl) == null) return;
        BlockState cur = chunk.getBlockState(pos);
        if (!lvl.isClientSide() && lvl instanceof ServerLevel sl
            && (cur == null || !(cur.getBlock() instanceof MarrowBlock))) {
            clearImitate(sl, dim, pos);
            return;
        }
        checkLevelLightAt(lvl, pl);
    }

    static void clearImitate(int dim, BlockPos pos) {
        clearImitate(null, dim, pos);
    }

    static void clearImitate(ServerLevel level, int dim, BlockPos pos) {
        if (imitateCount == 0 || pos == null) return;
        long pl = pos.asLong();
        ImitateEntry prev;
        synchronized (IMITATE_LOCK) {
            prev = IMITATES.remove(new DimPos(dim, pl));
            if (prev != null) {
                imitateCount = IMITATES.size();
                applyIndexDelta(false, dim, pl, prev, null);
            }
        }
        if (prev != null) {
            Mc264Adapter ad = Mc264Adapter.activeAdapter();
            if (prev.hasLight()) {
                notifyImitateLight(ad, level, dim, pl);
            }
            Mc264CollisionPolicy.broadcastImitateDelta(ad, dim, pl, 0, 0.0f, 0, prev.ownerSlot());
        }
    }

    static ItemStack resolveImitateClone(LevelReader level, BlockPos pos, boolean includeData) {
        if (!hasAnyImitates() || pos == null || !(level instanceof Level lvl) || Boolean.TRUE.equals(IN_IMITATE.get())) {
            return null;
        }
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || e.state == null || (e.flags & IMITATE_CLONE_ITEM) == 0) return null;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            ItemStack stack = e.state.getCloneItemStack(level, pos, includeData);
            if (stack != null && !stack.isEmpty() && (e.flags & IMITATE_CLONE_GHOST_SUFFIX) != 0) {
                stack = stack.copy();
                Component base = stack.getItemName();
                stack.set(DataComponents.ITEM_NAME, base.copy().append("..?"));
            }
            return stack;
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static float applyImitateDestroyProgress(BlockGetter level, BlockPos pos, Player player, float fallback) {
        if (!hasAnyImitates() || pos == null || player == null || Boolean.TRUE.equals(IN_IMITATE.get())) {
            return fallback;
        }
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return fallback;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || e.state == null || (e.flags & IMITATE_DESTROY_PROGRESS) == 0) return fallback;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            float p = e.state.getDestroyProgress(player, level, pos);
            if (e.maxDestroyProgress > 0.0f && p > e.maxDestroyProgress) {
                p = e.maxDestroyProgress;
            }
            return p;
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static VoxelShape resolveImitateShape(Block self, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (!hasAnyImitates() || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) return null;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return null;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null) return null;
        if ((e.flags & IMITATE_EMPTY_OUTLINE) != 0) return Shapes.empty();
        if ((e.flags & IMITATE_SHAPE) == 0 || e.state == null || e.state.getBlock() == self) return null;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getShape(level, pos, ctx);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static VoxelShape resolveImitateInteractionShape(Block self, BlockGetter level, BlockPos pos) {
        if (!hasAnyImitates() || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) return null;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return null;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null) return null;
        if ((e.flags & IMITATE_EMPTY_OUTLINE) != 0) return Shapes.empty();
        if ((e.flags & IMITATE_SHAPE) == 0 || e.state == null || e.state.getBlock() == self) return null;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getInteractionShape(level, pos);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static VoxelShape resolveImitateVisualShape(Block self, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (!hasAnyImitates() || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) return null;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return null;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null) return null;
        if ((e.flags & IMITATE_EMPTY_OUTLINE) != 0) return Shapes.empty();
        if ((e.flags & IMITATE_SHAPE) == 0 || e.state == null || e.state.getBlock() == self) return null;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getVisualShape(level, pos, ctx);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    /**
     * {@code redirectInvoke} hook replacing {@code BlockState.hasLargeCollisionShape()} inside
     * {@code BlockCollisions.computeNext()}.
     *
     * <p>Minecraft computes {@code BlockStateBase.Cache.largeCollisionShape} once at registration
     * from the base {@link MarrowBlock} shape, so {@code BlockCollisions} skips the 1-block outer
     * cursor shell for a {@link MarrowBlock} imitating a fence, wall, or closed fence gate via
     * {@link #IMITATE_COLLISION_SHAPE}. Returning {@code true} for those positions lets entities
     * collide with shapes extending past the unit cube without disabling static shape caching on
     * unrelated blocks.
     */
    public static boolean hasLargeCollisionShape(BlockState state, CollisionGetter level, BlockPos pos) {
        if (state.hasLargeCollisionShape()) return true;
        if (largeImitateCount == 0 && remoteLargeImitateCount == 0) return false;
        if (pos == null || !(state.getBlock() instanceof MarrowBlock)) return false;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return false;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        return e != null && e.largeCollision() && e.state.getBlock() != state.getBlock();
    }

    static VoxelShape resolveImitateCollisionShape(Block self, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (!hasAnyImitates() || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) return null;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return null;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || (e.flags & IMITATE_COLLISION_SHAPE) == 0 || e.state == null || e.state.getBlock() == self) {
            return null;
        }
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getCollisionShape(level, pos, ctx);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static float resolveImitateExplosionResistance(Level lvl, int dim, long posLong, Block self) {
        if (!hasAnyImitates() || lvl == null) return -1.0f;
        ImitateEntry e = lookupImitate(lvl, dim, posLong);
        if (e == null || (e.flags & IMITATE_EXPLOSION_RESISTANCE) == 0 || e.state == null || e.state.getBlock() == self) {
            return -1.0f;
        }
        return e.state.getBlock().getExplosionResistance();
    }

    static int resolveImitateOwnSignal(Block self, Level lvl, BlockPos pos) {
        if (!hasAnyImitates() || lvl == null || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) {
            return 0;
        }
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || (e.flags & IMITATE_REDSTONE) == 0 || e.state == null || e.state.getBlock() == self) {
            return 0;
        }
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getOwnSignal(lvl, pos);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static int resolveImitateSignal(Block self, Level lvl, BlockPos pos, Direction direction, boolean direct) {
        if (!hasAnyImitates() || lvl == null || pos == null || direction == null || Boolean.TRUE.equals(IN_IMITATE.get())) {
            return 0;
        }
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || (e.flags & IMITATE_REDSTONE) == 0 || e.state == null || e.state.getBlock() == self) {
            return 0;
        }
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return direct ? e.state.getDirectSignal(lvl, pos, direction) : e.state.getSignal(lvl, pos, direction);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    private static int lookupLightEmission(Level lvl, int dim, long posLong, Block self) {
        ImitateEntry e = lookupLightEntry(lvl, dim, posLong);
        if (e == null || !e.hasLight() || e.state == null || e.state.getBlock() == self) {
            return -1;
        }
        return Math.clamp(e.state.getLightEmission(), 0, 15);
    }

    /**
     * {@code redirectInvoke} hook replacing {@code BlockState.getLightEmission()} inside
     * {@code BlockLightEngine.getEmission(long, BlockState)}. Lock-free and zero-allocation on
     * read so it is safe on the {@code ServerLighting} thread.
     */
    public static int getBlockLightEmission(BlockState state, LightChunkGetter chunkSource, long posLong) {
        if (!hasAnyLightImitates) return state.getLightEmission();
        Block self = state.getBlock();
        if (!(self instanceof MarrowBlock) || chunkSource == null) return state.getLightEmission();
        Level lvl = Mc264CollisionPolicy.levelOf(chunkSource.getLevel());
        if (lvl == null) return state.getLightEmission();
        int em = lookupLightEmission(lvl, fastDimensionId(lvl), posLong, self);
        return em >= 0 ? em : state.getLightEmission();
    }

    /**
     * {@code redirectInvoke} hook replacing {@code BlockState.getLightEmission()} inside
     * {@code BlockLightEngine.lambda$propagateLightSources$0(BlockPos, BlockState)}.
     */
    public static int getBlockLightEmissionAt(BlockState state, LightChunkGetter chunkSource, BlockPos pos) {
        if (!hasAnyLightImitates || pos == null) return state.getLightEmission();
        return getBlockLightEmission(state, chunkSource, pos.asLong());
    }

    /**
     * {@code redirectInvoke} hook replacing {@code BlockState.getLightEmission()} inside
     * {@code BlockGetter.getLightEmission(BlockPos)} (covering {@code Level.getLightEmission}).
     */
    public static int getLightEmission(BlockState state, BlockGetter getter, BlockPos pos) {
        if (!hasAnyLightImitates || pos == null) return state.getLightEmission();
        Block self = state.getBlock();
        if (!(self instanceof MarrowBlock)) return state.getLightEmission();
        Level lvl = Mc264CollisionPolicy.levelOf(getter);
        if (lvl == null) return state.getLightEmission();
        int em = lookupLightEmission(lvl, fastDimensionId(lvl), pos.asLong(), self);
        return em >= 0 ? em : state.getLightEmission();
    }

    /**
     * {@code redirectInvoke} hook replacing {@code LightChunk.findBlockLightSources(BiConsumer)}
     * inside {@code BlockLightEngine.propagateLightSources(ChunkPos)} so {@link #IMITATE_LIGHT}
     * blocks with base emission {@code 0} are seeded on chunk relight, and blocks with non-zero
     * base emission imitating {@code 0} are skipped.
     */
    public static void findBlockLightSources(
        LightChunk chunk,
        BiConsumer<BlockPos, BlockState> consumer,
        LightChunkGetter chunkSource,
        ChunkPos chunkPos
    ) {
        if (!hasAnyLightImitates || chunkSource == null || chunkPos == null) {
            chunk.findBlockLightSources(consumer);
            return;
        }
        Level lvl = Mc264CollisionPolicy.levelOf(chunkSource.getLevel());
        if (lvl == null) {
            chunk.findBlockLightSources(consumer);
            return;
        }
        int dim = fastDimensionId(lvl);
        Set<Long> positions = lookupLightChunk(lvl, dim, chunkPos.x(), chunkPos.z());
        if (positions == null || positions.isEmpty()) {
            chunk.findBlockLightSources(consumer);
            return;
        }
        chunk.findBlockLightSources((bp, st) -> {
            if (st != null && st.getBlock() instanceof MarrowBlock
                && lookupLightEmission(lvl, dim, bp.asLong(), st.getBlock()) >= 0) {
                return;
            }
            consumer.accept(bp, st);
        });
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (Long plObj : positions) {
            long pl = plObj.longValue();
            mp.set(pl);
            if (chunk.isOutsideBuildHeight(mp.getY())) continue;
            BlockState cur = chunk.getBlockState(mp);
            if (cur == null) continue;
            Block self = cur.getBlock();
            if (!(self instanceof MarrowBlock)) continue;
            if (lookupLightEmission(lvl, dim, pl, self) > 0) {
                consumer.accept(mp, cur);
            }
        }
    }

    /** Validates and clamps an imitated block friction value to {@code (0.0, 1.0]}. */
    static float sanitizeFriction(float candidate, float fallback) {
        if (!Float.isFinite(candidate) || candidate <= 0.0f) return fallback;
        return Math.min(candidate, MAX_IMITATE_FRICTION);
    }

    /** Validates and clamps an imitated block speed or jump factor to {@code [0.0, 16.0]}. */
    static float sanitizeMovementFactor(float candidate, float fallback) {
        if (!Float.isFinite(candidate) || candidate < 0.0f) return fallback;
        return Math.min(candidate, MAX_IMITATE_MOVEMENT_FACTOR);
    }

    /**
     * Returns the imitated {@link Block} for {@link #IMITATE_FRICTION} at {@code (entity.level(), pos)},
     * or {@code block} itself when inactive, not a {@link MarrowBlock}, or self-imitating.
     */
    static Block resolveImitateFrictionBlock(Block block, Entity entity, BlockPos pos) {
        if (!hasAnyFrictionImitates || !(block instanceof MarrowBlock) || entity == null || pos == null) {
            return block;
        }
        Level lvl = entity.level();
        if (lvl == null) return block;
        ImitateEntry e = lookupFrictionEntry(lvl, fastDimensionId(lvl), pos.asLong());
        if (e == null || !e.hasFriction() || e.state == null) return block;
        Block target = e.state.getBlock();
        return target != block ? target : block;
    }

    /**
     * {@code redirectInvoke} hook replacing {@code Block.getFriction()} in {@code ItemEntity.tick},
     * {@code ExperienceOrb.tick}, and {@code Leashable.angularFriction}.
     */
    public static float getBlockFrictionBelow(Block block, Entity entity) {
        if (!hasAnyFrictionImitates || !(block instanceof MarrowBlock) || entity == null) {
            return block.getFriction();
        }
        Block effective = resolveImitateFrictionBlock(block, entity, entity.getBlockPosBelowThatAffectsMyMovement());
        float base = block.getFriction();
        return effective == block ? base : sanitizeFriction(effective.getFriction(), base);
    }

    /**
     * {@code redirectInvoke} hook replacing {@code Block.getFriction()} in
     * {@code AbstractBoat.getGroundFriction()}.
     */
    public static float getBlockFrictionAt(Block block, Entity entity, BlockPos pos) {
        boolean anyImitate = hasAnyFrictionImitates && block instanceof MarrowBlock && entity != null && pos != null;
        if (!anyImitate && !Mc264ServerPolicy.hasAnyBoatFriction()) {
            return block.getFriction();
        }
        Block effective = anyImitate ? resolveImitateFrictionBlock(block, entity, pos) : block;
        float base = block.getFriction();
        float fallback = effective == block ? base : sanitizeFriction(effective.getFriction(), base);
        return Mc264ServerPolicy.resolveBoatFriction(effective, entity, fallback);
    }

    /**
     * {@code redirectInvoke} hook replacing both {@code Block.getSpeedFactor()} calls in
     * {@code Entity.getBlockSpeedFactor()} ({@code below=false} for {@code blockPosition()},
     * {@code below=true} for {@code getBlockPosBelowThatAffectsMyMovement()}).
     */
    public static float getBlockSpeedFactor(Block block, Entity entity, boolean below) {
        if (!hasAnyFrictionImitates || !(block instanceof MarrowBlock) || entity == null) {
            return block.getSpeedFactor();
        }
        BlockPos pos = below ? entity.getBlockPosBelowThatAffectsMyMovement() : entity.blockPosition();
        Block effective = resolveImitateFrictionBlock(block, entity, pos);
        float base = block.getSpeedFactor();
        return effective == block ? base : sanitizeMovementFactor(effective.getSpeedFactor(), base);
    }

    /**
     * {@code redirectInvoke} hook replacing both {@code Block.getJumpFactor()} calls in
     * {@code Entity.getBlockJumpFactor()} ({@code below=false} for {@code blockPosition()},
     * {@code below=true} for {@code getBlockPosBelowThatAffectsMyMovement()}).
     */
    public static float getBlockJumpFactor(Block block, Entity entity, boolean below) {
        if (!hasAnyFrictionImitates || !(block instanceof MarrowBlock) || entity == null) {
            return block.getJumpFactor();
        }
        BlockPos pos = below ? entity.getBlockPosBelowThatAffectsMyMovement() : entity.blockPosition();
        Block effective = resolveImitateFrictionBlock(block, entity, pos);
        float base = block.getJumpFactor();
        return effective == block ? base : sanitizeMovementFactor(effective.getJumpFactor(), base);
    }

    /** Returns {@code true} when {@code entity} is a {@link LivingEntity} wearing {@code minecraft:frost_walker}. */
    static boolean hasFrostWalker(Entity entity) {
        if (!(entity instanceof LivingEntity le) || le.level() == null) return false;
        Optional<Holder.Reference<Enchantment>> fw =
            le.level().registryAccess().lookup(Registries.ENCHANTMENT).flatMap(r -> r.get(Enchantments.FROST_WALKER));
        return fw.isPresent() && EnchantmentHelper.getEnchantmentLevel(fw.get(), le) > 0;
    }

    /**
     * {@code headFilterFloatOrVeto} hook on {@code ItemEntity.hurtServer(ServerLevel, DamageSource, float)}.
     * Reuses {@code HOOK_COMBAT_DAMAGE} with {@link HostCoreRuntime#COMBAT_FLAG_ITEM_ENTITY}.
     */
    public static float onItemEntityHurt(ItemEntity victim, ServerLevel level, DamageSource source, float amount) {
        float safeAmount = Float.isFinite(amount) && amount > 0.0f ? amount : 0.0f;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || victim == null || level == null) return safeAmount;
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_COMBAT_DAMAGE) == 0L) return safeAmount;
        Entity attacker = source != null ? source.getEntity() : null;
        long dtHash = 0L;
        int flags = HostCoreRuntime.COMBAT_FLAG_ITEM_ENTITY;
        if (source != null) {
            Optional<ResourceKey<DamageType>> dtKey = source.typeHolder().unwrapKey();
            if (dtKey.isPresent()) {
                dtHash = Xxh64.hash(dtKey.get().identifier().toString());
            }
            flags |= Mc264Adapter.combatFlagsFor(source, attacker);
        }
        ItemStack stack = victim.getItem();
        long itemHash = 0L;
        if (stack != null && !stack.isEmpty()) {
            Identifier iid = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (iid != null) itemHash = Xxh64.hash(iid.toString());
        }
        BlockPos bp = victim.blockPosition();
        return rt.dispatchItemEntityHurt(
            attacker != null ? Mc264Adapter.liveEntityId(attacker.getId()) : 0L,
            Mc264Adapter.liveEntityId(victim.getId()),
            dtHash,
            itemHash,
            Mc264Adapter.dimensionId(level),
            bp.getX(), bp.getY(), bp.getZ(),
            safeAmount,
            flags
        );
    }

    /**
     * Redirects {@code ServerPlayer.sendBuildLimitMessage(boolean, int)} inside
     * {@code ServerGamePacketListenerImpl.handleUseItemOn}.
     *
     * <p>Vanilla {@code 26.4.1} unconditionally calls {@code sendBuildLimitMessage(true, maxY)} in
     * the {@code awaitingPositionFromClient != null} branch even when the clicked block is far
     * below {@code maxY} (for example, a back-to-back client-predicted {@code OFF_HAND} packet
     * right after {@code MAIN_HAND} mounts a player onto a seat).
     */
    public static void onSendBuildLimitMessage(
        ServerPlayer player, boolean tooHigh, int limit, ServerboundUseItemOnPacket packet
    ) {
        if (player == null) return;
        if (tooHigh && packet != null && packet.hitResult() != null) {
            int y = packet.hitResult().getBlockPos().getY();
            if (y < limit) {
                return;
            }
            if (player.isPassenger() && packet.hand() == InteractionHand.OFF_HAND) {
                return;
            }
        }
        player.sendBuildLimitMessage(tooHigh, limit);
    }

    /** {@code tailFilterReturn} hook on {@code NodeEvaluator.isBurningBlock(BlockState)}. */
    public static boolean filterIsBurningBlock(boolean orig, BlockState state) {
        if (orig || burningCount == 0 || state == null) return orig;
        if (!BURNING_PATH_BLOCKS.contains(state.getBlock())) return false;
        if (state.hasProperty(BlockStateProperties.LIT)) {
            return Boolean.TRUE.equals(state.getValue(BlockStateProperties.LIT));
        }
        return true;
    }

    /** {@code tail} hook on {@code AbstractThrownPotion.douseFire(BlockPos)}. */
    public static void onPotionDouseFire(AbstractThrownPotion potion, BlockPos pos) {
        if (extinguishCount == 0 || potion == null || pos == null) return;
        Level level = potion.level();
        if (level == null || level.isClientSide()) return;
        BlockState state = level.getBlockState(pos);
        if (!WATER_EXTINGUISH_BLOCKS.contains(state.getBlock())) return;
        if (state.hasProperty(BlockStateProperties.LIT)) {
            if (Boolean.TRUE.equals(state.getValue(BlockStateProperties.LIT))) {
                level.setBlock(pos, state.setValue(BlockStateProperties.LIT, Boolean.FALSE), 3);
                level.playSound(null, pos, SoundEvents.GENERIC_EXTINGUISH_FIRE, SoundSource.BLOCKS, 0.8f, 1.0f);
            }
        } else {
            extinguishUnlitToAir(level, pos);
        }
    }

    /** Extinguishes a non-waterloggable {@code MBLX_WATER_EXTINGUISHES} block (such as a bonfire) to air. */
    static void extinguishUnlitToAir(LevelAccessor level, BlockPos pos) {
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
        level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 1.2f, 0.6f);
        if (level instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.CLOUD, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 5, 0.25, 0.2, 0.25, 0.02);
            sl.sendParticles(ParticleTypes.SMOKE, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 2, 0.2, 0.2, 0.2, 0.01);
        }
    }

    /** Relights an unlit, non-waterlogged {@code LIT} block when hit by a burning projectile. */
    static void tryProjectileRelight(ServerLevel level, BlockPos pos, BlockState state, Projectile projectile) {
        if (projectile == null || !projectile.isOnFire() || !projectile.mayInteract(level, pos)) return;
        if (!state.hasProperty(BlockStateProperties.LIT) || Boolean.TRUE.equals(state.getValue(BlockStateProperties.LIT))) return;
        if (state.hasProperty(BlockStateProperties.WATERLOGGED) && Boolean.TRUE.equals(state.getValue(BlockStateProperties.WATERLOGGED))) return;
        level.setBlock(pos, state.setValue(BlockStateProperties.LIT, Boolean.TRUE), 11);
    }

    /** Rotates 4-way boolean {@code north/east/south/west} properties when all four exist on {@code state}. */
    static BlockState rotateFourWay(BlockState state, Rotation rotation) {
        if (rotation == Rotation.NONE) return state;
        BooleanProperty n = findBool(state, "north");
        BooleanProperty e = findBool(state, "east");
        BooleanProperty s = findBool(state, "south");
        BooleanProperty w = findBool(state, "west");
        if (n == null || e == null || s == null || w == null) return state;
        boolean vn = state.getValue(n);
        boolean ve = state.getValue(e);
        boolean vs = state.getValue(s);
        boolean vw = state.getValue(w);
        return switch (rotation) {
            case CLOCKWISE_90 -> state.setValue(n, vw).setValue(e, vn).setValue(s, ve).setValue(w, vs);
            case CLOCKWISE_180 -> state.setValue(n, vs).setValue(e, vw).setValue(s, vn).setValue(w, ve);
            case COUNTERCLOCKWISE_90 -> state.setValue(n, ve).setValue(e, vs).setValue(s, vw).setValue(w, vn);
            default -> state;
        };
    }

    /** Mirrors 4-way boolean {@code north/east/south/west} properties when the mirrored pair exists. */
    static BlockState mirrorFourWay(BlockState state, Mirror mirror) {
        if (mirror == Mirror.LEFT_RIGHT) {
            BooleanProperty n = findBool(state, "north");
            BooleanProperty s = findBool(state, "south");
            if (n != null && s != null) {
                boolean vn = state.getValue(n);
                return state.setValue(n, state.getValue(s)).setValue(s, vn);
            }
        } else if (mirror == Mirror.FRONT_BACK) {
            BooleanProperty e = findBool(state, "east");
            BooleanProperty w = findBool(state, "west");
            if (e != null && w != null) {
                boolean ve = state.getValue(e);
                return state.setValue(e, state.getValue(w)).setValue(w, ve);
            }
        }
        return state;
    }

    private static BooleanProperty findBool(BlockState state, String name) {
        Property<?> p = state.getBlock().getStateDefinition().getProperty(name);
        return p instanceof BooleanProperty bp ? bp : null;
    }
}