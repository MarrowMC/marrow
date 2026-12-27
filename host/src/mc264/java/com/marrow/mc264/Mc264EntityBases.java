package com.marrow.mc264;

import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2FloatOpenHashMap;
import net.minecraft.world.entity.LivingEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.SharedConstants;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;
import net.minecraft.world.entity.monster.cubemob.Slime;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe registration and runtime subclasses for {@code MENB} v1 entity bases
 * {@code ENT_BASE_SLIME} ({@link Slime} / {@link AbstractCubeMob}),
 * {@code ENT_BASE_ARMOR_STAND} ({@link ArmorStand}), and
 * {@code ENT_BASE_ITEM_FRAME} ({@link ItemFrame}), plus {@code SYNC_OP_ENTITY_SET_SIZE} and
 * {@link ServerPlayer} self-passenger sync helpers.
 */
public final class Mc264EntityBases {
    /** Minimum valid {@link AbstractCubeMob} size. */
    public static final int MIN_CUBE_SIZE = 1;
    /** Maximum valid {@link AbstractCubeMob} size. */
    public static final int MAX_CUBE_SIZE = 127;

    record SlimeEntry(int defId, long typeHash, Identifier id, EntityType<MarrowSlimeEntity> type, EntityBase base, McntExtDir.EntityExtDef extra) {}
    record StandEntry(int defId, long typeHash, Identifier id, EntityType<MarrowArmorStandEntity> type, EntityBase base, McntExtDir.EntityExtDef extra) {}
    record FrameEntry(int defId, long typeHash, Identifier id, EntityType<MarrowItemFrameEntity> type, EntityBase base, McntExtDir.EntityExtDef extra) {}
    record RaiderEntry(int defId, long typeHash, Identifier id, EntityType<MarrowRaiderEntity> type, McntDefs.EntityDef def, McntExtDir.RaiderDef raider) {}

    private static final CopyOnWriteArrayList<SlimeEntry> SLIMES = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<StandEntry> STANDS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<FrameEntry> FRAMES = new CopyOnWriteArrayList<>();
    private static final ConcurrentHashMap<Integer, EntityType<?>> BY_DEF_ID = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<EntityType<?>, Integer> ATTR_KINDS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<EntityType<?>, AttributeSupplier> ATTRS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> ALLOW_PLAYER_VEHICLE = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final CopyOnWriteArrayList<RaiderEntry> RAIDERS = new CopyOnWriteArrayList<>();
    private static final ConcurrentHashMap<EntityType<?>, McntDefs.EntityDef> RAIDER_DEFS = new ConcurrentHashMap<>();
    private static volatile boolean hasAny;
    private static volatile boolean hasAnyRaider;
    private static final Reference2FloatOpenHashMap<EntityType<?>> EMPTY_VILLAGER_THREATS = emptyVillagerThreats();
    private static volatile Reference2FloatOpenHashMap<EntityType<?>> villagerThreats = EMPTY_VILLAGER_THREATS;
    private static volatile boolean hasAnyVillagerThreat;
    record EntitySoundPair(SoundEvent hurt, SoundEvent death) {}
    private static volatile java.util.Map<EntityType<?>, EntitySoundPair> entitySounds = java.util.Collections.emptyMap();
    private static volatile boolean hasAnyEntitySound;

    // #1833: per-(ownerSlot, entityHash) WorldWrite.set_raid_waves overrides (highest active slot wins).
    private static final int VANILLA_RAIDER_TYPE_COUNT = 5;
    private static final long HASH_VINDICATOR = Xxh64.hash("minecraft:vindicator");
    private static final long HASH_EVOKER = Xxh64.hash("minecraft:evoker");
    private static final long HASH_PILLAGER = Xxh64.hash("minecraft:pillager");
    private static final long HASH_WITCH = Xxh64.hash("minecraft:witch");
    private static final long HASH_RAVAGER = Xxh64.hash("minecraft:ravager");
    private static final long HASH_ILLUSIONER = Xxh64.hash("minecraft:illusioner");
    private record RaidWaveKey(int ownerSlot, long entityHash) {}
    record RaidWaveSnapshot(byte[][] vanillaByOrdinal, byte[] illusioner, java.util.Map<Long, byte[]> modByHash) {
        static final RaidWaveSnapshot EMPTY = new RaidWaveSnapshot(
            new byte[VANILLA_RAIDER_TYPE_COUNT][], null, java.util.Collections.emptyMap());
    }
    private static final Object RAID_WAVE_LOCK = new Object();
    private static final java.util.HashMap<RaidWaveKey, byte[]> RAID_WAVE_RULES = new java.util.HashMap<>();
    private static final int[] RAID_WAVE_SLOT_COUNTS = new int[com.marrow.hostcore.ServerPolicyCodec.MAX_MOD_SLOTS];
    private static volatile RaidWaveSnapshot raidWaveSnapshot = RaidWaveSnapshot.EMPTY;
    private static volatile boolean hasAnyRaidWaveOverride;

    private Mc264EntityBases() {}

    static boolean hasAny() { return hasAny; }
    static List<SlimeEntry> slimes() { return SLIMES.isEmpty() ? List.of() : new ArrayList<>(SLIMES); }
    static List<StandEntry> stands() { return STANDS.isEmpty() ? List.of() : new ArrayList<>(STANDS); }
    static List<FrameEntry> frames() { return FRAMES.isEmpty() ? List.of() : new ArrayList<>(FRAMES); }
    static List<RaiderEntry> raiders() { return RAIDERS.isEmpty() ? List.of() : new ArrayList<>(RAIDERS); }
    static boolean hasAnyRaider() { return hasAnyRaider; }

    static void reset() {
        SLIMES.clear();
        STANDS.clear();
        FRAMES.clear();
        BY_DEF_ID.clear();
        ATTR_KINDS.clear();
        ATTRS.clear();
        RAIDERS.clear();
        RAIDER_DEFS.clear();
        hasAnyRaider = false;
        hasAnyVillagerThreat = false;
        villagerThreats = EMPTY_VILLAGER_THREATS;
        hasAnyEntitySound = false;
        entitySounds = java.util.Collections.emptyMap();
        clearAllRaidWaves();
        hasAny = false;
    }

    /** Lazily builds and caches the {@link AttributeSupplier} after {@code BuiltInRegistries.ATTRIBUTE} is bound. */
    static AttributeSupplier attributesFor(EntityType<?> type) {
        if (!hasAny || type == null) return null;
        AttributeSupplier cached = ATTRS.get(type);
        if (cached != null) return cached;
        McntDefs.EntityDef rdef = RAIDER_DEFS.get(type);
        if (rdef != null) {
            AttributeSupplier.Builder rb = Monster.createMonsterAttributes();
            if (Float.isFinite(rdef.maxHp) && rdef.maxHp > 0.0f) rb.add(Attributes.MAX_HEALTH, rdef.maxHp);
            if (Float.isFinite(rdef.moveSpeed) && rdef.moveSpeed > 0.0f) rb.add(Attributes.MOVEMENT_SPEED, rdef.moveSpeed);
            if (Float.isFinite(rdef.attackDmg) && rdef.attackDmg > 0.0f) rb.add(Attributes.ATTACK_DAMAGE, rdef.attackDmg);
            if (Float.isFinite(rdef.armor) && rdef.armor > 0.0f) rb.add(Attributes.ARMOR, rdef.armor);
            AttributeSupplier rBuilt = rb.build();
            AttributeSupplier prev = ATTRS.putIfAbsent(type, rBuilt);
            return prev != null ? prev : rBuilt;
        }
        Integer kind = ATTR_KINDS.get(type);
        if (kind == null) return null;
        AttributeSupplier built = switch (kind.intValue()) {
            case EntityBase.KIND_SLIME -> Monster.createMonsterAttributes().build();
            case EntityBase.KIND_ARMOR_STAND -> ArmorStand.createAttributes().build();
            default -> null;
        };
        if (built != null) {
            ATTRS.putIfAbsent(type, built);
        }
        return built;
    }

