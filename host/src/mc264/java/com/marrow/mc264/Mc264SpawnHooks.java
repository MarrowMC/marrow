package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.monster.PatrollingMonster;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * Zero-tax, zero-reflection Minecraft {@code 26.4.1} hook targets for
 * {@link HostAbi#HOOK_ENTITY_SPAWN}, {@link HostQueryCodec#OP_ENTITY_TYPE_CATEGORIES}, and
 * {@link HostQueryCodec#OP_ENTITY_TYPE_IS_LIVING}.
 *
 * <p>Every spawn hook checks vanilla rules first and gates on a single
 * {@code (activeHooksMask & HOOK_ENTITY_SPAWN) != 0L} test before reading or hashing anything.
 * {@link EntityType} hashes are cached in a flat {@code long[]} indexed by raw registry ID.
 * Chunk-generation spawns on {@code Worker-Main-*} threads use a per-thread 60-byte scratch buffer
 * and serialize through {@link HostCoreRuntime#dispatchServerEvent}.
 */
public final class Mc264SpawnHooks {
    public static final int ENT_CAT_ORDINAL_MASK = 0x0F;
    public static final int ENT_CAT_FLAG_FRIENDLY = 1 << 4;
    public static final int ENT_CAT_FLAG_PERSISTENT = 1 << 5;
    public static final int ENT_CAT_FLAG_CAN_SUMMON = 1 << 6;
    public static final int ENT_CAT_FLAG_FIRE_IMMUNE = 1 << 7;

    private static final ThreadLocal<byte[]> SCRATCH =
        ThreadLocal.withInitial(() -> new byte[ServerEventCodec.ENTITY_SPAWN_EVENT_WITH_SOURCE_BYTES]);
    private static final ThreadLocal<Entity> ACTIVE_FINALIZING_MOB = new ThreadLocal<>();
    private static final ThreadLocal<BaseSpawner> ACTIVE_BLOCK_SPAWNER = new ThreadLocal<>();
    private static final ThreadLocal<BlockPos> ACTIVE_BLOCK_SPAWNER_POS = new ThreadLocal<>();
    private static final AtomicInteger ACTIVE_SPAWNER_TICKS = new AtomicInteger();
    private static final ThreadLocal<SpawnerTickState> SPAWNER_TICK_STATE = new ThreadLocal<>();

    /** Per-invocation state for a {@code BaseSpawner.serverTick} spawn loop while {@code .EntitySpawn} is active (#1918). */
    private static final class SpawnerTickState {
        final BaseSpawner spawner;
        final SpawnerTickState prev;
        boolean inLoop;
        boolean vetoed;
        boolean spawned;
        boolean delayed;

        SpawnerTickState(BaseSpawner spawner, SpawnerTickState prev, boolean inLoop) {
            this.spawner = spawner;
            this.prev = prev;
            this.inLoop = inLoop;
        }
    }
    private static final ThreadLocal<int[]> CHECKED_SPAWN_DEPTH = ThreadLocal.withInitial(() -> new int[1]);
    private static final ThreadLocal<EntitySpawnReason> SCOPED_SPAWN_REASON = new ThreadLocal<>();
    private static final ThreadLocal<ReasonRing> CREATED_REASONS = ThreadLocal.withInitial(ReasonRing::new);

    /** Bounded per-thread ring associating freshly created {@link Mob}s with their {@link EntitySpawnReason}. */
    private static final class ReasonRing {
        private static final int CAP = 8;
        @SuppressWarnings("unchecked")
        private final WeakReference<Entity>[] entities = (WeakReference<Entity>[]) new WeakReference<?>[CAP];
        private final EntitySpawnReason[] reasons = new EntitySpawnReason[CAP];
        private int cursor;

        void put(Entity entity, EntitySpawnReason reason) {
            int slot = cursor;
            cursor = (slot + 1) & (CAP - 1);
            entities[slot] = new WeakReference<>(entity);
            reasons[slot] = reason;
        }

        EntitySpawnReason take(Entity entity) {
            for (int i = 0; i < CAP; i++) {
                WeakReference<Entity> ref = entities[i];
                if (ref != null) {
                    Entity cur = ref.get();
                    if (cur == null) {
                        entities[i] = null;
                        reasons[i] = null;
                    } else if (cur == entity) {
                        EntitySpawnReason r = reasons[i];
                        entities[i] = null;
                        reasons[i] = null;
                        return r;
                    }
                }
            }
            return null;
        }
    }
    private static volatile long[] cachedTypeHashes = new long[0];
    private static volatile TypeHashIndex cachedTypesByHash;

    private Mc264SpawnHooks() {}

    /** Clears the {@link EntityType} hash caches on registry rebuild/swap. */
    static void resetCache() {
        cachedTypeHashes = new long[0];
        cachedTypesByHash = null;
        cachedAttrsByHash = null;
        cachedEffectsByHash = null;
    }

    /** O(1) zero-allocation lookup of {@code xxh64("ns:path", 0)} for {@code type} after warmup. */
    static long entityTypeHash(EntityType<?> type) {
        if (type == null) {
            return 0L;
        }
        int id = BuiltInRegistries.ENTITY_TYPE.getId(type);
        if (id >= 0) {
            long[] table = cachedTypeHashes;
            if (id < table.length) {
                long h = table[id];
                if (h != 0L) {
                    return h;
                }
            }
            Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            long h = key != null ? Xxh64.hash(key.toString()) : 0L;
            int need = Math.max(BuiltInRegistries.ENTITY_TYPE.size(), id + 1);
            if (id >= table.length) {
                long[] grown = java.util.Arrays.copyOf(table, need);
                grown[id] = h;
                cachedTypeHashes = grown;
            } else {
                table[id] = h;
            }
            return h;
        }
        Identifier key = EntityType.getKey(type);
        return key != null ? Xxh64.hash(key.toString()) : 0L;
    }

    /** Packs one {@link EntityType}'s {@link MobCategory} and boolean flags into a single byte. */
    static byte packEntityTypeCategory(EntityType<?> type) {
        if (type == null) {
            return (byte) (MobCategory.MISC.ordinal() & ENT_CAT_ORDINAL_MASK);
        }
        MobCategory cat = type.getCategory();
        int b = (cat != null ? cat.ordinal() : MobCategory.MISC.ordinal()) & ENT_CAT_ORDINAL_MASK;
        if (cat != null && cat.isFriendly()) {
            b |= ENT_CAT_FLAG_FRIENDLY;
        }
        if (cat != null && cat.isPersistent()) {
            b |= ENT_CAT_FLAG_PERSISTENT;
        }
        if (type.canSummon()) {
            b |= ENT_CAT_FLAG_CAN_SUMMON;
        }
        if (type.fireImmune()) {
            b |= ENT_CAT_FLAG_FIRE_IMMUNE;
        }
        return (byte) b;
    }

    /**
     * Handles {@link HostQueryCodec#OP_ENTITY_TYPE_CATEGORIES}: writes {@code total: u32 LE}
     * followed by up to {@code min(total, out.length - 4)} packed bytes aligned 1:1 with
     * {@link Mc264RegistryIds}'s {@code BuiltInRegistries.ENTITY_TYPE.listElements()} order.
     */
    static long handleEntityTypeCategoriesQuery(byte[] in, byte[] out) {
        if (out == null || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int size = BuiltInRegistries.ENTITY_TYPE.size();
        if (size < 0 || size > HostQueryCodec.MAX_ENTITY_TYPE_CATEGORIES) {
            return HostQueryCodec.ERR_OVERSIZED;
        }
        int maxCopy = out.length - 4;
        int total = 0;
        int copied = 0;
        Iterator<Holder.Reference<EntityType<?>>> it = BuiltInRegistries.ENTITY_TYPE.listElements().iterator();
        while (it.hasNext()) {
            Holder.Reference<EntityType<?>> ref = it.next();
            if (ref == null) {
                continue;
            }
            Optional<ResourceKey<EntityType<?>>> keyOpt = ref.unwrapKey();
            if (keyOpt.isEmpty() || !ref.isBound()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            if (copied < maxCopy) {
                out[4 + copied] = packEntityTypeCategory(ref.value());
                copied++;
            }
            total++;
            if (total > HostQueryCodec.MAX_ENTITY_TYPE_CATEGORIES) {
                return HostQueryCodec.ERR_OVERSIZED;
            }
        }
        out[0] = (byte) (total & 0xFF);
        out[1] = (byte) ((total >>> 8) & 0xFF);
        out[2] = (byte) ((total >>> 16) & 0xFF);
        out[3] = (byte) ((total >>> 24) & 0xFF);
        return 4L + copied;
    }

    private static final class TypeHashIndex {
        final int registrySize;
        final long[] keys;
        final EntityType<?>[] values;
        final int mask;

        TypeHashIndex(int registrySize, long[] keys, EntityType<?>[] values) {
            this.registrySize = registrySize;
            this.keys = keys;
            this.values = values;
            this.mask = keys.length - 1;
        }

        EntityType<?> get(long typeHash) {
            int slot = (int) (typeHash ^ (typeHash >>> 32)) & mask;
            while (true) {
                long k = keys[slot];
                if (k == 0L) {
                    return null;
                }
                if (k == typeHash) {
                    return values[slot];
                }
                slot = (slot + 1) & mask;
            }
        }
    }

    private static TypeHashIndex buildTypeHashIndex(int expectedSize) {
        int cap = 16;
        int minCap = Math.max(16, expectedSize * 2);
        while (cap < minCap) {
            cap <<= 1;
        }
        long[] keys = new long[cap];
        EntityType<?>[] values = new EntityType<?>[cap];
        int mask = cap - 1;
        int count = 0;
        boolean complete = true;
        Iterator<Holder.Reference<EntityType<?>>> it = BuiltInRegistries.ENTITY_TYPE.listElements().iterator();
        while (it.hasNext()) {
            Holder.Reference<EntityType<?>> ref = it.next();
            if (ref == null) {
                continue;
            }
            Optional<ResourceKey<EntityType<?>>> keyOpt = ref.unwrapKey();
            if (keyOpt.isEmpty() || !ref.isBound()) {
                complete = false;
                continue;
            }
            long h = Xxh64.hash(keyOpt.get().identifier().toString());
            if (h == 0L) {
                continue;
            }
            if ((count + 1) * 2 > cap) {
                int newCap = cap << 1;
                long[] nk = new long[newCap];
                EntityType<?>[] nv = new EntityType<?>[newCap];
                int nm = newCap - 1;
                for (int i = 0; i < cap; i++) {
                    long ek = keys[i];
                    if (ek == 0L) continue;
                    int s = (int) (ek ^ (ek >>> 32)) & nm;
                    while (nk[s] != 0L) s = (s + 1) & nm;
                    nk[s] = ek;
                    nv[s] = values[i];
                }
                keys = nk;
                values = nv;
                cap = newCap;
                mask = nm;
            }
            int slot = (int) (h ^ (h >>> 32)) & mask;
            while (keys[slot] != 0L && keys[slot] != h) {
                slot = (slot + 1) & mask;
            }
            if (keys[slot] == 0L) {
                keys[slot] = h;
                values[slot] = ref.value();
                count++;
            }
        }
        TypeHashIndex built = new TypeHashIndex(complete && count == expectedSize ? expectedSize : -1, keys, values);
        if (built.registrySize >= 0) {
            cachedTypesByHash = built;
        }
        return built;
    }

    /**
     * Resolves {@code xxh64("ns:path", 0)} to its registered {@link EntityType}, or {@code null}
     * when {@code typeHash == 0} or absent from {@link BuiltInRegistries#ENTITY_TYPE}. Zero-allocation
     * and lock-free after warmup; safe to call from client, server, and chunk-generation threads.
     */
    static EntityType<?> resolveEntityTypeByHash(long typeHash) {
        if (typeHash == 0L) {
            return null;
        }
        int size = BuiltInRegistries.ENTITY_TYPE.size();
        if (size <= 0 || size > HostQueryCodec.MAX_ENTITY_TYPE_CATEGORIES) {
            return null;
        }
        TypeHashIndex idx = cachedTypesByHash;
        if (idx == null || idx.registrySize != size) {
            idx = buildTypeHashIndex(size);
        }
        return idx.get(typeHash);
    }

    /**
     * Returns {@code true} when {@code type} has a living-entity attribute supplier, covering
     * vanilla {@link DefaultAttributes#hasSupplier(EntityType)} (including {@code MOB_CAT_MISC}
     * living types such as villagers, golems, armor stands, and players) and custom Marrow living
     * entity types ({@link Mc264Adapter#hasMarrowEntityAttributes(EntityType)}).
     */
    static boolean isEntityTypeLiving(EntityType<?> type) {
        if (type == null) {
            return false;
        }
        return Mc264Adapter.hasMarrowEntityAttributes(type) || DefaultAttributes.hasSupplier(type);
    }

    /**
     * Handles {@link HostQueryCodec#OP_ENTITY_TYPE_IS_LIVING}: reads {@code type_hash: u64 LE}
     * (8 bytes) and writes a single byte ({@code 1} when living, {@code 0} when non-living,
     * unknown, or {@code 0}). Pure registry lookup: safe on client, dedicated server, and
     * {@code HOOK_ENTITY_SPAWN} (including chunk-generation worker threads) with zero chunk loads.
     */
    static long handleEntityTypeIsLivingQuery(byte[] in, byte[] out) {
        if (in == null || in.length != HostQueryCodec.ENTITY_TYPE_IS_LIVING_REQ_BYTES
            || out == null || out.length < HostQueryCodec.ENTITY_TYPE_IS_LIVING_REPLY_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        long typeHash = (in[0] & 0xFFL)
            | ((in[1] & 0xFFL) << 8)
            | ((in[2] & 0xFFL) << 16)
            | ((in[3] & 0xFFL) << 24)
            | ((in[4] & 0xFFL) << 32)
            | ((in[5] & 0xFFL) << 40)
            | ((in[6] & 0xFFL) << 48)
            | ((in[7] & 0xFFL) << 56);
        if (typeHash == 0L) {
            out[0] = 0;
            return HostQueryCodec.ENTITY_TYPE_IS_LIVING_REPLY_BYTES;
        }
        EntityType<?> type = resolveEntityTypeByHash(typeHash);
        out[0] = isEntityTypeLiving(type) ? (byte) 1 : (byte) 0;
        return HostQueryCodec.ENTITY_TYPE_IS_LIVING_REPLY_BYTES;
    }

    private static volatile AttrHashIndex cachedAttrsByHash;

    private static final class AttrHashIndex {
        final int registrySize;
        final long[] keys;
        final Holder<?>[] values;
        final int mask;

        AttrHashIndex(int registrySize, long[] keys, Holder<?>[] values) {
            this.registrySize = registrySize;
            this.keys = keys;
            this.values = values;
            this.mask = keys.length - 1;
        }

        @SuppressWarnings("unchecked")
        Holder<Attribute> get(long hash) {
            int slot = (int) (hash ^ (hash >>> 32)) & mask;
            while (true) {
                long k = keys[slot];
                if (k == 0L) return null;
                if (k == hash) return (Holder<Attribute>) values[slot];
                slot = (slot + 1) & mask;
            }
        }
    }

    private static AttrHashIndex buildAttrHashIndex(int expectedSize) {
        int cap = 16;
        while (cap < expectedSize * 2) {
            cap <<= 1;
        }
        long[] keys = new long[cap];
        Holder<?>[] values = new Holder<?>[cap];
        int mask = cap - 1;
        int count = 0;
        boolean complete = true;
        Iterator<Holder.Reference<Attribute>> it = BuiltInRegistries.ATTRIBUTE.listElements().iterator();
        while (it.hasNext()) {
            Holder.Reference<Attribute> ref = it.next();
            if (ref == null || ref.key() == null || ref.key().identifier() == null || !ref.isBound()) {
                complete = false;
                continue;
            }
            long h = Xxh64.hash(ref.key().identifier().toString());
            if (h == 0L) {
                complete = false;
                continue;
            }
            if ((count + 1) * 2 > cap) {
                int newCap = cap << 1;
                long[] nk = new long[newCap];
                Holder<?>[] nv = new Holder<?>[newCap];
                int nm = newCap - 1;
                for (int i = 0; i < cap; i++) {
                    long ek = keys[i];
                    if (ek == 0L) continue;
                    int s = (int) (ek ^ (ek >>> 32)) & nm;
                    while (nk[s] != 0L) s = (s + 1) & nm;
                    nk[s] = ek;
                    nv[s] = values[i];
                }
                keys = nk;
                values = nv;
                cap = newCap;
                mask = nm;
            }
            int slot = (int) (h ^ (h >>> 32)) & mask;
            while (keys[slot] != 0L && keys[slot] != h) {
                slot = (slot + 1) & mask;
            }
            if (keys[slot] == 0L) {
                keys[slot] = h;
                values[slot] = ref;
                count++;
            }
        }
        AttrHashIndex built = new AttrHashIndex(complete && count == expectedSize ? expectedSize : -1, keys, values);
        if (built.registrySize >= 0) {
            cachedAttrsByHash = built;
        }
        return built;
    }

    /**
     * Resolves {@code xxh64("ns:path", 0)} to its registered {@link Attribute} holder, or
     * {@code null} when {@code attrHash == 0} or absent from {@link BuiltInRegistries#ATTRIBUTE}.
     * Zero-allocation and lock-free after warmup; safe on client, server, and worker threads.
     */
    static Holder<Attribute> resolveAttributeByHash(long attrHash) {
        if (attrHash == 0L) {
            return null;
        }
        int size = BuiltInRegistries.ATTRIBUTE.size();
        if (size <= 0 || size > HostQueryCodec.MAX_ENTITY_TYPE_CATEGORIES) {
            return null;
        }
        AttrHashIndex idx = cachedAttrsByHash;
        if (idx == null || idx.registrySize != size) {
            idx = buildAttrHashIndex(size);
        }
        return idx.get(attrHash);
    }

    @SuppressWarnings("unchecked")
    private static AttributeSupplier resolveEntityAttributeSupplier(EntityType<?> type) {
        return Mc264Adapter.resolveEntityAttributes((EntityType<? extends LivingEntity>) type);
    }

    private static long readLe64(byte[] buf, int off) {
        return (buf[off] & 0xFFL)
            | ((buf[off + 1] & 0xFFL) << 8)
            | ((buf[off + 2] & 0xFFL) << 16)
            | ((buf[off + 3] & 0xFFL) << 24)
            | ((buf[off + 4] & 0xFFL) << 32)
            | ((buf[off + 5] & 0xFFL) << 40)
            | ((buf[off + 6] & 0xFFL) << 48)
            | ((buf[off + 7] & 0xFFL) << 56);
    }

    /**
     * Handles {@link HostQueryCodec#OP_ENTITY_ATTR_DEFAULT}: reads
     * {@code type_hash: u64 LE, attr_hash: u64 LE} (16 bytes) and writes
     * {@code present: u8, value_bits: u64 LE} (9 bytes). Covers both vanilla
     * {@link DefaultAttributes} and custom Marrow living-entity attribute suppliers via
     * {@link Mc264Adapter#resolveEntityAttributes(EntityType)}. Never throws for unknown types,
     * unknown attributes, missing suppliers, absent attributes, or non-finite values.
     */
    static long handleEntityAttrDefaultQuery(byte[] in, byte[] out) {
        if (in == null || in.length != HostQueryCodec.ENTITY_ATTR_DEFAULT_REQ_BYTES
            || out == null || out.length < HostQueryCodec.ENTITY_ATTR_DEFAULT_REPLY_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        for (int i = 0; i < HostQueryCodec.ENTITY_ATTR_DEFAULT_REPLY_BYTES; i++) {
            out[i] = 0;
        }
        long typeHash = readLe64(in, 0);
        long attrHash = readLe64(in, 8);
        if (typeHash == 0L || attrHash == 0L) {
            return HostQueryCodec.ENTITY_ATTR_DEFAULT_REPLY_BYTES;
        }
        EntityType<?> type = resolveEntityTypeByHash(typeHash);
        if (!isEntityTypeLiving(type)) {
            return HostQueryCodec.ENTITY_ATTR_DEFAULT_REPLY_BYTES;
        }
        Holder<Attribute> attr = resolveAttributeByHash(attrHash);
        if (attr == null) {
            return HostQueryCodec.ENTITY_ATTR_DEFAULT_REPLY_BYTES;
        }
        AttributeSupplier supplier = resolveEntityAttributeSupplier(type);
        if (supplier == null || !supplier.hasAttribute(attr)) {
            return HostQueryCodec.ENTITY_ATTR_DEFAULT_REPLY_BYTES;
        }
        double val = supplier.getBaseValue(attr);
        if (!Double.isFinite(val)) {
            return HostQueryCodec.ENTITY_ATTR_DEFAULT_REPLY_BYTES;
        }
        long bits = Double.doubleToRawLongBits(val);
        out[0] = 1;
        out[1] = (byte) bits;
        out[2] = (byte) (bits >>> 8);
        out[3] = (byte) (bits >>> 16);
        out[4] = (byte) (bits >>> 24);
        out[5] = (byte) (bits >>> 32);
        out[6] = (byte) (bits >>> 40);
        out[7] = (byte) (bits >>> 48);
        out[8] = (byte) (bits >>> 56);
        return HostQueryCodec.ENTITY_ATTR_DEFAULT_REPLY_BYTES;
    }

    private static volatile EffectHashIndex cachedEffectsByHash;

    private static final class EffectHashIndex {
        final int registrySize;
        final long[] keys;
        final MobEffect[] values;
        final int mask;

        EffectHashIndex(int registrySize, long[] keys, MobEffect[] values) {
            this.registrySize = registrySize;
            this.keys = keys;
            this.values = values;
            this.mask = keys.length - 1;
        }

        MobEffect get(long hash) {
            int slot = (int) (hash ^ (hash >>> 32)) & mask;
            while (true) {
                long k = keys[slot];
                if (k == 0L) return null;
                if (k == hash) return values[slot];
                slot = (slot + 1) & mask;
            }
        }
    }

    private static EffectHashIndex buildEffectHashIndex(int expectedSize) {
        int cap = 16;
        while (cap < expectedSize * 2) {
            cap <<= 1;
        }
        long[] keys = new long[cap];
        MobEffect[] values = new MobEffect[cap];
        int mask = cap - 1;
        int count = 0;
        boolean complete = true;
        Iterator<Holder.Reference<MobEffect>> it = BuiltInRegistries.MOB_EFFECT.listElements().iterator();
        while (it.hasNext()) {
            Holder.Reference<MobEffect> ref = it.next();
            if (ref == null || ref.key() == null || ref.key().identifier() == null || !ref.isBound()) {
                complete = false;
                continue;
            }
            MobEffect eff = ref.value();
            long h = Xxh64.hash(ref.key().identifier().toString());
            if (eff == null || h == 0L) {
                complete = false;
                continue;
            }
            if ((count + 1) * 2 > cap) {
                int newCap = cap << 1;
                long[] nk = new long[newCap];
                MobEffect[] nv = new MobEffect[newCap];
                int nm = newCap - 1;
                for (int i = 0; i < cap; i++) {
                    long ek = keys[i];
                    if (ek == 0L) continue;
                    int s = (int) (ek ^ (ek >>> 32)) & nm;
                    while (nk[s] != 0L) s = (s + 1) & nm;
                    nk[s] = ek;
                    nv[s] = values[i];
                }
                keys = nk;
                values = nv;
                cap = newCap;
                mask = nm;
            }
            int slot = (int) (h ^ (h >>> 32)) & mask;
            while (keys[slot] != 0L && keys[slot] != h) {
                slot = (slot + 1) & mask;
            }
            if (keys[slot] == 0L) {
                keys[slot] = h;
                values[slot] = eff;
                count++;
            }
        }
        EffectHashIndex built = new EffectHashIndex(complete && count == expectedSize ? expectedSize : -1, keys, values);
        if (built.registrySize >= 0) {
            cachedEffectsByHash = built;
        }
        return built;
    }

    /**
     * Resolves {@code xxh64("ns:path", 0)} to its registered {@link MobEffect}, or {@code null}
     * when {@code effectHash == 0} or absent from {@link BuiltInRegistries#MOB_EFFECT}.
     * Zero-allocation and lock-free after warmup; refreshes on registry size change and clears in
     * {@link #resetCache()}.
     */
    static MobEffect resolveMobEffectByHash(long effectHash) {
        if (effectHash == 0L) {
            return null;
        }
        int size = BuiltInRegistries.MOB_EFFECT.size();
        if (size <= 0 || size > HostQueryCodec.MAX_ENTITY_TYPE_CATEGORIES) {
            return null;
        }
        EffectHashIndex idx = cachedEffectsByHash;
        if (idx == null || idx.registrySize != size) {
            idx = buildEffectHashIndex(size);
        }
        return idx.get(effectHash);
    }

    /** Maps a {@link MobEffectCategory} to {@link HostQueryCodec} {@code EFFECT_CAT_*} ({@code 0..2}). */
    static byte mapEffectCategory(MobEffectCategory cat) {
        if (cat == null) {
            return HostQueryCodec.EFFECT_CAT_NEUTRAL;
        }
        return switch (cat) {
            case BENEFICIAL -> HostQueryCodec.EFFECT_CAT_BENEFICIAL;
            case HARMFUL -> HostQueryCodec.EFFECT_CAT_HARMFUL;
            case NEUTRAL -> HostQueryCodec.EFFECT_CAT_NEUTRAL;
        };
    }

    /** Encodes a present 8-byte {@link HostQueryCodec#OP_EFFECT_INFO} reply with opaque {@code 0xRRGGBBAA} color. */
    static long encodeEffectInfoRaw(byte category, int rawRgb, boolean instant, byte[] out) {
        int rgba = ((rawRgb & 0x00FF_FFFF) << 8) | 0xFF;
        out[0] = 1;
        out[1] = category;
        out[2] = instant ? (byte) 1 : (byte) 0;
        out[3] = 0;
        out[4] = (byte) rgba;
        out[5] = (byte) (rgba >>> 8);
        out[6] = (byte) (rgba >>> 16);
        out[7] = (byte) (rgba >>> 24);
        return HostQueryCodec.EFFECT_INFO_REPLY_BYTES;
    }

    /**
     * Handles {@link HostQueryCodec#OP_EFFECT_INFO}: reads {@code effect_hash: u64 LE} (8 bytes)
     * and writes {@code present: u8, category: u8, instant: u8, reserved: u8, color_rgba: u32 LE}
     * (8 bytes). Works on both sides (including remote clients and dedicated servers) for vanilla
     * and mod-registered {@link MobEffect}s.
     */
    static long handleEffectInfoQuery(byte[] in, byte[] out) {
        if (in == null || in.length != HostQueryCodec.EFFECT_INFO_REQ_BYTES
            || out == null || out.length < HostQueryCodec.EFFECT_INFO_REPLY_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        for (int i = 0; i < HostQueryCodec.EFFECT_INFO_REPLY_BYTES; i++) {
            out[i] = 0;
        }
        long effectHash = readLe64(in, 0);
        if (effectHash == 0L) {
            return HostQueryCodec.EFFECT_INFO_REPLY_BYTES;
        }
        MobEffect eff = resolveMobEffectByHash(effectHash);
        if (eff == null) {
            return HostQueryCodec.EFFECT_INFO_REPLY_BYTES;
        }
        return encodeEffectInfoRaw(mapEffectCategory(eff.getCategory()), eff.getColor(), eff.isInstantaneous(), out);
    }

    /** Redirect target for {@code Mob.checkSpawnRules} in {@code NaturalSpawner.isValidPositionForMob} and {@code SpawnUtil.trySpawnMob}. */
    public static boolean onMobCheckSpawnRules(Mob mob, LevelAccessor level, EntitySpawnReason reason) {
        if (mob == null || !mob.checkSpawnRules(level, reason)) {
            return false;
        }
        ServerLevel sl = resolveServerLevel(level);
        if (sl == null) {
            return true;
        }
        return !isVetoed(ServerEventCodec.SPAWN_KIND_CHECK, reason, mob.getType(), 0,
            sl, 0, mob.getX(), mob.getY(), mob.getZ());
    }

    /** Redirect target for {@code Mob.checkSpawnRules} in {@code NaturalSpawner.spawnMobsForChunkGeneration}. */
    public static boolean onChunkGenCheckSpawnRules(Mob mob, LevelAccessor level, EntitySpawnReason reason) {
        if (mob == null || !mob.checkSpawnRules(level, reason)) {
            return false;
        }
        ServerLevel sl = resolveServerLevel(level);
        if (sl == null) {
            return true;
        }
        return !isVetoed(ServerEventCodec.SPAWN_KIND_CHECK, reason, mob.getType(),
            ServerEventCodec.SPAWN_FLAG_CHUNK_GEN, sl, 0, mob.getX(), mob.getY(), mob.getZ());
    }

    /**
     * Redirect target for {@code BaseSpawner.serverTick} inside {@code SpawnerBlockEntity.serverTick}.
     * Vanilla {@code BaseSpawner} has no owner getter, so scoping strictly at the block-entity tick
     * excludes {@code MinecartSpawner} (even at the same {@link BlockPos} or nested inside a block
     * spawner tick) and preserves the position if a mod removes the spawner block mid-tick.
     */
    public static void onSpawnerBlockEntityServerTick(BaseSpawner spawner, ServerLevel level, BlockPos pos) {
        if (spawner == null) {
            return;
        }
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            spawner.serverTick(level, pos);
            return;
        }
        runWithBlockSpawner(spawner, level, pos);
    }

    /** Runs {@code spawner.serverTick(level, pos)} with {@code (spawner, pos)} saved and restored on a stack. */
    static void runWithBlockSpawner(BaseSpawner spawner, ServerLevel level, BlockPos pos) {
        if (spawner == null) {
            return;
        }
        BaseSpawner prevSpawner = ACTIVE_BLOCK_SPAWNER.get();
        BlockPos prevPos = ACTIVE_BLOCK_SPAWNER_POS.get();
        ACTIVE_BLOCK_SPAWNER.set(spawner);
        if (pos != null) {
            ACTIVE_BLOCK_SPAWNER_POS.set(pos.immutable());
        } else {
            ACTIVE_BLOCK_SPAWNER_POS.remove();
        }
        try {
            spawner.serverTick(level, pos);
        } finally {
            if (prevSpawner != null) {
                ACTIVE_BLOCK_SPAWNER.set(prevSpawner);
            } else {
                ACTIVE_BLOCK_SPAWNER.remove();
            }
            if (prevPos != null) {
                ACTIVE_BLOCK_SPAWNER_POS.set(prevPos);
            } else {
                ACTIVE_BLOCK_SPAWNER_POS.remove();
            }
        }
    }

    /**
     * Returns the active {@code SpawnerBlockEntity} block position when {@code spawner} is the
     * innermost block-entity {@link BaseSpawner} currently ticking on this thread, or {@code null}
     * for {@code MinecartSpawner} and calls outside {@code SpawnerBlockEntity.serverTick}.
     */
    static BlockPos resolveBaseSpawnerSource(BaseSpawner spawner, BlockPos spawnerPos) {
        if (spawner == null || spawnerPos == null || ACTIVE_BLOCK_SPAWNER.get() != spawner) {
            return null;
        }
        return ACTIVE_BLOCK_SPAWNER_POS.get();
    }

    /**
     * {@code HEAD} on {@code BaseSpawner.serverTick}. Fast-paths on a single volatile load when no
     * outer spawner loop is active; otherwise pushes a sentinel frame so a re-entrant early return
     * on the same {@link BaseSpawner} instance cannot pop the outer frame.
     */
    public static void onBaseSpawnerServerTickHead(BaseSpawner spawner) {
        if (ACTIVE_SPAWNER_TICKS.get() == 0 || spawner == null) {
            return;
        }
        SpawnerTickState prev = SPAWNER_TICK_STATE.get();
        if (prev == null) {
            return;
        }
        SPAWNER_TICK_STATE.set(new SpawnerTickState(spawner, prev, false));
        ACTIVE_SPAWNER_TICKS.incrementAndGet();
    }

    /**
     * {@code beforeInvoke} on {@code BaseSpawner.getOrCreateNextSpawnData} inside
     * {@code BaseSpawner.serverTick} (runs only once {@code spawnDelay <= 0}, after the initial
     * {@code spawnDelay == -1} delay call and countdown early return).
     */
    public static void onBaseSpawnerServerTickBeginLoop(BaseSpawner spawner) {
        if (spawner == null) {
            return;
        }
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return;
        }
        SpawnerTickState top = ACTIVE_SPAWNER_TICKS.get() > 0 ? SPAWNER_TICK_STATE.get() : null;
        if (top != null && top.spawner == spawner && !top.inLoop) {
            top.inLoop = true;
            return;
        }
        SPAWNER_TICK_STATE.set(new SpawnerTickState(spawner, top, true));
        ACTIVE_SPAWNER_TICKS.incrementAndGet();
    }

    /** {@code HEAD} on {@code BaseSpawner.delay(Level, BlockPos)} to avoid double-delaying. */
    public static void onBaseSpawnerDelay(BaseSpawner spawner) {
        if (ACTIVE_SPAWNER_TICKS.get() == 0 || spawner == null) {
            return;
        }
        SpawnerTickState top = SPAWNER_TICK_STATE.get();
        if (top != null && top.spawner == spawner && top.inLoop) {
            top.delayed = true;
        }
    }

    /**
     * {@code TAIL} on {@code BaseSpawner.serverTick}. If at least one spawn attempt in this tick's
     * loop was cancelled by {@code .EntitySpawn}, zero spawns succeeded, and vanilla did not
     * already call {@code delay}, invokes {@code BaseSpawner.delay(level, pos)} so the spawner does
     * not retry on every tick.
     */
    public static void onBaseSpawnerServerTickReturn(BaseSpawner spawner, ServerLevel level, BlockPos pos) {
        if (ACTIVE_SPAWNER_TICKS.get() == 0 || spawner == null) {
            return;
        }
        SpawnerTickState top = SPAWNER_TICK_STATE.get();
        if (top != null && top.spawner == spawner && top.inLoop
            && top.vetoed && !top.spawned && !top.delayed) {
            top.delayed = true;
            if (level != null && pos != null && spawner instanceof BaseSpawnerAccess acc) {
                acc.marrow$delay(level, pos);
            }
        }
    }

    /** {@code FINALLY} on {@code BaseSpawner.serverTick} to pop any frame pushed for this call. */
    public static void onBaseSpawnerServerTickExit(BaseSpawner spawner) {
        if (ACTIVE_SPAWNER_TICKS.get() == 0 || spawner == null) {
            return;
        }
        SpawnerTickState top = SPAWNER_TICK_STATE.get();
        if (top != null && top.spawner == spawner) {
            if (top.prev != null) {
                SPAWNER_TICK_STATE.set(top.prev);
            } else {
                SPAWNER_TICK_STATE.remove();
            }
            ACTIVE_SPAWNER_TICKS.decrementAndGet();
        }
    }

    static int activeSpawnerTickCount() {
        return ACTIVE_SPAWNER_TICKS.get();
    }

    /**
     * Redirect target for {@code Mob.checkSpawnObstruction} in {@code BaseSpawner.serverTick}.
     * Covers both default-rule and {@code customSpawnRules} spawners for {@link Mob} entities
     * before {@code finalizeSpawn}; non-{@link Mob} entities are checked in
     * {@link #onBaseSpawnerTryAddEntity}.
     */
    public static boolean onBaseSpawnerCheckObstruction(
        Mob mob,
        LevelReader level,
        BaseSpawner spawner,
        BlockPos spawnerPos
    ) {
        if (mob == null || !mob.checkSpawnObstruction(level)) {
            return false;
        }
        if (!(level instanceof ServerLevel sl)) {
            return true;
        }
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return true;
        }
        if (isVetoed(rt, ServerEventCodec.SPAWN_KIND_CHECK, EntitySpawnReason.SPAWNER, mob.getType(),
            0, sl, 0, mob.getX(), mob.getY(), mob.getZ(), resolveBaseSpawnerSource(spawner, spawnerPos))) {
            if (ACTIVE_SPAWNER_TICKS.get() > 0 && spawner != null) {
                SpawnerTickState top = SPAWNER_TICK_STATE.get();
                if (top != null && top.spawner == spawner && top.inLoop) {
                    top.vetoed = true;
                }
            }
            return false;
        }
        return true;
    }

    /** Redirect target for {@code SpawnPlacements.checkSpawnRules} in {@code Zombie.hurtServer}. */
    public static <T extends Entity> boolean onSpawnPlacementsCheck(
        EntityType<T> type,
        ServerLevelAccessor level,
        EntitySpawnReason reason,
        BlockPos pos,
        RandomSource random
    ) {
        return onTrialSpawnerCheckRules(type, level, reason, pos, random, null);
    }

    /** Redirect target for {@code SpawnPlacements.checkSpawnRules} in {@code TrialSpawner.spawnMob}. */
    public static <T extends Entity> boolean onTrialSpawnerCheckRules(
        EntityType<T> type,
        ServerLevelAccessor level,
        EntitySpawnReason reason,
        BlockPos pos,
        RandomSource random,
        BlockPos spawnerPos
    ) {
        if (!SpawnPlacements.checkSpawnRules(type, level, reason, pos, random)) {
            return false;
        }
        ServerLevel sl = level != null ? level.getLevel() : null;
        if (sl == null || pos == null) {
            return true;
        }
        return !isVetoed(ServerEventCodec.SPAWN_KIND_CHECK, reason, type, 0,
            sl, 0, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, spawnerPos);
    }

    /** Head-veto target for {@code EntityType.spawn(ServerLevel, PostSpawnProcessor, BlockPos, EntitySpawnReason, boolean, boolean)}. */
    public static boolean shouldVetoEntityTypeSpawn(
        EntityType<?> type,
        ServerLevel level,
        BlockPos pos,
        EntitySpawnReason reason
    ) {
        if (type == null || level == null || pos == null) {
            return false;
        }
        return isVetoed(ServerEventCodec.SPAWN_KIND_CHECK, reason, type, 0,
            level, 0, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    /** Redirect target for {@code NaturalSpawner.isValidEmptySpawnBlock} in {@code PhantomSpawner.tick}. */
    public static boolean onPhantomCheckBlock(
        BlockGetter level,
        BlockPos pos,
        BlockState state,
        FluidState fluid,
        EntityType<?> type,
        ServerPlayer player
    ) {
        if (!NaturalSpawner.isValidEmptySpawnBlock(level, pos, state, fluid, type)) {
            return false;
        }
        if (!(level instanceof ServerLevel sl) || pos == null) {
            return true;
        }
        int pid = player != null ? player.getId() : 0;
        return !isVetoed(ServerEventCodec.SPAWN_KIND_PHANTOM, EntitySpawnReason.NATURAL,
            type != null ? type : EntityTypes.PHANTOM, 0,
            sl, pid, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    /** Redirect target for {@code PatrollingMonster.checkPatrollingMonsterSpawnRules} in {@code PatrolSpawner.spawnPatrolMember}. */
    @SuppressWarnings("unchecked")
    public static boolean onPatrolCheckRules(
        EntityType<?> type,
        LevelAccessor level,
        EntitySpawnReason reason,
        BlockPos pos,
        RandomSource random,
        boolean leader
    ) {
        if (!PatrollingMonster.checkPatrollingMonsterSpawnRules(
            (EntityType<? extends PatrollingMonster>) type, level, reason, pos, random)) {
            return false;
        }
        ServerLevel sl = resolveServerLevel(level);
        if (sl == null || pos == null) {
            return true;
        }
        int flags = leader ? ServerEventCodec.SPAWN_FLAG_PATROL_LEADER : 0;
        return !isVetoed(ServerEventCodec.SPAWN_KIND_PATROL,
            reason != null ? reason : EntitySpawnReason.PATROL,
            type, flags, sl, 0, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    /** Post-invoke filter on {@code VillageSiege.findRandomSpawnPos} inside {@code tryToSetupSiege}. */
    public static Vec3 filterVillageSiegePos(Vec3 candidate, ServerLevel level) {
        if (candidate == null || level == null) {
            return candidate;
        }
        boolean veto = isVetoed(ServerEventCodec.SPAWN_KIND_VILLAGE_SIEGE, EntitySpawnReason.EVENT,
            EntityTypes.ZOMBIE, 0, level, 0, candidate.x, candidate.y, candidate.z);
        return veto ? null : candidate;
    }

    /**
     * Returns the {@link Entity} for the active {@link ServerEventCodec#SPAWN_KIND_FINALIZE}
     * dispatch on this thread when its ID matches {@code mcId} (for example, before
     * {@code addFreshEntity} in {@link #onMobFinalizeSpawn}).
     */
    static Entity findActiveFinalizingMob(int mcId) {
        Entity e = ACTIVE_FINALIZING_MOB.get();
        return (e != null && e.getId() == mcId) ? e : null;
    }

    /**
     * Redirect target for {@code Mob.finalizeSpawn} call sites: invokes the subclass
     * {@code finalizeSpawn} first (so default equipment and {@code isBaby} are populated), then
     * emits non-cancellable {@link ServerEventCodec#SPAWN_KIND_FINALIZE} on {@link HostAbi#HOOK_ENTITY_SPAWN}.
     */
    public static SpawnGroupData onMobFinalizeSpawn(
        Mob mob,
        ServerLevelAccessor level,
        DifficultyInstance difficulty,
        EntitySpawnReason reason,
        SpawnGroupData groupData
    ) {
        SpawnGroupData res = mob.finalizeSpawn(level, difficulty, reason, groupData);
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return res;
        }
        ServerLevel sl = resolveServerLevel(level);
        if (sl == null) {
            return res;
        }
        dispatchFinalizeSpawn(rt, mob, level, sl, difficulty, reason, null);
        return res;
    }

    /**
     * Redirect target for {@code ServerLevel.tryAddFreshEntityWithPassengers} in
     * {@code BaseSpawner.serverTick}.
     *
     * <p>Vanilla only calls {@code Mob.checkSpawnObstruction} for {@link Mob} instances and only
     * calls {@code Mob.finalizeSpawn} when {@code SpawnData.entity} holds only {@code id}.
     * Redirecting the add call runs a cancellable {@link ServerEventCodec#SPAWN_KIND_CHECK} for
     * non-{@link Mob} entities (mobs already ran it in {@link #onBaseSpawnerCheckObstruction}) and
     * emits non-cancellable {@link ServerEventCodec#SPAWN_KIND_FINALIZE} once per root entity only
     * after {@code tryAddFreshEntityWithPassengers} returns {@code true}. Plain mobs do not
     * double-fire, extra-NBT mobs and non-mobs are reported, and failed adds (such as duplicate
     * UUIDs) are not reported. Returning {@code false} on a non-mob veto makes vanilla
     * {@code BaseSpawner.serverTick} call {@code delay(level, pos)} and return.
     */
    public static boolean onBaseSpawnerTryAddEntity(
        ServerLevel level,
        Entity entity,
        BaseSpawner spawner,
        BlockPos spawnerPos
    ) {
        if (level == null || entity == null) {
            return false;
        }
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return level.tryAddFreshEntityWithPassengers(entity);
        }
        BlockPos sourcePos = resolveBaseSpawnerSource(spawner, spawnerPos);
        if (!(entity instanceof Mob) && isVetoed(
            rt, ServerEventCodec.SPAWN_KIND_CHECK, EntitySpawnReason.SPAWNER, entity.getType(),
            0, level, 0, entity.getX(), entity.getY(), entity.getZ(), sourcePos)) {
            return false;
        }
        if (!tryAddFreshEntityWithPassengersChecked(level, entity)) {
            return false;
        }
        if (ACTIVE_SPAWNER_TICKS.get() > 0 && spawner != null) {
            SpawnerTickState top = SPAWNER_TICK_STATE.get();
            if (top != null && top.spawner == spawner && top.inLoop) {
                top.spawned = true;
            }
        }
        dispatchSpawnerEntityAdded(level, entity, EntitySpawnReason.SPAWNER, sourcePos);
        return true;
    }

    /**
     * Redirect target for {@code ServerLevel.tryAddFreshEntityWithPassengers} in
     * {@code TrialSpawner.spawnMob}.
     *
     * <p>{@link #onTrialSpawnerCheckRules} already runs {@link ServerEventCodec#SPAWN_KIND_CHECK}
     * for every entity type (including non-{@link Mob}) before entity loading, so this hook only
     * emits non-cancellable {@link ServerEventCodec#SPAWN_KIND_FINALIZE} once per root entity
     * after {@code tryAddFreshEntityWithPassengers} returns {@code true}.
     */
    public static boolean onTrialSpawnerTryAddEntity(
        ServerLevel level,
        Entity entity,
        BlockPos spawnerPos
    ) {
        if (level == null || entity == null) {
            return false;
        }
        if (!tryAddFreshEntityWithPassengersChecked(level, entity)) {
            return false;
        }
        dispatchSpawnerEntityAdded(level, entity, EntitySpawnReason.TRIAL_SPAWNER, spawnerPos);
        return true;
    }

    private static void dispatchSpawnerEntityAdded(
        ServerLevel level,
        Entity entity,
        EntitySpawnReason reason,
        BlockPos sourcePos
    ) {
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return;
        }
        DifficultyInstance difficulty = level.getCurrentDifficultyAt(entity.blockPosition());
        dispatchFinalizeSpawn(rt, entity, level, level, difficulty, reason, sourcePos);
    }

    private static void dispatchFinalizeSpawn(
        HostCoreRuntime rt,
        Entity entity,
        ServerLevelAccessor level,
        ServerLevel sl,
        DifficultyInstance difficulty,
        EntitySpawnReason reason,
        BlockPos sourcePos
    ) {
        EntityType<?> type = entity.getType();
        MobCategory cat = type != null ? type.getCategory() : MobCategory.MISC;
        int flags = 0;
        if (cat != null && cat.isFriendly()) flags |= ServerEventCodec.SPAWN_FLAG_FRIENDLY;
        if (cat != null && cat.isPersistent()) flags |= ServerEventCodec.SPAWN_FLAG_PERSISTENT;
        boolean onServerThread = sl.getServer() != null && sl.getServer().isSameThread();
        if (!(level instanceof ServerLevel) || reason == EntitySpawnReason.CHUNK_GENERATION || !onServerThread) {
            flags |= ServerEventCodec.SPAWN_FLAG_CHUNK_GEN;
        }
        if (difficulty != null && difficulty.getDifficulty() == net.minecraft.world.Difficulty.HARD) {
            flags |= ServerEventCodec.SPAWN_FLAG_HARD;
        }
        if (entity instanceof LivingEntity le && le.isBaby()) flags |= ServerEventCodec.SPAWN_FLAG_BABY;
        float mult = difficulty != null ? difficulty.getSpecialMultiplier() : 0.0f;
        if (!Float.isFinite(mult) || mult < 0.0f) mult = 0.0f;
        else if (mult > 1.0f) mult = 1.0f;
        int dim = Mc264Adapter.dimensionId(sl);
        int reasonOrd = reason != null ? reason.ordinal() : EntitySpawnReason.NATURAL.ordinal();
        int catOrd = cat != null ? cat.ordinal() : MobCategory.MISC.ordinal();
        double x = entity.getX();
        double y = entity.getY();
        double z = entity.getZ();
        byte[] buf = SCRATCH.get();
        int len = encodeSpawnPayload(
            buf, ServerEventCodec.SPAWN_KIND_FINALIZE, reasonOrd, catOrd, flags,
            dim, entity.getId(), Float.floatToRawIntBits(mult), entityTypeHash(type), x, y, z, sourcePos);
        if (len == 0) {
            return;
        }
        Entity prev = ACTIVE_FINALIZING_MOB.get();
        ACTIVE_FINALIZING_MOB.set(entity);
        try {
            rt.dispatchServerEvent(
                HostAbi.HOOK_ENTITY_SPAWN, ServerEventCodec.KIND_ENTITY_SPAWN, buf, len, dim,
                net.minecraft.util.Mth.floor(x), net.minecraft.util.Mth.floor(y), net.minecraft.util.Mth.floor(z));
            if (onServerThread) {
                rt.drainServerCommands();
            }
        } finally {
            if (prev != null) {
                ACTIVE_FINALIZING_MOB.set(prev);
            } else {
                ACTIVE_FINALIZING_MOB.remove();
            }
        }
    }

    // ---- SPAWN_KIND_ADDED (5): catch-all Mob spawn gate + dedup scopes (#1520) ----

    private static boolean isSpawnHookActive() {
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        return rt != null && (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) != 0L;
    }

    /** Returns {@code true} while executing inside an already-checked {@code HOOK_ENTITY_SPAWN} add scope. */
    static boolean isCheckedSpawnActive() {
        return CHECKED_SPAWN_DEPTH.get()[0] > 0;
    }

    /**
     * Tail-filter target on {@code EntityType.create(Level, EntitySpawnRequest)} that records the
     * {@link EntitySpawnReason} for newly created server-side {@link Mob} instances so
     * {@link #shouldVetoAddFreshEntity} reports accurate reasons (including {@code STRUCTURE},
     * {@code COMMAND}, {@code BREEDING}, {@code MOB_SUMMONED}, {@code JOCKEY}, {@code EVENT},
     * and {@code TRIGGERED}). Zero-allocation fast path when {@link HostAbi#HOOK_ENTITY_SPAWN} is
     * unsubscribed.
     */
    public static Entity onEntityTypeCreateReason(Entity created, EntitySpawnRequest request) {
        if (created == null || request == null || request.reason() == null) {
            return created;
        }
        if (!(created instanceof Mob) && (!Mc264EntityAdds.isActive() || !Mc264EntityAdds.matchesEntity(created))) {
            return created;
        }
        if (!isSpawnHookActive()) {
            return created;
        }
        if (created.level() == null || created.level().isClientSide()) {
            return created;
        }
        CREATED_REASONS.get().put(created, request.reason());
        return created;
    }

    /** Runs {@code level.tryAddFreshEntityWithPassengers(entity)} suppressed from {@code SPAWN_KIND_ADDED}. */
    static boolean tryAddFreshEntityWithPassengersChecked(ServerLevel level, Entity entity) {
        if (!isSpawnHookActive()) {
            return level.tryAddFreshEntityWithPassengers(entity);
        }
        int[] depth = CHECKED_SPAWN_DEPTH.get();
        depth[0]++;
        try {
            return level.tryAddFreshEntityWithPassengers(entity);
        } finally {
            depth[0]--;
        }
    }

    /**
     * Redirect target for {@code ServerLevel.addFreshEntityWithPassengers} at spawn sites that
     * already ran a {@code SPAWN_KIND_*} check ({@code NaturalSpawner}, {@code SpawnUtil},
     * {@code Zombie.hurtServer}, {@code PhantomSpawner}, {@code PatrolSpawner},
     * {@code EntityType.spawn}).
     */
    public static void onCheckedAddFreshEntityWithPassengers(ServerLevel level, Entity entity) {
        if (level == null || entity == null) {
            return;
        }
        if (!isSpawnHookActive()) {
            level.addFreshEntityWithPassengers(entity);
            return;
        }
        int[] depth = CHECKED_SPAWN_DEPTH.get();
        depth[0]++;
        try {
            level.addFreshEntityWithPassengers(entity);
        } finally {
            depth[0]--;
        }
    }

    /**
     * Redirect target for {@code ServerLevelAccessor.addFreshEntityWithPassengers} in
     * {@code NaturalSpawner.spawnMobsForChunkGeneration}.
     */
    public static void onCheckedAccessorAddFreshEntityWithPassengers(ServerLevelAccessor level, Entity entity) {
        if (level == null || entity == null) {
            return;
        }
        if (!(level instanceof ServerLevel) || !isSpawnHookActive()) {
            level.addFreshEntityWithPassengers(entity);
            return;
        }
        int[] depth = CHECKED_SPAWN_DEPTH.get();
        depth[0]++;
        try {
            level.addFreshEntityWithPassengers(entity);
        } finally {
            depth[0]--;
        }
    }

    /**
     * Redirect target for {@code ServerLevel.addFreshEntity} inside {@code Mob.convertTo}, which
     * already ran {@link #shouldVetoMobConvert} at method head.
     */
    public static boolean onCheckedAddFreshEntity(ServerLevel level, Entity entity) {
        if (level == null || entity == null) {
            return false;
        }
        if (!isSpawnHookActive()) {
            return level.addFreshEntity(entity);
        }
        int[] depth = CHECKED_SPAWN_DEPTH.get();
        depth[0]++;
        try {
            return level.addFreshEntity(entity);
        } finally {
            depth[0]--;
        }
    }

    /**
     * Redirect target for {@code ServerLevel.tryAddFreshEntityWithPassengers} inside
     * {@code SummonCommand.createEntity}, scoping {@link EntitySpawnReason#COMMAND}.
     */
    public static boolean onSummonCommandTryAddEntity(ServerLevel level, Entity entity) {
        if (level == null || entity == null) {
            return false;
        }
        if (!isSpawnHookActive()) {
            return level.tryAddFreshEntityWithPassengers(entity);
        }
        EntitySpawnReason prev = SCOPED_SPAWN_REASON.get();
        SCOPED_SPAWN_REASON.set(EntitySpawnReason.COMMAND);
        try {
            return level.tryAddFreshEntityWithPassengers(entity);
        } finally {
            if (prev != null) {
                SCOPED_SPAWN_REASON.set(prev);
            } else {
                SCOPED_SPAWN_REASON.remove();
            }
        }
    }

    /** Calls {@code level.addFreshEntityWithPassengers(entity)} with a scoped {@link EntitySpawnReason}. */
    static void addFreshEntityWithPassengersReason(ServerLevel level, Entity entity, EntitySpawnReason reason) {
        if (level == null || entity == null) {
            return;
        }
        if (reason == null || !isSpawnHookActive()) {
            level.addFreshEntityWithPassengers(entity);
            return;
        }
        EntitySpawnReason prev = SCOPED_SPAWN_REASON.get();
        SCOPED_SPAWN_REASON.set(reason);
        try {
            level.addFreshEntityWithPassengers(entity);
        } finally {
            if (prev != null) {
                SCOPED_SPAWN_REASON.set(prev);
            } else {
                SCOPED_SPAWN_REASON.remove();
            }
        }
    }

    /**
     * Head-veto target on {@code Mob.convertTo(EntityType, ConversionParams, EntitySpawnReason, AfterConversion)}.
     * Runs {@link ServerEventCodec#SPAWN_KIND_ADDED} before {@code ConversionType.convert} and
     * {@code discard()} so cancelling a conversion returns {@code null} and keeps the old mob alive
     * and intact (vanilla {@code Mob.convertTo} ignores {@code addFreshEntity}'s return value and
     * still discards the old mob).
     */
    public static boolean shouldVetoMobConvert(Mob self, EntityType<?> targetType, EntitySpawnReason reason) {
        if (self == null || self.isRemoved() || targetType == null || !(self.level() instanceof ServerLevel sl)) {
            return false;
        }
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return false;
        }
        if (isCheckedSpawnActive()) {
            return false;
        }
        EntitySpawnReason eff = reason != null ? reason : EntitySpawnReason.CONVERSION;
        int flags = self.isBaby() ? ServerEventCodec.SPAWN_FLAG_BABY : 0;
        return isVetoed(rt, ServerEventCodec.SPAWN_KIND_ADDED, eff, targetType,
            flags, sl, 0, self.getX(), self.getY(), self.getZ(), null);
    }

    /**
     * Head-veto target on {@code ServerLevel.addFreshEntity(Entity)}. Fires
     * {@link ServerEventCodec#SPAWN_KIND_ADDED} for {@link Mob} instances only, and only when no
     * other {@code SPAWN_KIND_*} check already ran for this add. Disk loads
     * ({@code PersistentEntitySectionManager}) and portal/dimension-travel adds
     * ({@code addDuringTeleport}) bypass {@code addFreshEntity} and never fire this hook.
     */
    public static boolean shouldVetoAddFreshEntity(ServerLevel level, Entity entity) {
        if (level == null || entity == null || entity.isRemoved()) {
            return false;
        }
        boolean isMob = entity instanceof Mob;
        if (!isMob && (!Mc264EntityAdds.isActive() || !Mc264EntityAdds.matchesEntity(entity))) {
            return false;
        }
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return false;
        }
        EntitySpawnReason createdReason = CREATED_REASONS.get().take(entity);
        if (isCheckedSpawnActive()) {
            return false;
        }
        if (createdReason == EntitySpawnReason.LOAD || createdReason == EntitySpawnReason.DIMENSION_TRAVEL) {
            return false;
        }
        EntitySpawnReason reason = SCOPED_SPAWN_REASON.get();
        if (reason == null) {
            reason = createdReason != null ? createdReason : EntitySpawnReason.TRIGGERED;
        }
        int flags = (isMob && ((Mob) entity).isBaby()) ? ServerEventCodec.SPAWN_FLAG_BABY : 0;
        return isVetoed(rt, ServerEventCodec.SPAWN_KIND_ADDED, reason, entity.getType(),
            flags, level, 0, entity.getX(), entity.getY(), entity.getZ(), null);
    }

    private static ServerLevel resolveServerLevel(LevelAccessor level) {
        if (level instanceof ServerLevel sl) {
            return sl;
        }
        if (level instanceof ServerLevelAccessor sla) {
            return sla.getLevel();
        }
        return null;
    }

    /** Encodes a 48-byte {@code EntitySpawnEvent}, or 60 bytes when {@code sourcePos} is non-null. */
    static int encodeSpawnPayload(
        byte[] buf,
        int kind,
        int reasonOrd,
        int catOrd,
        int flags,
        int dim,
        int playerId,
        int padWord,
        long typeHash,
        double x,
        double y,
        double z,
        BlockPos sourcePos
    ) {
        if (sourcePos != null) {
            return ServerEventCodec.encodeEntitySpawnEventWithSource(
                buf, 0, kind, reasonOrd, catOrd, flags, dim, playerId, padWord, typeHash, x, y, z,
                sourcePos.getX(), sourcePos.getY(), sourcePos.getZ());
        }
        return ServerEventCodec.encodeEntitySpawnEvent(
            buf, 0, kind, reasonOrd, catOrd, flags, dim, playerId, padWord, typeHash, x, y, z);
    }

    private static boolean isVetoed(
        int kind,
        EntitySpawnReason reason,
        EntityType<?> type,
        int extraFlags,
        ServerLevel level,
        int playerId,
        double x,
        double y,
        double z
    ) {
        return isVetoed(kind, reason, type, extraFlags, level, playerId, x, y, z, null);
    }

    private static boolean isVetoed(
        int kind,
        EntitySpawnReason reason,
        EntityType<?> type,
        int extraFlags,
        ServerLevel level,
        int playerId,
        double x,
        double y,
        double z,
        BlockPos sourcePos
    ) {
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return false;
        }
        return isVetoed(rt, kind, reason, type, extraFlags, level, playerId, x, y, z, sourcePos);
    }

    private static boolean isVetoed(
        HostCoreRuntime rt,
        int kind,
        EntitySpawnReason reason,
        EntityType<?> type,
        int extraFlags,
        ServerLevel level,
        int playerId,
        double x,
        double y,
        double z,
        BlockPos sourcePos
    ) {
        MobCategory cat = type != null ? type.getCategory() : MobCategory.MISC;
        int flags = extraFlags;
        if (cat != null && cat.isFriendly()) {
            flags |= ServerEventCodec.SPAWN_FLAG_FRIENDLY;
        }
        if (cat != null && cat.isPersistent()) {
            flags |= ServerEventCodec.SPAWN_FLAG_PERSISTENT;
        }
        int dim = Mc264Adapter.dimensionId(level);
        int reasonOrd = reason != null ? reason.ordinal() : EntitySpawnReason.NATURAL.ordinal();
        int catOrd = cat != null ? cat.ordinal() : MobCategory.MISC.ordinal();
        long typeHash = entityTypeHash(type);
        byte[] buf = SCRATCH.get();
        int len = encodeSpawnPayload(
            buf, kind, reasonOrd, catOrd, flags, dim, playerId, 0, typeHash, x, y, z, sourcePos);
        if (len == 0) {
            return false;
        }
        int out = rt.dispatchServerEvent(
            HostAbi.HOOK_ENTITY_SPAWN, ServerEventCodec.KIND_ENTITY_SPAWN, buf, len, dim,
            net.minecraft.util.Mth.floor(x), net.minecraft.util.Mth.floor(y), net.minecraft.util.Mth.floor(z));
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }
}