    static boolean hasAttributes(EntityType<?> type) {
        return hasAny && type != null && (ATTR_KINDS.containsKey(type) || RAIDER_DEFS.containsKey(type));
    }

    /** Returns {@code true} while {@link #mountEntity} is executing a {@code SYNC_ENTITY_MOUNT} onto a {@link ServerPlayer}. */
    static boolean isPlayerVehicleMountAllowed() {
        return Boolean.TRUE.equals(ALLOW_PLAYER_VEHICLE.get());
    }

    /**
     * Mounts {@code rider} onto {@code vehicle} for {@code SYNC_ENTITY_MOUNT}, allowing
     * {@link ServerPlayer} vehicles (whose {@code EntityType.canSerialize()} is {@code false})
     * with {@code force = true} and sending {@link ClientboundSetPassengersPacket} back to the
     * carrying player so their own client sees the passenger immediately.
     */
    static boolean mountEntity(Entity rider, Entity vehicle, int seat) {
        if (rider == null || vehicle == null || seat != 0) return false;
        boolean playerVehicle = vehicle instanceof ServerPlayer;
        boolean force = playerVehicle || vehicle.getRootVehicle() instanceof ServerPlayer;
        boolean mounted;
        if (playerVehicle) {
            ALLOW_PLAYER_VEHICLE.set(Boolean.TRUE);
            try {
                mounted = rider.startRiding(vehicle, true, true);
            } finally {
                ALLOW_PLAYER_VEHICLE.set(Boolean.FALSE);
            }
        } else {
            mounted = rider.startRiding(vehicle, force, true);
        }
        if (mounted) {
            sendSelfPassengers(vehicle);
        }
        return mounted;
    }

    /** Sends {@link ClientboundSetPassengersPacket} to {@code vehicle} when it is a {@link ServerPlayer}. */
    static void sendSelfPassengers(Entity vehicle) {
        if (vehicle instanceof ServerPlayer sp && sp.connection != null) {
            sp.connection.send(new ClientboundSetPassengersPacket(sp));
        }
    }

    static void register(McntDefs.EntityDef ed, Identifier parsed, HostCoreRuntime runtime) {
        if (ed == null || ed.base == null || parsed == null) return;
        EntityBase base = ed.base;
        long typeHash = Mc264RegistrySwap.effectiveHash(ed.idHash, ed.id);
        McntExtDir.EntityExtDef ex = runtime != null ? runtime.entityExt(typeHash) : null;
        int defId = ed.defId;
        int track = ed.trackingRange > 0 ? ed.trackingRange : 10;
        int interval = ed.updateInterval > 0 ? ed.updateInterval : 3;
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, parsed);

        if (base.isSlime()) {
            float w = ed.width > 0.0f ? ed.width : 0.52f;
            float h = ed.height > 0.0f ? ed.height : 0.52f;
            MobCategory cat = (ex != null && ex.passive()) ? MobCategory.CREATURE : MobCategory.MONSTER;
            EntityType.Builder<MarrowSlimeEntity> b = EntityType.Builder
                .<MarrowSlimeEntity>of((t, lvl) -> new MarrowSlimeEntity(t, lvl, defId, typeHash, base, ex), cat)
                .sized(w, h)
                .eyeHeight(ed.eyeHeight > 0.0f ? ed.eyeHeight : h * 0.625f)
                .clientTrackingRange(track)
                .updateInterval(interval);
            if ((ed.flags & McntDefs.ENT_FIRE_IMMUNE) != 0) b.fireImmune();
            EntityType<MarrowSlimeEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, Mc264Projectiles.buildNoDfu(b, key));
            ATTR_KINDS.put(type, Integer.valueOf(EntityBase.KIND_SLIME));
            SLIMES.add(new SlimeEntry(defId, typeHash, parsed, type, base, ex));
            BY_DEF_ID.put(Integer.valueOf(defId), type);
            hasAny = true;
        } else if (base.isArmorStand()) {
            float w = ed.width > 0.0f ? ed.width : 0.5f;
            float h = ed.height > 0.0f ? ed.height : 1.975f;
            EntityType.Builder<MarrowArmorStandEntity> b = EntityType.Builder
                .<MarrowArmorStandEntity>of((t, lvl) -> new MarrowArmorStandEntity(t, lvl, defId, typeHash, base, ex), MobCategory.MISC)
                .sized(w, h)
                .eyeHeight(ed.eyeHeight > 0.0f ? ed.eyeHeight : h * 0.9f)
                .clientTrackingRange(track)
                .updateInterval(interval);
            if ((ed.flags & McntDefs.ENT_FIRE_IMMUNE) != 0 || (ex != null && ex.explosionImmune())) b.fireImmune();
            EntityType<MarrowArmorStandEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, Mc264Projectiles.buildNoDfu(b, key));
            ATTR_KINDS.put(type, Integer.valueOf(EntityBase.KIND_ARMOR_STAND));
            STANDS.add(new StandEntry(defId, typeHash, parsed, type, base, ex));
            BY_DEF_ID.put(Integer.valueOf(defId), type);
            hasAny = true;
        } else if (base.isItemFrame()) {
            float w = ed.width > 0.0f ? ed.width : 0.5f;
            float h = ed.height > 0.0f ? ed.height : 0.5f;
            EntityType.Builder<MarrowItemFrameEntity> b = EntityType.Builder
                .<MarrowItemFrameEntity>of((t, lvl) -> new MarrowItemFrameEntity(t, lvl, defId, typeHash, base, ex), MobCategory.MISC)
                .sized(w, h)
                .eyeHeight(0.0f)
                .clientTrackingRange(track)
                .updateInterval(Integer.MAX_VALUE);
            if ((ed.flags & McntDefs.ENT_FIRE_IMMUNE) != 0 || (ex != null && ex.explosionImmune())) b.fireImmune();
            EntityType<MarrowItemFrameEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, Mc264Projectiles.buildNoDfu(b, key));
            FRAMES.add(new FrameEntry(defId, typeHash, parsed, type, base, ex));
            BY_DEF_ID.put(Integer.valueOf(defId), type);
            hasAny = true;
        }
    }

    private static Reference2FloatOpenHashMap<EntityType<?>> emptyVillagerThreats() {
        Reference2FloatOpenHashMap<EntityType<?>> m = new Reference2FloatOpenHashMap<>(0);
        m.defaultReturnValue(0.0f);
        return m;
    }

    static boolean hasAnyEntitySound() {
        return hasAnyEntitySound;
    }

    static SoundEvent typeHurtSound(EntityType<?> type) {
        if (!hasAnyEntitySound || type == null) return null;
        EntitySoundPair p = entitySounds.get(type);
        return p != null ? p.hurt() : null;
    }

    static SoundEvent typeDeathSound(EntityType<?> type) {
        if (!hasAnyEntitySound || type == null) return null;
        EntitySoundPair p = entitySounds.get(type);
        return p != null ? p.death() : null;
    }

    /** Rebuilds the immutable {@code MEXT}/{@code MESD} {@link EntityType} -> hurt/death sound snapshot. */
    static int applyEntitySounds(
        McntExtDir.EntitySoundDef[] defs,
        java.util.function.LongFunction<SoundEvent> resolver,
        com.marrow.hostcore.HostDiagRing diag
    ) {
        if (defs == null || defs.length == 0 || resolver == null) {
            hasAnyEntitySound = false;
            entitySounds = java.util.Collections.emptyMap();
            return 0;
        }
        java.util.HashMap<Long, McntExtDir.EntitySoundDef> byHash = new java.util.HashMap<>(defs.length * 2);
        for (McntExtDir.EntitySoundDef d : defs) {
            if (d != null && d.entityHash() != 0L && (d.hurtHash() != 0L || d.deathHash() != 0L)) {
                byHash.put(Long.valueOf(d.entityHash()), d);
            }
        }
        if (byHash.isEmpty()) {
            hasAnyEntitySound = false;
            entitySounds = java.util.Collections.emptyMap();
            return 0;
        }
        java.util.IdentityHashMap<EntityType<?>, EntitySoundPair> next = new java.util.IdentityHashMap<>(byHash.size());
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            if (id == null) continue;
            McntExtDir.EntitySoundDef d = byHash.get(Long.valueOf(Xxh64.hash(id.toString())));
            if (d == null) continue;
            SoundEvent hurt = d.hurtHash() != 0L ? resolver.apply(d.hurtHash()) : null;
            SoundEvent death = d.deathHash() != 0L ? resolver.apply(d.deathHash()) : null;
            if (d.hurtHash() != 0L && hurt == null && diag != null) {
                diag.warn("MESD_SOUND", "Entity '" + id + "' references unknown hurt sound hash 0x" + Long.toHexString(d.hurtHash()));
            }
            if (d.deathHash() != 0L && death == null && diag != null) {
                diag.warn("MESD_SOUND", "Entity '" + id + "' references unknown death sound hash 0x" + Long.toHexString(d.deathHash()));
            }
            if (hurt != null || death != null) {
                next.put(type, new EntitySoundPair(hurt, death));
            }
        }
        if (next.isEmpty()) {
            hasAnyEntitySound = false;
            entitySounds = java.util.Collections.emptyMap();
            return 0;
        }
        entitySounds = java.util.Collections.unmodifiableMap(next);
        hasAnyEntitySound = true;
        return next.size();
    }

    /** Validates both non-zero sound hashes before mutating either override on {@code target}. */
    static boolean applyEntitySoundOverrides(
        MarrowSoundedEntity target,
        long hurtHash,
        long deathHash,
        java.util.function.LongFunction<SoundEvent> resolver
    ) {
        if (target == null || resolver == null) return false;
        SoundEvent hurt = null;
        if (hurtHash != 0L) {
            hurt = resolver.apply(hurtHash);
            if (hurt == null) return false;
        }
        SoundEvent death = null;
        if (deathHash != 0L) {
            death = resolver.apply(deathHash);
            if (death == null) return false;
        }
        target.marrowSetSoundOverrides(hurt, death);
        return true;
    }

    /** Server-only sync handler for {@code WorldWrite.entity_set_sounds} ({@code SYNC_OP_ENTITY_SET_SOUNDS = 556}). */
    static int syncEntitySetSounds(
        net.minecraft.server.MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || out == null
            || inLen != com.marrow.hostcore.CombatEntityCodec.ENTITY_SET_SOUNDS_REQ_BYTES
            || in.length < com.marrow.hostcore.CombatEntityCodec.ENTITY_SET_SOUNDS_REQ_BYTES
            || outCap < com.marrow.hostcore.CombatEntityCodec.ENTITY_SET_SOUNDS_RESP_BYTES
            || out.length < com.marrow.hostcore.CombatEntityCodec.ENTITY_SET_SOUNDS_RESP_BYTES) {
            return -2;
        }
        long entityBits = com.marrow.hostcore.PlayerOpsCodec.le64(in, 0);
        long hurtHash = com.marrow.hostcore.PlayerOpsCodec.le64(in, 8);
        long deathHash = com.marrow.hostcore.PlayerOpsCodec.le64(in, 16);
        if (entityBits == 0L || srv == null || adapter == null
            || adapter.isServerStoppingOrStopped() || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof MarrowSoundedEntity mse) || e.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        out[0] = applyEntitySoundOverrides(mse, hurtHash, deathHash, adapter::resolveSoundByHash) ? (byte) 1 : (byte) 0;
        return 1;
    }

    static boolean hasAnyVillagerThreat() {
        return hasAnyVillagerThreat;
    }

    static float villagerThreatDistance(EntityType<?> type) {
        return (!hasAnyVillagerThreat || type == null) ? 0.0f : villagerThreats.getFloat(type);
    }

    /** Rebuilds the immutable {@code MEXT}/{@code MVTH} {@link EntityType} -> flee-distance snapshot. */
    static int applyVillagerThreats(McntExtDir.VillagerThreatDef[] defs) {
        if (defs == null || defs.length == 0) {
            hasAnyVillagerThreat = false;
            villagerThreats = EMPTY_VILLAGER_THREATS;
            return 0;
        }
        Long2FloatOpenHashMap byHash = new Long2FloatOpenHashMap(defs.length);
        byHash.defaultReturnValue(0.0f);
        for (McntExtDir.VillagerThreatDef d : defs) {
            if (d != null && d.entityHash() != 0L && Float.isFinite(d.distance())
                && d.distance() > 0.0f && d.distance() <= McntExtDir.VILLAGER_THREAT_MAX_DISTANCE) {
                byHash.put(d.entityHash(), d.distance());
            }
        }
        if (byHash.isEmpty()) {
            hasAnyVillagerThreat = false;
            villagerThreats = EMPTY_VILLAGER_THREATS;
            return 0;
        }
        Reference2FloatOpenHashMap<EntityType<?>> next = new Reference2FloatOpenHashMap<>(byHash.size());
        next.defaultReturnValue(0.0f);
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            if (id == null) continue;
            float dist = byHash.get(Xxh64.hash(id.toString()));
            if (dist > 0.0f) {
                next.put(type, dist);
            }
        }
        if (next.isEmpty()) {
            hasAnyVillagerThreat = false;
            villagerThreats = EMPTY_VILLAGER_THREATS;
            return 0;
        }
        villagerThreats = next;
        hasAnyVillagerThreat = true;
        return next.size();
    }

    /** {@code headVeto(vetoReturnTrue=true)} on {@code VillagerHostilesSensor.isHostile}. */
    public static boolean isVillagerThreat(LivingEntity target) {
        if (!hasAnyVillagerThreat || target == null) {
            return false;
        }
        return villagerThreats.getFloat(target.getType()) > 0.0f;
    }

    /** {@code headVeto(vetoReturnTrue=true)} on {@code VillagerHostilesSensor.isClose}: returns {@code true} when a registered {@code MVTH} threat is within its distance. */
    public static boolean isVillagerThreatClose(LivingEntity villager, LivingEntity target) {
        if (!hasAnyVillagerThreat || villager == null || target == null) {
            return false;
        }
        float d = villagerThreats.getFloat(target.getType());
        return d > 0.0f && target.distanceToSqr(villager) <= (double) (d * d);
    }

    /** {@code headVeto(vetoReturnTrue=false)} on {@code VillagerHostilesSensor.isClose}: returns {@code true} when a registered {@code MVTH} threat is outside its distance (avoids vanilla map NPE). */
    public static boolean isVillagerThreatFar(LivingEntity villager, LivingEntity target) {
        if (!hasAnyVillagerThreat || villager == null || target == null) {
            return false;
        }
        float d = villagerThreats.getFloat(target.getType());
        return d > 0.0f && target.distanceToSqr(villager) > (double) (d * d);
    }

    /** Registers a custom hostile mod entity carrying an {@code MEXT}/{@code MRAD} record as a {@link MarrowRaiderEntity}. */
    static EntityType<MarrowRaiderEntity> registerRaider(
        McntDefs.EntityDef ed, Identifier parsed, McntExtDir.RaiderDef raiderDef
    ) {
        if (ed == null || parsed == null || raiderDef == null) return null;
        float width = Float.isFinite(ed.width) && ed.width > 0.0f ? ed.width : 0.6f;
        float height = Float.isFinite(ed.height) && ed.height > 0.0f ? ed.height : 1.95f;
        int defId = ed.defId;
        int flags = ed.flags;
        boolean saveable = (flags & McntDefs.ENT_SAVEABLE) != 0;
        EntityType.Builder<MarrowRaiderEntity> builder = EntityType.Builder.<MarrowRaiderEntity>of(
            (t, lvl) -> new MarrowRaiderEntity(t, lvl, defId, 0L, flags), MobCategory.MONSTER
        ).sized(width, height);
        if (Float.isFinite(ed.eyeHeight) && ed.eyeHeight > 0.0f) builder.eyeHeight(ed.eyeHeight);
        if (ed.trackingRange > 0) builder.clientTrackingRange(ed.trackingRange);
        if (ed.updateInterval > 0) builder.updateInterval(ed.updateInterval);
        if ((flags & McntDefs.ENT_FIRE_IMMUNE) != 0) builder.fireImmune();
        if ((flags & McntDefs.ENT_SUMMONABLE) == 0) builder.noSummon();
        if (!saveable) builder.noSave();
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, parsed);
        EntityType<MarrowRaiderEntity> built;
        boolean prevCheckDfu = SharedConstants.CHECK_DATA_FIXER_SCHEMA;
        SharedConstants.CHECK_DATA_FIXER_SCHEMA = false;
        try {
            built = builder.build(key);
        } finally {
            SharedConstants.CHECK_DATA_FIXER_SCHEMA = prevCheckDfu;
        }
        EntityType<MarrowRaiderEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, built);
        long hash = Mc264RegistrySwap.effectiveHash(ed.idHash, ed.id);
        BY_DEF_ID.put(Integer.valueOf(defId), type);
        RAIDER_DEFS.put(type, ed);
        RAIDERS.add(new RaiderEntry(defId, hash, parsed, type, ed, raiderDef));
        hasAny = true;
        hasAnyRaider = true;
        return type;
    }

    /**
     * {@code beforeInvoke} on {@code Raid.updateBossbar()} inside {@code Raid.spawnGroup}.
     * Spawns registered {@code MEXT}/{@code MRAD} mod raiders for the current wave and joins them
     * via {@link Raid#joinRaid} so the boss bar, wave completion, captain assignment, and victory
     * celebration track them natively. Single-volatile-read, zero-allocation fast path when inactive.
     */
    public static void onRaidSpawnGroup(
        Raid raid,
        ServerLevel level,
        BlockPos pos,
        int wave,
        boolean isBonus,
        int numGroups,
        boolean hasLeader
    ) {
        if ((!hasAnyRaider && !hasAnyRaidWaveOverride) || raid == null || level == null || pos == null) {
            return;
        }
        RaidWaveSnapshot snap = hasAnyRaidWaveOverride ? raidWaveSnapshot : null;
        boolean leaderAssigned = hasLeader;
        if (hasAnyRaider) {
            for (RaiderEntry e : RAIDERS) {
                byte[] ov = snap != null ? snap.modByHash().get(Long.valueOf(e.typeHash())) : null;
                int count = ov != null
                    ? raidWaveCount(ov, wave, isBonus, numGroups)
                    : e.raider().countForWave(wave, isBonus, numGroups);
                for (int i = 0; i < count; i++) {
                    MarrowRaiderEntity raider = e.type().create(level, EntitySpawnReason.EVENT);
                    if (raider == null) {
                        break;
                    }
                    if (!leaderAssigned && raider.canBeLeader()) {
                        raider.setPatrolLeader(true);
                        raid.setLeader(wave, raider);
                        leaderAssigned = true;
                    }
                    raid.joinRaid(level, wave, raider, pos, false);
                }
            }
        }
        if (snap != null && snap.illusioner() != null) {
            int count = raidWaveCount(snap.illusioner(), wave, isBonus, numGroups);
            for (int i = 0; i < count; i++) {
                Raider raider = net.minecraft.world.entity.EntityTypes.ILLUSIONER.create(level, EntitySpawnReason.EVENT);
                if (raider == null) {
                    break;
                }
                if (!leaderAssigned && raider.canBeLeader()) {
                    raider.setPatrolLeader(true);
                    raid.setLeader(wave, raider);
                    leaderAssigned = true;
                }
                raid.joinRaid(level, wave, raider, pos, false);
            }
        }
    }

    /** Returns {@code true} when any {@code WorldWrite.set_raid_waves} override is active. */
    static boolean hasAnyRaidWaveOverride() {
        return hasAnyRaidWaveOverride;
    }

    /** Returns the active {@code minecraft:illusioner} wave-count override copy, or {@code null}. */
    static byte[] illusionerRaidWaves() {
        byte[] w = hasAnyRaidWaveOverride ? raidWaveSnapshot.illusioner() : null;
        return w != null ? w.clone() : null;
    }

    /** Returns the active {@code MRAD} mod-raider wave-count override copy, or {@code null}. */
    static byte[] modRaidWaves(long entityHash) {
        if (!hasAnyRaidWaveOverride) return null;
        byte[] w = raidWaveSnapshot.modByHash().get(Long.valueOf(entityHash));
        return w != null ? w.clone() : null;
    }

    private static int vanillaRaiderOrdinal(long hash) {
        if (hash == HASH_VINDICATOR) return 0;
        if (hash == HASH_EVOKER) return 1;
        if (hash == HASH_PILLAGER) return 2;
        if (hash == HASH_WITCH) return 3;
        if (hash == HASH_RAVAGER) return 4;
        return -1;
    }

    private static int raidWaveCount(byte[] waves, int wave, boolean isBonus, int numGroups) {
        int idx = isBonus ? numGroups : wave;
        if (idx < 0 || idx >= waves.length) {
            return 0;
        }
        return waves[idx] & 0xFF;
    }

    /**
     * {@code tailFilterReturn} on {@code Raid.getDefaultNumSpawns}. Replaces the vanilla wave count
     * when a {@code WorldWrite.set_raid_waves} override is active for {@code raiderType}.
     */
    public static int filterRaidDefaultSpawns(int vanilla, Enum<?> raiderType, int wave, boolean isBonus, int numGroups) {
        if (!hasAnyRaidWaveOverride || raiderType == null) {
            return vanilla;
        }
        int ord = raiderType.ordinal();
        byte[][] vb = raidWaveSnapshot.vanillaByOrdinal();
        if (ord < 0 || ord >= vb.length) {
            return vanilla;
        }
        byte[] waves = vb[ord];
        return waves != null ? raidWaveCount(waves, wave, isBonus, numGroups) : vanilla;
    }

    /**
     * {@code tailFilterReturn} on {@code Raid.getPotentialBonusSpawns}. Suppresses bonus spawns to
     * {@code 0} when {@code raiderType}'s overridden wave count is {@code 0}.
     */
    public static int filterRaidBonusSpawns(int vanilla, Enum<?> raiderType, int wave, boolean isBonus, int numGroups) {
        if (!hasAnyRaidWaveOverride || raiderType == null) {
            return vanilla;
        }
        int ord = raiderType.ordinal();
        byte[][] vb = raidWaveSnapshot.vanillaByOrdinal();
        if (ord < 0 || ord >= vb.length) {
            return vanilla;
        }
        byte[] waves = vb[ord];
        if (waves != null && raidWaveCount(waves, wave, isBonus, numGroups) == 0) {
            return 0;
        }
        return vanilla;
    }

    private static boolean isKnownMradRaider(long hash, Mc264Adapter ad) {
        for (RaiderEntry e : RAIDERS) {
            if (e.typeHash() == hash) return true;
        }
        return ad != null && ad.runtime() != null && ad.runtime().raiderDef(hash) != null;
    }

    private static void publishRaidWaveSnapshotLocked() {
        if (RAID_WAVE_RULES.isEmpty()) {
            raidWaveSnapshot = RaidWaveSnapshot.EMPTY;
            hasAnyRaidWaveOverride = false;
            return;
        }
        java.util.HashMap<Long, Integer> bestSlot = new java.util.HashMap<>();
        java.util.HashMap<Long, byte[]> bestWaves = new java.util.HashMap<>();
        for (var entry : RAID_WAVE_RULES.entrySet()) {
            RaidWaveKey k = entry.getKey();
            Long hk = Long.valueOf(k.entityHash());
            Integer prev = bestSlot.get(hk);
            if (prev == null || k.ownerSlot() > prev.intValue()) {
                bestSlot.put(hk, Integer.valueOf(k.ownerSlot()));
                bestWaves.put(hk, entry.getValue());
            }
        }
        byte[][] vb = new byte[VANILLA_RAIDER_TYPE_COUNT][];
        byte[] ill = null;
        java.util.HashMap<Long, byte[]> mod = new java.util.HashMap<>();
        for (var entry : bestWaves.entrySet()) {
            long h = entry.getKey().longValue();
            int ord = vanillaRaiderOrdinal(h);
            if (ord >= 0) {
                vb[ord] = entry.getValue();
            } else if (h == HASH_ILLUSIONER) {
                ill = entry.getValue();
            } else {
                mod.put(entry.getKey(), entry.getValue());
            }
        }
        raidWaveSnapshot = new RaidWaveSnapshot(vb, ill, mod.isEmpty() ? java.util.Collections.emptyMap() : java.util.Collections.unmodifiableMap(mod));
        hasAnyRaidWaveOverride = true;
    }

    /** Clears all {@code WorldWrite.set_raid_waves} overrides owned by {@code slot}. */
    static void clearRaidWavesForSlot(int slot) {
        if (slot < 0 || slot >= RAID_WAVE_SLOT_COUNTS.length) {
            return;
        }
        synchronized (RAID_WAVE_LOCK) {
            if (RAID_WAVE_SLOT_COUNTS[slot] == 0) {
                return;
            }
            RAID_WAVE_RULES.keySet().removeIf(k -> k.ownerSlot() == slot);
            RAID_WAVE_SLOT_COUNTS[slot] = 0;
            publishRaidWaveSnapshotLocked();
        }
    }

    /** Clears all {@code WorldWrite.set_raid_waves} overrides across every mod slot. */
    static void clearAllRaidWaves() {
        synchronized (RAID_WAVE_LOCK) {
            if (RAID_WAVE_RULES.isEmpty() && !hasAnyRaidWaveOverride) {
                return;
            }
            RAID_WAVE_RULES.clear();
            java.util.Arrays.fill(RAID_WAVE_SLOT_COUNTS, 0);
            raidWaveSnapshot = RaidWaveSnapshot.EMPTY;
            hasAnyRaidWaveOverride = false;
        }
    }

    /**
     * Applies or clears ({@code counts == null || counts.length == 0}) one mod slot's raid-wave
     * override for {@code entityType}. Rejects unknown/non-raider types, invalid lengths/counts,
     * and cap overflows without mutating any prior entry.
     */
    static boolean setRaidWaves(int slot, String entityType, byte[] counts, java.util.function.LongPredicate mradCheck) {
        if (slot < 0 || slot >= com.marrow.hostcore.ServerPolicyCodec.MAX_MOD_SLOTS
            || entityType == null || entityType.length() > com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_MAX_ID_BYTES
            || !McntExtDir.isValidBlockOpenSoundId(entityType)) {
            return false;
        }
        boolean clear = counts == null || counts.length == 0;
        if (!clear) {
            if (counts.length != com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_COUNT) {
                return false;
            }
            for (byte c : counts) {
                if ((c & 0xFF) > com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_MAX_PER_WAVE) {
                    return false;
                }
            }
        }
        long hash = Xxh64.hash(entityType);
        boolean isVanilla = vanillaRaiderOrdinal(hash) >= 0 || hash == HASH_ILLUSIONER;
        if (!isVanilla) {
            if (entityType.startsWith("minecraft:") || mradCheck == null || !mradCheck.test(hash)) {
                return false;
            }
        }
        RaidWaveKey key = new RaidWaveKey(slot, hash);
        synchronized (RAID_WAVE_LOCK) {
            if (clear) {
                if (RAID_WAVE_RULES.remove(key) != null) {
                    if (RAID_WAVE_SLOT_COUNTS[slot] > 0) RAID_WAVE_SLOT_COUNTS[slot]--;
                    publishRaidWaveSnapshotLocked();
                }
                return true;
            }
            boolean exists = RAID_WAVE_RULES.containsKey(key);
            if (!exists && (RAID_WAVE_SLOT_COUNTS[slot] >= com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_MAX_PER_SLOT
                || RAID_WAVE_RULES.size() >= com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_MAX_TOTAL)) {
                return false;
            }
            RAID_WAVE_RULES.put(key, counts.clone());
            if (!exists) RAID_WAVE_SLOT_COUNTS[slot]++;
            publishRaidWaveSnapshotLocked();
            return true;
        }
    }

    /** Handles {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_SET_RAID_WAVES} (init/config-reload safe). */
    static int hcSetRaidWaves(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        final int hdr = com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_HC_HDR_BYTES;
        if (in == null || inLen < hdr + 3 || inLen > hdr + com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_MAX_ID_BYTES
            || in.length < inLen) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = com.marrow.hostcore.HostCallCodec.getLe32(in, 0);
        int idLen = (in[4] & 0xFF) | ((in[5] & 0xFF) << 8);
        int countLen = in[6] & 0xFF;
        int pad = in[7] & 0xFF;
        if (pad != 0 || hdr + idLen != inLen || (countLen != 0 && countLen != com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_COUNT)
            || slot < 0 || slot >= com.marrow.hostcore.ServerPolicyCodec.MAX_MOD_SLOTS) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        byte[] counts = countLen == 0 ? new byte[0] : new byte[com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_COUNT];
        for (int i = 0; i < com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_COUNT; i++) {
            int c = in[8 + i] & 0xFF;
            if (countLen == 0) {
                if (c != 0) return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
            } else {
                if (c > com.marrow.hostcore.ServerPolicyCodec.RAID_WAVES_MAX_PER_WAVE) {
                    return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
                }
                counts[i] = (byte) c;
            }
        }
        String id = new String(in, hdr, idLen, java.nio.charset.StandardCharsets.UTF_8);
        out[0] = setRaidWaves(slot, id, counts, h -> isKnownMradRaider(h, ad)) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Typed Minecraft {@code 26.4.1} {@link Raider} backing a Marrow-registered hostile entity with
     * an {@code MEXT}/{@code MRAD} raid-wave record. Preserves {@link Raider}'s native raid goals
     * and celebration alongside Marrow's {@code .EntityEvent}, {@code .EntityInteract},
     * {@code ENT_*} flags, and {@code marrow_def_id} / {@code marrow_transient_id} persistence.
     */
    public static final class MarrowRaiderEntity extends Raider implements MarrowSoundedEntity {
        private static final String KEY_DEF_ID = "marrow_def_id";
        private static final String KEY_TRANSIENT_ID = "marrow_transient_id";

        private int marrowDefId;
        private long marrowTransientId;
        private final boolean saveable;
        private final boolean pushable;
        private final boolean persistent;
        private final boolean silentDefaultSounds;
        private SoundEvent hurtSoundOverride;
        private SoundEvent deathSoundOverride;
        private final boolean noDrown;
        private final boolean noFluidPush;
        private volatile boolean pendingLoadEvent;
        private boolean loadEventFired;
        private boolean deathEventFired;
        private boolean removedEventFired;

        @SuppressWarnings("this-escape")
        public MarrowRaiderEntity(
            EntityType<? extends Raider> type, Level level, int defId, long transientId, int flags
        ) {
            super(type, level);
            this.marrowDefId = defId;
            this.marrowTransientId = transientId;
            this.saveable = (flags & McntDefs.ENT_SAVEABLE) != 0 && type != null && type.canSerialize();
            this.pushable = (flags & McntDefs.ENT_PUSHABLE) != 0;
            this.persistent = (flags & McntDefs.ENT_PERSISTENT) != 0;
            this.silentDefaultSounds = (flags & McntDefs.ENT_SILENT_DEFAULT_SOUNDS) != 0;
            this.noDrown = (flags & McntDefs.ENT_NO_DROWN) != 0;
            this.noFluidPush = (flags & McntDefs.ENT_NO_FLUID_PUSH) != 0;
            if ((flags & McntDefs.ENT_NO_GRAVITY) != 0) {
                this.setNoGravity(true);
            }
        }

        public int marrowDefId() { return marrowDefId; }
        public long marrowTransientId() { return marrowTransientId; }

        void markLoadedFromSave() {
            if (!this.loadEventFired) {
                this.pendingLoadEvent = true;
            }
        }

        boolean consumePendingLoadEvent() {
            if (!this.pendingLoadEvent || this.loadEventFired) {
                return false;
            }
            this.pendingLoadEvent = false;
            this.loadEventFired = true;
            return true;
        }

        @Override
        public void applyRaidBuffs(ServerLevel level, int wave, boolean raidEvent) {
            // Default no-op; mods may equip or buff raiders via WorldWrite / .EntityEvent.
        }

        @Override
        public SoundEvent getCelebrateSound() {
            return SoundEvents.PILLAGER_CELEBRATE;
        }

        @Override
        public boolean isPushable() {
            return pushable && super.isPushable();
        }

        @Override
        public boolean removeWhenFarAway(double distanceToClosestPlayer) {
            return !persistent && super.removeWhenFarAway(distanceToClosestPlayer);
        }

        @Override public void marrowSetSoundOverrides(SoundEvent hurt, SoundEvent death) { this.hurtSoundOverride = hurt; this.deathSoundOverride = death; }
        @Override public SoundEvent marrowHurtSoundOverride() { return this.hurtSoundOverride; }
        @Override public SoundEvent marrowDeathSoundOverride() { return this.deathSoundOverride; }

        @Override
        protected SoundEvent getHurtSound(DamageSource source) {
            SoundEvent s = this.hurtSoundOverride;
            if (s != null) return s;
            s = typeHurtSound(this.getType());
            if (s != null) return s;
            return silentDefaultSounds ? null : super.getHurtSound(source);
        }

        @Override
        protected SoundEvent getDeathSound() {
            SoundEvent s = this.deathSoundOverride;
            if (s != null) return s;
            s = typeDeathSound(this.getType());
            if (s != null) return s;
            return silentDefaultSounds ? null : super.getDeathSound();
        }

        @Override
        public boolean canBreatheUnderwater() {
            return noDrown || super.canBreatheUnderwater();
        }

        @Override
        public boolean isPushedByFluid() {
            return !noFluidPush && super.isPushedByFluid();
        }

        @Override
        public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
            HostCoreRuntime hitRt = Mc264Adapter.beginMarrowEntityHurt();
            if (hitRt == null) {
                return super.hurtServer(level, source, amount);
            }
            try {
                float filtered = Mc264Adapter.onMarrowEntityHurt(this, this.marrowDefId, level, source, amount);
                if (filtered < 0.0f) {
                    return false;
                }
                return super.hurtServer(level, source, filtered);
            } finally {
                Mc264Adapter.endMarrowEntityHurt(hitRt, source);
            }
        }

        @Override
        public void die(DamageSource source) {
            boolean shouldFire = !this.deathEventFired && !this.isRemoved() && !this.dead
                && this.level() instanceof ServerLevel;
            if (shouldFire) {
                this.deathEventFired = true;
            }
            super.die(source);
            if (shouldFire && this.level() instanceof ServerLevel serverLevel) {
                Mc264Adapter.onMarrowEntityDeath(this, this.marrowDefId, serverLevel, source);
            }
        }

        @Override
        public void onRemoval(RemovalReason reason) {
            super.onRemoval(reason);
            this.pendingLoadEvent = false;
            RemovalReason effective = this.getRemovalReason();
            if (effective == null) effective = reason;
            if (!this.removedEventFired && effective != null && effective.shouldDestroy()
                && this.level() instanceof ServerLevel serverLevel) {
                this.removedEventFired = true;
                Mc264Adapter.onMarrowEntityRemoved(this, this.marrowDefId, this.marrowTransientId, serverLevel);
            }
        }

        @Override
        protected InteractionResult mobInteract(Player player, InteractionHand hand) {
            if (this.level().isClientSide() || player == null) {
                return super.mobInteract(player, hand);
            }
            Mc264Adapter adapter = Mc264Adapter.activeAdapter();
            if (adapter == null) {
                return super.mobInteract(player, hand);
            }
            HostCoreRuntime runtime = adapter.hostRuntime();
            long gameTime = this.level().getGameTime();
            if (hand == InteractionHand.OFF_HAND && runtime.consumeSuppressedOffhandUseOn(player.getId(), gameTime)) {
                return InteractionResult.CONSUME;
            }
            if (Mc264Adapter.onEntityInteract(this, this.marrowDefId, player, hand)) {
                return Mc264EntityInspect.recordHandledEntityInteract(runtime, player, hand, gameTime);
            }
            return super.mobInteract(player, hand);
        }

        @Override
        public boolean saveAsPassenger(ValueOutput out) {
            return saveable && super.saveAsPassenger(out);
        }

        @Override
        public boolean save(ValueOutput out) {
            return saveable && super.save(out);
        }

        @Override
        protected void addAdditionalSaveData(ValueOutput out) {
            super.addAdditionalSaveData(out);
            out.putInt(KEY_DEF_ID, marrowDefId);
            if (marrowTransientId != 0L) {
                out.putLong(KEY_TRANSIENT_ID, marrowTransientId);
            }
            MarrowSoundedEntity.writeSounds(out, this.hurtSoundOverride, this.deathSoundOverride);
        }

        @Override
        protected void readAdditionalSaveData(ValueInput in) {
            super.readAdditionalSaveData(in);
            this.marrowDefId = in.getIntOr(KEY_DEF_ID, this.marrowDefId);
            this.marrowTransientId = in.getLongOr(KEY_TRANSIENT_ID, 0L);
            this.hurtSoundOverride = MarrowSoundedEntity.readSound(in, MarrowSoundedEntity.KEY_HURT_SOUND);
            this.deathSoundOverride = MarrowSoundedEntity.readSound(in, MarrowSoundedEntity.KEY_DEATH_SOUND);
        }
    }

    static Entity spawnAt(ServerLevel lvl, int defId, double x, double y, double z) {
        if (!hasAny || lvl == null) return null;
        EntityType<?> type = BY_DEF_ID.get(Integer.valueOf(defId));
        if (type == null) return null;
        Entity e = type.create(lvl, EntitySpawnReason.COMMAND);
        if (e == null) return null;
        e.snapTo(x, y, z, 0.0f, 0.0f);
        if (e instanceof MarrowSlimeEntity ms) {
            ms.finalizeSpawn(lvl, lvl.getCurrentDifficultyAt(BlockPos.containing(x, y, z)), EntitySpawnReason.COMMAND, null);
        }
        return lvl.addFreshEntity(e) ? e : null;
    }

    /** Handles {@code CombatEntityCodec.SYNC_OP_ENTITY_SET_SIZE} ({@code 16 B -> 1 B}). */
    static int syncEntitySetSize(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 16 || in.length < 16 || outCap < 1 || out.length < 1) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        int size = PlayerOpsCodec.le32(in, 8);
        int resetRaw = PlayerOpsCodec.le32(in, 12);
        if (rawId == 0L || size < MIN_CUBE_SIZE || size > MAX_CUBE_SIZE || (resetRaw != 0 && resetRaw != 1)) {
            return -1;
        }
        out[0] = 0;
        if (srv == null || adapter == null) return 1;
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e instanceof AbstractCubeMob cube && !cube.isRemoved()) {
            cube.setSize(size, resetRaw != 0);
            out[0] = 1;
        }
        return 1;
    }

    static Item resolveItemByHash(long hash) {
        if (hash == 0L) return null;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad != null) {
            Item it = ad.resolveItemByHash(hash);
            if (it != null && it != Items.AIR) return it;
        }
        return null;
    }

    /** Custom {@link Slime} ({@link AbstractCubeMob}) entity for {@code ENT_BASE_SLIME}. */
    public static final class MarrowSlimeEntity extends Slime implements MarrowSoundedEntity {
        private final int defId;
        private final long typeHash;
        private final EntityBase base;
        private final McntExtDir.EntityExtDef extra;
        private volatile ParticleOptions cachedParticle;
        private volatile boolean particleResolved;
        private SoundEvent hurtSoundOverride;
        private SoundEvent deathSoundOverride;

        public MarrowSlimeEntity(
            EntityType<? extends Slime> type, Level level,
            int defId, long typeHash, EntityBase base, McntExtDir.EntityExtDef extra
        ) {
            super(type, level);
            this.defId = defId;
            this.typeHash = typeHash;
            this.base = base;
            this.extra = extra;
            if (extra != null && extra.defaultSize() > 0) {
                this.setSize(extra.defaultSize(), true);
            }
            if (extra != null && extra.passive()) {
                this.targetSelector.removeAllGoals(g -> true);
            }
        }

        public int marrowDefId() { return defId; }
        public long marrowTypeHash() { return typeHash; }
        public EntityBase marrowBase() { return base; }
        public McntExtDir.EntityExtDef marrowExtra() { return extra; }

        @Override
        protected boolean canDealDamage() {
            if (extra != null && extra.passive()) return false;
            return super.canDealDamage();
        }

        @Override
        protected int getSplitCount() {
            if (extra != null && extra.noSplit()) return 0;
            return super.getSplitCount();
        }

        @Override
        protected ParticleOptions getParticleType() {
            if (!particleResolved) {
                ParticleOptions resolved = null;
                if (extra != null && !extra.auxId().isEmpty()) {
                    Identifier pid = Identifier.tryParse(extra.auxId());
                    if (pid != null) {
                        Optional<ParticleType<?>> opt = BuiltInRegistries.PARTICLE_TYPE.getOptional(pid);
                        if (opt.isPresent() && opt.get() instanceof SimpleParticleType spt) {
                            resolved = spt;
                        }
                    }
                }
                cachedParticle = resolved;
                particleResolved = true;
            }
            return cachedParticle != null ? cachedParticle : ParticleTypes.ITEM_SLIME;
        }

        @Override
        public SpawnGroupData finalizeSpawn(
            ServerLevelAccessor level, DifficultyInstance diff, EntitySpawnReason reason, SpawnGroupData data
        ) {
            SpawnGroupData out = super.finalizeSpawn(level, diff, reason, data);
            if (extra != null) {
                if (extra.defaultSize() > 0) {
                    this.setSize(extra.defaultSize(), true);
                } else if (extra.minSize() > 0 || extra.maxSize() > 0) {
                    int lo = extra.minSize() > 0 ? extra.minSize() : 1;
                    int hi = extra.maxSize() > 0 ? extra.maxSize() : Math.max(lo, 4);
                    int cur = this.getSize();
                    int clamped = Math.clamp(cur, lo, hi);
                    if (clamped != cur) this.setSize(clamped, true);
                }
            }
            return out;
        }

        @Override public void marrowSetSoundOverrides(SoundEvent hurt, SoundEvent death) { this.hurtSoundOverride = hurt; this.deathSoundOverride = death; }
        @Override public SoundEvent marrowHurtSoundOverride() { return this.hurtSoundOverride; }
        @Override public SoundEvent marrowDeathSoundOverride() { return this.deathSoundOverride; }

        @Override
        protected SoundEvent getHurtSound(DamageSource source) {
            SoundEvent s = this.hurtSoundOverride;
            if (s != null) return s;
            s = typeHurtSound(this.getType());
            return s != null ? s : super.getHurtSound(source);
        }

        @Override
        protected SoundEvent getDeathSound() {
            SoundEvent s = this.deathSoundOverride;
            if (s != null) return s;
            s = typeDeathSound(this.getType());
            return s != null ? s : super.getDeathSound();
        }

        @Override
        protected void addAdditionalSaveData(ValueOutput out) {
            super.addAdditionalSaveData(out);
            MarrowSoundedEntity.writeSounds(out, this.hurtSoundOverride, this.deathSoundOverride);
        }

        @Override
        protected void readAdditionalSaveData(ValueInput in) {
            super.readAdditionalSaveData(in);
            if (extra != null && extra.defaultSize() > 0 && in.getInt("Size").isEmpty()) {
                this.setSize(extra.defaultSize(), true);
            }
            this.hurtSoundOverride = MarrowSoundedEntity.readSound(in, MarrowSoundedEntity.KEY_HURT_SOUND);
            this.deathSoundOverride = MarrowSoundedEntity.readSound(in, MarrowSoundedEntity.KEY_DEATH_SOUND);
        }
    }

    /** Custom {@link ArmorStand} entity for {@code ENT_BASE_ARMOR_STAND}. */
    public static final class MarrowArmorStandEntity extends ArmorStand implements MarrowSoundedEntity {
        private static final EquipmentSlot[] CHECK_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET,
            EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND
        };

        private final int defId;
        private final long typeHash;
        private final EntityBase base;
        private final McntExtDir.EntityExtDef extra;

        public MarrowArmorStandEntity(
            EntityType<? extends ArmorStand> type, Level level,
            int defId, long typeHash, EntityBase base, McntExtDir.EntityExtDef extra
        ) {
            super(type, level);
            this.defId = defId;
            this.typeHash = typeHash;
            this.base = base;
            this.extra = extra;
            if (extra != null) {
                if (extra.small()) {
                    byte cur = this.entityData.get(DATA_CLIENT_FLAGS).byteValue();
                    this.entityData.set(DATA_CLIENT_FLAGS, Byte.valueOf((byte) (cur | CLIENT_FLAG_SMALL)));
                }
                if (extra.showArms()) this.setShowArms(true);
                if (extra.noBasePlate()) this.setNoBasePlate(true);
            }
        }

        public int marrowDefId() { return defId; }
        public long marrowTypeHash() { return typeHash; }
        public McntExtDir.EntityExtDef marrowExtra() { return extra; }

        /** Returns {@code true} when any armor or hand slot holds a non-empty stack. */
        public boolean isDressed() {
            for (EquipmentSlot s : CHECK_SLOTS) {
                if (!this.getItemBySlot(s).isEmpty()) return true;
            }
            return false;
        }

        @Override
        public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
            if (extra != null && extra.explosionImmune() && source != null
                && (source.is(DamageTypeTags.IS_EXPLOSION) || source.is(DamageTypeTags.IS_FIRE))) {
                return false;
            }
            return super.hurtServer(level, source, amount);
        }

        private SoundEvent hurtSoundOverride;
        private SoundEvent deathSoundOverride;

        @Override public void marrowSetSoundOverrides(SoundEvent hurt, SoundEvent death) { this.hurtSoundOverride = hurt; this.deathSoundOverride = death; }
        @Override public SoundEvent marrowHurtSoundOverride() { return this.hurtSoundOverride; }
        @Override public SoundEvent marrowDeathSoundOverride() { return this.deathSoundOverride; }

        @Override
        protected SoundEvent getHurtSound(DamageSource source) {
            SoundEvent s = this.hurtSoundOverride;
            if (s != null) return s;
            s = typeHurtSound(this.getType());
            return s != null ? s : super.getHurtSound(source);
        }

        @Override
        protected SoundEvent getDeathSound() {
            SoundEvent s = this.deathSoundOverride;
            if (s != null) return s;
            s = typeDeathSound(this.getType());
            return s != null ? s : super.getDeathSound();
        }

        @Override
        protected void addAdditionalSaveData(ValueOutput out) {
            super.addAdditionalSaveData(out);
            MarrowSoundedEntity.writeSounds(out, this.hurtSoundOverride, this.deathSoundOverride);
        }

        @Override
        protected void readAdditionalSaveData(ValueInput in) {
            super.readAdditionalSaveData(in);
            this.hurtSoundOverride = MarrowSoundedEntity.readSound(in, MarrowSoundedEntity.KEY_HURT_SOUND);
            this.deathSoundOverride = MarrowSoundedEntity.readSound(in, MarrowSoundedEntity.KEY_DEATH_SOUND);
            if (extra != null) {
                if (extra.small() && in.getBooleanOr("Small", true)) {
                    byte cur = this.entityData.get(DATA_CLIENT_FLAGS).byteValue();
                    this.entityData.set(DATA_CLIENT_FLAGS, Byte.valueOf((byte) (cur | CLIENT_FLAG_SMALL)));
                }
                if (extra.showArms() && in.getBooleanOr("ShowArms", true)) {
                    this.setShowArms(true);
                }
                if (extra.noBasePlate() && in.getBooleanOr("NoBasePlate", true)) {
                    this.setNoBasePlate(true);
                }
            }
        }

        @Override
        public ItemStack getPickResult() {
            Item drop = base != null ? resolveItemByHash(base.defaultItemHash) : null;
            return drop != null ? new ItemStack(drop) : super.getPickResult();
        }
    }

    /** Custom {@link ItemFrame} entity for {@code ENT_BASE_ITEM_FRAME} (8 or 16 rotations, reverse, fullbright, clear, immune). */
    public static final class MarrowItemFrameEntity extends ItemFrame {
        private static final EntityDataAccessor<Integer> DATA_ROT16 =
            SynchedEntityData.defineId(MarrowItemFrameEntity.class, EntityDataSerializers.INT);

        private final int defId;
        private final long typeHash;
        private final EntityBase base;
        private final McntExtDir.EntityExtDef extra;

        public MarrowItemFrameEntity(
            EntityType<? extends ItemFrame> type, Level level,
            int defId, long typeHash, EntityBase base, McntExtDir.EntityExtDef extra
        ) {
            super(type, level);
            this.defId = defId;
            this.typeHash = typeHash;
            this.base = base;
            this.extra = extra;
        }

        public int marrowDefId() { return defId; }
        public long marrowTypeHash() { return typeHash; }
        public McntExtDir.EntityExtDef marrowExtra() { return extra; }
        public boolean has16Rotations() { return extra != null && extra.rotations16(); }
        public boolean isReverseRotation() { return extra != null && extra.reverseRotation(); }

        @Override
        protected void defineSynchedData(SynchedEntityData.Builder builder) {
            super.defineSynchedData(builder);
            builder.define(DATA_ROT16, Integer.valueOf(0));
        }

        @Override
        public int getRotation() {
            return has16Rotations() ? this.entityData.get(DATA_ROT16).intValue() : super.getRotation();
        }

        @Override
        public void setRotation(int rot) {
            if (has16Rotations()) {
                int r = Math.floorMod(rot, 16);
                this.entityData.set(DATA_ROT16, Integer.valueOf(r));
                super.setRotation(r / 2);
                if (!this.level().isClientSide() && this.pos != null) {
                    this.level().updateNeighbourForOutputSignal(this.pos, Blocks.AIR);
                }
            } else {
                super.setRotation(Math.floorMod(rot, 8));
            }
        }

        @Override
        public int getAnalogOutput() {
            if (this.getItem().isEmpty()) return 0;
            if (has16Rotations()) {
                return Math.min(15, (this.getRotation() % 16) + 1);
            }
            return super.getAnalogOutput();
        }

        @Override
        public InteractionResult interact(Player player, InteractionHand hand, Vec3 hitPos) {
            if (!this.getItem().isEmpty() && isReverseRotation()) {
                if (!this.level().isClientSide()) {
                    this.playSound(this.getRotateItemSound(), 1.0f, 1.0f);
                    this.setRotation(this.getRotation() - 1);
                }
                return InteractionResult.SUCCESS;
            }
            return super.interact(player, hand, hitPos);
        }

        @Override
        protected void addAdditionalSaveData(ValueOutput out) {
            super.addAdditionalSaveData(out);
            if (has16Rotations()) {
                out.putInt("MarrowRot16", this.entityData.get(DATA_ROT16).intValue());
            }
        }

        @Override
        protected void readAdditionalSaveData(ValueInput in) {
            super.readAdditionalSaveData(in);
            if (has16Rotations()) {
                int r = Math.floorMod(in.getIntOr("MarrowRot16", super.getRotation() * 2), 16);
                this.entityData.set(DATA_ROT16, Integer.valueOf(r));
            }
        }

        @Override
        public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
            if (extra != null && extra.explosionImmune() && source != null
                && (source.is(DamageTypeTags.IS_EXPLOSION) || source.is(DamageTypeTags.IS_FIRE))) {
                return false;
            }
            return super.hurtServer(level, source, amount);
        }

        @Override
        protected ItemStack getFrameItemStack() {
            Item drop = base != null ? resolveItemByHash(base.defaultItemHash) : null;
            return drop != null ? new ItemStack(drop) : super.getFrameItemStack();
        }

        @Override
        public void setDirection(Direction dir) {
            super.setDirection(dir);
        }
    }
}
